package io.github.mangi.eta.ui.screens.research

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.unit.Dp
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.Document
import top.yukonga.miuix.kmp.icon.symbol.Forward
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.icon.symbol.Notes
import top.yukonga.miuix.kmp.icon.symbol.Pause
import top.yukonga.miuix.kmp.icon.symbol.Play
import top.yukonga.miuix.kmp.icon.symbol.Show
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

private data class ResearchModelChoice(
    val providerId: String,
    val modelId: String,
    val label: String,
)

/**
 * 一次待落盘的导出请求：目标文件名与已格式化好的 Markdown 内容。
 */
private data class ResearchExportPayload(
    val fileName: String,
    val content: String,
)

private val DeepResearchPhase.isRunningPhase: Boolean
    get() = this == DeepResearchPhase.PLANNING ||
        this == DeepResearchPhase.SEARCHING ||
        this == DeepResearchPhase.READING ||
        this == DeepResearchPhase.SYNTHESIZING

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DeepResearchScreen(
    onBack: () -> Unit,
    onSendToChat: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val state by DeepResearchRepository.stateFlow.collectAsStateWithLifecycle()
    val topicState = remember { TextFieldState(state.topic) }
    val steeringState = remember { TextFieldState("") }
    val uiScope = rememberCoroutineScope()
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current

    var models by remember { mutableStateOf<List<ResearchModelChoice>>(emptyList()) }
    var selectedModelId by remember { mutableStateOf<String?>(null) }
    var showHistory by remember { mutableStateOf(false) }
    var reports by remember { mutableStateOf<List<ResearchReportRecord>>(emptyList()) }
    var historyDetail by remember { mutableStateOf<ResearchReportRecord?>(null) }
    var copied by remember { mutableStateOf(false) }
    var logsExpanded by remember { mutableStateOf(false) }
    var pendingExport by remember { mutableStateOf<ResearchExportPayload?>(null) }

    val isRunning = state.phase.isRunningPhase
    val isPaused = state.phase == DeepResearchPhase.PAUSED
    val hasReport = state.reportMarkdown.isNotBlank()

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/markdown"),
    ) { uri ->
        val payload = pendingExport
        pendingExport = null
        if (uri == null || payload == null) return@rememberLauncherForActivityResult
        uiScope.launch {
            val written = withContext(Dispatchers.IO) {
                runCatching {
                    val output = context.contentResolver.openOutputStream(uri)
                        ?: error("无法打开目标文件")
                    output.use { stream ->
                        stream.write(payload.content.toByteArray(Charsets.UTF_8))
                        stream.flush()
                    }
                }.isSuccess
            }
            Toast.makeText(
                context,
                if (written) "已导出 ${payload.fileName}" else "导出失败，请重试",
                if (written) Toast.LENGTH_SHORT else Toast.LENGTH_LONG,
            ).show()
        }
    }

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

    /** 当前选中模型的展示名，未选具体模型时回退到「默认模型」。 */
    fun currentReportModelLabel(): String =
        models.firstOrNull { it.modelId == selectedModelId }?.label ?: "默认模型"

    /** 把当前实时报告格式化为带元信息与来源列表的 Markdown。 */
    fun currentReportMarkdown(): String = buildResearchMarkdown(
        topic = state.topic,
        modelDisplayName = currentReportModelLabel(),
        createdAt = System.currentTimeMillis(),
        reportMarkdown = state.reportMarkdown,
        sources = state.sources,
    )

    /** 把历史记录格式化为带元信息与来源列表的 Markdown。 */
    fun historyReportMarkdown(record: ResearchReportRecord): String = buildResearchMarkdown(
        topic = record.topic,
        modelDisplayName = record.modelDisplayName,
        createdAt = record.createdAt,
        reportMarkdown = record.reportMarkdown,
        sources = record.sources,
    )

    /** 拉起系统保存面板导出 Markdown，写入结果由 ActivityResult 回调统一提示。 */
    fun exportMarkdown(markdown: String) {
        if (markdown.isBlank()) return
        val fileName = researchExportFileName()
        pendingExport = ResearchExportPayload(fileName = fileName, content = markdown)
        runCatching { exportLauncher.launch(fileName) }
            .onFailure {
                pendingExport = null
                Toast.makeText(context, "无法打开系统保存面板", Toast.LENGTH_SHORT).show()
            }
    }

    /** 把历史报告复制到剪贴板并给出一次性提示。 */
    fun copyHistoryReport(record: ResearchReportRecord) {
        @Suppress("DEPRECATION")
        clipboard.setText(AnnotatedString(record.reportMarkdown))
        Toast.makeText(context, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
    }

    ScaffoldPage(
        title = "深度研究",
        onBack = onBack,
        actions = {
            ResearchTopActionPill(
                text = "历史报告",
                active = showHistory,
                onClick = { showHistory = true },
                icon = MiuixIcons.Symbol.Notes,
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
                onCopy = { record -> copyHistoryReport(record) },
                onExport = { record -> exportMarkdown(historyReportMarkdown(record)) },
                onSendToChat = { record ->
                    val markdown = historyReportMarkdown(record)
                    historyDetail = null
                    onSendToChat(markdown)
                },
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
                        ResearchActionButton(
                            text = "开始深度研究",
                            icon = MiuixIcons.Symbol.Play,
                            primary = true,
                            enabled = !isRunning && !isPaused && topicState.text.isNotBlank(),
                            onClick = { startResearch() },
                            minHeight = 38.dp,
                            horizontalPadding = 18.dp,
                            verticalPadding = 7.dp,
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
                    onExport = { exportMarkdown(currentReportMarkdown()) },
                    onSendToChat = { onSendToChat(currentReportMarkdown()) },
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
    icon: VariableSymbol? = null,
) {
    val contentColor = if (active) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier
            .padding(end = 8.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(
                if (active) MiuixTheme.colorScheme.primary.copy(alpha = 0.14f)
                else MiuixTheme.colorScheme.surfaceContainer,
            )
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        if (icon != null) {
            Icon(
                painter = rememberSymbolPainter(icon),
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(14.dp),
            )
        }
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.Medium),
            color = contentColor,
        )
    }
}

/**
 * 深度研究页统一的带图标操作按钮：圆角胶囊底 + 14dp 语义图标 + 单行文案。
 */
@Composable
private fun ResearchActionButton(
    text: String,
    icon: VariableSymbol,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
    danger: Boolean = false,
    minHeight: Dp = 32.dp,
    horizontalPadding: Dp = 12.dp,
    verticalPadding: Dp = 5.dp,
) {
    val contentColor = when {
        !enabled -> MiuixTheme.colorScheme.onSurfaceVariantSummary.copy(alpha = 0.45f)
        danger -> MiuixTheme.colorScheme.error
        primary -> MiuixTheme.colorScheme.primary
        else -> MiuixTheme.colorScheme.onSurface
    }
    val backgroundColor = if (primary && enabled) {
        MiuixTheme.colorScheme.primary.copy(alpha = 0.12f)
    } else {
        MiuixTheme.colorScheme.surfaceContainer
    }
    Row(
        modifier = modifier
            .heightIn(min = minHeight)
            .clip(RoundedCornerShape(999.dp))
            .background(backgroundColor)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            painter = rememberSymbolPainter(icon),
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.Medium),
            color = contentColor,
            maxLines = 1,
        )
    }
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
                    ResearchActionButton(
                        text = "暂停",
                        icon = MiuixIcons.Symbol.Pause,
                        onClick = onPause,
                        minHeight = 34.dp,
                        horizontalPadding = 14.dp,
                        verticalPadding = 5.dp,
                    )
                    ResearchActionButton(
                        text = "停止",
                        icon = MiuixIcons.Symbol.Close1,
                        danger = true,
                        onClick = onCancel,
                        minHeight = 34.dp,
                        horizontalPadding = 14.dp,
                        verticalPadding = 5.dp,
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
                        ResearchActionButton(
                            text = "继续研究",
                            icon = MiuixIcons.Symbol.Play,
                            primary = true,
                            onClick = onResume,
                            minHeight = 36.dp,
                            horizontalPadding = 16.dp,
                            verticalPadding = 6.dp,
                        )
                        ResearchActionButton(
                            text = "停止",
                            icon = MiuixIcons.Symbol.Close1,
                            danger = true,
                            onClick = onCancel,
                            minHeight = 36.dp,
                            horizontalPadding = 14.dp,
                            verticalPadding = 6.dp,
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.Info),
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "点击来源查看 URL",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResearchReportCard(
    markdown: String,
    copied: Boolean,
    streaming: Boolean,
    onCopy: () -> Unit,
    onExport: () -> Unit,
    onSendToChat: () -> Unit,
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
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ResearchActionButton(
                    text = if (copied) "已复制" else "复制报告",
                    icon = MiuixIcons.Symbol.Copy,
                    onClick = onCopy,
                    minHeight = 32.dp,
                    horizontalPadding = 12.dp,
                    verticalPadding = 4.dp,
                )
                ResearchActionButton(
                    text = "导出 .md",
                    icon = MiuixIcons.Symbol.Document,
                    onClick = onExport,
                    minHeight = 32.dp,
                    horizontalPadding = 12.dp,
                    verticalPadding = 4.dp,
                )
                ResearchActionButton(
                    text = "发往对话",
                    icon = MiuixIcons.Symbol.Forward,
                    primary = true,
                    onClick = onSendToChat,
                    minHeight = 32.dp,
                    horizontalPadding = 12.dp,
                    verticalPadding = 4.dp,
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.Close1),
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(text = "关闭", style = MiuixTheme.textStyles.button)
                }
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
            ResearchActionButton(
                text = "查看",
                icon = MiuixIcons.Symbol.Show,
                onClick = onOpen,
                minHeight = 30.dp,
                horizontalPadding = 10.dp,
                verticalPadding = 4.dp,
            )
            ResearchActionButton(
                text = "删除",
                icon = MiuixIcons.Symbol.Delete,
                danger = true,
                onClick = onDelete,
                minHeight = 30.dp,
                horizontalPadding = 10.dp,
                verticalPadding = 4.dp,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResearchHistoryDetailDialog(
    record: ResearchReportRecord?,
    onDismiss: () -> Unit,
    onCopy: (ResearchReportRecord) -> Unit,
    onExport: (ResearchReportRecord) -> Unit,
    onSendToChat: (ResearchReportRecord) -> Unit,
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
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ResearchActionButton(
                    text = "复制",
                    icon = MiuixIcons.Symbol.Copy,
                    onClick = { onCopy(record) },
                    minHeight = 36.dp,
                    horizontalPadding = 14.dp,
                    verticalPadding = 5.dp,
                )
                ResearchActionButton(
                    text = "导出 .md",
                    icon = MiuixIcons.Symbol.Document,
                    onClick = { onExport(record) },
                    minHeight = 36.dp,
                    horizontalPadding = 14.dp,
                    verticalPadding = 5.dp,
                )
                ResearchActionButton(
                    text = "发往对话",
                    icon = MiuixIcons.Symbol.Forward,
                    primary = true,
                    onClick = { onSendToChat(record) },
                    minHeight = 36.dp,
                    horizontalPadding = 14.dp,
                    verticalPadding = 5.dp,
                )
                GlassDialogButton(
                    onClick = onDismiss,
                    role = GlassDialogButtonRole.Normal,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            painter = rememberSymbolPainter(MiuixIcons.Symbol.Close1),
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = "关闭",
                            style = MiuixTheme.textStyles.button,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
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

/**
 * 默认导出文件名：`deep-research-<yyyyMMdd-HHmmss>.md`。
 */
private fun researchExportFileName(): String {
    val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
    return "deep-research-$stamp.md"
}

/**
 * 把研究报告整理成标准 Markdown：一级标题、生成时间 / 模型 / 来源数量元信息、
 * 正文以及按序号排列的参考来源列表。
 *
 * @param topic 研究课题，用作报告标题。
 * @param modelDisplayName 生成报告所用模型的展示名。
 * @param createdAt 报告生成时间戳（毫秒）。
 * @param reportMarkdown 模型产出的 Markdown 正文。
 * @param sources 本次研究抓取到的来源列表。
 */
private fun buildResearchMarkdown(
    topic: String,
    modelDisplayName: String,
    createdAt: Long,
    reportMarkdown: String,
    sources: List<ResearchSourceItem>,
): String {
    val title = topic.trim().ifEmpty { "深度研究报告" }
    val body = reportMarkdown.trim()
    return buildString {
        append("# ").append(title).append("\n\n")
        append("> 生成时间：").append(formatResearchTimestamp(createdAt)).append("  \n")
        append("> 研究模型：").append(modelDisplayName.trim().ifEmpty { "默认模型" }).append("  \n")
        append("> 参考来源：").append(sources.size).append(" 个").append("\n\n")
        append("---").append("\n\n")
        append(body.ifEmpty { "（本次研究未产出正文内容）" }).append("\n")
        if (sources.isNotEmpty()) {
            append("\n## 参考来源\n\n")
            sources.sortedBy { it.index }.forEach { source ->
                val url = source.url.trim()
                val label = source.title.trim().ifEmpty { url }
                    .replace("[", "\\[")
                    .replace("]", "\\]")
                append("${source.index}. [").append(label).append("](").append(url).append(")")
                if (source.fetchedChars > 0) {
                    append(" · 已抓取 ").append(source.fetchedChars).append(" 字")
                }
                append("\n")
            }
        }
    }
}
