package io.github.mangi.eta.agent.gateway

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/*
 * WorkBuddy 浏览器授权登录、Token 刷新、模型拉取与请求改写客户端。
 *
 * 协议要点（按实测）：
 * - 登录：POST /v2/plugin/auth/state?platform=<platform> 取 state 与 authUrl，
 *   authUrl 追加 version 与 32 位随机 hex 的 loginSessionId 后交给系统浏览器；
 *   随后轮询 GET /v2/plugin/auth/token?state=<state>（code 11217 / HTTP 408/429 表示用户尚未完成登录）；
 *   拿到 accessToken 后轮询 GET /v2/plugin/login/account?state=<state>（code 12151 需重试）取账号信息；
 *   再经 GET /v3/config 取 cli 可用模型列表。
 * - 刷新：POST /v2/plugin/auth/token/refresh，携带 X-Refresh-Token 头。
 */

/** WorkBuddy 协议客户端；纯 JVM（OkHttp + kotlinx.serialization），可注入自定义 [OkHttpClient] 便于测试。 */
internal object WorkBuddyAuthClient {

    private val protocolJson = Json { ignoreUnknownKeys = true }

    /** 模型拉取失败时的兜底列表。 */
    private val FALLBACK_MODELS = listOf(
        "deepseek-v4.1-flash",
        "glm-5.3-flash",
        "kimi-k2.6",
    )

    private const val TOKEN_PENDING_CODE = 11217
    private const val ACCOUNT_RETRY_CODE = 12151
    private const val INSERTED_SYSTEM_PROMPT = "You are a helpful assistant."

    // ---------------------------------------------------------------- 登录

    /**
     * 发起浏览器授权：创建登录 state 并返回带跳转参数的 [WorkBuddyPendingAuth]。
     *
     * @param endpointOverride 覆盖站点默认 endpoint（测试 / 自定义网关用）。
     */
    suspend fun startBrowserAuth(
        site: WorkBuddySite,
        endpointOverride: String? = null,
        httpClient: OkHttpClient = defaultOkHttpClient(),
    ): WorkBuddyPendingAuth = withContext(Dispatchers.IO) {
        val endpoint = resolveEndpoint(site, endpointOverride)
        val loginSessionId = randomHex32()
        val request = Request.Builder()
            .url("$endpoint/v2/plugin/auth/state?platform=${site.platform}")
            .header("X-No-Authorization", "true")
            .header("X-No-User-Id", "true")
            .header("X-No-Enterprise-Id", "true")
            .header("X-No-Department-Info", "true")
            .header("User-Agent", "WorkBuddy/${site.appVersion}")
            .header("X-Product", "SaaS")
            .header("X-Requested-With", "XMLHttpRequest")
            .post(protocolJson.encodeToString(JsonObject.serializer(), buildJsonObject {}).toRequestBody(JSON_MEDIA_TYPE))
            .build()
        val body = execute(httpClient, request)
        val data = dataObject(body, "auth/state")
        val state = data.stringOrThrow("state")
        val authUrl = appendQueryParams(data.stringOrThrow("authUrl"), "version" to site.appVersion, "loginSessionId" to loginSessionId)
        WorkBuddyPendingAuth(site = site, state = state, authUrl = authUrl, loginSessionId = loginSessionId)
    }

    /**
     * 轮询登录结果：先等用户完成授权拿到 token，再取账号信息与模型列表，
     * 组装完整 [WorkBuddySession]（`id` = `siteId:uid`）。
     *
     * @throws IllegalStateException 超过 [timeoutMs] 仍未完成登录。
     */
    suspend fun pollAuthResult(
        pending: WorkBuddyPendingAuth,
        endpointOverride: String? = null,
        timeoutMs: Long = 300_000L,
        pollIntervalMs: Long = 1_000L,
        httpClient: OkHttpClient = defaultOkHttpClient(),
    ): WorkBuddySession = withContext(Dispatchers.IO) {
        val site = pending.site
        val endpoint = resolveEndpoint(site, endpointOverride)
        val deadline = System.currentTimeMillis() + timeoutMs

        // 1) 轮询 token：code 11217 或 HTTP 408/429 表示尚未完成登录，继续等待。
        var tokenData: JsonObject? = null
        while (tokenData == null) {
            val request = Request.Builder()
                .url("$endpoint/v2/plugin/auth/token?state=${pending.state}")
                .header("X-No-Authorization", "true")
                .header("X-No-User-Id", "true")
                .header("X-No-Enterprise-Id", "true")
                .header("X-No-Department-Info", "true")
                .header("User-Agent", "WorkBuddy/${site.appVersion}")
                .header("X-Product", "SaaS")
                .header("X-Requested-With", "XMLHttpRequest")
                .get()
                .build()
            val (httpCode, body) = executeWithStatus(httpClient, request)
            val root = parseObject(body)
            val code = root.intField("code")
            when {
                code == TOKEN_PENDING_CODE || httpCode == 408 || httpCode == 429 -> Unit // 继续等待
                root["data"] is JsonObject -> tokenData = root["data"] as JsonObject
                else -> throw IllegalStateException("登录失败：HTTP $httpCode, code=$code, body=$body")
            }
            if (tokenData == null) {
                if (System.currentTimeMillis() >= deadline) {
                    throw IllegalStateException("WorkBuddy 登录超时（${timeoutMs}ms）：用户未完成浏览器授权")
                }
                delay(pollIntervalMs)
            }
        }

        val accessToken = tokenData.stringOrThrow("accessToken")
        val refreshToken = tokenData.stringOrThrow("refreshToken")
        // 解析规则：`data.domain` 非空时原样采用，为空则回退站点 endpoint 的 host。
        val domain = tokenData.stringOrDefault("domain", "").trim()
            .ifBlank { runCatching { URI(site.endpoint).host }.getOrNull().orEmpty() }
        val expiresAtMs = resolveExpiry(tokenData, "expiresAt", "expiresIn")
        val refreshExpiresAtMs = resolveExpiry(tokenData, "refreshExpiresAt", "refreshExpiresIn")

        // 2) 轮询账号信息：code 12151 需重试。
        var accountData: JsonObject? = null
        while (accountData == null) {
            val request = Request.Builder()
                .url("$endpoint/v2/plugin/login/account?state=${pending.state}")
                .header("Authorization", "Bearer $accessToken")
                .header("X-Domain", domain)
                .header("X-No-User-Id", "true")
                .header("X-No-Enterprise-Id", "true")
                .header("User-Agent", "WorkBuddy/${site.appVersion}")
                .header("X-Requested-With", "XMLHttpRequest")
                .get()
                .build()
            val body = execute(httpClient, request)
            val root = parseObject(body)
            val code = root.intField("code")
            when {
                code == ACCOUNT_RETRY_CODE -> Unit // 重试
                root["data"] is JsonObject -> accountData = root["data"] as JsonObject
                else -> throw IllegalStateException("获取账号信息失败：code=$code, body=$body")
            }
            if (accountData == null) {
                if (System.currentTimeMillis() >= deadline) {
                    throw IllegalStateException("WorkBuddy 登录超时（${timeoutMs}ms）：账号信息未就绪")
                }
                delay(pollIntervalMs)
            }
        }

        val uid = accountData.stringOrThrow("uid")
        val models = runCatching {
            fetchModels(site, accessToken, uid, domain, accountData.stringOrDefault("enterpriseId", ""), endpointOverride, httpClient)
        }.getOrElse { FALLBACK_MODELS }

        val now = System.currentTimeMillis()
        WorkBuddySession(
            id = "${site.id}:$uid",
            siteId = site.id,
            uid = uid,
            nickname = accountData.stringOrDefault("nickname", ""),
            accountType = accountData.stringOrDefault("type", ""),
            domain = domain,
            enterpriseId = accountData.stringOrDefault("enterpriseId", ""),
            accessToken = accessToken,
            refreshToken = refreshToken,
            expiresAtMs = expiresAtMs,
            refreshExpiresAtMs = refreshExpiresAtMs,
            models = models,
            updatedAtMs = now,
        )
    }

    // ---------------------------------------------------------------- 刷新

    /** 用 refreshToken 换新 token，返回沿用账号信息、更新 token 字段的新会话。 */
    suspend fun refreshSession(
        session: WorkBuddySession,
        endpointOverride: String? = null,
        httpClient: OkHttpClient = defaultOkHttpClient(),
    ): WorkBuddySession = withContext(Dispatchers.IO) {
        val site = WorkBuddySite.fromId(session.siteId) ?: throw IllegalArgumentException("未知站点：${session.siteId}")
        val endpoint = resolveEndpoint(site, endpointOverride)
        val request = Request.Builder()
            .url("$endpoint/v2/plugin/auth/token/refresh")
            .header("X-Refresh-Token", session.refreshToken)
            .header("X-Auth-Refresh-Source", "plugin")
            .header("X-Domain", session.domain)
            .apply { if (session.enterpriseId.isNotBlank()) header("X-Enterprise-Id", session.enterpriseId) }
            .header("User-Agent", "WorkBuddy/${site.appVersion}")
            .header("X-Requested-With", "XMLHttpRequest")
            .post(protocolJson.encodeToString(JsonObject.serializer(), buildJsonObject {}).toRequestBody(JSON_MEDIA_TYPE))
            .build()
        val body = execute(httpClient, request)
        val data = dataObject(body, "token/refresh")
        val expiresAtMs = resolveExpiry(data, "expiresAt", "expiresIn")
        val refreshExpiresAtMs = resolveExpiry(data, "refreshExpiresAt", "refreshExpiresIn")
        session.copy(
            accessToken = data.stringOrDefault("accessToken", session.accessToken),
            refreshToken = data.stringOrDefault("refreshToken", session.refreshToken),
            expiresAtMs = if (expiresAtMs > 0) expiresAtMs else session.expiresAtMs,
            refreshExpiresAtMs = if (refreshExpiresAtMs > 0) refreshExpiresAtMs else session.refreshExpiresAtMs,
            updatedAtMs = System.currentTimeMillis(),
        )
    }

    // ---------------------------------------------------------------- 模型

    /** 拉取 `cli` agent 的可用模型列表；`data.agents[name=cli].models` 为空时回退 `data.models[].id`。 */
    suspend fun fetchModels(
        site: WorkBuddySite,
        accessToken: String,
        uid: String,
        domain: String,
        enterpriseId: String = "",
        endpointOverride: String? = null,
        httpClient: OkHttpClient = defaultOkHttpClient(),
    ): List<String> = withContext(Dispatchers.IO) {
        val endpoint = resolveEndpoint(site, endpointOverride)
        val request = Request.Builder()
            .url("$endpoint/v3/config")
            .header("Authorization", "Bearer $accessToken")
            .header("X-User-Id", uid)
            .header("X-Domain", domain)
            .apply { if (enterpriseId.isNotBlank()) header("X-Enterprise-Id", enterpriseId) }
            .header("X-Product", "SaaS")
            .header("User-Agent", "WorkBuddy/${site.appVersion}")
            .header("X-Requested-With", "XMLHttpRequest")
            .get()
            .build()
        val data = dataObject(execute(httpClient, request), "v3/config")
        val fromAgents = (data["agents"] as? JsonArray)
            ?.mapNotNull { it as? JsonObject }
            ?.firstOrNull { (it["name"] as? JsonPrimitive)?.contentOrNull == "cli" }
            ?.let { cli -> (cli["models"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } }
            .orEmpty()
        if (fromAgents.isNotEmpty()) return@withContext fromAgents
        (data["models"] as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.get("id")?.jsonPrimitive?.takeIf { p -> p.isString }?.contentOrNull }
            .orEmpty()
    }

    // ---------------------------------------------------------------- 请求构造辅助（供 LocalGatewayServer 调用）

    /** 构造上游对话请求所需的完整请求头。 */
    fun buildChatHeaders(session: WorkBuddySession, requestId: String): Map<String, String> {
        val site = WorkBuddySite.fromId(session.siteId) ?: WorkBuddySite.CN
        return linkedMapOf(
            "Authorization" to "Bearer ${session.accessToken}",
            "X-User-Id" to session.uid,
            "X-Domain" to session.domain,
            "X-Product" to "SaaS",
            "X-IDE-Type" to "WorkBuddy",
            "X-IDE-Name" to "WorkBuddy",
            "X-IDE-Version" to site.appVersion,
            "X-Agent-Intent" to "craft",
            "X-Agent-Purpose" to "conversation",
            "X-Agent-Type" to "main",
            "X-Agent-Runtime" to "local-agent",
            "X-Private-Data" to "true",
            "X-Requested-With" to "XMLHttpRequest",
            "X-Request-ID" to requestId,
            "User-Agent" to "WorkBuddy/${site.appVersion} ${site.appName}/${site.appVersion} CLI/${site.cliVersion}",
        )
    }

    /**
     * 把 OpenAI 风格请求体改写成 WorkBuddy 上游接受的形式：
     * - `max_completion_tokens` → `max_tokens`；
     * - 消息 `role == "developer"` → `"system"`；
     * - 消息内 `reasoning_content` → `reasoning`；
     * - `developer` 转换完成后，若首条消息仍不是 `system`，在头部插入默认 system 消息。
     * 输入不是合法 JSON 对象时原样返回。
     */
    fun rewriteChatRequestBody(rawJson: String): String {
        val root = runCatching { protocolJson.parseToJsonElement(rawJson) }.getOrNull() as? JsonObject
            ?: return rawJson
        var body = root.toMutableMap()

        body.remove("max_completion_tokens")?.let { body["max_tokens"] = it }

        val messages = body["messages"] as? JsonArray
        if (messages != null) {
            val rewritten = messages.map { element ->
                val message = (element as? JsonObject)?.toMutableMap() ?: return@map element
                if ((message["role"] as? JsonPrimitive)?.contentOrNull == "developer") {
                    message["role"] = JsonPrimitive("system")
                }
                message.remove("reasoning_content")?.let { message["reasoning"] = it }
                JsonObject(message)
            }.toMutableList()
            // 严格对齐插件源码：先完成 developer -> system 转换，再看首条消息的最终 role；
            // 只有转换后首条仍不是 system 时才在头部插入默认 system 消息（避免重复插入）。
            val firstRole = (rewritten.firstOrNull() as? JsonObject)
                ?.get("role")?.jsonPrimitive?.takeIf { it.isString }?.contentOrNull
            if (rewritten.isNotEmpty() && firstRole != "system") {
                rewritten.add(
                    0,
                    buildJsonObject {
                        put("role", "system")
                        put("content", INSERTED_SYSTEM_PROMPT)
                    },
                )
            }
            body["messages"] = JsonArray(rewritten)
        }
        return protocolJson.encodeToString(JsonObject.serializer(), JsonObject(body))
    }

    // ---------------------------------------------------------------- 内部工具

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    private fun resolveEndpoint(site: WorkBuddySite, endpointOverride: String?): String =
        endpointOverride?.takeIf { it.isNotBlank() }?.trimEnd('/') ?: site.endpoint

    private fun randomHex32(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun appendQueryParams(url: String, vararg params: Pair<String, String>): String {
        val separator = if (url.contains('?')) "&" else "?"
        return url + separator + params.joinToString("&") { (k, v) -> "$k=$v" }
    }

    private suspend fun execute(httpClient: OkHttpClient, request: Request): String {
        val (_, body) = executeWithStatus(httpClient, request)
        return body
    }

    private suspend fun executeWithStatus(httpClient: OkHttpClient, request: Request): Pair<Int, String> =
        withContext(Dispatchers.IO) {
            httpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                response.code to body
            }
        }

    private fun parseObject(body: String): JsonObject =
        runCatching { protocolJson.parseToJsonElement(body).jsonObject }
            .getOrElse { throw IllegalStateException("响应不是合法 JSON 对象：$body", it) }

    private fun dataObject(body: String, step: String): JsonObject {
        val root = parseObject(body)
        return root["data"] as? JsonObject
            ?: throw IllegalStateException("响应缺少 data 对象（$step）：$body")
    }

    private fun JsonObject.intField(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.stringOrThrow(key: String): String =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("响应缺少字段 `$key`")

    private fun JsonObject.stringOrDefault(key: String, default: String): String =
        (this[key] as? JsonPrimitive)?.contentOrNull ?: default

    /** 优先取绝对时间戳（>0），否则用秒级 `expiresIn` 折算成毫秒。 */
    private fun resolveExpiry(data: JsonObject, atKey: String, inKey: String): Long {
        (data[atKey] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }?.let { return it }
        val seconds = (data[inKey] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 } ?: return 0L
        return System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(seconds)
    }
}
