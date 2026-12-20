package com.mohnish.island

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Shizuku (uid 2000 shell identity) for: true Silent mode, adaptive
 * brightness override, hide-banners settings write, v4.2.2 torch
 * strength ladder + notification-channel downgrade.
 * UserService version 3 (v4.2.6 callControl AIDL) so a stale shell
 * process is never reused.
 */
object ShizukuHelper {
    /** v4.2.8: serialize ALL one-shot shell use. Concurrent binds
     *  to the one shared shell process, each unbinding
     *  remove=true, killed each other -> bind timeout +
     *  DeadObjectException on the owner phone. */
    val shellLock = Any()
    @Volatile private var lastBindPhaseFailure = false

    // Circuit breaker (v4.2.22): owner diagnostics showed
    // bind-died/retry looping ~1s for minutes (1s battery poll
    // re-binding a dead shell process), janking the island.
    // After 3 consecutive bind failures, fail fast for a
    // backoff window (30s doubling to 5min); success resets.
    @Volatile private var consecutiveBindFailures = 0
    @Volatile private var circuitOpenUntilMs = 0L
    @Volatile private var circuitBackoffMs = 30_000L
    @Volatile private var circuitLogMs = 0L
    @Volatile private var deadListenerInstalled = false
    private val deadHooks = mutableListOf<() -> Unit>()

    fun addBinderDeadHook(hook: () -> Unit) {
        synchronized(deadHooks) {
            deadHooks.clear(); deadHooks += hook
        }
        if (deadListenerInstalled) return
        deadListenerInstalled = true
        try {
            Shizuku.addBinderDeadListener {
                DiagLog.log(DiagLog.SOURCE, "shizuku binder dead")
                val hooks = synchronized(deadHooks) { deadHooks.toList() }
                hooks.forEach { try { it() } catch (t: Throwable) { } }
            }
        } catch (t: Throwable) {
            deadListenerInstalled = false
            DiagLog.log(
                DiagLog.SOURCE,
                "shizuku dead listener FAILED ${t.javaClass.simpleName}"
            )
        }
    }

    fun isRunning(): Boolean = try { Shizuku.pingBinder() } catch (t: Throwable) { false }

    fun isGranted(): Boolean = try {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (t: Throwable) { false }

    fun isReady(): Boolean = isRunning() && isGranted()

    fun requestPermission(code: Int = 1001) {
        try { Shizuku.requestPermission(code) } catch (e: Exception) { /* silent */ }
    }

    private fun userServiceArgs(context: Context) = Shizuku.UserServiceArgs(
        ComponentName(context.applicationContext, ShellService::class.java)
    ).daemon(false).processNameSuffix("shell").debuggable(false)
        .version(3).tag("mohnish-island-shell")

    /**
     * Blocking one-shot service call; call off main thread.
     * Returns null on bind timeout / failure (distinguishable in logs
     * by callers). The service process is killed on unbind — never
     * use this for torch ownership (see TorchShellClient).
     */
    fun <T> withService(
        context: Context, timeoutMs: Long = 4_000,
        block: (IShellService) -> T
    ): T? = synchronized(shellLock) {
        val nowMs = System.currentTimeMillis()
        if (nowMs < circuitOpenUntilMs) {
            if (nowMs - circuitLogMs > 60_000) {
                circuitLogMs = nowMs
                DiagLog.log(
                    DiagLog.SOURCE,
                    "shizuku circuit open, failing fast for " +
                        "${(circuitOpenUntilMs - nowMs) / 1000}s"
                )
            }
            return@synchronized null
        }
        // One retry on dead-object / bind timeout (v4.2.8).
        var result: T? = null
        var attempt = 0
        while (attempt < 2) {
            attempt++
            val outcome = withServiceOnce(context, timeoutMs, block)
            if (outcome.first) { result = outcome.second; break }
            // Never re-run block after it may have partially run:
            // only bind-phase failures are retryable.
            if (!lastBindPhaseFailure) break
            if (attempt < 2 && isReady()) {
                DiagLog.log(
                    DiagLog.SOURCE,
                    "shizuku withService retry attempt=$attempt"
                )
                try { Thread.sleep(400) } catch (e: Exception) { }
            } else break
        }
        if (result != null || !lastBindPhaseFailure) {
            consecutiveBindFailures = 0
            circuitBackoffMs = 30_000L
        } else {
            consecutiveBindFailures++
            if (consecutiveBindFailures >= 3) {
                circuitOpenUntilMs =
                    System.currentTimeMillis() + circuitBackoffMs
                DiagLog.log(
                    DiagLog.SOURCE,
                    "shizuku circuit OPEN ${circuitBackoffMs / 1000}s " +
                        "after $consecutiveBindFailures bind failures"
                )
                circuitBackoffMs =
                    (circuitBackoffMs * 2).coerceAtMost(300_000L)
                consecutiveBindFailures = 0
            }
        }
        result
    }

    /** Returns (success, value). Failure = timeout/dead/not-ready. */
    private fun <T> withServiceOnce(
        context: Context, timeoutMs: Long,
        block: (IShellService) -> T
    ): Pair<Boolean, T?> {
        lastBindPhaseFailure = true
        if (!isReady()) return false to null
        val latch = CountDownLatch(1)
        val serviceRef = java.util.concurrent.atomic.AtomicReference<IShellService?>(null)
        val bindFailedRef = java.util.concurrent.atomic.AtomicBoolean(false)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                serviceRef.set(IShellService.Stub.asInterface(binder))
                latch.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName?) {
                serviceRef.set(null); bindFailedRef.set(true); latch.countDown()
            }
            override fun onBindingDied(name: ComponentName?) {
                bindFailedRef.set(true); latch.countDown()
            }
            override fun onNullBinding(name: ComponentName?) {
                bindFailedRef.set(true); latch.countDown()
            }
        }
        val args = userServiceArgs(context)
        return try {
            Shizuku.bindUserService(args, connection)
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS) ||
                bindFailedRef.get()
            ) {
                try { Shizuku.unbindUserService(args, connection, true) } catch (e: Exception) {}
                DiagLog.log(
                    DiagLog.SOURCE,
                    "shizuku bind ${if (bindFailedRef.get()) "died" else "timeout ${timeoutMs}ms"}"
                )
                return false to null
            }
            val svc = serviceRef.get() ?: return false to null
            lastBindPhaseFailure = false
            try {
                true to block(svc)
            } finally {
                try { Shizuku.unbindUserService(args, connection, true) } catch (e: Exception) {}
            }
        } catch (e: Exception) {
            DiagLog.log(
                DiagLog.SOURCE,
                "shizuku withService FAILED ${e.javaClass.simpleName}"
            )
            false to null
        }
    }

    /** Blocking; call off main thread. Output starts "exit=N". */
    fun exec(context: Context, command: String, timeoutMs: Long = 4_000): String? =
        withService(context, timeoutMs) { it.exec(command) }

    /**
     * Reconcile hooks: Shizuku starting after our process must
     * re-apply desired state (banner + call companion).
     *
     * v4.2.7: keyed + idempotent (see BinderHookRegistry). The
     * v4.2.6 unkeyed version appended on every call and fired a
     * late registrant synchronously, which made the
     * self-re-registering HeadsUp hook recurse to
     * StackOverflowError on launch whenever Shizuku was running.
     * An already-registered key now returns immediately and
     * fires nothing; sticky fire happens only on the first
     * registration of a key ("headsup" / "companion").
     */
    private val binderHooks = BinderHookRegistry(
        isRunning = { isRunning() },
        onError = { t ->
            DiagLog.log(
                DiagLog.SOURCE,
                "shizuku binder hook FAILED ${t.javaClass.simpleName}: " +
                    "(anchor skipped, safe mode)"
            )
        }
    )

    fun addBinderReceivedHook(
        context: Context, key: String, onReceived: () -> Unit
    ) {
        @Suppress("UNUSED_EXPRESSION") context.applicationContext
        binderHooks.register(key, onReceived) { fireAll ->
            Shizuku.addBinderReceivedListenerSticky {
                DiagLog.log(DiagLog.SOURCE, "shizuku binder received")
                fireAll()
            }
            DiagLog.log(DiagLog.SOURCE, "shizuku binder listener registered")
        }
    }

    fun setSilent(context: Context) {
        Thread { exec(context, "cmd audio set-ringer-mode SILENT", 2_000) }.start()
    }

    /** Override brightness while keeping adaptive mode enabled. */
    fun overrideBrightness(context: Context, fraction: Float) {
        val value = (fraction.coerceIn(0f, 1f) * 255).toInt().coerceIn(1, 255)
        Thread {
            val out = exec(context, "cmd display set-brightness $value", 2_000)
            if (out == null || out.contains("ERROR", true) || out.contains("Unknown", true)) {
                exec(context, "settings put system screen_brightness $value", 2_000)
            }
        }.start()
    }
}

/**
 * Persistent bound shell service for torch ownership: the process
 * that turns the torch on owns it — unbinding with remove=true
 * kills that process and cameraserver turns the torch off. Hold
 * the connection while the torch is on via the shell route;
 * release only after torch-off is observed.
 */
object TorchShellClient {
    @Volatile private var service: IShellService? = null
    @Volatile private var connection: ServiceConnection? = null
    @Volatile private var args: Shizuku.UserServiceArgs? = null
    private val lock = Any()

    val isBound: Boolean get() = service != null

    /** Blocking bind (off main thread). Returns service or null. */
    fun bind(context: Context, timeoutMs: Long = 4_000): IShellService? {
        service?.let { return it }
        if (!ShizukuHelper.isReady()) return null
        synchronized(lock) {
            service?.let { return it }
            val latch = CountDownLatch(1)
            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    service = IShellService.Stub.asInterface(binder)
                    latch.countDown()
                }
                override fun onServiceDisconnected(name: ComponentName?) {
                    service = null
                }
            }
            val a = Shizuku.UserServiceArgs(
                ComponentName(context.applicationContext, ShellService::class.java)
            ).daemon(false).processNameSuffix("torch").debuggable(false)
                .version(3).tag("mohnish-island-torch")
            return try {
                val t0 = System.currentTimeMillis()
                Shizuku.bindUserService(a, conn)
                if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                    DiagLog.log(DiagLog.TORCH, "probe422 shell bind timeout")
                    try { Shizuku.unbindUserService(a, conn, true) } catch (e: Exception) {}
                    null
                } else {
                    connection = conn
                    args = a
                    DiagLog.log(
                        DiagLog.TORCH,
                        "probe422 shell bound ms=${System.currentTimeMillis() - t0}"
                    )
                    service
                }
            } catch (e: Exception) {
                DiagLog.log(
                    DiagLog.TORCH,
                    "probe422 shell bind FAILED ${e.javaClass.simpleName}"
                )
                null
            }
        }
    }

    /** Release after torch-off. remove=true kills shell process. */
    fun release() {
        synchronized(lock) {
            val a = args; val c = connection
            service = null; connection = null; args = null
            if (a != null && c != null) {
                try { Shizuku.unbindUserService(a, c, true) } catch (e: Exception) {}
            }
        }
    }
}
