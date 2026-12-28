package dev.m0browser.test

import android.graphics.Bitmap
import android.graphics.Color
import android.view.WindowManager
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.m0browser.MainActivity
import dev.m0browser.browser.TestPages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class PageEdgeTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val host get() = rule.activity.hostForTest()

    @Test
    fun liftedTextAndRadioDoNotStreakThroughTheGlass() {
        M0TestSupport.waitUntil("browser ready", 30_000L) {
            rule.activity.isRealBridgeReadyForTest() && host.currentSnapshot().selectedTabId != null
        }
        val url = TestPages.BASE + "p9741.html"
        val tab = rule.runOnIdle { host.openTab(0, selectNew = true) }
        try {
            rule.runOnIdle { host.submitAddressInput(tab, url) }
            M0TestSupport.waitUntil("visible committed fixture", 25_000L) {
                rule.runOnIdle {
                    host.getViewInstance(tab)?.webView?.isShown == true && host.currentSnapshot().tabs.any {
                        it.tabId == tab && it.isSelected && it.confirmedUrl == url && !it.loading
                    }
                }
            }
            val view = rule.runOnIdle { requireNotNull(host.getViewInstance(tab)).webView }
            val height = rule.runOnIdle { view.height }
            // Cut the viewport through the middle of the last row of a settings drawer.
            // A real radio and text exercise the partial glyphs in both color schemes.
            M0TestSupport.evalJsBlocking(host, tab, """
                document.body.style='margin:0;background:#fff;color:#232426;font:5vw/7vw sans-serif';
                document.body.innerHTML='<div style="position:fixed;top:0;left:0;bottom:0;width:14vw;background:#165c72"></div>'+
                    '<div style="position:fixed;left:30vw;bottom:24vw">主题</div>'+
                    '<div style="position:fixed;left:30vw;bottom:10vw">○　深色</div>'+
                    '<div style="position:fixed;left:30vw;bottom:-3.5vw;display:flex;align-items:center">'+
                    '<input type="radio" checked style="width:5vw;height:5vw;margin:0 3vw 0 0">系统默认值</div>';
            """.trimIndent())
            M0TestSupport.awaitDraw(view)
            rule.onNodeWithTag("page_menu").performClick()
            rule.onNodeWithTag("toggle_page_bottom").performScrollTo().performClick()
            rule.waitForIdle()
            val bar = rule.onNodeWithTag("floating_bar", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val rootTop = rule.onRoot().fetchSemanticsNode().boundsInWindow.top.roundToInt()
            val bottom = rule.runOnIdle {
                val location = IntArray(2)
                view.getLocationInWindow(location)
                assertEquals(height, view.height)
                location[1] + height - rootTop
            }
            assertEquals(bar.top, bottom.toFloat(), 2f)
            inspectEdge(bottom, "light")
            // Change the live WebView while raised. A cached copy of the day page must not survive.
            M0TestSupport.evalJsBlocking(host, tab, "document.body.style.background='#141e2b';document.body.style.color='#fff'")
            M0TestSupport.awaitDraw(view)
            inspectEdge(bottom, "dark")
            // News pages can end halfway through a photo card. None of the
            // old vertical median samples is free of image detail in this case.
            M0TestSupport.evalJsBlocking(host, tab, """
                document.body.style='margin:0;background:#603a28';
                document.body.innerHTML='<div style="position:fixed;bottom:0;left:3vw;right:3vw;height:34vw;'+
                    'background:white;border-radius:2vw 2vw 0 0"><div style="position:absolute;bottom:0;left:4vw;'+
                    'width:45vw;height:24vw;background:repeating-linear-gradient(90deg,#324053 0 3vw,'+
                    '#fac386 3vw 6vw,#244c87 6vw 9vw,#edd5bc 9vw 13vw)"></div></div>';
            """.trimIndent())
            M0TestSupport.awaitDraw(view)
            inspectEdge(bottom, "news")
        } finally {
            rule.runOnIdle { host.closeTab(tab) }
        }
    }

    private fun inspectEdge(bottom: Int, theme: String) {
        rule.runOnIdle {
            check(rule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0)
            check(host.currentSnapshot().tabs.none { it.mode == 1u })
        }
        val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
        try {
            if (InstrumentationRegistry.getArguments().getString("captureMotion") == "true") {
                val reports = File(M0TestSupport.context().getExternalFilesDir(null), "m0-reports").apply { mkdirs() }
                File(reports, "motion-60-footer-$theme.png").outputStream().use {
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
            // Sample the exposed page under the controls, clear of the glass and its shadows.
            val xRange = if (theme == "news") bitmap.width / 100 until bitmap.width * 99 / 100
                else bitmap.width / 4 until 3 * bitmap.width / 4
            fun contrast(y: Int) = xRange.maxOf { x ->
                abs(Color.green(bitmap.getPixel(x, y)) - Color.green(bitmap.getPixel(x - 1, y)))
            }
            val source = contrast(bottom - 1)
            val y = bitmap.height - 6
            val edge = contrast(y)
            assertTrue("$theme fixture must cut through glyphs (contrast=$source)", source > 60)
            assertTrue("$theme streaks at the navigation edge (contrast=$edge)", edge < 12)
            // A soft streak can pass the adjacent-pixel check while remaining
            // visible across the full height of the exposed navigation inset.
            val background = bitmap.getPixel(bitmap.width * 4 / 5, if (theme == "news") y else bottom - 12)
            val tint = xRange.maxOf { x ->
                val pixel = bitmap.getPixel(x, y)
                maxOf(abs(Color.red(pixel) - Color.red(background)),
                    abs(Color.green(pixel) - Color.green(background)),
                    abs(Color.blue(pixel) - Color.blue(background)))
            }
            assertTrue("$theme glyph tint under controls (maximum channel deviation=$tint)", tint <= 2)
            if (theme == "news") {
                assertTrue("expected a soft backdrop sampled from the card", Color.red(background) in 140..245)
                return
            }
            // The panel starts at 14vw. Sample both sides close enough to catch a
            // blurred boundary, and the outer ends where a scroll thumb may appear.
            for (percent in listOf(2, 12, 16, 98)) {
                val x = bitmap.width * percent / 100
                assertEquals("$theme panel color at $percent%", bitmap.getPixel(x, bottom - 12), bitmap.getPixel(x, y))
            }
            val side = bitmap.getPixel(bitmap.width / 25, y)
            assertTrue("missing colored side strip", Color.blue(side) - Color.red(side) > 70)
            val fill = Color.green(bitmap.getPixel(bitmap.width * 4 / 5, y))
            assertTrue("$theme background not carried through ($fill)", if (theme == "light") fill > 235 else fill in 18..48)
        } finally {
            bitmap.recycle()
        }
    }
}
