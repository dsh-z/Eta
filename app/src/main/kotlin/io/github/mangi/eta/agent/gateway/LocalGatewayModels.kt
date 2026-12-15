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
    /**
     * 认证方式：
     * - `""`：静态 Key（或 WorkBuddy 等由 `protocol` 决定）；
     * - `"openai_chatgpt"`：复用 `ProviderCredentialRepository` 的 Codex OAuth 凭证，此时 [apiKey] 存 `providerId`；
     * - `"xai_grok"`：复用 `ProviderCredentialRepository` 的 Grok OAuth 凭证，此时 [apiKey] 存 `providerId`。
     */
    val authMode: String = "",
    /** 加权调度（`strategy = "weighted"`）时的相对权重，越大越常被选中。 */
    val weight: Int = 1,
    /** 每节点 QPS 上限；`0` 表示不限制。 */
    val maxQps: Int = 0,
    /** 每节点并发上限；`0` 表示不限制。 */
    val maxConcurrent: Int = 0,
)

/**
 * 对外暴露的虚拟模型路由组。
 *
 * [strategy] 支持：
 * - `"failover"`：按 [GatewayUpstreamNode.priority] 顺序做故障转移；
 * - `"round_robin"`：在候选节点间轮询，原子计数器决定本次的首节点；
 * - `"weighted"`：按 [GatewayUpstreamNode.weight] 做平滑加权轮询。
 *
 * 匹配优先级：`virtualModel` 精确匹配 → `modelAliases` 精确匹配 → 通配符
 * （`virtualModel` / `modelAliases` 中的 `*`，最长前缀优先）→ 节点 id/name 直连 → 首个可用分组兜底。
 */
@Serializable
internal data class GatewayRouteGroup(
    /** 对外暴露的虚拟模型名，例如 `"magpie-auto"`；可含 `*` 作为通配符。 */
    val virtualModel: String,
    val strategy: String = "failover",
    val nodes: List<GatewayUpstreamNode> = emptyList(),
    /** 对外暴露的别名列表，与 [virtualModel] 一样支持精确匹配与 `*` 通配符。 */
    val modelAliases: List<String> = emptyList(),
    /** 命中该分组时透传给上游的 temperature 覆写；`null` 表示沿用请求原值。 */
    val overrideTemperature: Double? = null,
    /** 命中该分组时透传给上游的 max_tokens 覆写；`null` 表示沿用请求原值。 */
    val overrideMaxTokens: Int? = null,
    /** 命中该分组时透传给上游的 reasoning_effort 覆写；`null` 表示沿用请求原值。 */
    val overrideReasoningEffort: String? = null,
)

/**
 * 节点熔断状态。
 *
 * - [CLOSED]：正常放行；
 * - [OPEN]：连续失败后进入退避期，候选列表会剔除该节点；
 * - [HALF_OPEN]：退避到期，仅放行 1 个探测请求，成功转 [CLOSED]，失败重回 [OPEN] 并翻倍退避。
 */
internal enum class GatewayCircuitState { CLOSED, OPEN, HALF_OPEN }

/** 节点熔断快照，供 UI 与探测逻辑读取。 */
internal data class GatewayNodeCircuitSnapshot(
    val state: GatewayCircuitState,
    /** 当前连续失败次数；进入 [GatewayCircuitState.CLOSED] 后清零。 */
    val consecutiveFailures: Int,
    /** 距离冷却到期的剩余毫秒数；非 [GatewayCircuitState.OPEN] 状态为 `0`。 */
    val cooldownRemainingMs: Long,
)

/** 网关的完整可持久化配置。 */
@Serializable
internal data class LocalGatewayConfig(
    /** 默认随软件启动即启动网关。 */
    val autoStart: Boolean = true,
    val preferredPort: Int = 3425,
    val groups: List<GatewayRouteGroup> = emptyList(),
    val cooldownSeconds: Int = 30,
    /** 是否监听局域网网卡（`0.0.0.0`）；`false` 时只绑 `127.0.0.1`。 */
    val bindLan: Boolean = false,
    /**
     * 入站鉴权 Key：非空时要求客户端携带 `Authorization: Bearer <key>`。
     *
     * 属于敏感信息，导出配置时默认脱敏为空串。
     */
    val inboundApiKey: String = "",
    /** 是否把请求/响应正文片段写进审计日志；默认关闭，避免日志占满内存。 */
    val captureAuditBody: Boolean = false,
    /** 是否按最近一次探活延迟优选同优先级节点；默认关闭以兼容旧配置。 */
    val preferFastestProbe: Boolean = false,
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
    /** 上游返回的输入（prompt）Token 数；未知时为 `0`。 */
    val promptTokens: Int = 0,
    /** 上游返回的输出（completion）Token 数；未知时为 `0`。 */
    val completionTokens: Int = 0,
    /** 按模型定价估算的美元费用；无定价或未知时为 `0.0`。 */
    val estimatedUsd: Double = 0.0,
    /** 请求正文片段；仅当 `captureAuditBody` 打开时才有值。 */
    val requestSnippet: String? = null,
    /** 响应正文片段；仅当 `captureAuditBody` 打开时才有值。 */
    val responseSnippet: String? = null,
)

/**
 * 单个模型的累计用量。
 *
 * Token / 费用用 [Long] / [Double] 累计，避免长时间运行后 `Int` 溢出。
 */
@Serializable
internal data class GatewayUsageEntry(
    val model: String,
    val requests: Long = 0L,
    val promptTokens: Long = 0L,
    val completionTokens: Long = 0L,
    val estimatedUsd: Double = 0.0,
)

/** 用量趋势分桶：按小时或按天聚合请求数 / Token / 估算费用。 */
@Serializable
internal data class GatewayUsageBucket(
    val bucketStartMs: Long,
    val label: String,
    val requests: Long = 0L,
    val promptTokens: Long = 0L,
    val completionTokens: Long = 0L,
    val estimatedUsd: Double = 0.0,
)

/** 网关用量的全局汇总；[byModel] 按请求数降序、同数量按模型名升序，保证展示稳定。 */
internal data class GatewayUsageSummary(
    val totalRequests: Long = 0L,
    val totalPromptTokens: Long = 0L,
    val totalCompletionTokens: Long = 0L,
    val totalEstimatedUsd: Double = 0.0,
    val byModel: List<GatewayUsageEntry> = emptyList(),
    /** 最近 24 小时按小时分桶，按时间升序。 */
    val hourlyTrend: List<GatewayUsageBucket> = emptyList(),
    /** 最近 7 天按天分桶，按时间升序。 */
    val dailyTrend: List<GatewayUsageBucket> = emptyList(),
)

/** 单节点连通性探测结果，供设置页「测试」按钮与批量探测展示。 */
internal data class GatewayNodeProbeResult(
    val nodeId: String,
    val nodeName: String,
    val ok: Boolean,
    val statusCode: Int,
    val latencyMs: Long,
    val errorMessage: String? = null,
)

/** 网关运行态快照，供 UI 与阶段 2 的启停控制读取。 */
internal data class LocalGatewayRuntimeStatus(
    val running: Boolean = false,
    val port: Int = 3425,
    /**
     * 用户配置的目标端口（`config.preferredPort`）。
     *
     * 与 [port]（实际绑定端口）区分：[running] 为 `true` 且 `requestedPort > 0 && port != requestedPort`
     * 时说明首选端口被占用、网关顺延到了其它端口，控制台 UI 可据此提示端口变更；
     * 未启动过或旧数据缺省为 `0`，表示没有可比对的目标端口。
     */
    val requestedPort: Int = 0,
    val baseUrl: String = "http://127.0.0.1:3425/v1",
    val totalRequests: Long = 0L,
    val failoverCount: Long = 0L,
    val lastError: String? = null,
)
