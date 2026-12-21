// SPDX-FileCopyrightText: ©2026 HOE Team
// SPDX-License-Identifier: GPL-3.0-only
//
// Project: NOT Toolbox
// License: GPL-3.0 (see LICENSE file for details)
//
// 会话历史存储：参考 OpenDroidChat 的 ConversationRepository，桌面端按会话一个 JSON 文件。

package utils.ai

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID

@Serializable
private data class ConversationFile(
    val version: Int = 1,
    val id: String,
    val title: String = "",
    val createdAt: Long,
    val updatedAt: Long,
    val messages: List<MessageFile> = emptyList()
)

@Serializable
private data class MessageFile(
    val id: Long,
    val role: String,
    val text: String = "",
    val segments: List<SegmentFile> = emptyList(),
    val streaming: Boolean = false,
    val error: String? = null,
    val attachments: List<AttachmentFile> = emptyList(),
    val stoppedByUser: Boolean = false
)

@Serializable
private data class AttachmentFile(
    val id: Long,
    val name: String,
    val path: String? = null,
    val content: String? = null,
    val isCode: Boolean = false,
    val language: String? = null,
    val sizeBytes: Long = 0L
)

@Serializable
private data class SegmentFile(
    val type: String,
    val text: String = "",
    val streaming: Boolean = false,
    val id: Long = 0L,
    val tool: String = "",
    val arguments: Map<String, JsonElement> = emptyMap(),
    val phase: String = ToolPhase.AWAITING_ARGS.name,
    val startedAtMs: Long = 0L,
    val resultText: String? = null,
    val resultError: Boolean = false,
    val durationMs: Long = 0L,
    val outputTail: String = ""
)

data class ConversationSummary(
    val id: String,
    val title: String,
    val updatedAt: Long,
    val messageCount: Int,
    val preview: String
)

/** 打开历史对话时恢复的完整数据 */
data class ConversationData(
    val id: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    val messages: List<ChatMessage>
)

object AiConversationStore {
    private val historyDir: Path = Path.of("config", "ai_history")
    private val activePath: Path = historyDir.resolve(".active")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    fun newId(): String = UUID.randomUUID().toString()

    fun list(): List<ConversationSummary> {
        if (!Files.isDirectory(historyDir)) return emptyList()
        return try {
            Files.list(historyDir).use { stream ->
                stream.filter { it.fileName.toString().endsWith(".json") }
                    .toList()
                    .mapNotNull { path -> runCatching { readFile(path) }.getOrNull() }
                    .map { file ->
                        ConversationSummary(
                            id = file.id,
                            title = file.title,
                            updatedAt = file.updatedAt,
                            messageCount = file.messages.size,
                            preview = previewOf(file.messages)
                        )
                    }
            }
        } catch (_: Exception) {
            emptyList()
        }.sortedByDescending { it.updatedAt }
    }

    fun load(id: String): List<ChatMessage>? {
        val path = pathOf(id) ?: return null
        return readFile(path)?.let(::toMessages)
    }

    fun loadConversation(id: String): ConversationData? {
        val path = pathOf(id) ?: return null
        val file = readFile(path) ?: return null
        return ConversationData(
            id = file.id,
            title = file.title,
            createdAt = file.createdAt,
            updatedAt = file.updatedAt,
            messages = toMessages(file)
        )
    }

    fun save(
        id: String,
        title: String,
        createdAt: Long,
        messages: List<ChatMessage>
    ): Result<Unit> = runCatching {
        Files.createDirectories(historyDir)
        val path = pathOf(id) ?: error("非法的会话 id")
        val file = ConversationFile(
            id = id,
            title = title,
            createdAt = createdAt,
            updatedAt = System.currentTimeMillis(),
            messages = messages.map(::toMessageFile)
        )
        val tmp = path.resolveSibling(path.fileName.toString() + ".tmp")
        Files.writeString(tmp, json.encodeToString(file))
        try {
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun delete(id: String) {
        pathOf(id)?.let { runCatching { Files.deleteIfExists(it) } }
    }

    fun clearAll() {
        if (!Files.isDirectory(historyDir)) return
        runCatching {
            Files.list(historyDir).use { stream ->
                stream.filter { it.fileName.toString().endsWith(".json") }
                    .forEach { runCatching { Files.deleteIfExists(it) } }
            }
        }
        saveActiveId(null)
    }

    fun activeId(): String? = runCatching {
        if (!Files.exists(activePath)) null else Files.readString(activePath).trim().ifBlank { null }
    }.getOrNull()

    fun saveActiveId(id: String?) {
        runCatching {
            Files.createDirectories(historyDir)
            if (id == null) Files.deleteIfExists(activePath) else Files.writeString(activePath, id)
        }
    }

    private fun pathOf(id: String): Path? {
        if (id.isBlank() || id.any { !it.isLetterOrDigit() && it != '-' && it != '_' }) return null
        return historyDir.resolve("$id.json")
    }

    private fun readFile(path: Path): ConversationFile? =
        runCatching { json.decodeFromString<ConversationFile>(Files.readString(path)) }.getOrNull()

    private fun previewOf(messages: List<MessageFile>): String {
        val text = messages.lastOrNull {
            it.text.isNotBlank() && !it.text.startsWith("LLM API 响应出错")
        }?.text?.replace(Regex("[*`#]+"), "")?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        return if (text.isEmpty()) {
            if (messages.isEmpty()) "" else messages.size.toString() + " 条消息"
        } else {
            text.take(120)
        }
    }

    private fun toMessageFile(message: ChatMessage): MessageFile = MessageFile(
        id = message.id,
        role = message.role.name,
        text = message.text,
        segments = message.segments.mapNotNull(::toSegmentFile),
        streaming = false,
        error = message.error,
        attachments = message.attachments.map {
            AttachmentFile(
                id = it.id,
                name = it.name,
                path = it.path,
                content = it.content,
                isCode = it.isCode,
                language = it.language,
                sizeBytes = it.sizeBytes
            )
        },
        stoppedByUser = message.stoppedByUser
    )

    private fun toSegmentFile(segment: ChatSegment): SegmentFile? = when (segment) {
        is ChatSegment.Thinking -> SegmentFile(
            type = "thinking",
            text = segment.text,
            streaming = segment.streaming
        )

        is ChatSegment.Text -> SegmentFile(type = "text", text = segment.text)

        is ChatSegment.ToolCallSegment -> SegmentFile(
            type = "tool",
            id = segment.id,
            tool = segment.call.tool,
            arguments = segment.call.arguments,
            phase = segment.phase.name,
            startedAtMs = segment.startedAtMs,
            resultText = segment.result?.text,
            resultError = segment.result?.isError == true,
            durationMs = segment.durationMs,
            outputTail = segment.outputTail
        )
    }

    private fun toMessages(file: ConversationFile): List<ChatMessage> =
        file.messages.map { message ->
            ChatMessage(
                id = message.id,
                role = runCatching { ChatRole.valueOf(message.role) }.getOrDefault(ChatRole.USER),
                text = message.text,
                segments = message.segments.mapNotNull(::toSegment),
                streaming = false,
                error = message.error,
                attachments = message.attachments.map {
                    ChatAttachment(
                        id = it.id,
                        name = it.name,
                        path = it.path,
                        content = it.content,
                        isCode = it.isCode,
                        language = it.language,
                        sizeBytes = it.sizeBytes
                    )
                },
                stoppedByUser = message.stoppedByUser
            )
        }

    private fun toSegment(segment: SegmentFile): ChatSegment? = when (segment.type) {
        "thinking" -> ChatSegment.Thinking(segment.text, segment.streaming)
        "text" -> ChatSegment.Text(segment.text)
        "tool" -> ChatSegment.ToolCallSegment(
            id = segment.id,
            call = ToolCall(segment.tool, segment.arguments),
            phase = runCatching { ToolPhase.valueOf(segment.phase) }.getOrDefault(ToolPhase.AWAITING_ARGS),
            startedAtMs = segment.startedAtMs,
            result = segment.resultText?.let { ToolResult(it, segment.resultError) },
            durationMs = segment.durationMs,
            outputTail = segment.outputTail
        )

        else -> null
    }
}