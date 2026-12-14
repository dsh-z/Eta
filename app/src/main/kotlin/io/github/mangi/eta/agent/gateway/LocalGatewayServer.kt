package io.github.mangi.eta.agent.gateway

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedWriter
import java.io.IOException
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.net.BindException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Locale
import java.util.UUID
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** OkHttp 客户端默认构造；独立函数便于测试注入与统一超时。 */
internal fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(300, TimeUnit.SECONDS)
    .writeTimeout(60, TimeUnit.SECONDS)
    .build()

/**
 * 本地流式 HTTP 网关：把对外暴露的虚拟模型名路由到多条上游渠道并自动故障转移。
 *
 * 纯 JVM 实现（不依赖 Android Context）。自带最小 HTTP/1.1 服务端
 * （参考 [io.github.mangi.eta.agent.mcp.server.McpHttpServer]：支持 Content-Length 与 chunked 请求体），
 * 上游调用走 OkHttp；OpenAI 流式响应以 chunked + SSE 逐块透传。
 */
internal class LocalGatewayServer(
    private val bindAddress: String = "127.0.0.1",
    private val port: Int = 3425,
    private val candidateProvider: (virtualModel: String) -> List<GatewayUpstreamNode>,
    private val virtualModelsProvider: () -> List<String> = { emptyList() },
    private val onNodeResult: (nodeId: String, success: Boolean) -> Unit = { _, _ -> },
    private val onRequestLog: (GatewayRequestLog) -> Unit = {},
    private val httpClient: OkHttpClient = defaultOkHttpClient(),
    /** `protocol == "workbuddy"` 时按 `node.apiKey`（即 sessionId）取会话；返回 null 视为节点失败并 Failover。 */
    private val workBuddySessionProvider: ((sessionId: String) -> WorkBuddySession?)? = null,
    /** 刷新 WorkBuddy 会话（阻塞调用）；返回 null 表示刷新失败。 */
    private val onWorkBuddyRefresh: ((WorkBuddySession) -> WorkBuddySession?)? = null,
) : AutoCloseable {

    private val closed = AtomicBoolean(false)
    private val serverSocket = ServerSocket()
    private val threadIds = AtomicInteger()
    private val logIds = AtomicLong()
    private val openSockets = java.util.concurrent.ConcurrentHashMap.newKeySet<Socket>()
    private val workers = ThreadPoolExecutor(
        0, 16, 60L, TimeUnit.SECONDS, SynchronousQueue<Runnable>(),
    ) { runnable -> Thread(runnable, "eta-gateway-http-${threadIds.incrementAndGet()}").apply { isDaemon = true } }
    private val acceptThread = Thread(::acceptLoop, "eta-gateway-accept").apply { isDaemon = true }

    /** 实际绑定成功的端口；未启动时为 -1。 */
    @Volatile
    var actualPort: Int = -1
        private set

    /** 绑定端口，被占用时顺延尝试 [port]+1..+10，最后回落到随机端口；返回实际端口。 */
    fun start(): Int {
        val candidates = buildList {
            add(port)
            addAll(port + 1..port + 10)
            add(0)
        }
        var bound: Int? = null
        for (candidate in candidates) {
            try {
                serverSocket.reuseAddress = true
                serverSocket.bind(InetSocketAddress(bindAddress, candidate), BACKLOG)
                bound = serverSocket.localPort
                break
            } catch (_: BindException) {
                // 端口被占用，尝试下一个候选端口
            }
        }
        val resolved = bound ?: throw IOException("unable to bind gateway on $bindAddress (tried $port..$port+10 and 0)")
        actualPort = resolved
        acceptThread.start()
        return resolved
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { serverSocket.close() }
        openSockets.forEach { runCatching { it.close() } }
        workers.shutdownNow()
    }

    private fun acceptLoop() {
        while (!closed.get()) {
            val socket = try {
                serverSocket.accept()
            } catch (_: IOException) {
                if (closed.get()) return else continue
            }
            try {
                workers.execute { serve(socket) }
            } catch (_: RejectedExecutionException) {
                runCatching { writeSimpleResponse(socket.getOutputStream(), 503, errorJson("gateway overloaded")) }
                runCatching { socket.close() }
            }
        }
    }

    private fun serve(socket: Socket) {
        openSockets += socket
        try {
            socket.soTimeout = IDLE_TIMEOUT_MS
            socket.tcpNoDelay = true
            val input = java.io.BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()
            while (!closed.get()) {
                val parsed = try {
                    readRequest(input) ?: return
                } catch (_: HttpParseException) {
                    writeSimpleResponse(output, 400, errorJson("bad request"), keepAlive = false)
                    return
                }
                when (parsed.request.method to parsed.request.path) {
                    "GET" to "/health" -> writeSimpleResponse(output, 200, healthBody(), parsed.keepAlive)
                    "GET" to "/v1/models" -> writeSimpleResponse(output, 200, modelsBody(), parsed.keepAlive)
                    "POST" to "/v1/chat/completions" -> handleChatCompletions(parsed.request, output, parsed.keepAlive)
                    "POST" to "/v1/messages" -> handleMessages(parsed.request, output, parsed.keepAlive)
                    else -> writeSimpleResponse(output, 404, errorJson("not found"), parsed.keepAlive)
                }
                if (!parsed.keepAlive) return
            }
        } catch (_: IOException) {
            // 超时或对端断开
        } finally {
            openSockets -= socket
            runCatching { socket.close() }
        }
    }

    // ---------------------------------------------------------------- routes

    private fun healthBody(): String = """{"ok":true,"gateway":"eta-local-gateway"}"""

    private fun modelsBody(): String {
        val models = virtualModelsProvider().ifEmpty { listOf(DEFAULT_VIRTUAL_MODEL) }
        val data = buildJsonArray {
            models.forEach { model ->
                add(buildJsonObject {
                    put("id", model)
                    put("object", "model")
                    put("owned_by", "eta-local-gateway")
                })
            }
        }
        return JsonObject(mapOf("object" to JsonPrimitive("list"), "data" to data)).toString()
    }

    private fun handleChatCompletions(request: HttpRequest, output: OutputStream, keepAlive: Boolean) {
        val bodyText = request.body.toString(Charsets.UTF_8)
        val payload = runCatching { Json.parseToJsonElement(bodyText).jsonObject }.getOrNull()
        if (payload == null) {
            writeSimpleResponse(output, 400, errorJson("invalid JSON body"), keepAlive)
            return
        }
        val virtualModel = payload["model"]?.jsonPrimitive?.contentOrNull ?: ""
        val stream = payload["stream"]?.jsonPrimitive?.takeIf { it !is JsonNull }?.content?.toBooleanStrictOrNull() ?: false
        val candidates = candidateProvider(virtualModel)
        if (candidates.isEmpty()) {
            writeSimpleResponse(output, 502, errorJson("no upstream node available for model '$virtualModel'"), keepAlive)
            return
        }
        val startedAt = System.currentTimeMillis()
        var lastError: String? = null
        // 一旦 200 响应头已写给客户端，后续异常严禁 failover：同一条连接上写第二个
        // HTTP 响应头会把客户端流彻底污染（表现为“断流/乱码/重复响应”）。
        var clientCommitted = false
        candidates.forEachIndexed { attemptIndex, node ->
            try {
                if (node.protocol.equals(PROTOCOL_WORKBUDDY, ignoreCase = true)) {
                    when (val outcome = executeWorkBuddy(
                        node, payload, stream, output, keepAlive, virtualModel, startedAt, attemptIndex,
                        onHeadersCommitted = { clientCommitted = true },
                    )) {
                        is WorkBuddyOutcome.Done -> return
                        is WorkBuddyOutcome.Failover -> lastError = outcome.message
                    }
                    return@forEachIndexed
                }
                val upstreamBody = if (node.protocol == PROTOCOL_ANTHROPIC) {
                    openAiToAnthropicRequest(payload, node.modelId).toString()
                } else {
                    JsonObject(payload + ("model" to JsonPrimitive(node.modelId))).toString()
                }
                val call = when (node.protocol) {
                    PROTOCOL_ANTHROPIC -> buildAnthropicRequest(node, upstreamBody, stream)
                    else -> buildOpenAiRequest(node, upstreamBody, stream)
                }
                httpClient.newCall(call).execute().use { response ->
                    val code = response.code
                    if (code == 429 || code >= 500) {
                        lastError = "node '${node.name}' returned HTTP $code"
                        onNodeResult(node.id, false)
                        return@forEachIndexed
                    }
                    if (code != 200) {
                        val errorText = response.body?.string().orEmpty().take(500)
                        lastError = "node '${node.name}' returned HTTP $code: $errorText"
                        onNodeResult(node.id, false)
                        return@forEachIndexed
                    }
                    val elapsed = System.currentTimeMillis() - startedAt
                    if (stream) {
                        relayStream(
                            response, output, node, virtualModel, attemptIndex, elapsed, keepAlive,
                            onHeadersCommitted = { clientCommitted = true },
                        )
                        // 流完整结束才算节点成功；中途断流由 catch 统一标记失败一次。
                        onNodeResult(node.id, true)
                    } else {
                        onNodeResult(node.id, true)
                        val text = response.body?.string().orEmpty()
                        val finalBody = if (node.protocol == PROTOCOL_ANTHROPIC) {
                            anthropicToOpenAiResponse(text, virtualModel).toString()
                        } else {
                            text
                        }
                        logRequest(virtualModel, node, 200, elapsed, attemptIndex > 0)
                        clientCommitted = true
                        writeSimpleResponse(output, 200, finalBody, keepAlive)
                    }
                    return // 请求已完成：不再尝试后续节点
                }
            } catch (failure: IOException) {
                lastError = "node '${node.name}' failed: ${failure.message}"
                onNodeResult(node.id, false)
                if (clientCommitted) {
                    // 响应头（乃至部分响应体）已提交给客户端：记录失败并结束当前响应，
                    // 绝不再尝试下一个节点。把异常抛给 serve()，由其关闭这条连接。
                    logRequest(
                        virtualModel, node, 200, System.currentTimeMillis() - startedAt, attemptIndex > 0,
                        errorMessage = "stream aborted after response committed: ${failure.message}",
                    )
                    throw failure
                }
            }
        }
        writeSimpleResponse(
            output, 502,
            errorJson("all upstream nodes failed: ${lastError ?: "unknown error"}"),
            keepAlive,
        )
    }

    private fun handleMessages(request: HttpRequest, output: OutputStream, keepAlive: Boolean) {
        val bodyText = request.body.toString(Charsets.UTF_8)
        val payload = runCatching { Json.parseToJsonElement(bodyText).jsonObject }.getOrNull()
        if (payload == null) {
            writeSimpleResponse(output, 400, errorJson("invalid JSON body"), keepAlive)
            return
        }
        val virtualModel = payload["model"]?.jsonPrimitive?.contentOrNull ?: ""
        val stream = payload["stream"]?.jsonPrimitive?.takeIf { it !is JsonNull }?.content?.toBooleanStrictOrNull() ?: false
        val node = candidateProvider(virtualModel).firstOrNull()
        if (node == null) {
            writeSimpleResponse(output, 502, errorJson("no upstream node available for model '$virtualModel'"), keepAlive)
            return
        }
        val startedAt = System.currentTimeMillis()
        val upstreamBody = if (node.protocol == PROTOCOL_ANTHROPIC) {
            bodyText
        } else {
            anthropicToOpenAiRequest(payload, node.modelId).toString()
        }
        val call = if (node.protocol == PROTOCOL_ANTHROPIC) {
            buildAnthropicRequest(node, upstreamBody, stream)
        } else {
            buildOpenAiRequest(node, upstreamBody, stream)
        }
        // 与 /v1/chat/completions 相同：响应头提交后不得再写第二个响应（此处不 failover）。
        var clientCommitted = false
        try {
            httpClient.newCall(call).execute().use { response ->
                val code = response.code
                if (code == 429 || code >= 500) {
                    onNodeResult(node.id, false)
                    writeSimpleResponse(output, 502, errorJson("node '${node.name}' returned HTTP $code"), keepAlive)
                    return
                }
                val elapsed = System.currentTimeMillis() - startedAt
                if (stream) {
                    relayStream(
                        response, output, node, virtualModel, 0, elapsed, keepAlive,
                        path = "/v1/messages",
                        onHeadersCommitted = { clientCommitted = true },
                    )
                    onNodeResult(node.id, code == 200)
                } else {
                    onNodeResult(node.id, code == 200)
                    val text = response.body?.string().orEmpty()
                    val finalBody = if (node.protocol == PROTOCOL_OPENAI && code == 200) {
                        openAiToAnthropicResponse(text, virtualModel).toString()
                    } else {
                        text
                    }
                    logRequest(virtualModel, node, code, elapsed, isFailover = false, path = "/v1/messages")
                    clientCommitted = true
                    writeSimpleResponse(output, code, finalBody, keepAlive)
                }
            }
        } catch (failure: IOException) {
            onNodeResult(node.id, false)
            if (clientCommitted) {
                logRequest(
                    virtualModel, node, 200, System.currentTimeMillis() - startedAt, isFailover = false,
                    path = "/v1/messages",
                    errorMessage = "stream aborted after response committed: ${failure.message}",
                )
                throw failure
            }
            writeSimpleResponse(output, 502, errorJson("node '${node.name}' failed: ${failure.message}"), keepAlive)
        }
    }

    // ------------------------------------------------------------- upstreams

    /** WorkBuddy 分支的单次执行结果：客户端已完成（Done）或按规则 Failover（Failover）。 */
    private sealed class WorkBuddyOutcome {
        object Done : WorkBuddyOutcome()
        data class Failover(val message: String) : WorkBuddyOutcome()
    }

    /**
     * WorkBuddy 上游执行：用手机登录的 [WorkBuddySession] 直接调 `/v2/chat/completions`。
     *
     * - 会话缺失 → Failover；Token 即将过期（< 60s）且可刷新时先预刷新；
     * - 收到 `401` 且尚未刷新过时刷新一次并重发请求；
     * - `429` / `>=500` / 其他非 200 与既有规则一致，按 Failover 处理。
     */
    private fun executeWorkBuddy(
        node: GatewayUpstreamNode,
        payload: JsonObject,
        stream: Boolean,
        output: OutputStream,
        keepAlive: Boolean,
        virtualModel: String,
        startedAt: Long,
        attemptIndex: Int,
        onHeadersCommitted: () -> Unit,
    ): WorkBuddyOutcome {
        var session: WorkBuddySession = workBuddySessionProvider?.invoke(node.apiKey)
            ?: run {
                onNodeResult(node.id, false)
                return WorkBuddyOutcome.Failover("node '${node.name}' has no WorkBuddy session")
            }
        if (session.expiresAtMs > 0 &&
            session.expiresAtMs - System.currentTimeMillis() < EXPIRY_REFRESH_MARGIN_MS &&
            session.refreshToken.isNotBlank()
        ) {
            onWorkBuddyRefresh?.invoke(session)?.let { session = it }
        }
        val upstreamBody = WorkBuddyAuthClient.rewriteChatRequestBody(
            JsonObject(payload + ("model" to JsonPrimitive(node.modelId))).toString(),
        )
        var refreshedFor401 = false
        while (true) {
            val call = buildWorkBuddyRequest(node, session, upstreamBody, stream)
            httpClient.newCall(call).execute().use { response ->
                val code = response.code
                if (code == 401 && !refreshedFor401) {
                    refreshedFor401 = true
                    val next = onWorkBuddyRefresh?.invoke(session)
                    if (next != null) {
                        session = next
                        return@use // 落到 use 之外重发请求
                    }
                }
                if (code == 429 || code >= 500) {
                    onNodeResult(node.id, false)
                    return WorkBuddyOutcome.Failover("node '${node.name}' returned HTTP $code")
                }
                if (code != 200) {
                    val errorText = response.body?.string().orEmpty().take(500)
                    onNodeResult(node.id, false)
                    return WorkBuddyOutcome.Failover("node '${node.name}' returned HTTP $code: $errorText")
                }
                val elapsed = System.currentTimeMillis() - startedAt
                if (stream) {
                    relayStream(
                        response, output, node, virtualModel, attemptIndex, elapsed, keepAlive,
                        onHeadersCommitted = onHeadersCommitted,
                    )
                    onNodeResult(node.id, true)
                } else {
                    onNodeResult(node.id, true)
                    val text = response.body?.string().orEmpty()
                    logRequest(virtualModel, node, 200, elapsed, attemptIndex > 0)
                    onHeadersCommitted()
                    writeSimpleResponse(output, 200, text, keepAlive)
                }
                return WorkBuddyOutcome.Done
            }
            // 401 刷新成功：用新会话重发一次请求。
        }
    }

    /** WorkBuddy 对话目标 URL：`baseUrl` 已带 `/v2` 时直接接 `/chat/completions`，避免 `/v2/v2`。 */
    private fun workBuddyChatUrl(baseUrl: String): String {
        val trimmed = baseUrl.trimEnd('/')
        return if (trimmed.endsWith("/v2")) "$trimmed/chat/completions" else "$trimmed/v2/chat/completions"
    }

    private fun buildWorkBuddyRequest(
        node: GatewayUpstreamNode,
        session: WorkBuddySession,
        body: String,
        stream: Boolean,
    ): Request {
        val builder = Request.Builder()
            .url(workBuddyChatUrl(node.baseUrl))
            .header("Content-Type", "application/json")
            .header("Accept", if (stream) "text/event-stream" else "application/json")
            .post(body.toRequestBody("application/json".toMediaType()))
        WorkBuddyAuthClient.buildChatHeaders(session, UUID.randomUUID().toString())
            .forEach { (name, value) -> builder.header(name, value) }
        return builder.build()
    }

    private fun buildOpenAiRequest(node: GatewayUpstreamNode, body: String, stream: Boolean): Request =
        Request.Builder()
            .url(node.baseUrl.trimEnd('/') + "/chat/completions")
            .header("Authorization", "Bearer ${node.apiKey}")
            .header("Content-Type", "application/json")
            .header("Accept", if (stream) "text/event-stream" else "application/json")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()

    private fun buildAnthropicRequest(node: GatewayUpstreamNode, body: String, stream: Boolean): Request =
        Request.Builder()
            .url(node.baseUrl.trimEnd('/') + "/v1/messages")
            .header("x-api-key", node.apiKey)
            .header("anthropic-version", ANTHROPIC_VERSION)
            .header("Content-Type", "application/json")
            .header("Accept", if (stream) "text/event-stream" else "application/json")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()

    /**
     * OpenAI 流式响应逐块透传（chunked + SSE），遇到 Anthropic 上游时把
     * `content_block_delta` 的文本增量转成 OpenAI chat.completion.chunk 事件。
     *
     * 响应头写出后立即回调 [onHeadersCommitted]，调用方据此判断“已提交、禁止 failover”。
     * 仅在流正常结束（读到上游 `[DONE]` 或上游 EOF 且网关未关闭）时补发一次
     * `data: [DONE]`；中途读取出错直接抛出，不伪造结束事件。
     */
    private fun relayStream(
        response: okhttp3.Response,
        output: OutputStream,
        node: GatewayUpstreamNode,
        virtualModel: String,
        attemptIndex: Int,
        elapsedMs: Long,
        keepAlive: Boolean,
        path: String = "/v1/chat/completions",
        onHeadersCommitted: () -> Unit = {},
    ) {
        val source = response.body?.source() ?: throw IOException("empty upstream body")
        logRequest(virtualModel, node, 200, elapsedMs, attemptIndex > 0, path = path)
        val head = StringBuilder()
            .append("HTTP/1.1 200 OK\r\n")
            .append("Content-Type: text/event-stream; charset=utf-8\r\n")
            .append("Transfer-Encoding: chunked\r\n")
            .append("Cache-Control: no-store\r\n")
            .append("Connection: ").append(if (keepAlive) "keep-alive" else "close").append("\r\n\r\n")
        output.write(head.toString().toByteArray(Charsets.ISO_8859_1))
        output.flush()
        // 响应头已不可撤销地写给了客户端。
        onHeadersCommitted()
        val writer = BufferedWriter(OutputStreamWriter(ChunkedOutputStream(output), Charsets.UTF_8))
        try {
            var id = "gateway-${System.currentTimeMillis()}"
            while (!closed.get()) {
                val line = source.readUtf8Line() ?: break
                if (!line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (data.isEmpty()) continue
                // 上游的结束事件不在此处转写，统一在循环外按需补发一次。
                if (data == "[DONE]") break
                val element = runCatching { Json.parseToJsonElement(data).jsonObject }.getOrNull() ?: continue
                if (node.protocol == PROTOCOL_ANTHROPIC) {
                    // message_start 只用来更新 OpenAI chunk 的 id，不产生输出事件
                    val newId = anthropicChunkId(element)
                    if (newId != null) {
                        id = newId
                        continue
                    }
                }
                val relay = if (node.protocol == PROTOCOL_ANTHROPIC) {
                    anthropicDeltaToOpenAiChunk(element, virtualModel, id) ?: continue
                } else {
                    element
                }
                writer.write("data: ")
                writer.write(relay.toString())
                writer.write("\n\n")
                writer.flush()
            }
            // 此处能到达说明上游是正常结束（[DONE] 或 EOF），才补发结束事件；
            // 中途 IOException 会直接跳出函数，不会走到这里。
            if (!closed.get()) {
                writer.write("data: [DONE]\n\n")
                writer.flush()
            }
        } finally {
            runCatching { writer.close() }
            runCatching { output.flush() }
        }
    }

    // ------------------------------------------------------- protocol bridge

    /** OpenAI chat 请求 -> Anthropic messages 请求（基础字段：system / messages / max_tokens / temperature）。 */
    private fun openAiToAnthropicRequest(payload: JsonObject, modelId: String): JsonObject {
        val messages = payload["messages"]?.jsonArray ?: JsonArray(emptyList())
        var system: String? = null
        val converted = buildJsonArray {
            messages.forEach { message ->
                val obj = message as? JsonObject ?: return@forEach
                val role = obj["role"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                val content = extractTextContent(obj["content"])
                if (role == "system") {
                    system = (system?.plus("\n") ?: "") + content
                } else {
                    add(buildJsonObject {
                        put("role", role)
                        put("content", content)
                    })
                }
            }
        }
        return buildJsonObject {
            put("model", modelId)
            put("messages", converted)
            system?.let { put("system", it) }
            (payload["max_tokens"] ?: payload["max_completion_tokens"])?.let { put("max_tokens", it) }
            payload["temperature"]?.let { put("temperature", it) }
            payload["top_p"]?.let { put("top_p", it) }
            put("stream", payload["stream"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: false)
        }
    }

    /** Anthropic messages 请求 -> OpenAI chat 请求（基础转译）。 */
    private fun anthropicToOpenAiRequest(payload: JsonObject, modelId: String): JsonObject {
        val converted = buildJsonArray {
            (payload["system"] as? JsonPrimitive)?.contentOrNull?.let { system ->
                add(buildJsonObject {
                    put("role", "system")
                    put("content", system)
                })
            }
            (payload["messages"]?.jsonArray ?: JsonArray(emptyList())).forEach { message ->
                val obj = message as? JsonObject ?: return@forEach
                add(buildJsonObject {
                    put("role", obj["role"]?.jsonPrimitive?.contentOrNull ?: "user")
                    put("content", extractTextContent(obj["content"]))
                })
            }
        }
        return buildJsonObject {
            put("model", modelId)
            put("messages", converted)
            (payload["max_tokens"])?.let { put("max_tokens", it) }
            payload["temperature"]?.let { put("temperature", it) }
            payload["top_p"]?.let { put("top_p", it) }
            put("stream", payload["stream"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: false)
        }
    }

    /** Anthropic 非流式响应 -> OpenAI chat.completion。 */
    private fun anthropicToOpenAiResponse(text: String, virtualModel: String): JsonElement {
        val payload = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
            ?: return JsonPrimitive(text)
        val content = buildString {
            (payload["content"]?.jsonArray ?: JsonArray(emptyList())).forEach { block ->
                (block as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull?.let { append(it) }
            }
        }
        return buildJsonObject {
            put("id", payload["id"] ?: JsonPrimitive("gateway-anthropic"))
            put("object", "chat.completion")
            put("created", (System.currentTimeMillis() / 1000))
            put("model", virtualModel)
            put("choices", buildJsonArray {
                add(buildJsonObject {
                    put("index", 0)
                    put("message", buildJsonObject {
                        put("role", "assistant")
                        put("content", content)
                    })
                    put("finish_reason", "stop")
                })
            })
            val usage = payload["usage"] as? JsonObject
            put("usage", buildJsonObject {
                put("prompt_tokens", usage?.get("input_tokens") ?: JsonPrimitive(0))
                put("completion_tokens", usage?.get("output_tokens") ?: JsonPrimitive(0))
                put("total_tokens",
                    (usage?.get("input_tokens")?.jsonPrimitive?.content?.toIntOrNull() ?: 0) +
                        (usage?.get("output_tokens")?.jsonPrimitive?.content?.toIntOrNull() ?: 0))
            })
        }
    }

    /** OpenAI 非流式响应 -> Anthropic messages 响应（基础转译）。 */
    private fun openAiToAnthropicResponse(text: String, virtualModel: String): JsonElement {
        val payload = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()
            ?: return JsonPrimitive(text)
        val choices = payload["choices"]?.jsonArray
        val content = choices?.firstOrNull()
            ?.let { (it as? JsonObject)?.get("message") as? JsonObject }
            ?.let { extractTextContent(it["content"]) }
            .orEmpty()
        return buildJsonObject {
            put("id", payload["id"] ?: JsonPrimitive("gateway-openai"))
            put("type", "message")
            put("role", "assistant")
            put("model", virtualModel)
            put("content", buildJsonArray {
                add(buildJsonObject {
                    put("type", "text")
                    put("text", content)
                })
            })
            put("stop_reason", "end_turn")
            val usage = payload["usage"] as? JsonObject
            put("usage", buildJsonObject {
                put("input_tokens", usage?.get("prompt_tokens") ?: JsonPrimitive(0))
                put("output_tokens", usage?.get("completion_tokens") ?: JsonPrimitive(0))
            })
        }
    }

    /** 从 Anthropic `message_start` 事件提取上游消息 id；其他事件返回 null。 */
    private fun anthropicChunkId(event: JsonObject): String? {
        if (event["type"]?.jsonPrimitive?.contentOrNull != "message_start") return null
        return (event["message"] as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull
    }

    /** Anthropic 流式增量事件 -> OpenAI chat.completion.chunk；无法转译时返回 null。 */
    private fun anthropicDeltaToOpenAiChunk(event: JsonObject, virtualModel: String, chunkId: String): JsonObject? {
        val type = event["type"]?.jsonPrimitive?.contentOrNull ?: return null
        val deltaText = if (type == "content_block_delta") {
            (event["delta"] as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull ?: return null
        } else {
            return null
        }
        return buildJsonObject {
            put("id", chunkId)
            put("object", "chat.completion.chunk")
            put("created", System.currentTimeMillis() / 1000)
            put("model", virtualModel)
            put("choices", buildJsonArray {
                add(buildJsonObject {
                    put("index", 0)
                    put("delta", buildJsonObject { if (type == "content_block_delta") put("content", deltaText) })
                    put("finish_reason", JsonNull)
                })
            })
        }
    }

    private fun extractTextContent(element: JsonElement?): String = when (element) {
        is JsonPrimitive -> element.contentOrNull ?: ""
        is JsonArray -> element.joinToString("") { part ->
            (part as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull
                ?: (part as? JsonObject)?.get("content")?.jsonPrimitive?.contentOrNull
                ?: ""
        }
        else -> ""
    }

    // ----------------------------------------------------------------- infra

    private fun logRequest(
        virtualModel: String,
        node: GatewayUpstreamNode,
        statusCode: Int,
        elapsedMs: Long,
        isFailover: Boolean,
        path: String = "/v1/chat/completions",
        errorMessage: String? = null,
    ) {
        runCatching {
            onRequestLog(
                GatewayRequestLog(
                    id = "gw-${System.currentTimeMillis()}-${logIds.incrementAndGet()}",
                    timestampMs = System.currentTimeMillis(),
                    method = "POST",
                    path = path,
                    virtualModel = virtualModel,
                    targetNodeName = node.name,
                    statusCode = statusCode,
                    elapsedMs = elapsedMs,
                    isFailover = isFailover,
                    errorMessage = errorMessage,
                )
            )
        }
    }

    private fun writeSimpleResponse(output: OutputStream, status: Int, body: String, keepAlive: Boolean = true) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = StringBuilder()
            .append("HTTP/1.1 ").append(status).append(' ').append(reason(status)).append("\r\n")
            .append("Content-Type: application/json; charset=utf-8\r\n")
            .append("Content-Length: ").append(bytes.size).append("\r\n")
            .append("Cache-Control: no-store\r\n")
            .append("Connection: ").append(if (keepAlive) "keep-alive" else "close").append("\r\n\r\n")
        output.write(head.toString().toByteArray(Charsets.ISO_8859_1))
        output.write(bytes)
        output.flush()
    }

    private fun reason(status: Int): String = when (status) {
        200 -> "OK"
        400 -> "Bad Request"
        404 -> "Not Found"
        502 -> "Bad Gateway"
        503 -> "Service Unavailable"
        else -> "Internal Server Error"
    }

    private fun errorJson(message: String): String = buildJsonObject {
        put("error", buildJsonObject {
            put("message", message)
            put("type", "gateway_error")
        })
    }.toString()

    /** 最小 chunked 响应输出流：每个 write 都写成一块。 */
    private class ChunkedOutputStream(private val target: OutputStream) : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()))

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len <= 0) return
            target.write((len.toString(16) + "\r\n").toByteArray(Charsets.ISO_8859_1))
            target.write(b, off, len)
            target.write("\r\n".toByteArray(Charsets.ISO_8859_1))
        }

        override fun flush() {
            target.flush()
        }

        override fun close() {
            target.write("0\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
            target.flush()
        }
    }

    private class HttpRequest(
        val method: String,
        val path: String,
        val body: ByteArray,
    )

    private class Parsed(val request: HttpRequest, val keepAlive: Boolean)

    private class HttpParseException : IOException()

    private fun readRequest(input: java.io.InputStream): Parsed? {
        val requestLine = readLine(input, allowEof = true) ?: return null
        val parts = requestLine.split(' ')
        if (parts.size != 3 || !parts[2].startsWith("HTTP/1.")) throw HttpParseException()
        val headers = linkedMapOf<String, String>()
        while (true) {
            val line = readLine(input, allowEof = false) ?: throw HttpParseException()
            if (line.isEmpty()) break
            val separator = line.indexOf(':')
            if (separator <= 0) throw HttpParseException()
            headers.putIfAbsent(line.substring(0, separator).trim().lowercase(Locale.ROOT), line.substring(separator + 1).trim())
        }
        val body = when {
            headers["transfer-encoding"]?.contains("chunked") == true -> readChunked(input)
            headers["content-length"] != null -> {
                val length = headers.getValue("content-length").toLongOrNull() ?: throw HttpParseException()
                if (length < 0 || length > MAX_BODY_BYTES) throw HttpParseException()
                readExactly(input, length.toInt())
            }
            else -> ByteArray(0)
        }
        val connection = headers["connection"]?.lowercase(Locale.ROOT).orEmpty()
        val keepAlive = if (parts[2] == "HTTP/1.0") connection.contains("keep-alive") else !connection.contains("close")
        val target = parts[1]
        return Parsed(HttpRequest(parts[0], target.substringBefore('?'), body), keepAlive)
    }

    private fun readChunked(input: java.io.InputStream): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        while (true) {
            val sizeLine = readLine(input, allowEof = false) ?: throw HttpParseException()
            val size = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: throw HttpParseException()
            if (size < 0 || output.size() + size > MAX_BODY_BYTES) throw HttpParseException()
            if (size == 0) {
                while (true) {
                    val trailer = readLine(input, allowEof = false) ?: throw HttpParseException()
                    if (trailer.isEmpty()) return output.toByteArray()
                }
            }
            output.write(readExactly(input, size))
            if (readLine(input, allowEof = false) != "") throw HttpParseException()
        }
    }

    private fun readExactly(input: java.io.InputStream, length: Int): ByteArray {
        val buffer = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(buffer, offset, length - offset)
            if (read < 0) throw HttpParseException()
            offset += read
        }
        return buffer
    }

    /** 按 CRLF（容忍裸 LF）读取一行 ISO-8859-1 文本。 */
    private fun readLine(input: java.io.InputStream, allowEof: Boolean): String? {
        val line = StringBuilder()
        while (true) {
            val value = input.read()
            if (value < 0) {
                if (line.isEmpty() && allowEof) return null
                throw HttpParseException()
            }
            if (value == '\n'.code) {
                if (line.isNotEmpty() && line.last() == '\r') line.setLength(line.length - 1)
                return line.toString()
            }
            line.append(value.toChar())
            if (line.length > MAX_HEADER_BYTES) throw HttpParseException()
        }
    }

    private companion object {
        const val BACKLOG = 32
        const val MAX_HEADER_BYTES = 16 * 1024
        const val MAX_BODY_BYTES = 8 * 1024 * 1024
        const val IDLE_TIMEOUT_MS = 300_000
        const val DEFAULT_VIRTUAL_MODEL = "magpie-auto"
        const val PROTOCOL_OPENAI = "openai"
        const val PROTOCOL_ANTHROPIC = "anthropic"
        const val PROTOCOL_WORKBUDDY = "workbuddy"
        const val ANTHROPIC_VERSION = "2023-06-01"
        const val EXPIRY_REFRESH_MARGIN_MS = 60_000L
    }
}
