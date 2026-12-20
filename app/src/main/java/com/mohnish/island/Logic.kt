package com.mohnish.island

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure, Android-free decision logic for the island shell. Everything here is
 * JVM-unit-testable (see app/src/test). The audits traced the v4.0.1 failures
 * to logic buried inside Android/Compose callbacks; v4.1 keeps the decisions
 * here and the Android code as a thin adapter.
 */

// ---------------------------------------------------------------------------
// Window type / flags (INTERACTION-AUDIT P0, REA A3/C1)
// ---------------------------------------------------------------------------

object WindowSpec {
    const val TYPE_ACCESSIBILITY_OVERLAY = 2032
    const val TYPE_APPLICATION_OVERLAY = 2038

    // WindowManager.LayoutParams flag values (mirrored for pure tests).
    const val FLAG_DIM_BEHIND = 0x00000002
    const val FLAG_BLUR_BEHIND = 0x00000004
    const val FLAG_NOT_FOCUSABLE = 0x00000008
    const val FLAG_NOT_TOUCHABLE = 0x00000010
    const val FLAG_NOT_TOUCH_MODAL = 0x00000020
    const val FLAG_LAYOUT_IN_SCREEN = 0x00000100
    const val FLAG_WATCH_OUTSIDE_TOUCH = 0x00040000

    /** Visual window, collapsed: fullscreen, never touches (REA 280). */
    const val VISUAL_COLLAPSED_FLAGS =
        FLAG_LAYOUT_IN_SCREEN or FLAG_NOT_TOUCHABLE or FLAG_NOT_FOCUSABLE // 280

    /** Pill touch-rect window (spec 262440). */
    const val TOUCH_FLAGS =
        FLAG_WATCH_OUTSIDE_TOUCH or FLAG_LAYOUT_IN_SCREEN or
            FLAG_NOT_TOUCH_MODAL or FLAG_NOT_FOCUSABLE // 262440

    /** Visual window, expanded: dim+blur; focusable only for inline reply. */
    fun visualExpandedFlags(progress: Float, sdk: Int, replying: Boolean): Int {
        var flags = FLAG_LAYOUT_IN_SCREEN
        if (!replying) flags = flags or FLAG_NOT_FOCUSABLE
        if (progress > 0.001f && sdk >= 31) {
            flags = flags or FLAG_BLUR_BEHIND or FLAG_DIM_BEHIND
        }
        return flags
    }

    /**
     * 2032-first: an application-overlay pill sitting in the status-bar band
     * loses every touch to SystemUI (v4.0.1 tap/swipe-dead root cause).
     * 2038 is only a visibility fallback when accessibility is unbound.
     */
    fun preferredType(accessibilityBound: Boolean, canDrawOverlays: Boolean): Int? = when {
        accessibilityBound -> TYPE_ACCESSIBILITY_OVERLAY
        canDrawOverlays -> TYPE_APPLICATION_OVERLAY
        else -> null
    }

    /** LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS (3) on API 30+, SHORT_EDGES (1) below. */
    fun cutoutMode(sdk: Int): Int = if (sdk >= 30) 3 else 1
}

// ---------------------------------------------------------------------------
// Accessibility granted-vs-bound (v4.1.1: owner had Accessibility Granted
// yet the shell sat on the application-overlay fallback with tap/swipe
// dead, and the diagnostic wrongly told him to enable what was granted)
// ---------------------------------------------------------------------------

object AccessibilityParse {
    /**
     * Parse Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES properly.
     * Entries are colon-separated flattened ComponentNames; the class part
     * may be relative (".FooService") or fully qualified, and OEM builds
     * vary. Substring matching (v4.1.0) can false-positive on another
     * package whose name merely contains ours.
     */
    fun isEnabled(flat: String?, packageName: String, className: String): Boolean {
        if (flat.isNullOrBlank()) return false
        return flat.split(':').any { entry ->
            val trimmed = entry.trim()
            val slash = trimmed.indexOf('/')
            if (slash <= 0) return@any false
            val pkg = trimmed.substring(0, slash)
            var cls = trimmed.substring(slash + 1)
            if (cls.startsWith(".")) cls = pkg + cls
            pkg == packageName && cls == className
        }
    }
}

enum class OverlayStatus {
    /** 2032 window live: pill tap/swipe works. */
    ACCESSIBILITY_OVERLAY,
    /** Granted in Settings but service instance not connected (ColorOS
     *  killed/never rebound it): fallback window, tap/swipe dead. */
    GRANTED_NOT_BOUND,
    /** Service connected but the 2032 addView failed; fallback in use. */
    BOUND_UPGRADE_FAILED,
    /** Accessibility not granted; fallback window in use. */
    NOT_GRANTED,
    /** No window attached at all. */
    NOT_ATTACHED
}

object OverlayStatusLogic {
    fun status(
        windowTypeUsed: Int?,
        accessibilityGranted: Boolean,
        accessibilityBound: Boolean,
        upgradeError: String?
    ): OverlayStatus = when {
        windowTypeUsed == WindowSpec.TYPE_ACCESSIBILITY_OVERLAY ->
            OverlayStatus.ACCESSIBILITY_OVERLAY
        windowTypeUsed == null -> OverlayStatus.NOT_ATTACHED
        accessibilityBound -> OverlayStatus.BOUND_UPGRADE_FAILED
        accessibilityGranted -> OverlayStatus.GRANTED_NOT_BOUND
        else -> OverlayStatus.NOT_GRANTED
    }

    /** Owner-facing diagnostic. Never tells him to enable what is granted. */
    fun diagnostic(
        windowTypeUsed: Int?,
        accessibilityGranted: Boolean,
        accessibilityBound: Boolean,
        upgradeError: String?,
        lastAttachError: String?
    ): String = when (
        status(windowTypeUsed, accessibilityGranted, accessibilityBound, upgradeError)
    ) {
        OverlayStatus.ACCESSIBILITY_OVERLAY ->
            "Island window attached (accessibility overlay) — pill tap/swipe active"
        OverlayStatus.GRANTED_NOT_BOUND ->
            "Island window attached (application overlay) — Accessibility is " +
                "granted but the service is not connected, so pill tap/swipe " +
                "is off. Tap here, then turn Accessibility off and on again."
        OverlayStatus.BOUND_UPGRADE_FAILED ->
            "Island window attached (application overlay) — Accessibility " +
                "service is connected but its window failed" +
                (upgradeError?.let { " ($it)" } ?: "") +
                "; retrying automatically. Pill tap/swipe may be off until it succeeds."
        OverlayStatus.NOT_GRANTED ->
            "Island window attached (application overlay) — enable " +
                "Accessibility for pill tap/swipe"
        OverlayStatus.NOT_ATTACHED ->
            if (lastAttachError != null) "Island window FAILED: $lastAttachError"
            else "Island window not attached yet"
    }
}

// ---------------------------------------------------------------------------
// Pill gesture machine (INTERACTION-AUDIT P1-7, spec tap/long-press/swipe)
// ---------------------------------------------------------------------------

sealed interface GestureEffect {
    data object None : GestureEffect
    data class DragOffset(val offsetPx: Float) : GestureEffect
    data object Tap : GestureEffect
    data object LongPress : GestureEffect
    /** direction +1 = next card (swipe left), -1 = previous (swipe right). */
    data class Swap(val direction: Int) : GestureEffect
    /** Spring the pill back; [tapAfter] = sub-threshold swipe counts as tap. */
    data class SpringBack(val tapAfter: Boolean) : GestureEffect
}

/**
 * Unified tap / long-press / swipe-swap reducer. One detector, no restarts:
 * the touch window feeds raw MotionEvents; card-count/capsule are read at
 * release time, so a card arriving mid-gesture cannot cancel the gesture.
 */
class PillGestureReducer(
    private val pillWidthPx: () -> Float,
    private val touchSlopPx: Float,
    private val tapMovePx: Float,
    private val longPressMs: Long = 400L
) {
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var isDown = false
    private var dragging = false
    private var longPressed = false
    private var rawDx = 0f

    val isDragging: Boolean get() = dragging

    fun onDown(x: Float, y: Float, timeMs: Long): GestureEffect {
        downX = x; downY = y; downTime = timeMs
        isDown = true; dragging = false; longPressed = false; rawDx = 0f
        return GestureEffect.None
    }

    fun onMove(x: Float, y: Float): GestureEffect {
        if (!isDown || longPressed) return GestureEffect.None
        val dx = x - downX
        val dy = y - downY
        if (!dragging && abs(dx) > touchSlopPx && abs(dx) > abs(dy)) {
            dragging = true
        }
        if (!dragging) return GestureEffect.None
        rawDx = dx
        // Study §5: resisted offset capped at 18dp (rubber-band),
        // not a follow-the-finger slide. Cap scales with pill width
        // so calibration keeps the same feel (18/136 of width).
        val capPx = pillWidthPx() * (AnimTokens.PILL_DRAG_CAP_DP / 136f)
        return GestureEffect.DragOffset(cappedResistedOffset(dx, capPx))
    }

    /** Called by the view's long-press timer; fires only for a still press. */
    fun onLongPressTimeout(x: Float, y: Float): GestureEffect {
        if (!isDown || dragging || longPressed) return GestureEffect.None
        val dist = sqrt((x - downX) * (x - downX) + (y - downY) * (y - downY))
        if (dist > tapMovePx) return GestureEffect.None
        longPressed = true
        return GestureEffect.LongPress
    }

    fun onUp(x: Float, y: Float, timeMs: Long, cardCount: Int, capsuleShowing: Boolean): GestureEffect {
        if (!isDown) return GestureEffect.None
        isDown = false
        if (longPressed) return GestureEffect.None
        if (dragging) {
            dragging = false
            val threshold = max(pillWidthPx() * 0.22f, 28f)
            return when {
                abs(rawDx) >= threshold && cardCount > 1 && !capsuleShowing ->
                    GestureEffect.Swap(if (rawDx < 0) 1 else -1)
                abs(rawDx) >= threshold -> GestureEffect.SpringBack(tapAfter = false)
                else -> GestureEffect.SpringBack(tapAfter = true) // spec: = tap
            }
        }
        val dist = sqrt((x - downX) * (x - downX) + (y - downY) * (y - downY))
        return if (timeMs - downTime < longPressMs && dist <= tapMovePx) {
            GestureEffect.Tap
        } else {
            GestureEffect.None
        }
    }

    fun onCancel(): GestureEffect {
        val wasDragging = dragging
        isDown = false; dragging = false
        return if (wasDragging) GestureEffect.SpringBack(tapAfter = false)
        else GestureEffect.None
    }

    companion object {
        /** Spec resistance: 0.26*W asymptote, 0.75*W knee. */
        fun resistedOffset(rawDx: Float, pillWidthPx: Float): Float {
            if (pillWidthPx <= 0f) return 0f
            return 0.26f * pillWidthPx *
                (1f - 1f / (abs(rawDx) / (0.75f * pillWidthPx) + 1f)) * sign(rawDx)
        }

        /**
         * Rubber-band with an absolute cap (ANIMATION-STUDY §5/§6):
         * collapsed pill drag caps at 18dp, expanded status-card
         * rubber-band at 24dp. Same knee shape as [resistedOffset]
         * (knee/cap ratio 0.75/0.26), asymptote = [capPx].
         */
        fun cappedResistedOffset(rawDx: Float, capPx: Float): Float {
            if (capPx <= 0f) return 0f
            val knee = capPx * (0.75f / 0.26f)
            return capPx * (1f - 1f / (abs(rawDx) / knee + 1f)) * sign(rawDx)
        }
    }
}

// ---------------------------------------------------------------------------
// Battery / charging gate (INTERACTION-AUDIT Bug 3)
// ---------------------------------------------------------------------------

data class BatteryDecision(
    val isCharging: Boolean,
    val chargeCount: Int,
    val showCard: Boolean
)

object BatteryGate {
    /**
     * The POWER_CONNECTED broadcast IS the plug signal: forcePlug forces
     * charging=true even if the sticky BATTERY_CHANGED still says plugged=0
     * (the "pill appeared late" race). Symmetric for disconnect. First
     * observation already-charging seeds the gate open (deliberate deviation
     * from the reference chargeCount=-1 quirk — owner expects the pill).
     */
    fun decide(
        wasCharging: Boolean?,
        chargeCount: Int,
        plugged: Boolean,
        statusChargingOrFull: Boolean,
        forcePlug: Boolean,
        forceUnplug: Boolean,
        integrationEnabled: Boolean
    ): BatteryDecision {
        val isCharging = when {
            forcePlug -> true
            forceUnplug -> false
            else -> plugged || statusChargingOrFull
        }
        var count = chargeCount
        if (isCharging) {
            count = when {
                count < 0 -> 0 // forcePlug or first-observation seed
                wasCharging == false -> count + 1
                else -> count
            }
        }
        return BatteryDecision(
            isCharging = isCharging,
            chargeCount = count,
            showCard = integrationEnabled && isCharging && count >= 0
        )
    }
}

// ---------------------------------------------------------------------------
// Preview expiry tokens (ANIMATION-RELIABILITY-AUDIT §1)
// ---------------------------------------------------------------------------

/** Generation tokens so re-tapping a preview cannot be killed by an old timer. */
class PreviewTokens {
    private val generations = mutableMapOf<String, Int>()

    fun next(id: String): Int {
        val gen = (generations[id] ?: 0) + 1
        generations[id] = gen
        return gen
    }

    fun isCurrent(id: String, token: Int): Boolean = generations[id] == token

    fun invalidate(id: String) {
        generations[id] = (generations[id] ?: 0) + 1
    }
}

// ---------------------------------------------------------------------------
// Geometry (PERSISTENCE-AUDIT §3, STYLE-AUDIT P0-2, owner bug 11)
// ---------------------------------------------------------------------------

object IslandGeometry {
    // Owner rule v4.2.2: EVERY collapsed pill one fixed size, all
    // types and capsules, idle included. Calibration delta applies
    // uniformly, so it cannot break uniformity.
    const val PILL_WIDTH_DP = 136f
    const val PILL_HEIGHT_DP = 41f
    const val CARD_RADIUS_DP = 38f       // REA 42; 2026-12-14 Expressive frame ≈37-42dp
    const val STACK_GAP_DP = 14f      // 2026-12-14 frames: 18-24px gap ≈10-14dp
    const val TOUCH_MARGIN_DP = 44f      // drag travel room inside touch window

    fun pillWidthDp(calibWidth: Float, screenWidthDp: Float): Float =
        (PILL_WIDTH_DP + calibWidth).coerceIn(84f, max(84f, screenWidthDp - 16f))

    fun pillHeightDp(calibHeight: Float): Float =
        (PILL_HEIGHT_DP + calibHeight).coerceIn(32f, 64f)

    /** Centre X: cutout centre wins; horizontal offset clamped on-screen (REA A5). */
    fun pillCentreXD(
        alignment: String,
        screenWidthDp: Float,
        pillWidthDp: Float,
        cutoutCentreXD: Float?,
        calibHorizontal: Float
    ): Float {
        val base = when (alignment) {
            "left" -> screenWidthDp * 0.18f
            "right" -> screenWidthDp * 0.82f
            else -> screenWidthDp / 2f // Expressive pill centre = screen centre (2026-12-14); cutout centre shifted ours right
        }
        val maxOffset = max(0f, (screenWidthDp - pillWidthDp) / 2f - 8f)
        return (base + calibHorizontal.coerceIn(-maxOffset, maxOffset))
            .coerceIn(pillWidthDp / 2f + 4f, screenWidthDp - pillWidthDp / 2f - 4f)
    }

    /** Pill top centres the pill on the cutout when one is known. */
    fun pillTopDp(
        cutoutCentreYD: Float?,
        pillHeightDp: Float,
        calibVertical: Float,
        statusBarDp: Float
    ): Float {
        val base = if (cutoutCentreYD != null) {
            cutoutCentreYD - pillHeightDp / 2f
        } else {
            max(6f, statusBarDp / 2f - pillHeightDp / 2f)
        }
        return (base + calibVertical).coerceIn(2f, statusBarDp + 24f)
    }

    fun expandedWidthDp(screenWidthDp: Float): Float =
        (screenWidthDp - 16f).coerceIn(320f, 384f)

    /** Expanded stack top: below status bar AND cutout by default. */
    fun expandedTopDp(
        belowStatus: Boolean,
        statusBarDp: Float,
        cutoutBottomDp: Float,
        calibVertical: Float,
        pillTopDp: Float
    ): Float {
        if (!belowStatus) return pillTopDp
        val inset = max(statusBarDp, cutoutBottomDp)
        return inset + 8f + max(0f, calibVertical)
    }
}

// ---------------------------------------------------------------------------
// Morph content alpha + liquid + curly ring (ANIMATION audit §2/§3, bug 10)
// ---------------------------------------------------------------------------

object MorphMath {
    /** Geometry progress with overshoot allowed through (no plateau jiggle). */
    fun geometryT(s: Float): Float = s.coerceIn(-0.03f, 1.03f)

    /**
     * Content alpha window (ANIMATION-STUDY §3, frame-measured):
     * shell first, content last. Expand: content starts at 45% of
     * the 300ms morph (135ms, shell ~full), full at 92% (276ms).
     * Collapse: content gone below s=0.30, i.e. in the first
     * ~150ms of the 220ms shrink. No hard swap, no overshoot.
     */
    fun contentAlpha(s: Float, expanding: Boolean): Float = if (expanding) {
        ((s - 0.45f) / 0.47f).coerceIn(0f, 1f)
    } else {
        ((s - 0.30f) / 0.35f).coerceIn(0f, 1f)
    }

    /** Shell tint/liquid layer alpha during expand (study §3):
     *  colour is inside the growing shell before any text. */
    fun shellTintAlpha(s: Float): Float =
        ((s - 0.25f) / 0.40f).coerceIn(0f, 1f)

    /** Pill content alpha: visible collapsed, gone by s=0.12 on expand
     *  (Shorts: pill content gone in the first frame or two). */
    fun pillAlpha(s: Float): Float = (1f - (s / 0.12f)).coerceIn(0f, 1f)

    /** Charging liquid surface as fraction of card height from the top. */
    fun liquidSurfaceFraction(levelFraction: Float): Float =
        1f - (0.18f + 0.72f * levelFraction.coerceIn(0f, 1f))

    /** Scalloped ("curly") ring radius at [angleRad]; 8 lobes per reference. */
    fun curlyRadius(baseR: Float, amp: Float, lobes: Int, angleRad: Float, phase: Float): Float =
        baseR + amp * sin(angleRad * lobes + phase)

    /** Dim/blur quantisation so window updates coalesce (REA Δ≥0.008). */
    fun quantiseProgress(s: Float): Float = (s.coerceIn(0f, 1f) * 100f).toInt() / 100f

    fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}

// ---------------------------------------------------------------------------
// Pill persistence policy (owner locked rule, re-confirmed v4.2.19:
// a paused Spotify pill vanished after 5-6s). Display/auto-hide timers
// apply ONLY to transient notification pills (owner 5s) and quick
// alerts / capsule events (2s). LIVE pills NEVER auto-hide — paused
// media included — they persist until dismiss / session end / task
// finish / notification removal:
// order tracking, upload/download progress, charging, media playing,
// navigation, timer/stopwatch, recording, call, sports, flashlight on.
// ---------------------------------------------------------------------------

object PillPersistence {
    /** Types that are live status by nature: never auto-hide. */
    fun isStatusType(typeKey: String): Boolean = typeKey in setOf(
        "media", "navigation", "clock", "charging", "sports_score",
        "voice_recorder", "progress_indication", "flashlight", "screen_recording",
        "app_uninstalled"
    )

    /**
     * May the notification auto-hide timer remove this card?
     * Only a non-ongoing generic notification. Ongoing notifications
     * (Zomato tracking, WhatsApp upload, foreground-service status)
     * persist until the notification itself is removed.
     */
    fun autoHideAllowed(
        typeKey: String, isOngoing: Boolean, isPreview: Boolean,
        isCall: Boolean = false
    ): Boolean =
        !isPreview && !isOngoing && !isCall && !isStatusType(typeKey)
}

// ---------------------------------------------------------------------------
// v4.2.0 (2026-12-14): structural status/notification separation.
// Owner bug every build: a WhatsApp notification arriving while a status
// pill (charging) was active made ALL pills vanish. Root-cause report
// (compare-2026-12-14/BUG-ROOT-CAUSE.md) proved the window/gate layer was
// the vanish path, but the state model is now split so the owner's rule
// is structural: transient notifications live in their own store, the
// display-time timer can only ever touch that store, and expiry/removal
// falls back to the highest-priority status activity.
// ---------------------------------------------------------------------------

object ActivityStores {
    enum class Store { STATUS, NOTIFICATION }

    /**
     * Which store a card belongs in. Status = synthetic/live sources
     * (charging, media, flashlight, volume/brightness/widget sheets) plus
     * notification-backed status (clock, voice, nav, progress, sports)
     * plus ongoing generic notifications (order tracking, upload, call).
     * Only transient generic notifications land in the notification store,
     * and only that store has a display-time timer.
     */
    fun storeFor(
        typeKey: String, isOngoing: Boolean, isCall: Boolean = false
    ): Store = when {
        PillPersistence.isStatusType(typeKey) -> Store.STATUS
        typeKey in setOf("volume", "brightness", "widget") -> Store.STATUS
        // Call cards are GRAVL-typed; a call is live status even if a
        // dialer posts it without the ongoing flag (v4.2.19 audit).
        isCall -> Store.STATUS
        typeKey == "gravl" && isOngoing -> Store.STATUS
        else -> Store.NOTIFICATION
    }

    /** Insert into the owning store; remove from the other (reclassify). */
    fun <T> upsert(
        status: Map<String, T>, notification: Map<String, T>,
        id: String, value: T, store: Store
    ): Pair<Map<String, T>, Map<String, T>> = when (store) {
        Store.STATUS -> (status + (id to value)) to (notification - id)
        Store.NOTIFICATION -> (status - id) to (notification + (id to value))
    }

    /**
     * Display-time expiry. Takes ONLY the notification store: there is no
     * reference to the status store here, so a timer can never remove a
     * charging/recording/stopwatch/music/upload/order pill, even by bug.
     */
    fun <T> expireNotification(
        notification: Map<String, T>, id: String
    ): Map<String, T> = notification - id

    /**
     * Current-pill fallback after removal/expiry: highest-priority status
     * activity first (charging resurfaces), then notifications.
     * Ids must be passed in priority order.
     */
    fun fallbackId(
        statusIdsByPriority: List<String>,
        notificationIdsByPriority: List<String>
    ): String? = statusIdsByPriority.firstOrNull()
        ?: notificationIdsByPriority.firstOrNull()
}

// ---------------------------------------------------------------------------
// Panel-avoidance gate (root cause 2): one matching window event used to
// hide the island until the NEXT window event, which on an idle home
// screen may not come for a long time. Now auto-clears after 3s unless
// re-asserted, and the keyword match is fixed (class names contain no
// spaces, so "screen recording" could never match).
// ---------------------------------------------------------------------------

/**
 * Per-orientation visibility (v4.2.20): the calibration profile's
 * enabled toggle is the island on/off switch for that orientation
 * (Expressive gate: shown only if calibration enabled for the
 * current orientation). Owner turned Landscape/Unfolded off and
 * the pill still showed sideways in YouTube fullscreen because
 * enabled=false only reset calibration to defaults, never hid.
 */
object OrientationGate {
    /** Foldable unfolded screens report smallest width >= 600dp. */
    fun profile(landscape: Boolean, smallestWidthDp: Int): String {
        val unfolded = smallestWidthDp >= 600
        return when {
            unfolded && landscape -> "unfolded_landscape"
            unfolded -> "unfolded_portrait"
            landscape -> "landscape"
            else -> "portrait"
        }
    }

    fun hidden(profileEnabled: Boolean): Boolean = !profileEnabled
}

/**
 * Notification display time (v4.2.20): slider 1-10s, plus one
 * extra stop at the end = until dismissed (stored 0), like
 * dynamicSpot. Default unchanged (5s). Never = no auto-hide
 * timer at all; swipe-dismiss/tombstone rules untouched.
 */
object NotifDisplayLogic {
    const val NEVER_SECONDS = 0
    const val SLIDER_MAX = 11 // 11th stop = until dismissed

    fun isNever(seconds: Int): Boolean = seconds <= 0
    fun sliderPosition(seconds: Int): Int =
        if (isNever(seconds)) SLIDER_MAX else seconds.coerceIn(1, 10)
    fun secondsForSlider(position: Int): Int =
        if (position >= SLIDER_MAX) NEVER_SECONDS
        else position.coerceIn(1, 10)
    fun label(seconds: Int): String =
        if (isNever(seconds)) "Until dismissed" else "${seconds}s"
    /** Steal-guard window: a never-hide pill is always fresh. */
    fun displayMs(seconds: Int): Long =
        if (isNever(seconds)) Long.MAX_VALUE else seconds * 1000L
}

object PanelGate {
    const val TIMEOUT_MS = 3000L

    /** Normalise: lowercase, strip non-alphanumerics ("Screen Recording" -> "screenrecording"). */
    fun normalise(s: String?): String =
        (s ?: "").lowercase().filter { it.isLetterOrDigit() }

    fun isPanelWindow(className: String?, texts: List<String?> = emptyList()): Boolean {
        val haystacks = (listOf(className) + texts).map { normalise(it) }
        // v4.2.19: the system volume panel must NOT hide the
        // island — pressing volume keys made a live pill vanish
        // until the panel closed. Only screen-recording controls
        // still avoid. No bare "recordingcontrols": a voice
        // recorder window must not hide the pill either.
        val keywords = listOf("screenrecording")
        return haystacks.any { h -> keywords.any { h.contains(it) } }
    }

    /** Volume-panel window (diag only; never gates visibility). */
    fun isVolumePanelWindow(
        className: String?, texts: List<String?> = emptyList()
    ): Boolean {
        val haystacks = (listOf(className) + texts).map { normalise(it) }
        return haystacks.any { it.contains("volume") }
    }

    /** Gate is active only within the timeout of its last assertion. */
    fun isActive(setAtMs: Long, nowMs: Long, timeoutMs: Long = TIMEOUT_MS): Boolean =
        setAtMs > 0 && nowMs - setAtMs < timeoutMs
}

// ---------------------------------------------------------------------------
// Window attach decision (root cause 1): an accessibility unbind removes
// TYPE_ACCESSIBILITY_OVERLAY windows; the old attach() early-returned on
// stale non-null view refs (or returned with them still set when no
// overlay permission remained), so the island never came back.
// ---------------------------------------------------------------------------

object AttachLogic {
    enum class Decision { REUSE, RECREATE, CLEAR_AND_WAIT }

    fun decide(
        hasView: Boolean,
        viewAttached: Boolean,
        preferredType: Int?,
        windowTypeUsed: Int?,
        forceRecreate: Boolean
    ): Decision = when {
        // No legal window type: clear stale refs, wait for a permission/
        // bind change (the poller keeps retrying). Never keep dead refs.
        preferredType == null -> Decision.CLEAR_AND_WAIT
        // Stale view the system already removed: recreate, never reuse.
        hasView && !viewAttached -> Decision.RECREATE
        forceRecreate -> Decision.RECREATE
        hasView && windowTypeUsed == preferredType -> Decision.REUSE
        else -> Decision.RECREATE
    }
}

// ---------------------------------------------------------------------------
// Expanded stack layout (2026-12-14): tapped/shown activity full-size on
// top, others below FULL height (Expressive keeps charging full with
// recording/stopwatch below full). Condensed only beyond 3 cards or when
// the stack would exceed the height cap (condense from the bottom up,
// top card always full).
// ---------------------------------------------------------------------------

object StackLayout {
    fun condensedFlags(
        fullHeightsDp: List<Int>,
        condensedHeightsDp: List<Int>,
        capDp: Float,
        gapDp: Float
    ): List<Boolean> {
        // v4.2.4 (FIX424-STACK-SCROLL §2.2): no cap-driven or
        // index-driven condensing. Every card full height; overflow
        // scrolls inside the 70% viewport.
        @Suppress("UNUSED_EXPRESSION") condensedHeightsDp
        @Suppress("UNUSED_EXPRESSION") capDp
        @Suppress("UNUSED_EXPRESSION") gapDp
        return List(fullHeightsDp.size) { false }
    }
}

// ---------------------------------------------------------------------------
// Clock formatting: stopwatch is always HH:MM:SS (Expressive expanded
// card 00:00:08; ours showed MM:SS). Collapsed pill stays compact MM:SS.
// ---------------------------------------------------------------------------

object ClockFormat {
    fun hms(totalSeconds: Long): String {
        val s = totalSeconds.coerceAtLeast(0)
        return "%02d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60)
    }

    /** "04:05" -> "00:04:05"; "1:02:03" -> "01:02:03". Blank/junk
     *  never renders blank (v4.2.2 D1): falls back to 00:00:00. */
    fun normaliseHms(text: String): String {
        val parts = text.trim().split(":")
        if (parts.size !in 2..3 || parts.any { it.isEmpty() || !it.all { c -> c.isDigit() } }) {
            return "00:00:00"
        }
        val nums = parts.map { it.toLong() }
        val total = if (nums.size == 3) {
            nums[0] * 3600 + nums[1] * 60 + nums[2]
        } else {
            nums[0] * 60 + nums[1]
        }
        return hms(total)
    }
}

// ---------------------------------------------------------------------------
// Charging pill perimeter arc: fraction of the stadium perimeter drawn,
// starting top-centre, clockwise (Expressive: 77% battery = 77% of the
// perimeter, gap in the top-left quadrant).
// ---------------------------------------------------------------------------

object PerimeterArc {
    fun fraction(percent: Int): Float = (percent.coerceIn(0, 100)) / 100f
}

// ---------------------------------------------------------------------------
// Charging colours (REA addendum 2026-12-14 exact hexes; v4.2.2 owner
// rule: ONE band palette for pill arc/bolt AND card liquid, so the
// two can never disagree — the old continuous card lerp was yellow
// at 54% while the pill was green).
// ARGB ints keep this JVM-testable without Compose/Android colour types.
// ---------------------------------------------------------------------------

object ChargingColours {
    data class LiquidPalette(val main: Int, val topGlow: Int, val deep: Int)

    /** One palette per band for pill AND card (owner rule v4.2.2):
     *  <20 red, 20-50 amber, >50 green. main == pill tint exactly;
     *  glow/deep are the REA liquid shades at that band's stop. */
    fun bandPalette(percent: Int): LiquidPalette {
        val p = percent.coerceIn(0, 100)
        return when {
            p < 20 ->
                LiquidPalette(0xFFFF2D55.toInt(), 0xFFFF5252.toInt(), 0xFF8E0000.toInt())
            p <= 50 ->
                LiquidPalette(0xFFFFC107.toInt(), 0xFFFFD54F.toInt(), 0xFFE65100.toInt())
            else ->
                // Liquid lime stops (study): surface #C1D382 -> deep
                // #626C2A; pill/main stays the locked band green.
                LiquidPalette(0xFF22E570.toInt(), 0xFFC1D382.toInt(), 0xFF626C2A.toInt())
        }
    }

    fun pillTintArgb(percent: Int): Int = bandPalette(percent).main
    fun liquidPalette(percent: Int): LiquidPalette = bandPalette(percent)
}


// ---------------------------------------------------------------------------
// Swipe-swap rotation (v4.2.1): rotate over the STABLE priority list
// (IslandUiState.cards), never over orderedCards — that list re-centres
// on the current card, so indexing it by direction always jumps to the
// highest/lowest-priority non-current card and 3+ pills ping-pong
// between two of them (charging unreachable behind music+torch).
// ---------------------------------------------------------------------------

object PillRotation {
    /**
     * Next pill id when swiping [direction] (+1 next / swipe-left,
     * -1 previous / swipe-right) through [rotationIds] in stable
     * priority order. Wraps at both ends; every id is reachable by
     * repeated same-direction swipes.
     *
     * - Empty list -> null. Single id -> itself. Direction 0 -> current.
     * - [currentId] missing/null (stale): enter the rotation at the
     *   first id for +1, the last for -1.
     */
    fun nextId(rotationIds: List<String>, currentId: String?, direction: Int): String? {
        if (rotationIds.isEmpty()) return null
        if (rotationIds.size == 1 || direction == 0) {
            return currentId?.takeIf { it in rotationIds } ?: rotationIds.first()
        }
        val step = if (direction > 0) 1 else -1
        val idx = rotationIds.indexOf(currentId)
        if (idx < 0) return if (step > 0) rotationIds.first() else rotationIds.last()
        return rotationIds[(idx + step).mod(rotationIds.size)]
    }
}

// ---------------------------------------------------------------------------
// Torch strength mapping (v4.2.1): hardware levels are integers
// 1..maxLevel; 0 does not exist and must never be sent (slider far
// left = dimmest ON, off is the power button only). Displayed percent
// always equals a real level (max=4 -> 25/50/75/100), never a fake
// continuous percent the LED is not actually at.
// ---------------------------------------------------------------------------

object TorchLevels {
    /** Slider fraction -> level, ceil so any position maps to >= 1. */
    fun levelForFraction(fraction: Float, maxLevel: Int): Int {
        val max = maxLevel.coerceAtLeast(1)
        return kotlin.math.ceil(fraction.coerceIn(0f, 1f) * max)
            .toInt().coerceIn(1, max)
    }

    /** Level -> displayed percent (round(level * 100 / max)). */
    fun percentForLevel(level: Int, maxLevel: Int): Int {
        val max = maxLevel.coerceAtLeast(1)
        return kotlin.math.round(level.coerceIn(1, max) * 100f / max).toInt()
    }

    /** Level -> slider fraction. */
    fun fractionForLevel(level: Int, maxLevel: Int): Float {
        val max = maxLevel.coerceAtLeast(1)
        return level.coerceIn(1, max).toFloat() / max
    }
}

// ---------------------------------------------------------------------------
// Generic-notification gate (v4.2.1 second pass): notifications default
// ON for all apps when the user never chose; any explicit stored choice
// (OFF, a picked set, even picked-none) is respected exactly. Pure so
// the migration buckets are unit-tested, not phone-discovered.
// ---------------------------------------------------------------------------

object NotificationGate {
    /** Unconfigured allowlist = every app; configured = member only. */
    fun appAllowed(configured: Boolean, allowed: Set<String>, pkg: String): Boolean =
        !configured || pkg in allowed

    /**
     * Picker toggle. From unconfigured (all shown selected) the first
     * toggle materialises the full installed set, then flips [pkg] —
     * so turning one app off yields all-but-one, now configured.
     */
    fun materialiseToggle(
        configured: Boolean,
        current: Set<String>,
        allInstalled: Collection<String>,
        pkg: String
    ): Set<String> {
        val base = if (configured) current.toMutableSet()
        else allInstalled.toMutableSet()
        if (pkg in base) base.remove(pkg) else base.add(pkg)
        return base
    }

    /**
     * Enable/disable-all from any state. From unconfigured all-on,
     * disable-all ends empty-but-configured (none allowed, respected);
     * from configured-empty, enable-all adds every installed app.
     */
    fun setAll(
        configured: Boolean,
        current: Set<String>,
        allInstalled: Collection<String>,
        enable: Boolean
    ): Set<String> = if (enable) {
        (if (configured) current else emptySet()) + allInstalled
    } else {
        emptySet()
    }

    data class Importance(val value: Int, val source: String)

    /**
     * Ranking fallback: a missing ranking entry leaves importance at
     * IMPORTANCE_UNSPECIFIED (-1000), which must not read as silent.
     * Fall back to the channel importance (0..5), else DEFAULT (3).
     */
    fun importance(
        rankingFound: Boolean,
        rankingImportance: Int,
        channelImportance: Int?
    ): Importance = when {
        rankingFound && rankingImportance != -1000 ->
            Importance(rankingImportance, "ranking")
        channelImportance != null && channelImportance in 0..5 ->
            Importance(channelImportance, "channel")
        else -> Importance(3, "default")
    }

    /**
     * One decision for a generic candidate: "shown" or the filter
     * reason, in gate order. Every return path in the listener logs
     * exactly one decision line built from this.
     */
    fun decision(
        notificationsEnabled: Boolean,
        gravlEnabled: Boolean,
        appsConfigured: Boolean,
        allowedApps: Set<String>,
        pkg: String,
        groupSummary: Boolean,
        ambient: Boolean,
        importance: Int,
        ongoingService: Boolean,
        freshOk: Boolean = true,
        freshReason: String = "stale_event"
    ): String = when {
        !notificationsEnabled -> "notifications_off"
        !gravlEnabled -> "gravl_off"
        !appAllowed(appsConfigured, allowedApps, pkg) -> "app_not_allowed"
        groupSummary -> "group_summary"
        ambient -> "ambient"
        importance < 3 -> "importance_$importance"
        ongoingService -> "ongoing_service"
        !freshOk -> "fresh:$freshReason"
        else -> "shown"
    }
}

// ---------------------------------------------------------------------------
// Hide phone banners (heads_up_notifications_enabled) state decisions.
// Desired vs applied are separate; restore only what we applied, and
// never stomp a value someone else set (externally blocked stays).
// ---------------------------------------------------------------------------

object HeadsUpLogic {
    fun desired(master: Boolean, notifications: Boolean, block: Boolean): Boolean =
        master && notifications && block

    enum class Apply { WRITE_ZERO, ALREADY_OURS, EXTERNALLY_BLOCKED }
    enum class Restore { RESTORE_ORIGINAL, NOT_OURS, CHANGED_UNDER_US }

    /** current: null = unset (effective 1). */
    fun applyDecision(current: Int?, appliedByUs: Boolean): Apply = when {
        current == 0 && appliedByUs -> Apply.ALREADY_OURS
        current == 0 -> Apply.EXTERNALLY_BLOCKED
        else -> Apply.WRITE_ZERO
    }

    fun restoreDecision(current: Int?, appliedByUs: Boolean): Restore = when {
        !appliedByUs -> Restore.NOT_OURS
        current != 0 -> Restore.CHANGED_UNDER_US
        else -> Restore.RESTORE_ORIGINAL
    }

    enum class Reconcile { APPLY, RESTORE, DRIFT_REPAIR, WAIT, NONE }

    /**
     * v4.2.2: desired-but-unapplied is self-healing. Any anchor
     * (app start, Shizuku binder received, resume, heartbeat) may
     * reconcile; throttling only spaces repeated attempts.
     */
    fun reconcileDecision(
        desired: Boolean, appliedByUs: Boolean, current: Int?,
        mechanismAvailable: Boolean, msSinceLastAttempt: Long,
        throttleMs: Long, force: Boolean
    ): Reconcile {
        val throttled = !force && msSinceLastAttempt in 0 until throttleMs
        return when {
            desired && appliedByUs && current != 0 ->
                if (mechanismAvailable && !throttled) Reconcile.DRIFT_REPAIR
                else Reconcile.WAIT
            desired && current != 0 ->
                if (mechanismAvailable && !throttled) Reconcile.APPLY
                else Reconcile.WAIT
            !desired && appliedByUs ->
                if (mechanismAvailable && !throttled) Reconcile.RESTORE
                else Reconcile.WAIT
            else -> Reconcile.NONE
        }
    }
}


// ---------------------------------------------------------------------------
// v4.2.2 pure logic: swipe-dismiss, action matching, clock time,
// torch route ladder, banner reconcile/channel decisions.
// ---------------------------------------------------------------------------

object SwipeDismissLogic {
    // v4.2.3 (FIX423-SWIPE §5.1): lighter, still deliberate.
    const val THRESHOLD_FRACTION = 0.30f
    const val THRESHOLD_MAX_DP = 110f
    const val FLING_DP_PER_SEC = 650f
    const val FLING_MIN_DP = 32f

    fun thresholdDp(cardWidthDp: Float): Float =
        minOf(THRESHOLD_FRACTION * cardWidthDp, THRESHOLD_MAX_DP)

    enum class Release { DISMISS_LEFT, DISMISS_RIGHT, SPRING_BACK }

    fun decide(
        offsetDp: Float, velocityDpPerSec: Float,
        cardWidthDp: Float, dismissible: Boolean
    ): Release {
        if (!dismissible || cardWidthDp <= 0f || offsetDp.isNaN()) {
            return Release.SPRING_BACK
        }
        val a = abs(offsetDp)
        val v = velocityDpPerSec
        // Counter-fling cancels even past the distance threshold.
        if (abs(v) >= FLING_DP_PER_SEC && sign(v) != sign(offsetDp) && a > 0f) {
            return Release.SPRING_BACK
        }
        val byDistance = a >= thresholdDp(cardWidthDp) - 0.001f
        val byFling = abs(v) >= FLING_DP_PER_SEC && a >= FLING_MIN_DP &&
            sign(v) == sign(offsetDp)
        return if (byDistance || byFling) {
            if (offsetDp < 0f) Release.DISMISS_LEFT else Release.DISMISS_RIGHT
        } else Release.SPRING_BACK
    }

    fun dragAlpha(offsetDp: Float, cardWidthDp: Float): Float {
        if (cardWidthDp <= 0f) return 1f
        return 1f - 0.45f * (abs(offsetDp) / cardWidthDp).coerceIn(0f, 1f)
    }

    enum class DismissMode { CANCEL, HIDE, SPRING_BACK }

    /**
     * v4.2.3 (FIX423-SWIPE §2-§3): every notification-derived card
     * (carries sbnKey) dismisses — clearable cancels from the shade,
     * ongoing/non-clearable hides from the island only (tombstone
     * stops resurrection), calls hide-only. Own-source live status
     * (charging/music/torch/stopwatch — no sbnKey, clock) springs
     * back. Store membership no longer gates dismissal.
     * [replyingThisCard] narrows the old all-cards reply veto.
     */
    fun dismissMode(
        hasSbnKey: Boolean, isPreview: Boolean, typeKey: String,
        isCall: Boolean, clearable: Boolean,
        sheetOpen: Boolean, replyingThisCard: Boolean
    ): DismissMode = when {
        // v4.2.4: commit kind only. Gesture kind is CardGestureLogic:
        // live cards reveal ✕ (hide-only, never cancel), clearable
        // generic notifications direct-dismiss (cancel from shade).
        isPreview || sheetOpen || replyingThisCard -> DismissMode.SPRING_BACK
        typeKey in setOf("volume", "brightness", "widget") ->
            DismissMode.SPRING_BACK
        isCall -> DismissMode.HIDE
        typeKey in CardGestureLogic.LIVE_TYPES -> DismissMode.HIDE
        !hasSbnKey -> DismissMode.HIDE
        clearable -> DismissMode.CANCEL
        else -> DismissMode.HIDE
    }

    /** Down inside slider bounds (+pad) must not engage card drag. */
    fun downInsideSlider(
        downX: Float, downY: Float,
        left: Float, top: Float, right: Float, bottom: Float,
        pad: Float
    ): Boolean = downX in (left - pad)..(right + pad) &&
        downY in (top - pad)..(bottom + pad)

    /** Slider cards get no card-drag modifier at all (seek safety). */
    fun hasSlider(typeKey: String, torchSliderLive: Boolean): Boolean =
        typeKey in setOf("media", "volume", "brightness", "widget") ||
            (typeKey == "flashlight" && torchSliderLive)

    /** After dismissing, current = next below, else above, else null.
     *  Dismissing a non-current card leaves current unchanged. */
    fun nextCurrentId(
        orderedIds: List<String>, dismissedId: String, currentId: String?
    ): String? {
        if (dismissedId !in orderedIds) return currentId
        if (dismissedId != currentId) return currentId
        val idx = orderedIds.indexOf(dismissedId)
        return orderedIds.getOrNull(idx + 1) ?: orderedIds.getOrNull(idx - 1)
    }
}

/** Notification action classification: semantic action first
 *  (locale-proof), English label second. Semantic values mirror
 *  Notification.Action.SEMANTIC_ACTION_*: REPLY=1, MARK_AS_READ=2,
 *  MARK_AS_UNREAD=3, DELETE=4, ARCHIVE=5, MUTE=6, UNMUTE=7, THUMBS_UP=8,
 *  THUMBS_DOWN=9, CALL=10. */
object ActionMatch {
    enum class Kind {
        PAUSE, RESUME, RESET, LAP, STOP, DISMISS, ADD_MINUTE,
        ANSWER, DECLINE, REPLY, EXIT, DELETE, REROUTE, VIDEO, HANGUP,
        MUTE, UNMUTE, SPEAKER, HOLD, READ, ARCHIVE, OTHER
    }

    fun classify(
        label: String, semanticAction: Int = 0, iconName: String = ""
    ): Kind {
        when (semanticAction) {
            1 -> return Kind.REPLY
            2 -> return Kind.READ
            4 -> return Kind.DELETE
            5 -> return Kind.ARCHIVE
            6 -> return Kind.MUTE
            7 -> return Kind.UNMUTE
            10 -> return Kind.ANSWER
        }
        val l = label.trim().lowercase()
        // Exact-label fast paths first (FIX424-CLOCK §5.5).
        when (l) {
            "pause" -> return Kind.PAUSE
            "resume" -> return Kind.RESUME
            "lap" -> return Kind.LAP
            "reset", "restart" -> return Kind.RESET
            "dismiss" -> return Kind.DISMISS
            "+1 min", "+1 minute", "add 1 minute" -> return Kind.ADD_MINUTE
            "stop" -> return Kind.STOP
        }
        return when {
            l.contains("+1") || l.contains("add 1") || l.contains("add minute") ||
                l.contains("1 min") -> Kind.ADD_MINUTE
            // Reset/restart BEFORE start/resume: "Restart" contains
            // "start" and used to classify RESUME (QA-v4.2.3).
            l.contains("reset") || l.contains("restart") -> Kind.RESET
            // Call verbs before generic stop/decline: "Hang up" is
            // HANGUP (ongoing end), never DECLINE (v4.2.5).
            l.contains("hang up") || l.contains("hangup") ||
                l.contains("end call") -> Kind.HANGUP
            l.contains("video") -> Kind.VIDEO
            // Hold before resume: "Resume call" is unhold, bare
            // "Resume" stays clock/recording RESUME (FIX426-B).
            l.contains("unhold") || l.contains("resume call") ||
                l == "hold" || l.contains("hold call") -> Kind.HOLD
            l.contains("speaker") -> Kind.SPEAKER
            l.contains("unmute") -> Kind.UNMUTE
            l.contains("mute") -> Kind.MUTE
            l.contains("mark as read") || l == "read" -> Kind.READ
            l.contains("archive") -> Kind.ARCHIVE
            l.contains("answer") || l.contains("accept") -> Kind.ANSWER
            l.contains("decline") || l.contains("reject") -> Kind.DECLINE
            l.contains("pause") -> Kind.PAUSE
            l.contains("resume") || l.contains("play") || l.contains("start") -> Kind.RESUME
            l.contains("lap") || l.contains("flag") -> Kind.LAP
            l.contains("dismiss") -> Kind.DISMISS
            // Navigation exit/reroute BEFORE generic stop: "Stop
            // navigation" is EXIT, not clock STOP (v4.2.5).
            l.contains("reroute") || l.contains("re-route") ||
                l.contains("refresh route") -> Kind.REROUTE
            l.contains("exit") || l.contains("end navigation") ||
                l.contains("stop navigation") || l == "end" -> Kind.EXIT
            l.contains("stop") || l.contains("cancel") || l.contains("delete") -> Kind.STOP
            l.contains("reply") -> Kind.REPLY
            else -> classifyIcon(iconName)
        }
    }

    /** Icon-resource fallback for blank-label actions (FIX426-B):
     *  shape only, never guessed beyond known substrings. */
    fun classifyIcon(iconName: String): Kind {
        val i = iconName.lowercase()
        if (i.isBlank()) return Kind.OTHER
        return when {
            i.contains("mic_off") || i.contains("mute") -> Kind.MUTE
            i.contains("speaker") || i.contains("volume_up") ->
                Kind.SPEAKER
            i.contains("hold") -> Kind.HOLD
            i.contains("call_end") || i.contains("hangup") ||
                i.contains("hang_up") -> Kind.HANGUP
            i.contains("video") -> Kind.VIDEO
            i.contains("reply") -> Kind.REPLY
            else -> Kind.OTHER
        }
    }
}

/** Clock display time (v4.2.2 D1/D2). Chronometer base is
 *  notification.when (wall clock) + showChronometer; the old
 *  "android.chronometerBase" extra does not exist, which blanked
 *  Google Clock stopwatch digits. Never returns blank. */
object ClockTimeLogic {
    fun display(
        isTimer: Boolean,
        showChronometer: Boolean,
        countDown: Boolean,
        whenMs: Long,
        pausedElapsedMs: Long,
        fallbackText: String,
        nowWallMs: Long
    ): String {
        if (pausedElapsedMs > 0L) {
            val sec = pausedElapsedMs / 1000
            return if (isTimer && sec < 3600) {
                "%02d:%02d".format(sec / 60, sec % 60)
            } else ClockFormat.hms(sec)
        }
        if (showChronometer && whenMs > 0L) {
            if (countDown) {
                val remainSec = ((whenMs - nowWallMs) / 1000).coerceAtLeast(0)
                return if (remainSec >= 3600) ClockFormat.hms(remainSec)
                else "%02d:%02d".format(remainSec / 60, remainSec % 60)
            }
            val elapsedSec = ((nowWallMs - whenMs) / 1000).coerceAtLeast(0)
            return ClockFormat.hms(elapsedSec)
        }
        val fb = fallbackText.trim()
        val looksLikeTime = fb.split(":").let { parts ->
            parts.size in 2..3 &&
                parts.all { it.isNotEmpty() && it.all { c -> c.isDigit() } }
        }
        return if (looksLikeTime) fb
        else if (isTimer) "00:00" else "00:00:00"
    }

    /** Paused = a Resume/Play action is offered instead of Pause. */
    fun isPaused(actionKinds: List<ActionMatch.Kind>): Boolean =
        ActionMatch.Kind.RESUME in actionKinds &&
            ActionMatch.Kind.PAUSE !in actionKinds
}

/** Torch route ladder decisions (v4.2.2). N parameterised: owner
 *  says 5 panel levels, OPPO material says 4 modes — phone test
 *  settles it; mapping formulas are identical either way. */
object TorchRouteLogic {
    const val PANEL_LEVELS = 5
    enum class Route { PUBLIC, APP_UNADVERTISED, SHELL_API, NONE, UNPROBED }

    /** Advertised max (old or Android-15 key) > 1 wins outright. */
    fun initialRoute(advertisedMax: Int, cached: Route, cachedVersionOk: Boolean): Route =
        when {
            advertisedMax > 1 -> Route.PUBLIC
            cachedVersionOk && cached != Route.UNPROBED -> cached
            else -> Route.UNPROBED
        }

    /** After a ladder attempt: verified route caches; total failure
     *  caches NONE only if Shizuku was available to try shell route. */
    fun afterAttempt(
        appVerified: Boolean, shellVerified: Boolean, shizukuWasReady: Boolean
    ): Route = when {
        appVerified -> Route.APP_UNADVERTISED
        shellVerified -> Route.SHELL_API
        shizukuWasReady -> Route.NONE
        else -> Route.UNPROBED
    }

    fun sliderInteractive(route: Route): Boolean = route != Route.NONE
    fun percentHonest(route: Route): Boolean =
        route == Route.PUBLIC || route == Route.APP_UNADVERTISED ||
            route == Route.SHELL_API

    /** Effective level count for mapping. */
    fun effectiveN(route: Route, advertisedMax: Int, verifiedN: Int): Int = when {
        route == Route.PUBLIC -> advertisedMax.coerceAtLeast(1)
        verifiedN > 1 -> verifiedN
        else -> PANEL_LEVELS
    }
}


/**
 * Media artwork treatment (v4.2.2, FIX422-MEDIA-CARDS §3): the card
 * background is a smooth 3-band average gradient sampled from the art —
 * never the artwork bitmap itself (a placeholder disc became a giant
 * pixelated target). Placeholder art (near-monochrome, uniform corners)
 * is treated as no-art everywhere.
 */
object MediaArtLogic {
    /** pixels: 16x16 ARGB. Placeholder = mean absolute chroma < 0.08
     *  (HSV saturation is meaningless near black — #0A0F13 scores 0.47)
     *  and corners uniform near-black or near-white. */
    fun isPlaceholder(pixels: IntArray, size: Int = 16): Boolean {
        if (pixels.size < size * size) return true
        var satSum = 0.0
        var n = 0
        for (px in pixels) {
            val a = (px ushr 24) and 0xFF
            if (a < 128) continue
            satSum += chroma(px)
            n++
        }
        if (n == 0) return true
        if (satSum / n >= 0.08) return false
        val corners = listOf(
            pixels[0], pixels[size - 1],
            pixels[(size - 1) * size], pixels[size * size - 1]
        )
        fun lum(px: Int): Double {
            val r = (px shr 16) and 0xFF
            val g = (px shr 8) and 0xFF
            val b = px and 0xFF
            return (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
        }
        val lums = corners.map { lum(it) }
        val uniform = (lums.max() - lums.min()) < 0.08
        return uniform && (lums.average() < 0.12 || lums.average() > 0.88)
    }

    /** Absolute chroma (max-min channel), 0..1. */
    fun chroma(px: Int): Double {
        val r = ((px shr 16) and 0xFF) / 255.0
        val g = ((px shr 8) and 0xFF) / 255.0
        val b = (px and 0xFF) / 255.0
        return maxOf(r, g, b) - minOf(r, g, b)
    }

    /**
     * 3 band colours (top/mid/bottom) from 12x12 ARGB pixels.
     * Saturation x1.08 playing / x0.92 paused, lift toward white 18%,
     * luminance capped for white-text legibility, near-black lifted
     * toward slate. Paused also lerps 40% toward grey.
     */
    fun bandColours(pixels: IntArray, size: Int = 12, playing: Boolean): List<Int> {
        val bands = listOf(0..3, 4..7, 8..11)
        return bands.map { rows ->
            var rSum = 0L; var gSum = 0L; var bSum = 0L; var n = 0
            for (y in rows) for (x in 0 until size) {
                val px = pixels.getOrNull(y * size + x) ?: continue
                if (((px ushr 24) and 0xFF) < 128) continue
                rSum += (px shr 16) and 0xFF
                gSum += (px shr 8) and 0xFF
                bSum += px and 0xFF
                n++
            }
            if (n == 0) return@map 0xFF232E3D.toInt()
            var r = (rSum / n).toDouble()
            var g = (gSum / n).toDouble()
            var b = (bSum / n).toDouble()
            // saturation scale around grey
            val grey = 0.299 * r + 0.587 * g + 0.114 * b
            val satScale = if (playing) 1.08 else 0.92
            r = grey + (r - grey) * satScale
            g = grey + (g - grey) * satScale
            b = grey + (b - grey) * satScale
            if (!playing) {
                r += (grey - r) * 0.40
                g += (grey - g) * 0.40
                b += (grey - b) * 0.40
            }
            // lift toward white 18%
            r += (255 - r) * 0.18
            g += (255 - g) * 0.18
            b += (255 - b) * 0.18
            val lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
            when {
                lum > 0.75 -> { r *= 0.85; g *= 0.85; b *= 0.85 }
                lum < 0.08 -> {
                    // toward MediaLayer1 #1C2430 50%
                    r += (0x1C - r) * 0.5
                    g += (0x24 - g) * 0.5
                    b += (0x30 - b) * 0.5
                }
            }
            (0xFF shl 24) or
                (r.toInt().coerceIn(0, 255) shl 16) or
                (g.toInt().coerceIn(0, 255) shl 8) or
                b.toInt().coerceIn(0, 255)
        }
    }

    /** No-art slate gradient (Tokens.MediaLayer family). */
    val slateGradient: List<Int> = listOf(
        0xFF1C2430.toInt(), 0xFF232E3D.toInt(), 0xFF1F2A36.toInt()
    )

    /** YouTube no-thumbnail gradient: dark charcoal-red, never the
     *  grey-blue slate slab the owner rejected (v4.2.19). */
    val youtubeGradient: List<Int> = listOf(
        0xFF2A0A0A.toInt(), 0xFF1C0606.toInt(), 0xFF120404.toInt()
    )

    /**
     * Dark rich bands tinted from the thumbnail (YouTube card):
     * same sampling as [bandColours] but deepened toward black so
     * the card reads cinematic, not a flat grey-blue slab.
     */
    fun darkBandColours(
        pixels: IntArray, size: Int = 12, playing: Boolean
    ): List<Int> = bandColours(pixels, size, playing).map { c ->
        val r = ((c shr 16) and 0xFF) * 52 / 100
        val g = ((c shr 8) and 0xFF) * 52 / 100
        val b = (c and 0xFF) * 52 / 100
        (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}

/** Which media presentation a package gets (v4.2.19 YouTube card). */
object MediaCardLogic {
    fun isYouTube(pkg: String?): Boolean =
        pkg == "com.google.android.youtube" ||
            pkg == "com.google.android.apps.youtube.music" ||
            pkg == "app.revanced.android.youtube"

    /** Video titles are long: two lines, never one truncated line. */
    fun titleMaxLines(pkg: String?): Int = if (isYouTube(pkg)) 2 else 1

    /** 16:9 thumbnail box (dp) for video; square art otherwise. */
    fun artWidthDp(pkg: String?, condensed: Boolean): Int = when {
        isYouTube(pkg) && condensed -> 76
        isYouTube(pkg) -> 96
        condensed -> 44
        else -> 56
    }

    fun artHeightDp(pkg: String?, condensed: Boolean): Int = when {
        isYouTube(pkg) && condensed -> 43
        isYouTube(pkg) -> 54
        condensed -> 44
        else -> 56
    }
}

/**
 * Revival timing (v4.2.19): Recents swipe returned after 5-6s.
 * Nets, fastest first: direct FGS restart in onTaskRemoved, 100ms
 * exact alarm, expedited job (parallel), a11y/NLS rebind anchors,
 * heartbeat/crash nets. Pure values so tests lock them.
 */
object RevivalLogic {
    /** Shortest sensible exact-alarm delay after a swipe. */
    const val IMMEDIATE_ALARM_MS = 100L
    /** Bounded FGS-start retries from the restart receiver. */
    const val MAX_START_RETRIES = 5
    const val START_RETRY_MS = 1_000L

    fun retryAllowed(attempt: Int): Boolean =
        attempt in 1..MAX_START_RETRIES

    /** ms between a persisted stamp and now; -1 when no stamp. */
    fun deltaMs(stampWallMs: Long, nowWallMs: Long): Long =
        if (stampWallMs <= 0L) -1L
        else (nowWallMs - stampWallMs).coerceAtLeast(0L)
}

/**
 * Download/progress completion (v4.2.19): at 100% show the tick
 * briefly, then the pill removes itself and reposts of the same
 * completed notification never resurrect it. A new run (<100%)
 * clears the tombstone. Rescan replay of an old complete
 * notification shows nothing.
 */
object ProgressCompleteLogic {
    const val COMPLETE_HOLD_MS = 1_600L

    enum class Action {
        RUNNING, SHOW_TICK_AND_REMOVE, KEEP_TICK, SUPPRESS_REPOST
    }

    fun action(
        percent: Int, alreadyCompleted: Boolean,
        cardExisted: Boolean, isNewPost: Boolean
    ): Action = when {
        percent in 0..99 -> Action.RUNNING
        percent < 0 -> Action.RUNNING // indeterminate
        alreadyCompleted && cardExisted -> Action.KEEP_TICK
        alreadyCompleted -> Action.SUPPRESS_REPOST
        !cardExisted && !isNewPost -> Action.SUPPRESS_REPOST
        else -> Action.SHOW_TICK_AND_REMOVE
    }

    /** Chrome-style completion text after progress extras vanish. */
    fun isCompleteText(title: String, text: String): Boolean {
        val s = (title + " " + text).lowercase()
        return listOf(
            "download complete", "downloaded", "complete",
            "finished", "done"
        ).any { s.contains(it) } &&
            !s.contains("downloading")
    }
}

/**
 * Newest live alert takes the collapsed pill (v4.2.19, supersedes
 * the old no-steal rule): music playing + plug charger -> charging
 * pill immediately. Only a genuinely NEW live card steals — updates
 * (progress %, nav steps, level changes) never do, so swipe-swap
 * choice sticks. Guards: never while expanded (user reading),
 * never over a call (except a newer call), never over a transient
 * notification still inside its display window (it expires into
 * the newest live pill instead).
 */
/**
 * App uninstall live alert (v4.2.19): PACKAGE_REMOVED fires for
 * updates too (EXTRA_REPLACING=true) — only a genuine uninstall
 * alerts. The card plays its trash animation, then auto-removes:
 * live behaviour while shown, never lingers after completion.
 */
object UninstallLogic {
    const val ANIM_MS = 1_600L
    /** Animation + short settle, then gone. */
    const val TOTAL_HOLD_MS = 2_400L
    /**
     * PACKAGE_REMOVED and PACKAGE_FULLY_REMOVED both fire for one
     * uninstall; only the first may alert (QA v4.2.19 — the second
     * overwrote the label with "App" and restarted the hold timer).
     * A PACKAGE_ADDED clears the stamp, so a reinstall + uninstall
     * inside the window still alerts.
     */
    const val DEDUPE_WINDOW_MS = 120_000L

    /** [lastHandledElapsedMs] <= 0 means never handled. */
    fun isDuplicateRemoval(
        lastHandledElapsedMs: Long, nowElapsedMs: Long
    ): Boolean =
        lastHandledElapsedMs > 0L &&
            nowElapsedMs - lastHandledElapsedMs in 0..DEDUPE_WINDOW_MS

    fun isGenuineUninstall(
        action: String?, replacing: Boolean,
        dataRemoved: Boolean, ownPackage: Boolean
    ): Boolean {
        if (ownPackage || replacing) return false
        // DATA_REMOVED=false still means the package is gone
        // (keep-data uninstall); it is not an update signal.
        @Suppress("UNUSED_EXPRESSION") dataRemoved
        return action == "android.intent.action.PACKAGE_REMOVED" ||
            action == "android.intent.action.PACKAGE_FULLY_REMOVED"
    }

    /** Box shrink/fall phase 0..1. */
    fun boxPhase(p: Float): Float =
        CapsuleIconAnimLogic.phase(p, 0f, 0.45f)

    /** Lid close phase 0..1. */
    fun lidPhase(p: Float): Float =
        CapsuleIconAnimLogic.phase(p, 0.40f, 0.68f)

    /** Poof phase 0..1. */
    fun poofPhase(p: Float): Float =
        CapsuleIconAnimLogic.phase(p, 0.62f, 1f)
}

/**
 * Media-transport twin suppression (QA v4.2.19): the generic
 * notification twin may be dropped ONLY when the Music ("media")
 * integration is on AND MediaSource will actually render that
 * package's session — i.e. it is the session MediaSource picks,
 * it carries renderable metadata, and the live-hide gate is not
 * suppressing it. Otherwise the notification shows as before;
 * suppressing unconditionally left Music-off users with no pill
 * at all.
 */
object MediaTwinLogic {
    fun shouldSuppress(
        masterEnabled: Boolean,
        musicIntegrationEnabled: Boolean,
        chosenSessionPackage: String?,
        notificationPackage: String,
        hasRenderableMetadata: Boolean,
        liveHideSuppressing: Boolean
    ): Boolean =
        masterEnabled && musicIntegrationEnabled &&
            chosenSessionPackage != null &&
            chosenSessionPackage == notificationPackage &&
            hasRenderableMetadata && !liveHideSuppressing
}

object LivePriorityLogic {
    fun shouldSteal(
        isNewCard: Boolean, isStatusStore: Boolean, isPreview: Boolean,
        expanded: Boolean, currentIsCall: Boolean, newIsCall: Boolean,
        currentIsTransientNotif: Boolean, currentAgeMs: Long,
        notifDisplayMs: Long
    ): Boolean {
        if (!isNewCard || !isStatusStore || isPreview) return false
        if (expanded) return false
        if (currentIsCall && !newIsCall) return false
        if (currentIsTransientNotif &&
            currentAgeMs in 0 until notifDisplayMs
        ) return false
        return true
    }
}

// ---------------------------------------------------------------------------
// v4.2.3 pure logic (FIX423-SEEK / FIX423-TORCH / FIX423-SWIPE).
// ---------------------------------------------------------------------------

/**
 * Media seek scrub state machine (FIX423-SEEK §3.2). No seek is issued
 * during a drag; release/tap/cancel-after-movement issues exactly one
 * seek and enters an optimistic hold so the thumb never snaps back to
 * the stale session position while the player confirms.
 */
object SeekScrubLogic {
    const val CONFIRM_TOLERANCE_MS = 1500L
    const val PENDING_TIMEOUT_MS = 2500L

    sealed interface State
    data object Idle : State
    data class Scrubbing(val fraction: Float, val moved: Boolean) : State
    data class PendingSeek(val targetMs: Long, val sinceMs: Long) : State

    fun onDragStart(fraction: Float): State =
        Scrubbing(fraction.coerceIn(0f, 1f), moved = false)

    fun onDrag(fraction: Float): State =
        Scrubbing(fraction.coerceIn(0f, 1f), moved = true)

    fun onDrag(state: State, fraction: Float): State = onDrag(fraction)

    /** Release: exactly one seek target (clamped), optimistic hold. */
    fun onRelease(
        state: State, durationMs: Long, nowMs: Long = 0L
    ): Pair<State, Long?> {
        if (state !is Scrubbing || durationMs <= 0L) return Idle to null
        val target = (state.fraction.coerceIn(0f, 1f) * durationMs)
            .toLong().coerceIn(0L, durationMs)
        return PendingSeek(target, nowMs) to target
    }

    /** Cancel = release if the finger moved; no-op otherwise. */
    fun onCancel(
        state: State, durationMs: Long, nowMs: Long = 0L
    ): Pair<State, Long?> =
        if (state is Scrubbing && state.moved) onRelease(state, durationMs, nowMs)
        else Idle to null

    fun onTap(
        fraction: Float, durationMs: Long, nowMs: Long = 0L
    ): Pair<State, Long?> =
        onRelease(Scrubbing(fraction.coerceIn(0f, 1f), moved = true), durationMs, nowMs)

    fun displayedPositionMs(
        state: State, sessionMs: Long, durationMs: Long,
        nowMs: Long, playing: Boolean
    ): Long = when (state) {
        is Scrubbing ->
            if (durationMs > 0L) (state.fraction * durationMs).toLong()
                .coerceIn(0L, durationMs) else sessionMs
        is PendingSeek -> {
            val age = nowMs - state.sinceMs
            when {
                age >= PENDING_TIMEOUT_MS -> sessionMs
                abs(sessionMs - state.targetMs) <= CONFIRM_TOLERANCE_MS -> sessionMs
                else -> {
                    val optimistic = state.targetMs +
                        if (playing) age.coerceAtLeast(0L) else 0L
                    if (durationMs > 0L) optimistic.coerceIn(0L, durationMs)
                    else optimistic
                }
            }
        }
        Idle -> sessionMs
    }

    /** Confirm (session near target) or timeout ends the hold. */
    fun onSessionPosition(state: State, sessionMs: Long, nowMs: Long): State {
        if (state !is PendingSeek) return state
        return if (nowMs - state.sinceMs >= PENDING_TIMEOUT_MS ||
            abs(sessionMs - state.targetMs) <= CONFIRM_TOLERANCE_MS
        ) Idle else state
    }

    fun onTrackChanged(state: State): State = Idle

    /**
     * Interpolation target (FIX423-SEEK §3.3): while playing, predict
     * one 1s poll ahead so the thumb glides; paused / scrubbing /
     * pending-seek never predict.
     */
    fun predictionFraction(
        fraction: Float, durationMs: Long, playing: Boolean,
        scrubbingOrPending: Boolean
    ): Float {
        val f = fraction.coerceIn(0f, 1f)
        if (!playing || scrubbingOrPending || durationMs <= 0L) return f
        return (f + 1000f / durationMs).coerceAtMost(1f)
    }

    /** Fraction -> thumb-centre x, inset by thumb radius both ends. */
    fun fractionToX(fraction: Float, widthPx: Float, thumbRadiusPx: Float): Float {
        if (widthPx <= 0f) return 0f
        val r = thumbRadiusPx.coerceIn(0f, widthPx / 2f)
        return r + fraction.coerceIn(0f, 1f) * (widthPx - 2f * r)
    }

    /** Touch x -> fraction, same inset mapping (finger == thumb). */
    fun xToFraction(xPx: Float, widthPx: Float, thumbRadiusPx: Float): Float {
        if (widthPx <= 0f) return 0f
        val r = thumbRadiusPx.coerceIn(0f, widthPx / 2f)
        val span = widthPx - 2f * r
        if (span <= 0f) return 0f
        return ((xPx - r) / span).coerceIn(0f, 1f)
    }
}

/**
 * Slider claim-on-down direction lock (FIX423-TORCH §2.2). The slider
 * consumes the down (parent scroll / bring-to-top cancelled for this
 * gesture); a mostly-vertical start aborts with no seek.
 */
object SliderGestureLogic {
    enum class Lock { NONE, HORIZONTAL, ABORT }
    const val HORIZONTAL_LOCK_DP = 4f

    fun lock(dxDp: Float, dyDp: Float, slopDp: Float): Lock {
        val adx = abs(dxDp); val ady = abs(dyDp)
        return when {
            adx >= HORIZONTAL_LOCK_DP && adx >= ady -> Lock.HORIZONTAL
            ady >= slopDp && ady > adx -> Lock.ABORT
            else -> Lock.NONE
        }
    }

    /** Relative drag from the thumb: finger offset preserved. */
    fun fractionForDrag(downFraction: Float, dxPx: Float, widthPx: Float): Float =
        if (widthPx <= 0f) downFraction.coerceIn(0f, 1f)
        else (downFraction + dxPx / widthPx).coerceIn(0f, 1f)
}

/**
 * Torch apply gate (FIX423-TORCH §2.4). Segment changes apply within
 * the throttle window even when a level is queued — the v4.2.2 gate
 * deferred every change during a continuous drag. Release flushes.
 */
object TorchApplyGate {
    enum class Decision { APPLY, QUEUE, SKIP }

    fun decide(
        nowMs: Long, lastApplyMs: Long, throttleMs: Long,
        level: Int, lastAppliedLevel: Int, pendingLevel: Int?,
        release: Boolean = false
    ): Decision = when {
        level == lastAppliedLevel && pendingLevel == null -> Decision.SKIP
        release ->
            if (level == lastAppliedLevel) Decision.SKIP else Decision.APPLY
        nowMs - lastApplyMs >= throttleMs -> Decision.APPLY
        else -> Decision.QUEUE
    }

    /** Trailing timer fires once, at the end of the throttle window. */
    fun trailingDueAt(lastApplyMs: Long, throttleMs: Long): Long =
        lastApplyMs + throttleMs
}

/**
 * Notification content fingerprint (FIX423-SWIPE §4.3): SHA-256 of
 * meaningful fields only — tick noise (elapsed, percent, ETA,
 * temperature value) excluded so identical reposts match and only
 * genuinely new content differs. Hash only; content never stored.
 */
object NotificationFingerprint {
    fun hash(typeKey: String, pkg: String, fields: List<String>): String {
        val raw = (listOf("v1", typeKey, pkg) + fields).joinToString("|")
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun collapseWs(s: String): String =
        s.trim().replace(Regex("\\s+"), " ")

    /** Digits stripped + lowercased: "18° Sunny" == "19° Sunny". */
    fun stripDigitsLower(s: String): String =
        collapseWs(s.lowercase().replace(Regex("[0-9]"), " ")
            .replace(Regex("[^\\p{L} ]"), " "))

    fun genericTransient(
        pkg: String, title: String, text: String, bigText: String,
        subText: String, textLines: String, conversationTitle: String,
        latestMessageTs: Long, latestSender: String, whenMs: Long
    ): String = hash(
        "gravl", pkg,
        listOf(
            collapseWs(title), collapseWs(text), collapseWs(bigText),
            collapseWs(subText), collapseWs(textLines),
            collapseWs(conversationTitle),
            if (latestMessageTs > 0L) "msg:$latestMessageTs:$latestSender"
            else "when:$whenMs"
        )
    )

    fun genericOngoing(
        pkg: String, title: String, text: String, bigText: String,
        category: String
    ): String = hash(
        "gravl", pkg,
        listOf(
            stripDigitsLower(title), stripDigitsLower(text),
            stripDigitsLower(bigText), category
        )
    )

    fun voice(pkg: String, state: String): String =
        hash("voice_recorder", pkg, listOf(state))

    fun navigation(pkg: String, title: String, subtitle: String): String =
        hash(
            "navigation", pkg,
            listOf(stripDigitsLower(title), stripDigitsLower(subtitle))
        )

    fun progressState(text: String, title: String): String {
        val hay = "$title $text".lowercase()
        return when {
            listOf("complete", "completed", "done", "finished", "delivered")
                .any { hay.contains(it) } -> "complete"
            listOf("failed", "error", "cancelled", "canceled")
                .any { hay.contains(it) } -> "failed"
            else -> "running"
        }
    }

    fun progress(pkg: String, title: String, text: String): String =
        hash(
            "progress_indication", pkg,
            listOf(stripDigitsLower(title), progressState(text, title))
        )

    fun sports(pkg: String, score: String, score2: String, status: String): String =
        hash("sports_score", pkg, listOf(score, score2, status))

    fun call(pkg: String, caller: String, state: String): String =
        hash("gravl", pkg, listOf(collapseWs(caller), state))

    fun clock(pkg: String, kind: String): String =
        hash("clock", pkg, listOf(kind))

    fun screenRecording(pkg: String, state: String): String =
        hash("screen_recording", pkg, listOf(state))
}

enum class SuppressionKind { FINGERPRINT, SESSION_HIDE }

/** Persisted dismissal record (FIX423-SWIPE §4.1 + FIX424-NOTIF-HIDE
 *  §3.1 + FIX424-LIVE-DISMISS §5.1). SESSION_HIDE ignores content:
 *  only observed removal / per-type resurrection clears it. */
data class SuppressionRecord(
    val key: String,
    val pkg: String,
    val typeKey: String,
    val fingerprint: String,
    val mode: SwipeDismissLogic.DismissMode,
    val dismissedAtWallMs: Long,
    val postTimeMs: Long,
    val transient: Boolean,
    val removedAtWallMs: Long = 0L,
    val kind: SuppressionKind = SuppressionKind.FINGERPRINT,
    val channelId: String = "",
    val category: String = "",
    val notifId: Int = 0,
    val tagHash: String = "",
    val whenMs: Long = 0L,
    val showChronometer: Boolean = false,
    val sessionKeyHash: String = "",
    val stateSig: String = "",
    val auxFlag: Boolean = false,
    val bootCount: Int = 0,
    val latestMsgTs: Long = 0L,
    val msgCount: Int = 0
)

object SuppressionLogic {
    const val MAX_RECORDS = 200
    const val REMOVED_EXPIRY_MS = 24L * 60 * 60 * 1000
    const val TRANSIENT_TTL_MS = 7L * 24 * 60 * 60 * 1000

    enum class Via { KEY, IDENTITY }

    /** Key+fp match first, then pkg+type+fp identity fallback. */
    fun match(
        records: List<SuppressionRecord>, key: String, pkg: String,
        typeKey: String, fingerprint: String
    ): Pair<SuppressionRecord, Via>? {
        records.firstOrNull {
            it.kind == SuppressionKind.FINGERPRINT &&
                it.key == key && it.fingerprint == fingerprint
        }
            ?.let { return it to Via.KEY }
        records.firstOrNull {
            it.kind == SuppressionKind.FINGERPRINT &&
                it.pkg == pkg && it.typeKey == typeKey &&
                it.fingerprint == fingerprint
        }?.let { return it to Via.IDENTITY }
        return null
    }

    /**
     * Same key, different fingerprint = genuinely new content for
     * that notification: the record is deleted and the card shows.
     * (Pkg-only difference never deletes — a second chat from the
     * same app must not resurrect the dismissed first one.)
     */
    fun meaningfulChangeRecord(
        records: List<SuppressionRecord>, key: String, fingerprint: String
    ): SuppressionRecord? =
        records.firstOrNull {
            it.kind == SuppressionKind.FINGERPRINT &&
                it.key == key && it.fingerprint != fingerprint
        }

    fun isExpired(record: SuppressionRecord, nowMs: Long): Boolean = when {
        // Session-hide: never expires while the session lives;
        // after observed removal, grace is the backstop expiry.
        record.kind == SuppressionKind.SESSION_HIDE ->
            record.removedAtWallMs > 0L &&
                nowMs - record.removedAtWallMs > SessionHideLogic.GRACE_MS
        record.transient ->
            nowMs - record.dismissedAtWallMs > TRANSIENT_TTL_MS
        record.removedAtWallMs > 0L ->
            nowMs - record.removedAtWallMs > REMOVED_EXPIRY_MS
        else -> false // still active in shade: never expires
    }

    /** Drop expired; cap evicts fingerprint records oldest-first
     *  before any active session-hide record. */
    fun prune(
        records: List<SuppressionRecord>, nowMs: Long
    ): List<SuppressionRecord> {
        val live = records.filter { !isExpired(it, nowMs) }
        if (live.size <= MAX_RECORDS) {
            return live.sortedBy { it.dismissedAtWallMs }
        }
        val fingerprint = live
            .filter { it.kind == SuppressionKind.FINGERPRINT }
            .sortedBy { it.dismissedAtWallMs }
        val session = live
            .filter { it.kind == SuppressionKind.SESSION_HIDE }
            .sortedBy { it.dismissedAtWallMs }
        val keepSession = session.takeLast(MAX_RECORDS)
        val room = (MAX_RECORDS - keepSession.size).coerceAtLeast(0)
        return (fingerprint.takeLast(room) + keepSession)
            .sortedBy { it.dismissedAtWallMs }
    }
}

/**
 * Charging stats (FIX423-SWIPE §7.2): magnitude-normalised voltage /
 * current with sentinel handling. No value is invented — every
 * displayed number traces to a logged raw reading.
 */
object ChargingStatsLogic {
    data class Voltage(val volts: Float?, val scale: String, val decimals: Int)
    data class Current(val amps: Float?, val source: String, val scale: String)

    fun voltage(raw: Int): Voltage = when (raw) {
        in 2500..5500 -> Voltage(raw / 1000f, "mV", 2)
        in 250..549 -> Voltage(raw / 100f, "cV", 2)
        in 25..54 -> Voltage(raw / 10f, "dV", 1)
        in 3..5 -> Voltage(raw.toFloat(), "V", 1)
        else -> Voltage(null, "none", 1)
    }

    private fun normaliseCurrent(raw: Int, source: String): Current? {
        if (raw == 0 || raw == Int.MIN_VALUE) return null
        val mag = abs(raw.toLong())
        return when {
            mag >= 20_000L -> Current(mag / 1_000_000f, source, "uA")
            mag >= 20L -> Current(mag / 1000f, source, "mA")
            else -> null // trickle / sentinel-ish: not credible
        }
    }

    /** CURRENT_NOW -> CURRENT_AVERAGE ladder. */
    fun current(rawNow: Int, rawAverage: Int): Current =
        normaliseCurrent(rawNow, "now")
            ?: normaliseCurrent(rawAverage, "average")
            ?: Current(null, "none", "none")

    fun watts(volts: Float?, amps: Float?): Float? {
        if (volts == null || amps == null) return null
        val w = volts * amps
        return if (w in 0.1f..120f) w else null
    }

    /** Energy-counter delta (nWh over elapsed) -> average watts. */
    fun energyWatts(deltaNwh: Long, elapsedMs: Long): Float? {
        if (elapsedMs < 30_000L || deltaNwh <= 0L) return null
        val w = (deltaNwh * 0.0036 / elapsedMs).toFloat()
        return if (w in 0.1f..120f) w else null
    }

    fun ema(previous: Float?, next: Float, alpha: Float = 0.35f): Float =
        if (previous == null) next else previous + alpha * (next - previous)

    fun formatVoltage(v: Voltage): String =
        if (v.volts == null) ""
        else String.format(java.util.Locale.US, "%.${v.decimals}f V", v.volts)

    /** Parse `voltage: 4350` (mV) from dumpsys battery output. */
    fun dumpsysVoltageMv(text: String): Int? =
        Regex("""voltage:\s*(\d+)""").find(text)
            ?.groupValues?.get(1)?.toIntOrNull()

    fun formatWatts(w: Float?): String =
        if (w == null) ""
        else String.format(java.util.Locale.US, "%.1f W", w)
}

// ---------------------------------------------------------------------------
// v4.2.3 animation pass (ANIMATION-STUDY.md): one motion system.
// Fast start, long soft tail, zero overshoot, shell first, content
// last, collapse faster than expand. Pure values/decisions only;
// Compose adapters live in OverlayController/IslandWidgets.
// ---------------------------------------------------------------------------

object AnimTokens {
    const val T_MICRO_PRESS_MS = 90
    const val T_MICRO_RELEASE_MS = 150
    const val T_ICON_MS = 160
    const val T_CONTENT_MS = 200
    const val T_COLLAPSE_MS = 220
    const val T_EXPAND_MS = 300
    const val T_PILL_IN_MS = 300
    const val T_PILL_OUT_MS = 200
    const val T_STAGGER_MS = 60
    const val T_DIGIT_MS = 240
    const val PILL_MIN_WIDTH_DP = 28f
    const val PILL_DRAG_CAP_DP = 18f
    const val CARD_RUBBER_CAP_DP = 24f
    const val OUTLINE_SWEEP_MS = 400
}

/** What the collapsed pill must do when its shown identity changes. */
object PillTransitionLogic {
    enum class Kind { NONE, GROW_IN, SHRINK_EXIT, SWAP, SUPERSEDE, SYNC_EXPANDED, CAPSULE_CROSSFADE }

    data class Plan(
        val kind: Kind,
        val contentOutMs: Int = 0,
        val shrinkMs: Int = 0,
        val holdMs: Int = 0,
        val growMs: Int = 0,
        val contentInDelayMs: Int = 0,
        val contentInMs: Int = 0,
        val centreShiftDp: Float = 0f
    ) {
        val totalMs: Int get() = when (kind) {
            // Exit overlaps content-out inside the width shrink.
            Kind.SHRINK_EXIT -> shrinkMs
            Kind.GROW_IN -> growMs
            else -> contentOutMs + shrinkMs + holdMs + growMs
        }
    }

    /**
     * [displayedId] is what is on screen (retained snapshot),
     * [liveId] what state wants now. Expanded always syncs instantly
     * (the morph owns the motion; a shrink-grow under it would fight
     * tap-expand and bring-to-top). A user swipe ([swipeDirection]
     * != 0, +1 = swipe-left/next) gets the full ~580ms sequence;
     * an unprompted supersede/takeover gets the faster mini one.
     */
    fun plan(
        displayedId: String?,
        liveId: String?,
        expanded: Boolean,
        swipeDirection: Int = 0
    ): Plan = when {
        expanded -> Plan(Kind.SYNC_EXPANDED)
        displayedId == liveId -> Plan(Kind.NONE)
        // Capsule -> capsule (FIX424-QUICK-ALERT §2.3): crossfade
        // in place, shell never shrinks to the dot.
        displayedId != null && liveId != null &&
            CapsulePreemptLogic.isCapsuleId(displayedId) &&
            CapsulePreemptLogic.isCapsuleId(liveId) -> Plan(
            Kind.CAPSULE_CROSSFADE, contentOutMs = 160, contentInMs = 160
        )
        displayedId == null -> Plan(
            Kind.GROW_IN, growMs = AnimTokens.T_PILL_IN_MS,
            contentInDelayMs = 165, contentInMs = 135
        )
        liveId == null -> Plan(
            Kind.SHRINK_EXIT, contentOutMs = 80,
            shrinkMs = AnimTokens.T_PILL_OUT_MS
        )
        swipeDirection != 0 -> Plan(
            Kind.SWAP, contentOutMs = 80, shrinkMs = 180, holdMs = 60,
            growMs = 260, contentInDelayMs = 140, contentInMs = 120,
            centreShiftDp = if (swipeDirection > 0) -6f else 6f
        )
        else -> Plan(
            Kind.SUPERSEDE, contentOutMs = 60, shrinkMs = 160,
            holdMs = 0, growMs = 220,
            contentInDelayMs = 120, contentInMs = 100
        )
    }

    /** Grow-in content alpha from width progress: content from 55%. */
    fun growContentAlpha(widthProgress: Float): Float =
        ((widthProgress - 0.55f) / 0.45f).coerceIn(0f, 1f)

    /** Pill width during grow/shrink: 28dp dot -> uniform 136dp. */
    fun pillWidthDp(widthProgress: Float, fullWidthDp: Float): Float =
        MorphMath.lerp(
            AnimTokens.PILL_MIN_WIDTH_DP, fullWidthDp,
            widthProgress.coerceIn(0f, 1f)
        )

    /** Drag affordance: content dips to 0.55 at the swap threshold. */
    fun dragContentAlpha(dragDp: Float, thresholdDp: Float): Float {
        if (thresholdDp <= 0f) return 1f
        val f = (abs(dragDp) / thresholdDp).coerceIn(0f, 1f)
        return 1f - 0.45f * f
    }

    /** Critically-damped spring position (damping 1.0, stiffness
     *  400 -> omega 20): x(t) = x0 (1 + omega t) e^(-omega t).
     *  Never overshoots past centre. */
    fun springBackOffset(fromPx: Float, elapsedMs: Long): Float {
        if (elapsedMs <= 0L) return fromPx
        val t = elapsedMs / 1000f
        val omega = 20f
        return fromPx * (1f + omega * t) * kotlin.math.exp(-omega * t)
    }
}

/** Expanded-stack enter/collapse/reorder values (study §4). */
object StackAnimLogic {
    /** Lower-card enter delay: 110 + 60 per card, cap 290ms. */
    fun enterDelayMs(index: Int): Long = when {
        index <= 0 -> 0L
        else -> minOf(110L + 60L * (index - 1), 290L)
    }

    /** Mid-stack add delay: top insertion rides the shell, others 60. */
    fun addDelayMs(index: Int): Long = if (index <= 0) 0L else 60L

    /**
     * Bottom-up collapse alpha for a lower card: the last card is
     * gone by s=0.75, the first lower card by s=0.45 (s = morph
     * progress, 1 expanded -> 0 pill). Each fades over the 0.25
     * of progress above its gone-point, bottom-first.
     */
    fun collapseAlpha(s: Float, index: Int, count: Int): Float {
        if (index <= 0) return 1f
        // s falls 1 -> 0 during collapse: alpha reaches 0 when s
        // reaches the card's gone-point, fading over the 0.25 of
        // progress before it. Bottom card's gone-point is highest,
        // so it leaves first.
        val goneAt = goneAt(index, count)
        return ((s - goneAt) / 0.25f).coerceIn(0f, 1f)
    }

    fun goneAt(index: Int, count: Int): Float {
        if (count <= 2) return 0.60f
        val p = (index - 1).toFloat() / (count - 2).toFloat()
        return 0.45f + 0.30f * p.coerceIn(0f, 1f)
    }

    /** Squash while collapsing: scaleY 1 -> 0.92 as alpha leaves. */
    fun collapseScaleY(alpha: Float): Float =
        1f - 0.08f * (1f - alpha.coerceIn(0f, 1f))

    /** Rise (dp, negative = up into the shell) while collapsing. */
    fun collapseRiseDp(alpha: Float): Float =
        -8f * (1f - alpha.coerceIn(0f, 1f))
}

/**
 * Capsule icon-only presentation (measured study, video
 * expressive-all-animations): left glyph + right state mark, no
 * words. Value only where the value is the news (low battery %).
 * Icon white + check in the event colour, except WiFi / Bluetooth /
 * hotspot where the icon carries the event colour and the check is
 * white. Off = #EBEBF5 outline at 100%, white cross at 100%, red
 * slash over the icon (every off event; dark-off is moon+slash,
 * silent is bell+slash+cross).
 */
object CapsuleVisualLogic {
    enum class Mark { CHECK, CROSS, VALUE }
    enum class ColourKind { WHITE, EVENT }

    private val offEvents = setOf(
        "WIFI_DISCONNECTED", "HEADPHONES_DISCONNECTED",
        "BLUETOOTH_DISCONNECTED", "AIRPLANE_MODE_OFF",
        "HOTSPOT_DISABLED", "VPN_DISABLED", "DND_DISABLED",
        "ADAPTIVE_BRIGHTNESS_DISABLED", "DARK_THEME_DISABLED",
        "AUTO_ROTATE_DISABLED", "USB_UNMOUNTED"
    )

    /** Icon (not check) carries the event colour for these. */
    private val iconEventColourEvents = setOf(
        "WIFI_CONNECTED", "BLUETOOTH_CONNECTED", "HOTSPOT_ENABLED"
    )

    private val valueEvents = mapOf(
        "LOW_BATTERY_20" to "20%",
        "LOW_BATTERY_10" to "10%",
        "LOW_BATTERY_5" to "5%"
    )

    fun isOff(eventName: String): Boolean = eventName in offEvents

    fun isLowBattery(eventName: String): Boolean =
        eventName in valueEvents

    fun mark(eventName: String): Mark = when {
        eventName in valueEvents -> Mark.VALUE
        isOff(eventName) -> Mark.CROSS
        // Silent: bell+slash on the left, cross on the right.
        eventName == "SOUND_PROFILE_SILENT" -> Mark.CROSS
        else -> Mark.CHECK
    }

    fun valueText(eventName: String): String? = valueEvents[eventName]

    /** Red slash over the left icon: every off event + silent. */
    fun slash(eventName: String): Boolean =
        isOff(eventName) || eventName == "SOUND_PROFILE_SILENT"

    fun iconColour(eventName: String): ColourKind =
        if (eventName in iconEventColourEvents) ColourKind.EVENT
        else ColourKind.WHITE

    /** Check mirrors the icon rule; cross is always white 100%. */
    fun markColour(eventName: String): ColourKind = when {
        mark(eventName) == Mark.CROSS -> ColourKind.WHITE
        eventName in iconEventColourEvents -> ColourKind.WHITE
        else -> ColourKind.EVENT
    }

    /** Outline core alpha 100% (off outline is #EBEBF5, see
     *  [CapsulePolishLogic.OFF_OUTLINE_ARGB]). */
    fun outlineAlpha(eventName: String): Float = 1f

    /** Glyph alpha 100% in both states (no off dimming). */
    fun glyphAlpha(eventName: String): Float = 1f

    /** Capsule outline core stroke (glow stack in
     *  [CapsulePolishLogic.glowLayers]). */
    fun outlineStrokeDp(eventName: String): Float =
        CapsulePolishLogic.CORE_STROKE_DP
}

/**
 * Animated quick-alert icons (v4.2.11): every capsule event gets
 * a self-designed animated icon in the collapsed pill, same tone
 * as the app-update arrow->tick. One short timeline per icon
 * (900-1400ms, settles still — no infinite animation), riding
 * inside the existing bounce + perimeter arc. Pure spec so the
 * mapping/durations are JVM-testable; drawing lives in
 * CapsuleAnimatedIcon.kt.
 */
object CapsuleIconAnimLogic {
    enum class Kind {
        BATTERY_DRAIN, LOCK_OPEN, UPDATE,
        WIFI_RADIATE, WIFI_COLLAPSE,
        BUDS_IN, BUDS_OUT,
        BLUETOOTH_DRAW, BLUETOOTH_ERASE,
        AIRPLANE_TAKEOFF, AIRPLANE_LAND,
        HOTSPOT_WAVES, HOTSPOT_FADE,
        VPN_SHIELD, VPN_SHIELD_OFF,
        DND_MOON, DND_MOON_OFF,
        BRIGHTNESS_RISE, BRIGHTNESS_FALL,
        DARK_MOON, DARK_MOON_OFF,
        ROTATE_TURN, ROTATE_LOCK,
        BELL_SLASH, BELL_WAVES, BELL_RING,
        USB_PLUG, USB_UNPLUG
    }

    fun kindFor(eventName: String): Kind? = when (eventName) {
        "LOW_BATTERY_20", "LOW_BATTERY_10", "LOW_BATTERY_5" ->
            Kind.BATTERY_DRAIN
        "DEVICE_UNLOCKED" -> Kind.LOCK_OPEN
        "APP_UPDATED" -> Kind.UPDATE
        "WIFI_CONNECTED" -> Kind.WIFI_RADIATE
        "WIFI_DISCONNECTED" -> Kind.WIFI_COLLAPSE
        "HEADPHONES_CONNECTED" -> Kind.BUDS_IN
        "HEADPHONES_DISCONNECTED" -> Kind.BUDS_OUT
        "BLUETOOTH_CONNECTED" -> Kind.BLUETOOTH_DRAW
        "BLUETOOTH_DISCONNECTED" -> Kind.BLUETOOTH_ERASE
        "AIRPLANE_MODE_ON" -> Kind.AIRPLANE_TAKEOFF
        "AIRPLANE_MODE_OFF" -> Kind.AIRPLANE_LAND
        "HOTSPOT_ENABLED" -> Kind.HOTSPOT_WAVES
        "HOTSPOT_DISABLED" -> Kind.HOTSPOT_FADE
        "VPN_ENABLED" -> Kind.VPN_SHIELD
        "VPN_DISABLED" -> Kind.VPN_SHIELD_OFF
        "DND_ENABLED" -> Kind.DND_MOON
        "DND_DISABLED" -> Kind.DND_MOON_OFF
        "ADAPTIVE_BRIGHTNESS_ENABLED" -> Kind.BRIGHTNESS_RISE
        "ADAPTIVE_BRIGHTNESS_DISABLED" -> Kind.BRIGHTNESS_FALL
        "DARK_THEME_ENABLED" -> Kind.DARK_MOON
        "DARK_THEME_DISABLED" -> Kind.DARK_MOON_OFF
        "AUTO_ROTATE_ENABLED" -> Kind.ROTATE_TURN
        "AUTO_ROTATE_DISABLED" -> Kind.ROTATE_LOCK
        "SOUND_PROFILE_SILENT" -> Kind.BELL_SLASH
        "SOUND_PROFILE_VIBRATE" -> Kind.BELL_WAVES
        "SOUND_PROFILE_SOUND" -> Kind.BELL_RING
        "USB_MOUNTED" -> Kind.USB_PLUG
        "USB_UNMOUNTED" -> Kind.USB_UNPLUG
        else -> null
    }

    /** Icon timeline length; settles well inside the 2-3.5s
     *  display window (app-update keeps its own celebration). */
    fun durationMs(kind: Kind): Long = when (kind) {
        Kind.UPDATE -> CapsulePolishLogic.UPDATE_TICK_END_MS +
            CapsulePolishLogic.UPDATE_EXIT_MS
        Kind.BATTERY_DRAIN -> 1_400L
        Kind.BELL_WAVES, Kind.BELL_RING -> 1_300L
        Kind.AIRPLANE_TAKEOFF, Kind.AIRPLANE_LAND -> 1_200L
        Kind.ROTATE_TURN -> 1_200L
        else -> 1_100L
    }

    fun durationMsFor(eventName: String): Long =
        kindFor(eventName)?.let { durationMs(it) } ?: 1_100L

    /** Smooth 0->1 progress, clamped and settled after duration. */
    fun progressAt(elapsedMs: Long, kind: Kind): Float {
        val d = durationMs(kind)
        if (elapsedMs <= 0L) return 0f
        if (elapsedMs >= d) return 1f
        val t = elapsedMs.toFloat() / d
        return t * t * (3f - 2f * t)
    }

    /** Sub-phase progress inside [start, end] of the timeline. */
    fun phase(progress: Float, start: Float, end: Float): Float {
        if (end <= start) return if (progress >= end) 1f else 0f
        val t = ((progress - start) / (end - start)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /** One decaying swing (bell ring / vibrate shake), 0 at rest. */
    fun swing(progress: Float, cycles: Float = 2.5f): Float {
        val p = progress.coerceIn(0f, 1f)
        if (p >= 1f) return 0f
        return kotlin.math.sin(p * cycles * 2f * Math.PI.toFloat()) *
            (1f - p)
    }

    /** Red off-slash draws on in the last part of the timeline.
     *  Matches CapsuleVisualLogic.slash for every event. */
    fun hasSlash(kind: Kind): Boolean = kind in setOf(
        Kind.WIFI_COLLAPSE, Kind.BUDS_OUT,
        Kind.BLUETOOTH_ERASE, Kind.AIRPLANE_LAND,
        Kind.HOTSPOT_FADE, Kind.VPN_SHIELD_OFF,
        Kind.DND_MOON_OFF, Kind.BRIGHTNESS_FALL,
        Kind.DARK_MOON_OFF, Kind.ROTATE_LOCK,
        Kind.BELL_SLASH, Kind.USB_UNPLUG
    )

    fun slashFraction(progress: Float): Float =
        phase(progress, 0.55f, 0.95f)

    /** Battery fill after the drain, by event. */
    fun batteryLevel(eventName: String): Float = when (eventName) {
        "LOW_BATTERY_20" -> 0.20f
        "LOW_BATTERY_10" -> 0.10f
        "LOW_BATTERY_5" -> 0.05f
        else -> 0.15f
    }
}

/**
 * Buds connect animation (v4.2.11): original drawn earbuds
 * rotate/scale/spring into the pill on connect, reverse on
 * disconnect. Battery % is shown only when a real level was
 * reported by the system for that device — never invented.
 * Device name is shown only when it is a real name (never a
 * MAC address or a generic label).
 */
object BudsLogic {
    /** Springy ease with a small overshoot, settled at 1. */
    fun easeOutBack(t: Float): Float {
        val x = t.coerceIn(0f, 1f) - 1f
        val c = 1.70158f
        return 1f + (c + 1f) * x * x * x + c * x * x
    }

    fun connectRotationDeg(progress: Float): Float =
        -78f * (1f - easeOutBack(progress))

    fun connectScale(progress: Float): Float =
        0.35f + 0.65f * easeOutBack(progress)

    fun connectAlpha(progress: Float): Float =
        (0.25f + 0.75f * progress.coerceIn(0f, 1f)).coerceIn(0f, 1f)

    fun disconnectRotationDeg(progress: Float): Float =
        64f * progress.coerceIn(0f, 1f)

    fun disconnectScale(progress: Float): Float =
        1f - 0.45f * progress.coerceIn(0f, 1f)

    fun disconnectAlpha(progress: Float): Float =
        1f - 0.35f * progress.coerceIn(0f, 1f)

    private val genericLabels = setOf(
        "Headphones Connected", "Headphones Disconnected",
        "Bluetooth Connected", "Bluetooth Disconnected",
        "Unknown", ""
    )
    private val macPattern =
        Regex("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$")

    /** Safe display name, or null to keep the check/cross mark. */
    fun displayName(text: String): String? {
        val name = text.trim()
        if (name in genericLabels) return null
        if (macPattern.matches(name)) return null
        return name
    }

    /** Real reported battery only: 0..100, else null. */
    fun validBattery(level: Int?): Int? =
        level?.takeIf { it in 0..100 }

    /** ACL + A2DP can both report one connect; fire once. */
    fun shouldFire(lastFireMs: Long, nowMs: Long): Boolean =
        lastFireMs <= 0L || nowMs - lastFireMs >= 3_000L
}

/** Bluetooth device kinds with their own pill artwork. */
enum class BtKind {
    BUDS, HEADPHONES, SPEAKER, WATCH,
    KEYBOARD, MOUSE, GAMEPAD, CAR, GENERIC
}

/** Profile route that reported the connect/disconnect. */
enum class BtProfile { ACL, A2DP, HFP, LE_AUDIO, HID, AUDIO_ROUTE }

/**
 * Bluetooth classifier (v4.2.11, FIX4211-BUDS §3): strong name
 * patterns first (buds report as headphones class), then the
 * profile that fired, then exact BluetoothClass, then major
 * fallback. Brand alone never decides type. Pure/JVM-testable;
 * constants are Android BluetoothClass values.
 */
object BtClassifier {
    const val MAJOR_COMPUTER = 0x0100
    const val MAJOR_PHONE = 0x0200
    const val MAJOR_AUDIO_VIDEO = 0x0400
    const val MAJOR_PERIPHERAL = 0x0500
    const val MAJOR_WEARABLE = 0x0700
    const val MAJOR_TOY = 0x0800

    const val DEV_AV_UNCATEGORIZED = 1024
    const val DEV_WEARABLE_HEADSET = 1028
    const val DEV_HANDSFREE = 1032
    const val DEV_MICROPHONE = 1040
    const val DEV_LOUDSPEAKER = 1044
    const val DEV_HEADPHONES = 1048
    const val DEV_PORTABLE_AUDIO = 1052
    const val DEV_CAR_AUDIO = 1056
    const val DEV_HIFI_AUDIO = 1064
    const val DEV_DISPLAY_LOUDSPEAKER = 1084
    const val DEV_GAMING_TOY = 1096
    const val DEV_HEARING_AID = 1100
    const val DEV_COMPUTER_WEARABLE = 280
    const val DEV_WEARABLE_UNCATEGORIZED = 1792
    const val DEV_WEARABLE_WRIST_WATCH = 1796
    const val DEV_WEARABLE_PAGER = 1800
    const val DEV_WEARABLE_HELMET = 1808
    const val DEV_WEARABLE_GLASSES = 1812
    const val DEV_TOY_GAME = 2068

    private fun has(name: String, vararg words: String): Boolean =
        words.any { name.contains(it) }

    private fun hasWord(name: String, vararg words: String): Boolean =
        words.any {
            Regex("(^|[^a-z])" + Regex.escape(it) + "([^a-z]|$)")
                .containsMatchIn(name)
        }

    fun classify(
        majorClass: Int,
        deviceClass: Int,
        rawName: String?,
        profile: BtProfile = BtProfile.ACL,
        override: BtKind? = null
    ): BtKind {
        if (override != null) return override
        val name = (rawName ?: "").lowercase().trim()
            .removeSuffix("(ble)").removeSuffix("-le").trim()
        // Strong name patterns (word-boundary for short tokens).
        if (hasWord(name, "bud", "buds", "earbud", "earbuds") ||
            has(
                name, "airpod", "pixel bud", "galaxy bud",
                "nothing ear", "wf-", "wf1000", "tws", "earphone"
            )
        ) return BtKind.BUDS
        if (has(
                name, "watch", "smartwatch", "amazfit", "garmin",
                "fitbit", "mi band", "smart band", "galaxy fit"
            ) || hasWord(name, "band")
        ) return BtKind.WATCH
        if (has(
                name, "gamepad", "controller", "dualshock",
                "dualsense", "xbox", "joy-con", "joycon", "8bitdo"
            )
        ) return BtKind.GAMEPAD
        if (has(name, "keyboard", "keychron", "k380", "k480", "k780")
        ) return BtKind.KEYBOARD
        if (has(name, "mouse", "mx master", "mx anywhere", "trackpad")
        ) return BtKind.MOUSE
        if (has(
                name, "car audio", "car stereo", "car kit",
                "uconnect", "vehicle"
            ) || name.startsWith("car ") || name.endsWith(" car") ||
            (name.contains("bluetooth audio") &&
                deviceClass == DEV_HANDSFREE)
        ) return BtKind.CAR
        if (has(
                name, "speaker", "soundbar", "soundlink", "boombox",
                "homepod", "echo", "nest audio", "partybox"
            )
        ) return BtKind.SPEAKER
        if (has(
                name, "headphone", "headset", "over-ear", "wh-",
                "neckband", "quietcomfort", "hearing aid"
            )
        ) return BtKind.HEADPHONES
        // Profile that fired.
        when (profile) {
            BtProfile.HID -> return when {
                deviceClass and 0x40 != 0 &&
                    majorClass == MAJOR_PERIPHERAL -> BtKind.KEYBOARD
                deviceClass and 0x80 != 0 &&
                    majorClass == MAJOR_PERIPHERAL -> BtKind.MOUSE
                else -> BtKind.GENERIC
            }
            BtProfile.HFP -> return if (
                deviceClass == DEV_CAR_AUDIO
            ) BtKind.CAR else BtKind.HEADPHONES
            BtProfile.A2DP, BtProfile.LE_AUDIO,
            BtProfile.AUDIO_ROUTE -> {
                // Audio family; class decides below, default
                // headphones (never guess buds).
                val byClass = byClass(majorClass, deviceClass)
                return if (byClass == BtKind.GENERIC) {
                    BtKind.HEADPHONES
                } else byClass
            }
            BtProfile.ACL -> Unit
        }
        return byClass(majorClass, deviceClass)
    }

    private fun byClass(majorClass: Int, deviceClass: Int): BtKind =
        when (deviceClass) {
            DEV_WEARABLE_WRIST_WATCH, DEV_WEARABLE_UNCATEGORIZED,
            DEV_WEARABLE_PAGER, DEV_WEARABLE_HELMET,
            DEV_WEARABLE_GLASSES, DEV_COMPUTER_WEARABLE -> BtKind.WATCH
            DEV_CAR_AUDIO -> BtKind.CAR
            DEV_LOUDSPEAKER, DEV_HIFI_AUDIO, DEV_PORTABLE_AUDIO,
            DEV_DISPLAY_LOUDSPEAKER -> BtKind.SPEAKER
            DEV_HEADPHONES, DEV_WEARABLE_HEADSET, DEV_HANDSFREE,
            DEV_HEARING_AID -> BtKind.HEADPHONES
            DEV_GAMING_TOY, DEV_TOY_GAME -> BtKind.GAMEPAD
            DEV_MICROPHONE -> BtKind.GENERIC
            else -> when {
                majorClass == MAJOR_PERIPHERAL -> {
                    val minor = deviceClass and 0xFC
                    when {
                        minor == 0x08 || minor == 0x04 ->
                            BtKind.GAMEPAD
                        minor and 0x40 != 0 -> BtKind.KEYBOARD
                        minor and 0x80 != 0 -> BtKind.MOUSE
                        else -> BtKind.GENERIC
                    }
                }
                majorClass == MAJOR_WEARABLE -> BtKind.WATCH
                majorClass == MAJOR_AUDIO_VIDEO -> BtKind.HEADPHONES
                majorClass == MAJOR_TOY -> BtKind.GAMEPAD
                else -> BtKind.GENERIC
            }
        }

    /** Audio kinds use the Headphones quick-alert toggle;
     *  everything else uses the Bluetooth toggle. */
    fun isAudio(kind: BtKind): Boolean = kind in setOf(
        BtKind.BUDS, BtKind.HEADPHONES, BtKind.SPEAKER
    )
}

/**
 * Per-device connect state (FIX4211-BUDS §6.2): fire only on a
 * real transition, so ACL+profile double reports and late
 * second drops produce one capsule. Battery is fresh-only.
 */
object BtStateLogic {
    enum class Decision { FIRE_CONNECT, FIRE_DISCONNECT, SUPPRESS }

    fun decide(
        wasConnected: Boolean,
        connected: Boolean
    ): Decision = when {
        connected && !wasConnected -> Decision.FIRE_CONNECT
        !connected && wasConnected -> Decision.FIRE_DISCONNECT
        else -> Decision.SUPPRESS
    }

    /** Battery shown only if reported within 10 minutes. */
    fun freshBattery(
        level: Int?,
        reportedAtMs: Long,
        nowMs: Long
    ): Int? {
        val valid = BudsLogic.validBattery(level) ?: return null
        if (reportedAtMs <= 0L) return null
        return if (nowMs - reportedAtMs in 0..600_000L) valid else null
    }

    /** Right-slot battery colour band: 0 green, 1 amber, 2 red. */
    fun batteryBand(level: Int): Int = when {
        level >= 30 -> 0
        level >= 15 -> 1
        else -> 2
    }

    /**
     * Merge two reports of one transition (QA v4.2.11): a later
     * route with no class info (audio-route default HEADPHONES /
     * GENERIC) must not downgrade a specific kind an earlier
     * ACL/profile report already knew (speaker, car, buds...).
     */
    fun mergeKind(existing: BtKind, incoming: BtKind): BtKind {
        fun rank(kind: BtKind): Int = when (kind) {
            BtKind.GENERIC -> 0
            BtKind.HEADPHONES -> 1
            else -> 2
        }
        return if (rank(incoming) >= rank(existing)) {
            incoming
        } else existing
    }
}

/**
 * Capsule motion/geometry tokens from the measured study (video
 * expressive-all-animations). Pure functions of elapsed time so
 * every value is JVM-testable; Compose adapters in
 * OverlayController / IslandPill only read them.
 */
object CapsulePolishLogic {
    // Arrival bounce: width +9.5% peaking ~350ms, settled 550ms;
    // height +3% on the same phase.
    const val BOUNCE_PEAK_MS = 350L
    const val BOUNCE_SETTLE_MS = 550L
    const val BOUNCE_WIDTH_OVERSHOOT = 0.095f
    const val BOUNCE_HEIGHT_OVERSHOOT = 0.03f

    // Perimeter arc: top-centre, clockwise, ~700ms through the
    // measured fractions; exit undraws counter-clockwise ~530ms
    // with the content fading over the last 150ms.
    const val ARC_MS = 700L
    const val EXIT_MS = 530L
    const val EXIT_CONTENT_FADE_MS = 150L
    val ARC_KEYFRAMES: List<Pair<Long, Float>> = listOf(
        0L to 0f, 200L to 0.38f, 333L to 0.72f,
        467L to 0.90f, 700L to 1f
    )

    // Glow stack: (stroke dp, alpha /255), widest first.
    const val CORE_STROKE_DP = 2.5f
    val glowLayers: List<Pair<Float, Int>> = listOf(
        5.5f to 50, 3.6f to 120, CORE_STROKE_DP to 255
    )

    // Slot centres 22dp from each shell edge; glyphs 17-18dp.
    const val SLOT_CENTRE_DP = 22f
    const val GLYPH_DP = 18f
    const val MARK_DP = 17f

    const val OFF_OUTLINE_ARGB = 0xFFEBEBF5L
    const val SLASH_RED_ARGB = 0xFFFF2D55L
    const val LOW_BATTERY_RED_ARGB = 0xFFFF2D55L
    const val UPDATE_PURPLE_ARGB = 0xFF9D7BFFL
    const val UPDATE_MINT_ARGB = 0xFF8BFED6L

    private fun smoothstep(x: Float): Float {
        val t = x.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /** Bounce envelope 0 -> 1 at [BOUNCE_PEAK_MS] -> 0 settled. */
    fun bounceEnvelope(elapsedMs: Long): Float = when {
        elapsedMs <= 0L -> 0f
        elapsedMs < BOUNCE_PEAK_MS ->
            smoothstep(elapsedMs.toFloat() / BOUNCE_PEAK_MS)
        elapsedMs < BOUNCE_SETTLE_MS -> 1f - smoothstep(
            (elapsedMs - BOUNCE_PEAK_MS).toFloat() /
                (BOUNCE_SETTLE_MS - BOUNCE_PEAK_MS)
        )
        else -> 0f
    }

    fun widthScale(elapsedMs: Long): Float =
        1f + BOUNCE_WIDTH_OVERSHOOT * bounceEnvelope(elapsedMs)

    fun heightScale(elapsedMs: Long): Float =
        1f + BOUNCE_HEIGHT_OVERSHOOT * bounceEnvelope(elapsedMs)

    /** Arc fraction drawn clockwise from top-centre at [elapsedMs]
     *  (piecewise-linear through the measured keyframes). */
    fun arcFractionAt(elapsedMs: Long): Float {
        if (elapsedMs <= 0L) return 0f
        if (elapsedMs >= ARC_MS) return 1f
        for (i in 1 until ARC_KEYFRAMES.size) {
            val (t1, f1) = ARC_KEYFRAMES[i]
            if (elapsedMs <= t1) {
                val (t0, f0) = ARC_KEYFRAMES[i - 1]
                val p = (elapsedMs - t0).toFloat() / (t1 - t0)
                return f0 + (f1 - f0) * p
            }
        }
        return 1f
    }

    /** Exit: the arc endpoint retreats counter-clockwise (reverse
     *  of the draw) over [EXIT_MS]; segment stays [0, fraction]. */
    fun exitArcFractionAt(elapsedMs: Long): Float {
        if (elapsedMs <= 0L) return 1f
        if (elapsedMs >= EXIT_MS) return 0f
        return 1f - arcFractionAt(elapsedMs * ARC_MS / EXIT_MS)
    }

    /** Content holds, then fades over the last 150ms of exit. */
    fun exitContentAlphaAt(elapsedMs: Long): Float {
        val fadeStart = EXIT_MS - EXIT_CONTENT_FADE_MS
        if (elapsedMs <= fadeStart) return 1f
        if (elapsedMs >= EXIT_MS) return 0f
        return 1f - (elapsedMs - fadeStart).toFloat() /
            EXIT_CONTENT_FADE_MS
    }

    // -- App-update celebration: 300 appear + 2000 visible + 800
    // exit. Dot -> half shell -> bounce; purple arrow travels
    // left -> right, morphs to a mint tick, tick travels right
    // with sparkles.
    const val UPDATE_APPEAR_MS = 300L
    const val UPDATE_VISIBLE_MS = 2000L
    const val UPDATE_EXIT_MS = 800L
    const val UPDATE_HALF_SHELL_MS = 150L
    const val UPDATE_ARROW_START_MS = 300L
    const val UPDATE_ARROW_END_MS = 1100L
    const val UPDATE_MORPH_END_MS = 1500L
    const val UPDATE_TICK_END_MS = 2300L

    /** Shell width during the 300ms appear: dot -> half shell
     *  (150ms) -> full shell; the arrival bounce rides on top. */
    fun updateShellWidthDp(
        elapsedMs: Long, fullWidthDp: Float, dotWidthDp: Float
    ): Float = when {
        elapsedMs <= 0L -> dotWidthDp
        elapsedMs < UPDATE_HALF_SHELL_MS -> MorphMath.lerp(
            dotWidthDp, fullWidthDp / 2f,
            smoothstep(elapsedMs.toFloat() / UPDATE_HALF_SHELL_MS)
        )
        elapsedMs < UPDATE_APPEAR_MS -> MorphMath.lerp(
            fullWidthDp / 2f, fullWidthDp,
            smoothstep(
                (elapsedMs - UPDATE_HALF_SHELL_MS).toFloat() /
                    (UPDATE_APPEAR_MS - UPDATE_HALF_SHELL_MS)
            )
        )
        else -> fullWidthDp
    }

    enum class UpdatePhase {
        APPEAR, ARROW_TRAVEL, MORPH, TICK_TRAVEL, EXIT
    }

    fun updatePhaseAt(elapsedMs: Long): UpdatePhase = when {
        elapsedMs < UPDATE_ARROW_START_MS -> UpdatePhase.APPEAR
        elapsedMs < UPDATE_ARROW_END_MS -> UpdatePhase.ARROW_TRAVEL
        elapsedMs < UPDATE_MORPH_END_MS -> UpdatePhase.MORPH
        elapsedMs < UPDATE_TICK_END_MS -> UpdatePhase.TICK_TRAVEL
        else -> UpdatePhase.EXIT
    }

    /** Glyph centre as a fraction of the slot-to-slot travel:
     *  0 = left slot, 1 = right slot. Arrow crosses left->right,
     *  morphs in place at the right slot, tick then travels right
     *  past the slot during tick-travel/exit. */
    fun updateGlyphTravelAt(elapsedMs: Long): Float = when {
        elapsedMs < UPDATE_ARROW_START_MS -> 0f
        elapsedMs < UPDATE_ARROW_END_MS -> smoothstep(
            (elapsedMs - UPDATE_ARROW_START_MS).toFloat() /
                (UPDATE_ARROW_END_MS - UPDATE_ARROW_START_MS)
        )
        elapsedMs < UPDATE_MORPH_END_MS -> 1f
        elapsedMs < UPDATE_TICK_END_MS -> 1f + 0.18f * smoothstep(
            (elapsedMs - UPDATE_MORPH_END_MS).toFloat() /
                (UPDATE_TICK_END_MS - UPDATE_MORPH_END_MS)
        )
        else -> 1.18f + 0.35f * smoothstep(
            (elapsedMs - UPDATE_TICK_END_MS).toFloat() /
                UPDATE_EXIT_MS
        )
    }

    /** 0 = purple arrow, 1 = mint tick (morph window). */
    fun updateMorphAt(elapsedMs: Long): Float = when {
        elapsedMs < UPDATE_ARROW_END_MS -> 0f
        elapsedMs < UPDATE_MORPH_END_MS -> smoothstep(
            (elapsedMs - UPDATE_ARROW_END_MS).toFloat() /
                (UPDATE_MORPH_END_MS - UPDATE_ARROW_END_MS)
        )
        else -> 1f
    }

    /** Sparkles ride the tick: in with the morph, out on exit. */
    fun updateSparkleAlphaAt(elapsedMs: Long): Float = when {
        elapsedMs < UPDATE_ARROW_END_MS -> 0f
        elapsedMs < UPDATE_MORPH_END_MS -> updateMorphAt(elapsedMs)
        elapsedMs < UPDATE_TICK_END_MS -> 1f
        else -> (1f - (elapsedMs - UPDATE_TICK_END_MS).toFloat() /
            UPDATE_EXIT_MS).coerceIn(0f, 1f)
    }
}

/** Download/upload completion + charging-arc tween decisions. */
object ProgressAnimLogic {
    /** True only on the transition into complete (not every poll). */
    fun justCompleted(previousPercent: Int, percent: Int): Boolean =
        previousPercent in 0..99 && percent >= 100

    fun isComplete(percent: Int): Boolean = percent >= 100

    /**
     * Charging arc percent-change tween under the same identity.
     * On appear/identity change the arc sweeps 0 -> fraction over
     * ChargingArcLogic.SWEEP_MS (550ms) — it never snaps.
     */
    fun arcShouldTween(
        previousIdentity: String?,
        identity: String?,
        previousFraction: Float,
        fraction: Float
    ): Boolean = identity != null && identity == previousIdentity &&
        previousFraction >= 0f && previousFraction != fraction
}

// ---------------------------------------------------------------------------
// v4.2.4 pure logic (FIX424-*). One section per issue; Android/Compose
// code stays a thin adapter so every decision is JVM-testable.
// ---------------------------------------------------------------------------

/** Stack scroll viewport + indicator (FIX424-STACK-SCROLL §2.1/§2.5). */
object StackScrollLogic {
    const val CAP_FRACTION = 0.70f
    const val BOTTOM_MARGIN_DP = 16f
    const val CONTENT_BOTTOM_PAD_DP = 14f

    fun viewportDp(
        contentDp: Float, screenHeightDp: Float, expandedTopDp: Float
    ): Float {
        val cap = minOf(
            screenHeightDp * CAP_FRACTION,
            screenHeightDp - expandedTopDp - BOTTOM_MARGIN_DP
        ).coerceAtLeast(0f)
        return minOf(contentDp.coerceAtLeast(0f), cap)
    }

    fun scrollable(contentDp: Float, viewportDp: Float): Boolean =
        contentDp > viewportDp + 0.5f

    data class Indicator(val thumbHeightDp: Float, val thumbTopDp: Float)

    /** Null = hidden (nothing to scroll). */
    fun indicator(
        contentDp: Float, viewportDp: Float,
        valuePx: Int, maxValuePx: Int
    ): Indicator? {
        if (maxValuePx <= 0 || contentDp <= 0f || viewportDp <= 0f) {
            return null
        }
        val trackH = (viewportDp - 32f).coerceAtLeast(0f)
        val thumbH = (viewportDp * viewportDp / contentDp)
            .coerceIn(28f, 72f).coerceAtMost(trackH.coerceAtLeast(28f))
        val frac = (valuePx.toFloat() / maxValuePx).coerceIn(0f, 1f)
        return Indicator(thumbH, 16f + (trackH - thumbH).coerceAtLeast(0f) * frac)
    }
}

/** One gesture arbiter for card + slider (FIX424-STACK-SCROLL §2.4). */
object GestureArbiter {
    enum class Lock { NONE, VERTICAL, HORIZONTAL }
    const val RATIO = 1.15f
    const val FORCE_SLOP_MULTIPLE = 1.6f

    fun lock(dx: Float, dy: Float, slop: Float): Lock {
        val adx = abs(dx); val ady = abs(dy)
        return when {
            ady >= slop && ady >= RATIO * adx -> Lock.VERTICAL
            adx >= slop && adx >= RATIO * ady -> Lock.HORIZONTAL
            maxOf(adx, ady) >= FORCE_SLOP_MULTIPLE * slop ->
                if (ady >= adx) Lock.VERTICAL else Lock.HORIZONTAL
            else -> Lock.NONE
        }
    }
}

/** Charging remain tokens (FIX424-STACK-SCROLL §3: font space glyph
 *  collapses, layout spacing cannot). */
object ChargingRemainLogic {
    fun tokens(text: String): List<String> =
        text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
}

/** Uniform pill size decision (FIX424-PILL-SIZE §5.1/§6). Takes the
 *  type/event as input and ignores it — that is the point: a future
 *  per-type branch fails the per-type test. */
object PillSizeLogic {
    data class Size(val widthDp: Float, val heightDp: Float)

    fun sizeFor(
        typeKey: String, calibWidth: Float, calibHeight: Float,
        screenWidthDp: Float
    ): Size {
        @Suppress("UNUSED_EXPRESSION") typeKey
        return Size(
            IslandGeometry.pillWidthDp(calibWidth, screenWidthDp),
            IslandGeometry.pillHeightDp(calibHeight)
        )
    }

    fun sizeForCapsule(
        eventName: String, calibWidth: Float, calibHeight: Float,
        screenWidthDp: Float
    ): Size = sizeFor(eventName, calibWidth, calibHeight, screenWidthDp)
}

/** One outline envelope for every pill (FIX424-PILL-SIZE §5.2). */
object PillOutlineLogic {
    const val INSET_DP = 3f
    const val STROKE_DP = 2f
    val outerExtentDp: Float get() = INSET_DP - STROKE_DP / 2f // 2dp

    /** Inset for a layer of [strokeDp] so its outer extent matches. */
    fun insetForStroke(strokeDp: Float): Float =
        outerExtentDp + strokeDp / 2f

    data class Outline(
        val arcFraction: Float, val insetDp: Float, val strokeDp: Float
    ) {
        val outerExtentDp: Float get() = insetDp - strokeDp / 2f
    }

    fun forType(typeKey: String, percent: Int = -1): Outline = Outline(
        arcFraction = if (typeKey == "charging") {
            PerimeterArc.fraction(percent)
        } else 1f,
        insetDp = INSET_DP, strokeDp = STROKE_DP
    )

    fun forCapsule(eventName: String): Outline {
        @Suppress("UNUSED_EXPRESSION") eventName
        return Outline(1f, INSET_DP, STROKE_DP)
    }

    /**
     * Voice pill arc (reference 2026-12-15): red segments on the
     * two stadium caps only — right cap fuller, left cap partial
     * — never the full perimeter (that is screen recording).
     * Fractions of the stadium perimeter path, which starts at
     * top-centre and runs clockwise: right cap ≈ .15–.35, left
     * cap ≈ .65–.85 at the uniform 136x41dp; inset a little
     * from each cap extreme as measured in the reference.
     */
    fun voiceArcSegments(): List<Pair<Float, Float>> =
        listOf(0.17f to 0.33f, 0.67f to 0.83f)
}

/** Fixed pill slots (FIX424-PILL-SIZE §5.3). */
object PillSlotLogic {
    const val PADDING_DP = 14f
    const val LEFT_SLOT_DP = 28f
    const val RIGHT_SLOT_DP = 56f
    const val LEFT_CENTRE_DP = PADDING_DP + LEFT_SLOT_DP / 2f // 28
    const val GLYPH_DP = 21f

    fun fitsAtWidth(pillWidthDp: Float): Boolean =
        PADDING_DP * 2 + LEFT_SLOT_DP + RIGHT_SLOT_DP <= pillWidthDp
}

/** Resting-state invariant (FIX424-PILL-SIZE §5.4). */
object PillRestingLogic {
    fun healNeeded(
        planKind: PillTransitionLogic.Kind, widthProgress: Float,
        contentFactor: Float, centreShiftDp: Float,
        expanded: Boolean, hasDisplayed: Boolean
    ): Boolean = planKind == PillTransitionLogic.Kind.NONE &&
        !expanded && hasDisplayed &&
        (widthProgress < 0.999f || contentFactor < 0.999f ||
            abs(centreShiftDp) > 0.01f)

    /** Capsule-exit shrink may proceed only if the leaving capsule
     *  is still the displayed pill after the delay. */
    fun capsuleExitMayShrink(
        displayedId: String?, leavingCapsuleId: String?
    ): Boolean = displayedId != null && displayedId == leavingCapsuleId
}

/** Quick-alert preemption (FIX424-QUICK-ALERT §2). */
object CapsulePreemptLogic {
    enum class Action { PRESENT, REPLACE, REFRESH, PEND, IGNORE }

    fun decide(
        showingEvent: String?, expanded: Boolean,
        incomingEvent: String,
        enabled: Boolean, masterEnabled: Boolean
    ): Action = when {
        !enabled || !masterEnabled -> Action.IGNORE
        expanded -> Action.PEND
        showingEvent == null -> Action.PRESENT
        showingEvent == incomingEvent -> Action.REFRESH
        else -> Action.REPLACE
    }

    fun visibleMs(eventName: String, settingSeconds: Int): Long = when {
        eventName.startsWith("SOUND_PROFILE") -> 4000L
        eventName == "APP_UPDATED" ->
            CapsulePolishLogic.UPDATE_VISIBLE_MS
        else -> settingSeconds.coerceAtLeast(1) * 1000L
    }

    /** Appear window: app-update dot->half->bounce 300ms;
     *  every other capsule the 700ms perimeter arc. */
    fun appearMs(eventName: String): Long =
        if (eventName == "APP_UPDATED") {
            CapsulePolishLogic.UPDATE_APPEAR_MS
        } else CapsulePolishLogic.ARC_MS

    /** Exit window: app-update celebration 800ms; every other
     *  capsule the 530ms counter-clockwise undraw. */
    fun disappearMs(eventName: String): Long =
        if (eventName == "APP_UPDATED") {
            CapsulePolishLogic.UPDATE_EXIT_MS
        } else CapsulePolishLogic.EXIT_MS

    /** DISAPPEARING start. Replaced/refreshed skip the appear window. */
    fun disappearAtMs(
        startMs: Long, eventName: String,
        settingSeconds: Int, replaced: Boolean
    ): Long = startMs +
        (if (replaced) 0L else appearMs(eventName)) +
        visibleMs(eventName, settingSeconds)

    fun isCapsuleId(id: String?): Boolean =
        id != null && id.startsWith("capsule:")

    fun shownId(
        capsuleEvent: String?, capsulePostedAt: Long,
        currentCardId: String?
    ): String? = if (capsuleEvent != null) {
        "capsule:$capsuleEvent:$capsulePostedAt"
    } else currentCardId
}

/** SystemUI torch notification filter (FIX424-TORCH-FILTER §2). */
object SystemUiTorchFilter {
    enum class Match { CHANNEL, TITLE, TEXT, TITLE_ACTION }

    private val ON_TEXT = Regex(
        """^(the )?(torch|flashlight)( is|:)?( turned)? on$"""
    )
    private val CHANNEL_SEGMENT = Regex(
        """(^|[._\-/])(torch|flashlight)([._\-/]|$)"""
    )
    private val TURN_OFF = setOf("turn off", "switch off", "tap to turn off")

    private fun norm(s: String): String =
        s.lowercase().trim().replace(Regex("""\s+"""), " ")
            .trimEnd('.', '!', ' ')

    fun match(
        pkg: String, channelId: String?, title: String, text: String,
        bigText: String, subText: String, actionLabels: List<String>
    ): Match? {
        if (pkg != "com.android.systemui") return null
        if (channelId != null &&
            CHANNEL_SEGMENT.containsMatchIn(channelId.lowercase())
        ) return Match.CHANNEL
        if (ON_TEXT.matches(norm(title))) return Match.TITLE
        if (listOf(text, bigText, subText).any { ON_TEXT.matches(norm(it)) }) {
            return Match.TEXT
        }
        if (norm(title) in setOf("torch", "flashlight") &&
            (norm(text) in TURN_OFF || norm(bigText) in TURN_OFF ||
                actionLabels.any { norm(it) in TURN_OFF })
        ) return Match.TITLE_ACTION
        return null
    }
}

/**
 * Elapsed/remaining anchor (FIX424-CLOCK §5.2, shared with
 * FIX424-RECORDING-CARD §4). Display is a pure function of the
 * anchor + monotonic elapsedRealtime; wall clock never ticks it.
 * A running stopwatch/recording can never sit at 00:00: with no
 * chronometer and no text it counts from first seen (rule D).
 */
/**
 * Tick phase alignment: 500ms UI ticks land on wall-clock half-second
 * boundaries instead of an arbitrary phase from composition start, so
 * second digits flip on the boundary (not up to 500ms late).
 */
object TickAlign {
    fun nextDelayMs(nowWallMs: Long, periodMs: Long = 500L): Long {
        if (periodMs <= 0L) return 500L
        val rem = ((nowWallMs % periodMs) + periodMs) % periodMs
        return (periodMs - rem).coerceIn(1L, periodMs)
    }
}

/** Shell exec output guard: hard cap so a chatty command cannot
 *  balloon memory / diag strings. */
object ShellOutputLogic {
    const val MAX_CHARS = 32_768
    const val TIMEOUT_MS = 10_000L
    fun cap(text: String, maxChars: Int = MAX_CHARS): String =
        if (text.length <= maxChars) text
        else text.take(maxChars) + "\n[truncated ${text.length - maxChars} chars]"
}

object ElapsedAnchorLogic {
    enum class Source {
        CHRONOMETER_WHEN, TEXT_AT_POST, TEXT_AT_RECEIPT,
        FIRST_SEEN, PAUSED_TEXT, START_CHANNEL_POST, NONE
    }

    data class Anchor(
        val directionUp: Boolean,
        /** Up: elapsedRealtime base. Down: elapsedRealtime deadline. */
        val anchorElapsedMs: Long,
        val paused: Boolean,
        val frozenMs: Long,
        val source: Source
    )

    data class Derived(val anchor: Anchor, val reanchor: String)

    private fun confidence(source: Source): Int = when (source) {
        Source.CHRONOMETER_WHEN -> 3
        Source.TEXT_AT_POST, Source.TEXT_AT_RECEIPT -> 2
        Source.FIRST_SEEN -> 1
        Source.START_CHANNEL_POST -> 3
        Source.PAUSED_TEXT -> 2
        Source.NONE -> 0
    }

    /** "04:05" / "1:02:03" / "00:03.42" -> ms, null if no token. */
    fun parseTimeMs(text: String): Long? {
        val m = Regex("""(\d{1,2}):(\d{2})(?::(\d{2}))?(?:\.(\d{1,2}))?""")
            .find(text.trim()) ?: return null
        val a = m.groupValues[1].toLong()
        val b = m.groupValues[2].toLong()
        val c = m.groupValues[3].toLongOrNull()
        val frac = m.groupValues[4]
        val fracMs = when (frac.length) {
            1 -> frac.toLong() * 100
            2 -> frac.toLong() * 10
            else -> 0L
        }
        val sec = if (c != null) a * 3600 + b * 60 + c else a * 60 + b
        return sec * 1000 + fracMs
    }

    fun extractTimeToken(title: String, text: String): String =
        Regex("""\d{1,2}:\d{2}(:\d{2})?""").find(title)?.value
            ?: Regex("""\d{1,2}:\d{2}(:\d{2})?""").find(text)?.value ?: ""

    fun displayedMs(anchor: Anchor, elapsedNowMs: Long): Long = when {
        anchor.paused -> anchor.frozenMs.coerceAtLeast(0)
        anchor.directionUp ->
            (elapsedNowMs - anchor.anchorElapsedMs).coerceAtLeast(0)
        else -> (anchor.anchorElapsedMs - elapsedNowMs).coerceAtLeast(0)
    }

    fun derive(
        isTimer: Boolean, paused: Boolean,
        showChronometer: Boolean, countDown: Boolean,
        whenMs: Long, textMs: Long?, postTimeMs: Long,
        wallNowMs: Long, elapsedNowMs: Long, isNew: Boolean,
        previous: Anchor? = null, forceReanchor: Boolean = false
    ): Derived {
        val directionUp = !isTimer
        val previousDisplayed = previous?.let {
            displayedMs(it, elapsedNowMs)
        }
        val derived: Anchor = when {
            paused -> Anchor(
                directionUp, elapsedNowMs, true,
                frozenMs = textMs ?: previousDisplayed ?: 0L,
                source = Source.PAUSED_TEXT
            )
            showChronometer && whenMs > 0 && saneWhen(
                isTimer, countDown, whenMs, wallNowMs
            ) -> Anchor(
                directionUp,
                anchorElapsedMs = if (directionUp) {
                    elapsedNowMs - (wallNowMs - whenMs)
                } else {
                    elapsedNowMs + (whenMs - wallNowMs)
                },
                paused = false, frozenMs = 0L,
                source = Source.CHRONOMETER_WHEN
            )
            textMs != null -> {
                val staleReplay = !isNew && postTimeMs > 0 &&
                    wallNowMs - postTimeMs > 10 * 60_000L
                val baseElapsed = if (staleReplay || postTimeMs <= 0) {
                    elapsedNowMs
                } else {
                    elapsedNowMs - (wallNowMs - postTimeMs)
                }
                Anchor(
                    directionUp,
                    anchorElapsedMs = if (directionUp) {
                        baseElapsed - textMs
                    } else baseElapsed + textMs,
                    paused = false, frozenMs = 0L,
                    source = if (staleReplay) {
                        Source.TEXT_AT_RECEIPT
                    } else Source.TEXT_AT_POST
                )
            }
            isTimer -> Anchor(
                directionUp, elapsedNowMs, false, 0L, Source.NONE
            )
            else -> Anchor(
                directionUp, elapsedNowMs, false, 0L, Source.FIRST_SEEN
            )
        }
        if (previous == null || forceReanchor) {
            return Derived(derived, "new")
        }
        if (previous.paused != derived.paused ||
            previous.directionUp != derived.directionUp
        ) {
            return Derived(derived, "transition")
        }
        val derivedDisplayed = displayedMs(derived, elapsedNowMs)
        val prevDisplayed = previousDisplayed ?: derivedDisplayed
        // Static-text repost must never reset a running count to
        // zero (FIX424-CLOCK test 12): a lower-confidence source
        // claiming much less elapsed than already shown is stale.
        if (!derived.paused && directionUp &&
            derived.source != Source.CHRONOMETER_WHEN &&
            derivedDisplayed < prevDisplayed - 2000L
        ) {
            return Derived(previous, "kept")
        }
        if (kotlin.math.abs(derivedDisplayed - prevDisplayed) <= 2000L &&
            confidence(derived.source) <= confidence(previous.source)
        ) {
            return Derived(previous, "kept")
        }
        return Derived(derived, "new")
    }

    private fun saneWhen(
        isTimer: Boolean, countDown: Boolean,
        whenMs: Long, wallNowMs: Long
    ): Boolean {
        val sevenDays = 7L * 24 * 60 * 60 * 1000
        return if (isTimer || countDown) {
            whenMs >= wallNowMs - 2000 && whenMs - wallNowMs <= sevenDays
        } else {
            whenMs <= wallNowMs + 2000 && wallNowMs - whenMs <= sevenDays
        }
    }

    /** Card: MM:SS under 1h, HH:MM:SS at/over. */
    fun formatCard(ms: Long): String {
        val sec = (ms.coerceAtLeast(0)) / 1000
        return if (sec >= 3600) ClockFormat.hms(sec)
        else "%02d:%02d".format(sec / 60, sec % 60)
    }

    /** Pill: MM:SS under 1h, H:MM:SS at/over. */
    fun formatPill(ms: Long): String {
        val sec = (ms.coerceAtLeast(0)) / 1000
        return if (sec >= 3600) {
            "%d:%02d:%02d".format(sec / 3600, (sec % 3600) / 60, sec % 60)
        } else "%02d:%02d".format(sec / 60, sec % 60)
    }

    fun formatClockCard(ms: Long, isTimer: Boolean): String =
        if (isTimer) formatCard(ms)
        else ClockFormat.hms((ms.coerceAtLeast(0)) / 1000)
}

/** Clock package + content classification (FIX424-CLOCK §5.1). */
object ClockClassifyLogic {
    fun isClockPackage(pkg: String): Boolean =
        pkg in setOf(
            "com.google.android.deskclock", "com.android.deskclock",
            "app.expressiveclock", "app.expressiveclock.debug",
            "com.oplus.alarmclock", "com.oppo.alarmclock",
            "com.oneplus.deskclock", "com.coloros.clock",
            "com.coloros.alarmclock"
        ) || pkg.contains("deskclock") ||
            (pkg.contains("clock") && pkg.contains("coloros"))

    fun hasSignal(
        category: String, showChronometer: Boolean,
        actionKinds: List<ActionMatch.Kind>, title: String, text: String
    ): String? = when {
        category == "stopwatch" -> "category"
        showChronometer -> "chronometer"
        actionKinds.any {
            it in setOf(
                ActionMatch.Kind.PAUSE, ActionMatch.Kind.RESUME,
                ActionMatch.Kind.LAP, ActionMatch.Kind.RESET,
                ActionMatch.Kind.ADD_MINUTE
            )
        } -> "actions"
        Regex("stopwatch|timer|elapsed", RegexOption.IGNORE_CASE)
            .containsMatchIn("$title $text") -> "text"
        else -> null
    }

    fun kind(
        countDown: Boolean, actionKinds: List<ActionMatch.Kind>,
        category: String, title: String, text: String
    ): String = when {
        countDown -> "timer"
        ActionMatch.Kind.ADD_MINUTE in actionKinds -> "timer"
        ActionMatch.Kind.LAP in actionKinds -> "stopwatch"
        category == "stopwatch" -> "stopwatch"
        title.contains("timer", true) || text.contains("timer", true) ->
            "timer"
        else -> "stopwatch"
    }

    /** Paused inference incl. no-actions frozen-text shape. */
    fun isPaused(
        actionKinds: List<ActionMatch.Kind>, showChronometer: Boolean,
        hasTimeText: Boolean
    ): Boolean = when {
        ActionMatch.Kind.RESUME in actionKinds &&
            ActionMatch.Kind.PAUSE !in actionKinds -> true
        actionKinds.isEmpty() && !showChronometer && hasTimeText -> true
        else -> false
    }
}

/**
 * Screen-recording classification. STRICT gate (2026-12-15 voice
 * misclassification fix): only the proven ColorOS shape counts —
 * package com.oplus.screenrecorder on its known start/init
 * channels. The old capture net (any com.oplus./com.coloros./
 * SystemUI package + generic "recording" word / "record" channel
 * + chronometer/actions) swallowed the ColorOS voice recorder
 * (com.coloros.soundrecorder / com.oplus.soundrecorder), whose
 * ongoing "Recording" notification classified CONTROL before the
 * voice branch ever ran. No phrase, chronometer, action or
 * package-substring signal may create a screen-recording card.
 */
object ScreenRecLogic {
    enum class Verdict { CONTROL, BACKGROUND_NOTICE, TERMINAL, NONE }
    enum class RecActionKind { PAUSE, RESUME, END, OTHER }

    const val PACKAGE = "com.oplus.screenrecorder"
    const val START_CHANNEL = "start_record_channel_id"
    const val INIT_CHANNEL = "init_record_channel_id"

    fun isRecorderPackage(pkg: String): Boolean = pkg == PACKAGE

    /** Widened matcher (FIX425): symbols, OEM wording and icon
     *  resource names classify even with empty/localised titles. */
    fun recActionKind(
        label: String, semanticAction: Int = 0, iconName: String = ""
    ): RecActionKind {
        @Suppress("UNUSED_EXPRESSION") semanticAction
        val l = label.trim().lowercase()
        when (l) {
            "pause" -> return RecActionKind.PAUSE
            "resume" -> return RecActionKind.RESUME
            "stop", "end", "finish", "done" -> return RecActionKind.END
        }
        val byLabel = when {
            l.contains("pause") || l.contains("⏸") ->
                RecActionKind.PAUSE
            l.contains("resume") || l.contains("continue") ||
                l.contains("▶") -> RecActionKind.RESUME
            l.contains("stop") || l.contains("finish") ||
                l.contains("done") || l.contains("save") ||
                l.contains("terminate") || l.contains("complete") ||
                l.contains("■") ||
                (l.contains("end") && !l.contains("send")) ||
                l == "close" || l == "exit" || l == "quit" ->
                RecActionKind.END
            else -> RecActionKind.OTHER
        }
        if (byLabel != RecActionKind.OTHER) return byLabel
        val i = iconName.lowercase()
        return when {
            i.contains("pause") -> RecActionKind.PAUSE
            i.contains("play") || i.contains("resume") ->
                RecActionKind.RESUME
            i.contains("stop") || i.contains("finish") ||
                i.contains("square") || i.contains("end") ->
                RecActionKind.END
            else -> RecActionKind.OTHER
        }
    }

    /** Candidate = proven package on a known channel only.
     *  Title/text/category/ongoing/chronometer/actions are
     *  deliberately ignored: generic "recording" wording from
     *  voice recorders (or any other app) is never a candidate,
     *  so it falls through to the voice branch / generic. */
    fun isCandidate(
        pkg: String, title: String, text: String, category: String,
        ongoing: Boolean, showChronometer: Boolean,
        actionLabels: List<String> = emptyList(),
        channelId: String = ""
    ): Boolean {
        @Suppress("UNUSED_EXPRESSION") title
        @Suppress("UNUSED_EXPRESSION") text
        @Suppress("UNUSED_EXPRESSION") category
        @Suppress("UNUSED_EXPRESSION") ongoing
        @Suppress("UNUSED_EXPRESSION") showChronometer
        @Suppress("UNUSED_EXPRESSION") actionLabels
        return isRecorderPackage(pkg) &&
            (channelId == START_CHANNEL || channelId == INIT_CHANNEL)
    }

    /** Position fallback for still-OTHER actions in a live session:
     *  exactly 2 => [toggle, END]; single OTHER stays OTHER (honest
     *  single control, never guessed); 3+ only fills around a known
     *  END. Play means RESUME only paused or with an END sibling. */
    fun classifyActions(
        labels: List<String>, iconNames: List<String> = emptyList(),
        paused: Boolean = false
    ): List<RecActionKind> {
        val kinds = labels.mapIndexed { i, label ->
            var k = recActionKind(label, 0, iconNames.getOrNull(i) ?: "")
            if (k == RecActionKind.OTHER &&
                label.trim().lowercase() == "play"
            ) k = RecActionKind.RESUME
            k
        }.toMutableList()
        labels.forEachIndexed { i, label ->
            if (label.trim().lowercase() == "play" && !paused &&
                RecActionKind.END !in kinds
            ) kinds[i] = RecActionKind.OTHER
        }
        val otherIdx = kinds.indices.filter { kinds[it] == RecActionKind.OTHER }
        when {
            kinds.size == 2 && otherIdx.size == 2 -> {
                kinds[0] = if (paused) RecActionKind.RESUME
                else RecActionKind.PAUSE
                kinds[1] = RecActionKind.END
            }
            kinds.size >= 3 && RecActionKind.END in kinds -> {
                val endAt = kinds.indexOf(RecActionKind.END)
                otherIdx.firstOrNull { it < endAt }?.let {
                    kinds[it] = if (paused) RecActionKind.RESUME
                    else RecActionKind.PAUSE
                }
            }
        }
        return kinds
    }

    fun classify(
        pkg: String, title: String, text: String, category: String,
        ongoing: Boolean, showChronometer: Boolean,
        actionKinds: List<RecActionKind>, channelId: String = ""
    ): Verdict {
        // Proven ColorOS shape only: start = live control card
        // (channel wins over its "running in the background"
        // title), init = preparing, no card yet. Every other
        // package/channel/phrase is NONE here — voice recorders
        // get their own voice card, the rest generic handling.
        // BACKGROUND_NOTICE/TERMINAL are retained in the enum
        // for session bookkeeping compatibility, never returned.
        @Suppress("UNUSED_EXPRESSION") title
        @Suppress("UNUSED_EXPRESSION") text
        @Suppress("UNUSED_EXPRESSION") category
        @Suppress("UNUSED_EXPRESSION") ongoing
        @Suppress("UNUSED_EXPRESSION") showChronometer
        @Suppress("UNUSED_EXPRESSION") actionKinds
        if (!isRecorderPackage(pkg)) return Verdict.NONE
        return when (channelId) {
            START_CHANNEL -> Verdict.CONTROL
            else -> Verdict.NONE
        }
    }

    fun isPaused(
        actionKinds: List<RecActionKind>, title: String, text: String
    ): Boolean {
        val resume = RecActionKind.RESUME in actionKinds
        val pause = RecActionKind.PAUSE in actionKinds
        if (resume && !pause) return true
        return "$title $text".contains("paused", true) && !pause
    }

    /** First action per kind wins. */
    fun firstPerKind(
        kinds: List<RecActionKind>
    ): Map<RecActionKind, Int> {
        val out = mutableMapOf<RecActionKind, Int>()
        kinds.forEachIndexed { i, k ->
            if (k != RecActionKind.OTHER && k !in out) out[k] = i
        }
        return out
    }
}

/**
 * Voice-recorder classification (2026-12-15): the mirror gate.
 * Known voice packages (Google Recorder, ColorOS/Oplus sound
 * recorder, OEM equivalents) always get the voice card.
 * Unknown packages need a voice/audio/sound-specific phrase, or
 * a voice/audio/sound package hint plus a pause/stop/resume
 * action. Bare "recording…", "currently recording", "recording
 * in progress/paused" and a bare "recorder" package hint are
 * deliberately NOT signals — they are exactly what screen
 * recorders post, and must never become a voice card either.
 * Any screen-recording package/phrase is excluded first.
 */
object VoiceRecLogic {
    val KNOWN_PACKAGES = setOf(
        "com.google.android.apps.recorder",
        "com.google.android.apps.recorder.debug",
        "com.google.android.soundrecorder",
        "com.coloros.soundrecorder",
        "com.oplus.soundrecorder",
        "com.oneplus.soundrecorder",
        "com.android.soundrecorder",
        "com.motorola.audiorecorder",
        "com.sec.android.app.voicenote",
        "com.samsung.android.app.voicenote",
        "com.samsung.android.soundrecorder",
        "com.miui.soundrecorder",
        "com.vivo.soundrecorder",
        "com.transsion.soundrecorder",
        "com.huawei.soundrecorder",
        "com.realme.soundrecorder",
        "com.android.recorder"
    )

    fun isVoiceRecorder(
        pkg: String, title: String, text: String,
        actionLabels: List<String> = emptyList()
    ): Boolean {
        val hay = "$title $text".lowercase()
        // Screen recording is never voice, whatever it says.
        if (pkg.contains("screenrecord", true) ||
            pkg.contains("screen_record", true) ||
            hay.contains("screen record")
        ) return false
        if (pkg in KNOWN_PACKAGES) return true
        val phrases = listOf(
            "voice recording", "voice memo", "voice note",
            "audio recording", "audio record",
            "sound recording", "sound record"
        )
        if (phrases.any { hay.contains(it) }) return true
        val pkgHints = listOf(
            "voice_note", "voicenote", "voice_memo", "voicememo",
            "voicerecorder", "voice_recorder", "soundmemo",
            "soundrecorder", "sound_recorder", "audiorecorder",
            "audio_record", "audiorecord"
        )
        return pkgHints.any { pkg.contains(it, true) } &&
            actionLabels.any {
                it.contains("pause", true) ||
                    it.contains("stop", true) ||
                    it.contains("resume", true)
            }
    }
}

/** Card gesture classification (FIX424-LIVE-DISMISS §2). */
object CardGestureLogic {
    enum class Gesture { DIRECT_DISMISS, LIVE_REVEAL, NONE }

    val LIVE_TYPES = setOf(
        "media", "charging", "flashlight", "clock", "screen_recording",
        "voice_recorder", "navigation", "progress_indication",
        "sports_score", "app_uninstalled"
    )

    /** Terminal live state (progress done/failed, voice saved,
     *  sports FT): direct-dismissible like a normal notification. */
    fun isTerminalState(
        typeKey: String, percent: Int, failed: Boolean,
        saved: Boolean, status: String
    ): Boolean = when (typeKey) {
        "progress_indication" -> percent >= 100 || failed
        "voice_recorder" -> saved
        "sports_score" -> status == "FT"
        else -> false
    }

    fun gestureFor(
        typeKey: String, hasSbnKey: Boolean, isPreview: Boolean,
        sheetOpen: Boolean, replyingThisCard: Boolean,
        isCall: Boolean, clearable: Boolean, isOngoing: Boolean,
        isOn: Boolean, terminalState: Boolean = false
    ): Gesture = when {
        isPreview || sheetOpen || replyingThisCard -> Gesture.NONE
        typeKey in setOf("volume", "brightness", "widget") -> Gesture.NONE
        typeKey == "flashlight" && !isOn -> Gesture.NONE
        // Terminal progress/voice/sports: direct-dismissible when
        // the shade notification is clearable (shows once, then
        // normal notification behaviour).
        terminalState && hasSbnKey && clearable && !isOngoing ->
            Gesture.DIRECT_DISMISS
        typeKey in LIVE_TYPES -> Gesture.LIVE_REVEAL
        isCall || isOngoing || (hasSbnKey && !clearable) ->
            Gesture.LIVE_REVEAL
        hasSbnKey && clearable -> Gesture.DIRECT_DISMISS
        else -> Gesture.NONE
    }
}

/** Pause/resume button honesty (QA v4.2.4): the button for the
 *  current state exists only if the matching real action exists —
 *  a paused card with only a Pause action must not show a dead
 *  Resume button, and vice versa. */
object PauseResumeLogic {
    fun visible(paused: Boolean, hasPause: Boolean, hasResume: Boolean): Boolean =
        if (paused) hasResume else hasPause
}

/** Live reveal geometry/decisions (FIX424-LIVE-DISMISS §3). */
object LiveRevealLogic {
    const val REVEAL_WIDTH_DP = 72f
    const val OPEN_THRESHOLD_DP = 36f
    const val CLOSE_THRESHOLD_DP = 28f
    const val FLING_DP_PER_SEC = 650f
    const val FLING_MIN_DP = 24f
    const val OVERSHOOT_CAP_DP = 18f
    const val LEFT_RUBBER_CAP_DP = 24f
    const val TIMEOUT_MS = 4_000L

    fun dragOffsetDp(rawOffsetDp: Float): Float = when {
        rawOffsetDp < 0f ->
            PillGestureReducer.cappedResistedOffset(
                rawOffsetDp, LEFT_RUBBER_CAP_DP
            )
        rawOffsetDp <= REVEAL_WIDTH_DP -> rawOffsetDp
        else -> REVEAL_WIDTH_DP +
            PillGestureReducer.cappedResistedOffset(
                rawOffsetDp - REVEAL_WIDTH_DP, OVERSHOOT_CAP_DP
            )
    }

    enum class RevealRelease { OPEN, CLOSE }

    fun decide(
        wasOpen: Boolean, offsetDp: Float, velocityDpPerSec: Float
    ): RevealRelease = when {
        !wasOpen && velocityDpPerSec <= -FLING_DP_PER_SEC ->
            RevealRelease.CLOSE
        wasOpen && velocityDpPerSec >= FLING_DP_PER_SEC ->
            RevealRelease.OPEN
        velocityDpPerSec >= FLING_DP_PER_SEC &&
            offsetDp >= FLING_MIN_DP -> RevealRelease.OPEN
        velocityDpPerSec <= -FLING_DP_PER_SEC &&
            offsetDp <= REVEAL_WIDTH_DP - 8f -> RevealRelease.CLOSE
        offsetDp >= if (wasOpen) CLOSE_THRESHOLD_DP
        else OPEN_THRESHOLD_DP -> RevealRelease.OPEN
        else -> RevealRelease.CLOSE
    }

    fun fraction(offsetDp: Float): Float =
        (offsetDp / REVEAL_WIDTH_DP).coerceIn(0f, 1f)

    fun trayAlpha(f: Float): Float =
        ((f - 0.20f) / 0.80f).coerceIn(0f, 1f)

    fun trayScale(f: Float): Float = 0.84f + 0.16f * f.coerceIn(0f, 1f)

    fun trayTranslationDp(f: Float): Float =
        -10f * (1f - f.coerceIn(0f, 1f))

    fun labelAlpha(f: Float): Float =
        ((f - 0.55f) / 0.45f).coerceIn(0f, 1f)

    fun shouldTimeout(
        open: Boolean, openedAtMs: Long, lastTouchMs: Long, nowMs: Long
    ): Boolean = open &&
        nowMs - maxOf(openedAtMs, lastTouchMs) >= TIMEOUT_MS
}

/** Session-hide identity + publish decision
 *  (FIX424-NOTIF-HIDE §3.2/§4.2 + FIX424-LIVE-DISMISS §5.6/§5.7). */
object SessionHideLogic {
    const val GRACE_MS = 1500L

    data class SessionIdentity(
        val key: String, val pkg: String, val notifId: Int,
        val tagHash: String, val channelId: String, val category: String,
        val typeKey: String = ""
    )

    enum class SessionVia { KEY, PKG_ID_TAG, PKG_CHANNEL_CATEGORY }

    fun sessionMatch(
        record: SuppressionRecord, identity: SessionIdentity
    ): SessionVia? {
        if (record.kind != SuppressionKind.SESSION_HIDE) return null
        // Type-scoped matching (FIX425-NAV-DETECT): a hide of one
        // card type must never swallow another type sharing
        // pkg/channel/category (Maps promo vs navigation, recording
        // control vs background notice). Legacy empty typeKey matches.
        if (record.typeKey.isNotEmpty() &&
            identity.typeKey.isNotEmpty() &&
            record.typeKey != identity.typeKey
        ) return null
        val recordIsControl = record.typeKey == "screen_recording"
        return when {
            record.key == identity.key && record.key.isNotEmpty() ->
                SessionVia.KEY
            record.pkg == identity.pkg &&
                record.notifId == identity.notifId &&
                record.tagHash == identity.tagHash &&
                (record.notifId != 0 || record.tagHash.isNotEmpty()) ->
                SessionVia.PKG_ID_TAG
            // Tier 3 never for the recording control card: the
            // background notice shares pkg+channel+category.
            !recordIsControl && record.pkg == identity.pkg &&
                record.channelId.isNotEmpty() &&
                record.channelId == identity.channelId &&
                record.category == identity.category ->
                SessionVia.PKG_CHANNEL_CATEGORY
            else -> null
        }
    }

    sealed interface SessionDecision {
        data class Suppress(
            val record: SuppressionRecord, val via: SessionVia,
            val fpChangedIgnored: Boolean, val unstamp: Boolean = false,
            val updateAuxFlag: Boolean = false
        ) : SessionDecision

        data class ClearAndShow(
            val record: SuppressionRecord, val reason: String
        ) : SessionDecision

        data object None : SessionDecision
    }

    /**
     * [stateSig] is the typed state at publish (clock
     * kind|paused|frozen, progress running/complete/failed, voice
     * recording/paused/saved, sports LIVE/FT, recording paused).
     * Terminal/paused-toggle exceptions clear + show once; every
     * other content change is ignored while the session lives.
     */
    fun sessionDecision(
        records: List<SuppressionRecord>, identity: SessionIdentity,
        fingerprint: String, postTimeMs: Long, whenMs: Long,
        showChronometer: Boolean, nowMs: Long,
        stateSig: String = ""
    ): SessionDecision {
        val matched = records.firstNotNullOfOrNull { record ->
            sessionMatch(record, identity)?.let { record to it }
        } ?: return SessionDecision.None
        val (record, via) = matched
        // Typed resurrection exceptions (before removal handling:
        // a terminal state is news even inside the grace window).
        resurrectReason(record, identity.typeKey, stateSig)?.let {
            return SessionDecision.ClearAndShow(record, it)
        }
        if (record.removedAtWallMs == 0L) {
            // Forever-suppress hole (RC1): same-session updates keep
            // the original postTime; a different, later postTime is
            // a NEW session even if removal was missed while the
            // listener was dead (stable-key Maps navigation).
            if (postTimeMs != 0L && record.postTimeMs != 0L &&
                postTimeMs != record.postTimeMs &&
                postTimeMs > record.dismissedAtWallMs + GRACE_MS
            ) {
                return SessionDecision.ClearAndShow(
                    record, "new-instance-posttime"
                )
            }
            return SessionDecision.Suppress(
                record, via, fingerprint != record.fingerprint
            )
        }
        val sameInstance = (showChronometer && record.showChronometer &&
            whenMs != 0L && whenMs == record.whenMs) ||
            (postTimeMs != 0L && postTimeMs == record.postTimeMs)
        if (sameInstance) {
            return SessionDecision.Suppress(
                record, via, fingerprint != record.fingerprint,
                unstamp = true
            )
        }
        val newInstanceMarkers = (showChronometer &&
            record.showChronometer && whenMs != 0L &&
            record.whenMs != 0L && whenMs != record.whenMs) ||
            (postTimeMs != 0L && record.postTimeMs != 0L &&
                postTimeMs != record.postTimeMs &&
                postTimeMs > record.removedAtWallMs)
        if (newInstanceMarkers ||
            nowMs - record.removedAtWallMs > GRACE_MS
        ) {
            return SessionDecision.ClearAndShow(
                record,
                if (newInstanceMarkers) "new-instance" else "grace-expired"
            )
        }
        return SessionDecision.Suppress(
            record, via, fingerprint != record.fingerprint
        )
    }

    fun resurrectReason(
        record: SuppressionRecord, typeKey: String, stateSig: String
    ): String? {
        if (stateSig.isEmpty() || record.stateSig.isEmpty()) return null
        return when (typeKey) {
            "clock" -> {
                val old = record.stateSig.split("|")
                val new = stateSig.split("|")
                when {
                    old.getOrNull(0) != new.getOrNull(0) -> "clockKind"
                    old.getOrNull(1) != new.getOrNull(1) ->
                        "clockPauseToggle"
                    // Reset to zero while paused.
                    new.getOrNull(1) == "true" &&
                        new.getOrNull(2) == "0" &&
                        old.getOrNull(2) != "0" -> "clockReset"
                    // Timer reached zero.
                    new.getOrNull(0) == "timer" &&
                        new.getOrNull(3) == "zero" &&
                        old.getOrNull(3) != "zero" -> "timerZero"
                    else -> null
                }
            }
            "screen_recording" ->
                if (record.stateSig != stateSig) "recordingPauseToggle"
                else null
            "progress_indication" ->
                if (record.stateSig == "running" &&
                    stateSig in setOf("complete", "failed")
                ) "terminal" else null
            "voice_recorder" ->
                if (record.stateSig != "saved" && stateSig == "saved") {
                    "terminal"
                } else null
            "sports_score" ->
                if (record.stateSig != "FT" && stateSig == "FT") {
                    "terminal"
                } else null
            // Navigation (owner rule): session-hide reveals on a
            // manoeuvre change / reroute / arrival, never on a mere
            // distance tick (distance is not in the signature).
            "navigation" -> {
                val old = record.stateSig.split("|")
                val new = stateSig.split("|")
                val newManeuver = new.getOrNull(0) ?: ""
                when {
                    newManeuver.isEmpty() || newManeuver == "UNKNOWN" ->
                        null
                    old.getOrNull(0) != newManeuver -> "navManeuver"
                    old.getOrNull(1) != new.getOrNull(1) -> "navPhase"
                    else -> null
                }
            }
            else -> null
        }
    }

    /** Dismiss kind from live clearable (FIX424-NOTIF-HIDE §4.1). */
    fun dismissKind(
        isCall: Boolean, liveClearable: Boolean?,
        listenerDead: Boolean, extraClearable: Boolean?
    ): SuppressionKind = when {
        isCall -> SuppressionKind.SESSION_HIDE
        liveClearable == true -> SuppressionKind.FINGERPRINT
        liveClearable == false -> SuppressionKind.SESSION_HIDE
        listenerDead && extraClearable == false ->
            SuppressionKind.SESSION_HIDE
        else -> SuppressionKind.FINGERPRINT
    }
}

/** Own-source live-hide decisions (FIX424-LIVE-DISMISS §5.3-§5.5). */
object LiveHideLogic {
    fun sessionHash(identity: String): String =
        NotificationFingerprint.hash("live_session", "", listOf(identity))

    enum class OwnDecision { SHOW, SUPPRESS, CLEAR_AND_SHOW }

    data class OwnResult(
        val decision: OwnDecision, val reason: String = "",
        val updateAuxFlag: Boolean = false
    )

    /** Charging/torch: epoch identity; boot change shows. */
    fun epochDecision(
        record: SuppressionRecord?, currentSessionHash: String,
        currentBootCount: Int
    ): OwnResult = when {
        record == null -> OwnResult(OwnDecision.SHOW)
        record.bootCount != 0 && currentBootCount != 0 &&
            record.bootCount != currentBootCount ->
            OwnResult(OwnDecision.CLEAR_AND_SHOW, "boot")
        record.sessionKeyHash == currentSessionHash ->
            OwnResult(OwnDecision.SUPPRESS)
        else -> OwnResult(OwnDecision.CLEAR_AND_SHOW, "newSession")
    }

    /** Media: track/pkg change or pause->play cycle resurrects. */
    fun mediaDecision(
        record: SuppressionRecord?, currentSessionHash: String,
        playing: Boolean
    ): OwnResult {
        if (record == null) return OwnResult(OwnDecision.SHOW)
        if (record.sessionKeyHash != currentSessionHash) {
            return OwnResult(OwnDecision.CLEAR_AND_SHOW, "trackChange")
        }
        val dismissedPaused = record.stateSig == "paused"
        return when {
            playing && (dismissedPaused || record.auxFlag) ->
                OwnResult(OwnDecision.CLEAR_AND_SHOW, "pausePlay")
            !playing && !dismissedPaused && !record.auxFlag ->
                OwnResult(OwnDecision.SUPPRESS, updateAuxFlag = true)
            else -> OwnResult(OwnDecision.SUPPRESS)
        }
    }
}

/** Suppression record encode/decode + v1 migration
 *  (FIX424-NOTIF-HIDE §3.1). Pure; Base64url line format. */
object SuppressionCodec {
    private fun encode(s: String): String =
        java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(s.toByteArray(Charsets.UTF_8))

    private fun decode(s: String): String =
        String(java.util.Base64.getUrlDecoder().decode(s), Charsets.UTF_8)

    fun encodeRecord(r: SuppressionRecord): String = listOf(
        encode(r.key), encode(r.pkg), r.typeKey, r.fingerprint,
        r.mode.name, r.dismissedAtWallMs.toString(),
        r.postTimeMs.toString(), if (r.transient) "1" else "0",
        r.removedAtWallMs.toString(), r.kind.name,
        encode(r.channelId), encode(r.category),
        r.notifId.toString(), r.tagHash, r.whenMs.toString(),
        if (r.showChronometer) "1" else "0",
        r.sessionKeyHash, encode(r.stateSig),
        if (r.auxFlag) "1" else "0", r.bootCount.toString(),
        r.latestMsgTs.toString(), r.msgCount.toString()
    ).joinToString("|")

    fun decodeRecord(line: String): SuppressionRecord? = try {
        val f = line.split("|")
        if (f.size < 9) null else SuppressionRecord(
            key = decode(f[0]), pkg = decode(f[1]), typeKey = f[2],
            fingerprint = f[3],
            mode = SwipeDismissLogic.DismissMode.valueOf(f[4]),
            dismissedAtWallMs = f[5].toLong(),
            postTimeMs = f[6].toLong(),
            transient = f[7] == "1",
            removedAtWallMs = f[8].toLong(),
            kind = if (f.size > 9) {
                SuppressionKind.valueOf(f[9])
            } else SuppressionKind.FINGERPRINT,
            channelId = if (f.size > 10) decode(f[10]) else "",
            category = if (f.size > 11) decode(f[11]) else "",
            notifId = if (f.size > 12) f[12].toInt() else 0,
            tagHash = if (f.size > 13) f[13] else "",
            whenMs = if (f.size > 14) f[14].toLong() else 0L,
            showChronometer = f.size > 15 && f[15] == "1",
            sessionKeyHash = if (f.size > 16) f[16] else "",
            stateSig = if (f.size > 17) decode(f[17]) else "",
            auxFlag = f.size > 18 && f[18] == "1",
            bootCount = if (f.size > 19) f[19].toInt() else 0,
            latestMsgTs = if (f.size > 20) f[20].toLong() else 0L,
            msgCount = if (f.size > 21) f[21].toInt() else 0
        )
    } catch (e: Exception) { null }

    /** v1 line: HIDE + non-transient becomes SESSION_HIDE. */
    fun decodeV1Record(line: String): SuppressionRecord? {
        val r = decodeRecord(line) ?: return null
        val kind = if (
            r.mode == SwipeDismissLogic.DismissMode.HIDE && !r.transient
        ) SuppressionKind.SESSION_HIDE else SuppressionKind.FINGERPRINT
        return r.copy(kind = kind)
    }

    fun encodeAll(records: List<SuppressionRecord>): String =
        records.joinToString("\n") { encodeRecord(it) }

    fun decodeAll(raw: String, v1: Boolean = false):
        List<SuppressionRecord> = raw.split("\n")
        .filter { it.isNotBlank() }
        .mapNotNull { if (v1) decodeV1Record(it) else decodeRecord(it) }
}

/** Google Maps / generic navigation parsing (FIX425-NAV-DETECT §4,
 *  FIX425-NAV-REFERENCE §2-§4). Pure; field-order-agnostic;
 *  degradation is RAW display, never absence. */
object NavParseLogic {
    enum class Maneuver {
        STRAIGHT, SLIGHT_LEFT, LEFT, SHARP_LEFT,
        SLIGHT_RIGHT, RIGHT, SHARP_RIGHT,
        U_TURN_LEFT, U_TURN_RIGHT, ROUNDABOUT,
        EXIT_LEFT, EXIT_RIGHT, MERGE, FORK_LEFT, FORK_RIGHT,
        KEEP_LEFT, KEEP_RIGHT, DESTINATION, UNKNOWN
    }

    enum class Phase { GUIDING, REROUTING, ARRIVED, UNKNOWN }
    enum class Quality { STRONG, WEAK, RAW }
    enum class Candidate { STRONG, WEAK, NONE }

    data class NavState(
        val distanceToTurnText: String = "",
        val distanceToTurnM: Double? = null,
        val instruction: String = "",
        val maneuver: Maneuver = Maneuver.UNKNOWN,
        val etaText: String = "",
        val remainingTimeText: String = "",
        val remainingDistanceText: String = "",
        val remainingDistanceM: Double? = null,
        val phase: Phase = Phase.GUIDING,
        val quality: Quality = Quality.RAW,
        val distanceField: String = "none",
        val etaField: String = "none",
        val roundaboutExit: Int? = null
    ) {
        val subtitle: String
            get() = listOf(
                remainingTimeText, remainingDistanceText,
                if (etaText.isNotBlank()) "Arrive $etaText" else ""
            ).filter { it.isNotBlank() }.joinToString(" · ")

        val title: String
            get() = when (phase) {
                Phase.ARRIVED -> "Arrived"
                Phase.REROUTING -> "Rerouting…"
                else -> listOf(distanceToTurnText, instruction)
                    .filter { it.isNotBlank() }.joinToString(" · ")
                    .ifBlank { instruction }
            }

        /** Session-hide signature: manoeuvre+phase only. */
        val stateSig: String get() = "${maneuver.name}|${phase.name}"

        /** Dedupe signature: identical repost => no publish. */
        fun dedupeSig(actionKinds: String, iconHash: String): String =
            listOf(
                distanceToTurnText, instruction, maneuver.name,
                etaText, remainingTimeText, remainingDistanceText,
                phase.name, actionKinds, iconHash
            ).joinToString("|")
    }

    /** Content signature for the nav large icon (QA v4.2.5):
     *  sampled pixels, never object identity — loadLargeIcon()
     *  builds a fresh Bitmap per repost, so an identity hash
     *  made identical-repost dedupe unreachable. */
    fun iconSig(width: Int, height: Int, sampledPixels: List<Int>): String {
        var h = 1125899906842597L
        h = h * 31 + width
        h = h * 31 + height
        for (px in sampledPixels) h = h * 31 + px
        return "${width}x$height:$h"
    }

    val KNOWN_NAV_PKGS = setOf(
        "com.google.android.apps.maps", "com.waze", "net.osmand",
        "net.osmand.plus", "com.here.app.maps", "com.sygic.aura",
        "com.tomtom.gplay.navapp", "com.mapswithme.maps.pro",
        "app.organicmaps", "com.mappls.map"
    )

    fun candidate(
        pkg: String, category: String, ongoing: Boolean,
        quality: Quality, hasExitAction: Boolean, hasLargeIcon: Boolean
    ): Candidate = when {
        category == "navigation" -> Candidate.STRONG
        pkg in KNOWN_NAV_PKGS && ongoing &&
            (quality != Quality.RAW || hasExitAction || hasLargeIcon) ->
            Candidate.STRONG
        pkg in KNOWN_NAV_PKGS && ongoing -> Candidate.WEAK
        else -> Candidate.NONE
    }

    private val distanceStart = Regex(
        """^\s*(\d+(?:[.,]\d+)?)\s*(km|mi|ft|yd|m)\b""",
        RegexOption.IGNORE_CASE
    )
    private val distanceAny = Regex(
        """(\d+(?:[.,]\d+)?)\s*(km|mi|ft|yd|m)\b""",
        RegexOption.IGNORE_CASE
    )
    private val durationRe = Regex(
        """\d+\s*(?:h|hr|hrs|hour|hours)\s*(?:\d+\s*(?:min|mins|minute|minutes))?|\d+\s*(?:min|mins|minute|minutes)\b""",
        RegexOption.IGNORE_CASE
    )
    private val clockRe = Regex(
        """\b\d{1,2}:\d{2}\s*(?:am|pm)?\b""", RegexOption.IGNORE_CASE
    )

    fun toMetres(value: String, unit: String): Double {
        val v = value.replace(',', '.').toDoubleOrNull() ?: return 0.0
        return when (unit.lowercase()) {
            "km" -> v * 1000.0
            "mi" -> v * 1609.344
            "yd" -> v * 0.9144
            "ft" -> v * 0.3048
            else -> v
        }
    }

    private fun isEtaLine(field: String): Boolean {
        val hits = listOf(
            durationRe.containsMatchIn(field),
            distanceAny.containsMatchIn(field),
            clockRe.containsMatchIn(field)
        ).count { it }
        return hits >= 2 ||
            ((field.contains("eta", true) ||
                field.contains("arriv", true)) &&
                clockRe.containsMatchIn(field))
    }

    fun parse(
        title: String, text: String, subText: String = "",
        bigText: String = "", infoText: String = ""
    ): NavState {
        val named = listOf(
            "title" to title, "text" to text, "sub" to subText,
            "big" to bigText, "info" to infoText
        ).map { it.first to it.second.trim() }
            .filter { it.second.isNotBlank() }
            .distinctBy { it.second }
        if (named.isEmpty()) {
            return NavState(quality = Quality.RAW, phase = Phase.UNKNOWN)
        }
        val hay = named.joinToString(" ") { it.second }.lowercase()
        val phase = when {
            hay.contains("rerout") -> Phase.REROUTING
            Regex(
                "you have arrived|you've arrived|arrived at|" +
                    "destination reached|destination is on|" +
                    "you have reached"
            ).containsMatchIn(hay) -> Phase.ARRIVED
            else -> Phase.GUIDING
        }
        // 1) ETA line first: it also contains a distance.
        val etaEntry = named.firstOrNull { isEtaLine(it.second) }
        var eta = ""; var remainTime = ""; var remainDist = ""
        var remainM: Double? = null
        if (etaEntry != null) {
            val f = etaEntry.second
            eta = clockRe.find(f)?.value?.trim() ?: ""
            remainTime = durationRe.find(f)?.value?.trim() ?: ""
            distanceAny.find(f)?.let { m ->
                remainDist = m.value.trim()
                remainM = toMetres(m.groupValues[1], m.groupValues[2])
            }
        }
        val rest = named.filter { it !== etaEntry }
        // 2) Distance-to-turn: first field starting with a distance.
        var distText = ""; var distM: Double? = null
        var distField = "none"; var remainder = ""
        var distEntry: Pair<String, String>? = null
        for (entry in rest) {
            val m = distanceStart.find(entry.second) ?: continue
            distEntry = entry
            distField = entry.first
            distText = m.value.trim()
            distM = toMetres(m.groupValues[1], m.groupValues[2])
            remainder = entry.second.substring(m.range.last + 1)
                .trim().trim('·', '•', '-', '–', '—', ',', ' ')
            break
        }
        // 3) Instruction: first remaining non-distance field, else
        // the remainder, else raw title.
        val instruction = rest.firstOrNull {
            it !== distEntry && distanceStart.find(it.second) == null
        }?.second ?: remainder.ifBlank {
            rest.firstOrNull { it !== distEntry }?.second
                ?: title.ifBlank { text }
        }
        val maneuver = when {
            phase == Phase.ARRIVED -> Maneuver.DESTINATION
            else -> inferManeuver(instruction)
        }
        val exitOrdinal = Regex(
            """(\d+)(?:st|nd|rd|th)\s+exit""", RegexOption.IGNORE_CASE
        ).find(instruction)?.groupValues?.get(1)?.toIntOrNull()
        val quality = when {
            distText.isNotBlank() && instruction.isNotBlank() ->
                Quality.STRONG
            instruction.isNotBlank() || distText.isNotBlank() ->
                Quality.WEAK
            else -> Quality.RAW
        }
        return NavState(
            distanceToTurnText = distText,
            distanceToTurnM = distM,
            instruction = instruction,
            maneuver = maneuver,
            etaText = eta,
            remainingTimeText = remainTime,
            remainingDistanceText = remainDist,
            remainingDistanceM = remainM,
            phase = phase,
            quality = quality,
            distanceField = distField,
            etaField = etaEntry?.first ?: "none",
            roundaboutExit = exitOrdinal
        )
    }

    /** Keyword inference, ordered: u-turn/roundabout/slight/sharp/
     *  keep/exit/merge/fork before bare turn/side. First side wins. */
    fun inferManeuver(instruction: String): Maneuver {
        val l = instruction.lowercase()
        if (l.isBlank()) return Maneuver.UNKNOWN
        val leftAt = l.indexOf("left")
        val rightAt = l.indexOf("right")
        val sideLeft = when {
            leftAt < 0 && rightAt < 0 -> null
            rightAt < 0 -> true
            leftAt < 0 -> false
            else -> leftAt < rightAt
        }
        fun sided(left: Maneuver, right: Maneuver): Maneuver =
            when (sideLeft) {
                true -> left
                false -> right
                null -> Maneuver.UNKNOWN
            }
        return when {
            l.contains("u-turn") || l.contains("u turn") ||
                l.contains("make a u") ->
                if (sideLeft == false) Maneuver.U_TURN_RIGHT
                else Maneuver.U_TURN_LEFT
            l.contains("roundabout") || l.contains("rotary") ->
                Maneuver.ROUNDABOUT
            l.contains("destination") || l.contains("arrive") ->
                Maneuver.DESTINATION
            l.contains("slight") || l.contains("bear") ->
                sided(Maneuver.SLIGHT_LEFT, Maneuver.SLIGHT_RIGHT)
            l.contains("sharp") ->
                sided(Maneuver.SHARP_LEFT, Maneuver.SHARP_RIGHT)
            l.contains("keep") || l.contains("stay") ->
                sided(Maneuver.KEEP_LEFT, Maneuver.KEEP_RIGHT)
            l.contains("exit") || l.contains("ramp") ->
                sided(Maneuver.EXIT_LEFT, Maneuver.EXIT_RIGHT)
            l.contains("merge") -> Maneuver.MERGE
            l.contains("fork") ->
                sided(Maneuver.FORK_LEFT, Maneuver.FORK_RIGHT)
            l.contains("turn") ->
                sided(Maneuver.LEFT, Maneuver.RIGHT)
            l.contains("continue") || l.contains("straight") ||
                l.startsWith("head ") || l.contains("proceed") ->
                Maneuver.STRAIGHT
            sideLeft != null -> sided(Maneuver.LEFT, Maneuver.RIGHT)
            else -> Maneuver.UNKNOWN
        }
    }

    /** Glyph family + mirror flag (11 drawn paths cover all). */
    fun glyphFor(m: Maneuver): Pair<String, Boolean> = when (m) {
        Maneuver.STRAIGHT -> "straight" to false
        Maneuver.SLIGHT_RIGHT, Maneuver.KEEP_RIGHT -> "slight" to false
        Maneuver.SLIGHT_LEFT, Maneuver.KEEP_LEFT -> "slight" to true
        Maneuver.RIGHT -> "turn" to false
        Maneuver.LEFT -> "turn" to true
        Maneuver.SHARP_RIGHT -> "sharp" to false
        Maneuver.SHARP_LEFT -> "sharp" to true
        Maneuver.U_TURN_RIGHT -> "uturn" to false
        Maneuver.U_TURN_LEFT -> "uturn" to true
        Maneuver.ROUNDABOUT -> "roundabout" to false
        Maneuver.MERGE -> "merge" to false
        Maneuver.FORK_RIGHT -> "fork" to false
        Maneuver.FORK_LEFT -> "fork" to true
        Maneuver.EXIT_RIGHT -> "exit" to false
        Maneuver.EXIT_LEFT -> "exit" to true
        Maneuver.DESTINATION -> "arrive" to false
        Maneuver.UNKNOWN -> "unknown" to false
    }

    /** Real progress extra only, clamped 8-98% for display. */
    fun progressFraction(progress: Int, max: Int): Float =
        if (max <= 0) -1f
        else (progress.toFloat() / max).coerceIn(0.08f, 0.98f)

    fun distBucket(m: Double?): String = when {
        m == null -> "none"
        m < 50 -> "0-50"
        m < 200 -> "50-200"
        m < 1000 -> "200-1000"
        else -> "1k+"
    }
}

/** Recorder floating-toolbar node classification (FIX425 §7.1).
 *  Pure: the a11y service supplies node shapes, this decides verbs.
 *  Never guesses among 3+ unclassified clickables. */
object ToolbarNodeLogic {
    enum class Verb { PAUSE, RESUME, END, TOGGLE, EXPAND }
    enum class KindBy {
        TEXT, DESC, VIEW_ID, POSITION, STATE_DESC,
        MERGED_TEXT, MERGED_DESC, MERGED_VIEW_ID, MERGED_STATE_DESC
    }

    data class NodeInput(
        val text: String = "", val desc: String = "",
        val viewId: String = "", val className: String = "",
        val clickable: Boolean = false,
        val left: Int = 0, val top: Int = 0,
        val right: Int = 0, val bottom: Int = 0,
        val stateDesc: String = "",
        val pkg: String = "",
        val windowIdx: Int = -1,
        val mergedText: String = "",
        val mergedDesc: String = "",
        val mergedViewId: String = "",
        val mergedStateDesc: String = "",
        val depth: Int = 0,
        val path: String = "",
        val childCount: Int = 0,
        val longClickable: Boolean = false,
        val enabled: Boolean = true,
        val visible: Boolean = true,
        val checkable: Boolean = false,
        val checked: Boolean = false,
        val selected: Boolean = false,
        val focusable: Boolean = false,
        val actionsMask: Int = 0
    ) {
        val centreX: Int get() = (left + right) / 2
        val centreY: Int get() = (top + bottom) / 2
    }

    data class Classified(
        val verbs: Map<Verb, Pair<Int, KindBy>> = emptyMap(),
        val timerToken: String = "",
        val clickableCount: Int = 0
    ) {
        val paused: Boolean? get() = when {
            Verb.RESUME in verbs -> true
            Verb.PAUSE in verbs -> false
            else -> null
        }
    }

    private val timerRe = Regex("""^\d{1,2}:\d{2}(:\d{2})?$""")

    fun isTimerNode(n: NodeInput): Boolean =
        timerRe.matches(n.text.trim()) || timerRe.matches(n.desc.trim())

    private fun verbOf(s: String): Verb? {
        val l = s.lowercase()
        // viewId entry names use underscores: normalise separators.
        val n = l.replace('_', ' ').replace('-', ' ')
        return when {
            n.contains("pause") -> Verb.PAUSE
            n.contains("resume") || n.contains("continue") ||
                n.contains(" play") || n == "play" -> Verb.RESUME
            n.contains("stop") || n.contains("finish") ||
                n.contains("done") || n.contains("terminate") ||
                n.contains("complete") ||
                (n.contains("end") && !n.contains("send")) ||
                n.trim() == "close" -> Verb.END
            else -> null
        }
    }

    fun classify(nodes: List<NodeInput>): Classified {
        val timer = nodes.firstOrNull { isTimerNode(it) }
            ?.let { it.text.trim().ifBlank { it.desc.trim() } } ?: ""
        val clickables = nodes.indices.filter {
            nodes[it].clickable && !isTimerNode(nodes[it])
        }
        val verbs = mutableMapOf<Verb, Pair<Int, KindBy>>()
        val unclassified = mutableListOf<Int>()
        for (i in clickables) {
            val n = nodes[i]
            val exactId = n.viewId.substringAfterLast('/')
            val hit = when (exactId) {
                // v4.2.8 proven ColorOS toolbar ids. iv_play_or_pause
                // is a toggle in BOTH states, never a PAUSE verb.
                "iv_play_or_pause" -> Verb.TOGGLE to KindBy.VIEW_ID
                "iv_quit_or_finish" -> Verb.END to KindBy.VIEW_ID
                "fl_container" -> Verb.EXPAND to KindBy.VIEW_ID
                else -> null
            } ?: verbOf(n.text)?.let { it to KindBy.TEXT }
                ?: verbOf(n.desc)?.let { it to KindBy.DESC }
                ?: verbOf(n.viewId.substringAfterLast('/'))
                    ?.let { it to KindBy.VIEW_ID }
                ?: verbOf(n.stateDesc)?.let { it to KindBy.STATE_DESC }
                ?: verbOf(n.mergedText)?.let { it to KindBy.MERGED_TEXT }
                ?: verbOf(n.mergedDesc)?.let { it to KindBy.MERGED_DESC }
                ?: verbOf(n.mergedViewId.substringAfterLast('/'))
                    ?.let { it to KindBy.MERGED_VIEW_ID }
                ?: verbOf(n.mergedStateDesc)
                    ?.let { it to KindBy.MERGED_STATE_DESC }
            if (hit != null && hit.first !in verbs) {
                verbs[hit.first] = i to hit.second
            } else if (hit == null) {
                unclassified += i
            }
        }
        // No position fallback (FIX426-C): unclassified clickables
        // stay unclassified; guessing broke End on the phone.
        @Suppress("UNUSED_EXPRESSION") unclassified
        return Classified(verbs, timer, clickables.size)
    }

    /** Index of the toggle node for a verb, honouring the position
     *  fallback (PAUSE slot doubles as RESUME when paused). */
    fun indexFor(c: Classified, verb: Verb, paused: Boolean): Int? =
        when {
            verb == Verb.RESUME && paused &&
                c.verbs[Verb.PAUSE]?.second == KindBy.POSITION ->
                c.verbs[Verb.PAUSE]?.first
            else -> c.verbs[verb]?.first
        }
}

/** Recording elapsed freeze/resume arithmetic (FIX425 §7.0/§7.1). */
object RecElapsedLogic {
    /** Anchor from the start-channel postTime (replay-safe). */
    fun anchorFromPost(
        postTimeMs: Long, wallNowMs: Long, elapsedNowMs: Long
    ): Long = elapsedNowMs - (wallNowMs - postTimeMs).coerceAtLeast(0)

    fun freeze(displayedMs: Long): Long = displayedMs.coerceAtLeast(0)

    fun resumeAnchor(frozenMs: Long, elapsedNowMs: Long): Long =
        elapsedNowMs - frozenMs.coerceAtLeast(0)

    /** Timer token frozen across polls => paused (icon-only shape). */
    fun timerFrozen(
        firstToken: String, firstAtMs: Long,
        laterToken: String, laterAtMs: Long
    ): Boolean = firstToken.isNotEmpty() && firstToken == laterToken &&
        laterAtMs - firstAtMs >= 3_000L
}

/** QS-tile component discovery parsing (FIX425 §7.2/§7.3). Pure. */
object TileDiscoveryLogic {
    /** custom(pkg/cls) entries in sysui_qs_tiles mentioning record. */
    fun fromQsTiles(setting: String): String? =
        Regex("""custom\(([^)]+)\)""").findAll(setting)
            .map { it.groupValues[1] }
            .firstOrNull { it.contains("record", true) }

    /** Component names in dumpsys package output that look like a
     *  recorder TileService (service + record in the name). */
    fun tileServicesFromDumpsys(dump: String): List<String> =
        Regex("""([a-zA-Z][\w.]*)/([.\w$]+)""").findAll(dump)
            .map { "${it.groupValues[1]}/${it.groupValues[2]}" }
            .filter {
                // Exact TileService-shaped names only (FIX426-C):
                // MainActivity/screenrecord components never match.
                it.substringAfter('/').contains("tile", true)
            }
            .distinct().toList()

    fun exportedFromDumpsys(dump: String): List<String> =
        Regex("""([a-zA-Z][\w.]*)/([.\w$]+)""").findAll(dump)
            .map { "${it.groupValues[1]}/${it.groupValues[2]}" }
            .filter {
                it.contains("record", true) ||
                    it.contains("pause", true) ||
                    it.contains("stop", true)
            }
            .distinct().take(24).toList()
}

/** Message + call redesign logic (FIX425-MESSAGE-CALL). Pure. */
object MessageCallLogic {
    enum class CallState { INCOMING, OUTGOING, ONGOING, SCREENING, NONE }

    val DIALER_PKGS = setOf(
        "com.google.android.dialer", "com.android.dialer",
        "com.oplus.dialer", "com.coloros.dialer", "com.oppo.dialer",
        "com.oneplus.dialer", "com.samsung.android.dialer",
        "com.android.server.telecom", "com.android.phone"
    )
    val VOIP_PKGS = setOf(
        "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger",
        "com.instagram.android", "com.facebook.orca",
        "org.thoughtcrime.securesms", "com.google.android.apps.tachyon",
        "com.skype.raider", "us.zoom.videomeetings"
    )

    private val callTextRe = Regex(
        "incoming (voice |video )?call|ongoing call|dialling|dialing|" +
            "calling(\\.\\.\\.|…)?$|screening an incoming call|" +
            "call in progress|on a call",
        RegexOption.IGNORE_CASE
    )

    /** Call detection beyond category (ODialer outgoing fix). */
    fun isCall(
        pkg: String, category: String, title: String, text: String,
        actionKinds: List<ActionMatch.Kind>
    ): Boolean {
        if (category == "call") return true
        val callActions = actionKinds.any {
            it in setOf(
                ActionMatch.Kind.ANSWER, ActionMatch.Kind.DECLINE,
                ActionMatch.Kind.HANGUP, ActionMatch.Kind.VIDEO
            )
        }
        val dialerLike = pkg in DIALER_PKGS || pkg.contains("dialer") ||
            pkg in VOIP_PKGS
        if (!dialerLike) return false
        val hay = "$title $text"
        return callActions || callTextRe.containsMatchIn(hay) ||
            (pkg in DIALER_PKGS && actionKinds.any {
                it == ActionMatch.Kind.EXIT || it == ActionMatch.Kind.STOP
            })
    }

    fun callState(
        title: String, text: String,
        actionKinds: List<ActionMatch.Kind>
    ): CallState {
        val hay = "$title $text".lowercase()
        return when {
            hay.contains("screening") -> CallState.SCREENING
            ActionMatch.Kind.ANSWER in actionKinds -> CallState.INCOMING
            hay.contains("incoming") -> CallState.INCOMING
            hay.contains("dialling") || hay.contains("dialing") ||
                hay.contains("calling") -> CallState.OUTGOING
            else -> CallState.ONGOING
        }
    }

    /**
     * Duration anchor (elapsedRealtime base), never reset on
     * repost. Answer transition (incoming -> ongoing) re-anchors
     * to now so duration counts from answer.
     */
    fun durationAnchor(
        existingAnchorMs: Long?, existingState: String,
        newState: CallState, showChronometer: Boolean, whenMs: Long,
        postTimeMs: Long, textOffsetMs: Long?,
        wallNowMs: Long, elapsedNowMs: Long
    ): Long {
        if (existingAnchorMs != null && existingAnchorMs > 0) {
            // v4.2.22: duration starts at ANSWER, not dial/ring.
            // Any non-ongoing -> ongoing transition re-anchors,
            // unless chronometer/text proves connect time.
            val answered = existingState != "ongoing" &&
                newState == CallState.ONGOING
            if (!answered) return existingAnchorMs
            return when {
                showChronometer && whenMs > 0 && whenMs <= wallNowMs ->
                    elapsedNowMs - (wallNowMs - whenMs)
                textOffsetMs != null && textOffsetMs > 0 ->
                    elapsedNowMs - textOffsetMs
                else -> elapsedNowMs
            }
        }
        return when {
            showChronometer && whenMs > 0 && whenMs <= wallNowMs ->
                elapsedNowMs - (wallNowMs - whenMs)
            textOffsetMs != null && textOffsetMs > 0 ->
                elapsedNowMs - textOffsetMs
            postTimeMs > 0 && postTimeMs <= wallNowMs ->
                elapsedNowMs - (wallNowMs - postTimeMs)
            else -> elapsedNowMs
        }
    }

    /** Dynamic GRAVL height: no dead black (spec §3.4). */
    fun heightDp(
        condensed: Boolean, isCall: Boolean, callState: String,
        bubbleLines: Int, hasActions: Boolean, hasReply: Boolean
    ): Int {
        if (condensed) return 80
        if (isCall) {
            return when (callState) { "ongoing" -> 164; else -> 140 }
        }
        // v4.2.24 sync with ReplyLayoutLogic.plan anti-clip.
        val lines = bubbleLines.coerceIn(1, 3)
        return 68 + 6 + 19 * lines +
            (if (hasActions) 52 else 0) +
            (if (hasReply) 52 else 0)
    }

    /** Bubble line estimate for height: ~38 chars/line. */
    fun bubbleLines(text: String, groupedLines: Int = 0): Int {
        if (groupedLines > 0) return groupedLines.coerceIn(1, 3)
        if (text.isBlank()) return 1
        val byChars = (text.length + 37) / 38
        val byNewlines = text.count { it == '\n' } + 1
        return maxOf(byChars, byNewlines).coerceIn(1, 3)
    }

    /** Real relative time; never hardcoded "now" forever. */
    fun timeLabel(eventMs: Long, nowMs: Long): String {
        if (eventMs <= 0) return "now"
        val diff = nowMs - eventMs
        return when {
            diff < 60_000 -> "now"
            diff < 3_600_000 -> "${diff / 60_000} min"
            diff < 86_400_000 -> "${diff / 3_600_000} h"
            else -> {
                val cal = java.util.Calendar.getInstance()
                    .apply { timeInMillis = eventMs }
                "%02d:%02d".format(
                    cal.get(java.util.Calendar.HOUR_OF_DAY),
                    cal.get(java.util.Calendar.MINUTE)
                )
            }
        }
    }

    /** Pill right slot: count beats name when grouped. */
    fun pillLabel(title: String, msgCount: Int): Pair<String, Boolean> =
        if (msgCount >= 2) msgCount.toString() to true
        else title.trim().substringBefore(" ")
            .ifBlank { title.trim() } to false

    fun initials(title: String): String {
        val words = title.trim().split(Regex("\\s+"))
            .filter { it.isNotBlank() && it.first().isLetterOrDigit() }
        return when {
            words.isEmpty() -> "?"
            words.size == 1 -> words[0].take(1).uppercase()
            else -> (words[0].take(1) + words[1].take(1)).uppercase()
        }
    }

    /** Mix ARGB toward white (accent-light) / black (accent-dark). */
    fun mixArgb(argb: Int, target: Int, fraction: Float): Int {
        val f = fraction.coerceIn(0f, 1f)
        fun ch(shift: Int): Int {
            val a = (argb shr shift) and 0xFF
            val b = (target shr shift) and 0xFF
            return (a + (b - a) * f).toInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (ch(16) shl 16) or
            (ch(8) shl 8) or ch(0)
    }

    fun accentLight(argb: Int): Int = mixArgb(argb, 0xFFFFFFFF.toInt(), 0.45f)
    fun accentDark(argb: Int): Int = mixArgb(argb, 0xFF000000.toInt(), 0.25f)
}

// ===========================================================================
// v4.2.6 (FIX426): reply layout, freshness, novelty, seen registry,
// avatar source, cutout two-zone pill, call controls, recording state.
// Pure logic only — no Android/Compose types.
// ===========================================================================

/** Avatar source order (owner addendum 2026-12-15): real sender
 *  photo, else app logo, initial only if truly nothing. */
object AvatarLogic {
    enum class Source { PHOTO, APP_LOGO, INITIAL, NONE }
    fun choose(hasPhoto: Boolean, hasAppLogo: Boolean, hasTitle: Boolean): Source =
        when {
            hasPhoto -> Source.PHOTO
            hasAppLogo -> Source.APP_LOGO
            hasTitle -> Source.INITIAL
            else -> Source.NONE
        }
}

/**
 * Notification action dedupe (WhatsApp duplicate "Mark as read").
 *
 * WhatsApp posts the same actions twice: once in
 * Notification.actions (usually semanticAction=0, purpose only in
 * the label) and once in the WearableExtender (semanticAction set,
 * e.g. MARK_AS_READ=2 / REPLY=1, different PendingIntent token and
 * possibly a different RemoteInput result key). The old exact
 * (semantic, label, remoteInputKey) triple therefore never matched
 * and both copies rendered. PendingIntent identity cannot fix
 * this — the two copies are deliberately different tokens.
 *
 * Two actions are duplicates when they have the same PURPOSE:
 * same classified kind (semantic-first, label/icon fallback), or
 * same non-zero semantic action, or same normalized label, or the
 * same RemoteInput result key. Distinct actions survive: OTHER
 * kinds are only merged on an identical label, so e.g. "Snooze 1h"
 * vs "Snooze 8h", Mute vs Unmute and thumbs up vs down all keep.
 *
 * Within a duplicate group the copy kept is the one that works:
 * a usable reply RemoteInput beats a plain/unusable reply, a
 * plain pill beats a RemoteInput copy of a non-reply action (the
 * RemoteInput copy would be swallowed instead of rendering), and
 * otherwise the normal (non-wearable) copy wins.
 */
object NotificationActionDedupe {
    data class Input(
        val label: String = "",
        val semanticAction: Int = 0,
        val iconName: String = "",
        /** Pre-classified kind; null = classify from label/semantic. */
        val kind: ActionMatch.Kind? = null,
        val hasRemoteInput: Boolean = false,
        val remoteInputKey: String? = null,
        val allowFreeForm: Boolean = true,
        val choiceCount: Int = 0,
        val hasPendingIntent: Boolean = true,
        val fromWearable: Boolean = false
    ) {
        val effectiveKind: ActionMatch.Kind
            get() = kind ?: ActionMatch.classify(
                label, semanticAction, iconName
            )
        val usableRemote: Boolean
            get() = hasRemoteInput && hasPendingIntent &&
                (allowFreeForm || choiceCount > 0)
    }

    fun normalizeLabel(label: String): String =
        label.lowercase()
            .replace('-', ' ').replace('_', ' ')
            .replace(Regex("\\s+"), " ")
            .trim().trim('.', '…', ':', ';', '!', '?', ' ')

    fun isDuplicate(a: Input, b: Input): Boolean {
        val ka = a.effectiveKind
        val kb = b.effectiveKind
        // Same purpose kind (READ from label vs READ from semantic
        // is the WhatsApp case). OTHER is too broad to merge on.
        if (ka == kb && ka != ActionMatch.Kind.OTHER) return true
        // Same semantic action even if labels differ (localised
        // wearable copy); covers MARK_AS_UNREAD/thumbs, which
        // classify as OTHER.
        if (a.semanticAction != 0 &&
            a.semanticAction == b.semanticAction
        ) return true
        val la = normalizeLabel(a.label)
        val lb = normalizeLabel(b.label)
        if (la.isNotEmpty() && la == lb) return true
        // Same RemoteInput result key = same reply intent, even
        // with localised labels classifying as OTHER.
        if (a.hasRemoteInput && b.hasRemoteInput &&
            a.remoteInputKey != null &&
            a.remoteInputKey == b.remoteInputKey
        ) return true
        // Blank icon-only wearable mirror of a blank normal action
        // (preserves the pre-fix exact-triple behaviour for this
        // shape); distinct blank actions within one source keep.
        if (la.isEmpty() && lb.isEmpty() &&
            ka == ActionMatch.Kind.OTHER &&
            kb == ActionMatch.Kind.OTHER &&
            a.semanticAction == 0 && b.semanticAction == 0 &&
            a.iconName == b.iconName &&
            !a.hasRemoteInput && !b.hasRemoteInput &&
            a.fromWearable != b.fromWearable
        ) return true
        return false
    }

    /** Higher = keep this copy. See object doc for the rules. */
    private fun score(a: Input): Int {
        var s = 0
        if (a.hasPendingIntent) s += 100
        when {
            a.effectiveKind == ActionMatch.Kind.REPLY -> {
                if (a.usableRemote) s += 60
                else if (a.hasRemoteInput) s += 20
                s += minOf(a.choiceCount, 4)
            }
            // Free-form RemoteInput with an unclassified (e.g.
            // localised) label is a reply in all but name: keep
            // the copy that can actually send.
            a.effectiveKind == ActionMatch.Kind.OTHER &&
                a.usableRemote && a.allowFreeForm -> s += 40
            // Non-reply pill: the plain copy renders, a RemoteInput
            // copy would be swallowed by reply selection.
            !a.hasRemoteInput -> s += 30
        }
        if (!a.fromWearable) s += 20
        if (a.label.isNotBlank()) s += 5
        if (a.semanticAction != 0) s += 2
        return s
    }

    /**
     * Positions (into [actions]) to keep, in first-occurrence slot
     * order. A better duplicate replaces the kept copy in its slot
     * so surrounding order never churns.
     */
    fun keptPositions(actions: List<Input>): List<Int> {
        val kept = mutableListOf<Int>()
        actions.forEachIndexed { pos, candidate ->
            val slot = kept.indexOfFirst {
                isDuplicate(actions[it], candidate)
            }
            if (slot < 0) {
                kept += pos
            } else if (score(candidate) > score(actions[kept[slot]])) {
                kept[slot] = pos
            }
        }
        return kept
    }

    fun <T> dedupe(
        items: List<T>, inputOf: (Int, T) -> Input
    ): List<T> =
        keptPositions(items.mapIndexed(inputOf)).map { items[it] }
}

/** Uniform reply bar + consistent action row (FIX426-A §4). */
object ReplyLayoutLogic {
    data class ActionInput(
        val index: Int,
        val kind: ActionMatch.Kind,
        val hasRemoteInput: Boolean,
        val hasPendingIntent: Boolean,
        val labelBlank: Boolean,
        val allowFreeForm: Boolean = true,
        val choiceCount: Int = 0,
        // Dedupe identity (duplicate "Mark as read" fix); defaults
        // keep kind-only callers working.
        val label: String = "",
        val semanticAction: Int = 0,
        val iconName: String = "",
        val remoteInputKey: String? = null,
        val fromWearable: Boolean = false
    )

    data class Selection(
        val replyIndex: Int?,
        val secondaryIndices: List<Int>,
        val overflowCount: Int,
        val swallowedRemoteCount: Int,
        val choiceMode: Boolean
    )

    data class Plan(
        val heightDp: Int,
        val bubbleMaxLines: Int,
        val bubbleEntryMaxLines: Int,
        val showActionRow: Boolean,
        val actionRowCount: Int,
        val showReplyBar: Boolean,
        val showChoiceRow: Boolean = false
    )

    private val callOnlyKinds = setOf(
        ActionMatch.Kind.ANSWER, ActionMatch.Kind.DECLINE,
        ActionMatch.Kind.HANGUP, ActionMatch.Kind.VIDEO,
        ActionMatch.Kind.SPEAKER, ActionMatch.Kind.HOLD
    )

    private fun priority(kind: ActionMatch.Kind): Int = when (kind) {
        ActionMatch.Kind.READ -> 0
        ActionMatch.Kind.MUTE, ActionMatch.Kind.UNMUTE -> 1
        ActionMatch.Kind.REPLY -> 2
        ActionMatch.Kind.ARCHIVE -> 3
        ActionMatch.Kind.DELETE -> 4
        else -> 5
    }

    fun select(
        rawActions: List<ActionInput>, isCall: Boolean
    ): Selection {
        // Render guard: even if a card was built without extract
        // dedupe, duplicate wearable/normal copies (two
        // "Mark as read" pills) can never both render, and the
        // duplicate cannot push a distinct action into overflow.
        val actions = NotificationActionDedupe.dedupe(rawActions) { _, a ->
            NotificationActionDedupe.Input(
                label = a.label,
                semanticAction = a.semanticAction,
                iconName = a.iconName,
                kind = a.kind,
                hasRemoteInput = a.hasRemoteInput,
                remoteInputKey = a.remoteInputKey,
                allowFreeForm = a.allowFreeForm,
                choiceCount = a.choiceCount,
                hasPendingIntent = a.hasPendingIntent,
                fromWearable = a.fromWearable
            )
        }
        val usableRemote = actions.filter {
            it.hasRemoteInput && it.hasPendingIntent &&
                (it.allowFreeForm || it.choiceCount > 0)
        }
        val reply = usableRemote.firstOrNull {
            it.kind == ActionMatch.Kind.REPLY
        } ?: usableRemote.firstOrNull()
        val swallowed = actions.count {
            it.hasRemoteInput && it.index != reply?.index &&
                it.hasPendingIntent && (it.allowFreeForm || it.choiceCount > 0)
        }
        val secondaryAll = actions.filter { a ->
            a.index != reply?.index && !a.labelBlank &&
                a.kind !in callOnlyKinds &&
                !(isCall && a.kind in setOf(
                    ActionMatch.Kind.MUTE, ActionMatch.Kind.UNMUTE
                )) &&
                // Other usable RemoteInputs never render as pills.
                !(a.hasRemoteInput && a.hasPendingIntent &&
                    (a.allowFreeForm || a.choiceCount > 0))
        }.sortedWith(compareBy({ priority(it.kind) }, { it.index }))
        val cap = if (reply != null) 2 else 3
        return Selection(
            replyIndex = reply?.index,
            secondaryIndices = secondaryAll.take(cap).map { it.index },
            overflowCount = (secondaryAll.size - cap).coerceAtLeast(0),
            swallowedRemoteCount = swallowed,
            choiceMode = reply != null && !reply.allowFreeForm &&
                reply.choiceCount > 0
        )
    }

    fun bubbleVisualLines(
        groupedEntries: List<String>, plainText: String
    ): Int {
        if (groupedEntries.isNotEmpty()) {
            return groupedEntries.takeLast(2).sumOf { entry ->
                if (entry.isBlank()) 0
                else minOf(2, (entry.length + 31) / 32).coerceAtLeast(1)
            }.coerceAtMost(4)
        }
        if (plainText.isBlank()) return 0
        val byChars = (plainText.length + 31) / 32
        val byNewlines = plainText.count { it == '\n' } + 1
        return maxOf(byChars, byNewlines).coerceIn(1, 3)
    }

    fun plan(
        condensed: Boolean, isCall: Boolean, callState: String,
        bubbleVisualLines: Int, secondaryActionCount: Int,
        hasReply: Boolean, hasChoices: Boolean = false,
        expanded: Boolean = false, fullLines: Int = 0,
        canExpand: Boolean = false, replyFieldOpen: Boolean = true,
        actionsRevealed: Boolean = false
    ): Plan {
        if (condensed) return Plan(80, 1, 1, false, 0, false)
        if (isCall) {
            return Plan(
                when (callState) { "ongoing" -> 164; else -> 140 },
                0, 0, false, 0, false
            )
        }
        // v4.2.23: 2 lines default, chevron expands to full text;
        // icon action row (48dp targets), reply field only when
        // opened (or no actions). Compact by icons, not by
        // shrinking buttons (owner).
        val baseLines = bubbleVisualLines.coerceIn(0, 2)
        val lines = if (expanded) {
            fullLines.coerceIn(baseLines, 12)
        } else baseLines
        // v4.2.25: clean default card — actions/reply/choices
        // appear only after long-press reveal. Reply field stays
        // once opened from the revealed options.
        val hasActions = secondaryActionCount > 0 || hasReply
        val showActionRow = actionsRevealed && hasActions
        val showReply = hasReply && !hasChoices && replyFieldOpen
        val showChoices = hasChoices && actionsRevealed
        // v4.2.24 Apple audit + anti-clip: pad 24 + header 44,
        // body 6 + 19/line (descenders/fontScale headroom,
        // chevron inline, no bubble box), 44dp flat icons.
        val height = 68 +
            (if (lines > 0) 6 + 19 * lines else 0) +
            (if (canExpand && lines > 0) 20 else 0) +
            // Long-press hint dots when no chevron row.
            (if (!canExpand && lines > 0 && hasActions &&
                !actionsRevealed && !showReply) 14 else 0) +
            (if (showActionRow) 52 else 0) +
            (if (showReply) 52 else 0) +
            (if (showChoices) 48 else 0)
        return Plan(
            heightDp = maxOf(84, height),
            bubbleMaxLines = lines,
            bubbleEntryMaxLines = if (expanded) 6 else 1,
            showActionRow = showActionRow,
            actionRowCount = secondaryActionCount,
            showReplyBar = showReply,
            showChoiceRow = showChoices
        )
    }

    /** Full-text visual lines for expanded message (v4.2.23). */
    fun fullVisualLines(groupedEntries: List<String>, plainText: String): Int {
        if (groupedEntries.isNotEmpty()) {
            return groupedEntries.sumOf { entry ->
                if (entry.isBlank()) 0
                else ((entry.length + 31) / 32).coerceAtLeast(1)
            }.coerceIn(1, 12)
        }
        if (plainText.isBlank()) return 0
        val byChars = (plainText.length + 31) / 32
        val byNewlines = plainText.count { it == '\n' } + 1
        return maxOf(byChars, byNewlines).coerceIn(1, 12)
    }

    /** Chevron needed when text truncates at 2 lines. */
    fun canExpand(groupedEntries: List<String>, plainText: String): Boolean =
        fullVisualLines(groupedEntries, plainText) > 2 ||
            groupedEntries.size > 2
}

/** Novelty proof (FIX426-A §5.3): only NEW_MESSAGE may resurrect. */
object NoveltyLogic {
    enum class Novelty { NEW_MESSAGE, RECOUNT_ONLY, SAME, UNKNOWN }

    fun novelty(
        recordLatestMsgTs: Long, recordMsgCount: Int,
        newLatestMsgTs: Long, newMsgCount: Int,
        stableFpChanged: Boolean
    ): Novelty = when {
        newLatestMsgTs > 0 && recordLatestMsgTs > 0 ->
            if (newLatestMsgTs > recordLatestMsgTs + 1_000) {
                Novelty.NEW_MESSAGE
            } else Novelty.SAME
        newLatestMsgTs > 0 && recordLatestMsgTs == 0L -> Novelty.UNKNOWN
        newMsgCount > recordMsgCount && stableFpChanged ->
            Novelty.NEW_MESSAGE
        newMsgCount != recordMsgCount -> Novelty.RECOUNT_ONLY
        stableFpChanged -> Novelty.UNKNOWN
        else -> Novelty.SAME
    }
}

/** Freshness gate (FIX426-A §5.2/§5.4): only-now messages. */
object FreshnessLogic {
    const val FRESH_AGE_MS = 180_000L
    const val WATERMARK_GRACE_MS = 10_000L
    const val FUTURE_SKEW_MS = 120_000L
    const val EXPANDED_HOLD_CAP_MS = 300_000L
    const val MAX_TRANSIENT_CARDS = 5

    enum class Source { POSTED, RESCAN }

    data class EventTime(val ms: Long, val future: Boolean)

    fun eventTime(
        latestMsgTs: Long, whenMs: Long, postTimeMs: Long, nowMs: Long
    ): EventTime {
        val limit = nowMs + FUTURE_SKEW_MS
        if (latestMsgTs > 0 && latestMsgTs <= limit) {
            return EventTime(latestMsgTs, false)
        }
        if (whenMs > 0 && whenMs <= limit) return EventTime(whenMs, false)
        if (postTimeMs > 0 && postTimeMs <= limit) {
            return EventTime(postTimeMs, false)
        }
        val any = maxOf(latestMsgTs, whenMs, postTimeMs)
        return if (any > limit) EventTime(any, true)
        else EventTime(nowMs, false)
    }

    fun ageBucket(eventMs: Long, nowMs: Long, future: Boolean = false): String {
        if (future) return "future"
        if (eventMs <= 0) return "none"
        val age = nowMs - eventMs
        return when {
            age < -FUTURE_SKEW_MS -> "future"
            age < 10_000 -> "lt10s"
            age < 60_000 -> "10-60s"
            age < 180_000 -> "1-3m"
            age < 600_000 -> "3-10m"
            age < 3_600_000 -> "10-60m"
            age < 21_600_000 -> "1-6h"
            else -> "gt6h"
        }
    }

    data class Decision(val create: Boolean, val reason: String)

    fun creationDecision(
        exemptOngoing: Boolean,
        event: EventTime,
        nowMs: Long,
        processWatermarkMs: Long,
        connectWatermarkMs: Long,
        source: Source,
        seenExists: Boolean,
        novelty: NoveltyLogic.Novelty
    ): Decision = when {
        exemptOngoing -> Decision(true, "exempt_ongoing")
        event.future -> Decision(false, "future")
        seenExists && (novelty == NoveltyLogic.Novelty.SAME ||
            novelty == NoveltyLogic.Novelty.RECOUNT_ONLY) ->
            Decision(false, "seen_same")
        nowMs - event.ms > FRESH_AGE_MS ->
            Decision(false, "stale_event")
        processWatermarkMs > 0 &&
            event.ms < processWatermarkMs - WATERMARK_GRACE_MS ->
            Decision(false, "pre_watermark")
        source == Source.RESCAN && connectWatermarkMs > 0 &&
            event.ms < connectWatermarkMs - FRESH_AGE_MS ->
            Decision(false, "rescan_old")
        else -> Decision(true, "fresh")
    }

    /** Loud update only for a genuinely new, fresh message. */
    fun loudUpdate(
        novelty: NoveltyLogic.Novelty, event: EventTime, nowMs: Long,
        processWatermarkMs: Long
    ): Boolean = novelty == NoveltyLogic.Novelty.NEW_MESSAGE &&
        !event.future && nowMs - event.ms <= FRESH_AGE_MS &&
        (processWatermarkMs <= 0 ||
            event.ms >= processWatermarkMs - WATERMARK_GRACE_MS)
}

/** Stable fingerprint helpers (FIX426-A §5.3), on NotificationFingerprint. */
fun NotificationFingerprint.titleCore(title: String): String {
    var t = collapseWs(title)
    t = t.replace(
        Regex("""\s*\(\d+\s*(messages?|new)?\)\s*$""", RegexOption.IGNORE_CASE), ""
    )
    t = t.replace(
        Regex("""\s*[·•\-]\s*\d+\s*new\s*$""", RegexOption.IGNORE_CASE), ""
    )
    return collapseWs(t)
}

fun NotificationFingerprint.lastContentCore(content: String): String {
    var c = collapseWs(content)
    c = c.replace(
        Regex("""^\d+\s+(new\s+)?messages?:?\s*""", RegexOption.IGNORE_CASE), ""
    )
    c = c.replace(Regex("""^\d{1,2}:\d{2}\s+"""), "")
    return collapseWs(c)
}

fun NotificationFingerprint.stableGeneric(
    pkg: String, title: String, lastContent: String,
    latestSender: String, latestMsgTs: Long
): String = hash(
    "gravl2", pkg,
    listOf(
        titleCore(title),
        hash("content", "", listOf(lastContentCore(lastContent))),
        hash("sender", "", listOf(collapseWs(latestSender))),
        if (latestMsgTs > 0) "msg:$latestMsgTs" else "msg:none"
    )
)

fun NotificationFingerprint.identityHash(
    pkg: String, tagHash: String, notifId: Int, channelId: String,
    conversationHash: String
): String = hash(
    "identity", pkg,
    listOf(tagHash, notifId.toString(), channelId, conversationHash)
)

/** Seen/expired registry records (FIX426-A §5.3): hashes only. */
data class SeenRecord(
    val identityHash: String,
    val stableFp: String,
    val latestMsgTs: Long = 0L,
    val msgCount: Int = 0,
    val firstSeenWallMs: Long = 0L,
    val lastSeenWallMs: Long = 0L,
    val lastDecision: String = ""
)

object SeenLogic {
    const val MAX_RECORDS = 500
    const val TTL_MS = 7L * 24 * 60 * 60 * 1000

    fun prune(records: List<SeenRecord>, nowMs: Long): List<SeenRecord> =
        records.filter { nowMs - it.lastSeenWallMs <= TTL_MS }
            .sortedBy { it.lastSeenWallMs }
            .takeLast(MAX_RECORDS)

    fun upsert(
        records: List<SeenRecord>, record: SeenRecord, nowMs: Long
    ): List<SeenRecord> {
        val existing = records.firstOrNull {
            it.identityHash == record.identityHash
        }
        val merged = if (existing != null) {
            record.copy(firstSeenWallMs = existing.firstSeenWallMs)
        } else record
        return prune(
            records.filter { it.identityHash != record.identityHash } + merged,
            nowMs
        )
    }

    fun encodeAll(records: List<SeenRecord>): String =
        records.joinToString("\n") { r ->
            listOf(
                r.identityHash, r.stableFp, r.latestMsgTs.toString(),
                r.msgCount.toString(), r.firstSeenWallMs.toString(),
                r.lastSeenWallMs.toString(), r.lastDecision
            ).joinToString("|")
        }

    fun decodeAll(raw: String): List<SeenRecord> =
        raw.split("\n").filter { it.isNotBlank() }.mapNotNull { line ->
            try {
                val f = line.split("|")
                if (f.size < 7) null else SeenRecord(
                    f[0], f[1], f[2].toLong(), f[3].toInt(),
                    f[4].toLong(), f[5].toLong(), f[6]
                )
            } catch (e: Exception) { null }
        }
}

/** Cutout-aware two-zone pill layout (FIX426-NOTCH §3). */
object PillCutoutLogic {
    const val CLEARANCE_DP = 4f

    data class RectDp(
        val left: Float, val top: Float,
        val right: Float, val bottom: Float
    ) {
        fun intersects(o: RectDp): Boolean =
            left < o.right && right > o.left &&
                top < o.bottom && bottom > o.top
        fun inflated(d: Float): RectDp =
            RectDp(left - d, top - d, right + d, bottom + d)
        val width: Float get() = right - left
    }

    data class Layout(
        val forbiddenLocal: List<RectDp>,
        val rightTextMaxWidthDp: Float,
        val effectiveShiftDp: Float,
        val clamped: Boolean,
        val rightMarkRightAligned: Boolean
    )

    fun syntheticRect(screenWidthDp: Float, safeInsetTopDp: Float): RectDp {
        val cx = screenWidthDp / 2f
        val h = if (safeInsetTopDp > 0f) safeInsetTopDp else 24f
        return RectDp(cx - 12f, 0f, cx + 12f, h)
    }

    private fun forbiddenAt(
        pillWidthDp: Float, pillHeightDp: Float,
        pillLeftScreenDp: Float, pillTopScreenDp: Float,
        cutoutsScreenDp: List<RectDp>, shiftDp: Float
    ): List<RectDp> {
        val pill = RectDp(0f, 0f, pillWidthDp, pillHeightDp)
        return cutoutsScreenDp.map { c ->
            c.inflated(CLEARANCE_DP).let {
                RectDp(
                    it.left - pillLeftScreenDp - shiftDp,
                    it.top - pillTopScreenDp,
                    it.right - pillLeftScreenDp - shiftDp,
                    it.bottom - pillTopScreenDp
                )
            }
        }.filter { it.intersects(pill) }
    }

    /** Fixed content that must never slide under the hole: left slot
     *  and the right mark (right-aligned fallback interval). */
    private fun fixedClear(
        pillWidthDp: Float, pillHeightDp: Float,
        forbidden: List<RectDp>
    ): Boolean {
        val left = RectDp(14f, 0f, 42f, pillHeightDp)
        val mark = RectDp(
            pillWidthDp - 34f, 0f, pillWidthDp - 14f, pillHeightDp
        )
        return forbidden.none { it.intersects(left) || it.intersects(mark) }
    }

    fun layout(
        pillWidthDp: Float, pillHeightDp: Float,
        pillLeftScreenDp: Float, pillTopScreenDp: Float,
        cutoutsScreenDp: List<RectDp>,
        requestedShiftDp: Float
    ): Layout {
        var shift = requestedShiftDp
        var forbidden = forbiddenAt(
            pillWidthDp, pillHeightDp, pillLeftScreenDp,
            pillTopScreenDp, cutoutsScreenDp, shift
        )
        if (!fixedClear(pillWidthDp, pillHeightDp, forbidden) &&
            requestedShiftDp != 0f
        ) {
            // Largest same-sign shift that clears (binary search).
            var lo = 0f
            var hi = kotlin.math.abs(requestedShiftDp)
            val sign = if (requestedShiftDp > 0) 1f else -1f
            repeat(24) {
                val mid = (lo + hi) / 2f
                val f = forbiddenAt(
                    pillWidthDp, pillHeightDp, pillLeftScreenDp,
                    pillTopScreenDp, cutoutsScreenDp, sign * mid
                )
                if (fixedClear(pillWidthDp, pillHeightDp, f)) lo = mid
                else hi = mid
            }
            shift = sign * lo
            forbidden = forbiddenAt(
                pillWidthDp, pillHeightDp, pillLeftScreenDp,
                pillTopScreenDp, cutoutsScreenDp, shift
            )
        }
        val maxForbiddenRight = forbidden.maxOfOrNull { it.right }
        val cap = if (maxForbiddenRight == null) {
            PillSlotLogic.RIGHT_SLOT_DP
        } else {
            ((pillWidthDp - PillSlotLogic.PADDING_DP) - maxForbiddenRight)
                .coerceIn(0f, PillSlotLogic.RIGHT_SLOT_DP)
        }
        val centredMark = RectDp(
            pillWidthDp - 52f, 0f, pillWidthDp - 32f, pillHeightDp
        )
        return Layout(
            forbiddenLocal = forbidden,
            rightTextMaxWidthDp = cap,
            effectiveShiftDp = shift,
            clamped = kotlin.math.abs(shift - requestedShiftDp) > 0.01f,
            rightMarkRightAligned =
                forbidden.any { it.intersects(centredMark) }
        )
    }

    /** Content intervals the UI actually uses (single source). */
    fun intervalsFor(
        variant: String, layout: Layout, pillWidthDp: Float = 136f,
        pillHeightDp: Float = 41f
    ): List<RectDp> {
        val left = when (variant) {
            "avatar", "art" -> RectDp(14f, 6.5f, 42f, 34.5f)
            "ring" -> RectDp(15f, 7.5f, 41f, 33.5f)
            else -> RectDp(17.5f, 10f, 38.5f, 31f) // 21dp glyph
        }
        val rightEdge = pillWidthDp - PillSlotLogic.PADDING_DP
        val right = when (variant) {
            "mark" -> if (layout.rightMarkRightAligned) {
                RectDp(rightEdge - 20f, 10.5f, rightEdge, 30.5f)
            } else {
                RectDp(rightEdge - 38f, 10.5f, rightEdge - 18f, 30.5f)
            }
            "badge" -> RectDp(rightEdge - 20f, 10.5f, rightEdge, 30.5f)
            "none" -> null
            else -> RectDp(
                rightEdge - layout.rightTextMaxWidthDp, 10f,
                rightEdge, pillHeightDp - 10f
            )
        }
        return listOfNotNull(left, right)
    }

    /** Rolling-time font step: shrink before ever truncating.
     *  0.62em/char covers bold tabular digits + colon + safety
     *  margin (v4.2.21: recording last digit clipped at 0.55). */
    fun timeFontSp(capDp: Float, charCount: Int): Float {
        for (sp in listOf(14f, 13f, 12f, 11f, 10f, 9f, 8f, 7f)) {
            if (charCount * sp * 0.62f <= capDp) return sp
        }
        return 7f
    }

    fun contentVisibleAtWidth(grownWidthDp: Float): Boolean =
        grownWidthDp >= 112f
}

/** Call-control route logic (FIX426-B §3/§4). Pure. */
object CallControlLogic {
    enum class Control { ANSWER, DECLINE, END, MUTE, SPEAKER, HOLD, VIDEO }
    enum class PkgClass { PSTN, VOIP, OTHER }

    fun pkgClass(pkg: String): PkgClass = when {
        pkg in MessageCallLogic.DIALER_PKGS || pkg.contains("dialer") ->
            PkgClass.PSTN
        pkg in MessageCallLogic.VOIP_PKGS -> PkgClass.VOIP
        else -> PkgClass.OTHER
    }

    /** TelecomManager.endCall decline guard: only a lone ringing
     *  call may be rejected this way (never hang up the active one). */
    fun declineViaTelecomAllowed(
        state: String, hasActiveCallCard: Boolean
    ): Boolean = state == "incoming" && !hasActiveCallCard

    enum class SpeakerOff { CLEAR_ONLY, EARPIECE_ALLOWED }
    fun speakerOff(btOrWiredAvailable: Boolean): SpeakerOff =
        if (btOrWiredAvailable) SpeakerOff.CLEAR_ONLY
        else SpeakerOff.EARPIECE_ALLOWED

    fun holdVisible(
        pkgClass: PkgClass, state: String,
        companionCapHold: Boolean, hasNotifHold: Boolean
    ): Boolean = pkgClass == PkgClass.PSTN && state == "ongoing" &&
        (companionCapHold || hasNotifHold)

    /** Ordered honest routes for a control; empty = do not show. */
    fun routes(
        control: Control, pkgClass: PkgClass, state: String,
        hasNotifAction: Boolean, companionBound: Boolean,
        companionCapHold: Boolean, answerPermGranted: Boolean,
        shizukuReady: Boolean, audioModeInCall: Boolean,
        audioMode: Int = 0, a11yBound: Boolean = false
    ): List<String> = when (control) {
        Control.ANSWER, Control.DECLINE -> buildList {
            // Fastest route first (v4.2.19): companion Telecom call
            // is direct; the notification PendingIntent is next.
            if (companionBound && pkgClass == PkgClass.PSTN) add("C")
            if (hasNotifAction) add("N")
            if (pkgClass == PkgClass.PSTN && answerPermGranted) add("T")
            if (pkgClass == PkgClass.VOIP && shizukuReady) add("S")
        }
        Control.END -> buildList {
            if (companionBound && pkgClass == PkgClass.PSTN) add("C")
            if (hasNotifAction) add("N")
            if (pkgClass == PkgClass.PSTN && answerPermGranted) add("T")
            if (pkgClass == PkgClass.VOIP && shizukuReady) add("S")
        }
        Control.SPEAKER, Control.MUTE -> buildList {
            if (state !in setOf("ongoing", "outgoing")) return@buildList
            if (companionBound && pkgClass == PkgClass.PSTN) add("C")
            // D = click dialer's own speaker/mute toggle via a11y
            // (how other islands do it when Telecom ignores us).
            if (a11yBound && pkgClass == PkgClass.PSTN) add("D")
            if (hasNotifAction) add("N")
            // v4.2.8 honesty: route A (AudioManager) is NOT a real
            // PSTN route. Owner proof: mute readback flipped but
            // dialer never muted; speaker request ignored in
            // MODE_IN_CALL. A only for VoIP/communication mode
            // (3), where the app can own routing. PSTN without
            // companion/notif action => no button at all.
            if (pkgClass != PkgClass.PSTN &&
                (audioMode == 3 || (audioMode == 0 && audioModeInCall))
            ) add("A")
            // D clicks the app's own toggle: after N already
            // fired it would toggle back (WhatsApp latency/
            // never-applied reports, v4.2.22). Only without N.
            if (a11yBound && pkgClass != PkgClass.PSTN &&
                !hasNotifAction) add("D")
        }
        Control.HOLD ->
            if (holdVisible(pkgClass, state, companionCapHold, hasNotifAction)) {
                buildList {
                    if (companionCapHold) add("C")
                    if (hasNotifAction) add("N")
                }
            } else emptyList()
        Control.VIDEO -> if (hasNotifAction) listOf("N") else emptyList()
    }

    /** Companion <-> card matching ambiguity (state-compatible). */
    fun matchAmbiguous(
        companionStates: List<String>, cardStates: List<String>
    ): Boolean {
        if (companionStates.size <= 1 || cardStates.size <= 1) return false
        fun compat(c: String, k: String): Boolean = when (c) {
            "RINGING" -> k == "incoming" || k == "screening"
            "DIALING" -> k == "outgoing"
            "ACTIVE", "HOLDING" -> k == "ongoing"
            else -> false
        }
        return cardStates.any { k ->
            companionStates.count { compat(it, k) } > 1
        }
    }

    fun deadKey(pkg: String, mode: Int, control: Control): String =
        "$pkg|$mode|${control.name}"

    /** v4.2.8: state-scoped so an outgoing failure cannot kill
     *  the control for the answered call. */
    fun deadKey(
        pkg: String, mode: Int, state: String, control: Control
    ): String = "$pkg|$mode|$state|${control.name}"

    /** Notification-label hold state (QA v4.2.6): a Resume-call /
     *  Unhold action means the call is currently held; a Hold
     *  action means it is not. Null when no hold action exists. */
    fun notifHolding(labels: List<String>): Boolean? {
        val ls = labels.map { it.trim().lowercase() }
        return when {
            ls.any { it.contains("unhold") || it.contains("resume call") } ->
                true
            ls.any { it == "hold" || it.contains("hold call") } -> false
            else -> null
        }
    }

    /** Hold readback: companion state, or notification label flip
     *  to the target state. Without either, never confirmed —
     *  a notification-only hold must not dead-circle on success. */
    fun holdConfirmed(
        companionHolding: Boolean?, notifHolding: Boolean?,
        targetHold: Boolean
    ): Boolean = companionHolding == targetHold ||
        notifHolding == targetHold
}

/** Recording reveal gate (FIX426-C §6.3): 10s, never sticky. */
object RecordingRevealGate {
    const val TIMEOUT_MS = 10_000L
    fun isActive(setAtMs: Long, nowMs: Long): Boolean =
        setAtMs > 0 && nowMs - setAtMs < TIMEOUT_MS
}

/** Recording paused state machine (FIX426-C §6.1): confirmed
 *  signals only; SystemUI tokens/verbs never drive state. */
object RecStateLogic {
    data class State(
        val pausedConfirmed: Boolean = false,
        val pausedBy: String = "none",
        val timerProven: Boolean = false,
        val lastTokenSec: Long = -1L,
        val lastTokenAtMs: Long = 0L,
        val advancingPolls: Int = 0,
        val frozenSinceMs: Long = 0L,
        val frozenPolls: Int = 0,
        val highWaterMs: Long = 0L,
        // Recorder-timer value at/just before the pause. While
        // paused the token may still tick +1 before freezing, so
        // only an advance to pausedTokenSec+2 proves an external
        // resume; +1 alone never un-pauses (fix 2).
        val pausedTokenSec: Long = -1L
    )

    data class Signal(
        val recorderVerb: ToolbarNodeLogic.Verb? = null,
        val notifPaused: Boolean? = null,
        val timerTokenSec: Long? = null,
        val timerFromRecorder: Boolean = false
    )

    fun monotonic(highWaterMs: Long, computedMs: Long): Long =
        maxOf(highWaterMs, computedMs.coerceAtLeast(0))

    fun onPoll(
        state: State, signal: Signal,
        displayedMs: Long, nowElapsedMs: Long
    ): State {
        var s = state.copy(
            highWaterMs = monotonic(state.highWaterMs, displayedMs)
        )
        // v4.2.8: toolbar verb NEVER drives state. The proven
        // iv_play_or_pause node is a toggle whose id contains
        // "pause" in both states; treating it as PAUSE un-paused
        // the card every poll. State = timer freeze/advance +
        // notification signal only.
        signal.notifPaused?.let { paused ->
            // Notification signal is authoritative, but keep the
            // timer baseline so a later external resume/pause is
            // still detected from the recorder timer itself.
            return s.copy(
                pausedConfirmed = paused,
                pausedBy = if (paused) "notification" else "none",
                pausedTokenSec = if (paused) {
                    if (s.pausedTokenSec >= 0) s.pausedTokenSec
                    else s.lastTokenSec
                } else -1L
            )
        }
        // Timer path: recorder-package token only.
        val token = signal.timerTokenSec
        if (token == null || !signal.timerFromRecorder) return s
        val displayedSec = displayedMs / 1000
        // A token far AHEAD of the display is not our timer
        // (wall-clock shaped): reject. A token BEHIND the display
        // is exactly "real recorder paused while the island kept
        // counting" — the old |diff|<=3 gate reset the machine on
        // every poll once they diverged >3s, so it could never
        // recover (fix 2). Behind-tokens may prove a freeze.
        if (token - displayedSec > 3 && !s.pausedConfirmed) {
            return s.copy(
                timerProven = false, advancingPolls = 0,
                lastTokenSec = token, lastTokenAtMs = nowElapsedMs,
                frozenPolls = 0, frozenSinceMs = 0L
            )
        }
        if (s.lastTokenSec < 0) {
            // First readable token after a session pause: adopt it
            // as the frozen baseline, never as a resume.
            return s.copy(
                lastTokenSec = token, lastTokenAtMs = nowElapsedMs,
                pausedTokenSec = if (s.pausedConfirmed &&
                    s.pausedTokenSec < 0
                ) token else s.pausedTokenSec
            )
        }
        return when {
            token > s.lastTokenSec -> {
                if (s.pausedConfirmed) {
                    // +1 may be the tick that landed before the
                    // freeze; only +2 past the pause baseline (or
                    // past the last frozen token when no baseline
                    // was recorded) proves an external resume.
                    val baseline = if (s.pausedTokenSec >= 0) {
                        s.pausedTokenSec
                    } else s.lastTokenSec
                    if (token < baseline + 2) {
                        return s.copy(
                            lastTokenSec = token,
                            lastTokenAtMs = nowElapsedMs,
                            frozenPolls = 0, frozenSinceMs = 0L
                        )
                    }
                }
                val advancing = s.advancingPolls + 1
                s.copy(
                    pausedConfirmed = false, pausedBy = "none",
                    pausedTokenSec = -1L,
                    timerProven = s.timerProven || advancing >= 3,
                    advancingPolls = advancing,
                    lastTokenSec = token, lastTokenAtMs = nowElapsedMs,
                    frozenPolls = 0, frozenSinceMs = 0L
                )
            }
            token == s.lastTokenSec -> {
                val frozenPolls = s.frozenPolls + 1
                // frozenPolls, not frozenSinceMs>0: 0 is a valid
                // start time and the old sentinel reset the span
                // on every poll.
                val frozenSince = if (s.frozenPolls > 0) {
                    s.frozenSinceMs
                } else s.lastTokenAtMs
                val frozenSpan = nowElapsedMs - frozenSince
                // Proven timer: 3 polls / 3s. Unproven timer: a
                // longer freeze (4 polls / 4s) is itself proof —
                // a running recorder timer cannot sit still that
                // long, and requiring prior advancing polls made
                // an early/external pause undetectable (fix 2).
                val pauseNow = (s.timerProven && frozenPolls >= 3 &&
                    frozenSpan >= 3_000L) ||
                    (frozenPolls >= 4 && frozenSpan >= 4_000L)
                s.copy(
                    pausedConfirmed = s.pausedConfirmed || pauseNow,
                    pausedBy = if (pauseNow && !s.pausedConfirmed) {
                        "timer"
                    } else s.pausedBy,
                    pausedTokenSec = if (s.pausedConfirmed ||
                        pauseNow
                    ) {
                        if (s.pausedTokenSec >= 0) s.pausedTokenSec
                        else token
                    } else s.pausedTokenSec,
                    frozenPolls = frozenPolls,
                    frozenSinceMs = frozenSince,
                    lastTokenAtMs = nowElapsedMs
                )
            }
            else -> s.copy(
                // Token went backwards: unproven, never pauses,
                // and never un-pauses a session-confirmed pause.
                timerProven = false, advancingPolls = 0,
                lastTokenSec = token, lastTokenAtMs = nowElapsedMs,
                frozenPolls = 0, frozenSinceMs = 0L
            )
        }
    }

    /** Session-authoritative pause (island tap / confirm /
     *  notification): sync the machine so the next poll cannot
     *  un-pause the card before freeze detection catches up —
     *  that race resumed the island timer after collapse while
     *  the real recording stayed paused (fix 2). [baselineTokenSec]
     *  is the recorder timer just before the click (-1 unknown);
     *  lastTokenSec resets so the first post-pause token is
     *  adopted as the frozen baseline, not read as a resume. */
    fun onSessionPaused(
        state: State, baselineTokenSec: Long, by: String
    ): State = state.copy(
        pausedConfirmed = true, pausedBy = by,
        pausedTokenSec = baselineTokenSec,
        lastTokenSec = -1L, lastTokenAtMs = 0L,
        advancingPolls = 0, frozenPolls = 0, frozenSinceMs = 0L
    )

    /** Session-authoritative resume (island tap / confirm). */
    fun onSessionResumed(state: State): State = state.copy(
        pausedConfirmed = false, pausedBy = "none",
        pausedTokenSec = -1L,
        lastTokenSec = -1L, lastTokenAtMs = 0L,
        advancingPolls = 0, frozenPolls = 0, frozenSinceMs = 0L
    )
}

/**
 * Pause/Resume tap confirmation (fix 2). Samples are
 * (elapsedMs, recorderTimerSec) taken after the toolbar click.
 * The old pause confirm required EVERY sample <= first+1, so a
 * timer that ticked +2 before freezing could never confirm:
 * 4.5s timeout, revert to the pre-tap anchor, island counting
 * again while really paused, false "Couldn't pause" toast.
 * Confirm on the trailing frozen run instead, and only call a
 * tap failed on positive proof the timer kept running — an
 * unreadable/ambiguous timer (toolbar auto-collapsed) keeps the
 * optimistic session state and lets poll reconciliation decide,
 * never a false toast.
 */
object RecPauseLogic {
    const val CONFIRM_TIMEOUT_MS = 6_000L

    /** Trailing run of equal timer values: (count, spanMs). */
    private fun trailingFrozen(
        samples: List<Pair<Long, Long>>
    ): Pair<Int, Long> {
        if (samples.isEmpty()) return 0 to 0L
        val last = samples.last().second
        var i = samples.size - 1
        while (i > 0 && samples[i - 1].second == last) i--
        return (samples.size - i) to
            (samples.last().first - samples[i].first)
    }

    fun pauseConfirmed(
        samples: List<Pair<Long, Long>>,
        notifPaused: Boolean?
    ): Boolean {
        if (notifPaused == true) return true
        val (count, span) = trailingFrozen(samples)
        // 1s-resolution timer: equal values >=1.6s apart cannot
        // be a running timer; require a 3rd sample unless the
        // span alone is >=2s (sparse reads after collapse).
        return (count >= 3 && span >= 1_500L) ||
            (count >= 2 && span >= 2_000L)
    }

    fun resumeConfirmed(
        samples: List<Pair<Long, Long>>,
        notifPaused: Boolean?
    ): Boolean {
        if (notifPaused == false && samples.isNotEmpty()) {
            // Notification says running again; still require the
            // timer to have moved so a stale signal can't confirm.
            val first = samples.first().second
            if (samples.last().second > first) return true
        }
        if (samples.size < 2) return false
        val min = samples.minOf { it.second }
        return samples.last().second >= min + 2
    }

    /** Positive proof the pause click did NOT take: the timer
     *  advanced at ~real time across the recent window. Anything
     *  else (unreadable, frozen-ish, slow) is not a failure. */
    fun pauseProvenFailed(
        samples: List<Pair<Long, Long>>
    ): Boolean {
        if (samples.size < 3) return false
        val last = samples.last()
        // Window covering at least the last 3s of samples.
        val window = samples.filter { last.first - it.first <= 3_500L }
        if (window.size < 3) return false
        val spanMs = last.first - window.first().first
        val advancedSec = last.second - window.first().second
        return spanMs >= 2_500L && advancedSec >= 3 &&
            advancedSec * 1000L >= spanMs - 1_000L
    }

    /** Positive proof the resume click did NOT take: timer still
     *  frozen across a long trailing run. */
    fun resumeProvenFailed(
        samples: List<Pair<Long, Long>>
    ): Boolean {
        val (count, span) = trailingFrozen(samples)
        return count >= 3 && span >= 3_000L
    }
}

/** Shape-only recording diagnostics helpers (FIX426-C §7). */
object RecDiagLogic {
    private val timerRe = Regex("""^\d{1,2}:\d{2}(:\d{2})?$""")

    fun textShape(s: String): String = when {
        s.isBlank() -> "empty"
        timerRe.matches(s.trim()) -> "timer"
        s.trim().all { it.isDigit() } -> "digits"
        s.any { it.isLetter() } -> "alpha"
        else -> "other"
    }

    fun chunk(items: List<String>, maxChars: Int = 3_500): List<String> {
        val out = mutableListOf<String>()
        var current = StringBuilder()
        for (item in items) {
            if (current.isNotEmpty() &&
                current.length + item.length + 1 > maxChars
            ) {
                out += current.toString()
                current = StringBuilder()
            }
            if (current.isNotEmpty()) current.append(',')
            current.append(item.take(maxChars))
        }
        if (current.isNotEmpty()) out += current.toString()
        return out
    }

    /** UI model gate v4.2.8: direct Pause/Resume + End only. */
    fun recordingButtons(): List<String> = listOf("pauseResume", "end")
}

/**
 * Drag glow on expanded cards (owner spec): a soft radial wash
 * centred on the finger while touching/dragging a card. Pure
 * numbers/math here; OverlayController only observes (Initial
 * pass, never consumes) and draws. Centre smoothing is an
 * exponential approach with tau 45ms; on release the centre
 * freezes where it is and only the alpha fades (150ms).
 */
object DragGlowLogic {
    const val COLOR_ARGB = 0xFFCFE6F2.toInt()
    const val RADIUS_DP = 132f
    const val CLIP_RADIUS_DP = 38f
    const val FADE_MS = 150L
    const val TAU_MS = 45f
    const val PEAK_ALPHA = 0.26f

    /** Radial stops: fraction of radius -> alpha at full fade. */
    val STOPS: List<Pair<Float, Float>> = listOf(
        0f to PEAK_ALPHA,
        0.25f to 0.22f,
        0.5f to 0.13f,
        0.75f to 0.045f,
        1f to 0f
    )

    /** Alpha at [fraction] of the radius (linear between stops). */
    fun alphaAt(fraction: Float): Float {
        val f = fraction.coerceIn(0f, 1f)
        for (i in 1 until STOPS.size) {
            val (f1, a1) = STOPS[i]
            if (f <= f1) {
                val (f0, a0) = STOPS[i - 1]
                if (f1 <= f0) return a1
                return a0 + (a1 - a0) * ((f - f0) / (f1 - f0))
            }
        }
        return 0f
    }

    /** Exponential smoothing factor for a frame of [dtMs]. */
    fun smoothingFactor(dtMs: Float): Float {
        if (dtMs <= 0f) return 0f
        return (1.0 - kotlin.math.exp(-dtMs / TAU_MS.toDouble()))
            .toFloat().coerceIn(0f, 1f)
    }

    fun smooth(current: Float, target: Float, dtMs: Float): Float =
        current + (target - current) * smoothingFactor(dtMs)

    /** Alpha after [dtMs] of the 150ms fade in (down) or out. */
    fun fadeStep(current: Float, dtMs: Float, down: Boolean): Float {
        val step = dtMs / FADE_MS.toFloat()
        return if (down) {
            (current + step).coerceIn(0f, 1f)
        } else {
            (current - step).coerceIn(0f, 1f)
        }
    }
}

/**
 * Master switch (owner spec, v4.2.11): 80dp flat circle, 26dp
 * power glyph, green on / red off, colour animated 250ms
 * FastOutSlowIn through an orange midpoint (sRGB lerp — an
 * Oklab animation would pass through mustard, not orange),
 * press spring 0.35/450 to 0.92 with overshoot on release,
 * 20dp glow, 64dp status banner, 190dp power card, 76dp nav
 * rows. No visible label; semantics-only "Island power".
 */
object MasterSwitchLogic {
    const val CIRCLE_DP = 80f
    const val GLYPH_DP = 26f
    const val GREEN_ARGB = 0xFF30E15D.toInt()
    const val RED_ARGB = 0xFFEF2731.toInt()
    const val COLOR_MS = 250
    const val PRESS_DAMPING = 0.35f
    const val PRESS_STIFFNESS = 450f
    const val PRESS_SCALE = 0.92f
    const val GLOW_DP = 20f
    const val BANNER_DP = 64f
    const val POWER_CARD_DP = 190f
    const val NAV_ROW_DP = 76f
    const val BANNER_MS = 250
    const val HOME_BG_ARGB = 0xFF000000.toInt()
    const val HOME_CARD_ARGB = 0xFF111111.toInt()
    /** Semantics only — no visible label on the home screen. */
    const val POWER_DESCRIPTION = "Island power"

    /** Kill switch: previews must not create/resurrect island
     *  content while the master switch is off (QA v4.2.10). */
    fun previewAllowed(masterEnabled: Boolean): Boolean =
        masterEnabled

    fun bannerTitle(on: Boolean): String =
        if (on) "Ready" else "Island off"

    fun bannerSubtitle(on: Boolean): String =
        if (on) "Listening for apps…" else "Tap power to turn on"

    /**
     * Banner slide direction: +1 = new banner enters from
     * below (turning on), -1 = enters from above (turning
     * off), 0 = no change.
     */
    fun slideDirection(fromOn: Boolean, toOn: Boolean): Int = when {
        fromOn == toOn -> 0
        toOn -> 1
        else -> -1
    }

    /** Per-channel sRGB lerp between two ARGB colours. */
    fun lerpArgb(from: Int, to: Int, fraction: Float): Int {
        val f = fraction.coerceIn(0f, 1f)
        fun channel(shift: Int): Int {
            val a = (from ushr shift) and 0xFF
            val b = (to ushr shift) and 0xFF
            return (a + (b - a) * f).toInt().coerceIn(0, 255)
        }
        return (channel(24) shl 24) or (channel(16) shl 16) or
            (channel(8) shl 8) or channel(0)
    }

    /** Circle colour for on-fraction 0 (off/red) .. 1 (on/green). */
    fun colorArgb(onFraction: Float): Int =
        lerpArgb(RED_ARGB, GREEN_ARGB, onFraction)
}

/**
 * v4.2.26 OTP copy pill: extract a one-time code from a
 * just-arrived notification. Keyword context is REQUIRED (a bare
 * number is never a code), digits only, 4-8 long. Pure; the caller
 * keeps the result in memory only — never logged, never persisted.
 */
object OtpLogic {
    private val KEYWORDS = listOf(
        "otp", "one-time", "one time", "verification code",
        "verify code", "security code", "login code",
        "confirmation code", "auth code", "authentication code",
        "passcode", "your code", "code is", "code:", "use code",
        "enter code", "verification pin", "otp is"
    )

    // 4-8 digits, optionally grouped once by space/hyphen
    // ("123 456", "123-456"), never part of a longer digit run.
    private val CODE = Regex(
        """(?<!\d)(\d{4,8}|\d{3,4}[ -]\d{3,4})(?!\d)"""
    )

    /** Code in [text], or null. Keyword must sit within 48 chars
     *  before the code or 32 chars after it. */
    fun extract(text: String): String? {
        if (text.isBlank()) return null
        val lower = text.lowercase()
        val keywordSpans = KEYWORDS.flatMap { kw ->
            generateSequence(lower.indexOf(kw)) { prev ->
                lower.indexOf(kw, prev + 1).takeIf { it >= 0 }
            }.takeWhile { it >= 0 }
                .map { it to it + kw.length }.toList()
        }
        if (keywordSpans.isEmpty()) return null
        for (m in CODE.findAll(text)) {
            val digits = m.value.filter { it.isDigit() }
            if (digits.length !in 4..8) continue
            // Money / percent / date shapes are not codes even
            // near a keyword ("code applied: 50% off 1234").
            val before = text.substring(
                maxOf(0, m.range.first - 3), m.range.first
            )
            val after = text.getOrNull(m.range.last + 1)
            if (before.any { it in "₹$€£" } || after == '%') continue
            val near = keywordSpans.any { (ks, ke) ->
                (ke <= m.range.first && m.range.first - ke <= 48) ||
                    (ks > m.range.last && ks - m.range.last <= 32)
            }
            if (near) return digits
        }
        return null
    }

    /** First code across fields, in order. */
    fun extractFrom(vararg fields: String): String? {
        for (f in fields) extract(f)?.let { return it }
        return null
    }
}

/** v4.2.26 polling backoff: healthy/idle states poll slower;
 *  anything unhealthy keeps the fast 1s heal loop. Pure. */
object PollBackoffLogic {
    fun gateDelayMs(
        masterEnabled: Boolean, screenOn: Boolean, healthy: Boolean
    ): Long = when {
        !masterEnabled -> 5_000L
        !screenOn -> 5_000L
        healthy -> 3_000L
        else -> 1_000L
    }

    /** Media tick: callbacks carry changes; the poll only
     *  discovers session switches / late art. */
    fun mediaDelayMs(
        masterEnabled: Boolean, integrationEnabled: Boolean,
        gateHidden: Boolean, hasSession: Boolean,
        artMissing: Boolean
    ): Long = when {
        !masterEnabled || !integrationEnabled -> 5_000L
        gateHidden -> 5_000L
        !hasSession -> 4_000L
        artMissing -> 1_000L
        else -> 5_000L
    }

    /** Banner verify: drift observer is instant; this is the
     *  belt-and-braces check, so healthy streaks back off. */
    fun bannerVerifyDelayMs(healthyStreak: Int): Long = when {
        healthyStreak >= 3 -> 240_000L
        healthyStreak >= 1 -> 120_000L
        else -> 60_000L
    }
}

/** v4.2.26 media position: derived locally from the publish
 *  anchor so the 1s republish is gone. Pure. */
object MediaPositionLogic {
    fun currentMs(
        positionMs: Long, anchorElapsedMs: Long,
        nowElapsedMs: Long, playing: Boolean, durationMs: Long
    ): Long {
        var pos = positionMs
        if (playing && anchorElapsedMs > 0 &&
            nowElapsedMs > anchorElapsedMs
        ) {
            pos += nowElapsedMs - anchorElapsedMs
        }
        if (durationMs > 0) pos = pos.coerceIn(0, durationMs)
        return pos.coerceAtLeast(0)
    }

    /** Publish dedupe signature: everything VISIBLE except the
     *  position (derived locally) and the anchor. */
    fun signature(
        pkg: String, title: String, artist: String,
        durationMs: Long, playing: Boolean, spoken: Boolean,
        artKey: String
    ): String =
        "$pkg|$title|$artist|$durationMs|$playing|$spoken|$artKey"
}
