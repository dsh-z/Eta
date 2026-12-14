package io.github.mangi.eta.agent.gateway

import android.content.Context
import io.github.mangi.eta.data.repository.SecretVaultCipher
import java.util.Base64
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
    fun saveConfigEncryptsApiKeyAtRest() {
        val testCipher = TestSecretVaultCipher()
        LocalGatewayRepository.setCipherForTests(testCipher)
        val config = LocalGatewayConfig(
            autoStart = false,
            preferredPort = 4567,
            groups = listOf(
                GatewayRouteGroup(
                    virtualModel = "magpie-auto",
                    nodes = listOf(
                        node("secret", priority = 1).copy(apiKey = "sk-super-secret-key"),
                    ),
                ),
            ),
            cooldownSeconds = 12,
        )

        LocalGatewayRepository.saveConfig(context, config)

        val stored = prefs().getString("config", null)
        assertNotNull(stored)
        // 落盘内容必须是密文：不能出现明文 apiKey 或原始 JSON 结构。
        assertFalse(stored!!.contains("sk-super-secret-key"))
        assertFalse(stored.trimStart().startsWith("{"))
        assertTrue(stored.startsWith(TestSecretVaultCipher.PREFIX))
        assertEquals(
            config,
            Json { ignoreUnknownKeys = true; encodeDefaults = true }.decodeFromString(
                LocalGatewayConfig.serializer(),
                testCipher.decrypt(stored)!!,
            ),
        )
    }

    @Test
    fun legacyPlaintextConfigIsLoadedAndMigratedToCiphertext() {
        val testCipher = TestSecretVaultCipher()
        val legacyJson = Json { encodeDefaults = true }.encodeToString(
            LocalGatewayConfig.serializer(),
            LocalGatewayConfig(
                autoStart = false,
                preferredPort = 4321,
                groups = listOf(
                    GatewayRouteGroup(
                        virtualModel = "magpie-auto",
                        nodes = listOf(
                            node("legacy", priority = 3).copy(apiKey = "sk-legacy-plaintext"),
                        ),
                    ),
                ),
                cooldownSeconds = 30,
            ),
        )
        // 模拟旧版本：KEY_CONFIG 中直接存明文 JSON。
        prefs().edit().putString("config", legacyJson).commit()

        LocalGatewayRepository.resetForTests()
        LocalGatewayRepository.setCipherForTests(testCipher)
        LocalGatewayRepository.init(context)

        val loaded = LocalGatewayRepository.currentConfig()
        assertEquals(
            legacyJson,
            Json { encodeDefaults = true }
                .encodeToString(LocalGatewayConfig.serializer(), loaded),
        )

        // 读取后应顺手迁移为密文，并且密文可被当前密码器还原为同一份配置 JSON。
        val migrated = prefs().getString("config", null)
        assertNotNull(migrated)
        assertFalse(migrated!!.trimStart().startsWith("{"))
        assertFalse(migrated.contains("sk-legacy-plaintext"))
        assertEquals(legacyJson, testCipher.decrypt(migrated))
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

    private fun prefs() = context.getSharedPreferences("eta_local_gateway_v1", Context.MODE_PRIVATE)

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
