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
import java.util.Base64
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
    /**
     * OAuth 凭证提供器：`node.authMode` 为 `"openai_chatgpt"` / `"xai_grok"` 时，
     * 以 `node.apiKey`（即 providerId）与 `authMode` 换取 access token；
     * `rejectedToken` 非空表示上一次请求返回 401，需要带旧 token 强制刷新。
     */
    private val oauthTokenProvider: ((providerId: String, authMode: String, rejectedToken: String?) -> String?)? = null,
    /** 每次上游响应后回调提取到的 `x-ratelimit-*` / `retry-after` 配额头（键为小写）。 */
    private val onQuotaObserved: ((nodeId: String, headers: Map<String, String>) -> Unit)? = null,
    /** 解析虚拟模型对应的路由组，用于读取分组上的参数覆写（temperature / max_tokens / reasoning_effort）。 */
    private val routeGroupProvider: ((virtualModel: String) -> GatewayRouteGroup?)? = null,
    /**
     * 节点准入校验（半开探测闸门 + 本地限流）；返回 `false` 表示跳过该节点尝试下一节点，
     * 若全部候选节点都被拒绝则返回 429 JSON 错误。
     */
    private val tryAcquireNode: ((node: GatewayUpstreamNode) -> Boolean)? = null,
    /** 与 [tryAcquireNode] 成对调用：节点单次请求结束（含流式结束或异常）后释放限流槽位。 */
    private val releaseNode: ((nodeId: String) -> Unit)? = null,
    /** 入站鉴权 Key 提供器；返回非空时校验除无探活参数 GET /health 外的所有请求。 */
    private val inboundApiKeyProvider: (() -> String)? = null,
    /** 是否截取脱敏后的请求/响应摘要写入审计日志。 */
    private val captureAuditBodyProvider: (() -> Boolean)? = null,
    /** 主动探活使用的全部节点；缺省回退到 [candidateProvider]。 */
    private val allNodesProvider: (() -> List<GatewayUpstreamNode>)? = null,
    /** usage 提取成功后回调：模型名、prompt tokens、completion tokens。 */
    private val onUsageRecorded: ((model: String, promptTokens: Int, completionTokens: Int) -> Unit)? = null,
    /** Web 管理后台静态外壳 HTML 提供器；返回 null 时外壳页面路由回 404。 */
    private val webConsoleHtmlProvider: (() -> String?)? = null,
    /** Web 管理后台 REST API 业务委托；为 null 时 `/v1/gateway/admin/` 前缀接口统一回 404。 */
    private val adminHandler: LocalGatewayAdminHandler? = null,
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
    private val probeClient: OkHttpClient by lazy {
        httpClient.newBuilder().callTimeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS).build()
    }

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
                val request = parsed.request
                if (!isInboundAuthorized(request)) {
                    writeSimpleResponse(output, 401, errorJson("unauthorized"), parsed.keepAlive)
                    if (!parsed.keepAlive) return
                    continue
                }
                val path = request.path
                val geminiRoute = if (request.method == "POST") parseGeminiModelRoute(path) else null
                when {
                    request.method == "GET" && path in WEB_CONSOLE_PATHS -> {
                        val html = webConsoleHtmlProvider?.invoke()
                        if (html != null) {
                            writeSimpleResponse(
                                output,
                                200,
                                html,
                                parsed.keepAlive,
                                contentType = "text/html; charset=utf-8",
                            )
                        } else {
                            writeSimpleResponse(output, 404, errorJson("not found"), parsed.keepAlive)
                        }
                    }
                    request.method == "GET" && path == "/v1/gateway/admin/overview" ->
                        respondAdmin(output, parsed.keepAlive) { it.overviewJson() }
                    request.method == "GET" && path == "/v1/gateway/admin/config" ->
                        respondAdmin(output, parsed.keepAlive) { it.configJson() }
                    request.method == "POST" && path == "/v1/gateway/admin/config" ->
                        respondAdminMutation(output, parsed.keepAlive) { handler ->
                            handler.updateConfig(request.body.toString(Charsets.UTF_8))
                        }
                    request.method == "GET" && path == "/v1/gateway/admin/config/export" ->
                        respondAdmin(output, parsed.keepAlive) { it.exportConfigJson() }
                    request.method == "POST" && path == "/v1/gateway/admin/config/import" ->
                        respondAdminMutation(output, parsed.keepAlive) { handler ->
                            handler.importConfig(request.body.toString(Charsets.UTF_8))
                        }
                    request.method == "GET" && path == "/v1/gateway/admin/logs" ->
                        respondAdmin(output, parsed.keepAlive) { it.logsJson() }
                    request.method == "DELETE" && path == "/v1/gateway/admin/logs" ->
                        respondAdmin(output, parsed.keepAlive) {
                            it.clearLogs()
                            OK_JSON
                        }
                    request.method == "GET" && path == "/v1/gateway/admin/usage" ->
                        respondAdmin(output, parsed.keepAlive) { it.usageJson() }
                    request.method == "DELETE" && path == "/v1/gateway/admin/usage" ->
                        respondAdmin(output, parsed.keepAlive) {
                            it.clearUsage()
                            OK_JSON
                        }
                    request.method == "GET" && path == "/v1/gateway/admin/providers/presets" ->
                        respondAdmin(output, parsed.keepAlive) { it.providerPresetsJson() }
                    request.method == "POST" && path == "/v1/gateway/admin/providers/add" ->
                        respondAdminMutation(output, parsed.keepAlive) { handler ->
                            handler.addProviders(request.body.toString(Charsets.UTF_8))
                        }
                    request.method == "POST" && path == "/v1/gateway/admin/sync-to-eta" ->
                        respondAdminMutation(output, parsed.keepAlive) { handler ->
                            handler.syncToEtaJson()
                        }
                    request.method == "POST" && path == "/v1/gateway/admin/nodes/clear-cooldown" ->
                        respondAdminMutation(output, parsed.keepAlive) { handler ->
                            handler.clearNodeCooldown(request.body.toString(Charsets.UTF_8))
                        }
                    request.method == "POST" && path == "/v1/gateway/admin/routing/resolve" ->
                        respondAdminMutation(output, parsed.keepAlive) { handler ->
                            handler.resolveRouting(request.body.toString(Charsets.UTF_8))
                        }
                    request.method == "GET" && path == "/v1/gateway/admin/workbuddy/sessions" ->
                        respondAdmin(output, parsed.keepAlive) { it.workBuddySessionsJson() }
                    request.method == "POST" && path == "/v1/gateway/admin/workbuddy/auth/start" ->
                        respondAdminMutation(output, parsed.keepAlive) { handler ->
                            handler.startWorkBuddyAuth(request.body.toString(Charsets.UTF_8))
                        }
                    request.method == "GET" && path == "/v1/gateway/admin/workbuddy/auth/status" ->
                        respondAdmin(output, parsed.keepAlive) { handler ->
                            handler.workBuddyAuthStatusJson(
                                queryParameter(request.query, "pendingId").orEmpty(),
                            )
                        }
                    request.method == "POST" && path == "/v1/gateway/admin/workbuddy/sessions/refresh" ->
                        respondAdminMutation(output, parsed.keepAlive) { handler ->
                            handler.refreshWorkBuddySession(request.body.toString(Charsets.UTF_8))
                        }
                    request.method == "POST" && path == "/v1/gateway/admin/workbuddy/sessions/sync" ->
                        respondAdminMutation(output, parsed.keepAlive) { handler ->
                            handler.syncWorkBuddySession(request.body.toString(Charsets.UTF_8))
                        }
                    request.method == "POST" && path == "/v1/gateway/admin/workbuddy/sessions/delete" ->
                        respondAdminMutation(output, parsed.keepAlive) { handler ->
                            handler.deleteWorkBuddySession(request.body.toString(Charsets.UTF_8))
                        }
                    request.method == "GET" && path == "/health" -> {
                        val body = if (isHealthProbeRequest(request)) {
                            probeResultsJson(probeNodes())
                        } else {
                            healthBody()
                        }
                        writeSimpleResponse(output, 200, body, parsed.keepAlive)
                    }
                    request.method == "GET" && path == "/v1/models" ->
                        writeSimpleResponse(output, 200, modelsBody(), parsed.keepAlive)
                    request.method == "POST" && path == "/v1/gateway/probe" ->
                        handleProbe(request, output, parsed.keepAlive)
                    request.method == "POST" && path == "/v1/chat/completions" ->
                        handleChatCompletions(request, output, parsed.keepAlive)
                    request.method == "POST" && path == "/v1/messages" ->
                        handleMessages(request, output, parsed.keepAlive)
                    request.method == "POST" && path == "/v1/responses" ->
                        handleResponses(request, output, parsed.keepAlive)
                    geminiRoute != null ->
                        handleGemini(request, geminiRoute.first, geminiRoute.second, output, parsed.keepAlive)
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

    /**
     * 入站鉴权：未配置 Key 时全部放行；配置后豁免无探活参数的 `GET /health` 与
     * 静态 Web 管理后台外壳页面（`/`、`/index.html`、`/admin`、`/ui`，HTML 不含任何配置与密钥）。
     * 所有 `/v1/gateway/admin/` 前缀接口均严格鉴权（fail-closed）。
     * 支持 `Authorization: Bearer <key>`、`x-api-key`、`x-goog-api-key` 三种携带方式。
     */
    private fun isInboundAuthorized(request: HttpRequest): Boolean {
        if (request.method == "GET" && request.path in WEB_CONSOLE_PATHS) return true
        val provider = inboundApiKeyProvider ?: return true
        val expected = try {
            provider().trim()
        } catch (_: Throwable) {
            // 提供器异常时 fail-closed：拒绝访问，避免鉴权配置读取失败导致接口裸奔。
            return false
        }
        if (expected.isEmpty()) return true
        if (request.method == "GET" && request.path == "/health" && queryParameter(request.query, "probe") == null) {
            return true
        }
        val authorization = request.headers["authorization"].orEmpty().trim()
        if (authorization.startsWith("Bearer ", ignoreCase = true) &&
            authorization.substring(BEARER_PREFIX_LENGTH).trim() == expected
        ) {
            return true
        }
        if (request.headers["x-api-key"].orEmpty().trim() == expected) return true
        if (request.headers["x-goog-api-key"].orEmpty().trim() == expected) return true
        return false
    }

    private fun isHealthProbeRequest(request: HttpRequest): Boolean =
        request.method == "GET" &&
            request.path == "/health" &&
            queryParameter(request.query, "probe") == "1"

    private fun queryParameter(query: String, name: String): String? {
        if (query.isEmpty()) return null
        return query.split('&').firstNotNullOfOrNull { pair ->
            val key = pair.substringBefore('=')
            if (key.equals(name, ignoreCase = true)) {
                val raw = pair.substringAfter('=', "")
                runCatching { URLDecoder.decode(raw, Charsets.UTF_8) }.getOrDefault(raw)
            } else {
                null
            }
        }
    }

    private fun handleProbe(request: HttpRequest, output: OutputStream, keepAlive: Boolean) {
        val bodyText = request.body.toString(Charsets.UTF_8).trim()
        val nodeId = if (bodyText.isEmpty()) {
            null
        } else {
            val payload = parseJsonBody(request, output, keepAlive) ?: return
            (payload["nodeId"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        }
        writeSimpleResponse(output, 200, probeResultsJson(probeNodes(nodeId)), keepAlive)
    }

    /**
     * 对已启用节点发轻量探测请求（`/models` 或 `/v1/models`，5 秒超时）。
     * [nodeId] 非空时只探测指定节点；供宿主与 HTTP 探活入口直接复用。
     */
    internal fun probeNodes(nodeId: String? = null): List<GatewayNodeProbeResult> {
        val source = runCatching { allNodesProvider?.invoke() }.getOrNull()
            ?: runCatching { candidateProvider(nodeId.orEmpty()) }.getOrNull().orEmpty()
        val enabled = source.filter { it.enabled }.distinctBy { it.id }
        val targets = if (nodeId.isNullOrBlank()) enabled else enabled.filter { it.id == nodeId }
        return targets.map { probeNode(it) }
    }

    private fun probeNode(node: GatewayUpstreamNode): GatewayNodeProbeResult {
        val startedAt = System.currentTimeMillis()
        var statusCode = 0
        var errorMessage: String? = null
        var ok = false
        try {
            val request = buildProbeRequest(node)
            probeClient.newCall(request).execute().use { response ->
                statusCode = response.code
                ok = statusCode in 200..299
                if (!ok) errorMessage = "HTTP $statusCode"
            }
        } catch (failure: Exception) {
            errorMessage = failure.message?.takeIf { it.isNotBlank() } ?: failure.javaClass.simpleName
        }
        return GatewayNodeProbeResult(
            nodeId = node.id,
            nodeName = node.name,
            ok = ok,
            statusCode = statusCode,
            latencyMs = System.currentTimeMillis() - startedAt,
            errorMessage = errorMessage,
        )
    }

    private fun buildProbeRequest(node: GatewayUpstreamNode): Request {
        val base = node.baseUrl.trim().trimEnd('/')
        val protocol = node.protocol.lowercase(Locale.ROOT)
        val builder = Request.Builder()
        when (protocol) {
            PROTOCOL_ANTHROPIC -> {
                val root = if (base.endsWith("/v1", ignoreCase = true)) base else "$base/v1"
                builder.url("$root/models")
                if (node.apiKey.isNotBlank()) builder.header("x-api-key", node.apiKey)
                builder.header("anthropic-version", ANTHROPIC_VERSION)
            }
            PROTOCOL_GEMINI -> {
                val root = if (base.endsWith("/v1beta", ignoreCase = true)) base else "$base/v1beta"
                builder.url("$root/models")
                if (node.apiKey.isNotBlank()) builder.header("x-goog-api-key", node.apiKey)
            }
            PROTOCOL_WORKBUDDY -> {
                val root = if (base.endsWith("/v2", ignoreCase = true)) base else "$base/v2"
                builder.url("$root/models")
            }
            else -> {
                val root = if (base.endsWith("/v1", ignoreCase = true) || base.endsWith("/v1beta", ignoreCase = true)) {
                    base
                } else {
                    "$base/v1"
                }
                builder.url("$root/models")
                if (node.apiKey.isNotBlank()) builder.header("Authorization", "Bearer ${node.apiKey}")
            }
        }
        return builder.header("Accept", "application/json").get().build()
    }

    private fun probeResultsJson(results: List<GatewayNodeProbeResult>): String = buildJsonArray {
        results.forEach { result ->
            add(buildJsonObject {
                put("nodeId", result.nodeId)
                put("nodeName", result.nodeName)
                put("ok", result.ok)
                put("statusCode", result.statusCode)
                put("latencyMs", result.latencyMs)
                result.errorMessage?.let { put("errorMessage", it) } ?: put("errorMessage", JsonNull)
            })
        }
    }.toString()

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
        val routeGroup = routeGroupProvider?.invoke(virtualModel)
        val captureAudit = shouldCaptureAuditBody()
        val requestSnippet = if (captureAudit) redactSnippet(payload.toString()) else null
        var lastError: String? = null
        var anyAttempted = false
        var rateLimitedCount = 0
        // 一旦 200 响应头已写给客户端，后续异常严禁 failover：同一条连接上写第二个
        // HTTP 响应头会把客户端流彻底污染（表现为“断流/乱码/重复响应”）。
        var clientCommitted = false
        candidates.forEachIndexed { attemptIndex, node ->
            val acquired = tryAcquireNode?.invoke(node) ?: true
            if (!acquired) {
                rateLimitedCount += 1
                lastError = "node '${node.name}' rate limited"
                return@forEachIndexed
            }
            anyAttempted = true
            try {
                val chatPayload = toOpenAiChatPayload(kind, payload, node.modelId, stream, routeGroup)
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
                        requestSnippet = requestSnippet,
                        captureAudit = captureAudit,
                    )) {
                        is WorkBuddyOutcome.Done -> return
                        is WorkBuddyOutcome.Failover -> lastError = outcome.message
                    }
                    return@forEachIndexed
                }
                if (isOAuthAuthMode(node.authMode)) {
                    when (val outcome = executeOAuthNode(
                        node = node,
                        kind = kind,
                        inboundPayload = payload,
                        chatPayload = chatPayload,
                        stream = stream,
                        output = output,
                        keepAlive = keepAlive,
                        virtualModel = virtualModel,
                        startedAt = startedAt,
                        attemptIndex = attemptIndex,
                        path = path,
                        onHeadersCommitted = { clientCommitted = true },
                        requestSnippet = requestSnippet,
                        captureAudit = captureAudit,
                    )) {
                        is OAuthOutcome.Done -> return
                        is OAuthOutcome.Failover -> lastError = outcome.message
                    }
                    return@forEachIndexed
                }
                val upstreamPayload = buildUpstreamPayload(kind, node, chatPayload, payload, stream, routeGroup)
                val call = when (node.protocol.lowercase(Locale.ROOT)) {
                    PROTOCOL_ANTHROPIC -> buildAnthropicRequest(node, upstreamPayload.toString(), stream)
                    PROTOCOL_GEMINI -> buildGeminiRequest(node, upstreamPayload, stream)
                    else -> buildOpenAiRequest(node, upstreamPayload.toString(), stream)
                }
                httpClient.newCall(call).execute().use { response ->
                    observeQuota(node.id, response.headers)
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
                            requestSnippet = requestSnippet,
                            captureAudit = captureAudit,
                        )
                        // 流完整结束才算节点成功；中途断流由 catch 统一标记失败一次。
                        onNodeResult(node.id, true)
                    } else {
                        val text = response.body?.string().orEmpty()
                        val finalBody = convertNonStreamResponse(kind, node.protocol, text, virtualModel)
                        onNodeResult(node.id, true)
                        val totals = extractUsageFromResponse(text, finalBody).toTotals()
                        recordUsage(virtualModel.ifBlank { node.modelId }, totals)
                        logRequest(
                            virtualModel, node, 200, elapsed, attemptIndex > 0, path = path,
                            promptTokens = totals.promptTokens,
                            completionTokens = totals.completionTokens,
                            requestSnippet = requestSnippet,
                            responseSnippet = if (captureAudit) redactSnippet(finalBody) else null,
                        )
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
                        requestSnippet = requestSnippet,
                    )
                    throw failure
                }
            } finally {
                releaseNode?.invoke(node.id)
            }
        }
        if (!anyAttempted && rateLimitedCount > 0) {
            writeSimpleResponse(
                output, 429,
                errorJson("all upstream nodes rate limited"),
                keepAlive,
            )
            return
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
        routeGroup: GatewayRouteGroup?,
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
        val standardized = JsonObject(base + ("stream" to JsonPrimitive(stream)))
        return applyChatParameterOverrides(standardized, routeGroup)
    }

    /**
     * 路由组参数覆写统一落在归一化 Chat 请求层：temperature / max_tokens / reasoning_effort
     * 都是 OpenAI Chat 标准字段，后续再按上游协议翻译即可自动生效于所有渠道。
     */
    private fun applyChatParameterOverrides(
        payload: JsonObject,
        routeGroup: GatewayRouteGroup?,
    ): JsonObject {
        if (routeGroup == null) return payload
        val overrides = linkedMapOf<String, JsonElement>()
        routeGroup.overrideTemperature?.let { overrides["temperature"] = JsonPrimitive(it) }
        routeGroup.overrideMaxTokens?.let { overrides["max_tokens"] = JsonPrimitive(it) }
        routeGroup.overrideReasoningEffort?.takeIf { it.isNotBlank() }?.let {
            overrides["reasoning_effort"] = JsonPrimitive(it)
        }
        if (overrides.isEmpty()) return payload
        val merged = LinkedHashMap(payload)
        // 若原请求带 max_completion_tokens，覆写 max_tokens 时移除旧值，避免下游翻译取到旧上限。
        if (routeGroup.overrideMaxTokens != null) merged.remove("max_completion_tokens")
        merged.putAll(overrides)
        return JsonObject(merged)
    }

    /** 入站已是 Anthropic 且上游也是 Anthropic 时直接透传，仍需在原始结构上应用覆写。 */
    private fun applyAnthropicParameterOverrides(
        payload: JsonObject,
        routeGroup: GatewayRouteGroup?,
    ): JsonObject {
        if (routeGroup == null) return payload
        val overrides = linkedMapOf<String, JsonElement>()
        routeGroup.overrideTemperature?.let { overrides["temperature"] = JsonPrimitive(it) }
        routeGroup.overrideMaxTokens?.let { overrides["max_tokens"] = JsonPrimitive(it) }
        if (overrides.isEmpty()) return payload
        return JsonObject(LinkedHashMap(payload).apply { putAll(overrides) })
    }

    /** 入站已是 Gemini 且上游也是 Gemini 时直接透传，覆写落到 generationConfig 对应字段。 */
    private fun applyGeminiParameterOverrides(
        payload: JsonObject,
        routeGroup: GatewayRouteGroup?,
    ): JsonObject {
        if (routeGroup == null) return payload
        val configOverrides = linkedMapOf<String, JsonElement>()
        routeGroup.overrideTemperature?.let { configOverrides["temperature"] = JsonPrimitive(it) }
        routeGroup.overrideMaxTokens?.let { configOverrides["maxOutputTokens"] = JsonPrimitive(it) }
        if (configOverrides.isEmpty()) return payload
        val existing = (payload["generationConfig"] as? JsonObject)?.toMap() ?: emptyMap()
        val mergedConfig = LinkedHashMap(existing).apply { putAll(configOverrides) }
        return JsonObject(LinkedHashMap(payload).apply {
            this["generationConfig"] = JsonObject(mergedConfig)
        })
    }

    private fun buildUpstreamPayload(
        kind: InboundKind,
        node: GatewayUpstreamNode,
        chatPayload: JsonObject,
        inboundPayload: JsonObject,
        stream: Boolean,
        routeGroup: GatewayRouteGroup?,
    ): JsonObject {
        return when (node.protocol.lowercase(Locale.ROOT)) {
            PROTOCOL_ANTHROPIC -> {
                if (kind == InboundKind.MESSAGES) {
                    val overridden = applyAnthropicParameterOverrides(inboundPayload, routeGroup)
                    JsonObject(
                        overridden +
                            ("model" to JsonPrimitive(node.modelId)) +
                            ("stream" to JsonPrimitive(stream)),
                    )
                } else {
                    LocalGatewayProtocolTranslator.openAiChatToAnthropicRequest(chatPayload, node.modelId)
                }
            }
            PROTOCOL_GEMINI -> {
                if (kind == InboundKind.GEMINI) {
                    applyGeminiParameterOverrides(inboundPayload, routeGroup)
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
        requestSnippet: String?,
        captureAudit: Boolean,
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
                observeQuota(node.id, response.headers)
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
                        requestSnippet = requestSnippet,
                        captureAudit = captureAudit,
                    )
                    onNodeResult(node.id, true)
                } else {
                    val text = response.body?.string().orEmpty()
                    val finalBody = convertNonStreamResponse(kind, node.protocol, text, virtualModel)
                    onNodeResult(node.id, true)
                    val totals = extractUsageFromResponse(text, finalBody).toTotals()
                    recordUsage(virtualModel.ifBlank { node.modelId }, totals)
                    logRequest(
                        virtualModel, node, 200, elapsed, attemptIndex > 0, path = path,
                        promptTokens = totals.promptTokens,
                        completionTokens = totals.completionTokens,
                        requestSnippet = requestSnippet,
                        responseSnippet = if (captureAudit) redactSnippet(finalBody) else null,
                    )
                    onHeadersCommitted()
                    writeSimpleResponse(output, 200, finalBody, keepAlive)
                }
                return WorkBuddyOutcome.Done
            }
            // 401 刷新成功：用新会话重发一次请求。
        }
    }

    /** 认证方式为 OAuth 凭证池时的单次结果：客户端已完成（Done）或按规则 Failover（Failover）。 */
    private sealed class OAuthOutcome {
        object Done : OAuthOutcome()
        data class Failover(val message: String) : OAuthOutcome()
    }

    /**
     * Codex / Grok OAuth 上游执行：
     * - 通过 [oauthTokenProvider] 以 `node.apiKey`（providerId）与 `node.authMode` 取 access token；
     * - 按认证方式注入专用头（Codex：`ChatGPT-Account-Id` / `originator` / `OpenAI-Beta`；
     *   Grok：`X-XAI-Token-Auth` / `x-grok-client-version` / `x-grok-model-override`）；
     * - 收到 401 时携带旧 token 触发一次强制刷新并重试；刷新失败或仍非 200 则按 Failover 处理；
     * - 每次响应都提取配额头交给 [onQuotaObserved]。
     */
    private fun executeOAuthNode(
        node: GatewayUpstreamNode,
        kind: InboundKind,
        inboundPayload: JsonObject,
        chatPayload: JsonObject,
        stream: Boolean,
        output: OutputStream,
        keepAlive: Boolean,
        virtualModel: String,
        startedAt: Long,
        attemptIndex: Int,
        path: String,
        onHeadersCommitted: () -> Unit,
        requestSnippet: String?,
        captureAudit: Boolean,
    ): OAuthOutcome {
        val provider = oauthTokenProvider ?: run {
            onNodeResult(node.id, false)
            return OAuthOutcome.Failover("node '${node.name}' has no OAuth token provider")
        }
        val initialToken = try {
            provider(node.apiKey, node.authMode, null)?.takeIf { it.isNotBlank() }
        } catch (_: Throwable) {
            null
        }
        if (initialToken == null) {
            onNodeResult(node.id, false)
            return OAuthOutcome.Failover("node '${node.name}' has no OAuth token")
        }
        var token: String = initialToken
        val baseUrl = effectiveBaseUrl(node)
        val codexResponsesMode = isCodexAuthMode(node.authMode) &&
            baseUrl.contains(CODEX_BACKEND_PATH, ignoreCase = true)
        val requestBody = if (codexResponsesMode) {
            if (kind == InboundKind.RESPONSES) {
                sanitizeResponsesPayload(inboundPayload, node.modelId, stream)
            } else {
                chatToResponsesPayload(chatPayload, node.modelId, stream)
            }
        } else {
            chatPayload
        }
        val requestBodyText = requestBody.toString()
        var refreshedFor401 = false
        var clientCommitted = false
        while (true) {
            val call = buildOAuthRequest(node, token, baseUrl, codexResponsesMode, requestBodyText, stream)
            try {
                var retryWithToken: String? = null
                httpClient.newCall(call).execute().use { response ->
                    observeQuota(node.id, response.headers)
                    val code = response.code
                    if (code == 401 && !refreshedFor401) {
                        refreshedFor401 = true
                        val nextToken = try {
                            provider(node.apiKey, node.authMode, token)?.takeIf { it.isNotBlank() && it != token }
                        } catch (_: Throwable) {
                            null
                        }
                        if (nextToken != null) {
                            retryWithToken = nextToken
                            return@use
                        }
                    }
                    if (code == 429 || code >= 500) {
                        onNodeResult(node.id, false)
                        return OAuthOutcome.Failover("node '${node.name}' returned HTTP $code")
                    }
                    if (code != 200) {
                        val errorText = response.body?.string().orEmpty().take(500)
                        onNodeResult(node.id, false)
                        return OAuthOutcome.Failover("node '${node.name}' returned HTTP $code: $errorText")
                    }
                    val elapsed = System.currentTimeMillis() - startedAt
                    if (stream) {
                        relayStream(
                            response, output, node, kind, virtualModel, attemptIndex, elapsed, keepAlive, path,
                            onHeadersCommitted = {
                                clientCommitted = true
                                onHeadersCommitted()
                            },
                            rawPassThrough = codexResponsesMode && kind == InboundKind.RESPONSES,
                            requestSnippet = requestSnippet,
                            captureAudit = captureAudit,
                        )
                        onNodeResult(node.id, true)
                    } else {
                        val text = response.body?.string().orEmpty()
                        val finalBody = if (codexResponsesMode && kind == InboundKind.RESPONSES) {
                            rewriteResponseModel(text, virtualModel)
                        } else {
                            convertNonStreamResponse(kind, node.protocol, text, virtualModel)
                        }
                        onNodeResult(node.id, true)
                        val totals = extractUsageFromResponse(text, finalBody).toTotals()
                        recordUsage(virtualModel.ifBlank { node.modelId }, totals)
                        logRequest(
                            virtualModel, node, 200, elapsed, attemptIndex > 0, path = path,
                            promptTokens = totals.promptTokens,
                            completionTokens = totals.completionTokens,
                            requestSnippet = requestSnippet,
                            responseSnippet = if (captureAudit) redactSnippet(finalBody) else null,
                        )
                        clientCommitted = true
                        onHeadersCommitted()
                        writeSimpleResponse(output, 200, finalBody, keepAlive)
                    }
                    return OAuthOutcome.Done
                }
                if (retryWithToken != null) {
                    token = retryWithToken
                    continue
                }
            } catch (failure: IOException) {
                onNodeResult(node.id, false)
                if (clientCommitted) {
                    logRequest(
                        virtualModel, node, 200, System.currentTimeMillis() - startedAt, attemptIndex > 0,
                        path = path,
                        errorMessage = "stream aborted after response committed: ${failure.message}",
                        requestSnippet = requestSnippet,
                    )
                    throw failure
                }
                return OAuthOutcome.Failover("node '${node.name}' failed: ${failure.message}")
            }
        }
    }

    private fun isOAuthAuthMode(authMode: String): Boolean =
        isCodexAuthMode(authMode) || isGrokAuthMode(authMode)

    private fun isCodexAuthMode(authMode: String): Boolean =
        authMode.trim().equals(AUTH_OPENAI_CHATGPT, ignoreCase = true)

    private fun isGrokAuthMode(authMode: String): Boolean =
        authMode.trim().equals(AUTH_XAI_GROK, ignoreCase = true)

    private fun effectiveBaseUrl(node: GatewayUpstreamNode): String {
        val configured = node.baseUrl.trim()
        if (configured.isNotEmpty()) return configured
        return when {
            isCodexAuthMode(node.authMode) -> CODEX_DEFAULT_BASE_URL
            isGrokAuthMode(node.authMode) -> GROK_DEFAULT_BASE_URL
            else -> configured
        }
    }

    private fun buildOAuthRequest(
        node: GatewayUpstreamNode,
        token: String,
        baseUrl: String,
        codexResponsesMode: Boolean,
        body: String,
        stream: Boolean,
    ): Request {
        val trimmed = baseUrl.trimEnd('/')
        val url = when {
            codexResponsesMode -> if (trimmed.endsWith("/responses")) trimmed else "$trimmed/responses"
            trimmed.endsWith("/chat/completions") -> trimmed
            trimmed.endsWith("/responses") -> trimmed
            else -> "$trimmed/chat/completions"
        }
        val builder = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "application/json")
            .header("Accept", if (stream) "text/event-stream" else "application/json")
            .post(body.toRequestBody("application/json".toMediaType()))
        when {
            isCodexAuthMode(node.authMode) -> {
                codexAccountId(token)?.let { builder.header("ChatGPT-Account-Id", it) }
                builder.header("originator", CODEX_ORIGINATOR)
                builder.header("OpenAI-Beta", CODEX_OPENAI_BETA)
            }
            isGrokAuthMode(node.authMode) -> {
                builder.header("X-XAI-Token-Auth", GROK_TOKEN_AUTH)
                builder.header("x-grok-client-version", GROK_CLIENT_VERSION)
                builder.header("x-grok-model-override", node.modelId)
            }
        }
        return builder.build()
    }

    /** 从 Codex access token 的 JWT payload 中解析 `chatgpt_account_id`；解析失败返回 null。 */
    private fun codexAccountId(accessToken: String): String? = runCatching {
        val parts = accessToken.split('.')
        if (parts.size < 2) return@runCatching null
        val payloadText = String(Base64.getUrlDecoder().decode(parts[1]), Charsets.UTF_8)
        val payload = Json.parseToJsonElement(payloadText).jsonObject
        val auth = payload["https://api.openai.com/auth"] as? JsonObject ?: return@runCatching null
        (auth["chatgpt_account_id"] as? JsonPrimitive)?.contentOrNull
            ?.takeIf { it.isNotBlank() }
    }.getOrNull()

    /** Codex 后端 `/responses` 入站请求清洗：替换模型、剔除不支持的字段并补齐必要开关。 */
    private fun sanitizeResponsesPayload(payload: JsonObject, modelId: String, stream: Boolean): JsonObject {
        val filtered = payload.filterKeys { it !in CODEX_UNSUPPORTED_FIELDS }.toMutableMap()
        filtered["model"] = JsonPrimitive(modelId)
        filtered["stream"] = JsonPrimitive(stream)
        if ("store" !in filtered) filtered["store"] = JsonPrimitive(false)
        if ("parallel_tool_calls" !in filtered) filtered["parallel_tool_calls"] = JsonPrimitive(true)
        val include = (payload["include"] as? JsonArray)?.toMutableList() ?: mutableListOf()
        if (include.none { (it as? JsonPrimitive)?.contentOrNull == "reasoning.encrypted_content" }) {
            include.add(JsonPrimitive("reasoning.encrypted_content"))
        }
        filtered["include"] = JsonArray(include)
        return JsonObject(filtered)
    }

    /** 把 Chat Completions 请求体转换为 Codex `/responses` 可接受的最小 Responses 请求体。 */
    private fun chatToResponsesPayload(chatPayload: JsonObject, modelId: String, stream: Boolean): JsonObject {
        val input = buildJsonArray {
            val messages = chatPayload["messages"] as? JsonArray
            messages?.forEach { element ->
                val message = element as? JsonObject ?: return@forEach
                val rawRole = (message["role"] as? JsonPrimitive)?.contentOrNull ?: "user"
                val role = when (rawRole) {
                    "developer" -> "system"
                    "tool" -> "user"
                    else -> rawRole
                }
                val contentType = if (role == "assistant") "output_text" else "input_text"
                add(buildJsonObject {
                    put("type", "message")
                    put("role", role)
                    put("content", buildJsonArray {
                        add(buildJsonObject {
                            put("type", contentType)
                            put("text", responseContentText(message["content"]))
                        })
                    })
                })
                (message["tool_calls"] as? JsonArray)?.forEach { callElement ->
                    val call = callElement as? JsonObject ?: return@forEach
                    val function = call["function"] as? JsonObject ?: return@forEach
                    val name = (function["name"] as? JsonPrimitive)?.contentOrNull ?: return@forEach
                    val callId = (call["id"] as? JsonPrimitive)?.contentOrNull ?: "call_${call.hashCode()}"
                    val arguments = (function["arguments"] as? JsonPrimitive)?.contentOrNull ?: "{}"
                    add(buildJsonObject {
                        put("type", "function_call")
                        put("call_id", callId)
                        put("name", name)
                        put("arguments", arguments)
                    })
                }
            }
        }
        return buildJsonObject {
            put("model", modelId)
            put("input", input)
            put("stream", stream)
            put("store", false)
            put("parallel_tool_calls", true)
            (chatPayload["tools"] as? JsonArray)?.let { tools ->
                val converted = buildJsonArray {
                    tools.forEach { element ->
                        val tool = element as? JsonObject ?: return@forEach
                        val function = tool["function"] as? JsonObject ?: return@forEach
                        val name = (function["name"] as? JsonPrimitive)?.contentOrNull ?: return@forEach
                        add(buildJsonObject {
                            put("type", "function")
                            put("name", name)
                            (function["description"] as? JsonPrimitive)?.contentOrNull?.let { put("description", it) }
                            (function["parameters"] as? JsonObject)?.let { put("parameters", it) }
                        })
                    }
                }
                if (converted.isNotEmpty()) put("tools", converted)
            }
            put("include", buildJsonArray { add(JsonPrimitive("reasoning.encrypted_content")) })
        }
    }

    private fun responseContentText(content: JsonElement?): String = when (content) {
        null, is JsonNull -> ""
        is JsonPrimitive -> content.contentOrNull ?: content.content
        is JsonArray -> content.joinToString("") { element ->
            when (element) {
                is JsonPrimitive -> element.contentOrNull ?: ""
                is JsonObject -> (element["text"] as? JsonPrimitive)?.contentOrNull ?: ""
                else -> ""
            }
        }
        else -> ""
    }

    private fun rewriteResponseModel(text: String, virtualModel: String): String {
        val payload = parseJsonObject(text) ?: return text
        if (payload["model"] == null) return text
        return JsonObject(payload + ("model" to JsonPrimitive(virtualModel))).toString()
    }

    /** 提取上游响应中的 `x-ratelimit-*` 与 `retry-after` 并回调；键统一小写。 */
    private fun observeQuota(nodeId: String, headers: okhttp3.Headers) {
        val callback = onQuotaObserved ?: return
        val extracted = linkedMapOf<String, String>()
        for (index in 0 until headers.size) {
            val name = headers.name(index).lowercase(Locale.ROOT)
            if (name.startsWith("x-ratelimit-") || name == "retry-after") {
                extracted[name] = headers.value(index)
            }
        }
        runCatching { callback(nodeId, extracted) }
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
        rawPassThrough: Boolean = false,
        requestSnippet: String? = null,
        captureAudit: Boolean = false,
    ) {
        val source = response.body?.source() ?: throw IOException("empty upstream body")
        val usageAccumulator = UsageAccumulator()
        val auditBuffer = if (captureAudit) StringBuilder() else null

        fun captureLine(line: String) {
            val buffer = auditBuffer ?: return
            if (buffer.length < MAX_AUDIT_CAPTURE_CHARS) buffer.append(line).append('\n')
        }

        fun observeLine(line: String) {
            captureLine(line)
            val trimmed = line.trimStart()
            if (!trimmed.startsWith("data:")) return
            val data = trimmed.removePrefix("data:").trim()
            if (data.isEmpty() || data == "[DONE]") return
            val event = runCatching { Json.parseToJsonElement(data).jsonObject }.getOrNull() ?: return
            usageAccumulator.observe(event)
        }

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
                rawPassThrough -> {
                    while (!closed.get()) {
                        val line = source.readUtf8Line() ?: break
                        observeLine(line)
                        writer.writeLine(line)
                    }
                }
                kind == InboundKind.MESSAGES && protocol == PROTOCOL_ANTHROPIC -> {
                    while (!closed.get()) {
                        val line = source.readUtf8Line() ?: break
                        observeLine(line)
                        writer.writeLine(line)
                    }
                }
                kind == InboundKind.GEMINI && protocol == PROTOCOL_GEMINI -> {
                    while (!closed.get()) {
                        val line = source.readUtf8Line() ?: break
                        observeLine(line)
                        writer.writeLine(line)
                    }
                }
                else -> relayTransformedStream(
                    source,
                    writer,
                    protocol,
                    kind,
                    virtualModel,
                    onUpstreamLine = ::captureLine,
                    onUpstreamEvent = { event -> usageAccumulator.observe(event) },
                )
            }
            val totals = usageAccumulator.toTotals()
            recordUsage(virtualModel.ifBlank { node.modelId }, totals)
            logRequest(
                virtualModel, node, 200, elapsedMs, attemptIndex > 0, path = path,
                promptTokens = totals.promptTokens,
                completionTokens = totals.completionTokens,
                requestSnippet = requestSnippet,
                responseSnippet = auditBuffer?.let { redactSnippet(it.toString()) },
            )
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
        onUpstreamLine: ((String) -> Unit)? = null,
        onUpstreamEvent: ((JsonObject) -> Unit)? = null,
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
            onUpstreamLine?.invoke(line)
            if (!line.startsWith("data:")) continue
            val data = line.removePrefix("data:").trim()
            if (data.isEmpty()) continue
            // 上游的结束事件不在此处转写，统一在循环外按需补发。
            if (data == "[DONE]") break
            val event = runCatching { Json.parseToJsonElement(data).jsonObject }.getOrNull() ?: continue
            onUpstreamEvent?.invoke(event)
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

    private data class UsageTotals(
        val promptTokens: Int = 0,
        val completionTokens: Int = 0,
    )

    private data class ExtractedUsage(
        val promptTokens: Int? = null,
        val completionTokens: Int? = null,
    ) {
        fun toTotals(): UsageTotals = UsageTotals(
            promptTokens = promptTokens?.coerceAtLeast(0) ?: 0,
            completionTokens = completionTokens?.coerceAtLeast(0) ?: 0,
        )
    }

    private inner class UsageAccumulator {
        private var promptTokens: Int? = null
        private var completionTokens: Int? = null

        fun observe(event: JsonObject) {
            val usage = extractUsage(event) ?: return
            usage.promptTokens?.let { promptTokens = it.coerceAtLeast(0) }
            usage.completionTokens?.let { completionTokens = it.coerceAtLeast(0) }
        }

        fun toTotals(): UsageTotals = UsageTotals(
            promptTokens = promptTokens ?: 0,
            completionTokens = completionTokens ?: 0,
        )
    }

    private fun extractUsageFromResponse(raw: String, finalBody: String): ExtractedUsage {
        parseJsonObject(raw)?.let { extractUsage(it) }?.let { return it }
        parseJsonObject(finalBody)?.let { extractUsage(it) }?.let { return it }
        return ExtractedUsage()
    }

    /** 兼容 OpenAI（prompt/completion）、Anthropic（input/output）与 Gemini（usageMetadata）三种 usage 结构。 */
    private fun extractUsage(obj: JsonObject): ExtractedUsage? {
        (obj["usage"] as? JsonObject)?.let { usage -> extractUsageFields(usage)?.let { return it } }
        (obj["usageMetadata"] as? JsonObject)?.let { metadata -> extractUsageFields(metadata)?.let { return it } }
        (obj["message"] as? JsonObject)?.let { message ->
            (message["usage"] as? JsonObject)?.let { usage -> extractUsageFields(usage)?.let { return it } }
        }
        (obj["response"] as? JsonObject)?.let { response -> extractUsage(response)?.let { return it } }
        return extractUsageFields(obj)
    }

    private fun extractUsageFields(obj: JsonObject): ExtractedUsage? {
        val prompt = jsonInt(obj["prompt_tokens"])
            ?: jsonInt(obj["input_tokens"])
            ?: jsonInt(obj["promptTokenCount"])
        val completion = jsonInt(obj["completion_tokens"])
            ?: jsonInt(obj["output_tokens"])
            ?: jsonInt(obj["candidatesTokenCount"])
        if (prompt == null && completion == null) return null
        return ExtractedUsage(promptTokens = prompt, completionTokens = completion)
    }

    private fun jsonInt(element: JsonElement?): Int? =
        (element as? JsonPrimitive)?.contentOrNull?.trim()?.toIntOrNull()

    private fun recordUsage(model: String, totals: UsageTotals) {
        runCatching { onUsageRecorded?.invoke(model, totals.promptTokens, totals.completionTokens) }
    }

    private fun shouldCaptureAuditBody(): Boolean =
        runCatching { captureAuditBodyProvider?.invoke() == true }.getOrDefault(false)

    private fun redactSnippet(text: String): String {
        if (text.isEmpty()) return ""
        return redactText(text).take(MAX_AUDIT_SNIPPET_CHARS)
    }

    private fun redactText(text: String): String {
        val trimmed = text.trim()
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            val parsed = runCatching { Json.parseToJsonElement(trimmed) }.getOrNull()
            if (parsed != null) return redactJsonElement(parsed).toString()
        }
        if (text.lineSequence().any { it.trimStart().startsWith("data:") }) {
            return text.lineSequence().joinToString("\n") { line ->
                val trimmedLine = line.trimStart()
                val leading = line.substring(0, line.length - trimmedLine.length)
                if (trimmedLine.startsWith("data:")) {
                    val payload = trimmedLine.removePrefix("data:").trim()
                    if (payload.isEmpty() || payload == "[DONE]") {
                        line
                    } else {
                        val parsed = runCatching { Json.parseToJsonElement(payload) }.getOrNull()
                        if (parsed != null) {
                            leading + "data: " + redactJsonElement(parsed).toString()
                        } else {
                            maskInlineSensitive(trimmedLine)
                        }
                    }
                } else {
                    maskInlineSensitive(line)
                }
            }
        }
        return maskInlineSensitive(text)
    }

    private fun redactJsonElement(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(
            element.mapValues { (key, value) ->
                if (isSensitiveAuditKey(key)) JsonPrimitive(AUDIT_MASK) else redactJsonElement(value)
            },
        )
        is JsonArray -> JsonArray(element.map { redactJsonElement(it) })
        else -> element
    }

    private fun isSensitiveAuditKey(key: String): Boolean {
        val normalized = key.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }
        if (normalized.isEmpty()) return false
        if (normalized.contains("apikey") ||
            normalized.contains("secret") ||
            normalized.contains("password") ||
            normalized.contains("authorization") ||
            normalized.contains("cookie")
        ) {
            return true
        }
        return normalized == "token" || normalized == "tokens" || normalized.endsWith("token")
    }

    private fun maskInlineSensitive(text: String): String =
        SENSITIVE_TEXT_REGEX.replace(text) { match -> match.groupValues[1] + AUDIT_MASK }

    private fun logRequest(
        virtualModel: String,
        node: GatewayUpstreamNode,
        statusCode: Int,
        elapsedMs: Long,
        isFailover: Boolean,
        path: String = "/v1/chat/completions",
        errorMessage: String? = null,
        promptTokens: Int = 0,
        completionTokens: Int = 0,
        requestSnippet: String? = null,
        responseSnippet: String? = null,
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
                    promptTokens = promptTokens,
                    completionTokens = completionTokens,
                    requestSnippet = requestSnippet,
                    responseSnippet = responseSnippet,
                )
            )
        }
    }

    private fun respondAdmin(
        output: OutputStream,
        keepAlive: Boolean,
        block: (LocalGatewayAdminHandler) -> String,
    ) {
        val handler = adminHandler
        if (handler == null) {
            writeSimpleResponse(output, 404, errorJson("not found"), keepAlive)
            return
        }
        runCatching { block(handler) }.fold(
            onSuccess = { body -> writeSimpleResponse(output, 200, body, keepAlive) },
            onFailure = { failure ->
                writeSimpleResponse(
                    output,
                    500,
                    errorJson(failure.message?.takeIf { it.isNotBlank() } ?: "admin handler error"),
                    keepAlive,
                )
            },
        )
    }

    private fun respondAdminMutation(
        output: OutputStream,
        keepAlive: Boolean,
        block: (LocalGatewayAdminHandler) -> Result<String>,
    ) {
        val handler = adminHandler
        if (handler == null) {
            writeSimpleResponse(output, 404, errorJson("not found"), keepAlive)
            return
        }
        val outcome = runCatching { block(handler) }.getOrElse { failure ->
            writeSimpleResponse(
                output,
                400,
                errorJson(failure.message?.takeIf { it.isNotBlank() } ?: "invalid request"),
                keepAlive,
            )
            return
        }
        outcome.fold(
            onSuccess = { body -> writeSimpleResponse(output, 200, body, keepAlive) },
            onFailure = { failure ->
                writeSimpleResponse(
                    output,
                    400,
                    errorJson(failure.message?.takeIf { it.isNotBlank() } ?: "invalid request"),
                    keepAlive,
                )
            },
        )
    }

    private fun writeSimpleResponse(
        output: OutputStream,
        status: Int,
        body: String,
        keepAlive: Boolean = true,
        contentType: String = "application/json; charset=utf-8",
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = StringBuilder()
            .append("HTTP/1.1 ").append(status).append(' ').append(reason(status)).append("\r\n")
            .append("Content-Type: ").append(contentType).append("\r\n")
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
        401 -> "Unauthorized"
        404 -> "Not Found"
        429 -> "Too Many Requests"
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
        val headers: Map<String, String> = emptyMap(),
        val query: String = "",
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
        val path = target.substringBefore('?')
        val query = if (target.contains('?')) target.substringAfter('?') else ""
        return Parsed(HttpRequest(parts[0], path, body, headers, query), keepAlive)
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
        const val PROBE_TIMEOUT_MS = 5_000L
        const val BEARER_PREFIX_LENGTH = 7
        const val MAX_AUDIT_SNIPPET_CHARS = 1024
        const val MAX_AUDIT_CAPTURE_CHARS = 16 * 1024
        const val AUDIT_MASK = "***"
        const val OK_JSON = """{"ok":true}"""
        val WEB_CONSOLE_PATHS = setOf("/", "/index.html", "/admin", "/ui")
        const val DEFAULT_VIRTUAL_MODEL = "magpie-auto"
        const val PROTOCOL_OPENAI = "openai"
        const val PROTOCOL_ANTHROPIC = "anthropic"
        const val PROTOCOL_WORKBUDDY = "workbuddy"
        const val PROTOCOL_GEMINI = "gemini"
        const val ANTHROPIC_VERSION = "2023-06-01"
        const val EXPIRY_REFRESH_MARGIN_MS = 60_000L
        const val AUTH_OPENAI_CHATGPT = "openai_chatgpt"
        const val AUTH_XAI_GROK = "xai_grok"
        const val CODEX_DEFAULT_BASE_URL = "https://chatgpt.com/backend-api/codex"
        const val CODEX_BACKEND_PATH = "/backend-api/codex"
        const val CODEX_ORIGINATOR = "eta"
        const val CODEX_OPENAI_BETA = "responses=experimental"
        const val GROK_DEFAULT_BASE_URL = "https://cli-chat-proxy.grok.com/v1"
        const val GROK_TOKEN_AUTH = "xai-grok-cli"
        const val GROK_CLIENT_VERSION = "1.0.77"
        val SENSITIVE_TEXT_REGEX = Regex(
            """(?i)((?:api[_-]?key|access[_-]?token|refresh[_-]?token|token|secret|password|authorization)\s*["']?\s*[:=]\s*["']?)([^"',\s}\]]+)""",
        )
        val CODEX_UNSUPPORTED_FIELDS = setOf(
            "max_output_tokens", "max_tokens", "temperature", "top_p", "background", "conversation",
        )
    }
}
