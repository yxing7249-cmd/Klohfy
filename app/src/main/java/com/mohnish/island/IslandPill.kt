package com.mohnish.island

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.geometry.Offset
import androidx.compose.runtime.withFrameMillis
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** Timer font that always fits the notch-aware right slot,
 *  even with a large system font scale (v4.2.21 clip fix). */
@Composable
private fun pillTimeFontSp(
    layout: PillCutoutLogic.Layout, charCount: Int
): Float {
    val fontScale = LocalDensity.current.fontScale
    val fitted = PillCutoutLogic.timeFontSp(
        layout.rightTextMaxWidthDp, charCount
    )
    return (fitted / fontScale.coerceAtLeast(1f)).coerceAtLeast(6f)
}

private fun pillTextStyle(size: Float = 14f) = TextStyle(
    fontFamily = IslandFont,
    fontSize = size.sp,
    fontWeight = FontWeight.SemiBold,
    color = Color.White,
    fontFeatureSettings = "tnum"
)

/** Fixed 28dp left slot: every type shares one optical centre
 *  (14dp padding + 14dp half-slot = 28dp from the left edge). */
@Composable
private fun LeftSlot(content: @Composable () -> Unit) {
    Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) { content() }
}

/** Fixed 56dp right slot (FIX424-PILL-SIZE §5.3): text values
 *  right-aligned, icon marks centred — same centre x every type. */
@Composable
private fun RightSlot(
    centred: Boolean = false,
    layout: PillCutoutLogic.Layout? = null,
    content: @Composable () -> Unit
) {
    // Right text capped so it never slides under the camera;
    // centred marks right-align if a wide cutout reaches them.
    val alignEnd = !centred ||
        (layout?.rightMarkRightAligned == true)
    // QA v4.2.6: width(56) followed by widthIn(max<56) is coerced
    // back to 56 by Compose constraints — the cap never applied
    // and right text could slide under the camera. Size directly.
    val slotWidthDp = if (!centred && layout != null) {
        minOf(56f, layout.rightTextMaxWidthDp)
    } else 56f
    Box(
        Modifier.width(slotWidthDp.dp).clipToBounds(),
        contentAlignment = if (alignEnd) Alignment.CenterEnd
        else Alignment.Center
    ) { content() }
}

/** Default layout (synthetic centre notch) for previews/settings. */
fun defaultPillLayout(): PillCutoutLogic.Layout =
    PillCutoutLogic.layout(
        pillWidthDp = 136f, pillHeightDp = 41f,
        pillLeftScreenDp = 112f, pillTopScreenDp = 0f,
        cutoutsScreenDp = listOf(
            PillCutoutLogic.syntheticRect(360f, 24f)
        ),
        requestedShiftDp = 0f
    )

/**
 * Collapsed pill content at the uniform 136x41dp (owner rule
 * v4.2.2): 14dp padding both sides all types, fixed left slot,
 * value right, camera in centre gap. Icon-only states centre the
 * single glyph instead of leaving an empty right side.
 */
@Composable
fun PillContent(
    card: CardData,
    layout: PillCutoutLogic.Layout = defaultPillLayout()
) {
    // Two-zone grammar for every pill (FIX426-NOTCH): nothing is
    // ever centred in the shell — the centre is camera territory.
    // Torch percent-unknown: glyph left, check/cross right.
    // Widget: glyph left, chevron right.
    Row(
        Modifier.fillMaxSize().padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        when (card.type) {
            CardType.MEDIA -> {
                val isYouTube =
                    MediaCardLogic.isYouTube(card.packageName)
                val ytRed = Color(0xFFFF2B2B)
                LeftSlot {
                    Box(contentAlignment = Alignment.BottomEnd) {
                        if (card.artBitmap != null) {
                            Image(
                                card.artBitmap.asImageBitmap(), null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(28.dp)
                                    .clip(CircleShape)
                                    .then(
                                        if (isYouTube) Modifier.border(
                                            1.5.dp, ytRed, CircleShape
                                        ) else Modifier
                                    )
                            )
                        } else {
                            Box(
                                Modifier.size(28.dp).clip(CircleShape)
                                    .background(
                                        if (isYouTube) ytRed
                                        else Tokens.MediaLayer2
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                GlyphIcon(
                                    if (isYouTube) Glyph.PLAY
                                    else Glyph.WAVE,
                                    Color.White, 15.dp
                                )
                            }
                        }
                        if (isYouTube && card.artBitmap != null) {
                            Box(
                                Modifier.size(13.dp).clip(CircleShape)
                                    .background(ytRed),
                                contentAlignment = Alignment.Center
                            ) {
                                GlyphIcon(
                                    Glyph.PLAY, Color.White, 8.dp
                                )
                            }
                        }
                    }
                }
                RightSlot(centred = true, layout = layout) {
                    EqBars(
                        playing = card.isPlaying,
                        color = if (isYouTube) ytRed else Color.White
                    )
                }
            }
            CardType.CHARGING -> {
                // Bolt joins the 720ms Linear band transition.
                val boltColour by animateColorAsState(
                    targetValue = Color(ChargingColours.pillTintArgb(card.percent)),
                    animationSpec = tween(720, easing = LinearEasing),
                    label = "boltColour"
                )
                LeftSlot { GlyphIcon(Glyph.BOLT, boltColour, 21.dp) }
                // Count tween 600ms on change, snap on appear (§8).
                val animatedPercent by animateIntAsState(
                    targetValue = card.percent,
                    animationSpec = tween(600, easing = FastOutSlowIn),
                    label = "pillChargePercent"
                )
                RightSlot(layout = layout) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        "$animatedPercent",
                        style = pillTextStyle(15f).copy(
                            fontStyle = FontStyle.Italic,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.3).sp
                        )
                    )
                    Text(
                        "%",
                        style = pillTextStyle(11f).copy(
                            fontStyle = FontStyle.Italic,
                            fontWeight = FontWeight.Bold
                        ),
                        modifier = Modifier.padding(bottom = 1.dp)
                    )
                }
                }
            }
            CardType.FLASHLIGHT -> {
                LeftSlot {
                    GlyphIcon(
                        Glyph.TORCH,
                        if (card.isOn) Color.White
                        else Color.White.copy(alpha = 0.70f),
                        21.dp
                    )
                }
                if (card.percent >= 0) {
                    RightSlot(layout = layout) {
                        Text(
                            "${card.percent}%", style = pillTextStyle(),
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                } else {
                    RightSlot(centred = true, layout = layout) {
                        if (card.isOn) {
                            GlyphIcon(Glyph.CHECK, Color.White, 20.dp)
                        } else {
                            GlyphIcon(
                                Glyph.CLOSE,
                                Color.White.copy(alpha = 0.70f), 18.dp
                            )
                        }
                    }
                }
            }
            CardType.CLOCK -> {
                val isTimer = card.extra["kind"] == "timer"
                // Live ticking digits in the pill too (D1/D2).
                var tick by remember(card.id) { mutableLongStateOf(0L) }
                LaunchedEffect(card.id) {
                    while (true) { delay(TickAlign.nextDelayMs(System.currentTimeMillis())); tick++ }
                }
                val live = remember(card, tick) { liveClockText(card) }
                LeftSlot {
                    GlyphIcon(
                        if (isTimer) Glyph.HOURGLASS else Glyph.TIMER,
                        if (isTimer) {
                            Color(ClockPillLogic.LABEL_GREY_ARGB)
                        } else Color.White,
                        21.dp
                    )
                }
                RightSlot(layout = layout) {
                    if (isTimer) {
                        // Whole minutes only: 00:04:59 -> "04m".
                        val mins = remember(card, tick) {
                            ClockPillLogic.timerPillText(
                                liveAnchorMs(card)
                            )
                        }
                        Text(
                            mins, style = pillTextStyle(15f),
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    } else {
                        RollingTimeText(
                            text = live,
                            fontSize = pillTimeFontSp(
                                layout, live.length
                            ), compact = true
                        )
                    }
                }
            }
            CardType.SCREEN_RECORDING -> {
                val paused = card.extra["paused"] == "true"
                var tick by remember(card.id) { mutableLongStateOf(0L) }
                LaunchedEffect(card.id) {
                    while (true) { delay(TickAlign.nextDelayMs(System.currentTimeMillis())); tick++ }
                }
                val live = remember(card, tick) {
                    ElapsedAnchorLogic.formatPill(
                        RecStateLogic.monotonic(
                            card.extra["displayHighWaterMs"]
                                ?.toLongOrNull() ?: 0L,
                            liveAnchorMs(card)
                        )
                    )
                }
                LeftSlot {
                    Box(contentAlignment = Alignment.Center) {
                        Box(
                            Modifier.size(20.dp).clip(CircleShape)
                                .background(
                                    Tokens.RecordingRed.copy(
                                        alpha = if (paused) 0.08f else 0.16f
                                    )
                                )
                        )
                        if (paused) {
                            Box(
                                Modifier.size(10.dp).clip(CircleShape)
                                    .background(Tokens.RecordingRed)
                            )
                        } else {
                            PulsingDot(
                                Tokens.RecordingRed, size = 10.dp,
                                periodMs = 1200
                            )
                        }
                    }
                }
                RightSlot(layout = layout) {
                    RollingTimeText(
                        text = live,
                        fontSize = pillTimeFontSp(layout, live.length),
                        compact = true
                    )
                }
            }
            CardType.VOICE -> {
                // Reference pill: red waveform left, live white
                // timer right (red cap arcs in the shell layer).
                // Timer ticks from the elapsed anchor, not from
                // recorder reposts.
                var tick by remember(card.id) { mutableLongStateOf(0L) }
                LaunchedEffect(card.id) {
                    while (true) { delay(TickAlign.nextDelayMs(System.currentTimeMillis())); tick++ }
                }
                val live = remember(card, tick) {
                    if (card.extra.containsKey("anchorElapsedMs")) {
                        ElapsedAnchorLogic.formatPill(liveAnchorMs(card))
                    } else {
                        card.timeText.ifBlank { card.subtitle }
                            .ifBlank { "00:00" }
                    }
                }
                LeftSlot { VoiceWaveMini(active = card.isOn) }
                RightSlot(layout = layout) {
                    RollingTimeText(
                        text = live,
                        fontSize = pillTimeFontSp(
                            layout, live.length
                        ), compact = true
                    )
                }
            }
            CardType.GRAVL -> {
              if (RestTimerLogic.isRestCard(card)) {
                // Gravl rest pill: lime hourglass left, live
                // countdown right.
                var tick by remember(card.id) { mutableLongStateOf(0L) }
                LaunchedEffect(card.id) {
                    while (true) { delay(TickAlign.nextDelayMs(System.currentTimeMillis())); tick++ }
                }
                val remaining = remember(card, tick) {
                    RestTimerLogic.format(liveAnchorMs(card))
                }
                LeftSlot {
                    GlyphIcon(
                        Glyph.HOURGLASS, Tokens.WorkoutLime, 21.dp
                    )
                }
                RightSlot(layout = layout) {
                    RollingTimeText(
                        text = remaining,
                        fontSize = pillTimeFontSp(
                            layout, remaining.length
                        ),
                        compact = true
                    )
                }
              } else {
                // Message/call pill: avatar + name/count or call
                // state; accent outline ring in shell layer.
                val isCall = card.extra["call"] == "true"
                val callState = card.extra["callState"] ?: ""
                LeftSlot { AvatarBadge(card, 28.dp, badge = false) }
                RightSlot(layout = layout) {
                    when {
                        isCall && callState == "ongoing" -> {
                            var tick by remember(card.id) {
                                mutableLongStateOf(0L)
                            }
                            LaunchedEffect(card.id) {
                                while (true) { delay(TickAlign.nextDelayMs(System.currentTimeMillis())); tick++ }
                            }
                            val anchor = card.extra["callStartElapsedMs"]
                                ?.toLongOrNull()
                                ?: android.os.SystemClock.elapsedRealtime()
                            val duration = remember(anchor, tick) {
                                ElapsedAnchorLogic.formatPill(
                                    (android.os.SystemClock
                                        .elapsedRealtime() - anchor)
                                        .coerceAtLeast(0)
                                )
                            }
                            RollingTimeText(
                                duration,
                                pillTimeFontSp(
                                    layout, duration.length
                                ),
                                compact = true
                            )
                        }
                        isCall && callState == "incoming" -> GlyphIcon(
                            Glyph.CALL, accentLightOf(card.accent), 20.dp
                        )
                        isCall -> Text(
                            "···", style = pillTextStyle(15f),
                            maxLines = 1
                        )
                        card.extra["otpCode"] != null &&
                            Prefs.otpCopyEnabled -> {
                            // OTP copy pill (v4.2.26): code right,
                            // tap/long-press copies. Uniform pill,
                            // app avatar left as always.
                            val code = card.extra["otpCode"] ?: ""
                            Text(
                                code,
                                style = pillTextStyle(
                                    pillTimeFontSp(layout, code.length)
                                ).copy(
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.5.sp
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        else -> {
                            val (label, isCount) =
                                MessageCallLogic.pillLabel(
                                    card.title,
                                    card.extra["msgCount"]
                                        ?.toIntOrNull() ?: 0
                                )
                            if (isCount) {
                                Box(
                                    Modifier.size(20.dp).clip(CircleShape)
                                        .background(card.accent),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        label, color = Color.White,
                                        fontFamily = IslandFont,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            } else {
                                Text(
                                    label,
                                    style = pillTextStyle(13.5f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
              }
            }
            CardType.SPORTS -> {
                LeftSlot { FlagChip(card.extra["flag1"] ?: "") }
                RightSlot(layout = layout) {
                    Text(
                        card.extra["score"] ?: card.title,
                        style = pillTextStyle(), maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            CardType.NAVIGATION -> {
                // Pin disc left + arrow disc right, blue outline,
                // no distance text (study 2026-12-15). The shell
                // outline is already nav blue.
                val maneuver = try {
                    NavParseLogic.Maneuver.valueOf(
                        card.extra["maneuver"] ?: "UNKNOWN"
                    )
                } catch (e: Exception) {
                    NavParseLogic.Maneuver.UNKNOWN
                }
                val arrived = card.extra["phase"] == "ARRIVED"
                val rerouting = card.extra["phase"] == "REROUTING"
                LeftSlot {
                    Box(
                        Modifier.size(28.dp).clip(CircleShape)
                            .background(Color(0xFF131824))
                            .border(1.5.dp, Color(0xFF3B82F6), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        GlyphIcon(Glyph.PIN, Color(0xFFEA4335), 16.dp)
                    }
                }
                RightSlot(centred = true, layout = layout) {
                    Box(
                        Modifier.size(28.dp).clip(CircleShape)
                            .background(Color(0xFF131824))
                            .border(1.5.dp, Color(0xFF3B82F6), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        when {
                            rerouting -> RerouteGlyph(Color.White, 16.dp)
                            card.artBitmap != null && !arrived -> Image(
                                card.artBitmap.asImageBitmap(), null,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.size(17.dp)
                            )
                            maneuver ==
                                NavParseLogic.Maneuver.UNKNOWN &&
                                !arrived -> GlyphIcon(
                                Glyph.NAV_ARROW, Color.White, 16.dp
                            )
                            else -> ManeuverGlyph(
                                if (arrived) {
                                    NavParseLogic.Maneuver.DESTINATION
                                } else maneuver,
                                Color.White, 17.dp
                            )
                        }
                    }
                }
            }
            CardType.PROGRESS -> {
                // App icon left, ring/check right, no % (study).
                // Complete: green check #00C677 over the ring.
                val complete = ProgressAnimLogic.isComplete(card.percent)
                val failed = card.extra["failed"] == "true"
                LeftSlot {
                    if (card.iconBitmap != null) {
                        Image(
                            card.iconBitmap.asImageBitmap(), null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(28.dp)
                                .clip(CircleShape)
                        )
                    } else {
                        Box(
                            Modifier.size(28.dp).clip(CircleShape)
                                .background(Color(0xFF2A1D10)),
                            contentAlignment = Alignment.Center
                        ) {
                            GlyphIcon(
                                Glyph.DOWNLOAD, Color.White, 15.dp
                            )
                        }
                    }
                }
                RightSlot(centred = true, layout = layout) {
                    Box(contentAlignment = Alignment.Center) {
                        CurlyRing(
                            progress = card.progress,
                            size = 26.dp,
                            strokeDp = 2.2f,
                            active = card.percent in 0..99,
                            color = if (failed) {
                                Color(0xFFFF2D55)
                            } else Tokens.ProgressCyan
                        )
                        when {
                            failed -> GlyphIcon(
                                Glyph.CLOSE, Color(0xFFFF2D55), 14.dp
                            )
                            complete -> AnimatedGlyphIcon(
                                Glyph.CHECK, Tokens.ProgressCheck,
                                15.dp, animateIn = true
                            )
                        }
                    }
                }
            }
            CardType.UNINSTALL -> {
                LeftSlot { UninstallTrashIcon(sizeDp = 34) }
                RightSlot(centred = true, layout = layout) {
                    GlyphIcon(Glyph.CHECK, Color(0xFFFF453A), 16.dp)
                }
            }
            CardType.VOLUME -> {
                LeftSlot { GlyphIcon(Glyph.VOLUME, Color.White, 21.dp) }
                RightSlot(layout = layout) {
                    Text(
                        "${card.percent}%", style = pillTextStyle(),
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
            CardType.BRIGHTNESS -> {
                LeftSlot { GlyphIcon(Glyph.BRIGHTNESS, Color.White, 21.dp) }
                RightSlot(layout = layout) {
                    Text(
                        "${card.percent}%", style = pillTextStyle(),
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
            CardType.WIDGET -> {
                LeftSlot { GlyphIcon(Glyph.WIDGETS, Color.White, 21.dp) }
                RightSlot(centred = true, layout = layout) {
                    GlyphIcon(Glyph.CHEVRON_RIGHT, Color.White, 20.dp)
                }
            }
        }
    }
}

/** Small flag chip for the sports pill (initials fallback, flag colours). */
@Composable
fun FlagChip(code: String) {
    val colors = flagColors(code)
    Box(
        Modifier.size(width = 24.dp, height = 17.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(
                androidx.compose.ui.graphics.Brush.verticalGradient(colors)
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            code.uppercase().take(3), color = Color.White,
            fontFamily = IslandFont, fontSize = 8.sp, fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

fun flagColors(code: String): List<Color> = when (code.uppercase()) {
    "AU", "AUS" -> listOf(Color(0xFF123A7A), Color(0xFF1B4F9C))
    "IN", "IND" -> listOf(Color(0xFFFF9933), Color(0xFFFFFFFF), Color(0xFF138808))
    "CSK" -> listOf(Color(0xFFF9CD05), Color(0xFFF5A800))
    "MI" -> listOf(Color(0xFF004BA0), Color(0xFF2A6FDB))
    "ENG" -> listOf(Color(0xFFFFFFFF), Color(0xFFCF081F))
    "NZ" -> listOf(Color(0xFF1A1A2E), Color(0xFF2A2A4A))
    "PAK" -> listOf(Color(0xFF01411C), Color(0xFF046A38))
    "SA" -> listOf(Color(0xFF007749), Color(0xFFFFB612))
    else -> listOf(Color(0xFF1C2B3A), Color(0xFF2A3F55))
}


/**
 * Capsule alerts, icon-only: slot centres 22dp from each shell
 * edge, marks 17dp, no words. Left icon is animated per event
 * (v4.2.11, CapsuleAnimatedIcon) in the measured colours: icon
 * white + check in the event colour (WiFi/Bluetooth/hotspot:
 * icon event colour, check white). Off: white icon + red slash
 * drawing on, white cross. Low battery drains to its % value.
 * App-updated runs its celebration timeline instead of slots.
 */
@Composable
fun CapsuleContent(
    capsule: CapsuleData, growProgress: Float = 1f,
    layout: PillCutoutLogic.Layout = defaultPillLayout()
) {
    val event = capsule.event
    // Own arrival clock: starts when this capsule is first
    // composed (capsule->capsule restarts it), so the outgoing
    // crossfade copy keeps its own timeline.
    var elapsedMs by remember(event, capsule.postedAtElapsed) {
        mutableLongStateOf(0L)
    }
    LaunchedEffect(event, capsule.postedAtElapsed) {
        // Icon timeline clock: runs once, then stops (settled
        // icon, no infinite animation). App-update keeps its
        // longer celebration window.
        val limit = CapsuleIconAnimLogic.durationMsFor(event.name) + 60L
        val start = withFrameMillis { it }
        while (elapsedMs < limit) {
            withFrameMillis { elapsedMs = it - start }
        }
    }
    if (event == CapsuleEvent.APP_UPDATED) {
        AppUpdatedCelebration(elapsedMs)
        return
    }
    val mark = CapsuleVisualLogic.mark(event.name)
    val iconColour = if (
        CapsuleVisualLogic.iconColour(event.name) ==
        CapsuleVisualLogic.ColourKind.EVENT
    ) event.color else Color.White
    val markColour = if (
        CapsuleVisualLogic.markColour(event.name) ==
        CapsuleVisualLogic.ColourKind.EVENT
    ) event.color else Color.White
    val slotDp = (CapsulePolishLogic.SLOT_CENTRE_DP * 2).dp
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.align(Alignment.CenterStart).width(slotDp)
                .fillMaxHeight(),
            contentAlignment = Alignment.Center
        ) {
            CapsuleAnimatedIcon(
                event, elapsedMs, iconColour, capsule.btKind
            )
        }
        Box(
            Modifier.align(Alignment.CenterEnd).width(slotDp)
                .fillMaxHeight(),
            contentAlignment = Alignment.Center
        ) {
            // Buds/Bluetooth: real battery % first, else the
            // device name, else the usual check/cross mark.
            val budsText = if (
                event == CapsuleEvent.HEADPHONES_CONNECTED ||
                event == CapsuleEvent.HEADPHONES_DISCONNECTED ||
                event == CapsuleEvent.BLUETOOTH_CONNECTED ||
                event == CapsuleEvent.BLUETOOTH_DISCONNECTED
            ) {
                BudsLogic.validBattery(capsule.batteryPercent)
                    ?.let { "$it%" }
                    ?: if (Prefs.hideBtNames) null
                    else BudsLogic.displayName(capsule.text)
            } else null
            if (budsText != null) {
                Text(
                    budsText,
                    style = pillTextStyle(11.5f).copy(
                        color = when (
                            capsule.batteryPercent?.let {
                                BtStateLogic.batteryBand(it)
                            }
                        ) {
                            0 -> Color(0xFF30E15D)
                            1 -> Color(0xFFFFC107)
                            2 -> Color(0xFFFF2D55)
                            else -> Color.White
                        },
                        fontWeight = FontWeight.SemiBold
                    ),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            } else when (mark) {
                CapsuleVisualLogic.Mark.VALUE -> Text(
                    CapsuleVisualLogic.valueText(event.name) ?: "",
                    style = pillTextStyle(15f).copy(
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    ),
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                CapsuleVisualLogic.Mark.CHECK -> GlyphIcon(
                    Glyph.CHECK, markColour,
                    CapsulePolishLogic.MARK_DP.dp
                )
                CapsuleVisualLogic.Mark.CROSS -> GlyphIcon(
                    Glyph.CLOSE, Color.White,
                    CapsulePolishLogic.MARK_DP.dp
                )
            }
        }
    }
}

/**
 * App-update celebration (300 appear + 2000 visible + 800 exit):
 * purple arrow travels left slot -> right slot, morphs into a
 * mint tick, tick travels right with sparkles, then exits right.
 * Shell dot->half->bounce lives in the overlay geometry.
 */
@Composable
private fun AppUpdatedCelebration(elapsedMs: Long) {
    val purple = Color(CapsulePolishLogic.UPDATE_PURPLE_ARGB)
    val mint = Color(CapsulePolishLogic.UPDATE_MINT_ARGB)
    val morph = CapsulePolishLogic.updateMorphAt(elapsedMs)
    val travel = CapsulePolishLogic.updateGlyphTravelAt(elapsedMs)
    val sparkleAlpha =
        CapsulePolishLogic.updateSparkleAlphaAt(elapsedMs)
    val exitAlpha = if (
        elapsedMs <= CapsulePolishLogic.UPDATE_TICK_END_MS
    ) 1f else (1f - (elapsedMs -
        CapsulePolishLogic.UPDATE_TICK_END_MS).toFloat() /
        CapsulePolishLogic.UPDATE_EXIT_MS).coerceIn(0f, 1f)
    androidx.compose.foundation.layout.BoxWithConstraints(
        Modifier.fillMaxSize()
    ) {
        val centreDp = CapsulePolishLogic.SLOT_CENTRE_DP +
            (maxWidth.value -
                CapsulePolishLogic.SLOT_CENTRE_DP * 2) * travel
        if (sparkleAlpha > 0.01f) {
            Canvas(Modifier.fillMaxSize()) {
                val cx = centreDp.dp.toPx()
                val cy = size.height / 2f
                // Six deterministic sparkles around the tick,
                // drifting outward as the celebration plays.
                val drift = (elapsedMs % 900L) / 900f
                val spots = listOf(
                    -16f to -11f, -6f to -15f, 7f to -14f,
                    16f to -8f, 13f to 10f, -13f to 11f
                )
                spots.forEachIndexed { i, (dx, dy) ->
                    val phase = ((drift + i * 0.17f) % 1f)
                    val a = sparkleAlpha *
                        kotlin.math.sin(phase * Math.PI).toFloat()
                    if (a <= 0.02f) return@forEachIndexed
                    val r = (2.2f + 1.6f * phase).dp.toPx()
                    val sx = cx + (dx * (0.8f + 0.35f * phase))
                        .dp.toPx()
                    val sy = cy + (dy * (0.8f + 0.35f * phase))
                        .dp.toPx()
                    val colour = if (i % 2 == 0) mint else Color.White
                    // Four-point star: two tapered lines.
                    drawLine(
                        colour.copy(alpha = a),
                        Offset(sx - r, sy), Offset(sx + r, sy),
                        strokeWidth = 1.4.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                    drawLine(
                        colour.copy(alpha = a),
                        Offset(sx, sy - r), Offset(sx, sy + r),
                        strokeWidth = 1.4.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }
            }
        }
        Box(
            Modifier.align(Alignment.CenterStart)
                .offset(x = (centreDp - 10f).dp)
                .size(20.dp),
            contentAlignment = Alignment.Center
        ) {
            if (morph < 1f) {
                Box(
                    Modifier.graphicsLayer {
                        alpha = (1f - morph) * exitAlpha
                        val sc = 1f - 0.30f * morph
                        scaleX = sc; scaleY = sc
                        rotationZ = -24f * morph
                    }
                ) {
                    GlyphIcon(
                        Glyph.ARROW_DOWN,
                        lerp(purple, mint, morph), 19.dp
                    )
                }
            }
            if (morph > 0f) {
                Box(
                    Modifier.graphicsLayer {
                        alpha = morph * exitAlpha
                        val sc = 0.70f + 0.30f * morph
                        scaleX = sc; scaleY = sc
                        rotationZ = 18f * (1f - morph)
                    }
                ) {
                    GlyphIcon(Glyph.CHECK, mint, 19.dp)
                }
            }
        }
    }
}
