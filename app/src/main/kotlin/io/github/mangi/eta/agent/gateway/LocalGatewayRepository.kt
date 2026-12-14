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

    private const val STRATEGY_FAILOVER = "failover"
    private const val STRATEGY_ROUND_ROBIN = "round_robin"
    private const val STRATEGY_WEIGHTED = "weighted"

    private val KNOWN_STRATEGIES = setOf(STRATEGY_FAILOVER, STRATEGY_ROUND_ROBIN, STRATEGY_WEIGHTED)

    /** 复用 `ProviderCredentialRepository` 凭证的认证方式；这类节点的 `apiKey` 存的是 providerId，不是密钥。 */
    private const val AUTH_OPENAI_CHATGPT = "openai_chatgpt"
    private const val AUTH_XAI_GROK = "xai_grok"

    private val OAUTH_AUTH_MODES = setOf(AUTH_OPENAI_CHATGPT, AUTH_XAI_GROK)

    /** WorkBuddy 走独立会话鉴权，节点的 `apiKey` 只是渠道标识，不属于需要脱敏的静态 Key。 */
    private const val PROTOCOL_WORKBUDDY = "workbuddy"

    /** 导入配置时允许的冷却上限（7 天）；超过基本可以断定是写错的配置。 */
    internal const val MAX_IMPORT_COOLDOWN_SECONDS = 7 * 24 * 60 * 60

    /** 指数退避的冷却上限：10 分钟。 */
    internal const val MAX_COOLDOWN_MS = 10 * 60 * 1000L

    /** 单个节点的权重上限，避免配置写错导致游标数值溢出。 */
    private const val MAX_WEIGHT = 10_000

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /** 导出用的 Json：`prettyPrint` 让人工查看/比对配置文件时不必再格式化一次。 */
    private val exportJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val stateLock = Any()
    private var initialized = false

    private val _config = MutableStateFlow(LocalGatewayConfig())
    private val _status = MutableStateFlow(LocalGatewayRuntimeStatus())
    private val _logs = MutableStateFlow<List<GatewayRequestLog>>(emptyList())

    val configFlow: StateFlow<LocalGatewayConfig> = _config.asStateFlow()
    val statusFlow: StateFlow<LocalGatewayRuntimeStatus> = _status.asStateFlow()
    val logsFlow: StateFlow<List<GatewayRequestLog>> = _logs.asStateFlow()

    /**
     * 节点熔断器条目。
     *
     * 用可变类而不是 data class，保证 [markNodeFailed] 等热路径不需要为每次状态变更复制对象；
     * 所有读写都必须在 [circuitLock] 内进行。
     */
    private class CircuitEntry {
        var state: GatewayCircuitState = GatewayCircuitState.CLOSED
        var consecutiveFailures: Int = 0
        var cooldownUntilMs: Long = 0L

        /** 半开状态下探测请求是否已放行（只允许 1 个在途探测）。 */
        var probeInFlight: Boolean = false
    }

    private val circuitLock = Any()
    private val circuits = HashMap<String, CircuitEntry>()

    /** round_robin 策略的原子游标，按虚拟模型分组隔离，避免多个分组互相拨动轮询起点。 */
    private val roundRobinCursors = ConcurrentHashMap<String, AtomicInteger>()

    /** weighted 策略的平滑加权轮询游标，key 为 `分组虚拟模型#节点 id`。 */
    private val weightedCurrentWeights = ConcurrentHashMap<String, Int>()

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

    /**
     * 导出当前配置为可读 JSON。
     *
     * [includeApiKeys] 默认 `false`：所有「静态 Key」节点（[GatewayUpstreamNode.authMode] 不是已知
     * OAuth 模式、且 `protocol != "workbuddy"`）的 `apiKey` 置空，并清空
     * [LocalGatewayConfig.inboundApiKey]，方便把配置贴到 issue / 分享给他人。
     * OAuth（`openai_chatgpt` / `xai_grok`）与 WorkBuddy 节点的 `apiKey` 只是 providerId /
     * 渠道标识，保留才能还原路由。
     */
    fun exportConfigJson(includeApiKeys: Boolean = false): String {
        val config = if (includeApiKeys) {
            _config.value
        } else {
            redactConfig(_config.value)
        }
        return exportJson.encodeToString(LocalGatewayConfig.serializer(), config)
    }

    /**
     * 校验并导入配置 JSON，成功后立即持久化并刷新 [configFlow]。
     *
     * 失败只返回 [Result.failure]，不会改动当前配置；错误信息可直接展示给用户。
     */
    fun importConfigJson(context: Context, rawJson: String): Result<LocalGatewayConfig> {
        val raw = rawJson.trim()
        if (raw.isEmpty()) {
            return Result.failure(IllegalArgumentException("配置内容为空"))
        }
        val parsed = runCatching {
            json.decodeFromString(LocalGatewayConfig.serializer(), raw)
        }.getOrElse { error ->
            return Result.failure(
                IllegalArgumentException("配置 JSON 解析失败：${error.message ?: error::class.simpleName}"),
            )
        }
        validateConfig(parsed)?.let { message ->
            return Result.failure(IllegalArgumentException(message))
        }
        return runCatching {
            saveConfig(context, parsed)
            parsed
        }
    }

    /** 脱敏：抹掉静态 `apiKey` 与入站鉴权 Key，路由结构与其余字段保持原样。 */
    private fun redactConfig(config: LocalGatewayConfig): LocalGatewayConfig = config.copy(
        inboundApiKey = "",
        groups = config.groups.map { group ->
            group.copy(
                nodes = group.nodes.map { node ->
                    if (isStaticApiKeyNode(node)) node.copy(apiKey = "") else node
                },
            )
        },
    )

    /** 该节点的 `apiKey` 是真密钥（需要脱敏），而不是 providerId / WorkBuddy 渠道标识。 */
    internal fun isStaticApiKeyNode(node: GatewayUpstreamNode): Boolean {
        val mode = node.authMode.trim().lowercase()
        if (mode in OAUTH_AUTH_MODES) return false
        return !node.protocol.trim().equals(PROTOCOL_WORKBUDDY, ignoreCase = true)
    }

    /**
     * 导入前的最小合法性校验；返回 `null` 表示通过，否则返回可展示的中文错误信息。
     *
     * 刻意只拦「一定跑不起来」的配置（端口越界、缺模型名、地址不是 http(s)、重复 id 等），
     * 不给可选字段加额外约束，避免用户手写配置被莫名其妙拒绝。
     */
    internal fun validateConfig(config: LocalGatewayConfig): String? {
        if (config.preferredPort !in 1..65535) {
            return "监听端口必须在 1-65535 之间：${config.preferredPort}"
        }
        if (config.cooldownSeconds < 0) {
            return "冷却秒数不能为负数：${config.cooldownSeconds}"
        }
        if (config.cooldownSeconds > MAX_IMPORT_COOLDOWN_SECONDS) {
            return "冷却秒数不能超过 $MAX_IMPORT_COOLDOWN_SECONDS：${config.cooldownSeconds}"
        }
        val seenModels = HashSet<String>()
        val seenNodeIds = HashSet<String>()
        config.groups.forEach { group ->
            val virtualModel = group.virtualModel.trim()
            if (virtualModel.isEmpty()) return "存在缺少虚拟模型名的路由分组"
            if (!seenModels.add(virtualModel)) return "路由分组的虚拟模型名重复：$virtualModel"
            if (group.strategy.trim().lowercase() !in KNOWN_STRATEGIES) {
                return "不支持的路由策略：${group.strategy}（分组 $virtualModel）"
            }
            group.nodes.forEach { node ->
                if (node.id.isBlank()) return "分组 $virtualModel 存在缺少 id 的节点"
                if (!seenNodeIds.add(node.id)) return "节点 id 重复：${node.id}"
                if (node.modelId.isBlank()) return "节点 ${node.id} 缺少上游模型 ID"
                val baseUrl = node.baseUrl.trim()
                if (!baseUrl.startsWith("http://") && !baseUrl.startsWith("https://")) {
                    return "节点 ${node.id} 的地址必须是 http(s) 链接：${node.baseUrl}"
                }
                if (node.weight < 0) return "节点 ${node.id} 的权重不能为负数"
                if (node.maxQps < 0) return "节点 ${node.id} 的 QPS 上限不能为负数"
                if (node.maxConcurrent < 0) return "节点 ${node.id} 的并发上限不能为负数"
            }
        }
        return null
    }

    /** 追加一条请求日志；超出上限时丢弃最旧的记录。 */
    fun appendLog(log: GatewayRequestLog) {
        _logs.update { current -> (current + log).takeLast(MAX_LOG_ENTRIES) }
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    /**
     * 解析虚拟模型命中的分组，供上层提取 [GatewayRouteGroup] 上的参数覆写。
     *
     * 匹配顺序与 [selectCandidateNodes] 一致：
     * 1. [GatewayRouteGroup.virtualModel] 精确匹配；
     * 2. [GatewayRouteGroup.modelAliases] 精确匹配；
     * 3. 通配符（`virtualModel` / `modelAliases` 中含 `*`）最长前缀匹配，`*` 本身作为兜底；
     * 4. 节点 id/name 直连时返回该节点所在的分组。
     *
     * 未命中返回 `null`，由调用方决定兜底策略（例如不追加任何覆写）。
     */
    fun resolveRouteGroup(virtualModel: String): GatewayRouteGroup? {
        val model = virtualModel.trim()
        if (model.isEmpty()) return null
        val groups = _config.value.groups
        matchGroup(groups, model)?.let { return it }
        return groups.firstOrNull { group ->
            group.nodes.any { it.id == model || it.name == model }
        }
    }

    /**
     * 按虚拟模型名选择候选节点，返回的顺序就是网关应当尝试的顺序。
     *
     * 规则：
     * 1. `virtualModel` 精确匹配 → `modelAliases` 精确匹配 → 通配符最长前缀匹配；
     * 2. 没有分组命中时，回退到首个存在启用节点的分组；也支持直接用 node 的 id/name 指定；
     * 3. 过滤 `enabled == false` 的节点，并剔除处于熔断 [GatewayCircuitState.OPEN] 的节点；
     * 4. 若全部启用节点都在熔断期，则兜底返回全部启用节点并按冷却到期时间升序排列，
     *    避免「所有节点刚失败一次就永久无节点可用」的死锁；
     * 5. `round_robin` 用原子游标轮转首节点，`weighted` 用平滑加权轮询决定首节点，
     *    `failover` 保持优先级升序。
     */
    fun selectCandidateNodes(
        virtualModel: String,
        nowMs: Long = System.currentTimeMillis(),
    ): List<GatewayUpstreamNode> {
        val model = virtualModel.trim()
        val groups = _config.value.groups
        matchGroup(groups, model)?.let { return candidatesFrom(it, nowMs) }

        // 允许把虚拟模型名直接写成某个节点 id/name，便于调试单条渠道。
        // 仍遵守 enabled / 熔断过滤；熔断中的直连节点交给下面的分组兜底逻辑处理。
        val directNode = groups.asSequence()
            .flatMap { it.nodes.asSequence() }
            .firstOrNull { it.id == model || it.name == model }
        if (directNode != null && directNode.enabled && !isNodeCoolingDown(directNode.id, nowMs)) {
            return listOf(directNode)
        }

        val fallback = groups.firstOrNull { group -> group.nodes.any { it.enabled } }
            ?: return emptyList()
        return candidatesFrom(fallback, nowMs)
    }

    /**
     * 标记节点失败并推进熔断状态。
     *
     * 连续失败次数 `n` 对应冷却 `min([baseCooldownMs] * 2^(n-1), [MAX_COOLDOWN_MS])`；
     * 半开状态下的探测失败同样会累加失败次数，从而让退避翻倍。
     * [baseCooldownMs] 小于等于 0 等价于立即清除熔断，方便上层用配置里的
     * `cooldownSeconds = 0` 关闭熔断机制。
     */
    fun markNodeFailed(
        nodeId: String,
        baseCooldownMs: Long,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (nodeId.isBlank()) return
        synchronized(circuitLock) {
            if (baseCooldownMs <= 0L) {
                circuits.remove(nodeId)
                return
            }
            val entry = circuits.getOrPut(nodeId) { CircuitEntry() }
            refreshOpenEntry(entry, nowMs)
            entry.consecutiveFailures += 1
            val cooldown = backoffDelayMs(baseCooldownMs, entry.consecutiveFailures)
            entry.state = GatewayCircuitState.OPEN
            entry.cooldownUntilMs = nowMs + cooldown
            entry.probeInFlight = false
        }
    }

    /** 兼容旧调用点：只给基础冷却时长时按当前时间推进熔断。 */
    fun markNodeFailed(nodeId: String, cooldownMs: Long) {
        markNodeFailed(nodeId, baseCooldownMs = cooldownMs)
    }

    /** 节点请求成功：熔断回到 [GatewayCircuitState.CLOSED] 并清零失败计数。 */
    fun markNodeSucceeded(nodeId: String) {
        if (nodeId.isBlank()) return
        synchronized(circuitLock) {
            circuits.remove(nodeId)
        }
    }

    /** 查询节点熔断快照；[GatewayCircuitState.OPEN] 到期会顺手推进为半开。 */
    fun circuitSnapshot(
        nodeId: String,
        nowMs: Long = System.currentTimeMillis(),
    ): GatewayNodeCircuitSnapshot {
        synchronized(circuitLock) {
            val entry = circuits[nodeId]
                ?: return GatewayNodeCircuitSnapshot(GatewayCircuitState.CLOSED, 0, 0L)
            refreshOpenEntry(entry, nowMs)
            val remaining = if (entry.state == GatewayCircuitState.OPEN) {
                (entry.cooldownUntilMs - nowMs).coerceAtLeast(0L)
            } else {
                0L
            }
            return GatewayNodeCircuitSnapshot(
                state = entry.state,
                consecutiveFailures = entry.consecutiveFailures,
                cooldownRemainingMs = remaining,
            )
        }
    }

    /**
     * 半开状态下抢占唯一的探测名额。
     *
     * 命中返回 `true`，此后同一节点在 [markNodeSucceeded] / [markNodeFailed] /
     * [clearNodeCooldown] 之前都不会再放行探测请求。
     */
    fun tryAcquireProbe(
        nodeId: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (nodeId.isBlank()) return false
        synchronized(circuitLock) {
            val entry = circuits[nodeId] ?: return false
            refreshOpenEntry(entry, nowMs)
            if (entry.state != GatewayCircuitState.HALF_OPEN) return false
            if (entry.probeInFlight) return false
            entry.probeInFlight = true
            return true
        }
    }

    /**
     * 回滚 [tryAcquireProbe] 抢占的探测名额。
     *
     * 半开探测在真正发往上游前若被本地限流拒绝，请求并未发出，必须归还名额；
     * 否则节点会停留在「探测在途」而永久拒绝后续探测。仅当节点当前仍为
     * [GatewayCircuitState.HALF_OPEN] 时清零，避免误改已转 OPEN/CLOSED 的状态。
     */
    fun releaseProbe(nodeId: String) {
        if (nodeId.isBlank()) return
        synchronized(circuitLock) {
            val entry = circuits[nodeId] ?: return
            if (entry.state == GatewayCircuitState.HALF_OPEN) {
                entry.probeInFlight = false
            }
        }
    }

    /** 清除节点的冷却与熔断状态（UI 手动解除、或上层判定成功时调用）。 */
    fun clearNodeCooldown(nodeId: String) {
        markNodeSucceeded(nodeId)
    }

    /** 查询节点是否仍在熔断退避期；半开状态视为可用（由 [tryAcquireProbe] 控制探测名额）。 */
    fun isNodeCoolingDown(
        nodeId: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        synchronized(circuitLock) {
            val entry = circuits[nodeId] ?: return false
            refreshOpenEntry(entry, nowMs)
            return entry.state == GatewayCircuitState.OPEN
        }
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
            synchronized(circuitLock) { circuits.clear() }
            roundRobinCursors.clear()
            weightedCurrentWeights.clear()
            cipher = defaultCipher
        }
    }

    /**
     * 顺序：`virtualModel` 精确 → `modelAliases` 精确 → 通配符最长前缀。
     *
     * 通配符匹配同时覆盖 [GatewayRouteGroup.virtualModel] 与 [GatewayRouteGroup.modelAliases]。
     */
    private fun matchGroup(
        groups: List<GatewayRouteGroup>,
        model: String,
    ): GatewayRouteGroup? {
        if (model.isEmpty()) return null
        groups.firstOrNull { it.virtualModel == model }?.let { return it }
        groups.firstOrNull { group -> group.modelAliases.any { it == model } }?.let { return it }
        return wildcardGroup(groups, model)
    }

    /** 通配符匹配：`claude-*`、`openai` 斜杠前缀加 `*`、单个 `*` 兜底等；前后固定片段越长优先级越高。 */
    private fun wildcardGroup(
        groups: List<GatewayRouteGroup>,
        model: String,
    ): GatewayRouteGroup? {
        var best: GatewayRouteGroup? = null
        var bestScore = -1
        groups.forEach { group ->
            val patterns = ArrayList<String>(group.modelAliases.size + 1)
            patterns.add(group.virtualModel)
            patterns.addAll(group.modelAliases)
            patterns.forEach { pattern ->
                val score = wildcardScore(pattern, model) ?: return@forEach
                if (score > bestScore) {
                    bestScore = score
                    best = group
                }
            }
        }
        return best
    }

    /** 返回匹配得分（前后固定片段长度之和），不匹配返回 `null`。 */
    private fun wildcardScore(pattern: String, model: String): Int? {
        val firstStar = pattern.indexOf('*')
        if (firstStar < 0) return null
        val prefix = pattern.substring(0, firstStar)
        val suffix = pattern.substring(pattern.lastIndexOf('*') + 1)
        if (!model.startsWith(prefix) || !model.endsWith(suffix)) return null
        if (model.length < prefix.length + suffix.length) return null
        return prefix.length + suffix.length
    }

    private fun candidatesFrom(
        group: GatewayRouteGroup,
        nowMs: Long,
    ): List<GatewayUpstreamNode> {
        val enabled = group.nodes.filter { it.enabled }
        if (enabled.isEmpty()) return emptyList()

        val available = enabled.filterNot { isNodeCoolingDown(it.id, nowMs) }
        val ordered: List<GatewayUpstreamNode> = if (available.isNotEmpty()) {
            // sortedBy 是稳定排序：同优先级时保持用户在配置里的原始顺序。
            available.sortedBy { it.priority }
        } else {
            enabled.sortedWith(
                compareBy<GatewayUpstreamNode> { cooldownUntilOrMax(it.id, nowMs) }
                    .thenBy { it.priority },
            )
        }

        // 全员熔断的兜底列表只按“最早恢复”排序，不再套用轮询/加权，避免掩盖熔断状态。
        if (available.isEmpty()) return ordered
        return when (group.strategy) {
            STRATEGY_ROUND_ROBIN -> rotateForRoundRobin(group.virtualModel, ordered)
            STRATEGY_WEIGHTED -> orderByWeighted(group.virtualModel, ordered)
            else -> ordered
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

    /**
     * 平滑加权轮询（nginx 算法）：每轮给所有可用节点加上自身权重，选当前权重最大的节点，
     * 再让它减去总权重。多轮下来各节点被选中的次数严格按权重分配，且不会出现连续潮汐。
     *
     * 返回的列表把本次选中的节点放在首位，其余保持优先级顺序，方便上层顺序故障转移。
     */
    private fun orderByWeighted(
        key: String,
        nodes: List<GatewayUpstreamNode>,
    ): List<GatewayUpstreamNode> {
        if (nodes.size <= 1) return nodes
        val effective = IntArray(nodes.size) { nodes[it].weight.coerceIn(0, MAX_WEIGHT) }
        val total = effective.sum()
        if (total <= 0) return nodes

        synchronized(weightedCurrentWeights) {
            val current = IntArray(nodes.size) { index ->
                val cursorKey = "$key#${nodes[index].id}"
                val next = (weightedCurrentWeights[cursorKey] ?: 0) + effective[index]
                weightedCurrentWeights[cursorKey] = next
                next
            }
            var bestIndex = -1
            for (index in nodes.indices) {
                if (effective[index] <= 0) continue
                if (bestIndex < 0 || current[index] > current[bestIndex]) bestIndex = index
            }
            if (bestIndex < 0) return nodes
            weightedCurrentWeights["$key#${nodes[bestIndex].id}"] = current[bestIndex] - total
            return (0 until nodes.size)
                .sortedWith(compareBy<Int> { if (it == bestIndex) 0 else 1 }.thenBy { it })
                .map { nodes[it] }
        }
    }

    /** 指数退避：`min(base * 2^(failures-1), MAX_COOLDOWN_MS)`，带溢出保护。 */
    private fun backoffDelayMs(baseCooldownMs: Long, failures: Int): Long {
        val base = baseCooldownMs.coerceAtLeast(1L)
        val exponent = (failures - 1).coerceIn(0, 20)
        val factor = 1L shl exponent
        val delay = if (base > MAX_COOLDOWN_MS / factor) MAX_COOLDOWN_MS else base * factor
        return delay.coerceAtMost(MAX_COOLDOWN_MS)
    }

    /** 冷却到期把 [GatewayCircuitState.OPEN] 推进为 [GatewayCircuitState.HALF_OPEN]；调用方须持 [circuitLock]。 */
    private fun refreshOpenEntry(entry: CircuitEntry, nowMs: Long) {
        if (entry.state == GatewayCircuitState.OPEN && nowMs >= entry.cooldownUntilMs) {
            entry.state = GatewayCircuitState.HALF_OPEN
            entry.cooldownUntilMs = 0L
            entry.probeInFlight = false
        }
    }

    /** 冷却到期时间；非熔断节点返回 [Long.MAX_VALUE]，让兜底排序把它放到最后。 */
    private fun cooldownUntilOrMax(nodeId: String, nowMs: Long): Long {
        synchronized(circuitLock) {
            val entry = circuits[nodeId] ?: return Long.MAX_VALUE
            refreshOpenEntry(entry, nowMs)
            return if (entry.state == GatewayCircuitState.OPEN) {
                entry.cooldownUntilMs
            } else {
                Long.MAX_VALUE
            }
        }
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
