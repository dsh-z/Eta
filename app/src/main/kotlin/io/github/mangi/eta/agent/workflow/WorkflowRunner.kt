package io.github.mangi.eta.agent.workflow

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.memory.AgentMemoryContext
import io.github.mangi.eta.agent.model.provider.AgentHttpClient
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.scheduler.ScheduledTaskNotificationManager
import io.github.mangi.eta.agent.terminal.ShellProcessSupervisor
import io.github.mangi.eta.agent.terminal.TerminalEnvironment
import io.github.mangi.eta.agent.terminal.TerminalRuntime
import io.github.mangi.eta.agent.terminal.runOneShotShell
import io.github.mangi.eta.agent.web.WebHttpTransport
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.data.model.selectedOrFirstModel
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.data.repository.SecretLookupStatus
import io.github.mangi.eta.data.repository.SecretVaultRepository
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 工作流执行器：按 Definition 顺序执行每一步，步骤间通过 `{{input}}` / `{{prev}}` / `{{stepN}}` 传递输出。
 *
 * - `{{input}}` 由调用方通过 `userInput` 提供；`{{prev}}` / `{{stepN}}` / `{{input}}` 与
 *   （仅 HTTP / SHELL 的）`{{secret:alias}}` 都在**同一次**正则替换中完成，且只扫描 `step.template`；
 * - 替换值本身按数据插入、绝不再被扫描：上游模型输出 / HTTP 正文 / `userInput` 里的
 *   `{{secret:alias}}` 字面量不会在后续 HTTP / SHELL 步骤被解密注入；
 * - 仅 HTTP / SHELL 步骤解析 `{{secret:alias}}`，缺失别名会让该步直接失败；
 * - 本次运行解析出的明文会在单步输出、异常、最终结果与错误信息中统一替换为 `***`；
 * - 每步开始/结束都会回调 [run] 的 `onStepProgress`（`result == null` 表示开始），UI 据此实时渲染；
 * - 单步失败按 `step.maxRetries`（上限 [WORKFLOW_MAX_RETRIES]）自动重试，间隔 [WORKFLOW_RETRY_DELAY_MS]，
 *   等待期间可被协程取消立即打断；
 * - 重试耗尽后：`continueOnFailure = true` 记录失败原因并继续后续步骤，整条结果仍为 `success = false`；
 *   否则立即中断，返回 `success = false` 与已完成的步骤结果；
 * - 所有阻塞 IO（Shell / OkHttp）都在 [Dispatchers.IO] 上执行，回调仍回到调用方上下文。
 */
internal object WorkflowRunner {
    /** HTTP 响应按需求截断到 16KB，避免整页 HTML 挤爆模型上下文与运行面板。 */
    private const val HTTP_MAX_BYTES = 16 * 1024

    /** Shell 输出有界收集，防止 `cat` 大文件时占满内存。 */
    private const val SHELL_MAX_BYTES = 64 * 1024
    private const val STEP_OUTPUT_MAX_CHARS = 16_000
    private const val MAX_DELAY_SECONDS = 300L
    private const val NOTIFICATION_CHANNEL_ID = "eta_scheduled_results"
    private const val NOTIFICATION_ID_BASE = 36_000

    /** SHELL 步骤被权限闸门拦下时的固定失败文案。 */
    private const val SHELL_BLOCKED_MESSAGE = "未开启终端工具权限，已阻止执行 SHELL 步骤"

    /**
     * 步骤模板占位符：`{{prev}}` / `{{stepN}}` / `{{input}}` / `{{secret:alias}}`。
     *
     * 四类占位符共用这一条正则，保证「渲染上游输出」与「解密密钥」在同一次 [Regex.replace]
     * 中完成——替换进去的文本不会被再次扫描，从而杜绝上游输出 / 网页正文 / `userInput`
     * 中的 `{{secret:alias}}` 字面量被后续 HTTP / SHELL 步骤二次注入。
     * 别名保持模板里的原始大小写（[RegexOption.IGNORE_CASE] 只放宽关键字匹配）。
     */
    private val STEP_PLACEHOLDER = Regex(
        pattern = """\{\{\s*(prev|step(\d+)|input|secret:([A-Za-z0-9_.-]+))\s*\}\}""",
        option = RegexOption.IGNORE_CASE,
    )

    suspend fun run(
        context: Context,
        workflow: WorkflowDefinition,
        userInput: String = "",
        allowShell: Boolean = true,
        onStepProgress: (Int, WorkflowStepRunResult?) -> Unit = { _, _ -> },
    ): WorkflowRunResult = runInternal(
        context = context,
        workflow = workflow,
        userInput = userInput,
        allowShell = allowShell,
        onStepProgress = onStepProgress,
        dispatcher = defaultDispatcher,
    )

    /**
     * 单测专用入口：注入 [WorkflowStepDispatcher]，避免真正发起 HTTP / Shell / 模型调用，
     * 同时完整走一遍生产环境的模板渲染、密钥解析与全链路脱敏。
     */
    @VisibleForTesting
    internal suspend fun runWithDispatcher(
        context: Context,
        workflow: WorkflowDefinition,
        userInput: String = "",
        allowShell: Boolean = true,
        onStepProgress: (Int, WorkflowStepRunResult?) -> Unit = { _, _ -> },
        dispatcher: WorkflowStepDispatcher,
    ): WorkflowRunResult = runInternal(
        context = context,
        workflow = workflow,
        userInput = userInput,
        allowShell = allowShell,
        onStepProgress = onStepProgress,
        dispatcher = dispatcher,
    )

    private val defaultDispatcher = WorkflowStepDispatcher { context, workflow, step, rendered, allowShell ->
        executeStep(
            context = context,
            workflow = workflow,
            step = step,
            rendered = rendered,
            allowShell = allowShell,
        )
    }

    private suspend fun runInternal(
        context: Context,
        workflow: WorkflowDefinition,
        userInput: String,
        allowShell: Boolean,
        onStepProgress: (Int, WorkflowStepRunResult?) -> Unit,
        dispatcher: WorkflowStepDispatcher,
    ): WorkflowRunResult = withContext(Dispatchers.IO) {
        if (workflow.steps.isEmpty()) {
            return@withContext WorkflowRunResult(
                workflowId = workflow.id,
                success = false,
                stepResults = emptyList(),
                finalOutput = "",
                errorMessage = "工作流「${workflow.name.ifBlank { workflow.id }}」没有配置任何步骤",
            )
        }

        val appContext = context.applicationContext
        val stepOutputs = mutableListOf<String>()
        val stepResults = mutableListOf<WorkflowStepRunResult>()
        // 本次运行实际解析出的明文秘钥：只用于脱敏，绝不写回模板、结果或 UI。
        val resolvedSecrets = mutableListOf<String>()

        // 所有「继续执行」模式下被跳过的失败步骤：最终结果必须体现失败，而不是伪装成全成功。
        val failedStepMessages = mutableListOf<String>()

        workflow.steps.forEachIndexed { index, step ->
            onStepProgress(index, null)
            val previous = stepOutputs.lastOrNull().orEmpty()
            // 单次正则替换：只扫描 step.template，{{prev}} / {{stepN}} / {{input}} 的替换值
            // 一律按数据插入、绝不再展开，避免上游输出里的 {{secret:alias}} 被二次解密注入。
            val stepSecrets = mutableListOf<String>()
            val missingAliases = LinkedHashSet<String>()
            val unreadableAliases = LinkedHashSet<String>()
            val rendered = renderStepTemplate(
                context = appContext,
                step = step,
                prevOutput = previous,
                stepOutputs = stepOutputs,
                userInput = userInput,
                resolvedValues = stepSecrets,
                missingAliases = missingAliases,
                unreadableAliases = unreadableAliases,
            )
            val startedAt = SystemClock.elapsedRealtime()
            val outcome = if (missingAliases.isNotEmpty() || unreadableAliases.isNotEmpty()) {
                // 密钥缺失/不可解属于配置问题：重试不会自愈，直接按最终失败处理。
                WorkflowStepOutcome(
                    success = false,
                    // 索引存在但密文不可解与「从未保存」是两类问题：前者必须先在保险箱里
                    // 删除旧条目再重新保存，否则编辑时留空仍会读到同一段坏密文。
                    output = secretFailureMessage(missingAliases, unreadableAliases),
                )
            } else {
                resolvedSecrets += stepSecrets
                if (stepSecrets.isNotEmpty()) {
                    // 之前步骤的输出可能回显了本次才解析到的值：进入下一步前再统一脱敏一次。
                    for (outputIndex in stepOutputs.indices) {
                        stepOutputs[outputIndex] = SecretVaultRepository.redactValues(
                            text = stepOutputs[outputIndex],
                            secretValues = resolvedSecrets,
                        )
                    }
                }
                dispatchWithRetry(
                    context = appContext,
                    workflow = workflow,
                    step = step,
                    rendered = rendered,
                    allowShell = allowShell,
                    dispatcher = dispatcher,
                )
            }
            val safeOutput = SecretVaultRepository.redactValues(
                text = outcome.output,
                secretValues = resolvedSecrets,
            )
            val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
            val stepResult = WorkflowStepRunResult(
                stepId = step.id,
                title = step.title.ifBlank { step.type.defaultTitle() },
                type = step.type,
                success = outcome.success,
                output = safeOutput.take(STEP_OUTPUT_MAX_CHARS),
                elapsedMs = elapsedMs,
            )
            stepResults += stepResult
            onStepProgress(index, stepResult)

            if (!outcome.success) {
                val failureMessage = "第 ${index + 1} 步「${stepResult.title}」失败：${safeOutput.take(300)}"
                if (!step.continueOnFailure) {
                    return@withContext redactResult(
                        result = WorkflowRunResult(
                            workflowId = workflow.id,
                            success = false,
                            stepResults = stepResults.toList(),
                            finalOutput = stepOutputs.lastOrNull().orEmpty(),
                            errorMessage = failureMessage,
                        ),
                        secretValues = resolvedSecrets,
                    )
                }
                // 继续执行模式：记录原因，但把失败输出同样写入 stepOutputs，
                // 保证 {{stepN}} 的 1 起索引与 stepResults 始终一一对应。
                failedStepMessages += failureMessage
            }
            stepOutputs += safeOutput
        }

        val continuedFailureMessage = failedStepMessages
            .takeIf { it.isNotEmpty() }
            ?.let { messages ->
                "已按「失败后继续」跳过 ${messages.size} 个失败步骤：" + messages.joinToString("；")
            }
        redactResult(
            result = WorkflowRunResult(
                workflowId = workflow.id,
                success = continuedFailureMessage == null,
                stepResults = stepResults.toList(),
                finalOutput = stepOutputs.lastOrNull().orEmpty(),
                errorMessage = continuedFailureMessage,
            ),
            secretValues = resolvedSecrets,
        )
    }

    /**
     * 执行单步并按 [WorkflowStep.maxRetries] 重试，上限 [WORKFLOW_MAX_RETRIES]。
     *
     * 失败后先 [delay] 再重试：该等待是挂起式的，协程取消会立刻抛出 [CancellationException]，
     * 不会在后台继续空转。最后一次尝试的结果原样返回，由调用方决定中断还是继续。
     */
    private suspend fun dispatchWithRetry(
        context: Context,
        workflow: WorkflowDefinition,
        step: WorkflowStep,
        rendered: String,
        allowShell: Boolean,
        dispatcher: WorkflowStepDispatcher,
    ): WorkflowStepOutcome {
        val maxRetries = step.effectiveMaxRetries()
        var attempt = 0
        while (true) {
            val outcome = try {
                dispatcher.dispatch(
                    context = context,
                    workflow = workflow,
                    step = step,
                    rendered = rendered,
                    allowShell = allowShell,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                // 异常文本统一清洗：只保留可读原因，去掉裸类名与栈帧，避免把技术细节甩给用户。
                WorkflowStepOutcome(
                    success = false,
                    output = "步骤执行异常：" + friendlyWorkflowErrorMessage(
                        failure = failure,
                        fallback = "未知错误，请检查该步骤的配置后重试",
                    ),
                )
            }
            if (outcome.success || attempt >= maxRetries) return outcome
            attempt += 1
            delay(WORKFLOW_RETRY_DELAY_MS)
        }
    }

    /**
     * 单次正则替换渲染步骤模板。
     *
     * 只扫描 [step] 的 `template`：
     * - `{{prev}}` → 上一步输出；`{{stepN}}` → 第 N 步输出；`{{input}}` → [userInput]；
     *   三者一律按数据插入，替换结果不再参与匹配；
     * - `{{secret:alias}}` 仅在 HTTP / SHELL 步骤解密，命中后把明文记入 [resolvedValues] 供脱敏；
     *   别名不存在时记入 [missingAliases]，索引/密文存在但解密失败时记入 [unreadableAliases]，
     *   两者都保留原样；其余步骤类型保留字面量，不解析、不记录。
     *
     * 越界或无法识别的占位符保持原样，避免把用户模板悄悄改写成空串。
     */
    private fun renderStepTemplate(
        context: Context,
        step: WorkflowStep,
        prevOutput: String,
        stepOutputs: List<String>,
        userInput: String,
        resolvedValues: MutableList<String>,
        missingAliases: MutableCollection<String>,
        unreadableAliases: MutableCollection<String>,
    ): String {
        val secretAllowed = step.type == WorkflowStepType.HTTP || step.type == WorkflowStepType.SHELL
        return STEP_PLACEHOLDER.replace(step.template) { match ->
            val token = match.groupValues[1]
            when {
                token.equals("prev", ignoreCase = true) -> prevOutput
                token.equals("input", ignoreCase = true) -> userInput
                match.groupValues[3].isNotEmpty() -> {
                    // 别名字符集已由正则限定；读取失败时按「缺失」与「不可解」精确归因。
                    val alias = match.groupValues[3]
                    if (!secretAllowed) {
                        match.value
                    } else {
                        val status = runCatching {
                            SecretVaultRepository.lookupSecret(context, alias)
                        }.getOrNull()
                        when (status) {
                            is SecretLookupStatus.Found -> {
                                resolvedValues += status.value
                                status.value
                            }
                            is SecretLookupStatus.Unreadable -> {
                                unreadableAliases += alias
                                match.value
                            }
                            // Missing，或读取过程中的意外异常：按缺失处理并保留字面量。
                            else -> {
                                missingAliases += alias
                                match.value
                            }
                        }
                    }
                }
                else -> {
                    val index = match.groupValues[2].toIntOrNull()
                    if (index == null || index < 1) {
                        match.value
                    } else {
                        stepOutputs.getOrNull(index - 1) ?: match.value
                    }
                }
            }
        }
    }

    /**
     * 秘钥解析失败的统一文案：缺失与不可解分别归因，同时出现时两段都给出。
     * 文案里只出现别名，绝不包含任何明文。
     */
    private fun secretFailureMessage(
        missingAliases: Collection<String>,
        unreadableAliases: Collection<String>,
    ): String = buildString {
        if (unreadableAliases.isNotEmpty()) {
            append("密钥已失效或无法解密：").append(unreadableAliases.joinToString("、"))
            append("；请前往「密钥保险箱」删除并重新保存对应别名")
        }
        if (missingAliases.isNotEmpty()) {
            if (isNotEmpty()) append("；")
            append("缺少秘钥别名：").append(missingAliases.joinToString("、"))
            append("；请先在「密钥保险箱」中保存对应别名")
        }
    }

    /** 结果集兜底脱敏：后解析出的秘钥也要从早先步骤的输出与错误信息中抹掉。 */
    private fun redactResult(
        result: WorkflowRunResult,
        secretValues: Collection<String>,
    ): WorkflowRunResult {
        if (secretValues.isEmpty()) return result
        return result.copy(
            stepResults = result.stepResults.map { step ->
                step.copy(
                    output = SecretVaultRepository.redactValues(step.output, secretValues),
                )
            },
            finalOutput = SecretVaultRepository.redactValues(result.finalOutput, secretValues),
            errorMessage = result.errorMessage?.let { message ->
                SecretVaultRepository.redactValues(message, secretValues)
            },
        )
    }

    private suspend fun executeStep(
        context: Context,
        workflow: WorkflowDefinition,
        step: WorkflowStep,
        rendered: String,
        allowShell: Boolean,
    ): WorkflowStepOutcome = when (step.type) {
        WorkflowStepType.MODEL_PROMPT -> runModelPrompt(step, rendered)
        // SHELL 是唯一具备任意命令执行能力的步骤：调用方未授权或全局终端开关关闭时一律拒绝。
        WorkflowStepType.SHELL -> if (allowShell && Prefs.isEnabled(Prefs.Keys.AGENT_TERMINAL_TOOLS)) {
            runShell(step, rendered)
        } else {
            WorkflowStepOutcome(false, SHELL_BLOCKED_MESSAGE)
        }
        WorkflowStepType.HTTP -> runHttp(step, rendered)
        WorkflowStepType.NOTIFY -> runNotify(context, workflow, rendered)
        WorkflowStepType.DELAY -> runDelay(rendered)
    }

    /**
     * 纯文本补全：显式关闭工具、压缩与托管搜索，只把渲染后的提示词交给当前默认模型。
     *
     * 模型调用本身是阻塞式 OkHttp：这里强制落到 [Dispatchers.IO]，并用 [AgentRunController]
     * 配合看门狗做超时兜底——超时后 `controller.cancel()` 会取消注册的 OkHttp Call，
     * 让阻塞中的调用立即抛错返回，避免超时后线程被长期占用。
     */
    private suspend fun runModelPrompt(step: WorkflowStep, prompt: String): WorkflowStepOutcome =
        withContext(Dispatchers.IO) {
            if (prompt.isBlank()) return@withContext WorkflowStepOutcome(false, "模型提示词为空")
            val baseConfig = resolveDefaultConfig()
                ?: return@withContext WorkflowStepOutcome(false, "未找到可用模型，请先在「设置 → 模型」中启用并选择一个模型")
            val chatConfig = baseConfig.copy(
                terminalTools = false,
                browserTools = false,
                deviceDirectTools = false,
                deviceSensitiveReadTools = false,
                deviceSensitiveActionTools = false,
                subagentTools = false,
                autoCompactionEnabled = false,
                hostedWebSearchEnabled = false,
            )
            val controller = AgentRunController()
            val timedOut = AtomicBoolean(false)
            val watchdog = launch {
                delay(stepTimeoutMs(step))
                timedOut.set(true)
                controller.cancel()
            }
            val response = try {
                AgentModelClient.complete(
                    config = chatConfig,
                    prompt = prompt,
                    toolExecutor = AgentModelClient.ToolExecutor { AgentModelClient.ToolResult("") },
                    runController = controller,
                    memoryContext = AgentMemoryContext.DISABLED,
                    pureChatOnly = true,
                )
            } catch (failure: Throwable) {
                // 超时取消导致的 AgentRunCancelledException 归一为「超时」，其余异常照常上抛。
                if (timedOut.get()) null else throw failure
            } finally {
                watchdog.cancel()
            }
            if (timedOut.get()) {
                return@withContext WorkflowStepOutcome(false, "模型调用超时（${stepTimeoutSeconds(step)} 秒）")
            }
            val content = response?.content?.trim().orEmpty()
            if (content.isEmpty()) {
                WorkflowStepOutcome(false, "模型返回了空内容")
            } else {
                WorkflowStepOutcome(true, content)
            }
        }

    /** 一次性 Shell：带超时与有界输出；非 0 退出码视为失败并保留 stderr 供排查。 */
    private suspend fun runShell(step: WorkflowStep, command: String): WorkflowStepOutcome =
        withContext(Dispatchers.IO) {
            if (command.isBlank()) return@withContext WorkflowStepOutcome(false, "终端命令为空")
            val supervisor = ShellProcessSupervisor()
            try {
                val result = runOneShotShell(
                    processSupervisor = supervisor,
                    identity = TerminalRuntime.defaultIdentity(TerminalEnvironment.ANDROID),
                    command = command,
                    timeoutSeconds = stepTimeoutSeconds(step).toLong(),
                    maxOutputBytes = SHELL_MAX_BYTES,
                )
                val stdout = result.output.toString(Charsets.UTF_8).trimEnd()
                val stderr = result.stderr.toString(Charsets.UTF_8).trimEnd()
                val merged = buildString {
                    if (stdout.isNotEmpty()) append(stdout)
                    if (stderr.isNotEmpty()) {
                        if (isNotEmpty()) append('\n')
                        append("[stderr]\n").append(stderr)
                    }
                    if (result.outputTruncated || result.stderrTruncated) {
                        if (isNotEmpty()) append('\n')
                        append("[输出已截断]")
                    }
                }.take(STEP_OUTPUT_MAX_CHARS)
                when {
                    result.exitCode == -2 -> WorkflowStepOutcome(
                        false,
                        buildString {
                            append("命令执行超时（${stepTimeoutSeconds(step)} 秒）")
                            if (merged.isNotBlank()) append('\n').append(merged)
                        },
                    )
                    result.exitCode != 0 -> WorkflowStepOutcome(
                        false,
                        buildString {
                            append("命令退出码 ").append(result.exitCode)
                            if (merged.isNotBlank()) append('\n').append(merged)
                        },
                    )
                    else -> WorkflowStepOutcome(true, merged.ifBlank { "（命令执行成功，无输出）" })
                }
            } finally {
                supervisor.beginClosing()
            }
        }

    /**
     * HTTP 抓取：模板第一行写 `URL` 或 `METHOD URL`，POST 时其余行作为请求体。
     * 复用匿名 [WebHttpTransport]，不继承 WebView 登录态；响应最多读 16KB。
     */
    private suspend fun runHttp(step: WorkflowStep, template: String): WorkflowStepOutcome =
        withContext(Dispatchers.IO) {
            val request = parseHttpTemplate(template)
                ?: return@withContext WorkflowStepOutcome(
                    false,
                    "HTTP 模板无效：第一行应填写 URL 或「GET/POST URL」，例如 GET https://example.com",
                )
            val transport = WebHttpTransport(AgentHttpClient.client)
            try {
                val response = withTimeoutOrNull(stepTimeoutMs(step)) {
                    transport.request(
                        rawUrl = request.url,
                        method = request.method,
                        body = request.body?.toByteArray(Charsets.UTF_8),
                        maxBytes = HTTP_MAX_BYTES,
                    )
                } ?: return@withContext WorkflowStepOutcome(false, "HTTP 请求超时（${stepTimeoutSeconds(step)} 秒）")

                val body = response.bytes.toString(Charsets.UTF_8).trim()
                val header = buildString {
                    append("HTTP ").append(response.status)
                    if (response.truncated) append("（响应已截断至 16KB）")
                }
                if (response.status !in 200..299) {
                    WorkflowStepOutcome(false, header)
                } else {
                    WorkflowStepOutcome(
                        true,
                        buildString {
                            append(header)
                            if (body.isNotEmpty()) append("\n\n").append(body)
                        }.take(STEP_OUTPUT_MAX_CHARS),
                    )
                }
            } finally {
                transport.close()
            }
        }

    /** 系统通知：未授权时安全降级为「已跳过」，不打断后续步骤。 */
    private fun runNotify(
        context: Context,
        workflow: WorkflowDefinition,
        rendered: String,
    ): WorkflowStepOutcome {
        return try {
            ScheduledTaskNotificationManager.ensureChannels(context)
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            val manager = NotificationManagerCompat.from(context)
            if (!granted || !manager.areNotificationsEnabled()) {
                return WorkflowStepOutcome(true, "已跳过通知：未授予通知权限")
            }
            val body = rendered.trim().ifBlank { "（空内容）" }
            val notification = NotificationCompat.Builder(context, NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(0xFF4285F4.toInt())
                .setContentTitle(workflow.name.ifBlank { "工作流" })
                .setContentText(body.take(120))
                .setStyle(NotificationCompat.BigTextStyle().bigText(body.take(2000)))
                .setAutoCancel(true)
                .build()
            val notificationId = NOTIFICATION_ID_BASE + (workflow.id.hashCode() and 0x0FFF)
            manager.notify(notificationId, notification)
            WorkflowStepOutcome(true, body)
        } catch (_: SecurityException) {
            WorkflowStepOutcome(true, "已跳过通知：系统拒绝了通知权限")
        } catch (failure: Exception) {
            WorkflowStepOutcome(
                success = false,
                output = "发送通知失败：" + friendlyWorkflowErrorMessage(
                    failure = failure,
                    fallback = "系统通知服务不可用，请检查通知权限后重试",
                ),
            )
        }
    }

    private suspend fun runDelay(rendered: String): WorkflowStepOutcome {
        val seconds = parseDelaySeconds(rendered)
            ?: return WorkflowStepOutcome(false, "延时模板无效：请填写秒数，例如 30（最长 300 秒）")
        delay(seconds * 1000L)
        return WorkflowStepOutcome(true, "已等待 $seconds 秒")
    }

    /** `{{prev}}` 已替换成数字时可直接延时；也容忍「等待 30 秒」这类自然语言。 */
    private fun parseDelaySeconds(raw: String): Long? {
        val match = Regex("""\d+(?:\.\d+)?""").find(raw.trim()) ?: return null
        val value = match.value.toDoubleOrNull() ?: return null
        if (value < 0) return null
        return value.coerceAtMost(MAX_DELAY_SECONDS.toDouble()).toLong()
    }

    private data class HttpRequestSpec(
        val method: String,
        val url: String,
        val body: String?,
    )

    private fun parseHttpTemplate(template: String): HttpRequestSpec? {
        val lines = template.trim().lines()
        val first = lines.firstOrNull()?.trim().orEmpty()
        if (first.isEmpty()) return null
        val head = first.split(Regex("\\s+"), limit = 2)
        val (method, url) = if (head.size == 2 && head[0].uppercase() in setOf("GET", "POST")) {
            head[0].uppercase() to head[1].trim()
        } else {
            "GET" to first
        }
        if (url.isBlank() || url.any { it.isWhitespace() }) return null
        val body = lines.drop(1).joinToString("\n").trim().takeIf { it.isNotEmpty() }
        return HttpRequestSpec(method = method, url = url, body = body)
    }

    private fun stepTimeoutSeconds(step: WorkflowStep): Int = step.timeoutSeconds.coerceIn(1, 600)

    private fun stepTimeoutMs(step: WorkflowStep): Long = stepTimeoutSeconds(step) * 1000L

    /** 当前默认模型：优先设置里选中的 Provider/Model，否则退回第一个可用 Provider 的默认模型。 */
    private suspend fun resolveDefaultConfig(): AgentModelClient.ModelConfig? {
        val providers = ProviderRepository.allProviders()
        val settings = ProviderRepository.settings()
        val provider = providers.firstOrNull { it.isEnabled && it.id == settings.selectedProviderId }
            ?: providers.firstOrNull { it.isEnabled }
            ?: return null
        val model = provider.selectedOrFirstModel(settings.selectedModelId) ?: return null
        return RuntimeConfigRepository.buildRuntimeConfig(provider, model)
    }
}

/**
 * 可替换的步骤执行后端：生产路径始终委托 [WorkflowRunner] 的真实执行器，
 * 单测注入后可在不起网络 / 进程的前提下覆盖密钥注入与脱敏契约。
 */
internal class WorkflowStepDispatcher(
    private val dispatchBlock: suspend (
        context: Context,
        workflow: WorkflowDefinition,
        step: WorkflowStep,
        rendered: String,
        allowShell: Boolean,
    ) -> WorkflowStepOutcome,
) {
    suspend fun dispatch(
        context: Context,
        workflow: WorkflowDefinition,
        step: WorkflowStep,
        rendered: String,
        allowShell: Boolean,
    ): WorkflowStepOutcome = dispatchBlock(context, workflow, step, rendered, allowShell)
}

internal data class WorkflowStepOutcome(
    val success: Boolean,
    val output: String,
)
