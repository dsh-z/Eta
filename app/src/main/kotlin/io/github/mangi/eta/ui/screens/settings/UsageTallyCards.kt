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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import io.github.mangi.eta.R
import io.github.mangi.eta.data.provider.ModelCostProfile
import io.github.mangi.eta.data.repository.TokenUsageAnalyticsRepository
import io.github.mangi.eta.data.repository.UsageDashboardSnapshot
import io.github.mangi.eta.data.repository.UsageHeatmapCell
import io.github.mangi.eta.data.repository.UsageModelBreakdown
import io.github.mangi.eta.data.repository.UsageProjectBreakdown
import io.github.mangi.eta.data.repository.UsageSkillStat
import io.github.mangi.eta.data.repository.UsageTimeRange
import io.github.mangi.eta.data.repository.UsageTimingSummary
import io.github.mangi.eta.data.repository.UsageToolStat
import io.github.mangi.eta.data.repository.UsageCommandStat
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

// 本文件承载用量看板的 UsageTallyCards 组合内容。

@Composable
internal fun DshSkillTallyCard(
    skillStats: List<UsageSkillStat>,
    selectedSkill: String?,
    onSelectSkill: (String?) -> Unit,
) {
    if (skillStats.isEmpty()) return
    val palette = listOf(DshPalette.blue(), DshPalette.green(), DshPalette.orange(), DshPalette.purple(), DshPalette.cyan(), DshPalette.pink())
    val totalLoads = skillStats.sumOf { it.callCount }
    val maxLoads = skillStats.maxOfOrNull { it.callCount }?.coerceAtLeast(1) ?: 1
    val isDark = DshPalette.isDark()

    DshSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(bottom = 12.dp),
        cornerRadius = 18.dp,
        contentPadding = PaddingValues(14.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AnalyticsSectionHeader(
                title = "技能加载",
                subtitle = "${skillStats.size} 个技能 · $totalLoads 次加载（点击可筛选）",
                symbol = MiuixIcons.Symbol.MemoryFunction,
                accentColor = DshPalette.green(),
            )

            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                skillStats.take(10).forEachIndexed { idx, stat ->
                    val dotColor = stableNameColor(stat.skillName, palette)
                    val pinned = selectedSkill == stat.skillName
                    val share = (stat.callCount.toFloat() / maxLoads.toFloat()).coerceIn(0.05f, 1f)
                    val zebraBg = when {
                        pinned -> dotColor.copy(alpha = if (isDark) 0.22f else 0.12f)
                        idx % 2 == 0 -> MiuixTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (isDark) 0.35f else 0.42f)
                        else -> Color.Transparent
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(zebraBg)
                            .clickable(role = Role.Button) {
                                onSelectSkill(if (pinned) null else stat.skillName)
                            }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(dotColor),
                            )
                            Text(
                                text = stat.skillName,
                                style = MiuixTheme.textStyles.footnote1.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    fontWeight = if (pinned) FontWeight.Bold else FontWeight.Medium,
                                ),
                                color = MiuixTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "×${stat.callCount}",
                                style = MiuixTheme.textStyles.footnote1.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = "tnum",
                                ),
                                color = MiuixTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = formatRelativeTime(stat.latestUsedAt),
                                style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp),
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(share)
                                .height(2.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(dotColor),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun DshToolTallyCard(
    toolStats: List<UsageToolStat>,
    selectedTool: String?,
    onSelectTool: (String?) -> Unit,
) {
    if (toolStats.isEmpty()) return
    val palette = listOf(DshPalette.blue(), DshPalette.green(), DshPalette.orange(), DshPalette.purple(), DshPalette.cyan(), DshPalette.pink())
    val totalCalls = toolStats.sumOf { it.callCount }
    val totalSuccess = toolStats.sumOf { it.successCount }
    val totalFailed = toolStats.sumOf { it.failedCount }
    val maxCalls = toolStats.maxOfOrNull { it.callCount }?.coerceAtLeast(1) ?: 1
    val isDark = DshPalette.isDark()
    val overallOkText = if (totalSuccess + totalFailed > 0) {
        val rate = (totalSuccess * 100f / (totalSuccess + totalFailed).toFloat()).roundToInt()
        "成功率 $rate%"
    } else null

    DshSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(bottom = 12.dp),
        cornerRadius = 18.dp,
        contentPadding = PaddingValues(14.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AnalyticsSectionHeader(
                title = "工具调用",
                subtitle = "${toolStats.size} 个工具 · $totalCalls 次调用（点击可筛选）",
                symbol = MiuixIcons.Symbol.Maintenance,
                accentColor = DshPalette.orange(),
                trailing = overallOkText?.let { text ->
                    {
                        DshTagBadge(
                            text = text,
                            color = if (totalFailed == 0) StatusSuccess else DshPalette.orange(),
                        )
                    }
                },
            )

            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                toolStats.take(12).forEachIndexed { idx, stat ->
                    val dotColor = stableNameColor(stat.toolName, palette)
                    val pinned = selectedTool == stat.toolName
                    val share = (stat.callCount.toFloat() / maxCalls.toFloat()).coerceIn(0.05f, 1f)
                    val zebraBg = when {
                        pinned -> dotColor.copy(alpha = if (isDark) 0.22f else 0.12f)
                        idx % 2 == 0 -> MiuixTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (isDark) 0.35f else 0.42f)
                        else -> Color.Transparent
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(zebraBg)
                            .clickable(role = Role.Button) {
                                onSelectTool(if (pinned) null else stat.toolName)
                            }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(dotColor),
                            )
                            Text(
                                text = stat.toolName,
                                style = MiuixTheme.textStyles.footnote1.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    fontWeight = if (pinned) FontWeight.Bold else FontWeight.Medium,
                                ),
                                color = MiuixTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (stat.failedCount > 0) {
                                DshTagBadge(text = "${stat.failedCount} 失败", color = StatusError)
                            }
                            Text(
                                text = "×${stat.callCount}",
                                style = MiuixTheme.textStyles.footnote1.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = "tnum",
                                ),
                                color = MiuixTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = formatRelativeTime(stat.latestUsedAt),
                                style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp),
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(share)
                                .height(2.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(dotColor),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun DshCommandTallyCard(
    commandStats: List<UsageCommandStat>,
    selectedCommand: String?,
    onSelectCommand: (String?) -> Unit,
) {
    if (commandStats.isEmpty()) return
    val palette = listOf(DshPalette.blue(), DshPalette.green(), DshPalette.orange(), DshPalette.purple(), DshPalette.cyan(), DshPalette.pink())
    val totalCalls = commandStats.sumOf { it.count }
    val maxCalls = commandStats.maxOf { it.count }.coerceAtLeast(1)
    val isDark = DshPalette.isDark()
    DshSurfaceCard(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 12.dp),
        cornerRadius = 18.dp, contentPadding = PaddingValues(14.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AnalyticsSectionHeader(
                title = "命令执行",
                subtitle = "${commandStats.size} 个程序 · $totalCalls 次执行（点击可筛选）",
                symbol = MiuixIcons.Symbol.Maintenance,
                accentColor = DshPalette.cyan(),
            )
            commandStats.take(12).forEachIndexed { index, stat ->
                val color = palette[index % palette.size]
                val pinned = selectedCommand == stat.program
                val share = (stat.count.toFloat() / maxCalls).coerceIn(0.05f, 1f)
                Column(
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                        .background(if (pinned) color.copy(alpha = if (isDark) .22f else .12f) else if (index % 2 == 0) MiuixTheme.colorScheme.surfaceContainerHigh.copy(alpha = .35f) else Color.Transparent)
                        .clickable(role = Role.Button) { onSelectCommand(if (pinned) null else stat.program) }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(color))
                        Text(stat.program, style = MiuixTheme.textStyles.footnote1.copy(fontFamily = FontFamily.Monospace, fontWeight = if (pinned) FontWeight.Bold else FontWeight.Medium), color = MiuixTheme.colorScheme.onSurface, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("×${stat.count}", style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"), color = MiuixTheme.colorScheme.onSurface)
                        Text(formatRelativeTime(stat.lastUsedMillis), style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp), color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                    Box(Modifier.fillMaxWidth(share).height(2.dp).clip(RoundedCornerShape(999.dp)).background(color))
                }
            }
        }
    }
}



@Composable
internal fun DshModelAndProjectTallyCards(
    models: List<UsageModelBreakdown>,
    projects: List<UsageProjectBreakdown>,
    useCny: Boolean,
    selectedProjectKey: String?,
    onSelectProjectKey: (String?) -> Unit,
    onPricingChanged: () -> Unit = {},
) {
    val context = LocalContext.current
    val palette = listOf(DshPalette.blue(), DshPalette.green(), DshPalette.orange(), DshPalette.purple(), DshPalette.cyan(), DshPalette.pink())
    val isDark = DshPalette.isDark()
    var showPricingSheet by remember { mutableStateOf(false) }
    var editingModel by remember { mutableStateOf<UsageModelBreakdown?>(null) }
    val customPricingMap = remember(models, editingModel) {
        TokenUsageAnalyticsRepository.loadCustomModelPricing(context)
    }

    if (models.isNotEmpty()) {
        val maxModelTokens = models.maxOf { it.totalTokens }.coerceAtLeast(1L)
        DshSurfaceCard(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .padding(bottom = 12.dp),
            cornerRadius = 18.dp,
            contentPadding = PaddingValues(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AnalyticsSectionHeader(
                    title = stringResource(R.string.usage_by_model_title),
                    subtitle = "${models.size} 个模型 · ${models.sumOf { it.messageCount }} 次回复",
                    symbol = MiuixIcons.Symbol.Router,
                    accentColor = DshPalette.purple(),
                    trailing = {
                        DshTagBadge(
                            text = if (showPricingSheet) "收起单价" else "单价 · 改价",
                            color = DshPalette.blue(),
                            selected = showPricingSheet,
                            onClick = { showPricingSheet = !showPricingSheet },
                        )
                    },
                )

                AnimatedVisibility(visible = showPricingSheet) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MiuixTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (isDark) 0.55f else 0.65f))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "模型每百万 Token 单价参考（${if (useCny) "人民币 CNY" else "美元 USD"}）",
                            style = MiuixTheme.textStyles.footnote2.copy(fontWeight = FontWeight.SemiBold),
                            color = MiuixTheme.colorScheme.onSurface,
                        )
                        models.forEach { m ->
                            val cp = m.costProfile
                            val isCustom = customPricingMap.containsKey(m.modelId.trim().lowercase(Locale.US))
                            val rateText = when {
                                m.isFreeChannel -> "免费通道"
                                cp != null -> buildString {
                                    append("入 ${formatUnitRatePerMillion(cp.inputPerMillionUsd, useCny)}")
                                    append(" · 出 ${formatUnitRatePerMillion(cp.outputPerMillionUsd, useCny)}")
                                    cp.cacheReadPerMillionUsd?.let {
                                        append(" · 缓存 ${formatUnitRatePerMillion(it, useCny)}")
                                    }
                                }
                                else -> "目录暂未收录单价"
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = m.displayName,
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = MiuixTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = rateText,
                                        style = MiuixTheme.textStyles.footnote2.copy(fontSize = 10.sp, fontFeatureSettings = "tnum"),
                                        color = if (m.isFreeChannel) StatusSuccess else MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                if (!m.isFreeChannel) {
                                    DshTagBadge(
                                        text = if (isCustom) "已自定" else "改价",
                                        color = if (isCustom) DshPalette.green() else DshPalette.blue(),
                                        selected = isCustom,
                                        onClick = { editingModel = m },
                                    )
                                }
                            }
                        }
                    }
                }

                models.forEachIndexed { idx, m ->
                    val accent = palette[idx % palette.size]
                    val share = (m.totalTokens.toFloat() / maxModelTokens.toFloat()).coerceIn(0.05f, 1f)
                    val costLabel = when {
                        m.isFreeChannel -> stringResource(R.string.usage_free_tag)
                        m.hasPricing -> formatCurrency(m.estimatedUsd, useCny = useCny)
                        else -> stringResource(R.string.usage_unpriced_tag)
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                if (idx % 2 == 0) MiuixTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (isDark) 0.32f else 0.38f)
                                else Color.Transparent,
                            )
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(accent),
                            )
                            Text(
                                text = m.displayName,
                                style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.SemiBold),
                                color = MiuixTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = formatTokenCompact(m.totalTokens),
                                style = MiuixTheme.textStyles.footnote1.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = "tnum",
                                ),
                                color = MiuixTheme.colorScheme.onSurface,
                            )
                            DshTagBadge(
                                text = costLabel,
                                color = if (m.isFreeChannel) DshPalette.green() else accent,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(share)
                                .height(2.5.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(accent),
                        )
                    }
                }
            }
        }
    }

    if (projects.size > 1 || projects.any { it.projectId != null }) {
        val maxProjTokens = projects.maxOf { it.totalTokens }.coerceAtLeast(1L)
        DshSurfaceCard(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .padding(bottom = 12.dp),
            cornerRadius = 18.dp,
            contentPadding = PaddingValues(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AnalyticsSectionHeader(
                    title = stringResource(R.string.usage_by_project_title),
                    subtitle = "点击项目可筛选下方会话",
                    symbol = MiuixIcons.Symbol.Folder,
                    accentColor = DshPalette.cyan(),
                )
                projects.forEachIndexed { idx, p ->
                    val key = p.projectId ?: "__ungrouped__"
                    val pinned = selectedProjectKey == key
                    val accent = palette[(idx + 1) % palette.size]
                    val share = (p.totalTokens.toFloat() / maxProjTokens.toFloat()).coerceIn(0.05f, 1f)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                when {
                                    pinned -> accent.copy(alpha = if (isDark) 0.22f else 0.12f)
                                    idx % 2 == 0 -> MiuixTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (isDark) 0.32f else 0.38f)
                                    else -> Color.Transparent
                                },
                            )
                            .clickable(role = Role.Button) {
                                onSelectProjectKey(if (pinned) null else key)
                            }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(accent),
                            )
                            Text(
                                text = p.projectName ?: stringResource(R.string.usage_independent_chats),
                                style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.Medium),
                                color = MiuixTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "${p.conversationCount} 会话 · ${formatTokenCompact(p.totalTokens)}",
                                style = MiuixTheme.textStyles.footnote2.copy(fontFeatureSettings = "tnum"),
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(share)
                                .height(2.5.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(accent),
                        )
                    }
                }
            }
        }
    }

    editingModel?.let { target ->
        DshModelPricingDialog(
            model = target,
            useCny = useCny,
            onDismiss = { editingModel = null },
            onSave = { cost ->
                TokenUsageAnalyticsRepository.saveCustomModelPricing(context, target.modelId, cost)
                editingModel = null
                onPricingChanged()
            },
        )
    }
}

@Composable
private fun DshModelPricingDialog(
    model: UsageModelBreakdown,
    useCny: Boolean,
    onDismiss: () -> Unit,
    onSave: (ModelCostProfile?) -> Unit,
) {
    val rate = if (useCny) TokenUsageAnalyticsRepository.USD_TO_CNY_RATE else 1.0
    val unitLabel = if (useCny) "¥ / 1M Tokens" else "$ / 1M Tokens"
    val cp = model.costProfile
    fun fmt(usd: Double?): String = usd?.let { String.format(Locale.US, "%.4f", it * rate).trimEnd('0').trimEnd('.') }.orEmpty()

    val inputState = rememberTextFieldState(fmt(cp?.inputPerMillionUsd))
    val outputState = rememberTextFieldState(fmt(cp?.outputPerMillionUsd))
    val cacheState = rememberTextFieldState(fmt(cp?.cacheReadPerMillionUsd))

    val theme = DshPalette.currentTheme()
    val surfaceBg = MiuixTheme.colorScheme.surface
    val onSurface = MiuixTheme.colorScheme.onSurface
    val subtle = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val dialogShape = RoundedCornerShape(16.dp)

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(dialogShape)
                .background(surfaceBg)
                .border(1.dp, theme.cardBorder, dialogShape)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column {
                Text(
                    text = "自定义模型单价",
                    style = MiuixTheme.textStyles.body1.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                    color = onSurface,
                )
                Text(
                    text = "${model.displayName}（单位：$unitLabel）",
                    style = MiuixTheme.textStyles.footnote2.copy(fontSize = 11.sp),
                    color = subtle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            DshPricingFieldRow("输入单价", inputState, "如 2.00", theme.blue, theme.cardSubtleBackground, theme.cardBorder, onSurface, subtle)
            DshPricingFieldRow("输出单价", outputState, "如 8.00", theme.blue, theme.cardSubtleBackground, theme.cardBorder, onSurface, subtle)
            DshPricingFieldRow("缓存读取", cacheState, "留空按输入 25%", theme.blue, theme.cardSubtleBackground, theme.cardBorder, onSurface, subtle)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DshTagBadge(
                    text = "恢复默认",
                    color = theme.red,
                    onClick = { onSave(null) },
                )
                Spacer(Modifier.weight(1f))
                DshTagBadge(
                    text = "取消",
                    color = subtle,
                    onClick = onDismiss,
                )
                DshTagBadge(
                    text = "保存重算",
                    color = theme.blue,
                    selected = true,
                    onClick = {
                        val inVal = inputState.text.toString().trim().toDoubleOrNull()?.takeIf { it >= 0.0 }
                        val outVal = outputState.text.toString().trim().toDoubleOrNull()?.takeIf { it >= 0.0 }
                        if (inVal != null && outVal != null) {
                            val cacheVal = cacheState.text.toString().trim().takeIf { it.isNotEmpty() }
                                ?.toDoubleOrNull()?.takeIf { it >= 0.0 }
                            onSave(
                                ModelCostProfile(
                                    inputPerMillionUsd = inVal / rate,
                                    outputPerMillionUsd = outVal / rate,
                                    cacheReadPerMillionUsd = cacheVal?.div(rate),
                                ),
                            )
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun DshPricingFieldRow(
    label: String,
    state: androidx.compose.foundation.text.input.TextFieldState,
    placeholder: String,
    accent: Color,
    fieldBg: Color,
    fieldBorder: Color,
    onSurface: Color,
    subtle: Color,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote2.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium),
            color = onSurface,
            modifier = Modifier.width(60.dp),
        )
        BasicTextField(
            state = state,
            lineLimits = TextFieldLineLimits.SingleLine,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            textStyle = MiuixTheme.textStyles.footnote1.copy(
                fontSize = 13.sp,
                fontFamily = FontFamily.Monospace,
                color = onSurface,
            ),
            cursorBrush = SolidColor(accent),
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(8.dp))
                .background(fieldBg)
                .border(0.8.dp, fieldBorder, RoundedCornerShape(8.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            decorator = { inner ->
                if (state.text.isEmpty()) {
                    Text(text = placeholder, style = MiuixTheme.textStyles.footnote2.copy(fontSize = 12.sp), color = subtle)
                }
                inner()
            },
        )
    }
}


