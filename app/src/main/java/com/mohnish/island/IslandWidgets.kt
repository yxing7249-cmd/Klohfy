package com.mohnish.island

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Slider bounds in window coordinates, keyed by card id, so the
 * swipe-dismiss wrapper can tell "down started on the slider"
 * (seek/brightness owns it) from "down on card body" (rubber-band /
 * dismiss) deterministically (FIX423-SWIPE §5.4).
 */
/** Up or system-cancel (no public API in this Compose BOM). */
internal fun androidx.compose.ui.input.pointer.PointerInputChange
    .changedUpOrCanceled(): Boolean = !pressed && previousPressed

object SliderBoundsRegistry {
    private val bounds = mutableMapOf<String, androidx.compose.ui.geometry.Rect>()
    fun register(id: String, rect: androidx.compose.ui.geometry.Rect) {
        synchronized(bounds) { bounds[id] = rect }
    }
    fun unregister(id: String) {
        synchronized(bounds) { bounds.remove(id) }
    }
    fun rect(id: String): androidx.compose.ui.geometry.Rect? =
        synchronized(bounds) { bounds[id] }
}

/**
 * Material 3 Expressive wavy slider: wavy while active/playing,
 * straight when paused/off.
 *
 * v4.2.3 unified gesture (FIX423-TORCH §2.2 + FIX423-SEEK §3):
 * one claim-on-down detector with direction lock for every user —
 * down is consumed (parent scroll / bring-to-top cancelled for this
 * gesture), thumb grows immediately, drag is relative from the
 * thumb (no teleport), a mostly-vertical start aborts with no seek,
 * tap-to-seek still jumps. [seekOnRelease] (media) issues no seek
 * during the drag and exactly one on release/tap/cancel; live
 * sliders (torch/volume/brightness) seek per move and flush via
 * [onSeekFinished]. Defaults preserve v4.2.2 visuals for
 * torch/volume/brightness; media passes its measured values.
 */
@Composable
fun WavySlider(
    fraction: Float,
    active: Boolean,
    modifier: Modifier = Modifier,
    color: Color = Color.White,
    trackColor: Color = Color.White.copy(alpha = 0.30f),
    wavePeriodMs: Int = 1350,
    amplitudeDp: Float = 2.2f,
    onSeek: ((Float) -> Unit)? = null,
    showThumb: Boolean = true,
    wavelengthDp: Float = 36f,
    touchHeightDp: Float = 24f,
    trackStrokeDp: Float = 3.5f,
    thumbColor: Color? = null,
    thumbRadiusDp: Float = 4.5f,
    thumbGapDp: Float = 0f,
    insetThumb: Boolean = false,
    seekOnRelease: Boolean = false,
    flattenOnDrag: Boolean = false,
    sliderId: String? = null,
    onScrubChange: ((Float?) -> Unit)? = null,
    onDragStart: (() -> Unit)? = null,
    onSeekFinished: ((Float) -> Unit)? = null,
    onGestureAbort: ((Float) -> Unit)? = null
) {
    val transition = rememberInfiniteTransition(label = "wave")
    val phase by transition.animateFloat(
        initialValue = 0f, targetValue = (2 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(wavePeriodMs, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "phase"
    )
    var dragFraction by remember { mutableFloatStateOf(-1f) }
    var pressed by remember { mutableStateOf(false) }
    val settleAnim = remember { Animatable(0f) }
    var settling by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val shown = when {
        dragFraction >= 0f -> dragFraction
        settling -> settleAnim.value.coerceIn(0f, 1f)
        else -> fraction.coerceIn(0f, 1f)
    }
    // Wave stays alive while scrubbing (media, FIX423-SEEK §3.1);
    // torch flattens on grab (FIX423-TORCH §2.2).
    val animatedAmpDp by animateFloatAsState(
        targetValue = if (active && !(flattenOnDrag && dragFraction >= 0f)) {
            amplitudeDp
        } else 0f,
        animationSpec = tween(180, easing = FastOutSlowIn),
        label = "waveAmp"
    )
    val animatedThumbRadiusDp by animateFloatAsState(
        targetValue = if (pressed) 6.5f else thumbRadiusDp,
        animationSpec = tween(if (pressed) 90 else 150, easing = FastOutSlowIn),
        label = "thumbRadius"
    )

    val latestFraction by rememberUpdatedState(fraction)
    val latestOnSeek by rememberUpdatedState(onSeek)
    val latestOnScrub by rememberUpdatedState(onScrubChange)
    val latestOnDragStart by rememberUpdatedState(onDragStart)
    val latestOnSeekFinished by rememberUpdatedState(onSeekFinished)
    val latestOnAbort by rememberUpdatedState(onGestureAbort)

    if (sliderId != null) {
        DisposableEffect(sliderId) {
            onDispose { SliderBoundsRegistry.unregister(sliderId) }
        }
    }

    Box(
        modifier.fillMaxWidth().height(touchHeightDp.dp)
            .then(
                if (sliderId != null) Modifier.onGloballyPositioned { coords ->
                    val pos = coords.positionInWindow()
                    SliderBoundsRegistry.register(
                        sliderId,
                        androidx.compose.ui.geometry.Rect(
                            pos.x, pos.y,
                            pos.x + coords.size.width,
                            pos.y + coords.size.height
                        )
                    )
                } else Modifier
            )
            .then(
                if (onSeek != null) Modifier.pointerInput(Unit) {
                    // Observe-until-lock (FIX424-STACK-SCROLL §2.4):
                    // down/moves are NOT consumed until the gesture
                    // locks horizontal, so a vertical start scrolls
                    // the stack instead of dying on the slider.
                    awaitPointerEventScope {
                        while (true) {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val widthPx = size.width.toFloat()
                            val thumbRPx = if (insetThumb) {
                                thumbRadiusDp.dp.toPx()
                            } else 0f
                            val spanPx = (widthPx - 2f * thumbRPx)
                                .coerceAtLeast(1f)
                            val downFraction = latestFraction.coerceIn(0f, 1f)
                            val downPos = down.position
                            val downTime = down.uptimeMillis
                            var locked = false
                            var aborted = false
                            var moved = false
                            settling = false
                            pressed = true // thumb-grow visual only
                            var finished = false
                            while (!finished) {
                                val event = awaitPointerEvent()
                                val change = event.changes
                                    .firstOrNull { it.id == down.id }
                                if (change == null) {
                                    if (locked && moved) {
                                        val f = dragFraction
                                        latestOnSeek?.invoke(f)
                                        latestOnSeekFinished?.invoke(f)
                                        latestOnScrub?.invoke(null)
                                    } else if (!aborted && locked) {
                                        latestOnAbort?.invoke(0f)
                                        latestOnScrub?.invoke(null)
                                    }
                                    dragFraction = -1f
                                    pressed = false
                                    finished = true
                                    break
                                }
                                if (change.changedUpOrCanceled()) {
                                    when {
                                        aborted -> {
                                            // Scroll owned it: no seek,
                                            // no consume.
                                        }
                                        locked && moved -> {
                                            change.consume()
                                            val f = dragFraction
                                                .coerceIn(0f, 1f)
                                            latestOnSeek?.invoke(f)
                                            latestOnSeekFinished?.invoke(f)
                                            if (!seekOnRelease) {
                                                settling = true
                                                scope.launch {
                                                    settleAnim.snapTo(f)
                                                    delay(50)
                                                    settleAnim.animateTo(
                                                        latestFraction
                                                            .coerceIn(0f, 1f),
                                                        tween(
                                                            120,
                                                            easing = FastOutSlowIn
                                                        )
                                                    )
                                                    settling = false
                                                }
                                            }
                                            latestOnScrub?.invoke(null)
                                        }
                                        locked -> {
                                            change.consume()
                                            latestOnAbort?.invoke(0f)
                                            latestOnScrub?.invoke(null)
                                        }
                                        change.uptimeMillis - downTime <
                                            viewConfiguration
                                                .longPressTimeoutMillis -> {
                                            // Tap-to-seek: consume up.
                                            change.consume()
                                            val f = SeekScrubLogic
                                                .xToFraction(
                                                    downPos.x, widthPx,
                                                    thumbRPx
                                                )
                                            latestOnDragStart?.invoke()
                                            latestOnScrub?.invoke(f)
                                            latestOnSeek?.invoke(f)
                                            latestOnSeekFinished?.invoke(f)
                                            latestOnScrub?.invoke(null)
                                        }
                                        else -> Unit
                                    }
                                    dragFraction = -1f
                                    pressed = false
                                    finished = true
                                } else if (!aborted) {
                                    val dx = change.position.x - downPos.x
                                    val dy = change.position.y - downPos.y
                                    if (!locked) {
                                        when (GestureArbiter.lock(
                                            dx / density, dy / density,
                                            viewConfiguration.touchSlop /
                                                density
                                        )) {
                                            GestureArbiter.Lock.HORIZONTAL -> {
                                                locked = true
                                                dragFraction = downFraction
                                                latestOnDragStart?.invoke()
                                                latestOnScrub
                                                    ?.invoke(downFraction)
                                                DiagLog.log(
                                                    DiagLog.STATE,
                                                    "gestureLock src=slider dir=horizontal"
                                                )
                                            }
                                            GestureArbiter.Lock.VERTICAL -> {
                                                aborted = true
                                                pressed = false
                                                dragFraction = -1f
                                                // Close any reveal; the
                                                // stack scroll owns this.
                                                IslandState.setRevealed(null)
                                                latestOnAbort
                                                    ?.invoke(dy / density)
                                                DiagLog.log(
                                                    DiagLog.STATE,
                                                    "gestureLock src=slider dir=vertical"
                                                )
                                                continue
                                            }
                                            GestureArbiter.Lock.NONE -> {}
                                        }
                                    }
                                    if (locked) {
                                        change.consume()
                                        moved = true
                                        val f = SliderGestureLogic
                                            .fractionForDrag(
                                                downFraction, dx, spanPx
                                            )
                                        dragFraction = f
                                        latestOnScrub?.invoke(f)
                                        if (!seekOnRelease) {
                                            latestOnSeek?.invoke(f)
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else Modifier
            )
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val midY = size.height / 2
            val thumbR = animatedThumbRadiusDp.dp.toPx()
            val insetR = if (insetThumb) thumbRadiusDp.dp.toPx() else 0f
            val thumbX = SeekScrubLogic.fractionToX(shown, size.width, insetR)
            val gap = thumbGapDp.dp.toPx()
            val trackStart = (thumbX + gap).coerceAtMost(size.width)
            if (trackStart < size.width) {
                drawLine(
                    trackColor, Offset(trackStart, midY),
                    Offset(size.width - insetR, midY),
                    strokeWidth = trackStrokeDp.dp.toPx(), cap = StrokeCap.Round
                )
            }
            val waveEnd = (thumbX - gap).coerceAtLeast(insetR)
            if (waveEnd > insetR + 1f) {
                if (animatedAmpDp > 0.01f) {
                    val path = Path()
                    val wavelength = wavelengthDp.dp.toPx()
                    val amp = animatedAmpDp.dp.toPx()
                    var x = insetR
                    path.moveTo(
                        x, midY + amp * sin(
                            phase + x / wavelength * 2f * PI.toFloat()
                        )
                    )
                    while (x <= waveEnd) {
                        val y = midY + amp * sin(
                            phase + x / wavelength * 2f * PI.toFloat()
                        )
                        path.lineTo(x, y)
                        x += 3f
                    }
                    path.lineTo(
                        waveEnd, midY + amp * sin(
                            phase + waveEnd / wavelength * 2f * PI.toFloat()
                        )
                    )
                    drawPath(
                        path, color,
                        style = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round)
                    )
                } else {
                    drawLine(
                        color, Offset(insetR, midY), Offset(waveEnd, midY),
                        strokeWidth = 3.5.dp.toPx(), cap = StrokeCap.Round
                    )
                }
            }
            if (showThumb) {
                drawCircle(
                    thumbColor ?: color, radius = thumbR,
                    center = Offset(thumbX, midY)
                )
            }
        }
    }
}

/** Animated EQ bars for collapsed music pill (4 white bars). */
@Composable
fun EqBars(modifier: Modifier = Modifier, playing: Boolean = true, color: Color = Color.White) {
    val transition = rememberInfiniteTransition(label = "eq")
    val t by transition.animateFloat(
        initialValue = 0f, targetValue = (2 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "eqt"
    )
    Canvas(modifier.size(width = 20.dp, height = 16.dp)) {
        val barW = 2.5.dp.toPx()
        val gap = 2.5.dp.toPx()
        val phases = listOf(0f, 1.4f, 2.8f, 4.2f)
        phases.forEachIndexed { i, ph ->
            val scale = if (playing) 0.30f + 0.70f * (0.5f + 0.5f * sin(t + ph)) else 0.30f
            val hgt = size.height * scale
            val x = i * (barW + gap) + barW / 2
            drawLine(
                color, Offset(x, (size.height - hgt) / 2), Offset(x, (size.height + hgt) / 2),
                strokeWidth = barW, cap = StrokeCap.Round
            )
        }
    }
}

/**
 * Recording waveform: full-width sparse peaks (study 2026-12-15)
 * — mostly low bars with occasional tall peaks (VoiceWaveLogic
 * envelope), #FD3D55 (paused #A69B91), each bar tweening
 * 100-225ms with 25-75ms pauses inside its peak envelope.
 */
@Composable
fun RecordingWave(
    modifier: Modifier = Modifier,
    active: Boolean = true,
    heightDp: Float = 36f
) {
    val bars = VoiceWaveLogic.BARS
    val levels = remember { List(bars) { Animatable(0.4f) } }
    LaunchedEffect(active) {
        if (active) {
            levels.forEachIndexed { i, anim ->
                launch {
                    val peak = VoiceWaveLogic.peak(i, bars)
                    while (true) {
                        val target = ((kotlin.random.Random.nextFloat() * 0.55f + 0.45f) *
                            peak).coerceIn(0.06f, 1f)
                        anim.animateTo(
                            target,
                            tween(kotlin.random.Random.nextInt(100, 226), easing = FastOutSlowIn)
                        )
                        delay(kotlin.random.Random.nextLong(25, 76))
                    }
                }
            }
        } else {
            levels.forEachIndexed { i, anim ->
                launch {
                    anim.animateTo(
                        (0.55f * VoiceWaveLogic.peak(i, bars))
                            .coerceIn(0.06f, 1f),
                        tween(180, easing = FastOutSlowIn)
                    )
                }
            }
        }
    }
    Canvas(modifier.height(heightDp.dp).fillMaxWidth()) {
        // Sparse: thin bars, wide gaps, spanning the full width.
        val barW = maxOf(size.width / (bars * 2.6f), 1.2.dp.toPx())
        val gap = if (bars > 1) (size.width - bars * barW) / (bars - 1) else 0f
        val colour = if (active) Color(0xFFFD3D55) else Color(0xFFA69B91)
        for (i in 0 until bars) {
            val half = maxOf(
                levels[i].value.coerceIn(0.06f, 1f) * 0.46f * size.height,
                barW / 2f
            )
            val x = i * (barW + gap) + barW / 2f
            drawLine(
                colour,
                Offset(x, size.height / 2f - half),
                Offset(x, size.height / 2f + half),
                strokeWidth = barW, cap = StrokeCap.Round
            )
        }
    }
}

/** Mini animated voice waveform for the recording pill (9 bars). */
@Composable
fun VoiceWaveMini(active: Boolean = true) {
    val transition = rememberInfiniteTransition(label = "voice")
    val t by transition.animateFloat(
        initialValue = 0f, targetValue = (2 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(1100, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "voicet"
    )
    Canvas(Modifier.size(width = 22.dp, height = 16.dp)) {
        val barW = 2.5.dp.toPx()
        val gap = 2.dp.toPx()
        for (i in 0 until 7) {
            val seed = ((i * 29) % 11) / 11f
            val anim = if (active) 0.35f + 0.65f * (0.5f + 0.5f * sin(t * 2 + i * 0.8f)) else 0.35f
            val hgt = size.height * (0.3f + 0.7f * seed) * anim
            val x = i * (barW + gap) + barW / 2
            drawLine(
                Color(0xFFFD3D55),
                Offset(x, (size.height - hgt) / 2), Offset(x, (size.height + hgt) / 2),
                strokeWidth = barW, cap = StrokeCap.Round
            )
        }
    }
}

/**
 * Charging liquid (REA addendum exact values, own implementation):
 * band palette by percent (ChargingColours, same group as pill),
 * 720ms Linear cross-fade on band change, fill height =
 * percent x card height (min 24dp, full at >=98%), wave amplitude 12dp
 * (6dp at >=98%), back sine 2 wavelengths, front sine 3 wavelengths
 * phase x0.9 reversed +1.2rad raised 4dp amplitude x0.7, 50s phase loop
 * (one wave cycle per 5s), surface stroke 2.5dp, 7 formula bubbles.
 */
@Composable
fun LiquidBackground(levelFraction: Float, modifier: Modifier = Modifier) {
    val percent = (levelFraction.coerceIn(0f, 1f) * 100).toInt()
    val palette = ChargingColours.bandPalette(percent)
    val main by animateColorAsState(
        Color(palette.main), tween(720, easing = LinearEasing), label = "liquidMain"
    )
    val topGlow by animateColorAsState(
        Color(palette.topGlow), tween(720, easing = LinearEasing), label = "liquidGlow"
    )
    val deep by animateColorAsState(
        Color(palette.deep), tween(720, easing = LinearEasing), label = "liquidDeep"
    )
    val animatedLevel by animateFloatAsState(
        targetValue = levelFraction.coerceIn(0f, 1f),
        animationSpec = tween(700, easing = FastOutSlowIn),
        label = "liquidLevel"
    )
    // Amplitude halves near full; tween it, never step it (§8).
    val animatedAmpDp by animateFloatAsState(
        targetValue = if (levelFraction >= 0.98f) 6f else 12f,
        animationSpec = tween(400, easing = FastOutSlowIn),
        label = "liquidAmp"
    )
    val transition = rememberInfiniteTransition(label = "liquid")
    val phase by transition.animateFloat(
        initialValue = 0f, targetValue = 62.832f,
        animationSpec = infiniteRepeatable(
            animation = tween(50_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "liqPhase"
    )
    Canvas(modifier.fillMaxSize()) {
        drawRect(Color(0xFF0C1017))
        val level = animatedLevel
        val fillDp = when {
            level >= 0.98f -> size.height / density
            else -> maxOf(level * size.height / density, 24f)
        }
        val fillPx = (fillDp * density).coerceAtMost(size.height)
        val surfaceBase = size.height - fillPx
        val amp = animatedAmpDp.dp.toPx()

        fun sineY(x: Float, wavelengths: Float, phaseRad: Float, amplitude: Float, base: Float): Float =
            base + amplitude * sin(phaseRad + x / size.width * wavelengths * 2f * PI.toFloat())

        fun wavePath(wavelengths: Float, phaseRad: Float, amplitude: Float, base: Float): Path {
            val path = Path()
            path.moveTo(0f, size.height)
            var x = 0f
            while (x <= size.width) {
                path.lineTo(x, sineY(x, wavelengths, phaseRad, amplitude, base))
                x += 4f
            }
            path.lineTo(size.width, size.height)
            path.close()
            return path
        }

        // Back layer: 2 wavelengths, topGlow -> main -> deep.
        drawPath(
            wavePath(2f, phase, amp, surfaceBase),
            Brush.verticalGradient(
                colors = listOf(
                    topGlow.copy(alpha = 0.85f),
                    main.copy(alpha = 0.72f),
                    deep.copy(alpha = 0.90f)
                ),
                startY = surfaceBase - amp,
                endY = size.height
            )
        )
        // Front layer: 3 wavelengths, phase x0.9 reversed +1.2, raised
        // 4dp, amplitude x0.7, main -> topGlow -> transparent.
        drawPath(
            wavePath(3f, -phase * 0.9f + 1.2f, amp * 0.7f, surfaceBase - 4.dp.toPx()),
            Brush.verticalGradient(
                colors = listOf(
                    main.copy(alpha = 0.50f),
                    topGlow.copy(alpha = 0.40f),
                    Color.Transparent
                ),
                startY = surfaceBase - amp,
                endY = size.height
            )
        )
        // Surface stroke along the back sine.
        val strokePath = Path()
        var sx = 0f
        while (sx <= size.width) {
            val y = sineY(sx, 2f, phase, amp, surfaceBase)
            if (sx == 0f) strokePath.moveTo(sx, y) else strokePath.lineTo(sx, y)
            sx += 4f
        }
        drawPath(strokePath, main, style = Stroke(width = 2.5.dp.toPx()))

        // 7 bubbles, formula-driven (only when fill > 20dp).
        if (fillDp > 20f) {
            for (i in 0 until 7) {
                val radiusDp = (i % 3) * 1.5f + 4.0f
                val rise = ((phase / (2f * PI.toFloat())) * 0.35f + i * 0.173f) % 1f
                val fadeIn = (rise / 0.18f).coerceIn(0f, 1f)
                val fadeOut = ((1f - rise) / 0.12f).coerceIn(0f, 1f)
                val alpha = 0.5f * fadeIn * fadeOut
                if (alpha <= 0.01f) continue
                val bx = (0.14f * i + 0.08f) * size.width +
                    8.dp.toPx() * sin(phase * 0.7f + i * 1.9f)
                val by = size.height - rise * fillPx
                if (by < surfaceBase + 6.dp.toPx()) continue
                // Bright rim, soft fill (reference bubbles r4-7dp).
                drawCircle(
                    Color.White.copy(alpha = alpha * 0.36f),
                    radiusDp.dp.toPx(), Offset(bx, by)
                )
                drawCircle(
                    Color.White.copy(alpha = alpha),
                    radiusDp.dp.toPx(), Offset(bx, by),
                    style = Stroke(width = 1.2.dp.toPx())
                )
            }
        }
    }
}

/**
 * The "curly" element (owner bug 10): cyan scalloped/wavy progress ring
 * from the developer download frames (V2 0:42). 8 lobes, the completed
 * portion bright, remainder dark, slow rotation while active. Used on
 * the progress pill and as the progress-card badge — one ring, no
 * duplicated arc over it.
 */
@Composable
fun CurlyRing(
    progress: Float,
    modifier: Modifier = Modifier,
    size: Dp = 46.dp,
    color: Color = Tokens.ProgressCyan,
    active: Boolean = true,
    strokeDp: Float = 2.5f,
    endDot: Boolean = false
) {
    val transition = rememberInfiniteTransition(label = "curly")
    val rotation by transition.animateFloat(
        initialValue = 0f, targetValue = (2 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(9000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "curlyRot"
    )
    val shownProgress by animateFloatAsState(
        targetValue = if (progress >= 0f) progress.coerceIn(0f, 1f) else 0.25f,
        animationSpec = tween(600, easing = FastOutSlowIn),
        label = "curlyProgress"
    )
    Canvas(modifier.size(size)) {
        val centre = Offset(this.size.width / 2, this.size.height / 2)
        val baseR = this.size.minDimension * 0.36f
        val amp = this.size.minDimension * 0.045f
        val phase = if (active) rotation else 0f
        val steps = 144
        var prev: Offset? = null
        for (i in 0..steps) {
            val frac = i.toFloat() / steps
            val angle = -PI.toFloat() / 2 + frac * 2f * PI.toFloat()
            val r = MorphMath.curlyRadius(baseR, amp, 8, angle, phase)
            val point = Offset(centre.x + r * cos(angle), centre.y + r * sin(angle))
            val p = prev
            if (p != null) {
                val done = frac <= shownProgress
                drawLine(
                    if (done) color else color.copy(alpha = 0.18f),
                    p, point,
                    strokeWidth = strokeDp.dp.toPx(), cap = StrokeCap.Round
                )
            }
            prev = point
        }
        // End dot riding the progress front (study: ring54 +
        // end dot on the progress card).
        if (endDot && shownProgress > 0f && shownProgress < 1f) {
            val angle = -PI.toFloat() / 2 +
                shownProgress * 2f * PI.toFloat()
            val r = MorphMath.curlyRadius(baseR, amp, 8, angle, phase)
            drawCircle(
                color, strokeDp.dp.toPx() * 1.15f,
                Offset(
                    centre.x + r * cos(angle),
                    centre.y + r * sin(angle)
                )
            )
            drawCircle(
                Color.White, strokeDp.dp.toPx() * 0.5f,
                Offset(
                    centre.x + r * cos(angle),
                    centre.y + r * sin(angle)
                )
            )
        }
    }
}

/**
 * Every island button: press scale + haptic + DiagLog line
 * (v4.2.2 — a dead tap and a live tap must never look identical).
 */
private data class ButtonPress(
    val interaction: MutableInteractionSource,
    val scale: Float,
    val pressed: Boolean
)

/** Press 0.92 in 90ms, release 150ms (study §10); wide pill
 *  buttons squash less (0.97). */
@Composable
private fun rememberButtonPress(
    id: String, pressScale: Float = 0.92f
): ButtonPress {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressScale else 1f,
        animationSpec = tween(
            if (pressed) AnimTokens.T_MICRO_PRESS_MS
            else AnimTokens.T_MICRO_RELEASE_MS,
            easing = FastOutSlowIn
        ),
        label = "buttonPress"
    )
    @Suppress("UNUSED_EXPRESSION") id
    return ButtonPress(interaction, scale, pressed)
}

/**
 * Glyph swap transition (study §10 P1): 160ms crossfade, incoming
 * glyph scales 0.82 -> 1.0. Used by every button so play/pause,
 * power, mode and stopwatch state changes never pop.
 */
@Composable
fun AnimatedGlyphIcon(
    glyph: Glyph, tint: Color, size: Dp = 24.dp,
    modifier: Modifier = Modifier,
    animateIn: Boolean = false
) {
    var previous by remember { mutableStateOf<Glyph?>(null) }
    var shown by remember { mutableStateOf(glyph) }
    val progress = remember { Animatable(if (animateIn) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (animateIn) {
            progress.animateTo(
                1f, tween(AnimTokens.T_ICON_MS, easing = FastOutSlowIn)
            )
        }
    }
    LaunchedEffect(glyph) {
        if (glyph != shown) {
            previous = shown
            shown = glyph
            progress.snapTo(0f)
            progress.animateTo(
                1f, tween(AnimTokens.T_ICON_MS, easing = FastOutSlowIn)
            )
            previous = null
        }
    }
    val p = progress.value
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        previous?.let { old ->
            if (p < 1f) {
                Box(
                    Modifier.graphicsLayer {
                        alpha = 1f - p
                        val sc = 1f - 0.18f * p
                        scaleX = sc; scaleY = sc
                    }
                ) { GlyphIcon(old, tint, size) }
            }
        }
        Box(
            Modifier.graphicsLayer {
                alpha = if (previous == null && !animateIn) 1f else p
                val sc = if (previous == null && !animateIn) 1f
                else 0.82f + 0.18f * p
                scaleX = sc; scaleY = sc
            }
        ) { GlyphIcon(shown, tint, size) }
    }
}

/** Opacity-only pulse dot (recording 1200ms, LIVE 1600ms, §9). */
@Composable
fun PulsingDot(
    color: Color, size: Dp = 7.dp, periodMs: Int = 1200,
    active: Boolean = true
) {
    val transition = rememberInfiniteTransition(label = "dotPulse")
    val phase by transition.animateFloat(
        initialValue = 0f, targetValue = (2 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(periodMs, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "dotPhase"
    )
    val alpha = if (active) {
        0.675f + 0.325f * sin(phase) // 0.35 .. 1.0 sine
    } else 0.5f
    Box(
        Modifier.size(size).clip(CircleShape)
            .background(color.copy(alpha = alpha.coerceIn(0f, 1f)))
    )
}

private fun buttonTapped(context: android.content.Context, id: String) {
    Actions.haptic(context)
    DiagLog.log(DiagLog.STATE, "button tap id=$id")
}

@Composable
fun CircleButton(
    glyph: Glyph,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    bg: Color = Color.White.copy(alpha = 0.26f),
    tint: Color = Color.White,
    glyphSize: Dp = 21.dp,
    id: String = "",
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val press = rememberButtonPress(id)
    // State colour (torch red/slate, volume mode, send enable)
    // tweens 240ms, never pops (study §8/§10).
    val animatedBg by animateColorAsState(
        targetValue = bg, animationSpec = tween(240, easing = FastOutSlowIn),
        label = "circleBg"
    )
    val animatedTint by animateColorAsState(
        targetValue = tint, animationSpec = tween(240, easing = FastOutSlowIn),
        label = "circleTint"
    )
    Box(
        modifier.size(size)
            .graphicsLayer { scaleX = press.scale; scaleY = press.scale }
            .clip(CircleShape)
            .background(
                if (press.pressed) {
                    animatedBg.copy(
                        alpha = (animatedBg.alpha + 0.08f).coerceAtMost(1f)
                    )
                } else animatedBg
            )
            .clickable(
                interactionSource = press.interaction,
                indication = null
            ) {
                buttonTapped(context, id.ifBlank { "circle_${glyph.name}" })
                onClick()
            },
        contentAlignment = Alignment.Center
    ) {
        AnimatedGlyphIcon(glyph, animatedTint, glyphSize)
    }
}


/**
 * Scalloped/flower power button (v4.2.1, Shorts flashlight card:
 * larger scalloped red circle, slate when off). Path from the same
 * curly-ring math (MorphMath.curlyRadius, 8 lobes).
 */
@Composable
fun ScallopedButton(
    glyph: Glyph,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    bg: Color = Tokens.FlashRed,
    tint: Color = Color.White,
    glyphSize: Dp = 22.dp,
    id: String = "",
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val press = rememberButtonPress(id)
    val animatedBg by animateColorAsState(
        targetValue = bg, animationSpec = tween(240, easing = FastOutSlowIn),
        label = "scallopedBg"
    )
    Box(
        modifier.size(size)
            .graphicsLayer { scaleX = press.scale; scaleY = press.scale }
            .clickable(
                interactionSource = press.interaction,
                indication = null
            ) {
                buttonTapped(context, id.ifBlank { "scalloped_${glyph.name}" })
                onClick()
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val centre = Offset(this.size.width / 2, this.size.height / 2)
            val baseR = this.size.minDimension * 0.44f
            val amp = this.size.minDimension * 0.055f
            val path = Path()
            val steps = 144
            for (i in 0..steps) {
                val angle = i.toFloat() / steps * 2f * PI.toFloat()
                val r = MorphMath.curlyRadius(baseR, amp, 8, angle, 0f)
                val x = centre.x + r * cos(angle)
                val y = centre.y + r * sin(angle)
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            drawPath(path, animatedBg)
        }
        AnimatedGlyphIcon(glyph, tint, glyphSize)
    }
}

@Composable
fun PillActionButton(
    text: String,
    modifier: Modifier = Modifier,
    glyph: Glyph? = null,
    bg: Color = Tokens.NavButton,
    fg: Color = Color.White,
    id: String = "",
    height: Dp = 44.dp,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val press = rememberButtonPress(id, pressScale = 0.97f)
    val animatedBg by animateColorAsState(
        targetValue = bg, animationSpec = tween(240, easing = FastOutSlowIn),
        label = "pillActionBg"
    )
    val animatedFg by animateColorAsState(
        targetValue = fg, animationSpec = tween(240, easing = FastOutSlowIn),
        label = "pillActionFg"
    )
    Box(
        modifier.height(height)
            .graphicsLayer { scaleX = press.scale; scaleY = press.scale }
            .clip(RoundedCornerShape(50))
            .background(
                if (press.pressed) {
                    animatedBg.copy(
                        alpha = (animatedBg.alpha + 0.08f).coerceAtMost(1f)
                    )
                } else animatedBg
            )
            .clickable(
                interactionSource = press.interaction,
                indication = null
            ) {
                buttonTapped(context, id.ifBlank { "pill_$text" })
                onClick()
            },
        contentAlignment = Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (glyph != null) {
                AnimatedGlyphIcon(glyph, animatedFg, 16.dp)
                Spacer(Modifier.width(6.dp))
            }
            Text(
                text, color = animatedFg, fontFamily = IslandFont,
                fontWeight = FontWeight.SemiBold, fontSize = 14.sp
            )
        }
    }
}

fun formatMs(ms: Long): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    val m = totalSec / 60
    val s = totalSec % 60
    return if (m >= 60) {
        val h = m / 60
        "%d:%02d:%02d".format(h, m % 60, s)
    } else {
        "%d:%02d".format(m, s)
    }
}
