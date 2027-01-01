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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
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

/** A faster center and a slower trailing edge stretch the selection on direction changes.
 * All movement is inside a drawing layer. Slots and accessibility bounds never move. */
@Composable
internal fun BoxScope.SegmentHighlight(
    selected: Int, count: Int, fill: Color, inset: Dp = 0.dp, scrub: SectionScrub? = null,
) {
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1f else -1f
    val drag = scrub?.position
    val target = drag ?: (scrub?.pressedIndex ?: selected).toFloat()
    val center = animateFloatAsState(target, if (drag != null) snap() else
        spring(dampingRatio = .88f, stiffness = if (scrub != null) 850f else 640f,
            visibilityThreshold = .001f), label = "segment center")
    val tail = animateFloatAsState(target, spring(dampingRatio = 1f, stiffness = if (scrub != null) 450f else 340f,
        visibilityThreshold = .001f),
        label = "segment trailing edge")
    val lift = animateFloatAsState(if (scrub?.held == true) 1f else 0f,
        spring(dampingRatio = .82f, stiffness = 900f), label = "segment lift")
    val surface = if (scrub == null) {
        Modifier.shadow(1.5.dp, CircleShape).background(fill, CircleShape)
            .border(.65.dp, Color.White.copy(alpha = .19f), CircleShape)
    } else Modifier.drawBehind {
        val held = lift.value
        val corner = CornerRadius(size.height / 2f)
        drawRoundRect(fill.copy(alpha = .82f - .34f * held), cornerRadius = corner)
        if (held > .01f) {
            drawRoundRect(Brush.verticalGradient(listOf(
                Color.White.copy(alpha = .17f * held), Color.White.copy(alpha = .025f * held),
                Color.White.copy(alpha = .085f * held),
            )), cornerRadius = corner)
        }
        val rim = .6.dp.toPx()
        val half = rim / 2f
        drawRoundRect(Color.White.copy(alpha = .06f + .25f * held),
            topLeft = Offset(half, half), size = Size(size.width - rim, size.height - rim),
            cornerRadius = CornerRadius(corner.x - half), style = Stroke(rim))
    }
    Box(Modifier.matchParentSize()) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(1f / count).graphicsLayer {
            val position = (drag ?: center.value).coerceIn(0f, count - 1f)
            val gap = (position - tail.value).coerceIn(-.6f, .6f)
            val stretch = abs(gap) * .24f
            translationX = (position - gap * .105f) * size.width * direction
            scaleX = 1f + stretch + lift.value * .045f
            scaleY = 1f - stretch * .28f + lift.value * .095f
        }.padding(inset).then(surface)
            .then(if (scrub == null) Modifier else Modifier.testTag("section_highlight")))
    }
}
