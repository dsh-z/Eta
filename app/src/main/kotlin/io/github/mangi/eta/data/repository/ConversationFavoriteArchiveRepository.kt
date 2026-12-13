package io.github.mangi.eta.data.repository

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

internal enum class ConversationCollectionTab {
    ALL,
    FAVORITES,
    ARCHIVED,
}

/**
 * 对话「收藏 / 归档」轻量仓储。
 *
 * 零 Room Migration：收藏与归档只是侧边栏的展示分组，放在独立 SharedPreferences 中，
 * 不触碰主库 schema 与版本号。每次写入递增 [revisionFlow]，侧边栏据此重新读取集合并重组。
 */
internal object ConversationFavoriteArchiveRepository {
    private const val PREFS_NAME = "eta_conversation_fav_archive"
    private const val KEY_FAVORITE_IDS = "favorite_ids"
    private const val KEY_ARCHIVED_IDS = "archived_ids"

    private val _revisionFlow = MutableStateFlow(0L)
    val revisionFlow: StateFlow<Long> = _revisionFlow.asStateFlow()

    fun getFavoriteIds(context: Context): Set<String> = readIds(context, KEY_FAVORITE_IDS)

    fun getArchivedIds(context: Context): Set<String> = readIds(context, KEY_ARCHIVED_IDS)

    /** @return 切换后是否处于收藏状态。 */
    fun toggleFavorite(context: Context, id: String): Boolean = toggle(context, KEY_FAVORITE_IDS, id)

    /** @return 切换后是否处于归档状态。 */
    fun toggleArchived(context: Context, id: String): Boolean = toggle(context, KEY_ARCHIVED_IDS, id)

    fun setFavoriteBatch(context: Context, ids: Collection<String>, favorite: Boolean) =
        writeBatch(context, KEY_FAVORITE_IDS, ids, favorite)

    fun setArchivedBatch(context: Context, ids: Collection<String>, archived: Boolean) =
        writeBatch(context, KEY_ARCHIVED_IDS, ids, archived)

    /**
     * 按当前分组过滤会话列表（纯函数，可直接单测）。
     *
     * 搜索态不隐藏归档会话：用户此时关心的是「哪里命中了关键词」，而不是日常分组。
     */
    internal fun <T> filterByCollectionTab(
        items: List<T>,
        tab: ConversationCollectionTab,
        isSearching: Boolean,
        isFavorite: (T) -> Boolean,
        isArchived: (T) -> Boolean,
    ): List<T> {
        if (isSearching) return items
        return when (tab) {
            ConversationCollectionTab.ALL -> items.filterNot(isArchived)
            ConversationCollectionTab.FAVORITES -> items.filter { isFavorite(it) && !isArchived(it) }
            ConversationCollectionTab.ARCHIVED -> items.filter(isArchived)
        }
    }

    private fun toggle(context: Context, key: String, id: String): Boolean {
        if (id.isBlank()) return false
        val current = readIds(context, key)
        val next = if (id in current) current - id else current + id
        writeIds(context, key, next)
        return id in next
    }

    private fun writeBatch(context: Context, key: String, ids: Collection<String>, enabled: Boolean) {
        val valid = ids.filter { it.isNotBlank() }
        if (valid.isEmpty()) return
        val current = readIds(context, key)
        val next = if (enabled) current + valid else current - valid.toSet()
        if (next == current) return
        writeIds(context, key, next)
    }

    private fun readIds(context: Context, key: String): Set<String> {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(key, null)
            .orEmpty()
        if (raw.isBlank()) return emptySet()
        return runCatching {
            val array = JSONArray(raw)
            buildSet {
                for (index in 0 until array.length()) {
                    val id = array.optString(index)
                    if (id.isNotBlank()) add(id)
                }
            }
        }.getOrDefault(emptySet())
    }

    private fun writeIds(context: Context, key: String, ids: Collection<String>) {
        val array = JSONArray()
        ids.filter { it.isNotBlank() }.distinct().forEach { array.put(it) }
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(key, array.toString())
            .apply()
        _revisionFlow.value += 1
    }
}
