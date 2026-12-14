package io.github.mangi.eta.agent.gateway

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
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
import java.net.URLDecoder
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
                val path = parsed.request.path
                val geminiRoute = if (parsed.request.method == "POST") parseGeminiModelRoute(path) else null
                when {
                    parsed.request.method == "GET" && path == "/health" ->
                        writeSimpleResponse(output, 200, healthBody(), parsed.keepAlive)
                    parsed.request.method == "GET" && path == "/v1/models" ->
                        writeSimpleResponse(output, 200, modelsBody(), parsed.keepAlive)
                    parsed.request.method == "POST" && path == "/v1/chat/completions" ->
                        handleChatCompletions(parsed.request, output, parsed.keepAlive)
                    parsed.request.method == "POST" && path == "/v1/messages" ->
                        handleMessages(parsed.request, output, parsed.keepAlive)
                    parsed.request.method == "POST" && path == "/v1/responses" ->
                        handleResponses(parsed.request, output, parsed.keepAlive)
                    geminiRoute != null ->
                        handleGemini(parsed.request, geminiRoute.first, geminiRoute.second, output, parsed.keepAlive)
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
        val payload = parseJsonBody(request, output, keepAlive) ?: return
        val virtualModel = (payload["model"] as? JsonPrimitive)?.contentOrNull ?: ""
        handleInbound(
            kind = InboundKind.CHAT,
            payload = payload,
            virtualModel = virtualModel,
            stream = streamFlag(payload),
            path = "/v1/chat/completions",
            output = output,
            keepAlive = keepAlive,
        )
    }

    private fun handleMessages(request: HttpRequest, output: OutputStream, keepAlive: Boolean) {
        val payload = parseJsonBody(request, output, keepAlive) ?: return
        val virtualModel = (payload["model"] as? JsonPrimitive)?.contentOrNull ?: ""
        handleInbound(
            kind = InboundKind.MESSAGES,
            payload = payload,
            virtualModel = virtualModel,
            stream = streamFlag(payload),
            path = "/v1/messages",
            output = output,
            keepAlive = keepAlive,
        )
    }

    private fun handleResponses(request: HttpRequest, output: OutputStream, keepAlive: Boolean) {
        val payload = parseJsonBody(request, output, keepAlive) ?: return
        val virtualModel = (payload["model"] as? JsonPrimitive)?.contentOrNull ?: ""
        handleInbound(
            kind = InboundKind.RESPONSES,
            payload = payload,
            virtualModel = virtualModel,
            stream = streamFlag(payload),
            path = "/v1/responses",
            output = output,
            keepAlive = keepAlive,
        )
    }

    private fun handleGemini(
        request: HttpRequest,
        virtualModel: String,
        stream: Boolean,
        output: OutputStream,
        keepAlive: Boolean,
    ) {
        val payload = parseJsonBody(request, output, keepAlive) ?: return
        handleInbound(
            kind = InboundKind.GEMINI,
            payload = payload,
            virtualModel = virtualModel,
            stream = stream,
            path = request.path,
            output = output,
            keepAlive = keepAlive,
        )
    }

    private fun parseJsonBody(request: HttpRequest, output: OutputStream, keepAlive: Boolean): JsonObject? {
        val bodyText = request.body.toString(Charsets.UTF_8)
        val payload = runCatching { Json.parseToJsonElement(bodyText).jsonObject }.getOrNull()
        if (payload == null) {
            writeSimpleResponse(output, 400, errorJson("invalid JSON body"), keepAlive)
        }
        return payload
    }

    private fun streamFlag(payload: JsonObject): Boolean {
        val primitive = payload["stream"] as? JsonPrimitive
        if (primitive == null || primitive is JsonNull) return false
        return primitive.content.toBooleanStrictOrNull() ?: false
    }

    private fun handleInbound(
        kind: InboundKind,
        payload: JsonObject,
        virtualModel: String,
        stream: Boolean,
        path: String,
        output: OutputStream,
        keepAlive: Boolean,
    ) {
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
                val chatPayload = toOpenAiChatPayload(kind, payload, node.modelId, stream)
                if (node.protocol.equals(PROTOCOL_WORKBUDDY, ignoreCase = true)) {
                    when (val outcome = executeWorkBuddy(
                        node = node,
                        chatPayload = chatPayload,
                        stream = stream,
                        output = output,
                        keepAlive = keepAlive,
                        virtualModel = virtualModel,
                        startedAt = startedAt,
                        attemptIndex = attemptIndex,
                        kind = kind,
                        path = path,
                        onHeadersCommitted = { clientCommitted = true },
                    )) {
                        is WorkBuddyOutcome.Done -> return
                        is WorkBuddyOutcome.Failover -> lastError = outcome.message
                    }
                    return@forEachIndexed
                }
                val upstreamPayload = buildUpstreamPayload(kind, node, chatPayload, payload, stream)
                val call = when (node.protocol.lowercase(Locale.ROOT)) {
                    PROTOCOL_ANTHROPIC -> buildAnthropicRequest(node, upstreamPayload.toString(), stream)
                    PROTOCOL_GEMINI -> buildGeminiRequest(node, upstreamPayload, stream)
                    else -> buildOpenAiRequest(node, upstreamPayload.toString(), stream)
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
                            response, output, node, kind, virtualModel, attemptIndex, elapsed, keepAlive, path,
                            onHeadersCommitted = { clientCommitted = true },
                        )
                        // 流完整结束才算节点成功；中途断流由 catch 统一标记失败一次。
                        onNodeResult(node.id, true)
                    } else {
                        val text = response.body?.string().orEmpty()
                        val finalBody = convertNonStreamResponse(kind, node.protocol, text, virtualModel)
                        onNodeResult(node.id, true)
                        logRequest(virtualModel, node, 200, elapsed, attemptIndex > 0, path = path)
                        clientCommitted = true
                        writeSimpleResponse(output, 200, finalBody, keepAlive)
                    }
                    return
                }
            } catch (failure: IOException) {
                lastError = "node '${node.name}' failed: ${failure.message}"
                onNodeResult(node.id, false)
                if (clientCommitted) {
                    // 响应头（乃至部分响应体）已提交给客户端：记录失败并结束当前响应，
                    // 绝不再尝试下一个节点。把异常抛给 serve()，由其关闭这条连接。
                    logRequest(
                        virtualModel, node, 200, System.currentTimeMillis() - startedAt, attemptIndex > 0,
                        path = path,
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

    private fun parseGeminiModelRoute(path: String): Pair<String, Boolean>? {
        val prefix = "/v1beta/models/"
        if (!path.startsWith(prefix)) return null
        val rest = path.substring(prefix.length)
        val streamSuffix = ":streamGenerateContent"
        val generateSuffix = ":generateContent"
        val parsed = when {
            rest.endsWith(streamSuffix) -> rest.removeSuffix(streamSuffix) to true
            rest.endsWith(generateSuffix) -> rest.removeSuffix(generateSuffix) to false
            else -> return null
        }
        val rawModel = parsed.first
        if (rawModel.isEmpty()) return null
        val decoded = runCatching { URLDecoder.decode(rawModel, Charsets.UTF_8) }.getOrDefault(rawModel)
        if (decoded.isEmpty()) return null
        return decoded to parsed.second
    }

    private fun toOpenAiChatPayload(
        kind: InboundKind,
        payload: JsonObject,
        modelId: String,
        stream: Boolean,
    ): JsonObject {
        val base = when (kind) {
            InboundKind.CHAT -> JsonObject(payload + ("model" to JsonPrimitive(modelId)))
            InboundKind.MESSAGES ->
                LocalGatewayProtocolTranslator.anthropicToOpenAiChatRequest(payload, modelId)
            InboundKind.RESPONSES ->
                LocalGatewayExtraProtocolTranslator.openAiResponsesToChatRequest(payload, modelId)
            InboundKind.GEMINI ->
                LocalGatewayExtraProtocolTranslator.geminiToOpenAiChatRequest(payload, modelId)
        }
        return JsonObject(base + ("stream" to JsonPrimitive(stream)))
    }

    private fun buildUpstreamPayload(
        kind: InboundKind,
        node: GatewayUpstreamNode,
        chatPayload: JsonObject,
        inboundPayload: JsonObject,
        stream: Boolean,
    ): JsonObject {
        return when (node.protocol.lowercase(Locale.ROOT)) {
            PROTOCOL_ANTHROPIC -> {
                if (kind == InboundKind.MESSAGES) {
                    JsonObject(
                        inboundPayload +
                            ("model" to JsonPrimitive(node.modelId)) +
                            ("stream" to JsonPrimitive(stream)),
                    )
                } else {
                    LocalGatewayProtocolTranslator.openAiChatToAnthropicRequest(chatPayload, node.modelId)
                }
            }
            PROTOCOL_GEMINI -> {
                if (kind == InboundKind.GEMINI) {
                    inboundPayload
                } else {
                    LocalGatewayExtraProtocolTranslator.openAiChatToGeminiRequest(chatPayload, node.modelId)
                }
            }
            else -> chatPayload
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
        chatPayload: JsonObject,
        stream: Boolean,
        output: OutputStream,
        keepAlive: Boolean,
        virtualModel: String,
        startedAt: Long,
        attemptIndex: Int,
        kind: InboundKind,
        path: String,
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
            JsonObject(chatPayload + ("model" to JsonPrimitive(node.modelId))).toString(),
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
                        response, output, node, kind, virtualModel, attemptIndex, elapsed, keepAlive, path,
                        onHeadersCommitted = onHeadersCommitted,
                    )
                    onNodeResult(node.id, true)
                } else {
                    val text = response.body?.string().orEmpty()
                    val finalBody = convertNonStreamResponse(kind, node.protocol, text, virtualModel)
                    onNodeResult(node.id, true)
                    logRequest(virtualModel, node, 200, elapsed, attemptIndex > 0, path = path)
                    onHeadersCommitted()
                    writeSimpleResponse(output, 200, finalBody, keepAlive)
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

    private fun buildGeminiRequest(node: GatewayUpstreamNode, payload: JsonObject, stream: Boolean): Request {
        val base = node.baseUrl.trimEnd('/')
        val root = if (base.endsWith("/v1beta", ignoreCase = true)) base else "$base/v1beta"
        val action = if (stream) "streamGenerateContent?alt=sse" else "generateContent"
        return Request.Builder()
            .url("$root/models/${node.modelId}:$action")
            .header("x-goog-api-key", node.apiKey)
            .header("Content-Type", "application/json")
            .header("Accept", if (stream) "text/event-stream" else "application/json")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()
    }

    private enum class InboundKind { CHAT, MESSAGES, RESPONSES, GEMINI }

    /**
     * SSE 流式响应转发：直接透传 Anthropic→Messages 与 Gemini→Gemini 的原始 SSE 行，
     * 其余组合统一经过“上游协议 → OpenAI Chat chunk → 入站协议”转换管线。
     *
     * 响应头写出后立即回调 [onHeadersCommitted]，调用方据此判断“已提交、禁止 failover”。
     * 仅在流正常结束（读到上游 `[DONE]` 或上游 EOF 且网关未关闭）时补发收尾事件；
     * 中途读取出错直接抛出，不伪造结束事件。
     */
    private fun relayStream(
        response: okhttp3.Response,
        output: OutputStream,
        node: GatewayUpstreamNode,
        kind: InboundKind,
        virtualModel: String,
        attemptIndex: Int,
        elapsedMs: Long,
        keepAlive: Boolean,
        path: String,
        onHeadersCommitted: () -> Unit,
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
        val writer = SseStreamWriter(output)
        val protocol = node.protocol.lowercase(Locale.ROOT)
        try {
            when {
                kind == InboundKind.MESSAGES && protocol == PROTOCOL_ANTHROPIC -> {
                    while (!closed.get()) {
                        val line = source.readUtf8Line() ?: break
                        writer.writeLine(line)
                    }
                }
                kind == InboundKind.GEMINI && protocol == PROTOCOL_GEMINI -> {
                    while (!closed.get()) {
                        val line = source.readUtf8Line() ?: break
                        writer.writeLine(line)
                    }
                }
                else -> relayTransformedStream(source, writer, protocol, kind, virtualModel)
            }
        } finally {
            runCatching { writer.close() }
            runCatching { output.flush() }
        }
    }

    private fun relayTransformedStream(
        source: okio.BufferedSource,
        writer: SseStreamWriter,
        upstreamProtocol: String,
        kind: InboundKind,
        virtualModel: String,
    ) {
        val anthropicToChat = if (upstreamProtocol == PROTOCOL_ANTHROPIC) {
            LocalGatewayProtocolTranslator.AnthropicStreamToOpenAiConverter(virtualModel)
        } else {
            null
        }
        val geminiToChat = if (upstreamProtocol == PROTOCOL_GEMINI) {
            LocalGatewayExtraProtocolTranslator.GeminiStreamToOpenAiConverter(virtualModel)
        } else {
            null
        }
        val chatToAnthropic = if (kind == InboundKind.MESSAGES) {
            LocalGatewayProtocolTranslator.OpenAiStreamToAnthropicConverter(virtualModel)
        } else {
            null
        }
        val chatToResponses = if (kind == InboundKind.RESPONSES) {
            LocalGatewayExtraProtocolTranslator.OpenAiChatStreamToResponsesConverter(virtualModel)
        } else {
            null
        }
        val chatToGemini = if (kind == InboundKind.GEMINI) {
            LocalGatewayExtraProtocolTranslator.OpenAiStreamToGeminiConverter(virtualModel)
        } else {
            null
        }

        fun emitChatChunks(chunks: List<JsonObject>) {
            for (chunk in chunks) {
                when (kind) {
                    InboundKind.CHAT -> writer.writeData(chunk)
                    InboundKind.MESSAGES -> chatToAnthropic!!.processChunk(chunk).forEach { (name, event) ->
                        writer.writeEvent(name, event)
                    }
                    InboundKind.RESPONSES -> chatToResponses!!.processChunk(chunk).forEach { (name, event) ->
                        writer.writeEvent(name, event)
                    }
                    InboundKind.GEMINI -> chatToGemini!!.processChunk(chunk).forEach { event ->
                        writer.writeData(event)
                    }
                }
            }
        }

        while (!closed.get()) {
            val line = source.readUtf8Line() ?: break
            if (!line.startsWith("data:")) continue
            val data = line.removePrefix("data:").trim()
            if (data.isEmpty()) continue
            // 上游的结束事件不在此处转写，统一在循环外按需补发。
            if (data == "[DONE]") break
            val event = runCatching { Json.parseToJsonElement(data).jsonObject }.getOrNull() ?: continue
            val chunks = when (upstreamProtocol) {
                PROTOCOL_ANTHROPIC -> anthropicToChat!!.processEvent(event)
                PROTOCOL_GEMINI -> geminiToChat!!.processEvent(event)
                else -> listOf(event)
            }
            emitChatChunks(chunks)
        }
        // 此处能到达说明上游是正常结束（[DONE] 或 EOF）；中途 IOException 会直接跳出函数。
        if (closed.get()) return
        if (geminiToChat != null) {
            emitChatChunks(geminiToChat.finish())
        }
        when (kind) {
            InboundKind.CHAT -> writer.writeDone()
            InboundKind.MESSAGES -> chatToAnthropic!!.finish().forEach { (name, event) ->
                writer.writeEvent(name, event)
            }
            InboundKind.RESPONSES -> chatToResponses!!.finish().forEach { (name, event) ->
                writer.writeEvent(name, event)
            }
            InboundKind.GEMINI -> chatToGemini!!.finish().forEach { event ->
                writer.writeData(event)
            }
        }
    }

    private fun convertNonStreamResponse(
        kind: InboundKind,
        upstreamProtocol: String,
        text: String,
        virtualModel: String,
    ): String {
        val protocol = upstreamProtocol.lowercase(Locale.ROOT)
        return when (kind) {
            InboundKind.CHAT -> when (protocol) {
                PROTOCOL_ANTHROPIC -> parseJsonObject(text)?.let {
                    LocalGatewayProtocolTranslator.anthropicToOpenAiChatResponse(it, virtualModel).toString()
                } ?: text
                PROTOCOL_GEMINI -> parseJsonObject(text)?.let {
                    LocalGatewayExtraProtocolTranslator.geminiToOpenAiChatResponse(it, virtualModel).toString()
                } ?: text
                else -> text
            }
            InboundKind.MESSAGES -> when (protocol) {
                PROTOCOL_ANTHROPIC -> text
                else -> {
                    val chat = chatResponseObject(protocol, text, virtualModel)
                    LocalGatewayProtocolTranslator.openAiChatToAnthropicResponse(chat, virtualModel).toString()
                }
            }
            InboundKind.RESPONSES -> {
                val chat = chatResponseObject(protocol, text, virtualModel)
                LocalGatewayExtraProtocolTranslator.openAiChatToResponsesResponse(chat, virtualModel).toString()
            }
            InboundKind.GEMINI -> when (protocol) {
                PROTOCOL_GEMINI -> text
                else -> {
                    val chat = chatResponseObject(protocol, text, virtualModel)
                    LocalGatewayExtraProtocolTranslator.openAiChatToGeminiResponse(chat, virtualModel).toString()
                }
            }
        }
    }

    private fun chatResponseObject(protocol: String, text: String, virtualModel: String): JsonObject {
        val payload = parseJsonObject(text) ?: JsonObject(emptyMap())
        return when (protocol) {
            PROTOCOL_ANTHROPIC -> LocalGatewayProtocolTranslator.anthropicToOpenAiChatResponse(payload, virtualModel)
            PROTOCOL_GEMINI -> LocalGatewayExtraProtocolTranslator.geminiToOpenAiChatResponse(payload, virtualModel)
            else -> payload
        }
    }

    private fun parseJsonObject(text: String): JsonObject? =
        runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull()

    /** SSE 输出写入器：统一以 chunked UTF-8 写出并逐条 flush，保证流式不缓冲。 */
    private class SseStreamWriter(output: OutputStream) {
        private val chunked = ChunkedOutputStream(output)
        private val writer = BufferedWriter(OutputStreamWriter(chunked, Charsets.UTF_8))

        fun writeEvent(name: String, payload: JsonObject) {
            writer.write("event: ")
            writer.write(name)
            writer.write("\n")
            writer.write("data: ")
            writer.write(payload.toString())
            writer.write("\n\n")
            flush()
        }

        fun writeData(payload: JsonObject) {
            writer.write("data: ")
            writer.write(payload.toString())
            writer.write("\n\n")
            flush()
        }

        fun writeDone() {
            writer.write("data: [DONE]\n\n")
            flush()
        }

        fun writeLine(line: String) {
            writer.write(line)
            writer.write("\n")
            flush()
        }

        private fun flush() {
            writer.flush()
            chunked.flush()
        }

        fun close() {
            runCatching { writer.close() }
            runCatching { chunked.flush() }
        }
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
        const val PROTOCOL_GEMINI = "gemini"
        const val ANTHROPIC_VERSION = "2023-06-01"
        const val EXPIRY_REFRESH_MARGIN_MS = 60_000L
    }
}
