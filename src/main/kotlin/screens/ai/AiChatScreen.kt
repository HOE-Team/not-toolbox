// SPDX-FileCopyrightText: ©2026 HOE Team
// SPDX-License-Identifier: GPL-3.0-only
//
// Project: NOT Toolbox
// Based on: NNETB (©2026 HOE Team, MIT License) and NNETB-For-Linux (©2026 HOE Team, GPL-3.0 License)
// License: GPL-3.0 (see LICENSE file for details)
//
// AI 助手页：只做接线（收集状态、转发意图），具体渲染见同包的其它文件

package screens.ai

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import components.MaterialSymbols
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import utils.PackageManagerType
import utils.PackageManagerUtils
import utils.ai.ChatSegment
import utils.ai.ToolPhase
import utils.ai.copyText
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.util.Locale

/**
 * AI 助手页。
 *
 * - 状态与对话编排在 [AiChatState]：由 MainApp 持有（应用级），**本页不创建**，
 *   因此切到其它页面再回来对话仍在，生成中的请求也不会被取消
 * - 模型配置写入 config/ai_config.json（API Key 仅以密文落盘）
 * - 写操作类工具执行前弹出确认框
 */
@Composable
fun AiScreen(
    state: AiChatState,
    selectedPackageManager: PackageManagerType,
    useProxy: Boolean,
    proxyUrl: String,
    isDebug: Boolean,
    onNavigateToTerminal: () -> Unit = {}
) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }
    val snackbarHostState = remember { SnackbarHostState() }
    var inputBarHeight by remember { mutableStateOf(0.dp) }
    val density = LocalDensity.current

    // 一次性提示（配置保存失败、未配置模型等）按 id 消费，避免切页回来重复弹
    LaunchedEffect(state.alert?.id) {
        val alert = state.alert ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(
            message = alert.message,
            duration = SnackbarDuration.Long
        )
        state.dismissAlert(alert.id)
    }

    /** 实际生效的包管理器（未显式选择时自动检测；首次探测一次，之后命中进程级缓存） */
    val deps = remember(selectedPackageManager, useProxy, proxyUrl, isDebug) {
        AiChatDeps(
            manager = if (selectedPackageManager != PackageManagerType.UNKNOWN) {
                selectedPackageManager
            } else {
                PackageManagerUtils.detectPackageManager()
            },
            useProxy = useProxy,
            proxyUrl = proxyUrl,
            isDebug = isDebug
        )
    }

    // 包管理器/代理变化时，旧会话的 ToolEnv 已经固定；通知状态层开始新对话
    LaunchedEffect(deps) {
        state.onEnvironmentChanged(deps)
    }

    // ---- 吸底滚动 ----
    // 离开页面前的滚动位置保存在状态层，回来时恢复阅读位置；跟随状态同理。
    val initialScroll = remember { state.savedScroll }
    var autoFollow by remember { mutableStateOf(initialScroll?.autoFollow ?: true) }
    var programmaticScroll by remember { mutableStateOf(false) }
    val latestAutoFollow by rememberUpdatedState(autoFollow)
    LaunchedEffect(Unit) {
        val saved = initialScroll ?: return@LaunchedEffect
        if (!saved.autoFollow && saved.index >= 0) {
            try {
                // 等 LazyColumn 至少布局到保存的索引，再恢复位置
                snapshotFlow { listState.layoutInfo.totalItemsCount > saved.index }.first { it }
                programmaticScroll = true
                listState.scrollToItem(saved.index, saved.offset)
            } catch (_: Exception) {
                // 列表还没完成布局；此时回到顶部总比强行跳到底部好
            } finally {
                programmaticScroll = false
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            state.captureScroll(
                index = listState.firstVisibleItemIndex,
                offset = listState.firstVisibleItemScrollOffset,
                autoFollow = latestAutoFollow
            )
        }
    }

    var userScrollActive by remember { mutableStateOf(false) }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
            if (scrolling) {
                // 只有用户手势才停止跟随；程序化 scrollToItem 也会短暂置 true
                if (!programmaticScroll) {
                    userScrollActive = true
                    autoFollow = false
                }
            } else if (userScrollActive) {
                // 用户这次滚动结束后，只有回到最底部才恢复跟随
                userScrollActive = false
                autoFollow = !listState.canScrollForward
            }
        }
    }
    LaunchedEffect(state.messages, state.busy, autoFollow) {
        if (autoFollow && state.messages.isNotEmpty()) {
            try {
                programmaticScroll = true
                listState.scrollToItem(state.messages.lastIndex, Int.MAX_VALUE)
            } catch (_: Exception) {
                // 布局竞态，下一次更新会再滚
            } finally {
                programmaticScroll = false
            }
        }
    }
    LaunchedEffect(state.messages.isEmpty()) {
        if (state.messages.isEmpty()) autoFollow = true
    }
    // 离开 AI 页时收起浮层，避免切回来时抽屉/对话框仍处于打开状态
    DisposableEffect(Unit) {
        onDispose {
            state.historyOpen = false
            state.modelDialogOpen = false
            state.mcpDialogOpen = false
        }
    }

    // 顶栏现在由 AppScaffold 渲染，滚动状态提升到 AiChatState
    LaunchedEffect(listState) {
        snapshotFlow {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0
        }.collect { state.headerScrolled = it }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            val model = state.activeModel
            if (model == null) {
                // 尚未配置模型：整页只保留空状态提示
                AiEmptyState(
                    configured = false,
                    onAddModel = { state.modelDialogOpen = true },
                    onSuggestion = {}
                )
            } else {
                AiNotices(state)

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    if (state.messages.isEmpty()) {
                        AiEmptyState(
                            configured = true,
                            onAddModel = {},
                            onSuggestion = { suggestion ->
                                state.input = suggestion
                                runCatching { focusRequester.requestFocus() }
                            }
                        )
                    } else {
                        AiMessageList(
                            messages = state.messages,
                            listState = listState,
                            isGenerating = state.busy,
                            editingMessageId = state.editingMessageId,
                            editingText = state.editingText,
                            onEditTextChange = { state.updateEditingText(it) },
                            onSaveEdit = { id ->
                                autoFollow = true
                                state.saveEditedMessage(id, deps)
                            },
                            onCancelEdit = { state.cancelEditing() },
                            onEdit = { state.startEditing(it) },
                            onRegenerate = { id ->
                                autoFollow = true
                                state.regenerateMessage(id, deps)
                            },
                            onCopy = { message ->
                                val text = message.copyText()
                                if (text.isNotBlank()) {
                                    runCatching {
                                        Toolkit.getDefaultToolkit().systemClipboard.setContents(
                                            StringSelection(text),
                                            null
                                        )
                                    }
                                }
                            },
                            onNavigateToTerminal = onNavigateToTerminal,
                            onContinue = { state.continueRunningTool() },
                            onRetry = {
                                autoFollow = true
                                state.retryLast(deps)
                            }
                        )
                    }

                    if (!autoFollow && state.messages.isNotEmpty()) {
                        SmallFloatingActionButton(
                            onClick = {
                                autoFollow = true
                                scope.launch {
                                    try {
                                        programmaticScroll = true
                                        listState.scrollToItem(state.messages.lastIndex, Int.MAX_VALUE)
                                    } finally {
                                        programmaticScroll = false
                                    }
                                }
                            },
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(16.dp),
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                        ) {
                            Icon(
                                MaterialSymbols.KeyboardArrowDown,
                                contentDescription = "回到底部"
                            )
                        }
                    }
                }

                if (state.busy) {
                    AiProgressRow(state)
                }

                // 编辑已发送消息时隐藏底部输入栏，避免屏幕上同时出现两个输入框
                if (state.editingMessageId == null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onSizeChanged { size ->
                                inputBarHeight = with(density) { size.height.toDp() }
                            }
                    ) {
                        AiInputBar(
                            value = state.input,
                            onValueChange = { state.input = it },
                            onSend = {
                                autoFollow = true
                                state.send(deps)
                            },
                            onStop = { state.stop() },
                            busy = state.busy,
                            thinkingEnabled = state.thinkingEnabled,
                            thinkingSupported = state.thinkingSupported,
                            onThinkingEnabledChange = { state.setThinkingEnabled(it) },
                            mcpAvailable = state.mcpAvailable,
                            mcpEnabled = state.mcpEnabled,
                            mcpServerCount = state.config.mcpServers.count { it.enabled && it.url.isNotBlank() },
                            onMcpEnabledChange = { state.setMcpEnabledState(it) },
                            attachments = state.draftAttachments,
                            onAddAttachment = {
                                scope.launch {
                                    val files = withContext(Dispatchers.IO) { pickTextAttachments() }
                                    state.addAttachments(files)
                                }
                            },
                            onRemoveAttachment = { state.removeAttachment(it) },
                            focusRequester = focusRequester
                        )
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 16.dp)
                .padding(
                    top = 16.dp,
                    bottom = if (state.activeModel != null) inputBarHeight + 16.dp else 24.dp
                )
        ) { data ->
            Snackbar(
                snackbarData = data,
                shape = MaterialTheme.shapes.large,
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                actionColor = MaterialTheme.colorScheme.onErrorContainer
            )
        }

        if (state.historyOpen) {
            AiHistoryDrawer(
                conversations = state.conversations,
                activeId = state.activeConversationId,
                onDismiss = { state.historyOpen = false },
                onOpen = { id ->
                    state.historyOpen = false
                    autoFollow = true
                    state.openConversation(id)
                },
                onNewConversation = {
                    state.historyOpen = false
                    autoFollow = true
                    state.startNewConversation()
                },
                onDelete = { state.deleteConversation(it) },
                onRename = { id, title -> state.renameConversation(id, title) },
                onOpenSettings = {
                    state.historyOpen = false
                    state.modelDialogOpen = true
                },
                onOpenMcp = {
                    state.historyOpen = false
                    state.mcpDialogOpen = true
                },
                onClearAll = {
                    autoFollow = true
                    state.clearAllConversations()
                }
            )
        }
    }

    if (state.modelDialogOpen) {
        AiModelDialog(
            config = state.config,
            onConfigChange = { state.persist(it) },
            onSaveKey = { cfg, modelId, plain -> state.saveApiKey(cfg, modelId, plain) },
            onDismiss = { state.modelDialogOpen = false }
        )
    }

    if (state.mcpDialogOpen) {
        AiMcpDialog(
            config = state.config,
            onConfigChange = { state.updateMcpServers(it.mcpServers) },
            onProbe = { server, callback -> state.probeMcpServer(server, callback) },
            onDismiss = { state.mcpDialogOpen = false }
        )
    }

    state.pendingConfirm?.let { call ->
        AiConfirmDialog(
            call = call,
            onAllow = { state.resolveConfirm(true) },
            onDeny = { state.resolveConfirm(false) }
        )
    }
}

/** 顶部通知条：只展示非错误类 notice */
@Composable
private fun AiNotices(state: AiChatState) {
    state.notice?.let { text ->
        AiNoticeRow(
            text = text,
            container = MaterialTheme.colorScheme.secondaryContainer,
            content = MaterialTheme.colorScheme.onSecondaryContainer,
            onDismiss = { state.notice = null }
        )
    }
}

@Composable
private fun AiNoticeRow(
    text: String,
    container: Color,
    content: Color,
    onDismiss: () -> Unit
) {
    Surface(
        color = container,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = text,
                color = content,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onDismiss) {
                Text("关闭", color = content)
            }
        }
    }
}

/**
 * 空状态。
 * - 尚未配置模型：只显示空状态图标、说明与「添加一个模型」按钮
 * - 已配置但还没开始对话：显示助手图标与用法提示
 */
private data class EmptySuggestion(val icon: ImageVector, val text: String)

private val EMPTY_SUGGESTIONS = listOf(
    EmptySuggestion(MaterialSymbols.Settings, "看看这台电脑的系统状态：CPU、内存、磁盘和网络"),
    EmptySuggestion(MaterialSymbols.Storage, "列出我已经安装的软件包"),
    EmptySuggestion(MaterialSymbols.Refresh, "检查一下有哪些软件包可以更新"),
    EmptySuggestion(MaterialSymbols.Search, "帮我搜索一个软件包，看看它是否已安装")
)

@Composable
private fun AiEmptyState(
    configured: Boolean,
    onAddModel: () -> Unit,
    onSuggestion: (String) -> Unit
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val viewportHeight = maxHeight
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = viewportHeight)
                .padding(horizontal = 24.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .background(
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(18.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (configured) MaterialSymbols.Robot2 else MaterialSymbols.BrightnessEmpty,
                    contentDescription = null,
                    modifier = Modifier.size(26.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
            }

            Spacer(modifier = Modifier.height(18.dp))

            Text(
                text = if (configured) "需要我帮你处理什么？" else "还没有配置任何模型",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = if (configured) {
                    "查系统状态、管理软件包、检查更新，或者直接问我该装什么"
                } else {
                    "添加一个 OpenAI 兼容的模型后即可开始对话。\nAPI Key 会加密保存在 config/ai_config.json，不会明文落盘。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            if (!configured) {
                Spacer(modifier = Modifier.height(22.dp))
                Button(onClick = onAddModel, shape = CircleShape) {
                    Icon(MaterialSymbols.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("添加一个模型")
                }
            } else {
                Spacer(modifier = Modifier.height(26.dp))
                Text(
                    text = "试试这些操作",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (row in EMPTY_SUGGESTIONS.chunked(2)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            row.forEach { suggestion ->
                                EmptySuggestionCard(
                                    suggestion = suggestion,
                                    onClick = { onSuggestion(suggestion.text) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (row.size == 1) Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptySuggestionCard(
    suggestion: EmptySuggestion,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.97f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "EmptySuggestionScale"
    )
    Surface(
        modifier = modifier
            .heightIn(min = 92.dp)
            .scale(scale)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick
            ),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Icon(
                imageVector = suggestion.icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = suggestion.text,
                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * 生成中的实时进度条。分阶段显示，便于「一眼定位慢在哪」：
 * - 准备会话：请求还没发出去
 * - 等待首字：请求已发出，尚未收到任何分块
 * - 流式接收：已收到首字
 * - 执行工具：当前最后一个时间线节点是待执行的工具卡
 *
 * 这些字段都在**本 Composable 内部**读取，因此 200ms 的计时刷新只会重组这一行。
 */
@Composable
private fun AiProgressRow(state: AiChatState) {
    val lastTool = state.messages.lastOrNull()?.segments?.lastOrNull() as? ChatSegment.ToolCallSegment
    val pendingTool = lastTool?.takeIf { it.phase.isPending }
    val seconds = String.format(Locale.US, "%.1f", state.elapsedMs / 1000.0)
    val detail = if (pendingTool != null) {
        buildString {
            append("执行工具 ").append(pendingTool.call.tool)
            when (pendingTool.phase) {
                ToolPhase.AWAITING_ARGS -> append(" · 生成参数")
                ToolPhase.QUEUED -> append(" · 排队中")
                ToolPhase.AWAITING_CONFIRM -> append(" · 等待确认")
                ToolPhase.RUNNING -> append(" · 运行中")
                else -> Unit
            }
        }
    } else {
        buildString {
            when (state.stage) {
                AiChatState.Stage.PREPARING -> append("准备会话…")
                AiChatState.Stage.WAITING -> append("已等待 ").append(seconds).append("s · 等待首字")
                AiChatState.Stage.STREAMING -> {
                    val first = String.format(Locale.US, "%.1f", state.firstChunkMs / 1000.0)
                    append("首字 ").append(first).append("s · 分块 ").append(state.chunkCount)
                    if (state.thinkingChars > 0) append(" · 思考中 ").append(state.thinkingChars).append(" 字")
                    if (state.receivedChars > 0) append(" · 正文 ").append(state.receivedChars).append(" 字")
                }
                AiChatState.Stage.IDLE -> append("已等待 ").append(seconds).append("s")
            }
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 2.dp)
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = detail,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
