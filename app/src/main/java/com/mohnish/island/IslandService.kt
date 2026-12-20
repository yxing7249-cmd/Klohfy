package com.mohnish.island

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat

/**
 * Persistence anchor. v4.1 nets (PERSISTENCE-AUDIT §2.2), all armed while
 * healthy so a ColorOS SIGKILL (no callbacks) still leaves a resurrection
 * path:
 *  - heartbeat exact alarm (+5min, own PendingIntent) re-armed on every
 *    start and by the receiver before it restarts the service;
 *  - immediate net (+100ms exact alarm, distinct PendingIntent) and
 *    a parallel expedited job from onTaskRemoved / onDestroy, plus a
 *    direct FGS restart attempt in onTaskRemoved (v4.2.19: swipe
 *    return was 5-6s; every net now fires at once, attach first);
 *  - persisted periodic JobScheduler job as a third net;
 *  - accessibility + notification-listener anchors re-attach directly.
 * Honest limit: without the ColorOS whitelist (auto-launch, background
 * activity, battery unrestricted, Recents lock) no non-root trick
 * guarantees survival — see Setup checklist.
 */
class IslandService : Service() {
    private val verifyHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var bannerHealthyStreak = 0
    private val bannerVerify = object : Runnable {
        override fun run() {
            // Cheap periodic verify while service alive (banner
            // persistence v4.2.2): read + rewrite only if reset.
            // v4.2.26: healthy streaks back off 60s -> 120s ->
            // 240s (drift observer + anchors still instant);
            // any unhealthy read resets to 60s. Permanence
            // unchanged: reapply still runs every verify.
            HeadsUpBlock.reapply(this@IslandService, "service-verify")
            val healthy = !HeadsUpBlock.desired() ||
                HeadsUpBlock.isBlocked(this@IslandService)
            bannerHealthyStreak =
                if (healthy) bannerHealthyStreak + 1 else 0
            verifyHandler.postDelayed(
                this,
                PollBackoffLogic.bannerVerifyDelayMs(
                    bannerHealthyStreak
                )
            )
        }
    }

    override fun onCreate() {
        super.onCreate()
        DiagLog.init(this)
        Prefs.init(this)
        DiagLog.log(
            DiagLog.SOURCE,
            "revival serviceCreate deltaMs=" + RevivalLogic.deltaMs(
                Prefs.revivalStampMs, System.currentTimeMillis()
            )
        )
        Prefs.raw.edit().putInt("revival_retry_count", 0).apply()
        // QA v4.2.7: anchors isolated (Throwable -> skip + log).
        // startForeground stays unguarded: swallowing its failure
        // would only trade it for an FGS-start-timeout crash.
        LaunchGuard.run("service-create-prefs") { Prefs.init(this) }
        intentionalStop = false
        startForegroundWithNotification()
        LaunchGuard.run("service-create-heartbeat") { armHeartbeat(this) }
        LaunchGuard.run("service-create-crashNet") { armCrashNet(this) }
        LaunchGuard.run("service-create-watchdog") {
            scheduleWatchdogJob(this)
        }
        LaunchGuard.run("service-create-overlay") {
            OverlayController.attach(this)
        }
        LaunchGuard.run("service-create-flashlight") {
            FlashlightSource.start(this, from = "service-create")
        }
        LaunchGuard.run("service-create-battery") { BatterySource.start(this) }
        LaunchGuard.run("service-create-capsule") { CapsuleHub.start(this) }
        LaunchGuard.run("service-create-media") { MediaSource.start(this) }
        // Idempotent anchor (QA minor): covers master off->on in a
        // process that started with master off.
        LaunchGuard.run("service-create-uninstall") {
            if (Prefs.masterEnabled) UninstallSource.start(this)
        }
        LaunchGuard.run("service-create-refreshMaster") {
            IslandState.refreshMaster()
        }
        LaunchGuard.run("service-create-headsup") {
            HeadsUpBlock.reapply(this, "service-create", force = true)
        }
        LaunchGuard.run("service-create-verify") {
            verifyHandler.removeCallbacks(bannerVerify)
            verifyHandler.postDelayed(bannerVerify, 60_000L)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        LaunchGuard.run("service-start-prefs") { Prefs.init(this) }
        DiagLog.log(
            DiagLog.SOURCE,
            "revival serviceStart deltaMs=" + RevivalLogic.deltaMs(
                Prefs.revivalStampMs, System.currentTimeMillis()
            ) + " flags=$flags"
        )
        val master = try {
            Prefs.masterEnabled
        } catch (t: Throwable) {
            LaunchGuard.run("service-start-masterRead") { throw t }
            false
        }
        if (!master) {
            stopSelf()
            return START_NOT_STICKY
        }
        intentionalStop = false
        startForegroundWithNotification()
        LaunchGuard.run("service-start-heartbeat") { armHeartbeat(this) }
        LaunchGuard.run("service-start-crashNet") { armCrashNet(this) }
        LaunchGuard.run("service-start-overlay") {
            OverlayController.attach(this)
        }
        LaunchGuard.run("service-start-flashlight") {
            FlashlightSource.start(this, from = "service-start")
        }
        LaunchGuard.run("service-start-battery") { BatterySource.start(this) }
        LaunchGuard.run("service-start-capsule") { CapsuleHub.start(this) }
        LaunchGuard.run("service-start-media") { MediaSource.start(this) }
        LaunchGuard.run("service-start-uninstall") {
            UninstallSource.start(this)
        }
        LaunchGuard.run("service-start-refreshMaster") {
            IslandState.refreshMaster()
        }
        LaunchGuard.run("service-start-headsup") {
            HeadsUpBlock.reapply(this, "service-start")
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Stamp first, committed: the process may die right after
        // this returns and the stamp proves the revival delay.
        Prefs.init(this)
        Prefs.revivalStampMs = System.currentTimeMillis()
        DiagLog.log(
            DiagLog.SOURCE,
            "revival taskRemoved master=${Prefs.masterEnabled} " +
                "intentional=$intentionalStop " +
                "exact=${exactAlarmsAllowed(this)}"
        )
        // Recents swipe: direct restart while still foreground
        // (legal) + 100ms exact alarm + expedited job, all at once.
        // Whichever lands first re-attaches; the rest no-op on the
        // already-attached window. Distinct PI from heartbeat.
        if (Prefs.masterEnabled && !intentionalStop) {
            try {
                startForegroundService(Intent(this, IslandService::class.java))
            } catch (e: Exception) {
                Log.w(TAG, "onTaskRemoved direct restart blocked", e)
            }
            scheduleRestart(this, RevivalLogic.IMMEDIATE_ALARM_MS)
            scheduleExpeditedRevival(this)
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        verifyHandler.removeCallbacks(bannerVerify)
        if (Prefs.masterEnabled && !intentionalStop) {
            scheduleRestart(this, RevivalLogic.IMMEDIATE_ALARM_MS)
            scheduleExpeditedRevival(this)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundWithNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID, "Mohnish Island", NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps the island alive"
            setShowBadge(false)
        }
        nm?.createNotificationChannel(channel)
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Mohnish Island")
            .setContentText("Island is running")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(
                    NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            lastForegroundError = null
        } catch (e: Exception) {
            // Never fail silently: a non-foreground service is killed in
            // seconds and looks exactly like a ColorOS kill on-phone.
            lastForegroundError = e.javaClass.simpleName
            Log.e(TAG, "startForeground failed", e)
            try {
                startForeground(NOTIFICATION_ID, notification)
                lastForegroundError = null
            } catch (e2: Exception) {
                Log.e(TAG, "startForeground retry failed", e2)
                if (Prefs.masterEnabled) {
                    scheduleRestart(this, RevivalLogic.IMMEDIATE_ALARM_MS)
                }
            }
        }
    }

    companion object {
        private const val TAG = "MohnishIsland"
        private const val CHANNEL_ID = "mohnish_island"
        private const val NOTIFICATION_ID = 4001
        private const val PI_IMMEDIATE = 4002
        private const val PI_HEARTBEAT = 4003
        private const val PI_CRASH = 4005
        private const val JOB_WATCHDOG = 4004
        private const val JOB_EXPEDITED = 4006
        const val HEARTBEAT_MS = 5 * 60_000L

        @Volatile var intentionalStop = false
        @Volatile var lastForegroundError: String? = null
            private set

        fun start(context: Context) {
            Prefs.init(context)
            if (!Prefs.masterEnabled) return
            try {
                val intent = Intent(context, IslandService::class.java)
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
                else context.startService(intent)
            } catch (e: Exception) {
                // Background FGS start blocked: bounded fast retry on
                // the immediate net (was: 5min heartbeat — a revival
                // could wait minutes), heartbeat as the final net.
                Log.w(TAG, "FGS start blocked, fast retry", e)
                Prefs.init(context)
                val attempt = Prefs.raw.getInt("revival_retry_count", 0) + 1
                Prefs.raw.edit().putInt("revival_retry_count", attempt).apply()
                DiagLog.log(
                    DiagLog.SOURCE,
                    "revival startBlocked attempt=$attempt " +
                        "deltaMs=" + RevivalLogic.deltaMs(
                            Prefs.revivalStampMs,
                            System.currentTimeMillis()
                        )
                )
                if (RevivalLogic.retryAllowed(attempt)) {
                    scheduleRestart(context, RevivalLogic.START_RETRY_MS)
                } else {
                    armHeartbeat(context)
                }
            }
        }

        /** Real master-off: stop service, cancel nets, detach overlay. */
        fun stop(context: Context) {
            intentionalStop = true
            cancelAlarm(context, PI_IMMEDIATE)
            cancelAlarm(context, PI_HEARTBEAT)
            cancelAlarm(context, PI_CRASH)
            try {
                context.getSystemService(JobScheduler::class.java)?.apply {
                    cancel(JOB_WATCHDOG); cancel(JOB_EXPEDITED)
                }
            } catch (e: Exception) { /* ignore */ }
            OverlayController.detach()
            IslandState.removePreviewCards()
            IslandState.dismissCapsule()
            IslandState.refreshMaster()
            try {
                context.stopService(Intent(context, IslandService::class.java))
            } catch (e: Exception) { /* ignore */ }
        }

        fun scheduleRestart(context: Context, delayMs: Long) =
            scheduleAlarm(context, delayMs, PI_IMMEDIATE)

        /**
         * Crash net (root cause 3): armed while healthy and refreshed by
         * the overlay watchdog every minute, so it only fires if the
         * process actually dies (crash bypasses onTaskRemoved/onDestroy).
         * Restart within ~90s of a crash where ColorOS allows.
         */
        fun armCrashNet(context: Context) {
            Prefs.init(context)
            if (Prefs.masterEnabled && !intentionalStop) {
                // Refreshed every 20s by the overlay poller, so a
                // silent kill surfaces in 15-35s, not 30-90s.
                scheduleAlarm(context, 35_000L, PI_CRASH)
            }
        }

        /**
         * Expedited one-shot job (API 31+): parallel revival net
         * beside the exact alarm. Held by the system, so it
         * survives our process death; runs IslandWatchdogJobService
         * which attaches first. Quota exhaustion just fails the
         * schedule — the alarm net still stands.
         */
        fun scheduleExpeditedRevival(context: Context) {
            if (Build.VERSION.SDK_INT < 31) return
            try {
                val scheduler =
                    context.getSystemService(JobScheduler::class.java)
                        ?: return
                val job = JobInfo.Builder(
                    JOB_EXPEDITED,
                    ComponentName(
                        context, IslandWatchdogJobService::class.java
                    )
                )
                    // Expedited jobs reject latency/deadline
                    // constraints: setMinimumLatency /
                    // setOverrideDeadline with setExpedited(true)
                    // throws IllegalArgumentException at build()
                    // (QA v4.2.19 — the net never scheduled).
                    .setExpedited(true)
                    .build()
                val result = scheduler.schedule(job)
                DiagLog.log(
                    DiagLog.SOURCE,
                    "revival expeditedJob result=$result"
                )
            } catch (e: Exception) {
                Log.w(TAG, "expedited revival schedule failed", e)
            }
        }

        fun armHeartbeat(context: Context) {
            Prefs.init(context)
            if (Prefs.masterEnabled && !intentionalStop) {
                scheduleAlarm(context, HEARTBEAT_MS, PI_HEARTBEAT)
            }
        }

        private fun scheduleAlarm(context: Context, delayMs: Long, requestCode: Int) {
            try {
                val am = context.getSystemService(AlarmManager::class.java) ?: return
                val pending = PendingIntent.getBroadcast(
                    context, requestCode, Intent(context, RestartReceiver::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val trigger = SystemClock.elapsedRealtime() + delayMs
                if (requestCode == PI_IMMEDIATE) {
                    DiagLog.log(
                        DiagLog.SOURCE,
                        "revival alarm delayMs=$delayMs exact=" +
                            (Build.VERSION.SDK_INT < 31 ||
                                am.canScheduleExactAlarms())
                    )
                }
                if (Build.VERSION.SDK_INT >= 31 && am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, pending
                    )
                } else {
                    am.setAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, pending
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "scheduleAlarm failed", e)
            }
        }

        private fun cancelAlarm(context: Context, requestCode: Int) {
            try {
                val am = context.getSystemService(AlarmManager::class.java) ?: return
                val pending = PendingIntent.getBroadcast(
                    context, requestCode, Intent(context, RestartReceiver::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                am.cancel(pending)
            } catch (e: Exception) { /* ignore */ }
        }

        fun exactAlarmsAllowed(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < 31) return true
            return try {
                context.getSystemService(AlarmManager::class.java)
                    ?.canScheduleExactAlarms() == true
            } catch (e: Exception) { false }
        }

        /** Third net: persisted periodic job (15min platform minimum). */
        fun scheduleWatchdogJob(context: Context) {
            try {
                val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
                val job = JobInfo.Builder(
                    JOB_WATCHDOG,
                    ComponentName(context, IslandWatchdogJobService::class.java)
                )
                    .setPeriodic(15 * 60_000L)
                    .setPersisted(true)
                    .build()
                scheduler.schedule(job)
            } catch (e: Exception) {
                Log.w(TAG, "watchdog job schedule failed", e)
            }
        }
    }
}

class IslandWatchdogJobService : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        LaunchGuard.run("watchdog-prefs") { Prefs.init(this) }
        val master = try { Prefs.masterEnabled } catch (t: Throwable) {
            LaunchGuard.run("watchdog-masterRead") { throw t }; false
        }
        if (master && !IslandService.intentionalStop) {
            DiagLog.log(
                DiagLog.SOURCE,
                "revival job deltaMs=" + RevivalLogic.deltaMs(
                    Prefs.revivalStampMs, System.currentTimeMillis()
                )
            )
            // Attach first: the window is what the owner sees.
            LaunchGuard.run("watchdog-overlay") {
                OverlayController.attach(this)
            }
            LaunchGuard.run("watchdog-service") { IslandService.start(this) }
            LaunchGuard.run("watchdog-heartbeat") {
                IslandService.armHeartbeat(this)
            }
            LaunchGuard.run("watchdog-flashlight") {
                FlashlightSource.start(this, from = "watchdog")
            }
            LaunchGuard.run("watchdog-headsup") {
                HeadsUpBlock.reapply(this, "watchdog", force = true)
            }
        }
        return false
    }

    override fun onStopJob(params: JobParameters?): Boolean = false
}

class RestartReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        LaunchGuard.run("restart-prefs") { Prefs.init(context) }
        DiagLog.init(context)
        DiagLog.log(
            DiagLog.SOURCE,
            "revival restartReceiver deltaMs=" + RevivalLogic.deltaMs(
                Prefs.revivalStampMs, System.currentTimeMillis()
            )
        )
        val master = try { Prefs.masterEnabled } catch (t: Throwable) {
            LaunchGuard.run("restart-masterRead") { throw t }; false
        }
        if (!master || IslandService.intentionalStop) return
        // Attach FIRST (what the owner sees), then FGS, then re-arm
        // nets for the next kill.
        LaunchGuard.run("restart-overlay") {
            OverlayController.attach(context)
        }
        LaunchGuard.run("restart-service") { IslandService.start(context) }
        LaunchGuard.run("restart-heartbeat") {
            IslandService.armHeartbeat(context)
        }
        LaunchGuard.run("restart-flashlight") {
            FlashlightSource.start(context, from = "restart")
        }
        LaunchGuard.run("restart-battery") { BatterySource.start(context) }
        LaunchGuard.run("restart-headsup") {
            HeadsUpBlock.reapply(context, "heartbeat", force = true)
        }
    }
}

class BootReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        LaunchGuard.run("boot-prefs") { Prefs.init(context) }
        val master = try { Prefs.masterEnabled } catch (t: Throwable) {
            LaunchGuard.run("boot-masterRead") { throw t }; false
        }
        when (intent?.action) {
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                if (!master) return
                LaunchGuard.run("package-replaced-flashlight") {
                    FlashlightSource.start(context, from = "package-replaced")
                }
                LaunchGuard.run("package-replaced-service") {
                    IslandService.start(context)
                }
                LaunchGuard.run("package-replaced-headsup") {
                    HeadsUpBlock.reapply(
                        context, "package-replaced", force = true
                    )
                }
                LaunchGuard.run("package-replaced-companion") {
                    CallControlHub.reapplyCompanion(
                        context, "package-replaced", force = true
                    )
                }
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    CapsuleHub.fire(CapsuleEvent.APP_UPDATED, "")
                }, 1500)
            }
            else -> if (master) {
                LaunchGuard.run("boot-heartbeat") {
                    IslandService.armHeartbeat(context)
                }
                LaunchGuard.run("boot-flashlight") {
                    FlashlightSource.start(context, from = "boot")
                }
                LaunchGuard.run("boot-service") {
                    IslandService.start(context)
                }
                LaunchGuard.run("boot-battery") {
                    BatterySource.start(context)
                }
                // Banner persistence: reapply heads_up=0 at boot,
                // before any message can banner (grant write needs
                // no Shizuku once self-granted).
                LaunchGuard.run("boot-headsup") {
                    HeadsUpBlock.reapply(context, "boot", force = true)
                }
                LaunchGuard.run("boot-companion") {
                    CallControlHub.reapplyCompanion(
                        context, "boot", force = true
                    )
                }
            }
        }
    }
}
