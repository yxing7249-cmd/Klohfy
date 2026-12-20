package com.mohnish.island

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap

/**
 * App-uninstall live alert (v4.2.19). PACKAGE_REMOVED also fires
 * during updates (EXTRA_REPLACING) — those never alert; the
 * app-update celebration remains the update signal. A genuine
 * uninstall publishes a live card (newest-live pill priority,
 * two-step Dismiss when expanded), plays the trash animation,
 * then auto-removes. It never lingers.
 *
 * QA v4.2.19: PACKAGE_REMOVED + PACKAGE_FULLY_REMOVED both fire
 * for one uninstall — dedupe per package so only the first
 * alerts (the second used to overwrite the label with "App" and
 * restart the hold timer). The label cache is refreshed on
 * PACKAGE_ADDED so apps installed after start are named too, and
 * labels are read, never consumed.
 */
object UninstallSource {
    @Volatile private var registered = false
    private val handler = Handler(Looper.getMainLooper())
    // Labels cached while apps exist; after removal the package
    // manager can no longer name them. Names only, never logged.
    // Written from the cache-build thread + broadcasts, read on
    // the main thread.
    private val labelCache = ConcurrentHashMap<String, String>()
    // pkg -> elapsedRealtime of the alert we already published.
    private val handledAtElapsedMs = ConcurrentHashMap<String, Long>()
    // Pending auto-remove per card, so a reinstall + uninstall
    // never inherits the previous alert's timer.
    private val autoRemove = mutableMapOf<String, Runnable>()

    /** Idempotent: safe as a master off->on / service-start anchor. */
    fun start(context: Context) {
        if (registered) return
        val app = context.applicationContext
        Thread {
            try {
                val pm = app.packageManager
                pm.getInstalledApplications(0).forEach { info ->
                    labelCache[info.packageName] =
                        pm.getApplicationLabel(info).toString()
                }
            } catch (e: Exception) { /* generic title fallback */ }
        }.start()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) =
                LaunchGuard.run("uninstallReceiver") {
                    onPackageEvent(app, intent)
                }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_FULLY_REMOVED)
            addDataScheme("package")
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                app.registerReceiver(
                    receiver, filter, Context.RECEIVER_EXPORTED
                )
            } else {
                app.registerReceiver(receiver, filter)
            }
            registered = true
            DiagLog.log(DiagLog.SOURCE, "uninstall receiver registered")
        } catch (e: Exception) {
            DiagLog.log(
                DiagLog.SOURCE,
                "uninstall receiver FAILED ${e.javaClass.simpleName}"
            )
        }
    }

    private fun resolveLabel(context: Context, pkg: String): String? =
        try {
            val pm = context.packageManager
            pm.getApplicationLabel(
                pm.getApplicationInfo(pkg, 0)
            ).toString().takeIf { it.isNotBlank() }
        } catch (e: Exception) { null }

    private fun onPackageEvent(context: Context, intent: Intent) {
        val pkg = intent.data?.schemeSpecificPart ?: return
        if (intent.action == Intent.ACTION_PACKAGE_ADDED) {
            // New install (or update): name it while it exists and
            // clear any dedupe stamp so a later uninstall alerts.
            handledAtElapsedMs.remove(pkg)
            resolveLabel(context, pkg)?.let { labelCache[pkg] = it }
            return
        }
        val replacing = intent.getBooleanExtra(
            Intent.EXTRA_REPLACING, false
        )
        val dataRemoved = intent.getBooleanExtra(
            Intent.EXTRA_DATA_REMOVED, false
        )
        val genuine = UninstallLogic.isGenuineUninstall(
            action = intent.action,
            replacing = replacing,
            dataRemoved = dataRemoved,
            ownPackage = pkg == context.packageName
        )
        DiagLog.log(
            DiagLog.SOURCE,
            "packageRemoved genuine=$genuine replacing=$replacing " +
                "dataRemoved=$dataRemoved"
        )
        if (!genuine) return
        Prefs.init(context)
        if (!Prefs.masterEnabled ||
            !Prefs.integrationEnabled("app_uninstalled")
        ) return
        // Handle once per uninstall: FULLY_REMOVED follows REMOVED
        // for the same package and must not re-publish / re-time.
        val nowElapsed = SystemClock.elapsedRealtime()
        if (UninstallLogic.isDuplicateRemoval(
                handledAtElapsedMs[pkg] ?: 0L, nowElapsed
            )
        ) {
            DiagLog.log(
                DiagLog.SOURCE,
                "uninstall duplicate suppressed " +
                    "pkgHash=${DiagLog.idHash(pkg)}"
            )
            return
        }
        handledAtElapsedMs[pkg] = nowElapsed
        // Bound the dedupe map even if PACKAGE_ADDED is missed.
        if (handledAtElapsedMs.size > 256) {
            handledAtElapsedMs.entries.removeAll {
                nowElapsed - it.value > UninstallLogic.DEDUPE_WINDOW_MS
            }
        }
        // Cache first (package is usually already gone); a live
        // resolve covers a missed PACKAGE_ADDED. Never consume:
        // the duplicate broadcast above is suppressed, and a
        // reinstall refreshes the label via PACKAGE_ADDED.
        val label = labelCache[pkg]
            ?: resolveLabel(context, pkg)?.also { labelCache[pkg] = it }
            ?: "App"
        val cardId = "uninstall_" + DiagLog.idHash(pkg)
        IslandState.upsertCard(
            CardData(
                type = CardType.UNINSTALL,
                id = cardId,
                title = label,
                subtitle = "Uninstalled",
                appName = label,
                packageName = pkg,
                isOngoing = true,
                extra = mapOf(
                    "liveSession" to LiveHideLogic.sessionHash(
                        "uninstall:$pkg:" +
                            System.currentTimeMillis()
                    ),
                    "liveState" to "uninstalled"
                )
            )
        )
        // Auto-remove once the animation completes: never linger,
        // even if expanded (removeCard collapses first).
        autoRemove.remove(cardId)?.let { handler.removeCallbacks(it) }
        val remove = Runnable {
            autoRemove.remove(cardId)
            IslandState.removeCard(cardId)
            DiagLog.log(
                DiagLog.SOURCE,
                "uninstall alert auto-removed ${DiagLog.idField(cardId)}"
            )
        }
        autoRemove[cardId] = remove
        handler.postDelayed(remove, UninstallLogic.TOTAL_HOLD_MS)
    }
}
