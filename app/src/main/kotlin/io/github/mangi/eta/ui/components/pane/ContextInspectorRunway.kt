package io.github.mangi.eta.ui.components.pane

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.ui.components.DshBarSlice
import io.github.mangi.eta.ui.components.DshCardHeader
import io.github.mangi.eta.ui.components.DshPalette
import io.github.mangi.eta.ui.components.DshSegmentedBar
import io.github.mangi.eta.ui.components.DshSurfaceCard
import io.github.mangi.eta.ui.components.DshTagBadge
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Compress
import top.yukonga.miuix.kmp.icon.symbol.Layers
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 按最近几轮正向增量测算距 85% 自动压缩阈值的剩余可聊轮次。 */
internal fun estimateContextRunway(
    currentContextTokens: Long,
    contextWindowTokens: Int?,
    positiveTurnDeltas: List<Long>,
    totalAssistantTurns: Int,
): ContextRunwayEstimate? {
    val window = contextWindowTokens?.takeIf { it > 0 } ?: return null
    val triggerTokens = (window * AUTO_COMPACTION_TRIGGER_RATIO).toLong()
    if (currentContextTokens >= triggerTokens) {
        return ContextRunwayEstimate(
            remainingTokensToAutoCompact = 0L,
            avgTokensPerTurn = 0L,
            estimatedRemainingTurns = 0,
            alreadyOverThreshold = true,
        )
    }
    val recentDeltas = positiveTurnDeltas.takeLast(5).filter { it > 0L }
    val avgDelta = when {
        recentDeltas.isNotEmpty() -> (recentDeltas.sum() / recentDeltas.size).coerceAtLeast(1L)
        totalAssistantTurns > 0 && currentContextTokens > 0L -> (currentContextTokens / totalAssistantTurns).coerceAtLeast(1L)
        else -> null
    }
    val remaining = (triggerTokens - currentContextTokens).coerceAtLeast(0L)
    val turns = avgDelta?.let { (remaining / it).toInt().coerceAtMost(999) }
    return ContextRunwayEstimate(
        remainingTokensToAutoCompact = remaining,
        avgTokensPerTurn = avgDelta ?: 0L,
        estimatedRemainingTurns = turns,
        alreadyOverThreshold = false,
    )
}

internal fun formatInspectorTokens(tokens: Long): String = when {
    tokens >= 1_000_000L -> String.format(Locale.US, "%.2fM", tokens / 1_000_000.0)
    tokens >= 10_000L -> String.format(Locale.US, "%.1fK", tokens / 1_000.0)
    tokens >= 1_000L -> String.format(Locale.US, "%.1fk", tokens / 1_000.0)
    else -> NumberFormat.getIntegerInstance(Locale.US).format(tokens)
}

@Composable
internal fun ContextWaterLevelCard(
    summary: ContextInspectorSummary,
    canCompact: Boolean,
    isCompacting: Boolean,
    onCompactClick: () -> Unit,
) {
    val windowRatio = summary.windowUsageRatio
    val primary = MiuixTheme.colorScheme.primary
    val green = DshPalette.green()
    val orange = DshPalette.orange()
    val cyan = DshPalette.cyan()
    val red = DshPalette.red()
    val trackColor = DshPalette.cardSubtleBackground()
    val cardBorder = DshPalette.cardBorder()
    val isDark = DshPalette.isDark()

    val pressureColor = when {
        windowRatio == null -> primary
        windowRatio >= 0.80f -> red
        windowRatio >= 0.55f -> orange
        else -> green
    }
    val pressureTag = when {
        windowRatio == null -> "未知窗口"
        windowRatio >= 0.80f -> "接近上限"
        windowRatio >= 0.55f -> "适中"
        else -> "充裕"
    }
    val runwayEstimate = remember(summary.latestContextTokens, summary.contextWindowTokens, summary.turns, summary.assistantTurnCount) {
        estimateContextRunway(
            currentContextTokens = summary.latestContextTokens.toLong(),
            contextWindowTokens = summary.contextWindowTokens,
            positiveTurnDeltas = summary.turns.asReversed().map { it.contextDeltaTokens.toLong() },
            totalAssistantTurns = summary.assistantTurnCount,
        )
    }

    DshSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            DshCardHeader(
                title = "上下文窗口水位",
                symbol = MiuixIcons.Symbol.Layers,
                trailing = {
                    val limitLabel = summary.contextWindowTokens?.let { "上限 ${formatInspectorTokens(it.toLong())} · " }.orEmpty()
                    Text(
                        text = "$limitLabel$pressureTag",
                        style = MiuixTheme.textStyles.footnote2.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            fontFeatureSettings = "tnum",
                        ),
                        color = pressureColor,
                        maxLines = 1,
                    )
                },
            )

            // 240° 弧形燃油表仪表盘
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(114.dp),
                contentAlignment = Alignment.Center,
            ) {
                val sweepRatio = windowRatio ?: if (summary.latestContextTokens > 0) 0.35f else 0f
                Canvas(modifier = Modifier.size(116.dp)) {
                    val strokePx = 11.dp.toPx()
                    val inset = strokePx / 2f
                    val arcSize = Size(size.width - strokePx, size.height - strokePx)
                    val topLeft = Offset(inset, inset)
                    drawArc(
                        color = trackColor,
                        startAngle = 150f,
                        sweepAngle = 240f,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = strokePx, cap = StrokeCap.Round),
                    )
                    if (sweepRatio > 0f) {
                        drawArc(
                            color = pressureColor,
                            startAngle = 150f,
                            sweepAngle = (240f * sweepRatio.coerceIn(0.02f, 1f)),
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = Stroke(width = strokePx, cap = StrokeCap.Round),
                        )
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = formatInspectorTokens(summary.latestContextTokens.toLong()),
                        style = MiuixTheme.textStyles.title2.copy(
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = windowRatio?.let { "已用 ${(it * 100f).roundToInt()}%" } ?: "当前实测水位",
                        style = MiuixTheme.textStyles.footnote2.copy(
                            fontWeight = FontWeight.Medium,
                            fontFeatureSettings = "tnum",
                        ),
                        color = pressureColor,
                    )
                }
            }

            // 单行剩余可聊轮次预测条
            runwayEstimate?.let { estimate ->
                val remainingTurns = estimate.estimatedRemainingTurns
                val hasRunwayData = remainingTurns != null && estimate.avgTokensPerTurn > 0L
                val isWarning = hasRunwayData && remainingTurns <= 3
                val isNeutral = !estimate.alreadyOverThreshold && !hasRunwayData
                val noticeColor = when {
                    estimate.alreadyOverThreshold -> red
                    isWarning -> orange
                    isNeutral -> MiuixTheme.colorScheme.onSurfaceVariantSummary
                    else -> green
                }
                val noticeText = when {
                    estimate.alreadyOverThreshold -> "已达 85% 自动压缩阈值，建议立即压缩"
                    isWarning -> "距自动压缩仅余约 $remainingTurns 轮（+${formatInspectorTokens(estimate.avgTokensPerTurn)}/轮）"
                    hasRunwayData -> "约还可聊 $remainingTurns 轮 · 均增 +${formatInspectorTokens(estimate.avgTokensPerTurn)}/轮"
                    else -> "开始对话后自动测算剩余可聊轮次"
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (isNeutral) trackColor else noticeColor.copy(alpha = if (isDark) 0.14f else 0.08f),
                        )
                        .border(
                            width = 0.8.dp,
                            color = if (isNeutral) cardBorder else noticeColor.copy(alpha = if (isDark) 0.35f else 0.24f),
                            shape = RoundedCornerShape(8.dp),
                        )
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = noticeText,
                        style = MiuixTheme.textStyles.footnote2.copy(
                            fontSize = 11.sp,
                            fontFeatureSettings = "tnum",
                        ),
                        color = noticeColor,
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = if (isNeutral) TextAlign.Center else TextAlign.Start,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            ContextWindowReserveTrackBar(
                latestContextTokens = summary.latestContextTokens,
                contextWindowTokens = summary.contextWindowTokens,
            )

            // 本轮四段比例条 + 严格 2x2 等宽细边小格
            DshSegmentedBar(
                slices = listOf(
                    DshBarSlice("未命中", summary.latestUncachedInput.toFloat(), primary),
                    DshBarSlice("命中", summary.latestCachedRead.toFloat(), green),
                    DshBarSlice("写入", summary.latestCacheWrite.toFloat(), orange),
                    DshBarSlice("输出", summary.latestOutput.toFloat(), cyan),
                ),
                height = 7.dp,
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    WaterLevelStatCell("未命中输入", formatInspectorTokens(summary.latestUncachedInput.toLong()), primary, Modifier.weight(1f))
                    WaterLevelStatCell("缓存命中", formatInspectorTokens(summary.latestCachedRead.toLong()), green, Modifier.weight(1f))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    WaterLevelStatCell("缓存写入", formatInspectorTokens(summary.latestCacheWrite.toLong()), orange, Modifier.weight(1f))
                    WaterLevelStatCell("本轮输出", formatInspectorTokens(summary.latestOutput.toLong()), cyan, Modifier.weight(1f))
                }
            }

            // 全宽一键压缩按钮
            val enabled = canCompact && !isCompacting
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (enabled) primary else trackColor)
                    .border(
                        width = if (enabled) 0.dp else 0.8.dp,
                        color = if (enabled) Color.Transparent else cardBorder,
                        shape = RoundedCornerShape(10.dp),
                    )
                    .clickable(enabled = enabled, role = Role.Button, onClick = onCompactClick)
                    .padding(vertical = 10.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Compress),
                    contentDescription = null,
                    tint = if (enabled) Color.White else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (isCompacting) "正在压缩上下文…" else "一键压缩上下文",
                    style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.SemiBold),
                    color = if (enabled) Color.White else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
    }
}

@Composable
private fun WaterLevelStatCell(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(DshPalette.cardSubtleBackground())
            .border(0.7.dp, DshPalette.cardBorder(), RoundedCornerShape(8.dp))
            .padding(horizontal = 9.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(accent),
            )
            Text(
                text = label,
                style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp),
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 1,
            )
        }
        Text(
            text = value,
            style = MiuixTheme.textStyles.footnote1.copy(
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                fontFeatureSettings = "tnum",
            ),
            color = MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

@Composable
internal fun ContextWindowReserveTrackBar(
    latestContextTokens: Int,
    contextWindowTokens: Int?,
) {
    val window = contextWindowTokens?.takeIf { it > 0 } ?: return
    val usedRatio = (latestContextTokens.toFloat() / window.toFloat()).coerceIn(0f, 1f)
    val triggerTokens = (window * AUTO_COMPACTION_TRIGGER_RATIO).toLong()
    val remainToCompact = (triggerTokens - latestContextTokens).coerceAtLeast(0L)
    val green = DshPalette.green()
    val orange = DshPalette.orange()
    val red = DshPalette.red()
    val fillColor = when {
        usedRatio >= AUTO_COMPACTION_TRIGGER_RATIO -> red
        usedRatio >= 0.55f -> orange
        else -> green
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(DshPalette.cardSubtleBackground())
                .border(0.7.dp, DshPalette.cardBorder(), RoundedCornerShape(999.dp)),
        ) {
            if (usedRatio > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(usedRatio.coerceAtLeast(0.02f))
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(999.dp))
                        .background(fillColor),
                )
            }
            // 85% 安全预留警戒刻度线
            Box(
                modifier = Modifier
                    .fillMaxWidth(AUTO_COMPACTION_TRIGGER_RATIO)
                    .fillMaxHeight(),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Box(
                    modifier = Modifier
                        .width(1.5.dp)
                        .fillMaxHeight()
                        .background(red.copy(alpha = 0.85f)),
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "距 85% 自动压缩余 ${formatInspectorTokens(remainToCompact)}",
                style = MiuixTheme.textStyles.footnote2.copy(
                    fontSize = 10.5.sp,
                    fontFeatureSettings = "tnum",
                ),
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Text(
                text = "预留 15%",
                style = MiuixTheme.textStyles.footnote2.copy(
                    fontSize = 10.5.sp,
                    fontFeatureSettings = "tnum",
                ),
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}
