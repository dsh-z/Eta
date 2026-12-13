package io.github.mangi.eta.data.model

import kotlinx.serialization.Serializable

@Serializable
data class AppearanceSettings(
    val uiStyle: AppearanceUiStyle = AppearanceUiStyle.IOS_LIQUID_GLASS,
    val backdropPreset: AppearanceBackdropPreset = AppearanceBackdropPreset.AURORA_BLUE,
    val glassStrength: AppearanceGlassStrength = AppearanceGlassStrength.BALANCED,
    val showExtendedPaneShortcuts: Boolean = true,
    val themeMode: AppearanceThemeMode = AppearanceThemeMode.SYSTEM,
    val monetEnabled: Boolean = false,
    val paletteStyle: AppearancePaletteStyle = AppearancePaletteStyle.TONAL_SPOT,
    val accentColor: AppearanceAccentColor = AppearanceAccentColor.SYSTEM,
    val pureBlackEnabled: Boolean = false,
    val progressiveBlurEnabled: Boolean = true,
    val swipeDismissEnabled: Boolean = true,
    val predictiveBackEnabled: Boolean = true,
    val glassSpecularHighlightEnabled: Boolean = true,
    val lowPowerGlassThrottleEnabled: Boolean = false,
)

@Serializable
enum class AppearanceUiStyle(val persistedValue: String) {
    DEFAULT("default"),
    IOS_LIQUID_GLASS("ios_liquid_glass");

    companion object {
        fun fromPersistedValue(value: String?): AppearanceUiStyle =
            entries.firstOrNull { it.persistedValue == value } ?: IOS_LIQUID_GLASS
    }
}

@Serializable
enum class AppearanceBackdropPreset(val persistedValue: String) {
    NONE("none"),
    AURORA_BLUE("aurora_blue"),
    SUNSET_GLASS("sunset_glass"),
    EMERALD_MIST("emerald_mist"),
    LAVENDER_SILK("lavender_silk");

    companion object {
        fun fromPersistedValue(value: String?): AppearanceBackdropPreset =
            entries.firstOrNull { it.persistedValue == value } ?: AURORA_BLUE
    }
}

@Serializable
enum class AppearanceGlassStrength(val persistedValue: String) {
    SUBTLE("subtle"),
    BALANCED("balanced"),
    CRYSTAL("crystal");

    companion object {
        fun fromPersistedValue(value: String?): AppearanceGlassStrength =
            entries.firstOrNull { it.persistedValue == value } ?: BALANCED
    }
}

@Serializable
enum class AppearanceThemeMode(val persistedValue: String) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark");

    companion object {
        fun fromPersistedValue(value: String?): AppearanceThemeMode =
            entries.firstOrNull { it.persistedValue == value } ?: SYSTEM
    }
}

@Serializable
enum class AppearancePaletteStyle(val persistedValue: String) {
    TONAL_SPOT("tonal_spot"),
    NEUTRAL("neutral"),
    VIBRANT("vibrant"),
    EXPRESSIVE("expressive"),
    RAINBOW("rainbow"),
    FRUIT_SALAD("fruit_salad"),
    MONOCHROME("monochrome"),
    FIDELITY("fidelity"),
    CONTENT("content"),
    CMF("cmf");

    companion object {
        fun fromPersistedValue(value: String?): AppearancePaletteStyle =
            entries.firstOrNull { it.persistedValue == value } ?: TONAL_SPOT
    }
}

@Serializable
enum class AppearanceAccentColor(val persistedValue: String) {
    SYSTEM("system"),
    BLUE("blue"),
    PURPLE("purple"),
    PINK("pink"),
    RED("red"),
    ORANGE("orange"),
    YELLOW("yellow"),
    GREEN("green"),
    TEAL("teal");

    companion object {
        fun fromPersistedValue(value: String?): AppearanceAccentColor =
            entries.firstOrNull { it.persistedValue == value } ?: SYSTEM
    }
}
