// SPDX-FileCopyrightText: ©2026 HOE Team
// SPDX-License-Identifier: GPL-3.0-only
//
// Project: NOT Toolbox
// Based on: NNETB (©2026 HOE Team, MIT License) and NNETB-For-Linux (©2026 HOE Team, GPL-3.0 License)
// License: GPL-3.0 (see LICENSE file for details)
//
// 写操作确认框

package screens.ai

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import components.MaterialSymbols
import utils.ai.ToolCall
import utils.ai.ToolDanger
import utils.ai.ToolDispatcher

/**
 * 会修改系统的工具调用在真正执行前征求用户同意。
 *
 * 必须展示**完整**参数：命令被截断时，用户批准的是自己没看见的尾部，确认就失去意义。
 * 参数区可滚动、可选中，长命令不会把对话框撑出屏幕。
 */
@Composable
internal fun AiConfirmDialog(
    call: ToolCall,
    onAllow: () -> Unit,
    onDeny: () -> Unit
) {
    val spec = ToolDispatcher.specOf(call.tool)
    val isShell = spec?.danger == ToolDanger.SHELL
    AlertDialog(
        onDismissRequest = onDeny,
        shape = MaterialTheme.shapes.extraLarge,
        icon = {
            Icon(
                imageVector = MaterialSymbols.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.tertiary
            )
        },
        title = { Text(if (isShell) "允许执行终端命令？" else "允许修改系统？") },
        text = {
            Column {
                Text(
                    text = if (isShell) {
                        "AI 请求在终端执行以下命令，命令将以你的用户权限运行："
                    } else {
                        "AI 请求通过包管理器执行以下操作，会修改本机的软件状态："
                    },
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    SelectionContainer {
                        Text(
                            text = call.fullSummary(),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 280.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(10.dp)
                        )
                    }
                }
                if (isShell) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "仅在你完全信任模型输出、并确认上面命令的每一段时才允许执行。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = onAllow) { Text("允许执行") }
        },
        dismissButton = {
            TextButton(onClick = onDeny) { Text("拒绝") }
        }
    )
}
