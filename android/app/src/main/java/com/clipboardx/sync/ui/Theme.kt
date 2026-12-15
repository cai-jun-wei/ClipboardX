package com.clipboardx.sync.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import com.clipboardx.sync.R

/** Desktop theme ids (`clipboardx_model::ThemeId`). */
enum class ThemeId(val key: String, val displayName: String, val isDark: Boolean) {
    ZedOneDark("zed_one_dark", "One Dark", true),
    CatppuccinMocha("catppuccin_mocha", "Catppuccin Mocha", true),
    MinimalLight("minimal_light", "Minimal Light", false),
    CatppuccinLatte("catppuccin_latte", "Catppuccin Latte", false);

    val tokens: ThemeTokens
        get() = when (this) {
            ZedOneDark -> ONE_DARK
            CatppuccinMocha -> MOCHA
            MinimalLight -> MINIMAL_LIGHT
            CatppuccinLatte -> LATTE
        }

    companion object {
        fun parse(raw: String?, fallback: ThemeId) = entries.firstOrNull { it.key == raw } ?: fallback
        val DARK = listOf(ZedOneDark, CatppuccinMocha)
        val LIGHT = listOf(MinimalLight, CatppuccinLatte)
    }
}

/** System / manual mode (`clipboardx_model::ThemeMode`). */
enum class ThemeMode(val key: String) {
    System("system"), AlwaysDark("always_dark"), AlwaysLight("always_light");

    companion object {
        fun parse(raw: String?) = entries.firstOrNull { it.key == raw } ?: System
    }
}

/** UI text scale (`clipboardx_model::UiFontScale`). */
enum class UiFontScale(val key: String, val factor: Float, val i18nKey: String) {
    Standard("standard", 1.0f, "settings.appearance.font_scale_standard"),
    Large("large", 1.15f, "settings.appearance.font_scale_large"),
    ExtraLarge("extra_large", 1.3f, "settings.appearance.font_scale_extra_large"),
    Huge("huge", 1.45f, "settings.appearance.font_scale_huge");

    companion object {
        fun parse(raw: String?) = entries.firstOrNull { it.key == raw } ?: Standard
    }
}

/** Tonal-layering tokens copied from `crates/clipboardx-model/src/theme.rs`. */
data class ThemeTokens(
    val bgWindow: Long, val bgSurface: Long, val bgElevated: Long, val bgHover: Long,
    val bgSelected: Long, val bgInput: Long, val bgCode: Long,
    val textPrimary: Long, val textSecondary: Long, val textMuted: Long,
    val accentBlue: Long, val accentBlueSoft: Long, val accentGreen: Long, val accentGreenSoft: Long,
    val accentAmber: Long, val accentAmberSoft: Long, val accentPurple: Long, val accentPurpleSoft: Long,
    val accentRed: Long, val accentOnPrimary: Long,
)

private fun c(rgb: Long) = Color(0xFF000000 or rgb)

val ONE_DARK = ThemeTokens(
    0x14171D, 0x1B1F27, 0x232833, 0x2B313E, 0x223452, 0x1A1E26, 0x111419,
    0xF1F5F9, 0x94A3B8, 0x64748B,
    0x3B82F6, 0x1B2F4D, 0x22C55E, 0x122D21, 0xF59E0B, 0x312512, 0xA78BFA, 0x261E42,
    0xEF4444, 0xFFFFFF,
)
val MINIMAL_LIGHT = ThemeTokens(
    0xFBFCFE, 0xFFFFFF, 0xEAEFF6, 0xF1F5FB, 0xE6F0FF, 0xF2F5FA, 0xF6F8FC,
    0x0F172A, 0x475569, 0x738296,
    0x2563EB, 0xDBEAFE, 0x16A34A, 0xDCFCE7, 0xD97706, 0xFEF3C7, 0x7C3AED, 0xEDE9FE,
    0xDC2626, 0xFFFFFF,
)
val MOCHA = ThemeTokens(
    0x1E1E2E, 0x24273A, 0x313244, 0x3B3E54, 0x363A59, 0x232638, 0x181825,
    0xCDD6F4, 0xA6ADC8, 0x6C7086,
    0x89B4FA, 0x2A324B, 0xA6E3A1, 0x23382C, 0xF9E2AF, 0x3A3222, 0xCBA6F7, 0x352B49,
    0xF38BA8, 0x11111B,
)
val LATTE = ThemeTokens(
    0xFCFCFE, 0xFFFFFF, 0xEEF0F6, 0xF1F3F9, 0xEAE6FD, 0xF3F4F8, 0xF6F7FB,
    0x4C4F69, 0x5C5F77, 0x7E8296,
    0x1E66F5, 0xDCE6FD, 0x40A02B, 0xDDF4D9, 0xDF8E1D, 0xFCECD4, 0x8839EF, 0xEDE0FD,
    0xD20F39, 0xFFFFFF,
)

/** Extra colors Material 3 has no slot for (badge tints, code background). */
data class ExtraColors(
    val code: Color,
    val green: Color, val greenSoft: Color,
    val amber: Color, val amberSoft: Color,
    val purple: Color, val purpleSoft: Color,
    val blueSoft: Color,
    val muted: Color,
)

/** Every desktop palette token as a Compose color (desktop `ThemePalette`). */
data class CxPalette(
    val dark: Boolean,
    val bgWindow: Color, val bgSurface: Color, val bgInput: Color, val bgElevated: Color,
    val bgHover: Color, val bgSelected: Color, val bgCode: Color,
    val textPrimary: Color, val textSecondary: Color, val textMuted: Color,
    val blue: Color, val blueSoft: Color, val green: Color, val greenSoft: Color,
    val amber: Color, val amberSoft: Color, val purple: Color, val purpleSoft: Color,
    val red: Color, val onPrimary: Color,
)

fun ThemeTokens.palette(dark: Boolean) = CxPalette(
    dark, c(bgWindow), c(bgSurface), c(bgInput), c(bgElevated), c(bgHover), c(bgSelected), c(bgCode),
    c(textPrimary), c(textSecondary), c(textMuted),
    c(accentBlue), c(accentBlueSoft), c(accentGreen), c(accentGreenSoft),
    c(accentAmber), c(accentAmberSoft), c(accentPurple), c(accentPurpleSoft),
    c(accentRed), c(accentOnPrimary),
)

val LocalCx = staticCompositionLocalOf { MINIMAL_LIGHT.palette(false) }

/** Desktop monospace face (`assets/fonts/FiraCode-*`); UI text keeps the system CJK face (Noto Sans SC fallback). */
val MonoFont = FontFamily(
    Font(R.font.fira_code_regular, FontWeight.Normal),
    Font(R.font.fira_code_medium, FontWeight.Medium),
)

val LocalExtraColors = staticCompositionLocalOf {
    ExtraColors(Color.Black, Color.Green, Color.Green, Color.Yellow, Color.Yellow, Color.Magenta, Color.Magenta, Color.Blue, Color.Gray)
}

fun ThemeTokens.toColorScheme(dark: Boolean): ColorScheme {
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = c(accentBlue),
        onPrimary = c(accentOnPrimary),
        primaryContainer = c(accentBlueSoft),
        onPrimaryContainer = c(textPrimary),
        secondary = c(accentPurple),
        onSecondary = c(accentOnPrimary),
        secondaryContainer = c(bgSelected),
        onSecondaryContainer = c(textPrimary),
        tertiary = c(accentGreen),
        tertiaryContainer = c(accentGreenSoft),
        onTertiaryContainer = c(textPrimary),
        background = c(bgWindow),
        onBackground = c(textPrimary),
        surface = c(bgWindow),
        onSurface = c(textPrimary),
        surfaceVariant = c(bgElevated),
        onSurfaceVariant = c(textSecondary),
        surfaceContainerLowest = c(bgWindow),
        surfaceContainerLow = c(bgSurface),
        surfaceContainer = c(bgSurface),
        surfaceContainerHigh = c(bgSurface),
        surfaceContainerHighest = c(bgHover),
        surfaceBright = c(bgHover),
        surfaceDim = c(bgWindow),
        inverseSurface = c(textPrimary),
        inverseOnSurface = c(bgWindow),
        outline = c(textMuted),
        outlineVariant = c(bgHover),
        error = c(accentRed),
        onError = c(0xFFFFFF),
    )
}

@Composable
fun ClipboardXTheme(mode: ThemeMode, darkTheme: ThemeId, lightTheme: ThemeId, fontScale: UiFontScale, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.AlwaysDark -> true
        ThemeMode.AlwaysLight -> false
    }
    val t = if (dark) darkTheme.tokens else lightTheme.tokens
    val extra = ExtraColors(
        code = c(t.bgCode), green = c(t.accentGreen), greenSoft = c(t.accentGreenSoft),
        amber = c(t.accentAmber), amberSoft = c(t.accentAmberSoft), purple = c(t.accentPurple),
        purpleSoft = c(t.accentPurpleSoft), blueSoft = c(t.accentBlueSoft), muted = c(t.textMuted),
    )
    val density = LocalDensity.current
    CompositionLocalProvider(
        LocalExtraColors provides extra,
        LocalCx provides t.palette(dark),
        LocalDensity provides Density(density.density, density.fontScale * fontScale.factor),
    ) {
        MaterialTheme(colorScheme = t.toColorScheme(dark), content = content)
    }
}
