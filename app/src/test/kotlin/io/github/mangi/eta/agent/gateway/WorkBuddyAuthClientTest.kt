package io.github.mangi.eta.agent.gateway

import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.Closeable
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * [WorkBuddyAuthClient] 的端到端单测。
 *
 * 不引入 MockWebServer，直接用 JDK [ServerSocket] 起一个最小 HTTP/1.1 服务，
 * 按排队顺序返回 `auth/state` -> `auth/token`（先 11217 后成功）-> `login/account` ->
 * `/v3/config` -> `token/refresh` 的完整实测协议序列，并逐一校验请求头与响应解析。
 */
class WorkBuddyAuthClientTest {

    private val httpClient = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(3, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    private var fakeServer: FakeWorkBuddyServer? = null
    private var endpoint = ""

    @Before
    fun setUp() {
        endpoint = ""
    }

    @After
    fun tearDown() {
        fakeServer?.close()
        fakeServer = null
        httpClient.connectionPool.evictAll()
        httpClient.dispatcher.executorService.shutdownNow()
    }

    // ---------------------------------------------------------------- 完整登录 + 刷新流程

    @Test
    fun fullBrowserAuthFlowParsesAllFields() = runBlocking {
        val server = startFakeServer()
        // auth/state -> token（先挂起）-> token（成功）-> account -> config -> refresh
        server.enqueue(200, """{"code":0,"data":{"state":"st-123","authUrl":"https://login.example.com/auth?x=1"}}""")
        server.enqueue(200, """{"code":11217,"message":"pending"}""")
        server.enqueue(200, tokenSuccessBody(expiresAt = 4102444800000L, refreshExpiresAt = 4105036800000L))
        server.enqueue(200, """{"code":0,"data":{"uid":"u1","nickname":"Nick","type":"enterprise","enterpriseId":"e1"}}""")
        server.enqueue(200, """{"code":0,"data":{"agents":[{"name":"web","models":["web-model"]},{"name":"cli","models":["m1","m2"]}]}}""")
        server.enqueue(200, """{"code":0,"data":{"accessToken":"at2","refreshToken":"rt2","expiresAt":4202444800000,"refreshExpiresAt":4205036800000}}""")

        val pending = WorkBuddyAuthClient.startBrowserAuth(WorkBuddySite.CN, endpoint, httpClient)
        assertEquals("st-123", pending.state)
        // authUrl 追加了 version 与 32 位 hex 的 loginSessionId
        assertTrue(pending.authUrl.startsWith("https://login.example.com/auth?x=1&"))
        assertTrue(pending.authUrl.contains("version=5.12.3"))
        val loginSessionId = pending.authUrl.substringAfter("loginSessionId=")
        assertEquals(32, loginSessionId.length)
        assertTrue(loginSessionId.all { it in "0123456789abcdef" })
        assertEquals(pending.loginSessionId, loginSessionId)

        val session = WorkBuddyAuthClient.pollAuthResult(
            pending, endpoint, timeoutMs = 10_000L, pollIntervalMs = 10L, httpClient = httpClient,
        )
        assertEquals("workbuddy:u1", session.id)
        assertEquals("workbuddy", session.siteId)
        assertEquals("u1", session.uid)
        assertEquals("Nick", session.nickname)
        assertEquals("enterprise", session.accountType)
        assertEquals("copilot.tencent.com", session.domain)
        assertEquals("e1", session.enterpriseId)
        assertEquals("at1", session.accessToken)
        assertEquals("rt1", session.refreshToken)
        assertEquals(4102444800000L, session.expiresAtMs)
        assertEquals(4105036800000L, session.refreshExpiresAtMs)
        assertEquals(listOf("m1", "m2"), session.models)
        assertTrue(session.updatedAtMs > 0)

        // 请求头校验
        val stateRequest = server.requestAt(0)
        assertEquals("POST", stateRequest.method)
        assertEquals("/v2/plugin/auth/state?platform=workbuddy", stateRequest.path)
        assertEquals("true", stateRequest.header("X-No-Authorization"))
        assertEquals("true", stateRequest.header("X-No-User-Id"))
        assertEquals("true", stateRequest.header("X-No-Enterprise-Id"))
        assertEquals("true", stateRequest.header("X-No-Department-Info"))
        assertEquals("WorkBuddy/5.12.3", stateRequest.header("User-Agent"))
        assertEquals("SaaS", stateRequest.header("X-Product"))
        assertEquals("XMLHttpRequest", stateRequest.header("X-Requested-With"))
        assertEquals("{}", stateRequest.body.trim())

        val tokenRequests = listOf(server.requestAt(1), server.requestAt(2))
        tokenRequests.forEach { request ->
            assertEquals("GET", request.method)
            assertEquals("/v2/plugin/auth/token?state=st-123", request.path)
        }

        val accountRequest = server.requestAt(3)
        assertEquals("GET", accountRequest.method)
        assertEquals("/v2/plugin/login/account?state=st-123", accountRequest.path)
        assertEquals("Bearer at1", accountRequest.header("Authorization"))
        assertEquals("copilot.tencent.com", accountRequest.header("X-Domain"))
        assertEquals("true", accountRequest.header("X-No-User-Id"))
        assertEquals("true", accountRequest.header("X-No-Enterprise-Id"))

        val configRequest = server.requestAt(4)
        assertEquals("GET", configRequest.method)
        assertEquals("/v3/config", configRequest.path)
        assertEquals("Bearer at1", configRequest.header("Authorization"))
        assertEquals("u1", configRequest.header("X-User-Id"))
        assertEquals("copilot.tencent.com", configRequest.header("X-Domain"))
        assertEquals("e1", configRequest.header("X-Enterprise-Id"))

        // 刷新
        val refreshed = WorkBuddyAuthClient.refreshSession(session, endpoint, httpClient)
        assertEquals("at2", refreshed.accessToken)
        assertEquals("rt2", refreshed.refreshToken)
        assertEquals(4202444800000L, refreshed.expiresAtMs)
        assertEquals(4205036800000L, refreshed.refreshExpiresAtMs)
        assertEquals("workbuddy:u1", refreshed.id)
        assertEquals(session.uid, refreshed.uid)

        val refreshRequest = server.requestAt(5)
        assertEquals("POST", refreshRequest.method)
        assertEquals("/v2/plugin/auth/token/refresh", refreshRequest.path)
        assertEquals("rt1", refreshRequest.header("X-Refresh-Token"))
        assertEquals("plugin", refreshRequest.header("X-Auth-Refresh-Source"))
        assertEquals("copilot.tencent.com", refreshRequest.header("X-Domain"))
        assertEquals("e1", refreshRequest.header("X-Enterprise-Id"))
        assertEquals("{}", refreshRequest.body.trim())
    }

    @Test
    fun pollAuthResultConvertsExpiresInAndFallsBackModels() = runBlocking {
        val server = startFakeServer()
        server.enqueue(200, """{"code":0,"data":{"state":"st-2","authUrl":"https://login.example.com/auth"}}""")
        // 先 408（HTTP 挂起）再成功，expiresAt 缺失走 expiresIn 秒转 ms；
        // domain 为空串 -> 回退 URI(WorkBuddySite.AI.endpoint).host = www.workbuddy.ai
        server.enqueue(408, """{"message":"pending"}""")
        server.enqueue(
            200,
            tokenSuccessBody(expiresAt = 0L, expiresIn = 3600L, refreshExpiresIn = 86400L, domain = ""),
        )
        server.enqueue(200, """{"code":12151,"message":"retry"}""")
        server.enqueue(200, """{"code":0,"data":{"uid":"u2","nickname":"","type":"personal","enterpriseId":""}}""")
        // config 返回空 agents.models -> 回退 data.models[].id
        server.enqueue(
            200,
            """{"code":0,"data":{"agents":[{"name":"cli","models":[]}],"models":[{"id":"fallback-a"},{"id":"fallback-b"}]}}""",
        )

        val pending = WorkBuddyAuthClient.startBrowserAuth(WorkBuddySite.AI, endpoint, httpClient)
        assertEquals("workbuddy-ai", pending.site.platform)
        assertTrue(pending.authUrl.contains("version=5.12.4"))
        // 无 query 的 URL 用 `?` 拼接
        assertTrue(pending.authUrl.contains("auth?version=5.12.4&loginSessionId="))

        val before = System.currentTimeMillis()
        val session = WorkBuddyAuthClient.pollAuthResult(
            pending, endpoint, timeoutMs = 10_000L, pollIntervalMs = 10L, httpClient = httpClient,
        )
        assertEquals("workbuddy-ai:u2", session.id)
        assertEquals("www.workbuddy.ai", session.domain)
        assertEquals("personal", session.accountType)
        assertEquals(listOf("fallback-a", "fallback-b"), session.models)
        // expiresIn=3600 秒 -> 毫秒时间戳落在 [before+3600s, before+3610s]
        assertTrue("expiresAtMs=$session", session.expiresAtMs in before + 3600_000L..before + 3610_000L)
        assertTrue(session.refreshExpiresAtMs in before + 86_400_000L..before + 86_410_000L)

        // enterpriseId 为空时刷新请求不应携带 X-Enterprise-Id
        server.enqueue(200, """{"code":0,"data":{"accessToken":"at3","expiresAt":1}}""")
        val refreshed = WorkBuddyAuthClient.refreshSession(session, endpoint, httpClient)
        assertEquals("at3", refreshed.accessToken)
        // 请求序列：state(0) token(1,2) account(3,4) config(5) refresh(6)
        val refreshRequest = server.requestAt(6)
        assertEquals("/v2/plugin/auth/token/refresh", refreshRequest.path)
        assertEquals("www.workbuddy.ai", refreshRequest.header("X-Domain"))
        assertNull(refreshRequest.header("X-Enterprise-Id"))
    }

    @Test
    fun fetchModelsDirectCallAndHeaders() = runBlocking {
        val server = startFakeServer()
        server.enqueue(200, """{"code":0,"data":{"agents":[{"name":"cli","models":["direct-1"]}]}}""")
        val models = WorkBuddyAuthClient.fetchModels(
            WorkBuddySite.CN, accessToken = "at-x", uid = "u-x", domain = "d-x",
            enterpriseId = "e-x", endpointOverride = endpoint, httpClient = httpClient,
        )
        assertEquals(listOf("direct-1"), models)
        val request = server.requestAt(0)
        assertEquals("Bearer at-x", request.header("Authorization"))
        assertEquals("u-x", request.header("X-User-Id"))
        assertEquals("d-x", request.header("X-Domain"))
        assertEquals("e-x", request.header("X-Enterprise-Id"))
    }

    // ---------------------------------------------------------------- buildChatHeaders

    @Test
    fun buildChatHeadersMatchesContract() {
        val session = WorkBuddySession(
            id = "workbuddy:u1", siteId = "workbuddy", uid = "u1",
            domain = "copilot.tencent.com", accessToken = "at-1",
        )
        val headers = WorkBuddyAuthClient.buildChatHeaders(session, "req-42")
        assertEquals("Bearer at-1", headers["Authorization"])
        assertEquals("u1", headers["X-User-Id"])
        assertEquals("copilot.tencent.com", headers["X-Domain"])
        assertEquals("SaaS", headers["X-Product"])
        assertEquals("WorkBuddy", headers["X-IDE-Type"])
        assertEquals("WorkBuddy", headers["X-IDE-Name"])
        assertEquals("5.12.3", headers["X-IDE-Version"])
        assertEquals("craft", headers["X-Agent-Intent"])
        assertEquals("conversation", headers["X-Agent-Purpose"])
        assertEquals("main", headers["X-Agent-Type"])
        assertEquals("local-agent", headers["X-Agent-Runtime"])
        assertEquals("true", headers["X-Private-Data"])
        assertEquals("XMLHttpRequest", headers["X-Requested-With"])
        assertEquals("req-42", headers["X-Request-ID"])
        assertEquals("WorkBuddy/5.12.3 WorkBuddy/5.12.3 CLI/2.181.0", headers["User-Agent"])
    }

    @Test
    fun buildChatHeadersUsesAiSiteConstants() {
        val session = WorkBuddySession(id = "workbuddy-ai:u2", siteId = "workbuddy-ai", uid = "u2")
        val headers = WorkBuddyAuthClient.buildChatHeaders(session, "r")
        assertEquals("5.12.4", headers["X-IDE-Version"])
        assertEquals("WorkBuddy/5.12.4 workbuddy-ai/5.12.4 CLI/2.181.0", headers["User-Agent"])
    }

    // ---------------------------------------------------------------- rewriteChatRequestBody

    @Test
    fun rewriteChatRequestBodyRewritesAllRules() {
        val raw = """
            {
              "model": "virtual",
              "max_completion_tokens": 1024,
              "messages": [
                {"role": "developer", "content": "be nice", "reasoning_content": "think hard"},
                {"role": "user", "content": "hi", "reasoning": "keep-me"}
              ]
            }
        """.trimIndent()
        val rewritten = JSONObject(WorkBuddyAuthClient.rewriteChatRequestBody(raw))
        assertEquals(1024, rewritten.getInt("max_tokens"))
        assertFalse(rewritten.has("max_completion_tokens"))
        val messages = rewritten.getJSONArray("messages")
        // developer -> system 先转换，转换后首条已是 system，因此不再插入默认 system 消息。
        assertEquals(2, messages.length())
        val first = messages.getJSONObject(0)
        assertEquals("system", first.getString("role"))
        assertEquals("be nice", first.getString("content"))
        assertEquals("think hard", first.getString("reasoning"))
        assertFalse(first.has("reasoning_content"))
        // 非 developer 消息保留原有 reasoning
        val second = messages.getJSONObject(1)
        assertEquals("user", second.getString("role"))
        assertEquals("keep-me", second.getString("reasoning"))
        assertFalse(second.has("reasoning_content"))
    }

    @Test
    fun rewriteChatRequestBodyKeepsLeadingSystemMessage() {
        val raw = """{"messages":[{"role":"system","content":"s"},{"role":"user","content":"u"}]}"""
        val rewritten = JSONObject(WorkBuddyAuthClient.rewriteChatRequestBody(raw))
        val messages = rewritten.getJSONArray("messages")
        assertEquals(2, messages.length())
        assertEquals("system", messages.getJSONObject(0).getString("role"))
        assertEquals("s", messages.getJSONObject(0).getString("content"))

        // 首条是 user 时（developer 只在后面）仍要在头部插入默认 system 消息。
        val userFirst = JSONObject(
            WorkBuddyAuthClient.rewriteChatRequestBody(
                """{"messages":[{"role":"user","content":"u"},{"role":"developer","content":"d"}]}""",
            ),
        ).getJSONArray("messages")
        assertEquals(3, userFirst.length())
        assertEquals("system", userFirst.getJSONObject(0).getString("role"))
        assertEquals("You are a helpful assistant.", userFirst.getJSONObject(0).getString("content"))
        assertEquals("user", userFirst.getJSONObject(1).getString("role"))
        assertEquals("system", userFirst.getJSONObject(2).getString("role"))
        assertEquals("d", userFirst.getJSONObject(2).getString("content"))
    }

    @Test
    fun rewriteChatRequestBodyHandlesInvalidJson() {
        assertEquals("not-json", WorkBuddyAuthClient.rewriteChatRequestBody("not-json"))
    }

    @Test
    fun rewriteChatRequestBodyHandlesArrayAndDeveloperOnly() {
        val raw = """{"max_completion_tokens":5,"messages":[{"role":"developer","content":"d"}]}"""
        val rewritten = JSONObject(WorkBuddyAuthClient.rewriteChatRequestBody(raw))
        assertEquals(5, rewritten.getInt("max_tokens"))
        val messages = rewritten.getJSONArray("messages")
        // 唯一一条 developer 已转成 system，首条即 system，不再额外插入。
        assertEquals(1, messages.length())
        assertEquals("system", messages.getJSONObject(0).getString("role"))
        assertEquals("d", messages.getJSONObject(0).getString("content"))
    }

    // ---------------------------------------------------------------- 辅助

    private fun tokenSuccessBody(
        expiresAt: Long,
        refreshExpiresAt: Long = 0L,
        expiresIn: Long = 0L,
        refreshExpiresIn: Long = 0L,
        domain: String = "copilot.tencent.com",
    ): String {
        val data = JSONObject().put("accessToken", "at1").put("refreshToken", "rt1").put("domain", domain)
        // domain 为空串时，客户端应回退到 `URI(site.endpoint).host`。
        if (expiresAt > 0) data.put("expiresAt", expiresAt)
        if (expiresIn > 0) data.put("expiresIn", expiresIn)
        if (refreshExpiresAt > 0) data.put("refreshExpiresAt", refreshExpiresAt)
        if (refreshExpiresIn > 0) data.put("refreshExpiresIn", refreshExpiresIn)
        return JSONObject().put("code", 0).put("data", data).toString()
    }

    private fun startFakeServer(): FakeWorkBuddyServer {
        val server = FakeWorkBuddyServer()
        fakeServer = server
        endpoint = "http://127.0.0.1:${server.port}"
        return server
    }

    /** 伪请求记录：方法 + 路径 + 全部请求头 + 请求体。 */
    private class FakeRequest(
        val method: String,
        val path: String,
        private val headers: Map<String, String>,
        val body: String,
    ) {
        fun header(name: String): String? = headers.entries.firstOrNull {
            it.key.equals(name, ignoreCase = true)
        }?.value
    }

    /** 最小 HTTP/1.1 服务端：每连接处理一个请求（Connection: close），按队列顺序回放响应。 */
    private class FakeWorkBuddyServer : Closeable {
        private val server = ServerSocket(0, 64, InetAddress.getLoopbackAddress())
        private val executor = Executors.newCachedThreadPool()
        private val responses = ConcurrentLinkedQueue<Pair<Int, String>>()
        private val requests = CopyOnWriteArrayList<FakeRequest>()

        val port: Int = server.localPort

        init {
            val acceptThread = Thread(::acceptLoop, "fake-workbuddy-accept").apply { isDaemon = true }
            acceptThread.start()
        }

        fun enqueue(status: Int, body: String) {
            responses.add(status to body)
        }

        fun requestAt(index: Int): FakeRequest =
            requests.getOrNull(index) ?: error("请求 #$index 尚未到达（已收到 ${requests.size} 个）")

        private fun acceptLoop() {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: return
                executor.execute { handle(socket) }
            }
        }

        private fun handle(socket: Socket) {
            try {
                socket.use { connection ->
                    val reader = BufferedReader(InputStreamReader(connection.getInputStream(), Charsets.UTF_8))
                    val requestLine = reader.readLine() ?: return
                    val parts = requestLine.split(" ")
                    if (parts.size < 2) return
                    val headers = mutableMapOf<String, String>()
                    var contentLength = 0
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        val colon = line.indexOf(':')
                        if (colon > 0) {
                            val name = line.substring(0, colon).trim()
                            val value = line.substring(colon + 1).trim()
                            headers[name] = value
                            if (name.equals("Content-Length", ignoreCase = true)) {
                                contentLength = value.toIntOrNull() ?: 0
                            }
                        }
                    }
                    val bodyBuilder = StringBuilder()
                    var remaining = contentLength
                    while (remaining > 0) {
                        val buffer = CharArray(minOf(remaining, 4096))
                        val read = reader.read(buffer)
                        if (read <= 0) break
                        bodyBuilder.append(buffer, 0, read)
                        remaining -= read
                    }
                    val (status, responseBody) = responses.poll() ?: error("没有排队的响应：$requestLine")
                    val bodyBytes = responseBody.toByteArray(Charsets.UTF_8)
                    BufferedOutputStream(connection.getOutputStream()).use { out ->
                        val reason = if (status == 200) "OK" else "Pending"
                        out.write("HTTP/1.1 $status $reason\r\n".toByteArray(Charsets.UTF_8))
                        out.write("Content-Type: application/json\r\n".toByteArray(Charsets.UTF_8))
                        out.write("Content-Length: ${bodyBytes.size}\r\n".toByteArray(Charsets.UTF_8))
                        out.write("Connection: close\r\n".toByteArray(Charsets.UTF_8))
                        out.write("\r\n".toByteArray(Charsets.UTF_8))
                        out.write(bodyBytes)
                        out.flush()
                    }
                    requests.add(FakeRequest(parts[0], parts[1], headers, bodyBuilder.toString()))
                }
            } catch (_: Exception) {
                // 单个连接失败不影响测试其余请求。
            }
        }

        override fun close() {
            runCatching { server.close() }
            executor.shutdownNow()
        }
    }
}
