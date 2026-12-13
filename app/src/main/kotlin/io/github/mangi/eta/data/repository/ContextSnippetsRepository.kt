package io.github.mangi.eta.data.repository

import android.content.Context
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class ContextSnippetItem(
    val id: String,
    val title: String,
    val content: String,
    val enabled: Boolean = false,
)

/**
 * 按需挂载的轻量上下文片段胶囊（Context Chips）持久化仓储。
 * 与 `/` 预设指令互补：只在用户启用时注入模型系统上下文，关闭即零 Token 占用。
 */
internal object ContextSnippetsRepository {
    private const val PREFS_NAME = "eta_context_snippets"
    private const val KEY_ITEMS = "items_json"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val _snippetsFlow = MutableStateFlow<List<ContextSnippetItem>>(emptyList())
    val snippetsFlow: StateFlow<List<ContextSnippetItem>> = _snippetsFlow.asStateFlow()

    @Volatile
    private var loaded = false

    private val builtInDefaults = listOf(
        ContextSnippetItem(
            id = "builtin_concise",
            title = "极简直接输出",
            content = "回答尽量直接切中要点，减少寒暄与重复铺垫，结论优先，必要时再附简明原因。",
            enabled = false,
        ),
        ContextSnippetItem(
            id = "builtin_code_review",
            title = "严谨代码规范",
            content = "编写或审查代码时优先保证正确性、空安全与边界检查，不省略实现细节，给出可直接运行的完整代码与说明。",
            enabled = false,
        ),
        ContextSnippetItem(
            id = "builtin_android_env",
            title = "Android Compose 背景",
            content = "当前项目为 Android Kotlin + Jetpack Compose + Miuix 界面开发，避免使用已废弃 API，注意主线程与 IO 线程隔离。",
            enabled = false,
        ),
    )

    fun ensureLoaded(context: Context): List<ContextSnippetItem> {
        if (!loaded) {
            synchronized(this) {
                if (!loaded) {
                    val raw = context.applicationContext
                        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .getString(KEY_ITEMS, null)
                    val parsed = if (raw.isNullOrBlank()) {
                        builtInDefaults
                    } else {
                        runCatching { json.decodeFromString<List<ContextSnippetItem>>(raw) }
                            .getOrNull()
                            ?.takeIf { it.isNotEmpty() }
                            ?: builtInDefaults
                    }
                    _snippetsFlow.value = parsed
                    loaded = true
                }
            }
        }
        return _snippetsFlow.value
    }

    private fun persist(context: Context, items: List<ContextSnippetItem>) {
        loaded = true
        _snippetsFlow.value = items
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ITEMS, json.encodeToString(items))
            .apply()
    }

    fun toggleEnabled(context: Context, id: String, enabled: Boolean) {
        val current = ensureLoaded(context).map { if (it.id == id) it.copy(enabled = enabled) else it }
        persist(context, current)
    }

    fun addSnippet(context: Context, title: String, content: String): Boolean {
        val cleanTitle = title.trim().take(24)
        val cleanContent = content.trim().take(800)
        if (cleanTitle.isEmpty() || cleanContent.isEmpty()) return false
        val next = ensureLoaded(context) + ContextSnippetItem(
            id = "custom_${UUID.randomUUID().toString().take(8)}",
            title = cleanTitle,
            content = cleanContent,
            enabled = true,
        )
        persist(context, next)
        return true
    }

    fun deleteSnippet(context: Context, id: String) {
        val next = ensureLoaded(context).filterNot { it.id == id }
        persist(context, next)
    }

    fun formatActiveInjection(items: List<ContextSnippetItem>): String {
        val active = items.filter { it.enabled && it.content.isNotBlank() }
        if (active.isEmpty()) return ""
        return buildString {
            appendLine("[用户当前按需挂载的背景与偏好片段（请在本轮对话中遵循）：]")
            active.forEach { item ->
                append("- 【").append(item.title).append("】").appendLine(item.content)
            }
        }.trim()
    }

    fun loadActiveInjectionText(context: Context): String =
        formatActiveInjection(ensureLoaded(context))
}
