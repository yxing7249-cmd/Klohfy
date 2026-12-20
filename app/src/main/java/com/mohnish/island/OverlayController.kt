package com.mohnish.island

import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.animateColorAsState
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlin.math.roundToInt

val FastOutSlowIn = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)
val LinearOutSlowIn = CubicBezierEasing(0f, 0f, 0.2f, 1f)

private class OverlayOwners : LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry
    override val viewModelStore = ViewModelStore()
    private val savedStateController = SavedStateRegistryController.create(this)
    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateController.savedStateRegistry

    fun create() {
        savedStateController.performRestore(null)
        registry.currentState = Lifecycle.State.CREATED
        registry.currentState = Lifecycle.State.STARTED
        registry.currentState = Lifecycle.State.RESUMED
    }

    fun destroy() {
        registry.currentState = Lifecycle.State.DESTROYED
        viewModelStore.clear()
    }
}

/**
 * Two-window overlay shell (exact-copy architecture, REA A3/C1):
 *
 *  1. Visual window — always MATCH_PARENT. Collapsed flags 280
 *     (NOT_TOUCHABLE); expanded dim/blur flags track quantised morph
 *     progress. The window NEVER resizes during the morph, which kills
 *     the v4.0.1 black-flash / teleport / clipped-shell glitches and the
 *     per-frame updateViewLayout backlog behind the "jiggle".
 *  2. Pill touch window — a plain-View rect (pill + drag margins) with
 *     spec flags 262440 and a unified gesture machine. This is what
 *     receives tap/swipe over the status bar.
 *
 * Both windows are TYPE_ACCESSIBILITY_OVERLAY (2032) first, added through
 * the accessibility service's own context; TYPE_APPLICATION_OVERLAY
 * (2038) is only a fallback because a 2038 pill in the status-bar band
 * loses every touch to SystemUI (v4.0.1 root cause).
 */
object OverlayController {
    private var visualView: ComposeView? = null
    private var touchView: PillTouchView? = null
    private var owners: OverlayOwners? = null
    private var windowManager: WindowManager? = null
    private var appContext: Context? = null
    private var panelAvoidance = false
    private var panelSetAtMs = 0L
    private var panelSource = ""
    private var pollerTicks = 0
    private var lastCrashArmMs = 0L
    private var lastNoWindowLogMs = 0L
    // No-permission attach throttle (QA defect 2026-12-14): without a
    // legal window type, non-forced attach attempts (1s poller,
    // refreshVisibility on every state change) run at most every 15s
    // and the CLEAR_AND_WAIT line logs once per state change (30s
    // repeat). Permission appearing makes preferred != null, which
    // bypasses the throttle immediately; bind/unbind force-recreate
    // always bypasses it.
    private var lastNoPermissionAttachMs = 0L
    private var lastClearAndWaitLogMs = 0L
    private var lastClearAndWaitSig: String? = null
    private val handler = Handler(Looper.getMainLooper())
    private var gatePoller: Runnable? = null
    private var gateReceiverRegistered = false

    @Volatile var accessibilityBound = false
        private set
    @Volatile private var accessibilityContext: Context? = null
    @Volatile private var windowTypeUsed: Int? = null
    @Volatile var lastAttachError: String? = null
        private set
    /** Why the 2032 window failed while the 2038 fallback succeeded.
     *  v4.1.0 cleared this on fallback success, hiding the real cause. */
    @Volatile var lastUpgradeError: String? = null
        private set
    @Volatile private var lastUpgradeRetryMs = 0L
    private var accessibilityObserverRegistered = false

    /** Pill drag offset (px), written by the touch window, read by Compose. */
    val dragOffsetPx = mutableFloatStateOf(0f)

    /** Direction of the last committed swipe-swap (+1 next / -1 prev),
     *  consumed by the pill shrink-grow sequence for centre shift. */
    @Volatile var pendingSwapDirection: Int = 0

    // Pill exit hold (study §2): when the last activity ends (or
    // master turns off) the window must stay visible for the 200ms
    // shrink into the cutout instead of going GONE instantly.
    // Gate-hidden (screen off / lock / panel) never holds.
    @Volatile private var exitHoldUntilMs: Long = 0L
    @Volatile private var wasVisibleWithActivity: Boolean = false

    // Latest pill geometry from composition (dp), for the touch window.
    @Volatile private var pillCentreXD = 180f
    @Volatile private var pillTopDp = 8f
    @Volatile private var pillWidthDp = IslandGeometry.PILL_WIDTH_DP
    @Volatile private var pillHeightDp = IslandGeometry.PILL_HEIGHT_DP
    @Volatile private var touchWanted = true

    // Coalesced window-update state (change-checked, one pending runnable).
    private var pendingVisualUpdate: Runnable? = null
    private var lastVisualFlags = -1
    private var lastVisualDim = -1f
    private var lastVisualBlur = -1
    private var lastTouchRect = IntArray(4) { Int.MIN_VALUE }

    fun onAccessibilityBound(context: Context) {
        accessibilityBound = true
        accessibilityContext = context
        DiagLog.init(context)
        DiagLog.log(DiagLog.A11Y, "accessibility bound; force-recreating windows")
        // Force recreate on every bind transition (root cause 1): a
        // previous unbind may have left windows the system removed.
        attach(context, forceRecreate = true)
    }

    fun onAccessibilityUnbound() {
        DiagLog.log(DiagLog.A11Y, "accessibility unbound/destroyed")
        val wasBound = accessibilityBound
        accessibilityBound = false
        accessibilityContext = null
        if (!wasBound && visualView != null &&
            windowTypeUsed == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        ) return // duplicate unbind/destroy: already on fallback
        appContext?.let {
            attach(it, forceRecreate = true)
            if (Prefs.masterEnabled) IslandService.scheduleRestart(it, 400)
        }
    }

    /**
     * Reconcile the bound flag with the live service instance. Covers:
     * service connected before this object saw it (ordering inside
     * onServiceConnected), stale bound=true after a destroy that never
     * unbound, and ColorOS killing the service without a callback.
     */
    private fun reconcileAccessibility() {
        val svc = ExpressiveIslandAccessibilityService.instance
        if (svc != null) {
            if (!accessibilityBound || accessibilityContext !== svc) {
                accessibilityBound = true
                accessibilityContext = svc
            }
        } else if (accessibilityBound) {
            accessibilityBound = false
            accessibilityContext = null
        }
    }

    fun accessibilityGranted(context: Context): Boolean =
        ExpressiveIslandAccessibilityService.isEnabled(context)

    /** Granted in Settings but the service is not connected: the owner
     *  must toggle it off/on; nothing the app can do forces a rebind. */
    fun grantedNotBound(context: Context): Boolean {
        reconcileAccessibility()
        return accessibilityGranted(context) && !accessibilityBound
    }

    fun diagnostic(context: Context): String {
        reconcileAccessibility()
        return OverlayStatusLogic.diagnostic(
            windowTypeUsed = if (visualView != null) windowTypeUsed else null,
            accessibilityGranted = accessibilityGranted(context),
            accessibilityBound = accessibilityBound,
            upgradeError = lastUpgradeError,
            lastAttachError = lastAttachError
        )
    }

    fun refreshVisibility() {
        if (visualView == null) appContext?.let { attach(it) }
        // Profile toggle flips must hide/show immediately too.
        appContext?.let { updateGate(it) }
        val st = IslandState.state.value
        if (!st.expanded && st.sheet == null) {
            touchWanted = true
            updateVisualWindow(expandedIn = false, progress = 0f, replying = false)
        }
        updateVisibility()
    }

    fun setPanelAvoidance(active: Boolean, source: String = "") {
        if (active) {
            panelSetAtMs = System.currentTimeMillis()
            if (!panelAvoidance || panelSource != source) {
                DiagLog.log(DiagLog.GATE, "panel avoidance ON source=$source (auto-clears in ${PanelGate.TIMEOUT_MS}ms)")
            }
            panelSource = source
        } else if (panelAvoidance) {
            DiagLog.log(DiagLog.GATE, "panel avoidance OFF source=$source")
        }
        if (panelAvoidance == active && !active) return
        panelAvoidance = active
        appContext?.let { updateGate(it) } ?: updateVisibility()
    }

    /** Panel gate with 3s timeout (root cause 2): never sticky. */
    private fun panelGateActive(): Boolean {
        if (!panelAvoidance) return false
        if (PanelGate.isActive(panelSetAtMs, System.currentTimeMillis())) return true
        panelAvoidance = false
        DiagLog.log(DiagLog.GATE, "panel avoidance TIMEOUT cleared (was source=$panelSource)")
        return false
    }

    @Synchronized
    fun attach(context: Context, forceRecreate: Boolean = false) {
        val app = context.applicationContext
        appContext = app
        Prefs.init(app)
        reconcileAccessibility()
        registerAccessibilityObserver(app)
        DiagLog.init(app)
        // State-driven visibility: card arrival re-shows a GONE window
        // immediately; the 1s poller is only a watchdog (root cause 4).
        IslandState.onStateChanged = { refreshVisibility() }
        startGatePolling(app)
        val canOverlay = Settings.canDrawOverlays(app)
        val preferred = WindowSpec.preferredType(
            accessibilityBound && accessibilityContext != null,
            canOverlay
        )
        if (preferred != null) {
            // Permission/a11y present: self-heal immediately, and reset
            // so a later permission loss is attempted/logged at once.
            lastNoPermissionAttachMs = 0L
            lastClearAndWaitSig = null
        } else if (!forceRecreate && visualView == null) {
            // Already cleared and still no legal window type: throttle.
            // (visualView != null falls through so stale refs clear now.)
            val nowMs = System.currentTimeMillis()
            if (nowMs - lastNoPermissionAttachMs < NO_PERMISSION_RETRY_MS) return
            lastNoPermissionAttachMs = nowMs
        }
        val viewAttached = visualView?.parent != null ||
            visualView?.isAttachedToWindow == true
        when (AttachLogic.decide(
            hasView = visualView != null,
            viewAttached = viewAttached,
            preferredType = preferred,
            windowTypeUsed = windowTypeUsed,
            forceRecreate = forceRecreate
        )) {
            AttachLogic.Decision.REUSE -> {
                updateVisibility()
                return
            }
            AttachLogic.Decision.CLEAR_AND_WAIT -> {
                // Root cause 1: never return with stale dead refs set.
                detachInternal()
                lastAttachError =
                    "no overlay permission (grant Accessibility or Display over other apps)"
                val nowMs = System.currentTimeMillis()
                lastNoPermissionAttachMs = nowMs
                val sig = "canDrawOverlays=$canOverlay bound=$accessibilityBound"
                if (sig != lastClearAndWaitSig ||
                    nowMs - lastClearAndWaitLogMs > NO_PERMISSION_LOG_MS
                ) {
                    lastClearAndWaitSig = sig
                    lastClearAndWaitLogMs = nowMs
                    DiagLog.log(
                        DiagLog.WINDOW,
                        "attach CLEAR_AND_WAIT $sig (retry throttled)"
                    )
                }
                return
            }
            AttachLogic.Decision.RECREATE -> Unit
        }
        if (visualView != null && !viewAttached) {
            DiagLog.log(DiagLog.WINDOW, "stale detached window detected; recreating")
        }
        detachInternal()
        val preferredType = preferred ?: return // CLEAR_AND_WAIT returned above
        // Preferred first, other type as fallback. 2032 must go through the
        // accessibility service's own WindowManager or addView throws.
        val candidates = mutableListOf<Pair<Context, Int>>()
        fun addCandidate(type: Int) {
            when (type) {
                WindowSpec.TYPE_ACCESSIBILITY_OVERLAY ->
                    accessibilityContext?.let { candidates.add(it to type) }
                else -> if (Settings.canDrawOverlays(app)) {
                    candidates.add(app to type)
                }
            }
        }
        addCandidate(preferredType)
        addCandidate(
            if (preferredType == WindowSpec.TYPE_ACCESSIBILITY_OVERLAY) {
                WindowSpec.TYPE_APPLICATION_OVERLAY
            } else {
                WindowSpec.TYPE_ACCESSIBILITY_OVERLAY
            }
        )
        for ((windowContext, type) in candidates) {
            val wm = windowContext.getSystemService(WindowManager::class.java) ?: continue
            val own = OverlayOwners().apply { create() }
            val visual = ComposeView(windowContext).apply {
                setViewTreeLifecycleOwner(own)
                setViewTreeViewModelStoreOwner(own)
                setViewTreeSavedStateRegistryOwner(own)
                setContent { IslandRoot() }
            }
            val touch = PillTouchView(windowContext)
            try {
                wm.addView(visual, visualParams(type))
                try {
                    wm.addView(touch, touchParams(type))
                } catch (e: Exception) {
                    try { wm.removeView(visual) } catch (_: Exception) {}
                    throw e
                }
            } catch (e: Exception) {
                lastAttachError = "addView type=$type: ${e.javaClass.simpleName}"
                DiagLog.log(DiagLog.WINDOW, "attach FAILED type=$type ${e.javaClass.simpleName}")
                own.destroy()
                continue
            }
            windowManager = wm
            owners = own
            visualView = visual
            touchView = touch
            windowTypeUsed = type
            if (type == WindowSpec.TYPE_ACCESSIBILITY_OVERLAY) {
                lastAttachError = null
                lastUpgradeError = null
            } else if (accessibilityBound) {
                // Fallback while bound: keep the 2032 failure visible.
                lastUpgradeError = lastAttachError
                lastAttachError = null
            } else {
                lastAttachError = null
            }
            lastVisualFlags = -1; lastVisualDim = -1f; lastVisualBlur = -1
            lastTouchRect = IntArray(4) { Int.MIN_VALUE }
            DiagLog.log(
                DiagLog.WINDOW,
                "attached type=$type bound=$accessibilityBound " +
                    "canDrawOverlays=${Settings.canDrawOverlays(app)} " +
                    "revivalDeltaMs=" + RevivalLogic.deltaMs(
                        Prefs.revivalStampMs,
                        System.currentTimeMillis()
                    )
            )
            // Stamp consumed: later unrelated attaches must not
            // report a stale revival delta (QA minor).
            if (Prefs.revivalStampMs != 0L) Prefs.revivalStampMs = 0L
            startGatePolling(app)
            applyTouchRect(force = true)
            updateVisibility()
            return
        }
    }

    private const val TAG = "MohnishIsland"
    private const val NO_PERMISSION_RETRY_MS = 15_000L
    private const val NO_PERMISSION_LOG_MS = 30_000L

    private fun baseParams(type: Int, flags: Int): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type, flags, PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowSpec.cutoutMode(Build.VERSION.SDK_INT)
            if (Build.VERSION.SDK_INT >= 30) setFitInsetsTypes(0)
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }

    private fun visualParams(type: Int) =
        baseParams(type, WindowSpec.VISUAL_COLLAPSED_FLAGS)

    private fun touchParams(type: Int): WindowManager.LayoutParams {
        val density = (appContext?.resources?.displayMetrics?.density ?: 2f)
        val margin = IslandGeometry.TOUCH_MARGIN_DP
        val widthDp = pillWidthDp + margin * 2
        val heightDp = pillHeightDp + 8f
        return baseParams(type, WindowSpec.TOUCH_FLAGS).apply {
            width = (widthDp * density).roundToInt()
            height = (heightDp * density).roundToInt()
            x = ((pillCentreXD - widthDp / 2f) * density).roundToInt()
            y = ((pillTopDp - 4f) * density).roundToInt()
        }
    }

    @Synchronized
    private fun detachInternal() {
        val wm = windowManager
        touchView?.let { try { wm?.removeView(it) } catch (_: Exception) {} }
        visualView?.let { try { wm?.removeView(it) } catch (_: Exception) {} }
        owners?.destroy()
        visualView = null
        touchView = null
        owners = null
        windowTypeUsed = null
    }

    fun detach() = detachInternal()

    /** React the moment the owner toggles Accessibility in Settings. */
    private fun registerAccessibilityObserver(context: Context) {
        if (accessibilityObserverRegistered) return
        accessibilityObserverRegistered = true
        try {
            val uri = Settings.Secure.getUriFor(
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
            context.contentResolver.registerContentObserver(
                uri, false,
                object : android.database.ContentObserver(handler) {
                    override fun onChange(selfChange: Boolean) {
                        handler.postDelayed({
                            reconcileAccessibility()
                            if (Prefs.masterEnabled) {
                                appContext?.let { attach(it) }
                            }
                        }, 600) // let the system finish binding first
                    }
                }
            )
        } catch (e: Exception) {
            Log.w(TAG, "accessibility observer", e)
        }
    }

    private var configCallbacksRegistered = false

    private fun startGatePolling(context: Context) {
        if (!configCallbacksRegistered) {
            configCallbacksRegistered = true
            // Instant orientation gate: rotation must hide/show now,
            // not on the 1s poller tick (v4.2.20 landscape bug).
            try {
                context.applicationContext.registerComponentCallbacks(
                    object : ComponentCallbacks {
                        override fun onConfigurationChanged(
                            newConfig: Configuration
                        ) {
                            handler.post {
                                appContext?.let { updateGate(it) }
                                refreshVisibility()
                            }
                        }
                        override fun onLowMemory() {}
                    }
                )
            } catch (e: Exception) {
                Log.w(TAG, "config callbacks", e)
            }
        }
        if (gatePoller != null) return // one watchdog only, even across re-attach
        if (!gateReceiverRegistered) {
            gateReceiverRegistered = true
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context, intent: Intent) {
                    updateGate(context)
                    // Wake: media poll backs off while gate-hidden,
                    // so refresh it now instead of on its next tick.
                    if (intent.action == Intent.ACTION_SCREEN_ON ||
                        intent.action == Intent.ACTION_USER_PRESENT
                    ) {
                        MediaSource.refreshNow()
                    }
                }
            }
            try {
                context.registerReceiver(receiver, IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_USER_PRESENT)
                })
            } catch (e: Exception) { Log.w(TAG, "gate receiver", e) }
        }
        val poller = object : Runnable {
            override fun run() {
                pollerTicks++
                var healthy = false
                if (Prefs.masterEnabled) {
                    // Periodic recheck: if the accessibility service
                    // connects late (or ColorOS finally rebinds it),
                    // migrate off the fallback window automatically.
                    val wasBound = accessibilityBound
                    reconcileAccessibility()
                    val canOverlay = Settings.canDrawOverlays(context)
                    val preferred = WindowSpec.preferredType(
                        accessibilityBound && accessibilityContext != null,
                        canOverlay
                    )
                    val now = System.currentTimeMillis()
                    val view = visualView
                    when {
                        // No legal window type: do NOT call attach() every
                        // tick (QA log/churn loop). Clear stale refs once
                        // if a view lingers; otherwise just log throttled.
                        // The tick permission/a11y appears, preferred !=
                        // null and the branch below attaches immediately.
                        preferred == null -> {
                            if (view != null) {
                                appContext?.let { attach(it) }
                            } else if (now - lastNoWindowLogMs > NO_PERMISSION_LOG_MS) {
                                lastNoWindowLogMs = now
                                DiagLog.log(
                                    DiagLog.WINDOW,
                                    "no legal window type: bound=$accessibilityBound " +
                                        "canDrawOverlays=$canOverlay (grant Accessibility " +
                                        "or Display over other apps)"
                                )
                            }
                        }
                        // Self-heal: view gone or detached by the system
                        // (accessibility unbind) -> recreate.
                        view == null || view.parent == null ->
                            appContext?.let { attach(it) }
                        windowTypeUsed != preferred &&
                            (accessibilityBound != wasBound ||
                                now - lastUpgradeRetryMs > 5000) -> {
                            lastUpgradeRetryMs = now
                            appContext?.let { attach(it) }
                        }
                    }
                    // Crash net: keep a restart alarm armed while healthy
                    // (refreshed here, so it only fires if we actually die).
                    // Time-based (v4.2.26): tick interval now varies.
                    if (now - lastCrashArmMs >= 20_000L) {
                        lastCrashArmMs = now
                        IslandService.armCrashNet(context)
                    }
                    // Visibility mismatch heal.
                    val stNow = IslandState.state.value
                    val expectedVisible = stNow.masterEnabled && !stNow.gateHidden &&
                        (stNow.hasActivity || Prefs.singleTapEnabled ||
                            Prefs.longPressEnabled)
                    val actualVisible = visualView?.visibility == View.VISIBLE
                    if (visualView != null && expectedVisible != actualVisible) {
                        updateVisibility()
                    }
                    // Healthy = attached on the preferred window
                    // type with matching visibility: back off.
                    // Anything else keeps the 1s heal loop.
                    healthy = view != null && view.parent != null &&
                        preferred != null &&
                        windowTypeUsed == preferred &&
                        expectedVisible == actualVisible
                }
                // Touch watchdog: collapsed/idle => visual window MUST be
                // FLAG_NOT_TOUCHABLE; never block the user's phone.
                val st = IslandState.state.value
                if (!st.expanded && st.sheet == null && st.replyCardId == null &&
                    lastVisualFlags != -1 &&
                    lastVisualFlags and WindowSpec.FLAG_NOT_TOUCHABLE == 0
                ) {
                    Log.w(TAG, "touch watchdog: forcing visual window not-touchable")
                    healthy = false
                    updateVisualWindow(expandedIn = false, progress = 0f, replying = false)
                }
                updateGate(context)
                // v4.2.26 backoff: screen-off/master-off 5s,
                // healthy 3s, unhealthy 1s heal. Instant paths
                // (config callback, screen receiver, state
                // changes) are unaffected.
                val screenOn = try {
                    context.getSystemService(PowerManager::class.java)
                        ?.isInteractive ?: true
                } catch (e: Exception) { true }
                handler.postDelayed(
                    this,
                    PollBackoffLogic.gateDelayMs(
                        Prefs.masterEnabled, screenOn, healthy
                    )
                )
            }
        }
        gatePoller = poller
        handler.post(poller)
    }

    private fun updateGate(context: Context) {
        val pm = context.getSystemService(PowerManager::class.java)
        val km = context.getSystemService(KeyguardManager::class.java)
        val screenOn = pm?.isInteractive ?: true
        val locked = km?.isKeyguardLocked ?: false
        val config = context.resources.configuration
        val profile = OrientationGate.profile(
            landscape = config.orientation ==
                Configuration.ORIENTATION_LANDSCAPE,
            smallestWidthDp = config.smallestScreenWidthDp
        )
        val orientationHidden = OrientationGate.hidden(
            Prefs.calibration(profile).enabled
        )
        val hidden = !screenOn || (locked && !Prefs.showOnLockScreen) ||
            panelGateActive() || orientationHidden
        IslandState.setGateHidden(hidden)
        updateVisibility()
    }

    private fun updateVisibility() {
        val visual = visualView ?: return
        val s = IslandState.state.value
        val shortcutsArmed = Prefs.singleTapEnabled || Prefs.longPressEnabled
        val desired = s.masterEnabled && !s.gateHidden &&
            (s.hasActivity || shortcutsArmed)
        val now = System.currentTimeMillis()
        if (desired && s.hasActivity) wasVisibleWithActivity = true
        if (!desired && wasVisibleWithActivity && !s.gateHidden) {
            // Last pill leaving / master off: hold the window for
            // the shrink, then re-check. Touch dies immediately.
            wasVisibleWithActivity = false
            exitHoldUntilMs = now + 340L
            handler.postDelayed({ updateVisibility() }, 360L)
        }
        if (s.gateHidden) {
            wasVisibleWithActivity = false
            exitHoldUntilMs = 0L
        }
        val visible = desired || (!s.gateHidden && now < exitHoldUntilMs)
        handler.post {
            visual.visibility = if (visible) View.VISIBLE else View.GONE
            touchView?.visibility =
                if (desired && touchWanted) View.VISIBLE else View.GONE
        }
    }

    /** Composition reports pill geometry; touch window follows (change-checked). */
    fun updateTouchGeometry(centreXD: Float, topDp: Float, widthDp: Float, heightDp: Float) {
        pillCentreXD = centreXD
        pillTopDp = topDp
        pillWidthDp = widthDp
        pillHeightDp = heightDp
        applyTouchRect(force = false)
    }

    private fun applyTouchRect(force: Boolean) {
        val touch = touchView ?: return
        val wm = windowManager ?: return
        val type = windowTypeUsed ?: return
        val params = touchParams(type)
        val rect = intArrayOf(params.x, params.y, params.width, params.height)
        if (!force && rect.contentEquals(lastTouchRect)) return
        lastTouchRect = rect
        handler.post {
            try {
                if (touch.parent != null) wm.updateViewLayout(touch, params)
            } catch (e: Exception) {
                Log.e(TAG, "touch updateViewLayout failed", e)
            }
        }
    }

    fun setTouchEnabled(enabled: Boolean) {
        if (touchWanted == enabled) return
        touchWanted = enabled
        updateVisibility()
    }

    /**
     * Expanded/collapsed visual-window state. Coalesced: at most one
     * pending runnable, quantised dim/blur, skipped when unchanged.
     */
    fun updateVisualWindow(expandedIn: Boolean, progress: Float, replying: Boolean) {
        val visual = visualView ?: return
        val wm = windowManager ?: return
        val context = appContext ?: return
        // P0 failsafe (owner: whole-screen touch died after stopping a
        // screen recording): the MATCH_PARENT visual window may be
        // touchable ONLY while state is truly expanded/sheet/replying.
        // A stuck morph progress must never keep it touchable.
        val st = IslandState.state.value
        val expanded = expandedIn &&
            (st.expanded || st.sheet != null || st.replyCardId != null)
        val q = MorphMath.quantiseProgress(progress)
        val flags = if (expanded) {
            WindowSpec.visualExpandedFlags(q, Build.VERSION.SDK_INT, replying)
        } else {
            WindowSpec.VISUAL_COLLAPSED_FLAGS
        }
        val dim = if (expanded) 0.18f * q else 0f
        val blur = if (expanded && Build.VERSION.SDK_INT >= 31) {
            (context.resources.displayMetrics.density * 16 * q).toInt()
        } else 0
        if (flags == lastVisualFlags && dim == lastVisualDim && blur == lastVisualBlur) return
        lastVisualFlags = flags; lastVisualDim = dim; lastVisualBlur = blur
        pendingVisualUpdate?.let { handler.removeCallbacks(it) }
        val update = Runnable {
            val params = visual.layoutParams as? WindowManager.LayoutParams ?: return@Runnable
            params.flags = flags
            params.dimAmount = dim
            if (Build.VERSION.SDK_INT >= 31) params.blurBehindRadius = blur
            try {
                if (visual.parent != null) wm.updateViewLayout(visual, params)
            } catch (e: Exception) {
                DiagLog.log(
                    DiagLog.WINDOW,
                    "visual updateViewLayout failed ${e.javaClass.simpleName}; re-attaching"
                )
                detachInternal()
                appContext?.let { attach(it, forceRecreate = true) }
            }
        }
        pendingVisualUpdate = update
        handler.post(update)
    }

    internal fun pillWidthPx(): Float {
        val density = appContext?.resources?.displayMetrics?.density ?: 2f
        return pillWidthDp * density
    }

    internal fun pillBoundsInTouchWindow(): FloatArray {
        // left, top, right, bottom (px) of the pill inside the touch window
        val density = appContext?.resources?.displayMetrics?.density ?: 2f
        val marginPx = IslandGeometry.TOUCH_MARGIN_DP * density
        return floatArrayOf(
            marginPx, 4f * density,
            marginPx + pillWidthDp * density, (4f + pillHeightDp) * density
        )
    }
}

/** Plain-View pill touch rect feeding the unified gesture machine. */
private class PillTouchView(context: Context) : View(context) {
    private val handler = Handler(Looper.getMainLooper())
    private var lastX = 0f
    private var lastY = 0f
    private var springAnimator: ValueAnimator? = null

    private val reducer = PillGestureReducer(
        pillWidthPx = { OverlayController.pillWidthPx() },
        touchSlopPx = android.view.ViewConfiguration.get(context).scaledTouchSlop.toFloat(),
        tapMovePx = 12f * resources.displayMetrics.density
    )

    private val longPressRunnable = Runnable {
        dispatch(reducer.onLongPressTimeout(lastX, lastY))
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val b = OverlayController.pillBoundsInTouchWindow()
                val pad = 6f * resources.displayMetrics.density
                if (event.x < b[0] - pad || event.x > b[2] + pad ||
                    event.y < b[1] - pad || event.y > b[3] + pad
                ) {
                    return false // outside the pill: not our gesture
                }
                springAnimator?.cancel()
                lastX = event.x; lastY = event.y
                reducer.onDown(event.x, event.y, event.eventTime)
                handler.removeCallbacks(longPressRunnable)
                handler.postDelayed(longPressRunnable, 400)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                lastX = event.x; lastY = event.y
                dispatch(reducer.onMove(event.x, event.y))
                return true
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPressRunnable)
                val s = IslandState.state.value
                dispatch(
                    reducer.onUp(
                        event.x, event.y, event.eventTime,
                        cardCount = s.cards.size,
                        capsuleShowing = s.capsule != null
                    )
                )
                return true
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_OUTSIDE -> {
                handler.removeCallbacks(longPressRunnable)
                dispatch(reducer.onCancel())
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun dispatch(effect: GestureEffect) {
        when (effect) {
            is GestureEffect.None -> {}
            is GestureEffect.DragOffset ->
                OverlayController.dragOffsetPx.floatValue = effect.offsetPx
            is GestureEffect.Tap -> onPillTap(context)
            is GestureEffect.LongPress -> onPillLongPress(context)
            is GestureEffect.Swap -> {
                // Shrink-into-cutout sequence (study §5) runs in
                // composition off the identity change; direction
                // feeds the 6dp centre shift. Drag offset returns
                // under the shrinking shell.
                OverlayController.pendingSwapDirection = effect.direction
                IslandState.swapCurrent(effect.direction)
                Actions.haptic(context)
                springBack()
            }
            is GestureEffect.SpringBack -> {
                springBack()
                if (effect.tapAfter) onPillTap(context)
            }
        }
    }

    private fun springBack() {
        val from = OverlayController.dragOffsetPx.floatValue
        if (from == 0f) return
        springAnimator?.cancel()
        // Critically-damped spring (damping 1.0, stiffness 400,
        // study §1/§5): analytic position, never overshoots centre.
        val startMs = android.os.SystemClock.uptimeMillis()
        springAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                val elapsed = android.os.SystemClock.uptimeMillis() - startMs
                OverlayController.dragOffsetPx.floatValue =
                    PillTransitionLogic.springBackOffset(from, elapsed)
            }
            start()
        }
    }
}

/** Retained pill identity for shrink/grow sequences: what is on
 *  screen may lag state by one sequence (swap/supersede/exit). */
private data class PillSnapshot(
    val id: String,
    val card: CardData?,
    val capsule: CapsuleData?
)

@Composable
private fun IslandRoot() {
    val state by IslandState.state.collectAsState()
    val context = LocalContext.current
    val density = LocalDensity.current
    val view = LocalView.current

    val expandedTarget = state.expanded && (state.cards.isNotEmpty() || state.sheet != null)
    val progress = remember { Animatable(0f) }
    var expanding by remember { androidx.compose.runtime.mutableStateOf(false) }

    LaunchedEffect(expandedTarget) {
        expanding = expandedTarget
        // Study §3: expand 300ms shell+content settle (shell full
        // ~200ms), collapse 220ms visibly faster, FastOutSlowIn,
        // zero overshoot.
        if (expandedTarget) {
            progress.animateTo(
                1f,
                spring(
                    dampingRatio = 0.88f, stiffness = 300f,
                    visibilityThreshold = 0.001f
                )
            )
        } else if (progress.value > 0f) {
            progress.animateTo(
                0f,
                spring(
                    dampingRatio = 0.92f, stiffness = 420f,
                    visibilityThreshold = 0.001f
                )
            )
        }
    }

    val s = progress.value
    val metrics = context.resources.displayMetrics
    val screenWidthDp = metrics.widthPixels / metrics.density
    val screenHeightDp = metrics.heightPixels / metrics.density
    val orientation = context.resources.configuration.orientation
    val profile = OrientationGate.profile(
        landscape = orientation == Configuration.ORIENTATION_LANDSCAPE,
        smallestWidthDp =
            context.resources.configuration.smallestScreenWidthDp
    )
    val calib = remember(state.calibrationTick, profile) { Prefs.calibration(profile) }
    val effectiveCalib = if (calib.enabled) calib else Prefs.Calibration()

    // Cutout geometry: real rects via insets listener (FIX426-
    // NOTCH §3.1) — no stale-null remember.
    var cutout by remember(profile) {
        mutableStateOf(cutoutInfo(view, context))
    }
    DisposableEffect(view, profile) {
        view.setOnApplyWindowInsetsListener { _, insets ->
            val fresh = cutoutInfo(view, context)
            if (fresh != cutout) {
                cutout = fresh
                DiagLog.log(
                    DiagLog.WINDOW,
                    "cutout src=${fresh.source} rects=" +
                        fresh.rectsDp.joinToString(",") { r ->
                            "[${r.left.toInt()},${r.top.toInt()}," +
                                "${r.right.toInt()},${r.bottom.toInt()}]dp"
                        }
                )
            }
            insets
        }
        view.requestApplyInsets()
        onDispose { view.setOnApplyWindowInsetsListener(null) }
    }
    val statusBarDp = maxOf(statusBarHeightDp(context), cutout.safeInsetTopDp)

    val current = state.currentCard
    val capsule = state.capsule
    val idle = state.cards.isEmpty() && capsule == null && state.sheet == null

    // Uniform 136dp for every pill/capsule (owner rule v4.2.2);
    // width spring now only glides calibration changes.
    val targetPillWidth = IslandGeometry.pillWidthDp(
        calibWidth = effectiveCalib.width,
        screenWidthDp = screenWidthDp
    )
    // Pill width glides on card/capsule change instead of jumping
    val pillWidthDp by animateFloatAsState(
        targetValue = targetPillWidth,
        // No overshoot (damping 1.0): 0.86 spring was the jiggle.
        animationSpec = spring(dampingRatio = 1.0f, stiffness = 380f, visibilityThreshold = 0.01f),
        label = "pillWidth"
    )
    val pillHeightDp = IslandGeometry.pillHeightDp(effectiveCalib.height)
    // Pill lifecycle (study §2/§5): grow-in 300ms from the 28dp
    // cutout dot, content from 55%; disappear shrinks 200ms (never
    // instant); swipe-swap shrink -> bare hold -> grow ~580ms;
    // supersede/takeover mini shrink-grow 160/220ms. The retained
    // snapshot is what is on screen; state may already want the
    // next pill. Expanded syncs instantly (morph owns motion).
    val liveSnapshot = when {
        capsule != null -> PillSnapshot(
            "capsule:${capsule.event.name}:${capsule.postedAtElapsed}",
            null, capsule
        )
        current != null -> PillSnapshot(current.id, current, null)
        else -> null
    }
    var displayed by remember { mutableStateOf<PillSnapshot?>(null) }
    val widthProgress = remember { Animatable(0f) }
    val pillContentFactor = remember { Animatable(0f) }
    val centreShiftDp = remember { Animatable(0f) }
    val liveId = liveSnapshot?.id
    var collapsedByMaster by remember { mutableStateOf(false) }
    LaunchedEffect(
        liveId, expandedTarget, state.masterEnabled, state.gateHidden
    ) {
        if (state.gateHidden) {
            // Screen off / lock / panel: hide now, no animation.
            displayed = null
            widthProgress.snapTo(0f)
            pillContentFactor.snapTo(0f)
            centreShiftDp.snapTo(0f)
            return@LaunchedEffect
        }
        if (!state.masterEnabled) {
            if (displayed != null) {
                // Master off (§11): collapse 220ms if expanded,
                // then pill shrink 200ms, then clear.
                if (progress.value > 0.02f) {
                    collapsedByMaster = true
                    expanding = false
                    progress.animateTo(
                        0f, tween(AnimTokens.T_COLLAPSE_MS, easing = FastOutSlowIn)
                    )
                }
                kotlinx.coroutines.coroutineScope {
                    launch {
                        pillContentFactor.animateTo(
                            0f, tween(80, easing = FastOutSlowIn)
                        )
                    }
                    widthProgress.animateTo(
                        0f,
                        tween(AnimTokens.T_PILL_OUT_MS, easing = FastOutSlowIn)
                    )
                }
                displayed = null
                centreShiftDp.snapTo(0f)
            }
            return@LaunchedEffect
        }
        // Morph in flight (collapse-then-remove): let the shell land
        // as a pill first, then run the takeover sequence.
        if (!expandedTarget && progress.value > 0.02f &&
            displayed != null && liveId != displayed?.id
        ) {
            kotlinx.coroutines.delay(260)
        }
        val swipeDir = OverlayController.pendingSwapDirection
        OverlayController.pendingSwapDirection = 0
        val capsuleLeaving = capsule != null &&
            state.capsulePhase == CapsulePhase.DISAPPEARING &&
            displayed == null
        val plan = if (capsuleLeaving) {
            PillTransitionLogic.Plan(PillTransitionLogic.Kind.NONE)
        } else {
            PillTransitionLogic.plan(
                displayed?.id, liveId, expandedTarget, swipeDir
            )
        }
        when (plan.kind) {
            PillTransitionLogic.Kind.NONE -> {
                // Resting invariant (FIX424-PILL-SIZE §5.4): heal
                // any stuck sub-token width/content/shift.
                if (PillRestingLogic.healNeeded(
                        plan.kind, widthProgress.value,
                        pillContentFactor.value, centreShiftDp.value,
                        expandedTarget, displayed != null
                    ) && state.capsulePhase != CapsulePhase.DISAPPEARING
                ) {
                    kotlinx.coroutines.coroutineScope {
                        launch {
                            pillContentFactor.animateTo(
                                1f, tween(120, easing = FastOutSlowIn)
                            )
                        }
                        launch {
                            centreShiftDp.animateTo(
                                0f, tween(160, easing = FastOutSlowIn)
                            )
                        }
                        widthProgress.animateTo(
                            1f, tween(160, easing = FastOutSlowIn)
                        )
                    }
                }
            }
            PillTransitionLogic.Kind.CAPSULE_CROSSFADE -> {
                // Latest wins in place (FIX424-QUICK-ALERT §2.3):
                // shell stays token width, content crossfades via
                // AnimatedContent; revive from DISAPPEARING shrink.
                displayed = liveSnapshot
                kotlinx.coroutines.coroutineScope {
                    launch {
                        pillContentFactor.animateTo(
                            1f, tween(120, easing = FastOutSlowIn)
                        )
                    }
                    widthProgress.animateTo(
                        1f, tween(160, easing = FastOutSlowIn)
                    )
                }
                centreShiftDp.snapTo(0f)
            }
            PillTransitionLogic.Kind.SYNC_EXPANDED -> {
                val hadPill = displayed != null
                displayed = liveSnapshot
                if (hadPill) {
                    widthProgress.snapTo(1f)
                    pillContentFactor.snapTo(1f)
                    centreShiftDp.snapTo(0f)
                } else {
                    // Sheet/notification opening straight to a card
                    // from idle: shell grows from cutout width (§11).
                    // Gate return while already expanded lands full.
                    widthProgress.snapTo(s.coerceIn(0f, 1f))
                    pillContentFactor.snapTo(1f)
                }
                if (collapsedByMaster) {
                    collapsedByMaster = false
                    expanding = true
                    progress.animateTo(
                        1f, tween(AnimTokens.T_EXPAND_MS, easing = FastOutSlowIn)
                    )
                }
            }
            PillTransitionLogic.Kind.GROW_IN -> {
                displayed = liveSnapshot
                widthProgress.snapTo(0f)
                pillContentFactor.snapTo(0f)
                centreShiftDp.snapTo(0f)
                kotlinx.coroutines.coroutineScope {
                    launch {
                        kotlinx.coroutines.delay(
                            plan.contentInDelayMs.toLong()
                        )
                        pillContentFactor.animateTo(
                            1f, tween(plan.contentInMs, easing = FastOutSlowIn)
                        )
                    }
                    widthProgress.animateTo(
                        1f, tween(plan.growMs, easing = LinearOutSlowIn)
                    )
                }
            }
            PillTransitionLogic.Kind.SHRINK_EXIT -> {
                val exiting = displayed
                // Download/upload complete: hold check + 100% pill
                // 1200ms, then shrink away (§9).
                if (exiting?.card?.type == CardType.PROGRESS &&
                    ProgressAnimLogic.isComplete(exiting.card.percent)
                ) {
                    kotlinx.coroutines.delay(1200)
                }
                kotlinx.coroutines.coroutineScope {
                    launch {
                        pillContentFactor.animateTo(
                            0f, tween(plan.contentOutMs, easing = FastOutSlowIn)
                        )
                    }
                    widthProgress.animateTo(
                        0f, tween(plan.shrinkMs, easing = FastOutSlowIn)
                    )
                }
                displayed = null
                centreShiftDp.snapTo(0f)
            }
            PillTransitionLogic.Kind.SWAP,
            PillTransitionLogic.Kind.SUPERSEDE -> {
                pillContentFactor.animateTo(
                    0f, tween(plan.contentOutMs, easing = FastOutSlowIn)
                )
                kotlinx.coroutines.coroutineScope {
                    launch {
                        centreShiftDp.animateTo(
                            plan.centreShiftDp,
                            tween(plan.shrinkMs, easing = FastOutSlowIn)
                        )
                    }
                    widthProgress.animateTo(
                        0f, tween(plan.shrinkMs, easing = FastOutSlowIn)
                    )
                }
                if (plan.holdMs > 0) {
                    kotlinx.coroutines.delay(plan.holdMs.toLong())
                }
                displayed = liveSnapshot
                kotlinx.coroutines.coroutineScope {
                    launch {
                        kotlinx.coroutines.delay(
                            plan.contentInDelayMs.toLong()
                        )
                        pillContentFactor.animateTo(
                            1f, tween(plan.contentInMs, easing = FastOutSlowIn)
                        )
                    }
                    launch {
                        centreShiftDp.animateTo(
                            0f, tween(plan.growMs, easing = LinearOutSlowIn)
                        )
                    }
                    widthProgress.animateTo(
                        1f, tween(plan.growMs, easing = LinearOutSlowIn)
                    )
                }
            }
        }
    }
    // Capsule shell shrink lives in the last 200ms of the exit
    // window (530ms undraw / 800ms app-update); content fades
    // over the last 150ms of the undraw (measured study).
    LaunchedEffect(state.capsulePhase) {
        if (state.capsulePhase == CapsulePhase.DISAPPEARING &&
            displayed?.capsule != null && !expandedTarget
        ) {
            val leaving = displayed
            kotlinx.coroutines.delay(
                CapsulePreemptLogic.disappearMs(
                    leaving?.capsule?.event?.name ?: ""
                ) - AnimTokens.T_PILL_OUT_MS
            )
            // Replaced during DISAPPEARING: never shrink the new
            // alert (FIX424-QUICK-ALERT §2.3).
            if (!PillRestingLogic.capsuleExitMayShrink(
                    displayed?.id, leaving?.id
                ) || state.capsulePhase != CapsulePhase.DISAPPEARING
            ) {
                return@LaunchedEffect
            }
            widthProgress.animateTo(
                0f,
                tween(AnimTokens.T_PILL_OUT_MS, easing = FastOutSlowIn)
            )
            if (displayed?.id == leaving?.id) displayed = null
        }
    }
    // Sheet-from-idle morph landed: pill is full width from here.
    LaunchedEffect(s > 0.99f) {
        if (s > 0.99f && displayed != null) widthProgress.snapTo(1f)
    }
    // Collapse landed on the same pill: full width + content, no
    // leftover shrink state. Guarded by was-morphing so grow-in
    // (s == 0 throughout) is never snapped.
    var wasMorphing by remember { mutableStateOf(false) }
    LaunchedEffect(s) {
        if (s > 0.5f) wasMorphing = true
        if (wasMorphing && s < 0.01f && !expandedTarget &&
            displayed != null && displayed?.id == liveId &&
            state.masterEnabled
        ) {
            wasMorphing = false
            widthProgress.snapTo(1f)
            pillContentFactor.snapTo(1f)
        }
    }
    val shown = when {
        displayed == null -> null
        liveSnapshot != null && displayed?.id == liveId -> liveSnapshot
        else -> displayed
    }
    val shownCard = shown?.card
    val shownCapsule = shown?.capsule
    // Incoming-call breathing: width +4dp sine 1600ms, ringing only
    // (§11 sole loop-on-pill exception; stops on answer/decline
    // because the answer action leaves the card).
    val ringing = shownCard?.extra?.get("call") == "true" &&
        shownCard.actions.any {
            ActionMatch.classify(it.label, it.semanticAction) ==
                ActionMatch.Kind.ANSWER
        } && !expandedTarget
    // v4.2.26: infinite transition exists ONLY while ringing.
    // Before, it ran forever and breathPhase was read in
    // composition, recomposing IslandRoot every frame always.
    val breathPhase = if (ringing) {
        val breathTransition =
            androidx.compose.animation.core.rememberInfiniteTransition(
                label = "callBreath"
            )
        val phase by breathTransition.animateFloat(
            initialValue = 0f, targetValue = (2 * Math.PI).toFloat(),
            animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                animation = tween(
                    1600,
                    easing = androidx.compose.animation.core.LinearEasing
                ),
                repeatMode = androidx.compose.animation.core.RepeatMode.Restart
            ),
            label = "breathPhase"
        )
        phase
    } else 0f
    // Ringing emphasis is outline alpha only — pill width never
    // breathes (FIX424-PILL-SIZE §5.1, uniform token).
    val ringingAlpha = if (ringing) {
        0.65f + 0.35f * (0.5f + 0.5f * kotlin.math.sin(breathPhase))
    } else 1f
    val grownPillWidthDp = PillTransitionLogic.pillWidthDp(
        widthProgress.value, pillWidthDp
    )
    // Capsule measured motion: arrival bounce (width +9.5% peak
    // ~350ms, settle 550ms, height +3%), 700ms clockwise arc,
    // 530ms counter-clockwise undraw. Clocks key on the capsule
    // identity, so capsule->capsule restarts arc + bounce.
    val capsuleIdentity = if (shownCapsule != null) shown?.id else null
    var capsuleElapsedMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(capsuleIdentity) {
        capsuleElapsedMs = 0L
        if (capsuleIdentity != null) {
            // Arc (700ms) is the longest overlay-clock consumer;
            // stop ticking once it and the bounce have landed.
            val start = withFrameMillis { it }
            while (capsuleElapsedMs < 800L) {
                withFrameMillis { capsuleElapsedMs = it - start }
            }
        }
    }
    var capsuleExitElapsedMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(state.capsulePhase, capsuleIdentity) {
        capsuleExitElapsedMs = 0L
        if (state.capsulePhase == CapsulePhase.DISAPPEARING &&
            capsuleIdentity != null
        ) {
            val start = withFrameMillis { it }
            while (capsuleExitElapsedMs < 1_000L) {
                withFrameMillis { capsuleExitElapsedMs = it - start }
            }
        }
    }
    val capsuleBounce = shownCapsule != null && !expandedTarget
    val capsuleWidthDp = when {
        !capsuleBounce -> grownPillWidthDp
        shownCapsule?.event == CapsuleEvent.APP_UPDATED &&
            capsuleElapsedMs <
            CapsulePolishLogic.UPDATE_APPEAR_MS ->
            // Dot -> half shell -> bounce (celebration appear).
            CapsulePolishLogic.updateShellWidthDp(
                capsuleElapsedMs, pillWidthDp,
                AnimTokens.PILL_MIN_WIDTH_DP
            ) * CapsulePolishLogic.widthScale(capsuleElapsedMs)
        else -> grownPillWidthDp *
            CapsulePolishLogic.widthScale(capsuleElapsedMs)
    }
    val capsuleHeightDp = if (capsuleBounce) {
        pillHeightDp *
            CapsulePolishLogic.heightScale(capsuleElapsedMs)
    } else pillHeightDp
    val pillTopDp = IslandGeometry.pillTopDp(
        cutout.centreYD, pillHeightDp, effectiveCalib.vertical, statusBarDp
    )
    val baseCentreX = IslandGeometry.pillCentreXD(
        effectiveCalib.alignment, screenWidthDp, pillWidthDp,
        cutout.centreXD, 0f
    )
    val cutoutRects = when {
        cutout.rectsDp.isNotEmpty() -> cutout.rectsDp
        cutout.source == CutoutSource.NONE_CONFIRMED -> emptyList()
        else -> listOf(
            PillCutoutLogic.syntheticRect(
                screenWidthDp, cutout.safeInsetTopDp
            )
        )
    }
    val pillLayout = PillCutoutLogic.layout(
        pillWidthDp = pillWidthDp,
        pillHeightDp = pillHeightDp,
        pillLeftScreenDp = baseCentreX - pillWidthDp / 2f,
        pillTopScreenDp = pillTopDp,
        cutoutsScreenDp = cutoutRects,
        requestedShiftDp = effectiveCalib.horizontal
    )
    LaunchedEffect(pillLayout.clamped, effectiveCalib.horizontal) {
        if (pillLayout.clamped) {
            DiagLog.log(
                DiagLog.WINDOW,
                "calibClamp req=${effectiveCalib.horizontal} " +
                    "eff=${pillLayout.effectiveShiftDp}"
            )
        }
    }
    val clampWidthDp = maxOf(pillWidthDp, capsuleWidthDp)
    val centreX = (baseCentreX + pillLayout.effectiveShiftDp)
        .coerceIn(
            clampWidthDp / 2f + 4f,
            screenWidthDp - clampWidthDp / 2f - 4f
        )

    val expandedWidthDp = IslandGeometry.expandedWidthDp(screenWidthDp)
    val expandedTopDp = IslandGeometry.expandedTopDp(
        effectiveCalib.expandedBelowStatus, statusBarDp, cutout.bottomDp,
        effectiveCalib.vertical, pillTopDp
    )
    val ordered = state.orderedCards
    // Mid-stack add/remove (study §4): a card removed by the system
    // while expanded exits 200ms instead of popping; swipe-dismissed
    // cards already played their exit and are never retained.
    var exitingCards by remember {
        mutableStateOf<List<Triple<CardData, Int, Boolean>>>(emptyList())
    }
    var prevOrdered by remember { mutableStateOf<List<CardData>>(emptyList()) }
    var prevCondensed by remember { mutableStateOf<List<Boolean>>(emptyList()) }
    val knownIds = remember { mutableSetOf<String>() }
    val prevIndexMap = remember { mutableMapOf<String, Int>() }
    // Live charging W/V poll only while expanded + charging visible.
    val hasChargingCard = ordered.any { it.type == CardType.CHARGING }
    LaunchedEffect(expandedTarget) {
        if (expandedTarget && ordered.any {
                it.type == CardType.SCREEN_RECORDING && !it.isPreview
            }
        ) {
            RecordingControlHub.refresh()
        }
    }
    LaunchedEffect(expandedTarget, hasChargingCard) {
        BatterySource.setStatsVisible(
            expandedTarget && hasChargingCard,
            if (expandedTarget) "expand" else "collapse"
        )
    }
    // Stack order (2026-12-14): shown/tapped activity full on top,
    // others below full height; condensed only beyond 3 cards or over
    // the height cap (bottom-up). Charging is never demoted just for
    // not being newest.
    val condensedFlags = StackLayout.condensedFlags(
        fullHeightsDp = ordered.map { cardHeightDp(it, condensed = false) },
        condensedHeightsDp = ordered.map { cardHeightDp(it, condensed = true) },
        capDp = screenHeightDp * StackScrollLogic.CAP_FRACTION,
        gapDp = IslandGeometry.STACK_GAP_DP
    )
    LaunchedEffect(ordered.map { it.id }, expandedTarget) {
        val prev = prevOrdered
        if (!expandedTarget) {
            exitingCards = emptyList()
        } else if (progress.value > 0.9f && prev.isNotEmpty()) {
            val nowIds = ordered.map { it.id }.toSet()
            val dismissedRecent =
                System.currentTimeMillis() - IslandState.lastDismissedAtMs < 1500L
            val removed = prev.withIndex().filter { (_, card) ->
                card.id !in nowIds &&
                    !(dismissedRecent && card.id == IslandState.lastDismissedId) &&
                    exitingCards.none { it.first.id == card.id }
            }.map { (index, card) ->
                Triple(
                    card, index,
                    prevCondensed.getOrElse(index) { false }
                )
            }
            if (removed.isNotEmpty()) exitingCards = exitingCards + removed
        }
        prevOrdered = ordered
        prevCondensed = condensedFlags
        knownIds.clear()
        knownIds.addAll(ordered.map { it.id })
    }
    // Display list: live cards with exiting ghosts at their old slot.
    val displayCards: List<Triple<CardData, Boolean, Boolean>> = run {
        val live = ordered.mapIndexed { index, card ->
            Triple(card, condensedFlags.getOrElse(index) { false }, false)
        }.toMutableList()
        exitingCards.sortedBy { it.second }.forEach { (card, index, cond) ->
            if (live.none { it.first.id == card.id }) {
                live.add(
                    index.coerceIn(0, live.size),
                    Triple(card, cond, true)
                )
            }
        }
        live
    }
    // Content height includes exiting ghosts + bottom pad so the
    // last card can scroll fully into view (FIX424-STACK-SCROLL).
    val contentHeightDp = if (displayCards.isEmpty()) 155f else {
        displayCards.sumOf { (card, condensed, _) ->
            cardHeightDp(card, condensed)
        }.toFloat() +
            IslandGeometry.STACK_GAP_DP * (displayCards.size - 1) +
            StackScrollLogic.CONTENT_BOTTOM_PAD_DP
    }
    val targetExpandedHeight = StackScrollLogic.viewportDp(
        contentHeightDp, screenHeightDp, expandedTopDp
    )
    val stackScrollable = StackScrollLogic.scrollable(
        contentHeightDp, targetExpandedHeight
    )
    // Hoisted scroll state: survives collapse/contentAlpha so the
    // offset is retained/clamped, fresh expand returns to top.
    val stackScrollState = rememberScrollState()
    val stackScope = rememberCoroutineScope()
    var wasExpandedForScroll by remember { mutableStateOf(false) }
    LaunchedEffect(expandedTarget) {
        if (expandedTarget && !wasExpandedForScroll) {
            stackScrollState.scrollTo(0)
            DiagLog.log(
                DiagLog.STATE,
                "stackScroll expand cards=${ordered.size} " +
                    "contentDp=${contentHeightDp.toInt()} " +
                    "viewportDp=${targetExpandedHeight.toInt()} " +
                    "maxScroll=${stackScrollState.maxValue}"
            )
        }
        wasExpandedForScroll = expandedTarget
    }
    LaunchedEffect(stackScrollState.isScrollInProgress) {
        if (!stackScrollState.isScrollInProgress &&
            stackScrollState.maxValue > 0
        ) {
            DiagLog.log(
                DiagLog.STATE,
                "stackScroll end value=${stackScrollState.value} " +
                    "max=${stackScrollState.maxValue}"
            )
        }
    }
    // Reveal timeout: 4s untouched closes (touch tick resets).
    LaunchedEffect(state.revealedCardKey, state.revealTouchTick) {
        if (state.revealedCardKey != null) {
            kotlinx.coroutines.delay(LiveRevealLogic.TIMEOUT_MS)
            IslandState.setRevealed(null)
            DiagLog.log(DiagLog.STATE, "liveReveal close reason=timeout")
        }
    }
    LaunchedEffect(state.currentCardId, expandedTarget) {
        if (!expandedTarget) IslandState.setRevealed(null)
    }
    // Stack height animates when cards arrive/leave while expanded
    val expandedHeightDp by animateFloatAsState(
        targetValue = targetExpandedHeight,
        // Add rides 260ms; remove 240ms starting 40ms after the
        // exit begins (§4). Reorder glides on the same tween.
        animationSpec = spring(
            dampingRatio = 0.90f, stiffness = 340f,
            visibilityThreshold = 0.5f
        ),
        label = "stackHeight"
    )

    // Burn-in drift, tweened 650ms (REA B5) instead of stepping
    var burnTick by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Prefs.burnInEnabled) {
        while (Prefs.burnInEnabled) {
            kotlinx.coroutines.delay(60_000)
            burnTick += 1f
        }
    }
    val burnTarget = if (Prefs.burnInEnabled) {
        val level = when (Prefs.burnInLevel) {
            "Subtle" -> 1f; "Enhanced" -> 3f; else -> 2f
        }
        (kotlin.math.sin(burnTick * 1.7f) * level).toFloat()
    } else 0f
    val burnOffsetDp by animateFloatAsState(
        targetValue = burnTarget,
        animationSpec = tween(650, easing = LinearOutSlowIn),
        label = "burnIn"
    )

    val t = MorphMath.geometryT(s)
    val widthDp = MorphMath.lerp(capsuleWidthDp, expandedWidthDp, t)
    val heightDp = MorphMath.lerp(capsuleHeightDp, expandedHeightDp, t)
    val topDp = MorphMath.lerp(
        pillTopDp - (capsuleHeightDp - pillHeightDp) / 2f,
        expandedTopDp, t
    )
    val radiusDp = MorphMath.lerp(capsuleHeightDp / 2f, IslandGeometry.CARD_RADIUS_DP, t)
    val replying = state.replyCardId != null
    // Inline-reply glide (§11): card glides 300ms to above the
    // keyboard instead of teleporting via imePadding; IME height
    // changes re-target the same tween. Dismiss reverses via the
    // morph back to the pill position.
    val imeBottomDp = with(density) {
        WindowInsets.ime.getBottom(density).toDp().value
    }
    val replyTopDp = remember { Animatable(0f) }
    var replyGlideActive by remember { mutableStateOf(false) }
    LaunchedEffect(replying) {
        if (replying) {
            // Fresh entry starts at resting top; re-entry mid
            // dismiss-glide keeps the current position.
            if (!replyGlideActive) replyTopDp.snapTo(expandedTopDp)
            replyGlideActive = true
        } else if (replyGlideActive) {
            // Dismiss glide (reverse of the 300ms entry): glide
            // back to the resting expanded top over 260ms instead
            // of snapping. If the card is also collapsing, the
            // morph owns the motion — hand straight back to it.
            if (expandedTarget) {
                replyTopDp.animateTo(
                    expandedTopDp, tween(260, easing = FastOutSlowIn)
                )
            }
            replyGlideActive = false
        }
    }
    LaunchedEffect(replying, imeBottomDp, heightDp) {
        if (replying) {
            val target = (screenHeightDp - imeBottomDp - heightDp - 12f)
                .coerceAtLeast(expandedTopDp)
            replyTopDp.animateTo(target, tween(300, easing = FastOutSlowIn))
        }
    }
    val effectiveTopDp = if (replying || replyGlideActive) {
        replyTopDp.value
    } else topDp
    val effectiveLeftDp = if (replying || replyGlideActive) {
        (screenWidthDp - widthDp) / 2f
    } else {
        centreX - widthDp / 2f +
            (burnOffsetDp + centreShiftDp.value) *
            (1f - t.coerceIn(0f, 1f))
    }
    val leftDp = effectiveLeftDp
    LaunchedEffect(centreX, pillTopDp, pillWidthDp, pillHeightDp) {
        OverlayController.updateTouchGeometry(centreX, pillTopDp, pillWidthDp, pillHeightDp)
    }
    LaunchedEffect(expandedTarget, MorphMath.quantiseProgress(s), replying) {
        OverlayController.updateVisualWindow(
            expandedIn = expandedTarget,
            progress = s,
            replying = replying
        )
        OverlayController.setTouchEnabled(!(expandedTarget || s > 0.02f))
    }

    val shortcutsArmed = Prefs.singleTapEnabled || Prefs.longPressEnabled
    if (state.gateHidden) {
        Box(Modifier.size(1.dp))
        return
    }
    if (shown == null &&
        (!state.masterEnabled || idle ||
            (!state.hasActivity && !shortcutsArmed))
    ) {
        // Idle draws nothing; the touch window still catches
        // shortcuts. A retained exiting pill (shown != null)
        // keeps drawing until its shrink lands (§2).
        Box(Modifier.size(1.dp))
        return
    }

    val contentAlpha = MorphMath.contentAlpha(s, expanding)
    // Drag affordance: content dips to 0.55 at swap threshold (§5).
    val dragThresholdDp = maxOf(pillWidthDp * 0.22f, 14f)
    // Drag dip computed in layer phase (see pill graphicsLayer).
    val dragDip: () -> Float = {
        if (expandedTarget) 1f else {
            PillTransitionLogic.dragContentAlpha(
                with(density) {
                    OverlayController.dragOffsetPx.floatValue
                        .toDp().value
                },
                dragThresholdDp
            )
        }
    }
    val capsuleExitAlpha = if (
        shownCapsule != null &&
        state.capsulePhase == CapsulePhase.DISAPPEARING &&
        shownCapsule.event != CapsuleEvent.APP_UPDATED
    ) {
        CapsulePolishLogic.exitContentAlphaAt(capsuleExitElapsedMs)
    } else 1f
    val pillAlpha = MorphMath.pillAlpha(s) *
        pillContentFactor.value * capsuleExitAlpha *
        if (PillCutoutLogic.contentVisibleAtWidth(capsuleWidthDp)) {
            1f
        } else 0f
    val shellAlpha = (1f - contentAlpha).coerceIn(0f, 1f)
    // Shell surface = top card's colour (§3): media artwork mid-tone,
    // charging liquid deep band, sports navy, voice brown, else card
    // bg. Collapsed pill stays pure black; tint rides shellTintAlpha.
    val topCard = ordered.firstOrNull()
    val mediaMidTone = remember(
        topCard?.artBitmap, topCard?.isPlaying, topCard?.type
    ) {
        val art = topCard?.artBitmap
        if (topCard?.type != CardType.MEDIA || art == null) {
            Tokens.MediaLayer2
        } else {
            try {
                val small = android.graphics.Bitmap
                    .createScaledBitmap(art, 12, 12, true)
                val pixels = IntArray(12 * 12)
                small.getPixels(pixels, 0, 12, 0, 0, 12, 12)
                Color(
                    MediaArtLogic.bandColours(
                        pixels, playing = topCard.isPlaying
                    )[1]
                )
            } catch (e: Exception) {
                Tokens.MediaLayer2
            }
        }
    }
    val shellSurface = when (topCard?.type) {
        CardType.MEDIA -> mediaMidTone
        CardType.CHARGING -> Color(
            ChargingColours.bandPalette(topCard.percent).deep
        )
        CardType.SPORTS -> Tokens.CricketNavy
        CardType.VOICE -> Color(0xFF19110B)
        else -> Tokens.CardBg
    }
    val shellTintAlpha = MorphMath.shellTintAlpha(s) * shellAlpha

    Box(Modifier.fillMaxSize()) {
        // Outside-tap collapse layer (only reachable while expanded:
        // collapsed visual window is NOT_TOUCHABLE)
        if (expandedTarget) {
            // Tap-only collapse: a drag in the dim area neither
            // collapses nor scrolls (FIX424-STACK-SCROLL §2.4).
            // Reveal open: first tap closes the reveal only.
            Box(
                Modifier.fillMaxSize().pointerInput(state.revealedCardKey) {
                    detectTapGestures {
                        if (state.revealedCardKey != null) {
                            IslandState.setRevealed(null)
                            DiagLog.log(
                                DiagLog.STATE,
                                "liveReveal close reason=tapElsewhere"
                            )
                        } else if (state.sheet != null) {
                            IslandState.collapseSheet()
                        } else {
                            IslandState.setExpanded(false)
                        }
                    }
                }
            )
        }

        val dragScale = 1f - t.coerceIn(0f, 1f)
        val stackModifier = Modifier.offset {
            // Drag read in layout phase only: no recomposition
            // per pointer move (v4.2.22 shake fix).
            IntOffset(
                with(density) { leftDp.dp.roundToPx() } +
                    (OverlayController.dragOffsetPx.floatValue *
                        dragScale).toInt(),
                with(density) { effectiveTopDp.dp.roundToPx() }
            )
        }
        Box(
            stackModifier
                .size(widthDp.dp, heightDp.dp)
                .shadow(
                    if (Prefs.pureBlackIsland) 0.dp else
                        MorphMath.lerp(6f, 12f, t.coerceIn(0f, 1f)).dp,
                    RoundedCornerShape(radiusDp.dp)
                )
                .clip(RoundedCornerShape(radiusDp.dp))
            // No shell tap-consume (v4.2.2 P0 gesture stack): it sat
            // between the window and every card button. Outside-tap
            // collapse is the sibling layer; shell gaps are card
            // area, taps there reach cards/buttons directly.
        ) {
            // Morph shell: centred on the pill throughout, coloured like
            // the top card (Expressive collapse is a dark-green shrink),
            // fades out as card content fades in. No offset shell.
            if (shellAlpha > 0.01f) {
                // Opaque black base (collapsed pill pure black,
                // charging polish untouched), then the top card's
                // surface tint inside the growing shell before any
                // text (§3). Shell itself never alpha-fades as a
                // whole; content crossfades over it.
                Box(
                    Modifier.fillMaxSize()
                        .background(Color.Black.copy(alpha = shellAlpha))
                )
                if (shellTintAlpha > 0.01f) {
                    Box(
                        Modifier.fillMaxSize().background(
                            shellSurface.copy(alpha = shellTintAlpha)
                        )
                    )
                }
            }
            // Expanded stack content (final size, clipped by morphing shell)
            if (contentAlpha > 0.01f && displayCards.isNotEmpty()) {
                Column(
                    Modifier.size(expandedWidthDp.dp, expandedHeightDp.dp)
                        .alpha(contentAlpha)
                        .verticalScroll(
                            stackScrollState,
                            enabled = expandedTarget && s >= 0.99f &&
                                state.sheet == null &&
                                state.replyCardId == null &&
                                !CardDragState.dragging
                        )
                ) {
                    displayCards.forEachIndexed { index, (card, condensed, isExiting) ->
                        key(card.id) {
                            val isNewCard = card.id !in knownIds &&
                                expandedTarget && s > 0.9f && !isExiting
                            val prevIndex = prevIndexMap[card.id]
                            val indexChanged = prevIndex != null &&
                                prevIndex != index && expandedTarget &&
                                s > 0.9f && !isNewCard && !isExiting
                            val enter = remember(card.id) { Animatable(0f) }
                            LaunchedEffect(expandedTarget, card.id) {
                                when {
                                    isExiting -> enter.snapTo(1f)
                                    expandedTarget && index == 0 &&
                                        !isNewCard -> enter.snapTo(1f)
                                    expandedTarget -> {
                                        enter.snapTo(0f)
                                        kotlinx.coroutines.delay(
                                            if (isNewCard) {
                                                StackAnimLogic.addDelayMs(index)
                                            } else {
                                                StackAnimLogic.enterDelayMs(index)
                                            }
                                        )
                                        enter.animateTo(
                                            1f,
                                            spring(
                                                dampingRatio = 0.86f,
                                                stiffness = 320f,
                                                visibilityThreshold =
                                                    0.001f
                                            )
                                        )
                                    }
                                    else -> enter.snapTo(1f)
                                }
                            }
                            // Reorder/bring-to-top glide (§4 P2): new
                            // position is laid out instantly, offset
                            // compensates and glides 260ms; top card
                            // also crossfades via enter on index 0.
                            val reorderOffsetPx =
                                remember(card.id) { Animatable(0f) }
                            LaunchedEffect(index) {
                                if (indexChanged && prevIndex != null) {
                                    val stepDp = cardHeightDp(
                                        card, condensed
                                    ) + IslandGeometry.STACK_GAP_DP
                                    reorderOffsetPx.snapTo(
                                        with(density) {
                                            ((prevIndex - index) * stepDp)
                                                .dp.toPx()
                                        }
                                    )
                                    reorderOffsetPx.animateTo(
                                        0f,
                                        tween(260, easing = FastOutSlowIn)
                                    )
                                }
                                prevIndexMap[card.id] = index
                            }
                            // Condensed <-> full crossfade (§4 P2):
                            // alpha dip inside the height tween
                            // (duplicating the card would double
                            // slider-bounds registration).
                            val condensedAlpha =
                                remember(card.id) { Animatable(1f) }
                            var prevCondensedFlag by remember(card.id) {
                                mutableStateOf(condensed)
                            }
                            LaunchedEffect(condensed) {
                                if (prevCondensedFlag != condensed) {
                                    prevCondensedFlag = condensed
                                    condensedAlpha.snapTo(0.35f)
                                    condensedAlpha.animateTo(
                                        1f,
                                        tween(180, easing = FastOutSlowIn)
                                    )
                                }
                            }
                            // Mid-stack remove exit (§4 P1).
                            val exitFraction =
                                remember(card.id) { Animatable(1f) }
                            LaunchedEffect(isExiting, card.id) {
                                if (isExiting) {
                                    exitFraction.animateTo(
                                        0f,
                                        spring(
                                            dampingRatio = 0.92f,
                                            stiffness = 460f,
                                            visibilityThreshold = 0.001f
                                        )
                                    )
                                    exitingCards = exitingCards.filterNot {
                                        it.first.id == card.id
                                    }
                                }
                            }
                            val collapseA = StackAnimLogic.collapseAlpha(
                                s, index, displayCards.size
                            )
                            val cardAlpha = when {
                                isExiting -> exitFraction.value
                                expanding -> enter.value
                                index == 0 -> 1f
                                else -> collapseA
                            } * condensedAlpha.value
                            val riseDp = when {
                                isExiting -> StackAnimLogic
                                    .collapseRiseDp(exitFraction.value)
                                expanding -> (1f - enter.value) * 18f
                                index == 0 -> 0f
                                else -> StackAnimLogic
                                    .collapseRiseDp(collapseA)
                            }
                            val scaleY = when {
                                isExiting -> StackAnimLogic
                                    .collapseScaleY(exitFraction.value)
                                expanding -> 0.97f + 0.03f * enter.value
                                index == 0 -> 1f
                                else -> StackAnimLogic
                                    .collapseScaleY(collapseA)
                            }
                            val dismissMode = SwipeDismissLogic.dismissMode(
                                hasSbnKey = card.extra["sbnKey"] != null,
                                isPreview = card.isPreview,
                                typeKey = card.type.key,
                                isCall = card.extra["call"] == "true",
                                clearable = card.extra["clearable"] == "true",
                                sheetOpen = state.sheet != null,
                                replyingThisCard =
                                    state.replyCardId == card.id
                            )
                            SwipeDismissCard(
                                card = card,
                                index = index,
                                condensed = condensed,
                                cardAlpha = cardAlpha,
                                risePx = with(density) {
                                    riseDp.dp.toPx()
                                } + reorderOffsetPx.value,
                                scaleY = scaleY,
                                heightFraction = if (isExiting) {
                                    exitFraction.value
                                } else 1f,
                                cardWidthDp = expandedWidthDp,
                                dragEnabled = expandedTarget && s >= 0.99f &&
                                    state.sheet == null && !isExiting &&
                                    state.replyCardId != card.id,
                                mode = dismissMode,
                                gesture = CardGestureLogic.gestureFor(
                                    typeKey = card.type.key,
                                    hasSbnKey =
                                        card.extra["sbnKey"] != null,
                                    isPreview = card.isPreview,
                                    sheetOpen = state.sheet != null,
                                    replyingThisCard =
                                        state.replyCardId == card.id,
                                    isCall = card.extra["call"] == "true",
                                    clearable =
                                        card.extra["clearable"] == "true",
                                    isOngoing = card.isOngoing,
                                    isOn = card.isOn,
                                    terminalState =
                                        CardGestureLogic.isTerminalState(
                                            card.type.key, card.percent,
                                            card.extra["failed"] == "true",
                                            card.extra["saved"] == "true",
                                            card.extra["status"] ?: ""
                                        )
                                ),
                                isLastCard = ordered.size == 1,
                                onBringToTop = {
                                    IslandState.bringToTopId(card.id)
                                    stackScope.launch {
                                        stackScrollState.animateScrollTo(
                                            0,
                                            tween(
                                                260,
                                                easing = FastOutSlowIn
                                            )
                                        )
                                    }
                                }
                            )
                        }
                    }
                    Spacer(
                        Modifier.height(
                            StackScrollLogic.CONTENT_BOTTOM_PAD_DP.dp
                        )
                    )
                }
            }
            // Scroll indicator + bottom fade (never touchable).
            if (contentAlpha > 0.01f && stackScrollable &&
                expandedTarget
            ) {
                val indicator = StackScrollLogic.indicator(
                    contentHeightDp, targetExpandedHeight,
                    stackScrollState.value, stackScrollState.maxValue
                )
                val indicatorAlpha by animateFloatAsState(
                    targetValue = if (
                        stackScrollState.isScrollInProgress
                    ) 1f else 0.55f,
                    animationSpec = tween(300, easing = FastOutSlowIn),
                    label = "scrollIndicator"
                )
                if (indicator != null) {
                    Box(
                        Modifier.align(Alignment.TopEnd)
                            .padding(end = 5.dp)
                            .offset(y = indicator.thumbTopDp.dp)
                            .size(3.dp, indicator.thumbHeightDp.dp)
                            .clip(RoundedCornerShape(1.5.dp))
                            .background(
                                Color.White.copy(
                                    alpha = 0.35f * indicatorAlpha
                                )
                            )
                            .clearAndSetSemantics {}
                    )
                }
                val atBottom = stackScrollState.maxValue > 0 &&
                    stackScrollState.value >=
                    stackScrollState.maxValue - 2
                if (!atBottom) {
                    Box(
                        Modifier.align(Alignment.BottomCenter)
                            .fillMaxWidth().height(24.dp)
                            .background(
                                androidx.compose.ui.graphics.Brush
                                    .verticalGradient(
                                        listOf(
                                            Color.Transparent,
                                            Tokens.CardBg.copy(alpha = 0.55f)
                                        )
                                    )
                            )
                            .clearAndSetSemantics {}
                    )
                }
            }
            // Pill content layer, centred at pill size inside the
            // shell; shown snapshot lags state during sequences.
            if (shown != null && s < 0.3f) {
                // Capsule content composes from arrival (alpha
                // gates visibility) so its celebration/rotation
                // clock aligns with the shell arc + bounce.
                if (pillAlpha > 0.01f || shownCapsule != null) {
                    Box(
                        Modifier.align(Alignment.TopCenter)
                            .requiredSize(
                                capsuleWidthDp.dp, capsuleHeightDp.dp
                            )
                            .graphicsLayer {
                                alpha = pillAlpha * dragDip()
                            }
                    ) {
                        when {
                            shownCapsule != null -> AnimatedContent(
                                targetState = shownCapsule,
                                transitionSpec = {
                                    fadeIn(
                                        tween(160, easing = FastOutSlowIn)
                                    ) togetherWith fadeOut(
                                        tween(160, easing = FastOutSlowIn)
                                    )
                                },
                                // Identity key: capsule->capsule
                                // (even same event) restarts
                                // content, arc and bounce.
                                contentKey = {
                                    it.event.name + ":" +
                                        it.postedAtElapsed
                                },
                                label = "capsuleCrossfade"
                            ) { capsule ->
                                // Content crossfades while the
                                // shell bounces / arc redraws.
                                Box(Modifier.fillMaxSize()) {
                                    CapsuleContent(
                                        capsule,
                                        growProgress = widthProgress.value,
                                        layout = pillLayout
                                    )
                                }
                            }
                            shownCard != null -> PillContent(shownCard, pillLayout)
                            else -> Box(Modifier.fillMaxSize())
                        }
                    }
                }
                // Pill outline (REA addendum exact values):
                // - charging: stadium perimeter arc from top-centre
                //   clockwise, trim -> percent/100 over 550ms
                //   FastOutSlowIn, NO track on the remainder, stroke
                //   stack glow a50/5.5dp + a120/3.6dp + core 2.0dp,
                //   discrete band tint, 720ms Linear colour sweep on
                //   band change (old colour ahead of the front), plus
                //   3.2s energy-flow comet.
                // - notification: app-colour arc sweeping in.
                // - capsule: measured arc top-centre clockwise
                //   700ms (0/.38@200/.72@333/.90@467/1@700), exit
                //   counter-clockwise undraw 530ms, glow stack
                //   5.5dp@50 + 3.6dp@120 + 2.5dp core@100%;
                //   off outline #EBEBF5 at 100%.
                run {
                    val isChargingPill = shownCapsule == null &&
                        shownCard?.type == CardType.CHARGING
                    val isCallPill = shownCard?.extra?.get("call") == "true"
                    // Capsule arc fraction is clock-driven below;
                    // widget/flashlight
                    // icon-only pills get white 25% so they do not
                    // look empty (§11); call green (§11).
                    // One outline envelope (FIX424-PILL-SIZE §5.2):
                    // every pill full perimeter, charging percent.
                    val arcFraction = when {
                        shownCapsule != null ->
                            PillOutlineLogic.forCapsule(
                                shownCapsule.event.name
                            ).arcFraction
                        shownCard != null -> PillOutlineLogic.forType(
                            shownCard.type.key, shownCard.percent
                        ).arcFraction
                        else -> 0f
                    }
                    val bandTint = if (isChargingPill) {
                        Color(ChargingColours.pillTintArgb(shownCard!!.percent))
                    } else null
                    // Band-change colour sweep state.
                    var shownTint by remember { androidx.compose.runtime.mutableStateOf(bandTint) }
                    var sweepFrom by remember { androidx.compose.runtime.mutableStateOf<Color?>(null) }
                    val sweep = remember { Animatable(1f) }
                    LaunchedEffect(bandTint) {
                        if (bandTint != null && shownTint != null && bandTint != shownTint) {
                            sweepFrom = shownTint
                            sweep.snapTo(0f)
                            sweep.animateTo(
                                1f,
                                tween(720, easing = androidx.compose.animation.core.LinearEasing)
                            )
                            shownTint = bandTint
                            sweepFrom = null
                        } else if (bandTint != null) {
                            shownTint = bandTint
                        }
                    }
                    val arcColor = when {
                        shownCapsule != null -> {
                            val ev = shownCapsule.event
                            if (CapsuleVisualLogic.isOff(ev.name)) {
                                Color(
                                    CapsulePolishLogic
                                        .OFF_OUTLINE_ARGB
                                )
                            } else ev.color
                        }
                        isChargingPill -> bandTint!!
                        isCallPill ->
                            Color(0xFF34C759).copy(alpha = ringingAlpha)
                        shownCard?.type == CardType.GRAVL -> shownCard.accent
                        shownCard?.type == CardType.PROGRESS ->
                            Tokens.ProgressCyan
                        shownCard?.type == CardType.SCREEN_RECORDING ->
                            Tokens.RecordingRed
                        shownCard?.type == CardType.VOICE ->
                            Color(0xFFFD3D55)
                        shownCard?.type == CardType.NAVIGATION ->
                            Color(0xFF3B82F6)
                        shownCard?.type == CardType.CLOCK &&
                            shownCard.extra["kind"] == "timer" ->
                            Color(0xFF64B5F6)
                        shownCard != null ->
                            Color.White.copy(alpha = 0.25f)
                        else -> Color.Transparent
                    }
                    val tweenedArcColor by animateColorAsState(
                        targetValue = arcColor,
                        animationSpec = tween(240, easing = FastOutSlowIn),
                        label = "outlineColour"
                    )
                    val animatedArcColor = if (shownCapsule != null) {
                        arcColor
                    } else tweenedArcColor
                    // Capsule arc is clock-driven (measured
                    // keyframes; capsule->capsule restarts it).
                    // Charging arc snaps on appear, tweens 850ms
                    // only on percent change (§8); every other
                    // outline sweeps in clockwise 400ms on
                    // identity change (§10).
                    val arcAnim = remember { Animatable(0f) }
                    var arcIdentity by remember {
                        mutableStateOf<String?>(null)
                    }
                    var arcPrevFraction by remember {
                        mutableFloatStateOf(-1f)
                    }
                    LaunchedEffect(shown?.id, arcFraction, isChargingPill) {
                        val identity = shown?.id
                        when {
                            shownCapsule != null -> {
                                // Clock-driven below; keep the
                                // generic anim parked at full so a
                                // following status pill sweeps from
                                // a known state.
                                arcAnim.snapTo(1f)
                            }
                            isChargingPill && ProgressAnimLogic
                                .arcShouldTween(
                                    arcIdentity, identity,
                                    arcPrevFraction, arcFraction
                                ) -> arcAnim.animateTo(
                                    arcFraction,
                                    tween(
                                        ChargingArcLogic.SWEEP_MS,
                                        easing = FastOutSlowIn
                                    )
                                )
                            identity != arcIdentity -> {
                                if (isChargingPill) {
                                    // Sweep 0 -> fraction 550ms,
                                    // never snap (study).
                                    arcAnim.snapTo(0f)
                                    arcAnim.animateTo(
                                        arcFraction,
                                        tween(
                                            ChargingArcLogic.SWEEP_MS,
                                            easing = FastOutSlowIn
                                        )
                                    )
                                } else {
                                    arcAnim.snapTo(0f)
                                    arcAnim.animateTo(
                                        arcFraction,
                                        tween(
                                            AnimTokens.OUTLINE_SWEEP_MS,
                                            easing = FastOutSlowIn
                                        )
                                    )
                                }
                            }
                            arcFraction != arcPrevFraction ->
                                arcAnim.animateTo(
                                    arcFraction,
                                    tween(
                                        AnimTokens.OUTLINE_SWEEP_MS,
                                        easing = FastOutSlowIn
                                    )
                                )
                        }
                        arcIdentity = identity
                        arcPrevFraction = arcFraction
                    }
                    val animatedArc = if (shownCapsule != null) {
                        if (state.capsulePhase ==
                            CapsulePhase.DISAPPEARING
                        ) {
                            CapsulePolishLogic.exitArcFractionAt(
                                capsuleExitElapsedMs
                            )
                        } else {
                            CapsulePolishLogic.arcFractionAt(
                                capsuleElapsedMs
                            )
                        }
                    } else arcAnim.value
                    // Energy-flow phase: 3.2s Linear loop, charging
                    // only (v4.2.26: was an always-running infinite
                    // transition for every pill type).
                    val flowPhase = if (isChargingPill) {
                        val flowTransition = androidx.compose.animation.core
                            .rememberInfiniteTransition(label = "energyFlow")
                        val phase by flowTransition.animateFloat(
                            initialValue = 0f, targetValue = 1f,
                            animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                                animation = tween(
                                    3200,
                                    easing = androidx.compose.animation.core.LinearEasing
                                ),
                                repeatMode = androidx.compose.animation.core.RepeatMode.Restart
                            ),
                            label = "flowPhase"
                        )
                        phase
                    } else 0f
                    // v4.2.26: stadium paths/measures cached per
                    // size+inset; segment paths reuse one scratch.
                    val outlineCache = remember { StadiumOutlineCache() }
                    if (arcFraction > 0f) {
                        Canvas(
                            Modifier.align(Alignment.TopCenter)
                                .requiredSize(
                                    capsuleWidthDp.dp,
                                    capsuleHeightDp.dp
                                )
                                .graphicsLayer {
                                    alpha = MorphMath.pillAlpha(s) *
                                        dragDip()
                                }
                        ) {
                            val inset = PillOutlineLogic.INSET_DP.dp.toPx()
                            val measure = outlineCache.measure(size, inset)
                            val length = measure.length
                            val filled = length * animatedArc.coerceIn(0f, 1f)
                            // Scratch path reused: drawPath consumes
                            // it synchronously before the next call.
                            fun segment(from: Float, to: Float): Path =
                                outlineCache.segment(
                                    measure, from, to
                                )
                            // Envelope layers: inset per stroke so
                            // every outer extent is 2dp from edge.
                            fun layerSegment(
                                strokeDp: Float, fromFrac: Float,
                                toFrac: Float
                            ): Path {
                                val m = outlineCache.measure(
                                    size,
                                    PillOutlineLogic
                                        .insetForStroke(strokeDp).dp.toPx()
                                )
                                return outlineCache.segment(
                                    m, m.length * fromFrac,
                                    m.length * toFrac
                                )
                            }
                            val arcFrac = animatedArc.coerceIn(0f, 1f)
                            if (isChargingPill) {
                                val oldTint = sweepFrom
                                // Old colour ahead of the sweep front.
                                val baseColour = oldTint ?: arcColor
                                drawPath(
                                    layerSegment(5.5f, 0f, arcFrac),
                                    baseColour.copy(alpha = 50f / 255f),
                                    style = Stroke(5.5.dp.toPx(), cap = StrokeCap.Round)
                                )
                                drawPath(
                                    layerSegment(3.6f, 0f, arcFrac),
                                    baseColour.copy(alpha = 120f / 255f),
                                    style = Stroke(3.6.dp.toPx(), cap = StrokeCap.Round)
                                )
                                drawPath(
                                    layerSegment(2.0f, 0f, arcFrac),
                                    baseColour,
                                    style = Stroke(2.0.dp.toPx(), cap = StrokeCap.Round)
                                )
                                if (oldTint != null) {
                                    val front = filled * sweep.value
                                    val frontFrac = if (length > 0f) {
                                        front / length
                                    } else 0f
                                    drawPath(
                                        layerSegment(5.5f, 0f, frontFrac),
                                        arcColor.copy(alpha = 50f / 255f),
                                        style = Stroke(5.5.dp.toPx(), cap = StrokeCap.Round)
                                    )
                                    drawPath(
                                        layerSegment(3.6f, 0f, frontFrac),
                                        arcColor.copy(alpha = 120f / 255f),
                                        style = Stroke(3.6.dp.toPx(), cap = StrokeCap.Round)
                                    )
                                    drawPath(
                                        layerSegment(2.0f, 0f, frontFrac),
                                        arcColor,
                                        style = Stroke(2.0.dp.toPx(), cap = StrokeCap.Round)
                                    )
                                }
                                // Energy-flow comet, clipped to filled arc.
                                if (filled > 10.dp.toPx()) {
                                    val comet = minOf(
                                        maxOf(0.35f * length, 24.dp.toPx()),
                                        0.8f * length
                                    )
                                    val head = -comet + flowPhase * (filled + comet)
                                    val passes = COMET_PASSES
                                    // 14 segments: envelope is smooth,
                                    // 32 was pure allocation/draw cost.
                                    val segments = 14
                                    for (i in 0 until segments) {
                                        val f0 = i.toFloat() / segments
                                        val f1 = (i + 1).toFloat() / segments
                                        val a0 = head + comet * f0
                                        val a1 = head + comet * f1
                                        if (a1 <= 0f || a0 >= filled) continue
                                        val mid = (f0 + f1) / 2f
                                        val rise = (mid / 0.28f).coerceIn(0f, 1f)
                                        val fall = ((1f - mid) / 0.18f).coerceIn(0f, 1f)
                                        val envelope = rise * rise * (3f - 2f * rise) *
                                            (fall * fall * (3f - 2f * fall))
                                        if (envelope <= 0.01f) continue
                                        val segFromFrac = if (length > 0f) {
                                            a0.coerceAtLeast(0f) / length
                                        } else 0f
                                        val segToFrac = if (length > 0f) {
                                            a1.coerceAtMost(filled) / length
                                        } else 0f
                                        passes.forEachIndexed { passIndex, (w, alphaScale, whiteLerp) ->
                                            var a = envelope * alphaScale
                                            if (passIndex == 3) {
                                                val d = (mid - 0.76f) / 0.14f
                                                a *= kotlin.math.exp(-d * d / 2f)
                                            }
                                            if (a <= 0.01f) return@forEachIndexed
                                            drawPath(
                                                layerSegment(
                                                    w, segFromFrac, segToFrac
                                                ),
                                                androidx.compose.ui.graphics.lerp(
                                                    arcColor, Color.White, whiteLerp
                                                ).copy(alpha = a.coerceIn(0f, 1f)),
                                                style = Stroke(
                                                    w.dp.toPx(), cap = StrokeCap.Round
                                                )
                                            )
                                        }
                                    }
                                }
                            } else if (shownCapsule != null) {
                                // Measured glow stack, widest
                                // first; core 2.5dp at 100%.
                                CapsulePolishLogic.glowLayers
                                    .forEach { (strokeDp, alpha255) ->
                                        drawPath(
                                            layerSegment(
                                                strokeDp, 0f, arcFrac
                                            ),
                                            animatedArcColor.copy(
                                                alpha = alpha255 / 255f
                                            ),
                                            style = Stroke(
                                                strokeDp.dp.toPx(),
                                                cap = StrokeCap.Round
                                            )
                                        )
                                    }
                            } else if (
                                shownCard?.type == CardType.VOICE
                            ) {
                                // Voice reference: red arcs on
                                // the two caps only, never the
                                // full perimeter (screen rec).
                                PillOutlineLogic.voiceArcSegments()
                                    .forEach { (fromFrac, toFrac) ->
                                        val endFrac = fromFrac +
                                            (toFrac - fromFrac) * arcFrac
                                        drawPath(
                                            segment(
                                                length * fromFrac,
                                                length * endFrac
                                            ),
                                            animatedArcColor,
                                            style = Stroke(
                                                PillOutlineLogic
                                                    .STROKE_DP.dp.toPx(),
                                                cap = StrokeCap.Round
                                            )
                                        )
                                    }
                            } else {
                                drawPath(
                                    segment(0f, filled),
                                    animatedArcColor,
                                    style = Stroke(
                                        PillOutlineLogic.STROKE_DP.dp.toPx(),
                                        cap = StrokeCap.Round
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}



/** Comet glow passes: strokeDp, alphaScale, whiteLerp. */
private val COMET_PASSES = listOf(
    Triple(8f, 0.14f, 0.84f),
    Triple(5.2f, 0.30f, 0.93f),
    Triple(3.2f, 0.62f, 0.97f),
    Triple(0.8f, 1.0f, 0.99f)
)

/**
 * v4.2.26 outline cache: stadium Path + PathMeasure per
 * (size, inset), one reusable scratch segment path. Before, the
 * charging comet allocated ~128 Path/PathMeasure per frame.
 * Bounded: morph frames churn sizes, so the map clears past 32.
 */
private class StadiumOutlineCache {
    private val measures =
        HashMap<Triple<Float, Float, Float>, PathMeasure>()
    private val scratch = Path()

    fun measure(size: Size, inset: Float): PathMeasure {
        val key = Triple(size.width, size.height, inset)
        measures[key]?.let { return it }
        if (measures.size >= 32) measures.clear()
        val m = PathMeasure()
        m.setPath(stadiumPerimeterPath(size, inset), false)
        measures[key] = m
        return m
    }

    fun segment(m: PathMeasure, from: Float, to: Float): Path {
        scratch.reset()
        if (to > from) {
            m.getSegment(
                from.coerceAtLeast(0f),
                to.coerceAtMost(m.length), scratch, true
            )
        }
        return scratch
    }
}

/**
 * Drag-glow state for one expanded card. [centre]/[alpha] are
 * snapshot state read ONLY inside the draw lambda, so finger
 * moves and frame steps invalidate draw, never composition or
 * layout. [target]/[down] are plain vars written by the
 * non-consuming Initial-pass observer.
 */
private class DragGlowState {
    var centre by mutableStateOf(Offset.Zero)
    var alpha by mutableFloatStateOf(0f)
    var target: Offset = Offset.Zero
        private set
    var down: Boolean = false
        private set
    var pointerId: PointerId? = null
        private set

    val settling: Boolean get() = down || alpha > 0f

    fun press(id: PointerId, pos: Offset) {
        if (down) return // first finger owns the glow
        down = true
        pointerId = id
        target = pos
        centre = pos // appear under the finger, then fade in
    }

    fun move(id: PointerId, pos: Offset) {
        if (down && id == pointerId) target = pos
    }

    fun release(id: PointerId) {
        if (id != pointerId) return
        down = false
        pointerId = null
        target = centre // frozen centre while fading out
    }

    fun forceRelease() {
        down = false
        pointerId = null
        target = centre
    }

    fun step(dtMs: Float) {
        if (down) {
            centre = Offset(
                DragGlowLogic.smooth(centre.x, target.x, dtMs),
                DragGlowLogic.smooth(centre.y, target.y, dtMs)
            )
        }
        alpha = DragGlowLogic.fadeStep(alpha, dtMs, down)
    }
}

/** Equals by card identity+version so Compose can skip the
 *  expensive card subtree when nothing about it changed. */
@androidx.compose.runtime.Stable
private class CardHolder(val card: CardData) {
    override fun equals(other: Any?): Boolean =
        other is CardHolder && other.card.id == card.id &&
            other.card.updatedAt == card.updatedAt &&
            other.card === card || (other is CardHolder &&
            other.card.id == card.id &&
            other.card.updatedAt == card.updatedAt &&
            other.card.title == card.title &&
            other.card.subtitle == card.subtitle &&
            other.card.percent == card.percent &&
            other.card.isPlaying == card.isPlaying &&
            other.card.isOn == card.isOn &&
            other.card.progress == card.progress &&
            other.card.artBitmap === card.artBitmap &&
            other.card.iconBitmap === card.iconBitmap)
    override fun hashCode(): Int =
        31 * card.id.hashCode() + card.updatedAt.hashCode()
}

@Composable
private fun StableIslandCard(
    holder: CardHolder, condensed: Boolean, isTop: Boolean
) {
    IslandCard(holder.card, condensed = condensed, isTop = isTop)
}

private enum class SwipePhase { IDLE, DRAGGING, EXITING, COLLAPSING }

/** True while a stack card is horizontal-dragging: parent scroll
 *  disables so vertical scroll never fights the swipe (shake). */
object CardDragState {
    var dragging by mutableStateOf(false)
}

/**
 * Card swipe wrapper (v4.2.4, FIX424-LIVE-DISMISS + STACK-SCROLL):
 * - DIRECT_DISMISS (clearable notification): swipe either way past
 *   threshold/fling removes island + shade.
 * - LIVE_REVEAL (live/ongoing/non-clearable/call): swipe right
 *   reveals ✕ + Dismiss tray; tap ✕ hides for the session only —
 *   never cancels the notification, never stops the activity.
 * - NONE: rubber-band spring-back (sheets/preview/reply).
 * GestureArbiter decides vertical (scroll) vs horizontal; down is
 * never consumed; slider zone never starts card drag.
 */
@Composable
private fun SwipeDismissCard(
    card: CardData,
    index: Int,
    condensed: Boolean,
    cardAlpha: Float,
    risePx: Float,
    scaleY: Float = 1f,
    heightFraction: Float = 1f,
    cardWidthDp: Float,
    dragEnabled: Boolean,
    mode: SwipeDismissLogic.DismissMode,
    gesture: CardGestureLogic.Gesture,
    isLastCard: Boolean,
    onBringToTop: () -> Unit = {}
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    // Only revealed key: collecting whole state recomposed every
    // card on every timer/media tick (v4.2.22 shake fix).
    val revealedCardKey by remember {
        IslandState.state.map { it.revealedCardKey }
            .distinctUntilChanged()
    }.collectAsState(
        initial = IslandState.state.value.revealedCardKey
    )
    var offsetPx by remember(card.id) { mutableFloatStateOf(0f) }
    var collapseFraction by remember(card.id) { mutableFloatStateOf(1f) }
    var phase by remember(card.id) { mutableStateOf(SwipePhase.IDLE) }
    var committed by remember(card.id) { mutableStateOf(false) }
    var notificationCommitted by remember(card.id) { mutableStateOf(false) }
    var dismissDirection by remember(card.id) { mutableStateOf("right") }
    var dismissFling by remember(card.id) { mutableStateOf(false) }
    val velocityTracker = remember(card.id) { VelocityTracker() }
    var hapticArmed by remember(card.id) { mutableStateOf(true) }
    // Plain holder: snapshot state here recomposed the card on
    // every scroll/layout pass (v4.2.22 shake fix).
    val wrapperPos = remember(card.id) {
        object { var value: Offset = Offset.Zero }
    }
    val exitAlpha = remember(card.id) { Animatable(1f) }
    val trayFade = remember(card.id) { Animatable(1f) }
    val direct = gesture == CardGestureLogic.Gesture.DIRECT_DISMISS
    val live = gesture == CardGestureLogic.Gesture.LIVE_REVEAL
    val revealKey = card.id + ":" +
        (card.extra["sbnKey"] ?: card.extra["liveSession"] ?: card.type.key)
    val revealOpen = live && revealedCardKey == revealKey
    val gapDp = if (index > 0) IslandGeometry.STACK_GAP_DP else 0f
    val fullHeightDp = cardHeightDp(card, condensed) + gapDp
    val cardHeightOnlyDp = cardHeightDp(card, condensed).toFloat()
    val revealOffsetPx = with(density) {
        LiveRevealLogic.REVEAL_WIDTH_DP.dp.toPx()
    }

    // Drag glow: Initial-pass observer, never consumes, so
    // swipe/scroll/slider/buttons are untouched. glowActive
    // flips once per press/release (starts/stops the frame
    // loop); centre/alpha are read only in the draw lambda.
    val glow = remember(card.id) { DragGlowState() }
    var glowActive by remember(card.id) { mutableStateOf(false) }
    LaunchedEffect(glowActive, card.id) {
        if (!glow.settling) return@LaunchedEffect
        var lastMs = withFrameMillis { it }
        while (glow.settling) {
            val nowMs = withFrameMillis { it }
            val dtMs = (nowMs - lastMs).toFloat().coerceIn(0f, 64f)
            lastMs = nowMs
            if (dtMs > 0f) glow.step(dtMs)
        }
    }
    LaunchedEffect(dragEnabled) {
        if (!dragEnabled) {
            glow.forceRelease()
            glowActive = false
        }
    }
    val glowObserver = if (dragEnabled) {
        Modifier.pointerInput(card.id) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(
                        PointerEventPass.Initial
                    )
                    for (change in event.changes) {
                        when {
                            change.pressed &&
                                !change.previousPressed -> {
                                glow.press(change.id, change.position)
                                if (glow.pointerId == change.id) {
                                    glowActive = true
                                }
                            }
                            change.changedUpOrCanceled() -> {
                                val wasOwner =
                                    glow.pointerId == change.id
                                glow.release(change.id)
                                if (wasOwner) glowActive = false
                            }
                            else -> glow.move(
                                change.id, change.position
                            )
                        }
                    }
                    // Deliberately no consume(): observation only.
                }
            }
        }
    } else Modifier
    val glowDraw = Modifier.drawWithContent {
        drawContent()
        // No glow redraw while swipe-dragging: smoothness first.
        val fade = if (CardDragState.dragging) 0f else glow.alpha
        if (fade > 0.001f) {
            val radiusPx = DragGlowLogic.RADIUS_DP.dp.toPx()
            val clipRadiusPx =
                DragGlowLogic.CLIP_RADIUS_DP.dp.toPx()
            val gapPx = gapDp.dp.toPx()
            val clip = Path().apply {
                addRoundRect(
                    RoundRect(
                        Rect(0f, gapPx, size.width, size.height),
                        CornerRadius(clipRadiusPx, clipRadiusPx)
                    )
                )
            }
            val base = Color(DragGlowLogic.COLOR_ARGB)
            clipPath(clip) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colorStops = DragGlowLogic.STOPS
                            .map { (stop, alpha) ->
                                stop to base.copy(alpha = alpha * fade)
                            }.toTypedArray(),
                        center = glow.centre,
                        radius = radiusPx
                    ),
                    radius = radiusPx,
                    center = glow.centre
                )
            }
        }
    }

    // Reveal closed elsewhere (timeout/tap/scroll/collapse): settle.
    LaunchedEffect(revealOpen) {
        if (!revealOpen && live && phase == SwipePhase.IDLE &&
            offsetPx > 1f
        ) {
            val anim = Animatable(offsetPx)
            anim.animateTo(
                0f, spring(dampingRatio = 0.92f, stiffness = 520f)
            ) { offsetPx = value }
        }
    }
    LaunchedEffect(revealOpen, card.extra["sbnKey"], card.extra["liveSession"]) {
        if (revealOpen) {
            if (kotlin.math.abs(offsetPx - revealOffsetPx) > 1f &&
                phase == SwipePhase.IDLE
            ) {
                val anim = Animatable(offsetPx)
                anim.animateTo(
                    revealOffsetPx,
                    spring(dampingRatio = 0.92f, stiffness = 520f)
                ) { offsetPx = value }
            }
        }
    }

    fun commitNotification() {
        if (notificationCommitted) return
        notificationCommitted = true
        if (live) {
            // ✕ commit: persist session-hide first, never cancel.
            LiveHide.commit(card)
        } else {
            val result = GravlNotificationListenerService
                .dismissNotification(
                    card, mode, dismissDirection, dismissFling
                )
            DiagLog.log(
                DiagLog.STATE,
                "swipeDismiss commit card=${DiagLog.idHash(card.id)} " +
                    "mode=$mode result=$result"
            )
        }
    }

    fun commitDismiss(): Boolean {
        if (committed) return true
        committed = true
        commitNotification()
        if (IslandState.state.value.revealedCardKey == revealKey) {
            IslandState.setRevealed(null)
        }
        IslandState.dismissCard(card.id)
        return true
    }

    DisposableEffect(card.id) {
        onDispose {
            if ((phase == SwipePhase.EXITING ||
                    phase == SwipePhase.COLLAPSING) && !committed
            ) {
                commitDismiss()
            }
        }
    }

    suspend fun animateOffsetTo(
        targetPx: Float, durationMs: Int, initialVelocityPx: Float = 0f
    ) {
        val anim = Animatable(offsetPx)
        anim.animateTo(
            targetPx,
            if (durationMs <= 0) {
                spring(dampingRatio = 0.92f, stiffness = 520f)
            } else {
                tween(durationMs, easing = FastOutSlowIn)
            },
            initialVelocity = initialVelocityPx
        ) { offsetPx = value }
    }

    fun springBack(velocityPx: Float = 0f) {
        CardDragState.dragging = false
        phase = SwipePhase.IDLE
        scope.launch { animateOffsetTo(0f, 0, velocityPx) }
    }

    fun settleReveal(open: Boolean, velocityPx: Float = 0f) {
        CardDragState.dragging = false
        phase = SwipePhase.IDLE
        if (open) {
            IslandState.setRevealed(revealKey)
            IslandState.touchReveal()
            DiagLog.log(
                DiagLog.STATE,
                "liveReveal open type=${card.type.key}"
            )
        } else {
            if (IslandState.state.value.revealedCardKey == revealKey) {
                IslandState.setRevealed(null)
            }
            DiagLog.log(
                DiagLog.STATE,
                "liveReveal close reason=swipeBack type=${card.type.key}"
            )
        }
        scope.launch {
            animateOffsetTo(
                if (open) revealOffsetPx else 0f, 0, velocityPx
            )
        }
    }

    fun startDismiss(directionSign: Float, viaFling: Boolean) {
        if (phase == SwipePhase.EXITING || phase == SwipePhase.COLLAPSING) return
        CardDragState.dragging = false
        phase = SwipePhase.EXITING
        dismissDirection = if (directionSign < 0) "left" else "right"
        dismissFling = viaFling
        DiagLog.log(
            DiagLog.STATE,
            "swipeDismiss start card=${DiagLog.idHash(card.id)} " +
                "mode=$mode gesture=$gesture dir=$dismissDirection " +
                "fling=$viaFling last=$isLastCard"
        )
        commitNotification()
        scope.launch {
            if (live) {
                // Tray fades in place, then card exits right.
                trayFade.animateTo(
                    0f, tween(120, easing = FastOutSlowIn)
                )
            }
            val exitPx = with(density) {
                directionSign * (cardWidthDp + 24f).dp.toPx()
            }
            exitAlpha.snapTo(
                if (direct) {
                    SwipeDismissLogic.dragAlpha(
                        with(density) { offsetPx.toDp().value }, cardWidthDp
                    )
                } else 1f
            )
            val exitJob = async { animateOffsetTo(exitPx, 200) }
            launch {
                exitAlpha.animateTo(
                    0.25f, tween(200, easing = FastOutSlowIn)
                )
            }
            if (isLastCard) {
                exitJob.await()
                IslandState.setExpanded(false)
                kotlinx.coroutines.delay(230)
                commitDismiss()
                return@launch
            }
            kotlinx.coroutines.delay(170)
            phase = SwipePhase.COLLAPSING
            val anim = Animatable(1f)
            anim.animateTo(0f, tween(210, easing = FastOutSlowIn)) {
                collapseFraction = value
            }
            exitJob.await()
            commitDismiss()
        }
    }

    val dragModifier = if (dragEnabled &&
        phase != SwipePhase.EXITING && phase != SwipePhase.COLLAPSING
    ) {
        Modifier.pointerInput(card.id, gesture, revealOpen) {
            awaitPointerEventScope {
                while (true) {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val downPos = down.position
                    val sliderRect = SliderBoundsRegistry.rect(card.id)
                    val padPx = 12.dp.toPx()
                    val downOnSlider = sliderRect != null &&
                        SwipeDismissLogic.downInsideSlider(
                            downX = downPos.x, downY = downPos.y,
                            left = sliderRect.left - wrapperPos.value.x,
                            top = sliderRect.top - wrapperPos.value.y,
                            right = sliderRect.right - wrapperPos.value.x,
                            bottom = sliderRect.bottom - wrapperPos.value.y,
                            pad = padPx
                        )
                    val wasOpen = revealOpen
                    val startOffsetPx = offsetPx
                    var locked = false
                    var dead = downOnSlider
                    hapticArmed = true
                    velocityTracker.resetTracking()
                    velocityTracker.addPosition(down.uptimeMillis, downPos)
                    if (wasOpen) IslandState.touchReveal()
                    var finished = false
                    while (!finished) {
                        val event = awaitPointerEvent()
                        if (event.changes.size > 1 && locked) {
                            // Multi-touch: settle pre-gesture state.
                            if (live) settleReveal(wasOpen)
                            else springBack()
                            finished = true
                            break
                        }
                        val change = event.changes
                            .firstOrNull { it.id == down.id }
                        if (change == null) {
                            if (locked) {
                                if (live) settleReveal(wasOpen)
                                else springBack()
                            }
                            finished = true
                            break
                        }
                        if (change.changedUpOrCanceled()) {
                            if (locked) {
                                change.consume()
                                velocityTracker.addPosition(
                                    change.uptimeMillis, change.position
                                )
                                val velocityPx = try {
                                    velocityTracker.calculateVelocity().x
                                } catch (e: Exception) { 0f }
                                val velocityDp = with(density) {
                                    velocityPx.toDp().value
                                }
                                when {
                                    live -> {
                                        val decision =
                                            LiveRevealLogic.decide(
                                                wasOpen,
                                                with(density) {
                                                    offsetPx.toDp().value
                                                },
                                                velocityDp
                                            )
                                        settleReveal(
                                            decision ==
                                                LiveRevealLogic
                                                    .RevealRelease.OPEN,
                                            velocityPx
                                        )
                                    }
                                    direct -> {
                                        val decision =
                                            SwipeDismissLogic.decide(
                                                offsetDp = with(density) {
                                                    offsetPx.toDp().value
                                                },
                                                velocityDpPerSec = velocityDp,
                                                cardWidthDp = cardWidthDp,
                                                dismissible = true
                                            )
                                        val fling = kotlin.math.abs(
                                            velocityDp
                                        ) >= SwipeDismissLogic
                                            .FLING_DP_PER_SEC
                                        when (decision) {
                                            SwipeDismissLogic.Release
                                                .DISMISS_LEFT ->
                                                startDismiss(-1f, fling)
                                            SwipeDismissLogic.Release
                                                .DISMISS_RIGHT ->
                                                startDismiss(1f, fling)
                                            SwipeDismissLogic.Release
                                                .SPRING_BACK ->
                                                springBack(velocityPx)
                                        }
                                    }
                                    else -> springBack(velocityPx)
                                }
                            }
                            finished = true
                        } else if (!dead) {
                            val dx = change.position.x - downPos.x
                            val dy = change.position.y - downPos.y
                            if (!locked) {
                                when (GestureArbiter.lock(
                                    dx / this.density, dy / this.density,
                                    viewConfiguration.touchSlop / this.density
                                )) {
                                    GestureArbiter.Lock.HORIZONTAL -> {
                                        locked = true
                                        phase = SwipePhase.DRAGGING
                                        CardDragState.dragging = true
                                        DiagLog.log(
                                            DiagLog.STATE,
                                            "gestureLock src=card dir=horizontal"
                                        )
                                    }
                                    GestureArbiter.Lock.VERTICAL -> {
                                        dead = true
                                        if (IslandState.state.value
                                                .revealedCardKey != null
                                        ) {
                                            IslandState.setRevealed(null)
                                            DiagLog.log(
                                                DiagLog.STATE,
                                                "liveReveal close reason=scroll"
                                            )
                                        }
                                        DiagLog.log(
                                            DiagLog.STATE,
                                            "gestureLock src=card dir=vertical"
                                        )
                                    }
                                    GestureArbiter.Lock.NONE -> {}
                                }
                            }
                            if (locked) {
                                change.consume()
                                velocityTracker.addPosition(
                                    change.uptimeMillis, change.position
                                )
                                val rawDp = with(density) {
                                    (startOffsetPx + dx).toDp().value
                                }
                                offsetPx = when {
                                    direct -> startOffsetPx + dx
                                    live -> with(density) {
                                        LiveRevealLogic.dragOffsetDp(rawDp)
                                            .dp.toPx()
                                    }
                                    else -> PillGestureReducer
                                        .cappedResistedOffset(
                                            startOffsetPx + dx,
                                            with(density) {
                                                AnimTokens
                                                    .CARD_RUBBER_CAP_DP
                                                    .dp.toPx()
                                            }
                                        )
                                }
                                val nowDp = with(density) {
                                    offsetPx.toDp().value
                                }
                                val threshold = when {
                                    direct -> SwipeDismissLogic
                                        .thresholdDp(cardWidthDp)
                                    live -> LiveRevealLogic
                                        .OPEN_THRESHOLD_DP
                                    else -> Float.MAX_VALUE
                                }
                                val crossed = if (direct) {
                                    kotlin.math.abs(nowDp) >= threshold
                                } else nowDp >= threshold
                                if (hapticArmed && crossed) {
                                    hapticArmed = false
                                    Actions.haptic(context)
                                } else if (
                                    kotlin.math.abs(nowDp) <
                                    0.9f * threshold
                                ) {
                                    hapticArmed = true
                                }
                            }
                        }
                    }
                }
            }
        }
    } else Modifier

    val semanticsModifier = if (direct || live) {
        Modifier.semantics {
            customActions = listOf(
                CustomAccessibilityAction("Dismiss") {
                    startDismiss(1f, false)
                    true
                }
            )
        }
    } else Modifier

    // Tap-elsewhere observer (Initial pass): a tap on another card
    // while a reveal is open closes the reveal and is consumed.
    val tapElsewhereModifier = Modifier.pointerInput(revealKey) {
        awaitPointerEventScope {
            while (true) {
                val down = awaitFirstDown(
                    requireUnconsumed = false,
                    pass = androidx.compose.ui.input.pointer
                        .PointerEventPass.Initial
                )
                val openKey = IslandState.state.value.revealedCardKey
                if (openKey != null && openKey != revealKey) {
                    var moved = false
                    var finished = false
                    while (!finished) {
                        val event = awaitPointerEvent(
                            androidx.compose.ui.input.pointer
                                .PointerEventPass.Initial
                        )
                        val change = event.changes
                            .firstOrNull { it.id == down.id }
                        if (change == null) {
                            finished = true
                        } else if (change.changedUpOrCanceled()) {
                            if (!moved) {
                                change.consume()
                                IslandState.setRevealed(null)
                                DiagLog.log(
                                    DiagLog.STATE,
                                    "liveReveal close reason=tapElsewhere"
                                )
                            }
                            finished = true
                        } else {
                            val dx = change.position.x - down.position.x
                            val dy = change.position.y - down.position.y
                            if (GestureArbiter.lock(
                                    dx / this.density, dy / this.density,
                                    viewConfiguration.touchSlop / this.density
                                ) != GestureArbiter.Lock.NONE
                            ) {
                                moved = true
                                IslandState.setRevealed(null)
                                finished = true
                            }
                        }
                    }
                }
            }
        }
    }

    Box(
        Modifier
            .fillMaxWidth()
            .layout { measurable, constraints ->
                // collapseFraction read in layout phase only:
                // no recomposition per collapse frame.
                val hPx = (fullHeightDp * collapseFraction *
                    heightFraction).dp.roundToPx()
                val placeable = measurable.measure(
                    constraints.copy(
                        minHeight = hPx, maxHeight = hPx
                    )
                )
                layout(placeable.width, hPx) {
                    placeable.placeRelative(0, 0)
                }
            }
            .clipToBounds()
            .onGloballyPositioned {
                wrapperPos.value = it.positionInWindow()
            }
            .graphicsLayer {
                alpha = cardAlpha
                translationY = risePx
                this.scaleY = scaleY
            }
            .then(tapElsewhereModifier)
    ) {
        // Reveal tray behind the card (live cards only).
        if (live) {
            run {
                Box(
                    Modifier
                        .offset(y = gapDp.dp)
                        .size(
                            LiveRevealLogic.REVEAL_WIDTH_DP.dp,
                            cardHeightOnlyDp.dp
                        )
                        .background(
                            androidx.compose.ui.graphics.Brush
                                .horizontalGradient(
                                    listOf(
                                        Color(0xFFFF2D55).copy(
                                            alpha = 0.16f
                                        ),
                                        Color.Transparent
                                    )
                                )
                        )
                        .graphicsLayer {
                            val f = LiveRevealLogic.fraction(
                                offsetPx / density.density
                            )
                            alpha = trayFade.value *
                                LiveRevealLogic.trayAlpha(f)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .graphicsLayer {
                                val f = LiveRevealLogic.fraction(
                                    offsetPx / density.density
                                )
                                val scale = LiveRevealLogic.trayScale(f)
                                scaleX = scale; this.scaleY = scale
                                translationX =
                                    LiveRevealLogic.trayTranslationDp(f) *
                                        density.density
                                alpha = LiveRevealLogic.trayAlpha(f)
                            }
                            .then(
                                if (revealOpen) {
                                    Modifier.semantics {
                                        contentDescription =
                                            "Dismiss ${card.type.key} card"
                                    }
                                } else Modifier.clearAndSetSemantics {}
                            )
                            .clickable(
                                interactionSource = remember {
                                    MutableInteractionSource()
                                },
                                indication = null
                            ) {
                                Actions.haptic(context)
                                DiagLog.log(
                                    DiagLog.STATE,
                                    "liveReveal xTap type=${card.type.key}"
                                )
                                startDismiss(1f, false)
                            }
                            .padding(vertical = 6.dp)
                    ) {
                        Box(
                            Modifier.size(44.dp)
                                .clip(
                                    androidx.compose.foundation.shape
                                        .CircleShape
                                )
                                .background(Color(0xFFFF2D55)),
                            contentAlignment = Alignment.Center
                        ) {
                            GlyphIcon(Glyph.CLOSE, Color.White, 20.dp)
                        }
                        Spacer(Modifier.height(6.dp))
                        androidx.compose.material3.Text(
                            "Dismiss",
                            color = Color.White.copy(
                                alpha = 0.85f
                            ),
                            fontFamily = IslandFont,
                            fontSize = androidx.compose.ui.unit.TextUnit(
                                11f,
                                androidx.compose.ui.unit.TextUnitType.Sp
                            ),
                            fontWeight =
                                androidx.compose.ui.text.font.FontWeight.Medium,
                            maxLines = 1, softWrap = false
                        )
                    }
                }
            }
        }
        Box(
            Modifier.fillMaxWidth()
                .graphicsLayer {
                    // offsetPx read ONLY here (layer phase):
                    // drag frames never recompose the card.
                    val offsetDp = offsetPx / density.density
                    alpha = when {
                        phase == SwipePhase.EXITING ||
                            phase == SwipePhase.COLLAPSING ->
                            exitAlpha.value
                        direct -> SwipeDismissLogic.dragAlpha(
                            offsetDp, cardWidthDp
                        )
                        else -> 1f
                    }
                    translationX = offsetPx
                    val squash = when {
                        direct -> 1f
                        live -> 1f - 0.005f *
                            ((offsetDp - LiveRevealLogic.REVEAL_WIDTH_DP)
                                .coerceAtLeast(0f) /
                                LiveRevealLogic.OVERSHOOT_CAP_DP)
                                .coerceIn(0f, 1f)
                        else -> 1f - 0.005f *
                            (kotlin.math.abs(offsetDp) /
                                AnimTokens.CARD_RUBBER_CAP_DP)
                                .coerceIn(0f, 1f)
                    }
                    scaleX = squash
                }
                .then(glowObserver)
                .then(glowDraw)
                .then(dragModifier)
                .then(semanticsModifier)
                .then(
                    if (index > 0 && !revealOpen) {
                        Modifier.clickable(
                            interactionSource = remember {
                                MutableInteractionSource()
                            },
                            indication = null
                        ) {
                            if (IslandState.state.value
                                    .revealedCardKey != null
                            ) {
                                IslandState.setRevealed(null)
                            } else {
                                onBringToTop()
                            }
                        }
                    } else Modifier
                )
        ) {
            Column {
                if (index > 0) Spacer(Modifier.height(gapDp.dp))
                StableIslandCard(CardHolder(card), condensed, index == 0)
            }
        }
    }
}

/**
 * Stadium (pill) perimeter path starting at top-centre, going clockwise:
 * top edge rightwards, right cap, bottom edge leftwards, left cap.
 * Used for the charging progress arc (gap lands top-left below 100%).
 */
private fun stadiumPerimeterPath(size: Size, inset: Float): Path {
    val x0 = inset
    val y0 = inset
    val x1 = size.width - inset
    val y1 = size.height - inset
    val r = (y1 - y0) / 2f
    return Path().apply {
        moveTo(size.width / 2f, y0)
        lineTo(x1 - r, y0)
        arcTo(Rect(x1 - 2f * r, y0, x1, y1), -90f, 180f, false)
        lineTo(x0 + r, y1)
        arcTo(Rect(x0, y0, x0 + 2f * r, y1), 90f, 180f, false)
        close()
    }
}

private enum class CutoutSource { REAL, SYNTHETIC, NONE_CONFIRMED, UNKNOWN }

private data class CutoutInfo(
    val centreXD: Float?,
    val centreYD: Float?,
    val bottomDp: Float,
    val safeInsetTopDp: Float,
    val rectsDp: List<PillCutoutLogic.RectDp> = emptyList(),
    val source: CutoutSource = CutoutSource.UNKNOWN
)

private fun cutoutInfo(view: View, context: Context): CutoutInfo {
    val density = context.resources.displayMetrics.density
    if (Build.VERSION.SDK_INT < 28) {
        return CutoutInfo(null, null, 0f, 0f, source = CutoutSource.UNKNOWN)
    }
    val insets = try { view.rootWindowInsets } catch (e: Exception) { null }
        ?: return CutoutInfo(
            null, null, 0f, 0f, source = CutoutSource.UNKNOWN
        )
    val cutout = insets.displayCutout
    val safeTop = (cutout?.safeInsetTop ?: 0) / density
    val rects = cutout?.boundingRects
        ?.filter { !it.isEmpty }
        ?.map {
            PillCutoutLogic.RectDp(
                it.left / density, it.top / density,
                it.right / density, it.bottom / density
            )
        } ?: emptyList()
    if (rects.isEmpty()) {
        return CutoutInfo(
            null, null, 0f, safeTop,
            source = if (safeTop > 0f) {
                CutoutSource.SYNTHETIC
            } else CutoutSource.NONE_CONFIRMED
        )
    }
    // Centre/bottom keep current behaviour: rect nearest top-centre.
    val screenW = context.resources.displayMetrics.widthPixels / density
    val centreRect = rects.minByOrNull {
        kotlin.math.abs((it.left + it.right) / 2f - screenW / 2f) +
            it.top
    }
    return CutoutInfo(
        centreXD = centreRect?.let { (it.left + it.right) / 2f },
        centreYD = centreRect?.let { (it.top + it.bottom) / 2f },
        bottomDp = centreRect?.bottom ?: 0f,
        safeInsetTopDp = safeTop,
        rectsDp = rects,
        source = CutoutSource.REAL
    )
}

private fun statusBarHeightDp(context: Context): Float {
    val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
    return if (resId > 0) {
        context.resources.getDimensionPixelSize(resId) /
            context.resources.displayMetrics.density
    } else 36f
}

/** OTP copy (v4.2.26): clipboard only, code never logged. */
private fun copyOtpIfPresent(context: Context): Boolean {
    val state = IslandState.state.value
    if (state.capsule != null || !Prefs.otpCopyEnabled) return false
    val code = state.currentCard?.extra?.get("otpCode") ?: return false
    return try {
        val cm = context.getSystemService(
            android.content.ClipboardManager::class.java
        ) ?: return false
        cm.setPrimaryClip(
            android.content.ClipData.newPlainText("code", code)
        )
        Actions.haptic(context)
        // Android 13+ shows its own clipboard confirmation.
        if (Build.VERSION.SDK_INT < 33) {
            android.widget.Toast.makeText(
                context, "Copied", android.widget.Toast.LENGTH_SHORT
            ).show()
        }
        DiagLog.log(DiagLog.NOTIF, "otpPill copied len=${code.length}")
        true
    } catch (e: Exception) {
        DiagLog.log(
            DiagLog.NOTIF,
            "otpPill copy FAILED ${e.javaClass.simpleName}"
        )
        false
    }
}

private fun onPillTap(context: Context) {
    // OTP pill: tap copies instead of expanding.
    if (copyOtpIfPresent(context)) return
    val state = IslandState.state.value
    if (state.capsule != null) {
        // Capsule showing: shortcut only, sheet actions suppressed (spec)
        if (Prefs.singleTapEnabled) {
            val action = Prefs.singleTapAction
            val sheetActions = setOf(
                "volume_card", "brightness_card", "cycle_volume_modes", "toggle_flashlight"
            )
            if (action !in sheetActions) {
                Handler(Looper.getMainLooper()).postDelayed(
                    { Actions.run(context, action) }, 90
                )
            } else {
                Actions.haptic(context)
            }
        } else {
            Actions.haptic(context) // feedback: ignored by design, not dead
        }
        return
    }
    if (state.cards.isEmpty()) {
        if (Prefs.singleTapEnabled) Actions.run(context, Prefs.singleTapAction)
        return
    }
    IslandState.setExpanded(true)
}

private fun onPillLongPress(context: Context) {
    // OTP pill: long-press copies instead of opening the app.
    if (copyOtpIfPresent(context)) return
    val state = IslandState.state.value
    val current = state.currentCard
    var opened = false
    if (current != null && state.capsule == null) {
        when (current.type) {
            CardType.MEDIA -> { MediaSource.openApp(context); opened = true }
            else -> {
                val pkg = current.packageName
                if (pkg.isNotBlank()) {
                    val intent = context.packageManager.getLaunchIntentForPackage(pkg)
                    if (intent != null) {
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        try { context.startActivity(intent); opened = true }
                        catch (e: Exception) { /* ignore */ }
                    }
                }
                if (!opened && current.contentIntent != null) {
                    try { current.contentIntent.send(); opened = true }
                    catch (e: Exception) { /* ignore */ }
                }
            }
        }
    }
    if (opened) {
        Actions.haptic(context)
        return
    }
    if (Prefs.longPressEnabled) {
        Actions.run(context, Prefs.longPressAction)
    } else if (state.cards.isNotEmpty() && state.capsule == null) {
        IslandState.setExpanded(true)
    }
}
