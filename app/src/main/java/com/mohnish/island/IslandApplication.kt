package com.mohnish.island

import android.app.Application
import android.os.Build

class IslandApplication : Application() {
    companion object {
        /** Freshness process watermark (FIX426-A §5.4): set once at
         *  first main-process start, never persisted, never reset
         *  on listener rebind. */
        @Volatile var processWatermarkMs: Long = 0L
    }

    override fun onCreate() {
        super.onCreate()
        // Main process only: Shizuku user-service / bound-service processes
        // must not spawn spurious FGS starts and restart alarms.
        if (Build.VERSION.SDK_INT >= 28 && getProcessName() != packageName) return
        if (processWatermarkMs == 0L) {
            processWatermarkMs = System.currentTimeMillis()
        }
        // v4.2.7 launch guard: every startup anchor is isolated.
        // A Throwable in any one is logged and that anchor is
        // skipped (safe mode); Application.onCreate always
        // completes so the app opens instead of crash-looping.
        LaunchGuard.run("app-prefs") { Prefs.init(this) }
        LaunchGuard.run("app-seenStore") { SeenStore.init(this) }
        LaunchGuard.run("app-diagLog") { DiagLog.init(this) }
        LaunchGuard.run("app-suppressionStore") {
            SuppressionStore.init(this)
        }
        LaunchGuard.run("app-processStartLog") {
            DiagLog.log(DiagLog.WINDOW, "process start")
        }
        LaunchGuard.run("app-refreshMaster") {
            IslandState.refreshMaster()
        }
        LaunchGuard.run("app-headsup") { HeadsUpBlock.onAppStart(this) }
        LaunchGuard.run("app-callControl") {
            CallControlHub.onAppStart(this)
        }
        // Shizuku protection persists: re-apply on every binder
        // (re)bind if it was verified before (v4.2.19).
        LaunchGuard.run("app-shizukuProtect") {
            ShizukuHelper.addBinderReceivedHook(this, "protect") {
                ShizukuProtect.autoReapplyIfProtected(this)
            }
        }
        val master = try {
            Prefs.masterEnabled
        } catch (t: Throwable) {
            LaunchGuard.run("app-masterRead") { throw t }
            false
        }
        if (master) {
            // Register sources early so a plug-in is never missed while
            // the service is still starting (charging-late audit).
            LaunchGuard.run("app-flashlight") {
                FlashlightSource.start(this, from = "application")
            }
            LaunchGuard.run("app-battery") { BatterySource.start(this) }
            LaunchGuard.run("app-capsule") { CapsuleHub.start(this) }
            LaunchGuard.run("app-media") { MediaSource.start(this) }
            LaunchGuard.run("app-uninstall") {
                UninstallSource.start(this)
            }
            LaunchGuard.run("app-heartbeat") {
                IslandService.armHeartbeat(this)
            }
            LaunchGuard.run("app-serviceStart") {
                IslandService.start(this)
            }
        }
    }
}
