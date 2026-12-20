package com.mohnish.island

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowSpecTest {
    @Test fun accessibilityOverlayPreferredEvenWithOverlayPermission() {
        assertEquals(2032, WindowSpec.preferredType(true, true))
        assertEquals(2032, WindowSpec.preferredType(true, false))
        assertEquals(2038, WindowSpec.preferredType(false, true))
        assertNull(WindowSpec.preferredType(false, false))
    }

    @Test fun flagsMatchSpec() {
        assertEquals(280, WindowSpec.VISUAL_COLLAPSED_FLAGS)
        assertEquals(262440, WindowSpec.TOUCH_FLAGS)
        // expanded non-reply: layout + not-focusable + blur + dim
        assertEquals(270, WindowSpec.visualExpandedFlags(0.5f, 35, replying = false))
        // replying drops NOT_FOCUSABLE so the keyboard can open
        assertEquals(262, WindowSpec.visualExpandedFlags(0.5f, 35, replying = true))
        assertEquals(3, WindowSpec.cutoutMode(35))
        assertEquals(1, WindowSpec.cutoutMode(29))
    }
}

class PillGestureTest {
    private fun reducer() = PillGestureReducer(
        pillWidthPx = { 224f }, touchSlopPx = 16f, tapMovePx = 24f
    )

    @Test fun quickTap() {
        val r = reducer()
        r.onDown(100f, 40f, 0)
        assertEquals(GestureEffect.Tap, r.onUp(105f, 42f, 120, 1, false))
    }

    @Test fun slowPressIsNotTapAndLongPressFires() {
        val r = reducer()
        r.onDown(100f, 40f, 0)
        assertEquals(GestureEffect.LongPress, r.onLongPressTimeout(102f, 41f))
        assertEquals(GestureEffect.None, r.onUp(102f, 41f, 500, 2, false))
    }

    @Test fun movedPressCancelsLongPress() {
        val r = reducer()
        r.onDown(100f, 40f, 0)
        assertEquals(GestureEffect.None, r.onLongPressTimeout(140f, 40f))
    }

    @Test fun swipeLeftSwapsNextRightSwapsPrevious() {
        val r = reducer()
        r.onDown(150f, 40f, 0)
        r.onMove(90f, 42f) // dx=-60, threshold=max(49.28,28)
        assertEquals(GestureEffect.Swap(1), r.onUp(90f, 42f, 200, 3, false))

        val r2 = reducer()
        r2.onDown(60f, 40f, 0)
        r2.onMove(130f, 40f)
        assertEquals(GestureEffect.Swap(-1), r2.onUp(130f, 40f, 200, 3, false))
    }

    @Test fun subThresholdSwipeCountsAsTap() {
        val r = reducer()
        r.onDown(100f, 40f, 0)
        r.onMove(125f, 40f) // past slop, below threshold
        assertEquals(
            GestureEffect.SpringBack(tapAfter = true),
            r.onUp(125f, 40f, 180, 1, false)
        )
    }

    @Test fun bigSwipeSingleCardOrCapsuleSpringsBackOnly() {
        val r = reducer()
        r.onDown(150f, 40f, 0); r.onMove(80f, 40f)
        assertEquals(
            GestureEffect.SpringBack(tapAfter = false),
            r.onUp(80f, 40f, 200, 1, false)
        )
        val r2 = reducer()
        r2.onDown(150f, 40f, 0); r2.onMove(80f, 40f)
        assertEquals(
            GestureEffect.SpringBack(tapAfter = false),
            r2.onUp(80f, 40f, 200, 3, true)
        )
    }

    @Test fun resistanceIsBounded() {
        val max = PillGestureReducer.resistedOffset(10_000f, 224f)
        assertTrue(max < 0.26f * 224f)
        assertTrue(PillGestureReducer.resistedOffset(-50f, 224f) < 0f)
    }

    @Test fun cancelSpringsBack() {
        val r = reducer()
        r.onDown(100f, 40f, 0); r.onMove(60f, 40f)
        assertEquals(GestureEffect.SpringBack(false), r.onCancel())
    }
}

class BatteryGateTest {
    @Test fun powerConnectedWithStaleStickyShowsImmediately() {
        // Bug 3 regression: sticky still says plugged=0 at plug instant.
        val d = BatteryGate.decide(
            wasCharging = false, chargeCount = -1,
            plugged = false, statusChargingOrFull = false,
            forcePlug = true, forceUnplug = false, integrationEnabled = true
        )
        assertTrue(d.isCharging)
        assertTrue(d.showCard)
    }

    @Test fun processStartAlreadyChargingShows() {
        val d = BatteryGate.decide(
            wasCharging = null, chargeCount = -1,
            plugged = true, statusChargingOrFull = true,
            forcePlug = false, forceUnplug = false, integrationEnabled = true
        )
        assertTrue(d.showCard)
        assertEquals(0, d.chargeCount)
    }

    @Test fun disconnectWithStaleStickyHides() {
        val d = BatteryGate.decide(
            wasCharging = true, chargeCount = 0,
            plugged = true, statusChargingOrFull = true,
            forcePlug = false, forceUnplug = true, integrationEnabled = true
        )
        assertFalse(d.isCharging)
        assertFalse(d.showCard)
    }

    @Test fun replugIncrementsAndShows() {
        val d = BatteryGate.decide(
            wasCharging = false, chargeCount = 0,
            plugged = true, statusChargingOrFull = true,
            forcePlug = true, forceUnplug = false, integrationEnabled = true
        )
        assertEquals(1, d.chargeCount)
        assertTrue(d.showCard)
    }

    @Test fun disabledIntegrationNeverShows() {
        val d = BatteryGate.decide(
            wasCharging = false, chargeCount = -1,
            plugged = true, statusChargingOrFull = true,
            forcePlug = true, forceUnplug = false, integrationEnabled = false
        )
        assertFalse(d.showCard)
    }
}

class PreviewTokensTest {
    @Test fun retapInvalidatesOldTimer() {
        val tokens = PreviewTokens()
        val first = tokens.next("preview_media")
        val second = tokens.next("preview_media")
        assertFalse(tokens.isCurrent("preview_media", first))
        assertTrue(tokens.isCurrent("preview_media", second))
    }
}

class GeometryTest {
    @Test fun uniformPillSizeSingleConstant() {
        // Owner rule: every collapsed pill 136x41, all types/capsules.
        assertEquals(136f, IslandGeometry.PILL_WIDTH_DP, 0.01f)
        assertEquals(41f, IslandGeometry.PILL_HEIGHT_DP, 0.01f)
        assertEquals(136f, IslandGeometry.pillWidthDp(0f, 360f), 0.01f)
        assertEquals(41f, IslandGeometry.pillHeightDp(0f), 0.01f)
        // Calibration delta applies uniformly.
        assertEquals(124f, IslandGeometry.pillWidthDp(-12f, 360f), 0.01f)
        assertEquals(37f, IslandGeometry.pillHeightDp(-4f), 0.01f)
        // Capsule label shrink.
    }

    @Test fun centreClampedOnScreen() {
        val c = IslandGeometry.pillCentreXD("centre", 360f, 112f, 180f, 500f)
        assertTrue(c + 56f <= 360f - 4f + 0.01f)
        // v4.2.0: centre alignment = screen centre (Expressive frame);
        // cutout centre shifted our pill +3-8px right of Expressive.
        val cutout = IslandGeometry.pillCentreXD("centre", 360f, 112f, 160f, 0f)
        assertEquals(180f, cutout, 0.01f)
    }

    @Test fun expandedTopBelowStatusAndCutout() {
        assertEquals(
            52f,
            IslandGeometry.expandedTopDp(true, 36f, 44f, 0f, 8f),
            0.01f
        )
        assertEquals(
            8f,
            IslandGeometry.expandedTopDp(false, 36f, 44f, 0f, 8f),
            0.01f
        )
    }

    @Test fun pillTopCentresOnCutout() {
        assertEquals(0f + 2f, IslandGeometry.pillTopDp(20.5f, 41f, 0f, 36f), 0.01f)
    }
}

class MorphMathTest {
    @Test fun overshootPassesThrough() {
        assertEquals(1.02f, MorphMath.geometryT(1.02f), 0.001f)
        assertEquals(1.03f, MorphMath.geometryT(1.2f), 0.001f)
        assertEquals(-0.03f, MorphMath.geometryT(-0.2f), 0.001f)
    }

    @Test fun contentAlphaWindows() {
        // Study §3: shell first, content last. Expand content
        // 0.45..0.92; collapse gone below 0.30.
        assertEquals(0f, MorphMath.contentAlpha(0.45f, expanding = true), 0.001f)
        assertTrue(MorphMath.contentAlpha(0.7f, expanding = true) in 0.4f..0.7f)
        assertEquals(1f, MorphMath.contentAlpha(0.92f, expanding = true), 0.001f)
        assertEquals(0f, MorphMath.contentAlpha(0.30f, expanding = false), 0.001f)
        assertEquals(1f, MorphMath.contentAlpha(0.65f, expanding = false), 0.001f)
        assertEquals(1f, MorphMath.pillAlpha(0f), 0.001f)
        assertEquals(0f, MorphMath.pillAlpha(0.12f), 0.001f)
        // Shell tint inside the growing shell before text.
        assertEquals(0f, MorphMath.shellTintAlpha(0.25f), 0.001f)
        assertEquals(1f, MorphMath.shellTintAlpha(0.65f), 0.001f)
    }

    @Test fun liquidSurfaceMapping() {
        assertEquals(0.172f, MorphMath.liquidSurfaceFraction(0.90f), 0.001f)
        assertEquals(0.2728f, MorphMath.liquidSurfaceFraction(0.76f), 0.001f)
        assertEquals(0.676f, MorphMath.liquidSurfaceFraction(0.20f), 0.001f)
        assertEquals(0.82f, MorphMath.liquidSurfaceFraction(0f), 0.001f)
    }

    @Test fun curlyRingScallops() {
        val r1 = MorphMath.curlyRadius(40f, 4f, 8, 0f, 0f)
        val r2 = MorphMath.curlyRadius(40f, 4f, 8, (Math.PI / 16).toFloat(), 0f)
        assertTrue(kotlin.math.abs(r2 - r1) > 1f)
    }
}

class AccessibilityParseTest {
    private val pkg = "com.mohnish.island"
    private val cls = "com.mohnish.island.ExpressiveIslandAccessibilityService"

    @Test fun relativeAndQualifiedForms() {
        assertTrue(AccessibilityParse.isEnabled(
            "com.mohnish.island/.ExpressiveIslandAccessibilityService", pkg, cls))
        assertTrue(AccessibilityParse.isEnabled(
            "com.other/.Svc:com.mohnish.island/com.mohnish.island.ExpressiveIslandAccessibilityService",
            pkg, cls))
    }

    @Test fun noSubstringFalsePositives() {
        // Another package merely containing our name/class must not match.
        assertFalse(AccessibilityParse.isEnabled(
            "com.mohnish.island.fake/.ExpressiveIslandAccessibilityService", pkg, cls))
        assertFalse(AccessibilityParse.isEnabled(
            "com.other/com.mohnish.island.ExpressiveIslandAccessibilityService", pkg, cls))
        assertFalse(AccessibilityParse.isEnabled(null, pkg, cls))
        assertFalse(AccessibilityParse.isEnabled("", pkg, cls))
    }
}

class OverlayStatusTest {
    @Test fun grantedNotBoundIsItsOwnState() {
        assertEquals(
            OverlayStatus.GRANTED_NOT_BOUND,
            OverlayStatusLogic.status(2038, true, false, null)
        )
        val text = OverlayStatusLogic.diagnostic(2038, true, false, null, null)
        assertTrue(text.contains("granted but the service is not connected"))
        assertFalse(text.contains("enable Accessibility for"))
    }

    @Test fun boundAndFailedStates() {
        assertEquals(
            OverlayStatus.ACCESSIBILITY_OVERLAY,
            OverlayStatusLogic.status(2032, true, true, null)
        )
        assertEquals(
            OverlayStatus.BOUND_UPGRADE_FAILED,
            OverlayStatusLogic.status(2038, true, true, "BadToken")
        )
        assertEquals(
            OverlayStatus.NOT_GRANTED,
            OverlayStatusLogic.status(2038, false, false, null)
        )
        assertEquals(
            OverlayStatus.NOT_ATTACHED,
            OverlayStatusLogic.status(null, true, false, null)
        )
    }
}

class PillPersistenceTest {
    @Test fun statusPillsNeverAutoHide() {
        for (key in listOf("media", "navigation", "clock", "charging",
            "sports_score", "voice_recorder", "progress_indication", "flashlight")) {
            assertFalse(PillPersistence.autoHideAllowed(key, false, false))
        }
    }

    @Test fun ongoingGenericPersistsTransientHides() {
        // Zomato tracking / WhatsApp upload: ongoing generic notification
        assertFalse(PillPersistence.autoHideAllowed("gravl", true, false))
        // Transient message notification: display-time applies
        assertTrue(PillPersistence.autoHideAllowed("gravl", false, false))
        assertFalse(PillPersistence.autoHideAllowed("gravl", false, true))
    }
}

class ActivityStoresTest {
    @Test fun chargingPlusWhatsAppPostExpireChargingResurfaces() {
        // The every-build bug sequence, at store level.
        var status = mapOf("charging" to "charging")
        var notif = emptyMap<String, String>()
        val (s1, n1) = ActivityStores.upsert(
            status, notif, "notif_wa", "whatsapp",
            ActivityStores.storeFor("gravl", isOngoing = false)
        )
        status = s1; notif = n1
        assertEquals(setOf("charging"), status.keys)
        assertEquals(setOf("notif_wa"), notif.keys)
        // Display-time expiry touches only the notification store.
        notif = ActivityStores.expireNotification(notif, "notif_wa")
        assertTrue(notif.isEmpty())
        assertEquals(setOf("charging"), status.keys)
        // Current falls back to the status activity.
        assertEquals(
            "charging",
            ActivityStores.fallbackId(status.keys.toList(), notif.keys.toList())
        )
    }

    @Test fun ongoingGenericLandsInStatusStoreNoTimer() {
        // WhatsApp upload / Zomato order: ongoing -> status store.
        assertEquals(
            ActivityStores.Store.STATUS,
            ActivityStores.storeFor("gravl", isOngoing = true)
        )
        assertFalse(PillPersistence.autoHideAllowed("gravl", true, false))
    }

    @Test fun statusTypesAndSheetsAreStatusStore() {
        for (key in listOf("charging", "clock", "voice_recorder", "media",
            "navigation", "progress_indication", "sports_score",
            "flashlight", "volume", "brightness", "widget")) {
            assertEquals(
                key, ActivityStores.Store.STATUS,
                ActivityStores.storeFor(key, isOngoing = false)
            )
        }
        assertEquals(
            ActivityStores.Store.NOTIFICATION,
            ActivityStores.storeFor("gravl", isOngoing = false)
        )
    }

    @Test fun reclassificationMovesBetweenStores() {
        // Same notification becomes ongoing (upload starts): moves to
        // status store, leaving no stale copy behind.
        var (status, notif) = ActivityStores.upsert(
            emptyMap(), emptyMap(), "notif_wa", "wa",
            ActivityStores.storeFor("gravl", isOngoing = false)
        )
        val moved = ActivityStores.upsert(
            status, notif, "notif_wa", "wa",
            ActivityStores.storeFor("gravl", isOngoing = true)
        )
        status = moved.first; notif = moved.second
        assertEquals(setOf("notif_wa"), status.keys)
        assertTrue(notif.isEmpty())
    }

    @Test fun groupSummaryCreatesAndRemovesNothing() {
        // Summary handling is a filter in the listener (skip creation);
        // at store level nothing is upserted or removed for it.
        val status = mapOf("charging" to "charging")
        val notif = emptyMap<String, String>()
        assertEquals("charging", ActivityStores.fallbackId(
            status.keys.toList(), notif.keys.toList()))
    }
}

class PanelGateTest {
    @Test fun keywordsMatchClassNamesAndText() {
        // v4.2.19: volume panel coexists with the island.
        assertFalse(PanelGate.isPanelWindow("android.widget.VolumePanel"))
        assertTrue(PanelGate.isVolumePanelWindow("android.widget.VolumePanel"))
        assertTrue(PanelGate.isPanelWindow("com.android.systemui.ScreenRecordingControls"))
        assertTrue(PanelGate.isPanelWindow("SomeWindow", listOf("Screen recording")))
        assertFalse(PanelGate.isPanelWindow("com.whatsapp.Conversation"))
        assertFalse(PanelGate.isPanelWindow(null))
    }

    @Test fun gateAutoClearsOnTimeout() {
        assertTrue(PanelGate.isActive(setAtMs = 1000, nowMs = 3999))
        assertFalse(PanelGate.isActive(setAtMs = 1000, nowMs = 4000))
        assertFalse(PanelGate.isActive(setAtMs = 0, nowMs = 1000))
    }
}

class AttachLogicTest {
    @Test fun staleDetachedViewRecreates() {
        assertEquals(
            AttachLogic.Decision.RECREATE,
            AttachLogic.decide(
                hasView = true, viewAttached = false,
                preferredType = 2032, windowTypeUsed = 2032,
                forceRecreate = false
            )
        )
    }

    @Test fun preferredNullClearsStaleRefs() {
        assertEquals(
            AttachLogic.Decision.CLEAR_AND_WAIT,
            AttachLogic.decide(
                hasView = true, viewAttached = false,
                preferredType = null, windowTypeUsed = 2032,
                forceRecreate = true
            )
        )
    }

    @Test fun healthyAttachedViewReusesUnlessForced() {
        assertEquals(
            AttachLogic.Decision.REUSE,
            AttachLogic.decide(true, true, 2032, 2032, forceRecreate = false)
        )
        assertEquals(
            AttachLogic.Decision.RECREATE,
            AttachLogic.decide(true, true, 2032, 2032, forceRecreate = true)
        )
        assertEquals(
            AttachLogic.Decision.RECREATE,
            AttachLogic.decide(true, true, 2032, 2038, forceRecreate = false)
        )
        assertEquals(
            AttachLogic.Decision.RECREATE,
            AttachLogic.decide(false, false, 2038, null, forceRecreate = false)
        )
    }
}

class StackLayoutTest {
    @Test fun chargingTopRecordingBelowBothFull() {
        // Expressive stack: charging 155 full + recording 135 full.
        val flags = StackLayout.condensedFlags(
            fullHeightsDp = listOf(155, 135),
            condensedHeightsDp = listOf(118, 104),
            capDp = 650f, gapDp = 11f
        )
        assertEquals(listOf(false, false), flags)
    }

    @Test fun beyondThreeCondensedAndCapCondensesBottomUp() {
        // v4.2.4: no condensing at all — overflow scrolls.
        val flags = StackLayout.condensedFlags(
            fullHeightsDp = listOf(155, 155, 135, 196, 235),
            condensedHeightsDp = listOf(118, 155, 104, 104, 168),
            capDp = 500f, gapDp = 11f
        )
        assertEquals(listOf(false, false, false, false, false), flags)
    }
}

class ClockFormatTest {
    @Test fun stopwatchAlwaysHms() {
        assertEquals("00:00:08", ClockFormat.hms(8))
        assertEquals("00:04:05", ClockFormat.normaliseHms("04:05"))
        assertEquals("01:02:03", ClockFormat.normaliseHms("1:02:03"))
        assertEquals("00:00:08", ClockFormat.normaliseHms("00:00:08"))
        assertEquals("00:00:00", ClockFormat.normaliseHms("junk"))
        assertEquals("00:00:00", ClockFormat.normaliseHms(""))
    }
}

class PerimeterArcTest {
    @Test fun sweepEqualsBatteryPercent() {
        assertEquals(0.77f, PerimeterArc.fraction(77), 0.001f)
        assertEquals(0f, PerimeterArc.fraction(-5), 0.001f)
        assertEquals(1f, PerimeterArc.fraction(140), 0.001f)
    }
}

class ChargingColoursTest {
    @Test fun pillBandsExactThresholds() {
        assertEquals(0xFFFF2D55.toInt(), ChargingColours.pillTintArgb(0))
        assertEquals(0xFFFF2D55.toInt(), ChargingColours.pillTintArgb(19))
        assertEquals(0xFFFFC107.toInt(), ChargingColours.pillTintArgb(20))
        assertEquals(0xFFFFC107.toInt(), ChargingColours.pillTintArgb(50))
        assertEquals(0xFF22E570.toInt(), ChargingColours.pillTintArgb(51))
        assertEquals(0xFF22E570.toInt(), ChargingColours.pillTintArgb(100))
    }

    @Test fun bandPalettesExact() {
        for (p in listOf(0, 15, 19)) {
            val pal = ChargingColours.liquidPalette(p)
            assertEquals(0xFFFF2D55.toInt(), pal.main)
            assertEquals(0xFFFF5252.toInt(), pal.topGlow)
            assertEquals(0xFF8E0000.toInt(), pal.deep)
        }
        for (p in listOf(20, 30, 50)) {
            val pal = ChargingColours.liquidPalette(p)
            assertEquals(0xFFFFC107.toInt(), pal.main)
            assertEquals(0xFFFFD54F.toInt(), pal.topGlow)
            assertEquals(0xFFE65100.toInt(), pal.deep)
        }
        // Owner regression: 54/55% was yellow-olive in card.
        for (p in listOf(51, 54, 55, 77, 100)) {
            val pal = ChargingColours.liquidPalette(p)
            assertEquals(0xFF22E570.toInt(), pal.main)
            // Liquid lime stops (study 2026-12-15).
            assertEquals(0xFFC1D382.toInt(), pal.topGlow)
            assertEquals(0xFF626C2A.toInt(), pal.deep)
        }
    }

    @Test fun pillAndCardAlwaysSameColourGroup() {
        for (p in 0..100) {
            assertEquals(
                ChargingColours.pillTintArgb(p),
                ChargingColours.liquidPalette(p).main
            )
        }
        assertEquals(ChargingColours.liquidPalette(0), ChargingColours.liquidPalette(19))
        assertEquals(ChargingColours.liquidPalette(20), ChargingColours.liquidPalette(50))
        assertEquals(ChargingColours.liquidPalette(51), ChargingColours.liquidPalette(100))
        assertTrue(
            ChargingColours.liquidPalette(19).main !=
                ChargingColours.liquidPalette(20).main
        )
        assertTrue(
            ChargingColours.liquidPalette(50).main !=
                ChargingColours.liquidPalette(51).main
        )
        assertEquals(ChargingColours.liquidPalette(0), ChargingColours.liquidPalette(-5))
        assertEquals(ChargingColours.liquidPalette(100), ChargingColours.liquidPalette(140))
    }

}

class DiagLogHashTest {
    // QA defect 2026-12-14: raw card ids embed sbn.key, whose tag can
    // identify a chat. Log formatting must only ever emit the hash.
    private val rawId = "notif_0|com.whatsapp|123|chat-identifier-98765|10123"

    @Test fun idHashIsShortSha256HexAndHidesRawId() {
        val hash = DiagLog.idHash(rawId)
        assertEquals(12, hash.length)
        assertTrue(hash.all { it in '0'..'9' || it in 'a'..'f' })
        assertFalse(hash.contains("whatsapp"))
        assertFalse(hash.contains("chat-identifier"))
        // Deterministic (same card correlates across log lines)...
        assertEquals(hash, DiagLog.idHash(rawId))
        // ...but distinct ids hash distinctly.
        assertTrue(hash != DiagLog.idHash(rawId + "x"))
        assertEquals("null", DiagLog.idHash(null))
    }

    @Test fun logFormattingNeverContainsRawId() {
        val line = "auto-hide fire ${DiagLog.idField(rawId)} " +
            "status=${DiagLog.idsHash(listOf(rawId, "charging"))} " +
            "current=${DiagLog.idHash(rawId)}"
        assertFalse(line.contains(rawId))
        assertFalse(line.contains("chat-identifier"))
        assertFalse(line.contains("com.whatsapp"))
        assertTrue(line.contains("id=${DiagLog.idHash(rawId)}"))
        assertEquals("[]", DiagLog.idsHash(emptyList()))
    }
}


class PillRotationTest {
    // Owner regression 2026-12-14: music+torch+charging, swipe-left
    // cycled music<->torch and charging was unreachable.
    @Test fun threeStatusPillsRotateThroughChargingForward() {
        val ids = listOf("media", "flashlight", "charging")
        var cur: String? = "media"
        val seen = mutableListOf<String?>()
        repeat(3) { cur = PillRotation.nextId(ids, cur, +1); seen += cur }
        assertEquals(listOf("flashlight", "charging", "media"), seen)
    }

    @Test fun backwardRotationWrapsAndReversesForward() {
        val ids = listOf("media", "flashlight", "charging")
        var cur: String? = "media"
        val seen = mutableListOf<String?>()
        repeat(3) { cur = PillRotation.nextId(ids, cur, -1); seen += cur }
        assertEquals(listOf("charging", "flashlight", "media"), seen)
        // Forward then back returns to start, including across the wrap.
        assertEquals("media", PillRotation.nextId(ids,
            PillRotation.nextId(ids, "media", +1), -1))
        assertEquals("charging", PillRotation.nextId(ids,
            PillRotation.nextId(ids, "charging", +1), -1))
    }

    @Test fun fourPillsIncludingNotificationAllReachableBothWays() {
        val ids = listOf("media", "notif_wa", "flashlight", "charging")
        var cur: String? = "media"
        val fwd = mutableListOf<String?>()
        repeat(4) { cur = PillRotation.nextId(ids, cur, +1); fwd += cur }
        assertEquals(listOf("notif_wa", "flashlight", "charging", "media"), fwd)
        val back = mutableListOf<String?>()
        repeat(4) { cur = PillRotation.nextId(ids, cur, -1); back += cur }
        assertEquals(listOf("charging", "flashlight", "notif_wa", "media"), back)
    }

    @Test fun removalOfNonCurrentAndCurrentFallbackThenSwipe() {
        // Torch (non-current) removed: media<->charging both ways.
        val two = listOf("media", "charging")
        assertEquals("charging", PillRotation.nextId(two, "media", +1))
        assertEquals("media", PillRotation.nextId(two, "charging", +1))
        assertEquals("charging", PillRotation.nextId(two, "media", -1))
        // Current removed -> caller fallback re-points to highest-priority
        // status (media); next swipe must still reach charging.
        assertEquals("charging", PillRotation.nextId(two, "media", +1))
        // Notification shown then expired -> sole status pill remains.
        assertEquals("charging",
            PillRotation.nextId(listOf("charging"), "charging", +1))
    }

    @Test fun staleCurrentAndDegenerateLists() {
        val ids = listOf("media", "flashlight", "charging")
        assertEquals("media", PillRotation.nextId(ids, "gone", +1))
        assertEquals("charging", PillRotation.nextId(ids, "gone", -1))
        assertEquals("media", PillRotation.nextId(ids, null, +1))
        assertNull(PillRotation.nextId(emptyList(), null, +1))
        assertEquals("charging",
            PillRotation.nextId(listOf("charging"), "charging", -1))
        assertEquals("flashlight", PillRotation.nextId(ids, "flashlight", 0))
    }
}

class TorchLevelsTest {
    // v4.2.1 torch report §3.2/§6.8: ceil thresholds, level->percent
    // always a real level (max=4 -> 25/50/75/100), never level 0.
    @Test fun ceilMappingAndRealLevelPercents() {
        assertEquals(1, TorchLevels.levelForFraction(0f, 4))
        assertEquals(1, TorchLevels.levelForFraction(0.01f, 4))
        assertEquals(1, TorchLevels.levelForFraction(0.25f, 4))
        assertEquals(2, TorchLevels.levelForFraction(0.26f, 4))
        assertEquals(3, TorchLevels.levelForFraction(0.62f, 4))
        assertEquals(4, TorchLevels.levelForFraction(1f, 4))
        assertEquals(4, TorchLevels.levelForFraction(2f, 4))
        assertEquals(25, TorchLevels.percentForLevel(1, 4))
        assertEquals(50, TorchLevels.percentForLevel(2, 4))
        assertEquals(75, TorchLevels.percentForLevel(3, 4))
        assertEquals(100, TorchLevels.percentForLevel(4, 4))
        assertEquals(0.25f, TorchLevels.fractionForLevel(1, 4), 0.001f)
        assertEquals(1, TorchLevels.levelForFraction(0.5f, 1))
        assertEquals(100, TorchLevels.percentForLevel(1, 1))
        // N=5 (owner panel count): 20/40/60/80/100.
        assertEquals(20, TorchLevels.percentForLevel(1, 5))
        assertEquals(40, TorchLevels.percentForLevel(2, 5))
        assertEquals(60, TorchLevels.percentForLevel(3, 5))
        assertEquals(80, TorchLevels.percentForLevel(4, 5))
        assertEquals(100, TorchLevels.percentForLevel(5, 5))
        assertEquals(1, TorchLevels.levelForFraction(0.01f, 5))
        assertEquals(5, TorchLevels.levelForFraction(1f, 5))
    }
}

class NotificationGateTest {
    // v4.2.1 second pass: never-set = ON/all apps; explicit respected.
    @Test fun neverSetAllowsEveryApp() {
        assertTrue(NotificationGate.appAllowed(false, emptySet(), "com.whatsapp"))
        assertTrue(NotificationGate.appAllowed(false, emptySet(), "com.new.app"))
    }

    @Test fun configuredEmptyAllowsNone() {
        assertFalse(NotificationGate.appAllowed(true, emptySet(), "com.whatsapp"))
    }

    @Test fun configuredSetAllowsMembersOnly() {
        val set = setOf("com.whatsapp")
        assertTrue(NotificationGate.appAllowed(true, set, "com.whatsapp"))
        assertFalse(NotificationGate.appAllowed(true, set, "com.telegram"))
    }

    @Test fun materialiseFirstToggleOffIsAllButOne() {
        val all = listOf("a", "b", "c")
        assertEquals(
            setOf("a", "c"),
            NotificationGate.materialiseToggle(false, emptySet(), all, "b")
        )
        // Configured toggle flips membership only.
        assertEquals(
            setOf("a", "b", "c"),
            NotificationGate.materialiseToggle(true, setOf("a", "c"), all, "b")
        )
    }

    @Test fun disableAllFromUnconfiguredEndsEmptyConfigured() {
        val all = listOf("a", "b", "c")
        val off = NotificationGate.setAll(false, emptySet(), all, enable = false)
        assertEquals(emptySet<String>(), off)
        // …and that empty set, once stored (configured), allows none.
        assertFalse(NotificationGate.appAllowed(true, off, "a"))
        assertEquals(
            setOf("a", "b", "c"),
            NotificationGate.setAll(true, emptySet(), all, enable = true)
        )
    }

    @Test fun importanceFallbacks() {
        // Missing ranking (-1000) must not read as silent: DEFAULT passes.
        val missing = NotificationGate.importance(false, -1000, null)
        assertEquals(3, missing.value)
        assertEquals("default", missing.source)
        // Channel LOW filters.
        val low = NotificationGate.importance(false, -1000, 2)
        assertEquals(2, low.value)
        assertEquals("channel", low.source)
        // Real ranking wins.
        val high = NotificationGate.importance(true, 4, 2)
        assertEquals(4, high.value)
        assertEquals("ranking", high.source)
        // Found but UNSPECIFIED still falls back.
        assertEquals(3, NotificationGate.importance(true, -1000, null).value)
        // Out-of-range channel ignored.
        assertEquals(3, NotificationGate.importance(false, -1000, 9).value)
    }

    @Test fun freshnessGateReplacesReplayAllowed() {
        // v4.2.6: replayAllowed deleted; FreshnessLogic decides.
        val now = 10_000_000L
        fun decide(ageMs: Long, exempt: Boolean = false) =
            FreshnessLogic.creationDecision(
                exemptOngoing = exempt,
                event = FreshnessLogic.EventTime(now - ageMs, false),
                nowMs = now,
                processWatermarkMs = now - 3_600_000,
                connectWatermarkMs = now,
                source = FreshnessLogic.Source.RESCAN,
                seenExists = false,
                novelty = NoveltyLogic.Novelty.UNKNOWN
            )
        assertFalse(decide(3_600_000).create) // hours-old: never
        assertTrue(decide(2_000).create) // arriving now
        assertTrue(decide(3_600_000, exempt = true).create) // live
    }

    @Test fun decisionReasonsInGateOrder() {
        fun decide(
            enabled: Boolean = true, gravl: Boolean = true,
            configured: Boolean = false, apps: Set<String> = emptySet(),
            summary: Boolean = false, ambient: Boolean = false,
            importance: Int = 4, ongoingService: Boolean = false,
            freshOk: Boolean = true
        ) = NotificationGate.decision(
            enabled, gravl, configured, apps, "com.whatsapp",
            summary, ambient, importance, ongoingService, freshOk
        )
        assertEquals("shown", decide())
        assertEquals("notifications_off", decide(enabled = false))
        assertEquals("gravl_off", decide(gravl = false))
        assertEquals("app_not_allowed", decide(configured = true))
        assertEquals("group_summary", decide(summary = true))
        assertEquals("ambient", decide(ambient = true))
        assertEquals("importance_2", decide(importance = 2))
        assertEquals("ongoing_service", decide(ongoingService = true))
        assertEquals("fresh:stale_event", decide(freshOk = false))
    }
}

class HeadsUpLogicTest {
    @Test fun desiredNeedsAllThree() {
        assertTrue(HeadsUpLogic.desired(true, true, true))
        assertFalse(HeadsUpLogic.desired(false, true, true))
        assertFalse(HeadsUpLogic.desired(true, false, true))
        assertFalse(HeadsUpLogic.desired(true, true, false))
    }

    @Test fun applyAndRestoreDecisions() {
        assertEquals(
            HeadsUpLogic.Apply.WRITE_ZERO,
            HeadsUpLogic.applyDecision(null, appliedByUs = false)
        )
        assertEquals(
            HeadsUpLogic.Apply.WRITE_ZERO,
            HeadsUpLogic.applyDecision(1, appliedByUs = false)
        )
        assertEquals(
            HeadsUpLogic.Apply.ALREADY_OURS,
            HeadsUpLogic.applyDecision(0, appliedByUs = true)
        )
        // Externally blocked: never claim it, never restore it to 1.
        assertEquals(
            HeadsUpLogic.Apply.EXTERNALLY_BLOCKED,
            HeadsUpLogic.applyDecision(0, appliedByUs = false)
        )
        assertEquals(
            HeadsUpLogic.Restore.RESTORE_ORIGINAL,
            HeadsUpLogic.restoreDecision(0, appliedByUs = true)
        )
        assertEquals(
            HeadsUpLogic.Restore.NOT_OURS,
            HeadsUpLogic.restoreDecision(0, appliedByUs = false)
        )
        assertEquals(
            HeadsUpLogic.Restore.CHANGED_UNDER_US,
            HeadsUpLogic.restoreDecision(1, appliedByUs = true)
        )
    }
}


class SwipeDismissLogicTest {
    private fun decide(
        offset: Float, velocity: Float = 0f, width: Float = 360f,
        dismissible: Boolean = true
    ) = SwipeDismissLogic.decide(offset, velocity, width, dismissible)

    @Test fun distanceThresholdBothSigns() {
        // v4.2.3 threshold = min(0.30*360, 110) = 108dp.
        for (o in listOf(0f, 40f, 107f, -40f, -107f)) {
            assertEquals(SwipeDismissLogic.Release.SPRING_BACK, decide(o))
        }
        assertEquals(SwipeDismissLogic.Release.DISMISS_RIGHT, decide(108f))
        assertEquals(SwipeDismissLogic.Release.DISMISS_RIGHT, decide(360f))
        assertEquals(SwipeDismissLogic.Release.DISMISS_LEFT, decide(-108f))
        assertEquals(SwipeDismissLogic.Release.DISMISS_LEFT, decide(-200f))
        // Scales with width, capped at 110dp.
        assertEquals(96f, SwipeDismissLogic.thresholdDp(320f), 0.001f)
        assertEquals(108f, SwipeDismissLogic.thresholdDp(360f), 0.001f)
        assertEquals(110f, SwipeDismissLogic.thresholdDp(384f), 0.001f)
        assertEquals(SwipeDismissLogic.Release.SPRING_BACK, decide(95f, width = 320f))
        assertEquals(SwipeDismissLogic.Release.DISMISS_RIGHT, decide(96f, width = 320f))
        assertEquals(
            SwipeDismissLogic.Release.SPRING_BACK, decide(109f, width = 384f)
        )
        assertEquals(
            SwipeDismissLogic.Release.DISMISS_RIGHT, decide(110f, width = 384f)
        )
    }

    @Test fun flingAndCounterFling() {
        // v4.2.3 fling: >=650dp/s and >=32dp, same sign.
        assertEquals(
            SwipeDismissLogic.Release.DISMISS_RIGHT, decide(45f, 900f)
        )
        assertEquals(
            SwipeDismissLogic.Release.DISMISS_RIGHT, decide(32f, 650f)
        )
        assertEquals(SwipeDismissLogic.Release.SPRING_BACK, decide(45f, 649f))
        assertEquals(SwipeDismissLogic.Release.SPRING_BACK, decide(31f, 2000f))
        assertEquals(
            SwipeDismissLogic.Release.DISMISS_LEFT, decide(-45f, -900f)
        )
        // Counter-fling cancels even past distance threshold.
        assertEquals(SwipeDismissLogic.Release.SPRING_BACK, decide(200f, -900f))
        assertEquals(
            SwipeDismissLogic.Release.DISMISS_RIGHT, decide(200f, -300f)
        )
    }

    @Test fun nonDismissibleAndDegenerate() {
        assertEquals(
            SwipeDismissLogic.Release.SPRING_BACK,
            decide(360f, 2000f, dismissible = false)
        )
        assertEquals(SwipeDismissLogic.Release.SPRING_BACK, decide(200f, width = 0f))
        assertEquals(SwipeDismissLogic.Release.SPRING_BACK, decide(200f, width = -5f))
    }

    @Test fun dragAlphaCurve() {
        assertEquals(1f, SwipeDismissLogic.dragAlpha(0f, 360f), 0.001f)
        assertEquals(0.865f, SwipeDismissLogic.dragAlpha(108f, 360f), 0.001f)
        assertEquals(0.55f, SwipeDismissLogic.dragAlpha(360f, 360f), 0.001f)
        assertEquals(0.55f, SwipeDismissLogic.dragAlpha(720f, 360f), 0.001f)
        assertEquals(
            SwipeDismissLogic.dragAlpha(100f, 360f),
            SwipeDismissLogic.dragAlpha(-100f, 360f), 0.001f
        )
    }

    @Test fun dismissModeMatrix() {
        fun m(
            type: String = "gravl", preview: Boolean = false,
            call: Boolean = false, sbn: Boolean = true,
            clearable: Boolean = true, sheet: Boolean = false,
            replyingThis: Boolean = false
        ) = SwipeDismissLogic.dismissMode(
            sbn, preview, type, call, clearable, sheet, replyingThis
        )
        val cancel = SwipeDismissLogic.DismissMode.CANCEL
        val hide = SwipeDismissLogic.DismissMode.HIDE
        val spring = SwipeDismissLogic.DismissMode.SPRING_BACK
        // Generic clearable cancels; ongoing non-clearable hides.
        assertEquals(cancel, m())
        assertEquals(hide, m(clearable = false))
        // Weather / screen-recording shape: gravl ongoing hide-only.
        assertEquals(hide, m(clearable = false))
        // v4.2.4: live types hide-only even when clearable (✕
        // never cancels); gesture is CardGestureLogic.
        for (type in listOf(
            "voice_recorder", "navigation", "sports_score",
            "progress_indication", "clock", "screen_recording"
        )) {
            assertEquals(hide, m(type = type))
            assertEquals(hide, m(type = type, clearable = false))
        }
        // Call hides only, even when clearable.
        assertEquals(hide, m(call = true))
        // Own-source live status hides for the session.
        for (type in listOf("charging", "media", "flashlight")) {
            assertEquals(hide, m(type = type, sbn = false))
        }
        // Sheets spring back.
        for (type in listOf("volume", "brightness", "widget")) {
            assertEquals(spring, m(type = type, sbn = false))
        }
        assertEquals(spring, m(preview = true))
        assertEquals(spring, m(sheet = true))
        assertEquals(spring, m(replyingThis = true))
        // Replying on ANOTHER card does not veto this one.
        assertEquals(cancel, m(replyingThis = false))
        // Slider classification kept for reference.
        assertTrue(SwipeDismissLogic.hasSlider("media", false))
        assertTrue(SwipeDismissLogic.hasSlider("flashlight", true))
        assertFalse(SwipeDismissLogic.hasSlider("flashlight", false))
        assertFalse(SwipeDismissLogic.hasSlider("charging", false))
        // Slider-bounds exclusion (down inside +12dp pad).
        assertTrue(
            SwipeDismissLogic.downInsideSlider(
                100f, 100f, 20f, 80f, 300f, 136f, 12f
            )
        )
        assertFalse(
            SwipeDismissLogic.downInsideSlider(
                100f, 40f, 20f, 80f, 300f, 136f, 12f
            )
        )
    }

    @Test fun nextCurrentIdRules() {
        val ids = listOf("a", "b", "charging")
        assertEquals("b", SwipeDismissLogic.nextCurrentId(ids, "a", "a"))
        assertEquals("a", SwipeDismissLogic.nextCurrentId(ids, "b", "a"))
        assertEquals(
            "b", SwipeDismissLogic.nextCurrentId(ids, "charging", "charging")
        )
        assertNull(SwipeDismissLogic.nextCurrentId(listOf("a"), "a", "a"))
        assertEquals("a", SwipeDismissLogic.nextCurrentId(ids, "gone", "a"))
    }

    @Test fun resistedOffsetAsymptote() {
        // Rubber-band cap ~0.26*112 = 29dp (legacy formula kept).
        val cap = PillGestureReducer.resistedOffset(10000f, 112f)
        assertTrue(cap in 28f..29.2f)
        assertTrue(PillGestureReducer.resistedOffset(-10000f, 112f) in -29.2f..-28f)
        // Study caps: pill drag 18dp, card rubber-band 24dp.
        assertTrue(
            PillGestureReducer.cappedResistedOffset(10000f, 18f) in 17f..18f
        )
        assertTrue(
            PillGestureReducer.cappedResistedOffset(-10000f, 24f) in -24f..-23f
        )
        assertEquals(
            0f, PillGestureReducer.cappedResistedOffset(0f, 18f), 0.001f
        )
    }
}

class ActionMatchTest {
    @Test fun semanticFirstThenLabel() {
        assertEquals(
            ActionMatch.Kind.REPLY, ActionMatch.classify("Whatever", 1)
        )
        assertEquals(
            ActionMatch.Kind.DELETE, ActionMatch.classify("Whatever", 4)
        )
        assertEquals(
            ActionMatch.Kind.ANSWER, ActionMatch.classify("Whatever", 10)
        )
        assertEquals(ActionMatch.Kind.PAUSE, ActionMatch.classify("Pause"))
        assertEquals(ActionMatch.Kind.RESUME, ActionMatch.classify("Resume"))
        assertEquals(ActionMatch.Kind.RESET, ActionMatch.classify("Reset"))
        assertEquals(ActionMatch.Kind.LAP, ActionMatch.classify("Lap"))
        assertEquals(ActionMatch.Kind.DISMISS, ActionMatch.classify("Dismiss"))
        assertEquals(ActionMatch.Kind.ADD_MINUTE, ActionMatch.classify("+1 min"))
        assertEquals(
            ActionMatch.Kind.EXIT, ActionMatch.classify("Exit navigation")
        )
        assertEquals(ActionMatch.Kind.DECLINE, ActionMatch.classify("Decline"))
        assertEquals(ActionMatch.Kind.READ, ActionMatch.classify("Mark as read"))
    }
}

class ClockTimeLogicTest {
    @Test fun chronometerWhenBaseElapsed() {
        val now = 1_000_000L
        // Stopwatch started 65s ago: when = start wall time.
        assertEquals(
            "00:01:05",
            ClockTimeLogic.display(
                isTimer = false, showChronometer = true, countDown = false,
                whenMs = now - 65_000, pausedElapsedMs = 0,
                fallbackText = "", nowWallMs = now
            )
        )
        // Timer ending in 90s.
        assertEquals(
            "01:30",
            ClockTimeLogic.display(
                isTimer = true, showChronometer = true, countDown = true,
                whenMs = now + 90_000, pausedElapsedMs = 0,
                fallbackText = "", nowWallMs = now
            )
        )
    }

    @Test fun pausedFreezesAndBlankNeverRenders() {
        assertEquals(
            "00:00:18",
            ClockTimeLogic.display(
                isTimer = false, showChronometer = false, countDown = false,
                whenMs = 0, pausedElapsedMs = 18_000,
                fallbackText = "", nowWallMs = 999_999
            )
        )
        assertEquals(
            "00:00:00",
            ClockTimeLogic.display(
                isTimer = false, showChronometer = false, countDown = false,
                whenMs = 0, pausedElapsedMs = 0,
                fallbackText = "", nowWallMs = 999_999
            )
        )
        assertEquals(
            "00:00",
            ClockTimeLogic.display(
                isTimer = true, showChronometer = false, countDown = true,
                whenMs = 0, pausedElapsedMs = 0,
                fallbackText = "junk", nowWallMs = 999_999
)
        )
        assertTrue(
            ClockTimeLogic.isPaused(
                listOf(ActionMatch.Kind.RESUME, ActionMatch.Kind.RESET)
            )
        )
        assertFalse(
            ClockTimeLogic.isPaused(
                listOf(ActionMatch.Kind.PAUSE, ActionMatch.Kind.RESET)
            )
        )
    }
}

class TorchRouteLogicTest {
    @Test fun ladderDecisions() {
        assertEquals(
            TorchRouteLogic.Route.PUBLIC,
            TorchRouteLogic.initialRoute(
                4, TorchRouteLogic.Route.UNPROBED, false
            )
        )
        assertEquals(
            TorchRouteLogic.Route.SHELL_API,
            TorchRouteLogic.initialRoute(
                1, TorchRouteLogic.Route.SHELL_API, true
            )
        )
        // Stale version cache re-probes.
        assertEquals(
            TorchRouteLogic.Route.UNPROBED,
            TorchRouteLogic.initialRoute(
                1, TorchRouteLogic.Route.SHELL_API, false
            )
        )
        assertEquals(
            TorchRouteLogic.Route.APP_UNADVERTISED,
            TorchRouteLogic.afterAttempt(true, false, true)
        )
        assertEquals(
            TorchRouteLogic.Route.SHELL_API,
            TorchRouteLogic.afterAttempt(false, true, true)
        )
        assertEquals(
            TorchRouteLogic.Route.NONE,
            TorchRouteLogic.afterAttempt(false, false, true)
        )
        // Shizuku off: never cache NONE.
        assertEquals(
            TorchRouteLogic.Route.UNPROBED,
            TorchRouteLogic.afterAttempt(false, false, false)
        )
        assertTrue(TorchRouteLogic.sliderInteractive(TorchRouteLogic.Route.UNPROBED))
        assertFalse(TorchRouteLogic.sliderInteractive(TorchRouteLogic.Route.NONE))
        assertFalse(TorchRouteLogic.percentHonest(TorchRouteLogic.Route.UNPROBED))
        assertEquals(
            5, TorchRouteLogic.effectiveN(
                TorchRouteLogic.Route.APP_UNADVERTISED, 1, 0
            )
        )
        assertEquals(
            4, TorchRouteLogic.effectiveN(TorchRouteLogic.Route.PUBLIC, 4, 0)
        )
    }
}

class HeadsUpReconcileTest {
    @Test fun desiredUnappliedSelfHeals() {
        // Reboot reset value to 1, appliedByUs still true: repair.
        assertEquals(
            HeadsUpLogic.Reconcile.DRIFT_REPAIR,
            HeadsUpLogic.reconcileDecision(
                desired = true, appliedByUs = true, current = 1,
                mechanismAvailable = true, msSinceLastAttempt = 999_999,
                throttleMs = 60_000, force = false
            )
        )
        // Never applied, explicit toggle set: still applies (no dead state).
        assertEquals(
            HeadsUpLogic.Reconcile.APPLY,
            HeadsUpLogic.reconcileDecision(
                desired = true, appliedByUs = false, current = null,
                mechanismAvailable = true, msSinceLastAttempt = 999_999,
                throttleMs = 60_000, force = false
            )
        )
        // No mechanism: wait, don't fake.
        assertEquals(
            HeadsUpLogic.Reconcile.WAIT,
            HeadsUpLogic.reconcileDecision(
                desired = true, appliedByUs = false, current = 1,
                mechanismAvailable = false, msSinceLastAttempt = 999_999,
                throttleMs = 60_000, force = false
            )
        )
        // Settled: nothing.
        assertEquals(
            HeadsUpLogic.Reconcile.NONE,
            HeadsUpLogic.reconcileDecision(
                desired = true, appliedByUs = true, current = 0,
                mechanismAvailable = true, msSinceLastAttempt = 0,
                throttleMs = 60_000, force = false
            )
        )
        // Explicit OFF restores.
        assertEquals(
            HeadsUpLogic.Reconcile.RESTORE,
            HeadsUpLogic.reconcileDecision(
                desired = false, appliedByUs = true, current = 0,
                mechanismAvailable = true, msSinceLastAttempt = 999_999,
                throttleMs = 60_000, force = false
            )
        )
    }
}

class MediaArtLogicTest {
    @Test
    fun placeholderDiscDetected() {
        // Grey rings on near-black: monochrome, dark uniform corners.
        val px = IntArray(16 * 16) { i ->
            val x = i % 16; val y = i / 16
            val d = kotlin.math.abs(x - 8) + kotlin.math.abs(y - 8)
            if (d % 3 == 0) 0xFF9D9D9D.toInt() else 0xFF0A0F13.toInt()
        }
        // corners are dark ring colour in this synthetic; force corners
        px[0] = 0xFF0A0F13.toInt(); px[15] = 0xFF0A0F13.toInt()
        px[15 * 16] = 0xFF0A0F13.toInt(); px[16 * 16 - 1] = 0xFF0A0F13.toInt()
        assertTrue(MediaArtLogic.isPlaceholder(px))
    }

    @Test
    fun colourfulArtNotPlaceholder() {
        val px = IntArray(16 * 16) { 0xFFB03030.toInt() }
        assertFalse(MediaArtLogic.isPlaceholder(px))
    }

    @Test
    fun bandColoursThreeBandsLegible() {
        val px = IntArray(12 * 12) { i ->
            when {
                i < 4 * 12 -> 0xFF5B3010.toInt()
                i < 8 * 12 -> 0xFF6B6B40.toInt()
                else -> 0xFF7A8160.toInt()
            }
        }
        val bands = MediaArtLogic.bandColours(px, playing = true)
        assertEquals(3, bands.size)
        // Top band stays brownish (r > g > b), never pure black/white.
        val top = bands[0]
        val r = (top shr 16) and 0xFF
        val g = (top shr 8) and 0xFF
        val b = top and 0xFF
        assertTrue(r > g && g > b)
        assertTrue(r in 40..220)
    }

    @Test
    fun nearWhiteArtDarkenedForWhiteText() {
        val px = IntArray(12 * 12) { 0xFFF5F5F5.toInt() }
        val bands = MediaArtLogic.bandColours(px, playing = true)
        val lum = ((bands[0] shr 16) and 0xFF) / 255.0
        assertTrue(lum < 0.92)
    }
}


class SeekScrubLogicTest {
    @Test fun dragIssuesNoSeekReleaseExactlyOne() {
        var state: SeekScrubLogic.State = SeekScrubLogic.onDragStart(0.5f)
        state = SeekScrubLogic.onDrag(state, 0.6f)
        state = SeekScrubLogic.onDrag(state, 0.624f)
        // No seek exists to issue during drag: state is Scrubbing.
        assertTrue(state is SeekScrubLogic.Scrubbing)
        val (next, target) = SeekScrubLogic.onRelease(state, 262_000L, 1000L)
        assertEquals(163_488L, target)
        assertTrue(next is SeekScrubLogic.PendingSeek)
        // Clamped at both ends.
        assertEquals(
            0L, SeekScrubLogic.onRelease(
                SeekScrubLogic.onDrag(0f), 262_000L
            ).second
        )
        assertEquals(
            262_000L, SeekScrubLogic.onRelease(
                SeekScrubLogic.onDrag(1f), 262_000L
            ).second
        )
    }

    @Test fun tapSeeksOnceAndHolds() {
        val (state, target) = SeekScrubLogic.onTap(0.25f, 200_000L, 500L)
        assertEquals(50_000L, target)
        assertTrue(state is SeekScrubLogic.PendingSeek)
    }

    @Test fun cancelAfterMovementIsReleaseWithoutMovementIsNoop() {
        val moved = SeekScrubLogic.onDrag(
            SeekScrubLogic.onDragStart(0.5f), 0.7f
        )
        assertEquals(70_000L, SeekScrubLogic.onCancel(moved, 100_000L).second)
        val still = SeekScrubLogic.onDragStart(0.5f)
        val (state, target) = SeekScrubLogic.onCancel(still, 100_000L)
        assertNull(target)
        assertTrue(state is SeekScrubLogic.Idle)
    }

    @Test fun pendingHoldNeverRegresses() {
        val pending = SeekScrubLogic.PendingSeek(163_488L, 1000L)
        // Stale session far behind, age < 2500: optimistic wins,
        // advancing with wall time while playing.
        assertEquals(
            164_488L,
            SeekScrubLogic.displayedPositionMs(
                pending, 140_000L, 262_000L, 2000L, playing = true
            )
        )
        assertEquals(
            163_488L,
            SeekScrubLogic.displayedPositionMs(
                pending, 140_000L, 262_000L, 2000L, playing = false
            )
        )
    }

    @Test fun pendingConfirmsWithinTolerance() {
        val pending = SeekScrubLogic.PendingSeek(163_488L, 1000L)
        assertEquals(
            162_500L,
            SeekScrubLogic.displayedPositionMs(
                pending, 162_500L, 262_000L, 1500L, playing = true
            )
        )
        assertTrue(
            SeekScrubLogic.onSessionPosition(pending, 162_500L, 1500L)
                is SeekScrubLogic.Idle
        )
        assertTrue(
            SeekScrubLogic.onSessionPosition(pending, 140_000L, 1500L)
                is SeekScrubLogic.PendingSeek
        )
    }

    @Test fun pendingTimesOut() {
        val pending = SeekScrubLogic.PendingSeek(163_488L, 1000L)
        assertEquals(
            140_000L,
            SeekScrubLogic.displayedPositionMs(
                pending, 140_000L, 262_000L, 3500L, playing = true
            )
        )
        assertTrue(
            SeekScrubLogic.onSessionPosition(pending, 140_000L, 3500L)
                is SeekScrubLogic.Idle
        )
    }

    @Test fun trackChangeClearsPending() {
        assertTrue(
            SeekScrubLogic.onTrackChanged(
                SeekScrubLogic.PendingSeek(1000L, 0L)
            ) is SeekScrubLogic.Idle
        )
    }

    @Test fun scrubDisplayedTimes() {
        // Owner's scrub: 0.624 x 262s = 2:43 / -1:38 remaining
        // (spec example said -1:19; 262-163=99s, corrected).
        val scrub = SeekScrubLogic.onDrag(0.624f)
        val pos = SeekScrubLogic.displayedPositionMs(
            scrub, 0L, 262_000L, 0L, playing = true
        )
        assertEquals("2:43", formatMs(pos))
        assertEquals("-1:38", "-" + formatMs(262_000L - pos))
        assertEquals(
            0L, SeekScrubLogic.displayedPositionMs(
                SeekScrubLogic.onDrag(0f), 99L, 262_000L, 0L, true
            )
        )
        assertEquals(
            262_000L, SeekScrubLogic.displayedPositionMs(
                SeekScrubLogic.onDrag(1f), 99L, 262_000L, 0L, true
            )
        )
    }

    @Test fun interpolationPrediction() {
        assertEquals(
            0.51f,
            SeekScrubLogic.predictionFraction(0.5f, 100_000L, true, false),
            0.001f
        )
        assertEquals(
            1f,
            SeekScrubLogic.predictionFraction(0.999f, 100_000L, true, false),
            0.001f
        )
        assertEquals(
            0.5f,
            SeekScrubLogic.predictionFraction(0.5f, 100_000L, false, false),
            0.001f
        )
        assertEquals(
            0.5f,
            SeekScrubLogic.predictionFraction(0.5f, 100_000L, true, true),
            0.001f
        )
    }

    @Test fun fractionXMappingInset() {
        // Width 340, thumb r 4.75: centres stay in [r, width-r].
        assertEquals(4.75f, SeekScrubLogic.fractionToX(0f, 340f, 4.75f), 0.001f)
        assertEquals(335.25f, SeekScrubLogic.fractionToX(1f, 340f, 4.75f), 0.001f)
        assertEquals(0f, SeekScrubLogic.xToFraction(4.75f, 340f, 4.75f), 0.001f)
        assertEquals(1f, SeekScrubLogic.xToFraction(335.25f, 340f, 4.75f), 0.001f)
        assertEquals(
            0.5f,
            SeekScrubLogic.xToFraction(
                SeekScrubLogic.fractionToX(0.5f, 340f, 4.75f), 340f, 4.75f
            ),
            0.001f
        )
    }
}

class SliderGestureLogicTest {
    @Test fun lockDecisions() {
        val none = SliderGestureLogic.Lock.NONE
        val horiz = SliderGestureLogic.Lock.HORIZONTAL
        val abort = SliderGestureLogic.Lock.ABORT
        assertEquals(none, SliderGestureLogic.lock(0f, 0f, 8f))
        assertEquals(horiz, SliderGestureLogic.lock(4f, 4f, 8f))
        assertEquals(abort, SliderGestureLogic.lock(3f, 10f, 8f))
        assertEquals(horiz, SliderGestureLogic.lock(10f, 3f, 8f))
        assertEquals(horiz, SliderGestureLogic.lock(-10f, 3f, 8f))
        assertEquals(abort, SliderGestureLogic.lock(-3f, -10f, 8f))
        assertEquals(none, SliderGestureLogic.lock(2f, 2f, 8f))
        assertEquals(none, SliderGestureLogic.lock(3f, 7f, 8f))
    }

    @Test fun relativeDragFraction() {
        assertEquals(
            0.7f, SliderGestureLogic.fractionForDrag(0.5f, 68f, 340f), 0.001f
        )
        assertEquals(
            1f, SliderGestureLogic.fractionForDrag(0.9f, 340f, 340f), 0.001f
        )
        assertEquals(
            0f, SliderGestureLogic.fractionForDrag(0.1f, -340f, 340f), 0.001f
        )
    }
}

class TorchApplyGateTest {
    private fun decide(
        now: Long, lastApply: Long = 0L, level: Int,
        lastApplied: Int = 0, pending: Int? = null,
        release: Boolean = false
    ) = TorchApplyGate.decide(
        now, lastApply, 55L, level, lastApplied, pending, release
    )

    @Test fun gateTable() {
        val apply = TorchApplyGate.Decision.APPLY
        val queue = TorchApplyGate.Decision.QUEUE
        val skip = TorchApplyGate.Decision.SKIP
        // First seek applies.
        assertEquals(apply, decide(now = 1000, level = 3))
        // Same level, nothing pending: the only skip.
        assertEquals(skip, decide(now = 1000, level = 3, lastApplied = 3))
        // Segment change inside window queues.
        assertEquals(
            queue, decide(now = 1030, lastApply = 1000, level = 4, lastApplied = 3)
        )
        // REGRESSION (v4.2.2 dead drag): segment change after the
        // window with a pending level still APPLIES.
        assertEquals(
            apply,
            decide(
                now = 1200, lastApply = 1000, level = 2,
                lastApplied = 3, pending = 4
            )
        )
        // Trailing fire with pending == lastApplied: no write.
        assertEquals(skip, decide(now = 1200, level = 3, lastApplied = 3))
        // Release flush inside window with new level applies.
        assertEquals(
            apply,
            decide(
                now = 1010, lastApply = 1000, level = 5,
                lastApplied = 3, pending = 4, release = true
            )
        )
        // Release at same level skips.
        assertEquals(
            skip, decide(now = 1010, level = 3, lastApplied = 3, release = true)
        )
        assertEquals(1055L, TorchApplyGate.trailingDueAt(1000L, 55L))
    }
}

class FingerprintSuppressionTest {
    @Test fun fingerprintTickNoiseExcluded() {
        // Weather temperature tick same, condition change differs.
        val w1 = NotificationFingerprint.genericOngoing(
            "weather", "18° Sunny", "Updated 5 min ago", "", "status"
        )
        val w2 = NotificationFingerprint.genericOngoing(
            "weather", "19° Sunny", "Updated 12 min ago", "", "status"
        )
        val w3 = NotificationFingerprint.genericOngoing(
            "weather", "18° Rain", "Updated 5 min ago", "", "status"
        )
        assertEquals(w1, w2)
        assertFalse(w1 == w3)
        // Recorder elapsed excluded (state only), pause differs.
        assertEquals(
            NotificationFingerprint.voice("rec", "recording"),
            NotificationFingerprint.voice("rec", "recording")
        )
        assertFalse(
            NotificationFingerprint.voice("rec", "recording") ==
                NotificationFingerprint.voice("rec", "paused")
        )
        // Progress percent ticks same, complete differs.
        assertEquals(
            NotificationFingerprint.progress("dl", "Downloading file", "40%"),
            NotificationFingerprint.progress("dl", "Downloading file", "80%")
        )
        assertFalse(
            NotificationFingerprint.progress("dl", "Downloading file", "80%") ==
                NotificationFingerprint.progress("dl", "Download complete", "")
        )
        // Nav distance ticks same, instruction differs.
        assertEquals(
            NotificationFingerprint.navigation("maps", "Turn left in 200 m", "Main St"),
            NotificationFingerprint.navigation("maps", "Turn left in 50 m", "Main St")
        )
        assertFalse(
            NotificationFingerprint.navigation("maps", "Turn left", "Main St") ==
                NotificationFingerprint.navigation("maps", "Turn right", "Main St")
        )
        // Sports overs tick same (not in fp), score differs.
        assertEquals(
            NotificationFingerprint.sports("g", "120/3", "", "LIVE"),
            NotificationFingerprint.sports("g", "120/3", "", "LIVE")
        )
        assertFalse(
            NotificationFingerprint.sports("g", "120/3", "", "LIVE") ==
                NotificationFingerprint.sports("g", "121/4", "", "LIVE")
        )
        // WhatsApp: new message timestamp differs, repost same.
        fun wa(ts: Long, text: String) =
            NotificationFingerprint.genericTransient(
                "com.whatsapp", "Chat", text, "", "", "", "", ts, "Chat", 0L
            )
        assertEquals(wa(1000L, "ok"), wa(1000L, "ok"))
        assertFalse(wa(1000L, "ok") == wa(2000L, "ok"))
        // Order ETA same, stage differs.
        assertEquals(
            NotificationFingerprint.genericOngoing(
                "food", "Arriving in 5 min", "Order on the way", "", "status"
            ),
            NotificationFingerprint.genericOngoing(
                "food", "Arriving in 2 min", "Order on the way", "", "status"
            )
        )
        assertFalse(
            NotificationFingerprint.genericOngoing(
                "food", "Out for delivery", "", "", "status"
            ) == NotificationFingerprint.genericOngoing(
                "food", "Delivered", "", "", "status"
            )
        )
    }

    private fun record(
        key: String = "k1", pkg: String = "weather", type: String = "gravl",
        fp: String = "fp1", transient: Boolean = false,
        dismissedAt: Long = 0L, removedAt: Long = 0L
    ) = SuppressionRecord(
        key, pkg, type, fp,
        SwipeDismissLogic.DismissMode.HIDE, dismissedAt, 0L,
        transient, removedAt
    )

    @Test fun suppressionMatchAndResurrect() {
        val records = listOf(record())
        assertEquals(
            SuppressionLogic.Via.KEY,
            SuppressionLogic.match(records, "k1", "weather", "gravl", "fp1")?.second
        )
        // New key (app changed id/tag), same identity: suppressed.
        assertEquals(
            SuppressionLogic.Via.IDENTITY,
            SuppressionLogic.match(records, "k2", "weather", "gravl", "fp1")?.second
        )
        // Different fingerprint: no match, meaningful change found.
        assertNull(
            SuppressionLogic.match(records, "k1", "weather", "gravl", "fp2")
        )
        assertEquals(
            "k1",
            SuppressionLogic.meaningfulChangeRecord(records, "k1", "fp2")?.key
        )
        assertNull(
            SuppressionLogic.meaningfulChangeRecord(records, "k1", "fp1")
        )
        // A different notification from same app never deletes.
        assertNull(
            SuppressionLogic.meaningfulChangeRecord(records, "other", "fp9")
        )
    }

    @Test fun suppressionExpiry() {
        val day = 24L * 60 * 60 * 1000
        // Still active in shade: never expires.
        assertFalse(SuppressionLogic.isExpired(record(), 365 * day))
        // Removed + 24h expires; before that does not.
        assertFalse(
            SuppressionLogic.isExpired(record(removedAt = 1000L), 1000L + day - 1)
        )
        assertTrue(
            SuppressionLogic.isExpired(record(removedAt = 1000L), 1000L + day + 1)
        )
        // Transient cancelled: 7-day TTL from dismissal.
        assertFalse(
            SuppressionLogic.isExpired(
                record(transient = true, dismissedAt = 0L, removedAt = 1000L),
                6 * day
            )
        )
        assertTrue(
            SuppressionLogic.isExpired(
                record(transient = true, dismissedAt = 0L), 7 * day + 1
            )
        )
        // Cap eviction oldest-first.
        val many = (0 until 205).map {
            record(key = "k$it", fp = "fp$it", dismissedAt = it.toLong())
        }
        val pruned = SuppressionLogic.prune(many, 1000L)
        assertEquals(200, pruned.size)
        assertEquals("k5", pruned.first().key)
    }
}

class ChargingStatsLogicTest {
    @Test fun voltageMagnitudeNormalised() {
        assertEquals(4.35f, ChargingStatsLogic.voltage(4350).volts!!, 0.001f)
        assertEquals("mV", ChargingStatsLogic.voltage(4350).scale)
        assertEquals(4.35f, ChargingStatsLogic.voltage(435).volts!!, 0.001f)
        assertEquals(4.4f, ChargingStatsLogic.voltage(44).volts!!, 0.001f)
        assertEquals(4.0f, ChargingStatsLogic.voltage(4).volts!!, 0.001f)
        for (raw in listOf(0, -1, 6, 24, 55, 249, 5501, 10000)) {
            assertNull("raw=$raw", ChargingStatsLogic.voltage(raw).volts)
        }
        assertEquals("4.35 V", ChargingStatsLogic.formatVoltage(
            ChargingStatsLogic.voltage(4350)
        ))
        assertEquals("4.4 V", ChargingStatsLogic.formatVoltage(
            ChargingStatsLogic.voltage(44)
        ))
        assertEquals("", ChargingStatsLogic.formatVoltage(
            ChargingStatsLogic.voltage(0)
        ))
    }

    @Test fun currentLadderAndScales() {
        assertEquals(2.0f, ChargingStatsLogic.current(2_000_000, 0).amps!!, 0.001f)
        assertEquals("uA", ChargingStatsLogic.current(2_000_000, 0).scale)
        assertEquals(2.0f, ChargingStatsLogic.current(2000, 0).amps!!, 0.001f)
        assertEquals("mA", ChargingStatsLogic.current(2000, 0).scale)
        // Sign never blanks the value.
        assertEquals(2.0f, ChargingStatsLogic.current(-2_000_000, 0).amps!!, 0.001f)
        assertEquals(2.0f, ChargingStatsLogic.current(2_000_000, 0).amps!!, 0.001f)
        // Sentinel / zero falls to AVERAGE.
        val avg = ChargingStatsLogic.current(Int.MIN_VALUE, 1_500_000)
        assertEquals("average", avg.source)
        assertEquals(1.5f, avg.amps!!, 0.001f)
        assertEquals(
            "average", ChargingStatsLogic.current(0, 1_500_000).source
        )
        assertNull(ChargingStatsLogic.current(Int.MIN_VALUE, 0).amps)
        assertNull(ChargingStatsLogic.current(5, 5).amps)
    }

    @Test fun wattsGateFormatEnergyDumpsys() {
        assertEquals(18.5f, ChargingStatsLogic.watts(4.35f, 4.25f)!!, 0.1f)
        assertEquals("18.5 W", ChargingStatsLogic.formatWatts(18.54f))
        assertNull(ChargingStatsLogic.watts(null, 2f))
        assertNull(ChargingStatsLogic.watts(4.35f, null))
        assertNull(ChargingStatsLogic.watts(4.35f, 0.01f))
        assertNull(ChargingStatsLogic.watts(4.35f, 100f))
        // 18W for 30s = 0.15Wh = 150,000,000 nWh.
        assertEquals(
            18.0f, ChargingStatsLogic.energyWatts(150_000_000L, 30_000L)!!, 0.1f
        )
        assertNull(ChargingStatsLogic.energyWatts(150_000_000L, 10_000L))
        assertEquals(
            4350,
            ChargingStatsLogic.dumpsysVoltageMv("  voltage: 4350\n  temp: 280")
        )
        assertNull(ChargingStatsLogic.dumpsysVoltageMv("no voltage here"))
        assertEquals(2.0f, ChargingStatsLogic.ema(null, 2.0f), 0.001f)
        assertEquals(1.35f, ChargingStatsLogic.ema(1.0f, 2.0f), 0.001f)
    }
}


class PillTransitionLogicTest {
    @Test fun growInPlan() {
        val plan = PillTransitionLogic.plan(null, "media", expanded = false)
        assertEquals(PillTransitionLogic.Kind.GROW_IN, plan.kind)
        assertEquals(300, plan.growMs)
        assertEquals(165, plan.contentInDelayMs) // content from 55%
        assertEquals(300, plan.totalMs)
    }

    @Test fun shrinkExitPlan() {
        val plan = PillTransitionLogic.plan("media", null, expanded = false)
        assertEquals(PillTransitionLogic.Kind.SHRINK_EXIT, plan.kind)
        assertEquals(80, plan.contentOutMs)
        assertEquals(200, plan.totalMs) // content overlaps shrink
    }

    @Test fun swipeSwapSequence580() {
        val left = PillTransitionLogic.plan(
            "media", "charging", expanded = false, swipeDirection = 1
        )
        assertEquals(PillTransitionLogic.Kind.SWAP, left.kind)
        assertEquals(580, left.totalMs)
        assertEquals(-6f, left.centreShiftDp, 0.001f)
        val right = PillTransitionLogic.plan(
            "media", "charging", expanded = false, swipeDirection = -1
        )
        assertEquals(6f, right.centreShiftDp, 0.001f)
    }

    @Test fun supersedeMiniSequence() {
        val plan = PillTransitionLogic.plan(
            "charging", "gravl:x", expanded = false
        )
        assertEquals(PillTransitionLogic.Kind.SUPERSEDE, plan.kind)
        assertEquals(160, plan.shrinkMs)
        assertEquals(220, plan.growMs)
        assertEquals(0, plan.holdMs)
    }

    @Test fun expandedSyncsAndSameIsNone() {
        assertEquals(
            PillTransitionLogic.Kind.SYNC_EXPANDED,
            PillTransitionLogic.plan("a", "b", expanded = true).kind
        )
        assertEquals(
            PillTransitionLogic.Kind.NONE,
            PillTransitionLogic.plan("a", "a", expanded = false).kind
        )
        assertEquals(
            PillTransitionLogic.Kind.NONE,
            PillTransitionLogic.plan(null, null, expanded = false).kind
        )
    }

    @Test fun growContentAndWidth() {
        assertEquals(0f, PillTransitionLogic.growContentAlpha(0.55f), 0.001f)
        assertEquals(1f, PillTransitionLogic.growContentAlpha(1f), 0.001f)
        assertEquals(28f, PillTransitionLogic.pillWidthDp(0f, 136f), 0.001f)
        assertEquals(136f, PillTransitionLogic.pillWidthDp(1f, 136f), 0.001f)
        assertEquals(82f, PillTransitionLogic.pillWidthDp(0.5f, 136f), 0.001f)
    }

    @Test fun dragDipAndSpringNoOvershoot() {
        assertEquals(1f, PillTransitionLogic.dragContentAlpha(0f, 30f), 0.001f)
        assertEquals(0.55f, PillTransitionLogic.dragContentAlpha(30f, 30f), 0.001f)
        assertEquals(0.55f, PillTransitionLogic.dragContentAlpha(90f, 30f), 0.001f)
        var previous = 40f
        for (ms in 0L..600L step 40L) {
            val x = PillTransitionLogic.springBackOffset(40f, ms)
            assertTrue(x >= 0f) // never passes centre
            assertTrue(x <= previous + 0.001f)
            previous = x
        }
        assertTrue(PillTransitionLogic.springBackOffset(40f, 420) < 0.5f)
    }
}

class StackAnimLogicTest {
    @Test fun enterDelays() {
        assertEquals(0L, StackAnimLogic.enterDelayMs(0))
        assertEquals(110L, StackAnimLogic.enterDelayMs(1))
        assertEquals(170L, StackAnimLogic.enterDelayMs(2))
        assertEquals(230L, StackAnimLogic.enterDelayMs(3))
        assertEquals(290L, StackAnimLogic.enterDelayMs(9))
        assertEquals(0L, StackAnimLogic.addDelayMs(0))
        assertEquals(60L, StackAnimLogic.addDelayMs(2))
    }

    @Test fun collapseBottomUp() {
        // 4 cards: last gone by s=0.75, first lower by s=0.45.
        assertEquals(0f, StackAnimLogic.collapseAlpha(0.75f, 3, 4), 0.001f)
        assertEquals(0f, StackAnimLogic.collapseAlpha(0.45f, 1, 4), 0.001f)
        assertEquals(1f, StackAnimLogic.collapseAlpha(1f, 3, 4), 0.001f)
        // At s=0.6 bottom card is gone, first lower still fading:
        // bottom-up order.
        assertTrue(
            StackAnimLogic.collapseAlpha(0.6f, 3, 4) <
                StackAnimLogic.collapseAlpha(0.6f, 1, 4)
        )
        assertEquals(1f, StackAnimLogic.collapseAlpha(0f, 0, 4), 0.001f)
    }

    @Test fun squashValues() {
        assertEquals(1f, StackAnimLogic.collapseScaleY(1f), 0.001f)
        assertEquals(0.92f, StackAnimLogic.collapseScaleY(0f), 0.001f)
        assertEquals(0f, StackAnimLogic.collapseRiseDp(1f), 0.001f)
        assertEquals(-8f, StackAnimLogic.collapseRiseDp(0f), 0.001f)
    }
}

class CapsuleVisualLogicTest {
    private val allEvents = listOf(
        "LOW_BATTERY_20", "LOW_BATTERY_10", "LOW_BATTERY_5",
        "DEVICE_UNLOCKED", "APP_UPDATED",
        "WIFI_CONNECTED", "WIFI_DISCONNECTED",
        "HEADPHONES_CONNECTED", "HEADPHONES_DISCONNECTED",
        "BLUETOOTH_CONNECTED", "BLUETOOTH_DISCONNECTED",
        "AIRPLANE_MODE_ON", "AIRPLANE_MODE_OFF",
        "HOTSPOT_ENABLED", "HOTSPOT_DISABLED",
        "VPN_ENABLED", "VPN_DISABLED",
        "DND_ENABLED", "DND_DISABLED",
        "ADAPTIVE_BRIGHTNESS_ENABLED", "ADAPTIVE_BRIGHTNESS_DISABLED",
        "DARK_THEME_ENABLED", "DARK_THEME_DISABLED",
        "AUTO_ROTATE_ENABLED", "AUTO_ROTATE_DISABLED",
        "SOUND_PROFILE_SILENT", "SOUND_PROFILE_VIBRATE",
        "SOUND_PROFILE_SOUND", "USB_MOUNTED", "USB_UNMOUNTED"
    )

    @Test fun allThirtyIconOnly() {
        assertEquals(30, allEvents.size)
        val values = allEvents.filter {
            CapsuleVisualLogic.mark(it) == CapsuleVisualLogic.Mark.VALUE
        }
        assertEquals(
            listOf("LOW_BATTERY_20", "LOW_BATTERY_10", "LOW_BATTERY_5"),
            values
        )
        assertEquals("20%", CapsuleVisualLogic.valueText("LOW_BATTERY_20"))
        assertEquals("5%", CapsuleVisualLogic.valueText("LOW_BATTERY_5"))
        assertNull(CapsuleVisualLogic.valueText("WIFI_CONNECTED"))
        // 11 off events + silent cross; 15 on events check.
        assertEquals(
            12, allEvents.count {
                CapsuleVisualLogic.mark(it) == CapsuleVisualLogic.Mark.CROSS
            }
        )
        assertEquals(
            15, allEvents.count {
                CapsuleVisualLogic.mark(it) == CapsuleVisualLogic.Mark.CHECK
            }
        )
    }

    @Test fun offOutlineAndGlyphFullAlpha() {
        assertTrue(CapsuleVisualLogic.isOff("WIFI_DISCONNECTED"))
        assertFalse(CapsuleVisualLogic.isOff("WIFI_CONNECTED"))
        // Measured: off outline #EBEBF5 at 100%, no dimming.
        assertEquals(
            1f, CapsuleVisualLogic.outlineAlpha("VPN_DISABLED"), 0.001f
        )
        assertEquals(
            1f, CapsuleVisualLogic.outlineAlpha("VPN_ENABLED"), 0.001f
        )
        assertEquals(
            1f, CapsuleVisualLogic.glyphAlpha("USB_UNMOUNTED"), 0.001f
        )
        // Glow-stack core is 2.5dp for every capsule.
        assertEquals(
            2.5f,
            CapsuleVisualLogic.outlineStrokeDp("SOUND_PROFILE_VIBRATE"),
            0.001f
        )
        assertEquals(
            2.5f, CapsuleVisualLogic.outlineStrokeDp("WIFI_CONNECTED"),
            0.001f
        )
    }
}

class ProgressAnimLogicTest {
    @Test fun completionTransitionOnly() {
        assertTrue(ProgressAnimLogic.justCompleted(99, 100))
        assertFalse(ProgressAnimLogic.justCompleted(100, 100))
        assertFalse(ProgressAnimLogic.justCompleted(-1, 100))
        assertTrue(ProgressAnimLogic.isComplete(100))
        assertFalse(ProgressAnimLogic.isComplete(99))
    }

    @Test fun chargingArcSweepNoSnap() {
        // Appear / identity change: sweep 0 -> fraction, 550ms,
        // never snap (study 2026-12-15).
        assertEquals(550, ChargingArcLogic.SWEEP_MS)
        assertTrue(ChargingArcLogic.sweepOnAppear(null, "charging"))
        assertTrue(ChargingArcLogic.sweepOnAppear("media", "charging"))
        assertFalse(ChargingArcLogic.sweepOnAppear("charging", "charging"))
        assertFalse(
            ProgressAnimLogic.arcShouldTween(null, "charging", -1f, 0.54f)
        )
        assertFalse(
            ProgressAnimLogic.arcShouldTween("media", "charging", 0f, 0.54f)
        )
        // Percent change under same identity: tween.
        assertTrue(
            ProgressAnimLogic.arcShouldTween("charging", "charging", 0.54f, 0.55f)
        )
        assertFalse(
            ProgressAnimLogic.arcShouldTween("charging", "charging", 0.54f, 0.54f)
        )
    }
}
