package io.github.mangi.eta.agent.gateway

import android.content.Context
import io.github.mangi.eta.data.repository.SecretVaultCipher
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.Base64
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * [LocalGatewayHost] 的端口变更感知与保活宿主状态单测（P1-1a）。
 *
 * 核心契约：首选端口被提前占用时，[LocalGatewayServer.start] 会自动顺延候选端口，
 * 宿主必须把「用户配置的目标端口」与「实际绑定端口」分别落进
 * [LocalGatewayRuntimeStatus.requestedPort] / [LocalGatewayRuntimeStatus.port]，
 * 让控制台 UI 能识别 `running && requestedPort > 0 && port != requestedPort` 的顺延场景。
 *
 * 同步 Provider 的回调经 [LocalGatewayHost.setProviderSyncHookForTests] 注入假实现，
 * 避免在 Robolectric 裸容器里触发全量 Room/DataStore；另有一条用例刻意保留默认回调，
 * 验证未初始化容器时网关启动也不会崩溃。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocalGatewayHostTest {
    private lateinit var context: Context

    /** 记录宿主每次派发给 Provider 的同步参数，用于断言端口变化会触发回写。 */
    private val syncCalls = mutableListOf<Pair<String, List<String>>>()

    /** 用例持有的占位 socket，统一在 tearDown 释放，避免残留监听干扰后续用例。 */
    private val blockers = mutableListOf<ServerSocket>()

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        syncCalls.clear()
        // 清掉磁盘配置，保证每个用例从默认 LocalGatewayConfig 出发。
        gatewayPrefs().edit().clear().commit()
        LocalGatewayRepository.resetForTests()
        LocalGatewayRepository.setCipherForTests(TestSecretVaultCipher())
        LocalGatewayRepository.init(context)
        // 仓库配置清理/初始化完成后再复位宿主，避免宿主复位过程读到上一用例的配置水位。
        LocalGatewayHost.resetForTests()
    }

    @After
    fun tearDown() {
        LocalGatewayHost.stop()
        LocalGatewayHost.resetForTests()
        LocalGatewayRepository.resetForTests()
        releaseBlockers()
        if (::context.isInitialized) {
            gatewayPrefs().edit().clear().commit()
        }
    }

    @Test
    fun startShiftsToNextPortAndPublishesRequestedPortDiffersFromBoundPort() {
        val preferred = pickOccupiedPort()
        LocalGatewayRepository.saveConfig(
            context,
            LocalGatewayConfig(autoStart = false, preferredPort = preferred),
        )
        LocalGatewayHost.setProviderSyncHookForTests { baseUrl, models -> syncCalls += baseUrl to models }

        LocalGatewayHost.startNow(context)

        val status = LocalGatewayRepository.statusFlow.value
        assertTrue("网关应在端口顺延后仍然运行", status.running)
        assertEquals("requestedPort 应记录用户配置的目标端口", preferred, status.requestedPort)
        assertNotEquals("首选端口被占用时应顺延到其它端口", preferred, status.port)
        assertTrue("顺延端口应落在候选区间 preferred+1..preferred+10 内", status.port in (preferred + 1)..(preferred + 10))
        assertEquals("http://$LOOPBACK:${status.port}/v1", status.baseUrl)
        assertNull(status.lastError)

        // 端口顺延成功后必须把新地址同步给内置 Provider，且只同步一次。
        assertEquals(1, syncCalls.size)
        assertEquals(status.baseUrl, syncCalls.single().first)
    }

    @Test
    fun stopClearsRequestedPortAndKeepAliveHostState() {
        val preferred = pickFreePort()
        LocalGatewayRepository.saveConfig(
            context,
            LocalGatewayConfig(autoStart = false, preferredPort = preferred),
        )
        LocalGatewayHost.setProviderSyncHookForTests { baseUrl, models -> syncCalls += baseUrl to models }

        LocalGatewayHost.startNow(context)
        val running = LocalGatewayRepository.statusFlow.value
        assertTrue(running.running)
        // 空闲端口下不发生顺延：port == requestedPort。
        assertEquals(preferred, running.requestedPort)
        assertEquals(preferred, running.port)
        assertEquals(1, syncCalls.size)

        LocalGatewayHost.stop()

        val stopped = LocalGatewayRepository.statusFlow.value
        assertTrue(!stopped.running)
        assertEquals("停止后目标端口水位应清零，避免 UI 误报顺延", 0, stopped.requestedPort)
    }

    @Test
    fun restartWithOccupiedPreferredPortResyncsNewBaseUrl() {
        val firstPreferred = pickFreePort()
        LocalGatewayHost.saveConfigAndApply(
            context,
            LocalGatewayConfig(autoStart = false, preferredPort = firstPreferred),
        )
        LocalGatewayHost.setProviderSyncHookForTests { baseUrl, models -> syncCalls += baseUrl to models }

        LocalGatewayHost.startNow(context)
        val firstBaseUrl = LocalGatewayRepository.statusFlow.value.baseUrl
        assertEquals(firstBaseUrl, LocalGatewayHost.lastDispatchedSyncBaseUrlForTests)

        // 停止后选取并占用另一个端口，避免复用刚释放端口带来的 TIME_WAIT 竞态。
        LocalGatewayHost.stop()
        val preferred = pickOccupiedPort()
        LocalGatewayHost.saveConfigAndApply(
            context,
            LocalGatewayConfig(autoStart = false, preferredPort = preferred),
        )
        LocalGatewayHost.restart(context)

        val status = LocalGatewayRepository.statusFlow.value
        assertTrue(status.running)
        assertEquals(preferred, status.requestedPort)
        assertNotEquals(preferred, status.port)
        assertEquals(2, syncCalls.size)
        assertEquals(status.baseUrl, syncCalls[1].first)
        assertNotEquals(firstBaseUrl, status.baseUrl)
    }

    @Test
    fun defaultProviderSyncHookDoesNotCrashWithoutFullContainer() {
        // 刻意不注入假回调：Robolectric 裸 Application 没有 AppContainer，
        // 默认实现落到兜底作用域后即便 ProviderRepository 未 init 也必须静默降级。
        val preferred = pickFreePort()
        LocalGatewayHost.saveConfigAndApply(
            context,
            LocalGatewayConfig(autoStart = false, preferredPort = preferred),
        )

        LocalGatewayHost.startNow(context)

        val status = LocalGatewayRepository.statusFlow.value
        assertTrue(status.running)
        assertEquals(preferred, status.requestedPort)
        assertEquals(preferred, status.port)
        assertNull(status.lastError)
    }

    /** 先让系统分配一个空闲端口，再立刻用同地址占住它，作为「即将被占用」的首选端口。 */
    private fun pickOccupiedPort(): Int {
        val probe = ServerSocket()
        val port = try {
            probe.reuseAddress = true
            probe.bind(InetSocketAddress(LOOPBACK, 0))
            probe.localPort
        } finally {
            runCatching { probe.close() }
        }
        // 探测到的端口此刻处于 TIME_WAIT：SO_REUSEADDR 允许占位 socket 重新 bind 同一号码，
        // 而网关侧不带 SO_REUSEADDR 的普通 bind 仍会拿到 EADDRINUSE，从而触发顺延。
        // 绑定失败（极端竞态）时顺移下一个候选端口重试，保证用例前提成立。
        repeat(MAX_PORT_PROBES) { attempt ->
            val candidate = port + attempt
            val blocker = ServerSocket().apply { reuseAddress = true }
            try {
                blocker.bind(InetSocketAddress(LOOPBACK, candidate))
                blockers += blocker
                return candidate
            } catch (_: java.io.IOException) {
                runCatching { blocker.close() }
            }
        }
        error("unable to reserve an occupied loopback port")
    }

    private fun pickFreePort(): Int = ServerSocket(0).use { it.localPort }

    private fun releaseBlockers() {
        blockers.forEach { runCatching { it.close() } }
        blockers.clear()
    }

    private fun gatewayPrefs() =
        context.getSharedPreferences("eta_local_gateway_v1", Context.MODE_PRIVATE)

    private companion object {
        const val LOOPBACK = "127.0.0.1"
        const val MAX_PORT_PROBES = 8

        /** 占位端口与「空闲首选端口」的间距，确保两者不落在同一候选区间。 */
        const val PORT_STRIDE = 12
    }

    /** 轻量密码器：绕开 AndroidKeyStore，让 saveConfig/currentConfig 在单测里可往返。 */
    private class TestSecretVaultCipher : SecretVaultCipher {
        override fun encrypt(plain: String): String =
            PREFIX + Base64.getEncoder().encodeToString(plain.toByteArray(Charsets.UTF_8))

        override fun decrypt(encoded: String): String? {
            if (!encoded.startsWith(PREFIX)) return null
            return runCatching {
                String(Base64.getDecoder().decode(encoded.removePrefix(PREFIX)), Charsets.UTF_8)
            }.getOrNull()
        }

        companion object {
            const val PREFIX = "test-enc:"
        }
    }
}
