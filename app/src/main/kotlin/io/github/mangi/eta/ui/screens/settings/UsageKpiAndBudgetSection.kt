package io.github.mangi.eta.ui.screens.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.data.repository.TokenUsageAnalyticsRepository
import io.github.mangi.eta.data.repository.UsageBurnRateSummary
import io.github.mangi.eta.data.repository.UsageDashboardSnapshot
import io.github.mangi.eta.data.repository.UsageHeatmapCell
import io.github.mangi.eta.data.repository.UsageModelBreakdown
import io.github.mangi.eta.data.repository.UsageProjectBreakdown
import io.github.mangi.eta.data.repository.UsageSkillStat
import io.github.mangi.eta.data.repository.UsageTimeRange
import io.github.mangi.eta.data.repository.UsageTimingSummary
import io.github.mangi.eta.data.repository.UsageToolStat
import io.github.mangi.eta.data.repository.UsageTrendBucket
import io.github.mangi.eta.data.repository.UsageDailyBucket
import io.github.mangi.eta.data.repository.UsageChartGranularity
import io.github.mangi.eta.ui.components.DshBarSlice
import io.github.mangi.eta.ui.components.DshCardHeader
import io.github.mangi.eta.ui.components.DshPalette
import io.github.mangi.eta.ui.components.DshSegmentedBar
import io.github.mangi.eta.ui.components.DshSurfaceCard
import io.github.mangi.eta.ui.components.DshTagBadge
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.StatusSuccess
import java.text.NumberFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.DigitalStatistics
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.icon.symbol.Maintenance
import top.yukonga.miuix.kmp.icon.symbol.MemoryFunction
import top.yukonga.miuix.kmp.icon.symbol.Router
import top.yukonga.miuix.kmp.icon.symbol.Waiting
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 看板标题兼容适配器，统一使用公共纯色卡片原语。 */
@Composable
private fun AnalyticsSectionHeader(
    title: String,
    subtitle: String? = null,
    symbol: VariableSymbol,
    accentColor: Color = MiuixTheme.colorScheme.primary,
    trailing: (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit)? = null,
) {
    DshCardHeader(
        title = title,
        symbol = symbol,
        trailing = if (trailing != null) {
            { Row(horizontalArrangement = Arrangement.spacedBy(6.dp), content = trailing) }
        } else null,
    )
}

// 本文件承载用量看板的 UsageKpiAndBudgetSection 组合内容。

@Composable
internal fun DshKpiGrid(
    snapshot: UsageDashboardSnapshot,
    useCny: Boolean,
) {
    val isDark = DshPalette.isDark()
    val blue = dshElectricBlue(isDark)
    val green = dshCostGreen(isDark)
    val purple = DshPalette.purple()
    val orange = DshPalette.orange()
    val cyan = DshPalette.cyan()

    val timing = snapshot.timingSummary
    val cacheRatio = snapshot.cacheHitRatio?.toFloat()?.coerceIn(0f, 1f)
    val cacheHitText = cacheRatio?.let { String.format(Locale.US, "%.1f%%", it * 100f) } ?: "—"
    val projectCount = snapshot.projectBreakdowns.count { it.projectId != null }
    val toolCalls = timing?.toolCallCount ?: snapshot.toolStats.sumOf { it.callCount }
    val activeMs = timing?.totalActiveMs ?: 0L
    val lastCellLabel = if (activeMs > 0L) "活跃时长" else stringResource(R.string.usage_metric_avg_tps)
    val lastCellValue = if (activeMs > 0L) {
        formatCompactDuration(activeMs)
    } else {
        snapshot.averageDecodeTps?.let { "${it.roundToInt()}/s" } ?: "—"
    }
    val lastCellSub = if (activeMs > 0L) {
        val tpsPart = snapshot.averageDecodeTps?.let { " · ${it.roundToInt()}/s" }.orEmpty()
        "调用 ${snapshot.assistantTurns}$tpsPart"
    } else {
        "模型调用 ${snapshot.assistantTurns}"
    }

    val tokenSpark = remember(snapshot.last7DaysBuckets) {
        snapshot.last7DaysBuckets.map { it.totalTokens.toFloat() }
    }
    val costSpark = remember(snapshot.last7DaysBuckets) {
        snapshot.last7DaysBuckets.map { it.estimatedUsd.toFloat() }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DshKpiCell(
                label = "全部会话",
                value = snapshot.activeConversations.toString(),
                sub = if (projectCount > 0) "含 $projectCount 个项目" else "独立对话",
                accentColor = cyan,
                modifier = Modifier.weight(1f),
            )
            DshKpiCell(
                label = "Token 消耗",
                value = formatTokenCompact(snapshot.totalTokens),
                sub = "轮次 ${snapshot.assistantTurns} · ${snapshot.totalSteps}步",
                accentColor = blue,
                sparkValues = tokenSpark,
                deltaPercent = snapshot.tokenDeltaPercent,
                modifier = Modifier.weight(1f),
            )
            DshKpiCell(
                label = "预估费用",
                value = formatCurrency(snapshot.totalEstimatedUsd, useCny),
                sub = "已计价 ${snapshot.pricedConversationCount}/${snapshot.activeConversations}",
                accentColor = green,
                sparkValues = costSpark,
                deltaPercent = snapshot.costDeltaPercent,
                modifier = Modifier.weight(1f),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DshKpiCell(
                label = "缓存命中",
                value = cacheHitText,
                sub = if (snapshot.totalCacheSavedUsd > 0.0) "省 ${formatCurrency(snapshot.totalCacheSavedUsd, useCny)}" else "含 ${snapshot.activeConversations} 会话",
                accentColor = green,
                gaugeRatio = cacheRatio,
                modifier = Modifier.weight(1f),
            )
            DshKpiCell(
                label = "工具调用",
                value = NumberFormat.getIntegerInstance(Locale.US).format(toolCalls),
                sub = if ((timing?.toolMs ?: 0L) > 0L) "执行 ${formatCompactDuration(timing!!.toolMs)}" else "${snapshot.toolStats.size} 种工具",
                accentColor = orange,
                modifier = Modifier.weight(1f),
            )
            DshKpiCell(
                label = lastCellLabel,
                value = lastCellValue,
                sub = lastCellSub,
                accentColor = purple,
                modifier = Modifier.weight(1f),
            )
        }
    }
}



@Composable
private fun DshKpiCell(
    label: String,
    value: String,
    sub: String,
    accentColor: Color,
    modifier: Modifier = Modifier,
    sparkValues: List<Float>? = null,
    gaugeRatio: Float? = null,
    deltaPercent: Float? = null,
) {
    DshSurfaceCard(
        modifier = modifier,

        cornerRadius = 16.dp,
        contentPadding = PaddingValues(0.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(78.dp),
        ) {
            /* KPI 保持纯净三行排版，不叠加折线、进度条或渐变。 */
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = label,
                        style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp),
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Text(
                    text = value,
                    style = MiuixTheme.textStyles.title4.copy(
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        fontFeatureSettings = "tnum",
                    ),
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = sub,
                        modifier = Modifier.weight(1f),
                        style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp, fontFeatureSettings = "tnum"),
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                    if (deltaPercent != null) {
                        val rising = deltaPercent > 0f
                        val deltaColor = if (rising) DshPalette.orange() else DshPalette.green()
                        Text(
                            text = "${if (rising) "↑" else "↓"}${formatDeltaPercent(deltaPercent)}",
                            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 9.sp, fontFeatureSettings = "tnum"),
                            color = deltaColor,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}



private fun formatDeltaPercent(value: Float): String {
    val absolute = kotlin.math.abs(value)
    return if (absolute > 999f) "999%+" else "${absolute.roundToInt()}%"
}



@Composable
internal fun DshBudgetPaceHeroCard(
    snapshot: UsageDashboardSnapshot,
    useCny: Boolean,
    budgetUsd: Double,
    onConfigureBudget: () -> Unit,
) {
    val isDark = DshPalette.isDark()
    val green = DshPalette.green()
    val amber = DshPalette.orange()
    val red = StatusError
    val budgetRatio = if (budgetUsd > 0.0) snapshot.monthSpentUsd / budgetUsd else 0.0
    val elapsedDays = Calendar.getInstance().get(Calendar.DAY_OF_MONTH).coerceAtLeast(1)
    val dailyAvgUsd = snapshot.monthSpentUsd / elapsedDays
    val paceColor = when {
        budgetUsd <= 0.0 || budgetRatio < 0.75 -> green
        budgetRatio <= 0.95 -> amber
        else -> red
    }
    val paceLabel = when {
        budgetUsd <= 0.0 -> "日均 ${formatCurrency(dailyAvgUsd, useCny)} · 未设预算"
        budgetRatio > 1.0 -> "已超支"
        budgetRatio > snapshot.monthElapsedRatio + 0.05 -> "偏快"
        else -> "节奏充裕"
    }
    val spentRatio = if (budgetUsd > 0.0) budgetRatio.toFloat().coerceIn(0f, 1f) else snapshot.monthElapsedRatio

    DshSurfaceCard(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 12.dp),

        cornerRadius = 18.dp,
        contentPadding = PaddingValues(15.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("本月 ${formatCurrency(snapshot.monthSpentUsd, useCny)} · 预计 ${formatCurrency(snapshot.projectedMonthUsd, useCny)}", style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"), color = MiuixTheme.colorScheme.onSurface)
                }
                Text("日均 ${formatCurrency(dailyAvgUsd, useCny)}", style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp, fontFeatureSettings = "tnum"), color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                Spacer(Modifier.width(8.dp))
                Text("设预算", style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp), color = MiuixTheme.colorScheme.onSurface, modifier = Modifier.border(1.dp, MiuixTheme.colorScheme.outline, RoundedCornerShape(6.dp)).clickable(role = Role.Button, onClick = onConfigureBudget).padding(horizontal = 7.dp, vertical = 4.dp))
            }
            Box(modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(999.dp)).background(MiuixTheme.colorScheme.surfaceContainerHigh)) {
                Box(modifier = Modifier.fillMaxWidth(spentRatio).fillMaxHeight().background(paceColor))
                Box(modifier = Modifier.fillMaxWidth(snapshot.monthElapsedRatio).fillMaxHeight(), contentAlignment = Alignment.CenterEnd) {
                    Box(modifier = Modifier.width(1.5.dp).fillMaxHeight().background(MiuixTheme.colorScheme.onSurface.copy(alpha = 0.85f)))
                }
            }
        }
    }
}

@Composable
internal fun DshBurnRateCard(
    burnRate: UsageBurnRateSummary,
    useCny: Boolean,
    quotaWindowTokens: Long,
    onConfigureQuota: () -> Unit,
) {
    val accent = DshPalette.blue()
    val orange = DshPalette.orange()
    val red = DshPalette.red()
    val green = DshPalette.green()
    val limitMinutes = burnRate.estimateMinutesToLimit(quotaWindowTokens)
    val usageRatio = if (quotaWindowTokens > 0L) {
        (burnRate.last5hTokens.toFloat() / quotaWindowTokens.toFloat()).coerceIn(0f, 1f)
    } else 0f
    val statusColor = when {
        quotaWindowTokens <= 0L -> accent
        usageRatio >= 0.95f || limitMinutes == 0 -> red
        usageRatio >= 0.75f -> orange
        else -> green
    }

    fun formatMinDuration(minutes: Int): String = when {
        minutes >= 60 -> "${minutes / 60}h${minutes % 60}m"
        else -> "${minutes}m"
    }

    DshSurfaceCard(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 12.dp),
        contentPadding = PaddingValues(13.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (burnRate.last5hTokens > 0L) {
                        "5h 燃烧 ${formatTokenCompact(burnRate.last5hTokens)} · 速率 ${formatTokenCompact(burnRate.burnTokensPerMin)}/min"
                    } else {
                        "5h 滚动速率 · 近 5 小时无消耗"
                    },
                    style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"),
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                DshTagBadge(
                    text = if (quotaWindowTokens > 0L) "配额 ${formatTokenCompact(quotaWindowTokens)}" else "设5h限流",
                    color = statusColor,
                    selected = quotaWindowTokens > 0L,
                    onClick = onConfigureQuota,
                )
            }

            if (burnRate.last5hTokens > 0L) {
                val hourlyCost = formatCurrency(burnRate.burnUsdPerHour, useCny)
                val resetPart = burnRate.nextResetInMinutes?.let { "窗口释放 ${formatMinDuration(it)}" } ?: ""
                val limitPart = when {
                    quotaWindowTokens <= 0L -> "近 1h ${formatTokenCompact(burnRate.last1hTokens)} · $hourlyCost/h"
                    limitMinutes == 0 -> "已达 5h 配额上限"
                    limitMinutes != null -> "预计 ${formatMinDuration(limitMinutes)} 后触顶 · $hourlyCost/h"
                    else -> "近 1h ${formatTokenCompact(burnRate.last1hTokens)}"
                }
                Text(
                    text = listOf(limitPart, resetPart).filter { it.isNotEmpty() }.joinToString(" · "),
                    style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.5.sp, fontFeatureSettings = "tnum"),
                    color = if (limitMinutes != null && limitMinutes <= 30 && quotaWindowTokens > 0L) red else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (quotaWindowTokens > 0L) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(DshPalette.cardSubtleBackground()),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(usageRatio.coerceAtLeast(if (burnRate.last5hTokens > 0L) 0.02f else 0f))
                            .fillMaxHeight()
                            .background(statusColor),
                    )
                }
            }
        }
    }
}


