package io.github.mangi.eta.ui.app

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.key
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.data.model.TtsProvider
import io.github.mangi.eta.data.repository.SpeechSettingsRepository
import io.github.mangi.eta.ui.components.AdaptiveTopAppBar
import io.github.mangi.eta.ui.components.AgentTopBarChatHeader
import io.github.mangi.eta.ui.components.ChatImagePreviewHost
import io.github.mangi.eta.ui.components.EtaGlassIconButton
import io.github.mangi.eta.ui.components.pane.ConversationSidePaneScaffold
import io.github.mangi.eta.ui.components.LocalChatImagePreviewer
import io.github.mangi.eta.ui.components.RoleplayChatUi
import io.github.mangi.eta.ui.components.TopBarBackButton
import io.github.mangi.eta.ui.components.TopBarBackdrop
import io.github.mangi.eta.ui.components.TopLayer
import io.github.mangi.eta.ui.components.captureGlassBackdrop
import io.github.mangi.eta.ui.components.currentGlassOverlayBackdrop
import io.github.mangi.eta.ui.components.progressiveTopBarBackdrop
import io.github.mangi.eta.ui.components.rememberGlassBackdrop
import io.github.mangi.eta.ui.layout.rememberIsWideScreen
import io.github.mangi.eta.ui.model.AgentModelPickerUiState
import io.github.mangi.eta.ui.model.ConversationPaneUiState
import io.github.mangi.eta.ui.model.ConversationSummaryUi
import io.github.mangi.eta.ui.navigation.AppRoute
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassBottomSheet
import top.yukonga.miuix.kmp.glass.GlassTopAppBarDefaults
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.icon.symbol.Computer
import top.yukonga.miuix.kmp.icon.symbol.DigitalStatistics
import top.yukonga.miuix.kmp.icon.symbol.Edit
import top.yukonga.miuix.kmp.icon.symbol.GlobalVpn
import top.yukonga.miuix.kmp.icon.symbol.GridView
import top.yukonga.miuix.kmp.icon.symbol.Maintenance
import top.yukonga.miuix.kmp.icon.symbol.More
import top.yukonga.miuix.kmp.icon.symbol.NewMessage
import top.yukonga.miuix.kmp.icon.symbol.Search
import top.yukonga.miuix.kmp.icon.symbol.Share
import top.yukonga.miuix.kmp.icon.symbol.Sidebar
import top.yukonga.miuix.kmp.icon.symbol.VolumeOff
import top.yukonga.miuix.kmp.icon.symbol.VolumeUp
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import io.github.mangi.eta.ui.state.displayName

/**
 * 消息命中直达回调的桥接：侧边栏面板由 [ConversationSidePaneScaffold] 以固定参数装配，
 * 这里用 CompositionLocal 把「点击消息命中 → 选中会话并直达该消息」的能力透传给面板，
 * 不改动 Scaffold 的公开参数与抽屉结构。
 */
@Immutable
internal data class ConversationMessageReveal(
    val currentConversationId: String?,
    val pendingMessageId: String?,
    val onRevealConsumed: () -> Unit,
    val onSelectMessage: (conversationId: String, messageId: String) -> Unit,
)

internal val LocalConversationMessageReveal = staticCompositionLocalOf<ConversationMessageReveal?> { null }

/**
 * Agent App 统一壳层。
 *
 * - 负责全局 Scaffold、状态栏/横向安全边距、顶层工具栏。
 * - 首页工具栏只保留历史入口与溢出菜单，保持聊天舞台干净。
 * - 非首页子路由统一提供返回按钮与标题，避免每个页面各自像独立设置页。
 * - Settings 由标准二级页骨架自己提供 TopAppBar，壳层在此路由不重复绘制。
 */
@Composable
internal fun AgentAppShell(
    currentRoute: AppRoute?,
    isCurrentRoute: Boolean,
    conversationPaneState: ConversationPaneUiState?,
    isConversationPaneOpen: Boolean,
    onBack: () -> Unit,
    onOpenConversationPane: () -> Unit,
    onDismissConversationPane: () -> Unit,
    onSearchConversations: (String) -> Unit,
    onNewConversation: () -> Unit,
    onOpenTerminal: () -> Unit,
    onOpenBrowser: () -> Unit,
    onOpenModelArena: () -> Unit = {},
    onOpenDeepResearch: () -> Unit = {},
    onSelectConversation: (String) -> Unit,
    onSelectConversationAtMessage: (String, String) -> Unit = { _, _ -> },
    currentConversationId: String? = conversationPaneState?.selectedConversationId,
    pendingRevealMessageId: String? = null,
    onRevealMessageConsumed: () -> Unit = {},
    onConversationTogglePin: (ConversationSummaryUi) -> Unit,
    onConversationRename: (ConversationSummaryUi) -> Unit,
    onConversationExport: (ConversationSummaryUi) -> Unit,
    onConversationDelete: (ConversationSummaryUi) -> Unit,
    onConversationsDelete: (List<ConversationSummaryUi>, () -> Unit) -> Unit = { _, _ -> },
    onCreateProject: () -> Unit = {},
    onProjectNewConversation: (String) -> Unit = {},
    onProjectEdit: (String) -> Unit = {},
    onProjectDelete: (String) -> Unit = {},
    onOpenWorkspaceFiles: () -> Unit = {},
    onConversationMoveToProject: (ConversationSummaryUi) -> Unit = {},
    onConversationRemoveFromProject: (ConversationSummaryUi) -> Unit = {},
    onConversationsMoveToProject: (List<ConversationSummaryUi>, () -> Unit) -> Unit = { _, _ -> },
    onOpenTools: () -> Unit,
    onOpenSkills: () -> Unit,
    onOpenScheduledTasks: () -> Unit = {},
    onOpenCharacters: () -> Unit,
    onOpenPermissions: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenModelProviders: () -> Unit,
    modifier: Modifier = Modifier,
    homeTitle: String? = null,
    homeCharacter: RoleplayChatUi? = null,
    homeModelPickerState: AgentModelPickerUiState? = null,
    isHomeStreaming: Boolean = false,
    hasPermissionAttention: Boolean = false,
    onHomeModelSelected: (String) -> Unit = {},
    onOpenCharacter: () -> Unit = {},
    onHomeNewConversationInContext: (() -> Unit)? = null,
    onEditCurrentProject: (() -> Unit)? = null,
    isContextInspectorOpen: Boolean = false,
    onOpenContextInspector: () -> Unit = {},
    onDismissContextInspector: () -> Unit = {},
    contextInspectorPanel: (@Composable (width: Dp, isRevealed: Boolean, onClose: () -> Unit) -> Unit)? = null,
    onOpenShareExport: (() -> Unit)? = null,
    content: @Composable (PaddingValues) -> Unit,
) {
    val pageContent: @Composable () -> Unit = {
        // 首页顶栏高度固定，不参与折叠；未绑定顶栏的滚动行为会吞掉聊天列表的单向滑动。
        val scrollBehavior = if (currentRoute is AppRoute.Home) null else MiuixScrollBehavior()
        val pageBackdrop = rememberGlassBackdrop()
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            contentWindowInsets = WindowInsets.safeDrawing.only(
                WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
            ),
            topBar = {
                if (currentRoute !is AppRoute.Settings && currentRoute !is AppRoute.SettingsSection) {
                    AgentTopBar(
                        route = currentRoute,
                        isCurrentRoute = isCurrentRoute,
                        scrollBehavior = scrollBehavior,
                        backdrop = pageBackdrop,
                        onBack = onBack,
                        onOpenConversationPane = onOpenConversationPane,
                        onNewConversation = onHomeNewConversationInContext ?: onNewConversation,
                        onOpenTerminal = onOpenTerminal,
                        onOpenBrowser = onOpenBrowser,
                        onOpenModelArena = onOpenModelArena,
                        onOpenDeepResearch = onOpenDeepResearch,
                        onOpenContextInspector = if (contextInspectorPanel != null) onOpenContextInspector else null,
                        homeTitle = homeTitle,
                        homeCharacter = homeCharacter,
                        homeModelPickerState = homeModelPickerState,
                        isHomeStreaming = isHomeStreaming,
                        onHomeModelSelected = onHomeModelSelected,
                        onOpenCharacter = onOpenCharacter,
                        onEditCurrentProject = onEditCurrentProject,
                        onOpenShareExport = onOpenShareExport,
                    )
                }
            },
        ) { padding ->
            CompositionLocalProvider(LocalGlassPageBackdrop provides pageBackdrop) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .captureGlassBackdrop(pageBackdrop)
                        .then(
                            if (scrollBehavior != null) Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)
                            else Modifier,
                        ),
                ) {
                    if (currentRoute is AppRoute.Home) {
                        IosAmbientBackdrop()
                    }
                    content(padding)
                }
            }
        }
    }

    val shellContent: @Composable () -> Unit = {
        if (conversationPaneState != null && currentRoute is AppRoute.Home) {
            val messageReveal = remember(
                onSelectConversationAtMessage,
                currentConversationId,
                pendingRevealMessageId,
                onRevealMessageConsumed,
            ) {
                ConversationMessageReveal(
                    currentConversationId = currentConversationId,
                    pendingMessageId = pendingRevealMessageId,
                    onRevealConsumed = onRevealMessageConsumed,
                    onSelectMessage = onSelectConversationAtMessage,
                )
            }
            CompositionLocalProvider(LocalConversationMessageReveal provides messageReveal) {
            ConversationSidePaneScaffold(
                state = conversationPaneState,
                visible = isConversationPaneOpen,
                backHandlerEnabled = isCurrentRoute,
                onOpen = onOpenConversationPane,
                onDismiss = onDismissConversationPane,
                onSearchChange = onSearchConversations,
                onNewConversation = onNewConversation,
                onConversationSelected = onSelectConversation,
                onConversationTogglePin = onConversationTogglePin,
                onConversationRename = onConversationRename,
                onConversationExport = onConversationExport,
                onConversationDelete = onConversationDelete,
                onConversationsDelete = onConversationsDelete,
                onCreateProject = onCreateProject,
                onProjectNewConversation = onProjectNewConversation,
                onProjectEdit = onProjectEdit,
                onProjectDelete = onProjectDelete,
                onOpenWorkspaceFiles = onOpenWorkspaceFiles,
                onOpenTerminal = onOpenTerminal,
                onConversationMoveToProject = onConversationMoveToProject,
                onConversationRemoveFromProject = onConversationRemoveFromProject,
                onConversationsMoveToProject = onConversationsMoveToProject,
                onOpenSettings = onOpenSettings,
                onOpenModelProviders = onOpenModelProviders,
                onOpenTools = onOpenTools,
                onOpenSkills = onOpenSkills,
                onOpenScheduledTasks = onOpenScheduledTasks,
                onOpenCharacters = onOpenCharacters,
                onOpenPermissions = onOpenPermissions,
                activeModelLabel = homeModelPickerState?.selectedModel?.displayName,
                hasPermissionAttention = hasPermissionAttention,
                rightVisible = isContextInspectorOpen,
                onOpenRight = onOpenContextInspector,
                onDismissRight = onDismissContextInspector,
                rightPanel = contextInspectorPanel,
            ) {
                pageContent()
            }
            }
        } else {
            pageContent()
        }
    }

    if (LocalChatImagePreviewer.current != null) {
        Box(modifier = modifier.fillMaxSize()) {
            shellContent()
        }
    } else {
        ChatImagePreviewHost(modifier = modifier) {
            shellContent()
        }
    }
}

@Composable
private fun AgentTopBar(
    route: AppRoute?,
    isCurrentRoute: Boolean,
    scrollBehavior: ScrollBehavior?,
    backdrop: Backdrop?,
    onBack: () -> Unit,
    onOpenConversationPane: () -> Unit,
    onNewConversation: () -> Unit,
    onOpenTerminal: () -> Unit,
    onOpenBrowser: () -> Unit,
    onOpenModelArena: () -> Unit,
    onOpenDeepResearch: () -> Unit,
    onOpenContextInspector: (() -> Unit)? = null,
    homeTitle: String?,
    homeCharacter: RoleplayChatUi?,
    homeModelPickerState: AgentModelPickerUiState?,
    isHomeStreaming: Boolean,
    onHomeModelSelected: (String) -> Unit,
    onOpenCharacter: () -> Unit,
    onEditCurrentProject: (() -> Unit)? = null,
    onOpenShareExport: (() -> Unit)? = null,
) {
    val isHome = route is AppRoute.Home
    if (isHome && homeModelPickerState != null) {
        HomeTopBar(
            backdrop = backdrop,
            isCurrentRoute = isCurrentRoute,
            onOpenConversationPane = onOpenConversationPane,
            onNewConversation = onNewConversation,
            onOpenTerminal = onOpenTerminal,
            onOpenBrowser = onOpenBrowser,
            onOpenModelArena = onOpenModelArena,
            onOpenDeepResearch = onOpenDeepResearch,
            onOpenContextInspector = onOpenContextInspector,
            onEditCurrentProject = onEditCurrentProject,
            onOpenShareExport = onOpenShareExport,
        ) {
            AgentTopBarChatHeader(
                conversationTitle = homeTitle,
                character = homeCharacter,
                state = homeModelPickerState,
                isStreaming = isHomeStreaming,
                onModelSelected = onHomeModelSelected,
                onOpenCharacter = onOpenCharacter,
            )
        }
        return
    }

    AdaptiveTopAppBar(
        title = titleForRoute(route),
        backdrop = backdrop,
        expandable = route !is AppRoute.Terminal && !rememberIsWideScreen(),
        scrollBehavior = scrollBehavior,
        navigationIcon = { TopBarBackButton(onClick = onBack) },
        actions = {},
    )
}

@Composable
private fun HomeTopBar(
    backdrop: Backdrop?,
    isCurrentRoute: Boolean,
    onOpenConversationPane: () -> Unit,
    onNewConversation: () -> Unit,
    onOpenTerminal: () -> Unit,
    onOpenBrowser: () -> Unit,
    onOpenModelArena: () -> Unit,
    onOpenDeepResearch: () -> Unit = {},
    onOpenContextInspector: (() -> Unit)? = null,
    onEditCurrentProject: (() -> Unit)? = null,
    onOpenShareExport: (() -> Unit)? = null,
    centerContent: @Composable () -> Unit,
) {
    val surfaceColor = MiuixTheme.colorScheme.surface
    val progressiveSource = progressiveTopBarBackdrop(backdrop)
    val bandBrush = remember(surfaceColor) { GlassTopAppBarDefaults.bandBrush(surfaceColor) }
    var backgroundCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val progressiveBackdrop = if (progressiveSource != null) {
        rememberLayerBackdrop {
            val coordinates = backgroundCoordinates?.takeIf { it.isAttached }
            with(progressiveSource) { drawBackdrop(this@rememberLayerBackdrop, coordinates) }
            drawContent()
        }
    } else {
        null
    }
    val buttonBackdrop = progressiveBackdrop ?: backdrop
    val captureModifier = if (progressiveBackdrop != null) {
        Modifier
            .onGloballyPositioned { backgroundCoordinates = it }
            .layerBackdrop(progressiveBackdrop)
    } else {
        Modifier
    }

    TopBarBackdrop(
        progressiveBackdrop = progressiveSource,
        backgroundColor = surfaceColor,
        fallbackBrush = bandBrush,
        captureModifier = captureModifier,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal))
                .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Top))
                .height(60.dp)
                .pointerInput(Unit) {
                    detectTapGestures { }
                }
                .padding(horizontal = GlassTopAppBarDefaults.HorizontalPadding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            EtaGlassIconButton(
                onClick = onOpenConversationPane,
                backdrop = buttonBackdrop,
            ) {
                Icon(
                    painter = rememberSymbolPainter(MiuixIcons.Symbol.Sidebar),
                    modifier = Modifier.size(28.dp),
                    tint = MiuixTheme.colorScheme.onSurface,
                    contentDescription = stringResource(R.string.action_conversation_history),
                )
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                centerContent()
            }
            TopBarOverflowMenu(
                backdrop = buttonBackdrop,
                isCurrentRoute = isCurrentRoute,
                onNewConversation = onNewConversation,
                onOpenTerminal = onOpenTerminal,
                onOpenBrowser = onOpenBrowser,
                onOpenModelArena = onOpenModelArena,
                onOpenDeepResearch = onOpenDeepResearch,
                onOpenContextInspector = onOpenContextInspector,
                onEditCurrentProject = onEditCurrentProject,
                onOpenShareExport = onOpenShareExport,
            )
        }
    }
}

@Composable
private fun TopBarOverflowMenu(
    backdrop: Backdrop?,
    isCurrentRoute: Boolean,
    onNewConversation: () -> Unit,
    onOpenTerminal: () -> Unit,
    onOpenBrowser: () -> Unit,
    onOpenModelArena: () -> Unit,
    onOpenDeepResearch: () -> Unit = {},
    onOpenContextInspector: (() -> Unit)? = null,
    onEditCurrentProject: (() -> Unit)? = null,
    onOpenShareExport: (() -> Unit)? = null,
) {
    var page by remember { mutableStateOf<ChatMenuPage?>(null) }
    LaunchedEffect(isCurrentRoute) {
        if (!isCurrentRoute) page = null
    }
    val scope = rememberCoroutineScope()
    val speechSettings by remember { SpeechSettingsRepository.settingsFlow() }.collectAsStateWithLifecycle(initialValue = null)
    val speechPlayback = speechSettings?.takeIf { it.tts != TtsProvider.NONE }
    val overlayBackdrop = currentGlassOverlayBackdrop() ?: backdrop
    val progressiveBlur = LocalAppearanceSettings.current.progressiveBlurEnabled

    EtaGlassIconButton(
        onClick = { page = ChatMenuPage.Conversation },
        backdrop = backdrop,
    ) {
        Icon(
            painter = rememberSymbolPainter(MiuixIcons.Symbol.More),
            modifier = Modifier.size(28.dp),
            tint = MiuixTheme.colorScheme.onSurface,
            contentDescription = stringResource(R.string.action_more),
        )
    }

    if (isCurrentRoute) {
        val openAction: (() -> Unit) -> Unit = { action ->
            page = null
            action()
        }
        // Retain the displayed page during the dismissal animation.
        var displayedPage by remember { mutableStateOf(ChatMenuPage.Conversation) }
        val currentPage = page ?: displayedPage
        LaunchedEffect(page) {
            page?.let { displayedPage = it }
        }
        TopLayer {
            GlassBottomSheet(
                show = page != null,
                onDismissRequest = { page = null },
                backdrop = overlayBackdrop,
                progressiveBlur = progressiveBlur,
                title = stringResource(
                    if (currentPage == ChatMenuPage.Tools) R.string.route_tools else R.string.chat_menu_title,
                ),
            ) { innerPadding ->
                val windowHeight = LocalWindowInfo.current.containerSize.height
                val maxHeight = with(LocalDensity.current) { windowHeight.toDp() } * 0.65f
                val menuScroll = key(currentPage) { rememberScrollState() }
                val navigationInsets = WindowInsets.navigationBars.union(
                    WindowInsets.mandatorySystemGestures.only(WindowInsetsSides.Bottom),
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = maxHeight)
                        .padding(innerPadding)
                        .windowInsetsPadding(navigationInsets)
                        .padding(bottom = 8.dp)
                        .verticalScroll(menuScroll),
                ) {
                    when (currentPage) {
                        ChatMenuPage.Conversation -> {
                            ChatMenuSectionTitle(R.string.settings_section_conversation)
                            ChatMenuAction(R.string.action_new_conversation, MiuixIcons.Symbol.NewMessage) {
                                openAction(onNewConversation)
                            }
                            if (onOpenContextInspector != null) {
                                ChatMenuAction(R.string.chat_menu_context, MiuixIcons.Symbol.DigitalStatistics) {
                                    openAction(onOpenContextInspector)
                                }
                            }
                            if (onOpenShareExport != null) {
                                ChatMenuAction(R.string.chat_menu_share, MiuixIcons.Symbol.Share) {
                                    openAction(onOpenShareExport)
                                }
                            }
                            if (onEditCurrentProject != null) {
                                ChatMenuAction(R.string.project_edit, MiuixIcons.Symbol.Edit) {
                                    openAction(onEditCurrentProject)
                                }
                            }
                            if (speechPlayback != null) {
                                val autoReadEnabled = speechPlayback.chatAutoSpeak
                                ChatMenuAction(
                                    if (autoReadEnabled) R.string.speech_disable_auto_read else R.string.speech_enable_auto_read,
                                    if (autoReadEnabled) MiuixIcons.Symbol.VolumeUp else MiuixIcons.Symbol.VolumeOff,
                                ) {
                                    openAction {
                                        scope.launch {
                                            SpeechSettingsRepository.save(
                                                speechPlayback.copy(chatAutoSpeak = !autoReadEnabled),
                                            )
                                        }
                                    }
                                }
                            }

                            ChatMenuSectionTitle(R.string.settings_home_tasks)
                            ChatMenuAction(R.string.chat_menu_research, MiuixIcons.Symbol.Search) {
                                openAction(onOpenDeepResearch)
                            }
                            ChatMenuAction(R.string.arena_title, MiuixIcons.Symbol.GridView) {
                                openAction(onOpenModelArena)
                            }
                            ArrowPreference(
                                title = stringResource(R.string.route_tools),
                                modifier = Modifier.heightIn(min = 48.dp),
                                startAction = { ChatMenuIcon(MiuixIcons.Symbol.Maintenance) },
                                insideMargin = ChatMenuRowPadding,
                                onClick = { page = ChatMenuPage.Tools },
                            )
                        }

                        ChatMenuPage.Tools -> {
                            ChatMenuAction(R.string.action_open_terminal, MiuixIcons.Symbol.Computer) {
                                openAction(onOpenTerminal)
                            }
                            ChatMenuAction(R.string.action_open_browser, MiuixIcons.Symbol.GlobalVpn) {
                                openAction(onOpenBrowser)
                            }
                            ChatMenuAction(R.string.chat_menu_back_to_conversation, MiuixIcons.Symbol.ChevronBackward) {
                                page = ChatMenuPage.Conversation
                            }
                        }
                    }
                }
            }
        }
    }
}

private enum class ChatMenuPage { Conversation, Tools }

private val ChatMenuRowPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)

@Composable
private fun ChatMenuSectionTitle(title: Int) {
    SmallTitle(
        stringResource(title),
        insideMargin = PaddingValues(start = 14.dp, top = 8.dp, end = 14.dp, bottom = 4.dp),
    )
}

@Composable
private fun ChatMenuAction(title: Int, symbol: VariableSymbol, onClick: () -> Unit) {
    BasicComponent(
        title = stringResource(title),
        modifier = Modifier.heightIn(min = 48.dp),
        startAction = { ChatMenuIcon(symbol) },
        insideMargin = ChatMenuRowPadding,
        onClick = onClick,
    )
}

@Composable
private fun ChatMenuIcon(symbol: VariableSymbol) {
    Icon(
        painter = rememberSymbolPainter(symbol),
        contentDescription = null,
        modifier = Modifier.size(22.dp),
        tint = MiuixTheme.colorScheme.onSurface,
    )
}

@Composable
private fun titleForRoute(route: AppRoute?): String = when (route) {
    is AppRoute.Home -> ""
    is AppRoute.Terminal -> stringResource(R.string.route_terminal)
    is AppRoute.Tools -> stringResource(R.string.route_tools)
    is AppRoute.WebToolsSettings -> stringResource(R.string.web_tools_settings_title)
    is AppRoute.ImageGenSettings -> stringResource(R.string.image_gen_settings_title)
    is AppRoute.ImageGenGallery -> stringResource(R.string.image_gen_gallery_title)
    is AppRoute.Skills -> stringResource(R.string.route_skills)
    is AppRoute.ScheduledTasks -> stringResource(R.string.route_scheduled_tasks)
    is AppRoute.ScheduledTaskDetail -> stringResource(R.string.route_scheduled_task_detail)
    is AppRoute.ScheduledTaskEditor -> stringResource(
        if (route.taskId.isNullOrBlank()) R.string.route_scheduled_task_new else R.string.route_scheduled_task_edit,
    )
    is AppRoute.Subagents -> stringResource(R.string.ui_misc_route_subagents)
    is AppRoute.SubagentDashboard -> "子代理看板"
    is AppRoute.ConversationTitleSettings -> stringResource(R.string.conversation_title_settings_title)
    is AppRoute.AssistantOverlaySettings -> stringResource(R.string.assistant_overlay_settings_title)
    is AppRoute.Characters -> stringResource(R.string.conversation_dock_characters)
    is AppRoute.CharacterDetail -> stringResource(R.string.ui_misc_route_character_detail)
    is AppRoute.CharacterEditor -> stringResource(R.string.ui_misc_route_character_editor)
    is AppRoute.CharacterPersona -> stringResource(R.string.ui_misc_route_character_persona)
    is AppRoute.CharacterMemory -> stringResource(R.string.ui_misc_route_character_memory)
    is AppRoute.Permissions -> stringResource(R.string.route_permissions)
    is AppRoute.SystemEnhance -> stringResource(R.string.route_system_enhancements)
    is AppRoute.SpeechSettings -> stringResource(R.string.speech_settings_title)
    is AppRoute.SpeechRecognition -> stringResource(R.string.speech_recognition_title)
    is AppRoute.SpeechSynthesis -> stringResource(R.string.speech_synthesis_title)
    is AppRoute.SpeechOss -> stringResource(R.string.speech_oss_title)
    is AppRoute.AppearanceSettings -> stringResource(R.string.appearance_title)
    is AppRoute.DataBackup -> stringResource(R.string.data_backup_title)
    is AppRoute.Memory -> stringResource(R.string.route_memory)
    is AppRoute.LinuxEnvironment -> stringResource(R.string.route_linux_environment)
    is AppRoute.Workspace -> stringResource(R.string.capability_workspace)
    is AppRoute.SharedFolders -> stringResource(R.string.route_shared_folders)
    is AppRoute.LinuxFiles -> stringResource(R.string.route_linux_files)
    is AppRoute.ModelProviders -> stringResource(R.string.route_model_providers)
    is AppRoute.CommunityCatalog -> stringResource(R.string.catalog_i18n_title)
    is AppRoute.CommunityCatalogProvider -> stringResource(R.string.catalog_i18n_select_models)
    is AppRoute.McpServers -> stringResource(R.string.route_mcp_servers)
    is AppRoute.McpServerDetail -> stringResource(R.string.route_mcp_server_detail)
    is AppRoute.McpServerHost -> stringResource(R.string.mcp_host_title)
    is AppRoute.McpServerCalls -> stringResource(R.string.mcp_host_calls)
    is AppRoute.ModelProviderDetail -> stringResource(R.string.route_provider_details)
    is AppRoute.ModelProviderNew -> stringResource(R.string.route_new_provider)
    is AppRoute.UsageDashboard -> stringResource(R.string.usage_dashboard_title)
    is AppRoute.ModelArena -> stringResource(R.string.arena_title)
    is AppRoute.DeepResearch -> "深度研究"
    is AppRoute.Workflows -> "可视化工作流"
    is AppRoute.AssistantMarketplace -> "助手市场"
    is AppRoute.SecretVault -> "密钥保险箱"
    null -> stringResource(R.string.app_name)
    // Browser 由原生浏览器窗口接管、Settings 自带 TopAppBar，壳层都不会为它们取标题；
    // Browser 的已保存路由仍由 AgentAppRoot 的 entry<AppRoute.Browser> 负责恢复。
    else -> ""
}
