package io.github.mangi.eta.ui.screens.settings

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.agent.gateway.GatewayCircuitState
import io.github.mangi.eta.agent.gateway.GatewayNodeProbeResult
import io.github.mangi.eta.agent.gateway.GatewayRequestLog
import io.github.mangi.eta.agent.gateway.GatewayRouteGroup
import io.github.mangi.eta.agent.gateway.GatewayUpstreamNode
import io.github.mangi.eta.agent.gateway.GatewayUsageBucket
import io.github.mangi.eta.agent.gateway.GatewayUsageSummary
import io.github.mangi.eta.agent.gateway.LocalGatewayConfig
import io.github.mangi.eta.agent.gateway.LocalGatewayHost
import io.github.mangi.eta.agent.gateway.LocalGatewayQuotaTracker
import io.github.mangi.eta.agent.gateway.LocalGatewayRepository
import io.github.mangi.eta.agent.gateway.LocalGatewayRuntimeStatus
import io.github.mangi.eta.agent.gateway.LocalGatewayUsageStore
import io.github.mangi.eta.agent.gateway.WorkBuddyAuthClient
import io.github.mangi.eta.agent.gateway.WorkBuddyAuthStore
import io.github.mangi.eta.agent.gateway.WorkBuddyPendingAuth
import io.github.mangi.eta.agent.gateway.WorkBuddySession
import io.github.mangi.eta.agent.gateway.WorkBuddySite
import io.github.mangi.eta.agent.gateway.gatewayProtocolForProvider
import io.github.mangi.eta.agent.gateway.importableGatewayNodes
import io.github.mangi.eta.agent.gateway.syncWorkBuddySessionToGateway
import io.github.mangi.eta.R
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.model.AnthropicProviderSetting
import io.github.mangi.eta.data.model.GeminiProviderSetting
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.ProviderAuthModes
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.provider.BuiltinProviders
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.ui.components.ChoiceChip
import io.github.mangi.eta.ui.components.DecimalDigits
import io.github.mangi.eta.ui.components.DshCardHeader
import io.github.mangi.eta.ui.components.DshPalette
import io.github.mangi.eta.ui.components.DshSurfaceCard
import io.github.mangi.eta.ui.components.DshTagBadge
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.SecureTextField
import io.github.mangi.eta.ui.components.TopBarActionButton
import io.github.mangi.eta.ui.components.rememberDraftTextFieldState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.Error2
import top.yukonga.miuix.kmp.icon.symbol.Forward
import top.yukonga.miuix.kmp.icon.symbol.Notes
import top.yukonga.miuix.kmp.icon.symbol.Ok
import top.yukonga.miuix.kmp.icon.symbol.Pause
import top.yukonga.miuix.kmp.icon.symbol.Play
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.Reset
import top.yukonga.miuix.kmp.icon.symbol.Router
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.icon.symbol.Waiting
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

private const val GATEWAY_STRATEGY_FAILOVER = "failover"
private const val GATEWAY_STRATEGY_ROUND_ROBIN = "round_robin"
private const val GATEWAY_STRATEGY_WEIGHTED = "weighted"
private const val GATEWAY_PROTOCOL_OPENAI = "openai"
private const val GATEWAY_PROTOCOL_ANTHROPIC = "anthropic"
private const val GATEWAY_PROTOCOL_GEMINI = "gemini"

/** 网关默认监听端口，与宿主 / 配置模型里的 3425 保持一致（宿主常量为 private，UI 侧独立声明）。 */
private const val DEFAULT_GATEWAY_PORT = 3425

/** ProviderSetting 是否使用 OAuth 凭证（Codex / Grok），此时节点 apiKey 字段存 providerId。 */
private fun ProviderSetting.isOAuth(): Boolean = ProviderAuthModes.isOAuth(authMode)

/** Gemini 原生渠道：类型为 [GeminiProviderSetting] 或 BaseUrl 指向 Google Gemini 官方域名。 */
private fun ProviderSetting.isGeminiProvider(): Boolean =
    this is GeminiProviderSetting ||
        baseUrl.contains("generativelanguage.googleapis.com", ignoreCase = true)

/** 节点卡片上的认证方式标签：Codex/Grok OAuth 或自定义 authMode 原样展示。 */
private fun gatewayAuthModeLabel(authMode: String): String =
    when (authMode.trim().lowercase(Locale.ROOT)) {
        ProviderAuthModes.OPENAI_CHATGPT -> "Codex OAuth"
        ProviderAuthModes.XAI_GROK -> "Grok OAuth"
        else -> authMode.trim()
    }

/**
 * 本地原生网关控制台。
 *
 * 页面只读取 [LocalGatewayRepository] 的运行态、配置与内存日志，启停统一走
 * [LocalGatewayHost]，确保设置页与 App 启动钩子不会并发绑定端口。
 *
 * 渠道池编辑与「从已有 Provider 导入」都直接改持久化配置；日志仅内存保留最近
 * [LocalGatewayRepository.MAX_LOG_ENTRIES] 条，离开进程即清空。
 */
@Composable
internal fun LocalGatewayScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current

    LaunchedEffect(Unit) {
        LocalGatewayRepository.init(context)
        LocalGatewayUsageStore.init(context)
        WorkBuddyAuthStore.init(context)
    }

    val status by LocalGatewayRepository.statusFlow.collectAsStateWithLifecycle()
    val config by LocalGatewayRepository.configFlow.collectAsStateWithLifecycle()
    val logs by LocalGatewayRepository.logsFlow.collectAsStateWithLifecycle()
    val workBuddySessions by WorkBuddyAuthStore.sessionsFlow.collectAsStateWithLifecycle()

    var showGroupEditor by remember { mutableStateOf(false) }
    var groupEditorIndex by remember { mutableStateOf<Int?>(null) }
    var showNodeEditor by remember { mutableStateOf(false) }
    var nodeEditorGroupIndex by remember { mutableStateOf<Int?>(null) }
    var selectedWorkBuddySite by remember { mutableStateOf(WorkBuddySite.CN) }
    var pendingWorkBuddyAuth by remember { mutableStateOf<WorkBuddyPendingAuth?>(null) }
    var workBuddyAuthStarting by remember { mutableStateOf(false) }
    var workBuddyAuthError by remember { mutableStateOf<String?>(null) }
    var workBuddyBusySessionId by remember { mutableStateOf<String?>(null) }

    // P2 观测与共享能力：用量汇总、节点探活结果、请求审计详情与配置导入导出。
    val usage by LocalGatewayUsageStore.summaryFlow.collectAsStateWithLifecycle()
    val probeResults by LocalGatewayHost.probeResultsFlow.collectAsStateWithLifecycle()
    var logDetail by remember { mutableStateOf<GatewayRequestLog?>(null) }
    var showConfigImport by remember { mutableStateOf(false) }
    var configImportBusy by remember { mutableStateOf(false) }
    var configImportError by remember { mutableStateOf<String?>(null) }
    var probingNodeIds by remember { mutableStateOf(emptySet<String>()) }

    // 冷却状态是仓库内的易失时间戳，没有 Flow；用每秒心跳驱动标签与「清除冷却」即时刷新。
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000L)
            nowMs = System.currentTimeMillis()
        }
    }

    val latestConfig: () -> LocalGatewayConfig = {
        LocalGatewayRepository.currentConfig(context)
    }
    val updateGroup: (Int, (GatewayRouteGroup) -> GatewayRouteGroup) -> Unit = { index, transform ->
        val current = latestConfig()
        val groups = current.groups.toMutableList()
        val target = groups.getOrNull(index)
        if (target != null) {
            groups[index] = transform(target)
            LocalGatewayRepository.saveConfig(context, current.copy(groups = groups))
        }
    }
    val saveGroup: (Int?, GatewayRouteGroup) -> Unit = { index, edited ->
        val current = latestConfig()
        val groups = current.groups.toMutableList()
        if (index == null) {
            groups += edited.copy(nodes = emptyList())
        } else if (index in groups.indices) {
            val existing = groups[index]
            groups[index] = existing.copy(
                virtualModel = edited.virtualModel,
                strategy = edited.strategy,
                modelAliases = edited.modelAliases,
                overrideTemperature = edited.overrideTemperature,
                overrideMaxTokens = edited.overrideMaxTokens,
                overrideReasoningEffort = edited.overrideReasoningEffort,
            )
        }
        LocalGatewayRepository.saveConfig(context, current.copy(groups = groups))
        Toast.makeText(context, "已保存分组「${edited.virtualModel}」", Toast.LENGTH_SHORT).show()
    }
    val deleteGroup: (Int) -> Unit = { index ->
        val current = latestConfig()
        val groups = current.groups.toMutableList()
        val removed = groups.getOrNull(index)
        if (removed != null) {
            groups.removeAt(index)
            LocalGatewayRepository.saveConfig(context, current.copy(groups = groups))
            Toast.makeText(
                context,
                "已删除分组「${removed.virtualModel}」；引用它的对话模型需重新选择",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }
    val addNode: (Int, GatewayUpstreamNode) -> Unit = { index, node ->
        updateGroup(index) { group -> group.copy(nodes = group.nodes + node) }
        Toast.makeText(context, "已添加节点「${node.name}」", Toast.LENGTH_SHORT).show()
    }
    val addNodes: (Int, List<GatewayUpstreamNode>) -> Unit = { index, nodes ->
        if (nodes.isNotEmpty()) {
            updateGroup(index) { group ->
                group.copy(
                    nodes = (group.nodes + nodes)
                        .distinctBy { it.baseUrl.trim() to it.modelId.trim() },
                )
            }
            Toast.makeText(context, "已批量加入 ${nodes.size} 个上游节点", Toast.LENGTH_SHORT).show()
        }
    }
    val toggleNode: (Int, String, Boolean) -> Unit = { index, nodeId, enabled ->
        updateGroup(index) { group ->
            group.copy(
                nodes = group.nodes.map { node ->
                    if (node.id == nodeId) node.copy(enabled = enabled) else node
                },
            )
        }
    }
    val deleteNode: (Int, String) -> Unit = { index, nodeId ->
        updateGroup(index) { group ->
            group.copy(nodes = group.nodes.filterNot { it.id == nodeId })
        }
    }
    val clearNodeCooldown: (String) -> Unit = { nodeId ->
        LocalGatewayRepository.clearNodeCooldown(nodeId)
        nowMs = System.currentTimeMillis()
        Toast.makeText(context, "已清除该节点的冷却状态", Toast.LENGTH_SHORT).show()
    }

    val startGateway: () -> Unit = {
        scope.launch {
            withContext(Dispatchers.IO) { LocalGatewayHost.startNow(context) }
            Toast.makeText(context, "已请求启动本地网关", Toast.LENGTH_SHORT).show()
        }
    }
    val stopGateway: () -> Unit = {
        scope.launch {
            withContext(Dispatchers.IO) { LocalGatewayHost.stop() }
            Toast.makeText(context, "已停止本地网关", Toast.LENGTH_SHORT).show()
        }
    }
    val restartGateway: () -> Unit = {
        scope.launch {
            withContext(Dispatchers.IO) { LocalGatewayHost.restart(context) }
            Toast.makeText(context, "已按当前配置重启本地网关", Toast.LENGTH_SHORT).show()
        }
    }
    /**
     * P1-1b：端口顺延告警里的「重新尝试原端口」——不动配置，直接让宿主按当前配置重启，
     * 若原配置端口仍被占用会再次顺延并刷新状态卡提示。
     */
    val retryRequestedPort: () -> Unit = {
        scope.launch {
            Toast.makeText(
                context,
                AppStrings.get(R.string.gateway_restarting_toast, "正在按配置端口重启网关…"),
                Toast.LENGTH_SHORT,
            ).show()
            withContext(Dispatchers.IO) { LocalGatewayHost.restart(context) }
        }
    }
    /** P1-1b：失败恢复快捷入口——保持 desired-running 语义的原地重试启动。 */
    val retryStartGateway: () -> Unit = {
        scope.launch {
            withContext(Dispatchers.IO) { LocalGatewayHost.startNow(context) }
            Toast.makeText(context, "已请求启动本地网关", Toast.LENGTH_SHORT).show()
        }
    }
    val copyBaseUrl: () -> Unit = {
        scope.launch {
            runCatching {
                clipboard.setClipEntry(
                    ClipEntry(
                        ClipData.newPlainText("Eta Local Gateway base URL", status.baseUrl),
                    ),
                )
            }
            Toast.makeText(context, "已复制 ${status.baseUrl}", Toast.LENGTH_SHORT).show()
        }
    }
    val openWebConsole: () -> Unit = {
        if (!status.running || status.port <= 0) {
            Toast.makeText(context, "请先启动网关", Toast.LENGTH_SHORT).show()
        } else {
            val url = "http://127.0.0.1:${status.port}/"
            val launched = runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addCategory(Intent.CATEGORY_BROWSABLE)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }.isSuccess
            if (!launched) {
                Toast.makeText(context, "未找到可用浏览器", Toast.LENGTH_SHORT).show()
            }
        }
    }
    val saveAutoStart: (Boolean) -> Unit = { checked ->
        val current = latestConfig()
        LocalGatewayRepository.saveConfig(context, current.copy(autoStart = checked))
    }
    /**
     * P2：配置落地统一走 [LocalGatewayHost.saveConfigAndApply]。
     *
     * 端口与局域网绑定需要重新绑定监听套接字，冷却 / 入站密钥 / 审计抓包由 Provider 动态读取；
     * 统一交给宿主判断是否需要平滑重启，界面不再提示「需手动重启」。
     */
    val applyConfig: ((LocalGatewayConfig) -> LocalGatewayConfig, String) -> Unit = { transform, successMessage ->
        scope.launch {
            val failure = withContext(Dispatchers.IO) {
                // 基于最新落盘配置做增量修改，避免连点开关时用旧快照覆盖其它字段。
                runCatching {
                    LocalGatewayHost.saveConfigAndApply(context, transform(latestConfig()))
                }.exceptionOrNull()
            }
            val message = failure?.let { error ->
                "保存配置失败：" + (error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName)
            } ?: successMessage
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }
    /** P1-1b：把首选端口恢复为默认 3425 并保存应用（saveConfigAndApply 内部平滑重启）。 */
    val restoreDefaultPort: () -> Unit = {
        applyConfig(
            { current -> current.copy(preferredPort = DEFAULT_GATEWAY_PORT) },
            AppStrings.get(R.string.gateway_default_port_applied, "已保存并应用默认端口 3425"),
        )
    }
    val clearUsage: () -> Unit = {
        LocalGatewayUsageStore.clear(context)
        Toast.makeText(context, "已清空网关用量统计", Toast.LENGTH_SHORT).show()
    }
    val exportConfig: () -> Unit = {
        scope.launch {
            val exported = withContext(Dispatchers.IO) {
                runCatching { LocalGatewayRepository.exportConfigJson(includeApiKeys = false) }
            }
            val raw = exported.getOrNull()
            if (raw.isNullOrBlank()) {
                Toast.makeText(context, "导出配置失败", Toast.LENGTH_SHORT).show()
            } else {
                runCatching {
                    clipboard.setClipEntry(
                        ClipEntry(ClipData.newPlainText("Eta Local Gateway config", raw)),
                    )
                }
                Toast.makeText(
                    context,
                    "已复制脱敏配置（不含 API Key / 入站密钥）",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }
    val importConfig: (String) -> Unit = { rawJson ->
        if (!configImportBusy) {
            configImportBusy = true
            configImportError = null
            scope.launch {
                val imported = withContext(Dispatchers.IO) {
                    // 导入会先落盘，之后宿主必须再重启一次才能让端口 / 局域网绑定立刻生效。
                    val previous = LocalGatewayRepository.currentConfig(context)
                    val result = LocalGatewayRepository.importConfigJson(context, rawJson)
                    val applied = result.getOrNull()
                    val requiresRebind = applied != null &&
                        LocalGatewayRepository.statusFlow.value.running &&
                        (
                            previous.preferredPort != applied.preferredPort ||
                                previous.bindLan != applied.bindLan ||
                                previous.cooldownSeconds != applied.cooldownSeconds
                            )
                    if (requiresRebind) {
                        runCatching { LocalGatewayHost.restart(context) }
                    }
                    result
                }
                val newConfig = imported.getOrNull()
                if (newConfig != null) {
                    configImportBusy = false
                    showConfigImport = false
                    Toast.makeText(
                        context,
                        "已导入配置：${newConfig.groups.size} 个分组",
                        Toast.LENGTH_SHORT,
                    ).show()
                } else {
                    configImportBusy = false
                    configImportError = imported.exceptionOrNull()
                        ?.message
                        ?.takeIf { it.isNotBlank() }
                        ?: "导入失败"
                }
            }
        }
    }
    val probeNode: (String) -> Unit = { nodeId ->
        if (nodeId.isNotBlank() && nodeId !in probingNodeIds) {
            probingNodeIds = probingNodeIds + nodeId
            scope.launch {
                val failure = withContext(Dispatchers.IO) {
                    runCatching { LocalGatewayHost.probeNodes(context, nodeId) }.exceptionOrNull()
                }
                probingNodeIds = probingNodeIds - nodeId
                failure?.let { error ->
                    val reason = error.message?.takeIf { it.isNotBlank() }
                        ?: error.javaClass.simpleName
                    Toast.makeText(context, "探活失败：$reason", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    val syncToChatModels: () -> Unit = {
        scope.launch {
            val baseUrl = if (status.running) {
                status.baseUrl
            } else {
                "http://127.0.0.1:${config.preferredPort}/v1"
            }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    // 对应内置项 builtin-local-gateway：增量同步会维护网关模型所有者标记，
                    // 清理已下线模型并修复选中项。
                    val current = LocalGatewayRepository.currentConfig(context)
                    val virtualModels = current.groups
                        .map { it.virtualModel.trim() }
                        .filter { it.isNotBlank() }
                        .distinct()
                    if (virtualModels.isEmpty()) return@runCatching "empty"
                    ProviderRepository.syncLocalGatewayProvider(
                        baseUrl = baseUrl,
                        virtualModels = virtualModels,
                    )
                    if (ProviderRepository.providerById(BuiltinProviders.LOCAL_GATEWAY_ID) == null) {
                        "missing"
                    } else {
                        "ok"
                    }
                }.getOrElse { failure ->
                    "error:${failure.message?.takeIf { it.isNotBlank() } ?: "未知错误"}"
                }
            }
            val message = when (result) {
                "ok" -> "已同步 ${config.groups.size} 个虚拟模型，可在首页直接选用"
                "missing" -> "未找到 ${BuiltinProviders.LOCAL_GATEWAY_ID} 内置渠道，请先启用本地网关内置项"
                "empty" -> "请先配置至少一个渠道分组，再同步到对话模型"
                else -> "同步失败：${result.removePrefix("error:")}"
            }
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    val startWorkBuddyLogin: () -> Unit = {
        if (!workBuddyAuthStarting && pendingWorkBuddyAuth == null) {
            workBuddyAuthStarting = true
            workBuddyAuthError = null
            val site = selectedWorkBuddySite
            scope.launch {
                val pending: WorkBuddyPendingAuth? = try {
                    withContext(Dispatchers.IO) {
                        WorkBuddyAuthClient.startBrowserAuth(site)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    val message = "创建 WorkBuddy 登录会话失败：" +
                        (failure.message?.takeIf { it.isNotBlank() } ?: "未知错误")
                    workBuddyAuthError = message
                    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                    null
                }
                workBuddyAuthStarting = false
                if (pending != null) {
                    if (openWorkBuddyAuthBrowser(context, pending)) {
                        pendingWorkBuddyAuth = pending
                    } else {
                        val message = "无法打开系统浏览器，请先安装浏览器后重试"
                        workBuddyAuthError = message
                        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }
    val cancelWorkBuddyLogin: () -> Unit = {
        pendingWorkBuddyAuth = null
        workBuddyAuthStarting = false
        workBuddyAuthError = null
    }
    val reopenWorkBuddyBrowser: () -> Unit = {
        val pending = pendingWorkBuddyAuth
        if (pending != null && !openWorkBuddyAuthBrowser(context, pending)) {
            val message = "无法打开系统浏览器，请先安装浏览器后重试"
            workBuddyAuthError = message
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }

    LaunchedEffect(pendingWorkBuddyAuth) {
        val pending = pendingWorkBuddyAuth ?: return@LaunchedEffect
        val session = try {
            withContext(Dispatchers.IO) {
                WorkBuddyAuthClient.pollAuthResult(pending)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            workBuddyAuthError = failure.message?.takeIf { it.isNotBlank() } ?: "WorkBuddy 登录失败"
            return@LaunchedEffect
        }
        workBuddyAuthError = null
        val syncResult = try {
            withContext(Dispatchers.IO) {
                WorkBuddyAuthStore.upsertSession(context, session)
                syncWorkBuddySessionToGateway(context, session)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            pendingWorkBuddyAuth = null
            val message = "WorkBuddy 登录成功，但保存或同步到原生网关失败：" +
                (failure.message?.takeIf { it.isNotBlank() } ?: "未知错误")
            workBuddyAuthError = message
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            return@LaunchedEffect
        }
        pendingWorkBuddyAuth = null
        workBuddyAuthError = null
        Toast.makeText(
            context,
            "WorkBuddy 登录成功，已同步 ${syncResult.modelCount} 个模型到原生网关",
            Toast.LENGTH_SHORT,
        ).show()
    }

    val syncWorkBuddyAccount: (WorkBuddySession) -> Unit = { session ->
        if (workBuddyBusySessionId == null) {
            workBuddyBusySessionId = session.id
            scope.launch {
                try {
                    val result = syncWorkBuddySessionToGateway(context, session)
                    Toast.makeText(
                        context,
                        "已同步 ${result.modelCount} 个 WorkBuddy 模型到原生网关",
                        Toast.LENGTH_SHORT,
                    ).show()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    Toast.makeText(
                        context,
                        "同步 WorkBuddy 模型失败：" +
                            (failure.message?.takeIf { it.isNotBlank() } ?: "未知错误"),
                        Toast.LENGTH_LONG,
                    ).show()
                } finally {
                    workBuddyBusySessionId = null
                }
            }
        }
    }
    val refreshWorkBuddySession: (WorkBuddySession) -> Unit = { session ->
        if (workBuddyBusySessionId == null) {
            workBuddyBusySessionId = session.id
            scope.launch {
                try {
                    val refreshed = withContext(Dispatchers.IO) {
                        val updated = WorkBuddyAuthClient.refreshSession(session)
                        WorkBuddyAuthStore.upsertSession(context, updated)
                        updated
                    }
                    Toast.makeText(
                        context,
                        "WorkBuddy Token 已刷新：${refreshed.nickname.ifBlank { refreshed.uid }}",
                        Toast.LENGTH_SHORT,
                    ).show()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    Toast.makeText(
                        context,
                        "刷新 WorkBuddy Token 失败：" +
                            (failure.message?.takeIf { it.isNotBlank() } ?: "未知错误"),
                        Toast.LENGTH_LONG,
                    ).show()
                } finally {
                    workBuddyBusySessionId = null
                }
            }
        }
    }
    val deleteWorkBuddySession: (WorkBuddySession) -> Unit = { session ->
        if (workBuddyBusySessionId == null) {
            workBuddyBusySessionId = session.id
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        WorkBuddyAuthStore.deleteSession(context, session.id)
                    }
                    Toast.makeText(
                        context,
                        "已退出 WorkBuddy 账号「${session.nickname.ifBlank { session.uid }}」",
                        Toast.LENGTH_SHORT,
                    ).show()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    Toast.makeText(
                        context,
                        "删除 WorkBuddy 账号失败：" +
                            (failure.message?.takeIf { it.isNotBlank() } ?: "未知错误"),
                        Toast.LENGTH_LONG,
                    ).show()
                } finally {
                    workBuddyBusySessionId = null
                }
            }
        }
    }

    ScaffoldPage(
        title = "原生网关",
        onBack = onBack,
        actions = {
            TopBarActionButton(
                icon = MiuixIcons.Symbol.Add,
                contentDescription = "新增渠道分组",
                onClick = {
                    groupEditorIndex = null
                    showGroupEditor = true
                },
            )
        },
    ) {
        item(key = "gateway_status") {
            GatewayStatusCard(
                status = status,
                preferredPort = config.preferredPort,
                autoStart = config.autoStart,
                onStart = startGateway,
                onStop = stopGateway,
                onRestart = restartGateway,
                onRetryRequestedPort = retryRequestedPort,
                onRetryStart = retryStartGateway,
                onRestoreDefaultPort = restoreDefaultPort,
                onCopyBaseUrl = copyBaseUrl,
                onOpenWebConsole = openWebConsole,
                onAutoStartChange = saveAutoStart,
                onSyncToChatModels = syncToChatModels,
            )
        }
        item(key = "gateway_workbuddy") {
            WorkBuddyAccountCard(
                selectedSite = selectedWorkBuddySite,
                onSelectSite = { selectedWorkBuddySite = it },
                sessions = workBuddySessions,
                authStarting = workBuddyAuthStarting,
                busySessionId = workBuddyBusySessionId,
                nowMs = nowMs,
                errorMessage = workBuddyAuthError,
                onLogin = startWorkBuddyLogin,
                onSyncSession = syncWorkBuddyAccount,
                onRefreshSession = refreshWorkBuddySession,
                onDeleteSession = deleteWorkBuddySession,
            )
        }
        item(key = "gateway_config") {
            GatewayConfigCard(
                config = config,
                onApplyConfig = applyConfig,
            )
        }
        item(key = "gateway_usage") {
            GatewayUsageCard(
                summary = usage,
                onClear = clearUsage,
            )
        }
        item(key = "gateway_transfer") {
            GatewayConfigTransferCard(
                onExport = exportConfig,
                onImport = { showConfigImport = true },
            )
        }
        item(key = "gateway_groups_title") {
            SmallTitle("渠道分组池")
        }
        if (config.groups.isEmpty()) {
            item(key = "gateway_groups_empty") {
                GatewayEmptyGroupsCard(
                    onAddGroup = {
                        groupEditorIndex = null
                        showGroupEditor = true
                    },
                )
            }
        }
        config.groups.forEachIndexed { index, group ->
            item(key = "gateway_group_${index}_${group.virtualModel}") {
                GatewayGroupCard(
                    group = group,
                    nowMs = nowMs,
                    probeResults = probeResults,
                    probingNodeIds = probingNodeIds,
                    onEdit = {
                        groupEditorIndex = index
                        showGroupEditor = true
                    },
                    onDelete = { deleteGroup(index) },
                    onAddNode = {
                        nodeEditorGroupIndex = index
                        showNodeEditor = true
                    },
                    onToggleNode = { nodeId, enabled -> toggleNode(index, nodeId, enabled) },
                    onClearCooldown = clearNodeCooldown,
                    onProbeNode = probeNode,
                    onDeleteNode = { nodeId -> deleteNode(index, nodeId) },
                )
            }
        }
        item(key = "gateway_logs_title") {
            SmallTitle("实时请求流水")
        }
        item(key = "gateway_logs") {
            GatewayLogsCard(
                logs = logs,
                onClear = { LocalGatewayRepository.clearLogs() },
                onSelectLog = { log -> logDetail = log },
            )
        }
        item(key = "gateway_footer") {
            Text(
                text = "默认只监听 127.0.0.1；开启「局域网共享」后会绑定 0.0.0.0，" +
                    "建议同时设置入站访问密钥，否则同网段设备可直接调用网关。" +
                    "用量统计会落盘保存，日志、冷却与探活结果仅保存在内存中，重启 App 后归零。",
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            )
        }
    }

    val editingGroup = groupEditorIndex?.let { config.groups.getOrNull(it) }
    if (showGroupEditor) {
        GatewayGroupEditorDialog(
            initial = editingGroup,
            existingVirtualModels = config.groups.mapIndexedNotNull { index, group ->
                if (index == groupEditorIndex) null else group.virtualModel
            }.toSet(),
            onDismiss = {
                showGroupEditor = false
                groupEditorIndex = null
            },
            onSave = { group ->
                saveGroup(groupEditorIndex, group)
                showGroupEditor = false
                groupEditorIndex = null
            },
        )
    }

    val nodeGroupIndex = nodeEditorGroupIndex
    val nodeGroup = nodeGroupIndex?.let { config.groups.getOrNull(it) }
    if (showNodeEditor && nodeGroupIndex != null && nodeGroup != null) {
        GatewayNodeEditorDialog(
            groupName = nodeGroup.virtualModel,
            onDismiss = {
                showNodeEditor = false
                nodeEditorGroupIndex = null
            },
            onAdd = { node ->
                addNode(nodeGroupIndex, node)
                showNodeEditor = false
                nodeEditorGroupIndex = null
            },
            onBulkAdd = { nodes ->
                addNodes(nodeGroupIndex, nodes)
                showNodeEditor = false
                nodeEditorGroupIndex = null
            },
        )
    }

    val pendingWorkBuddy = pendingWorkBuddyAuth
    if (pendingWorkBuddy != null) {
        WorkBuddyLoginPendingDialog(
            pending = pendingWorkBuddy,
            errorMessage = workBuddyAuthError,
            onReopenBrowser = reopenWorkBuddyBrowser,
            onCancel = cancelWorkBuddyLogin,
        )
    }

    logDetail?.let { log ->
        GatewayLogDetailDialog(
            log = log,
            onDismiss = { logDetail = null },
        )
    }

    if (showConfigImport) {
        GatewayConfigImportDialog(
            busy = configImportBusy,
            errorMessage = configImportError,
            onDismiss = {
                showConfigImport = false
                configImportError = null
            },
            onImport = importConfig,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WorkBuddyAccountCard(
    selectedSite: WorkBuddySite,
    onSelectSite: (WorkBuddySite) -> Unit,
    sessions: List<WorkBuddySession>,
    authStarting: Boolean,
    busySessionId: String?,
    nowMs: Long,
    errorMessage: String?,
    onLogin: () -> Unit,
    onSyncSession: (WorkBuddySession) -> Unit,
    onRefreshSession: (WorkBuddySession) -> Unit,
    onDeleteSession: (WorkBuddySession) -> Unit,
) {
    DshSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentPadding = PaddingValues(14.dp),
    ) {
        DshCardHeader(title = "WorkBuddy 账号直连（手机免电脑登录）")
        Text(
            text = "在手机浏览器完成 WorkBuddy 授权，登录后自动把可用模型接入原生网关并同步到对话模型列表。",
            fontSize = 12.sp,
            lineHeight = 17.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = "登录站点",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = MiuixTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ChoiceChip(
                text = "国内版 copilot.tencent.com",
                selected = selectedSite == WorkBuddySite.CN,
                onClick = { if (!authStarting) onSelectSite(WorkBuddySite.CN) },
            )
            ChoiceChip(
                text = "国际版 workbuddy.ai",
                selected = selectedSite == WorkBuddySite.AI,
                onClick = { if (!authStarting) onSelectSite(WorkBuddySite.AI) },
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = "当前站点：${selectedSite.displayName} · ${selectedSite.endpoint}",
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DshTagBadge(
                text = if (authStarting) "正在创建登录会话…" else "浏览器登录 WorkBuddy",
                color = MiuixTheme.colorScheme.primary,
                onClick = if (authStarting) null else onLogin,
            )
        }
        if (errorMessage != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = errorMessage,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                color = DshPalette.red(),
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = "已登录账号（${sessions.size}）",
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = MiuixTheme.colorScheme.onSurface,
        )
        if (sessions.isEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "还没有登录 WorkBuddy 账号。点击上方「浏览器登录 WorkBuddy」即可用手机浏览器完成微信 / QQ / 企业微信 / 手机号登录。",
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        } else {
            sessions.forEach { session ->
                Spacer(Modifier.height(10.dp))
                WorkBuddySessionRow(
                    session = session,
                    nowMs = nowMs,
                    busy = busySessionId != null,
                    onSync = { onSyncSession(session) },
                    onRefresh = { onRefreshSession(session) },
                    onDelete = { onDeleteSession(session) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WorkBuddySessionRow(
    session: WorkBuddySession,
    nowMs: Long,
    busy: Boolean,
    onSync: () -> Unit,
    onRefresh: () -> Unit,
    onDelete: () -> Unit,
) {
    val site = WorkBuddySite.fromId(session.siteId)
    val expired = session.expiresAtMs > 0L && session.expiresAtMs <= nowMs
    val expiryLabel = formatWorkBuddyTokenExpiry(session.expiresAtMs, nowMs)
    val expiryColor = when {
        session.expiresAtMs <= 0L -> MiuixTheme.colorScheme.onSurfaceVariantSummary
        expired -> DshPalette.red()
        else -> DshPalette.green()
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(MiuixTheme.colorScheme.surfaceContainerHigh)
            .padding(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = site?.displayName ?: session.siteId,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "${session.nickname.ifBlank { "未命名账号" }} · UID ${session.uid}",
                    fontSize = 11.5.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            DshTagBadge(text = expiryLabel, color = expiryColor, selected = expired)
        }
        Spacer(Modifier.height(5.dp))
        Text(
            text = "可用模型 ${session.models.size} 个" +
                (site?.endpoint?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()),
            fontSize = 11.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DshTagBadge(
                text = "同步模型到网关",
                color = MiuixTheme.colorScheme.primary,
                onClick = if (busy) null else onSync,
            )
            DshTagBadge(
                text = "刷新 Token",
                color = DshPalette.blue(),
                onClick = if (busy) null else onRefresh,
            )
            DshTagBadge(
                text = "退出删除",
                color = DshPalette.red(),
                onClick = if (busy) null else onDelete,
            )
        }
    }
}

@Composable
private fun WorkBuddyLoginPendingDialog(
    pending: WorkBuddyPendingAuth,
    errorMessage: String?,
    onReopenBrowser: () -> Unit,
    onCancel: () -> Unit,
) {
    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        DshSurfaceCard(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            contentPadding = PaddingValues(16.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "等待浏览器授权",
                    style = MiuixTheme.textStyles.body1.copy(fontWeight = FontWeight.SemiBold),
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Text(
                    text = "已在系统浏览器打开登录页，请完成微信 / QQ / 企业微信 / 手机号登录并确认授权，" +
                        "本页面会自动检测登录结果。",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Text(
                    text = "站点：${pending.site.displayName}（${pending.site.endpoint}）",
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                if (errorMessage != null) {
                    Text(
                        text = errorMessage,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = DshPalette.red(),
                    )
                } else {
                    Text(
                        text = "等待授权中…请勿关闭浏览器",
                        fontSize = 12.sp,
                        color = DshPalette.blue(),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DshTagBadge(
                        text = "重新打开浏览器",
                        color = DshPalette.blue(),
                        onClick = onReopenBrowser,
                    )
                    Spacer(Modifier.width(8.dp))
                    DshTagBadge(
                        text = "取消",
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        onClick = onCancel,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GatewayStatusCard(
    status: LocalGatewayRuntimeStatus,
    preferredPort: Int,
    autoStart: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRestart: () -> Unit,
    onRetryRequestedPort: () -> Unit,
    onRetryStart: () -> Unit,
    onRestoreDefaultPort: () -> Unit,
    onCopyBaseUrl: () -> Unit,
    onOpenWebConsole: () -> Unit,
    onAutoStartChange: (Boolean) -> Unit,
    onSyncToChatModels: () -> Unit,
) {
    val runningColor = if (status.running) DshPalette.green() else MiuixTheme.colorScheme.onSurfaceVariantSummary
    // P1-1b：运行中但实际端口 ≠ 配置端口 —— 首选端口被占、宿主自动顺延，需要醒目提示并可回退。
    val portShifted = status.running &&
        status.requestedPort > 0 &&
        status.port != status.requestedPort
    val hasError = status.lastError?.isNotBlank() == true
    // 「恢复默认端口」仅在失败且当前配置端口非 3425 时提供（preferredPort 来自组合状态，避免组合期读盘）。
    val canRestoreDefaultPort = hasError && preferredPort != DEFAULT_GATEWAY_PORT
    DshSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentPadding = PaddingValues(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "本地原生网关",
                    style = MiuixTheme.textStyles.body1.copy(fontWeight = FontWeight.SemiBold),
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "把虚拟模型名路由到多条上游渠道，失败自动切换节点",
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Spacer(Modifier.width(8.dp))
            DshTagBadge(
                text = if (status.running) "运行中" else "已停止",
                color = runningColor,
                selected = status.running,
                icon = if (status.running) MiuixIcons.Symbol.Play else MiuixIcons.Symbol.Pause,
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = status.baseUrl,
                fontSize = 12.5.sp,
                fontFamily = FontFamily.Monospace,
                color = MiuixTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            DshTagBadge(
                text = "复制地址",
                color = MiuixTheme.colorScheme.primary,
                onClick = onCopyBaseUrl,
            )
            Spacer(Modifier.width(6.dp))
            DshTagBadge(
                text = "打开后台",
                color = DshPalette.blue(),
                onClick = onOpenWebConsole,
            )
        }
        Spacer(Modifier.height(9.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DshTagBadge(
                text = "累计请求 ${status.totalRequests}",
                color = DshPalette.blue(),
            )
            DshTagBadge(
                text = "Failover ${status.failoverCount}",
                color = if (status.failoverCount > 0) {
                    DshPalette.orange()
                } else {
                    MiuixTheme.colorScheme.onSurfaceVariantSummary
                },
            )
            DshTagBadge(
                text = "监听端口 ${status.port}",
                color = DshPalette.cyan(),
            )
        }
        // P1-1b：端口顺延告警 —— 配置端口被占用、实际监听端口已变更时给出醒目提示与回退入口。
        if (portShifted) {
            Spacer(Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(DshPalette.orange().copy(alpha = 0.12f))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text(
                    text = stringResource(R.string.gateway_port_changed_title),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = DshPalette.orange(),
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = stringResource(
                        R.string.gateway_port_changed_message,
                        status.requestedPort,
                        status.port,
                    ),
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    DshTagBadge(
                        text = stringResource(
                            R.string.gateway_retry_requested_port,
                            status.requestedPort,
                        ),
                        color = DshPalette.orange(),
                        onClick = onRetryRequestedPort,
                    )
                }
            }
        }
        status.lastError?.takeIf { it.isNotBlank() }?.let { error ->
            Spacer(Modifier.height(10.dp))
            Text(
                text = "最近错误",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = DshPalette.red(),
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = error,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = DshPalette.red(),
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
            // P1-1b：失败恢复引导 —— 重试启动 + （当前配置端口非默认时）恢复默认端口 3425。
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DshTagBadge(
                    text = stringResource(R.string.gateway_retry_start),
                    color = DshPalette.green(),
                    icon = MiuixIcons.Symbol.Refresh,
                    onClick = onRetryStart,
                )
                if (canRestoreDefaultPort) {
                    DshTagBadge(
                        text = stringResource(R.string.gateway_restore_default_port),
                        color = DshPalette.blue(),
                        icon = MiuixIcons.Symbol.Reset,
                        onClick = onRestoreDefaultPort,
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DshTagBadge(
                text = "启动",
                color = DshPalette.green(),
                icon = MiuixIcons.Symbol.Play,
                onClick = { if (!status.running) onStart() },
            )
            DshTagBadge(
                text = "停止",
                color = DshPalette.red(),
                icon = MiuixIcons.Symbol.Close1,
                onClick = { if (status.running) onStop() },
            )
            DshTagBadge(
                text = "重启",
                color = DshPalette.orange(),
                icon = MiuixIcons.Symbol.Refresh,
                onClick = onRestart,
            )
            DshTagBadge(
                text = "一键同步到对话模型",
                color = MiuixTheme.colorScheme.primary,
                icon = MiuixIcons.Symbol.Forward,
                onClick = onSyncToChatModels,
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "随软件启动",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "开启后 App 启动或回到前台时自动监听；手动启动始终优先",
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Spacer(Modifier.width(10.dp))
            Switch(
                checked = autoStart,
                onCheckedChange = onAutoStartChange,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GatewayConfigCard(
    config: LocalGatewayConfig,
    onApplyConfig: ((LocalGatewayConfig) -> LocalGatewayConfig, String) -> Unit,
) {
    var portText by remember(config.preferredPort) {
        mutableStateOf(config.preferredPort.toString())
    }
    var cooldownText by remember(config.cooldownSeconds) {
        mutableStateOf(config.cooldownSeconds.toString())
    }
    var inboundKeyText by remember(config.inboundApiKey) {
        mutableStateOf(config.inboundApiKey)
    }
    var inboundKeyVisible by remember { mutableStateOf(false) }
    var portError by remember { mutableStateOf<String?>(null) }
    var cooldownError by remember { mutableStateOf<String?>(null) }
    var keyError by remember { mutableStateOf<String?>(null) }
    val portState = rememberDraftTextFieldState(portText) { portText = it }
    val cooldownState = rememberDraftTextFieldState(cooldownText) { cooldownText = it }
    val keyState = rememberDraftTextFieldState(inboundKeyText) { inboundKeyText = it }

    DshSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentPadding = PaddingValues(14.dp),
    ) {
        DshCardHeader(title = "监听、共享与审计")
        TextField(
            state = portState,
            inputTransformation = DecimalDigits,
            lineLimits = TextFieldLineLimits.SingleLine,
            label = "监听端口（默认 3425）",
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "端口被占用时会自动顺延；保存后由宿主自动平滑热重载网关",
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            DshTagBadge(
                text = "保存端口",
                color = MiuixTheme.colorScheme.primary,
                onClick = {
                    val port = portText.trim().toIntOrNull()
                    when {
                        port == null || port !in 1..65535 -> portError = "端口需为 1-65535 的整数"
                        else -> {
                            portError = null
                            onApplyConfig(
                                { current -> current.copy(preferredPort = port) },
                                "端口已保存为 $port，网关已平滑应用",
                            )
                        }
                    }
                },
            )
        }
        portError?.let { message ->
            Spacer(Modifier.height(4.dp))
            Text(text = message, fontSize = 11.5.sp, color = DshPalette.red())
        }
        Spacer(Modifier.height(12.dp))
        TextField(
            state = cooldownState,
            inputTransformation = DecimalDigits,
            lineLimits = TextFieldLineLimits.SingleLine,
            label = "节点冷却时间（秒，默认 30）",
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "节点失败后暂停调度的时长；填 0 表示关闭冷却",
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            DshTagBadge(
                text = "保存冷却",
                color = MiuixTheme.colorScheme.primary,
                onClick = {
                    val seconds = cooldownText.trim().toIntOrNull()
                    when {
                        seconds == null || seconds !in 0..3600 -> cooldownError = "冷却时间需为 0-3600 的整数"
                        else -> {
                            cooldownError = null
                            onApplyConfig(
                                { current -> current.copy(cooldownSeconds = seconds) },
                                "冷却时间已保存为 $seconds 秒，网关已平滑应用",
                            )
                        }
                    }
                },
            )
        }
        cooldownError?.let { message ->
            Spacer(Modifier.height(4.dp))
            Text(text = message, fontSize = 11.5.sp, color = DshPalette.red())
        }
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "局域网共享（绑定 0.0.0.0）",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "开启后同网段设备可用本机局域网 IP 访问；关闭时只监听 127.0.0.1。",
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Spacer(Modifier.width(10.dp))
            Switch(
                checked = config.bindLan,
                onCheckedChange = { enabled ->
                    onApplyConfig(
                        { current -> current.copy(bindLan = enabled) },
                        if (enabled) {
                            "已开启局域网共享，网关已平滑重载"
                        } else {
                            "已关闭局域网共享，网关已平滑重载"
                        },
                    )
                },
            )
        }
        if (config.bindLan && config.inboundApiKey.isBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "当前已绑定 0.0.0.0：未配置入站密钥时，同网段设备可直接调用网关，建议立即在下方设置密钥。",
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                color = DshPalette.red(),
            )
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = "入站访问密钥（inboundApiKey）",
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = "非空时客户端必须携带 Authorization: Bearer <key>（或 x-api-key）；留空表示不鉴权。",
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(6.dp))
        SecureTextField(
            state = keyState,
            label = "留空表示不鉴权",
            visible = inboundKeyVisible,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DshTagBadge(
                text = "随机生成",
                color = DshPalette.blue(),
                onClick = {
                    keyError = null
                    inboundKeyText = UUID.randomUUID().toString().replace("-", "")
                },
            )
            DshTagBadge(
                text = if (inboundKeyVisible) "隐藏密钥" else "显示密钥",
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                onClick = { inboundKeyVisible = !inboundKeyVisible },
            )
            DshTagBadge(
                text = "保存密钥",
                color = MiuixTheme.colorScheme.primary,
                onClick = {
                    val normalized = inboundKeyText.trim()
                    when {
                        normalized.length > 128 -> keyError = "入站密钥最长 128 个字符"
                        else -> {
                            keyError = null
                            onApplyConfig(
                                { current -> current.copy(inboundApiKey = normalized) },
                                if (normalized.isEmpty()) {
                                    "已关闭入站鉴权，即时生效"
                                } else {
                                    "入站访问密钥已保存，即时生效"
                                },
                            )
                        }
                    }
                },
            )
        }
        keyError?.let { message ->
            Spacer(Modifier.height(4.dp))
            Text(text = message, fontSize = 11.5.sp, color = DshPalette.red())
        }
        Spacer(Modifier.height(5.dp))
        Text(
            text = if (config.inboundApiKey.isBlank()) {
                "当前状态：未配置（不鉴权）"
            } else {
                "当前状态：已配置（${config.inboundApiKey.length} 位）"
            },
            fontSize = 11.sp,
            color = if (config.inboundApiKey.isBlank()) {
                MiuixTheme.colorScheme.onSurfaceVariantSummary
            } else {
                DshPalette.green()
            },
        )
        Text(
            text = "「随机生成」只填充草稿，需点「保存密钥」后才会生效。",
            fontSize = 10.5.sp,
            lineHeight = 15.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "请求审计摘要抓包",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "开启后把脱敏的请求 / 响应正文摘要写入内存日志，便于排查；关闭时只记录状态与 Token。",
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Spacer(Modifier.width(10.dp))
            Switch(
                checked = config.captureAuditBody,
                onCheckedChange = { enabled ->
                    onApplyConfig(
                        { current -> current.copy(captureAuditBody = enabled) },
                        if (enabled) {
                            "已开启请求审计摘要抓包"
                        } else {
                            "已关闭请求审计摘要抓包"
                        },
                    )
                },
            )
        }
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "测速优选同级节点",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "开启后同优先级节点会按最近一次探活延迟从低到高优选；关闭时保持原优先级顺序。",
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Spacer(Modifier.width(10.dp))
            Switch(
                checked = config.preferFastestProbe,
                onCheckedChange = { enabled ->
                    onApplyConfig(
                        { current -> current.copy(preferFastestProbe = enabled) },
                        if (enabled) {
                            "已开启测速优选同级节点"
                        } else {
                            "已关闭测速优选同级节点"
                        },
                    )
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GatewayUsageCard(
    summary: GatewayUsageSummary,
    onClear: () -> Unit,
) {
    var trendRange by remember { mutableStateOf("24h") }
    DshSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentPadding = PaddingValues(14.dp),
    ) {
        DshCardHeader(
            title = "用量统计摘要",
            trailing = {
                DshTagBadge(
                    text = "清空统计",
                    color = DshPalette.red(),
                    onClick = onClear,
                )
            },
        )
        Text(
            text = "按虚拟模型累计请求数、输入 / 输出 Token 与估算费用；统计会落盘保存，不含任何请求正文。",
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GatewayUsageMetric(
                label = "累计请求",
                value = summary.totalRequests.toString(),
                color = DshPalette.blue(),
                modifier = Modifier.weight(1f),
            )
            GatewayUsageMetric(
                label = "输入 Token",
                value = formatGatewayCount(summary.totalPromptTokens),
                color = DshPalette.cyan(),
                modifier = Modifier.weight(1f),
            )
            GatewayUsageMetric(
                label = "输出 Token",
                value = formatGatewayCount(summary.totalCompletionTokens),
                color = DshPalette.green(),
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(9.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "估算费用",
                fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = formatGatewayUsd(summary.totalEstimatedUsd),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace,
                color = DshPalette.orange(),
            )
        }
        Text(
            text = "费用按模型定价估算，仅供参考；无定价的模型不计费。",
            fontSize = 10.5.sp,
            lineHeight = 15.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "用量趋势",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            ChoiceChip(
                text = "24h",
                selected = trendRange == "24h",
                onClick = { trendRange = "24h" },
            )
            Spacer(Modifier.width(4.dp))
            ChoiceChip(
                text = "7d",
                selected = trendRange == "7d",
                onClick = { trendRange = "7d" },
            )
        }
        Spacer(Modifier.height(6.dp))
        GatewayUsageTrendChart(
            buckets = if (trendRange == "24h") summary.hourlyTrend else summary.dailyTrend,
            rangeLabel = if (trendRange == "24h") "24 小时" else "7 天",
        )
        if (summary.byModel.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = "按模型明细（前 3）",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = MiuixTheme.colorScheme.onSurface,
            )
            summary.byModel.take(3).forEach { entry ->
                Spacer(Modifier.height(5.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = entry.model,
                        fontSize = 11.5.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MiuixTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "${formatGatewayCount(entry.requests)} 次 · ${formatGatewayUsd(entry.estimatedUsd)}",
                        fontSize = 11.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }
    }
}

@Composable
private fun GatewayUsageTrendChart(
    buckets: List<GatewayUsageBucket>,
    rangeLabel: String,
) {
    if (buckets.isEmpty()) {
        Text(
            text = "暂无 $rangeLabel 趋势数据：产生请求后会自动按时间分桶统计。",
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        return
    }
    val ordered = buckets.sortedBy { it.bucketStartMs }
    val maxRequests = ordered.maxOf { it.requests }.coerceAtLeast(1L)
    val maxTokens = ordered.maxOf { it.promptTokens + it.completionTokens }.coerceAtLeast(1L)
    val maxUsd = ordered.maxOf { it.estimatedUsd }.coerceAtLeast(0.000001)
    val requestColor = DshPalette.blue()
    val tokenColor = DshPalette.green()
    val usdColor = DshPalette.orange()
    val labelColor = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val trackColor = MiuixTheme.colorScheme.onSurface.copy(alpha = 0.07f)
    val peak = ordered.maxByOrNull { it.requests }
    val totalRequests = ordered.sumOf { it.requests }
    val totalTokens = ordered.sumOf { it.promptTokens + it.completionTokens }
    val totalUsd = ordered.sumOf { it.estimatedUsd }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        ordered.forEach { bucket ->
            val tokenCount = bucket.promptTokens + bucket.completionTokens
            val requestFraction = (bucket.requests.toFloat() / maxRequests.toFloat()).coerceIn(0f, 1f)
            val tokenFraction = (tokenCount.toFloat() / maxTokens.toFloat()).coerceIn(0f, 1f)
            val usdFraction = (bucket.estimatedUsd.toFloat() / maxUsd.toFloat()).coerceIn(0f, 1f)
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                horizontalArrangement = Arrangement.spacedBy(1.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                GatewayTrendBar(fraction = requestFraction, color = requestColor, emptyColor = trackColor)
                GatewayTrendBar(fraction = tokenFraction, color = tokenColor, emptyColor = trackColor)
                GatewayTrendBar(fraction = usdFraction, color = usdColor, emptyColor = trackColor)
            }
        }
    }
    Spacer(Modifier.height(5.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = ordered.first().label,
            fontSize = 10.sp,
            color = labelColor,
            maxLines = 1,
        )
        Spacer(Modifier.weight(1f))
        Text(
            text = ordered.last().label,
            fontSize = 10.sp,
            color = labelColor,
            maxLines = 1,
        )
    }
    Spacer(Modifier.height(6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        GatewayTrendLegend(label = "请求", color = requestColor)
        GatewayTrendLegend(label = "Token", color = tokenColor)
        GatewayTrendLegend(label = "费用", color = usdColor)
    }
    Spacer(Modifier.height(5.dp))
    Text(
        text = "区间合计：${formatGatewayCount(totalRequests)} 次 · ${formatGatewayCount(totalTokens)} Token · ${formatGatewayUsd(totalUsd)}",
        fontSize = 11.sp,
        lineHeight = 15.sp,
        color = labelColor,
    )
    if (peak != null) {
        Spacer(Modifier.height(2.dp))
        Text(
            text = "峰值 ${peak.label}：${formatGatewayCount(peak.requests)} 次 · ${formatGatewayCount(peak.promptTokens + peak.completionTokens)} Token · ${formatGatewayUsd(peak.estimatedUsd)}",
            fontSize = 11.sp,
            lineHeight = 15.sp,
            color = labelColor,
        )
    }
}

@Composable
private fun RowScope.GatewayTrendBar(
    fraction: Float,
    color: Color,
    emptyColor: Color,
) {
    val safeFraction = if (fraction > 0f) fraction.coerceIn(0.06f, 1f) else 0.04f
    Box(
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight(safeFraction)
            .clip(RoundedCornerShape(topStart = 1.5.dp, topEnd = 1.5.dp))
            .background(if (fraction > 0f) color else emptyColor),
    )
}

@Composable
private fun GatewayTrendLegend(
    label: String,
    color: Color,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .width(7.dp)
                .height(7.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(color),
        )
        Text(
            text = label,
            fontSize = 10.5.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

@Composable
private fun GatewayUsageMetric(
    label: String,
    value: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Text(
            text = value,
            style = MiuixTheme.textStyles.title4.copy(
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                fontFeatureSettings = "tnum",
            ),
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            fontSize = 11.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GatewayConfigTransferCard(
    onExport: () -> Unit,
    onImport: () -> Unit,
) {
    DshSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentPadding = PaddingValues(14.dp),
    ) {
        DshCardHeader(title = "配置导入 / 导出")
        Text(
            text = "导出会抹掉所有静态 API Key 与入站访问密钥，可直接贴到 issue 或分享给他人；" +
                "导入会整体替换当前监听、共享、鉴权与渠道池配置，并在成功后平滑重载网关。",
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(9.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DshTagBadge(
                text = "脱敏导出配置",
                color = MiuixTheme.colorScheme.primary,
                onClick = onExport,
            )
            DshTagBadge(
                text = "导入配置",
                color = DshPalette.blue(),
                onClick = onImport,
            )
        }
    }
}

@Composable
private fun GatewayEmptyGroupsCard(onAddGroup: () -> Unit) {
    DshSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentPadding = PaddingValues(16.dp),
    ) {
        Icon(
            painter = rememberSymbolPainter(MiuixIcons.Symbol.Router),
            contentDescription = null,
            modifier = Modifier.size(32.dp),
            tint = MiuixTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "还没有渠道分组",
            style = MiuixTheme.textStyles.body1.copy(fontWeight = FontWeight.SemiBold),
            color = MiuixTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "先创建一个虚拟模型名（例如 magpie-auto），再向分组内添加上游节点。" +
                "对话时把模型 ID 填成这个虚拟模型名即可，网关会按策略自动调度。",
            fontSize = 12.5.sp,
            lineHeight = 18.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.height(12.dp))
        DshTagBadge(
            text = "新增渠道分组",
            color = MiuixTheme.colorScheme.primary,
            icon = MiuixIcons.Symbol.Add,
            onClick = onAddGroup,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GatewayGroupCard(
    group: GatewayRouteGroup,
    nowMs: Long,
    probeResults: Map<String, GatewayNodeProbeResult>,
    probingNodeIds: Set<String>,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onAddNode: () -> Unit,
    onToggleNode: (String, Boolean) -> Unit,
    onClearCooldown: (String) -> Unit,
    onProbeNode: (String) -> Unit,
    onDeleteNode: (String) -> Unit,
) {
    val strategyLabel = when (group.strategy) {
        GATEWAY_STRATEGY_ROUND_ROBIN -> "轮询 round_robin"
        GATEWAY_STRATEGY_WEIGHTED -> "加权轮询 weighted"
        else -> "故障转移 failover"
    }
    val strategyColor = when (group.strategy) {
        GATEWAY_STRATEGY_ROUND_ROBIN -> DshPalette.purple()
        GATEWAY_STRATEGY_WEIGHTED -> DshPalette.green()
        else -> DshPalette.blue()
    }
    val overrideSummary = buildList {
        group.overrideTemperature?.let { add("Temperature=$it") }
        group.overrideMaxTokens?.let { add("MaxTokens=$it") }
        group.overrideReasoningEffort?.takeIf { it.isNotBlank() }?.let { add("ReasoningEffort=$it") }
    }.joinToString(" · ")
    DshSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentPadding = PaddingValues(14.dp),
    ) {
        DshCardHeader(
            title = group.virtualModel,
            trailing = {
                DshTagBadge(
                    text = strategyLabel,
                    color = strategyColor,
                )
            },
        )
        Text(
            text = "${group.nodes.size} 个上游节点",
            fontSize = 11.5.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        if (group.modelAliases.isNotEmpty()) {
            Spacer(Modifier.height(3.dp))
            Text(
                text = "别名：${group.modelAliases.joinToString(", ")}",
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (overrideSummary.isNotEmpty()) {
            Spacer(Modifier.height(3.dp))
            Text(
                text = "参数覆写：$overrideSummary",
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(9.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DshTagBadge(
                text = "编辑分组",
                color = MiuixTheme.colorScheme.primary,
                onClick = onEdit,
            )
            DshTagBadge(
                text = "添加节点",
                color = DshPalette.blue(),
                onClick = onAddNode,
            )
            DshTagBadge(
                text = "删除分组",
                color = DshPalette.red(),
                onClick = onDelete,
            )
        }
        if (group.nodes.isEmpty()) {
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Router),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "该分组还没有节点，添加后才会参与调度。",
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        } else {
            group.nodes.forEach { node ->
                Spacer(Modifier.height(10.dp))
                GatewayNodeRow(
                    node = node,
                    nowMs = nowMs,
                    probeResult = probeResults[node.id],
                    probing = node.id in probingNodeIds,
                    onProbe = { onProbeNode(node.id) },
                    onToggleEnabled = { enabled -> onToggleNode(node.id, enabled) },
                    onClearCooldown = { onClearCooldown(node.id) },
                    onDelete = { onDeleteNode(node.id) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GatewayNodeRow(
    node: GatewayUpstreamNode,
    nowMs: Long,
    probeResult: GatewayNodeProbeResult?,
    probing: Boolean,
    onProbe: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onClearCooldown: () -> Unit,
    onDelete: () -> Unit,
) {
    val circuit = LocalGatewayRepository.circuitSnapshot(node.id, nowMs)
    val coolingDown = circuit.state == GatewayCircuitState.OPEN
    val halfOpen = circuit.state == GatewayCircuitState.HALF_OPEN
    val stateLabel = when {
        !node.enabled -> "已停用"
        coolingDown -> "熔断中"
        halfOpen -> "半开探测"
        else -> "可用"
    }
    val stateColor = when {
        !node.enabled -> MiuixTheme.colorScheme.onSurfaceVariantSummary
        coolingDown || halfOpen -> DshPalette.orange()
        else -> DshPalette.green()
    }
    val stateIcon = when {
        !node.enabled -> MiuixIcons.Symbol.Waiting
        coolingDown -> MiuixIcons.Symbol.Error2
        halfOpen -> MiuixIcons.Symbol.Waiting
        else -> MiuixIcons.Symbol.Ok
    }
    val circuitDetail = when {
        circuit.state == GatewayCircuitState.CLOSED -> null
        circuit.cooldownRemainingMs > 0L ->
            "剩余 ${(circuit.cooldownRemainingMs + 999L) / 1000L}s"
        circuit.consecutiveFailures > 0 -> "连续失败 ${circuit.consecutiveFailures}"
        else -> null
    }
    val quota = LocalGatewayQuotaTracker.snapshot(node.id)
    val quotaExhausted = quota?.let { it.isRequestsExhausted(nowMs) || it.isTokensExhausted(nowMs) } == true
    val retryAfterActive = quota?.isRetryAfterActive(nowMs) == true
    val quotaDepleted = quota?.isDepleted(nowMs) == true
    val limitSummary = buildList {
        add("权重 ${node.weight}")
        if (node.maxQps > 0) add("QPS≤${node.maxQps}")
        if (node.maxConcurrent > 0) add("并发≤${node.maxConcurrent}")
    }.joinToString(" · ")
    val quotaSummary = quota?.let { snapshot ->
        buildList {
            snapshot.remainingRequests?.let { remaining ->
                val limit = snapshot.limitRequests
                add(if (limit != null) "请求 $remaining/$limit" else "请求剩余 $remaining")
            }
            snapshot.remainingTokens?.let { remaining ->
                val limit = snapshot.limitTokens
                add(if (limit != null) "Token $remaining/$limit" else "Token 剩余 $remaining")
            }
        }.joinToString(" · ")
    }.orEmpty()
    val quotaText = when {
        quotaSummary.isNotBlank() && quotaDepleted -> "配额：$quotaSummary（受限）"
        quotaSummary.isNotBlank() -> "配额：$quotaSummary"
        quotaDepleted -> "配额：上游限流冷却中"
        else -> null
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(MiuixTheme.colorScheme.surfaceContainerHigh)
            .padding(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = node.name,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "${node.protocol} / ${node.modelId} · 优先级 ${node.priority}",
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Switch(
                checked = node.enabled,
                onCheckedChange = onToggleEnabled,
            )
        }
        Spacer(Modifier.height(7.dp))
        // 只读状态信息：状态 / 熔断 / 鉴权 / 配额 / 探活结果，单独换行避免与操作按钮挤成一团。
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DshTagBadge(
                text = stateLabel,
                color = stateColor,
                selected = coolingDown || halfOpen,
                icon = stateIcon,
            )
            if (circuitDetail != null) {
                DshTagBadge(
                    text = circuitDetail,
                    color = DshPalette.orange(),
                    selected = coolingDown || halfOpen,
                )
            }
            if (node.authMode.isNotBlank()) {
                DshTagBadge(
                    text = gatewayAuthModeLabel(node.authMode),
                    color = DshPalette.orange(),
                    selected = true,
                )
            } else {
                DshTagBadge(
                    text = if (node.apiKey.isBlank()) "未配置 Key" else "Key 已配置",
                    color = if (node.apiKey.isBlank()) DshPalette.red() else DshPalette.cyan(),
                )
            }
            if (quotaExhausted) {
                DshTagBadge(text = "配额已耗尽", color = DshPalette.red(), selected = true)
            } else if (retryAfterActive) {
                DshTagBadge(text = "限流冷却中", color = DshPalette.orange(), selected = true)
            }
            if (probeResult != null) {
                DshTagBadge(
                    text = if (probeResult.ok) {
                        "${probeResult.latencyMs}ms · HTTP ${probeResult.statusCode}"
                    } else if (probeResult.statusCode > 0) {
                        "探活失败 · HTTP ${probeResult.statusCode}"
                    } else {
                        "探活失败 · ${probeResult.latencyMs}ms"
                    },
                    color = if (probeResult.ok) DshPalette.green() else DshPalette.red(),
                    selected = probeResult.ok,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        // 操作按钮：探活 / 清除冷却 / 删除，独立一行。
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DshTagBadge(
                text = when {
                    probing -> "探活中…"
                    !node.enabled -> "启用后可探活"
                    else -> "探活测试"
                },
                color = DshPalette.blue(),
                icon = MiuixIcons.Symbol.Search,
                onClick = if (probing || !node.enabled) null else onProbe,
            )
            if (circuit.state != GatewayCircuitState.CLOSED) {
                DshTagBadge(
                    text = "清除冷却",
                    color = DshPalette.orange(),
                    icon = MiuixIcons.Symbol.Refresh,
                    onClick = onClearCooldown,
                )
            }
            DshTagBadge(
                text = "删除节点",
                color = DshPalette.red(),
                icon = MiuixIcons.Symbol.Delete,
                onClick = onDelete,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = limitSummary,
            fontSize = 11.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (quotaText != null) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = quotaText,
                fontSize = 11.sp,
                color = if (quotaDepleted) {
                    DshPalette.red()
                } else {
                    MiuixTheme.colorScheme.onSurfaceVariantSummary
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = node.baseUrl,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        probeResult?.takeIf { !it.ok }?.errorMessage?.takeIf { it.isNotBlank() }?.let { message ->
            Spacer(Modifier.height(3.dp))
            Text(
                text = "探活：$message",
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = DshPalette.red(),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun GatewayLogsCard(
    logs: List<GatewayRequestLog>,
    onClear: () -> Unit,
    onSelectLog: (GatewayRequestLog) -> Unit,
) {
    val isDark = DshPalette.isDark()
    DshSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentPadding = PaddingValues(14.dp),
    ) {
        DshCardHeader(
            title = "最近请求",
            trailing = {
                DshTagBadge(
                    text = "清空日志",
                    color = DshPalette.red(),
                    onClick = onClear,
                )
            },
        )
        Text(
            text = "仅保存在内存中，最多保留 ${LocalGatewayRepository.MAX_LOG_ENTRIES} 条；点击任意记录查看 Token 与审计摘要",
            fontSize = 11.5.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        if (logs.isEmpty()) {
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Notes),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "暂无请求记录。启动网关并在首页把模型 ID 指向虚拟模型后，这里会实时显示调度流水。",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        } else {
            logs.asReversed().forEach { log ->
                Spacer(Modifier.height(8.dp))
                GatewayLogRow(
                    log = log,
                    isDark = isDark,
                    onClick = { onSelectLog(log) },
                )
            }
        }
    }
}

@Composable
private fun GatewayLogRow(
    log: GatewayRequestLog,
    isDark: Boolean,
    onClick: () -> Unit,
) {
    val statusColor = when (log.statusCode) {
        in 200..299 -> DshPalette.green()
        in 400..599 -> DshPalette.red()
        else -> DshPalette.orange()
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (isDark) {
                    MiuixTheme.colorScheme.surfaceContainerHigh
                } else {
                    MiuixTheme.colorScheme.surfaceContainer
                },
            )
            .clickable(onClick = onClick)
            .padding(9.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = formatGatewayLogTime(log.timestampMs),
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.width(7.dp))
            DshTagBadge(text = "HTTP ${log.statusCode}", color = statusColor)
            Spacer(Modifier.width(7.dp))
            Text(
                text = "${log.elapsedMs} ms",
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            if (log.isFailover) {
                Spacer(Modifier.width(7.dp))
                DshTagBadge(text = "Failover", color = DshPalette.orange())
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = "${log.virtualModel} -> ${log.targetNodeName}",
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = "${log.method} ${log.path}",
            fontSize = 10.5.sp,
            fontFamily = FontFamily.Monospace,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (log.promptTokens > 0 || log.completionTokens > 0 || log.estimatedUsd > 0.0) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = "Token ${log.promptTokens}/${log.completionTokens} · ${formatGatewayUsd(log.estimatedUsd)}",
                fontSize = 10.5.sp,
                fontFamily = FontFamily.Monospace,
                color = DshPalette.cyan(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        log.errorMessage?.takeIf { it.isNotBlank() }?.let { error ->
            Spacer(Modifier.height(3.dp))
            Text(
                text = error,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                color = DshPalette.red(),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 请求日志审计详情：Token / 估算费用与（可选的）请求、响应正文摘要。
 *
 * 正文片段只在 [LocalGatewayConfig.captureAuditBody] 打开时由服务端写入，
 * 因此这里对缺失片段给出明确提示，而不是展示空白。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GatewayLogDetailDialog(
    log: GatewayRequestLog,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        DshSurfaceCard(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 640.dp)
                .padding(horizontal = 12.dp),
            contentPadding = PaddingValues(16.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "请求审计详情",
                    style = MiuixTheme.textStyles.body1.copy(fontWeight = FontWeight.SemiBold),
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Text(
                    text = formatGatewayLogDateTime(log.timestampMs),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    DshTagBadge(
                        text = "HTTP ${log.statusCode}",
                        color = when (log.statusCode) {
                            in 200..299 -> DshPalette.green()
                            in 400..599 -> DshPalette.red()
                            else -> DshPalette.orange()
                        },
                    )
                    DshTagBadge(text = "${log.elapsedMs} ms", color = DshPalette.blue())
                    if (log.isFailover) {
                        DshTagBadge(text = "Failover", color = DshPalette.orange())
                    }
                }
                GatewayLogDetailLine("虚拟模型", log.virtualModel)
                GatewayLogDetailLine("命中节点", log.targetNodeName)
                GatewayLogDetailLine("请求", "${log.method} ${log.path}")
                Text(
                    text = "Token 与费用",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GatewayUsageMetric(
                        label = "输入 Token",
                        value = log.promptTokens.toString(),
                        color = DshPalette.cyan(),
                        modifier = Modifier.weight(1f),
                    )
                    GatewayUsageMetric(
                        label = "输出 Token",
                        value = log.completionTokens.toString(),
                        color = DshPalette.green(),
                        modifier = Modifier.weight(1f),
                    )
                }
                Text(
                    text = "promptTokens / completionTokens 来自上游 usage；estimatedUsd 按本地模型定价估算。",
                    fontSize = 10.5.sp,
                    lineHeight = 15.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "估算费用（estimatedUsd）",
                        fontSize = 11.5.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = formatGatewayUsd(log.estimatedUsd),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                        color = DshPalette.orange(),
                    )
                }
                log.errorMessage?.takeIf { it.isNotBlank() }?.let { error ->
                    Text(
                        text = "错误：$error",
                        fontSize = 11.5.sp,
                        lineHeight = 17.sp,
                        color = DshPalette.red(),
                    )
                }
                log.requestSnippet?.takeIf { it.isNotBlank() }?.let { snippet ->
                    Text(
                        text = "请求摘要（requestSnippet）",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = snippet,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                log.responseSnippet?.takeIf { it.isNotBlank() }?.let { snippet ->
                    Text(
                        text = "响应摘要（responseSnippet）",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = snippet,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                if (log.requestSnippet.isNullOrBlank() && log.responseSnippet.isNullOrBlank()) {
                    Text(
                        text = "当前没有正文摘要：请到「监听、共享与审计」开启「请求审计摘要抓包」后重试。",
                        fontSize = 11.5.sp,
                        lineHeight = 17.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    DshTagBadge(
                        text = "关闭",
                        color = MiuixTheme.colorScheme.primary,
                        onClick = onDismiss,
                    )
                }
            }
        }
    }
}

@Composable
private fun GatewayLogDetailLine(label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = value,
            fontSize = 11.5.sp,
            fontFamily = FontFamily.Monospace,
            color = MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun GatewayConfigImportDialog(
    busy: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onImport: (String) -> Unit,
) {
    var rawText by remember { mutableStateOf("") }
    val rawState = rememberDraftTextFieldState(rawText) { rawText = it }

    Dialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        DshSurfaceCard(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 620.dp)
                .padding(horizontal = 12.dp),
            contentPadding = PaddingValues(16.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "导入网关配置",
                    style = MiuixTheme.textStyles.body1.copy(fontWeight = FontWeight.SemiBold),
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Text(
                    text = "粘贴由「脱敏导出配置」得到的 JSON。导入会整体替换当前监听、共享、鉴权与渠道池配置，" +
                        "并在成功后平滑重载网关。",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                TextField(
                    state = rawState,
                    lineLimits = TextFieldLineLimits.MultiLine(
                        minHeightInLines = 6,
                        maxHeightInLines = 10,
                    ),
                    label = "配置 JSON",
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                errorMessage?.let { message ->
                    Text(
                        text = message,
                        fontSize = 11.5.sp,
                        lineHeight = 17.sp,
                        color = DshPalette.red(),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DshTagBadge(
                        text = "取消",
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        onClick = if (busy) null else onDismiss,
                    )
                    Spacer(Modifier.width(8.dp))
                    DshTagBadge(
                        text = if (busy) "导入中…" else "确认导入",
                        color = MiuixTheme.colorScheme.primary,
                        onClick = if (busy) {
                            null
                        } else {
                            { onImport(rawText.trim()) }
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GatewayGroupEditorDialog(
    initial: GatewayRouteGroup?,
    existingVirtualModels: Set<String>,
    onDismiss: () -> Unit,
    onSave: (GatewayRouteGroup) -> Unit,
) {
    val editing = initial != null
    var virtualModel by remember(initial) { mutableStateOf(initial?.virtualModel.orEmpty()) }
    var strategy by remember(initial) { mutableStateOf(initial?.strategy ?: GATEWAY_STRATEGY_FAILOVER) }
    var aliasesText by remember(initial) {
        mutableStateOf(initial?.modelAliases?.joinToString(", ").orEmpty())
    }
    var overrideTemperatureText by remember(initial) {
        mutableStateOf(initial?.overrideTemperature?.let { it.toString() } ?: "")
    }
    var overrideMaxTokensText by remember(initial) {
        mutableStateOf(initial?.overrideMaxTokens?.let { it.toString() } ?: "")
    }
    var overrideReasoningEffortText by remember(initial) {
        mutableStateOf(initial?.overrideReasoningEffort.orEmpty())
    }
    var validationMessage by remember(initial) { mutableStateOf<String?>(null) }
    val modelState = rememberDraftTextFieldState(virtualModel) { virtualModel = it }
    val aliasesState = rememberDraftTextFieldState(aliasesText) { aliasesText = it }
    val overrideTemperatureState =
        rememberDraftTextFieldState(overrideTemperatureText) { overrideTemperatureText = it }
    val overrideMaxTokensState =
        rememberDraftTextFieldState(overrideMaxTokensText) { overrideMaxTokensText = it }
    val overrideReasoningEffortState =
        rememberDraftTextFieldState(overrideReasoningEffortText) { overrideReasoningEffortText = it }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        DshSurfaceCard(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 540.dp)
                .padding(horizontal = 12.dp),
            contentPadding = PaddingValues(16.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = if (editing) "编辑渠道分组" else "新增渠道分组",
                    style = MiuixTheme.textStyles.body1.copy(fontWeight = FontWeight.SemiBold),
                    color = MiuixTheme.colorScheme.onSurface,
                )
                Text(
                    text = "虚拟模型名是暴露给对话的模型 ID；同一分组内的节点会按优先级和策略调度。",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                TextField(
                    state = modelState,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    label = "虚拟模型名（如 magpie-auto）",
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "调度策略",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    DshTagBadge(
                        text = "故障转移 failover",
                        color = DshPalette.blue(),
                        selected = strategy == GATEWAY_STRATEGY_FAILOVER,
                        onClick = { strategy = GATEWAY_STRATEGY_FAILOVER },
                    )
                    DshTagBadge(
                        text = "轮询 round_robin",
                        color = DshPalette.purple(),
                        selected = strategy == GATEWAY_STRATEGY_ROUND_ROBIN,
                        onClick = { strategy = GATEWAY_STRATEGY_ROUND_ROBIN },
                    )
                    DshTagBadge(
                        text = "加权轮询 weighted",
                        color = DshPalette.green(),
                        selected = strategy == GATEWAY_STRATEGY_WEIGHTED,
                        onClick = { strategy = GATEWAY_STRATEGY_WEIGHTED },
                    )
                }
                Text(
                    text = when (strategy) {
                        GATEWAY_STRATEGY_ROUND_ROBIN ->
                            "轮询：在可用节点之间依次轮转请求起点。"
                        GATEWAY_STRATEGY_WEIGHTED ->
                            "加权轮询：按节点权重做平滑加权轮询，权重越大被选中的比例越高。"
                        else ->
                            "故障转移：按优先级顺序尝试，失败节点进入冷却后自动跳过。"
                    },
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Text(
                    text = "通配符 / 别名（逗号分隔）",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                TextField(
                    state = aliasesState,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    label = "modelAliases（如 claude-*, gpt-4o-mini）",
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "别名与虚拟模型名一起参与路由匹配；含 * 的模式按最长前缀优先，单个 * 作为兜底。",
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Text(
                    text = "参数覆写（留空表示不覆写）",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onSurface,
                )
                TextField(
                    state = overrideTemperatureState,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    label = "Temperature（0-2，如 0.7）",
                    modifier = Modifier.fillMaxWidth(),
                )
                TextField(
                    state = overrideMaxTokensState,
                    inputTransformation = DecimalDigits,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    label = "MaxTokens（正整数）",
                    modifier = Modifier.fillMaxWidth(),
                )
                TextField(
                    state = overrideReasoningEffortState,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    label = "ReasoningEffort（如 low / medium / high）",
                    modifier = Modifier.fillMaxWidth(),
                )
                validationMessage?.let { message ->
                    Text(
                        text = message,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = DshPalette.red(),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DshTagBadge(
                        text = "取消",
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        onClick = onDismiss,
                    )
                    Spacer(Modifier.width(8.dp))
                    DshTagBadge(
                        text = "保存分组",
                        color = MiuixTheme.colorScheme.primary,
                        onClick = {
                            val normalized = virtualModel.trim()
                            val aliases = aliasesText
                                .split(',', '，')
                                .map { it.trim() }
                                .filter { it.isNotBlank() }
                                .distinct()
                            val temperatureRaw = overrideTemperatureText.trim()
                            val maxTokensRaw = overrideMaxTokensText.trim()
                            val effortRaw = overrideReasoningEffortText.trim()
                            val parsedTemperature = temperatureRaw
                                .takeIf { it.isNotEmpty() }
                                ?.toDoubleOrNull()
                            val parsedMaxTokens = maxTokensRaw
                                .takeIf { it.isNotEmpty() }
                                ?.toIntOrNull()
                            val error = when {
                                normalized.isBlank() -> "请填写虚拟模型名"
                                normalized.length > 80 -> "虚拟模型名最长 80 个字符"
                                normalized.any { it.isWhitespace() } -> "虚拟模型名不能包含空白"
                                normalized in existingVirtualModels -> "该虚拟模型名已存在"
                                aliases.any { it.length > 80 } -> "别名最长 80 个字符"
                                aliases.any { alias -> alias.any { it.isWhitespace() } } ->
                                    "别名不能包含空白"
                                temperatureRaw.isNotEmpty() &&
                                    (parsedTemperature == null ||
                                        !parsedTemperature.isFinite() ||
                                        parsedTemperature !in 0.0..2.0) ->
                                    "Temperature 需为 0-2 之间的数字"
                                maxTokensRaw.isNotEmpty() &&
                                    (parsedMaxTokens == null || parsedMaxTokens <= 0) ->
                                    "MaxTokens 需为正整数"
                                effortRaw.any { it.isWhitespace() } ->
                                    "ReasoningEffort 不能包含空白"
                                else -> null
                            }
                            if (error != null) {
                                validationMessage = error
                            } else {
                                validationMessage = null
                                onSave(
                                    GatewayRouteGroup(
                                        virtualModel = normalized,
                                        strategy = strategy,
                                        modelAliases = aliases,
                                        overrideTemperature = parsedTemperature,
                                        overrideMaxTokens = parsedMaxTokens,
                                        overrideReasoningEffort = effortRaw.ifEmpty { null },
                                    ),
                                )
                            }
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GatewayNodeEditorDialog(
    groupName: String,
    onDismiss: () -> Unit,
    onAdd: (GatewayUpstreamNode) -> Unit,
    onBulkAdd: (List<GatewayUpstreamNode>) -> Unit,
) {
    var showImport by remember { mutableStateOf(false) }
    var importableProviders by remember { mutableStateOf(emptyList<ProviderSetting>()) }
    var importLoading by remember { mutableStateOf(true) }
    var name by remember { mutableStateOf("") }
    var baseUrl by remember { mutableStateOf("") }
    var apiKey by remember { mutableStateOf("") }
    var authMode by remember { mutableStateOf("") }
    var modelId by remember { mutableStateOf("") }
    var protocol by remember { mutableStateOf(GATEWAY_PROTOCOL_OPENAI) }
    var priorityText by remember { mutableStateOf("0") }
    var weightText by remember { mutableStateOf("1") }
    var maxQpsText by remember { mutableStateOf("0") }
    var maxConcurrentText by remember { mutableStateOf("0") }
    var validationMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        importableProviders = withContext(Dispatchers.IO) {
            runCatching { ProviderRepository.allProviders() }.getOrDefault(emptyList())
        }.filter {
            it.isEnabled &&
                (it.apiKey.isNotBlank() || it.isOAuth()) &&
                it.id != BuiltinProviders.LOCAL_GATEWAY_ID &&
                it.models.any { model -> model.isEnabled }
        }
        importLoading = false
    }

    val nameState = rememberDraftTextFieldState(name) { name = it }
    val baseUrlState = rememberDraftTextFieldState(baseUrl) { baseUrl = it }
    val apiKeyState = rememberDraftTextFieldState(apiKey) { apiKey = it }
    val modelIdState = rememberDraftTextFieldState(modelId) { modelId = it }
    val priorityState = rememberDraftTextFieldState(priorityText) { priorityText = it }
    val weightState = rememberDraftTextFieldState(weightText) { weightText = it }
    val maxQpsState = rememberDraftTextFieldState(maxQpsText) { maxQpsText = it }
    val maxConcurrentState = rememberDraftTextFieldState(maxConcurrentText) { maxConcurrentText = it }

    val fillFromProvider: (ProviderSetting, Model) -> Unit = { provider, model ->
        val oauth = provider.isOAuth()
        name = "${provider.name} · ${model.displayName.ifBlank { model.modelId }}"
        baseUrl = provider.baseUrl
        apiKey = if (oauth) provider.id else provider.apiKey
        authMode = if (oauth) provider.authMode else ""
        modelId = model.modelId
        protocol = gatewayProtocolForProvider(provider)
        priorityText = "0"
        weightText = "1"
        maxQpsText = "0"
        maxConcurrentText = "0"
        validationMessage = null
        showImport = false
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        DshSurfaceCard(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 660.dp)
                .padding(horizontal = 12.dp),
            contentPadding = PaddingValues(16.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "向「$groupName」添加上游节点",
                    style = MiuixTheme.textStyles.body1.copy(fontWeight = FontWeight.SemiBold),
                    color = MiuixTheme.colorScheme.onSurface,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    DshTagBadge(
                        text = "手动填写",
                        color = MiuixTheme.colorScheme.primary,
                        selected = !showImport,
                        onClick = { showImport = false },
                    )
                    DshTagBadge(
                        text = "从已有 Provider 导入",
                        color = DshPalette.blue(),
                        selected = showImport,
                        onClick = { showImport = true },
                    )
                }

                if (showImport) {
                    if (importLoading) {
                        Text(
                            text = "正在读取已启用的 Provider…",
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    } else if (importableProviders.isEmpty()) {
                        Text(
                            text = "没有可导入的 Provider。请先在「模型服务」中启用一个渠道并填写 API Key 或完成 OAuth 登录。",
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    } else {
                        Text(
                            text = "点选模型会自动填充下方表单；也可以一次把全部模型加入当前分组。",
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        importableProviders.forEach { provider ->
                            val enabledModels = provider.models.filter { it.isEnabled }
                            if (enabledModels.isNotEmpty()) {
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = buildString {
                                        append(provider.name)
                                        when {
                                            provider.isOAuth() -> append(" · OAuth")
                                            provider is AnthropicProviderSetting -> append(" · Anthropic")
                                            provider.isGeminiProvider() -> append(" · Gemini")
                                        }
                                    },
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MiuixTheme.colorScheme.onSurface,
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    enabledModels.forEach { model ->
                                        DshTagBadge(
                                            text = model.displayName.ifBlank { model.modelId },
                                            color = when {
                                                provider.isOAuth() -> DshPalette.orange()
                                                provider is AnthropicProviderSetting -> DshPalette.purple()
                                                provider.isGeminiProvider() -> DshPalette.green()
                                                else -> DshPalette.blue()
                                            },
                                            onClick = { fillFromProvider(provider, model) },
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        DshTagBadge(
                            text = "全部加入分组",
                            color = DshPalette.green(),
                            onClick = { onBulkAdd(importableGatewayNodes(importableProviders)) },
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        DshTagBadge(
                            text = "取消",
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            onClick = onDismiss,
                        )
                    }
                } else {
                    TextField(
                        state = nameState,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        label = "节点名称",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextField(
                        state = baseUrlState,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        label = "BaseUrl（如 https://api.openai.com/v1）",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextField(
                        state = apiKeyState,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        label = if (authMode.isNotBlank()) {
                            "Provider ID（OAuth 凭证自动复用）"
                        } else {
                            "ApiKey（仅保存在本机配置）"
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (authMode.isNotBlank()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "OAuth 导入：${gatewayAuthModeLabel(authMode)}（运行时复用登录凭证，不落盘 Token）",
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp,
                                color = DshPalette.orange(),
                                modifier = Modifier.weight(1f),
                            )
                            Spacer(Modifier.width(6.dp))
                            DshTagBadge(
                                text = "改为静态 Key",
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                onClick = {
                                    authMode = ""
                                    apiKey = ""
                                },
                            )
                        }
                    }
                    TextField(
                        state = modelIdState,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        label = "上游 ModelId",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = "协议",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MiuixTheme.colorScheme.onSurface,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        DshTagBadge(
                            text = "OpenAI 兼容",
                            color = DshPalette.blue(),
                            selected = protocol == GATEWAY_PROTOCOL_OPENAI,
                            onClick = { protocol = GATEWAY_PROTOCOL_OPENAI },
                        )
                        DshTagBadge(
                            text = "Anthropic Messages",
                            color = DshPalette.purple(),
                            selected = protocol == GATEWAY_PROTOCOL_ANTHROPIC,
                            onClick = { protocol = GATEWAY_PROTOCOL_ANTHROPIC },
                        )
                        DshTagBadge(
                            text = "Gemini",
                            color = DshPalette.green(),
                            selected = protocol == GATEWAY_PROTOCOL_GEMINI,
                            onClick = { protocol = GATEWAY_PROTOCOL_GEMINI },
                        )
                    }
                    TextField(
                        state = priorityState,
                        inputTransformation = DecimalDigits,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        label = "优先级（越小越先尝试）",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextField(
                        state = weightState,
                        inputTransformation = DecimalDigits,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        label = "权重 weight（默认 1，加权轮询下越大越常被选中）",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextField(
                        state = maxQpsState,
                        inputTransformation = DecimalDigits,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        label = "每秒请求上限 maxQps（0=不限）",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    TextField(
                        state = maxConcurrentState,
                        inputTransformation = DecimalDigits,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        label = "最大并发 maxConcurrent（0=不限）",
                        modifier = Modifier.fillMaxWidth(),
                    )
                    validationMessage?.let { message ->
                        Text(
                            text = message,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = DshPalette.red(),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DshTagBadge(
                            text = "取消",
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            onClick = onDismiss,
                        )
                        Spacer(Modifier.width(8.dp))
                        DshTagBadge(
                            text = "添加节点",
                            color = MiuixTheme.colorScheme.primary,
                            onClick = {
                                val normalizedBaseUrl = baseUrl.trim()
                                val weight = weightText.trim().ifBlank { "1" }.toIntOrNull()
                                val maxQps = maxQpsText.trim().ifBlank { "0" }.toIntOrNull()
                                val maxConcurrent = maxConcurrentText.trim().ifBlank { "0" }.toIntOrNull()
                                val error = when {
                                    name.isBlank() -> "请填写节点名称"
                                    normalizedBaseUrl.isBlank() -> "请填写 BaseUrl"
                                    !normalizedBaseUrl.startsWith("http://") &&
                                        !normalizedBaseUrl.startsWith("https://") ->
                                        "BaseUrl 需以 http:// 或 https:// 开头"
                                    modelId.isBlank() -> "请填写上游 ModelId"
                                    weight == null || weight !in 0..10_000 ->
                                        "权重需为 0-10000 的整数"
                                    maxQps == null || maxQps < 0 ->
                                        "maxQps 需为不小于 0 的整数（0=不限）"
                                    maxConcurrent == null || maxConcurrent < 0 ->
                                        "maxConcurrent 需为不小于 0 的整数（0=不限）"
                                    else -> null
                                }
                                if (error != null) {
                                    validationMessage = error
                                } else {
                                    validationMessage = null
                                    onAdd(
                                        GatewayUpstreamNode(
                                            id = ProviderRepository.newId(),
                                            name = name.trim(),
                                            baseUrl = normalizedBaseUrl,
                                            apiKey = apiKey.trim(),
                                            modelId = modelId.trim(),
                                            protocol = protocol,
                                            enabled = true,
                                            priority = priorityText.trim()
                                                .ifBlank { "0" }
                                                .toIntOrNull() ?: 0,
                                            authMode = authMode.trim(),
                                            weight = weight ?: 1,
                                            maxQps = maxQps ?: 0,
                                            maxConcurrent = maxConcurrent ?: 0,
                                        ),
                                    )
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

private fun openWorkBuddyAuthBrowser(context: Context, pending: WorkBuddyPendingAuth): Boolean =
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(pending.authUrl)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }.isSuccess

private fun formatWorkBuddyTokenExpiry(expiresAtMs: Long, nowMs: Long): String {
    if (expiresAtMs <= 0L) return "Token 有效期未知"
    if (expiresAtMs <= nowMs) return "Token 已过期"
    val remainingMinutes = (expiresAtMs - nowMs) / 60_000L
    return when {
        remainingMinutes >= 24 * 60 -> "Token 剩余 ${remainingMinutes / (24 * 60)} 天"
        remainingMinutes >= 60 -> "Token 剩余 ${remainingMinutes / 60} 小时"
        remainingMinutes >= 1 -> "Token 剩余 $remainingMinutes 分钟"
        else -> "Token 即将过期"
    }
}

private fun formatGatewayLogTime(timestampMs: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(timestampMs))

private fun formatGatewayLogDateTime(timestampMs: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(timestampMs))

/** 估算费用展示：固定 4 位小数，负值 / NaN 统一按 0 处理，避免出现 `$NaN`。 */
private fun formatGatewayUsd(value: Double): String {
    val safe = if (value.isFinite() && value > 0.0) value else 0.0
    return "$" + String.format(Locale.US, "%.4f", safe)
}

/** Token / 请求计数的紧凑展示：万级以上折算为 K / M，避免摘要卡被长数字撑破。 */
private fun formatGatewayCount(value: Long): String {
    val safe = value.coerceAtLeast(0L)
    return when {
        safe >= 1_000_000L -> String.format(Locale.US, "%.2fM", safe / 1_000_000.0)
        safe >= 10_000L -> String.format(Locale.US, "%.1fK", safe / 1_000.0)
        else -> safe.toString()
    }
}
