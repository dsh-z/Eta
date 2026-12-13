package io.github.mangi.eta.ui.components.pane

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.ui.components.DshCardHeader
import io.github.mangi.eta.ui.components.DshPalette
import io.github.mangi.eta.ui.components.DshSurfaceCard
import io.github.mangi.eta.ui.components.DshTagBadge
import kotlin.math.abs
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun ContextDeltaBarChart(turns: List<ContextTurnSnapshot>) {
    val chronological = remember(turns) { turns.take(16).asReversed() }
    if (chronological.isEmpty()) return
    var selected by remember(chronological) { mutableStateOf(chronological.lastIndex) }
    var mode by remember(chronological) { mutableStateOf(false) }
    val active = chronological[selected.coerceIn(0, chronological.lastIndex)]
    val maxValue = if (mode) chronological.maxOfOrNull { abs(it.contextDeltaTokens) }?.coerceAtLeast(1) ?: 1 else chronological.maxOfOrNull { it.contextTokens }?.coerceAtLeast(1) ?: 1
    val upColor = DshPalette.orange()
    val downColor = DshPalette.green()
    val subtleBg = DshPalette.cardSubtleBackground()
    val divider = DshPalette.dividerColor()

    DshSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DshCardHeader(
                title = if (mode) "上下文净变化" else "上下文累计总量",
                trailing = {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    DshTagBadge("总量", DshPalette.cyan(), selected = !mode, onClick = { mode = false })
                    DshTagBadge("变化", DshPalette.orange(), selected = mode, onClick = { mode = true })
                    val deltaText = if (mode && active.contextDeltaTokens >= 0) {
                        "+${formatInspectorTokens(active.contextDeltaTokens.toLong())}"
                    } else if (mode) {
                        "-${formatInspectorTokens(abs(active.contextDeltaTokens).toLong())}"
                    } else {
                        formatInspectorTokens(active.contextTokens.toLong())
                    }
                    DshTagBadge(
                        text = "第 ${active.turnNumber} 轮 · $deltaText",
                        color = if (mode && active.contextDeltaTokens < 0) downColor else upColor,
                    )
                    }
                },
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(72.dp),
            ) {
                // 中线参考
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(0.7.dp)
                        .align(Alignment.Center)
                        .background(divider),
                )
                Row(
                    modifier = Modifier.fillMaxWidth().fillMaxHeight(),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    chronological.forEachIndexed { index, item ->
                        val delta = item.contextDeltaTokens
                        val value = if (mode) delta else item.contextTokens
                        val barH = (30f * abs(value).toFloat() / maxValue).coerceAtLeast(3f)
                        val isSelected = index == selected
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(4.dp))
                                .background(if (isSelected) subtleBg else androidx.compose.ui.graphics.Color.Transparent)
                                .clickable { selected = index },
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                contentAlignment = Alignment.BottomCenter,
                            ) {
                                if (!mode || delta >= 0) {
                                    Box(
                                        modifier = Modifier
                                            .width(8.dp)
                                            .height(barH.dp)
                                            .clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp))
                                            .background(upColor.copy(alpha = if (isSelected) 1f else 0.72f)),
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                contentAlignment = Alignment.TopCenter,
                            ) {
                                if (mode && delta < 0) {
                                    Box(
                                        modifier = Modifier
                                            .width(8.dp)
                                            .height(barH.dp)
                                            .clip(RoundedCornerShape(bottomStart = 3.dp, bottomEnd = 3.dp))
                                            .background(downColor.copy(alpha = if (isSelected) 1f else 0.72f)),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(7.dp)).background(subtleBg).padding(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text("第 ${active.turnNumber} 轮步骤摘要与增量 Diff", style = MiuixTheme.textStyles.footnote2.copy(fontWeight = FontWeight.SemiBold), color = MiuixTheme.colorScheme.onSurface)
                Text("User  · ${active.userPreview.ifBlank { "—" }}", style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.5.sp), color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text("In      · ${active.inPreview.ifBlank { "—" }}", style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.5.sp), color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text("Response · ${active.responsePreview.ifBlank { "—" }}", style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.5.sp), color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                val diffParts = buildList {
                    if (active.userCharsDelta > 0) add("提问 +${active.userCharsDelta}字")
                    if (active.toolResultCharsDelta > 0) add("工具回传 +${active.toolResultCharsDelta}字")
                    if (active.outputCharsDelta > 0) add("回复 +${active.outputCharsDelta}字")
                    active.turnCacheHitRatio?.let { add("缓存命中 ${(it * 100f).roundToInt()}%") }
                }
                if (diffParts.isNotEmpty() || active.stepToolNames.isNotEmpty()) {
                    val toolPart = if (active.stepToolNames.isNotEmpty()) " · 工具: ${active.stepToolNames.joinToString(", ")}" else ""
                    Text(
                        text = "${diffParts.joinToString(" · ")}$toolPart",
                        style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp, fontFeatureSettings = "tnum"),
                        color = DshPalette.blue(),
                        maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ContextTimelineFilterBar(
    summary: ContextInspectorSummary,
    selected: Int,
    onSelected: (Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "上下文演化时间线",
                style = MiuixTheme.textStyles.body2.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                color = MiuixTheme.colorScheme.onSurface,
            )
            Text(
                text = "${summary.assistantTurnCount} 轮 · 压缩 ${summary.compactionCount} 次",
                style = MiuixTheme.textStyles.footnote2.copy(
                    fontSize = 11.sp,
                    fontFeatureSettings = "tnum",
                ),
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val labels = listOf(
                "全部 (${summary.turns.size})",
                "对话 (${summary.turns.count { !it.isCompactionEvent }})",
                "压缩 (${summary.compactionCount})",
            )
            labels.forEachIndexed { index, label ->
                val active = selected == index
                DshTagBadge(
                    text = label,
                    color = if (active) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    selected = active,
                    onClick = { onSelected(index) },
                )
            }
        }
    }
}

@Composable
internal fun ContextTimelineNodeCard(
    turn: ContextTurnSnapshot,
    peakContext: Int,
    isFirst: Boolean,
    isLast: Boolean,
) {
    val accent = if (turn.isCompactionEvent) DshPalette.green() else MiuixTheme.colorScheme.primary
    val ratio = (turn.contextTokens.toFloat() / peakContext.coerceAtLeast(1)).coerceIn(0.04f, 1f)
    val upColor = DshPalette.orange()
    val downColor = DshPalette.green()

    DshSurfaceCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 10.dp,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (turn.isCompactionEvent) "上下文压缩完成" else "第 ${turn.turnNumber} 轮 · ${turn.stepCount} 步",
                    style = MiuixTheme.textStyles.footnote1.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                    color = accent,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (turn.contextDeltaTokens != 0) {
                        val deltaLabel = if (turn.contextDeltaTokens > 0) {
                            "+${formatInspectorTokens(turn.contextDeltaTokens.toLong())}"
                        } else {
                            "↓${formatInspectorTokens(abs(turn.contextDeltaTokens).toLong())}"
                        }
                        DshTagBadge(
                            text = deltaLabel,
                            color = if (turn.contextDeltaTokens > 0) upColor else downColor,
                        )
                    }
                    turn.decodeTps?.let { tps ->
                        DshTagBadge(
                            text = "${tps.roundToInt()}/s",
                            color = MiuixTheme.colorScheme.primary,
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(DshPalette.cardSubtleBackground())
                    .border(0.5.dp, DshPalette.cardBorder(), RoundedCornerShape(999.dp)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(ratio)
                        .fillMaxHeight()
                        .background(accent),
                )
            }
            Text(
                text = "上下文 ${formatInspectorTokens(turn.contextTokens.toLong())} · 输出 ${formatInspectorTokens(turn.outputTokens.toLong())}",
                style = MiuixTheme.textStyles.footnote2.copy(
                    fontSize = 11.sp,
                    fontFeatureSettings = "tnum",
                ),
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}
