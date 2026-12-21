// SPDX-FileCopyrightText: ©2026 HOE Team
// SPDX-License-Identifier: GPL-3.0-only
//
// Project: NOT Toolbox
// License: GPL-3.0 (see LICENSE file for details)

package utils.ai

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class McpConfigTest {

    @Test
    fun `app config json round trips mcp servers`() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val config = AiAppConfig(
            models = listOf(AiModelConfig(id = "m1", name = "M", modelName = "x")),
            activeModelId = "m1",
            mcpServers = listOf(
                McpServer(id = "s1", name = "Files", url = "https://example.com/mcp", apiKey = "k")
            )
        )
        val decoded = json.decodeFromString<AiAppConfig>(json.encodeToString(config))
        assertEquals(1, decoded.mcpServers.size)
        assertEquals("Files", decoded.mcpServers[0].name)
        assertEquals("https://example.com/mcp", decoded.mcpServers[0].url)
        assertEquals("k", decoded.mcpServers[0].apiKey)
    }

    @Test
    fun `mcp exposed names are unique and sanitized`() {
        val server = McpServer(id = "s1", name = "My Server", url = "https://example.com/mcp")
        val tool = McpTool("read file", "read")
        val used = mutableSetOf<String>()
        val first = mcpExposedName(server, tool, used)
        val second = mcpExposedName(server, tool, used)
        assertTrue(first.startsWith("mcp__"))
        assertTrue(first.contains("My_Server"))
        assertEquals(first + "_2", second)
    }
}