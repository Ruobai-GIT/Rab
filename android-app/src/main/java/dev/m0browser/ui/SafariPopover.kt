package dev.m0browser.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy as BackdropStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.m0browser.BrowserPanel
import dev.m0browser.BrowserUiState
import dev.m0browser.BrowserViewModel
import kotlin.math.roundToInt

/** The temporary layer is owned by this composition, never by tab previews. Older
 * devices and private tabs get a denser tint without recording the page at all. */
@Composable
internal fun rememberMenuBackdrop(enabled: Boolean): GraphicsLayer? =
    if (enabled && Build.VERSION.SDK_INT >= 31) rememberGraphicsLayer() else null

internal fun Modifier.menuBackdrop(layer: GraphicsLayer?): Modifier = if (layer == null) this else drawWithContent {
    // Recording once prevents Chromium from redrawing just the blurred crop of the page.
    layer.compositingStrategy = BackdropStrategy.Offscreen
    layer.record { this@drawWithContent.drawContent() }
    drawLayer(layer)
}

/** Mask the scrolling content only. The glass stays continuous behind the curved rim.
 * At each end the mask fades away with the last few pixels of available scroll. */
private fun Modifier.menuScrollEdges(scroll: ScrollState): Modifier = drawWithCache {
    val extent = minOf(19.dp.toPx(), size.height / 5f).coerceAtLeast(1f)
    val ramp = listOf(Color.Black, Color.Black.copy(.92f), Color.Transparent)
    val top = Brush.verticalGradient(ramp, endY = extent)
    val bottom = Brush.verticalGradient(ramp.asReversed(), startY = size.height - extent)
    onDrawWithContent {
        drawContent()
        if (scroll.canScrollBackward) drawRect(top, alpha = SafariMotion.smooth(scroll.value / extent),
            blendMode = BlendMode.DstOut)
        if (scroll.canScrollForward) drawRect(bottom,
            alpha = SafariMotion.smooth((scroll.maxValue - scroll.value) / extent), blendMode = BlendMode.DstOut)
    }
}

/** Only the glass and its clipping window change size. The rows always use the
 * final menu width, font size and scroll range, even at the first visible pixel. */
private class MenuReveal(
    val anchor: Rect, val left: Int, val edge: Int, val width: Int, val up: Boolean,
    val seed: Int, val progress: State<Float>,
) {
    private val rise = CubicBezierEasing(.24f, .12f, .18f, 1f)
    // Establish the width early, then uncover the actions from the button outwards.
    private fun spread() = SafariMotion.settle.transform((progress.value / .66f).coerceIn(0f, 1f))
    fun offsetX() = ((anchor.center.x - left - seed * .5f) * (1f - spread())).roundToInt()
    fun offsetY(): Int {
        val start = anchor.center.y + (if (up) .5f else -.5f) * seed
        return ((start - edge) * (1f - SafariMotion.smooth(progress.value / .53f))).roundToInt()
    }

    fun window() = Modifier.layout { measurable, constraints ->
        val rows = measurable.measure(constraints)
        val w = (seed + (width - seed) * spread()).roundToInt().coerceIn(1, width)
        val h = (seed + (rows.height - seed) * rise.transform(progress.value)).roundToInt().coerceAtLeast(1)
        layout(w, h) {
            // The rim travels over the content. Never scale glyphs or wrap text to the opening.
            rows.place(-offsetX(), if (up) h - rows.height else 0)
        }
    }
}

private fun Modifier.revealEdge(reveal: MenuReveal): Modifier = drawWithCache {
    val depth = minOf(24.dp.toPx(), size.height * .35f).coerceAtLeast(1f)
    val mask = if (reveal.up) Brush.verticalGradient(listOf(Color.Black, Color.Transparent), endY = depth)
        else Brush.verticalGradient(listOf(Color.Transparent, Color.Black), startY = size.height - depth)
    onDrawWithContent {
        drawContent()
        if (reveal.progress.value < 1f) {
            drawRect(mask, alpha = SafariMotion.smooth((1f - reveal.progress.value) / .29f), blendMode = BlendMode.DstOut)
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun PagePopover(
    anchor: Rect, backdrop: GraphicsLayer?, state: BrowserUiState, model: BrowserViewModel,
    footerRaised: Boolean, toggleFooter: () -> Unit,
) {
    val progress = remember { Animatable(0f) }
    var closing by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    val origin = state.snapshot?.selectedTabId
    fun current(): Boolean {
        val live = model.uiState.value
        return live.panel == BrowserPanel.Page && live.snapshot?.selectedTabId == origin
    }
    fun close(action: (() -> Unit)? = null) {
        if (closing || !current()) return
        pending = action
        closing = true
    }
    fun complete() {
        if (!closing || !current()) return
        val action = pending
        pending = null
        model.dismissPanel()
        action?.invoke()
    }
    // Rotation can cancel the coroutine before the last frame of a confirmed tap.
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { complete() }
    BackHandler { close() }
    if (anchor.isEmpty) {
        // Wait for the actual icon on a newly attached window. Keep Back available.
        if (closing) SideEffect { complete() }
        return
    }
    LaunchedEffect(closing) {
        if (closing) {
            val duration = (205f * progress.value).roundToInt()
            progress.animateTo(0f, tween(duration, easing = CubicBezierEasing(.26f, .53f, .42f, .81f)))
            complete()
        } else {
            progress.animateTo(1f, tween((296f * (1f - progress.value)).roundToInt(), easing = LinearEasing))
        }
    }
    val focus = remember { FocusRequester() }
    val dark = MaterialTheme.colorScheme.background.luminance() < .4f
    val density = LocalDensity.current
    val insets = WindowInsets.safeDrawing
    val direction = LocalLayoutDirection.current
    BoxWithConstraints(Modifier.fillMaxSize().onPreviewKeyEvent {
        if (it.key != Key.Escape) false else {
            if (it.type == KeyEventType.KeyUp) close()
            true
        }
    }.focusProperties { exit = { FocusRequester.Cancel } }.focusGroup(), contentAlignment = AbsoluteAlignment.TopLeft) {
        Box(Modifier.matchParentSize().graphicsLayer { alpha = SafariMotion.smooth(progress.value) }
            .background(Color.Black.copy(if (dark) .16f else .09f))
            .pointerInput(anchor) {
                detectTapGestures { point ->
                    // A second tap can catch a closing menu, but never repeat a command.
                    if (closing && pending == null && anchor.contains(point)) closing = false else close()
                }
            })
        val margin = with(density) { 12.dp.roundToPx() }
        val gap = with(density) { 10.dp.roundToPx() }
        val left = insets.getLeft(density, direction) + margin
        val right = constraints.maxWidth - insets.getRight(density, direction) - margin
        val width = minOf(with(density) { 302.dp.roundToPx() }, (right - left).coerceAtLeast(1))
        val pivot = if (direction == LayoutDirection.Ltr) .29f else .71f
        val x = (anchor.center.x - width * pivot).roundToInt().coerceIn(left, maxOf(left, right - width))
        val top = insets.getTop(density) + margin
        val bottom = constraints.maxHeight - insets.getBottom(density) - margin
        val above = minOf(anchor.top.roundToInt() - gap, bottom) - top
        val below = bottom - maxOf(anchor.bottom.roundToInt() + gap, top)
        val up = above >= below
        val height = maxOf(above, below, 1)
        val y = if (up) top else bottom - height
        val shape = RoundedCornerShape(27.dp)
        val edge = if (up) y + height else y
        val seed = minOf(with(density) { 34.dp.roundToPx() }, width, height)
        val reveal = remember(anchor, x, edge, width, up, seed) {
            MenuReveal(anchor, x, edge, width, up, seed, progress.asState())
        }
        val disabled by remember(closing) { derivedStateOf { closing || progress.value < .82f } }
        // The empty part of this column has no touch handler. Taps there hit the scrim.
        Box(Modifier.absoluteOffset { IntOffset(x, y) }.size(
            with(density) { width.toDp() }, with(density) { height.toDp() }),
            contentAlignment = if (up) AbsoluteAlignment.BottomLeft else AbsoluteAlignment.TopLeft) {
            Box(Modifier.absoluteOffset { IntOffset(reveal.offsetX(), reveal.offsetY()) }.graphicsLayer {
                val p = progress.value
                alpha = SafariMotion.smooth(p / .15f)
                this.shape = shape
                clip = true
                shadowElevation = 20.dp.toPx() * p.coerceIn(0f, 1f)
            }.testTag("page_popover").semantics {
                paneTitle = "页面设置"
                dismiss { close(); true }
            }.focusRequester(focus).focusable()) {
                LaunchedEffect(focus) { focus.requestFocus() }
                if (backdrop != null) {
                    Box(Modifier.matchParentSize().blur(19.dp).drawBehind {
                        val originY = edge + reveal.offsetY() - (if (up) size.height else 0f)
                        translate(-(x + reveal.offsetX()).toFloat(), -originY) { drawLayer(backdrop) }
                    })
                }
                val tint = if (dark) Color(0xFF24252A) else Color(0xFFFCFCFF)
                val opacity = if (backdrop == null) .96f else if (dark) .80f else .78f
                val highlight = if (dark) .11f else .42f
                Box(Modifier.matchParentSize().background(tint.copy(opacity))
                    .background(Brush.linearGradient(listOf(Color.White.copy(highlight), Color.Transparent,
                        Color.White.copy(highlight * .36f))))
                    .border(.8.dp, Brush.verticalGradient(listOf(Color.White.copy(if (dark) .36f else .98f),
                        Color.White.copy(.10f), Color.White.copy(if (dark) .17f else .73f))), shape))
                val scroll = rememberScrollState()
                Box(Modifier.graphicsLayer {
                    alpha = SafariMotion.smooth((progress.value - .09f) / .24f)
                    if (progress.value < 1f) compositingStrategy = CompositingStrategy.Offscreen
                }.revealEdge(reveal).then(reveal.window()).fillMaxWidth().testTag("page_menu_contents")) {
                    Box(Modifier.fillMaxWidth().blockWhen(disabled).graphicsLayer {
                        if (scroll.maxValue > 0) compositingStrategy = CompositingStrategy.Offscreen
                    }.menuScrollEdges(scroll).testTag("page_menu_scroll").verticalScroll(scroll)) {
                        PageMenu(state, model, { close(it) }, footerRaised, toggleFooter) { !closing && current() }
                    }
                }
            }
        }
    }
}
