package io.github.mangi.eta.agent.gateway

import kotlinx.serialization.Serializable

/**
 * 本地原生网关的数据模型。
 *
 * 设计约束：本文件保持纯 JVM（不引用 Android / OkHttp / Room），
 * 让路由、冷却与序列化逻辑都能被普通 JVM / Robolectric 单测直接覆盖。
 * 配置持久化由 [LocalGatewayRepository] 负责，格式变化只影响 JSON，不涉及 Room 迁移。
 */

/**
 * 一条上游渠道节点。
 *
 * [baseUrl] 指向协议根地址（例如 `https://api.openai.com/v1`），
 * [modelId] 是真正发给上游的模型 ID，与对外暴露的虚拟模型名解耦。
 */
@Serializable
internal data class GatewayUpstreamNode(
    val id: String,
    val name: String,
    val baseUrl: String,
    val apiKey: String,
    val modelId: String,
    /** `"openai"` / `"anthropic"` / `"workbuddy"` / `"gemini"`。 */
    val protocol: String = "openai",
    val enabled: Boolean = true,
    /** 越小越优先。 */
    val priority: Int = 0,
)

/**
 * 对外暴露的虚拟模型路由组。
 *
 * [strategy] 支持：
 * - `"failover"`：按 [GatewayUpstreamNode.priority] 顺序做故障转移；
 * - `"round_robin"`：在候选节点间轮询，原子计数器决定本次的首节点。
 */
@Serializable
internal data class GatewayRouteGroup(
    /** 对外暴露的虚拟模型名，例如 `"magpie-auto"`。 */
    val virtualModel: String,
    val strategy: String = "failover",
    val nodes: List<GatewayUpstreamNode> = emptyList(),
)

/** 网关的完整可持久化配置。 */
@Serializable
internal data class LocalGatewayConfig(
    /** 默认随软件启动即启动网关。 */
    val autoStart: Boolean = true,
    val preferredPort: Int = 3425,
    val groups: List<GatewayRouteGroup> = emptyList(),
    val cooldownSeconds: Int = 30,
)

/** 单次请求日志；只在内存中保留最近若干条，不落盘。 */
internal data class GatewayRequestLog(
    val id: String,
    val timestampMs: Long,
    val method: String,
    val path: String,
    val virtualModel: String,
    val targetNodeName: String,
    val statusCode: Int,
    val elapsedMs: Long,
    val isFailover: Boolean = false,
    val errorMessage: String? = null,
)

/** 网关运行态快照，供 UI 与阶段 2 的启停控制读取。 */
internal data class LocalGatewayRuntimeStatus(
    val running: Boolean = false,
    val port: Int = 3425,
    val baseUrl: String = "http://127.0.0.1:3425/v1",
    val totalRequests: Long = 0L,
    val failoverCount: Long = 0L,
    val lastError: String? = null,
)
