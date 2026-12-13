package io.github.mangi.eta.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.ui.app.currentGlassSpecularHighlightEnabled
import io.github.mangi.eta.ui.app.currentLowPowerGlassThrottleEnabled
import io.github.mangi.eta.ui.app.isIosLiquidGlassSkin
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 看板与洞察抽屉共用的 iOS 语义色板与图形比例段定义。
 */
internal data class SegmentedBarSlice(
    val label: String,
    val value: Float,
    val color: Color,
)

internal object DashboardSemanticColors {
    @Composable
    fun isDark(): Boolean = MiuixTheme.colorScheme.surface.luminance() < 0.5f

    @Composable
    fun cyan(): Color = if (isDark()) Color(0xFF5AC8FA) else Color(0xFF0099CC)

    @Composable
    fun purple(): Color = if (isDark()) Color(0xFFBF5AF2) else Color(0xFFAF52DE)

    @Composable
    fun orange(): Color = if (isDark()) Color(0xFFFF9F0A) else Color(0xFFFF9500)

    @Composable
    fun green(): Color = StatusSuccess

    @Composable
    fun red(): Color = StatusError

    @Composable
    fun chartPalette(primary: Color): List<Color> = listOf(
        primary,
        cyan(),
        purple(),
        green(),
        orange(),
        if (isDark()) Color(0xFFFF6482) else Color(0xFFFF2D55),
    )
}

/**
 * iOS 26 Liquid Glass 风格统计卡片容器：
 * 结合高光斜角边框与柔和环境反光渐变，保证亮暗模式下都有通透空间层次。
 */
@Composable
internal fun GlassAnalyticsCard(
    modifier: Modifier = Modifier,
    accentTint: Color? = null,
    cornerRadius: Dp = 22.dp,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    val isDark = DashboardSemanticColors.isDark()
    val isGlass = isIosLiquidGlassSkin()
    val specularHighlightEnabled = currentGlassSpecularHighlightEnabled()
    val lowPowerGlassThrottleEnabled = currentLowPowerGlassThrottleEnabled()
    val shape = RoundedCornerShape(cornerRadius)
    val baseSurface = MiuixTheme.colorScheme.surfaceContainer

    val containerModifier = if (isGlass || accentTint != null) {
        val topTint = accentTint?.copy(alpha = if (isDark) 0.14f else 0.08f)
            ?: Color.White.copy(alpha = if (isDark) 0.05f else 0.45f)
        val bodyBase = if (isGlass) {
            baseSurface.copy(alpha = if (isDark) 0.86f else 0.94f)
        } else {
            baseSurface
        }
        val bgBrush = if (lowPowerGlassThrottleEnabled) {
            Brush.linearGradient(listOf(bodyBase, bodyBase))
        } else Brush.verticalGradient(
            colors = listOf(
                androidx.compose.ui.graphics.lerp(bodyBase, topTint, if (accentTint != null) 0.65f else 0.30f),
                bodyBase,
            ),
        )
        val borderBrush = Brush.linearGradient(
            colors = if (isDark) {
                listOf(
                    Color.White.copy(alpha = if (specularHighlightEnabled) 0.34f else 0.14f),
                    Color.White.copy(alpha = 0.05f),
                    (accentTint ?: MiuixTheme.colorScheme.primary).copy(alpha = 0.14f),
                )
            } else {
                listOf(
                    Color.White.copy(alpha = if (specularHighlightEnabled) 0.98f else 0.55f),
                    MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.28f),
                    (accentTint ?: MiuixTheme.colorScheme.primary).copy(alpha = 0.12f),
                )
            },
        )
        Modifier
            .clip(shape)
            .background(bgBrush)
            .border(width = 0.9.dp, brush = borderBrush, shape = shape)
    } else {
        Modifier
            .clip(shape)
            .background(baseSurface)
            .border(
                width = 0.6.dp,
                color = MiuixTheme.colorScheme.dividerLine.copy(alpha = 0.35f),
                shape = shape,
            )
    }

    Column(
        modifier = modifier
            .then(containerModifier)
            .padding(contentPadding),
        content = content,
    )
}

/**
 * Apple 系统设置 / 健康风格的圆角图标角标。
 */
@Composable
internal fun SquircleIconBadge(
    symbol: VariableSymbol,
    tint: Color,
    size: Dp = 30.dp,
    iconSize: Dp = 16.dp,
) {
    val isDark = DashboardSemanticColors.isDark()
    val corner = (size.value * 0.32f).dp
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(corner))
            .background(tint.copy(alpha = if (isDark) 0.22f else 0.13f))
            .border(
                width = 0.7.dp,
                color = tint.copy(alpha = if (isDark) 0.35f else 0.20f),
                shape = RoundedCornerShape(corner),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = rememberSymbolPainter(symbol),
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(iconSize),
        )
    }
}

/**
 * 统一的卡片页眉：图标角标 + 主副标题 + 右侧自定义标签/操作区。
 */
@Composable
internal fun AnalyticsSectionHeader(
    title: String,
    subtitle: String? = null,
    symbol: VariableSymbol,
    accentColor: Color = MiuixTheme.colorScheme.primary,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SquircleIconBadge(symbol = symbol, tint = accentColor)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = title,
                    style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.SemiBold),
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                content = trailing,
            )
        }
    }
}

/**
 * 手机竖屏友好的宽裕 2x2 数据磁贴，彻底避免 4 列横排造成的截断与拥挤。
 */
@Composable
internal fun MetricGridTile(
    label: String,
    value: String,
    accentColor: Color,
    modifier: Modifier = Modifier,
    footnote: String? = null,
) {
    val isDark = DashboardSemanticColors.isDark()
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(
                MiuixTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (isDark) 0.58f else 0.62f),
            )
            .border(
                width = 0.6.dp,
                color = if (isDark) Color.White.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.75f),
                shape = RoundedCornerShape(14.dp),
            )
            .padding(horizontal = 11.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(accentColor),
            )
            Text(
                text = label,
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = value,
            style = MiuixTheme.textStyles.title4.copy(
                fontWeight = FontWeight.Bold,
                fontFeatureSettings = "tnum",
            ),
            color = MiuixTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!footnote.isNullOrBlank()) {
            Text(
                text = footnote,
                style = MiuixTheme.textStyles.footnote2.copy(
                    fontSize = 11.sp,
                    fontFeatureSettings = "tnum",
                ),
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 高辨识度的胶囊微标签。
 */
@Composable
internal fun GlassBadgePill(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val isDark = DashboardSemanticColors.isDark()
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(color.copy(alpha = if (isDark) 0.22f else 0.12f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote2.copy(
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                fontFeatureSettings = "tnum",
            ),
            color = color,
            maxLines = 1,
        )
    }
}

/**
 * 分段胶囊占比条，带各分段间的透明留白呼吸感。
 */
@Composable
internal fun SegmentedProportionBar(
    slices: List<SegmentedBarSlice>,
    modifier: Modifier = Modifier,
    height: Dp = 9.dp,
    emptyColor: Color = MiuixTheme.colorScheme.surfaceContainerHigh,
) {
    val valid = slices.filter { it.value > 0f }
    val total = valid.sumOf { it.value.toDouble() }.toFloat().coerceAtLeast(0f)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(999.dp))
            .background(emptyColor),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (total <= 0f) return@Row
        valid.forEach { slice ->
            val ratio = (slice.value / total).coerceAtLeast(0.02f)
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .weight(ratio)
                    .clip(RoundedCornerShape(999.dp))
                    .background(slice.color),
            )
        }
    }
}
