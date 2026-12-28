package dev.m0browser.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import dev.m0browser.R
import kotlin.math.atan2
import kotlin.math.sin

// Coordinates in the supplied 1254 px mark. Only the pointer travels. The wordmark,
// compass and reflections always come from the actual launcher artwork.
private const val LogoPixels = 1254f
private const val Crop = 1.19f
private const val Tile = .56f
private val pivot = Offset(335f, 648f)
private val violet = Color(0xFF7743FF)
private val arrowInk = Brush.linearGradient(
    listOf(Color(0xFF9775FC), Color(0xFF6330FC), Color(0xFF34169F)),
    Offset(212f, 587f), Offset(359f, 744f),
)

private fun pointer() = Path().apply {
    moveTo(178f, 653f)
    cubicTo(260f, 614f, 392f, 570f, 475f, 557f)
    cubicTo(426f, 620f, 377f, 688f, 324f, 765f)
    cubicTo(324f, 719f, 336f, 672f, 309f, 660f)
    cubicTo(291f, 649f, 254f, 653f, 178f, 653f)
    close()
}

// A single bend, arriving on the same upward bearing as the arrowhead.
private fun approach(t: Float): Offset {
    val u = 1f - t
    return Offset(
        -.91f * u * u * u - 3f * (.36f * t * u * u + .25f * t * t * u),
        .36f * u * u * u + 3f * (.65f * t * u * u + .17f * t * t * u),
    )
}

@Composable
internal fun BoxScope.RabFlight(intro: State<Float>, tint: State<Color>) {
    val shape = RoundedCornerShape(27)
    val pointer = remember { pointer() }
    val cutout = remember { Path().apply {
        // Inset inside the white face, clear of the dark stem of the R.
        moveTo(153f, 660f)
        cubicTo(239f, 608f, 416f, 552f, 490f, 550f)
        lineTo(319f, 779f)
        lineTo(309f, 684f)
        lineTo(271f, 664f)
        close()
    } }
    Box(Modifier.fillMaxSize(Tile).graphicsLayer {
        val reveal = SafariMotion.smooth((intro.value - .21f) / .37f)
        alpha = reveal
        scaleX = .89f + .11f * reveal
        scaleY = scaleX
        rotationZ = -6f * (1f - reveal)
    }.shadow(14.dp, shape, clip = false, ambientColor = tint.value, spotColor = tint.value)
        .clip(shape).background(Color(0xFFF6F6FE)).testTag("welcome_logo")) {
        Image(painterResource(R.drawable.rab_logo), null, Modifier.fillMaxSize().graphicsLayer {
            scaleX = Crop
            scaleY = Crop
        }.drawWithContent {
            if (intro.value >= .71f) drawContent() else {
                val factor = size.width / LogoPixels
                withTransform({ scale(factor, factor, Offset.Zero) }) {
                    clipPath(cutout, ClipOp.Difference) {
                        withTransform({ scale(1f / factor, 1f / factor, Offset.Zero) }) {
                            this@drawWithContent.drawContent()
                        }
                    }
                }
            }
        })
        Box(Modifier.matchParentSize().border(1.dp, Color.White.copy(.76f), shape))
    }
    Canvas(Modifier.matchParentSize()) {
        val phase = intro.value
        if (phase >= .78f) return@Canvas
        val span = size.minDimension
        val unit = span * Tile * Crop / LogoPixels
        val destination = center + (pivot - Offset(LogoPixels / 2f, LogoPixels / 2f)) * unit
        val t = SafariMotion.smooth((phase + .025f) / .735f)
        val opacity = SafariMotion.smooth(phase / .10f) * (1f - SafariMotion.smooth((phase - .71f) / .07f))
        val here = destination + approach(t) * span
        val direction = approach((t + .005f).coerceAtMost(1f)) - approach((t - .005f).coerceAtLeast(0f))
        val heading = (atan2(direction.y, direction.x) * 57.29578f + 34f) * (1f - SafariMotion.smooth((t - .68f) / .32f))
        val lift = sin(t * 3.1415927f).coerceAtLeast(0f)
        val zoom = unit * (1f + .94f * (1f - SafariMotion.smooth((t - .27f) / .73f)))
        var previous = here
        for (i in 1..14) {
            val k = 1f - i / 15f
            val point = destination + approach((t - i * .021f).coerceAtLeast(0f)) * span
            drawLine(violet.copy(.24f * k * lift), previous, point, span * .029f * k, StrokeCap.Round)
            previous = point
        }
        if (lift > 0f) {
            val r = span * .27f
            drawCircle(Brush.radialGradient(listOf(violet.copy(.40f * lift), Color.Transparent), here, r), r, here)
        }
        withTransform({
            translate(here.x, here.y)
            rotate(heading, Offset.Zero)
            scale(zoom, zoom, Offset.Zero)
            translate(-pivot.x, -pivot.y)
        }) { drawPath(pointer, arrowInk, alpha = opacity) }
    }
}
