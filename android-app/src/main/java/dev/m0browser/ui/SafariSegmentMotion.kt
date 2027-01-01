package dev.m0browser.ui

import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import kotlin.math.abs
import kotlin.math.roundToInt

/** Only the start page permits scrubbing. Browsing mode changes always need an explicit tap. */
@Stable
internal class SectionScrub {
    var pressedIndex by mutableStateOf<Int?>(null)
        private set
    val held get() = pressedIndex != null
    var position by mutableStateOf<Float?>(null)

    var cancelledByBack by mutableStateOf(false)
        private set
    val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            cancelledByBack = true
            release()
        }
    }

    fun hold(index: Int) {
        pressedIndex = index
        back.isEnabled = true
    }

    fun release() {
        back.isEnabled = false
        pressedIndex = null
        position = null
    }

    fun clearCancellation() {
        cancelledByBack = false
    }
}

/** A second finger can land outside the selector's hit path. Observe it on the same
 * root as overviewPinch, after that recognizer gets first refusal on a fresh pinch. */
internal fun Modifier.guardSectionScrub(scrub: SectionScrub): Modifier = pointerInput(scrub) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        awaitPointerEvent(PointerEventPass.Main) // The selector has now seen the initial down.
        if (!scrub.held) return@awaitEachGesture
        try {
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.size > 1) scrub.release()
                // Also swallow the remaining touches after Back or leaving the track.
                if (!scrub.held) event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        } finally { scrub.clearCancellation() }
    }
}

@Composable
internal fun Modifier.scrubSections(scrub: SectionScrub, section: StartSection, select: (StartSection) -> Unit): Modifier {
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
    val choose by rememberUpdatedState(select)
    val owner = checkNotNull(LocalOnBackPressedDispatcherOwner.current)
    DisposableEffect(owner, scrub) {
        owner.onBackPressedDispatcher.addCallback(owner, scrub.back)
        onDispose { scrub.back.remove() }
    }
    return pointerInput(scrub, section, direction) {
        val pass = PointerEventPass.Initial
        val slots = StartSection.entries
        val slop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = pass)
            if (down.isConsumed || down.type != PointerType.Touch || size.width == 0) return@awaitEachGesture
            val width = size.width.toFloat() / slots.size
            // Every segment is a handle. Preview the pressed slot immediately but leave
            // its selectable in charge of taps until the finger crosses horizontal slop.
            fun position(x: Float): Float {
                val physical = (x / width - .5f).coerceIn(0f, slots.lastIndex.toFloat())
                return if (direction == 1) physical else slots.lastIndex - physical
            }
            scrub.hold(position(down.position.x).roundToInt())
            try {
                while (true) {
                    val event = awaitPointerEvent(pass)
                    val finger = event.changes.singleOrNull()
                    // The parent already observed any second contact for pinch-to-overview.
                    // Cancel the individual selectable targets too, including the second finger.
                    if (!scrub.held || finger == null || finger.id != down.id || finger.isConsumed) {
                        event.changes.forEach { it.consume() }
                        break
                    }
                    val delta = finger.position - down.position
                    val offTrack = finger.position.y !in -slop..(size.height + slop) ||
                        finger.position.x !in -slop..(size.width + slop)
                    if (offTrack || (scrub.position == null && abs(delta.y) > slop && abs(delta.y) > abs(delta.x))) {
                        finger.consume()
                        break
                    }
                    if (scrub.position == null && abs(delta.x) <= slop) {
                        if (!finger.pressed) break // The child owns a regular click or accessibility action.
                        continue
                    }
                    val offset = position(finger.position.x)
                    scrub.position = offset
                    finger.consume()
                    if (!finger.pressed) {
                        if (event.type == PointerEventType.Release) {
                            val next = slots[offset.roundToInt()]
                            if (next != section) choose(next)
                        }
                        break
                    }
                }
            } finally { scrub.release() }
        }
    }
}

/** One track-space lens drives both the glass outline and the clipped glyph refraction. */
@Stable
internal class SectionLens(
    val count: Int,
    val inset: Dp,
    private val direction: Float,
    private val drag: State<Float?>,
    private val center: State<Float>,
    private val tail: State<Float>,
    private val lift: State<Float>,
) {
    val strength get() = lift.value.coerceIn(0f, 1f)

    fun bounds(track: Size, density: Density): Rect = with(density) {
        val slot = track.width / count
        val position = (drag.value ?: center.value).coerceIn(0f, count - 1f)
        val gap = (position - tail.value).coerceIn(-.6f, .6f)
        val stretch = abs(gap) * .24f
        val held = strength
        val padding = inset.roundToPx().toFloat()
        val first = if (direction > 0f) slot / 2f else track.width - slot / 2f
        val x = first + (position - gap * .105f) * slot * direction
        val y = track.height / 2f + 2.dp.toPx() * held
        val width = (slot.roundToInt() - 2f * padding) * (1f + stretch + held * .06f)
        val height = (track.height - 2f * padding) * (1f - stretch * .28f) + 10.dp.toPx() * held
        Rect(x - width / 2f, y - height / 2f, x + width / 2f, y + height / 2f)
    }

    fun refraction(density: Density): Float = with(density) {
        val position = (drag.value ?: center.value).coerceIn(0f, count - 1f)
        (position - tail.value).coerceIn(-.6f, .6f) * direction * 2.dp.toPx() * strength
    }

    fun outline(track: Size, density: Density): RoundRect = with(density) {
        val bounds = bounds(track, density)
        val padding = inset.roundToPx().toFloat()
        val width = (track.width / count).roundToInt() - 2f * padding
        val height = track.height - 2f * padding
        val radius = minOf(width, height) / 2f
        RoundRect(bounds, CornerRadius(radius * bounds.width / width, radius * bounds.height / height))
    }
}

@Composable
internal fun rememberSectionLens(selected: Int, count: Int, inset: Dp, scrub: SectionScrub): SectionLens {
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1f else -1f
    val drag = rememberUpdatedState(scrub.position)
    val target = scrub.position ?: (scrub.pressedIndex ?: selected).toFloat()
    val center = animateFloatAsState(target, if (scrub.position != null) snap() else
        spring(dampingRatio = .88f, stiffness = 850f, visibilityThreshold = .001f), label = "section lens center")
    val tail = animateFloatAsState(target, spring(dampingRatio = 1f, stiffness = 450f, visibilityThreshold = .001f),
        label = "section lens trailing edge")
    val lift = animateFloatAsState(if (scrub.held) 1f else 0f,
        spring(dampingRatio = .82f, stiffness = 900f), label = "section lens lift")
    return remember(count, inset, direction, drag, center, tail, lift) {
        SectionLens(count, inset, direction, drag, center, tail, lift)
    }
}

/** A faster center and a slower trailing edge stretch the selection on direction changes.
 * All movement is inside a drawing layer. Slots and accessibility bounds never move. */
@Composable
internal fun BoxScope.SegmentHighlight(
    selected: Int, count: Int, fill: Color, inset: Dp = 0.dp, scrub: SectionScrub? = null,
    sectionLens: SectionLens? = null,
) {
    if (scrub != null) {
        val lens = sectionLens ?: rememberSectionLens(selected, count, inset, scrub)
        val surface = Modifier.shadow((1.5f + 4f * lens.strength).dp, CircleShape, clip = false).drawBehind {
            val held = lens.strength
            val corner = CornerRadius(size.height / 2f)
            drawRoundRect(fill.copy(alpha = .82f - .34f * held), cornerRadius = corner)
            drawRoundRect(Brush.verticalGradient(listOf(
                Color.White.copy(alpha = .17f * held), Color.White.copy(alpha = .025f * held),
                Color.White.copy(alpha = .085f * held),
            )), cornerRadius = corner)
            val rim = .6.dp.toPx()
            val half = rim / 2f
            drawRoundRect(Color.White.copy(alpha = .06f + .25f * held),
                topLeft = Offset(half, half), size = Size(size.width - rim, size.height - rim),
                cornerRadius = CornerRadius(corner.x - half), style = Stroke(rim))
        }
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        var track by remember { mutableStateOf(Size.Zero) }
        Box(Modifier.matchParentSize().onSizeChanged { track = it.toSize() }) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(1f / count).graphicsLayer {
                val measured = if (track.width <= 0f || track.height <= 0f) Size(size.width * count, size.height) else track
                val bounds = lens.bounds(measured, this)
                val first = if (rtl) measured.width - size.width / 2f else size.width / 2f
                val padding = inset.roundToPx().toFloat()
                translationX = bounds.center.x - first
                translationY = bounds.center.y - size.height / 2f
                scaleX = bounds.width / (size.width - 2f * padding)
                scaleY = bounds.height / (size.height - 2f * padding)
            }.padding(inset).then(surface).testTag("section_highlight"))
        }
        return
    }
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1f else -1f
    val target = selected.toFloat()
    val center = animateFloatAsState(target, spring(dampingRatio = .88f, stiffness = 640f,
        visibilityThreshold = .001f), label = "segment center")
    val tail = animateFloatAsState(target, spring(dampingRatio = 1f, stiffness = 340f,
        visibilityThreshold = .001f),
        label = "segment trailing edge")
    val surface = Modifier.shadow(1.5.dp, CircleShape).background(fill, CircleShape)
        .border(.65.dp, Color.White.copy(alpha = .19f), CircleShape)
    Box(Modifier.matchParentSize()) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(1f / count).graphicsLayer {
            val position = center.value.coerceIn(0f, count - 1f)
            val gap = (position - tail.value).coerceIn(-.6f, .6f)
            val stretch = abs(gap) * .24f
            translationX = (position - gap * .105f) * size.width * direction
            scaleX = 1f + stretch
            scaleY = 1f - stretch * .28f
        }.padding(inset).then(surface))
    }
}
