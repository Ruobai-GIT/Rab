package dev.m0browser.test

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.webkit.WebViewFeature
import dev.m0browser.MainActivity
import dev.m0browser.browser.TestPages
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val SETTINGS = TestPages.BASE + "p9911.html"
private const val MORE = TestPages.BASE + "p9912.html?section=more"

/** Local HTTPS reproduction of a settings drawer that opens More in another window. */
@RunWith(AndroidJUnit4::class)
class WindowLinkTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val host get() = rule.activity.hostForTest()
    private lateinit var id: String
    private fun <T> main(block: () -> T): T = M0TestSupport.runOnMainSyncReturn(block)

    private fun start(mode: Int = 0) {
        M0TestSupport.waitUntil("browser resumed", 30_000L) {
            main { rule.activity.isRealBridgeReadyForTest() && rule.activity.hasWindowFocus() }
        }
        id = main { host.openTab(mode, true, initialInput = SETTINGS) }
        loaded(SETTINGS)
    }

    @After fun cleanup() {
        if (::id.isInitialized) main { host.closeTab(id) }
    }

    private fun loaded(target: String) {
        M0TestSupport.waitUntil("selected tab has committed $target", 18_000L) {
            rule.waitForIdle()
            main {
                val page = host.getViewInstance(id)
                page != null && page.webView.isShown && page.webView.hasWindowFocus() && page.lastTopUrl == target &&
                    page.webView.url == target && host.currentSnapshot().tabs.any {
                        it.tabId == id && it.isSelected && !it.loading && it.confirmedUrl == target
                    }
            }
        }
    }

    private fun tapMore(script: Boolean) {
        val web = main { requireNotNull(host.getViewInstance(id)).webView }
        val action = if (script) "go.onclick = function(){ window.open('$MORE', '_blank'); };"
            else "go.href = '$MORE'; go.target = '_blank';"
        M0TestSupport.evalJsBlocking(host, id, """
            document.body.innerHTML = '<a id="go" style="display:block;position:fixed;left:0;top:0;width:100%;height:100%;font:5vw sans-serif">更多</a>';
            var go = document.getElementById('go'); $action
        """.trimIndent())
        M0TestSupport.awaitDraw(web)
        // Chromium has prepared the new link. Wait for its next actual draw
        // before sending one tap, including on a newly created private view.
        val drawn = CountDownLatch(1)
        main {
            web.viewTreeObserver.registerFrameCommitCallback { drawn.countDown() }
            web.invalidate()
        }
        assertTrue("Window link drawn", drawn.await(10, TimeUnit.SECONDS))
        rule.waitForIdle()
        main {
            check(web.isShown && web.hasWindowFocus() && web === host.getViewInstance(id)?.webView)
            // Keep both events in one main-thread turn so a busy emulator
            // cannot stretch a 65 ms tap into a long press.
            val up = SystemClock.uptimeMillis()
            val down = up - 65L
            fun send(eventType: Int, at: Long) {
                val event = MotionEvent.obtain(down, at, eventType, web.width * .5f, web.height * .35f, 0)
                try {
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    assertTrue(web.dispatchTouchEvent(event))
                } finally { event.recycle() }
            }
            send(MotionEvent.ACTION_DOWN, down)
            send(MotionEvent.ACTION_UP, up)
        }
    }

    @Test fun moreLinkAndScriptOpenInTheSameTabAndBackReturnsToSettings() {
        start()
        val tabs = host.currentSnapshot().tabs.map { it.tabId }
        for (script in listOf(false, true)) {
            tapMore(script)
            loaded(MORE)
            assertEquals(tabs, host.currentSnapshot().tabs.map { it.tabId })
            rule.onNodeWithTag("page_feedback").assertDoesNotExist()
            assertTrue(main { host.goBackSelected() })
            loaded(SETTINGS)
        }
    }

    @Test fun settingsDrawerCanChangeItsFragmentBeforeOpeningMore() {
        start()
        M0TestSupport.evalJsBlocking(host, id, "history.replaceState(null, '', '#settings')")
        tapMore(script = true)
        loaded(MORE)
    }

    @Test fun unsolicitedScriptDoesNotReplaceTheSelectedPageOrCreateATab() {
        start()
        val before = host.currentSnapshot().tabs.map { it.tabId }
        val binding = main { requireNotNull(host.getViewInstance(id)).binding }
        M0TestSupport.evalJsBlocking(host, id, """
            setTimeout(function(){ window.open('$MORE', '_blank');
                setTimeout(function(){ window.probeFinished = true; }, 350); }, 40);
        """.trimIndent())
        M0TestSupport.waitForJsTrue(host, id, "window.probeFinished === true", "unsolicited popup stayed blocked")
        loaded(SETTINGS)
        assertEquals(before, host.currentSnapshot().tabs.map { it.tabId })
        assertEquals(binding, main { host.getViewInstance(id)?.binding })
        rule.onNodeWithTag("page_feedback").assertDoesNotExist()
    }

    @Test fun aPrivateLinkRetainsItsOriginalProfile() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return
        start(1)
        val profile = main { requireNotNull(host.getViewInstance(id)?.profileName) }
        M0TestSupport.evalJsBlocking(host, id, "sessionStorage.setItem('rab-phase', 'settings')")
        tapMore(script = true)
        loaded(MORE)
        assertEquals(profile, main { host.getViewInstance(id)?.profileName })
        M0TestSupport.waitForJsTrue(host, id, "sessionStorage.getItem('rab-phase') === 'settings'", "same private session")
    }
}
