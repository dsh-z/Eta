package io.github.mangi.eta.data.repository

import android.app.Application
import io.github.mangi.eta.data.db.ConversationSkillCallRow
import io.github.mangi.eta.data.db.ConversationCommandCallRow
import io.github.mangi.eta.data.db.ConversationToolCallRow
import io.github.mangi.eta.data.db.ConversationUsageRow
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.provider.CommunityCatalogParser
import io.github.mangi.eta.data.provider.CommunityCatalogSource
import io.github.mangi.eta.data.provider.ModelCostProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class TokenUsageAnalyticsRepositoryTest {

    @Test
    fun extractsCommandProgramsAndKeepsEightTokenCategories() {
        assertEquals("git", TokenUsageAnalyticsRepository.extractCommandProgram("shell_exec", "{\"command\":\"git status\"}"))
        assertEquals("adb", TokenUsageAnalyticsRepository.extractCommandProgram("terminal", "cmd=adb devices"))
        assertEquals(null, TokenUsageAnalyticsRepository.extractCommandProgram("weather", "today"))
        val slices = TokenUsageAnalyticsRepository.aggregate(
            rows = listOf(ConversationUsageRow("c1", "测试", 10L, null, null, 100, 40, 10, 0, 0, 100L, 40, ttftMs = 20L, llmMs = 120L, toolMs = 30L)),
            modelsByLocalId = emptyMap(), projectsById = emptyMap(), pricingIndex = emptyMap(),
            commandCallRows = listOf(
                ConversationCommandCallRow("c1", "shell_exec", "command=git status", "Success", 20L),
                ConversationCommandCallRow("c1", "shell_exec", "command=git diff", "Failed", 30L),
            ),
        )
        assertEquals(1, slices.commandStats.size)
        assertEquals(2, slices.commandStats.single().count)
        assertEquals(8, slices.tokenComposition8.size)
        assertEquals(slices.totalTokens, slices.tokenComposition8.sumOf { it.tokens })
        val timing = requireNotNull(slices.timingSummary)
        assertTrue(timing.answerMs >= 0L)
        assertTrue(timing.toolArgsMs >= 0L)
    }

    @Test
    fun parsesCommunityCatalogCostProfileAndAggregatesMetrics() {
        val rawCatalog = """
            {
              "openai": {
                "name": "OpenAI",
                "npm": "@ai-sdk/openai",
                "api": "https://api.openai.com/v1",
                "models": {
                  "gpt-5.4": {
                    "name": "GPT-5.4",
                    "tool_call": true,
                    "modalities": { "input": ["text"], "output": ["text"] },
                    "limit": { "context": 400000, "output": 128000 },
                    "cost": { "input": 1.25, "output": 10.0, "cache_read": 0.125 }
                  }
                }
              }
            }
        """.trimIndent()

        val catalog = CommunityCatalogParser.parse(rawCatalog, CommunityCatalogSource.SNAPSHOT)
        val parsedCost = catalog.providers.single().models.single().cost
        assertNotNull(parsedCost)
        assertEquals(1.25, parsedCost!!.inputPerMillionUsd, 1e-6)
        assertEquals(10.0, parsedCost.outputPerMillionUsd, 1e-6)
        assertEquals(0.125, parsedCost.cacheReadPerMillionUsd!!, 1e-6)

        val paidModel = Model(id = "local-paid", modelId = "openai/gpt-5.4", displayName = "GPT-5.4")
        val freeModel = Model(id = "local-free", modelId = "workbuddy-ai/hy4flash-free", displayName = "HY4 Free")

        val rows = listOf(
            ConversationUsageRow(
                conversationId = "c1",
                conversationTitle = "Work",
                updatedAt = 1_000L,
                modelId = "local-paid",
                projectId = "p1",
                inputTokens = 100_000,
                outputTokens = 10_000,
                reasoningTokens = 2_000,
                cachedTokens = 100_000,
                cacheWriteTokens = 0,
                decodeMs = 500L,
                decodeTokens = 100,
            ),
            ConversationUsageRow(
                conversationId = "c2",
                conversationTitle = "Free Test",
                updatedAt = 2_000L,
                modelId = "local-free",
                projectId = null,
                inputTokens = 50_000,
                outputTokens = 5_000,
                reasoningTokens = null,
                cachedTokens = 0,
                cacheWriteTokens = 0,
                decodeMs = 500L,
                decodeTokens = 100,
            ),
        )

        val snapshot = TokenUsageAnalyticsRepository.aggregate(
            rows = rows,
            modelsByLocalId = mapOf(paidModel.id to paidModel, freeModel.id to freeModel),
            projectsById = mapOf("p1" to "研究项目"),
            pricingIndex = mapOf("gpt-5.4" to parsedCost),
        )

        assertEquals(265_000L, snapshot.totalTokens)
        assertEquals(2, snapshot.activeConversations)
        assertEquals(2, snapshot.assistantTurns)
        assertEquals(200.0, snapshot.averageDecodeTps!!, 1e-3)
        assertEquals(0.4, snapshot.cacheHitRatio!!, 1e-6)

        // c1 USD = 0.1 * 1.25 + 0.1 * 0.125 + 0.01 * 10.0 = 0.125 + 0.0125 + 0.1 = 0.2375
        // c2 is free channel -> 0.0
        assertEquals(0.2375, snapshot.totalEstimatedUsd, 1e-6)
        assertEquals(2, snapshot.modelBreakdowns.size)
        assertEquals("GPT-5.4", snapshot.modelBreakdowns[0].displayName)
        assertTrue(snapshot.modelBreakdowns[1].isFreeChannel)
        assertEquals("研究项目", snapshot.projectBreakdowns[0].projectName)
        assertEquals(2, snapshot.topConversations.size)
        assertEquals("Work", snapshot.topConversations[0].title)
    }

    @Test
    fun buildsZeroFilledTrendBucketsAndTopConversations() {
        val now = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.DECEMBER, 10, 14, 30, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        val twoDaysAgo = now - 2L * 24L * 60L * 60L * 1000L
        val model = Model(id = "m1", modelId = "deepseek-chat", displayName = "DeepSeek")

        val rows = listOf(
            ConversationUsageRow(
                conversationId = "c-today",
                conversationTitle = "今日主对话",
                updatedAt = now,
                modelId = "m1",
                projectId = null,
                inputTokens = 2_000,
                outputTokens = 500,
                reasoningTokens = null,
                cachedTokens = 0,
                cacheWriteTokens = 0,
                decodeMs = null,
                decodeTokens = null,
            ),
            ConversationUsageRow(
                conversationId = "c-old",
                conversationTitle = "两天前对话",
                updatedAt = twoDaysAgo,
                modelId = "m1",
                projectId = null,
                inputTokens = 4_000,
                outputTokens = 1_000,
                reasoningTokens = null,
                cachedTokens = 0,
                cacheWriteTokens = 0,
                decodeMs = null,
                decodeTokens = null,
            ),
        )

        val todaySnap = TokenUsageAnalyticsRepository.aggregate(
            rows = rows,
            modelsByLocalId = mapOf("m1" to model),
            projectsById = emptyMap(),
            pricingIndex = emptyMap(),
            range = UsageTimeRange.TODAY,
            nowMillis = now,
        )
        assertEquals(8, todaySnap.trendBuckets.size)
        assertEquals(2_500L, todaySnap.trendBuckets[4].totalTokens) // 12:00-15:00 slot
        assertTrue(todaySnap.trendBuckets[4].isCurrent)

        val sevenDaySnap = TokenUsageAnalyticsRepository.aggregate(
            rows = rows,
            modelsByLocalId = mapOf("m1" to model),
            projectsById = emptyMap(),
            pricingIndex = emptyMap(),
            range = UsageTimeRange.LAST_7_DAYS,
            nowMillis = now,
        )
        assertEquals(7, sevenDaySnap.trendBuckets.size)
        assertEquals(5_000L, sevenDaySnap.trendBuckets[4].totalTokens) // 12/08
        assertEquals(2_500L, sevenDaySnap.trendBuckets[6].totalTokens) // 12/10 (今日)
        assertEquals(0L, sevenDaySnap.trendBuckets[0].totalTokens)
        assertEquals("两天前对话", sevenDaySnap.topConversations[0].title)
        assertEquals(56, sevenDaySnap.heatmapCells.size)
        assertEquals(2, sevenDaySnap.activeDays84)
        assertEquals(7, sevenDaySnap.last7DaysBuckets.size)
        assertTrue(TokenUsageAnalyticsRepository.buildCsvReport(sevenDaySnap, useCny = true).contains("InputTokens"))
        assertTrue(TokenUsageAnalyticsRepository.buildMarkdownReport(sevenDaySnap, useCny = true).contains("Token"))
    }

    @Test
    fun aggregatesDshTimingToolStatsAndSessionContextCards() {
        val now = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.DECEMBER, 10, 18, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        val model = Model(
            id = "m1",
            modelId = "deepseek-chat",
            displayName = "DeepSeek V4.1",
            contextWindow = 128_000,
        )
        val rows = listOf(
            ConversationUsageRow(
                conversationId = "c1",
                conversationTitle = "排查样式问题",
                updatedAt = now,
                modelId = "m1",
                projectId = "p1",
                inputTokens = 10_000,
                outputTokens = 1_500,
                reasoningTokens = 500,
                cachedTokens = 8_000,
                cacheWriteTokens = 2_000,
                decodeMs = 3_000L,
                decodeTokens = 300,
                createdAt = now - 60_000L,
                contextTokens = 20_000,
                stepCount = 4,
                llmMs = 5_000L,
                toolMs = 2_500L,
                ttftMs = 1_200L,
                sortIndex = 1,
            ),
        )
        val toolRows = listOf(
            ConversationToolCallRow(
                conversationId = "c1",
                toolName = "read_file",
                updatedAt = now,
                callCount = 3,
                successCount = 2,
                failedCount = 1,
            ),
        )
        val skillRows = listOf(
            ConversationSkillCallRow(
                conversationId = "c1",
                toolName = "skills_read",
                argumentsSummary = """{"name":"code-review"}""",
                updatedAt = now,
            ),
        )
        val snap = TokenUsageAnalyticsRepository.aggregate(
            rows = rows,
            modelsByLocalId = mapOf("m1" to model),
            projectsById = mapOf("p1" to "dsh-context"),
            pricingIndex = emptyMap(),
            range = UsageTimeRange.LAST_30_DAYS,
            nowMillis = now,
            toolRows = toolRows,
            skillRows = skillRows,
            lastUserMessages = mapOf("c1" to "请仿写看板布局"),
        )

        assertEquals(6, snap.trendBuckets.size)
        assertEquals(4, snap.totalSteps)
        val timing = snap.timingSummary!!
        assertEquals(1_200L, timing.ttftMs)
        assertEquals(3_000L, timing.decodeMs)
        assertEquals(2_500L, timing.toolMs)
        assertEquals(800L, timing.overheadMs)
        assertEquals(3, timing.toolCallCount)
        assertEquals(1, snap.toolStats.size)
        assertEquals("read_file", snap.toolStats[0].toolName)
        assertEquals(2, snap.toolStats[0].successCount)
        assertEquals(1, snap.toolStats[0].failedCount)
        assertEquals(1, snap.skillStats.size)
        assertEquals("code-review", snap.skillStats[0].skillName)
        assertNotNull(snap.modelBreakdowns[0].costProfile)
        assertEquals(1, snap.allConversations.size)
        val card = snap.allConversations[0]
        assertEquals(20_000, card.latestContextTokens)
        assertEquals(128_000, card.contextWindowTokens)
        assertEquals(4, card.stepCount)
        assertEquals("请仿写看板布局", card.lastUserPreview)
        assertTrue("read_file" in card.usedTools)
        assertTrue("code-review" in card.usedSkills)
    }

    @Test
    fun longRangeBuildsWeeklyBucketsAndReportEscapesCommaNames() {
        val now = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 31, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val model = Model(id = "m1", modelId = "test/model", displayName = "模型, 带逗号")
        val rows = (0 until 40).map { offset ->
            ConversationUsageRow(
                conversationId = "c$offset",
                conversationTitle = "会话 $offset",
                updatedAt = now - offset * 86_400_000L,
                modelId = "m1",
                projectId = null,
                inputTokens = 100,
                outputTokens = 20,
                reasoningTokens = null,
                cachedTokens = 0,
                cacheWriteTokens = 0,
                decodeMs = 500L,
                decodeTokens = 20,
            )
        }
        val snapshot = TokenUsageAnalyticsRepository.aggregate(
            rows = rows,
            modelsByLocalId = mapOf("m1" to model),
            projectsById = emptyMap(),
            pricingIndex = emptyMap(),
            nowMillis = now,
        )
        assertTrue(snapshot.dailyBuckets.size > 31)
        assertTrue(snapshot.weeklyBuckets.size >= 5)
        assertEquals(UsageChartGranularity.WEEKLY, snapshot.recommendedGranularity)

        val markdown = TokenUsageAnalyticsRepository.formatUsageReportMarkdown(snapshot, UsageCurrency.USD, "测试区间")
        val csv = TokenUsageAnalyticsRepository.formatUsageReportCsv(snapshot, UsageCurrency.USD)
        assertTrue(markdown.contains("总 Token"))
        assertTrue(markdown.contains("模型, 带逗号"))
        assertTrue(csv.contains("模型,\"模型, 带逗号\""))
        assertTrue(csv.contains("日期趋势"))
    }

    @Test
    fun filteredExportScopesReportToSelectedConversations() {
        val now = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 10, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val paidModel = Model(id = "paid", modelId = "test/paid", displayName = "付费模型")
        val freeModel = Model(id = "free", modelId = "workbuddy-ai/hy4flash-free", displayName = "免费模型")
        val pricing = ModelCostProfile(inputPerMillionUsd = 1.0, outputPerMillionUsd = 2.0)
        fun row(id: String, title: String, modelId: String, input: Int) = ConversationUsageRow(
            conversationId = id,
            conversationTitle = title,
            updatedAt = now,
            modelId = modelId,
            projectId = null,
            inputTokens = input,
            outputTokens = 0,
            reasoningTokens = null,
            cachedTokens = 0,
            cacheWriteTokens = 0,
            decodeMs = null,
            decodeTokens = null,
        )
        val snapshot = TokenUsageAnalyticsRepository.aggregate(
            rows = listOf(
                row("c-keep", "保留的会话", "paid", 1_000_000),
                row("c-drop", "被筛掉的会话", "free", 500_000),
            ),
            modelsByLocalId = mapOf(paidModel.id to paidModel, freeModel.id to freeModel),
            projectsById = emptyMap(),
            pricingIndex = mapOf("test/paid" to pricing),
            nowMillis = now,
        )

        // 模拟面板筛选：只保留付费会话
        val filtered = snapshot.allConversations.filter { it.conversationId == "c-keep" }
        assertEquals(1, filtered.size)

        val csv = TokenUsageAnalyticsRepository.formatUsageReportCsv(
            snapshot = snapshot,
            currency = UsageCurrency.USD,
            conversations = filtered,
            filterLabel = "搜索 \"保留\"",
        )
        assertTrue(csv.contains("筛选范围"))
        assertTrue(csv.contains("保留的会话"))
        assertFalse(csv.contains("被筛掉的会话"))
        // 筛选后 KPI 只统计保留会话：1,000,000 tok × 1.0 USD/M = 1.0 USD
        assertTrue(csv.contains("筛选汇总"))
        assertTrue(csv.contains("1.0000"))
        assertFalse(csv.contains("日期趋势"))

        val markdown = TokenUsageAnalyticsRepository.formatUsageReportMarkdown(
            snapshot = snapshot,
            currency = UsageCurrency.USD,
            rangeLabel = "当前区间",
            conversations = filtered,
            filterLabel = "搜索 \"保留\"",
        )
        assertTrue(markdown.contains("筛选：搜索 \"保留\"（1 个会话）"))
        assertTrue(markdown.contains("## 会话明细"))
        assertTrue(markdown.contains("保留的会话"))
        assertFalse(markdown.contains("被筛掉的会话"))
        assertTrue(markdown.contains("- 会话数 / 轮次：1 / 1"))
        assertTrue(markdown.contains("- 总 Token：1000000"))
    }

    @Test
    fun filteredExportWithEmptySelectionStillLabelsFilter() {
        val now = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 10, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val model = Model(id = "m1", modelId = "test/model", displayName = "模型")
        val snapshot = TokenUsageAnalyticsRepository.aggregate(
            rows = listOf(
                ConversationUsageRow(
                    conversationId = "c1",
                    conversationTitle = "会话",
                    updatedAt = now,
                    modelId = "m1",
                    projectId = null,
                    inputTokens = 100,
                    outputTokens = 0,
                    reasoningTokens = null,
                    cachedTokens = 0,
                    cacheWriteTokens = 0,
                    decodeMs = null,
                    decodeTokens = null,
                ),
            ),
            modelsByLocalId = mapOf("m1" to model),
            projectsById = emptyMap(),
            pricingIndex = emptyMap(),
            nowMillis = now,
        )

        // 筛选结果为空时仍应输出可辨识的空账单，而不是回退成全量数据。
        val csv = TokenUsageAnalyticsRepository.formatUsageReportCsv(
            snapshot = snapshot,
            currency = UsageCurrency.CNY,
            conversations = emptyList(),
            filterLabel = "无匹配会话",
        )
        assertTrue(csv.contains("筛选范围"))
        assertTrue(csv.contains("无匹配会话"))
        assertFalse(csv.contains("日期趋势"))

        // 不传新参数时保持旧行为，向后兼容。
        val legacyCsv = TokenUsageAnalyticsRepository.formatUsageReportCsv(snapshot, UsageCurrency.CNY)
        assertTrue(legacyCsv.contains("日期趋势"))
        assertFalse(legacyCsv.contains("筛选范围"))
    }

    @Test
    fun calculatesMonthlyPacePeriodDeltaAndPeakDay() {
        val now = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 10, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val model = Model(id = "paid", modelId = "test/paid", displayName = "付费模型")
        val pricing = ModelCostProfile(inputPerMillionUsd = 1.0, outputPerMillionUsd = 2.0)
        fun row(id: String, at: Long, input: Int) = ConversationUsageRow(
            conversationId = id,
            conversationTitle = id,
            updatedAt = at,
            modelId = "paid",
            projectId = null,
            inputTokens = input,
            outputTokens = 0,
            reasoningTokens = null,
            cachedTokens = 0,
            cacheWriteTokens = 0,
            decodeMs = null,
            decodeTokens = null,
        )
        val rows = listOf(
            row("previous", now - 7L * 86_400_000L, 100),
            row("current", now, 700),
        )
        val snapshot = TokenUsageAnalyticsRepository.aggregate(
            rows = rows,
            modelsByLocalId = mapOf("paid" to model),
            projectsById = emptyMap(),
            pricingIndex = mapOf("test/paid" to pricing),
            range = UsageTimeRange.LAST_7_DAYS,
            nowMillis = now,
        )

        assertEquals(0.0008, snapshot.monthSpentUsd, 1e-9)
        assertEquals(0.00248, snapshot.projectedMonthUsd, 1e-9)
        assertEquals(10f / 31f, snapshot.monthElapsedRatio, 1e-6f)
        assertEquals(600f, snapshot.tokenDeltaPercent!!, 1e-3f)
        assertEquals(600f, snapshot.costDeltaPercent!!, 1e-3f)
        assertEquals(700L, snapshot.peakDailyTokens)
        assertEquals("12/10", snapshot.peakDayLabel)
    }

    @Test
    fun `custom model pricing encode and decode round trip`() {
        val withCache = ModelCostProfile(inputPerMillionUsd = 1.5, outputPerMillionUsd = 6.0, cacheReadPerMillionUsd = 0.375)
        val encoded = TokenUsageAnalyticsRepository.encodeCustomCost(withCache)
        val decoded = TokenUsageAnalyticsRepository.decodeCustomCost(encoded)
        assertEquals(withCache, decoded)

        val withoutCache = ModelCostProfile(inputPerMillionUsd = 0.8, outputPerMillionUsd = 3.2, cacheReadPerMillionUsd = null)
        assertEquals(
            withoutCache,
            TokenUsageAnalyticsRepository.decodeCustomCost(TokenUsageAnalyticsRepository.encodeCustomCost(withoutCache)),
        )
        assertNull(TokenUsageAnalyticsRepository.decodeCustomCost("-1.0,2.0"))
        assertNull(TokenUsageAnalyticsRepository.decodeCustomCost("abc"))
    }

    @Test
    fun `burn rate calculates 1h 5h window and estimates limit countdown`() {
        val now = 1_765_000_000_000L
        val model = Model(id = "paid", modelId = "test/paid", displayName = "Paid")
        val pricing = ModelCostProfile(inputPerMillionUsd = 1.0, outputPerMillionUsd = 2.0)
        fun row(id: String, updatedAt: Long, input: Int) = ConversationUsageRow(
            conversationId = id,
            conversationTitle = id,
            updatedAt = updatedAt,
            modelId = "paid",
            projectId = null,
            inputTokens = input,
            outputTokens = 0,
            reasoningTokens = null,
            cachedTokens = 0,
            cacheWriteTokens = 0,
            decodeMs = null,
            decodeTokens = null,
        )
        val rows = listOf(
            row("r-4h", now - 4L * 3_600_000L, 600_000),
            row("r-30m", now - 30L * 60_000L, 300_000),
            row("r-old", now - 8L * 3_600_000L, 900_000),
        )
        val snap = TokenUsageAnalyticsRepository.aggregate(
            rows = rows,
            modelsByLocalId = mapOf("paid" to model),
            projectsById = emptyMap(),
            pricingIndex = mapOf("test/paid" to pricing),
            range = UsageTimeRange.ALL,
            nowMillis = now,
        )
        assertEquals(300_000L, snap.burnRate.last1hTokens)
        assertEquals(900_000L, snap.burnRate.last5hTokens)
        assertEquals(10_000L, snap.burnRate.burnTokensPerMin)
        assertEquals(60, snap.burnRate.nextResetInMinutes)
        assertEquals(110, snap.burnRate.estimateMinutesToLimit(2_000_000L))
        assertEquals(0, snap.burnRate.estimateMinutesToLimit(500_000L))
    }
}
