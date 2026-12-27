package dev.m0browser.ui

import android.webkit.WebView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.IntState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import kotlin.math.abs
import kotlin.math.roundToInt

/** Observe a single overscroll on the stationary parent. Leave ordinary WebView scrolling,
 * native zoom and two-finger overview events alone. Short documents can be lifted too. */
@Composable
internal fun Modifier.footerGesture(
    view: WebView?, navSeq: ULong?, enabled: Boolean, raised: Boolean, onChange: (Boolean) -> Unit,
): Modifier {
    if (!enabled || view == null) return this
    val change by rememberUpdatedState(onChange)
    val isRaised by rememberUpdatedState(raised)
    // Chromium can reuse the same view when a link replaces the document mid-pull.
    return pointerInput(view, navSeq) {
        val pass = PointerEventPass.Initial
        val travel = 32.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = pass)
            if (down.type != PointerType.Touch) return@awaitEachGesture
            val lifting = !isRaised
            // A document with its own nested scroller can look like a one-screen page.
            // In that case only take over a pull near the bottom of the screen.
            if (lifting && down.position.y < size.height * .65f &&
                !view.canScrollVertically(1) && !view.canScrollVertically(-1)) return@awaitEachGesture
            var origin = down.position
            while (true) {
                val finger = awaitPointerEvent(pass).changes.singleOrNull() ?: break
                if (!finger.pressed || finger.isConsumed || !view.isShown) break
                if (lifting && view.canScrollVertically(1)) {
                    origin = finger.position
                    continue
                }
                val delta = finger.position - origin
                val dy = if (lifting) -delta.y else delta.y
                if (abs(delta.x) > travel && abs(delta.x) > abs(dy)) break
                if (dy >= travel && dy > abs(delta.x)) {
                    // Cancel Chromium's drag before moving its local coordinate system.
                    // Otherwise the translated pointer can scroll the last line away.
                    finger.consume()
                    change(lifting)
                    do {
                        val remaining = awaitPointerEvent(pass).changes
                        remaining.forEach { it.consume() }
                    } while (remaining.any { it.pressed })
                    break
                }
            }
        }
    }
}

/** Keep Chromium full height during normal browsing and move its actual hit targets
 * with the footer. With a web keyboard, resize from the bottom so the first field
 * stays visible. Continue the page's background colors under the floating controls. */
@Composable
internal fun Modifier.floatingPage(raised: Boolean, keyboard: Boolean, controlsHeight: IntState, overview: State<Float>): Modifier {
    val amount = animateFloatAsState(if (raised) 1f else 0f, tween(230, easing = SafariMotion.settle),
        label = "document end")
    val lifted by remember(amount) { derivedStateOf { amount.value > 0f } }
    if (!keyboard && !lifted) return this
    val navigation = WindowInsets.navigationBars
    val density = LocalDensity.current
    fun space(): Int {
        // The address keyboard can outlast the editor animation. Keep a lifted page
        // stationary behind both. A focused web field already has imePadding().
        if (keyboard) return controlsHeight.intValue
        val clearance = controlsHeight.intValue + navigation.getBottom(density)
        // Match the unshifted tab preview before the live document reaches its card.
        val visible = 1f - SafariMotion.hideControls(overview.value)
        return (clearance * amount.value * visible).roundToInt()
    }
    return clipToBounds().layout { measurable, constraints ->
        val reserve = if (keyboard) space().coerceAtMost(constraints.maxHeight) else 0
        val content = measurable.measure(constraints.offset(vertical = -reserve))
        layout(content.width, content.height + reserve) {
            content.place(0, if (keyboard) 0 else -space())
        }
    }.drawWithCache {
        // Draw Chromium only once, at full size. Replaying a clipped WebView can
        // cause it to discard visible tiles. Keep the samples in GPU layers owned
        // by this draw cache, including on Android 10 and 11 without RenderEffect.
        val page = obtainGraphicsLayer().apply { compositingStrategy = CompositingStrategy.Offscreen }
        // Prefilter only a narrow band. Keep the horizontal footprint small so
        // neighboring panels keep their own colors, including on Android 10.
        val band = minOf(44.dp.roundToPx(), size.height.roundToInt()).coerceAtLeast(1)
        val stride = Integer.highestOneBit(4.dp.roundToPx().coerceAtLeast(1))
        val guard = minOf(12.dp.roundToPx(), size.width.toInt() / 4).toFloat()
        val levels = List(stride.countTrailingZeroBits().coerceAtLeast(1)) {
            obtainGraphicsLayer().apply { compositingStrategy = CompositingStrategy.Offscreen }
        }
        // Take the per-channel median of three neighborhoods. This rejects a
        // glyph, radio button or separator crossing any one of the samples,
        // without assuming a light background or reading the WebView back to CPU.
        fun row(mode: BlendMode) = obtainGraphicsLayer().apply {
            compositingStrategy = CompositingStrategy.Offscreen
            blendMode = mode
        }
        val middleMin = row(BlendMode.Darken)
        val middleMax = row(BlendMode.Lighten)
        val farMin = row(BlendMode.Darken)
        val upper = row(BlendMode.Lighten)
        val median = row(BlendMode.SrcOver)
        onDrawWithContent {
            val extra = space()
            if (extra <= 0 || size.width < 1f || size.height < 1f) {
                drawContent()
            } else {
                page.record { this@onDrawWithContent.drawContent() }
                drawLayer(page)
                var bandLayer = page
                for (level in levels) {
                    val source = bandLayer
                    val width = source.size.width
                    val rows = minOf(source.size.height, band)
                    val target = IntSize(maxOf(1, width / 2), maxOf(1, rows / 2))
                    level.record(size = target) {
                        scale(size.width / width, size.height / rows, pivot = Offset.Zero) {
                            translate(top = (rows - source.size.height).toFloat()) { drawLayer(source) }
                        }
                    }
                    bandLayer = level
                }
                val strip = IntSize(bandLayer.size.width, 1)
                fun DrawScope.sample(fraction: Float) {
                    val y = ((bandLayer.size.height - 1) * fraction).roundToInt()
                    translate(top = -y.toFloat()) { drawLayer(bandLayer) }
                }
                // max(min(a, b), min(max(a, b), c)). Each intermediate buffer
                // is just one downsampled row. The source is recorded only once.
                middleMin.record(size = strip) { sample(.67f) }
                middleMax.record(size = strip) { sample(.67f) }
                farMin.record(size = strip) { sample(.15f) }
                upper.record(size = strip) {
                    sample(.94f)
                    drawLayer(middleMax)
                    drawLayer(farMin)
                }
                median.record(size = strip) {
                    sample(.94f)
                    drawLayer(middleMin)
                    drawLayer(upper)
                }
                translate(top = size.height) {
                    // Reflect a narrow strip at each end so a transient WebView scroll
                    // thumb never paints a stripe below the page. Keep the interior
                    // registered with the source, even on a split-color background.
                    fun paintStrip() {
                        scale(size.width / median.size.width, extra.toFloat(), pivot = Offset.Zero) { drawLayer(median) }
                    }
                    val right = size.width - guard
                    clipRect(left = guard, right = right, bottom = extra.toFloat()) { paintStrip() }
                    clipRect(right = guard, bottom = extra.toFloat()) {
                        scale(-1f, 1f, pivot = Offset(guard, 0f)) { paintStrip() }
                    }
                    clipRect(left = right, bottom = extra.toFloat()) {
                        scale(-1f, 1f, pivot = Offset(right, 0f)) { paintStrip() }
                    }
                }
            }
        }
    }
}
