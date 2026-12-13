package io.github.mangi.eta.ui.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.mangi.eta.data.model.AppearanceAccentColor
import io.github.mangi.eta.data.model.AppearanceBackdropPreset
import io.github.mangi.eta.data.model.AppearanceGlassStrength
import io.github.mangi.eta.data.model.AppearanceSettings
import io.github.mangi.eta.data.model.AppearanceUiStyle
import top.yukonga.miuix.kmp.material.EdgeLightSource
import top.yukonga.miuix.kmp.material.EdgePeak
import top.yukonga.miuix.kmp.material.EdgeStroke
import top.yukonga.miuix.kmp.material.GlassColorBlendMode
import top.yukonga.miuix.kmp.material.GlassColorLayer
import top.yukonga.miuix.kmp.material.GlassDefaults
import top.yukonga.miuix.kmp.material.GlassEdge
import top.yukonga.miuix.kmp.material.GlassEdgeStrokes
import top.yukonga.miuix.kmp.material.GlassMaterial
import top.yukonga.miuix.kmp.material.GlassMaterials
import top.yukonga.miuix.kmp.material.GlassReflect
import top.yukonga.miuix.kmp.material.GlassRefract
import top.yukonga.miuix.kmp.material.GlassShadow
import top.yukonga.miuix.kmp.material.GlassShadows
import top.yukonga.miuix.kmp.material.GlassStyle
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.TextStyles

internal fun AppearanceSettings.isIosLiquidGlass(): Boolean =
    uiStyle == AppearanceUiStyle.IOS_LIQUID_GLASS

@Composable
internal fun isIosLiquidGlassSkin(): Boolean =
    LocalAppearanceSettings.current.isIosLiquidGlass()

@Composable
internal fun currentGlassStrength(): AppearanceGlassStrength =
    LocalAppearanceSettings.current.glassStrength

@Composable
internal fun currentGlassSpecularHighlightEnabled(): Boolean =
    LocalAppearanceSettings.current.glassSpecularHighlightEnabled

@Composable
internal fun currentLowPowerGlassThrottleEnabled(): Boolean =
    LocalAppearanceSettings.current.lowPowerGlassThrottleEnabled

/**
 * 构建 iOS 26（Apple HIG + Liquid Glass）语义色板。
 *
 * - 浅色模式采用经典 Apple System Grouped Background（#F2F2F7）与纯白卡片形成空间层次；
 * - 深色模式采用深空黑/OLED 纯黑画布配 #1C1C1E 次级分组卡片与 #2C2C2E 高阶胶囊底；
 * - 若未开启 Monet 动态取色，将强调色精确映射到苹果官方系统色（如 #007AFF / #0A84FF）。
 */
internal fun applyIosLiquidGlassColors(
    baseColors: Colors,
    appearance: AppearanceSettings,
    isDark: Boolean,
): Colors {
    val accent = if (appearance.monetEnabled) {
        baseColors.primary
    } else {
        appearance.accentColor.iosSystemAccent(isDark = isDark)
    }
    val onAccent = if (!appearance.monetEnabled && appearance.accentColor == AppearanceAccentColor.YELLOW && isDark) {
        Color(0xFF1C1C1E)
    } else {
        Color.White
    }
    val iosError = if (isDark) Color(0xFFFF453A) else Color(0xFFFF3B30)
    val errorContainer = iosError.copy(alpha = if (isDark) 0.20f else 0.12f)

    return if (isDark) {
        val bg = if (appearance.pureBlackEnabled) Color.Black else Color(0xFF0A0A0E)
        baseColors.copy(
            primary = accent,
            onPrimary = onAccent,
            primaryVariant = accent.copy(alpha = 0.86f),
            onPrimaryVariant = onAccent,
            primaryContainer = accent.copy(alpha = 0.22f),
            onPrimaryContainer = accent,
            disabledPrimary = accent.copy(alpha = 0.34f),
            disabledOnPrimary = onAccent.copy(alpha = 0.45f),
            disabledPrimaryButton = accent.copy(alpha = 0.34f),
            disabledOnPrimaryButton = onAccent.copy(alpha = 0.45f),
            disabledPrimarySlider = accent.copy(alpha = 0.34f),
            secondary = Color(0xFF2C2C2E),
            onSecondary = Color.White,
            secondaryContainer = Color(0xFF2C2C2E),
            onSecondaryContainer = Color(0xFFF2F2F7),
            tertiaryContainer = Color(0xFF3A3A3C),
            onTertiaryContainer = Color.White,
            error = iosError,
            onError = Color.White,
            errorContainer = errorContainer,
            onErrorContainer = iosError,
            background = bg,
            onBackground = Color.White,
            onBackgroundVariant = Color(0xFFEBEBF5).copy(alpha = 0.78f),
            surface = bg,
            onSurface = Color.White,
            surfaceVariant = Color(0xFF16161A),
            onSurfaceSecondary = Color(0xFFEBEBF5).copy(alpha = 0.78f),
            onSurfaceVariantSummary = Color(0xFF98989F),
            onSurfaceVariantActions = Color(0xFFAEAEB2),
            disabledOnSurface = Color(0xFF636366),
            surfaceContainer = Color(0xFF1C1C1E),
            onSurfaceContainer = Color.White,
            onSurfaceContainerVariant = Color(0xFFAEAEB2),
            surfaceContainerHigh = Color(0xFF2C2C2E),
            onSurfaceContainerHigh = Color.White,
            surfaceContainerHighest = Color(0xFF3A3A3C),
            onSurfaceContainerHighest = Color.White,
            outline = Color(0xFF48484A),
            dividerLine = Color(0x52545458),
            windowDimming = Color(0x73000000),
            sliderBackground = Color(0xFF3A3A3C),
        )
    } else {
        val groupedBg = Color(0xFFF2F2F7)
        baseColors.copy(
            primary = accent,
            onPrimary = onAccent,
            primaryVariant = accent.copy(alpha = 0.88f),
            onPrimaryVariant = onAccent,
            primaryContainer = accent.copy(alpha = 0.14f),
            onPrimaryContainer = accent,
            disabledPrimary = accent.copy(alpha = 0.42f),
            disabledOnPrimary = onAccent.copy(alpha = 0.82f),
            disabledPrimaryButton = accent.copy(alpha = 0.42f),
            disabledOnPrimaryButton = onAccent.copy(alpha = 0.82f),
            disabledPrimarySlider = accent.copy(alpha = 0.42f),
            secondary = Color(0xFFD9D9DE),
            onSecondary = Color.White,
            disabledSecondary = Color(0xFFE9E9EE),
            disabledOnSecondary = Color.White.copy(alpha = 0.72f),
            secondaryContainer = Color(0xFFE5E5EA),
            onSecondaryContainer = Color(0xFF1C1C1E),
            tertiaryContainer = Color(0xFFD1D1D6),
            onTertiaryContainer = Color(0xFF1C1C1E),
            error = iosError,
            onError = Color.White,
            errorContainer = errorContainer,
            onErrorContainer = iosError,
            background = groupedBg,
            onBackground = Color.Black,
            onBackgroundVariant = Color(0xFF3C3C43).copy(alpha = 0.78f),
            surface = groupedBg,
            onSurface = Color.Black,
            surfaceVariant = Color(0xFFE9E9EF),
            onSurfaceSecondary = Color(0xFF3C3C43).copy(alpha = 0.78f),
            onSurfaceVariantSummary = Color(0xFF8E8E93),
            onSurfaceVariantActions = Color(0xFF636366),
            disabledOnSurface = Color(0xFFC7C7CC),
            surfaceContainer = Color.White,
            onSurfaceContainer = Color.Black,
            onSurfaceContainerVariant = Color(0xFF636366),
            surfaceContainerHigh = Color(0xFFE5E5EA),
            onSurfaceContainerHigh = Color(0xFF1C1C1E),
            surfaceContainerHighest = Color(0xFFD1D1D6),
            onSurfaceContainerHighest = Color(0xFF1C1C1E),
            outline = Color(0xFFC6C6C8),
            dividerLine = Color(0x2E3C3C43),
            windowDimming = Color(0x47000000),
            sliderBackground = Color(0xFFE5E5EA),
        )
    }
}

/**
 * 为 iOS 风格微调标题与正文的光学字距与字重，贴近 Apple San Francisco 排版韵律。
 */
internal fun applyIosLiquidGlassTextStyles(base: TextStyles): TextStyles =
    base.copy(
        title1 = base.title1.copy(
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.4).sp,
        ),
        title2 = base.title2.copy(
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.3).sp,
        ),
        title3 = base.title3.copy(
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.2).sp,
        ),
        title4 = base.title4.copy(
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.15).sp,
        ),
        headline1 = base.headline1.copy(
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.15).sp,
        ),
        headline2 = base.headline2.copy(
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.1).sp,
        ),
        button = base.button.copy(
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.1).sp,
        ),
    )

private fun AppearanceAccentColor.iosSystemAccent(isDark: Boolean): Color = when (this) {
    AppearanceAccentColor.SYSTEM,
    AppearanceAccentColor.BLUE -> if (isDark) Color(0xFF0A84FF) else Color(0xFF007AFF)
    AppearanceAccentColor.PURPLE -> if (isDark) Color(0xFFBF5AF2) else Color(0xFFAF52DE)
    AppearanceAccentColor.PINK -> if (isDark) Color(0xFFFF375F) else Color(0xFFFF2D55)
    AppearanceAccentColor.RED -> if (isDark) Color(0xFFFF453A) else Color(0xFFFF3B30)
    AppearanceAccentColor.ORANGE -> if (isDark) Color(0xFFFF9F0A) else Color(0xFFFF9500)
    AppearanceAccentColor.YELLOW -> if (isDark) Color(0xFFFFD60A) else Color(0xFFD99B00)
    AppearanceAccentColor.GREEN -> if (isDark) Color(0xFF30D158) else Color(0xFF34C759)
    AppearanceAccentColor.TEAL -> if (isDark) Color(0xFF64D2FF) else Color(0xFF30B0C7)
}

/**
 * iOS 26 Liquid Glass 光学物理材质与阴影、高光描边配置。
 *
 * 默认主题继续返回 Miuix 原生预设，保证零回归；切换至 `IOS_LIQUID_GLASS` 后提供
 * 更高边缘折射率（IOR 1.48）、双光源镜面高光斜角边框与轻透混合材质。
 */
internal object EtaSkinGlass {
    @Composable
    fun glassStyle(
        isDark: Boolean,
        isIos: Boolean,
        strength: AppearanceGlassStrength = AppearanceGlassStrength.BALANCED,
        specularHighlightEnabled: Boolean = currentGlassSpecularHighlightEnabled(),
        lowPowerGlassThrottleEnabled: Boolean = currentLowPowerGlassThrottleEnabled(),
    ): GlassStyle {
        val base = GlassDefaults.style(isDark)
        if (!isIos) return base
        val ior = when (strength) {
            AppearanceGlassStrength.SUBTLE -> 1.40f
            AppearanceGlassStrength.BALANCED -> 1.48f
            AppearanceGlassStrength.CRYSTAL -> 1.56f
        }
        val reflectBoost = when (strength) {
            AppearanceGlassStrength.SUBTLE -> 0.85f
            AppearanceGlassStrength.BALANCED -> 1.0f
            AppearanceGlassStrength.CRYSTAL -> 1.22f
        }
        val edgeWidth = when (strength) {
            AppearanceGlassStrength.SUBTLE -> 1.0f
            AppearanceGlassStrength.BALANCED -> 1.2f
            AppearanceGlassStrength.CRYSTAL -> 1.38f
        }
        if (lowPowerGlassThrottleEnabled) {
            return base.copy(
                refract = GlassRefract(ior = 1.0f),
                reflect = GlassReflect(lighten = 0f, strength = 0f),
                edge = GlassEdge(width = 0.8f, pow = 1f, thickness = 0.8f, reflectOffset = 0f),
            )
        }
        return base.copy(
            refract = GlassRefract(ior = ior),
            reflect = GlassReflect(
                lighten = (if (isDark) 0.09f else 0.16f) * reflectBoost * if (specularHighlightEnabled) 1f else 0.45f,
                strength = ((if (isDark) 0.44f else 0.56f) * reflectBoost * if (specularHighlightEnabled) 1f else 0.45f).coerceAtMost(0.82f),
            ),
            edge = GlassEdge(
                width = edgeWidth,
                pow = 1.95f,
                thickness = if (strength == AppearanceGlassStrength.CRYSTAL) 1.3f else 1.15f,
                reflectOffset = 0.36f,
            ),
        )
    }

    @Composable
    fun capsuleMaterial(
        isDark: Boolean,
        isIos: Boolean,
        strength: AppearanceGlassStrength = AppearanceGlassStrength.BALANCED,
        specularHighlightEnabled: Boolean = currentGlassSpecularHighlightEnabled(),
        lowPowerGlassThrottleEnabled: Boolean = currentLowPowerGlassThrottleEnabled(),
    ): GlassMaterial {
        val base = GlassMaterials.puredThinGlass(isDark)
        if (!isIos) return base
        val alphaScale = when (strength) {
            AppearanceGlassStrength.SUBTLE -> 1.24f
            AppearanceGlassStrength.BALANCED -> 1.0f
            AppearanceGlassStrength.CRYSTAL -> 0.72f
        }
        val blur = when {
            lowPowerGlassThrottleEnabled -> 0.dp
            else -> when (strength) {
            AppearanceGlassStrength.SUBTLE -> 32.dp
            AppearanceGlassStrength.BALANCED -> if (isDark) 28.dp else 26.dp
            AppearanceGlassStrength.CRYSTAL -> 20.dp
            }
        }
        if (lowPowerGlassThrottleEnabled) {
            return base.copy(
                blurRadius = 0.dp,
                first = GlassColorLayer(
                    (if (isDark) Color(0xFF1E2028) else Color.White).copy(alpha = if (isDark) 0.60f else 0.72f),
                    GlassColorBlendMode.SrcOver,
                ),
                second = GlassColorLayer(Color.Transparent, GlassColorBlendMode.SrcOver),
                third = GlassColorLayer(Color.Transparent, GlassColorBlendMode.SrcOver),
            )
        }
        return if (isDark) {
            base.copy(
                blurRadius = blur,
                first = GlassColorLayer(
                    Color(0xFF1E2028).copy(alpha = (0.48f * alphaScale).coerceIn(0.28f, 0.78f)),
                    GlassColorBlendMode.SrcOver,
                ),
                second = GlassColorLayer(
                    Color.White.copy(alpha = (if (strength == AppearanceGlassStrength.CRYSTAL) 0.13f else 0.09f) * if (specularHighlightEnabled) 1f else 0.35f),
                    GlassColorBlendMode.PlusLighter,
                ),
                third = GlassColorLayer(Color(0xFF333B4D).copy(alpha = 0.14f), GlassColorBlendMode.SoftLight),
            )
        } else {
            base.copy(
                blurRadius = blur,
                first = GlassColorLayer(
                    Color.White.copy(alpha = (0.52f * alphaScale).coerceIn(0.32f, 0.80f)),
                    GlassColorBlendMode.SrcOver,
                ),
                second = GlassColorLayer(
                    Color.White.copy(alpha = (if (strength == AppearanceGlassStrength.CRYSTAL) 0.32f else 0.25f) * if (specularHighlightEnabled) 1f else 0.35f),
                    GlassColorBlendMode.PlusLighter,
                ),
                third = GlassColorLayer(Color(0xFFEAF1FF).copy(alpha = 0.10f), GlassColorBlendMode.SoftLight),
            )
        }
    }

    @Composable
    fun inputMaterial(
        isDark: Boolean,
        isIos: Boolean,
        strength: AppearanceGlassStrength = AppearanceGlassStrength.BALANCED,
        specularHighlightEnabled: Boolean = currentGlassSpecularHighlightEnabled(),
        lowPowerGlassThrottleEnabled: Boolean = currentLowPowerGlassThrottleEnabled(),
    ): GlassMaterial {
        val base = GlassMaterials.puredThinGlass(isDark)
        if (!isIos) return base
        val alphaScale = when (strength) {
            AppearanceGlassStrength.SUBTLE -> 1.18f
            AppearanceGlassStrength.BALANCED -> 1.0f
            AppearanceGlassStrength.CRYSTAL -> 0.76f
        }
        val blur = when {
            lowPowerGlassThrottleEnabled -> 0.dp
            else -> when (strength) {
            AppearanceGlassStrength.SUBTLE -> 34.dp
            AppearanceGlassStrength.BALANCED -> 30.dp
            AppearanceGlassStrength.CRYSTAL -> 22.dp
            }
        }
        if (lowPowerGlassThrottleEnabled) {
            return base.copy(
                blurRadius = 0.dp,
                first = GlassColorLayer(
                    (if (isDark) Color(0xFF1C1C1E) else Color.White).copy(alpha = if (isDark) 0.68f else 0.78f),
                    GlassColorBlendMode.SrcOver,
                ),
                second = GlassColorLayer(Color.Transparent, GlassColorBlendMode.SrcOver),
                third = GlassColorLayer(Color.Transparent, GlassColorBlendMode.SrcOver),
            )
        }
        return if (isDark) {
            base.copy(
                blurRadius = blur,
                first = GlassColorLayer(
                    Color(0xFF1C1C1E).copy(alpha = (0.66f * alphaScale).coerceIn(0.42f, 0.86f)),
                    GlassColorBlendMode.SrcOver,
                ),
                second = GlassColorLayer(
                    Color.White.copy(alpha = (if (strength == AppearanceGlassStrength.CRYSTAL) 0.11f else 0.075f) * if (specularHighlightEnabled) 1f else 0.35f),
                    GlassColorBlendMode.PlusLighter,
                ),
                third = GlassColorLayer(Color(0xFF2C2C2E).copy(alpha = 0.16f), GlassColorBlendMode.SoftLight),
            )
        } else {
            base.copy(
                blurRadius = blur,
                first = GlassColorLayer(
                    Color.White.copy(alpha = (0.68f * alphaScale).coerceIn(0.46f, 0.88f)),
                    GlassColorBlendMode.SrcOver,
                ),
                second = GlassColorLayer(
                    Color.White.copy(alpha = (if (strength == AppearanceGlassStrength.CRYSTAL) 0.34f else 0.28f) * if (specularHighlightEnabled) 1f else 0.35f),
                    GlassColorBlendMode.PlusLighter,
                ),
                third = GlassColorLayer(Color(0xFFF2F2F7).copy(alpha = 0.14f), GlassColorBlendMode.SoftLight),
            )
        }
    }

    @Composable
    fun edgeStroke(
        isDark: Boolean,
        isIos: Boolean,
        large: Boolean = false,
        strength: AppearanceGlassStrength = AppearanceGlassStrength.BALANCED,
        specularHighlightEnabled: Boolean = currentGlassSpecularHighlightEnabled(),
        lowPowerGlassThrottleEnabled: Boolean = currentLowPowerGlassThrottleEnabled(),
    ): EdgeStroke {
        val base = GlassEdgeStrokes.forTheme(
            isDark = isDark,
            light = if (large) GlassEdgeStrokes.MiddleLight else GlassEdgeStrokes.SmallLight,
            dark = if (large) GlassEdgeStrokes.MiddleDark else GlassEdgeStrokes.SmallDark,
        )
        if (!isIos) return base
        val boost = when (strength) {
            AppearanceGlassStrength.SUBTLE -> 0.78f
            AppearanceGlassStrength.BALANCED -> 1.0f
            AppearanceGlassStrength.CRYSTAL -> 1.24f
        }
        return base.copy(
            width = if (large) 1.25.dp else 1.0.dp,
            bevel = if (large) 1.25.dp else 1.0.dp,
            color = if (isDark) {
                Color.White.copy(alpha = ((if (lowPowerGlassThrottleEnabled) 0.12f else 0.24f) * boost).coerceAtMost(0.42f))
            } else {
                Color.White.copy(alpha = ((if (specularHighlightEnabled) 0.86f else 0.40f) * boost).coerceAtMost(0.98f))
            },
            primary = EdgeLightSource(
                x = -0.68f,
                y = -0.74f,
                z = 0.56f,
                color = Color.White,
                intensity = ((if (isDark) 0.46f else 0.94f) * boost * if (specularHighlightEnabled) 1f else 0.35f).coerceAtMost(1.0f),
            ),
            secondary = EdgeLightSource(
                x = 0.68f,
                y = 0.74f,
                z = 0.44f,
                color = if (isDark) Color(0xFFB3CCFF) else Color.White,
                intensity = ((if (isDark) 0.18f else 0.44f) * boost * if (specularHighlightEnabled) 1f else 0.35f).coerceAtMost(0.75f),
            ),
            peak = EdgePeak.Dual,
        )
    }

    @Composable
    fun shadow(
        isIos: Boolean,
        floating: Boolean = false,
        lowPowerGlassThrottleEnabled: Boolean = currentLowPowerGlassThrottleEnabled(),
    ): GlassShadow = if (lowPowerGlassThrottleEnabled) {
        GlassShadows.Regular
    } else if (floating || isIos) GlassShadows.Float else GlassShadows.Regular
}

/**
 * iOS 26 弥散渐变画布背景，放置在首页 `captureGlassBackdrop` 底层，
 * 让顶栏胶囊、模型选择器与底部液态玻璃输入框折射出层次丰富的柔光色晕。
 */
@Composable
internal fun IosAmbientBackdrop(
    modifier: Modifier = Modifier,
) {
    val appearance = LocalAppearanceSettings.current
    if (!appearance.isIosLiquidGlass() || appearance.backdropPreset == AppearanceBackdropPreset.NONE) {
        return
    }
    val isDark = MiuixTheme.colorScheme.background.luminance() < 0.5f
    val alphaFactor = when {
        isDark && appearance.pureBlackEnabled -> 0.55f
        isDark -> 0.85f
        else -> 1.0f
    }
    val (orb1, orb2, orb3) = when (appearance.backdropPreset) {
        AppearanceBackdropPreset.AURORA_BLUE -> if (isDark) {
            Triple(Color(0xFF0A84FF), Color(0xFF5E5CE6), Color(0xFF30D5C8))
        } else {
            Triple(Color(0xFF64B5FF), Color(0xFF9F9BFF), Color(0xFF7BE8E0))
        }
        AppearanceBackdropPreset.SUNSET_GLASS -> if (isDark) {
            Triple(Color(0xFFFF6B4A), Color(0xFFBF5AF2), Color(0xFFFF9F0A))
        } else {
            Triple(Color(0xFFFF9E80), Color(0xFFD79BFF), Color(0xFFFFD180))
        }
        AppearanceBackdropPreset.EMERALD_MIST -> if (isDark) {
            Triple(Color(0xFF30D158), Color(0xFF00B8D4), Color(0xFF64D2FF))
        } else {
            Triple(Color(0xFF7CE8A5), Color(0xFF72E2E8), Color(0xFF99CCFF))
        }
        AppearanceBackdropPreset.LAVENDER_SILK -> if (isDark) {
            Triple(Color(0xFFBF5AF2), Color(0xFFFF375F), Color(0xFF5E5CE6))
        } else {
            Triple(Color(0xFFD6A4FF), Color(0xFFFF9EB8), Color(0xFFA8B5FF))
        }
        AppearanceBackdropPreset.NONE -> return
    }
    val baseAlpha = (if (isDark) 0.24f else 0.28f) * alphaFactor
    val midAlpha = (if (isDark) 0.18f else 0.22f) * alphaFactor
    val bottomAlpha = (if (isDark) 0.16f else 0.20f) * alphaFactor

    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(orb1.copy(alpha = baseAlpha), Color.Transparent),
                center = Offset(w * 0.16f, h * 0.10f),
                radius = w * 0.92f,
            ),
        )
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(orb2.copy(alpha = midAlpha), Color.Transparent),
                center = Offset(w * 0.88f, h * 0.28f),
                radius = w * 0.86f,
            ),
        )
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(orb3.copy(alpha = bottomAlpha), Color.Transparent),
                center = Offset(w * 0.50f, h * 0.92f),
                radius = w * 0.95f,
            ),
        )
    }
}
