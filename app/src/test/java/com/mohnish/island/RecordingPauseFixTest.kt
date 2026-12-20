package com.mohnish.island

import org.junit.Assert.*
import org.junit.Test

/**
 * Fix 2: Recording Pause from stack really paused, but after
 * collapse the island duration resumed counting while still
 * paused, then a false "Couldn't pause recording" toast.
 */
class RecordingPauseFixTest {

    // ---- RecPauseLogic: confirm ----

    @Test fun pauseConfirmsAfterPreFreezeTicks() {
        // Old rule (every sample <= first+1) could never confirm
        // this: timer ticked +2 before freezing. Trailing frozen
        // run confirms.
        val samples = listOf(
            0L to 10L, 400L to 11L, 800L to 12L,
            1200L to 12L, 1600L to 12L, 2000L to 12L,
            2400L to 12L
        )
        assertTrue(RecPauseLogic.pauseConfirmed(samples, null))
        assertFalse(RecPauseLogic.pauseProvenFailed(samples))
    }

    @Test fun pauseConfirmsOnSparseFrozenReads() {
        // Toolbar auto-collapsed: only two readable samples.
        val samples = listOf(0L to 30L, 2_100L to 30L)
        assertTrue(RecPauseLogic.pauseConfirmed(samples, null))
    }

    @Test fun runningTimerNeverConfirmsPause() {
        val samples = (0..10).map { i ->
            i * 400L to (10L + i * 400L / 1000L)
        }
        assertFalse(RecPauseLogic.pauseConfirmed(samples, null))
    }

    @Test fun unreadableTimerIsNotProvenFailure() {
        // No / too few samples (toolbar collapsed): keep the
        // session pause, never the false toast.
        assertFalse(RecPauseLogic.pauseProvenFailed(emptyList()))
        assertFalse(
            RecPauseLogic.pauseProvenFailed(listOf(0L to 10L))
        )
        assertFalse(RecPauseLogic.pauseProvenFailed(
            listOf(0L to 10L, 400L to 10L)
        ))
        // Frozen-ish tail is not failure either.
        assertFalse(RecPauseLogic.pauseProvenFailed(
            listOf(
                0L to 10L, 1000L to 11L, 2000L to 11L,
                3000L to 11L, 4000L to 11L
            )
        ))
    }

    @Test fun realtimeAdvancingTimerProvesPauseFailure() {
        val samples = (0..12).map { i ->
            i * 400L to (10L + (i * 400L) / 1000L)
        }
        assertTrue(RecPauseLogic.pauseProvenFailed(samples))
        assertFalse(RecPauseLogic.pauseConfirmed(samples, null))
    }

    @Test fun resumeConfirmAndFailure() {
        val advancing = listOf(
            0L to 30L, 500L to 30L, 1500L to 31L, 2500L to 32L
        )
        assertTrue(RecPauseLogic.resumeConfirmed(advancing, null))
        assertFalse(RecPauseLogic.resumeProvenFailed(advancing))
        val frozen = listOf(
            0L to 30L, 1000L to 30L, 2000L to 30L, 3200L to 30L
        )
        assertFalse(RecPauseLogic.resumeConfirmed(frozen, null))
        assertTrue(RecPauseLogic.resumeProvenFailed(frozen))
        // Unreadable timer: not a proven resume failure.
        assertFalse(RecPauseLogic.resumeProvenFailed(emptyList()))
    }

    // ---- RecStateLogic: session sync + external resume ----

    private fun poll(
        state: RecStateLogic.State, token: Long?,
        displayedMs: Long, atMs: Long,
        notifPaused: Boolean? = null
    ) = RecStateLogic.onPoll(
        state,
        RecStateLogic.Signal(
            notifPaused = notifPaused,
            timerTokenSec = token,
            timerFromRecorder = token != null
        ),
        displayedMs, atMs
    )

    @Test fun sessionPauseSurvivesPollsAndCollapseGap() {
        // Optimistic tap at timer=10s syncs the machine; polls
        // afterwards (incl. a long collapse gap with the timer
        // unreadable, then readable frozen at 11 after the
        // pre-freeze tick) must never un-pause.
        var state = RecStateLogic.onSessionPaused(
            RecStateLogic.State(), baselineTokenSec = 10L,
            by = "optimistic"
        )
        assertTrue(state.pausedConfirmed)
        state = poll(state, null, 10_500, 1_000) // unreadable
        assertTrue(state.pausedConfirmed)
        state = poll(state, 11L, 10_500, 6_000) // adopted baseline
        assertTrue(state.pausedConfirmed)
        state = poll(state, 11L, 10_500, 8_000)
        assertTrue(state.pausedConfirmed)
        // Null notification signal (proven start channel) too.
        state = poll(state, 11L, 10_500, 10_000, notifPaused = null)
        assertTrue(state.pausedConfirmed)
    }

    @Test fun externalResumeSyncsAtPlusTwoNotPlusOne() {
        var state = RecStateLogic.onSessionPaused(
            RecStateLogic.State(), baselineTokenSec = 10L,
            by = "optimistic"
        )
        state = poll(state, 11L, 10_500, 1_000) // pre-freeze tick
        assertTrue(state.pausedConfirmed)
        state = poll(state, 11L, 10_500, 3_000) // frozen
        assertTrue(state.pausedConfirmed)
        // Owner resumes via SystemUI: timer advances past
        // baseline+2 -> island syncs to running.
        state = poll(state, 12L, 10_500, 5_000)
        assertFalse(state.pausedConfirmed)
        assertEquals(-1L, state.pausedTokenSec)
    }

    @Test fun divergedDisplayStillDetectsFrozenTimer() {
        // Island counted to 40s while real timer froze at 25s:
        // old |token-displayed|<=3 gate reset the machine every
        // poll and could never recover.
        var state = RecStateLogic.State()
        var at = 0L
        repeat(5) {
            state = poll(state, 25L, 40_000L + at, at)
            at += 1_000L
        }
        assertTrue(state.pausedConfirmed)
        assertEquals("timer", state.pausedBy)
        // External resume from the diverged state also syncs.
        state = poll(state, 27L, 45_000, at)
        assertFalse(state.pausedConfirmed)
    }

    @Test fun wallClockTokenAheadStillRejected() {
        var state = RecStateLogic.State()
        repeat(6) { i ->
            state = poll(
                state, 18 * 3600L, 5_000L + i * 1_000L,
                i * 1_000L
            )
            assertFalse(state.pausedConfirmed)
        }
        assertFalse(state.timerProven)
    }

    @Test fun externalPauseDetectedWithoutPriorProof() {
        // Paused via SystemUI soon after start, before the timer
        // proved itself advancing: long freeze still confirms.
        var state = RecStateLogic.State()
        var at = 0L
        repeat(5) {
            state = poll(state, 8L, 8_000, at)
            at += 1_000L
        }
        assertTrue(state.pausedConfirmed)
    }

    @Test fun sessionResumeClearsPauseBaseline() {
        var state = RecStateLogic.onSessionPaused(
            RecStateLogic.State(), baselineTokenSec = 10L,
            by = "optimistic"
        )
        state = RecStateLogic.onSessionResumed(state)
        assertFalse(state.pausedConfirmed)
        assertEquals(-1L, state.pausedTokenSec)
        // First token after resume is adopted, not a freeze.
        state = poll(state, 11L, 11_000, 1_000)
        assertFalse(state.pausedConfirmed)
    }
}
