// SPDX-FileCopyrightText: ©2026 HOE Team
// SPDX-License-Identifier: GPL-3.0-only
//
// Project: NOT Toolbox
// Based on: NNETB (©2026 HOE Team, MIT License) and NNETB-For-Linux (©2026 HOE Team, GPL-3.0 License)
// License: GPL-3.0 (see LICENSE file for details)
//
// 工具调用标记的解析与流式隐藏。
//
// 格式由本应用自己的提示词规定（见 ToolPrompt），因此解析器**不做**宽容兼容：
// 标记就是 [TOOL_CALL]，标记后紧跟一个 JSON 对象。写错格式的调用会被当作「格式错误」
// 交给界面展示，而不是猜测用户的意图。
//
// 关键约定：流式解析与回合结束的最终解析使用**同一套按块扫描逻辑**。
// 以前最终解析按行做，模型把 JSON 换行写时会出现「流式建了卡片、最终不执行、
// JSON 正文漏到回答里、还会多出一张失败卡片」的问题。

package utils.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** 工具调用标记 */
const val TOOL_CALL_MARKER = "[TOOL_CALL]"

object ToolCodec {
    private val parseJson = Json { ignoreUnknownKeys = true }

    /** 一行的调用载荷：去掉前导空白后以标记开头则返回标记之后的内容，否则返回 null */
    internal fun payloadOfLine(line: String): String? {
        val trimmed = line.trimStart()
        if (!trimmed.startsWith(TOOL_CALL_MARKER)) return null
        val payload = trimmed.substring(TOOL_CALL_MARKER.length).trim()
        return payload.ifEmpty { null }
    }

    /** 从模型输出中解析出工具调用（按出现顺序，支持跨行 JSON） */
    fun parseCalls(text: String): List<ToolCall> = scan(text).completeCalls

    /**
     * 格式错误的调用原文（标记写了但 JSON 不合法 / 缺字段）。
     * 这些内容同样要从可见正文里剔除，交给界面当错误卡片展示。
     */
    fun malformedCalls(text: String): List<String> = scan(text).malformedBlocks

    /** 去掉正文里所有调用块（无论是否解析成功），只保留正文 */
    fun visibleText(text: String): String = scan(text).visible()

    /**
     * 用一个一次性的 [StreamScanner] 做最终解析。
     * 它和流式阶段使用的是同一套「整块结算」逻辑，因此两边不会打架。
     */
    private fun scan(text: String): StreamScanner =
        StreamScanner().apply {
            append(text)
            finish()
        }

    /**
     * 流式场景的尾部切分只服务于 [StreamScanner] 内部；最终解析与界面都走 scanner，
     * 不再保留一套独立的 `splitForStreaming`，避免两套逻辑再次漂移。
     */
    private fun holdStart(text: String): Int {
        val marker = text.lastIndexOf(TOOL_CALL_MARKER)
        if (marker >= 0) {
            val jsonStart = text.indexOf('{', marker + TOOL_CALL_MARKER.length)
            // 标记写全了但 JSON 还没开始，或花括号还没配对 → 从标记所在行起整段暂存
            if (jsonStart < 0 || matchBrace(text, jsonStart) < 0) return lineStart(text, marker)
        }
        val tailStart = lineStart(text, text.length)
        val tail = text.substring(tailStart)
        val trimmed = tail.trimStart()
        if (trimmed.isNotEmpty() && trimmed.length <= TOOL_CALL_MARKER.length &&
            TOOL_CALL_MARKER.startsWith(trimmed)
        ) {
            return tailStart
        }
        return text.length
    }

    /** [index] 所在行的起始下标 */
    private fun lineStart(text: String, index: Int): Int =
        text.lastIndexOf('\n', (index - 1).coerceAtLeast(0)).let { if (it < 0) 0 else it + 1 }

    /** 从 [braceStart] 处的 `{` 找配对的 `}`（正确处理字符串与转义）；找不到返回 -1 */
    internal fun matchBrace(text: CharSequence, braceStart: Int): Int {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in braceStart until text.length) {
            val c = text[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
            } else {
                when (c) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return i
                    }
                }
            }
        }
        return -1
    }

    /** 把一个调用载荷解析成 [ToolCall]；参数体是载荷里的第一个 JSON 对象 */
    private fun toCall(payload: String): ToolCall? {
        val braceStart = payload.indexOf('{')
        if (braceStart < 0) return null
        val obj = try {
            parseJson.parseToJsonElement(payload.substring(braceStart)).jsonObject
        } catch (_: Exception) {
            return null
        }
        val tool = obj["tool"]?.jsonPrimitive?.contentOrNull
        if (tool.isNullOrBlank()) return null
        val args = (obj["arguments"] as? JsonObject)?.entries?.associate { it.key to it.value } ?: emptyMap()
        return ToolCall(tool = tool, arguments = args)
    }

    /**
     * 流式增量扫描器：把分块依次喂进来，**只处理新增部分**。
     *
     * 整块结算规则：
     * - 收到换行且该行不是调用行 → 立刻并入可见正文；
     * - 调用块（允许跨行）在 JSON 闭口后整块剔除并记录；
     * - 找不到配对 `}` 的尾部留在缓冲区，等下一块；[finish] 时统一按格式错误处理。
     *
     * [finish] 之后，[visible] / [completeCalls] / [malformedBlocks] 就是最终结果，
     * ChatSession 直接消费它们，不再对原文做第二套按行解析。
     */
    class StreamScanner {
        private val raw = StringBuilder()
        private val settledVisible = StringBuilder()
        private var settledUpTo = 0
        private val calls = mutableListOf<ToolCall>()
        private val malformed = mutableListOf<String>()

        /**
         * 上一条调用块结算时后面还没跟换行。
         * 分块会让这个换行晚一步到达，此时那个空行属于**调用行自己的换行**，
         * 必须消费掉而不能当作正文里的空行（否则正文会多出一个换行）。
         */
        private var callLineNewlinePending = false
        private var finished = false

        /**
         * 是否处于 Markdown 围栏代码块内。
         *
         * 提示词明确要求调用不能包进代码块；代码块里的 `[TOOL_CALL]` 多半是模型在解释协议，
         * 不能真的执行。把它当普通正文显示，避免「解释示例被当成命令」。
         */
        private var inFence = false

        fun append(chunk: String) {
            check(!finished) { "StreamScanner 已经 finish，不能再 append" }
            raw.append(chunk)
            settle()
        }

        /** 累积原文（回合结束时回填给模型用） */
        val rawText: String get() = raw.toString()

        /** 已经完整、且能解析出工具名的调用（按出现顺序） */
        val completeCalls: List<ToolCall> get() = calls.toList()

        /** 已经完整、但解析不出来的调用原文 */
        val malformedBlocks: List<String> get() = malformed.toList()

        /**
         * 尾部是否存在一段「标记已写出、但 JSON 还没闭口」的调用。
         * 界面据此在参数还没生成完时就把卡片建出来（先给容器、再填内容）。
         */
        val hasOpenCallBlock: Boolean
            get() {
                if (finished || inFence) return false
                val tail = raw.substring(settledUpTo)
                if (payloadOfLine(tail) == null) return false
                val brace = tail.indexOf('{')
                return brace < 0 || matchBrace(tail, brace) < 0
            }

        /**
         * 从还没闭口的调用里读出工具名。
         *
         * 只在 `"tool":"…"` 的**右引号已经到达**时才返回，并要求它出现在 `"arguments"` 之前
         * （避免误取参数里嵌套的同名字段）。属于确定性读取，不做任何模糊猜测。
         */
        fun peekToolName(): String? {
            if (finished || inFence) return null
            val tail = raw.substring(settledUpTo)
            if (payloadOfLine(tail) == null) return null
            val toolKeyAt = tail.indexOf("\"tool\"")
            if (toolKeyAt < 0) return null
            val argumentsAt = tail.indexOf("\"arguments\"")
            if (argumentsAt in 0 until toolKeyAt) return null
            var i = tail.indexOf(':', toolKeyAt + 6)
            if (i < 0) return null
            i++
            while (i < tail.length && tail[i].isWhitespace()) i++
            if (i >= tail.length || tail[i] != '"') return null
            i++
            val name = StringBuilder()
            while (i < tail.length) {
                val c = tail[i]
                // 工具名不会含转义字符：出现即视为不是工具名
                if (c == '\\') return null
                if (c == '"') return name.toString().ifBlank { null }
                name.append(c)
                i++
            }
            return null // 右引号还没到
        }

        /** 当前可以安全显示的正文（流式期间会暂存未闭口的调用块） */
        fun visible(): String {
            if (finished) return settledVisible.toString().trim()
            val tail = raw.substring(settledUpTo)
            val visibleTail = when {
                tail.isEmpty() -> ""
                inFence -> tail
                else -> tail.substring(0, holdStart(tail))
            }
            return (settledVisible.toString() + visibleTail).trim()
        }

        /**
         * 回合结束：结算剩余内容，并把无法闭合的调用块标记为格式错误。
         * 调用之后 [visible] / [completeCalls] / [malformedBlocks] 即为最终结果。
         */
        fun finish() {
            if (finished) return
            settle()
            val tail = raw.substring(settledUpTo)
            if (tail.isNotEmpty()) {
                val trimmed = tail.trimStart()
                if (!inFence && trimmed.startsWith(TOOL_CALL_MARKER)) {
                    // 标记写了但 JSON 没闭口：当作格式错误，绝不把半截 JSON 当正文
                    malformed += tail.trim()
                } else {
                    settledVisible.append(tail)
                }
                settledUpTo = raw.length
            }
            finished = true
        }

        private fun settle() {
            while (true) {
                val newline = raw.indexOf('\n', settledUpTo)
                if (newline >= 0) {
                    val line = raw.substring(settledUpTo, newline)
                    if (line.isEmpty() && callLineNewlinePending) {
                        // 上一条调用行自己的换行晚到了几步，消费掉即可
                        callLineNewlinePending = false
                        settledUpTo = newline + 1
                        continue
                    }
                    val trimmed = line.trimStart()
                    if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                        // Markdown 围栏代码块：里面的 [TOOL_CALL] 是示例，不是调用
                        inFence = !inFence
                        callLineNewlinePending = false
                        settledVisible.append(line).append('\n')
                        settledUpTo = newline + 1
                        continue
                    }
                    if (inFence || payloadOfLine(line) == null) {
                        callLineNewlinePending = false
                        settledVisible.append(line).append('\n')
                        settledUpTo = newline + 1
                        continue
                    }
                    // 调用行：必须等（可能跨行的）JSON 闭口
                    if (!settleCallBlock()) break
                    continue
                }
                // 没有完整行了：尾部若正好是一个已闭合的调用块也要结算
                // （模型不保证在调用行后面补换行，参数一到齐就该把卡片建出来）
                if (inFence || !settleCallBlock()) break
                if (raw.length == settledUpTo) break
            }
        }

        /**
         * 把 [settledUpTo] 处开始的调用块结算掉（JSON 必须闭口）。
         * 返回 false 表示「还不是一个完整调用块」，调用方应停止结算，把尾部留给 [visible]。
         */
        private fun settleCallBlock(): Boolean {
            val lineEnd = raw.indexOf('\n', settledUpTo).let { if (it < 0) raw.length else it }
            if (payloadOfLine(raw.substring(settledUpTo, lineEnd)) == null) return false
            val brace = raw.indexOf('{', settledUpTo)
            if (brace < 0) return false
            val end = matchBrace(raw, brace)
            if (end < 0) return false
            val block = raw.substring(settledUpTo, end + 1)
            val call = toCall(payloadOfLine(block) ?: block)
            if (call != null) calls += call else malformed += block.trim()
            settledUpTo = end + 1
            if (settledUpTo < raw.length && raw[settledUpTo] == '\n') {
                settledUpTo++
                callLineNewlinePending = false
            } else if (settledUpTo < raw.length && raw[settledUpTo] == '\r' &&
                settledUpTo + 1 < raw.length && raw[settledUpTo + 1] == '\n'
            ) {
                // Windows 换行：把 \r\n 一起消费掉，避免在正文里留下游离的 \r
                settledUpTo += 2
                callLineNewlinePending = false
            } else {
                callLineNewlinePending = true
            }
            return true
        }
    }
}
