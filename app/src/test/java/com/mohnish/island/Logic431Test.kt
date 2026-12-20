package com.mohnish.island

import org.junit.Assert.*
import org.junit.Test

/** v4.2.19: revival, live never auto-hide, Shizuku persist,
 *  YouTube card, instant call routes, download complete,
 *  newest-live priority, uninstall live alert. */
class Logic431Test {

    // 1) Revival timing
    @Test fun revivalNetsAreFastAndBounded() {
        assertEquals(100L, RevivalLogic.IMMEDIATE_ALARM_MS)
        assertTrue(RevivalLogic.retryAllowed(1))
        assertTrue(RevivalLogic.retryAllowed(5))
        assertFalse(RevivalLogic.retryAllowed(6))
        assertFalse(RevivalLogic.retryAllowed(0))
        assertEquals(-1L, RevivalLogic.deltaMs(0L, 5_000L))
        assertEquals(1_200L, RevivalLogic.deltaMs(1_000L, 2_200L))
        assertEquals(0L, RevivalLogic.deltaMs(3_000L, 2_000L))
    }

    // 2) Live pills never auto-hide; only transient notif may
    @Test fun liveTypesNeverAutoHide() {
        for (key in listOf(
            "media", "charging", "navigation", "clock",
            "voice_recorder", "screen_recording", "flashlight",
            "progress_indication", "sports_score", "app_uninstalled"
        )) {
            assertFalse(
                key,
                PillPersistence.autoHideAllowed(key, false, false)
            )
            assertEquals(
                key, ActivityStores.Store.STATUS,
                ActivityStores.storeFor(key, isOngoing = false)
            )
        }
        // Call is GRAVL-typed but live.
        assertFalse(
            PillPersistence.autoHideAllowed(
                "gravl", isOngoing = false, isPreview = false,
                isCall = true
            )
        )
        assertEquals(
            ActivityStores.Store.STATUS,
            ActivityStores.storeFor(
                "gravl", isOngoing = false, isCall = true
            )
        )
        // Ongoing order/upload persists; transient message may hide.
        assertFalse(
            PillPersistence.autoHideAllowed("gravl", true, false)
        )
        assertTrue(
            PillPersistence.autoHideAllowed("gravl", false, false)
        )
    }

    // 3) Shizuku readback script + parse (persisted state source)
    @Test fun shizukuReadbackScriptHasNoWrites() {
        val pkg = "com.mohnish.island"
        val s = ShizukuProtect.readbackScript(pkg)
        assertFalse(s.contains("whitelist +"))
        assertFalse(s.contains("appops set"))
        assertTrue(s.contains("dumpsys deviceidle whitelist"))
        assertTrue(s.contains("cmd appops get $pkg RUN_IN_BACKGROUND"))
        val out = "exit=0\n==WL==\nuser,$pkg,10234\n==OPS==\n" +
            "RUN_IN_BACKGROUND: allow\n" +
            "RUN_ANY_IN_BACKGROUND: allow\n" +
            "START_FOREGROUND: allow\n"
        assertTrue(ShizukuProtect.parse(out, pkg)!!.protected)
        // Revoked state parses unprotected -> persisted flag clears.
        val revoked = "exit=0\n==WL==\ncom.other\n==OPS==\n" +
            "RUN_IN_BACKGROUND: default\n" +
            "RUN_ANY_IN_BACKGROUND: allow\n"
        assertFalse(ShizukuProtect.parse(revoked, pkg)!!.protected)
    }

    // 4) YouTube card presentation
    @Test fun youTubeCardLogic() {
        assertTrue(
            MediaCardLogic.isYouTube("com.google.android.youtube")
        )
        assertFalse(MediaCardLogic.isYouTube("com.spotify.music"))
        assertEquals(
            2, MediaCardLogic.titleMaxLines(
                "com.google.android.youtube"
            )
        )
        assertEquals(
            1, MediaCardLogic.titleMaxLines("com.spotify.music")
        )
        // 16:9 thumbnail box.
        val w = MediaCardLogic.artWidthDp(
            "com.google.android.youtube", condensed = false
        )
        val h = MediaCardLogic.artHeightDp(
            "com.google.android.youtube", condensed = false
        )
        assertTrue(w > h)
        assertEquals(56, MediaCardLogic.artWidthDp("x", false))
        // Dark bands are darker than music bands, never slate-blue.
        val px = IntArray(144) { 0xFF804020.toInt() }
        val dark = MediaArtLogic.darkBandColours(px, playing = true)
        val light = MediaArtLogic.bandColours(px, playing = true)
        fun lum(c: Int) =
            ((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) +
                (c and 0xFF)
        assertTrue(lum(dark[0]) < lum(light[0]))
        assertNotEquals(
            MediaArtLogic.slateGradient, MediaArtLogic.youtubeGradient
        )
    }

    // 5) Fastest call route first
    @Test fun companionRouteFirstForPstn() {
        val answer = CallControlLogic.routes(
            control = CallControlLogic.Control.ANSWER,
            pkgClass = CallControlLogic.PkgClass.PSTN,
            state = "incoming", hasNotifAction = true,
            companionBound = true, companionCapHold = false,
            answerPermGranted = true, shizukuReady = true,
            audioModeInCall = true
        )
        assertEquals(listOf("C", "N", "T"), answer)
        val end = CallControlLogic.routes(
            control = CallControlLogic.Control.END,
            pkgClass = CallControlLogic.PkgClass.PSTN,
            state = "ongoing", hasNotifAction = true,
            companionBound = true, companionCapHold = false,
            answerPermGranted = true, shizukuReady = true,
            audioModeInCall = true
        )
        assertEquals("C", end.first())
    }

    // 6) Download complete: tick briefly, then gone, no resurrect
    @Test fun progressCompleteActions() {
        assertEquals(
            ProgressCompleteLogic.Action.RUNNING,
            ProgressCompleteLogic.action(55, false, true, true)
        )
        assertEquals(
            ProgressCompleteLogic.Action.SHOW_TICK_AND_REMOVE,
            ProgressCompleteLogic.action(100, false, true, true)
        )
        assertEquals(
            ProgressCompleteLogic.Action.KEEP_TICK,
            ProgressCompleteLogic.action(100, true, true, true)
        )
        assertEquals(
            ProgressCompleteLogic.Action.SUPPRESS_REPOST,
            ProgressCompleteLogic.action(100, true, false, true)
        )
        // Rescan replay of an old complete shows nothing.
        assertEquals(
            ProgressCompleteLogic.Action.SUPPRESS_REPOST,
            ProgressCompleteLogic.action(100, false, false, false)
        )
        assertTrue(ProgressCompleteLogic.COMPLETE_HOLD_MS in 1_000..2_500)
        assertTrue(
            ProgressCompleteLogic.isCompleteText(
                "Download complete", "file.apk"
            )
        )
        assertFalse(
            ProgressCompleteLogic.isCompleteText(
                "Downloading file…", "55%"
            )
        )
    }

    // 7) Newest live takes collapsed pill, with guards
    @Test fun newestLiveStealsWithGuards() {
        fun steal(
            isNew: Boolean = true, expanded: Boolean = false,
            currentCall: Boolean = false, newCall: Boolean = false,
            transient: Boolean = false, age: Long = 60_000L
        ) = LivePriorityLogic.shouldSteal(
            isNewCard = isNew, isStatusStore = true,
            isPreview = false, expanded = expanded,
            currentIsCall = currentCall, newIsCall = newCall,
            currentIsTransientNotif = transient,
            currentAgeMs = age, notifDisplayMs = 5_000L
        )
        // Music playing + plug charger: charging steals.
        assertTrue(steal())
        // Updates never steal (swipe choice sticks).
        assertFalse(steal(isNew = false))
        // Expanded reading: no steal.
        assertFalse(steal(expanded = true))
        // Never over a call, except a newer call.
        assertFalse(steal(currentCall = true))
        assertTrue(steal(currentCall = true, newCall = true))
        // Fresh transient notification finishes its window first.
        assertFalse(steal(transient = true, age = 1_000L))
        assertTrue(steal(transient = true, age = 6_000L))
    }

    // 9) Volume panel never hides the island
    @Test fun volumePanelDoesNotGateIsland() {
        assertFalse(
            PanelGate.isPanelWindow(
                "com.android.systemui.volume.VolumeDialog"
            )
        )
        assertFalse(
            PanelGate.isPanelWindow(
                "SomeWindow", listOf("Volume")
            )
        )
        assertTrue(
            PanelGate.isVolumePanelWindow(
                "com.android.systemui.volume.VolumeDialog"
            )
        )
        // Recorder controls still avoid.
        assertTrue(
            PanelGate.isPanelWindow(
                "com.android.systemui.ScreenRecordingControls"
            )
        )
    }

    // 8) Uninstall: genuine only, live type, auto-remove hold
    @Test fun uninstallDetectionAndHold() {
        val removed = "android.intent.action.PACKAGE_REMOVED"
        assertTrue(
            UninstallLogic.isGenuineUninstall(
                removed, replacing = false, dataRemoved = true,
                ownPackage = false
            )
        )
        // Keep-data uninstall is still an uninstall.
        assertTrue(
            UninstallLogic.isGenuineUninstall(
                removed, replacing = false, dataRemoved = false,
                ownPackage = false
            )
        )
        // Update/replace must never trigger the uninstall alert.
        assertFalse(
            UninstallLogic.isGenuineUninstall(
                removed, replacing = true, dataRemoved = false,
                ownPackage = false
            )
        )
        assertFalse(
            UninstallLogic.isGenuineUninstall(
                "android.intent.action.PACKAGE_ADDED",
                replacing = true, dataRemoved = false,
                ownPackage = false
            )
        )
        assertFalse(
            UninstallLogic.isGenuineUninstall(
                removed, replacing = false, dataRemoved = true,
                ownPackage = true
            )
        )
        // Live-alert behaviour + auto-remove after animation.
        assertTrue("app_uninstalled" in CardGestureLogic.LIVE_TYPES)
        assertEquals(
            CardGestureLogic.Gesture.LIVE_REVEAL,
            CardGestureLogic.gestureFor(
                typeKey = "app_uninstalled", hasSbnKey = false,
                isPreview = false, sheetOpen = false,
                replyingThisCard = false, isCall = false,
                clearable = false, isOngoing = true, isOn = false
            )
        )
        assertTrue(UninstallLogic.TOTAL_HOLD_MS > UninstallLogic.ANIM_MS)
        assertTrue(UninstallLogic.TOTAL_HOLD_MS <= 3_000L)
        // Animation phases progress in order.
        assertEquals(0f, UninstallLogic.boxPhase(0f), 0.001f)
        assertEquals(1f, UninstallLogic.boxPhase(1f), 0.001f)
        assertTrue(
            UninstallLogic.lidPhase(0.3f) <
                UninstallLogic.lidPhase(0.9f)
        )
        assertEquals(1f, UninstallLogic.poofPhase(1f), 0.001f)
    }

    // 8b) QA: REMOVED + FULLY_REMOVED handle once per package
    @Test fun uninstallDuplicateRemovalDeduped() {
        // Never handled -> first broadcast alerts.
        assertFalse(UninstallLogic.isDuplicateRemoval(0L, 10_000L))
        // Second broadcast moments later -> duplicate.
        assertTrue(UninstallLogic.isDuplicateRemoval(10_000L, 10_300L))
        assertTrue(
            UninstallLogic.isDuplicateRemoval(
                10_000L, 10_000L + UninstallLogic.DEDUPE_WINDOW_MS
            )
        )
        // Long after (stamp also cleared by PACKAGE_ADDED) -> new.
        assertFalse(
            UninstallLogic.isDuplicateRemoval(
                10_000L, 10_001L + UninstallLogic.DEDUPE_WINDOW_MS
            )
        )
    }

    // 8c) QA: media twin suppressed only when media card renders
    @Test fun mediaTwinSuppressionGate() {
        fun suppress(
            master: Boolean = true, music: Boolean = true,
            chosen: String? = "com.example.player",
            pkg: String = "com.example.player",
            renderable: Boolean = true, hidden: Boolean = false
        ) = MediaTwinLogic.shouldSuppress(
            master, music, chosen, pkg, renderable, hidden
        )
        // Music on + this session renders -> twin suppressed.
        assertTrue(suppress())
        // Music off -> notification must show.
        assertFalse(suppress(music = false))
        assertFalse(suppress(master = false))
        // Another session is the rendered one -> show.
        assertFalse(suppress(chosen = "com.other.player"))
        // No session / no renderable metadata -> show.
        assertFalse(suppress(chosen = null))
        assertFalse(suppress(renderable = false))
        // Live-hide dismissed the media card -> show.
        assertFalse(suppress(hidden = true))
    }
}
