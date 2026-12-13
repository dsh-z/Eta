package io.github.mangi.eta.ui.components

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 卡片表面基底风格（仅作用于 Token 看板与上下文洞察抽屉）。 */
internal enum class DshSurfaceStyle(val id: String, val label: String) {
    STANDARD("standard", "标准纯底"),
    TINTED("tinted", "主色微染"),
    WIREFRAME("wireframe", "高对比线框"),
    ;

    companion object {
        fun fromId(id: String?): DshSurfaceStyle = entries.firstOrNull { it.id == id } ?: STANDARD
    }
}

/** 图表与 8 维/6 维细分色系模式。 */
internal enum class DshChartColorMode(val id: String, val label: String) {
    SEMANTIC("semantic", "多维语义色"),
    MONOCHROME("monochrome", "主色衍生阶"),
    ;

    companion object {
        fun fromId(id: String?): DshChartColorMode = entries.firstOrNull { it.id == id } ?: SEMANTIC
    }
}

/** 精选预设主题包（6 套一键切换）。 */
internal enum class DshThemePreset(
    val id: String,
    val label: String,
    val accentRgb: Int,
    val secondaryRgb: Int,
    val surfaceStyle: DshSurfaceStyle,
    val chartColorMode: DshChartColorMode,
    val cornerRadiusDp: Int = 12,
) {
    DSH_DEFAULT(
        id = "dsh_default",
        label = "DSH 原版",
        accentRgb = 0x3B82F6,
        secondaryRgb = 0x22C55E,
        surfaceStyle = DshSurfaceStyle.STANDARD,
        chartColorMode = DshChartColorMode.SEMANTIC,
        cornerRadiusDp = 12,
    ),
    GRAPHITE_MINIMAL(
        id = "graphite_minimal",
        label = "极简石墨",
        accentRgb = 0x475569,
        secondaryRgb = 0x0EA5E9,
        surfaceStyle = DshSurfaceStyle.STANDARD,
        chartColorMode = DshChartColorMode.MONOCHROME,
        cornerRadiusDp = 10,
    ),
    FOREST_SAGE(
        id = "forest_sage",
        label = "森系护眼",
        accentRgb = 0x15803D,
        secondaryRgb = 0x0D9488,
        surfaceStyle = DshSurfaceStyle.TINTED,
        chartColorMode = DshChartColorMode.SEMANTIC,
        cornerRadiusDp = 12,
    ),
    AMBER_WARM(
        id = "amber_warm",
        label = "琥珀暖金",
        accentRgb = 0xD97706,
        secondaryRgb = 0x059669,
        surfaceStyle = DshSurfaceStyle.TINTED,
        chartColorMode = DshChartColorMode.SEMANTIC,
        cornerRadiusDp = 14,
    ),
    CYBER_VIOLET(
        id = "cyber_violet",
        label = "极客紫青",
        accentRgb = 0x7C3AED,
        secondaryRgb = 0x06B6D4,
        surfaceStyle = DshSurfaceStyle.TINTED,
        chartColorMode = DshChartColorMode.SEMANTIC,
        cornerRadiusDp = 12,
    ),
    INK_CONTRAST(
        id = "ink_contrast",
        label = "高对比线框",
        accentRgb = 0x2563EB,
        secondaryRgb = 0x16A34A,
        surfaceStyle = DshSurfaceStyle.WIREFRAME,
        chartColorMode = DshChartColorMode.MONOCHROME,
        cornerRadiusDp = 8,
    ),
    ;

    fun toConfig(): DshThemeConfig = DshThemeConfig(
        presetId = id,
        accentRgb = accentRgb,
        secondaryRgb = secondaryRgb,
        surfaceStyle = surfaceStyle,
        chartColorMode = chartColorMode,
        cornerRadiusDp = cornerRadiusDp,
    )

    companion object {
        fun fromId(id: String?): DshThemePreset? = entries.firstOrNull { it.id == id }
    }
}

/** DIY 主题配色完整配置。 */
internal data class DshThemeConfig(
    val presetId: String? = DshThemePreset.DSH_DEFAULT.id,
    val accentRgb: Int = DshThemePreset.DSH_DEFAULT.accentRgb,
    val secondaryRgb: Int = DshThemePreset.DSH_DEFAULT.secondaryRgb,
    val surfaceStyle: DshSurfaceStyle = DshSurfaceStyle.STANDARD,
    val chartColorMode: DshChartColorMode = DshChartColorMode.SEMANTIC,
    val cornerRadiusDp: Int = 12,
)

/** 解析后的运行时色板（适配浅色/深色模式）。 */
internal data class DshResolvedTheme(
    val cardBackground: Color,
    val cardSubtleBackground: Color,
    val cardBorder: Color,
    val dividerColor: Color,
    val borderWidth: Dp,
    val cornerRadius: Dp,
    val blue: Color,
    val green: Color,
    val orange: Color,
    val purple: Color,
    val cyan: Color,
    val pink: Color,
    val indigo: Color,
    val teal: Color,
    val red: Color,
)

internal object DshColorMath {
    fun parseHexRgb(raw: String): Int? {
        val cleaned = raw.trim().removePrefix("#")
        if (cleaned.length != 6) return null
        return cleaned.toIntOrNull(16)?.and(0xFFFFFF)
    }

    fun formatHexRgb(rgb: Int): String = String.format("#%06X", rgb and 0xFFFFFF)

    /** 编码为便于微信/群聊复制的短分享码，例如：ETA1:#3B82F6,#22C55E,standard,semantic,12 */
    fun encodeShareCode(config: DshThemeConfig): String = buildString {
        append("ETA1:")
        append(formatHexRgb(config.accentRgb))
        append(',')
        append(formatHexRgb(config.secondaryRgb))
        append(',')
        append(config.surfaceStyle.id)
        append(',')
        append(config.chartColorMode.id)
        append(',')
        append(config.cornerRadiusDp.coerceIn(6, 18))
    }

    /** 解析分享码；格式不合法时返回 null。 */
    fun decodeShareCode(raw: String): DshThemeConfig? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("ETA1:", ignoreCase = true)) return null
        val parts = trimmed.substring(5).split(',')
        if (parts.size < 4) return null
        val accent = parseHexRgb(parts[0]) ?: return null
        val secondary = parseHexRgb(parts[1]) ?: return null
        val surface = DshSurfaceStyle.entries.firstOrNull { it.id.equals(parts[2].trim(), ignoreCase = true) } ?: return null
        val chartMode = DshChartColorMode.entries.firstOrNull { it.id.equals(parts[3].trim(), ignoreCase = true) } ?: return null
        val corner = parts.getOrNull(4)?.trim()?.toIntOrNull()?.coerceIn(6, 18) ?: 12
        return DshThemeConfig(
            presetId = null,
            accentRgb = accent,
            secondaryRgb = secondary,
            surfaceStyle = surface,
            chartColorMode = chartMode,
            cornerRadiusDp = corner,
        )
    }

    fun rgbToColor(rgb: Int): Color = Color(
        red = ((rgb ushr 16) and 0xFF) / 255f,
        green = ((rgb ushr 8) and 0xFF) / 255f,
        blue = (rgb and 0xFF) / 255f,
    )

    fun blendRgb(baseRgb: Int, tintRgb: Int, ratio: Float): Int {
        val t = ratio.coerceIn(0f, 1f)
        val br = (baseRgb ushr 16) and 0xFF
        val bg = (baseRgb ushr 8) and 0xFF
        val bb = baseRgb and 0xFF
        val tr = (tintRgb ushr 16) and 0xFF
        val tg = (tintRgb ushr 8) and 0xFF
        val tb = tintRgb and 0xFF
        val r = (br + (tr - br) * t).roundToInt().coerceIn(0, 255)
        val g = (bg + (tg - bg) * t).roundToInt().coerceIn(0, 255)
        val b = (bb + (tb - bb) * t).roundToInt().coerceIn(0, 255)
        return (r shl 16) or (g shl 8) or b
    }

    fun hsvToRgb(hue: Float, saturation: Float, value: Float): Int {
        val h = ((hue % 360f) + 360f) % 360f
        val s = saturation.coerceIn(0f, 1f)
        val v = value.coerceIn(0f, 1f)
        val c = v * s
        val x = c * (1f - abs((h / 60f) % 2f - 1f))
        val m = v - c
        val (rf, gf, bf) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val r = ((rf + m) * 255f).roundToInt().coerceIn(0, 255)
        val g = ((gf + m) * 255f).roundToInt().coerceIn(0, 255)
        val b = ((bf + m) * 255f).roundToInt().coerceIn(0, 255)
        return (r shl 16) or (g shl 8) or b
    }

    fun rgbToHsv(rgb: Int): FloatArray {
        val r = ((rgb ushr 16) and 0xFF) / 255f
        val g = ((rgb ushr 8) and 0xFF) / 255f
        val b = (rgb and 0xFF) / 255f
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val delta = maxC - minC
        val hue = when {
            delta < 1e-5f -> 0f
            maxC == r -> 60f * (((g - b) / delta) % 6f)
            maxC == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }.let { if (it < 0f) it + 360f else it }
        val saturation = if (maxC < 1e-5f) 0f else delta / maxC
        return floatArrayOf(hue, saturation, maxC)
    }

    /** 深色模式下自动提升低亮度色彩可读性；浅色模式下适度稳住过高亮度。 */
    fun adaptAccentForTheme(rgb: Int, isDark: Boolean): Int {
        val hsv = rgbToHsv(rgb)
        return if (isDark) {
            hsvToRgb(
                hue = hsv[0],
                saturation = (hsv[1] * 0.88f).coerceIn(0f, 0.92f),
                value = max(hsv[2], 0.78f).coerceAtMost(0.96f),
            )
        } else {
            hsvToRgb(
                hue = hsv[0],
                saturation = hsv[1],
                value = min(hsv[2], 0.84f).coerceAtLeast(0.28f),
            )
        }
    }

    /** 借鉴 MaterialKolor 思路：由单一主色衍生和谐的 8 维图表阶色。 */
    fun deriveTonalScaleColor(seedRgb: Int, hueOffset: Float, satScale: Float, valShift: Float, isDark: Boolean): Int {
        val hsv = rgbToHsv(seedRgb)
        val baseV = if (isDark) max(hsv[2], 0.72f) else min(hsv[2], 0.82f)
        return hsvToRgb(
            hue = (hsv[0] + hueOffset + 360f) % 360f,
            saturation = (hsv[1] * satScale).coerceIn(0.18f, 0.92f),
            value = (baseV + valShift).coerceIn(0.32f, 0.96f),
        )
    }
}

/** 纯函数主题解析器：根据用户配置与明暗模式生成完整色板。 */
internal fun resolveDshThemeTokens(config: DshThemeConfig, isDark: Boolean): DshResolvedTheme {
    val accentRgb = DshColorMath.adaptAccentForTheme(config.accentRgb, isDark)
    val secondaryRgb = DshColorMath.adaptAccentForTheme(config.secondaryRgb, isDark)

    val (cardBgRgb, subtleBgRgb, borderRgb, dividerRgb, borderDp) = when (config.surfaceStyle) {
        DshSurfaceStyle.STANDARD -> {
            if (isDark) {
                SurfaceTuple(0x1B1C1F, 0x23252A, 0x2E3036, 0x2A2C32, 1.dp)
            } else {
                SurfaceTuple(0xFFFFFF, 0xF6F7F9, 0xE5E7EB, 0xECEEF2, 1.dp)
            }
        }
        DshSurfaceStyle.TINTED -> {
            if (isDark) {
                SurfaceTuple(
                    card = DshColorMath.blendRgb(0x191B1F, accentRgb, 0.08f),
                    subtle = DshColorMath.blendRgb(0x21242B, accentRgb, 0.13f),
                    border = DshColorMath.blendRgb(0x2D313B, accentRgb, 0.24f),
                    divider = DshColorMath.blendRgb(0x282B33, accentRgb, 0.18f),
                    borderWidth = 1.dp,
                )
            } else {
                SurfaceTuple(
                    card = DshColorMath.blendRgb(0xFFFFFF, accentRgb, 0.04f),
                    subtle = DshColorMath.blendRgb(0xF5F7FA, accentRgb, 0.09f),
                    border = DshColorMath.blendRgb(0xE2E6EE, accentRgb, 0.22f),
                    divider = DshColorMath.blendRgb(0xEAEFF5, accentRgb, 0.14f),
                    borderWidth = 1.dp,
                )
            }
        }
        DshSurfaceStyle.WIREFRAME -> {
            if (isDark) {
                SurfaceTuple(0x111214, 0x1A1C20, DshColorMath.blendRgb(0x52555E, accentRgb, 0.30f), 0x2E3138, 1.3.dp)
            } else {
                SurfaceTuple(0xFFFFFF, 0xF4F4F5, DshColorMath.blendRgb(0x9CA3AF, accentRgb, 0.30f), 0xD4D4D8, 1.3.dp)
            }
        }
    }

    val blue = DshColorMath.rgbToColor(accentRgb)
    val green = DshColorMath.rgbToColor(secondaryRgb)
    val red = DshColorMath.rgbToColor(if (isDark) 0xF87171 else 0xEF4444)

    val (orange, purple, cyan, pink, indigo, teal) = if (config.chartColorMode == DshChartColorMode.MONOCHROME) {
        ChartSixTuple(
            orange = DshColorMath.rgbToColor(DshColorMath.deriveTonalScaleColor(accentRgb, 28f, 0.72f, 0.06f, isDark)),
            purple = DshColorMath.rgbToColor(DshColorMath.deriveTonalScaleColor(accentRgb, -28f, 0.78f, -0.04f, isDark)),
            cyan = DshColorMath.rgbToColor(DshColorMath.deriveTonalScaleColor(accentRgb, 14f, 0.56f, 0.10f, isDark)),
            pink = DshColorMath.rgbToColor(DshColorMath.deriveTonalScaleColor(accentRgb, -42f, 0.62f, 0.08f, isDark)),
            indigo = DshColorMath.rgbToColor(DshColorMath.deriveTonalScaleColor(accentRgb, -14f, 0.90f, -0.08f, isDark)),
            teal = DshColorMath.rgbToColor(DshColorMath.deriveTonalScaleColor(secondaryRgb, 12f, 0.70f, 0.04f, isDark)),
        )
    } else {
        ChartSixTuple(
            orange = DshColorMath.rgbToColor(if (isDark) 0xFB923C else 0xF97316),
            purple = DshColorMath.rgbToColor(if (isDark) 0xA78BFA else 0x8B5CF6),
            cyan = DshColorMath.rgbToColor(if (isDark) 0x22D3EE else 0x06B6D4),
            pink = DshColorMath.rgbToColor(if (isDark) 0xF472B6 else 0xEC4899),
            indigo = DshColorMath.rgbToColor(if (isDark) 0x818CF8 else 0x6366F1),
            teal = DshColorMath.rgbToColor(if (isDark) 0x2DD4BF else 0x14B8A6),
        )
    }

    return DshResolvedTheme(
        cardBackground = DshColorMath.rgbToColor(cardBgRgb),
        cardSubtleBackground = DshColorMath.rgbToColor(subtleBgRgb),
        cardBorder = DshColorMath.rgbToColor(borderRgb),
        dividerColor = DshColorMath.rgbToColor(dividerRgb),
        borderWidth = borderDp,
        cornerRadius = config.cornerRadiusDp.coerceIn(6, 18).dp,
        blue = blue,
        green = green,
        orange = orange,
        purple = purple,
        cyan = cyan,
        pink = pink,
        indigo = indigo,
        teal = teal,
        red = red,
    )
}

private data class SurfaceTuple(
    val card: Int,
    val subtle: Int,
    val border: Int,
    val divider: Int,
    val borderWidth: Dp,
)

private data class ChartSixTuple(
    val orange: Color,
    val purple: Color,
    val cyan: Color,
    val pink: Color,
    val indigo: Color,
    val teal: Color,
)

/** 看板与抽屉共享的轻量主题持久化仓储。 */
internal object DshThemeStore {
    private const val PREFS_NAME = "eta_dsh_theme"
    private const val KEY_PRESET = "preset_id"
    private const val KEY_ACCENT = "accent_rgb"
    private const val KEY_SECONDARY = "secondary_rgb"
    private const val KEY_SURFACE = "surface_style"
    private const val KEY_CHART_MODE = "chart_mode"
    private const val KEY_CORNER = "corner_dp"

    private val _configFlow = MutableStateFlow(DshThemeConfig())
    val configFlow: StateFlow<DshThemeConfig> = _configFlow.asStateFlow()

    @Volatile
    private var loaded = false

    fun ensureLoaded(context: Context): DshThemeConfig {
        if (!loaded) {
            synchronized(this) {
                if (!loaded) {
                    val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    val presetId = prefs.getString(KEY_PRESET, DshThemePreset.DSH_DEFAULT.id)
                    val accent = prefs.getInt(KEY_ACCENT, DshThemePreset.DSH_DEFAULT.accentRgb)
                    val secondary = prefs.getInt(KEY_SECONDARY, DshThemePreset.DSH_DEFAULT.secondaryRgb)
                    val surface = DshSurfaceStyle.fromId(prefs.getString(KEY_SURFACE, null))
                    val chartMode = DshChartColorMode.fromId(prefs.getString(KEY_CHART_MODE, null))
                    val corner = prefs.getInt(KEY_CORNER, 12).coerceIn(6, 18)
                    _configFlow.value = DshThemeConfig(
                        presetId = presetId,
                        accentRgb = accent,
                        secondaryRgb = secondary,
                        surfaceStyle = surface,
                        chartColorMode = chartMode,
                        cornerRadiusDp = corner,
                    )
                    loaded = true
                }
            }
        }
        return _configFlow.value
    }

    fun save(context: Context, config: DshThemeConfig) {
        loaded = true
        _configFlow.value = config
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PRESET, config.presetId)
            .putInt(KEY_ACCENT, config.accentRgb and 0xFFFFFF)
            .putInt(KEY_SECONDARY, config.secondaryRgb and 0xFFFFFF)
            .putString(KEY_SURFACE, config.surfaceStyle.id)
            .putString(KEY_CHART_MODE, config.chartColorMode.id)
            .putInt(KEY_CORNER, config.cornerRadiusDp.coerceIn(6, 18))
            .apply()
    }

    fun reset(context: Context) {
        save(context, DshThemePreset.DSH_DEFAULT.toConfig())
    }
}
