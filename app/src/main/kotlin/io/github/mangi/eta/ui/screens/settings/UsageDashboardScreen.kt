package io.github.mangi.eta.ui.screens.settings

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import io.github.mangi.eta.R
import io.github.mangi.eta.data.repository.TokenUsageAnalyticsRepository
import io.github.mangi.eta.data.repository.UsageDashboardSnapshot
import io.github.mangi.eta.data.repository.UsageTimeRange
import io.github.mangi.eta.data.repository.UsageCurrency
import io.github.mangi.eta.ui.components.DshPalette
import io.github.mangi.eta.ui.components.DshCardHeader
import io.github.mangi.eta.ui.components.DshSurfaceCard
import io.github.mangi.eta.ui.components.DshTagBadge
import io.github.mangi.eta.ui.components.DshThemeCustomizerDialog
import io.github.mangi.eta.ui.components.DshThemeEntryButton
import io.github.mangi.eta.ui.components.ScaffoldPage
import java.util.Calendar
import java.util.Locale
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.icon.symbol.DigitalStatistics
import top.yukonga.miuix.kmp.icon.symbol.Document
import top.yukonga.miuix.kmp.icon.symbol.Download
import top.yukonga.miuix.kmp.icon.symbol.Share
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun UsageDashboardScreen(
    context: Context,
    onBack: () -> Unit,
    onOpenConversation: (String) -> Unit = {},
) {
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    var selectedRange by remember { mutableStateOf(UsageTimeRange.ALL) }
    var customDateLabel by remember { mutableStateOf<String?>(null) }
    var customDateMillis by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    var showDatePresets by remember { mutableStateOf(false) }
    var showCalendar by remember { mutableStateOf(false) }
    var calendarMonth by remember { mutableStateOf(Calendar.getInstance().apply { set(Calendar.DAY_OF_MONTH, 1) }) }
    var calendarStart by remember { mutableStateOf<Long?>(null) }
    var calendarEnd by remember { mutableStateOf<Long?>(null) }
    var useCny by remember { mutableStateOf(true) }
    var showExportActions by remember { mutableStateOf(false) }
    var selectedDayKey by remember { mutableStateOf<String?>(null) }
    var selectedTool by remember { mutableStateOf<String?>(null) }
    var selectedCommand by remember { mutableStateOf<String?>(null) }
    var selectedSkill by remember { mutableStateOf<String?>(null) }
    var selectedProjectKey by remember { mutableStateOf<String?>(null) }
    var coverageFilter by remember { mutableStateOf(ConversationCoverageFilter.ALL) }
    var searchQuery by remember { mutableStateOf("") }
    var sortMode by remember { mutableStateOf(ConversationSortMode.RECENT) }
    var snapshot by remember { mutableStateOf<UsageDashboardSnapshot?>(null) }
    var loading by remember { mutableStateOf(true) }
    var monthlyBudgetUsd by remember { mutableStateOf(TokenUsageAnalyticsRepository.loadMonthlyBudgetUsd(context)) }
    var showBudgetDialog by remember { mutableStateOf(false) }
    var quotaWindowTokens by remember { mutableStateOf(TokenUsageAnalyticsRepository.loadQuotaWindowTokens(context)) }
    var showQuotaDialog by remember { mutableStateOf(false) }
    var showThemeCustomizer by remember { mutableStateOf(false) }
    var pricingRevision by remember { mutableIntStateOf(0) }
    // 默认跟随筛选：只要面板存在任一筛选条件，导出即按「仅当前筛选」生成所见即所得账单。
    var exportOnlyFiltered by remember { mutableStateOf(true) }

    LaunchedEffect(selectedRange, customDateMillis, pricingRevision) {
        loading = true
        snapshot = runCatching {
            TokenUsageAnalyticsRepository.loadSnapshot(
                context = context,
                range = selectedRange,
                customRangeMillis = customDateMillis,
            )
        }.getOrNull()
        loading = false
    }

    val current = snapshot
    val nowMillis = remember(current) { System.currentTimeMillis() }

    val filteredConversations = remember(
        current,
        selectedDayKey,
        selectedTool,
        selectedCommand,
        selectedSkill,
        selectedProjectKey,
        coverageFilter,
        searchQuery,
        sortMode,
    ) {
        val list = current?.allConversations.orEmpty()
        val q = searchQuery.trim().lowercase(Locale.US)
        val filtered = list.filter { conv ->
            val matchDay = selectedDayKey == null || conv.dayKey == selectedDayKey
            val matchTool = selectedTool == null || selectedTool in conv.usedTools
            val matchCommand = selectedCommand == null || selectedCommand in conv.usedCommands
            val matchSkill = selectedSkill == null || selectedSkill in conv.usedSkills
            val convProjectKey = conv.projectId ?: "__ungrouped__"
            val matchProject = selectedProjectKey == null || convProjectKey == selectedProjectKey
            val matchCoverage = when (coverageFilter) {
                ConversationCoverageFilter.ALL -> true
                ConversationCoverageFilter.WITH_TOOLS -> conv.usedTools.isNotEmpty()
                ConversationCoverageFilter.HIGH_CONTEXT -> {
                    val win = conv.contextWindowTokens ?: 0
                    win > 0 && conv.latestContextTokens.toFloat() / win.toFloat() >= 0.55f
                }
            }
            val matchQuery = q.isEmpty() ||
                conv.title.lowercase(Locale.US).contains(q) ||
                conv.modelDisplayName.lowercase(Locale.US).contains(q) ||
                (conv.projectName?.lowercase(Locale.US)?.contains(q) == true) ||
                (conv.lastUserPreview?.lowercase(Locale.US)?.contains(q) == true)
            matchDay && matchTool && matchCommand && matchSkill && matchProject && matchCoverage && matchQuery
        }
        when (sortMode) {
            ConversationSortMode.RECENT -> filtered.sortedByDescending { it.updatedAt }
            ConversationSortMode.TOKENS -> filtered.sortedByDescending { it.totalTokens }
            ConversationSortMode.CONTEXT -> filtered.sortedByDescending { it.latestContextTokens }
        }
    }

    // 是否存在真正收窄会话列表的筛选条件（排序与搜索空串不算），决定「仅当前筛选」是否实际生效。
    val hasActiveFilter = selectedDayKey != null ||
        selectedTool != null ||
        selectedCommand != null ||
        selectedSkill != null ||
        selectedProjectKey != null ||
        coverageFilter != ConversationCoverageFilter.ALL ||
        searchQuery.isNotBlank()

    ScaffoldPage(
        title = stringResource(R.string.usage_dashboard_title),
        onBack = onBack,
        actions = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(end = 4.dp),
            ) {
                UsageTopActionPill(
                    text = customDateLabel ?: "区间",
                    active = customDateMillis != null || showDatePresets,
                    onClick = { showCalendar = true; showDatePresets = true },
                )
                DshThemeEntryButton(
                    onClick = { showThemeCustomizer = true },
                    compact = true,
                )
                UsageTopActionPill(
                    text = if (useCny) "¥" else "$",
                    active = true,
                    onClick = { useCny = !useCny },
                )
                // 只有存在筛选条件时才提供「仅筛选 / 全量」口径切换，避免无筛选时出现无意义开关。
                if (hasActiveFilter) {
                    UsageTopActionPill(
                        text = if (exportOnlyFiltered) "仅筛选" else "全量",
                        active = exportOnlyFiltered,
                        onClick = { exportOnlyFiltered = !exportOnlyFiltered },
                    )
                }
                UsageTopActionPill(
                    active = showExportActions,
                    onClick = { showExportActions = !showExportActions },
                ) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.Share),
                        contentDescription = "导出账单",
                        tint = MiuixTheme.colorScheme.primary,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
        },
    ) {
        item(key = "range_controls") {
            DshRangeSelectorBar(
                selectedRange = if (customDateMillis == null) selectedRange else null,
                onSelectRange = {
                    selectedRange = it
                    customDateLabel = null
                    customDateMillis = null
                    selectedDayKey = null
                },
            )
        }

        item(key = "custom_date_presets") {
            AnimatedVisibility(visible = showDatePresets) {
                DshCustomDatePresetStrip(
                    activeLabel = customDateLabel,
                    onPickPreset = { label, bounds ->
                        customDateLabel = label
                        customDateMillis = bounds
                        selectedDayKey = null
                        showDatePresets = false
                    },
                    onClear = {
                        customDateLabel = null
                        customDateMillis = null
                        showDatePresets = false
                    },
                )
            }
        }

        if (current != null) {
            item(key = "budget_pace_hero") {
                DshBudgetPaceHeroCard(
                    snapshot = current,
                    useCny = useCny,
                    budgetUsd = monthlyBudgetUsd,
                    onConfigureBudget = { showBudgetDialog = true },
                )
            }
            item(key = "burn_rate_card") {
                DshBurnRateCard(
                    burnRate = current.burnRate,
                    useCny = useCny,
                    quotaWindowTokens = quotaWindowTokens,
                    onConfigureQuota = { showQuotaDialog = true },
                )
            }
        }

        if (current != null && current.totalTokens > 0L) {
            item(key = "export_bar") {
                AnimatedVisibility(visible = showExportActions) {
                    val currency = if (useCny) UsageCurrency.CNY else UsageCurrency.USD
                    val rangeLabel = customDateLabel ?: "当前区间"
                    // 勾选「仅当前筛选」且确有筛选条件时，导出与面板会话列表完全一致；否则保持全量账单。
                    val useFiltered = exportOnlyFiltered && hasActiveFilter
                    val scopedConversations = if (useFiltered) filteredConversations else emptyList()
                    val filterLabel = if (useFiltered) {
                        buildExportFilterLabel(
                            selectedDayKey = selectedDayKey,
                            selectedTool = selectedTool,
                            selectedCommand = selectedCommand,
                            selectedSkill = selectedSkill,
                            selectedProjectKey = selectedProjectKey,
                            projectName = current.allConversations.firstOrNull { (it.projectId ?: "__ungrouped__") == selectedProjectKey }?.projectName,
                            coverageFilter = coverageFilter,
                            searchQuery = searchQuery,
                        )
                    } else {
                        null
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .padding(bottom = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (hasActiveFilter) {
                                DshTagBadge(
                                    text = if (useFiltered) "仅当前筛选" else "全量账单",
                                    color = if (useFiltered) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    selected = useFiltered,
                                    onClick = { exportOnlyFiltered = !exportOnlyFiltered },
                                )
                            } else {
                                DshTagBadge(
                                    text = "全量账单",
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    selected = false,
                                )
                            }
                            Text(
                                text = if (useFiltered) {
                                    "将导出 ${filteredConversations.size} 个会话"
                                } else {
                                    "将导出全部 ${current.allConversations.size} 个会话"
                                },
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ExportActionChip(
                                label = "复制 Markdown 账单",
                                symbol = MiuixIcons.Symbol.Document,
                                onClick = {
                                    @Suppress("DEPRECATION")
                                    clipboard.setText(
                                        AnnotatedString(
                                            TokenUsageAnalyticsRepository.formatUsageReportMarkdown(
                                                snapshot = current,
                                                currency = currency,
                                                rangeLabel = rangeLabel,
                                                conversations = scopedConversations,
                                                filterLabel = filterLabel,
                                            ),
                                        ),
                                    )
                                    Toast.makeText(context, "已复制 Markdown 账单报告", Toast.LENGTH_SHORT).show()
                                    showExportActions = false
                                },
                                modifier = Modifier.weight(1f),
                            )
                            ExportActionChip(
                                label = "分享 / 保存 CSV 文件",
                                symbol = MiuixIcons.Symbol.Download,
                                onClick = {
                                    @Suppress("DEPRECATION")
                                    val csv = TokenUsageAnalyticsRepository.formatUsageReportCsv(
                                        snapshot = current,
                                        currency = currency,
                                        conversations = scopedConversations,
                                        filterLabel = filterLabel,
                                    )
                                    runCatching {
                                        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                                            type = "text/csv"
                                            putExtra(Intent.EXTRA_TEXT, csv)
                                            putExtra(Intent.EXTRA_TITLE, "Eta Token 账单.csv")
                                        }, "分享 CSV 账单"))
                                    }.onFailure { Toast.makeText(context, "当前没有可用的分享应用", Toast.LENGTH_SHORT).show() }
                                    showExportActions = false
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }

        if (loading && current == null) {
            item(key = "loading") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    InfiniteProgressIndicator()
                }
            }
            return@ScaffoldPage
        }

        if (current == null || current.totalTokens == 0L) {
            item(key = "empty") {
                DshSurfaceCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                    contentPadding = PaddingValues(20.dp),
                ) {
                    DshCardHeader(
                        title = stringResource(R.string.usage_empty_title),
                        symbol = MiuixIcons.Symbol.DigitalStatistics,
                    )
                }
            }
            return@ScaffoldPage
        }

        // 1. 仿 dsh-context 左上角 6 宫格 KPI 矩阵（手机 3x2 紧凑布局）
        item(key = "kpi_grid") {
            DshKpiGrid(snapshot = current, useCny = useCny)
        }

        // 2. 仿 dsh-context「近 7 天用量」左右双 Y 轴成对双柱图（Token 蓝 + 费用绿）
        if (current.last7DaysBuckets.isNotEmpty() || current.trendBuckets.isNotEmpty()) {
            item(key = "dual_axis_usage") {
                DshDualAxisUsageCard(
                    range = selectedRange,
                    buckets = current.trendBuckets,
                    last7Buckets = current.last7DaysBuckets,
                    useCny = useCny,
                    weeklyBuckets = current.weeklyBuckets,
                    recommendedGranularity = current.recommendedGranularity,
                )
            }
        }

        if (showCalendar) {
            item(key = "month_range_dialog") {
                DshMonthRangeDialog(
                    month = calendarMonth,
                    startMillis = calendarStart,
                    endMillis = calendarEnd,
                    onMonthChange = { delta -> calendarMonth = (calendarMonth.clone() as Calendar).apply { add(Calendar.MONTH, delta) } },
                    onSelectDay = { day ->
                        val value = day.timeInMillis
                        if (calendarStart == null || calendarEnd != null) { calendarStart = value; calendarEnd = null }
                        else if (value < calendarStart!!) { calendarEnd = calendarStart; calendarStart = value }
                        else calendarEnd = value
                    },
                    onReset = {
                        calendarStart = null
                        calendarEnd = null
                        customDateMillis = null
                        customDateLabel = null
                    },
                    onDismiss = { showCalendar = false },
                    onApply = {
                        val start = calendarStart
                        val end = calendarEnd
                        if (start != null && end != null) {
                            val endOfDay = Calendar.getInstance().apply { timeInMillis = end; set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59); set(Calendar.MILLISECOND, 999) }.timeInMillis
                            customDateMillis = start to endOfDay
                            customDateLabel = formatCalendarRangeLabel(start, end)
                            selectedDayKey = null
                            showCalendar = false
                            showDatePresets = false
                        }
                    },
                )
            }
        }

        // 3. 仿 dsh-context「Token 统计」多色环形图 + 两列拆解
        item(key = "token_donut") {
            DshTokenStatsCard(snapshot = current)
        }

        // 4. 仿 dsh-context「耗时统计」多色环形图 + 底部活跃分布彩条
        current.timingSummary?.let { timing ->
            if (timing.totalActiveMs > 0L) {
                item(key = "timing_donut") {
                    DshTimingStatsCard(timing = timing)
                }
            }
        }

        // 5. 仿 dsh-context「活跃度」8 周电光蓝矩阵热力图（带会话/Token切换 & 点击日期联动筛选）
        if (current.heatmapCells.isNotEmpty()) {
            item(key = "activity_heatmap") {
                DshHeatmapCard(
                    cells = current.heatmapCells,
                    selectedDayKey = selectedDayKey,
                    onSelectDayKey = { selectedDayKey = it },
                    activeDays = current.activeDays84,
                    streakDays = current.currentStreakDays,
                    peakDailyTokens = current.peakDailyTokens,
                    peakDayLabel = current.peakDayLabel,
                    cacheSavedUsd = current.totalCacheSavedUsd,
                    useCny = useCny,
                )
            }
        }

        // 6. 仿 dsh-context「技能加载」极细彩线排行（点击可按技能筛选会话）
        if (current.skillStats.isNotEmpty()) {
            item(key = "skill_tally") {
                DshSkillTallyCard(
                    skillStats = current.skillStats,
                    selectedSkill = selectedSkill,
                    onSelectSkill = { selectedSkill = it },
                )
            }
        }

        // 7. 仿 dsh-context「工具调用」极细彩线排行（含成功率与点击筛选）
        if (current.toolStats.isNotEmpty()) {
            item(key = "tool_tally") {
                DshToolTallyCard(
                    toolStats = current.toolStats,
                    selectedTool = selectedTool,
                    onSelectTool = { selectedTool = it },
                )
            }
        }

        if (current.commandStats.isNotEmpty()) {
            item(key = "command_tally") {
                DshCommandTallyCard(
                    commandStats = current.commandStats,
                    selectedCommand = selectedCommand,
                    onSelectCommand = { selectedCommand = it },
                )
            }
        }

        // 8. 模型分布（含?单价弹窗）& 项目分布微线卡
        item(key = "model_project_tally") {
            DshModelAndProjectTallyCards(
                models = current.modelBreakdowns,
                projects = current.projectBreakdowns,
                useCny = useCny,
                selectedProjectKey = selectedProjectKey,
                onSelectProjectKey = { selectedProjectKey = it },
                onPricingChanged = { pricingRevision++ },
            )
        }

        // 9. 仿 dsh-context「会话」卡片区头部（搜索 + 覆盖标签 + 项目分组 + 排序三档）
        item(key = "session_controls") {
            if (selectedCommand != null) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.Start,
                ) {
                    DshTagBadge(
                        text = "命令：$selectedCommand",
                        color = DshPalette.cyan(),
                        icon = MiuixIcons.Symbol.Close1,
                        modifier = Modifier.clickable { selectedCommand = null },
                    )
                }
            }
            DshConversationControlsHeader(
                totalMatchCount = filteredConversations.size,
                allConversations = current.allConversations,
                searchQuery = searchQuery,
                onSearchQueryChange = { searchQuery = it },
                selectedDayKey = selectedDayKey,
                onClearDay = { selectedDayKey = null },
                selectedTool = selectedTool,
                onClearTool = { selectedTool = null },
                selectedSkill = selectedSkill,
                onClearSkill = { selectedSkill = null },
                selectedProjectKey = selectedProjectKey,
                onSelectProjectKey = { selectedProjectKey = it },
                coverageFilter = coverageFilter,
                onCoverageFilterChange = { coverageFilter = it },
                sortMode = sortMode,
                onSortModeChange = { sortMode = it },
            )
        }

        if (filteredConversations.isEmpty()) {
            item(key = "sessions_empty_match") {
                DshSurfaceCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 20.dp),
                    contentPadding = PaddingValues(18.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "没有匹配当前筛选条件的会话",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        DshTagBadge(
                            text = "重置筛选",
                            color = MiuixTheme.colorScheme.primary,
                            modifier = Modifier.clickable(role = Role.Button) {
                                selectedDayKey = null
                                selectedTool = null
                                selectedSkill = null
                                selectedCommand = null
                                selectedProjectKey = null
                                coverageFilter = ConversationCoverageFilter.ALL
                                searchQuery = ""
                            },
                        )
                    }
                }
            }
        } else {
            items(filteredConversations, key = { "session_${it.conversationId}" }) { conv ->
                DshSessionCard(
                    conv = conv,
                    useCny = useCny,
                    nowMillis = nowMillis,
                    onOpen = { onOpenConversation(conv.conversationId) },
                )
            }
        }

        item(key = "bottom_footer_note") {
            Text(
                text = stringResource(
                    R.string.usage_footer_note,
                    current.activeConversations,
                    current.assistantTurns,
                ),
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }
    }

    if (showBudgetDialog) {
        DshBudgetDialog(
            currentBudgetUsd = monthlyBudgetUsd,
            useCny = useCny,
            onDismiss = { showBudgetDialog = false },
            onSave = { value ->
                monthlyBudgetUsd = value
                TokenUsageAnalyticsRepository.saveMonthlyBudgetUsd(context, value)
                showBudgetDialog = false
            },
        )
    }

    if (showQuotaDialog) {
        DshQuotaLimitDialog(
            currentLimitTokens = quotaWindowTokens,
            onDismiss = { showQuotaDialog = false },
            onSave = { tokens ->
                quotaWindowTokens = tokens
                TokenUsageAnalyticsRepository.saveQuotaWindowTokens(context, tokens)
                showQuotaDialog = false
            },
        )
    }

    DshThemeCustomizerDialog(
        visible = showThemeCustomizer,
        onDismiss = { showThemeCustomizer = false },
    )
}

/**
 * 把当前生效的筛选条件拼成一行人类可读标签，写入导出账单的「筛选」字段，
 * 便于把 Markdown/CSV 转发给他人时仍能看清账单口径。
 */
private fun buildExportFilterLabel(
    selectedDayKey: String?,
    selectedTool: String?,
    selectedCommand: String?,
    selectedSkill: String?,
    selectedProjectKey: String?,
    projectName: String?,
    coverageFilter: ConversationCoverageFilter,
    searchQuery: String,
): String {
    val parts = buildList<String> {
        selectedDayKey?.let { add("日期 $it") }
        selectedTool?.let { add("工具 $it") }
        selectedCommand?.let { add("命令 $it") }
        selectedSkill?.let { add("技能 $it") }
        selectedProjectKey?.let { add("项目 ${projectName ?: if (it == "__ungrouped__") "未分组" else it}") }
        when (coverageFilter) {
            ConversationCoverageFilter.ALL -> Unit
            ConversationCoverageFilter.WITH_TOOLS -> add("含工具调用")
            ConversationCoverageFilter.HIGH_CONTEXT -> add("高上下文占用")
        }
        searchQuery.trim().takeIf { it.isNotEmpty() }?.let { add("搜索 \"$it\"") }
    }
    return if (parts.isEmpty()) "全部会话" else parts.joinToString(" · ")
}
