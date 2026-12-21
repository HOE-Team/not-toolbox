// SPDX-FileCopyrightText: ©2026 HOE Team
// SPDX-License-Identifier: GPL-3.0-only
//
// Project: NOT Toolbox
// License: GPL-3.0 (see LICENSE file for details)

package utils.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ConversationStoreTest {

    @Test
    fun `conversation with every segment type round trips`() {
        val id = "test-" + System.nanoTime()
        val messages = listOf(
            ChatMessage(
                id = 1,
                role = ChatRole.USER,
                text = "hello",
                attachments = listOf(ChatAttachment(id = 2, name = "Main.kt", content = "fun main() {}", isCode = true, language = "kotlin"))
            ),
            ChatMessage(
                id = 3,
                role = ChatRole.ASSISTANT,
                text = "final",
                segments = listOf(
                    ChatSegment.Thinking("thinking", streaming = false),
                    ChatSegment.Text("middle"),
                    ChatSegment.ToolCallSegment(
                        id = 4,
                        call = ToolCall("list_installed", mapOf("x" to kotlinx.serialization.json.JsonPrimitive("v"))),
                        phase = ToolPhase.DONE,
                        result = ToolResult("ok"),
                        durationMs = 12
                    )
                ),
                stoppedByUser = true
            )
        )
        try {
            val result = AiConversationStore.save(id, "test", 123L, messages)
            assertTrue(result.isSuccess, result.exceptionOrNull()?.stackTraceToString())
            val loaded = AiConversationStore.loadConversation(id)
            assertEquals(2, loaded?.messages?.size)
            assertEquals("hello", loaded?.messages?.first()?.text)
            assertEquals(1, loaded?.messages?.first()?.attachments?.size)
            assertEquals(3, loaded?.messages?.last()?.segments?.size)
            assertEquals("list_installed", (loaded?.messages?.last()?.segments?.last() as? ChatSegment.ToolCallSegment)?.call?.tool)
            assertEquals(true, loaded?.messages?.last()?.stoppedByUser)
        } finally {
            AiConversationStore.delete(id)
        }
    }
}