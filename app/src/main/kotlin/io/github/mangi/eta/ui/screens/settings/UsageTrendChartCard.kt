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

// 本文件承载用量看板的 UsageTrendChartCard 组合内容。

@Composable
internal fun DshDualAxisUsageCard(
    range: UsageTimeRange,
    buckets: List<UsageTrendBucket>,
    last7Buckets: List<UsageTrendBucket>,
    useCny: Boolean,
    weeklyBuckets: List<UsageDailyBucket> = emptyList(),
    recommendedGranularity: UsageChartGranularity = UsageChartGranularity.DAILY,
) {
    var showRangeMode by remember(range) { mutableStateOf(range == UsageTimeRange.TODAY || range == UsageTimeRange.ALL) }
    var chartStyle by remember { mutableStateOf(UsageChartStyle.DUAL_BAR) }
    var granularity by remember(weeklyBuckets, recommendedGranularity) { mutableStateOf(recommendedGranularity) }
    val dailyChartBuckets = if (showRangeMode && buckets.isNotEmpty()) buckets else last7Buckets
    val weeklyChartBuckets = weeklyBuckets.map { UsageTrendBucket(it.label, it.detailLabel, it.inputTokens, it.outputTokens, it.totalTokens, it.estimatedUsd, it.isCurrent) }
    val activeBuckets = if (granularity == UsageChartGranularity.WEEKLY && weeklyChartBuckets.size >= 2) weeklyChartBuckets else dailyChartBuckets
    if (activeBuckets.isEmpty()) return

    val defaultIdx = remember(activeBuckets) {
        activeBuckets.indexOfLast { it.totalTokens > 0L }.takeIf { it >= 0 }
            ?: activeBuckets.indexOfFirst { it.isCurrent }.takeIf { it >= 0 }
            ?: (activeBuckets.size - 1)
    }
    var selectedIdx by remember(activeBuckets) { mutableStateOf(defaultIdx) }
    val safeIdx = selectedIdx.coerceIn(0, activeBuckets.lastIndex)
    val active = activeBuckets[safeIdx]

    val animProgress by animateFloatAsState(
        targetValue = 1f,
        animationSpec = tween(durationMillis = 520, easing = FastOutSlowInEasing),
        label = "chartGrowth",
    )

    val isDark = DshPalette.isDark()
    val tokenColor = dshElectricBlue(isDark)
    val costColor = dshCostGreen(isDark)
    val gridColor = MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.48f)
    val maxTokens = activeBuckets.maxOfOrNull { it.totalTokens }?.coerceAtLeast(1L) ?: 1L
    val maxUsd = activeBuckets.maxOfOrNull { it.estimatedUsd } ?: 0.0

    val titleText = if (showRangeMode) {
        when (range) {
            UsageTimeRange.TODAY -> "今日分时用量"
            UsageTimeRange.LAST_7_DAYS -> "近 7 天用量"
            UsageTimeRange.LAST_30_DAYS -> "近 30 天用量"
            UsageTimeRange.ALL -> "月度消耗与费用"
        }
    } else {
        "近 7 天用量"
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
            AnalyticsSectionHeader(
                title = titleText,
                subtitle = "按住左右划选查看各时段明细",
                symbol = MiuixIcons.Symbol.DigitalStatistics,
                accentColor = tokenColor,
                trailing = {
                    if (weeklyBuckets.size >= 2) {
                        DshTagBadge(
                            text = if (granularity == UsageChartGranularity.DAILY) "按日" else "按周",
                            color = MiuixTheme.colorScheme.primary,
                            modifier = Modifier.clickable(role = Role.Button) {
                                granularity = if (granularity == UsageChartGranularity.DAILY) UsageChartGranularity.WEEKLY else UsageChartGranularity.DAILY
                            },
                        )
                    }
                    DshTagBadge(
                        text = if (chartStyle == UsageChartStyle.DUAL_BAR) "双柱" else "曲线",
                        color = DshPalette.cyan(),
                        modifier = Modifier.clickable(role = Role.Button) {
                            chartStyle = if (chartStyle == UsageChartStyle.DUAL_BAR) {
                                UsageChartStyle.SMOOTH_CURVE
                            } else {
                                UsageChartStyle.DUAL_BAR
                            }
                        },
                    )
                    if (range != UsageTimeRange.TODAY && range != UsageTimeRange.LAST_7_DAYS && buckets.isNotEmpty()) {
                        DshTagBadge(
                            text = if (showRangeMode) "当前范围" else "近7天",
                            color = MiuixTheme.colorScheme.primary,
                            modifier = Modifier.clickable(role = Role.Button) {
                                showRangeMode = !showRangeMode
                            },
                        )
                    }
                },
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(166.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                // 左 Y 轴
                Column(
                    modifier = Modifier
                        .width(38.dp)
                        .fillMaxHeight()
                        .padding(top = 34.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                    horizontalAlignment = Alignment.End,
                ) {
                    listOf(1f, 0.5f, 0f).forEach { frac ->
                        Text(
                            text = if (frac == 0f) "0" else formatTokenCompact((maxTokens * frac).toLong()),
                            style = MiuixTheme.textStyles.footnote2.copy(
                                fontSize = 9.sp,
                                fontFeatureSettings = "tnum",
                            ),
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = 1,
                        )
                    }
                }

                Spacer(Modifier.width(4.dp))

                // 中央手势交互绘图区（支持点按与横向划选 + Vico 式避让边界悬浮气泡）
                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .pointerInput(activeBuckets) {
                            detectTapGestures { pos ->
                                if (size.width > 0 && activeBuckets.isNotEmpty()) {
                                    val idx = ((pos.x / size.width.toFloat()) * activeBuckets.size)
                                        .toInt()
                                        .coerceIn(0, activeBuckets.lastIndex)
                                    selectedIdx = idx
                                }
                            }
                        }
                        .pointerInput(activeBuckets) {
                            detectHorizontalDragGestures { change, _ ->
                                change.consume()
                                if (size.width > 0 && activeBuckets.isNotEmpty()) {
                                    val idx = ((change.position.x / size.width.toFloat()) * activeBuckets.size)
                                        .toInt()
                                        .coerceIn(0, activeBuckets.lastIndex)
                                    selectedIdx = idx
                                }
                            }
                        },
                ) {
                    val density = LocalDensity.current
                    val plotWidthPx = with(density) { maxWidth.toPx() }
                    val colCount = activeBuckets.size.coerceAtLeast(1)
                    val colCenterX = (safeIdx + 0.5f) / colCount.toFloat() * plotWidthPx
                    val bubbleWidthDp = 122.dp
                    val bubbleWidthPx = with(density) { bubbleWidthDp.toPx() }
                    val clampedBubbleX = (colCenterX - bubbleWidthPx / 2f)
                        .coerceIn(0f, (plotWidthPx - bubbleWidthPx).coerceAtLeast(0f))

                    // 背景虚线网格 & 选中纵向引导虚线
                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(top = 34.dp, bottom = 20.dp),
                    ) {
                        val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
                        listOf(0f, 0.5f, 1f).forEach { f ->
                            val y = size.height * f
                            drawLine(
                                color = gridColor,
                                start = Offset(0f, y),
                                end = Offset(size.width, y),
                                strokeWidth = 1.dp.toPx(),
                                pathEffect = if (f < 0.99f) dash else null,
                            )
                        }
                        // 纵向引导准星（仿 Vico DefaultCartesianMarker guideline）
                        val guideX = (safeIdx + 0.5f) / colCount.toFloat() * size.width
                        drawLine(
                            color = tokenColor.copy(alpha = 0.55f),
                            start = Offset(guideX, 0f),
                            end = Offset(guideX, size.height),
                            strokeWidth = 1.2.dp.toPx(),
                            pathEffect = dash,
                        )
                    }

                    // 顶部自动避让画布左右边界的悬浮气泡
                    Row(
                        modifier = Modifier
                            .offset { IntOffset(clampedBubbleX.roundToInt(), 0) }
                            .width(bubbleWidthDp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(MiuixTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (isDark) 0.92f else 0.96f))
                            .border(
                                width = 0.8.dp,
                                color = tokenColor.copy(alpha = 0.45f),
                                shape = RoundedCornerShape(9.dp),
                            )
                            .padding(horizontal = 7.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = active.label,
                            style = MiuixTheme.textStyles.footnote2.copy(
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFeatureSettings = "tnum",
                            ),
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Text(
                            text = "${formatTokenCompact(active.totalTokens)} · ${formatCurrency(active.estimatedUsd, useCny)}",
                            style = MiuixTheme.textStyles.footnote2.copy(
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold,
                                fontFeatureSettings = "tnum",
                            ),
                            color = tokenColor,
                            maxLines = 1,
                        )
                    }

                    if (chartStyle == UsageChartStyle.DUAL_BAR) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(top = 34.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            activeBuckets.forEachIndexed { idx, bucket ->
                                val isSelected = idx == safeIdx
                                val tokenRatio = if (bucket.totalTokens > 0L) {
                                    (bucket.totalTokens.toFloat() / maxTokens.toFloat()).coerceIn(0.06f, 1f) * animProgress
                                } else 0f
                                val costRatio = if (maxUsd > 0.0 && bucket.estimatedUsd > 0.0) {
                                    (bucket.estimatedUsd / maxUsd).toFloat().coerceIn(0.06f, 1f) * animProgress
                                } else 0f

                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(
                                            if (isSelected) tokenColor.copy(alpha = if (isDark) 0.14f else 0.08f)
                                            else Color.Transparent,
                                        ),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Bottom,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxWidth(),
                                        contentAlignment = Alignment.BottomCenter,
                                    ) {
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                                            verticalAlignment = Alignment.Bottom,
                                        ) {
                                            val tokHeight = (94f * tokenRatio).dp
                                            Box(
                                                modifier = Modifier
                                                    .width(if (activeBuckets.size <= 8) 9.dp else 7.dp)
                                                    .height(if (tokenRatio > 0f) tokHeight else 2.dp)
                                                    .clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp))
                                                    .background(
                                                        if (tokenRatio > 0f) {
                                                            Brush.verticalGradient(
                                                                listOf(
                                                                    tokenColor.copy(alpha = if (isSelected) 1f else 0.84f),
                                                                    tokenColor.copy(alpha = if (isSelected) 0.65f else 0.45f),
                                                                ),
                                                            )
                                                        } else {
                                                            Brush.verticalGradient(
                                                                listOf(
                                                                    MiuixTheme.colorScheme.surfaceContainerHigh,
                                                                    MiuixTheme.colorScheme.surfaceContainerHigh,
                                                                ),
                                                            )
                                                        },
                                                    ),
                                            )
                                            val costHeight = (94f * costRatio).dp
                                            Box(
                                                modifier = Modifier
                                                    .width(if (activeBuckets.size <= 8) 9.dp else 7.dp)
                                                    .height(if (costRatio > 0f) costHeight else 2.dp)
                                                    .clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp))
                                                    .background(
                                                        if (costRatio > 0f) {
                                                            Brush.verticalGradient(
                                                                listOf(
                                                                    costColor.copy(alpha = if (isSelected) 1f else 0.84f),
                                                                    costColor.copy(alpha = if (isSelected) 0.65f else 0.45f),
                                                                ),
                                                            )
                                                        } else {
                                                            Brush.verticalGradient(
                                                                listOf(
                                                                    MiuixTheme.colorScheme.surfaceContainerHigh,
                                                                    MiuixTheme.colorScheme.surfaceContainerHigh,
                                                                ),
                                                            )
                                                        },
                                                    ),
                                            )
                                        }
                                    }
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = bucket.label,
                                        style = MiuixTheme.textStyles.footnote2.copy(
                                            fontSize = 9.sp,
                                            fontWeight = if (isSelected || bucket.isCurrent) FontWeight.Bold else FontWeight.Normal,
                                            fontFeatureSettings = "tnum",
                                        ),
                                        color = if (isSelected || bucket.isCurrent) tokenColor else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    } else {
                        // 平滑三次贝塞尔曲线 + 渐隐面积阴影模式（仿 ComposeCharts LineChart）
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(top = 34.dp),
                        ) {
                            Canvas(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                            ) {
                                val n = activeBuckets.size
                                fun xAt(i: Int) = ((i + 0.5f) / n.toFloat()) * size.width
                                fun yTok(i: Int): Float {
                                    val ratio = (activeBuckets[i].totalTokens.toFloat() / maxTokens.toFloat()).coerceIn(0f, 1f) * animProgress
                                    return size.height - ratio * (size.height * 0.88f) - 2.dp.toPx()
                                }
                                val path = Path()
                                val fillPath = Path()
                                activeBuckets.indices.forEach { i ->
                                    val x = xAt(i)
                                    val y = yTok(i)
                                    if (i == 0) {
                                        path.moveTo(x, y)
                                        fillPath.moveTo(x, size.height)
                                        fillPath.lineTo(x, y)
                                    } else {
                                        val px = xAt(i - 1)
                                        val py = yTok(i - 1)
                                        val cx = (px + x) / 2f
                                        path.cubicTo(cx, py, cx, y, x, y)
                                        fillPath.cubicTo(cx, py, cx, y, x, y)
                                    }
                                }
                                fillPath.lineTo(xAt(n - 1), size.height)
                                fillPath.close()
                                drawPath(
                                    path = fillPath,
                                    brush = Brush.verticalGradient(
                                        listOf(tokenColor.copy(alpha = 0.28f), Color.Transparent),
                                    ),
                                )
                                drawPath(
                                    path = path,
                                    color = tokenColor,
                                    style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                                )
                                // 选中圆环指示器
                                val selX = xAt(safeIdx)
                                val selY = yTok(safeIdx)
                                drawCircle(color = tokenColor.copy(alpha = 0.25f), radius = 8.dp.toPx(), center = Offset(selX, selY))
                                drawCircle(color = tokenColor, radius = 4.5.dp.toPx(), center = Offset(selX, selY))
                                drawCircle(color = Color.White, radius = 2.dp.toPx(), center = Offset(selX, selY))
                            }
                            Spacer(Modifier.height(4.dp))
                            Row(modifier = Modifier.fillMaxWidth()) {
                                activeBuckets.forEachIndexed { idx, bucket ->
                                    val isSelected = idx == safeIdx
                                    Text(
                                        text = bucket.label,
                                        style = MiuixTheme.textStyles.footnote2.copy(
                                            fontSize = 9.sp,
                                            fontWeight = if (isSelected || bucket.isCurrent) FontWeight.Bold else FontWeight.Normal,
                                            fontFeatureSettings = "tnum",
                                        ),
                                        color = if (isSelected || bucket.isCurrent) tokenColor else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        textAlign = TextAlign.Center,
                                        maxLines = 1,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.width(4.dp))

                // 右 Y 轴
                Column(
                    modifier = Modifier
                        .width(42.dp)
                        .fillMaxHeight()
                        .padding(top = 34.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                    horizontalAlignment = Alignment.Start,
                ) {
                    listOf(1f, 0.5f, 0f).forEach { frac ->
                        Text(
                            text = when {
                                maxUsd <= 0.0 -> "—"
                                frac == 0f -> "0"
                                else -> formatCurrency(maxUsd * frac, useCny = useCny)
                            },
                            style = MiuixTheme.textStyles.footnote2.copy(
                                fontSize = 9.sp,
                                fontFeatureSettings = "tnum",
                            ),
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = 1,
                        )
                    }
                }
            }

            // 选中细节胶囊条
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(MiuixTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (isDark) 0.5f else 0.58f))
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${active.detailLabel}：输入 ${formatTokenCompact(active.inputTokens)} · 输出 ${formatTokenCompact(active.outputTokens)}",
                    style = MiuixTheme.textStyles.footnote2.copy(
                        fontSize = 10.5.sp,
                        fontFeatureSettings = "tnum",
                    ),
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LegendSquare(color = tokenColor, label = "Token")
                    LegendSquare(color = costColor, label = "费用")
                }
            }
        }
    }
}


