package io.github.mangi.eta.ui.screens.settings

import android.content.ClipData
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.mangi.eta.agent.gateway.GatewayRequestLog
import io.github.mangi.eta.agent.gateway.GatewayRouteGroup
import io.github.mangi.eta.agent.gateway.GatewayUpstreamNode
import io.github.mangi.eta.agent.gateway.LocalGatewayConfig
import io.github.mangi.eta.agent.gateway.LocalGatewayHost
import io.github.mangi.eta.agent.gateway.LocalGatewayRepository
import io.github.mangi.eta.agent.gateway.LocalGatewayRuntimeStatus
import io.github.mangi.eta.data.model.AnthropicProviderSetting
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.provider.BuiltinProviders
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.ui.components.DecimalDigits
import io.github.mangi.eta.ui.components.DshCardHeader
import io.github.mangi.eta.ui.components.DshPalette
import io.github.mangi.eta.ui.components.DshSurfaceCard
import io.github.mangi.eta.ui.components.DshTagBadge
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.TopBarActionButton
import io.github.mangi.eta.ui.components.rememberDraftTextFieldState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.theme.MiuixTheme

private const val GATEWAY_STRATEGY_FAILOVER = "failover"
private const val GATEWAY_STRATEGY_ROUND_ROBIN = "round_robin"
private const val GATEWAY_PROTOCOL_OPENAI = "openai"
private const val GATEWAY_PROTOCOL_ANTHROPIC = "anthropic"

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
    }

    val status by LocalGatewayRepository.statusFlow.collectAsStateWithLifecycle()
    val config by LocalGatewayRepository.configFlow.collectAsStateWithLifecycle()
    val logs by LocalGatewayRepository.logsFlow.collectAsStateWithLifecycle()

    var showGroupEditor by remember { mutableStateOf(false) }
    var groupEditorIndex by remember { mutableStateOf<Int?>(null) }
    var showNodeEditor by remember { mutableStateOf(false) }
    var nodeEditorGroupIndex by remember { mutableStateOf<Int?>(null) }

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
    val saveGroup: (Int?, String, String) -> Unit = { index, virtualModel, strategy ->
        val current = latestConfig()
        val groups = current.groups.toMutableList()
        if (index == null) {
            groups += GatewayRouteGroup(virtualModel = virtualModel, strategy = strategy)
        } else if (index in groups.indices) {
            groups[index] = groups[index].copy(virtualModel = virtualModel, strategy = strategy)
        }
        LocalGatewayRepository.saveConfig(context, current.copy(groups = groups))
        Toast.makeText(context, "已保存分组「$virtualModel」", Toast.LENGTH_SHORT).show()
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
    val saveAutoStart: (Boolean) -> Unit = { checked ->
        val current = latestConfig()
        LocalGatewayRepository.saveConfig(context, current.copy(autoStart = checked))
    }
    val savePort: (Int) -> Unit = { port ->
        val current = latestConfig()
        LocalGatewayRepository.saveConfig(context, current.copy(preferredPort = port))
        Toast.makeText(
            context,
            "端口已保存为 $port，重启网关后生效",
            Toast.LENGTH_SHORT,
        ).show()
    }
    val saveCooldown: (Int) -> Unit = { seconds ->
        val current = latestConfig()
        LocalGatewayRepository.saveConfig(context, current.copy(cooldownSeconds = seconds))
        Toast.makeText(
            context,
            "冷却时间已保存为 $seconds 秒，重启网关后生效",
            Toast.LENGTH_SHORT,
        ).show()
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
                autoStart = config.autoStart,
                onStart = startGateway,
                onStop = stopGateway,
                onRestart = restartGateway,
                onCopyBaseUrl = copyBaseUrl,
                onAutoStartChange = saveAutoStart,
                onSyncToChatModels = syncToChatModels,
            )
        }
        item(key = "gateway_config") {
            GatewayConfigCard(
                config = config,
                onSavePort = savePort,
                onSaveCooldown = saveCooldown,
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
            )
        }
        item(key = "gateway_footer") {
            Text(
                text = "网关只监听 127.0.0.1，不会暴露到局域网；虚拟模型名可填入任意对话模型的自定义 ID。" +
                    "日志与冷却状态仅保存在内存中，重启 App 后归零。",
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
            onSave = { virtualModel, strategy ->
                saveGroup(groupEditorIndex, virtualModel, strategy)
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
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GatewayStatusCard(
    status: LocalGatewayRuntimeStatus,
    autoStart: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRestart: () -> Unit,
    onCopyBaseUrl: () -> Unit,
    onAutoStartChange: (Boolean) -> Unit,
    onSyncToChatModels: () -> Unit,
) {
    val runningColor = if (status.running) DshPalette.green() else MiuixTheme.colorScheme.onSurfaceVariantSummary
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
        }
        Spacer(Modifier.height(12.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DshTagBadge(
                text = "启动",
                color = DshPalette.green(),
                onClick = { if (!status.running) onStart() },
            )
            DshTagBadge(
                text = "停止",
                color = DshPalette.red(),
                onClick = { if (status.running) onStop() },
            )
            DshTagBadge(
                text = "重启",
                color = DshPalette.orange(),
                onClick = onRestart,
            )
            DshTagBadge(
                text = "一键同步到对话模型",
                color = MiuixTheme.colorScheme.primary,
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

@Composable
private fun GatewayConfigCard(
    config: LocalGatewayConfig,
    onSavePort: (Int) -> Unit,
    onSaveCooldown: (Int) -> Unit,
) {
    var portText by remember(config.preferredPort) {
        mutableStateOf(config.preferredPort.toString())
    }
    var cooldownText by remember(config.cooldownSeconds) {
        mutableStateOf(config.cooldownSeconds.toString())
    }
    var portError by remember { mutableStateOf<String?>(null) }
    var cooldownError by remember { mutableStateOf<String?>(null) }
    val portState = rememberDraftTextFieldState(portText) { portText = it }
    val cooldownState = rememberDraftTextFieldState(cooldownText) { cooldownText = it }

    DshSurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentPadding = PaddingValues(14.dp),
    ) {
        DshCardHeader(title = "监听与冷却")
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
                text = "端口被占用时会自动顺延；保存后需重启网关生效",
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
                            onSavePort(port)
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
                            onSaveCooldown(seconds)
                        }
                    }
                },
            )
        }
        cooldownError?.let { message ->
            Spacer(Modifier.height(4.dp))
            Text(text = message, fontSize = 11.5.sp, color = DshPalette.red())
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
            onClick = onAddGroup,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GatewayGroupCard(
    group: GatewayRouteGroup,
    nowMs: Long,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onAddNode: () -> Unit,
    onToggleNode: (String, Boolean) -> Unit,
    onClearCooldown: (String) -> Unit,
    onDeleteNode: (String) -> Unit,
) {
    val strategyColor = if (group.strategy == GATEWAY_STRATEGY_ROUND_ROBIN) {
        DshPalette.purple()
    } else {
        DshPalette.blue()
    }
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
                    text = if (group.strategy == GATEWAY_STRATEGY_ROUND_ROBIN) "轮询 round_robin" else "故障转移 failover",
                    color = strategyColor,
                )
            },
        )
        Text(
            text = "${group.nodes.size} 个上游节点",
            fontSize = 11.5.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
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
            Text(
                text = "该分组还没有节点，添加后才会参与调度。",
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        } else {
            group.nodes.forEach { node ->
                Spacer(Modifier.height(10.dp))
                GatewayNodeRow(
                    node = node,
                    nowMs = nowMs,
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
    onToggleEnabled: (Boolean) -> Unit,
    onClearCooldown: () -> Unit,
    onDelete: () -> Unit,
) {
    val coolingDown = LocalGatewayRepository.isNodeCoolingDown(node.id, nowMs)
    val stateLabel = when {
        !node.enabled -> "已停用"
        coolingDown -> "冷却中"
        else -> "可用"
    }
    val stateColor = when {
        !node.enabled -> MiuixTheme.colorScheme.onSurfaceVariantSummary
        coolingDown -> DshPalette.orange()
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
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DshTagBadge(text = stateLabel, color = stateColor, selected = coolingDown)
            DshTagBadge(
                text = if (node.apiKey.isBlank()) "未配置 Key" else "Key 已配置",
                color = if (node.apiKey.isBlank()) DshPalette.red() else DshPalette.cyan(),
            )
            if (coolingDown) {
                DshTagBadge(
                    text = "清除冷却",
                    color = DshPalette.orange(),
                    onClick = onClearCooldown,
                )
            }
            DshTagBadge(
                text = "删除节点",
                color = DshPalette.red(),
                onClick = onDelete,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = node.baseUrl,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun GatewayLogsCard(
    logs: List<GatewayRequestLog>,
    onClear: () -> Unit,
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
            text = "仅保存在内存中，最多保留 ${LocalGatewayRepository.MAX_LOG_ENTRIES} 条",
            fontSize = 11.5.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        if (logs.isEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = "暂无请求记录。启动网关并在首页把模型 ID 指向虚拟模型后，这里会实时显示调度流水。",
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        } else {
            logs.asReversed().forEach { log ->
                Spacer(Modifier.height(8.dp))
                GatewayLogRow(log = log, isDark = isDark)
            }
        }
    }
}

@Composable
private fun GatewayLogRow(log: GatewayRequestLog, isDark: Boolean) {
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GatewayGroupEditorDialog(
    initial: GatewayRouteGroup?,
    existingVirtualModels: Set<String>,
    onDismiss: () -> Unit,
    onSave: (virtualModel: String, strategy: String) -> Unit,
) {
    val editing = initial != null
    var virtualModel by remember(initial) { mutableStateOf(initial?.virtualModel.orEmpty()) }
    var strategy by remember(initial) { mutableStateOf(initial?.strategy ?: GATEWAY_STRATEGY_FAILOVER) }
    var validationMessage by remember(initial) { mutableStateOf<String?>(null) }
    val modelState = rememberDraftTextFieldState(virtualModel) { virtualModel = it }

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
                }
                Text(
                    text = if (strategy == GATEWAY_STRATEGY_ROUND_ROBIN) {
                        "轮询：在可用节点之间依次轮转请求起点。"
                    } else {
                        "故障转移：按优先级顺序尝试，失败节点进入冷却后自动跳过。"
                    },
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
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
                            val error = when {
                                normalized.isBlank() -> "请填写虚拟模型名"
                                normalized.length > 80 -> "虚拟模型名最长 80 个字符"
                                normalized.any { it.isWhitespace() } -> "虚拟模型名不能包含空白"
                                normalized in existingVirtualModels -> "该虚拟模型名已存在"
                                else -> null
                            }
                            if (error != null) {
                                validationMessage = error
                            } else {
                                validationMessage = null
                                onSave(normalized, strategy)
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
    var modelId by remember { mutableStateOf("") }
    var protocol by remember { mutableStateOf(GATEWAY_PROTOCOL_OPENAI) }
    var priorityText by remember { mutableStateOf("0") }
    var validationMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        importableProviders = withContext(Dispatchers.IO) {
            runCatching { ProviderRepository.allProviders() }.getOrDefault(emptyList())
        }.filter {
            it.isEnabled &&
                it.apiKey.isNotBlank() &&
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

    val fillFromProvider: (ProviderSetting, Model) -> Unit = { provider, model ->
        name = "${provider.name} · ${model.displayName.ifBlank { model.modelId }}"
        baseUrl = provider.baseUrl
        apiKey = provider.apiKey
        modelId = model.modelId
        protocol = if (provider is AnthropicProviderSetting) {
            GATEWAY_PROTOCOL_ANTHROPIC
        } else {
            GATEWAY_PROTOCOL_OPENAI
        }
        priorityText = "0"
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
                            text = "没有可导入的 Provider。请先在「模型服务」中启用一个渠道并填写 API Key。",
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
                                    text = provider.name,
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
                                            color = if (provider is AnthropicProviderSetting) {
                                                DshPalette.purple()
                                            } else {
                                                DshPalette.blue()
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
                        label = "ApiKey（仅保存在本机配置）",
                        modifier = Modifier.fillMaxWidth(),
                    )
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
                    }
                    TextField(
                        state = priorityState,
                        inputTransformation = DecimalDigits,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        label = "优先级（越小越先尝试）",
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
                                val error = when {
                                    name.isBlank() -> "请填写节点名称"
                                    normalizedBaseUrl.isBlank() -> "请填写 BaseUrl"
                                    !normalizedBaseUrl.startsWith("http://") &&
                                        !normalizedBaseUrl.startsWith("https://") ->
                                        "BaseUrl 需以 http:// 或 https:// 开头"
                                    modelId.isBlank() -> "请填写上游 ModelId"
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

/** 把已有 Provider + 模型拍平成可直接加入分组的节点；同一 Provider 内保留模型顺序。 */
private fun importableGatewayNodes(providers: List<ProviderSetting>): List<GatewayUpstreamNode> =
    providers.flatMap { provider ->
        provider.models
            .filter { it.isEnabled }
            .map { model -> gatewayNodeFromProvider(provider, model) }
    }.mapIndexed { index, node -> node.copy(priority = index) }

private fun gatewayNodeFromProvider(
    provider: ProviderSetting,
    model: Model,
): GatewayUpstreamNode = GatewayUpstreamNode(
    id = ProviderRepository.newId(),
    name = "${provider.name} · ${model.displayName.ifBlank { model.modelId }}",
    baseUrl = provider.baseUrl,
    apiKey = provider.apiKey,
    modelId = model.modelId,
    protocol = if (provider is AnthropicProviderSetting) {
        GATEWAY_PROTOCOL_ANTHROPIC
    } else {
        GATEWAY_PROTOCOL_OPENAI
    },
    enabled = true,
    priority = 0,
)

private fun formatGatewayLogTime(timestampMs: Long): String =
    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(timestampMs))
