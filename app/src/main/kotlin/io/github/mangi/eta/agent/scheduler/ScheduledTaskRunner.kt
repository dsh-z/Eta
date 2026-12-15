package io.github.mangi.eta.agent.scheduler

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import io.github.mangi.eta.EtaApp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.device.RootAccess
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.runtime.AgentExecutionService
import io.github.mangi.eta.agent.runtime.archive.AgentExternalArchivePayload
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeClient
import io.github.mangi.eta.agent.runtime.ipc.AgentRuntimeWire
import io.github.mangi.eta.agent.workflow.WorkflowDefinition
import io.github.mangi.eta.agent.workflow.WorkflowRepository
import io.github.mangi.eta.agent.workflow.WorkflowRunHistoryRecord
import io.github.mangi.eta.agent.workflow.WorkflowRunResult
import io.github.mangi.eta.agent.workflow.WorkflowRunner
import io.github.mangi.eta.agent.workflow.WorkflowStepRunResult
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.core.AndroidAgentLogger
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.core.safeLogType
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.model.ScheduledTask
import io.github.mangi.eta.data.model.ScheduledTaskDeliveryMode
import io.github.mangi.eta.data.model.ScheduledTaskRun
import io.github.mangi.eta.data.model.ScheduledTaskRunStatus
import io.github.mangi.eta.data.model.ScheduledTaskSessionMode
import io.github.mangi.eta.data.model.ScheduledTaskTriggerSource
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.data.repository.ScheduledTaskRepository
import io.github.mangi.eta.ui.MainActivity
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** 定时任务触发码前缀；后接工作流 id，可选 `?input=<urlEncoded>`。 */
private const val WORKFLOW_TRIGGER_PREFIX = "workflow:"

/**
 * 解析后的工作流触发码。
 *
 * [workflowId] 可能为空串（调用方据此给出「缺少工作流 ID」提示）；
 * [input] 是 `?input=` 经 URL 解码后的运行入参，未提供时为空串。
 */
internal data class WorkflowTriggerSpec(
    val workflowId: String,
    val input: String,
)

/**
 * 解析 `workflow:<id>?input=<urlEncoded>` 触发码，兼容旧格式 `workflow:<id>`。
 *
 * - 不是 `workflow:` 开头时返回 `null`（调用方按普通提示词走 Runtime 路径）；
 * - 只识别 `input` 查询参数（键名大小写不敏感），其余参数忽略；
 * - `+` 与 `%XX` 按 `application/x-www-form-urlencoded` 解码；非法转义时保留原文，
 *   避免一个坏字符让整个定时任务直接失败。
 */
internal fun parseWorkflowTrigger(prompt: String): WorkflowTriggerSpec? {
    val trimmed = prompt.trim()
    if (!trimmed.startsWith(WORKFLOW_TRIGGER_PREFIX, ignoreCase = true)) return null
    val body = trimmed.substring(WORKFLOW_TRIGGER_PREFIX.length)
    val queryIndex = body.indexOf('?')
    val rawId = if (queryIndex >= 0) body.substring(0, queryIndex) else body
    val query = if (queryIndex >= 0) body.substring(queryIndex + 1) else ""
    return WorkflowTriggerSpec(
        workflowId = rawId.trim(),
        input = parseWorkflowTriggerInput(query),
    )
}

/** 从查询串里取第一个 `input` 参数并解码；没有该参数时返回空串。 */
private fun parseWorkflowTriggerInput(query: String): String {
    if (query.isEmpty()) return ""
    for (pair in query.split('&')) {
        if (pair.isEmpty()) continue
        val separator = pair.indexOf('=')
        val key = if (separator >= 0) pair.substring(0, separator) else pair
        if (!key.equals("input", ignoreCase = true)) continue
        val rawValue = if (separator >= 0) pair.substring(separator + 1) else ""
        return runCatching { URLDecoder.decode(rawValue, Charsets.UTF_8) }.getOrDefault(rawValue)
    }
    return ""
}

/**
 * 定时任务执行协调器。
 *
 * - 统一承接精确闹钟到期触发与 UI/工具触发的「立即试跑」；
 * - 严格复用 [AgentRuntimeClient] / [AgentRuntimeService]，共享工具、权限、MCP、虚拟屏、归档与取消链路；
 * - 负责单任务防重入、Android Doze 10 秒窗口内的 FGS 与有界 WakeLock 接管、锁屏 GUI 守门、
 *   单次硬超时守护、连续失败熔断与结果通知。
 */
internal object ScheduledTaskRunner {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private data class ActiveExecution(
        val taskId: String,
        val runId: String,
        val job: Job,
        val timedOut: AtomicBoolean = AtomicBoolean(false),
        val userCancelled: AtomicBoolean = AtomicBoolean(false),
    )

    private val activeByTaskId = ConcurrentHashMap<String, ActiveExecution>()
    private val _activeTaskIds = MutableStateFlow<Set<String>>(emptySet())
    val activeTaskIds: StateFlow<Set<String>> = _activeTaskIds.asStateFlow()

    /**
     * 记录一次定时触发的工作流运行历史。
     *
     * - [record] 通过 CAS 保证同一次运行只写一条，取消/异常路径被内外两层 catch 同时覆盖时不会重复追加；
     * - 写入放在 [NonCancellable] 中并只触发 `SharedPreferences.apply()` 的异步落盘，
     *   既不阻塞取消链路，也不会因为协程已取消而跳过；
     * - 持久化失败只告警不影响定时任务结果；[CancellationException] 原样抛出，绝不吞掉。
     */
    private class WorkflowRunHistoryTracker(private val context: Context) {
        private val recorded = AtomicBoolean(false)
        @Volatile
        private var workflow: WorkflowDefinition? = null

        fun bind(workflow: WorkflowDefinition) {
            this.workflow = workflow
        }

        suspend fun record(
            success: Boolean,
            finalOutput: String = "",
            errorMessage: String? = null,
            stepResults: List<WorkflowStepRunResult> = emptyList(),
            executedAtMs: Long = System.currentTimeMillis(),
        ) {
            val target = workflow ?: return
            if (!recorded.compareAndSet(false, true)) return
            withContext(NonCancellable) {
                try {
                    WorkflowRepository.appendRunHistory(
                        context = context,
                        record = WorkflowRunHistoryRecord(
                            id = "run-" + UUID.randomUUID().toString().replace("-", "").take(12),
                            workflowId = target.id,
                            workflowName = target.name.ifBlank { target.id },
                            executedAtMs = executedAtMs,
                            success = success,
                            finalOutput = finalOutput,
                            errorMessage = errorMessage,
                            stepResults = stepResults,
                        ),
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    AndroidAgentLogger.warn(
                        "Scheduled workflow run history append failed: type=${failure.safeLogType()}",
                    )
                }
            }
        }
    }

    private fun workflowFailureMessage(failure: Throwable): String {
        val reason = failure.message?.takeIf { it.isNotBlank() } ?: failure.javaClass.simpleName
        return "工作流执行异常：$reason"
    }

    fun isTaskRunning(taskId: String): Boolean = activeByTaskId.containsKey(taskId)

    /** 取消某个正在运行的定时任务，并同步通知 AgentRuntimeService 停止模型流与工具资源。 */
    fun cancelRunningTask(context: Context, taskId: String): Boolean {
        val active = activeByTaskId[taskId] ?: return false
        active.userCancelled.set(true)
        val appContext = context.applicationContext
        scope.launch {
            runCatching {
                AgentRuntimeClient(appContext, AndroidAgentLogger).cancelRun(active.runId)
            }
            active.job.cancel()
        }
        return true
    }

    /** 系统闹钟触发入口：扫描全部到期任务并按漏跑/安静时段策略调度，再立刻同步下一次闹钟。 */
    suspend fun onAlarmFired(context: Context) {
        val appContext = context.applicationContext
        val nowMs = System.currentTimeMillis()
        val dueTasks = ScheduledTaskRepository.dueTasks(nowMs, appContext)
        for (task in dueTasks) {
            val scheduledFor = task.nextRunAt ?: nowMs
            val decision = ScheduledTaskScheduleCalculator.evaluateMisfire(
                task = task,
                scheduledForAt = scheduledFor,
                nowMs = nowMs,
            )
            when (decision) {
                is ScheduledTaskScheduleCalculator.MisfireDecision.Skip -> {
                    recordSkippedAndAdvance(
                        context = appContext,
                        task = task,
                        triggerSource = ScheduledTaskTriggerSource.SCHEDULE,
                        scheduledForAt = scheduledFor,
                        reason = decision.reason,
                    )
                }
                ScheduledTaskScheduleCalculator.MisfireDecision.RunNow -> {
                    launchExecution(
                        context = appContext,
                        task = task,
                        triggerSource = ScheduledTaskTriggerSource.SCHEDULE,
                        scheduledForAt = scheduledFor,
                        advanceSchedule = true,
                    )
                }
                ScheduledTaskScheduleCalculator.MisfireDecision.RunCatchUp -> {
                    launchExecution(
                        context = appContext,
                        task = task,
                        triggerSource = ScheduledTaskTriggerSource.MISFIRE_CATCHUP,
                        scheduledForAt = scheduledFor,
                        advanceSchedule = true,
                    )
                }
            }
        }
        ScheduledTaskAlarmScheduler.syncNextAlarm(appContext)
    }

    /** 立即试跑（不修改原计划排期，也不受安静时段限制）。 */
    suspend fun triggerManualRun(context: Context, taskId: String): ManualTriggerResult {
        val appContext = context.applicationContext
        val task = ScheduledTaskRepository.getTask(taskId, appContext)
            ?: return ManualTriggerResult.NotFound
        if (isTaskRunning(taskId)) {
            return ManualTriggerResult.AlreadyRunning
        }
        val launched = launchExecution(
            context = appContext,
            task = task,
            triggerSource = ScheduledTaskTriggerSource.MANUAL,
            scheduledForAt = null,
            advanceSchedule = false,
        )
        return if (launched) ManualTriggerResult.Started else ManualTriggerResult.AlreadyRunning
    }

    sealed interface ManualTriggerResult {
        data object Started : ManualTriggerResult
        data object AlreadyRunning : ManualTriggerResult
        data object NotFound : ManualTriggerResult
    }

    private suspend fun launchExecution(
        context: Context,
        task: ScheduledTask,
        triggerSource: ScheduledTaskTriggerSource,
        scheduledForAt: Long?,
        advanceSchedule: Boolean,
    ): Boolean {
        val startedAt = System.currentTimeMillis()
        val runId = "sched-${UUID.randomUUID()}"

        // 若上次运行仍在进行，记为跳过并推进下次排期，防止重叠并发。
        if (activeByTaskId.containsKey(task.id)) {
            if (advanceSchedule) {
                recordSkippedAndAdvance(
                    context = context,
                    task = task,
                    triggerSource = triggerSource,
                    scheduledForAt = scheduledForAt,
                    reason = context.getString(R.string.scheduled_skip_overlap_running),
                )
            }
            return false
        }

        // 锁屏状态下保护物理主屏 GUI 任务：非手动触发、开启 GUI、无后台虚拟屏且锁屏时不硬闯。
        if (triggerSource != ScheduledTaskTriggerSource.MANUAL &&
            task.capabilities.guiTools &&
            shouldDeferLockedGuiTask(context)
        ) {
            val reason = context.getString(R.string.scheduled_skip_locked_gui_deferred)
            recordSkippedAndAdvance(
                context = context,
                task = task,
                triggerSource = triggerSource,
                scheduledForAt = scheduledForAt,
                reason = reason,
            )
            ScheduledTaskNotificationManager.notifyGuiReadyForUser(context, task, reason)
            return false
        }

        // 未开启「运行时显示进度通知」且设备具备免 FGS 后台网络豁免（电池无限制 / Root / 前台）时，
        // 跳过 AgentExecutionService，仅持有有界 WakeLock 与绑定服务，实现运行时 0 通知静默执行。
        val leaseId = "scheduled:$runId"
        val executionJobHolder = arrayOfNulls<ActiveExecution>(1)
        val allowBoundFallback = RootAccess.isGranted
        val needForegroundLease = task.showRunningNotification || !canRunSilentlyWithoutForegroundService(context)
        if (needForegroundLease) {
            val fgsAcquired = AgentExecutionService.acquire(
                context = context,
                id = leaseId,
                allowBoundFallback = allowBoundFallback,
            ) {
                cancelRunningTask(context, task.id)
            }
            if (!fgsAcquired && !allowBoundFallback) {
                recordSkippedAndAdvance(
                    context = context,
                    task = task,
                    triggerSource = triggerSource,
                    scheduledForAt = scheduledForAt,
                    reason = context.getString(R.string.scheduled_skip_fgs_denied),
                )
                return false
            }
        }

        val timeoutMs = task.timeoutSeconds.coerceIn(
            ScheduledTask.MIN_TIMEOUT_SECONDS,
            ScheduledTask.MAX_TIMEOUT_SECONDS,
        ) * 1000L
        val wakeLock = acquireBoundedWakeLock(context, timeoutMs + 30_000L)

        // 使用 LAZY 启动：先完成 executionJobHolder 赋值与 activeByTaskId 注册，再显式 start()，
        // 保证协程体读取 execution 时句柄一定已就绪（watchdog 超时才能正确标记 timedOut）。
        val workflowHistory = WorkflowRunHistoryTracker(context)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val execution = executionJobHolder[0]
            try {
                executeInternal(
                    context = context,
                    task = task,
                    runId = runId,
                    triggerSource = triggerSource,
                    scheduledForAt = scheduledForAt,
                    startedAt = startedAt,
                    advanceSchedule = advanceSchedule,
                    timeoutMs = timeoutMs,
                    execution = execution,
                    workflowHistory = workflowHistory,
                )
            } catch (cancelled: CancellationException) {
                // 定时工作流在内部尚未兜底时被取消：补写一条取消历史后原样抛出，不吞掉取消。
                workflowHistory.record(
                    success = false,
                    errorMessage = "工作流执行已取消",
                )
                throw cancelled
            } catch (failure: Throwable) {
                // 定时工作流抛出未预期异常时补写历史；已写过则由 tracker 幂等跳过。
                workflowHistory.record(
                    success = false,
                    errorMessage = workflowFailureMessage(failure),
                )
                AndroidAgentLogger.warn("Scheduled task execution crashed: type=${failure.safeLogType()}")
                val finishedAt = System.currentTimeMillis()
                val reason = failure.message?.takeIf { it.isNotBlank() } ?: failure.javaClass.simpleName
                val failedRun = ScheduledTaskRun(
                    id = runId,
                    taskId = task.id,
                    triggerSource = triggerSource,
                    scheduledForAt = scheduledForAt,
                    startedAt = startedAt,
                    finishedAt = finishedAt,
                    status = ScheduledTaskRunStatus.FAILED,
                    summary = reason.take(300),
                    notified = false,
                )
                val commit = ScheduledTaskRepository.recordRunFinished(
                    run = failedRun,
                    advanceSchedule = advanceSchedule,
                    nowMs = finishedAt,
                    context = context,
                )
                if (commit != null) {
                    ScheduledTaskNotificationManager.notifyFailureOrAutoDisabled(
                        context = context,
                        task = commit.task,
                        reason = commit.task.autoDisabledReason ?: reason,
                        autoDisabled = commit.autoDisabledNow,
                    )
                }
            } finally {
                ScheduledTaskRunReportRegistry.clear(runId)
                activeByTaskId.remove(task.id)
                publishActiveTasks()
                if (needForegroundLease) AgentExecutionService.release(leaseId)
                releaseWakeLockSafely(wakeLock)
            }
        }
        val active = ActiveExecution(taskId = task.id, runId = runId, job = job)
        executionJobHolder[0] = active
        val previous = activeByTaskId.putIfAbsent(task.id, active)
        if (previous != null) {
            job.cancel()
            if (needForegroundLease) AgentExecutionService.release(leaseId)
            releaseWakeLockSafely(wakeLock)
            return false
        }
        // 极端情况下在 start() 前已被取消（如 cancelRunningTask 抢先）：协程体不会执行，
        // 这里补齐清理，避免 activeByTaskId 残留导致该任务永久被视为运行中。
        if (!job.start()) {
            activeByTaskId.remove(task.id, active)
            if (needForegroundLease) AgentExecutionService.release(leaseId)
            releaseWakeLockSafely(wakeLock)
            publishActiveTasks()
            return false
        }
        publishActiveTasks()
        return true
    }

    private suspend fun executeInternal(
        context: Context,
        task: ScheduledTask,
        runId: String,
        triggerSource: ScheduledTaskTriggerSource,
        scheduledForAt: Long?,
        startedAt: Long,
        advanceSchedule: Boolean,
        timeoutMs: Long,
        execution: ActiveExecution?,
        workflowHistory: WorkflowRunHistoryTracker,
    ) {
        // 定时任务也可以直接触发工作流：提示词写 `workflow:<id>` 或
        // `workflow:<id>?input=<urlEncoded>` 即可，无需任何 Room 迁移。
        // 结果沿用本函数既有的通知与运行记录链路，失败时同样计入连续失败熔断。
        val workflowTrigger = parseWorkflowTrigger(task.prompt)
        if (workflowTrigger != null) {
            val workflowId = workflowTrigger.workflowId
            val workflow = workflowId.takeIf { it.isNotEmpty() }?.let { id ->
                runCatching { WorkflowRepository.getWorkflow(context, id) }.getOrNull()
            }
            if (workflow == null) {
                val message = if (workflowId.isEmpty()) {
                    "定时任务提示词缺少工作流 ID，请写成 workflow:<id> 或 workflow:<id>?input=<参数>"
                } else {
                    "未找到工作流「$workflowId」，请先在「工作流」页面创建或检查触发码"
                }
                val failedAt = System.currentTimeMillis()
                val failedRun = ScheduledTaskRun(
                    id = runId,
                    taskId = task.id,
                    triggerSource = triggerSource,
                    scheduledForAt = scheduledForAt,
                    startedAt = startedAt,
                    finishedAt = failedAt,
                    status = ScheduledTaskRunStatus.FAILED,
                    summary = message,
                    notified = false,
                )
                val commit = ScheduledTaskRepository.recordRunFinished(
                    run = failedRun,
                    advanceSchedule = advanceSchedule,
                    nowMs = failedAt,
                    context = context,
                )
                if (commit != null) {
                    ScheduledTaskNotificationManager.notifyFailureOrAutoDisabled(
                        context = context,
                        task = commit.task,
                        reason = commit.task.autoDisabledReason ?: message,
                        autoDisabled = commit.autoDisabledNow,
                    )
                }
                return
            }

            workflowHistory.bind(workflow)
            val workflowLabel = "工作流 / ${workflow.name.ifBlank { workflow.id }}"
            val timeoutMessage = "工作流执行超时（${task.timeoutSeconds} 秒）"
            val cancelledMessage = "工作流执行已取消"
            val partialStepResults = mutableListOf<WorkflowStepRunResult>()
            // 与 Runtime 路径一致：任务级硬超时仍然生效，超时按 TIMEOUT 记录。
            // 工作流的 SHELL 步骤必须服从任务自身的终端权限：未勾选终端工具的任务不能借工作流越权执行命令。
            var workflowResult: WorkflowRunResult? = null
            try {
                ScheduledTaskRepository.recordRunStarted(
                    run = ScheduledTaskRun(
                        id = runId,
                        taskId = task.id,
                        triggerSource = triggerSource,
                        scheduledForAt = scheduledForAt,
                        startedAt = startedAt,
                        status = ScheduledTaskRunStatus.RUNNING,
                        modelLabel = workflowLabel,
                    ),
                    context = context,
                )
                workflowResult = withTimeoutOrNull(timeoutMs) {
                    WorkflowRunner.run(
                        context = context,
                        workflow = workflow,
                        userInput = workflowTrigger.input,
                        allowShell = task.capabilities.terminalTools,
                        onStepProgress = { _, stepResult ->
                            if (stepResult != null) partialStepResults += stepResult
                        },
                    )
                }
            } catch (cancelled: CancellationException) {
                // 取消也必须留痕：在 NonCancellable 中写入失败记录后再原样抛出取消。
                workflowHistory.record(
                    success = false,
                    errorMessage = cancelledMessage,
                    stepResults = partialStepResults.toList(),
                )
                throw cancelled
            } catch (failure: Throwable) {
                // 工作流抛异常同样写入历史，再交给外层记录定时任务失败与熔断。
                workflowHistory.record(
                    success = false,
                    errorMessage = workflowFailureMessage(failure),
                    stepResults = partialStepResults.toList(),
                )
                throw failure
            }
            val finishedAt = System.currentTimeMillis()
            val workflowSucceeded = workflowResult?.success == true
            // 定时触发的工作流同样写入执行历史，便于在「工作流」页面查看与重试；
            // 正常结束与超时（workflowResult == null）都在这里落一条记录。
            workflowHistory.record(
                success = workflowSucceeded,
                finalOutput = workflowResult?.finalOutput.orEmpty(),
                errorMessage = if (workflowResult == null) {
                    timeoutMessage
                } else {
                    workflowResult.errorMessage
                },
                stepResults = workflowResult?.stepResults ?: partialStepResults.toList(),
                executedAtMs = finishedAt,
            )
            val summary = if (workflowResult == null) {
                timeoutMessage
            } else if (!workflowResult.success) {
                (workflowResult.errorMessage ?: "工作流执行失败").take(300)
            } else {
                workflowResult.finalOutput.take(300).ifBlank { "工作流执行完成（无输出）" }
            }
            val status = when {
                workflowResult == null -> ScheduledTaskRunStatus.TIMEOUT
                !workflowSucceeded -> ScheduledTaskRunStatus.FAILED
                task.deliveryMode == ScheduledTaskDeliveryMode.SILENT -> ScheduledTaskRunStatus.NO_CHANGE
                else -> ScheduledTaskRunStatus.DELIVERED
            }
            val finalRun = ScheduledTaskRun(
                id = runId,
                taskId = task.id,
                triggerSource = triggerSource,
                scheduledForAt = scheduledForAt,
                startedAt = startedAt,
                finishedAt = finishedAt,
                status = status,
                summary = summary.take(300),
                notified = false,
                modelLabel = workflowLabel,
            )
            val notified = if (workflowSucceeded && task.deliveryMode != ScheduledTaskDeliveryMode.SILENT) {
                ScheduledTaskNotificationManager.notifyResult(
                    context = context,
                    task = task,
                    run = finalRun,
                    summaryText = summary,
                )
            } else {
                false
            }
            val commit = ScheduledTaskRepository.recordRunFinished(
                run = finalRun.copy(notified = notified),
                advanceSchedule = advanceSchedule,
                nowMs = finishedAt,
                context = context,
            )
            if (commit != null && status.countsAsFailure) {
                ScheduledTaskNotificationManager.notifyFailureOrAutoDisabled(
                    context = context,
                    task = commit.task,
                    reason = commit.task.autoDisabledReason ?: summary,
                    autoDisabled = commit.autoDisabledNow,
                )
            }
            return
        }

        val archiveKey = when (task.sessionMode) {
            ScheduledTaskSessionMode.DEDICATED ->
                task.dedicatedConversationKey?.takeIf { it.isNotBlank() } ?: "task-${task.id}"
            ScheduledTaskSessionMode.ISOLATED -> runId
        }
        val baseModelConfig = resolveTaskModelConfig(task)
        if (baseModelConfig == null) {
            val finishedAt = System.currentTimeMillis()
            val message = context.getString(R.string.scheduled_error_no_model_configured)
            val failedRun = ScheduledTaskRun(
                id = runId,
                taskId = task.id,
                triggerSource = triggerSource,
                scheduledForAt = scheduledForAt,
                startedAt = startedAt,
                finishedAt = finishedAt,
                status = ScheduledTaskRunStatus.FAILED,
                summary = message,
                notified = false,
            )
            val commit = ScheduledTaskRepository.recordRunFinished(
                run = failedRun,
                advanceSchedule = advanceSchedule,
                nowMs = finishedAt,
                context = context,
            )
            if (commit != null) {
                ScheduledTaskNotificationManager.notifyFailureOrAutoDisabled(
                    context = context,
                    task = commit.task,
                    reason = commit.task.autoDisabledReason ?: message,
                    autoDisabled = commit.autoDisabledNow,
                )
            }
            return
        }

        val modelLabel = listOf(baseModelConfig.providerName, baseModelConfig.modelDisplayName.ifBlank { baseModelConfig.model })
            .filter { it.isNotBlank() }
            .joinToString(" / ")

        ScheduledTaskRepository.recordRunStarted(
            run = ScheduledTaskRun(
                id = runId,
                taskId = task.id,
                triggerSource = triggerSource,
                scheduledForAt = scheduledForAt,
                startedAt = startedAt,
                status = ScheduledTaskRunStatus.RUNNING,
                archiveConversationKey = archiveKey,
                modelLabel = modelLabel,
            ),
            context = context,
        )

        val runContext = ScheduledTaskRunContext(
            taskId = task.id,
            taskName = task.name,
            runId = runId,
            triggerSource = triggerSource,
            deliveryMode = task.deliveryMode,
            showRunningNotification = task.showRunningNotification,
            sessionMode = task.sessionMode,
            capabilities = task.capabilities,
            memo = task.memo,
            scheduledForAt = scheduledForAt,
            startedAt = startedAt,
        )
        val archivePayload = AgentExternalArchivePayload(
            userText = task.prompt,
            conversationKey = archiveKey,
            title = task.name.ifBlank { context.getString(R.string.route_scheduled_tasks) },
            thinkingEnabled = baseModelConfig.thinkingEnabled,
            reasoningEffort = baseModelConfig.effectiveReasoningEffort,
            adapterPayload = runContext.toAdapterPayload(),
        )
        val request = AgentRuntimeWire.RunRequest(
            runId = runId,
            prompt = task.prompt,
            images = emptyList(),
            config = baseModelConfig,
            handoff = AgentRuntimeWire.EntryHandoff(
                id = runId,
                source = AgentRuntimeWire.SCHEDULED_TASK_HANDOFF_SOURCE,
                payload = archivePayload.toJson(),
                dismissEntrySurfaceOnForegroundOperation = false,
            ),
            modelSessionId = archiveKey,
        )

        // 硬超时看门狗：超出单次任务墙钟预算时主动取消 Runtime run，防止无限耗电或死循环。
        val watchdog = scope.launch {
            delay(timeoutMs)
            execution?.timedOut?.set(true)
            runCatching {
                AgentRuntimeClient(context, AndroidAgentLogger).cancelRun(runId)
            }
        }
        val runResult = try {
            AgentRuntimeClient(context, AndroidAgentLogger).run(request) { _ -> }
        } finally {
            watchdog.cancel()
        }

        val finishedAt = System.currentTimeMillis()
        val reported = ScheduledTaskRunReportRegistry.consume(runId)
        val timedOut = execution?.timedOut?.get() == true
        val userCancelled = execution?.userCancelled?.get() == true

        val (status, summary, shouldNotifySuccess) = when {
            timedOut -> Triple(
                ScheduledTaskRunStatus.TIMEOUT,
                context.getString(R.string.scheduled_run_timeout_summary, task.timeoutSeconds),
                false,
            )
            userCancelled -> Triple(
                ScheduledTaskRunStatus.CANCELLED,
                context.getString(R.string.scheduled_run_cancelled_summary),
                false,
            )
            !runResult.ok -> Triple(
                ScheduledTaskRunStatus.FAILED,
                runResult.error?.takeIf { it.isNotBlank() }
                    ?: context.getString(R.string.scheduled_status_failed),
                false,
            )
            task.deliveryMode == ScheduledTaskDeliveryMode.ON_CHANGE &&
                reported?.outcome == ScheduledTaskReportedOutcome.Outcome.NO_CHANGE -> Triple(
                ScheduledTaskRunStatus.NO_CHANGE,
                reported.summary.ifBlank { context.getString(R.string.scheduled_run_no_change_summary) },
                false,
            )
            task.deliveryMode == ScheduledTaskDeliveryMode.SILENT -> Triple(
                ScheduledTaskRunStatus.NO_CHANGE,
                reported?.summary?.takeIf { it.isNotBlank() } ?: summarizeOutput(runResult.content),
                false,
            )
            else -> Triple(
                ScheduledTaskRunStatus.DELIVERED,
                reported?.summary?.takeIf { it.isNotBlank() } ?: summarizeOutput(runResult.content),
                true,
            )
        }

        val finalRun = ScheduledTaskRun(
            id = runId,
            taskId = task.id,
            triggerSource = triggerSource,
            scheduledForAt = scheduledForAt,
            startedAt = startedAt,
            finishedAt = finishedAt,
            status = status,
            summary = summary.take(300),
            notified = false,
            archiveConversationKey = archiveKey,
            modelLabel = modelLabel,
        )
        val notified = when {
            shouldNotifySuccess -> ScheduledTaskNotificationManager.notifyResult(
                context = context,
                task = task,
                run = finalRun,
                summaryText = summary,
            )
            status.countsAsFailure -> false // 失败通知在提交熔断判定后统一发送，避免连发两条。
            else -> false
        }

        val committedRun = finalRun.copy(notified = notified)
        val commit = ScheduledTaskRepository.recordRunFinished(
            run = committedRun,
            advanceSchedule = advanceSchedule,
            nowMs = finishedAt,
            context = context,
        )
        if (commit != null && status.countsAsFailure) {
            ScheduledTaskNotificationManager.notifyFailureOrAutoDisabled(
                context = context,
                task = commit.task,
                reason = commit.task.autoDisabledReason ?: summary,
                autoDisabled = commit.autoDisabledNow,
            )
        }
    }

    private suspend fun recordSkippedAndAdvance(
        context: Context,
        task: ScheduledTask,
        triggerSource: ScheduledTaskTriggerSource,
        scheduledForAt: Long?,
        reason: String,
    ) {
        val nowMs = System.currentTimeMillis()
        val skippedRun = ScheduledTaskRun(
            id = "sched-skip-${UUID.randomUUID()}",
            taskId = task.id,
            triggerSource = triggerSource,
            scheduledForAt = scheduledForAt,
            startedAt = nowMs,
            finishedAt = nowMs,
            status = ScheduledTaskRunStatus.SKIPPED,
            summary = reason,
            notified = false,
        )
        ScheduledTaskRepository.recordRunFinished(
            run = skippedRun,
            advanceSchedule = true,
            nowMs = nowMs,
            context = context,
        )
    }

    private suspend fun resolveTaskModelConfig(task: ScheduledTask): AgentModelClient.ModelConfig? {
        val base = RuntimeConfigRepository.runtimeConfigFor(task.modelId) ?: return null
        return applyTaskPolicyToModelConfig(
            base = base,
            task = task,
            defaultReasoningEffort = Prefs.defaultReasoningEffort(),
            globalBrowserTools = Prefs.isEnabled(Prefs.Keys.AGENT_BROWSER_TOOLS),
            globalTerminalTools = Prefs.isEnabled(Prefs.Keys.AGENT_TERMINAL_TOOLS),
            globalDeviceDirectTools = Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_DIRECT_TOOLS),
            globalDeviceSensitiveReadTools = Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_SENSITIVE_READ_TOOLS),
            globalDeviceSensitiveActionTools = Prefs.isEnabled(Prefs.Keys.AGENT_DEVICE_SENSITIVE_ACTION_TOOLS),
            globalSubagentTools = Prefs.isEnabled(Prefs.Keys.AGENT_SUBAGENT_ENABLED),
        )
    }

    /**
     * 将单任务配置与全局用户开关取交集。
     *
     * `RuntimeConfigRepository.buildRuntimeConfig()` 不填充本地工具开关（使用 ModelConfig 构造默认值），
     * 因此这里必须显式以全局开关为基线再按任务能力裁剪，不能直接读取 `base` 的默认布尔值。
     */
    internal fun applyTaskPolicyToModelConfig(
        base: AgentModelClient.ModelConfig,
        task: ScheduledTask,
        defaultReasoningEffort: ReasoningEffort = Prefs.defaultReasoningEffort(),
        globalBrowserTools: Boolean,
        globalTerminalTools: Boolean,
        globalDeviceDirectTools: Boolean,
        globalDeviceSensitiveReadTools: Boolean,
        globalDeviceSensitiveActionTools: Boolean,
        globalSubagentTools: Boolean,
    ): AgentModelClient.ModelConfig {
        val requestedEffort = task.resolvedReasoningEffort ?: defaultReasoningEffort
        val capabilities = base.reasoningCapabilities
        val effort = when {
            capabilities != null -> capabilities.normalize(requestedEffort)
            requestedEffort == ReasoningEffort.OFF -> ReasoningEffort.OFF
            else -> base.effectiveReasoningEffort
        }
        return base.copy(
            thinkingEnabled = effort.enablesReasoning,
            reasoningEffort = effort,
            browserTools = globalBrowserTools && task.capabilities.browserTools,
            terminalTools = globalTerminalTools && task.capabilities.terminalTools,
            deviceDirectTools = globalDeviceDirectTools &&
                (task.capabilities.deviceReadTools || task.capabilities.deviceActionTools),
            deviceSensitiveReadTools = globalDeviceSensitiveReadTools && task.capabilities.deviceReadTools,
            deviceSensitiveActionTools = globalDeviceSensitiveActionTools && task.capabilities.deviceActionTools,
            subagentTools = globalSubagentTools,
        )
    }

    /** 仅当设备处于锁屏状态，且不满足后台受信任虚拟屏条件时，避免后台强闯物理主屏。 */
    private fun shouldDeferLockedGuiTask(context: Context): Boolean {
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        val isLocked = keyguard?.isKeyguardLocked == true
        if (!isLocked) return false
        val virtualDisplayPossible = Prefs.isEnabled(Prefs.Keys.AGENT_VIRTUAL_DISPLAY_ENABLED) &&
            (RootAccess.isGranted || EtaApp.serviceInstance != null)
        return !virtualDisplayPossible
    }

    private fun summarizeOutput(raw: String): String {
        val normalized = raw
            .replace(Regex("```[\\s\\S]*?```"), " ")
            .replace(Regex("[#>*`]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return normalized.take(220).ifBlank {
            AppStrings.get(R.string.scheduled_run_completed_summary, "已完成执行")
        }
    }

    /**
     * 判断当前设备是否允许静默定时任务跳过前台执行服务：
     * 处于前台、已授权 Root，或已加入电池优化白名单（Doze 不在 10 秒后切断后台网络）时安全放行。
     */
    internal fun canRunSilentlyWithoutForegroundService(context: Context): Boolean =
        MainActivity.isInForeground ||
            RootAccess.isGranted ||
            ScheduledTaskHealthChecker.inspect(context).ignoringBatteryOptimizations

    private fun acquireBoundedWakeLock(context: Context, timeoutMs: Long): PowerManager.WakeLock? =
        runCatching {
            val pm = context.getSystemService(PowerManager::class.java) ?: return null
            pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Eta:ScheduledTaskRun").apply {
                setReferenceCounted(false)
                acquire(timeoutMs)
            }
        }.getOrNull()

    private fun releaseWakeLockSafely(wakeLock: PowerManager.WakeLock?) {
        if (wakeLock == null) return
        runCatching {
            if (wakeLock.isHeld) wakeLock.release()
        }
    }

    private fun publishActiveTasks() {
        _activeTaskIds.value = activeByTaskId.keys.toSet()
    }
}
