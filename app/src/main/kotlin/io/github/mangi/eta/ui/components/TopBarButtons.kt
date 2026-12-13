package io.github.mangi.eta.ui.components

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.mangi.eta.R
import io.github.mangi.eta.ui.app.EtaSkinGlass
import io.github.mangi.eta.ui.app.currentGlassStrength
import io.github.mangi.eta.ui.app.isIosLiquidGlassSkin
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassTopAppBarDefaults
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.material.GlassShadow
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 皮肤感知的玻璃图标按钮：默认皮肤完全走 Miuix 原生预设，iOS 26 液态玻璃皮肤下自动切换
 * 为高折射率镜面边缘材质。
 */
@Composable
internal fun EtaGlassIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    backdrop: Backdrop? = null,
    size: Dp = GlassTopAppBarDefaults.ButtonSize,
    shadow: GlassShadow? = null,
    content: @Composable () -> Unit,
) {
    val isIos = isIosLiquidGlassSkin()
    if (isIos) {
        val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
        val strength = currentGlassStrength()
        GlassIconButton(
            onClick = onClick,
            modifier = modifier,
            inheritTopBarMaterial = false,
            backdrop = backdrop,
            style = EtaSkinGlass.glassStyle(isDark, isIos = true, strength = strength),
            material = EtaSkinGlass.capsuleMaterial(isDark, isIos = true, strength = strength),
            size = size,
            stroke = EtaSkinGlass.edgeStroke(isDark, isIos = true, strength = strength),
            shadow = shadow ?: EtaSkinGlass.shadow(isIos = true, floating = true),
            content = content,
        )
    } else if (shadow != null) {
        GlassIconButton(
            onClick = onClick,
            modifier = modifier,
            backdrop = backdrop,
            size = size,
            shadow = shadow,
            content = content,
        )
    } else {
        GlassIconButton(
            onClick = onClick,
            modifier = modifier,
            backdrop = backdrop,
            size = size,
            content = content,
        )
    }
}

/**
 * 二级页面统一玻璃返回按钮，保持图标、语义、RTL 方向与点击区域一致。
 */
@Composable
fun TopBarBackButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    backdrop: Backdrop? = null,
) {
    EtaGlassIconButton(
        onClick = onClick,
        backdrop = backdrop,
        modifier = modifier,
    ) {
        Icon(
            painter = rememberSymbolPainter(MiuixIcons.Symbol.ChevronBackward),
            contentDescription = stringResource(R.string.action_back),
            modifier = Modifier.size(28.dp),
            tint = MiuixTheme.colorScheme.onSurface,
        )
    }
}

/**
 * 玻璃顶栏内的动作按钮：统一 28.dp Symbol 图标尺寸，并在禁用态阻断点击与补齐无障碍语义。
 */
@Composable
internal fun TopBarActionButton(
    icon: VariableSymbol,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    backdrop: Backdrop? = null,
    tint: Color = MiuixTheme.colorScheme.onSurface,
) {
    val resolvedTint = if (enabled) tint else MiuixTheme.colorScheme.disabledOnSecondaryVariant
    EtaGlassIconButton(
        onClick = { if (enabled) onClick() },
        backdrop = backdrop,
        modifier = modifier.then(if (!enabled) Modifier.semantics { disabled() } else Modifier),
    ) {
        Icon(
            painter = rememberSymbolPainter(icon),
            contentDescription = contentDescription,
            modifier = Modifier.size(28.dp),
            tint = resolvedTint,
        )
    }
}
