// SPDX-FileCopyrightText: ©2026 HOE Team
// SPDX-License-Identifier: GPL-3.0-only
//
// Project: NOT Toolbox
// License: GPL-3.0 (see LICENSE file for details)
//
// 上下文预算与附件内联：参考 OpenDroidChat 的 ContextWindow / ContextSummarizer。

package utils.ai

import java.io.File

/** 单次请求携带的历史字符预算（字符粗略估算，中文约 1 字符/token） */
const val CONTEXT_CHAR_BUDGET = 24_000L

/** 至少保留最近多少条消息，避免上下文被裁得太薄 */
const val MIN_CONTEXT_MESSAGES = 8

/** 单个文本附件最多内联多少字符 */
const val MAX_ATTACHMENT_TEXT_CHARS = 12_000

/** 单个附件文件读取上限，避免误选超大二进制文件把内存撑爆 */
const val MAX_ATTACHMENT_FILE_BYTES = 4L * 1024 * 1024

/** 单条工具结果进入历史时的最大字符数 */
const val MAX_TOOL_RESULT_CHARS = 8_000

private const val SUMMARY_PER_MESSAGE_LIMIT = 1_200
private const val SUMMARY_TRANSCRIPT_LIMIT = 20_000

private val CODE_LANGUAGES = mapOf(
    "kt" to "kotlin", "kts" to "kotlin", "java" to "java", "py" to "python",
    "js" to "javascript", "ts" to "typescript", "tsx" to "tsx", "jsx" to "jsx",
    "c" to "c", "cpp" to "cpp", "h" to "c", "hpp" to "cpp", "cs" to "csharp",
    "go" to "go", "rs" to "rust", "rb" to "ruby", "php" to "php",
    "swift" to "swift", "scala" to "scala", "kotlin" to "kotlin",
    "xml" to "xml", "json" to "json", "yaml" to "yaml", "yml" to "yaml",
    "toml" to "toml", "sh" to "bash", "bash" to "bash", "zsh" to "zsh",
    "ps1" to "powershell", "bat" to "bat", "cmd" to "bat", "sql" to "sql",
    "html" to "html", "css" to "css", "scss" to "scss", "md" to "markdown",
    "txt" to "text", "properties" to "properties"
)

/** 根据文件名猜测代码块语言；未知扩展名返回 null。 */
fun languageOfFile(fileName: String): String? {
    val ext = fileName.substringAfterLast('.', "").lowercase()
    if (ext.isEmpty()) return null
    return CODE_LANGUAGES[ext] ?: ext.takeIf { it.all(Char::isLetterOrDigit) }
}

private fun ChatAttachment.readTextSafely(): String? {
    val local = path?.takeIf { it.isNotBlank() }?.let(::File)
    if (local != null) {
        if (local.isFile && local.length() <= MAX_ATTACHMENT_FILE_BYTES) {
            runCatching { return local.readText() }
        }
        return null
    }
    return content
}

/**
 * 把单个文本附件拼成提示词里的代码块。
 * 超过 [limit] 字符只保留前一段并注明原始长度；
 * 附件正文会一直留在历史里，每一轮都要重新付一次 token。
 */
fun buildTextAttachmentBlock(
    attachment: ChatAttachment,
    limit: Int = MAX_ATTACHMENT_TEXT_CHARS
): String {
    val content = attachment.readTextSafely()
    if (content == null) {
        return "以下文件内容读取失败（文件可能已移动或过大）：" + attachment.name
    }
    val truncated = content.length > limit
    val body = if (truncated) content.take(limit) else content
    val language = attachment.language ?: languageOfFile(attachment.name)
    return buildString {
        append("以下文件内容：\n文件名：").append(attachment.name).append('\n')
        append("```").append(language.orEmpty()).append('\n')
        append(body)
        if (truncated) {
            append("\n\n…（文件共 ").append(content.length).append(" 字符，后续内容已截断）")
        }
        append("\n```")
    }
}

/** 把文本附件按顺序拼到用户正文后面（图片不在桌面端支持范围内）。 */
fun buildUserMessageText(text: String, attachments: List<ChatAttachment>): String {
    if (attachments.isEmpty()) return text
    val blocks = attachments.joinToString("\n\n") { buildTextAttachmentBlock(it) }
    return if (text.isBlank()) blocks else text + "\n\n" + blocks
}

/**
 * 工具输出截断：只保留头 + 尾，中间标注省略了多少字符。
 * 网页正文、大 JSON 这类结果会在后续轮次反复重发，不截断会很贵。
 */
fun truncateToolOutput(text: String, limit: Int = MAX_TOOL_RESULT_CHARS): String {
    if (text.length <= limit) return text
    val head = limit * 2 / 3
    val tail = limit - head
    val omitted = text.length - head - tail
    return text.take(head) +
        "\n\n…（工具输出过长，已省略 " + omitted + " 字符）…\n\n" +
        text.takeLast(tail)
}

/**
 * 从最新消息往前累计，返回本轮真正发送的起始下标；超出预算就停。
 * 始终至少保留 [minMessages] 条；裁剪后如果第一条是助手回答（对应提问已被裁掉），
 * 丢掉它，避免模型看到无头无尾的回复。
 */
fun trimHistoryToBudget(
    history: List<LlmMessage>,
    budget: Long = CONTEXT_CHAR_BUDGET,
    minMessages: Int = MIN_CONTEXT_MESSAGES
): Int {
    if (history.isEmpty()) return 0
    val minimum = minMessages.coerceAtLeast(1)
    var chars = 0L
    var keep = 0
    for (index in history.indices.reversed()) {
        val cost = history[index].content.length.toLong()
        if (keep >= minimum && chars + cost > budget) break
        chars += cost
        keep++
    }
    var start = history.size - keep
    // 去掉无头无尾的助手消息
    if (start > 0 && start < history.size && history[start].role == "assistant") {
        start++
    }
    return start.coerceAtMost(history.size)
}

/** 把即将被裁掉的老消息压成摘要请求；逐条截断、整体限长，避免摘要本身又成为大请求。 */
fun buildSummaryPrompt(previous: String?, messages: List<LlmMessage>): String {
    val transcript = buildString {
        for (message in messages) {
            val role = if (message.role == "user") "用户" else "助手"
            val text = message.content.trim()
            if (text.isBlank()) continue
            val clipped = if (text.length > SUMMARY_PER_MESSAGE_LIMIT) {
                text.take(SUMMARY_PER_MESSAGE_LIMIT) + "…"
            } else {
                text
            }
            val line = role + "：" + clipped + "\n\n"
            if (length + line.length > SUMMARY_TRANSCRIPT_LIMIT) break
            append(line)
        }
        trim()
    }
    return buildString {
        if (!previous.isNullOrBlank()) {
            append("【已有摘要】\n").append(previous.trim()).append("\n\n")
        }
        append("【本次需要合并的对话】\n").append(transcript)
    }
}

const val CONTEXT_SUMMARY_SYSTEM_PROMPT =
    "你是一个对话压缩器。把用户提供的「已有摘要」和「本次需要合并的对话」合并成一份新的摘要。\n" +
        "要求：\n" +
        "1. 只保留对后续对话有用的信息：用户的目标与约束、已经确认的事实、做出的决定、尚未完成的事项、涉及的名称/文件/链接；\n" +
        "2. 不要编造，不要加入对话里没有的内容；\n" +
        "3. 用简洁的中文分条列出，总长度不超过 600 字；\n" +
        "4. 直接输出摘要正文，不要任何前言或解释。"
