package io.github.mangi.eta.ui.components.pane

import androidx.compose.foundation.background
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.data.repository.ContextLineageNode
import io.github.mangi.eta.ui.components.DshBarSlice
import io.github.mangi.eta.ui.components.DshCardHeader
import io.github.mangi.eta.ui.components.DshPalette
import io.github.mangi.eta.ui.components.DshSegmentedBar
import io.github.mangi.eta.ui.components.DshSurfaceCard
import io.github.mangi.eta.ui.components.DshTagBadge
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val compositionColors = listOf(
    Color(0xFF64748B), Color(0xFF8B5CF6), Color(0xFF38BDF8), Color(0xFF14B8A6),
    Color(0xFFEC4899), Color(0xFFF59E0B), Color(0xFFEF4444), Color(0xFF22C55E),
)

@Composable
internal fun CurrentContextCompositionCard(composition: List<ContextCompositionSlice>) {
    DshSurfaceCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            DshCardHeader(title = "当前上下文构成 · 8 维")
            DshSegmentedBar(composition.mapIndexed { index, item -> DshBarSlice(item.label, item.tokens.toFloat(), compositionColors[index % compositionColors.size]) }, height = 9.dp)
            composition.chunked(2).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEachIndexed { offset, item ->
                        val index = composition.indexOf(item)
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            Spacer(Modifier.size(7.dp).background(compositionColors[index % compositionColors.size], RoundedCornerShape(2.dp)))
                            Spacer(Modifier.width(5.dp))
                            Text(item.label, Modifier.weight(1f), style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${formatInspectorTokens(item.tokens)} · ${(item.ratio * 100).roundToInt()}%", style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp, fontFeatureSettings = "tnum"), color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                        }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
internal fun ContextFileActivityCard(files: List<ContextFileActivityItem>) {
    var expanded by remember(files) { mutableStateOf(false) }
    DshSurfaceCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DshCardHeader(title = "文件读写活动", trailing = { DshTagBadge("${files.size} 个文件", DshPalette.cyan()) })
            files.take(if (expanded) files.size else 4).forEach { file ->
                Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }, verticalAlignment = Alignment.CenterVertically) {
                    Text(file.displayName.ifBlank { file.path }, Modifier.weight(1f), style = MiuixTheme.textStyles.footnote2.copy(fontFamily = FontFamily.Monospace), color = MiuixTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    DshTagBadge(file.actionLabel, if (file.failedCount > 0) DshPalette.red() else DshPalette.cyan())
                    Text("${file.count} 次", style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp, fontFeatureSettings = "tnum"), color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
            }
            if (files.size > 4) DshTagBadge(if (expanded) "收起" else "展开全部", MiuixTheme.colorScheme.primary, onClick = { expanded = !expanded })
        }
    }
}

@Composable
internal fun ContextCommandExecutionCard(commands: List<ContextCommandExecutionItem>) {
    var expandedId by remember(commands) { mutableStateOf<String?>(null) }
    DshSurfaceCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            DshCardHeader(title = "单会话命令执行", trailing = { DshTagBadge("${commands.size} 条", DshPalette.orange()) })
            commands.forEach { command ->
                Column(Modifier.fillMaxWidth().clickable { expandedId = if (expandedId == command.id) null else command.id }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        DshTagBadge(command.program, MiuixTheme.colorScheme.primary)
                        Spacer(Modifier.width(5.dp))
                        DshTagBadge(if (command.succeeded) "成功" else "失败", if (command.succeeded) DshPalette.green() else DshPalette.red())
                    }
                    Text(command.commandText, style = MiuixTheme.textStyles.footnote2.copy(fontFamily = FontFamily.Monospace), color = MiuixTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (expandedId == command.id) Text("输出：${command.summary}", style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
            }
        }
    }
}

@Composable
internal fun ContextKeyEventsCard(events: List<ContextKeyEventItem>) {
    DshSurfaceCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            DshCardHeader(title = "关键上下文事件流", trailing = { DshTagBadge("${events.size} 个转折", DshPalette.purple()) })
            events.forEach { event ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    DshTagBadge("第 ${event.turnNumber} 轮", if (event.isWarning) DshPalette.red() else DshPalette.purple())
                    Spacer(Modifier.width(7.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(event.title, style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.SemiBold), color = MiuixTheme.colorScheme.onSurface)
                        Text(event.detail, style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ContextLineageCard(
    nodes: List<ContextLineageNode>,
    onSelectConversation: (String) -> Unit,
) {
    DshSurfaceCard(Modifier.fillMaxWidth()) {
        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
            DshCardHeader(title = "对话分支谱系", trailing = { DshTagBadge("${nodes.size} 个分支", DshPalette.indigo()) })
            nodes.forEach { node ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            if (node.isCurrent) DshPalette.cardSubtleBackground() else Color.Transparent,
                            RoundedCornerShape(7.dp),
                        )
                        .clickable(enabled = !node.isCurrent) { onSelectConversation(node.conversationId) }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    DshTagBadge(
                        text = when {
                            node.isCurrent -> "当前"
                            node.isRoot -> "源头"
                            else -> "分支"
                        },
                        color = when {
                            node.isCurrent -> DshPalette.green()
                            node.isRoot -> DshPalette.blue()
                            else -> DshPalette.indigo()
                        },
                        selected = node.isCurrent,
                    )
                    Text(
                        text = node.title,
                        style = MiuixTheme.textStyles.footnote1.copy(fontWeight = if (node.isCurrent) FontWeight.SemiBold else FontWeight.Normal),
                        color = MiuixTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (!node.isCurrent) {
                        Text(
                            text = "切换",
                            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp),
                            color = DshPalette.blue(),
                        )
                    }
                }
            }
        }
    }
}
