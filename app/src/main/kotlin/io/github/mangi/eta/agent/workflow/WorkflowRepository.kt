package io.github.mangi.eta.agent.workflow

import android.content.Context
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray

/**
 * 工作流的轻量持久化：`SharedPreferences("eta_workflows_v1")` + kotlinx.serialization JSON。
 *
 * 刻意不建表、不动 Room schema：工作流只是「可执行配置」，与定时任务通过 `workflow:<id>`
 * 提示词触发码解耦，避免升级时引入数据库迁移。
 */
internal object WorkflowRepository {
    private const val PREFS_NAME = "eta_workflows_v1"
    private const val KEY_WORKFLOWS = "workflows"
    private const val KEY_SEEDED = "seeded_defaults"
    private const val KEY_RUN_HISTORY = "workflow_run_history_json"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val workflowsSerializer = ListSerializer(WorkflowDefinition.serializer())
    private val runHistorySerializer = ListSerializer(WorkflowRunHistoryRecord.serializer())
    private val mutationLock = Any()

    /** 读取全部工作流；首次且本地为空时自动预置开箱即用示例。 */
    fun listWorkflows(context: Context): List<WorkflowDefinition> = synchronized(mutationLock) {
        val prefs = preferences(context)
        val stored = decode(prefs.getString(KEY_WORKFLOWS, null))
        when {
            stored.isNotEmpty() -> stored
            prefs.getBoolean(KEY_SEEDED, false) -> emptyList()
            else -> defaultWorkflows().also { seeded ->
                prefs.edit()
                    .putString(KEY_WORKFLOWS, encode(seeded))
                    .putBoolean(KEY_SEEDED, true)
                    .apply()
            }
        }
    }

    fun getWorkflow(context: Context, id: String): WorkflowDefinition? =
        listWorkflows(context).firstOrNull { it.id == id }

    /** 新建或按 id 覆盖；列表保持插入顺序，便于用户按创建顺序查看。 */
    fun saveWorkflow(context: Context, workflow: WorkflowDefinition) {
        val normalized = workflow.copy(
            name = workflow.name.trim().ifBlank { "未命名工作流" },
            steps = workflow.steps.map { step ->
                step.copy(
                    title = step.title.trim().ifBlank { step.type.defaultTitle() },
                    timeoutSeconds = step.timeoutSeconds.coerceIn(1, 600),
                )
            },
            updatedAt = System.currentTimeMillis(),
        )
        synchronized(mutationLock) {
            val current = listWorkflows(context)
            val next = if (current.any { it.id == normalized.id }) {
                current.map { if (it.id == normalized.id) normalized else it }
            } else {
                current + normalized
            }
            persist(context, next)
        }
    }

    fun deleteWorkflow(context: Context, id: String) {
        synchronized(mutationLock) {
            val next = listWorkflows(context).filterNot { it.id == id }
            persist(context, next)
        }
    }

    /** 读取执行历史：按执行时间降序，最多返回 [limit] 条；独立 key，不影响工作流定义。 */
    fun listRunHistory(context: Context, limit: Int = 30): List<WorkflowRunHistoryRecord> =
        synchronized(mutationLock) {
            decodeRunHistory(preferences(context).getString(KEY_RUN_HISTORY, null))
                .sortedByDescending { it.executedAtMs }
                .take(limit.coerceAtLeast(0))
        }

    /** 追加一条执行历史：新记录置顶，超过 [maxRecords] 截断；任何持久化失败都不应让运行崩溃。 */
    fun appendRunHistory(
        context: Context,
        record: WorkflowRunHistoryRecord,
        maxRecords: Int = 30,
    ) {
        runCatching {
            synchronized(mutationLock) {
                val prefs = preferences(context)
                val current = decodeRunHistory(prefs.getString(KEY_RUN_HISTORY, null))
                val next = (listOf(record) + current).take(maxRecords.coerceAtLeast(0))
                prefs.edit()
                    .putString(KEY_RUN_HISTORY, encodeRunHistory(next))
                    .apply()
            }
        }
    }

    /** 清空执行历史；只移除历史 key，绝不触碰工作流定义。 */
    fun clearRunHistory(context: Context) {
        synchronized(mutationLock) {
            preferences(context).edit().remove(KEY_RUN_HISTORY).apply()
        }
    }

    private fun persist(context: Context, workflows: List<WorkflowDefinition>) {
        preferences(context).edit()
            .putString(KEY_WORKFLOWS, encode(workflows))
            .putBoolean(KEY_SEEDED, true)
            .apply()
    }

    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * 逐条解码：单个条目损坏时只丢弃该条，不牵连整份工作流列表。
     *
     * 历史实现用 `runCatching { ... }.getOrDefault(emptyList())`，一条脏数据就会让
     * 全部工作流「凭空消失」；这里改为按 JSON 数组元素逐个反序列化，并过滤空 id。
     */
    internal fun decode(raw: String?): List<WorkflowDefinition> {
        if (raw.isNullOrBlank()) return emptyList()
        val elements = runCatching { json.parseToJsonElement(raw) as? JsonArray }
            .getOrNull()
            ?: return emptyList()
        return elements.mapNotNull { element ->
            runCatching {
                json.decodeFromJsonElement(WorkflowDefinition.serializer(), element)
            }.getOrNull()
        }.filter { it.id.isNotBlank() }
    }

    private fun encode(workflows: List<WorkflowDefinition>): String =
        json.encodeToString(workflowsSerializer, workflows)

    /** 逐条解码执行历史：单条损坏只丢弃该条，不牵连整份历史。 */
    internal fun decodeRunHistory(raw: String?): List<WorkflowRunHistoryRecord> {
        if (raw.isNullOrBlank()) return emptyList()
        val elements = runCatching { json.parseToJsonElement(raw) as? JsonArray }
            .getOrNull()
            ?: return emptyList()
        return elements.mapNotNull { element ->
            runCatching {
                json.decodeFromJsonElement(WorkflowRunHistoryRecord.serializer(), element)
            }.getOrNull()
        }.filter { it.id.isNotBlank() }
    }

    private fun encodeRunHistory(records: List<WorkflowRunHistoryRecord>): String =
        json.encodeToString(runHistorySerializer, records)

    /**
     * 三个开箱即用示例：模型+通知、终端+模型+通知、HTTP+模型摘要。
     *
     * 内置示例刻意不包含 `{{input}}`：首次进入工作流页无需任何运行参数，
     * 用户自行加占位符后才由 [workflowRequiresInput] 触发入参对话框。
     * 持久化格式与字段保持不变，历史数据可直接反序列化。
     */
    internal fun defaultWorkflows(): List<WorkflowDefinition> {
        val now = System.currentTimeMillis()
        return listOf(
            WorkflowDefinition(
                id = "wf-daily-brief",
                name = "每日信息简报",
                description = "用模型总结当天值得关注的动态，再推送一条系统通知。",
                steps = listOf(
                    WorkflowStep(
                        id = "wf-daily-brief-step-1",
                        type = WorkflowStepType.MODEL_PROMPT,
                        title = "生成简报",
                        template = "请用简洁中文总结今天值得关注的科技与 AI 行业动态，列 3 条，每条不超过 40 字。" +
                            "只输出简报正文，不要解释你的过程。",
                        timeoutSeconds = 120,
                    ),
                    WorkflowStep(
                        id = "wf-daily-brief-step-2",
                        type = WorkflowStepType.NOTIFY,
                        title = "推送简报",
                        template = "今日信息简报：\n{{prev}}",
                        timeoutSeconds = 30,
                    ),
                ),
                updatedAt = now,
            ),
            WorkflowDefinition(
                id = "wf-storage-inspection",
                name = "本机存储空间巡检",
                description = "执行 df -h 读取存储快照，交给模型分析风险并推送结论。",
                steps = listOf(
                    WorkflowStep(
                        id = "wf-storage-inspection-step-1",
                        type = WorkflowStepType.SHELL,
                        title = "读取存储快照",
                        template = "df -h",
                        timeoutSeconds = 30,
                    ),
                    WorkflowStep(
                        id = "wf-storage-inspection-step-2",
                        type = WorkflowStepType.MODEL_PROMPT,
                        title = "分析空间风险",
                        template = "下面是设备存储空间快照。请判断是否存在空间不足风险，" +
                            "并给出 2~3 条可执行的清理建议，总字数控制在 200 字内：\n{{prev}}",
                        timeoutSeconds = 120,
                    ),
                    WorkflowStep(
                        id = "wf-storage-inspection-step-3",
                        type = WorkflowStepType.NOTIFY,
                        title = "推送巡检结论",
                        template = "存储空间巡检：\n{{prev}}",
                        timeoutSeconds = 30,
                    ),
                ),
                updatedAt = now,
            ),
            WorkflowDefinition(
                id = "wf-http-connectivity",
                name = "网页/接口连通性检测",
                description = "抓取一个网页或接口，再让模型用一句话概括可访问性与内容。",
                steps = listOf(
                    WorkflowStep(
                        id = "wf-http-connectivity-step-1",
                        type = WorkflowStepType.HTTP,
                        title = "抓取目标页面",
                        template = "GET https://www.example.com",
                        timeoutSeconds = 30,
                    ),
                    WorkflowStep(
                        id = "wf-http-connectivity-step-2",
                        type = WorkflowStepType.MODEL_PROMPT,
                        title = "生成连通性摘要",
                        template = "下面是一次 HTTP 抓取结果（含状态码）。请判断目标是否可访问，" +
                            "并用一句话概括页面内容或失败原因：\n{{prev}}",
                        timeoutSeconds = 120,
                    ),
                ),
                updatedAt = now,
            ),
        )
    }
}

internal fun WorkflowStepType.defaultTitle(): String = when (this) {
    WorkflowStepType.MODEL_PROMPT -> "模型提示词"
    WorkflowStepType.SHELL -> "终端脚本"
    WorkflowStepType.HTTP -> "HTTP 请求"
    WorkflowStepType.NOTIFY -> "发送通知"
    WorkflowStepType.DELAY -> "延时等待"
}
