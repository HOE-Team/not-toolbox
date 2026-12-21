// SPDX-FileCopyrightText: ©2026 HOE Team
// SPDX-License-Identifier: GPL-3.0-only
//
// Project: NOT Toolbox
// Based on: NNETB (©2026 HOE Team, MIT License) and NNETB-For-Linux (©2026 HOE Team, GPL-3.0 License)
// License: GPL-3.0 (see LICENSE file for details)
//
// 模型设置对话框：左侧模型列表，右侧模型表单（草稿 + 保存按钮）

package screens.ai

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import components.MaterialSymbols
import utils.ai.AiAppConfig
import utils.ai.AiModelConfig
import utils.ai.LlmProvider

/**
 * 模型设置对话框：左侧模型列表，右侧模型详情表单。
 *
 * - 尺寸随窗口自适应（不再是写死的 960×640），小屏/高 DPI 下至少能完整显示；
 * - 列表操作即时保存；表单改动先在草稿里编辑，点「保存」才落盘；
 * - 关闭有未保存改动时会二次确认；删除模型也会确认（密钥不可恢复）；
 * - API Key 的防抖保存由 [AiModelForm] 在关闭时兜底 flush。
 */
@Composable
internal fun AiModelDialog(
    config: AiAppConfig,
    onConfigChange: (AiAppConfig) -> Unit,
    onSaveKey: (config: AiAppConfig, modelId: String, plain: String) -> Unit,
    onDismiss: () -> Unit
) {
    var selectedId by remember { mutableStateOf(config.activeModel()?.id ?: "") }
    var dirty by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<AiModelConfig?>(null) }
    var pendingSelect by remember { mutableStateOf<String?>(null) }
    var pendingCreate by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }

    fun createModel() {
        val created = AiModelConfig(
            id = "m" + System.nanoTime(),
            name = "新模型",
            modelName = "",
            provider = LlmProvider.OPENAI
        )
        onConfigChange(config.addModel(created))
        selectedId = created.id
    }

    fun requestClose() {
        if (dirty) confirmDiscard = true else onDismiss()
    }

    Dialog(
        onDismissRequest = { requestClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier
                .widthIn(max = 1100.dp)
                .heightIn(max = 760.dp)
                .fillMaxSize(0.92f)
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "AI 模型设置",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Button(
                        onClick = { requestClose() },
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp)
                    ) {
                        Icon(MaterialSymbols.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("完成")
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Row(modifier = Modifier.weight(1f)) {
                    Column(modifier = Modifier.width(280.dp).fillMaxHeight()) {
                        Button(
                            onClick = {
                                if (dirty) pendingCreate = true else createModel()
                            },
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                            shape = CircleShape
                        ) {
                            Icon(MaterialSymbols.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("新增模型")
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        AiModelList(
                            config = config,
                            selectedId = selectedId,
                            onSelect = { id ->
                                if (id != selectedId) {
                                    if (dirty) pendingSelect = id else selectedId = id
                                }
                            },
                            onConfigChange = { updated ->
                                if (selectedId !in updated.models.map { it.id }) {
                                    selectedId = updated.models.firstOrNull()?.id ?: ""
                                }
                                onConfigChange(updated)
                            },
                            onDeleteRequest = { pendingDelete = it }
                        )
                    }

                    Spacer(modifier = Modifier.width(16.dp))
                    Box(
                        modifier = Modifier.width(1.dp).fillMaxHeight()
                            .background(MaterialTheme.colorScheme.outlineVariant)
                    )
                    Spacer(modifier = Modifier.width(16.dp))

                    val selected = config.models.firstOrNull { it.id == selectedId }
                    Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        if (selected == null) {
                            Text(
                                text = "从左侧选择或新增一个模型。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            AiModelForm(
                                model = selected,
                                isActive = selected.id == config.activeModelId,
                                onSave = { updated -> onConfigChange(config.withModel(updated)) },
                                // 密钥改动后立即落盘（不等表单的「保存」），且只改这一个字段
                                onSaveKey = { encrypted, plain ->
                                    onSaveKey(
                                        config.withModel(selected.copy(apiKeyEnc = encrypted)),
                                        selected.id,
                                        plain
                                    )
                                },
                                onActivate = { onConfigChange(config.copy(activeModelId = selected.id)) },
                                onDirtyChanged = { dirty = it }
                            )
                        }
                    }
                }
            }
        }
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            icon = { Icon(MaterialSymbols.Delete, contentDescription = null) },
            title = { Text("删除这个模型？") },
            text = {
                Text(
                    "「${target.name.ifBlank { target.modelName.ifBlank { "未命名模型" } }}」的配置和已保存密钥会被删除，无法恢复。",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDelete = null
                        val updated = config.withoutModel(target.id)
                        if (selectedId == target.id) {
                            selectedId = updated.models.firstOrNull()?.id ?: ""
                        }
                        onConfigChange(updated)
                    }
                ) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            }
        )
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("放弃未保存的修改？") },
            text = {
                Text(
                    "当前模型还有未保存的改动，关闭后会丢失。",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmDiscard = false
                        onDismiss()
                    }
                ) { Text("放弃并关闭") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }) { Text("继续编辑") }
            }
        )
    }

    pendingSelect?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingSelect = null },
            title = { Text("切换模型？") },
            text = {
                Text(
                    "当前模型还有未保存的改动，切换后会丢失。",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        dirty = false
                        selectedId = target
                        pendingSelect = null
                    }
                ) { Text("放弃并切换") }
            },
            dismissButton = {
                TextButton(onClick = { pendingSelect = null }) { Text("取消") }
            }
        )
    }

    if (pendingCreate) {
        AlertDialog(
            onDismissRequest = { pendingCreate = false },
            title = { Text("新增模型？") },
            text = {
                Text(
                    "当前模型还有未保存的改动，新增模型会丢失这些改动。",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingCreate = false
                        dirty = false
                        createModel()
                    }
                ) { Text("放弃并新增") }
            },
            dismissButton = {
                TextButton(onClick = { pendingCreate = false }) { Text("取消") }
            }
        )
    }
}

/**
 * 左侧：模型列表 + 「允许终端命令工具」总开关。
 * 列表上的操作（切换 / 删除 / 设为当前）都是低频动作，直接落盘。
 */
@Composable
private fun ColumnScope.AiModelList(
    config: AiAppConfig,
    selectedId: String,
    onSelect: (String) -> Unit,
    onConfigChange: (AiAppConfig) -> Unit,
    onDeleteRequest: (AiModelConfig) -> Unit
) {
    Column(modifier = Modifier.weight(1f).fillMaxWidth()) {
        Column(modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
            config.models.forEach { model ->
                AiModelListItem(
                    model = model,
                    selected = model.id == selectedId,
                    active = model.id == config.activeModelId,
                    onClick = { onSelect(model.id) },
                    onActivate = { onConfigChange(config.copy(activeModelId = model.id)) },
                    onDelete = { onDeleteRequest(model) }
                )
                Spacer(modifier = Modifier.height(6.dp))
            }
            if (config.models.isEmpty()) {
                Text(
                    text = "还没有模型，点击上方「新增模型」开始配置。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        HorizontalDivider()
        Spacer(modifier = Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = config.shellToolEnabled,
                onCheckedChange = { onConfigChange(config.copy(shellToolEnabled = it)) }
            )
            Column(modifier = Modifier.weight(1f)) {
                Text("允许终端命令工具", style = MaterialTheme.typography.bodySmall)
                Text(
                    text = "默认关闭；开启后 AI 可请求执行任意命令",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** 左侧模型列表中的一项 */
@Composable
private fun AiModelListItem(
    model: AiModelConfig,
    selected: Boolean,
    active: Boolean,
    onClick: () -> Unit,
    onActivate: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        contentColor = if (selected) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        shape = MaterialTheme.shapes.large,
        border = if (selected) null else BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        ),
        modifier = Modifier.fillMaxWidth().clickable { onClick() }
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, top = 6.dp, bottom = 6.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = model.name.ifBlank { "未命名模型" },
                        style = MaterialTheme.typography.labelLarge
                    )
                    if (active) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "使用中",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Text(
                    text = model.modelName.ifBlank { "未填写模型名" } + " · " + model.provider.displayName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!active) {
                IconButton(onClick = onActivate, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = MaterialSymbols.Check,
                        contentDescription = "设为当前模型",
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(34.dp)) {
                Icon(
                    imageVector = MaterialSymbols.Delete,
                    contentDescription = "删除模型",
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}
