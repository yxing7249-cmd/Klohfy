package com.mohnish.island

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Tinted-glass tokens (FIX425-MESSAGE-CALL §3.1). */
object MsgTokens {
    val BaseTop = Color(0xFF181E28)
    val BaseBottom = Color(0xFF0A0D12)
    val Answer = Color(0xFF1D873B)
    val AnswerDark = Color(0xFF14662C)
    val Decline = Color(0xFFD93025)
    val DeclineDark = Color(0xFFA8231B)
    const val RADIUS_DP = 38
}

fun accentLightOf(accent: Color): Color =
    Color(MessageCallLogic.accentLight(accent.toArgb()))

fun accentDarkOf(accent: Color): Color =
    Color(MessageCallLogic.accentDark(accent.toArgb()))

/**
 * Tinted-glass shell: accent radial glow (26%, centre at avatar)
 * over #181E28 -> #0A0D12 + top sheen + white-9% border, r38
 * (matches Tokens.CARD_RADIUS_DP so morph shell and card agree).
 */
@Composable
fun TintedShell(
    accent: Color,
    modifier: Modifier = Modifier,
    glowAlpha: Float = 0.26f,
    content: @Composable () -> Unit
) {
    Box(
        modifier
            .clip(RoundedCornerShape(MsgTokens.RADIUS_DP.dp))
            .background(
                Brush.verticalGradient(
                    listOf(MsgTokens.BaseTop, MsgTokens.BaseBottom)
                )
            )
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        accent.copy(alpha = glowAlpha),
                        accent.copy(alpha = 0f)
                    ),
                    center = Offset(52.dp.toPx(), 52.dp.toPx()),
                    radius = 190.dp.toPx()
                ),
                radius = 190.dp.toPx(),
                center = Offset(52.dp.toPx(), 52.dp.toPx())
            )
        }
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0f to Color.White.copy(alpha = 0.10f),
                    0.18f to Color.White.copy(alpha = 0f)
                )
            )
        )
        Box(
            Modifier.fillMaxSize().border(
                1.dp, Color.White.copy(alpha = 0.09f),
                RoundedCornerShape(MsgTokens.RADIUS_DP.dp)
            )
        )
        content()
    }
}

/**
 * Avatar order (owner addendum 2026-12-15): real sender photo,
 * else APP LOGO in the circle, initial only if truly nothing.
 */
@Composable
fun AvatarBadge(
    card: CardData,
    size: Dp,
    badge: Boolean = true,
    pulseRing: Boolean = false,
    modifier: Modifier = Modifier
) {
    val accent = card.accent
    val transition = rememberInfiniteTransition(label = "avatarPulse")
    val pulse by transition.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(
            tween(1_600, easing = LinearEasing), RepeatMode.Restart
        ),
        label = "pulse"
    )
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        if (pulseRing) {
            Box(
                Modifier.size(size + (pulse * 12).dp)
                    .clip(CircleShape)
                    .border(
                        2.dp,
                        accent.copy(alpha = 0.60f * (1f - pulse) + 0.15f),
                        CircleShape
                    )
            )
        }
        val photo = card.artBitmap
        val source = AvatarLogic.choose(
            hasPhoto = photo != null,
            hasAppLogo = card.iconBitmap != null,
            hasTitle = card.title.isNotBlank()
        )
        when (source) {
            AvatarLogic.Source.PHOTO -> Image(
                photo!!.asImageBitmap(), null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().clip(CircleShape)
                    .border(2.dp, accent.copy(alpha = 0.60f), CircleShape)
                    .border(1.dp, Color.White.copy(alpha = 0.12f), CircleShape)
            )
            AvatarLogic.Source.APP_LOGO -> Image(
                card.iconBitmap!!.asImageBitmap(), null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().clip(CircleShape)
                    .border(2.dp, accent.copy(alpha = 0.60f), CircleShape)
                    .border(1.dp, Color.White.copy(alpha = 0.12f), CircleShape)
            )
            AvatarLogic.Source.INITIAL -> Box(
                Modifier.fillMaxSize().clip(CircleShape)
                    .background(
                        Brush.linearGradient(
                            listOf(accent, accentDarkOf(accent))
                        )
                    )
                    .border(2.dp, accent.copy(alpha = 0.60f), CircleShape)
                    .border(1.dp, Color.White.copy(alpha = 0.12f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    MessageCallLogic.initials(card.title),
                    color = Color.White, fontFamily = IslandFont,
                    fontWeight = FontWeight.Bold,
                    fontSize = (size.value * 0.36f).sp
                )
            }
            AvatarLogic.Source.NONE -> Box(
                Modifier.fillMaxSize().clip(CircleShape)
                    .background(accent.copy(alpha = 0.35f))
            )
        }
        if (badge && card.iconBitmap != null && photo != null) {
            Box(
                Modifier.align(Alignment.BottomEnd)
                    .offset(x = 2.dp, y = 2.dp)
                    .size(20.dp).clip(CircleShape)
                    .background(MsgTokens.BaseBottom)
                    .border(2.dp, MsgTokens.BaseBottom, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    card.iconBitmap!!.asImageBitmap(), null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().clip(CircleShape)
                )
            }
        }
    }
}

/** Small canvas glyphs missing from the vendored set. */
@Composable
fun VideoGlyph(tint: Color, size: Dp = 22.dp) {
    Canvas(Modifier.size(size)) {
        val u = this.size.width / 24f
        val body = Path().apply {
            moveTo(3f * u, 7f * u)
            lineTo(15f * u, 7f * u)
            lineTo(15f * u, 17f * u)
            lineTo(3f * u, 17f * u)
            close()
        }
        drawPath(body, tint)
        val lens = Path().apply {
            moveTo(15f * u, 10.5f * u)
            lineTo(21f * u, 7f * u)
            lineTo(21f * u, 17f * u)
            lineTo(15f * u, 13.5f * u)
            close()
        }
        drawPath(lens, tint)
    }
}

@Composable
fun SpeakerGlyph(tint: Color, size: Dp = 22.dp) {
    Canvas(Modifier.size(size)) {
        val u = this.size.width / 24f
        val cone = Path().apply {
            moveTo(4f * u, 10f * u)
            lineTo(8f * u, 10f * u)
            lineTo(14f * u, 5f * u)
            lineTo(14f * u, 19f * u)
            lineTo(8f * u, 14f * u)
            lineTo(4f * u, 14f * u)
            close()
        }
        drawPath(cone, tint)
        for (r in listOf(3.2f, 5.6f)) {
            drawArc(
                color = tint, startAngle = -55f, sweepAngle = 110f,
                useCenter = false,
                topLeft = Offset((15.5f - r) * u, (12f - r) * u),
                size = androidx.compose.ui.geometry.Size(
                    r * 2 * u, r * 2 * u
                ),
                style = Stroke(width = 1.9f * u, cap = StrokeCap.Round)
            )
        }
    }
}

@Composable
fun ArchiveGlyph(tint: Color, size: Dp = 16.dp) {
    Canvas(Modifier.size(size)) {
        val u = this.size.width / 24f
        val box = Path().apply {
            moveTo(4f * u, 8f * u)
            lineTo(20f * u, 8f * u)
            lineTo(20f * u, 20f * u)
            lineTo(4f * u, 20f * u)
            close()
            moveTo(3f * u, 4f * u)
            lineTo(21f * u, 4f * u)
            lineTo(21f * u, 8f * u)
            lineTo(3f * u, 8f * u)
            close()
        }
        drawPath(
            box, tint,
            style = Stroke(
                width = 2f * u, cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )
    }
}

@Composable
fun ChevronUpGlyph(tint: Color, size: Dp = 16.dp) {
    Canvas(Modifier.size(size)) {
        val u = this.size.width / 24f
        val p = Path().apply {
            moveTo(5f * u, 15f * u)
            lineTo(12f * u, 8f * u)
            lineTo(19f * u, 15f * u)
        }
        drawPath(
            p, tint,
            style = Stroke(width = 2.4f * u, cap = StrokeCap.Round)
        )
    }
}

/** Handset rotated for decline/end. */
@Composable
fun CallEndGlyph(tint: Color, size: Dp = 20.dp) {
    Box(
        Modifier.size(size).graphicsLayer { rotationZ = 135f },
        contentAlignment = Alignment.Center
    ) {
        GlyphIcon(Glyph.CALL, tint, size)
    }
}
