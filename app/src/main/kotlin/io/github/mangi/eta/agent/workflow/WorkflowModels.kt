package io.github.mangi.eta.agent.workflow

import kotlinx.serialization.Serializable

/**
 * 可视化工作流的数据模型。
 *
 * 设计约束：本文件必须保持纯 JVM（不引用 Android / OkHttp / Room），
 * 模板渲染也要能被普通 JVM 单测直接覆盖；持久化走 SharedPreferences + JSON，
 * 因此不需要任何 Room 迁移。
 */

@Serializable
enum class WorkflowStepType {
    /** 调用当前默认模型，只做纯文本问答（不挂工具）。 */
    MODEL_PROMPT,

    /** 通过一次性 Shell 原语执行命令。 */
    SHELL,

    /** GET/POST HTTP 抓取，输出响应文本。 */
    HTTP,

    /** 发送系统通知。 */
    NOTIFY,

    /** 协程延时等待。 */
    DELAY,
}

@Serializable
data class WorkflowStep(
    val id: String,
    val type: WorkflowStepType,
    val title: String,
    val template: String,
    val timeoutSeconds: Int = 60,
    /**
     * 该步失败后额外重试的次数（0 表示不重试）。
     *
     * 运行时会再夹到 `0..WORKFLOW_MAX_RETRIES`：字段带默认值且允许未知字段，
     * 旧版本 JSON 缺这两个字段时仍可直接反序列化。
     */
    val maxRetries: Int = 0,
    /** 该步最终失败（含重试耗尽）后是否继续执行后续步骤；false 时立即中断整条工作流。 */
    val continueOnFailure: Boolean = false,
)

/** 单步自动重试的硬上限：即使配置更大也只重试 3 次，避免坏步骤无限拖长运行时间。 */
internal const val WORKFLOW_MAX_RETRIES = 3

/** 两次尝试之间的固定等待（毫秒）；由挂起式 delay 实现，协程取消会立即中断等待。 */
internal const val WORKFLOW_RETRY_DELAY_MS = 500L

/** 归一化 [WorkflowStep.maxRetries]：负数按不重试处理，超过上限一律夹到 [WORKFLOW_MAX_RETRIES]。 */
internal fun WorkflowStep.effectiveMaxRetries(): Int =
    maxRetries.coerceIn(0, WORKFLOW_MAX_RETRIES)

@Serializable
data class WorkflowDefinition(
    val id: String,
    val name: String,
    val description: String = "",
    val steps: List<WorkflowStep>,
    val updatedAt: Long = System.currentTimeMillis(),
)

/** 单步执行结果；成功与失败都会产出，供运行面板实时展示。 */
@Serializable
data class WorkflowStepRunResult(
    val stepId: String,
    val title: String,
    val type: WorkflowStepType,
    val success: Boolean,
    val output: String,
    val elapsedMs: Long,
)

/**
 * 整条工作流执行结果。
 *
 * - 默认（`continueOnFailure = false`）任一步失败即中断，[success] 为 false 并带上 [errorMessage]；
 * - 失败步骤开启 `continueOnFailure` 时继续执行后续步骤，但 [success] 仍为 false，
 *   [errorMessage] 汇总所有被跳过的失败步骤，避免「有步骤失败却显示全部成功」。
 */
@Serializable
data class WorkflowRunResult(
    val workflowId: String,
    val success: Boolean,
    val stepResults: List<WorkflowStepRunResult>,
    val finalOutput: String,
    val errorMessage: String? = null,
)

/** 一次工作流运行的历史记录，独立于工作流定义持久化，供历史列表与配置重试/跳过使用。 */
@Serializable
data class WorkflowRunHistoryRecord(
    val id: String,
    val workflowId: String,
    val workflowName: String,
    val executedAtMs: Long,
    val success: Boolean,
    val finalOutput: String = "",
    val errorMessage: String? = null,
    val stepResults: List<WorkflowStepRunResult> = emptyList(),
)

/** `{{prev}}` / `{{stepN}}` / `{{input}}` 共用一次正则替换，避免用户输入被二次展开。 */
private val WORKFLOW_PLACEHOLDER = Regex(
    pattern = """\{\{\s*(prev|step(\d+)|input)\s*\}\}""",
    option = RegexOption.IGNORE_CASE,
)

/** 单独用于「是否需要运行入参」的判定，与渲染正则保持同样的大小写/空白容忍度。 */
private val WORKFLOW_INPUT_PLACEHOLDER = Regex(
    pattern = """\{\{\s*input\s*\}\}""",
    option = RegexOption.IGNORE_CASE,
)

/**
 * 渲染步骤模板：
 * - `{{prev}}` → 上一步输出（第一步时为空串）；
 * - `{{step1}}` / `{{step2}}` … → 第 N 步输出（1 起）；
 * - `{{input}}` → 本次运行的动态入参（未提供时为空串）；
 * - 越界或无法识别的占位符保持原样，避免把用户模板悄悄改写成语义不明的空串。
 *
 * 三类占位符在同一次 [Regex.replace] 中完成：即便 [userInput] 自身包含 `{{prev}}`
 * 之类的文本，也不会被再次展开。
 */
internal fun renderWorkflowTemplate(
    template: String,
    prevOutput: String,
    stepOutputs: List<String>,
    userInput: String = "",
): String = WORKFLOW_PLACEHOLDER.replace(template) { match ->
    val token = match.groupValues[1].lowercase()
    when (token) {
        "prev" -> prevOutput
        "input" -> userInput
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

/** 任一 SHELL / MODEL_PROMPT / NOTIFY 等步骤模板里出现 `{{input}}` 时，运行前必须先问用户要参数。 */
internal fun workflowRequiresInput(workflow: WorkflowDefinition): Boolean =
    workflow.steps.any { step -> WORKFLOW_INPUT_PLACEHOLDER.containsMatchIn(step.template) }

/** 超时秒数的合法区间；与 [WorkflowRunner] / [WorkflowRepository] 的归一化范围保持一致。 */
internal const val WORKFLOW_TIMEOUT_MIN_SECONDS = 1
internal const val WORKFLOW_TIMEOUT_MAX_SECONDS = 600

/** 工作流名称的即时校验：通过返回 `null`，否则返回可直接展示的中文提示。 */
internal fun workflowNameError(name: String): String? =
    if (name.isBlank()) "请填写工作流名称" else null

/** 步骤模板的即时校验：所有步骤类型都必须有可执行内容，空模板会直接失败。 */
internal fun workflowStepTemplateError(step: WorkflowStep): String? =
    if (step.template.isBlank()) "步骤模板不能为空，请填写要执行的内容" else null

/** 超时秒数的即时校验：必须是 [WORKFLOW_TIMEOUT_MIN_SECONDS]–[WORKFLOW_TIMEOUT_MAX_SECONDS] 的整数。 */
internal fun workflowTimeoutSecondsError(seconds: Int): String? =
    if (seconds in WORKFLOW_TIMEOUT_MIN_SECONDS..WORKFLOW_TIMEOUT_MAX_SECONDS) {
        null
    } else {
        "超时时间需为 $WORKFLOW_TIMEOUT_MIN_SECONDS–$WORKFLOW_TIMEOUT_MAX_SECONDS 之间的整数秒"
    }

/** 输入框原始文本版本：空串、非数字、越界都归为同一条可读提示。 */
internal fun workflowTimeoutSecondsError(raw: String): String? =
    workflowTimeoutSecondsError(raw.trim().toIntOrNull() ?: Int.MIN_VALUE)

/**
 * 汇总整条工作流的校验问题，供保存前一次性拦截。
 *
 * 返回空列表表示可以保存；每条提示都带步骤序号，避免用户在多步流程里找不到问题所在。
 */
internal fun validateWorkflow(workflow: WorkflowDefinition): List<String> = buildList {
    workflowNameError(workflow.name)?.let { add(it) }
    if (workflow.steps.isEmpty()) {
        add("请至少添加一个步骤")
    }
    workflow.steps.forEachIndexed { index, step ->
        workflowStepTemplateError(step)?.let { add("第 ${index + 1} 步：$it") }
        workflowTimeoutSecondsError(step.timeoutSeconds)?.let { add("第 ${index + 1} 步：$it") }
    }
}

/** 一键填入编辑器的模板预设；只保存静态定义，实际 id 由 [toWorkflowDefinition] 生成。 */
internal data class WorkflowTemplatePreset(
    val id: String,
    val name: String,
    val description: String,
    val steps: List<WorkflowStep>,
)

/** 把预设实例化为一条新工作流：复用传入的工作流 id，步骤 id 统一加前缀避免跨流程冲突。 */
internal fun WorkflowTemplatePreset.toWorkflowDefinition(
    workflowId: String,
    updatedAt: Long = System.currentTimeMillis(),
): WorkflowDefinition = WorkflowDefinition(
    id = workflowId,
    name = name,
    description = description,
    steps = steps.mapIndexed { index, step ->
        step.copy(id = "$workflowId-step-${index + 1}")
    },
    updatedAt = updatedAt,
)

/**
 * 三个常用模板：每日资讯摘要、HTTP 接口巡检 + 通知、定时命令执行。
 *
 * 预设与内置示例刻意分开：预设用于「新建时一键填入编辑器」，允许包含 `{{input}}`，
 * 让用户先看到占位符写法，再按需改成固定值。
 */
internal fun workflowTemplatePresets(): List<WorkflowTemplatePreset> = listOf(
    WorkflowTemplatePreset(
        id = "preset-daily-brief",
        name = "每日资讯摘要",
        description = "让模型总结当天值得关注的动态，再推送一条系统通知。",
        steps = listOf(
            WorkflowStep(
                id = "preset-daily-brief-step-1",
                type = WorkflowStepType.MODEL_PROMPT,
                title = "生成摘要",
                template = "请用简洁中文总结今天值得关注的科技与 AI 行业动态，列 3 条，每条不超过 40 字。" +
                    "只输出摘要正文，不要解释你的过程。",
                timeoutSeconds = 120,
            ),
            WorkflowStep(
                id = "preset-daily-brief-step-2",
                type = WorkflowStepType.NOTIFY,
                title = "推送摘要",
                template = "今日资讯摘要：\n{{prev}}",
                timeoutSeconds = 30,
            ),
        ),
    ),
    WorkflowTemplatePreset(
        id = "preset-http-patrol",
        name = "HTTP 接口巡检 + 通知",
        description = "请求一个接口，让模型判断状态是否正常并推送结论；运行时填写目标 URL。",
        steps = listOf(
            WorkflowStep(
                id = "preset-http-patrol-step-1",
                type = WorkflowStepType.HTTP,
                title = "请求接口",
                template = "GET {{input}}",
                timeoutSeconds = 30,
            ),
            WorkflowStep(
                id = "preset-http-patrol-step-2",
                type = WorkflowStepType.MODEL_PROMPT,
                title = "判断巡检结果",
                template = "下面是接口返回（含状态码）。请判断是否正常，并用一句话说明原因：\n{{prev}}",
                timeoutSeconds = 120,
            ),
            WorkflowStep(
                id = "preset-http-patrol-step-3",
                type = WorkflowStepType.NOTIFY,
                title = "推送巡检结论",
                template = "接口巡检：\n{{prev}}",
                timeoutSeconds = 30,
            ),
        ),
    ),
    WorkflowTemplatePreset(
        id = "preset-command",
        name = "定时命令执行",
        description = "执行一条只读命令并推送输出，适合放进定时任务做周期巡检。",
        steps = listOf(
            WorkflowStep(
                id = "preset-command-step-1",
                type = WorkflowStepType.SHELL,
                title = "执行命令",
                template = "uptime",
                timeoutSeconds = 60,
            ),
            WorkflowStep(
                id = "preset-command-step-2",
                type = WorkflowStepType.NOTIFY,
                title = "推送命令输出",
                template = "命令输出：\n{{prev}}",
                timeoutSeconds = 30,
            ),
        ),
    ),
)

/** 匹配 `java.lang.IllegalStateException: ` 这类异常类名前缀，避免把裸类名展示给用户。 */
private val EXCEPTION_CLASS_PREFIX = Regex(
    pattern = """^(?:[A-Za-z_$][\w$]*\.)+[A-Za-z_$][\w$]*(?:Exception|Error|Throwable)(?::\s*)?""",
)

/** 匹配不带包名的异常类名前缀，例如 `IllegalStateException: boom`。 */
private val SIMPLE_EXCEPTION_CLASS_PREFIX = Regex(
    pattern = """^[A-Za-z_$][\w$]*(?:Exception|Error|Throwable)(?::\s*)?""",
)

/** 匹配栈帧行，例如 `at io.github.Foo.bar(Foo.kt:12)`。 */
private val STACK_FRAME_LINE = Regex("""^at\s+[\w$.]+\(.*\)$""")

/**
 * 清洗异常文本：只保留第一行可读原因，去掉异常全类名与栈帧。
 *
 * 返回值可能为 `null`（原始文本为空或只有类名），调用方需给出兜底文案。
 */
internal fun sanitizeWorkflowErrorMessage(raw: String?): String? {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty()) return null
    val firstMeaningful = text.lineSequence()
        .map(String::trim)
        .firstOrNull { line ->
            line.isNotEmpty() &&
                !line.startsWith("Caused by:") &&
                !line.startsWith("Suppressed:") &&
                !STACK_FRAME_LINE.matches(line)
        }
        ?: return null
    val withoutPrefix = firstMeaningful.replace(EXCEPTION_CLASS_PREFIX, "").trim()
    // 只剩「类名 + 原因」时再剥一层简单类名；若剥完为空则保留原文，避免把信息抹没。
    val withoutSimplePrefix = withoutPrefix.replace(SIMPLE_EXCEPTION_CLASS_PREFIX, "").trim()
    val cleaned = withoutSimplePrefix.ifBlank { withoutPrefix }
    return cleaned.ifBlank { null }?.take(240)
}

/**
 * 把任意异常包装成中文可读提示：保留关键原因，但绝不展示裸异常类名或栈。
 *
 * 网络类异常按常见成因给出可操作建议；其余异常回退到清洗后的 message，
 * message 为空时使用 [fallback]，保证 UI 永远不会出现空白错误。
 */
internal fun friendlyWorkflowErrorMessage(
    failure: Throwable,
    fallback: String = "执行失败，请稍后重试",
): String {
    val detail = sanitizeWorkflowErrorMessage(failure.message)
    val lower = detail.orEmpty().lowercase()
    val hint = when {
        failure is java.net.UnknownHostException ||
            "unable to resolve host" in lower ||
            "no address associated with hostname" in lower ->
            "无法解析服务器地址，请检查网络连接或 URL 是否正确"
        failure is java.net.SocketTimeoutException ||
            failure is java.util.concurrent.TimeoutException ||
            "timeout" in lower ||
            "timed out" in lower ->
            "请求超时，请检查网络或适当调大步骤超时时间"
        failure is java.net.ConnectException ||
            "connection refused" in lower ||
            "failed to connect" in lower ->
            "无法连接服务器，请确认目标地址可访问"
        failure is javax.net.ssl.SSLException ->
            "安全连接（TLS）失败，请检查证书或改用 http 地址"
        failure is SecurityException ->
            "权限被拒绝，请检查系统授权后重试"
        failure is IllegalArgumentException ->
            "参数不合法"
        failure is java.io.IOException ->
            "网络读写失败，请稍后重试"
        else -> null
    }
    return when {
        hint == null -> detail ?: fallback
        detail == null || detail == hint -> hint
        else -> "$hint（原因：$detail）"
    }
}
