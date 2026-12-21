// SPDX-FileCopyrightText: ©2026 HOE Team
// SPDX-License-Identifier: GPL-3.0-only
//
// Project: NOT Toolbox
// Based on: NNETB (©2026 HOE Team, MIT License) and NNETB-For-Linux (©2026 HOE Team, GPL-3.0 License)
// License: GPL-3.0 (see LICENSE file for details)
//
// 一次对话会话：系统提示 + 工具调用循环 + 助手回答的时间线

package utils.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 对话过程中推送给界面的事件（界面无需理解工具循环的内部时序） */
sealed class ChatEvent {
    /** 新一轮模型请求即将发出（每轮工具调用后都会重新发一次） */
    object RequestStarted : ChatEvent()

    /**
     * @param firstChunkMs 本轮请求发出到**首个分块**的毫秒数（0 表示还没收到任何分块）
     * @param chunks 本轮已收到的分块数
     */
    data class Update(
        val text: String,
        val segments: List<ChatSegment>,
        val firstChunkMs: Long = 0L,
        val chunks: Int = 0
    ) : ChatEvent()

    /** 出错（已翻译成可读文案） */
    data class Failed(val message: String) : ChatEvent()

    /** 本轮结束；notice 非空表示有需要提示用户的情况 */
    data class Finished(val notice: String?) : ChatEvent()
}

/**
 * 一次对话会话的编排器。
 *
 * 工作方式（不依赖厂商的 function calling）：
 * 1. 系统提示中写清工具清单与调用格式，要求模型把调用写成 `[TOOL_CALL]{...}`
 * 2. 流式输出时用 [ToolCodec.StreamScanner] 暂存未闭口的调用块，保证标记不会泄漏到界面
 * 3. 一轮回答结束后用**同一个 scanner** 做最终解析，依次执行工具并回填结果
 * 4. 不限制工具调用轮数；模型不再调用工具、出错或用户点「停止」时结束
 *
 * 时间线（思考段 / 工具卡片）由本类维护；界面只消费 [ChatEvent.Update] 里的快照。
 */
class ChatSession(
    private val model: AiModelConfig,
    apiKey: String,
    private val specs: List<ToolSpec>,
    private val toolEnv: ToolEnv,
    envSummary: String,
    initialHistory: List<LlmMessage> = emptyList(),
    private val mcpBindings: List<McpBinding> = emptyList(),
    private val mcpClient: McpClient? = null
) {
    private val history = initialHistory.toMutableList()
    private val turnMutex = Mutex()
    // 必须在 systemPrompt 之前初始化：buildSystemPrompt 会读取 allSpecs
    private val allSpecs: List<ToolSpec> = specs + mcpBindings.map { it.spec }
    private val systemPrompt: String = buildSystemPrompt(envSummary)

    /**
     * 当前使用的 API Key。可在会话进行中被替换（见 [setApiKey]），
     * 因此用户随时改密钥都会在下一个请求生效，且**不会丢掉对话历史**。
     *
     * `@Volatile`：UI 线程写、请求线程读。
     */
    @Volatile
    private var apiKey: String = apiKey

    /** 当前回答的时间线分段（只追加 / 就地更新，绝不重排） */
    private val segments = mutableListOf<ChatSegment>()

    /**
     * 写操作确认回调。
     *
     * 注意不能只使用构造时 [toolEnv] 里捕获的 turn token：ChatSession 会跨多轮复用，
     * 旧 token 会让后续轮次的确认立刻被判为「已失效」并回退成拒绝。
     * 每次开始新一轮时由 AiChatState 更新为当前 turn。
     */
    @Volatile
    private var confirmHandler: (suspend (ToolCall) -> Boolean)? = toolEnv.confirm

    fun updateConfirmHandler(handler: (suspend (ToolCall) -> Boolean)?) {
        confirmHandler = handler
    }

    /** 本轮可见正文（最终回答；工具轮次的中间说明会随下一轮请求被覆盖） */
    private var body = ""

    private var nextToolId = 0L

    /** 本轮流式期间已经建出容器的工具调用 id（按出现顺序） */
    private val announcedIds = mutableListOf<Long>()

    /** 本轮「参数还在生成」的那张卡片 */
    private var openCardId: Long? = null

    /** 本轮正文第一次出现时在 segments 里的插入位置（用于把中间说明排在工具卡之前） */
    private var textInsertAt: Int? = null

    /** 用户是否请求「在执行时继续」（针对当前正在执行的那个工具） */
    @Volatile
    private var continueRequested = false

    /** 当前是否启用思考（UI 线程可随时切换，下一次请求生效） */
    @Volatile
    private var thinkingEnabled: Boolean = model.thinkingEnabled

    /** 较早对话的滚动摘要；在预算裁剪后用较小的 system 消息放在历史最前面 */
    private var contextSummary: String? = null
    private var summarizedUntil = 0
    private var contextNotice: String? = null

    /** 当前轮是否已经把用户消息写进 history，且还没有正常收尾（失败重试时要回滚） */
    private var turnOpen = false

    fun setThinkingEnabled(enabled: Boolean) {
        thinkingEnabled = enabled
    }

    fun setApiKey(key: String) {
        apiKey = key
    }

    /**
     * 界面调用：对当前正在执行的工具请求「在执行时继续」。
     */
    fun requestContinue() {
        continueRequested = true
    }

    /** 是否已具备调用条件（模型名 + API Key） */
    val isConfigured: Boolean get() = model.modelName.isNotBlank() && apiKey.isNotBlank()

    /** 清空会话历史（当前由控制器丢弃整个 session，保留给测试/外部调用） */
    fun reset() {
        history.clear()
        contextSummary = null
        summarizedUntil = 0
        contextNotice = null
    }

    /**
     * 回滚到「最后一条用户输入」之前。
     *
     * 用于失败后的重试：把这一轮已经写进历史的用户消息、工具结果和半截助手消息一起删掉，
     * 重试时同一句话不会在上下文里出现两遍。
     */
    fun rollbackLastTurn() {
        if (!turnOpen) return
        val index = history.indexOfLast { message ->
            message.role == "user" && !message.content.startsWith("[TOOL_RESULT]")
        }
        if (index >= 0) {
            while (history.size > index) history.removeAt(history.lastIndex)
        }
        if (index in 0 until summarizedUntil) {
            contextSummary = null
            summarizedUntil = 0
        } else {
            summarizedUntil = summarizedUntil.coerceAtMost(history.size)
        }
        turnOpen = false
    }

    /**
     * 发送一条用户消息，返回事件流。
     *
     * 使用无界缓冲：`trySend` 在 UI 线程短暂卡顿时也不会丢掉 `Failed` / `Finished`
     * 这类终态事件（以前 64 容量的默认缓冲区满了会静默丢弃）。
     */
    fun send(userText: String, attachments: List<ChatAttachment> = emptyList()): Flow<ChatEvent> = callbackFlow {
        val job = launch {
            try {
                runTurn(userText, attachments) { trySend(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                trySend(ChatEvent.Failed(rawErrorMessage(e)))
            } finally {
                close()
            }
        }
        awaitClose { job.cancel() }
    }.buffer(Channel.UNLIMITED)

    private fun buildSystemPrompt(envSummary: String): String {
        val sb = StringBuilder()
        val base = model.systemPrompt.trim()
        sb.append(base.ifEmpty { DEFAULT_SYSTEM_PROMPT })
        if (envSummary.isNotBlank()) {
            sb.append("\n\n当前环境（本机实时采集，仅供参考）：\n").append(envSummary)
        }
        val toolPrompt = ToolPrompt.build(allSpecs)
        if (toolPrompt.isNotBlank()) sb.append("\n\n").append(toolPrompt)
        return sb.toString()
    }

    /**
     * 组装本轮请求的消息列表。
     *
     * 预算策略参考 OpenDroidChat：
     * - 只带最近一段历史（至少 8 条），避免长对话每轮全文重发；
     * - 被裁掉的消息不直接丢，先调用当前模型压成一段滚动摘要，以固定前缀放在历史最前；
     * - 摘要只覆盖新裁掉的部分，正常短对话不会产生额外请求。
     */
    private suspend fun buildMessages(): List<LlmMessage> {
        val start = trimHistoryToBudget(history)
        if (start > summarizedUntil) {
            val pending = history.subList(summarizedUntil, start)
            if (pending.isNotEmpty()) {
                val summary = summarize(pending)
                if (summary != null) {
                    contextSummary = summary
                    contextNotice = MSG_CONTEXT_SUMMARIZED
                } else {
                    contextNotice = MSG_CONTEXT_SUMMARY_FAILED
                }
            }
            // 即使摘要失败也推进游标，避免每轮都重复调用失败的摘要
            summarizedUntil = start
        } else if (start < summarizedUntil) {
            // 历史回滚后摘要覆盖范围不能超过新窗口
            summarizedUntil = start
            contextSummary = null
        }

        val list = ArrayList<LlmMessage>(history.size - start + 3)
        list += LlmMessage("system", systemPrompt)
        contextSummary?.trim()?.takeIf { it.isNotBlank() }?.let {
            list += LlmMessage("system", "[较早对话的摘要]\n$it")
        }
        history.subList(start, history.size).forEach { message ->
            // 仅包含工具调用的空 assistant 消息不回传，避免部分 API 拒绝空内容
            if (message.role == "assistant" && message.content.isBlank()) return@forEach
            list += message
        }
        return list
    }

    /** 用当前会话的模型压缩被裁掉的历史；关闭思考以免白烧输出 token。 */
    private suspend fun summarize(messages: List<LlmMessage>): String? {
        val summaryModel = model.copy(
            systemPrompt = "",
            toolsEnabled = false,
            thinkingEnabled = false,
            useStream = false
        )
        val prompt = buildSummaryPrompt(contextSummary, messages)
        // 注意：环境里的 useProxy/proxyUrl 是「拉取包列表的 GitHub 镜像」，
        // 不是 HTTP 代理。把它传给 LLM 客户端会尝试 CONNECT 隧道到 gh-proxy.com，必然失败。
        return LlmClient.complete(
            model = summaryModel,
            apiKey = apiKey,
            messages = listOf(
                LlmMessage("system", CONTEXT_SUMMARY_SYSTEM_PROMPT),
                LlmMessage("user", prompt)
            )
        ).getOrNull()?.trim()?.take(2_000)?.takeIf { it.isNotBlank() }
    }

    /** 本轮请求发出时刻 / 首块耗时 / 分块数 */
    private var requestStartedAt = 0L
    private var firstChunkMs = 0L
    private var chunks = 0

    /** 发布合并用 */
    private var lastEmitAt = 0L
    private var lastEmittedText = ""
    private var lastEmittedSegments: List<ChatSegment> = emptyList()

    /**
     * 派发给界面：内容没变不派发；coalesce 时按 [PUBLISH_INTERVAL_MS] 合并。
     * 快照是全量状态，丢弃中间态不会影响正确性。
     */
    private fun publish(emit: (ChatEvent) -> Unit, coalesce: Boolean) {
        val snapshotSegments = segments.toList()
        if (body == lastEmittedText && snapshotSegments == lastEmittedSegments) return
        val now = System.currentTimeMillis()
        if (coalesce && now - lastEmitAt < PUBLISH_INTERVAL_MS) return
        lastEmitAt = now
        lastEmittedText = body
        lastEmittedSegments = snapshotSegments
        emit(ChatEvent.Update(body, snapshotSegments, firstChunkMs, chunks))
    }

    private fun countChunk() {
        if (firstChunkMs == 0L && requestStartedAt > 0) {
            firstChunkMs = System.currentTimeMillis() - requestStartedAt
        }
        chunks++
    }

    // ---- 一轮对话 ----

    private suspend fun runTurn(
        userText: String,
        attachments: List<ChatAttachment>,
        emit: (ChatEvent) -> Unit
    ) = withContext(Dispatchers.IO) {
        turnMutex.withLock {
            body = ""
            segments.clear()
            announcedIds.clear()
            openCardId = null
            continueRequested = false
            contextNotice = null
            turnOpen = false

            if (!isConfigured) {
                emit(ChatEvent.Failed(if (apiKey.isBlank()) MSG_NO_KEY else MSG_NO_MODEL))
                emit(ChatEvent.Finished(null))
                return@withLock
            }

            history += LlmMessage("user", buildUserMessageText(userText, attachments))
            turnOpen = true
            var notice: String? = null

            while (true) {
                // 每轮都有一份新的调用清单，announcedIds 是按位置对应这份清单的锚点，必须按轮清空
                announcedIds.clear()
                openCardId = null
                textInsertAt = null
                val scanner = ToolCodec.StreamScanner()

                requestStartedAt = System.currentTimeMillis()
                firstChunkMs = 0L
                chunks = 0
                emit(ChatEvent.RequestStarted)

                val onDelta: (String) -> Unit = { delta ->
                    scanner.append(delta)
                    countChunk()
                    val visible = scanner.visible()
                    if (visible.isNotBlank()) {
                        sealThinking()
                        // 必须在 announceCards 之前记录位置：同一块里既出现正文又出现调用标记时，
                        // 工具卡会插到正文后面，而不是反过来。
                        if (textInsertAt == null) textInsertAt = segments.size
                    }
                    // 先把容器建出来（参数还没生成完也显示「生成参数」）
                    if (allSpecs.isNotEmpty()) announceCards(scanner)
                    body = visible
                    publish(emit, coalesce = true)
                }
                val onReasoning: (String) -> Unit = { delta ->
                    countChunk()
                    pushThinking(delta)
                    publish(emit, coalesce = true)
                }

                val requestModel = if (thinkingEnabled == model.thinkingEnabled) {
                    model
                } else {
                    model.copy(thinkingEnabled = thinkingEnabled)
                }
                // 构建上下文时可能顺手触发一次历史摘要，必须在发主请求前完成
                val apiMessages = buildMessages()
                // GitHub 包列表代理（toolEnv.proxyUrl）与 LLM 网络代理无关，这里始终直连模型端点。
                val result = if (requestModel.useStream) {
                    LlmClient.stream(requestModel, apiKey, apiMessages, onDelta, onReasoning)
                } else {
                    LlmClient.complete(requestModel, apiKey, apiMessages).onSuccess { onDelta(it) }
                }

                val error = result.exceptionOrNull()
                if (error != null) {
                    // 已收到的部分正文仍然展示；未闭口的工具块按格式错误收起，不泄漏 JSON
                    scanner.finish()
                    body = scanner.visible()
                    publish(emit, coalesce = false)
                    emit(ChatEvent.Failed(rawErrorMessage(error)))
                    break
                }

                val full = scanner.rawText
                scanner.finish()
                sealThinking()
                body = scanner.visible()
                publish(emit, coalesce = false)
                history += LlmMessage("assistant", full)

                val malformed = scanner.malformedBlocks
                if (malformed.isNotEmpty()) {
                    // 有格式错误的调用时整轮停止：不执行同批合法调用，避免在不确定的输出上继续动手
                    openMalformedCards(malformed)
                    notice = MSG_MALFORMED
                    publish(emit, coalesce = false)
                    break
                }

                val calls = if (allSpecs.isEmpty()) emptyList() else scanner.completeCalls
                if (calls.isEmpty()) {
                    if (full.isBlank()) emit(ChatEvent.Failed(MSG_EMPTY_REPLY))
                    else turnOpen = false
                    break
                }

                // 这一轮只是「说一句 + 调工具」：把说明作为独立节点留下，
                // 不要等到下一轮正文覆盖时让它凭空消失。
                if (body.isNotBlank()) {
                    val insertAt = (textInsertAt ?: segments.size).coerceIn(0, segments.size)
                    segments.add(insertAt, ChatSegment.Text(body))
                    body = ""
                    textInsertAt = null
                    publish(emit, coalesce = false)
                }

                for (call in calls) {
                    val id = containerFor(call)
                    publish(emit, coalesce = false)
                    var executionStartedAt = System.currentTimeMillis()
                    val originalConfirm = confirmHandler
                    val mcp = mcpBindings.firstOrNull { it.exposedName == call.tool }
                    val spec = mcp?.spec ?: ToolDispatcher.specOf(call.tool)
                    val needsConfirm = mcp == null && spec != null &&
                        spec.danger != ToolDanger.READ && originalConfirm != null
                    continueRequested = false
                    val callEnv = toolEnv.copy(
                        confirm = if (needsConfirm) {
                            { pending ->
                                setPhase(id, ToolPhase.AWAITING_CONFIRM)
                                publish(emit, coalesce = false)
                                val allowed = try {
                                    originalConfirm.invoke(pending)
                                } catch (_: Exception) {
                                    false
                                }
                                if (allowed) {
                                    executionStartedAt = System.currentTimeMillis()
                                    setPhase(id, ToolPhase.RUNNING, executionStartedAt)
                                } else {
                                    setPhase(id, ToolPhase.REJECTED)
                                }
                                publish(emit, coalesce = false)
                                allowed
                            }
                        } else {
                            originalConfirm
                        },
                        onProgress = { tail ->
                            replaceSegment(id) { it.copy(outputTail = tail) }
                            publish(emit, coalesce = true)
                        },
                        continueRequested = { continueRequested }
                    )
                    val toolResult = if (mcp != null) {
                        val client = mcpClient
                        if (client == null) {
                            ToolResult("MCP 客户端未初始化，无法调用 " + mcp.exposedName, isError = true)
                        } else {
                            val result = client.callTool(mcp.server, mcp.tool.name, call.arguments)
                            ToolResult(result.text, result.isError)
                        }
                    } else {
                        ToolDispatcher.invoke(call, specs, callEnv)
                    }
                    fillToolResult(id, toolResult, System.currentTimeMillis() - executionStartedAt)
                    publish(emit, coalesce = false)
                    history += LlmMessage(
                        "user",
                        "[TOOL_RESULT] " + call.tool + "\n" + truncateToolOutput(toolResult.text)
                    )
                }
            }

            settleDanglingToolCards()
            val finalNotice = notice ?: contextNotice
            emit(ChatEvent.Finished(finalNotice))
        }
    }

    // ---- 时间线维护 ----

    private fun pushThinking(delta: String) {
        val last = segments.lastOrNull()
        if (last is ChatSegment.Thinking && last.streaming) {
            segments[segments.size - 1] = last.copy(text = last.text + delta)
        } else {
            segments += ChatSegment.Thinking(text = delta, streaming = true)
        }
    }

    private fun sealThinking() {
        val index = segments.indexOfLast { it is ChatSegment.Thinking && it.streaming }
        if (index < 0) return
        segments[index] = (segments[index] as ChatSegment.Thinking).copy(streaming = false)
    }

    /**
     * 流式期间把工具卡片尽早建出来：
     * 1. 标记一写出、JSON 还没闭口 → 先建一张「生成参数」卡片；
     * 2. 调用闭口 → 复用那张卡片补全参数并转「排队中」。
     */
    private fun announceCards(scanner: ToolCodec.StreamScanner) {
        val openId = openCardId
        if (openId != null) {
            scanner.peekToolName()?.let { name -> replaceSegment(openId) { it.copy(call = ToolCall(name)) } }
        } else if (scanner.hasOpenCallBlock) {
            val id = nextToolId++
            segments += ChatSegment.ToolCallSegment(
                id = id,
                call = ToolCall(scanner.peekToolName() ?: TOOL_PLACEHOLDER),
                phase = ToolPhase.AWAITING_ARGS
            )
            openCardId = id
        }
        while (announcedIds.size < scanner.completeCalls.size) {
            val call = scanner.completeCalls[announcedIds.size]
            val reuseId = openCardId
            openCardId = null
            if (reuseId != null) {
                replaceSegment(reuseId) { it.copy(call = call, phase = ToolPhase.QUEUED) }
                announcedIds += reuseId
            } else {
                val id = nextToolId++
                segments += ChatSegment.ToolCallSegment(id = id, call = call, phase = ToolPhase.QUEUED)
                announcedIds += id
            }
        }
    }

    /**
     * 取调用对应的容器并置为「执行中」。
     * 只复用「这一轮里为该位置建好、且尚未执行过」的卡片；锚点错配时宁可在末尾新建，也不改写别的卡片。
     */
    private fun containerFor(call: ToolCall): Long {
        val startedAt = System.currentTimeMillis()
        val index = announcedIds.indexOfFirst { id ->
            (segments.firstOrNull { it is ChatSegment.ToolCallSegment && it.id == id }
                as? ChatSegment.ToolCallSegment)
                ?.let { it.phase == ToolPhase.QUEUED && it.call.tool == call.tool } == true
        }
        if (index >= 0) {
            val id = announcedIds.removeAt(index)
            replaceSegment(id) { it.copy(call = call, phase = ToolPhase.RUNNING, startedAtMs = startedAt) }
            return id
        }
        val id = nextToolId++
        segments += ChatSegment.ToolCallSegment(
            id = id,
            call = call,
            phase = ToolPhase.RUNNING,
            startedAtMs = startedAt
        )
        return id
    }

    /** 将无法解析的调用块落成失败卡片；如果流式阶段已经建过容器，优先复用 */
    private fun openMalformedCards(blocks: List<String>) {
        val reuseId = openCardId
        openCardId = null
        blocks.forEachIndexed { index, text ->
            if (index == 0 && reuseId != null) {
                replaceSegment(reuseId) {
                    it.copy(
                        call = ToolCall(UNPARSED_TOOL),
                        result = ToolResult(text, isError = true),
                        phase = ToolPhase.FAILED
                    )
                }
            } else {
                segments += ChatSegment.ToolCallSegment(
                    id = nextToolId++,
                    call = ToolCall(UNPARSED_TOOL),
                    result = ToolResult(text, isError = true),
                    phase = ToolPhase.FAILED
                )
            }
        }
    }

    private fun fillToolResult(id: Long, result: ToolResult, durationMs: Long) {
        replaceSegment(id) { segment ->
            val phase = when {
                segment.phase == ToolPhase.REJECTED -> ToolPhase.REJECTED
                result.isError -> ToolPhase.FAILED
                else -> ToolPhase.DONE
            }
            segment.copy(result = result, durationMs = durationMs.coerceAtLeast(0), phase = phase)
        }
    }

    private fun setPhase(id: Long, phase: ToolPhase, startedAtMs: Long = 0L) {
        replaceSegment(id) {
            it.copy(phase = phase, startedAtMs = if (startedAtMs > 0) startedAtMs else it.startedAtMs)
        }
    }

    /** 收尾兜底：正常路径下每张卡片都会被落定，挂起态绝不留给界面 */
    private fun settleDanglingToolCards() {
        for (i in segments.indices) {
            val segment = segments[i]
            if (segment is ChatSegment.ToolCallSegment && segment.phase.isPending) {
                segments[i] = segment.copy(
                    phase = ToolPhase.FAILED,
                    result = ToolResult("未执行（本轮已结束）。", isError = true)
                )
            }
        }
    }

    private fun replaceSegment(
        id: Long,
        transform: (ChatSegment.ToolCallSegment) -> ChatSegment.ToolCallSegment
    ) {
        val index = segments.indexOfFirst { it is ChatSegment.ToolCallSegment && it.id == id }
        if (index < 0) return
        segments[index] = transform(segments[index] as ChatSegment.ToolCallSegment)
    }

    companion object {
        /** 快照发布的最小间隔：约 20fps；配合 Markdown 渲染降低主线程压力 */
        private const val PUBLISH_INTERVAL_MS = 50L

        private const val DEFAULT_SYSTEM_PROMPT =
            "你是 NOT Toolbox 桌面应用内置的 AI 助手，可以直接查询本机的软件包与系统状态，" +
                "并在用户确认后执行安装、更新、卸载等操作。\n" +
                "回答要求：\n" +
                "1. 使用简体中文，简洁直接，避免冗长客套；\n" +
                "2. 涉及本机数据的结论必须以工具返回结果为准，不要凭记忆猜测；\n" +
                "3. 执行会修改系统的操作前，先简要说明将要做什么。"

        const val MSG_NO_KEY = "尚未填写 API Key，请先在「模型设置」中配置模型。"
        const val MSG_NO_MODEL = "尚未填写模型名称，请先在「模型设置」中配置模型。"
        const val MSG_EMPTY_REPLY = "模型返回了空内容，请重试或更换模型。"
        const val MSG_MALFORMED = "模型的工具调用格式不正确，本轮已停止，请重试或更换模型。"
        const val MSG_CONTEXT_SUMMARIZED = "较早的对话已归纳为摘要，以节约上下文。"
        const val MSG_CONTEXT_SUMMARY_FAILED = "对话较长，较早的历史已截断（摘要生成失败）。"
        const val UNPARSED_TOOL = "未解析的调用"
    }
}
