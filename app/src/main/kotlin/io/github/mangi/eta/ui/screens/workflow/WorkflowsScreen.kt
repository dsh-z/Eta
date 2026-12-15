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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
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
import io.github.mangi.eta.agent.workflow.WorkflowRunHistoryRecord
import io.github.mangi.eta.agent.workflow.WorkflowRunner
import io.github.mangi.eta.agent.workflow.WorkflowStep
import io.github.mangi.eta.agent.workflow.WorkflowStepRunResult
import io.github.mangi.eta.agent.workflow.WorkflowStepType
import io.github.mangi.eta.agent.workflow.WorkflowTemplatePreset
import io.github.mangi.eta.agent.workflow.defaultTitle
import io.github.mangi.eta.agent.workflow.friendlyWorkflowErrorMessage
import io.github.mangi.eta.agent.workflow.toWorkflowDefinition
import io.github.mangi.eta.agent.workflow.validateWorkflow
import io.github.mangi.eta.agent.workflow.workflowNameError
import io.github.mangi.eta.agent.workflow.workflowRequiresInput
import io.github.mangi.eta.agent.workflow.workflowStepTemplateError
import io.github.mangi.eta.agent.workflow.workflowTemplatePresets
import io.github.mangi.eta.agent.workflow.workflowTimeoutSecondsError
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
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.CollapseList
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.Edit
import top.yukonga.miuix.kmp.icon.symbol.Error2
import top.yukonga.miuix.kmp.icon.symbol.ListView
import top.yukonga.miuix.kmp.icon.symbol.Notes
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.icon.symbol.Play
import top.yukonga.miuix.kmp.icon.symbol.Waiting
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
    var runSession by remember { mutableStateOf(0) }
    var historyVisible by remember { mutableStateOf(false) }
    var historyRecords by remember { mutableStateOf(emptyList<WorkflowRunHistoryRecord>()) }

    LaunchedEffect(Unit) {
        try {
            workflows = withContext(Dispatchers.IO) { WorkflowRepository.listWorkflows(context) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            // 读取失败不能静默：至少告诉用户列表为什么是空的，而不是误以为工作流被删光。
            Toast.makeText(
                context,
                "读取工作流失败：" + friendlyWorkflowErrorMessage(failure, "本地存储读取异常"),
                Toast.LENGTH_LONG,
            ).show()
        }
        loaded = true
    }

    DisposableEffect(Unit) {
        onDispose { runJob?.cancel() }
    }

    val startRun: (WorkflowDefinition, String) -> Unit = { workflow, userInput ->
        runJob?.cancel()
        lastRunInput = userInput
        runningWorkflow = workflow
        val session = runSession + 1
        runSession = session
        runPanelFlow.value = WorkflowRunPanelState(workflowName = workflow.name.ifBlank { workflow.id })
        // 工作流步骤含阻塞式模型 / Shell / HTTP 调用，整段试跑放到 Dispatchers.IO，避免主线程 ANR。
        runJob = scope.launch(Dispatchers.IO) {
            try {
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
                    // 统一包装成中文提示：保留关键原因，但不把裸异常类名 / 栈暴露给用户。
                    WorkflowRunResult(
                        workflowId = workflow.id,
                        success = false,
                        stepResults = runPanelFlow.value?.results.orEmpty(),
                        finalOutput = "",
                        errorMessage = friendlyWorkflowErrorMessage(
                            failure = failure,
                            fallback = "工作流启动失败，请检查步骤配置后重试",
                        ),
                    )
                }
                runPanelFlow.value = runPanelFlow.value?.copy(
                    running = false,
                    activeIndex = -1,
                    success = result.success,
                    finalOutput = result.finalOutput,
                    errorMessage = result.errorMessage,
                )
                // 运行结束即写执行历史；持久化失败不能影响本次结果展示。
                try {
                    WorkflowRepository.appendRunHistory(
                        context,
                        WorkflowRunHistoryRecord(
                            id = "run-" + UUID.randomUUID().toString().replace("-", "").take(12),
                            workflowId = workflow.id,
                            workflowName = workflow.name.ifBlank { workflow.id },
                            executedAtMs = System.currentTimeMillis(),
                            success = result.success,
                            finalOutput = result.finalOutput,
                            errorMessage = result.errorMessage,
                            stepResults = result.stepResults,
                        ),
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    // 历史记录写入失败时保持运行结果可用。
                }
            } finally {
                // 取消（含 CancellationException）或异常退出时也要收尾，避免面板停在 running=true。
                // 仅当仍是当前这次运行时才更新，防止旧任务取消后的 finally 覆盖新任务状态。
                if (runSession == session) {
                    runPanelFlow.value = runPanelFlow.value?.copy(running = false, activeIndex = -1)
                }
            }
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
            val issues = validateWorkflow(draft)
            val normalized = draft.copy(
                name = draft.name.trim().ifBlank { "未命名工作流" },
                steps = draft.steps.map { step ->
                    step.copy(
                        title = step.title.trim().ifBlank { step.type.defaultTitle() },
                        timeoutSeconds = step.timeoutSeconds.coerceIn(1, 600),
                        maxRetries = step.maxRetries.coerceIn(0, 3),
                        continueOnFailure = step.continueOnFailure,
                    )
                },
            )
            if (issues.isNotEmpty()) {
                Toast.makeText(context, "保存失败：${issues.first()}", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val latest = try {
                withContext(Dispatchers.IO) {
                    WorkflowRepository.saveWorkflow(context, normalized)
                    WorkflowRepository.listWorkflows(context)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                // 保存失败时保留弹窗与草稿，避免用户辛苦填写的步骤被静默丢弃。
                Toast.makeText(
                    context,
                    "保存失败：" + friendlyWorkflowErrorMessage(failure, "本地存储写入异常，请重试"),
                    Toast.LENGTH_LONG,
                ).show()
                return@launch
            }
            workflows = latest
            editing = null
            Toast.makeText(context, "已保存工作流「${normalized.name}」", Toast.LENGTH_SHORT).show()
        }
    }

    val createWorkflow: () -> Unit = { editing = newWorkflowDefinition() }

    /** 从空列表卡片一键用预设新建：分配新 id，再打开编辑器让用户微调。 */
    val createFromPreset: (WorkflowTemplatePreset) -> Unit = { preset ->
        editing = preset.toWorkflowDefinition(newWorkflowId())
    }

    /** 打开历史弹窗时从持久化仓库重新读取，避免看到过期的运行记录。 */
    val openHistory: () -> Unit = {
        historyVisible = true
        scope.launch {
            historyRecords = try {
                withContext(Dispatchers.IO) { WorkflowRepository.listRunHistory(context) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                Toast.makeText(
                    context,
                    "读取执行历史失败：" + friendlyWorkflowErrorMessage(failure, "本地存储读取异常"),
                    Toast.LENGTH_LONG,
                ).show()
                emptyList()
            }
        }
    }

    val clearHistory: () -> Unit = {
        scope.launch {
            try {
                withContext(Dispatchers.IO) { WorkflowRepository.clearRunHistory(context) }
                historyRecords = emptyList()
                Toast.makeText(context, "已清空执行历史", Toast.LENGTH_SHORT).show()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                Toast.makeText(
                    context,
                    "清空执行历史失败：" + friendlyWorkflowErrorMessage(failure, "本地存储写入异常"),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    ScaffoldPage(
        title = "工作流",
        onBack = onBack,
        actions = {
            TopBarActionButton(
                icon = MiuixIcons.Symbol.ListView,
                contentDescription = "执行历史",
                onClick = openHistory,
            )
            TopBarActionButton(
                icon = MiuixIcons.Symbol.Add,
                contentDescription = "新建工作流",
                onClick = createWorkflow,
            )
        },
    ) {
        item(key = "workflow_intro") {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text(
                    text = "把模型提示词、终端脚本、HTTP 请求、通知与延时串成可复用流程；" +
                        "定时任务提示词填写 workflow:<id> 即可自动触发。",
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Spacer(Modifier.height(8.dp))
                DshTagBadge(
                    text = "执行历史",
                    color = MiuixTheme.colorScheme.primary,
                    icon = MiuixIcons.Symbol.Notes,
                    onClick = openHistory,
                )
            }
        }
        if (loaded && workflows.isEmpty()) {
            item(key = "workflow_empty") {
                EmptyWorkflowsCard(
                    onCreate = createWorkflow,
                    onUsePreset = createFromPreset,
                )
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
                                Toast.makeText(
                                    context,
                                    "已复制定时触发码：$code",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Throwable) {
                                // 剪贴板偶发不可用：明确告知失败原因，同时把触发码展示出来供手动抄写。
                                val reason = friendlyWorkflowErrorMessage(
                                    failure = failure,
                                    fallback = "剪贴板服务不可用",
                                )
                                Toast.makeText(
                                    context,
                                    "复制失败（$reason），触发码：$code",
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                        }
                    },
                    onDelete = { deleting = workflow },
                )
            }
        }
        item(key = "workflow_footer") {
            Text(
                text = "步骤按从上到下的顺序执行；默认失败即停，支持单步配置重试或失败后继续，" +
                    "运行面板保留每步耗时与输出。",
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
            isNew = workflows.none { it.id == draft.id },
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
                    val latest = try {
                        withContext(Dispatchers.IO) {
                            WorkflowRepository.deleteWorkflow(context, target.id)
                            WorkflowRepository.listWorkflows(context)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Throwable) {
                        Toast.makeText(
                            context,
                            "删除失败：" + friendlyWorkflowErrorMessage(failure, "本地存储删除异常，请重试"),
                            Toast.LENGTH_LONG,
                        ).show()
                        return@launch
                    }
                    workflows = latest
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

    if (historyVisible) {
        WorkflowHistoryDialog(
            records = historyRecords,
            onClear = clearHistory,
            onDismiss = { historyVisible = false },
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
                    icon = MiuixIcons.Symbol.Play,
                    onClick = { onConfirm(inputState.text.toString()) },
                )
            }
        }
    }
}

@Composable
private fun EmptyWorkflowsCard(
    onCreate: () -> Unit,
    onUsePreset: (WorkflowTemplatePreset) -> Unit,
) {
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
            text = "从空白流程开始，或点一个常用模板直接填入编辑器，再按需修改标题、命令与超时。",
            fontSize = 13.sp,
            lineHeight = 19.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(12.dp))
        DshTagBadge(
            text = "新建工作流",
            color = MiuixTheme.colorScheme.primary,
            icon = MiuixIcons.Symbol.Add,
            onClick = onCreate,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = "常用模板",
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(6.dp))
        PresetChips(onUsePreset = onUsePreset)
    }
}

/** 预设快捷芯片：新建弹窗与空列表卡片共用，点击即把模板内容填进编辑器。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PresetChips(onUsePreset: (WorkflowTemplatePreset) -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        workflowTemplatePresets().forEach { preset ->
            DshTagBadge(
                text = preset.name,
                color = MiuixTheme.colorScheme.primary,
                onClick = { onUsePreset(preset) },
            )
        }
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
            DshTagBadge(
                text = "运行",
                color = MiuixTheme.colorScheme.primary,
                icon = MiuixIcons.Symbol.Play,
                onClick = onRun,
            )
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
                icon = MiuixIcons.Symbol.Edit,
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
            DshTagBadge(
                text = "删除",
                color = DshPalette.red(),
                icon = MiuixIcons.Symbol.Delete,
                onClick = onDelete,
            )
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
                DshTagBadge(
                    text = "删除",
                    color = DshPalette.red(),
                    icon = MiuixIcons.Symbol.Delete,
                    onClick = onConfirm,
                )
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
                        icon = MiuixIcons.Symbol.Play,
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
                    // 错误区统一带标题与可操作提示，避免只甩一段裸异常文本。
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(DshPalette.red().copy(alpha = 0.08f))
                            .border(
                                0.7.dp,
                                DshPalette.red().copy(alpha = 0.35f),
                                RoundedCornerShape(8.dp),
                            )
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "运行未完成",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = DshPalette.red(),
                        )
                        Text(
                            text = error,
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp,
                            color = MiuixTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "可修正上方步骤配置后点「再次运行」；已成功步骤的输出仍可发往对话。",
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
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
                    icon = MiuixIcons.Symbol.Close1,
                    onClick = onDismiss,
                )
            }
        }
    }
}

@Composable
private fun WorkflowHistoryDialog(
    records: List<WorkflowRunHistoryRecord>,
    onClear: () -> Unit,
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
                        text = "执行历史",
                        style = MiuixTheme.textStyles.body1.copy(fontWeight = FontWeight.SemiBold),
                        color = MiuixTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = "最近 ${records.size} 条记录 · 最多保留 30 条",
                        fontSize = 12.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 470.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (records.isEmpty()) {
                    Text(
                        text = "暂无执行记录，运行任意工作流后会在此显示结果。",
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                } else {
                    records.forEach { record ->
                        key(record.id) {
                            WorkflowHistoryRecordCard(record)
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (records.isNotEmpty()) {
                    DshTagBadge(
                        text = "清空历史",
                        color = DshPalette.red(),
                        onClick = onClear,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                DshTagBadge(
                    text = "关闭",
                    color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                    icon = MiuixIcons.Symbol.Close1,
                    onClick = onDismiss,
                )
            }
        }
    }
}

@Composable
private fun WorkflowHistoryRecordCard(record: WorkflowRunHistoryRecord) {
    var stepsExpanded by remember(record.id) { mutableStateOf(false) }
    val statusColor = if (record.success) DshPalette.green() else DshPalette.red()
    val successCount = record.stepResults.count { it.success }
    val failCount = record.stepResults.size - successCount
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(MiuixTheme.colorScheme.surfaceContainer)
            .border(0.7.dp, statusColor.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            DshTagBadge(
                text = if (record.success) "成功" else "失败",
                color = statusColor,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = record.workflowName.ifBlank { record.workflowId },
                style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.Medium),
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        Text(
            text = "触发码：workflow:${record.workflowId} · ${formatRunHistoryTime(record.executedAtMs)}",
            fontSize = 10.5.sp,
            fontFamily = FontFamily.Monospace,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val errorText = record.errorMessage?.trim().orEmpty()
        if (errorText.isNotEmpty()) {
            Text(
                text = "错误：$errorText",
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                color = DshPalette.red(),
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
        } else if (record.finalOutput.isNotBlank()) {
            Text(
                text = "输出摘要：${record.finalOutput.take(240)}",
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (record.stepResults.isEmpty()) {
                    "步骤结果：无"
                } else {
                    "步骤结果：共 ${record.stepResults.size} 步（成功 $successCount · 失败 $failCount）"
                },
                fontSize = 11.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.weight(1f),
            )
            if (record.stepResults.isNotEmpty()) {
                DshTagBadge(
                    text = if (stepsExpanded) "收起步骤" else "展开步骤",
                    color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                    onClick = { stepsExpanded = !stepsExpanded },
                )
            }
        }
        if (stepsExpanded) {
            record.stepResults.forEachIndexed { index, stepResult ->
                val stepColor = if (stepResult.success) DshPalette.green() else DshPalette.red()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(MiuixTheme.colorScheme.surfaceContainerHigh)
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            painter = rememberSymbolPainter(
                                if (stepResult.success) {
                                    MiuixIcons.Symbol.Ok
                                } else {
                                    MiuixIcons.Symbol.Error2
                                },
                            ),
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = stepColor,
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = "#${index + 1} ${stepResult.title.ifBlank { stepResult.type.label() }}",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = MiuixTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = formatElapsed(stepResult.elapsedMs),
                            fontSize = 10.5.sp,
                            fontFamily = FontFamily.Monospace,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    if (stepResult.output.isNotBlank()) {
                        Text(
                            text = stepResult.output.take(200),
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            fontFamily = FontFamily.Monospace,
                            color = if (stepResult.success) {
                                MiuixTheme.colorScheme.onSurfaceVariantSummary
                            } else {
                                DshPalette.red()
                            },
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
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
            Icon(
                painter = rememberSymbolPainter(
                    when {
                        result?.success == true -> MiuixIcons.Symbol.Ok
                        result != null -> MiuixIcons.Symbol.Error2
                        else -> MiuixIcons.Symbol.Waiting
                    },
                ),
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = statusColor,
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
    isNew: Boolean,
    onDismiss: () -> Unit,
    onSave: (WorkflowDefinition) -> Unit,
) {
    var draft by remember(initial.id) { mutableStateOf(initial) }
    var validationMessage by remember(initial.id) { mutableStateOf<String?>(null) }
    // 删除步骤前先进入确认态：卡片内二次确认，避免误触删除按钮丢配置。
    var pendingRemoveStepId by remember(initial.id) { mutableStateOf<String?>(null) }
    // 未点保存前只对「已经改过的字段」提示错误，避免弹窗一打开就满屏红字。
    var saveAttempted by remember(initial.id) { mutableStateOf(false) }
    var nameTouched by remember(initial.id) { mutableStateOf(false) }
    // 超时输入框允许暂时非法（例如清空重填）：记录哪些步骤当前填得不对，保存时一并拦截。
    val invalidTimeouts = remember(initial.id) { mutableStateMapOf<String, Boolean>() }

    /** 预设只替换名称/描述/步骤，保留当前工作流 id，保证定时触发码不变。 */
    val applyPreset: (WorkflowTemplatePreset) -> Unit = { preset ->
        draft = preset.toWorkflowDefinition(draft.id, updatedAt = draft.updatedAt)
        validationMessage = null
        pendingRemoveStepId = null
        invalidTimeouts.clear()
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        DshSurfaceCard(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.88f)
                .padding(horizontal = 12.dp),
            contentPadding = PaddingValues(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isNew) "新建工作流" else "编辑工作流",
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
                        saveAttempted = true
                        val timeoutIssues = draft.steps.mapIndexedNotNull { index, step ->
                            if (invalidTimeouts[step.id] == true) {
                                "第 ${index + 1} 步：超时时间需为 1–600 之间的整数秒"
                            } else {
                                null
                            }
                        }
                        val issues = validateWorkflow(draft) + timeoutIssues
                        if (issues.isEmpty()) {
                            validationMessage = null
                            onSave(draft)
                        } else {
                            // 一次性展示全部问题，避免用户改一条、再点保存、再报下一条。
                            validationMessage = issues.joinToString("\n")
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
                // 状态声明放在最前面，避免被下方条件分支影响 remember 槽位。
                val nameState = rememberDraftTextFieldState(draft.name) {
                    nameTouched = true
                    draft = draft.copy(name = it)
                }
                val descriptionState = rememberDraftTextFieldState(draft.description) {
                    draft = draft.copy(description = it)
                }
                Text(
                    text = "占位符：{{prev}} = 上一步输出，{{step1}} / {{step2}} = 第 N 步输出，" +
                        "{{input}} = 运行时填写的参数，{{secret:alias}} = 密钥保险箱里的别名" +
                        "（仅终端脚本与 HTTP 请求会解密）；越界占位符会保持原样。",
                    fontSize = 11.5.sp,
                    lineHeight = 17.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                if (isNew) {
                    Text(
                        text = "从常用模板开始",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    PresetChips(onUsePreset = applyPreset)
                }
                // 名称即时校验：边输入边提示，而不是等点保存才报错。
                TextField(
                    state = nameState,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    label = "工作流名称",
                    modifier = Modifier.fillMaxWidth(),
                )
                if (saveAttempted || nameTouched) {
                    workflowNameError(draft.name)?.let { message ->
                        FieldErrorText(message)
                    }
                }
                TextField(
                    state = descriptionState,
                    lineLimits = TextFieldLineLimits.Default,
                    label = "描述（可选）",
                    modifier = Modifier.fillMaxWidth(),
                )
                if (saveAttempted && draft.steps.isEmpty()) {
                    FieldErrorText("请至少添加一个步骤")
                }
                draft.steps.forEachIndexed { index, step ->
                    key(step.id) {
                        StepEditorCard(
                            index = index,
                            step = step,
                            stepCount = draft.steps.size,
                            confirmingRemove = pendingRemoveStepId == step.id,
                            showErrors = saveAttempted,
                            onTimeoutValidityChange = { valid ->
                                if (valid) {
                                    invalidTimeouts.remove(step.id)
                                } else {
                                    invalidTimeouts[step.id] = true
                                }
                            },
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
                            onRequestRemove = { pendingRemoveStepId = step.id },
                            onCancelRemove = { pendingRemoveStepId = null },
                            onConfirmRemove = {
                                pendingRemoveStepId = null
                                invalidTimeouts.remove(step.id)
                                draft = draft.copy(
                                    steps = draft.steps.filterIndexed { i, _ -> i != index },
                                )
                            },
                        )
                    }
                }
                DshTagBadge(
                    text = "添加步骤",
                    color = MiuixTheme.colorScheme.primary,
                    icon = MiuixIcons.Symbol.Add,
                    onClick = {
                        draft = draft.copy(steps = draft.steps + newWorkflowStep(draft.steps.size))
                    },
                )
                validationMessage?.let { message ->
                    Text(
                        text = message,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = DshPalette.red(),
                    )
                }
                Spacer(Modifier.height(4.dp))
            }
        }
    }
}

/** 表单内联错误提示：统一小字号红字，避免每个字段重复写样式。 */
@Composable
private fun FieldErrorText(message: String) {
    Text(
        text = message,
        fontSize = 11.5.sp,
        lineHeight = 16.sp,
        color = DshPalette.red(),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StepEditorCard(
    index: Int,
    step: WorkflowStep,
    stepCount: Int,
    confirmingRemove: Boolean,
    showErrors: Boolean,
    onTimeoutValidityChange: (Boolean) -> Unit,
    onChange: (WorkflowStep) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRequestRemove: () -> Unit,
    onCancelRemove: () -> Unit,
    onConfirmRemove: () -> Unit,
) {
    val titleState = rememberDraftTextFieldState(step.title) {
        onChange(step.copy(title = it))
    }
    // 只有用户真正编辑过的字段才即时报错：新建弹窗刚打开时不应满屏红字。
    var templateTouched by remember(step.id) { mutableStateOf(false) }
    var timeoutTouched by remember(step.id) { mutableStateOf(false) }
    val templateState = rememberDraftTextFieldState(step.template) {
        templateTouched = true
        onChange(step.copy(template = it))
    }
    // 只把合法值写回草稿：非法文本留在输入框里即时标红，同时上报给弹窗阻止保存。
    // 若把非法值写成 0，rememberDraftTextFieldState 会把用户的输入回写成「0」，反而更难改。
    val timeoutState = rememberDraftTextFieldState(step.timeoutSeconds.toString()) { raw ->
        timeoutTouched = true
        val parsed = raw.trim().toIntOrNull()
        if (parsed != null && workflowTimeoutSecondsError(parsed) == null) {
            onChange(step.copy(timeoutSeconds = parsed))
        }
        onTimeoutValidityChange(workflowTimeoutSecondsError(raw) == null)
    }
    val timeoutError = workflowTimeoutSecondsError(timeoutState.text.toString())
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
                IconButton(onClick = onMoveUp) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.CollapseList),
                        contentDescription = "上移步骤",
                        tint = MiuixTheme.colorScheme.primary,
                        modifier = Modifier
                            .size(18.dp)
                            .graphicsLayer { rotationZ = 0f },
                    )
                }
            }
            if (index < stepCount - 1) {
                IconButton(onClick = onMoveDown) {
                    Icon(
                        painter = rememberSymbolPainter(MiuixIcons.Symbol.CollapseList),
                        contentDescription = "下移步骤",
                        tint = MiuixTheme.colorScheme.primary,
                        modifier = Modifier
                            .size(18.dp)
                            .graphicsLayer { rotationZ = 180f },
                    )
                }
            }
            Spacer(Modifier.width(4.dp))
            IconButton(onClick = onRequestRemove) {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Delete),
                    contentDescription = "删除步骤",
                    tint = DshPalette.red(),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        if (confirmingRemove) {
            // 二次确认放在卡片内：比再叠一层 Dialog 更轻，也不会遮挡其他步骤。
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(DshPalette.red().copy(alpha = 0.08f))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "删除「${step.title.ifBlank { step.type.label() }}」这个步骤？此操作不可撤销。",
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DshTagBadge(
                        text = "确认删除",
                        color = DshPalette.red(),
                        icon = MiuixIcons.Symbol.Delete,
                        onClick = onConfirmRemove,
                    )
                    DshTagBadge(
                        text = "保留",
                        color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                        onClick = onCancelRemove,
                    )
                }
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
        if (showErrors || templateTouched) {
            workflowStepTemplateError(step)?.let { message ->
                FieldErrorText(message)
            }
        }
        TextField(
            state = timeoutState,
            lineLimits = TextFieldLineLimits.SingleLine,
            label = "超时（秒）",
            modifier = Modifier.fillMaxWidth(),
        )
        if (showErrors || timeoutTouched) {
            timeoutError?.let { message ->
                FieldErrorText(message)
            }
        }
        Text(
            text = "失败重试（0–3 次）",
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            (0..3).forEach { retry ->
                DshTagBadge(
                    text = "$retry 次",
                    color = MiuixTheme.colorScheme.primary,
                    selected = step.maxRetries.coerceIn(0, 3) == retry,
                    onClick = { onChange(step.copy(maxRetries = retry)) },
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "失败后继续",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Text(
                    text = "该步最终失败（含重试耗尽）后仍继续执行后续步骤，整条运行仍标记为失败。",
                    fontSize = 10.5.sp,
                    lineHeight = 15.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Spacer(Modifier.width(8.dp))
            Switch(
                checked = step.continueOnFailure,
                onCheckedChange = { checked ->
                    onChange(step.copy(continueOnFailure = checked))
                },
            )
        }
        PlaceholderChips(
            onInsert = { token ->
                templateState.setTextAndPlaceCursorAtEnd(
                    templateState.text.toString() + token,
                )
            },
        )
        Text(
            text = "密钥占位符：{{secret:alias}} 会在执行时从「密钥保险箱」取别名 alias 的值，" +
                "仅终端脚本与 HTTP 请求生效；输出与错误信息中的明文会自动替换为 ***。",
            fontSize = 10.5.sp,
            lineHeight = 15.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

/** 占位符快捷插入芯片：{{input}} / {{prev}} / {{step1}} / {{secret:alias}}。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlaceholderChips(onInsert: (String) -> Unit) {
    val chips = listOf(
        "{{input}}" to MiuixTheme.colorScheme.primary,
        "{{prev}}" to DshPalette.orange(),
        "{{step1}}" to DshPalette.blue(),
        "{{secret:alias}}" to DshPalette.green(),
    )
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        chips.forEach { (token, color) ->
            DshTagBadge(
                text = "插入 $token",
                color = color,
                onClick = { onInsert(token) },
            )
        }
    }
}

/** 新建工作流与预设实例化共用同一个 id 生成规则，保证触发码格式一致。 */
private fun newWorkflowId(): String =
    "wf-" + UUID.randomUUID().toString().replace("-", "").take(10)

private fun newWorkflowDefinition(): WorkflowDefinition = WorkflowDefinition(
    id = newWorkflowId(),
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
    WorkflowStepType.SHELL -> "例如 df -h /data，非 0 退出码视为失败；可用 {{input}} 注入运行参数，" +
        "{{secret:alias}} 从密钥保险箱取明文。"
    WorkflowStepType.HTTP -> "第一行 GET/POST URL；POST 时其余行作为请求体，响应截断 16KB；" +
        "可用 {{secret:alias}} 注入请求头或参数。"
    WorkflowStepType.NOTIFY -> "通知正文，通常填写 {{prev}} 推送上游结果。"
    WorkflowStepType.DELAY -> "例如 30，上限 300 秒。"
}

private fun formatElapsed(ms: Long): String =
    if (ms < 1000L) "${ms}ms" else String.format(Locale.US, "%.1fs", ms / 1000.0)

private fun formatUpdatedAt(ms: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ms))

private fun formatRunHistoryTime(ms: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(ms))
