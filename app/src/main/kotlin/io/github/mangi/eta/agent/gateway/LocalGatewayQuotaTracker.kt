package io.github.mangi.eta.agent.gateway

import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 单个上游节点的配额快照。
 *
 * 字段全部可为 null：上游并不保证每次响应都带全量配额头，
 * 未观测到的维度保持 null，避免把“未知”误判成“已耗尽”。
 */
internal data class GatewayQuotaState(
    val nodeId: String,
    val remainingRequests: Long? = null,
    val remainingTokens: Long? = null,
    val limitRequests: Long? = null,
    val limitTokens: Long? = null,
    val resetRequestsAtMs: Long? = null,
    val resetTokensAtMs: Long? = null,
    val retryAfterAtMs: Long? = null,
    val observedAtMs: Long = 0L,
) {
    /** 请求额度剩余 0 且重置时间尚未到达。 */
    fun isRequestsExhausted(nowMs: Long): Boolean =
        remainingRequests != null && remainingRequests <= 0L &&
            (resetRequestsAtMs == null || resetRequestsAtMs > nowMs)

    /** Token 额度剩余 0 且重置时间尚未到达。 */
    fun isTokensExhausted(nowMs: Long): Boolean =
        remainingTokens != null && remainingTokens <= 0L &&
            (resetTokensAtMs == null || resetTokensAtMs > nowMs)

    /** `retry-after` 尚未到期。 */
    fun isRetryAfterActive(nowMs: Long): Boolean =
        retryAfterAtMs != null && retryAfterAtMs > nowMs

    /** 任一维度判定为额度耗尽或处于 retry-after 冷却中。 */
    fun isDepleted(nowMs: Long): Boolean =
        isRequestsExhausted(nowMs) || isTokensExhausted(nowMs) || isRetryAfterActive(nowMs)

    /** 距离下一次可用（所有已知限制解除）还剩多少毫秒；已可用时返回 0。 */
    fun cooldownRemainingMs(nowMs: Long): Long {
        val candidates = buildList {
            if (remainingRequests != null && remainingRequests <= 0L) resetRequestsAtMs?.let(::add)
            if (remainingTokens != null && remainingTokens <= 0L) resetTokensAtMs?.let(::add)
            retryAfterAtMs?.let(::add)
        }
        val until = candidates.maxOrNull() ?: return 0L
        return (until - nowMs).coerceAtLeast(0L)
    }
}

/**
 * 本地网关的配额头感知追踪器（纯 JVM，不依赖 Android / OkHttp）。
 *
 * 输入是上游响应头，解析并维护每个节点的：
 * - `x-ratelimit-remaining-requests` / `x-ratelimit-remaining-tokens`
 * - `x-ratelimit-limit-requests` / `x-ratelimit-limit-tokens`
 * - `x-ratelimit-reset-requests` / `x-ratelimit-reset-tokens`
 * - `retry-after`
 *
 * 供调度（避开已耗尽节点）与 UI 展示读取。状态为进程内易失数据，
 * 与网关冷却/轮询状态保持同一生命周期。
 */
internal object LocalGatewayQuotaTracker {
    private val states = ConcurrentHashMap<String, GatewayQuotaState>()

    /**
     * 记录一次上游响应头。没有任何可识别配额头时保留旧状态不变；
     * 返回更新后的快照（节点为空或没有任何历史/新头时返回 null）。
     */
    fun observe(
        nodeId: String,
        headers: Map<String, String>,
        nowMs: Long = System.currentTimeMillis(),
    ): GatewayQuotaState? {
        if (nodeId.isBlank()) return null
        val normalized = linkedMapOf<String, String>()
        headers.forEach { (name, value) ->
            val key = name.trim().lowercase(Locale.ROOT)
            if (key.isNotEmpty()) normalized[key] = value.trim()
        }
        val hasRateHeaders = normalized.keys.any { it.startsWith("x-ratelimit-") }
        val hasRetryAfter = normalized.containsKey("retry-after")
        if (!hasRateHeaders && !hasRetryAfter) return states[nodeId]

        val current = states[nodeId] ?: GatewayQuotaState(nodeId = nodeId)
        val next = current.copy(
            remainingRequests = parseLongHeader(normalized, "x-ratelimit-remaining-requests")
                ?: current.remainingRequests,
            remainingTokens = parseLongHeader(normalized, "x-ratelimit-remaining-tokens")
                ?: current.remainingTokens,
            limitRequests = parseLongHeader(normalized, "x-ratelimit-limit-requests")
                ?: current.limitRequests,
            limitTokens = parseLongHeader(normalized, "x-ratelimit-limit-tokens")
                ?: current.limitTokens,
            resetRequestsAtMs = parseResetHeader(normalized, "x-ratelimit-reset-requests", nowMs)
                ?: current.resetRequestsAtMs,
            resetTokensAtMs = parseResetHeader(normalized, "x-ratelimit-reset-tokens", nowMs)
                ?: current.resetTokensAtMs,
            retryAfterAtMs = when {
                hasRetryAfter -> parseRetryAfterEpochMs(normalized.getValue("retry-after"), nowMs)
                    ?: current.retryAfterAtMs
                // 新响应带有常规配额头且不再携带 retry-after，视为已离开限流窗口。
                hasRateHeaders -> null
                else -> current.retryAfterAtMs
            },
            observedAtMs = nowMs,
        )
        states[nodeId] = next
        return next
    }

    fun snapshot(nodeId: String): GatewayQuotaState? = states[nodeId]

    fun snapshots(): Map<String, GatewayQuotaState> = states.toMap()

    fun isDepleted(nodeId: String, nowMs: Long = System.currentTimeMillis()): Boolean =
        states[nodeId]?.isDepleted(nowMs) ?: false

    fun cooldownRemainingMs(nodeId: String, nowMs: Long = System.currentTimeMillis()): Long =
        states[nodeId]?.cooldownRemainingMs(nowMs) ?: 0L

    fun remove(nodeId: String) {
        states.remove(nodeId)
    }

    fun clear() {
        states.clear()
    }

    internal fun parseDurationMs(raw: String): Long? {
        val value = raw.trim().lowercase(Locale.ROOT)
        if (value.isEmpty()) return null
        val regex = Regex("""(\d+(?:\.\d+)?)(ms|s|m|h|d)""")
        var matched = false
        var total = 0.0
        var index = 0
        for (match in regex.findAll(value)) {
            if (match.range.first != index) return null
            index = match.range.last + 1
            matched = true
            val amount = match.groupValues[1].toDoubleOrNull() ?: return null
            val unitMs = when (match.groupValues[2]) {
                "ms" -> 1.0
                "s" -> 1_000.0
                "m" -> 60_000.0
                "h" -> 3_600_000.0
                "d" -> 86_400_000.0
                else -> return null
            }
            total += amount * unitMs
        }
        if (!matched || index != value.length) return null
        return total.toLong()
    }

    internal fun parseResetEpochMs(raw: String, nowMs: Long): Long? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        parseDurationMs(value)?.let { return nowMs + it }
        val numeric = value.toDoubleOrNull() ?: return runCatching {
            java.time.Instant.parse(value).toEpochMilli()
        }.getOrNull()
        return when {
            numeric >= 1_000_000_000_000.0 -> numeric.toLong()
            numeric >= 1_000_000_000.0 -> (numeric * 1_000.0).toLong()
            numeric >= 0.0 -> nowMs + (numeric * 1_000.0).toLong()
            else -> null
        }
    }

    internal fun parseRetryAfterEpochMs(raw: String, nowMs: Long): Long? {
        val value = raw.trim()
        if (value.isEmpty()) return null
        val seconds = value.toDoubleOrNull()
        if (seconds != null) return nowMs + (seconds.coerceAtLeast(0.0) * 1_000.0).toLong()
        val zoned = runCatching {
            ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME)
        }.getOrNull()
        return zoned?.toInstant()?.toEpochMilli()
    }

    private fun parseLongHeader(headers: Map<String, String>, name: String): Long? =
        headers[name]?.trim()?.let { value ->
            value.toLongOrNull() ?: value.toDoubleOrNull()?.toLong()
        }

    private fun parseResetHeader(headers: Map<String, String>, name: String, nowMs: Long): Long? =
        headers[name]?.let { parseResetEpochMs(it, nowMs) }
}
