package io.github.mangi.eta.data.repository

import android.content.Context
import androidx.room.withTransaction
import io.github.mangi.eta.data.db.ChunkedTextDao
import io.github.mangi.eta.data.db.ConversationDao
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.db.openTextStream
import java.io.Reader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException

/** 全局消息级搜索的一条命中：所属会话、消息标识与关键词上下文摘录。 */
internal data class MessageSearchHit(
    val conversationId: String,
    val conversationTitle: String,
    val messageId: String,
    val snippet: String,
)

/** 只返回命中的会话标识，搜索不把未打开会话的正文带回界面状态。 */
internal object ConversationSearchRepository {
    suspend fun search(context: Context, query: String, matchingNoticeCodes: List<String>): Set<String> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptySet()
        val database = EtaDatabase.get(context.applicationContext)
        database.withTransaction {
            val dao = database.conversationDao()
            // 引用与分块共享读快照；内存仅保留当前块和跨块匹配所需的后缀。
            searchMessageStreams(dao, query) + dao.searchSystemNotices(matchingNoticeCodes)
        }
    }

    /** 旧调用名兼容：语义与 [search] 完全一致。 */
    suspend fun searchConversationIds(
        context: Context,
        query: String,
        matchingNoticeCodes: List<String>,
    ): Set<String> = search(context, query, matchingNoticeCodes)

    /**
     * 全局消息级搜索：在 `conversation_messages` 中直接定位消息，并返回关键词上下文摘录。
     * 仅读取 id / conversation_id / content 三列，不修改 Room Entity 与主库版本。
     */
    suspend fun searchMessageHits(
        context: Context,
        query: String,
        titlesById: Map<String, String>,
        limit: Int = 30,
    ): List<MessageSearchHit> = withContext(Dispatchers.IO) {
        val needle = query.trim()
        if (needle.isEmpty() || limit <= 0) return@withContext emptyList()
        val database = EtaDatabase.get(context.applicationContext)
        val dao = database.conversationDao()
        val like = "%" + escapeLikePattern(needle) + "%"
        val hits = ArrayList<MessageSearchHit>(minOf(limit, 16))
        val cancellation = currentCoroutineContext()
        database.openHelper.readableDatabase.query(
            MESSAGE_HIT_SQL,
            arrayOf<Any>(like, like, limit),
        ).use { cursor ->
            while (cursor.moveToNext() && hits.size < limit) {
                cancellation.ensureActive()
                val messageId = cursor.getString(0).orEmpty()
                val conversationId = cursor.getString(1).orEmpty()
                val stored = cursor.getString(2).orEmpty()
                if (messageId.isNotBlank() && conversationId.isNotBlank()) {
                    val text = runCatching { readSnippetSource(dao, messageId, stored) }.getOrNull()
                    if (text != null && text.contains(needle, ignoreCase = true)) {
                        hits += MessageSearchHit(
                            conversationId = conversationId,
                            conversationTitle = titlesById[conversationId].orEmpty(),
                            messageId = messageId,
                            snippet = extractSearchSnippet(text, needle),
                        )
                    }
                }
            }
        }
        hits
    }

    /**
     * 截取关键词首次命中前后约 [radius] 字的单行摘录并补省略号（纯函数，可直接单测）。
     * 未命中时退化为正文开头，保证列表仍有可读上下文。
     */
    internal fun extractSearchSnippet(text: String, query: String, radius: Int = 28): String {
        val cleaned = text.replace(WHITESPACE_REGEX, " ").trim()
        if (cleaned.isEmpty()) return ""
        val safeRadius = radius.coerceAtLeast(1)
        val needle = query.trim()
        val hit = if (needle.isEmpty()) -1 else cleaned.indexOf(needle, ignoreCase = true)
        if (hit < 0) {
            val end = (safeRadius * 2).coerceAtMost(cleaned.length)
            return cleaned.take(end) + if (end < cleaned.length) "…" else ""
        }
        val start = (hit - safeRadius).coerceAtLeast(0)
        val end = (hit + needle.length + safeRadius).coerceAtMost(cleaned.length)
        return buildString {
            if (start > 0) append('…')
            append(cleaned, start, end)
            if (end < cleaned.length) append('…')
        }
    }

    private fun readSnippetSource(dao: ConversationDao, messageId: String, stored: String): String {
        if (!stored.startsWith(ChunkedTextDao.REFERENCE_PREFIX)) return stored
        val stream = dao.openTextStream("conversation_messages", messageId, "content", stored)
        return stream.reader(Charsets.UTF_8).use { reader ->
            val buffer = CharArray(MAX_SNIPPET_SCAN_CHARS)
            var total = 0
            while (total < buffer.size) {
                val read = reader.read(buffer, total, buffer.size - total)
                if (read < 0) break
                total += read
            }
            String(buffer, 0, total)
        }
    }

    private fun escapeLikePattern(value: String): String = buildString {
        value.forEach { char ->
            when (char) {
                '\\', '%', '_' -> {
                    append('\\')
                    append(char)
                }
                else -> append(char)
            }
        }
    }

    private suspend fun searchMessageStreams(dao: ConversationDao, query: String): Set<String> {
        val matches = mutableSetOf<String>()
        val cancellation = currentCoroutineContext()
        dao.messageSearchCursor().use { cursor ->
            while (cursor.moveToNext()) {
                cancellation.ensureActive()
                val conversationId = cursor.getString(1)
                if (conversationId in matches) continue
                val type = cursor.getString(2)
                val contentMatches = type in textMessageTypes &&
                    dao.openTextStream("conversation_messages", cursor.getString(0), "content", cursor.getString(3))
                        .reader(Charsets.UTF_8).use { it.containsText(query, cancellation::ensureActive) }
                val detailMatches = when (type) {
                    "tool" -> (4..6).any { column -> cursor.getString(column)?.contains(query, ignoreCase = true) == true }
                    "system_notice" -> cursor.getString(6)?.contains(query, ignoreCase = true) == true
                    "tool_summary" -> toolNamesMatch(cursor.getString(7), query)
                    else -> false
                }
                if (contentMatches || detailMatches) {
                    matches += conversationId
                }
            }
        }
        return matches
    }

    private fun toolNamesMatch(stored: String, query: String): Boolean {
        val names = try { JSONArray(stored) } catch (_: JSONException) { return false }
        return (0 until names.length()).any { names.optString(it).contains(query, ignoreCase = true) }
    }

    private fun Reader.containsText(query: String, checkCancelled: () -> Unit): Boolean {
        val buffer = CharArray(DEFAULT_BUFFER_SIZE)
        var overlap = ""
        while (true) {
            checkCancelled()
            val count = read(buffer)
            if (count < 0) return false
            val candidate = overlap + String(buffer, 0, count)
            if (candidate.contains(query, ignoreCase = true)) return true
            overlap = candidate.takeLast(query.length - 1)
        }
    }

    private val textMessageTypes = setOf("user", "assistant", "thinking", "tool")
    private val WHITESPACE_REGEX = Regex("\\s+")

    // 长正文以分块引用存储，主列只留 `@eta:chunks:v1:...`；同时命中分块表才能覆盖超长消息。
    private val MESSAGE_HIT_SQL = """
        SELECT m.id, m.conversation_id, m.content
        FROM conversation_messages AS m
        WHERE m.type IN ('user', 'assistant', 'thinking', 'tool')
          AND (
            m.content LIKE ? ESCAPE '\'
            OR EXISTS (
              SELECT 1 FROM agent_text_chunks AS c
              WHERE c.owner_table = 'conversation_messages'
                AND c.owner_id = m.id
                AND c.field = 'content'
                AND c.content LIKE ? ESCAPE '\'
            )
          )
        ORDER BY m.sort_index DESC
        LIMIT ?
    """.trimIndent()

    private const val MAX_SNIPPET_SCAN_CHARS = 262_144
}
