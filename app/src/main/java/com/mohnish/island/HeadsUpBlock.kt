package com.mohnish.island

import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast

/**
 * Hide phone banners: Settings.Global heads_up_notifications_enabled=0.
 * Owner-proven 2026-12-15: ColorOS DOES obey it — the bug was
 * persistence across reboot (banner returned after restart, toggling
 * with Shizuku stopped it again). So v4.2.2 is reapply-everywhere:
 *  - Shizuku used ONCE to self-grant WRITE_SECURE_SETTINGS
 *    (`pm grant ...`), which persists across reboot, making every
 *    later reapply independent of Shizuku running.
 *  - Reapply (verify + rewrite if reset) at every anchor: boot,
 *    foreground-service start, accessibility bind, notification
 *    listener connect, Shizuku binder-received, app open, heartbeat/
 *    watchdog, drift observer, periodic service verify.
 *  - Restore ONLY on explicit toggle/master/notifications OFF —
 *    never on boot or service restart.
 * Channel-importance downgrade deliberately NOT shipped (owner
 * correction: simpler reapply wins; per-app Banner-off guidance in
 * Help/Notifications is the fallback). Status names the mechanism
 * and "Blocked" requires readback 0 — never claimed unverified.
 */
object HeadsUpBlock {
    const val KEY = "heads_up_notifications_enabled"
    const val GRANT_COMMAND =
        "adb shell pm grant com.mohnish.island " +
            "android.permission.WRITE_SECURE_SETTINGS"
    const val RESTORE_COMMAND =
        "adb shell settings put global heads_up_notifications_enabled 1"
    private const val SELF_GRANT_COMMAND =
        "pm grant com.mohnish.island android.permission.WRITE_SECURE_SETTINGS"

    @Volatile private var applying = false
    @Volatile private var lastAttemptMs = 0L
    @Volatile private var lastResult: String? = null
    @Volatile private var lastMechanism: String? = null
    private var observerRegistered = false

    fun current(context: Context): Int? = try {
        Settings.Global.getString(context.contentResolver, KEY)?.toIntOrNull()
    } catch (e: Exception) {
        null
    }

    fun hasGrant(context: Context): Boolean =
        context.checkSelfPermission(
            android.Manifest.permission.WRITE_SECURE_SETTINGS
        ) == PackageManager.PERMISSION_GRANTED

    fun mechanismAvailable(context: Context): Boolean =
        hasGrant(context) || ShizukuHelper.isReady()

    fun desired(): Boolean = HeadsUpLogic.desired(
        Prefs.masterEnabled, Prefs.notificationsEnabled, Prefs.blockAndroidBanner
    )

    /** Honest, mechanism-named status. */
    fun status(context: Context): String {
        val cur = current(context)
        return when {
            applying -> "Applying…"
            cur == 0 && Prefs.headsUpAppliedByUs ->
                "Blocked · phone setting" +
                    if (hasGrant(context)) "" else " · grant pending"
            cur == 0 -> "Already blocked by system setting"
            !desired() -> "Off"
            lastResult == "failed" && mechanismAvailable(context) ->
                "Couldn't apply — tap to retry"
            mechanismAvailable(context) -> "Not blocked — tap to apply"
            ShizukuHelper.isRunning() -> "Needs Shizuku permission"
            else -> "Needs Shizuku running"
        }
    }

    fun isBlocked(context: Context): Boolean = current(context) == 0

    /**
     * App-open anchor. Reapply-only: if desired, verify+rewrite;
     * if not desired, do nothing here (restore is explicit-toggle
     * only, never a side effect of starting).
     */
    fun onAppStart(context: Context) =
        LaunchGuard.run("headsup-onAppStart") { onAppStartInternal(context) }

    private fun onAppStartInternal(context: Context) {
        val app = context.applicationContext
        Prefs.init(app)
        DiagLog.init(app)
        registerDriftObserver(app)
        // The ONLY HeadsUp hook registration site (v4.2.7).
        ShizukuHelper.addBinderReceivedHook(app, "headsup") {
            reapply(app, "shizuku-binder", force = true)
        }
        val firstApply = !Prefs.blockAndroidBannerSet && Prefs.setupComplete
        DiagLog.log(
            DiagLog.NOTIF,
            "headsUp start desired=${desired()} applied=${Prefs.headsUpAppliedByUs} " +
                "current=${current(app)} grant=${hasGrant(app)} " +
                "shizuku=${ShizukuHelper.isReady()}"
        )
        if (desired()) {
            reconcile(app, "app-start", toastOnApply = firstApply, reapplyOnly = true)
        }
    }

    /**
     * Reapply anchor for boot / service / accessibility / listener /
     * heartbeat / watchdog / resume. Verify current value; rewrite
     * only if reset. NEVER restores.
     */
    fun reapply(context: Context, reason: String, force: Boolean = false) =
        LaunchGuard.run("headsup-reapply-$reason") {
            reapplyInternal(context, reason, force)
        }

    private fun reapplyInternal(
        context: Context, reason: String, force: Boolean
    ) {
        val app = context.applicationContext
        Prefs.init(app)
        DiagLog.init(app)
        registerDriftObserver(app)
        // v4.2.7: NO hook registration here. reapply() is an
        // anchor action, not a registration site; registering a
        // hook whose body is reapply() itself was half of the
        // v4.2.6 infinite-recursion launch crash. Registration
        // lives only in onAppStart (key "headsup").
        if (!desired()) {
            DiagLog.log(
                DiagLog.NOTIF,
                "headsUp reapply anchor=$reason skipped desired=false " +
                    "current=${current(app)} (restore is explicit-toggle only)"
            )
            return
        }
        val cur = current(app)
        val decision = HeadsUpLogic.reconcileDecision(
            desired = true,
            appliedByUs = Prefs.headsUpAppliedByUs,
            current = cur,
            mechanismAvailable = mechanismAvailable(app),
            msSinceLastAttempt = System.currentTimeMillis() - lastAttemptMs,
            throttleMs = 60_000L,
            force = force || cur != 0
        )
        DiagLog.log(
            DiagLog.NOTIF,
            "headsUp reapply anchor=$reason current=$cur decision=$decision " +
                "grant=${hasGrant(app)} shizuku=${ShizukuHelper.isReady()}"
        )
        if (decision == HeadsUpLogic.Reconcile.APPLY ||
            decision == HeadsUpLogic.Reconcile.DRIFT_REPAIR ||
            // Already 0 but no grant yet: still reconcile once so the
            // self-grant lands and post-reboot reapply is independent.
            (cur == 0 && !hasGrant(app) && ShizukuHelper.isReady())
        ) {
            reconcile(app, reason, reapplyOnly = true)
        }
    }

    private fun registerDriftObserver(app: Context) {
        if (observerRegistered) return
        observerRegistered = true
        try {
            val uri: Uri = Settings.Global.getUriFor(KEY)
            app.contentResolver.registerContentObserver(
                uri, false,
                object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) {
                        val cur = current(app)
                        DiagLog.log(
                            DiagLog.NOTIF,
                            "headsUp drift observed current=$cur desired=${desired()}"
                        )
                        if (desired() && cur != 0) {
                            reapply(app, "drift", force = true)
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            observerRegistered = false
            DiagLog.log(
                DiagLog.NOTIF,
                "headsUp drift observer FAILED ${t.javaClass.simpleName}"
            )
        }
    }

    /**
     * Full reconcile. [reapplyOnly]=true for anchors (apply side
     * only); explicit toggle/master/notifications changes pass
     * false so OFF restores.
     */
    fun reconcile(
        context: Context,
        reason: String,
        userInitiated: Boolean = false,
        toastOnApply: Boolean = false,
        reapplyOnly: Boolean = false,
        onDone: ((String) -> Unit)? = null
    ) {
        val app = context.applicationContext
        Prefs.init(app)
        DiagLog.init(app)
        Thread {
            applying = true
            lastAttemptMs = System.currentTimeMillis()
            val result = try {
                reconcileBlocking(app, reason, reapplyOnly)
            } catch (e: Exception) {
                DiagLog.log(
                    DiagLog.NOTIF,
                    "headsUp reconcile FAILED reason=$reason ${e.javaClass.simpleName}"
                )
                "failed"
            } finally {
                applying = false
            }
            lastResult = result
            Handler(Looper.getMainLooper()).post {
                when {
                    toastOnApply && result == "applied" -> Toast.makeText(
                        app,
                        "Android banner blocked — notifications in island only. " +
                            "Undo in Notifications.",
                        Toast.LENGTH_LONG
                    ).show()
                    userInitiated && result == "applied" -> Toast.makeText(
                        app, "Phone banners hidden", Toast.LENGTH_SHORT
                    ).show()
                    userInitiated && result == "restored" -> Toast.makeText(
                        app, "Phone banners back on", Toast.LENGTH_SHORT
                    ).show()
                    userInitiated && result == "no_mechanism" -> Toast.makeText(
                        app,
                        "Needs Shizuku running or the one-time grant below",
                        Toast.LENGTH_LONG
                    ).show()
                    userInitiated && result == "failed" -> Toast.makeText(
                        app, "Could not change phone banners", Toast.LENGTH_LONG
                    ).show()
                }
                onDone?.invoke(status(app))
            }
        }.start()
    }

    private fun reconcileBlocking(
        context: Context, reason: String, reapplyOnly: Boolean
    ): String {
        val want = desired()
        val cur = current(context)
        DiagLog.log(
            DiagLog.NOTIF,
            "headsUp reconcile reason=$reason desired=$want current=$cur " +
                "appliedByUs=${Prefs.headsUpAppliedByUs} reapplyOnly=$reapplyOnly " +
                "grant=${hasGrant(context)} shizuku=${ShizukuHelper.isReady()}"
        )
        if (want) {
            // Self-grant first (once, persists): after this, reapply
            // after reboot needs no Shizuku at all.
            ensureSelfGrant(context)
            return applyBlocking(context, current(context))
        }
        if (reapplyOnly) {
            DiagLog.log(
                DiagLog.NOTIF,
                "headsUp restore skipped at anchor reason=$reason " +
                    "(explicit toggle only)"
            )
            return "skipped"
        }
        return restoreBlocking(context, cur)
    }

    /** One-time Shizuku self-grant of WRITE_SECURE_SETTINGS. */
    private fun ensureSelfGrant(context: Context): Boolean {
        if (hasGrant(context)) return true
        if (!ShizukuHelper.isReady()) {
            DiagLog.log(
                DiagLog.NOTIF,
                "headsUp self-grant deferred: shizuku not ready"
            )
            return false
        }
        val out = ShizukuHelper.exec(context, SELF_GRANT_COMMAND)
        val granted = hasGrant(context)
        DiagLog.log(
            DiagLog.NOTIF,
            "headsUp self-grant exec result=${out?.trim()?.take(160)} granted=$granted"
        )
        return granted
    }

    private fun applyBlocking(context: Context, cur: Int?): String {
        return when (HeadsUpLogic.applyDecision(cur, Prefs.headsUpAppliedByUs)) {
            HeadsUpLogic.Apply.ALREADY_OURS -> {
                DiagLog.log(
                    DiagLog.NOTIF,
                    "headsUp already blocked by us readback=0 grant=${hasGrant(context)}"
                )
                "already"
            }
            HeadsUpLogic.Apply.EXTERNALLY_BLOCKED -> {
                // Claim it only if toggle is ON and we can maintain it:
                // recording appliedByUs lets anchors repair drift and
                // explicit OFF restore. Original value unknown -> 1.
                if (!Prefs.headsUpAppliedByUs) {
                    Prefs.headsUpOriginalPresent = true
                    Prefs.headsUpOriginalValue = 1
                    Prefs.headsUpAppliedByUs = true
                }
                DiagLog.log(
                    DiagLog.NOTIF,
                    "headsUp blocked externally; adopted for drift repair"
                )
                "already"
            }
            HeadsUpLogic.Apply.WRITE_ZERO -> {
                if (!mechanismAvailable(context)) {
                    DiagLog.log(DiagLog.NOTIF, "headsUp desired but no mechanism (grant/shizuku)")
                    return "no_mechanism"
                }
                if (!Prefs.headsUpAppliedByUs) {
                    Prefs.headsUpOriginalPresent = cur != null
                    Prefs.headsUpOriginalValue = cur ?: 1
                }
                val mech = writeValue(context, 0)
                lastMechanism = mech
                var readback = current(context)
                if (readback != 0) {
                    try { Thread.sleep(300) } catch (e: Exception) {}
                    readback = current(context)
                }
                DiagLog.log(
                    DiagLog.NOTIF,
                    "headsUp apply mechanism=$mech readback=$readback " +
                        "grant=${hasGrant(context)}"
                )
                if (readback == 0) {
                    Prefs.headsUpAppliedByUs = true
                    "applied"
                } else {
                    "failed"
                }
            }
        }
    }

    private fun restoreBlocking(context: Context, cur: Int?): String {
        return when (HeadsUpLogic.restoreDecision(cur, Prefs.headsUpAppliedByUs)) {
            HeadsUpLogic.Restore.NOT_OURS -> {
                DiagLog.log(DiagLog.NOTIF, "headsUp restore skipped: not applied by us")
                "not_ours"
            }
            HeadsUpLogic.Restore.CHANGED_UNDER_US -> {
                DiagLog.log(
                    DiagLog.NOTIF,
                    "headsUp restore skipped: value changed under us current=$cur"
                )
                Prefs.headsUpAppliedByUs = false
                "changed"
            }
            HeadsUpLogic.Restore.RESTORE_ORIGINAL -> {
                ensureSelfGrant(context)
                if (!mechanismAvailable(context)) {
                    DiagLog.log(DiagLog.NOTIF, "headsUp restore desired but no mechanism")
                    return "no_mechanism"
                }
                val mech = if (Prefs.headsUpOriginalPresent) {
                    writeValue(context, Prefs.headsUpOriginalValue)
                } else {
                    deleteValue(context)
                }
                lastMechanism = mech
                var readback = current(context)
                var ok = if (Prefs.headsUpOriginalPresent) {
                    readback == Prefs.headsUpOriginalValue
                } else {
                    readback == null
                }
                if (!ok) {
                    try { Thread.sleep(300) } catch (e: Exception) {}
                    readback = current(context)
                    ok = if (Prefs.headsUpOriginalPresent) {
                        readback == Prefs.headsUpOriginalValue
                    } else readback == null
                }
                DiagLog.log(
                    DiagLog.NOTIF,
                    "headsUp restore mechanism=$mech readback=$readback ok=$ok"
                )
                if (ok) {
                    Prefs.headsUpAppliedByUs = false
                    "restored"
                } else {
                    "failed"
                }
            }
        }
    }

    /** Direct grant write preferred; Shizuku shell fallback. */
    private fun writeValue(context: Context, value: Int): String {
        if (hasGrant(context)) {
            try {
                Settings.Global.putInt(context.contentResolver, KEY, value)
                return "grant"
            } catch (e: Exception) {
                DiagLog.log(
                    DiagLog.NOTIF,
                    "headsUp grant write failed ${e.javaClass.simpleName}; trying shizuku"
                )
            }
        }
        if (ShizukuHelper.isReady()) {
            val out = ShizukuHelper.exec(context, "settings put global $KEY $value")
            DiagLog.log(
                DiagLog.NOTIF,
                "headsUp exec put value=$value result=${out?.trim()?.take(160)}"
            )
            return if (out != null) "shizuku" else "shizuku-bind-failed"
        }
        return "none"
    }

    private fun deleteValue(context: Context): String {
        if (hasGrant(context)) {
            try {
                Settings.Global.putString(context.contentResolver, KEY, null)
                return "grant"
            } catch (e: Exception) {
                DiagLog.log(
                    DiagLog.NOTIF,
                    "headsUp grant delete failed ${e.javaClass.simpleName}; trying shizuku"
                )
            }
        }
        if (ShizukuHelper.isReady()) {
            val out = ShizukuHelper.exec(context, "settings delete global $KEY")
            DiagLog.log(
                DiagLog.NOTIF,
                "headsUp exec delete result=${out?.trim()?.take(160)}"
            )
            return if (out != null) "shizuku" else "shizuku-bind-failed"
        }
        return "none"
    }
}
