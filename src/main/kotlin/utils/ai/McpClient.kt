// SPDX-FileCopyrightText: ©2026 HOE Team
// SPDX-License-Identifier: GPL-3.0-only
//
// Project: NOT Toolbox
// License: GPL-3.0 (see LICENSE file for details)
//
// MCP (Model Context Protocol) Streamable HTTP 客户端，参考 OpenDroidChat 的 McpClient。

package utils.ai

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.readLine
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.concurrent.atomic.AtomicInteger

@Serializable
data class McpServer(
    val id: String = java.util.UUID.randomUUID().toString(),
    val name: String,
    val url: String,
    val description: String = "",
    val enabled: Boolean = true,
    val apiKey: String = ""
)

data class McpTool(
    val name: String,
    val description: String = "",
    val inputSchema: String? = null
)

data class McpToolResult(
    val text: String,
    val isError: Boolean = false
)

data class McpProbeResult(
    val success: Boolean,
    val toolCount: Int,
    val elapsedMs: Int,
    val error: String?
)

/** 当前会话中暴露给模型的一个 MCP 工具 */
data class McpBinding(
    val server: McpServer,
    val tool: McpTool,
    val exposedName: String,
    val spec: ToolSpec
)

/** 把服务器名/工具名压成可安全放进 JSON 工具名的标识，并保证会话内唯一。 */
fun mcpExposedName(server: McpServer, tool: McpTool, used: MutableSet<String>): String {
    fun clean(raw: String): String = raw.trim().replace(Regex("[^A-Za-z0-9_-]+"), "_").ifBlank { "x" }
    val base = "mcp__" + clean(server.name) + "__" + clean(tool.name)
    var name = base
    var suffix = 2
    while (!used.add(name)) {
        name = base + "_" + suffix
        suffix++
    }
    return name
}

class McpClient {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val client = HttpClient(CIO) {
        install(HttpTimeout) {
            requestTimeoutMillis = 60_000
            connectTimeoutMillis = 15_000
        }
        expectSuccess = false
    }

    private data class Session(val protocolVersion: String, val sessionId: String?, val supportsInitialize: Boolean)

    private class McpHttpException(val status: Int, message: String) : Exception(message)

    private val sessions = mutableMapOf<String, Session>()
    private val toolsCache = mutableMapOf<String, List<McpTool>>()
    private val toolsCacheLock = Any()
    private val nextRequestId = AtomicInteger(1)

    suspend fun listTools(server: McpServer, forceRefresh: Boolean = false): List<McpTool> {
        val key = cacheKey(server)
        if (!forceRefresh) {
            synchronized(toolsCacheLock) { toolsCache[key] }?.let { return it }
        }
        return runCatching { fetchTools(server) }
            .getOrElse { synchronized(toolsCacheLock) { toolsCache[key] } ?: emptyList() }
            .also { tools ->
                if (tools.isNotEmpty()) synchronized(toolsCacheLock) { toolsCache[key] = tools }
            }
    }

    fun invalidateServer(serverId: String) {
        synchronized(toolsCacheLock) {
            toolsCache.keys.removeAll { it.startsWith(serverId + "|") }
        }
        synchronized(sessions) {
            sessions.keys.removeAll { it.startsWith(serverId + "|") }
        }
    }

    suspend fun probe(server: McpServer): McpProbeResult {
        val started = System.currentTimeMillis()
        synchronized(sessions) { sessions.remove(server.id + "|" + server.url) }
        invalidateServer(server.id)
        return runCatching { fetchTools(server) }.fold(
            onSuccess = { tools ->
                val elapsed = (System.currentTimeMillis() - started).toInt()
                if (tools.isNotEmpty()) {
                    synchronized(toolsCacheLock) { toolsCache[cacheKey(server)] = tools }
                    McpProbeResult(true, tools.size, elapsed, null)
                } else {
                    McpProbeResult(false, 0, elapsed, "服务器没有返回任何工具")
                }
            },
            onFailure = { error ->
                McpProbeResult(
                    false, 0, (System.currentTimeMillis() - started).toInt(),
                    rawErrorMessage(error)
                )
            }
        )
    }

    private fun cacheKey(server: McpServer): String =
        server.id + "|" + server.url + "|" + server.apiKey.hashCode()

    private suspend fun fetchTools(server: McpServer): List<McpTool> {
        val session = ensureSession(server)
        val tools = mutableListOf<McpTool>()
        var cursor: String? = null
        var page = 0
        while (page < MAX_TOOL_PAGES) {
            page++
            val params = cursor?.takeIf { it.isNotBlank() }?.let { value ->
                buildJsonObject { put("cursor", value) }
            }
            val response = if (page == 1) {
                rpc(server, session, "tools/list", params)
            } else {
                runCatching { rpc(server, session, "tools/list", params) }.getOrNull() ?: break
            }
            val result = response["result"] as? JsonObject ?: break
            (result["tools"] as? JsonArray)?.forEach { element ->
                val obj = element as? JsonObject ?: return@forEach
                val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                tools += McpTool(
                    name = name,
                    description = obj["description"]?.jsonPrimitive?.contentOrNull ?: "",
                    inputSchema = obj["inputSchema"]?.toString()
                )
            }
            val next = result["nextCursor"]?.jsonPrimitive?.contentOrNull
            if (next.isNullOrBlank() || next == cursor) break
            cursor = next
        }
        return tools
    }

    suspend fun callTool(
        server: McpServer,
        toolName: String,
        arguments: Map<String, JsonElement>
    ): McpToolResult {
        val session = runCatching { ensureSession(server) }.getOrElse {
            return McpToolResult("MCP 调用失败：" + rawErrorMessage(it), isError = true)
        }
        val params = buildJsonObject {
            put("name", toolName)
            put("arguments", buildJsonObject { arguments.forEach { (k, v) -> put(k, v) } })
        }
        val response = try {
            rpc(server, session, "tools/call", params)
        } catch (e: Exception) {
            return McpToolResult("MCP 调用失败：" + rawErrorMessage(e), isError = true)
        }
        val error = response["error"]
        if (error != null && error !is JsonNull) {
            val message = if (error is JsonObject) {
                error["message"]?.jsonPrimitive?.contentOrNull ?: error.toString()
            } else {
                error.toString()
            }
            return McpToolResult("MCP 调用失败：$message", isError = true)
        }
        val result = response["result"] as? JsonObject
            ?: return McpToolResult("MCP 调用失败：服务器没有返回 result", isError = true)
        val text = extractTextContent(result)
        return if (result["isError"]?.jsonPrimitive?.booleanOrNull == true) {
            McpToolResult("MCP 调用失败：$text", isError = true)
        } else {
            McpToolResult(text)
        }
    }

    private suspend fun ensureSession(server: McpServer): Session {
        val key = server.id + "|" + server.url
        synchronized(sessions) { sessions[key] }?.let { return it }
        val initializeBody = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", nextRequestId.getAndIncrement())
            put("method", "initialize")
            put("params", buildJsonObject {
                put("protocolVersion", MCP_PROTOCOL_VERSION)
                put("capabilities", buildJsonObject {})
                put("clientInfo", buildJsonObject {
                    put("name", CLIENT_NAME)
                    put("version", CLIENT_VERSION)
                })
            })
        }
        val probe = runCatching {
            exchange(server, null, initializeBody, expectsResponse = true)
        }.getOrNull()
        val result = (probe?.body as? JsonObject)?.get("result") as? JsonObject
        if (result == null) {
            val legacy = Session("", probe?.sessionId, false)
            synchronized(sessions) { sessions[key] = legacy }
            return legacy
        }
        val negotiated = result["protocolVersion"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() } ?: MCP_PROTOCOL_VERSION
        val session = Session(negotiated, probe.sessionId, true)
        synchronized(sessions) { sessions[key] = session }
        runCatching {
            exchange(
                server, session,
                buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("method", "notifications/initialized")
                },
                expectsResponse = false
            )
        }
        return session
    }

    private suspend fun rpc(
        server: McpServer,
        session: Session,
        method: String,
        params: JsonObject? = null
    ): JsonObject {
        fun buildBody(): JsonObject = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", nextRequestId.getAndIncrement())
            put("method", method)
            if (params != null) put("params", params)
        }
        val body = buildBody()
        val parsed = try {
            exchange(server, session, body, expectsResponse = true).body
        } catch (e: McpHttpException) {
            if (e.status == 404 && session.sessionId != null) {
                synchronized(sessions) { sessions.remove(server.id + "|" + server.url) }
                val renewed = ensureSession(server)
                exchange(server, renewed, buildBody(), expectsResponse = true).body
            } else {
                throw e
            }
        }
        val element = parsed ?: throw IllegalStateException("MCP 服务器没有返回可解析的响应")
        return element as? JsonObject ?: throw IllegalStateException("MCP 响应不是 JSON-RPC 对象")
    }

    private suspend fun exchange(
        server: McpServer,
        session: Session?,
        body: JsonObject,
        expectsResponse: Boolean
    ): ExchangeResult = client.preparePost(server.url) {
        contentType(ContentType.Application.Json)
        header(HttpHeaders.Accept, ACCEPT_HEADER)
        if (server.apiKey.isNotBlank()) header(HttpHeaders.Authorization, "Bearer " + server.apiKey.trim())
        session?.sessionId?.let { header(SESSION_HEADER, it) }
        session?.protocolVersion?.takeIf { it.isNotBlank() }?.let { header(PROTOCOL_VERSION_HEADER, it) }
        setBody(body.toString())
    }.execute { response ->
        val returnedSessionId = response.headers[SESSION_HEADER]
        if (returnedSessionId != null && session != null) {
            synchronized(sessions) {
                sessions[server.id + "|" + server.url] = session.copy(sessionId = returnedSessionId)
            }
        }
        if (!expectsResponse) return@execute ExchangeResult(null, returnedSessionId)
        if (!response.status.isSuccess()) {
            val detail = runCatching { response.bodyAsText() }.getOrDefault("").take(300)
            throw McpHttpException(
                response.status.value,
                "MCP 服务器返回 HTTP ${response.status.value}" + if (detail.isBlank()) "" else "：$detail"
            )
        }
        val expectedId = (body["id"] as? JsonPrimitive)?.contentOrNull
        val isSse = response.contentType()?.match(ContentType.Text.EventStream) == true
        val parsed = if (isSse) readSseMessage(response, expectedId) else {
            runCatching { json.parseToJsonElement(response.bodyAsText()) }.getOrNull()
        }
        ExchangeResult(parsed, returnedSessionId)
    }

    private suspend fun readSseMessage(
        response: io.ktor.client.statement.HttpResponse,
        expectedId: String?
    ): JsonElement? {
        val channel = response.bodyAsChannel()
        val data = StringBuilder()
        var message: JsonElement? = null
        while (true) {
            val line = channel.readLine() ?: break
            if (line.isBlank()) {
                if (data.isNotEmpty()) {
                    val parsed = runCatching { json.parseToJsonElement(data.toString()) }.getOrNull()
                    data.clear()
                    if (parsed != null && matchesId(parsed, expectedId)) {
                        message = parsed
                        break
                    }
                }
                continue
            }
            if (line.startsWith("data:")) {
                if (data.isNotEmpty()) data.append('\n')
                data.append(line.removePrefix("data:").trimStart())
            }
        }
        if (message == null && data.isNotEmpty()) {
            val parsed = runCatching { json.parseToJsonElement(data.toString()) }.getOrNull()
            if (parsed != null && matchesId(parsed, expectedId)) message = parsed
        }
        return message
    }

    private fun matchesId(element: JsonElement, expectedId: String?): Boolean {
        val obj = element as? JsonObject ?: return false
        val actual = obj["id"]?.jsonPrimitive?.contentOrNull ?: return false
        return expectedId == null || actual == expectedId
    }

    private fun extractTextContent(result: JsonObject): String {
        val content = result["content"] as? JsonArray
            ?: return result["structuredContent"]?.toString() ?: result.toString()
        val sb = StringBuilder()
        content.forEach { element ->
            val obj = element as? JsonObject ?: return@forEach
            when (obj["type"]?.jsonPrimitive?.contentOrNull) {
                "text" -> obj["text"]?.jsonPrimitive?.contentOrNull?.let { sb.append(it) }
                else -> sb.append(element.toString())
            }
            sb.append('\n')
        }
        return sb.toString().trim()
    }

    private data class ExchangeResult(val body: JsonElement?, val sessionId: String?)

    companion object {
        private const val MCP_PROTOCOL_VERSION = "2025-06-18"
        private const val CLIENT_NAME = "NOT Toolbox"
        private const val CLIENT_VERSION = "1.0.0"
        private const val SESSION_HEADER = "Mcp-Session-Id"
        private const val PROTOCOL_VERSION_HEADER = "MCP-Protocol-Version"
        private const val ACCEPT_HEADER = "application/json, text/event-stream"
        private const val MAX_TOOL_PAGES = 10
    }
}