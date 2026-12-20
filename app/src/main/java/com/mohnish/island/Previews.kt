package com.mohnish.island

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Built-in preview cards for Supported Apps play buttons.
 * Studies 2026-12-15: previews are pill-first — present() lands
 * collapsed on the pill, tap expands, collapse returns to the
 * pill, swipe swaps through the rotation. A preview auto-closes
 * after 5s (v4.2.21 owner bug: it stayed forever, even after
 * leaving the app) or immediately when the app leaves the
 * foreground. The timer is scoped to the exact preview card id
 * + generation and re-checks isPreview before removing, so it
 * can never kill a real live alert (locked: real live alerts
 * never auto-hide). Every preview is tagged
 * isPreview (immune to live-source deletion) and the charging
 * preview shows the real battery level.
 */
object Previews {
    private val handler = Handler(Looper.getMainLooper())
    private var progressGeneration = 0
    private var closeGeneration = 0
    private val closeRunnables = mutableMapOf<String, Runnable>()

    const val AUTO_CLOSE_MS = 5_000L

    /** Remove every preview card now (app leaving foreground).
     *  Real cards are untouched: removePreviewCards filters
     *  isPreview only. */
    fun clearAll() {
        closeGeneration++
        closeRunnables.values.forEach { handler.removeCallbacks(it) }
        closeRunnables.clear()
        progressGeneration++
        IslandState.removePreviewCards()
        OverlayController.refreshVisibility()
    }

    /** Extend the auto-close window (calibration sliders). */
    fun rearm() {
        val preview = IslandState.state.value.cards
            .firstOrNull { it.isPreview } ?: return
        scheduleAutoClose(preview.id)
    }

    private fun scheduleAutoClose(cardId: String) {
        val generation = ++closeGeneration
        closeRunnables.remove(cardId)?.let {
            handler.removeCallbacks(it)
        }
        val runnable = Runnable {
            closeRunnables.remove(cardId)
            val card = IslandState.state.value.cards
                .firstOrNull { it.id == cardId }
            // Scope guard: only this exact preview may close.
            if (card != null && card.isPreview) {
                IslandState.removeCard(cardId)
                OverlayController.refreshVisibility()
            }
        }
        closeRunnables[cardId] = runnable
        handler.postDelayed(runnable, AUTO_CLOSE_MS)
    }

    private fun sampleArt(): Bitmap {
        val bmp = Bitmap.createBitmap(296, 296, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = LinearGradient(
            0f, 0f, 296f, 296f,
            intArrayOf(0xFFCFE6F7.toInt(), 0xFF6F9FC4.toInt(), 0xFF274B6B.toInt()),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, 296f, 296f, paint)
        paint.shader = null
        paint.color = 0xFFFFFFFF.toInt()
        paint.textSize = 34f
        paint.isFakeBoldText = true
        paint.textAlign = Paint.Align.CENTER
        canvas.drawText("KILLERS", 148f, 130f, paint)
        return bmp
    }

    fun show(context: Context, key: String) {
        Prefs.init(context)
        if (!MasterSwitchLogic.previewAllowed(Prefs.masterEnabled)) return
        IslandService.start(context)
        OverlayController.attach(context)
        val card: CardData = when (key) {
            "media" -> CardData(
                type = CardType.MEDIA, id = "preview_media", isPreview = true,
                title = "Glamorous Indie Rock & Roll", subtitle = "The Killers",
                artBitmap = sampleArt(), isPlaying = true,
                positionMs = 87_000, durationMs = 253_000, progress = 87f / 253f
            )
            // Gravl = workout rest timer: lime hourglass, 00:45
            // "Rest time", counts down live in pill and card.
            "gravl" -> CardData(
                type = CardType.GRAVL, id = "preview_gravl",
                isPreview = true, isOngoing = true,
                title = RestTimerLogic.format(
                    RestTimerLogic.PREVIEW_SECONDS * 1000
                ),
                subtitle = RestTimerLogic.LABEL,
                labelText = RestTimerLogic.LABEL,
                appName = "Gravl",
                accent = androidx.compose.ui.graphics.Color(
                    RestTimerLogic.LIME_ARGB
                ),
                extra = mapOf(
                    "kind" to RestTimerLogic.KIND,
                    // Down anchor = deadline (ElapsedAnchorLogic).
                    "anchorElapsedMs" to (SystemClock.elapsedRealtime() +
                        RestTimerLogic.PREVIEW_SECONDS * 1000).toString(),
                    "anchorUp" to "false", "paused" to "false",
                    "frozenMs" to "0"
                )
            )
            // Message/call alerts: their own key (was "gravl").
            // Cycles message/grouped/incoming/outgoing/ongoing
            // for QA (FIX425-MESSAGE-CALL §8.6).
            "message_alerts" -> CardData(
                type = CardType.GRAVL, id = "preview_message_alerts",
                isPreview = true,
                title = "Sam Beckman",
                subtitle = "Hello there — kal milte hain, pakka?",
                body = "Hello there — kal milte hain, pakka?",
                appName = "WhatsApp", packageName = "com.whatsapp",
                accent = androidx.compose.ui.graphics.Color(0xFF25D366),
                actions = listOf(
                    CardAction("read", "Mark as read"),
                    CardAction("mute", "Mute"),
                    CardAction(
                        "reply", "Reply", remoteInputKey = "reply",
                        remoteInputLabel = "Message…"
                    ),
                    CardAction("decline", "Decline"),
                    CardAction("video", "Video"),
                    CardAction("answer", "Answer"),
                    CardAction("hangup", "Hang up"),
                    CardAction("speaker", "Speaker"),
                    CardAction("hold", "Hold")
                ),
                extra = mapOf(
                    "previewCycle" to "true", "call" to "false",
                    "msgCount" to "1",
                    "postTime" to System.currentTimeMillis().toString()
                )
            )
            "navigation" -> CardData(
                type = CardType.NAVIGATION, id = "preview_nav", isPreview = true,
                title = "350 m · At the roundabout, take the 2nd exit",
                subtitle = "6 min · 4.9 km · Arrive 12:12",
                progress = 0.4f,
                extra = mapOf(
                    "maneuver" to "ROUNDABOUT", "phase" to "GUIDING",
                    "distanceText" to "350 m", "hasExit" to "true"
                ),
                actions = listOf(CardAction("exit", "Exit navigation"))
            )
            "flashlight" -> {
                FlashlightSource.start(context, from = "preview", publishAfter = false)
                val card = CardData(
                    type = CardType.FLASHLIGHT, id = "preview_flashlight", isPreview = true,
                    title = "Flashlight",
                    subtitle = FlashlightSource.subtitle(),
                    percent = FlashlightSource.displayPercent(),
                    progress = FlashlightSource.displayFraction(),
                    isOn = FlashlightSource.isOn,
                    extra = mapOf(
                        "strengthSupported" to
                            FlashlightSource.strengthSupported.toString(),
                        "sliderInteractive" to
                            FlashlightSource.sliderInteractive.toString(),
                        "maxLevel" to
                            FlashlightSource.effectiveMaxLevel.toString(),
                        "level" to FlashlightSource.currentLevel.toString()
                    )
                )
                present(card)
                return
            }
            // Timer preview: 00:04:59 counting down, grey label,
            // pill = hourglass + 04m. Trio + "+1 min" actions so
            // the scalloped trio / circle +1m all show.
            "clock" -> CardData(
                type = CardType.CLOCK, id = "preview_clock", isPreview = true,
                title = "00:04:59", subtitle = "Timer",
                timeText = "00:04:59", labelText = "Timer",
                extra = mapOf(
                    "kind" to "timer",
                    // Down anchor = deadline (ElapsedAnchorLogic).
                    "anchorElapsedMs" to (SystemClock.elapsedRealtime() +
                        ClockPillLogic.PREVIEW_TIMER_MS).toString(),
                    "anchorUp" to "false", "paused" to "false",
                    "frozenMs" to "0"
                ),
                actions = listOf(
                    CardAction("pause", "Pause"),
                    CardAction("add_minute", "+1 min"),
                    CardAction("reset", "Reset"),
                    CardAction("close", "✕")
                )
            )
            "screen_recording" -> CardData(
                type = CardType.SCREEN_RECORDING,
                id = "preview_screen_recording", isPreview = true,
                title = "Screen recording", subtitle = "recording",
                isOn = true,
                extra = mapOf(
                    "route" to "displayOnly", "paused" to "false",
                    "anchorElapsedMs" to
                        (SystemClock.elapsedRealtime() - 65_000)
                            .toString(),
                    "anchorUp" to "true", "frozenMs" to "0"
                )
            )
            "charging" -> {
                BatterySource.refresh(context)
                val real = IslandState.cardOf(CardType.CHARGING)
                if (real != null && !real.isPreview) {
                    // Pill-first even for the real card.
                    IslandState.bringToTopId(real.id)
                    IslandState.setExpanded(
                        PreviewPresentation.INITIAL_EXPANDED
                    )
                    OverlayController.refreshVisibility()
                    return
                }
                // Real battery values, not the reference screenshot's 90%.
                val level = BatterySource.level
                CardData(
                    type = CardType.CHARGING, id = "preview_charging", isPreview = true,
                    title = "Charging",
                    subtitle = BatterySource.remainText.ifBlank { "Charging" },
                    percent = level,
                    progress = level / 100f, isOn = true,
                    extra = mapOf(
                        "voltage" to BatterySource.voltageText,
                        "watts" to BatterySource.wattsText,
                        "temp" to BatterySource.tempText,
                        "remain" to BatterySource.remainText
                    )
                )
            }
            "sports_score" -> sportsCard()
            // Voice preview counts up from 00:00 (anchor = now).
            "voice_recorder" -> CardData(
                type = CardType.VOICE, id = "preview_voice", isPreview = true,
                title = "Recording", subtitle = "00:00", timeText = "00:00",
                isOn = true,
                extra = mapOf(
                    "anchorElapsedMs" to
                        SystemClock.elapsedRealtime().toString(),
                    "anchorUp" to "true", "paused" to "false",
                    "frozenMs" to "0"
                ),
                actions = listOf(CardAction("pause", "Pause"), CardAction("stop", "Stop"))
            )
            // Progress preview animates 0 -> 100 in ~8s (see
            // startProgressPreview); it starts at the 0 frame.
            "progress_indication" -> {
                val frame = ProgressPreviewLogic.frame(0L)
                val card = CardData(
                    type = CardType.PROGRESS, id = "preview_progress",
                    isPreview = true, isOngoing = true,
                    title = "Downloading file…", subtitle = frame.subtitle,
                    appName = "Chrome", percent = frame.percent,
                    progress = frame.fraction
                )
                present(card)
                startProgressPreview(card)
                return
            }
            "app_uninstalled" -> CardData(
                type = CardType.UNINSTALL, id = "preview_uninstall",
                isPreview = true, isOngoing = true,
                title = "Example app", subtitle = "Uninstalled",
                appName = "Example app"
            )
            "volume" -> { VolumeSource.show(context); OverlayController.refreshVisibility(); return }
            "widget" -> { Actions.run(context, "widget"); return }
            else -> return
        }
        present(card)
    }

    /** Pill-first presentation: current pill = this preview,
     *  collapsed. Tap expands, outside-tap/chevron collapses back
     *  to the pill, swipe swaps. Auto-closes after 5s. */
    private fun present(card: CardData) {
        IslandState.upsertCard(card)
        IslandState.bringToTopId(card.id)
        IslandState.setExpanded(PreviewPresentation.INITIAL_EXPANDED)
        OverlayController.refreshVisibility()
        scheduleAutoClose(card.id)
    }

    /** Drive the progress preview 0 -> 100 over ~8s, updating
     *  percent/fraction and the MB/ETA subtitle from the formula.
     *  Stops if the card leaves or a re-tap restarts it; the
     *  5s preview auto-close still applies. */
    private fun startProgressPreview(card: CardData) {
        val generation = ++progressGeneration
        val startElapsed = SystemClock.elapsedRealtime()
        fun tick() {
            if (generation != progressGeneration) return
            val current = IslandState.state.value.cards
                .firstOrNull { it.id == card.id } ?: return
            val frame = ProgressPreviewLogic.frame(
                SystemClock.elapsedRealtime() - startElapsed
            )
            IslandState.upsertCard(
                current.copy(
                    percent = frame.percent,
                    progress = frame.fraction,
                    subtitle = frame.subtitle
                )
            )
            if (!frame.complete) {
                handler.postDelayed(
                    { tick() }, ProgressPreviewLogic.TICK_MS
                )
            }
        }
        handler.postDelayed({ tick() }, ProgressPreviewLogic.TICK_MS)
    }

    /** Single sports state (no cycling): Test match day 3. */
    private fun sportsCard(): CardData = CardData(
        type = CardType.SPORTS, id = "preview_sports", isPreview = true,
        title = "TEST MATCH · DAY 3", subtitle = "Australia lead by 74 runs",
        percent = -1, progress = 0.5f,
        extra = mapOf(
            "league" to "TEST MATCH · DAY 3", "status" to "LIVE",
            "session" to "SESSION 2",
            "team1" to "Australia", "team2" to "India",
            "score" to "286/4", "score2" to "212/10", "overs" to "92.3 overs",
            "batters" to "S. Smith 108* (214)\nT. Head 42* (67)",
            "bowler" to "J. Bumrah\n2/64",
            "lead" to "Australia lead by 74 runs",
            "timeline" to "Day 1|Day 2|Day 3|Day 4|Day 5",
            "timelinePos" to "2", "timelineLabel" to "DAY 3 · SESSION 2",
            "flag1" to "AU", "flag2" to "IN"
        )
    )
}
