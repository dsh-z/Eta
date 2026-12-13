package io.github.mangi.eta.data.repository

import android.content.Context
import androidx.room.withTransaction
import io.github.mangi.eta.agent.model.AgentConversationCodec
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.data.db.EtaDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class PinnedContextEntry(
    val messageId: String,
    val snippet: String,
    val pinnedAt: Long = System.currentTimeMillis(),
)

@Serializable
internal data class BranchLineageEdge(
    val parentId: String,
    val childId: String,
    val branchTitle: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)

internal data class ContextLineageNode(
    val conversationId: String,
    val title: String,
    val isRoot: Boolean,
    val isCurrent: Boolean,
    val parentId: String? = null,
)

internal data class PruneToolOutcome(
    val savedChars: Int,
    val prunedText: String,
)

/**
 * 会话级上下文「Pin 锚定保护」与「单条工具结果精准裁剪」仓储。
 * - Pin 锚定：压缩上下文时优先将用户固定保护的要点段落保留在摘要末尾；
 * - 单条裁剪：安全替换历史 checkpoint 中过长的工具返回体与 UI 摘要，不破坏工具调用配对。
 */
internal object ContextPinAndPruneRepository {
    private const val PREFS_NAME = "eta_context_pins_prunes"
    private const val KEY_PINS_PREFIX = "pins_"
    private const val KEY_PRUNED_PREFIX = "pruned_"
    private const val KEY_LINEAGE_EDGES = "branch_lineage_edges"
    private const val MAX_PINNED_PER_CONVERSATION = 8
    private const val MAX_SNIPPET_CHARS = 180

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val _revisionFlow = MutableStateFlow(0)
    val revisionFlow: StateFlow<Int> = _revisionFlow.asStateFlow()

    fun loadPins(context: Context, conversationId: String?): List<PinnedContextEntry> {
        if (conversationId.isNullOrBlank()) return emptyList()
        val raw = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PINS_PREFIX + conversationId, null)
            .orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<PinnedContextEntry>>(raw) }.getOrDefault(emptyList())
    }

    fun loadPinnedSnippets(context: Context, conversationId: String?): List<String> =
        loadPins(context, conversationId).map { it.snippet }.filter { it.isNotBlank() }

    fun togglePin(context: Context, conversationId: String?, messageId: String, rawBody: String): Boolean {
        if (conversationId.isNullOrBlank()) return false
        val current = loadPins(context, conversationId).toMutableList()
        val existingIdx = current.indexOfFirst { it.messageId == messageId }
        val added: Boolean
        if (existingIdx >= 0) {
            current.removeAt(existingIdx)
            added = false
        } else {
            val clean = rawBody.replace(Regex("\\s+"), " ").trim().take(MAX_SNIPPET_CHARS)
            if (clean.isEmpty()) return false
            if (current.size >= MAX_PINNED_PER_CONVERSATION) {
                current.removeAt(0)
            }
            current.add(PinnedContextEntry(messageId = messageId, snippet = clean))
            added = true
        }
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PINS_PREFIX + conversationId, json.encodeToString(current))
            .apply()
        _revisionFlow.value++
        return added
    }

    fun loadPrunedSummaries(context: Context, conversationId: String?): Map<String, String> {
        if (conversationId.isNullOrBlank()) return emptyMap()
        val raw = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PRUNED_PREFIX + conversationId, null)
            .orEmpty()
        if (raw.isBlank()) return emptyMap()
        return runCatching { json.decodeFromString<Map<String, String>>(raw) }.getOrDefault(emptyMap())
    }

    /** 在不破坏工具配对的前提下安全裁剪历史工具响应（纯函数，可直接单测）。 */
    internal fun pruneHistoryToolMessages(
        history: List<AgentModelClient.ConversationMessage>,
        messageId: String,
        toolName: String,
        originalResult: String,
    ): Pair<List<AgentModelClient.ConversationMessage>, Int> {
        if (history.isEmpty()) return history to 0
        val cleanPreview = originalResult.trim().take(120)
        var savedChars = 0
        val updated = history.map { msg ->
            if (msg.role.equals("tool", ignoreCase = true) && msg.content.length >= 160) {
                val idMatched = msg.toolCallId.isNotBlank() && messageId.endsWith(msg.toolCallId)
                val previewMatched = cleanPreview.length >= 24 && msg.content.contains(cleanPreview.take(40))
                if (idMatched || previewMatched || msg.messageId == messageId) {
                    val placeholder = "[已手动裁剪冗余工具输出($toolName)，原长 ${msg.content.length} 字]"
                    if (msg.content.length > placeholder.length) {
                        savedChars += (msg.content.length - placeholder.length)
                        msg.copy(content = placeholder, contentJson = "")
                    } else msg
                } else msg
            } else msg
        }
        return updated to savedChars
    }

    suspend fun pruneToolResult(
        context: Context,
        conversationId: String?,
        messageId: String,
        toolName: String,
        originalResult: String,
    ): PruneToolOutcome = withContext(Dispatchers.IO) {
        val originalLen = originalResult.trim().length
        val placeholder = "[已手动裁剪冗余工具输出($toolName)，原长 $originalLen 字]"
        if (conversationId.isNullOrBlank()) {
            return@withContext PruneToolOutcome(savedChars = (originalLen - placeholder.length).coerceAtLeast(0), prunedText = placeholder)
        }
        val appContext = context.applicationContext
        val database = EtaDatabase.get(appContext)
        var savedFromHistory = 0

        database.withTransaction {
            val dao = database.conversationDao()
            val checkpoint = dao.contextCheckpoint(conversationId)
            if (checkpoint != null && checkpoint.historyJson.isNotBlank()) {
                val history = runCatching { AgentConversationCodec.decodeTranscript(checkpoint.historyJson) }.getOrNull().orEmpty()
                if (history.isNotEmpty()) {
                    val (prunedHistory, saved) = pruneHistoryToolMessages(history, messageId, toolName, originalResult)
                    if (saved > 0) {
                        savedFromHistory = saved
                        val encoded = AgentConversationCodec.encodeConversationCheckpoint(prunedHistory)
                        dao.updateContextCheckpoint(conversationId, encoded, null)
                    }
                }
            }
            if (dao.hasMessage(conversationId, messageId)) {
                dao.updateToolResultSummary(conversationId, messageId, placeholder)
            }
        }

        val currentPruned = loadPrunedSummaries(appContext, conversationId).toMutableMap()
        currentPruned[messageId] = placeholder
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PRUNED_PREFIX + conversationId, json.encodeToString(currentPruned))
            .apply()
        _revisionFlow.value++

        val finalSaved = maxOf(savedFromHistory, (originalLen - placeholder.length).coerceAtLeast(0))
        PruneToolOutcome(savedChars = finalSaved, prunedText = placeholder)
    }

    fun recordBranchEdge(
        context: Context,
        parentId: String,
        childId: String,
        branchTitle: String,
        createdAt: Long = System.currentTimeMillis(),
    ) {
        if (parentId.isBlank() || childId.isBlank() || parentId == childId) return
        val appContext = context.applicationContext
        val existing = loadLineageEdges(appContext).filterNot { it.childId == childId }.toMutableList()
        existing.add(BranchLineageEdge(parentId = parentId, childId = childId, branchTitle = branchTitle, createdAt = createdAt))
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LINEAGE_EDGES, json.encodeToString(existing.takeLast(300)))
            .apply()
        _revisionFlow.value++
    }

    fun loadLineageEdges(context: Context): List<BranchLineageEdge> {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LINEAGE_EDGES, null)
            .orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<BranchLineageEdge>>(raw) }.getOrDefault(emptyList())
    }

    /** 找出包含 currentConversationId 的连通分支族（根会话 + 全部派生分支）。 */
    suspend fun loadLineageCluster(context: Context, currentConversationId: String?): List<ContextLineageNode> =
        withContext(Dispatchers.IO) {
            val safeCurrentId = currentConversationId?.takeIf { it.isNotBlank() } ?: return@withContext emptyList()
            val appContext = context.applicationContext
            val edges = loadLineageEdges(appContext)
            if (edges.none { it.parentId == safeCurrentId || it.childId == safeCurrentId }) {
                return@withContext emptyList()
            }
            val parentByChild = edges.associate { it.childId to it.parentId }
            val childrenByParent = edges.groupBy { it.parentId }
            var root: String = safeCurrentId
            val guard = hashSetOf<String>()
            while (root in parentByChild && guard.add(root)) {
                root = parentByChild[root] ?: break
            }
            val visited = linkedSetOf<String>()
            val queue = ArrayDeque<String>()
            queue.add(root)
            while (queue.isNotEmpty()) {
                val id = queue.removeFirst()
                if (!visited.add(id)) continue
                childrenByParent[id].orEmpty().forEach { edge -> queue.add(edge.childId) }
            }
            if (visited.size <= 1) return@withContext emptyList()
            val dao = EtaDatabase.get(appContext).conversationDao()
            val titlesById = dao.conversations().associateBy({ it.id }, { it.title })
            visited.filter { it in titlesById }.map { id ->
                ContextLineageNode(
                    conversationId = id,
                    title = (titlesById[id] ?: "").ifBlank { "未命名分支" },
                    isRoot = id == root,
                    isCurrent = id == safeCurrentId,
                    parentId = parentByChild[id],
                )
            }
        }
}
