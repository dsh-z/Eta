package io.github.mangi.eta.data.repository

import android.content.Context
import io.github.mangi.eta.data.db.ConversationSkillCallRow
import io.github.mangi.eta.data.db.ConversationCommandCallRow
import io.github.mangi.eta.data.db.ConversationCategoryCharRow
import io.github.mangi.eta.data.db.ConversationToolCallRow
import io.github.mangi.eta.data.db.ConversationUsageRow
import io.github.mangi.eta.data.db.EtaDatabase
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.provider.ModelCostProfile
import io.github.mangi.eta.data.repository.catalog.CommunityCatalogRepository
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class UsageTimeRange {
    TODAY,
    LAST_7_DAYS,
    LAST_30_DAYS,
    ALL,
}

internal enum class UsageChartGranularity { DAILY, WEEKLY }

internal enum class UsageCurrency { USD, CNY }

internal data class UsageDailyBucket(
    val label: String,
    val detailLabel: String = label,
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val totalTokens: Long = inputTokens + outputTokens,
    val estimatedUsd: Double = 0.0,
    val isCurrent: Boolean = false,
)

internal data class UsageModelBreakdown(
    val key: String,
    val displayName: String,
    val modelId: String,
    val messageCount: Int,
    val conversationCount: Int,
    val inputTokens: Long,
    val cachedTokens: Long,
    val outputTokens: Long,
    val reasoningTokens: Long,
    val totalTokens: Long,
    val estimatedUsd: Double,
    val isFreeChannel: Boolean,
    val hasPricing: Boolean,
    val costProfile: ModelCostProfile? = null,
)

internal data class UsageProjectBreakdown(
    val projectId: String?,
    val projectName: String?,
    val conversationCount: Int,
    val totalTokens: Long,
    val estimatedUsd: Double,
)

internal data class UsageTrendBucket(
    val label: String,
    val detailLabel: String,
    val inputTokens: Long,
    val outputTokens: Long,
    val totalTokens: Long,
    val estimatedUsd: Double,
    val isCurrent: Boolean,
)

internal data class UsageTimingSummary(
    val ttftMs: Long,
    val decodeMs: Long,
    val toolMs: Long,
    val overheadMs: Long,
    val totalActiveMs: Long,
    val modelCalls: Int,
    val toolCallCount: Int,
    val averageDecodeTps: Double?,
    val reasoningMs: Long = 0L,
    val answerMs: Long = 0L,
    val toolArgsMs: Long = 0L,
)

internal data class UsageCommandStat(
    val program: String, val count: Int, val successCount: Int, val failedCount: Int,
    val lastUsedMillis: Long, val conversationIds: Set<String> = emptySet(),
)

internal data class UsageTokenCategorySlice(
    val key: String, val label: String, val tokens: Long, val ratio: Float,
)

internal data class UsageToolStat(
    val toolName: String,
    val callCount: Int,
    val conversationCount: Int,
    val latestUsedAt: Long,
    val conversationIds: Set<String> = emptySet(),
    val successCount: Int = callCount,
    val failedCount: Int = 0,
)

internal data class UsageSkillStat(
    val skillName: String,
    val callCount: Int,
    val conversationCount: Int,
    val latestUsedAt: Long,
    val conversationIds: Set<String> = emptySet(),
)

internal data class UsageConversationBreakdown(
    val conversationId: String,
    val title: String,
    val modelDisplayName: String,
    val turnCount: Int,
    val inputTokens: Long,
    val outputTokens: Long,
    val totalTokens: Long,
    val estimatedUsd: Double,
    val isFreeChannel: Boolean,
    val hasPricing: Boolean,
    val projectId: String? = null,
    val projectName: String? = null,
    val stepCount: Int = turnCount,
    val updatedAt: Long = 0L,
    val createdAt: Long = 0L,
    val latestContextTokens: Int = 0,
    val contextWindowTokens: Int? = null,
    val latestUncachedInput: Long = 0L,
    val latestCachedRead: Long = 0L,
    val latestCacheWrite: Long = 0L,
    val latestOutput: Long = 0L,
    val lastUserPreview: String? = null,
    val dayKey: String = "",
    val usedTools: Set<String> = emptySet(),
    val usedSkills: Set<String> = emptySet(),
    val usedCommands: Set<String> = emptySet(),
)

internal data class UsageHeatmapCell(
    val dateLabel: String,
    val totalTokens: Long,
    val inputTokens: Long,
    val outputTokens: Long,
    val level: Int,
    val isToday: Boolean,
    val dayKey: String = "",
    val sessionCount: Int = 0,
    val monthTag: String? = null,
    val isFuture: Boolean = false,
)

internal data class UsageDashboardSnapshot(
    val totalTokens: Long,
    val uncachedInputTokens: Long,
    val cachedInputTokens: Long,
    val cacheWriteTokens: Long,
    val outputTokens: Long,
    val reasoningTokens: Long,
    val totalEstimatedUsd: Double,
    val totalCacheSavedUsd: Double = 0.0,
    val averageDecodeTps: Double?,
    val cacheHitRatio: Double?,
    val activeConversations: Int,
    val assistantTurns: Int,
    val modelBreakdowns: List<UsageModelBreakdown>,
    val projectBreakdowns: List<UsageProjectBreakdown>,
    val trendBuckets: List<UsageTrendBucket> = emptyList(),
    val topConversations: List<UsageConversationBreakdown> = emptyList(),
    val heatmapCells: List<UsageHeatmapCell> = emptyList(),
    val activeDays84: Int = 0,
    val currentStreakDays: Int = 0,
    val totalSteps: Int = 0,
    val pricedConversationCount: Int = 0,
    val timingSummary: UsageTimingSummary? = null,
    val toolStats: List<UsageToolStat> = emptyList(),
    val skillStats: List<UsageSkillStat> = emptyList(),
    val last7DaysBuckets: List<UsageTrendBucket> = emptyList(),
    val allConversations: List<UsageConversationBreakdown> = emptyList(),
    val dailyBuckets: List<UsageDailyBucket> = emptyList(),
    val weeklyBuckets: List<UsageDailyBucket> = emptyList(),
    val recommendedGranularity: UsageChartGranularity = UsageChartGranularity.DAILY,
    val monthSpentUsd: Double = 0.0,
    val projectedMonthUsd: Double = 0.0,
    val monthElapsedRatio: Float = 0f,
    val tokenDeltaPercent: Float? = null,
    val costDeltaPercent: Float? = null,
    val peakDailyTokens: Long = 0L,
    val peakDayLabel: String = "",
    val commandStats: List<UsageCommandStat> = emptyList(),
    val tokenComposition8: List<UsageTokenCategorySlice> = emptyList(),
    val burnRate: UsageBurnRateSummary = UsageBurnRateSummary(),
)

/**
 * 单次调用（如 Arena 单模型作答）的费用估算结果。
 *
 * @property estimatedUsd 估算美元费用；免费渠道或无定价时为 0。
 * @property hasPricing 是否命中目录/自定义/内置兜底单价。
 * @property isFreeChannel apiModelId 是否为免费渠道后缀。
 */
data class SingleModelCostEstimate(
    val estimatedUsd: Double,
    val hasPricing: Boolean,
    val isFreeChannel: Boolean,
)

internal data class UsageBurnRateSummary(
    val last1hTokens: Long = 0L,
    val last1hUsd: Double = 0.0,
    val last5hTokens: Long = 0L,
    val last5hUsd: Double = 0.0,
    val burnTokensPerMin: Long = 0L,
    val burnUsdPerHour: Double = 0.0,
    val nextResetInMinutes: Int? = null,
) {
    fun estimateMinutesToLimit(quotaTokens: Long): Int? {
        if (quotaTokens <= 0L || burnTokensPerMin <= 0L) return null
        val remaining = (quotaTokens - last5hTokens).coerceAtLeast(0L)
        if (remaining == 0L) return 0
        return ((remaining.toDouble() / burnTokensPerMin.toDouble()).roundToInt()).coerceAtLeast(1)
    }
}

internal typealias TokenUsageAnalyticsSnapshot = UsageDashboardSnapshot

internal object TokenUsageAnalyticsRepository {
    internal const val USD_TO_CNY_RATE = 7.25
    private const val CUSTOM_PRICING_PREFS = "eta_custom_model_pricing"
    private const val QUOTA_PREFS = "eta_usage_budget"
    private const val KEY_QUOTA_WINDOW_TOKENS = "quota_window_5h_tokens"

    fun loadQuotaWindowTokens(context: Context): Long =
        context.applicationContext.getSharedPreferences(QUOTA_PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_QUOTA_WINDOW_TOKENS, 0L)
            .coerceAtLeast(0L)

    fun saveQuotaWindowTokens(context: Context, limitTokens: Long) {
        context.applicationContext.getSharedPreferences(QUOTA_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_QUOTA_WINDOW_TOKENS, limitTokens.coerceAtLeast(0L))
            .apply()
    }

    internal fun encodeCustomCost(cost: ModelCostProfile): String = buildString {
        append(cost.inputPerMillionUsd)
        append(',')
        append(cost.outputPerMillionUsd)
        append(',')
        append(cost.cacheReadPerMillionUsd?.toString().orEmpty())
    }

    internal fun decodeCustomCost(raw: String): ModelCostProfile? {
        val parts = raw.trim().split(',')
        if (parts.size < 2) return null
        val input = parts[0].toDoubleOrNull()?.takeIf { it >= 0.0 } ?: return null
        val output = parts[1].toDoubleOrNull()?.takeIf { it >= 0.0 } ?: return null
        val cache = parts.getOrNull(2)?.trim()?.takeIf { it.isNotEmpty() }?.toDoubleOrNull()?.takeIf { it >= 0.0 }
        return ModelCostProfile(
            inputPerMillionUsd = input,
            outputPerMillionUsd = output,
            cacheReadPerMillionUsd = cache,
        )
    }

    fun loadCustomModelPricing(context: Context): Map<String, ModelCostProfile> {
        val prefs = context.applicationContext.getSharedPreferences(CUSTOM_PRICING_PREFS, Context.MODE_PRIVATE)
        val result = linkedMapOf<String, ModelCostProfile>()
        prefs.all.forEach { (key, value) ->
            val decoded = (value as? String)?.let(::decodeCustomCost) ?: return@forEach
            result[key.lowercase(Locale.US)] = decoded
        }
        return result
    }

    fun saveCustomModelPricing(context: Context, modelId: String, cost: ModelCostProfile?) {
        val normalizedKey = modelId.trim().lowercase(Locale.US)
        if (normalizedKey.isEmpty()) return
        val editor = context.applicationContext.getSharedPreferences(CUSTOM_PRICING_PREFS, Context.MODE_PRIVATE).edit()
        if (cost == null) {
            editor.remove(normalizedKey)
        } else {
            editor.putString(normalizedKey, encodeCustomCost(cost))
        }
        editor.apply()
    }

    /**
     * 估算单个模型一次调用的费用，复用看板同一套定价匹配与免费渠道判定。
     * 免费渠道或无可用单价时返回 0 费用，并通过 [SingleModelCostEstimate.hasPricing] 区分。
     */
    suspend fun estimateSingleModelCost(
        context: Context,
        apiModelId: String,
        inputTokens: Long,
        outputTokens: Long,
        cachedTokens: Long = 0L,
        cacheWriteTokens: Long = 0L,
    ): SingleModelCostEstimate = withContext(Dispatchers.IO) {
        val normalizedInput = inputTokens.coerceAtLeast(0L)
        val normalizedOutput = outputTokens.coerceAtLeast(0L)
        val normalizedCached = cachedTokens.coerceAtLeast(0L)
        val normalizedCacheWrite = cacheWriteTokens.coerceAtLeast(0L)
        val isFree = isFreeChannelModel(apiModelId)
        val costProfile = if (isFree) {
            null
        } else {
            matchCostProfile(apiModelId, buildPricingIndex(context.applicationContext))
        }
        val uncachedInput = (normalizedInput - normalizedCached - normalizedCacheWrite).coerceAtLeast(0L)
        val usd = costProfile?.let {
            estimateUsd(
                uncachedInput = uncachedInput,
                cachedRead = normalizedCached,
                cacheWrite = normalizedCacheWrite,
                output = normalizedOutput,
                cost = it,
            )
        } ?: 0.0
        SingleModelCostEstimate(
            estimatedUsd = usd,
            hasPricing = costProfile != null,
            isFreeChannel = isFree,
        )
    }

    suspend fun loadSnapshot(
        context: Context,
        range: UsageTimeRange,
        nowMillis: Long = System.currentTimeMillis(),
        customRangeMillis: Pair<Long, Long>? = null,
    ): UsageDashboardSnapshot = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val database = EtaDatabase.get(appContext)
        val dao = database.conversationDao()
        val rawRows = dao.usageMetricRows()
        val toolRows = runCatching { dao.usageToolCallRows() }.getOrDefault(emptyList())
        val skillRows = runCatching { dao.usageSkillCallRows() }.getOrDefault(emptyList())
        val commandRows = runCatching { dao.usageCommandCallRows() }.getOrDefault(emptyList())
        val categoryCharRows = runCatching { dao.usageCategoryCharRows() }.getOrDefault(emptyList())
        val lastUserMessages = runCatching { dao.usageLastUserMessages() }.getOrDefault(emptyMap())
        val projectsById = database.projectDao().projects().associateBy({ it.id }, { it.name })
        ProviderRepository.ensureBuiltInsMerged()
        val modelsByLocalId = linkedMapOf<String, Model>()
        ProviderRepository.allProviders().forEach { provider ->
            provider.models.forEach { model ->
                modelsByLocalId[model.id] = model
            }
        }
        val pricingIndex = buildPricingIndex(appContext)

        val (minUpdatedAt, maxUpdatedAt) = if (customRangeMillis != null) {
            customRangeMillis.first to customRangeMillis.second
        } else {
            val start = when (range) {
                UsageTimeRange.ALL -> 0L
                UsageTimeRange.LAST_30_DAYS -> startOfDayOffsetMillis(nowMillis, -29)
                UsageTimeRange.LAST_7_DAYS -> startOfDayOffsetMillis(nowMillis, -6)
                UsageTimeRange.TODAY -> startOfDayMillis(nowMillis)
            }
            start to Long.MAX_VALUE
        }

        aggregate(
            rows = rawRows.filter { it.updatedAt in minUpdatedAt..maxUpdatedAt },
            modelsByLocalId = modelsByLocalId,
            projectsById = projectsById,
            pricingIndex = pricingIndex,
            range = range,
            nowMillis = nowMillis,
            allRowsForHeatmap = rawRows,
            allRowsForAnalytics = rawRows,
            toolRows = toolRows.filter { it.updatedAt in minUpdatedAt..maxUpdatedAt },
            skillRows = skillRows.filter { it.updatedAt in minUpdatedAt..maxUpdatedAt },
            commandCallRows = commandRows.filter { it.updatedAt in minUpdatedAt..maxUpdatedAt },
            categoryCharRows = categoryCharRows,
            lastUserMessages = lastUserMessages,
        )
    }

    internal fun aggregate(
        rows: List<ConversationUsageRow>,
        modelsByLocalId: Map<String, Model>,
        projectsById: Map<String, String>,
        pricingIndex: Map<String, ModelCostProfile>,
        range: UsageTimeRange = UsageTimeRange.ALL,
        nowMillis: Long = System.currentTimeMillis(),
        allRowsForHeatmap: List<ConversationUsageRow> = rows,
        allRowsForAnalytics: List<ConversationUsageRow> = rows,
        toolRows: List<ConversationToolCallRow> = emptyList(),
        skillRows: List<ConversationSkillCallRow> = emptyList(),
        lastUserMessages: Map<String, String> = emptyMap(),
        commandCallRows: List<ConversationCommandCallRow> = emptyList(),
        categoryCharRows: List<ConversationCategoryCharRow> = emptyList(),
    ): UsageDashboardSnapshot {
        var totalUncachedInput = 0L
        var totalCachedRead = 0L
        var totalCacheWrite = 0L
        var totalOutput = 0L
        var totalReasoning = 0L
        var totalEstimatedUsd = 0.0
        var totalCacheSavedUsd = 0.0
        var totalDecodeMs = 0L
        var totalDecodeTokens = 0L
        var totalTtftMs = 0L
        var totalToolMs = 0L
        var totalOverheadMs = 0L
        var totalSteps = 0
        val allConversations = linkedSetOf<String>()

        data class ModelAccum(
            val displayName: String,
            val modelId: String,
            val conversations: MutableSet<String> = linkedSetOf(),
            var turns: Int = 0,
            var input: Long = 0L,
            var cached: Long = 0L,
            var output: Long = 0L,
            var reasoning: Long = 0L,
            var usd: Double = 0.0,
            var isFree: Boolean = false,
            var hasPricing: Boolean = false,
            var costProfile: ModelCostProfile? = null,
        )

        data class ProjectAccum(
            val projectName: String?,
            val conversations: MutableSet<String> = linkedSetOf(),
            var tokens: Long = 0L,
            var usd: Double = 0.0,
        )

        data class ConversationAccum(
            val title: String,
            val projectId: String?,
            val projectName: String?,
            val createdAt: Long,
            var latestUpdatedAt: Long = 0L,
            var primaryModelName: String = "",
            var contextWindowTokens: Int? = null,
            var turns: Int = 0,
            var steps: Int = 0,
            var input: Long = 0L,
            var output: Long = 0L,
            var usd: Double = 0.0,
            var allFree: Boolean = true,
            var anyPriced: Boolean = false,
            var latestSortIndex: Int = -1,
            var latestContextTokens: Int = 0,
            var latestUncached: Long = 0L,
            var latestCached: Long = 0L,
            var latestCacheWrite: Long = 0L,
            var latestOutput: Long = 0L,
        )

        val byModel = linkedMapOf<String, ModelAccum>()
        val byProject = linkedMapOf<String?, ProjectAccum>()
        val byConversation = linkedMapOf<String, ConversationAccum>()

        rows.forEach { row ->
            val uncachedIn = (row.inputTokens ?: 0).coerceAtLeast(0).toLong()
            val cachedIn = (row.cachedTokens ?: 0).coerceAtLeast(0).toLong()
            val cacheWrite = (row.cacheWriteTokens ?: 0).coerceAtLeast(0).toLong()
            val outTokens = (row.outputTokens ?: 0).coerceAtLeast(0).toLong()
            val reasonTokens = (row.reasoningTokens ?: 0).coerceAtLeast(0).toLong()
            val rowTotal = uncachedIn + cachedIn + cacheWrite + outTokens
            val rowSteps = (row.stepCount ?: 1).coerceAtLeast(1)

            totalUncachedInput += uncachedIn
            totalCachedRead += cachedIn
            totalCacheWrite += cacheWrite
            totalOutput += outTokens
            totalReasoning += reasonTokens
            totalSteps += rowSteps
            allConversations.add(row.conversationId)

            val decodeMs = (row.decodeMs ?: 0L).coerceAtLeast(0L)
            val ttftMs = (row.ttftMs ?: 0L).coerceAtLeast(0L)
            val toolMs = (row.toolMs ?: 0L).coerceAtLeast(0L)
            val llmMs = (row.llmMs ?: 0L).coerceAtLeast(0L)
            totalTtftMs += ttftMs
            totalToolMs += toolMs
            if (llmMs > ttftMs + decodeMs) {
                totalOverheadMs += (llmMs - ttftMs - decodeMs)
            }
            val decodeTok = (row.decodeTokens ?: row.outputTokens ?: 0).coerceAtLeast(0).toLong()
            if (decodeMs > 0L && decodeTok > 0L) {
                totalDecodeMs += decodeMs
                totalDecodeTokens += decodeTok
            }

            val resolvedModel = row.modelId?.let { modelsByLocalId[it] }
            val modelIdentifier = resolvedModel?.modelId ?: row.modelId ?: "unknown"
            val modelDisplay = resolvedModel?.displayName ?: row.modelId ?: "默认/未知模型"
            val modelWindow = resolvedModel?.let { it.contextWindowOverride ?: it.contextWindow }
            val isFreeChannel = isFreeChannelModel(modelIdentifier)
            val costProfile = if (isFreeChannel) null else matchCostProfile(modelIdentifier, pricingIndex)
            val rowUsd = if (costProfile != null) {
                estimateUsd(
                    uncachedInput = uncachedIn,
                    cachedRead = cachedIn,
                    cacheWrite = cacheWrite,
                    output = outTokens,
                    cost = costProfile,
                )
            } else {
                0.0
            }
            val rowCacheSavedUsd = if (costProfile != null && cachedIn > 0L) {
                estimateCacheSavingsUsd(cachedRead = cachedIn, cost = costProfile)
            } else {
                0.0
            }
            totalEstimatedUsd += rowUsd
            totalCacheSavedUsd += rowCacheSavedUsd

            val modelKey = modelIdentifier.lowercase(Locale.US)
            val mAcc = byModel.getOrPut(modelKey) {
                ModelAccum(
                    displayName = modelDisplay,
                    modelId = modelIdentifier,
                    isFree = isFreeChannel,
                    hasPricing = isFreeChannel || costProfile != null,
                    costProfile = costProfile,
                )
            }
            mAcc.conversations.add(row.conversationId)
            mAcc.turns += 1
            mAcc.input += (uncachedIn + cachedIn + cacheWrite)
            mAcc.cached += cachedIn
            mAcc.output += outTokens
            mAcc.reasoning += reasonTokens
            mAcc.usd += rowUsd

            val pId = row.projectId?.takeIf { it in projectsById }
            val pName = pId?.let { projectsById[it] }
            val pAcc = byProject.getOrPut(pId) {
                ProjectAccum(projectName = pName)
            }
            pAcc.conversations.add(row.conversationId)
            pAcc.tokens += rowTotal
            pAcc.usd += rowUsd

            val cAcc = byConversation.getOrPut(row.conversationId) {
                ConversationAccum(
                    title = row.conversationTitle.ifBlank { "未命名对话" },
                    projectId = pId,
                    projectName = pName,
                    createdAt = row.createdAt,
                    latestUpdatedAt = row.updatedAt,
                    primaryModelName = modelDisplay,
                    contextWindowTokens = modelWindow,
                )
            }
            cAcc.turns += 1
            cAcc.steps += rowSteps
            cAcc.input += (uncachedIn + cachedIn + cacheWrite)
            cAcc.output += outTokens
            cAcc.usd += rowUsd
            if (!isFreeChannel) cAcc.allFree = false
            if (isFreeChannel || costProfile != null) cAcc.anyPriced = true
            if (row.updatedAt >= cAcc.latestUpdatedAt) {
                cAcc.latestUpdatedAt = row.updatedAt
                cAcc.primaryModelName = modelDisplay
                if (modelWindow != null) cAcc.contextWindowTokens = modelWindow
            }
            val rowContext = (row.contextTokens ?: 0).coerceAtLeast((uncachedIn + cachedIn + cacheWrite).toInt())
            if (row.sortIndex >= cAcc.latestSortIndex) {
                cAcc.latestSortIndex = row.sortIndex
                cAcc.latestContextTokens = rowContext
                cAcc.latestUncached = uncachedIn
                cAcc.latestCached = cachedIn
                cAcc.latestCacheWrite = cacheWrite
                cAcc.latestOutput = outTokens
            }
        }

        // 聚合工具调用与成功率统计
        val toolsByConversation = mutableMapOf<String, MutableSet<String>>()
        data class ToolAccum(
            var calls: Int = 0,
            var success: Int = 0,
            var failed: Int = 0,
            val conversations: MutableSet<String> = linkedSetOf(),
            var latestAt: Long = 0L,
        )
        val byTool = linkedMapOf<String, ToolAccum>()
        var totalToolCalls = 0
        toolRows.forEach { tr ->
            totalToolCalls += tr.callCount
            toolsByConversation.getOrPut(tr.conversationId) { linkedSetOf() }.add(tr.toolName)
            val tAcc = byTool.getOrPut(tr.toolName) { ToolAccum() }
            tAcc.calls += tr.callCount
            tAcc.success += tr.successCount
            tAcc.failed += tr.failedCount
            tAcc.conversations.add(tr.conversationId)
            if (tr.updatedAt > tAcc.latestAt) tAcc.latestAt = tr.updatedAt
        }
        val toolStats = byTool.entries.map { (name, acc) ->
            UsageToolStat(
                toolName = name,
                callCount = acc.calls,
                conversationCount = acc.conversations.size,
                latestUsedAt = acc.latestAt,
                conversationIds = acc.conversations.toSet(),
                successCount = acc.success,
                failedCount = acc.failed,
            )
        }.sortedByDescending { it.callCount }

        // 聚合技能加载统计
        val skillsByConversation = mutableMapOf<String, MutableSet<String>>()
        data class SkillAccum(
            var calls: Int = 0,
            val conversations: MutableSet<String> = linkedSetOf(),
            var latestAt: Long = 0L,
        )
        val bySkill = linkedMapOf<String, SkillAccum>()
        skillRows.forEach { sr ->
            val skillName = extractSkillName(sr.argumentsSummary, sr.toolName)
            skillsByConversation.getOrPut(sr.conversationId) { linkedSetOf() }.add(skillName)
            val sAcc = bySkill.getOrPut(skillName) { SkillAccum() }
            sAcc.calls += 1
            sAcc.conversations.add(sr.conversationId)
            if (sr.updatedAt > sAcc.latestAt) sAcc.latestAt = sr.updatedAt
        }
        val skillStats = bySkill.entries.map { (name, acc) ->
            UsageSkillStat(
                skillName = name,
                callCount = acc.calls,
                conversationCount = acc.conversations.size,
                latestUsedAt = acc.latestAt,
                conversationIds = acc.conversations.toSet(),
            )
        }.sortedByDescending { it.callCount }

        val commandAcc = linkedMapOf<String, MutableList<ConversationCommandCallRow>>()
        commandCallRows.forEach { row ->
            extractCommandProgram(row.toolName, row.argumentsSummary)?.let { commandAcc.getOrPut(it) { mutableListOf() }.add(row) }
        }
        val commandStats = commandAcc.map { (program, calls) ->
            UsageCommandStat(
                program = program,
                count = calls.size,
                successCount = calls.count { it.toolStatus.equals("Success", true) },
                failedCount = calls.count { !it.toolStatus.isNullOrBlank() && !it.toolStatus.equals("Success", true) && !it.toolStatus.equals("Running", true) },
                lastUsedMillis = calls.maxOf { it.updatedAt },
                conversationIds = calls.map { it.conversationId }.toSet(),
            )
        }.sortedWith(compareByDescending<UsageCommandStat> { it.count }.thenBy { it.program })
        val commandsByConversation = commandCallRows.groupBy { it.conversationId }.mapValues { (_, calls) -> calls.mapNotNull { extractCommandProgram(it.toolName, it.argumentsSummary) }.toSet() }

        val totalTokens = totalUncachedInput + totalCachedRead + totalCacheWrite + totalOutput
        val totalInputAll = totalUncachedInput + totalCachedRead + totalCacheWrite
        val cacheHitRatio = if (totalInputAll > 0L && totalCachedRead > 0L) {
            totalCachedRead.toDouble() / totalInputAll.toDouble()
        } else {
            null
        }
        val avgTps = if (totalDecodeMs > 0L && totalDecodeTokens > 0L) {
            totalDecodeTokens.toDouble() / (totalDecodeMs.toDouble() / 1_000.0)
        } else {
            null
        }

        val totalActiveMs = totalTtftMs + totalDecodeMs + totalToolMs + totalOverheadMs
        val timingSummary = if (totalActiveMs > 0L || rows.isNotEmpty()) {
            val reasoningMs = if (totalOutput > 0L) (totalDecodeMs * totalReasoning / totalOutput).coerceIn(0L, totalDecodeMs) else 0L
            val answerMs = (totalDecodeMs - reasoningMs).coerceAtLeast(0L)
            val toolArgsMs = (totalOverheadMs / 2L).coerceAtLeast(0L)
            UsageTimingSummary(
                ttftMs = totalTtftMs,
                decodeMs = totalDecodeMs,
                toolMs = totalToolMs,
                overheadMs = totalOverheadMs,
                totalActiveMs = totalActiveMs,
                modelCalls = rows.size,
                toolCallCount = totalToolCalls,
                averageDecodeTps = avgTps,
                reasoningMs = reasoningMs,
                answerMs = answerMs,
                toolArgsMs = toolArgsMs,
            )
        } else {
            null
        }

        val modelList = byModel.entries.map { (key, acc) ->
            UsageModelBreakdown(
                key = key,
                displayName = acc.displayName,
                modelId = acc.modelId,
                messageCount = acc.turns,
                conversationCount = acc.conversations.size,
                inputTokens = acc.input,
                cachedTokens = acc.cached,
                outputTokens = acc.output,
                reasoningTokens = acc.reasoning,
                totalTokens = acc.input + acc.output,
                estimatedUsd = acc.usd,
                isFreeChannel = acc.isFree,
                hasPricing = acc.hasPricing,
                costProfile = acc.costProfile,
            )
        }.sortedByDescending { it.totalTokens }

        val projectList = byProject.entries.map { (pId, acc) ->
            UsageProjectBreakdown(
                projectId = pId,
                projectName = acc.projectName,
                conversationCount = acc.conversations.size,
                totalTokens = acc.tokens,
                estimatedUsd = acc.usd,
            )
        }.sortedByDescending { it.totalTokens }

        val allConvList = byConversation.entries.map { (convId, acc) ->
            val cleanPreview = lastUserMessages[convId]
                ?.replace('\n', ' ')
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.take(120)
            UsageConversationBreakdown(
                conversationId = convId,
                title = acc.title,
                modelDisplayName = acc.primaryModelName,
                turnCount = acc.turns,
                inputTokens = acc.input,
                outputTokens = acc.output,
                totalTokens = acc.input + acc.output,
                estimatedUsd = acc.usd,
                isFreeChannel = acc.allFree,
                hasPricing = acc.anyPriced,
                projectId = acc.projectId,
                projectName = acc.projectName,
                stepCount = acc.steps,
                updatedAt = acc.latestUpdatedAt,
                createdAt = acc.createdAt,
                latestContextTokens = acc.latestContextTokens,
                contextWindowTokens = acc.contextWindowTokens,
                latestUncachedInput = acc.latestUncached,
                latestCachedRead = acc.latestCached,
                latestCacheWrite = acc.latestCacheWrite,
                latestOutput = acc.latestOutput,
                lastUserPreview = cleanPreview,
                dayKey = formatDayKey(acc.latestUpdatedAt),
                usedTools = toolsByConversation[convId].orEmpty(),
                usedSkills = skillsByConversation[convId].orEmpty(),
                usedCommands = commandsByConversation[convId].orEmpty(),
            )
        }.sortedByDescending { it.totalTokens }

        val topConversations = allConvList.take(8)
        val pricedCount = allConvList.count { it.hasPricing }

        val trendBuckets = buildTrendBuckets(
            rows = rows,
            modelsByLocalId = modelsByLocalId,
            pricingIndex = pricingIndex,
            range = range,
            nowMillis = nowMillis,
        )
        val dailyBuckets = buildDailyBuckets(rows, modelsByLocalId, pricingIndex, nowMillis)
        val weeklyBuckets = aggregateWeeklyBuckets(dailyBuckets)
        val analyticsDailyBuckets = buildDailyBuckets(allRowsForAnalytics, modelsByLocalId, pricingIndex, nowMillis)
        val monthCalendar = Calendar.getInstance().apply { timeInMillis = nowMillis }
        val monthYear = monthCalendar.get(Calendar.YEAR)
        val monthNumber = monthCalendar.get(Calendar.MONTH)
        val daysInMonth = monthCalendar.getActualMaximum(Calendar.DAY_OF_MONTH)
        val dayOfMonth = monthCalendar.get(Calendar.DAY_OF_MONTH)
        val monthSpentUsd = analyticsDailyBuckets
            .filter { bucket ->
                val bucketDate = parseDayKey(bucket.detailLabel)
                bucketDate?.let { it.get(Calendar.YEAR) == monthYear && it.get(Calendar.MONTH) == monthNumber } == true
            }
            .sumOf { it.estimatedUsd }
        val monthElapsedRatio = (dayOfMonth.toFloat() / daysInMonth.toFloat()).coerceIn(0f, 1f)
        val projectedMonthUsd = if (dayOfMonth > 0) monthSpentUsd / dayOfMonth * daysInMonth else 0.0
        val deltaRangeDays = when (range) {
            UsageTimeRange.TODAY -> 1
            UsageTimeRange.LAST_7_DAYS -> 7
            UsageTimeRange.LAST_30_DAYS -> 30
            UsageTimeRange.ALL -> null
        }
        val (tokenDeltaPercent, costDeltaPercent) = deltaRangeDays?.let { days ->
            val currentStart = startOfDayOffsetMillis(nowMillis, -(days - 1))
            val previousStart = startOfDayOffsetMillis(nowMillis, -(days * 2 - 1))
            val previousEnd = currentStart - 1L
            val currentRows = allRowsForAnalytics.filter { it.updatedAt >= currentStart }
            val previousRows = allRowsForAnalytics.filter { it.updatedAt in previousStart..previousEnd }
            val currentStats = usageTotals(currentRows, modelsByLocalId, pricingIndex)
            val previousStats = usageTotals(previousRows, modelsByLocalId, pricingIndex)
            val tokenDelta = previousStats.first.takeIf { it > 0L }?.let {
                (currentStats.first - it).toFloat() * 100f / it.toFloat()
            }
            val costDelta = previousStats.second.takeIf { it > 0.0 }?.let {
                (currentStats.second - it) * 100.0 / it
            }?.toFloat()
            tokenDelta to costDelta
        } ?: (null to null)
        val peak = dailyBuckets.maxByOrNull { it.totalTokens }
        val burnRate = computeBurnRate(allRowsForAnalytics, modelsByLocalId, pricingIndex, nowMillis)
        val tokenComposition8 = buildTokenComposition8(totalTokens, totalInputAll, totalOutput, totalReasoning, categoryCharRows, skillStats, toolStats)
        val last7DaysBuckets = if (range == UsageTimeRange.LAST_7_DAYS) {
            trendBuckets
        } else {
            buildTrendBuckets(
                rows = allRowsForHeatmap.filter { it.updatedAt >= startOfDayOffsetMillis(nowMillis, -6) },
                modelsByLocalId = modelsByLocalId,
                pricingIndex = pricingIndex,
                range = UsageTimeRange.LAST_7_DAYS,
                nowMillis = nowMillis,
            )
        }

        val (heatmapCells, activeDays, currentStreak) = buildHeatmap(
            rows = allRowsForHeatmap,
            nowMillis = nowMillis,
        )

        return UsageDashboardSnapshot(
            totalTokens = totalTokens,
            uncachedInputTokens = totalUncachedInput,
            cachedInputTokens = totalCachedRead,
            cacheWriteTokens = totalCacheWrite,
            outputTokens = totalOutput,
            reasoningTokens = totalReasoning,
            totalEstimatedUsd = totalEstimatedUsd,
            totalCacheSavedUsd = totalCacheSavedUsd,
            averageDecodeTps = avgTps,
            cacheHitRatio = cacheHitRatio,
            activeConversations = allConversations.size,
            assistantTurns = rows.size,
            modelBreakdowns = modelList,
            projectBreakdowns = projectList,
            trendBuckets = trendBuckets,
            topConversations = topConversations,
            heatmapCells = heatmapCells,
            activeDays84 = activeDays,
            currentStreakDays = currentStreak,
            totalSteps = totalSteps,
            pricedConversationCount = pricedCount,
            timingSummary = timingSummary,
            toolStats = toolStats,
            skillStats = skillStats,
            last7DaysBuckets = last7DaysBuckets,
            allConversations = allConvList,
            dailyBuckets = dailyBuckets,
            weeklyBuckets = weeklyBuckets,
            recommendedGranularity = if (dailyBuckets.size > 31) UsageChartGranularity.WEEKLY else UsageChartGranularity.DAILY,
            monthSpentUsd = monthSpentUsd,
            projectedMonthUsd = projectedMonthUsd,
            monthElapsedRatio = monthElapsedRatio,
            tokenDeltaPercent = tokenDeltaPercent,
            costDeltaPercent = costDeltaPercent,
            peakDailyTokens = peak?.totalTokens ?: 0L,
            peakDayLabel = peak?.label.orEmpty(),
            commandStats = commandStats,
            tokenComposition8 = tokenComposition8,
            burnRate = burnRate,
        )
    }

    private fun usageTotals(
        rows: List<ConversationUsageRow>,
        modelsByLocalId: Map<String, Model>,
        pricingIndex: Map<String, ModelCostProfile>,
    ): Pair<Long, Double> {
        var tokens = 0L
        var usd = 0.0
        rows.forEach { row ->
            val uncached = (row.inputTokens ?: 0).coerceAtLeast(0).toLong()
            val cached = (row.cachedTokens ?: 0).coerceAtLeast(0).toLong()
            val writes = (row.cacheWriteTokens ?: 0).coerceAtLeast(0).toLong()
            val output = (row.outputTokens ?: 0).coerceAtLeast(0).toLong()
            tokens += uncached + cached + writes + output
            val modelId = row.modelId?.let { modelsByLocalId[it]?.modelId ?: it } ?: "unknown"
            val cost = if (isFreeChannelModel(modelId)) null else matchCostProfile(modelId, pricingIndex)
            if (cost != null) usd += estimateUsd(uncached, cached, writes, output, cost)
        }
        return tokens to usd
    }

    private fun parseDayKey(value: String): Calendar? = java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US)
        .parse(value)?.let { date -> Calendar.getInstance().apply { time = date } }

    fun loadMonthlyBudgetUsd(context: Context): Double = context.applicationContext
        .getSharedPreferences("eta_usage_budget", Context.MODE_PRIVATE)
        .getFloat("monthly_budget_usd", 0f).toDouble()

    fun saveMonthlyBudgetUsd(context: Context, budgetUsd: Double) {
        context.applicationContext.getSharedPreferences("eta_usage_budget", Context.MODE_PRIVATE)
            .edit().putFloat("monthly_budget_usd", budgetUsd.coerceAtLeast(0.0).toFloat()).apply()
    }

    /**
     * 按 dsh-context 规范生成 8 周（周日至周六）对齐的热力图矩阵。
     * 每列 7 天，周一/三/五对齐，未来日期保留占位标记。
     */
    private fun buildHeatmap(
        rows: List<ConversationUsageRow>,
        nowMillis: Long,
        weeks: Int = 8,
    ): Triple<List<UsageHeatmapCell>, Int, Int> {
        val cal = Calendar.getInstance()
        val totalsByKey = mutableMapOf<String, Triple<Long, Long, MutableSet<String>>>()
        rows.forEach { row ->
            val key = formatDayKey(row.updatedAt, cal)
            val inTok = ((row.inputTokens ?: 0) + (row.cachedTokens ?: 0) + (row.cacheWriteTokens ?: 0)).coerceAtLeast(0).toLong()
            val outTok = (row.outputTokens ?: 0).coerceAtLeast(0).toLong()
            val entry = totalsByKey.getOrPut(key) { Triple(0L, 0L, linkedSetOf()) }
            entry.third.add(row.conversationId)
            totalsByKey[key] = Triple(entry.first + inTok, entry.second + outTok, entry.third)
        }

        cal.timeInMillis = startOfDayMillis(nowMillis)
        val todayMillis = cal.timeInMillis
        val todayKey = formatDayKey(todayMillis, cal)
        val dayOfWeek = cal.get(Calendar.DAY_OF_WEEK) // 1=Sunday .. 7=Saturday
        val offsetToSunday = -(dayOfWeek - Calendar.SUNDAY)
        cal.add(Calendar.DAY_OF_YEAR, offsetToSunday - 7 * (weeks - 1))
        val gridStartMillis = cal.timeInMillis

        data class RawGridDay(
            val dayKey: String,
            val shortLabel: String,
            val monthTag: String?,
            val inTokens: Long,
            val outTokens: Long,
            val sessionCount: Int,
            val isToday: Boolean,
            val isFuture: Boolean,
        )

        val gridDays = ArrayList<RawGridDay>(weeks * 7)
        for (w in 0 until weeks) {
            cal.timeInMillis = gridStartMillis
            cal.add(Calendar.DAY_OF_YEAR, w * 7)
            val firstDayMonth = cal.get(Calendar.MONTH) + 1
            val firstDayOfMonthNum = cal.get(Calendar.DAY_OF_MONTH)
            cal.add(Calendar.DAY_OF_YEAR, 6)
            val lastDayMonth = cal.get(Calendar.MONTH) + 1
            val showMonthTag = w == 0 || firstDayMonth != lastDayMonth || firstDayOfMonthNum == 1

            for (d in 0 until 7) {
                cal.timeInMillis = gridStartMillis
                cal.add(Calendar.DAY_OF_YEAR, w * 7 + d)
                val dayMillis = cal.timeInMillis
                val key = formatDayKey(dayMillis, cal)
                val shortLabel = String.format(Locale.US, "%02d/%02d", cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH))
                val isFuture = dayMillis > todayMillis
                val stats = if (isFuture) null else totalsByKey[key]
                gridDays.add(
                    RawGridDay(
                        dayKey = key,
                        shortLabel = shortLabel,
                        monthTag = if (d == 0 && showMonthTag) "${lastDayMonth}月" else null,
                        inTokens = stats?.first ?: 0L,
                        outTokens = stats?.second ?: 0L,
                        sessionCount = stats?.third?.size ?: 0,
                        isToday = key == todayKey,
                        isFuture = isFuture,
                    ),
                )
            }
        }

        val maxDayTokens = gridDays.filter { !it.isFuture }.maxOfOrNull { it.inTokens + it.outTokens }?.coerceAtLeast(1L) ?: 1L
        val cells = gridDays.map { d ->
            val total = d.inTokens + d.outTokens
            val level = when {
                d.isFuture || total <= 0L -> 0
                total * 4L >= maxDayTokens * 3L -> 4
                total * 2L >= maxDayTokens -> 3
                total * 4L >= maxDayTokens -> 2
                else -> 1
            }
            UsageHeatmapCell(
                dateLabel = if (d.isToday) "${d.shortLabel} (今日)" else d.shortLabel,
                totalTokens = total,
                inputTokens = d.inTokens,
                outputTokens = d.outTokens,
                level = level,
                isToday = d.isToday,
                dayKey = d.dayKey,
                sessionCount = d.sessionCount,
                monthTag = d.monthTag,
                isFuture = d.isFuture,
            )
        }

        val activeDays = cells.count { !it.isFuture && it.totalTokens > 0L }
        var streak = 0
        val nonFuture = cells.filter { !it.isFuture }
        for (idx in nonFuture.indices.reversed()) {
            if (nonFuture[idx].totalTokens > 0L) {
                streak += 1
            } else if (idx < nonFuture.lastIndex) {
                break
            }
        }
        return Triple(cells, activeDays, streak)
    }

    /** 向后兼容的全量导出：等价于不传会话明细与筛选标签。 */
    internal fun formatUsageReportCsv(snapshot: TokenUsageAnalyticsSnapshot, currency: UsageCurrency): String =
        formatUsageReportCsv(snapshot, currency, conversations = emptyList(), filterLabel = null)

    /**
     * 跟随筛选的 CSV 账单。
     *
     * 传入 [conversations] 时按筛选后的会话重算汇总与模型分布，并追加逐会话明细行；
     * [filterLabel] 非空时在首行标注筛选条件，保证导出与面板所见一致。
     * 不传 [conversations] 时保持原有全量输出（模型分布 + 日期趋势）。
     */
    internal fun formatUsageReportCsv(
        snapshot: TokenUsageAnalyticsSnapshot,
        currency: UsageCurrency,
        conversations: List<UsageConversationBreakdown>,
        filterLabel: String? = null,
    ): String = buildString {
        val rate = if (currency == UsageCurrency.CNY) USD_TO_CNY_RATE else 1.0
        val currencyName = currency.name
        fun money(value: Double) = String.format(Locale.US, "%.4f", value * rate)
        appendLine("Type,Name,Date,Turns,InputTokens,OutputTokens,CachedTokens,TotalTokens,EstimatedCost($currencyName),PricingStatus")
        // 既无会话明细也无筛选标签 => 保持旧的全量导出；带筛选标签时即使 0 个会话也输出空账单。
        if (conversations.isEmpty() && filterLabel == null) {
            snapshot.modelBreakdowns.forEach { m ->
                val status = when { m.isFreeChannel -> "免费通道"; m.hasPricing -> "已计价"; else -> "未计价" }
                appendLine(csvRow(listOf("模型", m.displayName, "", m.messageCount, m.inputTokens, m.outputTokens, m.cachedTokens, m.totalTokens, money(m.estimatedUsd), status)))
            }
            snapshot.dailyBuckets.forEach { b ->
                appendLine(csvRow(listOf("日期趋势", b.detailLabel, b.label, "", b.inputTokens, b.outputTokens, "", b.totalTokens, money(b.estimatedUsd), "")))
            }
            return@buildString
        }

        val totals = aggregateReportTotals(conversations)
        if (!filterLabel.isNullOrBlank()) {
            appendLine(csvRow(listOf("筛选范围", filterLabel, "", conversations.size, "", "", "", "", "", "")))
        }
        appendLine(
            csvRow(
                listOf(
                    "筛选汇总",
                    filterLabel ?: "当前筛选",
                    "",
                    totals.turns,
                    totals.inputTokens,
                    totals.outputTokens,
                    "",
                    totals.totalTokens,
                    money(totals.estimatedUsd),
                    "",
                ),
            ),
        )
        conversations.groupBy { it.modelDisplayName.ifBlank { "默认/未知模型" } }.forEach { (modelName, group) ->
            val modelTotals = aggregateReportTotals(group)
            val status = when {
                group.all { it.isFreeChannel } -> "免费通道"
                group.any { it.hasPricing } -> "已计价"
                else -> "未计价"
            }
            appendLine(
                csvRow(
                    listOf(
                        "模型",
                        modelName,
                        "",
                        modelTotals.turns,
                        modelTotals.inputTokens,
                        modelTotals.outputTokens,
                        "",
                        modelTotals.totalTokens,
                        money(modelTotals.estimatedUsd),
                        status,
                    ),
                ),
            )
        }
        conversations.forEach { c ->
            val status = when { c.isFreeChannel -> "免费通道"; c.hasPricing -> "已计价"; else -> "未计价" }
            val date = c.dayKey.ifBlank { formatDayKey(c.updatedAt) }
            appendLine(csvRow(listOf("会话", c.title, date, c.turnCount, c.inputTokens, c.outputTokens, "", c.totalTokens, money(c.estimatedUsd), status)))
        }
    }

    /** 向后兼容的 Markdown 导出：等价于不传会话明细与筛选标签。 */
    internal fun formatUsageReportMarkdown(snapshot: TokenUsageAnalyticsSnapshot, currency: UsageCurrency, rangeLabel: String): String =
        formatUsageReportMarkdown(snapshot, currency, rangeLabel, conversations = emptyList(), filterLabel = null)

    /**
     * 跟随筛选的 Markdown 账单：传入 [conversations] 时 KPI、模型分布与会话明细全部按筛选结果重算，
     * [filterLabel] 非空时在「范围」下额外标注筛选条件。
     */
    internal fun formatUsageReportMarkdown(
        snapshot: TokenUsageAnalyticsSnapshot,
        currency: UsageCurrency,
        rangeLabel: String,
        conversations: List<UsageConversationBreakdown>,
        filterLabel: String? = null,
    ): String = buildString {
        val symbol = if (currency == UsageCurrency.CNY) "¥" else "$"
        val rate = if (currency == UsageCurrency.CNY) USD_TO_CNY_RATE else 1.0
        fun money(value: Double) = String.format(Locale.US, "%.4f", value * rate)
        appendLine("# Eta Token 用量账单")
        appendLine("范围：$rangeLabel")
        if (conversations.isEmpty() && filterLabel == null) {
            appendLine()
            appendLine("## 总览 KPI")
            appendLine("- 总 Token：${snapshot.totalTokens}")
            appendLine("- 输入 Token：${snapshot.uncachedInputTokens + snapshot.cachedInputTokens + snapshot.cacheWriteTokens}")
            appendLine("- 输出 Token：${snapshot.outputTokens}")
            appendLine("- 估算费用：$symbol${money(snapshot.totalEstimatedUsd)}")
            appendLine("- 会话数 / 轮次：${snapshot.activeConversations} / ${snapshot.assistantTurns}")
            appendLine()
            appendLine("## 模型分布")
            appendLine("| 模型 | 轮次 | 输入 Token | 输出 Token | 总 Token | 估算费用 |")
            appendLine("|---|---:|---:|---:|---:|---:|")
            snapshot.modelBreakdowns.forEach { m ->
                appendLine("| ${m.displayName.replace("|", "\\|")} | ${m.messageCount} | ${m.inputTokens} | ${m.outputTokens} | ${m.totalTokens} | $symbol${money(m.estimatedUsd)} |")
            }
            appendLine()
            appendLine("## 近期趋势")
            snapshot.dailyBuckets.takeLast(14).forEach { b -> appendLine("- ${b.detailLabel}：${b.totalTokens} Token，$symbol${money(b.estimatedUsd)}") }
            appendLine()
            appendLine("## Top 会话")
            snapshot.topConversations.forEachIndexed { index, c -> appendLine("${index + 1}. ${c.title.replace("|", "\\|")} — ${c.totalTokens} Token") }
            return@buildString
        }

        val totals = aggregateReportTotals(conversations)
        if (!filterLabel.isNullOrBlank()) appendLine("筛选：$filterLabel（${conversations.size} 个会话）")
        appendLine()
        appendLine("## 总览 KPI")
        appendLine("- 总 Token：${totals.totalTokens}")
        appendLine("- 输入 Token：${totals.inputTokens}")
        appendLine("- 输出 Token：${totals.outputTokens}")
        appendLine("- 估算费用：$symbol${money(totals.estimatedUsd)}")
        appendLine("- 会话数 / 轮次：${conversations.size} / ${totals.turns}")
        appendLine()
        appendLine("## 模型分布")
        appendLine("| 模型 | 轮次 | 输入 Token | 输出 Token | 总 Token | 估算费用 |")
        appendLine("|---|---:|---:|---:|---:|---:|")
        conversations.groupBy { it.modelDisplayName.ifBlank { "默认/未知模型" } }.forEach { (modelName, group) ->
            val modelTotals = aggregateReportTotals(group)
            appendLine("| ${modelName.replace("|", "\\|")} | ${modelTotals.turns} | ${modelTotals.inputTokens} | ${modelTotals.outputTokens} | ${modelTotals.totalTokens} | $symbol${money(modelTotals.estimatedUsd)} |")
        }
        appendLine()
        appendLine("## 会话明细")
        appendLine("| 会话 | 模型 | 日期 | 轮次 | 总 Token | 估算费用 |")
        appendLine("|---|---|---|---:|---:|---:|")
        conversations.forEach { c ->
            val date = c.dayKey.ifBlank { formatDayKey(c.updatedAt) }
            appendLine(
                "| ${c.title.replace("|", "\\|")} | ${c.modelDisplayName.replace("|", "\\|")} | $date | ${c.turnCount} | ${c.totalTokens} | $symbol${money(c.estimatedUsd)} |",
            )
        }
    }

    /** 会话明细的纯数据汇总（跟随筛选导出时用于重算 KPI 与模型分布）。 */
    private data class UsageReportTotals(
        val turns: Int,
        val inputTokens: Long,
        val outputTokens: Long,
        val totalTokens: Long,
        val estimatedUsd: Double,
    )

    private fun aggregateReportTotals(conversations: List<UsageConversationBreakdown>): UsageReportTotals =
        UsageReportTotals(
            turns = conversations.sumOf { it.turnCount },
            inputTokens = conversations.sumOf { it.inputTokens },
            outputTokens = conversations.sumOf { it.outputTokens },
            totalTokens = conversations.sumOf { it.totalTokens },
            estimatedUsd = conversations.sumOf { it.estimatedUsd },
        )

    private fun csvRow(values: List<Any?>): String = values.joinToString(",") { value ->
        val text = value?.toString().orEmpty()
        if (text.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"${text.replace("\"", "\"\"")}\"" else text
    }

    internal fun buildCsvReport(snapshot: UsageDashboardSnapshot, useCny: Boolean): String = buildString {
        val currency = if (useCny) "CNY" else "USD"
        val rate = if (useCny) USD_TO_CNY_RATE else 1.0
        appendLine("Type,Name,Turns,InputTokens,OutputTokens,CachedTokens,TotalTokens,EstimatedCost($currency),PricingStatus")
        snapshot.modelBreakdowns.forEach { m ->
            val status = when {
                m.isFreeChannel -> "Free"
                m.hasPricing -> "Priced"
                else -> "Unpriced"
            }
            val cost = String.format(Locale.US, "%.4f", m.estimatedUsd * rate)
            appendLine("Model,\"${m.displayName.replace("\"", "\"\"")}\",${m.messageCount},${m.inputTokens},${m.outputTokens},${m.cachedTokens},${m.totalTokens},$cost,$status")
        }
        snapshot.allConversations.forEach { c ->
            val status = when {
                c.isFreeChannel -> "Free"
                c.hasPricing -> "Priced"
                else -> "Unpriced"
            }
            val cost = String.format(Locale.US, "%.4f", c.estimatedUsd * rate)
            appendLine("Conversation,\"${c.title.replace("\"", "\"\"")}\",${c.turnCount},${c.inputTokens},${c.outputTokens},0,${c.totalTokens},$cost,$status")
        }
    }

    internal fun buildMarkdownReport(snapshot: UsageDashboardSnapshot, useCny: Boolean): String = buildString {
        val symbol = if (useCny) "¥" else "$"
        val rate = if (useCny) USD_TO_CNY_RATE else 1.0
        appendLine("# Eta iOS 上下文与 Token 洞察报告")
        appendLine("- 会话与轮次：${snapshot.activeConversations} 个会话 · ${snapshot.assistantTurns} 轮 (${snapshot.totalSteps} 步)")
        appendLine("- 总 Token：${snapshot.totalTokens}（未命中 ${snapshot.uncachedInputTokens} / 缓存读取 ${snapshot.cachedInputTokens} / 输出 ${snapshot.outputTokens}）")
        appendLine("- 参考估算费用：${symbol}${String.format(Locale.US, "%.4f", snapshot.totalEstimatedUsd * rate)}")
        if (snapshot.totalCacheSavedUsd > 0.0) {
            appendLine("- 缓存复用节省：${symbol}${String.format(Locale.US, "%.4f", snapshot.totalCacheSavedUsd * rate)}")
        }
        appendLine("- 近期活跃：${snapshot.activeDays84} 天（当前连续 ${snapshot.currentStreakDays} 天）")
        appendLine()
        appendLine("## 按模型分布")
        snapshot.modelBreakdowns.forEach { m ->
            val tag = when {
                m.isFreeChannel -> "免费通道"
                m.hasPricing -> "$symbol${String.format(Locale.US, "%.4f", m.estimatedUsd * rate)}"
                else -> "未收录单价"
            }
            appendLine("- **${m.displayName}**：${m.totalTokens} tok（$tag，${m.messageCount} 轮）")
        }
    }

    private fun buildDailyBuckets(
        rows: List<ConversationUsageRow>,
        modelsByLocalId: Map<String, Model>,
        pricingIndex: Map<String, ModelCostProfile>,
        nowMillis: Long,
    ): List<UsageDailyBucket> {
        if (rows.isEmpty()) return emptyList()
        val cal = Calendar.getInstance()
        val grouped = rows.groupBy { formatDayKey(it.updatedAt, cal) }
        return grouped.entries.sortedBy { it.key }.map { (key, dayRows) ->
            cal.timeInMillis = dayRows.maxOf { it.updatedAt }
            var input = 0L; var output = 0L; var usd = 0.0
            dayRows.forEach { row ->
                val cached = (row.cachedTokens ?: 0).coerceAtLeast(0).toLong()
                val cacheWrite = (row.cacheWriteTokens ?: 0).coerceAtLeast(0).toLong()
                val i = ((row.inputTokens ?: 0).coerceAtLeast(0).toLong() + cached + cacheWrite)
                val o = (row.outputTokens ?: 0).coerceAtLeast(0).toLong()
                val modelId = row.modelId?.let { modelsByLocalId[it]?.modelId } ?: row.modelId ?: "unknown"
                val cost = if (isFreeChannelModel(modelId)) null else matchCostProfile(modelId, pricingIndex)
                input += i; output += o
                if (cost != null) usd += estimateUsd(i - cached - cacheWrite, cached, cacheWrite, o, cost)
            }
            UsageDailyBucket(
                label = String.format(Locale.US, "%02d/%02d", cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH)),
                detailLabel = key,
                inputTokens = input,
                outputTokens = output,
                estimatedUsd = usd,
                isCurrent = key == formatDayKey(nowMillis, cal),
            )
        }
    }

    private fun aggregateWeeklyBuckets(daily: List<UsageDailyBucket>): List<UsageDailyBucket> {
        if (daily.isEmpty()) return emptyList()
        val cal = Calendar.getInstance()
        val grouped = daily.groupBy { bucket ->
            cal.time = java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(bucket.detailLabel) ?: java.util.Date()
            cal.firstDayOfWeek = Calendar.MONDAY
            cal.set(Calendar.DAY_OF_WEEK, Calendar.MONDAY)
            String.format(Locale.US, "%04d-%02d-%02d", cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH))
        }
        return grouped.entries.sortedBy { it.key }.map { (start, items) ->
            cal.time = java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(start)!!
            cal.add(Calendar.DAY_OF_YEAR, 6)
            val end = String.format(Locale.US, "%02d/%02d", cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH))
            UsageDailyBucket(start.substring(5, 7) + "/" + start.substring(8, 10) + "周", "$start~$end", items.sumOf { it.inputTokens }, items.sumOf { it.outputTokens }, items.sumOf { it.totalTokens }, items.sumOf { it.estimatedUsd }, items.any { it.isCurrent })
        }
    }

    internal fun estimateCacheSavingsUsd(
        cachedRead: Long,
        cost: ModelCostProfile,
    ): Double {
        if (cachedRead <= 0L) return 0.0
        val cacheReadUnit = cost.cacheReadPerMillionUsd ?: (cost.inputPerMillionUsd * 0.25)
        val unitSaved = (cost.inputPerMillionUsd - cacheReadUnit).coerceAtLeast(0.0)
        return (cachedRead / 1_000_000.0) * unitSaved
    }

    private fun buildTrendBuckets(
        rows: List<ConversationUsageRow>,
        modelsByLocalId: Map<String, Model>,
        pricingIndex: Map<String, ModelCostProfile>,
        range: UsageTimeRange,
        nowMillis: Long,
    ): List<UsageTrendBucket> {
        data class BucketAcc(
            val label: String,
            val detailLabel: String,
            val isCurrent: Boolean,
            var input: Long = 0L,
            var output: Long = 0L,
            var usd: Double = 0.0,
        )

        fun rowMetrics(row: ConversationUsageRow): Triple<Long, Long, Double> {
            val uncachedIn = (row.inputTokens ?: 0).coerceAtLeast(0).toLong()
            val cachedIn = (row.cachedTokens ?: 0).coerceAtLeast(0).toLong()
            val cacheWrite = (row.cacheWriteTokens ?: 0).coerceAtLeast(0).toLong()
            val outTokens = (row.outputTokens ?: 0).coerceAtLeast(0).toLong()
            val resolvedModel = row.modelId?.let { modelsByLocalId[it] }
            val modelIdentifier = resolvedModel?.modelId ?: row.modelId ?: "unknown"
            val costProfile = if (isFreeChannelModel(modelIdentifier)) null else matchCostProfile(modelIdentifier, pricingIndex)
            val usd = costProfile?.let { estimateUsd(uncachedIn, cachedIn, cacheWrite, outTokens, it) } ?: 0.0
            return Triple(uncachedIn + cachedIn + cacheWrite, outTokens, usd)
        }

        val cal = Calendar.getInstance()
        return when (range) {
            UsageTimeRange.TODAY -> {
                cal.timeInMillis = nowMillis
                val currentSlot = cal.get(Calendar.HOUR_OF_DAY) / 3
                val buckets = Array(8) { slot ->
                    val startH = slot * 3
                    val endH = startH + 3
                    BucketAcc(
                        label = String.format(Locale.US, "%02d", startH),
                        detailLabel = String.format(Locale.US, "%02d:00-%02d:00", startH, endH),
                        isCurrent = slot == currentSlot,
                    )
                }
                val todayStart = startOfDayMillis(nowMillis)
                rows.filter { it.updatedAt >= todayStart }.forEach { row ->
                    cal.timeInMillis = row.updatedAt
                    val slot = (cal.get(Calendar.HOUR_OF_DAY) / 3).coerceIn(0, 7)
                    val (inTok, outTok, usd) = rowMetrics(row)
                    buckets[slot].input += inTok
                    buckets[slot].output += outTok
                    buckets[slot].usd += usd
                }
                buckets.map {
                    UsageTrendBucket(
                        label = it.label,
                        detailLabel = it.detailLabel,
                        inputTokens = it.input,
                        outputTokens = it.output,
                        totalTokens = it.input + it.output,
                        estimatedUsd = it.usd,
                        isCurrent = it.isCurrent,
                    )
                }
            }

            UsageTimeRange.LAST_7_DAYS -> {
                val bucketsByDayKey = linkedMapOf<String, BucketAcc>()
                for (offset in -6..0) {
                    val dayStart = startOfDayOffsetMillis(nowMillis, offset)
                    cal.timeInMillis = dayStart
                    val month = cal.get(Calendar.MONTH) + 1
                    val day = cal.get(Calendar.DAY_OF_MONTH)
                    val key = formatDayKey(dayStart, cal)
                    val shortLabel = String.format(Locale.US, "%02d-%02d", month, day)
                    val detailLabel = if (offset == 0) "$shortLabel (今日)" else shortLabel
                    bucketsByDayKey[key] = BucketAcc(
                        label = shortLabel,
                        detailLabel = detailLabel,
                        isCurrent = offset == 0,
                    )
                }
                rows.forEach { row ->
                    val key = formatDayKey(row.updatedAt, cal)
                    val target = bucketsByDayKey[key] ?: return@forEach
                    val (inTok, outTok, usd) = rowMetrics(row)
                    target.input += inTok
                    target.output += outTok
                    target.usd += usd
                }
                bucketsByDayKey.values.map {
                    UsageTrendBucket(
                        label = it.label,
                        detailLabel = it.detailLabel,
                        inputTokens = it.input,
                        outputTokens = it.output,
                        totalTokens = it.input + it.output,
                        estimatedUsd = it.usd,
                        isCurrent = it.isCurrent,
                    )
                }
            }

            UsageTimeRange.LAST_30_DAYS -> {
                val bucketsByKey = linkedMapOf<String, BucketAcc>()
                for (block in 0 until 6) {
                    val startOff = -29 + block * 5
                    val endOff = (startOff + 4).coerceAtMost(0)
                    cal.timeInMillis = startOfDayOffsetMillis(nowMillis, startOff)
                    val sLabel = String.format(Locale.US, "%02d/%02d", cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH))
                    cal.timeInMillis = startOfDayOffsetMillis(nowMillis, endOff)
                    val eLabel = String.format(Locale.US, "%02d/%02d", cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH))
                    bucketsByKey["b$block"] = BucketAcc(
                        label = sLabel,
                        detailLabel = "$sLabel-$eLabel",
                        isCurrent = block == 5,
                    )
                }
                val start30 = startOfDayOffsetMillis(nowMillis, -29)
                rows.filter { it.updatedAt >= start30 }.forEach { row ->
                    val daysSinceStart = ((startOfDayMillis(row.updatedAt) - start30) / 86_400_000L).toInt().coerceIn(0, 29)
                    val block = (daysSinceStart / 5).coerceIn(0, 5)
                    val target = bucketsByKey["b$block"] ?: return@forEach
                    val (inTok, outTok, usd) = rowMetrics(row)
                    target.input += inTok
                    target.output += outTok
                    target.usd += usd
                }
                bucketsByKey.values.map {
                    UsageTrendBucket(
                        label = it.label,
                        detailLabel = it.detailLabel,
                        inputTokens = it.input,
                        outputTokens = it.output,
                        totalTokens = it.input + it.output,
                        estimatedUsd = it.usd,
                        isCurrent = it.isCurrent,
                    )
                }
            }

            UsageTimeRange.ALL -> {
                val bucketsByMonthKey = linkedMapOf<String, BucketAcc>()
                for (offset in -5..0) {
                    cal.timeInMillis = nowMillis
                    cal.set(Calendar.DAY_OF_MONTH, 1)
                    cal.add(Calendar.MONTH, offset)
                    val year = cal.get(Calendar.YEAR)
                    val month = cal.get(Calendar.MONTH) + 1
                    val key = "$year-$month"
                    bucketsByMonthKey[key] = BucketAcc(
                        label = "${month}月",
                        detailLabel = String.format(Locale.US, "%04d-%02d", year, month),
                        isCurrent = offset == 0,
                    )
                }
                rows.forEach { row ->
                    cal.timeInMillis = row.updatedAt
                    val key = "${cal.get(Calendar.YEAR)}-${cal.get(Calendar.MONTH) + 1}"
                    val target = bucketsByMonthKey[key] ?: return@forEach
                    val (inTok, outTok, usd) = rowMetrics(row)
                    target.input += inTok
                    target.output += outTok
                    target.usd += usd
                }
                bucketsByMonthKey.values.map {
                    UsageTrendBucket(
                        label = it.label,
                        detailLabel = it.detailLabel,
                        inputTokens = it.input,
                        outputTokens = it.output,
                        totalTokens = it.input + it.output,
                        estimatedUsd = it.usd,
                        isCurrent = it.isCurrent,
                    )
                }
            }
        }
    }

    internal fun isFreeChannelModel(modelId: String): Boolean {
        val lower = modelId.trim().lowercase(Locale.US)
        return lower.endsWith("-free") || lower.endsWith(":free")
    }

    internal fun estimateUsd(
        uncachedInput: Long,
        cachedRead: Long,
        cacheWrite: Long,
        output: Long,
        cost: ModelCostProfile,
    ): Double {
        val inCost = (uncachedInput / 1_000_000.0) * cost.inputPerMillionUsd
        val cacheReadUnit = cost.cacheReadPerMillionUsd ?: (cost.inputPerMillionUsd * 0.25)
        val cacheReadCost = (cachedRead / 1_000_000.0) * cacheReadUnit
        val cacheWriteUnit = cost.cacheWritePerMillionUsd ?: cost.inputPerMillionUsd
        val cacheWriteCost = (cacheWrite / 1_000_000.0) * cacheWriteUnit
        val outCost = (output / 1_000_000.0) * cost.outputPerMillionUsd
        return inCost + cacheReadCost + cacheWriteCost + outCost
    }

    internal fun matchCostProfile(
        rawModelId: String,
        pricingIndex: Map<String, ModelCostProfile>,
    ): ModelCostProfile? {
        val lower = rawModelId.trim().lowercase(Locale.US)
        if (lower.isEmpty()) return null
        val normalized = lower
            .substringAfterLast('/')
            .substringBefore(':')
            .substringBefore('@')
            .removeSuffix("-free")
            .removeSuffix("-thinking")
            .removeSuffix("-latest")
            .removeSuffix("-preview")

        pricingIndex[lower]?.let { return it }
        pricingIndex[normalized]?.let { return it }
        val compact = compactKey(normalized)
        pricingIndex[compact]?.let { return it }

        return when {
            compact.startsWith("deepseek") -> ModelCostProfile(0.28, 0.42, 0.028)
            compact.startsWith("gpt5") || compact.startsWith("gpt6") -> ModelCostProfile(1.25, 10.0, 0.125)
            compact.startsWith("gpt4o") -> ModelCostProfile(2.50, 10.0, 1.25)
            compact.startsWith("claudeopus") || compact.contains("opus") -> ModelCostProfile(5.0, 25.0, 0.50)
            compact.startsWith("claudesonnet") || compact.contains("sonnet") || compact.contains("fable") ->
                ModelCostProfile(3.0, 15.0, 0.30)
            compact.startsWith("claudehaiku") -> ModelCostProfile(1.0, 5.0, 0.10)
            compact.startsWith("gemini4") || compact.startsWith("gemini3") || compact.startsWith("gemini25") ->
                if ("flash" in compact) ModelCostProfile(0.30, 2.50, 0.075)
                else ModelCostProfile(1.25, 10.0, 0.31)
            compact.startsWith("qwen") -> ModelCostProfile(0.40, 1.20, 0.10)
            compact.startsWith("glm") -> ModelCostProfile(0.50, 2.00, 0.10)
            compact.startsWith("kimi") -> ModelCostProfile(0.60, 2.50, 0.15)
            compact.startsWith("grok") -> ModelCostProfile(3.0, 15.0, 0.75)
            compact.startsWith("hy4") || compact.startsWith("hunyuan") -> ModelCostProfile(0.30, 1.00, 0.08)
            else -> null
        }
    }

    private suspend fun buildPricingIndex(context: Context): Map<String, ModelCostProfile> {
        val map = linkedMapOf<String, ModelCostProfile>()
        val catalog = runCatching { CommunityCatalogRepository.loadLocal(context) }.getOrNull()
        catalog?.providers?.forEach { provider ->
            provider.models.forEach { model ->
                val cost = model.cost ?: return@forEach
                val exact = model.modelId.lowercase(Locale.US)
                val short = exact.substringAfterLast('/')
                map.putIfAbsent(exact, cost)
                map.putIfAbsent(short, cost)
                map.putIfAbsent(compactKey(short), cost)
            }
        }
        // 用户自定义单价优先级最高，覆盖内置目录与兜底单价
        loadCustomModelPricing(context).forEach { (rawKey, cost) ->
            val exact = rawKey.trim().lowercase(Locale.US)
            if (exact.isNotEmpty()) {
                val short = exact.substringAfterLast('/')
                map[exact] = cost
                map[short] = cost
                map[compactKey(short)] = cost
            }
        }
        return map
    }

    private fun compactKey(value: String): String = buildString(value.length) {
        for (ch in value) {
            if (ch.isLetterOrDigit()) append(ch.lowercaseChar())
        }
    }

    private fun formatDayKey(millis: Long, cal: Calendar = Calendar.getInstance()): String {
        if (millis <= 0L) return ""
        cal.timeInMillis = millis
        return String.format(
            Locale.US,
            "%04d-%02d-%02d",
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH),
        )
    }

    internal fun extractCommandProgram(toolName: String, argumentsSummary: String?): String? {
        val tool = toolName.trim().lowercase(Locale.US)
        val raw = argumentsSummary.orEmpty()
        val commandTool = listOf("shell", "command", "exec", "terminal", "bash", "adb", "run_").any { it in tool }
        val explicitCommand = Regex("(?:\\\"command\\\"|\\\"cmd\\\"|command|cmd)\\s*[:=]\\s*\\\"?([^\\\"\\n]+)", RegexOption.IGNORE_CASE)
            .find(raw)?.groupValues?.getOrNull(1)?.trim()
        val command = explicitCommand ?: if (commandTool) {
            raw.lineSequence().firstOrNull { it.trim().isNotEmpty() }?.trim()
        } else {
            null
        }
        if (command.isNullOrBlank()) return null
        val token = command.orEmpty().trim().trim('`', '"', '\'').split(Regex("\\s+|[|;&]"), limit = 2).firstOrNull().orEmpty()
        val program = token.substringAfterLast('/').substringAfterLast('\\')
        return program.takeIf { it.matches(Regex("[A-Za-z][A-Za-z0-9_.+-]*")) }
    }

    private fun buildTokenComposition8(
        totalTokens: Long,
        inputTokens: Long,
        outputTokens: Long,
        reasoningTokens: Long,
        categoryCharRows: List<ConversationCategoryCharRow>,
        skillStats: List<UsageSkillStat>,
        toolStats: List<UsageToolStat>,
    ): List<UsageTokenCategorySlice> {
        if (totalTokens <= 0L) return emptyList()
        val labels = listOf("系统提示词", "工具定义", "用户消息", "注入上下文", "技能注入", "工具调用", "模型思考", "模型回复")
        val labels8 = listOf("\u7cfb\u7edf\u63d0\u793a\u8bcd", "\u5de5\u5177\u5b9a\u4e49", "\u7528\u6237\u6d88\u606f", "\u6ce8\u5165\u4e0a\u4e0b\u6587", "\u6280\u80fd\u6ce8\u5165", "\u5de5\u5177\u8c03\u7528", "\u6a21\u578b\u601d\u8003", "\u6a21\u578b\u56de\u590d")
        val keys = listOf("system", "tool_schemas", "user", "injected", "skills", "tool_calls", "reasoning", "answers")
        val chars = categoryCharRows.groupBy { it.messageType.lowercase(Locale.US) }.mapValues { it.value.sumOf { row -> row.totalChars } }
        val user = chars["user"] ?: 0L
        val injected = (chars["context"] ?: 0L) + (chars["injected"] ?: 0L)
        val toolCalls = (chars["tool"] ?: 0L) + toolStats.sumOf { it.callCount.toLong() * 24L }
        val skills = skillStats.sumOf { it.callCount.toLong() * 32L }
        val inputRemainder = (inputTokens - user - injected - toolCalls - skills).coerceAtLeast(0L)
        val values = listOf(inputRemainder / 2L, inputRemainder - inputRemainder / 2L, user, injected, skills, toolCalls, reasoningTokens.coerceAtMost(outputTokens), (outputTokens - reasoningTokens).coerceAtLeast(0L))
        val adjusted = values.map { it.coerceAtLeast(0L) }.toMutableList()
        var diff = totalTokens - adjusted.sum()
        if (diff >= 0L) adjusted[0] += diff
        else {
            while (diff < 0L) {
                val index = adjusted.indices.maxByOrNull { adjusted[it] } ?: 0
                val take = minOf(adjusted[index], -diff)
                adjusted[index] -= take
                diff += take
                if (take == 0L) break
            }
        }
        return keys.indices.map { i -> UsageTokenCategorySlice(keys[i], labels8[i], adjusted[i], adjusted[i].toFloat() / totalTokens.toFloat()) }
    }

    private fun extractSkillName(argumentsSummary: String?, fallbackToolName: String): String {
        val raw = argumentsSummary?.trim().orEmpty()
        if (raw.isEmpty()) return fallbackToolName
        val quoted = Regex("""["'](?:name|skill|skill_name|skillName)["']\s*:\s*["']([^"']+)["']""")
            .find(raw)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
        if (!quoted.isNullOrEmpty()) return quoted
        val keyValue = Regex("""(?:name|skill)\s*[:=]\s*([^\s,;]+)""")
            .find(raw)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
        if (!keyValue.isNullOrEmpty()) return keyValue
        return raw.lineSequence().firstOrNull()?.trim()?.take(36)?.ifBlank { fallbackToolName } ?: fallbackToolName
    }

    private fun computeBurnRate(
        rows: List<ConversationUsageRow>,
        modelsByLocalId: Map<String, Model>,
        pricingIndex: Map<String, ModelCostProfile>,
        nowMillis: Long,
    ): UsageBurnRateSummary {
        val window5hStart = nowMillis - 5L * 3_600_000L
        val window1hStart = nowMillis - 3_600_000L
        val rows5h = rows.filter { it.updatedAt in window5hStart..nowMillis }
        if (rows5h.isEmpty()) return UsageBurnRateSummary()
        val rows1h = rows5h.filter { it.updatedAt >= window1hStart }
        val stats5h = usageTotals(rows5h, modelsByLocalId, pricingIndex)
        val stats1h = usageTotals(rows1h, modelsByLocalId, pricingIndex)
        val earliest5h = rows5h.minOf { it.updatedAt }
        val elapsed5hMinutes = (((nowMillis - earliest5h) / 60_000L).coerceIn(1L, 300L)).toDouble()
        val ratePerMin = if (stats1h.first > 0L) {
            val earliest1h = rows1h.minOf { it.updatedAt }
            val elapsed1hMin = (((nowMillis - earliest1h) / 60_000L).coerceIn(5L, 60L)).toDouble()
            (stats1h.first / elapsed1hMin).roundToInt().toLong().coerceAtLeast(1L)
        } else {
            (stats5h.first / elapsed5hMinutes).roundToInt().toLong().coerceAtLeast(1L)
        }
        val usdPerHour = if (stats1h.second > 0.0) {
            stats1h.second / ((((nowMillis - rows1h.minOf { it.updatedAt }) / 3_600_000.0)).coerceIn(1.0 / 12.0, 1.0))
        } else {
            stats5h.second / (elapsed5hMinutes / 60.0)
        }
        val resetMinutes = ((earliest5h + 5L * 3_600_000L - nowMillis) / 60_000L).toInt().coerceAtLeast(0)
        return UsageBurnRateSummary(
            last1hTokens = stats1h.first,
            last1hUsd = stats1h.second,
            last5hTokens = stats5h.first,
            last5hUsd = stats5h.second,
            burnTokensPerMin = ratePerMin,
            burnUsdPerHour = usdPerHour,
            nextResetInMinutes = resetMinutes,
        )
    }

    private fun startOfDayMillis(nowMillis: Long): Long = startOfDayOffsetMillis(nowMillis, 0)

    private fun startOfDayOffsetMillis(nowMillis: Long, dayOffset: Int): Long = Calendar.getInstance().apply {
        timeInMillis = nowMillis
        add(Calendar.DAY_OF_YEAR, dayOffset)
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
}
