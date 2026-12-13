package io.github.mangi.eta

import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.runtime.AgentRunCancelledException
import io.github.mangi.eta.data.repository.ContextPinAndPruneRepository
import io.github.mangi.eta.data.repository.ContextSnippetItem
import io.github.mangi.eta.data.repository.ContextSnippetsRepository
import io.github.mangi.eta.data.repository.McpPresetCatalog
import io.github.mangi.eta.data.repository.ProviderLatencyAndFallbackRepository
import io.github.mangi.eta.ui.components.chat.ExportableMessageItem
import io.github.mangi.eta.ui.components.chat.formatConversationExportMarkdown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdvancedFeaturesRegressionTest {

    @Test
    fun `pruneHistoryToolMessages trims bloated tool response while keeping call structure`() {
        val longBody = "LOG_LINE ".repeat(60)
        val history = listOf(
            AgentModelClient.ConversationMessage(role = "user", content = "Check logs", messageId = "u1"),
            AgentModelClient.ConversationMessage(role = "tool", content = longBody, toolCallId = "call-99", messageId = "t1"),
            AgentModelClient.ConversationMessage(role = "tool", content = "short ok", toolCallId = "call-100", messageId = "t2"),
        )
        val (updated, saved) = ContextPinAndPruneRepository.pruneHistoryToolMessages(
            history = history,
            messageId = "assistant-run-r1-call-99",
            toolName = "read_file",
            originalResult = longBody,
        )
        assertTrue(saved > 300)
        assertEquals(3, updated.size)
        assertEquals("call-99", updated[1].toolCallId)
        assertTrue(updated[1].content.contains("已手动裁剪冗余工具输出"))
        assertEquals("short ok", updated[2].content)
    }

    @Test
    fun `formatConversationExportMarkdown honors thinking toggle`() {
        val items = listOf(
            ExportableMessageItem("1", "提问", isUser = true, isThinking = false, content = "你好", preview = "你好"),
            ExportableMessageItem("2", "深度思考", isUser = false, isThinking = true, content = "推理步骤", preview = "推理步骤"),
            ExportableMessageItem("3", "AI 回复", isUser = false, isThinking = false, content = "你好！", preview = "你好！"),
        )
        val withoutThink = formatConversationExportMarkdown("测试会话", "DeepSeek", items, includeThinking = false, timestampMillis = 1_765_000_000_000L)
        assertTrue(withoutThink.contains("测试会话"))
        assertFalse(withoutThink.contains("推理步骤"))

        val withThink = formatConversationExportMarkdown("测试会话", "DeepSeek", items, includeThinking = true, timestampMillis = 1_765_000_000_000L)
        assertTrue(withThink.contains("推理步骤"))
    }

    @Test
    fun `fallback eligibility accepts transient errors and rejects cancel or overflow`() {
        assertTrue(ProviderLatencyAndFallbackRepository.isFallbackEligibleFailure(AgentModelFailure("RATE_LIMIT", true, "429")))
        assertTrue(ProviderLatencyAndFallbackRepository.isFallbackEligibleFailure(AgentModelFailure("SERVER_ERROR", true, "502 bad gateway")))
        assertFalse(ProviderLatencyAndFallbackRepository.isFallbackEligibleFailure(AgentModelFailure("CONTEXT_OVERFLOW", false, "context too long")))
        assertFalse(ProviderLatencyAndFallbackRepository.isFallbackEligibleFailure(AgentModelFailure("AUTH_ERROR", false, "401 unauthorized")))
        assertFalse(ProviderLatencyAndFallbackRepository.isFallbackEligibleFailure(AgentRunCancelledException()))
    }

    @Test
    fun `context snippets inject only enabled items`() {
        val list = listOf(
            ContextSnippetItem("1", "开启规则", "保持简洁", enabled = true),
            ContextSnippetItem("2", "关闭规则", "不要注入", enabled = false),
        )
        val injection = ContextSnippetsRepository.formatActiveInjection(list)
        assertTrue(injection.contains("开启规则"))
        assertTrue(injection.contains("保持简洁"))
        assertFalse(injection.contains("不要注入"))
        assertEquals("", ContextSnippetsRepository.formatActiveInjection(list.map { it.copy(enabled = false) }))
    }

    @Test
    fun `mcp preset catalog urls are valid and deduplication ignores trailing slash`() {
        val presets = McpPresetCatalog.presets
        assertEquals(8, presets.size)
        assertEquals(presets.size, presets.map { it.id }.toSet().size)
        assertTrue(presets.all { it.url.startsWith("https://") })
        val deepwiki = presets.first { it.id == "deepwiki" }
        val existing = listOf(deepwiki.toDraftSetting().copy(id = "s1", url = "https://MCP.DEEPWIKI.COM/mcp/"))
        assertTrue(McpPresetCatalog.isInstalled(deepwiki, existing))
        assertFalse(McpPresetCatalog.isInstalled(presets.first { it.id == "gitmcp" }, existing))
    }
}
