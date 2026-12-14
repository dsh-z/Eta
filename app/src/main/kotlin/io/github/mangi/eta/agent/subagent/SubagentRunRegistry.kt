package io.github.mangi.eta.agent.subagent

import android.content.Context
import android.content.SharedPreferences
import io.github.mangi.eta.agent.runtime.AgentRunCancelledException
import io.github.mangi.eta.agent.runtime.AgentRunController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** 子代理运行生命周期状态。 */
internal enum class SubagentRunStatus {
    QUEUED,
    RUNNING,
    COMPLETED,
    FAILED,
    TIMED_OUT,
    CANCELLED,
    ;

    /** 终态不再占用并发槽位，可进入历史看板。 */
    val isTerminal: Boolean
        get() = this != QUEUED && this != RUNNING
}

/**
 * 单次 Subagent run 的可观测记录。
 *
 * 运行期间由 [SubagentRunRegistry] 维护在内存 [StateFlow] 中供第 2 期看板实时订阅；
 * 结束后写入 `SharedPreferences("eta_subagent_history_v1")`，保留最近 [SubagentRunRegistry.MAX_HISTORY] 条，
 * 供进程重启后恢复历史列表。
 */
@Serializable
internal data class SubagentRunRecord(
    val subagentId: String,
    val conversationKey: String,
    val subagentType: String,
    val description: String,
    val modelName: String,
    val status: SubagentRunStatus,
    val startedAtMs: Long,
    val finishedAtMs: Long? = null,
    val elapsedMs: Long = 0L,
    val stepsCount: Int = 0,
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    val outputSummary: String = "",
    val errorMessage: String? = null,
    val snapshotJson: String? = null,
)

/**
 * 全局 Subagent 运行注册表。
 *
 * 职责：
 * 1. 维护 `QUEUED / RUNNING / 近期完成` 的 [records] 状态流；
 * 2. 以可动态调整上限的配额队列限制并发 Subagent 数量，避免多个子代理同时压垮设备；
 * 3. 持有 `subagentId -> AgentRunController` 映射，支持 UI 单独停止某个子代理；
 * 4. 将终态记录以 JSON 形式持久化到独立的 SharedPreferences（不触碰 Room）。
 *
 * 所有公开方法均线程安全；[acquireSlot] 为阻塞式排队，允许在等待期间通过 `shouldAbort` 取消。
 */
internal object SubagentRunRegistry {
    const val DEFAULT_MAX_CONCURRENT = 3
    const val MAX_HISTORY = 50

    private const val PREFS_NAME = "eta_subagent_history_v1"
    private const val KEY_HISTORY = "run_history_v1"
    private const val ABORT_POLL_MS = 100L
    private const val KEY_SEPARATOR = "\u0000"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val recordsLock = ReentrantLock()
    private val _records = MutableStateFlow<List<SubagentRunRecord>>(emptyList())

    /** 实时运行看板数据源：排队中、运行中与近期完成记录。 */
    val records: StateFlow<List<SubagentRunRecord>> = _records.asStateFlow()

    /** [records] 的语义别名，便于外部按“runs”命名订阅。 */
    val runRecords: StateFlow<List<SubagentRunRecord>>
        get() = records

    private val controllerLock = ReentrantLock()
    private val controllers = LinkedHashMap<String, AgentRunController>()

    private val slotLock = ReentrantLock()
    private val slotAvailable = slotLock.newCondition()
    private var slotLimit = DEFAULT_MAX_CONCURRENT
    private var slotsInUse = 0

    private val prefsLock = ReentrantLock()

    /** 最近一次打开的历史存储，供 [deleteHistoryBatch] 在无 Context 参数时落盘。 */
    @Volatile
    private var boundPrefs: SharedPreferences? = null

    @Volatile
    private var historyLoaded = false

    // ---------------------------------------------------------------------
    // 并发信号量
    // ---------------------------------------------------------------------

    /**
     * 阻塞式获取一个并发槽位。
     *
     * [maxConcurrent] 每次调用都会刷新当前上限，因此可以在运行期动态调高/调低全局并发度；
     * 调低时不会抢占已运行槽位，只阻止新 run 进入，不会造成死锁。
     * [shouldAbort] 在等待期间每 [ABORT_POLL_MS] 毫秒轮询一次，返回 true 时抛出
     * [AgentRunCancelledException]，让排队中的子代理能被父级或 UI 立即取消。
     */
    fun acquireSlot(
        maxConcurrent: Int = DEFAULT_MAX_CONCURRENT,
        shouldAbort: (() -> Boolean)? = null,
    ) {
        val effectiveLimit = maxConcurrent.coerceAtLeast(1)
        slotLock.withLock {
            slotLimit = effectiveLimit
            if (shouldAbort?.invoke() == true) throw AgentRunCancelledException()
            while (slotsInUse >= slotLimit) {
                try {
                    slotAvailable.await(ABORT_POLL_MS, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw AgentRunCancelledException()
                }
                if (shouldAbort?.invoke() == true) throw AgentRunCancelledException()
            }
            slotsInUse += 1
        }
    }

    /** 释放一个并发槽位；未持有槽位时调用会被安全忽略。 */
    fun releaseSlot() {
        slotLock.withLock {
            if (slotsInUse > 0) slotsInUse -= 1
            slotAvailable.signalAll()
        }
    }

    /** 当前生效的并发上限，供诊断与测试使用。 */
    fun currentSlotLimit(): Int = slotLock.withLock { slotLimit }

    /** 当前占用中的槽位数量，供诊断与测试使用。 */
    fun slotsInUse(): Int = slotLock.withLock { slotsInUse }

    // ---------------------------------------------------------------------
    // 单实例控制
    // ---------------------------------------------------------------------

    fun registerController(subagentId: String, controller: AgentRunController) {
        if (subagentId.isBlank()) return
        controllerLock.withLock {
            controllers[subagentId] = controller
        }
    }

    /** 取消指定子代理；找不到对应控制器时返回 false。 */
    fun cancelRun(subagentId: String): Boolean {
        val controller = controllerLock.withLock { controllers[subagentId] } ?: return false
        controller.cancel()
        return true
    }

    fun unregisterController(subagentId: String) {
        controllerLock.withLock {
            controllers.remove(subagentId)
        }
    }

    // ---------------------------------------------------------------------
    // 运行记录
    // ---------------------------------------------------------------------

    /** 登记一个排队中的 run；重复登记同一 (conversationKey, subagentId) 会原位覆盖。 */
    fun registerQueued(record: SubagentRunRecord) {
        val queued = record.copy(
            status = SubagentRunStatus.QUEUED,
            finishedAtMs = null,
            elapsedMs = 0L,
        )
        recordsLock.withLock {
            _records.value = ordered(upsert(_records.value, queued))
        }
    }

    /** 排队结束、真正开始执行：切换到 RUNNING 并把计时起点刷新为开跑时间。 */
    fun markRunning(
        subagentId: String,
        conversationKey: String,
        startedAtMs: Long = System.currentTimeMillis(),
    ) {
        recordsLock.withLock {
            val updated = _records.value.map { record ->
                if (record.subagentId == subagentId && record.conversationKey == conversationKey) {
                    record.copy(
                        status = SubagentRunStatus.RUNNING,
                        startedAtMs = startedAtMs,
                        finishedAtMs = null,
                    )
                } else {
                    record
                }
            }
            _records.value = ordered(updated)
        }
    }

    /**
     * 写入终态记录：更新实时状态流，并在传入 [context] 时同步持久化最近 [MAX_HISTORY] 条历史。
     * 传入 `null` 仅更新内存状态（测试或旧调用方无 Context 的场景）。
     */
    fun recordFinished(context: Context?, record: SubagentRunRecord) {
        if (!record.status.isTerminal) return
        val finishedAtMs = record.finishedAtMs ?: System.currentTimeMillis()
        val normalized = record.copy(
            finishedAtMs = finishedAtMs,
            elapsedMs = if (record.elapsedMs > 0) {
                record.elapsedMs
            } else {
                (finishedAtMs - record.startedAtMs).coerceAtLeast(0L)
            },
        )
        recordsLock.withLock {
            _records.value = ordered(upsert(_records.value, normalized))
        }
        if (context != null) {
            persist(context.applicationContext, normalized)
        }
    }

    // ---------------------------------------------------------------------
    // 持久化
    // ---------------------------------------------------------------------

    /** 应用启动时调用：把磁盘历史合并进 [records]，保证看板重启后仍可展示近期完成项。 */
    fun init(context: Context) {
        if (historyLoaded) return
        val persisted = listHistory(context)
        recordsLock.withLock {
            if (persisted.isNotEmpty()) {
                val active = _records.value.filterNot { it.status.isTerminal }
                val merged = LinkedHashMap<String, SubagentRunRecord>()
                persisted.forEach { merged[keyOf(it)] = it }
                // 当前进程内的终态记录优先于磁盘旧副本。
                _records.value.filter { it.status.isTerminal }.forEach { merged[keyOf(it)] = it }
                _records.value = ordered(active + merged.values)
            }
            historyLoaded = true
        }
    }

    /** 读取持久化历史，按结束时间倒序（最新在前），最多 [MAX_HISTORY] 条。 */
    fun listHistory(context: Context): List<SubagentRunRecord> = prefsLock.withLock {
        readHistoryLocked(preferences(context.applicationContext))
    }

    fun deleteHistory(context: Context, subagentId: String) {
        // 先绑定磁盘句柄，再复用批量删除路径，避免两条删除逻辑分叉。
        prefsLock.withLock { preferences(context.applicationContext) }
        deleteHistoryBatch(setOf(subagentId))
    }

    /**
     * 批量删除历史记录并持久化。
     *
     * [runIds] 为 `subagentId` 集合（与 [deleteHistory] 的 id 语义一致），命中多条时一次性
     * 落盘，避免逐条删除引发的 N 次读写。只移除终态记录，同 id 的活跃任务不会被误删；
     * 空集合直接返回，不触发磁盘写入。
     *
     * 磁盘句柄来自最近一次 [preferences] 调用（[init] / [recordFinished] / [listHistory]
     * 都会触发）；尚未绑定时只清理内存态，等下次写入再补齐磁盘一致性。
     */
    fun deleteHistoryBatch(runIds: Set<String>) {
        if (runIds.isEmpty()) return
        prefsLock.withLock {
            val prefs = boundPrefs
            if (prefs != null) {
                val remaining = readHistoryLocked(prefs).filterNot { it.subagentId in runIds }
                writeHistoryLocked(prefs, remaining)
            }
        }
        recordsLock.withLock {
            _records.value = _records.value.filterNot {
                it.subagentId in runIds && it.status.isTerminal
            }
        }
    }

    fun clearHistory(context: Context) {
        prefsLock.withLock {
            preferences(context.applicationContext).edit().remove(KEY_HISTORY).commit()
        }
        recordsLock.withLock {
            _records.value = _records.value.filterNot { it.status.isTerminal }
        }
    }

    /** 仅供单元测试重置内存态，不影响磁盘历史。 */
    internal fun resetForTest() {
        slotLock.withLock {
            slotsInUse = 0
            slotLimit = DEFAULT_MAX_CONCURRENT
            slotAvailable.signalAll()
        }
        controllerLock.withLock { controllers.clear() }
        recordsLock.withLock {
            _records.value = emptyList()
            historyLoaded = false
        }
    }

    private fun preferences(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).also { boundPrefs = it }

    private fun persist(context: Context, record: SubagentRunRecord) {
        prefsLock.withLock {
            val prefs = preferences(context)
            val updated = listOf(record) +
                readHistoryLocked(prefs).filterNot { keyOf(it) == keyOf(record) }
            writeHistoryLocked(prefs, updated.take(MAX_HISTORY))
        }
    }

    private fun readHistoryLocked(prefs: SharedPreferences): List<SubagentRunRecord> {
        val raw = prefs.getString(KEY_HISTORY, null)?.takeIf { it.isNotBlank() } ?: return emptyList()
        val decoded = runCatching { json.decodeFromString<List<SubagentRunRecord>>(raw) }
            .getOrElse { return emptyList() }
        return decoded
            .filter { it.status.isTerminal }
            .sortedByDescending { it.finishedAtMs ?: it.startedAtMs }
            .take(MAX_HISTORY)
    }

    private fun writeHistoryLocked(prefs: SharedPreferences, records: List<SubagentRunRecord>) {
        val bounded = records
            .filter { it.status.isTerminal }
            .distinctBy(::keyOf)
            .sortedByDescending { it.finishedAtMs ?: it.startedAtMs }
            .take(MAX_HISTORY)
        runCatching {
            prefs.edit().putString(KEY_HISTORY, json.encodeToString(bounded)).commit()
        }
    }

    private fun keyOf(record: SubagentRunRecord): String =
        record.conversationKey + KEY_SEPARATOR + record.subagentId

    private fun upsert(
        current: List<SubagentRunRecord>,
        record: SubagentRunRecord,
    ): List<SubagentRunRecord> = current.filterNot { keyOf(it) == keyOf(record) } + record

    /** 活跃项在前（按开始时间升序），终态项在后（按结束时间倒序），终态最多保留 [MAX_HISTORY] 条。 */
    private fun ordered(records: List<SubagentRunRecord>): List<SubagentRunRecord> {
        val active = records
            .filterNot { it.status.isTerminal }
            .distinctBy(::keyOf)
            .sortedBy { it.startedAtMs }
        val finished = records
            .filter { it.status.isTerminal }
            .distinctBy(::keyOf)
            .sortedByDescending { it.finishedAtMs ?: it.startedAtMs }
            .take(MAX_HISTORY)
        return active + finished
    }
}

/**
 * 单个 Subagent run 的硬熔断器。
 *
 * 步数上限与超时看门狗共享一个“只触发一次”的原子闸门：[onTrip] 回调里通常调用
 * `childController.cancel()`，因此无论多少事件并发到达都不会重复熔断。
 * 放在本文件内是为了让运行注册表与熔断策略共享同一份状态语义，并可直接单测。
 */
internal class SubagentRunBreaker(
    private val maxSteps: Int,
    private val timeoutSeconds: Int,
    private val onTrip: (SubagentRunStatus, String) -> Unit,
) {
    private val trippedStatus = AtomicReference<SubagentRunStatus?>(null)
    private val reason = AtomicReference<String?>(null)

    @Volatile
    private var watchdog: Job? = null

    val status: SubagentRunStatus?
        get() = trippedStatus.get()

    val tripReason: String?
        get() = reason.get()

    /** 启动超时看门狗；[timeoutSeconds] 非正数时为空操作。 */
    fun startWatchdog(scope: CoroutineScope) {
        if (timeoutSeconds <= 0 || watchdog != null) return
        watchdog = scope.launch {
            delay(timeoutSeconds * 1_000L)
            trip(
                SubagentRunStatus.TIMED_OUT,
                "执行超时（上限 ${timeoutSeconds} 秒），已强制终止",
            )
        }
    }

    /** 每次工具步开始时调用；达到上限立即熔断，重复调用不会二次触发。 */
    fun onStep(stepCount: Int) {
        if (maxSteps <= 0 || stepCount < maxSteps) return
        trip(
            SubagentRunStatus.FAILED,
            "达到最大步数上限（$maxSteps 步），已强制终止",
        )
    }

    /** 结束本次 run 时停止看门狗；已熔断状态保留供读取。 */
    fun stop() {
        watchdog?.cancel()
        watchdog = null
    }

    private fun trip(status: SubagentRunStatus, message: String) {
        if (!trippedStatus.compareAndSet(null, status)) return
        reason.set(message)
        watchdog?.cancel()
        watchdog = null
        onTrip(status, message)
    }
}
