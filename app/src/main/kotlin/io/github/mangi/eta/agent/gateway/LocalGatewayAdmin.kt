package io.github.mangi.eta.agent.gateway

import android.content.Context
import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.data.provider.BuiltinProviders
import io.github.mangi.eta.data.repository.ProviderRepository
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** 管理 API 的一层响应封装（状态码 + 正文）。 */
internal data class GatewayAdminResponse(val status: Int, val body: String)

/**
 * Web 管理后台 REST API 的业务委托接口。
 *
 * 保持纯 JVM 接口，由宿主注入 [DefaultLocalGatewayAdminHandler]；测试可替换为轻量假实现。
 */
internal interface LocalGatewayAdminHandler {
    /** 运行态、入站鉴权开关、节点熔断/配额/限流快照与用量汇总。 */
    fun overviewJson(): String

    /** 脱敏后的当前配置 JSON（含 `hasInboundApiKey` 标记）。 */
    fun configJson(): String

    /** 解析、合并占位密钥、校验并热应用配置；返回更新后的脱敏配置 JSON。 */
    fun updateConfig(rawJson: String): Result<String>

    /** 导出脱敏配置（不带任何密钥）。 */
    fun exportConfigJson(): String

    /** 导入配置并热应用；返回导入后的脱敏配置 JSON。 */
    fun importConfig(rawJson: String): Result<String>

    fun logsJson(): String

    fun clearLogs()

    fun usageJson(): String

    fun clearUsage()

    /** 内置 Provider 预设与可导入的已有 Provider 列表（绝不返回 apiKey）。 */
    fun providerPresetsJson(): String = """{"presets":[],"existingProviders":[]}"""

    /** 添加 Provider（自定义渠道或从已有 Eta Provider 导入）；返回更新后的脱敏配置 JSON。 */
    fun addProviders(rawJson: String): Result<String> =
        Result.failure(UnsupportedOperationException("当前管理后端不支持添加 Provider"))

    /** 把当前启用分组的虚拟模型同步到 Eta 的 `builtin-local-gateway` 内置项。 */
    fun syncToEtaJson(): Result<String> =
        Result.failure(UnsupportedOperationException("当前管理后端不支持同步到 Eta"))

    /** 清除指定节点的熔断冷却状态。 */
    fun clearNodeCooldown(rawJson: String): Result<String> =
        Result.failure(UnsupportedOperationException("当前管理后端不支持清除节点冷却"))

    /** 模拟虚拟模型路由命中与候选节点实时可用性（不消耗轮询游标）。 */
    fun resolveRouting(rawJson: String): Result<String> =
        Result.failure(UnsupportedOperationException("当前管理后端不支持路由模拟"))

    /** WorkBuddy 已登录会话列表（不含 token）。 */
    fun workBuddySessionsJson(): String = """{"sessions":[]}"""

    /** 发起 WorkBuddy 浏览器登录并在后台轮询结果。 */
    fun startWorkBuddyAuth(rawJson: String): Result<String> =
        Result.failure(UnsupportedOperationException("当前管理后端不支持 WorkBuddy 登录"))

    /** 查询 WorkBuddy 后台登录轮询状态。 */
    fun workBuddyAuthStatusJson(pendingId: String): String =
        """{"status":"not_found","message":"未找到对应的登录会话","sessionId":"","modelCount":0}"""

    /** 刷新 WorkBuddy 会话 Token 并持久化。 */
    fun refreshWorkBuddySession(rawJson: String): Result<String> =
        Result.failure(UnsupportedOperationException("当前管理后端不支持刷新 WorkBuddy 会话"))

    /** 把 WorkBuddy 会话可用模型同步到原生网关。 */
    fun syncWorkBuddySession(rawJson: String): Result<String> =
        Result.failure(UnsupportedOperationException("当前管理后端不支持同步 WorkBuddy 会话"))

    /** 删除 WorkBuddy 会话。 */
    fun deleteWorkBuddySession(rawJson: String): Result<String> =
        Result.failure(UnsupportedOperationException("当前管理后端不支持删除 WorkBuddy 会话"))
}

/**
 * 默认管理事务实现：直接委托 [LocalGatewayRepository] / [LocalGatewayUsageStore] /
 * [LocalGatewayQuotaTracker] / [LocalGatewayHost]，并在出站时统一脱敏密钥。
 */
internal class DefaultLocalGatewayAdminHandler(
    private val appContext: Context,
    /** 宿主持有的进程内限流器；为 null 时快照按全 0 展示。 */
    private val rateLimiter: LocalGatewayRateLimiter? = null,
) : LocalGatewayAdminHandler {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val applicationContext: Context
        get() = appContext.applicationContext ?: appContext

    /** WorkBuddy 后台浏览器登录的进程内轮询状态；最多保留最近 20 条避免泄漏。 */
    private data class WorkBuddyAuthPollState(
        val status: String,
        val message: String,
        val sessionId: String = "",
        val modelCount: Int = 0,
        val createdAtMs: Long = System.currentTimeMillis(),
    )

    private val workBuddyAuthScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val workBuddyAuthStates = ConcurrentHashMap<String, WorkBuddyAuthPollState>()

    override fun overviewJson(): String {
        val config = LocalGatewayRepository.currentConfig(applicationContext)
        val status = LocalGatewayRepository.statusFlow.value
        val nodes = config.groups.flatMap { it.nodes }.distinctBy { it.id }
        val nowMs = System.currentTimeMillis()
        val quotaStates = LocalGatewayQuotaTracker.snapshots()

        val circuitByNode = nodes.associate { node ->
            node.id to circuitSnapshotJson(LocalGatewayRepository.circuitSnapshot(node.id, nowMs))
        }
        val rateByNode = nodes.associate { node ->
            node.id to buildJsonObject {
                put("currentQps", rateLimiter?.currentQps(node.id, nowMs) ?: 0)
                put("currentConcurrent", rateLimiter?.currentConcurrent(node.id) ?: 0)
                put("maxQps", node.maxQps)
                put("maxConcurrent", node.maxConcurrent)
            }
        }

        val circuitSnapshot = buildJsonObject {
            circuitByNode.forEach { (nodeId, snapshot) -> put(nodeId, snapshot) }
        }
        val quotaTracker = buildJsonObject {
            quotaStates.forEach { (nodeId, state) -> put(nodeId, quotaStateJson(state, nowMs)) }
        }
        val rateLimiterSnapshot = buildJsonObject {
            rateByNode.forEach { (nodeId, snapshot) -> put(nodeId, snapshot) }
        }
        val nodeSnapshots = buildJsonArray {
            nodes.forEach { node ->
                add(buildJsonObject {
                    put("id", node.id)
                    put("name", node.name)
                    put("enabled", node.enabled)
                    put("protocol", node.protocol)
                    put("priority", node.priority)
                    circuitByNode[node.id]?.let { put("circuit", it) }
                    quotaStates[node.id]?.let { put("quota", quotaStateJson(it, nowMs)) }
                    rateByNode[node.id]?.let { put("rateLimiter", it) }
                })
            }
        }

        return buildJsonObject {
            put("status", buildJsonObject {
                put("running", status.running)
                put("port", status.port)
                put("baseUrl", status.baseUrl)
                put("totalRequests", status.totalRequests)
                put("failoverCount", status.failoverCount)
                put("lastError", status.lastError)
            })
            put("authRequired", config.inboundApiKey.trim().isNotEmpty())
            put("preferFastestProbe", config.preferFastestProbe)
            put("circuitSnapshot", circuitSnapshot)
            put("quotaTracker", quotaTracker)
            put("rateLimiter", rateLimiterSnapshot)
            put("usage", usageSummaryJson(LocalGatewayUsageStore.currentSummary()))
            put("nodes", nodeSnapshots)
        }.toString()
    }

    override fun configJson(): String {
        val config = LocalGatewayRepository.currentConfig(applicationContext)
        return encodeRedactedConfig(config)
    }

    override fun updateConfig(rawJson: String): Result<String> {
        val parsed = runCatching {
            json.decodeFromString(LocalGatewayConfig.serializer(), rawJson.trim())
        }.getOrElse { error ->
            return Result.failure(
                IllegalArgumentException("配置 JSON 解析失败：${error.message ?: error::class.simpleName}"),
            )
        }
        val current = LocalGatewayRepository.currentConfig(applicationContext)
        val originalKeysByNodeId = current.groups
            .flatMap { it.nodes }
            .associate { it.id to it.apiKey }
        val merged = parsed.copy(
            inboundApiKey = if (isRedactedPlaceholder(parsed.inboundApiKey)) {
                current.inboundApiKey
            } else {
                parsed.inboundApiKey
            },
            groups = parsed.groups.map { group ->
                group.copy(
                    nodes = group.nodes.map { node ->
                        if (isRedactedPlaceholder(node.apiKey)) {
                            val original = originalKeysByNodeId[node.id]
                            if (original != null) node.copy(apiKey = original) else node
                        } else {
                            node
                        }
                    },
                )
            },
        )
        LocalGatewayRepository.validateConfig(merged)?.let { message ->
            return Result.failure(IllegalArgumentException(message))
        }
        return runCatching {
            LocalGatewayHost.saveConfigAndApply(applicationContext, merged)
            configJson()
        }
    }

    override fun exportConfigJson(): String =
        LocalGatewayRepository.exportConfigJson(includeApiKeys = false)

    override fun importConfig(rawJson: String): Result<String> {
        val imported = LocalGatewayRepository.importConfigJson(applicationContext, rawJson)
            .getOrElse { return Result.failure(it) }
        return runCatching {
            LocalGatewayHost.saveConfigAndApply(applicationContext, imported)
            configJson()
        }
    }

    override fun logsJson(): String = buildJsonArray {
        LocalGatewayRepository.logsFlow.value.forEach { log ->
            add(buildJsonObject {
                put("id", log.id)
                put("timestampMs", log.timestampMs)
                put("method", log.method)
                put("path", log.path)
                put("virtualModel", log.virtualModel)
                put("targetNodeName", log.targetNodeName)
                put("statusCode", log.statusCode)
                put("elapsedMs", log.elapsedMs)
                put("isFailover", log.isFailover)
                put("errorMessage", log.errorMessage)
                put("promptTokens", log.promptTokens)
                put("completionTokens", log.completionTokens)
                put("estimatedUsd", log.estimatedUsd)
                put("requestSnippet", log.requestSnippet)
                put("responseSnippet", log.responseSnippet)
            })
        }
    }.toString()

    override fun clearLogs() {
        LocalGatewayRepository.clearLogs()
    }

    override fun usageJson(): String = usageSummaryJson(LocalGatewayUsageStore.currentSummary()).toString()

    override fun clearUsage() {
        LocalGatewayUsageStore.clear(applicationContext)
    }

    override fun providerPresetsJson(): String {
        val presets = BuiltinProviders.PROVIDERS
            .filter { it.id != BuiltinProviders.LOCAL_GATEWAY_ID }
            .map { provider ->
                buildJsonObject {
                    put("id", provider.id)
                    put("name", provider.name)
                    put("protocol", gatewayProtocolForProvider(provider))
                    put("baseUrl", provider.baseUrl)
                    put("models", buildJsonArray {
                        provider.models
                            .map { it.modelId }
                            .filter { it.isNotBlank() }
                            .distinct()
                            .forEach { modelId -> add(JsonPrimitive(modelId)) }
                    })
                }
            }
        val existingProviders = runCatching {
            runBlocking { ProviderRepository.allProviders() }
        }.getOrDefault(emptyList())
            .filter { provider ->
                provider.isEnabled &&
                    provider.id != BuiltinProviders.LOCAL_GATEWAY_ID &&
                    provider.models.any { model -> model.isEnabled }
            }
            .map { provider ->
                buildJsonObject {
                    put("id", provider.id)
                    put("name", provider.name)
                    put("protocol", gatewayProtocolForProvider(provider))
                    put("baseUrl", provider.baseUrl)
                    put("authMode", provider.authMode)
                    put("isOAuth", ProviderAuthModes.isOAuth(provider.authMode))
                    put("models", buildJsonArray {
                        provider.models.filter { it.isEnabled }.forEach { model ->
                            add(buildJsonObject {
                                put("id", model.id)
                                put("name", model.displayName.ifBlank { model.modelId })
                            })
                        }
                    })
                }
            }
        return buildJsonObject {
            put("presets", buildJsonArray { presets.forEach { add(it) } })
            put("existingProviders", buildJsonArray { existingProviders.forEach { add(it) } })
        }.toString()
    }

    override fun addProviders(rawJson: String): Result<String> = runCatching {
        val payload = parseJsonObject(rawJson)
        val mode = payload.stringField("mode").trim().ifEmpty { "custom" }
        when (mode) {
            "custom" -> addCustomProviders(payload)
            "import_eta" -> importEtaProviders(payload)
            else -> throw IllegalArgumentException("不支持的 Provider 添加模式：$mode")
        }
    }

    override fun syncToEtaJson(): Result<String> = runCatching {
        val ctx = applicationContext
        val config = LocalGatewayRepository.currentConfig(ctx)
        val virtualModels = config.groups
            .filter { group -> group.nodes.any { it.enabled } }
            .map { it.virtualModel.trim() }
            .filter { it.isNotBlank() }
            .distinct()
        val status = LocalGatewayRepository.statusFlow.value
        val baseUrl = status.baseUrl.trim().ifEmpty {
            "http://127.0.0.1:${config.preferredPort}/v1"
        }
        runBlocking {
            ProviderRepository.syncLocalGatewayProvider(baseUrl, virtualModels)
        }
        buildJsonObject {
            put("ok", true)
            put("syncedModels", buildJsonArray { virtualModels.forEach { add(JsonPrimitive(it)) } })
        }.toString()
    }

    override fun clearNodeCooldown(rawJson: String): Result<String> = runCatching {
        val nodeId = parseJsonObject(rawJson).stringField("nodeId").trim()
        if (nodeId.isEmpty()) throw IllegalArgumentException("nodeId 不能为空")
        LocalGatewayRepository.clearNodeCooldown(nodeId)
        buildJsonObject { put("ok", true) }.toString()
    }

    override fun resolveRouting(rawJson: String): Result<String> = runCatching {
        val virtualModel = parseJsonObject(rawJson).stringField("virtualModel").trim()
        if (virtualModel.isEmpty()) throw IllegalArgumentException("virtualModel 不能为空")
        val config = LocalGatewayRepository.currentConfig(applicationContext)
        val resolved = resolveRoutingGroup(config.groups, virtualModel)
        val group = resolved?.first
        val nowMs = System.currentTimeMillis()
        buildJsonObject {
            put("ok", true)
            put("virtualModel", virtualModel)
            put("matched", group != null)
            put("matchType", resolved?.second ?: "none")
            if (group == null) {
                put("group", JsonNull)
                put("candidates", buildJsonArray {})
            } else {
                put("group", buildJsonObject {
                    put("virtualModel", group.virtualModel)
                    put("strategy", group.strategy)
                    put("modelAliases", buildJsonArray {
                        group.modelAliases.forEach { add(JsonPrimitive(it)) }
                    })
                    put("nodeCount", group.nodes.size)
                    put("overrideTemperature", group.overrideTemperature?.let { JsonPrimitive(it) } ?: JsonNull)
                    put("overrideMaxTokens", group.overrideMaxTokens?.let { JsonPrimitive(it) } ?: JsonNull)
                    put(
                        "overrideReasoningEffort",
                        group.overrideReasoningEffort?.let { JsonPrimitive(it) } ?: JsonNull,
                    )
                })
                put("candidates", buildJsonArray {
                    group.nodes.forEach { node ->
                        val circuit = LocalGatewayRepository.circuitSnapshot(node.id, nowMs)
                        val quotaDepleted = LocalGatewayQuotaTracker.isDepleted(node.id, nowMs)
                        val status = when {
                            !node.enabled -> "disabled"
                            circuit.state == GatewayCircuitState.OPEN -> "circuit_open"
                            quotaDepleted -> "quota_depleted"
                            else -> "available"
                        }
                        add(buildJsonObject {
                            put("nodeId", node.id)
                            put("name", node.name)
                            put("protocol", node.protocol)
                            put("modelId", node.modelId)
                            put("enabled", node.enabled)
                            put("priority", node.priority)
                            put("weight", node.weight)
                            put("maxQps", node.maxQps)
                            put("maxConcurrent", node.maxConcurrent)
                            put("available", status == "available")
                            put("status", status)
                            put("reason", if (status == "available") JsonNull else JsonPrimitive(status))
                            put("circuitState", circuit.state.name)
                            put("consecutiveFailures", circuit.consecutiveFailures)
                            put("cooldownRemainingMs", circuit.cooldownRemainingMs)
                            put("quotaDepleted", quotaDepleted)
                        })
                    }
                })
            }
        }.toString()
    }

    override fun workBuddySessionsJson(): String {
        val nowMs = System.currentTimeMillis()
        val sessions = runCatching { WorkBuddyAuthStore.listSessions(applicationContext) }
            .getOrDefault(emptyList())
        return buildJsonObject {
            put("sessions", buildJsonArray {
                sessions.forEach { session ->
                    val models = workBuddySessionModels(session)
                    add(buildJsonObject {
                        put("id", session.id)
                        put("site", session.siteId)
                        put("uid", session.uid)
                        put("label", session.nickname.trim().ifBlank { session.uid })
                        put("expiresAtMs", session.expiresAtMs)
                        put("expired", session.expiresAtMs > 0L && session.expiresAtMs <= nowMs)
                        put("modelCount", models.size)
                        put("models", buildJsonArray { models.forEach { add(JsonPrimitive(it)) } })
                    })
                }
            })
        }.toString()
    }

    override fun startWorkBuddyAuth(rawJson: String): Result<String> = runCatching {
        val payload = parseJsonObject(rawJson)
        val siteRaw = payload.stringField("site").trim()
        val site = resolveWorkBuddySite(siteRaw)
            ?: throw IllegalArgumentException("未知的 WorkBuddy 站点：$siteRaw（仅支持 CN / AI）")
        val ctx = applicationContext
        val pending = runBlocking { WorkBuddyAuthClient.startBrowserAuth(site) }
        val pendingId = UUID.randomUUID().toString()
        updateWorkBuddyAuthState(
            pendingId,
            WorkBuddyAuthPollState(
                status = "pending",
                message = "等待用户在浏览器中完成授权登录",
            ),
        )
        workBuddyAuthScope.launch {
            runCatching {
                WorkBuddyAuthClient.pollAuthResult(pending)
            }.fold(
                onSuccess = { session ->
                    runCatching {
                        WorkBuddyAuthStore.upsertSession(ctx, session)
                        syncWorkBuddySessionToGateway(ctx, session)
                    }.fold(
                        onSuccess = { syncResult ->
                            updateWorkBuddyAuthState(
                                pendingId,
                                WorkBuddyAuthPollState(
                                    status = "success",
                                    message = "登录成功，已同步 ${syncResult.modelCount} 个模型到原生网关",
                                    sessionId = session.id,
                                    modelCount = syncResult.modelCount,
                                ),
                            )
                        },
                        onFailure = { failure ->
                            updateWorkBuddyAuthState(
                                pendingId,
                                WorkBuddyAuthPollState(
                                    status = "error",
                                    message = "登录成功，但保存或同步到原生网关失败：" +
                                        (failure.message?.takeIf { it.isNotBlank() } ?: "未知错误"),
                                    sessionId = session.id,
                                    modelCount = 0,
                                ),
                            )
                        },
                    )
                },
                onFailure = { failure ->
                    updateWorkBuddyAuthState(
                        pendingId,
                        WorkBuddyAuthPollState(
                            status = "error",
                            message = failure.message?.takeIf { it.isNotBlank() } ?: "WorkBuddy 登录失败",
                        ),
                    )
                },
            )
        }
        buildJsonObject {
            put("pendingId", pendingId)
            put("authUrl", pending.authUrl)
            put("site", site.name)
        }.toString()
    }

    override fun workBuddyAuthStatusJson(pendingId: String): String {
        val key = pendingId.trim()
        val state = if (key.isEmpty()) null else workBuddyAuthStates[key]
        return buildJsonObject {
            if (state == null) {
                put("status", "not_found")
                put("message", "未找到对应的 WorkBuddy 登录会话")
                put("sessionId", "")
                put("modelCount", 0)
            } else {
                put("status", state.status)
                put("message", state.message)
                put("sessionId", state.sessionId)
                put("modelCount", state.modelCount)
            }
        }.toString()
    }

    override fun refreshWorkBuddySession(rawJson: String): Result<String> = runCatching {
        val sessionId = parseJsonObject(rawJson).stringField("sessionId").trim()
        if (sessionId.isEmpty()) throw IllegalArgumentException("sessionId 不能为空")
        val ctx = applicationContext
        val session = WorkBuddyAuthStore.getSession(ctx, sessionId)
            ?: throw IllegalArgumentException("未找到 WorkBuddy 会话：$sessionId")
        val refreshed = runBlocking { WorkBuddyAuthClient.refreshSession(session) }
        val saved = WorkBuddyAuthStore.upsertSession(ctx, refreshed)
        buildJsonObject {
            put("ok", true)
            put("sessionId", saved.id)
            put("expiresAtMs", saved.expiresAtMs)
            put("modelCount", workBuddySessionModels(saved).size)
        }.toString()
    }

    override fun syncWorkBuddySession(rawJson: String): Result<String> = runCatching {
        val sessionId = parseJsonObject(rawJson).stringField("sessionId").trim()
        if (sessionId.isEmpty()) throw IllegalArgumentException("sessionId 不能为空")
        val ctx = applicationContext
        val session = WorkBuddyAuthStore.getSession(ctx, sessionId)
            ?: throw IllegalArgumentException("未找到 WorkBuddy 会话：$sessionId")
        val result = runBlocking { syncWorkBuddySessionToGateway(ctx, session) }
        buildJsonObject {
            put("ok", true)
            put("sessionId", session.id)
            put("modelCount", result.modelCount)
            put("virtualModels", buildJsonArray {
                result.virtualModels.forEach { add(JsonPrimitive(it)) }
            })
        }.toString()
    }

    override fun deleteWorkBuddySession(rawJson: String): Result<String> = runCatching {
        val sessionId = parseJsonObject(rawJson).stringField("sessionId").trim()
        if (sessionId.isEmpty()) throw IllegalArgumentException("sessionId 不能为空")
        WorkBuddyAuthStore.deleteSession(applicationContext, sessionId)
        buildJsonObject {
            put("ok", true)
            put("sessionId", sessionId)
        }.toString()
    }

    private fun addCustomProviders(payload: JsonObject): String {
        val name = payload.stringField("name").trim()
        if (name.isEmpty()) throw IllegalArgumentException("name 不能为空")
        val protocol = payload.stringField("protocol").trim().lowercase(Locale.ROOT)
            .ifEmpty { PROTOCOL_OPENAI }
        if (protocol !in SUPPORTED_PROTOCOLS) {
            throw IllegalArgumentException("不支持的协议：$protocol")
        }
        val baseUrl = payload.stringField("baseUrl").trim().trimEnd('/')
        if (baseUrl.isEmpty()) throw IllegalArgumentException("baseUrl 不能为空")
        if (!baseUrl.startsWith("http://") && !baseUrl.startsWith("https://")) {
            throw IllegalArgumentException("baseUrl 必须是 http(s) 链接：$baseUrl")
        }
        val models = payload.stringArrayField("models").distinct()
        if (models.isEmpty()) throw IllegalArgumentException("models 不能为空")
        val apiKey = payload.stringField("apiKey").trim()
        val strategy = payload.stringField("strategy").trim().lowercase(Locale.ROOT)
            .ifEmpty { STRATEGY_FAILOVER }
        if (strategy !in SUPPORTED_STRATEGIES) {
            throw IllegalArgumentException("不支持的路由策略：$strategy")
        }
        val createPerModelGroup = payload.booleanField("createPerModelGroup", default = true)
        val joinAutoGroup = payload.booleanField("joinAutoGroup", default = true)
        val ctx = applicationContext
        val current = LocalGatewayRepository.currentConfig(ctx)
        val groups = current.groups.toMutableList()
        if (createPerModelGroup) {
            models.forEach { modelId ->
                val node = GatewayUpstreamNode(
                    id = ProviderRepository.newId(),
                    name = "$name · $modelId",
                    baseUrl = baseUrl,
                    apiKey = apiKey,
                    modelId = modelId,
                    protocol = protocol,
                    enabled = true,
                    priority = 0,
                )
                appendNodeToGroup(groups, virtualModel = modelId, node = node, strategy = strategy)
            }
        }
        if (joinAutoGroup) {
            models.forEachIndexed { index, modelId ->
                val node = GatewayUpstreamNode(
                    id = ProviderRepository.newId(),
                    name = "$name · $modelId",
                    baseUrl = baseUrl,
                    apiKey = apiKey,
                    modelId = modelId,
                    protocol = protocol,
                    enabled = true,
                    priority = index,
                )
                appendNodeToGroup(groups, virtualModel = AUTO_GROUP, node = node, strategy = strategy)
            }
        }
        LocalGatewayHost.saveConfigAndApply(ctx, current.copy(groups = groups))
        return configJson()
    }

    private fun importEtaProviders(payload: JsonObject): String {
        val providerIds = payload.stringArrayField("providerIds").distinct()
        if (providerIds.isEmpty()) throw IllegalArgumentException("providerIds 不能为空")
        val joinAutoGroup = payload.booleanField("joinAutoGroup", default = false)
        val ctx = applicationContext
        val allProviders = runCatching {
            runBlocking { ProviderRepository.allProviders() }
        }.getOrElse { failure ->
            throw IllegalStateException(
                "读取 Provider 失败：" +
                    (failure.message?.takeIf { it.isNotBlank() } ?: failure.javaClass.simpleName),
            )
        }
        val selected = allProviders.filter { provider ->
            provider.id in providerIds && provider.isEnabled
        }
        if (selected.isEmpty()) throw IllegalArgumentException("未找到匹配的 Provider")
        val nodes = importableGatewayNodes(selected)
        if (nodes.isEmpty()) throw IllegalArgumentException("所选 Provider 没有可用模型")
        val current = LocalGatewayRepository.currentConfig(ctx)
        val groups = current.groups.toMutableList()
        nodes.forEach { node ->
            upsertWorkBuddyNode(groups, virtualModel = node.modelId, node = node)
        }
        if (joinAutoGroup) {
            nodes.forEachIndexed { index, node ->
                upsertWorkBuddyNode(
                    groups,
                    virtualModel = AUTO_GROUP,
                    node = node.copy(id = ProviderRepository.newId(), priority = index),
                )
            }
        }
        LocalGatewayHost.saveConfigAndApply(ctx, current.copy(groups = groups))
        return configJson()
    }

    private fun appendNodeToGroup(
        groups: MutableList<GatewayRouteGroup>,
        virtualModel: String,
        node: GatewayUpstreamNode,
        strategy: String,
    ) {
        val groupIndex = groups.indexOfFirst { it.virtualModel == virtualModel }
        if (groupIndex < 0) {
            groups += GatewayRouteGroup(
                virtualModel = virtualModel,
                strategy = strategy,
                nodes = listOf(node),
            )
            return
        }
        val group = groups[groupIndex]
        val existingIndex = group.nodes.indexOfFirst { existing ->
            existing.id == node.id ||
                (existing.protocol == node.protocol &&
                    existing.baseUrl == node.baseUrl &&
                    existing.apiKey == node.apiKey &&
                    existing.modelId == node.modelId)
        }
        val updatedNodes = if (existingIndex >= 0) {
            group.nodes.mapIndexed { index, existing ->
                if (index == existingIndex) {
                    node.copy(id = existing.id, enabled = existing.enabled)
                } else {
                    existing
                }
            }
        } else {
            group.nodes + node
        }
        groups[groupIndex] = group.copy(nodes = updatedNodes)
    }

    private fun resolveWorkBuddySite(raw: String): WorkBuddySite? {
        val normalized = raw.trim()
        if (normalized.isEmpty()) return null
        WorkBuddySite.entries
            .firstOrNull { it.name.equals(normalized, ignoreCase = true) }
            ?.let { return it }
        return WorkBuddySite.fromId(normalized.lowercase(Locale.ROOT))
    }

    private fun updateWorkBuddyAuthState(pendingId: String, state: WorkBuddyAuthPollState) {
        synchronized(workBuddyAuthStates) {
            val createdAt = workBuddyAuthStates[pendingId]?.createdAtMs ?: state.createdAtMs
            workBuddyAuthStates[pendingId] = state.copy(createdAtMs = createdAt)
            if (workBuddyAuthStates.size > MAX_WORKBUDDY_AUTH_STATES) {
                workBuddyAuthStates.entries
                    .sortedBy { it.value.createdAtMs }
                    .take(workBuddyAuthStates.size - MAX_WORKBUDDY_AUTH_STATES)
                    .forEach { entry -> workBuddyAuthStates.remove(entry.key, entry.value) }
            }
        }
    }

    private fun resolveRoutingGroup(
        groups: List<GatewayRouteGroup>,
        virtualModel: String,
    ): Pair<GatewayRouteGroup, String>? {
        if (virtualModel.isEmpty()) return null
        groups.firstOrNull { it.virtualModel == virtualModel }?.let { return it to "exact" }
        groups.firstOrNull { group -> group.modelAliases.any { it == virtualModel } }
            ?.let { return it to "alias" }
        wildcardRoutingGroup(groups, virtualModel)?.let { return it to "wildcard" }
        groups.firstOrNull { group ->
            group.nodes.any { it.id == virtualModel || it.name == virtualModel }
        }?.let { return it to "direct" }
        groups.firstOrNull { group -> group.nodes.any { it.enabled } }
            ?.let { return it to "fallback" }
        return null
    }

    private fun wildcardRoutingGroup(
        groups: List<GatewayRouteGroup>,
        model: String,
    ): GatewayRouteGroup? {
        var best: GatewayRouteGroup? = null
        var bestScore = -1
        groups.forEach { group ->
            val patterns = ArrayList<String>(group.modelAliases.size + 1)
            patterns.add(group.virtualModel)
            patterns.addAll(group.modelAliases)
            patterns.forEach { pattern ->
                val score = wildcardRoutingScore(pattern, model) ?: return@forEach
                if (score > bestScore) {
                    bestScore = score
                    best = group
                }
            }
        }
        return best
    }

    private fun wildcardRoutingScore(pattern: String, model: String): Int? {
        val firstStar = pattern.indexOf('*')
        if (firstStar < 0) return null
        val prefix = pattern.substring(0, firstStar)
        val suffix = pattern.substring(pattern.lastIndexOf('*') + 1)
        if (!model.startsWith(prefix) || !model.endsWith(suffix)) return null
        if (model.length < prefix.length + suffix.length) return null
        return prefix.length + suffix.length
    }

    private fun parseJsonObject(rawJson: String): JsonObject {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) throw IllegalArgumentException("请求体不能为空")
        return runCatching { json.parseToJsonElement(trimmed).jsonObject }
            .getOrElse { failure ->
                throw IllegalArgumentException(
                    "请求 JSON 解析失败：" +
                        (failure.message?.takeIf { it.isNotBlank() } ?: failure.javaClass.simpleName),
                )
            }
    }

    private fun JsonObject.stringField(key: String): String =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull ?: ""

    private fun JsonObject.booleanField(key: String, default: Boolean): Boolean =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.booleanOrNull ?: default

    private fun JsonObject.stringArrayField(key: String): List<String> {
        val array = this[key] as? JsonArray ?: return emptyList()
        return array.mapNotNull { element ->
            (element as? JsonPrimitive)
                ?.takeIf { it !is JsonNull }
                ?.contentOrNull
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        }
    }

    private fun encodeRedactedConfig(config: LocalGatewayConfig): String {
        val redacted = config.copy(
            inboundApiKey = if (config.inboundApiKey.isNotEmpty()) REDACTED_SECRET else "",
            groups = config.groups.map { group ->
                group.copy(
                    nodes = group.nodes.map { node ->
                        if (LocalGatewayRepository.isStaticApiKeyNode(node) && node.apiKey.isNotEmpty()) {
                            node.copy(apiKey = REDACTED_SECRET)
                        } else {
                            node
                        }
                    },
                )
            },
        )
        val base = json.encodeToJsonElement(LocalGatewayConfig.serializer(), redacted) as JsonObject
        val payload = JsonObject(
            base + ("hasInboundApiKey" to JsonPrimitive(config.inboundApiKey.isNotEmpty())),
        )
        return payload.toString()
    }

    /** 前端回传的脱敏占位符（`***` 或全星号串）；普通空串表示用户主动清空，不触发回填。 */
    private fun isRedactedPlaceholder(value: String): Boolean {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed == REDACTED_SECRET) return true
        return trimmed.all { it == '*' }
    }

    private fun circuitSnapshotJson(snapshot: GatewayNodeCircuitSnapshot): JsonObject = buildJsonObject {
        put("state", snapshot.state.name)
        put("consecutiveFailures", snapshot.consecutiveFailures)
        put("cooldownRemainingMs", snapshot.cooldownRemainingMs)
    }

    private fun quotaStateJson(state: GatewayQuotaState, nowMs: Long): JsonObject = buildJsonObject {
        put("nodeId", state.nodeId)
        put("remainingRequests", state.remainingRequests)
        put("remainingTokens", state.remainingTokens)
        put("limitRequests", state.limitRequests)
        put("limitTokens", state.limitTokens)
        put("resetRequestsAtMs", state.resetRequestsAtMs)
        put("resetTokensAtMs", state.resetTokensAtMs)
        put("retryAfterAtMs", state.retryAfterAtMs)
        put("observedAtMs", state.observedAtMs)
        put("depleted", state.isDepleted(nowMs))
        put("cooldownRemainingMs", state.cooldownRemainingMs(nowMs))
    }

    private fun usageSummaryJson(summary: GatewayUsageSummary): JsonObject = buildJsonObject {
        put("totalRequests", summary.totalRequests)
        put("totalPromptTokens", summary.totalPromptTokens)
        put("totalCompletionTokens", summary.totalCompletionTokens)
        put("totalEstimatedUsd", summary.totalEstimatedUsd)
        put("byModel", buildJsonArray {
            summary.byModel.forEach { entry ->
                add(buildJsonObject {
                    put("model", entry.model)
                    put("requests", entry.requests)
                    put("promptTokens", entry.promptTokens)
                    put("completionTokens", entry.completionTokens)
                    put("estimatedUsd", entry.estimatedUsd)
                })
            }
        })
        put("hourlyTrend", buildJsonArray {
            summary.hourlyTrend.forEach { bucket -> add(usageBucketJson(bucket)) }
        })
        put("dailyTrend", buildJsonArray {
            summary.dailyTrend.forEach { bucket -> add(usageBucketJson(bucket)) }
        })
    }

    private fun usageBucketJson(bucket: GatewayUsageBucket): JsonObject = buildJsonObject {
        put("bucketStartMs", bucket.bucketStartMs)
        put("label", bucket.label)
        put("requests", bucket.requests)
        put("promptTokens", bucket.promptTokens)
        put("completionTokens", bucket.completionTokens)
        put("estimatedUsd", bucket.estimatedUsd)
    }

    private companion object {
        const val REDACTED_SECRET = "***"
        const val MAX_WORKBUDDY_AUTH_STATES = 20
        const val AUTO_GROUP = "magpie-auto"
        const val PROTOCOL_OPENAI = "openai"
        const val STRATEGY_FAILOVER = "failover"
        val SUPPORTED_PROTOCOLS = setOf("openai", "anthropic", "gemini", "workbuddy")
        val SUPPORTED_STRATEGIES = setOf("failover", "round_robin", "weighted")
    }
}
