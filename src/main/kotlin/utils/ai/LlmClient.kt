// SPDX-FileCopyrightText: ©2026 HOE Team
// SPDX-License-Identifier: GPL-3.0-only
//
// Project: NOT Toolbox
// Based on: NNETB (©2026 HOE Team, MIT License) and NNETB-For-Linux (©2026 HOE Team, GPL-3.0 License)
// License: GPL-3.0 (see LICENSE file for details)
//
// OpenAI 兼容协议的聊天补全客户端（Ktor CIO，支持流式 SSE）。这是与网络打交道的唯一一层。

package utils.ai

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.readLine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/** 发送给模型的一条消息 */
data class LlmMessage(val role: String, val content: String)

object LlmClient {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * 进程内共享的 HTTP 客户端。
     *
     * 不同代理地址需要不同的 `java.net.Proxy`，因此按代理配置缓存客户端；
     * 直接连接使用 key "direct"。每次请求都新建客户端会重新做 DNS/TCP/TLS 握手，
     * 首字延迟会被放大。
     */
    private val clients = ConcurrentHashMap<String, HttpClient>()

    private fun client(proxyUrl: String?): HttpClient {
        val normalized = proxyUrl?.trim()?.takeIf { it.isNotEmpty() }
        val key = normalized ?: "direct"
        return clients.computeIfAbsent(key) {
            HttpClient(CIO) {
                install(HttpTimeout) {
                    connectTimeoutMillis = 15_000
                    requestTimeoutMillis = 300_000
                    socketTimeoutMillis = 300_000
                }
                if (normalized != null) {
                    engine {
                        proxy = parseProxy(normalized)
                    }
                }
            }
        }
    }

    /** 支持 http://host:port、host:port、socks5://host:port（暂不支持代理用户名密码） */
    private fun parseProxy(raw: String): Proxy {
        val withScheme = if ("://" in raw) raw else "http://$raw"
        val uri = try {
            URI(withScheme)
        } catch (e: Exception) {
            throw IllegalArgumentException("代理地址无效：$raw", e)
        }
        val host = uri.host?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("代理地址缺少主机名：$raw")
        val isSocks = uri.scheme?.lowercase()?.startsWith("socks") == true
        val port = if (uri.port > 0) uri.port else if (isSocks) 1080 else 8080
        val type = if (isSocks) Proxy.Type.SOCKS else Proxy.Type.HTTP
        return Proxy(type, InetSocketAddress(host, port))
    }

    /** 非流式补全 */
    suspend fun complete(
        model: AiModelConfig,
        apiKey: String,
        messages: List<LlmMessage>,
        proxyUrl: String? = null
    ): Result<String> {
        return try {
            val response = client(proxyUrl).post(model.provider.chatCompletionsUrl(model.baseUrl)) {
                contentType(ContentType.Application.Json)
                header("Authorization", "Bearer $apiKey")
                header("Accept", "application/json")
                setBody(buildBody(model, messages, stream = false))
            }
            val text = response.bodyAsText()
            if (!response.status.isSuccess()) {
                Result.failure(IllegalStateException(describeFailure(response.status.value, text)))
            } else {
                val content = extractContent(text)
                if (content == null) {
                    Result.failure(IllegalStateException("响应中没有可用内容：" + text.take(300)))
                } else {
                    Result.success(content)
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * 流式补全。onDelta 收到正文增量，onReasoning 收到推理增量（如 DeepSeek 的 reasoning_content）。
     * 返回完整正文。
     *
     * 关键点：必须用 `preparePost(...).execute { }` 发起请求。`HttpClient.post/request` 会先把**整个响应体**
     * 读进内存再返回（Ktor 默认行为），此时 `bodyAsChannel()` 拿到的是内存里的完整字节流，SSE 增量会被
     * 合并成一次性返回，界面上就看不到逐字输出；只有 `execute` 里的响应体才是与连接绑定的实时通道。
     */
    suspend fun stream(
        model: AiModelConfig,
        apiKey: String,
        messages: List<LlmMessage>,
        onDelta: (String) -> Unit,
        onReasoning: (String) -> Unit = {},
        proxyUrl: String? = null
    ): Result<String> {
        val full = StringBuilder()
        var reasoningSeen = false
        return try {
            var sawEvent = false
            client(proxyUrl).preparePost(model.provider.chatCompletionsUrl(model.baseUrl)) {
                contentType(ContentType.Application.Json)
                header("Authorization", "Bearer $apiKey")
                header("Accept", "text/event-stream")
                setBody(buildBody(model, messages, stream = true))
            }.execute { response ->
                if (!response.status.isSuccess()) {
                    throw IllegalStateException(describeFailure(response.status.value, response.bodyAsText()))
                }
                val channel = response.bodyAsChannel()
                while (!channel.isClosedForRead) {
                    val line = channel.readLine() ?: break
                    val trimmed = line.trim()
                    if (trimmed.isEmpty()) continue
                    // SSE 允许 ":" 开头的注释行（部分网关用作心跳）
                    if (trimmed.startsWith(":")) continue
                    if (!trimmed.startsWith("data:")) continue
                    sawEvent = true
                    val payload = trimmed.removePrefix("data:").trim()
                    if (payload == "[DONE]") break
                    // 网关可能把错误写进 data: 事件里；不能把它当成空增量吞掉
                    apiError(payload)?.let { throw IllegalStateException("接口返回错误：$it") }
                    val delta = extractDelta(payload)
                    if (delta.reasoning.isNotEmpty()) {
                        reasoningSeen = true
                        onReasoning(delta.reasoning)
                    }
                    if (delta.content.isNotEmpty()) {
                        full.append(delta.content)
                        onDelta(delta.content)
                    }
                }
            }
            if (!sawEvent) {
                Result.failure(
                    IllegalStateException("流式响应没有返回任何数据，该网关可能不支持 stream；请在模型设置里关闭「流式输出」。")
                )
            } else if (full.isEmpty()) {
                Result.failure(
                    IllegalStateException(
                        if (reasoningSeen) {
                            "模型只返回了思考内容，没有正文；请重试或关闭思考模式。"
                        } else {
                            "流式响应没有返回任何内容"
                        }
                    )
                )
            } else {
                Result.success(full.toString())
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // ---- 请求体与响应解析 ----

    private fun buildBody(model: AiModelConfig, messages: List<LlmMessage>, stream: Boolean): String {
        val array = buildJsonArray {
            for (message in messages) {
                add(buildJsonObject {
                    put("role", message.role)
                    put("content", message.content)
                })
            }
        }
        val obj = buildJsonObject {
            put("model", model.modelName.ifBlank { "gpt-4o-mini" })
            put("messages", array)
            put("stream", stream)
            // 支持该参数的提供商一律显式声明思考开关：不声明时部分 DeepSeek 系模型会默认开启思考，
            // 思考阶段只推 reasoning_content，正文迟迟不开始，界面上看着就像「伪流式」。
            if (model.provider.supportsThinking) {
                put("thinking", buildJsonObject {
                    put("type", if (model.thinkingEnabled) "enabled" else "disabled")
                })
            }
        }
        return obj.toString()
    }

    private fun describeFailure(status: Int, body: String): String {
        val apiMessage = try {
            json.parseToJsonElement(body).jsonObject["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
        } catch (_: Exception) {
            null
        }
        if (!apiMessage.isNullOrBlank()) return "接口返回 HTTP $status：$apiMessage"
        return "接口返回 HTTP " + status + "：" + body.take(300)
    }

    /** 从 SSE 的 data 载荷里提取网关错误；没有错误返回 null */
    private fun apiError(payload: String): String? = try {
        val root = json.parseToJsonElement(payload).jsonObject
        when (val error = root["error"]) {
            is JsonObject -> error["message"]?.jsonPrimitive?.contentOrNull
                ?: error.toString().take(300)
            is JsonPrimitive -> error.contentOrNull
            null -> null
            else -> error.toString().take(300)
        }
    } catch (_: Exception) {
        null
    }

    /** 非流式响应里的正文（部分模型只给 reasoning_content，也一并取用） */
    private fun extractContent(body: String): String? = try {
        val root = json.parseToJsonElement(body).jsonObject
        val first = (root["choices"] as? JsonArray)?.firstOrNull()?.jsonObject
        val message = first?.get("message")?.jsonObject
        val content = message?.get("content")?.jsonPrimitive?.contentOrNull
        if (!content.isNullOrBlank()) {
            content
        } else {
            message?.get("reasoning_content")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        }
    } catch (_: Exception) {
        null
    }

    /** 一个流式分块里的正文与推理内容 */
    private data class Delta(val content: String, val reasoning: String)

    private fun extractDelta(payload: String): Delta = try {
        val root = json.parseToJsonElement(payload).jsonObject
        val first = (root["choices"] as? JsonArray)?.firstOrNull()?.jsonObject
        val delta = first?.get("delta")?.jsonObject
        Delta(
            content = delta?.get("content")?.jsonPrimitive?.contentOrNull ?: "",
            reasoning = delta?.get("reasoning_content")?.jsonPrimitive?.contentOrNull ?: ""
        )
    } catch (_: Exception) {
        Delta("", "")
    }
}

/**
 * 把异常原样整理成可读的原始错误报告，不做「请检查网络」这类模糊翻译。
 *
 * 保留异常类名、完整 message 和 cause 链，界面直接显示；用户/开发者据此定位
 * 真正的原因（HTTP 状态、网关错误、TLS/代理异常等）。
 */
fun rawErrorMessage(e: Throwable): String = buildString {
    var current: Throwable? = e
    val seen = HashSet<Throwable>()
    var depth = 0
    while (current != null && depth < 6 && seen.add(current)) {
        if (depth > 0) append("\nCaused by: ")
        append(current.javaClass.name)
        val message = current.message?.trim()
        if (!message.isNullOrEmpty()) append(": ").append(message)
        current = current.cause
        depth++
    }
}.ifEmpty { e.toString() }
