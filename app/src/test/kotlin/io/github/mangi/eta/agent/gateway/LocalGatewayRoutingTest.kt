package io.github.mangi.eta.agent.gateway

import android.content.Context
import kotlinx.serialization.json.Json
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
 * 渠道池路由、冷却兜底、配置序列化与日志截断的单测。
 *
 * 纯 JVM 可覆盖的部分（排序/轮询/冷却）不依赖 Android；
 * 持久化相关用例走 Robolectric 提供的真实 SharedPreferences 实现。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocalGatewayRoutingTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        // resetForTests 刻意保留磁盘配置，这里显式清空，保证用例之间互不影响。
        context.getSharedPreferences("eta_local_gateway_v1", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        LocalGatewayRepository.resetForTests()
        LocalGatewayRepository.init(context)
    }

    @After
    fun tearDown() {
        LocalGatewayRepository.resetForTests()
        if (::context.isInitialized) {
            context.getSharedPreferences("eta_local_gateway_v1", Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit()
        }
    }

    @Test
    fun selectCandidateNodesSortsByPriorityAndSkipsDisabledNodes() {
        save(
            GatewayRouteGroup(
                virtualModel = "magpie-auto",
                nodes = listOf(
                    node("slow", priority = 20),
                    node("fast", priority = 1),
                    node("off", priority = -10, enabled = false),
                    node("medium", priority = 5),
                ),
            ),
        )

        val candidates = LocalGatewayRepository.selectCandidateNodes("magpie-auto")

        assertEquals(listOf("fast", "medium", "slow"), candidates.map { it.id })
    }

    @Test
    fun selectCandidateNodesFallsBackToFirstGroupWithEnabledNodes() {
        save(
            GatewayRouteGroup(
                virtualModel = "empty-group",
                nodes = listOf(node("off", enabled = false)),
            ),
            GatewayRouteGroup(
                virtualModel = "backup",
                nodes = listOf(node("backup-1", priority = 2)),
            ),
        )

        assertEquals(
            listOf("backup-1"),
            LocalGatewayRepository.selectCandidateNodes("unknown-model").map { it.id },
        )
        // 精确命中的分组即使没有启用节点，也不应串到别的分组。
        assertTrue(LocalGatewayRepository.selectCandidateNodes("empty-group").isEmpty())
    }

    @Test
    fun roundRobinRotatesFirstCandidateByAtomicCursor() {
        save(
            GatewayRouteGroup(
                virtualModel = "magpie-auto",
                strategy = "round_robin",
                nodes = listOf(
                    node("a", priority = 0),
                    node("b", priority = 1),
                    node("c", priority = 2),
                ),
            ),
        )

        assertEquals(
            listOf("a", "b", "c"),
            LocalGatewayRepository.selectCandidateNodes("magpie-auto").map { it.id },
        )
        assertEquals(
            listOf("b", "c", "a"),
            LocalGatewayRepository.selectCandidateNodes("magpie-auto").map { it.id },
        )
        assertEquals(
            listOf("c", "a", "b"),
            LocalGatewayRepository.selectCandidateNodes("magpie-auto").map { it.id },
        )
        assertEquals(
            listOf("a", "b", "c"),
            LocalGatewayRepository.selectCandidateNodes("magpie-auto").map { it.id },
        )
    }

    @Test
    fun markNodeFailedExcludesNodeUntilCooldownClears() {
        save(
            GatewayRouteGroup(
                virtualModel = "magpie-auto",
                nodes = listOf(
                    node("a", priority = 0),
                    node("b", priority = 1),
                    node("c", priority = 2),
                ),
            ),
        )

        LocalGatewayRepository.markNodeFailed("b", cooldownMs = 60_000L)

        assertTrue(LocalGatewayRepository.isNodeCoolingDown("b"))
        assertEquals(
            listOf("a", "c"),
            LocalGatewayRepository.selectCandidateNodes("magpie-auto").map { it.id },
        )

        LocalGatewayRepository.clearNodeCooldown("b")

        assertFalse(LocalGatewayRepository.isNodeCoolingDown("b"))
        assertEquals(
            listOf("a", "b", "c"),
            LocalGatewayRepository.selectCandidateNodes("magpie-auto").map { it.id },
        )
    }

    @Test
    fun allCoolingNodesFallBackOrderedByCooldownExpiry() {
        save(
            GatewayRouteGroup(
                virtualModel = "magpie-auto",
                nodes = listOf(
                    node("a", priority = 0),
                    node("b", priority = 1),
                    node("c", priority = 2),
                ),
            ),
        )

        LocalGatewayRepository.markNodeFailed("a", cooldownMs = 60_000L)
        LocalGatewayRepository.markNodeFailed("b", cooldownMs = 15_000L)
        LocalGatewayRepository.markNodeFailed("c", cooldownMs = 120_000L)

        // 全部冷却时不能返回空列表；按最早恢复的节点优先兜底。
        assertEquals(
            listOf("b", "a", "c"),
            LocalGatewayRepository.selectCandidateNodes("magpie-auto").map { it.id },
        )
    }

    @Test
    fun expiredCooldownReturnsNodeToNormalPriorityOrder() {
        save(
            GatewayRouteGroup(
                virtualModel = "magpie-auto",
                nodes = listOf(
                    node("a", priority = 0),
                    node("b", priority = 1),
                ),
            ),
        )

        LocalGatewayRepository.markNodeFailed("a", cooldownMs = 1_000L)
        val afterCooldown = System.currentTimeMillis() + 5_000L

        assertFalse(LocalGatewayRepository.isNodeCoolingDown("a", afterCooldown))
        assertEquals(
            listOf("a", "b"),
            LocalGatewayRepository.selectCandidateNodes("magpie-auto", afterCooldown).map { it.id },
        )
    }

    @Test
    fun configJsonRoundTripPreservesNestedFields() {
        val config = LocalGatewayConfig(
            autoStart = false,
            preferredPort = 4321,
            groups = listOf(
                GatewayRouteGroup(
                    virtualModel = "magpie-auto",
                    strategy = "round_robin",
                    nodes = listOf(
                        GatewayUpstreamNode(
                            id = "node-1",
                            name = "主渠道",
                            baseUrl = "https://api.openai.com/v1",
                            apiKey = "sk-test",
                            modelId = "gpt-4.1",
                            protocol = "openai",
                            enabled = true,
                            priority = 3,
                        ),
                    ),
                ),
            ),
            cooldownSeconds = 45,
        )

        val encoded = Json { encodeDefaults = true }
            .encodeToString(LocalGatewayConfig.serializer(), config)
        val decoded = Json { ignoreUnknownKeys = true }
            .decodeFromString(LocalGatewayConfig.serializer(), encoded)

        assertEquals(config, decoded)
    }

    @Test
    fun saveConfigPersistsAcrossRepositoryReset() {
        val config = LocalGatewayConfig(
            autoStart = false,
            preferredPort = 4567,
            groups = listOf(
                GatewayRouteGroup(
                    virtualModel = "magpie-auto",
                    nodes = listOf(node("persisted", priority = 7)),
                ),
            ),
            cooldownSeconds = 12,
        )

        LocalGatewayRepository.saveConfig(context, config)
        assertEquals(config, LocalGatewayRepository.configFlow.value)

        // 模拟进程重启：只清内存，磁盘上的 JSON 仍然应被 init 重新加载。
        LocalGatewayRepository.resetForTests()
        assertEquals(LocalGatewayConfig(), LocalGatewayRepository.configFlow.value)
        LocalGatewayRepository.init(context)

        assertEquals(config, LocalGatewayRepository.currentConfig())
    }

    @Test
    fun appendLogKeepsOnlyMostRecentFiftyEntries() {
        repeat(60) { index -> LocalGatewayRepository.appendLog(log(index)) }

        val logs = LocalGatewayRepository.logsFlow.value
        assertEquals(50, logs.size)
        assertEquals(50, LocalGatewayRepository.MAX_LOG_ENTRIES)
        assertEquals("log-10", logs.first().id)
        assertEquals("log-59", logs.last().id)

        LocalGatewayRepository.clearLogs()
        assertTrue(LocalGatewayRepository.logsFlow.value.isEmpty())
    }

    @Test
    fun updateStatusPublishesRuntimeSnapshot() {
        val status = LocalGatewayRuntimeStatus(
            running = true,
            port = 3425,
            baseUrl = "http://127.0.0.1:3425/v1",
            totalRequests = 12L,
            failoverCount = 3L,
            lastError = null,
        )

        LocalGatewayRepository.updateStatus(status)

        assertEquals(status, LocalGatewayRepository.statusFlow.value)
    }

    private fun save(vararg groups: GatewayRouteGroup) {
        LocalGatewayRepository.saveConfig(
            context,
            LocalGatewayConfig(groups = groups.toList()),
        )
    }

    private fun node(
        id: String,
        priority: Int = 0,
        enabled: Boolean = true,
    ): GatewayUpstreamNode = GatewayUpstreamNode(
        id = id,
        name = "节点-$id",
        baseUrl = "https://example.com/v1",
        apiKey = "sk-$id",
        modelId = "model-$id",
        protocol = "openai",
        enabled = enabled,
        priority = priority,
    )

    private fun log(index: Int): GatewayRequestLog = GatewayRequestLog(
        id = "log-$index",
        timestampMs = 1_000L + index,
        method = "POST",
        path = "/v1/chat/completions",
        virtualModel = "magpie-auto",
        targetNodeName = "节点-a",
        statusCode = 200,
        elapsedMs = 12L,
    )
}
