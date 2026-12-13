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
)

@Serializable
data class WorkflowDefinition(
    val id: String,
    val name: String,
    val description: String = "",
    val steps: List<WorkflowStep>,
    val updatedAt: Long = System.currentTimeMillis(),
)

/** 单步执行结果；成功与失败都会产出，供运行面板实时展示。 */
data class WorkflowStepRunResult(
    val stepId: String,
    val title: String,
    val type: WorkflowStepType,
    val success: Boolean,
    val output: String,
    val elapsedMs: Long,
)

/** 整条工作流执行结果；任一步失败即中断并带上 [errorMessage]。 */
data class WorkflowRunResult(
    val workflowId: String,
    val success: Boolean,
    val stepResults: List<WorkflowStepRunResult>,
    val finalOutput: String,
    val errorMessage: String? = null,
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
