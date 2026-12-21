// SPDX-FileCopyrightText: ©2026 HOE Team
// SPDX-License-Identifier: GPL-3.0-only
//
// Project: NOT Toolbox
// Based on: NNETB (©2026 HOE Team, MIT License) and NNETB-For-Linux (©2026 HOE Team, GPL-3.0 License)
// License: GPL-3.0 (see LICENSE file for details)
//
// AI 会话页的状态持有者：会话状态与对话编排都收在这里，界面只负责渲染与转发意图

package screens.ai

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import config.loadAiConfig
import config.saveAiConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import utils.PackageManagerType
import utils.ai.AiAppConfig
import utils.ai.AiConversationStore
import utils.ai.AiModelConfig
import utils.ai.ChatAttachment
import utils.ai.ConversationSummary
import utils.ai.ChatEvent
import utils.ai.ChatMessage
import utils.ai.ChatRole
import utils.ai.ChatSegment
import utils.ai.ChatSession
import utils.ai.EnvironmentSummary
import utils.ai.LlmMessage
import utils.ai.McpBinding
import utils.ai.McpClient
import utils.ai.McpProbeResult
import utils.ai.McpServer
import utils.ai.SecretStore
import utils.ai.ToolCall
import utils.ai.ToolDispatcher
import utils.ai.ToolEnv
import utils.ai.ToolPhase
import utils.ai.ToolResult
import utils.ai.ToolSpec
import utils.ai.buildUserMessageText
import utils.ai.mcpExposedName
import utils.ai.rawErrorMessage
import kotlin.time.Duration.Companion.milliseconds

/** 会话页需要的外部环境（由 MainApp 透传） */
data class AiChatDeps(
    val manager: PackageManagerType,
    val useProxy: Boolean = false,
    val proxyUrl: String = "",
    val isDebug: Boolean = true
)

/** 一次性提示（Snackbar 按 id 消费，避免重复弹出） */
data class AiAlert(val id: Long, val message: String)

/** 离开 AI 页时保存的滚动位置；用于切页回来不强行跳到最新消息 */
data class AiChatScrollSnapshot(
    val index: Int,
    val offset: Int,
    val autoFollow: Boolean
)

/**
 * AI 会话页的状态持有者。
 *
 * 由 MainApp 持有（应用级作用域），页面只读状态、只调用方法；切页不再丢对话，生成中切页也不会被取消。
 *
 * 对话只存在于内存中不写任何对话日志/缓存文件，进程退出即清空；
 * 只有模型配置（`config/ai_config.json`）与加密后的 API Key 会落盘。
 *
 * 这一版重点修掉三件事：
 * 1. **取消语义**：每一轮有 turn token；停止/新对话/配置变更会让旧 turn 立即失效，
 *    旧协程的 finally 不再覆盖新请求的 busy/job/timer，也不会把旧 session 写回来。
 * 2. **配置与会话一致**：结构性变更（模型/提示词/工具/终端开关）会同时清空消息并提示，
 *    不再出现「界面留着旧对话、下一次请求却是空历史」。
 * 3. **错误一次性**：消息错误进气泡内联展示；Snackbar 只消费 [AiAlert]，按 id 清空。
 */
class AiChatState(private val scope: CoroutineScope) {

    var config by mutableStateOf(loadAiConfig())
        private set
    var messages by mutableStateOf<List<ChatMessage>>(emptyList())
        private set
    var input by mutableStateOf("")
    var draftAttachments by mutableStateOf<List<ChatAttachment>>(emptyList())
        private set
    var editingMessageId by mutableStateOf<Long?>(null)
        private set
    var editingText by mutableStateOf("")
    var busy by mutableStateOf(false)
        private set
    var notice by mutableStateOf<String?>(null)
    var alert by mutableStateOf<AiAlert?>(null)
        private set
    var elapsedMs by mutableStateOf(0L)
        private set
    var pendingConfirm by mutableStateOf<ToolCall?>(null)
        private set

    /** 聊天顶栏现在是 AppScaffold 的 TopBar：抽屉/对话框/滚动状态提升到应用级 */
    var historyOpen by mutableStateOf(false)
    var modelDialogOpen by mutableStateOf(false)
    var mcpDialogOpen by mutableStateOf(false)
    var headerScrolled by mutableStateOf(false)

    /** 生成阶段，界面据此显示「准备会话 / 等待首字 / 流式接收」 */
    enum class Stage { IDLE, PREPARING, WAITING, STREAMING }

    var stage by mutableStateOf(Stage.IDLE)
        private set
    var firstChunkMs by mutableStateOf(0L)
        private set
    var chunkCount by mutableStateOf(0)
        private set

    /** 当前会话的 MCP 客户端（工具列表/会话跨会话复用缓存） */
    private val mcpClient = McpClient()

    /** 会话级 ChatSession（持有对话历史）；置空即开始新对话 */
    private var session: ChatSession? = null
    private var sessionSignature: String? = null
    private var sessionDeps: AiChatDeps? = null

    private var job: Job? = null
    private var timerJob: Job? = null
    private var confirmDeferred: CompletableDeferred<Boolean>? = null
    private var idSeq = System.nanoTime()
    private var alertSeq = 0L

    /** 每一轮的唯一 token；旧 turn 的收尾只在 token 仍有效时生效 */
    private var turnSeq = 0L
    private var activeTurn: Long? = null

    /** 最近一次发送时使用的环境；重试时复用 */
    private var lastDeps: AiChatDeps? = null

    /** 切页前保存的滚动位置；清空对话时一并丢弃 */
    var savedScroll: AiChatScrollSnapshot? = null
        private set

    /** 历史对话列表与当前会话 */
    var conversations by mutableStateOf<List<ConversationSummary>>(emptyList())
        private set
    var activeConversationId by mutableStateOf<String?>(null)
        private set
    var conversationTitle by mutableStateOf<String?>(null)
        private set

    /** MCP 总开关（运行期，默认开启） */
    var mcpEnabled by mutableStateOf(true)
        private set
    val mcpAvailable: Boolean
        get() = config.mcpServers.any { it.enabled && it.url.isNotBlank() }
    private var mcpResetPending = false
    private var conversationCreatedAt = 0L

    private data class HistorySnapshot(
        val id: String,
        val title: String,
        val createdAt: Long,
        val messages: List<ChatMessage>
    )

    private val historySaves = Channel<HistorySnapshot>(Channel.CONFLATED)

    fun captureScroll(index: Int, offset: Int, autoFollow: Boolean) {
        savedScroll = if (messages.isEmpty()) null else AiChatScrollSnapshot(index, offset, autoFollow)
    }

    // ------------------- 历史对话 -------------------

    private fun ensureActiveConversation(text: String, attachments: List<ChatAttachment>) {
        if (activeConversationId == null) {
            activeConversationId = AiConversationStore.newId()
            conversationCreatedAt = System.currentTimeMillis()
        }
        if (conversationTitle.isNullOrBlank()) {
            conversationTitle = titleFrom(text, attachments)
        }
        activeConversationId?.let { id ->
            scope.launch { withContext(Dispatchers.IO) { AiConversationStore.saveActiveId(id) } }
        }
    }

    private fun titleFrom(text: String, attachments: List<ChatAttachment>): String {
        val firstLine = text.lineSequence().firstOrNull()?.trim().orEmpty()
        return when {
            firstLine.isNotBlank() -> firstLine.take(50)
            attachments.isNotEmpty() -> attachments.first().name.take(50)
            else -> "新对话"
        }
    }

    /** 把当前消息快照排进后台串行保存队列 */
    private fun persistConversation() {
        val id = activeConversationId ?: return
        if (messages.isEmpty()) return
        val title = conversationTitle?.takeIf { it.isNotBlank() }
            ?: titleFrom(
                messages.firstOrNull { it.role == ChatRole.USER }?.text.orEmpty(),
                messages.firstOrNull { it.role == ChatRole.USER }?.attachments.orEmpty()
            )
        historySaves.trySend(
            HistorySnapshot(
                id = id,
                title = title,
                createdAt = conversationCreatedAt,
                messages = messages
            )
        )
    }

    /** 保存并脱离当前会话，之后回到「新对话」的空状态 */
    private fun detachActiveConversation() {
        persistConversation()
        activeConversationId = null
        conversationTitle = null
        conversationCreatedAt = 0L
        scope.launch { withContext(Dispatchers.IO) { AiConversationStore.saveActiveId(null) } }
    }

    fun refreshConversations() {
        scope.launch {
            conversations = withContext(Dispatchers.IO) { AiConversationStore.list() }
        }
    }

    fun openConversation(id: String) {
        if (busy) return
        persistConversation()
        scope.launch {
            val data = withContext(Dispatchers.IO) { AiConversationStore.loadConversation(id) }
            if (data == null) {
                postAlert("打开历史对话失败：文件不存在或已损坏。")
                return@launch
            }
            resetSessionOnly()
            messages = data.messages
            activeConversationId = data.id
            conversationTitle = data.title
            conversationCreatedAt = data.createdAt
            draftAttachments = emptyList()
            editingMessageId = null
            editingText = ""
            notice = null
            withContext(Dispatchers.IO) { AiConversationStore.saveActiveId(id) }
        }
    }

    fun deleteConversation(id: String) {
        if (busy) return
        scope.launch {
            withContext(Dispatchers.IO) { AiConversationStore.delete(id) }
            conversations = withContext(Dispatchers.IO) { AiConversationStore.list() }
            if (activeConversationId == id) {
                resetSessionOnly()
                messages = emptyList()
                activeConversationId = null
                conversationTitle = null
                conversationCreatedAt = 0L
                draftAttachments = emptyList()
                editingMessageId = null
                editingText = ""
                withContext(Dispatchers.IO) { AiConversationStore.saveActiveId(null) }
            }
        }
    }

    fun renameConversation(id: String, newTitle: String) {
        val title = newTitle.trim()
        if (title.isBlank()) return
        if (activeConversationId == id) {
            conversationTitle = title
            persistConversation()
        } else {
            scope.launch {
                withContext(Dispatchers.IO) {
                    val data = AiConversationStore.loadConversation(id) ?: return@withContext
                    AiConversationStore.save(id, title, data.createdAt, data.messages)
                }
                conversations = withContext(Dispatchers.IO) { AiConversationStore.list() }
            }
        }
    }

    fun clearAllConversations() {
        if (busy) return
        scope.launch {
            withContext(Dispatchers.IO) { AiConversationStore.clearAll() }
            conversations = emptyList()
            resetSessionOnly()
            messages = emptyList()
            activeConversationId = null
            conversationTitle = null
            conversationCreatedAt = 0L
            draftAttachments = emptyList()
            editingMessageId = null
            editingText = ""
        }
    }

    /** 配置写入串行化：只保留最新一份待写配置，避免快速操作把旧配置覆盖到新配置上 */
    private val configSaves = Channel<AiAppConfig>(Channel.CONFLATED)

    init {
        // 单消费者串行写盘；协程跑在应用作用域的桌面主调度器上，写盘切 IO，
        // 不要用 Dispatchers.Main（桌面端没有注册 Main 调度器，会直接抛异常）。
        scope.launch {
            for (cfg in configSaves) {
                val result = withContext(Dispatchers.IO) { saveAiConfig(cfg) }
                result.exceptionOrNull()?.let { error ->
                    postAlert("配置保存失败：${rawErrorMessage(error)}")
                }
            }
        }
        // 历史对话：加载列表，并在当前没有新对话时恢复上次打开的会话
        scope.launch {
            val list = withContext(Dispatchers.IO) { AiConversationStore.list() }
            conversations = list
            val activeId = withContext(Dispatchers.IO) { AiConversationStore.activeId() }
            if (activeId != null && messages.isEmpty() && activeConversationId == null) {
                val data = withContext(Dispatchers.IO) { AiConversationStore.loadConversation(activeId) }
                if (data != null && messages.isEmpty() && activeConversationId == null) {
                    messages = data.messages
                    activeConversationId = data.id
                    conversationTitle = data.title
                    conversationCreatedAt = data.createdAt
                    session = null
                    sessionSignature = null
                    sessionDeps = null
                }
            }
        }
        // 会话历史串行写入，并刷新列表
        scope.launch {
            for (snapshot in historySaves) {
                val result = withContext(Dispatchers.IO) {
                    AiConversationStore.save(
                        snapshot.id,
                        snapshot.title,
                        snapshot.createdAt,
                        snapshot.messages
                    )
                }
                result.exceptionOrNull()?.let { error ->
                    postAlert("历史保存失败：${rawErrorMessage(error)}")
                }
                conversations = withContext(Dispatchers.IO) { AiConversationStore.list() }
            }
        }
    }

    val activeModel: AiModelConfig? get() = config.activeModel()

    /** 当前是否启用思考（默认开启，由输入区开关统一管理） */
    val thinkingEnabled: Boolean get() = activeModel?.thinkingEnabled == true

    /** 该模型的提供商是否支持 thinking 参数（不支持时开关无意义，界面据此隐藏） */
    val thinkingSupported: Boolean get() = activeModel?.provider?.supportsThinking == true

    /** 生成过程中已接收的正文长度 */
    val receivedChars: Int get() = if (busy) messages.lastOrNull()?.text?.length ?: 0 else 0

    /** 生成过程中累计的思考字数（时间线上可能有多段思考） */
    val thinkingChars: Int
        get() = if (busy) {
            messages.lastOrNull()?.segments
                ?.filterIsInstance<ChatSegment.Thinking>()
                ?.sumOf { it.text.length } ?: 0
        } else {
            0
        }

    private fun nextId(): Long = idSeq++

    private fun nextAlertId(): Long = ++alertSeq

    private fun postAlert(message: String) {
        alert = AiAlert(nextAlertId(), message)
    }

    /** Snackbar 消费后清空；只有 id 仍然匹配才清，避免误清新提示 */
    fun dismissAlert(id: Long) {
        if (alert?.id == id) alert = null
    }

    /**
     * 保存配置。
     *
     * 是否为结构性变更由 [sessionSignature] 判断：
     * - 只改显示名称、新增/删除非当前模型 → 保留当前会话；
     * - 改当前模型、提示词、工具集、终端总开关 → 重置会话并清空消息（附提示）；
     * - API Key / 思考开关由 [saveApiKey] / [setThinkingEnabled] 以 keepSession 调用。
     */
    fun persist(newConfig: AiAppConfig, keepSession: Boolean = false) {
        val oldSignature = sessionSignature(config)
        val newSignature = sessionSignature(newConfig)
        val structural = !keepSession && oldSignature != newSignature
        config = newConfig
        saveConfigAsync(newConfig)
        if (structural) {
            val hadMessages = messages.isNotEmpty()
            detachActiveConversation()
            invalidateConversation(
                clearMessages = true,
                notice = if (hadMessages) "模型或工具配置已更改，已开始新对话。" else null
            )
        }
    }

    /** 切换「启用思考」：写入模型配置并即时生效，不重建会话 */
    fun setThinkingEnabled(enabled: Boolean) {
        val model = activeModel ?: return
        if (model.thinkingEnabled == enabled) return
        session?.setThinkingEnabled(enabled)
        persist(config.withModel(model.copy(thinkingEnabled = enabled)), keepSession = true)
    }

    /**
     * 保存 API Key（就地修改）：立即落盘；若改的正是当前会话使用的模型，
     * 则把新密钥同步给会话——下一个请求立即生效，且不丢对话历史。
     */
    fun saveApiKey(newConfig: AiAppConfig, modelId: String, plain: String) {
        // Key 保存可能来自一个较早的组合（关闭对话框时 flush）。只把目标模型的密文合并进
        // 当前配置，不要把整份旧 config 写回去，否则会覆盖其它模型刚发生的改动。
        val fresh = config.models.firstOrNull { it.id == modelId }
        val updated = newConfig.models.firstOrNull { it.id == modelId }
        if (fresh == null) return // 模型已经被删除：忽略迟到的密钥保存
        val merged = if (updated != null) {
            config.withModel(fresh.copy(apiKeyEnc = updated.apiKeyEnc))
        } else {
            config
        }
        if (updated != null && merged.activeModel()?.id == modelId) session?.setApiKey(plain)
        persist(merged, keepSession = true)
    }

    fun startNewConversation() {
        detachActiveConversation()
        invalidateConversation(clearMessages = true, notice = null)
    }

    /** 添加草稿附件；按路径/名称去重，避免重复选择同一个文件。 */
    fun addAttachments(files: List<ChatAttachment>) {
        if (files.isEmpty()) return
        val existing = draftAttachments.map { it.path ?: it.name }.toHashSet()
        draftAttachments = draftAttachments + files.filter { (it.path ?: it.name) !in existing }
    }

    fun removeAttachment(id: Long) {
        draftAttachments = draftAttachments.filterNot { it.id == id }
    }

    fun clearDraftAttachments() {
        draftAttachments = emptyList()
    }

    // ------------------- MCP 配置 -------------------

    fun updateMcpServers(servers: List<McpServer>) {
        persist(config.copy(mcpServers = servers))
        if (busy) mcpResetPending = true else resetSessionOnly()
    }

    fun setMcpEnabledState(enabled: Boolean) {
        if (mcpEnabled == enabled) return
        mcpEnabled = enabled
        if (busy) mcpResetPending = true else resetSessionOnly()
    }

    fun probeMcpServer(server: McpServer, onResult: (McpProbeResult) -> Unit) {
        scope.launch {
            val result = withContext(Dispatchers.IO) { mcpClient.probe(server) }
            onResult(result)
        }
    }

    // ------------------- 消息编辑 / 重新生成 -------------------

    fun startEditing(messageId: Long) {
        if (busy) return
        val message = messages.firstOrNull { it.id == messageId && it.role == ChatRole.USER } ?: return
        editingMessageId = messageId
        editingText = message.text
    }

    fun updateEditingText(newText: String) {
        editingText = newText
    }

    fun cancelEditing() {
        editingMessageId = null
        editingText = ""
    }

    /**
     * 保存用户消息的修改，截断其后所有消息并重新请求。
     *
     * 会话历史不能简单改字符串：旧 ChatSession 里还留着原消息和后续回答。
     * 这里丢弃旧 session，用截断后的可见消息重建一份干净的历史（工具调用本身不重放，
     * 只保留正文，和 OpenDroidChat 的 API 消息重建方式一致）。
     */
    fun saveEditedMessage(messageId: Long, deps: AiChatDeps) {
        if (busy) return
        val index = messages.indexOfFirst { it.id == messageId && it.role == ChatRole.USER }
        if (index < 0) return
        val original = messages[index]
        val newText = editingText.trim()
        if (newText.isBlank() && original.attachments.isEmpty()) return
        val prior = messages.take(index)
        val updated = original.copy(text = newText)
        messages = messages.take(index) + updated
        editingMessageId = null
        editingText = ""
        resetSessionOnly()
        startTurn(
            text = newText,
            deps = deps,
            appendUserMessage = false,
            attachments = updated.attachments,
            seedMessages = prior
        )
    }

    /** 重新生成一条助手消息：移除它及其后内容，保留对应提问并重新请求。 */
    fun regenerateMessage(messageId: Long, deps: AiChatDeps) {
        if (busy) return
        val index = messages.indexOfFirst { it.id == messageId && it.role == ChatRole.ASSISTANT }
        if (index < 0) return
        val userIndex = messages.subList(0, index).indexOfLast { it.role == ChatRole.USER }
        if (userIndex < 0) return
        val user = messages[userIndex]
        val prior = messages.take(userIndex)
        messages = messages.take(userIndex + 1)
        resetSessionOnly()
        startTurn(
            text = user.text,
            deps = deps,
            appendUserMessage = false,
            attachments = user.attachments,
            seedMessages = prior
        )
    }

    /** 用户主动停止生成（协程取消不算错误） */
    fun stop() {
        // 先让当前 turn 失效，再取消；旧协程的 finally 不会覆盖之后的新请求
        val wasBusy = busy
        val targetId = messages.lastOrNull { it.role == ChatRole.ASSISTANT }?.id
        activeTurn = null
        job?.cancel()
        job = null
        confirmDeferred?.complete(false)
        confirmDeferred = null
        pendingConfirm = null
        busy = false
        stage = Stage.IDLE
        stopTimer()
        messages = messages.map { message ->
            if (message.id == targetId && wasBusy) {
                // 即使一个 token 都没收到也保留这条回答，并用标记说明是用户主动停止
                message.copy(
                    streaming = false,
                    stoppedByUser = true,
                    segments = settlePendingToolCards(message.segments)
                )
            } else if (message.segments.any { it is ChatSegment.ToolCallSegment && it.phase.isPending }) {
                message.copy(
                    streaming = false,
                    segments = settlePendingToolCards(message.segments)
                )
            } else {
                message
            }
        }
        persistConversation()
    }

    /**
     * 让正在执行的工具「在执行时继续」：不再等待它跑完，
     * 由工具把「未完成」如实回报给模型（终端里的进程继续运行）。
     */
    fun continueRunningTool() {
        session?.requestContinue()
        notice = "已请求继续（任务仍在后台运行）"
    }

    /** 写操作确认框的结果 */
    fun resolveConfirm(allow: Boolean) {
        pendingConfirm = null
        confirmDeferred?.complete(allow)
        confirmDeferred = null
    }

    /**
     * 环境（包管理器 / 代理 / debug）变化：当前会话的 ToolEnv 已经固定，
     * 继续用旧环境会让工具绕开用户在设置里的选择，因此直接开始新对话并提示。
     */
    fun onEnvironmentChanged(deps: AiChatDeps) {
        val known = sessionDeps
        if (known != null && known != deps) {
            val hadMessages = messages.isNotEmpty()
            detachActiveConversation()
            invalidateConversation(
                clearMessages = true,
                notice = if (hadMessages) "包管理器或代理设置已更改，已开始新对话。" else null
            )
        }
        lastDeps = deps
    }

    fun send(deps: AiChatDeps) {
        val text = input.trim()
        val files = draftAttachments
        if ((text.isEmpty() && files.isEmpty()) || busy) return
        if (activeModel == null) {
            postAlert("尚未配置模型，请先点击「模型设置」添加一个模型。")
            return
        }
        input = ""
        draftAttachments = emptyList()
        startTurn(text = text, deps = deps, appendUserMessage = true, attachments = files)
    }

    /** 重试最后一条失败的回答（复用最后一条用户消息，不新建用户气泡） */
    fun retryLast(deps: AiChatDeps) {
        if (busy) return
        val lastUserIndex = messages.indexOfLast { it.role == ChatRole.USER }
        if (lastUserIndex < 0) return
        val user = messages[lastUserIndex]
        // 让会话历史回滚到这条用户消息之前，避免重试时把同一句话发送两遍
        session?.rollbackLastTurn()
        val prior = messages.take(lastUserIndex)
        messages = messages.take(lastUserIndex + 1)
        startTurn(
            text = user.text,
            deps = deps,
            appendUserMessage = false,
            attachments = user.attachments,
            // 重启/历史恢复后 session 为空：种子必须是「用户消息之前」的历史，
            // 否则 startTurn 会先种子化最后一条用户消息，runTurn 再发一次，造成重复。
            seedMessages = if (session == null) prior else null
        )
    }

    private fun startTurn(
        text: String,
        deps: AiChatDeps,
        appendUserMessage: Boolean,
        attachments: List<ChatAttachment> = emptyList(),
        seedMessages: List<ChatMessage>? = null
    ) {
        val model = activeModel ?: return
        if ((text.isBlank() && attachments.isEmpty()) || busy) return

        // 环境/配置在页面外被改过时，宁可先开新对话，也不要让界面与引擎各说各话
        val signature = sessionSignature(config)
        if (seedMessages == null && session != null && (sessionSignature != signature || sessionDeps != deps)) {
            val hadMessages = messages.isNotEmpty()
            invalidateConversation(
                clearMessages = hadMessages,
                notice = if (hadMessages) "环境设置已更改，已开始新对话。" else null
            )
        }

        lastDeps = deps
        if (appendUserMessage) ensureActiveConversation(text, attachments)
        // 从历史恢复/编辑后 session 为空：把当前可见历史作为新会话的初始上下文
        val resolvedSeed = seedMessages ?: if (session == null && messages.isNotEmpty()) messages else null
        if (appendUserMessage) {
            messages = messages + ChatMessage(
                id = nextId(),
                role = ChatRole.USER,
                text = text,
                attachments = attachments
            )
        }
        val assistantId = nextId()
        messages = messages + ChatMessage(id = assistantId, role = ChatRole.ASSISTANT, streaming = true)
        persistConversation()
        notice = null
        busy = true
        stage = Stage.PREPARING
        firstChunkMs = 0L
        chunkCount = 0

        val turn = ++turnSeq
        activeTurn = turn
        startTimer(turn)

        job = scope.launch {
            try {
                val current = ensureSession(model, deps, turn, resolvedSeed) ?: return@launch
                if (activeTurn != turn) return@launch
                stage = Stage.WAITING
                current.send(text, attachments).collect { event ->
                    if (activeTurn == turn) applyEvent(assistantId, event)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (activeTurn == turn) {
                    val message = rawErrorMessage(e)
                    messages = messages.updateMessage(assistantId) { it.copy(streaming = false, error = message) }
                }
            } finally {
                // 只有仍是当前 turn 时才收尾；旧 turn 不得覆盖新请求的 job/timer/busy
                if (activeTurn == turn) {
                    messages = messages.updateMessage(assistantId) { message ->
                        message.copy(
                            streaming = false,
                            segments = settlePendingToolCards(message.segments)
                        )
                    }
                    persistConversation()
                    busy = false
                    stage = Stage.IDLE
                    job = null
                    stopTimer()
                    activeTurn = null
                    if (mcpResetPending) {
                        mcpResetPending = false
                        resetSessionOnly()
                    }
                }
            }
        }
    }

    private suspend fun ensureSession(
        model: AiModelConfig,
        deps: AiChatDeps,
        turn: Long,
        seedMessages: List<ChatMessage>? = null
    ): ChatSession? {
        val signature = sessionSignature(config)
        if (seedMessages == null) {
            session?.let { existing ->
                if (sessionSignature == signature && sessionDeps == deps) {
                    // ChatSession 跨轮复用，确认回调必须换成当前 turn，
                    // 否则旧 turn token 会让本轮确认立刻被判失效并自动拒绝。
                    existing.updateConfirmHandler { call -> requestConfirm(turn, call).await() }
                    return existing
                }
            }
        }

        // 用当前配置的快照构建；构建过程放 IO，赋值回主线程，避免跨线程发布未完成对象
        val cfg = config
        val mcpOn = mcpEnabled
        val created = withContext(Dispatchers.IO) {
            val apiKey = SecretStore.unprotect(model.apiKeyEnc)
            val env = try {
                EnvironmentSummary.build(deps.manager)
            } catch (_: Exception) {
                ""
            }
            val specs = ToolDispatcher.enabledSpecs(
                toolsEnabled = model.toolsEnabled,
                disabled = model.disabledTools.toSet(),
                shellEnabled = cfg.shellToolEnabled
            )
            val toolEnv = ToolEnv(
                manager = deps.manager,
                useProxy = deps.useProxy,
                proxyUrl = deps.proxyUrl,
                isDebug = deps.isDebug,
                confirm = { call -> requestConfirm(turn, call).await() }
            )
            val mcpBindings = mutableListOf<McpBinding>()
            val usedNames = mutableSetOf<String>()
            cfg.mcpServers.filter { mcpOn && it.enabled && it.url.isNotBlank() }.forEach { server ->
                mcpClient.listTools(server).forEach { tool ->
                    val exposed = mcpExposedName(server, tool, usedNames)
                    val spec = ToolSpec(
                        name = exposed,
                        description = "[MCP ${server.name}] " + tool.description,
                        runningHint = "调用 MCP 工具 " + server.name + "/" + tool.name,
                        inputSchema = tool.inputSchema
                    )
                    mcpBindings += McpBinding(server, tool, exposed, spec)
                }
            }
            ToolDispatcher.registerDynamicSpecs(mcpBindings.map { it.spec })
            ChatSession(
                model = model,
                apiKey = apiKey,
                specs = specs,
                toolEnv = toolEnv,
                envSummary = env,
                initialHistory = seedMessages?.let { buildSeedHistory(it) }.orEmpty(),
                mcpBindings = mcpBindings,
                mcpClient = mcpClient
            )
        }
        if (activeTurn != turn) return null
        session = created
        sessionSignature = signature
        sessionDeps = deps
        return created
    }

    /**
     * 把截断后的可见消息转成 API 历史：用户消息保留附件代码块，助手消息拼接
     * 中间正文分段与最终回答；工具调用本身不重放（与 OpenDroidChat 重建方式一致）。
     */
    private fun buildSeedHistory(messages: List<ChatMessage>): List<LlmMessage> =
        messages.mapNotNull { message ->
            when (message.role) {
                ChatRole.USER -> LlmMessage(
                    role = "user",
                    content = buildUserMessageText(message.text, message.attachments)
                )

                ChatRole.ASSISTANT -> {
                    val parts = buildList {
                        message.segments.filterIsInstance<ChatSegment.Text>().forEach {
                            if (it.text.isNotBlank()) add(it.text)
                        }
                        if (message.text.isNotBlank()) add(message.text)
                    }
                    parts.joinToString("\n\n").trim()
                        .takeIf { it.isNotBlank() }
                        ?.let { LlmMessage(role = "assistant", content = it) }
                }
            }
        }

    private fun applyEvent(assistantId: Long, event: ChatEvent) {
        when (event) {
            ChatEvent.RequestStarted -> {
                stage = Stage.WAITING
                firstChunkMs = 0L
                chunkCount = 0
            }

            is ChatEvent.Update -> {
                if (event.chunks > 0) {
                    stage = Stage.STREAMING
                    firstChunkMs = event.firstChunkMs
                    chunkCount = event.chunks
                }
                messages = messages.updateMessage(assistantId) {
                    it.copy(text = event.text, segments = event.segments, streaming = true)
                }
            }

            is ChatEvent.Failed -> {
                messages = messages.updateMessage(assistantId) {
                    it.copy(streaming = false, error = event.message)
                }
            }

            is ChatEvent.Finished -> if (event.notice != null) notice = event.notice
        }
    }

    /** 写操作确认：由 ChatSession 在 IO 线程发起；界面弹框后通过 [resolveConfirm] 回填 */
    private fun requestConfirm(turn: Long, call: ToolCall): CompletableDeferred<Boolean> {
        val deferred = CompletableDeferred<Boolean>()
        // 切回主线程写 Compose 状态，并检查该 turn 是否还有效
        scope.launch {
            if (activeTurn != turn || !busy) {
                deferred.complete(false)
                return@launch
            }
            confirmDeferred?.complete(false)
            confirmDeferred = deferred
            pendingConfirm = call
        }
        return deferred
    }

    private fun startTimer(turn: Long) {
        stopTimer()
        elapsedMs = 0
        timerJob = scope.launch {
            while (activeTurn == turn) {
                delay(200.milliseconds)
                if (activeTurn == turn) elapsedMs += 200
            }
        }
    }

    private fun stopTimer() {
        timerJob?.cancel()
        timerJob = null
    }

    /** 只丢弃会话与当前生成，不动消息/草稿（编辑、重生成后重建 session 用） */
    private fun resetSessionOnly() {
        activeTurn = null
        job?.cancel()
        job = null
        confirmDeferred?.complete(false)
        confirmDeferred = null
        pendingConfirm = null
        session = null
        sessionSignature = null
        sessionDeps = null
        savedScroll = null
        busy = false
        stage = Stage.IDLE
        stopTimer()
    }

    private fun invalidateConversation(clearMessages: Boolean, notice: String?) {
        resetSessionOnly()
        if (clearMessages) messages = emptyList()
        draftAttachments = emptyList()
        editingMessageId = null
        editingText = ""
        this.notice = notice
    }

    private fun saveConfigAsync(cfg: AiAppConfig) {
        // CONFLATED：写盘期间连续改动只保留最新一份，最终落盘的一定是最新配置
        configSaves.trySend(cfg)
    }

    /**
     * 会话签名：只包含会影响系统提示 / 工具集 / 请求地址的字段。
     * displayName、API Key、thinkingEnabled 不在此列（它们可以保留会话）。
     */
    private fun sessionSignature(cfg: AiAppConfig): String {
        val model = cfg.activeModel() ?: return "none|${cfg.shellToolEnabled}"
        return buildString {
            append(cfg.shellToolEnabled).append('|')
            append(model.id).append('|')
            append(model.provider.name).append('|')
            append(model.modelName).append('|')
            append(model.baseUrl).append('|')
            append(model.systemPrompt).append('|')
            append(model.useStream).append('|')
            append(model.toolsEnabled).append('|')
            append(model.disabledTools.joinToString(",")).append('|')
            append(model.confirmWriteOps)
        }
    }
}

/** 只替换指定 id 的那条消息 */
private fun List<ChatMessage>.updateMessage(
    id: Long,
    transform: (ChatMessage) -> ChatMessage
): List<ChatMessage> = map { if (it.id == id) transform(it) else it }

/**
 * 把仍处于挂起阶段的工具卡片落定为失败。
 * 界面靠 [ChatSegment.ToolCallSegment.phase] 决定是否转圈，挂起态残留 = 永久转圈。
 */
private fun settlePendingToolCards(segments: List<ChatSegment>): List<ChatSegment> =
    segments.map { segment ->
        if (segment is ChatSegment.ToolCallSegment && segment.phase.isPending) {
            segment.copy(
                phase = ToolPhase.FAILED,
                result = segment.result ?: ToolResult("已停止，未执行完成。", isError = true)
            )
        } else {
            segment
        }
    }
