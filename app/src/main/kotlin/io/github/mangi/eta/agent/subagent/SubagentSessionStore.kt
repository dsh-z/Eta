package io.github.mangi.eta.agent.subagent

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 会话内 Subagent 实例上下文缓存，供主 Agent 通过 `resume` 续接已有的 Subagent。
 */
internal object SubagentSessionStore {
    private const val MAX_CONVERSATIONS = 16
    private const val MAX_AGENTS_PER_CONVERSATION = 16
    private const val MAX_HISTORY_MESSAGES_PER_AGENT = 64

    class Entry(
        val subagentId: String,
        val profile: SubagentProfile,
        @Volatile var history: List<AgentModelClient.ConversationMessage> = emptyList(),
        val running: AtomicBoolean = AtomicBoolean(false),
    )

    private class ConversationBucket {
        val sequence = AtomicInteger(0)
        val entries = object : LinkedHashMap<String, Entry>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean =
                size > MAX_AGENTS_PER_CONVERSATION && eldest?.value?.running?.get() != true
        }
    }

    private val lock = Any()
    private val buckets = object : LinkedHashMap<String, ConversationBucket>(8, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, ConversationBucket>?,
        ): Boolean = size > MAX_CONVERSATIONS
    }

    fun create(conversationKey: String, profile: SubagentProfile): Entry = synchronized(lock) {
        val bucket = buckets.getOrPut(conversationKey) { ConversationBucket() }
        val id = "sub_${bucket.sequence.incrementAndGet()}"
        val entry = Entry(subagentId = id, profile = profile, running = AtomicBoolean(true))
        bucket.entries[id] = entry
        entry
    }

    fun get(conversationKey: String, subagentId: String): Entry? = synchronized(lock) {
        buckets[conversationKey]?.entries?.get(subagentId)
    }

    fun complete(
        conversationKey: String,
        subagentId: String,
        updatedHistory: List<AgentModelClient.ConversationMessage>,
    ) {
        val boundedHistory = boundHistory(updatedHistory)
        synchronized(lock) {
            val entry = buckets[conversationKey]?.entries?.get(subagentId) ?: return
            entry.history = boundedHistory
            entry.running.set(false)
        }
    }

    fun releaseRunning(conversationKey: String, subagentId: String) {
        synchronized(lock) {
            buckets[conversationKey]?.entries?.get(subagentId)?.running?.set(false)
        }
    }

    fun clearConversation(conversationKey: String) {
        if (conversationKey.isBlank()) return
        synchronized(lock) {
            buckets.remove(conversationKey)
        }
    }

    /**
     * 可选辅助：从 [SubagentRunRegistry] 的持久化终态记录重建一个可 `resume` 的种子上下文。
     *
     * 磁盘只保存快照（prompt + 最终输出 + 步骤），不含完整工具 transcript，因此重建的 history
     * 是“原始任务 + 上次结论”的轻量种子；再次 resume 时子代理可据此继续，而不是完全失忆。
     * 若同 id 实例仍在运行，则返回现有实例，避免覆盖活跃会话。
     */
    fun restoreSeed(
        conversationKey: String,
        record: SubagentRunRecord,
        profile: SubagentProfile,
    ): Entry = synchronized(lock) {
        val bucket = buckets.getOrPut(conversationKey) { ConversationBucket() }
        val existing = bucket.entries[record.subagentId]
        if (existing?.running?.get() == true) {
            existing
        } else {
            val snapshot = SubagentActivitySnapshot.decode(record.snapshotJson)
            val seedPrompt = snapshot?.prompt?.takeIf { it.isNotBlank() }
            val seedOutput = sequenceOf(snapshot?.output, record.outputSummary)
                .firstOrNull { !it.isNullOrBlank() }
                .orEmpty()
            val history = buildList<AgentModelClient.ConversationMessage> {
                if (seedPrompt != null) {
                    add(AgentModelClient.buildUserHistoryMessage(seedPrompt, emptyList()))
                }
                if (seedOutput.isNotBlank()) {
                    add(
                        AgentModelClient.ConversationMessage(
                            role = "assistant",
                            content = seedOutput,
                        ),
                    )
                }
            }
            val entry = Entry(
                subagentId = record.subagentId,
                profile = profile,
                history = boundHistory(history),
                running = AtomicBoolean(false),
            )
            bucket.entries[record.subagentId] = entry
            // 避免恢复历史 id 后，新建 Subagent 复用同一序号造成覆盖。
            record.subagentId.removePrefix("sub_").toIntOrNull()?.let { restoredSequence ->
                if (bucket.sequence.get() < restoredSequence) {
                    bucket.sequence.set(restoredSequence)
                }
            }
            entry
        }
    }

    /** 保留最近窗口并从完整的 user 边界切齐，避免孤立 tool 消息破坏下次 resume 协议。 */
    private fun boundHistory(
        history: List<AgentModelClient.ConversationMessage>,
    ): List<AgentModelClient.ConversationMessage> {
        if (history.size <= MAX_HISTORY_MESSAGES_PER_AGENT) return history
        val dropTarget = history.size - MAX_HISTORY_MESSAGES_PER_AGENT
        val startIndex = (dropTarget until history.size)
            .firstOrNull { history[it].role == "user" }
            ?: dropTarget
        return history.subList(startIndex, history.size).toList()
    }
}
