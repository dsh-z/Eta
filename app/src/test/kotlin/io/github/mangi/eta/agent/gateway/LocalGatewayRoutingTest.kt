package io.github.mangi.eta.agent.gateway

import android.content.Context
import io.github.mangi.eta.data.repository.SecretVaultCipher
import java.util.Base64
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
    fun aliasAndWildcardRoutingPreferExactMatches() {
        save(
            GatewayRouteGroup(virtualModel = "claude-*", nodes = listOf(node("wild"))),
            GatewayRouteGroup(virtualModel = "claude-sonnet-4", nodes = listOf(node("exact"))),
            GatewayRouteGroup(
                virtualModel = "openai/*",
                modelAliases = listOf("gpt-alias"),
                nodes = listOf(node("openai")),
            ),
        )

        // 精确 virtualModel 优先于通配符。
        assertEquals(listOf("exact"), candidateIds("claude-sonnet-4"))
        // 别名精确命中，别名本身即使不含 `*` 也参与匹配。
        assertEquals(listOf("openai"), candidateIds("gpt-alias"))
        assertEquals(listOf("wild"), candidateIds("claude-opus-4"))
        assertEquals(listOf("openai"), candidateIds("openai/gpt-5"))
    }

    @Test
    fun wildcardRouteUsesLongestPrefixMatch() {
        save(
            GatewayRouteGroup(virtualModel = "*", nodes = listOf(node("any"))),
            GatewayRouteGroup(virtualModel = "claude-*", nodes = listOf(node("claude"))),
            GatewayRouteGroup(virtualModel = "claude-sonnet-*", nodes = listOf(node("sonnet"))),
        )

        assertEquals(listOf("sonnet"), candidateIds("claude-sonnet-4-20250514"))
        assertEquals(listOf("claude"), candidateIds("claude-opus-4"))
        assertEquals(listOf("any"), candidateIds("gpt-5"))
    }

    @Test
    fun nodeIdAndNameCanBeAddressedDirectly() {
        save(
            GatewayRouteGroup(
                virtualModel = "magpie-auto",
                nodes = listOf(
                    node("a", priority = 0),
                    node("b", priority = 1),
                ),
            ),
        )

        assertEquals(listOf("a"), candidateIds("a"))
        assertEquals(listOf("b"), candidateIds("节点-b"))
        // 直连节点同样遵守熔断过滤：失败后回落到分组的其他可用节点。
        LocalGatewayRepository.markNodeFailed("a", cooldownMs = 60_000L)
        assertEquals(listOf("b"), candidateIds("a"))
        assertEquals(listOf("b"), candidateIds("magpie-auto"))
    }

    @Test
    fun resolveRouteGroupExposesAliasWildcardAndOverrides() {
        save(
            GatewayRouteGroup(
                virtualModel = "claude-*",
                modelAliases = listOf("claude-latest"),
                overrideTemperature = 0.2,
                overrideMaxTokens = 4096,
                overrideReasoningEffort = "high",
                nodes = listOf(node("claude")),
            ),
        )

        val aliasGroup = LocalGatewayRepository.resolveRouteGroup("claude-latest")
        assertNotNull(aliasGroup)
        assertEquals("claude-*", aliasGroup!!.virtualModel)
        assertEquals(0.2, aliasGroup.overrideTemperature!!, 1e-9)
        assertEquals(4096, aliasGroup.overrideMaxTokens)
        assertEquals("high", aliasGroup.overrideReasoningEffort)

        assertEquals("claude-*", LocalGatewayRepository.resolveRouteGroup("claude-opus-4")?.virtualModel)
        // 节点 id/name 直连时返回所属分组，便于沿用该组的参数覆写。
        assertEquals("claude-*", LocalGatewayRepository.resolveRouteGroup("claude")?.virtualModel)
        assertNull(LocalGatewayRepository.resolveRouteGroup("  "))
    }

    @Test
    fun weightedStrategyFollowsSmoothWeightedRoundRobin() {
        save(
            GatewayRouteGroup(
                virtualModel = "magpie-auto",
                strategy = "weighted",
                nodes = listOf(
                    node("heavy", priority = 0, weight = 3),
                    node("light", priority = 1, weight = 1),
                ),
            ),
        )

        val picks = List(8) { candidateIds("magpie-auto") }

        // 平滑加权轮询：每 4 次严格 3:1，且不会把 light 挤到最后一次性消耗。
        assertEquals(
            listOf("heavy", "heavy", "light", "heavy", "heavy", "heavy", "light", "heavy"),
            picks.map { it.first() },
        )
        assertTrue(picks.all { it.size == 2 && it.toSet() == setOf("heavy", "light") })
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
    fun circuitBreakerBacksOffExponentiallyAndOpensHalfOpenProbe() {
        save(
            GatewayRouteGroup(
                virtualModel = "magpie-auto",
                nodes = listOf(node("a", priority = 0)),
            ),
        )
        val base = 1_000L
        val t0 = 1_000_000L

        LocalGatewayRepository.markNodeFailed("a", base, t0)
        var snapshot = LocalGatewayRepository.circuitSnapshot("a", t0)
        assertEquals(GatewayCircuitState.OPEN, snapshot.state)
        assertEquals(1, snapshot.consecutiveFailures)
        assertEquals(1_000L, snapshot.cooldownRemainingMs)
        assertTrue(LocalGatewayRepository.isNodeCoolingDown("a", t0))
        assertTrue(LocalGatewayRepository.selectCandidateNodes("magpie-auto", t0).isNotEmpty())

        // 冷却到期后再次失败：退避 1s → 2s → 4s 翻倍。
        LocalGatewayRepository.markNodeFailed("a", base, t0 + 1_000L)
        snapshot = LocalGatewayRepository.circuitSnapshot("a", t0 + 1_000L)
        assertEquals(2, snapshot.consecutiveFailures)
        assertEquals(2_000L, snapshot.cooldownRemainingMs)

        LocalGatewayRepository.markNodeFailed("a", base, t0 + 3_000L)
        snapshot = LocalGatewayRepository.circuitSnapshot("a", t0 + 3_000L)
        assertEquals(3, snapshot.consecutiveFailures)
        assertEquals(4_000L, snapshot.cooldownRemainingMs)

        // 冷却到期自动进入 HALF_OPEN，且只放行一个探测请求。
        val halfOpenAt = t0 + 7_000L
        assertEquals(GatewayCircuitState.HALF_OPEN, circuitState("a", halfOpenAt))
        assertEquals(0L, LocalGatewayRepository.circuitSnapshot("a", halfOpenAt).cooldownRemainingMs)
        assertTrue(LocalGatewayRepository.tryAcquireProbe("a", halfOpenAt))
        assertFalse(LocalGatewayRepository.tryAcquireProbe("a", halfOpenAt))

        // 探测失败：回到 OPEN，失败次数 +1 使退避翻倍（4s → 8s）。
        LocalGatewayRepository.markNodeFailed("a", base, halfOpenAt)
        snapshot = LocalGatewayRepository.circuitSnapshot("a", halfOpenAt)
        assertEquals(GatewayCircuitState.OPEN, snapshot.state)
        assertEquals(4, snapshot.consecutiveFailures)
        assertEquals(8_000L, snapshot.cooldownRemainingMs)

        // 再次到期后探测成功：转 CLOSED 并清零失败计数。
        val recoveredAt = halfOpenAt + 8_000L
        assertEquals(GatewayCircuitState.HALF_OPEN, circuitState("a", recoveredAt))
        assertTrue(LocalGatewayRepository.tryAcquireProbe("a", recoveredAt))
        LocalGatewayRepository.markNodeSucceeded("a")
        snapshot = LocalGatewayRepository.circuitSnapshot("a", recoveredAt)
        assertEquals(GatewayCircuitState.CLOSED, snapshot.state)
        assertEquals(0, snapshot.consecutiveFailures)
        assertEquals(0L, snapshot.cooldownRemainingMs)
        assertFalse(LocalGatewayRepository.isNodeCoolingDown("a", recoveredAt))
    }

    @Test
    fun releaseProbeRollsBackHalfOpenSlotAfterRateLimitRejection() {
        val base = 1_000L
        val t0 = 1_000_000L
        LocalGatewayRepository.markNodeFailed("probe", base, t0)

        // 冷却到期进入 HALF_OPEN，唯一探测名额被抢占。
        val halfOpenAt = t0 + base
        assertEquals(GatewayCircuitState.HALF_OPEN, circuitState("probe", halfOpenAt))
        assertTrue(LocalGatewayRepository.tryAcquireProbe("probe", halfOpenAt))
        assertFalse(LocalGatewayRepository.tryAcquireProbe("probe", halfOpenAt))

        // 模拟限流拒绝后的名额回滚：名额归还后仍处于 HALF_OPEN，可再次抢占且仍限 1 个。
        LocalGatewayRepository.releaseProbe("probe")
        assertEquals(GatewayCircuitState.HALF_OPEN, circuitState("probe", halfOpenAt))
        assertTrue(LocalGatewayRepository.tryAcquireProbe("probe", halfOpenAt))
        assertFalse(LocalGatewayRepository.tryAcquireProbe("probe", halfOpenAt))

        // 回滚不影响探测失败后的 OPEN 状态；未知节点释放为安全空操作。
        LocalGatewayRepository.markNodeFailed("probe", base, halfOpenAt)
        LocalGatewayRepository.releaseProbe("probe")
        LocalGatewayRepository.releaseProbe("missing")
        assertEquals(GatewayCircuitState.OPEN, circuitState("probe", halfOpenAt))

        // 探测最终成功：回到 CLOSED 并清零失败计数。
        val recoveredAt = halfOpenAt + 2_000L
        assertEquals(GatewayCircuitState.HALF_OPEN, circuitState("probe", recoveredAt))
        assertTrue(LocalGatewayRepository.tryAcquireProbe("probe", recoveredAt))
        LocalGatewayRepository.markNodeSucceeded("probe")
        val snapshot = LocalGatewayRepository.circuitSnapshot("probe", recoveredAt)
        assertEquals(GatewayCircuitState.CLOSED, snapshot.state)
        assertEquals(0, snapshot.consecutiveFailures)
        assertEquals(0L, snapshot.cooldownRemainingMs)
    }

    @Test
    fun circuitCooldownIsCappedAtTenMinutes() {
        val base = 300_000L
        LocalGatewayRepository.markNodeFailed("cap", base, 0L)
        assertEquals(300_000L, LocalGatewayRepository.circuitSnapshot("cap", 0L).cooldownRemainingMs)

        LocalGatewayRepository.markNodeFailed("cap", base, 300_000L)
        assertEquals(600_000L, LocalGatewayRepository.circuitSnapshot("cap", 300_000L).cooldownRemainingMs)

        // base * 4 = 20 分钟，必须被 10 分钟上限截断。
        LocalGatewayRepository.markNodeFailed("cap", base, 900_000L)
        assertEquals(600_000L, LocalGatewayRepository.circuitSnapshot("cap", 900_000L).cooldownRemainingMs)
        assertEquals(LocalGatewayRepository.MAX_COOLDOWN_MS, 600_000L)
    }

    @Test
    fun legacyJsonWithoutNewFieldsLoadsWithDefaults() {
        val legacy = """
            {
              "virtualModel": "magpie-auto",
              "nodes": [
                {
                  "id": "n1",
                  "name": "n",
                  "baseUrl": "https://example.com/v1",
                  "apiKey": "k",
                  "modelId": "m"
                }
              ]
            }
        """.trimIndent()

        val group = Json { ignoreUnknownKeys = true }
            .decodeFromString(GatewayRouteGroup.serializer(), legacy)

        val node = group.nodes.single()
        assertEquals(1, node.weight)
        assertEquals(0, node.maxQps)
        assertEquals(0, node.maxConcurrent)
        assertTrue(group.modelAliases.isEmpty())
        assertNull(group.overrideTemperature)
        assertNull(group.overrideMaxTokens)
        assertNull(group.overrideReasoningEffort)
    }

    @Test
    fun rateLimiterEnforcesSlidingWindowQps() {
        val limiter = LocalGatewayRateLimiter(windowMs = 1_000L)
        val limited = node("limited", maxQps = 2)

        assertTrue(limiter.tryAcquire(limited, 0L))
        assertTrue(limiter.tryAcquire(limited, 100L))
        // 窗口内已满，第三次必须被拒绝。
        assertFalse(limiter.tryAcquire(limited, 900L))
        assertEquals(2, limiter.currentQps("limited", 900L))

        // 时间推进到 1000ms，0ms 的放行记录滑出窗口，重新可用。
        assertTrue(limiter.tryAcquire(limited, 1_000L))
        assertFalse(limiter.tryAcquire(limited, 1_050L))
        assertEquals(2, limiter.currentQps("limited", 1_050L))
    }

    @Test
    fun rateLimiterEnforcesConcurrentSlotsAndRelease() {
        val limiter = LocalGatewayRateLimiter()
        val limited = node("slots", maxConcurrent = 2)

        assertTrue(limiter.tryAcquire(limited, 0L))
        assertTrue(limiter.tryAcquire(limited, 0L))
        assertFalse(limiter.tryAcquire(limited, 0L))
        assertEquals(2, limiter.currentConcurrent("slots"))

        limiter.release("slots")
        assertEquals(1, limiter.currentConcurrent("slots"))
        assertTrue(limiter.tryAcquire(limited, 0L))

        // 重复归还不会把槽位计数减成负数。
        limiter.release("slots")
        limiter.release("slots")
        limiter.release("slots")
        assertEquals(0, limiter.currentConcurrent("slots"))
    }

    @Test
    fun rateLimiterAllowsNodesWithoutLimits() {
        val limiter = LocalGatewayRateLimiter()
        val unlimited = node("unlimited")

        repeat(20) { index -> assertTrue(limiter.tryAcquire(unlimited, index.toLong())) }
        assertEquals(20, limiter.currentConcurrent("unlimited"))
        assertEquals(0, limiter.currentQps("missing"))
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

    private fun candidateIds(virtualModel: String): List<String> =
        LocalGatewayRepository.selectCandidateNodes(virtualModel).map { it.id }

    private fun circuitState(nodeId: String, nowMs: Long): GatewayCircuitState =
        LocalGatewayRepository.circuitSnapshot(nodeId, nowMs).state

    private fun node(
        id: String,
        priority: Int = 0,
        enabled: Boolean = true,
        weight: Int = 1,
        maxQps: Int = 0,
        maxConcurrent: Int = 0,
    ): GatewayUpstreamNode = GatewayUpstreamNode(
        id = id,
        name = "节点-$id",
        baseUrl = "https://example.com/v1",
        apiKey = "sk-$id",
        modelId = "model-$id",
        protocol = "openai",
        enabled = enabled,
        priority = priority,
        weight = weight,
        maxQps = maxQps,
        maxConcurrent = maxConcurrent,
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
