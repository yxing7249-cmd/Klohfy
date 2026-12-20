package com.mohnish.island

import android.content.Context
import android.hardware.camera2.CameraManager
import android.os.Build
import androidx.annotation.Keep

/**
 * Shizuku user service: runs at ADB level (uid 2000, shell identity).
 * v4.2.2: keeps Context (torch strength from shell identity),
 * exec reports exit code (banner reapply + self-grant proof).
 */
class ShellService : IShellService.Stub {
    private var appContext: Context? = null

    constructor() : super()

    @Keep
    constructor(context: Context) : super() {
        appContext = context.applicationContext
    }

    override fun exec(command: String): String {
        return try {
            val process = ProcessBuilder("sh", "-c", command)
                .redirectErrorStream(true).start()
            // Drain on a side thread with a hard cap (keep draining
            // past the cap so the child never blocks on a full pipe),
            // and never wait forever on a hung command.
            val buf = StringBuilder()
            val reader = Thread {
                try {
                    val chunk = CharArray(4096)
                    val input = process.inputStream.bufferedReader()
                    while (true) {
                        val n = input.read(chunk)
                        if (n < 0) break
                        synchronized(buf) {
                            if (buf.length < ShellOutputLogic.MAX_CHARS) {
                                buf.append(
                                    chunk, 0,
                                    minOf(
                                        n,
                                        ShellOutputLogic.MAX_CHARS -
                                            buf.length
                                    )
                                )
                            }
                        }
                    }
                } catch (e: Exception) { /* stream closed on kill */ }
            }.apply { isDaemon = true; start() }
            val finished = process.waitFor(
                ShellOutputLogic.TIMEOUT_MS,
                java.util.concurrent.TimeUnit.MILLISECONDS
            )
            if (!finished) {
                process.destroyForcibly()
                reader.join(500)
                val out = synchronized(buf) { buf.toString() }
                return "exit=124\nTIMEOUT after " +
                    "${ShellOutputLogic.TIMEOUT_MS}ms\n" +
                    ShellOutputLogic.cap(out)
            }
            reader.join(2_000)
            val out = synchronized(buf) { buf.toString() }
            "exit=${process.exitValue()}\n" + ShellOutputLogic.cap(out)
        } catch (e: Exception) {
            "exit=-1\nERROR: ${e.javaClass.simpleName}"
        }
    }

    override fun setTorchStrength(cameraId: String, level: Int): String {
        return try {
            val ctx = appContext ?: return "error:NoContext"
            if (Build.VERSION.SDK_INT < 33) return "error:SdkTooOld"
            val cm = ctx.getSystemService(CameraManager::class.java)
                ?: return "error:NoCameraManager"
            cm.turnOnTorchWithStrengthLevel(cameraId, level)
            val readback = try { cm.getTorchStrengthLevel(cameraId) } catch (e: Exception) { -1 }
            "ok readback=$readback"
        } catch (e: Exception) {
            "error:${e.javaClass.simpleName}"
        }
    }

    override fun getTorchStrength(cameraId: String): String {
        return try {
            val ctx = appContext ?: return "error:NoContext"
            if (Build.VERSION.SDK_INT < 33) return "error:SdkTooOld"
            val cm = ctx.getSystemService(CameraManager::class.java)
                ?: return "error:NoCameraManager"
            "ok readback=${cm.getTorchStrengthLevel(cameraId)}"
        } catch (e: Exception) {
            "error:${e.javaClass.simpleName}"
        }
    }

    /**
     * Privileged Telecom from shell identity (FIX426-B §2.6):
     * satisfies the privileged-caller condition for self-managed
     * calls. Attempt-and-confirm by the caller; never assumed.
     */
    @Suppress("DEPRECATION")
    override fun callControl(action: String): String {
        return try {
            val ctx = appContext ?: return "error:NoContext"
            val tm = ctx.getSystemService(
                android.telecom.TelecomManager::class.java
            ) ?: return "error:NoTelecomManager"
            when (action) {
                "answer" -> { tm.acceptRingingCall(); "ok answer" }
                "end" -> "ok end=${tm.endCall()}"
                else -> "error:UnknownAction"
            }
        } catch (e: Exception) {
            "error:${e.javaClass.simpleName}"
        }
    }

    override fun destroy() {
        System.exit(0)
    }
}
