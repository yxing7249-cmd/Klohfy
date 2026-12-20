package com.mohnish.island

import android.content.Context
import android.content.SharedPreferences

/** All preferences, keys/defaults transcribed from the feature spec. */
object Prefs {
    @Volatile private var spRef: SharedPreferences? = null

    // Null-safe: before init (or if init failed under LaunchGuard)
    // every read returns its default and writes land in memory,
    // instead of UninitializedPropertyAccessException crash-looping
    // a listener/a11y bind. init() swaps in the real store.
    private val fallback = InMemorySharedPreferences()
    private val sp: SharedPreferences get() = spRef ?: fallback

    fun init(context: Context) {
        if (spRef != null) return
        synchronized(this) {
            if (spRef != null) return
            try {
                val real = context.applicationContext
                    .getSharedPreferences(
                        "expressive_island_preferences",
                        Context.MODE_PRIVATE
                    )
                // Writes made against the in-memory fallback
                // before init landed are newer than disk; carry
                // them over instead of silently reverting them
                // (QA v4.2.10).
                val pending = fallback.all
                if (pending.isNotEmpty()) {
                    val editor = real.edit()
                    for ((k, v) in pending) when (v) {
                        is Boolean -> editor.putBoolean(k, v)
                        is Int -> editor.putInt(k, v)
                        is Long -> editor.putLong(k, v)
                        is Float -> editor.putFloat(k, v)
                        is String -> editor.putString(k, v)
                        is Set<*> -> editor.putStringSet(
                            k, v.filterIsInstance<String>().toSet()
                        )
                    }
                    editor.apply()
                }
                spRef = real
                migrateCalibration()
                migrateThemeMode()
            } catch (t: Throwable) {
                spRef = null // stay on in-memory defaults
                try {
                    DiagLog.log(
                        DiagLog.STATE,
                        "prefs init FAILED ${t.javaClass.simpleName} " +
                            "(in-memory defaults)"
                    )
                } catch (ignored: Throwable) { }
            }
        }
    }

    /**
     * v4.1 calibration model change: base pill geometry is baked in
     * (136 x 41dp, uniform v4.2.2) and calibration values are pure deltas from 0.
     * Stored v4.0.x values (which shrank the owner's pill to ~100x32dp
     * and pushed cards over the status bar) are reset once.
     */
    private fun migrateCalibration() {
        if (sp.getInt("calibration_version", 1) >= 2) return
        val e = sp.edit()
        for (profile in listOf("portrait", "landscape", "unfolded_portrait", "unfolded_landscape")) {
            e.remove("calibration_${profile}_enabled")
                .remove("calibration_${profile}_alignment")
                .remove("calibration_${profile}_horizontal")
                .remove("calibration_${profile}_vertical")
                .remove("calibration_${profile}_width")
                .remove("calibration_${profile}_height")
                .remove("calibration_${profile}_expanded_below_status")
        }
        e.putInt("calibration_version", 2).apply()
    }

    /**
     * v4.2.11: the Appearance Theme row was dead before (written,
     * never read), so any stored Light/Dark was not a real choice.
     * Reset to System once so system dark/light drives every
     * settings screen; choices made after this are kept.
     */
    private fun migrateThemeMode() {
        val version = sp.getInt("theme_mode_migration_v4211", 0)
        if (version >= 1) return
        sp.edit()
            .putString(
                "theme_mode",
                SettingsThemeLogic.migratedMode(
                    sp.getString("theme_mode", "System") ?: "System",
                    version
                )
            )
            .putInt("theme_mode_migration_v4211", 1)
            .apply()
    }

    // ---- ColorOS keep-alive checklist (user-confirmed where no API) ----
    fun keepAliveConfirmed(key: String): Boolean =
        sp.getBoolean("keepalive_$key", false)
    fun setKeepAliveConfirmed(key: String, v: Boolean) =
        sp.edit().putBoolean("keepalive_$key", v).apply()

    val raw: SharedPreferences get() = sp

    var setupComplete: Boolean
        get() = sp.getBoolean("setup_complete", false)
        set(v) = sp.edit().putBoolean("setup_complete", v).apply()

    var masterEnabled: Boolean
        get() = sp.getBoolean("master_enabled", true)
        set(v) = sp.edit().putBoolean("master_enabled", v).apply()

    fun integrationEnabled(key: String): Boolean = sp.getBoolean("${key}_enabled", true)

    /** Message alerts used to share the "gravl" key (that key is
     *  now the Gravl rest timer). Until the owner touches the new
     *  Message alerts switch, respect their old Gravl toggle so an
     *  upgrade never silently re-enables message cards. */
    fun messageAlertsEnabled(): Boolean =
        if (sp.contains("message_alerts_enabled")) {
            sp.getBoolean("message_alerts_enabled", true)
        } else {
            sp.getBoolean("gravl_enabled", true)
        }

    /** A nav candidate was seen while Directions was off (v4.2.5):
     *  surfaced in Live activities so the off switch is never a
     *  silent cliff. */
    var navSeenWhileOff: Boolean
        get() = sp.getBoolean("nav_seen_while_off", false)
        set(v) = sp.edit().putBoolean("nav_seen_while_off", v).apply()
    fun setIntegrationEnabled(key: String, v: Boolean) =
        sp.edit().putBoolean("${key}_enabled", v).apply()

    // v4.2.26: cardOrder parse cached by stored string — it was
    // re-split/re-merged on every priorityIndex() call (per card,
    // per sort, per recomposition). Index map cached alongside.
    @Volatile private var cardOrderCacheKey: String? = null
    @Volatile private var cardOrderCache: List<String> = emptyList()
    @Volatile private var cardOrderIndexCache: Map<String, Int> =
        emptyMap()

    /** Priority order of integration keys. */
    var cardOrder: List<String>
        get() {
            val stored = sp.getString("card_order", null)
            if (stored == cardOrderCacheKey &&
                cardOrderCache.isNotEmpty()
            ) {
                return cardOrderCache
            }
            val parsed = stored?.split(",")
                ?.filter { it.isNotBlank() } ?: emptyList()
            val defaults = DEFAULT_ORDER
            val merged = (parsed.filter { it in defaults } +
                defaults.filter { it !in parsed })
            cardOrderCacheKey = stored
            cardOrderCache = merged
            cardOrderIndexCache = merged.withIndex()
                .associate { (i, k) -> k to i }
            return merged
        }
        set(v) {
            cardOrderCacheKey = null
            cardOrderCache = emptyList()
            cardOrderIndexCache = emptyMap()
            sp.edit().putString("card_order", v.joinToString(","))
                .apply()
        }

    /** Priority index of [key] in cardOrder, or -1. Cached. */
    fun cardOrderIndex(key: String): Int {
        cardOrder // ensure cache warm
        return cardOrderIndexCache[key] ?: -1
    }

    /** OTP copy pill (v4.2.26): default ON, opt-out in
     *  Notifications settings. Code is in-memory only. */
    var otpCopyEnabled: Boolean
        get() = sp.getBoolean("otp_copy_enabled", true)
        set(v) = sp.edit().putBoolean("otp_copy_enabled", v).apply()

    var themeMode: String
        get() = sp.getString("theme_mode", "System") ?: "System"
        set(v) = sp.edit().putString("theme_mode", v).apply()

    var pureBlack: Boolean
        get() = sp.getBoolean("pure_black", false)
        set(v) = sp.edit().putBoolean("pure_black", v).apply()

    /** Pure black island (v4.2.22, user request): island/cards
     *  fully black, no grey outline. Separate from settings
     *  pure black theme. Default off = current look. */
    var pureBlackIsland: Boolean
        get() = sp.getBoolean("pure_black_island", false)
        set(v) = sp.edit().putBoolean("pure_black_island", v).apply()

    /** Telegram join popup shown once (v4.2.22). */
    var telegramPopupShown: Boolean
        get() = sp.getBoolean("telegram_popup_shown", false)
        set(v) = sp.edit().putBoolean("telegram_popup_shown", v).apply()

    var showOnLockScreen: Boolean
        get() = sp.getBoolean("show_on_lock_screen", false)
        set(v) = sp.edit().putBoolean("show_on_lock_screen", v).apply()

    // v4.2.19: paused media never auto-hides (locked rule); the old
    // media_inactive_pill_duration_seconds setting is retired.

    /** Shizuku protection last VERIFIED by readback (v4.2.19).
     *  Persisted so reopening Setup shows Protected without a
     *  re-tap; re-measured on screen entry, never assumed. */
    var shizukuProtectedVerified: Boolean
        get() = sp.getBoolean("shizuku_protected_verified", false)
        set(v) = sp.edit().putBoolean("shizuku_protected_verified", v).apply()

    var shizukuProtectedAtMs: Long
        get() = sp.getLong("shizuku_protected_at_ms", 0L)
        set(v) = sp.edit().putLong("shizuku_protected_at_ms", v).apply()

    /** Revival stamp: wall ms of last onTaskRemoved, committed
     *  synchronously so it survives the kill it precedes. */
    var revivalStampMs: Long
        get() = sp.getLong("revival_task_removed_ms", 0L)
        set(v) {
            sp.edit().putLong("revival_task_removed_ms", v).commit()
        }

    /** Capsule display time chips: 2/5/10/20/30. */
    var capsuleDurationSeconds: Int
        get() = sp.getInt("capsule_event_duration", 2)
        set(v) = sp.edit().putInt("capsule_event_duration", v).apply()

    var burnInEnabled: Boolean
        get() = sp.getBoolean("adaptive_burn_in_enabled", true)
        set(v) = sp.edit().putBoolean("adaptive_burn_in_enabled", v).apply()

    var burnInLevel: String
        get() = sp.getString("adaptive_burn_in_level", "Balanced") ?: "Balanced"
        set(v) = sp.edit().putString("adaptive_burn_in_level", v).apply()

    // v4.2.1 owner order: ON unless explicitly turned off. contains()
    // distinguishes never-chosen (absent -> ON/all apps) from an
    // explicit stored choice, which is respected exactly on upgrade.
    var notificationsEnabled: Boolean
        get() = sp.getBoolean("notifications_enabled", true)
        set(v) = sp.edit().putBoolean("notifications_enabled", v).apply()

    val notificationsEnabledSet: Boolean get() = sp.contains("notifications_enabled")

    /** Hide phone banners: desired ON when never set; explicit OFF respected. */
    var blockAndroidBanner: Boolean
        get() = sp.getBoolean("block_android_banner", true)
        set(v) = sp.edit().putBoolean("block_android_banner", v).apply()

    val blockAndroidBannerSet: Boolean get() = sp.contains("block_android_banner")

    var headsUpAppliedByUs: Boolean
        get() = sp.getBoolean("heads_up_applied_by_us", false)
        set(v) = sp.edit().putBoolean("heads_up_applied_by_us", v).apply()

    var headsUpOriginalPresent: Boolean
        get() = sp.getBoolean("heads_up_original_present", false)
        set(v) = sp.edit().putBoolean("heads_up_original_present", v).apply()

    var headsUpOriginalValue: Int
        get() = sp.getInt("heads_up_original_value", 1)
        set(v) = sp.edit().putInt("heads_up_original_value", v).apply()

    var notificationMode: String
        get() = sp.getString("notification_mode", "minimized") ?: "minimized"
        set(v) = sp.edit().putString("notification_mode", v).apply()

    var notificationAutoHideSeconds: Int
        get() = sp.getInt("notification_auto_hide_duration", 5)
        set(v) = sp.edit().putInt("notification_auto_hide_duration", v).apply()

    var notificationApps: Set<String>
        get() = sp.getStringSet("notification_enabled_apps", emptySet()) ?: emptySet()
        set(v) = sp.edit().putStringSet("notification_enabled_apps", v).apply()

    /** Unconfigured (key absent) = ALL apps allowed; configured (even
     *  empty) = exactly that set. Never seed an enumerated list: apps
     *  installed later must be allowed in the unconfigured state. */
    val notificationAppsConfigured: Boolean
        get() = sp.contains("notification_enabled_apps")

    fun notificationAppAllowed(pkg: String): Boolean =
        NotificationGate.appAllowed(
            notificationAppsConfigured, notificationApps, pkg
        )

    var progressSelectedOnly: Boolean
        get() = sp.getBoolean("progress_selected_only", false)
        set(v) = sp.edit().putBoolean("progress_selected_only", v).apply()

    var progressFilterPackages: Set<String>
        get() = sp.getStringSet("progress_filter_packages", emptySet()) ?: emptySet()
        set(v) = sp.edit().putStringSet("progress_filter_packages", v).apply()

    var singleTapEnabled: Boolean
        get() = sp.getBoolean("single_tap_enabled", false)
        set(v) = sp.edit().putBoolean("single_tap_enabled", v).apply()

    var singleTapAction: String
        get() = sp.getString("single_tap_action", "screenshot") ?: "screenshot"
        set(v) = sp.edit().putString("single_tap_action", v).apply()

    var longPressEnabled: Boolean
        get() = sp.getBoolean("long_press_enabled", false)
        set(v) = sp.edit().putBoolean("long_press_enabled", v).apply()

    var longPressAction: String
        get() = sp.getString("long_press_action", "screenshot") ?: "screenshot"
        set(v) = sp.edit().putString("long_press_action", v).apply()

    var launchAppPackage: String
        get() = sp.getString("launch_app_package", "") ?: ""
        set(v) = sp.edit().putString("launch_app_package", v).apply()

    var hapticEnabled: Boolean
        get() = sp.getBoolean("shortcut_haptic_enabled", true)
        set(v) = sp.edit().putBoolean("shortcut_haptic_enabled", v).apply()

    var hapticPattern: String
        get() = sp.getString("shortcut_haptic_pattern", "one") ?: "one"
        set(v) = sp.edit().putString("shortcut_haptic_pattern", v).apply()

    var swipeToStop: Boolean
        get() = sp.getBoolean("swipe_to_stop_activity", false)
        set(v) = sp.edit().putBoolean("swipe_to_stop_activity", v).apply()

    var selectedWidgetId: Int
        get() = sp.getInt("selected_widget_id", 0)
        set(v) = sp.edit().putInt("selected_widget_id", v).apply()

    var flashlightBrightness: Float
        get() = sp.getFloat("flashlight_brightness", 1f)
        set(v) = sp.edit().putFloat("flashlight_brightness", v).apply()

    /** Stored torch strength level (v4.2.1); 0 = unset, migrate from
     *  the legacy brightness fraction once the camera max is known. */
    var flashlightLevel: Int
        get() = sp.getInt("flashlight_level", 0)
        set(v) = sp.edit().putInt("flashlight_level", v).apply()

    // ---- Torch route ladder cache (v4.2.2) ----
    var torchRoute: String
        get() = sp.getString("torch_route", "UNPROBED") ?: "UNPROBED"
        set(v) = sp.edit().putString("torch_route", v).apply()
    var torchVerifiedN: Int
        get() = sp.getInt("torch_verified_n", 0)
        set(v) = sp.edit().putInt("torch_verified_n", v).apply()
    var torchRouteVersion: Int
        get() = sp.getInt("torch_route_version", 0)
        set(v) = sp.edit().putInt("torch_route_version", v).apply()
    var flashlightLevelExplicit: Boolean
        get() = sp.getBoolean("flashlight_level_explicit", false)
        set(v) = sp.edit().putBoolean("flashlight_level_explicit", v).apply()

    /** Most recent generic-notification sender packages (guided
     *  Banner-off fallback + lazy channel downgrade scope). */
    var recentNotifPkgs: List<String>
        get() = (sp.getString("recent_notif_pkgs", "") ?: "")
            .split(",").filter { it.isNotBlank() }
        set(v) = sp.edit().putString(
            "recent_notif_pkgs", v.distinct().take(12).joinToString(",")
        ).apply()
    fun noteRecentNotifPkg(pkg: String) {
        if (pkg.isBlank()) return
        recentNotifPkgs = listOf(pkg) + recentNotifPkgs.filter { it != pkg }
    }

    fun capsuleEventEnabled(key: String): Boolean = sp.getBoolean("${key}_enabled", true)
    fun setCapsuleEventEnabled(key: String, v: Boolean) =
        sp.edit().putBoolean("${key}_enabled", v).apply()

    var bluetoothExcludedAddresses: Set<String>
        get() = sp.getStringSet("bluetooth_excluded_device_addresses", emptySet()) ?: emptySet()
        set(v) = sp.edit().putStringSet("bluetooth_excluded_device_addresses", v).apply()

    var bluetoothExcludedNames: Set<String>
        get() = sp.getStringSet("bluetooth_excluded_device_names", emptySet()) ?: emptySet()
        set(v) = sp.edit().putStringSet("bluetooth_excluded_device_names", v).apply()

    /** Per-device Bluetooth type override (address -> BtKind
     *  name). Internal key only; never displayed or logged. */
    fun btTypeOverride(address: String): BtKind? {
        val stored = sp.getString("bt_type_overrides", "") ?: ""
        return stored.split(";").firstNotNullOfOrNull { entry ->
            val parts = entry.split("=", limit = 2)
            if (parts.size == 2 && parts[0] == address) {
                BtKind.entries.firstOrNull { it.name == parts[1] }
            } else null
        }
    }

    fun setBtTypeOverride(address: String, kind: BtKind?) {
        val kept = (sp.getString("bt_type_overrides", "") ?: "")
            .split(";").filter {
                it.isNotBlank() && !it.startsWith("$address=")
            }.toMutableList()
        if (kind != null) kept.add("$address=${kind.name}")
        sp.edit().putString(
            "bt_type_overrides", kept.joinToString(";")
        ).apply()
    }

    var hideBtNames: Boolean
        get() = sp.getBoolean("hide_bt_names", false)
        set(v) = sp.edit().putBoolean("hide_bt_names", v).apply()

    // ---- Calibration profiles ----
    /** Pure deltas from the baked-in base geometry (v4.1 model). */
    data class Calibration(
        val enabled: Boolean = true,
        val alignment: String = "centre",
        val horizontal: Float = 0f,
        val vertical: Float = 0f,
        val width: Float = 0f,
        val height: Float = 0f,
        val expandedBelowStatus: Boolean = true
    )

    fun calibration(profile: String): Calibration = Calibration(
        enabled = sp.getBoolean("calibration_${profile}_enabled", true),
        alignment = sp.getString("calibration_${profile}_alignment", "centre") ?: "centre",
        horizontal = sp.getFloat("calibration_${profile}_horizontal", 0f),
        vertical = sp.getFloat("calibration_${profile}_vertical", 0f),
        width = sp.getFloat("calibration_${profile}_width", 0f),
        height = sp.getFloat("calibration_${profile}_height", 0f),
        expandedBelowStatus = sp.getBoolean("calibration_${profile}_expanded_below_status", true)
    )

    fun saveCalibration(profile: String, c: Calibration) {
        sp.edit()
            .putBoolean("calibration_${profile}_enabled", c.enabled)
            .putString("calibration_${profile}_alignment", c.alignment)
            .putFloat("calibration_${profile}_horizontal", c.horizontal)
            .putFloat("calibration_${profile}_vertical", c.vertical)
            .putFloat("calibration_${profile}_width", c.width)
            .putFloat("calibration_${profile}_height", c.height)
            .putBoolean("calibration_${profile}_expanded_below_status", c.expandedBelowStatus)
            .apply()
    }

    val DEFAULT_ORDER = listOf(
        "media", "gravl", "message_alerts", "navigation", "flashlight", "clock",
        "screen_recording", "charging", "sports_score", "voice_recorder", "progress_indication",
        "app_uninstalled", "volume", "widget"
    )

    /** Integration display rows: key to display name. */
    val INTEGRATIONS = listOf(
        "media" to "Music",
        "gravl" to "Gravl",
        "message_alerts" to "Message alerts",
        "navigation" to "Directions",
        "flashlight" to "Torch",
        "clock" to "Timer & stopwatch",
        "screen_recording" to "Screen recording",
        "charging" to "Charging",
        "sports_score" to "Live score",
        "voice_recorder" to "Voice recorder",
        "progress_indication" to "Downloads & progress",
        "app_uninstalled" to "App uninstall",
        "volume" to "Volume",
        "widget" to "Widget"
    )
}

/** Map-backed SharedPreferences used only until real init lands. */
internal class InMemorySharedPreferences : SharedPreferences {
    private val map = mutableMapOf<String, Any?>()
    override fun getAll(): MutableMap<String, *> =
        synchronized(map) { HashMap(map) }
    override fun getString(key: String, defValue: String?): String? =
        map[key] as? String ?: defValue
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(
        key: String, defValues: MutableSet<String>?
    ): MutableSet<String>? =
        (map[key] as? Set<String>)?.toMutableSet() ?: defValues
    override fun getInt(key: String, defValue: Int): Int =
        map[key] as? Int ?: defValue
    override fun getLong(key: String, defValue: Long): Long =
        map[key] as? Long ?: defValue
    override fun getFloat(key: String, defValue: Float): Float =
        map[key] as? Float ?: defValue
    override fun getBoolean(key: String, defValue: Boolean): Boolean =
        map[key] as? Boolean ?: defValue
    override fun contains(key: String): Boolean = map.containsKey(key)
    override fun edit(): SharedPreferences.Editor = Editor()
    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?
    ) { }
    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?
    ) { }

    private inner class Editor : SharedPreferences.Editor {
        private val pending = mutableMapOf<String, Any?>()
        private var clearAll = false
        override fun putString(k: String, v: String?) = apply { pending[k] = v }
        override fun putStringSet(k: String, v: MutableSet<String>?) =
            apply { pending[k] = v?.toSet() }
        override fun putInt(k: String, v: Int) = apply { pending[k] = v }
        override fun putLong(k: String, v: Long) = apply { pending[k] = v }
        override fun putFloat(k: String, v: Float) = apply { pending[k] = v }
        override fun putBoolean(k: String, v: Boolean) =
            apply { pending[k] = v }
        override fun remove(k: String) = apply { pending[k] = null }
        override fun clear() = apply { clearAll = true }
        override fun commit(): Boolean { applyChanges(); return true }
        override fun apply() { applyChanges() }
        private fun applyChanges() {
            synchronized(map) {
                if (clearAll) map.clear()
                for ((k, v) in pending) {
                    if (v == null) map.remove(k) else map[k] = v
                }
            }
        }
    }
}
