package dev.m0browser.test

import android.animation.ValueAnimator
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.PixelCopy
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowManager
import android.webkit.WebView
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.click as tap
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewFeature
import dev.m0browser.MainActivity
import dev.m0browser.browser.TestPages
import dev.m0browser.ui.shouldReleaseAddressKeyboardOwnership
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class SafariUiTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    private val host get() = rule.activity.hostForTest()
    private val initialIds = mutableSetOf<String>()
    private val scrollBookmarks = mutableListOf<String>()
    private lateinit var tabId: String

    @Before
    fun newNormalTab() {
        M0TestSupport.waitUntil("SQLite bridge ready", 30_000L) {
            rule.activity.isRealBridgeReadyForTest() && host.currentSnapshot().selectedTabId != null
        }
        initialIds.addAll(host.currentSnapshot().tabs.map { it.tabId })
        pageAction("new_normal_button")
        tabId = requireNotNull(host.currentSnapshot().selectedTabId)
        assertFalse(tabId in initialIds)
        rule.onNodeWithTag("start_page").assertIsDisplayed()
    }

    @After
    fun closeCreatedTabs() {
        if (scrollBookmarks.isNotEmpty()) {
            val bridge = M0TestSupport.app().getBrowserBridgeBlocking(timeoutMs = 10_000L)
            scrollBookmarks.forEach(bridge::removeBookmark)
        }
        if (!::tabId.isInitialized) return
        M0TestSupport.runOnMainSync {
            host.currentSnapshot().tabs.filterNot { it.tabId in initialIds }.forEach { host.closeTab(it.tabId) }
        }
    }

    private fun click(tag: String) {
        if (tag == "cancel_edit") rule.awaitAddressControl(tag)
        rule.onNodeWithTag(tag).assertIsEnabled().performClick()
        rule.waitForIdle()
    }

    private fun <T> withTaggedSemantics(
        tag: String,
        useUnmergedTree: Boolean = false,
        block: (SemanticsConfiguration) -> T,
    ): T {
        // Compose 1.7.6's single-node fetch prints lazy semantics on the test thread.
        // Collect without reading config, then inspect and invoke actions on the UI thread.
        val nodes = rule.onAllNodes(SemanticsMatcher("all semantics nodes") { true }, useUnmergedTree)
            .fetchSemanticsNodes()
        return rule.runOnIdle {
            val matches = nodes.filter { it.config.getOrElse(SemanticsProperties.TestTag) { "" } == tag }
            assertEquals("exactly one semantics node tagged $tag", 1, matches.size)
            block(matches.single().config)
        }
    }

    private data class OverviewChromeLayer(
        val bounds: Rect,
        val progress: Float,
        val surfaceAlpha: Float,
        val contentAlpha: Float,
    )

    private data class PageFlightFrame(val visible: Rect, val tile: Rect)

    private fun pageFlightFrame(id: String = tabId): PageFlightFrame {
        val nodes = rule.onAllNodes(SemanticsMatcher("all page-flight diagnostics") { true }, true)
            .fetchSemanticsNodes()
        return rule.runOnIdle {
            val matches = nodes.filter { node ->
                node.config.firstOrNull { it.key.name == "PageFlightTabId" }?.value == id
            }
            assertEquals("exactly one flying layer for $id", 1, matches.size)
            val config = matches.single().config
            fun bounds(name: String) = requireNotNull(config.firstOrNull { it.key.name == name }?.value as? Rect)
            PageFlightFrame(bounds("PageFlightVisibleBounds"), bounds("PageFlightTileBounds"))
        }
    }

    private data class OverviewChromeFrame(
        val browse: OverviewChromeLayer,
        val grid: OverviewChromeLayer?,
        val address: Rect,
        val overview: Rect?,
        val browseHits: List<String>,
        val gridHits: List<String>,
    )

    private fun overviewChromeFrame(): OverviewChromeFrame {
        // Fetch both trees before reading any lazy configuration or layout coordinates.
        val unmerged = rule.onAllNodes(SemanticsMatcher("all chrome diagnostics") { true }, true)
            .fetchSemanticsNodes()
        val merged = rule.onAllNodes(SemanticsMatcher("all chrome actions") { true })
            .fetchSemanticsNodes()
        return rule.runOnIdle {
            fun tagged(tag: String) = unmerged.filter {
                it.config.getOrElse(SemanticsProperties.TestTag) { "" } == tag
            }.also { assertTrue("at most one diagnostic node tagged $tag", it.size <= 1) }.singleOrNull()
            fun value(config: SemanticsConfiguration, name: String): Float = requireNotNull(
                config.firstOrNull { it.key.name == name }?.value as? Float
            ) { "missing $name" }
            fun layer(tag: String): OverviewChromeLayer? = tagged(tag)?.let { node ->
                OverviewChromeLayer(node.boundsInWindow,
                    value(node.config, "OverviewChromeProgress"),
                    value(node.config, "OverviewChromeSurfaceAlpha"),
                    value(node.config, "OverviewChromeContentAlpha"))
            }
            fun hits(tags: Set<String>): List<String> = merged.mapNotNull { node ->
                val config = node.config
                val tag = config.getOrElse(SemanticsProperties.TestTag) { "" }
                tag.takeIf { it in tags && !config.contains(SemanticsProperties.Disabled) &&
                    (config.contains(SemanticsActions.OnClick) || config.contains(SemanticsActions.OnLongClick) ||
                        config.contains(SemanticsActions.SetText) || config.contains(SemanticsActions.RequestFocus)) }
            }.sorted()
            OverviewChromeFrame(
                browse = requireNotNull(layer("overview_browse_chrome")),
                grid = layer("overview_grid_chrome"),
                address = requireNotNull(tagged("address_capsule")).boundsInWindow,
                overview = tagged("overview_chrome_capsule")?.boundsInWindow,
                browseHits = hits(setOf("back", "tabs_button", "address_bar", "page_menu", "reload",
                    "voice_search", "address_go", "cancel_edit")),
                gridHits = hits(setOf("tabs_done", "overview_add")),
            )
        }
    }

    private fun assertOverviewChromeFrame(sample: OverviewChromeFrame, label: String) {
        val browse = sample.browse
        fun finiteBounds(bounds: Rect) {
            assertTrue("$label finite nonempty bounds $bounds",
                listOf(bounds.left, bounds.top, bounds.right, bounds.bottom).all { it.isFinite() } &&
                    bounds.width > 0f && bounds.height > 0f)
        }
        fun layer(layer: OverviewChromeLayer) {
            finiteBounds(layer.bounds)
            assertTrue("$label finite progress and opacity $layer",
                listOf(layer.progress, layer.surfaceAlpha, layer.contentAlpha).all { it.isFinite() && it in 0f..1f })
        }
        fun aligned(expected: Rect, actual: Rect) {
            assertEquals("$label center x", expected.center.x, actual.center.x, 2f)
            assertEquals("$label center y", expected.center.y, actual.center.y, 2f)
            assertEquals("$label width", expected.width, actual.width, 2f)
            assertEquals("$label height", expected.height, actual.height, 2f)
        }
        layer(browse)
        finiteBounds(sample.address)
        val moving = browse.progress > 0f && browse.progress < 1f
        if (moving) {
            assertTrue("$label both moving rows must be present", sample.grid != null && sample.overview != null)
            assertTrue("$label browser actions still reachable ${sample.browseHits}", sample.browseHits.isEmpty())
            assertTrue("$label overview actions still reachable ${sample.gridHits}", sample.gridHits.isEmpty())
        }
        sample.grid?.let { grid ->
            layer(grid)
            assertEquals("$label shared progress", browse.progress, grid.progress, .0001f)
            assertEquals("$label complementary glass opacity", 1f, browse.surfaceAlpha + grid.surfaceAlpha, .001f)
            assertTrue("$label browser and overview labels overlap",
                browse.contentAlpha <= .001f || grid.contentAlpha <= .001f)
            aligned(browse.bounds, grid.bounds)
            val capsule = requireNotNull(sample.overview)
            finiteBounds(capsule)
            aligned(sample.address, capsule)
        }
    }

    private fun overviewChromeCsv() = StringBuilder(
        "direction,ms,browseProgress,gridProgress,browseLeft,browseTop,browseRight,browseBottom," +
            "gridLeft,gridTop,gridRight,gridBottom,addressLeft,addressTop,addressRight,addressBottom," +
            "overviewLeft,overviewTop,overviewRight,overviewBottom,browseSurfaceAlpha,gridSurfaceAlpha," +
            "browseContentAlpha,gridContentAlpha,mergedBrowseHits,mergedGridHits\n")

    private fun appendOverviewChromeCsv(csv: StringBuilder, direction: String, elapsed: Long, sample: OverviewChromeFrame) {
        fun bounds(rect: Rect?): List<Any?> = listOf(rect?.left, rect?.top, rect?.right, rect?.bottom)
        val values = listOf(direction, elapsed, sample.browse.progress, sample.grid?.progress) +
            bounds(sample.browse.bounds) + bounds(sample.grid?.bounds) + bounds(sample.address) + bounds(sample.overview) +
            listOf(sample.browse.surfaceAlpha, sample.grid?.surfaceAlpha, sample.browse.contentAlpha,
                sample.grid?.contentAlpha, sample.browseHits.joinToString("|"), sample.gridHits.joinToString("|"))
        csv.appendLine(values.joinToString(",") { it?.toString().orEmpty() })
    }

    private fun assertAddressEditor(text: String) {
        withTaggedSemantics("address_bar") { config ->
            assertTrue("address editor must already be focused", config[SemanticsProperties.Focused])
            assertEquals(text, config[SemanticsProperties.EditableText].text)
        }
    }

    private fun prepareScrollableStartPage() {
        val bridge = M0TestSupport.app().getBrowserBridgeBlocking(timeoutMs = 10_000L)
        val key = java.util.UUID.randomUUID().toString()
        repeat(12) { index ->
            scrollBookmarks += bridge.addFavorite("https://scroll.example.test/$key/$index", "示例 "+(index + 1))
        }
        M0TestSupport.runOnMainSync {
            androidx.lifecycle.ViewModelProvider(rule.activity)[dev.m0browser.BrowserViewModel::class.java].refreshLibrary()
        }
        rule.waitUntil(10_000L) { rule.onAllNodesWithTag("favorite_tile").fetchSemanticsNodes().size == 12 }
    }

    private fun pageAction(tag: String) {
        click("page_menu")
        rule.onNodeWithTag(tag).performScrollTo()
        click(tag)
    }

    private fun visit(url: String, expectedId: String = tabId) {
        click("address_bar")
        val address = rule.onNodeWithTag("address_bar")
        address.performTextClearance()
        address.performTextInput(url)
        rule.waitForIdle()
        address.assertTextEquals(url)
        address.performImeAction()
        awaitPage(url, expectedId)
    }

    private fun awaitPage(url: String, expectedId: String = tabId) {
        M0TestSupport.waitUntil("visible, committed page $url", 25_000L) {
            // The start page hides the WebView's parent. Pump Compose frames while waiting
            // for native navigation callbacks so AndroidView.update can reveal it.
            rule.waitForIdle()
            M0TestSupport.runOnMainSyncReturn {
                val snapshot = host.currentSnapshot()
                val tab = snapshot.tabs.singleOrNull { it.isSelected }
                val view = host.getViewInstance(expectedId)?.webView
                val ready = snapshot.selectedTabId == expectedId && tab?.tabId == expectedId &&
                    !tab.loading && tab.confirmedUrl == url && view?.url == url && view.isShown
                if (!ready) throw AssertionError(
                    "expectedTab=$expectedId selected=${snapshot.selectedTabId} marked=${tab?.tabId} " +
                        "loading=${tab?.loading} confirmed=${tab?.confirmedUrl} webUrl=${view?.url} " +
                        "shown=${view?.isShown} attached=${view?.isAttachedToWindow} visibility=${view?.visibility} " +
                        "parent=${(view?.parent as? View)?.visibility} status=${host.lastStatusMessage}"
                )
                true
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("connection_https_secure", useUnmergedTree = true).assertIsDisplayed()
    }

    private val captureMotion get() = InstrumentationRegistry.getArguments().getString("captureMotion") == "true"
    private val reports get() = File(M0TestSupport.context().getExternalFilesDir(null), "m0-reports").apply { mkdirs() }

    // Capture only this app window, never the display or a private tab. This also
    // serves pixel assertions when saving motion evidence is disabled.
    private fun captureWindowFrame(boundsInWindow: Rect? = null): Bitmap {
        rule.waitForIdle()
        val window = rule.activity.window
        val ready = CountDownLatch(1)
        var status = -1
        var attempts = 0
        val handler = Handler(Looper.getMainLooper())
        var drawListener: ViewTreeObserver.OnDrawListener? = null
        var active = true
        var copying = false
        val bitmap = M0TestSupport.runOnMainSyncReturn {
            check(window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0)
            check(host.currentSnapshot().tabs.none { it.mode == 1u })
            val decor = window.decorView
            // Round the window-coordinate crop's edges without scaling its pixels.
            // Do not mix boundsInRoot with the window's system-bar offset.
            val crop = boundsInWindow?.let { bounds ->
                check(listOf(bounds.left, bounds.top, bounds.right, bounds.bottom).all { it.isFinite() })
                android.graphics.Rect(bounds.left.roundToInt(), bounds.top.roundToInt(),
                    bounds.right.roundToInt(), bounds.bottom.roundToInt()).also {
                    check(it.left >= 0 && it.top >= 0 && it.right <= decor.width && it.bottom <= decor.height &&
                        it.width() > 0 && it.height() > 0) { "capture outside app window: $it in ${decor.width}x${decor.height}" }
                }
            }
            val image = Bitmap.createBitmap(crop?.width() ?: decor.width, crop?.height() ?: decor.height,
                Bitmap.Config.ARGB_8888)
            fun copyFrame() {
                if (!active) return
                attempts++
                copying = true
                PixelCopy.request(window, crop, image, { result ->
                    copying = false
                    if (!active) {
                        image.recycle()
                        return@request
                    }
                    if (result == PixelCopy.ERROR_TIMEOUT && attempts < 3) {
                        handler.postDelayed({ copyFrame() }, 16L)
                    } else {
                        status = result
                        ready.countDown()
                    }
                }, handler)
            }
            var scheduled = false
            val observer = decor.viewTreeObserver
            val listener = object : ViewTreeObserver.OnDrawListener {
                override fun onDraw() {
                    if (scheduled) return
                    scheduled = true
                    // OnDraw runs before submission. Copy on the following real
                    // frame, without advancing the frozen Compose animation clock.
                    decor.post { if (observer.isAlive) observer.removeOnDrawListener(this) }
                    decor.postOnAnimation { copyFrame() }
                }
            }
            drawListener = listener
            observer.addOnDrawListener(listener)
            decor.invalidate()
            image
        }
        try {
            assertTrue("app window did not draw/copy within 8 seconds", ready.await(8, TimeUnit.SECONDS))
            assertEquals("PixelCopy status $status after $attempts attempt(s)", PixelCopy.SUCCESS, status)
            return bitmap
        } catch (error: Throwable) {
            // PixelCopy cannot be cancelled. Let its callback recycle an abandoned
            // in-flight image instead of recycling a buffer while it is being written.
            M0TestSupport.runOnMainSync {
                active = false
                if (!copying) bitmap.recycle()
            }
            throw error
        } finally {
            M0TestSupport.runOnMainSync {
                val observer = window.decorView.viewTreeObserver
                if (observer.isAlive) drawListener?.let(observer::removeOnDrawListener)
            }
        }
    }

    // Only evidence saving is gated; pixel assertions always capture the window.
    private fun frame(name: String, inspect: (Bitmap) -> Unit = {}) {
        if (!captureMotion) return
        val bitmap = captureWindowFrame()
        try {
            File(reports, "motion-$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            inspect(bitmap)
        } finally { bitmap.recycle() }
    }

    // PixelCopy reads one settled window frame at a time. These are animation samples, not FPS.
    private fun sampleFlight(direction: String, frames: IntRange, onFrame: ((Int) -> Unit)? = null) {
        if (!captureMotion || !ValueAnimator.areAnimatorsEnabled()) {
            for (index in frames) {
                rule.mainClock.advanceTimeBy(16L)
                onFrame?.invoke(index)
            }
            return
        }
        for (index in frames) {
            rule.mainClock.advanceTimeByFrame()
            onFrame?.invoke(index)
            frame(direction + "-" + (index * 16).toString().padStart(3, '0'))
        }
    }

    @Test
    fun launchResourcesMatchTheDayAndNightBrowser() {
        val app = M0TestSupport.context()
        assertEquals("dev.m0browser", app.packageName)
        assertEquals("Rab", app.applicationInfo.loadLabel(app.packageManager).toString())
        val apk = app.packageManager.getPackageInfo(app.packageName, 0)
        val build = requireNotNull(apk.versionName).removePrefix("0.2.").toLong()
        assertEquals("0.2.$build", apk.versionName)
        assertEquals(20_000L + build, apk.longVersionCode)
        println("Rab ${apk.versionName} (${apk.longVersionCode}) ${app.packageName}")
        val icon = app.applicationInfo.loadIcon(app.packageManager)
        assertTrue("launcher must resolve the packaged adaptive icon", icon is AdaptiveIconDrawable)
        fun color(mode: Int): Int {
            val config = Configuration(app.resources.configuration)
            config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
            val theme = app.createConfigurationContext(config).resources.newTheme()
            theme.applyStyle(app.applicationInfo.theme, true)
            val background = TypedValue()
            assertTrue(theme.resolveAttribute(android.R.attr.windowBackground, background, true))
            return background.data
        }
        assertEquals(0xFFF2F2F7.toInt(), color(Configuration.UI_MODE_NIGHT_NO))
        assertEquals(0xFF1A1A1C.toInt(), color(Configuration.UI_MODE_NIGHT_YES))
        if (captureMotion) {
            val image = Bitmap.createBitmap(288, 288, Bitmap.Config.ARGB_8888)
            try {
                icon.setBounds(0, 0, image.width, image.height)
                icon.draw(Canvas(image))
                File(reports, "launcher-icon.png").outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { image.recycle() }
        }
    }

    @Test
    fun startSectionsNavigateInPlaceAndRestoreScrollAndFocus() {
        prepareScrollableStartPage()
        val sections = listOf("start_home", "library", "reading", "history")
        // Compare the window positions of the controls and the backdrop independently.
        fun bounds(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInWindow
        fun firstFavoriteY() = rule.onAllNodesWithTag("favorite_tile").fetchSemanticsNodes().first().positionInWindow.y
        fun geometry(): String {
            val root = rule.onRoot().fetchSemanticsNode()
            val top = bounds("start_sections")
            val bottom = bounds("address_capsule")
            return rule.runOnIdle {
                val decor = rule.activity.window.decorView
                val origin = IntArray(2)
                decor.findViewById<View>(android.R.id.content).getLocationInWindow(origin)
                "window=${decor.width}x${decor.height} content=${origin.contentToString()} " +
                    "root=${root.boundsInWindow} sections=$top address=$bottom"
            }
        }
        rule.awaitAddressControl("tabs_button")
        val bar = bounds("address_capsule")
        val top = bounds("start_sections")
        val initialRoot = rule.onRoot().fetchSemanticsNode().boundsInWindow
        val initial = geometry()
        fun selected(tag: String) {
            rule.waitForIdle()
            sections.forEach {
                val action = rule.onNodeWithTag(it).assertIsDisplayed()
                if (it == tag) action.assertIsSelected() else action.assertIsNotSelected()
            }
            rule.onNodeWithTag(if (tag == "start_home") "start_content" else "content_" + tag).assertIsDisplayed()
            rule.onNodeWithTag("library_sheet").assertDoesNotExist()
            rule.onNodeWithText("完成").assertDoesNotExist()
            val actualBar = bounds("address_capsule")
            val actualTop = bounds("start_sections")
            if (bar != actualBar || top != actualTop) throw AssertionError("$tag before $initial after ${geometry()}")
            assertEquals(tabId, host.currentSnapshot().selectedTabId)
        }
        selected("start_home")
        val homePageBounds = bounds("section_page_start_home")
        val before = firstFavoriteY()
        val density = rule.activity.resources.displayMetrics.density
        rule.onNodeWithTag("start_content").performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 92f * density) }
        rule.waitForIdle()
        val scrolled = firstFavoriteY()
        assertTrue(scrolled < before)
        frame("36-section-000")
        rule.mainClock.autoAdvance = false
        try {
            rule.onNodeWithTag("library").performSemanticsAction(SemanticsActions.OnClick)
            sampleFlight("36-section", 1..18) { index ->
                if (index == 9 && ValueAnimator.areAnimatorsEnabled()) {
                    assertEquals(homePageBounds, bounds("section_page_start_home"))
                    assertEquals(homePageBounds, bounds("section_page_library"))
                }
            }
        } finally { rule.mainClock.autoAdvance = true }
        selected("library")
        click("add_bookmark")
        rule.onNodeWithTag("favorite_url").assertIsDisplayed()
        rule.onNodeWithText("取消").performClick()
        selected("library")
        click("reading")
        selected("reading")
        click("address_bar")
        rule.onNodeWithTag("address_bar").assertIsFocused()
        click("cancel_edit")
        rule.awaitAddressControl("tabs_button")
        selected("reading")
        click("history")
        selected("history")
        click("clear_data")
        rule.onNodeWithText("确认清除").assertIsDisplayed()
        rule.onNodeWithText("取消").performClick()
        selected("history")
        click("back")
        selected("start_home")
        assertEquals(scrolled, firstFavoriteY(), 1f)
        // Reverse twice before the first slide has landed, then recreate the activity.
        rule.mainClock.autoAdvance = false
        try {
            for (tag in listOf("history", "library", "reading")) {
                rule.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)
                rule.mainClock.advanceTimeBy(64)
                rule.onNodeWithTag(tag).assertIsSelected()
                assertEquals(top, bounds("start_sections"))
                rule.onNodeWithTag("library_sheet").assertDoesNotExist()
                if (ValueAnimator.areAnimatorsEnabled()) frame("37-interrupt-" + tag)
            }
        } finally { rule.mainClock.autoAdvance = true }
        selected("reading")
        rule.activityRule.scenario.recreate()
        M0TestSupport.waitUntil("start section reattached") {
            rule.activity.isRealBridgeReadyForTest() && host.currentSnapshot().selectedTabId == tabId
        }
        rule.awaitAddressControl("tabs_button")
        if (captureMotion) {
            frame("47-section-restored")
            File(reports, "section-window.txt").writeText("before $initial\nafter ${geometry()}\n")
        }
        assertEquals(geometry(), initialRoot, rule.onRoot().fetchSemanticsNode().boundsInWindow)
        selected("reading")
        M0TestSupport.runOnMainSync { rule.activity.onBackPressedDispatcher.onBackPressed() }
        selected("start_home")
        click("start_home")
        selected("start_home")
        rule.onNodeWithTag("new_normal_button").assertDoesNotExist()
        click("history")
        pageAction("new_normal_button")
        rule.onNodeWithTag("start_home").assertIsSelected()
        click("tabs_button")
        rule.onNodeWithTag("start_preview_" + tabId, useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("tab_card_" + tabId).assertTextContains("历史记录")
        frame("41-section-grid")
        click("tab_card_" + tabId)
        selected("history")
        click("back")
        selected("start_home")
        assertEquals(scrolled, firstFavoriteY(), 1f)
    }

    @Test
    fun dragCanBeginOnAnySectionAndReverseBeforeCommitting() {
        fun bounds(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val home = bounds("start_home").center
        val books = bounds("library").center
        val read = bounds("reading").center
        val history = bounds("history").center
        val tabs = bounds("tabs_button").center
        val bar = bounds("address_capsule")
        fun unchanged() {
            rule.onNodeWithTag("start_home").assertIsSelected()
            rule.onNodeWithTag("start_content").assertIsDisplayed()
            rule.onNodeWithTag("tab_overview").assertDoesNotExist()
            assertEquals(tabId, host.currentSnapshot().selectedTabId)
            assertEquals(bar, bounds("address_capsule"))
        }
        // Holding an unselected slot lifts that slot. No list changes until release.
        frame("60-drag-00")
        rule.onRoot().performTouchInput { down(books) }
        try {
            val points = listOf(books, (books + read) / 2f, read, (read + history) / 2f, history,
                (read + history) / 2f, read)
            for ((index, point) in points.withIndex()) {
                if (index > 0) rule.onRoot().performTouchInput { moveTo(point, 45L) }
                unchanged()
                assertEquals("finger over slot $index", point.x, bounds("section_highlight").center.x, 3f)
                frame("60-drag-0" + (index + 1))
            }
        } finally { rule.onRoot().performTouchInput { up() } }
        rule.onNodeWithTag("reading").assertIsSelected()
        rule.onNodeWithTag("content_reading").assertIsDisplayed()
        frame("60-drag-08")
        rule.onRoot().performTouchInput { down(books); moveTo(history, 100L); up() }
        rule.onNodeWithTag("history").assertIsSelected()
        rule.onRoot().performTouchInput { tap(home) }
        unchanged()
        rule.onRoot().performTouchInput { down(history); moveTo(books, 110L); cancel() }
        unchanged()
        rule.onRoot().performTouchInput { down(read); moveTo(books, 110L); down(1, tabs); up(0); up(1) }
        unchanged()
        rule.onRoot().performTouchInput { down(history) }
        M0TestSupport.runOnMainSync { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.onRoot().performTouchInput { moveTo(read, 75L); up() }
        unchanged()
        assertEquals(home.x, bounds("section_highlight").center.x, 3f)
    }

    @Test
    fun slidingTheSelectedSectionPreviewsWithoutSwitchingUntilRelease() {
        fun bounds(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val density = rule.activity.resources.displayMetrics.density
        val slots = listOf("start_home", "library", "reading", "history").associateWith(::bounds)
        val origin = bounds("start_home").center
        val end = bounds("history").center
        val step = (end - origin) / 3f
        val top = bounds("start_sections")
        val bar = bounds("address_capsule")
        val resting = bounds("section_highlight")
        fun onHome() {
            rule.onNodeWithTag("start_home").assertIsSelected()
            rule.onNodeWithTag("start_content").assertIsDisplayed()
            rule.onNodeWithTag("library_sheet").assertDoesNotExist()
            rule.onNodeWithTag("tab_overview").assertDoesNotExist()
            rule.onNodeWithTag("cancel_edit").assertDoesNotExist()
            assertEquals(top, bounds("start_sections"))
            assertEquals(bar, bounds("address_capsule"))
            for ((tag, slot) in slots) assertEquals("fixed selectable $tag", slot, bounds(tag))
        }
        fun downAndMove() {
            rule.onRoot().performTouchInput { down(origin); moveTo(origin + step * 1.8f, 90L) }
        }
        val samples = mutableListOf("index,expectedX,actualX,width,height")
        val lensSamples = mutableListOf("index,left,top,right,bottom,trackBottom,booksCenter,readingCenter")
        rule.onRoot().performTouchInput { down(origin) }
        try {
            for (i in 0..6) {
                val point = origin + step * (i * .5f)
                if (i > 0) rule.onRoot().performTouchInput { moveTo(point, 40L) }
                onHome()
                val pill = bounds("section_highlight")
                assertEquals(point.x, pill.center.x, 3f)
                assertTrue("expected lift: $pill vs $resting", pill.height > resting.height)
                assertTrue("pressed lens must extend below the fixed track: $pill vs $top",
                    pill.bottom >= top.bottom + 1.5f * density && pill.bottom <= top.bottom + 4f * density)
                if (i == 0) frame("59-section-lens-pressed")
                if (i == 3) {
                    val books = slots.getValue("library").center.x
                    val reading = slots.getValue("reading").center.x
                    val nearBooks = if (books < reading) pill.left else pill.right
                    val nearReading = if (books < reading) pill.right else pill.left
                    assertTrue("lens edge must cross the book glyph: $pill at $books",
                        kotlin.math.abs(nearBooks - books) < 9f * density)
                    assertTrue("lens edge must cross the reading glyph: $pill at $reading",
                        kotlin.math.abs(nearReading - reading) < 12f * density)
                    for ((tag, title) in listOf("library" to "书签", "reading" to "阅读列表")) {
                        rule.onAllNodesWithTag(tag).assertCountEquals(1)
                        withTaggedSemantics(tag) { config ->
                            assertEquals(listOf(title), config[SemanticsProperties.ContentDescription])
                        }
                    }
                    frame("59-section-lens-boundary")
                }
                samples.add(listOf(i, point.x, pill.center.x, pill.width, pill.height).joinToString(","))
                lensSamples.add(listOf(i, pill.left, pill.top, pill.right, pill.bottom, top.bottom,
                    slots.getValue("library").center.x, slots.getValue("reading").center.x).joinToString(","))
                frame("55-scrub-0$i")
            }
        } finally { rule.onRoot().performTouchInput { up() } }
        rule.onNodeWithTag("history").assertIsSelected()
        rule.onNodeWithTag("content_history").assertIsDisplayed()
        rule.onNodeWithTag("library_sheet").assertDoesNotExist()
        assertEquals(end.x, bounds("section_highlight").center.x, 2f)
        assertEquals("released lens returns to its resting height", resting.height, bounds("section_highlight").height, 2f)
        frame("55-scrub-07")
        if (captureMotion) File(reports, "section-scrub.csv").writeText(samples.joinToString("\n"))
        if (captureMotion) File(reports, "section-lens.csv").writeText(lensSamples.joinToString("\n"))
        // Reverse a committed selection, then try touch cancel, leaving the track, multitouch and Back.
        rule.onRoot().performTouchInput { down(end); moveTo(origin, 135L); up() }
        onHome()
        downAndMove()
        rule.onRoot().performTouchInput { cancel() }
        onHome()
        downAndMove()
        rule.onRoot().performTouchInput { moveTo(end + Offset(0f, top.height * 2f), 64L); up() }
        onHome()
        downAndMove()
        rule.onRoot().performTouchInput { down(1, end); up(1); up(0) }
        onHome()
        for (tag in listOf("tabs_button", "address_bar")) {
            val other = bounds(tag).center
            downAndMove()
            rule.onRoot().performTouchInput {
                down(1, other)
                if (tag == "tabs_button") { up(1); up(0) } else { up(0); up(1) }
            }
            onHome()
        }
        downAndMove()
        rule.waitForIdle()
        M0TestSupport.runOnMainSync { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.onRoot().performTouchInput { up() }
        onHome()
        assertEquals(resting, bounds("section_highlight"))
        val center = (origin + end) / 2f
        val radius = (end - origin).getDistance() / 2f
        // Back cancels even a stationary hold until all fingers have lifted.
        rule.onRoot().performTouchInput { down(0, origin) }
        M0TestSupport.runOnMainSync { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.onRoot().performTouchInput { down(1, end) }
        touchPair(center, radius * .42f, duration = 155L)
        releasePair()
        onHome()
        // A fresh pinch that starts on the selector before horizontal slop belongs to the overview.
        touchPair(center, radius, start = true)
        touchPair(center, radius * .42f, duration = 155L)
        releasePair()
        rule.onNodeWithTag("tab_overview").assertIsDisplayed()
        click("tabs_done")
        onHome()
        assertEquals(tabId, host.currentSnapshot().selectedTabId)
    }

    private fun touchPair(midpoint: Offset, halfSpan: Float, start: Boolean = false, duration: Long = 60L) {
        val delta = Offset(halfSpan, 0f)
        rule.onRoot().performTouchInput {
            if (start) {
                down(0, midpoint - delta)
                down(1, midpoint + delta)
            } else {
                updatePointerTo(0, midpoint - delta)
                updatePointerTo(1, midpoint + delta)
                move(duration)
            }
        }
    }

    private fun releasePair(cancelled: Boolean = false) {
        rule.onRoot().performTouchInput {
            if (cancelled) cancel() else {
                up(1)
                up(0)
            }
        }
        rule.waitForIdle()
    }

    private fun sampleRelease(
        name: String,
        frames: IntRange = 1..14,
        onRelease: (() -> Unit)? = null,
        onFrame: ((Int) -> Unit)? = null,
    ) {
        rule.mainClock.autoAdvance = false
        try {
            releasePair()
            onRelease?.invoke()
            sampleFlight(name, frames, onFrame)
        } finally { rule.mainClock.autoAdvance = true }
        rule.waitForIdle()
    }

    // Compare the visible content, including glyph/row edges, instead of allowing
    // a largely empty background to hide a missing recent/frequent/history list.
    private fun assertStartRenderPixels(source: Bitmap, preview: Bitmap, regions: List<Rect>, label: String) {
        val expected = Bitmap.createScaledBitmap(source, preview.width, preview.height, true)
        try {
            for ((index, region) in regions.withIndex()) {
                val sx = preview.width.toFloat() / source.width
                val sy = preview.height.toFloat() / source.height
                val left = (region.left * sx).toInt().coerceIn(3, preview.width - 4)
                val right = (region.right * sx).toInt().coerceIn(left + 1, preview.width - 3)
                val top = (region.top * sy).toInt().coerceIn(3, preview.height - 4)
                val bottom = (region.bottom * sy).toInt().coerceIn(top + 1, preview.height - 3)
                fun difference(a: Int, b: Int): Int = maxOf(
                    kotlin.math.abs(Color.red(a) - Color.red(b)),
                    kotlin.math.abs(Color.green(a) - Color.green(b)),
                    kotlin.math.abs(Color.blue(a) - Color.blue(b)))
                var edges = 0
                var missing = 0
                var error = 0L
                for (y in top until bottom) for (x in left until right) {
                    val pixel = expected.getPixel(x, y)
                    if (maxOf(difference(pixel, expected.getPixel(x + 2, y)),
                            difference(pixel, expected.getPixel(x, y + 2))) < 36) continue
                    // A one-pixel raster/rounding shift is allowed; missing text or
                    // a replaced scroll slice still has no matching nearby pixel.
                    var nearest = 255
                    for (dy in -1..1) for (dx in -1..1) {
                        nearest = minOf(nearest, difference(pixel, preview.getPixel(x + dx, y + dy)))
                    }
                    edges++
                    error += nearest
                    if (nearest > 48) missing++
                }
                assertTrue("$label region$index must contain real row/text detail: $edges", edges >= 60)
                assertTrue("$label region$index lost content: missing=$missing/$edges error=$error",
                    missing.toFloat() / edges < .32f && error.toFloat() / edges < 24f)
            }
        } finally { if (expected !== source) expected.recycle() }
    }

    // Text/row edges do not detect a flat grey band. Keep each column separate
    // so a narrow strip cannot disappear into an otherwise correct page average.
    private fun assertStartRenderBackground(source: Bitmap, preview: Bitmap, label: String) {
        val expected = Bitmap.createScaledBitmap(source, preview.width, preview.height, true)
        try {
            fun difference(a: Int, b: Int): Int = maxOf(
                kotlin.math.abs(Color.red(a) - Color.red(b)),
                kotlin.math.abs(Color.green(a) - Color.green(b)),
                kotlin.math.abs(Color.blue(a) - Color.blue(b)))
            val inset = maxOf(3, preview.width / 100)
            val top = preview.height / 10
            val bottom = preview.height * 9 / 10
            for (band in 0 until 4) {
                val firstY = top + (bottom - top) * band / 4
                val lastY = top + (bottom - top) * (band + 1) / 4
                var leftColumns = 0
                var rightColumns = 0
                for (x in inset until preview.width - inset) {
                    var flat = 0
                    var mismatched = 0
                    for (y in firstY + 2 until lastY - 2 step 2) {
                        val pixel = expected.getPixel(x, y)
                        if (Color.alpha(pixel) < 250) continue
                        val neighbours = intArrayOf(expected.getPixel(x - 2, y), expected.getPixel(x + 2, y),
                            expected.getPixel(x, y - 2), expected.getPixel(x, y + 2))
                        if (neighbours.any { Color.alpha(it) < 250 || difference(pixel, it) > 4 }) continue
                        var nearest = 255
                        for (dy in -1..1) for (dx in -1..1) {
                            val actual = preview.getPixel(x + dx, y + dy)
                            if (Color.alpha(actual) >= 250) nearest = minOf(nearest, difference(pixel, actual))
                        }
                        flat++
                        if (nearest > 18) mismatched++
                    }
                    if (flat < 12) continue
                    if (x < preview.width * .12f) leftColumns++
                    if (x >= preview.width * .88f) rightColumns++
                    assertTrue("$label background band$band column$x changed: $mismatched/$flat",
                        mismatched * 10 <= flat)
                }
                val minimumColumns = maxOf(4, preview.width / 100)
                assertTrue("$label band$band needs flat left/right background: $leftColumns/$rightColumns",
                    leftColumns >= minimumColumns && rightColumns >= minimumColumns)
            }
        } finally { if (expected !== source) expected.recycle() }
    }

    @Test
    fun selectedStartPageKeepsRealRowsAndScrollThroughTheCardHandoff() {
        val bridge = M0TestSupport.app().getBrowserBridgeBlocking(timeoutMs = 10_000L)
        val fixture = java.util.UUID.randomUUID().toString()
        // Normal committed visits through the real bridge, without network loads
        // or changing the live tab's navigation/view ownership.
        val seed = requireNotNull(bridge.openTab(0u, false).tabs.lastOrNull()?.tabId)
        try {
            var binding = bridge.bindView(seed)
            repeat(24) { index ->
                val url = "https://${if (index % 2 == 0) "amber" else "violet"}.render.test/$fixture/$index"
                binding = bridge.beginNavigation(binding, url, "duckduckgo", "address_bar", url)
                bridge.applyPageEvent(binding, "page_started", url, "", 0, false)
                bridge.applyPageEvent(binding, "page_commit_visible", url, "", 0, false)
                bridge.applyPageEvent(binding, "title_changed", "", "Render fixture $index", 0, false)
                assertEquals(1u, bridge.applyPageEvent(binding, "page_finished", url, "", 0, false).persistedVisitCount)
            }
        } finally { bridge.closeTab(seed) }
        prepareScrollableStartPage()
        val density = rule.activity.resources.displayMetrics.density
        fun bounds(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        fun checkHandoff(label: String, markerTexts: List<String>, toolbar: Boolean) {
            val page = bounds("start_page")
            val regions = markerTexts.map { text ->
                val marker = rule.onNodeWithText(text).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                val region = Rect(18f * density, (marker.top - page.top - 3f * density).coerceAtLeast(0f),
                    page.width - 18f * density,
                    minOf(marker.bottom - page.top + 95f * density, page.height * .82f))
                assertTrue("$label marker needs a visible content band: $text $region", region.height > 40f * density)
                region
            }
            // Window capture includes the sibling wallpaper behind transparent start
            // content, so empty alpha cannot become either pixel comparison's oracle.
            val source = captureWindowFrame(rule.onNodeWithTag("start_page").fetchSemanticsNode().boundsInWindow)
            val sourceSurface = requireNotNull(source.copy(Bitmap.Config.ARGB_8888, false))
            fun saveFace(name: String, bitmap: Bitmap) {
                if (!captureMotion) return
                M0TestSupport.runOnMainSync {
                    check(rule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0)
                    check(host.currentSnapshot().tabs.none { it.mode == 1u })
                }
                File(reports, "motion-71-$label-$name.png").outputStream().use {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            var beforeParked: Bitmap? = null
            fun terminalFrame(index: Int) {
                val progress = overviewChromeFrame().browse.progress
                if (progress <= .995f || progress >= 1f) return
                val visible = pageFlightFrame().visible
                // Page-flight diagnostics use root coordinates; PixelCopy uses window
                // coordinates, including any root offset below the status bar.
                val root = rule.onRoot().fetchSemanticsNode()
                val offset = root.boundsInWindow.topLeft - root.boundsInRoot.topLeft
                beforeParked?.recycle()
                beforeParked = captureWindowFrame(Rect(visible.topLeft + offset, visible.size))
                saveFace("contact-face-$index", requireNotNull(beforeParked))
                frame("71-$label-contact-" + index)
                assertStartRenderBackground(sourceSurface, requireNotNull(beforeParked), "$label source-to-contact$index")
            }
            try {
                saveFace("source-face", sourceSurface)
                if (toolbar) {
                    rule.mainClock.autoAdvance = false
                    try {
                        click("tabs_button")
                        sampleFlight("71-$label", 1..32, ::terminalFrame)
                    } finally { rule.mainClock.autoAdvance = true }
                    rule.waitForIdle()
                } else {
                    val window = rule.onRoot().fetchSemanticsNode().boundsInRoot
                    val center = window.center + Offset(0f, -window.height * .09f)
                    touchPair(center, window.width * .33f, start = true)
                    touchPair(center, window.width * .12f, duration = 180L)
                    sampleRelease("71-$label", frames = 1..32, onFrame = ::terminalFrame)
                }
                val previewBounds = rule.onNodeWithTag("start_render_$tabId", useUnmergedTree = true)
                    .assertIsDisplayed().fetchSemanticsNode().boundsInWindow
                val preview = captureWindowFrame(previewBounds)
                try {
                    saveFace("parked-face", preview)
                    assertStartRenderPixels(source, preview, regions, "$label source-to-card")
                    assertStartRenderBackground(sourceSurface, preview, "$label source-to-card")
                    if (ValueAnimator.areAnimatorsEnabled()) {
                        val contact = requireNotNull(beforeParked) { "$label must sample the final live face" }
                        val contactRegions = regions.map { region -> Rect(
                            region.left * contact.width / source.width, region.top * contact.height / source.height,
                            region.right * contact.width / source.width, region.bottom * contact.height / source.height) }
                        assertStartRenderPixels(contact, preview, contactRegions, "$label contact-to-card")
                        assertStartRenderBackground(contact, preview, "$label contact-to-card")
                    }
                } finally { preview.recycle() }
                frame("71-$label-parked")
                click("tabs_done")
            } finally { source.recycle(); sourceSurface.recycle(); beforeParked?.recycle(); rule.mainClock.autoAdvance = true }
        }
        fun centerMarkers(container: String, texts: List<String>) {
            // Frequent precedes recent in a separate lazy item; locating it first keeps
            // both headings in the viewport before centering their combined span.
            rule.onNodeWithTag(container).performScrollToNode(hasText(texts.first()))
            val markers = texts.map { rule.onNodeWithText(it).assertIsDisplayed().fetchSemanticsNode().boundsInRoot }
            val center = (markers.minOf { it.top } + markers.maxOf { it.bottom }) / 2f
            val delta = center - bounds("start_page").center.y
            rule.onNodeWithTag(container).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, delta) }
            rule.waitForIdle()
            texts.forEach { rule.onNodeWithText(it).assertIsDisplayed() }
            withTaggedSemantics(container) { assertTrue(it[SemanticsProperties.VerticalScrollAxisRange].value() > 0f) }
        }
        centerMarkers("start_content", listOf("经常访问", "最近访问"))
        checkHandoff("home-scrolled", listOf("经常访问", "最近访问"), toolbar = false)
        click("history")
        centerMarkers("content_history", listOf("Render fixture 10"))
        checkHandoff("history-scrolled", listOf("Render fixture 10"), toolbar = true)
        rule.onNodeWithTag("history").assertIsSelected()
        rule.onNodeWithText("Render fixture 10").assertIsDisplayed()
    }

    @Test
    fun pinchAndSpreadDriveTheLiveWebViewAndCancelWithoutNavigation() {
        val url = TestPages.BASE + "p9721.html"
        visit(url)
        val view = M0TestSupport.runOnMainSyncReturn { requireNotNull(host.getViewInstance(tabId)?.webView) }
        M0TestSupport.evalJsBlocking(host, tabId, """
            document.body.style='margin:0;background:#ebf2ef;color:#113337;font-family:sans-serif';
            document.body.innerHTML='<div style="background:#16495a;color:#fff;padding:7vw;font-size:4vw">'+
              'FIELD NOTES &nbsp; / &nbsp; 08<h1 style="font-size:11vw;margin:20vw 0 0">Tide pools</h1></div>'+
              '<div style="height:44vw;background:linear-gradient(23deg,#28686c 32%,#74aca7 32% 51%,#c9d9bb 51%)"></div>';
        """.trimIndent())
        awaitDraw(view)
        val window = rule.onRoot().fetchSemanticsNode().boundsInRoot
        val middle = window.center
        val step = window.width / 100f
        val ids = host.currentSnapshot().tabs.map { it.tabId }
        val sequence = host.currentSnapshot().tabs.single { it.isSelected }.navSeq
        frame("38-pinch-00")
        // Translating a pair at constant span changes the position, not the zoom.
        fun document() = rule.onNodeWithTag("document_viewport", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        val initialDocument = document()
        // An off-center pinch should shrink toward its starting midpoint and
        // stay there even when the amount is sufficient to open the overview.
        val anchor = middle + Offset(8 * step, -8 * step)
        touchPair(anchor, 34 * step, start = true)
        try {
            touchPair(anchor, 11 * step, duration = 150)
            val held = document()
            assertTrue("deep pinch should create a compact floating page: $held",
                held.width < initialDocument.width * .60f)
            assertTrue("page did not shrink toward the touch midpoint: $initialDocument -> $held",
                held.center.x > initialDocument.center.x + 3 * step &&
                    held.center.y < initialDocument.center.y - 3 * step)
            rule.onNodeWithTag("close_tab_" + tabId).assertDoesNotExist()
            touchPair(anchor + Offset(5 * step, -4 * step), 11 * step, duration = 80)
            val moved = document()
            assertEquals(held.width, moved.width, 2f)
            assertTrue("deep pinch should continue to move at constant span: $held -> $moved",
                moved.center.x > held.center.x + 2 * step && moved.center.y < held.center.y - step)
            touchPair(anchor, 34 * step, duration = 180)
            assertEquals(initialDocument, document())
        } finally { releasePair() }
        rule.onNodeWithTag("tab_overview").assertDoesNotExist()
        touchPair(middle, 36 * step, start = true)
        touchPair(middle, 24 * step)
        try {
            val held = document()
            frame("63-drift-00")
            for (i in 1..4) {
                touchPair(middle + Offset(2 * step, -2 * step) * i.toFloat(), 24 * step, duration = 32)
                frame("63-drift-0$i")
            }
            val moved = document()
            assertTrue("missing centroid motion: $held -> $moved",
                moved.center.x > held.center.x + step && moved.center.y < held.center.y - step)
            touchPair(middle, 24 * step)
            val returned = document()
            assertEquals(held.center.x, returned.center.x, 2f)
            assertEquals(held.center.y, returned.center.y, 2f)
            // Centroid tracking must stay live after the page has passed its
            // centered-float phase; it only settles toward the card on release.
            touchPair(middle, 18 * step)
            val lateHeld = document()
            touchPair(middle + Offset(5 * step, -5 * step), 18 * step, duration = 32)
            val lateMoved = document()
            assertTrue("late pinch stopped following its centroid: $lateHeld -> $lateMoved",
                lateMoved.center.x > lateHeld.center.x + 2 * step && lateMoved.center.y < lateHeld.center.y - 2 * step)
            touchPair(middle, 18 * step)
            val lateReturned = document()
            assertEquals(lateHeld.center.x, lateReturned.center.x, 2f)
            assertEquals(lateHeld.center.y, lateReturned.center.y, 2f)
            frame("63-drift-05")
        } finally { releasePair(cancelled = true) }
        rule.onNodeWithTag("tab_overview").assertDoesNotExist()
        touchPair(middle, 36 * step, start = true)
        touchPair(middle, 31 * step, duration = 230)
        releasePair()
        rule.onNodeWithTag("tab_overview").assertDoesNotExist()
        touchPair(middle, 36 * step, start = true)
        touchPair(middle, 19 * step)
        rule.onNodeWithTag("tab_overview").assertExists()
        releasePair(cancelled = true)
        rule.onNodeWithTag("tab_overview").assertDoesNotExist()
        // Back in the same frame as the first drag must not leave the Activity.
        rule.mainClock.autoAdvance = false
        try {
            touchPair(middle, 36 * step, start = true)
            touchPair(middle, 18 * step)
            M0TestSupport.runOnMainSync {
                val back = rule.activity.onBackPressedDispatcher
                assertTrue(back.hasEnabledCallbacks())
                back.onBackPressed()
            }
        } finally { rule.mainClock.autoAdvance = true }
        releasePair()
        rule.onNodeWithTag("tab_overview").assertDoesNotExist()
        awaitPage(url)
        touchPair(middle, 36 * step, start = true)
        touchPair(middle, 15 * step)
        rule.onRoot().performTouchInput {
            down(2, middle + Offset(0f, 8 * step))
            up(2)
        }
        releasePair()
        rule.onNodeWithTag("tab_overview").assertDoesNotExist()
        val animated = ValueAnimator.areAnimatorsEnabled()
        var heldBeforeRelease = Rect.Zero
        var heldVisible = Rect.Zero
        val landingFrames = mutableListOf<Rect>()
        val visibleLandingFrames = mutableListOf<Rect>()
        val landingCsv = if (captureMotion) StringBuilder("stage,index,progress,left,top,width,height,visible_left,visible_top,visible_width,visible_height,tile_left,tile_top,tile_width,tile_height\n") else null
        fun recordLanding(stage: String, index: Int, progress: Float, bounds: Rect, flight: PageFlightFrame) {
            val csv = landingCsv ?: return
            val visible = if (progress < 1f) flight.visible else bounds
            csv.appendLine(listOf(stage, index, progress, bounds.left, bounds.top, bounds.width, bounds.height,
                visible.left, visible.top, visible.width, visible.height,
                flight.tile.left, flight.tile.top, flight.tile.width, flight.tile.height).joinToString(","))
            File(reports, "motion-pinch-landing.csv").writeText(csv.toString())
        }
        fun parkedPreview() = rule.onNodeWithTag("preview_" + tabId, useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        touchPair(middle, 36 * step, start = true)
        try {
            for (i in 1..10) {
                touchPair(middle, (36 - 2 * i) * step, duration = 24)
                if (i == 6) {
                    rule.onNodeWithTag("tab_overview").assertExists()
                    rule.onNodeWithTag("close_tab_" + tabId).assertDoesNotExist()
                    assertTrue(M0TestSupport.runOnMainSyncReturn { view.isShown })
                    val floating = document()
                    assertTrue("pinch midpoint should be a centered floating page: $floating",
                        floating.width < initialDocument.width * .8f)
                    // The page center follows the pinch midpoint as the page scales.
                    // The viewport and screen centers differ by the system inset, so
                    // comparing against the old viewport center rejects correct motion.
                    val scale = floating.width / initialDocument.width
                    val anchoredCenter = middle + (initialDocument.center - middle) * scale
                    assertEquals("pinch x anchor: $initialDocument -> $floating", anchoredCenter.x, floating.center.x, 2f)
                    assertEquals("pinch y anchor: $initialDocument -> $floating", anchoredCenter.y, floating.center.y, 2f)
                }
                frame("38-pinch-" + i.toString().padStart(2, '0'))
            }
        } finally {
            heldBeforeRelease = document()
            val heldFlight = pageFlightFrame()
            heldVisible = heldFlight.visible
            assertFalse("portrait card must remain a geometric destination", heldFlight.tile.isEmpty || heldVisible.isEmpty)
            if (captureMotion) recordLanding("held", 0, overviewChromeFrame().browse.progress, heldBeforeRelease, heldFlight)
            sampleRelease("61-pinch-land", frames = 1..28, onRelease = {
                val released = if (animated) document() else null
                val releasedFlight = pageFlightFrame()
                if (captureMotion) {
                    val progress = overviewChromeFrame().browse.progress
                    recordLanding("zero-time-release", 0, progress,
                        if (progress < 1f) released ?: document() else parkedPreview(), releasedFlight)
                }
                if (animated) {
                    val bounds = requireNotNull(released)
                    assertEquals("release must keep the held width", heldBeforeRelease.width, bounds.width, 2f)
                    assertEquals("release must keep the held height", heldBeforeRelease.height, bounds.height, 2f)
                    assertEquals("release must keep the held x", heldBeforeRelease.center.x, bounds.center.x, 2f)
                    assertEquals("release must keep the held y", heldBeforeRelease.center.y, bounds.center.y, 2f)
                    assertEquals("release must keep the visible top", heldVisible.top, releasedFlight.visible.top, 2f)
                    assertEquals("release must keep the visible bottom", heldVisible.bottom, releasedFlight.visible.bottom, 2f)
                    assertEquals("release must keep the visible left", heldVisible.left, releasedFlight.visible.left, 2f)
                    assertEquals("release must keep the visible right", heldVisible.right, releasedFlight.visible.right, 2f)
                }
            }, onFrame = { index ->
                if (animated || captureMotion) {
                    val progress = overviewChromeFrame().browse.progress
                    val flying = if (progress < 1f) document() else null
                    val flight = pageFlightFrame()
                    if (animated && flying != null) {
                        assertFalse("portrait destination disappeared during release at $progress", flight.visible.isEmpty)
                        landingFrames += flying
                        visibleLandingFrames += flight.visible
                    }
                    // At rest the live document is hidden and its transform is reset.
                    // Record the visible card after that handoff, not the hidden viewport.
                    if (captureMotion) recordLanding("release-frame", index, progress, flying ?: parkedPreview(), flight)
                }
            })
        }
        rule.onNodeWithTag("tab_overview").assertIsDisplayed()
        val tile = rule.onNodeWithTag("preview_" + tabId, useUnmergedTree = true).assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        val finalFlight = pageFlightFrame()
        recordLanding("final-card", 29, 1f, tile, finalFlight)
        assertEquals("portrait preview must preserve the document height at its final width",
            finalFlight.tile.width * initialDocument.height / initialDocument.width, finalFlight.tile.height, 1f)
        assertTrue("held preview must be smaller than its final card: $heldBeforeRelease -> $tile",
            heldBeforeRelease.width / tile.width in 0.80f..0.90f)
        if (animated) {
            assertTrue("released preview must visibly grow into its card: $heldBeforeRelease -> $landingFrames",
                landingFrames.any { it.width > heldBeforeRelease.width * 1.08f })
            assertTrue("release must expose intermediate landing frames", landingFrames.size >= 3)
            val landed = landingFrames.last()
            assertEquals("live page must reach the card width before handoff", tile.width, landed.width, 2f)
            assertEquals("live page must reach the card x before handoff", tile.center.x, landed.center.x, 2f)
            assertEquals("live page must reach the card top before handoff", tile.top, landed.top, 2f)
            val visible = visibleLandingFrames.last()
            assertEquals("visible page must reach the card left before handoff", tile.left, visible.left, 2f)
            assertEquals("visible page must reach the card right before handoff", tile.right, visible.right, 2f)
            assertEquals("visible page must reach the card top before handoff", tile.top, visible.top, 2f)
            assertEquals("visible page must reach the card bottom before handoff", tile.bottom, visible.bottom, 2f)
            assertEquals("visible page must reach the card height before handoff", tile.height, visible.height, 2f)
            assertEquals("visible page must reach the card center y before handoff", tile.center.y, visible.center.y, 2f)
        }
        frame("38-pinch-11")
        val point = tile.center
        val unit = tile.width * .01f
        touchPair(point, 16 * unit, start = true)
        touchPair(point, 42 * unit)
        touchPair(point, 18 * unit, duration = 145)
        releasePair()
        rule.onNodeWithTag("tab_overview").assertIsDisplayed()
        touchPair(point, 16 * unit, start = true)
        try {
            for (i in 1..10) {
                touchPair(point, (16 + 2 * i) * unit, duration = 24)
                if (i == 6) assertTrue(M0TestSupport.runOnMainSyncReturn { view.isShown })
                frame("39-spread-" + i.toString().padStart(2, '0'))
            }
        } finally { sampleRelease("62-spread-land") }
        awaitPage(url)
        rule.onNodeWithTag("tab_overview").assertDoesNotExist()
        frame("39-spread-11")
        assertEquals(sequence, host.currentSnapshot().tabs.single { it.isSelected }.navSeq)
        assertEquals(ids, host.currentSnapshot().tabs.map { it.tabId })
        assertTrue(M0TestSupport.runOnMainSyncReturn { host.getViewInstance(tabId)?.webView === view })
    }

    @Test
    fun twoShortPinchesCanCatchTheReturningPageAndCard() {
        val url = TestPages.BASE + "p9727.html"
        visit(url)
        val view = M0TestSupport.runOnMainSyncReturn { requireNotNull(host.getViewInstance(tabId)?.webView) }
        val sequence = host.currentSnapshot().tabs.single { it.isSelected }.navSeq
        M0TestSupport.evalJsBlocking(host, tabId, """
            document.body.style='margin:0;background:#e8fbfa';
            document.body.innerHTML='<div style="padding:8vw;background:#16495a;color:white;font:8vw sans-serif">Estuary</div>';
        """.trimIndent())
        awaitDraw(view)
        val animated = ValueAnimator.areAnimatorsEnabled()
        fun twice(point: Offset, from: Float, to: Float, label: String) {
            // Hold the first position long enough to rule out a velocity commit. Each
            // movement alone is shorter than the distance needed to switch views.
            rule.mainClock.autoAdvance = false
            try {
                repeat(2) { i ->
                    touchPair(point, from, start = true)
                    touchPair(point, to, duration = 12L)
                    touchPair(point, to, duration = 128L)
                    rule.mainClock.advanceTimeByFrame()
                    if (animated) frame("52-$label-$i")
                    releasePair()
                    if (i == 0) {
                        if (animated) {
                            rule.mainClock.advanceTimeBy(48)
                            rule.onNodeWithTag("tab_overview").assertExists()
                            assertTrue(M0TestSupport.runOnMainSyncReturn { view.isShown })
                            frame("52-$label-rebound")
                        } else {
                            // With system animations disabled each short gesture stands alone.
                            rule.mainClock.advanceTimeBy(600)
                        }
                    }
                }
            } finally { rule.mainClock.autoAdvance = true }
            rule.waitForIdle()
        }
        val screen = rule.onRoot().fetchSemanticsNode().boundsInRoot
        twice(screen.center, screen.width * .36f, screen.width * .27f, "pinch")
        if (!animated) {
            rule.onNodeWithTag("tab_overview").assertDoesNotExist()
            click("tabs_button")
        }
        val tile = rule.onNodeWithTag("preview_$tabId", useUnmergedTree = true).assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        twice(tile.center, tile.width * .16f, tile.width * .27f, "spread")
        if (!animated) click("tabs_done")
        rule.onNodeWithTag("tab_overview").assertDoesNotExist()
        awaitPage(url)
        assertEquals(sequence, host.currentSnapshot().tabs.single { it.isSelected }.navSeq)
        assertTrue(M0TestSupport.runOnMainSyncReturn { host.getViewInstance(tabId)?.webView === view })
    }

    @Test
    fun spreadSelectsOnlyTheTouchedCardAfterRelease() {
        val url = TestPages.BASE + "p9722.html"
        visit(url)
        val view = M0TestSupport.runOnMainSyncReturn { requireNotNull(host.getViewInstance(tabId)?.webView) }
        M0TestSupport.evalJsBlocking(host, tabId, """
            document.body.style='margin:0;background:#86543a';
            document.body.innerHTML='<div style="background:#16495a;color:#fff;padding:6vw;font:8vw sans-serif;height:38vw">'+
              'Harbour &nbsp; / &nbsp; 09</div><div style="height:33vw;background:#d0945a"></div>';
        """.trimIndent())
        awaitDraw(view)
        click("tabs_button")
        click("overview_add")
        val other = requireNotNull(host.currentSnapshot().selectedTabId)
        visit(TestPages.BASE + "p9730.html", other)
        val otherView = M0TestSupport.runOnMainSyncReturn { requireNotNull(host.getViewInstance(other)?.webView) }
        M0TestSupport.evalJsBlocking(host, other, "document.body.style.background='#ac315e';")
        awaitDraw(otherView)
        val targetSeq = host.currentSnapshot().tabs.single { it.tabId == tabId }.navSeq
        val otherSeq = host.currentSnapshot().tabs.single { it.tabId == other }.navSeq
        val ids = host.currentSnapshot().tabs.map { it.tabId }
        val window = rule.onRoot().fetchSemanticsNode().boundsInRoot
        touchPair(window.center, window.width * .35f, start = true)
        touchPair(window.center, window.width * .12f, duration = 160)
        releasePair()
        rule.onNodeWithTag("tab_overview").assertIsDisplayed()
        val target = rule.onNodeWithTag("tab_card_" + tabId).assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        val point = target.center + Offset(0f, target.height * .10f)
        val radius = target.width * .15f
        fun assertRestored() {
            val restored = rule.onNodeWithTag("tab_card_" + tabId).assertIsDisplayed()
                .fetchSemanticsNode().boundsInRoot
            assertEquals(target.left, restored.left, 1f)
            assertEquals(target.top, restored.top, 1f)
            assertEquals(target.right, restored.right, 1f)
            assertEquals(target.bottom, restored.bottom, 1f)
            assertEquals(other, host.currentSnapshot().selectedTabId)
            assertEquals(otherSeq, host.currentSnapshot().tabs.single { it.tabId == other }.navSeq)
            assertTrue(M0TestSupport.runOnMainSyncReturn { host.getViewInstance(other)?.webView === otherView })
        }
        if (ValueAnimator.areAnimatorsEnabled()) {
            val adjacent = rule.onNodeWithTag("tab_card_$other").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val otherPoint = adjacent.center + Offset(0f, adjacent.height * .10f)
            rule.mainClock.autoAdvance = false
            try {
                touchPair(point, radius, start = true)
                touchPair(point, radius * 1.6f, duration = 140L)
                releasePair()
                rule.mainClock.advanceTimeBy(48)
                // A large spread on another card must not steal this card's rebound.
                touchPair(otherPoint, radius, start = true)
                touchPair(otherPoint, radius * 2.6f, duration = 16L)
                releasePair()
            } finally { rule.mainClock.autoAdvance = true }
            rule.onNodeWithTag("tab_card_$tabId").assertIsDisplayed()
            assertEquals(other, host.currentSnapshot().selectedTabId)
        }
        frame("40-other-00")
        val chrome = overviewChromeCsv()
        fun previewChrome(label: String, elapsed: Long): OverviewChromeFrame {
            val sample = overviewChromeFrame()
            appendOverviewChromeCsv(chrome, label, elapsed, sample)
            File(reports, "motion-overview-other-card.csv").writeText(chrome.toString())
            assertOverviewChromeFrame(sample, label)
            assertTrue("$label must sample an active spread", sample.browse.progress > .001f && sample.browse.progress < .999f)
            assertEquals("$label hides the outgoing address and its icons", 0f, sample.browse.contentAlpha, .001f)
            assertEquals(other, host.currentSnapshot().selectedTabId)
            assertEquals(targetSeq, host.currentSnapshot().tabs.single { it.tabId == tabId }.navSeq)
            assertEquals(otherSeq, host.currentSnapshot().tabs.single { it.tabId == other }.navSeq)
            M0TestSupport.runOnMainSync {
                assertFalse("selected document must stay hidden behind another preview", otherView.isShown)
                assertFalse("destination WebView must stay hidden while previewing", view.isShown)
            }
            return sample
        }
        touchPair(point, radius, start = true)
        touchPair(point, radius * 1.24f)
        rule.onNodeWithTag("expanding_" + tabId, useUnmergedTree = true).assertIsDisplayed()
        frame("40-other-01")
        touchPair(point, radius * 2.6f)
        val held = previewChrome("held", 120L)
        assertTrue("test needs significant outgoing glass opacity", held.browse.surfaceAlpha > .70f)
        frame("40-other-02") { bitmap ->
            // PixelCopy and the capsule both use window coordinates. Both rows
            // lie over the uniform brown preview, away from borders and shadows.
            val bar = held.address
            val x = bar.center.x.toInt()
            val glassY = (bar.top + bar.height * .22f).toInt()
            val pageY = (bar.top - bar.height * .18f).toInt()
            assertTrue("glass samples must remain inside the capture",
                x - 5 >= 0 && x + 5 < bitmap.width && glassY in 0 until bitmap.height && pageY in 0 until bitmap.height)
            fun rgb(y: Int): List<Double> {
                val pixels = (-5..5).map { delta -> bitmap.getPixel(x + delta, y) }
                return listOf(16, 8, 0).map { shift ->
                    val values = pixels.map { (it ushr shift) and 0xff }
                    assertTrue("sample row $y must have a uniform background",
                        values.maxOrNull()!! - values.minOrNull()!! <= 3)
                    values.average()
                }
            }
            val glass = rgb(glassY)
            val background = rgb(pageY)
            assertTrue("reference row must sample the brown preview: $background",
                background.zip(listOf(134, 84, 58)).all { (actual, expected) -> kotlin.math.abs(actual - expected) <= 8 })
            val contrast = glass.zip(background).maxOf { (first, second) -> kotlin.math.abs(first - second) }
            assertTrue("glass must be visibly drawn over the preview: glass=$glass page=$background",
                contrast >= 10)
        }
        releasePair(cancelled = true)
        assertRestored()
        touchPair(point, radius, start = true)
        touchPair(point, radius * 2.6f)
        rule.onNodeWithTag("expanding_" + tabId, useUnmergedTree = true).assertIsDisplayed()
        previewChrome("before-back", 60L)
        M0TestSupport.runOnMainSync { rule.activity.onBackPressedDispatcher.onBackPressed() }
        releasePair()
        assertRestored()
        touchPair(point, radius, start = true)
        touchPair(point, radius * 2.3f)
        touchPair(point, radius * 1.05f)
        touchPair(point, radius * 2.6f)
        previewChrome("before-commit", 180L)
        releasePair()
        awaitPage(url)
        frame("40-other-03")
        assertEquals(ids, host.currentSnapshot().tabs.map { it.tabId })
        assertEquals(targetSeq, host.currentSnapshot().tabs.single { it.tabId == tabId }.navSeq)
        assertTrue(M0TestSupport.runOnMainSyncReturn { host.getViewInstance(tabId)?.webView === view })
    }

    @Suppress("DEPRECATION")
    @Test
    fun zoomedPageKeepsItsOwnTwoFingerGesture() {
        visit(TestPages.BASE + "p9723.html")
        // Page commit can precede Chromium's first rendered viewport and IME dismissal.
        // Measure the baseline only after the document can actually accept a zoom.
        rule.awaitAddressControl("tabs_button")
        val view = M0TestSupport.runOnMainSyncReturn { requireNotNull(host.getViewInstance(tabId)?.webView) }
        awaitDraw(view)
        rule.waitUntil(5_000L) { M0TestSupport.runOnMainSyncReturn {
            view.isShown && view.isLaidOut && view.canZoomIn() && !view.canZoomOut()
        } }
        val initialScale = M0TestSupport.runOnMainSyncReturn { view.scale }
        M0TestSupport.runOnMainSync { view.zoomBy(1.6f) }
        rule.waitUntil(5_000L) { M0TestSupport.runOnMainSyncReturn { view.canZoomOut() && view.scale > initialScale * 1.4f } }
        val window = rule.onRoot().fetchSemanticsNode().boundsInRoot
        touchPair(window.center, window.width * .35f, start = true)
        for (step in 1..10) touchPair(window.center, window.width * (.35f - .026f * step), duration = 24L)
        releasePair()
        rule.waitUntil(5_000L) { M0TestSupport.runOnMainSyncReturn { view.scale < initialScale * 1.2f } }
        rule.onNodeWithTag("tab_overview").assertDoesNotExist()
        // When already at minimum zoom, outward movement still belongs to Chromium.
        rule.waitUntil(5_000L) { M0TestSupport.runOnMainSyncReturn { !view.canZoomOut() } }
        touchPair(window.center, window.width * .11f, start = true)
        for (step in 1..10) touchPair(window.center, window.width * (.11f + .025f * step), duration = 24L)
        releasePair()
        rule.waitUntil(5_000L) { M0TestSupport.runOnMainSyncReturn { view.canZoomOut() && view.scale > initialScale * 1.2f } }
        rule.onNodeWithTag("tab_overview").assertDoesNotExist()
        assertTrue(M0TestSupport.runOnMainSyncReturn { view.isShown })
    }

    private fun awaitDraw(view: WebView) = M0TestSupport.awaitDraw(view)

    @Test
    fun overviewMovesTheLivePageAndReturnsToTheSameWebView() {
        val url = TestPages.BASE + "p9710.html"
        frame("00-start")
        visit(url)
        val view = M0TestSupport.runOnMainSyncReturn { requireNotNull(host.getViewInstance(tabId)?.webView) }
        // Distinct bands give the frame samples visible edges without loading any remote assets.
        M0TestSupport.evalJsBlocking(host, tabId, """
            document.body.style='margin:0;background:#f8f5eb;color:#123947;font-family:sans-serif';
            document.body.innerHTML='<div style="background:#16495a;color:#fff;padding:7vw;font-size:4vw">'+
              'FIELD NOTES &nbsp; / &nbsp; 07<h1 style="font-size:11vw;margin:20vw 0 0">Coastline</h1></div>'+
              '<div style="height:38vw;background:linear-gradient(150deg,#bedfd1 36%,#65afa4 36% 63%,#297482 63%)"></div>'+
              '<div style="padding:7vw;font-size:5vw">A morning by the sea</div>';
        """.trimIndent())
        awaitDraw(view)
        frame("01-page")
        rule.awaitAddressControl("tabs_button")
        val ids = host.currentSnapshot().tabs.map { it.tabId }
        val sequence = host.currentSnapshot().tabs.single { it.tabId == tabId }.navSeq
        val animated = ValueAnimator.areAnimatorsEnabled()
        val chrome = overviewChromeCsv()
        fun sample(direction: String, elapsed: Long): OverviewChromeFrame {
            val result = overviewChromeFrame()
            appendOverviewChromeCsv(chrome, direction, elapsed, result)
            File(reports, "motion-overview-chrome.csv").writeText(chrome.toString())
            assertOverviewChromeFrame(result, "$direction at $elapsed ms")
            return result
        }
        fun flight(tag: String, direction: String, target: Float) {
            if (!animated) return click(tag)
            rule.mainClock.autoAdvance = false
            try {
                val started = rule.mainClock.currentTime
                sample(direction, 0L)
                withTaggedSemantics(tag) { config ->
                    assertTrue("$direction action accepted", config[SemanticsActions.OnClick].action?.invoke() == true)
                }
                var intermediate = 0
                var last = if (target == 1f) 0f else 1f
                var settled = false
                for (index in 1..64) {
                    rule.mainClock.advanceTimeByFrame()
                    val elapsed = rule.mainClock.currentTime - started
                    val current = sample(direction, elapsed).browse.progress
                    assertTrue("$direction reverses at $elapsed ms: $last -> $current",
                        if (target == 1f) current >= last - .001f else current <= last + .001f)
                    if (current > 0f && current < 1f) {
                        intermediate++
                        assertTrue("$direction hid the live WebView before landing",
                            M0TestSupport.runOnMainSyncReturn { view.isShown })
                    }
                    last = current
                    frame("$direction-" + elapsed.toString().padStart(3, '0'))
                    if (current == target) { settled = true; break }
                }
                assertTrue("$direction needs several measured intermediate frames", intermediate >= 3)
                assertTrue("$direction did not reach $target within 64 frames", settled)
            } finally {
                rule.mainClock.autoAdvance = true
            }
        }
        flight("tabs_button", "02-enter", 1f)
        rule.waitForIdle()
        assertFalse(M0TestSupport.runOnMainSyncReturn { view.isShown })
        rule.onNodeWithTag("preview_$tabId", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("address_bar").assertDoesNotExist()
        val parked = sample("grid-rest", 0L)
        assertEquals(1f, parked.browse.progress, .0001f)
        assertTrue(parked.browseHits.isEmpty())
        assertTrue(parked.gridHits.containsAll(listOf("tabs_done", "overview_add")))
        frame("04-grid")
        flight("tab_card_$tabId", "05-return", 0f)
        awaitPage(url)
        val returned = sample("page-rest", 0L)
        assertEquals(0f, returned.browse.progress, .0001f)
        assertTrue(returned.gridHits.isEmpty())
        assertTrue(returned.browseHits.containsAll(listOf("address_bar", "tabs_button")))
        File(reports, "motion-overview-chrome.csv").writeText(chrome.toString())
        rule.onNodeWithTag("tab_overview").assertDoesNotExist()
        assertEquals(ids, host.currentSnapshot().tabs.map { it.tabId })
        assertEquals(sequence, host.currentSnapshot().tabs.single { it.tabId == tabId }.navSeq)
        assertTrue(M0TestSupport.runOnMainSyncReturn { host.getViewInstance(tabId)?.webView === view })
        frame("06-return")
        val pageHeight = M0TestSupport.runOnMainSyncReturn { view.height }
        M0TestSupport.evalJsBlocking(host, tabId, "document.body.style.height='6000px'")
        awaitDraw(view)
        click("address_bar")
        rule.awaitAddressControl("address_go")
        frame("07-edit")
        click("cancel_edit")
        rule.awaitAddressControl("tabs_button")
        assertEquals(pageHeight, M0TestSupport.runOnMainSyncReturn { view.height })
        M0TestSupport.evalJsBlocking(host, tabId, "window.scrollTo(0, 300)")
        M0TestSupport.waitUntil("compact controls after cancelling address input", 10_000L) {
            rule.waitForIdle()
            val compact = rule.onAllNodesWithTag("tabs_button").fetchSemanticsNodes().isEmpty()
            rule.runOnIdle {
                assertTrue("compact=$compact y=${view.scrollY} height=${view.height} focus=${view.hasFocus()}",
                    compact && view.scrollY > 0 && view.height == pageHeight)
                true
            }
        }
        val touch = rule.onNodeWithTag("address_bar").fetchSemanticsNode().boundsInRoot
        val capsule = rule.onNodeWithTag("address_capsule", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val density = rule.activity.resources.displayMetrics.density
        assertTrue("compact control must retain a 48dp target: $touch", touch.height >= 48f * density - 1f)
        assertTrue("compact pill should be smaller than touch area: $capsule", capsule.height < touch.height)
        frame("08-compact")
        click("address_bar")
        rule.onNodeWithTag("tabs_button").assertIsDisplayed()
        rule.onNodeWithTag("address_go").assertDoesNotExist()
    }

    @Test
    fun partiallyVisibleCardUnfoldsWithoutCoveringTheHeader() {
        val url = TestPages.BASE + "p9714.html"
        M0TestSupport.runOnMainSync {
            repeat(8) { host.openTab(0, selectNew = false) }
            host.submitAddressInput(tabId, url, "duckduckgo")
        }
        awaitPage(url)
        val view = M0TestSupport.runOnMainSyncReturn { requireNotNull(host.getViewInstance(tabId)?.webView) }
        M0TestSupport.evalJsBlocking(host, tabId, "document.body.style.background='#087862'")
        awaitDraw(view)
        click("tabs_button")
        // A lazy grid can recycle semantics nodes as it scrolls. Re-query until the card is
        // placed, then read its coordinates on the layout owner thread.
        fun bounds(tag: String): androidx.compose.ui.geometry.Rect {
            var result: androidx.compose.ui.geometry.Rect? = null
            rule.waitUntil(5_000L) {
                val nodes = rule.onAllNodes(SemanticsMatcher("all semantics nodes") { true })
                    .fetchSemanticsNodes()
                result = rule.runOnIdle {
                    nodes.singleOrNull { it.config.getOrElse(SemanticsProperties.TestTag) { "" } == tag }
                        ?.boundsInRoot?.takeUnless { it.isEmpty }
                }
                result != null
            }
            return requireNotNull(result)
        }
        val top = bounds("tab_grid").top
        val full = bounds("tab_card_$tabId")
        withTaggedSemantics("tab_grid") { config ->
            assertTrue("tab grid must accept the scroll",
                config[SemanticsActions.ScrollBy].action?.invoke(0f, full.center.y - top) == true)
        }
        rule.waitForIdle()
        val slice = bounds("tab_card_$tabId")
        assertTrue("expected half a card: $full -> $slice", slice.height / full.height in 0.4f..0.6f)
        frame("10-partial-grid")
        rule.mainClock.autoAdvance = false
        try {
            withTaggedSemantics("tab_card_$tabId") { config ->
                assertTrue("partially visible card must accept the click",
                    config[SemanticsActions.OnClick].action?.invoke() == true)
            }
            rule.mainClock.advanceTimeBy(64)
            if (ValueAnimator.areAnimatorsEnabled()) {
                val flight = pageFlightFrame()
                assertTrue("flight must use the full scrolled tile as its destination", flight.tile.top < top)
                assertFalse("scrolled tile must retain its visible geometric flight", flight.visible.isEmpty)
                assertTrue("visible page clip must stay below the header sample",
                    flight.visible.top > top - full.height * .12f)
            }
            if (ValueAnimator.areAnimatorsEnabled()) frame("11-partial-open") { bitmap ->
                val x = slice.center.x.toInt()
                fun pageAt(y: Float): Boolean {
                    val rgb = bitmap.getPixel(x, y.toInt())
                    return Color.red(rgb) in 5..11 && Color.green(rgb) in 117..123 && Color.blue(rgb) in 95..101
                }
                assertTrue("page missing within the card", pageAt(slice.center.y))
                assertFalse("page over the header", pageAt(top - full.height * .12f))
            }
        } finally { rule.mainClock.autoAdvance = true }
        awaitPage(url)
        assertTrue(M0TestSupport.runOnMainSyncReturn { host.getViewInstance(tabId)?.webView === view })
    }

    @Test
    fun landscapeShowsTheSelectedCardWhileThePageDissolves() {
        fun rotate(request: Int, orientation: Int) {
            rule.activityRule.scenario.onActivity { it.requestedOrientation = request }
            M0TestSupport.waitUntil("rotated host and bounds", 20_000L) {
                M0TestSupport.runOnMainSyncReturn {
                    val activity = rule.activity
                    val decor = activity.window.decorView
                    activity.resources.configuration.orientation == orientation &&
                        decor.height > 0 && (decor.width > decor.height) == (orientation == Configuration.ORIENTATION_LANDSCAPE) &&
                        activity.isRealBridgeReadyForTest() && host.currentSnapshot().selectedTabId == tabId
                }
            }
            rule.waitForIdle()
        }
        val url = TestPages.BASE + "p9715.html"
        try {
            rotate(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
            M0TestSupport.runOnMainSync { host.submitAddressInput(tabId, url, "duckduckgo") }
            awaitPage(url)
            val view = M0TestSupport.runOnMainSyncReturn { requireNotNull(host.getViewInstance(tabId)?.webView) }
            M0TestSupport.evalJsBlocking(host, tabId, """
                document.body.style='margin:0;background:#087862;color:white;font:5vw sans-serif';
                document.body.innerHTML='<div style="padding:3vw">Coastline</div>';
            """.trimIndent())
            awaitDraw(view)
            frame("18-wide-web")
            val trigger = rule.onNodeWithTag("page_menu").fetchSemanticsNode().boundsInRoot
            click("page_menu")
            val menu = rule.onNodeWithTag("page_popover").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("wide menu=$menu trigger=$trigger", menu.bottom < trigger.top && trigger.center.x in menu.left..menu.right)
            val actions = rule.onNodeWithTag("page_menu_scroll", useUnmergedTree = true)
            fun atEdge(end: Boolean) {
                withTaggedSemantics("page_menu_scroll", useUnmergedTree = true) { config ->
                    val range = config[SemanticsProperties.VerticalScrollAxisRange]
                    assertEquals(if (end) range.maxValue() else 0f, range.value(), 1f)
                }
            }
            atEdge(false)
            rule.onNodeWithTag("menu_library").assertIsDisplayed()
            assertMenuSiteName()
            frame("59-wide-top")
            actions.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 4f * menu.height) }
            atEdge(true)
            rule.onNodeWithTag("new_private_button").assertIsDisplayed()
            frame("59-wide-menu")
            actions.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -4f * menu.height) }
            atEdge(false)
            rule.onNodeWithTag("menu_library").assertIsDisplayed()
            assertMenuSiteName()
            assertEquals(menu, rule.onNodeWithTag("page_popover").fetchSemanticsNode().boundsInRoot)
            rule.onNodeWithTag("page_popover").performSemanticsAction(SemanticsActions.Dismiss)
            rule.waitForIdle()
            assertEquals(trigger, rule.onNodeWithTag("page_menu").fetchSemanticsNode().boundsInRoot)
            val pageRatio = M0TestSupport.runOnMainSyncReturn { view.width.toFloat() / view.height }
            rule.mainClock.autoAdvance = false
            try {
                rule.onNodeWithTag("tabs_button").performSemanticsAction(SemanticsActions.OnClick)
                rule.mainClock.advanceTimeBy(208)
                if (ValueAnimator.areAnimatorsEnabled()) {
                    val preview = rule.onNodeWithTag("preview_$tabId", useUnmergedTree = true)
                        .fetchSemanticsNode().boundsInRoot
                    assertTrue("test needs a wider page than its preview", pageRatio > preview.width / preview.height)
                    frame("19-wide-enter") { bitmap ->
                        val green = (1..5).count { i ->
                            val x = preview.left + preview.width * i / 6f
                            val y = preview.top + preview.height * .73f
                            val rgb = bitmap.getPixel(x.toInt(), y.toInt())
                            Color.green(rgb) - Color.red(rgb) > 50 && Color.blue(rgb) - Color.red(rgb) > 40
                        }
                        assertTrue("selected preview is missing during dissolve", green >= 3)
                    }
                }
            } finally { rule.mainClock.autoAdvance = true }
            rule.waitForIdle()
            rule.onNodeWithTag("tab_card_$tabId").assertIsDisplayed()
            frame("20-wide-grid")
            click("tab_card_$tabId")
            awaitPage(url)
        } finally {
            rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
        }
        awaitPage(url)
    }

    @Test
    fun openingOverviewInterruptsNewTabAndSwitchingGroupsBlocksHiddenCards() {
        rule.mainClock.autoAdvance = false
        try {
            rule.onNodeWithTag("tabs_button").performSemanticsAction(SemanticsActions.OnLongClick)
            rule.mainClock.advanceTimeBy(64)
            assertNotEquals(tabId, host.currentSnapshot().selectedTabId)
            rule.onNodeWithTag("tabs_button").performSemanticsAction(SemanticsActions.OnClick)
            rule.mainClock.advanceTimeBy(112)
            if (ValueAnimator.areAnimatorsEnabled()) frame("12-new-overview")
        } finally { rule.mainClock.autoAdvance = true }
        rule.waitForIdle()
        val current = requireNotNull(host.currentSnapshot().selectedTabId)
        rule.onNodeWithTag("start_preview_$current", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("customize_start").assertDoesNotExist()
        val centerBeforeSwitch = rule.onNodeWithTag("tab_card_$current").assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot.center
        rule.onNodeWithText("无痕").performClick()
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        try {
            rule.onNodeWithText("普通 (", substring = true).performSemanticsAction(SemanticsActions.OnClick)
            rule.mainClock.advanceTimeBy(64)
            if (ValueAnimator.areAnimatorsEnabled()) {
                rule.onNodeWithTag("tab_card_$current").assertDoesNotExist()
                rule.onRoot().performTouchInput { tap(centerBeforeSwitch) }
            }
        } finally { rule.mainClock.autoAdvance = true }
        rule.waitForIdle()
        rule.onNodeWithTag("tab_overview").assertIsDisplayed()
        click("tab_card_$current")
        assertEquals(current, host.currentSnapshot().selectedTabId)
        rule.onNodeWithTag("start_page").assertIsDisplayed()
    }

    @Test
    fun shortDragReboundsAndCloseButtonRemovesOnlyItsOwnCard() {
        click("tabs_button")
        click("overview_add")
        val other = requireNotNull(host.currentSnapshot().selectedTabId)
        click("tabs_button")
        val before = host.currentSnapshot().tabs.map { it.tabId }
        val card = rule.onNodeWithTag("tab_card_$other")
        rule.mainClock.autoAdvance = false
        try {
            card.performTouchInput {
                swipe(center, center - Offset(width * .24f, 0f), durationMillis = 420L)
            }
            if (ValueAnimator.areAnimatorsEnabled()) {
                rule.mainClock.advanceTimeByFrame()
                frame("13-swipe-release")
                rule.mainClock.advanceTimeBy(80)
                frame("14-swipe-rebound")
            }
        } finally { rule.mainClock.autoAdvance = true }
        rule.waitForIdle()
        card.assertIsDisplayed()
        assertEquals(before, host.currentSnapshot().tabs.map { it.tabId })
        frame("15-swipe-rest")
        rule.mainClock.autoAdvance = false
        try {
            rule.onNodeWithTag("close_tab_$other").performSemanticsAction(SemanticsActions.OnClick)
            rule.mainClock.advanceTimeBy(64)
            if (ValueAnimator.areAnimatorsEnabled()) frame("16-card-close")
        } finally { rule.mainClock.autoAdvance = true }
        rule.waitForIdle()
        assertEquals(before - other, host.currentSnapshot().tabs.map { it.tabId })
        frame("17-card-gone")
        click("tabs_done")
        assertEquals(tabId, host.currentSnapshot().selectedTabId)
    }

    @Test
    fun closingDuringRotationAndReversingOverviewPreserveTheSurvivor() {
        val url = TestPages.BASE + "p9712.html"
        visit(url)
        click("tabs_button")
        click("overview_add")
        val other = requireNotNull(host.currentSnapshot().selectedTabId)
        click("tabs_button")
        val survivors = host.currentSnapshot().tabs.map { it.tabId } - other
        rule.mainClock.autoAdvance = false
        try {
            rule.onNodeWithTag("close_tab_$other").performSemanticsAction(SemanticsActions.OnClick)
            rule.mainClock.advanceTimeBy(48)
            if (ValueAnimator.areAnimatorsEnabled()) assertTrue(host.currentSnapshot().tabs.any { it.tabId == other })
            rule.activityRule.scenario.recreate()
        } finally { rule.mainClock.autoAdvance = true }
        M0TestSupport.waitUntil("new host attached after closing a card") {
            rule.activity.isRealBridgeReadyForTest() && host.currentSnapshot().selectedTabId == tabId
        }
        assertEquals(survivors, host.currentSnapshot().tabs.map { it.tabId })
        click("tabs_done")
        awaitPage(url)
        val view = M0TestSupport.runOnMainSyncReturn { requireNotNull(host.getViewInstance(tabId)?.webView) }
        val sequence = host.currentSnapshot().tabs.single { it.tabId == tabId }.navSeq
        val animated = ValueAnimator.areAnimatorsEnabled()
        val reversal = overviewChromeCsv()
        fun sample(label: String, elapsed: Long): OverviewChromeFrame {
            val result = overviewChromeFrame()
            appendOverviewChromeCsv(reversal, label, elapsed, result)
            assertOverviewChromeFrame(result, "$label at $elapsed ms")
            return result
        }
        try {
            if (animated) {
                rule.mainClock.autoAdvance = false
                try {
                    withTaggedSemantics("tabs_button") { config ->
                        assertTrue(config[SemanticsActions.OnClick].action?.invoke() == true)
                    }
                    val started = rule.mainClock.currentTime
                    var previous = sample("reverse-enter", 0L)
                    for (index in 1..6) {
                        rule.mainClock.advanceTimeByFrame()
                        previous = sample("reverse-enter", rule.mainClock.currentTime - started)
                    }
                    val beforeBack = previous
                    assertTrue("Back must interrupt an active flight",
                        beforeBack.browse.progress > .05f && beforeBack.browse.progress < .95f)
                    M0TestSupport.runOnMainSync { rule.activity.onBackPressedDispatcher.onBackPressed() }
                    val reversed = sample("back-delivered", rule.mainClock.currentTime - started)
                    assertEquals("Back must retain the displayed progress",
                        beforeBack.browse.progress, reversed.browse.progress, .001f)
                    assertEquals("Back must retain the capsule center x",
                        beforeBack.address.center.x, reversed.address.center.x, 1f)
                    assertEquals("Back must retain the capsule center",
                        beforeBack.address.center.y, reversed.address.center.y, 1f)
                    assertEquals("Back must retain the capsule width",
                        beforeBack.address.width, reversed.address.width, 1f)
                    assertEquals("Back must retain the capsule height",
                        beforeBack.address.height, reversed.address.height, 1f)
                    previous = reversed
                    var previousElapsed = rule.mainClock.currentTime - started
                    var settled = false
                    var movingFrames = 0
                    for (index in 1..64) {
                        rule.mainClock.advanceTimeByFrame()
                        val elapsed = rule.mainClock.currentTime - started
                        val current = sample("back-return", elapsed)
                        val delta = current.browse.progress - previous.browse.progress
                        assertTrue("Back discontinuity at $elapsed ms: $delta", kotlin.math.abs(delta) < .18f)
                        // The returning spring inherits at most 5 progress units per
                        // second. An old opening frame must not advance after Back
                        // while recomposition is still cancelling its coroutine.
                        val maxForwardStep = 5f * (elapsed - previousElapsed) / 1000f + .001f
                        assertTrue("Stale opening frame after Back at $elapsed ms: $delta", delta <= maxForwardStep)
                        // An initial clock frame can only start the new spring. Its first
                        // moving frame may still continue forward while inherited velocity brakes.
                        if (kotlin.math.abs(delta) > .00001f) movingFrames++
                        if (movingFrames > 1) assertTrue("Back did not reverse after braking at $elapsed ms: $delta", delta <= .001f)
                        assertEquals(survivors, host.currentSnapshot().tabs.map { it.tabId })
                        assertEquals(tabId, host.currentSnapshot().selectedTabId)
                        assertEquals(sequence, host.currentSnapshot().tabs.single { it.tabId == tabId }.navSeq)
                        assertTrue(M0TestSupport.runOnMainSyncReturn { host.getViewInstance(tabId)?.webView === view })
                        frame("64-back-" + elapsed.toString().padStart(3, '0'))
                        previous = current
                        previousElapsed = elapsed
                        if (current.browse.progress == 0f) { settled = true; break }
                    }
                    assertTrue("Back reversal did not reach the page", settled)
                } finally { rule.mainClock.autoAdvance = true }
            } else {
                click("tabs_button")
                M0TestSupport.runOnMainSync { rule.activity.onBackPressedDispatcher.onBackPressed() }
            }
        } finally {
            if (animated) File(reports, "motion-overview-reversal.csv").writeText(reversal.toString())
        }
        rule.waitForIdle()
        rule.onNodeWithTag("tab_overview").assertDoesNotExist()
        rule.onNodeWithTag("tabs_button").assertIsDisplayed()
        awaitPage(url)
        assertEquals(survivors, host.currentSnapshot().tabs.map { it.tabId })
        assertEquals(tabId, host.currentSnapshot().selectedTabId)
        assertEquals(sequence, host.currentSnapshot().tabs.single { it.tabId == tabId }.navSeq)
        assertTrue(M0TestSupport.runOnMainSyncReturn { host.getViewInstance(tabId)?.webView === view })
    }

    @Test
    fun addressAcceptsTypingDuringTheOpeningTransition() {
        val input = "北岸 Safari 27"
        rule.mainClock.autoAdvance = false
        try {
            withTaggedSemantics("address_bar") { config ->
                assertTrue("address edit action must succeed", config[SemanticsActions.OnClick].action?.invoke() == true)
            }
            rule.mainClock.advanceTimeBy(64)
            // Text injection can focus a field itself, so check focus before sending the first key.
            withTaggedSemantics("address_bar") { config ->
                assertTrue("address editor must already be focused", config[SemanticsProperties.Focused])
                assertFalse("address editor must be enabled", config.contains(SemanticsProperties.Disabled))
                assertTrue("address editor must support focus", config.contains(SemanticsActions.RequestFocus))
                assertTrue("address editor must be editable", config[SemanticsProperties.IsEditable])
                assertTrue("address editor must support setting text", config.contains(SemanticsActions.SetText))
                // This is performTextInput's insertion action, without its off-thread node dump.
                assertTrue("address editor must accept text",
                    config[SemanticsActions.InsertTextAtCursor].action?.invoke(AnnotatedString(input)) == true)
            }
            rule.mainClock.advanceTimeBy(32)
            assertAddressEditor(input)
        } finally { rule.mainClock.autoAdvance = true }
        rule.waitForIdle()
        assertAddressEditor(input)
        rule.onNodeWithTag("address_clear").assertIsEnabled()
        rule.onNodeWithTag("address_go").assertIsEnabled()
        rule.onNodeWithTag("start_search_hint", useUnmergedTree = true).assertDoesNotExist()
        rule.awaitAddressControl("address_clear")
        click("address_clear")
        assertAddressEditor("")
        rule.onNodeWithTag("start_search_hint", useUnmergedTree = true).assertIsDisplayed()
        click("cancel_edit")
        rule.onNodeWithTag("voice_search").assertIsDisplayed()
        rule.onNodeWithTag("address_go").assertDoesNotExist()
    }

    @Test
    fun cancellingEditRestoresTheFullUrlAndKeepsOneFocusedEditor() {
        val url = TestPages.BASE + "p9711.html?draft=first"
        visit(url)
        // On API 29 the system keyboard can move the tap target after Compose is idle,
        // even with animations disabled. Keep both taps and the pre-input focus checks.
        rule.awaitAddressControl("address_bar")
        click("address_bar")
        rule.onNodeWithTag("address_bar").assertIsFocused().assertTextEquals(url).performTextClearance()
        rule.onNodeWithTag("address_bar").performTextInput("未提交的内容")
        click("cancel_edit")
        rule.onNodeWithTag("address_go").assertDoesNotExist()
        rule.onNodeWithTag("tabs_button").assertIsDisplayed()
        rule.awaitAddressControl("address_bar")
        click("address_bar")
        rule.onAllNodesWithTag("address_bar", useUnmergedTree = true).assertCountEquals(1)
        rule.onNodeWithTag("address_bar").assertIsFocused().assertTextEquals(url)
        click("cancel_edit")
        frame("09-cancel")
        rule.onNodeWithTag("cancel_edit").assertDoesNotExist()
        rule.onNodeWithTag("address_go").assertDoesNotExist()
        rule.onNodeWithTag("tabs_button").assertIsDisplayed()
        awaitPage(url)
    }

    private fun assertMenuSiteName() {
        val layouts = mutableListOf<TextLayoutResult>()
        rule.onNodeWithTag("menu_site_name", useUnmergedTree = true).assertIsDisplayed()
            .assertTextEquals("appassets.androidplatform.net")
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { get -> assertTrue(get(layouts)) }
        val text = layouts.single()
        val paragraph = text.multiParagraph
        val layout = "site name: box=${text.size}, paragraph=${paragraph.width}x${paragraph.height}, lines=${text.lineCount}"
        assertFalse(layout, text.hasVisualOverflow)
        assertFalse(layout, text.isLineEllipsized(text.lineCount - 1))
        assertEquals(layout, text.layoutInput.text.length, text.getLineEnd(text.lineCount - 1, visibleEnd = true))
        // Constrained windows and large fonts may need more than one line.
        val metrics = rule.activity.resources.displayMetrics
        val menu = rule.onNodeWithTag("page_popover").fetchSemanticsNode().boundsInRoot
        if (menu.width / metrics.density >= 300f && rule.activity.resources.configuration.fontScale <= 1f) {
            assertEquals("full domain should fit on one line at default scale", 1, text.lineCount)
        }
    }

    @Test
    fun pageMenuOpensFromItsButtonAndReturnsWithoutTouchingThePage() {
        fun bounds(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        // Read the full row layout before clipping. An ordinary boundsInRoot() would
        // report only the part inside the opening and could hide scaling regressions.
        fun contents(): Rect {
            val node = rule.onNodeWithTag("page_menu_contents", useUnmergedTree = true).fetchSemanticsNode()
            val top = node.positionInRoot
            return Rect(top.x, top.y, top.x + node.size.width, top.y + node.size.height)
        }
        fun back() = M0TestSupport.runOnMainSync { rule.activity.onBackPressedDispatcher.onBackPressed() }
        val button = bounds("page_menu")
        val address = bounds("address_capsule")
        val tabs = bounds("tabs_button")
        val window = rule.onRoot().fetchSemanticsNode().boundsInRoot
        val density = rule.activity.resources.displayMetrics.density
        val samples = mutableListOf("phase,left,top,width,height")
        fun sample(phase: String, box: Rect) {
            samples.add(listOf(phase, box.left, box.top, box.width, box.height).joinToString(","))
        }
        fun closed() {
            rule.waitForIdle()
            rule.onNodeWithTag("page_popover").assertDoesNotExist()
            rule.onNodeWithTag("tab_overview").assertDoesNotExist()
            rule.onNodeWithTag("cancel_edit").assertDoesNotExist()
            assertEquals(button, bounds("page_menu"))
            assertEquals(address, bounds("address_capsule"))
            assertEquals(tabId, host.currentSnapshot().selectedTabId)
        }
        sample("button", button)
        frame("56-open-000")
        val animated = ValueAnimator.areAnimatorsEnabled()
        rule.mainClock.autoAdvance = false
        var entering: Rect? = null
        var first: Rect? = null
        var rows: Rect? = null
        try {
            rule.onNodeWithTag("page_menu").performSemanticsAction(SemanticsActions.OnClick)
            sampleFlight("56-open", 1..2)
            if (animated) first = bounds("page_popover")
            sampleFlight("56-open", 3..5)
            if (animated) {
                entering = bounds("page_popover")
                rows = contents()
            }
            sampleFlight("56-open", 6..23)
        } finally { rule.mainClock.autoAdvance = true }
        val menu = bounds("page_popover")
        rule.onNodeWithTag("menu_edit_start").assertIsDisplayed()
        rule.onNodeWithTag("new_private_button").assertIsDisplayed()
        assertTrue("popover must float above $button: $menu", button.top - menu.bottom in density..(18 * density))
        assertTrue(button.center.x in menu.left..menu.right && menu.left > window.left && menu.right < window.right)
        assertTrue(menu.top > window.top && menu.width < window.width * .97f)
        first?.let {
            sample("origin", it)
            assertTrue("first glass frame $it must overlap the tapped icon $button", it.contains(button.center))
            assertTrue("glass must start near the button: $it", it.width < menu.width * .5f && it.height < menu.height * .25f)
        }
        fun checkTravel(phase: String, moving: Rect, content: Rect) {
            sample(phase, moving)
            sample("$phase-content", content)
            assertTrue("$phase $button -> $moving -> $menu", moving.width in button.width..menu.width &&
                moving.height < menu.height && moving.center.y in menu.center.y..button.center.y &&
                button.center.x in moving.left..moving.right)
            assertTrue("glass should open across, then up: $moving -> $menu",
                moving.width / menu.width > moving.height / menu.height + .07f)
            assertEquals("rows should stay fixed horizontally", menu.left, content.left, 2f)
            assertEquals("text must always have its full width", menu.width, content.width, 2f)
            assertEquals("row layout must not shrink", menu.height, content.height, 2f)
            assertEquals("rows stay above the address field throughout", menu.bottom, content.bottom, 2f)
            assertTrue("text must not travel with the moving glass", content.bottom < button.top)
            assertEquals("the source becomes the close target", button, bounds("page_menu_return"))
        }
        entering?.let { checkTravel("opening", it, requireNotNull(rows)) }
        sample("open", menu)
        frame("56-open-rest")
        rule.mainClock.autoAdvance = false
        try {
            back()
            sampleFlight("57-close", 1..8)
            if (animated) checkTravel("closing", bounds("page_popover"), contents())
            sampleFlight("57-close", 9..16)
        } finally { rule.mainClock.autoAdvance = true }
        closed()
        frame("57-close-rest")
        click("page_menu")
        assertEquals(button, bounds("page_menu_return"))
        rule.onNodeWithTag("page_menu_return").performTouchInput { tap() }
        closed()
        // The outside tap lands exactly over a real button. It must only dismiss.
        rule.onRoot().performTouchInput { tap(button.center) }
        rule.onNodeWithTag("page_popover").assertIsDisplayed()
        rule.onRoot().performTouchInput { tap(tabs.center) }
        closed()
        if (animated) {
            click("page_menu")
            rule.mainClock.autoAdvance = false
            try {
                back()
                rule.mainClock.advanceTimeBy(64)
                rule.onRoot().performTouchInput { tap(button.center) }
            } finally { rule.mainClock.autoAdvance = true }
            rule.onNodeWithTag("page_popover").assertIsDisplayed()
            assertEquals(menu, bounds("page_popover"))
            back()
            closed()
        }
        // Establish a scrolled document, then check that a menu tap cannot follow
        // a link, open the keyboard or change the size/position of the WebView.
        visit(TestPages.BASE + "p9728.html")
        val web = M0TestSupport.runOnMainSyncReturn { requireNotNull(host.getViewInstance(tabId)?.webView) }
        M0TestSupport.evalJsBlocking(host, tabId, """
            document.body.style='margin:0;height:5000px;background:linear-gradient(145deg,#156b70 28%,#92ccc6 28% 55%,#f1cf8f 55%) 0 0/100vw 100vh fixed';
            document.body.innerHTML='<h1 style="position:fixed;top:12vh;left:7vw;color:white;font:10vw sans-serif">Tide pools</h1>';
            window.scrollTo(0,300);
        """.trimIndent())
        awaitDraw(web)
        rule.waitUntil(8_000L) { rule.onAllNodesWithTag("tabs_button").fetchSemanticsNodes().isEmpty() }
        click("address_bar")
        rule.awaitAddressControl("tabs_button")
        fun geometry() = M0TestSupport.runOnMainSyncReturn { listOf(web.scrollY, web.width, web.height) }
        val before = geometry()
        assertTrue(before[0] > 0)
        val trigger = bounds("page_menu")
        click("page_menu")
        val webMenu = bounds("page_popover")
        assertTrue(webMenu.bottom < trigger.top && trigger.center.x in webMenu.left..webMenu.right)
        assertMenuSiteName()
        assertEquals(before, geometry())
        sample("web", webMenu)
        frame("58-web-menu")
        rule.onNodeWithTag("page_popover").performSemanticsAction(SemanticsActions.Dismiss)
        rule.waitForIdle()
        assertEquals(before, geometry())
        assertEquals(trigger, bounds("page_menu"))
        rule.onNodeWithTag("address_bar").performTouchInput { tap() }
        rule.onNodeWithTag("address_bar").assertIsFocused()
        click("cancel_edit")
        if (captureMotion) File(reports, "menu-geometry.csv").writeText(samples.joinToString("\n"))
    }

    private fun checkBottomControls(image: Bitmap, bar: Rect, dark: Boolean) {
        // Above the label, away from both the outline and the buttons.
        val y = (bar.top + bar.height * .14f).toInt()
        val pixels = (-3..3).map { image.getPixel(bar.center.x.toInt() + it, y) }
        val range = if (dark) 0..22 else 237..255
        assertTrue("dark=$dark bar=$bar pixels=$pixels", pixels.all {
            Color.red(it) in range && Color.green(it) in range && Color.blue(it) in range
        })
    }

    private fun backgroundChoices(dark: Boolean) {
        rule.onNodeWithText("山湖").assertDoesNotExist()
        rule.onNodeWithText("纯色").assertDoesNotExist()
        rule.onNodeWithTag("background_system").performScrollTo().assertIsSelected()
        rule.onNodeWithTag("background_white").assertIsNotSelected()
        rule.onNodeWithTag("background_black").assertIsNotSelected()
        rule.onNodeWithTag("background_photo").assertIsEnabled().assertIsNotSelected()
        if (captureMotion) {
            val sample = rule.onNodeWithTag("background_options", useUnmergedTree = true)
                .performScrollTo().captureToImage().asAndroidBitmap()
            val theme = if (dark) "night" else "day"
            try {
                File(reports, "background-$theme.png").outputStream().use {
                    check(sample.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally { sample.recycle() }
        }
    }

    @Test
    fun startBackgroundMigratesLegacyChoicesKeepsPhotosAndPersistsWhite() {
        val prefs = M0TestSupport.context().getSharedPreferences("start_page", android.content.Context.MODE_PRIVATE)
        val original = prefs.getString("wallpaper", null)
        fun recreate() {
            rule.activityRule.scenario.recreate()
            M0TestSupport.waitUntil("start page after a background change") {
                rule.activity.isRealBridgeReadyForTest() && host.currentSnapshot().selectedTabId == tabId
            }
            rule.awaitAddressControl("page_menu")
        }
        fun done() {
            rule.onNodeWithText("完成").performClick()
            rule.waitForIdle()
        }
        try {
            for (value in listOf("lake", "plain")) {
                prefs.edit().putString("wallpaper", value).apply()
                recreate()
                pageAction("menu_edit_start")
                backgroundChoices(false)
                done()
            }
            // An inaccessible photo should fall back visually without losing the
            // user's selection or silently switching the setting on next launch.
            val photo = "content://dev.m0browser.test.unavailable/wallpaper"
            prefs.edit().putString("wallpaper", photo).apply()
            recreate()
            pageAction("menu_edit_start")
            rule.onNodeWithTag("background_photo").performScrollTo().assertIsSelected()
            assertEquals(photo, prefs.getString("wallpaper", null))
            click("background_white")
            rule.onNodeWithTag("background_white").assertIsSelected()
            done()
            recreate()
            val bar = rule.onNodeWithTag("address_capsule", useUnmergedTree = true).fetchSemanticsNode().boundsInWindow
            frame("66-white-day") { image ->
                assertEquals(Color.WHITE, image.getPixel(image.width / 55, image.height * 2 / 3))
                checkBottomControls(image, bar, dark = false)
            }
            pageAction("menu_edit_start")
            rule.onNodeWithTag("background_white").performScrollTo().assertIsSelected()
            click("background_black")
            assertEquals("black", prefs.getString("wallpaper", null))
            done()
            recreate()
            frame("67-black-day") { image ->
                assertEquals(Color.BLACK, image.getPixel(image.width / 55, image.height * 2 / 3))
                checkBottomControls(image, bar, dark = false)
            }
            pageAction("menu_edit_start")
            rule.onNodeWithTag("background_black").performScrollTo().assertIsSelected()
            click("background_system")
            assertEquals("system", prefs.getString("wallpaper", null))
            done()
        } finally {
            prefs.edit().putString("wallpaper", original).apply()
        }
    }

    @Test
    fun settingsAndLibraryDismissBackToAnInteractivePage() {
        click("page_menu")
        click("menu_edit_start")
        rule.onNodeWithText("完成").performClick()
        rule.waitForIdle()
        click("library")
        rule.onNodeWithTag("library").assertIsSelected()
        click("history")
        rule.onNodeWithTag("history").assertIsSelected()
        click("start_home")
        rule.onNodeWithTag("library_sheet").assertDoesNotExist()
        // A panel opened through the page menu must release the dialog and its input focus too.
        pageAction("menu_library")
        rule.onNodeWithTag("library_sheet").assertIsDisplayed()
        rule.onNodeWithText("历史记录").performClick().assertIsSelected()
        rule.onNodeWithText("书签").performClick().assertIsSelected()
        rule.onNodeWithText("完成").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("library_sheet").assertDoesNotExist()
        pageAction("menu_downloads")
        rule.onNodeWithTag("downloads_panel").assertIsDisplayed()
        click("download_done")
        rule.onNodeWithTag("downloads_panel").assertDoesNotExist()
        rule.onNodeWithTag("new_normal_button").assertDoesNotExist()
        click("tabs_button")
        rule.onNodeWithTag("tab_overview").assertIsDisplayed()
        click("tabs_done")
        rule.onNodeWithTag("address_bar").assertIsDisplayed()
    }

    @Test
    fun dismissingLibraryWithASwipeDoesNotReopenItOnRotation() {
        pageAction("menu_library")
        rule.onNodeWithTag("library_sheet").assertIsDisplayed()
        rule.mainClock.autoAdvance = false
        try {
            rule.onNodeWithTag("library_sheet").performTouchInput {
                swipe(Offset(center.x, height * .025f), Offset(center.x, height * .78f), durationMillis = 260L)
            }
            rule.mainClock.advanceTimeBy(48)
            rule.activityRule.scenario.recreate()
        } finally { rule.mainClock.autoAdvance = true }
        M0TestSupport.waitUntil("real host after library swipe") {
            rule.activity.isRealBridgeReadyForTest() && host.currentSnapshot().selectedTabId == tabId
        }
        rule.waitForIdle()
        rule.onNodeWithTag("library_sheet").assertDoesNotExist()
        click("tabs_button")
        rule.onNodeWithTag("tab_overview").assertIsDisplayed()
        click("tabs_done")
    }

    @Test
    fun confirmedPanelActionsSurviveRecreationDuringDismissal() {
        fun tapAndRotate(tag: String) {
            if (tag == "new_normal_button") rule.onNodeWithTag(tag).performScrollTo()
            rule.onNodeWithTag(tag).assertIsDisplayed()
            rule.mainClock.autoAdvance = false
            try {
                rule.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)
                rule.mainClock.advanceTimeBy(48)
                rule.activityRule.scenario.recreate()
            } finally { rule.mainClock.autoAdvance = true }
            M0TestSupport.waitUntil("real host after panel dismissal") {
                rule.activity.isRealBridgeReadyForTest() && host.currentSnapshot().selectedTabId != null
            }
            rule.waitForIdle()
            rule.onNodeWithTag("downloads_panel").assertDoesNotExist()
            rule.onNodeWithTag("new_normal_button").assertDoesNotExist()
            rule.onNodeWithTag("tabs_button").assertIsDisplayed()
        }
        val before = host.currentSnapshot().tabs.map { it.tabId }
        pageAction("menu_downloads")
        tapAndRotate("download_done")
        assertEquals(before, host.currentSnapshot().tabs.map { it.tabId })
        click("page_menu")
        tapAndRotate("new_normal_button")
        val after = host.currentSnapshot()
        val next = requireNotNull(after.selectedTabId)
        assertFalse(next in before)
        assertEquals(before.size + 1, after.tabs.size)
        assertEquals(before, after.tabs.map { it.tabId } - next)
        rule.onNodeWithTag("start_page").assertIsDisplayed()
    }

    @Test
    fun historyAndBookmarksFollowTheDisplayedPage() {
        val first = TestPages.BASE + "p9701.html"
        val second = TestPages.BASE + "p" + System.currentTimeMillis() + ".html"
        visit(first)
        visit(second)
        click("back")
        awaitPage(first)
        pageAction("forward")
        awaitPage(second)

        pageAction("save_bookmark")
        val bridge = M0TestSupport.app().getBrowserBridgeBlocking(timeoutMs = 10_000L)
        val item = bridge.listBookmarks(second, null, 10u).items.single { it.url == second }
        pageAction("menu_library")
        rule.onNodeWithTag("library_sheet").assertIsDisplayed()
        val remove = "remove_" + item.id
        rule.waitUntil(10_000L) { rule.onAllNodesWithTag(remove).fetchSemanticsNodes().isNotEmpty() }
        click(remove)
        rule.onNodeWithText("删除").performClick()
        rule.waitForIdle()
        assertTrue(bridge.listBookmarks(second, null, 10u).items.isEmpty())
        rule.onNodeWithText("完成").performClick()
        awaitPage(second)
    }

    @Test
    fun overviewCapturesPageAndSwipingClosesOnlyTheNewCard() {
        val url = TestPages.BASE + "p9702.html"
        visit(url)
        click("tabs_button")
        rule.onNodeWithTag("preview_$tabId", useUnmergedTree = true).assertIsDisplayed()
        click("overview_add")
        val other = requireNotNull(host.currentSnapshot().selectedTabId)
        assertNotEquals(tabId, other)
        click("tabs_button")
        rule.onNodeWithTag("tab_card_$other").performTouchInput { swipeLeft() }
        rule.waitForIdle()
        assertFalse(host.currentSnapshot().tabs.any { it.tabId == other })
        click("tab_card_$tabId")
        awaitPage(url)
    }

    private fun assertDocument(image: Bitmap, y: Int) {
        val left = image.getPixel(image.width / 50, y)
        val right = image.getPixel(image.width * 49 / 50, y)
        assertTrue("missing teal at $y: $left", Color.green(left) - Color.red(left) > 85 && Color.blue(left) > 105)
        assertTrue("missing coral at $y: $right", Color.red(right) - Color.blue(right) > 95 && Color.red(right) > 160)
    }

    @Test
    fun recreatedWindowDrawsWebContentUnderTheNavigationBar() {
        rule.activityRule.scenario.recreate()
        M0TestSupport.waitUntil("focused browser after recreation") {
            rule.activity.isRealBridgeReadyForTest() && host.currentSnapshot().selectedTabId == tabId &&
                M0TestSupport.runOnMainSyncReturn { rule.activity.hasWindowFocus() }
        }
        visit(TestPages.BASE + "p9726.html")
        rule.awaitAddressControl("tabs_button")
        val view = M0TestSupport.runOnMainSyncReturn { requireNotNull(host.getViewInstance(tabId)?.webView) }
        M0TestSupport.evalJsBlocking(host, tabId, """
            document.documentElement.style='background:linear-gradient(90deg,#238f99 50%,#ea9760 50%)';
            document.body.style='margin:0;padding:12vw 7vw;color:white;font:5vw sans-serif';
            document.body.innerHTML='ESTUARY &nbsp; / &nbsp; 05';
        """.trimIndent())
        awaitDraw(view)
        val window = rule.activity.window
        val bar = rule.onNodeWithTag("floating_bar", useUnmergedTree = true).fetchSemanticsNode().boundsInWindow
        val geometry = rule.runOnIdle {
            assertFalse(window.isNavigationBarContrastEnforced)
            val decor = window.decorView
            val content = decor.findViewById<View>(android.R.id.content)
            val xy = IntArray(2)
            content.getLocationInWindow(xy)
            val top = xy[1]
            view.getLocationInWindow(xy)
            mapOf("window" to decor.height, "contentTop" to top, "contentHeight" to content.height,
                "webTop" to xy[1], "webBottom" to xy[1] + view.height)
        }
        val details = geometry.entries.joinToString("\n")
        if (captureMotion) File(reports, "restored-edge.txt").writeText(details)
        frame("51-edge-restored") { image ->
            for (y in listOf(image.height / 4, bar.center.y.toInt(), image.height - 1)) assertDocument(image, y)
        }
        assertEquals(details, 0, geometry.getValue("contentTop"))
        assertEquals(details, geometry.getValue("window"), geometry.getValue("contentHeight"))
        assertEquals(details, geometry.getValue("window"), geometry.getValue("webBottom"))
    }

    @Test
    fun floatingBarShowsDocumentToTheEdgeAndLetsFixedAndLastButtonsReceiveTaps() {
        visit(TestPages.BASE + "p9724.html")
        rule.awaitAddressControl("tabs_button")
        val view = M0TestSupport.runOnMainSyncReturn { requireNotNull(host.getViewInstance(tabId)?.webView) }
        val window = rule.activity.window
        val screen = rule.onRoot().fetchSemanticsNode().boundsInRoot
        val density = rule.activity.resources.displayMetrics.density
        val full = M0TestSupport.runOnMainSyncReturn {
            assertFalse(window.isNavigationBarContrastEnforced)
            window.decorView.height
        }
        fun pageBottom() = M0TestSupport.runOnMainSyncReturn {
            val xy = IntArray(2)
            view.getLocationInWindow(xy)
            xy[1] + view.height
        }
        fun bar() = rule.onNodeWithTag("floating_bar", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        fun checkEdge(label: String) {
            rule.waitForIdle()
            assertEquals(full, pageBottom())
            val middle = bar().center.y.toInt()
            frame(label) { image ->
                for (y in listOf(image.height / 4, middle, image.height - 5)) assertDocument(image, y)
            }
        }
        fun touchWeb(point: Offset, flag: String) {
            rule.onRoot().performTouchInput { down(point); advanceEventTime(64L); up() }
            try {
                M0TestSupport.waitForJsTrue(host, tabId, "window.$flag", "tapped $flag at $point", 5_000L)
            } catch (e: AssertionError) {
                val details = M0TestSupport.evalJsBlocking(host, tabId,
                    "[scrollY,innerHeight,document.body.scrollHeight,window.events," +
                        "document.getElementById('last') && document.getElementById('last').getBoundingClientRect().bottom]")
                throw AssertionError("tap=$flag point=$point bottom=${pageBottom()} DOM=$details", e)
            }
        }
        fun touchGaps() {
            M0TestSupport.evalJsBlocking(host, tabId, "window.leftTap=window.rightTap=false")
            val middle = bar().center.y
            touchWeb(Offset(screen.width * .02f, middle), "leftTap")
            touchWeb(Offset(screen.width * .98f, middle), "rightTap")
        }
        fun swipePage(up: Boolean, from: Float = .70f) {
            val distance = Offset(0f, (if (up) -96f else 96f) * density)
            val origin = Offset(screen.center.x, screen.height * from)
            rule.onRoot().performTouchInput { swipe(origin, origin + distance, durationMillis = 340L) }
            rule.waitForIdle()
            awaitDraw(view)
        }
        M0TestSupport.evalJsBlocking(host, tabId, """
            document.documentElement.style='background:linear-gradient(90deg,#238f99 50%,#ea9760 50%)';
            document.body.style='margin:0;min-height:100vh;font-family:sans-serif';
            window.events=[];
            ['touchstart','touchend','touchcancel','click'].forEach(function(type){
                document.addEventListener(type,function(e){
                    var x=e.changedTouches ? e.changedTouches[0].clientX : e.clientX;
                    var y=e.changedTouches ? e.changedTouches[0].clientY : e.clientY;
                    window.events.push([type,e.target.id,Math.round(x),Math.round(y)]);
                    if(type==='click' && x<innerWidth*.05) window.leftTap=true;
                    if(type==='click' && x>innerWidth*.95) window.rightTap=true;
                }, {passive:true});
            });
            document.body.innerHTML='<div style="padding:12vw 7vw 0;color:white;font-size:5vw">ESTUARY &nbsp; / &nbsp; 04</div>'+
                '<div style="height:400vh"></div>';
        """.trimIndent())
        awaitDraw(view)
        val height = M0TestSupport.runOnMainSyncReturn { view.height }
        checkEdge("42-edge-full")
        touchGaps()
        M0TestSupport.evalJsBlocking(host, tabId, "window.scrollTo(0, innerHeight)")
        rule.waitUntil(10_000L) { rule.onAllNodesWithTag("tabs_button").fetchSemanticsNodes().isEmpty() }
        rule.waitForIdle()
        checkEdge("43-edge-compact")
        touchGaps()
        M0TestSupport.evalJsBlocking(host, tabId, """
            document.body.insertAdjacentHTML('beforeend',
                '<button id="last" style="display:block;background:#cef0e8;color:#174556;width:50vw;height:13vw;border:0;font-size:4vw">Last row</button>'+
                '<button id="fixed" style="position:fixed;bottom:0;right:0;background:#fce6b9;color:#553617;width:50vw;height:13vw;border:0;font-size:4vw">Fixed action</button>');
            document.querySelector('#last').onclick=()=>window.lastTapped=true;
            document.querySelector('#fixed').onclick=()=>window.fixedTapped=true;
            window.scrollTo(0,document.body.scrollHeight);
        """.trimIndent())
        awaitDraw(view)
        M0TestSupport.waitUntil("reached document end") {
            M0TestSupport.runOnMainSyncReturn { view.scrollY > 0 && !view.canScrollVertically(1) }
        }
        swipePage(true)
        val raised = bar().top
        assertEquals(raised, pageBottom().toFloat(), 2f)
        assertEquals(height, M0TestSupport.runOnMainSyncReturn { view.height })
        assertFalse("lift scrolled away from last row", M0TestSupport.runOnMainSyncReturn { view.canScrollVertically(1) })
        frame("44-edge-lifted") { image ->
            assertDocument(image, image.height / 4)
            assertDocument(image, image.height / 2)
            // Check both sides of the split as well as the outside margins.
            for (x in listOf(image.width / 50, image.width * 48 / 100, image.width * 52 / 100, image.width * 49 / 50)) {
                val row = image.getPixel(x, raised.toInt() - 6)
                val edge = image.getPixel(x, image.height - 6)
                assertTrue("row at $x: $row", Color.red(row) > 170 && Color.green(row) > 180 && Color.blue(row) > 140)
                assertEquals("missing footer extension at $x", row, edge)
            }
        }
        val line = raised - screen.width * .062f
        M0TestSupport.waitForJsTrue(host, tabId,
            "document.elementFromPoint(innerWidth*.25,innerHeight-innerWidth*.062).id==='last' && " +
                "document.elementFromPoint(innerWidth*.75,innerHeight-innerWidth*.062).id==='fixed'", "visible footer hit targets")
        touchWeb(Offset(screen.width * .25f, line), "lastTapped")
        touchWeb(Offset(screen.width * .75f, line), "fixedTapped")
        val lastScroll = M0TestSupport.runOnMainSyncReturn { view.scrollY }
        touchPair(screen.center, screen.width * .35f, start = true)
        touchPair(screen.center, screen.width * .11f)
        try {
            // During the flight the Compose origin moves with the card. WebView.height
            // stays unscaled. Compare their origins, never a sum in different spaces.
            val document = rule.onNodeWithTag("document_viewport", useUnmergedTree = true).fetchSemanticsNode()
            val top = rule.runOnIdle { document.positionInWindow.y }
            assertEquals(height, M0TestSupport.runOnMainSyncReturn { view.height })
            assertEquals(top, (pageBottom() - height).toFloat(), 2f)
            assertEquals(lastScroll, M0TestSupport.runOnMainSyncReturn { view.scrollY })
            frame("49-edge-pinch")
        } finally { releasePair() }
        rule.onNodeWithTag("preview_" + tabId, useUnmergedTree = true).assertIsDisplayed()
        frame("50-edge-grid")
        click("tabs_done")
        assertEquals(raised, pageBottom().toFloat(), 2f)
        assertEquals(lastScroll, M0TestSupport.runOnMainSyncReturn { view.scrollY })
        swipePage(false)
        assertEquals(full, pageBottom())
        M0TestSupport.evalJsBlocking(host, tabId, "document.body.innerHTML='';window.scrollTo(0,0)")
        awaitDraw(view)
        rule.awaitAddressControl("tabs_button")
        swipePage(true, from = .55f)
        assertEquals("ordinary swipes on a short page leave the viewport alone", full, pageBottom())
        val justAboveBar = (bar().top - 12f * density) / screen.height
        swipePage(true, from = justAboveBar)
        assertEquals(bar().top, pageBottom().toFloat(), 2f)
        M0TestSupport.runOnMainSync { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        checkEdge("45-edge-return")
        pageAction("toggle_page_bottom")
        assertEquals(bar().top, pageBottom().toFloat(), 2f)
        pageAction("toggle_page_bottom")
        assertEquals(full, pageBottom())
        awaitPage(TestPages.BASE + "p9724.html")
        if (captureMotion) File(reports, "page-edge.txt").writeText(
            "window=$full\nviewport=$height\nraisedBottom=$raised\nlastTapped=true\nfixedTapped=true\n" +
                "fullGaps=true\ncompactGaps=true\npinchRestored=true\n")
    }

    @Test
    fun floatingControlsNeverResizeChromiumDuringScrollOrReversal() {
        val url = TestPages.BASE + "p9713.html"
        M0TestSupport.runOnMainSync { host.submitAddressInput(tabId, url, "duckduckgo") }
        awaitPage(url)
        val view = M0TestSupport.runOnMainSyncReturn { requireNotNull(host.getViewInstance(tabId)?.webView) }
        val heights = mutableListOf<Int>()
        val measure = View.OnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) heights.add(bottom - top)
        }
        val normal = M0TestSupport.runOnMainSyncReturn {
            view.addOnLayoutChangeListener(measure)
            view.height
        }
        try {
            M0TestSupport.evalJsBlocking(host, tabId, "document.body.style.height='6000px'; window.scrollTo(0, 500)")
            rule.waitUntil(10_000L) { rule.onAllNodesWithTag("tabs_button").fetchSemanticsNodes().isEmpty() }
            rule.waitForIdle()
            val compact = M0TestSupport.runOnMainSyncReturn { view.height }
            assertEquals("the WebView stays full height when controls collapse", normal, compact)
            M0TestSupport.evalJsBlocking(host, tabId, "window.scrollTo(0, 0)")
            rule.waitUntil(10_000L) { rule.onAllNodesWithTag("tabs_button").fetchSemanticsNodes().isNotEmpty() }
            rule.waitForIdle()
            val changes = M0TestSupport.runOnMainSyncReturn {
                assertEquals(normal, view.height)
                heights.toList()
            }
            assertTrue("unexpected WebView resizes: $changes", changes.isEmpty())
            if (captureMotion) {
                File(reports, "viewport-heights.txt").writeText((listOf(normal) + changes).joinToString(","))
            }
            // A programmatic jump to the bottom alone must never move or resize the view.
            M0TestSupport.evalJsBlocking(host, tabId, "window.scrollTo(0, document.body.scrollHeight)")
            M0TestSupport.waitUntil("bottom reached with controls compact") {
                rule.waitForIdle()
                M0TestSupport.runOnMainSyncReturn {
                    view.height == compact && view.scrollY > 0 && !view.canScrollVertically(1)
                }
            }
            rule.onNodeWithTag("tabs_button").assertDoesNotExist()
            M0TestSupport.runOnMainSync { heights.clear() }
            rule.mainClock.autoAdvance = false
            try {
                M0TestSupport.runOnMainSync { view.scrollTo(0, 0) }
                rule.mainClock.advanceTimeBy(80)
                if (ValueAnimator.areAnimatorsEnabled()) rule.onNodeWithTag("tabs_button").assertDoesNotExist()
                M0TestSupport.runOnMainSync { view.scrollTo(0, 500) }
                rule.mainClock.advanceTimeBy(80)
                M0TestSupport.runOnMainSync { view.scrollTo(0, 0) }
            } finally { rule.mainClock.autoAdvance = true }
            rule.waitForIdle()
            rule.onNodeWithTag("tabs_button").assertIsDisplayed()
            M0TestSupport.runOnMainSync {
                assertEquals(normal, view.height)
                assertEquals(0, view.scrollY)
                assertTrue("interrupted resizes: $heights", heights.isEmpty())
            }
            awaitPage(url)
            if (captureMotion && ValueAnimator.areAnimatorsEnabled()) {
                // Sample after recording the uninterrupted and reversed resize counts above.
                fun sampleControls(direction: String, y: Int) {
                    rule.mainClock.autoAdvance = false
                    try {
                        M0TestSupport.runOnMainSync { view.scrollTo(0, y) }
                        for (index in 1..7) {
                            rule.mainClock.advanceTimeBy(32)
                            frame(direction + "-" + (index * 32).toString().padStart(3, '0'))
                        }
                    } finally { rule.mainClock.autoAdvance = true }
                    rule.waitForIdle()
                }
                sampleControls("21-collapse", 500)
                rule.onNodeWithTag("tabs_button").assertDoesNotExist()
                sampleControls("22-expand", 0)
                rule.onNodeWithTag("tabs_button").assertIsDisplayed()
            }
        } finally {
            M0TestSupport.runOnMainSync { view.removeOnLayoutChangeListener(measure) }
        }
    }

    @Test
    fun toolbarCollapsesOnScrollAndManualRetryRestoresAQueryPage() {
        val url = TestPages.BASE + "p9703.html?q=one"
        visit(url)
        fun assertPaused() {
            rule.onNodeWithText("重新打开").assertIsDisplayed()
            rule.onNodeWithTag("connection_https_secure", useUnmergedTree = true).assertDoesNotExist()
            click("page_menu")
            rule.onNodeWithTag("share").assertIsNotEnabled()
            rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss), useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.Dismiss)
            rule.waitForIdle()
            val tab = host.currentSnapshot().tabs.single { it.isSelected }
            assertEquals(tabId, tab.tabId)
            assertEquals(url, tab.confirmedUrl)
            assertTrue(tab.needsManualRetry)
            assertFalse(tab.hasView)
        }
        fun scrollAndCheck(down: Boolean): Boolean {
            // Wait on the real viewport and controls, not a JS callback which will never
            // arrive if the sandbox exits. Only a lost view can take the recovery path.
            M0TestSupport.runOnMainSync {
                host.getViewInstance(tabId)?.webView?.evaluateJavascript(
                    if (down) "document.body.style.height='6000px'; window.scrollTo(0, 900)"
                    else "window.scrollTo(0, 0)", null
                )
            }
            rule.waitUntil(10_000L) {
                val y = M0TestSupport.runOnMainSyncReturn { host.getViewInstance(tabId)?.webView?.scrollY }
                y == null || ((if (down) y > 0 else y == 0) &&
                    rule.onAllNodesWithTag("tabs_button").fetchSemanticsNodes().isEmpty() == down)
            }
            val y = M0TestSupport.runOnMainSyncReturn { host.getViewInstance(tabId)?.webView?.scrollY } ?: return false
            if (down) {
                assertTrue(y > 0)
                rule.onNodeWithTag("tabs_button").assertDoesNotExist()
            } else {
                assertEquals(0, y)
                rule.onNodeWithTag("tabs_button").assertIsDisplayed()
            }
            return true
        }
        fun scrollCycle() = scrollAndCheck(true) && scrollAndCheck(false)
        // Some API 36 images lose the first WebView process while the page is scrolling.
        // Exercise the same manual recovery in that case, then require a complete scroll cycle.
        if (!scrollCycle()) {
            val version = WebView.getCurrentWebViewPackage()?.versionName
            assertTrue("unexpected WebView loss on API ${android.os.Build.VERSION.SDK_INT}, WebView $version",
                android.os.Build.VERSION.SDK_INT == 36 && version == "133.0.6943.137")
            assertPaused()
            File(reports, "scroll-renderer-recovery.txt").writeText("WebView $version exited during scroll\n")
            rule.onNodeWithText("重新打开").performClick()
            awaitPage(url)
            assertTrue("scroll cycle after a confirmed renderer exit", scrollCycle())
        }
        M0TestSupport.runOnMainSync { host.handleRendererGoneForTest(tabId) }
        assertPaused()
        pageAction("new_normal_button")
        click("tabs_button")
        click("tab_card_$tabId")
        assertPaused()
        rule.activityRule.scenario.recreate()
        M0TestSupport.waitUntil("real bridge reattached to paused tab") {
            rule.activity.isRealBridgeReadyForTest() && host.currentSnapshot().selectedTabId == tabId
        }
        assertPaused()
        rule.onNodeWithText("重新打开").performClick()
        awaitPage(url)
        assertFalse(host.currentSnapshot().tabs.single { it.isSelected }.needsManualRetry)
    }

    private fun checkRaisedAddressEdit(web: WebView, keyboardHeight: () -> Int) {
        M0TestSupport.evalJsBlocking(host, tabId, """
            document.body.insertAdjacentHTML('beforeend',
              '<button id="next" style="position:fixed;right:8vw;bottom:3vw;width:32vw;height:12vw;border:0;border-radius:6vw;background:#ffedcb;color:#252f4a;font-size:4vw">下一篇</button>');
            document.querySelector('#next').onclick=()=>window.nextTapped=true;
            window.scrollTo(0,document.body.scrollHeight);
        """.trimIndent())
        awaitDraw(web)
        rule.waitUntil(10_000L) { M0TestSupport.runOnMainSyncReturn { web.scrollY > 0 && !web.canScrollVertically(1) } }
        click("address_bar") // Expand the compact pill first.
        rule.awaitAddressControl("tabs_button")
        pageAction("toggle_page_bottom")
        val bar = rule.onNodeWithTag("floating_bar", useUnmergedTree = true).fetchSemanticsNode().boundsInWindow
        val point = IntArray(2)
        fun geometry(): Pair<Int, Int> {
            web.getLocationInWindow(point)
            return point[1] to web.height
        }
        val (top, height) = rule.runOnIdle { geometry() }
        assertEquals(bar.top, (top + height).toFloat(), 2f)
        val scroll = rule.runOnIdle { web.scrollY }
        // Parent translations don't fire a layout change on the WebView itself.
        val samples = mutableListOf<Pair<Int, Int>>()
        val listener = ViewTreeObserver.OnPreDrawListener {
            samples.add(geometry())
            true
        }
        val keyboard: Int
        val density = rule.activity.resources.displayMetrics.density
        M0TestSupport.runOnMainSync { web.viewTreeObserver.addOnPreDrawListener(listener) }
        try {
            rule.onNodeWithTag("address_bar").performTouchInput { tap() }
            rule.waitUntil(15_000L) { keyboardHeight() > 80 * density }
            rule.awaitAddressControl("cancel_edit")
            keyboard = keyboardHeight()
            frame("54-raised-edit")
            rule.onNodeWithTag("cancel_edit").performTouchInput { tap() }
            rule.waitUntil(10_000L) { keyboardHeight() == 0 }
            rule.awaitAddressControl("tabs_button")
            frame("54-raised-return")
        } finally {
            M0TestSupport.runOnMainSync { web.viewTreeObserver.removeOnPreDrawListener(listener) }
        }
        assertTrue("no window draws during keyboard transition", samples.isNotEmpty())
        assertTrue("raised page moved during address edit: ${samples.distinct()}",
            samples.all { (y, h) -> kotlin.math.abs(y - top) <= 2 && h == height })
        assertEquals(top to height, rule.runOnIdle { geometry() })
        assertEquals(scroll, rule.runOnIdle { web.scrollY })
        val root = rule.onRoot().fetchSemanticsNode().boundsInWindow
        rule.onRoot().performTouchInput { tap(Offset(root.width * .76f, bar.top - root.top - root.width * .09f)) }
        M0TestSupport.waitForJsTrue(host, tabId, "window.nextTapped", "fixed action after address editing")
        File(reports, "raised-edit.txt").writeText(
            "top=$top\nheight=$height\nkeyboard=$keyboard\nbarTop=${bar.top}\nsamples=${samples.size}\n" +
                "minTop=${samples.minOf { it.first }}\nmaxTop=${samples.maxOf { it.first }}\nfixedTapped=true\n")
    }

    @Test
    fun startControlsStayPinnedWhileThePageScrollsAndTheEditorExpands() {
        val releasingStates = setOf(
            listOf(false, false, false, false),
            listOf(false, false, false, true),
            listOf(false, false, true, true),
        )
        var policyCases = 0
        for (editing in listOf(false, true)) for (chrome in listOf(false, true)) {
            for (current in listOf(false, true)) for (target in listOf(false, true)) {
                val inputs = listOf(editing, chrome, current, target)
                assertEquals("address keyboard ownership for $inputs", inputs in releasingStates,
                    shouldReleaseAddressKeyboardOwnership(editing, chrome, current, target))
                policyCases++
            }
        }
        assertEquals(16, policyCases)
        assertFalse("address editing keeps keyboard ownership",
            shouldReleaseAddressKeyboardOwnership(true, false, true, true))
        assertFalse("outgoing address chrome keeps keyboard ownership",
            shouldReleaseAddressKeyboardOwnership(false, true, true, true))
        assertFalse("a positive closing address IME keeps ownership",
            shouldReleaseAddressKeyboardOwnership(false, false, true, false))
        assertTrue("an incoming show releases ownership while current IME stays positive",
            shouldReleaseAddressKeyboardOwnership(false, false, true, true))
        assertTrue("a fully closed IME releases address ownership",
            shouldReleaseAddressKeyboardOwnership(false, false, false, false))
        fun bounds(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        if (InstrumentationRegistry.getArguments().getString("nightPreview") == "true") {
            val mode = rule.activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            assertEquals(Configuration.UI_MODE_NIGHT_YES, mode)
            // The API 35 runner enables the real soft keyboard for this case only. PixelCopy
            // deliberately omits the IME window, so verify its actual edge via WindowInsets.
            check(android.os.Build.VERSION.SDK_INT >= 30)
            fun keyboardHeight(): Int = M0TestSupport.runOnMainSyncReturn {
                val insets = rule.activity.window.decorView.rootWindowInsets ?: return@runOnMainSyncReturn -1
                if (insets.isVisible(WindowInsets.Type.ime())) insets.getInsets(WindowInsets.Type.ime()).bottom else 0
            }
            rule.waitUntil(10_000L) { keyboardHeight() == 0 }
            val resting = bounds("address_capsule")
            val windowHeight = M0TestSupport.runOnMainSyncReturn { rule.activity.window.decorView.height }
            val density = rule.activity.resources.displayMetrics.density
            frame("29-dark-start") { checkBottomControls(it, resting, dark = true) }
            pageAction("menu_more")
            rule.onNodeWithTag("more_welcome").performScrollTo().performClick()
            rule.onNodeWithTag("welcome_title").assertTextEquals("欢迎使用 Rab")
            frame("68-welcome-night")
            click("welcome_next")
            rule.onNodeWithTag("accent_0").assertIsSelected()
            frame("68-palette-night")
            for (preset in listOf("accent_6", "accent_7")) {
                rule.onNodeWithTag(preset).performScrollTo().performClick().assertIsSelected()
                frame("68-palette-night-" + preset)
            }
            rule.onNodeWithTag("accent_0").performScrollTo().performClick()
            click("welcome_back")
            click("welcome_skip")
            rule.onNodeWithTag("welcome").assertDoesNotExist()
            assertEquals(resting, bounds("address_capsule"))
            click("page_menu")
            rule.onNodeWithTag("menu_edit_start").assertIsDisplayed()
            frame("59-dark-menu")
            rule.onNodeWithTag("page_popover").performSemanticsAction(SemanticsActions.Dismiss)
            rule.waitForIdle()
            assertEquals(resting, bounds("address_capsule"))
            assertEquals(0, keyboardHeight())
            for (tag in listOf("library", "reading", "history", "start_home")) {
                click(tag)
                rule.onNodeWithTag(tag).assertIsSelected()
                rule.onNodeWithTag("library_sheet").assertDoesNotExist()
                assertEquals(resting, bounds("address_capsule"))
                frame("35-dark-" + tag)
            }
            if (captureMotion && ValueAnimator.areAnimatorsEnabled()) {
                val home = bounds("start_home").center
                val history = bounds("history").center
                val track = bounds("start_sections")
                val books = bounds("library").center.x
                val reading = bounds("reading").center.x
                rule.onRoot().performTouchInput { down(home) }
                try {
                    val pressed = bounds("section_highlight")
                    assertTrue("reference lens lower edge must float beyond the track",
                        pressed.bottom >= track.bottom + 1.5f * density)
                    frame("69-reference-section-pressed")
                    rule.onRoot().performTouchInput { moveTo((home + history) / 2f, 95L) }
                    rule.onNodeWithTag("start_home").assertIsSelected()
                    val crossing = bounds("section_highlight")
                    val nearBooks = if (books < reading) crossing.left else crossing.right
                    val nearReading = if (books < reading) crossing.right else crossing.left
                    assertTrue("reference frame must split the book glyph", kotlin.math.abs(nearBooks - books) < 9f * density)
                    assertTrue("reference frame must split the reading glyph", kotlin.math.abs(nearReading - reading) < 12f * density)
                    assertEquals(track, bounds("start_sections"))
                    frame("69-reference-section-drag")
                    rule.onRoot().performTouchInput { moveTo(history, 95L) }
                    rule.onNodeWithTag("start_home").assertIsSelected()
                    frame("69-reference-section-held")
                } finally {
                    rule.mainClock.autoAdvance = false
                    try {
                        rule.onRoot().performTouchInput { up() }
                        sampleFlight("69-reference-section", 1..10)
                    } finally { rule.mainClock.autoAdvance = true }
                }
                rule.onNodeWithTag("history").assertIsSelected()
                frame("69-reference-section-history")
                click("start_home")
                val window = rule.onRoot().fetchSemanticsNode().boundsInRoot
                val unit = window.width / 100f
                val focal = window.center + Offset(9 * unit, -9 * unit)
                val referencePage = bounds("document_viewport")
                var referenceHeld = Rect.Zero
                val referenceLanding = mutableListOf<Rect>()
                val referenceCsv = StringBuilder("stage,index,progress,visible_left,visible_top,visible_width,visible_height,tile_left,tile_top,tile_width,tile_height\n")
                fun referenceSample(stage: String, index: Int): Rect {
                    val progress = overviewChromeFrame().browse.progress
                    val flight = pageFlightFrame()
                    val visible = if (progress < 1f) flight.visible else bounds("tab_preview_bounds_" + tabId)
                    assertFalse("reference pinch must keep a visible destination at $stage/$index", visible.isEmpty)
                    referenceCsv.appendLine(listOf(stage, index, progress, visible.left, visible.top, visible.width, visible.height,
                        flight.tile.left, flight.tile.top, flight.tile.width, flight.tile.height).joinToString(","))
                    File(reports, "motion-reference-pinch-landing.csv").writeText(referenceCsv.toString())
                    if (stage == "release-frame" && progress < 1f) referenceLanding += visible
                    return visible
                }
                frame("70-reference-pinch-start")
                touchPair(focal, 33 * unit, start = true)
                try {
                    touchPair(focal, 23 * unit, duration = 120L)
                    frame("70-reference-pinch-early")
                    touchPair(focal + Offset(5 * unit, -3 * unit), 12 * unit, duration = 160L)
                    frame("70-reference-pinch-held")
                    referenceHeld = referenceSample("held", 0)
                } finally {
                    sampleRelease("70-reference-pinch-dock", frames = 1..28, onRelease = {
                        val released = referenceSample("zero-time-release", 0)
                        assertEquals("reference release left", referenceHeld.left, released.left, 2f)
                        assertEquals("reference release top", referenceHeld.top, released.top, 2f)
                        assertEquals("reference release right", referenceHeld.right, released.right, 2f)
                        assertEquals("reference release bottom", referenceHeld.bottom, released.bottom, 2f)
                    }, onFrame = { referenceSample("release-frame", it) })
                }
                rule.onNodeWithTag("tab_overview").assertIsDisplayed()
                val referenceCard = referenceSample("final-card", 29)
                val referenceTile = pageFlightFrame().tile
                assertEquals("reference start-page preview keeps its page height",
                    referenceTile.width * referencePage.height / referencePage.width, referenceTile.height, 1f)
                assertTrue("reference held page is smaller than the final card", referenceHeld.width / referenceCard.width in .80f..0.90f)
                assertTrue("reference release grows into the card", referenceLanding.any { it.width > referenceHeld.width * 1.08f })
                val referenceLast = referenceLanding.last()
                assertEquals("reference landing left", referenceCard.left, referenceLast.left, 2f)
                assertEquals("reference landing top", referenceCard.top, referenceLast.top, 2f)
                assertEquals("reference landing right", referenceCard.right, referenceLast.right, 2f)
                assertEquals("reference landing bottom", referenceCard.bottom, referenceLast.bottom, 2f)
                frame("70-reference-pinch-grid")
                click("tabs_done")
                assertEquals(resting, bounds("address_capsule"))
            }
            pageAction("menu_edit_start")
            backgroundChoices(true)
            click("background_white")
            rule.onNodeWithText("完成").performClick()
            rule.waitForIdle()
            try {
                frame("46-dark-wallpaper") { image ->
                    assertEquals(Color.WHITE, image.getPixel(image.width / 55, image.height * 2 / 3))
                    checkBottomControls(image, resting, dark = true)
                }
                click("tabs_button")
                frame("66-white-tabs-night")
                click("tabs_done")
                rule.awaitAddressControl("page_menu")
                click("page_menu")
                frame("59-dark-glass")
                rule.onNodeWithTag("page_popover").performSemanticsAction(SemanticsActions.Dismiss)
                rule.waitForIdle()
            } finally {
                pageAction("menu_edit_start")
                rule.onNodeWithTag("background_white").performScrollTo().assertIsSelected()
                click("background_system")
                rule.onNodeWithText("完成").performClick()
                rule.waitForIdle()
            }
            rule.onNodeWithTag("address_bar").performTouchInput { tap() }
            rule.onNodeWithTag("address_bar").assertIsFocused()
            rule.waitUntil(15_000L) { keyboardHeight() > 80 * density }
            rule.awaitAddressControl("cancel_edit")
            val height = keyboardHeight()
            val editor = bounds("address_capsule")
            val gap = windowHeight - height - editor.bottom
            assertTrue("ime=$height window=$windowHeight editor=$editor", gap in 0f..(16f * density))
            assertTrue(editor.bottom < resting.bottom && editor.width > resting.width)
            frame("30-dark-edit")
            rule.onNodeWithTag("cancel_edit").performTouchInput { tap() }
            rule.waitUntil(10_000L) { keyboardHeight() == 0 }
            rule.awaitAddressControl("tabs_button")
            val returned = bounds("address_capsule")
            assertEquals(resting, returned)
            File(reports, "keyboard-insets.txt").writeText(
                "windowHeight=$windowHeight\nkeyboardHeight=$height\ngap=$gap\n" +
                    "initialBottom=${resting.bottom}\neditorBottom=${editor.bottom}\nfinalBottom=${returned.bottom}\n"
            )
            visit(TestPages.BASE + "p9718.html")
            rule.waitUntil(10_000L) { keyboardHeight() == 0 }
            rule.awaitAddressControl("tabs_button")
            M0TestSupport.evalJsBlocking(host, tabId, """
                document.body.style='margin:0;background:#131c29;color:#e7f4ff;font-family:sans-serif';
                document.body.innerHTML='<div style="padding:9vw 7vw;font-size:4vw">夜航日志 &nbsp; / &nbsp; 07'+
                  '<h1 style="font-size:10vw;margin:22vw 0 5vw">海岸线</h1></div>'+
                  '<div style="height:50vw;background:radial-gradient(circle at 73% 34%,#ecdbb1 0 6%,transparent 6.5%),linear-gradient(158deg,#2f5373 47%,#417076 47% 63%,#214658 63%)"></div>'+
                  '<div style="padding:7vw;font-size:5vw">海风停在灯塔下</div>';
            """.trimIndent())
            awaitDraw(M0TestSupport.runOnMainSyncReturn { requireNotNull(host.getViewInstance(tabId)?.webView) })
            frame("31-dark-web") { image ->
                val bottom = image.getPixel(image.width / 40, image.height - 6)
                assertTrue("night document must extend beneath navigation: $bottom", Color.blue(bottom) - Color.red(bottom) > 15)
            }
            click("tabs_button")
            frame("32-dark-tabs")
            click("tabs_done")
            rule.awaitAddressControl("tabs_button")
            val web = M0TestSupport.runOnMainSyncReturn { requireNotNull(host.getViewInstance(tabId)?.webView) }
            fun webTop() = M0TestSupport.runOnMainSyncReturn {
                val location = IntArray(2)
                web.getLocationInWindow(location)
                location[1]
            }
            val webOrigin = webTop()
            M0TestSupport.evalJsBlocking(host, tabId, """
                document.body.insertAdjacentHTML('afterbegin',
                    '<input id="title" value="航行日志" style="position:fixed;top:0;left:0;width:100%;height:15vw;font-size:5vw;background:#265276;color:white;border:none">');
            """.trimIndent())
            awaitDraw(web)
            val root = rule.onRoot().fetchSemanticsNode().boundsInWindow
            rule.onRoot().performTouchInput { tap(Offset(root.width * .32f, webOrigin - root.top + root.width * .075f)) }
            M0TestSupport.waitForJsTrue(host, tabId, "document.activeElement.id==='title'", "top field focused")
            rule.waitUntil(15_000L) { keyboardHeight() > 80 * density }
            rule.awaitAddressControl("tabs_button")
            val webKeyboard = keyboardHeight()
            val webBottom = webTop() + M0TestSupport.runOnMainSyncReturn { web.height }
            val barTop = rule.onNodeWithTag("floating_bar", useUnmergedTree = true).fetchSemanticsNode().boundsInWindow.top
            assertEquals("keyboard must leave the first input in view", webOrigin, webTop())
            assertEquals(barTop, webBottom.toFloat(), 2f)
            assertTrue(webBottom < windowHeight - webKeyboard)
            frame("48-web-keyboard")
            M0TestSupport.runOnMainSync {
                web.clearFocus()
                web.windowInsetsController?.hide(WindowInsets.Type.ime())
            }
            rule.waitUntil(10_000L) { keyboardHeight() == 0 }
            rule.awaitAddressControl("tabs_button")
            assertEquals(webOrigin, webTop())
            assertEquals(windowHeight, webTop() + M0TestSupport.runOnMainSyncReturn { web.height })
            File(reports, "web-keyboard.txt").writeText(
                "top=$webOrigin\nbottom=$webBottom\nbarTop=$barTop\nkeyboard=$webKeyboard\nrestored=$windowHeight\n")
            // Back must retain address-keyboard ownership through the final IME frame,
            // without reopening the previously edited web field's input connection.
            val backEditHeights = mutableListOf<Int>()
            val backEditTrace = mutableListOf<String>()
            var backEditPhase = "before-open"
            val backDecor = rule.activity.window.decorView
            fun recordBackEdit(event: String) {
                if (backEditTrace.size < 256) backEditTrace.add(
                    "time=${android.os.SystemClock.uptimeMillis()} phase=$backEditPhase event=$event " +
                        "height=${web.height} keyboard=${keyboardHeight()} " +
                        "webFocused=${web.hasFocus()} nativeFocus=${backDecor.findFocus()?.javaClass?.simpleName}")
            }
            val backObserver = View.OnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
                if (bottom - top != oldBottom - oldTop) {
                    backEditHeights.add(bottom - top)
                    recordBackEdit("layout")
                }
            }
            val backFocusObserver = android.view.ViewTreeObserver.OnGlobalFocusChangeListener { old, new ->
                recordBackEdit("focus-${old?.javaClass?.simpleName}-to-${new?.javaClass?.simpleName}")
            }
            M0TestSupport.runOnMainSync {
                recordBackEdit("start")
                web.addOnLayoutChangeListener(backObserver)
                backDecor.viewTreeObserver.addOnGlobalFocusChangeListener(backFocusObserver)
            }
            try {
                M0TestSupport.runOnMainSync { backEditPhase = "opening" }
                click("address_bar")
                rule.waitUntil(15_000L) { keyboardHeight() > 80 * density }
                rule.awaitAddressControl("cancel_edit")
                withTaggedSemantics("address_bar") { config ->
                    assertTrue("Back starts in the focused address editor", config[SemanticsProperties.Focused])
                }
                rule.runOnIdle {
                    backEditPhase = "dispatch-back"
                    recordBackEdit("before-back")
                    assertFalse("address editing kept the old web input focused", web.hasFocus())
                    rule.activity.onBackPressedDispatcher.onBackPressed()
                    recordBackEdit("after-back")
                    assertFalse("Back restored the old web input connection", web.hasFocus())
                    backEditPhase = "closing"
                }
                rule.waitUntil(10_000L) { keyboardHeight() == 0 }
                rule.awaitAddressControl("tabs_button")
                rule.runOnIdle {
                    recordBackEdit("closed")
                    assertFalse("Back returned native focus to the old web input", web.hasFocus())
                    assertTrue("Back from address editing resized the document: $backEditHeights", backEditHeights.isEmpty())
                }
            } finally {
                val trace = M0TestSupport.runOnMainSyncReturn {
                    recordBackEdit("finish")
                    web.removeOnLayoutChangeListener(backObserver)
                    backDecor.viewTreeObserver.removeOnGlobalFocusChangeListener(backFocusObserver)
                    backEditTrace.toList()
                }
                File(reports, "address-back-edit-trace.txt").writeText(
                    "animated=${ValueAnimator.areAnimatorsEnabled()}\ntrace=${org.json.JSONArray(trace)}\n")
            }
            // A subsequent real web-field tap must resize normally after ownership ends.
            rule.onRoot().performTouchInput { tap(Offset(root.width * .32f, webOrigin - root.top + root.width * .075f)) }
            rule.waitUntil(15_000L) { keyboardHeight() > 80 * density }
            rule.awaitAddressControl("tabs_button")
            val returnedWebBottom = webTop() + M0TestSupport.runOnMainSyncReturn { web.height }
            val returnedBarTop = rule.onNodeWithTag("floating_bar", useUnmergedTree = true).fetchSemanticsNode().boundsInWindow.top
            assertEquals(webOrigin, webTop())
            assertEquals(returnedBarTop, returnedWebBottom.toFloat(), 2f)
            assertTrue(returnedWebBottom < windowHeight - keyboardHeight())
            M0TestSupport.runOnMainSync {
                web.clearFocus()
                web.windowInsetsController?.hide(WindowInsets.Type.ime())
            }
            rule.waitUntil(10_000L) { keyboardHeight() == 0 }
            rule.awaitAddressControl("tabs_button")
            assertEquals(windowHeight, webTop() + M0TestSupport.runOnMainSyncReturn { web.height })
            File(reports, "address-back-edit.txt").writeText(
                "heightChanges=${backEditHeights.size}\nwebKeyboardResized=true\nrestored=$windowHeight\n")
            // Request the real web input connection on a positive, shrinking IME frame.
            // Android's default show can restart at zero when it cancels the hide.
            // Record that platform behavior alongside the final document geometry.
            if (ValueAnimator.areAnimatorsEnabled()) {
                click("address_bar")
                rule.waitUntil(15_000L) { keyboardHeight() > 80 * density }
                rule.awaitAddressControl("cancel_edit")
                val initialIme = keyboardHeight()
                val heights = mutableListOf<Int>()
                var requested = false
                var requestHeight = -1
                var requestPreviousHeight = -1
                var requestFocused = false
                var showAccepted = false
                val decor = rule.activity.window.decorView
                val scaleKey = android.provider.Settings.Global.ANIMATOR_DURATION_SCALE
                val resolver = rule.activity.contentResolver
                val originalScale = android.provider.Settings.Global.getString(resolver, scaleKey)
                val originalScaleValue = originalScale?.toFloatOrNull() ?: 1f
                check(originalScale == null || (originalScale.toFloatOrNull()?.let { it.isFinite() && it > 0f } == true))
                // A busy emulator can deliver only the endpoints of a short IME hide.
                // Extend this one real animation to exercise the closing-frame injection;
                // never substitute an endpoint or repeat the action.
                val handoffScale = 10f
                var requestScale = -1f
                fun setAnimatorScale(value: String?) {
                    val command = if (value == null) "settings delete global animator_duration_scale"
                        else "settings put global animator_duration_scale $value"
                    android.os.ParcelFileDescriptor.AutoCloseInputStream(
                        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
                    ).bufferedReader().use { it.readText() }
                }
                val callback = object : android.view.WindowInsetsAnimation.Callback(
                    android.view.WindowInsetsAnimation.Callback.DISPATCH_MODE_CONTINUE_ON_SUBTREE) {
                    override fun onProgress(insets: WindowInsets, runningAnimations: MutableList<android.view.WindowInsetsAnimation>): WindowInsets {
                        if (runningAnimations.any { (it.typeMask and WindowInsets.Type.ime()) != 0 }) {
                            val height = insets.getInsets(WindowInsets.Type.ime()).bottom
                            val previousHeight = heights.lastOrNull() ?: initialIme
                            heights.add(height)
                            if (!requested && height in 1 until initialIme && height < previousHeight) {
                                requested = true
                                requestHeight = height
                                requestPreviousHeight = previousHeight
                                requestScale = ValueAnimator.getDurationScale()
                                requestFocused = web.requestFocus() && web.hasFocus()
                                showAccepted = rule.activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                                    .showSoftInput(web, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                            }
                        }
                        return insets
                    }
                }
                M0TestSupport.runOnMainSync { decor.setWindowInsetsAnimationCallback(callback) }
                var handoffFailure: Throwable? = null
                try {
                    setAnimatorScale(handoffScale.toString())
                    rule.waitUntil(5_000L) {
                        M0TestSupport.runOnMainSyncReturn { ValueAnimator.getDurationScale() == handoffScale }
                    }
                    click("cancel_edit")
                    rule.awaitAddressControl("tabs_button")
                    rule.waitUntil(15_000L) {
                        rule.waitForIdle()
                        M0TestSupport.runOnMainSyncReturn { requested } && keyboardHeight() > 80 * density &&
                            kotlin.math.abs(webTop() + M0TestSupport.runOnMainSyncReturn { web.height } -
                                rule.onNodeWithTag("floating_bar", useUnmergedTree = true).fetchSemanticsNode().boundsInWindow.top) <= 2f
                    }
                    val sampledHeights = M0TestSupport.runOnMainSyncReturn {
                        assertTrue("no web input request during the address hide", requested)
                        assertTrue("web input request was outside a positive closing frame: $requestHeight/$initialIme",
                            requestHeight in 1 until initialIme && requestHeight < requestPreviousHeight)
                        assertEquals("handoff animation scale was not applied", handoffScale, requestScale, 0f)
                        assertTrue("web input did not acquire native focus", requestFocused)
                        assertTrue("platform did not accept the web input show request", showAccepted)
                        assertTrue("web input lost native focus", web.hasFocus())
                        assertTrue("no IME animation samples", heights.isNotEmpty())
                        heights.toList()
                    }
                    val handoffTop = webTop()
                    val handoffBottom = handoffTop + M0TestSupport.runOnMainSyncReturn { web.height }
                    val handoffBarTop = rule.onNodeWithTag("floating_bar", useUnmergedTree = true)
                        .fetchSemanticsNode().boundsInWindow.top
                    val handoffKeyboard = keyboardHeight()
                    assertEquals(webOrigin, handoffTop)
                    assertEquals(handoffBarTop, handoffBottom.toFloat(), 2f)
                    assertTrue(handoffBottom < windowHeight - handoffKeyboard)
                    File(reports, "address-ime-handoff.txt").writeText(
                        "animated=true\npolicyCases=$policyCases\nrequestedDuringHide=true\n" +
                            "originalAnimatorScale=$originalScale\nhandoffAnimatorScale=$requestScale\n" +
                            "initialHeight=$initialIme\nrequestHeight=$requestHeight\n" +
                            "requestPreviousHeight=$requestPreviousHeight\nshowAccepted=true\n" +
                            "requestFocused=true\nwebFocused=true\nminHeight=${sampledHeights.min()}\n" +
                            "reachedZero=${sampledHeights.any { it == 0 }}\nheights=$sampledHeights\n" +
                            "webOrigin=$webOrigin\nwebTop=$handoffTop\nwebBottom=$handoffBottom\nbarTop=$handoffBarTop\n" +
                            "keyboardHeight=$handoffKeyboard\nwindowHeight=$windowHeight\nwebKeyboardResized=true\n")
                } catch (error: Throwable) {
                    // Capture the failed state before finally clears focus and hides the IME.
                    val diagnostic = org.json.JSONObject().put("error", error.toString())
                    val native = runCatching {
                        M0TestSupport.runOnMainSyncReturn {
                            val top = webTop()
                            val keyboard = keyboardHeight()
                            org.json.JSONObject()
                                .put("requested", requested).put("initialHeight", initialIme)
                                .put("requestHeight", requestHeight).put("requestPreviousHeight", requestPreviousHeight)
                                .put("requestFocused", requestFocused).put("showAccepted", showAccepted)
                                .put("originalAnimatorScale", originalScale ?: org.json.JSONObject.NULL)
                                .put("handoffAnimatorScale", handoffScale).put("requestAnimatorScale", requestScale)
                                .put("currentAnimatorScale", ValueAnimator.getDurationScale())
                                .put("webFocused", web.hasFocus()).put("windowFocused", web.hasWindowFocus())
                                .put("focusedView", decor.findFocus()?.javaClass?.name ?: org.json.JSONObject.NULL)
                                .put("heights", org.json.JSONArray(heights.toList()))
                                .put("keyboardHeight", keyboard).put("keyboardThreshold", 80 * density)
                                .put("keyboardAboveThreshold", keyboard > 80 * density)
                                .put("webOrigin", webOrigin).put("webTop", top)
                                .put("webHeight", web.height).put("webBottom", top + web.height)
                                .put("windowHeight", windowHeight).put("currentWindowHeight", decor.height)
                        }
                    }
                    native.onSuccess { diagnostic.put("native", it) }
                        .onFailure { diagnostic.put("nativeCaptureError", it.toString()) }
                    runCatching {
                        rule.onNodeWithTag("floating_bar", useUnmergedTree = true)
                            .fetchSemanticsNode().boundsInWindow.top
                    }.onSuccess { barTop ->
                        diagnostic.put("barTop", barTop)
                        native.getOrNull()?.let { state ->
                            val delta = kotlin.math.abs(state.getInt("webBottom") - barTop)
                            diagnostic.put("webBottomBarDelta", delta).put("geometryWithinTolerance", delta <= 2f)
                        }
                    }.onFailure { diagnostic.put("barCaptureError", it.toString()) }
                    val details = diagnostic.toString(2)
                    val saveError = runCatching {
                        File(reports, "address-ime-handoff-failure.json").writeText(details)
                    }.exceptionOrNull()
                    throw AssertionError("IME handoff verification failed: $details", error).also {
                        if (saveError != null) it.addSuppressed(saveError)
                        handoffFailure = it
                    }
                } finally {
                    var cleanupFailure: Throwable? = null
                    fun cleanup(action: () -> Unit) {
                        try { action() } catch (error: Throwable) {
                            val previous = cleanupFailure
                            if (previous == null) cleanupFailure = error else previous.addSuppressed(error)
                        }
                    }
                    cleanup {
                        M0TestSupport.runOnMainSync {
                            decor.setWindowInsetsAnimationCallback(null)
                            web.clearFocus()
                            web.windowInsetsController?.hide(WindowInsets.Type.ime())
                        }
                    }
                    cleanup {
                        // Deleting an originally absent setting does not necessarily reset
                        // WindowManager's cached scale. Restore its numeric value first.
                        setAnimatorScale(originalScaleValue.toString())
                        rule.waitUntil(5_000L) {
                            M0TestSupport.runOnMainSyncReturn { ValueAnimator.getDurationScale() == originalScaleValue }
                        }
                    }
                    cleanup {
                        // Always attempt the original raw value, even if numeric restoration fails.
                        setAnimatorScale(originalScale)
                        rule.waitUntil(5_000L) {
                            android.provider.Settings.Global.getString(resolver, scaleKey) == originalScale &&
                                M0TestSupport.runOnMainSyncReturn { ValueAnimator.getDurationScale() == originalScaleValue }
                        }
                    }
                    cleanupFailure?.let { error ->
                        val original = handoffFailure
                        if (original == null) throw error else original.addSuppressed(error)
                    }
                }
                rule.waitUntil(10_000L) { keyboardHeight() == 0 }
                rule.awaitAddressControl("tabs_button")
                assertEquals(windowHeight, webTop() + M0TestSupport.runOnMainSyncReturn { web.height })
            } else {
                File(reports, "address-ime-handoff.txt").writeText("animated=false\npolicyCases=$policyCases\n")
            }
            // A dark compact pill over a bright page makes a stray opaque bottom band visible.
            M0TestSupport.evalJsBlocking(host, tabId, """
                document.body.style='margin:0;height:350vh;color:#fff;font-family:sans-serif';
                document.body.innerHTML='<div style="position:fixed;inset:0;background:linear-gradient(90deg,#237977,#3d6193 55%,#7f659e)">'+
                  '<div style="padding:12vw 7vw;background:#131c29;font-size:4vw">夜航日志 &nbsp; / &nbsp; 08'+
                  '<h1 style="margin:16vw 0 0;font-size:10vw">潮汐</h1></div>'+
                  '<div style="height:65vw;background:radial-gradient(circle at 73% 30%,#ffe2af 0 6%,transparent 6.5%),linear-gradient(164deg,#252f4a 51%,#426391 51% 63%,transparent 63%)"></div></div>';
            """.trimIndent())
            awaitDraw(web)
            // Exercise an immediate scroll while the address keyboard is still dismissing.
            val changes = mutableListOf<Int>()
            val observer = View.OnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
                if (bottom - top != oldBottom - oldTop) changes.add(bottom - top)
            }
            M0TestSupport.runOnMainSync { web.addOnLayoutChangeListener(observer) }
            try {
                click("address_bar")
                rule.waitUntil(15_000L) { keyboardHeight() > 80 * density }
                click("cancel_edit")
                M0TestSupport.runOnMainSync {
                    assertFalse("Cancel restored the old web input connection", web.hasFocus())
                }
                M0TestSupport.evalJsBlocking(host, tabId, "window.scrollTo(0,innerHeight)")
                rule.waitUntil(10_000L) {
                    keyboardHeight() == 0 && M0TestSupport.runOnMainSyncReturn { web.scrollY > 0 }
                }
                rule.runOnIdle {
                    assertTrue("address keyboard resized the document: $changes", changes.isEmpty())
                }
            } finally {
                M0TestSupport.runOnMainSync { web.removeOnLayoutChangeListener(observer) }
            }
            rule.waitUntil(10_000L) { rule.onAllNodesWithTag("tabs_button").fetchSemanticsNodes().isEmpty() }
            rule.waitForIdle()
            awaitDraw(web)
            val compactBar = bounds("address_capsule")
            assertTrue(compactBar.height < resting.height)
            frame("53-dark-compact") { image ->
                for (y in listOf(compactBar.center.y.toInt(), image.height - 1)) {
                    val left = image.getPixel(image.width / 40, y)
                    val right = image.getPixel(image.width * 39 / 40, y)
                    assertTrue("masked left edge at $y", Color.green(left) - Color.red(left) > 55)
                    assertTrue("masked right edge at $y", Color.blue(right) - Color.green(right) > 35)
                }
            }
            checkRaisedAddressEdit(web, ::keyboardHeight)
            return
        }
        val bar = bounds("address_capsule")
        val back = bounds("back")
        val tabs = bounds("tabs_button")
        val top = bounds("start_sections")
        val density = rule.activity.resources.displayMetrics.density
        val rtl = rule.activity.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
        if (rtl) assertTrue(tabs.right < bar.left && back.left > bar.right)
        else assertTrue(back.right < bar.left && tabs.left > bar.right)
        assertTrue(kotlin.math.abs(back.center.y - bar.center.y) < 2f)
        assertTrue(kotlin.math.abs(tabs.center.y - bar.center.y) < 2f)
        assertTrue(bar.width > back.width * 2.4f)
        assertTrue(back.height >= 48f * density - 1f && tabs.height >= 48f * density - 1f)
        rule.onNodeWithTag("voice_search").assertIsDisplayed()
        rule.onNodeWithTag("customize_start").assertIsDisplayed()
        prepareScrollableStartPage()
        val favorites = rule.onAllNodesWithTag("favorite_tile").fetchSemanticsNodes()
        assertTrue(favorites.size >= 4)
        val firstLine = favorites.first().boundsInRoot.top
        assertEquals(4, favorites.count { it.boundsInRoot.top == firstLine })
        rule.onNodeWithTag("start_content").performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 112f * density) }
        rule.waitForIdle()
        assertTrue(rule.onAllNodesWithTag("favorite_tile").fetchSemanticsNodes().first().boundsInRoot.top < firstLine)
        assertEquals(top, bounds("start_sections"))
        assertEquals(bar, bounds("address_capsule"))
        frame("23-scrolled") { checkBottomControls(it, bar, dark = false) }
        val address = bounds("address_bar")
        val menu = bounds("page_menu")
        val voice = bounds("voice_search")
        rule.onRoot().performTouchInput { down(address.center) }
        val held = try {
            rule.waitForIdle()
            assertEquals(address, bounds("address_bar"))
            assertEquals(menu, bounds("page_menu"))
            assertEquals(voice, bounds("voice_search"))
            frame("56-address-held")
            bounds("address_capsule")
        } finally { rule.onRoot().performTouchInput { cancel() } }
        assertTrue("pressed glass did not compress: $held vs $bar", held.width < bar.width)
        assertEquals(bar.center.x, held.center.x, 1f)
        assertEquals(bar.center.y, held.center.y, 1f)
        assertEquals(bar, bounds("address_capsule"))
        assertEquals(address, bounds("address_bar"))
        rule.onNodeWithTag("cancel_edit").assertDoesNotExist()
        frame("56-address-released")
        if (captureMotion) File(reports, "address-press.txt").writeText(
            "initialWidth=${bar.width}\nheldWidth=${held.width}\nrestoredWidth=${bounds("address_capsule").width}\n")
        val restingHint = bounds("start_search_hint")
        val geometry = StringBuilder("phase,ms,left,width,bottom,hintLeft,hintCenterY\n")
        val sampling = captureMotion && ValueAnimator.areAnimatorsEnabled()
        fun sampleEditor(tag: String, direction: String) {
            if (!sampling) return click(tag)
            rule.mainClock.autoAdvance = false
            try {
                var elapsed = 0
                var lastHint = bounds("start_search_hint")
                rule.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)
                for (ms in listOf(32, 48, 64, 80, 96, 112, 128, 160, 192, 224, 256, 288)) {
                    rule.mainClock.advanceTimeBy((ms - elapsed).toLong())
                    elapsed = ms
                    frame(direction + "-" + ms.toString().padStart(3, '0'))
                    val pill = bounds("address_capsule")
                    val hint = bounds("start_search_hint")
                    assertEquals(bar.bottom, pill.bottom, 1f)
                    assertEquals(pill.center.y, hint.center.y, 2f)
                    assertTrue(hint.left >= pill.left && hint.right < pill.right)
                    val change = if (rtl) lastHint.right - hint.right else hint.left - lastHint.left
                    val expected = if (tag == "address_bar") -change else change
                    assertTrue("$direction at $ms ms moved $change px", expected >= -2f)
                    lastHint = hint
                    geometry.appendLine("$direction,$ms,${pill.left},${pill.width},${pill.bottom},${hint.left},${hint.center.y}")
                }
            } finally {
                rule.mainClock.autoAdvance = true
            }
            rule.waitForIdle()
        }
        // Isolate the width transition from IME motion only while sampling. The dedicated
        // night run above verifies the live keyboard using its actual window insets.
        val window = rule.activity.window
        val flag = WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
        val setFlag = sampling && M0TestSupport.runOnMainSyncReturn { window.attributes.flags and flag == 0 }
        try {
            if (setFlag) {
                M0TestSupport.runOnMainSync { window.addFlags(flag) }
                rule.waitForIdle()
            }
            sampleEditor("address_bar", "33-focus")
            rule.awaitAddressControl("cancel_edit")
            rule.onNodeWithTag("address_bar").assertIsFocused()
            val expanded = bounds("address_capsule")
            assertTrue(expanded.width > bar.width)
            val hint = bounds("start_search_hint")
            assertTrue(if (rtl) expanded.right > bar.right else expanded.left < bar.left)
            assertEquals(15 * density, if (rtl) expanded.right - hint.right else hint.left - expanded.left, 1f)
            rule.onNodeWithTag("address_go").assertIsDisplayed()
            rule.onNodeWithTag("voice_search").assertDoesNotExist()
            assertTrue(expanded.top <= bar.top + 1f)
            rule.onNodeWithTag("back").assertDoesNotExist()
            rule.onNodeWithTag("tabs_button").assertDoesNotExist()
            frame("24-edit-start")
            sampleEditor("cancel_edit", "34-cancel")
            rule.awaitAddressControl("tabs_button")
            assertEquals(bar, bounds("address_capsule"))
            assertEquals(restingHint, bounds("start_search_hint"))
            rule.onNodeWithTag("address_go").assertDoesNotExist()
            rule.onNodeWithTag("voice_search").assertIsDisplayed()
            if (sampling) File(reports, "edit-geometry.csv").writeText(geometry.toString())
        } finally {
            if (setFlag) M0TestSupport.runOnMainSync { window.clearFlags(flag) }
        }
    }

    @Test
    fun shortAddressDragReboundsAndUpwardSwipeKeepsTheLiveTab() {
        // Resolve the kept release helper through its release-APK JVM entry point.
        val release = Class.forName("dev.m0browser.ui.SafariMotionKt").getDeclaredMethod(
            "overviewReleaseVelocity", java.lang.Float.TYPE, java.lang.Float.TYPE)
        fun velocity(progress: Float, speed: Float) = release.invoke(null, progress, speed) as Float
        for (invalid in listOf(Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY)) {
            assertEquals(0f, velocity(invalid, 2f), 0f)
            assertEquals(0f, velocity(.5f, invalid), 0f)
        }
        assertEquals("a release towards the page keeps its reverse velocity", -2f, velocity(.5f, -2f), 0f)
        assertEquals("a release towards the grid keeps its reverse velocity", 2f, velocity(.5f, 2f), 0f)
        assertEquals(0f, velocity(0f, -3f), 0f)
        assertEquals(3f, velocity(0f, 3f), 0f)
        assertEquals(0f, velocity(1f, 3f), 0f)
        assertEquals(-3f, velocity(1f, -3f), 0f)
        for (progress in listOf(-2f, 0f, .001f, .1f, .5f, .9f, .999f, 1f, 3f)) {
            for (speed in listOf(-Float.MAX_VALUE, -20f, -2f, 0f, 2f, 20f, Float.MAX_VALUE)) {
                val result = velocity(progress, speed)
                val position = progress.coerceIn(0f, 1f)
                val omega = kotlin.math.sqrt(465f)
                assertTrue("bounded release at $progress with $speed returned $result",
                    result.isFinite() && result in -5f..5f &&
                        result >= -omega * position - .0001f && result <= omega * (1f - position) + .0001f)
            }
        }
        val chromeClass = Class.forName("dev.m0browser.ui.OverviewChrome")
        val chrome = chromeClass.getField("INSTANCE").get(null)
        val geometry = chromeClass.getDeclaredMethod("geometry",
            java.lang.Float.TYPE, java.lang.Float.TYPE, java.lang.Float.TYPE)
        for (width in listOf(320f, 393f, 650f)) {
            for (compact in listOf(0f, .5f, 1f)) {
                var previousAlpha = -1f
                var previousScale = -1f
                var previousTranslation = 10f
                for (progress in listOf(0f, .1f, .25f, .5f, .75f, .9f, 1f)) {
                    val result = requireNotNull(geometry.invoke(chrome, width, progress, compact))
                    fun property(name: String) = result.javaClass.getMethod(name).invoke(result) as Float
                    val alpha = property("getSideAlpha")
                    val scale = property("getSideScale")
                    val translation = property("getSideTranslationY")
                    val label = "side circles width=$width compact=$compact progress=$progress"
                    assertTrue("$label finite shared appearance", alpha.isFinite() && scale.isFinite() && translation.isFinite())
                    assertTrue("$label opacity", alpha in 0f..1f && alpha >= previousAlpha - .0001f)
                    assertTrue("$label scale", scale in .6599f..1.0001f && scale >= previousScale - .0001f)
                    assertTrue("$label translation", translation in 0f..9.0001f && translation <= previousTranslation + .0001f)
                    if (compact == 0f || progress == 1f) {
                        assertEquals(label, 1f, alpha, .0001f)
                        assertEquals(label, 1f, scale, .0001f)
                        assertEquals(label, 0f, translation, .0001f)
                    }
                    if (compact == 1f && progress == 0f) {
                        assertEquals(label, 0f, alpha, .0001f)
                        assertEquals(label, .66f, scale, .0001f)
                        assertEquals(label, 9f, translation, .0001f)
                    }
                    previousAlpha = alpha
                    previousScale = scale
                    previousTranslation = translation
                }
            }
        }
        val url = TestPages.BASE + "p9716.html"
        visit(url)
        rule.awaitAddressControl("tabs_button")
        val view = M0TestSupport.runOnMainSyncReturn { requireNotNull(host.getViewInstance(tabId)?.webView) }
        val origin = rule.onNodeWithTag("address_bar").fetchSemanticsNode().boundsInRoot.center
        val density = rule.activity.resources.displayMetrics.density
        rule.onRoot().performTouchInput { swipe(origin, origin - Offset(0f, 40f * density), durationMillis = 500L) }
        rule.waitForIdle()
        rule.onNodeWithTag("tab_overview").assertDoesNotExist()
        rule.onNodeWithTag("address_go").assertDoesNotExist()
        assertEquals(origin, rule.onNodeWithTag("address_bar").fetchSemanticsNode().boundsInRoot.center)
        rule.onRoot().performTouchInput {
            down(origin)
            moveTo(origin - Offset(0f, 31f * density), 80L)
            moveTo(origin - Offset(0f, 121f * density), 150L)
        }
        rule.waitForIdle()
        try {
            rule.onNodeWithTag("tab_overview").assertExists()
            assertTrue(M0TestSupport.runOnMainSyncReturn { view.isShown })
            rule.onNodeWithTag("close_tab_$tabId").assertDoesNotExist()
            rule.onNodeWithTag("tabs_button").assertDoesNotExist()
            frame("25-lifting")
        } finally { rule.onRoot().performTouchInput { up() } }
        rule.waitForIdle()
        rule.onNodeWithTag("tab_card_$tabId").assertIsDisplayed()
        assertFalse(M0TestSupport.runOnMainSyncReturn { view.isShown })
        frame("26-lifted")
        click("tabs_done")
        awaitPage(url)
        assertTrue(M0TestSupport.runOnMainSyncReturn { host.getViewInstance(tabId)?.webView === view })
    }

    @Test
    fun readingQueueSurvivesRecreationWithoutChangingFavorites() {
        val url = TestPages.BASE + "p9717.html"
        click("history")
        rule.onNodeWithTag("history").assertIsSelected()
        rule.onNodeWithTag("library_sheet").assertDoesNotExist()
        click("start_home")
        val bridge = M0TestSupport.app().getBrowserBridgeBlocking(timeoutMs = 10_000L)
        val before = bridge.listBookmarks("", null, 100u).items.map { it.id }
        visit(url)
        pageAction("save_reading")
        val store = M0TestSupport.context().getSharedPreferences("reading_list", android.content.Context.MODE_PRIVATE)
        val saved = org.json.JSONObject(requireNotNull(store.getString(url, null)))
        assertTrue(saved.getLong("added") > 0L)
        assertEquals(host.currentSnapshot().tabs.single { it.isSelected }.title.take(512), saved.getString("title"))
        assertEquals(before, bridge.listBookmarks("", null, 100u).items.map { it.id })
        pageAction("new_normal_button")
        val fresh = host.currentSnapshot().selectedTabId
        rule.activityRule.scenario.recreate()
        M0TestSupport.waitUntil("normal tab reattached") {
            rule.activity.isRealBridgeReadyForTest() && host.currentSnapshot().selectedTabId == fresh
        }
        click("reading")
        rule.onNodeWithTag("reading").assertIsSelected()
        rule.onNodeWithTag("reading_row").assertIsDisplayed()
        rule.onNodeWithTag("library_sheet").assertDoesNotExist()
        frame("27-reading")
        click("remove_reading")
        assertFalse(store.contains(url))
        rule.onNodeWithTag("reading_row").assertDoesNotExist()
        click("start_home")
        click("reading")
        rule.onNodeWithTag("reading_row").assertDoesNotExist()
        click("start_home")
        assertEquals(before, bridge.listBookmarks("", null, 100u).items.map { it.id })
    }

    @Test
    fun startCardCanBeClosedAndRestoredInSettings() {
        frame("70-home-compact")
        val density = rule.activity.resources.displayMetrics.density
        val customize = rule.onNodeWithTag("customize_start").fetchSemanticsNode().boundsInRoot
        val close = rule.onNodeWithTag("dismiss_intro").fetchSemanticsNode().boundsInRoot
        assertTrue(customize.height >= 48 * density - 1 && close.height >= 48 * density - 1)
        assertTrue(customize.right <= close.left || close.right <= customize.left)
        assertEquals(customize.center.y, close.center.y, 1f)
        click("customize_start")
        rule.onNodeWithText("自定起始页提示").assertIsDisplayed()
        rule.onNodeWithText("完成").performClick()
        rule.waitForIdle()
        click("dismiss_intro")
        rule.onNodeWithTag("start_intro").assertDoesNotExist()
        try {
            rule.activityRule.scenario.recreate()
            M0TestSupport.waitUntil("start after dismissing card") {
                rule.activity.isRealBridgeReadyForTest() && host.currentSnapshot().selectedTabId == tabId
            }
            rule.onNodeWithTag("start_intro").assertDoesNotExist()
            frame("28-personalized")
        } finally {
            pageAction("menu_edit_start")
            rule.onNodeWithText("自定起始页提示").performClick()
            rule.onNodeWithText("完成").performClick()
            rule.waitForIdle()
        }
        rule.onNodeWithTag("customize_start").assertIsDisplayed()
    }

    @Test
    fun privatePreviewAndSeparateSessionGroups() {
        fun secure() = M0TestSupport.runOnMainSyncReturn {
            rule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
        }
        fun profile() = M0TestSupport.runOnMainSyncReturn {
            requireNotNull(host.getSelectedViewInstance()?.profileName)
        }
        assertFalse(secure())
        click("tabs_button")
        rule.onNodeWithText("无痕").performClick()
        rule.waitForIdle()
        assertTrue(secure())
        rule.onNodeWithTag("start_preview_$tabId", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithText("普通 (", substring = true).performClick()
        rule.waitForIdle()
        assertFalse(secure())
        rule.onNodeWithText("无痕").performClick()
        rule.waitForIdle()
        assertTrue(secure())
        val supported = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        if (!supported) rule.onNodeWithTag("overview_add").assertIsNotEnabled()
        click("tabs_done")
        assertFalse(secure())
        if (!supported) return

        pageAction("new_private_button")
        val first = profile()
        assertTrue(secure())
        pageAction("menu_more")
        rule.onNodeWithTag("new_private_group").performScrollTo().performClick()
        rule.waitForIdle()
        val second = profile()
        assertNotEquals(first, second)
        val previous = requireNotNull(host.currentSnapshot().selectedTabId)
        visit(TestPages.BASE + "p9705.html", previous)
        click("page_menu")
        rule.onNodeWithTag("save_reading").assertDoesNotExist()
        click("menu_library")
        rule.onNodeWithTag("library_sheet").assertIsDisplayed()
        rule.onNodeWithTag("new_private_button").assertDoesNotExist()
        rule.onNodeWithText("阅读列表").performClick().assertIsSelected()
        rule.onNodeWithTag("remove_reading").assertDoesNotExist()
        rule.onNodeWithText("加入阅读列表").assertDoesNotExist()
        rule.onNodeWithText("完成").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("library_sheet").assertDoesNotExist()
        rule.onNodeWithTag("new_private_button").assertDoesNotExist()
        M0TestSupport.runOnMainSync { host.handleRendererGoneForTest(previous) }
        rule.onNodeWithText("重新打开").assertIsDisplayed()
        assertTrue(secure())
        pageAction("new_private_button")
        assertNotEquals(previous, host.currentSnapshot().selectedTabId)
        assertEquals(second, profile())
        pageAction("new_private_button")
        assertEquals(second, profile())
        val privateId = requireNotNull(host.currentSnapshot().selectedTabId)
        val privateUrl = TestPages.BASE + "p9731.html"
        visit(privateUrl, privateId)
        val privateView = M0TestSupport.runOnMainSyncReturn { requireNotNull(host.getViewInstance(privateId)?.webView) }
        awaitDraw(privateView)
        val privateSequence = host.currentSnapshot().tabs.single { it.tabId == privateId }.navSeq
        pageAction("new_normal_button")
        val normalId = requireNotNull(host.currentSnapshot().selectedTabId)
        val normalUrl = TestPages.BASE + "p9732.html"
        visit(normalUrl, normalId)
        val normalView = M0TestSupport.runOnMainSyncReturn { requireNotNull(host.getViewInstance(normalId)?.webView) }
        val normalSequence = host.currentSnapshot().tabs.single { it.tabId == normalId }.navSeq
        assertFalse(secure())
        click("tabs_button")
        rule.onNodeWithText("无痕").performClick()
        rule.waitForIdle()
        assertTrue(secure())
        rule.onNodeWithTag("tab_grid").performScrollToNode(hasTestTag("tab_card_$privateId"))
        val card = rule.onNodeWithTag("tab_card_$privateId").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val point = card.center
        val radius = card.width * .15f
        for (cancelled in listOf(true, false)) {
            touchPair(point, radius, start = true)
            touchPair(point, radius * 2.6f)
            // A private preview suppresses capture and selection until release.
            assertTrue(secure())
            assertEquals(normalId, host.currentSnapshot().selectedTabId)
            assertEquals(privateSequence, host.currentSnapshot().tabs.single { it.tabId == privateId }.navSeq)
            val sample = overviewChromeFrame()
            assertOverviewChromeFrame(sample, "private preview")
            assertTrue("expected a spread in progress", sample.browse.progress > 0f && sample.browse.progress < 1f)
            assertEquals(0f, sample.browse.contentAlpha, .001f)
            M0TestSupport.runOnMainSync {
                assertFalse(normalView.isShown)
                assertFalse(privateView.isShown)
            }
            releasePair(cancelled)
            if (cancelled) {
                val restored = rule.onNodeWithTag("tab_card_$privateId").assertIsDisplayed()
                    .fetchSemanticsNode().boundsInRoot
                assertEquals(card.left, restored.left, 1f)
                assertEquals(card.top, restored.top, 1f)
                assertEquals(card.right, restored.right, 1f)
                assertEquals(card.bottom, restored.bottom, 1f)
                assertEquals(normalId, host.currentSnapshot().selectedTabId)
                assertEquals(normalSequence, host.currentSnapshot().tabs.single { it.tabId == normalId }.navSeq)
                assertTrue(M0TestSupport.runOnMainSyncReturn { host.getViewInstance(normalId)?.webView === normalView })
                assertTrue(secure())
            }
        }
        awaitPage(privateUrl, privateId)
        assertEquals(privateSequence, host.currentSnapshot().tabs.single { it.tabId == privateId }.navSeq)
        assertTrue(M0TestSupport.runOnMainSyncReturn { host.getViewInstance(privateId)?.webView === privateView })
        assertTrue(secure())
        click("tabs_button")
        rule.onNodeWithText("普通 (", substring = true).performClick()
        rule.waitForIdle()
        assertTrue(secure())
        rule.onNodeWithTag("tab_grid").performScrollToNode(hasTestTag("tab_card_$normalId"))
        val normalCard = rule.onNodeWithTag("tab_card_$normalId").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        touchPair(normalCard.center, normalCard.width * .15f, start = true)
        touchPair(normalCard.center, normalCard.width * .39f)
        assertTrue(secure())
        assertEquals(privateId, host.currentSnapshot().selectedTabId)
        assertEquals(normalSequence, host.currentSnapshot().tabs.single { it.tabId == normalId }.navSeq)
        M0TestSupport.runOnMainSync {
            assertFalse(privateView.isShown)
            assertFalse(normalView.isShown)
        }
        releasePair()
        awaitPage(normalUrl, normalId)
        assertEquals(normalSequence, host.currentSnapshot().tabs.single { it.tabId == normalId }.navSeq)
        assertTrue(M0TestSupport.runOnMainSyncReturn { host.getViewInstance(normalId)?.webView === normalView })
        assertTrue(M0TestSupport.runOnMainSyncReturn { host.getViewInstance(privateId)?.webView === privateView })
        assertFalse(secure())
    }
}
