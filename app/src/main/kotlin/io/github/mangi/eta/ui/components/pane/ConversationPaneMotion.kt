package io.github.mangi.eta.ui.components.pane

import androidx.compose.ui.util.fastCoerceIn
import kotlin.math.abs

internal data class ConversationPaneMotion(
    val progress: Float,
    val foregroundOffset: Float,
    val panelOffset: Float,
)

internal fun conversationPaneMotion(
    offset: Float,
    paneWidth: Float,
    allowRightPane: Boolean = false,
): ConversationPaneMotion {
    val width = paneWidth.takeIf { it.isFinite() && it > 0f } ?: 0f
    val minOffset = if (allowRightPane) -width else 0f
    val displacement = if (offset.isFinite()) offset.fastCoerceIn(minOffset, width) else 0f
    return ConversationPaneMotion(
        progress = if (width > 0f) abs(displacement) / width else 0f,
        foregroundOffset = displacement,
        panelOffset = displacement - width,
    )
}
