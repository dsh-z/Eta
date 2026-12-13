package io.github.mangi.eta.data.repository

import io.github.mangi.eta.config.Prefs
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal enum class SlashActionType {
    INSERT_SNIPPET,
}

@Serializable
internal data class SlashPromptSnippet(
    val id: String,
    val command: String,
    val title: String,
    val promptBody: String,
    val isBuiltIn: Boolean = false,
)

internal data class SlashCommandItem(
    val id: String,
    val command: String,
    val title: String,
    val description: String,
    val actionType: SlashActionType = SlashActionType.INSERT_SNIPPET,
    val promptBody: String = "",
    val isBuiltIn: Boolean = true,
)

internal object SlashCommandRepository {
    private const val PREF_KEY_CUSTOM_SNIPPETS = "eta_ios_custom_slash_snippets_v1"
    private const val PREF_KEY_AI_AUTO_MANAGE = "eta_ios_ai_auto_manage_presets_v1"

    @Volatile
    private var inMemoryFallbackJson: String = ""

    @Volatile
    private var inMemoryAiAutoManage: Boolean = true

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _customSnippetsFlow = MutableStateFlow<List<SlashPromptSnippet>>(loadCustomSnippets())
    val customSnippetsFlow: StateFlow<List<SlashPromptSnippet>> = _customSnippetsFlow.asStateFlow()

    val defaultSnippets: List<SlashPromptSnippet> = listOf(
        SlashPromptSnippet(
            id = "snip-translate",
            command = "/translate",
            title = "精准中英互译",
            promptBody = "请将下面内容自然、准确地翻译成地道中文（若原文为中文则译为英文），保留专业术语：",
            isBuiltIn = true,
        ),
        SlashPromptSnippet(
            id = "snip-summarize",
            command = "/summarize",
            title = "提炼核心要点",
            promptBody = "请用条理清晰的要点总结以下内容的核心结论与关键行动项：",
            isBuiltIn = true,
        ),
        SlashPromptSnippet(
            id = "snip-polish",
            command = "/polish",
            title = "文字润色改写",
            promptBody = "请在不改变原意的前提下，帮我润色以下文字，使表达更流畅精炼：",
            isBuiltIn = true,
        ),
        SlashPromptSnippet(
            id = "snip-review",
            command = "/review",
            title = "代码审查",
            promptBody = "请审查下面这段代码，重点指出潜在 Bug、边界条件和可优化之处：",
            isBuiltIn = true,
        ),
        SlashPromptSnippet(
            id = "snip-explain",
            command = "/explain",
            title = "通俗讲解",
            promptBody = "请用通俗易懂的语言和生活化类比解释下面这个概念或问题：",
            isBuiltIn = true,
        ),
        SlashPromptSnippet(
            id = "snip-fix",
            command = "/fix",
            title = "报错排查修复",
            promptBody = "请帮我分析以下报错日志或异常信息，定位根本原因并给出直接可执行的修复方案：",
            isBuiltIn = true,
        ),
        SlashPromptSnippet(
            id = "snip-weekly",
            command = "/weekly",
            title = "日报 / 周报整理",
            promptBody = "请把下面零散的工作记录整理成结构清晰、重点突出的日报/周报（含已完成、进行中与下步计划）：",
            isBuiltIn = true,
        ),
        SlashPromptSnippet(
            id = "snip-email",
            command = "/email",
            title = "商务邮件起草",
            promptBody = "请根据以下背景信息，起草一封礼貌得体、重点明确的沟通邮件：",
            isBuiltIn = true,
        ),
        SlashPromptSnippet(
            id = "snip-outline",
            command = "/outline",
            title = "结构化大纲拆解",
            promptBody = "请将以下主题拆解为多层级结构化大纲，理清逻辑主线与关键细节：",
            isBuiltIn = true,
        ),
        SlashPromptSnippet(
            id = "snip-compare",
            command = "/compare",
            title = "多方案对比决策",
            promptBody = "请从成本、优缺点、适用场景和风险四个维度对比以下方案，并给出推荐结论：",
            isBuiltIn = true,
        ),
        SlashPromptSnippet(
            id = "snip-sql",
            command = "/sql",
            title = "SQL / 正则编写",
            promptBody = "请根据以下需求编写准确高效的 SQL 查询或正则表达式，并附带简要说明：",
            isBuiltIn = true,
        ),
        SlashPromptSnippet(
            id = "snip-chart",
            command = "/chart",
            title = "生成流程图 / 预览页",
            promptBody = "请用 Mermaid 流程图或完整的单文件 HTML+CSS 为以下内容生成直观的可视化展示：",
            isBuiltIn = true,
        ),
    )

    fun isAiAutoManageEnabled(): Boolean {
        val prefs = runCatching { Prefs.localAgentPreferences() }.getOrNull()
        return prefs?.getBoolean(PREF_KEY_AI_AUTO_MANAGE, inMemoryAiAutoManage) ?: inMemoryAiAutoManage
    }

    fun setAiAutoManageEnabled(enabled: Boolean) {
        inMemoryAiAutoManage = enabled
        runCatching {
            Prefs.localAgentPreferences()?.edit()?.putBoolean(PREF_KEY_AI_AUTO_MANAGE, enabled)?.apply()
        }
    }

    fun loadCustomSnippets(): List<SlashPromptSnippet> {
        val prefs = runCatching { Prefs.localAgentPreferences() }.getOrNull()
        val raw = prefs?.getString(PREF_KEY_CUSTOM_SNIPPETS, null) ?: inMemoryFallbackJson
        if (raw.isBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<SlashPromptSnippet>>(raw) }.getOrDefault(emptyList())
    }

    fun saveCustomSnippet(
        command: String,
        title: String,
        promptBody: String,
    ): List<SlashPromptSnippet> {
        val normalizedCmd = normalizeCommand(command)
        val cleanTitle = title.trim().ifBlank { normalizedCmd.removePrefix("/") }
        val cleanBody = promptBody.trimEnd('\r', '\n')
        val updated = loadCustomSnippets().filterNot {
            it.command.equals(normalizedCmd, ignoreCase = true)
        } + SlashPromptSnippet(
            id = "custom-${System.currentTimeMillis()}",
            command = normalizedCmd,
            title = cleanTitle,
            promptBody = cleanBody,
            isBuiltIn = false,
        )
        persistCustomSnippets(updated)
        return updated
    }

    fun deleteCustomSnippet(idOrCommand: String): List<SlashPromptSnippet> {
        val normalized = normalizeCommand(idOrCommand)
        val updated = loadCustomSnippets().filterNot {
            it.id == idOrCommand || it.command.equals(normalized, ignoreCase = true)
        }
        persistCustomSnippets(updated)
        return updated
    }

    private fun persistCustomSnippets(updated: List<SlashPromptSnippet>) {
        val encoded = json.encodeToString(updated)
        inMemoryFallbackJson = encoded
        _customSnippetsFlow.value = updated
        runCatching {
            Prefs.localAgentPreferences()?.edit()?.putString(PREF_KEY_CUSTOM_SNIPPETS, encoded)?.apply()
        }
    }

    fun allCommands(customSnippets: List<SlashPromptSnippet> = loadCustomSnippets()): List<SlashCommandItem> {
        return (customSnippets + defaultSnippets).map { snip ->
            SlashCommandItem(
                id = snip.id,
                command = normalizeCommand(snip.command),
                title = snip.title,
                description = snip.promptBody.replace('\n', ' ').trim().take(48),
                actionType = SlashActionType.INSERT_SNIPPET,
                promptBody = snip.promptBody,
                isBuiltIn = snip.isBuiltIn,
            )
        }
    }

    fun matchInput(
        inputText: String,
        customSnippets: List<SlashPromptSnippet> = emptyList(),
    ): List<SlashCommandItem> {
        if (!inputText.startsWith("/") || inputText.contains('\n') || inputText.contains(' ')) {
            return emptyList()
        }
        val query = inputText.lowercase(Locale.ROOT)
        val all = allCommands(customSnippets)
        if (query == "/") return all
        return all.filter { item ->
            item.command.lowercase(Locale.ROOT).contains(query) ||
                item.title.lowercase(Locale.ROOT).contains(query.removePrefix("/"))
        }
    }

    internal fun normalizeCommand(raw: String): String {
        val trimmed = raw.trim().replace(Regex("\\s+"), "-")
        return if (trimmed.startsWith("/")) trimmed else "/$trimmed"
    }
}
