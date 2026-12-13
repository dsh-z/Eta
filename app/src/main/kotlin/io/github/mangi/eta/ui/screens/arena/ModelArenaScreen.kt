package io.github.mangi.eta.ui.screens.arena

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.memory.AgentMemoryContext
import io.github.mangi.eta.agent.model.provider.AgentModelClient
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.agent.runtime.ipc.AgentEvent
import io.github.mangi.eta.agent.tool.AgentToolCapabilities
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.repository.ArenaAnswerRecord
import io.github.mangi.eta.data.repository.ArenaHistoryRepository
import io.github.mangi.eta.data.repository.ArenaModelRankRow
import io.github.mangi.eta.data.repository.ArenaRoundRecord
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.data.repository.TokenUsageAnalyticsRepository
import io.github.mangi.eta.ui.components.ChoiceChip
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.StatusSuccess
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.markdown.MarkdownTone
import io.github.mangi.eta.ui.markdown.StaticMarkdown
import io.github.mangi.eta.ui.model.TokenUsageUi
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.icon.symbol.Copy
import top.yukonga.miuix.kmp.icon.symbol.ExpandList
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal enum class ArenaSlotStatus {
    IDLE,
    RUNNING,
    COMPLETED,
    FAILED,
    CANCELLED,
}

internal data class ArenaCandidateModel(
    val provider: ProviderSetting,
    val model: Model,
) {
    val key: String get() = model.id
    val chipLabel: String get() = "${provider.name} · ${model.displayName}"
}

internal data class ArenaSlotState(
    val candidate: ArenaCandidateModel,
    val status: ArenaSlotStatus = ArenaSlotStatus.IDLE,
    val reasoning: String = "",
    val content: String = "",
    val errorMessage: String? = null,
    val usage: TokenUsageUi? = null,
    val elapsedMs: Long? = null,
    val ttftMs: Long? = null,
    val estimatedUsd: Double? = null,
    val hasPricing: Boolean = false,
    val isFreeChannel: Boolean = false,
)

internal val ArenaSlotStatus.isTerminal: Boolean
    get() = this == ArenaSlotStatus.COMPLETED ||
        this == ArenaSlotStatus.FAILED ||
        this == ArenaSlotStatus.CANCELLED

internal fun arenaBlindLabel(index: Int): String = "候选模型 ${('A'.code + index).toChar()}"

internal fun buildArenaContinuationText(prompt: String, answer: String, modelId: String): String =
    "【接续对话】\n原提问：$prompt\n\n模型（$modelId）的完整回答：\n$answer\n\n请基于以上内容继续对话。"

internal object ModelArenaSelectionPolicy {
    const val MAX_SELECTED = 4

    fun filterCandidates(providers: List<ProviderSetting>): List<ArenaCandidateModel> {
        val configured = providers
            .filter { provider ->
                provider.isEnabled && (
                    provider.apiKey.isNotBlank() ||
                        provider.authMode != ProviderAuthModes.API_KEY ||
                        provider.customHeaders.isNotEmpty()
                    )
            }
            .flatMap { provider ->
                provider.models.filter { it.isEnabled }.map { model ->
                    ArenaCandidateModel(provider = provider, model = model)
                }
            }
        if (configured.isNotEmpty()) return configured
        return providers
            .filter { it.isEnabled }
            .flatMap { provider ->
                provider.models.filter { it.isEnabled }.map { model ->
                    ArenaCandidateModel(provider = provider, model = model)
                }
            }
    }

    fun defaultSelectedKeys(
        candidates: List<ArenaCandidateModel>,
        preferredModelId: String?,
        limit: Int = 2,
    ): List<String> {
        if (candidates.isEmpty()) return emptyList()
        val picked = linkedSetOf<String>()
        if (preferredModelId != null) {
            candidates.firstOrNull { it.key == preferredModelId }?.let { picked.add(it.key) }
        }
        candidates.forEach { candidate ->
            if (picked.size < limit) picked.add(candidate.key)
        }
        return picked.toList()
    }

    fun toggleSelection(current: List<String>, targetKey: String): List<String> = when {
        targetKey in current -> if (current.size > 1) current - targetKey else current
        current.size >= MAX_SELECTED -> current.drop(1) + targetKey
        else -> current + targetKey
    }
}

private val THINK_BLOCK_REGEX = Regex("(?is)<think(?::[a-zA-Z0-9_-]+)?>(.*?)</think(?::[a-zA-Z0-9_-]+)?>")
private val STRAY_THINK_TAG_REGEX = Regex("(?i)</?think(?::[a-zA-Z0-9_-]+)?>")
private val DSML_BLOCK_REGEX = Regex("(?s)<[|｜]DSML[|｜]calls>.*?</[|｜]DSML[|｜]calls>")
private val STRAY_DSML_TAG_REGEX = Regex("<[|｜]/?DSML[|｜][^>]*>")

internal fun sanitizeArenaReply(reasoning: String, content: String): Pair<String, String> {
    var extractedReasoning = reasoning
    var cleanedContent = content
    val thinkMatches = THINK_BLOCK_REGEX.findAll(cleanedContent).toList()
    if (thinkMatches.isNotEmpty()) {
        if (extractedReasoning.isBlank()) {
            extractedReasoning = thinkMatches.joinToString("\n") { it.groupValues[1].trim() }.trim()
        }
        cleanedContent = THINK_BLOCK_REGEX.replace(cleanedContent, "")
    }
    cleanedContent = STRAY_THINK_TAG_REGEX.replace(cleanedContent, "")
    cleanedContent = DSML_BLOCK_REGEX.replace(cleanedContent, "")
    cleanedContent = STRAY_DSML_TAG_REGEX.replace(cleanedContent, "")
    cleanedContent = cleanedContent.trimStart('\r', '\n')
    return extractedReasoning to cleanedContent
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ModelArenaScreen(
    preferredModelId: String?,
    onBack: () -> Unit,
    onAdoptReply: (modelLocalId: String, modelDisplayName: String, prompt: String, reasoning: String, answer: String, usage: TokenUsageUi?) -> Unit,
    onContinueInConversation: ((prompt: String, answer: String, modelId: String) -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    @Suppress("DEPRECATION")
    val screenClipboard = LocalClipboardManager.current
    var candidates by remember { mutableStateOf<List<ArenaCandidateModel>>(emptyList()) }
    var selectedKeys by remember { mutableStateOf<List<String>>(emptyList()) }
    var selectorExpanded by remember { mutableStateOf(true) }
    var thinkingEnabled by remember { mutableStateOf(true) }
    var blindModeEnabled by remember { mutableStateOf(false) }
    var blindRevealed by remember { mutableStateOf(false) }
    var winningKey by remember { mutableStateOf<String?>(null) }
    var continueStatus by remember { mutableStateOf<String?>(null) }
    var activePrompt by remember { mutableStateOf("") }
    var currentRoundId by remember { mutableStateOf<String?>(null) }
    var savedRoundIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showHistory by remember { mutableStateOf(false) }
    var showLeaderboard by remember { mutableStateOf(false) }
    var historyRounds by remember { mutableStateOf<List<ArenaRoundRecord>>(emptyList()) }
    var leaderboardRows by remember { mutableStateOf<List<ArenaModelRankRow>>(emptyList()) }
    var historyDetailRound by remember { mutableStateOf<ArenaRoundRecord?>(null) }
    val promptState = remember { TextFieldState("") }

    val slotsByKey = remember { mutableStateMapOf<String, ArenaSlotState>() }
    val activeJobs = remember { mutableListOf<Job>() }
    val activeControllers = remember { mutableListOf<AgentRunController>() }

    fun cancelAllRuns() {
        activeControllers.forEach { it.cancel() }
        activeControllers.clear()
        activeJobs.forEach { it.cancel() }
        activeJobs.clear()
    }

    DisposableEffect(Unit) {
        onDispose { cancelAllRuns() }
    }

    LaunchedEffect(Unit) {
        ProviderRepository.ensureBuiltInsMerged()
        val loaded = ModelArenaSelectionPolicy.filterCandidates(ProviderRepository.allProviders())
        candidates = loaded
        val defaults = ModelArenaSelectionPolicy.defaultSelectedKeys(loaded, preferredModelId)
        selectedKeys = defaults
        defaults.forEach { key ->
            val candidate = loaded.firstOrNull { it.key == key } ?: return@forEach
            slotsByKey[key] = ArenaSlotState(candidate = candidate)
        }
    }

    val activeCandidates = remember(candidates, selectedKeys) {
        selectedKeys.mapNotNull { key -> candidates.firstOrNull { it.key == key } }
    }
    val anyRunning = activeCandidates.any { slotsByKey[it.key]?.status == ArenaSlotStatus.RUNNING }

    // 本轮所有选中模型都进入终态后自动落库一次，避免重复保存同一轮。
    LaunchedEffect(anyRunning, currentRoundId, activePrompt) {
        val roundId = currentRoundId ?: return@LaunchedEffect
        if (anyRunning || activePrompt.isBlank() || roundId in savedRoundIds) return@LaunchedEffect
        val slots = activeCandidates.mapNotNull { slotsByKey[it.key] }
        if (slots.isEmpty() || slots.any { !it.status.isTerminal }) return@LaunchedEffect
        val winnerLocalKey = winningKey
        val winnerApiModelId = winnerLocalKey?.let { key ->
            candidates.firstOrNull { it.key == key }?.model?.modelId
        }
        val record = ArenaRoundRecord(
            id = roundId,
            prompt = activePrompt,
            createdAt = System.currentTimeMillis(),
            thinkingEnabled = thinkingEnabled,
            blindMode = blindModeEnabled,
            winnerLocalModelId = winnerLocalKey,
            winnerApiModelId = winnerApiModelId,
            answers = slots.map { slot ->
                val usage = slot.usage
                ArenaAnswerRecord(
                    localModelId = slot.candidate.model.id,
                    apiModelId = slot.candidate.model.modelId,
                    displayName = slot.candidate.model.displayName,
                    providerName = slot.candidate.provider.name,
                    status = slot.status.name,
                    reasoning = slot.reasoning,
                    content = slot.content,
                    elapsedMs = slot.elapsedMs ?: 0L,
                    ttftMs = slot.ttftMs,
                    tokensPerSecond = arenaTokensPerSecond(usage),
                    inputTokens = usage?.inputTokens?.toLong() ?: 0L,
                    outputTokens = usage?.outputTokens?.toLong() ?: 0L,
                    cachedTokens = usage?.cachedTokens?.toLong() ?: 0L,
                    cacheWriteTokens = usage?.cacheWriteTokens?.toLong() ?: 0L,
                    estimatedUsd = slot.estimatedUsd,
                    hasPricing = slot.hasPricing,
                    isFreeChannel = slot.isFreeChannel,
                )
            },
        )
        if (runCatching { ArenaHistoryRepository.saveRound(context, record) }.isSuccess) {
            savedRoundIds = savedRoundIds + roundId
        }
    }

    LaunchedEffect(showHistory) {
        if (!showHistory) return@LaunchedEffect
        historyRounds = runCatching {
            ArenaHistoryRepository.loadRecentRounds(context, ArenaHistoryRepository.MAX_STORED_ROUNDS)
        }.getOrDefault(emptyList())
    }

    LaunchedEffect(showLeaderboard) {
        if (!showLeaderboard) return@LaunchedEffect
        leaderboardRows = runCatching {
            ArenaHistoryRepository.loadLeaderboard(context)
        }.getOrDefault(emptyList())
    }

    fun startArenaComparison() {
        val prompt = promptState.text.toString().trim()
        if (prompt.isEmpty() || activeCandidates.isEmpty()) return
        cancelAllRuns()
        activePrompt = prompt
        currentRoundId = UUID.randomUUID().toString()
        blindRevealed = false
        winningKey = null
        continueStatus = null
        selectorExpanded = false

        val snapshotCandidates = activeCandidates
        snapshotCandidates.forEach { candidate ->
            slotsByKey[candidate.key] = ArenaSlotState(
                candidate = candidate,
                status = ArenaSlotStatus.RUNNING,
            )
            val controller = AgentRunController()
            activeControllers.add(controller)
            val job = scope.launch(Dispatchers.IO) {
                val startedAt = System.currentTimeMillis()
                var firstTokenAt: Long? = null
                val reasoningBuilder = StringBuilder()
                val contentBuilder = StringBuilder()
                var latestUsage: TokenUsageUi? = null
                try {
                    val baseConfig = RuntimeConfigRepository.buildRuntimeConfig(
                        provider = candidate.provider,
                        model = candidate.model,
                    )
                    val effort = if (!thinkingEnabled || baseConfig.reasoningCapabilities == null) {
                        if (baseConfig.reasoningCapabilities?.mandatory == true) {
                            baseConfig.effectiveReasoningEffort
                        } else {
                            ReasoningEffort.OFF
                        }
                    } else {
                        baseConfig.reasoningCapabilities.defaultEffort
                            ?: baseConfig.reasoningCapabilities.supportedEfforts.firstOrNull()
                            ?: ReasoningEffort.MEDIUM
                    }
                    val runConfig = baseConfig.copy(
                        terminalTools = false,
                        browserTools = false,
                        deviceDirectTools = false,
                        deviceSensitiveReadTools = false,
                        deviceSensitiveActionTools = false,
                        subagentTools = false,
                        autoCompactionEnabled = false,
                        hostedWebSearchEnabled = false,
                        thinkingEnabled = effort.enablesReasoning,
                        reasoningEffort = effort,
                    )
                    val response = AgentModelClient.complete(
                        config = runConfig,
                        prompt = prompt,
                        toolExecutor = AgentModelClient.ToolExecutor { AgentModelClient.ToolResult("") },
                        runController = controller,
                        memoryContext = AgentMemoryContext.DISABLED,
                        pureChatOnly = true,
                        additionalTools = JSONArray(),
                        capabilitiesProvider = { AgentToolCapabilities(rootAvailable = false) },
                        toolFilter = { JSONArray() },
                        onEvent = { event ->
                            when (event) {
                                is AgentEvent.AssistantBlockDelta -> {
                                    if (firstTokenAt == null && event.delta.isNotEmpty()) {
                                        firstTokenAt = System.currentTimeMillis()
                                    }
                                    when (event.kind) {
                                        AgentEvent.AssistantBlockKind.THINKING -> reasoningBuilder.append(event.delta)
                                        AgentEvent.AssistantBlockKind.TEXT -> contentBuilder.append(event.delta)
                                        AgentEvent.AssistantBlockKind.TOOL_CALL -> Unit
                                    }
                                    val (snapshotReasoning, snapshotContent) = sanitizeArenaReply(
                                        reasoning = reasoningBuilder.toString(),
                                        content = contentBuilder.toString(),
                                    )
                                    val ttft = firstTokenAt?.let { it - startedAt }
                                    scope.launch(Dispatchers.Main.immediate) {
                                        val prev = slotsByKey[candidate.key] ?: return@launch
                                        if (prev.status == ArenaSlotStatus.RUNNING) {
                                            slotsByKey[candidate.key] = prev.copy(
                                                reasoning = snapshotReasoning,
                                                content = snapshotContent,
                                                ttftMs = ttft,
                                            )
                                        }
                                    }
                                }
                                is AgentEvent.UsageReceived -> {
                                    val u = event.usage
                                    latestUsage = TokenUsageUi(
                                        contextTokens = u.contextTokens,
                                        inputTokens = u.inputTokens,
                                        outputTokens = u.outputTokens,
                                        reasoningTokens = u.reasoningTokens,
                                        cachedTokens = u.cachedTokens,
                                        cacheWriteTokens = u.cacheWriteTokens,
                                        stepCount = 1,
                                        llmMs = u.llmMs ?: (System.currentTimeMillis() - startedAt),
                                        ttftMs = u.ttftMs ?: firstTokenAt?.let { it - startedAt },
                                        ttftSteps = 1,
                                        decodeMs = u.decodeMs,
                                        decodeTokens = u.decodeTokens ?: u.outputTokens,
                                    )
                                }
                                else -> Unit
                            }
                        },
                    )
                    val elapsed = System.currentTimeMillis() - startedAt
                    val (finalReasoning, finalText) = sanitizeArenaReply(
                        reasoning = response.reasoningContent.ifBlank { reasoningBuilder.toString() },
                        content = response.content.ifBlank { contentBuilder.toString() },
                    )
                    val finalUsage = latestUsage ?: TokenUsageUi(
                        llmMs = elapsed,
                        ttftMs = firstTokenAt?.let { it - startedAt },
                        stepCount = 1,
                    )
                    val costEstimate = runCatching {
                        TokenUsageAnalyticsRepository.estimateSingleModelCost(
                            context = context,
                            apiModelId = candidate.model.modelId,
                            inputTokens = finalUsage.inputTokens?.toLong() ?: 0L,
                            outputTokens = finalUsage.outputTokens?.toLong() ?: 0L,
                            cachedTokens = finalUsage.cachedTokens?.toLong() ?: 0L,
                            cacheWriteTokens = finalUsage.cacheWriteTokens?.toLong() ?: 0L,
                        )
                    }.getOrNull()
                    scope.launch(Dispatchers.Main.immediate) {
                        val prev = slotsByKey[candidate.key] ?: return@launch
                        slotsByKey[candidate.key] = prev.copy(
                            status = ArenaSlotStatus.COMPLETED,
                            reasoning = finalReasoning,
                            content = finalText,
                            usage = finalUsage,
                            elapsedMs = elapsed,
                            ttftMs = firstTokenAt?.let { it - startedAt },
                            estimatedUsd = costEstimate?.estimatedUsd,
                            hasPricing = costEstimate?.hasPricing == true,
                            isFreeChannel = costEstimate?.isFreeChannel == true,
                        )
                    }
                } catch (_: CancellationException) {
                    scope.launch(Dispatchers.Main.immediate) {
                        val prev = slotsByKey[candidate.key] ?: return@launch
                        slotsByKey[candidate.key] = prev.copy(
                            status = ArenaSlotStatus.CANCELLED,
                            elapsedMs = System.currentTimeMillis() - startedAt,
                        )
                    }
                } catch (failure: Throwable) {
                    val elapsed = System.currentTimeMillis() - startedAt
                    scope.launch(Dispatchers.Main.immediate) {
                        val prev = slotsByKey[candidate.key] ?: return@launch
                        slotsByKey[candidate.key] = prev.copy(
                            status = ArenaSlotStatus.FAILED,
                            errorMessage = failure.message ?: failure.javaClass.simpleName,
                            elapsedMs = elapsed,
                        )
                    }
                }
            }
            activeJobs.add(job)
        }
    }

    fun rerunHistoryRound(round: ArenaRoundRecord) {
        promptState.setTextAndPlaceCursorAtEnd(round.prompt)
        showHistory = false
        historyDetailRound = null
        winningKey = null
        startArenaComparison()
    }

    ScaffoldPage(
        title = stringResource(R.string.arena_title),
        onBack = onBack,
        actions = {
            Row(
                modifier = Modifier.padding(end = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ArenaTopActionPill(
                    text = "历史",
                    active = showHistory,
                    onClick = { showHistory = true },
                )
                ArenaTopActionPill(
                    text = "排行",
                    active = showLeaderboard,
                    onClick = { showLeaderboard = true },
                )
            }
        },
        overlay = {
            ArenaHistoryDialog(
                show = showHistory,
                rounds = historyRounds,
                onDismiss = { showHistory = false },
                onOpen = { round ->
                    showHistory = false
                    historyDetailRound = round
                },
                onRerun = { round -> rerunHistoryRound(round) },
                onDelete = { round ->
                    scope.launch {
                        runCatching { ArenaHistoryRepository.deleteRound(context, round.id) }
                        historyRounds = historyRounds.filterNot { it.id == round.id }
                    }
                },
                onClear = {
                    scope.launch {
                        runCatching { ArenaHistoryRepository.clearHistory(context) }
                        historyRounds = emptyList()
                        historyDetailRound = null
                    }
                },
            )
            ArenaHistoryDetailDialog(
                round = historyDetailRound,
                onDismiss = { historyDetailRound = null },
                onRerun = { round -> rerunHistoryRound(round) },
            )
            ArenaLeaderboardDialog(
                show = showLeaderboard,
                rows = leaderboardRows,
                onDismiss = { showLeaderboard = false },
            )
        },
    ) {
        item(key = "arena_selector") {
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(top = 6.dp, bottom = 10.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !anyRunning, role = Role.Button) {
                                selectorExpanded = !selectorExpanded
                            },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.arena_models_header, activeCandidates.size),
                                style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold),
                                color = MiuixTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = activeCandidates.joinToString(" · ") { it.model.displayName }
                                    .ifBlank { stringResource(R.string.arena_no_models) },
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(
                            painter = rememberSymbolPainter(MiuixIcons.Symbol.ExpandList),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }

                    if (selectorExpanded && candidates.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            candidates.forEach { candidate ->
                                val selected = candidate.key in selectedKeys
                                ChoiceChip(
                                    text = candidate.chipLabel,
                                    selected = selected,
                                    enabled = !anyRunning,
                                    onClick = {
                                        selectedKeys = ModelArenaSelectionPolicy.toggleSelection(
                                            current = selectedKeys,
                                            targetKey = candidate.key,
                                        )
                                        if (candidate.key !in slotsByKey) {
                                            slotsByKey[candidate.key] = ArenaSlotState(candidate = candidate)
                                        }
                                    },
                                )
                            }
                        }
                    }

                    Text(
                        text = stringResource(R.string.arena_prompt_hint),
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    TextField(
                        state = promptState,
                        lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 2, maxHeightInLines = 5),
                        enabled = !anyRunning,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ChoiceChip(
                            text = stringResource(R.string.arena_thinking_toggle),
                            selected = thinkingEnabled,
                            enabled = !anyRunning,
                            onClick = { thinkingEnabled = !thinkingEnabled },
                        )
                        ChoiceChip(
                            text = "盲测模式",
                            selected = blindModeEnabled,
                            enabled = !anyRunning,
                            onClick = { blindModeEnabled = !blindModeEnabled; blindRevealed = false; winningKey = null },
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (anyRunning) {
                                TextButton(
                                    text = stringResource(R.string.action_stop),
                                    onClick = { cancelAllRuns() },
                                    minHeight = 36.dp,
                                    insideMargin = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                                )
                            } else {
                                TextButton(
                                    text = stringResource(R.string.arena_run_action),
                                    enabled = activeCandidates.isNotEmpty() && promptState.text.isNotBlank(),
                                    colors = ButtonDefaults.textButtonColorsPrimary(),
                                    onClick = { startArenaComparison() },
                                    minHeight = 36.dp,
                                    insideMargin = PaddingValues(horizontal = 18.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        if (activePrompt.isNotBlank() && activeCandidates.isNotEmpty()) {
            item(key = "arena_pager") {
                val pagerState = rememberPagerState(pageCount = { activeCandidates.size })
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .imePadding()
                        .padding(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (blindModeEnabled && !blindRevealed) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(
                                text = "立即揭晓",
                                enabled = activeCandidates.any { slotsByKey[it.key]?.status == ArenaSlotStatus.COMPLETED },
                                onClick = { blindRevealed = true },
                                minHeight = 32.dp,
                                insideMargin = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            )
                        }
                    }
                    continueStatus?.let { status ->
                        Text(status, modifier = Modifier.padding(horizontal = 12.dp), color = StatusSuccess)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        activeCandidates.forEachIndexed { index, candidate ->
                            val slot = slotsByKey[candidate.key] ?: ArenaSlotState(candidate = candidate)
                            val focused = pagerState.currentPage == index
                            val badgeColor = when (slot.status) {
                                ArenaSlotStatus.RUNNING -> MiuixTheme.colorScheme.primary
                                ArenaSlotStatus.COMPLETED -> StatusSuccess
                                ArenaSlotStatus.FAILED -> StatusError
                                ArenaSlotStatus.CANCELLED,
                                ArenaSlotStatus.IDLE,
                                -> MiuixTheme.colorScheme.onSurfaceVariantSummary
                            }
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(
                                        if (focused) MiuixTheme.colorScheme.primary.copy(alpha = 0.16f)
                                        else MiuixTheme.colorScheme.surfaceContainer,
                                    )
                                    .clickable(role = Role.Tab) {
                                        scope.launch { pagerState.animateScrollToPage(index) }
                                    }
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (slot.status == ArenaSlotStatus.RUNNING) {
                                    InfiniteProgressIndicator(size = 12.dp)
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(badgeColor),
                                    )
                                }
                                Text(
                                    text = if (blindModeEnabled && !blindRevealed) arenaBlindLabel(index) else candidate.model.displayName,
                                    style = MiuixTheme.textStyles.footnote1.copy(
                                        fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
                                    ),
                                    color = if (focused) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                )
                            }
                        }
                    }

                    HorizontalPager(
                        state = pagerState,
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        pageSpacing = 10.dp,
                        verticalAlignment = Alignment.Top,
                        modifier = Modifier.fillMaxWidth(),
                    ) { pageIndex ->
                        val candidate = activeCandidates[pageIndex]
                        val slot = slotsByKey[candidate.key] ?: ArenaSlotState(candidate = candidate)
                        ArenaResultCard(
                            slot = slot,
                            displayName = if (blindModeEnabled && !blindRevealed) arenaBlindLabel(pageIndex) else candidate.model.displayName,
                            providerName = if (blindModeEnabled && !blindRevealed) "候选提供商" else candidate.provider.name,
                            showWinner = winningKey == candidate.key,
                            onAdopt = {
                                onAdoptReply(
                                    candidate.model.id,
                                    candidate.model.displayName,
                                    activePrompt,
                                    slot.reasoning,
                                    slot.content,
                                    slot.usage,
                                )
                            },
                            onVote = {
                                winningKey = candidate.key
                                blindRevealed = true
                                val roundId = currentRoundId
                                if (roundId != null) {
                                    scope.launch {
                                        runCatching {
                                            ArenaHistoryRepository.updateRoundWinner(
                                                context = context,
                                                roundId = roundId,
                                                winnerLocalModelId = candidate.model.id,
                                                winnerApiModelId = candidate.model.modelId,
                                            )
                                        }
                                    }
                                }
                            },
                            onContinue = {
                                winningKey = null
                                blindRevealed = false
                                continueStatus = null
                                val callback = onContinueInConversation
                                if (callback != null) callback(activePrompt, slot.content, candidate.model.id)
                                else {
                                    @Suppress("DEPRECATION")
                                    screenClipboard.setText(AnnotatedString(buildArenaContinuationText(activePrompt, slot.content, candidate.model.id)))
                                    continueStatus = "已复制接续内容，可粘贴到新对话继续"
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ArenaResultCard(
    slot: ArenaSlotState,
    displayName: String,
    providerName: String,
    showWinner: Boolean,
    onAdopt: () -> Unit,
    onVote: () -> Unit,
    onContinue: () -> Unit,
) {
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    var copied by remember(slot.candidate.key) { mutableStateOf(false) }
    var showReasoning by remember(slot.candidate.key) { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1_400)
            copied = false
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (showWinner) {
                Text(
                    text = "本轮胜出",
                    color = StatusSuccess,
                    style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.SemiBold),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = displayName,
                        style = MiuixTheme.textStyles.title4,
                        color = MiuixTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = providerName,
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                val metrics = buildArenaMetricsText(slot)
                if (metrics.isNotEmpty()) {
                    Text(
                        text = metrics,
                        style = MiuixTheme.textStyles.footnote2.copy(fontFeatureSettings = "tnum"),
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }

            if (slot.reasoning.isNotBlank()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MiuixTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f))
                        .clickable { showReasoning = !showReasoning }
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = if (showReasoning) {
                            stringResource(R.string.arena_reasoning_collapse)
                        } else {
                            stringResource(R.string.arena_reasoning_expand, slot.reasoning.length)
                        },
                        style = MiuixTheme.textStyles.footnote2.copy(fontWeight = FontWeight.SemiBold),
                        color = MiuixTheme.colorScheme.primary,
                    )
                    if (showReasoning) {
                        Text(
                            text = slot.reasoning,
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }

            when {
                slot.status == ArenaSlotStatus.RUNNING && slot.content.isBlank() -> {
                    Row(
                        modifier = Modifier.padding(vertical = 18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        InfiniteProgressIndicator(size = 18.dp)
                        Text(
                            text = if (slot.reasoning.isNotBlank()) {
                                stringResource(R.string.arena_status_thinking)
                            } else {
                                stringResource(R.string.arena_status_waiting)
                            },
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
                slot.status == ArenaSlotStatus.FAILED && slot.content.isBlank() -> {
                    Text(
                        text = slot.errorMessage ?: stringResource(R.string.arena_status_failed),
                        style = MiuixTheme.textStyles.body2,
                        color = StatusError,
                    )
                }
                else -> {
                    if (slot.content.isNotBlank()) {
                        SelectionContainer {
                            StaticMarkdown(
                                content = slot.content,
                                tone = MarkdownTone.Answer,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 120.dp),
                            )
                        }
                    }
                    if (!slot.errorMessage.isNullOrBlank()) {
                        Text(
                            text = slot.errorMessage,
                            style = MiuixTheme.textStyles.footnote1,
                            color = StatusError,
                        )
                    }
                }
            }

            if (slot.content.isNotBlank() && slot.status != ArenaSlotStatus.RUNNING) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    @OptIn(ExperimentalLayoutApi::class)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TextButton(
                            text = stringResource(if (copied) R.string.copy_copied else R.string.ui_copy_4edd1d),
                            onClick = {
                                @Suppress("DEPRECATION")
                                clipboard.setText(AnnotatedString(slot.content))
                                copied = true
                            },
                            minHeight = 36.dp,
                            insideMargin = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        )
                        if (slot.status == ArenaSlotStatus.COMPLETED) {
                            TextButton(
                                text = if (showWinner) "已设为胜出" else "设为胜出",
                                onClick = onVote,
                                minHeight = 36.dp,
                                insideMargin = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            )
                            TextButton(
                                text = "复制接续文本",
                                onClick = onContinue,
                                minHeight = 36.dp,
                                insideMargin = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            )
                        }
                    }
                    TextButton(
                        text = stringResource(R.string.arena_adopt_action),
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        onClick = onAdopt,
                        modifier = Modifier.fillMaxWidth(),
                        minHeight = 40.dp,
                        insideMargin = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

private fun buildArenaMetricsText(slot: ArenaSlotState): String = buildList {
    slot.elapsedMs?.let { ms ->
        add(String.format(Locale.US, "%.1fs", ms / 1000.0))
    }
    slot.ttftMs?.let { ms ->
        add(String.format(Locale.US, "首字 %dms", ms))
    }
    arenaTokensPerSecond(slot.usage)?.let { tps ->
        add(String.format(Locale.US, "%.0f tok/s", tps))
    }
    when {
        slot.isFreeChannel -> add("免费")
        slot.estimatedUsd != null && slot.hasPricing -> {
            val usd = slot.estimatedUsd
            if (usd != null) add(String.format(Locale.US, "$%.4f", usd))
        }
        slot.status == ArenaSlotStatus.COMPLETED -> add("未定价")
        else -> Unit
    }
}.joinToString(" · ")

private fun arenaTokensPerSecond(usage: TokenUsageUi?): Double? {
    val decodeMs = usage?.decodeMs ?: return null
    val decodeTokens = usage?.decodeTokens ?: usage?.outputTokens ?: return null
    if (decodeMs <= 0L || decodeTokens <= 0) return null
    return decodeTokens.toDouble() / (decodeMs.toDouble() / 1000.0)
}

@Composable
private fun ArenaTopActionPill(
    text: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    Text(
        text = text,
        style = MiuixTheme.textStyles.footnote1.copy(fontWeight = FontWeight.Medium),
        color = if (active) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(
                if (active) MiuixTheme.colorScheme.primary.copy(alpha = 0.14f)
                else MiuixTheme.colorScheme.surfaceContainer,
            )
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

@Composable
private fun ArenaHistoryDialog(
    show: Boolean,
    rounds: List<ArenaRoundRecord>,
    onDismiss: () -> Unit,
    onOpen: (ArenaRoundRecord) -> Unit,
    onRerun: (ArenaRoundRecord) -> Unit,
    onDelete: (ArenaRoundRecord) -> Unit,
    onClear: () -> Unit,
) {
    GlassDialog(
        show = show,
        backdrop = currentGlassOverlayBackdrop(),
        title = "对比历史",
        summary = if (rounds.isEmpty()) {
            "暂无历史记录，完成一轮对比后会自动保存"
        } else {
            "共 ${rounds.size} 轮 · 自动保留最近 ${ArenaHistoryRepository.MAX_STORED_ROUNDS} 轮"
        },
        onDismissRequest = onDismiss,
    ) {
        if (rounds.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 400.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                rounds.forEach { round ->
                    ArenaHistoryRow(
                        round = round,
                        onOpen = { onOpen(round) },
                        onRerun = { onRerun(round) },
                        onDelete = { onDelete(round) },
                    )
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (rounds.isNotEmpty()) {
                TextButton(
                    text = "清空历史",
                    colors = ButtonDefaults.textButtonColors(textColor = MiuixTheme.colorScheme.error),
                    onClick = onClear,
                    minHeight = 40.dp,
                    insideMargin = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                )
            }
            GlassDialogButton(
                onClick = onDismiss,
                role = GlassDialogButtonRole.Normal,
                modifier = Modifier.weight(1f),
            ) {
                Text(text = "关闭", style = MiuixTheme.textStyles.button)
            }
        }
    }
}

@Composable
private fun ArenaHistoryRow(
    round: ArenaRoundRecord,
    onOpen: () -> Unit,
    onRerun: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MiuixTheme.colorScheme.surfaceContainer)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            text = round.prompt,
            style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold),
            color = MiuixTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = "${formatArenaTimestamp(round.createdAt)} · ${round.answers.size} 个模型 · 胜出：${arenaWinnerLabel(round)}",
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(
                text = "重跑",
                onClick = onRerun,
                minHeight = 30.dp,
                insideMargin = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            )
            TextButton(
                text = "删除",
                colors = ButtonDefaults.textButtonColors(textColor = MiuixTheme.colorScheme.error),
                onClick = onDelete,
                minHeight = 30.dp,
                insideMargin = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun ArenaHistoryDetailDialog(
    round: ArenaRoundRecord?,
    onDismiss: () -> Unit,
    onRerun: (ArenaRoundRecord) -> Unit,
) {
    GlassDialog(
        show = round != null,
        backdrop = currentGlassOverlayBackdrop(),
        title = "对比详情",
        summary = round?.let { "问题：${it.prompt}" }.orEmpty(),
        onDismissRequest = onDismiss,
    ) {
        if (round != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                round.answers.forEach { answer ->
                    ArenaHistoryAnswerBlock(round = round, answer = answer)
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TextButton(
                    text = "重跑此问题",
                    colors = ButtonDefaults.textButtonColorsPrimary(),
                    onClick = { onRerun(round) },
                    minHeight = 40.dp,
                    insideMargin = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                )
                GlassDialogButton(
                    onClick = onDismiss,
                    role = GlassDialogButtonRole.Normal,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(text = "关闭", style = MiuixTheme.textStyles.button)
                }
            }
        }
    }
}

@Composable
private fun ArenaHistoryAnswerBlock(
    round: ArenaRoundRecord,
    answer: ArenaAnswerRecord,
) {
    val isWinner = round.winnerApiModelId?.equals(answer.apiModelId, ignoreCase = true) == true ||
        round.winnerLocalModelId == answer.localModelId
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MiuixTheme.colorScheme.surfaceContainer)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(
            text = buildString {
                append(answer.displayName)
                if (answer.providerName.isNotBlank()) append(" · ${answer.providerName}")
                if (isWinner) append(" · 胜出")
            },
            style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold),
            color = if (isWinner) StatusSuccess else MiuixTheme.colorScheme.onSurface,
        )
        Text(
            text = buildArenaAnswerMetrics(answer),
            style = MiuixTheme.textStyles.footnote2.copy(fontFeatureSettings = "tnum"),
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        val body = answer.content.ifBlank { answer.reasoning }
        Text(
            text = body.ifBlank { "（无内容）" },
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

@Composable
private fun ArenaLeaderboardDialog(
    show: Boolean,
    rows: List<ArenaModelRankRow>,
    onDismiss: () -> Unit,
) {
    GlassDialog(
        show = show,
        backdrop = currentGlassOverlayBackdrop(),
        title = "模型胜率排行",
        summary = if (rows.isEmpty()) {
            "暂无排行数据，先完成几轮对比吧"
        } else {
            "${rows.size} 个模型 · 基于最近 ${ArenaHistoryRepository.MAX_STORED_ROUNDS} 轮"
        },
        onDismissRequest = onDismiss,
    ) {
        if (rows.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                rows.forEachIndexed { index, row ->
                    ArenaLeaderboardRow(rank = index + 1, row = row)
                }
            }
        }
        GlassDialogButton(
            onClick = onDismiss,
            role = GlassDialogButtonRole.Primary,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 14.dp),
        ) {
            Text(text = "关闭", style = MiuixTheme.textStyles.button)
        }
    }
}

@Composable
private fun ArenaLeaderboardRow(rank: Int, row: ArenaModelRankRow) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MiuixTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "$rank",
            style = MiuixTheme.textStyles.title4.copy(fontWeight = FontWeight.SemiBold),
            color = if (rank <= 3) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.width(24.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = row.displayName,
                style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold),
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "胜率 ${formatArenaPercent(row.winRate)} · ${row.wins}/${row.rounds} 轮",
                style = MiuixTheme.textStyles.footnote1.copy(fontFeatureSettings = "tnum"),
                color = MiuixTheme.colorScheme.onSurface,
            )
            Text(
                text = "首字 ${formatArenaMillis(row.avgTtftMs)} · ${formatArenaTps(row.avgTokPerSec)}",
                style = MiuixTheme.textStyles.footnote2.copy(fontFeatureSettings = "tnum"),
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Text(
                text = "累计 ${String.format(Locale.US, "%,d", row.totalTokens)} tok · ${formatArenaUsd(row.totalCostUsd)}",
                style = MiuixTheme.textStyles.footnote2.copy(fontFeatureSettings = "tnum"),
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

private fun arenaWinnerLabel(round: ArenaRoundRecord): String {
    val winnerApi = round.winnerApiModelId?.takeIf { it.isNotBlank() }
    val winnerLocal = round.winnerLocalModelId?.takeIf { it.isNotBlank() }
    if (winnerApi == null && winnerLocal == null) return "未投票"
    val answer = round.answers.firstOrNull { answer ->
        (winnerApi != null && winnerApi.equals(answer.apiModelId, ignoreCase = true)) ||
            (winnerLocal != null && winnerLocal == answer.localModelId)
    }
    return answer?.displayName ?: winnerApi ?: winnerLocal ?: "未投票"
}

private fun buildArenaAnswerMetrics(answer: ArenaAnswerRecord): String = buildList {
    if (answer.elapsedMs > 0L) {
        add(String.format(Locale.US, "%.1fs", answer.elapsedMs / 1000.0))
    }
    answer.ttftMs?.let { add(String.format(Locale.US, "首字 %dms", it)) }
    answer.tokensPerSecond?.let { add(String.format(Locale.US, "%.0f tok/s", it)) }
    when {
        answer.isFreeChannel -> add("免费")
        answer.estimatedUsd != null && answer.hasPricing -> {
            val usd = answer.estimatedUsd
            if (usd != null) add(formatArenaUsd(usd))
        }
        answer.hasPricing -> add("已计价")
        else -> add("未定价")
    }
}.joinToString(" · ")

private fun formatArenaTimestamp(millis: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(millis))

private fun formatArenaPercent(rate: Double): String =
    String.format(Locale.US, "%.0f%%", rate * 100.0)

private fun formatArenaMillis(value: Double?): String =
    value?.let { String.format(Locale.US, "%.0fms", it) } ?: "—"

private fun formatArenaTps(value: Double?): String =
    value?.let { String.format(Locale.US, "%.1f tok/s", it) } ?: "—"

private fun formatArenaUsd(value: Double?): String =
    value?.let { String.format(Locale.US, "$%.4f", it) } ?: "—"


