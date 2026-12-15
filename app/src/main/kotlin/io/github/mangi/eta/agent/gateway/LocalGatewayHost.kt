package io.github.mangi.eta.agent.gateway

import android.content.Context
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.data.repository.ProviderCredentialRepository
import io.github.mangi.eta.data.repository.TokenUsageAnalyticsRepository
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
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
 *
 * P1-1a 追加职责：
 * - 端口变更感知：[startLocked] 记录 `requestedPort = config.port` 与实际 `boundPort`，
 *   运行态里的 [LocalGatewayRuntimeStatus.requestedPort] 允许 UI 识别「首选端口被占、自动顺延」；
 * - 地址变化时经可注入回调同步 [ProviderRepository.syncLocalGatewayProvider]（单测安全）；
 * - 成功启动后拉起 [LocalGatewayForegroundService] 轻量前台保活，系统拒绝时静默降级。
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

    /** 用户配置的目标端口（`config.preferredPort`）；与 [boundPort]（实际绑定端口）区分，供 UI 感知端口顺延。 */
    private var requestedPort = 0

    /** 上一次成功启动时同步给 Provider 的网关地址；为空表示还没同步过，用于跳过无变化的重复落库。 */
    private var lastSyncedBaseUrl: String? = null

    /** 上次拉起保活服务的宿主上下文；stop() / restart() 用它安全地停掉服务。 */
    private var keepAliveHostContext: Context? = null

    /** 最近一次启动网关的宿主上下文（applicationContext），供端口顺延后重同步 Provider 使用。 */
    private var appContext: Context? = null

    /** 兜底 Provider 同步作用域，仅当宿主 Application 作用域不可得时惰性创建。 */
    @Volatile
    private var fallbackScope: CoroutineScope? = null

    /**
     * 可选的 Provider 同步回调：生产环境走默认实现（后台协程 + runCatching 调
     * [ProviderRepository.syncLocalGatewayProvider]），单测可注入假实现验证端口变化时的同步行为，
     * 避免未初始化全量 Room/DataStore 容器时崩溃。传 null 则完全关闭同步。
     */
    @Volatile
    private var providerSyncHook: ((baseUrl: String, virtualModels: List<String>) -> Unit)? = ::syncProviderDefault

    /** 仅供单元测试：替换 / 关闭 Provider 同步回调（null 表示关闭）。 */
    fun setProviderSyncHookForTests(hook: ((baseUrl: String, virtualModels: List<String>) -> Unit)?) {
        providerSyncHook = hook
    }

    /** 最近一次经 [syncProviderIfChangedLocked] 派发的网关地址；供单测断言，生产路径只写不读。 */
    @Volatile
    internal var lastDispatchedSyncBaseUrlForTests: String? = null
        private set

    /**
     * 默认 Provider 同步：网关运行在任意线程上都可能触发端口变化，这里切到应用级后台作用域执行。
     *
     * 优先复用宿主 Application 的 `container.applicationScope`；拿不到（Robolectric 裸 Application
     * 或辅助进程）时退回本对象自持的守护作用域。[ProviderRepository] 未 init（单测没有全量容器）
     * 或数据库异常时只记 warn，绝不影响网关监听本身。
     */
    private fun syncProviderDefault(baseUrl: String, virtualModels: List<String>) {
        val scope = hostApplicationScope() ?: fallbackSyncScope()
        scope.launch(Dispatchers.IO) {
            runCatching {
                ProviderRepository.syncLocalGatewayProvider(baseUrl = baseUrl, virtualModels = virtualModels)
            }.onFailure { failure ->
                AndroidAgentLogger.warn("Local gateway host provider sync failed: type=${failure.safeLogType()}")
            }
        }
    }

    /** 反射读取宿主 Application 的 `container.applicationScope`；任何缺失/异常都返回 null。 */
    private fun hostApplicationScope(): CoroutineScope? = runCatching {
        val application = appContext ?: return@runCatching null
        val container = application.javaClass.methods
            .firstOrNull { it.name == "getContainer" && it.parameterCount == 0 }
            ?.invoke(application) ?: return@runCatching null
        val scope = container.javaClass.methods
            .firstOrNull { it.name == "getApplicationScope" && it.parameterCount == 0 }
            ?.invoke(container) as? CoroutineScope ?: return@runCatching null
        scope
    }.getOrNull()

    /** 兜底同步作用域：仅在主应用作用域不可得时惰性创建一次。 */
    private fun fallbackSyncScope(): CoroutineScope {
        synchronized(this) {
            var scope = fallbackScope
            if (scope == null) {
                scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                fallbackScope = scope
            }
            return scope
        }
    }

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
        // 网关已停：同步撤掉前台保活通知；stopService 失败不影响本地监听释放。
        stopKeepAliveServiceLocked()
        val closeFailure = current?.let { instance ->
            runCatching { instance.close() }.exceptionOrNull()
        }
        rateLimiter.reset()
        lastError = closeFailure?.toErrorMessage()
        requestedPort = 0
        lastSyncedBaseUrl = null
        publishStatus()
    }

    /** 控制台「重启」按钮；先关闭旧实例再按当前配置重新绑定，自动启动开关不参与判断。 */
    @Synchronized
    fun restart(context: Context) {
        // 先停旧实例与保活服务，startLocked 成功后会按新端口重新拉起。
        closeLocked()
        stopKeepAliveServiceLocked()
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
        appContext = configContext
        // 记录用户配置的目标端口；绑定成功后若 boundPort != requestedPort，UI 即可识别端口顺延。
        requestedPort = config.preferredPort
        val runController = AgentRunController()
        credentialRunController = runController
        val nextServer = LocalGatewayServer(
            bindAddress = if (config.bindLan) LAN_BIND_ADDRESS else LOOPBACK_HOST,
            port = config.preferredPort,
            candidateProvider = { virtualModel ->
                val selected = LocalGatewayRepository.selectCandidateNodes(virtualModel)
                // 优先避开配额头判定已耗尽的节点；若全部耗尽则仍按原顺序兜底尝试。
                val candidates = selected
                    .filterNot { LocalGatewayQuotaTracker.isDepleted(it.id) }
                    .ifEmpty { selected }
                orderCandidatesByFastestProbe(
                    candidates = candidates,
                    probeResults = _probeResults.value,
                    preferFastestProbe = LocalGatewayRepository.currentConfig().preferFastestProbe,
                )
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
        // 网关地址/端口相对上次同步发生变化（含首次启动与端口顺延）时回写内置 Provider；
        // 回调内部自带异常收敛，单测可注入假实现，绝不影响监听本身。
        syncProviderIfChangedLocked()
        // 拉起轻量前台保活服务；系统拒绝前台启动时静默降级为进程内守护运行。
        startKeepAliveServiceLocked(configContext)
    }

    /**
     * 调用方必须持有对象锁：地址或虚拟模型列表变化时把网关信息同步回内置 Provider。
     *
     * 通过 [providerSyncHook] 间接调用，默认实现切后台协程并 runCatching；
     * 记录本次同步的地址，避免同一端口反复重启时产生无意义的 Provider 写入。
     */
    private fun syncProviderIfChangedLocked() {
        val hook = providerSyncHook ?: return
        val baseUrl = "http://$boundHost:$boundPort/v1"
        val virtualModels = LocalGatewayRepository.currentConfig().groups
            .map { it.virtualModel }
            .filter { it.isNotBlank() }
        if (baseUrl == lastSyncedBaseUrl) return
        lastSyncedBaseUrl = baseUrl
        lastDispatchedSyncBaseUrlForTests = baseUrl
        runCatching { hook(baseUrl, virtualModels) }.onFailure { failure ->
            AndroidAgentLogger.warn("Local gateway host provider sync dispatch failed: type=${failure.safeLogType()}")
        }
    }

    /** 调用方必须持有对象锁：安全拉起前台保活服务；任何平台异常都降级为进程内守护。 */
    private fun startKeepAliveServiceLocked(context: Context) {
        keepAliveHostContext = context
        runCatching { LocalGatewayForegroundService.startQuietly(context, boundPort) }
            .onFailure { failure ->
                AndroidAgentLogger.warn("Local gateway keepalive dispatch failed: type=${failure.safeLogType()}")
            }
    }

    /** 调用方必须持有对象锁：停止保活服务并清空宿主引用；重复调用安全。 */
    private fun stopKeepAliveServiceLocked() {
        val context = keepAliveHostContext ?: return
        keepAliveHostContext = null
        runCatching { LocalGatewayForegroundService.stopQuietly(context) }
            .onFailure { failure ->
                AndroidAgentLogger.warn("Local gateway keepalive stop dispatch failed: type=${failure.safeLogType()}")
            }
    }

    /**
     * 仅供单元测试：把宿主内部状态复位到「未运行」，模拟进程重启。
     *
     * [LocalGatewayRepository.resetForTests] 只清仓库侧的运行态，宿主的服务器引用、
     * 目标端口与同步水位是独立状态，测试结束必须经这里一起归零，避免污染后续用例。
     */
    @Synchronized
    fun resetForTests() {
        val current = server
        server = null
        generation += 1
        cancelCredentialControllerLocked()
        stopKeepAliveServiceLocked()
        runCatching { current?.close() }
        rateLimiter.reset()
        boundPort = DEFAULT_PORT
        boundHost = LOOPBACK_HOST
        totalRequests = 0L
        failoverCount = 0L
        lastError = null
        requestedPort = 0
        lastSyncedBaseUrl = null
        lastDispatchedSyncBaseUrlForTests = null
        appContext = null
        providerSyncHook = ::syncProviderDefault
        _probeResults.value = emptyMap()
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
        stopKeepAliveServiceLocked()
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
                requestedPort = requestedPort,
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

/**
 * 按最近一次探活结果优选同优先级节点。
 *
 * 仅在 [preferFastestProbe] 为 `true` 且 [probeResults] 非空时生效：
 * - 先按 `priority` 升序，保持原有优先级语义；
 * - 同优先级内探活成功（`ok == true`）的节点优先，并按 `latencyMs` 升序；
 * - 未探测或探活失败的节点排在后面，并保持它们在原列表里的相对顺序。
 *
 * 排序带原始下标兜底，避免不稳定排序打乱未探测节点的兜底顺序。
 */
internal fun orderCandidatesByFastestProbe(
    candidates: List<GatewayUpstreamNode>,
    probeResults: Map<String, GatewayNodeProbeResult>,
    preferFastestProbe: Boolean,
): List<GatewayUpstreamNode> {
    if (!preferFastestProbe || probeResults.isEmpty() || candidates.size < 2) return candidates
    return candidates.withIndex()
        .sortedWith(
            compareBy<IndexedValue<GatewayUpstreamNode>> { it.value.priority }
                .thenBy { item ->
                    if (probeResults[item.value.id]?.ok == true) 0 else 1
                }
                .thenBy { item ->
                    probeResults[item.value.id]
                        ?.takeIf { it.ok }
                        ?.latencyMs
                        ?: Long.MAX_VALUE
                }
                .thenBy { it.index },
        )
        .map { it.value }
}
