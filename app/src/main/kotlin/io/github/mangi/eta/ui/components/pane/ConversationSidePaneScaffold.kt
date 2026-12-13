package io.github.mangi.eta.ui.components.pane

import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.AnchoredDraggableDefaults
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastRoundToInt
import kotlin.math.abs
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import io.github.mangi.eta.R
import io.github.mangi.eta.ui.app.LocalTopLayer
import io.github.mangi.eta.ui.model.ConversationPaneUiState
import io.github.mangi.eta.ui.model.ConversationSummaryUi
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.theme.MiuixTheme
import io.github.mangi.eta.ui.components.TopLayerHost
import io.github.mangi.eta.ui.components.TopLayerState
import androidx.compose.runtime.getValue

private object ConversationPaneMetrics {
    val PaneMaxWidth = 340.dp
    val PaneWidthFraction = 0.84f
    const val ChatScrimAlpha = 0.16f
    const val SettleDampingRatio = 1f
    const val SettleStiffness = 146f
    const val SettleVisibilityThresholdPx = 0.5f
    const val SettlePositionThresholdFraction = 0.5f
}

@Composable
fun ConversationSidePaneScaffold(
    state: ConversationPaneUiState,
    visible: Boolean,
    backHandlerEnabled: Boolean,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
    onSearchChange: (String) -> Unit,
    onNewConversation: () -> Unit = {},
    onConversationSelected: (String) -> Unit,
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
    onOpenTerminal: () -> Unit = {},
    onConversationMoveToProject: (ConversationSummaryUi) -> Unit = {},
    onConversationRemoveFromProject: (ConversationSummaryUi) -> Unit = {},
    onConversationsMoveToProject: (List<ConversationSummaryUi>, () -> Unit) -> Unit = { _, _ -> },
    onOpenSettings: () -> Unit,
    onOpenModelProviders: () -> Unit,
    onOpenTools: () -> Unit,
    onOpenSkills: () -> Unit,
    onOpenScheduledTasks: () -> Unit = {},
    onOpenCharacters: () -> Unit,
    onOpenPermissions: () -> Unit,
    modifier: Modifier = Modifier,
    activeModelLabel: String? = null,
    hasPermissionAttention: Boolean = false,
    rightVisible: Boolean = false,
    onOpenRight: () -> Unit = {},
    onDismissRight: () -> Unit = {},
    rightPanel: (@Composable (width: Dp, isRevealed: Boolean, onClose: () -> Unit) -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    // 直接观察当前场景生命周期状态本身，需在进入 CREATED/STOPPED 时仍能收到变更，故不使用 collectAsStateWithLifecycle。
    val sceneLifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val navigationEventState = rememberNavigationEventState(NavigationEventInfo.None)
    val existingTopLayer = LocalTopLayer.current
    val fallbackTopLayer = if (existingTopLayer == null) remember { TopLayerState() } else null
    val activeTopLayer = existingTopLayer ?: fallbackTopLayer!!

    CompositionLocalProvider(LocalTopLayer provides activeTopLayer) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val paneWidth = minOf(maxWidth * ConversationPaneMetrics.PaneWidthFraction, ConversationPaneMetrics.PaneMaxWidth)
        val paneWidthPx = with(density) { paneWidth.toPx() }
        val hasRightPanel = rightPanel != null
        val anchors = remember(paneWidthPx, hasRightPanel) {
            DraggableAnchors {
                ConversationPaneAnchor.Closed at 0f
                ConversationPaneAnchor.Open at paneWidthPx
                if (hasRightPanel) {
                    ConversationPaneAnchor.RightOpen at -paneWidthPx
                }
            }
        }
        val paneDragState = remember {
            AnchoredDraggableState(
                initialValue = when {
                    visible -> ConversationPaneAnchor.Open
                    hasRightPanel && rightVisible -> ConversationPaneAnchor.RightOpen
                    else -> ConversationPaneAnchor.Closed
                },
                anchors = anchors,
            )
        }
        val settleAnimation = remember {
            spring<Float>(
                dampingRatio = ConversationPaneMetrics.SettleDampingRatio,
                stiffness = ConversationPaneMetrics.SettleStiffness,
                visibilityThreshold = ConversationPaneMetrics.SettleVisibilityThresholdPx,
            )
        }
        val flingBehavior = AnchoredDraggableDefaults.flingBehavior(
            state = paneDragState,
            positionalThreshold = { distance ->
                distance * ConversationPaneMetrics.SettlePositionThresholdFraction
            },
            animationSpec = settleAnimation,
        )
        val currentVisible by rememberUpdatedState(visible)
        val currentRightVisible by rememberUpdatedState(rightVisible)
        val currentOnOpen by rememberUpdatedState(onOpen)
        val currentOnDismiss by rememberUpdatedState(onDismiss)
        val currentOnOpenRight by rememberUpdatedState(onOpenRight)
        val currentOnDismissRight by rememberUpdatedState(onDismissRight)
        val dragInteractions = remember { MutableInteractionSource() }
        val isDragging by dragInteractions.collectIsDraggedAsState()
        val isLeftRevealed by remember(paneDragState) {
            derivedStateOf {
                val offset = paneDragState.offset
                !offset.isNaN() && offset > 0.5f
            }
        }
        val isRightRevealed by remember(paneDragState, hasRightPanel) {
            derivedStateOf {
                val offset = paneDragState.offset
                hasRightPanel && !offset.isNaN() && offset < -0.5f
            }
        }
        val isRevealed by remember(isLeftRevealed, isRightRevealed) {
            derivedStateOf { isLeftRevealed || isRightRevealed }
        }
        val panelListState = rememberLazyListState()
        val scope = rememberCoroutineScope()
        val focusManager = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        val closePane: () -> Unit = {
            focusManager.clearFocus()
            keyboard?.hide()
            when {
                currentVisible -> currentOnDismiss()
                currentRightVisible -> currentOnDismissRight()
                else -> {
                    scope.launch { paneDragState.animateTo(ConversationPaneAnchor.Closed, settleAnimation) }
                }
            }
        }
        LaunchedEffect(isRevealed) {
            if (isRevealed) {
                focusManager.clearFocus()
                keyboard?.hide()
            }
        }

        SideEffect {
            paneDragState.updateAnchors(anchors)
        }

        LaunchedEffect(visible, rightVisible, paneWidthPx, hasRightPanel) {
            val target = when {
                visible -> ConversationPaneAnchor.Open
                hasRightPanel && rightVisible -> ConversationPaneAnchor.RightOpen
                else -> ConversationPaneAnchor.Closed
            }
            if (target == ConversationPaneAnchor.Closed && isRevealed) {
                focusManager.clearFocus()
                keyboard?.hide()
            }
            if (paneDragState.targetValue != target || paneDragState.settledValue != target) {
                paneDragState.animateTo(target, settleAnimation)
            }
        }

        LaunchedEffect(paneDragState, hasRightPanel) {
            conversationPaneSettledValues(paneDragState) { isDragging }.collectLatest { settledValue ->
                val settledLeft = settledValue == ConversationPaneAnchor.Open
                val settledRight = hasRightPanel && settledValue == ConversationPaneAnchor.RightOpen
                if (settledLeft != currentVisible) {
                    if (settledLeft) {
                        currentOnOpen()
                    } else {
                        focusManager.clearFocus()
                        keyboard?.hide()
                        currentOnDismiss()
                    }
                }
                if (settledRight != currentRightVisible) {
                    if (settledRight) {
                        currentOnOpenRight()
                    } else {
                        focusManager.clearFocus()
                        keyboard?.hide()
                        currentOnDismissRight()
                    }
                }
            }
        }

        // NavDisplay 的退出条目在转场期间仍会保留组合；仅允许已稳定显示的首页
        // 处理侧栏返回，避免它抢先消费二级页面的第一次返回事件。
        NavigationBackHandler(
            state = navigationEventState,
            isBackEnabled = isRevealed &&
                backHandlerEnabled &&
                sceneLifecycleState == Lifecycle.State.RESUMED,
            onBackCompleted = closePane,
        )

        Box(
            modifier = Modifier.fillMaxSize()
                .clipToBounds()
                .background(conversationPaneContainerColor())
                // 手势由共同容器拥有，侧栏和聊天舞台均可拖动；子级先处理滚动与选择。
                .anchoredDraggable(
                    state = paneDragState,
                    reverseDirection = false,
                    orientation = Orientation.Horizontal,
                    enabled = backHandlerEnabled && sceneLifecycleState == Lifecycle.State.RESUMED,
                    flingBehavior = flingBehavior,
                    interactionSource = dragInteractions,
                ),
            contentAlignment = AbsoluteAlignment.TopLeft,
        ) {
            // 两个槽位并排测量和放置，由同一位移推移；不在聊天内容下面叠放侧栏。
            // 侧栏保留组合，避免每次起手重新创建列表和搜索框。
            Layout(
                modifier = Modifier.fillMaxSize(),
                content = {
                    ConversationPanePanel(
                        state = state,
                        width = paneWidth,
                        listState = panelListState,
                        isRevealed = isLeftRevealed,
                        activeModelLabel = activeModelLabel,
                        hasPermissionAttention = hasPermissionAttention,
                        onSearchChange = onSearchChange,
                        onNewConversation = onNewConversation,
                        onConversationSelected = onConversationSelected,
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
                        modifier = Modifier
                            .focusProperties { onEnter = { if (!isLeftRevealed) cancelFocusChange() } }
                            .focusGroup()
                            .then(if (!isLeftRevealed) Modifier.clearAndSetSemantics {} else Modifier),
                    )
                    Box(
                        modifier = Modifier.fillMaxSize()
                            .drawWithContent {
                                drawContent()
                                val progress = conversationPaneMotion(
                                    offset = paneDragState.offset,
                                    paneWidth = paneWidthPx,
                                    allowRightPane = hasRightPanel,
                                ).progress
                                drawRect(Color.Black, alpha = ConversationPaneMetrics.ChatScrimAlpha * progress)
                            }
                            .background(MiuixTheme.colorScheme.background),
                    ) {
                        Box(
                            modifier = Modifier
                                .focusProperties {
                                    onEnter = { if (isRevealed) cancelFocusChange() }
                                }
                                .focusGroup()
                                .then(if (isRevealed) Modifier.clearAndSetSemantics {} else Modifier),
                        ) {
                            content()
                        }
                        if (isRevealed) {
                            Box(
                                modifier = Modifier.fillMaxSize().clickable(
                                    interactionSource = null,
                                    indication = null,
                                    onClickLabel = stringResource(R.string.action_close),
                                    onClick = closePane,
                                ),
                            )
                        }
                    }
                    if (rightPanel != null) {
                        Box(
                            modifier = Modifier
                                .focusProperties { onEnter = { if (!isRightRevealed) cancelFocusChange() } }
                                .focusGroup()
                                .then(if (!isRightRevealed) Modifier.clearAndSetSemantics {} else Modifier),
                        ) {
                            rightPanel(paneWidth, isRightRevealed, closePane)
                        }
                    }
                },
            ) { measurables, constraints ->
                val panel = measurables[0].measure(
                    Constraints.fixed(paneWidthPx.fastRoundToInt(), constraints.maxHeight),
                )
                val page = measurables[1].measure(
                    Constraints.fixed(constraints.maxWidth, constraints.maxHeight),
                )
                val rightMeasured = if (hasRightPanel && measurables.size > 2) {
                    measurables[2].measure(
                        Constraints.fixed(paneWidthPx.fastRoundToInt(), constraints.maxHeight),
                    )
                } else {
                    null
                }
                layout(constraints.maxWidth, constraints.maxHeight) {
                    // 物理左侧是会话区，物理右侧是上下文洞察面板；不随 RTL 改变槽位关系。
                    val motion = conversationPaneMotion(
                        offset = paneDragState.offset,
                        paneWidth = paneWidthPx,
                        allowRightPane = hasRightPanel,
                    )
                    val offset = motion.foregroundOffset.fastRoundToInt()
                    panel.placeWithLayer(offset - panel.width, 0)
                    page.placeWithLayer(offset, 0)
                    rightMeasured?.placeWithLayer(offset + page.width, 0)
                }
            }
        }
        if (fallbackTopLayer != null) {
            TopLayerHost(fallbackTopLayer)
        }
    }
    }
}
