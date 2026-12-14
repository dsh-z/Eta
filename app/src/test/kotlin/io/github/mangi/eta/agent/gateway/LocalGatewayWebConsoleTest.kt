package io.github.mangi.eta.agent.gateway

import android.content.Context
import java.net.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Web 管理后台外壳路由、管理 API 鉴权门禁与配置脱敏的单测。
 *
 * 路由/鉴权部分与 [LocalGatewayServerTest] 一样起在 `127.0.0.1:0` 上，用 OkHttp 做真实 HTTP 往返；
 * 配置脱敏与占位符回填依赖 `SharedPreferences`，因此整类跑在 Robolectric 下。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocalGatewayWebConsoleTest {
    private lateinit var context: Context
    private val servers = mutableListOf<LocalGatewayServer>()
    private val httpClient = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(3, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        configPrefs().edit().clear().commit()
        usagePrefs().edit().clear().commit()
        LocalGatewayRepository.resetForTests()
        LocalGatewayUsageStore.resetForTests()
        LocalGatewayRepository.init(context)
        servers.clear()
    }

    @After
    fun tearDown() {
        servers.forEach { runCatching { it.close() } }
        servers.clear()
        httpClient.connectionPool.evictAll()
        httpClient.dispatcher.executorService.shutdownNow()
        LocalGatewayRepository.resetForTests()
        LocalGatewayUsageStore.resetForTests()
        if (::context.isInitialized) {
            configPrefs().edit().clear().commit()
            usagePrefs().edit().clear().commit()
        }
    }

    // ------------------------------------------------------------ 静态 Web 外壳

    @Test
    fun webConsoleShellServesHtmlOnAllAliasPaths() {
        val baseUrl = startGateway(webConsoleHtmlProvider = { WEB_CONSOLE_HTML })

        for (path in WEB_CONSOLE_PATHS) {
            val response = call(baseUrl, "GET", path)
            assertEquals("path=$path should serve the shell", 200, response.status)
            assertEquals("path=$path content type", HTML_CONTENT_TYPE, response.contentType)
            assertEquals("path=$path body", WEB_CONSOLE_HTML, response.body)
        }
    }

    @Test
    fun webConsoleShellReturns404WhenHtmlProviderMissing() {
        val baseUrl = startGateway()

        for (path in WEB_CONSOLE_PATHS) {
            val response = call(baseUrl, "GET", path)
            assertEquals("path=$path should be missing without a provider", 404, response.status)
            assertFalse(
                "path=$path must not leak an HTML shell: ${response.contentType}",
                response.contentType.startsWith("text/html"),
            )
            assertTrue("path=$path should return the JSON not-found body", response.body.contains("not found"))
        }
    }

    @Test
    fun webConsoleShellStaysPublicEvenWhenInboundApiKeyConfigured() {
        val admin = FakeAdminHandler()
        val baseUrl = startGateway(
            inboundApiKeyProvider = { INBOUND_KEY },
            webConsoleHtmlProvider = { WEB_CONSOLE_HTML },
            adminHandler = admin,
        )

        // 浏览器要在未登录时加载登录外壳，所以静态页面必须豁免鉴权。
        for (path in WEB_CONSOLE_PATHS) {
            assertEquals("path=$path should bypass inbound auth", 200, call(baseUrl, "GET", path).status)
        }

        // 对照：同一台服务器上的管理 API 仍然 fail-closed，说明豁免只覆盖静态外壳。
        assertEquals(401, call(baseUrl, "GET", "/v1/gateway/admin/overview").status)
        assertTrue("unauthorized request must not reach admin handler: ${admin.calls}", admin.calls.isEmpty())
    }

    // ------------------------------------------------------------ 管理 API 鉴权门禁

    @Test
    fun adminReadEndpointsRejectMissingCredentials() {
        val admin = FakeAdminHandler()
        val baseUrl = startGateway(inboundApiKeyProvider = { INBOUND_KEY }, adminHandler = admin)

        for (path in ADMIN_READ_PATHS) {
            val response = call(baseUrl, "GET", path)
            assertEquals("path=$path must require auth", 401, response.status)
        }
        assertTrue("rejected requests must not reach admin handler: ${admin.calls}", admin.calls.isEmpty())
    }

    @Test
    fun adminReadEndpointsServeHandlerPayloadWithBearerToken() {
        val admin = FakeAdminHandler()
        val baseUrl = startGateway(inboundApiKeyProvider = { INBOUND_KEY }, adminHandler = admin)
        val auth = mapOf("Authorization" to "Bearer $INBOUND_KEY")

        val expectations = listOf(
            AdminExpectation("/v1/gateway/admin/overview", "overviewJson", """{"scope":"overview"}"""),
            AdminExpectation("/v1/gateway/admin/config", "configJson", """{"scope":"config"}"""),
            AdminExpectation("/v1/gateway/admin/logs", "logsJson", "[]"),
            AdminExpectation("/v1/gateway/admin/usage", "usageJson", """{"scope":"usage"}"""),
        )
        for (expectation in expectations) {
            admin.calls.clear()
            val response = call(baseUrl, "GET", expectation.path, headers = auth)
            assertEquals("path=${expectation.path} should be served", 200, response.status)
            assertEquals("path=${expectation.path} body", expectation.body, response.body)
            assertEquals(
                "path=${expectation.path} should call the matching handler method",
                listOf(expectation.handlerCall),
                admin.calls.toList(),
            )
        }
    }

    // ------------------------------------------------------------ 日志 / 用量清空路由

    @Test
    fun deleteEndpointsRouteToAdminHandler() {
        val admin = FakeAdminHandler()
        val baseUrl = startGateway(inboundApiKeyProvider = { INBOUND_KEY }, adminHandler = admin)
        val auth = mapOf("Authorization" to "Bearer $INBOUND_KEY")

        // DELETE 同样受入站鉴权保护：无认证头不得触达 handler。
        assertEquals(401, call(baseUrl, "DELETE", "/v1/gateway/admin/logs").status)
        assertEquals(401, call(baseUrl, "DELETE", "/v1/gateway/admin/usage").status)
        assertTrue("unauthorized DELETE must not reach admin handler: ${admin.calls}", admin.calls.isEmpty())

        val logs = call(baseUrl, "DELETE", "/v1/gateway/admin/logs", headers = auth)
        assertEquals(200, logs.status)
        assertEquals(OK_JSON, logs.body)
        assertEquals(listOf("clearLogs"), admin.calls.toList())

        admin.calls.clear()
        val usage = call(baseUrl, "DELETE", "/v1/gateway/admin/usage", headers = auth)
        assertEquals(200, usage.status)
        assertEquals(OK_JSON, usage.body)
        assertEquals(listOf("clearUsage"), admin.calls.toList())
    }

    // ------------------------------------------------------------ 配置脱敏与占位符回填

    @Test
    fun configJsonRedactsInboundAndStaticNodeKeys() {
        saveConfig(fullConfig(inboundKey = INBOUND_KEY, nodeKey = NODE_API_KEY))
        val handler = DefaultLocalGatewayAdminHandler(context)

        val payload = JSONObject(handler.configJson())
        assertEquals(REDACTED_SECRET, payload.getString("inboundApiKey"))
        assertTrue("hasInboundApiKey should flag the presence of a secret", payload.getBoolean("hasInboundApiKey"))
        assertEquals(REDACTED_SECRET, nodePayload(payload).getString("apiKey"))

        val raw = handler.configJson()
        assertFalse("raw inbound key must never leak: $raw", raw.contains(INBOUND_KEY))
        assertFalse("raw node key must never leak: $raw", raw.contains(NODE_API_KEY))
    }

    @Test
    fun updateConfigRestoresRedactedPlaceholders() {
        saveConfig(fullConfig(inboundKey = INBOUND_KEY, nodeKey = NODE_API_KEY))
        val handler = DefaultLocalGatewayAdminHandler(context)

        val result = handler.updateConfig(handler.configJson())

        assertTrue("placeholder round-trip should succeed: ${result.exceptionOrNull()?.message}", result.isSuccess)
        val redacted = JSONObject(result.getOrThrow())
        assertEquals(REDACTED_SECRET, redacted.getString("inboundApiKey"))
        assertEquals(REDACTED_SECRET, nodePayload(redacted).getString("apiKey"))

        val current = LocalGatewayRepository.currentConfig(context)
        assertEquals("placeholder must keep the original inbound key", INBOUND_KEY, current.inboundApiKey)
        assertEquals("placeholder must keep the original node key", NODE_API_KEY, currentNode(current).apiKey)
    }

    @Test
    fun updateConfigAppliesNewSecrets() {
        saveConfig(fullConfig(inboundKey = INBOUND_KEY, nodeKey = NODE_API_KEY))
        val handler = DefaultLocalGatewayAdminHandler(context)

        val updated = fullConfig(inboundKey = NEW_INBOUND_KEY, nodeKey = NEW_NODE_KEY)
        val raw = Json { encodeDefaults = true }
            .encodeToString(LocalGatewayConfig.serializer(), updated)
        val result = handler.updateConfig(raw)

        assertTrue("new secrets should be accepted: ${result.exceptionOrNull()?.message}", result.isSuccess)
        val current = LocalGatewayRepository.currentConfig(context)
        assertEquals(NEW_INBOUND_KEY, current.inboundApiKey)
        assertEquals(NEW_NODE_KEY, currentNode(current).apiKey)

        val redacted = JSONObject(result.getOrThrow())
        assertEquals(REDACTED_SECRET, redacted.getString("inboundApiKey"))
        assertEquals(REDACTED_SECRET, nodePayload(redacted).getString("apiKey"))
    }

    @Test
    fun updateConfigRejectsInvalidJsonAndPort() {
        saveConfig(fullConfig(inboundKey = INBOUND_KEY, nodeKey = NODE_API_KEY))
        val handler = DefaultLocalGatewayAdminHandler(context)

        val badJson = handler.updateConfig("{not json")
        assertTrue("malformed JSON must fail", badJson.isFailure)
        assertTrue(
            "malformed JSON should surface as IllegalArgumentException: ${badJson.exceptionOrNull()}",
            badJson.exceptionOrNull() is IllegalArgumentException,
        )

        val badPort = handler.updateConfig("""{"preferredPort":70000}""")
        assertTrue("out-of-range port must fail", badPort.isFailure)
        assertTrue(
            "port failure should explain the range: ${badPort.exceptionOrNull()?.message}",
            badPort.exceptionOrNull()?.message.orEmpty().contains("端口"),
        )

        // 两种失败都不得改动当前配置。
        val current = LocalGatewayRepository.currentConfig(context)
        assertEquals(3425, current.preferredPort)
        assertEquals(INBOUND_KEY, current.inboundApiKey)
        assertEquals(NODE_API_KEY, currentNode(current).apiKey)
    }

    // ---------------------------------------------------------------- helpers

    private fun startGateway(
        inboundApiKeyProvider: (() -> String)? = null,
        webConsoleHtmlProvider: (() -> String?)? = null,
        adminHandler: LocalGatewayAdminHandler? = null,
    ): String {
        val gateway = LocalGatewayServer(
            bindAddress = "127.0.0.1",
            port = 0,
            candidateProvider = { emptyList() },
            httpClient = httpClient,
            inboundApiKeyProvider = inboundApiKeyProvider,
            webConsoleHtmlProvider = webConsoleHtmlProvider,
            adminHandler = adminHandler,
        )
        val port = gateway.start()
        servers += gateway
        return "http://127.0.0.1:$port"
    }

    private fun call(
        baseUrl: String,
        method: String,
        path: String,
        headers: Map<String, String> = emptyMap(),
    ): HttpResponse {
        val builder = Request.Builder().url("$baseUrl$path")
        headers.forEach { (name, value) -> builder.header(name, value) }
        when (method) {
            "GET" -> builder.get()
            "DELETE" -> builder.delete()
            else -> builder.method(method, ("").toRequestBody(JSON_MEDIA_TYPE))
        }
        return httpClient.newCall(builder.build()).execute().use { response ->
            HttpResponse(
                status = response.code,
                contentType = response.header("Content-Type").orEmpty(),
                body = response.body?.string().orEmpty(),
            )
        }
    }

    private fun saveConfig(config: LocalGatewayConfig) {
        LocalGatewayRepository.saveConfig(context, config)
    }

    private fun fullConfig(inboundKey: String, nodeKey: String): LocalGatewayConfig = LocalGatewayConfig(
        preferredPort = 3425,
        inboundApiKey = inboundKey,
        groups = listOf(
            GatewayRouteGroup(
                virtualModel = "magpie-auto",
                nodes = listOf(
                    GatewayUpstreamNode(
                        id = "node-1",
                        name = "node-1",
                        baseUrl = "https://example.com/v1",
                        apiKey = nodeKey,
                        modelId = "gpt-4o-mini",
                        protocol = "openai",
                    ),
                ),
            ),
        ),
    )

    private fun nodePayload(config: JSONObject): JSONObject =
        config.getJSONArray("groups").getJSONObject(0).getJSONArray("nodes").getJSONObject(0)

    private fun currentNode(config: LocalGatewayConfig): GatewayUpstreamNode =
        config.groups.single().nodes.single()

    private fun configPrefs() = context.getSharedPreferences("eta_local_gateway_v1", Context.MODE_PRIVATE)

    private fun usagePrefs() =
        context.getSharedPreferences(LocalGatewayUsageStore.PREFERENCES_NAME, Context.MODE_PRIVATE)

    private data class HttpResponse(val status: Int, val contentType: String, val body: String)

    private data class AdminExpectation(val path: String, val handlerCall: String, val body: String)

    /** 记录路由命中的轻量管理委托；只关心方法是否被调用，不碰仓库状态。 */
    private class FakeAdminHandler : LocalGatewayAdminHandler {
        val calls = CopyOnWriteArrayList<String>()

        override fun overviewJson(): String = record("overviewJson", """{"scope":"overview"}""")

        override fun configJson(): String = record("configJson", """{"scope":"config"}""")

        override fun updateConfig(rawJson: String): Result<String> {
            calls += "updateConfig"
            return Result.success("""{"scope":"config"}""")
        }

        override fun exportConfigJson(): String = record("exportConfigJson", """{"scope":"export"}""")

        override fun importConfig(rawJson: String): Result<String> {
            calls += "importConfig"
            return Result.success("""{"scope":"config"}""")
        }

        override fun logsJson(): String = record("logsJson", "[]")

        override fun clearLogs() {
            calls += "clearLogs"
        }

        override fun usageJson(): String = record("usageJson", """{"scope":"usage"}""")

        override fun clearUsage() {
            calls += "clearUsage"
        }

        private fun record(name: String, body: String): String {
            calls += name
            return body
        }
    }

    private companion object {
        const val INBOUND_KEY = "secret-123"
        const val NODE_API_KEY = "sk-static-node-secret"
        const val NEW_INBOUND_KEY = "secret-456"
        const val NEW_NODE_KEY = "sk-rotated-node-secret"
        const val REDACTED_SECRET = "***"
        const val HTML_CONTENT_TYPE = "text/html; charset=utf-8"
        const val OK_JSON = """{"ok":true}"""
        const val WEB_CONSOLE_HTML = "<!doctype html><html><body>eta-gateway-console</body></html>"

        val WEB_CONSOLE_PATHS = listOf("/", "/index.html", "/admin", "/ui")
        val ADMIN_READ_PATHS = listOf(
            "/v1/gateway/admin/overview",
            "/v1/gateway/admin/config",
            "/v1/gateway/admin/logs",
            "/v1/gateway/admin/usage",
        )
        val JSON_MEDIA_TYPE = "application/json".toMediaType()
    }
}
