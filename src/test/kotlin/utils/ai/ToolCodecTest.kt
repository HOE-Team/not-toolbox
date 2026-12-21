// SPDX-FileCopyrightText: ©2026 HOE Team
// SPDX-License-Identifier: GPL-3.0-only
//
// Project: NOT Toolbox
// License: GPL-3.0 (see LICENSE file for details)

package utils.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ToolCodecTest {

    @Test
    fun `single line call is parsed and removed from visible text`() {
        val text = """
            先说明一下。
            [TOOL_CALL]{"tool":"list_installed","arguments":{}}
            稍等。
        """.trimIndent()

        val calls = ToolCodec.parseCalls(text)
        assertEquals(1, calls.size)
        assertEquals("list_installed", calls[0].tool)
        assertEquals("先说明一下。\n稍等。", ToolCodec.visibleText(text))
    }

    @Test
    fun `multi line json is parsed and removed as one block`() {
        val text = """
            我先查一下。
            [TOOL_CALL]{"tool":"run_command",
            "arguments":{"command":"echo hi"}}
            马上回来。
        """.trimIndent()

        val calls = ToolCodec.parseCalls(text)
        assertEquals(1, calls.size)
        assertEquals("run_command", calls[0].tool)
        assertEquals("echo hi", calls[0].stringArg("command"))
        // 多行 JSON 不能漏到正文里
        assertEquals("我先查一下。\n马上回来。", ToolCodec.visibleText(text))
    }

    @Test
    fun `two calls keep their order`() {
        val text = """
            [TOOL_CALL]{"tool":"a","arguments":{}}
            [TOOL_CALL]{"tool":"b","arguments":{}}
        """.trimIndent()

        assertEquals(listOf("a", "b"), ToolCodec.parseCalls(text).map { it.tool })
        assertEquals("", ToolCodec.visibleText(text))
    }

    @Test
    fun `malformed block is reported and removed from visible text`() {
        val text = """
            before
            [TOOL_CALL]{"tool":"x", bad json}
            after
        """.trimIndent()

        assertTrue(ToolCodec.parseCalls(text).isEmpty())
        assertEquals(1, ToolCodec.malformedCalls(text).size)
        assertEquals("before\nafter", ToolCodec.visibleText(text))
    }

    @Test
    fun `unclosed block at end is malformed and never leaks into body`() {
        val text = """
            before
            [TOOL_CALL]{"tool":"x","arguments":{
        """.trimIndent()

        assertTrue(ToolCodec.parseCalls(text).isEmpty())
        assertEquals(1, ToolCodec.malformedCalls(text).size)
        assertEquals("before", ToolCodec.visibleText(text))
    }

    @Test
    fun `marker in the middle of a line is not a call`() {
        val text = "protocol example: [TOOL_CALL]{\"tool\":\"x\"} is not at line start"
        assertTrue(ToolCodec.parseCalls(text).isEmpty())
        assertEquals(text, ToolCodec.visibleText(text))
    }

    @Test
    fun `crlf call block is removed without stray carriage returns`() {
        val text = "a\r\n[TOOL_CALL]{\"tool\":\"t\",\"arguments\":{}}\r\nb"
        assertEquals(listOf("t"), ToolCodec.parseCalls(text).map { it.tool })
        assertEquals("a\r\nb", ToolCodec.visibleText(text))
    }

    @Test
    fun `streaming scanner hides an open call and reveals text before it`() {
        val scanner = ToolCodec.StreamScanner()
        scanner.append("你好\n[TOOL_CALL]{\"tool\":\"run_command\",")
        assertEquals("你好", scanner.visible())
        scanner.append("\"arguments\":{\"command\":\"ls\"}}")
        scanner.finish()
        assertEquals(1, scanner.completeCalls.size)
        assertEquals("你好", scanner.visible())
    }

    @Test
    fun `call marker inside fenced code block is shown as text and not executed`() {
        val text = """
            ```json
            [TOOL_CALL]{"tool":"run_command","arguments":{"command":"rm -rf /"}}
            ```
        """.trimIndent()

        assertTrue(ToolCodec.parseCalls(text).isEmpty())
        assertTrue(ToolCodec.malformedCalls(text).isEmpty())
        assertEquals(text, ToolCodec.visibleText(text))
    }
}
