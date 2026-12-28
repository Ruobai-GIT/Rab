package dev.m0browser.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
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
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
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

/** The button, shoulder and moving rim share one clock. The near edge stays
 * attached to the icon while the shoulders lift away, then releases smoothly.
 * No part of the menu or its text uses a scale transform. */
private class MenuReveal(
    val anchor: Rect, val left: Int, val edge: Int, val width: Int, val up: Boolean,
    val seed: Int, val progress: State<Float>,
) {
    private val spread = CubicBezierEasing(.32f, .06f, .16f, 1f)
    private val reach = CubicBezierEasing(.29f, .03f, .16f, 1f)
    private val start = anchor.center.y + (if (up) .5f else -.5f) * seed - edge
    private fun breadth() = spread.transform((progress.value / .63f).coerceIn(0f, 1f))
    fun offsetX() = ((anchor.center.x - left - seed * .5f) * (1f - breadth())).roundToInt()
    fun offsetY() = (start * (1f - SafariMotion.smooth((progress.value - .08f) / .57f))).roundToInt()

    fun shell(): Shape {
        val p = progress.value
        if (p >= .67f) return RoundedCornerShape(27.dp)
        val shoulder = start * (1f - SafariMotion.smooth((p - .02f) / .34f))
        return MenuShell(up, anchor.center.x - left - offsetX(), kotlin.math.abs(offsetY() - shoulder), p)
    }

    fun window() = Modifier.layout { measurable, constraints ->
        val rows = measurable.measure(constraints)
        val w = (seed + (width - seed) * breadth()).roundToInt().coerceIn(1, width)
        val travel = reach.transform(((progress.value - .035f) / .965f).coerceIn(0f, 1f))
        val h = (seed + (rows.height - seed) * travel).roundToInt().coerceAtLeast(1)
        layout(w, h) {
            // The rows are already at their final location behind the growing rim.
            // In particular no label ever rises through the address field.
            rows.place(-offsetX(), (if (up) h - rows.height else 0) - offsetY())
        }
    }
}

/** A single outline avoids a seam between the source and menu, even on devices
 * without backdrop blur. The contour is mirrored if space requires opening down. */
private class MenuShell(
    val up: Boolean, val origin: Float, val depth: Float, val progress: Float,
) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val width = size.width
        val height = size.height
        val cx = origin.coerceIn(0f, width)
        val shoulder = height - minOf(depth, height * .42f)
        val reach = minOf(cx, width - cx, shoulder / 2f)
        val round = with(density) { (27f + 14f * (1f - SafariMotion.smooth((progress - .15f) / .48f))).dp.toPx() }
        val r = minOf(round, reach)
        val half = minOf(with(density) { 42.dp.toPx() }, (minOf(cx, width - cx) - r).coerceAtLeast(0f))
        if (depth < 1f || half < 1f) return RoundedCornerShape(r).createOutline(size, layoutDirection, density)
        fun y(v: Float) = if (up) v else height - v
        val k = .552285f * r
        val path = Path().apply {
            moveTo(r, y(0f))
            lineTo(width - r, y(0f))
            cubicTo(width - r + k, y(0f), width, y(r - k), width, y(r))
            lineTo(width, y(shoulder - r))
            cubicTo(width, y(shoulder - r + k), width - r + k, y(shoulder), width - r, y(shoulder))
            lineTo(cx + half, y(shoulder))
            cubicTo(cx + half * .42f, y(shoulder), cx + half * .50f, y(height), cx, y(height))
            cubicTo(cx - half * .50f, y(height), cx - half * .42f, y(shoulder), cx - half, y(shoulder))
            lineTo(r, y(shoulder))
            cubicTo(r - k, y(shoulder), 0f, y(shoulder - r + k), 0f, y(shoulder - r))
            lineTo(0f, y(r))
            cubicTo(0f, y(r - k), r - k, y(0f), r, y(0f))
            close()
        }
        return Outline.Generic(path)
    }
}

/** Only stagger rows visible in the viewport. Long pages, a large font, or a
 * landscape scroll position must not delay the controls currently on screen. */
@Composable
internal fun MenuRows(progress: State<Float>, up: Boolean, scroll: ScrollState, content: @Composable () -> Unit) {
    Layout(content = content, modifier = Modifier.fillMaxWidth().padding(9.dp)) { children, constraints ->
        val items = children.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
        val height = items.sumOf { it.height }
        layout(constraints.maxWidth, height) {
            var y = 0
            for (row in items) {
                val center = y + row.height * .5f + 9.dp.toPx()
                row.placeRelativeWithLayer(0, y) {
                    val p = progress.value
                    if (p < 1f) {
                        val fraction = ((center - scroll.value) / scroll.viewportSize.coerceAtLeast(1)).coerceIn(0f, 1f)
                        val distance = if (up) 1f - fraction else fraction
                        val t = SafariMotion.smooth((p - .17f - .48f * distance) / .28f)
                        alpha = t
                        translationY = (if (up) 7.dp else (-7).dp).toPx() * (1f - t)
                    } else {
                        alpha = 1f
                        translationY = 0f
                    }
                }
                y += row.height
            }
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
    role: RabBrowserRole, footerRaised: Boolean, toggleFooter: () -> Unit,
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
    var more by rememberSaveable { mutableStateOf(false) }
    fun back() {
        if (more && !closing) more = false else close()
    }
    BackHandler { back() }
    if (anchor.isEmpty) {
        // Wait for the actual icon on a newly attached window. Keep Back available.
        if (closing) SideEffect { complete() }
        return
    }
    LaunchedEffect(closing) {
        if (closing) {
            val duration = (220f * progress.value).roundToInt()
            progress.animateTo(0f, tween(duration, easing = CubicBezierEasing(.24f, .49f, .38f, .82f)))
            complete()
        } else {
            progress.animateTo(1f, tween((336f * (1f - progress.value)).roundToInt(), easing = LinearEasing))
        }
    }
    val focus = remember { FocusRequester() }
    val dark = MaterialTheme.colorScheme.background.luminance() < .4f
    val density = LocalDensity.current
    val insets = WindowInsets.safeDrawing
    val direction = LocalLayoutDirection.current
    BoxWithConstraints(Modifier.fillMaxSize().onPreviewKeyEvent {
        if (it.key != Key.Escape) false else {
            if (it.type == KeyEventType.KeyUp) back()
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
        val edge = if (up) y + height else y
        val seed = minOf((minOf(anchor.width, anchor.height) * .84f).roundToInt().coerceAtLeast(1), width, height)
        val reveal = remember(anchor, x, edge, width, up, seed) {
            MenuReveal(anchor, x, edge, width, up, seed, progress.asState())
        }
        val disabled by remember(closing) { derivedStateOf { closing || progress.value < .86f } }
        // The empty part of this column has no touch handler. Taps there hit the scrim.
        Box(Modifier.absoluteOffset { IntOffset(x, y) }.size(
            with(density) { width.toDp() }, with(density) { height.toDp() }),
            contentAlignment = if (up) AbsoluteAlignment.BottomLeft else AbsoluteAlignment.TopLeft) {
            Box(Modifier.absoluteOffset { IntOffset(reveal.offsetX(), reveal.offsetY()) }.graphicsLayer {
                val p = progress.value
                alpha = SafariMotion.smooth(p / .11f)
                shape = reveal.shell()
                clip = true
                shadowElevation = 20.dp.toPx() * p.coerceIn(0f, 1f)
            }.testTag("page_popover").semantics {
                paneTitle = if (more) "更多" else "页面设置"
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
                val opacity = if (backdrop == null) .96f else if (dark) .77f else .74f
                val highlight = if (dark) .11f else .42f
                Box(Modifier.matchParentSize().background(tint.copy(opacity))
                    .background(Brush.linearGradient(listOf(Color.White.copy(highlight), Color.Transparent,
                        Color.White.copy(highlight * .36f))))
                    .drawWithCache {
                        val outline = reveal.shell().createOutline(size, layoutDirection, this)
                        val rim = Brush.verticalGradient(listOf(Color.White.copy(if (dark) .36f else .98f),
                            Color.White.copy(.10f), Color.White.copy(if (dark) .17f else .73f)))
                        val stroke = Stroke(1.6.dp.toPx())
                        onDrawBehind { drawOutline(outline, rim, style = stroke) }
                    })
                val primaryScroll = rememberScrollState()
                val moreScroll = rememberScrollState()
                Box(Modifier.graphicsLayer {
                    if (progress.value < 1f) compositingStrategy = CompositingStrategy.Offscreen
                }.revealEdge(reveal).then(reveal.window()).fillMaxWidth().testTag("page_menu_contents")) {
                    // One stationary glass rim. Only the rows move when drilling in,
                    // and Back restores the exact scroll offset on the first level.
                    AnimatedContent(more, modifier = Modifier.fillMaxWidth().blockWhen(disabled),
                        contentAlignment = if (up) Alignment.BottomCenter else Alignment.TopCenter,
                        transitionSpec = {
                            val sign = if (targetState) 1 else -1
                            val enter = slideInHorizontally(tween(260, easing = SafariMotion.settle)) { sign * it / 3 } +
                                fadeIn(tween(165, delayMillis = 65))
                            val leave = slideOutHorizontally(tween(190, easing = SafariMotion.edit)) { -sign * it / 5 } +
                                fadeOut(tween(105))
                            (enter togetherWith leave).using(SizeTransform { _, _ -> tween(260, easing = SafariMotion.settle) })
                        }, label = "menu depth") { nested ->
                        val scroll = if (nested) moreScroll else primaryScroll
                        Box(Modifier.fillMaxWidth().blockWhen(nested != more).graphicsLayer {
                            if (scroll.maxValue > 0) compositingStrategy = CompositingStrategy.Offscreen
                        }.menuScrollEdges(scroll).testTag("page_menu_scroll").verticalScroll(scroll)) {
                            MenuRows(progress.asState(), up, scroll) {
                                if (nested) MoreMenu(state, model, role, ::back, { close(it) }) { !closing && more && current() }
                                else PageMenu(state, model, { close(it) }, footerRaised, toggleFooter,
                                    onMore = { if (!closing && current()) more = true }) { !closing && !more && current() }
                            }
                        }
                    }
                }
            }
        }
        // Replace the source in place. It remains a real close target while the
        // expanding surface spans the gap and while a dismissal is reversible.
        SafariTheme(privateMode = false) {
            val colors = MaterialTheme.colorScheme
            val source = remember { MutableInteractionSource() }
            Box(Modifier.absoluteOffset { IntOffset(anchor.left.roundToInt(), anchor.top.roundToInt()) }
                .size(with(density) { anchor.width.toDp() }, with(density) { anchor.height.toDp() })
                .testTag("page_menu_return").clickable(source, indication = null, role = Role.Button) {
                    if (closing && pending == null) closing = false else close()
                }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(36.dp).graphicsLayer {
                    alpha = SafariMotion.smooth((progress.value - .34f) / .31f)
                }.background(colors.primary.copy(.15f), CircleShape))
                Icon(SafariIcons.Page, null, Modifier.size(20.dp).graphicsLayer {
                    val t = SafariMotion.smooth(progress.value / .30f)
                    alpha = 1f - t
                    translationY = (if (up) (-13).dp else 13.dp).toPx() * t
                }, tint = colors.onSurface)
                Icon(SafariIcons.Close, "关闭页面菜单", Modifier.size(18.dp).pressFeedback(source).graphicsLayer {
                    val t = SafariMotion.smooth((progress.value - .32f) / .33f)
                    alpha = t
                    rotationZ = -45f * (1f - t)
                }, tint = colors.primary)
            }
        }
    }
}
