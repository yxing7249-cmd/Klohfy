package com.mohnish.island

import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // QA v4.2.7: prefs/permission/master anchors guarded too
        // (Prefs is lateinit; a failed init must not crash launch).
        LaunchGuard.run("activity-create-prefs") { Prefs.init(this) }
        if (Build.VERSION.SDK_INT >= 33) {
            LaunchGuard.run("activity-create-perm-notif") {
                requestPermissions(
                    arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 100
                )
            }
        }
        if (Build.VERSION.SDK_INT >= 31) {
            LaunchGuard.run("activity-create-perm-bt") {
                requestPermissions(
                    arrayOf(android.Manifest.permission.BLUETOOTH_CONNECT), 101
                )
            }
        }
        if (masterEnabledSafe()) {
            // Belt-and-braces for force-stop-then-reopen: torch
            // callback registers on this manual launch.
            // v4.2.7: anchors isolated so the UI always opens.
            LaunchGuard.run("activity-create-flashlight") {
                FlashlightSource.start(this, from = "activity-create")
            }
            LaunchGuard.run("activity-create-service") {
                IslandService.start(this)
            }
            LaunchGuard.run("activity-create-overlay") {
                OverlayController.attach(this)
            }
        }
        val showIntro = savedInstanceState == null
        SettingsThemeState.sync()
        setContent {
            MohnishIslandTheme {
                Box(Modifier.fillMaxSize()) {
                    Surface(
                        Modifier.fillMaxSize(),
                        color = LocalSettingsPalette.current.bg
                    ) {
                        SettingsRoot()
                    }
                    if (showIntro) SplashIntro()
                }
            }
        }
    }

    private fun masterEnabledSafe(): Boolean = try {
        Prefs.masterEnabled
    } catch (t: Throwable) {
        LaunchGuard.run("activity-masterRead") { throw t }
        false
    }

    override fun onResume() {
        super.onResume()
        if (masterEnabledSafe()) {
            LaunchGuard.run("activity-resume-flashlight") {
                FlashlightSource.start(this, from = "activity-resume")
            }
            LaunchGuard.run("activity-resume-service") {
                IslandService.start(this)
            }
            LaunchGuard.run("activity-resume-overlay") {
                OverlayController.attach(this)
            }
            LaunchGuard.run("activity-resume-headsup") {
                HeadsUpBlock.reapply(this, "app-open")
            }
        }
    }
}


/** v4.2.9 minimalist splash intro: island pill springs in on
 *  deep ink, fades out fast (~680ms total). Overlay only —
 *  never delays or blocks launch work underneath. */
@Composable
private fun SplashIntro() {
    var gone by remember { mutableStateOf(false) }
    val scale = remember { Animatable(0.72f) }
    val fade = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        scale.animateTo(1f, tween(380, easing = FastOutSlowInEasing))
        delay(120)
        fade.animateTo(0f, tween(180))
        gone = true
    }
    if (gone) return
    val palette = LocalSettingsPalette.current
    Box(
        Modifier.fillMaxSize().alpha(fade.value)
            .background(palette.splashBg)
            .clickable(
                interactionSource = remember {
                    androidx.compose.foundation.interaction
                        .MutableInteractionSource()
                }, indication = null
            ) { },
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Row(
                Modifier.scale(scale.value)
                    .width(148.dp).height(52.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color(0xFF161D29)),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Box(
                    Modifier.size(14.dp).clip(CircleShape)
                        .background(Color(0xFF30E15D))
                )
                Spacer(Modifier.width(18.dp))
                listOf(18, 30, 13).forEach { h ->
                    Box(
                        Modifier.width(6.dp).height(h.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color.White)
                    )
                    Spacer(Modifier.width(7.dp))
                }
            }
            Spacer(Modifier.height(26.dp))
            Text(
                "Mohnish Island",
                color = palette.text, fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}
