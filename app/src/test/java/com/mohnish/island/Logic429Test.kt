package com.mohnish.island
import org.junit.Assert.*
import org.junit.Test
class Logic429Test {
    @Test fun previewConfirmsEndImmediately() {
        // Owner diag: preview at +3.2s, removal at +7s, old 5s
        // timeout toasted falsely.
        assertTrue(RecEndLogic.confirmed(true, false, 1, 0))
        assertFalse(RecEndLogic.confirmed(true, true, 1, 0))
        assertTrue(RecEndLogic.END_TIMEOUT_MS > 7_000L)
    }
    @Test fun toolbarGoneSustainedConfirms() {
        assertFalse(RecEndLogic.confirmed(false, false, 3, 900))
        assertFalse(RecEndLogic.confirmed(false, false, 4, 500))
        assertTrue(RecEndLogic.confirmed(false, false, 4, 1200))
    }
    @Test fun toolbarPresentNeverConfirms() {
        assertFalse(RecEndLogic.confirmed(false, true, 99, 99_000))
    }
}
