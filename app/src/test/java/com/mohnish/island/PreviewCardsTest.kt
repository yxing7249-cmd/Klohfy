package com.mohnish.island

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Previews + cards polish (studies 2026-12-15). */
class PreviewCardsTest {

    @Test fun previewsPillFirstPersistNoAutoRemove() {
        assertFalse(PreviewPresentation.AUTO_EXPAND)
        assertFalse(PreviewPresentation.INITIAL_EXPANDED)
        assertEquals(0L, PreviewPresentation.AUTO_REMOVE_MS)
    }

    @Test fun progressPreviewZeroToHundredInEightSeconds() {
        val start = ProgressPreviewLogic.frame(0L)
        assertEquals(0, start.percent)
        assertEquals(0f, start.fraction, 0.001f)
        assertEquals("0 MB of 480 MB · 8s left", start.subtitle)
        assertFalse(start.complete)

        val mid = ProgressPreviewLogic.frame(4_000L)
        assertEquals(50, mid.percent)
        assertEquals(240.0, mid.downloadedMb, 0.001)
        assertEquals(4, mid.etaSeconds)
        assertEquals("240 MB of 480 MB · 4s left", mid.subtitle)

        val end = ProgressPreviewLogic.frame(8_000L)
        assertEquals(100, end.percent)
        assertTrue(end.complete)
        assertEquals("480 MB of 480 MB · Complete", end.subtitle)

        // Past the end stays complete; before start stays 0.
        assertEquals(100, ProgressPreviewLogic.frame(60_000L).percent)
        assertEquals(0, ProgressPreviewLogic.frame(-5L).percent)
        // MB/ETA formula: rate = total / duration.
        assertEquals(60.0, ProgressPreviewLogic.rateMbPerSec, 0.001)
        assertEquals(0xFF00C677.toInt(), ProgressPreviewLogic.CHECK_ARGB)
        assertEquals(0xFF37A8FE.toInt(), ProgressPreviewLogic.RING_ARGB)
    }

    @Test fun gravlRestTimerDetectionAndFormat() {
        assertTrue(
            RestTimerLogic.isRestTimer(
                "com.gravl.app", "Gravl", "Rest", "0:45"
            )
        )
        assertTrue(
            RestTimerLogic.isRestTimer(
                "com.example.workout", "Workout", "Rest time", "0:45 left"
            )
        )
        // A message mentioning rest never hijacks the card.
        assertFalse(
            RestTimerLogic.isRestTimer(
                "com.whatsapp", "WhatsApp", "Sam", "take some rest"
            )
        )
        assertFalse(
            RestTimerLogic.isRestTimer(
                "com.whatsapp", "WhatsApp", "Sam", "rest time at 0:45?"
            )
        )
        assertEquals("00:45", RestTimerLogic.format(45_000L))
        assertEquals("00:00", RestTimerLogic.format(0L))
        assertEquals("01:30", RestTimerLogic.format(90_000L))
        assertEquals(45L, RestTimerLogic.PREVIEW_SECONDS)
        assertEquals("Rest time", RestTimerLogic.LABEL)
    }

    @Test fun clockPillHourglassMinutesAndPreviewTimer() {
        assertEquals("04m", ClockPillLogic.timerPillText(299_000L))
        assertEquals("00m", ClockPillLogic.timerPillText(45_000L))
        assertEquals("05m", ClockPillLogic.timerPillText(359_000L))
        assertEquals(299_000L, ClockPillLogic.PREVIEW_TIMER_MS)
        assertEquals(
            "00:04:59",
            ClockFormat.hms(ClockPillLogic.PREVIEW_TIMER_MS / 1000)
        )
    }

    @Test fun cardHeightsMediaTallerThanNavProgress150() {
        assertTrue(
            CardType.MEDIA.heightDp >= CardType.NAVIGATION.heightDp
        )
        assertEquals(112, CardType.PROGRESS.heightDp)
        val rest = CardData(
            type = CardType.GRAVL,
            extra = mapOf("kind" to RestTimerLogic.KIND)
        )
        assertEquals(104, cardHeightDp(rest, condensed = false))
        assertEquals(84, cardHeightDp(rest, condensed = true))
        assertTrue(RestTimerLogic.isRestCard(rest))
        assertFalse(
            RestTimerLogic.isRestCard(CardData(type = CardType.GRAVL))
        )
    }

    @Test fun sparseVoiceWavePeaks() {
        val bars = VoiceWaveLogic.BARS
        assertTrue(bars >= 40)
        val tall = VoiceWaveLogic.tallPeakCount(bars)
        // Sparse: a handful of tall peaks, most bars low.
        assertTrue(tall in 3..12)
        val low = (0 until bars).count {
            VoiceWaveLogic.peak(it, bars) <= 0.4f
        }
        assertTrue(low > bars / 2)
        for (i in 0 until bars) {
            assertTrue(VoiceWaveLogic.peak(i, bars) in 0f..1f)
        }
    }

    @Test fun chargingArcSweeps550NoSnap() {
        assertEquals(550, ChargingArcLogic.SWEEP_MS)
        assertTrue(ChargingArcLogic.sweepOnAppear(null, "charging"))
        assertTrue(ChargingArcLogic.sweepOnAppear("media", "charging"))
        assertFalse(ChargingArcLogic.sweepOnAppear("charging", "charging"))
        assertTrue(
            ChargingArcLogic.tweenOnChange(
                "charging", "charging", 0.54f, 0.55f
            )
        )
        assertFalse(
            ChargingArcLogic.tweenOnChange(
                "charging", "charging", 0.54f, 0.54f
            )
        )
    }

    @Test fun messageAlertsOwnKey() {
        assertTrue("message_alerts" in Prefs.DEFAULT_ORDER)
        assertTrue("gravl" in Prefs.DEFAULT_ORDER)
        val names = Prefs.INTEGRATIONS.toMap()
        assertEquals("Gravl", names["gravl"])
        assertEquals("Message alerts", names["message_alerts"])
        // No prefs init in unit tests: defaults stay enabled.
        assertTrue(Prefs.messageAlertsEnabled())
    }
}
