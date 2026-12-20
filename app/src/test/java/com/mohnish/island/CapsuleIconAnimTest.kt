package com.mohnish.island

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.2.11 animated quick-alert icons + buds + Bluetooth
 * classifier: every event mapped, timelines settle, slash
 * matches the measured visual logic, battery/name honesty.
 */
class CapsuleIconAnimTest {

    @Test
    fun everyCapsuleEventHasAnimatedIcon() {
        assertEquals(30, CapsuleEvent.entries.size)
        CapsuleEvent.entries.forEach { event ->
            assertNotNull(
                event.name,
                CapsuleIconAnimLogic.kindFor(event.name)
            )
        }
        assertNull(CapsuleIconAnimLogic.kindFor("NOPE"))
    }

    @Test
    fun iconMappingSpotChecks() {
        val k = CapsuleIconAnimLogic::kindFor
        assertEquals(
            CapsuleIconAnimLogic.Kind.BATTERY_DRAIN, k("LOW_BATTERY_5")
        )
        assertEquals(
            CapsuleIconAnimLogic.Kind.LOCK_OPEN, k("DEVICE_UNLOCKED")
        )
        assertEquals(
            CapsuleIconAnimLogic.Kind.UPDATE, k("APP_UPDATED")
        )
        assertEquals(
            CapsuleIconAnimLogic.Kind.WIFI_RADIATE, k("WIFI_CONNECTED")
        )
        assertEquals(
            CapsuleIconAnimLogic.Kind.WIFI_COLLAPSE,
            k("WIFI_DISCONNECTED")
        )
        assertEquals(
            CapsuleIconAnimLogic.Kind.BUDS_IN, k("HEADPHONES_CONNECTED")
        )
        assertEquals(
            CapsuleIconAnimLogic.Kind.BUDS_OUT,
            k("HEADPHONES_DISCONNECTED")
        )
        assertEquals(
            CapsuleIconAnimLogic.Kind.BLUETOOTH_DRAW,
            k("BLUETOOTH_CONNECTED")
        )
        assertEquals(
            CapsuleIconAnimLogic.Kind.BELL_SLASH,
            k("SOUND_PROFILE_SILENT")
        )
        assertEquals(
            CapsuleIconAnimLogic.Kind.BELL_WAVES,
            k("SOUND_PROFILE_VIBRATE")
        )
        assertEquals(
            CapsuleIconAnimLogic.Kind.BELL_RING,
            k("SOUND_PROFILE_SOUND")
        )
        assertEquals(
            CapsuleIconAnimLogic.Kind.DARK_MOON, k("DARK_THEME_ENABLED")
        )
        assertEquals(
            CapsuleIconAnimLogic.Kind.USB_UNPLUG, k("USB_UNMOUNTED")
        )
    }

    @Test
    fun timelinesSettleInsideDisplayWindow() {
        CapsuleIconAnimLogic.Kind.entries.forEach { kind ->
            val d = CapsuleIconAnimLogic.durationMs(kind)
            if (kind == CapsuleIconAnimLogic.Kind.UPDATE) {
                assertEquals(3_100L, d)
            } else {
                assertTrue("$kind $d", d in 900L..1_600L)
            }
            assertEquals(0f, CapsuleIconAnimLogic.progressAt(0, kind), 0f)
            assertEquals(0f, CapsuleIconAnimLogic.progressAt(-50, kind), 0f)
            assertEquals(
                1f,
                CapsuleIconAnimLogic.progressAt(d, kind), 0f
            )
            assertEquals(
                1f,
                CapsuleIconAnimLogic.progressAt(d + 5_000, kind), 0f
            )
            var prev = 0f
            var t = 0L
            while (t <= d) {
                val v = CapsuleIconAnimLogic.progressAt(t, kind)
                assertTrue("$kind monotonic", v >= prev - 1e-6f)
                prev = v
                t += 50L
            }
        }
    }

    @Test
    fun slashMatchesVisualLogicForEveryEvent() {
        CapsuleEvent.entries.forEach { event ->
            val kind = CapsuleIconAnimLogic.kindFor(event.name)!!
            assertEquals(
                event.name,
                CapsuleVisualLogic.slash(event.name),
                CapsuleIconAnimLogic.hasSlash(kind)
            )
        }
        assertEquals(0f, CapsuleIconAnimLogic.slashFraction(0f), 0f)
        assertEquals(1f, CapsuleIconAnimLogic.slashFraction(1f), 0f)
    }

    @Test
    fun batteryLevelsAndPhases() {
        assertEquals(
            0.20f,
            CapsuleIconAnimLogic.batteryLevel("LOW_BATTERY_20"), 0f
        )
        assertEquals(
            0.10f,
            CapsuleIconAnimLogic.batteryLevel("LOW_BATTERY_10"), 0f
        )
        assertEquals(
            0.05f,
            CapsuleIconAnimLogic.batteryLevel("LOW_BATTERY_5"), 0f
        )
        assertEquals(
            0f, CapsuleIconAnimLogic.phase(0.2f, 0.5f, 1f), 0f
        )
        assertEquals(
            1f, CapsuleIconAnimLogic.phase(1f, 0.5f, 1f), 0f
        )
        assertEquals(0f, CapsuleIconAnimLogic.swing(1f), 0f)
        assertEquals(0f, CapsuleIconAnimLogic.swing(0f), 0.001f)
    }

    @Test
    fun budsSpringInAndReverseOut() {
        assertEquals(0f, BudsLogic.easeOutBack(1f) - 1f, 0.001f)
        assertTrue(BudsLogic.easeOutBack(0.8f) > 1f) // overshoot
        assertEquals(
            -78f, BudsLogic.connectRotationDeg(0f), 0.01f
        )
        assertEquals(0f, BudsLogic.connectRotationDeg(1f), 0.01f)
        assertEquals(0.35f, BudsLogic.connectScale(0f), 0.01f)
        assertEquals(1f, BudsLogic.connectScale(1f), 0.01f)
        assertEquals(0f, BudsLogic.disconnectRotationDeg(0f), 0f)
        assertTrue(BudsLogic.disconnectRotationDeg(1f) > 0f)
        assertTrue(BudsLogic.disconnectScale(1f) < 1f)
        assertTrue(BudsLogic.disconnectAlpha(1f) < 1f)
    }

    @Test
    fun budsNameAndBatteryHonesty() {
        assertEquals("My Buds", BudsLogic.displayName("  My Buds "))
        assertNull(BudsLogic.displayName("Headphones Connected"))
        assertNull(BudsLogic.displayName("Unknown"))
        assertNull(BudsLogic.displayName(""))
        assertNull(BudsLogic.displayName("AA:BB:CC:DD:EE:FF"))
        assertEquals(85, BudsLogic.validBattery(85))
        assertEquals(0, BudsLogic.validBattery(0))
        assertEquals(100, BudsLogic.validBattery(100))
        assertNull(BudsLogic.validBattery(-1))
        assertNull(BudsLogic.validBattery(101))
        assertNull(BudsLogic.validBattery(null))
    }

    @Test
    fun budsDuplicateConnectSuppressed() {
        assertTrue(BudsLogic.shouldFire(0L, 10_000L))
        assertFalse(BudsLogic.shouldFire(10_000L, 11_000L))
        assertTrue(BudsLogic.shouldFire(10_000L, 13_000L))
    }

    @Test
    fun bluetoothClassifierByClass() {
        assertEquals(
            BtKind.HEADPHONES,
            BtClassifier.classify(
                BtClassifier.MAJOR_AUDIO_VIDEO,
                BtClassifier.DEV_HEADPHONES, null
            )
        )
        assertEquals(
            BtKind.SPEAKER,
            BtClassifier.classify(
                BtClassifier.MAJOR_AUDIO_VIDEO,
                BtClassifier.DEV_LOUDSPEAKER, null
            )
        )
        assertEquals(
            BtKind.CAR,
            BtClassifier.classify(
                BtClassifier.MAJOR_AUDIO_VIDEO,
                BtClassifier.DEV_CAR_AUDIO, null
            )
        )
        assertEquals(
            BtKind.WATCH,
            BtClassifier.classify(
                BtClassifier.MAJOR_WEARABLE,
                BtClassifier.DEV_WEARABLE_WRIST_WATCH, null
            )
        )
        // Peripheral: keyboard 0x40, pointing 0x80, gamepad 0x08.
        assertEquals(
            BtKind.KEYBOARD,
            BtClassifier.classify(BtClassifier.MAJOR_PERIPHERAL, 0x0540, null)
        )
        assertEquals(
            BtKind.MOUSE,
            BtClassifier.classify(BtClassifier.MAJOR_PERIPHERAL, 0x0580, null)
        )
        assertEquals(
            BtKind.GAMEPAD,
            BtClassifier.classify(BtClassifier.MAJOR_PERIPHERAL, 0x0508, null)
        )
        assertEquals(BtKind.GENERIC, BtClassifier.classify(0, 0, null))
        assertEquals(
            BtKind.GENERIC,
            BtClassifier.classify(BtClassifier.MAJOR_PHONE, 0x020C, "Some Phone")
        )
    }

    @Test
    fun bluetoothClassifierByName() {
        // Buds win over the headphones class they report as.
        assertEquals(
            BtKind.BUDS,
            BtClassifier.classify(
                BtClassifier.MAJOR_AUDIO_VIDEO,
                BtClassifier.DEV_HEADPHONES, "Galaxy Buds2"
            )
        )
        assertEquals(BtKind.BUDS, BtClassifier.classify(0, 0, "AirPods Pro"))
        assertEquals(BtKind.WATCH, BtClassifier.classify(0, 0, "Amazfit GTS"))
        assertEquals(BtKind.KEYBOARD, BtClassifier.classify(0, 0, "Keychron K3"))
        assertEquals(BtKind.MOUSE, BtClassifier.classify(0, 0, "MX Master 3"))
        assertEquals(BtKind.GAMEPAD, BtClassifier.classify(0, 0, "DualSense Controller"))
        assertEquals(BtKind.SPEAKER, BtClassifier.classify(0, 0, "JBL Flip 6 Speaker"))
        assertEquals(BtKind.CAR, BtClassifier.classify(0, 0, "Car Audio"))
        assertEquals(BtKind.HEADPHONES, BtClassifier.classify(0, 0, "Sony WH-1000XM5"))
        assertEquals(BtKind.GENERIC, BtClassifier.classify(0, 0, "Mystery Device"))
    }

    @Test
    fun bluetoothAudioToggleRouting() {
        assertTrue(BtClassifier.isAudio(BtKind.BUDS))
        assertTrue(BtClassifier.isAudio(BtKind.HEADPHONES))
        assertTrue(BtClassifier.isAudio(BtKind.SPEAKER))
        assertFalse(BtClassifier.isAudio(BtKind.WATCH))
        assertFalse(BtClassifier.isAudio(BtKind.KEYBOARD))
        assertFalse(BtClassifier.isAudio(BtKind.MOUSE))
        assertFalse(BtClassifier.isAudio(BtKind.GAMEPAD))
        assertFalse(BtClassifier.isAudio(BtKind.CAR))
        assertFalse(BtClassifier.isAudio(BtKind.GENERIC))
        assertEquals(9, BtKind.entries.size)
    }

    @Test
    fun bluetoothClassifierSpecEdges() {
        // Brand alone never decides type.
        assertEquals(BtKind.GENERIC, BtClassifier.classify(0, 0, "JBL"))
        assertEquals(BtKind.GENERIC, BtClassifier.classify(0, 0, "Bose"))
        assertEquals(
            BtKind.SPEAKER,
            BtClassifier.classify(0, BtClassifier.DEV_DISPLAY_LOUDSPEAKER, "TV")
        )
        assertEquals(
            BtKind.HEADPHONES,
            BtClassifier.classify(0, BtClassifier.DEV_HEARING_AID, null)
        )
        assertEquals(
            BtKind.GAMEPAD,
            BtClassifier.classify(0, BtClassifier.DEV_GAMING_TOY, null)
        )
        assertEquals(
            BtKind.GENERIC,
            BtClassifier.classify(0, BtClassifier.DEV_MICROPHONE, null)
        )
        assertEquals(
            BtKind.WATCH,
            BtClassifier.classify(BtClassifier.MAJOR_WEARABLE, 1812, null)
        )
        // Word boundary: "Budapest" is not buds.
        assertEquals(BtKind.GENERIC, BtClassifier.classify(0, 0, "Budapest"))
        // Profile routes.
        assertEquals(
            BtKind.HEADPHONES,
            BtClassifier.classify(0, 0, null, BtProfile.A2DP)
        )
        assertEquals(
            BtKind.HEADPHONES,
            BtClassifier.classify(0, 0, null, BtProfile.LE_AUDIO)
        )
        assertEquals(
            BtKind.CAR,
            BtClassifier.classify(0, BtClassifier.DEV_CAR_AUDIO, null, BtProfile.HFP)
        )
        assertEquals(
            BtKind.KEYBOARD,
            BtClassifier.classify(
                BtClassifier.MAJOR_PERIPHERAL, 0x0540, null,
                BtProfile.HID
            )
        )
        assertEquals(
            BtKind.GENERIC,
            BtClassifier.classify(
                BtClassifier.MAJOR_PERIPHERAL, 0x0500, null,
                BtProfile.HID
            )
        )
        // User override always wins.
        assertEquals(
            BtKind.SPEAKER,
            BtClassifier.classify(0, 0, "Galaxy Buds", BtProfile.ACL, BtKind.SPEAKER)
        )
    }

    @Test
    fun bluetoothStateMachineAndFreshBattery() {
        assertEquals(
            BtStateLogic.Decision.FIRE_CONNECT,
            BtStateLogic.decide(false, true)
        )
        assertEquals(
            BtStateLogic.Decision.SUPPRESS,
            BtStateLogic.decide(true, true)
        )
        assertEquals(
            BtStateLogic.Decision.FIRE_DISCONNECT,
            BtStateLogic.decide(true, false)
        )
        assertEquals(
            BtStateLogic.Decision.SUPPRESS,
            BtStateLogic.decide(false, false)
        )
        assertEquals(
            82, BtStateLogic.freshBattery(82, 1_000L, 2_000L)
        )
        assertNull(
            BtStateLogic.freshBattery(82, 1_000L, 700_000L)
        )
        assertNull(BtStateLogic.freshBattery(-1, 1_000L, 2_000L))
        assertNull(BtStateLogic.freshBattery(82, 0L, 2_000L))
        assertEquals(0, BtStateLogic.batteryBand(80))
        assertEquals(1, BtStateLogic.batteryBand(20))
        assertEquals(2, BtStateLogic.batteryBand(10))
    }

    @Test
    fun bluetoothKindMergeNeverDowngrades() {
        // QA v4.2.11: audio-route default must not replace a
        // specific kind from an earlier ACL/profile report.
        assertEquals(
            BtKind.SPEAKER,
            BtStateLogic.mergeKind(BtKind.SPEAKER, BtKind.HEADPHONES)
        )
        assertEquals(
            BtKind.CAR,
            BtStateLogic.mergeKind(BtKind.CAR, BtKind.GENERIC)
        )
        assertEquals(
            BtKind.BUDS,
            BtStateLogic.mergeKind(BtKind.HEADPHONES, BtKind.BUDS)
        )
        assertEquals(
            BtKind.HEADPHONES,
            BtStateLogic.mergeKind(BtKind.GENERIC, BtKind.HEADPHONES)
        )
        assertEquals(
            BtKind.WATCH,
            BtStateLogic.mergeKind(BtKind.WATCH, BtKind.WATCH)
        )
    }
}
