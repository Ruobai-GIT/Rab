package dev.m0browser.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.m0browser.BrowserViewModel
import dev.m0browser.browser.core.TabInfoDto
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.abs

// All four insets are equal. LazyGridItemInfo offsets exclude this padding.
internal val tabGridInset = 16.dp

@Stable
internal class TabReorder {
    var held by mutableStateOf<LiftedTab?>(null)
    var landing by mutableStateOf<LiftedTab?>(null)
    var menuId by mutableStateOf<String?>(null)

    /** Preview a single insertion. No writes, tab selections or WebView operations during a drag. */
    fun preview(tabs: List<TabInfoDto>): List<TabInfoDto> {
        val drag = held ?: return tabs
        if (drag.from == drag.to || drag.ids != tabs.map { it.tabId }) return tabs
        return tabs.toMutableList().apply { add(drag.to, removeAt(drag.from)) }
    }

    fun release() {
        val drag = held ?: return
        if (drag.moved) {
            drag.pinViewport()
            landing = drag
        }
        held = null
    }
}

@Stable
internal class LiftedTab(
    private val grid: LazyGridState, val ids: List<String>, item: LazyGridItemInfo, val start: Offset,
) {
    val from = item.index
    val id = ids[from]
    var to by mutableIntStateOf(from)
        private set
    var moved by mutableStateOf(false)
    var finger by mutableStateOf(start)
    private val origin = item.offset
    private var pendingViewport: Pair<Int, Int>? = null
    val settle = Animatable(1f)
    val lift = Animatable(0f)

    fun pinViewport() {
        pendingViewport = grid.firstVisibleItemIndex to grid.firstVisibleItemScrollOffset
    }

    fun applyViewportPin() {
        val (index, offset) = pendingViewport ?: return
        pendingViewport = null
        // The request suppresses key anchoring for only the next measure. Apply it
        // after the preview order is composed, so an old-order measure cannot use
        // it up before the first visible card moves to its new slot.
        grid.requestScrollToItem(index, offset)
    }

    // Hit-test the final slots, not the moving cards. Keep the previous slot in
    // the gutters and accept the last card when dragging over a partial last row.
    fun retarget() {
        val layout = grid.layoutInfo
        val inset = layout.beforeContentPadding.toFloat()
        val x = finger.x - inset
        val y = (finger.y - inset).coerceIn(0f, (layout.viewportSize.height - 2 * inset - 1).coerceAtLeast(0f))
        val row = layout.visibleItemsInfo.filter {
            it.row >= 0 && it.index in ids.indices && y >= it.offset.y && y < it.offset.y + it.size.height
        }
        val target = row.minByOrNull { abs(it.offset.x + it.size.width / 2f - x) } ?: return
        if (to == target.index) return
        if (row.any { it.index == to } && (x < target.offset.x || x >= target.offset.x + target.size.width)) return
        pinViewport()
        to = target.index
    }

    /** Compensate for slot changes and scrolling in the same draw pass. */
    fun translation(): Offset {
        val slot = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == id } ?: return Offset.Zero
        val delta = origin - slot.offset
        return (finger - start + Offset(delta.x.toFloat(), delta.y.toFloat())) * settle.value
    }
}

internal fun Modifier.liftedTab(tab: LiftedTab): Modifier {
    return zIndex(1f).graphicsLayer {
        val offset = tab.translation()
        translationX = offset.x
        translationY = offset.y
        val height = tab.lift.value * tab.settle.value.coerceIn(0f, 1f)
        scaleX = 1f + .045f * height
        scaleY = scaleX
        shape = RoundedCornerShape(18.dp)
        shadowElevation = 12.dp.toPx() * height
    }
}

@Composable
internal fun Modifier.reorderTabs(
    reorder: TabReorder, grid: LazyGridState, ids: List<String>, session: OverviewSession,
    model: BrowserViewModel, enabled: Boolean,
): Modifier {
    val haptic = LocalHapticFeedback.current
    val edge = with(LocalDensity.current) { 60.dp.toPx() }
    val drag = reorder.held
    LaunchedEffect(drag) { drag?.lift?.animateTo(1f, spring(.85f, 580f)) }
    LaunchedEffect(drag, edge) {
        if (drag == null) return@LaunchedEffect
        // Keep scrolling under a stationary finger, stopping at the edge without
        // polling the frame clock while a card is held in the middle of the grid.
        fun speed(): Float {
            val y = drag.finger.y
            val height = grid.layoutInfo.viewportSize.height
            return when {
                !drag.moved -> 0f
                y < edge -> (y - edge) / edge
                y > height - edge -> (y - height + edge) / edge
                else -> 0f
            }.coerceIn(-1f, 1f)
        }
        snapshotFlow { speed() != 0f }.collectLatest { atEdge ->
            if (!atEdge) return@collectLatest
            var last = withFrameNanos { it }
            while (reorder.held === drag) {
                val now = withFrameNanos { it }
                if (reorder.held !== drag) break
                val seconds = ((now - last) / 1_000_000_000f).coerceAtMost(.04f)
                last = now
                if (grid.scrollBy(speed() * edge * 12f * seconds) == 0f) break
                drag.retarget()
            }
        }
    }
    val landing = reorder.landing
    LaunchedEffect(landing) {
        if (landing == null) return@LaunchedEffect
        landing.settle.animateTo(0f, spring(.87f, 520f, .001f))
        if (reorder.landing === landing) reorder.landing = null
    }
    return pointerInput(grid, ids, enabled) {
        if (!enabled) return@pointerInput
        val padding = tabGridInset.roundToPx()
        awaitEachGesture {
            // The card keeps normal taps and horizontal dismissals. The grid owns a
            // long hold so the gesture survives the source row scrolling offscreen.
            val down = awaitFirstDown(requireUnconsumed = false)
            val point = down.position - Offset(padding.toFloat(), padding.toFloat())
            val item = grid.layoutInfo.visibleItemsInfo.firstOrNull {
                it.index in ids.indices && ids[it.index] == it.key && it.row >= 0 &&
                    point.x >= it.offset.x && point.x < it.offset.x + it.size.width &&
                    point.y >= it.offset.y && point.y < it.offset.y + it.size.height
            } ?: return@awaitEachGesture
            val hold = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            if (hold.id != down.id || currentEvent.changes.size != 1 || grid.isScrollInProgress ||
                session.motion.dragging || !session.canSpread || !model.uiState.value.showTabsPanel) return@awaitEachGesture
            val lifted = LiftedTab(grid, ids, item, hold.position)
            session.canSpread = false
            reorder.landing = null
            reorder.held = lifted
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val finger = event.changes.singleOrNull()?.takeIf { it.id == down.id && !it.isConsumed }
                    event.changes.forEach { it.consume() }
                    if (reorder.held !== lifted || finger == null) {
                        reorder.release()
                        if (event.changes.none { it.pressed }) break
                        continue // Suppress taps and swipes until all fingers are up.
                    }
                    if ((finger.position - lifted.start).getDistance() > viewConfiguration.touchSlop) lifted.moved = true
                    if (lifted.moved) {
                        lifted.finger = finger.position
                        lifted.retarget()
                    }
                    if (!finger.pressed) {
                        if (event.type == PointerEventType.Release && model.uiState.value.showTabsPanel) {
                            if (!lifted.moved) reorder.menuId = lifted.id
                            else if (lifted.from != lifted.to) model.moveTab(lifted.id, ids[lifted.to])
                        }
                        break
                    }
                }
            } finally {
                if (reorder.held === lifted) reorder.release()
            }
        }
    }
}
