package com.mohnish.island

import org.junit.Assert.*
import org.junit.Test

/** v4.2.20: per-orientation island on/off. Owner turned every
 *  profile except Portrait off, yet the pill + expanded card
 *  still showed sideways in landscape fullscreen. */
class Logic432Test {

    @Test fun slabProfiles() {
        assertEquals("portrait", OrientationGate.profile(false, 393))
        assertEquals("landscape", OrientationGate.profile(true, 393))
    }

    @Test fun unfoldedProfiles() {
        assertEquals(
            "unfolded_portrait", OrientationGate.profile(false, 720)
        )
        assertEquals(
            "unfolded_landscape", OrientationGate.profile(true, 720)
        )
        assertEquals(
            "unfolded_portrait", OrientationGate.profile(false, 600)
        )
        assertEquals("portrait", OrientationGate.profile(false, 599))
    }

    @Test fun disabledProfileHidesIsland() {
        assertTrue(OrientationGate.hidden(profileEnabled = false))
        assertFalse(OrientationGate.hidden(profileEnabled = true))
    }

    @Test fun ownerSetupPortraitOnly() {
        // Portrait on, landscape/unfolded off: visible upright,
        // hidden rotated — the exact owner configuration.
        val enabled = mapOf(
            "portrait" to true, "landscape" to false,
            "unfolded_portrait" to false,
            "unfolded_landscape" to false
        )
        assertFalse(
            OrientationGate.hidden(
                enabled.getValue(OrientationGate.profile(false, 393))
            )
        )
        assertTrue(
            OrientationGate.hidden(
                enabled.getValue(OrientationGate.profile(true, 393))
            )
        )
    }

    @Test fun untilDismissedSliderStop() {
        assertEquals(5, NotifDisplayLogic.sliderPosition(5))
        assertEquals(11, NotifDisplayLogic.sliderPosition(0))
        assertEquals(0, NotifDisplayLogic.secondsForSlider(11))
        assertEquals(10, NotifDisplayLogic.secondsForSlider(10))
        assertEquals(1, NotifDisplayLogic.secondsForSlider(1))
        assertTrue(NotifDisplayLogic.isNever(0))
        assertFalse(NotifDisplayLogic.isNever(5))
        assertEquals("Until dismissed", NotifDisplayLogic.label(0))
        assertEquals("5s", NotifDisplayLogic.label(5))
        assertEquals(Long.MAX_VALUE, NotifDisplayLogic.displayMs(0))
        assertEquals(5_000L, NotifDisplayLogic.displayMs(5))
    }
}
