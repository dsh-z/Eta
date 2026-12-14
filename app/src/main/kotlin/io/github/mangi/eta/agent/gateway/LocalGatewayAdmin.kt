package io.github.mangi.eta.agent.gateway

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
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
    }

    private companion object {
        const val REDACTED_SECRET = "***"
    }
}
