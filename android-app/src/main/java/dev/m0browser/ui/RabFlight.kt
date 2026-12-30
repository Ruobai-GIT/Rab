package dev.m0browser.ui

import android.graphics.BitmapFactory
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.m0browser.R
import dev.m0browser.ui.RabIntro.ease
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private val violet = Color(0xFF7743FF)
private val frost = Color(0xFF8ADFFF)

/** The two faces meet along the spine from the notch to the tip. Work in the
 * supplied artwork's coordinates all the way through the handoff. */
private class Needle {
    private val wing = Path().apply {
        moveTo(309f, 660f)
        cubicTo(291f, 649f, 254f, 653f, 178f, 653f)
        cubicTo(260f, 614f, 392f, 570f, 475f, 557f)
        close()
    }
    private val pointer = Path().apply {
        moveTo(178f, 653f)
        cubicTo(260f, 614f, 392f, 570f, 475f, 557f)
        cubicTo(426f, 620f, 377f, 688f, 324f, 765f)
        cubicTo(324f, 719f, 336f, 672f, 309f, 660f)
        cubicTo(291f, 649f, 254f, 653f, 178f, 653f)
        close()
    }
    private val enamel = Brush.linearGradient(
        listOf(Color(0xFFB49BFF), Color(0xFF6935FF), Color(0xFF321398)),
        Offset(212f, 587f), Offset(359f, 744f),
    )
    private val iridescence = Brush.linearGradient(
        listOf(frost, Color(0xFFAB83FF), Color(0xFF7443FF), Color(0xFFE6E8FF)),
        Offset(194f, 650f), Offset(477f, 571f),
    )
    private val light = Brush.radialGradient(listOf(violet.copy(.12f), violet.copy(0f)), Offset.Zero, 225f)
    private val reflection = Brush.linearGradient(
        listOf(frost.copy(0f), frost.copy(.36f), Color.White.copy(.88f), Color.White.copy(.12f), frost.copy(0f)),
        Offset(0f, 650f), Offset(138f, 688f),
    )
    private val outline = Stroke(1.4f)

    fun draw(scope: DrawScope, ms: Float) = with(scope) {
        // Let the sky cover the previous page before the leading edge catches light.
        val alpha = ease(ms, RabIntro.NeedleStart, RabIntro.NeedleVisible) *
            (1f - ease(ms, RabIntro.NeedleFade, RabIntro.NeedleEnd))
        if (alpha == 0f) return@with
        val span = size.minDimension
        val here = center + RabIntro.point(ms) * span
        val u = ease(ms, RabIntro.FlightStart, RabIntro.Dock)
        val open = ease(ms, RabIntro.UnfoldStart, RabIntro.UnfoldEnd)
        val flatten = ease(u, .79f, 1f)
        val bank = 1.18f * (1f - open) + .72f * sin(u * 6.2831855f) * (1f - flatten)
        val depth = 1f + 1.06f * (1f - ease(u, 0f, .39f)) + .28f *
            (ease(u, .45f, .76f) - ease(u, .76f, 1f))
        val yaw = RabIntro.bearing(ms) - 48f * (1f - open)
        val zoom = span * RabIntro.UnitScale * depth
        val gloss = alpha * (1f - flatten)
        withTransform({
            translate(here.x, here.y)
            rotate(yaw, Offset.Zero)
            scale(zoom, zoom, Offset.Zero)
        }) {
            drawCircle(light, 225f, Offset.Zero, alpha = gloss)
            withTransform({
                scale(1f, cos(bank), Offset.Zero)
                rotate(33.024f, Offset.Zero)
                translate(-RabIntro.pivot.x, -RabIntro.pivot.y)
            }) {
                drawPath(pointer, enamel, alpha)
                drawPath(wing, iridescence, gloss * (.58f + .18f * sin(bank)))
                drawLine(Color.White, Offset(309f, 660f), Offset(475f, 557f), 1.65f, alpha = gloss * .78f)
                // One narrow glint passes along the folded faces as they open.
                // Clip the light to the actual contour, including the notch.
                val gleam = ease(ms, RabIntro.GleamStart, RabIntro.GleamEnd)
                if (gleam > 0f && gleam < 1f) clipPath(pointer) {
                    withTransform({ translate(10f + 518f * gleam, 0f) }) {
                        drawRect(reflection, Offset(-60f, 530f), Size(260f, 260f), gloss * .44f)
                    }
                }
                drawPath(pointer, Color.White, gloss * .36f, style = outline)
            }
        }
    }
}

/** A continuous, tapered strip sampled in *time*, not at a fixed distance.
 * It stretches at speed and runs into the tip as the needle slows down. */
private class Wake {
    private val count = 40
    private val right = FloatArray((count + 1) * 2)
    private val fold = FloatArray(right.size)
    private val silk = Path()
    private val facet = Path()
    private val thread = Path()
    private val spectrum = Brush.linearGradient(
        listOf(Color(0xFF8050FF), Color(0xFFAB85F9), Color(0xFF7586FF), frost),
        Offset(-.46f, .18f), Offset(.39f, -.25f),
    )

    fun draw(scope: DrawScope, ms: Float) = with(scope) {
        val u = ease(ms, RabIntro.FlightStart, RabIntro.Dock)
        val opacity = ease(u, 0f, .13f) * (1f - ease(u, .83f, .998f))
        if (opacity <= 0f || size.minDimension <= 0f) return@with
        val duration = minOf(ms - RabIntro.Launch, RabIntro.WakeDuration)
        val sampleMs = duration / count
        silk.reset()
        facet.reset()
        thread.reset()
        val head = RabIntro.point(ms)
        var before = head
        var p = head
        silk.moveTo(head.x, head.y)
        facet.moveTo(head.x, head.y)
        thread.moveTo(head.x, head.y)
        for (i in 0..count) {
            val k = i.toFloat() / count
            val s = ease(ms - duration * k, RabIntro.FlightStart, RabIntro.Dock)
            // Carry the last two samples forward. No boxed points or per-frame list.
            val next = if (i == count) p else RabIntro.point(ms - duration * (i + 1) / count)
            val v = before - next
            val distance = v.getDistance()
            val normal = Offset(-v.y, v.x) / distance.coerceAtLeast(.000001f)
            // A stationary point leaves no wake. Reach full width at 2.1 dial
            // widths per second, measured across the two adjacent time samples.
            val stretch = ease(distance, 0f, 2.1f * 2f * sampleMs / 1000f)
            val twist = cos(5f * s)
            val width = .034f * (4f * k * (1f - k)) * (.44f + .56f * twist * twist) * stretch
            val edge = p + normal * width
            val inner = p - normal * width
            val crease = p + normal * (width * sin(9f * k + 7f * u))
            silk.lineTo(edge.x, edge.y)
            facet.lineTo(edge.x, edge.y)
            thread.lineTo(crease.x, crease.y)
            right[i * 2] = inner.x
            right[i * 2 + 1] = inner.y
            fold[i * 2] = crease.x
            fold[i * 2 + 1] = crease.y
            before = p
            p = next
        }
        for (i in count downTo 0) {
            silk.lineTo(right[2 * i], right[2 * i + 1])
            facet.lineTo(fold[2 * i], fold[2 * i + 1])
        }
        silk.close()
        facet.close()
        val span = size.minDimension
        withTransform({
            translate(scope.center.x, scope.center.y)
            scale(span, span, Offset.Zero)
        }) {
            drawPath(silk, spectrum, .23f * opacity)
            drawPath(facet, spectrum, .34f * opacity)
            drawPath(silk, Color.White, .38f * opacity, style = Stroke(.65.dp.toPx() / span))
            drawPath(thread, Color.White, .64f * opacity, style = Stroke(.95.dp.toPx() / span))
        }
    }
}

@Composable
private fun welcomeLogoPainter(hero: Dp): Painter {
    // Match size() and fillMaxSize() rounding, then allow 10% headroom
    // beyond the largest camera scale for tilt and texture filtering.
    val tilePx = with(LocalDensity.current) { (hero.roundToPx() * RabIntro.Tile).roundToInt() }
    val peakPx = tilePx * RabIntro.Crop * (1f + RabIntro.PullbackZoom)
    if (peakPx * 1.10f > RabIntro.Artwork / 2f) return painterResource(R.drawable.rab_logo)

    val resources = LocalContext.current.resources
    return remember(resources) {
        val options = BitmapFactory.Options().apply {
            inScaled = false
            inSampleSize = 2
        }
        BitmapFactory.decodeResource(resources, R.drawable.rab_logo, options)?.let { BitmapPainter(it.asImageBitmap()) }
    } ?: painterResource(R.drawable.rab_logo)
}

@Composable
internal fun BoxScope.RabFlight(intro: State<Float>, tint: State<Color>, hero: Dp) {
    val shape = RoundedCornerShape(27)
    val needle = remember { Needle() }
    val wake = remember { Wake() }
    // Both canvases draw into the same parent layer. Keep that clock alive
    // through the final transparent frame so the needle leaves no residue.
    val flightClock = intro.introWindow(RabIntro.NeedleStart, RabIntro.NeedleEnd)
    val glassClock = intro.introWindow(RabIntro.GlassStart, RabIntro.GlassEnd)
    val socketClock = intro.introWindow(RabIntro.Dock, RabIntro.NeedleFade)
    val shineClock = intro.introWindow(RabIntro.ShineStart, RabIntro.ShineEnd)
    // The ribbon slips behind the glass. Only the needle crosses its face.
    Canvas(Modifier.matchParentSize()) {
        val ms = flightClock.value
        if (ms > RabIntro.FlightStart && ms < RabIntro.Dock) wake.draw(this, ms)
    }
    // Keep the shadow inside the translucent render layer. Without this
    // margin Android crops it to a square until the first fully opaque frame.
    val margin = 34.dp
    Box(Modifier.fillMaxSize(RabIntro.Tile).glassLayer(outset = margin) {
        val reveal = ease(glassClock.value, RabIntro.GlassStart, RabIntro.GlassEnd)
        alpha = reveal
        rotationX = 27f * (1f - reveal)
        rotationZ = -9f * (1f - reveal)
        scaleX = .91f + .09f * reveal
        scaleY = scaleX
        translationY = (1f - reveal) * (size.height - 2 * margin.roundToPx()) * .12f
    }.shadow(14.dp, shape, clip = false, ambientColor = tint.value, spotColor = tint.value)
        .clip(shape).background(Color(0xFFF6F6FE)).testTag("welcome_logo")) {
        Image(welcomeLogoPainter(hero), null, Modifier.fillMaxSize().graphicsLayer {
            scaleX = RabIntro.Crop
            scaleY = RabIntro.Crop
        }.drawWithCache {
            // Fill only the white area occupied by the printed arrow. The live
            // needle sits on top until it is stationary and the ink is restored.
            val f = size.width / RabIntro.Artwork
            val socket = Path().apply {
                moveTo(153f * f, 660f * f)
                cubicTo(239f * f, 608f * f, 416f * f, 552f * f, 490f * f, 550f * f)
                lineTo(319f * f, 779f * f)
                lineTo(309f * f, 684f * f)
                lineTo(271f * f, 664f * f)
                close()
            }
            val seam = Brush.linearGradient(listOf(Color(0xFFF9F9FE), Color(0xFFF2F2FC)),
                Offset(290f * f, 560f * f), Offset(325f * f, 770f * f))
            onDrawWithContent {
                drawContent()
                val cover = 1f - ease(socketClock.value, RabIntro.Dock, RabIntro.NeedleFade)
                if (cover > 0f) drawPath(socket, seam, cover)
            }
        })
        Box(Modifier.matchParentSize().drawWithCache {
            val shine = Brush.linearGradient(listOf(Color.White.copy(0f), Color.White, Color.White.copy(0f)),
                Offset.Zero, Offset(size.width * .52f, size.height * .24f))
            onDrawBehind {
                val t = ease(shineClock.value, RabIntro.ShineStart, RabIntro.ShineEnd)
                if (t > 0f && t < 1f) {
                    val dx = size.width * (2.3f * t - .8f)
                    withTransform({ translate(dx, 0f) }) {
                        drawRect(shine, Offset(-dx, 0f), size, alpha = .14f)
                    }
                }
            }
        }.border(1.dp, Color.White.copy(.76f), shape))
    }
    Canvas(Modifier.matchParentSize()) {
        val ms = flightClock.value
        if (ms > RabIntro.NeedleStart && ms < RabIntro.NeedleEnd) needle.draw(this, ms)
    }
}
