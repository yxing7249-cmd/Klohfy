package com.mohnish.island

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.telecom.Call
import android.telecom.TelecomManager
import android.widget.Toast
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Call controls hub (FIX426-B §4): route chains with readback
 * confirmation, ownership cleanup, dead-route memory per call
 * session. No pretend buttons: state always read from the system,
 * never from a local flag; a failed chain reverts + toasts +
 * removes the dead circle for that call.
 */
object CallControlHub {
    data class UiState(
        val mode: Int = AudioManager.MODE_NORMAL,
        val routeLabel: String = "",
        val speakerOn: Boolean = false,
        val micMuted: Boolean = false,
        val pending: Set<CallControlLogic.Control> = emptySet(),
        val dead: Set<CallControlLogic.Control> = emptySet(),
        val companionBound: Boolean = false,
        val companionCapHold: Boolean = false,
        val companionHolding: Boolean = false,
        val answerPermGranted: Boolean = false,
        val shizukuReady: Boolean = false,
        /** Optimistic UI (v4.2.19): reflected instantly on tap,
         *  reverted only on proven failure. Confirmation still
         *  reads system truth, never these values. */
        val optimisticCardId: String? = null,
        val optimisticCallState: String? = null
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state

    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var appContext: Context? = null
    private var polling = false
    private var weSetMute = false
    private var weSetSpeakerDevice = false
    private val deadKeys = mutableSetOf<String>()
    private val pending = mutableSetOf<CallControlLogic.Control>()
    private val lastTapAt = mutableMapOf<CallControlLogic.Control, Long>()
    @Volatile private var companionSetupDoneThisBoot = false
    @Volatile private var companionSetupRunning = false
    @Volatile private var desiredSpeaker: Boolean? = null
    @Volatile private var optimisticMute: Boolean? = null
    @Volatile private var optimisticSpeaker: Boolean? = null
    @Volatile private var optimisticHolding: Boolean? = null
    @Volatile private var optimisticCardId: String? = null
    @Volatile private var optimisticCallState: String? = null

    private fun clearOptimistic(control: CallControlLogic.Control) {
        when (control) {
            CallControlLogic.Control.MUTE -> optimisticMute = null
            CallControlLogic.Control.SPEAKER ->
                optimisticSpeaker = null
            CallControlLogic.Control.HOLD -> optimisticHolding = null
            else -> {
                optimisticCardId = null
                optimisticCallState = null
            }
        }
    }
    @Volatile private var lastSpeakerAccepted: Boolean = false

    private fun audio(ctx: Context): AudioManager? =
        ctx.getSystemService(AudioManager::class.java)

    fun companionEnabled(ctx: Context): Boolean {
        Prefs.init(ctx)
        return try {
            Prefs.raw.getBoolean("call_companion_enabled", true)
        } catch (e: Exception) { true }
    }

    fun setupState(ctx: Context): String = when {
        !companionEnabled(ctx) -> "Off"
        // QA v4.2.6: bound service, or setup verbs already run
        // this boot (companion binds when a call starts, so idle
        // unbound is normal). Shizuku alone is not "Ready".
        IslandInCallService.instance != null ||
            companionSetupDoneThisBoot -> "Ready"
        ShizukuHelper.isReady() -> "Setting up"
        else -> "Needs Shizuku"
    }

    fun onAppStart(context: Context) =
        LaunchGuard.run("callcontrol-onAppStart") {
            onAppStartInternal(context)
        }

    private fun onAppStartInternal(context: Context) {
        val app = context.applicationContext
        appContext = app
        Prefs.init(app)
        ShizukuHelper.addBinderReceivedHook(app, "companion") {
            reapplyCompanion(app, "shizuku-binder", force = true)
        }
        ShizukuHelper.addBinderDeadHook {
            companionSetupDoneThisBoot = false
        }
        reapplyCompanion(app, "app-start")
        refresh()
    }

    fun setCompanionEnabled(context: Context, enabled: Boolean) {
        val app = context.applicationContext
        appContext = app
        Prefs.init(app)
        try {
            Prefs.raw.edit()
                .putBoolean("call_companion_enabled", enabled).apply()
        } catch (e: Exception) { }
        if (enabled) {
            companionSetupDoneThisBoot = false
            reapplyCompanion(app, "settings-on", force = true)
        } else {
            Thread {
                if (ShizukuHelper.isReady()) {
                    val out = ShizukuHelper.exec(
                        app,
                        "cmd telecom add-or-remove-call-companion-app " +
                            "${app.packageName} 0; " +
                            "appops set ${app.packageName} " +
                            "MANAGE_ONGOING_CALLS default",
                        6_000
                    )
                    DiagLog.log(
                        DiagLog.STATE,
                        "callDiag setup event=remove result=" +
                            "${out?.lineSequence()?.firstOrNull() ?: "none"}"
                    )
                }
            }.start()
        }
        refresh()
    }

    /**
     * Companion override re-apply (undocumented, lost on reboot):
     * appops + cmd telecom, count-before-add via the bound probe,
     * at most once per boot session unless forced. Shape-only diag.
     */
    fun reapplyCompanion(
        context: Context, reason: String, force: Boolean = false
    ) = LaunchGuard.run("callcontrol-reapplyCompanion-$reason") {
        reapplyCompanionInternal(context, reason, force)
    }

    private fun reapplyCompanionInternal(
        context: Context, reason: String, force: Boolean
    ) {
        val app = context.applicationContext
        appContext = app
        if (!companionEnabled(app)) return
        if (companionSetupDoneThisBoot && !force) return
        if (companionSetupRunning) return
        if (!ShizukuHelper.isReady()) {
            DiagLog.log(
                DiagLog.STATE,
                "callDiag setup event=skip reason=$reason shizuku=false"
            )
            return
        }
        companionSetupRunning = true
        Thread {
            try {
                // v4.2.8: split execs, verify exit + appop readback,
                // retry with backoff. Done flag ONLY on verified
                // success (was set unconditionally -> companion
                // dead for process life after one Shizuku race).
                var verified = false
                val delays = listOf(0L, 1_000L, 3_000L, 8_000L)
                for ((attempt, delayMs) in delays.withIndex()) {
                    if (delayMs > 0) {
                        try { Thread.sleep(delayMs) }
                        catch (e: Exception) { }
                    }
                    if (!ShizukuHelper.isReady()) continue
                    val appopOut = ShizukuHelper.exec(
                        app,
                        "appops set ${app.packageName} " +
                            "MANAGE_ONGOING_CALLS allow",
                        6_000
                    )
                    val addOut = ShizukuHelper.exec(
                        app,
                        "cmd telecom add-or-remove-call-companion-app " +
                            "${app.packageName} 1",
                        6_000
                    )
                    val getOut = ShizukuHelper.exec(
                        app,
                        "appops get ${app.packageName} " +
                            "MANAGE_ONGOING_CALLS",
                        6_000
                    ) ?: ""
                    fun exitOk(out: String?) =
                        out != null && out.lineSequence()
                            .firstOrNull()?.trim() == "exit=0"
                    verified = exitOk(appopOut) && exitOk(addOut) &&
                        getOut.contains("allow", true)
                    DiagLog.log(
                        DiagLog.STATE,
                        "callDiag setup event=add reason=$reason " +
                            "attempt=$attempt verified=$verified " +
                            "appop=${appopOut?.lineSequence()?.firstOrNull() ?: "none"} " +
                            "add=${addOut?.lineSequence()?.firstOrNull() ?: "none"} " +
                            "getAllow=${getOut.contains("allow", true)}"
                    )
                    if (verified) break
                }
                companionSetupDoneThisBoot = verified
            } catch (t: Throwable) {
                DiagLog.log(
                    DiagLog.STATE,
                    "callDiag setup FAILED ${t.javaClass.simpleName}"
                )
            } finally {
                companionSetupRunning = false
                handler.post { refresh() }
            }
        }.start()
    }

    fun onCallCardAppeared(context: Context) {
        appContext = context.applicationContext
        if (IslandInCallService.instance == null &&
            !companionSetupDoneThisBoot
        ) {
            reapplyCompanion(context, "call-card", force = true)
        }
        startPolling()
        refresh()
    }

    fun onCompanionChanged() {
        handler.post { refresh() }
    }

    private fun callCards(): List<CardData> =
        IslandState.state.value.cards.filter {
            it.extra["call"] == "true" && !it.isPreview
        }

    private fun startPolling() {
        if (polling) return
        polling = true
        handler.post(object : Runnable {
            override fun run() {
                refresh()
                if (callCards().isEmpty()) {
                    polling = false
                    cleanup("no-call-card")
                    return
                }
                handler.postDelayed(this, 500L)
            }
        })
    }

    /** Ownership cleanup: only undo what we set (FIX426-B §4.3). */
    private fun cleanup(reason: String) {
        val ctx = appContext ?: return
        val am = audio(ctx) ?: return
        var did = ""
        try {
            if (weSetSpeakerDevice && Build.VERSION.SDK_INT >= 31) {
                am.clearCommunicationDevice()
                @Suppress("DEPRECATION")
                try { am.isSpeakerphoneOn = false } catch (e: Exception) { }
                did += "speaker "
            }
            if (weSetMute && am.isMicrophoneMute) {
                am.isMicrophoneMute = false
                did += "mute"
            }
        } catch (e: Exception) { }
        if (did.isNotBlank()) {
            DiagLog.log(
                DiagLog.STATE,
                "callDiag event=cleanup reason=$reason cleared=$did"
            )
        }
        weSetMute = false
        weSetSpeakerDevice = false
        desiredSpeaker = null
        deadKeys.clear()
        pending.clear()
        optimisticMute = null
        optimisticSpeaker = null
        optimisticHolding = null
        optimisticCardId = null
        optimisticCallState = null
        refresh()
    }

    fun routeLabel(ctx: Context): String {
        val am = audio(ctx) ?: return ""
        return when (communicationDeviceType(am)) {
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLE_HEADSET -> "Bluetooth"
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET -> "Headset"
            else -> ""
        }
    }

    private fun communicationDeviceType(am: AudioManager): Int =
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                am.communicationDevice?.type ?: -1
            } catch (e: Exception) { -1 }
        } else -1

    @Suppress("DEPRECATION")
    fun speakerOn(ctx: Context): Boolean {
        val am = audio(ctx) ?: return false
        val svc = IslandInCallService.instance
        val svcHasCalls = try {
            svc?.calls?.isNotEmpty() == true
        } catch (t: Throwable) {
            DiagLog.log(
                DiagLog.STATE,
                "callDiag speakerOn svc.calls FAILED " +
                    t.javaClass.simpleName
            )
            false
        }
        if (svc != null && svcHasCalls) {
            if (Build.VERSION.SDK_INT >= 34 &&
                IslandInCallService.currentEndpointType >= 0
            ) {
                return IslandInCallService.currentEndpointType ==
                    android.telecom.CallEndpoint.TYPE_SPEAKER
            }
            // Companion route: ROUTE_SPEAKER = 8.
            if (svc.audioRoute() and 8 != 0) return true
            if (svc.audioRoute() != 0) return false
        }
        if (communicationDeviceType(am) ==
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        ) return true
        return try { am.isSpeakerphoneOn } catch (e: Exception) { false }
    }

    fun micMuted(ctx: Context): Boolean {
        // Companion muted is Telecom truth; AudioManager flag is
        // what WE set and lied on the owner phone (dialer unmuted).
        IslandInCallService.instance?.companionMuted()?.let {
            if (IslandInCallService.instance?.calls
                    ?.isNotEmpty() == true
            ) return it
        }
        val am = audio(ctx) ?: return false
        return try { am.isMicrophoneMute } catch (e: Exception) { false }
    }

    fun refresh() = LaunchGuard.run("callcontrol-refresh") {
        refreshInternal()
    }

    private fun refreshInternal() {
        val ctx = appContext ?: return
        val am = audio(ctx)
        val svc = IslandInCallService.instance
        val card = callCards().firstOrNull()
        val cardState = card?.extra?.get("callState") ?: ""
        val matched = svc?.matchedCall(cardState)
        val mode = am?.mode ?: AudioManager.MODE_NORMAL
        val dead = if (card != null) {
            CallControlLogic.Control.entries.filter { control ->
                CallControlLogic.deadKey(
                    card.packageName, mode, cardState, control
                ) in deadKeys
            }.toSet()
        } else emptySet()
        _state.value = UiState(
            mode = mode,
            routeLabel = routeLabel(ctx),
            // Optimistic overlay: tap reflects NOW, system truth
            // catches up / proven failure reverts (v4.2.19).
            speakerOn = optimisticSpeaker ?: speakerOn(ctx),
            micMuted = optimisticMute ?: micMuted(ctx),
            pending = pending.toSet(),
            dead = dead,
            companionBound = svc != null,
            companionCapHold = svc?.capHold(matched) == true,
            companionHolding = optimisticHolding
                ?: (matched?.state == Call.STATE_HOLDING),
            optimisticCardId = optimisticCardId,
            optimisticCallState = optimisticCallState,
            answerPermGranted = ctx.checkSelfPermission(
                Manifest.permission.ANSWER_PHONE_CALLS
            ) == PackageManager.PERMISSION_GRANTED,
            shizukuReady = ShizukuHelper.isReady()
        )
        // Outgoing speaker queue: ColorOS drops route requests
        // while dialing; refire once the call is ongoing.
        val desired = desiredSpeaker
        if (desired != null && card != null &&
            cardState == "ongoing" &&
            CallControlLogic.Control.SPEAKER !in pending &&
            speakerOn(ctx) != desired
        ) {
            desiredSpeaker = null
            handler.post {
                tap(ctx, card, CallControlLogic.Control.SPEAKER)
            }
        } else if (desired != null && card != null &&
            speakerOn(ctx) == desired
        ) {
            desiredSpeaker = null
        }
    }

    private fun freshCard(cardId: String): CardData? =
        IslandState.state.value.cards.firstOrNull { it.id == cardId }

    private fun notifAction(
        card: CardData, kinds: Set<ActionMatch.Kind>
    ): CardAction? = card.actions.firstOrNull {
        ActionMatch.classify(it.label, it.semanticAction, it.iconName) in kinds
    }

    /**
     * One tap, one chain: try routes in order, confirming after
     * each before falling through. Never fire two routes blindly.
     */
    fun tap(
        context: Context, card: CardData,
        control: CallControlLogic.Control
    ) {
        val ctx = context.applicationContext
        appContext = ctx
        if (card.isPreview) {
            IslandState.setExpanded(false)
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (control in pending) return
        if (now - (lastTapAt[control] ?: 0L) < 800L) return
        lastTapAt[control] = now
        startPolling()

        val stateKey = card.extra["callState"] ?: "ongoing"
        val pkgClass = CallControlLogic.pkgClass(card.packageName)
        val am = audio(ctx)
        val mode = am?.mode ?: AudioManager.MODE_NORMAL
        val modeInCall = mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION
        val svc = IslandInCallService.instance
        val matched = svc?.matchedCall(stateKey)
        val hasNotif = notifKindsFor(control, card).let { kinds ->
            notifAction(card, kinds) != null
        }
        val routes = CallControlLogic.routes(
            control = control, pkgClass = pkgClass, state = stateKey,
            hasNotifAction = hasNotif,
            companionBound = matched != null,
            companionCapHold = svc?.capHold(matched) == true,
            answerPermGranted = ctx.checkSelfPermission(
                Manifest.permission.ANSWER_PHONE_CALLS
            ) == PackageManager.PERMISSION_GRANTED,
            shizukuReady = ShizukuHelper.isReady(),
            audioModeInCall = modeInCall,
            audioMode = mode,
            a11yBound = ExpressiveIslandAccessibilityService.isBound()
        )
        // Targets are read from the system, not remembered.
        val targetMute = if (
            pkgClass == CallControlLogic.PkgClass.PSTN
        ) {
            val dialerMuted = ExpressiveIslandAccessibilityService
                .instance?.callAppControlState(
                    card.packageName, speaker = false
                )
            !(dialerMuted ?: micMuted(ctx))
        } else !micMuted(ctx)
        val targetSpeaker = !speakerOn(ctx)
        if (control == CallControlLogic.Control.SPEAKER &&
            stateKey == "outgoing"
        ) {
            // Queue only across outgoing->ongoing, once (QA fix:
            // setting it on every tap looped fail->refresh->tap).
            desiredSpeaker = targetSpeaker
        }
        val notifHoldingNow = CallControlLogic.notifHolding(
            card.actions.map { it.label }
        )
        val targetHold = when {
            matched != null -> matched.state != Call.STATE_HOLDING
            notifHoldingNow != null -> !notifHoldingNow
            else -> true
        }
        DiagLog.log(
            DiagLog.STATE,
            "callDiag event=tap control=${control.name.lowercase()} " +
                "routes=$routes pkg=${card.packageName} mode=$mode " +
                "state=$stateKey"
        )
        if (routes.isEmpty()) {
            clearOptimistic(control)
            fail(ctx, card, control, "no-route")
            return
        }
        pending += control
        // Instant optimistic reflection before any route fires.
        when (control) {
            CallControlLogic.Control.MUTE ->
                optimisticMute = targetMute
            CallControlLogic.Control.SPEAKER ->
                optimisticSpeaker = targetSpeaker
            CallControlLogic.Control.HOLD ->
                optimisticHolding = targetHold
            CallControlLogic.Control.ANSWER -> {
                optimisticCardId = card.id
                optimisticCallState = "ongoing"
            }
            CallControlLogic.Control.DECLINE,
            CallControlLogic.Control.END -> {
                optimisticCardId = card.id
                optimisticCallState = "ending"
                IslandState.setExpanded(false)
            }
            CallControlLogic.Control.VIDEO -> Unit
        }
        refresh()

        fun confirmed(): Boolean {
            val current = freshCard(card.id)
            return when (control) {
                // QA v4.2.6: audio mode alone never confirms an
                // answer (mode may already be in-call while ringing,
                // which would skip the fallback routes).
                CallControlLogic.Control.ANSWER ->
                    current == null ||
                        current.extra["callState"] in
                        setOf("ongoing", "outgoing") ||
                        matched?.state == Call.STATE_ACTIVE
                CallControlLogic.Control.DECLINE,
                CallControlLogic.Control.END -> current == null
                CallControlLogic.Control.MUTE -> {
                    val companionTruth = IslandInCallService.instance
                        ?.companionMuted()
                    val dialerTruth = ExpressiveIslandAccessibilityService
                        .instance?.callAppControlState(
                            card.packageName, speaker = false
                        )
                    companionTruth == targetMute ||
                        dialerTruth == targetMute ||
                        (hasNotif && current != null &&
                            (notifAction(
                                current, setOf(ActionMatch.Kind.UNMUTE)
                            ) != null) == targetMute) ||
                        // AudioManager flag only counts for VoIP,
                        // never PSTN (owner false-positive proof).
                        (pkgClass != CallControlLogic.PkgClass.PSTN &&
                            micMuted(ctx) == targetMute)
                }
                CallControlLogic.Control.SPEAKER ->
                    speakerOn(ctx) == targetSpeaker ||
                        ExpressiveIslandAccessibilityService.instance
                            ?.callAppControlState(
                                card.packageName, speaker = true
                            ) == targetSpeaker
                CallControlLogic.Control.HOLD ->
                    CallControlLogic.holdConfirmed(
                        companionHolding = matched?.let {
                            it.state == Call.STATE_HOLDING
                        },
                        notifHolding = current?.let {
                            CallControlLogic.notifHolding(
                                it.actions.map { a -> a.label }
                            )
                        },
                        targetHold = targetHold
                    )
                CallControlLogic.Control.VIDEO -> current == null ||
                    current.extra["callState"] == "ongoing"
            }
        }

        fun attempt(index: Int) {
            if (index >= routes.size) {
                pending -= control
                clearOptimistic(control)
                fail(ctx, card, control, "chain-exhausted")
                refresh()
                return
            }
            val route = routes[index]
            val startedAt = SystemClock.elapsedRealtime()
            val fired = try {
                fireRoute(
                    ctx, card, control, route,
                    targetMute, targetSpeaker, targetHold
                )
            } catch (e: Exception) {
                DiagLog.log(
                    DiagLog.STATE,
                    "callDiag event=fail control=${control.name.lowercase()} " +
                        "route=$route result=exception:${e.javaClass.simpleName}"
                )
                false
            }
            if (!fired) {
                attempt(index + 1)
                return
            }
            val timeout = when {
                // Notification-action mute/speaker (WhatsApp):
                // repost confirmation can lag; wait before any
                // fallback route fires (v4.2.22).
                route == "N" && control in setOf(
                    CallControlLogic.Control.MUTE,
                    CallControlLogic.Control.SPEAKER
                ) -> 3_000L
                else -> when (route) {
                // Route flips take 1-3s on ColorOS; 800ms cancelled
                // our own request before it could land.
                "A" -> 3_000L
                "C", "D" -> 2_500L
                "T", "S" -> 2_500L
                else -> 1_500L
                }
            }
            fun check() {
                val elapsed = SystemClock.elapsedRealtime() - startedAt
                when {
                    confirmed() -> {
                        pending -= control
                        clearOptimistic(control)
                        DiagLog.log(
                            DiagLog.STATE,
                            "callDiag event=confirm " +
                                "control=${control.name.lowercase()} " +
                                "route=$route result=ok ms=$elapsed " +
                                "pkg=${card.packageName} mode=${audio(ctx)?.mode}"
                        )
                        refresh()
                    }
                    elapsed >= timeout -> {
                        DiagLog.log(
                            DiagLog.STATE,
                            "callDiag event=fail " +
                                "control=${control.name.lowercase()} " +
                                "route=$route result=timeout ms=$elapsed"
                        )
                        if (control == CallControlLogic.Control.SPEAKER &&
                            route == "A" && Build.VERSION.SDK_INT >= 31 &&
                            !lastSpeakerAccepted
                        ) {
                            try {
                                audio(ctx)?.clearCommunicationDevice()
                            } catch (e: Exception) { }
                            weSetSpeakerDevice = false
                        }
                        attempt(index + 1)
                    }
                    else -> handler.postDelayed({ check() }, 50L)
                }
            }
            handler.post { check() }
        }
        attempt(0)
    }

    private fun notifKindsFor(
        control: CallControlLogic.Control, card: CardData
    ): Set<ActionMatch.Kind> = when (control) {
        CallControlLogic.Control.ANSWER -> setOf(ActionMatch.Kind.ANSWER)
        CallControlLogic.Control.DECLINE ->
            setOf(ActionMatch.Kind.DECLINE, ActionMatch.Kind.HANGUP)
        CallControlLogic.Control.END ->
            setOf(
                ActionMatch.Kind.HANGUP, ActionMatch.Kind.DECLINE,
                ActionMatch.Kind.EXIT, ActionMatch.Kind.STOP
            )
        CallControlLogic.Control.MUTE ->
            setOf(ActionMatch.Kind.MUTE, ActionMatch.Kind.UNMUTE)
        CallControlLogic.Control.SPEAKER -> setOf(ActionMatch.Kind.SPEAKER)
        CallControlLogic.Control.HOLD -> setOf(ActionMatch.Kind.HOLD)
        CallControlLogic.Control.VIDEO -> setOf(ActionMatch.Kind.VIDEO)
    }

    private fun fireRoute(
        ctx: Context, card: CardData,
        control: CallControlLogic.Control, route: String,
        targetMute: Boolean, targetSpeaker: Boolean, targetHold: Boolean
    ): Boolean {
        val current = freshCard(card.id) ?: card
        return when (route) {
            "N" -> {
                val kinds = when (control) {
                    CallControlLogic.Control.MUTE ->
                        if (targetMute) setOf(ActionMatch.Kind.MUTE)
                        else setOf(ActionMatch.Kind.UNMUTE)
                    else -> notifKindsFor(control, current)
                }
                val action = notifAction(current, kinds) ?: return false
                fireAction(ctx, action, card.id)
            }
            "D" -> {
                val svc = ExpressiveIslandAccessibilityService.instance
                    ?: return false
                when (control) {
                    CallControlLogic.Control.SPEAKER ->
                        svc.clickCallAppControl(
                            current.packageName, speaker = true
                        )
                    CallControlLogic.Control.MUTE ->
                        svc.clickCallAppControl(
                            current.packageName, speaker = false
                        )
                    else -> false
                }
            }
            "C" -> fireCompanion(
                current, control, targetMute, targetSpeaker, targetHold
            )
            "A" -> fireAudio(ctx, control, targetMute, targetSpeaker)
            "T" -> fireTelecom(ctx, current, control)
            "S" -> fireShellTelecom(ctx, control)
            else -> false
        }
    }

    private fun fireCompanion(
        card: CardData, control: CallControlLogic.Control,
        targetMute: Boolean, targetSpeaker: Boolean, targetHold: Boolean
    ): Boolean {
        val svc = IslandInCallService.instance ?: return false
        val stateKey = card.extra["callState"] ?: "ongoing"
        val call = svc.matchedCall(stateKey) ?: return false
        return try {
            when (control) {
                CallControlLogic.Control.ANSWER -> {
                    call.answer(0); true
                }
                CallControlLogic.Control.DECLINE -> {
                    call.reject(false, null); true
                }
                CallControlLogic.Control.END -> {
                    call.disconnect(); true
                }
                CallControlLogic.Control.HOLD -> {
                    if (!svc.capHold(call)) return false
                    if (targetHold) call.hold() else call.unhold()
                    true
                }
                CallControlLogic.Control.MUTE -> {
                    svc.setMuted(targetMute)
                    if (targetMute) weSetMute = true
                    true
                }
                CallControlLogic.Control.SPEAKER ->
                    svc.setRouteSpeaker(targetSpeaker)
                CallControlLogic.Control.VIDEO -> false
            }
        } catch (e: Exception) { false }
    }

    @Suppress("DEPRECATION")
    private fun fireAudio(
        ctx: Context, control: CallControlLogic.Control,
        targetMute: Boolean, targetSpeaker: Boolean
    ): Boolean {
        val am = audio(ctx) ?: return false
        return try {
            when (control) {
                CallControlLogic.Control.MUTE -> {
                    am.isMicrophoneMute = targetMute
                    if (targetMute) weSetMute = true
                    else if (weSetMute) weSetMute = false
                    true
                }
                CallControlLogic.Control.SPEAKER -> {
                    var accepted = false
                    if (Build.VERSION.SDK_INT >= 31) {
                        if (targetSpeaker) {
                            val speaker = am.availableCommunicationDevices
                                .firstOrNull {
                                    it.type ==
                                        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                                }
                            if (speaker != null) {
                                accepted = am.setCommunicationDevice(speaker)
                                if (accepted) weSetSpeakerDevice = true
                            }
                        } else {
                            am.clearCommunicationDevice()
                            weSetSpeakerDevice = false
                            accepted = true
                            // Only name earpiece when no headset route
                            // exists — never yank a headset call.
                            val btOrWired = am.availableCommunicationDevices
                                .any {
                                    it.type in setOf(
                                        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                                        AudioDeviceInfo.TYPE_BLE_HEADSET,
                                        AudioDeviceInfo.TYPE_WIRED_HEADSET,
                                        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                                        AudioDeviceInfo.TYPE_USB_HEADSET
                                    )
                                }
                            if (CallControlLogic.speakerOff(btOrWired) ==
                                CallControlLogic.SpeakerOff.EARPIECE_ALLOWED &&
                                speakerOn(ctx)
                            ) {
                                val earpiece =
                                    am.availableCommunicationDevices
                                        .firstOrNull {
                                            it.type == AudioDeviceInfo
                                                .TYPE_BUILTIN_EARPIECE
                                        }
                                if (earpiece != null &&
                                    am.setCommunicationDevice(earpiece)
                                ) {
                                    // QA v4.2.6: we own this
                                    // request; cleanup must clear it.
                                    weSetSpeakerDevice = true
                                }
                            }
                        }
                    }
                    // Legacy write too: many apps still use it and
                    // ColorOS dialer honours it in some modes.
                    try { am.isSpeakerphoneOn = targetSpeaker } catch (e: Exception) { }
                    lastSpeakerAccepted = accepted
                    DiagLog.log(
                        DiagLog.STATE,
                        "callDiag speaker fireAudio target=$targetSpeaker " +
                            "accepted=$accepted mode=${am.mode} " +
                            "commType=${communicationDeviceType(am)} " +
                            "legacy=${try { am.isSpeakerphoneOn } catch (e: Exception) { false }}"
                    )
                    true
                }
                else -> false
            }
        } catch (e: Exception) { false }
    }

    @Suppress("DEPRECATION")
    private fun fireTelecom(
        ctx: Context, card: CardData,
        control: CallControlLogic.Control
    ): Boolean {
        if (ctx.checkSelfPermission(
                Manifest.permission.ANSWER_PHONE_CALLS
            ) != PackageManager.PERMISSION_GRANTED
        ) return false
        val tm = ctx.getSystemService(TelecomManager::class.java)
            ?: return false
        return try {
            when (control) {
                CallControlLogic.Control.ANSWER -> {
                    tm.acceptRingingCall(); true
                }
                CallControlLogic.Control.DECLINE -> {
                    val hasActive = callCards().any {
                        it.id != card.id &&
                            it.extra["callState"] == "ongoing"
                    }
                    if (!CallControlLogic.declineViaTelecomAllowed(
                            card.extra["callState"] ?: "", hasActive
                        )
                    ) return false
                    tm.endCall()
                }
                CallControlLogic.Control.END -> tm.endCall()
                else -> false
            }
        } catch (e: Exception) { false }
    }

    /** Privileged shell Telecom (self-managed VoIP attempt). */
    private fun fireShellTelecom(
        ctx: Context, control: CallControlLogic.Control
    ): Boolean {
        if (!ShizukuHelper.isReady()) return false
        val action = when (control) {
            CallControlLogic.Control.ANSWER -> "answer"
            CallControlLogic.Control.DECLINE,
            CallControlLogic.Control.END -> "end"
            else -> return false
        }
        Thread {
            val out = ShizukuHelper.withService(ctx, 4_000) {
                it.callControl(action)
            }
            DiagLog.log(
                DiagLog.STATE,
                "callDiag event=shell control=${control.name.lowercase()} " +
                    "result=${out ?: "none"}"
            )
        }.start()
        return true
    }

    private fun fail(
        ctx: Context, card: CardData,
        control: CallControlLogic.Control, reason: String
    ) {
        if (control == CallControlLogic.Control.SPEAKER) {
            desiredSpeaker = null
        }
        if (control == CallControlLogic.Control.DECLINE ||
            control == CallControlLogic.Control.END ||
            control == CallControlLogic.Control.ANSWER
        ) {
            // Proven failure: undo the optimistic collapse/state.
            IslandState.setExpanded(true)
        }
        DiagLog.log(
            DiagLog.STATE,
            "callDiag event=dead control=${control.name.lowercase()} " +
                "reason=$reason pkg=${card.packageName}"
        )
        when (control) {
            CallControlLogic.Control.MUTE,
            CallControlLogic.Control.SPEAKER,
            CallControlLogic.Control.HOLD -> {
                val mode = audio(ctx)?.mode ?: AudioManager.MODE_NORMAL
                deadKeys += CallControlLogic.deadKey(
                    card.packageName, mode,
                    card.extra["callState"] ?: "ongoing", control
                )
                Toast.makeText(
                    ctx,
                    when (control) {
                        CallControlLogic.Control.MUTE -> "Couldn't mute"
                        CallControlLogic.Control.SPEAKER ->
                            "Couldn't change speaker"
                        else -> "Couldn't hold"
                    },
                    Toast.LENGTH_SHORT
                ).show()
            }
            CallControlLogic.Control.ANSWER -> {
                Toast.makeText(
                    ctx, "Couldn't answer — opening Phone",
                    Toast.LENGTH_SHORT
                ).show()
                fireContentIntent(ctx, card, "call_answer_fallback")
            }
            CallControlLogic.Control.DECLINE,
            CallControlLogic.Control.END -> {
                Toast.makeText(
                    ctx, "Couldn't end — opening Phone",
                    Toast.LENGTH_SHORT
                ).show()
                fireContentIntent(ctx, card, "call_end_fallback")
            }
            CallControlLogic.Control.VIDEO -> {
                Toast.makeText(
                    ctx, "Couldn't open video", Toast.LENGTH_SHORT
                ).show()
            }
        }
        refresh()
    }
}
