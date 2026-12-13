package io.github.mangi.eta.data.repository

import android.content.Context
import io.github.mangi.eta.agent.device.LocalNetworkPermission
import io.github.mangi.eta.agent.memory.AgentMemoryContext
import io.github.mangi.eta.agent.model.provider.AgentHttpClient
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.runtime.AgentRunCancelledException
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import io.github.mangi.eta.agent.web.AgentWebTools
import io.github.mangi.eta.agent.web.WebHttpTransport
import io.github.mangi.eta.data.model.enabledModel
import io.github.mangi.eta.data.model.selectedOrFirstModel
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * 深度研究流水线所处的阶段。
 */
internal enum class DeepResearchPhase {
    IDLE,
    PLANNING,
    SEARCHING,
    READING,
    SYNTHESIZING,
    PAUSED,
    COMPLETED,
    CANCELLED,
    ERROR,
}

/**
 * 一次研究中抓取到的单条网页来源。
 */
@Serializable
internal data class ResearchSourceItem(
    val index: Int,
    val title: String,
    val url: String,
    val snippet: String,
    val fetchedChars: Int = 0,
)

/**
 * 本地保存的一份完整研究报告。
 */
@Serializable
internal data class ResearchReportRecord(
    val id: String,
    val topic: String,
    val modelDisplayName: String,
    val createdAt: Long,
    val reportMarkdown: String,
    val sources: List<ResearchSourceItem>,
)

/**
 * 深度研究界面的完整可观察状态。
 */
internal data class DeepResearchUiState(
    val phase: DeepResearchPhase = DeepResearchPhase.IDLE,
    val topic: String = "",
    val progress: Float = 0f,
    val statusMessage: String = "",
    val subQueries: List<String> = emptyList(),
    val sources: List<ResearchSourceItem> = emptyList(),
    val logs: List<String> = emptyList(),
    val reportMarkdown: String = "",
    val errorMessage: String? = null,
)

private val LIST_MARKER = Regex("""^\s*(?:\d{1,2}\s*[.、)．）]\s*|[-*•·]\s*)(.+)$""")
private val WHITESPACE = Regex("""\s+""")

/**
 * 从模型输出（JSON 数组 / 编号列表）中提取检索子问题。
 *
 * 支持 `["a","b"]`、`{"queries":[...]}`、`{"sub_queries":[...]}` 以及
 * `1. xxx`、`1、xxx`、`1) xxx`、`- xxx` 等列表写法。结果会去除包裹引号、
 * Markdown 粗体与重复项，并按 [maxQueries] 截断；无法解析时回退到主题本身。
 */
internal fun parseResearchSubQueries(
    rawText: String,
    fallbackTopic: String,
    maxQueries: Int = 4,
): List<String> {
    if (maxQueries <= 0) return emptyList()
    val parsed = parseSubQueriesFromJson(rawText).ifEmpty { parseSubQueriesFromLines(rawText) }
    val unique = LinkedHashMap<String, String>()
    parsed.forEach { raw ->
        val query = normalizeQuery(raw)
        if (query.isEmpty()) return@forEach
        val key = query.lowercase(Locale.US)
        unique.putIfAbsent(key, query)
    }
    val limited = unique.values.take(maxQueries)
    return limited.ifEmpty { listOf(fallbackTopic) }
}

private fun parseSubQueriesFromJson(rawText: String): List<String> {
    val text = rawText.trim()
    if (text.isEmpty()) return emptyList()
    if (text.startsWith("{")) {
        val root = runCatching { JSONObject(text) }.getOrNull()
        if (root != null) {
            for (key in listOf("queries", "sub_queries", "subQueries", "questions", "search_queries", "plan")) {
                val values = root.optJSONArray(key)?.let(::subQueryValues).orEmpty()
                if (values.isNotEmpty()) return values
            }
            val keys = root.keys()
            while (keys.hasNext()) {
                val values = root.optJSONArray(keys.next())?.let(::subQueryValues).orEmpty()
                if (values.isNotEmpty()) return values
            }
        }
    }
    val candidates = buildList {
        if (text.startsWith("[")) add(text)
        val firstArray = text.indexOf('[')
        val lastArray = text.lastIndexOf(']')
        if (firstArray >= 0 && lastArray > firstArray) add(text.substring(firstArray, lastArray + 1))
    }
    for (candidate in candidates) {
        val parsed = runCatching { JSONArray(candidate) }.getOrNull() ?: continue
        val values = subQueryValues(parsed)
        if (values.isNotEmpty()) return values
    }
    return emptyList()
}

private fun subQueryValues(parsed: JSONArray): List<String> {
    val values = mutableListOf<String>()
    for (index in 0 until parsed.length()) {
        when (val item = parsed.opt(index)) {
            is String -> if (item.isNotBlank()) values.add(item)
            is JSONObject -> sequenceOf("query", "q", "text", "title", "sub_query", "subQuery")
                .map { item.optText(it) }
                .firstOrNull { it.isNotEmpty() }
                ?.let(values::add)
            else -> Unit
        }
    }
    return values
}

private fun parseSubQueriesFromLines(rawText: String): List<String> =
    rawText.lineSequence()
        .mapNotNull { line -> LIST_MARKER.matchEntire(line)?.groupValues?.getOrNull(1) }
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .toList()

private fun normalizeQuery(raw: String): String {
    var value = raw.replace(WHITESPACE, " ").trim()
    value = value.removePrefix("- ").removePrefix("* ").trim()
    value = value.trim('"', '\'', '`')
    if (value.length >= 4 && value.startsWith("**") && value.endsWith("**")) {
        value = value.substring(2, value.length - 2).trim()
    }
    LIST_MARKER.matchEntire(value)?.groupValues?.getOrNull(1)?.let { value = it.trim() }
    return value.trim('"', '\'', '`').trim()
}

/**
 * 容错解析 `web_search` 工具返回的 JSON，提取标题 / URL / 摘要。
 *
 * 兼容顶层数组、`results` / `items` / `sources` 数组、`data` 包裹以及
 * `content` 内嵌 JSON 字符串；缺少 URL 或 URL 非 http(s) 的条目会被跳过，
 * 相同 URL 只保留首次出现，最终索引从 1 开始并按 [maxUrls] 截断。
 */
internal fun extractUrlsFromSearchToolResult(
    toolJson: String,
    maxUrls: Int = 6,
): List<ResearchSourceItem> {
    if (maxUrls <= 0 || toolJson.isBlank()) return emptyList()
    val root = runCatching { JSONTokener(toolJson).nextValue() }.getOrNull() ?: return emptyList()
    val arrays = mutableListOf<JSONArray>()
    collectSearchArrays(root, arrays, depth = 0)
    if (arrays.isEmpty()) return emptyList()

    val seen = LinkedHashSet<String>()
    val items = mutableListOf<ResearchSourceItem>()
    for (array in arrays) {
        for (index in 0 until array.length()) {
            if (items.size >= maxUrls) break
            val entry = array.optJSONObject(index) ?: continue
            val url = entry.optText("url").ifEmpty { entry.optText("link") }
                .ifEmpty { entry.optText("href") }
                .trim()
            if (url.isEmpty() || !(url.startsWith("http://") || url.startsWith("https://"))) continue
            if (!seen.add(url)) continue
            val title = entry.optText("title").ifEmpty { entry.optText("name") }.ifEmpty { url }
            val snippet = entry.optText("snippet")
                .ifEmpty { entry.optText("summary") }
                .ifEmpty { entry.optText("description") }
                .ifEmpty { entry.optText("content") }
            items.add(
                ResearchSourceItem(
                    index = items.size + 1,
                    title = title,
                    url = url,
                    snippet = snippet,
                ),
            )
        }
        if (items.size >= maxUrls) break
    }
    return items
}

private fun collectSearchArrays(value: Any?, sink: MutableList<JSONArray>, depth: Int) {
    if (depth > 4 || value == null) return
    when (value) {
        is JSONArray -> {
            val objects = (0 until value.length()).mapNotNull { value.optJSONObject(it) }
            if (objects.any { it.optText("url").isNotEmpty() }) {
                sink.add(value)
            } else {
                for (index in 0 until value.length()) {
                    collectSearchArrays(value.opt(index), sink, depth + 1)
                }
            }
        }
        is JSONObject -> {
            for (key in listOf("results", "items", "sources", "data", "search_results", "result")) {
                if (value.has(key)) collectSearchArrays(value.opt(key), sink, depth + 1)
            }
            val content = value.optText("content")
            if (content.startsWith("[") || content.startsWith("{")) {
                runCatching { JSONTokener(content).nextValue() }.getOrNull()?.let {
                    collectSearchArrays(it, sink, depth + 1)
                }
            }
        }
        is String -> {
            val trimmed = value.trim()
            if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
                runCatching { JSONTokener(trimmed).nextValue() }.getOrNull()?.let {
                    collectSearchArrays(it, sink, depth + 1)
                }
            }
        }
    }
}

private fun JSONObject.optText(key: String): String {
    if (!has(key) || isNull(key)) return ""
    return optString(key, "").trim()
}

private data class FetchedPage(
    val title: String,
    val text: String,
    val totalChars: Int,
)

private data class FetchedSource(
    val source: ResearchSourceItem,
    val body: String,
)

/**
 * 独立的深度研究引擎：规划 → 搜索 → 抓取 → 汇总，并持久化最近 20 份报告。
 *
 * 与对话 Agent 运行完全解耦，仅复用 [AgentModelClient] 的模型调用与
 * [AgentWebTools] 的网页搜索/正文抽取能力。
 */
internal object DeepResearchRepository {
    const val MAX_STORED_REPORTS = 20
    const val MAX_SUB_QUERIES = 4
    const val MAX_SOURCES = 6

    private const val PREFS_NAME = "eta_deep_research_reports"
    private const val KEY_REPORTS = "reports"
    private const val MAX_LOG_LINES = 80
    private const val FETCH_MAX_CHARS = 8_000
    private const val BODY_BUDGET_CHARS = 26_000
    private const val BODY_PER_SOURCE_CHARS = 5_000

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val activePhases = setOf(
        DeepResearchPhase.PLANNING,
        DeepResearchPhase.SEARCHING,
        DeepResearchPhase.READING,
        DeepResearchPhase.SYNTHESIZING,
    )

    private val _stateFlow = MutableStateFlow(DeepResearchUiState())
    val stateFlow: StateFlow<DeepResearchUiState> = _stateFlow.asStateFlow()

    @Volatile
    private var runController: AgentRunController? = null

    @Volatile
    private var runJob: Job? = null

    @Volatile
    private var runScope: CoroutineScope? = null

    @Volatile
    private var runToken: Int = 0

    @Volatile
    private var phaseBeforePause: DeepResearchPhase = DeepResearchPhase.IDLE

    private val steeringHints = CopyOnWriteArrayList<String>()

    /** 供 UI / 调试读取当前运行的控制器；无运行时为 null。 */
    val activeController: AgentRunController?
        get() = runController

    /**
     * 启动一次深度研究。重复调用会先取消上一次运行。
     */
    fun startResearch(
        context: Context,
        topic: String,
        providerId: String?,
        modelId: String?,
    ) {
        val trimmedTopic = topic.trim()
        if (trimmedTopic.isEmpty()) {
            _stateFlow.value = DeepResearchUiState(
                phase = DeepResearchPhase.ERROR,
                topic = topic,
                statusMessage = "请输入研究课题",
                errorMessage = "研究课题不能为空",
            )
            return
        }

        val previousJob = runJob
        val previousController = runController
        runScope?.cancel()
        previousController?.cancel()
        previousJob?.cancel()

        val token = ++runToken
        val controller = AgentRunController()
        steeringHints.clear()
        phaseBeforePause = DeepResearchPhase.PLANNING
        runController = controller
        _stateFlow.value = DeepResearchUiState(
            phase = DeepResearchPhase.PLANNING,
            topic = trimmedTopic,
            progress = 0.03f,
            statusMessage = "正在解析模型并规划检索子问题…",
            logs = listOf("开始深度研究：$trimmedTopic"),
        )

        val appContext = context.applicationContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        runScope = scope
        runJob = scope.launch {
            runPipeline(
                token = token,
                context = appContext,
                topic = trimmedTopic,
                providerId = providerId,
                modelId = modelId,
                controller = controller,
            )
        }
    }

    /** 在下一个检查点挂起流水线，保留已抓取的来源与已生成内容。 */
    fun pause() {
        if (_stateFlow.value.phase !in activePhases) return
        val controller = runController ?: return
        phaseBeforePause = _stateFlow.value.phase
        controller.pause()
        publish { state ->
            state.copy(
                phase = DeepResearchPhase.PAUSED,
                statusMessage = "已暂停，可输入纠偏指令后继续",
                logs = state.logged("已暂停深度研究"),
            )
        }
    }

    /**
     * 恢复执行。可选 [steeringHint] 会附加进后续阶段提示词，用于纠偏研究重点。
     */
    fun resume(steeringHint: String? = null) {
        if (_stateFlow.value.phase != DeepResearchPhase.PAUSED) return
        val controller = runController ?: return
        val hint = steeringHint?.trim().orEmpty()
        if (hint.isNotEmpty()) steeringHints.add(hint)
        val target = phaseBeforePause.takeIf { it in activePhases } ?: DeepResearchPhase.SEARCHING
        controller.resume()
        publish { state ->
            state.copy(
                phase = target,
                statusMessage = if (hint.isNotEmpty()) "已应用纠偏指令，继续研究…" else "继续研究…",
                logs = state.logged(
                    if (hint.isNotEmpty()) "继续研究（纠偏：$hint）" else "继续研究",
                ),
            )
        }
    }

    /** 取消当前研究并清理运行资源。 */
    fun cancel() {
        val controller = runController ?: return
        controller.cancel()
        runJob?.cancel()
        runScope?.cancel()
        publish { state ->
            state.copy(
                phase = DeepResearchPhase.CANCELLED,
                statusMessage = "已取消深度研究",
                errorMessage = null,
                logs = state.logged("用户取消了本次深度研究"),
            )
        }
    }

    private suspend fun runPipeline(
        token: Int,
        context: Context,
        topic: String,
        providerId: String?,
        modelId: String?,
        controller: AgentRunController,
    ) {
        try {
            controller.throwIfCancelled()
            val config = resolveRuntimeConfig(providerId, modelId)
                ?: error("未找到可用模型，请先在服务商设置中启用一个模型")
            val modelName = config.modelDisplayName.trim().ifBlank { config.model.trim() }

            publish(token) { state ->
                state.copy(
                    statusMessage = "使用 $modelName 拆解检索子问题…",
                    logs = state.logged("使用模型：$modelName"),
                )
            }

            controller.throwIfCancelled()
            val planningResponse = AgentModelClient.complete(
                config = config,
                prompt = buildPlanningPrompt(topic),
                toolExecutor = NoopToolExecutor,
                runController = controller,
                memoryContext = AgentMemoryContext.DISABLED,
                capabilitiesProvider = { AgentToolCapabilities(rootAvailable = false) },
                pureChatOnly = true,
            )
            val subQueries = parseResearchSubQueries(
                rawText = planningResponse.content,
                fallbackTopic = topic,
                maxQueries = MAX_SUB_QUERIES,
            )
            publish(token) { state ->
                state.copy(
                    phase = DeepResearchPhase.SEARCHING,
                    progress = 0.2f,
                    subQueries = subQueries,
                    statusMessage = "已拆解 ${subQueries.size} 个检索子问题，开始搜索…",
                    logs = state.logged("检索子问题：" + subQueries.joinToString("；")),
                )
            }

            val webTools = AgentWebTools(
                transport = WebHttpTransport(AgentHttpClient.client),
                localNetworkAccess = {
                    LocalNetworkPermission.accessState(context).name.lowercase(Locale.ROOT)
                },
                runtimeConfig = {
                    runBlocking { WebToolsSettingsRepository.resolveRuntimeConfig(context) }
                },
            )
            val fetched = mutableListOf<FetchedSource>()
            val sources = mutableListOf<ResearchSourceItem>()
            // 取消时立即中断在途 HTTP，而不是等当前请求超时后再回到检查点。
            val webBinding = controller.register { runCatching { webTools.close() } }
            try {
                val candidates = LinkedHashMap<String, ResearchSourceItem>()
                subQueries.forEachIndexed { queryIndex, query ->
                    controller.throwIfCancelled()
                    publish(token) { state ->
                        state.copy(
                            phase = DeepResearchPhase.SEARCHING,
                            progress = 0.2f + 0.26f * queryIndex / subQueries.size,
                            statusMessage = "正在搜索：$query",
                            logs = state.logged("搜索：$query"),
                        )
                    }
                    val raw = webTools.execute(
                        "web_search",
                        JSONObject()
                            .put("query", searchQueryWithHints(query))
                            .put("max_results", 5),
                    )
                    extractUrlsFromSearchToolResult(raw, maxUrls = MAX_SUB_QUERIES)
                        .forEach { item ->
                            if (candidates.size >= MAX_SOURCES) return@forEach
                            if (!candidates.containsKey(item.url)) {
                                val source = item.copy(index = candidates.size + 1)
                                candidates[item.url] = source
                                sources.add(source)
                            }
                        }
                    publish(token) { state ->
                        state.copy(
                            sources = sources.toList(),
                            progress = 0.2f + 0.26f * (queryIndex + 1) / subQueries.size,
                            logs = state.logged(
                                if (sources.isEmpty()) "「$query」未返回可用结果" else
                                    "「$query」累计候选来源 ${sources.size} 条",
                            ),
                        )
                    }
                }

                if (sources.isEmpty()) {
                    publish(token) { state ->
                        state.copy(
                            phase = DeepResearchPhase.READING,
                            progress = 0.52f,
                            statusMessage = "未取得网页结果，将依据检索摘要撰写报告…",
                            logs = state.logged("未取得可抓取网页，跳过正文抓取"),
                        )
                    }
                } else {
                    publish(token) { state ->
                        state.copy(
                            phase = DeepResearchPhase.READING,
                            progress = 0.5f,
                            statusMessage = "正在抓取 ${sources.size} 个网页正文…",
                            logs = state.logged("开始抓取网页正文"),
                        )
                    }
                }

                sources.toList().forEachIndexed { current, source ->
                    controller.throwIfCancelled()
                    publish(token) { state ->
                        state.copy(
                            statusMessage = "正在阅读：${source.title}",
                            progress = 0.5f + 0.28f * current / sources.size.coerceAtLeast(1),
                            logs = state.logged("抓取正文：${source.url}"),
                        )
                    }
                    val raw = webTools.execute(
                        "fetch_url",
                        JSONObject().put("url", source.url).put("max_chars", FETCH_MAX_CHARS),
                    )
                    val page = parseFetchedPage(raw)
                    val updated = if (page == null) {
                        source.copy(fetchedChars = 0)
                    } else {
                        source.copy(
                            title = page.title.ifBlank { source.title },
                            snippet = page.text.take(300).ifBlank { source.snippet },
                            fetchedChars = page.text.length,
                        )
                    }
                    sources[current] = updated
                    if (page != null && page.text.isNotBlank()) {
                        fetched.add(FetchedSource(updated, page.text))
                    }
                    publish(token) { state ->
                        state.copy(
                            sources = sources.toList(),
                            progress = 0.5f + 0.28f * (current + 1) / sources.size.coerceAtLeast(1),
                            logs = state.logged(
                                if (page == null) "抓取失败，保留检索摘要：${source.url}"
                                else "已抓取 ${page.text.length} 字：${source.url}",
                            ),
                        )
                    }
                }
            } finally {
                webBinding.close()
                webTools.close()
            }

            controller.throwIfCancelled()
            val hints = drainSteeringHints()
            publish(token) { state ->
                state.copy(
                    phase = DeepResearchPhase.SYNTHESIZING,
                    progress = 0.8f,
                    statusMessage = "正在结合 ${sources.size} 个来源撰写报告…",
                    logs = state.logged("开始汇总报告" + if (hints.isEmpty()) "" else "（含纠偏指令）"),
                )
            }

            val reportBuilder = StringBuilder()
            val synthesisResponse = AgentModelClient.complete(
                config = config,
                prompt = buildSynthesisPrompt(topic, sources, fetched, hints),
                toolExecutor = NoopToolExecutor,
                runController = controller,
                memoryContext = AgentMemoryContext.DISABLED,
                capabilitiesProvider = { AgentToolCapabilities(rootAvailable = false) },
                pureChatOnly = true,
                onEvent = { event ->
                    if (event is AgentEvent.AssistantBlockDelta &&
                        event.kind == AgentEvent.AssistantBlockKind.TEXT &&
                        event.delta.isNotEmpty()
                    ) {
                        controller.throwIfCancelled()
                        reportBuilder.append(event.delta)
                        val snapshot = reportBuilder.toString()
                        publish(token) { state -> state.copy(reportMarkdown = snapshot) }
                    }
                },
            )
            val report = synthesisResponse.content.ifBlank { reportBuilder.toString() }.trim()
            if (report.isEmpty()) error("模型未返回报告正文，请稍后重试")
            controller.throwIfCancelled()
            val finalReport = withReferenceFallback(report, sources)

            val record = ResearchReportRecord(
                id = UUID.randomUUID().toString(),
                topic = topic,
                modelDisplayName = modelName,
                createdAt = System.currentTimeMillis(),
                reportMarkdown = finalReport,
                sources = sources.toList(),
            )
            publish(token) { state ->
                state.copy(
                    phase = DeepResearchPhase.COMPLETED,
                    progress = 1f,
                    statusMessage = "研究完成，可复制报告或从历史报告中回看",
                    reportMarkdown = finalReport,
                    sources = record.sources,
                    errorMessage = null,
                    logs = state.logged("研究完成，报告 ${finalReport.length} 字，来源 ${record.sources.size} 条"),
                )
            }
            runCatching { saveReport(context, record) }
        } catch (cancelled: AgentRunCancelledException) {
            if (token == runToken) {
                publish(token) { state ->
                    state.copy(
                        phase = DeepResearchPhase.CANCELLED,
                        statusMessage = "已取消深度研究",
                        logs = state.logged("运行已取消"),
                    )
                }
            }
        } catch (_: CancellationException) {
            if (token == runToken) {
                publish(token) { state ->
                    state.copy(
                        phase = DeepResearchPhase.CANCELLED,
                        statusMessage = "已取消深度研究",
                        logs = state.logged("运行已取消"),
                    )
                }
            }
        } catch (failure: Throwable) {
            if (token == runToken) {
                // AgentModelClient 会把检查点异常包装成 AgentModelExecutionException，
                // 因此取消状态必须以控制器为准，不能只看异常类型。
                val wasCancelled = controller.isCancelled || failure is AgentRunCancelledException
                publish(token) { state ->
                    if (wasCancelled) {
                        state.copy(
                            phase = DeepResearchPhase.CANCELLED,
                            statusMessage = "已取消深度研究",
                            logs = state.logged("运行已取消"),
                        )
                    } else {
                        state.copy(
                            phase = DeepResearchPhase.ERROR,
                            statusMessage = "研究失败：" + (failure.message ?: failure.javaClass.simpleName),
                            errorMessage = failure.message ?: failure.javaClass.simpleName,
                            logs = state.logged("失败：" + (failure.message ?: failure.javaClass.simpleName)),
                        )
                    }
                }
            }
        } finally {
            if (token == runToken) {
                runJob = null
                runScope = null
                runController = null
            }
        }
    }

    private suspend fun resolveRuntimeConfig(
        providerId: String?,
        modelId: String?,
    ): AgentModelClient.ModelConfig? {
        ProviderRepository.ensureBuiltInsMerged()
        val providers = ProviderRepository.allProviders()
        val base = when {
            modelId != null -> providers.enabledModel(modelId)
                ?.takeIf { providerId == null || it.provider.id == providerId }
                ?.let { RuntimeConfigRepository.buildRuntimeConfig(it.provider, it.model) }
            providerId != null -> providers
                .firstOrNull { it.id == providerId && it.isEnabled }
                ?.let { provider ->
                    provider.selectedOrFirstModel(null)?.let { model ->
                        RuntimeConfigRepository.buildRuntimeConfig(provider, model)
                    }
                }
            else -> null
        } ?: RuntimeConfigRepository.currentRuntimeConfig()
        return base?.copy(
            terminalTools = false,
            browserTools = false,
            deviceDirectTools = false,
            deviceSensitiveReadTools = false,
            deviceSensitiveActionTools = false,
            subagentTools = false,
            hostedWebSearchEnabled = false,
            autoCompactionEnabled = false,
        )
    }

    /** 已暂停时用户给出的纠偏要求，也会拼进后续搜索词，避免只影响最终汇总。 */
    private fun searchQueryWithHints(query: String): String {
        val hints = steeringHints.takeLast(2).map { it.take(120) }
        if (hints.isEmpty()) return query
        return (listOf(query) + hints).joinToString(" ")
    }

    private fun buildPlanningPrompt(topic: String): String = buildString {
        appendLine("你是深度研究规划器。请把下面的研究课题拆解为 3-4 个互补的检索子问题，")
        appendLine("覆盖背景、关键事实、争议/风险与最新进展；子问题应同时包含中文与英文检索角度。")
        appendLine("只输出一个 JSON 字符串数组，不要输出解释、Markdown 代码块或额外文字。")
        appendLine()
        appendLine("研究课题：")
        append(topic)
    }

    private fun buildSynthesisPrompt(
        topic: String,
        sources: List<ResearchSourceItem>,
        fetched: List<FetchedSource>,
        hints: List<String>,
    ): String = buildString {
        appendLine("你是一位严谨的深度研究分析师。请仅依据下面提供的已抓取来源，撰写一份完整的中文研究报告。")
        appendLine("要求：")
        appendLine("1. 使用 Markdown，包含「## 摘要」「## 关键发现」「## 详细分析」「## 风险与局限」「## 参考文献」。")
        appendLine("2. 每个关键结论后用 [1][2] 的格式标注来源编号，编号必须与来源列表一致，不得编造编号。")
        appendLine("3. 引用内容与来源冲突时明确说明分歧；证据不足时直接标注「资料不足」，不要臆测。")
        appendLine("4. 「## 参考文献」逐行输出：- [编号] 标题 - URL。")
        appendLine("5. 不要输出思考过程或工具调用说明，只输出最终报告。")
        appendLine()
        appendLine("研究课题：")
        appendLine(topic)
        if (hints.isNotEmpty()) {
            appendLine()
            appendLine("用户补充的纠偏要求（优先级最高）：")
            hints.forEach { appendLine("- $it") }
        }
        appendLine()
        appendLine("来源列表：")
        sources.forEach { source ->
            appendLine("[${source.index}] ${source.title}")
            appendLine("URL: ${source.url}")
            if (source.snippet.isNotBlank()) appendLine("摘要：${source.snippet.take(400)}")
        }
        if (fetched.isNotEmpty()) {
            appendLine()
            appendLine("已抓取正文（按编号引用，超出预算会截断）：")
            var budget = BODY_BUDGET_CHARS
            fetched.forEach { item ->
                if (budget <= 0) return@forEach
                val body = item.body.take(minOf(BODY_PER_SOURCE_CHARS, budget))
                if (body.isBlank()) return@forEach
                budget -= body.length
                appendLine("【来源 ${item.source.index}】${item.source.title}")
                appendLine("URL: ${item.source.url}")
                appendLine(body)
                appendLine()
            }
        }
    }

    private fun parseFetchedPage(raw: String): FetchedPage? {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        if (!obj.optBoolean("ok", false)) return null
        val text = obj.optText("text")
        if (text.isEmpty()) return null
        return FetchedPage(
            title = obj.optText("title"),
            text = text,
            totalChars = obj.optInt("total_chars", text.length),
        )
    }

    /** 模型偶尔会省略参考文献；至少把已抓取来源附在报告末尾，保证链接可追溯。 */
    private fun withReferenceFallback(
        report: String,
        sources: List<ResearchSourceItem>,
    ): String {
        if (sources.isEmpty() || report.contains("参考文献")) return report
        return buildString {
            append(report.trimEnd())
            appendLine()
            appendLine()
            appendLine("## 参考文献")
            sources.forEach { source ->
                appendLine("- [${source.index}] ${source.title} - ${source.url}")
            }
        }.trimEnd()
    }

    private fun drainSteeringHints(): List<String> {
        if (steeringHints.isEmpty()) return emptyList()
        val copy = steeringHints.toList()
        steeringHints.clear()
        return copy
    }

    private fun publish(
        token: Int = runToken,
        transform: (DeepResearchUiState) -> DeepResearchUiState,
    ) {
        if (token != runToken) return
        _stateFlow.update { current ->
            val next = transform(current)
            val controller = runController
            when {
                // 取消一旦发生即为最终态，防止在途流水线把 COMPLETED/进度写回来。
                controller?.isCancelled == true -> next.copy(
                    phase = DeepResearchPhase.CANCELLED,
                    statusMessage = "已取消深度研究",
                )
                // 暂停检查点可能落在一次网络请求之后，期间流水线仍会更新进度；
                // 对外状态必须保持 PAUSED，直到用户显式 resume。
                controller?.isPaused == true && next.phase in activePhases -> next.copy(
                    phase = DeepResearchPhase.PAUSED,
                    statusMessage = "已暂停，可输入纠偏指令后继续",
                )
                else -> next
            }
        }
    }

    private fun DeepResearchUiState.logged(message: String): List<String> =
        (logs + message).takeLast(MAX_LOG_LINES)

    /**
     * 读取本地保存的研究报告，按时间倒序返回最近 [MAX_STORED_REPORTS] 份。
     */
    @Synchronized
    fun loadReports(context: Context): List<ResearchReportRecord> {
        val raw = prefs(context).getString(KEY_REPORTS, null)
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            json.decodeFromString<List<ResearchReportRecord>>(raw)
                .distinctBy { it.id }
                .sortedByDescending { it.createdAt }
                .take(MAX_STORED_REPORTS)
        }.getOrDefault(emptyList())
    }

    /**
     * 删除指定报告；不存在时保持原样。
     */
    @Synchronized
    fun deleteReport(context: Context, id: String) {
        val remaining = loadReports(context).filterNot { it.id == id }
        writeReports(context, remaining)
    }

    /**
     * 保存一份报告并只保留最近 [MAX_STORED_REPORTS] 份。
     */
    @Synchronized
    fun saveReport(context: Context, record: ResearchReportRecord) {
        val next = (listOf(record) + loadReports(context).filterNot { it.id == record.id })
            .sortedByDescending { it.createdAt }
            .take(MAX_STORED_REPORTS)
        writeReports(context, next)
    }

    private fun writeReports(context: Context, reports: List<ResearchReportRecord>) {
        val encoded = runCatching { json.encodeToString(reports) }.getOrNull() ?: return
        prefs(context).edit().putString(KEY_REPORTS, encoded).apply()
    }

    private fun prefs(context: Context) = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private object NoopToolExecutor : AgentModelClient.ToolExecutor {
        override fun execute(toolCall: AgentModelClient.ToolCall): AgentModelClient.ToolResult =
            AgentModelClient.ToolResult("{}")
    }
}
