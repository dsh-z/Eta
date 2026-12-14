package io.github.mangi.eta.agent.gateway

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import io.github.mangi.eta.data.repository.DefaultSecretVaultCipher
import io.github.mangi.eta.data.repository.SecretVaultCipher
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json

/**
 * 本地原生网关的配置、运行态与渠道池调度仓库。
 *
 * 持久化只用 `SharedPreferences("eta_local_gateway_v1")` + kotlinx.serialization JSON，
 * 刻意不建表、不动 Room schema，避免升级时引入数据库迁移。
 *
 * 调度状态（节点冷却、轮询游标）是进程内易失状态：网关重启后从干净状态开始，
 * 这样用户改完渠道配置不需要额外清理残留的冷却时间。
 */
internal object LocalGatewayRepository {
    private const val PREFS_NAME = "eta_local_gateway_v1"
    private const val KEY_CONFIG = "config"

    /**
     * 默认密码器：与秘钥保险箱同款 AES-GCM 实现，密钥别名独立为 [PREFS_NAME]。
     *
     * 单独持有同一个默认实例，确保 [resetForTests] 恢复默认后仍能解密同一进程内已写入的密文
     * （无 AndroidKeyStore 时 [DefaultSecretVaultCipher] 会兜底到进程内随机密钥的实现）。
     */
    private val defaultCipher: SecretVaultCipher = DefaultSecretVaultCipher(PREFS_NAME)

    /** 持久化配置（含 `apiKey`）的加解密器；单测可经 [setCipherForTests] 注入轻量实现。 */
    @Volatile
    private var cipher: SecretVaultCipher = defaultCipher

    /** 请求日志只保留最近 [MAX_LOG_ENTRIES] 条，防止长期运行时无限增长。 */
    internal const val MAX_LOG_ENTRIES = 50

    private const val STRATEGY_ROUND_ROBIN = "round_robin"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val stateLock = Any()
    private var initialized = false

    private val _config = MutableStateFlow(LocalGatewayConfig())
    private val _status = MutableStateFlow(LocalGatewayRuntimeStatus())
    private val _logs = MutableStateFlow<List<GatewayRequestLog>>(emptyList())

    val configFlow: StateFlow<LocalGatewayConfig> = _config.asStateFlow()
    val statusFlow: StateFlow<LocalGatewayRuntimeStatus> = _status.asStateFlow()
    val logsFlow: StateFlow<List<GatewayRequestLog>> = _logs.asStateFlow()

    /** nodeId → 冷却到期时间（epoch millis）。 */
    private val cooldownUntilMs = ConcurrentHashMap<String, Long>()

    /** round_robin 策略的原子游标，按虚拟模型分组隔离，避免多个分组互相拨动轮询起点。 */
    private val roundRobinCursors = ConcurrentHashMap<String, AtomicInteger>()

    /**
     * 幂等加载持久化配置。
     *
     * 重复调用不会覆盖内存中已经更新过的配置；磁盘上没有合法 JSON 时保留默认配置。
     * 这里不预置任何示例渠道，避免把用户没配过的上游误当成可用节点。
     */
    fun init(context: Context) {
        synchronized(stateLock) {
            if (initialized) return
            readPersistedConfig(context)?.let { _config.value = it }
            initialized = true
        }
    }

    /** 返回当前内存配置；传入 [context] 时顺带完成首次加载。 */
    fun currentConfig(context: Context? = null): LocalGatewayConfig {
        if (context != null) init(context)
        return _config.value
    }

    /** 保存配置并同步更新 [configFlow]；持久化失败不阻断内存态，网关仍可按当前配置运行。 */
    fun saveConfig(context: Context, config: LocalGatewayConfig) {
        synchronized(stateLock) {
            _config.value = config
            initialized = true
            runCatching {
                val rawJson = json.encodeToString(LocalGatewayConfig.serializer(), config)
                val encrypted = cipher.encrypt(rawJson)
                preferences(context).edit()
                    .putString(KEY_CONFIG, encrypted)
                    .apply()
            }
        }
    }

    fun updateStatus(status: LocalGatewayRuntimeStatus) {
        _status.value = status
    }

    /** 追加一条请求日志；超出上限时丢弃最旧的记录。 */
    fun appendLog(log: GatewayRequestLog) {
        _logs.update { current -> (current + log).takeLast(MAX_LOG_ENTRIES) }
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    /**
     * 按虚拟模型名选择候选节点，返回的顺序就是网关应当尝试的顺序。
     *
     * 规则：
     * 1. 优先找 [GatewayRouteGroup.virtualModel] 精确匹配的分组；
     * 2. 没有精确匹配时，回退到首个存在启用节点的分组；也支持直接用 node 的 id/name 指定；
     * 3. 过滤 `enabled == false` 的节点，并剔除仍在冷却期的节点；
     * 4. 若全部启用节点都在冷却期，则兜底返回全部启用节点并按冷却到期时间升序排列，
     *    避免「所有节点刚失败一次就永久无节点可用」的死锁；
     * 5. `round_robin` 分组用原子游标轮转首节点，`failover` 分组保持优先级升序。
     */
    fun selectCandidateNodes(
        virtualModel: String,
        nowMs: Long = System.currentTimeMillis(),
    ): List<GatewayUpstreamNode> {
        val groups = _config.value.groups
        val exact = groups.firstOrNull { it.virtualModel == virtualModel }
        if (exact != null) return candidatesFrom(exact, nowMs)

        // 允许把虚拟模型名直接写成某个节点 id/name，便于调试单条渠道。
        // 仍遵守 enabled / 冷却过滤；冷却中的直连节点交给下面的分组兜底逻辑处理。
        val directNode = groups.asSequence()
            .flatMap { it.nodes.asSequence() }
            .firstOrNull { it.id == virtualModel || it.name == virtualModel }
        if (directNode != null && directNode.enabled && !isNodeCoolingDown(directNode.id, nowMs)) {
            return listOf(directNode)
        }

        val fallback = groups.firstOrNull { group -> group.nodes.any { it.enabled } }
            ?: return emptyList()
        return candidatesFrom(fallback, nowMs)
    }

    /**
     * 标记节点失败并进入冷却。
     *
     * [cooldownMs] 小于等于 0 等价于立即清除冷却，方便上层用配置里的
     * `cooldownSeconds = 0` 关闭冷却机制。
     */
    fun markNodeFailed(nodeId: String, cooldownMs: Long) {
        if (nodeId.isBlank()) return
        if (cooldownMs <= 0L) {
            cooldownUntilMs.remove(nodeId)
            return
        }
        cooldownUntilMs[nodeId] = System.currentTimeMillis() + cooldownMs
    }

    fun clearNodeCooldown(nodeId: String) {
        cooldownUntilMs.remove(nodeId)
    }

    /** 查询节点是否仍在冷却；顺手清理已经到期的条目，避免 map 长期累积。 */
    fun isNodeCoolingDown(
        nodeId: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val until = cooldownUntilMs[nodeId] ?: return false
        if (until <= nowMs) {
            cooldownUntilMs.remove(nodeId, until)
            return false
        }
        return true
    }

    /** 单测注入轻量密码器，避免依赖真实 AndroidKeyStore。 */
    @VisibleForTesting
    internal fun setCipherForTests(testCipher: SecretVaultCipher) {
        cipher = testCipher
    }

    /**
     * 仅供单元测试重置内存态。
     *
     * 刻意不删除磁盘配置：这样测试可以先 [saveConfig]、再重置内存、最后 [init] 验证持久化 round-trip。
     * 同时把注入的测试密码器恢复为默认实例，避免用例之间互相污染。
     */
    @VisibleForTesting
    fun resetForTests() {
        synchronized(stateLock) {
            initialized = false
            _config.value = LocalGatewayConfig()
            _status.value = LocalGatewayRuntimeStatus()
            _logs.value = emptyList()
            cooldownUntilMs.clear()
            roundRobinCursors.clear()
            cipher = defaultCipher
        }
    }

    private fun candidatesFrom(
        group: GatewayRouteGroup,
        nowMs: Long,
    ): List<GatewayUpstreamNode> {
        val enabled = group.nodes.filter { it.enabled }
        if (enabled.isEmpty()) return emptyList()

        val available = enabled.filterNot { isNodeCoolingDown(it.id, nowMs) }
        val ordered = if (available.isNotEmpty()) {
            // sortedBy 是稳定排序：同优先级时保持用户在配置里的原始顺序。
            available.sortedBy { it.priority }
        } else {
            enabled.sortedWith(
                compareBy<GatewayUpstreamNode> { cooldownUntilMs[it.id] ?: Long.MAX_VALUE }
                    .thenBy { it.priority },
            )
        }

        return if (group.strategy == STRATEGY_ROUND_ROBIN) {
            rotateForRoundRobin(group.virtualModel, ordered)
        } else {
            ordered
        }
    }

    /** 原子游标只决定本次从哪个节点开始，返回的仍是一个完整轮转序列。 */
    private fun rotateForRoundRobin(
        key: String,
        nodes: List<GatewayUpstreamNode>,
    ): List<GatewayUpstreamNode> {
        if (nodes.size <= 1) return nodes
        val cursor = roundRobinCursors.computeIfAbsent(key) { AtomicInteger(0) }
        val offset = Math.floorMod(cursor.getAndIncrement(), nodes.size)
        if (offset == 0) return nodes
        return nodes.subList(offset, nodes.size) + nodes.subList(0, offset)
    }

    private fun readPersistedConfig(context: Context): LocalGatewayConfig? {
        val raw = preferences(context).getString(KEY_CONFIG, null)
            ?.takeIf { it.isNotBlank() }
            ?: return null

        // 兼容旧版明文 JSON：历史版本直接把 JSON 写入 KEY_CONFIG，读取时顺手迁移为密文。
        if (raw.trimStart().startsWith("{")) {
            val legacy = runCatching {
                json.decodeFromString(LocalGatewayConfig.serializer(), raw)
            }.getOrNull() ?: return null
            runCatching {
                preferences(context).edit()
                    .putString(KEY_CONFIG, cipher.encrypt(raw))
                    .apply()
            }
            return legacy
        }

        val plain = runCatching { cipher.decrypt(raw) }.getOrNull() ?: return LocalGatewayConfig()
        return runCatching {
            json.decodeFromString(LocalGatewayConfig.serializer(), plain)
        }.getOrNull()
    }

    private fun preferences(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
