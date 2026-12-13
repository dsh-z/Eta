package io.github.mangi.eta.data.provider

import io.github.mangi.eta.agent.model.provider.ProviderUrls
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.ModelReasoningCapabilities
import io.github.mangi.eta.data.model.ModelSource
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.model.CustomProviderSetting
import io.github.mangi.eta.data.model.GeminiProviderSetting
import io.github.mangi.eta.data.model.OpenAiCompatibleProviderSetting
import io.github.mangi.eta.data.model.OpenAiEndpointMode
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.model.ProviderSourceTypes

internal object OfficialModelCatalog {
    internal const val CURRENT_REVISION = 6

    // 旧安装只补入本次新增的模型，避免恢复用户主动删除的旧预设。
    private val additionsByRevision = mapOf(
        1 to mapOf(
            ProviderSourceTypes.OPENAI to setOf("gpt-6-astra", "gpt-6-sol", "gpt-6-luna"),
            ProviderSourceTypes.ANTHROPIC to setOf("claude-fable-5-1", "claude-opus-5-5"),
            ProviderSourceTypes.BAILIAN to setOf(
                "qwen3.8-max", "qwen3.8-flash", "deepseek-v4.1-flash", "kimi-k3",
            ),
            ProviderSourceTypes.DEEPSEEK to setOf("deepseek-flash"),
            ProviderSourceTypes.MIMO to setOf("mimo-v2.6-pro", "mimo-v2.6-flash"),
            ProviderSourceTypes.STEPFUN to setOf("step-5-preview"),
        ),
        2 to mapOf(ProviderSourceTypes.OPENAI to setOf("gpt-6.1-sol")),
        4 to mapOf(ProviderSourceTypes.GEMINI to setOf("gemini-3.8-flash", "gemini-4-argon", "gemini-3.5-flash-lite")),
        5 to mapOf(ProviderSourceTypes.GEMINI to setOf("gemini-4-carbon")),
        6 to mapOf(ProviderSourceTypes.GEMINI to setOf("gemini-4-neon", "gemini-4-hydrogen")),
    )

    private val modelsByCatalogId: Map<String, List<Model>> = mapOf(
        ProviderSourceTypes.OPENAI to listOf(
            officialModel(
                id = "builtin-openai-gpt-6-1-sol",
                modelId = "gpt-6.1-sol",
                displayName = "GPT-6.1 Sol",
                ownedBy = "openai",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_050_000,
            ),
            officialModel(
                id = "builtin-openai-gpt-6-luna",
                modelId = "gpt-6-luna",
                displayName = "GPT-6 Luna",
                ownedBy = "openai",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_050_000,
            ),
            officialModel(
                id = "builtin-openai-gpt-6-astra",
                modelId = "gpt-6-astra",
                displayName = "GPT-6 Astra",
                ownedBy = "openai",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_050_000,
            ),
        ).map { it.copy(contextWindowOverride = it.contextWindow) },
        ProviderSourceTypes.GEMINI to listOf(
            officialModel(
                id = "builtin-gemini-4-neon",
                modelId = "gemini-4-neon",
                displayName = "Gemini 4 Neon",
                ownedBy = "google",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_048_576,
            ),
            officialModel(
                id = "builtin-gemini-4-hydrogen",
                modelId = "gemini-4-hydrogen",
                displayName = "Gemini 4 Hydrogen",
                ownedBy = "google",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_048_576,
            ),
            officialModel(
                id = "builtin-gemini-4-carbon",
                modelId = "gemini-4-carbon",
                displayName = "Gemini 4 Carbon",
                ownedBy = "google",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                contextWindow = 1_048_576,
            ),
            officialModel(
                id = "builtin-gemini-3-8-flash",
                modelId = "gemini-3.8-flash",
                displayName = "Gemini 3.8 Flash",
                ownedBy = "google",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_048_576,
            ),
            officialModel(
                id = "builtin-gemini-4-argon",
                modelId = "gemini-4-argon",
                displayName = "Gemini 4 Argon",
                ownedBy = "google",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_048_576,
            ),
            officialModel(
                id = "builtin-gemini-3-5-flash-lite",
                modelId = "gemini-3.5-flash-lite",
                displayName = "Gemini 3.5 Flash-Lite",
                ownedBy = "google",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_048_576,
            ),
        ).map { it.copy(contextWindowOverride = it.contextWindow) },
        ProviderSourceTypes.ANTHROPIC to listOf(
            officialModel(
                id = "builtin-anthropic-claude-fable-5-1",
                modelId = "claude-fable-5-1",
                displayName = "Claude Fable 5.1",
                ownedBy = "anthropic",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-anthropic-claude-opus-5-5",
                modelId = "claude-opus-5-5",
                displayName = "Claude Opus 5.5",
                ownedBy = "anthropic",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-anthropic-claude-fable-5",
                modelId = "claude-fable-5",
                displayName = "Claude Fable 5",
                ownedBy = "anthropic",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-anthropic-claude-opus-4-8",
                modelId = "claude-opus-4-8",
                displayName = "Claude Opus 4.8",
                ownedBy = "anthropic",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-anthropic-claude-sonnet-5",
                modelId = "claude-sonnet-5",
                displayName = "Claude Sonnet 5",
                ownedBy = "anthropic",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                contextWindow = 1_000_000,
            ),
        ),
        ProviderSourceTypes.BAILIAN to listOf(
            officialModel(
                id = "builtin-bailian-qwen3-8-max",
                modelId = "qwen3.8-max",
                displayName = "Qwen3.8 Max",
                ownedBy = "qwen",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video"),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-bailian-qwen3-8-flash",
                modelId = "qwen3.8-flash",
                displayName = "Qwen3.8 Flash",
                ownedBy = "qwen",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video"),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-bailian-qwen3-7-plus",
                modelId = "qwen3.7-plus",
                displayName = "Qwen3.7 Plus",
                ownedBy = "qwen",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-bailian-deepseek-v4-1-flash",
                modelId = "deepseek-v4.1-flash",
                displayName = "DeepSeek V4.1 Flash",
                ownedBy = "deepseek",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-bailian-kimi-k3",
                modelId = "kimi-k3",
                displayName = "Kimi K3",
                ownedBy = "moonshot",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-bailian-kimi-k2-7-code",
                modelId = "kimi-k2.7-code",
                displayName = "Kimi K2.7 Code",
                ownedBy = "moonshot",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video"),
                toolCall = true,
                reasoning = true,
                contextWindow = 256_000,
            ),
            officialModel(
                id = "builtin-bailian-kimi-k2-6",
                modelId = "kimi-k2.6",
                displayName = "Kimi K2.6",
                ownedBy = "moonshot",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video"),
                toolCall = true,
                reasoning = true,
                contextWindow = 256_000,
            ),
        ),
        ProviderSourceTypes.DEEPSEEK to listOf(
            officialModel(
                id = "builtin-deepseek-v4-pro",
                modelId = "deepseek-v4-pro",
                displayName = "DeepSeek V4 Pro",
                ownedBy = "deepseek",
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_048_576,
            ),
            officialModel(
                id = "builtin-deepseek-flash",
                modelId = "deepseek-flash",
                displayName = "DeepSeek Flash",
                ownedBy = "deepseek",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_048_576,
            ),
        ),
        ProviderSourceTypes.MOONSHOT to listOf(
            officialModel(
                id = "builtin-kimi-k3",
                modelId = "kimi-k3",
                displayName = "Kimi K3",
                ownedBy = "moonshot",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video"),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_048_576,
            ),
            officialModel(
                id = "builtin-kimi-k2-7-code",
                modelId = "kimi-k2.7-code",
                displayName = "Kimi K2.7 Code",
                ownedBy = "moonshot",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video"),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 256_000,
            ),
            officialModel(
                id = "builtin-kimi-k2-7-code-highspeed",
                modelId = "kimi-k2.7-code-highspeed",
                displayName = "Kimi K2.7 Code HighSpeed",
                ownedBy = "moonshot",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video"),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 256_000,
            ),
            officialModel(
                id = "builtin-kimi-k2-6",
                modelId = "kimi-k2.6",
                displayName = "Kimi K2.6",
                ownedBy = "moonshot",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video"),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 256_000,
            ),
        ),
        ProviderSourceTypes.MIMO to listOf(
            officialModel(
                id = "builtin-mimo-v2-6-pro",
                modelId = "mimo-v2.6-pro",
                displayName = "MiMo V2.6 Pro",
                ownedBy = "xiaomi",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video", "audio"),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-mimo-v2-6-flash",
                modelId = "mimo-v2.6-flash",
                displayName = "MiMo V2.6 Flash",
                ownedBy = "xiaomi",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video", "audio"),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-mimo-v2-5-pro",
                modelId = "mimo-v2.5-pro",
                displayName = "MiMo V2.5 Pro",
                ownedBy = "xiaomi",
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-mimo-v2-5",
                modelId = "mimo-v2.5",
                displayName = "MiMo V2.5",
                ownedBy = "xiaomi",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video", "audio"),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
        ),
        ProviderSourceTypes.MINIMAX to listOf(
            officialModel(
                id = "builtin-minimax-m3",
                modelId = "MiniMax-M3",
                displayName = "MiniMax M3",
                ownedBy = "minimax",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video"),
                toolCall = true,
                reasoning = true,
                contextWindow = 1_000_000,
            ),
        ),
        ProviderSourceTypes.STEPFUN to listOf(
            officialModel(
                id = "builtin-stepfun-step-5-preview",
                modelId = "step-5-preview",
                displayName = "Step 5 Preview",
                ownedBy = "stepfun",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video"),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-stepfun-step-3-7-flash",
                modelId = "step-3.7-flash",
                displayName = "Step 3.7 Flash",
                ownedBy = "stepfun",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video"),
                toolCall = true,
                reasoning = true,
                contextWindow = 256_000,
            ),
        ),
        ProviderSourceTypes.VOLCENGINE to listOf(
            officialModel(
                id = "builtin-volcengine-doubao-seed-evolving",
                modelId = "doubao-seed-evolving",
                displayName = "Doubao Seed Evolving",
                ownedBy = "volcengine",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video"),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-volcengine-doubao-seed-2-1-pro",
                modelId = "doubao-seed-2-1-pro-260915",
                displayName = "Doubao Seed 2.1 Pro",
                ownedBy = "volcengine",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video"),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-volcengine-doubao-seed-2-1-turbo",
                modelId = "doubao-seed-2-1-turbo-260628",
                displayName = "Doubao Seed 2.1 Turbo",
                ownedBy = "volcengine",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video"),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 256_000,
            ),
            officialModel(
                id = "builtin-volcengine-doubao-seed-2-1-lite",
                modelId = "doubao-seed-2-1-lite-260915",
                displayName = "Doubao Seed 2.1 Lite",
                ownedBy = "volcengine",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video"),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
        ),
        ProviderSourceTypes.ZHIPU to listOf(
            officialModel(
                id = "builtin-zhipu-glm-5-4",
                modelId = "glm-5.4",
                displayName = "GLM-5.4",
                ownedBy = "zhipu",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video"),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-zhipu-glm-5-3",
                modelId = "glm-5.3",
                displayName = "GLM-5.3",
                ownedBy = "zhipu",
                inputModalities = listOf(Model.TEXT_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-zhipu-glm-5-3-flash",
                modelId = "glm-5.3-flash",
                displayName = "GLM-5.3 Flash",
                ownedBy = "zhipu",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video"),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-zhipu-glm-5-3-flashx",
                modelId = "glm-5.3-flashx",
                displayName = "GLM-5.3 FlashX",
                ownedBy = "zhipu",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY, "video"),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
        ),
        ProviderSourceTypes.HUNYUAN to listOf(
            officialModel(
                id = "builtin-hunyuan-hy4",
                modelId = "hy4",
                displayName = "Hunyuan 4",
                ownedBy = "tencent",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
            officialModel(
                id = "builtin-hunyuan-hy4-flash",
                modelId = "hy4-flash",
                displayName = "Hunyuan 4 Flash",
                ownedBy = "tencent",
                inputModalities = listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY),
                toolCall = true,
                reasoning = true,
                structuredOutput = true,
                contextWindow = 1_000_000,
            ),
        ),
    )

    fun modelsForProvider(provider: ProviderSetting): List<Model> =
        modelsForCatalogId(catalogIdFor(provider))
            .let { models ->
                if (provider is GeminiProviderSetting && provider.isVertexAi) {
                    val location = ProviderUrls.vertexConfiguredLocation(provider.baseUrl, provider.vertexLocation)
                    val official = ProviderUrls.isOfficialVertexBaseUrl(provider.baseUrl)
                    models.filter { model ->
                        GeminiModelCapabilities.isGemini4(model.modelId) && when {
                            !official || location in setOf("global", "us", "eu") -> true
                            location in setOf("europe-west2", "asia-southeast1") -> model.modelId == "gemini-4-argon"
                            else -> false
                        }
                    }
                } else models
            }
            .map { it.withCatalogReasoningCapabilities(catalogIdFor(provider)) }
            .withStableSortOrder()

    fun modelsAddedSince(provider: ProviderSetting, revision: Int): List<Model> {
        val catalogId = catalogIdFor(provider) ?: return emptyList()
        val addedIds = additionsByRevision
            .filterKeys { it > revision }
            .values
            .flatMap { it[catalogId].orEmpty() }
            .toSet()
        return modelsForProvider(provider).filter { it.modelId in addedIds }
    }

    internal data class InferredModelProfile(
        val catalogId: String?,
        val model: Model,
        val exactCatalogMatch: Boolean,
    )

    private val allCatalogEntries: List<Pair<String, Model>> by lazy {
        modelsByCatalogId.entries.flatMap { (cid, list) -> list.map { cid to it } }
    }

    private val allCatalogByExactId: Map<String, Pair<String, Model>> by lazy {
        linkedMapOf<String, Pair<String, Model>>().apply {
            allCatalogEntries.forEach { pair ->
                putIfAbsent(pair.second.modelId.lowercase(), pair)
            }
        }
    }

    private val allCatalogByCompactId: Map<String, Pair<String, Model>> by lazy {
        linkedMapOf<String, Pair<String, Model>>().apply {
            allCatalogEntries.forEach { pair ->
                putIfAbsent(compactModelKey(pair.second.modelId), pair)
            }
        }
    }

    fun enrich(provider: ProviderSetting, models: List<Model>): List<Model> =
        enrich(catalogId = catalogIdFor(provider), models = models)

    internal fun enrich(catalogId: String?, models: List<Model>): List<Model> =
        models.map { model ->
            val inferred = inferMetadata(model.modelId, preferredCatalogId = catalogId) ?: return@map model
            val official = inferred.model
            val matchedCatalogId = inferred.catalogId
            val resolvedCapabilities = official.reasoningCapabilities
                ?: matchedCatalogId?.let { ReasoningCapabilityResolver.catalogCapabilities(it, official.modelId) }
            model.copy(
                displayName = if (inferred.exactCatalogMatch) {
                    model.displayName
                        .takeUnless { it.isBlank() || it == model.modelId }
                        ?: official.displayName
                } else {
                    model.displayName
                },
                ownedBy = model.ownedBy ?: official.ownedBy,
                contextWindow = model.contextWindow ?: official.contextWindow,
                maxOutputTokens = model.maxOutputTokens ?: official.maxOutputTokens,
                inputModalities = model.inputModalities.ifEmpty { official.inputModalities },
                outputModalities = model.outputModalities.ifEmpty { official.outputModalities },
                attachment = model.attachment ?: official.attachment,
                toolCall = model.toolCall ?: official.toolCall,
                reasoning = model.reasoning ?: official.reasoning,
                reasoningCapabilities = if (model.reasoning == false) {
                    null
                } else {
                    model.reasoningCapabilities ?: resolvedCapabilities
                },
                structuredOutput = model.structuredOutput ?: official.structuredOutput,
                supportsTemperature = model.supportsTemperature ?: official.supportsTemperature,
            )
        }

    /**
     * 按 Model ID 智能推断上下文窗口与思考能力/深度：
     * 1. 优先精确匹配指定厂商目录；
     * 2. 跨厂商目录匹配（自动去除中转站常见的 `vendor/` 前缀、`-free`/`:free`/`-preview` 后缀及连字符变体，如 `workbuddy-ai/hy4flash-free` -> `hy4-flash`）；
     * 3. 兜底匹配主流模型家族（GPT / Claude / Gemini / DeepSeek / Qwen / GLM / Kimi / Grok / Hunyuan 等）。
     */
    internal fun inferMetadata(
        rawModelId: String,
        preferredCatalogId: String? = null,
    ): InferredModelProfile? {
        val trimmed = rawModelId.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase()

        if (preferredCatalogId != null) {
            val exactInPreferred = modelsByCatalogId[preferredCatalogId]
                ?.firstOrNull { it.modelId.equals(lower, ignoreCase = true) }
            if (exactInPreferred != null) {
                return InferredModelProfile(
                    catalogId = preferredCatalogId,
                    model = exactInPreferred.withCatalogReasoningCapabilities(preferredCatalogId),
                    exactCatalogMatch = true,
                )
            }
        }

        val candidates = normalizedModelCandidates(lower)
        for (candidate in candidates) {
            allCatalogByExactId[candidate]?.let { (cid, found) ->
                return InferredModelProfile(
                    catalogId = cid,
                    model = found.withCatalogReasoningCapabilities(cid),
                    exactCatalogMatch = preferredCatalogId == cid && candidate == lower,
                )
            }
        }
        for (candidate in candidates) {
            val compact = compactModelKey(candidate)
            if (compact.length < 3) continue
            allCatalogByCompactId[compact]?.let { (cid, found) ->
                return InferredModelProfile(
                    catalogId = cid,
                    model = found.withCatalogReasoningCapabilities(cid),
                    exactCatalogMatch = false,
                )
            }
        }
        val bestCandidate = candidates.lastOrNull() ?: lower
        return inferFamilyFallback(bestCandidate, rawLower = lower)
    }

    private fun normalizedModelCandidates(lower: String): List<String> {
        val result = linkedSetOf<String>()
        result.add(lower)
        val afterSlash = lower.substringAfterLast('/')
        result.add(afterSlash)
        val withoutColonTag = afterSlash.substringBefore(':').substringBefore('@')
        result.add(withoutColonTag)

        var stripped = withoutColonTag
        val channelSuffixes = listOf(
            "-free", "-vip", "-pro-channel", "-channel", "-online",
            "-thinking", "-nothinking", "-non-thinking", "-reasoner",
            "-latest", "-preview", "-beta", "-alpha", "-exp",
        )
        var changed = true
        while (changed) {
            changed = false
            val dateStripped = stripped.replace(Regex("-20\\d{6}$"), "")
                .replace(Regex("-\\d{4}$"), "")
            if (dateStripped != stripped && dateStripped.length >= 3) {
                stripped = dateStripped
                result.add(stripped)
                changed = true
            }
            for (suffix in channelSuffixes) {
                if (stripped.endsWith(suffix) && stripped.length > suffix.length + 2) {
                    stripped = stripped.removeSuffix(suffix)
                    result.add(stripped)
                    changed = true
                }
            }
        }
        return result.toList()
    }

    private fun compactModelKey(value: String): String = buildString(value.length) {
        for (ch in value) {
            if (ch.isLetterOrDigit()) append(ch.lowercaseChar())
        }
    }

    private fun inferFamilyFallback(normalized: String, rawLower: String): InferredModelProfile? {
        val compact = compactModelKey(normalized)
        val lowToHigh = listOf(ReasoningEffort.LOW, ReasoningEffort.MEDIUM, ReasoningEffort.HIGH)
        val lowToMax = listOf(
            ReasoningEffort.LOW,
            ReasoningEffort.MEDIUM,
            ReasoningEffort.HIGH,
            ReasoningEffort.XHIGH,
            ReasoningEffort.MAX,
        )
        val explicitThinkingTag = "-thinking" in rawLower || ":thinking" in rawLower ||
            "reasoner" in normalized || compact.contains("deepseekr1") || compact.startsWith("qwq")
        val explicitNoThinking = "nothinking" in compact || "nonthinking" in compact

        fun fallback(
            modelId: String,
            contextWindow: Int,
            reasoning: Boolean,
            capabilities: ModelReasoningCapabilities? = null,
            vision: Boolean = true,
        ): InferredModelProfile {
            val effectiveReasoning = if (explicitNoThinking) false else (reasoning || explicitThinkingTag)
            val effectiveCaps = when {
                !effectiveReasoning -> null
                capabilities != null -> capabilities
                else -> ModelReasoningCapabilities(
                    supportedEfforts = lowToHigh,
                    defaultEffort = ReasoningEffort.MEDIUM,
                    defaultEnabled = true,
                    canDisable = true,
                )
            }
            return InferredModelProfile(
                catalogId = null,
                model = Model(
                    id = "inferred-$modelId",
                    modelId = modelId,
                    displayName = modelId,
                    source = ModelSource.CATALOG,
                    contextWindow = contextWindow,
                    inputModalities = if (vision) listOf(Model.TEXT_MODALITY, Model.IMAGE_MODALITY) else listOf(Model.TEXT_MODALITY),
                    toolCall = true,
                    reasoning = effectiveReasoning,
                    reasoningCapabilities = effectiveCaps,
                ),
                exactCatalogMatch = false,
            )
        }

        return when {
            compact.startsWith("hy4") || compact.startsWith("hunyuan") -> fallback(
                modelId = normalized,
                contextWindow = if (compact.startsWith("hy4")) 1_000_000 else 256_000,
                reasoning = compact.startsWith("hy4") || compact.contains("t1") || explicitThinkingTag,
                capabilities = ModelReasoningCapabilities(
                    supportedEfforts = lowToHigh,
                    defaultEffort = ReasoningEffort.MEDIUM,
                    defaultEnabled = true,
                    canDisable = true,
                ),
            )
            compact.startsWith("gemini4") || compact.startsWith("gemini3") || compact.startsWith("gemini25") -> fallback(
                modelId = normalized,
                contextWindow = 1_048_576,
                reasoning = true,
                capabilities = ModelReasoningCapabilities(
                    supportedEfforts = lowToHigh,
                    defaultEffort = ReasoningEffort.HIGH,
                    defaultEnabled = true,
                    canDisable = !compact.contains("pro"),
                ),
            )
            compact.startsWith("claude") -> {
                val isModernClaude = compact.contains("claude4") || compact.contains("claude5") ||
                    compact.contains("claude37") || compact.contains("fable") ||
                    compact.contains("sonnet4") || compact.contains("opus4") ||
                    compact.contains("sonnet5") || compact.contains("opus5")
                val ctx = if (compact.contains("claude5") || compact.contains("fable") || compact.contains("opus48") || compact.contains("1m")) {
                    1_000_000
                } else {
                    200_000
                }
                fallback(
                    modelId = normalized,
                    contextWindow = ctx,
                    reasoning = isModernClaude || explicitThinkingTag,
                    capabilities = ModelReasoningCapabilities(
                        supportedEfforts = lowToMax,
                        defaultEffort = ReasoningEffort.HIGH,
                        defaultEnabled = true,
                        canDisable = true,
                    ),
                )
            }
            compact.startsWith("gpt6") || compact.startsWith("gpt5") -> fallback(
                modelId = normalized,
                contextWindow = if (compact.startsWith("gpt6")) 1_050_000 else 400_000,
                reasoning = true,
                capabilities = ModelReasoningCapabilities(
                    supportedEfforts = lowToMax,
                    defaultEffort = ReasoningEffort.MEDIUM,
                    defaultEnabled = true,
                    canDisable = true,
                ),
            )
            compact.startsWith("gpt41") -> fallback(
                modelId = normalized,
                contextWindow = 1_047_576,
                reasoning = false,
            )
            compact.startsWith("gpt4o") || compact.startsWith("gpt4turbo") -> fallback(
                modelId = normalized,
                contextWindow = 128_000,
                reasoning = false,
            )
            compact.matches(Regex("^o[134](mini|pro|high)?.*")) -> fallback(
                modelId = normalized,
                contextWindow = 200_000,
                reasoning = true,
                capabilities = ModelReasoningCapabilities(
                    supportedEfforts = lowToHigh,
                    defaultEffort = ReasoningEffort.MEDIUM,
                    defaultEnabled = true,
                    mandatory = true,
                ),
            )
            compact.startsWith("deepseek") -> fallback(
                modelId = normalized,
                contextWindow = if (compact.contains("v4")) 256_000 else 128_000,
                reasoning = compact.contains("r1") || compact.contains("reasoner") || compact.contains("v4") || explicitThinkingTag,
                capabilities = ModelReasoningCapabilities(
                    supportedEfforts = listOf(ReasoningEffort.LOW, ReasoningEffort.HIGH, ReasoningEffort.MAX),
                    defaultEffort = ReasoningEffort.HIGH,
                    defaultEnabled = true,
                    canDisable = !compact.contains("r1") && !compact.contains("reasoner"),
                ),
                vision = false,
            )
            compact.startsWith("qwen3") || compact.startsWith("qwq") -> fallback(
                modelId = normalized,
                contextWindow = if (compact.contains("qwen37") || compact.contains("qwen38") || compact.contains("1m")) 1_000_000 else 256_000,
                reasoning = true,
                capabilities = ModelReasoningCapabilities(
                    supportedEfforts = lowToHigh,
                    defaultEffort = ReasoningEffort.HIGH,
                    defaultEnabled = true,
                    canDisable = !compact.startsWith("qwq"),
                ),
            )
            compact.startsWith("glm45") || compact.startsWith("glm46") || compact.startsWith("glm47") || compact.startsWith("glm5") -> fallback(
                modelId = normalized,
                contextWindow = if (compact.startsWith("glm5")) 256_000 else 128_000,
                reasoning = true,
                capabilities = ModelReasoningCapabilities(
                    supportedEfforts = listOf(ReasoningEffort.LOW, ReasoningEffort.HIGH, ReasoningEffort.MAX),
                    defaultEffort = ReasoningEffort.HIGH,
                    defaultEnabled = true,
                    canDisable = true,
                ),
            )
            compact.startsWith("kimik2") || compact.startsWith("kimik3") -> fallback(
                modelId = normalized,
                contextWindow = 256_000,
                reasoning = true,
                capabilities = ModelReasoningCapabilities(
                    supportedEfforts = listOf(ReasoningEffort.LOW, ReasoningEffort.HIGH, ReasoningEffort.MAX),
                    defaultEffort = ReasoningEffort.HIGH,
                    defaultEnabled = true,
                    canDisable = !compact.startsWith("kimik3"),
                ),
            )
            compact.startsWith("grok3") || compact.startsWith("grok4") -> fallback(
                modelId = normalized,
                contextWindow = if (compact.startsWith("grok4")) 256_000 else 131_072,
                reasoning = compact.startsWith("grok4") || compact.contains("mini") || explicitThinkingTag,
                capabilities = ModelReasoningCapabilities(
                    supportedEfforts = lowToHigh,
                    defaultEffort = ReasoningEffort.HIGH,
                    defaultEnabled = true,
                    canDisable = true,
                ),
            )
            compact.startsWith("doubaoseed") || compact.startsWith("minimaxm") || compact.startsWith("mimov2") || compact.startsWith("step3") || compact.startsWith("step5") -> fallback(
                modelId = normalized,
                contextWindow = 256_000,
                reasoning = true,
                capabilities = ModelReasoningCapabilities(
                    supportedEfforts = lowToHigh,
                    defaultEffort = ReasoningEffort.HIGH,
                    defaultEnabled = true,
                    canDisable = true,
                ),
            )
            explicitThinkingTag -> fallback(
                modelId = normalized,
                contextWindow = 128_000,
                reasoning = true,
            )
            else -> null
        }
    }

    private fun modelsForCatalogId(catalogId: String?): List<Model> =
        modelsByCatalogId[catalogId].orEmpty()

    private fun Model.withCatalogReasoningCapabilities(catalogId: String?): Model =
        copy(
            reasoningCapabilities = reasoningCapabilities
                ?: catalogId?.let { ReasoningCapabilityResolver.catalogCapabilities(it, modelId) }
        )

    private fun List<Model>.withStableSortOrder(): List<Model> =
        mapIndexed { index, model -> model.copy(sortOrder = index) }

    private fun catalogIdFor(provider: ProviderSetting): String? {
        val resolved = ProviderSourceRegistry.resolve(provider)
        if (resolved != ProviderSourceTypes.CUSTOM) return resolved
        val endpointMode = when (provider) {
            is OpenAiCompatibleProviderSetting -> provider.endpointMode
            is CustomProviderSetting -> provider.endpointMode
            else -> null
        }
        return ProviderSourceTypes.OPENAI.takeIf { endpointMode == OpenAiEndpointMode.RESPONSES }
    }

    private fun officialModel(
        id: String,
        modelId: String,
        displayName: String,
        ownedBy: String,
        inputModalities: List<String> = listOf(Model.TEXT_MODALITY),
        outputModalities: List<String> = listOf(Model.TEXT_MODALITY),
        contextWindow: Int? = null,
        maxOutputTokens: Int? = null,
        attachment: Boolean? = null,
        toolCall: Boolean? = null,
        reasoning: Boolean? = null,
        structuredOutput: Boolean? = null,
        supportsTemperature: Boolean? = null,
    ): Model =
        Model(
            id = id,
            modelId = modelId,
            displayName = displayName,
            ownedBy = ownedBy,
            isBuiltIn = true,
            source = ModelSource.CATALOG,
            contextWindow = contextWindow,
            maxOutputTokens = maxOutputTokens,
            inputModalities = inputModalities,
            outputModalities = outputModalities,
            attachment = attachment,
            toolCall = toolCall,
            reasoning = reasoning,
            structuredOutput = structuredOutput,
            supportsTemperature = supportsTemperature,
        )
}
