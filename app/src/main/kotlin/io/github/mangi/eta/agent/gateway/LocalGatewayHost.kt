package io.github.mangi.eta.agent.gateway

import android.content.Context
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.data.repository.ProviderCredentialRepository
import io.github.mangi.eta.data.repository.TokenUsageAnalyticsRepository
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * 本地原生网关的进程内生命周期宿主。
 *
 * 职责边界：
 * - 只负责「何时创建 / 关闭 [LocalGatewayServer]」，路由与冷却仍由 [LocalGatewayRepository] 决定；
 * - 所有启停入口都在对象锁内串行执行，避免设置页、启动钩子并发触发时重复绑定端口；
 * - 绑定失败等异常一律落成 [LocalGatewayRuntimeStatus.lastError]，不允许异常冒泡到 App 启动流程。
 *
 * 运行态通过 [LocalGatewayRepository.statusFlow] 暴露给控制台 UI；请求统计只保存在内存中，
 * 进程重启后归零，与仓库里刻意易失的冷却状态保持同一生命周期。
 */
internal object LocalGatewayHost {
    private const val DEFAULT_PORT = 3425
    private const val LOOPBACK_HOST = "127.0.0.1"
    private const val LAN_BIND_ADDRESS = "0.0.0.0"
    private const val WEB_CONSOLE_ASSET = "gateway/index.html"

    /** Web 管理后台静态外壳 HTML 的进程内缓存；资产缺失时保持 null。 */
    @Volatile
    private var webConsoleHtmlCache: String? = null

    /** 当前持有监听的服务器；`null` 表示未运行。所有访问都在对象锁内。 */
    private var server: LocalGatewayServer? = null

    /**
     * 服务器实例代数。
     *
     * 旧实例关闭后仍可能有回调在飞行中，用代数把迟到的请求日志挡掉，
     * 避免重启后新实例的计数被上一代请求污染。
     */
    private var generation = 0L

    private var boundPort = DEFAULT_PORT
    private var boundHost = LOOPBACK_HOST
    private var totalRequests = 0L
    private var failoverCount = 0L
    private var lastError: String? = null

    private val _probeResults = MutableStateFlow<Map<String, GatewayNodeProbeResult>>(emptyMap())

    /** 最近一次主动探活结果，按节点 id 索引。 */
    val probeResultsFlow: StateFlow<Map<String, GatewayNodeProbeResult>> = _probeResults.asStateFlow()

    /** 网关专用运行控制器：只用于 OAuth 令牌获取时的取消检查，随服务器实例创建与取消。 */
    private var credentialRunController: AgentRunController? = null

    /** 进程内按节点维度的本地限流器（QPS 滑动窗口 + 并发槽位），随 stop/restart 清空。 */
    private val rateLimiter = LocalGatewayRateLimiter()

    /**
     * App 启动或回到前台时调用。
     *
     * 只有配置允许自动启动且当前未运行时才会真正监听；已经被手动启动的实例不会被重复创建。
     * 读取配置或绑定端口的任何失败都会写入运行态错误，并且不抛出异常。
     */
    @Synchronized
    fun ensureStarted(context: Context) {
        try {
            initDependencies(context)
            val config = LocalGatewayRepository.currentConfig(context)
            if (!config.autoStart || server != null) return
            startLocked(config, context)
        } catch (failure: Throwable) {
            failLocked(failure, attemptedPort = null)
        }
    }

    /** 控制台「启动」按钮；忽略 [LocalGatewayConfig.autoStart]，手动操作始终优先。 */
    @Synchronized
    fun startNow(context: Context) {
        if (server != null) {
            publishStatus()
            return
        }
        var attemptedPort: Int? = null
        try {
            initDependencies(context)
            val config = LocalGatewayRepository.currentConfig(context)
            attemptedPort = config.preferredPort
            startLocked(config, context)
        } catch (failure: Throwable) {
            failLocked(failure, attemptedPort)
        }
    }

    /** 控制台「停止」按钮；重复调用安全，关闭异常同样只记录到运行态。 */
    @Synchronized
    fun stop() {
        val current = server
        server = null
        generation += 1
        cancelCredentialControllerLocked()
        val closeFailure = current?.let { instance ->
            runCatching { instance.close() }.exceptionOrNull()
        }
        rateLimiter.reset()
        lastError = closeFailure?.toErrorMessage()
        publishStatus()
    }

    /** 控制台「重启」按钮；先关闭旧实例再按当前配置重新绑定，自动启动开关不参与判断。 */
    @Synchronized
    fun restart(context: Context) {
        closeLocked()
        var attemptedPort: Int? = null
        try {
            initDependencies(context)
            val config = LocalGatewayRepository.currentConfig(context)
            attemptedPort = config.preferredPort
            startLocked(config, context)
        } catch (failure: Throwable) {
            failLocked(failure, attemptedPort)
        }
    }

    /** 调用方必须持有对象锁。[context] 供 WorkBuddy 会话存取使用。 */
    private fun startLocked(config: LocalGatewayConfig, context: Context) {
        val requestGeneration = generation + 1
        generation = requestGeneration
        val cooldownMs = config.cooldownSeconds.coerceAtLeast(0) * 1000L

        val configContext = context.applicationContext
        val runController = AgentRunController()
        credentialRunController = runController
        val nextServer = LocalGatewayServer(
            bindAddress = if (config.bindLan) LAN_BIND_ADDRESS else LOOPBACK_HOST,
            port = config.preferredPort,
            candidateProvider = { virtualModel ->
                val selected = LocalGatewayRepository.selectCandidateNodes(virtualModel)
                // 优先避开配额头判定已耗尽的节点；若全部耗尽则仍按原顺序兜底尝试。
                selected.filterNot { LocalGatewayQuotaTracker.isDepleted(it.id) }.ifEmpty { selected }
            },
            virtualModelsProvider = {
                LocalGatewayRepository.currentConfig().groups
                    .map { it.virtualModel }
                    .filter { it.isNotBlank() }
                    .distinct()
            },
            onNodeResult = { nodeId, success ->
                if (success) {
                    LocalGatewayRepository.clearNodeCooldown(nodeId)
                } else {
                    LocalGatewayRepository.markNodeFailed(nodeId, cooldownMs)
                }
            },
            onRequestLog = { log ->
                val enriched = if (log.promptTokens > 0 || log.completionTokens > 0) {
                    val estimatedUsd = runCatching {
                        runBlocking {
                            TokenUsageAnalyticsRepository.estimateSingleModelCost(
                                context = configContext,
                                apiModelId = log.virtualModel,
                                inputTokens = log.promptTokens.coerceAtLeast(0).toLong(),
                                outputTokens = log.completionTokens.coerceAtLeast(0).toLong(),
                            ).estimatedUsd
                        }
                    }.getOrNull()
                    if (estimatedUsd != null) log.copy(estimatedUsd = estimatedUsd) else log
                } else {
                    log
                }
                recordRequest(enriched, requestGeneration)
            },
            workBuddySessionProvider = { sessionId ->
                WorkBuddyAuthStore.getSession(configContext, sessionId)
            },
            onWorkBuddyRefresh = { session ->
                runCatching {
                    runBlocking {
                        WorkBuddyAuthClient.refreshSession(session)
                            .also { WorkBuddyAuthStore.upsertSession(configContext, it) }
                    }
                }.getOrNull()
            },
            oauthTokenProvider = { providerId, authMode, rejectedToken ->
                // 仅检查网关运行中/未取消；实际刷新与凭证持久化仍由 ProviderCredentialRepository 负责。
                if (server == null || runController.isCancelled) {
                    null
                } else {
                    runCatching {
                        runBlocking {
                            ProviderCredentialRepository.accessToken(
                                providerId,
                                authMode,
                                runController,
                                rejectedToken,
                            )
                        }
                    }.getOrNull()
                }
            },
            onQuotaObserved = { nodeId, headers ->
                LocalGatewayQuotaTracker.observe(nodeId, headers)
            },
            routeGroupProvider = { virtualModel ->
                LocalGatewayRepository.resolveRouteGroup(virtualModel)
            },
            tryAcquireNode = { node ->
                // tryAcquireProbe 只在 HALF_OPEN 时返回 true（并占用唯一探测名额）；
                // CLOSED 节点直接放行到本地限流，OPEN 节点一律拒绝。
                val state = LocalGatewayRepository.circuitSnapshot(node.id).state
                val probeAcquired = when (state) {
                    GatewayCircuitState.HALF_OPEN -> LocalGatewayRepository.tryAcquireProbe(node.id)
                    GatewayCircuitState.CLOSED, GatewayCircuitState.OPEN -> false
                }
                val circuitAllows = state == GatewayCircuitState.CLOSED || probeAcquired
                if (!circuitAllows) {
                    false
                } else if (rateLimiter.tryAcquire(node)) {
                    true
                } else {
                    // 本地限流拒绝时请求不会发出，必须立即回滚 HALF_OPEN 探测名额。
                    if (probeAcquired) {
                        LocalGatewayRepository.releaseProbe(node.id)
                    }
                    false
                }
            },
            releaseNode = { nodeId ->
                rateLimiter.release(nodeId)
            },
            inboundApiKeyProvider = {
                LocalGatewayRepository.currentConfig().inboundApiKey
            },
            captureAuditBodyProvider = {
                LocalGatewayRepository.currentConfig().captureAuditBody
            },
            allNodesProvider = { allGatewayNodes() },
            onUsageRecorded = { model, promptTokens, completionTokens ->
                recordUsage(configContext, model, promptTokens, completionTokens)
            },
            webConsoleHtmlProvider = { loadWebConsoleHtml(configContext) },
            adminHandler = DefaultLocalGatewayAdminHandler(
                appContext = configContext,
                rateLimiter = rateLimiter,
            ),
        )

        val actualPort = try {
            nextServer.start()
        } catch (failure: Throwable) {
            // 绑定失败时 start() 可能已部分占用资源，先尽力释放，再把错误交给运行态。
            runCatching { nextServer.close() }
            cancelCredentialControllerLocked()
            throw failure
        }

        server = nextServer
        totalRequests = 0L
        failoverCount = 0L
        boundPort = actualPort.takeIf { it > 0 } ?: nextServer.actualPort
        boundHost = if (config.bindLan) resolveLanIpv4() ?: LOOPBACK_HOST else LOOPBACK_HOST
        lastError = null
        publishStatus()
    }

    /**
     * 保存配置并热应用。
     *
     * `inboundApiKey` / `captureAuditBody` / 路由分组等由 Provider 动态读取，无需重启；
     * 仅当 `preferredPort`、`bindLan` 或 `cooldownSeconds` 变化且网关正在运行时平滑重启。
     */
    @Synchronized
    fun saveConfigAndApply(context: Context, newConfig: LocalGatewayConfig) {
        initDependencies(context)
        val previous = LocalGatewayRepository.currentConfig(context)
        LocalGatewayRepository.saveConfig(context, newConfig)
        val requiresRestart = previous.preferredPort != newConfig.preferredPort ||
            previous.bindLan != newConfig.bindLan ||
            previous.cooldownSeconds != newConfig.cooldownSeconds
        if (requiresRestart && server != null) {
            restart(context)
        }
    }

    /**
     * 主动探测已启用节点（可只探指定 [nodeId]），结果同时更新 [probeResultsFlow]。
     * 网关未运行时也会临时复用服务器探测逻辑，保证设置页随时可测连通性。
     */
    suspend fun probeNodes(context: Context, nodeId: String? = null): List<GatewayNodeProbeResult> =
        withContext(Dispatchers.IO) {
            initDependencies(context)
            val current = synchronized(this@LocalGatewayHost) { server }
            val results = if (current != null) {
                current.probeNodes(nodeId)
            } else {
                val transient = LocalGatewayServer(
                    bindAddress = LOOPBACK_HOST,
                    port = 0,
                    candidateProvider = { emptyList() },
                    allNodesProvider = { allGatewayNodes() },
                )
                try {
                    transient.probeNodes(nodeId)
                } finally {
                    runCatching { transient.close() }
                }
            }
            val updated = if (nodeId.isNullOrBlank()) {
                results.associateBy { it.nodeId }
            } else {
                _probeResults.value + results.associateBy { it.nodeId }
            }
            _probeResults.value = updated
            results
        }

    private fun initDependencies(context: Context) {
        WorkBuddyAuthStore.init(context)
        ProviderCredentialRepository.init(context)
        LocalGatewayRepository.init(context)
        LocalGatewayUsageStore.init(context)
    }

    private fun allGatewayNodes(): List<GatewayUpstreamNode> =
        LocalGatewayRepository.currentConfig().groups
            .flatMap { it.nodes }
            .distinctBy { it.id }

    /** 读取并缓存 Web 管理后台外壳 HTML；资产不存在时返回 null（由服务端回 404）。 */
    private fun loadWebConsoleHtml(context: Context): String? {
        webConsoleHtmlCache?.let { return it }
        val app = context.applicationContext ?: context
        val html = runCatching {
            app.assets.open(WEB_CONSOLE_ASSET).use { input ->
                input.readBytes().toString(Charsets.UTF_8)
            }
        }.getOrNull() ?: return null
        webConsoleHtmlCache = html
        return html
    }

    private fun recordUsage(
        context: Context,
        model: String,
        promptTokens: Int,
        completionTokens: Int,
    ) {
        runCatching {
            val estimatedUsd = runBlocking {
                TokenUsageAnalyticsRepository.estimateSingleModelCost(
                    context = context.applicationContext ?: context,
                    apiModelId = model,
                    inputTokens = promptTokens.coerceAtLeast(0).toLong(),
                    outputTokens = completionTokens.coerceAtLeast(0).toLong(),
                ).estimatedUsd
            }
            LocalGatewayUsageStore.record(model, promptTokens, completionTokens, estimatedUsd)
        }
    }

    /** 尝试获取本机局域网 IPv4；优先站点本地地址，取不到返回 null 由调用方回退环回地址。 */
    private fun resolveLanIpv4(): String? = runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching null
        val candidates = mutableListOf<Pair<String, Boolean>>()
        while (interfaces.hasMoreElements()) {
            val network = interfaces.nextElement()
            if (!network.isUp || network.isLoopback) continue
            val addresses = network.inetAddresses
            while (addresses.hasMoreElements()) {
                val address = addresses.nextElement()
                if (address !is Inet4Address) continue
                if (address.isLoopbackAddress || address.isLinkLocalAddress) continue
                val host = address.hostAddress?.takeIf { it.isNotBlank() } ?: continue
                candidates += host to address.isSiteLocalAddress
            }
        }
        candidates.firstOrNull { it.second }?.first ?: candidates.firstOrNull()?.first
    }.getOrNull()

    /** 调用方必须持有对象锁；关闭失败不阻断后续重启。 */
    private fun closeLocked() {
        rateLimiter.reset()
        val current = server ?: return
        server = null
        generation += 1
        cancelCredentialControllerLocked()
        runCatching { current.close() }
    }

    private fun cancelCredentialControllerLocked() {
        credentialRunController?.cancel()
        credentialRunController = null
    }

    /**
     * 请求日志回调可能来自 OkHttp 工作线程。
     *
     * 计数与状态发布放在对象锁内，UI 读到的 totalRequests / failoverCount 不会出现半更新快照。
     */
    @Synchronized
    private fun recordRequest(log: GatewayRequestLog, requestGeneration: Long) {
        if (requestGeneration != generation || server == null) return
        totalRequests += 1
        if (log.isFailover) failoverCount += 1
        LocalGatewayRepository.appendLog(log)
        publishStatus()
    }

    private fun failLocked(failure: Throwable, attemptedPort: Int?) {
        if (attemptedPort != null && attemptedPort in 1..65535) {
            boundPort = attemptedPort
        }
        lastError = failure.toErrorMessage()
        publishStatus()
    }

    private fun publishStatus() {
        LocalGatewayRepository.updateStatus(
            LocalGatewayRuntimeStatus(
                running = server != null,
                port = boundPort,
                baseUrl = "http://$boundHost:$boundPort/v1",
                totalRequests = totalRequests,
                failoverCount = failoverCount,
                lastError = lastError,
            ),
        )
    }

    private fun Throwable.toErrorMessage(): String =
        message?.takeIf { it.isNotBlank() } ?: this.javaClass.simpleName
}
