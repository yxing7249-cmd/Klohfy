package com.mohnish.island

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v4.2.6 FIX426 pure-logic tests (all five issues + avatar). */
class ReplyLayout426Test {
    private fun plan(
        lines: Int, actions: Int, reply: Boolean
    ) = ReplyLayoutLogic.plan(false, false, "", lines, actions, reply)

    @Test fun heightTableExact() {
        // v4.2.23: base 50; bubble 6+16+18L (max 2 default);
        // icon actions 56; reply 52; min 84.
        // v4.2.25 clean default: no action row until long-press
        // reveal (+14 hint dots when bubble + actions present).
        assertEquals(84, plan(0, 0, false).heightDp)
        assertEquals(84, plan(0, 1, false).heightDp)
        assertEquals(120, plan(0, 0, true).heightDp)
        assertEquals(120, plan(0, 1, true).heightDp)
        assertEquals(93, plan(1, 0, false).heightDp)
        assertEquals(107, plan(1, 1, false).heightDp)
        assertEquals(145, plan(1, 0, true).heightDp)
        assertEquals(145, plan(1, 1, true).heightDp)
        assertEquals(112, plan(2, 0, false).heightDp)
        assertEquals(126, plan(2, 1, false).heightDp)
        assertEquals(164, plan(2, 0, true).heightDp)
        assertEquals(164, plan(2, 1, true).heightDp)
        assertEquals(112, plan(3, 0, false).heightDp)
        assertEquals(126, plan(3, 1, false).heightDp)
        assertEquals(164, plan(3, 0, true).heightDp)
        // Bubble caps at 2 lines (never clip the bar).
        assertEquals(164, plan(4, 2, true).heightDp)
        assertEquals(2, plan(4, 2, true).bubbleMaxLines)
        assertEquals(1, plan(4, 2, true).bubbleEntryMaxLines)
        assertEquals(80, ReplyLayoutLogic.plan(
            true, false, "", 3, 2, true).heightDp)
        assertEquals(164, ReplyLayoutLogic.plan(
            false, true, "ongoing", 0, 0, false).heightDp)
        assertEquals(140, ReplyLayoutLogic.plan(
            false, true, "outgoing", 0, 0, false).heightDp)
    }

    @Test fun bubbleVisualLinesEstimate() {
        assertEquals(0, ReplyLayoutLogic.bubbleVisualLines(
            emptyList(), ""))
        assertEquals(1, ReplyLayoutLogic.bubbleVisualLines(
            emptyList(), "hello"))
        assertEquals(3, ReplyLayoutLogic.bubbleVisualLines(
            emptyList(), "x".repeat(200)))
        assertEquals(2, ReplyLayoutLogic.bubbleVisualLines(
            listOf("a: hi", "b: hello"), ""))
        assertEquals(4, ReplyLayoutLogic.bubbleVisualLines(
            listOf("x".repeat(100), "y".repeat(100)), ""))
    }

    private fun input(
        index: Int, kind: ActionMatch.Kind,
        remote: Boolean = false, labelBlank: Boolean = false,
        freeForm: Boolean = true, choices: Int = 0
    ) = ReplyLayoutLogic.ActionInput(
        index, kind, remote, true, labelBlank, freeForm, choices
    )

    @Test fun selectionReplyAndCaps() {
        val sel = ReplyLayoutLogic.select(
            listOf(
                input(0, ActionMatch.Kind.READ),
                input(1, ActionMatch.Kind.MUTE),
                input(2, ActionMatch.Kind.ARCHIVE),
                input(3, ActionMatch.Kind.REPLY, remote = true)
            ), isCall = false
        )
        assertEquals(3, sel.replyIndex)
        assertEquals(listOf(0, 1), sel.secondaryIndices) // cap 2
        assertEquals(1, sel.overflowCount)
        // No reply: cap 3, priority order.
        val noReply = ReplyLayoutLogic.select(
            listOf(
                input(0, ActionMatch.Kind.OTHER),
                input(1, ActionMatch.Kind.DELETE),
                input(2, ActionMatch.Kind.READ),
                input(3, ActionMatch.Kind.MUTE)
            ), isCall = false
        )
        assertEquals(null, noReply.replyIndex)
        assertEquals(listOf(2, 3, 1), noReply.secondaryIndices)
    }

    @Test fun selectionNeverFakeReply() {
        // Reply label without RemoteInput renders as pill.
        val sel = ReplyLayoutLogic.select(
            listOf(input(0, ActionMatch.Kind.REPLY)), isCall = false
        )
        assertEquals(null, sel.replyIndex)
        assertEquals(listOf(0), sel.secondaryIndices)
        // Choice-only remote: choice mode, no typing field.
        val choice = ReplyLayoutLogic.select(
            listOf(input(
                0, ActionMatch.Kind.REPLY, remote = true,
                freeForm = false, choices = 3
            )), isCall = false
        )
        assertTrue(choice.choiceMode)
        // No free-form, no choices: no bar, pill fallback.
        val dead = ReplyLayoutLogic.select(
            listOf(input(
                0, ActionMatch.Kind.REPLY, remote = true,
                freeForm = false, choices = 0
            )), isCall = false
        )
        assertEquals(null, dead.replyIndex)
        assertEquals(listOf(0), dead.secondaryIndices)
        // Second remote swallowed, counted.
        val two = ReplyLayoutLogic.select(
            listOf(
                input(0, ActionMatch.Kind.REPLY, remote = true),
                input(1, ActionMatch.Kind.OTHER, remote = true)
            ), isCall = false
        )
        assertEquals(1, two.swallowedRemoteCount)
        assertTrue(two.secondaryIndices.isEmpty())
    }
}

class Freshness426Test {
    private val now = 100_000_000L

    @Test fun eventTimeSelection() {
        assertEquals(now - 1000, FreshnessLogic.eventTime(
            now - 1000, now - 5000, now, now).ms)
        // Future latest falls through to when.
        assertEquals(now - 5000, FreshnessLogic.eventTime(
            now + 3_600_000, now - 5000, now, now).ms)
        assertTrue(FreshnessLogic.eventTime(
            now + 3_600_000, now + 3_600_000, now + 3_600_000,
            now).future)
        assertEquals(now, FreshnessLogic.eventTime(0, 0, now, now).ms)
    }

    @Test fun creationGateTable() {
        fun decide(
            ageMs: Long, source: FreshnessLogic.Source =
                FreshnessLogic.Source.POSTED,
            seen: Boolean = false,
            novelty: NoveltyLogic.Novelty =
                NoveltyLogic.Novelty.UNKNOWN,
            exempt: Boolean = false, future: Boolean = false,
            proc: Long = now - 3_600_000,
            connect: Long = now
        ) = FreshnessLogic.creationDecision(
            exempt, FreshnessLogic.EventTime(now - ageMs, future),
            now, proc, connect, source, seen, novelty
        )
        assertTrue(decide(5_000).create)
        assertEquals("stale_event", decide(3_600_000).reason)
        assertEquals("future", decide(-3_600_000, future = true).reason)
        assertEquals("seen_same", decide(
            5_000, seen = true, novelty = NoveltyLogic.Novelty.SAME
        ).reason)
        assertEquals("seen_same", decide(
            5_000, seen = true,
            novelty = NoveltyLogic.Novelty.RECOUNT_ONLY
        ).reason)
        // Arrived before process start: missed, not paraded.
        assertEquals("pre_watermark", decide(
            60_000, proc = now - 30_000).reason)
        // Rescan old.
        assertEquals("rescan_old", decide(
            120_000, source = FreshnessLogic.Source.RESCAN,
            connect = now + 120_000).reason)
        // Disconnect race: fresh on rescan creates.
        assertTrue(decide(
            30_000, source = FreshnessLogic.Source.RESCAN).create)
        assertTrue(decide(3_600_000, exempt = true).create)
        // Genuinely new but backlog-delivered hours late: suppressed.
        assertFalse(decide(
            3_600_000, seen = true,
            novelty = NoveltyLogic.Novelty.NEW_MESSAGE).create)
    }

    @Test fun noveltyProof() {
        assertEquals(NoveltyLogic.Novelty.NEW_MESSAGE,
            NoveltyLogic.novelty(1000, 3, 5000, 4, true))
        assertEquals(NoveltyLogic.Novelty.SAME,
            NoveltyLogic.novelty(5000, 3, 5000, 3, true))
        assertEquals(NoveltyLogic.Novelty.RECOUNT_ONLY,
            NoveltyLogic.novelty(0, 5, 0, 3, true))
        assertEquals(NoveltyLogic.Novelty.NEW_MESSAGE,
            NoveltyLogic.novelty(0, 3, 0, 4, true))
        assertEquals(NoveltyLogic.Novelty.UNKNOWN,
            NoveltyLogic.novelty(0, 3, 0, 3, true))
        assertEquals(NoveltyLogic.Novelty.SAME,
            NoveltyLogic.novelty(0, 3, 0, 3, false))
    }

    @Test fun stableFingerprintIgnoresVolatile() {
        val a = NotificationFingerprint.stableGeneric(
            "com.whatsapp", "Family (7 messages)", "hello there",
            "Bhaiya", 12345L
        )
        val b = NotificationFingerprint.stableGeneric(
            "com.whatsapp", "Family (9 messages)", "hello there",
            "Bhaiya", 12345L
        )
        assertEquals(a, b) // count suffix churn: same fingerprint
        val c = NotificationFingerprint.stableGeneric(
            "com.whatsapp", "Family", "new message", "Bhaiya", 99999L
        )
        assertTrue(a != c)
        assertEquals("Family",
            NotificationFingerprint.titleCore("Family · 7 new"))
    }

    @Test fun seenRegistryPruneAndCodec() {
        val records = (0 until 600).map {
            SeenRecord("id$it", "fp$it", it.toLong(), 1,
                now, now - (600 - it) * 1000L, "shown")
        }
        val pruned = SeenLogic.prune(records, now)
        assertEquals(500, pruned.size)
        val roundTrip = SeenLogic.decodeAll(SeenLogic.encodeAll(pruned))
        assertEquals(pruned, roundTrip)
        val old = SeenRecord("old", "fp", 0, 0,
            now - SeenLogic.TTL_MS - 1, now - SeenLogic.TTL_MS - 1, "x")
        assertTrue(SeenLogic.prune(listOf(old), now).isEmpty())
    }

    @Test fun ageBuckets() {
        assertEquals("lt10s", FreshnessLogic.ageBucket(now - 5_000, now))
        assertEquals("1-6h", FreshnessLogic.ageBucket(now - 7_200_000, now))
        assertEquals("gt6h", FreshnessLogic.ageBucket(now - 90_000_000, now))
        assertEquals("none", FreshnessLogic.ageBucket(0, now))
    }
}

class Avatar426Test {
    @Test fun appLogoBeatsInitial() {
        assertEquals(AvatarLogic.Source.PHOTO,
            AvatarLogic.choose(true, true, true))
        assertEquals(AvatarLogic.Source.APP_LOGO,
            AvatarLogic.choose(false, true, true))
        assertEquals(AvatarLogic.Source.INITIAL,
            AvatarLogic.choose(false, false, true))
        assertEquals(AvatarLogic.Source.NONE,
            AvatarLogic.choose(false, false, false))
    }
}

class CallControl426Test {
    @Test fun classifyHoldUnmuteIcon() {
        assertEquals(ActionMatch.Kind.HOLD, ActionMatch.classify("Hold"))
        assertEquals(ActionMatch.Kind.HOLD,
            ActionMatch.classify("Resume call"))
        assertEquals(ActionMatch.Kind.RESUME,
            ActionMatch.classify("Resume"))
        assertEquals(ActionMatch.Kind.UNMUTE,
            ActionMatch.classify("Unmute"))
        assertEquals(ActionMatch.Kind.UNMUTE,
            ActionMatch.classify("", 7))
        assertEquals(ActionMatch.Kind.MUTE,
            ActionMatch.classify("", 0, "ic_mic_off"))
        assertEquals(ActionMatch.Kind.SPEAKER,
            ActionMatch.classify("", 0, "ic_speaker"))
        assertEquals(ActionMatch.Kind.HANGUP,
            ActionMatch.classify("Hang up"))
    }

    @Test fun declineGuardAndSpeakerOff() {
        assertTrue(CallControlLogic.declineViaTelecomAllowed(
            "incoming", hasActiveCallCard = false))
        assertFalse(CallControlLogic.declineViaTelecomAllowed(
            "incoming", hasActiveCallCard = true))
        assertEquals(CallControlLogic.SpeakerOff.CLEAR_ONLY,
            CallControlLogic.speakerOff(btOrWiredAvailable = true))
        assertEquals(CallControlLogic.SpeakerOff.EARPIECE_ALLOWED,
            CallControlLogic.speakerOff(btOrWiredAvailable = false))
    }

    @Test fun holdGating() {
        assertTrue(CallControlLogic.holdVisible(
            CallControlLogic.PkgClass.PSTN, "ongoing",
            companionCapHold = true, hasNotifHold = false))
        assertFalse(CallControlLogic.holdVisible(
            CallControlLogic.PkgClass.VOIP, "ongoing",
            companionCapHold = true, hasNotifHold = true))
        assertFalse(CallControlLogic.holdVisible(
            CallControlLogic.PkgClass.PSTN, "ongoing",
            companionCapHold = false, hasNotifHold = false))
        assertFalse(CallControlLogic.holdVisible(
            CallControlLogic.PkgClass.PSTN, "outgoing",
            companionCapHold = true, hasNotifHold = false))
    }

    @Test fun routeChains() {
        // PSTN ongoing speaker: companion only (A lied, v4.2.8).
        assertEquals(listOf("C"), CallControlLogic.routes(
            CallControlLogic.Control.SPEAKER,
            CallControlLogic.PkgClass.PSTN, "ongoing",
            hasNotifAction = false, companionBound = true,
            companionCapHold = false, answerPermGranted = false,
            shizukuReady = false, audioModeInCall = true))
        // WhatsApp mute: notif -> audio, never companion/telecom.
        assertEquals(listOf("N", "A"), CallControlLogic.routes(
            CallControlLogic.Control.MUTE,
            CallControlLogic.PkgClass.VOIP, "ongoing",
            hasNotifAction = true, companionBound = true,
            companionCapHold = false, answerPermGranted = true,
            shizukuReady = true, audioModeInCall = true))
        // Incoming answer with no notif action still has routes.
        assertEquals(listOf("C", "T"), CallControlLogic.routes(
            CallControlLogic.Control.ANSWER,
            CallControlLogic.PkgClass.PSTN, "incoming",
            hasNotifAction = false, companionBound = true,
            companionCapHold = false, answerPermGranted = true,
            shizukuReady = false, audioModeInCall = false))
        // Ringing: no speaker/mute circles.
        assertTrue(CallControlLogic.routes(
            CallControlLogic.Control.SPEAKER,
            CallControlLogic.PkgClass.PSTN, "incoming",
            hasNotifAction = false, companionBound = true,
            companionCapHold = false, answerPermGranted = true,
            shizukuReady = true, audioModeInCall = false).isEmpty())
    }

    @Test fun matchAmbiguity() {
        assertFalse(CallControlLogic.matchAmbiguous(
            listOf("ACTIVE"), listOf("ongoing")))
        assertTrue(CallControlLogic.matchAmbiguous(
            listOf("ACTIVE", "ACTIVE"), listOf("ongoing", "ongoing")))
        assertFalse(CallControlLogic.matchAmbiguous(
            listOf("RINGING", "ACTIVE"), listOf("incoming", "ongoing")))
    }
}

class Recording426Test {
    @Test fun wallClockTokenNeverPauses() {
        // Owner case: SystemUI clock token 18:00, displayed 5s.
        var state = RecStateLogic.State()
        var displayed = 5_000L
        for (i in 0 until 6) {
            state = RecStateLogic.onPoll(
                state,
                RecStateLogic.Signal(
                    timerTokenSec = 18 * 3600L,
                    timerFromRecorder = false // SystemUI: never drives
                ),
                displayed, i * 2_000L
            )
            displayed += 2_000L
            assertFalse(state.pausedConfirmed)
        }
        assertTrue(displayed < 60_000L) // never 1,080,000
    }

    @Test fun recorderTimerMustProveBeforeFreeze() {
        var state = RecStateLogic.State()
        // Advancing plausibly 1s/s across polls.
        var token = 10L
        var at = 0L
        repeat(5) {
            state = RecStateLogic.onPoll(
                state,
                RecStateLogic.Signal(
                    timerTokenSec = token, timerFromRecorder = true
                ),
                token * 1000, at
            )
            token++; at += 1000
        }
        assertTrue(state.timerProven)
        assertFalse(state.pausedConfirmed)
        // Frozen >=3s across >=3 polls -> confirmed paused.
        val frozenToken = token - 1
        repeat(4) {
            state = RecStateLogic.onPoll(
                state,
                RecStateLogic.Signal(
                    timerTokenSec = frozenToken,
                    timerFromRecorder = true
                ),
                frozenToken * 1000, at
            )
            at += 1000
        }
        assertTrue(state.pausedConfirmed)
        assertEquals("timer", state.pausedBy)
        // +1 alone may be the pre-freeze tick: still paused
        // (fix 2). Advancing to +2 proves external resume.
        state = RecStateLogic.onPoll(
            state,
            RecStateLogic.Signal(
                timerTokenSec = frozenToken + 1,
                timerFromRecorder = true
            ),
            frozenToken * 1000, at
        )
        assertTrue(state.pausedConfirmed)
        state = RecStateLogic.onPoll(
            state,
            RecStateLogic.Signal(
                timerTokenSec = frozenToken + 2,
                timerFromRecorder = true
            ),
            frozenToken * 1000, at + 1000
        )
        assertFalse(state.pausedConfirmed)
    }

    @Test fun implausibleRecorderTokenRejected() {
        var state = RecStateLogic.State()
        repeat(6) { i ->
            state = RecStateLogic.onPoll(
                state,
                RecStateLogic.Signal(
                    timerTokenSec = 18 * 3600L,
                    timerFromRecorder = true
                ),
                5_000L + i * 1000L, i * 1000L
            )
        }
        assertFalse(state.timerProven)
        assertFalse(state.pausedConfirmed)
    }

    @Test fun pausedOnlyOnConfirmedSignal() {
        var state = RecStateLogic.State()
        state = RecStateLogic.onPoll(
            state, RecStateLogic.Signal(), 5_000, 0)
        assertFalse(state.pausedConfirmed)
        state = RecStateLogic.onPoll(
            state,
            RecStateLogic.Signal(
                recorderVerb = ToolbarNodeLogic.Verb.RESUME
            ),
            6_000, 1000
        )
        // v4.2.8: toggle verb never drives state.
        assertFalse(state.pausedConfirmed)
        state = RecStateLogic.onPoll(
            state,
            RecStateLogic.Signal(
                recorderVerb = ToolbarNodeLogic.Verb.PAUSE
            ),
            6_000, 2000
        )
        assertFalse(state.pausedConfirmed)
    }

    @Test fun monotonicHighWaterAndResume() {
        assertEquals(65_000L, RecStateLogic.monotonic(65_000, 10_000))
        val frozen = RecElapsedLogic.freeze(65_000)
        val anchor = RecElapsedLogic.resumeAnchor(frozen, 600_000)
        assertEquals(65_000L, 600_000L - anchor)
    }

    @Test fun tileDiscoveryExactOnly() {
        val dump = "com.oplus.screenrecorder/.MainActivity " +
            "com.oplus.screenrecorder/.ScreenRecordService " +
            "com.oplus.screenrecorder/.RecordTileService"
        assertEquals(
            listOf("com.oplus.screenrecorder/.RecordTileService"),
            TileDiscoveryLogic.tileServicesFromDumpsys(dump)
        )
    }

    @Test fun revealGateTimeout() {
        assertTrue(RecordingRevealGate.isActive(1000, 5000))
        assertFalse(RecordingRevealGate.isActive(1000, 11_001))
        assertFalse(RecordingRevealGate.isActive(0, 5000))
    }

    @Test fun noButtonsRendered() {
        assertEquals(listOf("pauseResume", "end"),
            RecDiagLogic.recordingButtons())
    }

    @Test fun diagShapeNoRawText() {
        assertEquals("timer", RecDiagLogic.textShape("18:00"))
        assertEquals("alpha", RecDiagLogic.textShape("Pause"))
        assertEquals("empty", RecDiagLogic.textShape(""))
        val chunks = RecDiagLogic.chunk(
            (0 until 200).map { "node$it:shape" }, 500)
        assertTrue(chunks.all { it.length <= 500 })
    }

    @Test fun mergedVerbProvenance() {
        val c = ToolbarNodeLogic.classify(listOf(
            ToolbarNodeLogic.NodeInput(
                clickable = true, mergedDesc = "Pause recording",
                pkg = "com.oplus.screenrecorder"
            ),
            ToolbarNodeLogic.NodeInput(
                clickable = true, mergedViewId = "id/btn_stop",
                pkg = "com.oplus.screenrecorder"
            )
        ))
        assertEquals(ToolbarNodeLogic.KindBy.MERGED_DESC,
            c.verbs[ToolbarNodeLogic.Verb.PAUSE]?.second)
        assertEquals(ToolbarNodeLogic.KindBy.MERGED_VIEW_ID,
            c.verbs[ToolbarNodeLogic.Verb.END]?.second)
    }
}

class NotchPill426Test {
    private fun layoutFor(
        hole: PillCutoutLogic.RectDp?,
        shift: Float = 0f, width: Float = 136f, top: Float = 0f
    ): PillCutoutLogic.Layout = PillCutoutLogic.layout(
        pillWidthDp = width, pillHeightDp = 41f,
        pillLeftScreenDp = 180f - width / 2f,
        pillTopScreenDp = top,
        cutoutsScreenDp = listOfNotNull(hole),
        requestedShiftDp = shift
    )

    @Test fun torchGlyphLeftOfCamera() {
        val layout = layoutFor(PillCutoutLogic.RectDp(170f, 0f, 190f, 20f))
        val intervals = PillCutoutLogic.intervalsFor("glyph", layout)
        // Glyph interval [17.5,38.5], centre 28 — never pill centre.
        assertEquals(17.5f, intervals[0].left, 0.01f)
        assertEquals(38.5f, intervals[0].right, 0.01f)
        for (variant in listOf("glyph", "avatar", "mark", "badge", "text")) {
            for (rect in PillCutoutLogic.intervalsFor(variant, layout)) {
                assertFalse(
                    "$variant $rect intersects forbidden",
                    layout.forbiddenLocal.any { it.intersects(rect) }
                )
                assertFalse(rect.left < 68f && rect.right > 68f &&
                    variant != "text")
            }
        }
    }

    @Test fun rightTextCap() {
        // r=10 centred hole: forbidden [54,82], cap 40.
        assertEquals(40f, layoutFor(
            PillCutoutLogic.RectDp(170f, 0f, 190f, 20f)
        ).rightTextMaxWidthDp, 0.01f)
        // r=20 wide notch: cap 30.
        assertEquals(30f, layoutFor(
            PillCutoutLogic.RectDp(160f, 0f, 200f, 20f)
        ).rightTextMaxWidthDp, 0.01f)
        // Confirmed none: full slot.
        assertEquals(56f, layoutFor(null).rightTextMaxWidthDp, 0.01f)
        // Synthetic r=12: cap 38.
        assertEquals(38f, layoutFor(
            PillCutoutLogic.syntheticRect(360f, 24f)
        ).rightTextMaxWidthDp, 0.01f)
    }

    @Test fun calibrationClamp() {
        val hole = PillCutoutLogic.RectDp(170f, 0f, 190f, 20f)
        val shifted = layoutFor(hole, shift = 60f)
        assertTrue(shifted.clamped)
        assertTrue(shifted.effectiveShiftDp <= 12.01f)
        // Vertical escape: pill below hole, no clamp.
        val below = layoutFor(hole, shift = 60f, top = 60f)
        assertFalse(below.clamped)
        assertTrue(below.forbiddenLocal.isEmpty())
        // Left punch-hole does not forbid centre pill content.
        val leftHole = layoutFor(
            PillCutoutLogic.RectDp(24f, 0f, 44f, 20f))
        assertTrue(leftHole.forbiddenLocal.isEmpty())
    }

    @Test fun timeFontSteps() {
        assertEquals(14f, PillCutoutLogic.timeFontSp(56f, 5), 0.01f)
        assertTrue(PillCutoutLogic.timeFontSp(40f, 7) < 14f)
        // v4.2.21: MM:SS and HH:MM:SS always fit the slot width.
        for (cap in listOf(56f, 48f, 40f)) {
            for (chars in listOf(5, 8)) {
                val sp = PillCutoutLogic.timeFontSp(cap, chars)
                assertTrue(chars * sp * 0.62f <= cap)
            }
        }
        assertFalse(PillCutoutLogic.contentVisibleAtWidth(60f))
        assertTrue(PillCutoutLogic.contentVisibleAtWidth(136f))
    }

    @Test fun everyVariantClearsCentreHole() {
        val layout = layoutFor(PillCutoutLogic.RectDp(170f, 0f, 190f, 20f))
        for (width in listOf(120f, 136f, 152f)) {
            val l = layoutFor(
                PillCutoutLogic.RectDp(170f, 0f, 190f, 20f),
                width = width
            )
            for (variant in listOf(
                "glyph", "avatar", "art", "ring", "mark", "badge", "text"
            )) {
                for (rect in PillCutoutLogic.intervalsFor(
                    variant, l, width
                )) {
                    assertFalse(
                        "w=$width $variant $rect under hole",
                        l.forbiddenLocal.any { it.intersects(rect) }
                    )
                }
            }
        }
        @Suppress("UNUSED_EXPRESSION") layout
    }
}

/** Independent QA v4.2.6 defects (not implementer tests). */
class Qa426FixTest {
    @Test fun notifHoldingFromLabels() {
        assertEquals(true, CallControlLogic.notifHolding(listOf("Resume call", "End")))
        assertEquals(true, CallControlLogic.notifHolding(listOf("Unhold")))
        assertEquals(false, CallControlLogic.notifHolding(listOf("Hold", "Speaker")))
        assertEquals(null, CallControlLogic.notifHolding(listOf("Speaker", "Mute")))
        // Bare Resume is clock/recording, never call hold.
        assertEquals(null, CallControlLogic.notifHolding(listOf("Resume")))
    }

    @Test fun holdConfirmedByNotifFlipAlone() {
        // Notification-only hold (no companion): label flip confirms.
        assertTrue(CallControlLogic.holdConfirmed(null, true, true))
        assertTrue(CallControlLogic.holdConfirmed(null, false, false))
        assertFalse(CallControlLogic.holdConfirmed(null, false, true))
        assertFalse(CallControlLogic.holdConfirmed(null, null, true))
        // Companion state confirms even without a label.
        assertTrue(CallControlLogic.holdConfirmed(true, null, true))
        assertFalse(CallControlLogic.holdConfirmed(false, null, true))
    }

    @Test fun rightTextCapBelowSlotWidth() {
        // Token geometry: cap must be < 56 so the QA slot-width
        // fix actually narrows the right slot clear of the hole.
        val layout = PillCutoutLogic.layout(
            pillWidthDp = 136f, pillHeightDp = 41f,
            pillLeftScreenDp = 112f, pillTopScreenDp = 0f,
            cutoutsScreenDp = listOf(
                PillCutoutLogic.syntheticRect(360f, 24f)
            ),
            requestedShiftDp = 0f
        )
        assertTrue(layout.rightTextMaxWidthDp < 56f)
        assertTrue(layout.rightTextMaxWidthDp > 0f)
    }
}
