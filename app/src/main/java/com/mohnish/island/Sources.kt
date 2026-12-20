package com.mohnish.island

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import java.util.Locale
import kotlin.math.roundToInt

/** Battery / charging source. Plug state trusts the broadcast action
 *  over the sticky intent (BatteryGate) — the v4.0.1 "pill late" race. */
object BatterySource {
    private var chargeCount = -1
    private var wasCharging: Boolean? = null
    private var lowLatch = 0
    private var receiver: BroadcastReceiver? = null
    private val handler = Handler(Looper.getMainLooper())
    @Volatile var level = 0; private set
    @Volatile var charging = false; private set
    @Volatile var voltageText = ""; private set
    @Volatile var wattsText = ""; private set
    @Volatile var tempText = ""; private set
    @Volatile var remainText = ""; private set
    // v4.2.3 live charging stats (FIX423-SWIPE §7).
    private var appContext: Context? = null
    @Volatile private var statsVisible = false
    private var emaCurrentA: Float? = null
    private var energyStartNwh: Long? = null
    private var energyStartMs = 0L
    private var lastStatsLogMs = 0L
    private var lastScaleKey = ""
    private var unavailableLogged = false
    private var dumpsysVoltageV: Float? = null
    private var lastDumpsysMs = 0L
    private var dumpsysInFlight = false
    private var lastPublishedStatsKey = ""
    private var plugAtMs = 0L

    private val statsPoll = object : Runnable {
        override fun run() {
            if (!statsVisible) return
            val app = appContext ?: return
            // Watchdog: never poll collapsed / unplugged / master off.
            if (!charging || !Prefs.masterEnabled ||
                !Prefs.integrationEnabled("charging")
            ) {
                statsVisible = false
                DiagLog.log(
                    DiagLog.SOURCE,
                    "chargeStats poll stop reason=watchdog charging=$charging"
                )
                return
            }
            update(app)
            handler.postDelayed(this, 1000)
        }
    }

    /** Expanded stack contains the charging card (condensed counts). */
    fun setStatsVisible(visible: Boolean, reason: String) {
        if (visible == statsVisible) return
        statsVisible = visible
        DiagLog.log(
            DiagLog.SOURCE,
            "chargeStats poll ${if (visible) "start" else "stop"} reason=$reason"
        )
        handler.removeCallbacks(statsPoll)
        if (visible) handler.post(statsPoll)
    }

    fun start(context: Context) {
        val app = context.applicationContext
        appContext = app
        Prefs.init(app)
        if (receiver != null) {
            // Already registered: still re-query, so integration
            // re-enable / anchor restart while already charging shows
            // the pill now instead of at the next BATTERY_CHANGED.
            DiagLog.log(
                DiagLog.SOURCE,
                "battery start re-query charging=$charging level=$level"
            )
            update(app)
            return
        }
        val newReceiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) =
                safeCallback("batteryReceiver") { onReceiveInner(c, intent) }
            private fun onReceiveInner(c: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_POWER_CONNECTED -> {
                        OverlayController.attach(app)
                        update(app, forcePlug = true)
                        OverlayController.refreshVisibility()
                        // Belt-and-braces retries if sticky data lags.
                        handler.postDelayed({ update(app, forcePlug = true) }, 300)
                        handler.postDelayed({ update(app) }, 1500)
                    }
                    Intent.ACTION_POWER_DISCONNECTED -> {
                        update(app, forceUnplug = true)
                        handler.postDelayed({ update(app, forceUnplug = true) }, 300)
                    }
                    Intent.ACTION_BATTERY_CHANGED -> update(app, intent)
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        try {
            app.registerReceiver(newReceiver, filter)
            // Latch only after success: a throw retries on next start
            // instead of disabling charging detection for the process.
            receiver = newReceiver
            DiagLog.log(DiagLog.SOURCE, "battery receiver registered")
        } catch (e: Exception) {
            DiagLog.log(
                DiagLog.SOURCE,
                "battery register FAILED ${e.javaClass.simpleName} " +
                    "(will retry on next start)"
            )
        }
        update(app)
    }

    fun refresh(context: Context) = update(context.applicationContext)

    private fun update(
        context: Context,
        batteryIntent: Intent? = null,
        forcePlug: Boolean = false,
        forceUnplug: Boolean = false
    ) {
        Prefs.init(context)
        appContext = context.applicationContext
        val intent = batteryIntent
            ?: context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val rawLevel = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        level = if (rawLevel >= 0 && scale > 0) (rawLevel * 100 / scale).coerceIn(0, 100) else 0
        val rawVoltageExtra = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)
        val tempC = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f

        val decision = BatteryGate.decide(
            wasCharging = wasCharging,
            chargeCount = chargeCount,
            plugged = plugged > 0,
            statusChargingOrFull = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL,
            forcePlug = forcePlug,
            forceUnplug = forceUnplug,
            integrationEnabled = Prefs.integrationEnabled("charging") && Prefs.masterEnabled
        )
        val prevCharging = wasCharging
        chargeCount = decision.chargeCount
        wasCharging = decision.isCharging
        charging = decision.isCharging
        if (prevCharging != decision.isCharging) {
            DiagLog.log(
                DiagLog.SOURCE,
                if (decision.isCharging) {
                    "battery plug connected level=$level " +
                        "-> showCard=${decision.showCard}"
                } else {
                    "battery unplug level=$level -> removeCard"
                }
            )
        }

        // Plug epoch (FIX424-LIVE-DISMISS §5.3): first observation
        // already charging seeds without increment; plug-type
        // change while charging counts as a replug.
        LiveHide.init(context)
        if (decision.isCharging) {
            val lastPlug = SuppressionStore.lastPlugType()
            if (prevCharging == null) {
                SuppressionStore.setLastPlugType(plugged)
            } else if (prevCharging == false) {
                SuppressionStore.bumpEpoch("charging")
                SuppressionStore.setLastPlugType(plugged)
                LiveHide.clear("charging", "replug")
            } else if (plugged != 0 && lastPlug != 0 &&
                plugged != lastPlug
            ) {
                SuppressionStore.bumpEpoch("charging")
                SuppressionStore.setLastPlugType(plugged)
                LiveHide.clear("charging", "plugTypeChange")
            } else if (plugged != 0) {
                SuppressionStore.setLastPlugType(plugged)
            }
        } else if (prevCharging == true) {
            LiveHide.clear("charging", "unplug")
            SuppressionStore.setLastPlugType(0)
        }

        if (level > 20) lowLatch = 0
        if (!decision.isCharging) {
            val threshold = when {
                level <= 5 -> 5
                level <= 10 -> 10
                level <= 20 -> 20
                else -> 0
            }
            if (threshold != 0 && (lowLatch == 0 || threshold < lowLatch)) {
                lowLatch = threshold
                val event = when (threshold) {
                    5 -> CapsuleEvent.LOW_BATTERY_5
                    10 -> CapsuleEvent.LOW_BATTERY_10
                    else -> CapsuleEvent.LOW_BATTERY_20
                }
                IslandState.showCapsule(CapsuleData(event, "Low Battery $level%"))
            }
        }

        val bm = context.getSystemService(BatteryManager::class.java)
        val nowMs = System.currentTimeMillis()
        if (prevCharging != true && decision.isCharging) {
            plugAtMs = nowMs
            unavailableLogged = false
            emaCurrentA = null
            energyStartNwh = null
        }
        if (!decision.isCharging) {
            emaCurrentA = null
            energyStartNwh = null
            if (statsVisible) setStatsVisible(false, "unplug")
        }
        // Voltage: magnitude-normalised intent extra, dumpsys fallback.
        val voltage = ChargingStatsLogic.voltage(rawVoltageExtra)
        var voltageSource = if (voltage.volts != null) "intent" else "none"
        var displayVoltage = voltage
        if (voltage.volts == null && decision.isCharging) {
            val cached = dumpsysVoltageV
            if (cached != null) {
                displayVoltage = ChargingStatsLogic.Voltage(cached, "mV", 2)
                voltageSource = "dumpsys"
            } else if (ShizukuHelper.isReady() && !dumpsysInFlight &&
                nowMs - lastDumpsysMs > 5000
            ) {
                dumpsysInFlight = true
                lastDumpsysMs = nowMs
                val app = context.applicationContext
                Thread {
                    val out = ShizukuHelper.exec(app, "dumpsys battery", 3000)
                    val mv = out?.let { ChargingStatsLogic.dumpsysVoltageMv(it) }
                    dumpsysInFlight = false
                    if (mv != null) {
                        dumpsysVoltageV = ChargingStatsLogic.voltage(mv).volts
                        handler.post { update(app) }
                    }
                    DiagLog.log(
                        DiagLog.SOURCE,
                        "chargeStats dumpsys voltageMv=${mv ?: -1}"
                    )
                }.start()
            }
        }
        // Current ladder: NOW -> AVERAGE -> energy-counter delta.
        val rawCurrentNow = try {
            bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
                ?: Int.MIN_VALUE
        } catch (e: Exception) { Int.MIN_VALUE }
        val rawCurrentAvg = try {
            bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE)
                ?: Int.MIN_VALUE
        } catch (e: Exception) { Int.MIN_VALUE }
        val current = ChargingStatsLogic.current(rawCurrentNow, rawCurrentAvg)
        var currentSource = current.source
        var currentScale = current.scale
        val amps = current.amps?.let { raw ->
            val smoothed = ChargingStatsLogic.ema(emaCurrentA, raw)
            emaCurrentA = smoothed
            smoothed
        }
        var watts = ChargingStatsLogic.watts(displayVoltage.volts, amps)
        if (watts == null && decision.isCharging && current.amps == null) {
            val energy = try {
                bm?.getLongProperty(BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER)
                    ?: Long.MIN_VALUE
            } catch (e: Exception) { Long.MIN_VALUE }
            if (energy != Long.MIN_VALUE && energy != 0L) {
                val startE = energyStartNwh
                if (startE == null) {
                    energyStartNwh = energy
                    energyStartMs = nowMs
                } else {
                    watts = ChargingStatsLogic.energyWatts(
                        kotlin.math.abs(energy - startE), nowMs - energyStartMs
                    )
                    if (watts != null) {
                        currentSource = "energy"
                        currentScale = "nWh"
                    }
                }
            }
        }
        voltageText = ChargingStatsLogic.formatVoltage(displayVoltage)
        wattsText = ChargingStatsLogic.formatWatts(watts)
        tempText = if (tempC in -50f..100f) String.format(Locale.US, "%.1f\u00B0C", tempC) else ""
        val remainMs = try { bm?.computeChargeTimeRemaining() ?: -1L } catch (e: Exception) { -1L }
        remainText = if (remainMs in 1..86_400_000L) {
            val mins = (remainMs / 60_000).toInt()
            if (mins >= 60) "${mins / 60} h ${mins % 60} m until full" else "$mins m until full"
        } else ""

        // Raw-value proof (FIX423-SWIPE §7.4): plug, scale/source
        // change, then every 10s while polling. Never per-tick spam.
        val scaleKey = "${displayVoltage.scale}|$voltageSource|" +
            "$currentSource|$currentScale"
        if (decision.isCharging &&
            (prevCharging != decision.isCharging || scaleKey != lastScaleKey ||
                lastStatsLogMs == 0L ||
                (statsVisible && nowMs - lastStatsLogMs >= 10_000))
        ) {
            lastScaleKey = scaleKey
            lastStatsLogMs = nowMs
            DiagLog.log(
                DiagLog.SOURCE,
                "chargeStats rawVoltageExtra=$rawVoltageExtra " +
                    "voltageScale=${displayVoltage.scale} " +
                    "voltageV=${displayVoltage.volts?.let {
                        String.format(Locale.US, "%.2f", it)
                    } ?: "none"} voltageSource=$voltageSource " +
                    "rawCurrentNow=$rawCurrentNow rawCurrentAvg=$rawCurrentAvg " +
                    "currentSource=$currentSource currentScale=$currentScale " +
                    "currentA=${amps?.let {
                        String.format(Locale.US, "%.3f", it)
                    } ?: "none"} watts=${watts?.let {
                        String.format(Locale.US, "%.1f", it)
                    } ?: "none"} level=$level plugged=$plugged " +
                    "status=$status tempC=${String.format(Locale.US, "%.1f", tempC)}"
            )
        }
        if (decision.isCharging && !unavailableLogged &&
            (displayVoltage.volts == null || watts == null) &&
            nowMs - plugAtMs > 6000
        ) {
            // Only after the ladder had a chance; still logged with
            // raw values so a blank is proven, never asserted.
            unavailableLogged = true
            DiagLog.log(
                DiagLog.SOURCE,
                "chargeStats unavailable reason=" +
                    when {
                        displayVoltage.volts == null ->
                            "voltage_raw_$rawVoltageExtra"
                        current.amps == null -> "current_sentinel"
                        else -> "watts_out_of_range"
                    } + " rawVoltageExtra=$rawVoltageExtra " +
                    "rawCurrentNow=$rawCurrentNow rawCurrentAvg=$rawCurrentAvg"
            )
        }

        // Never publish over / delete a charging preview.
        if (IslandState.hasPreview(CardType.CHARGING)) return

        if (!decision.showCard) {
            lastPublishedStatsKey = ""
            IslandState.removeType(CardType.CHARGING)
            return
        }
        val chargingSession = LiveHideLogic.sessionHash(
            "charging:${LiveHide.bootCount()}:" +
                SuppressionStore.epoch("charging")
        )
        if (!LiveHide.epochGate("charging", chargingSession)) {
            lastPublishedStatsKey = ""
            return
        }
        val statsKey = "$level|$voltageText|$wattsText|$tempText|$remainText"
        if (statsKey == lastPublishedStatsKey &&
            IslandState.cardOf(CardType.CHARGING) != null
        ) return
        lastPublishedStatsKey = statsKey
        IslandState.upsertCard(
            CardData(
                type = CardType.CHARGING,
                title = "Charging",
                subtitle = remainText.ifBlank { "Charging" },
                percent = level,
                progress = level / 100f,
                isOn = true,
                extra = mapOf(
                    "voltage" to voltageText,
                    "watts" to wattsText,
                    "temp" to tempText,
                    "remain" to remainText,
                    "liveSession" to chargingSession,
                    "liveState" to when { level < 20 -> "low"; level <= 50 -> "mid"; else -> "high" }
                )
            )
        )
    }
}

/**
 * Torch source with self-proving route ladder (v4.2.2,
 * FIX422-TORCH). The K12x HAL advertises strength max=1 yet the
 * ColorOS panel has levels (owner: 5, OPPO material: 4 modes —
 * N parameterised, phone test settles it). No documented vendor
 * API exists, so the slider stays interactive while UNPROBED and
 * the owner's own drag runs the ladder: (1) app-identity
 * turnOnTorchWithStrengthLevel despite max=1, (2) same call from
 * Shizuku shell identity via persistent bound service. Each is
 * verified by readback/callback, the winner is cached, percent is
 * shown only once verified, and total failure is honest NONE.
 * probe422 DiagLog lines (P0 characteristics incl. Android-15
 * FLASH_TORCH_STRENGTH_MAX_LEVEL, P1 panel readback, P2 ladder
 * attempts, P3 settings snapshot, P4 sysfs/props/services,
 * P5 dumpsys grep) prove the route on-device.
 */
object FlashlightSource {
    @Volatile var isOn = false; private set
    @Volatile var currentLevel = 1; private set
    @Volatile var route: TorchRouteLogic.Route = TorchRouteLogic.Route.UNPROBED
        private set

    private val handler = Handler(Looper.getMainLooper())
    private var appContext: Context? = null
    private var cameraId: String? = null
    private var advertisedMax = 1
    private var defaultLevel = 1
    private val levelsById = mutableMapOf<String, Int>()
    private val backFlashIds = mutableSetOf<String>()
    private val onIds = mutableSetOf<String>()
    private var discoveryDone = false
    private var callbackRegistered = false
    private var registeredAtMs = 0L
    private var lastDiscoveryFailLogMs = 0L
    private var routeLoaded = false
    private var noneToastShown = false
    private var p5Done = false
    private var lastSnapshotMs = 0L
    @Volatile private var lastCallbackLevel = -1
    @Volatile private var lastCallbackMs = 0L
    @Volatile private var ladderRunning = false

    @Volatile private var dragPercent: Int? = null
    @Volatile private var dragFraction: Float? = null
    private var pendingLevel: Int? = null
    private var lastApplyMs = 0L
    private var trailing: Runnable? = null
    // v4.2.3 (FIX423-TORCH §2.3-§2.4): drag lifetime + hardware truth.
    @Volatile private var dragging = false
    @Volatile private var lastAppliedLevel = 0
    private var lastLoggedSkipLevel = -1
    private var lastDragSegmentLevel = -1

    private fun sdk33() = android.os.Build.VERSION.SDK_INT >= 33

    private fun activeId(): String? =
        cameraId?.takeIf { it in onIds } ?: onIds.firstOrNull()

    /** Effective level count N for mapping (advertised or panel). */
    val effectiveMaxLevel: Int
        get() = TorchRouteLogic.effectiveN(
            route, advertisedMax,
            try { Prefs.torchVerifiedN } catch (e: Exception) { 0 }
        )

    /** Percent may be shown (route verified). */
    val strengthSupported: Boolean
        get() = sdk33() && TorchRouteLogic.percentHonest(route)

    /** Slider interactive until proven dead (route NONE). */
    val sliderInteractive: Boolean
        get() = sdk33() && TorchRouteLogic.sliderInteractive(route)

    fun storedLevel(): Int {
        val n = effectiveMaxLevel
        var lvl = try { Prefs.flashlightLevel } catch (e: Exception) { 0 }
        val explicit = try { Prefs.flashlightLevelExplicit } catch (e: Exception) { false }
        if (lvl <= 0 || (!explicit && strengthSupported && lvl < n &&
                route != TorchRouteLogic.Route.PUBLIC)
        ) {
            // v4.2.1 clamped stored level to 1 (max=1). With no
            // explicit user choice, default to full once a route
            // verifies (panel/QS expectation).
            lvl = if (explicit && lvl > 0) lvl else n
            try { Prefs.flashlightLevel = lvl } catch (e: Exception) {}
        }
        return lvl.coerceIn(1, n.coerceAtLeast(1))
    }

    private fun storeLevel(level: Int, explicit: Boolean = false) {
        val n = effectiveMaxLevel
        try {
            Prefs.flashlightLevel = level.coerceIn(1, n.coerceAtLeast(1))
            Prefs.flashlightBrightness = TorchLevels.fractionForLevel(level, n)
            if (explicit) Prefs.flashlightLevelExplicit = true
        } catch (e: Exception) { /* Prefs not init yet */ }
    }

    fun displayPercent(): Int = when {
        !strengthSupported -> -1
        dragPercent != null -> dragPercent!!
        isOn -> TorchLevels.percentForLevel(currentLevel, effectiveMaxLevel)
        else -> TorchLevels.percentForLevel(storedLevel(), effectiveMaxLevel)
    }

    fun displayFraction(): Float = when {
        route == TorchRouteLogic.Route.NONE -> 1f
        dragFraction != null -> dragFraction!!
        strengthSupported && isOn ->
            TorchLevels.fractionForLevel(currentLevel, effectiveMaxLevel)
        strengthSupported ->
            TorchLevels.fractionForLevel(storedLevel(), effectiveMaxLevel)
        else -> dragFraction ?: 1f
    }

    fun subtitle(): String = when {
        !isOn -> "Off"
        !strengthSupported -> "On"
        else -> "${displayPercent()}% brightness"
    }

    private fun loadRoute() {
        if (routeLoaded) return
        routeLoaded = true
        val cached = try {
            TorchRouteLogic.Route.valueOf(Prefs.torchRoute)
        } catch (e: Exception) { TorchRouteLogic.Route.UNPROBED }
        // 414 = route-cache schema (not app version); bumping it would
        // discard the proven APP_UNADVERTISED route on upgrade.
        val versionOk = try { Prefs.torchRouteVersion == 414 } catch (e: Exception) { false }
        route = TorchRouteLogic.initialRoute(advertisedMax, cached, versionOk)
        DiagLog.log(
            DiagLog.TORCH,
            "probe422 route loaded=$route advertisedMax=$advertisedMax " +
                "cached=$cached versionOk=$versionOk N=${effectiveMaxLevel}"
        )
    }

    private fun cacheRoute(newRoute: TorchRouteLogic.Route) {
        route = newRoute
        try {
            Prefs.torchRoute = newRoute.name
            Prefs.torchRouteVersion = 414
            if (TorchRouteLogic.percentHonest(newRoute)) {
                Prefs.torchVerifiedN = effectiveMaxLevel
            }
        } catch (e: Exception) {}
        DiagLog.log(
            DiagLog.TORCH,
            "probe422 route verified=$newRoute N=${effectiveMaxLevel}"
        )
    }

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(id: String, enabled: Boolean) =
            safeCallback("torchModeChanged") {
                onTorchModeChangedInner(id, enabled)
            }
        private fun onTorchModeChangedInner(id: String, enabled: Boolean) {
            val initial = System.currentTimeMillis() - registeredAtMs < 1000
            if (discoveryDone && backFlashIds.isNotEmpty() && id !in backFlashIds) {
                DiagLog.log(
                    DiagLog.SOURCE,
                    "torch onTorchModeChanged id=${DiagLog.idHash(id)} " +
                        "enabled=$enabled ignored=non-back-flash"
                )
                return
            }
            val wasOn = isOn
            if (enabled) onIds.add(id) else onIds.remove(id)
            isOn = onIds.isNotEmpty()
            // On-epoch (FIX424-LIVE-DISMISS §5.4): initial callback
            // seeds; off clears the hide; next on is a new session.
            appContext?.let { LiveHide.init(it) }
            if (isOn && !wasOn && !initial) {
                SuppressionStore.bumpEpoch("flashlight")
            }
            if (!isOn && wasOn) {
                LiveHide.clear("flashlight", "torchOff")
            }
            val readback = if (enabled) readbackLevel(id) else null
            if (readback != null) {
                currentLevel = readback
                if (!dragging) lastAppliedLevel = readback
            }
            // P1: panel readback separator — does readback track
            // ColorOS panel min/max?
            DiagLog.log(
                DiagLog.TORCH,
                "probe422 P1 readback id=${DiagLog.idHash(id)} " +
                    "level=${readback ?: -1} isOn=$enabled from=mode"
            )
            DiagLog.log(
                DiagLog.SOURCE,
                "torch onTorchModeChanged id=${DiagLog.idHash(id)} " +
                    "enabled=$enabled chosen=${id == cameraId} " +
                    "onIds=${DiagLog.idsHash(onIds)} initial=$initial -> publish isOn=$isOn"
            )
            if (!enabled) {
                dragPercent = null; dragFraction = null
                TorchShellClient.release()
            }
            snapshotProbes("mode")
            publish()
        }

        override fun onTorchModeUnavailable(id: String) =
            safeCallback("torchUnavailable") {
                onTorchModeUnavailableInner(id)
            }
        private fun onTorchModeUnavailableInner(id: String) {
            onIds.remove(id)
            isOn = onIds.isNotEmpty()
            DiagLog.log(
                DiagLog.SOURCE,
                "torch onTorchModeUnavailable id=${DiagLog.idHash(id)} -> isOn=$isOn"
            )
            if (!isOn) {
                TorchShellClient.release()
                LiveHide.clear("flashlight", "torchOff")
            }
            publish()
        }

        override fun onTorchStrengthLevelChanged(id: String, level: Int) =
            safeCallback("torchStrength") {
                onTorchStrengthInner(id, level)
            }
        private fun onTorchStrengthInner(id: String, level: Int) {
            if (discoveryDone && backFlashIds.isNotEmpty() && id !in backFlashIds) {
                return
            }
            currentLevel = level
            lastCallbackLevel = level
            lastCallbackMs = System.currentTimeMillis()
            if (strengthSupported) storeLevel(level)
            if (!dragging) {
                // Panel/callback is hardware truth when not dragging.
                lastAppliedLevel = level
                dragPercent = null; dragFraction = null
            }
            DiagLog.log(
                DiagLog.TORCH,
                "probe422 P1 readback id=${DiagLog.idHash(id)} level=$level " +
                    "isOn=$isOn from=callback dragging=$dragging"
            )
            // During a drag, publish only on segment change.
            if (!dragging ||
                TorchLevels.percentForLevel(level, effectiveMaxLevel) != dragPercent
            ) publish()
        }
    }

    private fun readbackLevel(id: String): Int? {
        if (!sdk33()) return null
        val ctx = appContext ?: return null
        return try {
            ctx.getSystemService(CameraManager::class.java)
                ?.getTorchStrengthLevel(id)
        } catch (e: Exception) {
            DiagLog.log(
                DiagLog.TORCH,
                "readback id=${DiagLog.idHash(id)} FAILED " +
                    "${e.javaClass.simpleName}"
            )
            null
        }
    }

    fun start(
        context: Context, from: String = "unknown",
        publishAfter: Boolean = true, logStart: Boolean = true
    ) {
        val app = context.applicationContext
        appContext = app
        Prefs.init(app)
        DiagLog.init(app)
        if (logStart) {
            DiagLog.log(DiagLog.SOURCE, "sources start requested from=$from")
        }
        discover(app)
        loadRoute()
        if (callbackRegistered) {
            if (publishAfter) publish()
            return
        }
        val cm = app.getSystemService(CameraManager::class.java)
        if (cm == null) {
            DiagLog.log(
                DiagLog.SOURCE,
                "torch register FAILED no CameraManager (will retry on next start)"
            )
            return
        }
        registeredAtMs = System.currentTimeMillis()
        try {
            cm.registerTorchCallback(torchCallback, handler)
            callbackRegistered = true
            DiagLog.log(
                DiagLog.SOURCE,
                "torch callback registered ids=${DiagLog.idsHash(backFlashIds)} " +
                    "chosen=${DiagLog.idHash(cameraId)} advertisedMax=$advertisedMax " +
                    "route=$route"
            )
        } catch (e: Exception) {
            DiagLog.log(
                DiagLog.SOURCE,
                "torch register FAILED ${e.javaClass.simpleName} " +
                    "(will retry on next start)"
            )
        }
        if (publishAfter) publish()
    }

    /** P0: scan ALL cameras, both key generations, log everything. */
    private fun discover(app: Context) {
        if (discoveryDone) return
        val cm = app.getSystemService(CameraManager::class.java) ?: return
        data class Cand(
            val id: String, val max: Int, val def: Int, val logical: Boolean,
            val back: Boolean = true
        )
        val candidates = mutableListOf<Cand>()
        try {
            for (id in cm.cameraIdList) {
                try {
                    val chars = cm.getCameraCharacteristics(id)
                    val flash = chars.get(
                        android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE
                    )
                    val facing = chars.get(
                        android.hardware.camera2.CameraCharacteristics.LENS_FACING
                    )
                    var maxOld = 1; var defOld = 1
                    var maxTorch35 = -1; var defTorch35 = -1
                    var maxSingle35 = -1
                    if (sdk33()) {
                        maxOld = try {
                            chars.get(
                                android.hardware.camera2.CameraCharacteristics
                                    .FLASH_INFO_STRENGTH_MAXIMUM_LEVEL
                            ) ?: 1
                        } catch (e: Exception) { 1 }
                        defOld = try {
                            chars.get(
                                android.hardware.camera2.CameraCharacteristics
                                    .FLASH_INFO_STRENGTH_DEFAULT_LEVEL
                            ) ?: 1
                        } catch (e: Exception) { 1 }
                    }
                    if (android.os.Build.VERSION.SDK_INT >= 35) {
                        maxTorch35 = try {
                            chars.get(
                                android.hardware.camera2.CameraCharacteristics
                                    .FLASH_TORCH_STRENGTH_MAX_LEVEL
                            ) ?: -1
                        } catch (e: Exception) { -1 }
                        defTorch35 = try {
                            chars.get(
                                android.hardware.camera2.CameraCharacteristics
                                    .FLASH_TORCH_STRENGTH_DEFAULT_LEVEL
                            ) ?: -1
                        } catch (e: Exception) { -1 }
                        maxSingle35 = try {
                            chars.get(
                                android.hardware.camera2.CameraCharacteristics
                                    .FLASH_SINGLE_STRENGTH_MAX_LEVEL
                            ) ?: -1
                        } catch (e: Exception) { -1 }
                    }
                    val logical = try {
                        chars.get(
                            android.hardware.camera2.CameraCharacteristics
                                .REQUEST_AVAILABLE_CAPABILITIES
                        )?.contains(
                            android.hardware.camera2.CameraCharacteristics
                                .REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA
                        ) == true
                    } catch (e: Exception) { false }
                    val physical = try {
                        chars.physicalCameraIds?.size ?: 0
                    } catch (e: Exception) { 0 }
                    val isBackFlash = flash == true &&
                        facing == android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK
                    DiagLog.log(
                        DiagLog.TORCH,
                        "probe422 P0 id=${DiagLog.idHash(id)} facing=$facing " +
                            "flash=$flash maxOld=$maxOld defOld=$defOld " +
                            "maxTorch35=$maxTorch35 defTorch35=$defTorch35 " +
                            "maxSingle35=$maxSingle35 logical=$logical " +
                            "physical=$physical backFlash=$isBackFlash"
                    )
                    // Flash/torch/strength-named characteristic keys.
                    try {
                        val named = chars.keys.filter { key ->
                            val n = key.name.lowercase()
                            n.contains("flash") || n.contains("torch") ||
                                n.contains("strength")
                        }
                        named.forEach { key ->
                            val v = try { chars.get(key) } catch (e: Exception) { null }
                            DiagLog.log(
                                DiagLog.TORCH,
                                "probe422 P0 key id=${DiagLog.idHash(id)} " +
                                    "name=${key.name} value=$v"
                            )
                        }
                    } catch (e: Exception) { /* keys unavailable */ }
                    // v4.2.22: some phones don't label the flash
                    // camera LENS_FACING_BACK — torch tap was dead
                    // there. Keep every flash camera; back wins.
                    if (flash == true) {
                        val max = maxOf(maxOld, maxTorch35).coerceAtLeast(1)
                        candidates += Cand(
                            id, max, defOld.coerceAtLeast(1), logical,
                            back = isBackFlash
                        )
                    }
                } catch (e: Exception) {
                    DiagLog.log(
                        DiagLog.TORCH,
                        "discovery id=${DiagLog.idHash(id)} FAILED " +
                            "${e.javaClass.simpleName}"
                    )
                }
            }
        } catch (e: Exception) {
            val now = System.currentTimeMillis()
            if (now - lastDiscoveryFailLogMs > 60_000) {
                lastDiscoveryFailLogMs = now
                DiagLog.log(
                    DiagLog.TORCH,
                    "discovery FAILED ${e.javaClass.simpleName} " +
                        "(will retry on next start)"
                )
            }
            return
        }
        if (candidates.isEmpty()) {
            DiagLog.log(DiagLog.TORCH, "discovery: no flash camera found")
            return
        }
        val chosen = candidates.maxWithOrNull(
            compareBy<Cand> { it.back }.thenBy { it.max }
                .thenBy { it.logical }
        ) ?: candidates.first()
        backFlashIds.clear(); backFlashIds.addAll(candidates.map { it.id })
        levelsById.clear(); candidates.forEach { levelsById[it.id] = it.max }
        cameraId = chosen.id
        advertisedMax = chosen.max
        defaultLevel = chosen.def
        if (currentLevel < 1) currentLevel = defaultLevel
        discoveryDone = true
        DiagLog.log(
            DiagLog.TORCH,
            "probe422 P0 chosen=${DiagLog.idHash(chosen.id)} " +
                "advertisedMax=$advertisedMax candidates=${candidates.size} " +
                "sdk=${android.os.Build.VERSION.SDK_INT}"
        )
    }

    /** P3/P4/P5 filtered snapshots via Shizuku (debounced, capped). */
    private fun snapshotProbes(from: String) {
        val ctx = appContext ?: return
        val now = System.currentTimeMillis()
        if (now - lastSnapshotMs < 3_000) return
        lastSnapshotMs = now
        if (!ShizukuHelper.isReady()) {
            DiagLog.log(
                DiagLog.TORCH,
                "probe422 P3/P4 skipped from=$from shizuku not ready"
            )
            return
        }
        Thread {
            try {
                val settings = ShizukuHelper.exec(
                    ctx,
                    "settings list system | grep -iE 'torch|flash'; " +
                        "settings list global | grep -iE 'torch|flash'; " +
                        "settings list secure | grep -iE 'torch|flash'",
                    6_000
                )
                settings?.lineSequence()?.drop(1)?.filter { it.isNotBlank() }
                    ?.take(40)?.forEach { line ->
                        DiagLog.log(DiagLog.TORCH, "probe422 P3 settings $line")
                    }
                val sysfs = ShizukuHelper.exec(
                    ctx,
                    "ls /sys/class/leds; " +
                        "for d in /sys/class/leds/*torch* /sys/class/leds/*flash*; do " +
                        "[ -d \"\$d\" ] && echo \"node=\$d brightness=\$(cat \$d/brightness 2>/dev/null) max=\$(cat \$d/max_brightness 2>/dev/null)\"; done; " +
                        "getprop | grep -iE 'torch|flash'; " +
                        "service list | grep -iE 'oplus|torch|flash|lights'; " +
                        "cmd -l | grep -i cam",
                    6_000
                )
                sysfs?.lineSequence()?.drop(1)?.filter { it.isNotBlank() }
                    ?.take(60)?.forEach { line ->
                        DiagLog.log(DiagLog.TORCH, "probe422 P4 $line")
                    }
                if (!p5Done) {
                    p5Done = true
                    val dump = ShizukuHelper.exec(
                        ctx,
                        "dumpsys media.camera | grep -iE 'flash|torch|strength' | head -n 100",
                        8_000
                    )
                    dump?.lineSequence()?.drop(1)?.filter { it.isNotBlank() }
                        ?.take(100)?.forEach { line ->
                            DiagLog.log(
                                DiagLog.TORCH,
                                "probe422 P5 ${line.trim().take(200)}"
                            )
                        }
                }
            } catch (e: Exception) {
                DiagLog.log(
                    DiagLog.TORCH,
                    "probe422 snapshot FAILED ${e.javaClass.simpleName}"
                )
            }
        }.start()
    }

    private fun torchSession(): String = LiveHideLogic.sessionHash(
        "flashlight:${LiveHide.bootCount()}:" +
            SuppressionStore.epoch("flashlight")
    )

    private fun cardExtra(): Map<String, String> = mapOf(
        "strengthSupported" to strengthSupported.toString(),
        "sliderInteractive" to sliderInteractive.toString(),
        "route" to route.name,
        "level" to currentLevel.toString(),
        "maxLevel" to effectiveMaxLevel.toString(),
        "liveSession" to torchSession(),
        "liveState" to "on"
    )

    fun publish() {
        if (IslandState.hasPreview(CardType.FLASHLIGHT)) return
        if (!Prefs.masterEnabled || !Prefs.integrationEnabled("flashlight")) {
            IslandState.removeType(CardType.FLASHLIGHT); return
        }
        if (isOn) {
            if (!LiveHide.epochGate("flashlight", torchSession())) return
            IslandState.upsertCard(
                CardData(
                    type = CardType.FLASHLIGHT,
                    title = "Flashlight",
                    subtitle = subtitle(),
                    percent = displayPercent(),
                    progress = displayFraction(),
                    isOn = true,
                    extra = cardExtra()
                )
            )
        } else {
            val existing = IslandState.cardOf(CardType.FLASHLIGHT)
            if (existing != null && IslandState.state.value.expanded) {
                IslandState.upsertCard(
                    existing.copy(
                        subtitle = "Off", isOn = false,
                        percent = displayPercent(),
                        progress = displayFraction(),
                        extra = cardExtra()
                    )
                )
            } else {
                IslandState.removeType(CardType.FLASHLIGHT)
            }
        }
    }

    fun showCard() {
        // Explicit summon clears a live hide (owner asked for it).
        LiveHide.clear("flashlight", "showCard")
        // P1 card-open readback.
        val id = activeId() ?: cameraId
        if (id != null) {
            val rb = readbackLevel(id)
            if (rb != null && isOn) currentLevel = rb
            DiagLog.log(
                DiagLog.TORCH,
                "probe422 P1 readback id=${DiagLog.idHash(id)} " +
                    "level=${rb ?: -1} isOn=$isOn from=cardOpen route=$route"
            )
        }
        IslandState.upsertCard(
            CardData(
                type = CardType.FLASHLIGHT,
                title = "Flashlight",
                subtitle = subtitle(),
                percent = displayPercent(),
                progress = displayFraction(),
                isOn = isOn,
                extra = cardExtra()
            )
        )
        IslandState.bringToTop(CardType.FLASHLIGHT)
        IslandState.setExpanded(true)
    }

    fun toggle(context: Context) = setTorch(context, !isOn)

    fun setTorch(context: Context, on: Boolean) {
        start(context, from = "setTorch", publishAfter = false, logStart = false)
        val app = context.applicationContext
        val cm = app.getSystemService(CameraManager::class.java)
        if (cm == null) {
            DiagLog.log(DiagLog.TORCH, "setTorch on=$on FAILED no CameraManager")
            publish(); return
        }
        if (on) {
            val id = cameraId
            if (id == null) {
                DiagLog.log(DiagLog.TORCH, "setTorch on=true FAILED no chosen camera")
                android.widget.Toast.makeText(
                    app, "Torch not available on this phone",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
                publish(); return
            }
            when {
                strengthSupported -> applyLevel(app, id, storedLevel(), turningOn = true)
                route == TorchRouteLogic.Route.UNPROBED &&
                    Prefs.flashlightLevelExplicit &&
                    storedLevel() < effectiveMaxLevel -> {
                    // Stored dim level + unprobed: run ladder on power-on.
                    plainOn(cm, id)
                    runLadder(app, storedLevel())
                }
                else -> plainOn(cm, id)
            }
        } else {
            val ids = onIds.toList().ifEmpty { listOfNotNull(cameraId) }
            for (id in ids) {
                try {
                    cm.setTorchMode(id, false)
                    onIds.remove(id)
                    DiagLog.log(
                        DiagLog.TORCH,
                        "apply mode=off id=${DiagLog.idHash(id)} result=ok"
                    )
                } catch (e: Exception) {
                    DiagLog.log(
                        DiagLog.TORCH,
                        "apply mode=off id=${DiagLog.idHash(id)} " +
                            "result=error:${e.javaClass.simpleName}"
                    )
                }
            }
            isOn = onIds.isNotEmpty()
            dragPercent = null; dragFraction = null
            if (!isOn) TorchShellClient.release()
        }
        publish()
    }

    private fun plainOn(cm: CameraManager, id: String) {
        try {
            cm.setTorchMode(id, true)
            onIds.add(id); isOn = true
            DiagLog.log(
                DiagLog.TORCH,
                "apply mode=on id=${DiagLog.idHash(id)} result=ok route=$route"
            )
        } catch (e: Exception) {
            DiagLog.log(
                DiagLog.TORCH,
                "apply mode=on id=${DiagLog.idHash(id)} " +
                    "result=error:${e.javaClass.simpleName}"
            )
        }
    }

    /**
     * Apply via verified route. APP/PUBLIC: direct call (level may
     * exceed advertised max on APP_UNADVERTISED — that is the point,
     * capped at panel N). SHELL: persistent bound service on a
     * background thread, result logged, publish on success.
     */
    private fun applyLevel(
        app: Context, id: String, level: Int, turningOn: Boolean = false
    ): Boolean {
        val target = level.coerceIn(1, effectiveMaxLevel.coerceAtLeast(1))
        if (!sdk33() || !strengthSupported) return false
        if (isOn && !turningOn && target == lastAppliedLevel) {
            if (lastLoggedSkipLevel != target) {
                lastLoggedSkipLevel = target
                DiagLog.log(
                    DiagLog.TORCH,
                    "apply level=$target skipped (already applied)"
                )
            }
            return true
        }
        if (route == TorchRouteLogic.Route.SHELL_API) {
            Thread {
                val t0 = System.currentTimeMillis()
                val svc = TorchShellClient.bind(app)
                val result = try {
                    svc?.setTorchStrength(id, target) ?: "error:BindFailed"
                } catch (e: Exception) {
                    "error:${e.javaClass.simpleName}"
                }
                val readback = readbackLevel(id)
                DiagLog.log(
                    DiagLog.TORCH,
                    "probe422 P2 route=shell level=$target result=$result " +
                        "readback=${readback ?: -1} ms=${System.currentTimeMillis() - t0}"
                )
                if (result.startsWith("ok")) {
                    lastAppliedLevel = target
                    currentLevel = readback?.takeIf { it > 0 } ?: target
                    onIds.add(id); isOn = true
                    storeLevel(target)
                    lastApplyMs = System.currentTimeMillis()
                }
                handler.post { publish() }
            }.start()
            // Optimistic local level so drag display tracks finger;
            // corrected by readback publish above.
            lastAppliedLevel = target
            currentLevel = target
            onIds.add(id); isOn = true
            storeLevel(target)
            lastApplyMs = System.currentTimeMillis()
            return true
        }
        val cm = app.getSystemService(CameraManager::class.java) ?: return false
        return try {
            cm.turnOnTorchWithStrengthLevel(id, target)
            lastAppliedLevel = target
            lastLoggedSkipLevel = -1
            currentLevel = target
            onIds.add(id); isOn = true
            storeLevel(target)
            lastApplyMs = System.currentTimeMillis()
            DiagLog.log(
                DiagLog.TORCH,
                "apply level=$target id=${DiagLog.idHash(id)} result=ok route=$route"
            )
            true
        } catch (e: Exception) {
            DiagLog.log(
                DiagLog.TORCH,
                "apply level=$target id=${DiagLog.idHash(id)} " +
                    "result=error:${e.javaClass.simpleName}"
            )
            readbackLevel(id)?.let { currentLevel = it }
            dragPercent = null; dragFraction = null
            publish()
            false
        }
    }

    /**
     * Route ladder (background): app identity first, then shell.
     * Verified = no throw AND (readback == level OR strength
     * callback == level within 300ms). Readback can echo a level
     * the HAL clamps internally — owner visual check is the real
     * pass, readback is necessary not sufficient.
     */
    private fun runLadder(app: Context, targetLevel: Int) {
        if (ladderRunning) return
        ladderRunning = true
        Thread {
            try {
                val level = targetLevel.coerceIn(1, TorchRouteLogic.PANEL_LEVELS)
                val cm = app.getSystemService(CameraManager::class.java)
                var appVerified = false
                var shellVerified = false
                val failures = mutableListOf<String>()
                // 1) App identity, chosen id then other back-flash ids.
                if (cm != null && sdk33()) {
                    val ids = listOfNotNull(cameraId) +
                        backFlashIds.filter { it != cameraId }
                    for (id in ids) {
                        val t0 = System.currentTimeMillis()
                        try {
                            lastCallbackLevel = -1
                            cm.turnOnTorchWithStrengthLevel(id, level)
                            var readback = readbackLevel(id)
                            if (readback != level) {
                                Thread.sleep(300)
                                readback = readbackLevel(id)
                            }
                            val callback = if (
                                lastCallbackLevel == level &&
                                System.currentTimeMillis() - lastCallbackMs < 2_000
                            ) level else -1
                            appVerified = readback == level || callback == level
                            DiagLog.log(
                                DiagLog.TORCH,
                                "probe422 P2 route=app level=$level result=ok " +
                                    "readback=${readback ?: -1} callback=$callback " +
                                    "verified=$appVerified ms=${System.currentTimeMillis() - t0}"
                            )
                            if (appVerified) {
                                currentLevel = level
                                onIds.add(id); isOn = true
                                break
                            } else {
                                failures += "app:readback=${readback ?: -1}"
                            }
                        } catch (e: Exception) {
                            failures += "app:${e.javaClass.simpleName}"
                            DiagLog.log(
                                DiagLog.TORCH,
                                "probe422 P2 route=app level=$level " +
                                    "result=error:${e.javaClass.simpleName} " +
                                    "readback=-1 callback=-1"
                            )
                        }
                    }
                }
                // 2) Shell identity via persistent bound service.
                val shizukuReady = ShizukuHelper.isReady()
                if (!appVerified && shizukuReady && sdk33()) {
                    val id = activeId() ?: cameraId
                    if (id != null) {
                        val t0 = System.currentTimeMillis()
                        val svc = TorchShellClient.bind(app)
                        val result = try {
                            svc?.setTorchStrength(id, level) ?: "error:BindFailed"
                        } catch (e: Exception) {
                            "error:${e.javaClass.simpleName}"
                        }
                        var readback = readbackLevel(id)
                        if (readback != level && result.startsWith("ok")) {
                            Thread.sleep(300)
                            readback = readbackLevel(id)
                        }
                        val callback = if (
                            lastCallbackLevel == level &&
                            System.currentTimeMillis() - lastCallbackMs < 2_000
                        ) level else -1
                        shellVerified = result.startsWith("ok") &&
                            (readback == level || callback == level)
                        DiagLog.log(
                            DiagLog.TORCH,
                            "probe422 P2 route=shell level=$level result=$result " +
                                "readback=${readback ?: -1} callback=$callback " +
                                "verified=$shellVerified ms=${System.currentTimeMillis() - t0}"
                        )
                        if (shellVerified) {
                            currentLevel = level
                            onIds.add(id); isOn = true
                        } else {
                            failures += "shell:$result"
                            TorchShellClient.release()
                        }
                    }
                } else if (!appVerified && !shizukuReady) {
                    failures += "shell:shizuku-not-ready"
                }
                val newRoute = TorchRouteLogic.afterAttempt(
                    appVerified, shellVerified, shizukuReady
                )
                if (newRoute == TorchRouteLogic.Route.NONE) {
                    DiagLog.log(
                        DiagLog.TORCH,
                        "probe422 route NONE failures=$failures"
                    )
                    cacheRoute(newRoute)
                    dragPercent = null; dragFraction = null
                    if (!noneToastShown) {
                        noneToastShown = true
                        handler.post {
                            android.widget.Toast.makeText(
                                app,
                                "Torch brightness not available on this phone",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                } else if (newRoute != TorchRouteLogic.Route.UNPROBED) {
                    cacheRoute(newRoute)
                    storeLevel(level, explicit = true)
                    dragPercent = null; dragFraction = null
                } else {
                    DiagLog.log(
                        DiagLog.TORCH,
                        "probe422 route still UNPROBED failures=$failures " +
                            "(shizuku off — not caching NONE)"
                    )
                    dragPercent = null; dragFraction = null
                }
                handler.post { publish() }
            } catch (e: Exception) {
                DiagLog.log(
                    DiagLog.TORCH,
                    "probe422 ladder FAILED ${e.javaClass.simpleName}"
                )
            } finally {
                ladderRunning = false
            }
        }.start()
    }

    fun setBrightness(context: Context, fraction: Float) {
        prevDragPercent = dragPercent
        start(context, from = "setBrightness", publishAfter = false, logStart = false)
        if (route == TorchRouteLogic.Route.NONE || !sdk33()) {
            // Honest NONE: slider disabled in UI, never fake percent.
            publish()
            return
        }
        val app = context.applicationContext
        val n = effectiveMaxLevel
        val level = TorchLevels.levelForFraction(fraction, n)
        dragFraction = fraction.coerceIn(0f, 1f)
        if (strengthSupported) {
            dragPercent = TorchLevels.percentForLevel(level, n)
            storeLevel(level, explicit = true)
        }
        if (!isOn) {
            // Slider position stored; next power-on applies it
            // (ladder runs then if still unprobed).
            if (!strengthSupported) {
                try {
                    Prefs.flashlightLevel = level
                    Prefs.flashlightLevelExplicit = true
                } catch (e: Exception) {}
            }
            dragPercent = null
            publish()
            return
        }
        if (!strengthSupported) {
            // UNPROBED + torch on: owner's drag runs the ladder.
            runLadder(app, level)
            publish()
            return
        }
        val throttleMs = if (route == TorchRouteLogic.Route.SHELL_API) 150L else 55L
        val now = System.currentTimeMillis()
        val decision = TorchApplyGate.decide(
            nowMs = now, lastApplyMs = lastApplyMs, throttleMs = throttleMs,
            level = level, lastAppliedLevel = lastAppliedLevel,
            pendingLevel = pendingLevel
        )
        if (level != lastDragSegmentLevel) {
            val firstSegment = lastDragSegmentLevel == -1
            lastDragSegmentLevel = level
            if (dragging && !firstSegment) {
                // Detent tick per segment (pref-gated haptic).
                appContext?.let { Actions.haptic(it) }
            }
            DiagLog.log(
                DiagLog.TORCH,
                "torch slider segment level=$level applied=" +
                    when (decision) {
                        TorchApplyGate.Decision.APPLY -> "now"
                        TorchApplyGate.Decision.QUEUE -> "queued"
                        TorchApplyGate.Decision.SKIP -> "skip"
                    }
            )
        }
        when (decision) {
            TorchApplyGate.Decision.APPLY -> {
                pendingLevel = null
                trailing?.let { handler.removeCallbacks(it) }
                trailing = null
                val id = activeId() ?: cameraId
                if (id != null) applyLevel(app, id, level)
            }
            TorchApplyGate.Decision.QUEUE -> {
                pendingLevel = level
                scheduleTrailing(app, throttleMs)
            }
            TorchApplyGate.Decision.SKIP -> { /* already at level */ }
        }
        // Publish only when the displayed percent/segment changes
        // during a drag (thumb itself is local widget state).
        if (!dragging || dragPercent != prevDragPercent) publish()
    }

    private var prevDragPercent: Int? = null

    /** Finger down on the slider zone (claim-on-down). */
    fun onSliderDragStart() {
        dragging = true
        lastDragSegmentLevel = -1
        DiagLog.log(
            DiagLog.TORCH,
            "torch slider grab frac=${displayFraction()} " +
                "level=${if (isOn) currentLevel else storedLevel()} isOn=$isOn"
        )
    }

    /** Release/cancel: flush the final level now, then clear drag. */
    fun onSliderDragEnd(context: Context, fraction: Float) {
        val app = context.applicationContext
        dragging = false
        trailing?.let { handler.removeCallbacks(it) }
        trailing = null
        pendingLevel = null
        var applied = "skip"
        if (isOn && strengthSupported) {
            val level = TorchLevels.levelForFraction(
                fraction, effectiveMaxLevel
            )
            val decision = TorchApplyGate.decide(
                nowMs = System.currentTimeMillis(),
                lastApplyMs = lastApplyMs, throttleMs = 0L,
                level = level, lastAppliedLevel = lastAppliedLevel,
                pendingLevel = null, release = true
            )
            if (decision == TorchApplyGate.Decision.APPLY) {
                val id = activeId() ?: cameraId
                if (id != null && applyLevel(app, id, level)) {
                    applied = "now"
                } else applied = "failed"
            }
            DiagLog.log(
                DiagLog.TORCH,
                "torch slider release level=$level applied=$applied"
            )
        } else {
            DiagLog.log(
                DiagLog.TORCH,
                "torch slider release frac=$fraction applied=stored isOn=$isOn"
            )
        }
        dragPercent = null; dragFraction = null
        lastDragSegmentLevel = -1
        publish()
    }

    /** Direction-lock abort: no seek; clear drag state only. */
    fun onSliderDragAbort(dyDp: Float) {
        dragging = false
        dragPercent = null; dragFraction = null
        lastDragSegmentLevel = -1
        DiagLog.log(DiagLog.TORCH, "torch slider abort dy=$dyDp")
        publish()
    }

    private fun scheduleTrailing(app: Context, throttleMs: Long) {
        if (trailing != null) return // scheduled once, never pushed out
        val dueIn = (TorchApplyGate.trailingDueAt(lastApplyMs, throttleMs) -
            System.currentTimeMillis()).coerceAtLeast(0L)
        val r = Runnable {
            trailing = null
            val pending = pendingLevel
            pendingLevel = null
            if (pending != null && pending != lastAppliedLevel &&
                isOn && strengthSupported
            ) {
                val id = activeId() ?: cameraId
                if (id != null) applyLevel(app, id, pending)
            }
            if (!dragging) {
                dragPercent = null; dragFraction = null
            }
            publish()
        }
        trailing = r
        handler.postDelayed(r, dueIn)
    }
}

/** Volume + ringer profile (spec §2.10). */
object VolumeSource {
    fun percent(context: Context): Int {
        val am = context.getSystemService(AudioManager::class.java) ?: return 70
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        return (am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max).coerceIn(0, 100)
    }

    fun setPercent(context: Context, percent: Int) {
        val am = context.getSystemService(AudioManager::class.java) ?: return
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        am.setStreamVolume(
            AudioManager.STREAM_MUSIC,
            (percent.coerceIn(0, 100) * max / 100f).roundToInt().coerceIn(0, max), 0
        )
    }

    fun ringerMode(context: Context): Int =
        context.getSystemService(AudioManager::class.java)?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL

    fun setRingerMode(context: Context, mode: Int) {
        val am = context.getSystemService(AudioManager::class.java) ?: return
        when (mode) {
            AudioManager.RINGER_MODE_SILENT -> {
                // Android 15+ blocks direct silent; Shizuku path, silent failure.
                if (android.os.Build.VERSION.SDK_INT >= 35) {
                    if (ShizukuHelper.isReady()) ShizukuHelper.setSilent(context)
                    else try { am.ringerMode = mode } catch (e: Exception) { /* silent */ }
                } else {
                    try { am.ringerMode = mode } catch (e: Exception) { /* silent */ }
                }
            }
            AudioManager.RINGER_MODE_NORMAL -> {
                try { am.ringerMode = mode } catch (e: Exception) { /* silent */ }
                val max = am.getStreamMaxVolume(AudioManager.STREAM_RING)
                if (am.getStreamVolume(AudioManager.STREAM_RING) == 0 && max > 0) {
                    am.setStreamVolume(AudioManager.STREAM_RING, max / 2, 0)
                }
            }
            else -> try { am.ringerMode = mode } catch (e: Exception) { /* silent */ }
        }
    }

    fun cycleMode(context: Context) {
        val next = when (ringerMode(context)) {
            AudioManager.RINGER_MODE_NORMAL -> AudioManager.RINGER_MODE_VIBRATE
            AudioManager.RINGER_MODE_VIBRATE -> AudioManager.RINGER_MODE_SILENT
            else -> AudioManager.RINGER_MODE_NORMAL
        }
        setRingerMode(context, next)
    }

    fun card(context: Context): CardData {
        val pct = percent(context)
        val mode = ringerMode(context)
        return CardData(
            type = CardType.VOLUME,
            title = "Volume",
            subtitle = "$pct% volume",
            percent = pct,
            progress = pct / 100f,
            extra = mapOf("ringer" to mode.toString())
        )
    }

    fun show(context: Context) {
        IslandState.upsertCard(card(context))
        IslandState.setSheet(CardType.VOLUME)
        IslandState.bringToTop(CardType.VOLUME)
        IslandState.setExpanded(true)
    }
}

/** Brightness card (spec §2.13). */
object BrightnessSource {
    fun percent(context: Context): Int = try {
        (Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS) * 100 / 255)
            .coerceIn(0, 100)
    } catch (e: Exception) { 60 }

    fun adaptive(context: Context): Boolean = try {
        Settings.System.getInt(
            context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE
        ) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
    } catch (e: Exception) { false }

    fun setPercent(context: Context, percent: Int) {
        val fraction = percent.coerceIn(0, 100) / 100f
        if (adaptive(context) && ShizukuHelper.isReady()) {
            ShizukuHelper.overrideBrightness(context, fraction)
            return
        }
        if (Settings.System.canWrite(context)) {
            try {
                Settings.System.putInt(
                    context.contentResolver, Settings.System.SCREEN_BRIGHTNESS,
                    (fraction * 255).toInt().coerceIn(1, 255)
                )
            } catch (e: Exception) { /* silent */ }
        }
    }

    fun setAdaptive(context: Context, on: Boolean) {
        if (Settings.System.canWrite(context)) {
            try {
                Settings.System.putInt(
                    context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE,
                    if (on) Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
                    else Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                )
            } catch (e: Exception) { /* silent */ }
        }
    }

    fun card(context: Context): CardData {
        val pct = percent(context)
        val ad = adaptive(context)
        return CardData(
            type = CardType.BRIGHTNESS,
            title = "Brightness",
            subtitle = "$pct% · ${if (ad) "Adaptive brightness" else "Manual brightness"}",
            percent = pct,
            progress = pct / 100f,
            isOn = ad
        )
    }

    fun show(context: Context) {
        IslandState.upsertCard(card(context))
        IslandState.setSheet(CardType.BRIGHTNESS)
        IslandState.bringToTop(CardType.BRIGHTNESS)
        IslandState.setExpanded(true)
    }
}
