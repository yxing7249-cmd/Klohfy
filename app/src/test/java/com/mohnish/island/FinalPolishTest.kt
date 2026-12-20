package com.mohnish.island

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Final polish+hardening: tick alignment, shell output cap,
 *  in-memory prefs fallback. */
class FinalPolishTest {

    @Test
    fun tickAlign_landsOnHalfSecondBoundary() {
        assertEquals(500L, TickAlign.nextDelayMs(1_000L))
        assertEquals(499L, TickAlign.nextDelayMs(1_001L))
        assertEquals(250L, TickAlign.nextDelayMs(1_250L))
        assertEquals(1L, TickAlign.nextDelayMs(1_499L))
        assertEquals(500L, TickAlign.nextDelayMs(1_500L))
    }

    @Test
    fun tickAlign_handlesNegativeAndBadPeriod() {
        assertEquals(250L, TickAlign.nextDelayMs(-250L))
        assertEquals(500L, TickAlign.nextDelayMs(123L, periodMs = 0L))
        assertEquals(1_000L, TickAlign.nextDelayMs(2_000L, periodMs = 1_000L))
    }

    @Test
    fun shellOutputCap_truncatesWithMarker() {
        assertEquals("abc", ShellOutputLogic.cap("abc", maxChars = 10))
        val capped = ShellOutputLogic.cap("a".repeat(100), maxChars = 10)
        assertTrue(capped.startsWith("a".repeat(10)))
        assertTrue(capped.contains("[truncated 90 chars]"))
        assertTrue(ShellOutputLogic.MAX_CHARS in 1..65_536)
        assertTrue(ShellOutputLogic.TIMEOUT_MS in 1_000L..30_000L)
    }

    @Test
    fun inMemoryPrefs_defaultsAndRoundTrip() {
        val sp = InMemorySharedPreferences()
        assertEquals(true, sp.getBoolean("missing", true))
        assertEquals(7, sp.getInt("missing", 7))
        assertEquals("d", sp.getString("missing", "d"))
        assertFalse(sp.contains("k"))
        sp.edit().putBoolean("k", true).putInt("n", 3)
            .putString("s", "v").putFloat("f", 1.5f)
            .putStringSet("set", mutableSetOf("a", "b")).apply()
        assertTrue(sp.getBoolean("k", false))
        assertEquals(3, sp.getInt("n", 0))
        assertEquals("v", sp.getString("s", null))
        assertEquals(1.5f, sp.getFloat("f", 0f), 0f)
        assertEquals(setOf("a", "b"), sp.getStringSet("set", null))
        // Wrong-type reads fall back to the default, never throw.
        assertEquals(9, sp.getInt("s", 9))
        sp.edit().remove("k").apply()
        assertFalse(sp.contains("k"))
        sp.edit().clear().apply()
        assertFalse(sp.contains("n"))
    }

    @Test
    fun prefsReadableBeforeInit() {
        // No init() in unit tests: must return defaults, not throw
        // UninitializedPropertyAccessException.
        assertEquals(true, Prefs.masterEnabled)
        assertEquals("System", Prefs.themeMode)
        assertTrue(Prefs.cardOrder.isNotEmpty())
    }
}
