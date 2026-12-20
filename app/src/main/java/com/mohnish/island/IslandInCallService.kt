package com.mohnish.island

import android.os.Build
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService

/**
 * Non-UI companion InCallService (FIX426-B §2.3): bound alongside
 * the dialer via the Shizuku-shell companion override, never the
 * default dialer. Gives real Call objects (answer/reject/
 * disconnect/hold/unhold/mute/audio route) with system readback.
 * Privacy: handle/caller name are NEVER read — state, capabilities,
 * endpoint type and muted only.
 */
class IslandInCallService : InCallService() {

    override fun onCreate() {
        super.onCreate()
        instance = this
        DiagLog.log(DiagLog.STATE, "callDiag companion bound")
        CallControlHub.onCompanionChanged()
    }

    override fun onDestroy() {
        endpoints = emptyList(); currentEndpointType = -1
        endpointTypes = emptyList()
        if (instance === this) instance = null
        DiagLog.log(DiagLog.STATE, "callDiag companion unbound")
        CallControlHub.onCompanionChanged()
        super.onDestroy()
    }

    private val callback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            safeCallback("callStateChanged") {
                DiagLog.log(
                    DiagLog.STATE,
                    "callDiag companion state=${stateName(state)} " +
                        "caps=${call.details?.callCapabilities ?: 0}"
                )
                CallControlHub.onCompanionChanged()
            }
        }

        override fun onDetailsChanged(call: Call, details: Call.Details) {
            safeCallback("callDetailsChanged") {
                CallControlHub.onCompanionChanged()
            }
        }
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        safeCallback("callAdded") {
            try { call.registerCallback(callback) } catch (e: Exception) { }
            DiagLog.log(
                DiagLog.STATE,
                "callDiag companion callAdded state=${stateName(call.state)} " +
                    "caps=${call.details?.callCapabilities ?: 0} " +
                    "count=${calls.size}"
            )
            CallControlHub.onCompanionChanged()
        }
    }

    override fun onCallRemoved(call: Call) {
        safeCallback("callRemoved") {
            if (calls.size <= 1) {
                endpoints = emptyList(); currentEndpointType = -1
                endpointTypes = emptyList()
            }
            try { call.unregisterCallback(callback) } catch (e: Exception) { }
            DiagLog.log(DiagLog.STATE, "callDiag companion callRemoved")
        }
        super.onCallRemoved(call)
        safeCallback("callRemovedHub") {
            CallControlHub.onCompanionChanged()
        }
    }

    @Deprecated("Deprecated in API 34; kept as readback fallback")
    override fun onCallAudioStateChanged(audioState: CallAudioState) {
        safeCallback("callAudioState") {
            CallControlHub.onCompanionChanged()
        }
    }

    override fun onAvailableCallEndpointsChanged(
        availableEndpoints: MutableList<android.telecom.CallEndpoint>
    ) {
        safeCallback("callEndpoints") {
            if (Build.VERSION.SDK_INT >= 34) {
                endpointTypes = availableEndpoints.map { it.endpointType }
                endpoints = availableEndpoints.toList()
            }
            CallControlHub.onCompanionChanged()
        }
    }

    override fun onCallEndpointChanged(
        endpoint: android.telecom.CallEndpoint
    ) {
        safeCallback("callEndpoint") {
            if (Build.VERSION.SDK_INT >= 34) {
                currentEndpointType = endpoint.endpointType
            }
            CallControlHub.onCompanionChanged()
        }
    }

    fun stateName(state: Int): String = when (state) {
        Call.STATE_NEW -> "NEW"
        Call.STATE_DIALING -> "DIALING"
        Call.STATE_RINGING -> "RINGING"
        Call.STATE_HOLDING -> "HOLDING"
        Call.STATE_ACTIVE -> "ACTIVE"
        Call.STATE_DISCONNECTED -> "DISCONNECTED"
        Call.STATE_SELECT_PHONE_ACCOUNT -> "SELECT_PHONE_ACCOUNT"
        Call.STATE_CONNECTING -> "CONNECTING"
        Call.STATE_DISCONNECTING -> "DISCONNECTING"
        Call.STATE_PULLING_CALL -> "PULLING_CALL"
        else -> "STATE_$state"
    }

    /** The companion call matching a card state, or null if
     *  ambiguous/absent (FIX426-B §4.2). */
    fun matchedCall(cardState: String): Call? {
        val live = try {
            calls
        } catch (t: Throwable) {
            DiagLog.log(
                DiagLog.STATE,
                "callDiag matchedCall svc.calls FAILED " +
                    t.javaClass.simpleName
            )
            return null
        }.filter {
            it.state != Call.STATE_DISCONNECTED &&
                it.state != Call.STATE_DISCONNECTING
        }
        if (live.isEmpty()) return null
        if (live.size == 1) return live[0]
        fun compat(state: Int): Boolean = when (state) {
            Call.STATE_RINGING ->
                cardState == "incoming" || cardState == "screening"
            Call.STATE_DIALING, Call.STATE_CONNECTING ->
                cardState == "outgoing"
            Call.STATE_ACTIVE, Call.STATE_HOLDING ->
                cardState == "ongoing"
            else -> false
        }
        val matches = live.filter { compat(it.state) }
        return if (matches.size == 1) matches[0] else null
    }

    fun capHold(call: Call?): Boolean {
        val caps = call?.details?.callCapabilities ?: return false
        return caps and Call.Details.CAPABILITY_HOLD != 0
    }

    @Suppress("DEPRECATION")
    fun audioRoute(): Int = try {
        callAudioState?.route ?: 0
    } catch (e: Exception) { 0 }

    @Suppress("DEPRECATION")
    fun companionMuted(): Boolean? = try {
        callAudioState?.isMuted
    } catch (e: Exception) { null }

    @Suppress("DEPRECATION")
    fun setRouteSpeaker(on: Boolean): Boolean {
        // API 34+: endpoint change is the authorized route;
        // setAudioRoute is deprecated and can be ignored.
        if (Build.VERSION.SDK_INT >= 34) {
            val want = if (on) {
                android.telecom.CallEndpoint.TYPE_SPEAKER
            } else {
                android.telecom.CallEndpoint.TYPE_EARPIECE
            }
            val endpoint = endpoints.firstOrNull {
                it.endpointType == want
            }
            if (endpoint != null) {
                return try {
                    requestCallEndpointChange(
                        endpoint,
                        mainExecutor,
                        object : android.os.OutcomeReceiver<
                            Void?, android.telecom.CallEndpointException
                        > {
                            override fun onResult(result: Void?) {
                                DiagLog.log(DiagLog.STATE,
                                    "callDiag endpoint change ok on=$on")
                                CallControlHub.onCompanionChanged()
                            }
                            override fun onError(
                                error: android.telecom.CallEndpointException
                            ) {
                                DiagLog.log(DiagLog.STATE,
                                    "callDiag endpoint change FAILED " +
                                        "code=${error.code}")
                            }
                        }
                    )
                    true
                } catch (e: Exception) { false }
            }
        }
        return try {
            setAudioRoute(
                if (on) CallAudioState.ROUTE_SPEAKER
                else CallAudioState.ROUTE_WIRED_OR_EARPIECE
            )
            true
        } catch (e: Exception) { false }
    }

    companion object {
        @Volatile var instance: IslandInCallService? = null
        @Volatile var endpointTypes: List<Int> = emptyList()
        @Volatile var currentEndpointType: Int = -1
        @Volatile var endpoints:
            List<android.telecom.CallEndpoint> = emptyList()
    }
}
