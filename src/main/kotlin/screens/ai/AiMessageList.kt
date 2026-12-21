// SPDX-FileCopyrightText: ©2026 HOE Team
// SPDX-License-Identifier: GPL-3.0-only
//
// Project: NOT Toolbox
// Based on: NNETB (©2026 HOE Team, MIT License) and NNETB-For-Linux (©2026 HOE Team, GPL-3.0 License)
// License: GPL-3.0 (see LICENSE file for details)
//
// 消息列表：用户消息、助手时间线、复制/编辑/重新生成/停止说明/附件

package screens.ai

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import components.MarkdownText
import components.MaterialSymbols
import kotlinx.coroutines.delay
import utils.ai.ChatAttachment
import utils.ai.ChatMessage
import utils.ai.ChatRole
import utils.ai.ChatSegment
import utils.ai.ToolDanger
import utils.ai.ToolDispatcher

/** 消息列表：用户消息是普通气泡，助手消息是时间线 */
@Composable
internal fun AiMessageList(
    messages: List<ChatMessage>,
    listState: LazyListState,
    isGenerating: Boolean,
    editingMessageId: Long?,
    editingText: String,
    onEditTextChange: (String) -> Unit,
    onSaveEdit: (Long) -> Unit,
    onCancelEdit: () -> Unit,
    onEdit: (Long) -> Unit,
    onRegenerate: (Long) -> Unit,
    onCopy: (ChatMessage) -> Unit,
    onNavigateToTerminal: () -> Unit,
    onContinue: () -> Unit,
    onRetry: () -> Unit
) {
    var revealedId by rememberSaveable { mutableStateOf(0L) }
    val latestUserIndex = messages.indexOfLast { it.role == ChatRole.USER }
    val latestAssistantIndex = messages.indexOfLast { it.role == ChatRole.ASSISTANT }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        itemsIndexed(messages, key = { _, message -> message.id }) { index, message ->
            AiMessageBubble(
                message = message,
                isLatestInRole = index == latestUserIndex || index == latestAssistantIndex,
                actionsRevealed = revealedId == message.id,
                onToggleActions = {
                    revealedId = if (revealedId == message.id) 0L else message.id
                },
                isGenerating = isGenerating,
                isEditing = editingMessageId == message.id,
                editingText = if (editingMessageId == message.id) editingText else "",
                onEditTextChange = onEditTextChange,
                onSaveEdit = { onSaveEdit(message.id) },
                onCancelEdit = onCancelEdit,
                onEdit = { onEdit(message.id) },
                onRegenerate = { onRegenerate(message.id) },
                onCopy = { onCopy(message) },
                canRetry = index == messages.lastIndex,
                onNavigateToTerminal = onNavigateToTerminal,
                onContinue = onContinue,
                onRetry = onRetry
            )
        }
    }
}

@Composable
private fun AiMessageBubble(
    message: ChatMessage,
    isLatestInRole: Boolean,
    actionsRevealed: Boolean,
    onToggleActions: () -> Unit,
    isGenerating: Boolean,
    isEditing: Boolean,
    editingText: String,
    onEditTextChange: (String) -> Unit,
    onSaveEdit: () -> Unit,
    onCancelEdit: () -> Unit,
    onEdit: () -> Unit,
    onRegenerate: () -> Unit,
    onCopy: () -> Unit,
    canRetry: Boolean,
    onNavigateToTerminal: () -> Unit,
    onContinue: () -> Unit,
    onRetry: () -> Unit
) {
    val isUser = message.role == ChatRole.USER
    val showActions = !isEditing && !message.streaming && !isGenerating &&
        (isLatestInRole || actionsRevealed)
    val gestureModifier = if (!isEditing && !message.streaming) {
        Modifier.pointerInput(message.id) {
            detectTapGestures(onTap = { onToggleActions() })
        }
    } else {
        Modifier
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
    ) {
        Text(
            text = if (isUser) "你" else "AI 助手",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(4.dp))

        Box(
            modifier = Modifier.fillMaxWidth().then(gestureModifier),
            contentAlignment = if (isUser) Alignment.TopEnd else Alignment.TopStart
        ) {
            if (isUser) {
                if (isEditing) {
                    AiUserEditor(
                        text = editingText,
                        onTextChange = onEditTextChange,
                        onSave = onSaveEdit,
                        onCancel = onCancelEdit,
                        attachments = message.attachments
                    )
                } else if (message.text.isNotBlank() || message.attachments.isNotEmpty()) {
                    AiTextBubble(
                        text = message.text,
                        streaming = false,
                        isUser = true,
                        attachments = message.attachments
                    )
                }
            } else {
                val nodes = remember(message.segments, message.text, message.streaming) {
                    message.segments.filter { segment ->
                        when (segment) {
                            is ChatSegment.Thinking -> segment.text.isNotBlank()
                            is ChatSegment.Text -> segment.text.isNotBlank()
                            is ChatSegment.ToolCallSegment -> true
                        }
                    }
                }
                val bubbleVisible = message.text.isNotBlank() || message.streaming
                if (nodes.isNotEmpty() || bubbleVisible) {
                    AiTimeline(
                        message = message,
                        nodes = nodes,
                        bubbleVisible = bubbleVisible,
                        onNavigateToTerminal = onNavigateToTerminal,
                        onContinue = onContinue
                    )
                }
                if (message.stoppedByUser) {
                    StoppedNotice(modifier = Modifier.padding(top = 8.dp))
                }
                if (message.error != null) {
                    Spacer(modifier = Modifier.height(if (nodes.isEmpty() && !bubbleVisible) 0.dp else 8.dp))
                    AiErrorBubble(
                        message = message.error,
                        canRetry = canRetry,
                        onRetry = onRetry
                    )
                }
            }
        }

        if (showActions) {
            MessageActions(
                isUser = isUser,
                isError = message.error != null,
                onCopy = onCopy,
                onEdit = onEdit,
                onRegenerate = onRegenerate,
                isUserAligned = isUser
            )
        }
    }
}

/** 操作栏：复制对所有消息开放；编辑只对用户消息；重新生成只对助手消息。 */
@Composable
private fun MessageActions(
    isUser: Boolean,
    isError: Boolean,
    onCopy: () -> Unit,
    onEdit: () -> Unit,
    onRegenerate: () -> Unit,
    isUserAligned: Boolean
) {
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1600)
            copied = false
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
        horizontalArrangement = if (isUserAligned) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically
    ) {
        TextButton(
            onClick = {
                onCopy()
                copied = true
            }
        ) {
            Icon(
                imageVector = if (copied) MaterialSymbols.Check else MaterialSymbols.ContentCopy,
                contentDescription = null,
                modifier = Modifier.size(15.dp),
                tint = if (copied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = if (copied) "已复制" else "复制",
                style = MaterialTheme.typography.labelSmall
            )
        }
        if (!isUser) {
            if (!isError) {
                TextButton(onClick = onRegenerate) {
                    Icon(MaterialSymbols.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(5.dp))
                    Text("重新生成", style = MaterialTheme.typography.labelSmall)
                }
            }
        } else {
            TextButton(onClick = onEdit) {
                Icon(MaterialSymbols.Edit, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(modifier = Modifier.width(5.dp))
                Text("编辑", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

/**
 * 用户消息编辑态。
 *
 * 编辑已完成消息时不再显示底部输入栏（由 AiScreen 控制），避免屏幕上同时出现两个输入框。
 */
@Composable
private fun AiUserEditor(
    text: String,
    onTextChange: (String) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit,
    attachments: List<ChatAttachment>
) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }
    Surface(
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomEnd = 8.dp, bottomStart = 24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.widthIn(max = 760.dp)
    ) {
        Column(modifier = Modifier.padding(start = 14.dp, end = 10.dp, top = 10.dp, bottom = 4.dp)) {
            BasicTextField(
                value = text,
                onValueChange = onTextChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 40.dp)
                    .focusRequester(focusRequester),
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                    lineHeight = 22.sp
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                maxLines = 8
            )
            if (attachments.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                AttachmentRow(attachments = attachments)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onCancel) { Text("取消", style = MaterialTheme.typography.labelMedium) }
                TextButton(onClick = onSave, enabled = text.isNotBlank() || attachments.isNotEmpty()) {
                    Text("保存并重新发送", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

/** 用户消息附件：横向滚动，避免窄窗口把气泡撑破。 */
@Composable
internal fun AttachmentRow(attachments: List<ChatAttachment>) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        attachments.forEach { file ->
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                modifier = Modifier.heightIn(max = 30.dp)
            ) {
                Text(
                    text = file.name,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }
    }
}

/** 时间线节点配色：思考用主题色；工具按 只读 / 写操作 / 出错 区分 */
@Composable
internal fun timelineAccent(segment: ChatSegment): Color {
    if (segment !is ChatSegment.ToolCallSegment) return MaterialTheme.colorScheme.primary
    val spec = remember(segment.call.tool) { ToolDispatcher.specOf(segment.call.tool) }
    val isWrite = spec != null && spec.danger != ToolDanger.READ
    val isError = segment.result?.isError == true || spec == null
    return when {
        isError -> MaterialTheme.colorScheme.error
        isWrite -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
    }
}

/**
 * 助手回答的线性时间线：分段按发生顺序自上而下排列，正文作为最后一个节点。
 */
@Composable
private fun AiTimeline(
    message: ChatMessage,
    nodes: List<ChatSegment>,
    bubbleVisible: Boolean,
    onNavigateToTerminal: () -> Unit,
    onContinue: () -> Unit
) {
    val railVisible = nodes.isNotEmpty()

    Column(modifier = Modifier.fillMaxWidth()) {
        nodes.forEachIndexed { index, segment ->
            AiTimelineNode(
                order = index + 1,
                accent = timelineAccent(segment),
                rail = railVisible,
                showTopLine = railVisible && index > 0,
                showBottomLine = railVisible && (index < nodes.size - 1 || bubbleVisible)
            ) {
                when (segment) {
                    is ChatSegment.Thinking -> AiThinkingBlock(
                        text = segment.text,
                        autoExpand = segment.streaming && message.text.isBlank()
                    )

                    is ChatSegment.Text -> AiTextBubble(
                        text = segment.text,
                        streaming = false,
                        isUser = false
                    )

                    is ChatSegment.ToolCallSegment -> AiToolCallBlock(
                        segment = segment,
                        onNavigateToTerminal = onNavigateToTerminal,
                        onContinue = onContinue
                    )
                }
            }
        }

        if (bubbleVisible) {
            AiTimelineNode(
                order = nodes.size + 1,
                accent = MaterialTheme.colorScheme.primary,
                rail = railVisible,
                showTopLine = railVisible,
                showBottomLine = false
            ) {
                AiTextBubble(
                    text = message.text,
                    streaming = message.streaming,
                    isUser = false
                )
            }
        }
    }
}

/**
 * 时间线上的一个节点：左侧是竖线与序号圆点，右侧是卡片内容。
 */
@Composable
private fun AiTimelineNode(
    order: Int,
    accent: Color,
    rail: Boolean,
    showTopLine: Boolean,
    showBottomLine: Boolean,
    content: @Composable () -> Unit
) {
    val railWidth = 30.dp
    val badgeSize = 18.dp
    val badgeTop = 12.dp
    val lineColor = MaterialTheme.colorScheme.outlineVariant
    val badgeFill = MaterialTheme.colorScheme.background

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .drawBehind {
                if (!rail) return@drawBehind
                val centerX = railWidth.toPx() / 2f
                val lineWidth = 2.dp.toPx()
                val badgeBottom = (badgeTop + badgeSize).toPx()
                if (showTopLine) {
                    drawRect(
                        color = lineColor,
                        topLeft = Offset(centerX - lineWidth / 2f, 0f),
                        size = Size(lineWidth, badgeBottom)
                    )
                }
                if (showBottomLine) {
                    drawRect(
                        color = lineColor,
                        topLeft = Offset(centerX - lineWidth / 2f, badgeBottom),
                        size = Size(lineWidth, (size.height - badgeBottom).coerceAtLeast(0f))
                    )
                }
            }
    ) {
        if (rail) {
            Column(
                modifier = Modifier.width(railWidth).padding(top = badgeTop),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(badgeSize)
                        .clip(CircleShape)
                        .background(badgeFill)
                        .border(BorderStroke(1.dp, accent), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = order.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = accent
                    )
                }
            }
            Spacer(modifier = Modifier.width(10.dp))
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .padding(bottom = if (rail) 8.dp else 0.dp)
        ) { content() }
    }
}

/** 正文气泡：用户消息与助手回答共用，只有配色、附件与进度不同 */
@Composable
private fun AiTextBubble(
    text: String,
    streaming: Boolean,
    isUser: Boolean,
    attachments: List<ChatAttachment> = emptyList()
) {
    Surface(
        color = if (isUser) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        contentColor = if (isUser) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        shape = if (isUser) {
            RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomEnd = 8.dp, bottomStart = 24.dp)
        } else {
            RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomEnd = 24.dp, bottomStart = 8.dp)
        },
        border = if (isUser) null else BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        ),
        modifier = Modifier.widthIn(max = 760.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            if (text.isNotBlank()) {
                if (isUser) {
                    SelectionContainer {
                        Text(text = text, style = MaterialTheme.typography.bodyMedium)
                    }
                } else {
                    MarkdownText(text = text, streaming = streaming)
                }
            }

            if (isUser && attachments.isNotEmpty()) {
                if (text.isNotBlank()) Spacer(modifier = Modifier.height(8.dp))
                AttachmentRow(attachments = attachments)
            }

            if (streaming && text.isBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "正在生成…",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/** 用户手动停止的回答：灰色说明，让「这条为什么没写完」在滚动历史时也一眼可见。 */
@Composable
private fun StoppedNotice(modifier: Modifier = Modifier) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = MaterialSymbols.Info,
            contentDescription = null,
            modifier = Modifier.size(13.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = "您已让此条消息停止回答",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
        )
    }
}

/**
 * 失败回答的内联错误行。
 */
@Composable
private fun AiErrorBubble(
    message: String,
    canRetry: Boolean,
    onRetry: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f)),
        modifier = Modifier.widthIn(max = 760.dp)
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = MaterialSymbols.Warning,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.error.copy(alpha = 0.85f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "回答失败",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.error
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            SelectionContainer {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (canRetry) {
                Spacer(modifier = Modifier.height(6.dp))
                TextButton(onClick = onRetry) {
                    Icon(MaterialSymbols.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("重试")
                }
            }
        }
    }
}

/** 供输入区复用的附件视图 */