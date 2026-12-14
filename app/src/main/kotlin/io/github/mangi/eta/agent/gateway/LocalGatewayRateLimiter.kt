package io.github.mangi.eta.agent.gateway

import java.util.ArrayDeque

/**
 * 按节点维度的本地限流器（纯 JVM，不依赖 Android / OkHttp）。
 *
 * 同时覆盖两件事：
 * - **QPS 滑动窗口**：任意长度为 [windowMs] 的时间窗内，放行数不超过 [GatewayUpstreamNode.maxQps]；
 * - **并发槽位**：在途请求数不超过 [GatewayUpstreamNode.maxConcurrent](0 表示不限制)。
 *
 * 调用约定：`tryAcquire` 成功后才允许发起上游请求，请求结束（无论成功失败）必须 [release]；
 * 失败分支不需要额外回滚 QPS 窗口，窗口本身按时间自然滚动。
 *
 * 线程安全：内部用一把锁串行化状态变更，网关的并发量级（本地单用户）足够；
 * 不引入协程调度，方便在 Robolectric / 普通 JVM 单测中直接调用。
 */
internal class LocalGatewayRateLimiter(
    /** QPS 统计窗口长度，默认 1 秒。 */
    private val windowMs: Long = 1_000L,
) {
    private class NodeState {
        /** 窗口内已放行的请求时间戳，按时间升序。 */
        val acquisitions = ArrayDeque<Long>()
        var concurrent = 0
    }

    private val lock = Any()
    private val states = HashMap<String, NodeState>()

    /**
     * 尝试占用一个请求名额。
     *
     * [nowMs] 由调用方注入，便于单测直接推进时间；默认取系统时钟。
     * QPS 或并发任一超限都返回 `false`，且不改变任何计数（不会出现“失败也占名额”）。
     */
    fun tryAcquire(
        node: GatewayUpstreamNode,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (node.id.isBlank()) return false
        synchronized(lock) {
            val state = states.getOrPut(node.id) { NodeState() }
            pruneWindow(state, nowMs)
            if (node.maxQps > 0 && state.acquisitions.size >= node.maxQps) return false
            if (node.maxConcurrent > 0 && state.concurrent >= node.maxConcurrent) return false
            state.acquisitions.addLast(nowMs)
            state.concurrent += 1
            return true
        }
    }

    /** 归还并发槽位；未知节点或重复归还都会被安全忽略（不会出现负数）。 */
    fun release(nodeId: String) {
        if (nodeId.isBlank()) return
        synchronized(lock) {
            val state = states[nodeId] ?: return
            if (state.concurrent > 0) state.concurrent -= 1
        }
    }

    /** 当前在途请求数，供 UI / 调试读取。 */
    fun currentConcurrent(nodeId: String): Int = synchronized(lock) {
        states[nodeId]?.concurrent ?: 0
    }

    /** 窗口内已放行数（会先按 [nowMs] 剪枝过期时间戳）。 */
    fun currentQps(
        nodeId: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Int = synchronized(lock) {
        val state = states[nodeId] ?: return 0
        pruneWindow(state, nowMs)
        state.acquisitions.size
    }

    /** 清空全部状态；供单测与网关重启使用。 */
    fun reset() {
        synchronized(lock) {
            states.clear()
        }
    }

    /** 丢弃窗口外的历史时间戳；调用方须持 [lock]。 */
    private fun pruneWindow(state: NodeState, nowMs: Long) {
        val cutoff = nowMs - windowMs.coerceAtLeast(1L)
        while (state.acquisitions.isNotEmpty() && state.acquisitions.first <= cutoff) {
            state.acquisitions.removeFirst()
        }
    }
}
