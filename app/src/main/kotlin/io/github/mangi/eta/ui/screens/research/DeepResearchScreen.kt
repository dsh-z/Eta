package io.github.mangi.eta.ui.screens.research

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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.data.repository.DeepResearchPhase
import io.github.mangi.eta.data.repository.DeepResearchRepository
import io.github.mangi.eta.data.repository.DeepResearchUiState
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.data.repository.ResearchReportRecord
import io.github.mangi.eta.data.repository.ResearchSourceItem
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.ui.components.ChoiceChip
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.StatusSuccess
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.markdown.MarkdownTone
import io.github.mangi.eta.ui.markdown.StaticMarkdown
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.theme.MiuixTheme

private data class ResearchModelChoice(
    val providerId: String,
    val modelId: String,
    val label: String,
)

private val DeepResearchPhase.isRunningPhase: Boolean
    get() = this == DeepResearchPhase.PLANNING ||
        this == DeepResearchPhase.SEARCHING ||
        this == DeepResearchPhase.READING ||
        this == DeepResearchPhase.SYNTHESIZING

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DeepResearchScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val state by DeepResearchRepository.stateFlow.collectAsStateWithLifecycle()
    val topicState = remember { TextFieldState(state.topic) }
    val steeringState = remember { TextFieldState("") }
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current

    var models by remember { mutableStateOf<List<ResearchModelChoice>>(emptyList()) }
    var selectedModelId by remember { mutableStateOf<String?>(null) }
    var showHistory by remember { mutableStateOf(false) }
    var reports by remember { mutableStateOf<List<ResearchReportRecord>>(emptyList()) }
    var historyDetail by remember { mutableStateOf<ResearchReportRecord?>(null) }
    var copied by remember { mutableStateOf(false) }
    var logsExpanded by remember { mutableStateOf(false) }

    val isRunning = state.phase.isRunningPhase
    val isPaused = state.phase == DeepResearchPhase.PAUSED
    val hasReport = state.reportMarkdown.isNotBlank()

    LaunchedEffect(Unit) {
        models = runCatching {
            ProviderRepository.ensureBuiltInsMerged()
            ProviderRepository.allProviders()
                .filter { it.isEnabled }
                .flatMap { provider ->
                    provider.models
                        .filter { it.isEnabled }
                        .map { model ->
                            ResearchModelChoice(
                                providerId = provider.id,
                                modelId = model.id,
                                label = if (provider.name.isBlank()) {
                                    model.displayName
                                } else {
                                    "${provider.name} · ${model.displayName}"
                                },
                            )
                        }
                }
        }.getOrDefault(emptyList())
        val preferred = runCatching { RuntimeConfigRepository.cachedSelectedModelId() }.getOrNull()
        selectedModelId = models.firstOrNull { it.modelId == preferred }?.modelId
            ?: models.firstOrNull()?.modelId
    }

    LaunchedEffect(showHistory) {
        if (!showHistory) return@LaunchedEffect
        reports = runCatching { DeepResearchRepository.loadReports(context) }
            .getOrDefault(emptyList())
    }

    LaunchedEffect(copied) {
        if (!copied) return@LaunchedEffect
        delay(1_500)
        copied = false
    }

    fun startResearch() {
        val topic = topicState.text.toString().trim()
        if (topic.isEmpty() || isRunning) return
        val choice = models.firstOrNull { it.modelId == selectedModelId }
        DeepResearchRepository.startResearch(
            context = context,
            topic = topic,
            providerId = choice?.providerId,
            modelId = choice?.modelId,
        )
    }

    ScaffoldPage(
        title = "深度研究",
        onBack = onBack,
        actions = {
            ResearchTopActionPill(
                text = "历史报告",
                active = showHistory,
                onClick = { showHistory = true },
            )
        },
        overlay = {
            ResearchHistoryDialog(
                show = showHistory,
                reports = reports,
                onDismiss = { showHistory = false },
                onOpen = { record ->
                    showHistory = false
                    historyDetail = record
                },
                onDelete = { record ->
                    runCatching { DeepResearchRepository.deleteReport(context, record.id) }
                    reports = reports.filterNot { it.id == record.id }
                    if (historyDetail?.id == record.id) historyDetail = null
                },
            )
            ResearchHistoryDetailDialog(
                record = historyDetail,
                onDismiss = { historyDetail = null },
            )
        },
    ) {
        item(key = "research_composer") {
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(top = 6.dp, bottom = 10.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "研究课题",
                        style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold),
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    TextField(
                        state = topicState,
                        lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 2, maxHeightInLines = 4),
                        enabled = !isRunning && !isPaused,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = "模型自动拆解 3-4 个子查询，搜索并阅读网页正文后汇总带引用编号的中文报告。",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )

                    if (models.isNotEmpty()) {
                        Text(
                            text = "研究模型（可选）",
                            style = MiuixTheme.textStyles.footnote2.copy(fontWeight = FontWeight.Medium),
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ChoiceChip(
                                text = "默认模型",
                                selected = selectedModelId == null,
                                enabled = !isRunning && !isPaused,
                                onClick = { selectedModelId = null },
                            )
                            models.forEach { choice ->
                                ChoiceChip(
                                    text = choice.label,
                                    selected = selectedModelId == choice.modelId,
                                    enabled = !isRunning && !isPaused,
                                    onClick = { selectedModelId = choice.modelId },
                                )
                            }
                        }
                    } else {
                        Text(
                            text = "未读取到已启用模型，将回退到当前默认模型。",
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            text = "开始深度研究",
                            enabled = !isRunning && !isPaused && topicState.text.isNotBlank(),
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            onClick = { startResearch() },
                            minHeight = 38.dp,
                            insideMargin = PaddingValues(horizontal = 18.dp, vertical = 7.dp),
                        )
                    }
                }
            }
        }

        if (state.phase != DeepResearchPhase.IDLE || state.statusMessage.isNotBlank()) {
            item(key = "research_progress") {
                ResearchProgressCard(
                    state = state,
                    logsExpanded = logsExpanded,
                    onToggleLogs = { logsExpanded = !logsExpanded },
                    onPause = { DeepResearchRepository.pause() },
                    onCancel = { DeepResearchRepository.cancel() },
                    steeringState = steeringState,
                    onResume = {
                        DeepResearchRepository.resume(
                            steeringState.text.toString().trim().ifEmpty { null },
                        )
                        steeringState.setTextAndPlaceCursorAtEnd("")
                    },
                )
            }
        }

        if (state.subQueries.isNotEmpty()) {
            item(key = "research_subqueries") {
                ResearchSubQueryCard(state.subQueries)
            }
        }

        if (state.sources.isNotEmpty()) {
            item(key = "research_sources") {
                ResearchSourcesCard(state.sources)
            }
        }

        if (hasReport) {
            item(key = "research_report") {
                ResearchReportCard(
                    markdown = state.reportMarkdown,
                    copied = copied,
                    streaming = isRunning,
                    onCopy = {
                        @Suppress("DEPRECATION")
                        clipboard.setText(AnnotatedString(state.reportMarkdown))
                        copied = true
                    },
                )
            }
        }
    }
}

@Composable
private fun ResearchTopActionPill(
    text: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    Text(
        text = text,
        style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.Medium),
        color = if (active) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
        modifier = Modifier
            .padding(end = 8.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(
                if (active) MiuixTheme.colorScheme.primary.copy(alpha = 0.14f)
                else MiuixTheme.colorScheme.surfaceContainer,
            )
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

@Composable
private fun ResearchProgressCard(
    state: DeepResearchUiState,
    logsExpanded: Boolean,
    onToggleLogs: () -> Unit,
    onPause: () -> Unit,
    onCancel: () -> Unit,
    steeringState: TextFieldState,
    onResume: () -> Unit,
) {
    val isRunning = state.phase.isRunningPhase
    val isPaused = state.phase == DeepResearchPhase.PAUSED
    Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 10.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isRunning) {
                        InfiniteProgressIndicator(size = 14.dp)
                    } else {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(
                                    when (state.phase) {
                                        DeepResearchPhase.COMPLETED -> StatusSuccess
                                        DeepResearchPhase.ERROR -> StatusError
                                        DeepResearchPhase.CANCELLED -> MiuixTheme.colorScheme.error
                                        else -> MiuixTheme.colorScheme.onSurfaceVariantSummary
                                    },
                                ),
                        )
                    }
                    Text(
                        text = state.phase.stageLabel(),
                        style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold),
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                }
                Text(
                    text = "${(state.progress.coerceIn(0f, 1f) * 100).toInt()}%",
                    style = MiuixTheme.textStyles.footnote2.copy(fontFeatureSettings = "tnum"),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }

            ResearchProgressBar(
                progress = state.progress,
                paused = isPaused,
                failed = state.phase == DeepResearchPhase.ERROR,
            )

            if (state.statusMessage.isNotBlank()) {
                Text(
                    text = state.statusMessage,
                    style = MiuixTheme.textStyles.footnote1,
                    color = if (state.phase == DeepResearchPhase.ERROR) {
                        StatusError
                    } else {
                        MiuixTheme.colorScheme.onSurfaceVariantSummary
                    },
                )
            }

            state.errorMessage?.takeIf { it.isNotBlank() }?.let { error ->
                Text(
                    text = error,
                    style = MiuixTheme.textStyles.footnote2,
                    color = StatusError,
                )
            }

            if (isRunning) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                ) {
                    TextButton(
                        text = "暂停",
                        onClick = onPause,
                        minHeight = 34.dp,
                        insideMargin = PaddingValues(horizontal = 14.dp, vertical = 5.dp),
                    )
                    TextButton(
                        text = "停止",
                        colors = ButtonDefaults.textButtonColors(textColor = MiuixTheme.colorScheme.error),
                        onClick = onCancel,
                        minHeight = 34.dp,
                        insideMargin = PaddingValues(horizontal = 14.dp, vertical = 5.dp),
                    )
                }
            } else if (isPaused) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "纠偏指令（可选）：补充研究重点、限定范围或要求排除某些来源",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    TextField(
                        state = steeringState,
                        lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 1, maxHeightInLines = 3),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                    ) {
                        TextButton(
                            text = "继续研究",
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            onClick = onResume,
                            minHeight = 36.dp,
                            insideMargin = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                        )
                        TextButton(
                            text = "停止",
                            colors = ButtonDefaults.textButtonColors(textColor = MiuixTheme.colorScheme.error),
                            onClick = onCancel,
                            minHeight = 36.dp,
                            insideMargin = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        )
                    }
                }
            }

            if (state.logs.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MiuixTheme.colorScheme.surfaceContainer)
                        .clickable(role = Role.Button, onClick = onToggleLogs)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = if (logsExpanded) "收起过程日志" else "查看过程日志（${state.logs.size}）",
                        style = MiuixTheme.textStyles.footnote2.copy(fontWeight = FontWeight.Medium),
                        color = MiuixTheme.colorScheme.primary,
                    )
                    val visibleLogs = if (logsExpanded) state.logs else state.logs.takeLast(2)
                    visibleLogs.forEach { line ->
                        Text(
                            text = line,
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            maxLines = if (logsExpanded) Int.MAX_VALUE else 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ResearchProgressBar(
    progress: Float,
    paused: Boolean,
    failed: Boolean,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(MiuixTheme.colorScheme.surfaceContainerHigh),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(progress.coerceIn(0f, 1f))
                .fillMaxHeight()
                .clip(RoundedCornerShape(999.dp))
                .background(
                    when {
                        failed -> StatusError
                        paused -> MiuixTheme.colorScheme.onSurfaceVariantSummary
                        else -> MiuixTheme.colorScheme.primary
                    },
                ),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResearchSubQueryCard(subQueries: List<String>) {
    Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 10.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "检索子问题",
                style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold),
                color = MiuixTheme.colorScheme.onSurface,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                subQueries.forEachIndexed { index, query ->
                    Text(
                        text = "${index + 1}. $query",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceSecondary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(MiuixTheme.colorScheme.surfaceContainer)
                            .padding(horizontal = 11.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ResearchSourcesCard(sources: List<ResearchSourceItem>) {
    Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 10.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "已抓取来源 · ${sources.size}",
                    style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold),
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Text(
                    text = "点击来源查看 URL",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            sources.forEach { source ->
                ResearchSourceRow(source = source)
            }
        }
    }
}

@Composable
private fun ResearchSourceRow(source: ResearchSourceItem) {
    var expanded by remember(source.index) { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MiuixTheme.colorScheme.surfaceContainer)
            .clickable(role = Role.Button) { expanded = !expanded }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = "[${source.index}] ${source.title}",
            style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.Medium),
            color = MiuixTheme.colorScheme.onSurface,
            maxLines = if (expanded) Int.MAX_VALUE else 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (source.snippet.isNotBlank()) {
            Text(
                text = source.snippet,
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = if (expanded) 4 else 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (expanded) {
            Text(
                text = source.url,
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.primary,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (source.fetchedChars > 0) {
                    "已抓取 ${source.fetchedChars} 字"
                } else {
                    "仅检索摘要，未取得正文"
                },
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        } else {
            Text(
                text = "展开查看 URL 与字数",
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun ResearchReportCard(
    markdown: String,
    copied: Boolean,
    streaming: Boolean,
    onCopy: () -> Unit,
) {
    Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 10.dp)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "研究报告",
                        style = MiuixTheme.textStyles.title4,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    if (streaming) InfiniteProgressIndicator(size = 12.dp)
                }
                TextButton(
                    text = if (copied) "已复制" else "复制报告",
                    onClick = onCopy,
                    minHeight = 32.dp,
                    insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                )
            }
            SelectionContainer {
                StaticMarkdown(
                    content = markdown,
                    tone = MarkdownTone.Answer,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun ResearchHistoryDialog(
    show: Boolean,
    reports: List<ResearchReportRecord>,
    onDismiss: () -> Unit,
    onOpen: (ResearchReportRecord) -> Unit,
    onDelete: (ResearchReportRecord) -> Unit,
) {
    GlassDialog(
        show = show,
        backdrop = currentGlassOverlayBackdrop(),
        title = "历史报告",
        summary = if (reports.isEmpty()) {
            "暂无历史报告，完成一次研究后会自动保存"
        } else {
            "共 ${reports.size} 份 · 最多保留 ${DeepResearchRepository.MAX_STORED_REPORTS} 份"
        },
        onDismissRequest = onDismiss,
    ) {
        if (reports.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 400.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                reports.forEach { report ->
                    ResearchHistoryRow(
                        report = report,
                        onOpen = { onOpen(report) },
                        onDelete = { onDelete(report) },
                    )
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            GlassDialogButton(
                onClick = onDismiss,
                role = GlassDialogButtonRole.Normal,
                modifier = Modifier.weight(1f),
            ) {
                Text(text = "关闭", style = MiuixTheme.textStyles.button)
            }
        }
    }
}

@Composable
private fun ResearchHistoryRow(
    report: ResearchReportRecord,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MiuixTheme.colorScheme.surfaceContainer)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            text = report.topic,
            style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold),
            color = MiuixTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = "${formatResearchTimestamp(report.createdAt)} · ${report.modelDisplayName} · ${report.sources.size} 个来源",
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(
                text = "查看",
                onClick = onOpen,
                minHeight = 30.dp,
                insideMargin = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            )
            TextButton(
                text = "删除",
                colors = ButtonDefaults.textButtonColors(textColor = MiuixTheme.colorScheme.error),
                onClick = onDelete,
                minHeight = 30.dp,
                insideMargin = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun ResearchHistoryDetailDialog(
    record: ResearchReportRecord?,
    onDismiss: () -> Unit,
) {
    GlassDialog(
        show = record != null,
        backdrop = currentGlassOverlayBackdrop(),
        title = "研究报告",
        summary = record?.topic.orEmpty(),
        onDismissRequest = onDismiss,
    ) {
        if (record != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "${formatResearchTimestamp(record.createdAt)} · ${record.modelDisplayName} · ${record.sources.size} 个来源",
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                SelectionContainer {
                    StaticMarkdown(
                        content = record.reportMarkdown,
                        tone = MarkdownTone.Answer,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (record.sources.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "来源",
                        style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold),
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    record.sources.forEach { source ->
                        Text(
                            text = "[${source.index}] ${source.title} - ${source.url}",
                            style = MiuixTheme.textStyles.footnote2,
                            color = MiuixTheme.colorScheme.primary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 14.dp),
            ) {
                GlassDialogButton(
                    onClick = onDismiss,
                    role = GlassDialogButtonRole.Normal,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(text = "关闭", style = MiuixTheme.textStyles.button)
                }
            }
        }
    }
}

private fun DeepResearchPhase.stageLabel(): String = when (this) {
    DeepResearchPhase.IDLE -> "等待开始"
    DeepResearchPhase.PLANNING -> "计划 · 拆解子问题"
    DeepResearchPhase.SEARCHING -> "检索 · 搜索来源"
    DeepResearchPhase.READING -> "阅读 · 抓取正文"
    DeepResearchPhase.SYNTHESIZING -> "汇总 · 撰写报告"
    DeepResearchPhase.PAUSED -> "已暂停"
    DeepResearchPhase.COMPLETED -> "已完成"
    DeepResearchPhase.CANCELLED -> "已取消"
    DeepResearchPhase.ERROR -> "研究失败"
}

private fun formatResearchTimestamp(timestamp: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(timestamp))
