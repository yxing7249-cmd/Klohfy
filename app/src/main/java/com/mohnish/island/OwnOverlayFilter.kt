package com.mohnish.island

/**
 * Own overlay ("displaying over other apps") notification filter.
 *
 * Root cause (diag 2026-12-15 22:06-22:11): the system posts this
 * warning itself, so it does NOT arrive under our package and the
 * `sbn.packageName == packageName` guard in the listener never sees
 * it. Per AOSP (ForegroundServiceController.isSystemAlertNotification)
 * it arrives as pkg="android" with a tag containing
 * "AlertWindowNotification" naming the overlay app; the per-app
 * channel / title likewise name that app. It then fell through to
 * the generic branch and briefly became a gravl card.
 *
 * Narrow by design: only a system poster (android / SystemUI) whose
 * tag, channel, opPkg or title names OUR package/label is filtered.
 * Another app's overlay warning, SystemUI torch, and every ordinary
 * notification pass through untouched. Island only — the shade
 * notification itself is never cancelled.
 */
object OwnOverlayFilter {
    enum class Match { OWN_PACKAGE, TAG_OWN, CHANNEL_OWN, TITLE_OWN }

    val SYSTEM_PKGS = setOf("android", "com.android.systemui")

    fun match(
        pkg: String,
        tag: String?,
        channelId: String?,
        title: String,
        text: String,
        opPkg: String?,
        ownPackage: String,
        ownLabel: String
    ): Match? {
        if (ownPackage.isNotBlank() && pkg == ownPackage) {
            return Match.OWN_PACKAGE
        }
        if (pkg !in SYSTEM_PKGS) return null

        val alertWindowTag = tag?.contains(
            "AlertWindowNotification", ignoreCase = true
        ) == true
        val ownInTag = ownPackage.isNotBlank() &&
            tag?.contains(ownPackage) == true
        val ownInChannel = ownPackage.isNotBlank() &&
            channelId?.contains(ownPackage) == true
        val opIsOwn = ownPackage.isNotBlank() && opPkg == ownPackage
        val alertChannel = channelId?.contains(
            "alert", ignoreCase = true
        ) == true

        if (alertWindowTag && (ownInTag || ownInChannel || opIsOwn)) {
            return Match.TAG_OWN
        }
        if (alertChannel && (ownInChannel || ownInTag || opIsOwn)) {
            return Match.CHANNEL_OWN
        }
        val label = ownLabel.trim()
        if (label.isNotEmpty()) {
            val namesUs = title.contains(label, ignoreCase = true) ||
                text.contains(label, ignoreCase = true)
            val overlayPhrase = title.contains(
                "displaying over other apps", ignoreCase = true
            ) || text.contains(
                "displaying over other apps", ignoreCase = true
            )
            if (namesUs && (alertWindowTag || alertChannel ||
                    overlayPhrase)
            ) {
                return Match.TITLE_OWN
            }
        }
        return null
    }
}
