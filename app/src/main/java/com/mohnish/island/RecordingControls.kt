package com.mohnish.island

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.quicksettings.TileService

/**
 * Screen-recording hub v4.2.8: DIRECT Pause/Resume/End from the
 * island by clicking the proven ColorOS toolbar nodes
 * (iv_play_or_pause toggle, iv_quit_or_finish end, fl_container
 * expand-first when collapsed; owner diagnostics 2026-12-15
 * 20:30 IST). No Open-controls, no reveal-hide (owner removed
 * it: it hid the whole island). Optimistic + timer-confirm +
 * revert; toggle never re-clicked on ambiguity.
 */
object RecEndLogic {
    /** v4.2.9: End is confirmed by the recorder preview window
     *  (owner diag: preview_rootview at +3.2s, notification only
     *  removed at +7s) or the toolbar staying gone. Never wait
     *  for notification removal alone. */
    fun confirmed(
        previewPresent: Boolean, toolbarPresent: Boolean,
        toolbarGoneChecks: Int, toolbarGoneSpanMs: Long
    ): Boolean = !toolbarPresent &&
        (previewPresent ||
            (toolbarGoneChecks >= 4 && toolbarGoneSpanMs >= 1_200L))
    const val END_TIMEOUT_MS = 10_000L
}

object RecordingControlHub {
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var appContext: Context? = null
    @Volatile var sessionLive: Boolean = false
        private set
    private var sessionPostTime: Long = 0L
    private var sessionKey: String = ""
    // Pending tap confirm state (v4.2.8)
    private var pendingVerb: String = ""
    private var pendingSinceMs: Long = 0L
    private var pendingBaselineTimerSec: Long = -1L
    private var pendingGeneration: Int = 0
    private var preTapExtra: Map<String, String>? = null
    private var pendingSamples: MutableList<Pair<Long, Long>> =
        mutableListOf()
    private var discoveryForPostTime: Long = -1L
    private var polling = false
    private var lastShapeSig: String = ""
    private var shapeSnapshots: Int = 0
    private var lastSnapshotAtMs: Long = 0L
    private var lastEventPollAtMs: Long = 0L
    private var recState = RecStateLogic.State()
    private var sessionStartedElapsedMs: Long = 0L
    @Volatile private var notifPausedSignal: Boolean? = null
    // Fix 2: session-authoritative paused state. The card extra
    // alone was not authoritative: optimistic pause never synced
    // recState, so the first poll after confirm/collapse saw
    // recState=false and un-paused the card while the real
    // recording stayed paused. This survives collapse, card
    // repost/recreation and confirm timeout; only positive
    // evidence (recorder timer advancing +2 past the pause
    // baseline, or a notification running signal) clears it.
    @Volatile private var sessionPaused: Boolean? = null
    @Volatile private var sessionFrozenMs: Long = -1L

    /** Hub paused state for repost survival; null = unknown or
     *  no live session (caller falls back to card/notification). */
    fun sessionPausedOrNull(): Boolean? =
        if (sessionLive) sessionPaused else null

    fun sessionFrozenMsOrNull(): Long? =
        if (sessionLive && sessionPaused == true &&
            sessionFrozenMs >= 0
        ) sessionFrozenMs else null
    // v4.2.9: End confirmed via preview/toolbar-gone before the
    // notification is removed; suppress repost resurrection
    // until removal (or 20s safety) clears it.
    @Volatile var endConfirmed: Boolean = false
        private set
    private var endConfirmedGeneration: Int = 0
    /** New recording (init channel) clears the tombstone. */
    fun clearEndConfirmed() {
        endConfirmed = false
        endConfirmedGeneration++
    }
    private var endFrozenMs: Long = -1L

    /** Recorder-notification paused signal (QA v4.2.6): Resume
     *  action / paused word = true, Pause action = false, else
     *  null. Wired into the state machine; previously the hub
     *  never received it, so notification-only pause was lost. */
    fun onNotifPausedSignal(paused: Boolean?) {
        // A signal contradicting an in-flight tap is likely a
        // pre-click repost: ignore it entirely, do not even store
        // it. Stored, it would survive confirm and the next poll
        // (onPoll treats the notification signal as authoritative)
        // would un-pause / un-resume the card while the real
        // recording stayed in the tapped state (QA v4.2.10). A
        // genuine later state change reposts and is stored then.
        if (paused != null && sessionLive &&
            ((pendingVerb == "pause" && !paused) ||
                (pendingVerb == "resume" && paused))
        ) return
        notifPausedSignal = paused
        // Null (proven start channel: no actions, no paused word)
        // must never clear a session pause.
        if (paused == null || !sessionLive) return
        if (paused && sessionPaused != true) {
            sessionPaused = true
            if (sessionFrozenMs < 0) {
                sessionFrozenMs = currentCard()
                    ?.let { RecElapsedLogic.freeze(liveAnchorMs(it)) }
                    ?: -1L
            }
            recState = RecStateLogic.onSessionPaused(
                recState, recState.lastTokenSec, "notification"
            )
        } else if (!paused && sessionPaused == true) {
            sessionPaused = false
            sessionFrozenMs = -1L
            recState = RecStateLogic.onSessionResumed(recState)
        } else if (!paused) {
            sessionPaused = false
        }
    }

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!sessionLive) {
                polling = false
                return
            }
            try {
                pollOnce("poll")
            } catch (e: Exception) {
                DiagLog.log(
                    DiagLog.STATE,
                    "screenRecDiag v=3 poll FAILED ${e.javaClass.simpleName}"
                )
            }
            val expanded = IslandState.state.value.expanded
            handler.postDelayed(this, if (expanded) 1_000L else 2_000L)
        }
    }

    /** Listener: start-channel CONTROL card published.
     *  Identity = notification key, NOT postTime: reposts churn
     *  postTime and used to reset the session/anchor (v4.2.8). */
    fun onSession(context: Context, key: String, postTimeMs: Long) {
        appContext = context.applicationContext
        if (endConfirmed) return // repost of stopped recording
        // Key churn while live = same session (anchor/pending
        // must survive); new session only after removal/end.
        val newSession = !sessionLive
        sessionLive = true
        sessionPostTime = postTimeMs
        if (key.isNotBlank()) sessionKey = key
        if (newSession) {
            lastShapeSig = ""
            shapeSnapshots = 0
            recState = RecStateLogic.State()
            pendingVerb = ""; preTapExtra = null
            endFrozenMs = -1L
            // Age includes pre-listener elapsed so it matches the
            // displayed timer instead of lagging it.
            val shownMs = currentCard()?.let { liveAnchorMs(it) } ?: 0L
            // A paused signal that arrived with this session's
            // first post (listener feeds it before onSession) is
            // fresh — cleared on session end — so adopt it as the
            // session state instead of discarding it (fix 2).
            sessionPaused = notifPausedSignal
            sessionFrozenMs = if (notifPausedSignal == true) {
                RecElapsedLogic.freeze(shownMs)
            } else -1L
            if (notifPausedSignal == true) {
                recState = RecStateLogic.onSessionPaused(
                    recState, -1L, "notification"
                )
            }
            sessionStartedElapsedMs =
                SystemClock.elapsedRealtime() - shownMs
            DiagLog.log(
                DiagLog.STATE,
                "screenRecDiag v=3 event=sessionStart " +
                    "postDeltaSec=${(System.currentTimeMillis() - postTimeMs) / 1000}"
            )
            discoverOnce(postTimeMs)
            snapshot("start", force = true)
            handler.postDelayed({ snapshot("plus2s", force = true) }, 2_000L)
            handler.postDelayed({ snapshot("plus6s", force = true) }, 6_000L)
        }
        if (!polling) {
            polling = true
            handler.post(pollRunnable)
        }
    }

    /** Listener: start-channel notification removed (session end). */
    fun onSessionEnd() {
        endConfirmed = false
        if (!sessionLive) return
        snapshot("end", force = true)
        sessionLive = false
        sessionPostTime = 0L
        handler.removeCallbacks(pollRunnable)
        polling = false
        if (pendingVerb == "end") {
            DiagLog.log(
                DiagLog.STATE,
                "screenRecButton v=4 verb=end result=confirmed"
            )
        }
        pendingVerb = ""; preTapExtra = null; sessionKey = ""
        sessionPaused = null; sessionFrozenMs = -1L
        notifPausedSignal = null
        recState = RecStateLogic.State()
        pendingGeneration++
        DiagLog.log(
            DiagLog.STATE,
            "screenRecDiag v=3 event=sessionEnd route=removal"
        )
    }

    /** A11y recorder-window event: poll soon, throttled 1s. */
    fun onToolbarEvent() {
        if (!sessionLive) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastEventPollAtMs < 1_000L) return
        lastEventPollAtMs = now
        handler.post {
            try { pollOnce("event") } catch (e: Exception) { }
        }
    }

    /** Card expand forces a diag snapshot (FIX426-C §7). */
    fun refresh() {
        if (sessionLive) handler.post {
            try {
                pollOnce("expand")
                snapshot("expand", force = true)
            } catch (e: Exception) { }
        }
    }

    /**
     * Direct island control tap: "pause" | "resume" | "end".
     * Expand capsule first if collapsed, click proven node,
     * optimistic UI, confirm from tv_record_time / removal,
     * revert on timeout. Toggle is clicked at most once.
     */
    fun onControlTap(verb: String) {
        if (!sessionLive || pendingVerb.isNotEmpty()) return
        val card = currentCard() ?: return
        if (card.isPreview) return
        val svc = ExpressiveIslandAccessibilityService.instance
        if (svc == null) {
            toast("Couldn't control recording")
            DiagLog.log(DiagLog.STATE,
                "screenRecButton v=4 verb=$verb result=no-a11y")
            return
        }
        pendingVerb = verb
        // Drop the pre-tap notification signal: it describes the
        // state we are leaving. If the recorder never reposts
        // after the click, a stored contradicting signal would
        // flip the card back on the first post-confirm poll
        // (QA v4.2.10). Only post-tap reposts set it again.
        if (verb == "pause" || verb == "resume") {
            notifPausedSignal = null
        }
        pendingSinceMs = SystemClock.elapsedRealtime()
        pendingBaselineTimerSec = svc.recorderControls().timerSec ?: -1L
        preTapExtra = card.extra
        pendingSamples = mutableListOf()
        val generation = ++pendingGeneration
        DiagLog.log(DiagLog.STATE,
            "screenRecButton v=4 verb=$verb result=tap " +
                "baselineTimer=$pendingBaselineTimerSec")
        // Optimistic pause/resume. End (v4.2.9): freeze the
        // timer at tap so it never counts past the stop;
        // revert restores preTapExtra if the click fails.
        if (verb == "pause" || verb == "resume") {
            applyPaused(card, verb == "pause", "OPTIMISTIC")
        } else if (verb == "end") {
            endFrozenMs = RecElapsedLogic.freeze(liveAnchorMs(card))
            IslandState.upsertCard(card.copy(
                extra = card.extra + mapOf(
                    "ending" to "true",
                    "frozenMs" to endFrozenMs.toString(),
                    "anchorElapsedMs" to
                        SystemClock.elapsedRealtime().toString(),
                    "displayHighWaterMs" to endFrozenMs.toString()
                ),
                isOn = false
            ))
        }
        markPending(verb)
        Thread {
            var clicked = false
            var expandedByUs = false
            val deadline = SystemClock.elapsedRealtime() + 2_500L
            while (SystemClock.elapsedRealtime() < deadline) {
                val live = svc.recorderControls()
                val present = if (verb == "end") live.endPresent
                    else live.togglePresent
                if (present) {
                    clicked = svc.clickRecorderNode(
                        if (verb == "end") "iv_quit_or_finish"
                        else "iv_play_or_pause"
                    )
                    break
                }
                if (live.expandPresent && !expandedByUs) {
                    expandedByUs = svc.clickRecorderNode("fl_container")
                    DiagLog.log(DiagLog.STATE,
                        "screenRecButton v=4 verb=$verb " +
                            "expandClicked=$expandedByUs")
                }
                try { Thread.sleep(250) } catch (e: Exception) { }
            }
            DiagLog.log(DiagLog.STATE,
                "screenRecButton v=4 verb=$verb clicked=$clicked")
            handler.post {
                if (generation != pendingGeneration) return@post
                if (!clicked) {
                    revertPending(verb, "node-not-clicked")
                } else {
                    // Confirm window starts at click, not tap
                    // (expand-first may take up to 2.5s).
                    pendingSinceMs = SystemClock.elapsedRealtime()
                    pendingSamples = mutableListOf()
                    schedulePendingChecks(verb, generation)
                }
            }
        }.start()
    }

    private fun toast(msg: String) {
        val ctx = appContext ?: return
        handler.post {
            try {
                android.widget.Toast.makeText(
                    ctx, msg, android.widget.Toast.LENGTH_SHORT
                ).show()
            } catch (e: Exception) { }
        }
    }

    private fun markPending(verb: String) {
        val card = currentCard() ?: return
        IslandState.upsertCard(
            card.copy(extra = card.extra + ("pendingVerb" to verb))
        )
    }

    private fun applyPaused(
        card: CardData, paused: Boolean, source: String
    ) {
        val nowElapsed = SystemClock.elapsedRealtime()
        val displayed = liveAnchorMs(card)
        val extra = card.extra.toMutableMap()
        if (paused) {
            val frozen = RecElapsedLogic.freeze(displayed)
            extra["paused"] = "true"
            extra["frozenMs"] = frozen.toString()
            extra["anchorElapsedMs"] = nowElapsed.toString()
            extra["liveState"] = "paused"
            extra["displayHighWaterMs"] = frozen.toString()
            // Session-authoritative (fix 2): sync hub + state
            // machine NOW, at optimistic tap, so no later poll,
            // collapse or repost can un-pause the card.
            sessionPaused = true
            sessionFrozenMs = frozen
            recState = RecStateLogic.onSessionPaused(
                recState, pendingBaselineTimerSec, source.lowercase()
            ).copy(highWaterMs = frozen)
        } else {
            val frozen = if (sessionFrozenMs >= 0) {
                sessionFrozenMs
            } else {
                card.extra["frozenMs"]?.toLongOrNull() ?: displayed
            }
            extra["paused"] = "false"
            extra["frozenMs"] = "0"
            extra["anchorElapsedMs"] = RecElapsedLogic
                .resumeAnchor(frozen, nowElapsed).toString()
            extra["liveState"] = "recording"
            extra["displayHighWaterMs"] = frozen.toString()
            sessionPaused = false
            sessionFrozenMs = -1L
            recState = RecStateLogic.onSessionResumed(recState)
                .copy(highWaterMs = frozen)
        }
        extra["anchorSource"] = source
        IslandState.upsertCard(
            card.copy(
                extra = extra, isOn = !paused,
                subtitle = if (paused) "paused" else "recording"
            )
        )
    }

    /** Re-assert the session freeze on a card whose extra was
     *  overwritten (repost/collapse churn) while really paused.
     *  Idempotent: always the same sessionFrozenMs (fix 2). */
    private fun enforceSessionPaused(card: CardData) {
        if (sessionPaused != true || sessionFrozenMs < 0) return
        if (card.extra["paused"] == "true" &&
            card.extra["frozenMs"]?.toLongOrNull() == sessionFrozenMs
        ) return
        IslandState.upsertCard(card.copy(
            extra = card.extra + mapOf(
                "paused" to "true",
                "frozenMs" to sessionFrozenMs.toString(),
                "anchorElapsedMs" to
                    SystemClock.elapsedRealtime().toString(),
                "liveState" to "paused",
                "displayHighWaterMs" to sessionFrozenMs.toString()
            ) + (if (pendingVerb.isNotEmpty()) {
                mapOf("pendingVerb" to pendingVerb)
            } else emptyMap()),
            isOn = false, subtitle = "paused"
        ))
    }

    private fun schedulePendingChecks(verb: String, generation: Int) {
        val timeoutMs = if (verb == "end") RecEndLogic.END_TIMEOUT_MS
            else RecPauseLogic.CONFIRM_TIMEOUT_MS
        var toolbarGoneChecks = 0
        var toolbarGoneSinceMs = 0L
        fun check() {
            if (generation != pendingGeneration ||
                pendingVerb != verb
            ) return
            if (!sessionLive) return // end confirmed in onSessionEnd
            val svc = ExpressiveIslandAccessibilityService.instance
            val live = svc?.recorderControls()
            val timer = live?.timerSec
            val now = SystemClock.elapsedRealtime()
            if (verb == "end") {
                // Repost may republish unfrozen extra; re-freeze.
                val c = currentCard()
                if (c != null && endFrozenMs >= 0 &&
                    c.extra["ending"] != "true"
                ) {
                    IslandState.upsertCard(c.copy(
                        extra = c.extra + mapOf(
                            "ending" to "true",
                            "frozenMs" to endFrozenMs.toString(),
                            "displayHighWaterMs" to
                                endFrozenMs.toString(),
                            "pendingVerb" to "end"
                        ), isOn = false
                    ))
                }
                if (live != null && !live.toolbarPresent) {
                    if (toolbarGoneChecks == 0) {
                        toolbarGoneSinceMs = now
                    }
                    toolbarGoneChecks++
                } else {
                    toolbarGoneChecks = 0
                }
            }
            if (verb == "pause") {
                // Repost/collapse churn may republish counting
                // extra mid-confirm; session freeze wins (fix 2).
                currentCard()?.let { enforceSessionPaused(it) }
            }
            if (timer != null) pendingSamples += now to timer
            val confirmed = when (verb) {
                // Trailing frozen run, not "every sample <=
                // first+1": pre-freeze ticks used to make confirm
                // impossible and the timeout reverted a real
                // pause + false toast (fix 2, RecPauseLogic).
                "pause" -> RecPauseLogic.pauseConfirmed(
                    pendingSamples, notifPausedSignal
                )
                "resume" -> RecPauseLogic.resumeConfirmed(
                    pendingSamples, notifPausedSignal
                )
                else -> live != null && RecEndLogic.confirmed(
                    previewPresent = live.previewPresent,
                    toolbarPresent = live.toolbarPresent,
                    toolbarGoneChecks = toolbarGoneChecks,
                    toolbarGoneSpanMs =
                        if (toolbarGoneChecks > 0)
                            now - toolbarGoneSinceMs else 0L
                )
            }
            when {
                confirmed -> {
                    DiagLog.log(DiagLog.STATE,
                        "screenRecButton v=4 verb=$verb " +
                            "result=confirmed timer=$timer " +
                            "preview=${live?.previewPresent} " +
                            "toolbar=${live?.toolbarPresent}")
                    pendingVerb = ""; preTapExtra = null
                    pendingGeneration++
                    val card = currentCard()
                    if (verb == "end") {
                        // Stopped: card goes NOW, no toast ever
                        // after success. Tombstone blocks repost
                        // resurrection until notification removal.
                        endConfirmed = true
                        sessionLive = false
                        sessionPaused = null; sessionFrozenMs = -1L
                        notifPausedSignal = null
                        handler.removeCallbacks(pollRunnable)
                        polling = false
                        if (card != null) {
                            IslandState.removeCardNow(card.id)
                        }
                        val tombGen = ++endConfirmedGeneration
                        handler.postDelayed({
                            if (tombGen ==
                                endConfirmedGeneration
                            ) endConfirmed = false
                        }, 15_000L)
                    } else if (card != null) {
                        // Session state already synced at tap;
                        // re-assert freeze in case a repost
                        // overwrote the card during confirm.
                        if (verb == "pause") {
                            enforceSessionPaused(card)
                        }
                        val c = currentCard() ?: card
                        IslandState.upsertCard(c.copy(
                            extra = c.extra - "pendingVerb"
                        ))
                    }
                }
                now - pendingSinceMs >= timeoutMs -> {
                    if (verb == "end" && live != null &&
                        !live.toolbarPresent &&
                        now - pendingSinceMs <
                            timeoutMs + 3_000L
                    ) {
                        // Toolbar gone at deadline: keep checking
                        // for real sustain, never fabricate it.
                        handler.postDelayed({ check() }, 300L)
                    } else if (verb == "end" && live != null &&
                        !live.toolbarPresent
                    ) {
                        // Gone for the full extension = stopped.
                        toolbarGoneChecks = 4
                        toolbarGoneSinceMs = now - 1_200L
                        check()
                    } else if (verb == "pause" &&
                        !RecPauseLogic.pauseProvenFailed(
                            pendingSamples
                        )
                    ) {
                        // Timer unreadable/ambiguous (toolbar
                        // auto-collapsed), NOT proof the click
                        // failed. Keep the session pause, no
                        // false toast; poll reconciliation flips
                        // it only if the timer later advances
                        // past the pause baseline (fix 2).
                        DiagLog.log(DiagLog.STATE,
                            "screenRecButton v=4 verb=pause " +
                                "result=kept-unconfirmed " +
                                "samples=${pendingSamples.size}")
                        pendingVerb = ""; preTapExtra = null
                        pendingGeneration++
                        currentCard()?.let {
                            enforceSessionPaused(it)
                            val c = currentCard() ?: it
                            IslandState.upsertCard(c.copy(
                                extra = c.extra - "pendingVerb"
                            ))
                        }
                    } else if (verb == "resume" &&
                        !RecPauseLogic.resumeProvenFailed(
                            pendingSamples
                        )
                    ) {
                        DiagLog.log(DiagLog.STATE,
                            "screenRecButton v=4 verb=resume " +
                                "result=kept-unconfirmed " +
                                "samples=${pendingSamples.size}")
                        pendingVerb = ""; preTapExtra = null
                        pendingGeneration++
                        currentCard()?.let {
                            IslandState.upsertCard(it.copy(
                                extra = it.extra - "pendingVerb"
                            ))
                        }
                    } else {
                        revertPending(verb, "confirm-timeout")
                    }
                }
                else -> handler.postDelayed({ check() }, 400L)
            }
        }
        handler.postDelayed({ check() }, 400L)
    }

    private fun revertPending(verb: String, reason: String) {
        DiagLog.log(DiagLog.STATE,
            "screenRecButton v=4 verb=$verb result=reverted " +
                "reason=$reason")
        val card = currentCard()
        val pre = preTapExtra
        if (card != null && pre != null) {
            IslandState.upsertCard(card.copy(
                extra = pre - "pendingVerb",
                isOn = pre["paused"] != "true",
                subtitle = if (pre["paused"] == "true") "paused"
                    else "recording"
            ))
        } else if (card != null) {
            IslandState.upsertCard(card.copy(
                extra = card.extra - "pendingVerb"
            ))
        }
        // Restore session state to pre-tap too, else poll would
        // re-enforce the optimistic state we just reverted.
        if (pre != null && verb != "end") {
            if (pre["paused"] == "true") {
                sessionPaused = true
                sessionFrozenMs =
                    pre["frozenMs"]?.toLongOrNull() ?: -1L
                recState = RecStateLogic.onSessionPaused(
                    recState, -1L, "revert"
                )
            } else {
                sessionPaused = false
                sessionFrozenMs = -1L
                recState = RecStateLogic.onSessionResumed(recState)
            }
        }
        pendingVerb = ""; preTapExtra = null; endFrozenMs = -1L
        toast(
            when (verb) {
                "pause" -> "Couldn't pause recording"
                "resume" -> "Couldn't resume recording"
                else -> "Couldn't stop recording"
            }
        )
    }

    private fun currentCard(): CardData? =
        IslandState.state.value.cards.firstOrNull {
            it.type == CardType.SCREEN_RECORDING && !it.isPreview
        }

    private fun pollOnce(trigger: String) {
        val card = currentCard() ?: return
        val snapshot = ExpressiveIslandAccessibilityService
            .instance?.recordingSnapshot()
        val nowElapsed = SystemClock.elapsedRealtime()
        val displayed = liveAnchorMs(card)
        // State signals only from recorder-package windows.
        val recorderVerbs = snapshot?.recorderVerbs ?: emptyMap()
        val verb = when {
            ToolbarNodeLogic.Verb.RESUME in recorderVerbs ->
                ToolbarNodeLogic.Verb.RESUME
            ToolbarNodeLogic.Verb.PAUSE in recorderVerbs ->
                ToolbarNodeLogic.Verb.PAUSE
            else -> null
        }
        val before = recState
        if (pendingVerb.isNotEmpty()) {
            // Optimistic state owns the card until confirm/revert.
            return
        }
        recState = RecStateLogic.onPoll(
            state = recState,
            signal = RecStateLogic.Signal(
                notifPaused = notifPausedSignal,
                timerTokenSec = snapshot?.recorderTimerSec,
                timerFromRecorder = snapshot?.recorderTimerSec != null
            ),
            displayedMs = displayed,
            nowElapsedMs = nowElapsed
        )
        @Suppress("UNUSED_EXPRESSION") verb
        val wasPaused = card.extra["paused"] == "true"
        // recState is synced with the session state at tap /
        // notification time (fix 2), so a flip here is positive
        // evidence only: recorder-timer freeze = external pause,
        // timer +2 past the pause baseline / running signal =
        // external resume. Absence of evidence never un-pauses.
        val paused = recState.pausedConfirmed
        val tokenMs = snapshot?.recorderTimerSec?.times(1000L)
        val extra = card.extra.toMutableMap()
        if (paused != wasPaused) {
            if (paused) {
                // External pause. Normally freeze at the displayed
                // value; if the island counted ahead of the frozen
                // recorder timer, align to the timer and reset the
                // high-water so the correction is visible.
                val frozen = if (tokenMs != null &&
                    tokenMs < displayed - 1_500L
                ) tokenMs else RecElapsedLogic.freeze(displayed)
                sessionPaused = true
                sessionFrozenMs = frozen
                recState = recState.copy(highWaterMs = frozen)
                extra["paused"] = "true"
                extra["frozenMs"] = frozen.toString()
                extra["anchorElapsedMs"] = nowElapsed.toString()
                extra["anchorSource"] = "TOOLBAR"
                extra["liveState"] = "paused"
                extra["displayHighWaterMs"] = frozen.toString()
            } else {
                // External resume: resume from the session freeze,
                // aligned forward to the recorder timer so the
                // detection delay does not lag the real duration.
                val cardFrozen = if (sessionFrozenMs >= 0) {
                    sessionFrozenMs
                } else {
                    card.extra["frozenMs"]?.toLongOrNull() ?: displayed
                }
                val resumeBase = if (tokenMs != null &&
                    tokenMs > cardFrozen
                ) tokenMs else cardFrozen
                sessionPaused = false
                sessionFrozenMs = -1L
                recState = recState.copy(highWaterMs = resumeBase)
                extra["paused"] = "false"
                extra["frozenMs"] = "0"
                extra["anchorElapsedMs"] = RecElapsedLogic
                    .resumeAnchor(resumeBase, nowElapsed).toString()
                extra["anchorSource"] = "TOOLBAR"
                extra["liveState"] = "recording"
                extra["displayHighWaterMs"] = resumeBase.toString()
            }
            DiagLog.log(
                DiagLog.STATE,
                "screenRecSession v=3 state=" +
                    "${if (paused) "pausedConfirmed" else "running"} " +
                    "pausedBy=${recState.pausedBy} " +
                    "displayedSec=${displayed / 1000} trigger=$trigger"
            )
        } else if (paused) {
            // Steady paused: session freeze is authoritative over
            // any repost/collapse overwrite of the card extra.
            if (sessionPaused != true) {
                sessionPaused = true
                if (sessionFrozenMs < 0) {
                    sessionFrozenMs =
                        card.extra["frozenMs"]?.toLongOrNull()
                            ?: RecElapsedLogic.freeze(displayed)
                }
            }
            if (sessionFrozenMs >= 0) {
                if (extra["frozenMs"]?.toLongOrNull() !=
                    sessionFrozenMs
                ) {
                    extra["anchorElapsedMs"] = nowElapsed.toString()
                }
                extra["paused"] = "true"
                extra["frozenMs"] = sessionFrozenMs.toString()
                extra["liveState"] = "paused"
                extra["displayHighWaterMs"] =
                    sessionFrozenMs.toString()
                recState = recState.copy(
                    highWaterMs = sessionFrozenMs
                )
            }
        } else {
            var realigned = false
            if (sessionPaused == true) {
                // Timer proved an external resume while the card
                // extra had already been overwritten to counting:
                // sync session and re-align a diverged anchor.
                sessionPaused = false
                sessionFrozenMs = -1L
                if (tokenMs != null &&
                    displayed - tokenMs > 2_500L
                ) {
                    extra["anchorElapsedMs"] = RecElapsedLogic
                        .resumeAnchor(tokenMs, nowElapsed).toString()
                    extra["displayHighWaterMs"] = tokenMs.toString()
                    recState = recState.copy(highWaterMs = tokenMs)
                    realigned = true
                }
            }
            if (!realigned) {
                extra["displayHighWaterMs"] =
                    RecStateLogic.monotonic(
                        recState.highWaterMs, displayed
                    ).toString()
            }
        }
        if (extra != card.extra) {
            IslandState.upsertCard(
                card.copy(
                    extra = extra, isOn = !paused,
                    subtitle = if (paused) "paused" else "recording"
                )
            )
        }
        // Shape-change snapshots: throttled, capped per session.
        val sig = snapshot?.shapeSig ?: "a11y-unbound"
        if (sig != lastShapeSig) {
            lastShapeSig = sig
            if (nowElapsed - lastSnapshotAtMs >= 1_000L &&
                shapeSnapshots < 12
            ) {
                snapshot("shapeChange", force = false)
            }
        }
        @Suppress("UNUSED_EXPRESSION") before
    }

    /** Exhaustive shape-only window/node dump (chunked ≤3500). */
    private fun snapshot(trigger: String, force: Boolean) {
        if (!sessionLive && trigger != "end") return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastSnapshotAtMs < 1_000L) return
        lastSnapshotAtMs = now
        shapeSnapshots++
        val svc = ExpressiveIslandAccessibilityService.instance
        val snap = svc?.recordingSnapshot()
        val card = currentCard()
        val displayedSec = card?.let { liveAnchorMs(it) / 1000 } ?: -1L
        DiagLog.log(
            DiagLog.STATE,
            "screenRecWindows v=3 trigger=$trigger " +
                "a11yBound=${svc != null} " +
                "windows=[${snap?.windowHeaders?.joinToString(",") ?: ""}] " +
                "ownBounds=${snap?.ownBounds ?: "none"}"
        )
        snap?.nodeChunks?.forEachIndexed { i, chunk ->
            DiagLog.log(
                DiagLog.STATE,
                "screenRecNodes v=3 trigger=$trigger part=${i + 1}/" +
                    "${snap.nodeChunks.size} nodes=[$chunk]"
            )
        }
        DiagLog.log(
            DiagLog.STATE,
            "screenRecClassify v=3 trigger=$trigger " +
                "recorderWindows=${snap?.recorderWindowCount ?: 0} " +
                "systemuiWindows=${snap?.systemUiWindowCount ?: 0} " +
                "verbs=[${snap?.verbSummary ?: ""}] " +
                "clickableCount=${snap?.clickableCount ?: 0} " +
                "unclassifiedCount=${snap?.unclassifiedCount ?: 0} " +
                "timerCandidates=[${snap?.timerSummary ?: ""}] " +
                "pausedState=${recState.pausedConfirmed} " +
                "pausedBy=${recState.pausedBy} " +
                "timerProven=${recState.timerProven} " +
                "displayedSec=$displayedSec " +
                "sessionAgeSec=${(now - sessionStartedElapsedMs) / 1000}"
        )
    }

    /**
     * Once per session: tile + components + projection diag.
     * Read-only; no click, no broadcast, no guessed intent.
     */
    private fun discoverOnce(postTimeMs: Long) {
        if (discoveryForPostTime == postTimeMs) return
        discoveryForPostTime = postTimeMs
        val ctx = appContext ?: return
        Thread {
            try {
                val pm = ctx.packageManager
                @Suppress("DEPRECATION")
                val info = pm.getPackageInfo(
                    "com.oplus.screenrecorder",
                    PackageManager.GET_ACTIVITIES or
                        PackageManager.GET_SERVICES or
                        PackageManager.GET_RECEIVERS or
                        PackageManager.GET_PROVIDERS
                )
                fun names(
                    list: Array<out android.content.pm.ComponentInfo>?
                ): List<String> = list?.filter { it.exported }
                    ?.map { it.name.substringAfterLast('.') }
                    ?.take(24) ?: emptyList()
                DiagLog.log(
                    DiagLog.STATE,
                    "screenRecComponents v=3 " +
                        "exportedActivities=${names(info.activities)} " +
                        "exportedServices=${names(info.services)} " +
                        "exportedReceivers=${names(info.receivers)} " +
                        "exportedProviders=${names(info.providers)}"
                )
                // Exact QS tile services for the recorder package.
                val tileServices = try {
                    pm.queryIntentServices(
                        Intent(TileService.ACTION_QS_TILE),
                        PackageManager.MATCH_ALL
                    ).filter {
                        it.serviceInfo.packageName ==
                            "com.oplus.screenrecorder"
                    }.map {
                        "${it.serviceInfo.packageName}/" +
                            "${it.serviceInfo.name}:" +
                            "exported=${it.serviceInfo.exported}:" +
                            "perm=${it.serviceInfo.permission ?: "none"}"
                    }
                } catch (e: Exception) { emptyList() }
                var qsTiles = ""
                var projection = "unknown"
                var appop = "unknown"
                var filterActions: List<String> = emptyList()
                if (ShizukuHelper.isReady()) {
                    qsTiles = ShizukuHelper.exec(
                        ctx, "settings get secure sysui_qs_tiles", 4_000
                    ) ?: ""
                    val dump = ShizukuHelper.exec(
                        ctx, "dumpsys package com.oplus.screenrecorder",
                        6_000
                    ) ?: ""
                    filterActions = dump.lineSequence()
                        .map { it.trim() }
                        .filter { line ->
                            listOf(
                                "record", "pause", "stop", "start",
                                "tile"
                            ).any { line.contains(it, true) } &&
                                (line.contains("/") || line.contains("."))
                        }
                        .map { line ->
                            line.split(Regex("\\s+"))
                                .firstOrNull { it.contains(".") } ?: ""
                        }
                        .filter { it.isNotBlank() }
                        .distinct().take(40).toList()
                    val proj = ShizukuHelper.exec(
                        ctx, "dumpsys media.projection", 4_000
                    ) ?: ""
                    projection = when {
                        proj.contains("com.oplus.screenrecorder") ->
                            "active=recorder"
                        proj.contains("active", true) -> "active=other"
                        else -> "active=none"
                    }
                    val appopOut = ShizukuHelper.exec(
                        ctx,
                        "appops get com.oplus.screenrecorder PROJECT_MEDIA",
                        4_000
                    ) ?: ""
                    appop = listOf(
                        "allow", "ignore", "deny", "default"
                    ).firstOrNull { appopOut.contains(it, true) }
                        ?: "unknown"
                }
                val recordSpecs = TileDiscoveryLogic.fromQsTiles(qsTiles)
                DiagLog.log(
                    DiagLog.STATE,
                    "screenRecTile v=3 " +
                        "qsTilesPresent=${qsTiles.isNotBlank()} " +
                        "recordSpecs=${recordSpecs ?: "none"} " +
                        "tileServices=$tileServices " +
                        "shizukuReady=${ShizukuHelper.isReady()}"
                )
                DiagLog.log(
                    DiagLog.STATE,
                    "screenRecComponents v=3 filterActions=$filterActions"
                )
                DiagLog.log(
                    DiagLog.STATE,
                    "screenRecProjection v=3 $projection " +
                        "projectMediaAppop=$appop"
                )
            } catch (e: Exception) {
                DiagLog.log(
                    DiagLog.STATE,
                    "screenRecDiag v=3 discovery FAILED " +
                        e.javaClass.simpleName
                )
            }
        }.start()
    }
}
