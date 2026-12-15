package io.github.mangi.eta.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * `dsh-context` 原版纯净工具风 + Miuix 语义色板（零 iOS 玻璃依赖，支持 DIY 主题配色）。
 * 供「Token 用量与费用」看板、右侧「上下文洞察」抽屉与上下文浏览器统一复用。
 */
internal object DshPalette {
    @Composable
    fun isDark(): Boolean = MiuixTheme.colorScheme.surface.luminance() < 0.45f

    @Composable
    fun currentTheme(): DshResolvedTheme {
        val context = LocalContext.current
        LaunchedEffect(context) { DshThemeStore.ensureLoaded(context) }
        val config by DshThemeStore.configFlow.collectAsStateWithLifecycle()
        val dark = isDark()
        return remember(config, dark) { resolveDshThemeTokens(config, dark) }
    }

    @Composable
    fun cardBackground(): Color = currentTheme().cardBackground

    @Composable
    fun cardSubtleBackground(): Color = currentTheme().cardSubtleBackground

    @Composable
    fun cardBorder(): Color = currentTheme().cardBorder

    @Composable
    fun dividerColor(): Color = currentTheme().dividerColor

    @Composable
    fun cardCornerRadius(): Dp = currentTheme().cornerRadius

    @Composable
    fun cardBorderWidth(): Dp = currentTheme().borderWidth

    @Composable
    fun blue(): Color = currentTheme().blue

    @Composable
    fun green(): Color = currentTheme().green

    @Composable
    fun orange(): Color = currentTheme().orange

    @Composable
    fun purple(): Color = currentTheme().purple

    @Composable
    fun cyan(): Color = currentTheme().cyan

    @Composable
    fun pink(): Color = currentTheme().pink

    @Composable
    fun indigo(): Color = currentTheme().indigo

    @Composable
    fun teal(): Color = currentTheme().teal

    @Composable
    fun red(): Color = currentTheme().red
}

/** 统一 `dsh-context` 纯净卡片容器：纯色底 + 1dp 细边框 + 12dp 圆角（响应 DIY 主题）。 */
@Composable
internal fun DshSurfaceCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = DshPalette.cardCornerRadius(),
    contentPadding: PaddingValues = PaddingValues(12.dp),
    borderColor: Color? = null,
    backgroundColor: Color? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val resolved = DshPalette.currentTheme()
    val bg = backgroundColor ?: resolved.cardBackground
    val border = borderColor ?: resolved.cardBorder
    val shape = RoundedCornerShape(cornerRadius)
    Column(
        modifier = modifier
            .clip(shape)
            .background(bg)
            .border(resolved.borderWidth, border, shape)
            .padding(contentPadding),
        content = content,
    )
}

/** 统一 `dsh-context` 单行卡片标题栏：14dp 细图标 + 标题 + 右侧槽 + 0.7dp 底部分割线。 */
@Composable
internal fun DshCardHeader(
    title: String,
    symbol: VariableSymbol? = null,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    showDivider: Boolean = true,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (symbol != null) {
                    Icon(
                        painter = rememberSymbolPainter(symbol),
                        contentDescription = null,
                        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.size(14.dp),
                    )
                }
                Text(
                    text = title,
                    style = MiuixTheme.textStyles.body2.copy(
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (trailing != null) {
                Spacer(Modifier.width(8.dp))
                trailing()
            }
        }
        if (showDivider) {
            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(0.7.dp)
                    .background(DshPalette.dividerColor()),
            )
        }
    }
}

/** 极简线框/淡底小标签（替代 GlassBadgePill，零玻璃特效）。 */
@Composable
internal fun DshTagBadge(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    icon: VariableSymbol? = null,
    onClick: (() -> Unit)? = null,
) {
    val isDark = DshPalette.isDark()
    val contentColor = color
    val shape = RoundedCornerShape(6.dp)
    val bgColor = if (selected) {
        color.copy(alpha = if (isDark) 0.24f else 0.14f)
    } else {
        color.copy(alpha = if (isDark) 0.14f else 0.08f)
    }
    val borderColor = color.copy(alpha = if (selected) 0.55f else 0.25f)
    val baseModifier = modifier
        .clip(shape)
        .background(bgColor)
        .border(0.7.dp, borderColor, shape)
        .let { m -> if (onClick != null) m.clickable(role = Role.Button, onClick = onClick) else m }
        .padding(horizontal = 7.dp, vertical = 3.dp)
    Box(
        modifier = baseModifier,
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (icon != null) {
                Icon(
                    painter = rememberSymbolPainter(icon),
                    contentDescription = null,
                    modifier = Modifier.size(12.dp),
                    tint = contentColor,
                )
            }
            Text(
                text = text,
                style = MiuixTheme.textStyles.footnote2.copy(
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium,
                    fontFeatureSettings = "tnum",
                ),
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

internal data class DshBarSlice(
    val label: String,
    val weight: Float,
    val color: Color,
)

/** 简洁分段比例条（零玻璃依赖）。 */
@Composable
internal fun DshSegmentedBar(
    slices: List<DshBarSlice>,
    modifier: Modifier = Modifier,
    height: Dp = 7.dp,
) {
    val total = slices.sumOf { it.weight.coerceAtLeast(0f).toDouble() }.toFloat()
    val shape = RoundedCornerShape(999.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(shape)
            .background(DshPalette.cardSubtleBackground()),
        horizontalArrangement = Arrangement.spacedBy(1.5.dp),
    ) {
        if (total <= 0f) return@Row
        slices.filter { it.weight > 0f }.forEach { slice ->
            Box(
                modifier = Modifier
                    .weight((slice.weight / total).coerceAtLeast(0.015f))
                    .fillMaxHeight()
                    .background(slice.color),
            )
        }
    }
}
