package com.mohnish.island

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin

/**
 * Animated quick-alert icon (v4.2.11): one self-designed motion
 * per capsule event, drawn in the left slot of the collapsed
 * pill. Each timeline settles still (see CapsuleIconAnimLogic);
 * the shell bounce + perimeter arc are untouched. Icon colour
 * rules stay as measured: [iconColour] is white or the event
 * colour, [CapsuleEvent.color] is the accent detail colour.
 */
@Composable
fun CapsuleAnimatedIcon(
    event: CapsuleEvent,
    elapsedMs: Long,
    iconColour: Color,
    btKind: BtKind? = null
) {
    val kind = CapsuleIconAnimLogic.kindFor(event.name)
    if (kind == null) {
        GlyphIcon(capsuleGlyph(event), iconColour, 18.dp)
        return
    }
    val p = CapsuleIconAnimLogic.progressAt(elapsedMs, kind)
    if (btKind != null) {
        BtDeviceIcon(
            btKind,
            connected = event.name.endsWith("_CONNECTED"),
            p = p, icon = iconColour, accent = event.color
        )
        return
    }
    if (kind == CapsuleIconAnimLogic.Kind.AIRPLANE_TAKEOFF ||
        kind == CapsuleIconAnimLogic.Kind.AIRPLANE_LAND
    ) {
        AirplaneIcon(kind, p, iconColour, event.color)
        return
    }
    Canvas(Modifier.size(24.dp)) {
        drawKind(kind, event, p, iconColour)
        if (CapsuleIconAnimLogic.hasSlash(kind)) {
            drawSlash(CapsuleIconAnimLogic.slashFraction(p))
        }
    }
}

@Composable
private fun AirplaneIcon(
    kind: CapsuleIconAnimLogic.Kind,
    p: Float,
    iconColour: Color,
    accent: Color
) {
    val takeoff = kind == CapsuleIconAnimLogic.Kind.AIRPLANE_TAKEOFF
    // Takeoff: plane climbs in from lower-left with a trail.
    // Landing: plane settles down, trail fades, slash draws.
    val dx = if (takeoff) -7f * (1f - p) else 3f * (1f - p)
    val dy = if (takeoff) 5f * (1f - p) - 1.5f * p else -4f * (1f - p)
    val rot = if (takeoff) -22f * (1f - p) else 14f * (1f - p)
    Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(24.dp)) {
            val u = size.minDimension / 24f
            val trailAlpha = if (takeoff) {
                CapsuleIconAnimLogic.phase(p, 0.15f, 0.8f)
            } else 1f - p
            if (trailAlpha > 0.02f) {
                for (i in 0..2) {
                    val y = (16f + i * 2.6f) * u
                    val len = (3f + i * 2f) * u *
                        if (takeoff) p else 1f
                    drawLine(
                        accent.copy(alpha = 0.75f * trailAlpha),
                        Offset(2.5f * u, y),
                        Offset(2.5f * u + len, y),
                        strokeWidth = 1.8f * u, cap = StrokeCap.Round
                    )
                }
            }
        }
        Box(
            Modifier.offset(x = dx.dp, y = dy.dp).graphicsLayer {
                rotationZ = rot
                alpha = 0.35f + 0.65f * p
            }
        ) {
            GlyphIcon(Glyph.AIRPLANE, iconColour, 19.dp)
        }
        if (CapsuleIconAnimLogic.hasSlash(kind)) {
            Canvas(Modifier.size(24.dp)) {
                drawSlash(CapsuleIconAnimLogic.slashFraction(p))
            }
        }
    }
}

// ---- drawing helpers (24-unit grid) ----

private fun DrawScope.u(): Float = size.minDimension / 24f
private fun DrawScope.pt(x: Float, y: Float): Offset =
    Offset(x * u(), y * u())

private fun DrawScope.stroke(w: Float = 2.1f) = Stroke(
    width = w * u(), cap = StrokeCap.Round, join = StrokeJoin.Round
)

private fun DrawScope.drawSlash(fraction: Float) {
    if (fraction <= 0.01f) return
    val a = pt(5f, 5f)
    val b = pt(5f + 14f * fraction, 5f + 14f * fraction)
    drawLine(Color.Black, a, b, strokeWidth = 4.4f * u(), cap = StrokeCap.Round)
    drawLine(
        Color(CapsulePolishLogic.SLASH_RED_ARGB), a, b,
        strokeWidth = 2.2f * u(), cap = StrokeCap.Round
    )
}

/** Draw polyline segments up to [fraction] of the whole. */
private fun DrawScope.drawSegments(
    segments: List<Pair<Pair<Float, Float>, Pair<Float, Float>>>,
    fraction: Float,
    colour: Color,
    width: Float = 2.1f
) {
    if (fraction <= 0.01f) return
    val total = segments.size.toFloat()
    segments.forEachIndexed { i, (a, b) ->
        val local = (fraction * total - i).coerceIn(0f, 1f)
        if (local <= 0f) return@forEachIndexed
        drawLine(
            colour, pt(a.first, a.second),
            pt(
                a.first + (b.first - a.first) * local,
                a.second + (b.second - a.second) * local
            ),
            strokeWidth = width * u(), cap = StrokeCap.Round
        )
    }
}

private fun DrawScope.arcAbove(
    centre: Pair<Float, Float>,
    radius: Float,
    colour: Color,
    sweep: Float = 130f,
    width: Float = 2.1f
) {
    drawArc(
        colour, startAngle = 270f - sweep / 2f, sweepAngle = sweep,
        useCenter = false,
        topLeft = pt(centre.first - radius, centre.second - radius),
        size = Size(radius * 2 * u(), radius * 2 * u()),
        style = stroke(width)
    )
}

private fun DrawScope.crescent(
    cx: Float, cy: Float, r: Float, colour: Color, alpha: Float = 1f
) {
    drawCircle(colour.copy(alpha = alpha), r * u(), pt(cx, cy))
    // Pill shell is black; the offset cutout makes the crescent.
    drawCircle(Color.Black, r * 0.82f * u(), pt(cx + r * 0.45f, cy - r * 0.28f))
}

private fun DrawScope.sparkle(
    cx: Float, cy: Float, r: Float, colour: Color, alpha: Float
) {
    if (alpha <= 0.02f) return
    drawLine(
        colour.copy(alpha = alpha), pt(cx - r, cy), pt(cx + r, cy),
        strokeWidth = 1.5f * u(), cap = StrokeCap.Round
    )
    drawLine(
        colour.copy(alpha = alpha), pt(cx, cy - r), pt(cx, cy + r),
        strokeWidth = 1.5f * u(), cap = StrokeCap.Round
    )
}

private fun DrawScope.bell(colour: Color, clapperDx: Float) {
    val path = Path().apply {
        moveTo(12f * u(), 4.5f * u())
        cubicTo(
            8.6f * u(), 4.5f * u(), 6.8f * u(), 7.4f * u(),
            6.8f * u(), 11f * u()
        )
        lineTo(6.8f * u(), 14.5f * u())
        lineTo(5.2f * u(), 17.5f * u())
        lineTo(18.8f * u(), 17.5f * u())
        lineTo(17.2f * u(), 14.5f * u())
        lineTo(17.2f * u(), 11f * u())
        cubicTo(
            17.2f * u(), 7.4f * u(), 15.4f * u(), 4.5f * u(),
            12f * u(), 4.5f * u()
        )
        close()
    }
    drawPath(path, colour)
    drawCircle(colour, 1.15f * u(), pt(12f, 3.6f))
    drawCircle(colour, 1.7f * u(), pt(12f + clapperDx, 20f))
}

/** One original earbud: round head, ear tip, angled stem. */
private fun DrawScope.drawBud(
    mirror: Boolean,
    colour: Color,
    accent: Color,
    alpha: Float
) {
    val dir = if (mirror) 1f else -1f
    val cx = if (mirror) 16.2f else 7.8f
    val budPivot = pt(cx, 12f)
    withTransform({
        rotate(dir * 14f, pivot = budPivot)
    }) {
        // Stem
        drawRoundRect(
            colour.copy(alpha = alpha),
            topLeft = pt(cx - 1.5f, 11f),
            size = Size(3f * u(), 9.5f * u()),
            cornerRadius = CornerRadius(1.5f * u())
        )
        // Head
        drawCircle(colour.copy(alpha = alpha), 4.1f * u(), pt(cx, 8.6f))
        // Ear tip pointing outward
        drawCircle(
            colour.copy(alpha = alpha), 1.9f * u(),
            pt(cx + dir * 3.4f, 7.6f)
        )
        // Inner detail + stem light
        drawCircle(
            accent.copy(alpha = alpha * 0.9f), 1.35f * u(),
            pt(cx - dir * 0.8f, 8.2f)
        )
        drawCircle(
            accent.copy(alpha = alpha), 0.85f * u(), pt(cx, 18.6f)
        )
    }
}

private fun DrawScope.drawKind(
    kind: CapsuleIconAnimLogic.Kind,
    event: CapsuleEvent,
    p: Float,
    icon: Color
) {
    val accent = event.color
    val phase = CapsuleIconAnimLogic::phase
    when (kind) {
        CapsuleIconAnimLogic.Kind.BATTERY_DRAIN -> {
            // Fill drains full -> low, colour green -> red,
            // "!" pops in at the end.
            val level = CapsuleIconAnimLogic.batteryLevel(event.name)
            val fill = 0.92f + (level - 0.92f) * p
            val fillColour = lerp(
                Color(0xFF30E15D), Color(0xFFFF2D55),
                phase(p, 0.1f, 0.9f)
            )
            drawRoundRect(
                Color.White.copy(alpha = 0.9f),
                topLeft = pt(2.5f, 8f),
                size = Size(16.5f * u(), 8f * u()),
                cornerRadius = CornerRadius(2.4f * u()),
                style = stroke(1.7f)
            )
            drawRoundRect(
                Color.White.copy(alpha = 0.9f),
                topLeft = pt(20f, 10.6f),
                size = Size(1.8f * u(), 2.8f * u()),
                cornerRadius = CornerRadius(0.9f * u())
            )
            drawRoundRect(
                fillColour,
                topLeft = pt(4f, 9.5f),
                size = Size(13.5f * fill * u(), 5f * u()),
                cornerRadius = CornerRadius(1.4f * u())
            )
            val bang = phase(p, 0.65f, 1f)
            if (bang > 0.02f) {
                drawLine(
                    Color.White.copy(alpha = bang),
                    pt(10.7f, 10f), pt(10.7f, 12.8f),
                    strokeWidth = 1.9f * u(), cap = StrokeCap.Round
                )
                drawCircle(
                    Color.White.copy(alpha = bang),
                    1.05f * u(), pt(10.7f, 14.4f)
                )
            }
        }
        CapsuleIconAnimLogic.Kind.LOCK_OPEN -> {
            // Shackle swings open around its right hinge.
            val hinge = pt(16.5f, 11.5f)
            withTransform({
                rotate(-34f * p, pivot = hinge)
            }) {
                drawArc(
                    icon, startAngle = 180f, sweepAngle = 180f,
                    useCenter = false,
                    topLeft = pt(7.5f, 3.5f),
                    size = Size(9f * u(), 9f * u()),
                    style = stroke(2.4f)
                )
            }
            drawRoundRect(
                icon, topLeft = pt(5.5f, 11f),
                size = Size(13f * u(), 9.5f * u()),
                cornerRadius = CornerRadius(2f * u())
            )
            drawCircle(Color.Black, 1.7f * u(), pt(12f, 14.8f))
            drawRoundRect(
                Color.Black, topLeft = pt(11.3f, 14.8f),
                size = Size(1.4f * u(), 3f * u()),
                cornerRadius = CornerRadius(0.7f * u())
            )
            sparkle(19.5f, 5f, 1.8f, accent, phase(p, 0.6f, 1f))
        }
        CapsuleIconAnimLogic.Kind.WIFI_RADIATE,
        CapsuleIconAnimLogic.Kind.WIFI_COLLAPSE -> {
            val on = kind == CapsuleIconAnimLogic.Kind.WIFI_RADIATE
            drawCircle(icon, 1.9f * u(), pt(12f, 18.5f))
            listOf(4.6f, 8.2f, 11.8f).forEachIndexed { i, r ->
                val a = if (on) {
                    phase(p, 0.12f * i, 0.45f + 0.18f * i)
                } else {
                    1f - phase(p, 0.1f * (2 - i), 0.55f + 0.12f * (2 - i))
                }
                if (a > 0.02f) {
                    arcAbove(
                        12f to 18.5f, r * (0.82f + 0.18f * a),
                        icon.copy(alpha = a), sweep = 130f * a
                    )
                }
            }
        }
        CapsuleIconAnimLogic.Kind.BUDS_IN,
        CapsuleIconAnimLogic.Kind.BUDS_OUT -> {
            // Original drawn earbuds pair: rotate/scale/spring
            // into the pill on connect, reverse on disconnect.
            val on = kind == CapsuleIconAnimLogic.Kind.BUDS_IN
            val rotation = if (on) {
                BudsLogic.connectRotationDeg(p)
            } else BudsLogic.disconnectRotationDeg(p)
            val scale = if (on) {
                BudsLogic.connectScale(p)
            } else BudsLogic.disconnectScale(p)
            val alpha = if (on) {
                BudsLogic.connectAlpha(p)
            } else BudsLogic.disconnectAlpha(p)
            val centre = pt(12f, 12f)
            withTransform({
                rotate(rotation, pivot = centre)
                scale(scale, scale, pivot = centre)
            }) {
                drawBud(mirror = false, icon, accent, alpha)
                drawBud(mirror = true, icon, accent, alpha)
            }
            if (on) {
                sparkle(20f, 4.5f, 1.7f, accent, phase(p, 0.65f, 1f))
                sparkle(4f, 19.5f, 1.3f, accent, phase(p, 0.75f, 1f))
            }
        }
        CapsuleIconAnimLogic.Kind.BLUETOOTH_DRAW,
        CapsuleIconAnimLogic.Kind.BLUETOOTH_ERASE -> {
            val on = kind == CapsuleIconAnimLogic.Kind.BLUETOOTH_DRAW
            val segments = listOf(
                (12f to 3f) to (12f to 21f),
                (12f to 3f) to (17.5f to 8f),
                (17.5f to 8f) to (7f to 16f),
                (7f to 16f) to (17.5f to 16f),
                (17.5f to 16f) to (12f to 21f),
                (7f to 8f) to (17.5f to 16f)
            )
            drawSegments(
                segments,
                if (on) p else 1f - 0.6f * p,
                icon.copy(alpha = if (on) 1f else 1f - 0.3f * p)
            )
        }
        CapsuleIconAnimLogic.Kind.HOTSPOT_WAVES,
        CapsuleIconAnimLogic.Kind.HOTSPOT_FADE -> {
            val on = kind == CapsuleIconAnimLogic.Kind.HOTSPOT_WAVES
            drawCircle(icon, 2.1f * u(), pt(12f, 15.5f))
            drawLine(
                icon, pt(12f, 17.6f), pt(12f, 20.5f),
                strokeWidth = 2.1f * u(), cap = StrokeCap.Round
            )
            for (i in 0..1) {
                val a = if (on) {
                    phase(p, 0.15f * i, 0.6f + 0.3f * i)
                } else {
                    1f - phase(p, 0.12f * (1 - i), 0.6f)
                }
                if (a > 0.02f) {
                    arcAbove(
                        12f to 15.5f,
                        (5.2f + i * 4f) * (0.8f + 0.2f * a) +
                            if (on) p * 1.2f else 0f,
                        icon.copy(alpha = a * (1f - i * 0.25f)),
                        sweep = 120f * a
                    )
                }
            }
        }
        CapsuleIconAnimLogic.Kind.VPN_SHIELD,
        CapsuleIconAnimLogic.Kind.VPN_SHIELD_OFF -> {
            val on = kind == CapsuleIconAnimLogic.Kind.VPN_SHIELD
            val shield = Path().apply {
                moveTo(12f * u(), 3f * u())
                lineTo(19f * u(), 5.6f * u())
                lineTo(19f * u(), 11f * u())
                cubicTo(
                    19f * u(), 16.5f * u(), 15.8f * u(), 19.6f * u(),
                    12f * u(), 21.2f * u()
                )
                cubicTo(
                    8.2f * u(), 19.6f * u(), 5f * u(), 16.5f * u(),
                    5f * u(), 11f * u()
                )
                lineTo(5f * u(), 5.6f * u())
                close()
            }
            val alpha = if (on) 0.4f + 0.6f * p else 1f - 0.25f * p
            drawPath(
                shield,
                accent.copy(alpha = 0.20f * if (on) p else 1f - p)
            )
            drawPath(shield, icon.copy(alpha = alpha), style = stroke(2f))
            val check = if (on) phase(p, 0.5f, 1f) else 1f - p
            drawSegments(
                listOf(
                    (8.6f to 12.2f) to (11f to 14.6f),
                    (11f to 14.6f) to (15.6f to 9.4f)
                ),
                check, if (on) accent else icon.copy(alpha = check),
                width = 2.3f
            )
        }
        CapsuleIconAnimLogic.Kind.DND_MOON,
        CapsuleIconAnimLogic.Kind.DND_MOON_OFF -> {
            val on = kind == CapsuleIconAnimLogic.Kind.DND_MOON
            val alpha = if (on) 0.35f + 0.65f * p else 1f - 0.4f * p
            drawArc(
                accent.copy(alpha = alpha), startAngle = -90f,
                sweepAngle = 360f * if (on) p else 1f,
                useCenter = false,
                topLeft = pt(3.5f, 3.5f),
                size = Size(17f * u(), 17f * u()),
                style = stroke(1.8f)
            )
            crescent(
                11.4f, 12f + if (on) (1f - p) * 2f else p * 2f,
                5.2f, icon, alpha
            )
            if (on) sparkle(16.5f, 7.5f, 1.6f, accent, phase(p, 0.6f, 1f))
        }
        CapsuleIconAnimLogic.Kind.BRIGHTNESS_RISE,
        CapsuleIconAnimLogic.Kind.BRIGHTNESS_FALL -> {
            val on = kind == CapsuleIconAnimLogic.Kind.BRIGHTNESS_RISE
            val ray = if (on) 0.25f + 0.75f * p else 1f - 0.7f * p
            val colour = if (on) accent else icon
            val rot = if (on) p * 24f else 0f
            drawCircle(
                colour.copy(alpha = if (on) 0.55f + 0.45f * p else 1f - 0.3f * p),
                (3.6f + if (on) p * 0.7f else 0f) * u(), pt(12f, 12f)
            )
            for (i in 0 until 8) {
                val a = (i * 45f + rot) * Math.PI.toFloat() / 180f
                val r0 = 6.2f
                val r1 = 6.2f + 3.4f * ray
                drawLine(
                    colour.copy(alpha = 0.35f + 0.65f * ray),
                    pt(12f + r0 * cos(a), 12f + r0 * sin(a)),
                    pt(12f + r1 * cos(a), 12f + r1 * sin(a)),
                    strokeWidth = 2f * u(), cap = StrokeCap.Round
                )
            }
        }
        CapsuleIconAnimLogic.Kind.DARK_MOON,
        CapsuleIconAnimLogic.Kind.DARK_MOON_OFF -> {
            val on = kind == CapsuleIconAnimLogic.Kind.DARK_MOON
            val alpha = if (on) 0.3f + 0.7f * p else 1f - 0.35f * p
            crescent(
                10.8f + if (on) (1f - p) * -2f else 0f,
                12.4f + if (on) (1f - p) * 2f else p * 1.6f,
                7f, if (on) accent else icon, alpha
            )
            if (on) {
                sparkle(17.5f, 6.5f, 1.9f, Color.White, phase(p, 0.45f, 0.9f))
                sparkle(19.5f, 12f, 1.4f, Color.White, phase(p, 0.65f, 1f))
            }
        }
        CapsuleIconAnimLogic.Kind.ROTATE_TURN,
        CapsuleIconAnimLogic.Kind.ROTATE_LOCK -> {
            val on = kind == CapsuleIconAnimLogic.Kind.ROTATE_TURN
            val sweep = if (on) 305f * p else 150f * p
            drawArc(
                icon, startAngle = -90f, sweepAngle = sweep,
                useCenter = false,
                topLeft = pt(4.5f, 4.5f),
                size = Size(15f * u(), 15f * u()),
                style = stroke(2.3f)
            )
            if (sweep > 12f) {
                val a = (-90f + sweep) * Math.PI.toFloat() / 180f
                val ex = 12f + 7.5f * cos(a)
                val ey = 12f + 7.5f * sin(a)
                val tx = -sin(a)
                val ty = cos(a)
                drawLine(
                    icon, pt(ex, ey),
                    pt(ex + tx * 3.4f - cos(a) * 1.8f, ey + ty * 3.4f - sin(a) * 1.8f),
                    strokeWidth = 2.3f * u(), cap = StrokeCap.Round
                )
                drawLine(
                    icon, pt(ex, ey),
                    pt(ex + tx * 3.4f + cos(a) * 1.8f, ey + ty * 3.4f + sin(a) * 1.8f),
                    strokeWidth = 2.3f * u(), cap = StrokeCap.Round
                )
            }
            if (!on) {
                // Small lock body pops in: rotation is locked.
                val pop = phase(p, 0.55f, 1f)
                if (pop > 0.02f) {
                    drawRoundRect(
                        icon.copy(alpha = pop),
                        topLeft = pt(9.2f, 10.6f),
                        size = Size(5.6f * u(), 4.6f * u()),
                        cornerRadius = CornerRadius(1f * u())
                    )
                    drawArc(
                        icon.copy(alpha = pop), startAngle = 180f,
                        sweepAngle = 180f, useCenter = false,
                        topLeft = pt(10.2f, 7.6f),
                        size = Size(3.6f * u(), 3.6f * u()),
                        style = stroke(1.6f)
                    )
                }
            }
        }
        CapsuleIconAnimLogic.Kind.BELL_SLASH -> {
            bell(icon.copy(alpha = 0.55f + 0.45f * p), 0f)
        }
        CapsuleIconAnimLogic.Kind.BELL_WAVES -> {
            val shake = CapsuleIconAnimLogic.swing(p, 4f) * 1.1f
            val shakePx = shake * u()
            withTransform({ translate(shakePx, 0f) }) {
                bell(icon, shake * 0.7f)
            }
            for (side in listOf(-1f, 1f)) {
                val a = phase(p, 0.15f, 0.85f)
                drawArc(
                    accent.copy(alpha = a * 0.9f),
                    startAngle = if (side < 0) 140f else -40f,
                    sweepAngle = 80f, useCenter = false,
                    topLeft = pt(12f + side * 6.5f - 3.4f, 8.6f),
                    size = Size(6.8f * u(), 6.8f * u()),
                    style = stroke(1.8f)
                )
            }
        }
        CapsuleIconAnimLogic.Kind.BELL_RING -> {
            val swing = CapsuleIconAnimLogic.swing(p, 2.5f)
            val bellPivot = pt(12f, 4f)
            withTransform({
                rotate(swing * 15f, pivot = bellPivot)
            }) {
                bell(icon, swing * 2.4f)
            }
            val a = phase(p, 0.2f, 0.9f)
            arcAbove(12f to 13f, 10.5f, accent.copy(alpha = a), sweep = 70f * a, width = 1.8f)
        }
        CapsuleIconAnimLogic.Kind.USB_PLUG,
        CapsuleIconAnimLogic.Kind.USB_UNPLUG -> {
            val on = kind == CapsuleIconAnimLogic.Kind.USB_PLUG
            val draw = if (on) p else 1f - 0.55f * p
            val alpha = if (on) 1f else 1f - 0.3f * p
            val colour = icon.copy(alpha = alpha)
            // USB trident draws bottom -> top; nodes pop in.
            drawSegments(
                listOf(
                    (12f to 20.5f) to (12f to 6f),
                    (12f to 13f) to (7f to 10.5f),
                    (12f to 15.5f) to (17f to 12.5f)
                ),
                draw, colour
            )
            val head = if (on) phase(p, 0.55f, 1f) else 1f - p
            if (head > 0.02f) {
                val tri = Path().apply {
                    moveTo(12f * u(), 3.2f * u())
                    lineTo(14.6f * u(), 7f * u())
                    lineTo(9.4f * u(), 7f * u())
                    close()
                }
                drawPath(tri, colour.copy(alpha = alpha * head))
            }
            val node = if (on) phase(p, 0.45f, 0.9f) else 1f - p
            if (node > 0.02f) {
                drawCircle(
                    colour.copy(alpha = alpha * node),
                    1.9f * node * u(), pt(6.6f, 9.6f)
                )
                drawRoundRect(
                    colour.copy(alpha = alpha * node),
                    topLeft = pt(15.6f, 10.2f),
                    size = Size(3.4f * node * u(), 3.4f * node * u()),
                    cornerRadius = CornerRadius(0.6f * u())
                )
            }
        }
        CapsuleIconAnimLogic.Kind.UPDATE,
        CapsuleIconAnimLogic.Kind.AIRPLANE_TAKEOFF,
        CapsuleIconAnimLogic.Kind.AIRPLANE_LAND -> {
            // Handled by their own composables above.
            GlyphIconPlaceholder(icon)
        }
    }
}

private fun DrawScope.GlyphIconPlaceholder(colour: Color) {
    drawCircle(colour, 2f * u(), pt(12f, 12f))
}

/**
 * Bluetooth device artwork (v4.2.11): each device kind rotates/
 * scales/springs into the pill on connect and reverses on
 * disconnect. All original drawn vectors, no brand assets.
 */
@Composable
private fun BtDeviceIcon(
    kind: BtKind,
    connected: Boolean,
    p: Float,
    icon: Color,
    accent: Color
) {
    Canvas(Modifier.size(24.dp)) {
        val rotation = if (connected) {
            BudsLogic.connectRotationDeg(p)
        } else BudsLogic.disconnectRotationDeg(p)
        val scale = if (connected) {
            BudsLogic.connectScale(p)
        } else BudsLogic.disconnectScale(p)
        val alpha = if (connected) {
            BudsLogic.connectAlpha(p)
        } else BudsLogic.disconnectAlpha(p)
        val centre = pt(12f, 12f)
        withTransform({
            rotate(rotation, pivot = centre)
            scale(scale, scale, pivot = centre)
        }) {
            drawBtDevice(kind, p, connected, icon, accent, alpha)
        }
        if (!connected) {
            drawSlash(CapsuleIconAnimLogic.slashFraction(p))
        }
    }
}

private fun DrawScope.drawBtDevice(
    kind: BtKind,
    p: Float,
    connected: Boolean,
    icon: Color,
    accent: Color,
    alpha: Float
) {
    val phase = CapsuleIconAnimLogic::phase
    val c = icon.copy(alpha = alpha)
    when (kind) {
        BtKind.BUDS -> {
            drawBud(mirror = false, icon, accent, alpha)
            drawBud(mirror = true, icon, accent, alpha)
            if (connected) {
                sparkle(20f, 4.5f, 1.7f, accent, phase(p, 0.65f, 1f))
            }
        }
        BtKind.HEADPHONES -> {
            drawArc(
                c, startAngle = 180f, sweepAngle = 180f,
                useCenter = false, topLeft = pt(5.5f, 4.5f),
                size = Size(13f * u(), 13f * u()), style = stroke(2.3f)
            )
            drawRoundRect(
                c, topLeft = pt(3.6f, 12.5f),
                size = Size(3.8f * u(), 7.5f * u()),
                cornerRadius = CornerRadius(1.8f * u())
            )
            drawRoundRect(
                c, topLeft = pt(16.6f, 12.5f),
                size = Size(3.8f * u(), 7.5f * u()),
                cornerRadius = CornerRadius(1.8f * u())
            )
            if (connected) {
                sparkle(12f, 8.5f, 1.7f, accent, phase(p, 0.65f, 1f))
            }
        }
        BtKind.SPEAKER -> {
            drawRoundRect(
                c, topLeft = pt(7f, 3.5f),
                size = Size(10f * u(), 17f * u()),
                cornerRadius = CornerRadius(2.6f * u())
            )
            // Woofer cone pulses once as it lands.
            val pulse = 1f + 0.22f *
                kotlin.math.sin(phase(p, 0.3f, 1f) * Math.PI.toFloat())
            drawCircle(
                accent.copy(alpha = alpha), 3.1f * pulse * u(), pt(12f, 14.5f)
            )
            drawCircle(Color.Black.copy(alpha = alpha), 1.4f * u(), pt(12f, 14.5f))
            drawCircle(
                accent.copy(alpha = alpha), 1.5f * u(), pt(12f, 7.5f)
            )
            if (connected) {
                arcAbove(
                    12f to 12f, 10.8f,
                    accent.copy(alpha = phase(p, 0.5f, 1f)),
                    sweep = 60f * phase(p, 0.5f, 1f), width = 1.8f
                )
            }
        }
        BtKind.WATCH -> {
            // Straps, face, hands sweep to time.
            drawRoundRect(
                c.copy(alpha = alpha * 0.75f), topLeft = pt(9.2f, 1.8f),
                size = Size(5.6f * u(), 20.4f * u()),
                cornerRadius = CornerRadius(2.4f * u())
            )
            drawRoundRect(
                c, topLeft = pt(6.8f, 6.2f),
                size = Size(10.4f * u(), 11.6f * u()),
                cornerRadius = CornerRadius(3.4f * u())
            )
            drawRoundRect(
                Color.Black.copy(alpha = alpha), topLeft = pt(8.2f, 7.6f),
                size = Size(7.6f * u(), 8.8f * u()),
                cornerRadius = CornerRadius(2.6f * u())
            )
            val handA = (-90f + 300f * phase(p, 0.2f, 1f)) *
                Math.PI.toFloat() / 180f
            drawLine(
                accent.copy(alpha = alpha), pt(12f, 12f),
                pt(12f + 2.8f * cos(handA), 12f + 2.8f * sin(handA)),
                strokeWidth = 1.7f * u(), cap = StrokeCap.Round
            )
            drawLine(
                Color.White.copy(alpha = alpha), pt(12f, 12f),
                pt(13.8f, 13.6f),
                strokeWidth = 1.7f * u(), cap = StrokeCap.Round
            )
            drawCircle(accent.copy(alpha = alpha), 0.9f * u(), pt(12f, 12f))
            // Crown
            drawRoundRect(
                c, topLeft = pt(17.4f, 10.4f),
                size = Size(1.7f * u(), 3.2f * u()),
                cornerRadius = CornerRadius(0.8f * u())
            )
        }
        BtKind.KEYBOARD -> {
            drawRoundRect(
                c, topLeft = pt(2.8f, 7f),
                size = Size(18.4f * u(), 10f * u()),
                cornerRadius = CornerRadius(2.4f * u())
            )
            // Keys pop in row by row.
            for (row in 0..1) {
                for (col in 0..4) {
                    val a = phase(
                        p, 0.25f + 0.09f * (row * 5 + col), 0.95f
                    )
                    if (a > 0.02f) {
                        drawRoundRect(
                            Color.Black.copy(alpha = alpha * a),
                            topLeft = pt(4.6f + col * 3.3f, 8.8f + row * 3.1f),
                            size = Size(2.3f * u(), 2.1f * u()),
                            cornerRadius = CornerRadius(0.6f * u())
                        )
                    }
                }
            }
            drawRoundRect(
                accent.copy(alpha = alpha), topLeft = pt(8f, 14.6f),
                size = Size(8f * u(), 1.7f * u()),
                cornerRadius = CornerRadius(0.85f * u())
            )
        }
        BtKind.MOUSE -> {
            drawRoundRect(
                c, topLeft = pt(7.4f, 3.2f),
                size = Size(9.2f * u(), 17.6f * u()),
                cornerRadius = CornerRadius(4.6f * u())
            )
            drawLine(
                Color.Black.copy(alpha = alpha * 0.55f),
                pt(12f, 3.6f), pt(12f, 10.5f),
                strokeWidth = 1.5f * u(), cap = StrokeCap.Round
            )
            // Scroll wheel rolls down once.
            val wheelY = 6.4f + 2.2f * phase(p, 0.3f, 1f)
            drawRoundRect(
                accent.copy(alpha = alpha), topLeft = pt(11.1f, wheelY),
                size = Size(1.8f * u(), 3.4f * u()),
                cornerRadius = CornerRadius(0.9f * u())
            )
        }
        BtKind.GAMEPAD -> {
            val body = Path().apply {
                moveTo(7f * u(), 8f * u())
                lineTo(17f * u(), 8f * u())
                cubicTo(
                    20.6f * u(), 8f * u(), 22.2f * u(), 12.5f * u(),
                    21.4f * u(), 16.8f * u()
                )
                cubicTo(
                    20.8f * u(), 19.6f * u(), 17.6f * u(), 19.8f * u(),
                    15.8f * u(), 17.6f * u()
                )
                lineTo(8.2f * u(), 17.6f * u())
                cubicTo(
                    6.4f * u(), 19.8f * u(), 3.2f * u(), 19.6f * u(),
                    2.6f * u(), 16.8f * u()
                )
                cubicTo(
                    1.8f * u(), 12.5f * u(), 3.4f * u(), 8f * u(),
                    7f * u(), 8f * u()
                )
                close()
            }
            drawPath(body, c)
            // D-pad
            drawLine(
                Color.Black.copy(alpha = alpha), pt(6.2f, 11f), pt(9.4f, 11f),
                strokeWidth = 1.9f * u(), cap = StrokeCap.Round
            )
            drawLine(
                Color.Black.copy(alpha = alpha), pt(7.8f, 9.4f), pt(7.8f, 12.6f),
                strokeWidth = 1.9f * u(), cap = StrokeCap.Round
            )
            // Buttons pop in one by one.
            val spots = listOf(
                16.6f to 9.8f, 18.6f to 11.8f,
                16.6f to 13.8f, 14.6f to 11.8f
            )
            spots.forEachIndexed { i, (x, y) ->
                val a = phase(p, 0.35f + 0.13f * i, 0.95f)
                if (a > 0.02f) {
                    drawCircle(
                        accent.copy(alpha = alpha * a),
                        1.15f * a * u(), pt(x, y)
                    )
                }
            }
            drawCircle(
                Color.Black.copy(alpha = alpha * 0.6f), 1f * u(), pt(12f, 14.6f)
            )
        }
        BtKind.CAR -> {
            // Side silhouette drives in; wheels turn.
            val drive = if (connected) (1f - p) * -3f else p * 2f
            val drivePx = drive * u()
            withTransform({ translate(drivePx, 0f) }) {
                val body = Path().apply {
                    moveTo(2.6f * u(), 15.5f * u())
                    lineTo(4.2f * u(), 11.8f * u())
                    lineTo(7.4f * u(), 11.2f * u())
                    lineTo(9.6f * u(), 7.6f * u())
                    lineTo(15.6f * u(), 7.6f * u())
                    lineTo(18.2f * u(), 11.2f * u())
                    lineTo(21.2f * u(), 12.4f * u())
                    lineTo(21.6f * u(), 15.5f * u())
                    close()
                }
                drawPath(body, c)
                drawRoundRect(
                    Color.Black.copy(alpha = alpha * 0.85f),
                    topLeft = pt(10.4f, 8.8f),
                    size = Size(4.6f * u(), 2.6f * u()),
                    cornerRadius = CornerRadius(0.8f * u())
                )
                drawCircle(
                    accent.copy(alpha = alpha), 1.1f * u(), pt(20.2f, 13.8f)
                )
                for (wx in listOf(7f, 17.4f)) {
                    drawCircle(
                        Color.Black.copy(alpha = alpha), 2.5f * u(), pt(wx, 16.4f)
                    )
                    val a = p * 260f * Math.PI.toFloat() / 180f
                    drawLine(
                        Color.White.copy(alpha = alpha),
                        pt(wx - 1.5f * cos(a), 16.4f - 1.5f * sin(a)),
                        pt(wx + 1.5f * cos(a), 16.4f + 1.5f * sin(a)),
                        strokeWidth = 1.5f * u(), cap = StrokeCap.Round
                    )
                    drawCircle(
                        accent.copy(alpha = alpha), 0.8f * u(), pt(wx, 16.4f)
                    )
                }
            }
            drawLine(
                c.copy(alpha = alpha * 0.5f), pt(2f, 19.6f), pt(22f, 19.6f),
                strokeWidth = 1.6f * u(), cap = StrokeCap.Round
            )
        }
        BtKind.GENERIC -> {
            // Bluetooth rune draws on (existing design).
            val segments = listOf(
                (12f to 3f) to (12f to 21f),
                (12f to 3f) to (17.5f to 8f),
                (17.5f to 8f) to (7f to 16f),
                (7f to 16f) to (17.5f to 16f),
                (17.5f to 16f) to (12f to 21f),
                (7f to 8f) to (17.5f to 16f)
            )
            drawSegments(
                segments,
                if (connected) p else 1f - 0.6f * p,
                c
            )
        }
    }
}

/**
 * Uninstall trash animation (v4.2.19 live alert): an app box
 * shrinks and drops into the bin, the lid closes with a squash,
 * then a soft poof. Plays once over [UninstallLogic.ANIM_MS] and
 * settles still; the card auto-removes after the hold.
 */
@Composable
fun UninstallTrashIcon(sizeDp: Int = 44) {
    var elapsedMs by remember {
        androidx.compose.runtime.mutableLongStateOf(0L)
    }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        val start = androidx.compose.runtime.withFrameMillis { it }
        while (elapsedMs < UninstallLogic.ANIM_MS + 60L) {
            androidx.compose.runtime.withFrameMillis {
                elapsedMs = it - start
            }
        }
    }
    val p = (elapsedMs.toFloat() / UninstallLogic.ANIM_MS)
        .coerceIn(0f, 1f)
    Canvas(Modifier.size(sizeDp.dp)) {
        val u = size.minDimension / 48f
        fun pt(x: Float, y: Float) = Offset(x * u, y * u)
        val box = UninstallLogic.boxPhase(p)
        val lid = UninstallLogic.lidPhase(p)
        val poof = UninstallLogic.poofPhase(p)
        val red = Color(0xFFFF453A)
        // App box: shrinks + falls into the bin mouth.
        if (box < 1f) {
            val boxSize = 15f * (1f - 0.72f * box)
            val cx = 24f
            val cy = 13f + 13f * box * box
            drawRoundRect(
                red.copy(alpha = 1f - 0.25f * box),
                topLeft = pt(cx - boxSize / 2f, cy - boxSize / 2f),
                size = Size(boxSize * u, boxSize * u),
                cornerRadius = CornerRadius(3.5f * u)
            )
            // App dot detail.
            drawCircle(
                Color.White.copy(alpha = 0.9f * (1f - box)),
                2.2f * (1f - box) * u + 0.4f * u,
                pt(cx, cy)
            )
        }
        // Bin body with a landing squash.
        val squash = if (lid in 0.55f..1f) {
            kotlin.math.sin((lid - 0.55f) / 0.45f * Math.PI)
                .toFloat() * 0.06f
        } else 0f
        val binPath = Path().apply {
            moveTo(15f * u, 25f * u)
            lineTo(17.2f * u, (42f + squash * 10f) * u)
            quadraticBezierTo(
                17.6f * u, 44.5f * u, 20.5f * u, 44.5f * u
            )
            lineTo(27.5f * u, 44.5f * u)
            quadraticBezierTo(
                30.4f * u, 44.5f * u, 30.8f * u,
                (42f + squash * 10f) * u
            )
            lineTo(33f * u, 25f * u)
            close()
        }
        drawPath(binPath, Color.White.copy(alpha = 0.92f))
        // Bin ribs.
        for (x in listOf(20.5f, 24f, 27.5f)) {
            drawLine(
                Color.Black.copy(alpha = 0.28f),
                pt(x, 29.5f), pt(x + (x - 24f) * 0.12f, 40.5f),
                strokeWidth = 1.8f * u, cap = StrokeCap.Round
            )
        }
        // Lid: open (tilted up) -> closes flat.
        val lidAngle = -26f * (1f - lid)
        withTransform({
            rotate(lidAngle, pivot = pt(33.5f, 23.5f))
        }) {
            drawRoundRect(
                Color.White,
                topLeft = pt(13f, 21.6f),
                size = Size(22f * u, 3.6f * u),
                cornerRadius = CornerRadius(1.8f * u)
            )
            drawRoundRect(
                Color.White,
                topLeft = pt(20.5f, 18.6f),
                size = Size(7f * u, 3.4f * u),
                cornerRadius = CornerRadius(1.6f * u)
            )
        }
        // Poof: soft ring + particles rising after the lid shuts.
        if (poof > 0.02f) {
            val ringR = 6f + 13f * poof
            drawCircle(
                red.copy(alpha = 0.35f * (1f - poof)),
                ringR * u, pt(24f, 20f),
                style = Stroke(width = 2f * u)
            )
            val spots = listOf(
                -11f to -6f, -5f to -11f, 4f to -12f,
                11f to -7f, 8f to 2f, -9f to 3f
            )
            spots.forEach { (dx, dy) ->
                drawCircle(
                    Color.White.copy(
                        alpha = 0.75f * (1f - poof) * poof * 4f
                            .coerceAtMost(1f)
                    ),
                    (1.6f + poof) * u,
                    pt(24f + dx * poof, 20f + dy * poof)
                )
            }
        }
    }
}
