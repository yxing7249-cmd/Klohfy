package com.mohnish.island

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Logic428Test {
    @Test fun provenToolbarIdsClassifyToggleNotPause() {
        val c = ToolbarNodeLogic.classify(listOf(
            ToolbarNodeLogic.NodeInput(
                clickable = true,
                viewId = "com.oplus.screenrecorder:id/iv_play_or_pause",
                desc = "Pause recording",
                pkg = "com.oplus.screenrecorder"
            ),
            ToolbarNodeLogic.NodeInput(
                clickable = true,
                viewId = "com.oplus.screenrecorder:id/iv_quit_or_finish",
                pkg = "com.oplus.screenrecorder"
            ),
            ToolbarNodeLogic.NodeInput(
                clickable = true,
                viewId = "com.oplus.screenrecorder:id/fl_container",
                pkg = "com.oplus.screenrecorder"
            )
        ))
        assertEquals(0, c.verbs[ToolbarNodeLogic.Verb.TOGGLE]?.first)
        assertEquals(1, c.verbs[ToolbarNodeLogic.Verb.END]?.first)
        assertEquals(2, c.verbs[ToolbarNodeLogic.Verb.EXPAND]?.first)
        assertFalse(ToolbarNodeLogic.Verb.PAUSE in c.verbs)
    }

    @Test fun pstnSpeakerMuteNoAudioRoute() {
        // Owner proof: route A false-positive mute, ignored speaker.
        assertEquals(listOf("D"), CallControlLogic.routes(
            CallControlLogic.Control.SPEAKER,
            CallControlLogic.PkgClass.PSTN, "outgoing",
            hasNotifAction = false, companionBound = false,
            companionCapHold = false, answerPermGranted = false,
            shizukuReady = true, audioModeInCall = true,
            audioMode = 2, a11yBound = true))
        assertTrue(CallControlLogic.routes(
            CallControlLogic.Control.MUTE,
            CallControlLogic.PkgClass.PSTN, "ongoing",
            hasNotifAction = false, companionBound = false,
            companionCapHold = false, answerPermGranted = false,
            shizukuReady = true, audioModeInCall = true,
            audioMode = 2, a11yBound = false).isEmpty())
        // VoIP communication mode keeps audio route.
        assertEquals(listOf("A", "D"), CallControlLogic.routes(
            CallControlLogic.Control.SPEAKER,
            CallControlLogic.PkgClass.VOIP, "ongoing",
            hasNotifAction = false, companionBound = false,
            companionCapHold = false, answerPermGranted = false,
            shizukuReady = false, audioModeInCall = true,
            audioMode = 3, a11yBound = true))
    }

    @Test fun deadKeyStateScoped() {
        val out = CallControlLogic.deadKey(
            "com.oplus.dialer", 2, "outgoing",
            CallControlLogic.Control.SPEAKER)
        val on = CallControlLogic.deadKey(
            "com.oplus.dialer", 2, "ongoing",
            CallControlLogic.Control.SPEAKER)
        assertTrue(out != on)
    }

    @Test fun recordingButtonsDirectOnly() {
        assertEquals(
            listOf("pauseResume", "end"),
            RecDiagLogic.recordingButtons())
    }
}
