// SPDX-FileCopyrightText: ©2026 HOE Team
// SPDX-License-Identifier: GPL-3.0-only
//
// Project: NOT Toolbox
// License: GPL-3.0 (see LICENSE file for details)
//
// 聊天顶栏：移植 OpenDroidChat ChatHeader（历史 / 标题 / 模型下拉 / MCP / 设置 / 新对话）

package screens.ai

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import components.MaterialSymbols
import utils.ai.AiModelConfig

@Composable
internal fun AiChatHeader(
    title: String,
    statusText: String?,
    modelName: String,
    models: List<AiModelConfig>,
    activeModelId: String?,
    modelSwitchEnabled: Boolean,
    onSelectModel: (AiModelConfig) -> Unit,
    onOpenDrawer: () -> Unit,
    onNewConversation: () -> Unit,
    newConversationEnabled: Boolean,
    onOpenSettings: () -> Unit,
    onOpenMcp: () -> Unit,
    scrolled: Boolean,
    modifier: Modifier = Modifier
) {
    val dividerAlpha by animateFloatAsState(
        targetValue = if (scrolled) 1f else 0f,
        label = "AiChatHeaderDivider"
    )

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onOpenDrawer, modifier = Modifier.size(44.dp)) {
                Icon(
                    imageVector = MaterialSymbols.Menu,
                    contentDescription = "打开历史记录",
                    modifier = Modifier.size(22.dp)
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title.ifBlank { "新对话" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (statusText != null) {
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                } else {
                    ModelSwitcher(
                        modelName = modelName,
                        models = models,
                        activeModelId = activeModelId,
                        enabled = modelSwitchEnabled,
                        onSelectModel = onSelectModel
                    )
                }
            }

            IconButton(
                onClick = onOpenMcp,
                enabled = modelSwitchEnabled,
                modifier = Modifier.size(40.dp)
            ) {
                Icon(
                    imageVector = MaterialSymbols.Storage,
                    contentDescription = "MCP 设置",
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(
                onClick = onOpenSettings,
                enabled = modelSwitchEnabled,
                modifier = Modifier.size(40.dp)
            ) {
                Icon(
                    imageVector = MaterialSymbols.Settings,
                    contentDescription = "模型设置",
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(
                onClick = onNewConversation,
                enabled = newConversationEnabled,
                modifier = Modifier.size(40.dp)
            ) {
                Icon(
                    imageVector = MaterialSymbols.Add,
                    contentDescription = "新对话",
                    modifier = Modifier.size(22.dp),
                    tint = if (newConversationEnabled) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                    }
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .alpha(dividerAlpha)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                modifier = Modifier.fillMaxWidth().height(1.dp)
            ) {}
        }
    }
}

@Composable
private fun ModelSwitcher(
    modelName: String,
    models: List<AiModelConfig>,
    activeModelId: String?,
    enabled: Boolean,
    onSelectModel: (AiModelConfig) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Row(
            modifier = Modifier
                .clickable(enabled = enabled) { expanded = true }
                .padding(end = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = modelName,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Icon(
                imageVector = MaterialSymbols.ArrowDropDown,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            models.forEach { model ->
                val isActive = model.id == activeModelId
                DropdownMenuItem(
                    text = {
                        Text(
                            text = model.name.ifBlank { model.modelName.ifBlank { "未命名模型" } },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal
                        )
                    },
                    trailingIcon = if (isActive) {
                        {
                            Icon(
                                imageVector = MaterialSymbols.Check,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    } else {
                        null
                    },
                    onClick = {
                        expanded = false
                        onSelectModel(model)
                    }
                )
            }
        }
    }
}