package com.mohnish.island

import android.content.Context
import android.content.Intent
import android.util.Log
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Diagnostic log (v4.2.0). The WhatsApp-kills-all-pills bug survived every
 * build because the listener/state/accessibility paths logged nothing and
 * logcat is not available to the owner. Rolling in-app file
 * (filesDir/island-log.txt, ~512KB cap) + "Share diagnostics" in Setup.
 *
 * NEVER log message content, and never a raw sbn.key / card id: the
 * notification tag embedded in sbn.key can identify a chat (QA defect
 * 2026-12-14). Ids go through [idHash] (short SHA-256 hex) everywhere;
 * in-memory ids are unchanged. Package names, types, counts and branch
 * names only otherwise.
 */
object DiagLog {
    const val NOTIF = "MI-Notif"
    const val STATE = "MI-State"
    const val WINDOW = "MI-Window"
    const val GATE = "MI-Gate"
    const val A11Y = "MI-A11y"
    const val TORCH = "MI-Torch"
    const val SOURCE = "MI-Source"

    private const val MAX_BYTES = 512 * 1024
    private const val TRIM_TO_BYTES = 256 * 1024
    private val lock = Any()
    @Volatile private var file: File? = null
    // SimpleDateFormat is not thread-safe; one per calling thread.
    private val timeFormat = ThreadLocal.withInitial {
        SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    }
    // File writes run on a single daemon thread (bounded queue,
    // oldest dropped under flood) so log() never does disk I/O on
    // the main / listener thread. Order is preserved.
    private val writer = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(512),
        { r -> Thread(r, "island-diaglog").apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardOldestPolicy()
    )

    /** Short SHA-256 hex (12 chars) of an id/key for logs. Deterministic
     *  so the same card correlates across lines; raw value never emitted. */
    fun idHash(id: String?): String {
        if (id == null) return "null"
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(id.toByteArray(Charsets.UTF_8))
        return digest.take(6).joinToString("") { "%02x".format(it) }
    }

    /** `id=<hash>` field, the only form a card id may take in a log line. */
    fun idField(id: String?): String = "id=${idHash(id)}"

    /** Hashed id list, e.g. `[a1b2c3d4e5f6, ...]`; never raw ids. */
    fun idsHash(ids: Collection<String>): String =
        ids.joinToString(", ", "[", "]") { idHash(it) }

    fun init(context: Context) {
        if (file == null) synchronized(lock) {
            if (file == null) {
                file = File(
                    context.applicationContext.filesDir, "island-log.txt"
                )
            }
        }
    }

    fun log(tag: String, message: String) {
        val capped = if (message.length > 4_000) {
            message.take(4_000) + "[truncated]"
        } else message
        Log.i(tag, capped)
        val f = file ?: return
        val line = "${timeFormat.get()!!.format(Date())} $tag $capped\n"
        try {
            writer.execute {
                synchronized(lock) {
                    try {
                        f.appendText(line)
                        if (f.length() > MAX_BYTES) {
                            val text = f.readText()
                            f.writeText(text.takeLast(TRIM_TO_BYTES))
                        }
                    } catch (e: Exception) {
                        Log.w(tag, "diag log write failed: " +
                            e.javaClass.simpleName)
                    }
                }
            }
        } catch (t: Throwable) {
            // Logging must never become the crash.
        }
    }

    fun tail(maxLines: Int = 200): String {
        val f = file ?: return "(diagnostic log not initialised)"
        // Flush barrier: wait (bounded) for queued writes so the
        // shared tail includes the most recent lines.
        try {
            writer.submit { }.get(400, TimeUnit.MILLISECONDS)
        } catch (t: Throwable) { /* read what is on disk */ }
        synchronized(lock) {
            return try {
                if (!f.exists()) "(diagnostic log is empty)"
                else f.readLines().takeLast(maxLines).joinToString("\n")
            } catch (e: Exception) {
                "(diagnostic log unreadable: ${e.javaClass.simpleName})"
            }
        }
    }

    /** Share sheet with the log tail as text (no message content in it). */
    fun share(context: Context) {
        init(context)
        val body = buildString {
            append("Mohnish Island diagnostics\n")
            append(OverlayController.diagnostic(context)).append("\n\n")
            append(tail(300))
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Mohnish Island diagnostics")
            putExtra(Intent.EXTRA_TEXT, body.take(60_000))
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(
                Intent.createChooser(intent, "Share diagnostics")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
            Log.w(WINDOW, "share diagnostics failed: " +
                e.javaClass.simpleName)
        }
    }
}

/**
 * Launch crash guard (v4.2.7): startup anchors must never
 * crash-loop the app. A failing anchor is logged and skipped
 * (safe mode for that anchor only) and startup continues, so
 * the app still opens. This is armour around anchors, NOT a
 * substitute for fixing root causes — the v4.2.6 Shizuku hook
 * recursion is fixed in BinderHookRegistry itself.
 */
object LaunchGuard {
    fun run(anchor: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            try {
                DiagLog.log(
                    DiagLog.WINDOW,
                    "launchGuard anchor=$anchor FAILED " +
                        "${t.javaClass.simpleName} " +
                        "(anchor skipped, safe mode, app continues)"
                )
            } catch (ignored: Throwable) {
                // Logging must never become the crash.
            }
        }
    }
}

/**
 * Listener/callback armour: a Throwable in any system callback
 * (notification, a11y, torch, media, call, receiver) degrades to
 * "that event is dropped" + a class-only log line, never process
 * death. Exception messages are never logged (may embed content).
 */
inline fun safeCallback(name: String, block: () -> Unit) {
    try {
        block()
    } catch (t: Throwable) {
        try {
            DiagLog.log(
                DiagLog.STATE,
                "callback FAILED name=$name ${t.javaClass.simpleName}"
            )
        } catch (ignored: Throwable) { /* never crash in armour */ }
    }
}
