package io.github.mangi.eta.agent.gateway

import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.Locale
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSource
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * [LocalGatewayServer] 的端到端单测。
 *
 * 上游不引入 MockWebServer，直接用 JDK [ServerSocket] 起一个最小 HTTP/1.1 服务：
 * 这样测试只依赖 JDK + OkHttp，不增加任何测试库，也能精确控制流式分块与 429 响应。
 * 网关本身绑定 `127.0.0.1:0`，每个用例使用独立随机端口，避免并行测试互相抢端口。
 */
class LocalGatewayServerTest {
    private val httpClient = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(3, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    private val upstreams = mutableListOf<FakeUpstream>()
    private val logs = CopyOnWriteArrayList<GatewayRequestLog>()
    private lateinit var failoverLog: CountDownLatch
    private var server: LocalGatewayServer? = null
    private var baseUrl: String = ""

    @Before
    fun setUp() {
        logs.clear()
        failoverLog = CountDownLatch(1)
        baseUrl = ""
    }

    @After
    fun tearDown() {
        // 先关上游，避免网关的流式读取还阻塞在等待下一块数据上。
        upstreams.forEach { it.close() }
        upstreams.clear()
        runCatching { server?.close() }
        server = null
        httpClient.connectionPool.evictAll()
        httpClient.dispatcher.executorService.shutdownNow()
    }

    @Test
    fun healthAndModelsReturnExpectedJson() {
        startGateway { emptyList() }

        val (healthCode, healthBody) = get("/health")
        assertEquals(200, healthCode)
        val health = JSONObject(healthBody)
        assertTrue("health should report ok: $healthBody", health.getBoolean("ok"))
        assertEquals("eta-local-gateway", health.getString("gateway"))

        val (modelsCode, modelsBody) = get("/v1/models")
        assertEquals(200, modelsCode)
        val models = JSONObject(modelsBody)
        assertEquals("list", models.getString("object"))
        val data = models.getJSONArray("data")
        val ids = buildList {
            for (index in 0 until data.length()) {
                add(data.getJSONObject(index).getString("id"))
            }
        }
        assertEquals(listOf("magpie-auto", "magpie-fast"), ids)
    }

    @Test
    fun firstUpstream429FailsOverToSecondAndMarksLogAsFailover() {
        val primary = FakeUpstream {
            FakeResponse(
                status = 429,
                contentType = JSON_CONTENT_TYPE,
                chunks = listOf("""{"error":{"message":"rate limited"}}"""),
            )
        }
        val secondary = FakeUpstream {
            FakeResponse(
                status = 200,
                contentType = JSON_CONTENT_TYPE,
                chunks = listOf(CHAT_COMPLETION_BODY),
            )
        }
        upstreams += primary
        upstreams += secondary

        startGateway {
            listOf(
                node(id = "primary", baseUrl = primary.baseUrl, priority = 0),
                node(id = "secondary", baseUrl = secondary.baseUrl, priority = 1),
            )
        }

        val request = Request.Builder()
            .url("$baseUrl/v1/chat/completions")
            .post(CHAT_REQUEST.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        httpClient.newCall(request).execute().use { response ->
            assertEquals(200, response.code)
            assertTrue(
                "gateway should return the second upstream body",
                response.body?.string().orEmpty().contains("chatcmpl-upstream-2"),
            )
        }

        assertEquals("first upstream should be attempted once", 1, primary.requests.size)
        assertEquals("second upstream should receive the retry", 1, secondary.requests.size)
        assertTrue("expected a failover request log", failoverLog.await(2, TimeUnit.SECONDS))
        assertTrue(logs.any { it.isFailover && it.statusCode == 200 })
    }

    @Test
    fun streamingChatRelaysSseChunksBeforeUpstreamFinishes() {
        val gate = StreamGate()
        val firstEvent = """data: {"id":"chunk-1","object":"chat.completion.chunk",""" +
            """"choices":[{"index":0,"delta":{"content":"Hel"}}]}""" + "\n\n"
        val tailEvents = """data: {"id":"chunk-2","object":"chat.completion.chunk",""" +
            """"choices":[{"index":0,"delta":{"content":"lo"}}]}""" + "\n\n" +
            "data: [DONE]\n\n"
        val upstream = FakeUpstream {
            FakeResponse(
                status = 200,
                contentType = "text/event-stream",
                chunks = listOf(firstEvent, tailEvents),
                gateAfterFirstChunk = gate,
            )
        }
        upstreams += upstream

        startGateway { listOf(node(id = "stream", baseUrl = upstream.baseUrl, priority = 0)) }

        val request = Request.Builder()
            .url("$baseUrl/v1/chat/completions")
            .post(STREAM_REQUEST.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        httpClient.newCall(request).execute().use { response ->
            assertEquals(200, response.code)
            val source = response.body?.source() ?: throw AssertionError("missing SSE body")
            val firstData = readNextDataLine(source)
            assertTrue("first chunk should arrive before upstream finishes: $firstData", firstData.contains("chunk-1"))

            // 上游此刻仍阻塞在 gate 上；能读到第一块就说明网关没有把整个 SSE 缓冲完再返回。
            gate.release()

            val remaining = mutableListOf<String>()
            while (true) {
                val line = source.readUtf8Line() ?: break
                if (line.startsWith("data:")) remaining += line
            }
            assertTrue("second chunk missing: $remaining", remaining.any { it.contains("chunk-2") })
            assertEquals("data: [DONE]", remaining.last().trim())
        }
        assertFalse("gateway buffered SSE instead of relaying chunks", gate.timedOut)
    }

    @Test
    fun workBuddyNodeRewritesHeadersBodyAndRelaysSseStream() {
        val session = WorkBuddySession(
            id = "workbuddy:u1",
            siteId = "workbuddy",
            uid = "u1",
            accessToken = "access-token-1",
            refreshToken = "refresh-token-1",
            expiresAtMs = System.currentTimeMillis() + 3_600_000L,
            updatedAtMs = System.currentTimeMillis(),
        )
        val firstEvent = """data: {"id":"wb-1","object":"chat.completion.chunk",""" +
            """"choices":[{"index":0,"delta":{"content":"Hi"}}]}""" + "\n\n"
        val tailEvents = """data: {"id":"wb-2","object":"chat.completion.chunk",""" +
            """"choices":[{"index":0,"delta":{"content":"!"}}]}""" + "\n\n" +
            "data: [DONE]\n\n"
        // basePath 为空：baseUrl 不带 /v1，网关应自己拼出 /v2/chat/completions。
        val upstream = FakeUpstream(basePath = "") {
            FakeResponse(
                status = 200,
                contentType = "text/event-stream",
                chunks = listOf(firstEvent, tailEvents),
            )
        }
        upstreams += upstream

        val workBuddyNode = GatewayUpstreamNode(
            id = "wb",
            name = "node-wb",
            baseUrl = upstream.baseUrl,
            apiKey = "workbuddy:u1",
            modelId = "deepseek-v4.1-flash",
            protocol = "workbuddy",
            enabled = true,
            priority = 0,
        )
        startGateway(
            workBuddySessionProvider = { if (it == "workbuddy:u1") session else null },
        ) { listOf(workBuddyNode) }

        val chatRequestBody =
            "{\"model\":\"magpie-auto\",\"stream\":true,\"max_completion_tokens\":128," +
                "\"messages\":[{\"role\":\"developer\",\"content\":\"dev instructions\"}," +
                "{\"role\":\"user\",\"content\":\"hello\"}]}"
        val request = Request.Builder()
            .url("$baseUrl/v1/chat/completions")
            .post(chatRequestBody.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        httpClient.newCall(request).execute().use { response ->
            assertEquals(200, response.code)
            val source = response.body?.source() ?: throw AssertionError("missing SSE body")
            val firstData = readNextDataLine(source)
            assertTrue("first chunk should be relayed: $firstData", firstData.contains("wb-1"))
            val remaining = mutableListOf<String>()
            while (true) {
                val line = source.readUtf8Line() ?: break
                if (line.startsWith("data:")) remaining += line
            }
            assertTrue("second chunk missing: $remaining", remaining.any { it.contains("wb-2") })
            assertEquals("data: [DONE]", remaining.last().trim())
        }

        val sent = upstream.requests.single()
        assertEquals("gateway should target /v2/chat/completions", "/v2/chat/completions", sent.path)
        assertTrue(
            "User-Agent should carry WorkBuddy marker: ${sent.headers["user-agent"]}",
            sent.headers["user-agent"].orEmpty().contains("WorkBuddy/"),
        )
        assertEquals("u1", sent.headers["x-user-id"])
        assertEquals("Bearer access-token-1", sent.headers["authorization"])

        val sentBody = JSONObject(sent.body)
        assertEquals("model should be replaced with node.modelId", "deepseek-v4.1-flash", sentBody.getString("model"))
        assertEquals("max_completion_tokens should become max_tokens", 128, sentBody.getInt("max_tokens"))
        val roles = buildList {
            val messages = sentBody.getJSONArray("messages")
            for (index in 0 until messages.length()) add(messages.getJSONObject(index).getString("role"))
        }
        assertFalse("developer role must be rewritten to system: $roles", roles.contains("developer"))
        assertTrue("rewritten system role expected: $roles", roles.contains("system"))
        assertTrue("user message must be preserved: $roles", roles.contains("user"))
    }

    @Test
    fun messagesStreamFromOpenAiUpstreamReturnsAnthropicSseWithToolUseAndThinking() {
        val upstream = FakeUpstream {
            FakeResponse(
                status = 200,
                contentType = "text/event-stream",
                chunks = listOf(
                    """data: {"id":"chatcmpl-m1","object":"chat.completion.chunk","created":1700000000,"model":"upstream-model","choices":[{"index":0,"delta":{"role":"assistant","reasoning_content":"Let me think"},"finish_reason":null}]}""" + "\n\n",
                    """data: {"id":"chatcmpl-m1","object":"chat.completion.chunk","created":1700000000,"model":"upstream-model","choices":[{"index":0,"delta":{"content":"Calling tool"},"finish_reason":null}]}""" + "\n\n",
                    """data: {"id":"chatcmpl-m1","object":"chat.completion.chunk","created":1700000000,"model":"upstream-model","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"weather","arguments":""}}]},"finish_reason":null}]}""" + "\n\n",
                    """data: {"id":"chatcmpl-m1","object":"chat.completion.chunk","created":1700000000,"model":"upstream-model","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"{\"city\":\"Paris\"}"}}]},"finish_reason":null}]}""" + "\n\n",
                    """data: {"id":"chatcmpl-m1","object":"chat.completion.chunk","created":1700000000,"model":"upstream-model","choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}],"usage":{"prompt_tokens":10,"completion_tokens":5,"total_tokens":15}}""" + "\n\n" +
                        "data: [DONE]\n\n",
                ),
            )
        }
        upstreams += upstream
        startGateway { listOf(node(id = "openai", baseUrl = upstream.baseUrl, priority = 0)) }

        val (code, body) = post(
            "/v1/messages",
            """{"model":"magpie-auto","stream":true,"max_tokens":256,"messages":[{"role":"user","content":"What is the weather?"}]}""",
        )
        assertEquals(200, code)
        assertTrue("Anthropic SSE event framing expected: $body", body.contains("event: message_start\ndata: "))
        assertTrue(body.contains("event: content_block_delta\ndata: "))

        val eventNames = sseEventNames(body)
        val payloads = sseDataObjects(body)
        assertEquals(
            "every Anthropic event must carry its type as the SSE event name",
            payloads.map { it.getString("type") },
            eventNames,
        )
        assertEquals("message_start", eventNames.first())
        assertEquals("message_stop", eventNames.last())
        assertTrue(
            "thinking block missing: $body",
            payloads.any {
                it.optString("type") == "content_block_start" &&
                    it.getJSONObject("content_block").optString("type") == "thinking"
            },
        )
        assertTrue(
            "thinking_delta missing: $body",
            payloads.any {
                it.optString("type") == "content_block_delta" &&
                    it.getJSONObject("delta").optString("type") == "thinking_delta"
            },
        )
        val toolStart = payloads.first {
            it.optString("type") == "content_block_start" &&
                it.getJSONObject("content_block").optString("type") == "tool_use"
        }.getJSONObject("content_block")
        assertEquals("call_1", toolStart.getString("id"))
        assertEquals("weather", toolStart.getString("name"))
        assertTrue(
            "tool input_json_delta missing: $body",
            payloads.any {
                it.optString("type") == "content_block_delta" &&
                    it.getJSONObject("delta").optString("type") == "input_json_delta" &&
                    it.getJSONObject("delta").getString("partial_json").contains("Paris")
            },
        )
        val messageDelta = payloads.first { it.optString("type") == "message_delta" }
        assertEquals("tool_use", messageDelta.getJSONObject("delta").getString("stop_reason"))

        val sent = upstream.requests.single()
        assertEquals("/v1/chat/completions", sent.path)
        val sentBody = JSONObject(sent.body)
        assertEquals("upstream-model", sentBody.getString("model"))
        assertTrue("stream flag must be forwarded: $sentBody", sentBody.getBoolean("stream"))
        assertEquals("user", sentBody.getJSONArray("messages").getJSONObject(0).getString("role"))
    }

    @Test
    fun messagesFailsOverToSecondOpenAiNodeOn429() {
        val primary = FakeUpstream {
            FakeResponse(
                status = 429,
                contentType = JSON_CONTENT_TYPE,
                chunks = listOf("""{"error":{"message":"rate limited"}}"""),
            )
        }
        val secondary = FakeUpstream {
            FakeResponse(
                status = 200,
                contentType = "text/event-stream",
                chunks = listOf(
                    """data: {"id":"chatcmpl-m2","object":"chat.completion.chunk","model":"upstream-model","choices":[{"index":0,"delta":{"role":"assistant","content":"from backup"},"finish_reason":null}]}""" + "\n\n",
                    """data: {"id":"chatcmpl-m2","object":"chat.completion.chunk","model":"upstream-model","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""" + "\n\n" +
                        "data: [DONE]\n\n",
                ),
            )
        }
        upstreams += primary
        upstreams += secondary
        startGateway {
            listOf(
                node(id = "primary", baseUrl = primary.baseUrl, priority = 0),
                node(id = "secondary", baseUrl = secondary.baseUrl, priority = 1),
            )
        }

        val (code, body) = post(
            "/v1/messages",
            """{"model":"magpie-auto","stream":true,"messages":[{"role":"user","content":"hello"}]}""",
        )
        assertEquals(200, code)
        assertTrue("failover backup content missing: $body", body.contains("from backup"))
        assertTrue(body.contains("event: message_stop"))
        assertEquals(1, primary.requests.size)
        assertEquals(1, secondary.requests.size)
        assertTrue("expected a failover request log", failoverLog.await(2, TimeUnit.SECONDS))
        assertTrue(logs.any { it.path == "/v1/messages" && it.isFailover && it.statusCode == 200 })
    }

    @Test
    fun responsesNonStreamConvertsOpenAiChatCompletion() {
        val upstream = FakeUpstream {
            FakeResponse(
                status = 200,
                contentType = JSON_CONTENT_TYPE,
                chunks = listOf(CHAT_COMPLETION_BODY),
            )
        }
        upstreams += upstream
        startGateway { listOf(node(id = "openai", baseUrl = upstream.baseUrl, priority = 0)) }

        val (code, body) = post(
            "/v1/responses",
            """{"model":"magpie-auto","instructions":"be brief","input":"hello"}""",
        )
        assertEquals(200, code)
        val json = JSONObject(body)
        assertEquals("response", json.getString("object"))
        assertEquals("completed", json.getString("status"))
        assertEquals("magpie-auto", json.getString("model"))
        val output = json.getJSONArray("output")
        assertEquals(1, output.length())
        val message = output.getJSONObject(0)
        assertEquals("message", message.getString("type"))
        val content = message.getJSONArray("content").getJSONObject(0)
        assertEquals("output_text", content.getString("type"))
        assertEquals("hello from backup", content.getString("text"))
        assertEquals(1, json.getJSONObject("usage").getInt("input_tokens"))

        val sent = upstream.requests.single()
        assertEquals("/v1/chat/completions", sent.path)
        val sentBody = JSONObject(sent.body)
        assertEquals("upstream-model", sentBody.getString("model"))
        val messages = sentBody.getJSONArray("messages")
        assertEquals("system", messages.getJSONObject(0).getString("role"))
        assertEquals("be brief", messages.getJSONObject(0).getString("content"))
        assertEquals("user", messages.getJSONObject(1).getString("role"))
        assertEquals("hello", messages.getJSONObject(1).getString("content"))
    }

    @Test
    fun responsesStreamEmitsResponsesEvents() {
        val upstream = FakeUpstream {
            FakeResponse(
                status = 200,
                contentType = "text/event-stream",
                chunks = listOf(
                    """data: {"id":"chatcmpl-r1","object":"chat.completion.chunk","created":1700000000,"model":"upstream-model","choices":[{"index":0,"delta":{"role":"assistant","content":"Hel"},"finish_reason":null}]}""" + "\n\n",
                    """data: {"id":"chatcmpl-r1","object":"chat.completion.chunk","created":1700000000,"model":"upstream-model","choices":[{"index":0,"delta":{"content":"lo"},"finish_reason":"stop"}],"usage":{"prompt_tokens":3,"completion_tokens":2,"total_tokens":5}}""" + "\n\n" +
                        "data: [DONE]\n\n",
                ),
            )
        }
        upstreams += upstream
        startGateway { listOf(node(id = "openai", baseUrl = upstream.baseUrl, priority = 0)) }

        val (code, body) = post(
            "/v1/responses",
            """{"model":"magpie-auto","stream":true,"input":"hello"}""",
        )
        assertEquals(200, code)
        val eventNames = sseEventNames(body)
        val payloads = sseDataObjects(body)
        assertEquals(
            "each Responses event must carry its type",
            payloads.map { it.getString("type") },
            eventNames,
        )
        assertTrue("response.created missing: $body", eventNames.contains("response.created"))
        assertTrue(eventNames.contains("response.output_item.added"))
        assertTrue(eventNames.contains("response.output_text.delta"))
        assertTrue(eventNames.contains("response.completed"))
        val deltas = payloads.filter { it.optString("type") == "response.output_text.delta" }
        assertEquals(listOf("Hel", "lo"), deltas.map { it.getString("delta") })
        val completed = payloads.last { it.optString("type") == "response.completed" }
        val response = completed.getJSONObject("response")
        assertEquals("completed", response.getString("status"))
        assertEquals("magpie-auto", response.getString("model"))
        val content = response.getJSONArray("output").getJSONObject(0)
            .getJSONArray("content").getJSONObject(0)
        assertEquals("output_text", content.getString("type"))
        assertEquals("Hello", content.getString("text"))
        assertFalse("Responses stream should not emit [DONE]", body.contains("[DONE]"))
    }

    @Test
    fun geminiGenerateContentWithOpenAiUpstreamTranslatesRequestAndResponse() {
        val upstream = FakeUpstream {
            FakeResponse(
                status = 200,
                contentType = JSON_CONTENT_TYPE,
                chunks = listOf(CHAT_COMPLETION_BODY),
            )
        }
        upstreams += upstream
        startGateway { model ->
            if (model == "magpie-auto") {
                listOf(node(id = "openai", baseUrl = upstream.baseUrl, priority = 0))
            } else {
                emptyList()
            }
        }

        val (code, body) = post(
            "/v1beta/models/magpie%2Dauto:generateContent",
            """{"contents":[{"role":"user","parts":[{"text":"hello"}]}],"generationConfig":{"maxOutputTokens":64}}""",
        )
        assertEquals(200, code)
        val json = JSONObject(body)
        val candidate = json.getJSONArray("candidates").getJSONObject(0)
        assertEquals("STOP", candidate.getString("finishReason"))
        val part = candidate.getJSONObject("content").getJSONArray("parts").getJSONObject(0)
        assertEquals("hello from backup", part.getString("text"))
        assertEquals("magpie-auto", json.getString("modelVersion"))

        val sent = upstream.requests.single()
        assertEquals("/v1/chat/completions", sent.path)
        val sentBody = JSONObject(sent.body)
        assertEquals("upstream-model", sentBody.getString("model"))
        assertEquals(64, sentBody.getInt("max_tokens"))
        val messages = sentBody.getJSONArray("messages")
        assertEquals("hello", messages.getJSONObject(0).getString("content"))
    }

    @Test
    fun geminiUpstreamNodeUsesGeminiEndpointAndPassesThrough() {
        val geminiResponse = """{"candidates":[{"content":{"role":"model","parts":[{"text":"from real gemini"}]},"finishReason":"STOP","index":0}],"usageMetadata":{"promptTokenCount":2,"candidatesTokenCount":3,"totalTokenCount":5},"modelVersion":"upstream-model"}"""
        val upstream = FakeUpstream(basePath = "/v1beta") {
            FakeResponse(
                status = 200,
                contentType = JSON_CONTENT_TYPE,
                chunks = listOf(geminiResponse),
            )
        }
        upstreams += upstream
        val geminiNode = GatewayUpstreamNode(
            id = "gemini",
            name = "node-gemini",
            baseUrl = upstream.baseUrl,
            apiKey = "gemini-key",
            modelId = "upstream-model",
            protocol = "gemini",
            enabled = true,
            priority = 0,
        )
        startGateway { listOf(geminiNode) }

        val (code, body) = post(
            "/v1beta/models/magpie-auto:generateContent",
            """{"contents":[{"role":"user","parts":[{"text":"hi"}]}]}""",
        )
        assertEquals(200, code)
        assertTrue("gemini upstream response should pass through: $body", body.contains("from real gemini"))
        val sent = upstream.requests.single()
        assertEquals("/v1beta/models/upstream-model:generateContent", sent.path)
        assertEquals("gemini-key", sent.headers["x-goog-api-key"])
        val sentBody = JSONObject(sent.body)
        assertEquals("user", sentBody.getJSONArray("contents").getJSONObject(0).getString("role"))
    }

    @Test
    fun geminiStreamGenerateContentWithOpenAiUpstreamEmitsGeminiSse() {
        val upstream = FakeUpstream {
            FakeResponse(
                status = 200,
                contentType = "text/event-stream",
                chunks = listOf(
                    """data: {"id":"chatcmpl-g1","object":"chat.completion.chunk","model":"upstream-model","choices":[{"index":0,"delta":{"role":"assistant","content":"Hel"},"finish_reason":null}]}""" + "\n\n",
                    """data: {"id":"chatcmpl-g1","object":"chat.completion.chunk","model":"upstream-model","choices":[{"index":0,"delta":{"content":"lo"},"finish_reason":"stop"}],"usage":{"prompt_tokens":1,"completion_tokens":1,"total_tokens":2}}""" + "\n\n" +
                        "data: [DONE]\n\n",
                ),
            )
        }
        upstreams += upstream
        startGateway { listOf(node(id = "openai", baseUrl = upstream.baseUrl, priority = 0)) }

        val (code, body) = post(
            "/v1beta/models/magpie-auto:streamGenerateContent?alt=sse",
            """{"contents":[{"role":"user","parts":[{"text":"hello"}]}]}""",
        )
        assertEquals(200, code)
        assertFalse("Gemini SSE must not contain [DONE]", body.contains("[DONE]"))
        val payloads = sseDataObjects(body)
        val texts = payloads.flatMap { event ->
            val candidates = event.optJSONArray("candidates") ?: return@flatMap emptyList()
            (0 until candidates.length()).flatMap { index ->
                val parts = candidates.getJSONObject(index).optJSONObject("content")
                    ?.optJSONArray("parts") ?: return@flatMap emptyList()
                (0 until parts.length()).mapNotNull { partIndex ->
                    parts.getJSONObject(partIndex).optString("text").takeIf { it.isNotEmpty() }
                }
            }
        }
        assertEquals(listOf("Hel", "lo"), texts)
        val last = payloads.last()
        val candidate = last.getJSONArray("candidates").getJSONObject(0)
        assertEquals("STOP", candidate.getString("finishReason"))
        assertEquals("magpie-auto", last.getString("modelVersion"))

        val sent = upstream.requests.single()
        assertEquals("/v1/chat/completions", sent.path)
        assertTrue(JSONObject(sent.body).getBoolean("stream"))
    }

    private fun startGateway(
        workBuddySessionProvider: ((String) -> WorkBuddySession?)? = null,
        onWorkBuddyRefresh: ((WorkBuddySession) -> WorkBuddySession?)? = null,
        candidates: (String) -> List<GatewayUpstreamNode>,
    ): LocalGatewayServer {
        val gateway = LocalGatewayServer(
            bindAddress = "127.0.0.1",
            port = 0,
            candidateProvider = candidates,
            virtualModelsProvider = { listOf("magpie-auto", "magpie-fast") },
            onNodeResult = { _, _ -> },
            onRequestLog = { log ->
                logs += log
                if (log.isFailover) failoverLog.countDown()
            },
            httpClient = httpClient,
            workBuddySessionProvider = workBuddySessionProvider,
            onWorkBuddyRefresh = onWorkBuddyRefresh,
        )
        server = gateway
        val port = gateway.start()
        baseUrl = "http://127.0.0.1:$port"
        return gateway
    }

    private fun get(path: String): Pair<Int, String> {
        val request = Request.Builder().url("$baseUrl$path").get().build()
        return httpClient.newCall(request).execute().use { response ->
            response.code to response.body?.string().orEmpty()
        }
    }

    private fun post(path: String, body: String): Pair<Int, String> {
        val request = Request.Builder()
            .url("$baseUrl$path")
            .post(body.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        return httpClient.newCall(request).execute().use { response ->
            response.code to response.body?.string().orEmpty()
        }
    }

    private fun sseEventNames(body: String): List<String> =
        body.lineSequence()
            .filter { it.startsWith("event:") }
            .map { it.removePrefix("event:").trim() }
            .toList()

    private fun sseDataObjects(body: String): List<JSONObject> =
        body.lineSequence()
            .filter { it.startsWith("data:") }
            .mapNotNull { line ->
                val data = line.removePrefix("data:").trim()
                if (data.isEmpty() || data == "[DONE]") {
                    null
                } else {
                    runCatching { JSONObject(data) }.getOrNull()
                }
            }
            .toList()

    private fun readNextDataLine(source: BufferedSource): String {
        while (true) {
            val line = source.readUtf8Line() ?: throw AssertionError("stream ended before any data line")
            if (line.startsWith("data:")) return line
        }
    }

    private fun node(id: String, baseUrl: String, priority: Int): GatewayUpstreamNode = GatewayUpstreamNode(
        id = id,
        name = "node-$id",
        baseUrl = baseUrl,
        apiKey = "sk-test-$id",
        modelId = "upstream-model",
        protocol = "openai",
        enabled = true,
        priority = priority,
    )

    /** 让上游暂停在第一块 SSE 之后，直到测试真的读到第一块才继续。 */
    private class StreamGate {
        private val released = CountDownLatch(1)

        @Volatile
        var timedOut: Boolean = false
            private set

        fun await() {
            try {
                if (!released.await(3, TimeUnit.SECONDS)) timedOut = true
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                timedOut = true
            }
        }

        fun release() {
            released.countDown()
        }
    }

    private class FakeRequest(
        val method: String,
        val path: String,
        val body: String,
        val headers: Map<String, String> = emptyMap(),
    )

    private class FakeResponse(
        val status: Int,
        val contentType: String,
        val chunks: List<String>,
        val gateAfterFirstChunk: StreamGate? = null,
    )

    /**
     * 单线程最小 HTTP 上游：处理一次请求/连接即可，足够覆盖网关的失败转移与流式读取。
     * 普通响应带 Content-Length；多块响应故意不写 Content-Length，以 `Connection: close`
     * 分界，验证网关确实按字节流透传而不是等整个 body 到齐。
     */
    private class FakeUpstream(
        private val basePath: String = "/v1",
        private val responder: (FakeRequest) -> FakeResponse,
    ) : Closeable {
        private val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        private val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "fake-gateway-upstream-${serverSocket.localPort}").apply { isDaemon = true }
        }

        @Volatile
        private var activeSocket: Socket? = null

        val baseUrl: String = "http://127.0.0.1:${serverSocket.localPort}$basePath"
        val requests: MutableList<FakeRequest> = CopyOnWriteArrayList()

        init {
            executor.execute {
                while (running.get()) {
                    val socket = try {
                        serverSocket.accept()
                    } catch (_: IOException) {
                        break
                    }
                    activeSocket = socket
                    socket.use { handle(it) }
                    activeSocket = null
                }
            }
        }

        override fun close() {
            running.set(false)
            runCatching { serverSocket.close() }
            runCatching { activeSocket?.close() }
            executor.shutdownNow()
        }

        private fun handle(socket: Socket) {
            socket.soTimeout = 10_000
            val input = socket.getInputStream().bufferedReader(Charsets.UTF_8)
            val requestLine = input.readLine() ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) return

            var contentLength = 0
            val headers = linkedMapOf<String, String>()
            while (true) {
                val line = input.readLine() ?: return
                if (line.isEmpty()) break
                val name = line.substringBefore(':').trim()
                val value = line.substringAfter(':').trim()
                headers[name.lowercase(Locale.ROOT)] = value
                if (name.equals("Content-Length", ignoreCase = true)) {
                    contentLength = value.toIntOrNull() ?: 0
                }
            }
            val body = StringBuilder(contentLength)
            var remaining = contentLength
            while (remaining > 0) {
                val buffer = CharArray(minOf(remaining, 4096))
                val read = input.read(buffer)
                if (read < 0) break
                body.append(buffer, 0, read)
                remaining -= read
            }

            val fakeRequest = FakeRequest(parts[0], parts[1], body.toString(), headers)
            requests += fakeRequest
            writeResponse(socket.getOutputStream(), responder(fakeRequest))
        }

        private fun writeResponse(rawOutput: OutputStream, response: FakeResponse) {
            val output = BufferedOutputStream(rawOutput)
            val head = buildString {
                append("HTTP/1.1 ").append(response.status).append(' ').append(reason(response.status)).append("\r\n")
                append("Content-Type: ").append(response.contentType).append("\r\n")
                append("Cache-Control: no-cache\r\n")
                append("Connection: close\r\n")
                if (response.chunks.size == 1) {
                    append("Content-Length: ")
                        .append(response.chunks.single().toByteArray(Charsets.UTF_8).size)
                        .append("\r\n")
                }
                append("\r\n")
            }
            output.write(head.toByteArray(Charsets.US_ASCII))
            output.flush()

            response.chunks.forEachIndexed { index, chunk ->
                output.write(chunk.toByteArray(Charsets.UTF_8))
                output.flush()
                if (index == 0) response.gateAfterFirstChunk?.await()
            }
        }

        private fun reason(status: Int): String = when (status) {
            200 -> "OK"
            429 -> "Too Many Requests"
            else -> "Error"
        }
    }

    private companion object {
        val JSON_MEDIA_TYPE = "application/json".toMediaType()
        const val JSON_CONTENT_TYPE = "application/json"
        const val CHAT_REQUEST =
            """{"model":"magpie-auto","messages":[{"role":"user","content":"hello"}]}"""
        const val STREAM_REQUEST =
            """{"model":"magpie-auto","stream":true,"messages":[{"role":"user","content":"hello"}]}"""
        val CHAT_COMPLETION_BODY =
            """{"id":"chatcmpl-upstream-2","object":"chat.completion","model":"upstream-model",""" +
                """"choices":[{"index":0,"message":{"role":"assistant","content":"hello from backup"},""" +
                """"finish_reason":"stop"}],"usage":{"prompt_tokens":1,"completion_tokens":1,"total_tokens":2}}"""
    }
}
