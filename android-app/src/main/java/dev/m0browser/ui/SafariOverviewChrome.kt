package dev.m0browser.ui

import androidx.annotation.Keep
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Both sets of controls occupy this same track while the page becomes a card. */
@Keep
internal data class OverviewChromeGeometry(
    val side: Float,
    val gap: Float,
    val inset: Float,
    val outer: Float,
    val capsuleHeight: Float,
    val touchHeight: Float,
    val compression: Float,
    val sideAlpha: Float,
    val sideScale: Float,
    val sideTranslationY: Float,
)

@Keep
internal object OverviewChrome {
    // These custom properties are read by the release tests, never announced as text.
    val Progress = SemanticsPropertyKey<Float>("OverviewChromeProgress")
    val SurfaceAlpha = SemanticsPropertyKey<Float>("OverviewChromeSurfaceAlpha")
    val ContentAlpha = SemanticsPropertyKey<Float>("OverviewChromeContentAlpha")

    fun blend(progress: Float): Float {
        val t = progress.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    fun outgoingContent(progress: Float): Float = caption(1f - blend(progress))
    fun incomingContent(progress: Float): Float = caption(blend(progress))

    private fun caption(fraction: Float): Float {
        // Leave a short quiet interval between the old and new symbols. Reversing
        // a gesture retraces the same handoff without drawing both captions.
        val t = ((fraction - .54f) / .46f).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    fun geometry(widthDp: Float, progress: Float, compact: Float = 0f): OverviewChromeGeometry {
        val width = widthDp.coerceIn(0f, 650f)
        val t = blend(progress)
        val compression = compact.coerceIn(0f, 1f)
        val remainingCompression = compression * (1f - t)
        val side = if (width >= 395f) 52f else 48f
        val gap = if (width < 340f) 5f else 8f
        val inset = if (width < 350f) 10f else (width * .075f).coerceAtMost(36f)
        val compactWidth = (width * .65f).coerceIn(164f, 308f)
        val compactInset = ((width - compactWidth) / 2f - side - gap).coerceAtLeast(0f)
        val margin = inset + (compactInset - inset) * compression
        fun at(start: Float, end: Float) = start + (end - start) * t
        return OverviewChromeGeometry(
            side = at(side, 48f), gap = at(gap, 10f), inset = at(margin, 16f),
            outer = at(3f + 5f * (1f - compression), 9f),
            capsuleHeight = at(side + (34f - side) * compression, 48f),
            touchHeight = at(side + (48f - side) * compression, 48f),
            compression = remainingCompression,
            sideAlpha = (1f - remainingCompression / .72f).coerceIn(0f, 1f),
            sideScale = 1f - .34f * remainingCompression,
            sideTranslationY = 9f * remainingCompression,
        )
    }
}

/** Keep both copies of each side surface coincident through a compact-bar handoff. */
internal fun Modifier.overviewSideLayer(geometry: OverviewChromeGeometry, editing: Float = 0f): Modifier = glassLayer {
    alpha = geometry.sideAlpha * (1f - editing / .7f).coerceAtLeast(0f)
    scaleX = geometry.sideScale - .24f * editing
    scaleY = scaleX
    translationY = geometry.sideTranslationY.dp.toPx()
}

/** The floating page remains sharp while the controls behind it fall out of focus. */
internal fun Modifier.pinchChromeBlur(progress: Float, floating: Float): Modifier {
    val radius = 9.dp * (SafariMotion.smooth(progress / .36f) * floating)
    return if (radius > 0.dp) blur(radius, BlurredEdgeTreatment.Unbounded) else this
}

@Composable
internal fun SafariOverviewChrome(
    progress: State<Float>,
    pinchFloat: Float,
    compactProgress: State<Float>,
    privateGroup: Boolean,
    normalCount: Int,
    privateSupported: Boolean,
    enabled: Boolean,
    onNew: () -> Unit,
    onGroup: (Boolean) -> Unit,
    onDone: () -> Unit,
) = SafariTheme(privateMode = false) {
    val overview = progress.value.coerceIn(0f, 1f)
    val surfaceAlpha = OverviewChrome.blend(overview)
    val contentAlpha = OverviewChrome.incomingContent(overview)
    BoxWithConstraints(Modifier.widthIn(max = 650.dp).fillMaxWidth()) {
        val geometry = OverviewChrome.geometry(maxWidth.value, overview, compactProgress.value)
        val side = geometry.side.dp
        val height = geometry.capsuleHeight.dp
        val buttonHeight = geometry.touchHeight.dp
        Row(Modifier.fillMaxWidth().testTag("overview_grid_chrome").semantics {
            this[OverviewChrome.Progress] = overview
            this[OverviewChrome.SurfaceAlpha] = surfaceAlpha
            this[OverviewChrome.ContentAlpha] = contentAlpha
        }.blockWhen(!enabled).pinchChromeBlur(overview, pinchFloat)
            .padding(horizontal = geometry.inset.dp, vertical = geometry.outer.dp),
            horizontalArrangement = Arrangement.spacedBy(geometry.gap.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(side).height(buttonHeight).overviewSideLayer(geometry), contentAlignment = Alignment.Center) {
                Box(Modifier.requiredSize(side).glassLayer { alpha = surfaceAlpha }.glass(bottom = true))
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                    GlyphButton(SafariIcons.Plus, if (privateGroup) "新建无痕标签页" else "新建标签页",
                        Modifier.fillMaxSize().graphicsLayer { alpha = contentAlpha }.testTag("overview_add"),
                        enabled = enabled && (!privateGroup || privateSupported), size = 26.dp, onClick = onNew)
                }
            }
            Box(Modifier.weight(1f).heightIn(min = CompactTouchHeight), contentAlignment = Alignment.Center) {
                Box(Modifier.fillMaxWidth().height(height)) {
                    Box(Modifier.matchParentSize().glassLayer { alpha = surfaceAlpha }
                        .glass(3.dp, bottom = true).testTag("overview_chrome_capsule"))
                    SegmentPicker(listOf("普通 ($normalCount)", "无痕"), if (privateGroup) 1 else 0,
                        Modifier.fillMaxSize().graphicsLayer { alpha = contentAlpha }) {
                        if (enabled) onGroup(it == 1)
                    }
                }
            }
            Box(Modifier.width(side).height(buttonHeight).overviewSideLayer(geometry), contentAlignment = Alignment.Center) {
                Box(Modifier.matchParentSize().graphicsLayer { alpha = surfaceAlpha }
                    .background(MaterialTheme.colorScheme.primary, CircleShape))
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onPrimary) {
                    GlyphButton(SafariIcons.Check, "完成",
                        Modifier.fillMaxSize().graphicsLayer { alpha = contentAlpha }.testTag("tabs_done"),
                        enabled = enabled, size = 25.dp, onClick = onDone)
                }
            }
        }
    }
}
