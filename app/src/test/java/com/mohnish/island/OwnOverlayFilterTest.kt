package com.mohnish.island

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OwnOverlayFilterTest {
    private val ownPkg = "com.mohnish.island"
    private val ownLabel = "Mohnish Island"

    private fun match(
        pkg: String, tag: String? = null, channel: String? = null,
        title: String = "", text: String = "", opPkg: String? = null
    ) = OwnOverlayFilter.match(
        pkg, tag, channel, title, text, opPkg, ownPkg, ownLabel
    )

    @Test fun ownPackageFiltered() {
        assertEquals(
            OwnOverlayFilter.Match.OWN_PACKAGE,
            match(ownPkg, title = "Island is running")
        )
    }

    @Test fun systemAlertWindowTagNamingUsFiltered() {
        // AOSP shape: pkg=android, tag carries AlertWindowNotification
        // plus the overlay app's package.
        assertEquals(
            OwnOverlayFilter.Match.TAG_OWN,
            match(
                "android",
                tag = "AlertWindowNotification:$ownPkg:0",
                title = "Mohnish Island is displaying over other apps"
            )
        )
        assertEquals(
            OwnOverlayFilter.Match.TAG_OWN,
            match(
                "com.android.systemui",
                tag = "AlertWindowNotification",
                opPkg = ownPkg
            )
        )
    }

    @Test fun alertChannelNamingUsFiltered() {
        assertEquals(
            OwnOverlayFilter.Match.CHANNEL_OWN,
            match("android", channel = "ALR:alert:$ownPkg")
        )
    }

    @Test fun titleNamingUsFilteredWhenTagHasNoPackage() {
        assertEquals(
            OwnOverlayFilter.Match.TITLE_OWN,
            match(
                "android",
                tag = "AlertWindowNotification:0",
                title = "Mohnish Island is displaying over other apps",
                text = "Tap to open settings"
            )
        )
        assertEquals(
            OwnOverlayFilter.Match.TITLE_OWN,
            match(
                "android",
                title = "Mohnish Island is displaying over other apps"
            )
        )
    }

    @Test fun otherAppsOverlayWarningKept() {
        assertNull(
            match(
                "android",
                tag = "AlertWindowNotification:com.whatsapp:0",
                channel = "ALR:alert:com.whatsapp",
                title = "WhatsApp is displaying over other apps",
                opPkg = "com.whatsapp"
            )
        )
    }

    @Test fun ordinaryNotificationsKept() {
        // Message app, even mentioning us / the overlay phrase.
        assertNull(
            match(
                "com.whatsapp", channel = "messages",
                title = "Mohnish Island is displaying over other apps"
            )
        )
        // SystemUI torch and other system notifications.
        assertNull(
            match(
                "com.android.systemui", channel = "torch",
                title = "Torch is on"
            )
        )
        assertNull(
            match(
                "android", channel = "usb",
                title = "USB debugging connected"
            )
        )
        // System notification naming us without any overlay signal.
        assertNull(
            match(
                "android", channel = "foreground_service",
                title = "Mohnish Island is running"
            )
        )
    }
}
