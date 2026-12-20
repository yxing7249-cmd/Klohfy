package com.mohnish.island

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.activity.compose.BackHandler
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import androidx.compose.foundation.border
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Settings tokens read the live palette (v4.2.11): every screen
// follows System/Light/Dark + Pure black from MohnishIslandTheme.
// The island overlay never reads these and stays black.
val SettingsBlue: Color
    @Composable get() = LocalSettingsPalette.current.accent
val SettingsAccentText: Color
    @Composable get() = LocalSettingsPalette.current.accentText
val SettingsBg: Color
    @Composable get() = LocalSettingsPalette.current.bg
val SettingsMuted: Color
    @Composable get() = LocalSettingsPalette.current.muted
val SettingsText: Color
    @Composable get() = LocalSettingsPalette.current.text
val SettingsChevron: Color
    @Composable get() = LocalSettingsPalette.current.chevron
val SettingsChipBg: Color
    @Composable get() = LocalSettingsPalette.current.chip
val SettingsCardBg: Color
    @Composable get() = LocalSettingsPalette.current.card
val SettingsGreen: Color
    @Composable get() = LocalSettingsPalette.current.green
val SettingsAmber: Color
    @Composable get() = LocalSettingsPalette.current.amber
val SettingsSection: Color
    @Composable get() = LocalSettingsPalette.current.section
val SettingsTrack: Color
    @Composable get() = LocalSettingsPalette.current.track
val SettingsSegmentedSelected: Color
    @Composable get() = LocalSettingsPalette.current.segmentedSelected
val SettingsSwitchOff: Color
    @Composable get() = LocalSettingsPalette.current.switchOff
val SettingsDisc: Color
    @Composable get() = LocalSettingsPalette.current.disc
val SettingsDiscGlyph: Color
    @Composable get() = LocalSettingsPalette.current.discGlyph
val SettingsGlyphNeutral: Color
    @Composable get() = LocalSettingsPalette.current.glyphNeutral
val SettingsGlyphSports: Color
    @Composable get() = LocalSettingsPalette.current.glyphSports
val SettingsGlyphGravl: Color
    @Composable get() = LocalSettingsPalette.current.glyphGravl


// ---- Liquid glass (v4.2.20, owner reference video) ----
// Layered translucency + hairline highlight instead of real blur:
// same look, 60fps on his phone. Island overlay untouched.
@Composable
fun Modifier.glassSurface(radius: Int = 22): Modifier {
    val dark = LocalSettingsPalette.current.dark
    val top = if (dark) Color.White.copy(alpha = 0.10f)
        else Color.White.copy(alpha = 0.55f)
    return this
        .background(
            Brush.verticalGradient(
                listOf(top, SettingsCardBg, SettingsCardBg)
            )
        )
        .drawBehind {
            // Top specular line (reference card rim).
            val inset = size.height * 0.7f
            drawLine(
                brush = Brush.horizontalGradient(
                    listOf(
                        Color.Transparent,
                        Color.White.copy(alpha = if (dark) 0.35f else 0.7f),
                        Color.Transparent
                    )
                ),
                start = Offset(inset * 0.4f, 0.65f),
                end = Offset(size.width - inset * 0.4f, 0.65f),
                strokeWidth = 1.3f
            )
        }
        .border(
            0.9.dp,
            Brush.verticalGradient(
                listOf(
                    Color.White.copy(alpha = if (dark) 0.22f else 0.85f),
                    Color.White.copy(alpha = if (dark) 0.05f else 0.25f)
                )
            ),
            RoundedCornerShape(radius.dp)
        )
}

@Composable
fun Modifier.glassPill(): Modifier {
    val dark = LocalSettingsPalette.current.dark
    return this
        .background(
            Brush.verticalGradient(
                listOf(
                    Color.White.copy(alpha = if (dark) 0.14f else 0.65f),
                    SettingsChipBg
                )
            )
        )
        .border(
            1.dp,
            Brush.verticalGradient(
                listOf(
                    Color.White.copy(alpha = if (dark) 0.28f else 0.9f),
                    Color.White.copy(alpha = if (dark) 0.06f else 0.3f)
                )
            ),
            RoundedCornerShape(50)
        )
}

const val TELEGRAM_URL = "https://t.me/mohnishisland"
const val TELEGRAM_CHAT_URL = "https://t.me/mohnishislandchat"
const val WHATSAPP_URL =
    "https://chat.whatsapp.com/KnlAAfdBP76Aja5SGqq4MW"
const val GITHUB_RELEASES_URL =
    "https://github.com/mohnish-ydv/mohnish-island/releases/latest"

enum class Page {
    SETUP, HOME, APPEARANCE, ADVANCED, HELP, SUPPORTED, SHORTCUTS,
    ACTION_SINGLE, ACTION_LONG, APP_PICKER, NOTIFICATIONS, NOTIF_APPS,
    CAPSULE, CALIBRATION, PROFILE_PORTRAIT, PROFILE_LANDSCAPE,
    PROFILE_UNFOLDED_PORTRAIT, PROFILE_UNFOLDED_LANDSCAPE, BLUETOOTH,
    PROGRESS_APPS, ACCESSIBILITY_WHY, COMMUNITIES
}


// ---- Floating liquid-glass bottom nav (v4.2.20) ----
private fun tabFor(page: Page): Int = when (page) {
    Page.HOME, Page.SETUP, Page.ACCESSIBILITY_WHY,
    Page.NOTIFICATIONS, Page.NOTIF_APPS -> 0
    Page.APPEARANCE, Page.CALIBRATION, Page.PROFILE_PORTRAIT,
    Page.PROFILE_LANDSCAPE, Page.PROFILE_UNFOLDED_PORTRAIT,
    Page.PROFILE_UNFOLDED_LANDSCAPE, Page.SHORTCUTS,
    Page.ACTION_SINGLE, Page.ACTION_LONG, Page.APP_PICKER -> 1
    Page.SUPPORTED, Page.PROGRESS_APPS, Page.CAPSULE,
    Page.BLUETOOTH -> 2
    Page.ADVANCED, Page.HELP, Page.COMMUNITIES -> 3
}

@Composable
private fun GlassBottomNav(page: Page, backdrop: Backdrop, onTab: (Page) -> Unit) {
    val tabs = listOf(
        Triple(Glyph.HOME, Page.HOME, "Home"),
        Triple(Glyph.TUNE, Page.APPEARANCE, "Customize"),
        Triple(Glyph.APPS, Page.SUPPORTED, "Features"),
        Triple(Glyph.SETTINGS, Page.ADVANCED, "Settings")
    )
    val selected = tabFor(page)
    val dark = LocalSettingsPalette.current.dark
    Box(
        Modifier.fillMaxSize().padding(
            start = 26.dp, end = 26.dp, bottom = 14.dp
        ),
        contentAlignment = Alignment.BottomCenter
    ) {
        LiquidGlassBottomTabs(
            selectedTabIndex = { selected },
            onTabSelected = { onTab(tabs[it].second) },
            backdrop = backdrop,
            tabsCount = tabs.size,
            dark = dark,
            accent = SettingsBlue,
            modifier = Modifier.fillMaxWidth()
        ) {
            tabs.forEachIndexed { i, (glyph, target, label) ->
                val active = i == selected
                val tint by animateColorAsState(
                    targetValue = if (active) {
                        if (dark) Color.White else SettingsText
                    } else {
                        if (dark) Color.White.copy(alpha = 0.46f)
                        else SettingsMuted.copy(alpha = 0.70f)
                    },
                    animationSpec = tween(220),
                    label = "navTint"
                )
                val iconScale by animateFloatAsState(
                    targetValue = if (active) 1.10f else 0.96f,
                    animationSpec = spring(dampingRatio = 0.56f, stiffness = 460f),
                    label = "navIconScale"
                )
                LiquidGlassTab(label = label, onClick = { onTab(target) }) {
                    Box(
                        Modifier.graphicsLayer {
                            scaleX = iconScale
                            scaleY = iconScale
                        }
                    ) {
                        GlyphIcon(glyph, tint, 27.dp)
                    }
                }
            }
        }
    }
}

@Composable
fun SettingsRoot() {
    val context = LocalContext.current
    // Page-by-page back stack (v4.2.22): system back pops one
    // page, exits only at root. Previously no BackHandler, so
    // back closed the whole app from any page.
    val pageStack = remember {
        androidx.compose.runtime.mutableStateListOf(
            if (Prefs.setupComplete) Page.HOME else Page.SETUP
        )
    }
    val page = pageStack.last()
    fun navigate(target: Page) {
        if (pageStack.last() != target) pageStack.add(target)
    }
    fun goBack() {
        if (pageStack.size > 1) pageStack.removeAt(pageStack.lastIndex)
    }
    fun resetTo(target: Page) {
        pageStack.clear(); pageStack.add(target)
    }
    BackHandler(enabled = pageStack.size > 1) { goBack() }
    var whyFromHelp by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                // Demo previews never outlive the app (v4.2.21).
                Previews.clearAll()
            }
            if (event == Lifecycle.Event.ON_RESUME) {
                refresh++
                if (Prefs.masterEnabled) {
                    IslandService.start(context)
                    OverlayController.attach(context)
                }
                // Warn if permissions revoked
                if (Prefs.setupComplete &&
                    !ExpressiveIslandAccessibilityService.isEnabled(context) &&
                    !Settings.canDrawOverlays(context)
                ) {
                    Toast.makeText(
                        context,
                        "Mohnish Island needs Accessibility or Show over apps.",
                        Toast.LENGTH_LONG
                    ).show()
                }
                // NOTE (v4.2.1 UI simplify, auditor flag 3): permission
                // requests are deliberately NOT deferred — MainActivity
                // and this resume path keep requesting exactly as before
                // so cold-start detection cannot regress.
                if (Build.VERSION.SDK_INT >= 31 &&
                    context.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    (context as? android.app.Activity)?.requestPermissions(
                        arrayOf(android.Manifest.permission.BLUETOOTH_CONNECT), 101
                    )
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.material3.LocalTextStyle provides
            TextStyle(fontFamily = IslandFont, color = SettingsText)
    ) {
    val dark = LocalSettingsPalette.current.dark
    // Real liquid glass (v4.2.21): background layer feeds toggles,
    // background+content feeds the nav bar lens.
    val bgBackdrop = rememberLayerBackdrop()
    val contentBackdrop = rememberLayerBackdrop()
    Box(Modifier.fillMaxSize()) {
    Box(
        Modifier.fillMaxSize().layerBackdrop(bgBackdrop).background(
            Brush.verticalGradient(
                if (dark) listOf(
                    Color(0xFF030407), SettingsBg, Color(0xFF000000)
                ) else listOf(
                    Color(0xFFF4F7FC), SettingsBg, Color(0xFFE2E9F4)
                )
            )
        )
    ) {
        val glowGreen = SettingsGreen
        val glowBlue = SettingsBlue
        // Ambient colour glow behind the glass (video: teal top).
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(
                        glowGreen.copy(alpha = if (dark) 0.145f else 0.10f),
                        Color.Transparent
                    ),
                    center = Offset(size.width * 0.5f, -size.height * 0.08f),
                    radius = size.width * 0.95f
                ),
                radius = size.width * 0.95f,
                center = Offset(size.width * 0.5f, -size.height * 0.08f)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(
                        glowBlue.copy(alpha = if (dark) 0.065f else 0.07f),
                        Color.Transparent
                    ),
                    center = Offset(size.width * 0.95f, size.height * 0.55f),
                    radius = size.width * 0.8f
                ),
                radius = size.width * 0.8f,
                center = Offset(size.width * 0.95f, size.height * 0.55f)
            )
        }
    }
    androidx.compose.runtime.CompositionLocalProvider(
        LocalGlassBackdrop provides bgBackdrop
    ) {
        val showNav = page != Page.SETUP &&
            page != Page.ACCESSIBILITY_WHY
        AnimatedContent(
            targetState = page,
            transitionSpec = {
                val dir = if (tabFor(targetState) >= tabFor(initialState)) 1 else -1
                (fadeIn(tween(170, easing = FastOutSlowInEasing)) +
                    scaleIn(
                        tween(240, easing = FastOutSlowInEasing),
                        initialScale = 0.975f
                    ) +
                    slideInHorizontally(
                        tween(240, easing = FastOutSlowInEasing)
                    ) { dir * it / 8 }) togetherWith
                    (fadeOut(tween(130, easing = FastOutSlowInEasing)) +
                        slideOutHorizontally(
                            tween(190, easing = FastOutSlowInEasing)
                        ) { -dir * it / 10 })
            },
            label = "pageSwitch",
            modifier = Modifier.fillMaxSize()
                .layerBackdrop(contentBackdrop)
                .padding(bottom = if (showNav) 92.dp else 0.dp)
        ) { currentPage ->
        when (currentPage) {
            Page.SETUP -> SetupPage(
                refresh,
                onDone = {
                    Prefs.setupComplete = true
                    HeadsUpBlock.reconcile(context, "setup-continue")
                    resetTo(Page.HOME)
                },
                onBack = if (Prefs.setupComplete) ({ goBack() }) else null,
                onWhyAccessibility = { whyFromHelp = false; navigate(Page.ACCESSIBILITY_WHY) }
            )
            Page.ACCESSIBILITY_WHY -> AccessibilityWhyPage {
                goBack()
            }
            Page.HOME -> HomePage(refresh) { navigate(it) }
            Page.APPEARANCE -> AppearancePage(
                refresh, onBack = { goBack() }
            ) { navigate(it) }
            Page.ADVANCED -> AdvancedPage(
                refresh, onBack = { goBack() },
                onHelp = { navigate(Page.HELP) },
                onCommunities = { navigate(Page.COMMUNITIES) }
            )
            Page.COMMUNITIES -> CommunitiesPage(onBack = { goBack() })
            Page.HELP -> HelpPage(
                onBack = { goBack() },
                onWhyAccessibility = { whyFromHelp = true; navigate(Page.ACCESSIBILITY_WHY) }
            )
            Page.SUPPORTED -> SupportedAppsPage(refresh, onBack = { goBack() }) { navigate(Page.PROGRESS_APPS) }
            Page.SHORTCUTS -> ShortcutsPage(refresh, onBack = { goBack() }) { navigate(it) }
            Page.ACTION_SINGLE -> ActionPickerPage(single = true, onBack = { goBack() }) {
                navigate(Page.APP_PICKER)
            }
            Page.ACTION_LONG -> ActionPickerPage(single = false, onBack = { goBack() }) {
                navigate(Page.APP_PICKER)
            }
            Page.APP_PICKER -> AppPickerPage(
                title = "Choose app",
                selected = setOf(Prefs.launchAppPackage),
                singleSelect = true,
                onBack = { goBack() }
            ) { pkg, _ ->
                Prefs.launchAppPackage = pkg
                goBack()
            }
            Page.NOTIFICATIONS -> NotificationsPage(refresh, onBack = { goBack() }) {
                navigate(Page.NOTIF_APPS)
            }
            Page.NOTIF_APPS -> AppPickerPage(
                title = "Choose apps",
                selected = Prefs.notificationApps,
                allSelected = !Prefs.notificationAppsConfigured,
                singleSelect = false,
                onBack = { goBack() },
                onToggleAll = { allPkgs, enable ->
                    Prefs.notificationApps = NotificationGate.setAll(
                        Prefs.notificationAppsConfigured,
                        Prefs.notificationApps, allPkgs, enable
                    )
                    refresh++
                }
            ) { pkg, allPkgs ->
                // First toggle from unconfigured materialises all-but-one.
                Prefs.notificationApps = NotificationGate.materialiseToggle(
                    Prefs.notificationAppsConfigured,
                    Prefs.notificationApps, allPkgs, pkg
                )
                refresh++
            }
            Page.CAPSULE -> CapsulePage(refresh, onBack = { goBack() }) {
                navigate(Page.BLUETOOTH)
            }
            Page.CALIBRATION -> CalibrationPage(onBack = { goBack() }) { navigate(it) }
            Page.PROFILE_PORTRAIT -> ProfileCalibrationPage("portrait", "Portrait") {
                goBack()
            }
            Page.PROFILE_LANDSCAPE -> ProfileCalibrationPage("landscape", "Landscape") {
                goBack()
            }
            Page.PROFILE_UNFOLDED_PORTRAIT ->
                ProfileCalibrationPage("unfolded_portrait", "Unfolded Portrait") {
                    navigate(Page.CALIBRATION)
                }
            Page.PROFILE_UNFOLDED_LANDSCAPE ->
                ProfileCalibrationPage("unfolded_landscape", "Unfolded Landscape") {
                    navigate(Page.CALIBRATION)
                }
            Page.BLUETOOTH -> BluetoothPage(refresh) { goBack() }
            Page.PROGRESS_APPS -> ProgressAppsPage(refresh) { goBack() }
        }
        }
        if (showNav) {
            GlassBottomNav(
                page,
                rememberCombinedBackdrop(bgBackdrop, contentBackdrop)
            ) { resetTo(it) }
        }
        TelegramJoinPopup()
    }
    }
    }
}

/**
 * Telegram join popup (v4.2.22, owner spec): on launch, first
 * 5s cannot be dismissed, then Later appears. "Do not show
 * this again" checked + dismissed = never again; unchecked =
 * shows next launch.
 */
@Composable
private fun TelegramJoinPopup() {
    val context = LocalContext.current
    var show by remember { mutableStateOf(!Prefs.telegramPopupShown) }
    if (!show) return
    var canDismiss by remember { mutableStateOf(false) }
    var dontShow by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(5000)
        canDismiss = true
    }
    fun dismiss() {
        if (dontShow) Prefs.telegramPopupShown = true
        show = false
    }
    BackHandler(enabled = true) { if (canDismiss) dismiss() }
    Box(
        Modifier.fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { if (canDismiss) dismiss() },
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier.padding(horizontal = 28.dp).fillMaxWidth()
                .shadow(28.dp, RoundedCornerShape(28.dp))
                .clip(RoundedCornerShape(28.dp))
                .background(
                    if (LocalSettingsPalette.current.dark) {
                        Color(0xFF171C26)
                    } else Color.White
                )
                .border(
                    1.dp,
                    if (LocalSettingsPalette.current.dark) {
                        Color.White.copy(alpha = 0.16f)
                    } else Color.Black.copy(alpha = 0.08f),
                    RoundedCornerShape(28.dp)
                )
                .clickable(
                    interactionSource = remember {
                        MutableInteractionSource()
                    },
                    indication = null
                ) {}
                .padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                Modifier.size(56.dp).clip(CircleShape)
                    .background(Color(0xFF229ED9)),
                contentAlignment = Alignment.Center
            ) {
                GlyphIcon(Glyph.SEND, Color.White, 26.dp)
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "Join Telegram", fontSize = 20.sp,
                fontWeight = FontWeight.Bold, color = SettingsText
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "Updates + bug reports",
                color = SettingsMuted, fontSize = 14.sp
            )
            Spacer(Modifier.height(18.dp))
            Box(
                Modifier.fillMaxWidth().height(50.dp)
                    .clip(RoundedCornerShape(25.dp))
                    .background(SettingsBlue)
                    .clickable(
                        interactionSource = remember {
                            MutableInteractionSource()
                        },
                        indication = null
                    ) {
                        try {
                            context.startActivity(
                                Intent(
                                    Intent.ACTION_VIEW,
                                    Uri.parse(TELEGRAM_URL)
                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        } catch (e: Exception) { /* no browser */ }
                        if (canDismiss) dismiss() else {
                            if (dontShow) {
                                Prefs.telegramPopupShown = true
                            }
                            show = false
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "Join", color = Color.White, fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Spacer(Modifier.height(14.dp))
            Row(
                Modifier.fillMaxWidth().clickable(
                    interactionSource = remember {
                        MutableInteractionSource()
                    },
                    indication = null
                ) { if (canDismiss) dontShow = !dontShow }
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(22.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(
                            if (dontShow) SettingsBlue
                            else SettingsDisc
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (dontShow) {
                        GlyphIcon(Glyph.CHECK, Color.White, 14.dp)
                    }
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    "Do not show this again",
                    color = SettingsText, fontSize = 14.sp
                )
            }
            if (canDismiss) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "Later", color = SettingsMuted, fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.clickable(
                        interactionSource = remember {
                            MutableInteractionSource()
                        },
                        indication = null
                    ) { dismiss() }.padding(8.dp)
                )
            }
        }
    }
}

// ---------- Shared components (typography/spacing tokens) ----------
@Composable
fun PageHeader(title: String, subtitle: String? = null, onBack: (() -> Unit)? = null) {
    Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 48.dp, bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) {
                Box(
                    Modifier.size(44.dp).clip(CircleShape).background(SettingsDisc)
                        .semantics { role = Role.Button; contentDescription = "Back" }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { onBack() },
                    contentAlignment = Alignment.Center
                ) {
                    GlyphIcon(Glyph.ARROW_BACK, SettingsDiscGlyph, 22.dp)
                }
                Spacer(Modifier.width(12.dp))
            }
            Text(title, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = SettingsText)
        }
        if (subtitle != null) {
            Spacer(Modifier.height(5.dp))
            Text(subtitle, color = SettingsMuted, fontSize = 14.sp, lineHeight = 19.sp)
        }
    }
}

@Composable
fun SectionHeader(text: String) {
    Row(
        Modifier.padding(start = 20.dp, top = 26.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(width = 3.dp, height = 12.dp)
                .clip(RoundedCornerShape(50)).background(SettingsBlue)
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text.uppercase(),
            color = SettingsSection, fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold, letterSpacing = 1.1.sp
        )
    }
}

@Composable
fun SettingsCard(
    modifier: Modifier = Modifier,
    radius: Int = 22,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 20.dp)
            .clip(RoundedCornerShape(radius.dp))
            .glassSurface()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        content = content
    )
}

@Composable
fun SettingsRow(
    title: String,
    subtitle: String? = null,
    subtitleColor: Color? = null,
    trailing: @Composable (() -> Unit)? = null,
    onClick: (() -> Unit)? = null
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp)
            .then(
                if (onClick != null) Modifier
                    .semantics { role = Role.Button }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { onClick() } else Modifier
            )
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                color = SettingsText, maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    subtitle,
                    color = subtitleColor ?: SettingsMuted,
                    fontSize = 13.sp, lineHeight = 16.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(10.dp))
            trailing()
        } else if (onClick != null) {
            GlyphIcon(Glyph.CHEVRON_RIGHT, SettingsChevron, 20.dp)
        }
    }
}

@Composable
fun BlueSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    LiquidGlassToggle(
        checked = checked,
        onCheckedChange = onCheckedChange,
        accent = SettingsBlue,
        dark = LocalSettingsPalette.current.dark
    )
}

/** Glass segmented control, sliding + draggable selection. */
@Composable
fun GlassSegmented(
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit
) {
    val index = options.indexOf(selected).coerceAtLeast(0)
    val currentOptions by
        androidx.compose.runtime.rememberUpdatedState(options)
    val currentSelected by
        androidx.compose.runtime.rememberUpdatedState(selected)
    val currentOnSelect by
        androidx.compose.runtime.rememberUpdatedState(onSelect)
    val animated by animateFloatAsState(
        targetValue = index.toFloat(),
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 460f),
        label = "segmentedSlide"
    )
    BoxWithConstraints(
        Modifier.fillMaxWidth().height(44.dp)
            .clip(RoundedCornerShape(50))
            .glassPill().padding(3.dp)
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    val seg = size.width / currentOptions.size
                    val i = (change.position.x / seg).toInt()
                        .coerceIn(0, currentOptions.lastIndex)
                    if (currentOptions[i] != currentSelected) {
                        currentOnSelect(currentOptions[i])
                    }
                }
            }
    ) {
        val segWidth = maxWidth / options.size
        Box(
            Modifier.offset(x = segWidth * animated)
                .width(segWidth).height(38.dp)
                .clip(RoundedCornerShape(19.dp))
                .background(
                    Brush.verticalGradient(
                        listOf(
                            SettingsBlue.copy(alpha = 0.90f),
                            SettingsBlue.copy(alpha = 0.72f)
                        )
                    )
                )
                .border(
                    1.dp, Color.White.copy(alpha = 0.35f),
                    RoundedCornerShape(19.dp)
                )
        )
        Row(Modifier.fillMaxWidth()) {
            options.forEach { option ->
                Box(
                    Modifier.weight(1f).height(38.dp)
                        .clip(RoundedCornerShape(50))
                        .semantics { role = Role.Button }
                        .clickable(
                            interactionSource =
                                remember { MutableInteractionSource() },
                            indication = null
                        ) { onSelect(option) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        option, fontSize = 12.5.sp,
                        color = if (option == selected) Color.White
                            else SettingsMuted,
                        fontWeight = if (option == selected)
                            FontWeight.Bold else FontWeight.Medium
                    )
                }
            }
        }
    }
}

@Composable
fun RadioDot(selected: Boolean) {
    if (selected) {
        Box(
            Modifier.size(22.dp).clip(CircleShape).background(SettingsBlue),
            contentAlignment = Alignment.Center
        ) { GlyphIcon(Glyph.CHECK, Color.White, 14.dp) }
    } else {
        Box(
            Modifier.size(22.dp).clip(CircleShape)
                .background(SettingsTrack)
        )
    }
}

@Composable
fun SettingsSearchField(value: String, hint: String, onValueChange: (String) -> Unit) {
    Box(
        Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(50))
            .background(SettingsChipBg).padding(horizontal = 18.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        if (value.isEmpty()) Text(hint, color = SettingsMuted, fontSize = 14.5.sp)
        BasicTextField(
            value = value, onValueChange = onValueChange,
            textStyle = TextStyle(fontSize = 14.5.sp, color = SettingsText),
            cursorBrush = SolidColor(SettingsBlue),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
fun PrimaryButton(text: String, height: Int = 56, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().height(height.dp).clip(RoundedCornerShape(50))
            .background(SettingsBlue)
            .semantics { role = Role.Button }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.5.sp)
    }
}

/** Permission status chip: ✓ On / Fix › / Reconnect ›. */
@Composable
fun StatusChip(granted: Boolean, reconnect: Boolean = false) {
    Text(
        when {
            reconnect -> "Reconnect ›"
            granted -> "✓ On"
            else -> "Fix ›"
        },
        color = when {
            reconnect -> SettingsAmber
            granted -> SettingsGreen
            else -> SettingsAccentText
        },
        fontWeight = FontWeight.Bold, fontSize = 13.5.sp
    )
}

@Composable
fun PreviewButton(onClick: () -> Unit) {
    Box(
        Modifier.size(32.dp).clip(CircleShape).background(SettingsDisc)
            .semantics { role = Role.Button; contentDescription = "Preview" }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        GlyphIcon(Glyph.PLAY, SettingsDiscGlyph, 15.dp)
    }
}

// ---------- Permissions (setup) ----------
@Composable
fun SetupPage(
    refresh: Int,
    onDone: () -> Unit,
    onBack: (() -> Unit)?,
    onWhyAccessibility: () -> Unit
) {
    val context = LocalContext.current
    val listenerGranted = remember(refresh) {
        GravlNotificationListenerService.isEnabled(context)
    }
    val listenerBound = remember(refresh) {
        GravlNotificationListenerService.isBound()
    }
    val accessibilityGranted = remember(refresh) {
        ExpressiveIslandAccessibilityService.isEnabled(context)
    }
    val accessibilityBound = remember(refresh) {
        ExpressiveIslandAccessibilityService.isBound()
    }
    val overlayGranted = remember(refresh) { Settings.canDrawOverlays(context) }
    val writeGranted = remember(refresh) { Settings.System.canWrite(context) }
    val shizukuReady = remember(refresh) { ShizukuHelper.isReady() }
    val shizukuRunning = remember(refresh) { ShizukuHelper.isRunning() }
    val firstRun = !Prefs.setupComplete

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 28.dp)) {
        PageHeader(
            if (firstRun) "Set up Mohnish Island" else "Permissions",
            onBack = onBack
        )
        SectionHeader("Needed")
        SettingsCard {
            SettingsRow(
                "Notification access",
                if (listenerGranted && !listenerBound)
                    "Tap, turn off, turn on again"
                else null,
                trailing = {
                    StatusChip(
                        listenerGranted,
                        reconnect = listenerGranted && !listenerBound
                    )
                }
            ) {
                context.startActivity(
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            SettingsRow(
                "Accessibility",
                if (accessibilityGranted && !accessibilityBound)
                    "Tap, turn off, turn on again"
                else null,
                trailing = {
                    StatusChip(
                        accessibilityGranted,
                        reconnect = accessibilityGranted && !accessibilityBound
                    )
                }
            ) {
                context.startActivity(
                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            SettingsRow(
                "Why Accessibility?", null,
                trailing = { GlyphIcon(Glyph.CHEVRON_RIGHT, SettingsChevron, 20.dp) }
            ) { onWhyAccessibility() }
            SettingsRow(
                "Show over apps",
                null,
                trailing = { StatusChip(overlayGranted) }
            ) {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
        SectionHeader("Optional")
        SettingsCard {
            SettingsRow(
                "Change brightness",
                null,
                trailing = { StatusChip(writeGranted) }
            ) {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_WRITE_SETTINGS,
                        Uri.parse("package:${context.packageName}")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            SettingsRow(
                "Shizuku",
                null,
                trailing = {
                    if (shizukuReady || shizukuRunning) {
                        StatusChip(shizukuReady)
                    } else {
                        Text(
                            "Not running", color = SettingsMuted,
                            fontWeight = FontWeight.Bold, fontSize = 13.5.sp
                        )
                    }
                }
            ) {
                if (shizukuRunning && !shizukuReady) ShizukuHelper.requestPermission()
            }
            val notifAllowed = remember(refresh) {
                val nm = context.getSystemService(android.app.NotificationManager::class.java)
                nm?.areNotificationsEnabled() == true
            }
            SettingsRow(
                "Island notification",
                null,
                trailing = { StatusChip(notifAllowed) }
            ) { KeepAliveGuide.openNotifications(context) }
            var callTick by remember { mutableIntStateOf(0) }
            @Suppress("UNUSED_EXPRESSION") callTick
            val companionOn = CallControlHub.companionEnabled(context)
            SettingsRow(
                "Call controls",
                CallControlHub.setupState(context),
                trailing = {
                    BlueSwitch(companionOn) {
                        CallControlHub.setCompanionEnabled(context, it)
                        callTick++
                    }
                }
            ) {
                if (!companionOn) {
                    CallControlHub.setCompanionEnabled(context, true)
                    callTick++
                }
            }
            val answerPerm = remember(refresh, callTick) {
                context.checkSelfPermission(
                    android.Manifest.permission.ANSWER_PHONE_CALLS
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            }
            SettingsRow(
                "Answer SIM calls",
                null,
                trailing = { StatusChip(answerPerm) }
            ) {
                (context as? android.app.Activity)?.requestPermissions(
                    arrayOf(
                        android.Manifest.permission.ANSWER_PHONE_CALLS
                    ), 102
                )
                callTick++
            }
        }
        SectionHeader("Keep island running")
        SettingsCard {
            // Persisted verified state shows at once on reopen;
            // entry readback below re-measures and corrects it
            // either way — never a false Protected (v4.2.19).
            var protectOn by remember {
                mutableStateOf(Prefs.shizukuProtectedVerified)
            }
            var protectText by remember {
                mutableStateOf(
                    when {
                        Prefs.shizukuProtectedVerified ->
                            "Protected · verified"
                        ShizukuHelper.isReady() ->
                            "Tap to protect from Recents kill"
                        else -> "Needs Shizuku running"
                    }
                )
            }
            LaunchedEffect(Unit) {
                if (ShizukuHelper.isReady()) {
                    Thread {
                        val r = ShizukuProtect.measure(context)
                        if (r != null) {
                            protectOn = r.protected
                            protectText = r.summary()
                        }
                    }.start()
                }
            }
            SettingsRow(
                "Protect with Shizuku",
                protectText,
                trailing = { StatusChip(protectOn) }
            ) {
                if (!ShizukuHelper.isRunning()) {
                    protectText = "Start Shizuku first"
                } else if (!ShizukuHelper.isGranted()) {
                    ShizukuHelper.requestPermission()
                    protectText = "Allow Shizuku, then tap again"
                } else {
                    protectText = "Applying…"
                    Thread {
                        val r = ShizukuProtect.apply(context)
                        protectOn = r?.protected == true
                        protectText = r?.summary()
                            ?: "Shizuku did not answer · retry"
                    }.start()
                }
            }
            val batteryUnrestricted = remember(refresh) {
                val pm = context.getSystemService(android.os.PowerManager::class.java)
                pm?.isIgnoringBatteryOptimizations(context.packageName) == true
            }
            SettingsRow(
                "Battery",
                "Set to Unrestricted",
                trailing = { StatusChip(batteryUnrestricted) }
            ) {
                // ColorOS silently ignores the direct request on some
                // builds: chain fallbacks and always give feedback.
                val pkgUri = Uri.parse("package:" + context.packageName)
                val attempts = listOf(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri),
                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri)
                )
                var opened = false
                for (intent in attempts) {
                    try {
                        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        opened = true
                        break
                    } catch (e: Exception) { /* try next */ }
                }
                Toast.makeText(
                    context,
                    if (opened) "Set Battery to Unrestricted"
                    else "Settings → Apps → Mohnish Island → Battery",
                    Toast.LENGTH_LONG
                ).show()
            }
            val exactAllowed = remember(refresh) { IslandService.exactAlarmsAllowed(context) }
            SettingsRow(
                "Restart after swipe",
                null,
                trailing = { StatusChip(exactAllowed) }
            ) { KeepAliveGuide.openExactAlarm(context) }
            var tick by remember { mutableIntStateOf(0) }
            @Suppress("UNUSED_EXPRESSION") tick
            // No API can verify these ColorOS toggles: rows open the
            // right screen and the switch is honest user confirmation,
            // never a fake measured "On". Battery + exact alarm above
            // are the two rows Android can actually verify.
            listOf(
                "auto_launch" to "Auto-launch",
                "background_activity" to "Background activity",
                "quick_freeze" to "Quick freeze",
                "recents_lock" to "Lock in Recents",
                "pause_unused" to "Pause if unused"
            ).forEach { (key, title) ->
                val confirmed = Prefs.keepAliveConfirmed(key)
                SettingsRow(
                    title,
                    when (key) {
                        "pause_unused", "quick_freeze" ->
                            "Turn this off · confirm here"
                        else -> "Confirm here after setting"
                    },
                    trailing = {
                        BlueSwitch(confirmed) {
                            Prefs.setKeepAliveConfirmed(key, it)
                            tick++
                        }
                    }
                ) {
                    when (key) {
                        "auto_launch" ->
                            KeepAliveGuide.openAutoLaunch(context)
                        "background_activity" ->
                            KeepAliveGuide.openBackgroundActivity(context)
                        "quick_freeze" -> {
                            KeepAliveGuide.openQuickFreeze(context)
                            Toast.makeText(
                                context,
                                "Turn off Quick freeze / deep sleep for Mohnish Island",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                        "recents_lock" -> Toast.makeText(
                            context,
                            "Recents → long-press Mohnish Island → Lock",
                            Toast.LENGTH_LONG
                        ).show()
                        "pause_unused" -> {
                            KeepAliveGuide.openPauseUnused(context)
                            Toast.makeText(
                                context,
                                "Turn off Pause app activity if unused",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                        else -> KeepAliveGuide.openAppDetails(context)
                    }
                }
            }
        }
        if (firstRun) {
            Spacer(Modifier.height(22.dp))
            Column(Modifier.padding(horizontal = 20.dp)) {
                PrimaryButton("Done", 56) { onDone() }
                Spacer(Modifier.height(10.dp))
                Box(
                    Modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(50))
                        .semantics { role = Role.Button }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { onDone() },
                    contentAlignment = Alignment.Center
                ) {
                    Text("Later", color = SettingsMuted, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
fun AccessibilityWhyPage(onBack: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 28.dp)) {
        PageHeader("Why Accessibility?", onBack = onBack)
        SettingsCard {
            Text(
                "Mohnish Island uses Accessibility to show the island over " +
                    "other apps and keep supported cards (like Clock timers) in sync.",
                fontSize = 14.5.sp, lineHeight = 21.sp, color = SettingsText,
                modifier = Modifier.padding(vertical = 12.dp)
            )
            Text(
                "Accessibility can expose what is on screen. Mohnish Island " +
                    "uses it only for the features above, all on your phone. " +
                    "Nothing is collected or sent anywhere.",
                fontSize = 14.5.sp, lineHeight = 21.sp, color = SettingsMuted,
                modifier = Modifier.padding(vertical = 8.dp)
            )
            Text(
                "You can say no and still use features that don't need it. " +
                    "Turn it on later in Permissions.",
                fontSize = 14.5.sp, lineHeight = 21.sp, color = SettingsMuted,
                modifier = Modifier.padding(vertical = 12.dp)
            )
        }
    }
}

// ---------- Communities ----------
@Composable
fun CommunitiesPage(onBack: () -> Unit) {
    val context = LocalContext.current
    fun open(url: String) {
        try {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) { /* no browser */ }
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(bottom = 28.dp)
    ) {
        PageHeader("Join communities", onBack = onBack)
        SettingsCard {
            SettingsRow(
                "Telegram channel", "Updates + releases",
                trailing = {
                    GlyphIcon(Glyph.CHEVRON_RIGHT, SettingsChevron, 20.dp)
                }
            ) { open(TELEGRAM_URL) }
            SettingsRow(
                "Discussion group", "Chat + bug reports",
                trailing = {
                    GlyphIcon(Glyph.CHEVRON_RIGHT, SettingsChevron, 20.dp)
                }
            ) { open(TELEGRAM_CHAT_URL) }
            SettingsRow(
                "WhatsApp community", null,
                trailing = {
                    GlyphIcon(Glyph.CHEVRON_RIGHT, SettingsChevron, 20.dp)
                }
            ) { open(WHATSAPP_URL) }
        }
    }
}

// ---------- Help ----------
@Composable
fun HelpPage(onBack: () -> Unit, onWhyAccessibility: () -> Unit) {
    val context = LocalContext.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 28.dp)) {
        PageHeader("Help", onBack = onBack)
        SettingsCard {
            HelpItem(
                "Island not showing?",
                "Open Permissions and fix anything marked Fix."
            )
            SettingsRow(
                "Why Accessibility?", null,
                trailing = { GlyphIcon(Glyph.CHEVRON_RIGHT, SettingsChevron, 20.dp) }
            ) { onWhyAccessibility() }
            HelpItem(
                "Duplicate pop-ups?",
                "Turn on Hide phone banners in Notifications. " +
                    "Sound and shade stay."
            )
            HelpItem(
                "Some notifications don't show",
                "Silent notifications are skipped. In Android Settings, " +
                    "set that app's notifications to Alerting."
            )
            HelpItem(
                "Reorder live activities",
                "Long-press the handle and drag."
            )
            HelpItem(
                "Bluetooth devices",
                "Turning one off only hides its island pill. " +
                    "It still connects normally."
            )
            HelpItem(
                "After Force stop",
                "Open Mohnish Island once — Android blocks everything " +
                    "until you do. Same before first launch."
            )
            HelpItem(
                "Banners stuck off?",
                "Turn off Hide phone banners first. If that fails, run: " +
                    HeadsUpBlock.RESTORE_COMMAND
            )
            HelpItem(
                "Something broken?",
                "Advanced → Share diagnostics, and send the file."
            )
            HelpItem(
                "Auto-update",
                "Add this app in Obtainium for automatic updates."
            )
        }
    }
}

@Composable
private fun HelpItem(title: String, body: String) {
    Column(Modifier.padding(vertical = 12.dp)) {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = SettingsText)
        Spacer(Modifier.height(3.dp))
        Text(body, color = SettingsMuted, fontSize = 13.5.sp, lineHeight = 18.sp)
    }
}

// ---------- Home ----------

/**
 * Home (v4.2.11, reference layout): status banner card on top,
 * big centred 80dp power circle alone in its card (no label
 * text), clean nav rows below. Same layout in light and dark;
 * only palette tokens change. Master side effects and their
 * order are unchanged.
 */
@Composable
fun HomePage(refresh: Int, navigate: (Page) -> Unit) {
    val context = LocalContext.current
    var master by remember(refresh) { mutableStateOf(Prefs.masterEnabled) }
    val onFraction by animateFloatAsState(
        targetValue = if (master) 1f else 0f,
        animationSpec = tween(
            MasterSwitchLogic.COLOR_MS, easing = FastOutSlowIn
        ),
        label = "masterColour"
    )
    val circleColour = Color(MasterSwitchLogic.colorArgb(onFraction))
    val masterInteraction = remember { MutableInteractionSource() }
    val masterPressed by masterInteraction.collectIsPressedAsState()
    val masterScale by animateFloatAsState(
        targetValue = if (masterPressed) {
            MasterSwitchLogic.PRESS_SCALE
        } else 1f,
        animationSpec = spring(
            dampingRatio = MasterSwitchLogic.PRESS_DAMPING,
            stiffness = MasterSwitchLogic.PRESS_STIFFNESS
        ),
        label = "masterPress"
    )
    // Essential permissions at a glance: listener bound,
    // accessibility bound (not just granted), overlay.
    val missing = remember(refresh) {
        listOf(
            GravlNotificationListenerService.isEnabled(context) &&
                GravlNotificationListenerService.isBound(),
            ExpressiveIslandAccessibilityService.isBound(),
            Settings.canDrawOverlays(context)
        ).count { !it }
    }
    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 30.dp)
    ) {
        Row(
            Modifier.fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 48.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "Mohnish Island", fontSize = 28.sp,
                fontWeight = FontWeight.Bold, color = SettingsText,
                modifier = Modifier.weight(1f)
            )
            Box(
                Modifier.size(44.dp).clip(CircleShape)
                    .background(SettingsDisc)
                    .semantics {
                        role = Role.Button
                        contentDescription = "Advanced"
                    }
                    .clickable(
                        interactionSource = remember {
                            MutableInteractionSource()
                        },
                        indication = null
                    ) { navigate(Page.ADVANCED) },
                contentAlignment = Alignment.Center
            ) {
                GlyphIcon(Glyph.SETTINGS, SettingsDiscGlyph, 24.dp)
            }
        }
        Spacer(Modifier.height(18.dp))
        // Status banner card.
        AnimatedContent(
            targetState = master,
            transitionSpec = {
                val dir = MasterSwitchLogic.slideDirection(
                    initialState, targetState
                )
                val spec = tween<IntOffset>(
                    MasterSwitchLogic.BANNER_MS, easing = FastOutSlowIn
                )
                val fadeSpec = tween<Float>(
                    MasterSwitchLogic.BANNER_MS, easing = FastOutSlowIn
                )
                (slideInVertically(spec) { dir * it / 2 } +
                    fadeIn(fadeSpec)) togetherWith
                    (slideOutVertically(spec) { -dir * it / 2 } +
                        fadeOut(fadeSpec))
            },
            label = "masterBanner"
        ) { on ->
            val stateColour = Color(
                if (on) MasterSwitchLogic.GREEN_ARGB
                else MasterSwitchLogic.RED_ARGB
            )
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp)
                    .height(MasterSwitchLogic.BANNER_DP.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .glassSurface()
                    .then(
                        if (missing > 0) Modifier
                            .semantics { role = Role.Button }
                            .clickable(
                                interactionSource = remember {
                                    MutableInteractionSource()
                                },
                                indication = null
                            ) { navigate(Page.SETUP) }
                        else Modifier
                    )
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(8.dp).clip(CircleShape)
                        .background(stateColour)
                )
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        MasterSwitchLogic.bannerTitle(on),
                        color = stateColour, fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 18.sp, maxLines = 1
                    )
                    Text(
                        if (missing > 0) {
                            "$missing permissions missing"
                        } else {
                            MasterSwitchLogic.bannerSubtitle(on)
                        },
                        color = SettingsMuted, fontSize = 13.5.sp,
                        lineHeight = 16.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        // Power card: centred circle only, no text.
        Box(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp)
                .height(MasterSwitchLogic.POWER_CARD_DP.dp)
                .clip(RoundedCornerShape(20.dp))
                .glassSurface(),
            contentAlignment = Alignment.Center
        ) {
            val glowBoxDp = MasterSwitchLogic.CIRCLE_DP +
                2f * MasterSwitchLogic.GLOW_DP
            Box(
                Modifier.size(glowBoxDp.dp),
                contentAlignment = Alignment.Center
            ) {
                Canvas(Modifier.size(glowBoxDp.dp)) {
                    val centre = Offset(size.width / 2, size.height / 2)
                    val radius = size.minDimension / 2
                    drawCircle(
                        brush = Brush.radialGradient(
                            colorStops = arrayOf(
                                0f to circleColour.copy(alpha = 0.35f),
                                (MasterSwitchLogic.CIRCLE_DP / glowBoxDp) to
                                    circleColour.copy(alpha = 0.35f),
                                1f to Color.Transparent
                            ),
                            center = centre,
                            radius = radius
                        ),
                        radius = radius,
                        center = centre
                    )
                }
                Box(
                    Modifier.size(MasterSwitchLogic.CIRCLE_DP.dp)
                        .graphicsLayer {
                            scaleX = masterScale
                            scaleY = masterScale
                        }
                        .clip(CircleShape)
                        .background(circleColour)
                        .semantics {
                            role = Role.Switch
                            contentDescription =
                                MasterSwitchLogic.POWER_DESCRIPTION
                            stateDescription = if (master) "On" else "Off"
                        }
                        .clickable(
                            interactionSource = masterInteraction,
                            indication = null
                        ) {
                            master = !master
                            Prefs.masterEnabled = master
                            IslandState.refreshMaster()
                            if (master) {
                                IslandService.intentionalStop = false
                                // Idempotent anchor: process may have
                                // started with master off (QA minor).
                                UninstallSource.start(context)
                                IslandService.armHeartbeat(context)
                                IslandService.start(context)
                                OverlayController.attach(context)
                                OverlayController.refreshVisibility()
                                HeadsUpBlock.reconcile(
                                    context, "master-on"
                                )
                            } else {
                                // Restore phone banners first.
                                HeadsUpBlock.reconcile(
                                    context, "master-off"
                                )
                                IslandService.stop(context)
                            }
                            Actions.haptic(context)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    GlyphIcon(
                        Glyph.POWER, Color.White,
                        MasterSwitchLogic.GLYPH_DP.dp
                    )
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        // Clean nav rows: disc + title + chevron, live-state
        // subtitle only where it carries news.
        val notifSubtitle = when {
            !Prefs.notificationsEnabled -> "Off"
            !Prefs.notificationAppsConfigured -> "All apps"
            else -> "${Prefs.notificationApps.size} apps"
        }
        HomeNavRow(Glyph.APPS, "Live activities") {
            navigate(Page.SUPPORTED)
        }
        HomeNavRow(Glyph.NOTIFICATIONS, "Notifications", notifSubtitle) {
            navigate(Page.NOTIFICATIONS)
        }
        HomeNavRow(Glyph.BOLT, "Quick alerts") { navigate(Page.CAPSULE) }
        HomeNavRow(Glyph.TUNE, "Tap & press") { navigate(Page.SHORTCUTS) }
        HomeNavRow(Glyph.MOON, "Appearance") { navigate(Page.APPEARANCE) }
        HomeNavRow(
            Glyph.LOCK, "Permissions",
            if (missing > 0) "$missing missing" else null,
            subtitleColor = SettingsAmber
        ) { navigate(Page.SETUP) }
        HomeNavRow(Glyph.SETTINGS, "Advanced") { navigate(Page.ADVANCED) }
    }
}

@Composable
private fun HomeNavRow(
    glyph: Glyph,
    title: String,
    subtitle: String? = null,
    subtitleColor: Color? = null,
    onClick: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp)
            .height(MasterSwitchLogic.NAV_ROW_DP.dp)
            .clip(RoundedCornerShape(20.dp))
            .glassSurface()
            .semantics { role = Role.Button }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onClick() }
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(44.dp).clip(CircleShape)
                .background(SettingsDisc),
            contentAlignment = Alignment.Center
        ) {
            GlyphIcon(glyph, SettingsDiscGlyph, 22.dp)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title, fontSize = 16.5.sp,
                fontWeight = FontWeight.SemiBold, color = SettingsText,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    color = subtitleColor ?: SettingsMuted,
                    fontSize = 13.sp, lineHeight = 16.sp, maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        GlyphIcon(Glyph.CHEVRON_RIGHT, SettingsChevron, 18.dp)
    }
    Spacer(Modifier.height(14.dp))
}

// ---------- Appearance ----------
@Composable
fun AppearancePage(refresh: Int, onBack: () -> Unit, navigate: (Page) -> Unit) {
    var theme by remember(refresh) { mutableStateOf(SettingsThemeState.mode) }
    var pureBlack by remember(refresh) {
        mutableStateOf(SettingsThemeState.pureBlack)
    }
    var lockScreen by remember(refresh) { mutableStateOf(Prefs.showOnLockScreen) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 30.dp)) {
        PageHeader("Appearance", onBack = onBack)
        SettingsCard {
            Column(Modifier.padding(vertical = 12.dp)) {
                Text(
                    "Theme", fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold, color = SettingsText
                )
                Spacer(Modifier.height(10.dp))
                GlassSegmented(
                    listOf("System", "Light", "Dark"), theme
                ) {
                    theme = it
                    SettingsThemeState.updateMode(it)
                }
            }
            SettingsRow(
                "Pure black", null,
                trailing = {
                    BlueSwitch(pureBlack) {
                        pureBlack = it
                        SettingsThemeState.updatePureBlack(it)
                    }
                }
            )
            SettingsRow(
                "Pure black island", null,
                trailing = {
                    var pureIsland by remember(refresh) {
                        mutableStateOf(Prefs.pureBlackIsland)
                    }
                    BlueSwitch(pureIsland) {
                        pureIsland = it; Prefs.pureBlackIsland = it
                    }
                }
            )
            SettingsRow(
                "Show on lock screen", null,
                trailing = {
                    BlueSwitch(lockScreen) { lockScreen = it; Prefs.showOnLockScreen = it }
                }
            )
            SettingsRow("Island position") { navigate(Page.CALIBRATION) }
        }
    }
}

// ---------- Advanced ----------
@Composable
fun AdvancedPage(
    refresh: Int, onBack: () -> Unit, onHelp: () -> Unit,
    onCommunities: () -> Unit = {}
) {
    val context = LocalContext.current
    var swipeStop by remember(refresh) { mutableStateOf(Prefs.swipeToStop) }
    var burnIn by remember(refresh) { mutableStateOf(Prefs.burnInEnabled) }
    var burnLevel by remember(refresh) { mutableStateOf(Prefs.burnInLevel) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 30.dp)) {
        PageHeader("Advanced", onBack = onBack)
        SettingsCard {
            SettingsRow(
                "Swipe away to stop", null,
                trailing = {
                    BlueSwitch(swipeStop) { swipeStop = it; Prefs.swipeToStop = it }
                }
            )
            SettingsRow(
                "Burn-in protection", null,
                trailing = {
                    BlueSwitch(burnIn) { burnIn = it; Prefs.burnInEnabled = it }
                }
            )
            // Stored values unchanged (Subtle/Balanced/Enhanced).
            Column(Modifier.padding(start = 16.dp)) {
            listOf(
                "Subtle" to "Low",
                "Balanced" to "Medium",
                "Enhanced" to "High"
            ).forEach { (level, label) ->
                SettingsRow(
                    label, null,
                    trailing = { RadioDot(burnLevel == level) }
                ) {
                    burnLevel = level
                    Prefs.burnInLevel = level
                }
            }
            }
            SettingsRow("Test island") {
                if (OverlayController.grantedNotBound(context)) {
                    Toast.makeText(
                        context, "Turn Accessibility off, then on",
                        Toast.LENGTH_LONG
                    ).show()
                    try {
                        context.startActivity(
                            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    } catch (e: Exception) { /* ignore */ }
                } else {
                    IslandService.start(context)
                    OverlayController.attach(context)
                    Previews.show(context, "media")
                }
            }
            SettingsRow("Share diagnostics") { DiagLog.share(context) }
            SettingsRow(
                "Check for update", null,
                trailing = { GlyphIcon(Glyph.CHEVRON_RIGHT, SettingsChevron, 20.dp) }
            ) {
                // No INTERNET permission by design: browser check.
                try {
                    context.startActivity(
                        Intent(
                            Intent.ACTION_VIEW,
                            Uri.parse(GITHUB_RELEASES_URL)
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                } catch (e: Exception) { /* no browser */ }
            }
            SettingsRow(
                "Join communities", null,
                trailing = { GlyphIcon(Glyph.CHEVRON_RIGHT, SettingsChevron, 20.dp) }
            ) { onCommunities() }
            SettingsRow("Help") { onHelp() }
        }
    }
}

@Composable
fun DurationChips(selected: Int, onSelect: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(2, 5, 10, 20, 30).forEach { sec ->
            Box(
                Modifier.clip(RoundedCornerShape(50))
                    .background(if (selected == sec) SettingsBlue else SettingsTrack)
                    .semantics { role = Role.Button }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { onSelect(sec) }
                    .padding(horizontal = 15.dp, vertical = 8.dp)
            ) {
                Text(
                    "${sec}s",
                    color = if (selected == sec) Color.White else SettingsText,
                    fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp
                )
            }
        }
    }
}

// ---------- Live activities ----------
@Composable
fun SupportedAppsPage(refresh: Int, onBack: () -> Unit, onProgressApps: () -> Unit = {}) {
    val context = LocalContext.current
    val order = remember(refresh) {
        mutableStateListOf<String>().apply { addAll(Prefs.cardOrder) }
    }
    var tick by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") tick
    val allEnabled = Prefs.INTEGRATIONS.all { Prefs.integrationEnabled(it.first) }

    Column(Modifier.fillMaxSize()) {
        PageHeader("Live activities", onBack = onBack)
        SettingsCard {
            SettingsRow(
                "All live activities", null,
                trailing = {
                    BlueSwitch(allEnabled) { enabled ->
                        Prefs.INTEGRATIONS.forEach {
                            Prefs.setIntegrationEnabled(it.first, enabled)
                        }
                        if (enabled) {
                            // Re-query live sources now instead of
                            // waiting for their next event.
                            GravlNotificationListenerService
                                .instance?.rescanActive()
                            BatterySource.start(context)
                            FlashlightSource.start(
                                context, from = "integration-enable-all"
                            )
                        }
                        tick++
                    }
                }
            )
        }
        if (Prefs.navSeenWhileOff &&
            !Prefs.integrationEnabled("navigation")
        ) {
            SettingsCard {
                SettingsRow("Directions is off", null)
            }
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(0.dp)
        ) {
            itemsIndexed(order, key = { _, key -> key }) { _, key ->
                val name = Prefs.INTEGRATIONS.firstOrNull { it.first == key }?.second ?: key
                var offsetY by remember(key) { mutableFloatStateOf(0f) }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp)
                        .offset(y = offsetY.dp)
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier.size(34.dp)
                            .semantics { contentDescription = "Reorder" }
                            .pointerInput(key) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = { },
                                    onDragEnd = {
                                        offsetY = 0f
                                        Prefs.cardOrder = order.toList()
                                    },
                                    onDragCancel = { offsetY = 0f },
                                    onDrag = { change, drag ->
                                        change.consume()
                                        offsetY += drag.y / density
                                        val rowHeight = 68f
                                        val currentIndex = order.indexOf(key)
                                        val target = (currentIndex + (offsetY / rowHeight).toInt())
                                            .coerceIn(0, order.lastIndex)
                                        if (target != currentIndex) {
                                            order.removeAt(currentIndex)
                                            order.add(target, key)
                                            offsetY -= (target - currentIndex) * rowHeight
                                        }
                                    }
                                )
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        GlyphIcon(Glyph.DRAG, SettingsMuted, 20.dp)
                    }
                    IntegrationIcon(key)
                    Spacer(Modifier.width(11.dp))
                    Text(
                        name, fontWeight = FontWeight.Medium, fontSize = 16.sp,
                        color = SettingsText,
                        modifier = Modifier.weight(1f)
                    )
                    PreviewButton {
                        val rowEnabled = if (key == "message_alerts") {
                            Prefs.messageAlertsEnabled()
                        } else Prefs.integrationEnabled(key)
                        if (!rowEnabled) {
                            Toast.makeText(
                                context, "Turn on $name first",
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            IslandService.start(context)
                            Previews.show(context, key)
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    BlueSwitch(
                        if (key == "message_alerts") {
                            Prefs.messageAlertsEnabled()
                        } else Prefs.integrationEnabled(key)
                    ) { enabled ->
                        Prefs.setIntegrationEnabled(key, enabled)
                        if (enabled) {
                            // Re-query on re-enable: charging/torch
                            // already active must show now, not at
                            // their next broadcast/toggle. Media
                            // self-heals via its 1s poll.
                            when (key) {
                                "charging" -> BatterySource.start(context)
                                "flashlight" -> FlashlightSource.start(
                                    context, from = "integration-enable"
                                )
                                "screen_recording", "clock",
                                "navigation" ->
                                    GravlNotificationListenerService
                                        .instance?.rescanActive()
                            }
                        }
                        tick++
                    }
                }
            }
            item {
                Spacer(Modifier.height(8.dp))
                SettingsCard {
                    SettingsRow("Download progress apps") { onProgressApps() }
                }
                Spacer(Modifier.height(26.dp))
            }
        }
    }
}

@Composable
private fun IntegrationIcon(key: String) {
    val (glyph, bg) = when (key) {
        "media" -> Glyph.MUSIC to SettingsGlyphNeutral
        "gravl" -> Glyph.HOURGLASS to SettingsGlyphGravl
        "message_alerts" -> Glyph.REPLY to Color(0xFF25D366)
        "navigation" -> Glyph.PIN to Color(0xFF3B82F6)
        "flashlight" -> Glyph.TORCH to Color(0xFFD93025)
        "clock" -> Glyph.TIMER to SettingsGlyphNeutral
        "screen_recording" -> Glyph.RECORD to Color(0xFFFF2D40)
        "charging" -> Glyph.BOLT to Color(0xFF12B95E)
        "sports_score" -> Glyph.TROPHY to SettingsGlyphSports
        "voice_recorder" -> Glyph.MIC to Color(0xFFFF3B5C)
        "progress_indication" -> Glyph.DOWNLOAD to Color(0xFF37A8FE)
        "app_uninstalled" -> Glyph.APPS to Color(0xFFFF453A)
        "volume" -> Glyph.VOLUME to Color(0xFF3B82F6)
        else -> Glyph.WIDGETS to SettingsGlyphNeutral
    }
    Box(
        Modifier.size(36.dp).clip(CircleShape).background(SettingsDisc),
        contentAlignment = Alignment.Center
    ) {
        GlyphIcon(glyph, bg, 20.dp)
    }
}

// ---------- Tap & press ----------
@Composable
fun ShortcutsPage(refresh: Int, onBack: () -> Unit, navigate: (Page) -> Unit) {
    val context = LocalContext.current
    var singleEnabled by remember(refresh) { mutableStateOf(Prefs.singleTapEnabled) }
    var longEnabled by remember(refresh) { mutableStateOf(Prefs.longPressEnabled) }
    var haptics by remember(refresh) { mutableStateOf(Prefs.hapticEnabled) }
    var pattern by remember(refresh) { mutableStateOf(Prefs.hapticPattern) }
    val capsuleShowing = IslandState.state.value.capsule != null

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 30.dp)) {
        PageHeader("Tap & press", onBack = onBack)
        SettingsCard {
            SettingsRow(
                "Single tap",
                if (singleEnabled) Actions.label(Prefs.singleTapAction) else "Off",
                trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BlueSwitch(singleEnabled) {
                            singleEnabled = it; Prefs.singleTapEnabled = it
                        }
                    }
                }
            ) {
                if (capsuleShowing) {
                    Toast.makeText(
                        context, "Close the pill first",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    if (!singleEnabled) {
                        singleEnabled = true; Prefs.singleTapEnabled = true
                    }
                    navigate(Page.ACTION_SINGLE)
                }
            }
            SettingsRow(
                "Long press",
                if (longEnabled) Actions.label(Prefs.longPressAction) else "Off",
                trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BlueSwitch(longEnabled) {
                            longEnabled = it; Prefs.longPressEnabled = it
                        }
                    }
                }
            ) {
                if (capsuleShowing) {
                    Toast.makeText(
                        context, "Close the pill first",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    if (!longEnabled) {
                        longEnabled = true; Prefs.longPressEnabled = true
                    }
                    navigate(Page.ACTION_LONG)
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        SettingsCard {
            SettingsRow(
                "Vibrate on tap", null,
                trailing = {
                    BlueSwitch(haptics) { haptics = it; Prefs.hapticEnabled = it }
                }
            )
            SettingsRow(
                "Vibration",
                when (pattern) {
                    "two" -> "Two taps"
                    "three" -> "Three taps"
                    else -> "One tap"
                }
            ) {
                pattern = when (pattern) {
                    "one" -> "two"; "two" -> "three"; else -> "one"
                }
                Prefs.hapticPattern = pattern
                Actions.haptic(context)
            }
        }
    }
}

@Composable
fun ActionPickerPage(single: Boolean, onBack: () -> Unit, onPickApp: () -> Unit) {
    val selected = if (single) Prefs.singleTapAction else Prefs.longPressAction
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 30.dp)) {
        PageHeader(
            if (single) "Single tap" else "Long press",
            onBack = onBack
        )
        SettingsCard {
            Actions.SHORTCUTS.forEach { (id, pair) ->
                SettingsRow(
                    pair.first, null,
                    trailing = { RadioDot(selected == id) }
                ) {
                    if (single) Prefs.singleTapAction = id else Prefs.longPressAction = id
                    if (id == "launch_app") onPickApp() else onBack()
                }
            }
        }
    }
}

// ---------- Notifications ----------
@Composable
fun NotificationsPage(refresh: Int, onBack: () -> Unit, onSelectApps: () -> Unit) {
    val context = LocalContext.current
    var enabled by remember(refresh) { mutableStateOf(Prefs.notificationsEnabled) }
    var hideBanners by remember(refresh) { mutableStateOf(Prefs.blockAndroidBanner) }
    var mode by remember(refresh) { mutableStateOf(Prefs.notificationMode) }
    var autoHide by remember(refresh) { mutableIntStateOf(Prefs.notificationAutoHideSeconds) }
    var otpCopy by remember(refresh) { mutableStateOf(Prefs.otpCopyEnabled) }
    var bannerTick by remember { mutableIntStateOf(0) }
    val listenerGranted = remember(refresh) {
        GravlNotificationListenerService.isEnabled(context)
    }
    val listenerBound = remember(refresh) {
        GravlNotificationListenerService.isBound()
    }
    val bannerStatus = remember(refresh, bannerTick, hideBanners, enabled) {
        HeadsUpBlock.status(context)
    }
    val bannerBlocked = bannerStatus.startsWith("Blocked") ||
        bannerStatus.startsWith("Already blocked")
    val needsGuidance = hideBanners && enabled && !bannerBlocked &&
        !HeadsUpBlock.mechanismAvailable(context)
    // Repair text stays collapsed while healthy; it opens on its
    // own when banner blocking is broken, or when the status
    // line is tapped.
    var repairExpanded by remember(refresh) { mutableStateOf(false) }
    val showRepair = repairExpanded || needsGuidance ||
        (hideBanners && enabled && !bannerBlocked &&
            bannerStatus.contains("Couldn't"))

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 30.dp)) {
        PageHeader("Notifications", onBack = onBack)
        if (!listenerGranted || !listenerBound) {
            SettingsCard {
                SettingsRow(
                    "Notification access needed",
                    if (listenerGranted) "Tap, turn off, turn on again" else null,
                    trailing = {
                        StatusChip(listenerGranted, reconnect = listenerGranted)
                    }
                ) {
                    context.startActivity(
                        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        SettingsCard {
            SettingsRow(
                "Show notifications", null,
                trailing = {
                    BlueSwitch(enabled) {
                        enabled = it
                        Prefs.notificationsEnabled = it
                        HeadsUpBlock.reconcile(
                            context, "notifications-toggle",
                            userInitiated = hideBanners
                        ) { bannerTick++ }
                    }
                }
            )
            SettingsRow(
                "Hide phone banners",
                null,
                trailing = {
                    BlueSwitch(hideBanners) {
                        hideBanners = it
                        Prefs.blockAndroidBanner = it
                        HeadsUpBlock.reconcile(
                            context, "banner-toggle", userInitiated = true
                        ) { bannerTick++ }
                    }
                }
            ) {
                // Tap the row to apply/repair now (status says so).
                if (hideBanners && enabled && !bannerBlocked) {
                    HeadsUpBlock.reconcile(
                        context, "banner-row-tap", userInitiated = true
                    ) { bannerTick++ }
                }
            }
            Row(
                Modifier.fillMaxWidth()
                    .semantics {
                        role = Role.Button
                        contentDescription = "Banner repair"
                    }
                    .clickable(
                        interactionSource = remember {
                            MutableInteractionSource()
                        },
                        indication = null
                    ) { repairExpanded = !repairExpanded }
                    .padding(bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    bannerStatus,
                    color = if (bannerBlocked) {
                        SettingsGreen
                    } else SettingsMuted,
                    fontSize = 13.sp,
                    modifier = Modifier.weight(1f)
                )
                GlyphIcon(
                    if (showRepair) Glyph.CHEVRON_DOWN
                    else Glyph.CHEVRON_RIGHT,
                    SettingsChevron, 18.dp
                )
            }
            if (showRepair && needsGuidance) {
                Text(
                    "Turn on Shizuku in Permissions, or grant once via ADB. Tap to copy:",
                    color = SettingsMuted, fontSize = 13.sp, lineHeight = 17.sp
                )
                Text(
                    HeadsUpBlock.GRANT_COMMAND,
                    color = SettingsAccentText, fontSize = 12.5.sp, lineHeight = 17.sp,
                    modifier = Modifier
                        .semantics { role = Role.Button; contentDescription = "Copy grant command" }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            val cm = context.getSystemService(
                                ClipboardManager::class.java
                            )
                            cm?.setPrimaryClip(
                                ClipData.newPlainText(
                                    "grant", HeadsUpBlock.GRANT_COMMAND
                                )
                            )
                            Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                        }
                        .padding(vertical = 6.dp)
                )
                Text(
                    "Still seeing a banner? Use the app list below, or " +
                        "Settings → Notifications → that app → turn off Banner.",
                    color = SettingsMuted, fontSize = 13.sp, lineHeight = 17.sp,
                    modifier = Modifier.padding(bottom = 10.dp)
                )
            }
            if (showRepair && bannerBlocked &&
                Prefs.headsUpAppliedByUs
            ) {
                Text(
                    "Shade and sound still work. If Mohnish Island is " +
                        "removed while banners are hidden, they stay off " +
                        "until restored (see Help).",
                    color = SettingsMuted, fontSize = 13.sp, lineHeight = 17.sp,
                    modifier = Modifier.padding(bottom = 10.dp)
                )
            }
            // Guided fallback (guaranteed): per-app Banner off for
            // recent senders, deep-linked to app notification settings.
            val recentPkgs = remember(refresh, bannerTick) {
                Prefs.recentNotifPkgs.take(4)
            }
            if (showRepair && hideBanners && recentPkgs.isNotEmpty()) {
                Text(
                    "Banner still showing? Turn off Banner for that app:",
                    color = SettingsMuted, fontSize = 13.sp,
                    modifier = Modifier.padding(top = 6.dp, bottom = 4.dp)
                )
                recentPkgs.forEach { pkg ->
                    val label = remember(pkg) {
                        try {
                            context.packageManager.getApplicationLabel(
                                context.packageManager.getApplicationInfo(pkg, 0)
                            ).toString()
                        } catch (e: Exception) { pkg }
                    }
                    SettingsRow(
                        label, null,
                        trailing = {
                            GlyphIcon(Glyph.CHEVRON_RIGHT, SettingsChevron, 20.dp)
                        }
                    ) {
                        try {
                            context.startActivity(
                                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        } catch (e: Exception) { /* ignore */ }
                    }
                }
            }
            Column(Modifier.padding(vertical = 12.dp)) {
                Text(
                    "Style", fontSize = 16.sp, fontWeight = FontWeight.Medium,
                    color = SettingsText
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(50))
                        .background(SettingsTrack).padding(4.dp)
                ) {
                    listOf(
                        "minimized" to "Small pill",
                        "expanded" to "Full card"
                    ).forEach { (value, label) ->
                        Box(
                            Modifier.weight(1f).clip(RoundedCornerShape(50))
                                .background(if (mode == value) SettingsSegmentedSelected else Color.Transparent)
                                .semantics { role = Role.Button }
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) {
                                    mode = value
                                    Prefs.notificationMode = value
                                }
                                .padding(vertical = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                label, color = SettingsText,
                                fontWeight = if (mode == value) FontWeight.Bold else FontWeight.Normal,
                                fontSize = 14.sp
                            )
                        }
                    }
                }
            }
            Column(Modifier.padding(vertical = 12.dp)) {
                Row(Modifier.fillMaxWidth()) {
                    Text(
                        "Hide after", fontSize = 16.sp,
                        fontWeight = FontWeight.Medium, color = SettingsText,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        NotifDisplayLogic.label(autoHide),
                        color = SettingsAccentText,
                        fontWeight = FontWeight.Bold
                    )
                }
                Slider(
                    value = NotifDisplayLogic
                        .sliderPosition(autoHide).toFloat(),
                    onValueChange = {
                        autoHide = NotifDisplayLogic
                            .secondsForSlider(it.toInt())
                        Prefs.notificationAutoHideSeconds = autoHide
                    },
                    valueRange = 1f..11f,
                    steps = 9,
                    colors = SliderDefaults.colors(
                        thumbColor = SettingsBlue,
                        activeTrackColor = SettingsBlue,
                        inactiveTrackColor = SettingsTrack
                    )
                )
            }
            SettingsRow(
                "OTP copy", "Tap pill to copy code",
                trailing = {
                    BlueSwitch(otpCopy) {
                        otpCopy = it
                        Prefs.otpCopyEnabled = it
                    }
                }
            )
            SettingsRow(
                "Choose apps", null,
                trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (!Prefs.notificationAppsConfigured) "All apps"
                            else "${Prefs.notificationApps.size} chosen",
                            color = SettingsMuted, fontSize = 13.5.sp
                        )
                    }
                }
            ) { onSelectApps() }
            SettingsRow("Send test") {
                IslandService.start(context)
                Previews.show(context, "message_alerts")
            }
        }
    }
}

// ---------- Quick alerts ----------
@Composable
fun CapsulePage(refresh: Int, onBack: () -> Unit, onBluetooth: () -> Unit) {
    var tick by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") tick
    var duration by remember(refresh) { mutableIntStateOf(Prefs.capsuleDurationSeconds) }
    val allOn = CAPSULE_ROWS.all { row ->
        row.keys.all { Prefs.capsuleEventEnabled(it) }
    }

    Column(Modifier.fillMaxSize()) {
        PageHeader("Quick alerts", onBack = onBack)
        LazyColumn(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(0.dp)
        ) {
            item {
                SettingsCard {
                    // Hide after / Shrink after live only here (dedupe:
                    // deleted from the old Settings page).
                    Column(Modifier.padding(vertical = 12.dp)) {
                        Text(
                            "Hide after", fontSize = 16.sp,
                            fontWeight = FontWeight.Medium, color = SettingsText
                        )
                        Spacer(Modifier.height(10.dp))
                        DurationChips(duration) {
                            duration = it
                            Prefs.capsuleDurationSeconds = it
                        }
                    }
                    // Paused media never auto-hides (locked rule):
                    // no shrink/hide timer setting exists anymore.
                    SettingsRow(
                        "All quick alerts", null,
                        trailing = {
                            BlueSwitch(allOn) { enabled ->
                                CAPSULE_ROWS.forEach { row ->
                                    row.keys.forEach { key ->
                                        Prefs.setCapsuleEventEnabled(
                                            key, enabled
                                        )
                                    }
                                }
                                tick++
                            }
                        }
                    )
                }
                Spacer(Modifier.height(6.dp))
            }
            items(CAPSULE_ROWS, key = { it.title }) { row ->
                val context = LocalContext.current
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp)
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            row.title, fontWeight = FontWeight.Medium,
                            fontSize = 16.sp, color = SettingsText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (row.hint.isNotEmpty()) {
                            Text(
                                row.hint, color = SettingsMuted,
                                fontSize = 13.sp
                            )
                        }
                    }
                    if (row.keys.any { it.startsWith("event_bluetooth") }) {
                        Box(
                            Modifier.size(34.dp).clip(CircleShape)
                                .background(SettingsTrack)
                                .semantics {
                                    role = Role.Button
                                    contentDescription = "Bluetooth devices"
                                }
                                .clickable(
                                    interactionSource = remember {
                                        MutableInteractionSource()
                                    },
                                    indication = null
                                ) { onBluetooth() },
                            contentAlignment = Alignment.Center
                        ) {
                            GlyphIcon(
                                Glyph.CHEVRON_RIGHT, SettingsChevron, 18.dp
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                    }
                    PreviewButton {
                        IslandService.start(context)
                        val event = CapsuleEvent.entries.firstOrNull {
                            it.key == row.previewKey
                        }
                        if (event != null) {
                            CapsuleHub.fire(
                                event, event.label,
                                btKind = when (row.previewKey) {
                                    "event_headphones_connected" ->
                                        BtKind.BUDS
                                    "event_bluetooth_connected" ->
                                        BtKind.GENERIC
                                    else -> null
                                }
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    // One switch writes every key in the pair, so
                    // on- and off-events stay wired together.
                    BlueSwitch(
                        row.keys.all { Prefs.capsuleEventEnabled(it) }
                    ) { enabled ->
                        row.keys.forEach { key ->
                            Prefs.setCapsuleEventEnabled(key, enabled)
                        }
                        tick++
                    }
                }
            }
            item { Spacer(Modifier.height(26.dp)) }
        }
    }
}

// ---------- Island position ----------
@Composable
fun CalibrationPage(onBack: () -> Unit, navigate: (Page) -> Unit) {
    val context = LocalContext.current
    val orientation = context.resources.configuration.orientation
    val currentProfile = if (orientation ==
        android.content.res.Configuration.ORIENTATION_LANDSCAPE
    ) "Landscape" else "Portrait"
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 30.dp)) {
        PageHeader("Island position", onBack = onBack)
        SettingsCard {
            listOf(
                Triple("Portrait", "portrait", Page.PROFILE_PORTRAIT),
                Triple("Landscape", "landscape", Page.PROFILE_LANDSCAPE),
                Triple("Unfolded Portrait", "unfolded_portrait", Page.PROFILE_UNFOLDED_PORTRAIT),
                Triple("Unfolded Landscape", "unfolded_landscape", Page.PROFILE_UNFOLDED_LANDSCAPE)
            ).forEach { (label, _, page) ->
                SettingsRow(
                    label, null,
                    trailing = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (label == currentProfile) {
                                Text(
                                    "Current", color = SettingsMuted,
                                    fontSize = 13.5.sp
                                )
                                Spacer(Modifier.width(6.dp))
                            }
                            GlyphIcon(Glyph.CHEVRON_RIGHT, SettingsChevron, 20.dp)
                        }
                    }
                ) { navigate(page) }
            }
        }
    }
}

@Composable
fun ProfileCalibrationPage(profile: String, label: String, onBack: () -> Unit) {
    val context = LocalContext.current
    var calib by remember { mutableStateOf(Prefs.calibration(profile)) }
    fun preview() {
        Prefs.saveCalibration(profile, calib)
        IslandState.bumpCalibration()
        IslandService.start(context)
        // Show a pill so calibration is visible live
        if (IslandState.state.value.cards.isEmpty()) {
            Previews.show(context, "charging")
            IslandState.setExpanded(false)
        } else {
            Previews.rearm()
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 30.dp)) {
        PageHeader(label, onBack = onBack)
        SettingsCard {
            SettingsRow(
                "Show island", null,
                trailing = {
                    BlueSwitch(calib.enabled) {
                        calib = calib.copy(enabled = it); preview()
                    }
                }
            )
            Column(Modifier.padding(vertical = 12.dp)) {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(50))
                        .background(SettingsTrack).padding(4.dp)
                ) {
                    listOf("left" to "Left", "centre" to "Centre", "right" to "Right")
                        .forEach { (value, text) ->
                            Box(
                                Modifier.weight(1f).clip(RoundedCornerShape(50))
                                    .background(
                                        if (calib.alignment == value)
                                            SettingsSegmentedSelected
                                        else Color.Transparent
                                    )
                                    .semantics { role = Role.Button }
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null
                                    ) {
                                        calib = calib.copy(alignment = value); preview()
                                    }
                                    .padding(vertical = 9.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text, fontSize = 14.sp, color = SettingsText,
                                    fontWeight = if (calib.alignment == value)
                                        FontWeight.Bold else FontWeight.Normal
                                )
                            }
                        }
                }
            }
            CalibrationSlider(
                "Move left–right", calib.horizontal, -60f, 60f
            ) { calib = calib.copy(horizontal = it); preview() }
            CalibrationSlider(
                "Move up–down", calib.vertical, -30f, 30f
            ) { calib = calib.copy(vertical = it); preview() }
            // Clamped so content still fits the uniform pill.
            CalibrationSlider(
                "Width", calib.width.coerceIn(-16f, 16f), -16f, 16f
            ) { calib = calib.copy(width = it); preview() }
            CalibrationSlider(
                "Height", calib.height.coerceIn(-6f, 16f), -6f, 16f
            ) { calib = calib.copy(height = it); preview() }
            SettingsRow(
                "Big card", null,
                trailing = {
                    Text(
                        if (calib.expandedBelowStatus) "Below camera" else "Over camera",
                        color = SettingsAccentText, fontWeight = FontWeight.Bold,
                        fontSize = 13.5.sp
                    )
                }
            ) {
                calib = calib.copy(expandedBelowStatus = !calib.expandedBelowStatus)
                preview()
            }
        }
        Spacer(Modifier.height(18.dp))
        Row(
            Modifier.padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                Modifier.weight(1f).height(46.dp).clip(RoundedCornerShape(50))
                    .background(SettingsChipBg)
                    .semantics { role = Role.Button }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        calib = Prefs.Calibration()
                        preview()
                    },
                contentAlignment = Alignment.Center
            ) {
                Text("Reset", color = SettingsText, fontWeight = FontWeight.Bold)
            }
            Box(
                Modifier.weight(1f).height(46.dp).clip(RoundedCornerShape(50))
                    .background(SettingsBlue)
                    .semantics { role = Role.Button }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        Prefs.saveCalibration(profile, calib)
                        IslandState.bumpCalibration()
                        onBack()
                    },
                contentAlignment = Alignment.Center
            ) {
                Text("Save", color = Color.White, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun CalibrationSlider(
    label: String, value: Float, min: Float, max: Float,
    onChange: (Float) -> Unit
) {
    Column(Modifier.padding(vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text(
                label, fontWeight = FontWeight.Medium, fontSize = 16.sp,
                color = SettingsText, modifier = Modifier.weight(1f)
            )
            Text(
                "${value.toInt()} dp", color = SettingsAccentText,
                fontWeight = FontWeight.Bold, fontSize = 14.sp
            )
        }
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = min..max,
            colors = SliderDefaults.colors(
                thumbColor = SettingsBlue,
                activeTrackColor = SettingsBlue,
                inactiveTrackColor = SettingsTrack
            )
        )
    }
}

// ---------- Bluetooth devices ----------
@Composable
fun BluetoothPage(refresh: Int, onBack: () -> Unit) {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val devices = remember(refresh, tick) { CapsuleHub.pairedDevices(context) }
    val hasPermission = remember(refresh) {
        Build.VERSION.SDK_INT < 31 ||
            context.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
    }
    var hideNames by remember(refresh) {
        mutableStateOf(Prefs.hideBtNames)
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 30.dp)) {
        PageHeader("Bluetooth devices", onBack = onBack)
        SettingsCard {
            SettingsRow(
                "Hide device names", null,
                trailing = {
                    BlueSwitch(hideNames) {
                        hideNames = it
                        Prefs.hideBtNames = it
                    }
                }
            )
        }
        Spacer(Modifier.height(14.dp))
        SettingsCard {
            when {
                !hasPermission -> SettingsRow(
                    "Allow Nearby devices in Android Settings", null,
                    trailing = { StatusChip(false) }
                ) {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${context.packageName}")
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
                devices.isEmpty() -> Text(
                    "No paired devices",
                    color = SettingsMuted, fontSize = 14.sp,
                    modifier = Modifier.padding(vertical = 14.dp)
                )
                else -> devices.forEach { (name, address) ->
                    val excluded = address in Prefs.bluetoothExcludedAddresses ||
                        name in Prefs.bluetoothExcludedNames
                    val override = Prefs.btTypeOverride(address)
                    SettingsRow(
                        name, null,
                        trailing = {
                            Row(
                                verticalAlignment =
                                    Alignment.CenterVertically
                            ) {
                                Text(
                                    override?.name?.lowercase()
                                        ?.replaceFirstChar {
                                            it.uppercase()
                                        } ?: "Auto",
                                    color = SettingsAccentText,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.5.sp,
                                    modifier = Modifier
                                        .semantics {
                                            role = Role.Button
                                            contentDescription =
                                                "Device type"
                                        }
                                        .clickable(
                                            interactionSource = remember {
                                                MutableInteractionSource()
                                            },
                                            indication = null
                                        ) {
                                            val options =
                                                listOf<BtKind?>(null) +
                                                    BtKind.entries
                                            val next = options[
                                                (options.indexOf(
                                                    override
                                                ) + 1) % options.size
                                            ]
                                            Prefs.setBtTypeOverride(
                                                address, next
                                            )
                                            tick++
                                        }
                                        .padding(horizontal = 8.dp)
                                )
                            BlueSwitch(!excluded) { allowed ->
                                val addresses = Prefs.bluetoothExcludedAddresses.toMutableSet()
                                val names = Prefs.bluetoothExcludedNames.toMutableSet()
                                if (allowed) {
                                    addresses.remove(address); names.remove(name)
                                } else {
                                    addresses.add(address); names.add(name)
                                }
                                Prefs.bluetoothExcludedAddresses = addresses
                                Prefs.bluetoothExcludedNames = names
                                tick++
                            }
                            }
                        }
                    )
                }
            }
        }
    }
}

// ---------- Download progress apps ----------
@Composable
fun ProgressAppsPage(refresh: Int, onBack: () -> Unit) {
    var selectedOnly by remember(refresh) { mutableStateOf(Prefs.progressSelectedOnly) }
    var tick by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") tick
    Column(Modifier.fillMaxSize()) {
        PageHeader("Download progress apps", onBack = onBack)
        SettingsCard {
            SettingsRow(
                "Only chosen apps", null,
                trailing = { RadioDot(selectedOnly) }
            ) {
                selectedOnly = true
                Prefs.progressSelectedOnly = true
            }
            SettingsRow(
                "All apps except chosen", null,
                trailing = { RadioDot(!selectedOnly) }
            ) {
                selectedOnly = false
                Prefs.progressSelectedOnly = false
            }
        }
        AppList(
            selected = Prefs.progressFilterPackages,
            allSelected = false,
            onToggle = { pkg, _ ->
                val current = Prefs.progressFilterPackages.toMutableSet()
                if (pkg in current) current.remove(pkg) else current.add(pkg)
                Prefs.progressFilterPackages = current
                tick++
            },
            onToggleAll = null
        )
    }
}

// ---------- App picker ----------
data class AppEntry(val label: String, val pkg: String, val icon: android.graphics.Bitmap?)

@Composable
fun rememberInstalledApps(): List<AppEntry> {
    val context = LocalContext.current
    var apps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            pm.queryIntentActivities(intent, 0)
                .map { it.activityInfo.packageName }
                .distinct()
                .filter { it != context.packageName }
                .map { pkg ->
                    val label = try {
                        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                    } catch (e: Exception) { pkg }
                    val icon = try {
                        val drawable = pm.getApplicationIcon(pkg)
                        val bmp = android.graphics.Bitmap.createBitmap(
                            96, 96, android.graphics.Bitmap.Config.ARGB_8888
                        )
                        val canvas = android.graphics.Canvas(bmp)
                        drawable.setBounds(0, 0, 96, 96)
                        drawable.draw(canvas)
                        bmp
                    } catch (e: Exception) { null }
                    AppEntry(label, pkg, icon)
                }
                .sortedBy { it.label.lowercase() }
        }
    }
    return apps
}

@Composable
fun AppPickerPage(
    title: String,
    selected: Set<String>,
    allSelected: Boolean = false,
    singleSelect: Boolean,
    onBack: () -> Unit,
    onToggleAll: ((List<String>, Boolean) -> Unit)? = null,
    onToggle: (String, List<String>) -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        PageHeader(title, onBack = onBack)
        if (!singleSelect) {
            Text(
                if (allSelected) "All apps" else "${selected.size} chosen",
                color = SettingsMuted, fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
            )
        }
        AppList(
            selected = selected,
            allSelected = allSelected,
            onToggle = onToggle,
            onToggleAll = if (singleSelect) null else onToggleAll
        )
    }
}

@Composable
fun AppList(
    selected: Set<String>,
    allSelected: Boolean,
    onToggle: (String, List<String>) -> Unit,
    onToggleAll: ((List<String>, Boolean) -> Unit)?
) {
    val apps = rememberInstalledApps()
    var query by remember { mutableStateOf("") }
    var tick by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") tick
    // Package name shown only when two installed apps share a label.
    val duplicateLabels = remember(apps) {
        apps.groupBy { it.label.lowercase() }
            .filterValues { it.size > 1 }.keys
    }
    val allPkgs = apps.map { it.pkg }
    val effectiveSelected = if (allSelected) allPkgs.toSet() else selected
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Spacer(Modifier.height(10.dp))
        SettingsSearchField(query, "Search apps") { query = it }
        Spacer(Modifier.height(10.dp))
        if (onToggleAll != null && apps.isNotEmpty()) {
            val allOn = allSelected || allPkgs.all { it in selected }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    .semantics { role = Role.Button }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        onToggleAll(allPkgs, !allOn)
                        tick++
                    }
                    .padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "All apps", fontWeight = FontWeight.Medium, fontSize = 16.sp,
                    color = SettingsText, modifier = Modifier.weight(1f)
                )
                BlueSwitch(allOn) {
                    onToggleAll(allPkgs, it)
                    tick++
                }
            }
            Spacer(Modifier.height(10.dp))
        }
        if (apps.isEmpty()) {
            Text(
                "Loading…", color = SettingsMuted,
                modifier = Modifier.padding(8.dp)
            )
        }
        val filtered = apps.filter {
            query.isBlank() || it.label.contains(query, true) || it.pkg.contains(query, true)
        }
        if (apps.isNotEmpty() && filtered.isEmpty()) {
            Text(
                "No apps found", color = SettingsMuted,
                modifier = Modifier.padding(8.dp)
            )
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(filtered, key = { it.pkg }) { app ->
                val isSelected = app.pkg in effectiveSelected
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp)
                        .semantics { role = Role.Button }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            onToggle(app.pkg, allPkgs)
                            tick++
                        }
                        .padding(vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (app.icon != null) {
                        Image(
                            app.icon.asImageBitmap(), null,
                            Modifier.size(36.dp).clip(RoundedCornerShape(10.dp))
                        )
                    } else {
                        Box(
                            Modifier.size(36.dp).clip(RoundedCornerShape(10.dp))
                                .background(SettingsTrack)
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            app.label, fontWeight = FontWeight.Medium,
                            fontSize = 16.sp, color = SettingsText
                        )
                        if (app.label.lowercase() in duplicateLabels) {
                            Text(app.pkg, color = SettingsMuted, fontSize = 12.sp)
                        }
                    }
                    BlueSwitch(isSelected) {
                        onToggle(app.pkg, allPkgs)
                        tick++
                    }
                }
            }
            item { Spacer(Modifier.height(26.dp)) }
        }
    }
}
