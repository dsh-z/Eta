package io.github.mangi.eta.ui.components.pane

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.data.repository.ContextLineageNode
import io.github.mangi.eta.data.repository.ContextPinAndPruneRepository
import io.github.mangi.eta.data.repository.LocalRagRepository
import io.github.mangi.eta.ui.components.DshPalette
import io.github.mangi.eta.ui.components.DshThemeCustomizerDialog
import io.github.mangi.eta.ui.components.DshThemeEntryButton
import io.github.mangi.eta.ui.components.chat.LocalRagManagerDialog
import io.github.mangi.eta.ui.model.*
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Layers
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal const val AUTO_COMPACTION_TRIGGER_RATIO = 0.85f

internal data class ContextRunwayEstimate(
    val remainingTokensToAutoCompact: Long,
    val avgTokensPerTurn: Long,
    val estimatedRemainingTurns: Int?,
    val alreadyOverThreshold: Boolean,
)

internal data class ContextTurnSnapshot(
    val id: String, val turnNumber: Int, val isCompactionEvent: Boolean,
    val contextTokens: Int, val contextDeltaTokens: Int = 0, val outputTokens: Int,
    val cachedTokens: Int, val decodeTps: Double?, val stepCount: Int,
    val userPreview: String = "", val inPreview: String = "", val responsePreview: String = "",
    val userCharsDelta: Int = 0, val toolResultCharsDelta: Int = 0, val outputCharsDelta: Int = 0,
    val stepToolNames: List<String> = emptyList(), val turnCacheHitRatio: Float? = null,
)

internal data class ContextCompositionSlice(val key: String, val label: String, val tokens: Long, val ratio: Float)
internal data class ContextFileActivityItem(val path: String, val displayName: String, val actionLabel: String, val count: Int, val failedCount: Int)
internal data class ContextCommandExecutionItem(val id: String, val program: String, val commandText: String, val succeeded: Boolean, val summary: String)
internal data class ContextKeyEventItem(val id: String, val kind: String, val title: String, val detail: String, val turnNumber: Int, val isWarning: Boolean = false)

internal data class ContextInspectorSummary(
    val latestContextTokens: Int, val contextWindowTokens: Int?, val latestUncachedInput: Int,
    val latestCachedRead: Int, val latestCacheWrite: Int, val latestOutput: Int,
    val totalSessionTokens: Long, val averageDecodeTps: Double?, val averageTtftMs: Long?,
    val cacheHitRatio: Double? = null, val userChars: Int = 0, val assistantChars: Int = 0,
    val thinkingChars: Int = 0, val toolCallCount: Int = 0, val compactionCount: Int,
    val assistantTurnCount: Int, val turns: List<ContextTurnSnapshot>,
    val currentComposition8: List<ContextCompositionSlice> = emptyList(),
    val fileActivities: List<ContextFileActivityItem> = emptyList(),
    val commandExecutions: List<ContextCommandExecutionItem> = emptyList(),
    val keyEvents: List<ContextKeyEventItem> = emptyList(),
) {
    val windowUsageRatio: Float?
        get() = contextWindowTokens?.takeIf { it > 0 }?.let { (latestContextTokens.toFloat() / it).coerceIn(0f, 1f) }
}

internal object ContextInspectorAnalyzer {
    fun analyze(messages: List<AgentChatMessageUi>, contextWindowTokens: Int?): ContextInspectorSummary {
        var context=0; var uncached=0; var cached=0; var write=0; var output=0; var total=0L
        var inputAll=0L; var cachedAll=0L; var decodeMs=0L; var decodeTokens=0L; var ttft=0L; var ttftCount=0
        var user=0; var assistant=0; var thinking=0; var tools=0; var compactions=0; var turnsCount=0; var previous=0
        val turns=mutableListOf<ContextTurnSnapshot>()
        val fileCounts = linkedMapOf<String, Triple<String, Int, Int>>()
        val commands = mutableListOf<ContextCommandExecutionItem>()
        val events = mutableListOf<ContextKeyEventItem>()
        var pendingUser = ""; var pendingIn = ""; var pendingResponse = ""
        var turnUserChars = 0; var turnToolChars = 0; var turnOutChars = 0
        val turnToolNames = linkedSetOf<String>()
        var compositionChars = LongArray(8)
        fun preview(value: String): String = value.replace(Regex("\\s+"), " ").trim().take(48)
        fun pathFrom(summary: String): String = Regex("(?:[A-Za-z]:[\\\\/]|/|~/?)[^\\s,;]+|[^\\s,;]+\\.(?:md|txt|kt|kts|json|xml|yaml|yml|toml|png|jpg|csv)", RegexOption.IGNORE_CASE)
            .find(summary)?.value?.trim('`', '"', '\'', '(', ')') ?: summary.trim().takeIf { it.isNotBlank() } ?: "未标注文件"
        fun commandProgram(command: String): String = command.trim().split(Regex("\\s+"), limit = 2).firstOrNull().orEmpty().ifBlank { "命令" }
        fun isFileTool(name: String): Boolean = name.lowercase().let { it.contains("file") || it in setOf("read", "write", "edit", "delete", "list_dir", "list_directory") }
        fun fileAction(name: String): String = name.lowercase().let { when {
            it.contains("list") || it.contains("dir") -> "列目录"
            it.contains("edit") || it.contains("patch") -> "编辑"
            it.contains("write") || it.contains("create") || it.contains("delete") -> "写入"
            else -> "读取"
        } }
        messages.forEach { message ->
            when (message) {
                is UserMessageUi -> { user += message.content.length; turnUserChars += message.content.length; pendingUser = preview(message.content); compositionChars[2] += message.content.length }
                is ThinkingMessageUi -> { thinking += message.content.length; turnOutChars += message.content.length; pendingResponse = preview(message.content); compositionChars[6] += message.content.length }
                is ToolActivityMessageUi -> {
                    tools++; compositionChars[5] += (message.argumentsSummary.length + (message.command?.length ?: 0)).toLong()
                    val resLen = message.resultSummary?.length ?: 0
                    compositionChars[3] += resLen.toLong()
                    turnToolChars += resLen
                    if (message.toolName.isNotBlank()) turnToolNames += message.toolName
                    pendingIn = preview(message.resultSummary ?: message.argumentsSummary)
                    pendingResponse = preview(message.toolName)
                    val name = message.toolName.lowercase()
                    if (isFileTool(name)) {
                        val path = pathFrom(message.argumentsSummary)
                        val old = fileCounts[path]
                        fileCounts[path] = Triple(fileAction(name), (old?.second ?: 0) + 1, (old?.third ?: 0) + if (message.status == ToolActivityStatusUi.Failed) 1 else 0)
                    }
                    val command = message.command?.trim().orEmpty().ifBlank { if (name.contains("shell") || name.contains("command") || name == "exec") message.argumentsSummary.trim() else "" }
                    if (command.isNotBlank()) commands += ContextCommandExecutionItem(message.id, commandProgram(command), command.take(120), message.status != ToolActivityStatusUi.Failed, preview(message.resultSummary ?: message.status.name))
                    if (message.status == ToolActivityStatusUi.Failed) events += ContextKeyEventItem(message.id, "失败", "工具调用失败", "${message.toolName}：${preview(message.resultSummary ?: message.argumentsSummary)}", turnsCount, true)
                    if (name.startsWith("skills_read")) {
                        compositionChars[4] += message.argumentsSummary.length.toLong()
                        events += ContextKeyEventItem(message.id, "技能", "技能已加载", preview(message.argumentsSummary), turnsCount)
                    }
                }
                is AgentMessageUi -> {
                    assistant += message.content.length; turnOutChars += message.content.length; compositionChars[7] += message.content.length
                    pendingResponse = preview(message.content).ifBlank { pendingResponse }
                    val u=message.usage ?: return@forEach; turnsCount++
                    val i=(u.inputTokens ?: 0).coerceAtLeast(0); val c=(u.cachedTokens ?: 0).coerceAtLeast(0)
                    val w=(u.cacheWriteTokens ?: 0).coerceAtLeast(0); val o=(u.outputTokens ?: 0).coerceAtLeast(0)
                    val current=(u.contextTokens ?: 0).coerceAtLeast(i+c+w); val growth=if (previous>0) current-previous else current; val delta=if (previous>0) growth else 0
                    previous=current; context=current; uncached=i; cached=c; write=w; output=o
                    inputAll+=(i+c+w).toLong(); cachedAll+=c; total+=(i+c+w+o).toLong()
                    val ms=u.decodeMs ?: 0L; val dt=(u.decodeTokens ?: o).coerceAtLeast(0).toLong()
                    val tps=if(ms>0 && dt>0){decodeMs+=ms; decodeTokens+=dt; dt/(ms/1000.0)}else null
                    u.ttftMs?.takeIf { it>0 }?.let { ttft+=it; ttftCount++ }
                    val turnCacheRatio = (i + c + w).takeIf { it > 0 }?.let { c.toFloat() / it.toFloat() }
                    turns += ContextTurnSnapshot(
                        id = message.id, turnNumber = turnsCount, isCompactionEvent = false,
                        contextTokens = current, contextDeltaTokens = delta, outputTokens = o,
                        cachedTokens = c, decodeTps = tps, stepCount = (u.stepCount ?: 1).coerceAtLeast(1),
                        userPreview = pendingUser, inPreview = pendingIn, responsePreview = pendingResponse,
                        userCharsDelta = turnUserChars, toolResultCharsDelta = turnToolChars, outputCharsDelta = turnOutChars,
                        stepToolNames = turnToolNames.toList(), turnCacheHitRatio = turnCacheRatio,
                    )
                    if (growth >= 20_000) events += ContextKeyEventItem(message.id, "突增", "上下文突增", "本轮净增加 ${formatInspectorTokens(growth.toLong())} Token", turnsCount, true)
                    pendingUser = ""; pendingIn = ""; pendingResponse = ""
                    turnUserChars = 0; turnToolChars = 0; turnOutChars = 0; turnToolNames.clear()
                }
                is SystemNoticeMessageUi -> {
                    compositionChars[0] += (message.detail?.length ?: 0)
                    if(message.code==SystemNoticeCode.ContextCompaction && !message.running) {
                        compactions++; val current=message.contextTokens ?: context; val delta=if(previous>0) current-previous else 0
                        previous=current; turns += ContextTurnSnapshot(message.id,turnsCount,true,current,delta,0,0,null,0,pendingUser,"压缩完成", "上下文压缩")
                        events += ContextKeyEventItem(message.id, "压缩", "上下文压缩完成", message.detail ?: "上下文已重新整理", turnsCount)
                        turnUserChars = 0; turnToolChars = 0; turnOutChars = 0; turnToolNames.clear()
                    }
                }
                is ToolSummaryMessageUi -> { compositionChars[1] += message.tools.sumOf { it.length }.toLong(); pendingResponse = preview(message.tools.joinToString("、")) }
                else -> { compositionChars[3] += 1 }
            }
        }
        val labels = listOf("系统", "工具定义", "用户消息", "注入上下文", "技能注入", "工具调用", "模型思考", "模型回复")
        val baseline = longArrayOf(1, 1, 1, 1, 1, 1, 1, 1)
        val raw = LongArray(8) { (compositionChars[it] + baseline[it]) }
        val rawTotal = raw.sum().coerceAtLeast(1L)
        val scale = context.toLong().coerceAtLeast(1L).toDouble() / rawTotal
        val composition = labels.mapIndexed { index, label ->
            val tokens = (raw[index] * scale).roundToInt().toLong().coerceAtLeast(0L)
            ContextCompositionSlice(index.toString(), label, tokens, tokens.toFloat() / context.toFloat().coerceAtLeast(1f))
        }
        return ContextInspectorSummary(context,contextWindowTokens,uncached,cached,write,output,total,
            if(decodeMs>0 && decodeTokens>0) decodeTokens/(decodeMs/1000.0) else null,
            if(ttftCount>0) ttft/ttftCount else null, if(inputAll>0 && cachedAll>0) cachedAll.toDouble()/inputAll else null,
            user,assistant,thinking,tools,compactions,turnsCount,turns.asReversed(), composition,
            fileCounts.map { (path, value) -> ContextFileActivityItem(path, path.substringAfterLast('/').substringAfterLast('\\'), value.first, value.second, value.third) },
            commands, events)
    }
}

internal fun buildContextInspectorSummary(messages: List<AgentChatMessageUi>, contextWindowTokens: Int?): ContextInspectorSummary =
    ContextInspectorAnalyzer.analyze(messages, contextWindowTokens)

@Composable
internal fun ConversationContextInspectorPanel(
    width: Dp, isRevealed: Boolean, messages: List<AgentChatMessageUi>, modelName: String, contextWindowTokens: Int?,
    canCompact: Boolean, isCompacting: Boolean, onCompactContext: () -> Unit, onOpenUsageDashboard: () -> Unit,
    onOpenModelArena: () -> Unit, onClose: () -> Unit, conversationId: String? = null,
    onSelectConversation: (String) -> Unit = {}, modifier: Modifier = Modifier,
) {
    val context=LocalContext.current; val scope=rememberCoroutineScope()
    val documents by LocalRagRepository.documentsFlow.collectAsStateWithLifecycle(initialValue=emptyList())
    val pinRevision by ContextPinAndPruneRepository.revisionFlow.collectAsStateWithLifecycle()
    var showRag by remember { mutableStateOf(false) }; var showBrowser by remember { mutableStateOf(false) }; var showThemeCustomizer by remember { mutableStateOf(false) }; var filter by remember { mutableStateOf(0) }
    var lineageNodes by remember { mutableStateOf<List<ContextLineageNode>>(emptyList()) }
    LaunchedEffect(isRevealed, conversationId, pinRevision) {
        if (isRevealed) {
            LocalRagRepository.refreshDocuments(context)
            lineageNodes = runCatching { ContextPinAndPruneRepository.loadLineageCluster(context, conversationId) }.getOrDefault(emptyList())
        }
    }
    val summary=remember(messages,contextWindowTokens){buildContextInspectorSummary(messages,contextWindowTokens)}
    Column(modifier.width(width).fillMaxHeight().background(conversationPaneContainerColor()).windowInsetsPadding(WindowInsets.statusBars).windowInsetsPadding(WindowInsets.navigationBars).padding(12.dp), verticalArrangement=Arrangement.spacedBy(10.dp)) {
        InspectorHeaderBar(modelName, { showThemeCustomizer = true }, onClose)
        LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement=Arrangement.spacedBy(10.dp), contentPadding=PaddingValues(bottom=12.dp)) {
            item { ContextWaterLevelCard(summary,canCompact,isCompacting){onClose();onCompactContext()} }
            item { SessionMetricsAndToolsCard(summary,{showBrowser=true},{onClose();onOpenUsageDashboard()},{onClose();onOpenModelArena()}) }
            item { LocalRagQuickCard(documents,{showRag=true}) { id,checked->scope.launch{LocalRagRepository.toggleDocumentEnabled(context,id,checked)} } }
            if (lineageNodes.size > 1) item {
                ContextLineageCard(lineageNodes) { targetId ->
                    onClose()
                    onSelectConversation(targetId)
                }
            }
            if (summary.currentComposition8.isNotEmpty()) item { CurrentContextCompositionCard(summary.currentComposition8) }
            if (summary.fileActivities.isNotEmpty()) item { ContextFileActivityCard(summary.fileActivities) }
            if (summary.commandExecutions.isNotEmpty()) item { ContextCommandExecutionCard(summary.commandExecutions) }
            if (summary.keyEvents.isNotEmpty()) item { ContextKeyEventsCard(summary.keyEvents) }
            if(summary.turns.isNotEmpty()){
                item { ContextDeltaBarChart(summary.turns) }; item { ContextTimelineFilterBar(summary,filter){filter=it} }
                val visible=when(filter){1->summary.turns.filter{!it.isCompactionEvent};2->summary.turns.filter{it.isCompactionEvent};else->summary.turns}.take(15)
                val peak=visible.maxOfOrNull{it.contextTokens}?.coerceAtLeast(1)?:1
                itemsIndexed(visible,key={_,it->it.id}){index,it->ContextTimelineNodeCard(it,peak,index==0,index==visible.lastIndex)}
            }
        }
    }
    LocalRagManagerDialog(showRag,context,null,{showRag=false},conversationId)
    ContextBrowserSheetDialog(showBrowser,messages,conversationId){showBrowser=false}
    DshThemeCustomizerDialog(showThemeCustomizer) { showThemeCustomizer = false }
}

@Composable
private fun InspectorHeaderBar(modelName:String,onOpenThemeCustomizer:()->Unit,onClose:()->Unit){
    Row(Modifier.fillMaxWidth(),Arrangement.SpaceBetween,Alignment.CenterVertically){
        Row(Modifier.weight(1f),Arrangement.spacedBy(6.dp),Alignment.CenterVertically){
            Icon(rememberSymbolPainter(MiuixIcons.Symbol.Layers),null,tint=MiuixTheme.colorScheme.onSurfaceVariantSummary,modifier=Modifier.size(14.dp))
            Text(text="上下文洞察",style=MiuixTheme.textStyles.footnote1.copy(fontSize=13.sp,fontWeight=FontWeight.SemiBold),color=MiuixTheme.colorScheme.onSurface)
            Text(text=modelName.ifBlank{"未选择模型"},style=MiuixTheme.textStyles.footnote2,color=MiuixTheme.colorScheme.onSurfaceVariantSummary,maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            DshThemeEntryButton(onClick = onOpenThemeCustomizer, compact = true)
            Box(Modifier.size(32.dp).clip(CircleShape).clickable(role=Role.Button,onClick=onClose),Alignment.Center){Icon(rememberSymbolPainter(MiuixIcons.Symbol.Close1),"收起洞察",tint=MiuixTheme.colorScheme.onSurfaceVariantSummary,modifier=Modifier.size(14.dp))}
        }
    }
}
