package io.github.mangi.eta.ui.components

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DshThemeConfigTest {

    @Test
    fun `hex parse and format round trip`() {
        assertEquals(0x3B82F6, DshColorMath.parseHexRgb("#3B82F6"))
        assertEquals(0x3B82F6, DshColorMath.parseHexRgb("3b82f6"))
        assertEquals("#3B82F6", DshColorMath.formatHexRgb(0x3B82F6))
        assertNull(DshColorMath.parseHexRgb("#12345"))
        assertNull(DshColorMath.parseHexRgb("ZZZZZZ"))
    }

    @Test
    fun `hsv and rgb conversion round trip stays close`() {
        val samples = listOf(0x3B82F6, 0x22C55E, 0xD97706, 0x7C3AED, 0x18181B, 0xF4F4F5)
        samples.forEach { rgb ->
            val hsv = DshColorMath.rgbToHsv(rgb)
            val restored = DshColorMath.hsvToRgb(hsv[0], hsv[1], hsv[2])
            val dr = kotlin.math.abs(((rgb ushr 16) and 0xFF) - ((restored ushr 16) and 0xFF))
            val dg = kotlin.math.abs(((rgb ushr 8) and 0xFF) - ((restored ushr 8) and 0xFF))
            val db = kotlin.math.abs((rgb and 0xFF) - (restored and 0xFF))
            assertTrue("RGB round-trip drift too large for ${DshColorMath.formatHexRgb(rgb)}", dr <= 2 && dg <= 2 && db <= 2)
        }
    }

    @Test
    fun `resolve theme tokens differentiates surface styles and chart modes`() {
        val standard = resolveDshThemeTokens(DshThemePreset.DSH_DEFAULT.toConfig(), isDark = false)
        val tinted = resolveDshThemeTokens(
            DshThemePreset.CYBER_VIOLET.toConfig().copy(surfaceStyle = DshSurfaceStyle.TINTED),
            isDark = false,
        )
        val wireframe = resolveDshThemeTokens(
            DshThemePreset.INK_CONTRAST.toConfig(),
            isDark = true,
        )

        assertEquals(1.dp, standard.borderWidth)
        assertEquals(1.3.dp, wireframe.borderWidth)
        assertEquals(8.dp, wireframe.cornerRadius)
        assertNotEquals(standard.cardBackground, tinted.cardBackground)

        // 主色衍生阶模式应当产出与多维语义模式不同的衍生辅助色
        val semanticOrange = standard.orange
        val monoOrange = resolveDshThemeTokens(
            DshThemePreset.DSH_DEFAULT.toConfig().copy(chartColorMode = DshChartColorMode.MONOCHROME),
            isDark = false,
        ).orange
        assertNotEquals(semanticOrange, monoOrange)
    }

    @Test
    fun `share code encode and decode round trip`() {
        val original = DshThemeConfig(
            presetId = null,
            accentRgb = 0x7C3AED,
            secondaryRgb = 0x06B6D4,
            surfaceStyle = DshSurfaceStyle.TINTED,
            chartColorMode = DshChartColorMode.MONOCHROME,
            cornerRadiusDp = 16,
        )
        val encoded = DshColorMath.encodeShareCode(original)
        val decoded = DshColorMath.decodeShareCode(encoded)
        assertEquals(original, decoded)
        assertNull(DshColorMath.decodeShareCode("BAD:123"))
        assertNull(DshColorMath.decodeShareCode("ETA1:#GGGGGG,#22C55E,standard,semantic,12"))
    }
}
