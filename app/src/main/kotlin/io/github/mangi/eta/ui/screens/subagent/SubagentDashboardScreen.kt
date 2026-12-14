package io.github.mangi.eta.ui.screens.subagent

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.agent.subagent.SubagentActivitySnapshot
import io.github.mangi.eta.agent.subagent.SubagentProfile
import io.github.mangi.eta.agent.subagent.SubagentProfileCatalog
import io.github.mangi.eta.agent.subagent.SubagentRunRecord
import io.github.mangi.eta.agent.subagent.SubagentRunRegistry
import io.github.mangi.eta.agent.subagent.SubagentRunStatus
import io.github.mangi.eta.agent.subagent.SubagentStepSnapshot
import io.github.mangi.eta.ui.components.ChoiceChip
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.ListEmptyState
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.StatusSuccess
import io.github.mangi.eta.ui.components.TopBarActionButton
import io.github.mangi.eta.ui.components.chat.formatStatDuration
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.rememberDraftTextFieldState
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.Settings
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 快捷派发弹窗中“自定义角色”的哨兵值；真实 subagent_type 不允许以此命名。 */
private const val CUSTOM_TYPE_OPTION = "__custom_subagent_type__"

/** 简述留空时自动截取任务指令前多少个字符。 */
private const val QUICK_DISPATCH_DESCRIPTION_CHARS = 40

/**
 * 子代理调度看板：实时并发监控、单实例停止、历史归档详情与快捷可视化派发。
 *
 * 数据源完全来自 [SubagentRunRegistry.records]：活跃项按开始时间升序在前，终态项按结束时间倒序在后。
 * 页面只负责观察与下发控制指令，不直接执行子代理，避免与聊天时间线争夺运行生命周期。
 */
@Composable
internal fun SubagentDashboardScreen(
    onBack: () -> Unit,
    onOpenSettings: () -> Unit = {},
    onSendToChat: (String) -> Unit = {},
) {
    val context = LocalContext.current
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current

    val records by SubagentRunRegistry.records.collectAsStateWithLifecycle()
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var profiles by remember { mutableStateOf<List<SubagentProfile>>(SubagentProfile.BUILTIN_PROFILES) }

    var showQuickDispatch by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }
    var detailRecord by remember { mutableStateOf<SubagentRunRecord?>(null) }

    var quickType by remember { mutableStateOf(SubagentProfile.TYPE_EXPLORE) }
    var quickCustomType by remember { mutableStateOf("") }
    var quickDescription by remember { mutableStateOf("") }
    var quickPrompt by remember { mutableStateOf("") }
    var quickError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        SubagentRunRegistry.init(context)
    }
    LaunchedEffect(Unit) {
        profiles = withContext(Dispatchers.IO) {
            runCatching { SubagentProfileCatalog.listAll() }
                .getOrDefault(SubagentProfile.BUILTIN_PROFILES)
        }
    }

    val active = records.filterNot { it.status.isTerminal }
    val history = records.filter { it.status.isTerminal }
    val runningCount = active.count { it.status == SubagentRunStatus.RUNNING }
    val queuedCount = active.count { it.status == SubagentRunStatus.QUEUED }
    val totalTokens = records.sumOf { it.inputTokens.toLong() + it.outputTokens.toLong() }
    val hasActive = active.isNotEmpty()

    // 仅在有活跃任务时按秒刷新，避免看板空闲时持续触发重组。
    LaunchedEffect(hasActive) {
        if (!hasActive) return@LaunchedEffect
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    fun openQuickDispatch() {
        quickType = SubagentProfile.TYPE_EXPLORE
        quickCustomType = ""
        quickDescription = ""
        quickPrompt = ""
        quickError = null
        showQuickDispatch = true
    }

    fun dispatchQuick() {
        val promptText = quickPrompt.trim()
        val typeText = if (quickType == CUSTOM_TYPE_OPTION) quickCustomType.trim() else quickType.trim()
        if (typeText.isBlank()) {
            quickError = "请填写自定义 subagent_type"
            return
        }
        if (promptText.isBlank()) {
            quickError = "请填写任务指令"
            return
        }
        val descriptionText = quickDescription.trim().ifBlank {
            promptText.replace(Regex("\\s+"), " ").trim().take(QUICK_DISPATCH_DESCRIPTION_CHARS)
        }
        val dispatchText = buildString {
            append("请调用 subagent 工具派发一个子代理任务：\n")
            append("- subagent_type: ").append(typeText).append('\n')
            append("- description: ").append(descriptionText).append('\n')
            append("- prompt: ").append(promptText).append('\n')
            append('\n')
            append("要求：主 Agent 必须实际调用 subagent 工具执行上述任务，不要自行替代完成；")
            append("等待该子代理结束后，把它返回的最终结论汇总给用户。")
        }
        showQuickDispatch = false
        onSendToChat(dispatchText)
    }

    ScaffoldPage(
        title = "子代理看板",
        onBack = onBack,
        actions = {
            TopBarActionButton(
                icon = MiuixIcons.Symbol.Add,
                contentDescription = "新建派发",
                onClick = { openQuickDispatch() },
            )
            TopBarActionButton(
                icon = MiuixIcons.Symbol.Settings,
                contentDescription = "子代理设置",
                onClick = onOpenSettings,
            )
        },
        overlay = {
            val overlayBackdrop = currentGlassOverlayBackdrop()

            GlassDialog(
                show = showQuickDispatch,
                backdrop = overlayBackdrop,
                title = "快捷派发",
                summary = "选择角色并填写任务，由主 Agent 调用 subagent 工具执行",
                onDismissRequest = { showQuickDispatch = false },
            ) {
                QuickDispatchDialogContent(
                    profiles = profiles,
                    selectedType = quickType,
                    onSelectType = {
                        quickType = it
                        quickError = null
                    },
                    customType = quickCustomType,
                    onCustomTypeChange = {
                        quickCustomType = it
                        quickError = null
                    },
                    description = quickDescription,
                    onDescriptionChange = {
                        quickDescription = it
                        quickError = null
                    },
                    prompt = quickPrompt,
                    onPromptChange = {
                        quickPrompt = it
                        quickError = null
                    },
                    error = quickError,
                    onCancel = { showQuickDispatch = false },
                    onDispatch = { dispatchQuick() },
                )
            }

            val detail = detailRecord
            GlassDialog(
                show = detail != null,
                backdrop = overlayBackdrop,
                title = detail?.description?.ifBlank { "子代理详情" } ?: "子代理详情",
                summary = detail?.let {
                    "${it.subagentType} · ${it.modelName.ifBlank { "默认模型" }} · ${it.status.dashboardLabel()}"
                }.orEmpty(),
                onDismissRequest = { detailRecord = null },
            ) {
                if (detail != null) {
                    HistoryDetailDialogContent(
                        record = detail,
                        onCopy = {
                            clipboard.setText(AnnotatedString(detail.dashboardSummaryText()))
                            Toast.makeText(context, "已复制摘要", Toast.LENGTH_SHORT).show()
                        },
                        onSendToChat = {
                            val summaryText = detail.dashboardSummaryText()
                            detailRecord = null
                            onSendToChat(summaryText)
                        },
                        onDelete = {
                            SubagentRunRegistry.deleteHistory(context, detail.subagentId)
                            detailRecord = null
                            Toast.makeText(context, "已删除记录", Toast.LENGTH_SHORT).show()
                        },
                        onClose = { detailRecord = null },
                    )
                }
            }

            GlassDialog(
                show = showClearConfirm,
                backdrop = overlayBackdrop,
                title = "清空历史",
                summary = "将删除全部 ${history.size} 条历史记录，活跃任务不受影响。",
                onDismissRequest = { showClearConfirm = false },
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "此操作不可撤销。",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    DialogActions(
                        confirmText = "清空",
                        destructive = true,
                        onCancel = { showClearConfirm = false },
                        onConfirm = {
                            SubagentRunRegistry.clearHistory(context)
                            showClearConfirm = false
                            Toast.makeText(context, "已清空历史", Toast.LENGTH_SHORT).show()
                        },
                    )
                }
            }
        },
    ) {
        item(key = "subagent_overview") {
            DashboardOverviewCard(
                runningCount = runningCount,
                queuedCount = queuedCount,
                historyCount = history.size,
                totalTokens = totalTokens,
                canClearHistory = history.isNotEmpty(),
                onClearHistory = { showClearConfirm = true },
                onQuickDispatch = { openQuickDispatch() },
            )
        }

        item(key = "subagent_active_header") {
            SmallTitle(text = "活跃任务 · ${active.size}")
        }
        if (active.isEmpty()) {
            item(key = "subagent_active_empty") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 10.dp),
                ) {
                    ListEmptyState(
                        title = "当前没有活跃子代理",
                        summary = "派发任务后可在这里实时查看并发运行状态。",
                        action = {
                            TextButton(
                                text = "新建派发",
                                onClick = { openQuickDispatch() },
                                colors = ButtonDefaults.textButtonColorsPrimary(),
                            )
                        },
                    )
                }
            }
        } else {
            active.forEachIndexed { index, record ->
                item(key = "active_${index}_${record.subagentId}") {
                    ActiveRunCard(
                        record = record,
                        nowMs = nowMs,
                        onStop = {
                            val cancelled = SubagentRunRegistry.cancelRun(record.subagentId)
                            Toast.makeText(
                                context,
                                if (cancelled) "已请求停止该子代理" else "任务已结束或暂不可停止",
                                Toast.LENGTH_SHORT,
                            ).show()
                        },
                    )
                }
            }
        }

        item(key = "subagent_history_header") {
            SmallTitle(text = "历史记录 · ${history.size}")
        }
        if (history.isEmpty()) {
            item(key = "subagent_history_empty") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 10.dp),
                ) {
                    ListEmptyState(
                        title = "暂无历史记录",
                        summary = "子代理结束后会自动归档到这里，最多保留 ${SubagentRunRegistry.MAX_HISTORY} 条。",
                    )
                }
            }
        } else {
            history.forEachIndexed { index, record ->
                item(key = "history_${index}_${record.subagentId}") {
                    HistoryRunCard(
                        record = record,
                        onClick = { detailRecord = record },
                    )
                }
            }
        }
    }
}

@Composable
private fun DashboardOverviewCard(
    runningCount: Int,
    queuedCount: Int,
    historyCount: Int,
    totalTokens: Long,
    canClearHistory: Boolean,
    onClearHistory: () -> Unit,
    onQuickDispatch: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(top = 6.dp, bottom = 10.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "调度概览",
                        style = MiuixTheme.textStyles.body1.copy(fontWeight = FontWeight.SemiBold),
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "实时并发、历史记录与累计用量",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                TextButton(
                    text = "清空历史",
                    onClick = onClearHistory,
                    enabled = canClearHistory,
                    colors = ButtonDefaults.textButtonColors(textColor = StatusError),
                    minHeight = 30.dp,
                    insideMargin = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OverviewMetric(
                    label = "运行中",
                    value = runningCount.toString(),
                    accent = MiuixTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                OverviewMetric(
                    label = "排队中",
                    value = queuedCount.toString(),
                    accent = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OverviewMetric(
                    label = "历史记录",
                    value = historyCount.toString(),
                    accent = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.weight(1f),
                )
                OverviewMetric(
                    label = "累计 Token",
                    value = formatTokenTotal(totalTokens),
                    accent = MiuixTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
            }
            TextButton(
                text = "新建派发",
                onClick = onQuickDispatch,
                colors = ButtonDefaults.textButtonColorsPrimary(),
                modifier = Modifier.fillMaxWidth(),
                minHeight = 36.dp,
                insideMargin = PaddingValues(horizontal = 14.dp, vertical = 5.dp),
            )
        }
    }
}

@Composable
private fun OverviewMetric(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .squircleSurface(
                color = MiuixTheme.colorScheme.surfaceContainer,
                cornerRadius = 10.dp,
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = value,
            style = MiuixTheme.textStyles.body1.copy(fontWeight = FontWeight.SemiBold),
            color = accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ActiveRunCard(
    record: SubagentRunRecord,
    nowMs: Long,
    onStop: () -> Unit,
) {
    val running = record.status == SubagentRunStatus.RUNNING
    val elapsed = activeElapsedMs(record, nowMs)
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 5.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DashboardTypeBadge(type = record.subagentType, active = running)
                DashboardStatusPill(status = record.status)
                Spacer(modifier = Modifier.weight(1f))
                if (running) {
                    InfiniteProgressIndicator(size = 12.dp)
                }
                Text(
                    text = if (record.status == SubagentRunStatus.QUEUED) {
                        "已等待 ${formatStatDuration(elapsed)}"
                    } else {
                        "耗时 ${formatStatDuration(elapsed)}"
                    },
                    style = MiuixTheme.textStyles.footnote2.copy(fontFamily = FontFamily.Monospace),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                )
            }
            Text(
                text = record.description.ifBlank { "未命名子代理任务" },
                style = MiuixTheme.textStyles.body1.copy(fontWeight = FontWeight.SemiBold),
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "模型 · ${record.modelName.ifBlank { "默认模型" }}",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${record.stepsCount} 步",
                    style = MiuixTheme.textStyles.footnote2.copy(fontFamily = FontFamily.Monospace),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(
                    text = "停止",
                    onClick = onStop,
                    colors = ButtonDefaults.textButtonColors(textColor = StatusError),
                    minHeight = 32.dp,
                    insideMargin = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun HistoryRunCard(
    record: SubagentRunRecord,
    onClick: () -> Unit,
) {
    val elapsed = record.dashboardElapsedMs()
    val tokens = record.inputTokens.toLong() + record.outputTokens.toLong()
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 5.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onClick)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DashboardTypeBadge(type = record.subagentType, active = false)
                DashboardStatusPill(status = record.status)
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = formatRunTimestamp(record.finishedAtMs ?: record.startedAtMs),
                    style = MiuixTheme.textStyles.footnote2.copy(fontFamily = FontFamily.Monospace),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                )
            }
            Text(
                text = record.description.ifBlank { "未命名子代理任务" },
                style = MiuixTheme.textStyles.body1.copy(fontWeight = FontWeight.SemiBold),
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "模型 · ${record.modelName.ifBlank { "默认模型" }}",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${formatStatDuration(elapsed)} · ${formatTokenTotal(tokens)} tokens",
                    style = MiuixTheme.textStyles.footnote2.copy(fontFamily = FontFamily.Monospace),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                )
            }
            Text(
                text = "查看摘要与步骤明细",
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.primary,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HistoryDetailDialogContent(
    record: SubagentRunRecord,
    onCopy: () -> Unit,
    onSendToChat: () -> Unit,
    onDelete: () -> Unit,
    onClose: () -> Unit,
) {
    val snapshot = remember(record.snapshotJson) {
        SubagentActivitySnapshot.decode(record.snapshotJson)
    }
    val tokens = record.inputTokens.toLong() + record.outputTokens.toLong()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 460.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DashboardTypeBadge(type = record.subagentType, active = false)
            DashboardStatusPill(status = record.status)
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = formatRunTimestamp(record.finishedAtMs ?: record.startedAtMs),
                style = MiuixTheme.textStyles.footnote2.copy(fontFamily = FontFamily.Monospace),
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 1,
            )
        }
        Text(
            text = record.description.ifBlank { "未命名子代理任务" },
            style = MiuixTheme.textStyles.body1.copy(fontWeight = FontWeight.SemiBold),
            color = MiuixTheme.colorScheme.onSurface,
        )
        Text(
            text = "模型 ${record.modelName.ifBlank { "默认模型" }} · " +
                "耗时 ${formatStatDuration(record.dashboardElapsedMs())} · " +
                "${formatTokenTotal(tokens)} tokens · ${record.stepsCount} 步",
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )

        Text(
            text = "执行摘要",
            style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold),
            color = MiuixTheme.colorScheme.onSurface,
        )
        if (record.outputSummary.isNotBlank()) {
            SelectionContainer {
                Text(
                    text = record.outputSummary.trim(),
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .squircleSurface(
                            color = MiuixTheme.colorScheme.surfaceContainer,
                            cornerRadius = 10.dp,
                        )
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                )
            }
        } else {
            Text(
                text = "该记录没有返回摘要。",
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }

        record.errorMessage?.takeIf { it.isNotBlank() }?.let { error ->
            Text(
                text = "错误信息",
                style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold),
                color = StatusError,
            )
            Text(
                text = error,
                style = MiuixTheme.textStyles.footnote2,
                color = StatusError,
                modifier = Modifier
                    .fillMaxWidth()
                    .squircleSurface(
                        color = StatusError.copy(alpha = 0.08f),
                        cornerRadius = 10.dp,
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            )
        }

        if (!record.snapshotJson.isNullOrBlank()) {
            if (snapshot == null) {
                Text(
                    text = "快照解析失败，无法展示步骤明细。",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            } else if (snapshot.steps.isEmpty()) {
                Text(
                    text = "该快照没有记录执行步骤。",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            } else {
                Text(
                    text = "执行步骤 · ${snapshot.steps.size}",
                    style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold),
                    color = MiuixTheme.colorScheme.onSurface,
                )
                if (snapshot.omittedSteps > 0) {
                    Text(
                        text = "已折叠 ${snapshot.omittedSteps} 个早期步骤",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                snapshot.steps.forEachIndexed { index, step ->
                    key(index) {
                        DashboardStepRow(step = step)
                    }
                }
            }
        }
    }

    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TextButton(
            text = "复制摘要",
            onClick = onCopy,
            minHeight = 36.dp,
            insideMargin = PaddingValues(horizontal = 14.dp, vertical = 5.dp),
        )
        TextButton(
            text = "发往对话",
            onClick = onSendToChat,
            colors = ButtonDefaults.textButtonColorsPrimary(),
            minHeight = 36.dp,
            insideMargin = PaddingValues(horizontal = 14.dp, vertical = 5.dp),
        )
        TextButton(
            text = "删除记录",
            onClick = onDelete,
            colors = ButtonDefaults.textButtonColors(textColor = StatusError),
            minHeight = 36.dp,
            insideMargin = PaddingValues(horizontal = 14.dp, vertical = 5.dp),
        )
        GlassDialogButton(
            onClick = onClose,
            role = GlassDialogButtonRole.Normal,
        ) {
            Text(
                text = "关闭",
                style = MiuixTheme.textStyles.button,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun DashboardStepRow(step: SubagentStepSnapshot) {
    val hasDetail = step.detail.isNotBlank()
    var expanded by remember(step.id) {
        mutableStateOf(
            step.kind == SubagentStepSnapshot.KIND_THINKING &&
                step.status == SubagentStepSnapshot.STATUS_RUNNING,
        )
    }
    val running = step.status == SubagentStepSnapshot.STATUS_RUNNING
    val failed = step.status == SubagentStepSnapshot.STATUS_FAILED
    val dotColor = when {
        running -> MiuixTheme.colorScheme.primary
        failed -> StatusError
        else -> MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.55f)
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 30.dp)
                .then(
                    if (hasDetail) {
                        Modifier.clickable(role = Role.Button) { expanded = !expanded }
                    } else {
                        Modifier
                    },
                )
                .padding(vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = step.title.ifBlank { step.toolName.ifBlank { "步骤" } },
                style = MiuixTheme.textStyles.body2,
                color = when {
                    running -> MiuixTheme.colorScheme.onSurface
                    failed -> StatusError
                    else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (hasDetail) {
                Text(
                    text = if (expanded) "收起" else "展开",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
        if (expanded && hasDetail) {
            SelectionContainer {
                Text(
                    text = step.detail,
                    style = if (step.kind == SubagentStepSnapshot.KIND_TOOL) {
                        MiuixTheme.textStyles.footnote2.copy(fontFamily = FontFamily.Monospace)
                    } else {
                        MiuixTheme.textStyles.footnote2
                    },
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.85f),
                    maxLines = 12,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, bottom = 4.dp)
                        .squircleSurface(
                            color = MiuixTheme.colorScheme.surfaceContainer,
                            cornerRadius = 8.dp,
                        )
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickDispatchDialogContent(
    profiles: List<SubagentProfile>,
    selectedType: String,
    onSelectType: (String) -> Unit,
    customType: String,
    onCustomTypeChange: (String) -> Unit,
    description: String,
    onDescriptionChange: (String) -> Unit,
    prompt: String,
    onPromptChange: (String) -> Unit,
    error: String?,
    onCancel: () -> Unit,
    onDispatch: () -> Unit,
) {
    val customTypeState = rememberDraftTextFieldState(customType, onCustomTypeChange)
    val descriptionState = rememberDraftTextFieldState(description, onDescriptionChange)
    val promptState = rememberDraftTextFieldState(prompt, onPromptChange)
    val selectedProfile = profiles.firstOrNull { it.name == selectedType }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 520.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = "子代理角色",
            style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold),
            color = MiuixTheme.colorScheme.onSurface,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            profiles.forEach { profile ->
                ChoiceChip(
                    text = profile.name,
                    selected = selectedType == profile.name,
                    onClick = { onSelectType(profile.name) },
                )
            }
            ChoiceChip(
                text = "自定义",
                selected = selectedType == CUSTOM_TYPE_OPTION,
                onClick = { onSelectType(CUSTOM_TYPE_OPTION) },
            )
        }
        if (selectedProfile != null) {
            Text(
                text = selectedProfile.localizedSummary(),
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        } else if (selectedType == CUSTOM_TYPE_OPTION) {
            Text(
                text = "输入自定义 subagent_type；将按原样写入派发指令。",
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        if (selectedType == CUSTOM_TYPE_OPTION) {
            TextField(
                state = customTypeState,
                lineLimits = TextFieldLineLimits.SingleLine,
                label = "自定义 subagent_type",
                modifier = Modifier.fillMaxWidth(),
            )
        }
        TextField(
            state = descriptionState,
            lineLimits = TextFieldLineLimits.SingleLine,
            label = "任务简述（可选）",
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = "留空时自动截取任务指令前 $QUICK_DISPATCH_DESCRIPTION_CHARS 字作为简述。",
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        TextField(
            state = promptState,
            lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 4, maxHeightInLines = 8),
            label = "任务指令",
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 120.dp),
        )
        error?.takeIf { it.isNotBlank() }?.let { message ->
            Text(
                text = message,
                style = MiuixTheme.textStyles.footnote2,
                color = StatusError,
            )
        }
    }

    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TextButton(
            text = "取消",
            onClick = onCancel,
            minHeight = 36.dp,
            insideMargin = PaddingValues(horizontal = 14.dp, vertical = 5.dp),
        )
        TextButton(
            text = "派发",
            onClick = onDispatch,
            colors = ButtonDefaults.textButtonColorsPrimary(),
            minHeight = 36.dp,
            insideMargin = PaddingValues(horizontal = 14.dp, vertical = 5.dp),
        )
    }
}

@Composable
private fun DashboardTypeBadge(
    type: String,
    active: Boolean,
) {
    val containerColor = if (active) {
        MiuixTheme.colorScheme.primary.copy(alpha = 0.12f)
    } else {
        MiuixTheme.colorScheme.surfaceContainer
    }
    val contentColor = if (active) {
        MiuixTheme.colorScheme.primary
    } else {
        MiuixTheme.colorScheme.onSurfaceVariantSummary
    }
    Box(
        modifier = Modifier
            .squircleSurface(color = containerColor, cornerRadius = 6.dp)
            .padding(horizontal = 7.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = type.ifBlank { "subagent" },
            style = MiuixTheme.textStyles.footnote2.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
            ),
            color = contentColor,
            maxLines = 1,
        )
    }
}

@Composable
private fun DashboardStatusPill(status: SubagentRunStatus) {
    val color = status.dashboardColor()
    Box(
        modifier = Modifier
            .squircleSurface(color = color.copy(alpha = 0.12f), cornerRadius = 6.dp)
            .padding(horizontal = 7.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = status.dashboardLabel(),
            style = MiuixTheme.textStyles.footnote2.copy(fontWeight = FontWeight.Medium),
            color = color,
            maxLines = 1,
        )
    }
}

@Composable
private fun SubagentRunStatus.dashboardColor(): Color = when (this) {
    SubagentRunStatus.QUEUED -> MiuixTheme.colorScheme.onSurfaceVariantSummary
    SubagentRunStatus.RUNNING -> MiuixTheme.colorScheme.primary
    SubagentRunStatus.COMPLETED -> StatusSuccess
    SubagentRunStatus.TIMED_OUT, SubagentRunStatus.FAILED -> StatusError
    SubagentRunStatus.CANCELLED -> MiuixTheme.colorScheme.onSurfaceVariantSummary
}

private fun SubagentRunStatus.dashboardLabel(): String = when (this) {
    SubagentRunStatus.QUEUED -> "排队中"
    SubagentRunStatus.RUNNING -> "运行中"
    SubagentRunStatus.COMPLETED -> "已完成"
    SubagentRunStatus.TIMED_OUT -> "已超时"
    SubagentRunStatus.FAILED -> "失败"
    SubagentRunStatus.CANCELLED -> "已取消"
}

private fun SubagentRunRecord.dashboardElapsedMs(): Long {
    if (elapsedMs > 0L) return elapsedMs
    val start = startedAtMs.takeIf { it > 0L } ?: return 0L
    return ((finishedAtMs ?: start) - start).coerceAtLeast(0L)
}

private fun activeElapsedMs(record: SubagentRunRecord, nowMs: Long): Long {
    if (record.elapsedMs > 0L) return record.elapsedMs
    val start = record.startedAtMs.takeIf { it > 0L } ?: nowMs
    return (nowMs - start).coerceAtLeast(0L)
}

private fun SubagentRunRecord.dashboardSummaryText(): String = buildString {
    append("【子代理运行记录】\n")
    append("角色：").append(subagentType.ifBlank { "subagent" }).append('\n')
    append("状态：").append(status.dashboardLabel()).append('\n')
    append("模型：").append(modelName.ifBlank { "默认模型" }).append('\n')
    append("任务：").append(description.ifBlank { "未命名子代理任务" }).append('\n')
    append("耗时：").append(formatStatDuration(dashboardElapsedMs())).append('\n')
    append("步数：").append(stepsCount).append('\n')
    append("Token：").append(formatTokenTotal(inputTokens.toLong() + outputTokens.toLong())).append('\n')
    if (outputSummary.isNotBlank()) {
        append("\n摘要：\n").append(outputSummary.trim()).append('\n')
    }
    errorMessage?.takeIf { it.isNotBlank() }?.let { error ->
        append("\n错误：\n").append(error.trim()).append('\n')
    }
}

private fun formatTokenTotal(value: Long): String {
    val safe = value.coerceAtLeast(0L)
    return when {
        safe >= 1_000_000L -> "%.2fM".format(Locale.US, safe / 1_000_000.0)
        safe >= 10_000L -> "%.1fK".format(Locale.US, safe / 1_000.0)
        else -> NumberFormat.getIntegerInstance().format(safe)
    }
}

private fun formatRunTimestamp(timestampMs: Long): String {
    if (timestampMs <= 0L) return "—"
    return SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(timestampMs))
}
