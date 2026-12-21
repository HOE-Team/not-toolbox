// SPDX-FileCopyrightText: ©2026 HOE Team
// SPDX-License-Identifier: GPL-3.0-only
//
// Project: NOT Toolbox
// License: GPL-3.0 (see LICENSE file for details)
//
// 桌面端附件选择器：选择代码/文本文件，发送时以代码块内联给模型。

package screens.ai

import utils.ai.ChatAttachment
import utils.ai.MAX_ATTACHMENT_FILE_BYTES
import utils.ai.languageOfFile
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import javax.swing.filechooser.FileNameExtensionFilter

private val TEXT_EXTENSIONS = arrayOf(
    "txt", "md", "kt", "kts", "java", "py", "js", "ts", "tsx", "jsx",
    "c", "cpp", "h", "hpp", "cs", "go", "rs", "rb", "php", "swift", "scala",
    "xml", "json", "yaml", "yml", "toml", "ini", "cfg", "properties", "env",
    "sh", "bash", "zsh", "ps1", "bat", "cmd", "sql", "html", "htm",
    "css", "scss", "sass", "less", "gradle", "dockerfile", "makefile", "cmake"
)

/**
 * 打开文件选择器并返回附件元数据。
 *
 * 必须在后台线程调用（内部会切到 Swing EDT 并等待）。这里只记录本地路径，
 * 文件内容在真正发送时由 [utils.ai.buildUserMessageText] 按需读取。
 */
fun pickTextAttachments(): List<ChatAttachment> {
    var result = emptyList<ChatAttachment>()
    try {
        SwingUtilities.invokeAndWait {
            val chooser = JFileChooser().apply {
                dialogTitle = "选择代码或文本文件"
                isMultiSelectionEnabled = true
                fileSelectionMode = JFileChooser.FILES_ONLY
                fileFilter = FileNameExtensionFilter("代码 / 文本文件", *TEXT_EXTENSIONS)
            }
            if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                result = chooser.selectedFiles
                    .filter { it.isFile && it.length() <= MAX_ATTACHMENT_FILE_BYTES }
                    .mapIndexed { index, file ->
                        ChatAttachment(
                            id = System.nanoTime() + index,
                            name = file.name,
                            path = file.absolutePath,
                            content = null,
                            isCode = languageOfFile(file.name) != null,
                            language = languageOfFile(file.name),
                            sizeBytes = file.length()
                        )
                    }
            }
        }
    } catch (_: Throwable) {
        // 用户取消/无桌面环境时不抛错，返回空列表
    }
    return result
}