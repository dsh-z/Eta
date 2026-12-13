package io.github.mangi.eta.ui.screens.workflow

import android.content.ClipData
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.agent.workflow.WorkflowDefinition
import io.github.mangi.eta.agent.workflow.WorkflowRepository
import io.github.mangi.eta.agent.workflow.WorkflowRunResult
import io.github.mangi.eta.agent.workflow.WorkflowRunner
import io.github.mangi.eta.agent.workflow.WorkflowStep
import io.github.mangi.eta.agent.workflow.WorkflowStepRunResult
import io.github.mangi.eta.agent.workflow.WorkflowStepType
import io.github.mangi.eta.agent.workflow.defaultTitle
import io.github.mangi.eta.agent.workflow.workflowRequiresInput
import io.github.mangi.eta.ui.components.DshPalette
import io.github.mangi.eta.ui.components.DshSurfaceCard
import io.github.mangi.eta.ui.components.DshTagBadge
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.TopBarActionButton
import io.github.mangi.eta.ui.components.rememberDraftTextFieldState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 可视化工作流编排页。
 *
 * 角色：工作流配置 CRUD + 一键试跑 + 结果回流。
 * - [onSendToChat]：把一次成功运行的最终输出直接发到对话；
 * - [onCreateScheduledTask]：以 `workflow:<id>` 为提示词跳到定时任务创建页。
 *
 * 两个回调都带默认空实现，导航层未接线时页面照常可用。
 *
 * 说明：本页新增文案暂以中文常量内联，避免在四路并发阶段改动 strings.xml
 * 造成资源表冲突；汇总接线时可统一外置为 R.string。
 */
@Composable
internal fun WorkflowsScreen(
    onBack: () -> Unit,
    onSendToChat: (String) -> Unit = {},
    onCreateScheduledTask: (initialName: String, initialPrompt: String) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current

    var workflows by remember { mutableStateOf(emptyList<WorkflowDefinition>()) }
    var loaded by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<WorkflowDefinition?>(null) }
    var deleting by remember { mutableStateOf<WorkflowDefinition?>(null) }
    var runningWorkflow by remember { mutableStateOf<WorkflowDefinition?>(null) }
    // 需要动态入参的工作流先挂起，等用户确认参数后再真正开跑。
    var pendingInputWorkflow by remember { mutableStateOf<WorkflowDefinition?>(null) }
    // 记录本次运行使用的入参，供「再次运行」复用而不必重新输入。
    var lastRunInput by remember { mutableStateOf("") }
    // 试跑跑在 IO 线程，面板状态必须线程安全：统一走 MutableStateFlow，再由 Compose 收集。
    val runPanelFlow = remember { MutableStateFlow<WorkflowRunPanelState?>(null) }
    val runPanel by runPanelFlow.collectAsStateWithLifecycle()
    var runJob by remember { mutableStateOf<Job?>(null) }

    suspend fun reload() {
        workflows = withContext(Dispatchers.IO) { WorkflowRepository.listWorkflows(context) }
    }

    LaunchedEffect(Unit) {
        reload()
        loaded = true
    }

    DisposableEffect(Unit) {
        onDispose { runJob?.cancel() }
    }

    val startRun: (WorkflowDefinition, String) -> Unit = { workflow, userInput ->
        runJob?.cancel()
        lastRunInput = userInput
        runningWorkflow = workflow
        runPanelFlow.value = WorkflowRunPanelState(workflowName = workflow.name.ifBlank { workflow.id })
        // 工作流步骤含阻塞式模型 / Shell / HTTP 调用，整段试跑放到 Dispatchers.IO，避免主线程 ANR。
        runJob = scope.launch(Dispatchers.IO) {
            val result = try {
                WorkflowRunner.run(
                    context = context,
                    workflow = workflow,
                    allowShell = true,
                    userInput = userInput,
                    onStepProgress = progress@{ index, stepResult ->
                        val current = runPanelFlow.value ?: return@progress
                        runPanelFlow.value = if (stepResult == null) {
                            current.copy(activeIndex = index)
                        } else {
                            current.copy(activeIndex = -1, results = current.results + stepResult)
                        }
                    },
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                WorkflowRunResult(
                    workflowId = workflow.id,
                    success = false,
                    stepResults = runPanelFlow.value?.results.orEmpty(),
                    finalOutput = "",
                    errorMessage = failure.message?.takeIf { it.isNotBlank() }
                        ?: failure.javaClass.simpleName,
                )
            }
            runPanelFlow.value = runPanelFlow.value?.copy(
                running = false,
                activeIndex = -1,
                success = result.success,
                finalOutput = result.finalOutput,
                errorMessage = result.errorMessage,
            )
        }
    }

    /** 含 `{{input}}` 的工作流先收集参数；其余保持一键直跑。 */
    val requestRun: (WorkflowDefinition) -> Unit = { workflow ->
        if (workflowRequiresInput(workflow)) {
            pendingInputWorkflow = workflow
        } else {
            startRun(workflow, "")
        }
    }

    /** 卡片与运行面板共用的「转定时任务」：触发码固定为 `workflow:<id>`。 */
    val scheduleTask: (WorkflowDefinition) -> Unit = { workflow ->
        onCreateScheduledTask(
            workflow.name.ifBlank { workflow.id },
            "workflow:${workflow.id}",
        )
    }

    val saveWorkflow: (WorkflowDefinition) -> Unit = { draft ->
        scope.launch {
            val normalized = draft.copy(
                name = draft.name.trim().ifBlank { "未命名工作流" },
                steps = draft.steps.map { step ->
                    step.copy(
                        title = step.title.trim().ifBlank { step.type.defaultTitle() },
                        timeoutSeconds = step.timeoutSeconds.coerceIn(1, 600),
                    )
                },
            )
            workflows = withContext(Dispatchers.IO) {
                WorkflowRepository.saveWorkflow(context, normalized)
                WorkflowRepository.listWorkflows(context)
            }
            editing = null
            Toast.makeText(context, "已保存工作流「${normalized.name}」", Toast.LENGTH_SHORT).show()
        }
    }

    val createWorkflow: () -> Unit = { editing = newWorkflowDefinition() }

    ScaffoldPage(
        title = "工作流",
        onBack = onBack,
        actions = {
            TopBarActionButton(
                icon = MiuixIcons.Symbol.Add,
                contentDescription = "新建工作流",
                onClick = createWorkflow,
            )
        },
    ) {
        item(key = "workflow_intro") {
            Text(
                text = "把模型提示词、终端脚本、HTTP 请求、通知与延时串成可复用流程；" +
                    "定时任务提示词填写 workflow:<id> 即可自动触发。",
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
        if (loaded && workflows.isEmpty()) {
            item(key = "workflow_empty") {
                EmptyWorkflowsCard(onCreate = createWorkflow)
            }
        }
        workflows.forEach { workflow ->
            item(key = workflow.id) {
                WorkflowCard(
                    workflow = workflow,
                    onRun = { requestRun(workflow) },
                    onEdit = { editing = workflow },
                    onScheduleTask = { scheduleTask(workflow) },
                    onCopyTrigger = {
                        val code = "workflow:${workflow.id}"
                        scope.launch {
                            try {
                                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(null, code)))
                            } catch (_: Throwable) {
                                // 剪贴板服务偶发不可用：提示仍然展示触发码，不阻断页面。
                            }
                            Toast.makeText(context, "已复制定时触发码：$code", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onDelete = { deleting = workflow },
                )
            }
        }
        item(key = "workflow_footer") {
            Text(
                text = "步骤按从上到下的顺序执行；任一步失败会立即中断，运行面板保留每步耗时与输出。",
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 16.dp).padding(top = 6.dp, bottom = 12.dp),
            )
        }
    }

    editing?.let { draft ->
        WorkflowEditorDialog(
            initial = draft,
            onDismiss = { editing = null },
            onSave = saveWorkflow,
        )
    }

    deleting?.let { target ->
        ConfirmDeleteDialog(
            name = target.name,
            onDismiss = { deleting = null },
            onConfirm = {
                scope.launch {
                    workflows = withContext(Dispatchers.IO) {
                        WorkflowRepository.deleteWorkflow(context, target.id)
                        WorkflowRepository.listWorkflows(context)
                    }
                    deleting = null
                    Toast.makeText(context, "已删除工作流「${target.name}」", Toast.LENGTH_SHORT).show()
                }
            },
        )
    }

    runningWorkflow?.let { workflow ->
        WorkflowRunDialog(
            workflow = workflow,
            panel = runPanel,
            onStop = {
                runJob?.cancel()
                runPanelFlow.value = runPanelFlow.value?.copy(running = false)
            },
            onRerun = { startRun(workflow, lastRunInput) },
            onSendToChat = onSendToChat,
            onScheduleTask = { scheduleTask(workflow) },
            onDismiss = {
                runJob?.cancel()
                runJob = null
                runningWorkflow = null
                runPanelFlow.value = null
            },
        )
    }

    pendingInputWorkflow?.let { workflow ->
        WorkflowRunInputDialog(
            workflow = workflow,
            onDismiss = { pendingInputWorkflow = null },
            onConfirm = { input ->
                pendingInputWorkflow = null
                startRun(workflow, input)
            },
        )
    }
}

/** 运行前收集 `{{input}}` 参数；确认后把文本原样交给 [WorkflowRunner.run] 的 `userInput`。 */
@Composable
private fun WorkflowRunInputDialog(
    workflow: WorkflowDefinition,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var inputText by remember(workflow.id) { mutableStateOf("") }
    val inputState = rememberDraftTextFieldState(inputText) { inputText = it }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        DshSurfaceCard(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            contentPadding = PaddingValues(14.dp),
        ) {
            Text(
                text = "运行参数：${workflow.name.ifBlank { workflow.id }}",
                style = MiuixTheme.textStyles.body1.copy(fontWeight = FontWeight.SemiBold),
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "该工作流的步骤里包含 {{input}}，运行前需要先填写本次参数；" +
                    "参数会同时替换所有 {{input}} 占位符。",
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(10.dp))
            TextField(
                state = inputState,
                lineLimits = TextFieldLineLimits.Default,
                label = "运行参数",
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 84.dp),
            )
            Spacer(Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                DshTagBadge(
                    text = "取消",
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    onClick = onDismiss,
                )
                Spacer(Modifier.width(8.dp))
                DshTagBadge(
                    text = "开始运行",
                    color = MiuixTheme.colorScheme.primary,
                    onClick = { onConfirm(inputState.text.toString()) },
                )
            }
        }
    }
}

@Composable
private fun EmptyWorkflowsCard(onCreate: () -> Unit) {
    DshSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentPadding = PaddingValues(16.dp),
    ) {
        Text(
            text = "还没有工作流",
            style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold),
            color = MiuixTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "从空白流程开始，或用内置示例改造：模型总结 → 通知、命令巡检 → 模型分析、" +
                "HTTP 抓取 → 模型摘要。",
            fontSize = 13.sp,
            lineHeight = 19.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(12.dp))
        DshTagBadge(text = "新建工作流", color = MiuixTheme.colorScheme.primary, onClick = onCreate)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WorkflowCard(
    workflow: WorkflowDefinition,
    onRun: () -> Unit,
    onEdit: () -> Unit,
    onCopyTrigger: () -> Unit,
    onScheduleTask: () -> Unit,
    onDelete: () -> Unit,
) {
    DshSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentPadding = PaddingValues(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = workflow.name,
                    style = MiuixTheme.textStyles.body1.copy(fontWeight = FontWeight.SemiBold),
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "${workflow.steps.size} 个步骤 · 更新于 ${formatUpdatedAt(workflow.updatedAt)}",
                    fontSize = 12.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            DshTagBadge(text = "运行", color = MiuixTheme.colorScheme.primary, onClick = onRun)
        }
        if (workflow.description.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = workflow.description,
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (workflow.steps.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            StepTypeFlow(workflow.steps)
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = "定时触发码：workflow:${workflow.id}",
            fontSize = 11.5.sp,
            fontFamily = FontFamily.Monospace,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (workflowRequiresInput(workflow)) {
            Spacer(Modifier.height(3.dp))
            Text(
                text = "运行时需填写 {{input}} 参数",
                fontSize = 11.5.sp,
                color = DshPalette.orange(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DshTagBadge(
                text = "编辑",
                color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                onClick = onEdit,
            )
            DshTagBadge(
                text = "定时任务",
                color = MiuixTheme.colorScheme.primary,
                onClick = onScheduleTask,
            )
            DshTagBadge(
                text = "复制定时触发码",
                color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                onClick = onCopyTrigger,
            )
            DshTagBadge(text = "删除", color = DshPalette.red(), onClick = onDelete)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StepTypeFlow(steps: List<WorkflowStep>) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        steps.forEachIndexed { index, step ->
            DshTagBadge(
                text = "#${index + 1} ${step.type.label()}",
                color = stepTypeColor(step.type),
            )
        }
    }
}

@Composable
private fun ConfirmDeleteDialog(
    name: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        DshSurfaceCard(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "删除工作流？",
                style = MiuixTheme.textStyles.body1.copy(fontWeight = FontWeight.SemiBold),
                color = MiuixTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "「$name」及其所有步骤配置会被移除；已创建的定时任务不会自动删除，" +
                    "但其 workflow 触发码将找不到目标。",
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(14.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                DshTagBadge(
                    text = "取消",
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    onClick = onDismiss,
                )
                Spacer(Modifier.width(8.dp))
                DshTagBadge(text = "删除", color = DshPalette.red(), onClick = onConfirm)
            }
        }
    }
}

private data class WorkflowRunPanelState(
    val workflowName: String,
    val activeIndex: Int = -1,
    val results: List<WorkflowStepRunResult> = emptyList(),
    val running: Boolean = true,
    val success: Boolean = false,
    val finalOutput: String = "",
    val errorMessage: String? = null,
)

@Composable
private fun WorkflowRunDialog(
    workflow: WorkflowDefinition,
    panel: WorkflowRunPanelState?,
    onStop: () -> Unit,
    onRerun: () -> Unit,
    onSendToChat: (String) -> Unit,
    onScheduleTask: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        DshSurfaceCard(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 640.dp)
                .padding(horizontal = 12.dp),
            contentPadding = PaddingValues(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "运行：${panel?.workflowName ?: workflow.name}",
                        style = MiuixTheme.textStyles.body1.copy(fontWeight = FontWeight.SemiBold),
                        color = MiuixTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = if (panel == null) {
                            "准备中"
                        } else if (panel.running) {
                            "执行中 · 共 ${workflow.steps.size} 步"
                        } else if (panel.success) {
                            "全部步骤成功"
                        } else {
                            "执行中断"
                        },
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                if (panel?.running == true) {
                    DshTagBadge(text = "停止", color = DshPalette.red(), onClick = onStop)
                } else {
                    DshTagBadge(
                        text = "再次运行",
                        color = MiuixTheme.colorScheme.primary,
                        onClick = onRerun,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 430.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                workflow.steps.forEachIndexed { index, step ->
                    val result = panel?.results?.firstOrNull { it.stepId == step.id }
                    RunStepRow(
                        index = index,
                        step = step,
                        result = result,
                        running = panel?.running == true,
                        active = panel?.activeIndex == index,
                    )
                }
                panel?.errorMessage?.takeIf { it.isNotBlank() }?.let { error ->
                    Text(
                        text = error,
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                        color = DshPalette.red(),
                    )
                }
                // 运行结束且存在输出即可回流：失败时也允许把已完成步骤的产物发到对话。
                val finishedPanel = panel?.takeIf { !it.running }
                if (finishedPanel != null && finishedPanel.finalOutput.isNotBlank()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(MiuixTheme.colorScheme.surfaceContainerHigh)
                            .padding(10.dp),
                    ) {
                        Text(
                            text = "最终输出",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = finishedPanel.finalOutput.take(2000),
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = MiuixTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            DshTagBadge(
                                text = "发往对话",
                                color = MiuixTheme.colorScheme.primary,
                                onClick = {
                                    onSendToChat(finishedPanel.finalOutput)
                                    onDismiss()
                                },
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                DshTagBadge(
                    text = "定时任务",
                    color = MiuixTheme.colorScheme.primary,
                    onClick = {
                        onDismiss()
                        onScheduleTask()
                    },
                )
                Spacer(Modifier.width(8.dp))
                DshTagBadge(
                    text = "关闭",
                    color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                    onClick = onDismiss,
                )
            }
        }
    }
}

@Composable
private fun RunStepRow(
    index: Int,
    step: WorkflowStep,
    result: WorkflowStepRunResult?,
    running: Boolean,
    active: Boolean,
) {
    val statusColor = when {
        result == null && active -> DshPalette.orange()
        result == null -> MiuixTheme.colorScheme.onSurfaceVariantSummary
        result.success -> DshPalette.green()
        else -> DshPalette.red()
    }
    val statusText = when {
        result == null && active -> "运行中…"
        result == null && running -> "等待"
        result == null -> "未执行"
        result.success -> "成功"
        else -> "失败"
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(MiuixTheme.colorScheme.surfaceContainer)
            .border(0.7.dp, statusColor.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (result == null && !active) "○" else if (result?.success == true) "✓" else if (result != null) "✗" else "…",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = statusColor,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "#${index + 1} ${step.title.ifBlank { step.type.defaultTitle() }}",
                style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.Medium),
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = statusText,
                fontSize = 11.5.sp,
                color = statusColor,
            )
            if (result != null) {
                Spacer(Modifier.width(6.dp))
                Text(
                    text = formatElapsed(result.elapsedMs),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
        Text(
            text = step.type.label() + " · " + stepTemplateHint(step.type),
            fontSize = 11.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (result != null && result.output.isNotBlank()) {
            Text(
                text = result.output.take(400),
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                fontFamily = FontFamily.Monospace,
                color = if (result.success) {
                    MiuixTheme.colorScheme.onSurface
                } else {
                    DshPalette.red()
                },
                maxLines = 6,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun WorkflowEditorDialog(
    initial: WorkflowDefinition,
    onDismiss: () -> Unit,
    onSave: (WorkflowDefinition) -> Unit,
) {
    var draft by remember(initial.id) { mutableStateOf(initial) }
    var validationMessage by remember(initial.id) { mutableStateOf<String?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        DshSurfaceCard(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.94f)
                .padding(horizontal = 12.dp),
            contentPadding = PaddingValues(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "编辑工作流",
                        style = MiuixTheme.textStyles.body1.copy(fontWeight = FontWeight.SemiBold),
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "定时触发码：workflow:${draft.id}",
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                DshTagBadge(
                    text = "保存",
                    color = MiuixTheme.colorScheme.primary,
                    onClick = {
                        when {
                            draft.name.isBlank() -> validationMessage = "请先填写工作流名称"
                            draft.steps.isEmpty() -> validationMessage = "请至少添加一个步骤"
                            else -> {
                                validationMessage = null
                                onSave(draft)
                            }
                        }
                    },
                )
                Spacer(Modifier.width(8.dp))
                DshTagBadge(
                    text = "取消",
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    onClick = onDismiss,
                )
            }
            Spacer(Modifier.height(8.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val nameState = rememberDraftTextFieldState(draft.name) { draft = draft.copy(name = it) }
                val descriptionState = rememberDraftTextFieldState(draft.description) {
                    draft = draft.copy(description = it)
                }
                TextField(
                    state = nameState,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    label = "工作流名称",
                    modifier = Modifier.fillMaxWidth(),
                )
                TextField(
                    state = descriptionState,
                    lineLimits = TextFieldLineLimits.Default,
                    label = "描述（可选）",
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "占位符：{{prev}} = 上一步输出，{{step1}} / {{step2}} = 第 N 步输出，" +
                        "{{input}} = 运行时填写的参数；越界占位符会保持原样。",
                    fontSize = 11.5.sp,
                    lineHeight = 17.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                draft.steps.forEachIndexed { index, step ->
                    key(step.id) {
                        StepEditorCard(
                            index = index,
                            step = step,
                            stepCount = draft.steps.size,
                            onChange = { updated ->
                                draft = draft.copy(
                                    steps = draft.steps.map { if (it.id == updated.id) updated else it },
                                )
                            },
                            onMoveUp = {
                                draft = draft.copy(steps = draft.steps.swap(index, index - 1))
                            },
                            onMoveDown = {
                                draft = draft.copy(steps = draft.steps.swap(index, index + 1))
                            },
                            onRemove = {
                                draft = draft.copy(
                                    steps = draft.steps.filterIndexed { i, _ -> i != index },
                                )
                            },
                        )
                    }
                }
                DshTagBadge(
                    text = "+ 添加步骤",
                    color = MiuixTheme.colorScheme.primary,
                    onClick = {
                        draft = draft.copy(steps = draft.steps + newWorkflowStep(draft.steps.size))
                    },
                )
                validationMessage?.let { message ->
                    Text(
                        text = message,
                        fontSize = 12.sp,
                        color = DshPalette.red(),
                    )
                }
                Spacer(Modifier.height(4.dp))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StepEditorCard(
    index: Int,
    step: WorkflowStep,
    stepCount: Int,
    onChange: (WorkflowStep) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: () -> Unit,
) {
    val titleState = rememberDraftTextFieldState(step.title) {
        onChange(step.copy(title = it))
    }
    val templateState = rememberDraftTextFieldState(step.template) {
        onChange(step.copy(template = it))
    }
    val timeoutState = rememberDraftTextFieldState(step.timeoutSeconds.toString()) { raw ->
        val digits = raw.filter(Char::isDigit).take(3)
        if (digits.isNotEmpty()) {
            onChange(step.copy(timeoutSeconds = digits.toInt().coerceIn(1, 600)))
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MiuixTheme.colorScheme.surfaceContainer)
            .border(
                0.7.dp,
                MiuixTheme.colorScheme.dividerLine,
                RoundedCornerShape(10.dp),
            )
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "步骤 ${index + 1}",
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            if (index > 0) {
                DshTagBadge(
                    text = "↑",
                    color = MiuixTheme.colorScheme.primary,
                    onClick = onMoveUp,
                )
            }
            if (index < stepCount - 1) {
                DshTagBadge(
                    text = "↓",
                    color = MiuixTheme.colorScheme.primary,
                    onClick = onMoveDown,
                )
            }
            Spacer(Modifier.width(4.dp))
            IconButton(onClick = onRemove) {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Delete),
                    contentDescription = "删除步骤",
                    tint = DshPalette.red(),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            WorkflowStepType.entries.forEach { type ->
                DshTagBadge(
                    text = type.label(),
                    color = stepTypeColor(type),
                    selected = step.type == type,
                    onClick = { onChange(step.copy(type = type)) },
                )
            }
        }
        TextField(
            state = titleState,
            lineLimits = TextFieldLineLimits.SingleLine,
            label = "步骤标题",
            modifier = Modifier.fillMaxWidth(),
        )
        TextField(
            state = templateState,
            lineLimits = TextFieldLineLimits.Default,
            label = stepTemplateLabel(step.type),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 84.dp),
        )
        Text(
            text = stepTemplateHint(step.type),
            fontSize = 11.sp,
            lineHeight = 16.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        TextField(
            state = timeoutState,
            lineLimits = TextFieldLineLimits.SingleLine,
            label = "超时（秒）",
            modifier = Modifier.fillMaxWidth(),
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DshTagBadge(
                text = "插入 {{prev}}",
                color = MiuixTheme.colorScheme.primary,
                onClick = {
                    templateState.setTextAndPlaceCursorAtEnd(
                        templateState.text.toString() + "{{prev}}",
                    )
                },
            )
            DshTagBadge(
                text = "插入 {{input}}",
                color = DshPalette.orange(),
                onClick = {
                    templateState.setTextAndPlaceCursorAtEnd(
                        templateState.text.toString() + "{{input}}",
                    )
                },
            )
        }
    }
}

private fun newWorkflowDefinition(): WorkflowDefinition = WorkflowDefinition(
    id = "wf-" + UUID.randomUUID().toString().replace("-", "").take(10),
    name = "",
    description = "",
    steps = listOf(newWorkflowStep(0)),
)

private fun newWorkflowStep(index: Int): WorkflowStep = WorkflowStep(
    id = "step-" + UUID.randomUUID().toString().replace("-", "").take(10) + "-$index",
    type = WorkflowStepType.MODEL_PROMPT,
    title = "步骤 ${index + 1}",
    template = "",
    timeoutSeconds = 60,
)

private fun List<WorkflowStep>.swap(from: Int, to: Int): List<WorkflowStep> {
    if (from !in indices || to !in indices) return this
    val mutable = toMutableList()
    val item = mutable.removeAt(from)
    mutable.add(to, item)
    return mutable
}

@Composable
private fun stepTypeColor(type: WorkflowStepType): Color = when (type) {
    WorkflowStepType.MODEL_PROMPT -> DshPalette.purple()
    WorkflowStepType.SHELL -> DshPalette.cyan()
    WorkflowStepType.HTTP -> DshPalette.blue()
    WorkflowStepType.NOTIFY -> DshPalette.green()
    WorkflowStepType.DELAY -> DshPalette.orange()
}

private fun WorkflowStepType.label(): String = when (this) {
    WorkflowStepType.MODEL_PROMPT -> "模型提示词"
    WorkflowStepType.SHELL -> "终端脚本"
    WorkflowStepType.HTTP -> "HTTP 请求"
    WorkflowStepType.NOTIFY -> "发送通知"
    WorkflowStepType.DELAY -> "延时等待"
}

private fun stepTemplateLabel(type: WorkflowStepType): String = when (type) {
    WorkflowStepType.MODEL_PROMPT -> "提示词模板"
    WorkflowStepType.SHELL -> "Shell 命令"
    WorkflowStepType.HTTP -> "请求模板"
    WorkflowStepType.NOTIFY -> "通知正文"
    WorkflowStepType.DELAY -> "延时秒数"
}

private fun stepTemplateHint(type: WorkflowStepType): String = when (type) {
    WorkflowStepType.MODEL_PROMPT -> "支持 {{prev}} / {{stepN}} / {{input}}；纯文本问答，不挂工具。"
    WorkflowStepType.SHELL -> "例如 df -h /data，非 0 退出码视为失败；可用 {{input}} 注入运行参数。"
    WorkflowStepType.HTTP -> "第一行 GET/POST URL；POST 时其余行作为请求体，响应截断 16KB。"
    WorkflowStepType.NOTIFY -> "通知正文，通常填写 {{prev}} 推送上游结果。"
    WorkflowStepType.DELAY -> "例如 30，上限 300 秒。"
}

private fun formatElapsed(ms: Long): String =
    if (ms < 1000L) "${ms}ms" else String.format(Locale.US, "%.1fs", ms / 1000.0)

private fun formatUpdatedAt(ms: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))
