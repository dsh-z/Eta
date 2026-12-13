package io.github.mangi.eta.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppearanceSettingsTest {
    @Test
    fun defaultsPreserveExistingAppearanceBehavior() {
        val settings = AppearanceSettings()

        assertEquals(AppearanceUiStyle.IOS_LIQUID_GLASS, settings.uiStyle)
        assertEquals(AppearanceBackdropPreset.AURORA_BLUE, settings.backdropPreset)
        assertEquals(AppearanceGlassStrength.BALANCED, settings.glassStrength)
        assertTrue(settings.showExtendedPaneShortcuts)
        assertEquals(AppearanceThemeMode.SYSTEM, settings.themeMode)
        assertFalse(settings.monetEnabled)
        assertTrue(settings.progressiveBlurEnabled)
        assertTrue(settings.swipeDismissEnabled)
        assertTrue(settings.predictiveBackEnabled)
        assertTrue(settings.glassSpecularHighlightEnabled)
        assertFalse(settings.lowPowerGlassThrottleEnabled)
    }

    @Test
    fun newFieldsRoundTripAndDecodeFromLegacyPayload() {
        val enabled = AppearanceSettings(glassSpecularHighlightEnabled = false, lowPowerGlassThrottleEnabled = true)
        val json = kotlinx.serialization.json.Json { encodeDefaults = true }
        val decoded = json.decodeFromString<AppearanceSettings>(json.encodeToString(enabled))

        assertFalse(decoded.glassSpecularHighlightEnabled)
        assertTrue(decoded.lowPowerGlassThrottleEnabled)

        val legacy = json.decodeFromString<AppearanceSettings>("{\"uiStyle\":\"DEFAULT\"}")
        assertTrue(legacy.glassSpecularHighlightEnabled)
        assertFalse(legacy.lowPowerGlassThrottleEnabled)
    }

    @Test
    fun invalidPersistedEnumsFallBackToStableDefaults() {
        assertEquals(AppearanceUiStyle.IOS_LIQUID_GLASS, AppearanceUiStyle.fromPersistedValue("unknown"))
        assertEquals(AppearanceUiStyle.DEFAULT, AppearanceUiStyle.fromPersistedValue("default"))
        assertEquals(AppearanceUiStyle.IOS_LIQUID_GLASS, AppearanceUiStyle.fromPersistedValue("ios_liquid_glass"))
        assertEquals(AppearanceBackdropPreset.AURORA_BLUE, AppearanceBackdropPreset.fromPersistedValue("unknown"))
        assertEquals(AppearanceBackdropPreset.NONE, AppearanceBackdropPreset.fromPersistedValue("none"))
        assertEquals(AppearanceBackdropPreset.SUNSET_GLASS, AppearanceBackdropPreset.fromPersistedValue("sunset_glass"))
        assertEquals(AppearanceGlassStrength.BALANCED, AppearanceGlassStrength.fromPersistedValue(null))
        assertEquals(AppearanceGlassStrength.CRYSTAL, AppearanceGlassStrength.fromPersistedValue("crystal"))
        assertEquals(AppearanceThemeMode.SYSTEM, AppearanceThemeMode.fromPersistedValue("unknown"))
        assertEquals(AppearancePaletteStyle.TONAL_SPOT, AppearancePaletteStyle.fromPersistedValue(null))
        assertEquals(AppearancePaletteStyle.CMF, AppearancePaletteStyle.fromPersistedValue("cmf"))
        assertEquals(AppearanceAccentColor.SYSTEM, AppearanceAccentColor.fromPersistedValue(""))
    }
}
