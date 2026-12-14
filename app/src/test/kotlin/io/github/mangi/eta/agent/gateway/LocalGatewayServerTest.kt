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
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    @Test
    fun codexOAuthNodeInjectsBearerAccountIdOriginatorAndOpenAiBetaHeaders() {
        val accountId = "acct-codex-123"
        val token = fakeJwt(accountId = accountId)
        val upstream = FakeUpstream {
            FakeResponse(
                status = 200,
                contentType = JSON_CONTENT_TYPE,
                chunks = listOf(CHAT_COMPLETION_BODY),
            )
        }
        upstreams += upstream
        val calls = CopyOnWriteArrayList<Triple<String, String, String?>>()
        val codexNode = GatewayUpstreamNode(
            id = "codex",
            name = "node-codex",
            baseUrl = upstream.baseUrl,
            apiKey = "provider-codex",
            modelId = "gpt-5-codex",
            protocol = "openai",
            authMode = "openai_chatgpt",
        )
        startGateway(
            oauthTokenProvider = { providerId, authMode, rejectedToken ->
                calls += Triple(providerId, authMode, rejectedToken)
                token
            },
        ) { listOf(codexNode) }

        val (code, body) = post("/v1/chat/completions", CHAT_REQUEST)
        assertEquals(200, code)
        assertTrue("gateway should return upstream body: $body", body.contains("hello from backup"))

        val sent = upstream.requests.single()
        assertEquals("/v1/chat/completions", sent.path)
        assertEquals("Bearer $token", sent.headers["authorization"])
        assertEquals(accountId, sent.headers["chatgpt-account-id"])
        assertEquals("eta", sent.headers["originator"])
        assertEquals("responses=experimental", sent.headers["openai-beta"])
        assertEquals("gpt-5-codex", JSONObject(sent.body).getString("model"))
        assertEquals(listOf(Triple("provider-codex", "openai_chatgpt", null)), calls)
    }

    @Test
    fun codexBackendBaseUrlSendsResponsesRequestWithConvertedBody() {
        val token = fakeJwt(accountId = "acct-responses")
        val upstream = FakeUpstream(basePath = "/backend-api/codex") {
            FakeResponse(
                status = 200,
                contentType = JSON_CONTENT_TYPE,
                chunks = listOf(CHAT_COMPLETION_BODY),
            )
        }
        upstreams += upstream
        val codexNode = GatewayUpstreamNode(
            id = "codex-responses",
            name = "node-codex",
            baseUrl = upstream.baseUrl,
            apiKey = "provider-codex",
            modelId = "gpt-5-codex",
            protocol = "openai",
            authMode = "openai_chatgpt",
        )
        startGateway(oauthTokenProvider = { _, _, _ -> token }) { listOf(codexNode) }

        val (code, body) = post("/v1/chat/completions", CHAT_REQUEST)
        assertEquals(200, code)
        assertTrue("gateway should return upstream body: $body", body.contains("hello from backup"))

        val sent = upstream.requests.single()
        assertEquals("/backend-api/codex/responses", sent.path)
        assertEquals("Bearer $token", sent.headers["authorization"])
        assertEquals("acct-responses", sent.headers["chatgpt-account-id"])
        assertEquals("eta", sent.headers["originator"])
        assertEquals("responses=experimental", sent.headers["openai-beta"])
        val sentBody = JSONObject(sent.body)
        assertEquals("gpt-5-codex", sentBody.getString("model"))
        assertTrue("Responses body must contain input: $sentBody", sentBody.has("input"))
        assertFalse("Responses body must not contain chat messages: $sentBody", sentBody.has("messages"))
        assertEquals(false, sentBody.getBoolean("store"))
    }

    @Test
    fun grokOAuthNodeInjectsXaiTokenAuthClientVersionAndModelOverrideHeaders() {
        val token = "grok-access-token-1"
        val upstream = FakeUpstream {
            FakeResponse(
                status = 200,
                contentType = JSON_CONTENT_TYPE,
                chunks = listOf(CHAT_COMPLETION_BODY),
            )
        }
        upstreams += upstream
        val calls = CopyOnWriteArrayList<Triple<String, String, String?>>()
        val grokNode = GatewayUpstreamNode(
            id = "grok",
            name = "node-grok",
            baseUrl = upstream.baseUrl,
            apiKey = "provider-grok",
            modelId = "grok-4",
            protocol = "openai",
            authMode = "xai_grok",
        )
        startGateway(
            oauthTokenProvider = { providerId, authMode, rejectedToken ->
                calls += Triple(providerId, authMode, rejectedToken)
                token
            },
        ) { listOf(grokNode) }

        val (code, body) = post("/v1/chat/completions", CHAT_REQUEST)
        assertEquals(200, code)
        assertTrue("gateway should return upstream body: $body", body.contains("hello from backup"))

        val sent = upstream.requests.single()
        assertEquals("/v1/chat/completions", sent.path)
        assertEquals("Bearer $token", sent.headers["authorization"])
        assertEquals("xai-grok-cli", sent.headers["x-xai-token-auth"])
        assertEquals("1.0.77", sent.headers["x-grok-client-version"])
        assertEquals("grok-4", sent.headers["x-grok-model-override"])
        assertEquals("grok-4", JSONObject(sent.body).getString("model"))
        assertEquals(listOf(Triple("provider-grok", "xai_grok", null)), calls)
    }

    @Test
    fun oauthNodeOn401RefreshesWithRejectedTokenAndRetriesOnce() {
        val oldToken = fakeJwt(accountId = "acct-old")
        val newToken = fakeJwt(accountId = "acct-new")
        val upstream = FakeUpstream { request ->
            if (request.headers["authorization"] == "Bearer $oldToken") {
                FakeResponse(
                    status = 401,
                    contentType = JSON_CONTENT_TYPE,
                    chunks = listOf("""{"error":{"message":"token expired"}}"""),
                )
            } else {
                FakeResponse(
                    status = 200,
                    contentType = JSON_CONTENT_TYPE,
                    chunks = listOf(CHAT_COMPLETION_BODY),
                )
            }
        }
        upstreams += upstream
        val rejectedTokens = CopyOnWriteArrayList<String?>()
        val codexNode = GatewayUpstreamNode(
            id = "codex-auth",
            name = "node-codex",
            baseUrl = upstream.baseUrl,
            apiKey = "provider-codex",
            modelId = "upstream-model",
            protocol = "openai",
            authMode = "openai_chatgpt",
        )
        startGateway(
            oauthTokenProvider = { _, _, rejectedToken ->
                rejectedTokens += rejectedToken
                if (rejectedToken == null) oldToken else newToken
            },
        ) { listOf(codexNode) }

        val (code, body) = post("/v1/chat/completions", CHAT_REQUEST)
        assertEquals(200, code)
        assertTrue("retry should succeed: $body", body.contains("hello from backup"))

        assertEquals(2, upstream.requests.size)
        assertEquals("Bearer $oldToken", upstream.requests[0].headers["authorization"])
        assertEquals("acct-old", upstream.requests[0].headers["chatgpt-account-id"])
        assertEquals("Bearer $newToken", upstream.requests[1].headers["authorization"])
        assertEquals("acct-new", upstream.requests[1].headers["chatgpt-account-id"])
        assertEquals(listOf(null, oldToken), rejectedTokens.toList())
    }

    @Test
    fun oauthNode401RetryIsBoundedToOnceThenFailsOver() {
        val token = "grok-token"
        val primary = FakeUpstream {
            FakeResponse(
                status = 401,
                contentType = JSON_CONTENT_TYPE,
                chunks = listOf("""{"error":{"message":"unauthorized"}}"""),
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
        var providerCalls = 0
        val grokNode = GatewayUpstreamNode(
            id = "grok-401",
            name = "node-grok",
            baseUrl = primary.baseUrl,
            apiKey = "provider-grok",
            modelId = "upstream-model",
            protocol = "openai",
            authMode = "xai_grok",
        )
        startGateway(
            oauthTokenProvider = { _, _, rejectedToken ->
                providerCalls += 1
                if (rejectedToken == null) token else "$token-refreshed"
            },
        ) {
            listOf(
                grokNode,
                node(id = "backup", baseUrl = secondary.baseUrl, priority = 1),
            )
        }

        val (code, body) = post("/v1/chat/completions", CHAT_REQUEST)
        assertEquals(200, code)
        assertTrue("failover backup body expected: $body", body.contains("hello from backup"))
        assertEquals("OAuth node should retry exactly once after 401", 2, primary.requests.size)
        assertEquals(1, secondary.requests.size)
        assertEquals(2, providerCalls)
    }

    @Test
    fun upstreamQuotaHeadersAreExtractedAndReportedToCallback() {
        val upstream = FakeUpstream {
            FakeResponse(
                status = 200,
                contentType = JSON_CONTENT_TYPE,
                chunks = listOf(CHAT_COMPLETION_BODY),
                headers = mapOf(
                    "x-ratelimit-remaining-requests" to "9",
                    "x-ratelimit-remaining-tokens" to "1234",
                    "x-ratelimit-reset-requests" to "1s",
                    "x-ratelimit-reset-tokens" to "6m0s",
                    "retry-after" to "3",
                    "x-other-header" to "ignored",
                ),
            )
        }
        upstreams += upstream
        val observations = CopyOnWriteArrayList<Pair<String, Map<String, String>>>()
        startGateway(
            onQuotaObserved = { nodeId, headers -> observations += nodeId to headers },
        ) { listOf(node(id = "quota-node", baseUrl = upstream.baseUrl, priority = 0)) }

        val (code, _) = post("/v1/chat/completions", CHAT_REQUEST)
        assertEquals(200, code)

        val (nodeId, headers) = observations.single()
        assertEquals("quota-node", nodeId)
        assertEquals("9", headers["x-ratelimit-remaining-requests"])
        assertEquals("1234", headers["x-ratelimit-remaining-tokens"])
        assertEquals("1s", headers["x-ratelimit-reset-requests"])
        assertEquals("6m0s", headers["x-ratelimit-reset-tokens"])
        assertEquals("3", headers["retry-after"])
        assertFalse("non-quota headers should be filtered out", headers.containsKey("x-other-header"))
    }

    @Test
    fun quotaTrackerParsesQuotaHeadersAndTracksDepletionWindow() {
        LocalGatewayQuotaTracker.clear()
        try {
            val now = 1_000_000L
            val state = LocalGatewayQuotaTracker.observe(
                nodeId = "quota-node",
                headers = mapOf(
                    "x-ratelimit-remaining-requests" to "0",
                    "x-ratelimit-remaining-tokens" to "500",
                    "x-ratelimit-limit-requests" to "60",
                    "x-ratelimit-limit-tokens" to "10000",
                    "x-ratelimit-reset-requests" to "1s",
                    "x-ratelimit-reset-tokens" to "6m0s",
                    "retry-after" to "3",
                ),
                nowMs = now,
            )!!
            assertEquals(0L, state.remainingRequests)
            assertEquals(500L, state.remainingTokens)
            assertEquals(60L, state.limitRequests)
            assertEquals(10_000L, state.limitTokens)
            assertEquals(now + 1_000L, state.resetRequestsAtMs)
            assertEquals(now + 360_000L, state.resetTokensAtMs)
            assertEquals(now + 3_000L, state.retryAfterAtMs)
            assertTrue(LocalGatewayQuotaTracker.isDepleted("quota-node", now + 1_500L))
            assertEquals(3_000L, LocalGatewayQuotaTracker.snapshot("quota-node")!!.cooldownRemainingMs(now))
            assertEquals(1_500L, LocalGatewayQuotaTracker.cooldownRemainingMs("quota-node", now + 1_500L))

            val recovered = LocalGatewayQuotaTracker.observe(
                nodeId = "quota-node",
                headers = mapOf(
                    "x-ratelimit-remaining-requests" to "59",
                    "x-ratelimit-remaining-tokens" to "9000",
                    "x-ratelimit-reset-requests" to "1m",
                    "x-ratelimit-reset-tokens" to "6m0s",
                ),
                nowMs = now + 3_500L,
            )!!
            assertEquals(59L, recovered.remainingRequests)
            assertEquals(null, recovered.retryAfterAtMs)
            assertFalse(LocalGatewayQuotaTracker.isDepleted("quota-node", now + 3_500L))
        } finally {
            LocalGatewayQuotaTracker.clear()
        }
    }

    @Test
    fun routeGroupParameterOverridesAreAppliedToUpstreamRequest() {
        val upstream = FakeUpstream {
            FakeResponse(
                status = 200,
                contentType = JSON_CONTENT_TYPE,
                chunks = listOf(CHAT_COMPLETION_BODY),
            )
        }
        upstreams += upstream
        startGateway(
            routeGroupProvider = { model ->
                if (model == "magpie-auto") {
                    GatewayRouteGroup(
                        virtualModel = "magpie-auto",
                        overrideTemperature = 0.2,
                        overrideMaxTokens = 4096,
                        overrideReasoningEffort = "high",
                    )
                } else {
                    null
                }
            },
        ) { listOf(node(id = "openai", baseUrl = upstream.baseUrl, priority = 0)) }

        val (code, _) = post(
            "/v1/chat/completions",
            """{"model":"magpie-auto","temperature":0.9,"max_tokens":100,"max_completion_tokens":100,"messages":[{"role":"user","content":"hello"}]}""",
        )
        assertEquals(200, code)

        val sentBody = JSONObject(upstream.requests.single().body)
        assertEquals(0.2, sentBody.getDouble("temperature"), 1e-9)
        assertEquals(4096, sentBody.getInt("max_tokens"))
        assertFalse(
            "max_completion_tokens should be removed when max_tokens is overridden: $sentBody",
            sentBody.has("max_completion_tokens"),
        )
        assertEquals("high", sentBody.getString("reasoning_effort"))
    }

    @Test
    fun tryAcquireNodeRejectionSkipsNodeAndFailsOverToNext() {
        val primary = FakeUpstream {
            FakeResponse(
                status = 200,
                contentType = JSON_CONTENT_TYPE,
                chunks = listOf(CHAT_COMPLETION_BODY),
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
        val released = CopyOnWriteArrayList<String>()
        startGateway(
            tryAcquireNode = { node -> node.id != "primary" },
            releaseNode = { nodeId -> released += nodeId },
        ) {
            listOf(
                node(id = "primary", baseUrl = primary.baseUrl, priority = 0),
                node(id = "secondary", baseUrl = secondary.baseUrl, priority = 1),
            )
        }

        val (code, body) = post("/v1/chat/completions", CHAT_REQUEST)
        assertEquals(200, code)
        assertTrue("secondary upstream response expected: $body", body.contains("hello from backup"))
        assertEquals("rejected node must not be called", 0, primary.requests.size)
        assertEquals(1, secondary.requests.size)
        assertFalse("rejected node must not be released", released.contains("primary"))
        assertTrue("attempted node must be released: $released", released.contains("secondary"))
    }

    @Test
    fun allNodesRejectedByTryAcquireNodeReturn429Json() {
        val upstream = FakeUpstream {
            FakeResponse(
                status = 200,
                contentType = JSON_CONTENT_TYPE,
                chunks = listOf(CHAT_COMPLETION_BODY),
            )
        }
        upstreams += upstream
        val released = CopyOnWriteArrayList<String>()
        startGateway(
            tryAcquireNode = { false },
            releaseNode = { nodeId -> released += nodeId },
        ) { listOf(node(id = "limited", baseUrl = upstream.baseUrl, priority = 0)) }

        val (code, body) = post("/v1/chat/completions", CHAT_REQUEST)
        assertEquals(429, code)
        assertTrue("429 body should be a JSON error: $body", body.contains("\"error\""))
        assertTrue("error message should mention rate limit: $body", body.contains("rate limited"))
        assertEquals("no upstream should be called when all nodes are rejected", 0, upstream.requests.size)
        assertTrue("rejected node must not be released: $released", released.isEmpty())
    }

    @Test
    fun releaseNodeIsInvokedAfterStreamingRequestCompletes() {
        val upstream = FakeUpstream {
            FakeResponse(
                status = 200,
                contentType = "text/event-stream",
                chunks = listOf(
                    """data: {"id":"chunk-1","object":"chat.completion.chunk",""" +
                        """"choices":[{"index":0,"delta":{"content":"Hel"}}]}""" + "\n\n",
                    """data: {"id":"chunk-2","object":"chat.completion.chunk",""" +
                        """"choices":[{"index":0,"delta":{"content":"lo"}}]}""" + "\n\n" +
                        "data: [DONE]\n\n",
                ),
            )
        }
        upstreams += upstream
        val released = CountDownLatch(1)
        val releasedNodes = CopyOnWriteArrayList<String>()
        startGateway(
            tryAcquireNode = { true },
            releaseNode = { nodeId ->
                releasedNodes += nodeId
                released.countDown()
            },
        ) { listOf(node(id = "stream", baseUrl = upstream.baseUrl, priority = 0)) }

        val (code, body) = post("/v1/chat/completions", STREAM_REQUEST)
        assertEquals(200, code)
        assertTrue(body.contains("chunk-2"))
        assertTrue("releaseNode must be called after stream ends", released.await(2, TimeUnit.SECONDS))
        assertEquals(listOf("stream"), releasedNodes.toList())
    }

    @Test
    fun releaseNodeIsInvokedForBothFailedAndSuccessfulNodes() {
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
        val released = CopyOnWriteArrayList<String>()
        startGateway(
            tryAcquireNode = { true },
            releaseNode = { nodeId -> released += nodeId },
        ) {
            listOf(
                node(id = "primary", baseUrl = primary.baseUrl, priority = 0),
                node(id = "secondary", baseUrl = secondary.baseUrl, priority = 1),
            )
        }

        val (code, _) = post("/v1/chat/completions", CHAT_REQUEST)
        assertEquals(200, code)
        assertEquals(1, primary.requests.size)
        assertEquals(1, secondary.requests.size)
        assertEquals(listOf("primary", "secondary"), released.toList())
    }

    @Test
    fun inboundApiKeyRequiresAuthExceptPlainHealth() {
        val upstream = FakeUpstream {
            FakeResponse(
                status = 200,
                contentType = JSON_CONTENT_TYPE,
                chunks = listOf(CHAT_COMPLETION_BODY),
            )
        }
        upstreams += upstream
        val upstreamNode = node(id = "openai", baseUrl = upstream.baseUrl, priority = 0)
        startGateway(
            inboundApiKeyProvider = { "gateway-secret" },
            allNodesProvider = { listOf(upstreamNode) },
        ) { listOf(upstreamNode) }

        val (healthCode, _) = get("/health")
        assertEquals("plain /health must stay unauthenticated", 200, healthCode)

        val (probeNoAuthCode, probeNoAuthBody) = get("/health?probe=1")
        assertEquals(401, probeNoAuthCode)
        assertTrue("401 body should be JSON error: $probeNoAuthBody", JSONObject(probeNoAuthBody).has("error"))

        val (modelsNoAuthCode, modelsNoAuthBody) = get("/v1/models")
        assertEquals(401, modelsNoAuthCode)
        assertTrue("401 body should be JSON error: $modelsNoAuthBody", JSONObject(modelsNoAuthBody).has("error"))

        val (chatNoAuthCode, _) = post("/v1/chat/completions", CHAT_REQUEST)
        assertEquals(401, chatNoAuthCode)
        assertEquals("unauthorized request must not hit upstream", 0, upstream.requests.size)

        assertEquals(
            401,
            request("GET", "/v1/models", headers = mapOf("Authorization" to "Bearer wrong-key")).first,
        )
        assertEquals(
            200,
            request("GET", "/v1/models", headers = mapOf("Authorization" to "Bearer gateway-secret")).first,
        )
        assertEquals(
            200,
            request("GET", "/v1/models", headers = mapOf("x-api-key" to "gateway-secret")).first,
        )
        assertEquals(
            200,
            request("GET", "/v1/models", headers = mapOf("x-goog-api-key" to "gateway-secret")).first,
        )
        assertEquals(
            200,
            request("GET", "/health?probe=1", headers = mapOf("x-api-key" to "gateway-secret")).first,
        )
    }

    @Test
    fun probeEndpointsCheckEnabledNodesAndSupportNodeFilter() {
        val primary = FakeUpstream {
            FakeResponse(status = 200, contentType = JSON_CONTENT_TYPE, chunks = listOf("""{"data":[]}"""))
        }
        val secondary = FakeUpstream {
            FakeResponse(status = 500, contentType = JSON_CONTENT_TYPE, chunks = listOf("""{"error":"broken"}"""))
        }
        val disabledUpstream = FakeUpstream {
            FakeResponse(status = 200, contentType = JSON_CONTENT_TYPE, chunks = listOf("""{"data":[]}"""))
        }
        upstreams += primary
        upstreams += secondary
        upstreams += disabledUpstream
        val primaryNode = node(id = "primary", baseUrl = primary.baseUrl, priority = 0)
        val secondaryNode = node(id = "secondary", baseUrl = secondary.baseUrl, priority = 1)
        val disabledNode = node(id = "disabled", baseUrl = disabledUpstream.baseUrl, priority = 2)
            .copy(enabled = false)
        startGateway(
            allNodesProvider = { listOf(primaryNode, secondaryNode, disabledNode) },
        ) { listOf(primaryNode, secondaryNode) }

        val (probeOneCode, probeOneBody) = post("/v1/gateway/probe", """{"nodeId":"primary"}""")
        assertEquals(200, probeOneCode)
        val one = JSONArray(probeOneBody)
        assertEquals(1, one.length())
        val primaryResult = one.getJSONObject(0)
        assertEquals("primary", primaryResult.getString("nodeId"))
        assertTrue(primaryResult.getBoolean("ok"))
        assertEquals(200, primaryResult.getInt("statusCode"))
        val sentProbe = primary.requests.single()
        assertEquals("/v1/models", sentProbe.path)
        assertEquals("Bearer sk-test-primary", sentProbe.headers["authorization"])
        assertEquals(0, secondary.requests.size)
        assertEquals(0, disabledUpstream.requests.size)

        val (allCode, allBody) = get("/health?probe=1")
        assertEquals(200, allCode)
        val all = JSONArray(allBody)
        assertEquals("only enabled nodes should be probed", 2, all.length())
        val byId = (0 until all.length()).associate { index ->
            val item = all.getJSONObject(index)
            item.getString("nodeId") to item
        }
        assertTrue(byId.getValue("primary").getBoolean("ok"))
        assertFalse(byId.getValue("secondary").getBoolean("ok"))
        assertEquals(500, byId.getValue("secondary").getInt("statusCode"))
        assertEquals(0, disabledUpstream.requests.size)
    }

    @Test
    fun nonStreamUsageIsExtractedRecordedInLogAndReported() {
        val upstream = FakeUpstream {
            FakeResponse(
                status = 200,
                contentType = JSON_CONTENT_TYPE,
                chunks = listOf(CHAT_COMPLETION_BODY),
            )
        }
        upstreams += upstream
        val recorded = CopyOnWriteArrayList<Triple<String, Int, Int>>()
        startGateway(
            onUsageRecorded = { model, prompt, completion -> recorded += Triple(model, prompt, completion) },
        ) { listOf(node(id = "openai", baseUrl = upstream.baseUrl, priority = 0)) }

        val (code, _) = post("/v1/chat/completions", CHAT_REQUEST)
        assertEquals(200, code)
        val log = logs.single { it.path == "/v1/chat/completions" && it.statusCode == 200 }
        assertEquals(1, log.promptTokens)
        assertEquals(1, log.completionTokens)
        assertNull(log.requestSnippet)
        assertNull(log.responseSnippet)
        assertEquals(listOf(Triple("magpie-auto", 1, 1)), recorded.toList())
    }

    @Test
    fun streamingUsageFromLastChunkIsExtractedAndReported() {
        val upstream = FakeUpstream {
            FakeResponse(
                status = 200,
                contentType = "text/event-stream",
                chunks = listOf(
                    """data: {"id":"c1","object":"chat.completion.chunk","choices":[{"index":0,"delta":{"content":"Hi"}}]}""" + "\n\n",
                    """data: {"id":"c1","object":"chat.completion.chunk","choices":[{"index":0,"delta":{},"finish_reason":"stop"}],"usage":{"prompt_tokens":12,"completion_tokens":7,"total_tokens":19}}""" + "\n\n" +
                        "data: [DONE]\n\n",
                ),
            )
        }
        upstreams += upstream
        val recorded = CopyOnWriteArrayList<Triple<String, Int, Int>>()
        startGateway(
            onUsageRecorded = { model, prompt, completion -> recorded += Triple(model, prompt, completion) },
        ) { listOf(node(id = "stream", baseUrl = upstream.baseUrl, priority = 0)) }

        val (code, body) = post("/v1/chat/completions", STREAM_REQUEST)
        assertEquals(200, code)
        assertTrue("stream should relay final chunk: $body", body.contains("[DONE]"))
        val log = logs.single { it.path == "/v1/chat/completions" && it.statusCode == 200 }
        assertEquals(12, log.promptTokens)
        assertEquals(7, log.completionTokens)
        assertEquals(listOf(Triple("magpie-auto", 12, 7)), recorded.toList())
    }

    @Test
    fun usageIsExtractedForAnthropicAndGeminiCompatibleResponses() {
        val anthropicResponse =
            """{"id":"msg_1","type":"message","role":"assistant","content":[{"type":"text","text":"hi"}],"model":"upstream-model","stop_reason":"end_turn","usage":{"input_tokens":4,"output_tokens":6}}"""
        val geminiResponse =
            """{"candidates":[{"content":{"role":"model","parts":[{"text":"hi"}]},"finishReason":"STOP","index":0}],"usageMetadata":{"promptTokenCount":2,"candidatesTokenCount":3,"totalTokenCount":5},"modelVersion":"upstream-model"}"""
        val anthropic = FakeUpstream(basePath = "") {
            FakeResponse(status = 200, contentType = JSON_CONTENT_TYPE, chunks = listOf(anthropicResponse))
        }
        val gemini = FakeUpstream(basePath = "") {
            FakeResponse(status = 200, contentType = JSON_CONTENT_TYPE, chunks = listOf(geminiResponse))
        }
        upstreams += anthropic
        upstreams += gemini
        val anthropicNode = GatewayUpstreamNode(
            id = "anthropic",
            name = "node-anthropic",
            baseUrl = anthropic.baseUrl,
            apiKey = "anthropic-key",
            modelId = "upstream-model",
            protocol = "anthropic",
            enabled = true,
            priority = 0,
        )
        val geminiNode = GatewayUpstreamNode(
            id = "gemini",
            name = "node-gemini",
            baseUrl = gemini.baseUrl,
            apiKey = "gemini-key",
            modelId = "upstream-model",
            protocol = "gemini",
            enabled = true,
            priority = 0,
        )
        val recorded = CopyOnWriteArrayList<Triple<String, Int, Int>>()
        startGateway(
            onUsageRecorded = { model, prompt, completion -> recorded += Triple(model, prompt, completion) },
        ) { model -> if (model == "magpie-auto") listOf(anthropicNode) else listOf(geminiNode) }

        val (anthropicCode, _) = post(
            "/v1/messages",
            """{"model":"magpie-auto","max_tokens":32,"messages":[{"role":"user","content":"hi"}]}""",
        )
        assertEquals(200, anthropicCode)
        val (geminiCode, _) = post(
            "/v1beta/models/magpie-fast:generateContent",
            """{"contents":[{"role":"user","parts":[{"text":"hi"}]}]}""",
        )
        assertEquals(200, geminiCode)

        assertEquals(Triple("magpie-auto", 4, 6), recorded[0])
        assertEquals(Triple("magpie-fast", 2, 3), recorded[1])
        val anthropicLog = logs.single { it.path == "/v1/messages" && it.statusCode == 200 }
        assertEquals(4, anthropicLog.promptTokens)
        assertEquals(6, anthropicLog.completionTokens)
        val geminiLog = logs.single { it.path.contains(":generateContent") && it.statusCode == 200 }
        assertEquals(2, geminiLog.promptTokens)
        assertEquals(3, geminiLog.completionTokens)
    }

    @Test
    fun auditSnippetsRedactSecretsAndLimitLength() {
        val responseBody =
            """{"id":"chatcmpl-audit","object":"chat.completion","model":"upstream-model","choices":[{"index":0,"message":{"role":"assistant","content":"ok"},"finish_reason":"stop"}],"usage":{"prompt_tokens":3,"completion_tokens":4,"total_tokens":7},"apiKey":"response-api-secret","token":"response-token-secret"}"""
        val upstream = FakeUpstream {
            FakeResponse(status = 200, contentType = JSON_CONTENT_TYPE, chunks = listOf(responseBody))
        }
        upstreams += upstream
        startGateway(
            captureAuditBodyProvider = { true },
        ) { listOf(node(id = "openai", baseUrl = upstream.baseUrl, priority = 0)) }

        val longMessage = "x".repeat(2000)
        val requestBody =
            """{"model":"magpie-auto","apiKey":"request-api-secret","token":"request-token-secret","secret":"request-secret-value","messages":[{"role":"user","content":"$longMessage"}]}"""
        val (code, _) = post("/v1/chat/completions", requestBody)
        assertEquals(200, code)

        val log = logs.single { it.path == "/v1/chat/completions" && it.statusCode == 200 }
        val requestSnippet = log.requestSnippet
        val responseSnippet = log.responseSnippet
        assertNotNull(requestSnippet)
        assertNotNull(responseSnippet)
        assertTrue("request snippet must be capped: ${requestSnippet!!.length}", requestSnippet.length <= 1024)
        assertTrue("response snippet must be capped: ${responseSnippet!!.length}", responseSnippet.length <= 1024)
        assertFalse(requestSnippet.contains("request-api-secret"))
        assertFalse(requestSnippet.contains("request-token-secret"))
        assertFalse(requestSnippet.contains("request-secret-value"))
        assertTrue("sensitive request field should be masked: $requestSnippet", requestSnippet.contains("\"apiKey\":\"***\""))
        assertTrue("sensitive request field should be masked: $requestSnippet", requestSnippet.contains("\"token\":\"***\""))
        assertFalse(responseSnippet.contains("response-api-secret"))
        assertFalse(responseSnippet.contains("response-token-secret"))
        assertTrue("sensitive response field should be masked: $responseSnippet", responseSnippet.contains("\"apiKey\":\"***\""))
        assertEquals(3, log.promptTokens)
        assertEquals(4, log.completionTokens)
    }

    private fun fakeJwt(accountId: String): String {
        fun encode(value: String): String = java.util.Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(value.toByteArray(Charsets.UTF_8))
        val header = encode("""{"alg":"RS256","typ":"JWT"}""")
        val payload = encode(
            """{"https://api.openai.com/auth":{"chatgpt_account_id":"$accountId"}}""",
        )
        return "$header.$payload.signature"
    }

    private fun startGateway(
        workBuddySessionProvider: ((String) -> WorkBuddySession?)? = null,
        onWorkBuddyRefresh: ((WorkBuddySession) -> WorkBuddySession?)? = null,
        oauthTokenProvider: ((providerId: String, authMode: String, rejectedToken: String?) -> String?)? = null,
        onQuotaObserved: ((nodeId: String, headers: Map<String, String>) -> Unit)? = null,
        routeGroupProvider: ((virtualModel: String) -> GatewayRouteGroup?)? = null,
        tryAcquireNode: ((node: GatewayUpstreamNode) -> Boolean)? = null,
        releaseNode: ((nodeId: String) -> Unit)? = null,
        inboundApiKeyProvider: (() -> String)? = null,
        captureAuditBodyProvider: (() -> Boolean)? = null,
        allNodesProvider: (() -> List<GatewayUpstreamNode>)? = null,
        onUsageRecorded: ((model: String, promptTokens: Int, completionTokens: Int) -> Unit)? = null,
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
            oauthTokenProvider = oauthTokenProvider,
            onQuotaObserved = onQuotaObserved,
            routeGroupProvider = routeGroupProvider,
            tryAcquireNode = tryAcquireNode,
            releaseNode = releaseNode,
            inboundApiKeyProvider = inboundApiKeyProvider,
            captureAuditBodyProvider = captureAuditBodyProvider,
            allNodesProvider = allNodesProvider,
            onUsageRecorded = onUsageRecorded,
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

    private fun request(
        method: String,
        path: String,
        body: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): Pair<Int, String> {
        val builder = Request.Builder().url("$baseUrl$path")
        headers.forEach { (name, value) -> builder.header(name, value) }
        if (method.equals("GET", ignoreCase = true)) {
            builder.get()
        } else {
            builder.post((body ?: "").toRequestBody(JSON_MEDIA_TYPE))
        }
        return httpClient.newCall(builder.build()).execute().use { response ->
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
        val headers: Map<String, String> = emptyMap(),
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
                response.headers.forEach { (name, value) ->
                    append(name).append(": ").append(value).append("\r\n")
                }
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
            401 -> "Unauthorized"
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
