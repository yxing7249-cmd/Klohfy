package com.mohnish.island

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Drag glow + master switch owner-spec numbers and math. */
class GlowMasterTest {

    // ---- Drag glow ----

    @Test
    fun dragGlow_specConstants() {
        assertEquals(0xFFCFE6F2.toInt(), DragGlowLogic.COLOR_ARGB)
        assertEquals(132f, DragGlowLogic.RADIUS_DP, 0f)
        assertEquals(38f, DragGlowLogic.CLIP_RADIUS_DP, 0f)
        assertEquals(150L, DragGlowLogic.FADE_MS)
        assertEquals(45f, DragGlowLogic.TAU_MS, 0f)
        assertEquals(0.26f, DragGlowLogic.PEAK_ALPHA, 0f)
    }

    @Test
    fun dragGlow_stopsExactAndMonotonic() {
        assertEquals(
            listOf(
                0f to 0.26f, 0.25f to 0.22f, 0.5f to 0.13f,
                0.75f to 0.045f, 1f to 0f
            ),
            DragGlowLogic.STOPS
        )
        var prev = Float.MAX_VALUE
        for (i in 0..100) {
            val a = DragGlowLogic.alphaAt(i / 100f)
            assertTrue("alpha must not rise", a <= prev + 1e-6f)
            prev = a
        }
        assertEquals(0.26f, DragGlowLogic.alphaAt(0f), 1e-6f)
        assertEquals(0.22f, DragGlowLogic.alphaAt(0.25f), 1e-6f)
        assertEquals(0.175f, DragGlowLogic.alphaAt(0.375f), 1e-6f)
        assertEquals(0f, DragGlowLogic.alphaAt(1f), 1e-6f)
        assertEquals(0f, DragGlowLogic.alphaAt(2f), 1e-6f)
    }

    @Test
    fun dragGlow_smoothingTau45() {
        // One tau closes ~63.2% of the gap; zero/negative dt
        // never moves; long dt approaches but never overshoots.
        assertEquals(
            0.632f, DragGlowLogic.smoothingFactor(45f), 0.002f
        )
        assertEquals(0f, DragGlowLogic.smoothingFactor(0f), 0f)
        assertEquals(0f, DragGlowLogic.smoothingFactor(-16f), 0f)
        assertTrue(DragGlowLogic.smoothingFactor(10_000f) <= 1f)
        assertEquals(
            63.2f, DragGlowLogic.smooth(0f, 100f, 45f), 0.2f
        )
        assertEquals(
            100f, DragGlowLogic.smooth(100f, 100f, 16f), 0f
        )
    }

    @Test
    fun dragGlow_fade150BothWays() {
        assertEquals(0.5f, DragGlowLogic.fadeStep(0f, 75f, true), 1e-6f)
        assertEquals(1f, DragGlowLogic.fadeStep(0.9f, 75f, true), 1e-6f)
        assertEquals(0.5f, DragGlowLogic.fadeStep(1f, 75f, false), 1e-6f)
        assertEquals(0f, DragGlowLogic.fadeStep(0.1f, 75f, false), 1e-6f)
        // Full fade-out from peak takes exactly FADE_MS of steps.
        var a = 1f
        repeat(15) { a = DragGlowLogic.fadeStep(a, 10f, false) }
        assertEquals(0f, a, 1e-6f)
    }

    // ---- Master switch ----

    @Test
    fun master_specConstants() {
        assertEquals(80f, MasterSwitchLogic.CIRCLE_DP, 0f)
        assertEquals(26f, MasterSwitchLogic.GLYPH_DP, 0f)
        assertEquals(0xFF30E15D.toInt(), MasterSwitchLogic.GREEN_ARGB)
        assertEquals(0xFFEF2731.toInt(), MasterSwitchLogic.RED_ARGB)
        assertEquals(250, MasterSwitchLogic.COLOR_MS)
        assertEquals(0.35f, MasterSwitchLogic.PRESS_DAMPING, 0f)
        assertEquals(450f, MasterSwitchLogic.PRESS_STIFFNESS, 0f)
        assertEquals(0.92f, MasterSwitchLogic.PRESS_SCALE, 0f)
        assertEquals(20f, MasterSwitchLogic.GLOW_DP, 0f)
        assertEquals(64f, MasterSwitchLogic.BANNER_DP, 0f)
        assertEquals(250, MasterSwitchLogic.BANNER_MS)
        assertEquals(0xFF000000.toInt(), MasterSwitchLogic.HOME_BG_ARGB)
        assertEquals(
            0xFF111111.toInt(), MasterSwitchLogic.HOME_CARD_ARGB
        )
        assertEquals(190f, MasterSwitchLogic.POWER_CARD_DP, 0f)
        assertEquals(76f, MasterSwitchLogic.NAV_ROW_DP, 0f)
        // Semantics only; no visible label on home.
        assertEquals(
            "Island power", MasterSwitchLogic.POWER_DESCRIPTION
        )
    }

    @Test
    fun master_colourEndpointsAndOrangeMidpoint() {
        assertEquals(
            MasterSwitchLogic.RED_ARGB,
            MasterSwitchLogic.colorArgb(0f)
        )
        assertEquals(
            MasterSwitchLogic.GREEN_ARGB,
            MasterSwitchLogic.colorArgb(1f)
        )
        assertEquals(
            MasterSwitchLogic.GREEN_ARGB,
            MasterSwitchLogic.colorArgb(2f)
        )
        val mid = MasterSwitchLogic.colorArgb(0.5f)
        val r = (mid ushr 16) and 0xFF
        val g = (mid ushr 8) and 0xFF
        val b = mid and 0xFF
        // Orange: red dominant, green mid, blue low.
        assertTrue("midpoint R=$r G=$g B=$b", r > g && g > b)
        assertTrue(r in 0x80..0xA0)
        assertTrue(g in 0x70..0x90)
        assertTrue(b < 0x60)
    }

    @Test
    fun master_bannerCopyAndDirection() {
        assertEquals("Ready", MasterSwitchLogic.bannerTitle(true))
        assertEquals(
            "Listening for apps…",
            MasterSwitchLogic.bannerSubtitle(true)
        )
        assertEquals("Island off", MasterSwitchLogic.bannerTitle(false))
        assertEquals(
            "Tap power to turn on",
            MasterSwitchLogic.bannerSubtitle(false)
        )
        assertEquals(1, MasterSwitchLogic.slideDirection(false, true))
        assertEquals(-1, MasterSwitchLogic.slideDirection(true, false))
        assertEquals(0, MasterSwitchLogic.slideDirection(true, true))
        assertEquals(0, MasterSwitchLogic.slideDirection(false, false))
    }

    @Test
    fun master_previewBlockedWhileOff() {
        assertFalse(MasterSwitchLogic.previewAllowed(false))
        assertTrue(MasterSwitchLogic.previewAllowed(true))
    }
}
