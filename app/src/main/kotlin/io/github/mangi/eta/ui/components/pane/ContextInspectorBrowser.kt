package io.github.mangi.eta.ui.components.pane

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.data.repository.ContextPinAndPruneRepository
import io.github.mangi.eta.ui.components.DshCardHeader
import io.github.mangi.eta.ui.components.DshPalette
import io.github.mangi.eta.ui.components.DshSurfaceCard
import io.github.mangi.eta.ui.components.DshTagBadge
import io.github.mangi.eta.ui.components.DshThemeCustomizerDialog
import io.github.mangi.eta.ui.components.DshThemeEntryButton
import io.github.mangi.eta.ui.model.AgentChatMessageUi
import io.github.mangi.eta.ui.model.AgentMessageUi
import io.github.mangi.eta.ui.model.ThinkingMessageUi
import io.github.mangi.eta.ui.model.ToolActivityMessageUi
import io.github.mangi.eta.ui.model.ToolActivityStatusUi
import io.github.mangi.eta.ui.model.UserMessageUi
import java.util.Locale
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal enum class BrowserCategoryFilter(val label: String) {
    ALL("全部"), USER("用户提问"), ASSISTANT("助手回复"), THINKING("思维链"), TOOL("工具调用"),
}

private enum class BrowserView { LIST, TREEMAP }

private data class BrowserEntryItem(
    val id: String,
    val category: BrowserCategoryFilter,
    val title: String,
    val badge: String,
    val accentColor: Color,
    val bodyText: String,
    val prunableToolResult: String? = null,
)

internal data class TreemapBlockRect(
    val label: String,
    val weight: Float,
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
)

/** 按最长边递归切分归一化矩形，结果稳定且矩形面积之和等于输入面积。 */
internal fun computeTreemapBlocks(
    items: List<Pair<String, Float>>,
    width: Float,
    height: Float,
): List<TreemapBlockRect> {
    if (width <= 0f || height <= 0f || items.isEmpty()) return emptyList()
    val sorted = items.filter { it.second > 0f && it.second.isFinite() }
        .sortedWith(compareByDescending<Pair<String, Float>> { it.second }.thenBy { it.first })
    if (sorted.isEmpty()) return emptyList()
    val visible = if (sorted.size > 16) {
        sorted.take(16) + ("其余 ${sorted.size - 16} 项" to sorted.drop(16).sumOf { it.second.toDouble() }.toFloat())
    } else sorted

    fun split(list: List<Pair<String, Float>>, left: Float, top: Float, w: Float, h: Float): List<TreemapBlockRect> {
        if (list.isEmpty() || w <= 0f || h <= 0f) return emptyList()
        if (list.size == 1) return listOf(TreemapBlockRect(list[0].first, list[0].second, left, top, w, h))
        val total = list.sumOf { it.second.toDouble() }.toFloat()
        val target = total / 2f
        var bestIndex = 1
        var bestDistance = Float.POSITIVE_INFINITY
        var accumulated = 0f
        list.forEachIndexed { index, item ->
            if (index > 0 && kotlin.math.abs(accumulated - target) < bestDistance) {
                bestIndex = index
                bestDistance = kotlin.math.abs(accumulated - target)
            }
            accumulated += item.second
        }
        val first = list.take(bestIndex)
        val second = list.drop(bestIndex)
        val ratio = first.sumOf { it.second.toDouble() }.toFloat() / total
        return if (w >= h) {
            val firstWidth = w * ratio
            split(first, left, top, firstWidth, h) + split(second, left + firstWidth, top, w - firstWidth, h)
        } else {
            val firstHeight = h * ratio
            split(first, left, top, w, firstHeight) + split(second, left, top + firstHeight, w, h - firstHeight)
        }
    }
    return split(visible, 0f, 0f, width, height)
}

@Composable
internal fun ContextBrowserSheetDialog(
    show: Boolean,
    messages: List<AgentChatMessageUi>,
    conversationId: String? = null,
    onDismiss: () -> Unit,
) {
    if (!show) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val revision by ContextPinAndPruneRepository.revisionFlow.collectAsStateWithLifecycle()
    val primary = DshPalette.blue()
    val green = DshPalette.green()
    val error = DshPalette.red()
    val orange = DshPalette.orange()
    val cyan = DshPalette.cyan()
    val purple = DshPalette.purple()
    val search = rememberTextFieldState("")
    var category by remember { mutableStateOf(BrowserCategoryFilter.ALL) }
    var query by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf<String?>(null) }
    var view by remember { mutableStateOf(BrowserView.LIST) }
    var selectedLabel by remember { mutableStateOf<String?>(null) }
    var showThemeCustomizer by remember { mutableStateOf(false) }
    var statusTip by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(search) { snapshotFlow { search.text.toString() }.distinctUntilChanged().collect { query = it } }

    val pinnedIds = remember(conversationId, revision) {
        ContextPinAndPruneRepository.loadPins(context, conversationId).mapTo(mutableSetOf()) { it.messageId }
    }
    val prunedMap = remember(conversationId, revision) {
        ContextPinAndPruneRepository.loadPrunedSummaries(context, conversationId)
    }

    val entries = remember(messages, prunedMap) {
        messages.mapNotNull { message ->
            when (message) {
                is UserMessageUi -> BrowserEntryItem(message.id, BrowserCategoryFilter.USER, "用户消息", "${message.content.length} 字", primary, message.content)
                is AgentMessageUi -> BrowserEntryItem(message.id, BrowserCategoryFilter.ASSISTANT, "助手回复", message.usage?.outputTokens?.let { "$it token" } ?: "${message.content.length} 字", cyan, message.content)
                is ThinkingMessageUi -> BrowserEntryItem(message.id, BrowserCategoryFilter.THINKING, "深度思考", "${message.content.length} 字", purple, message.content)
                is ToolActivityMessageUi -> {
                    val ok = message.status == ToolActivityStatusUi.Success
                    val effectiveResult = prunedMap[message.id] ?: message.resultSummary
                    val rawResult = message.resultSummary.orEmpty()
                    val canPrune = prunedMap[message.id] == null && rawResult.length >= 160 && !rawResult.startsWith("[已手动裁剪")
                    BrowserEntryItem(
                        id = message.id,
                        category = BrowserCategoryFilter.TOOL,
                        title = message.toolName,
                        badge = if (prunedMap[message.id] != null) "已裁剪" else if (ok) "完成" else message.status.name,
                        accentColor = if (ok) orange else error,
                        bodyText = buildString {
                            message.command?.takeIf { it.isNotBlank() }?.let { appendLine("命令：$it") }
                            if (message.argumentsSummary.isNotBlank()) appendLine("参数：${message.argumentsSummary}")
                            effectiveResult?.takeIf { it.isNotBlank() }?.let { append("结果：$it") }
                        }.ifBlank { "无摘要参数" },
                        prunableToolResult = rawResult.takeIf { canPrune },
                    )
                }
                else -> null
            }
        }.asReversed()
    }
    val filtered = remember(entries, category, query) {
        val q = query.trim().lowercase(Locale.US)
        entries.filter { (category == BrowserCategoryFilter.ALL || it.category == category) && (q.isEmpty() || it.title.lowercase(Locale.US).contains(q) || it.bodyText.lowercase(Locale.US).contains(q)) }
    }
    val totalWeight = filtered.sumOf { contextWeight(it).toDouble() }.toFloat().coerceAtLeast(1f)

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(MiuixTheme.colorScheme.background).statusBarsPadding().navigationBarsPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text("上下文浏览器", style = MiuixTheme.textStyles.title4, color = MiuixTheme.colorScheme.onSurface)
                    val pinText = if (pinnedIds.isNotEmpty()) " · 已锚定 ${pinnedIds.size} 项" else ""
                    Text(statusTip ?: "共 ${entries.size} 条上下文条目$pinText", style = MiuixTheme.textStyles.footnote2, color = if (statusTip != null) green else MiuixTheme.colorScheme.onSurfaceVariantSummary)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    DshThemeEntryButton(onClick = { showThemeCustomizer = true }, compact = true)
                    DshTagBadge("列表", primary, selected = view == BrowserView.LIST) { view = BrowserView.LIST }
                    DshTagBadge("树图", purple, selected = view == BrowserView.TREEMAP) { view = BrowserView.TREEMAP }
                    DshTagBadge("关闭", MiuixTheme.colorScheme.onSurfaceVariantSummary, onClick = onDismiss)
                }
            }
            if (view == BrowserView.LIST) {
                BrowserSearchBar(search, primary)
                BrowserCategoryBar(entries, category, primary) { category = it }
                LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(filtered, key = { it.id }) { item ->
                        BrowserListCard(
                            item = item,
                            open = expanded == item.id,
                            ratio = contextWeight(item) / totalWeight,
                            pinned = item.id in pinnedIds,
                            onTogglePin = {
                                val added = ContextPinAndPruneRepository.togglePin(context, conversationId, item.id, "${item.title}: ${item.bodyText}")
                                statusTip = if (added) "已锚定：压缩时保留关键要点" else "已取消锚定"
                            },
                            onPruneTool = item.prunableToolResult?.let { raw ->
                                {
                                    scope.launch {
                                        val out = ContextPinAndPruneRepository.pruneToolResult(context, conversationId, item.id, item.title, raw)
                                        statusTip = "已裁剪工具输出，节省约 ${out.savedChars} 字符"
                                    }
                                }
                            },
                            onClick = { expanded = if (expanded == item.id) null else item.id },
                        )
                    }
                }
            } else {
                TreemapBrowser(
                    entries = filtered,
                    totalWeight = totalWeight,
                    selectedLabel = selectedLabel,
                    pinnedIds = pinnedIds,
                    onTogglePin = { item ->
                        val added = ContextPinAndPruneRepository.togglePin(context, conversationId, item.id, "${item.title}: ${item.bodyText}")
                        statusTip = if (added) "已锚定：压缩时保留关键要点" else "已取消锚定"
                    },
                    onPruneTool = { item ->
                        val raw = item.prunableToolResult ?: return@TreemapBrowser
                        scope.launch {
                            val out = ContextPinAndPruneRepository.pruneToolResult(context, conversationId, item.id, item.title, raw)
                            statusTip = "已裁剪工具输出，节省约 ${out.savedChars} 字符"
                        }
                    },
                    modifier = Modifier.fillMaxWidth().weight(1f),
                ) { selectedLabel = it }
            }
        }
        DshThemeCustomizerDialog(visible = showThemeCustomizer, onDismiss = { showThemeCustomizer = false })
    }
}

private fun contextWeight(item: BrowserEntryItem): Float = item.bodyText.length.coerceAtLeast(1).toFloat()

@Composable
private fun BrowserSearchBar(search: TextFieldState, primary: Color) {
    Row(Modifier.fillMaxWidth().background(MiuixTheme.colorScheme.surfaceContainer, RoundedCornerShape(8.dp)).padding(9.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("搜索  ", color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        Box(Modifier.weight(1f)) {
            if (search.text.isEmpty()) Text("筛选提问、工具名称或上下文正文…", color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            BasicTextField(state = search, lineLimits = TextFieldLineLimits.SingleLine, textStyle = MiuixTheme.textStyles.footnote1.copy(color = MiuixTheme.colorScheme.onSurface), modifier = Modifier.fillMaxWidth())
        }
        if (search.text.isNotEmpty()) DshTagBadge("清空", primary) { search.setTextAndPlaceCursorAtEnd("") }
    }
}

@Composable
private fun BrowserCategoryBar(entries: List<BrowserEntryItem>, category: BrowserCategoryFilter, primary: Color, onChange: (BrowserCategoryFilter) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        BrowserCategoryFilter.entries.forEach { item ->
            val count = if (item == BrowserCategoryFilter.ALL) entries.size else entries.count { it.category == item }
            DshTagBadge("${item.label} ($count)", if (category == item) primary else MiuixTheme.colorScheme.onSurfaceVariantSummary, selected = category == item) { onChange(item) }
        }
    }
}

@Composable
private fun BrowserListCard(
    item: BrowserEntryItem,
    open: Boolean,
    ratio: Float,
    pinned: Boolean,
    onTogglePin: () -> Unit,
    onPruneTool: (() -> Unit)?,
    onClick: () -> Unit,
) {
    DshSurfaceCard(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(item.title, style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.SemiBold, fontFamily = if (item.category == BrowserCategoryFilter.TOOL) FontFamily.Monospace else FontFamily.Default), color = MiuixTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            DshTagBadge(item.badge, item.accentColor)
        }
        Spacer(Modifier.height(7.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(3.dp)).background(item.accentColor.copy(alpha = 0.14f))) {
                Box(Modifier.fillMaxWidth(ratio.coerceIn(0.01f, 1f)).height(4.dp).background(item.accentColor, RoundedCornerShape(3.dp)))
            }
            Spacer(Modifier.width(8.dp))
            Text("${(ratio * 100f).formatPercent()}%", style = MiuixTheme.textStyles.footnote2, color = item.accentColor)
        }
        Spacer(Modifier.height(6.dp))
        Text(item.bodyText.ifBlank { "（空内容）" }, style = MiuixTheme.textStyles.footnote2.copy(fontFamily = if (item.category == BrowserCategoryFilter.TOOL) FontFamily.Monospace else FontFamily.Default, lineHeight = 16.sp), color = MiuixTheme.colorScheme.onSurface, maxLines = if (open) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis)
        if (open || pinned || onPruneTool != null) {
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DshTagBadge(
                    text = if (pinned) "已锚定保护" else "Pin 保护",
                    color = if (pinned) DshPalette.green() else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    selected = pinned,
                    onClick = onTogglePin,
                )
                if (onPruneTool != null) {
                    DshTagBadge(
                        text = "裁剪结果瘦身",
                        color = DshPalette.orange(),
                        onClick = onPruneTool,
                    )
                }
            }
        }
    }
}

@Composable
private fun TreemapBrowser(
    entries: List<BrowserEntryItem>,
    totalWeight: Float,
    selectedLabel: String?,
    pinnedIds: Set<String>,
    onTogglePin: (BrowserEntryItem) -> Unit,
    onPruneTool: (BrowserEntryItem) -> Unit,
    modifier: Modifier,
    onSelect: (String) -> Unit,
) {
    val blocks = remember(entries) { computeTreemapBlocks(entries.map { it.title to contextWeight(it) }, 1f, 1f) }
    val colors = listOf(DshPalette.cyan(), DshPalette.purple(), DshPalette.orange(), DshPalette.green(), DshPalette.red())
    val selected = entries.firstOrNull { it.title == selectedLabel }
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            DshSurfaceCard(Modifier.fillMaxWidth()) {
                DshCardHeader("Treemap 矩阵树图", trailing = { DshTagBadge("${entries.size} 项", DshPalette.cyan()) })
                Spacer(Modifier.height(10.dp))
                BoxWithConstraints(Modifier.fillMaxWidth().height(250.dp).clip(RoundedCornerShape(8.dp)).background(MiuixTheme.colorScheme.surfaceContainer)) {
                    blocks.forEachIndexed { index, block ->
                        val item = entries.firstOrNull { it.title == block.label }
                        val color = item?.accentColor ?: colors[index % colors.size]
                        val chosen = selectedLabel == block.label
                        Box(Modifier.offset(maxWidth * block.left, 250.dp * block.top).size(maxWidth * block.width, 250.dp * block.height).padding(1.dp).clip(RoundedCornerShape(5.dp)).background(color.copy(alpha = if (chosen) 0.42f else 0.22f)).border(if (chosen) 2.dp else 1.dp, color, RoundedCornerShape(5.dp)).clickable { onSelect(block.label) }.padding(7.dp)) {
                            val percent = block.weight / totalWeight * 100f
                            if (block.width * block.height >= 0.055f) {
                                Column {
                                    Text(block.label, color = MiuixTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.SemiBold))
                                    Text("${percent.formatPercent()}%", color = color, style = MiuixTheme.textStyles.footnote2)
                                    Text("约 ${block.weight.toInt()} 字 / token", color = MiuixTheme.colorScheme.onSurfaceVariantSummary, style = MiuixTheme.textStyles.footnote2, maxLines = 1)
                                }
                            } else Text("${block.label.take(6)} ${percent.formatPercent()}%", color = MiuixTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MiuixTheme.textStyles.footnote2)
                        }
                    }
                }
            }
        }
        if (selected != null) item {
            TreeSelectionCard(
                item = selected,
                percentage = contextWeight(selected) / totalWeight * 100f,
                pinned = selected.id in pinnedIds,
                onTogglePin = { onTogglePin(selected) },
                onPruneTool = selected.prunableToolResult?.let { { onPruneTool(selected) } },
            )
        }
        else if (selectedLabel != null) item {
            val rest = entries.filterNot { it.title == selectedLabel }
            TreeSelectionCard(BrowserEntryItem("remainder", BrowserCategoryFilter.ALL, selectedLabel, "聚合", DshPalette.purple(), rest.joinToString("\n\n") { it.bodyText }), rest.sumOf { contextWeight(it).toDouble() }.toFloat() / totalWeight * 100f, pinned = false, onTogglePin = null, onPruneTool = null)
        }
    }
}

@Composable
private fun TreeSelectionCard(
    item: BrowserEntryItem,
    percentage: Float,
    pinned: Boolean,
    onTogglePin: (() -> Unit)?,
    onPruneTool: (() -> Unit)?,
) {
    val context = LocalContext.current
    DshSurfaceCard(Modifier.fillMaxWidth()) {
        DshCardHeader("选中条目详情", trailing = {
            DshTagBadge("复制正文", item.accentColor) {
                val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("上下文条目", item.bodyText))
            }
        })
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DshTagBadge(item.category.label, item.accentColor)
            DshTagBadge("占用 ${percentage.formatPercent()}%", item.accentColor)
            if (onTogglePin != null) {
                DshTagBadge(if (pinned) "已锚定" else "Pin 保护", if (pinned) DshPalette.green() else MiuixTheme.colorScheme.onSurfaceVariantSummary, selected = pinned, onClick = onTogglePin)
            }
            if (onPruneTool != null) {
                DshTagBadge("裁剪瘦身", DshPalette.orange(), onClick = onPruneTool)
            }
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().height(190.dp).background(MiuixTheme.colorScheme.surfaceContainer, RoundedCornerShape(7.dp)).padding(10.dp)) {
            androidx.compose.foundation.text.BasicText(item.bodyText.ifBlank { "（空内容）" }, Modifier.fillMaxSize().verticalScroll(rememberScrollState()), style = MiuixTheme.textStyles.footnote2.copy(lineHeight = 17.sp, color = MiuixTheme.colorScheme.onSurface))
        }
    }
}

private fun Float.formatPercent(): String = String.format(Locale.US, "%.1f", this)
