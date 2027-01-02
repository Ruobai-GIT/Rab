package dev.m0browser.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import dev.m0browser.browser.core.TabInfoDto

/** One current normal start page's real display lists. Compose releases the layers
 * on tab/navigation/configuration changes; no bitmap or cross-tab cache is created. */
@Stable
internal class StartPageRender(
    val tabId: String,
    val background: GraphicsLayer,
    val content: GraphicsLayer,
    val viewport: State<Rect>,
) {
    var backgroundReady by mutableStateOf(false)
    var bounds by mutableStateOf(Rect.Zero)

    fun isReady(page: Rect): Boolean = backgroundReady && !page.isEmpty && bounds == page &&
        content.size.width.toFloat() == page.width && content.size.height.toFloat() == page.height &&
        background.size.width >= page.right && background.size.height >= page.bottom

    fun matches(tab: TabInfoDto, page: Rect): Boolean = tab.mode == 0u && tab.confirmedUrl.isBlank() &&
        tab.tabId == tabId && isReady(page)
}

@Composable
internal fun rememberStartPageRender(tab: TabInfoDto?, enabled: Boolean, viewport: State<Rect>): StartPageRender? {
    if (!enabled || tab == null || tab.mode != 0u) return null
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    return key(tab.tabId, tab.navSeq, configuration.screenWidthDp, configuration.screenHeightDp,
        density.density, density.fontScale) {
        val background = rememberGraphicsLayer()
        val content = rememberGraphicsLayer()
        remember(background, content) { StartPageRender(tab.tabId, background, content, viewport) }
    }
}

internal fun Modifier.recordStartBackground(render: StartPageRender?): Modifier = if (render == null) this else drawWithContent {
    render.background.record { this@drawWithContent.drawContent() }
    render.backgroundReady = true
    drawLayer(render.background)
}

internal fun Modifier.recordStartContent(render: StartPageRender?): Modifier = if (render == null) this else drawWithContent {
    render.content.record { this@drawWithContent.drawContent() }
    val page = render.viewport.value
    render.bounds = if (!page.isEmpty && size == page.size) page else Rect.Zero
    if (render.isReady(page)) drawStartPage(render, page) else drawLayer(render.content)
}

/** Keep the live shadow-casting face as opaque as the parked preview without
 * baking the wallpaper into the independent content display list. */
private fun DrawScope.drawStartPage(render: StartPageRender, page: Rect) {
    clipRect(0f, 0f, page.width, page.height) {
        translate(-page.left, -page.top) { drawLayer(render.background) }
        drawLayer(render.content)
    }
}

/** Reuse the actual scrolled content and the corresponding slice of the full
 * wallpaper. This drawing has no clickable children or duplicate page semantics. */
@Composable
internal fun RenderedStartPreview(render: StartPageRender, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().testTag("start_preview_" + render.tabId)) {
        Canvas(Modifier.fillMaxSize().clipToBounds().testTag("start_render_" + render.tabId).clearAndSetSemantics { }) {
            val page = render.bounds
            if (!render.isReady(page)) return@Canvas
            scale(size.width / page.width, pivot = Offset.Zero) {
                drawStartPage(render, page)
            }
        }
    }
}
