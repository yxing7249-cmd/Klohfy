package com.mohnish.island

import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.app.ActivityOptions
import android.app.PendingIntent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.input.pointer.pointerInput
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

@Composable
private fun Modifier.noRippleClick(
    id: String = "card_tap",
    interactionSource: MutableInteractionSource? = null,
    onClick: () -> Unit
): Modifier {
    val context = androidx.compose.ui.platform.LocalContext.current
    val ownSource = remember { MutableInteractionSource() }
    return this.clickable(
        interactionSource = interactionSource ?: ownSource,
        indication = null
    ) {
        Actions.haptic(context)
        DiagLog.log(DiagLog.STATE, "button tap id=$id")
        onClick()
    }
}

/** Press feedback for message/call buttons: quick scale dip while
 *  held (graphicsLayer only, layout never moves). */
@Composable
private fun Modifier.pressScale(
    interaction: MutableInteractionSource,
    pressedScale: Float = 0.96f
): Modifier {
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = tween(
            if (pressed) 90 else 160, easing = FastOutSlowIn
        ),
        label = "pressScale"
    )
    return this.graphicsLayer { scaleX = scale; scaleY = scale }
}

private fun cardText(
    size: Float,
    weight: FontWeight = FontWeight.SemiBold,
    color: Color = Color.White,
    tabular: Boolean = false
) = TextStyle(
    fontFamily = IslandFont, fontSize = size.sp, fontWeight = weight, color = color,
    fontFeatureSettings = if (tabular) "tnum" else null
)

@Composable
fun CardShell(
    card: CardData,
    condensed: Boolean,
    modifier: Modifier = Modifier,
    bg: Color = Tokens.CardBg,
    content: @Composable () -> Unit
) {
    Box(
        modifier.fillMaxWidth().height(cardHeightDp(card, condensed).dp)
            .clip(RoundedCornerShape(Tokens.CARD_RADIUS_DP.dp))
            .background(if (Prefs.pureBlackIsland) Color.Black else bg)
    ) { content() }
}

@Composable
fun IslandCard(card: CardData, condensed: Boolean, isTop: Boolean) {
    when (card.type) {
        CardType.MEDIA -> MediaCard(card, condensed)
        CardType.CHARGING -> ChargingCard(card, condensed)
        CardType.FLASHLIGHT -> FlashlightCard(card)
        CardType.CLOCK -> ClockCard(card, condensed)
        CardType.SCREEN_RECORDING -> ScreenRecordingCard(card, condensed)
        CardType.VOICE -> VoiceCard(card, condensed)
        CardType.NAVIGATION -> NavigationCard(card, condensed)
        CardType.PROGRESS -> ProgressCard(card, condensed)
        CardType.UNINSTALL -> UninstallCard(card, condensed)
        CardType.SPORTS -> SportsCard(card, condensed)
        CardType.VOLUME -> VolumeCard(card)
        CardType.BRIGHTNESS -> BrightnessCard(card)
        CardType.GRAVL -> if (RestTimerLogic.isRestCard(card)) {
            RestTimerCard(card, condensed)
        } else {
            NotificationCard(card, condensed)
        }
        CardType.WIDGET -> WidgetCard(card)
    }
}

// ---------------- Media ----------------
/**
 * Media card rebuilt v4.2.2 to FIX422-MEDIA-CARDS measured values:
 * 232dp full (taller than nav 219) / 152 condensed, background = smooth 3-band artwork
 * gradient (never the bitmap — placeholder disc became a giant
 * pixelated target), 66dp r16 art, title 16 / artist 13.5, seek
 * amp 2.6 wavelength 42, prev/next 42, play 54 white 92%, EQ-bars
 * glyph right (not queue), paused desaturation. Seek/transport
 * wiring unchanged.
 */
@Composable
fun MediaCard(card: CardData, condensed: Boolean) {
    val context = LocalContext.current
    // YouTube presentation (v4.2.19): 16:9 thumbnail, dark rich
    // tint from the thumbnail, 2-line title, channel, red seek.
    val isYouTube = MediaCardLogic.isYouTube(card.packageName)
    val accentRed = Color(0xFFFF2B2B)
    var rippleKey by remember { mutableLongStateOf(0L) }
    // One-way ripple: expand + fade out, then snap back to 0
    // invisibly. (The old animateFloatAsState 1->0 leg played the
    // ring shrinking in reverse.)
    val rippleAnim = remember { Animatable(0f) }
    LaunchedEffect(rippleKey) {
        if (rippleKey > 0) {
            rippleAnim.snapTo(0f)
            rippleAnim.animateTo(
                1f, tween(520, easing = FastOutSlowIn)
            )
            rippleAnim.snapTo(0f)
        }
    }
    // v4.2.3 seek (FIX423-SEEK): scrub fraction hoisted so time
    // labels follow the finger; displayed fraction interpolates
    // between 1s session polls instead of stepping.
    var scrubFraction by remember { mutableStateOf<Float?>(null) }
    val displayFraction = remember {
        Animatable(if (card.progress >= 0f) card.progress else 0f)
    }
    // v4.2.26: position derived locally from the publish anchor
    // (no 1s republish). Anchor + positionMs are as of publish;
    // playing adds elapsed time, however long ago that was.
    val posAnchorMs = card.extra["posAnchorElapsedMs"]
        ?.toLongOrNull() ?: 0L
    LaunchedEffect(
        card.positionMs, posAnchorMs, card.isPlaying, scrubFraction,
        card.durationMs, card.title
    ) {
        val scrub = scrubFraction
        val nowPosMs = MediaPositionLogic.currentMs(
            positionMs = card.positionMs,
            anchorElapsedMs = posAnchorMs,
            nowElapsedMs = android.os.SystemClock.elapsedRealtime(),
            playing = card.isPlaying,
            durationMs = card.durationMs
        )
        val base = if (card.durationMs > 0) {
            nowPosMs.toFloat() / card.durationMs
        } else if (card.progress >= 0f) card.progress else 0f
        when {
            scrub != null -> displayFraction.snapTo(scrub)
            card.isPlaying && card.durationMs > 0 -> {
                if (kotlin.math.abs(displayFraction.value - base) > 0.02f) {
                    displayFraction.snapTo(base)
                }
                // Glide to the end over the remaining time; any
                // callback publish (pause/seek/track) re-anchors.
                val remainingMs = (card.durationMs - nowPosMs)
                    .coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
                if (remainingMs > 0) {
                    displayFraction.animateTo(
                        1f,
                        tween(
                            remainingMs,
                            easing = androidx.compose.animation.core.LinearEasing
                        )
                    )
                } else {
                    displayFraction.snapTo(1f)
                }
            }
            else -> displayFraction.snapTo(base)
        }
    }
    val shownPositionMs = scrubFraction?.let {
        (it * card.durationMs).toLong().coerceIn(0L, card.durationMs)
    } ?: if (card.durationMs > 0) {
        (displayFraction.value * card.durationMs).toLong()
            .coerceIn(0L, card.durationMs)
    } else card.positionMs
    val rawBandColours = remember(
        card.artBitmap, card.isPlaying, isYouTube
    ) {
        val art = card.artBitmap
        val fallback = if (isYouTube) {
            MediaArtLogic.youtubeGradient
        } else {
            MediaArtLogic.slateGradient
        }
        if (art == null) {
            fallback.map { Color(it) }
        } else {
            try {
                val small = android.graphics.Bitmap.createScaledBitmap(art, 12, 12, true)
                val pixels = IntArray(12 * 12)
                small.getPixels(pixels, 0, 12, 0, 0, 12, 12)
                val bands = if (isYouTube) {
                    MediaArtLogic.darkBandColours(
                        pixels, playing = card.isPlaying
                    )
                } else {
                    MediaArtLogic.bandColours(
                        pixels, playing = card.isPlaying
                    )
                }
                bands.map { Color(it) }
            } catch (e: Exception) {
                fallback.map { Color(it) }
            }
        }
    }
    // Tint gradient crossfades 400ms on track change (§7 P2).
    val band0 by animateColorAsState(
        rawBandColours.getOrElse(0) { Tokens.MediaLayer1 },
        tween(400, easing = FastOutSlowIn), label = "band0"
    )
    val band1 by animateColorAsState(
        rawBandColours.getOrElse(1) { Tokens.MediaLayer2 },
        tween(400, easing = FastOutSlowIn), label = "band1"
    )
    val band2 by animateColorAsState(
        rawBandColours.getOrElse(2) { Tokens.MediaLayer2 },
        tween(400, easing = FastOutSlowIn), label = "band2"
    )
    val bandColours = listOf(band0, band1, band2)
    // Paused desaturation tweens 300ms with the wave flatten (§7).
    val saturation by animateFloatAsState(
        targetValue = if (card.isPlaying) 1f else 0.38f,
        animationSpec = tween(300, easing = FastOutSlowIn),
        label = "artSaturation"
    )
    CardShell(card, condensed) {
        if (!Prefs.pureBlackIsland) {
            Box(
                Modifier.fillMaxSize()
                    .background(Brush.verticalGradient(bandColours))
            )
        }
        // REA white overlay 12% -> 4.5% -> 2.5% (music only;
        // YouTube keeps its dark cinematic tint).
        if (!isYouTube && !Prefs.pureBlackIsland) {
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        listOf(
                            Color.White.copy(alpha = 0.12f),
                            Color.White.copy(alpha = 0.045f),
                            Color.White.copy(alpha = 0.025f)
                        )
                    )
                )
            )
        } else if (!Prefs.pureBlackIsland) {
            // Soft red glow top-left, tasteful accent.
            Box(
                Modifier.fillMaxSize().background(
                    Brush.radialGradient(
                        listOf(
                            accentRed.copy(alpha = 0.16f),
                            Color.Transparent
                        )
                    )
                )
            )
        }
        if (rippleAnim.value > 0f) {
            Canvas(Modifier.fillMaxSize()) {
                val centre = Offset(size.width / 2, size.height - 42.dp.toPx())
                drawCircle(
                    Color.White.copy(alpha = 0.22f * (1f - rippleAnim.value)),
                    radius = size.width * 1.0f * rippleAnim.value,
                    center = centre,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(
                        width = 2.5.dp.toPx()
                    )
                )
            }
        }
        Column(
            Modifier.fillMaxSize().padding(
                start = if (condensed) 18.dp else 20.dp,
                end = if (condensed) 18.dp else 20.dp,
                top = if (condensed) 10.dp else 14.dp,
                bottom = if (condensed) 10.dp else 14.dp
            )
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.noRippleClick("music_open") {
                    MediaSource.openApp(context)
                }
            ) {
                // Artwork crossfade 240ms on track change (§7).
                val artAlpha = remember { Animatable(1f) }
                var previousTitle by remember { mutableStateOf(card.title) }
                LaunchedEffect(card.title) {
                    if (previousTitle != card.title) {
                        previousTitle = card.title
                        artAlpha.snapTo(0.25f)
                        artAlpha.animateTo(
                            1f, tween(240, easing = FastOutSlowIn)
                        )
                    }
                }
                val artW = MediaCardLogic.artWidthDp(
                    card.packageName, condensed
                ).dp
                val artH = MediaCardLogic.artHeightDp(
                    card.packageName, condensed
                ).dp
                if (card.artBitmap != null) {
                    Image(
                        bitmap = card.artBitmap.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        colorFilter =
                            androidx.compose.ui.graphics.ColorFilter.colorMatrix(
                                androidx.compose.ui.graphics.ColorMatrix().apply {
                                    setToSaturation(saturation)
                                }
                            ),
                        modifier = Modifier
                            .width(artW).height(artH)
                            .graphicsLayer { alpha = artAlpha.value }
                            .clip(
                                RoundedCornerShape(
                                    if (isYouTube) 12.dp
                                    else if (condensed) 13.dp else 16.dp
                                )
                            )
                            .border(
                                1.dp,
                                Color.White.copy(alpha = 0.14f),
                                RoundedCornerShape(
                                    if (isYouTube) 12.dp
                                    else if (condensed) 13.dp else 16.dp
                                )
                            )
                    )
                } else {
                    Box(
                        Modifier.width(artW).height(artH)
                            .clip(
                                RoundedCornerShape(
                                    if (isYouTube) 12.dp
                                    else if (condensed) 13.dp else 16.dp
                                )
                            )
                            .background(
                                if (isYouTube) {
                                    Brush.verticalGradient(
                                        listOf(
                                            Color(0xFF3A0D0D),
                                            Color(0xFF180505)
                                        )
                                    )
                                } else {
                                    Brush.verticalGradient(
                                        listOf(
                                            Color.White.copy(alpha = 0.14f),
                                            Color.White.copy(alpha = 0.14f)
                                        )
                                    )
                                }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isYouTube) {
                            // Play badge, never a music note.
                            Box(
                                Modifier.size(34.dp)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(accentRed),
                                contentAlignment = Alignment.Center
                            ) {
                                GlyphIcon(
                                    Glyph.PLAY, Color.White, 18.dp
                                )
                            }
                        } else {
                            GlyphIcon(Glyph.MUSIC, Color.White, 28.dp)
                        }
                    }
                }
                Spacer(Modifier.width(15.dp))
                Column(
                    Modifier.weight(1f).graphicsLayer {
                        alpha = artAlpha.value
                        translationY = (1f - artAlpha.value) * 8f
                    }
                ) {
                    Text(
                        card.title,
                        style = cardText(
                            if (condensed) 15f else 16f, FontWeight.Bold
                        ).copy(
                            letterSpacing = (-0.1).sp,
                            lineHeight = if (isYouTube) 20.sp
                            else 21.sp
                        ),
                        maxLines = MediaCardLogic.titleMaxLines(
                            card.packageName
                        ),
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        card.subtitle,
                        style = cardText(
                            if (condensed) 12.5f else 13.5f, FontWeight.Medium,
                            if (isYouTube) {
                                Color.White.copy(alpha = 0.82f)
                            } else {
                                Color.White.copy(alpha = 0.72f)
                            }
                        ),
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(Modifier.height(if (condensed) 0.dp else 4.dp))
            // Measured v4.2.3 (FIX423-SEEK §1): amp 4.0, wavelength
            // 38, played #D9EAF7, unplayed 1.8dp/22%, thumb 9.5dp
            // pure white with 9dp gap, 28dp box, wave alive while
            // scrubbing, single seek on release.
            WavySlider(
                fraction = displayFraction.value,
                active = card.isPlaying,
                color = if (isYouTube) accentRed
                else Color(0xFFD9EAF7),
                trackColor = Color.White.copy(
                    alpha = if (isYouTube) 0.28f else 0.22f
                ),
                amplitudeDp = 4.0f,
                wavelengthDp = 38f,
                touchHeightDp = 28f,
                trackStrokeDp = 1.8f,
                thumbColor = if (isYouTube) accentRed else Color.White,
                thumbRadiusDp = 4.75f,
                thumbGapDp = 9f,
                insetThumb = true,
                seekOnRelease = true,
                sliderId = card.id,
                onScrubChange = { scrubFraction = it },
                onSeek = { MediaSource.seekFraction(it) }
            )
            if (!condensed) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        formatMs(shownPositionMs),
                        style = cardText(
                            12f, FontWeight.Medium,
                            Color.White.copy(alpha = 0.86f), tabular = true
                        )
                    )
                    Text(
                        "-" + formatMs(
                            (card.durationMs - shownPositionMs).coerceAtLeast(0)
                        ),
                        style = cardText(
                            12f, FontWeight.Medium,
                            Color.White.copy(alpha = 0.76f), tabular = true
                        )
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            Box(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.align(Alignment.Center),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircleButton(
                        Glyph.PREV,
                        size = if (condensed) 40.dp else 44.dp,
                        glyphSize = 20.dp,
                        bg = if (isYouTube) {
                            Color.White.copy(alpha = 0.14f)
                        } else {
                            Color.White.copy(alpha = 0.22f)
                        },
                        id = "music_prev"
                    ) { MediaSource.previous() }
                    CircleButton(
                        if (card.isPlaying) Glyph.PAUSE else Glyph.PLAY,
                        size = if (condensed) 46.dp else 52.dp,
                        bg = Color.White.copy(alpha = 0.92f),
                        tint = Color.Black,
                        glyphSize = 24.dp, id = "music_play_pause"
                    ) {
                        rippleKey = System.currentTimeMillis()
                        MediaSource.playPause()
                    }
                    CircleButton(
                        Glyph.NEXT,
                        size = if (condensed) 40.dp else 44.dp,
                        glyphSize = 20.dp,
                        bg = if (isYouTube) {
                            Color.White.copy(alpha = 0.14f)
                        } else {
                            Color.White.copy(alpha = 0.22f)
                        },
                        id = "music_next"
                    ) { MediaSource.next() }
                }
                // EQ bars (reference), no circle; tap opens the app.
                // Video gets no EQ bars.
                if (!isYouTube) Box(
                    Modifier.align(Alignment.CenterEnd).size(40.dp)
                        .noRippleClick("music_eq_open") {
                            MediaSource.openApp(context)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    EqBars(
                        playing = card.isPlaying,
                        color = Color.White.copy(alpha = 0.85f)
                    )
                }
            }
        }
    }
}

// ---------------- Charging ----------------
@Composable
fun ChargingCard(card: CardData, condensed: Boolean) {
    val context = LocalContext.current
    val animatedPercent by animateIntAsState(
        targetValue = card.percent.coerceAtLeast(0),
        animationSpec = tween(700, easing = FastOutSlowIn),
        label = "chargePercent"
    )
    CardShell(card, condensed) {
        LiquidBackground(levelFraction = card.percent / 100f)
        if (condensed) {
            Row(
                Modifier.fillMaxSize().padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                GlyphIcon(Glyph.BOLT, Color.White, 22.dp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("Charging", style = cardText(16f, FontWeight.Bold))
                    val stats = listOf(
                        card.extra["watts"]?.ifBlank { null } ?: "-- W",
                        card.extra["voltage"]?.ifBlank { null } ?: "-- V"
                    ).joinToString(" · ")
                    Text(
                        stats,
                        style = cardText(13f, FontWeight.Medium, Color.White.copy(alpha = 0.85f), tabular = true),
                        maxLines = 1, softWrap = false
                    )
                }
                Text(
                    "$animatedPercent%",
                    style = cardText(15f, FontWeight.Bold, tabular = true)
                        .copy(
                            fontStyle =
                                androidx.compose.ui.text.font.FontStyle.Italic
                        ),
                    maxLines = 1, softWrap = false
                )
            }
        } else {
            Row(
                Modifier.fillMaxSize().padding(start = 18.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1.15f)) {
                    Text("Charging", style = cardText(16f, FontWeight.Bold))
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            "$animatedPercent",
                            style = cardText(34f, FontWeight.Bold, tabular = true)
                                .copy(
                                    lineHeight = 36.sp,
                                    fontStyle = androidx.compose.ui.text
                                        .font.FontStyle.Italic
                                )
                        )
                        Text(
                            "%",
                            style = cardText(24f, FontWeight.Bold).copy(
                                fontStyle = androidx.compose.ui.text
                                    .font.FontStyle.Italic
                            ),
                            modifier = Modifier.padding(bottom = 4.dp)
                        )
                    }
                    val remain = when {
                        card.percent >= 100 -> "Fully charged"
                        else -> card.extra["remain"]?.ifBlank { null } ?: "Charging"
                    }
                    // Token Row: layout spacing cannot collapse like
                    // the font space glyph ("18 muntil full" fix).
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        ChargingRemainLogic.tokens(remain).forEach { token ->
                            Text(
                                token,
                                style = cardText(
                                    13.5f, FontWeight.Medium,
                                    Color.White.copy(alpha = 0.88f)
                                ),
                                maxLines = 1, softWrap = false
                            )
                        }
                    }
                }
                Box(
                    Modifier.width(1.dp).height(72.dp)
                        .background(Color.White.copy(alpha = 0.20f))
                )
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    StatRow(Glyph.BOLT, card.extra["voltage"] ?: "", "-- V")
                    StatRow(Glyph.WATTS, card.extra["watts"] ?: "", "-- W")
                    StatRow(Glyph.THERMOMETER, card.extra["temp"] ?: "", "-- °C")
                }
                val powerIntent = Intent(Intent.ACTION_POWER_USAGE_SUMMARY)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (powerIntent.resolveActivity(context.packageManager) != null) {
                    CircleButton(
                        Glyph.CHEVRON_RIGHT, size = 40.dp,
                        bg = Color.White.copy(alpha = 0.14f), glyphSize = 18.dp,
                        id = "charging_power"
                    ) {
                        try {
                            context.startActivity(powerIntent)
                        } catch (e: Exception) {
                            DiagLog.log(
                                DiagLog.STATE,
                                "button charging_power FAILED ${e.javaClass.simpleName}"
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatRow(glyph: Glyph, value: String, placeholder: String = "--") {
    // Always three rows (Expressive shows "-- W" when watts unknown).
    Row(verticalAlignment = Alignment.CenterVertically) {
        GlyphIcon(glyph, Color.White, 18.dp)
        Spacer(Modifier.width(7.dp))
        Text(
            value.ifBlank { placeholder },
            style = cardText(14.5f, FontWeight.SemiBold, tabular = true),
            maxLines = 1, softWrap = false
        )
    }
}

// ---------------- Flashlight ----------------
@Composable
fun FlashlightCard(card: CardData) {
    val context = LocalContext.current
    val supported = card.extra["strengthSupported"] == "true"
    val sliderLive = card.extra["sliderInteractive"] != "false"
    // Pure black card (study).
    CardShell(card, condensed = false, bg = Color.Black) {
        Column(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "Flashlight", style = cardText(18f, FontWeight.Bold),
                        maxLines = 1, softWrap = false
                    )
                    // Split Row: a layout spacer cannot collapse like
                    // the font space glyph did ("100%brightness").
                    if (card.isOn && supported && card.percent >= 0) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "${card.percent}%",
                                style = cardText(
                                    13f, FontWeight.Medium,
                                    Color.White.copy(alpha = 0.78f),
                                    tabular = true
                                ),
                                maxLines = 1, softWrap = false
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                "brightness",
                                style = cardText(
                                    13f, FontWeight.Medium,
                                    Color.White.copy(alpha = 0.78f)
                                ),
                                maxLines = 1, softWrap = false
                            )
                        }
                    } else {
                        Text(
                            card.subtitle,
                            style = cardText(
                                13f, FontWeight.Medium,
                                Color.White.copy(alpha = 0.78f)
                            ),
                            maxLines = 1, softWrap = false
                        )
                    }
                }
                // Scalloped power, #8F2C35 when on (study), 50dp.
                CircleButton(
                    Glyph.POWER, size = 44.dp, id = "torch_power",
                    bg = if (card.isOn) Tokens.FlashRed else Tokens.FlashSlate,
                    glyphSize = 22.dp
                ) { FlashlightSource.toggle(context) }
            }
            // v4.2.3 (FIX423-TORCH §2.1): 56dp touch zone, spacer
            // 18->2 keeps the visual track centre at 92dp exactly.
            Spacer(Modifier.height(2.dp))
            // Slider ends before the power button (reference).
            Box(Modifier.padding(end = 58.dp)) {
            if (sliderLive) {
                // Interactive while UNPROBED too: the drag runs the
                // route ladder; percent appears only once verified.
                WavySlider(
                    fraction = card.progress.coerceIn(0f, 1f),
                    active = card.isOn,
                    color = run {
                        val c by animateColorAsState(
                            if (card.isOn) Color(0xFFD6E9FF)
                            else Color.White.copy(alpha = 0.60f),
                            tween(240, easing = FastOutSlowIn),
                            label = "torchSliderColour"
                        )
                        c
                    },
                    wavePeriodMs = 1500,
                    amplitudeDp = 3.2f,
                    touchHeightDp = 44f,
                    flattenOnDrag = true,
                    sliderId = card.id,
                    onDragStart = { FlashlightSource.onSliderDragStart() },
                    onSeek = { FlashlightSource.setBrightness(context, it) },
                    onSeekFinished = {
                        FlashlightSource.onSliderDragEnd(context, it)
                    },
                    onGestureAbort = {
                        FlashlightSource.onSliderDragAbort(it)
                    }
                )
            } else {
                // Honest NONE (ladder proven dead): straight, dimmed,
                // non-moving slider at full — no pretend percent.
                WavySlider(
                    fraction = 1f,
                    active = false,
                    color = Color.White.copy(alpha = 0.35f),
                    trackColor = Color.White.copy(alpha = 0.35f),
                    wavePeriodMs = 1500,
                    amplitudeDp = 3.2f,
                    touchHeightDp = 44f,
                    sliderId = card.id,
                    onSeek = null
                )
            }
            }
        }
    }
}

// ---------------- Clock ----------------
/**
 * Pure-black clock card (study): grey label, scalloped trio
 * (pause/resume, lap/reset, close) + a plain circle "+1m".
 * Preview is a 00:04:59 timer; its buttons drive local state.
 */
@Composable
fun ClockCard(card: CardData, condensed: Boolean) {
    val context = LocalContext.current
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(card.id) {
        while (true) {
            delay(TickAlign.nextDelayMs(System.currentTimeMillis())); tick++
        }
    }
    // Preview local state: pause freezes, reset restarts the
    // 00:04:59 timer, +1m adds a minute — all visible.
    var previewPaused by remember(card.id) { mutableStateOf(false) }
    var previewFrozenMs by remember(card.id) { mutableLongStateOf(0L) }
    var previewExtraMs by remember(card.id) { mutableLongStateOf(0L) }
    var previewDeadlineMs by remember(card.id) { mutableLongStateOf(0L) }
    // Optimistic pause/resume/reset/+1 (FIX424-CLOCK §5.5):
    // digits react on tap, revert if Clock never confirms.
    var optPaused by remember(card.id) { mutableStateOf<Boolean?>(null) }
    var optBaseMs by remember(card.id) { mutableLongStateOf(0L) }
    var optSinceElapsed by remember(card.id) { mutableLongStateOf(0L) }
    var lastButtonTapAt by remember(card.id) { mutableLongStateOf(0L) }
    val actualPaused = card.extra["paused"] == "true"
    LaunchedEffect(actualPaused, card.extra["anchorElapsedMs"]) {
        if (optPaused != null && optPaused == actualPaused) {
            optPaused = null
        }
    }
    fun optimisticWatchdog(expectPaused: Boolean?, label: String) {
        Handler(Looper.getMainLooper()).postDelayed({
            val now = IslandState.state.value.cards
                .firstOrNull { it.id == card.id }
            val confirmed = now == null ||
                (expectPaused != null &&
                    (now.extra["paused"] == "true") == expectPaused) ||
                (expectPaused == null &&
                    now.extra["anchorElapsedMs"] !=
                    card.extra["anchorElapsedMs"])
            DiagLog.log(
                DiagLog.STATE,
                "clockButton label=$label confirmed=$confirmed"
            )
            if (!confirmed) {
                optPaused = null
                Toast.makeText(
                    context, "Couldn't control Clock — opening it",
                    Toast.LENGTH_SHORT
                ).show()
                fireContentIntent(context, card, "clock_confirm_fallback")
            }
        }, 1500)
    }
    fun previewRemainingMs(): Long {
        if (previewPaused) return previewFrozenMs.coerceAtLeast(0L)
        val anchor = card.extra["anchorElapsedMs"]?.toLongOrNull()
            ?: android.os.SystemClock.elapsedRealtime()
        val deadline = (if (previewDeadlineMs > 0L) {
            previewDeadlineMs
        } else anchor) + previewExtraMs
        return (deadline - android.os.SystemClock.elapsedRealtime())
            .coerceAtLeast(0L)
    }
    val displayTime = remember(
        card, tick, previewPaused, previewFrozenMs, previewExtraMs,
        previewDeadlineMs, optPaused, optBaseMs, optSinceElapsed
    ) {
        when {
            // Preview timer reads 00:04:59 (HH:MM:SS).
            card.isPreview -> ClockFormat.hms(
                previewRemainingMs() / 1000
            )
            optPaused != null -> {
                val isTimerCard = card.extra["kind"] == "timer"
                val ms = if (optPaused == true) optBaseMs else {
                    val delta = android.os.SystemClock.elapsedRealtime() -
                        optSinceElapsed
                    if (isTimerCard) optBaseMs - delta
                    else optBaseMs + delta
                }
                ElapsedAnchorLogic.formatClockCard(
                    ms.coerceAtLeast(0), isTimerCard
                )
            }
            else -> ElapsedAnchorLogic.formatClockCard(
                liveAnchorMs(card), card.extra["kind"] == "timer"
            )
        }
    }
    val isTimer = card.extra["kind"] == "timer"
    val kinds = card.actions.map {
        it to ActionMatch.classify(it.label, it.semanticAction)
    }
    fun actionOf(vararg kindsWanted: ActionMatch.Kind): CardAction? =
        kinds.firstOrNull { it.second in kindsWanted }?.first
    val pauseAction = actionOf(ActionMatch.Kind.PAUSE)
    val resumeAction = actionOf(ActionMatch.Kind.RESUME)
    val lap = actionOf(ActionMatch.Kind.LAP)
    val reset = actionOf(ActionMatch.Kind.RESET)
    val addMinute = actionOf(ActionMatch.Kind.ADD_MINUTE)
    val stop = actionOf(
        ActionMatch.Kind.STOP, ActionMatch.Kind.DISMISS, ActionMatch.Kind.DELETE
    )
    val paused = if (card.isPreview) previewPaused
        else optPaused ?: (card.extra["paused"] == "true" ||
            ClockTimeLogic.isPaused(kinds.map { it.second }))
    CardShell(card, condensed, bg = Color.Black) {
        // v4.2.24 one row (owner): time left, buttons right,
        // vertically centred — no empty bottom-left zone.
        Row(
            Modifier.fillMaxSize()
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
                // Body tap opens Clock (reference behaviour).
                Column(
                    Modifier.weight(1f).noRippleClick("clock_open") {
                        if (!card.isPreview) {
                            fireContentIntent(context, card, "clock_open")
                            IslandState.setExpanded(false)
                        }
                    }
                ) {
                    RollingTimeText(
                        text = if (isTimer) displayTime
                        else ClockFormat.normaliseHms(displayTime),
                        fontSize = 32f
                    )
                    Text(
                        card.labelText.ifBlank { card.subtitle },
                        style = cardText(
                            13f, FontWeight.SemiBold,
                            Color(ClockPillLogic.LABEL_GREY_ARGB)
                        ),
                        maxLines = 1, softWrap = false
                    )
                }
                Spacer(Modifier.width(12.dp))
                if (addMinute != null || card.isPreview) {
                    Box(
                        Modifier.size(44.dp).clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.08f))
                            .border(
                                1.dp, Color.White.copy(alpha = 0.25f),
                                CircleShape
                            )
                            .noRippleClick("clock_add_minute") {
                                if (card.isPreview) {
                                    if (previewPaused) {
                                        previewFrozenMs += 60_000L
                                    } else {
                                        previewExtraMs += 60_000L
                                    }
                                } else if (addMinute != null) {
                                    val nowMs = System.currentTimeMillis()
                                    if (nowMs - lastButtonTapAt >= 800) {
                                        lastButtonTapAt = nowMs
                                        optBaseMs = liveAnchorMs(card) +
                                            60_000L
                                        optSinceElapsed =
                                            android.os.SystemClock
                                                .elapsedRealtime()
                                        optPaused = paused
                                        if (fireAction(
                                                context, addMinute, card.id
                                            )
                                        ) {
                                            optimisticWatchdog(
                                                null, addMinute.label
                                            )
                                        } else optPaused = null
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "+1m",
                            style = cardText(
                                13f, FontWeight.Bold, tabular = true
                            ),
                            maxLines = 1, softWrap = false
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                }
                // Button only if the action matching the current
                // state is real (no dead/wrong-action button).
                val clockToggle = if (paused) resumeAction else pauseAction
                if (card.isPreview || PauseResumeLogic.visible(
                        paused, pauseAction != null, resumeAction != null
                    )
                ) {
                    CircleButton(
                        if (paused) Glyph.PLAY else Glyph.PAUSE,
                        size = 44.dp, bg = Color(0xFF2C3242),
                        glyphSize = 20.dp,
                        id = "clock_pause_resume"
                    ) {
                        if (card.isPreview) {
                            if (!previewPaused) {
                                previewFrozenMs = previewRemainingMs()
                                previewPaused = true
                            } else {
                                previewDeadlineMs =
                                    android.os.SystemClock
                                        .elapsedRealtime() +
                                        previewFrozenMs
                                previewExtraMs = 0L
                                previewPaused = false
                            }
                        } else if (clockToggle != null) {
                            val nowMs = System.currentTimeMillis()
                            if (nowMs - lastButtonTapAt >= 800) {
                                lastButtonTapAt = nowMs
                                val target = !paused
                                optBaseMs = liveAnchorMs(card)
                                optSinceElapsed =
                                    android.os.SystemClock.elapsedRealtime()
                                optPaused = target
                                if (fireAction(context, clockToggle, card.id)) {
                                    optimisticWatchdog(target, clockToggle.label)
                                } else {
                                    optPaused = null
                                    Toast.makeText(
                                        context,
                                        "Couldn't control Clock — opening it",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    fireContentIntent(
                                        context, card, "clock_confirm_fallback"
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                }
                // Flag ONLY for a real Lap action; Reset = stop glyph.
                if (lap != null) {
                    CircleButton(
                        Glyph.FLAG, size = 44.dp, bg = Color(0xFFD6E2FF),
                        tint = Color(0xFF0F1A2D), glyphSize = 20.dp,
                        id = "clock_lap"
                    ) { fireAction(context, lap, card.id) }
                    Spacer(Modifier.width(10.dp))
                } else if (reset != null || card.isPreview) {
                    CircleButton(
                        Glyph.STOP, size = 44.dp, bg = Color(0xFFD6E2FF),
                        tint = Color(0xFF0F1A2D), glyphSize = 20.dp,
                        id = "clock_reset"
                    ) {
                        if (card.isPreview) {
                            previewDeadlineMs =
                                android.os.SystemClock.elapsedRealtime() +
                                    ClockPillLogic.PREVIEW_TIMER_MS
                            previewExtraMs = 0L
                            previewPaused = false
                        } else if (reset != null) {
                            val nowMs = System.currentTimeMillis()
                            if (nowMs - lastButtonTapAt >= 800) {
                                lastButtonTapAt = nowMs
                                optBaseMs = 0L
                                optSinceElapsed =
                                    android.os.SystemClock.elapsedRealtime()
                                optPaused = paused
                                if (fireAction(context, reset, card.id)) {
                                    optimisticWatchdog(null, reset.label)
                                } else optPaused = null
                            }
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                }
                // X only when a real stop/dismiss action exists (or
                // preview). No pretend X.
                if (stop != null || card.isPreview) {
                    CircleButton(
                        Glyph.CLOSE, size = 44.dp, bg = Color(0xFF3A2830),
                        glyphSize = 19.dp, id = "clock_stop"
                    ) {
                        if (card.isPreview) {
                            IslandState.removeCard(card.id)
                        } else if (stop != null) {
                            fireActionConfirmed(context, card, stop)
                        }
                    }
                }
        }
    }
}

/**
 * Per-digit roll-DOWN (study §9): 240ms FastOutSlowIn, exiting
 * digit slides down h/2.5 fading out by 70%, entering from
 * -h/2.5 fading in from 20%. Card rows also get the REA pop
 * 0.978 -> 1.012 -> 1.0 over the same 240ms (not in the pill).
 * Count-up and count-down roll the same way (brand direction).
 */
@Composable
fun RollingTimeText(text: String, fontSize: Float = 38f, compact: Boolean = false) {
    val pop = remember { Animatable(1f) }
    var previousText by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(text) {
        val prev = previousText
        previousText = text
        if (!compact && prev != null && prev != text) {
            pop.snapTo(0.978f)
            pop.animateTo(1.012f, tween(140, easing = FastOutSlowIn))
            pop.animateTo(1f, tween(100, easing = FastOutSlowIn))
        }
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.graphicsLayer {
            scaleX = pop.value; scaleY = pop.value
        }
    ) {
        text.forEachIndexed { index, ch ->
            if (ch.isDigit()) {
                RollingDigit(ch, index, fontSize, compact)
            } else {
                Text(
                    ch.toString(),
                    style = cardText(fontSize, FontWeight.Bold, tabular = true)
                        .copy(letterSpacing = (-0.5).sp),
                    maxLines = 1, softWrap = false
                )
            }
        }
    }
}

@Composable
private fun RollingDigit(ch: Char, position: Int, fontSize: Float, compact: Boolean) {
    val progress = remember(position) { Animatable(1f) }
    var previous by remember(position) { mutableStateOf<Char?>(null) }
    var exiting by remember(position) { mutableStateOf<Char?>(null) }
    LaunchedEffect(ch) {
        val prev = previous
        previous = ch
        if (prev != null && prev != ch) {
            exiting = prev
            progress.snapTo(0f)
            progress.animateTo(
                1f, tween(AnimTokens.T_DIGIT_MS, easing = FastOutSlowIn)
            )
            exiting = null
        }
    }
    val p = progress.value
    val third = fontSize / 2.5f
    Box(Modifier.clipToBounds()) {
        // Exiting digit: slides down h/2.5, gone by 70% of the roll.
        exiting?.let { old ->
            val exitSlide = p
            val exitFade = 1f - (p / 0.70f).coerceIn(0f, 1f)
            Text(
                old.toString(),
                style = cardText(fontSize, FontWeight.Bold, tabular = true)
                    .copy(letterSpacing = (-0.5).sp),
                maxLines = 1, softWrap = false,
                modifier = Modifier
                    .offset(y = (exitSlide * third).dp)
                    .graphicsLayer { alpha = exitFade }
            )
        }
        // Entering digit: from -h/2.5, fades in from 20%.
        val enterFade = ((p - 0.20f) / 0.80f).coerceIn(0f, 1f)
        Text(
            ch.toString(),
            style = cardText(fontSize, FontWeight.Bold, tabular = true)
                .copy(letterSpacing = (-0.5).sp),
            maxLines = 1, softWrap = false,
            modifier = Modifier
                .offset(y = (-(1f - p) * third).dp)
                .graphicsLayer { alpha = enterFade }
        )
    }
}

/** Anchor-based displayed ms (FIX424-CLOCK §5.2). Falls back to
 *  the legacy chronometer derivation for cards without an anchor
 *  (previews). Never blank, never stuck at 00:00 while running. */
internal fun liveAnchorMs(card: CardData): Long {
    val anchorElapsed = card.extra["anchorElapsedMs"]?.toLongOrNull()
    if (anchorElapsed != null) {
        return ElapsedAnchorLogic.displayedMs(
            ElapsedAnchorLogic.Anchor(
                directionUp = card.extra["anchorUp"] != "false",
                anchorElapsedMs = anchorElapsed,
                paused = card.extra["paused"] == "true" ||
                    card.extra["ending"] == "true",
                frozenMs = card.extra["frozenMs"]?.toLongOrNull() ?: 0L,
                source = ElapsedAnchorLogic.Source.NONE
            ),
            android.os.SystemClock.elapsedRealtime()
        )
    }
    val text = ClockTimeLogic.display(
        isTimer = card.extra["kind"] == "timer",
        showChronometer = card.extra["showChronometer"] == "true",
        countDown = card.extra["countDown"] == "true",
        whenMs = card.extra["when"]?.toLongOrNull() ?: 0L,
        pausedElapsedMs = card.extra["pausedElapsedMs"]?.toLongOrNull() ?: 0L,
        fallbackText = card.timeText.ifBlank { card.title },
        nowWallMs = System.currentTimeMillis()
    )
    return ElapsedAnchorLogic.parseTimeMs(text) ?: 0L
}

/** Pill clock text: MM:SS under 1h, H:MM:SS over. */
internal fun liveClockText(card: CardData): String =
    ElapsedAnchorLogic.formatPill(liveAnchorMs(card))


// ---------------- Screen recording ----------------
/**
 * Screen-recording card v4.2.8: direct Pause/Resume + End from
 * the island (proven toolbar nodes), beautiful timer. No
 * Open-controls / reveal-hide (owner removed it).
 */
@Composable
fun ScreenRecordingCard(card: CardData, condensed: Boolean) {
    // v4.2.23 Dynamic Motion layout (owner video): compact black
    // card, red dot + time + label left, pause + stop circles
    // right. Real pause/end routes unchanged.
    var tick by remember(card.id) { mutableLongStateOf(0L) }
    LaunchedEffect(card.id) {
        while (true) {
            delay(TickAlign.nextDelayMs(System.currentTimeMillis())); tick++
        }
    }
    val paused = card.extra["paused"] == "true"
    val displayMs = remember(card, tick) {
        RecStateLogic.monotonic(
            card.extra["displayHighWaterMs"]?.toLongOrNull() ?: 0L,
            liveAnchorMs(card)
        )
    }
    val pendingVerb = card.extra["pendingVerb"] ?: ""
    fun onToggle() {
        if (card.isPreview) return
        RecordingControlHub.onControlTap(if (paused) "resume" else "pause")
    }
    fun onEnd() {
        if (card.isPreview) return
        RecordingControlHub.onControlTap("end")
    }
    CardShell(card, condensed) {
        Box(
            Modifier.fillMaxSize()
                .background(Color.Black)
                .border(
                    1.dp, Color.White.copy(alpha = 0.08f),
                    RoundedCornerShape(Tokens.CARD_RADIUS_DP.dp)
                )
        )
        Row(
            Modifier.fillMaxSize()
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PulsingDot(
                        Color(0xFFFF3B30), size = 7.dp,
                        periodMs = 1200, active = !paused
                    )
                    Spacer(Modifier.width(7.dp))
                    Box(
                        Modifier.graphicsLayer {
                            alpha = if (paused) 0.65f else 1f
                        }
                    ) {
                        RollingTimeText(
                            text = ElapsedAnchorLogic
                                .formatCard(displayMs),
                            fontSize = if (condensed) 17f else 19f
                        )
                    }
                    if (paused) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Paused",
                            style = cardText(
                                11f, FontWeight.SemiBold,
                                Color(0xFFFFC107)
                            ),
                            maxLines = 1, softWrap = false
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    "Screen Recording",
                    style = cardText(
                        13f, FontWeight.Medium,
                        Color.White.copy(alpha = 0.85f)
                    ),
                    maxLines = 1, softWrap = false
                )
            }
            val btn = if (condensed) 42.dp else 44.dp
            CircleButton(
                if (paused) Glyph.PLAY else Glyph.PAUSE,
                size = btn, bg = Color(0xFF2C3242),
                id = "recording_pause_resume"
            ) { onToggle() }
            Spacer(Modifier.width(10.dp))
            // Stop: red square in white ring (reference).
            val stopInteraction = remember { MutableInteractionSource() }
            Box(
                Modifier.size(btn)
                    .pressScale(stopInteraction)
                    .clip(CircleShape)
                    .background(Color.Black)
                    .border(2.dp, Color.White, CircleShape)
                    .noRippleClick("recording_end", stopInteraction) {
                        onEnd()
                    },
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier.size(if (condensed) 13.dp else 15.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(Color(0xFFFF3B30))
                )
            }
            if (pendingVerb.isNotEmpty()) {
                Spacer(Modifier.width(6.dp))
                Text(
                    "…",
                    style = cardText(
                        14f, FontWeight.Bold,
                        Color.White.copy(alpha = 0.7f)
                    )
                )
            }
        }
    }
}

// ---------------- Voice recording ----------------
@Composable
fun VoiceCard(card: CardData, condensed: Boolean) {
    val context = LocalContext.current
    // Reference copy (2026-12-15 frames): dark-brown gradient
    // #050505 -> #19110B -> #4B2D11, red dot + "Recording",
    // huge white digit-rolling timer, animated red (#FD3D55)
    // sparse-peak waveform full width below it. NO pause/stop
    // buttons. Timer ticks from the
    // elapsed anchor (paused/saved freeze), never waits for
    // the recorder app to repost.
    var tick by remember(card.id) { mutableLongStateOf(0L) }
    LaunchedEffect(card.id) {
        while (true) {
            delay(TickAlign.nextDelayMs(System.currentTimeMillis())); tick++
        }
    }
    val liveTime = remember(card, tick) {
        if (card.extra.containsKey("anchorElapsedMs")) {
            ElapsedAnchorLogic.formatCard(liveAnchorMs(card))
        } else {
            card.timeText.ifBlank { card.subtitle }.ifBlank { "00:00" }
        }
    }
    CardShell(card, condensed) {
        Box(
            Modifier.fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(Color(0xFF050505), Color(0xFF19110B), Color(0xFF4B2D11))
                    )
                )
                .border(
                    1.dp, Color.White.copy(alpha = 0.10f),
                    RoundedCornerShape(Tokens.CARD_RADIUS_DP.dp)
                )
        )
        Column(
            Modifier.fillMaxSize()
                .noRippleClick("voice_open") {
                    if (!card.isPreview) {
                        fireContentIntent(context, card, "voice_open")
                        IslandState.setExpanded(false)
                    }
                }
                .padding(
                    horizontal = if (condensed) 14.dp else 18.dp,
                    vertical = if (condensed) 8.dp else 12.dp
                )
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PulsingDot(
                    Color(0xFFFD3D55),
                    size = if (condensed) 6.dp else 7.dp,
                    periodMs = 1200, active = card.isOn
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    card.title,
                    style = cardText(
                        if (condensed) 11f else 13f,
                        FontWeight.SemiBold, Color(0xFFFD3D55)
                    ),
                    maxLines = 1, softWrap = false
                )
            }
            Spacer(Modifier.height(4.dp))
            // Huge timer, then the waveform full width below it
            // with sparse peaks (study 2026-12-15).
            val longTime = liveTime.length > 5
            RollingTimeText(
                text = liveTime,
                fontSize = when {
                    condensed && longTime -> 22f
                    condensed -> 26f
                    longTime -> 27f
                    else -> 32f
                },
                compact = condensed
            )
            Spacer(Modifier.height(if (condensed) 4.dp else 8.dp))
            RecordingWave(
                modifier = Modifier.fillMaxWidth(),
                active = card.isOn,
                heightDp = if (condensed) 22f else 28f
            )
        }
    }
}

// ---------------- Navigation ----------------
/**
 * Navigation card (FIX425-NAV-REFERENCE §2): 219dp #0C1017,
 * arrow disc + pin badge (large icon as-is primary), ETA subtitle,
 * clamped progress, Exit/reroute only with real actions.
 * Condensed 112dp header + progress. Tap body opens Maps.
 */
@Composable
fun NavigationCard(card: CardData, condensed: Boolean) {
    val context = LocalContext.current
    // Settings preview cycles built-in nav states (reference).
    val previewStates = remember {
        listOf(
            Triple(
                NavParseLogic.Maneuver.STRAIGHT,
                "350 m · Head west", "2 min · 350 m · Arrive 15:53"
            ),
            Triple(
                NavParseLogic.Maneuver.RIGHT,
                "200 m · Turn right onto MG Road",
                "6 min · 4.9 km · Arrive 12:12"
            ),
            Triple(
                NavParseLogic.Maneuver.ROUNDABOUT,
                "350 m · At the roundabout, take the 2nd exit",
                "6 min · 4.9 km · Arrive 12:12"
            ),
            Triple(
                NavParseLogic.Maneuver.UNKNOWN,
                "Rerouting…", "6 min · 4.9 km · Arrive 12:12"
            ),
            Triple(
                NavParseLogic.Maneuver.DESTINATION,
                "Arrived", ""
            )
        )
    }
    var previewIndex by remember(card.id) {
        mutableIntStateOf(2)
    }
    LaunchedEffect(card.isPreview) {
        if (!card.isPreview) return@LaunchedEffect
        while (true) {
            delay(2_500)
            previewIndex = (previewIndex + 1) % previewStates.size
        }
    }
    val maneuver = if (card.isPreview) {
        previewStates[previewIndex].first
    } else try {
        NavParseLogic.Maneuver.valueOf(
            card.extra["maneuver"] ?: "UNKNOWN"
        )
    } catch (e: Exception) { NavParseLogic.Maneuver.UNKNOWN }
    val phase = if (card.isPreview) {
        when (previewIndex) {
            3 -> NavParseLogic.Phase.REROUTING
            4 -> NavParseLogic.Phase.ARRIVED
            else -> NavParseLogic.Phase.GUIDING
        }
    } else try {
        NavParseLogic.Phase.valueOf(card.extra["phase"] ?: "GUIDING")
    } catch (e: Exception) { NavParseLogic.Phase.GUIDING }
    val rawTitle = if (card.isPreview) {
        previewStates[previewIndex].second
    } else card.title
    val subtitle = if (card.isPreview) {
        previewStates[previewIndex].third
    } else card.subtitle
    // Distance crossfade throttled to 1/s; instruction/manoeuvre
    // changes apply immediately. No shell motion on ticks.
    var shownTitle by remember(card.id) { mutableStateOf(rawTitle) }
    var lastTitleAt by remember(card.id) { mutableLongStateOf(0L) }
    val instructionKey = card.extra["instruction"] ?: rawTitle
    LaunchedEffect(rawTitle, instructionKey, maneuver) {
        val now = android.os.SystemClock.elapsedRealtime()
        val wait = 1_000L - (now - lastTitleAt)
        if (wait > 0 && shownTitle.isNotBlank()) delay(wait)
        shownTitle = rawTitle
        lastTitleAt = android.os.SystemClock.elapsedRealtime()
    }
    val exit = card.actions.firstOrNull {
        ActionMatch.classify(it.label, it.semanticAction) ==
            ActionMatch.Kind.EXIT
    }
    val reroute = card.actions.firstOrNull {
        ActionMatch.classify(it.label, it.semanticAction) ==
            ActionMatch.Kind.REROUTE
    }
    fun openMaps() {
        if (card.isPreview) {
            IslandState.removeCard(card.id)
            return
        }
        IslandState.setExpanded(false)
        Handler(Looper.getMainLooper()).postDelayed({
            val fired = fireContentIntent(context, card, "nav_open")
            DiagLog.log(
                DiagLog.STATE,
                "navDiag nav_open result=${if (fired) "fired" else "failed"}"
            )
        }, 220)
    }
    CardShell(card, condensed) {
        Box(
            Modifier.fillMaxSize()
                .background(Color(0xFF0C1017))
                .border(
                    1.dp, Color.White.copy(alpha = 0.08f),
                    RoundedCornerShape(Tokens.CARD_RADIUS_DP.dp)
                )
        )
        Column(
            Modifier.fillMaxSize().padding(
                horizontal = 18.dp,
                vertical = if (condensed) 12.dp else 14.dp
            )
        ) {
            Row(
                Modifier.height(if (condensed) 48.dp else 56.dp)
                    .noRippleClick("nav_open") { openMaps() },
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Left disc: arrow + pin badge; unknown = pin only.
                Box(
                    Modifier.size(if (condensed) 40.dp else 48.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        Modifier.fillMaxSize().clip(CircleShape)
                            .background(Color(0xFF131824))
                            .border(
                                1.dp,
                                Color(0xFF3B82F6).copy(alpha = 0.35f),
                                CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        val spin = remember { Animatable(0f) }
                        LaunchedEffect(phase) {
                            if (phase == NavParseLogic.Phase.REROUTING) {
                                spin.snapTo(0f)
                                spin.animateTo(
                                    360f,
                                    tween(600, easing = FastOutSlowIn)
                                )
                            }
                        }
                        Box(
                            Modifier.graphicsLayer {
                                rotationZ = spin.value
                            },
                            contentAlignment = Alignment.Center
                        ) {
                            when {
                                phase == NavParseLogic.Phase.REROUTING ->
                                    RerouteGlyph(
                                        Color.White,
                                        if (condensed) 24.dp else 28.dp
                                    )
                                card.artBitmap != null &&
                                    !card.isPreview -> Image(
                                    card.artBitmap.asImageBitmap(), null,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.size(
                                        if (condensed) 24.dp else 28.dp
                                    )
                                )
                                maneuver ==
                                    NavParseLogic.Maneuver.UNKNOWN ->
                                    GlyphIcon(
                                        Glyph.PIN, Color(0xFFEA4335),
                                        if (condensed) 22.dp else 26.dp
                                    )
                                else -> AnimatedContent(
                                    targetState = maneuver,
                                    transitionSpec = {
                                        (fadeIn(tween(240)) +
                                            scaleIn(
                                                tween(240),
                                                initialScale = 0.82f
                                            )).togetherWith(
                                            fadeOut(tween(160))
                                        )
                                    },
                                    label = "navManeuver"
                                ) { m ->
                                    ManeuverGlyph(
                                        m, Color.White,
                                        if (condensed) 24.dp else 28.dp
                                    )
                                }
                            }
                        }
                    }
                    if (maneuver != NavParseLogic.Maneuver.UNKNOWN ||
                        card.artBitmap != null
                    ) {
                        Box(
                            Modifier.align(Alignment.BottomEnd)
                                .size(16.dp).clip(CircleShape)
                                .background(Color.White),
                            contentAlignment = Alignment.Center
                        ) {
                            GlyphIcon(
                                Glyph.PIN, Color(0xFFEA4335), 11.dp
                            )
                        }
                    }
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    // True crossfade keyed on the text actually
                    // shown: old and new fade together, in sync.
                    // (The old alpha snap-dip fired on instruction
                    // change while the throttled title still showed
                    // the old text, then the text swapped at full
                    // opacity — a visible dip + snap.)
                    AnimatedContent(
                        targetState = shownTitle,
                        transitionSpec = {
                            fadeIn(
                                tween(220, easing = FastOutSlowIn)
                            ) togetherWith fadeOut(
                                tween(160, easing = FastOutSlowIn)
                            )
                        },
                        label = "navTitle"
                    ) { title ->
                        Text(
                            title,
                            style = cardText(
                                if (condensed) 16f else 17f,
                                FontWeight.SemiBold, tabular = true
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (subtitle.isNotBlank()) {
                        Text(
                            subtitle,
                            style = cardText(
                                if (condensed) 13f else 13.5f,
                                FontWeight.SemiBold,
                                Color.White.copy(alpha = 0.70f),
                                tabular = true
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (reroute != null && !condensed) {
                    Spacer(Modifier.width(12.dp))
                    Box(
                        Modifier.size(48.dp).clip(CircleShape)
                            .background(Color(0xFF131824))
                            .border(1.5.dp, Color(0xFF3B82F6), CircleShape)
                            .noRippleClick("nav_reroute") {
                                fireAction(context, reroute, card.id)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        RerouteGlyph(Color.White, 24.dp)
                    }
                }
            }
            val hasProgress = card.isPreview || card.progress >= 0f
            if (hasProgress) {
                Spacer(Modifier.height(if (condensed) 10.dp else 22.dp))
                val target = (if (card.isPreview) 0.4f
                else card.progress).coerceIn(0.08f, 0.98f)
                val navFraction by animateFloatAsState(
                    targetValue = target,
                    animationSpec = tween(600, easing = FastOutSlowIn),
                    label = "navProgress"
                )
                Box(
                    Modifier.fillMaxWidth()
                        .height(14.dp)
                        .graphicsLayer {
                            alpha = if (phase ==
                                NavParseLogic.Phase.REROUTING
                            ) 0.5f else 1f
                        }
                ) {
                    Box(
                        Modifier.fillMaxWidth()
                            .height(if (condensed) 5.dp else 6.dp)
                            .align(Alignment.CenterStart)
                            .clip(RoundedCornerShape(50))
                            .background(Color(0xFF1E2735))
                    ) {
                        Box(
                            Modifier.fillMaxWidth(navFraction)
                                .height(if (condensed) 5.dp else 6.dp)
                                .clip(RoundedCornerShape(50))
                                .background(Color(0xFF3B82F6))
                        )
                    }
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        Box(
                            Modifier.offset(
                                x = (maxWidth - 14.dp) * navFraction
                            )
                                .size(14.dp).clip(CircleShape)
                                .background(Color(0xFF64B5F6))
                                .border(2.dp, Color.White, CircleShape)
                        )
                    }
                }
            }
            if (!condensed && (exit != null || card.isPreview)) {
                Spacer(Modifier.weight(1f))
                PillActionButton(
                    "Exit navigation", Modifier.fillMaxWidth()
                        .border(
                            1.dp, Color.White.copy(alpha = 0.12f),
                            RoundedCornerShape(50)
                        ),
                    glyph = Glyph.CLOSE, id = "nav_exit", height = 48.dp,
                    bg = Color(0xFF161D2B)
                ) {
                    if (card.isPreview) {
                        IslandState.removeCard(card.id)
                    } else if (exit != null) {
                        val sent = fireAction(context, exit, card.id)
                        IslandState.setExpanded(false)
                        // Removal event is the truth; never remove
                        // locally. Log if Maps does not end.
                        Handler(Looper.getMainLooper()).postDelayed({
                            val still = IslandState.state.value.cards
                                .any { it.id == card.id }
                            DiagLog.log(
                                DiagLog.STATE,
                                "navDiag exit-tap sent=$sent " +
                                    "stillPresent=$still"
                            )
                        }, 5_000)
                    }
                }
                Spacer(Modifier.height(2.dp))
            }
        }
    }
}

// ---------------- Progress (upload / download) ----------------
/**
 * 166dp brown-gradient card (study): app icon 50dp circle left,
 * title + MB/ETA subtitle, bar #37A8FE with end dot, curly ring
 * 54dp right with end dot; complete = green check #00C677.
 * No percent text anywhere (pill or card).
 */
@Composable
fun ProgressCard(card: CardData, condensed: Boolean) {
    val complete = ProgressAnimLogic.isComplete(card.percent)
    val failed = card.extra["failed"] == "true"
    val barFraction by animateFloatAsState(
        targetValue = (if (card.progress >= 0f) card.progress else 0.3f)
            .coerceIn(0f, 1f),
        animationSpec = tween(600, easing = FastOutSlowIn),
        label = "progressBar"
    )
    val ringColour = if (failed) Color(0xFFFF2D55)
        else Tokens.ProgressCyan
    CardShell(card, condensed) {
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    listOf(
                        Color(0xFF050505), Color(0xFF19110B),
                        Color(0xFF4B2D11)
                    )
                )
            )
        )
        Row(
            Modifier.fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // App icon, 50dp circle.
            if (card.iconBitmap != null) {
                Image(
                    card.iconBitmap.asImageBitmap(), null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(44.dp).clip(CircleShape)
                )
            } else {
                Box(
                    Modifier.size(44.dp).clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.10f)),
                    contentAlignment = Alignment.Center
                ) { GlyphIcon(Glyph.DOWNLOAD, Color.White, 22.dp) }
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    card.title, style = cardText(15f, FontWeight.Bold),
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                val subtitleText = when {
                    failed -> "Failed"
                    complete -> card.subtitle.ifBlank { "Complete" }
                    else -> card.subtitle
                }
                if (subtitleText.isNotBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        subtitleText,
                        style = cardText(
                            12f, FontWeight.Medium,
                            Color.White.copy(alpha = 0.75f),
                            tabular = true
                        ),
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(10.dp))
                // Bar with end dot riding the front.
                Box(
                    Modifier.fillMaxWidth().height(10.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Box(
                        Modifier.fillMaxWidth().height(3.5.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color.White.copy(alpha = 0.16f))
                    ) {
                        Box(
                            Modifier.fillMaxWidth(barFraction)
                                .height(3.5.dp)
                                .clip(RoundedCornerShape(50))
                                .background(ringColour)
                        )
                    }
                    if (!complete && barFraction > 0f) {
                        BoxWithConstraints(Modifier.fillMaxSize()) {
                            Box(
                                Modifier.offset(
                                    x = (maxWidth - 10.dp) * barFraction
                                ).size(10.dp).clip(CircleShape)
                                    .background(ringColour)
                                    .border(2.dp, Color.White, CircleShape)
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.width(14.dp))
            // Ring 54dp + end dot; green check when complete.
            Box(contentAlignment = Alignment.Center) {
                CurlyRing(
                    progress = card.progress,
                    size = 48.dp,
                    strokeDp = 2.8f,
                    active = card.percent in 0..99,
                    color = ringColour,
                    endDot = true
                )
                when {
                    failed -> GlyphIcon(
                        Glyph.CLOSE, Color(0xFFFF2D55), 20.dp
                    )
                    complete -> AnimatedGlyphIcon(
                        Glyph.CHECK, Tokens.ProgressCheck, 24.dp,
                        animateIn = true
                    )
                }
            }
        }
    }
}

// ---------------- App uninstall (live alert) ----------------
@Composable
fun UninstallCard(card: CardData, condensed: Boolean) {
    CardShell(card, condensed, bg = Color.Black) {
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    listOf(
                        Color(0xFF1C0606), Color(0xFF120404),
                        Color(0xFF050505)
                    )
                )
            )
        )
        Row(
            Modifier.fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            UninstallTrashIcon(sizeDp = if (condensed) 46 else 54)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    card.title,
                    style = cardText(17f, FontWeight.Bold),
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    "Uninstalled",
                    style = cardText(
                        13.5f, FontWeight.Medium,
                        Color(0xFFFF8A80)
                    ),
                    maxLines = 1
                )
            }
        }
    }
}

// ---------------- Sports / cricket ----------------
/**
 * Two-column rebuild (study): team columns with flags split by a
 * divider, lead left-aligned in a 31dp row, 40dp button with a
 * blue border. Condensed keeps flag + score + LIVE.
 */
@Composable
fun SportsCard(card: CardData, condensed: Boolean) {
    val e = card.extra
    CardShell(card, condensed) {
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(listOf(Color(0xFF071728), Color(0xFF02060D)))
            )
        )
        if (condensed) {
            Row(
                Modifier.fillMaxSize().padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FlagCircle(e["flag1"] ?: "", 36.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    RollingTimeText(
                        text = e["score"] ?: card.title, fontSize = 22f
                    )
                    Text(
                        "${e["team1"] ?: ""} vs ${e["team2"] ?: ""}",
                        style = cardText(12.5f, FontWeight.Medium, Color.White.copy(alpha = 0.7f))
                    )
                }
                LiveChip(e["status"] ?: "LIVE")
            }
            return@CardShell
        }
        Column(
            Modifier.fillMaxSize()
                .padding(horizontal = 18.dp, vertical = 12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlyphIcon(Glyph.TROPHY, Color(0xFFF5B301), 17.dp)
                Spacer(Modifier.width(7.dp))
                Text(
                    e["league"] ?: card.title,
                    style = cardText(12f, FontWeight.Bold),
                    modifier = Modifier.weight(1f), maxLines = 1
                )
                LiveChip(e["status"] ?: "LIVE")
                if (!e["session"].isNullOrBlank()) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        e["session"]!!,
                        style = cardText(11f, FontWeight.Medium, Color.White.copy(alpha = 0.8f))
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            // Two team columns, flags, centre divider.
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    FlagCircle(e["flag1"] ?: "", 36.dp)
                    Spacer(Modifier.height(5.dp))
                    Text(
                        e["team1"] ?: "",
                        style = cardText(13f, FontWeight.Bold),
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    RollingTimeText(
                        text = e["score"] ?: "", fontSize = 24f
                    )
                    Text(
                        e["overs"] ?: "",
                        style = cardText(
                            11f, FontWeight.Medium,
                            Color.White.copy(alpha = 0.75f),
                            tabular = true
                        ),
                        maxLines = 1
                    )
                }
                Box(
                    Modifier.width(1.dp).height(84.dp)
                        .background(Color.White.copy(alpha = 0.14f))
                )
                Column(
                    Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    FlagCircle(e["flag2"] ?: "", 36.dp)
                    Spacer(Modifier.height(5.dp))
                    Text(
                        e["team2"] ?: "",
                        style = cardText(13f, FontWeight.Bold),
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    RollingTimeText(
                        text = e["score2"] ?: "", fontSize = 24f
                    )
                    Text(
                        e["session"] ?: "",
                        style = cardText(
                            11f, FontWeight.Medium,
                            Color.White.copy(alpha = 0.75f)
                        ),
                        maxLines = 1
                    )
                }
            }
            if (!e["lead"].isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                // Lead, left-aligned, 31dp row.
                Box(
                    Modifier.fillMaxWidth().height(31.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Tokens.CricketPanel)
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Text(
                        e["lead"]!!,
                        style = cardText(
                            13f, FontWeight.SemiBold,
                            Tokens.CricketAccent
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Start
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            // BATTERS / BOWLER two columns.
            Row(Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1.3f)) {
                    Text(
                        "BATTERS",
                        style = cardText(10f, FontWeight.Bold, Color.White.copy(alpha = 0.55f))
                    )
                    Spacer(Modifier.height(3.dp))
                    (e["batters"] ?: "").lines()
                        .filter { it.isNotBlank() }.take(2).forEach {
                            Text(
                                it,
                                style = cardText(
                                    12.5f, FontWeight.Medium,
                                    tabular = true
                                ),
                                maxLines = 1
                            )
                        }
                }
                Box(
                    Modifier.width(1.dp).height(48.dp)
                        .background(Color.White.copy(alpha = 0.12f))
                )
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        "BOWLER",
                        style = cardText(10f, FontWeight.Bold, Color.White.copy(alpha = 0.55f))
                    )
                    Spacer(Modifier.height(3.dp))
                    (e["bowler"] ?: "").lines()
                        .filter { it.isNotBlank() }.take(2).forEach {
                            Text(
                                it,
                                style = cardText(
                                    12.5f, FontWeight.Medium,
                                    tabular = true
                                ),
                                maxLines = 1
                            )
                        }
                }
            }
            val timeline = (e["timeline"] ?: "").split("|")
                .filter { it.isNotBlank() }
            if (timeline.size > 1) {
                Spacer(Modifier.height(8.dp))
                val pos = (e["timelinePos"]?.toIntOrNull() ?: 0)
                    .coerceIn(0, timeline.lastIndex)
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    timeline.forEachIndexed { i, label ->
                        Text(
                            label,
                            style = cardText(
                                10.5f,
                                if (i == pos) FontWeight.Bold
                                else FontWeight.Medium,
                                if (i == pos) Color.White
                                else Color.White.copy(alpha = 0.55f)
                            )
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Canvas(Modifier.fillMaxWidth().height(14.dp)) {
                    val step = size.width / (timeline.size - 1)
                    drawLine(
                        Color.White.copy(alpha = 0.25f),
                        Offset(6.dp.toPx(), size.height / 2),
                        Offset(size.width - 6.dp.toPx(), size.height / 2),
                        strokeWidth = 2.5.dp.toPx(),
                        cap = androidx.compose.ui.graphics.StrokeCap.Round
                    )
                    drawLine(
                        Color(0xFF168BFF),
                        Offset(6.dp.toPx(), size.height / 2),
                        Offset(6.dp.toPx() + step * pos, size.height / 2),
                        strokeWidth = 2.5.dp.toPx(),
                        cap = androidx.compose.ui.graphics.StrokeCap.Round
                    )
                    timeline.indices.forEach { i ->
                        val cx = 6.dp.toPx() + step * i
                        if (i == pos) {
                            drawCircle(Color.White, 5.5.dp.toPx(), Offset(cx, size.height / 2))
                            drawCircle(Color(0xFF168BFF), 3.5.dp.toPx(), Offset(cx, size.height / 2))
                        } else {
                            drawCircle(
                                Color.White.copy(alpha = 0.5f), 3.5.dp.toPx(),
                                Offset(cx, size.height / 2),
                                style = androidx.compose.ui.graphics.drawscope.Stroke(1.6.dp.toPx())
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            val sportsContext = LocalContext.current
            // 40dp button, blue border.
            PillActionButton(
                "Open match",
                Modifier.fillMaxWidth().border(
                    1.5.dp, Color(0xFF168BFF), RoundedCornerShape(50)
                ),
                glyph = Glyph.NORTH_EAST, id = "sports_open",
                height = 40.dp, bg = Color(0xFF0A1A30)
            ) {
                if (card.isPreview) IslandState.setExpanded(false)
                else {
                    fireContentIntent(sportsContext, card, "sports_open")
                    IslandState.setExpanded(false)
                }
            }
        }
    }
}

@Composable
private fun LiveChip(status: String) {
    Row(
        Modifier.clip(RoundedCornerShape(50))
            .background(Color(0xFF168BFF).copy(alpha = 0.20f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PulsingDot(Tokens.CricketAccent, size = 6.dp, periodMs = 1600)
        Spacer(Modifier.width(5.dp))
        Text(status, style = cardText(10.5f, FontWeight.Bold, Tokens.CricketAccent))
    }
}

@Composable
private fun FlagCircle(code: String, size: androidx.compose.ui.unit.Dp) {
    Box(
        Modifier.size(size).clip(CircleShape)
            .background(Brush.verticalGradient(flagColors(code))),
        contentAlignment = Alignment.Center
    ) {
        Text(
            code.uppercase().take(3), color = Color.White,
            fontFamily = IslandFont,
            fontSize = if (code.length > 2) 11.sp else 13.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

// ---------------- Volume / Brightness ----------------
@Composable
fun VolumeCard(card: CardData) {
    val context = LocalContext.current
    val ringer = card.extra["ringer"]?.toIntOrNull() ?: 2
    val accentTarget = when (ringer) {
        android.media.AudioManager.RINGER_MODE_VIBRATE -> Tokens.VibrateAmber
        android.media.AudioManager.RINGER_MODE_SILENT -> Tokens.SilentRed
        else -> Tokens.SoundBlue
    }
    // Mode recolour: slider + cluster tween together 240ms (§8).
    val accent by animateColorAsState(
        accentTarget, tween(240, easing = FastOutSlowIn), label = "volumeAccent"
    )
    CardShell(card, condensed = false) {
        Column(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Volume", style = cardText(17f, FontWeight.Bold))
                    Text(
                        card.subtitle,
                        style = cardText(13.5f, FontWeight.Medium, Color.White.copy(alpha = 0.78f), tabular = true)
                    )
                }
                Row(
                    Modifier.clip(RoundedCornerShape(50))
                        .background(Color(0xFF1A2230)).padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val silentCapable = Build.VERSION.SDK_INT < 35 ||
                        ShizukuHelper.isReady()
                    ClusterButton(
                        Glyph.SILENT,
                        ringer == android.media.AudioManager.RINGER_MODE_SILENT,
                        Tokens.SilentRed,
                        enabled = silentCapable,
                        id = "volume_silent"
                    ) {
                        VolumeSource.setRingerMode(context, android.media.AudioManager.RINGER_MODE_SILENT)
                        refreshVolumeLater(context)
                    }
                    ClusterButton(
                        Glyph.VIBRATE,
                        ringer == android.media.AudioManager.RINGER_MODE_VIBRATE,
                        Tokens.VibrateAmber
                    ) {
                        VolumeSource.setRingerMode(context, android.media.AudioManager.RINGER_MODE_VIBRATE)
                        refreshVolumeLater(context)
                    }
                    ClusterButton(
                        Glyph.VOLUME,
                        ringer == android.media.AudioManager.RINGER_MODE_NORMAL,
                        Tokens.SoundBlue
                    ) {
                        VolumeSource.setRingerMode(context, android.media.AudioManager.RINGER_MODE_NORMAL)
                        refreshVolumeLater(context)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            WavySlider(
                fraction = card.progress.coerceIn(0f, 1f),
                active = false,
                color = accent,
                sliderId = card.id,
                onSeek = { f ->
                    VolumeSource.setPercent(context, (f * 100).toInt())
                    IslandState.upsertCard(VolumeSource.card(context))
                }
            )
        }
    }
}

@Composable
private fun ClusterButton(
    glyph: Glyph, selected: Boolean, accent: Color,
    enabled: Boolean = true, id: String = "",
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val clusterBg by animateColorAsState(
        targetValue = if (selected) accent else Color(0xFF1C2534),
        animationSpec = tween(240, easing = FastOutSlowIn),
        label = "clusterBg"
    )
    Box(
        Modifier.size(36.dp).clip(CircleShape)
            .background(clusterBg)
            .then(
                if (enabled) Modifier.noRippleClick(
                    id.ifBlank { "cluster_${glyph.name}" }
                ) { onClick() }
                else Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    DiagLog.log(
                        DiagLog.STATE,
                        "button tap id=${id.ifBlank { glyph.name }} disabled-capability"
                    )
                    Toast.makeText(
                        context, "Needs Shizuku for this", Toast.LENGTH_SHORT
                    ).show()
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        AnimatedGlyphIcon(
            glyph,
            if (enabled) Color.White else Color.White.copy(alpha = 0.35f),
            17.dp
        )
    }
}

private fun refreshVolumeLater(context: Context) {
    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
        if (IslandState.state.value.sheet == CardType.VOLUME) {
            IslandState.upsertCard(VolumeSource.card(context))
        }
    }, 350)
}

@Composable
fun BrightnessCard(card: CardData) {
    val context = LocalContext.current
    val canWrite = android.provider.Settings.System.canWrite(context) ||
        ShizukuHelper.isReady()
    CardShell(card, condensed = false) {
        Column(Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Brightness", style = cardText(17f, FontWeight.Bold))
                    Text(
                        if (!canWrite) "Needs permission in Settings"
                        else if (card.isOn) "Adaptive brightness"
                        else "Manual brightness",
                        style = cardText(13.5f, FontWeight.Medium, Color.White.copy(alpha = 0.78f))
                    )
                }
                Row(
                    Modifier.clip(RoundedCornerShape(50))
                        .background(Color(0xFF1A2230)).padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ClusterButton(
                        Glyph.BRIGHTNESS, !card.isOn, Tokens.SoundBlue,
                        enabled = canWrite, id = "brightness_manual"
                    ) {
                        BrightnessSource.setAdaptive(context, false)
                        IslandState.upsertCard(BrightnessSource.card(context))
                    }
                    ClusterButton(
                        Glyph.BRIGHTNESS_AUTO, card.isOn, Tokens.SoundBlue,
                        enabled = canWrite, id = "brightness_auto"
                    ) {
                        BrightnessSource.setAdaptive(context, true)
                        IslandState.upsertCard(BrightnessSource.card(context))
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            WavySlider(
                fraction = card.progress.coerceIn(0f, 1f),
                active = false,
                color = if (canWrite) Tokens.SoundBlue
                    else Color.White.copy(alpha = 0.35f),
                onSeek = if (canWrite) { f ->
                    BrightnessSource.setPercent(context, (f * 100).toInt())
                    IslandState.upsertCard(BrightnessSource.card(context))
                } else null
            )
        }
    }
}

// ---------------- Gravl rest timer ----------------
/**
 * Pure-black rest card (study): lime hourglass disc, big live
 * countdown (00:45 preview), "Rest time" label, lime progress
 * bar. Tap opens the source app (preview: collapse to pill).
 */
@Composable
fun RestTimerCard(card: CardData, condensed: Boolean) {
    val context = LocalContext.current
    var tick by remember(card.id) { mutableLongStateOf(0L) }
    LaunchedEffect(card.id) {
        while (true) {
            delay(TickAlign.nextDelayMs(System.currentTimeMillis())); tick++
        }
    }
    val remainingMs = remember(card, tick) { liveAnchorMs(card) }
    val totalMs = card.extra["totalMs"]?.toLongOrNull()
        ?: (RestTimerLogic.PREVIEW_SECONDS * 1000)
    val fraction = if (totalMs > 0) {
        (remainingMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
    } else 0f
    CardShell(card, condensed, bg = Color.Black) {
        Row(
            Modifier.fillMaxSize()
                .padding(horizontal = 18.dp, vertical = 12.dp)
                .noRippleClick("gravl_rest_open") {
                    if (card.isPreview) {
                        IslandState.setExpanded(false)
                    } else {
                        fireContentIntent(context, card, "gravl_rest_open")
                        IslandState.setExpanded(false)
                    }
                },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(if (condensed) 42.dp else 48.dp)
                    .clip(CircleShape)
                    .background(Tokens.WorkoutLime.copy(alpha = 0.16f))
                    .border(
                        1.5.dp, Tokens.WorkoutLime.copy(alpha = 0.55f),
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                GlyphIcon(
                    Glyph.HOURGLASS, Tokens.WorkoutLime,
                    if (condensed) 22.dp else 26.dp
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                RollingTimeText(
                    text = RestTimerLogic.format(remainingMs),
                    fontSize = if (condensed) 26f else 32f
                )
                Text(
                    card.labelText.ifBlank { RestTimerLogic.LABEL },
                    style = cardText(
                        13f, FontWeight.SemiBold, Tokens.WorkoutLime
                    ),
                    maxLines = 1, softWrap = false
                )
                if (!condensed) {
                    Spacer(Modifier.height(8.dp))
                    Box(
                        Modifier.fillMaxWidth().height(4.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color.White.copy(alpha = 0.14f))
                    ) {
                        Box(
                            Modifier.fillMaxWidth(fraction).height(4.dp)
                                .clip(RoundedCornerShape(50))
                                .background(Tokens.WorkoutLime)
                        )
                    }
                }
            }
        }
    }
}

// ---------------- Notification + inline reply ----------------
// ---------------- Message / generic / call ----------------
/**
 * Pure-black message + call card (FIX425-MESSAGE-CALL §3-§6,
 * pure black per study 2026-12-15).
 * Real photo avatar + app badge, no chip row, full-width bubble,
 * dynamic height, real actions only. Call states incoming /
 * outgoing / ongoing / screening with live duration.
 */
private class NotifOption(
    val label: String,
    val glyph: Glyph?,
    val danger: Boolean = false,
    val archive: Boolean = false,
    val onClick: () -> Unit
)

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun NotificationCard(cardIn: CardData, condensed: Boolean) {
    val context = LocalContext.current
    // Preview cycle for owner QA without real calls/messages.
    var previewIndex by remember(cardIn.id) { mutableIntStateOf(0) }
    LaunchedEffect(cardIn.isPreview) {
        if (!cardIn.isPreview ||
            cardIn.extra["previewCycle"] != "true"
        ) return@LaunchedEffect
        while (true) {
            delay(2_800)
            previewIndex = (previewIndex + 1) % 8
        }
    }
    val card = if (cardIn.isPreview &&
        cardIn.extra["previewCycle"] == "true"
    ) {
        when (previewIndex) {
            1 -> cardIn.copy(
                title = "Family", subtitle = "Bhaiya: haan, aa raha hu",
                body = "", extra = cardIn.extra + mapOf(
                    "msgCount" to "3",
                    "msgLines" to "Mummy: khana kha liya?\n" +
                        "Bhaiya: haan, aa raha hu",
                    "call" to "false"
                )
            )
            2 -> cardIn.copy(
                title = "Sam Beckman", subtitle = "",
                extra = cardIn.extra + mapOf(
                    "call" to "true", "callState" to "incoming",
                    "msgCount" to "0", "msgLines" to ""
                )
            )
            3 -> cardIn.copy(
                title = "Sam Beckman", subtitle = "Calling…",
                extra = cardIn.extra + mapOf(
                    "call" to "true", "callState" to "outgoing",
                    "msgCount" to "0", "msgLines" to ""
                )
            )
            4 -> cardIn.copy(
                title = "Sam Beckman", subtitle = "",
                extra = cardIn.extra + mapOf(
                    "call" to "true", "callState" to "ongoing",
                    "callStartElapsedMs" to
                        (android.os.SystemClock.elapsedRealtime() - 267_000)
                            .toString(),
                    "msgCount" to "0", "msgLines" to ""
                )
            )
            5 -> cardIn.copy(
                // Group with reply: both rows, 260dp cap.
                title = "Family", subtitle = "",
                body = "",
                extra = cardIn.extra + mapOf(
                    "msgCount" to "7",
                    "msgLines" to "Mummy: khana kha liya beta, " +
                        "ghar kab aa raha hai tu\n" +
                        "Bhaiya: haan, aa raha hu, thodi der me " +
                        "pahunch jaunga pakka",
                    "call" to "false"
                )
            )
            6 -> cardIn.copy(
                // Business, actions only: consistent action row,
                // no fake reply field.
                title = "Store Updates",
                subtitle = "Your order is out for delivery",
                body = "Your order is out for delivery and will " +
                    "arrive today. Track it in the app.",
                actions = listOf(CardAction("read", "Mark as read")),
                extra = cardIn.extra + mapOf(
                    "msgCount" to "1", "msgLines" to "",
                    "call" to "false"
                )
            )
            7 -> cardIn.copy(
                // Long bubble, both rows: bubble caps, bar full.
                title = "Sam Beckman",
                subtitle = "",
                body = "This is a very long message that keeps " +
                    "going and going so the bubble must cap at two " +
                    "lines while the reply bar stays full height " +
                    "and never clips to a sliver again.",
                extra = cardIn.extra + mapOf(
                    "msgCount" to "1", "msgLines" to "",
                    "call" to "false"
                )
            )
            else -> cardIn
        }
    } else cardIn

    val isCall = card.extra["call"] == "true"
    val rawCallState = card.extra["callState"] ?: "ongoing"
    val accent = card.accent
    val accentLight = accentLightOf(accent)
    // One layout plan for height + render (FIX426-A §4.1).
    val selection = replySelectionFor(card)
    val plan = replyPlanFor(card, condensed)
    val replyAction = selection.replyIndex?.let { card.actions[it] }
    val otherActions = selection.secondaryIndices.map { card.actions[it] }
    fun actionOf(kind: ActionMatch.Kind): CardAction? =
        card.actions.firstOrNull {
            ActionMatch.classify(it.label, it.semanticAction, it.iconName) ==
                kind
        }
    val callUi by CallControlHub.state.collectAsState()
    // Optimistic call state (answer -> ongoing, end -> ending)
    // shows instantly; system repost confirms or failure reverts.
    val callState = if (isCall &&
        callUi.optimisticCardId == card.id &&
        callUi.optimisticCallState != null
    ) {
        callUi.optimisticCallState!!
    } else {
        rawCallState
    }
    // 30s time tick + 500ms call duration tick.
    var tick by remember(card.id) { mutableLongStateOf(0L) }
    LaunchedEffect(card.id, isCall, callState) {
        while (true) {
            delay(
                if (isCall) {
                    TickAlign.nextDelayMs(System.currentTimeMillis())
                } else 30_000
            )
            tick++
        }
    }
    // Gate and display share one event clock (FIX426-A §5.2).
    val eventMs = card.extra["eventTimeMs"]?.toLongOrNull()
        ?.takeIf { it > 0 }
        ?: card.extra["whenMs"]?.toLongOrNull()?.takeIf { it > 0 }
        ?: card.extra["postTime"]?.toLongOrNull() ?: 0L
    val timeLabel = remember(eventMs, tick) {
        MessageCallLogic.timeLabel(eventMs, System.currentTimeMillis())
    }
    val msgCount = card.extra["msgCount"]?.toIntOrNull() ?: 0
    val meta = when {
        isCall -> when (callState) {
            "ending" -> "Ending…"
            "incoming" -> "Incoming call · ${card.appName}"
            "screening" -> "Screening call · ${card.appName}"
            "outgoing" -> card.subtitle.ifBlank { "Calling…" }
            else -> card.appName +
                (if (callUi.routeLabel.isNotBlank()) {
                    " · ${callUi.routeLabel}"
                } else "") +
                (if (callUi.companionHolding) " · On hold" else "") +
                (if (callUi.micMuted) " · Muted" else "")
        }
        msgCount >= 2 ->
            "${card.appName} · $msgCount new · $timeLabel"
        else -> "${card.appName} · $timeLabel"
    }
    fun openApp() {
        if (card.isPreview) IslandState.setExpanded(false)
        else {
            fireContentIntent(context, card, "notif_open")
            IslandState.setExpanded(false)
        }
    }
    // v4.2.25: clean card, long-press reveals actions.
    val uiState by IslandState.state.collectAsState()
    val actionsRevealed = card.id in uiState.actionsRevealedIds
    val hasNotifActions = !isCall &&
        (otherActions.isNotEmpty() || replyAction != null)
    fun revealActions() {
        if (!hasNotifActions) return
        Actions.haptic(context)
        IslandState.setActionsRevealed(card.id, true)
    }
    fun cardTap() {
        // Tap elsewhere collapses revealed options first.
        if (actionsRevealed) {
            IslandState.setActionsRevealed(card.id, false)
        } else openApp()
    }

    // Pure black shell (study): no tint/glow gradient.
    Box(
        Modifier.fillMaxWidth()
            .height(cardHeightDp(card, condensed).dp)
            .clip(RoundedCornerShape(Tokens.CARD_RADIUS_DP.dp))
            .background(Color.Black)
            .border(
                1.dp, Color.White.copy(alpha = 0.09f),
                RoundedCornerShape(Tokens.CARD_RADIUS_DP.dp)
            )
    ) {
        if (condensed) {
            Row(
                Modifier.fillMaxSize()
                    .padding(horizontal = 14.dp, vertical = 8.dp)
                    .noRippleClick("notif_open") { openApp() },
                verticalAlignment = Alignment.CenterVertically
            ) {
                AvatarBadge(card, 36.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        card.title,
                        style = cardText(15f, FontWeight.Bold),
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    val preview = when {
                        isCall && callState == "ongoing" -> {
                            val anchor = card.extra["callStartElapsedMs"]
                                ?.toLongOrNull()
                                ?: android.os.SystemClock.elapsedRealtime()
                            ElapsedAnchorLogic.formatCard(
                                (android.os.SystemClock.elapsedRealtime() -
                                    anchor).coerceAtLeast(0)
                            ) + (if (callUi.micMuted) " · Muted" else "") +
                                (if (callUi.companionHolding) {
                                    " · On hold"
                                } else "")
                        }
                        isCall -> meta
                        else -> card.body.ifBlank { card.subtitle }
                    }
                    if (preview.isNotBlank()) {
                        Text(
                            preview,
                            style = cardText(
                                13f, FontWeight.Medium,
                                Color.White.copy(alpha = 0.80f)
                            ),
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Text(
                    timeLabel,
                    style = cardText(
                        11.5f, FontWeight.Medium,
                        Color.White.copy(alpha = 0.55f), tabular = true
                    )
                )
            }
            return@Box
        }

        Column(
            Modifier.fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            // Header: avatar + name/meta, ghost chevron top-right.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f)
                        .combinedClickable(
                            onClick = { cardTap() },
                            onLongClick = { revealActions() }
                        ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AvatarBadge(
                        card,
                        size = when {
                            isCall && callState == "incoming" -> 52.dp
                            isCall && callState == "ongoing" -> 52.dp
                            isCall -> 48.dp
                            else -> 44.dp
                        },
                        pulseRing = isCall && callState == "incoming"
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            card.title,
                            style = cardText(
                                if (isCall) 18f else 16f,
                                FontWeight.Bold
                            ).copy(letterSpacing = (-0.2).sp),
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (isCall && callState in
                                setOf("incoming", "ongoing", "screening")
                            ) {
                                PulsingDot(
                                    Color(0xFF34C759), size = 7.dp,
                                    periodMs = 1_600,
                                    active = callState == "incoming"
                                )
                                Spacer(Modifier.width(6.dp))
                            }
                            if (isCall && callState == "ongoing") {
                                val anchor = card.extra[
                                    "callStartElapsedMs"
                                ]?.toLongOrNull()
                                    ?: android.os.SystemClock
                                        .elapsedRealtime()
                                val duration = remember(anchor, tick) {
                                    ElapsedAnchorLogic.formatCard(
                                        (android.os.SystemClock
                                            .elapsedRealtime() - anchor)
                                            .coerceAtLeast(0)
                                    )
                                }
                                RollingTimeText(duration, fontSize = 15f)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "· ${card.appName}",
                                    style = cardText(
                                        12f, FontWeight.Medium, accentLight
                                    ),
                                    maxLines = 1
                                )
                            } else if (isCall && callState == "outgoing") {
                                val dots = ".".repeat(
                                    ((tick % 3) + 1).toInt()
                                )
                                Text(
                                    if (meta.contains("Dialling") ||
                                        meta.contains("Dialing")
                                    ) meta else "Calling$dots",
                                    style = cardText(
                                        12f, FontWeight.Medium, accentLight
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            } else {
                                Text(
                                    meta,
                                    style = cardText(
                                        12f, FontWeight.Medium, accentLight
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
                Box(
                    Modifier.size(28.dp).clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.08f))
                        .noRippleClick("notif_collapse") {
                            IslandState.setExpanded(false)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    ChevronUpGlyph(Color.White.copy(alpha = 0.8f), 15.dp)
                }
            }

            if (isCall) {
                Spacer(Modifier.height(10.dp))
                // Call controls (FIX426-B §5): real routes only,
                // state read back, pending freezes the circle.
                val pkgClass = CallControlLogic.pkgClass(card.packageName)
                val modeInCall = callUi.mode ==
                    android.media.AudioManager.MODE_IN_CALL ||
                    callUi.mode ==
                    android.media.AudioManager.MODE_IN_COMMUNICATION
                fun routesFor(
                    control: CallControlLogic.Control,
                    kinds: Set<ActionMatch.Kind>
                ): List<String> = CallControlLogic.routes(
                    control = control, pkgClass = pkgClass,
                    state = callState,
                    hasNotifAction = card.actions.any {
                        ActionMatch.classify(
                            it.label, it.semanticAction, it.iconName
                        ) in kinds
                    },
                    companionBound = callUi.companionBound,
                    companionCapHold = callUi.companionCapHold,
                    answerPermGranted = callUi.answerPermGranted,
                    shizukuReady = callUi.shizukuReady,
                    audioModeInCall = modeInCall || card.isPreview,
                    audioMode = callUi.mode,
                    a11yBound = ExpressiveIslandAccessibilityService
                        .isBound() || card.isPreview
                )
                fun visible(control: CallControlLogic.Control,
                    kinds: Set<ActionMatch.Kind>): Boolean =
                    control !in callUi.dead &&
                        (card.isPreview || routesFor(control, kinds)
                            .isNotEmpty())
                when (callState) {
                    "ending" -> {
                        Box(
                            Modifier.fillMaxWidth().height(48.dp)
                                .clip(RoundedCornerShape(50))
                                .background(
                                    Color.White.copy(alpha = 0.10f)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                "Ending…",
                                style = cardText(
                                    16f, FontWeight.Bold,
                                    Color.White.copy(alpha = 0.85f)
                                )
                            )
                        }
                    }
                    "incoming", "screening" -> {
                        val preMute = actionOf(ActionMatch.Kind.MUTE)
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement =
                                Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (preMute != null) {
                                CallControlCircle(
                                    label = "Mute", active = false,
                                    pending = CallControlLogic.Control.MUTE in
                                        callUi.pending,
                                    size = 48.dp, showLabel = false
                                ) {
                                    CallControlHub.tap(
                                        context, card,
                                        CallControlLogic.Control.MUTE
                                    )
                                }
                            }
                            CallGradientButton(
                                "Decline", Modifier.weight(1f),
                                MsgTokens.Decline,
                                MsgTokens.DeclineDark, endGlyph = true
                            ) {
                                CallControlHub.tap(
                                    context, card,
                                    CallControlLogic.Control.DECLINE
                                )
                            }
                            if (actionOf(ActionMatch.Kind.VIDEO) != null) {
                                val videoInteraction = remember {
                                    MutableInteractionSource()
                                }
                                Box(
                                    Modifier.size(52.dp)
                                        .pressScale(videoInteraction)
                                        .clip(CircleShape)
                                        .background(
                                            Color.White.copy(alpha = 0.10f)
                                        )
                                        .border(
                                            1.dp,
                                            Color.White.copy(alpha = 0.14f),
                                            CircleShape
                                        )
                                        .noRippleClick(
                                            "call_video", videoInteraction
                                        ) {
                                            CallControlHub.tap(
                                                context, card,
                                                CallControlLogic.Control.VIDEO
                                            )
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    VideoGlyph(Color.White, 24.dp)
                                }
                            }
                            CallGradientButton(
                                "Answer", Modifier.weight(1f),
                                MsgTokens.Answer,
                                MsgTokens.AnswerDark, endGlyph = false
                            ) {
                                CallControlHub.tap(
                                    context, card,
                                    CallControlLogic.Control.ANSWER
                                )
                            }
                        }
                    }
                    "outgoing" -> {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement =
                                Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (visible(
                                    CallControlLogic.Control.MUTE,
                                    setOf(
                                        ActionMatch.Kind.MUTE,
                                        ActionMatch.Kind.UNMUTE
                                    )
                                )
                            ) {
                                CallControlCircle(
                                    label = if (callUi.micMuted) {
                                        "Muted"
                                    } else "Mute",
                                    active = callUi.micMuted,
                                    pending = CallControlLogic.Control.MUTE in
                                        callUi.pending,
                                    size = 48.dp, showLabel = false
                                ) {
                                    CallControlHub.tap(
                                        context, card,
                                        CallControlLogic.Control.MUTE
                                    )
                                }
                            }
                            if (visible(
                                    CallControlLogic.Control.SPEAKER,
                                    setOf(ActionMatch.Kind.SPEAKER)
                                )
                            ) {
                                CallControlCircle(
                                    label = "Speaker",
                                    active = callUi.speakerOn,
                                    pending =
                                        CallControlLogic.Control.SPEAKER in
                                            callUi.pending,
                                    size = 48.dp, showLabel = false
                                ) {
                                    CallControlHub.tap(
                                        context, card,
                                        CallControlLogic.Control.SPEAKER
                                    )
                                }
                            }
                            CallGradientButton(
                                "End", Modifier.weight(1f),
                                MsgTokens.Decline,
                                MsgTokens.DeclineDark,
                                endGlyph = true, height = 50.dp
                            ) {
                                CallControlHub.tap(
                                    context, card,
                                    CallControlLogic.Control.END
                                )
                            }
                        }
                    }
                    else -> { // ongoing: Mute, Speaker, Hold?, End
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement =
                                Arrangement.spacedBy(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (visible(
                                    CallControlLogic.Control.MUTE,
                                    setOf(
                                        ActionMatch.Kind.MUTE,
                                        ActionMatch.Kind.UNMUTE
                                    )
                                )
                            ) {
                                CallControlCircle(
                                    label = if (callUi.micMuted) {
                                        "Muted"
                                    } else "Mute",
                                    active = callUi.micMuted,
                                    pending = CallControlLogic.Control.MUTE in
                                        callUi.pending
                                ) {
                                    CallControlHub.tap(
                                        context, card,
                                        CallControlLogic.Control.MUTE
                                    )
                                }
                            }
                            if (visible(
                                    CallControlLogic.Control.SPEAKER,
                                    setOf(ActionMatch.Kind.SPEAKER)
                                )
                            ) {
                                CallControlCircle(
                                    label = "Speaker",
                                    active = callUi.speakerOn,
                                    pending =
                                        CallControlLogic.Control.SPEAKER in
                                            callUi.pending
                                ) {
                                    CallControlHub.tap(
                                        context, card,
                                        CallControlLogic.Control.SPEAKER
                                    )
                                }
                            }
                            if (visible(
                                    CallControlLogic.Control.HOLD,
                                    setOf(ActionMatch.Kind.HOLD)
                                ) && (card.isPreview ||
                                    CallControlLogic.holdVisible(
                                        pkgClass, callState,
                                        callUi.companionCapHold,
                                        actionOf(ActionMatch.Kind.HOLD) !=
                                            null
                                    ))
                            ) {
                                CallControlCircle(
                                    label = if (callUi.companionHolding ||
                                        card.extra["notifHolding"] ==
                                        "true"
                                    ) {
                                        "Resume"
                                    } else "Hold",
                                    active = callUi.companionHolding ||
                                        card.extra["notifHolding"] ==
                                        "true",
                                    pending = CallControlLogic.Control.HOLD in
                                        callUi.pending
                                ) {
                                    CallControlHub.tap(
                                        context, card,
                                        CallControlLogic.Control.HOLD
                                    )
                                }
                            }
                            CallGradientButton(
                                "End", Modifier.weight(1f),
                                MsgTokens.Decline,
                                MsgTokens.DeclineDark,
                                endGlyph = true, height = 52.dp
                            ) {
                                CallControlHub.tap(
                                    context, card,
                                    CallControlLogic.Control.END
                                )
                            }
                        }
                    }
                }
                return@Column
            }

            // Message bubble: weight-shrink so bottom rows can
            // never clip (FIX426-A §4.1 anti-clip invariant).
            val grouped = card.extra["msgLines"]
                ?.takeIf { it.isNotBlank() }
            val bubbleText = grouped ?: card.body.ifBlank { card.subtitle }
            if (bubbleText.isNotBlank() && plan.bubbleMaxLines > 0) {
                Spacer(Modifier.height(6.dp))
                Box(
                    Modifier.fillMaxWidth()
                        .combinedClickable(
                            onClick = { cardTap() },
                            onLongClick = { revealActions() }
                        )
                        // Swipe down = full message, up = fold.
                        .pointerInput(card.id) {
                            var acc = 0f
                            detectVerticalDragGestures(
                                onDragStart = { acc = 0f },
                                onVerticalDrag = { change, dragAmount ->
                                    acc += dragAmount
                                    val threshold = 40.dp.toPx()
                                    val expandedNow = card.id in
                                        IslandState.state.value
                                            .expandedMessageIds
                                    when {
                                        acc > threshold && !expandedNow -> {
                                            change.consume()
                                            IslandState
                                                .toggleMessageExpanded(card.id)
                                            acc = 0f
                                        }
                                        acc < -threshold && expandedNow -> {
                                            change.consume()
                                            IslandState
                                                .toggleMessageExpanded(card.id)
                                            acc = 0f
                                        }
                                    }
                                }
                            )
                        }
                        .padding(start = 56.dp, end = 4.dp, top = 2.dp, bottom = 2.dp)
                ) {
                    if (grouped != null) {
                        Column {
                            (if (card.id in IslandState.state.value
                                .expandedMessageIds
                            ) grouped.split("\n")
                            else grouped.split("\n").takeLast(2)
                            ).forEach { line ->
                                val sender = line.substringBefore(
                                    ": ", ""
                                )
                                val rest = if (sender.isNotBlank()) {
                                    line.substringAfter(": ")
                                } else line
                                Text(
                                    buildAnnotatedString {
                                        if (sender.isNotBlank()) {
                                            withStyle(
                                                SpanStyle(
                                                    color = accentLight,
                                                    fontWeight =
                                                        FontWeight.SemiBold
                                                )
                                            ) { append("$sender: ") }
                                        }
                                        append(rest)
                                    },
                                    style = cardText(
                                        14f, FontWeight.Medium,
                                        Color.White.copy(alpha = 0.96f)
                                    ).copy(lineHeight = 19.sp),
                                    maxLines = plan.bubbleEntryMaxLines,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    } else {
                        Text(
                            bubbleText,
                            style = cardText(
                                14f, FontWeight.Medium,
                                Color.White.copy(alpha = 0.96f)
                            ).copy(lineHeight = 19.sp),
                            maxLines = plan.bubbleMaxLines,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            } else if (bubbleText.isNotBlank()) {
                Spacer(Modifier.weight(1f))
            }

            // Chevron / hint row (v4.2.25): chevron or swipe
            // down expands full message; dots hint long-press.
            val groupedEntries = grouped?.split("\n") ?: emptyList()
            val canExpandMsg = ReplyLayoutLogic.canExpand(
                groupedEntries, bubbleText
            ) && plan.bubbleMaxLines > 0
            if (canExpandMsg) {
                val expandedMsg = card.id in uiState.expandedMessageIds
                val chevRotation by animateFloatAsState(
                    if (expandedMsg) 180f else 0f,
                    spring(dampingRatio = 0.8f, stiffness = 400f),
                    label = "msgChevron"
                )
                Box(
                    Modifier.fillMaxWidth().height(20.dp).padding(end = 8.dp)
                        .noRippleClick("msg_expand") {
                            IslandState.toggleMessageExpanded(card.id)
                        },
                    contentAlignment = Alignment.CenterEnd
                ) {
                    Box(
                        Modifier.graphicsLayer {
                            rotationZ = chevRotation
                        }
                    ) {
                        GlyphIcon(
                            Glyph.CHEVRON_DOWN,
                            Color.White.copy(alpha = 0.65f), 20.dp
                        )
                    }
                }
            } else if (hasNotifActions && !actionsRevealed &&
                bubbleText.isNotBlank() && !plan.showReplyBar
            ) {
                // Subtle long-press hint: three dots.
                Row(
                    Modifier.fillMaxWidth().height(14.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    repeat(3) {
                        Box(
                            Modifier.padding(horizontal = 2.dp)
                                .size(4.dp).clip(CircleShape)
                                .background(
                                    Color.White.copy(alpha = 0.28f)
                                )
                        )
                    }
                }
            }

            if (plan.showActionRow) {
                Spacer(Modifier.height(8.dp))
                // Long-press options (v4.2.25): glassy icon+label
                // pills, staggered spring pop-in, Apple style.
                val options = buildList {
                    if (replyAction != null && !plan.showChoiceRow) {
                        add(NotifOption("Reply", Glyph.REPLY) {
                            IslandState.toggleReplyOpen(card.id)
                        })
                    }
                    otherActions.forEach { action ->
                        val kind = ActionMatch.classify(
                            action.label, action.semanticAction,
                            action.iconName
                        )
                        add(
                            NotifOption(
                                action.label,
                                when (kind) {
                                    ActionMatch.Kind.READ -> Glyph.CHECK
                                    ActionMatch.Kind.MUTE,
                                    ActionMatch.Kind.UNMUTE -> Glyph.MUTE
                                    ActionMatch.Kind.REPLY -> Glyph.REPLY
                                    ActionMatch.Kind.DELETE -> Glyph.CLOSE
                                    else -> null
                                },
                                danger = kind ==
                                    ActionMatch.Kind.DELETE,
                                archive = kind ==
                                    ActionMatch.Kind.ARCHIVE
                            ) {
                                IslandState.setActionsRevealed(
                                    card.id, false
                                )
                                if (card.isPreview) {
                                    IslandState.removeCard(card.id)
                                } else {
                                    fireAction(context, action, card.id)
                                }
                            }
                        )
                    }
                    if (bubbleText.isNotBlank()) {
                        add(NotifOption("Copy", null) {
                            IslandState.setActionsRevealed(card.id, false)
                            val clipboard = context.getSystemService(
                                android.content.ClipboardManager::class.java
                            )
                            clipboard?.setPrimaryClip(
                                android.content.ClipData.newPlainText(
                                    "message", bubbleText
                                )
                            )
                            Toast.makeText(
                                context, "Copied", Toast.LENGTH_SHORT
                            ).show()
                        })
                    }
                }
                Row(
                    Modifier.fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(start = 56.dp, end = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    options.forEachIndexed { index, option ->
                        val pop = remember(card.id, option.label) {
                            Animatable(0f)
                        }
                        LaunchedEffect(card.id, option.label) {
                            delay(index * 50L)
                            pop.animateTo(
                                1f,
                                spring(
                                    dampingRatio = 0.55f,
                                    stiffness = 500f
                                )
                            )
                        }
                        val interaction = remember(option.label) {
                            MutableInteractionSource()
                        }
                        val tint = if (option.danger) {
                            Color(0xFFFF6B61)
                        } else accentLight
                        Row(
                            Modifier.height(44.dp)
                                .graphicsLayer {
                                    val v = pop.value
                                    alpha = v.coerceIn(0f, 1f)
                                    scaleX = 0.6f + 0.4f * v
                                    scaleY = 0.6f + 0.4f * v
                                    translationY = (1f - v) * 36f
                                }
                                .pressScale(interaction)
                                .clip(RoundedCornerShape(22.dp))
                                .background(
                                    Color.White.copy(alpha = 0.10f)
                                )
                                .border(
                                    1.dp,
                                    Color.White.copy(alpha = 0.18f),
                                    RoundedCornerShape(22.dp)
                                )
                                .semantics {
                                    contentDescription = option.label
                                }
                                .noRippleClick(
                                    "notif_option", interaction
                                ) { option.onClick() }
                                .padding(horizontal = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (option.archive) {
                                ArchiveGlyph(tint, 18.dp)
                                Spacer(Modifier.width(6.dp))
                            } else if (option.glyph != null) {
                                GlyphIcon(option.glyph, tint, 18.dp)
                                Spacer(Modifier.width(6.dp))
                            }
                            Text(
                                option.label,
                                style = cardText(
                                    13.5f, FontWeight.SemiBold,
                                    Color.White
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            if (plan.showChoiceRow && replyAction != null) {
                // Choice-only RemoteInput: real choice pills,
                // never a fake typing field (FIX426-A §4.4).
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    replyAction.remoteInputChoices.take(3)
                        .forEach { choice ->
                            val choiceInteraction = remember(choice) {
                                MutableInteractionSource()
                            }
                            val choiceBg by animateColorAsState(
                                accent.copy(alpha = 0.15f),
                                tween(240, easing = FastOutSlowIn),
                                label = "choicePillBg"
                            )
                            val choiceBorder by animateColorAsState(
                                accent.copy(alpha = 0.35f),
                                tween(240, easing = FastOutSlowIn),
                                label = "choicePillBorder"
                            )
                            Row(
                                Modifier.height(40.dp).weight(1f)
                                    .pressScale(choiceInteraction)
                                    .clip(RoundedCornerShape(22.dp))
                                    .background(choiceBg)
                                    .border(
                                        1.dp, choiceBorder,
                                        RoundedCornerShape(22.dp)
                                    )
                                    .noRippleClick(
                                        "reply_choice", choiceInteraction
                                    ) {
                                        if (card.isPreview) {
                                            IslandState.removeCard(card.id)
                                        } else if (!sendReply(
                                                context, replyAction,
                                                choice, card.id
                                            )
                                        ) {
                                            Toast.makeText(
                                                context,
                                                "Reply could not be sent",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    }
                                    .padding(horizontal = 16.dp),
                                verticalAlignment =
                                    Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Text(
                                    choice,
                                    style = cardText(
                                        13.5f, FontWeight.SemiBold,
                                        accentLight
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                }
            }

            if (plan.showReplyBar && replyAction != null) {
                Spacer(Modifier.height(8.dp))
                InlineReplyField(card, replyAction)
            }
        }
    }
}

@Composable
private fun CallGradientButton(
    label: String,
    modifier: Modifier,
    top: Color,
    bottom: Color,
    endGlyph: Boolean,
    height: androidx.compose.ui.unit.Dp = 52.dp,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val topColour by animateColorAsState(
        top, tween(240, easing = FastOutSlowIn), label = "callBtnTop"
    )
    val bottomColour by animateColorAsState(
        bottom, tween(240, easing = FastOutSlowIn),
        label = "callBtnBottom"
    )
    Box(
        modifier.height(height)
            .pressScale(interaction, pressedScale = 0.97f)
            .clip(RoundedCornerShape(50))
            .background(
                Brush.verticalGradient(listOf(topColour, bottomColour))
            )
            .noRippleClick(
                "call_${label.lowercase()}", interaction
            ) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        AnimatedContent(
            targetState = label to endGlyph,
            transitionSpec = {
                fadeIn(tween(180, easing = FastOutSlowIn)) togetherWith
                    fadeOut(tween(120, easing = FastOutSlowIn))
            },
            label = "callBtnContent"
        ) { (text, end) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (end) CallEndGlyph(Color.White, 20.dp)
                else GlyphIcon(Glyph.CALL, Color.White, 20.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    text,
                    style = cardText(16f, FontWeight.SemiBold),
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun CallControlCircle(
    label: String,
    active: Boolean = false,
    pending: Boolean = false,
    size: androidx.compose.ui.unit.Dp = 52.dp,
    showLabel: Boolean = true,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val bgColour by animateColorAsState(
        targetValue = if (active) Color(0xFF34C759)
        else Color.White.copy(alpha = 0.10f),
        animationSpec = tween(240, easing = FastOutSlowIn),
        label = "callCircleBg"
    )
    val borderColour by animateColorAsState(
        targetValue = if (pending) Color.White.copy(alpha = 0.70f)
        else Color.White.copy(alpha = 0.14f),
        animationSpec = tween(200, easing = FastOutSlowIn),
        label = "callCircleBorder"
    )
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(size)
                .pressScale(interaction)
                .clip(CircleShape)
                .background(bgColour)
                .border(
                    if (pending) 2.dp else 1.dp,
                    borderColour,
                    CircleShape
                )
                .noRippleClick(
                    "call_${label.lowercase()}", interaction
                ) {
                    if (!pending) onClick()
                },
            contentAlignment = Alignment.Center
        ) {
            AnimatedContent(
                targetState = label,
                transitionSpec = {
                    fadeIn(
                        tween(180, easing = FastOutSlowIn)
                    ) togetherWith fadeOut(
                        tween(120, easing = FastOutSlowIn)
                    )
                },
                label = "callCircleGlyph"
            ) { current ->
                when (current) {
                    "Speaker" -> SpeakerGlyph(Color.White, 24.dp)
                    "Hold", "Resume" ->
                        GlyphIcon(Glyph.PAUSE, Color.White, 22.dp)
                    "Muted" -> GlyphIcon(Glyph.MUTE, Color.White, 22.dp)
                    else -> GlyphIcon(Glyph.MIC, Color.White, 22.dp)
                }
            }
        }
        if (showLabel) {
            Spacer(Modifier.height(4.dp))
            Text(
                label,
                style = cardText(
                    10f, FontWeight.Medium, Color.White.copy(alpha = 0.75f)
                )
            )
        }
    }
}

@Composable
private fun InlineReplyField(card: CardData, action: CardAction) {
    val context = LocalContext.current
    var text by remember(card.id, action.id, action.remoteInputKey) {
        mutableStateOf("")
    }
    val focusRequester = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val borderColour by animateColorAsState(
        targetValue = if (focused) card.accent.copy(alpha = 0.70f)
        else Color.White.copy(alpha = 0.12f),
        animationSpec = tween(200, easing = FastOutSlowIn),
        label = "replyBorder"
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.weight(1f).height(44.dp)
                .clip(RoundedCornerShape(26.dp))
                .background(Color.White.copy(alpha = 0.08f))
                .border(1.dp, borderColour, RoundedCornerShape(26.dp))
                .padding(horizontal = 18.dp)
                .noRippleClick("reply_field") {
                    IslandState.setReplyCard(card.id)
                    try { focusRequester.requestFocus() }
                    catch (e: Exception) { /* ignore */ }
                },
            contentAlignment = Alignment.CenterStart
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlyphIcon(Glyph.REPLY, accentLightOf(card.accent), 16.dp)
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f)) {
                    if (text.isEmpty()) {
                        Text(
                            action.remoteInputLabel
                                ?.takeIf { it.isNotBlank() } ?: "Message…",
                            style = cardText(
                                14.5f, FontWeight.Medium,
                                Color.White.copy(alpha = 0.45f)
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    BasicTextField(
                        value = text,
                        onValueChange = { text = it },
                        textStyle = cardText(
                            15f, FontWeight.Medium,
                            Color.White.copy(alpha = 0.96f)
                        ),
                cursorBrush = SolidColor(card.accent),
                        modifier = Modifier.fillMaxWidth()
                            .focusRequester(focusRequester)
                            .onFocusChanged {
                                focused = it.isFocused
                                if (it.isFocused) {
                                    IslandState.setReplyCard(card.id)
                                }
                            }
                    )
                }
            }
        }
        Spacer(Modifier.width(9.dp))
        val sendBg by animateColorAsState(
            targetValue = if (text.isNotBlank()) card.accent
            else Color.White.copy(alpha = 0.10f),
            animationSpec = tween(200, easing = FastOutSlowIn),
            label = "replySend"
        )
        val sendInteraction = remember { MutableInteractionSource() }
        Box(
            Modifier.size(44.dp)
                .pressScale(sendInteraction)
                .clip(CircleShape)
                .background(
                    if (text.isNotBlank()) {
                        Brush.verticalGradient(
                            listOf(sendBg, accentDarkOf(card.accent))
                        )
                    } else Brush.verticalGradient(listOf(sendBg, sendBg))
                )
                .noRippleClick("reply_send", sendInteraction) {
                    if (text.isNotBlank()) {
                        if (card.isPreview) {
                            IslandState.setReplyCard(null)
                            IslandState.removeCard(card.id)
                        } else if (sendReply(context, action, text, card.id)) {
                            text = ""
                            IslandState.setReplyCard(null)
                        } else {
                            Toast.makeText(
                                context, "Reply could not be sent",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            GlyphIcon(
                Glyph.SEND,
                if (text.isNotBlank()) Color(0xFF06281A)
                else Color.White.copy(alpha = 0.40f),
                20.dp
            )
        }
    }
}

fun sendReply(
    context: Context, action: CardAction, text: String, cardId: String = ""
): Boolean {
    val pending = action.pendingIntent
    val key = action.remoteInputKey
    if (pending == null || key == null) {
        DiagLog.log(
            DiagLog.STATE,
            "reply send FAILED null pendingIntent/key card=${DiagLog.idHash(cardId)}"
        )
        return false
    }
    return try {
        val intent = Intent()
        val bundle = Bundle()
        bundle.putCharSequence(key, text)
        val builder = RemoteInput.Builder(key)
            .setLabel(action.remoteInputLabel)
            .setAllowFreeFormInput(action.remoteInputAllowFreeForm)
        if (action.remoteInputChoices.isNotEmpty()) {
            builder.setChoices(
                action.remoteInputChoices.toTypedArray()
            )
        }
        RemoteInput.addResultsToIntent(
            arrayOf(builder.build()), intent, bundle
        )
        pending.send(
            context, 0, intent,
            { _, _, resultCode, _, _ ->
                DiagLog.log(
                    DiagLog.STATE,
                    "reply send result=$resultCode card=${DiagLog.idHash(cardId)}"
                )
            },
            Handler(Looper.getMainLooper()),
            null, balOptions()
        )
        DiagLog.log(
            DiagLog.STATE,
            "reply send fired card=${DiagLog.idHash(cardId)}"
        )
        true
    } catch (e: Exception) {
        DiagLog.log(
            DiagLog.STATE,
            "reply send FAILED ${e.javaClass.simpleName}"
        )
        false
    }
}

/** BAL opt-in so activity PendingIntents sent from the background
 *  overlay are not silently dropped (Android 14+). */
private fun balOptions(): Bundle? = try {
    if (Build.VERSION.SDK_INT >= 34) {
        ActivityOptions.makeBasic()
            .setPendingIntentBackgroundActivityStartMode(
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
            ).toBundle()
    } else null
} catch (e: Exception) { null }

/**
 * Fire a notification action and REPORT: label, null-PI, exception
 * and OnFinished result all logged. Returns true iff send() was
 * accepted (not proof the app acted — see confirmation watchdog).
 */
fun fireAction(
    context: Context, action: CardAction, cardId: String = ""
): Boolean {
    val pending = action.pendingIntent
    if (pending == null) {
        DiagLog.log(
            DiagLog.STATE,
            "fireAction FAILED null pendingIntent kind=${ActionMatch.classify(action.label, action.semanticAction, action.iconName)} " +
                "card=${DiagLog.idHash(cardId)}"
        )
        return false
    }
    return try {
        pending.send(
            context, 0, null,
            { _, _, resultCode, _, _ ->
                DiagLog.log(
                    DiagLog.STATE,
                    "fireAction result=$resultCode kind=${ActionMatch.classify(action.label, action.semanticAction, action.iconName)} " +
                        "card=${DiagLog.idHash(cardId)}"
                )
            },
            Handler(Looper.getMainLooper()),
            null, balOptions()
        )
        DiagLog.log(
            DiagLog.STATE,
            "fireAction fired kind=${ActionMatch.classify(action.label, action.semanticAction, action.iconName)} " +
                "semantic=${action.semanticAction} card=${DiagLog.idHash(cardId)}"
        )
        true
    } catch (e: Exception) {
        DiagLog.log(
            DiagLog.STATE,
            "fireAction FAILED kind=${ActionMatch.classify(action.label, action.semanticAction, action.iconName)} " +
                "${e.javaClass.simpleName}"
        )
        false
    }
}

fun fireContentIntent(context: Context, card: CardData, id: String): Boolean {
    val pending = card.contentIntent
    if (pending == null) {
        DiagLog.log(
            DiagLog.STATE,
            "contentIntent FAILED null id=$id card=${DiagLog.idHash(card.id)}"
        )
        // Fall back to launching the app package directly.
        val pkg = card.packageName
        if (pkg.isNotBlank()) {
            val intent = context.packageManager.getLaunchIntentForPackage(pkg)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                return try {
                    context.startActivity(intent)
                    DiagLog.log(DiagLog.STATE, "contentIntent fallback launch pkg=$pkg")
                    true
                } catch (e: Exception) { false }
            }
        }
        return false
    }
    return try {
        pending.send(context, 0, null, null, null, null, balOptions())
        DiagLog.log(
            DiagLog.STATE,
            "contentIntent fired id=$id card=${DiagLog.idHash(card.id)}"
        )
        true
    } catch (e: Exception) {
        DiagLog.log(
            DiagLog.STATE,
            "contentIntent FAILED id=$id ${e.javaClass.simpleName}"
        )
        false
    }
}

/**
 * Fire + confirmation watchdog: expect the listener repost/removal
 * within 1.5s. If the card is unchanged, log it, tell the owner
 * honestly and open the app — never pretend it worked, never
 * remove the card ourselves.
 */
fun fireActionConfirmed(context: Context, card: CardData, action: CardAction) {
    val before = Triple(
        card.actions.map { it.label }, card.extra["paused"],
        card.extra["anchorElapsedMs"]
    )
    val sent = fireAction(context, action, card.id)
    if (!sent) {
        Toast.makeText(
            context, "Could not control ${card.appName.ifBlank { "app" }}",
            Toast.LENGTH_SHORT
        ).show()
        return
    }
    Handler(Looper.getMainLooper()).postDelayed({
        val now = IslandState.state.value.cards.firstOrNull { it.id == card.id }
        // updatedAt is NOT compared: every repost bumps it, which
        // false-confirmed dead buttons (FIX424-CLOCK §5.5).
        val unchanged = now != null && Triple(
            now.actions.map { it.label }, now.extra["paused"],
            now.extra["anchorElapsedMs"]
        ) == before
        DiagLog.log(
            DiagLog.STATE,
            "fireAction confirm kind=${ActionMatch.classify(action.label, action.semanticAction, action.iconName)} " +
                "card=${DiagLog.idHash(card.id)} unchanged=$unchanged " +
                "present=${now != null}"
        )
        if (unchanged) {
            Toast.makeText(
                context,
                "Couldn't control ${card.appName.ifBlank { "app" }} — opening it",
                Toast.LENGTH_SHORT
            ).show()
            fireContentIntent(context, card, "confirm_fallback")
        }
    }, 1500)
}

// ---------------- Widget ----------------
@Composable
fun WidgetCard(card: CardData) {
    val context = LocalContext.current
    CardShell(card, condensed = false) {
        val widgetId = Prefs.selectedWidgetId
        if (widgetId == 0) {
            Column(
                Modifier.fillMaxSize().padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text("No Widget Selected", style = cardText(18f, FontWeight.Bold))
                Spacer(Modifier.height(12.dp))
                PillActionButton("Select Widget", Modifier.width(180.dp)) {
                    context.startActivity(
                        Intent(context, WidgetConfigActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
        } else {
            androidx.compose.ui.viewinterop.AndroidView(
                factory = { ctx -> WidgetHost.createView(ctx, widgetId) },
                modifier = Modifier.fillMaxSize().padding(8.dp)
            )
        }
    }
}
