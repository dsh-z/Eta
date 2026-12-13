package io.github.mangi.eta.agent.workflow

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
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
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 工作流执行器：按 Definition 顺序执行每一步，步骤间通过 `{{prev}}` / `{{stepN}}` 传递输出。
 *
 * - 每步开始/结束都会回调 [run] 的 `onStepProgress`（`result == null` 表示开始），UI 据此实时渲染；
 * - 任一步失败立即中断，返回 `success = false` 与已完成的步骤结果；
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

    suspend fun run(
        context: Context,
        workflow: WorkflowDefinition,
        allowShell: Boolean = true,
        onStepProgress: (Int, WorkflowStepRunResult?) -> Unit = { _, _ -> },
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

        workflow.steps.forEachIndexed { index, step ->
            onStepProgress(index, null)
            val previous = stepOutputs.lastOrNull().orEmpty()
            val rendered = renderWorkflowTemplate(step.template, previous, stepOutputs)
            val startedAt = SystemClock.elapsedRealtime()
            val outcome = try {
                executeStep(
                    context = appContext,
                    workflow = workflow,
                    step = step,
                    rendered = rendered,
                    allowShell = allowShell,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                WorkflowStepOutcome(
                    success = false,
                    output = "步骤执行异常：${failure.message?.takeIf { it.isNotBlank() } ?: failure.javaClass.simpleName}",
                )
            }
            val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
            val stepResult = WorkflowStepRunResult(
                stepId = step.id,
                title = step.title.ifBlank { step.type.defaultTitle() },
                type = step.type,
                success = outcome.success,
                output = outcome.output.take(STEP_OUTPUT_MAX_CHARS),
                elapsedMs = elapsedMs,
            )
            stepResults += stepResult
            onStepProgress(index, stepResult)

            if (!outcome.success) {
                return@withContext WorkflowRunResult(
                    workflowId = workflow.id,
                    success = false,
                    stepResults = stepResults.toList(),
                    finalOutput = stepOutputs.lastOrNull().orEmpty(),
                    errorMessage = "第 ${index + 1} 步「${stepResult.title}」失败：${outcome.output.take(300)}",
                )
            }
            stepOutputs += outcome.output
        }

        WorkflowRunResult(
            workflowId = workflow.id,
            success = true,
            stepResults = stepResults.toList(),
            finalOutput = stepOutputs.lastOrNull().orEmpty(),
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
            WorkflowStepOutcome(false, "发送通知失败：${failure.message ?: failure.javaClass.simpleName}")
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

private data class WorkflowStepOutcome(
    val success: Boolean,
    val output: String,
)
