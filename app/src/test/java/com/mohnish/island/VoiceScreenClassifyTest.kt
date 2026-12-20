package com.mohnish.island

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-12-15: voice recording was misclassified as screen
 * recording. Screen rec is now only the proven
 * com.oplus.screenrecorder start/init channels; Google
 * Recorder + ColorOS/Oplus voice recorder get the voice card.
 * Generic "recording"/"recorder" signals classify as neither.
 */
class VoiceScreenClassifyTest {

    private fun screenVerdict(
        pkg: String, title: String = "Recording",
        text: String = "00:28", channel: String = ""
    ) = ScreenRecLogic.classify(
        pkg, title, text, "service", ongoing = true,
        showChronometer = true,
        actionKinds = listOf(
            ScreenRecLogic.RecActionKind.PAUSE,
            ScreenRecLogic.RecActionKind.END
        ),
        channelId = channel
    )

    @Test fun colorOsAndGoogleVoiceAreVoiceNeverScreen() {
        for (pkg in listOf(
            "com.coloros.soundrecorder",
            "com.oplus.soundrecorder",
            "com.google.android.apps.recorder",
            "com.google.android.apps.recorder.debug"
        )) {
            // Even on a screen-rec-looking channel with
            // chronometer + pause/stop actions.
            assertEquals(
                pkg, ScreenRecLogic.Verdict.NONE,
                screenVerdict(pkg, channel = "start_record_channel_id")
            )
            assertFalse(
                pkg, ScreenRecLogic.isCandidate(
                    pkg, "Recording", "00:28", "service",
                    ongoing = true, showChronometer = true,
                    actionLabels = listOf("Pause", "Stop"),
                    channelId = "start_record_channel_id"
                )
            )
            assertTrue(
                pkg, VoiceRecLogic.isVoiceRecorder(
                    pkg, "Recording", "00:28",
                    listOf("Pause", "Stop")
                )
            )
            // Paused/saved shapes stay voice too.
            assertTrue(
                pkg, VoiceRecLogic.isVoiceRecorder(
                    pkg, "Recording paused", "00:28"
                )
            )
        }
    }

    @Test fun screenRecOnlyProvenPackageAndChannels() {
        assertEquals(
            ScreenRecLogic.Verdict.CONTROL,
            screenVerdict(
                "com.oplus.screenrecorder",
                title = "Screen recording is running in the background",
                text = "", channel = "start_record_channel_id"
            )
        )
        assertEquals(
            ScreenRecLogic.Verdict.NONE,
            screenVerdict(
                "com.oplus.screenrecorder", title = "", text = "",
                channel = "init_record_channel_id"
            )
        )
        // Other channels / no channel: not screen, not voice.
        for (channel in listOf("", "record_channel", "saved_channel")) {
            assertEquals(
                channel, ScreenRecLogic.Verdict.NONE,
                screenVerdict("com.oplus.screenrecorder", channel = channel)
            )
        }
        assertFalse(
            VoiceRecLogic.isVoiceRecorder(
                "com.oplus.screenrecorder",
                "Screen recording is running in the background", "",
                listOf("Pause", "Stop")
            )
        )
        assertTrue(ScreenRecLogic.isRecorderPackage("com.oplus.screenrecorder"))
        assertFalse(ScreenRecLogic.isRecorderPackage("com.example.screenrecorder"))
        assertFalse(ScreenRecLogic.isRecorderPackage("com.coloros.soundrecorder"))
    }

    @Test fun genericRecordingKeywordPathsClassifyAsNeither() {
        // Bare recording phrases from unknown packages.
        for (title in listOf(
            "Recording…", "Currently recording",
            "Recording in progress", "Recording paused",
            "Screen recording 00:28"
        )) {
            assertFalse(
                title, VoiceRecLogic.isVoiceRecorder(
                    "com.example.app", title, "",
                    listOf("Pause", "Stop")
                )
            )
            assertEquals(
                title, ScreenRecLogic.Verdict.NONE,
                screenVerdict("com.example.app", title = title)
            )
        }
        // Bare "recorder" package hint + actions is not voice.
        assertFalse(
            VoiceRecLogic.isVoiceRecorder(
                "com.example.recorder", "Recording", "00:28",
                listOf("Pause", "Stop")
            )
        )
        // SystemUI / OEM generic recording: not screen either.
        for (pkg in listOf(
            "com.android.systemui", "android",
            "com.oplus.something", "com.coloros.something"
        )) {
            assertEquals(
                pkg, ScreenRecLogic.Verdict.NONE,
                screenVerdict(pkg, title = "Screen recording")
            )
        }
    }

    @Test fun voiceSpecificSignalsStillWork() {
        // Voice/audio/sound phrases from unknown packages.
        for (title in listOf(
            "Voice recording", "Voice memo recording",
            "Audio recording", "Sound recording"
        )) {
            assertTrue(
                title, VoiceRecLogic.isVoiceRecorder(
                    "com.example.app", title, "00:28"
                )
            )
        }
        // Voice package hint needs a real control action.
        assertTrue(
            VoiceRecLogic.isVoiceRecorder(
                "com.example.voicerecorder", "Recording", "00:28",
                listOf("Pause")
            )
        )
        assertFalse(
            VoiceRecLogic.isVoiceRecorder(
                "com.example.voicerecorder", "Recording", "00:28"
            )
        )
        // Screen phrase beats a voice phrase.
        assertFalse(
            VoiceRecLogic.isVoiceRecorder(
                "com.example.app",
                "Screen recording — voice recording", ""
            )
        )
    }

    @Test fun panelGateIgnoresGenericRecordingControls() {
        assertFalse(PanelGate.isPanelWindow("RecordingControls"))
        assertFalse(
            PanelGate.isPanelWindow("SomeWindow", listOf("Recording controls"))
        )
        // Real SystemUI screen-recording controls still match.
        assertTrue(
            PanelGate.isPanelWindow(
                "com.android.systemui.ScreenRecordingControls"
            )
        )
        assertTrue(PanelGate.isPanelWindow("SomeWindow", listOf("Screen recording")))
    }

    @Test fun voicePillArcIsCapsOnly() {
        val segments = PillOutlineLogic.voiceArcSegments()
        assertEquals(2, segments.size)
        // Right cap then left cap; neither covers top/bottom
        // straights, and together they are not the perimeter.
        assertTrue(segments[0].first > 0.10f && segments[0].second < 0.40f)
        assertTrue(segments[1].first > 0.60f && segments[1].second < 0.90f)
        val covered = segments.sumOf { (it.second - it.first).toDouble() }
        assertTrue(covered < 0.40)
    }
}
