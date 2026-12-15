package io.github.mangi.eta.agent.gateway

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import java.util.Calendar
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/*
 * 本地网关用量（请求数 / Token / 估算费用）的持久化统计。
 *
 * 与 [LocalGatewayRepository] 一样，只落 `SharedPreferences("eta_local_gateway_usage_v1")`
 * + kotlinx.serialization JSON：不建 Room 表、不改数据库 schema，升级时零迁移成本。
 *
 * 落盘内容只有聚合计数，不含任何密钥或请求正文，因此这里存明文 JSON
 * （不套 [io.github.mangi.eta.data.repository.SecretVaultCipher]），
 * 让统计读写保持廉价、可在设置页随时展示。
 */

/** 落盘载荷：单键存整表，避免多键写入中途失败导致各模型计数互相不一致。 */
@Serializable
internal data class GatewayUsageSnapshot(
    val entries: List<GatewayUsageEntry> = emptyList(),
    val hourlyBuckets: List<GatewayUsageBucket> = emptyList(),
    val dailyBuckets: List<GatewayUsageBucket> = emptyList(),
)

/**
 * 网关用量的进程级单例。
 *
 * 生命周期约定：
 * - [init] 幂等；进程内首次调用时把磁盘上的历史计数并入内存（磁盘为基线，内存只累加本次进程的新增量，
 *   因为 [init] 之前 [record] 没有 `Context` 可用，不会写盘，所以不会重复计数）；
 * - [record] 是热路径，只做一次内存累加 + 一次 `apply()` 异步落盘；
 * - [clear] 同时清空内存与磁盘，供「重置统计」入口调用。
 */
internal object LocalGatewayUsageStore {
    /** 独立于配置库，避免清空网关配置时误删用量历史。 */
    const val PREFERENCES_NAME = "eta_local_gateway_usage_v1"

    private const val KEY_USAGE = "usage_json"

    /** 上游未返回模型名（或名称为空）时归入的桶。 */
    internal const val UNKNOWN_MODEL = "unknown"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val lock = Any()

    /** `model -> 累计值`；[LinkedHashMap] 只为遍历顺序稳定，对外顺序由 [publishLocked] 统一排序。 */
    private val totals = LinkedHashMap<String, MutableTotals>()

    /** `bucketStartMs -> 小时桶`。 */
    private val hourlyBuckets = LinkedHashMap<Long, MutableBucket>()

    /** `bucketStartMs -> 天桶`。 */
    private val dailyBuckets = LinkedHashMap<Long, MutableBucket>()

    /** 是否已经把磁盘历史并入内存；避免重复 [init] 把同一份历史加两次。 */
    private var loaded = false

    /** [record] 没有 `Context` 参数，落盘时用 [init] 捕获的 application context。 */
    private var appContext: Context? = null

    private val _summary = MutableStateFlow(GatewayUsageSummary())

    /** 当前累计用量；UI 直接 collect 即可。 */
    val summaryFlow: StateFlow<GatewayUsageSummary> = _summary.asStateFlow()

    private class MutableTotals {
        var requests: Long = 0L
        var promptTokens: Long = 0L
        var completionTokens: Long = 0L
        var estimatedUsd: Double = 0.0
    }

    private class MutableBucket(val startMs: Long, var label: String) {
        var requests: Long = 0L
        var promptTokens: Long = 0L
        var completionTokens: Long = 0L
        var estimatedUsd: Double = 0.0
    }

    /**
     * 加载磁盘历史并记住落盘用的 `Context`。
     *
     * 重复调用是廉价空操作（只刷新 `Context`）；真正合并磁盘数据只做一次。
     */
    fun init(context: Context) {
        val application = context.applicationContext ?: context
        synchronized(lock) {
            appContext = application
            if (loaded) return
            loaded = true
            val snapshot = readSnapshot(application)
            snapshot.entries.forEach { entry -> mergeLocked(entry) }
            snapshot.hourlyBuckets.forEach { bucket -> mergeBucketLocked(bucket, hourlyBuckets) }
            snapshot.dailyBuckets.forEach { bucket -> mergeBucketLocked(bucket, dailyBuckets) }
            trimBucketsLocked(System.currentTimeMillis())
            publishLocked()
        }
    }

    /**
     * 记录一次请求的用量。
     *
     * [promptTokens] / [completionTokens] / [estimatedUsd] 为负或非有限值时按 `0` 处理，
     * 避免上游脏数据把统计减成负数；[model] 为空时归入 [UNKNOWN_MODEL]。
     */
    fun record(
        model: String,
        promptTokens: Long,
        completionTokens: Long,
        estimatedUsd: Double,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val key = model.trim().ifBlank { UNKNOWN_MODEL }
        val prompt = promptTokens.coerceAtLeast(0L)
        val completion = completionTokens.coerceAtLeast(0L)
        // NaN / Infinity 无法序列化，直接按 0 处理。
        val usd = if (estimatedUsd.isFinite() && estimatedUsd > 0.0) estimatedUsd else 0.0

        synchronized(lock) {
            val entry = totals.getOrPut(key) { MutableTotals() }
            entry.requests += 1L
            entry.promptTokens += prompt
            entry.completionTokens += completion
            entry.estimatedUsd += usd
            val (hourStartMs, hourLabel) = hourBucketOf(nowMs)
            val hourly = hourlyBuckets.getOrPut(hourStartMs) { MutableBucket(hourStartMs, hourLabel) }
            hourly.label = hourLabel
            hourly.requests += 1L
            hourly.promptTokens += prompt
            hourly.completionTokens += completion
            hourly.estimatedUsd += usd
            val (dayStartMs, dayLabel) = dayBucketOf(nowMs)
            val daily = dailyBuckets.getOrPut(dayStartMs) { MutableBucket(dayStartMs, dayLabel) }
            daily.label = dayLabel
            daily.requests += 1L
            daily.promptTokens += prompt
            daily.completionTokens += completion
            daily.estimatedUsd += usd
            trimBucketsLocked(nowMs)
            publishLocked()
            appContext?.let { context -> persistLocked(context) }
        }
    }

    /**
     * [record] 的 `Int` 重载。
     *
     * 上游响应里解析出来的 `prompt_tokens` / `completion_tokens` 以及 [GatewayRequestLog] 的
     * 对应字段都是 `Int`，有这层重载调用点就不必到处写 `.toLong()`。
     */
    fun record(
        model: String,
        promptTokens: Int,
        completionTokens: Int,
        estimatedUsd: Double,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        record(model, promptTokens.toLong(), completionTokens.toLong(), estimatedUsd, nowMs)
    }

    /** 当前汇总快照（非 Flow 的便捷读法）。 */
    fun currentSummary(): GatewayUsageSummary = _summary.value

    /**
     * 清空统计。
     *
     * [context] 为空时用 [init] 记住的 `Context` 清盘；两者都没有时只清内存。
     * 清空后再次 [init] 不会把已删除的历史合并回来。
     */
    fun clear(context: Context? = null) {
        synchronized(lock) {
            totals.clear()
            hourlyBuckets.clear()
            dailyBuckets.clear()
            loaded = true
            publishLocked()
            val target = context?.applicationContext ?: appContext
            if (target != null) {
                runCatching { preferences(target).edit().remove(KEY_USAGE).apply() }
            }
        }
    }

    /**
     * 仅供单元测试重置内存态。
     *
     * 与 [LocalGatewayRepository.resetForTests] 一致：刻意不删磁盘数据，
     * 这样测试可以先 [record] 再重置内存、最后 [init] 验证持久化 round-trip。
     */
    @VisibleForTesting
    fun resetForTests() {
        synchronized(lock) {
            totals.clear()
            hourlyBuckets.clear()
            dailyBuckets.clear()
            loaded = false
            appContext = null
            _summary.value = GatewayUsageSummary()
        }
    }

    /** 累加一条用量记录（磁盘历史与内存累计共用，保证两条路径口径一致）。 */
    private fun mergeLocked(entry: GatewayUsageEntry) {
        val key = entry.model.trim().ifBlank { UNKNOWN_MODEL }
        val target = totals.getOrPut(key) { MutableTotals() }
        target.requests += entry.requests.coerceAtLeast(0L)
        target.promptTokens += entry.promptTokens.coerceAtLeast(0L)
        target.completionTokens += entry.completionTokens.coerceAtLeast(0L)
        target.estimatedUsd += if (entry.estimatedUsd.isFinite() && entry.estimatedUsd > 0.0) {
            entry.estimatedUsd
        } else {
            0.0
        }
    }

    /** 合并一条持久化的趋势桶（同一时间桶的磁盘历史与内存新增量相加）。 */
    private fun mergeBucketLocked(
        bucket: GatewayUsageBucket,
        target: LinkedHashMap<Long, MutableBucket>,
    ) {
        val merged = target.getOrPut(bucket.bucketStartMs) {
            MutableBucket(bucket.bucketStartMs, bucket.label)
        }
        if (bucket.label.isNotBlank()) merged.label = bucket.label
        merged.requests += bucket.requests.coerceAtLeast(0L)
        merged.promptTokens += bucket.promptTokens.coerceAtLeast(0L)
        merged.completionTokens += bucket.completionTokens.coerceAtLeast(0L)
        merged.estimatedUsd += if (bucket.estimatedUsd.isFinite() && bucket.estimatedUsd > 0.0) {
            bucket.estimatedUsd
        } else {
            0.0
        }
    }

    /** 裁剪超出最近 24 小时 / 最近 7 天窗口的过期桶；调用方须持 [lock]。 */
    private fun trimBucketsLocked(nowMs: Long) {
        val hourCutoffMs = hourCutoffMs(nowMs)
        hourlyBuckets.entries.removeAll { (startMs, _) -> startMs < hourCutoffMs }
        val dayCutoffMs = dayCutoffMs(nowMs)
        dailyBuckets.entries.removeAll { (startMs, _) -> startMs < dayCutoffMs }
    }

    /** 重新计算并发布汇总；调用方须持 [lock]。 */
    private fun publishLocked() {
        val entries = totals.map { (model, value) ->
            GatewayUsageEntry(
                model = model,
                requests = value.requests,
                promptTokens = value.promptTokens,
                completionTokens = value.completionTokens,
                estimatedUsd = value.estimatedUsd,
            )
        }.sortedWith(
            compareByDescending<GatewayUsageEntry> { it.requests }.thenBy { it.model },
        )
        _summary.value = GatewayUsageSummary(
            totalRequests = entries.sumOf { it.requests },
            totalPromptTokens = entries.sumOf { it.promptTokens },
            totalCompletionTokens = entries.sumOf { it.completionTokens },
            totalEstimatedUsd = entries.sumOf { it.estimatedUsd },
            byModel = entries,
            hourlyTrend = hourlyBuckets.values
                .sortedBy { it.startMs }
                .map { it.toUsageBucket() },
            dailyTrend = dailyBuckets.values
                .sortedBy { it.startMs }
                .map { it.toUsageBucket() },
        )
    }

    private fun MutableBucket.toUsageBucket(): GatewayUsageBucket = GatewayUsageBucket(
        bucketStartMs = startMs,
        label = label,
        requests = requests,
        promptTokens = promptTokens,
        completionTokens = completionTokens,
        estimatedUsd = estimatedUsd,
    )

    /** 落盘当前汇总；调用方须持 [lock]。写失败只丢历史，不影响正在运行的网关。 */
    private fun persistLocked(context: Context) {
        runCatching {
            val payload = GatewayUsageSnapshot(
                entries = _summary.value.byModel,
                hourlyBuckets = _summary.value.hourlyTrend,
                dailyBuckets = _summary.value.dailyTrend,
            )
            val raw = json.encodeToString(GatewayUsageSnapshot.serializer(), payload)
            preferences(context).edit().putString(KEY_USAGE, raw).apply()
        }
    }

    private fun readSnapshot(context: Context): GatewayUsageSnapshot {
        val raw = preferences(context).getString(KEY_USAGE, null)
            ?.takeIf { it.isNotBlank() }
            ?: return GatewayUsageSnapshot()
        return runCatching {
            json.decodeFromString(GatewayUsageSnapshot.serializer(), raw)
        }.getOrDefault(GatewayUsageSnapshot())
    }

    private fun preferences(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    private fun hourBucketOf(nowMs: Long): Pair<Long, String> {
        val calendar = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val label = String.format(Locale.US, "%02d:00", calendar.get(Calendar.HOUR_OF_DAY))
        return calendar.timeInMillis to label
    }

    private fun dayBucketOf(nowMs: Long): Pair<Long, String> {
        val calendar = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val label = String.format(
            Locale.US,
            "%02d-%02d",
            calendar.get(Calendar.MONTH) + 1,
            calendar.get(Calendar.DAY_OF_MONTH),
        )
        return calendar.timeInMillis to label
    }

    private fun hourCutoffMs(nowMs: Long): Long {
        val calendar = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            add(Calendar.HOUR_OF_DAY, -23)
        }
        return calendar.timeInMillis
    }

    private fun dayCutoffMs(nowMs: Long): Long {
        val calendar = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            add(Calendar.DAY_OF_YEAR, -6)
        }
        return calendar.timeInMillis
    }
}
