// SPDX-FileCopyrightText: ©2026 HOE Team
// SPDX-License-Identifier: GPL-3.0-only
//
// Project: NOT Toolbox
// License: GPL-3.0 (see LICENSE file for details)
//
// MCP 服务器配置对话框：移植 OpenDroidChat McpScreen / McpServerEditScreen 的数据模型与测试连接逻辑。

package screens.ai

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import components.MaterialSymbols
import utils.ai.AiAppConfig
import utils.ai.McpProbeResult
import utils.ai.McpServer
import java.util.UUID

@Composable
internal fun AiMcpDialog(
    config: AiAppConfig,
    onConfigChange: (AiAppConfig) -> Unit,
    onProbe: (McpServer, (McpProbeResult) -> Unit) -> Unit,
    onDismiss: () -> Unit
) {
    var editingId by remember { mutableStateOf(config.mcpServers.firstOrNull()?.id) }
    var draft by remember(editingId) {
        val existing = config.mcpServers.firstOrNull { it.id == editingId }
        mutableStateOf(
            existing ?: McpServer(
                id = editingId ?: UUID.randomUUID().toString(),
                name = "",
                url = ""
            )
        )
    }
    var testing by remember { mutableStateOf(false) }
    var testMessage by remember { mutableStateOf<String?>(null) }
    var testOk by remember { mutableStateOf(false) }

    fun select(id: String) {
        editingId = id
        testMessage = null
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier
                .widthIn(max = 960.dp)
                .heightIn(max = 680.dp)
                .fillMaxSize(0.9f)
        ) {
            Column(modifier = Modifier.fillMaxSize().padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(MaterialSymbols.Storage, null, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "MCP 服务器",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f)
                    )
                    Button(onClick = onDismiss, shape = MaterialTheme.shapes.large) {
                        Icon(MaterialSymbols.Check, null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("完成")
                    }
                }

                Spacer(Modifier.height(12.dp))

                Row(modifier = Modifier.weight(1f)) {
                    Column(modifier = Modifier.width(270.dp).fillMaxHeight()) {
                        Button(
                            onClick = {
                                val id = UUID.randomUUID().toString()
                                editingId = id
                                draft = McpServer(id = id, name = "", url = "")
                                testMessage = null
                            },
                            modifier = Modifier.fillMaxWidth().height(44.dp),
                            shape = MaterialTheme.shapes.large
                        ) {
                            Icon(MaterialSymbols.Add, null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("新增服务器")
                        }
                        Spacer(Modifier.height(8.dp))
                        Column(
                            modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            config.mcpServers.forEach { server ->
                                McpServerRow(
                                    server = server,
                                    selected = server.id == editingId,
                                    onClick = { select(server.id) }
                                )
                            }
                            if (config.mcpServers.isEmpty()) {
                                Text(
                                    text = "还没有 MCP 服务器。\n添加一个 Streamable HTTP 端点后，模型可以调用它暴露的工具。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(8.dp)
                                )
                            }
                        }
                    }

                    Spacer(Modifier.width(16.dp))
                    Box(modifier = Modifier.width(1.dp).fillMaxHeight()) {
                        Surface(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                            modifier = Modifier.fillMaxSize()
                        ) {}
                    }
                    Spacer(Modifier.width(16.dp))

                    Column(
                        modifier = Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())
                    ) {
                        OutlinedTextField(
                            value = draft.name,
                            onValueChange = { draft = draft.copy(name = it) },
                            label = { Text("名称") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.large
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = draft.url,
                            onValueChange = { draft = draft.copy(url = it) },
                            label = { Text("MCP 端点 URL（Streamable HTTP）") },
                            placeholder = { Text("https://example.com/mcp") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.large
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = draft.apiKey,
                            onValueChange = { draft = draft.copy(apiKey = it) },
                            label = { Text("API Key（可选，Authorization: Bearer）") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.large
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = draft.description,
                            onValueChange = { draft = draft.copy(description = it) },
                            label = { Text("说明（可选）") },
                            minLines = 2,
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.large
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(
                                checked = draft.enabled,
                                onCheckedChange = { draft = draft.copy(enabled = it) }
                            )
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text("启用", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "启用后其工具会出现在模型的工具清单里",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Spacer(Modifier.height(12.dp))

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(
                                onClick = {
                                    if (testing) return@OutlinedButton
                                    testing = true
                                    testMessage = null
                                    onProbe(draft) { result ->
                                        testing = false
                                        testOk = result.success
                                        testMessage = if (result.success) {
                                            "连接成功：发现 ${result.toolCount} 个工具，耗时 ${result.elapsedMs}ms"
                                        } else {
                                            result.error ?: "连接失败"
                                        }
                                    }
                                },
                                enabled = !testing && draft.url.isNotBlank()
                            ) {
                                if (testing) {
                                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(MaterialSymbols.Refresh, null, modifier = Modifier.size(15.dp))
                                }
                                Spacer(Modifier.width(6.dp))
                                Text(if (testing) "测试中…" else "测试连接")
                            }
                            Spacer(Modifier.weight(1f))
                            if (config.mcpServers.any { it.id == draft.id }) {
                                TextButton(
                                    onClick = {
                                        val updated = config.mcpServers.filterNot { it.id == draft.id }
                                        onConfigChange(config.copy(mcpServers = updated))
                                        val next = updated.firstOrNull()
                                        editingId = next?.id
                                        testMessage = null
                                    }
                                ) { Text("删除", color = MaterialTheme.colorScheme.error) }
                            }
                            Spacer(Modifier.width(8.dp))
                            Button(
                                onClick = {
                                    val saved = draft.copy(name = draft.name.trim(), url = draft.url.trim())
                                    val updated = if (config.mcpServers.any { it.id == saved.id }) {
                                        config.mcpServers.map { if (it.id == saved.id) saved else it }
                                    } else {
                                        config.mcpServers + saved
                                    }
                                    onConfigChange(config.copy(mcpServers = updated))
                                    editingId = saved.id
                                    draft = saved
                                },
                                enabled = draft.name.isNotBlank() && draft.url.isNotBlank()
                            ) { Text("保存") }
                        }

                        testMessage?.let { message ->
                            Spacer(Modifier.height(8.dp))
                            Surface(
                                shape = MaterialTheme.shapes.large,
                                color = if (testOk) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                },
                                border = BorderStroke(
                                    1.dp,
                                    if (testOk) MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)
                                    else MaterialTheme.colorScheme.error.copy(alpha = 0.35f)
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = message,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun McpServerRow(
    server: McpServer,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.large,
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
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = MaterialSymbols.Storage,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = if (server.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = server.name.ifBlank { "未命名服务器" },
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1
                )
                Text(
                    text = server.url,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
            }
        }
    }
}