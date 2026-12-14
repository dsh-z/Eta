package io.github.mangi.eta.data.model

import kotlinx.serialization.Serializable

/**
 * Subagent 全局模型、思考与并发治理配置。
 *
 * [modelId] 为空表示跟随主 Agent 当前生效的模型；指定具体 Model.id 且对应服务商与模型仍启用时，
 * Subagent 优先使用该模型运行。[profileOverrides] 允许按 Profile 名称覆盖模型与推理强度。
 * 新增字段全部带默认值，保证旧版本 JSON 反序列化兼容。
 */
@Serializable
internal data class SubagentSettings(
    val modelId: String? = null,
    val reasoningEffort: String? = null,
    val maxConcurrentSubagents: Int = 3,
    val defaultTimeoutSeconds: Int = 180,
    val defaultMaxSteps: Int = 32,
    val profileOverrides: Map<String, SubagentProfileOverride> = emptyMap(),
) {
    val resolvedReasoningEffort: ReasoningEffort?
        get() = ReasoningEffort.fromWireValue(reasoningEffort)
}

/** 单个 Profile 的模型/推理强度覆盖；字段为空表示继续回退到全局 Subagent 设置。 */
@Serializable
internal data class SubagentProfileOverride(
    val modelId: String? = null,
    val reasoningEffort: String? = null,
) {
    val resolvedReasoningEffort: ReasoningEffort?
        get() = ReasoningEffort.fromWireValue(reasoningEffort)
}
