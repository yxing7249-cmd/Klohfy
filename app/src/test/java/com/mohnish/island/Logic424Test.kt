package com.mohnish.island

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v4.2.4 spec tests (FIX424-*). */

class StackScrollLogicTest {
    @Test fun viewportCapsAt70Percent() {
        assertEquals(
            560f, StackScrollLogic.viewportDp(900f, 800f, 40f), 0.01f
        )
    }

    @Test fun viewportBottomMarginWins() {
        // 800 - 300 - 16 = 484 < 560
        assertEquals(
            484f, StackScrollLogic.viewportDp(900f, 800f, 300f), 0.01f
        )
    }

    @Test fun shortContentNotScrollable() {
        val vp = StackScrollLogic.viewportDp(300f, 800f, 40f)
        assertEquals(300f, vp, 0.01f)
        assertFalse(StackScrollLogic.scrollable(300f, vp))
        assertTrue(StackScrollLogic.scrollable(900f, 560f))
    }

    @Test fun indicatorGeometry() {
        assertNull(StackScrollLogic.indicator(900f, 560f, 0, 0))
        val top = StackScrollLogic.indicator(900f, 560f, 0, 340)!!
        val bottom = StackScrollLogic.indicator(900f, 560f, 340, 340)!!
        assertTrue(top.thumbHeightDp in 28f..72f)
        assertEquals(16f, top.thumbTopDp, 0.01f)
        assertTrue(bottom.thumbTopDp > top.thumbTopDp)
    }

    @Test fun chargingRemainTokens() {
        assertEquals(
            listOf("18", "m", "until", "full"),
            ChargingRemainLogic.tokens("18 m until full")
        )
        assertEquals(
            listOf("1", "h", "5", "m", "until", "full"),
            ChargingRemainLogic.tokens("1 h 5 m until full")
        )
        assertEquals(
            listOf("Fully", "charged"),
            ChargingRemainLogic.tokens("Fully charged")
        )
        assertEquals(listOf("Charging"), ChargingRemainLogic.tokens("Charging"))
    }
}

class GestureArbiterTest {
    private val slop = 8f

    @Test fun verticalWins() {
        assertEquals(
            GestureArbiter.Lock.VERTICAL,
            GestureArbiter.lock(2f, 20f, slop)
        )
        assertEquals(
            GestureArbiter.Lock.VERTICAL,
            GestureArbiter.lock(10f, 13f, slop)
        )
    }

    @Test fun horizontalWins() {
        assertEquals(
            GestureArbiter.Lock.HORIZONTAL,
            GestureArbiter.lock(20f, 2f, slop)
        )
        assertEquals(
            GestureArbiter.Lock.HORIZONTAL,
            GestureArbiter.lock(-20f, 2f, slop)
        )
    }

    @Test fun diagonal45ForceTieVertical() {
        assertEquals(
            GestureArbiter.Lock.NONE,
            GestureArbiter.lock(10f, 10f, slop)
        )
        assertEquals(
            GestureArbiter.Lock.VERTICAL,
            GestureArbiter.lock(17f, 17f, slop)
        )
    }

    @Test fun belowSlopNone() {
        assertEquals(
            GestureArbiter.Lock.NONE,
            GestureArbiter.lock(3f, 3f, slop)
        )
    }
}

class PillSizeLogicTest {
    private val types = listOf(
        "media", "gravl", "navigation", "flashlight", "clock",
        "screen_recording", "charging", "sports_score",
        "voice_recorder", "progress_indication", "volume",
        "brightness", "widget"
    )

    @Test fun everyTypeSameToken() {
        for (type in types) {
            val size = PillSizeLogic.sizeFor(type, 0f, 0f, 400f)
            assertEquals("$type width", 136f, size.widthDp, 0.01f)
            assertEquals("$type height", 41f, size.heightDp, 0.01f)
        }
        for (event in CapsuleEvent.entries) {
            val size = PillSizeLogic.sizeForCapsule(
                event.name, 0f, 0f, 400f
            )
            assertEquals(136f, size.widthDp, 0.01f)
            assertEquals(41f, size.heightDp, 0.01f)
        }
    }

    @Test fun calibrationShiftsAllEqually() {
        // Calibration is a delta: -16 shifts every type to 120.
        val a = PillSizeLogic.sizeFor("media", -16f, 0f, 400f)
        val b = PillSizeLogic.sizeFor("charging", -16f, 0f, 400f)
        assertEquals(a, b)
        assertEquals(120f, a.widthDp, 0.01f)
    }

    @Test fun outlineEnvelopeUniform() {
        for (type in types) {
            val o = PillOutlineLogic.forType(type, 50)
            assertTrue("$type arc", o.arcFraction > 0f)
            assertEquals(3f, o.insetDp, 0.01f)
            assertEquals(2f, o.strokeDp, 0.01f)
            assertEquals(2f, o.outerExtentDp, 0.01f)
        }
        assertEquals(
            0.5f, PillOutlineLogic.forType("charging", 50).arcFraction,
            0.01f
        )
        assertEquals(
            1f, PillOutlineLogic.forType("media").arcFraction, 0.01f
        )
        for (event in CapsuleEvent.entries) {
            val o = PillOutlineLogic.forCapsule(event.name)
            assertEquals(1f, o.arcFraction, 0.01f)
            assertEquals(2f, o.outerExtentDp, 0.01f)
        }
        // Charging glow/mid/comet insets keep outer extent 2dp.
        assertEquals(4.75f, PillOutlineLogic.insetForStroke(5.5f), 0.01f)
        assertEquals(3.8f, PillOutlineLogic.insetForStroke(3.6f), 0.01f)
        assertEquals(6f, PillOutlineLogic.insetForStroke(8f), 0.01f)
    }

    @Test fun slotsFit() {
        assertTrue(PillSlotLogic.fitsAtWidth(136f))
        assertTrue(PillSlotLogic.fitsAtWidth(120f))
        assertEquals(28f, PillSlotLogic.LEFT_CENTRE_DP, 0.01f)
        assertEquals(21f, PillSlotLogic.GLYPH_DP, 0.01f)
    }

    @Test fun restingHeal() {
        val none = PillTransitionLogic.Kind.NONE
        assertTrue(
            PillRestingLogic.healNeeded(none, 0.7f, 1f, 0f, false, true)
        )
        assertTrue(
            PillRestingLogic.healNeeded(none, 1f, 0.5f, 0f, false, true)
        )
        assertTrue(
            PillRestingLogic.healNeeded(none, 1f, 1f, 4f, false, true)
        )
        assertFalse(
            PillRestingLogic.healNeeded(none, 1f, 1f, 0f, false, true)
        )
        assertFalse(
            PillRestingLogic.healNeeded(none, 0.7f, 1f, 0f, true, true)
        )
        assertFalse(
            PillRestingLogic.healNeeded(
                PillTransitionLogic.Kind.SWAP, 0.7f, 1f, 0f, false, true
            )
        )
        assertTrue(
            PillRestingLogic.capsuleExitMayShrink("capsule:A:1", "capsule:A:1")
        )
        assertFalse(
            PillRestingLogic.capsuleExitMayShrink("capsule:B:2", "capsule:A:1")
        )
    }
}

class CapsulePreemptLogicTest {
    @Test fun decisionTable() {
        val d = CapsulePreemptLogic::decide
        assertEquals(
            CapsulePreemptLogic.Action.PRESENT,
            d(null, false, "WIFI_CONNECTED", true, true)
        )
        assertEquals(
            CapsulePreemptLogic.Action.REPLACE,
            d("WIFI_CONNECTED", false, "VPN_ENABLED", true, true)
        )
        assertEquals(
            CapsulePreemptLogic.Action.REFRESH,
            d("WIFI_CONNECTED", false, "WIFI_CONNECTED", true, true)
        )
        assertEquals(
            CapsulePreemptLogic.Action.PEND,
            d("WIFI_CONNECTED", true, "VPN_ENABLED", true, true)
        )
        assertEquals(
            CapsulePreemptLogic.Action.IGNORE,
            d("WIFI_CONNECTED", false, "VPN_ENABLED", false, true)
        )
        assertEquals(
            CapsulePreemptLogic.Action.IGNORE,
            d(null, false, "VPN_ENABLED", true, false)
        )
    }

    @Test fun timerResetsOnReplace() {
        // Setting 2s: A at 0, B replaces at 1000 -> B hides 3000.
        val disappear = CapsulePreemptLogic.disappearAtMs(
            1000L, "VPN_ENABLED", 2, replaced = true
        )
        assertEquals(3000L, disappear)
        // Fresh present includes appear window.
        assertEquals(
            2700L,
            CapsulePreemptLogic.disappearAtMs(
                0L, "VPN_ENABLED", 2, replaced = false
            )
        )
    }

    @Test fun specialDurations() {
        assertEquals(
            4000L,
            CapsulePreemptLogic.visibleMs("SOUND_PROFILE_VIBRATE", 2)
        )
        assertEquals(
            2000L, CapsulePreemptLogic.visibleMs("APP_UPDATED", 30)
        )
        assertEquals(300L, CapsulePreemptLogic.appearMs("APP_UPDATED"))
        assertEquals(530L, CapsulePreemptLogic.disappearMs("VPN_ENABLED"))
    }

    @Test fun capsuleCrossfadePlan() {
        val plan = PillTransitionLogic.plan(
            "capsule:WIFI_CONNECTED:1", "capsule:VPN_ENABLED:2",
            expanded = false, swipeDirection = 0
        )
        assertEquals(
            PillTransitionLogic.Kind.CAPSULE_CROSSFADE, plan.kind
        )
        assertEquals(0, plan.shrinkMs)
        assertEquals(0, plan.growMs)
        // Status -> capsule unchanged (supersede).
        val plan2 = PillTransitionLogic.plan(
            "charging", "capsule:VPN_ENABLED:2",
            expanded = false, swipeDirection = 0
        )
        assertEquals(PillTransitionLogic.Kind.SUPERSEDE, plan2.kind)
    }
}

class SystemUiTorchFilterTest {
    private fun match(
        pkg: String = "com.android.systemui",
        channel: String? = null,
        title: String = "", text: String = "",
        big: String = "", sub: String = "",
        actions: List<String> = emptyList()
    ) = SystemUiTorchFilter.match(pkg, channel, title, text, big, sub, actions)

    @Test fun channelVariants() {
        assertEquals(
            SystemUiTorchFilter.Match.CHANNEL,
            match(channel = "torch")
        )
        assertEquals(
            SystemUiTorchFilter.Match.CHANNEL,
            match(channel = "com.android.systemui.flashlight_status")
        )
        assertNull(match(channel = "torchwood"))
    }

    @Test fun titleVariants() {
        assertEquals(
            SystemUiTorchFilter.Match.TITLE, match(title = "Torch is on")
        )
        assertEquals(
            SystemUiTorchFilter.Match.TITLE,
            match(title = "The flashlight is turned on.")
        )
        assertEquals(
            SystemUiTorchFilter.Match.TITLE, match(title = "Torch: on")
        )
    }

    @Test fun textFallbackAndTitleAction() {
        assertEquals(
            SystemUiTorchFilter.Match.TEXT,
            match(title = "System", text = "Flashlight is on")
        )
        assertEquals(
            SystemUiTorchFilter.Match.TITLE_ACTION,
            match(title = "Torch", actions = listOf("Turn off"))
        )
    }

    @Test fun nearMissesShown() {
        assertNull(match(title = "Torch sale is on"))
        assertNull(match(title = "Torch is unavailable"))
        assertNull(match(title = "Torch turned off"))
        assertNull(match(title = "Charging", text = "USB connected"))
        assertNull(match(title = "Screenshot saved"))
        assertNull(match(pkg = "android", title = "Torch is on"))
        assertNull(match(pkg = "com.example", channel = "torch"))
    }
}

class ElapsedAnchorLogicTest {
    private val wall = 1_700_000_000_000L
    private val elapsed = 500_000L

    @Test fun chronometerWhenStopwatch() {
        val d = ElapsedAnchorLogic.derive(
            isTimer = false, paused = false, showChronometer = true,
            countDown = false, whenMs = wall - 65_000, textMs = null,
            postTimeMs = wall - 65_000, wallNowMs = wall,
            elapsedNowMs = elapsed, isNew = true
        )
        assertEquals(
            ElapsedAnchorLogic.Source.CHRONOMETER_WHEN, d.anchor.source
        )
        assertEquals(
            65_000L, ElapsedAnchorLogic.displayedMs(d.anchor, elapsed)
        )
        assertEquals(
            66_000L, ElapsedAnchorLogic.displayedMs(d.anchor, elapsed + 1000)
        )
    }

    @Test fun stuckZeroRegressionTextAtPost() {
        // No chronometer, text 00:00 posted 30s ago, receipt now:
        // counts from post, never stuck.
        val d = ElapsedAnchorLogic.derive(
            isTimer = false, paused = false, showChronometer = false,
            countDown = false, whenMs = 0, textMs = 0L,
            postTimeMs = wall - 30_000, wallNowMs = wall,
            elapsedNowMs = elapsed, isNew = true
        )
        assertEquals(30_000L, ElapsedAnchorLogic.displayedMs(d.anchor, elapsed))
    }

    @Test fun firstSeenCounts() {
        val d = ElapsedAnchorLogic.derive(
            isTimer = false, paused = false, showChronometer = false,
            countDown = false, whenMs = 0, textMs = null,
            postTimeMs = wall, wallNowMs = wall,
            elapsedNowMs = elapsed, isNew = true
        )
        assertEquals(ElapsedAnchorLogic.Source.FIRST_SEEN, d.anchor.source)
        assertEquals(
            5_000L,
            ElapsedAnchorLogic.displayedMs(d.anchor, elapsed + 5_000)
        )
    }

    @Test fun staleReplayUsesReceipt() {
        val d = ElapsedAnchorLogic.derive(
            isTimer = false, paused = false, showChronometer = false,
            countDown = false, whenMs = 0, textMs = 60_000L,
            postTimeMs = wall - 3_600_000, wallNowMs = wall,
            elapsedNowMs = elapsed, isNew = false
        )
        assertEquals(
            ElapsedAnchorLogic.Source.TEXT_AT_RECEIPT, d.anchor.source
        )
        assertEquals(60_000L, ElapsedAnchorLogic.displayedMs(d.anchor, elapsed))
    }

    @Test fun insaneWhenFallsThrough() {
        val d = ElapsedAnchorLogic.derive(
            isTimer = false, paused = false, showChronometer = true,
            countDown = false, whenMs = wall + 3_600_000, textMs = 10_000L,
            postTimeMs = wall, wallNowMs = wall,
            elapsedNowMs = elapsed, isNew = true
        )
        assertEquals(ElapsedAnchorLogic.Source.TEXT_AT_POST, d.anchor.source)
    }

    @Test fun pausedZeroAndFrozen() {
        val zero = ElapsedAnchorLogic.derive(
            isTimer = false, paused = true, showChronometer = false,
            countDown = false, whenMs = 0, textMs = 0L,
            postTimeMs = wall, wallNowMs = wall,
            elapsedNowMs = elapsed, isNew = true
        )
        assertEquals(0L, ElapsedAnchorLogic.displayedMs(zero.anchor, elapsed + 99_000))
        val frozen = ElapsedAnchorLogic.derive(
            isTimer = false, paused = true, showChronometer = false,
            countDown = false, whenMs = 0, textMs = 18_000L,
            postTimeMs = wall, wallNowMs = wall,
            elapsedNowMs = elapsed, isNew = true
        )
        assertEquals(
            18_000L,
            ElapsedAnchorLogic.displayedMs(frozen.anchor, elapsed + 99_000)
        )
    }

    @Test fun staticRepostNeverResets() {
        val first = ElapsedAnchorLogic.derive(
            isTimer = false, paused = false, showChronometer = false,
            countDown = false, whenMs = 0, textMs = null,
            postTimeMs = wall, wallNowMs = wall,
            elapsedNowMs = elapsed, isNew = true
        ).anchor
        // 30s later a static "00:00" repost arrives.
        val second = ElapsedAnchorLogic.derive(
            isTimer = false, paused = false, showChronometer = false,
            countDown = false, whenMs = 0, textMs = 0L,
            postTimeMs = wall + 30_000, wallNowMs = wall + 30_000,
            elapsedNowMs = elapsed + 30_000, isNew = true,
            previous = first
        )
        assertEquals("kept", second.reanchor)
        assertEquals(
            30_000L,
            ElapsedAnchorLogic.displayedMs(second.anchor, elapsed + 30_000)
        )
    }

    @Test fun timerCountdownAndZeroClamp() {
        val d = ElapsedAnchorLogic.derive(
            isTimer = true, paused = false, showChronometer = true,
            countDown = true, whenMs = wall + 90_000, textMs = null,
            postTimeMs = wall, wallNowMs = wall,
            elapsedNowMs = elapsed, isNew = true
        )
        assertEquals(90_000L, ElapsedAnchorLogic.displayedMs(d.anchor, elapsed))
        assertEquals(
            0L, ElapsedAnchorLogic.displayedMs(d.anchor, elapsed + 200_000)
        )
    }

    @Test fun formats() {
        assertEquals("04:05", ElapsedAnchorLogic.formatPill(245_000))
        assertEquals("1:02:03", ElapsedAnchorLogic.formatPill(3_723_000))
        assertEquals("04:05", ElapsedAnchorLogic.formatCard(245_000))
        assertEquals("01:02:03", ElapsedAnchorLogic.formatCard(3_723_000))
        assertEquals(
            "00:04:05", ElapsedAnchorLogic.formatClockCard(245_000, false)
        )
        assertEquals(
            "04:05", ElapsedAnchorLogic.formatClockCard(245_000, true)
        )
    }

    @Test fun parseHundredths() {
        assertEquals(3_420L, ElapsedAnchorLogic.parseTimeMs("00:03.42"))
        assertNull(ElapsedAnchorLogic.parseTimeMs("no time"))
    }
}

class ClockClassifyLogicTest {
    @Test fun packages() {
        assertTrue(ClockClassifyLogic.isClockPackage("com.oplus.alarmclock"))
        assertTrue(ClockClassifyLogic.isClockPackage("com.oppo.alarmclock"))
        assertTrue(ClockClassifyLogic.isClockPackage("com.oneplus.deskclock"))
        assertTrue(ClockClassifyLogic.isClockPackage("com.coloros.clock"))
        assertTrue(ClockClassifyLogic.isClockPackage("com.google.android.deskclock"))
        assertFalse(ClockClassifyLogic.isClockPackage("com.example.clock"))
    }

    @Test fun signalRequired() {
        assertNull(
            ClockClassifyLogic.hasSignal(
                "alarm", false, emptyList(), "Alarm", "7:00 AM"
            )
        )
        assertEquals(
            "chronometer",
            ClockClassifyLogic.hasSignal(
                "", true, emptyList(), "", ""
            )
        )
        assertEquals(
            "actions",
            ClockClassifyLogic.hasSignal(
                "", false, listOf(ActionMatch.Kind.PAUSE), "", ""
            )
        )
    }

    @Test fun kindAndPaused() {
        assertEquals(
            "timer",
            ClockClassifyLogic.kind(
                true, emptyList(), "", "", ""
            )
        )
        assertEquals(
            "stopwatch",
            ClockClassifyLogic.kind(
                false, listOf(ActionMatch.Kind.LAP), "", "Timer", ""
            )
        )
        assertTrue(
            ClockClassifyLogic.isPaused(
                listOf(ActionMatch.Kind.RESUME), false, true
            )
        )
        assertFalse(
            ClockClassifyLogic.isPaused(
                listOf(
                    ActionMatch.Kind.RESUME, ActionMatch.Kind.PAUSE
                ), false, true
            )
        )
        assertTrue(
            ClockClassifyLogic.isPaused(emptyList(), false, true)
        )
    }

    @Test fun restartClassifiesReset() {
        assertEquals(
            ActionMatch.Kind.RESET, ActionMatch.classify("Restart", 0)
        )
        assertEquals(
            ActionMatch.Kind.RESUME, ActionMatch.classify("Resume", 0)
        )
        assertEquals(
            ActionMatch.Kind.ADD_MINUTE,
            ActionMatch.classify("+1 min", 0)
        )
    }
}

class ScreenRecLogicTest {
    private fun classify(
        pkg: String = "com.oplus.screenrecorder",
        title: String = "", text: String = "",
        ongoing: Boolean = true, chronometer: Boolean = false,
        actions: List<ScreenRecLogic.RecActionKind> = emptyList(),
        channel: String = ""
    ) = ScreenRecLogic.classify(
        pkg, title, text, "", ongoing, chronometer, actions, channel
    )

    @Test fun verdictMatrix() {
        // Strict gate (2026-12-15): only the proven package on
        // its known start/init channels. Start wins over its
        // "running in the background" title; init = preparing.
        assertEquals(
            ScreenRecLogic.Verdict.CONTROL,
            classify(
                title = "Screen recording is running in the background",
                channel = "start_record_channel_id"
            )
        )
        assertEquals(
            ScreenRecLogic.Verdict.NONE,
            classify(channel = "init_record_channel_id")
        )
        // Same package, any other/no channel: never control,
        // however recording-shaped the content is.
        assertEquals(
            ScreenRecLogic.Verdict.NONE,
            classify(title = "00:28 Recording…")
        )
        assertEquals(
            ScreenRecLogic.Verdict.NONE,
            classify(chronometer = true, channel = "other_channel")
        )
        assertEquals(
            ScreenRecLogic.Verdict.NONE,
            classify(
                actions = listOf(ScreenRecLogic.RecActionKind.PAUSE)
            )
        )
        assertEquals(
            ScreenRecLogic.Verdict.NONE,
            classify(title = "Recording saved", ongoing = false)
        )
        // Voice recorders / OEM / SystemUI generic recording
        // wording: never screen recording (voice card instead).
        for (pkg in listOf(
            "com.coloros.soundrecorder", "com.oplus.soundrecorder",
            "com.google.android.apps.recorder",
            "com.android.systemui", "android", "com.oplus.something",
            "com.example.screenrecorder", "com.example.app"
        )) {
            assertEquals(
                pkg, ScreenRecLogic.Verdict.NONE,
                classify(
                    pkg = pkg, title = "Recording 00:28",
                    chronometer = true,
                    actions = listOf(
                        ScreenRecLogic.RecActionKind.PAUSE
                    ),
                    channel = "start_record_channel_id"
                )
            )
        }
    }

    @Test fun actionMapping() {
        assertEquals(
            ScreenRecLogic.RecActionKind.PAUSE,
            ScreenRecLogic.recActionKind("Pause")
        )
        assertEquals(
            ScreenRecLogic.RecActionKind.RESUME,
            ScreenRecLogic.recActionKind("Continue")
        )
        assertEquals(
            ScreenRecLogic.RecActionKind.END,
            ScreenRecLogic.recActionKind("Stop")
        )
        assertEquals(
            ScreenRecLogic.RecActionKind.END,
            ScreenRecLogic.recActionKind("Finish recording")
        )
        // Deliberately not resume.
        assertEquals(
            ScreenRecLogic.RecActionKind.OTHER,
            ScreenRecLogic.recActionKind("Play")
        )
        assertEquals(
            ScreenRecLogic.RecActionKind.OTHER,
            ScreenRecLogic.recActionKind("Start")
        )
    }

    @Test fun pausedAndFirstPerKind() {
        assertTrue(
            ScreenRecLogic.isPaused(
                listOf(ScreenRecLogic.RecActionKind.RESUME), "", ""
            )
        )
        assertFalse(
            ScreenRecLogic.isPaused(
                listOf(
                    ScreenRecLogic.RecActionKind.RESUME,
                    ScreenRecLogic.RecActionKind.PAUSE
                ), "Paused", ""
            )
        )
        val first = ScreenRecLogic.firstPerKind(
            listOf(
                ScreenRecLogic.RecActionKind.PAUSE,
                ScreenRecLogic.RecActionKind.PAUSE,
                ScreenRecLogic.RecActionKind.END
            )
        )
        assertEquals(0, first[ScreenRecLogic.RecActionKind.PAUSE])
        assertEquals(2, first[ScreenRecLogic.RecActionKind.END])
    }

    @Test fun fingerprintStableAcrossElapsed() {
        val a = NotificationFingerprint.screenRecording(
            "com.oplus.screenrecorder", "recording"
        )
        val b = NotificationFingerprint.screenRecording(
            "com.oplus.screenrecorder", "recording"
        )
        val c = NotificationFingerprint.screenRecording(
            "com.oplus.screenrecorder", "paused"
        )
        assertEquals(a, b)
        assertFalse(a == c)
    }

    @Test fun cardHeights() {
        val withActions = CardData(
            type = CardType.SCREEN_RECORDING,
            extra = mapOf("route" to "actions")
        )
        val displayOnly = CardData(
            type = CardType.SCREEN_RECORDING,
            extra = mapOf("route" to "displayOnly")
        )
        assertEquals(84, cardHeightDp(withActions, false))
        assertEquals(76, cardHeightDp(withActions, true))
        assertEquals(84, cardHeightDp(displayOnly, false))
        assertEquals(76, cardHeightDp(displayOnly, true))
    }
}

class CardGestureLogicTest {
    private fun gesture(
        type: String = "gravl", sbn: Boolean = true,
        preview: Boolean = false, sheet: Boolean = false,
        replying: Boolean = false, call: Boolean = false,
        clearable: Boolean = true, ongoing: Boolean = false,
        isOn: Boolean = true
    ) = CardGestureLogic.gestureFor(
        type, sbn, preview, sheet, replying, call, clearable, ongoing, isOn
    )

    @Test fun classification() {
        assertEquals(
            CardGestureLogic.Gesture.DIRECT_DISMISS, gesture()
        )
        assertEquals(
            CardGestureLogic.Gesture.LIVE_REVEAL,
            gesture(clearable = false)
        )
        assertEquals(
            CardGestureLogic.Gesture.LIVE_REVEAL,
            gesture(ongoing = true)
        )
        assertEquals(
            CardGestureLogic.Gesture.LIVE_REVEAL, gesture(call = true)
        )
        for (type in CardGestureLogic.LIVE_TYPES) {
            assertEquals(
                type, CardGestureLogic.Gesture.LIVE_REVEAL,
                gesture(type = type)
            )
        }
        assertEquals(
            CardGestureLogic.Gesture.NONE,
            gesture(type = "flashlight", isOn = false, sbn = false)
        )
        assertEquals(
            CardGestureLogic.Gesture.NONE, gesture(type = "volume", sbn = false)
        )
        assertEquals(
            CardGestureLogic.Gesture.NONE, gesture(preview = true)
        )
        assertEquals(
            CardGestureLogic.Gesture.NONE, gesture(sheet = true)
        )
        assertEquals(
            CardGestureLogic.Gesture.NONE, gesture(replying = true)
        )
        assertEquals(
            CardGestureLogic.Gesture.NONE, gesture(sbn = false)
        )
        // Terminal clearable progress direct-dismisses.
        assertEquals(
            CardGestureLogic.Gesture.DIRECT_DISMISS,
            CardGestureLogic.gestureFor(
                "progress_indication", true, false, false, false,
                false, true, false, true, terminalState = true
            )
        )
        assertEquals(
            CardGestureLogic.Gesture.LIVE_REVEAL,
            CardGestureLogic.gestureFor(
                "progress_indication", true, false, false, false,
                false, false, true, true, terminalState = true
            )
        )
    }
}

class LiveRevealLogicTest {
    @Test fun dragMapping() {
        assertEquals(0f, LiveRevealLogic.dragOffsetDp(0f), 0.01f)
        assertEquals(72f, LiveRevealLogic.dragOffsetDp(72f), 0.01f)
        assertTrue(LiveRevealLogic.dragOffsetDp(200f) <= 90f)
        assertTrue(LiveRevealLogic.dragOffsetDp(-200f) >= -24f)
        assertTrue(LiveRevealLogic.dragOffsetDp(-10f) < 0f)
    }

    @Test fun decideThresholdsAndFling() {
        assertEquals(
            LiveRevealLogic.RevealRelease.OPEN,
            LiveRevealLogic.decide(false, 36f, 0f)
        )
        assertEquals(
            LiveRevealLogic.RevealRelease.CLOSE,
            LiveRevealLogic.decide(false, 35f, 0f)
        )
        assertEquals(
            LiveRevealLogic.RevealRelease.OPEN,
            LiveRevealLogic.decide(true, 28f, 0f)
        )
        assertEquals(
            LiveRevealLogic.RevealRelease.CLOSE,
            LiveRevealLogic.decide(true, 27f, 0f)
        )
        assertEquals(
            LiveRevealLogic.RevealRelease.OPEN,
            LiveRevealLogic.decide(false, 24f, 700f)
        )
        assertEquals(
            LiveRevealLogic.RevealRelease.CLOSE,
            LiveRevealLogic.decide(true, 60f, -700f)
        )
        // Counter-fling wins.
        assertEquals(
            LiveRevealLogic.RevealRelease.CLOSE,
            LiveRevealLogic.decide(false, 60f, -700f)
        )
    }

    @Test fun trayMathAndTimeout() {
        assertEquals(0f, LiveRevealLogic.trayAlpha(0.2f), 0.01f)
        assertEquals(1f, LiveRevealLogic.trayAlpha(1f), 0.01f)
        assertEquals(0.84f, LiveRevealLogic.trayScale(0f), 0.01f)
        assertEquals(1f, LiveRevealLogic.trayScale(1f), 0.01f)
        assertEquals(0f, LiveRevealLogic.labelAlpha(0.55f), 0.01f)
        assertTrue(LiveRevealLogic.shouldTimeout(true, 0, 0, 4000))
        assertFalse(LiveRevealLogic.shouldTimeout(true, 0, 3000, 4000))
        assertFalse(LiveRevealLogic.shouldTimeout(false, 0, 0, 9999))
    }
}

class SessionHideLogicTest {
    private fun record(
        key: String = "k1", pkg: String = "com.weather",
        type: String = "gravl", channel: String = "alerts",
        category: String = "status", notifId: Int = 7,
        tagHash: String = "th", removedAt: Long = 0,
        postTime: Long = 1000, whenMs: Long = 0,
        chronometer: Boolean = false, stateSig: String = "",
        kind: SuppressionKind = SuppressionKind.SESSION_HIDE
    ) = SuppressionRecord(
        key = key, pkg = pkg, typeKey = type, fingerprint = "fp1",
        mode = SwipeDismissLogic.DismissMode.HIDE,
        dismissedAtWallMs = 500, postTimeMs = postTime,
        transient = false, removedAtWallMs = removedAt,
        kind = kind, channelId = channel, category = category,
        notifId = notifId, tagHash = tagHash, whenMs = whenMs,
        showChronometer = chronometer, stateSig = stateSig
    )

    private fun identity(
        key: String = "k1", pkg: String = "com.weather",
        notifId: Int = 7, tagHash: String = "th",
        channel: String = "alerts", category: String = "status",
        type: String = "gravl"
    ) = SessionHideLogic.SessionIdentity(
        key, pkg, notifId, tagHash, channel, category, type
    )

    @Test fun identityTiers() {
        assertEquals(
            SessionHideLogic.SessionVia.KEY,
            SessionHideLogic.sessionMatch(record(), identity())
        )
        assertEquals(
            SessionHideLogic.SessionVia.PKG_ID_TAG,
            SessionHideLogic.sessionMatch(record(), identity(key = "k2"))
        )
        assertEquals(
            SessionHideLogic.SessionVia.PKG_CHANNEL_CATEGORY,
            SessionHideLogic.sessionMatch(
                record(), identity(key = "k2", notifId = 9, tagHash = "x")
            )
        )
        assertNull(
            SessionHideLogic.sessionMatch(
                record(),
                identity(key = "k2", notifId = 9, tagHash = "x", channel = "other")
            )
        )
    }

    @Test fun recordingGuardBothWays() {
        val control = record(type = "screen_recording")
        assertNull(
            SessionHideLogic.sessionMatch(
                control, identity(type = "gravl")
            )
        )
        assertNull(
            SessionHideLogic.sessionMatch(
                record(), identity(type = "screen_recording")
            )
        )
        // Tier 3 excluded for control even same type.
        assertNull(
            SessionHideLogic.sessionMatch(
                control,
                identity(
                    key = "k2", notifId = 9, tagHash = "x",
                    type = "screen_recording"
                )
            )
        )
    }

    @Test fun suppressIgnoresContentChange() {
        val decision = SessionHideLogic.sessionDecision(
            listOf(record()), identity(), fingerprint = "fpCHANGED",
            postTimeMs = 1000, whenMs = 0, showChronometer = false,
            nowMs = 2000
        )
        assertTrue(decision is SessionHideLogic.SessionDecision.Suppress)
        assertTrue(
            (decision as SessionHideLogic.SessionDecision.Suppress)
                .fpChangedIgnored
        )
    }

    @Test fun removalGraceAndNewInstance() {
        val removed = record(removedAt = 10_000)
        // Within grace, inconclusive: suppress.
        assertTrue(
            SessionHideLogic.sessionDecision(
                listOf(removed), identity(), "fp1",
                postTimeMs = 1000, whenMs = 0,
                showChronometer = false, nowMs = 10_500
            ) is SessionHideLogic.SessionDecision.Suppress
        )
        // Grace expired: clear + show.
        val expired = SessionHideLogic.sessionDecision(
            listOf(removed), identity(), "fp1",
            postTimeMs = 0, whenMs = 0,
            showChronometer = false, nowMs = 12_000
        )
        assertTrue(
            expired is SessionHideLogic.SessionDecision.ClearAndShow
        )
        // New postTime after removal: new instance immediately.
        val fresh = SessionHideLogic.sessionDecision(
            listOf(removed), identity(), "fp1",
            postTimeMs = 11_000, whenMs = 0,
            showChronometer = false, nowMs = 11_100
        )
        assertTrue(fresh is SessionHideLogic.SessionDecision.ClearAndShow)
        // Same postTime repost: same instance, unstamp + suppress.
        val same = SessionHideLogic.sessionDecision(
            listOf(removed), identity(), "fp1",
            postTimeMs = 1000, whenMs = 0,
            showChronometer = false, nowMs = 20_000
        )
        assertTrue(same is SessionHideLogic.SessionDecision.Suppress)
        assertTrue(
            (same as SessionHideLogic.SessionDecision.Suppress).unstamp
        )
    }

    @Test fun typedResurrection() {
        fun decision(
            type: String, old: String, new: String
        ) = SessionHideLogic.sessionDecision(
            listOf(record(type = type, stateSig = old)),
            identity(type = type), "fp1",
            postTimeMs = 1000, whenMs = 0, showChronometer = false,
            nowMs = 2000, stateSig = new
        )
        assertTrue(
            decision("progress_indication", "running", "complete")
                is SessionHideLogic.SessionDecision.ClearAndShow
        )
        assertTrue(
            decision("progress_indication", "running", "running")
                is SessionHideLogic.SessionDecision.Suppress
        )
        assertTrue(
            decision("voice_recorder", "recording", "saved")
                is SessionHideLogic.SessionDecision.ClearAndShow
        )
        assertTrue(
            decision("voice_recorder", "recording", "paused")
                is SessionHideLogic.SessionDecision.Suppress
        )
        assertTrue(
            decision("sports_score", "LIVE", "FT")
                is SessionHideLogic.SessionDecision.ClearAndShow
        )
        assertTrue(
            decision(
                "clock", "stopwatch|false|0|", "stopwatch|true|5000|"
            ) is SessionHideLogic.SessionDecision.ClearAndShow
        )
        assertTrue(
            decision(
                "clock", "stopwatch|false|0|", "stopwatch|false|0|"
            ) is SessionHideLogic.SessionDecision.Suppress
        )
        assertTrue(
            decision("screen_recording", "recording", "paused")
                is SessionHideLogic.SessionDecision.ClearAndShow
        )
        // Generic terminal mutation stays hidden.
        assertTrue(
            decision("gravl", "", "")
                is SessionHideLogic.SessionDecision.Suppress
        )
    }

    @Test fun dismissKindDecision() {
        assertEquals(
            SuppressionKind.FINGERPRINT,
            SessionHideLogic.dismissKind(false, true, false, null)
        )
        assertEquals(
            SuppressionKind.SESSION_HIDE,
            SessionHideLogic.dismissKind(false, false, false, null)
        )
        assertEquals(
            SuppressionKind.SESSION_HIDE,
            SessionHideLogic.dismissKind(true, true, false, null)
        )
        assertEquals(
            SuppressionKind.SESSION_HIDE,
            SessionHideLogic.dismissKind(false, null, true, false)
        )
        assertEquals(
            SuppressionKind.FINGERPRINT,
            SessionHideLogic.dismissKind(false, null, true, true)
        )
    }

    @Test fun expiryAndEviction() {
        val active = record()
        assertFalse(
            SuppressionLogic.isExpired(active, 999_999_999L)
        )
        val removed = record(removedAt = 1000)
        assertTrue(SuppressionLogic.isExpired(removed, 1000 + 1501))
        assertFalse(SuppressionLogic.isExpired(removed, 1000 + 1000))
        // Cap: fingerprint evicted before active session.
        val many = (0 until 205).map { i ->
            record(key = "fp$i", kind = SuppressionKind.FINGERPRINT)
                .copy(dismissedAtWallMs = i.toLong())
        } + record(key = "session")
        val pruned = SuppressionLogic.prune(many, 10_000)
        assertEquals(200, pruned.size)
        assertTrue(pruned.any { it.key == "session" })
    }

    @Test fun codecRoundTripAndMigration() {
        val original = record(stateSig = "stopwatch|true|5000|")
        val decoded = SuppressionCodec.decodeRecord(
            SuppressionCodec.encodeRecord(original)
        )
        assertEquals(original, decoded)
        assertNull(SuppressionCodec.decodeRecord("garbage"))
        // v1 HIDE non-transient -> SESSION_HIDE.
        val v1Line = SuppressionCodec.encodeRecord(
            record(kind = SuppressionKind.FINGERPRINT)
        ).split("|").take(9).joinToString("|")
        val migrated = SuppressionCodec.decodeV1Record(v1Line)
        assertNotNull(migrated)
        assertEquals(SuppressionKind.SESSION_HIDE, migrated!!.kind)
        val v1Transient = SuppressionCodec.encodeRecord(
            record(kind = SuppressionKind.FINGERPRINT)
                .copy(transient = true)
        ).split("|").take(9).joinToString("|")
        assertEquals(
            SuppressionKind.FINGERPRINT,
            SuppressionCodec.decodeV1Record(v1Transient)!!.kind
        )
    }
}

class LiveHideLogicTest {
    private fun liveRecord(
        session: String, state: String = "", aux: Boolean = false,
        boot: Int = 3
    ) = SuppressionRecord(
        key = "live:media", pkg = "", typeKey = "media",
        fingerprint = "", mode = SwipeDismissLogic.DismissMode.HIDE,
        dismissedAtWallMs = 0, postTimeMs = 0, transient = false,
        kind = SuppressionKind.SESSION_HIDE,
        sessionKeyHash = session, stateSig = state, auxFlag = aux,
        bootCount = boot
    )

    @Test fun epochDecision() {
        assertEquals(
            LiveHideLogic.OwnDecision.SHOW,
            LiveHideLogic.epochDecision(null, "s1", 3).decision
        )
        assertEquals(
            LiveHideLogic.OwnDecision.SUPPRESS,
            LiveHideLogic.epochDecision(liveRecord("s1"), "s1", 3).decision
        )
        assertEquals(
            LiveHideLogic.OwnDecision.CLEAR_AND_SHOW,
            LiveHideLogic.epochDecision(liveRecord("s1"), "s2", 3).decision
        )
        assertEquals(
            LiveHideLogic.OwnDecision.CLEAR_AND_SHOW,
            LiveHideLogic.epochDecision(liveRecord("s1"), "s1", 4).decision
        )
    }

    @Test fun mediaPausePlayCycle() {
        // Dismissed while playing; still playing: suppressed.
        assertEquals(
            LiveHideLogic.OwnDecision.SUPPRESS,
            LiveHideLogic.mediaDecision(
                liveRecord("t1", "playing"), "t1", playing = true
            ).decision
        )
        // Pause observed: aux flag update, still suppressed.
        val pause = LiveHideLogic.mediaDecision(
            liveRecord("t1", "playing"), "t1", playing = false
        )
        assertEquals(LiveHideLogic.OwnDecision.SUPPRESS, pause.decision)
        assertTrue(pause.updateAuxFlag)
        // Play after pause: resurrect.
        assertEquals(
            LiveHideLogic.OwnDecision.CLEAR_AND_SHOW,
            LiveHideLogic.mediaDecision(
                liveRecord("t1", "playing", aux = true), "t1",
                playing = true
            ).decision
        )
        // Dismissed paused; next play resurrects.
        assertEquals(
            LiveHideLogic.OwnDecision.CLEAR_AND_SHOW,
            LiveHideLogic.mediaDecision(
                liveRecord("t1", "paused"), "t1", playing = true
            ).decision
        )
        // Track change resurrects.
        assertEquals(
            LiveHideLogic.OwnDecision.CLEAR_AND_SHOW,
            LiveHideLogic.mediaDecision(
                liveRecord("t1", "playing"), "t2", playing = true
            ).decision
        )
        // Buffering counts as playing upstream; seek never reaches
        // here as a state change.
    }
}

/** QA v4.2.4 fixes: terminal direct-dismiss + button honesty. */
class Qa424FixTest {
    @Test fun terminalStates() {
        assertTrue(CardGestureLogic.isTerminalState(
            "progress_indication", 100, false, false, ""))
        assertTrue(CardGestureLogic.isTerminalState(
            "progress_indication", 40, true, false, ""))
        assertFalse(CardGestureLogic.isTerminalState(
            "progress_indication", 40, false, false, ""))
        assertTrue(CardGestureLogic.isTerminalState(
            "voice_recorder", -1, false, true, ""))
        assertFalse(CardGestureLogic.isTerminalState(
            "voice_recorder", -1, false, false, ""))
        assertTrue(CardGestureLogic.isTerminalState(
            "sports_score", -1, false, false, "FT"))
        assertFalse(CardGestureLogic.isTerminalState(
            "sports_score", -1, false, false, "LIVE"))
        assertFalse(CardGestureLogic.isTerminalState(
            "clock", 100, true, true, "FT"))
    }

    @Test fun pauseResumeButtonHonesty() {
        // Paused: only a real Resume action shows the button.
        assertTrue(PauseResumeLogic.visible(true, false, true))
        assertFalse(PauseResumeLogic.visible(true, true, false))
        assertFalse(PauseResumeLogic.visible(true, false, false))
        // Running: only a real Pause action shows the button.
        assertTrue(PauseResumeLogic.visible(false, true, false))
        assertFalse(PauseResumeLogic.visible(false, false, true))
        assertFalse(PauseResumeLogic.visible(false, false, false))
    }
}
