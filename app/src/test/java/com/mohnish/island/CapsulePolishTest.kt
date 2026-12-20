package com.mohnish.island

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Capsule polish (measured study, video
 * expressive-all-animations): arrival bounce, perimeter arc,
 * glow stack, icon/check colours, off slash, slot geometry,
 * low battery, app-update celebration, capsule->capsule restart.
 */
class CapsulePolishTest {

    @Test fun bounceWidthHeightPeakAndSettle() {
        assertEquals(1f, CapsulePolishLogic.widthScale(0), 0.001f)
        // +9.5% width / +3% height at the ~350ms peak.
        assertEquals(
            1.095f, CapsulePolishLogic.widthScale(350), 0.001f
        )
        assertEquals(
            1.03f, CapsulePolishLogic.heightScale(350), 0.001f
        )
        // Settled by 550ms and stays settled.
        assertEquals(1f, CapsulePolishLogic.widthScale(550), 0.001f)
        assertEquals(1f, CapsulePolishLogic.heightScale(550), 0.001f)
        assertEquals(1f, CapsulePolishLogic.widthScale(2_000), 0.001f)
        // Monotonic rise to peak, monotonic fall to settle.
        var prev = 0f
        for (t in 0L..350L step 25L) {
            val v = CapsulePolishLogic.bounceEnvelope(t)
            assertTrue(v >= prev); prev = v
        }
        prev = 1f
        for (t in 350L..550L step 25L) {
            val v = CapsulePolishLogic.bounceEnvelope(t)
            assertTrue(v <= prev); prev = v
        }
    }

    @Test fun arcKeyframesClockwise700() {
        assertEquals(0f, CapsulePolishLogic.arcFractionAt(0), 0.001f)
        assertEquals(
            0.38f, CapsulePolishLogic.arcFractionAt(200), 0.001f
        )
        assertEquals(
            0.72f, CapsulePolishLogic.arcFractionAt(333), 0.001f
        )
        assertEquals(
            0.90f, CapsulePolishLogic.arcFractionAt(467), 0.001f
        )
        assertEquals(1f, CapsulePolishLogic.arcFractionAt(700), 0.001f)
        assertEquals(1f, CapsulePolishLogic.arcFractionAt(5_000), 0.001f)
        var prev = 0f
        for (t in 0L..700L step 20L) {
            val v = CapsulePolishLogic.arcFractionAt(t)
            assertTrue(v >= prev); prev = v
        }
    }

    @Test fun exitUndraw530ContentFadeLast150() {
        assertEquals(
            1f, CapsulePolishLogic.exitArcFractionAt(0), 0.001f
        )
        assertEquals(
            0f, CapsulePolishLogic.exitArcFractionAt(530), 0.001f
        )
        var prev = 1f
        for (t in 0L..530L step 20L) {
            val v = CapsulePolishLogic.exitArcFractionAt(t)
            assertTrue(v <= prev); prev = v
        }
        // Content holds until 380ms, fades over the last 150ms.
        assertEquals(
            1f, CapsulePolishLogic.exitContentAlphaAt(380), 0.001f
        )
        assertEquals(
            0.5f, CapsulePolishLogic.exitContentAlphaAt(455), 0.01f
        )
        assertEquals(
            0f, CapsulePolishLogic.exitContentAlphaAt(530), 0.001f
        )
        assertEquals(
            530L, CapsulePreemptLogic.disappearMs("WIFI_CONNECTED")
        )
        assertEquals(
            700L, CapsulePreemptLogic.appearMs("WIFI_CONNECTED")
        )
    }

    @Test fun glowStackAndSlotGeometry() {
        assertEquals(
            listOf(5.5f to 50, 3.6f to 120, 2.5f to 255),
            CapsulePolishLogic.glowLayers
        )
        assertEquals(22f, CapsulePolishLogic.SLOT_CENTRE_DP, 0.001f)
        assertTrue(CapsulePolishLogic.GLYPH_DP in 17f..18f)
        assertTrue(CapsulePolishLogic.MARK_DP in 17f..18f)
        assertEquals(0xFFEBEBF5L, CapsulePolishLogic.OFF_OUTLINE_ARGB)
    }

    @Test fun iconWhiteCheckEventExceptWifiBtHotspot() {
        val white = CapsuleVisualLogic.ColourKind.WHITE
        val event = CapsuleVisualLogic.ColourKind.EVENT
        // General rule: white icon, event-colour check.
        for (e in listOf(
            "DEVICE_UNLOCKED", "DND_ENABLED", "USB_MOUNTED",
            "AIRPLANE_MODE_ON", "VPN_ENABLED",
            "SOUND_PROFILE_SOUND", "SOUND_PROFILE_VIBRATE"
        )) {
            assertEquals(white, CapsuleVisualLogic.iconColour(e))
            assertEquals(event, CapsuleVisualLogic.markColour(e))
        }
        // WiFi / Bluetooth / hotspot: icon carries the colour.
        for (e in listOf(
            "WIFI_CONNECTED", "BLUETOOTH_CONNECTED",
            "HOTSPOT_ENABLED"
        )) {
            assertEquals(event, CapsuleVisualLogic.iconColour(e))
            assertEquals(white, CapsuleVisualLogic.markColour(e))
        }
        // Cross always white.
        for (e in listOf(
            "WIFI_DISCONNECTED", "SOUND_PROFILE_SILENT"
        )) {
            assertEquals(white, CapsuleVisualLogic.markColour(e))
        }
    }

    @Test fun slashEveryOffPlusSilentDarkOffMoon() {
        val off = listOf(
            "WIFI_DISCONNECTED", "HEADPHONES_DISCONNECTED",
            "BLUETOOTH_DISCONNECTED", "AIRPLANE_MODE_OFF",
            "HOTSPOT_DISABLED", "VPN_DISABLED", "DND_DISABLED",
            "ADAPTIVE_BRIGHTNESS_DISABLED", "DARK_THEME_DISABLED",
            "AUTO_ROTATE_DISABLED", "USB_UNMOUNTED"
        )
        off.forEach {
            assertTrue(it, CapsuleVisualLogic.slash(it))
            assertEquals(
                CapsuleVisualLogic.Mark.CROSS,
                CapsuleVisualLogic.mark(it)
            )
        }
        assertTrue(CapsuleVisualLogic.slash("SOUND_PROFILE_SILENT"))
        assertEquals(
            CapsuleVisualLogic.Mark.CROSS,
            CapsuleVisualLogic.mark("SOUND_PROFILE_SILENT")
        )
        assertFalse(CapsuleVisualLogic.slash("WIFI_CONNECTED"))
        assertFalse(CapsuleVisualLogic.slash("DARK_THEME_ENABLED"))
        // Glyph family: dark-off moon, sound bell family.
        assertEquals(
            Glyph.MOON,
            capsuleGlyph(CapsuleEvent.DARK_THEME_DISABLED)
        )
        assertEquals(
            Glyph.NOTIFICATIONS,
            capsuleGlyph(CapsuleEvent.SOUND_PROFILE_SOUND)
        )
        assertEquals(
            Glyph.NOTIFICATIONS,
            capsuleGlyph(CapsuleEvent.SOUND_PROFILE_SILENT)
        )
        assertEquals(
            Glyph.NOTIFICATIONS_ACTIVE,
            capsuleGlyph(CapsuleEvent.SOUND_PROFILE_VIBRATE)
        )
        // Plain wifi under the red slash (no baked-in slash).
        assertEquals(
            Glyph.WIFI,
            capsuleGlyph(CapsuleEvent.WIFI_DISCONNECTED)
        )
    }

    @Test fun lowBatteryValueAndColours() {
        for ((e, v) in listOf(
            "LOW_BATTERY_20" to "20%",
            "LOW_BATTERY_10" to "10%",
            "LOW_BATTERY_5" to "5%"
        )) {
            assertTrue(CapsuleVisualLogic.isLowBattery(e))
            assertEquals(v, CapsuleVisualLogic.valueText(e))
            assertEquals(
                CapsuleVisualLogic.Mark.VALUE,
                CapsuleVisualLogic.mark(e)
            )
            assertFalse(CapsuleVisualLogic.slash(e))
        }
        assertEquals(
            0xFFFF2D55L, CapsulePolishLogic.LOW_BATTERY_RED_ARGB
        )
    }

    @Test fun appUpdateTimeline300_2000_800() {
        assertEquals(
            300L, CapsulePreemptLogic.appearMs("APP_UPDATED")
        )
        assertEquals(
            2000L, CapsulePreemptLogic.visibleMs("APP_UPDATED", 30)
        )
        assertEquals(
            800L, CapsulePreemptLogic.disappearMs("APP_UPDATED")
        )
        // Dot -> half shell (150ms) -> full shell (300ms).
        assertEquals(
            28f,
            CapsulePolishLogic.updateShellWidthDp(0, 136f, 28f),
            0.001f
        )
        assertEquals(
            68f,
            CapsulePolishLogic.updateShellWidthDp(150, 136f, 28f),
            0.001f
        )
        assertEquals(
            136f,
            CapsulePolishLogic.updateShellWidthDp(300, 136f, 28f),
            0.001f
        )
        // Arrow left -> right, morph to tick, tick travels right.
        assertEquals(
            CapsulePolishLogic.UpdatePhase.APPEAR,
            CapsulePolishLogic.updatePhaseAt(100)
        )
        assertEquals(
            0f, CapsulePolishLogic.updateGlyphTravelAt(300), 0.001f
        )
        assertEquals(
            1f, CapsulePolishLogic.updateGlyphTravelAt(1100), 0.001f
        )
        assertEquals(
            0f, CapsulePolishLogic.updateMorphAt(1100), 0.001f
        )
        assertEquals(
            1f, CapsulePolishLogic.updateMorphAt(1500), 0.001f
        )
        assertTrue(
            CapsulePolishLogic.updateGlyphTravelAt(2300) > 1f
        )
        assertTrue(
            CapsulePolishLogic.updateGlyphTravelAt(3100) >
                CapsulePolishLogic.updateGlyphTravelAt(2300)
        )
        // Sparkles only with/after the tick.
        assertEquals(
            0f, CapsulePolishLogic.updateSparkleAlphaAt(500), 0.001f
        )
        assertEquals(
            1f, CapsulePolishLogic.updateSparkleAlphaAt(2000), 0.001f
        )
        assertEquals(
            0xFF9D7BFFL, CapsulePolishLogic.UPDATE_PURPLE_ARGB
        )
        assertEquals(
            0xFF8BFED6L, CapsulePolishLogic.UPDATE_MINT_ARGB
        )
    }

    @Test fun capsuleToCapsulePlanStaysInPlace() {
        // Shell never shrinks to the dot between capsules; the
        // overlay restarts arc + bounce on the new identity.
        val plan = PillTransitionLogic.plan(
            "capsule:WIFI_CONNECTED:1", "capsule:WIFI_CONNECTED:2",
            expanded = false, swipeDirection = 0
        )
        assertEquals(
            PillTransitionLogic.Kind.CAPSULE_CROSSFADE, plan.kind
        )
        assertEquals(0, plan.shrinkMs)
        assertEquals(0, plan.growMs)
    }
}
