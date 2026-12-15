package io.github.mangi.eta.data.repository

import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class InlineUiCardState(
    val formValues: Map<String, String> = emptyMap(),
    val checklistStates: Map<String, Boolean> = emptyMap(),
    val submittedAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
)

/**
 * 对话内联 UI 卡片（表单 / 勾选清单）的轻量持久化。
 *
 * 与主库 schema 解耦，单独落在 `eta_inline_ui_state_v1` SharedPreferences，按
 * `"${conversationId}:${messageId}:${blockHash}"` 分卡片保存。实例内维护内存缓存，
 * 组合内只需在进入卡片时读一次盘；写入按 `updatedAtMs` 做最近 [MAX_ENTRIES] 条 LRU 淘汰。
 * 缓存不跨实例共享，避免 Robolectric 等进程内多环境测试读到旧 `filesDir` 数据。
 */
internal class InlineUiStateRepository(
    context: Context,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    private val lock = Any()
    private val cache = LinkedHashMap<String, InlineUiCardState>()

    fun loadState(storageKey: String): InlineUiCardState? {
        if (storageKey.isBlank()) return null
        synchronized(lock) {
            return loadStateLocked(storageKey)
        }
    }

    fun saveFormValues(storageKey: String, values: Map<String, String>) {
        if (storageKey.isBlank()) return
        update(storageKey) { current ->
            current.copy(formValues = values.toMap(), updatedAtMs = clock())
        }
    }

    fun saveChecklistStates(storageKey: String, states: Map<String, Boolean>) {
        if (storageKey.isBlank()) return
        update(storageKey) { current ->
            current.copy(checklistStates = states.toMap(), updatedAtMs = clock())
        }
    }

    fun markSubmitted(storageKey: String) {
        if (storageKey.isBlank()) return
        update(storageKey) { current ->
            val now = clock()
            current.copy(submittedAtMs = now, updatedAtMs = now)
        }
    }

    fun clearConversation(conversationId: String) {
        if (conversationId.isBlank()) return
        val prefix = "$conversationId:"
        synchronized(lock) {
            cache.keys.removeAll { it.startsWith(prefix) }
            val keys = prefs.all.keys.filter { it.startsWith(prefix) }
            if (keys.isEmpty()) return
            val editor = prefs.edit()
            keys.forEach { editor.remove(it) }
            editor.apply()
        }
    }

    private fun loadStateLocked(storageKey: String): InlineUiCardState? {
        cache[storageKey]?.let { return it }
        val raw = prefs.getString(storageKey, null) ?: return null
        val decoded = decode(raw)
        if (decoded == null) {
            // 损坏条目直接从缓存/磁盘剔除，避免每次重组都重复解码失败。
            cache.remove(storageKey)
            prefs.edit().remove(storageKey).apply()
            return null
        }
        cache[storageKey] = decoded
        return decoded
    }

    private fun update(storageKey: String, transform: (InlineUiCardState) -> InlineUiCardState) {
        synchronized(lock) {
            val current = loadStateLocked(storageKey) ?: InlineUiCardState()
            val updated = transform(current)
            cache[storageKey] = updated
            prefs.edit().putString(storageKey, json.encodeToString(updated)).apply()
            evictOverflowLocked()
        }
    }

    private fun evictOverflowLocked() {
        val entries = prefs.all
        if (entries.size <= MAX_ENTRIES) return
        val ordered = entries.map { (key, value) ->
            val state = cache[key] ?: (value as? String)?.let(::decode)
            key to (state?.updatedAtMs ?: 0L)
        }.sortedWith(compareBy<Pair<String, Long>> { it.second }.thenBy { it.first })
        val editor = prefs.edit()
        var remaining = ordered.size
        for ((key, _) in ordered) {
            if (remaining <= MAX_ENTRIES) break
            editor.remove(key)
            cache.remove(key)
            remaining--
        }
        editor.apply()
    }

    private fun decode(raw: String): InlineUiCardState? =
        runCatching { json.decodeFromString<InlineUiCardState>(raw) }.getOrNull()

    companion object {
        const val PREFERENCES_NAME = "eta_inline_ui_state_v1"
        const val MAX_ENTRIES = 200

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            coerceInputValues = true
        }
    }
}
