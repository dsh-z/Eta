package io.github.mangi.eta.data.repository

import android.content.Context
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.model.provider.AgentModelExecutionException
import io.github.mangi.eta.agent.model.provider.AgentModelFailure
import io.github.mangi.eta.agent.runtime.AgentRunCancelledException
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.ProviderSetting
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 供应商模型批量测速（TTFT 首响应延迟）与主力失效自动 Fallback 切换仓储。
 */
internal object ProviderLatencyAndFallbackRepository {
    private const val PREFS_NAME = "eta_provider_fallback"
    private const val KEY_FALLBACK_MODEL_ID = "global_fallback_model_id"
    private const val PING_TIMEOUT_MS = 9_000L
    private const val MAX_BATCH_PING = 12
    const val LATENCY_FAILED = -1L

    private val _latencyMapFlow = MutableStateFlow<Map<String, Long>>(emptyMap())
    val latencyMapFlow: StateFlow<Map<String, Long>> = _latencyMapFlow.asStateFlow()

    private val _fallbackModelIdFlow = MutableStateFlow<String?>(null)
    val fallbackModelIdFlow: StateFlow<String?> = _fallbackModelIdFlow.asStateFlow()

    @Volatile
    private var loaded = false

    fun loadFallbackModelId(context: Context): String? {
        if (!loaded) {
            synchronized(this) {
                if (!loaded) {
                    _fallbackModelIdFlow.value = context.applicationContext
                        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .getString(KEY_FALLBACK_MODEL_ID, null)
                        ?.takeIf { it.isNotBlank() }
                    loaded = true
                }
            }
        }
        return _fallbackModelIdFlow.value
    }

    fun saveFallbackModelId(context: Context, modelLocalId: String?) {
        val cleaned = modelLocalId?.trim()?.takeIf { it.isNotEmpty() }
        loaded = true
        _fallbackModelIdFlow.value = cleaned
        val editor = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
        if (cleaned == null) editor.remove(KEY_FALLBACK_MODEL_ID) else editor.putString(KEY_FALLBACK_MODEL_ID, cleaned)
        editor.apply()
    }

    suspend fun pingModels(
        provider: ProviderSetting,
        models: List<Model>,
    ): Map<String, Long> = withContext(Dispatchers.IO) {
        val targets = models.filter { it.isEnabled }.take(MAX_BATCH_PING)
        if (targets.isEmpty()) return@withContext emptyMap()
        val semaphore = Semaphore(3)
        val results = coroutineScope {
            targets.map { model ->
                async {
                    semaphore.withPermit {
                        val ms = pingSingleModel(provider, model)
                        model.id to ms
                    }
                }
            }.awaitAll()
        }
        val merged = _latencyMapFlow.value.toMutableMap()
        results.forEach { (id, ms) -> merged[id] = ms }
        _latencyMapFlow.value = merged
        results.toMap()
    }

    private suspend fun pingSingleModel(provider: ProviderSetting, model: Model): Long {
        val baseConfig = runCatching { RuntimeConfigRepository.buildRuntimeConfig(provider, model) }.getOrNull()
            ?: return LATENCY_FAILED
        val probeConfig = baseConfig.copy(
            thinkingEnabled = false,
            terminalTools = false,
            browserTools = false,
            deviceDirectTools = false,
            deviceSensitiveReadTools = false,
            deviceSensitiveActionTools = false,
            systemPrompt = "",
        )
        val startMs = System.currentTimeMillis()
        val controller = AgentRunController()
        var firstPacketMs: Long? = null
        val done = withTimeoutOrNull(PING_TIMEOUT_MS) {
            try {
                AgentModelClient.complete(
                    config = probeConfig,
                    prompt = "Reply OK",
                    toolExecutor = { AgentModelClient.ToolResult("{}") },
                    runController = controller,
                    pureChatOnly = true,
                    onEvent = { event ->
                        if (firstPacketMs == null && (event is AgentEvent.AssistantBlockDelta || event is AgentEvent.ProviderResponseStarted)) {
                            firstPacketMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                            controller.cancel()
                        }
                    },
                )
            } catch (_: Throwable) {
            }
            true
        }
        if (done == null) {
            controller.cancel()
            return LATENCY_FAILED
        }
        return firstPacketMs ?: run {
            val total = System.currentTimeMillis() - startMs
            if (total in 1..PING_TIMEOUT_MS && !controller.isCancelled) total else LATENCY_FAILED
        }
    }

    /** 判定是否属于可自动切换备用模型的故障（限流、超时、服务端 5xx 或传输异常）。 */
    fun isFallbackEligibleFailure(throwable: Throwable): Boolean {
        if (throwable is CancellationException || throwable is AgentRunCancelledException) return false
        val rootFailure = when (throwable) {
            is AgentModelExecutionException -> throwable.cause as? AgentModelFailure
            is AgentModelFailure -> throwable
            else -> throwable.cause as? AgentModelFailure
        }
        val code = rootFailure?.code.orEmpty().uppercase()
        if (code == "CONTEXT_OVERFLOW" || code == "AUTH_ERROR") return false
        if (code.contains("RATE") || code.contains("429") || code.contains("TIMEOUT") ||
            code.contains("SERVER") || code.contains("STREAM") || code.contains("TRANSPORT") ||
            code.contains("UPSTREAM") || code.contains("50")
        ) {
            return true
        }
        val msg = (rootFailure?.message ?: throwable.message).orEmpty().lowercase()
        return msg.contains("429") || msg.contains("502") || msg.contains("503") || msg.contains("504") ||
            msg.contains("timeout") || msg.contains("timed out") || msg.contains("rate limit") ||
            msg.contains("overloaded") || msg.contains("unavailable") || msg.contains("connection")
    }

    suspend fun resolveFallbackConfig(
        context: Context,
        failedConfig: AgentModelClient.ModelConfig,
    ): Pair<Model, AgentModelClient.ModelConfig>? {
        val fallbackId = loadFallbackModelId(context) ?: return null
        ProviderRepository.ensureBuiltInsMerged()
        val match = ProviderRepository.allProviders().firstNotNullOfOrNull { provider ->
            if (!provider.isEnabled) return@firstNotNullOfOrNull null
            provider.models.firstOrNull { it.id == fallbackId && it.isEnabled }?.let { provider to it }
        } ?: return null
        val (provider, model) = match
        if (model.modelId == failedConfig.model && provider.baseUrl.trim() == failedConfig.baseUrl.trim()) {
            return null
        }
        val built = runCatching { RuntimeConfigRepository.buildRuntimeConfig(provider, model) }.getOrNull() ?: return null
        val aligned = built.copy(
            thinkingEnabled = failedConfig.thinkingEnabled,
            reasoningEffort = failedConfig.reasoningEffort,
            terminalTools = failedConfig.terminalTools,
            browserTools = failedConfig.browserTools,
            deviceDirectTools = failedConfig.deviceDirectTools,
            deviceSensitiveReadTools = failedConfig.deviceSensitiveReadTools,
            deviceSensitiveActionTools = failedConfig.deviceSensitiveActionTools,
            autoCompactionEnabled = failedConfig.autoCompactionEnabled,
        )
        return model to aligned
    }
}
