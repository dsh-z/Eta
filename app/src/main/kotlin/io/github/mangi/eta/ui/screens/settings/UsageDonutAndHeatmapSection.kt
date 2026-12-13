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

// 本文件承载用量看板的 UsageDonutAndHeatmapSection 组合内容。

@Composable
internal fun DshDonutBreakdownCard(
    title: String,
    cornerBadge: String?,
    centerValue: String,
    centerSub: String,
    symbol: VariableSymbol,
    accentColor: Color,
    segments: List<DonutSegmentData>,
    bottomStrip: List<DshBarSlice>? = null,
    bottomLeftTick: String? = null,
    bottomRightTick: String? = null,
) {
    val valid = segments.filter { it.value > 0f }
    val totalVal = valid.sumOf { it.value.toDouble() }.toFloat().coerceAtLeast(1f)
    val trackColor = MiuixTheme.colorScheme.surfaceContainerHighest
    var focusedKey by remember(valid) { mutableStateOf<String?>(null) }
    val focusedSeg = valid.firstOrNull { it.key == focusedKey }
    val isDark = DshPalette.isDark()

    val ringCenterTop = if (focusedSeg != null) {
        val pct = (focusedSeg.value / totalVal) * 100f
        if (pct < 0.1f) "<0.1%" else String.format(Locale.US, "%.1f%%", pct)
    } else {
        centerValue
    }
    val ringCenterBottom = focusedSeg?.label ?: centerSub

    DshSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(bottom = 12.dp),
        cornerRadius = 18.dp,
        contentPadding = PaddingValues(14.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AnalyticsSectionHeader(
                title = title,
                subtitle = if (focusedSeg != null) "聚焦 ${focusedSeg.label} · 再次点按还原" else "支持点按圆环或图例聚焦",
                symbol = symbol,
                accentColor = accentColor,
                trailing = if (!cornerBadge.isNullOrBlank()) {
                    {
                        DshTagBadge(text = cornerBadge, color = accentColor)
                    }
                } else null,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DshDonutRing(
                    size = 92.dp,
                    strokeWidth = 9.5.dp,
                    segments = valid.map { Triple(it.key, it.color, it.value) },
                    trackColor = trackColor,
                    centerTop = ringCenterTop,
                    centerBottom = ringCenterBottom,
                    focusedKey = focusedKey,
                    animated = true,
                    onSegmentTap = { key ->
                        focusedKey = if (focusedKey == key) null else key
                    },
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    valid.chunked(2).forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            pair.forEach { seg ->
                                val pct = (seg.value / totalVal) * 100f
                                val pctText = if (pct < 0.1f) "<0.1%" else String.format(Locale.US, "%.1f%%", pct)
                                val isFocused = focusedKey == seg.key
                                val dimmed = focusedKey != null && !isFocused

                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(
                                            if (isFocused) seg.color.copy(alpha = if (isDark) 0.20f else 0.10f)
                                            else Color.Transparent,
                                        )
                                        .clickable(role = Role.Tab) {
                                            focusedKey = if (isFocused) null else seg.key
                                        }
                                        .padding(horizontal = 4.dp, vertical = 3.dp)
                                        .alpha(if (dimmed) 0.45f else 1f),
                                    verticalArrangement = Arrangement.spacedBy(1.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Row(
                                            modifier = Modifier.weight(1f),
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(7.dp)
                                                    .clip(RoundedCornerShape(2.dp))
                                                    .background(seg.color),
                                            )
                                            Text(
                                                text = seg.label,
                                                style = MiuixTheme.textStyles.footnote2.copy(
                                                    fontSize = 11.sp,
                                                    fontWeight = if (isFocused) FontWeight.Bold else FontWeight.Medium,
                                                ),
                                                color = MiuixTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Text(
                                            text = pctText,
                                            style = MiuixTheme.textStyles.footnote2.copy(
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                fontFeatureSettings = "tnum",
                                            ),
                                            color = if (isFocused) seg.color else MiuixTheme.colorScheme.onSurface,
                                        )
                                    }
                                    Text(
                                        text = seg.subLabel,
                                        style = MiuixTheme.textStyles.footnote2.copy(
                                            fontSize = 10.sp,
                                            fontFeatureSettings = "tnum",
                                        ),
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(start = 11.dp),
                                    )
                                }
                            }
                            if (pair.size == 1) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }

            if (!bottomStrip.isNullOrEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    DshSegmentedBar(slices = bottomStrip, height = 7.dp)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = bottomLeftTick ?: "0",
                            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp, fontFeatureSettings = "tnum"),
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Text(
                            text = bottomRightTick.orEmpty(),
                            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp, fontFeatureSettings = "tnum"),
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }
        }
    }
}



@Composable
internal fun DshTokenStatsCard(snapshot: UsageDashboardSnapshot) {
    val primary = MiuixTheme.colorScheme.primary
    val green = DshPalette.green()
    val orange = DshPalette.orange()
    val purple = DshPalette.purple()
    val cyan = DshPalette.cyan()
    val cacheHitText = snapshot.cacheHitRatio?.let { String.format(Locale.US, "缓存命中 %.1f%%", it * 100.0) }
    val pureAnswerOut = (snapshot.outputTokens - snapshot.reasoningTokens).coerceAtLeast(0L)

    val legacySegments = listOf(
        DonutSegmentData("uncached", "未命中输入", "≈${formatTokenCompact(snapshot.uncachedInputTokens)}", snapshot.uncachedInputTokens.toFloat(), primary),
        DonutSegmentData("cached", "缓存读取", "≈${formatTokenCompact(snapshot.cachedInputTokens)}", snapshot.cachedInputTokens.toFloat(), green),
        DonutSegmentData("write", "缓存写入", "≈${formatTokenCompact(snapshot.cacheWriteTokens)}", snapshot.cacheWriteTokens.toFloat(), orange),
        DonutSegmentData("reasoning", "模型思考", "≈${formatTokenCompact(snapshot.reasoningTokens)}", snapshot.reasoningTokens.toFloat(), purple),
        DonutSegmentData("answer", "模型回复", "≈${formatTokenCompact(pureAnswerOut)}", pureAnswerOut.toFloat(), cyan),
    ).filter { it.value > 0f }
    val compositionColors = listOf(primary, green, orange, purple, cyan, DshPalette.pink(), DshPalette.blue(), DshPalette.green())
    val segments = if (snapshot.tokenComposition8.isNotEmpty()) snapshot.tokenComposition8.mapIndexed { index, slice ->
        DonutSegmentData(slice.key, slice.label, "≈${formatTokenCompact(slice.tokens)}", slice.tokens.toFloat(), compositionColors[index % compositionColors.size])
    }.filter { it.value > 0f } else legacySegments

    DshDonutBreakdownCard(
        title = "Token 统计",
        cornerBadge = cacheHitText,
        centerValue = formatTokenCompact(snapshot.totalTokens),
        centerSub = "总用量",
        symbol = MiuixIcons.Symbol.DigitalStatistics,
        accentColor = primary,
        segments = segments,
    )
}



@Composable
internal fun DshTimingStatsCard(timing: UsageTimingSummary) {
    if (timing.totalActiveMs <= 0L) return
    val isDark = DshPalette.isDark()
    val blue = dshElectricBlue(isDark)
    val purple = DshPalette.purple()
    val cyan = DshPalette.cyan()
    val orange = DshPalette.orange()
    val green = dshCostGreen(isDark)
    val gray = MiuixTheme.colorScheme.onSurfaceVariantSummary

    val segments = listOf(
        DonutSegmentData("ttft", "模型等待", "${formatCompactDuration(timing.ttftMs)} · ${timing.modelCalls}次", timing.ttftMs.toFloat(), blue),
        DonutSegmentData("reasoning", "模型思考", formatCompactDuration(timing.reasoningMs), timing.reasoningMs.toFloat(), purple),
        DonutSegmentData("answer", "模型回复", formatCompactDuration(timing.answerMs), timing.answerMs.toFloat(), cyan),
        DonutSegmentData("tool_args", "工具参数", formatCompactDuration(timing.toolArgsMs), timing.toolArgsMs.toFloat(), orange),
        DonutSegmentData("tools", "工具执行", "${formatCompactDuration(timing.toolMs)} · ${timing.toolCallCount}次", timing.toolMs.toFloat(), green),
        DonutSegmentData("overhead", "其他开销", formatCompactDuration(timing.overheadMs), timing.overheadMs.toFloat(), gray),
    ).filter { it.value > 0f }

    val strip = segments.map { DshBarSlice(it.label, it.value, it.color) }
    val tpsBadge = timing.averageDecodeTps?.let { "输出速度 ${it.roundToInt()} tok/s" }

    DshDonutBreakdownCard(
        title = "耗时统计",
        cornerBadge = tpsBadge,
        centerValue = formatCompactDuration(timing.totalActiveMs),
        centerSub = "活跃时长",
        symbol = MiuixIcons.Symbol.Waiting,
        accentColor = blue,
        segments = segments,
        bottomStrip = strip,
        bottomLeftTick = "0",
        bottomRightTick = formatCompactDuration(timing.totalActiveMs),
    )
}



@Composable
internal fun DshHeatmapCard(
    cells: List<UsageHeatmapCell>,
    selectedDayKey: String?,
    onSelectDayKey: (String?) -> Unit,
    activeDays: Int,
    streakDays: Int,
    peakDailyTokens: Long = 0L,
    peakDayLabel: String = "",
    cacheSavedUsd: Double = 0.0,
    useCny: Boolean = true,
) {
    var metricMode by remember { mutableStateOf(HeatmapMetricMode.TOKENS) }
    val weeks = remember(cells) { cells.chunked(7) }
    val isDark = DshPalette.isDark()
    val blue = dshElectricBlue(isDark)
    val emptyBg = MiuixTheme.colorScheme.surfaceContainerHigh

    val maxSessions = remember(cells) {
        cells.filter { !it.isFuture }.maxOfOrNull { it.sessionCount }?.coerceAtLeast(1) ?: 1
    }

    fun cellLevel(cell: UsageHeatmapCell): Int {
        if (cell.isFuture) return 0
        return when (metricMode) {
            HeatmapMetricMode.TOKENS -> cell.level
            HeatmapMetricMode.SESSIONS -> {
                val n = cell.sessionCount
                when {
                    n <= 0 -> 0
                    n * 4 >= maxSessions * 3 -> 4
                    n * 2 >= maxSessions -> 3
                    n * 4 >= maxSessions -> 2
                    else -> 1
                }
            }
        }
    }

    fun levelColor(level: Int): Color = when (level) {
        4 -> blue
        3 -> blue.copy(alpha = 0.74f)
        2 -> blue.copy(alpha = 0.48f)
        1 -> blue.copy(alpha = 0.25f)
        else -> emptyBg
    }

    val activeCell = remember(cells, selectedDayKey) {
        selectedDayKey?.let { key -> cells.firstOrNull { it.dayKey == key } }
            ?: cells.lastOrNull { !it.isFuture && it.totalTokens > 0L }
    }

    DshSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(bottom = 12.dp),
        cornerRadius = 18.dp,
        contentPadding = PaddingValues(14.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "活跃度",
                            style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold),
                            color = MiuixTheme.colorScheme.onSurface,
                        )
                        if (streakDays > 0) {
                            DshTagBadge(
                                text = "连续 $streakDays 天",
                                color = DshPalette.green(),
                            )
                        }
                    }
                    Text(
                        text = "点方格按日筛选 · 近 8 周活跃 $activeDays 天",
                        style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp),
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }

                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(MiuixTheme.colorScheme.surfaceContainerHigh)
                        .padding(2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    listOf(
                        HeatmapMetricMode.SESSIONS to "会话",
                        HeatmapMetricMode.TOKENS to "Token",
                    ).forEach { (mode, tag) ->
                        val on = metricMode == mode
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (on) blue else Color.Transparent)
                                .clickable(role = Role.Tab) { metricMode = mode }
                                .padding(horizontal = 9.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = tag,
                                style = MiuixTheme.textStyles.footnote2.copy(
                                    fontSize = 11.sp,
                                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                                color = if (on) Color.White else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                Column(
                    modifier = Modifier
                        .width(26.dp)
                        .padding(top = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    horizontalAlignment = Alignment.End,
                ) {
                    val wdLabels = listOf("", "周一", "", "周三", "", "周五", "")
                    wdLabels.forEach { wd ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(22.dp),
                            contentAlignment = Alignment.CenterEnd,
                        ) {
                            if (wd.isNotEmpty()) {
                                Text(
                                    text = wd,
                                    style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp),
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    weeks.forEach { weekCells ->
                        val monthLabel = weekCells.firstNotNullOfOrNull { it.monthTag }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(14.dp),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                if (!monthLabel.isNullOrBlank()) {
                                    Text(
                                        text = monthLabel,
                                        style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp),
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        maxLines = 1,
                                    )
                                }
                            }
                            weekCells.forEach { cell ->
                                if (cell.isFuture) {
                                    Spacer(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .aspectRatio(1f),
                                    )
                                } else {
                                    val selected = selectedDayKey == cell.dayKey
                                    val lvl = cellLevel(cell)
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .aspectRatio(1f)
                                            .clip(RoundedCornerShape(5.dp))
                                            .background(levelColor(lvl))
                                            .then(
                                                if (selected || cell.isToday) {
                                                    Modifier.border(
                                                        width = if (selected) 1.8.dp else 1.2.dp,
                                                        color = if (selected) MiuixTheme.colorScheme.onSurface else blue,
                                                        shape = RoundedCornerShape(5.dp),
                                                    )
                                                } else {
                                                    Modifier
                                                },
                                            )
                                            .clickable(role = Role.Tab) {
                                                onSelectDayKey(if (selected) null else cell.dayKey)
                                            },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(MiuixTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (isDark) 0.45f else 0.52f))
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = activeCell?.let {
                        val prefix = if (selectedDayKey == it.dayKey) "已筛选 " else ""
                        "$prefix${it.dateLabel}：${it.sessionCount} 会话 · ${formatTokenCompact(it.totalTokens)}"
                    } ?: "暂无活动日",
                    style = MiuixTheme.textStyles.footnote2.copy(
                        fontSize = 11.sp,
                        fontWeight = if (selectedDayKey != null) FontWeight.SemiBold else FontWeight.Normal,
                        fontFeatureSettings = "tnum",
                    ),
                    color = if (selectedDayKey != null) blue else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )

                Spacer(Modifier.width(8.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "少",
                        style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp),
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    (0..4).forEach { lvl ->
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(RoundedCornerShape(2.5.dp))
                                .background(levelColor(lvl)),
                        )
                    }
                    Text(
                        text = "多",
                        style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp),
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                listOf(
                    "连续活跃 $streakDays 天",
                    "活跃 $activeDays 天",
                    "单日峰值 ${formatTokenCompact(peakDailyTokens)}${if (peakDayLabel.isNotBlank()) "（$peakDayLabel）" else ""}",
                    "缓存大师 · 已省 ${formatCurrency(cacheSavedUsd, useCny)}",
                ).forEach { badge ->
                    DshTagBadge(text = badge, color = if (badge.startsWith("缓存")) DshPalette.green() else blue)
                }
            }
        }
    }
}



@Composable
internal fun DshDonutRing(
    size: Dp,
    strokeWidth: Dp,
    segments: List<Triple<String, Color, Float>>,
    trackColor: Color,
    centerTop: String,
    centerBottom: String? = null,
    centerBottomColor: Color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
    centerTopSizeSp: Float = 14f,
    focusedKey: String? = null,
    animated: Boolean = true,
    onSegmentTap: ((String) -> Unit)? = null,
) {
    val valid = segments.filter { it.third > 0f }
    val sweepScale by animateFloatAsState(
        targetValue = if (animated) 1f else 1f,
        animationSpec = tween(durationMillis = 560, easing = FastOutSlowInEasing),
        label = "donutSweep",
    )

    val sectorAngles = remember(valid) {
        if (valid.size <= 1) {
            valid.map { Triple(it.first, -90f, 360f) }
        } else {
            val totalVal = valid.sumOf { it.third.toDouble() }.toFloat().coerceAtLeast(1f)
            val gapDeg = 4.5f
            val availableDeg = 360f - gapDeg * valid.size
            var startDeg = -90f
            valid.map { (key, _, value) ->
                val sweep = (value / totalVal) * availableDeg
                val res = Triple(key, startDeg, sweep)
                startDeg += sweep + gapDeg
                res
            }
        }
    }

    val tapModifier = if (onSegmentTap != null && valid.isNotEmpty()) {
        Modifier.pointerInput(sectorAngles) {
            detectTapGestures { offset ->
                val cx = this.size.width / 2f
                val cy = this.size.height / 2f
                val dx = offset.x - cx
                val dy = offset.y - cy
                val dist = hypot(dx, dy)
                val outerR = minOf(cx, cy)
                val innerR = outerR * 0.42f
                if (dist in innerR..outerR) {
                    var deg = (atan2(dy.toDouble(), dx.toDouble()) * 180.0 / PI).toFloat()
                    // 对齐起绘角 -90°..270°
                    if (deg < -90f) deg += 360f
                    val hit = sectorAngles.firstOrNull { (_, s, sw) -> deg >= s && deg <= s + sw }
                        ?: sectorAngles.firstOrNull()
                    hit?.let { onSegmentTap(it.first) }
                }
            }
        }
    } else Modifier

    Box(
        modifier = Modifier
            .size(size)
            .then(tapModifier),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokePx = strokeWidth.toPx()
            val inset = strokePx / 2f
            val arcSize = Size(this.size.width - strokePx, this.size.height - strokePx)
            drawArc(
                color = trackColor,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = strokePx),
            )
            if (valid.size == 1) {
                val (key, color, _) = valid.first()
                val isFocused = focusedKey == key
                drawArc(
                    color = color,
                    startAngle = -90f,
                    sweepAngle = 360f * sweepScale,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(
                        width = if (isFocused) strokePx + 2.8.dp.toPx() else strokePx,
                        cap = StrokeCap.Round,
                    ),
                )
            } else if (valid.size > 1) {
                valid.forEachIndexed { idx, (key, color, _) ->
                    val (_, startDeg, baseSweep) = sectorAngles[idx]
                    val sweep = baseSweep * sweepScale
                    val isFocused = focusedKey == key
                    val dimmed = focusedKey != null && !isFocused
                    if (sweep > 0.5f) {
                        drawArc(
                            color = if (dimmed) color.copy(alpha = 0.25f) else color,
                            startAngle = startDeg,
                            sweepAngle = sweep,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(
                                width = if (isFocused) strokePx + 3.dp.toPx() else strokePx,
                                cap = StrokeCap.Round,
                            ),
                        )
                    }
                }
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = centerTop,
                style = MiuixTheme.textStyles.footnote1.copy(
                    fontSize = centerTopSizeSp.sp,
                    fontWeight = FontWeight.Bold,
                    fontFeatureSettings = "tnum",
                ),
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
            )
            if (!centerBottom.isNullOrBlank()) {
                Text(
                    text = centerBottom,
                    style = MiuixTheme.textStyles.footnote2.copy(
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Medium,
                        fontFeatureSettings = "tnum",
                    ),
                    color = centerBottomColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}



@Composable
internal fun LegendSquare(
    color: Color,
    label: String,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(color),
        )
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp),
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}


