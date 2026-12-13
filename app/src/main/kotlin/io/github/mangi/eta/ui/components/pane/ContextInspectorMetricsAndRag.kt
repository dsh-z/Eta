package io.github.mangi.eta.ui.components.pane

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.data.repository.RagDocumentSummary
import io.github.mangi.eta.ui.components.DshBarSlice
import io.github.mangi.eta.ui.components.DshCardHeader
import io.github.mangi.eta.ui.components.DshPalette
import io.github.mangi.eta.ui.components.DshSegmentedBar
import io.github.mangi.eta.ui.components.DshSurfaceCard
import io.github.mangi.eta.ui.components.DshTagBadge
import java.util.Locale
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.DigitalStatistics
import top.yukonga.miuix.kmp.icon.symbol.MemoryFunction
import top.yukonga.miuix.kmp.icon.symbol.Router
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun SessionMetricsAndToolsCard(
    summary: ContextInspectorSummary,
    onOpenBrowser: () -> Unit,
    onOpenUsageDashboard: () -> Unit,
    onOpenModelArena: () -> Unit,
) {
    val primary = MiuixTheme.colorScheme.primary
    val cyan = DshPalette.cyan()
    val purple = DshPalette.purple()

    DshSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            DshCardHeader(
                title = "会话效能与结构",
                symbol = MiuixIcons.Symbol.DigitalStatistics,
                trailing = {
                    DshTagBadge(
                        text = "浏览明细",
                        color = primary,
                        onClick = onOpenBrowser,
                    )
                },
            )

            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    InspectorKpiTile(
                        label = "累计消耗",
                        value = formatInspectorTokens(summary.totalSessionTokens),
                        modifier = Modifier.weight(1f),
                    )
                    InspectorKpiTile(
                        label = "缓存命中率",
                        value = summary.cacheHitRatio?.let { "${(it * 100f).roundToInt()}%" } ?: "—",
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    InspectorKpiTile(
                        label = "平均输出速率",
                        value = summary.averageDecodeTps?.let { "${it.roundToInt()}/s" } ?: "—",
                        modifier = Modifier.weight(1f),
                    )
                    InspectorKpiTile(
                        label = "平均首字延迟",
                        value = summary.averageTtftMs?.let { ms ->
                            if (ms >= 1_000L) String.format(Locale.US, "%.1fs", ms / 1_000.0) else "${ms}ms"
                        } ?: "—",
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // 内容来源构成
            val totalChars = (summary.userChars + summary.assistantChars + summary.thinkingChars).coerceAtLeast(1)
            val userPct = (summary.userChars * 100f / totalChars).roundToInt()
            val replyPct = (summary.assistantChars * 100f / totalChars).roundToInt()
            val thinkPct = (summary.thinkingChars * 100f / totalChars).roundToInt()
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "内容来源构成",
                        style = MiuixTheme.textStyles.footnote2.copy(fontWeight = FontWeight.Medium),
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "提问 $userPct% · 回复 $replyPct% · 思考 $thinkPct%",
                        style = MiuixTheme.textStyles.footnote2.copy(
                            fontSize = 10.5.sp,
                            fontFeatureSettings = "tnum",
                        ),
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                DshSegmentedBar(
                    slices = listOf(
                        DshBarSlice("提问", summary.userChars.toFloat(), primary),
                        DshBarSlice("回复", summary.assistantChars.toFloat(), cyan),
                        DshBarSlice("思考", summary.thinkingChars.toFloat(), purple),
                    ),
                    height = 6.dp,
                )
            }

            // 底部对称双入口（纯色细边，无玻璃特效）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                InspectorActionButton(
                    text = "用量看板",
                    symbol = MiuixIcons.Symbol.DigitalStatistics,
                    onClick = onOpenUsageDashboard,
                    modifier = Modifier.weight(1f),
                )
                InspectorActionButton(
                    text = "模型对比",
                    symbol = MiuixIcons.Symbol.Router,
                    onClick = onOpenModelArena,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun InspectorKpiTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(DshPalette.cardSubtleBackground())
            .border(0.7.dp, DshPalette.cardBorder(), RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.5.sp),
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
        )
        Text(
            text = value,
            style = MiuixTheme.textStyles.title4.copy(
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                fontFeatureSettings = "tnum",
            ),
            color = MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

@Composable
private fun InspectorActionButton(
    text: String,
    symbol: VariableSymbol,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(DshPalette.cardBackground())
            .border(1.dp, DshPalette.cardBorder(), RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = rememberSymbolPainter(symbol),
            contentDescription = null,
            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.size(14.dp),
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote2.copy(fontWeight = FontWeight.SemiBold),
            color = MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

@Composable
internal fun LocalRagQuickCard(
    ragDocuments: List<RagDocumentSummary>,
    onManageClick: () -> Unit,
    onToggleDocument: (String, Boolean) -> Unit,
) {
    val enabledCount = ragDocuments.count { it.enabled }
    val blue = DshPalette.blue()
    val green = DshPalette.green()
    val orange = DshPalette.orange()

    DshSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DshCardHeader(
                title = "本地知识库（RAG）",
                symbol = MiuixIcons.Symbol.MemoryFunction,
                trailing = {
                    DshTagBadge(
                        text = "管理",
                        color = blue,
                        onClick = onManageClick,
                    )
                },
            )
            Text(
                text = if (ragDocuments.isEmpty()) "支持导入 TXT / Markdown 离线检索注入" else "已启用 $enabledCount / ${ragDocuments.size} 份",
                style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp),
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            if (ragDocuments.isEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(DshPalette.cardSubtleBackground())
                        .border(0.8.dp, DshPalette.cardBorder(), RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button, onClick = onManageClick)
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "点击导入本地知识库文档",
                        style = MiuixTheme.textStyles.footnote2.copy(fontWeight = FontWeight.Medium),
                        color = blue,
                    )
                }
            } else {
                ragDocuments.take(3).forEach { doc ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(DshPalette.cardSubtleBackground())
                            .border(0.7.dp, DshPalette.cardBorder(), RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                text = doc.title,
                                style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.Medium),
                                color = MiuixTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "${doc.chunkCount} 片段 · ${doc.charCount} 字",
                                    style = MiuixTheme.textStyles.footnote2.copy(
                                        fontSize = 10.5.sp,
                                        fontFeatureSettings = "tnum",
                                    ),
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                                DshTagBadge(
                                    text = when {
                                        !doc.enabled -> "已暂停"
                                        doc.scopedConversationId == null -> "全局"
                                        else -> "仅当前对话"
                                    },
                                    color = if (doc.enabled) green else orange,
                                )
                            }
                        }
                        Switch(
                            checked = doc.enabled,
                            onCheckedChange = { onToggleDocument(doc.id, it) },
                        )
                    }
                }
            }
        }
    }
}
