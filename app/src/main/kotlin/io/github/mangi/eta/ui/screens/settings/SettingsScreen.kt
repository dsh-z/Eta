package io.github.mangi.eta.ui.screens.settings

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.mangi.eta.BuildConfig
import io.github.mangi.eta.EtaApp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.accessibility.AccessibilityProtectionClient
import io.github.mangi.eta.agent.accessibility.AgentAccessibilityService
import io.github.mangi.eta.agent.voice.AssistantRoleHelper
import io.github.mangi.eta.config.PowerAssistantTarget
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.model.enabledModel
import io.github.mangi.eta.data.provider.BuiltinProviders
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.ui.state.EnhancementSettingsHistory
import io.github.mangi.eta.ui.components.AppUpdateDialog
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.LanguagePreference
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.rememberAppUpdateController
import io.github.mangi.eta.ui.components.rememberDraftTextFieldState
import io.github.mangi.eta.ui.model.AgentModelPickerProjector
import io.github.mangi.eta.ui.navigation.AppRoute
import io.github.mangi.eta.ui.navigation.SettingsCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.glass.GlassTextField
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.runtime.setValue
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Ai
import top.yukonga.miuix.kmp.icon.symbol.AiWriting
import top.yukonga.miuix.kmp.icon.symbol.Alarm
import top.yukonga.miuix.kmp.icon.symbol.Bookmark
import top.yukonga.miuix.kmp.icon.symbol.Compress
import top.yukonga.miuix.kmp.icon.symbol.Computer
import top.yukonga.miuix.kmp.icon.symbol.Contacts
import top.yukonga.miuix.kmp.icon.symbol.DigitalStatistics
import top.yukonga.miuix.kmp.icon.symbol.Document
import top.yukonga.miuix.kmp.icon.symbol.Favorites
import top.yukonga.miuix.kmp.icon.symbol.Feedback2
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.icon.symbol.GlobalVpn
import top.yukonga.miuix.kmp.icon.symbol.GridView
import top.yukonga.miuix.kmp.icon.symbol.HapticIntensity
import top.yukonga.miuix.kmp.icon.symbol.Image
import top.yukonga.miuix.kmp.icon.symbol.Info
import top.yukonga.miuix.kmp.icon.symbol.Key
import top.yukonga.miuix.kmp.icon.symbol.Layers
import top.yukonga.miuix.kmp.icon.symbol.ListView
import top.yukonga.miuix.kmp.icon.symbol.Lock
import top.yukonga.miuix.kmp.icon.symbol.Maintenance
import top.yukonga.miuix.kmp.icon.symbol.MemoryFunction
import top.yukonga.miuix.kmp.icon.symbol.MoreConnections
import top.yukonga.miuix.kmp.icon.symbol.Phone
import top.yukonga.miuix.kmp.icon.symbol.Processor
import top.yukonga.miuix.kmp.icon.symbol.Refresh
import top.yukonga.miuix.kmp.icon.symbol.Rocket
import top.yukonga.miuix.kmp.icon.symbol.Scan
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.icon.symbol.Security2
import top.yukonga.miuix.kmp.icon.symbol.Settings
import top.yukonga.miuix.kmp.icon.symbol.Show
import top.yukonga.miuix.kmp.icon.symbol.SmallWindow
import top.yukonga.miuix.kmp.icon.symbol.Sort1
import top.yukonga.miuix.kmp.icon.symbol.Tune
import top.yukonga.miuix.kmp.icon.symbol.VolumeUp
import top.yukonga.miuix.kmp.icon.symbol.Waiting
import top.yukonga.miuix.kmp.icon.symbol.Widget
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter

@Composable
private fun SettingsGroupCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier
            .padding(horizontal = 12.dp)
            .padding(bottom = 12.dp),
    ) {
        content()
    }
}

@Composable
private fun SettingsStartIcon(symbol: VariableSymbol) {
    Icon(
        painter = rememberSymbolPainter(symbol),
        contentDescription = null,
        modifier = Modifier.padding(end = 8.dp).size(24.dp),
        tint = MiuixTheme.colorScheme.primary,
    )
}

@Composable
private fun SettingsHomeEntry(
    title: String,
    symbol: VariableSymbol,
    summary: String? = null,
    onClick: () -> Unit,
) {
    ArrowPreference(
        title = title,
        summary = summary,
        modifier = Modifier.heightIn(min = 48.dp),
        startAction = { SettingsStartIcon(symbol) },
        insideMargin = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        onClick = onClick,
    )
}

private data class SettingsSystemStatus(
    val accessibilityGranted: Boolean = false,
    val accessibilityProtectionEnabled: Boolean = false,
)

@Volatile
private var cachedSettingsSystemStatus: SettingsSystemStatus? = null

/**
 * 模块配置界面。
 *
 * 开关默认值由 [Prefs.Keys.BOOLEAN_DEFAULTS] 统一定义。Eta Runtime 自己消费的开关写入
 * App 本地配置；仅 Hook 消费的开关通过 RemotePreferences 提交到 LSPosed。
 */
@Composable
internal fun SettingsScreen(
    context: Context,
    onNavigate: (AppRoute) -> Unit,
    onBack: () -> Unit,
    onOpenWorkflows: () -> Unit = {},
    category: SettingsCategory? = null,
) {
    val coroutineScope = rememberCoroutineScope()
    val enhancementHistory = remember(context.applicationContext) { EnhancementSettingsHistory(context) }
    var hasConnectedFramework by remember { mutableStateOf(enhancementHistory.hasConnected) }

    // 无障碍状态走异步查询，避免首帧进入设置页时在主线程触发同步 Binder IPC。
    var systemStatus by remember {
        mutableStateOf(cachedSettingsSystemStatus ?: SettingsSystemStatus())
    }
    val accessibilityGranted = systemStatus.accessibilityGranted
    val accessibilityProtectionEnabled = systemStatus.accessibilityProtectionEnabled
    var accessibilityProtectionPending by remember { mutableStateOf(false) }

    // 关于组：版本信息与更新检查。结果对话框在列表外渲染，状态需要页面级 owner。
    val appVersionName = BuildConfig.VERSION_NAME
    val appVersionSummary = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
    val openUrl: (String) -> Unit = { url ->
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }

    // Provider / Model 选中状态展示
    val initialProviders = remember { ProviderRepository.cachedProviders() }
    val initialProviderId = remember { RuntimeConfigRepository.cachedSelectedProviderId() }
    val initialModelId = remember { RuntimeConfigRepository.cachedSelectedModelId() }
    val providers by ProviderRepository.providersFlow().collectAsStateWithLifecycle(initialValue = initialProviders)
    val selectedProviderId by RuntimeConfigRepository.selectedProviderIdFlow()
        .collectAsStateWithLifecycle(initialValue = initialProviderId)
    val selectedModelId by RuntimeConfigRepository.selectedModelIdFlow()
        .collectAsStateWithLifecycle(initialValue = initialModelId)
    val selectedProvider = remember(providers, selectedProviderId) {
        providers.find { it.id == selectedProviderId }
    }
    val selectedModel = remember(selectedProvider, selectedModelId) {
        selectedProvider?.models?.find { it.id == selectedModelId }
    }
    val providerSummary = selectedProvider?.let { provider ->
        val providerDisplayName = BuiltinProviders.defaultNameRes(provider.id, provider.name)?.let { stringResource(it) } ?: provider.name
        "$providerDisplayName / ${selectedModel?.displayName ?: stringResource(R.string.settings_model_not_selected)}"
    } ?: stringResource(R.string.settings_not_configured)

    // prefs 绑定到 XposedService：service 到达时切换到 RemotePreferences（跨进程提交到
    // LSPosed 数据库）；未就绪时保持 null，UI 禁止修改。
    var prefs by remember {
        mutableStateOf(Prefs.cachedRemotePreferencesForUi(EtaApp.serviceInstance))
    }
    val agentPrefs = remember { Prefs.localAgentPreferences() }

    // 关于组更新状态：自定义更新源存 App 本地配置（不依赖 Xposed 服务），下载与安装状态由页面持有。
    val updateFeedPrefs = remember(prefs, agentPrefs) { agentPrefs ?: prefs }
    var updateFeedUrl by remember(updateFeedPrefs) {
        mutableStateOf(
            runCatching {
                updateFeedPrefs?.getString(Prefs.Keys.UPDATE_FEED_URL, "")?.trim().orEmpty()
            }.getOrDefault(""),
        )
    }
    var showUpdateFeedDialog by remember { mutableStateOf(false) }
    var updateFeedDraft by remember { mutableStateOf(updateFeedUrl) }
    val updateFeedState = rememberDraftTextFieldState(updateFeedDraft) { updateFeedDraft = it }
    // 更新检查、下载与安装状态由共享控制器持有，页面只负责「更新源设置」与开关。
    val updateController = rememberAppUpdateController(context)
    val updateFeedSummary = if (updateFeedUrl.isBlank()) {
        stringResource(R.string.ui_update_feed_default)
    } else {
        updateFeedUrl
    }
    // 自定义更新源常是完整 GitHub API 地址，直接塞进首选项会被折成两行、破坏卡片左右对称。
    val updateFeedDisplaySummary = remember(updateFeedSummary) {
        compactUpdateFeedSummary(updateFeedSummary)
    }
    var autoUpdateCheckEnabled by remember(updateFeedPrefs) {
        mutableStateOf(
            runCatching {
                updateFeedPrefs?.getBoolean(Prefs.Keys.UPDATE_AUTO_CHECK_ON_LAUNCH, true)
            }.getOrNull() ?: true,
        )
    }
    // GitHub 下载加速：默认开启，开启后下载与检查更新优先走镜像并在失败时回落直连。
    var githubMirrorEnabled by remember(updateFeedPrefs) {
        mutableStateOf(
            runCatching {
                updateFeedPrefs?.getBoolean(Prefs.Keys.UPDATE_GITHUB_MIRROR_ENABLED, true)
            }.getOrNull() ?: true,
        )
    }
    var customMirrorPrefix by remember(updateFeedPrefs) {
        mutableStateOf(
            runCatching {
                updateFeedPrefs?.getString(Prefs.Keys.UPDATE_CUSTOM_MIRROR_PREFIX, "")?.trim().orEmpty()
            }.getOrDefault(""),
        )
    }
    val customMirrorState = rememberDraftTextFieldState(customMirrorPrefix) { customMirrorPrefix = it }
    val pickerState = remember(providers, selectedProviderId, selectedModelId) {
        AgentModelPickerProjector.project(providers, selectedProviderId, selectedModelId)
    }
    val effectivePrimary = remember(providers, pickerState.selectedModel?.id) {
        providers.enabledModel(pickerState.selectedModel?.id)
    }
    val effectiveCapabilities = remember(effectivePrimary) {
        effectivePrimary?.let { (provider, model) ->
            RuntimeConfigRepository.reasoningCapabilities(provider, model)
        }
    }
    val effortOptions = remember(effectiveCapabilities) {
        effectiveCapabilities?.selectableEfforts.orEmpty()
    }
    val providerDefaultLabel = stringResource(R.string.conversation_title_settings_reasoning_provider_default)
    val effortLabels = remember(effortOptions, providerDefaultLabel) {
        effortOptions.map { effort ->
            when (effort) {
                ReasoningEffort.DEFAULT -> providerDefaultLabel
                else -> effort.displayName
            }
        }
    }
    var savedDefaultEffort by remember(agentPrefs) {
        mutableStateOf(Prefs.defaultReasoningEffort(agentPrefs))
    }
    DisposableEffect(agentPrefs) {
        val targetPrefs = agentPrefs ?: return@DisposableEffect onDispose {}
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { changedPrefs, key ->
            if (key == Prefs.Keys.AGENT_DEFAULT_REASONING_EFFORT) {
                savedDefaultEffort = Prefs.defaultReasoningEffort(changedPrefs)
            }
        }
        targetPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { targetPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val effectiveSelectedEffort = remember(effectiveCapabilities, savedDefaultEffort) {
        effectiveCapabilities?.normalize(savedDefaultEffort) ?: ReasoningEffort.DEFAULT
    }
    val selectedEffortIndex = remember(effortOptions, effectiveSelectedEffort) {
        effortOptions.indexOf(effectiveSelectedEffort).takeIf { it >= 0 } ?: 0
    }
    val onDefaultEffortSelect: (Int) -> Unit = { index ->
        val chosen = effortOptions.getOrNull(index)
        val targetPrefs = agentPrefs
        if (chosen != null && targetPrefs != null) {
            if (putStringSync(targetPrefs, Prefs.Keys.AGENT_DEFAULT_REASONING_EFFORT, chosen.wireValue)) {
                savedDefaultEffort = chosen
                Prefs.reconcileAgentPreferences(EtaApp.serviceInstance)
            } else {
                Toast.makeText(
                    context.applicationContext,
                    context.getString(R.string.settings_write_failed),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }
    val defaultEffortTitle = stringResource(R.string.settings_default_reasoning_effort)
    val defaultEffortUnsupported = stringResource(R.string.conversation_title_settings_reasoning_unsupported)
    val defaultEffortEnabled = agentPrefs != null && effortOptions.size > 1
    var powerAssistantTarget by remember(prefs) {
        mutableStateOf(prefs?.let(Prefs::powerAssistantTarget) ?: enhancementHistory.powerTarget())
    }
    val openAssistantSettings: () -> Unit = {
        if (!AssistantRoleHelper.openSystemSettings(context)) {
            Toast.makeText(context, context.getString(R.string.settings_open_assistant_failed), Toast.LENGTH_SHORT).show()
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    val refreshSystemStatuses: () -> Unit = {
        coroutineScope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                SettingsSystemStatus(
                    accessibilityGranted = isAgentAccessibilityEnabled(context),
                    accessibilityProtectionEnabled = AccessibilityProtectionClient.isEnabled(context),
                )
            }
            cachedSettingsSystemStatus = snapshot
            systemStatus = snapshot
        }
    }
    LaunchedEffect(Unit) {
        refreshSystemStatuses()
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshSystemStatuses()
                // 从「安装未知应用」授权页返回后，自动继续拉起系统安装器。
                updateController.onLifecycleResume()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    DisposableEffect(prefs) {
        val targetPrefs = prefs ?: return@DisposableEffect onDispose {}
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { changedPrefs, key ->
            if (key == Prefs.Keys.POWER_KEY_ASSISTANT_TARGET || key == Prefs.Keys.POWER_KEY_TAKEOVER) {
                powerAssistantTarget = Prefs.powerAssistantTarget(changedPrefs)
            }
        }
        targetPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { targetPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    DisposableEffect(Unit) {
        var lastService = EtaApp.serviceInstance
        val initialCached = Prefs.cachedRemotePreferencesForUi(lastService)
        if (initialCached != null) {
            prefs = initialCached
            hasConnectedFramework = true
        }
        val listener = object : EtaApp.ServiceStateListener {
            override fun onServiceStateChanged(service: io.github.libxposed.service.XposedService?) {
                if (service === lastService && prefs != null) return
                lastService = service
                coroutineScope.launch {
                    val resolvedPrefs = withContext(Dispatchers.IO) {
                        Prefs.remotePreferencesForUi(service).also { connected ->
                            if (connected != null) {
                                enhancementHistory.captureConnected(connected)
                            }
                            Prefs.reconcileAgentPreferences(service)
                            RuntimeConfigRepository.ensureDefaults(service)
                        }
                    }
                    prefs = resolvedPrefs
                    if (resolvedPrefs != null) {
                        hasConnectedFramework = true
                    }
                }
            }
        }
        EtaApp.addServiceStateListener(listener, notifyImmediately = initialCached == null)
        onDispose { EtaApp.removeServiceStateListener(listener) }
    }
    val powerAssistantTargets = PowerAssistantTarget.entries
    val powerAssistantItems = powerAssistantTargets.map { target -> target.displayName() }
    val onPowerTargetSelect: (Int) -> Unit = { index ->
        val target = powerAssistantTargets.getOrNull(index)
        val targetPrefs = prefs
        if (target != null && targetPrefs != null) {
            if (putStringSync(
                    prefs = targetPrefs,
                    key = Prefs.Keys.POWER_KEY_ASSISTANT_TARGET,
                    value = target.persistedValue,
                )
            ) {
                powerAssistantTarget = target
                enhancementHistory.recordCommittedTarget(target)
            } else {
                Toast.makeText(
                    context.applicationContext,
                    context.getString(R.string.settings_write_failed),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }
    val onAccessibilityProtectionToggle: (Boolean) -> Unit = { enabled ->
        if (!accessibilityProtectionPending) {
            accessibilityProtectionPending = true
            AccessibilityProtectionClient.setEnabled(
                context = context,
                enabled = enabled,
            ) { result ->
                accessibilityProtectionPending = false
                val updated = systemStatus.copy(
                    accessibilityProtectionEnabled = result.enabled,
                    accessibilityGranted = isAgentAccessibilityEnabled(context),
                )
                cachedSettingsSystemStatus = updated
                systemStatus = updated
                val failureMessage = when (result.status) {
                    AccessibilityProtectionClient.ControlStatus.APPLIED -> null
                    AccessibilityProtectionClient.ControlStatus.UNAVAILABLE ->
                        context.getString(R.string.accessibility_protection_unavailable)
                    AccessibilityProtectionClient.ControlStatus.REJECTED ->
                        context.getString(R.string.accessibility_protection_rejected)
                }
                if (failureMessage != null) {
                    Toast.makeText(
                        context.applicationContext,
                        failureMessage,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    ScaffoldPage(
        title = stringResource(category?.titleRes() ?: R.string.ui_set_up_7debf9),
        onBack = onBack,
        compactTitle = true,
        overlay = {
            AppUpdateDialog(
                controller = updateController,
                backdrop = currentGlassOverlayBackdrop(),
                currentVersionName = appVersionName,
                showIgnoreOption = false,
            )
            GlassDialog(
                show = showUpdateFeedDialog,
                backdrop = currentGlassOverlayBackdrop(),
                title = stringResource(R.string.ui_update_feed_title),
                summary = stringResource(R.string.ui_update_feed_dialog_message),
                onDismissRequest = { showUpdateFeedDialog = false },
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    GlassTextField(
                        state = updateFeedState,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        label = stringResource(R.string.ui_update_feed_label),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    GlassTextField(
                        state = customMirrorState,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        label = "自定义下载镜像前缀（选填，如 https://ghfast.top/）",
                        enabled = updateFeedPrefs != null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp),
                    )
                    Text(
                        text = "留空时依次尝试内置镜像，全部失败后自动切换直连。",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantActions,
                        modifier = Modifier.padding(top = 8.dp, start = 4.dp),
                    )
                    DialogActions(
                        modifier = Modifier.padding(top = 16.dp),
                        confirmText = stringResource(R.string.action_save),
                        onCancel = { showUpdateFeedDialog = false },
                        onConfirm = {
                            val trimmed = updateFeedState.text.toString().trim()
                            val trimmedPrefix = customMirrorPrefix.trim()
                            runCatching {
                                // 换源后重置忽略版本与自动检查时间戳，让下次启动立即按新源检查。
                                updateFeedPrefs?.edit()
                                    ?.putString(Prefs.Keys.UPDATE_FEED_URL, trimmed)
                                    ?.putString(Prefs.Keys.UPDATE_CUSTOM_MIRROR_PREFIX, trimmedPrefix)
                                    ?.remove(Prefs.Keys.UPDATE_IGNORED_VERSION)
                                    ?.putLong(Prefs.Keys.UPDATE_LAST_AUTO_CHECK_MS, 0L)
                                    ?.apply()
                            }
                            updateFeedUrl = trimmed
                            updateFeedDraft = trimmed
                            customMirrorPrefix = trimmedPrefix
                            showUpdateFeedDialog = false
                        },
                    )
                }
            }
        },
    ) {
        when (category) {
            null -> {
                item(key = "settings_common_title") {
                    SmallTitle(
                        text = stringResource(R.string.settings_home_common),
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
                item(key = "settings_common") {
                    SettingsGroupCard {
                        SettingsHomeEntry(
                            title = stringResource(SettingsCategory.Model.titleRes()),
                            summary = providerSummary,
                            symbol = MiuixIcons.Symbol.Ai,
                            onClick = { onNavigate(AppRoute.SettingsSection(SettingsCategory.Model)) },
                        )
                        SettingsHomeEntry(
                            title = stringResource(SettingsCategory.Conversation.titleRes()),
                            symbol = MiuixIcons.Symbol.Widget,
                            onClick = { onNavigate(AppRoute.SettingsSection(SettingsCategory.Conversation)) },
                        )
                        SettingsHomeEntry(
                            title = stringResource(SettingsCategory.Device.titleRes()),
                            summary = stringResource(
                                if (accessibilityGranted || AgentAccessibilityService.isAvailable()) {
                                    R.string.settings_accessibility_on
                                } else {
                                    R.string.settings_accessibility_off
                                },
                            ),
                            symbol = MiuixIcons.Symbol.Security2,
                            onClick = { onNavigate(AppRoute.SettingsSection(SettingsCategory.Device)) },
                        )
                    }
                }
                item(key = "settings_tasks_title") {
                    SmallTitle(stringResource(R.string.settings_home_tasks))
                }
                item(key = "settings_tasks") {
                    SettingsGroupCard {
                        SettingsHomeEntry(
                            title = stringResource(SettingsCategory.Automation.titleRes()),
                            summary = stringResource(R.string.settings_home_automation_summary),
                            symbol = MiuixIcons.Symbol.Sort1,
                            onClick = { onNavigate(AppRoute.SettingsSection(SettingsCategory.Automation)) },
                        )
                        SettingsHomeEntry(
                            title = stringResource(SettingsCategory.Subagent.titleRes()),
                            summary = stringResource(R.string.settings_home_subagent_summary),
                            symbol = MiuixIcons.Symbol.GridView,
                            onClick = { onNavigate(AppRoute.SettingsSection(SettingsCategory.Subagent)) },
                        )
                        SettingsHomeEntry(
                            title = stringResource(SettingsCategory.Tools.titleRes()),
                            summary = stringResource(R.string.settings_home_tools_summary),
                            symbol = MiuixIcons.Symbol.Maintenance,
                            onClick = { onNavigate(AppRoute.SettingsSection(SettingsCategory.Tools)) },
                        )
                    }
                }
                item(key = "settings_app_title") {
                    SmallTitle(stringResource(R.string.settings_home_app))
                }
                item(key = "settings_app") {
                    SettingsGroupCard {
                        SettingsHomeEntry(
                            title = stringResource(SettingsCategory.Appearance.titleRes()),
                            symbol = MiuixIcons.Symbol.Favorites,
                            onClick = { onNavigate(AppRoute.SettingsSection(SettingsCategory.Appearance)) },
                        )
                        SettingsHomeEntry(
                            title = stringResource(R.string.data_backup_title),
                            symbol = MiuixIcons.Symbol.Folder,
                            onClick = { onNavigate(AppRoute.DataBackup) },
                        )
                        SettingsHomeEntry(
                            title = stringResource(SettingsCategory.About.titleRes()),
                            summary = appVersionName,
                            symbol = MiuixIcons.Symbol.Info,
                            onClick = { onNavigate(AppRoute.SettingsSection(SettingsCategory.About)) },
                        )
                    }
                }
            }

            SettingsCategory.Model -> {
                item(key = "settings_model") {
                    SettingsGroupCard {
                        ArrowPreference(
                            title = stringResource(R.string.ui_model_provider_e8c7f5),
                            summary = providerSummary,
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.Ai) },
                            onClick = { onNavigate(AppRoute.ModelProviders) },
                        )
                        if (effortOptions.size > 1) {
                            GlassDropdownPreference(
                                title = defaultEffortTitle,
                                summary = stringResource(R.string.settings_default_reasoning_effort_summary),
                                startAction = { SettingsStartIcon(MiuixIcons.Symbol.MemoryFunction) },
                                items = effortLabels,
                                selectedIndex = selectedEffortIndex,
                                backdrop = currentGlassOverlayBackdrop(),
                                enabled = defaultEffortEnabled,
                                onSelectedIndexChange = onDefaultEffortSelect,
                            )
                        } else {
                            BasicComponent(
                                title = defaultEffortTitle,
                                summary = defaultEffortUnsupported,
                                startAction = { SettingsStartIcon(MiuixIcons.Symbol.MemoryFunction) },
                                enabled = false,
                            )
                        }
                        ArrowPreference(
                            title = stringResource(R.string.usage_dashboard_title),
                            summary = stringResource(R.string.settings_usage_dashboard_summary),
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.DigitalStatistics) },
                            onClick = { onNavigate(AppRoute.UsageDashboard) },
                        )
                    }
                }
            }

            SettingsCategory.Conversation -> {
                item(key = "settings_conversation") {
                    SettingsGroupCard {
                        SwitchPref(
                            context = context,
                            prefs = agentPrefs,
                            title = stringResource(R.string.settings_auto_compaction),
                            summary = stringResource(R.string.settings_auto_compaction_summary),
                            key = Prefs.Keys.AGENT_AUTO_COMPACTION_ENABLED,
                            history = enhancementHistory,
                            symbol = MiuixIcons.Symbol.Compress,
                        )
                        SwitchPref(
                            context = context,
                            prefs = agentPrefs,
                            title = stringResource(R.string.settings_conversation_inline_title),
                            summary = stringResource(R.string.settings_conversation_inline_summary),
                            key = Prefs.Keys.AGENT_INLINE_UI_ENABLED,
                            history = enhancementHistory,
                            symbol = MiuixIcons.Symbol.Widget,
                        )
                        ArrowPreference(
                            title = stringResource(R.string.conversation_title_settings_title),
                            summary = stringResource(R.string.settings_conversation_title_summary),
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.AiWriting) },
                            onClick = { onNavigate(AppRoute.ConversationTitleSettings) },
                        )
                        ArrowPreference(
                            title = stringResource(R.string.ui_memory_b55ff5),
                            summary = stringResource(R.string.settings_memory_summary),
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.Bookmark) },
                            onClick = { onNavigate(AppRoute.Memory) },
                        )
                        ArrowPreference(
                            title = stringResource(R.string.conversation_dock_characters),
                            summary = stringResource(R.string.settings_characters_summary),
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.Contacts) },
                            onClick = { onNavigate(AppRoute.Characters) },
                        )
                        ArrowPreference(
                            title = stringResource(R.string.speech_settings_title),
                            summary = stringResource(R.string.settings_speech_summary),
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.VolumeUp) },
                            onClick = { onNavigate(AppRoute.SpeechSettings) },
                        )
                    }
                }
            }

            SettingsCategory.Automation -> {
                item(key = "settings_automation") {
                    SettingsGroupCard {
                        ArrowPreference(
                            title = "可视化工作流",
                            summary = "编排多步任务并复用为固定流程",
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.Sort1) },
                            onClick = onOpenWorkflows,
                        )
                        ArrowPreference(
                            title = stringResource(R.string.route_scheduled_tasks),
                            summary = stringResource(R.string.settings_scheduled_tasks_summary),
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.Alarm) },
                            onClick = { onNavigate(AppRoute.ScheduledTasks) },
                        )
                        ArrowPreference(
                            title = "密钥保险箱",
                            summary = "工作流 HTTP/SHELL 使用的本地加密密钥",
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.Key) },
                            onClick = { onNavigate(AppRoute.SecretVault) },
                        )
                    }
                }
            }

            SettingsCategory.Subagent -> {
                item(key = "settings_subagent") {
                    SettingsGroupCard {
                        ArrowPreference(
                            title = "子代理看板",
                            summary = "查看活跃子代理、运行历史与快捷派发",
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.ListView) },
                            onClick = { onNavigate(AppRoute.SubagentDashboard) },
                        )
                        ArrowPreference(
                            title = stringResource(R.string.settings_subagent_configuration),
                            summary = stringResource(R.string.settings_subagents_summary),
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.GridView) },
                            onClick = { onNavigate(AppRoute.Subagents) },
                        )
                    }
                }
            }

            SettingsCategory.Tools -> {
                item(key = "settings_tools") {
                    SettingsGroupCard {
                        ArrowPreference(
                            title = stringResource(R.string.settings_tools_list),
                            summary = stringResource(R.string.settings_tools_list_summary),
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.Maintenance) },
                            onClick = { onNavigate(AppRoute.Tools) },
                        )
                        ArrowPreference(
                            title = stringResource(R.string.web_tools_settings_title),
                            summary = stringResource(R.string.settings_web_tools_summary),
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.Search) },
                            onClick = { onNavigate(AppRoute.WebToolsSettings) },
                        )
                        ArrowPreference(
                            title = stringResource(R.string.image_gen_settings_title),
                            summary = stringResource(R.string.settings_image_gen_summary),
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.Image) },
                            onClick = { onNavigate(AppRoute.ImageGenSettings) },
                        )
                        ArrowPreference(
                            title = stringResource(R.string.ui_linux_tool_environment_314d22),
                            summary = stringResource(R.string.settings_linux_environment_summary),
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.Computer) },
                            onClick = { onNavigate(AppRoute.LinuxEnvironment) },
                        )
                        ArrowPreference(
                            title = stringResource(R.string.route_skills),
                            summary = stringResource(R.string.settings_skills_summary),
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.Layers) },
                            onClick = { onNavigate(AppRoute.Skills) },
                        )
                        ArrowPreference(
                            title = stringResource(R.string.route_mcp_servers),
                            summary = stringResource(R.string.settings_mcp_servers_summary),
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.MoreConnections) },
                            onClick = { onNavigate(AppRoute.McpServers) },
                        )
                    }
                }
            }

            SettingsCategory.Device -> {
                item(key = "settings_permissions_title") {
                    SmallTitle(stringResource(R.string.settings_device_permissions_section))
                }
                item(key = "settings_permissions") {
                    SettingsGroupCard {
                        ArrowPreference(
                            title = stringResource(R.string.ui_permission_health_3048bb),
                            summary = stringResource(R.string.settings_permission_health_summary),
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.Security2) },
                            onClick = { onNavigate(AppRoute.Permissions) },
                        )
                        ArrowPreference(
                            title = stringResource(R.string.ui_accessibility_enhancement_tools_8fd257),
                            summary = stringResource(R.string.settings_accessibility_summary),
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.Show) },
                            endActions = {
                                val enabled = accessibilityGranted || AgentAccessibilityService.isAvailable()
                                Text(
                                    text = stringResource(
                                        if (enabled) R.string.status_enabled else R.string.status_disabled,
                                    ),
                                    fontSize = MiuixTheme.textStyles.body2.fontSize,
                                    color = if (enabled) {
                                        MiuixTheme.colorScheme.onSurfaceVariantActions
                                    } else {
                                        MiuixTheme.colorScheme.primary
                                    },
                                )
                            },
                            onClick = {
                                runCatching {
                                    context.startActivity(
                                        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
                                    )
                                }
                            },
                        )
                        if (prefs != null || hasConnectedFramework) {
                            SwitchPreference(
                                title = stringResource(R.string.ui_enforce_accessibility_55e838),
                                summary = stringResource(R.string.settings_enforce_accessibility_summary),
                                checked = accessibilityProtectionEnabled,
                                onCheckedChange = onAccessibilityProtectionToggle,
                                enabled = prefs != null && !accessibilityProtectionPending,
                                startAction = { SettingsStartIcon(MiuixIcons.Symbol.Lock) },
                            )
                        }
                        ArrowPreference(
                            title = stringResource(R.string.capability_enhancements),
                            summary = stringResource(R.string.capability_enhancements_summary),
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.Processor) },
                            onClick = { onNavigate(AppRoute.SystemEnhance) },
                        )
                    }
                }
                item(key = "settings_assistant_title") {
                    SmallTitle(stringResource(R.string.settings_device_assistant_section))
                }
                item(key = "settings_assistant") {
                    SettingsGroupCard {
                        ArrowPreference(
                            title = stringResource(R.string.ui_eta_system_assistant_003e9b),
                            summary = stringResource(R.string.settings_system_assistant_summary),
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.Phone) },
                            onClick = openAssistantSettings,
                        )
                        ArrowPreference(
                            title = stringResource(R.string.assistant_overlay_settings_title),
                            summary = stringResource(R.string.settings_assistant_overlay_summary),
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.Widget) },
                            onClick = { onNavigate(AppRoute.AssistantOverlaySettings) },
                        )
                        if (prefs != null || hasConnectedFramework) {
                            GlassDropdownPreference(
                                title = stringResource(R.string.ui_long_press_the_power_button_1958d0),
                                summary = stringResource(R.string.settings_power_button_summary),
                                startAction = { SettingsStartIcon(MiuixIcons.Symbol.Tune) },
                                items = powerAssistantItems,
                                selectedIndex = powerAssistantTargets.indexOf(powerAssistantTarget),
                                backdrop = currentGlassOverlayBackdrop(),
                                onSelectedIndexChange = onPowerTargetSelect,
                                enabled = prefs != null,
                            )
                            SwitchPref(
                                context = context,
                                prefs = prefs,
                                title = stringResource(R.string.ui_automatically_set_default_assistant_f86963),
                                summary = stringResource(R.string.settings_auto_default_assistant_summary),
                                key = Prefs.Keys.ASSISTANT_AUTO_CONFIG,
                                symbol = MiuixIcons.Symbol.Settings,
                            )
                            // 「一圈即搜」两个手势开关并入系统接管卡，避免独立的过短分组。
                            SwitchPref(
                                context = context,
                                prefs = prefs,
                                title = stringResource(R.string.ui_long_press_on_the_gesture_bar_triggers_a_circle_to_s_b80117),
                                summary = stringResource(R.string.settings_gesture_bar_cts_summary),
                                key = Prefs.Keys.GESTURE_BAR_CIRCLE_TO_SEARCH,
                                symbol = MiuixIcons.Symbol.HapticIntensity,
                            )
                            SwitchPref(
                                context = context,
                                prefs = prefs,
                                title = stringResource(R.string.ui_long_press_with_two_fingers_to_trigger_a_circle_sear_ab597a),
                                summary = stringResource(R.string.settings_double_finger_cts_summary),
                                key = Prefs.Keys.DOUBLE_FINGER_CIRCLE_TO_SEARCH,
                                symbol = MiuixIcons.Symbol.Scan,
                            )
                        }
                    }
                }
                item(key = "settings_runtime_title") {
                    SmallTitle(stringResource(R.string.settings_device_runtime_section))
                }
                item(key = "settings_runtime") {
                    SettingsGroupCard {
                        SwitchPref(
                            context = context,
                            prefs = agentPrefs,
                            title = stringResource(R.string.settings_virtual_display_title),
                            summary = stringResource(R.string.settings_virtual_display_summary),
                            key = Prefs.Keys.AGENT_VIRTUAL_DISPLAY_ENABLED,
                            history = enhancementHistory,
                            symbol = MiuixIcons.Symbol.SmallWindow,
                        )
                        SwitchPref(
                            context = context,
                            prefs = agentPrefs,
                            title = stringResource(R.string.settings_keep_screen_on),
                            summary = stringResource(R.string.settings_keep_screen_on_summary),
                            key = Prefs.Keys.AGENT_KEEP_SCREEN_ON_ENABLED,
                            history = enhancementHistory,
                            symbol = MiuixIcons.Symbol.Waiting,
                        )
                    }
                }
            }

            SettingsCategory.Appearance -> {
                item(key = "settings_appearance") {
                    SettingsGroupCard {
                        ArrowPreference(
                            title = stringResource(R.string.appearance_title),
                            summary = stringResource(R.string.settings_appearance_summary),
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.Favorites) },
                            onClick = { onNavigate(AppRoute.AppearanceSettings) },
                        )
                        LanguagePreference(
                            summary = stringResource(R.string.settings_language_summary),
                        )
                    }
                }
            }

            SettingsCategory.About -> {
                item(key = "settings_updates_title") {
                    SmallTitle(stringResource(R.string.settings_about_updates_section))
                }
                item(key = "settings_updates") {
                    SettingsGroupCard {
                        BasicComponent(
                            title = stringResource(R.string.ui_about_version_title),
                            summary = appVersionSummary,
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.Info) },
                        )
                        ArrowPreference(
                            title = stringResource(R.string.ui_about_update_title),
                            summary = if (updateController.checkingUpdate) {
                                stringResource(R.string.ui_about_update_checking)
                            } else {
                                stringResource(R.string.settings_about_update_summary)
                            },
                            enabled = !updateController.checkingUpdate,
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.Refresh) },
                            onClick = { updateController.checkManual(updateFeedUrl, appVersionName) },
                        )
                        SwitchPreference(
                            title = stringResource(R.string.ui_about_auto_update_title),
                            summary = stringResource(R.string.ui_about_auto_update_summary),
                            checked = autoUpdateCheckEnabled,
                            enabled = updateFeedPrefs != null,
                            onCheckedChange = { enabled ->
                                autoUpdateCheckEnabled = enabled
                                updateFeedPrefs?.edit()
                                    ?.putBoolean(Prefs.Keys.UPDATE_AUTO_CHECK_ON_LAUNCH, enabled)
                                    ?.apply()
                            },
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.Alarm) },
                        )
                        ArrowPreference(
                            title = stringResource(R.string.ui_update_feed_title),
                            summary = updateFeedDisplaySummary,
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.GlobalVpn) },
                            onClick = {
                                updateFeedDraft = updateFeedUrl
                                showUpdateFeedDialog = true
                            },
                        )
                        SwitchPreference(
                            title = "GitHub 下载加速",
                            summary = "优先镜像下载，失败自动回退直连",
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.Rocket) },
                            checked = githubMirrorEnabled,
                            enabled = updateFeedPrefs != null,
                            onCheckedChange = { enabled ->
                                githubMirrorEnabled = enabled
                                updateFeedPrefs?.edit()
                                    ?.putBoolean(Prefs.Keys.UPDATE_GITHUB_MIRROR_ENABLED, enabled)
                                    ?.apply()
                            },
                        )
                    }
                }
                item(key = "settings_support_title") {
                    SmallTitle(stringResource(R.string.settings_about_support_section))
                }
                item(key = "settings_support") {
                    SettingsGroupCard {
                        ArrowPreference(
                            title = stringResource(R.string.ui_about_feedback_title),
                            summary = stringResource(R.string.settings_about_feedback_summary),
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.Feedback2) },
                            onClick = { openUrl("https://github.com/Mangi-11/Eta/issues") },
                        )
                        ArrowPreference(
                            title = stringResource(R.string.ui_about_github_star_title),
                            summary = stringResource(R.string.ui_about_github_star_hint),
                            startAction = { SettingsStartIcon(MiuixIcons.Symbol.Document) },
                            onClick = { openUrl("https://github.com/Mangi-11/Eta") },
                        )
                    }
                }
            }
        }
    }
}

private fun SettingsCategory.titleRes(): Int = when (this) {
    SettingsCategory.Model -> R.string.settings_section_model
    SettingsCategory.Conversation -> R.string.settings_section_conversation
    SettingsCategory.Device -> R.string.settings_section_device
    SettingsCategory.Automation -> R.string.settings_section_automation
    SettingsCategory.Subagent -> R.string.settings_section_subagent
    SettingsCategory.Tools -> R.string.settings_section_tools
    SettingsCategory.Appearance -> R.string.settings_section_appearance
    SettingsCategory.About -> R.string.settings_section_about
}

@Composable
private fun SwitchPref(
    context: Context,
    prefs: SharedPreferences?,
    title: String,
    summary: String? = null,
    key: String,
    symbol: VariableSymbol? = null,
    history: EnhancementSettingsHistory = remember(context.applicationContext) {
        EnhancementSettingsHistory(context)
    },
) {
    val enabled = prefs != null
    val default = Prefs.Keys.BOOLEAN_DEFAULTS[key] ?: true
    var checked by remember(prefs, key) {
        mutableStateOf(prefs?.getBoolean(key, default) ?: history.checked(key, default))
    }
    DisposableEffect(prefs, key) {
        val targetPrefs = prefs ?: return@DisposableEffect onDispose {}
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { changedPrefs, changedKey ->
            if (changedKey == key) {
                checked = changedPrefs.getBoolean(key, default)
            }
        }
        targetPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { targetPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val onToggle: (Boolean) -> Unit = { value ->
        val targetPrefs = prefs
        if (targetPrefs != null) {
            if (putBooleanSync(targetPrefs, key, value)) {
                checked = value
                history.recordCommittedBoolean(key, value)
                if (key in Prefs.Keys.LOCAL_AGENT_KEYS) {
                    Prefs.reconcileAgentPreferences(EtaApp.serviceInstance)
                }
            } else {
                Toast.makeText(
                    context.applicationContext,
                    context.getString(R.string.settings_write_failed),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    SwitchPreference(
        title = title,
        summary = summary,
        startAction = symbol?.let { { SettingsStartIcon(it) } },
        checked = checked,
        onCheckedChange = onToggle,
        enabled = enabled,
    )
}

private fun putBooleanSync(
    prefs: SharedPreferences,
    key: String,
    value: Boolean,
): Boolean =
    runCatching { prefs.edit().putBoolean(key, value).commit() }.getOrDefault(false)

private fun putStringSync(
    prefs: SharedPreferences,
    key: String,
    value: String,
): Boolean =
    runCatching { prefs.edit().putString(key, value).commit() }.getOrDefault(false)

/** 首选项行内可单行放下的长 URL 上限，超过后收敛为「域名 + 末段路径」。 */
private const val UPDATE_FEED_SUMMARY_MAX_CHARS = 38

/**
 * 精简更新源展示文本：
 * `https://api.github.com/repos/Mangi-11/Eta/releases/latest` → `https://api.github.com/…/latest`。
 * 无法解析成 URL 时退化为定长截断，保证首选项永远单行。
 */
private fun compactUpdateFeedSummary(text: String): String {
    val trimmed = text.trim()
    if (trimmed.length <= UPDATE_FEED_SUMMARY_MAX_CHARS) return trimmed
    val fallback = trimmed.take(UPDATE_FEED_SUMMARY_MAX_CHARS - 1) + "…"
    val uri = runCatching { Uri.parse(trimmed) }.getOrNull() ?: return fallback
    val host = uri.host?.takeIf { it.isNotBlank() } ?: return fallback
    val scheme = uri.scheme?.takeIf { it.isNotBlank() } ?: "https"
    val lastSegment = uri.pathSegments.lastOrNull { it.isNotBlank() }
    val compact = if (lastSegment != null) "$scheme://$host/…/$lastSegment" else "$scheme://$host"
    return if (compact.length <= UPDATE_FEED_SUMMARY_MAX_CHARS) compact else fallback
}

@Composable
private fun PowerAssistantTarget.displayName(): String =
    when (this) {
        PowerAssistantTarget.OEM -> stringResource(R.string.power_assistant_system_default)
        PowerAssistantTarget.GEMINI -> "Gemini"
        PowerAssistantTarget.ETA -> "Eta"
    }

private fun isAgentAccessibilityEnabled(context: Context): Boolean {
    val expected = ComponentName(
        context,
        AgentAccessibilityService::class.java,
    ).flattenToString()
    val enabledServices = Settings.Secure.getString(
        context.contentResolver,
        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
    ).orEmpty()
    return enabledServices.split(':').any { it.equals(expected, ignoreCase = true) }
}
