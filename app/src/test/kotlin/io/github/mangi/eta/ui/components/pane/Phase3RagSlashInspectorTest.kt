package io.github.mangi.eta.ui.components.pane

import android.app.Application
import io.github.mangi.eta.data.repository.LocalRagChunker
import io.github.mangi.eta.data.repository.LocalRagRepository
import io.github.mangi.eta.data.repository.SlashActionType
import io.github.mangi.eta.data.repository.SlashCommandRepository
import io.github.mangi.eta.ui.model.AgentMessageUi
import io.github.mangi.eta.ui.model.SystemNoticeCode
import io.github.mangi.eta.ui.model.SystemNoticeMessageUi
import io.github.mangi.eta.ui.model.ThinkingMessageUi
import io.github.mangi.eta.ui.model.TokenUsageUi
import io.github.mangi.eta.ui.model.ToolActivityMessageUi
import io.github.mangi.eta.ui.model.ToolActivityStatusUi
import io.github.mangi.eta.ui.model.UserMessageUi
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class Phase3RagSlashInspectorTest {

    @Test
    fun ragChunkerAndRepositoryIndexAndSearchChineseAndEnglish() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val longText = buildString {
            appendLine("Eta iOS 液态玻璃版本支持与官方版共存。")
            appendLine("第二段说明：Kotlin Compose 与 SQLite FTS5 用于离线本地知识库检索，支持 BM25 排序。")
            repeat(20) { idx ->
                appendLine("填充段落 $idx：这里是一些无关紧要的背景描述文字，用于测试滑窗分块是否正常工作。")
            }
        }
        val chunks = LocalRagChunker.split(longText, maxChunkChars = 220, overlapChars = 40)
        assertTrue(chunks.size >= 2)

        val inserted = LocalRagRepository.importTextDocument(
            context = context,
            title = "架构说明.md",
            rawContent = longText,
        ).getOrThrow()

        val hits = LocalRagRepository.searchRelevantChunks(context, "SQLite 离线知识库")
        assertTrue(hits.isNotEmpty())
        assertEquals("架构说明.md", hits.first().docTitle)

        val injection = LocalRagRepository.formatContextInjection(hits)
        assertNotNull(injection)
        assertTrue(injection!!.contains("<local_knowledge_context>"))

        val previews = LocalRagRepository.previewMatches(context, "SQLite 离线知识库")
        assertTrue(previews.isNotEmpty())
        assertEquals("架构说明.md", previews.first().docTitle)
        assertTrue(previews.first().snippet.contains("SQLite"))
        assertTrue(previews.first().matchedTerms.isNotEmpty())

        LocalRagRepository.setDocumentScope(context, inserted.id, "conversation-1")
        assertTrue(LocalRagRepository.searchRelevantChunks(context, "SQLite 离线知识库").isEmpty())
        assertTrue(LocalRagRepository.searchRelevantChunks(context, "SQLite 离线知识库", currentConversationId = "conversation-1").isNotEmpty())

        LocalRagRepository.toggleDocumentEnabled(context, inserted.id, false)
        assertTrue(LocalRagRepository.previewMatches(context, "SQLite 离线知识库", "conversation-1").isEmpty())

        LocalRagRepository.deleteDocument(context, inserted.id)
    }

    @Test
    fun slashCommandMatchesBuiltInsAndSnippets() {
        val all = SlashCommandRepository.matchInput("/")
        assertTrue(all.none { it.command in setOf("/compact", "/rag", "/context", "/arena", "/clear") })
        assertTrue(all.any { it.command == "/translate" && it.actionType == SlashActionType.INSERT_SNIPPET })
        assertTrue(all.any { it.command == "/chart" })

        val filtered = SlashCommandRepository.matchInput("/tr")
        assertEquals(listOf("/translate"), filtered.map { it.command })

        val saved = SlashCommandRepository.saveCustomSnippet("/ai-preset", "AI生成预设", "请帮我写一段周报")
        assertTrue(saved.any { it.command == "/ai-preset" })
        assertTrue(SlashCommandRepository.matchInput("/ai", saved).any { it.title == "AI生成预设" })
        val afterDelete = SlashCommandRepository.deleteCustomSnippet("/ai-preset")
        assertTrue(afterDelete.none { it.command == "/ai-preset" })

        assertTrue(SlashCommandRepository.matchInput("hello /translate").isEmpty())
    }

    @Test
    fun ftsScopeFilterKeepsCurrentConversationInsideTopKWindow() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val otherDocuments = (1..12).map { index ->
            LocalRagRepository.importTextDocument(
                context,
                "其他会话-$index.md",
                "target-keyword 其他会话高分片段 $index",
            ).getOrThrow()
        }
        otherDocuments.forEach { document ->
            LocalRagRepository.setDocumentScope(context, document.id, "other-conversation")
        }
        val current = LocalRagRepository.importTextDocument(
            context,
            "当前会话.md",
            "target-keyword 当前会话必须被召回",
        ).getOrThrow()
        LocalRagRepository.setDocumentScope(context, current.id, "current-conversation")

        val hits = LocalRagRepository.searchRelevantChunks(
            context = context,
            query = "target-keyword",
            limit = 1,
            currentConversationId = "current-conversation",
        )
        assertEquals("当前会话.md", hits.single().docTitle)

        LocalRagRepository.deleteDocument(context, current.id)
        otherDocuments.forEach { LocalRagRepository.deleteDocument(context, it.id) }
    }

    @Test
    fun contextInspectorAnalyzerComputesCompositionAndTimeline() {
        val messages = listOf(
            UserMessageUi(id = "u1", content = "Hello"),
            ThinkingMessageUi(id = "t1", content = "Think", isStreaming = false),
            ToolActivityMessageUi(
                id = "tool1",
                toolName = "read_file",
                status = ToolActivityStatusUi.Success,
                argumentsSummary = "README.md",
            ),
            AgentMessageUi(
                id = "m1",
                content = "First reply",
                usage = TokenUsageUi(
                    contextTokens = 10_000,
                    inputTokens = 8_000,
                    cachedTokens = 2_000,
                    outputTokens = 500,
                    decodeMs = 1_000L,
                    decodeTokens = 100,
                    ttftMs = 800L,
                    stepCount = 2,
                ),
            ),
            SystemNoticeMessageUi(
                id = "n1",
                code = SystemNoticeCode.ContextCompaction,
                contextTokens = 4_200,
                running = false,
            ),
            AgentMessageUi(
                id = "m2",
                content = "Second reply",
                usage = TokenUsageUi(
                    contextTokens = 6_000,
                    inputTokens = 2_000,
                    cachedTokens = 4_000,
                    outputTokens = 200,
                    decodeMs = 1_000L,
                    decodeTokens = 200,
                    ttftMs = 400L,
                    stepCount = 1,
                ),
            ),
        )
        val summary = ContextInspectorAnalyzer.analyze(messages, contextWindowTokens = 200_000)
        assertEquals(6_000, summary.latestContextTokens)
        assertEquals(0.03f, summary.windowUsageRatio!!, 1e-4f)
        assertEquals(1, summary.compactionCount)
        assertEquals(2, summary.assistantTurnCount)
        assertEquals(3, summary.turns.size)
        assertEquals(1_800, summary.turns[0].contextDeltaTokens) // 6000 - 4200
        assertEquals(-5_800, summary.turns[1].contextDeltaTokens) // 4200 - 10000
        assertEquals(5, summary.userChars)
        assertEquals(5, summary.thinkingChars)
        assertEquals(1, summary.toolCallCount)
        assertEquals(150.0, summary.averageDecodeTps!!, 1e-3)
        assertEquals(600L, summary.averageTtftMs)
        assertTrue(summary.cacheHitRatio!! > 0.3)
        assertEquals(8, summary.currentComposition8.size)
        assertTrue(summary.currentComposition8.sumOf { it.tokens } > 0L)
        assertEquals("README.md", summary.fileActivities.single().displayName)
        assertEquals("读取", summary.fileActivities.single().actionLabel)
        assertTrue(summary.turns.any { it.userPreview == "Hello" && it.responsePreview == "First reply" })
    }

    @Test
    fun contextInspectorAnalyzerExtractsActivitiesAndKeyEvents() {
        val messages = listOf(
            UserMessageUi("u", "请执行命令并读取配置"),
            ToolActivityMessageUi("skill", "skills_read_project", ToolActivityStatusUi.Success, "project skill", resultSummary = "技能说明"),
            ToolActivityMessageUi("read", "read_file", ToolActivityStatusUi.Success, "src/main.kt", resultSummary = "文件内容"),
            ToolActivityMessageUi("exec", "shell", ToolActivityStatusUi.Success, "ignored", command = "git status --short", resultSummary = "工作区干净"),
            ToolActivityMessageUi("failed", "command", ToolActivityStatusUi.Failed, "echo bad", command = "echo bad", resultSummary = "退出码 1"),
            AgentMessageUi("large", "已完成", usage = TokenUsageUi(contextTokens = 25_000, inputTokens = 25_000, outputTokens = 100)),
            SystemNoticeMessageUi("compact", SystemNoticeCode.ContextCompaction, contextTokens = 2_000, running = false),
        )

        val summary = ContextInspectorAnalyzer.analyze(messages, 100_000)
        assertEquals(8, summary.currentComposition8.size)
        assertTrue(summary.fileActivities.any { it.path.contains("src/main.kt") })
        assertEquals(2, summary.commandExecutions.size)
        assertTrue(summary.commandExecutions.any { it.program == "git" && it.succeeded })
        assertTrue(summary.commandExecutions.any { !it.succeeded })
        assertTrue(summary.keyEvents.any { it.kind == "技能" })
        assertTrue(summary.keyEvents.any { it.kind == "失败" })
        assertTrue(summary.keyEvents.any { it.kind == "突增" })
        assertTrue(summary.keyEvents.any { it.kind == "压缩" })
        assertEquals("请执行命令并读取配置", summary.turns.last().userPreview)
        assertEquals("已完成", summary.turns.last().responsePreview)
    }

    @Test
    fun contextRunwayEstimatesRemainingTurnsFromRecentPositiveDeltas() {
        val estimate = estimateContextRunway(
            currentContextTokens = 40_000L,
            contextWindowTokens = 100_000,
            positiveTurnDeltas = listOf(2_000L, 4_000L, 6_000L),
            totalAssistantTurns = 3,
        )

        assertNotNull(estimate)
        assertEquals(45_000L, estimate!!.remainingTokensToAutoCompact)
        assertEquals(4_000L, estimate.avgTokensPerTurn)
        assertEquals(11, estimate.estimatedRemainingTurns)
        assertTrue(!estimate.alreadyOverThreshold)
    }

    @Test
    fun contextRunwayReportsThresholdReached() {
        val estimate = estimateContextRunway(
            currentContextTokens = 85_000L,
            contextWindowTokens = 100_000,
            positiveTurnDeltas = listOf(4_000L),
            totalAssistantTurns = 1,
        )

        assertNotNull(estimate)
        assertTrue(estimate!!.alreadyOverThreshold)
        assertEquals(0, estimate.estimatedRemainingTurns)
        assertEquals(0L, estimate.remainingTokensToAutoCompact)
    }

    @Test
    fun contextRunwayReturnsNullForUnknownWindow() {
        assertNull(
            estimateContextRunway(
                currentContextTokens = 40_000L,
                contextWindowTokens = null,
                positiveTurnDeltas = listOf(4_000L),
                totalAssistantTurns = 1,
            ),
        )
    }

    @Test
    fun paneMotionSupportsRightDrawerOffset() {
        val right = conversationPaneMotion(offset = -150f, paneWidth = 300f, allowRightPane = true)
        assertEquals(0.5f, right.progress, 1e-4f)
        assertEquals(-150f, right.foregroundOffset, 1e-4f)

        val clamped = conversationPaneMotion(offset = -500f, paneWidth = 300f, allowRightPane = true)
        assertEquals(1.0f, clamped.progress, 1e-4f)
        assertEquals(-300f, clamped.foregroundOffset, 1e-4f)
    }
}
