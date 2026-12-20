package com.mohnish.island

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * ColorOS whitelist deep links (PERSISTENCE-AUDIT §2.1). OPPO component
 * names vary by ColorOS build, so every attempt is resolve-guarded with
 * an app-details fallback, and rows without a detection API are labelled
 * user-confirmed in the UI — never shown as measured "Granted".
 * Battery-unrestricted and exact-alarm are the two rows Android can
 * actually verify; everything else is honest user confirmation.
 */
object KeepAliveGuide {
    private val OPPO_AUTOSTART = listOf(
        "com.coloros.safecenter" to
            "com.coloros.safecenter.permission.startup.StartupAppListActivity",
        "com.coloros.safecenter" to
            "com.coloros.safecenter.startupapp.StartupAppListActivity",
        "com.oppo.safe" to
            "com.oppo.safe.permission.startup.StartupAppListActivity",
        "com.oplus.safecenter" to
            "com.oplus.safecenter.permission.startup.StartupAppListActivity",
        "com.coloros.oppoguardelf" to
            "com.coloros.powermanager.fuelgaue.PowerConsumptionActivity"
    )

    // Power-manager screens where ColorOS hides background-activity,
    // quick-freeze / deep-sleep style controls. Resolve-guarded:
    // a component that does not exist on this build is skipped.
    private val OPPO_POWER = listOf(
        "com.coloros.oppoguardelf" to
            "com.coloros.powermanager.fuelgaue.PowerConsumptionActivity",
        "com.oplus.battery" to
            "com.oplus.powermanager.fuelgaue.PowerConsumptionActivity",
        "com.coloros.oppoguardelf" to
            "com.coloros.oppoguardelf.PowerConsumptionActivity",
        "com.oplus.powermanager" to
            "com.oplus.powermanager.fuelgaue.PowerConsumptionActivity"
    )

    private fun tryStart(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: Exception) {
        false
    }

    private fun tryComponents(
        context: Context,
        components: List<Pair<String, String>>
    ): Boolean {
        for ((pkg, cls) in components) {
            val intent = Intent().setComponent(ComponentName(pkg, cls))
            if (context.packageManager.resolveActivity(intent, 0) != null &&
                tryStart(context, intent)
            ) {
                return true
            }
        }
        return false
    }

    fun openAppDetails(context: Context): Boolean = tryStart(
        context,
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}")
        )
    )

    /** Auto-launch toggle (ColorOS startup manager). */
    fun openAutoLaunch(context: Context): Boolean =
        tryComponents(context, OPPO_AUTOSTART) || openAppDetails(context)

    /** Background-activity toggle: same startup screen on some
     *  builds, power manager / app details on others. */
    fun openBackgroundActivity(context: Context): Boolean =
        tryComponents(context, OPPO_AUTOSTART) ||
            tryComponents(context, OPPO_POWER) ||
            openAppDetails(context)

    /** Quick-freeze / deep-sleep controls live in the power manager
     *  when present; app details (Battery) is the fallback. There is
     *  no API to verify the result — the row stays user-confirmed. */
    fun openQuickFreeze(context: Context): Boolean =
        tryComponents(context, OPPO_POWER) || openAppDetails(context)

    /** "Pause app activity if unused" lives on the app-info page. */
    fun openPauseUnused(context: Context): Boolean =
        openAppDetails(context)

    fun openExactAlarm(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 31) {
            val ok = tryStart(
                context,
                Intent(
                    Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                    Uri.parse("package:${context.packageName}")
                )
            )
            if (ok) return true
        }
        return openAppDetails(context)
    }

    fun openBattery(context: Context): Boolean {
        val pkgUri = Uri.parse("package:${context.packageName}")
        val attempts = listOf(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri)
        )
        return attempts.any { tryStart(context, it) }
    }

    fun openNotifications(context: Context): Boolean {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        return tryStart(context, intent) || openAppDetails(context)
    }
}

/**
 * v4.2.18 one-tap Shizuku protection: deviceidle whitelist +
 * background appops, applied and READ BACK in one shell script.
 * Status is only ever what the readback proved.
 */
object ShizukuProtect {
    data class Result(
        val whitelist: Boolean,
        val runInBackground: Boolean,
        val runAnyInBackground: Boolean,
        val startForeground: Boolean?
    ) {
        val protected: Boolean
            get() = whitelist && runInBackground && runAnyInBackground
        fun summary(): String = when {
            protected -> "Protected · verified"
            whitelist || runInBackground || runAnyInBackground ->
                "Partly protected · tap to retry"
            else -> "Not protected · tap to apply"
        }
    }

    /** Readback only (no writes): measure current state on entry. */
    fun readbackScript(pkg: String): String = listOf(
        "echo ==WL==",
        "dumpsys deviceidle whitelist",
        "echo ==OPS==",
        "cmd appops get $pkg RUN_IN_BACKGROUND",
        "cmd appops get $pkg RUN_ANY_IN_BACKGROUND",
        "cmd appops get $pkg START_FOREGROUND"
    ).joinToString("; ")

    fun script(pkg: String): String = listOf(
        "dumpsys deviceidle whitelist +$pkg",
        "cmd appops set $pkg RUN_IN_BACKGROUND allow",
        "cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow",
        "cmd appops set $pkg START_FOREGROUND allow",
        "echo ==WL==",
        "dumpsys deviceidle whitelist",
        "echo ==OPS==",
        "cmd appops get $pkg RUN_IN_BACKGROUND",
        "cmd appops get $pkg RUN_ANY_IN_BACKGROUND",
        "cmd appops get $pkg START_FOREGROUND"
    ).joinToString("; ")

    fun parse(output: String?, pkg: String): Result? {
        if (output == null) return null
        val wl = output.substringAfter("==WL==", "")
            .substringBefore("==OPS==")
        val ops = output.substringAfter("==OPS==", "")
        fun opAllow(op: String): Boolean? {
            val line = ops.lineSequence()
                .firstOrNull { it.contains(op) } ?: return null
            return when {
                line.contains("allow", ignoreCase = true) &&
                    !line.contains("ignore", ignoreCase = true) -> true
                line.contains("ignore", true) ||
                    line.contains("deny", true) ||
                    line.contains("default", true) -> false
                else -> null
            }
        }
        return Result(
            whitelist = wl.contains(pkg),
            runInBackground = opAllow("RUN_IN_BACKGROUND") == true,
            runAnyInBackground =
                opAllow("RUN_ANY_IN_BACKGROUND") == true,
            startForeground = opAllow("START_FOREGROUND")
        )
    }

    private fun run(context: Context, cmd: String, tag: String): Result? {
        if (!ShizukuHelper.isReady()) return null
        val pkg = context.packageName
        val out = ShizukuHelper.exec(context, cmd, 10_000)
        val result = parse(out, pkg)
        DiagLog.log(
            DiagLog.SOURCE,
            "shizukuProtect $tag wl=${result?.whitelist} " +
                "rib=${result?.runInBackground} " +
                "raib=${result?.runAnyInBackground} " +
                "sf=${result?.startForeground}"
        )
        if (result != null) {
            Prefs.init(context)
            Prefs.shizukuProtectedVerified = result.protected
            if (result.protected) {
                Prefs.shizukuProtectedAtMs = System.currentTimeMillis()
            }
        }
        return result
    }

    /** Blocking; call off main thread. Null = Shizuku unavailable. */
    fun apply(context: Context): Result? =
        run(context, script(context.packageName), "apply")

    /** Blocking readback; persists the measured state either way,
     *  so a revoked protection stops showing as Protected. */
    fun measure(context: Context): Result? =
        run(context, readbackScript(context.packageName), "measure")

    /**
     * Shizuku (re)bound: if protection was verified before, silently
     * re-apply + read back (appops can reset on reboot/update).
     * Never marks Protected without the readback in [run].
     */
    fun autoReapplyIfProtected(context: Context) {
        Prefs.init(context)
        if (!Prefs.shizukuProtectedVerified) return
        Thread {
            val r = apply(context)
            DiagLog.log(
                DiagLog.SOURCE,
                "shizukuProtect autoReapply protected=${r?.protected}"
            )
        }.start()
    }
}
