package io.github.mangi.eta.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.data.repository.UsageConversationBreakdown
import io.github.mangi.eta.ui.components.DshPalette
import io.github.mangi.eta.ui.components.DshSurfaceCard
import io.github.mangi.eta.ui.components.DshTagBadge
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.StatusSuccess
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.distinctUntilChanged
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal enum class ConversationSortMode {
    RECENT,
    TOKENS,
    CONTEXT,
}

internal enum class ConversationCoverageFilter {
    ALL,
    WITH_TOOLS,
    HIGH_CONTEXT,
}

@Composable
internal fun DshConversationControlsHeader(
    totalMatchCount: Int,
    allConversations: List<UsageConversationBreakdown>,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    selectedDayKey: String?,
    onClearDay: () -> Unit,
    selectedTool: String?,
    onClearTool: () -> Unit,
    selectedSkill: String?,
    onClearSkill: () -> Unit,
    selectedProjectKey: String?,
    onSelectProjectKey: (String?) -> Unit,
    coverageFilter: ConversationCoverageFilter,
    onCoverageFilterChange: (ConversationCoverageFilter) -> Unit,
    sortMode: ConversationSortMode,
    onSortModeChange: (ConversationSortMode) -> Unit,
) {
    val isDark = DshPalette.isDark()
    val primary = MiuixTheme.colorScheme.primary
    var searchFocused by remember { mutableStateOf(false) }
    val searchState = rememberTextFieldState(initialText = searchQuery)

    LaunchedEffect(searchState) {
        snapshotFlow { searchState.text.toString() }
            .distinctUntilChanged()
            .collect { onSearchQueryChange(it) }
    }
    LaunchedEffect(searchQuery) {
        if (searchState.text.toString() != searchQuery) {
            searchState.setTextAndPlaceCursorAtEnd(searchQuery)
        }
    }

    val groupChips = remember(allConversations) {
        val counts = linkedMapOf<String, Pair<String, Int>>()
        allConversations.forEach { conv ->
            val key = conv.projectId ?: "__ungrouped__"
            val name = conv.projectName ?: "独立对话"
            val prev = counts[key]
            counts[key] = name to ((prev?.second ?: 0) + 1)
        }
        counts.entries.map { Triple(it.key, it.value.first, it.value.second) }
            .sortedByDescending { it.third }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(top = 4.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "会话",
                style = MiuixTheme.textStyles.title4.copy(fontWeight = FontWeight.Bold),
                color = MiuixTheme.colorScheme.onSurface,
            )
            DshTagBadge(text = totalMatchCount.toString(), color = primary)

            Spacer(Modifier.weight(1f))

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(MiuixTheme.colorScheme.surfaceContainer)
                    .border(
                        width = 0.6.dp,
                        color = MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.35f),
                        shape = RoundedCornerShape(10.dp),
                    )
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                listOf(
                    ConversationSortMode.RECENT to "最近",
                    ConversationSortMode.TOKENS to "用量",
                    ConversationSortMode.CONTEXT to "上下文",
                ).forEach { (mode, label) ->
                    val active = sortMode == mode
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (active) primary else Color.Transparent)
                            .clickable(role = Role.Tab) { onSortModeChange(mode) }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = label,
                            style = MiuixTheme.textStyles.footnote2.copy(
                                fontSize = 11.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            color = if (active) Color.White else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }
        }

        if (selectedDayKey != null || selectedTool != null || selectedSkill != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (selectedDayKey != null) {
                    FilterDismissChip(
                        label = "日期：$selectedDayKey",
                        color = primary,
                        onDismiss = onClearDay,
                    )
                }
                if (selectedTool != null) {
                    FilterDismissChip(
                        label = "工具：$selectedTool",
                        color = DshPalette.orange(),
                        onDismiss = onClearTool,
                    )
                }
                if (selectedSkill != null) {
                    FilterDismissChip(
                        label = "技能：$selectedSkill",
                        color = DshPalette.green(),
                        onDismiss = onClearSkill,
                    )
                }
            }
        }

        // 带聚焦亮光边框的搜索栏（采用 TextFieldState 新接口）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(13.dp))
                .background(MiuixTheme.colorScheme.surfaceContainer)
                .border(
                    width = if (searchFocused) 1.2.dp else 0.7.dp,
                    color = when {
                        searchFocused -> primary.copy(alpha = 0.75f)
                        isDark -> Color.White.copy(alpha = 0.08f)
                        else -> MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.35f)
                    },
                    shape = RoundedCornerShape(13.dp),
                )
                .padding(horizontal = 11.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = rememberSymbolPainter(MiuixIcons.Symbol.Search),
                contentDescription = null,
                tint = if (searchFocused) primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.size(15.dp),
            )
            Box(modifier = Modifier.weight(1f)) {
                if (searchState.text.isEmpty()) {
                    Text(
                        text = "搜索会话标题、模型或最后消息…",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    state = searchState,
                    lineLimits = androidx.compose.foundation.text.input.TextFieldLineLimits.SingleLine,
                    textStyle = MiuixTheme.textStyles.footnote1.copy(color = MiuixTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(primary),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { searchFocused = it.isFocused },
                )
            }
            if (searchState.text.isNotEmpty()) {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Close1),
                    contentDescription = "清除搜索",
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier
                        .size(14.dp)
                        .clickable(role = Role.Button) { searchState.setTextAndPlaceCursorAtEnd("") },
                )
            }
        }

        // 覆盖筛选（全部 / 含工具 / 高水位）与项目分组筛选胶囊条
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            listOf(
                ConversationCoverageFilter.ALL to "全部分布",
                ConversationCoverageFilter.WITH_TOOLS to "含工具调用",
                ConversationCoverageFilter.HIGH_CONTEXT to "高水位(≥55%)",
            ).forEach { (cov, label) ->
                val count = when (cov) {
                    ConversationCoverageFilter.ALL -> allConversations.size
                    ConversationCoverageFilter.WITH_TOOLS -> allConversations.count { it.usedTools.isNotEmpty() }
                    ConversationCoverageFilter.HIGH_CONTEXT -> allConversations.count { conv ->
                        val win = conv.contextWindowTokens ?: return@count false
                        win > 0 && conv.latestContextTokens.toFloat() / win.toFloat() >= 0.55f
                    }
                }
                if (cov == ConversationCoverageFilter.ALL || count > 0) {
                    GroupFilterChip(
                        label = label,
                        count = count,
                        selected = coverageFilter == cov,
                        onClick = { onCoverageFilterChange(cov) },
                    )
                }
            }

            if (groupChips.size > 1) {
                groupChips.forEach { (key, name, count) ->
                    val selected = selectedProjectKey == key
                    GroupFilterChip(
                        label = name,
                        count = count,
                        selected = selected,
                        onClick = { onSelectProjectKey(if (selected) null else key) },
                    )
                }
            }
        }
    }
}

/**
 * 100% 仿写并增强 dsh-context `OverviewCard`：
 * 最多 2 行标题保护 + 上下文窗口阈值预警着色圆环 + 极简对齐统计表 + 细线分隔的最后用户消息预览。
 */
@Composable
internal fun DshSessionCard(
    conv: UsageConversationBreakdown,
    useCny: Boolean,
    nowMillis: Long,
    onOpen: () -> Unit,
) {
    val primary = MiuixTheme.colorScheme.primary
    val green = DshPalette.green()
    val orange = DshPalette.orange()
    val cyan = DshPalette.cyan()
    val trackColor = MiuixTheme.colorScheme.surfaceContainerHighest

    val occupancyRatio = conv.contextWindowTokens?.takeIf { it > 0 && conv.latestContextTokens > 0 }?.let { win ->
        (conv.latestContextTokens.toFloat() / win.toFloat()).coerceIn(0f, 1f)
    }
    val occupancyLabel = occupancyRatio?.let { String.format(Locale.US, "%.1f%%", it * 100f) }
    val occupancyColor = when {
        occupancyRatio == null -> MiuixTheme.colorScheme.onSurfaceVariantSummary
        occupancyRatio >= 0.80f -> StatusError
        occupancyRatio >= 0.55f -> orange
        else -> StatusSuccess
    }

    val ringSegments = listOf(
        Triple("in", primary, conv.latestUncachedInput.toFloat()),
        Triple("cached", green, conv.latestCachedRead.toFloat()),
        Triple("write", orange, conv.latestCacheWrite.toFloat()),
        Triple("out", cyan, conv.latestOutput.toFloat()),
    ).filter { it.third > 0f }.ifEmpty {
        listOf(
            Triple("in", primary, conv.inputTokens.toFloat()),
            Triple("out", cyan, conv.outputTokens.toFloat()),
        )
    }

    val costLabel = when {
        conv.isFreeChannel -> stringResource(R.string.usage_free_tag)
        conv.hasPricing -> formatCurrency(conv.estimatedUsd, useCny = useCny)
        else -> stringResource(R.string.usage_unpriced_tag)
    }

    val createdDateLabel = remember(conv.createdAt) {
        if (conv.createdAt > 0L) {
            SimpleDateFormat("MM-dd", Locale.US).format(Date(conv.createdAt))
        } else ""
    }

    DshSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(bottom = 10.dp)
            .clickable(role = Role.Button, onClick = onOpen),
        cornerRadius = 18.dp,
        contentPadding = PaddingValues(13.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // 第一行：最多 2 行标题 + 右侧时间与日期 + 箭头
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    text = conv.title,
                    style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold),
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = formatRelativeTime(conv.updatedAt, nowMillis),
                        style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp),
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    if (createdDateLabel.isNotEmpty()) {
                        Text(
                            text = createdDateLabel,
                            style = MiuixTheme.textStyles.footnote2.copy(
                                fontSize = 9.sp,
                                fontFeatureSettings = "tnum",
                            ),
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.72f),
                        )
                    }
                }
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronForward),
                    contentDescription = null,
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier
                        .padding(top = 3.dp)
                        .size(14.dp),
                )
            }

            // 第二行：项目胶囊 + 模型标签
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DshTagBadge(
                    text = conv.projectName ?: "独立对话",
                    color = if (conv.projectName != null) primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                if (conv.modelDisplayName.isNotBlank()) {
                    Text(
                        text = conv.modelDisplayName,
                        style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp),
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            val sessionInput = conv.latestUncachedInput + conv.latestCachedRead + conv.latestCacheWrite
            val sessionCacheRatio = if (sessionInput > 0L) conv.latestCachedRead.toFloat() / sessionInput.toFloat() else 0f
            if (sessionCacheRatio >= 0.40f || conv.totalTokens >= 200_000L) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (sessionCacheRatio >= 0.40f) {
                        DshTagBadge(text = "缓存高效", color = green)
                    }
                    if (conv.totalTokens >= 200_000L) {
                        DshTagBadge(text = "高消耗", color = orange)
                    }
                }
            }

            // 第三行：左侧 Context Donut 环形图 + 右侧三行对齐数据
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DshDonutRing(
                    size = 66.dp,
                    strokeWidth = 7.dp,
                    segments = ringSegments,
                    trackColor = trackColor,
                    centerTop = formatTokenCompact(conv.latestContextTokens.toLong()),
                    centerBottom = occupancyLabel,
                    centerBottomColor = occupancyColor,
                    centerTopSizeSp = 12f,
                    animated = true,
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    SessionMetricLine(
                        label = "轮次",
                        value = "${conv.turnCount} 轮 ${conv.stepCount} 步",
                    )
                    SessionMetricLine(
                        label = "Token 总用量",
                        value = formatTokenCompact(conv.totalTokens),
                    )
                    SessionMetricLine(
                        label = "总预估费用",
                        value = costLabel,
                        valueColor = if (conv.isFreeChannel) green else MiuixTheme.colorScheme.onSurface,
                    )
                }
            }

            // 第四行：顶部细线分隔的最后用户消息预览（仿 overview.css .lc-ov-session-preview）
            if (!conv.lastUserPreview.isNullOrBlank()) {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(0.6.dp)
                            .background(MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.45f)),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "最后消息",
                            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp, fontWeight = FontWeight.Medium),
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Text(
                            text = conv.lastUserPreview,
                            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp),
                            color = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.88f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SessionMetricLine(
    label: String,
    value: String,
    valueColor: Color = MiuixTheme.colorScheme.onSurface,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp),
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Text(
            text = value,
            style = MiuixTheme.textStyles.footnote1.copy(
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                fontFeatureSettings = "tnum",
            ),
            color = valueColor,
        )
    }
}

@Composable
private fun FilterDismissChip(
    label: String,
    color: Color,
    onDismiss: () -> Unit,
) {
    val isDark = DshPalette.isDark()
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(color.copy(alpha = if (isDark) 0.22f else 0.12f))
            .clickable(role = Role.Button, onClick = onDismiss)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote2.copy(fontWeight = FontWeight.SemiBold),
            color = color,
        )
        Icon(
            painter = rememberSymbolPainter(MiuixIcons.Symbol.Close1),
            contentDescription = "清除筛选",
            tint = color,
            modifier = Modifier.size(11.dp),
        )
    }
}

@Composable
private fun GroupFilterChip(
    label: String,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val primary = MiuixTheme.colorScheme.primary
    val isDark = DshPalette.isDark()
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(
                if (selected) primary else MiuixTheme.colorScheme.surfaceContainer,
            )
            .border(
                width = 0.7.dp,
                color = if (selected) primary else MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.35f),
                shape = RoundedCornerShape(999.dp),
            )
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote2.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = if (selected) Color.White else MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
        )
        Text(
            text = count.toString(),
            style = MiuixTheme.textStyles.footnote2.copy(
                fontSize = 10.sp,
                fontFeatureSettings = "tnum",
            ),
            color = if (selected) Color.White.copy(alpha = 0.85f) else MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(
                alpha = if (isDark) 0.9f else 0.8f,
            ),
        )
    }
}
