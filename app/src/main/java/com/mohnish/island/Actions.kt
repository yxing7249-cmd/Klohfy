package com.mohnish.island

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.widget.Toast

/** Shortcut actions (spec §4.5) + haptics (animations §8.6). */
object Actions {
    // Descriptions kept in data, no longer rendered (UI simplify).
    val SHORTCUTS = listOf(
        "screenshot" to ("Screenshot" to "Take a screenshot of the current screen"),
        "widget" to ("Widget" to "Show a selected Android widget"),
        "launch_app" to ("Open an app" to "Open a chosen application"),
        "assistant" to ("Assistant" to "Open your device's default assistant"),
        "toggle_flashlight" to ("Torch on–off" to "Turn the flashlight on or off"),
        "cycle_volume_modes" to ("Sound mode" to "Cycle through Sound, Vibrate and Silent"),
        "volume_card" to ("Volume" to "Show volume and sound profile controls"),
        "brightness_card" to ("Brightness" to "Adjust screen brightness and adaptive brightness")
    )

    fun label(id: String): String =
        SHORTCUTS.firstOrNull { it.first == id }?.second?.first ?: "Screenshot"

    fun run(context: Context, actionId: String) {
        val app = context.applicationContext
        DiagLog.log(DiagLog.STATE, "tapAction run $actionId")
        when (actionId) {
            "screenshot" -> {
                val taken = ExpressiveIslandAccessibilityService.takeScreenshot()
                if (!taken) Toast.makeText(app, "Enable Accessibility for screenshot", Toast.LENGTH_SHORT).show()
            }
            "widget" -> {
                if (Prefs.selectedWidgetId == 0) {
                    val intent = Intent(app, WidgetConfigActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    app.startActivity(intent)
                } else {
                    IslandState.upsertCard(
                        CardData(type = CardType.WIDGET, title = "Widget")
                    )
                    IslandState.setSheet(CardType.WIDGET)
                    IslandState.bringToTop(CardType.WIDGET)
                    IslandState.setExpanded(true)
                }
            }
            "launch_app" -> {
                val pkg = Prefs.launchAppPackage
                val intent = if (pkg.isNotBlank())
                    app.packageManager.getLaunchIntentForPackage(pkg) else null
                if (intent != null) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    app.startActivity(intent)
                } else {
                    Toast.makeText(app, "No app chosen", Toast.LENGTH_SHORT).show()
                }
            }
            "assistant" -> {
                // v4.2.22: ACTION_VOICE_COMMAND alone is dead on
                // many phones (no handler / OEM assistant). Try
                // every standard route, verify a handler exists,
                // and say so honestly if none does.
                val routes = listOf(
                    Intent(Intent.ACTION_ASSIST),
                    Intent(Intent.ACTION_VOICE_COMMAND),
                    Intent("android.intent.action.VOICE_ASSIST"),
                    Intent(SearchManager.INTENT_ACTION_GLOBAL_SEARCH)
                )
                var opened = false
                for (route in routes) {
                    route.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    val handler = try {
                        app.packageManager.resolveActivity(route, 0)
                    } catch (e: Exception) { null }
                    if (handler == null) continue
                    try {
                        app.startActivity(route)
                        opened = true
                        DiagLog.log(
                            DiagLog.STATE,
                            "tapAction assistant ok via ${route.action}"
                        )
                        break
                    } catch (e: Exception) {
                        DiagLog.log(
                            DiagLog.STATE,
                            "tapAction assistant fail ${route.action} " +
                                e.javaClass.simpleName
                        )
                    }
                }
                if (!opened) {
                    DiagLog.log(DiagLog.STATE, "tapAction assistant no-handler")
                    Toast.makeText(
                        app, "No assistant app found", Toast.LENGTH_SHORT
                    ).show()
                }
            }
            "toggle_flashlight" -> FlashlightSource.toggle(app)
            "cycle_volume_modes" -> VolumeSource.cycleMode(app)
            "volume_card" -> VolumeSource.show(app)
            "brightness_card" -> BrightnessSource.show(app)
        }
        haptic(app)
    }

    fun haptic(context: Context) {
        if (!Prefs.hapticEnabled) return
        try {
            val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= 31) {
                context.getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Vibrator::class.java)
            }
            val taps = when (Prefs.hapticPattern) {
                "two" -> 2
                "three" -> 3
                else -> 1
            }
            // [0,25] @200, repeated with 35ms gaps (spec)
            val timings = mutableListOf(0L)
            val amplitudes = mutableListOf(0)
            repeat(taps) { i ->
                timings.add(25L); amplitudes.add(200)
                if (i < taps - 1) { timings.add(35L); amplitudes.add(0) }
            }
            vibrator?.vibrate(
                VibrationEffect.createWaveform(
                    timings.toLongArray(), amplitudes.toIntArray(), -1
                )
            )
        } catch (e: Exception) { /* ignore */ }
    }
}
