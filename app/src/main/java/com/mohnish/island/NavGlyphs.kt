package com.mohnish.island

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin

/**
 * Turn-arrow glyph set (FIX425-NAV-REFERENCE §4): 11 hand vector
 * paths in a 24x24 viewport, stroke-based, left = mirror of right.
 * Never a rotated single arrow.
 */
@Composable
fun ManeuverGlyph(
    maneuver: NavParseLogic.Maneuver,
    tint: Color = Color.White,
    size: Dp = 24.dp,
    modifier: Modifier = Modifier
) {
    val (family, mirrored) = NavParseLogic.glyphFor(maneuver)
    Canvas(modifier.size(size)) {
        val unit = this.size.width / 24f
        val strokeW = 2.6f * unit * (24f / size.value).coerceIn(0.85f, 1.15f)
        fun o(x: Float, y: Float) = Offset(x * unit, y * unit)
        fun shaft(path: Path, alpha: Float = 1f) {
            drawPath(
                path, tint.copy(alpha = alpha),
                style = Stroke(
                    width = strokeW, cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
            )
        }
        fun head(tipX: Float, tipY: Float, dirDeg: Float, alpha: Float = 1f) {
            val rad = Math.toRadians(dirDeg.toDouble())
            val dx = cos(rad).toFloat(); val dy = sin(rad).toFloat()
            val px = -dy; val py = dx
            val len = 6.2f; val half = 3.4f
            val baseX = tipX - dx * len; val baseY = tipY - dy * len
            val p = Path().apply {
                moveTo(tipX * unit, tipY * unit)
                lineTo((baseX + px * half) * unit, (baseY + py * half) * unit)
                lineTo((baseX - px * half) * unit, (baseY - py * half) * unit)
                close()
            }
            drawPath(p, tint.copy(alpha = alpha))
        }
        fun pin() {
            val p = Path().apply {
                moveTo(12f * unit, 21.5f * unit)
                cubicTo(
                    12f * unit, 21.5f * unit, 5.5f * unit, 15f * unit,
                    5.5f * unit, 10f * unit
                )
                cubicTo(
                    5.5f * unit, 6f * unit, 8.4f * unit, 3f * unit,
                    12f * unit, 3f * unit
                )
                cubicTo(
                    15.6f * unit, 3f * unit, 18.5f * unit, 6f * unit,
                    18.5f * unit, 10f * unit
                )
                cubicTo(
                    18.5f * unit, 15f * unit, 12f * unit, 21.5f * unit,
                    12f * unit, 21.5f * unit
                )
                close()
            }
            drawPath(p, tint)
            drawCircle(Color.Black, 2.6f * unit, o(12f, 10f))
        }
        val draw: () -> Unit = {
            when (family) {
                "straight" -> {
                    shaft(Path().apply {
                        moveTo(12f * unit, 21f * unit)
                        lineTo(12f * unit, 7f * unit)
                    })
                    head(12f, 3.2f, -90f)
                }
                "slight" -> {
                    shaft(Path().apply {
                        moveTo(9f * unit, 21f * unit)
                        cubicTo(
                            9f * unit, 15f * unit, 11f * unit, 11f * unit,
                            14.6f * unit, 7.4f * unit
                        )
                    })
                    head(17f, 4.2f, -52f)
                }
                "turn" -> {
                    shaft(Path().apply {
                        moveTo(8f * unit, 21f * unit)
                        lineTo(8f * unit, 11f * unit)
                        quadraticBezierTo(
                            8f * unit, 8f * unit, 11f * unit, 8f * unit
                        )
                        lineTo(16.5f * unit, 8f * unit)
                    })
                    head(20.5f, 8f, 0f)
                }
                "sharp" -> {
                    shaft(Path().apply {
                        moveTo(7f * unit, 21f * unit)
                        lineTo(7f * unit, 11f * unit)
                        quadraticBezierTo(
                            7f * unit, 6.5f * unit, 11.5f * unit, 6.5f * unit
                        )
                        quadraticBezierTo(
                            15f * unit, 6.5f * unit, 15.8f * unit, 10.5f * unit
                        )
                    })
                    head(17.6f, 14.8f, 68f)
                }
                "uturn" -> {
                    shaft(Path().apply {
                        moveTo(16f * unit, 21f * unit)
                        lineTo(16f * unit, 11f * unit)
                        arcTo(
                            Rect(o(8f, 7f), o(16f, 15f)),
                            0f, -180f, false
                        )
                        lineTo(8f * unit, 15f * unit)
                    })
                    head(8f, 19f, 90f)
                }
                "roundabout" -> {
                    shaft(Path().apply {
                        arcTo(
                            Rect(o(6f, 8f), o(18f, 20f)),
                            -60f, 300f, false
                        )
                    })
                    shaft(Path().apply {
                        moveTo(16.2f * unit, 9.6f * unit)
                        lineTo(18.6f * unit, 6.4f * unit)
                    })
                    head(20.4f, 3.6f, -58f)
                }
                "merge" -> {
                    shaft(Path().apply {
                        moveTo(5f * unit, 21f * unit)
                        cubicTo(
                            5f * unit, 16f * unit, 9f * unit, 14f * unit,
                            13.2f * unit, 11.5f * unit
                        )
                    }, alpha = 0.55f)
                    shaft(Path().apply {
                        moveTo(14.5f * unit, 21f * unit)
                        lineTo(14.5f * unit, 7f * unit)
                    })
                    head(14.5f, 3.2f, -90f)
                }
                "fork" -> {
                    shaft(Path().apply {
                        moveTo(12f * unit, 21f * unit)
                        lineTo(12f * unit, 15f * unit)
                        cubicTo(
                            12f * unit, 11f * unit, 10f * unit, 9f * unit,
                            7.5f * unit, 6.5f * unit
                        )
                    }, alpha = 0.35f)
                    shaft(Path().apply {
                        moveTo(12f * unit, 21f * unit)
                        lineTo(12f * unit, 15f * unit)
                        cubicTo(
                            12f * unit, 11f * unit, 14f * unit, 9f * unit,
                            16.4f * unit, 7f * unit
                        )
                    })
                    head(18.6f, 4f, -55f)
                }
                "exit" -> {
                    shaft(Path().apply {
                        moveTo(8f * unit, 21f * unit)
                        lineTo(8f * unit, 6f * unit)
                    }, alpha = 0.35f)
                    shaft(Path().apply {
                        moveTo(8f * unit, 21f * unit)
                        lineTo(8f * unit, 14f * unit)
                        cubicTo(
                            8f * unit, 10f * unit, 12f * unit, 8f * unit,
                            15.8f * unit, 6.2f * unit
                        )
                    })
                    head(19.4f, 4.2f, -38f)
                }
                "arrive" -> {
                    pin()
                    val check = Path().apply {
                        moveTo(9.6f * unit, 10.2f * unit)
                        lineTo(11.4f * unit, 12f * unit)
                        lineTo(14.6f * unit, 8.2f * unit)
                    }
                    drawPath(
                        check, Color.White,
                        style = Stroke(
                            width = 1.9f * unit, cap = StrokeCap.Round,
                            join = StrokeJoin.Round
                        )
                    )
                }
                else -> pin() // unknown: never guess an arrow
            }
        }
        if (mirrored) {
            scale(scaleX = -1f, scaleY = 1f, pivot = center) { draw() }
        } else {
            draw()
        }
    }
}

/** Rerouting glyph: circular arrows (filmed top-right glyph). */
@Composable
fun RerouteGlyph(
    tint: Color = Color.White,
    size: Dp = 24.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier.size(size)) {
        val unit = this.size.width / 24f
        val strokeW = 2.4f * unit
        fun arc(start: Float, sweep: Float) {
            val p = Path().apply {
                arcTo(
                    Rect(
                        Offset(5f * unit, 5f * unit),
                        Offset(19f * unit, 19f * unit)
                    ), start, sweep, false
                )
            }
            drawPath(
                p, tint,
                style = Stroke(
                    width = strokeW, cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
            )
        }
        fun headAt(angleDeg: Float, dirDeg: Float) {
            val rad = Math.toRadians(angleDeg.toDouble())
            val tipX = 12f + 7f * cos(rad).toFloat()
            val tipY = 12f + 7f * sin(rad).toFloat()
            val d = Math.toRadians(dirDeg.toDouble())
            val dx = cos(d).toFloat(); val dy = sin(d).toFloat()
            val px = -dy; val py = dx
            val baseX = tipX - dx * 5f; val baseY = tipY - dy * 5f
            val p = Path().apply {
                moveTo(tipX * unit, tipY * unit)
                lineTo((baseX + px * 2.8f) * unit, (baseY + py * 2.8f) * unit)
                lineTo((baseX - px * 2.8f) * unit, (baseY - py * 2.8f) * unit)
                close()
            }
            drawPath(p, tint)
        }
        arc(-90f, 200f)
        headAt(110f, 200f)
        arc(90f, 200f)
        headAt(-70f, 20f)
    }
}
