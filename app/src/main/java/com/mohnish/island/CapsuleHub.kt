package com.mohnish.island

import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.database.ContentObserver
import android.hardware.usb.UsbManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.provider.Settings

/** System-event funnel for capsule pills (spec §3, animations §5). */
object CapsuleHub {
    // v4.2.1 latch fix: per-subsystem flags set ONLY on success, so a
    // transient registration failure retries on the next anchor
    // start() instead of disabling the subsystem for the process.
    private var receiverRegistered = false
    private var networkRegistered = false
    private var adaptiveObserverRegistered = false
    private var rotateObserverRegistered = false
    private var capsuleReceiver: BroadcastReceiver? = null
    private var settingsObserver: ContentObserver? = null
    private var lastAdaptive = false
    private var lastRotate = false
    private var lastVolumeLogMs = 0L
    private val handler = Handler(Looper.getMainLooper())
    private var lastWifi: Boolean? = null
    private var lastVpn: Boolean? = null
    private var lastRinger: Int = -1
    private var lastNight: Boolean? = null
    // Per-device debounce (QA v4.2.11): one shared runnable let
    // a second device (or the wired headset) cancel the first
    // device's pending capsule inside the 350ms window.
    private val btDebounceByKey = mutableMapOf<String, Runnable>()
    private val btPendingKind = mutableMapOf<String, Pair<Boolean, BtKind>>()
    private var wiredHeadsetState: Int? = null
    // Real reported battery per device address (in memory only,
    // never logged). Filled by the system battery broadcast when
    // the device reports one; absent = unknown, show nothing.
    // address -> (level, reportedAtMs); fresh-only display.
    private val btBattery = mutableMapOf<String, Pair<Int, Long>>()
    private val btConnected = mutableSetOf<String>()
    private var btSuppressUntilMs = 0L
    private var audioCallbackRegistered = false

    fun start(context: Context) {
        if (receiverRegistered && networkRegistered &&
            adaptiveObserverRegistered && rotateObserverRegistered
        ) return
        val app = context.applicationContext
        if (!receiverRegistered) {
        lastRinger = VolumeSource.ringerMode(app)
        lastNight = isNight(app)

        val receiver = capsuleReceiver ?: object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) =
                safeCallback("capsuleReceiver") { onReceiveInner(c, intent) }
            private fun onReceiveInner(c: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_USER_PRESENT ->
                        fire(CapsuleEvent.DEVICE_UNLOCKED, "Unlocked")
                    Intent.ACTION_AIRPLANE_MODE_CHANGED -> {
                        val on = intent.getBooleanExtra("state", false)
                        fire(
                            if (on) CapsuleEvent.AIRPLANE_MODE_ON else CapsuleEvent.AIRPLANE_MODE_OFF,
                            if (on) "Airplane Mode On" else "Airplane Mode Off"
                        )
                    }
                    AudioManager.RINGER_MODE_CHANGED_ACTION -> {
                        val mode = VolumeSource.ringerMode(app)
                        if (mode != lastRinger && lastRinger != -1) {
                            DiagLog.log(
                                DiagLog.SOURCE,
                                "ringer $lastRinger->$mode -> capsule"
                            )
                            val (event, label) = when (mode) {
                                AudioManager.RINGER_MODE_SILENT ->
                                    CapsuleEvent.SOUND_PROFILE_SILENT to "Silent"
                                AudioManager.RINGER_MODE_VIBRATE ->
                                    CapsuleEvent.SOUND_PROFILE_VIBRATE to "Vibrate"
                                else -> CapsuleEvent.SOUND_PROFILE_SOUND to "Sound"
                            }
                            fire(event, label)
                            // Keep volume card in sync if open
                            if (IslandState.state.value.sheet == CardType.VOLUME) {
                                IslandState.upsertCard(VolumeSource.card(app))
                            }
                        }
                        lastRinger = mode
                    }
                    UsbManager.ACTION_USB_DEVICE_ATTACHED ->
                        fire(CapsuleEvent.USB_MOUNTED, "USB Connected")
                    UsbManager.ACTION_USB_DEVICE_DETACHED ->
                        fire(CapsuleEvent.USB_UNMOUNTED, "USB Disconnected")
                    Intent.ACTION_HEADSET_PLUG -> {
                        val state = intent.getIntExtra("state", 0)
                        // Sticky broadcast: the first delivery is
                        // the current state, not a plug event.
                        val previous = wiredHeadsetState
                        wiredHeadsetState = state
                        if (previous != null && previous != state) {
                            debounceBt("wired-headset") {
                                if (state == 1) fire(
                                    CapsuleEvent.HEADPHONES_CONNECTED,
                                    "Headphones Connected",
                                    btKind = BtKind.HEADPHONES
                                ) else if (state == 0) fire(
                                    CapsuleEvent.HEADPHONES_DISCONNECTED,
                                    "Headphones Disconnected",
                                    btKind = BtKind.HEADPHONES
                                )
                            }
                        }
                    }
                    BluetoothDevice.ACTION_ACL_CONNECTED -> {
                        val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                        onBluetooth(app, device, connected = true)
                    }
                    BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                        val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                        onBluetooth(app, device, connected = false)
                    }
                    // A2DP audio profile: the real "buds connected"
                    // signal (ACL alone can be any Bluetooth link).
                    "android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED" -> {
                        val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                        when (intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)) {
                            BluetoothProfile.STATE_CONNECTED ->
                                onBluetooth(app, device, connected = true)
                            BluetoothProfile.STATE_DISCONNECTED ->
                                onBluetooth(app, device, connected = false)
                        }
                    }
                    "android.bluetooth.headset.profile.action.CONNECTION_STATE_CHANGED" -> {
                        val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                        when (intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)) {
                            BluetoothProfile.STATE_CONNECTED ->
                                onBluetooth(app, device, true, BtProfile.HFP)
                            BluetoothProfile.STATE_DISCONNECTED ->
                                onBluetooth(app, device, false, BtProfile.HFP)
                        }
                    }
                    "android.bluetooth.le_audio.profile.action.LE_AUDIO_CONNECTION_STATE_CHANGED" -> {
                        val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                        when (intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)) {
                            BluetoothProfile.STATE_CONNECTED ->
                                onBluetooth(app, device, true, BtProfile.LE_AUDIO)
                            BluetoothProfile.STATE_DISCONNECTED ->
                                onBluetooth(app, device, false, BtProfile.LE_AUDIO)
                        }
                    }
                    "android.bluetooth.input.profile.action.CONNECTION_STATE_CHANGED" -> {
                        val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                        when (intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)) {
                            BluetoothProfile.STATE_CONNECTED ->
                                onBluetooth(app, device, true, BtProfile.HID)
                            BluetoothProfile.STATE_DISCONNECTED ->
                                onBluetooth(app, device, false, BtProfile.HID)
                        }
                    }
                    BluetoothAdapter.ACTION_STATE_CHANGED -> {
                        when (intent.getIntExtra(
                            BluetoothAdapter.EXTRA_STATE, -1
                        )) {
                            BluetoothAdapter.STATE_TURNING_OFF,
                            BluetoothAdapter.STATE_OFF -> {
                                // Adapter off: suppress the disconnect
                                // storm, clear session state.
                                btSuppressUntilMs =
                                    System.currentTimeMillis() + 3_000L
                                btConnected.clear()
                                btBattery.clear()
                                btPendingKind.clear()
                            }
                        }
                    }
                    // System-reported device battery (hidden action
                    // string; only stored when a real level arrives).
                    "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED" -> {
                        val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                        val level = BudsLogic.validBattery(
                            intent.getIntExtra(
                                "android.bluetooth.device.extra.BATTERY_LEVEL",
                                -1
                            )
                        )
                        val addr = try { device?.address } catch (e: Exception) { null }
                            ?.takeIf { it.isNotBlank() }?.uppercase()
                        if (addr != null && level != null) {
                            btBattery[addr] =
                                level to System.currentTimeMillis()
                        }
                    }
                    NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED -> {
                        val nm = app.getSystemService(NotificationManager::class.java)
                        val filter = nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
                        val dnd = filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
                            filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
                        fire(
                            if (dnd) CapsuleEvent.DND_ENABLED else CapsuleEvent.DND_DISABLED,
                            if (dnd) "Do Not Disturb On" else "Do Not Disturb Off"
                        )
                    }
                    Intent.ACTION_CONFIGURATION_CHANGED -> {
                        val night = isNight(app)
                        if (lastNight != null && night != lastNight) {
                            fire(
                                if (night) CapsuleEvent.DARK_THEME_ENABLED else CapsuleEvent.DARK_THEME_DISABLED,
                                if (night) "Dark Theme On" else "Dark Theme Off"
                            )
                        }
                        lastNight = night
                    }
                    "android.net.wifi.WIFI_AP_STATE_CHANGED" -> {
                        val state = intent.getIntExtra("wifi_state", 0)
                        when (state) {
                            13 -> fire(CapsuleEvent.HOTSPOT_ENABLED, "Hotspot Enabled")
                            11 -> fire(CapsuleEvent.HOTSPOT_DISABLED, "Hotspot Disabled")
                        }
                    }
                    "android.media.VOLUME_CHANGED_ACTION" -> {
                        val sheetOpen =
                            IslandState.state.value.sheet == CardType.VOLUME
                        val now = System.currentTimeMillis()
                        if (now - lastVolumeLogMs > 2000) {
                            lastVolumeLogMs = now
                            DiagLog.log(
                                DiagLog.SOURCE,
                                "volume changed pct=${VolumeSource.percent(app)} " +
                                    "sheetOpen=$sheetOpen" +
                                    if (sheetOpen) " -> refresh card"
                                    else " -> no pill (by design)"
                            )
                        }
                        if (sheetOpen) {
                            IslandState.upsertCard(VolumeSource.card(app))
                        }
                    }
                }
            }
        }.also { capsuleReceiver = it }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(Intent.ACTION_HEADSET_PLUG)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(
                "android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED"
            )
            addAction(
                "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED"
            )
            addAction(
                "android.bluetooth.headset.profile.action.CONNECTION_STATE_CHANGED"
            )
            addAction(
                "android.bluetooth.le_audio.profile.action.LE_AUDIO_CONNECTION_STATE_CHANGED"
            )
            addAction(
                "android.bluetooth.input.profile.action.CONNECTION_STATE_CHANGED"
            )
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            addAction(Intent.ACTION_CONFIGURATION_CHANGED)
            addAction("android.net.wifi.WIFI_AP_STATE_CHANGED")
            addAction("android.media.VOLUME_CHANGED_ACTION")
        }
        try {
            // targetSdk 35 / Android 14+ requires an exported flag
            // when the filter holds non-exempt actions (BT profile,
            // Wi-Fi AP, volume). Without it every registration threw
            // SecurityException and all capsule events were dead
            // (owner diagnostics 2026-12-16). EXPORTED: these are
            // system/protected broadcasts; a spoof can only trigger
            // a capsule pill.
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                app.registerReceiver(
                    receiver, filter, android.content.Context.RECEIVER_EXPORTED
                )
            } else {
                app.registerReceiver(receiver, filter)
            }
            receiverRegistered = true
            DiagLog.log(DiagLog.SOURCE, "capsule receiver registered actions=18")
        } catch (e: Exception) {
            DiagLog.log(
                DiagLog.SOURCE,
                "capsule receiver register FAILED ${e.javaClass.simpleName}: " +
                    "(will retry on next start)"
            )
        }
        }

        // Audio route truth: confirms BT audio actually routed,
        // catches BLE audio with no classic profile event.
        // Initial callback (already-connected devices) suppressed.
        if (!audioCallbackRegistered) try {
            val am = app.getSystemService(AudioManager::class.java)
            var initial = true
            am?.registerAudioDeviceCallback(
                object : AudioDeviceCallback() {
                    override fun onAudioDevicesAdded(
                        added: Array<out AudioDeviceInfo>
                    ) {
                        if (initial) { initial = false; return }
                        added.forEach { info ->
                            if (isBtAudio(info.type)) {
                                onAudioRoute(app, info, true)
                            }
                        }
                    }
                    override fun onAudioDevicesRemoved(
                        removed: Array<out AudioDeviceInfo>
                    ) {
                        removed.forEach { info ->
                            if (isBtAudio(info.type)) {
                                onAudioRoute(app, info, false)
                            }
                        }
                    }
                }, handler
            )
            if (am != null) audioCallbackRegistered = true
        } catch (e: Exception) { /* profile routes still work */ }

        // WiFi / VPN via network callbacks
        if (!networkRegistered) try {
            val cm = app.getSystemService(ConnectivityManager::class.java)
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm?.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
                    safeCallback("networkCaps") {
                        onCapabilitiesInner(network, caps)
                    }
                private fun onCapabilitiesInner(network: Network, caps: NetworkCapabilities) {
                    val wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    val vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    if (lastWifi != null && wifi != lastWifi) {
                        if (wifi) fire(CapsuleEvent.WIFI_CONNECTED, "WiFi Connected")
                        else fire(CapsuleEvent.WIFI_DISCONNECTED, "WiFi Disconnected")
                    }
                    if (lastVpn != null && vpn != lastVpn) {
                        if (vpn) fire(CapsuleEvent.VPN_ENABLED, "VPN Enabled")
                        else fire(CapsuleEvent.VPN_DISABLED, "VPN Disabled")
                    }
                    lastWifi = wifi; lastVpn = vpn
                }
                override fun onLost(network: Network) {
                    // Re-evaluate on next capabilities change; avoid flap spam.
                }
            })
            if (cm != null) {
                networkRegistered = true
                DiagLog.log(DiagLog.SOURCE, "capsule network callback registered")
            }
        } catch (e: Exception) {
            DiagLog.log(
                DiagLog.SOURCE,
                "capsule network register FAILED ${e.javaClass.simpleName}: " +
                    "(will retry on next start)"
            )
        }

        // Settings observers: adaptive brightness + auto-rotate
        if (!adaptiveObserverRegistered || !rotateObserverRegistered) {
        if (!adaptiveObserverRegistered && !rotateObserverRegistered) {
            lastAdaptive = BrightnessSource.adaptive(app)
            lastRotate = autoRotate(app)
        }
        val observer = settingsObserver ?: object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean) =
                safeCallback("settingsObserver") { onChangeInner(selfChange) }
            private fun onChangeInner(selfChange: Boolean) {
                val ad = BrightnessSource.adaptive(app)
                if (ad != lastAdaptive) {
                    lastAdaptive = ad
                    DiagLog.log(
                        DiagLog.SOURCE,
                        "adaptive brightness ${if (ad) "on" else "off"} -> capsule"
                    )
                    fire(
                        if (ad) CapsuleEvent.ADAPTIVE_BRIGHTNESS_ENABLED
                        else CapsuleEvent.ADAPTIVE_BRIGHTNESS_DISABLED,
                        if (ad) "Adaptive Brightness On" else "Adaptive Brightness Off"
                    )
                    if (IslandState.state.value.sheet == CardType.BRIGHTNESS) {
                        IslandState.upsertCard(BrightnessSource.card(app))
                    }
                }
                val rot = autoRotate(app)
                if (rot != lastRotate) {
                    lastRotate = rot
                    fire(
                        if (rot) CapsuleEvent.AUTO_ROTATE_ENABLED else CapsuleEvent.AUTO_ROTATE_DISABLED,
                        if (rot) "Auto-rotate On" else "Auto-rotate Off"
                    )
                }
            }
        }.also { settingsObserver = it }
        if (!adaptiveObserverRegistered) try {
            app.contentResolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS_MODE), false, observer
            )
            adaptiveObserverRegistered = true
        } catch (e: Exception) {
            DiagLog.log(
                DiagLog.SOURCE,
                "capsule adaptive observer register FAILED " +
                    "${e.javaClass.simpleName} (will retry)"
            )
        }
        if (!rotateObserverRegistered) try {
            app.contentResolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.ACCELEROMETER_ROTATION), false, observer
            )
            rotateObserverRegistered = true
        } catch (e: Exception) {
            DiagLog.log(
                DiagLog.SOURCE,
                "capsule rotate observer register FAILED " +
                    "${e.javaClass.simpleName} (will retry)"
            )
        }
        if (adaptiveObserverRegistered && rotateObserverRegistered) {
            DiagLog.log(
                DiagLog.SOURCE,
                "capsule settings observers registered (adaptive, rotate)"
            )
        }
        }
    }

    private fun autoRotate(context: Context): Boolean = try {
        Settings.System.getInt(context.contentResolver, Settings.System.ACCELEROMETER_ROTATION) == 1
    } catch (e: Exception) { false }

    private fun isNight(context: Context): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private fun debounceBt(key: String, action: () -> Unit) {
        btDebounceByKey.remove(key)?.let {
            handler.removeCallbacks(it)
        }
        val r = Runnable {
            btDebounceByKey.remove(key)
            action()
        }
        btDebounceByKey[key] = r
        handler.postDelayed(r, 350) // 350ms coalesce (spec)
    }

    /** Type override lookup tolerant of address case. */
    private fun btOverride(address: String?): BtKind? {
        val addr = address?.takeIf { it.isNotBlank() } ?: return null
        return Prefs.btTypeOverride(addr)
            ?: Prefs.btTypeOverride(addr.uppercase())
    }

    private fun btExcluded(name: String?, address: String?): Boolean {
        val addr = address?.takeIf { it.isNotBlank() }
        if (addr != null && (
                addr in Prefs.bluetoothExcludedAddresses ||
                    addr.uppercase() in
                    Prefs.bluetoothExcludedAddresses
                )
        ) return true
        return name != null && name in Prefs.bluetoothExcludedNames
    }

    private fun isBtAudio(type: Int): Boolean = type in setOf(
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_HEARING_AID
    )

    private fun onAudioRoute(
        context: Context,
        info: AudioDeviceInfo,
        connected: Boolean
    ) {
        val name = try {
            info.productName?.toString()
        } catch (e: Exception) { null }?.takeIf { it.isNotBlank() }
        val address = try { info.address } catch (e: Exception) { null }
            ?.takeIf { it.isNotBlank() }?.uppercase()
        val kind = BtClassifier.classify(
            0, 0, name, BtProfile.AUDIO_ROUTE, btOverride(address)
        )
        fireBt(
            address ?: name ?: "audio-route", name, address,
            kind, connected
        )
    }

    private fun onBluetooth(
        context: Context,
        device: BluetoothDevice?,
        connected: Boolean,
        profile: BtProfile = BtProfile.ACL
    ) {
        if (device == null) return
        // Alias (user-renamed) first, then name. MAC is an
        // internal key only: never a label, never logged.
        val name = (try { device.alias } catch (e: Exception) { null }
            ?: try { device.name } catch (e: SecurityException) { null })
            ?.takeIf { it.isNotBlank() }
        val address = try { device.address } catch (e: Exception) { null }
            ?.takeIf { it.isNotBlank() }?.uppercase()
        if (btExcluded(name, address)) return
        val major = try {
            device.bluetoothClass?.majorDeviceClass ?: 0
        } catch (e: Exception) { 0 }
        val cls = try {
            device.bluetoothClass?.deviceClass ?: 0
        } catch (e: Exception) { 0 }
        val kind = BtClassifier.classify(
            major, cls, name, profile, btOverride(address)
        )
        fireBt(
            address ?: name ?: "unknown", name, address,
            kind, connected
        )
    }

    private fun fireBt(
        key: String,
        name: String?,
        address: String?,
        kind: BtKind,
        connected: Boolean
    ) {
        // Exclusions apply on every route (QA v4.2.11: the
        // audio-route path previously bypassed them).
        if (btExcluded(name, address)) return
        val pending = btPendingKind[key]
        val mergedKind = if (pending != null &&
            pending.first == connected
        ) {
            BtStateLogic.mergeKind(pending.second, kind)
        } else kind
        btPendingKind[key] = connected to mergedKind
        debounceBt(key) {
            btPendingKind.remove(key)
            val now = System.currentTimeMillis()
            if (!connected && now < btSuppressUntilMs) {
                btConnected.remove(key)
                return@debounceBt
            }
            // One capsule per real transition: ACL + profile +
            // audio-route reports of the same event collapse.
            val decision = BtStateLogic.decide(
                key in btConnected, connected
            )
            when (decision) {
                BtStateLogic.Decision.SUPPRESS -> return@debounceBt
                BtStateLogic.Decision.FIRE_CONNECT ->
                    btConnected.add(key)
                BtStateLogic.Decision.FIRE_DISCONNECT -> {
                    btConnected.remove(key)
                }
            }
            val label = name ?: "Unknown"
            val battery = address?.let { addr ->
                val cached = btBattery[addr]
                BtStateLogic.freshBattery(
                    cached?.first, cached?.second ?: 0L, now
                )
            }
            if (!connected && address != null) {
                btBattery.remove(address)
            }
            DiagLog.log(
                DiagLog.SOURCE,
                "bt ${if (connected) "connect" else "disconnect"} " +
                    "kind=$mergedKind name=${name != null} " +
                    "battery=${battery != null}"
            )
            if (BtClassifier.isAudio(mergedKind)) {
                fire(
                    if (connected) CapsuleEvent.HEADPHONES_CONNECTED
                    else CapsuleEvent.HEADPHONES_DISCONNECTED,
                    label, battery, mergedKind
                )
            } else {
                fire(
                    if (connected) CapsuleEvent.BLUETOOTH_CONNECTED
                    else CapsuleEvent.BLUETOOTH_DISCONNECTED,
                    label, battery, mergedKind
                )
            }
        }
    }

    fun fire(
        event: CapsuleEvent, text: String,
        batteryPercent: Int? = null,
        btKind: BtKind? = null
    ) {
        IslandState.showCapsule(
            CapsuleData(
                event, text,
                batteryPercent = BudsLogic.validBattery(batteryPercent),
                btKind = btKind
            )
        )
    }

    /** Paired devices for exclusions screen. */
    fun pairedDevices(context: Context): List<Pair<String, String>> {
        return try {
            val bm = context.getSystemService(BluetoothManager::class.java)
            val adapter: BluetoothAdapter? = bm?.adapter
            adapter?.bondedDevices?.map { device ->
                val name = try { device.name } catch (e: SecurityException) { null } ?: "Unknown"
                name to (device.address ?: "")
            } ?: emptyList()
        } catch (e: Exception) { emptyList() }
    }
}
