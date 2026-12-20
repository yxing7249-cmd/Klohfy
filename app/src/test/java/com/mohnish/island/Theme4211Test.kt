package com.mohnish.island

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v4.2.11 theme resolution, palette, migration, merged rows. */
class Theme4211Test {

    @Test
    fun theme_systemFollowsPhone() {
        assertTrue(SettingsThemeLogic.resolveDark("System", true))
        assertFalse(SettingsThemeLogic.resolveDark("System", false))
        // Unknown values fall back to system, never crash.
        assertTrue(SettingsThemeLogic.resolveDark("", true))
        assertFalse(SettingsThemeLogic.resolveDark("bogus", false))
    }

    @Test
    fun theme_manualOverrideWins() {
        assertFalse(SettingsThemeLogic.resolveDark("Light", true))
        assertTrue(SettingsThemeLogic.resolveDark("Dark", false))
        assertTrue(SettingsThemeLogic.resolveDark("Dark", true))
        assertFalse(SettingsThemeLogic.resolveDark("Light", false))
    }

    @Test
    fun theme_migrationResetsDeadRowChoiceOnce() {
        // Stored Light/Dark from the dead row -> System once.
        assertEquals(
            "System",
            SettingsThemeLogic.migratedMode("Light", 0)
        )
        assertEquals(
            "System",
            SettingsThemeLogic.migratedMode("Dark", 0)
        )
        // After migration the user's choice is kept.
        assertEquals(
            "Light",
            SettingsThemeLogic.migratedMode("Light", 1)
        )
        assertEquals(
            "Dark",
            SettingsThemeLogic.migratedMode("Dark", 1)
        )
    }

    @Test
    fun palette_lightTokens() {
        val p = SettingsThemeLogic.palette(dark = false, pureBlack = false)
        assertFalse(p.dark)
        assertEquals(Color(0xFFE9EDF4), p.bg)
        assertEquals(Color(0xB8FFFFFF), p.card)
        assertEquals(Color(0xFF111318), p.text)
        assertEquals(Color(0xFF667085), p.muted)
        assertEquals(Color(0xFFFFFFFF), p.splashBg)
        // Pure black must not change light mode.
        assertEquals(
            p,
            SettingsThemeLogic.palette(dark = false, pureBlack = true)
        )
    }

    @Test
    fun palette_darkAndPureBlack() {
        val near = SettingsThemeLogic.palette(dark = true, pureBlack = false)
        val pure = SettingsThemeLogic.palette(dark = true, pureBlack = true)
        assertTrue(near.dark)
        assertEquals(Color(0xFF05070A), near.bg)
        assertEquals(Color(0xFF000000), pure.bg)
        assertEquals(Color(0xCC101216), pure.card)
        assertEquals(Color.White, pure.text)
        assertEquals(Color(0xFF9AA3B2), pure.muted)
        assertEquals(Color(0x402F7DF6), pure.disc)
        assertEquals(Color(0xFF6EC0F4), pure.discGlyph)
        assertEquals(Color(0xFF0A0E14), pure.splashBg)
    }

    @Test
    fun capsuleRows_mergedPairsKeepEveryKey() {
        assertEquals(15, CAPSULE_ROWS.size)
        val keys = CAPSULE_ROWS.flatMap { it.keys }
        assertEquals(26, keys.size)
        assertEquals(26, keys.toSet().size)
        val expected = setOf(
            "event_low_battery", "event_device_unlocked",
            "event_app_updated", "event_wifi_connected",
            "event_wifi_disconnected",
            "event_headphones_connected",
            "event_headphones_disconnected",
            "event_bluetooth_connected",
            "event_bluetooth_disconnected", "event_airplane_on",
            "event_airplane_off", "event_hotspot_enabled",
            "event_hotspot_disabled", "event_vpn_enabled",
            "event_vpn_disabled", "event_dnd_enabled",
            "event_dnd_disabled",
            "event_adaptive_brightness_enabled",
            "event_adaptive_brightness_disabled",
            "event_dark_theme_enabled",
            "event_dark_theme_disabled",
            "event_auto_rotate_enabled",
            "event_auto_rotate_disabled", "event_sound_profile",
            "event_usb_mounted", "event_usb_unmounted"
        )
        assertEquals(expected, keys.toSet())
        // Every merged row's keys are a real capsule event key.
        val eventKeys = CapsuleEvent.entries.map { it.key }.toSet()
        assertTrue(keys.all { it in eventKeys })
        // Pairs stay together in one row.
        val wifi = CAPSULE_ROWS.first { it.title == "Wi-Fi" }
        assertEquals(
            listOf("event_wifi_connected", "event_wifi_disconnected"),
            wifi.keys
        )
        assertEquals("event_wifi_connected", wifi.previewKey)
    }

    @Test
    fun capsuleRows_titlesHaveNoStateSuffix() {
        val banned = listOf(
            "Enabled", "Disabled", "Connected", "Disconnected",
            "Mounted", "Unmounted", "Warning"
        )
        CAPSULE_ROWS.forEach { row ->
            banned.forEach { word ->
                assertFalse(
                    "${row.title} contains $word",
                    row.title.contains(word)
                )
            }
        }
    }
}
