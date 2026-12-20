package com.mohnish.island

import android.app.PendingIntent
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import androidx.compose.ui.graphics.Color

enum class CardType(val key: String, val heightDp: Int, val condensedDp: Int) {
    MEDIA("media", 196, 140), // taller than navigation (219)
    GRAVL("gravl", 188, 100),
    NAVIGATION("navigation", 196, 104),
    FLASHLIGHT("flashlight", 112, 112),
    CLOCK("clock", 92, 92),
    SCREEN_RECORDING("screen_recording", 84, 76),
    CHARGING("charging", 124, 84),
    SPORTS("sports_score", 276, 96),
    VOICE("voice_recorder", 112, 92),
    PROGRESS("progress_indication", 112, 96),
    UNINSTALL("app_uninstalled", 100, 84),
    VOLUME("volume", 104, 104),
    BRIGHTNESS("brightness", 104, 104),
    WIDGET("widget", 160, 160);

    companion object {
        fun fromKey(key: String): CardType? = entries.firstOrNull { it.key == key }
    }
}

data class CardAction(
    val id: String,
    val label: String,
    val pendingIntent: PendingIntent? = null,
    val remoteInputKey: String? = null,
    val remoteInputLabel: String? = null,
    /** Notification.Action.getSemanticAction() (0 = none). Locale-proof
     *  matching key for pause/answer/reply etc. (v4.2.2). */
    val semanticAction: Int = 0,
    /** v4.2.5 additive capture (FIX425): icon-only actions survive. */
    val iconRes: Int = 0,
    val hasIcon: Boolean = false,
    val iconName: String = "",
    val actionStyle: Int = 0,
    val showsUi: Boolean = true,
    val sourcePkg: String = "",
    val titleNull: Boolean = false,
    /** v4.2.6 RemoteInput shape (FIX426-A §4.4). */
    val remoteInputAllowFreeForm: Boolean = true,
    val remoteInputChoices: List<String> = emptyList(),
    val fromWearable: Boolean = false
)

/** One live island card. Flexible fields; UI renders per type. */
data class CardData(
    val type: CardType,
    val id: String = type.key,
    val title: String = "",
    val subtitle: String = "",
    val body: String = "",
    val appName: String = "",
    val packageName: String = "",
    val iconBitmap: Bitmap? = null,
    val artBitmap: Bitmap? = null,
    val accent: Color = Color.White,
    val progress: Float = -1f,          // 0..1, -1 = none
    val percent: Int = -1,
    val isPlaying: Boolean = false,
    val isOn: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val timeText: String = "",
    val labelText: String = "",
    val actions: List<CardAction> = emptyList(),
    val contentIntent: PendingIntent? = null,
    val extra: Map<String, String> = emptyMap(),
    /** Preview cards are immune to live-source removeType (audit §1). */
    val isPreview: Boolean = false,
    /** Ongoing notification (order/upload/call): status store, no timer. */
    val isOngoing: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis()
)

/** 30 capsule events (spec §3.1 / animations §5.1 colours). */
enum class CapsuleEvent(val key: String, val label: String, val color: Color) {
    LOW_BATTERY_20("event_low_battery", "Low Battery 20%", Color(0xFFFF2D55)),
    LOW_BATTERY_10("event_low_battery", "Low Battery 10%", Color(0xFFFF2D55)),
    LOW_BATTERY_5("event_low_battery", "Low Battery 5%", Color(0xFFFF2D55)),
    DEVICE_UNLOCKED("event_device_unlocked", "Unlocked", Color(0xFF5AC8FA)),
    APP_UPDATED("event_app_updated", "Updated", Color(0xFF9D7BFF)),
    WIFI_CONNECTED("event_wifi_connected", "WiFi Connected", Color(0xFF32ADE6)),
    WIFI_DISCONNECTED("event_wifi_disconnected", "WiFi Disconnected", Color(0xFFEBEBF5)),
    HEADPHONES_CONNECTED("event_headphones_connected", "Headphones Connected", Color(0xFF34C759)),
    HEADPHONES_DISCONNECTED("event_headphones_disconnected", "Headphones Disconnected", Color(0xFFEBEBF5)),
    BLUETOOTH_CONNECTED("event_bluetooth_connected", "Bluetooth Connected", Color(0xFF0A84FF)),
    BLUETOOTH_DISCONNECTED("event_bluetooth_disconnected", "Bluetooth Disconnected", Color(0xFFEBEBF5)),
    AIRPLANE_MODE_ON("event_airplane_on", "Airplane Mode On", Color(0xFFFF9500)),
    AIRPLANE_MODE_OFF("event_airplane_off", "Airplane Mode Off", Color(0xFFEBEBF5)),
    HOTSPOT_ENABLED("event_hotspot_enabled", "Hotspot Enabled", Color(0xFF30B0C7)),
    HOTSPOT_DISABLED("event_hotspot_disabled", "Hotspot Disabled", Color(0xFFEBEBF5)),
    VPN_ENABLED("event_vpn_enabled", "VPN Enabled", Color(0xFF0A84FF)),
    VPN_DISABLED("event_vpn_disabled", "VPN Disabled", Color(0xFFEBEBF5)),
    DND_ENABLED("event_dnd_enabled", "Do Not Disturb On", Color(0xFFAF52DE)),
    DND_DISABLED("event_dnd_disabled", "Do Not Disturb Off", Color(0xFFEBEBF5)),
    ADAPTIVE_BRIGHTNESS_ENABLED("event_adaptive_brightness_enabled", "Adaptive Brightness On", Color(0xFFFFCC00)),
    ADAPTIVE_BRIGHTNESS_DISABLED("event_adaptive_brightness_disabled", "Adaptive Brightness Off", Color(0xFFEBEBF5)),
    DARK_THEME_ENABLED("event_dark_theme_enabled", "Dark Theme On", Color(0xFF5856D6)),
    DARK_THEME_DISABLED("event_dark_theme_disabled", "Dark Theme Off", Color(0xFFEBEBF5)),
    AUTO_ROTATE_ENABLED("event_auto_rotate_enabled", "Auto-rotate On", Color(0xFF34C759)),
    AUTO_ROTATE_DISABLED("event_auto_rotate_disabled", "Auto-rotate Off", Color(0xFFEBEBF5)),
    SOUND_PROFILE_SILENT("event_sound_profile", "Silent", Color(0xFF2FB9F0)),
    SOUND_PROFILE_VIBRATE("event_sound_profile", "Vibrate", Color(0xFF2FB9F0)),
    SOUND_PROFILE_SOUND("event_sound_profile", "Sound", Color(0xFF2FB9F0)),
    USB_MOUNTED("event_usb_mounted", "USB Connected", Color(0xFF34C759)),
    USB_UNMOUNTED("event_usb_unmounted", "USB Disconnected", Color(0xFFEBEBF5))
}

/** Sound-profile capsule: icon + check only, thick blue outline (2026-12-14). */
val CapsuleEvent.isSoundProfile: Boolean
    get() = this == CapsuleEvent.SOUND_PROFILE_SILENT ||
        this == CapsuleEvent.SOUND_PROFILE_VIBRATE ||
        this == CapsuleEvent.SOUND_PROFILE_SOUND

data class CapsuleData(
    val event: CapsuleEvent,
    val text: String = event.label,
    /** Real reported device battery (buds), null = unknown. */
    val batteryPercent: Int? = null,
    /** Bluetooth device kind for artwork, null = not Bluetooth. */
    val btKind: BtKind? = null,
    val icon: Icon? = null,
    val postedAtElapsed: Long = android.os.SystemClock.elapsedRealtime()
)

/**
 * Quick-alert setting rows (v4.2.11): on/off pairs merged into
 * one row. Every event key stays wired — one switch writes all
 * [CapsuleRow.keys], so both events fire/block together exactly
 * as their two old switches did. 15 rows, 26 keys.
 */
data class CapsuleRow(
    val keys: List<String>,
    val title: String,
    val hint: String = ""
) {
    /** Event fired by the row preview button. */
    val previewKey: String get() = keys.first()
}

val CAPSULE_ROWS = listOf(
    CapsuleRow(listOf("event_low_battery"), "Low battery", "At 20%, 10% and 5%"),
    CapsuleRow(listOf("event_device_unlocked"), "Unlocked"),
    CapsuleRow(listOf("event_app_updated"), "App updated"),
    CapsuleRow(
        listOf("event_wifi_connected", "event_wifi_disconnected"), "Wi-Fi"
    ),
    CapsuleRow(
        listOf(
            "event_headphones_connected",
            "event_headphones_disconnected"
        ), "Headphones"
    ),
    CapsuleRow(
        listOf(
            "event_bluetooth_connected",
            "event_bluetooth_disconnected"
        ), "Bluetooth"
    ),
    CapsuleRow(
        listOf("event_airplane_on", "event_airplane_off"), "Airplane mode"
    ),
    CapsuleRow(
        listOf("event_hotspot_enabled", "event_hotspot_disabled"), "Hotspot"
    ),
    CapsuleRow(
        listOf("event_vpn_enabled", "event_vpn_disabled"), "VPN"
    ),
    CapsuleRow(
        listOf("event_dnd_enabled", "event_dnd_disabled"),
        "Do not disturb"
    ),
    CapsuleRow(
        listOf(
            "event_adaptive_brightness_enabled",
            "event_adaptive_brightness_disabled"
        ), "Brightness"
    ),
    CapsuleRow(
        listOf(
            "event_dark_theme_enabled",
            "event_dark_theme_disabled"
        ), "Dark theme"
    ),
    CapsuleRow(
        listOf(
            "event_auto_rotate_enabled",
            "event_auto_rotate_disabled"
        ), "Auto-rotate"
    ),
    CapsuleRow(listOf("event_sound_profile"), "Sound profile"),
    CapsuleRow(
        listOf("event_usb_mounted", "event_usb_unmounted"), "USB"
    )
)

object Tokens {
    val CardBg = Color(0xFF0C1017)
    val PillBg = Color(0xFF000000)
    val MediaLayer1 = Color(0xFF1C2430)
    val MediaLayer2 = Color(0xFF1F2A36)
    val ChargingGreen = Color(0xFF1BC36B)
    val ChargingGreenBright = Color(0xFF00E676)
    val ChargingGreenMid = Color(0xFF22E570)
    val CricketNavy = Color(0xFF081424)
    val CricketPanel = Color(0xFF0A1A30)
    val CricketAccent = Color(0xFF38B5FF)
    val SoundBlue = Color(0xFF3B82F6)
    val VibrateAmber = Color(0xFFF59E0B)
    val SilentRed = Color(0xFFEF4444)
    val NavEta = Color(0xFF64B5F6)
    val NavButton = Color(0xFF131824)
    val WorkoutLime = Color(0xFFCBFF00)
    val RecordingRed = Color(0xFFFF2D40)
    val FlashRed = Color(0xFF8F2C35) // scalloped power (study)
    val FlashSlate = Color(0xFF3E4A5E)
    val ProgressCyan = Color(0xFF37A8FE) // progress ring/bar (study)
    val ProgressCheck = Color(0xFF00C677) // complete check (study)
    const val CARD_RADIUS_DP = 36 // REA 42; Expressive 2026-12-14 frame ≈37-42dp
    const val STACK_GAP_DP = 14 // 2026-12-14 frames: 18-24px ≈10-14dp
}

/** Rendered card height; notification height depends on actions/reply. */
fun cardHeightDp(card: CardData, condensed: Boolean): Int {
    if (card.type == CardType.SCREEN_RECORDING) {
        // v4.2.8 direct Pause/Resume + End (no Open controls):
        // fixed heights, no route-dependent button sets.
        return if (condensed) 76 else 84
    }
    if (card.type == CardType.NAVIGATION) {
        if (condensed) return 104
        // 219dp reference card; without a real Exit action the
        // action row is absent, never a dead hole (145dp).
        val hasExit = card.isPreview || card.extra["hasExit"] == "true" ||
            card.actions.any {
                ActionMatch.classify(it.label, it.semanticAction) ==
                    ActionMatch.Kind.EXIT
            }
        return if (hasExit) 196 else 132
    }
    if (card.type == CardType.GRAVL &&
        card.extra["kind"] == RestTimerLogic.KIND
    ) {
        // Gravl rest timer: fixed pure-black card, no reply plan.
        return if (condensed) RestTimerLogic.CONDENSED_HEIGHT_DP
        else RestTimerLogic.CARD_HEIGHT_DP
    }
    if (card.type == CardType.GRAVL) {
        // One layout plan for height + render (FIX426-A §4.1):
        // the reply bar can never be the element that clips.
        return replyPlanFor(card, condensed).heightDp
    }
    return if (condensed) card.type.condensedDp else card.type.heightDp
}

/** Shared reply/action selection: height and render consume the
 *  same result (FIX426-A §4.1/§4.3). */
fun replySelectionFor(card: CardData): ReplyLayoutLogic.Selection =
    ReplyLayoutLogic.select(
        card.actions.mapIndexed { i, a ->
            ReplyLayoutLogic.ActionInput(
                index = i,
                kind = ActionMatch.classify(
                    a.label, a.semanticAction, a.iconName
                ),
                hasRemoteInput = a.remoteInputKey != null,
                hasPendingIntent = a.pendingIntent != null ||
                    card.isPreview,
                labelBlank = a.label.isBlank(),
                allowFreeForm = a.remoteInputAllowFreeForm,
                choiceCount = a.remoteInputChoices.size,
                label = a.label,
                semanticAction = a.semanticAction,
                iconName = a.iconName,
                remoteInputKey = a.remoteInputKey,
                fromWearable = a.fromWearable
            )
        },
        isCall = card.extra["call"] == "true"
    )

fun replyPlanFor(card: CardData, condensed: Boolean): ReplyLayoutLogic.Plan {
    val selection = replySelectionFor(card)
    val grouped = card.extra["msgLines"]?.takeIf { it.isNotBlank() }
        ?.split("\n") ?: emptyList()
    val plain = card.body.ifBlank { card.subtitle }
    val state = IslandState.state.value
    return ReplyLayoutLogic.plan(
        condensed = condensed,
        isCall = card.extra["call"] == "true",
        callState = card.extra["callState"] ?: "",
        bubbleVisualLines = ReplyLayoutLogic.bubbleVisualLines(
            grouped, plain
        ),
        secondaryActionCount = selection.secondaryIndices.size,
        hasReply = selection.replyIndex != null,
        hasChoices = selection.choiceMode,
        expanded = card.id in state.expandedMessageIds,
        fullLines = ReplyLayoutLogic.fullVisualLines(grouped, plain),
        canExpand = ReplyLayoutLogic.canExpand(grouped, plain),
        replyFieldOpen = card.id in state.replyOpenIds,
        actionsRevealed = card.id in state.actionsRevealedIds
    )
}
