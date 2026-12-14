package io.github.mangi.eta.agent.gateway

import android.content.Context
import kotlinx.coroutines.runBlocking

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
    private const val LOOPBACK_BASE_URL = "http://127.0.0.1"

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
    private var totalRequests = 0L
    private var failoverCount = 0L
    private var lastError: String? = null

    /**
     * App 启动或回到前台时调用。
     *
     * 只有配置允许自动启动且当前未运行时才会真正监听；已经被手动启动的实例不会被重复创建。
     * 读取配置或绑定端口的任何失败都会写入运行态错误，并且不抛出异常。
     */
    @Synchronized
    fun ensureStarted(context: Context) {
        try {
            WorkBuddyAuthStore.init(context)
            LocalGatewayRepository.init(context)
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
            WorkBuddyAuthStore.init(context)
            LocalGatewayRepository.init(context)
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
        val closeFailure = current?.let { instance ->
            runCatching { instance.close() }.exceptionOrNull()
        }
        lastError = closeFailure?.toErrorMessage()
        publishStatus()
    }

    /** 控制台「重启」按钮；先关闭旧实例再按当前配置重新绑定，自动启动开关不参与判断。 */
    @Synchronized
    fun restart(context: Context) {
        closeLocked()
        var attemptedPort: Int? = null
        try {
            WorkBuddyAuthStore.init(context)
            LocalGatewayRepository.init(context)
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
        val nextServer = LocalGatewayServer(
            port = config.preferredPort,
            candidateProvider = { virtualModel ->
                LocalGatewayRepository.selectCandidateNodes(virtualModel)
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
            onRequestLog = { log -> recordRequest(log, requestGeneration) },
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
        )

        val actualPort = try {
            nextServer.start()
        } catch (failure: Throwable) {
            // 绑定失败时 start() 可能已部分占用资源，先尽力释放，再把错误交给运行态。
            runCatching { nextServer.close() }
            throw failure
        }

        server = nextServer
        totalRequests = 0L
        failoverCount = 0L
        boundPort = actualPort.takeIf { it > 0 } ?: nextServer.actualPort
        lastError = null
        publishStatus()
    }

    /** 调用方必须持有对象锁；关闭失败不阻断后续重启。 */
    private fun closeLocked() {
        val current = server ?: return
        server = null
        generation += 1
        runCatching { current.close() }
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
                baseUrl = "$LOOPBACK_BASE_URL:$boundPort/v1",
                totalRequests = totalRequests,
                failoverCount = failoverCount,
                lastError = lastError,
            ),
        )
    }

    private fun Throwable.toErrorMessage(): String =
        message?.takeIf { it.isNotBlank() } ?: this.javaClass.simpleName
}
