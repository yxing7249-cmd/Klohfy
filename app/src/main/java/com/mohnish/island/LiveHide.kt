package com.mohnish.island

import android.content.Context
import android.provider.Settings

/**
 * Live-card hide commit + own-source gates (FIX424-LIVE-DISMISS §5).
 * The ✕ tap persists a SESSION_HIDE record FIRST (commit), then the
 * card leaves. It never cancels a notification and never stops the
 * activity. Notification-backed cards go through the listener so
 * live clearable/twins are re-read; own-source cards commit here.
 */
object LiveHide {
    @Volatile var appContext: Context? = null
        private set

    fun init(context: Context) {
        appContext = context.applicationContext
        SuppressionStore.init(context)
    }

    fun bootCount(): Int = try {
        appContext?.let {
            Settings.Global.getInt(
                it.contentResolver, Settings.Global.BOOT_COUNT
            )
        } ?: 0
    } catch (e: Exception) { 0 }

    /** Commit a live hide for [card]. Persist-before-removal. */
    fun commit(card: CardData, reason: String = "x-tap") {
        val now = System.currentTimeMillis()
        val sbnKey = card.extra["sbnKey"]
        if (!sbnKey.isNullOrEmpty()) {
            GravlNotificationListenerService.liveHideNotification(card)
            return
        }
        val session = card.extra["liveSession"]
            ?: LiveHideLogic.sessionHash(card.type.key + ":" + card.id)
        SuppressionStore.add(
            SuppressionRecord(
                key = "live:${card.type.key}",
                pkg = card.packageName ?: "",
                typeKey = card.type.key,
                fingerprint = "",
                mode = SwipeDismissLogic.DismissMode.HIDE,
                dismissedAtWallMs = now,
                postTimeMs = 0L,
                transient = false,
                kind = SuppressionKind.SESSION_HIDE,
                sessionKeyHash = session,
                stateSig = card.extra["liveState"] ?: "",
                bootCount = bootCount()
            )
        )
        DiagLog.log(
            DiagLog.NOTIF,
            "liveHide commit type=${card.type.key} " +
                "session=${session.take(12)} reason=$reason"
        )
    }

    /**
     * Own-source gate (charging/torch epoch identity).
     * Returns true if the card may show.
     */
    fun epochGate(typeKey: String, sessionHash: String): Boolean {
        val record = SuppressionStore.liveRecord(typeKey)
        val result = LiveHideLogic.epochDecision(
            record, sessionHash, bootCount()
        )
        return when (result.decision) {
            LiveHideLogic.OwnDecision.SHOW -> true
            LiveHideLogic.OwnDecision.CLEAR_AND_SHOW -> {
                SuppressionStore.clearLive(typeKey, result.reason)
                DiagLog.log(
                    DiagLog.NOTIF,
                    "liveHide resurrect type=$typeKey " +
                        "reason=${result.reason}"
                )
                true
            }
            LiveHideLogic.OwnDecision.SUPPRESS -> false
        }
    }

    /** Media gate with pause->play resurrection. */
    fun mediaGate(sessionHash: String, playing: Boolean): Boolean {
        val record = SuppressionStore.liveRecord("media")
        val result = LiveHideLogic.mediaDecision(
            record, sessionHash, playing
        )
        return when (result.decision) {
            LiveHideLogic.OwnDecision.SHOW -> true
            LiveHideLogic.OwnDecision.CLEAR_AND_SHOW -> {
                SuppressionStore.clearLive("media", result.reason)
                DiagLog.log(
                    DiagLog.NOTIF,
                    "liveHide resurrect type=media reason=${result.reason}"
                )
                true
            }
            LiveHideLogic.OwnDecision.SUPPRESS -> {
                if (result.updateAuxFlag && record != null) {
                    SuppressionStore.update(record.copy(auxFlag = true))
                    DiagLog.log(
                        DiagLog.NOTIF,
                        "liveHide aux type=media pausedSeen=true"
                    )
                }
                false
            }
        }
    }

    fun clear(typeKey: String, reason: String) =
        SuppressionStore.clearLive(typeKey, reason)
}
