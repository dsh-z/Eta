package io.github.mangi.eta.ui.screens.subagent

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.EtaApp
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.subagent.SubagentProfile
import io.github.mangi.eta.agent.subagent.SubagentProfileCatalog
import io.github.mangi.eta.config.Prefs
import io.github.mangi.eta.data.model.ProviderSetting
import io.github.mangi.eta.data.model.ReasoningEffort
import io.github.mangi.eta.data.model.SubagentProfileOverride
import io.github.mangi.eta.data.model.SubagentSettings
import io.github.mangi.eta.data.model.enabledModel
import io.github.mangi.eta.data.provider.BuiltinProviders
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.data.repository.RuntimeConfigRepository
import io.github.mangi.eta.ui.app.LocalAppearanceSettings
import io.github.mangi.eta.ui.components.ChoiceChip
import io.github.mangi.eta.ui.components.DialogActions
import io.github.mangi.eta.ui.components.ListEmptyState
import io.github.mangi.eta.ui.components.OptionalModelPickerContent
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.TopBarActionButton
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.model.AgentModelPickerProjector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.glass.GlassTextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.SharedMembers
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme

private class CustomSubagentDraft(
    val originalName: String? = null,
    name: String = "",
    description: String = "",
    whenToUse: String = "",
    toolsText: String = "",
    val disallowedTools: List<String> = emptyList(),
    val overrideBuiltin: Boolean = false,
    prompt: String = "",
    initialModelId: String? = null,
    initialReasoningEffort: String? = null,
    initialMaxSteps: Int = 0,
    initialTimeoutSeconds: Int = 0,
) {
    val name = TextFieldState(name)
    val description = TextFieldState(description)
    val whenToUse = TextFieldState(whenToUse)
    val toolsText = TextFieldState(toolsText)
    val prompt = TextFieldState(prompt)
    val maxStepsText = TextFieldState(initialMaxSteps.takeIf { it > 0 }?.toString().orEmpty())
    val timeoutSecondsText = TextFieldState(initialTimeoutSeconds.takeIf { it > 0 }?.toString().orEmpty())

    // 模型与思考覆盖在弹窗内切换频繁，用快照状态托管；步数/超时以输入框文本为准，空文本归一为 0。
    var modelId by mutableStateOf(initialModelId)
    var reasoningEffort by mutableStateOf(initialReasoningEffort)

    val maxSteps: Int
        get() = maxStepsText.text.toString().trim().toIntOrNull()?.coerceIn(0, 200) ?: 0

    val timeoutSeconds: Int
        get() = timeoutSecondsText.text.toString().trim().toIntOrNull()?.coerceIn(0, 1800) ?: 0
}

private data class ChipOption(val value: String?, val label: String)

/** 构建“跟随全局 + 全部已启用模型”的候选列表，模型 id 才能被运行期正确解析。 */
private fun buildModelChoices(
    providers: List<ProviderSetting>,
    providerDisplayNames: Map<String, String>,
    followGlobalLabel: String,
): List<ChipOption> {
    val choices = mutableListOf(ChipOption(null, followGlobalLabel))
    providers.forEach { provider ->
        if (provider.isEnabled) {
            provider.models
                .filter { it.isEnabled }
                .sortedBy { it.sortOrder }
                .forEach { model ->
                    val providerName = providerDisplayNames[provider.id]
                        ?.takeIf { it.isNotBlank() }
                        ?: provider.name.ifBlank { provider.id }
                    choices += ChipOption(model.id, "$providerName / ${model.displayName}")
                }
        }
    }
    return choices
}

/** 推理强度候选取决于实际生效模型；未指定模型时回退全局 Subagent 模型，再回退主模型。 */
private fun buildEffortChoices(
    modelId: String?,
    providers: List<ProviderSetting>,
    globalModelId: String?,
    primaryModelId: String?,
    followGlobalLabel: String,
    defaultLabel: String,
): List<ChipOption> {
    val target = providers.enabledModel(modelId)
        ?: providers.enabledModel(globalModelId)
        ?: providers.enabledModel(primaryModelId)
    val capabilities = target?.let { (provider, model) ->
        RuntimeConfigRepository.reasoningCapabilities(provider, model)
    }
    return buildList {
        add(ChipOption(null, followGlobalLabel))
        capabilities?.selectableEfforts.orEmpty().forEach { effort ->
            add(
                ChipOption(
                    value = effort.wireValue,
                    label = if (effort == ReasoningEffort.DEFAULT) defaultLabel else effort.displayName,
                ),
            )
        }
    }
}

/** 模型切换后仅保留新模型仍支持的思考档位，避免写入不可用的 wire value。 */
private fun compatibleProfileEffort(
    modelId: String?,
    currentEffort: String?,
    providers: List<ProviderSetting>,
    globalModelId: String?,
    primaryModelId: String?,
): String? {
    val requested = ReasoningEffort.fromWireValue(currentEffort) ?: return null
    val target = providers.enabledModel(modelId)
        ?: providers.enabledModel(globalModelId)
        ?: providers.enabledModel(primaryModelId)
    val capabilities = target?.let { (provider, model) ->
        RuntimeConfigRepository.reasoningCapabilities(provider, model)
    }
    return requested.wireValue.takeIf { capabilities?.selectableEfforts?.contains(requested) == true }
}

@Composable
internal fun SubagentSettingsScreen(
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val context = LocalContext.current
    val agentPrefs = remember { Prefs.localAgentPreferences() }
    val defaultEnabled = Prefs.Keys.BOOLEAN_DEFAULTS.getValue(Prefs.Keys.AGENT_SUBAGENT_ENABLED)
    var subagentEnabled by remember(agentPrefs) {
        mutableStateOf(agentPrefs?.getBoolean(Prefs.Keys.AGENT_SUBAGENT_ENABLED, defaultEnabled) ?: defaultEnabled)
    }

    val providers by ProviderRepository.providersFlow().collectAsStateWithLifecycle(initialValue = emptyList())
    val primaryProviderId by RuntimeConfigRepository.selectedProviderIdFlow().collectAsStateWithLifecycle(initialValue = null)
    val primaryModelId by RuntimeConfigRepository.selectedModelIdFlow().collectAsStateWithLifecycle(initialValue = null)
    val subagentSettings by RuntimeConfigRepository.subagentSettingsFlow().collectAsStateWithLifecycle(initialValue = SubagentSettings())
    var editorProviders by remember { mutableStateOf<List<ProviderSetting>>(emptyList()) }

    var customProfiles by remember { mutableStateOf<List<SubagentProfile>>(emptyList()) }
    fun reloadCustomProfiles() {
        scope.launch {
            customProfiles = withContext(Dispatchers.IO) {
                SubagentProfileCatalog.listCustom()
            }
        }
    }
    LaunchedEffect(Unit) {
        RuntimeConfigRepository.ensureDefaults(EtaApp.serviceInstance)
        reloadCustomProfiles()
    }

    val pickerState = remember(providers, primaryProviderId, primaryModelId) {
        AgentModelPickerProjector.project(providers, primaryProviderId, primaryModelId)
    }
    val resolvedSecondary = remember(providers, subagentSettings.modelId) {
        subagentSettings.modelId?.takeIf { it.isNotBlank() }?.let { id ->
            providers.enabledModel(id)
        }
    }
    val primaryModelName = pickerState.selectedModel?.displayName
    val providerDisplayNames = mutableMapOf<String, String>()
    providers.forEach { provider ->
        providerDisplayNames[provider.id] = BuiltinProviders.defaultNameRes(provider.id, provider.name)
            ?.let { stringResource(it) }
            ?: provider.name
    }
    val secondarySummary = when {
        resolvedSecondary != null -> {
            val providerDisplayName = BuiltinProviders.defaultNameRes(
                resolvedSecondary.provider.id,
                resolvedSecondary.provider.name,
            )?.let { stringResource(it) } ?: resolvedSecondary.provider.name
            "$providerDisplayName / ${resolvedSecondary.model.displayName}"
        }
        !primaryModelName.isNullOrBlank() -> stringResource(R.string.subagent_settings_follow_primary_named, primaryModelName)
        else -> stringResource(R.string.subagent_settings_follow_primary)
    }

    val effectiveCapabilities = remember(providers, resolvedSecondary, primaryProviderId, primaryModelId) {
        val target = resolvedSecondary ?: providers.enabledModel(primaryModelId)
        target?.let { (provider, model) ->
            RuntimeConfigRepository.reasoningCapabilities(provider, model)
        }
    }
    val effortOptions = remember(effectiveCapabilities) {
        val efforts = effectiveCapabilities?.selectableEfforts.orEmpty()
        listOf<ReasoningEffort?>(null) + efforts
    }
    val followDefaultEffortLabel = stringResource(R.string.subagent_settings_reasoning_follow_default)
    val autoEffortLabel = stringResource(R.string.subagent_i18n_reasoning_auto)
    val effortLabels = remember(effortOptions, followDefaultEffortLabel, autoEffortLabel) {
        effortOptions.map { effort ->
            when (effort) {
                null -> followDefaultEffortLabel
                ReasoningEffort.DEFAULT -> autoEffortLabel
                else -> effort.displayName
            }
        }
    }
    val selectedEffortIndex = remember(effortOptions, subagentSettings.reasoningEffort) {
        val current = subagentSettings.resolvedReasoningEffort
        effortOptions.indexOf(current).takeIf { it >= 0 } ?: 0
    }
    // 本期并发改造阶段先把新增文案内联为中文常量，避免改动 strings.xml 造成资源表冲突；汇总时统一外置。
    val followGlobalLabel = "跟随全局"
    val enabledModelChoices = remember(providers, providerDisplayNames, followGlobalLabel) {
        buildModelChoices(providers, providerDisplayNames, followGlobalLabel)
    }
    val editorModelChoiceProviders = editorProviders.ifEmpty { providers }
    val editorModelChoices = remember(editorModelChoiceProviders, providerDisplayNames, followGlobalLabel) {
        buildModelChoices(editorModelChoiceProviders, providerDisplayNames, followGlobalLabel)
    }

    var showModelSheet by remember { mutableStateOf(false) }
    var inspectedProfile by remember { mutableStateOf<SubagentProfile?>(null) }
    var retainedProfile by remember { mutableStateOf<SubagentProfile?>(null) }
    if (inspectedProfile != null) retainedProfile = inspectedProfile
    var editorDraft by remember { mutableStateOf<CustomSubagentDraft?>(null) }
    var retainedDraft by remember { mutableStateOf<CustomSubagentDraft?>(null) }
    if (editorDraft != null) retainedDraft = editorDraft
    // 新建/编辑弹窗需要覆盖“全部已启用模型”，按需求直接读取 ProviderRepository.allProviders()，
    // 避免只拿到当前页面首次订阅时的局部快照。
    LaunchedEffect(editorDraft != null) {
        if (editorDraft != null) {
            editorProviders = withContext(Dispatchers.IO) {
                runCatching { ProviderRepository.allProviders() }.getOrDefault(emptyList<ProviderSetting>())
            }
        }
    }
    var editorError by remember { mutableStateOf<String?>(null) }
    var deleteTargetProfile by remember { mutableStateOf<SubagentProfile?>(null) }
    var retainedDeleteTarget by remember { mutableStateOf<SubagentProfile?>(null) }
    if (deleteTargetProfile != null) retainedDeleteTarget = deleteTargetProfile

    val onToggleSubagent: (Boolean) -> Unit = { checked ->
        val targetPrefs = agentPrefs
        if (targetPrefs != null && targetPrefs.edit().putBoolean(Prefs.Keys.AGENT_SUBAGENT_ENABLED, checked).commit()) {
            subagentEnabled = checked
            Prefs.reconcileAgentPreferences(EtaApp.serviceInstance)
            scope.launch {
                RuntimeConfigRepository.syncToRemotePreferences(EtaApp.serviceInstance)
            }
        }
    }
    val onSelectModel: (String?) -> Unit = { modelId ->
        showModelSheet = false
        val target = (modelId?.takeIf { it.isNotBlank() }?.let { providers.enabledModel(it) })
            ?: providers.enabledModel(primaryModelId)
        val newCapabilities = target?.let { (provider, model) ->
            RuntimeConfigRepository.reasoningCapabilities(provider, model)
        }
        val currentEffort = subagentSettings.resolvedReasoningEffort
        val compatibleEffort = if (
            currentEffort != null &&
            newCapabilities?.selectableEfforts?.contains(currentEffort) == true
        ) {
            currentEffort.wireValue
        } else {
            null
        }
        scope.launch {
            RuntimeConfigRepository.setSubagentSettings(
                subagentSettings.copy(
                    modelId = modelId,
                    reasoningEffort = compatibleEffort,
                ),
            )
        }
    }
    val onEffortChange: (Int) -> Unit = { index ->
        val chosen = effortOptions.getOrNull(index)
        scope.launch {
            RuntimeConfigRepository.setSubagentSettings(
                subagentSettings.copy(reasoningEffort = chosen?.wireValue),
            )
        }
    }
    fun updateProfileOverride(profileName: String, modelId: String?, reasoningEffort: String?) {
        val next = (subagentSettings.profileOverrides[profileName] ?: SubagentProfileOverride()).copy(
            modelId = modelId,
            reasoningEffort = reasoningEffort,
        )
        val overrides = subagentSettings.profileOverrides.toMutableMap()
        if (next.modelId == null && next.reasoningEffort == null) {
            overrides.remove(profileName)
        } else {
            overrides[profileName] = next
        }
        scope.launch {
            RuntimeConfigRepository.setSubagentSettings(subagentSettings.copy(profileOverrides = overrides))
        }
    }
    fun persistCustomProfile(profile: SubagentProfile, modelId: String?, reasoningEffort: String?) {
        // 自定义 Profile 的模型/推理字段属于 agents/<name>.md 本身，详情页覆盖直接回写文件，
        // 避免与 SubagentSettings.profileOverrides 形成两套不一致的来源。
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    SubagentProfileCatalog.saveCustomProfile(
                        name = profile.name,
                        description = profile.summary,
                        whenToUse = profile.whenToUse.takeUnless { it == profile.summary }.orEmpty(),
                        tools = profile.explicitTools
                            ?.takeUnless { it == setOf("*") }
                            ?.toList()
                            .orEmpty(),
                        disallowedTools = profile.disallowedTools.toList(),
                        overrideBuiltin = profile.override,
                        prompt = profile.roleInstruction,
                        modelId = modelId,
                        reasoningEffort = reasoningEffort,
                        maxSteps = profile.maxSteps,
                        timeoutSeconds = profile.timeoutSeconds,
                    )
                }
            }
            result.fold(
                onSuccess = { updated ->
                    inspectedProfile = updated
                    reloadCustomProfiles()
                },
                onFailure = { error ->
                    Toast.makeText(
                        context,
                        error.message ?: resources.getString(R.string.subagent_settings_save_failed),
                        Toast.LENGTH_SHORT,
                    ).show()
                },
            )
        }
    }
    val onProfileModelOverride: (SubagentProfile, String?) -> Unit = { profile, modelId ->
        val currentEffort = if (profile.builtin) {
            subagentSettings.profileOverrides[profile.name]?.reasoningEffort
        } else {
            profile.reasoningEffort
        }
        val nextEffort = compatibleProfileEffort(
            modelId = modelId,
            currentEffort = currentEffort,
            providers = providers,
            globalModelId = subagentSettings.modelId,
            primaryModelId = primaryModelId,
        )
        if (profile.builtin) {
            updateProfileOverride(profile.name, modelId, nextEffort)
        } else {
            persistCustomProfile(profile, modelId, nextEffort)
        }
    }
    val onProfileEffortOverride: (SubagentProfile, String?) -> Unit = { profile, effortWire ->
        if (profile.builtin) {
            updateProfileOverride(
                profileName = profile.name,
                modelId = subagentSettings.profileOverrides[profile.name]?.modelId,
                reasoningEffort = effortWire,
            )
        } else {
            persistCustomProfile(profile, profile.modelId, effortWire)
        }
    }
    val onStartEditProfile: (SubagentProfile) -> Unit = { profile ->
        val toolsText = profile.explicitTools
            ?.takeUnless { it == setOf("*") }
            ?.joinToString(", ")
            .orEmpty()
        inspectedProfile = null
        editorError = null
        editorDraft = CustomSubagentDraft(
            originalName = profile.name,
            name = profile.name,
            description = profile.summary,
            whenToUse = profile.whenToUse.takeUnless { it == profile.summary }.orEmpty(),
            toolsText = toolsText,
            disallowedTools = profile.disallowedTools.toList(),
            overrideBuiltin = profile.override,
            prompt = profile.roleInstruction,
            initialModelId = profile.modelId,
            initialReasoningEffort = profile.reasoningEffort,
            initialMaxSteps = profile.maxSteps,
            initialTimeoutSeconds = profile.timeoutSeconds,
        )
    }
    val onRequestDeleteProfile: (SubagentProfile) -> Unit = { profile ->
        inspectedProfile = null
        deleteTargetProfile = profile
    }
    val onConfirmDeleteProfile: (SubagentProfile) -> Unit = { profile ->
        deleteTargetProfile = null
        scope.launch {
            withContext(Dispatchers.IO) {
                SubagentProfileCatalog.deleteCustomProfile(profile.name)
            }
            reloadCustomProfiles()
        }
    }
    val onSaveDraft: (CustomSubagentDraft) -> Unit = { activeDraft ->
        val name = activeDraft.name.text.toString()
        val description = activeDraft.description.text.toString()
        val whenToUse = activeDraft.whenToUse.text.toString()
        val prompt = activeDraft.prompt.text.toString()
        val tools = activeDraft.toolsText.text.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        // 快照输入状态后再切到 IO 线程，避免在后台线程读取 Compose 快照状态。
        val modelId = activeDraft.modelId
        val reasoningEffort = activeDraft.reasoningEffort
        val maxSteps = activeDraft.maxSteps
        val timeoutSeconds = activeDraft.timeoutSeconds
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val normalizedNewName = name.trim().lowercase()
                    val oldName = activeDraft.originalName
                    if (
                        normalizedNewName != oldName &&
                        SubagentProfileCatalog.existsCustomProfile(normalizedNewName)
                    ) {
                        throw IllegalArgumentException(
                            resources.getString(R.string.subagent_settings_name_exists, normalizedNewName),
                        )
                    }
                    val saved = SubagentProfileCatalog.saveCustomProfile(
                        name = name,
                        description = description,
                        whenToUse = whenToUse,
                        tools = tools,
                        disallowedTools = activeDraft.disallowedTools,
                        overrideBuiltin = activeDraft.overrideBuiltin,
                        prompt = prompt,
                        modelId = modelId,
                        reasoningEffort = reasoningEffort,
                        maxSteps = maxSteps,
                        timeoutSeconds = timeoutSeconds,
                    )
                    if (oldName != null && oldName != saved.name) {
                        SubagentProfileCatalog.deleteCustomProfile(oldName)
                    }
                    saved
                }
            }
            result.fold(
                onSuccess = {
                    editorDraft = null
                    editorError = null
                    reloadCustomProfiles()
                },
                onFailure = { error ->
                    editorError = error.message ?: resources.getString(R.string.subagent_settings_save_failed)
                },
            )
        }
    }

    val followPrimaryTitle = stringResource(R.string.subagent_settings_follow_primary)
    val followPrimarySubtitle = primaryModelName?.let {
        stringResource(R.string.subagent_settings_follow_primary_current, it)
    } ?: stringResource(R.string.subagent_settings_follow_primary_hint)
    val modelSummaryPrefix = stringResource(R.string.subagent_settings_model)

    /** 列表副标题的模型提示：Profile 覆盖优先，未覆盖时展示全局 Subagent 模型配置。 */
    fun profileModelHint(profile: SubagentProfile): String {
        val overrideModelId = if (profile.builtin) {
            subagentSettings.profileOverrides[profile.name]?.modelId
        } else {
            profile.modelId
        }
        val resolvedOverride = overrideModelId
            ?.takeIf { it.isNotBlank() }
            ?.let { providers.enabledModel(it) }
        val modelLabel = if (resolvedOverride != null) {
            val providerName = providerDisplayNames[resolvedOverride.provider.id]
                ?: resolvedOverride.provider.name
            "$providerName / ${resolvedOverride.model.displayName}"
        } else {
            secondarySummary
        }
        return "$modelSummaryPrefix: $modelLabel"
    }

    ScaffoldPage(
        title = stringResource(R.string.ui_misc_route_subagents),
        onBack = onBack,
        actions = {
            TopBarActionButton(
                icon = MiuixIcons.Symbol.Add,
                contentDescription = stringResource(R.string.subagent_settings_create),
                onClick = {
                    editorError = null
                    editorDraft = CustomSubagentDraft()
                },
            )
        },
        overlay = {
            val overlayBackdrop = currentGlassOverlayBackdrop()
            GlassBottomSheet(
                show = showModelSheet,
                backdrop = overlayBackdrop,
                progressiveBlur = false,
                title = stringResource(R.string.subagent_settings_model),
                onDismissRequest = { showModelSheet = false },
                insideMargin = DpSize(0.dp, 0.dp),
            ) { _ ->
                OptionalModelPickerContent(
                    pickerState = pickerState,
                    selectedSecondaryModelId = resolvedSecondary?.model?.id,
                    followTitle = followPrimaryTitle,
                    followSubtitle = followPrimarySubtitle,
                    onSelectModel = onSelectModel,
                )
            }

            val currentProfile = inspectedProfile ?: retainedProfile
            val currentProfileModelOverride = currentProfile?.let { profile ->
                if (profile.builtin) {
                    subagentSettings.profileOverrides[profile.name]?.modelId
                } else {
                    profile.modelId
                }
            }?.takeIf { it.isNotBlank() }
            val currentProfileEffortOverride = currentProfile?.let { profile ->
                if (profile.builtin) {
                    subagentSettings.profileOverrides[profile.name]?.reasoningEffort
                } else {
                    profile.reasoningEffort
                }
            }?.takeIf { it.isNotBlank() }
            val currentProfileEffortChoices = remember(
                currentProfileModelOverride,
                providers,
                subagentSettings.modelId,
                primaryModelId,
                followGlobalLabel,
                autoEffortLabel,
            ) {
                buildEffortChoices(
                    modelId = currentProfileModelOverride,
                    providers = providers,
                    globalModelId = subagentSettings.modelId,
                    primaryModelId = primaryModelId,
                    followGlobalLabel = followGlobalLabel,
                    defaultLabel = autoEffortLabel,
                )
            }
            GlassBottomSheet(
                show = inspectedProfile != null,
                backdrop = overlayBackdrop,
                progressiveBlur = LocalAppearanceSettings.current.progressiveBlurEnabled,
                title = currentProfile?.name.orEmpty(),
                onDismissRequest = { inspectedProfile = null },
                onDismissFinished = { if (inspectedProfile == null) retainedProfile = null },
            ) { innerPadding ->
                if (currentProfile != null) {
                    SubagentProfileDetailContent(
                        profile = currentProfile,
                        contentPadding = innerPadding,
                        modelChoices = enabledModelChoices,
                        selectedModelId = currentProfileModelOverride,
                        effortChoices = currentProfileEffortChoices,
                        selectedEffortValue = currentProfileEffortOverride,
                        overridesEnabled = subagentEnabled,
                        onModelOverrideChange = { modelId ->
                            onProfileModelOverride(currentProfile, modelId)
                        },
                        onEffortOverrideChange = { effortWire ->
                            onProfileEffortOverride(currentProfile, effortWire)
                        },
                        onEdit = if (!currentProfile.builtin) {
                            { onStartEditProfile(currentProfile) }
                        } else {
                            null
                        },
                        onDelete = if (!currentProfile.builtin) {
                            { onRequestDeleteProfile(currentProfile) }
                        } else {
                            null
                        },
                    )
                }
            }

            val activeDraft = editorDraft ?: retainedDraft
            GlassDialog(
                show = editorDraft != null,
                backdrop = overlayBackdrop,
                title = stringResource(
                    if (activeDraft?.originalName != null) {
                        R.string.subagent_settings_edit
                    } else {
                        R.string.subagent_settings_create
                    },
                ),
                onDismissRequest = { editorDraft = null },
                onDismissFinished = { if (editorDraft == null) retainedDraft = null },
            ) {
                if (activeDraft != null) {
                    val draftEffortChoices = remember(
                        activeDraft.modelId,
                        providers,
                        subagentSettings.modelId,
                        primaryModelId,
                        followGlobalLabel,
                        autoEffortLabel,
                    ) {
                        buildEffortChoices(
                            modelId = activeDraft.modelId,
                            providers = providers,
                            globalModelId = subagentSettings.modelId,
                            primaryModelId = primaryModelId,
                            followGlobalLabel = followGlobalLabel,
                            defaultLabel = autoEffortLabel,
                        )
                    }
                    Column(modifier = Modifier.fillMaxWidth().heightIn(max = 540.dp)) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            GlassTextField(
                                state = activeDraft.name,
                                lineLimits = TextFieldLineLimits.SingleLine,
                                label = stringResource(R.string.subagent_settings_field_name),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            GlassTextField(
                                state = activeDraft.description,
                                lineLimits = TextFieldLineLimits.SingleLine,
                                label = stringResource(R.string.subagent_settings_field_description),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            GlassTextField(
                                state = activeDraft.whenToUse,
                                lineLimits = TextFieldLineLimits.SingleLine,
                                label = stringResource(R.string.subagent_settings_field_when_to_use),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            GlassTextField(
                                state = activeDraft.toolsText,
                                lineLimits = TextFieldLineLimits.SingleLine,
                                label = stringResource(R.string.subagent_settings_field_tools),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            GlassTextField(
                                state = activeDraft.prompt,
                                lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 4, maxHeightInLines = 8),
                                label = stringResource(R.string.subagent_settings_field_prompt),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "模型覆盖（可选）",
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.onSurface,
                                )
                                ChipOptionGroup(
                                    options = editorModelChoices,
                                    selectedValue = activeDraft.modelId,
                                    enabled = true,
                                    onSelect = { modelId ->
                                        val nextEffort = compatibleProfileEffort(
                                            modelId = modelId,
                                            currentEffort = activeDraft.reasoningEffort,
                                            providers = providers,
                                            globalModelId = subagentSettings.modelId,
                                            primaryModelId = primaryModelId,
                                        )
                                        activeDraft.modelId = modelId
                                        activeDraft.reasoningEffort = nextEffort
                                    },
                                )
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = "推理强度覆盖（可选）",
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.onSurface,
                                )
                                ChipOptionGroup(
                                    options = draftEffortChoices,
                                    selectedValue = activeDraft.reasoningEffort,
                                    enabled = true,
                                    onSelect = { effortWire -> activeDraft.reasoningEffort = effortWire },
                                )
                            }
                            GlassTextField(
                                state = activeDraft.maxStepsText,
                                lineLimits = TextFieldLineLimits.SingleLine,
                                label = "最大步数（0 或留空跟随全局）",
                                modifier = Modifier.fillMaxWidth(),
                            )
                            GlassTextField(
                                state = activeDraft.timeoutSecondsText,
                                lineLimits = TextFieldLineLimits.SingleLine,
                                label = "超时秒数（0 或留空跟随全局）",
                                modifier = Modifier.fillMaxWidth(),
                            )
                            editorError?.let { err ->
                                Text(
                                    text = err,
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = StatusError,
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                        DialogActions(
                            confirmText = stringResource(R.string.action_save),
                            onCancel = { editorDraft = null },
                            onConfirm = { editorDraft?.let(onSaveDraft) },
                        )
                    }
                }
            }

            val pendingDelete = deleteTargetProfile ?: retainedDeleteTarget
            GlassDialog(
                show = deleteTargetProfile != null,
                backdrop = overlayBackdrop,
                title = stringResource(R.string.subagent_settings_delete_title),
                onDismissRequest = { deleteTargetProfile = null },
                onDismissFinished = { if (deleteTargetProfile == null) retainedDeleteTarget = null },
            ) {
                if (pendingDelete != null) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = stringResource(
                                R.string.subagent_settings_delete_confirm,
                                pendingDelete.name,
                            ),
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Spacer(modifier = Modifier.height(20.dp))
                        DialogActions(
                            confirmText = stringResource(R.string.action_delete),
                            destructive = true,
                            onCancel = { deleteTargetProfile = null },
                            onConfirm = { deleteTargetProfile?.let(onConfirmDeleteProfile) },
                        )
                    }
                }
            }
        },
    ) {
        item(key = "config_group") {
            SmallTitle(stringResource(R.string.subagent_settings_group_general))
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
            ) {
                SwitchPreference(
                    title = stringResource(R.string.subagent_settings_enable),
                    checked = subagentEnabled,
                    enabled = agentPrefs != null,
                    onCheckedChange = onToggleSubagent,
                )
                ArrowPreference(
                    title = stringResource(R.string.subagent_settings_model),
                    summary = secondarySummary,
                    enabled = subagentEnabled,
                    onClick = { showModelSheet = true },
                )
                if (effortOptions.size > 1) {
                    GlassDropdownPreference(
                        title = stringResource(R.string.subagent_settings_reasoning),
                        items = effortLabels,
                        selectedIndex = selectedEffortIndex,
                        backdrop = currentGlassOverlayBackdrop(),
                        enabled = subagentEnabled,
                        onSelectedIndexChange = onEffortChange,
                    )
                }
                SubagentGovernanceSection(
                    settings = subagentSettings,
                    enabled = subagentEnabled,
                    onChange = { updated ->
                        scope.launch {
                            RuntimeConfigRepository.setSubagentSettings(updated)
                        }
                    },
                )
            }
        }

        item(key = "builtin_group") {
            SmallTitle(stringResource(R.string.subagent_settings_group_builtin))
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
            ) {
                SubagentProfile.BUILTIN_PROFILES.forEach { profile ->
                    ArrowPreference(
                        title = profile.name,
                        summary = "${profile.summaryRes?.let { stringResource(it) } ?: profile.summary} · ${profileModelHint(profile)}",
                        onClick = { inspectedProfile = profile },
                    )
                }
            }
        }

        item(key = "custom_group") {
            SmallTitle(stringResource(R.string.subagent_settings_group_custom))
            Card(
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp),
            ) {
                if (customProfiles.isEmpty()) {
                    ListEmptyState(
                        title = stringResource(R.string.subagent_settings_empty_title),
                        summary = stringResource(R.string.subagent_settings_empty_summary),
                        icon = MiuixIcons.Symbol.SharedMembers,
                        action = {
                            TextButton(
                                text = stringResource(R.string.subagent_settings_create),
                                onClick = {
                                    editorError = null
                                    editorDraft = CustomSubagentDraft()
                                },
                            )
                        },
                    )
                } else {
                    customProfiles.forEach { profile ->
                        ArrowPreference(
                            title = profile.name,
                            summary = "${profile.summaryRes?.let { stringResource(it) } ?: profile.summary} · ${profileModelHint(profile)}",
                            onClick = { inspectedProfile = profile },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SubagentProfileDetailContent(
    profile: SubagentProfile,
    contentPadding: PaddingValues,
    modelChoices: List<ChipOption>,
    selectedModelId: String?,
    effortChoices: List<ChipOption>,
    selectedEffortValue: String?,
    overridesEnabled: Boolean,
    onModelOverrideChange: (String?) -> Unit,
    onEffortOverrideChange: (String?) -> Unit,
    onEdit: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding)
            .navigationBarsPadding()
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = profile.summaryRes?.let { stringResource(it) } ?: profile.summary,
            style = MiuixTheme.textStyles.body1,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onSurface,
        )
        Text(
            text = if (profile.builtin) profile.whenToUse else profile.roleInstruction,
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.subagent_settings_tools_label),
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                profile.toolHighlights.forEach { toolName ->
                    Box(
                        modifier = Modifier
                            .squircleSurface(
                                color = MiuixTheme.colorScheme.surfaceContainer,
                                cornerRadius = 8.dp,
                            )
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = toolName,
                            style = MiuixTheme.textStyles.footnote2.copy(fontFamily = FontFamily.Monospace),
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "模型覆盖",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            ChipOptionGroup(
                options = modelChoices,
                selectedValue = selectedModelId,
                enabled = overridesEnabled,
                onSelect = onModelOverrideChange,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "推理强度覆盖",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            ChipOptionGroup(
                options = effortChoices,
                selectedValue = selectedEffortValue,
                enabled = overridesEnabled,
                onSelect = onEffortOverrideChange,
            )
        }
        Text(
            text = "未指定时回退到全局 Subagent 设置；模型覆盖仅对当前 Profile 生效。",
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        if (onEdit != null || onDelete != null) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (onDelete != null) {
                    TextButton(
                        text = stringResource(R.string.action_delete),
                        onClick = onDelete,
                        colors = ButtonDefaults.textButtonColors(
                            textColor = StatusError,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                }
                if (onEdit != null) {
                    TextButton(
                        text = stringResource(R.string.action_edit),
                        onClick = onEdit,
                        colors = ButtonDefaults.textButtonColorsPrimary(),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun SubagentGovernanceSection(
    settings: SubagentSettings,
    enabled: Boolean,
    onChange: (SubagentSettings) -> Unit,
) {
    val concurrencyValues = remember(settings.maxConcurrentSubagents) {
        (listOf(1, 2, 3, 4, 5, 6) + settings.maxConcurrentSubagents).distinct().sorted()
    }
    val concurrencyOptions = remember(concurrencyValues) {
        concurrencyValues.map { ChipOption(it.toString(), it.toString()) }
    }
    val timeoutValues = remember(settings.defaultTimeoutSeconds) {
        (listOf(0, 60, 180, 300, 600) + settings.defaultTimeoutSeconds)
            .distinct()
            .sortedBy { if (it == 0) -1 else it }
    }
    val timeoutOptions = remember(timeoutValues) {
        timeoutValues.map { value ->
            ChipOption(value.toString(), if (value == 0) "不限 (0)" else "${value}s")
        }
    }
    val stepValues = remember(settings.defaultMaxSteps) {
        (listOf(0, 16, 32, 48, 64) + settings.defaultMaxSteps)
            .distinct()
            .sortedBy { if (it == 0) -1 else it }
    }
    val stepOptions = remember(stepValues) {
        stepValues.map { value ->
            ChipOption(value.toString(), if (value == 0) "不限 (0)" else value.toString())
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        GovernanceChipRow(
            title = "最大并发子代理数",
            options = concurrencyOptions,
            selectedValue = settings.maxConcurrentSubagents.toString(),
            enabled = enabled,
            onSelect = { value ->
                value?.toIntOrNull()?.let { selected ->
                    onChange(settings.copy(maxConcurrentSubagents = selected.coerceIn(1, 6)))
                }
            },
        )
        GovernanceChipRow(
            title = "默认单次超时熔断",
            options = timeoutOptions,
            selectedValue = settings.defaultTimeoutSeconds.toString(),
            enabled = enabled,
            onSelect = { value ->
                value?.toIntOrNull()?.let { selected ->
                    onChange(settings.copy(defaultTimeoutSeconds = selected.coerceIn(0, 1800)))
                }
            },
        )
        GovernanceChipRow(
            title = "默认最大步数上限",
            options = stepOptions,
            selectedValue = settings.defaultMaxSteps.toString(),
            enabled = enabled,
            onSelect = { value ->
                value?.toIntOrNull()?.let { selected ->
                    onChange(settings.copy(defaultMaxSteps = selected.coerceIn(0, 200)))
                }
            },
        )
        Text(
            text = "并发数决定同时运行的 Subagent 上限；超时与步数选择“不限 (0)”表示不熔断、不限制。",
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

@Composable
private fun GovernanceChipRow(
    title: String,
    options: List<ChipOption>,
    selectedValue: String?,
    enabled: Boolean,
    onSelect: (String?) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurface,
        )
        ChipOptionGroup(
            options = options,
            selectedValue = selectedValue,
            enabled = enabled,
            onSelect = onSelect,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChipOptionGroup(
    options: List<ChipOption>,
    selectedValue: String?,
    enabled: Boolean,
    onSelect: (String?) -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { option ->
            ChoiceChip(
                text = option.label,
                selected = option.value == selectedValue,
                onClick = { onSelect(option.value) },
                enabled = enabled,
            )
        }
    }
}
