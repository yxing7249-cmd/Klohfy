package com.mohnish.island

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight

/**
 * Plus Jakarta Sans (OFL) as the freely-licensed Google-Sans-like substitute
 * (STYLE-AUDIT P0-6). Weight mapping: titles Bold 700, pill/body SemiBold
 * 600, subtitles Medium 500. ExtraBold is not used anywhere in v4.1.
 */
val IslandFont = FontFamily(
    Font(R.font.plus_jakarta_regular, FontWeight.Normal),
    Font(R.font.plus_jakarta_medium, FontWeight.Medium),
    Font(R.font.plus_jakarta_semibold, FontWeight.SemiBold),
    Font(R.font.plus_jakarta_bold, FontWeight.Bold)
)

/** Tabular numerals so timers/percentages do not jitter. */
fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = "tnum")

/**
 * Settings-only palette (v4.2.11). Provided only inside the two
 * activities; the island overlay never reads it and stays black
 * in both modes.
 */
data class SettingsPalette(
    val dark: Boolean,
    val bg: Color,
    val card: Color,
    val chip: Color,
    val track: Color,
    val segmentedSelected: Color,
    val text: Color,
    val muted: Color,
    val section: Color,
    val chevron: Color,
    val switchOff: Color,
    val accent: Color,
    val accentText: Color,
    val green: Color,
    val amber: Color,
    val onAccent: Color,
    val glyphNeutral: Color,
    val glyphSports: Color,
    val glyphGravl: Color,
    val splashBg: Color,
    val disc: Color,
    val discGlyph: Color
)

object SettingsThemeLogic {
    /** Theme row values are stored verbatim: System / Light / Dark. */
    fun resolveDark(mode: String, systemDark: Boolean): Boolean =
        when (mode) {
            "Light" -> false
            "Dark" -> true
            else -> systemDark
        }

    /**
     * One-time v4.2.11 migration: the Theme row was dead before,
     * so a stored Light/Dark was never a real choice. Reset to
     * System once; later choices are kept.
     */
    fun migratedMode(stored: String, migrationVersion: Int): String =
        if (migrationVersion < 1) "System" else stored

    fun palette(dark: Boolean, pureBlack: Boolean): SettingsPalette =
        if (dark) darkPalette(pureBlack) else LightPalette

    val LightPalette = SettingsPalette(
        dark = false,
        bg = Color(0xFFE9EDF4),
        card = Color(0xB8FFFFFF),
        chip = Color(0x99FFFFFF),
        track = Color(0x663A4452),
        segmentedSelected = Color(0xFF2F7DF6),
        text = Color(0xFF111318),
        muted = Color(0xFF667085),
        section = Color(0xFF8A94A6),
        chevron = Color(0xFF98A2B3),
        switchOff = Color(0x553A4452),
        accent = Color(0xFF2F7DF6),
        accentText = Color(0xFF2F7DF6),
        green = Color(0xFF12B95E),
        amber = Color(0xFFE8930C),
        onAccent = Color(0xFFFFFFFF),
        glyphNeutral = Color(0xFF3A4452),
        glyphSports = Color(0xFF081424),
        glyphGravl = Color(0xFF7A9A00),
        splashBg = Color(0xFFFFFFFF),
        disc = Color(0x662F7DF6),
        discGlyph = Color(0xFF2F7DF6)
    )

    /**
     * Dark: near-black page / #16161A cards normally; Pure black
     * makes the page true #000000 with #111111 cards.
     */
    fun darkPalette(pureBlack: Boolean) = SettingsPalette(
        dark = true,
        bg = if (pureBlack) Color(0xFF000000) else Color(0xFF05070A),
        card = if (pureBlack) Color(0xCC101216) else Color(0xB8141A21),
        chip = if (pureBlack) Color(0xB31C2026) else Color(0x99303A46),
        track = Color(0x40FFFFFF),
        segmentedSelected = Color(0xFF2F7DF6),
        text = Color(0xFFFFFFFF),
        muted = Color(0xFF9AA3B2),
        section = Color(0xFF9AA3B2),
        chevron = Color(0xFF6B7280),
        switchOff = Color(0x5C787880),
        accent = Color(0xFF5A8BFF),
        accentText = Color(0xFF5B9BFF),
        green = Color(0xFF12B95E),
        amber = Color(0xFFE8930C),
        onAccent = Color(0xFFFFFFFF),
        glyphNeutral = Color(0xFFC7CEDA),
        glyphSports = Color(0xFFE8EDF5),
        glyphGravl = Color(0xFFCBFF00),
        splashBg = Color(0xFF0A0E14),
        disc = Color(0x402F7DF6),
        discGlyph = Color(0xFF6EC0F4)
    )
}

val LocalSettingsPalette = staticCompositionLocalOf<SettingsPalette> {
    SettingsThemeLogic.LightPalette
}

/**
 * Live theme state so tapping Theme / Pure black in Appearance
 * recolours every screen at once (Prefs alone is not snapshot
 * state). Activities call [sync] after Prefs.init; the theme
 * composable also syncs once as a safety net.
 */
object SettingsThemeState {
    var mode by mutableStateOf("System")
        private set
    var pureBlack by mutableStateOf(false)
        private set
    private var synced = false

    fun sync() {
        if (synced) return
        mode = Prefs.themeMode
        pureBlack = Prefs.pureBlack
        synced = true
    }

    fun updateMode(value: String) {
        mode = value
        Prefs.themeMode = value
    }

    fun updatePureBlack(value: Boolean) {
        pureBlack = value
        Prefs.pureBlack = value
    }
}

@Composable
fun MohnishIslandTheme(content: @Composable () -> Unit) {
    remember { SettingsThemeState.sync(); true }
    val systemDark = isSystemInDarkTheme()
    val dark = SettingsThemeLogic.resolveDark(
        SettingsThemeState.mode, systemDark
    )
    val palette = SettingsThemeLogic.palette(
        dark, SettingsThemeState.pureBlack
    )
    val view = LocalView.current
    SideEffect {
        val window = (view.context as? android.app.Activity)?.window
            ?: return@SideEffect
        val controller = androidx.core.view.WindowCompat
            .getInsetsController(window, view)
        controller.isAppearanceLightStatusBars = !dark
        controller.isAppearanceLightNavigationBars = !dark
    }
    val scheme = if (dark) {
        darkColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            background = palette.bg,
            onBackground = palette.text,
            surface = palette.card,
            onSurface = palette.text,
            surfaceVariant = palette.chip,
            onSurfaceVariant = palette.muted,
            outline = palette.chevron,
            error = Color(0xFFD93025)
        )
    } else {
        lightColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            background = palette.bg,
            onBackground = palette.text,
            surface = palette.card,
            onSurface = palette.text,
            surfaceVariant = palette.chip,
            onSurfaceVariant = palette.muted,
            outline = palette.chevron,
            error = Color(0xFFD93025)
        )
    }
    CompositionLocalProvider(
        LocalSettingsPalette provides palette,
        LocalTextStyle provides TextStyle(
            fontFamily = IslandFont, color = palette.text
        )
    ) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
