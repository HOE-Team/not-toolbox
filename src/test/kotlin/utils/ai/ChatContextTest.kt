// SPDX-FileCopyrightText: ©2026 HOE Team
// SPDX-License-Identifier: GPL-3.0-only
//
// Project: NOT Toolbox
// License: GPL-3.0 (see LICENSE file for details)

package utils.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ChatContextTest {

    @Test
    fun `attachment block is wrapped as fenced code and truncated`() {
        val attachment = ChatAttachment(
            id = 1,
            name = "Main.kt",
            content = "x".repeat(50),
            language = "kotlin"
        )
        val block = buildTextAttachmentBlock(attachment, limit = 20)
        assertTrue(block.contains("文件名：Main.kt"))
        assertTrue(block.contains("```kotlin"))
        assertTrue(block.contains("后续内容已截断"))
        assertTrue(block.contains("共 50 字符"))
    }

    @Test
    fun `tool output keeps head and tail with a marker`() {
        val text = "HEAD" + "x".repeat(200) + "TAIL"
        val result = truncateToolOutput(text, limit = 60)
        assertTrue(result.startsWith("HEAD"))
        assertTrue(result.endsWith("TAIL"))
        assertTrue(result.contains("已省略"))
    }

    @Test
    fun `trim keeps the minimum messages and drops a leading assistant`() {
        val history = listOf(
            LlmMessage("user", "u1"),
            LlmMessage("assistant", "a1"),
            LlmMessage("user", "u2"),
            LlmMessage("assistant", "a2"),
            LlmMessage("user", "u3")
        )
        val start = trimHistoryToBudget(history, budget = 1, minMessages = 2)
        // 最后两条是 assistant + user，开头不能是 assistant
        assertEquals(4, start)
        assertEquals(listOf("user"), history.subList(start, history.size).map { it.role })
    }

    @Test
    fun `summary prompt clips long messages and transcribes roles`() {
        val prompt = buildSummaryPrompt(
            previous = "旧摘要",
            messages = listOf(
                LlmMessage("user", "u".repeat(3_000)),
                LlmMessage("assistant", "a")
            )
        )
        assertTrue(prompt.contains("【已有摘要】"))
        assertTrue(prompt.contains("用户："))
        assertTrue(prompt.contains("助手："))
        assertTrue(prompt.contains("…"))
    }

    @Test
    fun `copyText joins intermediate segments and final answer`() {
        val assistant = ChatMessage(
            id = 1,
            role = ChatRole.ASSISTANT,
            text = "final",
            segments = listOf(ChatSegment.Text("intermediate"))
        )
        assertEquals("intermediate\n\nfinal", assistant.copyText())
        assertEquals("hello", ChatMessage(id = 2, role = ChatRole.USER, text = "hello").copyText())
    }

    @Test
    fun `raw error report keeps class message and cause chain`() {
        val error = IllegalStateException(
            "HTTP 401: invalid api key",
            java.net.ConnectException("Connection refused")
        )
        val report = rawErrorMessage(error)
        assertTrue(report.contains("java.lang.IllegalStateException"))
        assertTrue(report.contains("HTTP 401: invalid api key"))
        assertTrue(report.contains("java.net.ConnectException"))
        assertTrue(report.contains("Connection refused"))
        assertTrue(report.contains("Caused by:"))
    }
}