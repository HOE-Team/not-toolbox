// SPDX-FileCopyrightText: ©2026 HOE Team
// SPDX-License-Identifier: GPL-3.0-only
//
// Project: NOT Toolbox
// Based on: NNETB (©2026 HOE Team, MIT License) and NNETB-For-Linux (©2026 HOE Team, GPL-3.0 License)
// License: GPL-3.0 (see LICENSE file for details)
//
// 会话模型：消息、时间线分段、工具调用与其结果

package utils.ai

import androidx.compose.runtime.Immutable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** 聊天消息发送方 */
enum class ChatRole { USER, ASSISTANT }

/**
 * 一条用户消息携带的文本/代码附件。
 *
 * 桌面端不复制文件，只记录用户选中的本地路径；发送时按需读取，避免把整份
 * 文件内容常驻消息列表（与 OpenDroidChat 的附件按需读取逻辑一致）。
 * [content] 只作为路径失效时的兜底（例如测试或从外部导入的消息）。
 */
@Immutable
data class ChatAttachment(
    val id: Long,
    val name: String,
    val path: String? = null,
    val content: String? = null,
    val isCode: Boolean = false,
    val language: String? = null,
    val sizeBytes: Long = 0L
)

/** 复制一条消息时使用的纯文本：中间正文分段 + 最终回答，按顺序拼回。 */
fun ChatMessage.copyText(): String {
    if (role == ChatRole.USER) return text
    val parts = buildList {
        segments.filterIsInstance<ChatSegment.Text>().forEach { segment ->
            if (segment.text.isNotBlank()) add(segment.text)
        }
        if (text.isNotBlank()) add(text)
    }
    return parts.joinToString("\n\n").trim()
}

/** 一次工具调用（由模型输出解析而来）。 */
@Immutable
data class ToolCall(
    val tool: String,
    val arguments: Map<String, JsonElement> = emptyMap()
) {
    /** 供界面展示的简要说明（会截断长参数） */
    fun summary(): String {
        if (arguments.isEmpty()) return tool
        val parts = arguments.entries.map { entry -> entry.key + "=" + shorten(entry.value.toString()) }
        return tool + "(" + parts.joinToString(", ") + ")"
    }

    /**
     * 完整参数说明，**不截断**。
     *
     * 写操作确认框必须用这个：用户批准的前提是能看到完整命令/参数，
     * 截断展示会让命令尾部变成盲区。
     */
    fun fullSummary(): String {
        if (arguments.isEmpty()) return tool
        val parts = arguments.entries.map { entry ->
            val value = entry.value.toString().trim('"')
            entry.key + "=" + value
        }
        return tool + "(" + parts.joinToString(", ") + ")"
    }

    private fun shorten(raw: String): String {
        val text = raw.trim('"')
        return if (text.length <= 60) text else text.take(60) + "..."
    }
}

/** 从调用参数里读取一个字符串（缺失或类型不符返回 null） */
fun ToolCall.stringArg(name: String): String? = (arguments[name] as? JsonPrimitive)?.contentOrNull

/** 从调用参数里读取一个整数 */
fun ToolCall.intArg(name: String): Int? = (arguments[name] as? JsonPrimitive)?.intOrNull

/** 从调用参数里读取一个布尔值 */
fun ToolCall.boolArg(name: String): Boolean? = (arguments[name] as? JsonPrimitive)?.booleanOrNull

/** 工具执行结果 */
@Immutable
data class ToolResult(
    val text: String,
    val isError: Boolean = false
)

/**
 * 助手消息中的分段：思考块 / 工具调用块。
 *
 * 分段列表是一条**线性时间线**：列表顺序 = 界面展示顺序。分段只按发生顺序追加，
 * 界面按列表顺序自上而下渲染。
 *
 * 两处约定：
 * - 一段思考 = 一次连续的推理输出：正文开始输出或开始调用工具即封口（`streaming = false`），
 *   之后的推理增量会新起一段，否则多轮思考会粘成一块。
 * - 工具容器由 [ChatSession] 分配 [ToolCallSegment.id]，界面按 id 就地更新；
 *   **不要**按工具名匹配（模型可能连续调用同名工具）。
 */
/**
 * 工具卡片的阶段。
 *
 * 以前只有一个 `pending` 布尔量，于是「排队等前序调用」和「等待用户确认」都被显示成了「执行中」——
 * 界面在骗人。现在阶段显式化，界面按阶段给出对应文案。
 */
enum class ToolPhase(val isPending: Boolean) {
    /** 生成参数（调用的 JSON 还没闭口） */
    AWAITING_ARGS(true),

    /** 已就绪、排在同轮其它调用之后等待执行 */
    QUEUED(true),

    /** 等待用户授权（写操作 / 终端命令） */
    AWAITING_CONFIRM(true),

    /** 正在执行 */
    RUNNING(true),

    /** 执行完成 */
    DONE(false),

    /** 用户拒绝执行 */
    REJECTED(false),

    /** 执行失败或被判定为格式错误 */
    FAILED(false)
}

/** 工具名尚未识别时的占位徽标 */
const val TOOL_PLACEHOLDER = "工具调用"

@Immutable
sealed class ChatSegment {
    /** 一段思考；[streaming] 为 true 表示这段还在增长（界面显示「思考中」并自动展开） */
    @Immutable
    data class Thinking(val text: String, val streaming: Boolean = false) : ChatSegment()

    /**
     * 工具轮次之间的正文说明。
     *
     * 时间线以前只保留「最终回答」的正文，模型先说一句「我先查一下」再调用工具时，
     * 这句话会在下一轮请求开始时被覆盖掉。现在把每轮已完成的正文作为独立节点保留，
     * 最终回答仍然走 [ChatMessage.text] 的最后一个气泡。
     */
    @Immutable
    data class Text(val text: String) : ChatSegment()

    /**
     * 一次工具调用。卡片由 [ChatSession] 分配 [id]，界面按 id 就地更新。
     *
     * @param phase 卡片阶段（决定界面文案与是否转圈）
     * @param startedAtMs 执行开始时刻（0 = 还没开始），界面据此显示已耗时
     */
    @Immutable
    data class ToolCallSegment(
        val id: Long,
        val call: ToolCall,
        val phase: ToolPhase = ToolPhase.AWAITING_ARGS,
        val startedAtMs: Long = 0L,
        val result: ToolResult? = null,
        val durationMs: Long = 0L,
        /** 长任务的实时输出尾部（运行中展示，例如安装进度） */
        val outputTail: String = ""
    ) : ChatSegment() {
        val pending: Boolean get() = phase.isPending
    }
}

/** 界面上的一条消息 */
@Immutable
data class ChatMessage(
    val id: Long,
    val role: ChatRole,
    val text: String = "",
    val segments: List<ChatSegment> = emptyList(),
    val streaming: Boolean = false,
    val error: String? = null,
    /** 用户消息附带的文本/代码文件（以代码块内联发送给模型） */
    val attachments: List<ChatAttachment> = emptyList(),
    /** 用户手动停止的回答：界面会留一行灰色说明，说明这条不是自然结束的 */
    val stoppedByUser: Boolean = false
)
