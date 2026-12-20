package com.mohnish.island

import kotlin.math.ceil

/**
 * Previews + cards polish (studies 2026-12-15): pure decisions for
 * pill-first previews, the animated progress preview, the Gravl
 * rest timer, clock pill text and the sparse voice waveform.
 * Android/Compose code stays a thin adapter so this is JVM-tested.
 */

/** Preview presentation: pill first, tap expands, collapse returns
 *  to the pill, swipe swaps. A preview persists in the rotation
 *  until replaced/dismissed by its own controls — it never
 *  auto-expands and is never auto-removed on a timer. */
object PreviewPresentation {
    const val AUTO_EXPAND = false
    /** 0 = no auto-remove timer (the old 15s removal is gone). */
    const val AUTO_REMOVE_MS = 0L
    /** Expanded state a freshly presented preview lands in. */
    const val INITIAL_EXPANDED = false
}

/** Progress preview: 0 -> 100 in ~8s with an MB/ETA formula.
 *  Rate is derived, never hard-coded per frame:
 *  rate = TOTAL_MB / DURATION, eta = remaining MB / rate. */
object ProgressPreviewLogic {
    const val DURATION_MS = 8_000L
    const val TOTAL_MB = 480.0
    const val TICK_MS = 80L
    /** Complete check (pill + card). */
    const val CHECK_ARGB = 0xFF00C677.toInt()
    /** Progress ring / bar blue. */
    const val RING_ARGB = 0xFF37A8FE.toInt()

    val rateMbPerSec: Double get() = TOTAL_MB / (DURATION_MS / 1000.0)

    data class Frame(
        val percent: Int,
        val fraction: Float,
        val downloadedMb: Double,
        val etaSeconds: Int,
        val complete: Boolean,
        val subtitle: String
    )

    fun frame(elapsedMs: Long): Frame {
        val elapsed = elapsedMs.coerceIn(0L, DURATION_MS)
        val fraction = elapsed.toFloat() / DURATION_MS.toFloat()
        val percent = (fraction * 100f).toInt().coerceIn(0, 100)
        val downloaded = TOTAL_MB * percent / 100.0
        val remainingMb = (TOTAL_MB - downloaded).coerceAtLeast(0.0)
        val eta = ceil(remainingMb / rateMbPerSec).toInt()
        val complete = percent >= 100
        val subtitle = if (complete) {
            "${formatMb(TOTAL_MB)} MB of ${formatMb(TOTAL_MB)} MB · Complete"
        } else {
            "${formatMb(downloaded)} MB of ${formatMb(TOTAL_MB)} MB · ${eta}s left"
        }
        return Frame(percent, fraction, downloaded, eta, complete, subtitle)
    }

    fun formatMb(mb: Double): String =
        if (mb % 1.0 == 0.0) mb.toInt().toString()
        else String.format(java.util.Locale.US, "%.1f", mb)
}

/** Gravl rest timer: the "gravl" integration is the workout rest
 *  timer (lime hourglass, 00:45, "Rest time"); message/call alerts
 *  live under their own "message_alerts" key. */
object RestTimerLogic {
    const val KIND = "rest_timer"
    const val LABEL = "Rest time"
    const val PREVIEW_SECONDS = 45L
    /** Workout lime (same as Tokens.WorkoutLime). */
    const val LIME_ARGB = 0xFFCBFF00.toInt()
    const val CARD_HEIGHT_DP = 104
    const val CONDENSED_HEIGHT_DP = 84

    fun isRestCard(card: CardData): Boolean =
        card.type == CardType.GRAVL && card.extra["kind"] == KIND

    /**
     * Live detection: the Gravl app itself, or an explicit
     * rest-time/rest-timer notification carrying a time. A bare
     * "rest" word in a message never hijacks the card.
     */
    fun isRestTimer(
        pkg: String, appName: String, title: String, text: String
    ): Boolean {
        val hay = "$pkg $appName".lowercase()
        if (hay.contains("gravl")) return true
        // Chat apps never become a rest timer, whatever the text.
        if (listOf(
                "whatsapp", "telegram", "messenger", "instagram",
                "signal", "discord"
            ).any { hay.contains(it) }
        ) return false
        val body = "$title $text".lowercase()
        val named = body.contains("rest time") ||
            body.contains("rest timer") ||
            body.contains("resting")
        val hasTime = Regex("""\d{1,2}:\d{2}""").containsMatchIn(body)
        return named && hasTime
    }

    /** MM:SS countdown text, floored at zero. */
    fun format(remainingMs: Long): String {
        val totalSec = (remainingMs.coerceAtLeast(0L) + 999L) / 1000L
        val m = totalSec / 60
        val s = totalSec % 60
        return String.format(java.util.Locale.US, "%02d:%02d", m, s)
    }
}

/** Clock pill: timer = grey hourglass + whole minutes ("04m" for
 *  00:04:59); the card label is grey, never blue. */
object ClockPillLogic {
    const val LABEL_GREY_ARGB = 0xFF9AA0A6.toInt()
    const val PREVIEW_TIMER_MS = 299_000L // 00:04:59

    fun timerPillText(remainingMs: Long): String {
        val minutes = (remainingMs.coerceAtLeast(0L) / 60_000L)
            .coerceAtMost(99L)
        return String.format(java.util.Locale.US, "%02dm", minutes)
    }
}

/** Sparse voice waveform peaks: mostly low bars with occasional
 *  tall peaks, deterministic so the shape is stable per bar. */
object VoiceWaveLogic {
    const val BARS = 45

    /** Peak envelope 0..1 for bar [index] of [bars]. */
    fun peak(index: Int, bars: Int = BARS): Float {
        if (bars <= 0) return 0f
        val i = index.coerceIn(0, bars - 1)
        // Deterministic hash in 0..1 (no Random in composition).
        val hash = ((i * 29 + 7) % 17) / 16f
        val tall = i % 7 == 3 || i % 11 == 8
        return if (tall) 0.72f + 0.28f * hash
        else 0.10f + 0.26f * hash
    }

    fun tallPeakCount(bars: Int = BARS): Int =
        (0 until bars).count { peak(it, bars) > 0.6f }
}

/** Charging perimeter arc: sweeps in over 550ms on appear and on
 *  percent change — it never snaps to the fraction. */
object ChargingArcLogic {
    const val SWEEP_MS = 550

    /** Appear / identity change: sweep 0 -> fraction. */
    fun sweepOnAppear(previousIdentity: String?, identity: String?): Boolean =
        identity != null && identity != previousIdentity

    /** Percent change under the same identity: tween to fraction. */
    fun tweenOnChange(
        previousIdentity: String?, identity: String?,
        previousFraction: Float, fraction: Float
    ): Boolean = identity != null && identity == previousIdentity &&
        previousFraction >= 0f && previousFraction != fraction
}
