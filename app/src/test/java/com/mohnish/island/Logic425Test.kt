package com.mohnish.island

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v4.2.5 spec tests (FIX425-*). */

class NavParseLogicTest {
    @Test fun distanceTitleInstructionText() {
        val s = NavParseLogic.parse("350 m", "Head west", "2 min · 350 m · 15:53")
        assertEquals("350 m", s.distanceToTurnText)
        assertEquals(350.0, s.distanceToTurnM!!, 0.01)
        assertEquals("Head west", s.instruction)
        assertEquals(NavParseLogic.Maneuver.STRAIGHT, s.maneuver)
        assertEquals("2 min", s.remainingTimeText)
        assertEquals("15:53", s.etaText)
        assertEquals("2 min · 350 m · Arrive 15:53", s.subtitle)
        assertEquals(NavParseLogic.Quality.STRONG, s.quality)
        assertEquals("title", s.distanceField)
        assertEquals("sub", s.etaField)
    }

    @Test fun joinedRoundaboutTitle() {
        val s = NavParseLogic.parse(
            "350 m · At the roundabout, take the 2nd exit", "",
            "6 min · 4.9 km · Arrive 12:12"
        )
        assertEquals("350 m", s.distanceToTurnText)
        assertEquals(
            "At the roundabout, take the 2nd exit", s.instruction
        )
        assertEquals(NavParseLogic.Maneuver.ROUNDABOUT, s.maneuver)
        assertEquals(2, s.roundaboutExit)
        assertEquals(4900.0, s.remainingDistanceM!!, 0.01)
    }

    @Test fun roadOnlyTextUnknownManeuverStrongParse() {
        val s = NavParseLogic.parse("200 m", "towards MG Road")
        assertEquals(NavParseLogic.Maneuver.UNKNOWN, s.maneuver)
        assertEquals(NavParseLogic.Quality.STRONG, s.quality)
        assertEquals("200 m · towards MG Road", s.title)
    }

    @Test fun etaLineInTextNotMistakenForDistance() {
        val s = NavParseLogic.parse(
            "80 m", "6 min · 4.9 km · 12:12", "Turn left onto MG Road"
        )
        assertEquals("80 m", s.distanceToTurnText)
        assertEquals("Turn left onto MG Road", s.instruction)
        assertEquals(NavParseLogic.Maneuver.LEFT, s.maneuver)
        assertEquals("text", s.etaField)
    }

    @Test fun imperialAndDecimalComma() {
        val mi = NavParseLogic.parse("0.2 mi", "Turn right")
        assertEquals(321.8688, mi.distanceToTurnM!!, 0.01)
        assertEquals("0.2 mi", mi.distanceToTurnText)
        val km = NavParseLogic.parse("1,2 km", "Continue straight")
        assertEquals(1200.0, km.distanceToTurnM!!, 0.01)
    }

    @Test fun arrivalAndReroutePhases() {
        val arrived = NavParseLogic.parse("", "You have arrived")
        assertEquals(NavParseLogic.Phase.ARRIVED, arrived.phase)
        assertEquals(NavParseLogic.Maneuver.DESTINATION, arrived.maneuver)
        assertEquals("Arrived", arrived.title)
        val reroute = NavParseLogic.parse("", "Rerouting…")
        assertEquals(NavParseLogic.Phase.REROUTING, reroute.phase)
        assertEquals("Rerouting…", reroute.title)
    }

    @Test fun blankExtrasRawNeverAbsent() {
        val s = NavParseLogic.parse("", "")
        assertEquals(NavParseLogic.Quality.RAW, s.quality)
        assertEquals(NavParseLogic.Maneuver.UNKNOWN, s.maneuver)
    }

    @Test fun wazeSwappedFieldOrder() {
        val s = NavParseLogic.parse("Turn left onto MG Road", "300 m")
        assertEquals("300 m", s.distanceToTurnText)
        assertEquals("Turn left onto MG Road", s.instruction)
        assertEquals(NavParseLogic.Maneuver.LEFT, s.maneuver)
    }

    @Test fun maneuverKeywordOrdering() {
        assertEquals(
            NavParseLogic.Maneuver.U_TURN_LEFT,
            NavParseLogic.inferManeuver("Make a U-turn, then turn left")
        )
        assertEquals(
            NavParseLogic.Maneuver.SLIGHT_RIGHT,
            NavParseLogic.inferManeuver("Slight right turn")
        )
        assertEquals(
            NavParseLogic.Maneuver.KEEP_LEFT,
            NavParseLogic.inferManeuver("Keep left at the fork")
        )
        assertEquals(
            NavParseLogic.Maneuver.LEFT,
            NavParseLogic.inferManeuver("Turn left, then right")
        )
        assertEquals(
            NavParseLogic.Maneuver.EXIT_RIGHT,
            NavParseLogic.inferManeuver("Take the exit on the right")
        )
    }

    @Test fun glyphMappingAndMirror() {
        assertEquals("turn" to true, NavParseLogic.glyphFor(
            NavParseLogic.Maneuver.LEFT))
        assertEquals("turn" to false, NavParseLogic.glyphFor(
            NavParseLogic.Maneuver.RIGHT))
        assertEquals("slight" to true, NavParseLogic.glyphFor(
            NavParseLogic.Maneuver.KEEP_LEFT))
        // Every manoeuvre maps to a family.
        NavParseLogic.Maneuver.entries.forEach {
            assertTrue(NavParseLogic.glyphFor(it).first.isNotBlank())
        }
    }

    @Test fun progressClampAndSubtitleDropping() {
        assertEquals(0.08f, NavParseLogic.progressFraction(0, 100), 0.001f)
        assertEquals(0.98f, NavParseLogic.progressFraction(100, 100), 0.001f)
        assertEquals(-1f, NavParseLogic.progressFraction(0, 0), 0.001f)
        val s = NavParseLogic.parse("350 m", "Head west", "4.9 km")
        // Single-component field is not an ETA line; subtitle drops
        // empty segments without stray separators.
        assertFalse(s.subtitle.contains("··"))
        assertFalse(s.subtitle.startsWith("·"))
    }

    @Test fun candidateTightening() {
        // Maps non-ongoing promo -> generic.
        assertEquals(
            NavParseLogic.Candidate.NONE,
            NavParseLogic.candidate(
                "com.google.android.apps.maps", "promo", false,
                NavParseLogic.Quality.RAW, false, false
            )
        )
        // Maps ongoing RAW -> weak nav card, never dropped.
        assertEquals(
            NavParseLogic.Candidate.WEAK,
            NavParseLogic.candidate(
                "com.google.android.apps.maps", "", true,
                NavParseLogic.Quality.RAW, false, false
            )
        )
        // Generic category=navigation, unknown pkg.
        assertEquals(
            NavParseLogic.Candidate.STRONG,
            NavParseLogic.candidate(
                "com.example.nav", "navigation", true,
                NavParseLogic.Quality.RAW, false, false
            )
        )
    }

    @Test fun dedupeSigDistanceTickDiffers() {
        val a = NavParseLogic.parse("350 m", "Head west")
        val b = NavParseLogic.parse("300 m", "Head west")
        assertEquals(a.dedupeSig("EXIT", "h"), a.dedupeSig("EXIT", "h"))
        assertFalse(a.dedupeSig("EXIT", "h") == b.dedupeSig("EXIT", "h"))
        // State sig ignores distance: hide survives ticks.
        assertEquals(a.stateSig, b.stateSig)
    }

    @Test fun iconSigIsContentNotIdentity() {
        // QA v4.2.5: same pixels from a fresh Bitmap must dedupe;
        // different arrow pixels must not.
        val px = listOf(1, 2, 3, 4)
        assertEquals(
            NavParseLogic.iconSig(96, 96, px),
            NavParseLogic.iconSig(96, 96, px.toList())
        )
        assertFalse(
            NavParseLogic.iconSig(96, 96, px) ==
                NavParseLogic.iconSig(96, 96, listOf(1, 2, 3, 5))
        )
        assertFalse(
            NavParseLogic.iconSig(96, 96, px) ==
                NavParseLogic.iconSig(48, 96, px)
        )
    }
}

class SessionHide425Test {
    private fun record(
        typeKey: String = "navigation",
        postTime: Long = 1_000L,
        dismissedAt: Long = 5_000L,
        removedAt: Long = 0L,
        stateSig: String = "STRAIGHT|GUIDING"
    ) = SuppressionRecord(
        key = "k1", pkg = "com.google.android.apps.maps",
        typeKey = typeKey, fingerprint = "fp",
        mode = SwipeDismissLogic.DismissMode.HIDE,
        dismissedAtWallMs = dismissedAt, postTimeMs = postTime,
        transient = false, removedAtWallMs = removedAt,
        kind = SuppressionKind.SESSION_HIDE,
        channelId = "nav", category = "navigation",
        notifId = 1, tagHash = "", stateSig = stateSig
    )

    private fun identity(typeKey: String = "navigation") =
        SessionHideLogic.SessionIdentity(
            key = "k1", pkg = "com.google.android.apps.maps",
            notifId = 1, tagHash = "", channelId = "nav",
            category = "navigation", typeKey = typeKey
        )

    @Test fun samePostTimeStillSuppresses() {
        val d = SessionHideLogic.sessionDecision(
            listOf(record()), identity(), "fp2",
            postTimeMs = 1_000L, whenMs = 0L,
            showChronometer = false, nowMs = 60_000L,
            stateSig = "STRAIGHT|GUIDING"
        )
        assertTrue(d is SessionHideLogic.SessionDecision.Suppress)
    }

    @Test fun laterPostTimeResurrectsForeverSuppressHole() {
        val d = SessionHideLogic.sessionDecision(
            listOf(record()), identity(), "fp2",
            postTimeMs = 100_000L, whenMs = 0L,
            showChronometer = false, nowMs = 100_500L,
            stateSig = "STRAIGHT|GUIDING"
        )
        assertTrue(d is SessionHideLogic.SessionDecision.ClearAndShow)
        assertEquals(
            "new-instance-posttime",
            (d as SessionHideLogic.SessionDecision.ClearAndShow).reason
        )
    }

    @Test fun crossTypeRecordDoesNotMatch() {
        // Hidden Maps promo (gravl) must not swallow navigation.
        assertNull(
            SessionHideLogic.sessionMatch(
                record(typeKey = "gravl"), identity("navigation")
            )
        )
        assertNull(
            SessionHideLogic.sessionMatch(
                record(typeKey = "navigation"), identity("gravl")
            )
        )
        // Legacy empty typeKey still matches.
        assertTrue(
            SessionHideLogic.sessionMatch(
                record(typeKey = ""), identity("navigation")
            ) != null
        )
    }

    @Test fun maneuverChangeRevealsDistanceTickDoesNot() {
        val reveal = SessionHideLogic.sessionDecision(
            listOf(record()), identity(), "fp2",
            postTimeMs = 1_000L, whenMs = 0L,
            showChronometer = false, nowMs = 6_000L,
            stateSig = "LEFT|GUIDING"
        )
        assertTrue(reveal is SessionHideLogic.SessionDecision.ClearAndShow)
        val tick = SessionHideLogic.sessionDecision(
            listOf(record()), identity(), "fp2",
            postTimeMs = 1_000L, whenMs = 0L,
            showChronometer = false, nowMs = 6_000L,
            stateSig = "STRAIGHT|GUIDING"
        )
        assertTrue(tick is SessionHideLogic.SessionDecision.Suppress)
        // UNKNOWN parse flicker never reveals.
        val flicker = SessionHideLogic.sessionDecision(
            listOf(record()), identity(), "fp2",
            postTimeMs = 1_000L, whenMs = 0L,
            showChronometer = false, nowMs = 6_000L,
            stateSig = "UNKNOWN|GUIDING"
        )
        assertTrue(flicker is SessionHideLogic.SessionDecision.Suppress)
    }
}

class ScreenRec425Test {
    @Test fun startChannelIsControlInitIsNone() {
        assertEquals(
            ScreenRecLogic.Verdict.CONTROL,
            ScreenRecLogic.classify(
                "com.oplus.screenrecorder", "Screen recording is running in the background",
                "", "service", true, false, emptyList(),
                "start_record_channel_id"
            )
        )
        assertEquals(
            ScreenRecLogic.Verdict.NONE,
            ScreenRecLogic.classify(
                "com.oplus.screenrecorder", "", "", "service",
                true, false, emptyList(), "init_record_channel_id"
            )
        )
    }

    @Test fun candidateNet() {
        // Strict gate (2026-12-15): proven package + known
        // start/init channels only. Generic "recording"
        // wording, OEM/SystemUI packages, chronometers and
        // actions no longer make a candidate — that net
        // swallowed the ColorOS voice recorder.
        assertTrue(ScreenRecLogic.isCandidate(
            "com.oplus.screenrecorder", "", "",
            "service", true, false,
            channelId = "start_record_channel_id"))
        assertTrue(ScreenRecLogic.isCandidate(
            "com.oplus.screenrecorder", "", "",
            "service", true, false,
            channelId = "init_record_channel_id"))
        assertFalse(ScreenRecLogic.isCandidate(
            "com.oplus.screenrecorder", "Screen recording", "00:28",
            "service", true, true))
        assertFalse(ScreenRecLogic.isCandidate(
            "com.oplus.screenrecorder", "Screen recording", "",
            "service", true, false, channelId = "record_channel"))
        for (pkg in listOf(
            "com.android.systemui", "android", "com.oplus.something",
            "com.coloros.soundrecorder", "com.oplus.soundrecorder",
            "com.google.android.apps.recorder", "com.whatsapp"
        )) {
            assertFalse(pkg, ScreenRecLogic.isCandidate(
                pkg, "Screen recording", "00:28",
                "service", true, true,
                channelId = "start_record_channel_id"))
        }
        assertFalse(ScreenRecLogic.isCandidate(
            "com.android.systemui", "Screenshot saved", "",
            "", false, false))
    }

    @Test fun widenedMatcherSymbolsAndIcons() {
        assertEquals(
            ScreenRecLogic.RecActionKind.PAUSE,
            ScreenRecLogic.recActionKind("⏸")
        )
        assertEquals(
            ScreenRecLogic.RecActionKind.END,
            ScreenRecLogic.recActionKind("■")
        )
        assertEquals(
            ScreenRecLogic.RecActionKind.PAUSE,
            ScreenRecLogic.recActionKind("", 0, "ic_pause_circle")
        )
        assertEquals(
            ScreenRecLogic.RecActionKind.END,
            ScreenRecLogic.recActionKind("", 0, "btn_stop_square")
        )
        assertEquals(
            ScreenRecLogic.RecActionKind.END,
            ScreenRecLogic.recActionKind("Terminate")
        )
        // "Send" must not classify END via "end" substring.
        assertEquals(
            ScreenRecLogic.RecActionKind.OTHER,
            ScreenRecLogic.recActionKind("Send")
        )
    }

    @Test fun classifyActionsPositionFallback() {
        assertEquals(
            listOf(
                ScreenRecLogic.RecActionKind.PAUSE,
                ScreenRecLogic.RecActionKind.END
            ),
            ScreenRecLogic.classifyActions(listOf("", ""))
        )
        assertEquals(
            listOf(
                ScreenRecLogic.RecActionKind.RESUME,
                ScreenRecLogic.RecActionKind.END
            ),
            ScreenRecLogic.classifyActions(
                listOf("", ""), paused = true
            )
        )
        // Single OTHER stays honest, never guessed.
        assertEquals(
            listOf(ScreenRecLogic.RecActionKind.OTHER),
            ScreenRecLogic.classifyActions(listOf(""))
        )
        // Play alone (not paused, no END) is ambiguous.
        assertEquals(
            listOf(ScreenRecLogic.RecActionKind.OTHER),
            ScreenRecLogic.classifyActions(listOf("Play"))
        )
        assertEquals(
            listOf(
                ScreenRecLogic.RecActionKind.RESUME,
                ScreenRecLogic.RecActionKind.END
            ),
            ScreenRecLogic.classifyActions(listOf("Play", "Stop"))
        )
    }

    @Test fun elapsedAnchorFreezeResume() {
        // Replay mid-recording: postTime 60s ago.
        val anchor = RecElapsedLogic.anchorFromPost(
            postTimeMs = 100_000L, wallNowMs = 160_000L,
            elapsedNowMs = 500_000L
        )
        assertEquals(440_000L, anchor)
        assertEquals(60_000L, 500_000L - anchor)
        val frozen = RecElapsedLogic.freeze(65_000L)
        val resumed = RecElapsedLogic.resumeAnchor(frozen, 600_000L)
        assertEquals(65_000L, 600_000L - resumed)
        assertTrue(RecElapsedLogic.timerFrozen("01:05", 0L, "01:05", 3_500L))
        assertFalse(RecElapsedLogic.timerFrozen("01:05", 0L, "01:06", 3_500L))
    }

    @Test fun tileDiscoveryParsing() {
        assertEquals(
            "com.oplus.screenrecorder/.tile.RecordTile",
            TileDiscoveryLogic.fromQsTiles(
                "wifi,custom(com.oplus.screenrecorder/.tile.RecordTile),bt"
            )
        )
        assertNull(TileDiscoveryLogic.fromQsTiles("wifi,bt"))
        val dump = "com.oplus.screenrecorder/.RecordTileService filter"
        assertEquals(
            listOf("com.oplus.screenrecorder/.RecordTileService"),
            TileDiscoveryLogic.tileServicesFromDumpsys(dump)
        )
    }
}

class ToolbarNodeLogicTest {
    private fun node(
        text: String = "", desc: String = "", viewId: String = "",
        clickable: Boolean = true, left: Int = 0, top: Int = 0
    ) = ToolbarNodeLogic.NodeInput(
        text = text, desc = desc, viewId = viewId,
        clickable = clickable, left = left, top = top,
        right = left + 48, bottom = top + 48
    )

    @Test fun classifyByDescAndViewId() {
        val c = ToolbarNodeLogic.classify(listOf(
            node(desc = "Pause recording", left = 0),
            node(viewId = "com.oplus.screenrecorder:id/btn_stop", left = 60),
            node(text = "01:23", clickable = false, left = 120)
        ))
        assertEquals(0, c.verbs[ToolbarNodeLogic.Verb.PAUSE]?.first)
        assertEquals(
            ToolbarNodeLogic.KindBy.DESC,
            c.verbs[ToolbarNodeLogic.Verb.PAUSE]?.second
        )
        assertEquals(1, c.verbs[ToolbarNodeLogic.Verb.END]?.first)
        assertEquals("01:23", c.timerToken)
        assertEquals(false, c.paused)
    }

    @Test fun resumePresentMeansPaused() {
        val c = ToolbarNodeLogic.classify(listOf(
            node(desc = "Resume"), node(desc = "Stop")
        ))
        assertEquals(true, c.paused)
    }

    @Test fun unclassifiedNeverPositionGuessed() {
        // v4.2.6: position fallback removed (FIX426-C) — guessing
        // broke End on the phone. Unclassified stays unclassified.
        val c = ToolbarNodeLogic.classify(listOf(
            node(left = 60), node(left = 0)
        ))
        assertTrue(c.verbs.isEmpty())
        assertNull(c.paused)
    }

    @Test fun threeUnclassifiedNeverGuessed() {
        val c = ToolbarNodeLogic.classify(listOf(
            node(left = 0), node(left = 60), node(left = 120)
        ))
        assertTrue(c.verbs.isEmpty())
        assertNull(c.paused)
    }

    @Test fun timerNodeNeverButton() {
        val c = ToolbarNodeLogic.classify(listOf(
            node(text = "00:42"), node(desc = "Stop", left = 60)
        ))
        assertEquals("00:42", c.timerToken)
        assertEquals(1, c.clickableCount)
        assertEquals(1, c.verbs[ToolbarNodeLogic.Verb.END]?.first)
    }
}

class MessageCall425Test {
    @Test fun callDetectionBeyondCategory() {
        // ODialer outgoing: no category, dialer pkg + End action.
        assertTrue(MessageCallLogic.isCall(
            "com.oplus.dialer", "", "Sam", "Dialling",
            listOf(ActionMatch.Kind.EXIT)
        ))
        assertTrue(MessageCallLogic.isCall(
            "com.whatsapp", "", "Sam", "Incoming voice call",
            listOf(ActionMatch.Kind.ANSWER, ActionMatch.Kind.DECLINE)
        ))
        assertTrue(MessageCallLogic.isCall(
            "com.example", "call", "Sam", "", emptyList()
        ))
        // WhatsApp message mentioning calling, no call actions.
        assertFalse(MessageCallLogic.isCall(
            "com.whatsapp", "msg", "Sam", "I was calling you yesterday",
            listOf(ActionMatch.Kind.READ)
        ))
        assertFalse(MessageCallLogic.isCall(
            "com.example.app", "", "Sam", "Incoming call",
            listOf(ActionMatch.Kind.ANSWER)
        ))
    }

    @Test fun callStateClassify() {
        assertEquals(
            MessageCallLogic.CallState.INCOMING,
            MessageCallLogic.callState(
                "Sam", "", listOf(ActionMatch.Kind.ANSWER)
            )
        )
        assertEquals(
            MessageCallLogic.CallState.OUTGOING,
            MessageCallLogic.callState("Sam", "Dialling", emptyList())
        )
        assertEquals(
            MessageCallLogic.CallState.ONGOING,
            MessageCallLogic.callState(
                "Sam", "04:27", listOf(ActionMatch.Kind.HANGUP)
            )
        )
        assertEquals(
            MessageCallLogic.CallState.SCREENING,
            MessageCallLogic.callState(
                "Sam", "Screening an incoming call", emptyList()
            )
        )
    }

    @Test fun actionMatchCallKinds() {
        assertEquals(
            ActionMatch.Kind.HANGUP, ActionMatch.classify("Hang up")
        )
        assertEquals(
            ActionMatch.Kind.DECLINE, ActionMatch.classify("Decline")
        )
        assertEquals(
            ActionMatch.Kind.VIDEO, ActionMatch.classify("Video")
        )
        assertEquals(
            ActionMatch.Kind.MUTE, ActionMatch.classify("Mute")
        )
        assertEquals(
            ActionMatch.Kind.SPEAKER, ActionMatch.classify("Speaker")
        )
        assertEquals(
            ActionMatch.Kind.READ, ActionMatch.classify("Mark as read")
        )
        assertEquals(
            ActionMatch.Kind.MUTE, ActionMatch.classify("", 6)
        )
    }

    @Test fun durationAnchorNeverResets() {
        val first = MessageCallLogic.durationAnchor(
            null, "", MessageCallLogic.CallState.ONGOING,
            showChronometer = true, whenMs = 100_000L,
            postTimeMs = 100_000L, textOffsetMs = null,
            wallNowMs = 160_000L, elapsedNowMs = 500_000L
        )
        assertEquals(440_000L, first)
        val repost = MessageCallLogic.durationAnchor(
            first, "ongoing", MessageCallLogic.CallState.ONGOING,
            showChronometer = false, whenMs = 0L,
            postTimeMs = 200_000L, textOffsetMs = null,
            wallNowMs = 220_000L, elapsedNowMs = 560_000L
        )
        assertEquals(first, repost)
        // Answer transition re-anchors to now.
        val answered = MessageCallLogic.durationAnchor(
            first, "incoming", MessageCallLogic.CallState.ONGOING,
            showChronometer = false, whenMs = 0L,
            postTimeMs = 0L, textOffsetMs = null,
            wallNowMs = 220_000L, elapsedNowMs = 560_000L
        )
        assertEquals(560_000L, answered)
    }

    @Test fun dynamicHeights() {
        assertEquals(80, MessageCallLogic.heightDp(
            true, false, "", 1, true, true))
        assertEquals(93, MessageCallLogic.heightDp(
            false, false, "", 1, false, false))
        assertEquals(145, MessageCallLogic.heightDp(
            false, false, "", 1, true, false))
        assertEquals(235, MessageCallLogic.heightDp(
            false, false, "", 3, true, true))
        assertEquals(140, MessageCallLogic.heightDp(
            false, true, "incoming", 1, true, false))
        assertEquals(164, MessageCallLogic.heightDp(
            false, true, "ongoing", 1, true, false))
        assertEquals(140, MessageCallLogic.heightDp(
            false, true, "outgoing", 1, true, false))
    }

    @Test fun timeLabelAndPillLabel() {
        val now = 1_000_000_000L
        assertEquals("now", MessageCallLogic.timeLabel(now - 30_000, now))
        assertEquals("2 min", MessageCallLogic.timeLabel(now - 130_000, now))
        assertEquals("1 h", MessageCallLogic.timeLabel(now - 3_700_000, now))
        assertEquals(
            "Sam" to false, MessageCallLogic.pillLabel("Sam Beckman", 1)
        )
        assertEquals(
            "3" to true, MessageCallLogic.pillLabel("Family", 3)
        )
        assertEquals("SB", MessageCallLogic.initials("Sam Beckman"))
        assertEquals("F", MessageCallLogic.initials("Family"))
    }
}
