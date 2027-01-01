package dev.m0browser.ui

import android.webkit.WebView
import androidx.activity.OnBackPressedCallback
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.*
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.delay
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import kotlin.math.sqrt

internal object SafariMotion {
    val settle = CubicBezierEasing(.2f, .8f, .23f, 1f)
    val edit = CubicBezierEasing(.22f, .38f, .25f, 1f)
    val travel = CubicBezierEasing(.25f, .08f, .16f, 1f)
    val collapse = CubicBezierEasing(.31f, .06f, .26f, 1f)
    val section = CubicBezierEasing(.24f, .50f, .20f, 1f)
    const val sectionMs = 165
    const val chromeMs = 220
    const val overviewMs = 320

    // Chrome leaves early; the grid waits until the page has become a centered card.
    private const val chromeHandoff = .23f
    const val pageFloatEnd = .52f
    fun smooth(value: Float): Float {
        val t = value.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
    fun hideControls(t: Float) = smooth(t / chromeHandoff)
    fun showOverview(t: Float) = smooth((t - pageFloatEnd) / (1f - pageFloatEnd))
}

/** Fade the face and its shadow together. Reserve room inside the compositing layer only,
 * keeping the original control bounds and hit targets. Per-draw alpha exposes the shadow's
 * interior through the translucent glass, while a tightly bounded layer cuts off its edges. */
internal fun Modifier.glassLayer(outset: Dp = 16.dp, transform: GraphicsLayerScope.() -> Unit): Modifier {
    return layout { measurable, constraints ->
        val pad = outset.roundToPx()
        val extra = pad * 2
        val layer = measurable.measure(constraints.offset(extra, extra))
        layout(layer.width - extra, layer.height - extra) { layer.place(-pad, -pad) }
    }.graphicsLayer(transform).padding(outset)
}

/** The visual moves inside the clickable area, so a press never shrinks the hit target. */
@Composable
internal fun Modifier.pressFeedback(source: MutableInteractionSource, down: Float = .94f): Modifier {
    val pressed by source.collectIsPressedAsState()
    val scale = animateFloatAsState(if (pressed) down else 1f,
        if (pressed) tween(85, easing = SafariMotion.settle) else spring(dampingRatio = .8f, stiffness = 650f),
        label = "press")
    return graphicsLayer { scaleX = scale.value; scaleY = scale.value }
}

@Composable
internal fun Modifier.safariTap(label: String? = null, onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    return clickable(interactionSource = source, indication = null, role = Role.Button,
        onClickLabel = label, onClick = onClick).pressFeedback(source, .955f)
}

/** A layer with zero opacity can still receive clicks and accessibility actions. */
internal fun Modifier.blockWhen(inactive: Boolean): Modifier = if (!inactive) this else
    clearAndSetSemantics { }.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }

/** Accumulate real scroll distance. Tiny reversals don't flip the entire bar mid-fling. */
@Composable
internal fun rememberBarCollapse(view: WebView?, page: String, enabled: Boolean, paused: Boolean): MutableFloatState {
    val fraction = remember(view, page, enabled) { mutableFloatStateOf(0f) }
    val distance = with(LocalDensity.current) { 64.dp.toPx() }
    DisposableEffect(view, enabled, paused, fraction, distance) {
        if (view != null && enabled && !paused) {
            var previousHeight = view.height
            var noise = 0f
            view.setOnScrollChangeListener { source, _, y, _, old ->
                val gain = source.height - previousHeight
                previousHeight = source.height
                // At the very end Chromium clamps scrollY when the viewport grows.
                if (fraction.floatValue > 0f && gain > 0 && old - y in 1..(gain + 1) &&
                    y > 0 && !source.canScrollVertically(1)) return@setOnScrollChangeListener
                if (y <= 0) {
                    noise = 0f
                    fraction.floatValue = 0f
                } else {
                    val delta = (y - old).toFloat()
                    if (delta * noise < 0f) noise = 0f
                    noise += delta
                    if (kotlin.math.abs(noise) >= distance / 12f) {
                        val travel = if (noise > 0f) distance else distance * .72f
                        fraction.floatValue = (fraction.floatValue + noise / travel).coerceIn(0f, 1f)
                        noise = 0f
                    }
                }
            }
        }
        onDispose { view?.setOnScrollChangeListener(null) }
    }
    val target = fraction.floatValue
    LaunchedEffect(fraction, target) {
        if (target > 0f && target < 1f) {
            delay(130)
            fraction.floatValue = if (target < .5f) 0f else 1f
        }
    }
    return fraction
}

private const val OverviewStiffness = 465f

/** These bounds keep a critically damped flight inside the page and card endpoints.
 * Preserve a release away from its destination so it can brake before returning. */
@androidx.annotation.Keep
internal fun overviewReleaseVelocity(progress: Float, velocity: Float): Float {
    if (!progress.isFinite() || !velocity.isFinite()) return 0f
    val position = progress.coerceIn(0f, 1f)
    val omega = sqrt(OverviewStiffness)
    return velocity.coerceIn(maxOf(-5f, -omega * position), minOf(5f, omega * (1f - position)))
}

/** All inputs drive the same page geometry. Gestures take over directly, then release
 * from the last displayed position and velocity. A cancelled spread never selects a tab. */
@Stable
internal class OverviewMotion(initiallyOpen: Boolean) {
    // A hardware Back can arrive in the same frame as the first MOVE. Compose's
    // BackHandler has not seen the new dragging state yet. Leave ordinary Back to the host.
    val gestureBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = finish()
    }
    val progress = mutableFloatStateOf(if (initiallyOpen) 1f else 0f)
    var pan by mutableStateOf(Offset.Zero)
        private set
    var pinchAnchor by mutableStateOf(Offset.Zero)
        private set
    // A document pinch can hold a freely floating page without giving the grid
    // its final slot. Keep the mix continuous when the release spring takes over.
    val pinchFloat = mutableFloatStateOf(0f)
    var dragging by mutableStateOf(false)
        private set
    var spreadId by mutableStateOf<String?>(null)
        private set
    var release by mutableIntStateOf(0)
        private set
    var rebound: PinchTarget? = null
        private set
    private var speed = 0f
    private var fromGesture = false
    private var animationVelocity = 0f

    fun begin(card: String? = null, anchor: Offset? = null) {
        if (anchor != null) {
            if (pinchFloat.floatValue == 0f) pinchAnchor = anchor
            pinchFloat.floatValue = 1f
        }
        rebound = null
        gestureBack.isEnabled = true
        dragging = true
        spreadId = card
    }

    fun drag(fraction: Float, displacement: Offset = Offset.Zero) {
        if (!dragging) return
        progress.floatValue = fraction.coerceIn(0f, 1f)
        pan = displacement
    }

    fun finish(velocity: Float = 0f, retry: PinchTarget? = null) {
        if (!dragging) return
        rebound = retry
        dragging = false
        speed = velocity
        fromGesture = true
        // An entire gesture can arrive between two frames.
        release++
    }

    suspend fun settle(open: Boolean, targetOpen: () -> Boolean) {
        if (dragging || targetOpen() != open) return
        // A second pinch can begin and finish before Compose cancels this animation.
        val generation = release
        gestureBack.isEnabled = false
        val end = if (open) 1f else 0f
        val start = progress.floatValue
        val startPan = pan
        val startFloat = pinchFloat.floatValue
        // A button or Back can reverse an unfinished flight. Inherit the velocity
        // of the last displayed frame, just as a release inherits the fingers.
        val initialVelocity = overviewReleaseVelocity(start, if (fromGesture) speed else animationVelocity)
        fromGesture = false
        if (start != end) {
            val spec = spring<Float>(dampingRatio = 1f, stiffness = OverviewStiffness, visibilityThreshold = .001f)
            animate(start, end, initialVelocity = initialVelocity, animationSpec = spec) { value, velocity ->
                // Model changes are synchronous, while LaunchedEffect cancellation waits
                // for recomposition. Ignore an old destination's in-flight frame as soon
                // as Back or a button has requested the opposite endpoint.
                if (!dragging && generation == release && targetOpen() == open) {
                    val t = value.coerceIn(0f, 1f)
                    progress.floatValue = t
                    animationVelocity = velocity
                    // Keep the last finger-centred position on the first released frame,
                    // then carry it into the card/page destination as the spring settles.
                    val travelled = if (open) (t - start) / (1f - start).coerceAtLeast(.0001f)
                        else (start - t) / start.coerceAtLeast(.0001f)
                    val remaining = 1f - SafariMotion.smooth(travelled)
                    pan = startPan * remaining
                    // On cancellation the page stays in the free gesture path
                    // all the way back. Only a committed pinch docks into the grid.
                    if (open) pinchFloat.floatValue = startFloat * remaining
                }
            }
        }
        if (!dragging && generation == release && targetOpen() == open) {
            progress.floatValue = end
            animationVelocity = 0f
            pan = Offset.Zero
            pinchFloat.floatValue = 0f
            pinchAnchor = Offset.Zero
            spreadId = null
            rebound = null
        }
    }
}

/** Observe the capsule from the common stationary parent. Transparent gaps in the bar
 * belong to the underlying document. Only take over after an upward drag crosses slop. */
internal fun Modifier.liftToOverview(lift: OverviewMotion, address: State<Rect>, enabled: Boolean,
    onOpen: () -> Unit): Modifier = pointerInput(lift, enabled) {
    if (!enabled) return@pointerInput
    val distance = 242.dp.toPx()
    val slop = viewConfiguration.touchSlop
    val pass = PointerEventPass.Initial
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = pass)
        if (!address.value.contains(down.position) || lift.dragging) return@awaitEachGesture
        val tracker = VelocityTracker()
        tracker.addPosition(down.uptimeMillis, down.position)
        var started = false
        try {
            while (true) {
                val event = awaitPointerEvent(pass)
                val change = event.changes.singleOrNull() ?: break
                if (change.isConsumed || (started && !lift.dragging)) break
                val delta = down.position - change.position
                if (!started) {
                    if (!change.pressed || delta.y < -slop || kotlin.math.abs(delta.x) > maxOf(delta.y, slop)) break
                    if (delta.y <= slop) continue
                    lift.begin()
                    started = true
                }
                tracker.addPosition(change.uptimeMillis, change.position)
                change.consume()
                val amount = ((delta.y - slop) / distance).coerceIn(0f, .92f)
                lift.drag(amount)
                if (!change.pressed) {
                    val speed = tracker.calculateVelocity().y
                    val commit = event.type == PointerEventType.Release &&
                        (amount > .34f || (amount > .09f && speed < -720.dp.toPx()))
                    lift.finish(-speed / distance)
                    if (commit) onOpen()
                    break
                }
            }
        } finally {
            if (started) lift.finish()
        }
    }
}

/** Direct tab changes have no grid anchor. Never keep a second page or animate the first launch. */
@Composable
internal fun Modifier.arrivingTab(id: String?, inOverview: Boolean): Modifier {
    var previous by remember { mutableStateOf<String?>(null) }
    // Entering the grid takes ownership of the layer, even during a direct tab change.
    val arrival = remember(id, inOverview) {
        Animatable(if (previous != null && previous != id && id != null && !inOverview) 0f else 1f)
    }
    SideEffect { previous = id }
    LaunchedEffect(arrival) {
        if (arrival.value < 1f) arrival.animateTo(1f, tween(225, easing = SafariMotion.settle))
    }
    return graphicsLayer {
        val distance = 1f - arrival.value
        translationY = 15.dp.toPx() * distance
        scaleX = 1f - .019f * distance
        scaleY = scaleX
        alpha = 1f - .42f * distance
    }
}

/** Only UI state and geometry live here. No retained page, bitmap, or cross-group screenshot. */
@Stable
internal class OverviewSession(privateMode: Boolean, viewport: State<Rect>, val motion: OverviewMotion) {
    val pageBounds by viewport
    var privateGroup by mutableStateOf(privateMode)
    var canSpread = false
    var adding by mutableStateOf(false)
    var closingId by mutableStateOf<String?>(null)
    var gridBounds by mutableStateOf(Rect.Zero)
    val tiles = mutableStateMapOf<String, Rect>()

    // The page and the grid must agree about the handoff. In short windows a uniformly
    // scaled document may not cover the card. In that case both layers dissolve normally.
    fun destination(tabId: String?): Rect? {
        if (adding || tabId == null) return null
        val bounds = tiles[tabId] ?: return null
        val page = pageBounds
        if (page.isEmpty || bounds.intersect(gridBounds).isEmpty) return null
        // aspectRatio measures in whole physical pixels. A one-pixel rounding surplus
        // must not switch a matching portrait card to the unrelated dissolve path.
        return bounds.takeIf { it.height <= page.height * it.width / page.width + 1f }
    }
}

private object PageFlightSemantics {
    val TabId = SemanticsPropertyKey<String>("PageFlightTabId")
    val VisibleBounds = SemanticsPropertyKey<Rect>("PageFlightVisibleBounds")
    val TileBounds = SemanticsPropertyKey<Rect>("PageFlightTileBounds")
}

private data class TilePageFlight(
    val scale: Float,
    val translation: Offset,
    val clip: Rect,
    val visibleBounds: Rect,
)

/** The drawn clip and the diagnostic bounds share one calculation. A transformed
 * layout rectangle alone includes pixels PageClip has removed from a scrolled tile. */
private fun OverviewSession.tilePageFlight(tabId: String?, progress: Float): TilePageFlight? {
    val tile = destination(tabId) ?: return null
    val body = pageBounds
    val t = progress.coerceIn(0f, 1f)
    val free = motion.pinchFloat.floatValue
    val floatProgress = SafariMotion.smooth(t / SafariMotion.pageFloatEnd)
    val dock = SafariMotion.smooth((t - SafariMotion.pageFloatEnd) / (1f - SafariMotion.pageFloatEnd))
    val tileProgress = dock * (1f - free)
    val endScale = tile.width / body.width
    val centerScale = (endScale * 1.14f).coerceAtMost(.64f).coerceAtLeast(endScale)
    val stagedScale = if (t <= SafariMotion.pageFloatEnd) 1f + (centerScale - 1f) * floatProgress
        else centerScale + (endScale - centerScale) * tileProgress
    val held = 1f + (endScale * .85f - 1f) * SafariMotion.smooth(t / .84f)
    val scale = stagedScale + (held - stagedScale) * free
    val follow = motion.pan + motion.pinchAnchor * ((1f - scale) * free)
    val centered = Offset(body.width * (1f - scale) * .5f, body.height * (1f - scale) * .5f)
    val translation = centered + (tile.topLeft - body.topLeft - centered) * tileProgress + follow
    val visible = tile.intersect(gridBounds)
    val top = ((visible.top - tile.top) * tileProgress / scale).coerceAtMost(body.height)
    val bottom = (body.height + (visible.bottom - tile.top - body.height) * tileProgress) / scale
    val clip = Rect(0f, top, body.width, bottom.coerceIn(top, body.height))
    val origin = body.topLeft + translation
    return TilePageFlight(scale, translation, clip,
        Rect(origin + clip.topLeft * scale, clip.size * scale))
}

private class PageClip(val bounds: Rect, val radius: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(RoundRect(bounds, CornerRadius(radius)))
}

/** Move the document independently of the stationary browser controls. The wallpaper shares
 * the document's transform but extends under the bars at rest. No per-frame WebView resize. */
internal fun Modifier.pageToTile(
    session: OverviewSession,
    tabId: String?,
    progress: State<Float>,
    wallpaper: Boolean = false,
): Modifier = then(if (wallpaper) Modifier else Modifier.semantics {
    this[PageFlightSemantics.TabId] = tabId.orEmpty()
    this[PageFlightSemantics.VisibleBounds] = if (progress.value >= 1f) Rect.Zero
        else session.tilePageFlight(tabId, progress.value)?.visibleBounds ?: Rect.Zero
    this[PageFlightSemantics.TileBounds] = tabId?.let { session.tiles[it] } ?: Rect.Zero
}).graphicsLayer {
    val t = progress.value.coerceIn(0f, 1f)
    // A parked page should not observe the positions of scrolling tiles.
    if (t == 1f) {
        alpha = 0f
        return@graphicsLayer
    }
    val tile = session.destination(tabId)
    // Buttons and opening an existing tile use the two-part flight. A pinch from
    // the document scales around its own focal point until the release handoff.
    val free = session.motion.pinchFloat.floatValue
    val floatEnd = SafariMotion.pageFloatEnd
    val floatProgress = SafariMotion.smooth(t / floatEnd)
    val dock = SafariMotion.smooth((t - floatEnd) / (1f - floatEnd))
    val tileProgress = dock * (1f - free)
    // Reach the compact preview before the gesture's soft endpoint.
    val freeScaleProgress = SafariMotion.smooth(t / .84f)
    fun scaleBetween(staged: Float, end: Float): Float {
        // The fingers hold a preview smaller than its grid slot. Releasing the
        // pinch keeps this first geometry, then grows it into the card as free fades.
        val held = 1f + (end * .85f - 1f) * freeScaleProgress
        return staged + (held - staged) * free
    }
    if (tile == null) {
        val body = session.pageBounds
        val scale = scaleBetween(1f + (.46f - 1f) * floatProgress, .46f)
        val follow = session.motion.pan + session.motion.pinchAnchor * ((1f - scale) * free)
        val centeredX = body.width * (1f - scale) * .5f
        val centeredY = body.height * (1f - scale) * .5f
        transformOrigin = TransformOrigin(0f, 0f)
        scaleX = scale
        scaleY = scale
        translationX = centeredX + (if (wallpaper) body.left * (1f - scale) else 0f) + follow.x
        translationY = centeredY + (if (wallpaper) body.top * (1f - scale) else 0f) +
            30.dp.toPx() * tileProgress + follow.y
        alpha = 1f - tileProgress
        clip = true
        val bounds = if (wallpaper) {
            val trim = SafariMotion.hideControls(t)
            Rect(body.left * trim, body.top * trim,
                size.width + (body.right - size.width) * trim,
                size.height - (size.height - body.bottom) * trim)
        } else Rect(0f, 0f, size.width, size.height)
        shape = PageClip(bounds, 25.dp.toPx() * floatProgress)
        shadowElevation = 12.dp.toPx() * floatProgress * (1f - tileProgress)
    } else {
        val body = session.pageBounds
        val flight = requireNotNull(session.tilePageFlight(tabId, t))
        val scale = flight.scale
        alpha = 1f
        transformOrigin = TransformOrigin(0f, 0f)
        scaleX = scale
        scaleY = scale
        translationX = flight.translation.x
        translationY = flight.translation.y
        // Keep the document anchored to its full preview. Reveal only the visible slice of a
        // scrolled card so that the page never pops over the grid's header or bottom controls.
        val top = flight.clip.top
        val bottom = flight.clip.bottom
        val trim = SafariMotion.hideControls(t)
        val bounds = if (wallpaper) {
            translationX += body.left * (1f - scale)
            translationY += body.top * (1f - scale)
            Rect(body.left * trim, body.top * trim + top, size.width + (body.right - size.width) * trim,
                body.top + bottom + (size.height - body.bottom) * (1f - trim))
        } else Rect(0f, top, size.width, bottom.coerceIn(top, size.height))
        val centerRadius = 25.dp.toPx()
        val radius = centerRadius + (13.dp.toPx() - centerRadius) * tileProgress
        clip = true
        shape = PageClip(bounds, radius / scale)
        if (!wallpaper) shadowElevation = 12.dp.toPx() * floatProgress * (1f - tileProgress)
        // Both live pages and start-page miniatures keep one opaque face to contact.
        // The matching card reveals its contents only after this page is parked.
    }
}
