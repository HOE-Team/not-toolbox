// SPDX-FileCopyrightText: ©2026 HOE Team
// SPDX-License-Identifier: GPL-3.0-only
//
// Project: NOT Toolbox
// Based on: NNETB (©2026 HOE Team, MIT License) and NNETB-For-Linux (©2026 HOE Team, GPL-3.0 License)
// License: GPL-3.0 (see LICENSE file for details)
//
// 输入栏：移植 OpenDroidChat 的 ChatComposer 设计
// 单一容器 + 上方附件行 + 工具栏（附件 / 生成选项 / 发送停止）+ 免责说明

package screens.ai

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import components.MaterialSymbols
import utils.ai.ChatAttachment

private val composerShape = RoundedCornerShape(26.dp)
private val composerInset = 12.dp

@Composable
internal fun AiInputBar(
    value: String,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    busy: Boolean,
    thinkingEnabled: Boolean,
    thinkingSupported: Boolean,
    onThinkingEnabledChange: (Boolean) -> Unit,
    mcpAvailable: Boolean,
    mcpEnabled: Boolean,
    mcpServerCount: Int,
    onMcpEnabledChange: (Boolean) -> Unit,
    attachments: List<ChatAttachment>,
    onAddAttachment: () -> Unit,
    onRemoveAttachment: (Long) -> Unit,
    focusRequester: FocusRequester
) {
    val canSend = (value.isNotBlank() || attachments.isNotEmpty()) && !busy
    var optionsExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(value.isEmpty(), busy) {
        if (value.isEmpty()) {
            runCatching { focusRequester.requestFocus() }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = composerInset)
            .animateContentSize(animationSpec = tween(durationMillis = 160))
    ) {
        if (optionsExpanded) {
            AiGenerationOptionsPanel(
                thinkingSupported = thinkingSupported,
                thinkingEnabled = thinkingEnabled,
                onThinkingChange = onThinkingEnabledChange,
                mcpAvailable = mcpAvailable,
                mcpEnabled = mcpEnabled,
                mcpServerCount = mcpServerCount,
                onMcpChange = onMcpEnabledChange,
                onClose = { optionsExpanded = false },
                modifier = Modifier.padding(bottom = 8.dp)
            )
        }

        if (attachments.isNotEmpty()) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(end = 4.dp)
            ) {
                items(
                    count = attachments.size,
                    key = { index -> attachments[index].id }
                ) { index ->
                    ComposerAttachmentChip(
                        file = attachments[index],
                        onRemove = { onRemoveAttachment(attachments[index].id) }
                    )
                }
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = composerShape,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, chatHairline()),
            shadowElevation = 2.dp
        ) {
            Column {
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .heightIn(min = 48.dp)
                        .padding(start = 18.dp, end = 18.dp, top = 14.dp, bottom = 6.dp),
                    enabled = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                        lineHeight = 22.sp
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    // 回车只负责换行：发送统一交给右下角按钮（与 OpenDroidChat 一致）
                    maxLines = 6,
                    decorationBox = { innerTextField ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (value.isEmpty()) {
                                Text(
                                    text = "输入消息…",
                                    style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.sp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
                                )
                            }
                            innerTextField()
                        }
                    }
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 8.dp, end = 10.dp, top = 2.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onAddAttachment,
                        enabled = !busy,
                        modifier = Modifier.size(38.dp)
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Add,
                            contentDescription = "添加附件",
                            modifier = Modifier.size(21.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    OptionsButton(
                        expanded = optionsExpanded,
                        dirty = (thinkingSupported && !thinkingEnabled) || (mcpAvailable && !mcpEnabled),
                        onClick = { optionsExpanded = !optionsExpanded }
                    )

                    Spacer(modifier = Modifier.weight(1f))

                    SendStopButton(
                        isBusy = busy,
                        canSend = canSend,
                        onSend = {
                            optionsExpanded = false
                            onSend()
                        },
                        onStop = onStop
                    )
                }
            }
        }

        Text(
            text = "回答由AI生成，仅供参考",
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp, bottom = 4.dp)
        )
    }
}

@Composable
private fun chatHairline(): Color =
    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)

@Composable
private fun OptionsButton(
    expanded: Boolean,
    dirty: Boolean,
    onClick: () -> Unit
) {
    Box {
        IconButton(
            onClick = onClick,
            modifier = Modifier.size(38.dp)
        ) {
            Icon(
                imageVector = MaterialSymbols.Tune,
                contentDescription = "生成选项",
                modifier = Modifier.size(20.dp),
                tint = if (expanded) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
        if (dirty && !expanded) {
            ActiveDot(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 8.dp, end = 8.dp)
            )
        }
    }
}

@Composable
private fun ActiveDot(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary
) {
    Box(
        modifier = modifier
            .size(6.dp)
            .clip(CircleShape)
            .background(color)
    )
}

@Composable
private fun SendStopButton(
    isBusy: Boolean,
    canSend: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.9f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "SendButtonScale"
    )

    val container: Color = when {
        isBusy -> MaterialTheme.colorScheme.errorContainer
        canSend -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val content: Color = when {
        isBusy -> MaterialTheme.colorScheme.onErrorContainer
        canSend -> MaterialTheme.colorScheme.onPrimary
        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
    }
    val enabled = isBusy || canSend

    Box(
        modifier = Modifier
            .size(40.dp)
            .scale(scale)
            .clip(CircleShape)
            .background(container)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = { if (isBusy) onStop() else onSend() }
            ),
        contentAlignment = Alignment.Center
    ) {
        Crossfade(targetState = isBusy, label = "SendStopCrossfade") { busy ->
            if (busy) {
                Icon(
                    imageVector = MaterialSymbols.Stop,
                    contentDescription = "停止生成",
                    modifier = Modifier.size(20.dp),
                    tint = content
                )
            } else {
                Icon(
                    imageVector = MaterialSymbols.Send,
                    contentDescription = "发送",
                    modifier = Modifier.size(18.dp),
                    tint = content
                )
            }
        }
    }
}

/**
 * 生成选项面板：思考开关收起在输入栏上方，不再常驻占一行高度。
 * 与 OpenDroidChat 的 GenerationOptionsPanel 同款卡片结构；桌面端当前只有思考选项。
 */
@Composable
private fun AiGenerationOptionsPanel(
    thinkingSupported: Boolean,
    thinkingEnabled: Boolean,
    onThinkingChange: (Boolean) -> Unit,
    mcpAvailable: Boolean,
    mcpEnabled: Boolean,
    mcpServerCount: Int,
    onMcpChange: (Boolean) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, chatHairline())
    ) {
        Column(modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "生成选项",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.weight(1f))
                IconButton(onClick = onClose, modifier = Modifier.size(36.dp)) {
                    Icon(
                        imageVector = MaterialSymbols.Close,
                        contentDescription = "完成",
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (!thinkingSupported && !mcpAvailable) {
                Text(
                    text = "当前模型没有可调节的生成选项",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp, bottom = 8.dp, end = 8.dp)
                )
                return@Column
            }

            if (thinkingSupported) {
                ElementToggleRow(
                    title = "思考",
                    description = "开启后模型会先推理再作答",
                    checked = thinkingEnabled,
                    onCheckedChange = onThinkingChange
                )
            }
            if (mcpAvailable) {
                ElementToggleRow(
                    title = "MCP 工具",
                    description = "已启用 " + mcpServerCount + " 个 MCP 服务器",
                    checked = mcpEnabled,
                    onCheckedChange = onMcpChange,
                    icon = MaterialSymbols.Storage
                )
            }
        }
    }
}

@Composable
private fun ElementToggleRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    icon: androidx.compose.ui.graphics.vector.ImageVector = MaterialSymbols.Neurology
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = { onCheckedChange(!checked) }
            )
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.tertiary
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = description,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        PillSwitch(checked = checked)
    }
}

/** 自绘药丸开关，移植自 OpenDroidChat（避免 M3 Switch 与当前 Compose 版本的指示器冲突）。 */
@Composable
private fun PillSwitch(checked: Boolean) {
    val knobOffset by animateDpAsState(
        targetValue = if (checked) 21.dp else 3.dp,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "PillSwitchKnob"
    )
    val containerAlpha by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        label = "PillSwitchContainer"
    )

    Box(
        modifier = Modifier
            .width(46.dp)
            .size(width = 46.dp, height = 28.dp)
            .clip(RoundedCornerShape(percent = 50))
            .background(
                if (checked) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHighest
                }
            ),
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .offset(x = knobOffset)
                .size(22.dp)
                .clip(CircleShape)
                .background(
                    if (containerAlpha > 0.5f) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        MaterialTheme.colorScheme.outline
                    }
                )
        )
    }
}

/** 草稿附件 Chip：图标 + 文件名 + 移除按钮，移植自 OpenDroidChat。 */
@Composable
private fun ComposerAttachmentChip(
    file: ChatAttachment,
    onRemove: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, chatHairline())
    ) {
        Row(
            modifier = Modifier
                .height(36.dp)
                .padding(start = 10.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (file.isCode) MaterialSymbols.CodeXml else MaterialSymbols.Description,
                contentDescription = null,
                modifier = Modifier.size(15.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = file.name,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 150.dp)
            )
            IconButton(
                onClick = onRemove,
                modifier = Modifier.size(30.dp)
            ) {
                Icon(
                    imageVector = MaterialSymbols.Close,
                    contentDescription = "移除附件",
                    modifier = Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
