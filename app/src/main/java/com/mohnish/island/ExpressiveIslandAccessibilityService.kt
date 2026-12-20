package com.mohnish.island

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream

/**
 * Accessibility service (class name kept per owner decision):
 * overlay window type anchor, Clock sync, system-panel avoidance, screenshot.
 */
class ExpressiveIslandAccessibilityService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        // QA v4.2.7: bind anchors isolated (Throwable -> skip + log).
        LaunchGuard.run("a11y-prefs") { Prefs.init(this) }
        LaunchGuard.run("a11y-diagLog") { DiagLog.init(this) }
        LaunchGuard.run("a11y-log") {
            DiagLog.log(
                DiagLog.A11Y,
                "service connected revivalDeltaMs=" +
                    RevivalLogic.deltaMs(
                        Prefs.revivalStampMs,
                        System.currentTimeMillis()
                    )
            )
        }
        val master = try { Prefs.masterEnabled } catch (t: Throwable) {
            LaunchGuard.run("a11y-masterRead") { throw t }; false
        }
        if (master) {
            LaunchGuard.run("a11y-heartbeat") {
                IslandService.armHeartbeat(this)
            }
            LaunchGuard.run("a11y-service") { IslandService.start(this) }
            LaunchGuard.run("a11y-flashlight") {
                FlashlightSource.start(this, from = "accessibility")
            }
            LaunchGuard.run("a11y-battery") { BatterySource.start(this) }
            LaunchGuard.run("a11y-capsule") { CapsuleHub.start(this) }
            LaunchGuard.run("a11y-media") { MediaSource.start(this) }
        }
        LaunchGuard.run("a11y-headsup") {
            HeadsUpBlock.reapply(this, "accessibility-bind", force = true)
        }
        LaunchGuard.run("a11y-overlay") {
            OverlayController.onAccessibilityBound(this)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        try {
            handleEvent(event)
        } catch (t: Throwable) {
            DiagLog.log(DiagLog.A11Y, "event handler failed ${t.javaClass.simpleName}")
        }
    }

    private fun handleEvent(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString() ?: return
        // Clock sync removed in v4.2.4 (FIX424-CLOCK §5.7): the
        // anchor model ticks digits without reading the Clock UI.
        // System panel avoidance: hide pill only while recorder
        // controls are on top (volume panel coexists, v4.2.19).
        // Match className AND window text with
        // normalised keywords (class names have no spaces, so the old
        // "screen recording" keyword could never match). The gate
        // auto-clears after 3s in OverlayController (root cause 2).
        // Recorder toolbar changed: let the control hub re-classify
        // (throttled inside the hub; other pkgs ignored).
        if (pkg == "com.oplus.screenrecorder" &&
            (event.eventType ==
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
                event.eventType ==
                    AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                event.eventType ==
                    AccessibilityEvent.TYPE_WINDOWS_CHANGED)
        ) {
            RecordingControlHub.onToolbarEvent()
        }
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val className = event.className?.toString()
            val texts = event.text?.map { it?.toString() } ?: emptyList()
            val panel = PanelGate.isPanelWindow(className, texts)
            if (PanelGate.isVolumePanelWindow(className, texts)) {
                // Structure only: island stays visible beside the
                // system volume panel; live pill is not replaced.
                DiagLog.log(
                    DiagLog.GATE,
                    "volumePanel seen pkg=$pkg gate=off " +
                        "hasActivity=" +
                        IslandState.state.value.hasActivity
                )
            }
            OverlayController.setPanelAvoidance(
                panel, source = "$pkg/${className ?: "?"}"
            )
        }
    }

    override fun onInterrupt() { /* no-op */ }

    data class RecordingSnapshot(
        val windowHeaders: List<String>,
        val ownBounds: String,
        val nodeChunks: List<String>,
        val recorderWindowCount: Int,
        val systemUiWindowCount: Int,
        val recorderVerbs: Map<ToolbarNodeLogic.Verb, ToolbarNodeLogic.KindBy>,
        val verbSummary: String,
        val clickableCount: Int,
        val unclassifiedCount: Int,
        val timerSummary: String,
        val recorderTimerSec: Long?,
        val shapeSig: String
    )

    private data class CollectedNode(
        val input: ToolbarNodeLogic.NodeInput,
        val pkg: String,
        val windowIdx: Int
    )

    /**
     * Diag/state snapshot (FIX426-C §6.4/§7): ALL windows
     * enumerated shape-only; nodes walked for recorder + SystemUI
     * windows (cap 120/window, depth ≤12), clickable + label +
     * timer nodes retained, subtree-merged verb per clickable.
     * Raw text/desc/stateDesc never leave this process. No
     * clicking in v4.2.6.
     */
    fun recordingSnapshot(): RecordingSnapshot {
        val headers = mutableListOf<String>()
        var ownBounds = "none"
        val collected = mutableListOf<CollectedNode>()
        var recorderWindows = 0
        var systemUiWindows = 0
        val wins = try { windows } catch (e: Exception) { null }
            ?: emptyList()
        wins.forEachIndexed { winIdx, win ->
            val root = try { win.root } catch (e: Exception) { null }
            val rootPkg = root?.packageName?.toString() ?: ""
            val bounds = Rect()
            try { win.getBoundsInScreen(bounds) } catch (e: Exception) { }
            val pkgLabel = when (rootPkg) {
                packageName -> "own"
                "com.oplus.screenrecorder", "com.android.systemui",
                "android" -> rootPkg
                else -> "other:${DiagLog.idHash(rootPkg).take(8)}"
            }
            if (rootPkg == packageName) {
                ownBounds = "${bounds.width()}x${bounds.height()}" +
                    "@${bounds.left},${bounds.top}"
            }
            headers += "$winIdx:$pkgLabel:${win.type}:${win.layer}:" +
                "focused=${if (win.isFocused) 1 else 0}:" +
                "active=${if (win.isActive) 1 else 0}:" +
                "${bounds.width()}x${bounds.height()}@${bounds.left},${bounds.top}:" +
                "root=${root?.className?.toString()?.substringAfterLast('.') ?: "none"}:" +
                "children=${root?.childCount ?: 0}"
            if (root == null) return@forEachIndexed
            val isRecorder = ScreenRecLogic.isRecorderPackage(rootPkg)
            val isSystemUi = rootPkg == "com.android.systemui"
            if (!isRecorder && !isSystemUi) return@forEachIndexed
            if (isRecorder) recorderWindows++ else systemUiWindows++
            val windowNodes = mutableListOf<CollectedNode>()
            fun merged(node: AccessibilityNodeInfo, depth: Int): Array<String> {
                // text, desc, viewId, stateDesc merged over subtree.
                val out = arrayOf(
                    node.text?.toString() ?: "",
                    node.contentDescription?.toString() ?: "",
                    node.viewIdResourceName ?: "",
                    if (Build.VERSION.SDK_INT >= 30) {
                        node.stateDescription?.toString() ?: ""
                    } else ""
                )
                if (depth < 3) {
                    for (i in 0 until node.childCount) {
                        val child = try {
                            node.getChild(i)
                        } catch (e: Exception) { null } ?: continue
                        val sub = merged(child, depth + 1)
                        for (j in out.indices) {
                            if (out[j].isBlank()) out[j] = sub[j]
                        }
                    }
                }
                return out
            }
            fun walk(
                node: AccessibilityNodeInfo, depth: Int, path: String
            ) {
                if (depth > 12 || windowNodes.size >= 120) return
                val nb = Rect()
                try { node.getBoundsInScreen(nb) } catch (e: Exception) { }
                val text = node.text?.toString() ?: ""
                val desc = node.contentDescription?.toString() ?: ""
                val stateDesc = if (Build.VERSION.SDK_INT >= 30) {
                    node.stateDescription?.toString() ?: ""
                } else ""
                val clickable = node.isClickable && node.isEnabled &&
                    node.isVisibleToUser
                val probe = ToolbarNodeLogic.NodeInput(
                    text = text, desc = desc
                )
                val retain = clickable || text.isNotBlank() ||
                    desc.isNotBlank() || stateDesc.isNotBlank() ||
                    ToolbarNodeLogic.isTimerNode(probe)
                if (retain) {
                    val m = if (clickable) {
                        merged(node, 0)
                    } else arrayOf("", "", "", "")
                    windowNodes += CollectedNode(
                        ToolbarNodeLogic.NodeInput(
                            text = text, desc = desc,
                            viewId = node.viewIdResourceName ?: "",
                            className = node.className?.toString() ?: "",
                            clickable = clickable,
                            left = nb.left, top = nb.top,
                            right = nb.right, bottom = nb.bottom,
                            stateDesc = stateDesc,
                            pkg = rootPkg, windowIdx = winIdx,
                            mergedText = m[0], mergedDesc = m[1],
                            mergedViewId = m[2], mergedStateDesc = m[3],
                            depth = depth, path = path,
                            childCount = node.childCount,
                            longClickable = node.isLongClickable,
                            enabled = node.isEnabled,
                            visible = node.isVisibleToUser,
                            checkable = node.isCheckable,
                            checked = node.isChecked,
                            selected = node.isSelected,
                            focusable = node.isFocusable,
                            actionsMask = try {
                                node.actionList.fold(0) { acc, a ->
                                    acc or a.id
                                }
                            } catch (e: Exception) { 0 }
                        ),
                        rootPkg, winIdx
                    )
                }
                for (i in 0 until node.childCount) {
                    val child = try {
                        node.getChild(i)
                    } catch (e: Exception) { null } ?: continue
                    walk(child, depth + 1, "$path.$i")
                }
            }
            walk(root, 0, "0")
            collected += windowNodes
        }
        // Classification with provenance; state signals only from
        // recorder-package windows.
        val recorderNodes = collected.filter {
            ScreenRecLogic.isRecorderPackage(it.pkg)
        }
        val recorderClassified = ToolbarNodeLogic.classify(
            recorderNodes.map { it.input }
        )
        val allClassified = ToolbarNodeLogic.classify(
            collected.map { it.input }
        )
        val verbSummary = collected.indices.mapNotNull { i ->
            val hit = allClassified.verbs.entries
                .firstOrNull { it.value.first == i } ?: return@mapNotNull null
            "${hit.key.name}@${hit.value.second.name.lowercase()}" +
                ":win${collected[i].windowIdx}:${collected[i].pkg}"
        }.joinToString(",")
        val clickables = collected.filter { it.input.clickable }
        val classifiedIdx = allClassified.verbs.values
            .map { it.first }.toSet()
        val unclassified = collected.indices.count { i ->
            collected[i].input.clickable && i !in classifiedIdx &&
                !ToolbarNodeLogic.isTimerNode(collected[i].input)
        }
        // Timer candidates: shape + wall-clock equality only.
        val wall = java.util.Calendar.getInstance()
        val wallHm = "%d:%02d".format(
            wall.get(java.util.Calendar.HOUR_OF_DAY),
            wall.get(java.util.Calendar.MINUTE)
        )
        val wallHm12 = "%d:%02d".format(
            wall.get(java.util.Calendar.HOUR).let {
                if (it == 0) 12 else it
            },
            wall.get(java.util.Calendar.MINUTE)
        )
        var recorderTimerSec: Long? = null
        val timerSummary = collected.mapNotNull { c ->
            if (!ToolbarNodeLogic.isTimerNode(c.input)) {
                return@mapNotNull null
            }
            val token = c.input.text.trim().ifBlank { c.input.desc.trim() }
            val sec = ElapsedAnchorLogic.parseTimeMs(token)
                ?.div(1000)
            if (ScreenRecLogic.isRecorderPackage(c.pkg) &&
                recorderTimerSec == null
            ) {
                recorderTimerSec = sec
            }
            "win${c.windowIdx}:${c.pkg}:shape=timer:" +
                "equalsWallClock=${token == wallHm || token == wallHm12}:" +
                "proven=${ScreenRecLogic.isRecorderPackage(c.pkg)}"
        }.joinToString(",")
        val nodeStrings = collected.map { c ->
            val n = c.input
            val verb = allClassified.verbs.entries
                .firstOrNull { collected[it.value.first] === c }
            "${n.path}:${n.depth}:" +
                "${n.className.substringAfterLast('.')}:" +
                "${n.viewId.substringAfterLast('/')}:t${n.text.length}:" +
                "d${n.desc.length}:s${n.stateDesc.length}:" +
                "textShape=${RecDiagLogic.textShape(n.text)}:" +
                "descShape=${RecDiagLogic.textShape(n.desc)}:" +
                "click=${if (n.clickable) 1 else 0}:" +
                "longClick=${if (n.longClickable) 1 else 0}:" +
                "enabled=${if (n.enabled) 1 else 0}:" +
                "visible=${if (n.visible) 1 else 0}:" +
                "checkable=${if (n.checkable) 1 else 0}:" +
                "checked=${if (n.checked) 1 else 0}:" +
                "selected=${if (n.selected) 1 else 0}:" +
                "focusable=${if (n.focusable) 1 else 0}:" +
                "actions=${n.actionsMask}:" +
                "${n.right - n.left}x${n.bottom - n.top}@${n.left},${n.top}:" +
                "children=${n.childCount}:" +
                "verb=${verb?.key?.name ?: "none"}:" +
                "verbBy=${verb?.value?.second?.name?.lowercase() ?: "none"}:" +
                "win=${c.windowIdx}:pkg=${c.pkg}"
        }
        val shapeSig = NotificationFingerprint.hash(
            "recshape", "",
            listOf(
                headers.joinToString(","),
                nodeStrings.joinToString(",") {
                    it.replace(Regex("@[0-9]+,[0-9]+"), "@b")
                }
            )
        )
        return RecordingSnapshot(
            windowHeaders = headers,
            ownBounds = ownBounds,
            nodeChunks = RecDiagLogic.chunk(nodeStrings),
            recorderWindowCount = recorderWindows,
            systemUiWindowCount = systemUiWindows,
            recorderVerbs = recorderClassified.verbs
                .mapValues { it.value.second },
            verbSummary = verbSummary,
            clickableCount = clickables.size,
            unclassifiedCount = unclassified,
            timerSummary = timerSummary,
            recorderTimerSec = recorderTimerSec,
            shapeSig = shapeSig
        )
    }


    // ---- v4.2.8 live node control (proven toolbar / dialer) ----
    data class LiveRecorder(
        val expanded: Boolean, val togglePresent: Boolean,
        val endPresent: Boolean, val expandPresent: Boolean,
        val timerSec: Long?,
        // v4.2.9 End confirm signals (owner diag 21:00:47):
        // preview_rootview = recording stopped, share preview up;
        // toolbarPresent = tv_record_time/fl_container still live.
        val previewPresent: Boolean = false,
        val toolbarPresent: Boolean = false,
        val windowPresent: Boolean = false
    )

    private fun recorderRoot(): AccessibilityNodeInfo? {
        val wins = try { windows } catch (e: Exception) { null }
            ?: return null
        for (win in wins) {
            val root = try { win.root } catch (e: Exception) { null }
                ?: continue
            if (root.packageName?.toString() ==
                "com.oplus.screenrecorder"
            ) return root
        }
        return null
    }

    private fun findByIdSuffix(
        root: AccessibilityNodeInfo, suffix: String
    ): AccessibilityNodeInfo? {
        try {
            val hits = root.findAccessibilityNodeInfosByViewId(
                "com.oplus.screenrecorder:id/$suffix"
            )
            if (!hits.isNullOrEmpty()) return hits[0]
        } catch (e: Exception) { }
        var found: AccessibilityNodeInfo? = null
        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (found != null || depth > 12) return
            if ((node.viewIdResourceName ?: "")
                    .substringAfterLast('/') == suffix
            ) { found = node; return }
            for (i in 0 until node.childCount) {
                val c = try { node.getChild(i) } catch (e: Exception) { null }
                    ?: continue
                walk(c, depth + 1)
                if (found != null) return
            }
        }
        walk(root, 0)
        return found
    }

    fun recorderControls(): LiveRecorder {
        // v4.2.9 QA: search ALL recorder windows (toolbar and
        // preview can coexist; first-window-only missed preview).
        val roots = try { windows } catch (e: Exception) { null }
            ?.mapNotNull { win ->
                try { win.root } catch (e: Exception) { null }
            }?.filter {
                it.packageName?.toString() ==
                    "com.oplus.screenrecorder"
            } ?: emptyList()
        if (roots.isEmpty()) {
            return LiveRecorder(false, false, false, false, null)
        }
        fun find(suffix: String) = roots.firstNotNullOfOrNull {
            findByIdSuffix(it, suffix)
        }
        val toggle = find("iv_play_or_pause")
        val end = find("iv_quit_or_finish")
        val expand = find("fl_container")
        val timerNode = find("tv_record_time")
        val preview = find("preview_rootview")
        val token = timerNode?.text?.toString()?.trim()
            ?: timerNode?.contentDescription?.toString()?.trim()
        val sec = token?.let {
            ElapsedAnchorLogic.parseTimeMs(it)?.div(1000)
        }
        fun usable(n: AccessibilityNodeInfo?) =
            n != null && n.isClickable && n.isEnabled && n.isVisibleToUser
        return LiveRecorder(
            expanded = usable(toggle) && usable(end),
            togglePresent = usable(toggle),
            endPresent = usable(end),
            expandPresent = usable(expand),
            timerSec = sec,
            previewPresent = preview != null &&
                preview.isVisibleToUser,
            toolbarPresent =
                (timerNode?.isVisibleToUser == true) ||
                    (expand?.isVisibleToUser == true),
            windowPresent = true
        )
    }

    /** Click a proven recorder toolbar node by exact id suffix.
     *  Re-found at click instant; never cached. */
    fun clickRecorderNode(suffix: String): Boolean {
        val root = recorderRoot() ?: return false
        val node = findByIdSuffix(root, suffix) ?: return false
        if (!node.isClickable || !node.isEnabled ||
            !node.isVisibleToUser
        ) return false
        return try {
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } catch (e: Exception) { false }
    }

    /**
     * v4.2.8 dialer fallback: click the dialer's own Speaker /
     * Mute toggle (the route other island apps use when Telecom
     * ignores AudioManager). Searches only the call app's window,
     * never our overlay. Returns clicked or not.
     */
    fun clickCallAppControl(pkg: String, speaker: Boolean): Boolean {
        val wins = try { windows } catch (e: Exception) { null }
            ?: return false
        val needles = if (speaker) {
            listOf("speaker")
        } else listOf("mute", "unmute")
        for (win in wins) {
            val root = try { win.root } catch (e: Exception) { null }
                ?: continue
            if (root.packageName?.toString() != pkg) continue
            var target: AccessibilityNodeInfo? = null
            fun walk(node: AccessibilityNodeInfo, depth: Int) {
                if (target != null || depth > 14) return
                val hay = listOf(
                    node.text?.toString() ?: "",
                    node.contentDescription?.toString() ?: "",
                    node.viewIdResourceName ?: ""
                ).joinToString(" ").lowercase()
                if (node.isClickable && node.isEnabled &&
                    node.isVisibleToUser &&
                    needles.any { hay.contains(it) } &&
                    !hay.contains("video")
                ) { target = node; return }
                for (i in 0 until node.childCount) {
                    val c = try { node.getChild(i) }
                        catch (e: Exception) { null } ?: continue
                    walk(c, depth + 1)
                    if (target != null) return
                }
            }
            walk(root, 0)
            val t = target
            if (t != null) {
                return try {
                    t.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                } catch (e: Exception) { false }
            }
        }
        return false
    }

    /** Dialer toggle state guess for mute/speaker confirm:
     *  true = on/muted, false = off, null = unknown/absent. */
    fun callAppControlState(pkg: String, speaker: Boolean): Boolean? {
        val wins = try { windows } catch (e: Exception) { null }
            ?: return null
        val needles = if (speaker) listOf("speaker")
            else listOf("mute", "unmute")
        for (win in wins) {
            val root = try { win.root } catch (e: Exception) { null }
                ?: continue
            if (root.packageName?.toString() != pkg) continue
            var result: Boolean? = null
            var seen = false
            fun walk(node: AccessibilityNodeInfo, depth: Int) {
                if (seen || depth > 14) return
                val hay = listOf(
                    node.text?.toString() ?: "",
                    node.contentDescription?.toString() ?: "",
                    node.viewIdResourceName ?: ""
                ).joinToString(" ").lowercase()
                if (node.isClickable && node.isVisibleToUser &&
                    needles.any { hay.contains(it) } &&
                    !hay.contains("video")
                ) {
                    seen = true
                    result = when {
                        node.isCheckable -> node.isChecked
                        node.isSelected -> true
                        hay.contains("unmute") -> true
                        hay.contains("speaker on") ||
                            hay.contains("speaker: on") -> true
                        hay.contains("speaker off") ||
                            hay.contains("speaker: off") -> false
                        else -> null
                    }
                    return
                }
                for (i in 0 until node.childCount) {
                    val c = try { node.getChild(i) }
                        catch (e: Exception) { null } ?: continue
                    walk(c, depth + 1)
                    if (seen) return
                }
            }
            walk(root, 0)
            if (seen) return result
        }
        return null
    }

    override fun onUnbind(intent: Intent?): Boolean {
        DiagLog.log(DiagLog.A11Y, "onUnbind")
        if (instance === this) {
            instance = null
            OverlayController.onAccessibilityUnbound()
        }
        // Toolbar buttons must disappear honestly when a11y dies.
        RecordingControlHub.refresh()
        // Warn if permission revoked (owner decision)
        try {
            Toast.makeText(
                this,
                "Mohnish Island: Accessibility was turned off — island may stop. Re-enable it in Settings.",
                Toast.LENGTH_LONG
            ).show()
        } catch (e: Exception) { /* ignore */ }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        DiagLog.log(DiagLog.A11Y, "onDestroy")
        // v4.1.0 left OverlayController.accessibilityBound=true with a dead
        // context when destroy arrived without unbind; attach then kept
        // trying the dead service and silently fell back.
        if (instance === this) {
            instance = null
            OverlayController.onAccessibilityUnbound()
        }
        super.onDestroy()
    }

    companion object {
        @Volatile var instance: ExpressiveIslandAccessibilityService? = null

        fun isEnabled(context: android.content.Context): Boolean {
            val flat = android.provider.Settings.Secure.getString(
                context.contentResolver,
                android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
            return AccessibilityParse.isEnabled(
                flat, context.packageName,
                ExpressiveIslandAccessibilityService::class.java.name
            )
        }

        /** Granted in Settings AND actually connected in this process. */
        fun isBound(): Boolean = instance != null

        fun takeScreenshot(): Boolean {
            val service = instance ?: return false
            if (Build.VERSION.SDK_INT < 30) return false
            return try {
                service.takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    service.mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(result: ScreenshotResult) {
                            try {
                                val bitmap = Bitmap.wrapHardwareBuffer(
                                    result.hardwareBuffer, result.colorSpace
                                )?.copy(Bitmap.Config.ARGB_8888, false)
                                result.hardwareBuffer.close()
                                if (bitmap != null) {
                                    val dir = File(
                                        android.os.Environment.getExternalStoragePublicDirectory(
                                            android.os.Environment.DIRECTORY_PICTURES
                                        ), "Screenshots"
                                    )
                                    dir.mkdirs()
                                    val file = File(
                                        dir,
                                        "Island_${System.currentTimeMillis()}.png"
                                    )
                                    FileOutputStream(file).use { out ->
                                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                                    }
                                    android.media.MediaScannerConnection.scanFile(
                                        service, arrayOf(file.absolutePath), null, null
                                    )
                                }
                            } catch (e: Exception) { /* ignore */ }
                        }

                        override fun onFailure(errorCode: Int) { /* ignore */ }
                    }
                )
                true
            } catch (e: Exception) {
                false
            }
        }
    }
}
