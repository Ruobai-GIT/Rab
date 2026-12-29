package dev.m0browser.test

import android.accessibilityservice.AccessibilityServiceInfo
import android.os.Bundle
import android.view.KeyCharacterMap
import android.view.accessibility.AccessibilityNodeInfo
import android.view.autofill.AutofillManager
import android.webkit.WebResourceResponse
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.m0browser.MainActivity
import dev.m0browser.browser.TestPages
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EmulatorAutofillTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val host get() = rule.activity.hostForTest()
    private fun <T> main(body: () -> T) = M0TestSupport.runOnMainSyncReturn(body)

    @Test fun systemRecognizesWebLoginAndOffersSaveOnSubmit() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("autofillFixture") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ui = instrumentation.uiAutomation
        val previous = requireNotNull(ui.serviceInfo)
        M0TestSupport.waitUntil("synthetic autofill provider ready", 30_000L) {
            main { rule.activity.isRealBridgeReadyForTest() && rule.activity.hasWindowFocus() &&
                rule.activity.getSystemService(AutofillManager::class.java)?.isEnabled == true }
        }
        val tab = main { host.openTab(0) }
        val initialVault = main { host.vaultEnabled }
        main { host.setVaultEnabled(false) }
        try {
            ui.serviceInfo = requireNotNull(ui.serviceInfo).apply {
                flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            }
            // Only this local fixture ever receives synthetic input. An empty form
            // action target outside the test origin would invalidate this exercise.
            val user = "testuser"
            val password = "syntheticinput"
            val html = """<!doctype html><meta name="viewport" content="width=device-width, initial-scale=1">
                <style>body{margin:0;padding-top:10vw}input,button{display:block;width:80vw;height:14vw;
                margin:0 auto 6vw;box-sizing:border-box;font-size:18px}</style>
                <form method="post" action="p9882.html">
                <input id="username" name="username" autocomplete="username" required minlength="${user.length}">
                <input id="password" name="password" type="password" autocomplete="current-password" required minlength="${password.length}">
                <button type="submit">Sign in</button></form>"""
            TestPages.setTestResponseOverrideForInstrumentation { path ->
                if (path.trimStart('/') == "rab-form.html") WebResourceResponse("text/html", "UTF-8", html.byteInputStream()) else null
            }
            M0TestSupport.loadUrlBlocking(host, tab, TestPages.BASE + "rab-form.html")
            val web = main { requireNotNull(host.getViewInstance(tab)).webView }
            M0TestSupport.waitUntil("committed form") {
                rule.waitForIdle()
                main { web.isShown && web.isImportantForAutofill && web.width > 0 && host.currentSnapshot().tabs.any {
                    it.tabId == tab && !it.loading && it.confirmedUrl == TestPages.BASE + "rab-form.html"
                } }
            }
            M0TestSupport.awaitDraw(web)
            fun tap(y: Float) {
                val point = main {
                    val xy = IntArray(2)
                    web.getLocationInWindow(xy)
                    Offset(xy[0] + web.width * .5f, xy[1] + web.width * y)
                }
                rule.onRoot().performTouchInput { click(point) }
            }
            fun windows() = ui.windows.mapNotNull { it.root }
            // The system suggestion popup can own the physical keyboard focus.
            // Send the synthetic keystrokes to the local WebView's editor and
            // wait for HTML constraint validation, without reading field values.
            fun typeFixture(text: String) {
                val keys = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
                val events = requireNotNull(keys.getEvents(text.toCharArray()))
                main {
                    check(web.url == TestPages.BASE + "rab-form.html" && web.isShown && web.hasFocus())
                    for (event in events) web.dispatchKeyEvent(event)
                }
                M0TestSupport.waitForJsTrue(host, tab,
                    "document.activeElement.matches('input:valid')", "completed local test field")
            }
            tap(.17f)
            M0TestSupport.waitForJsTrue(host, tab, "document.activeElement.id === 'username'", "focused synthetic account")
            M0TestSupport.waitUntil("system autofill suggestion for local form", 15_000L) {
                windows().any { root -> root.findAccessibilityNodeInfosByText("Rab synthetic account").any { it.isVisibleToUser } }
            }
            typeFixture(user)
            tap(.37f)
            M0TestSupport.waitForJsTrue(host, tab, "document.activeElement.id === 'password'", "focused synthetic password")
            typeFixture(password)
            instrumentation.waitForIdleSync()
            tap(.57f)
            M0TestSupport.waitUntil("local form submitted") { main { web.url == TestPages.BASE + "p9882.html" } }
            M0TestSupport.waitUntil("system password save dialog for test login", 15_000L) {
                windows().any { root ->
                    root.findAccessibilityNodeInfosByText("Rab synthetic login").isNotEmpty() &&
                        root.findAccessibilityNodeInfosByViewId("android:id/autofill_save_no").any {
                            it.isVisibleToUser && it.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        }
                }
            }
            M0TestSupport.waitUntil("save dialog dismissed") {
                windows().none { it.findAccessibilityNodeInfosByText("Rab synthetic login").isNotEmpty() }
            }
            assertTrue(main { host.currentSnapshot().selectedTabId == tab })
            instrumentation.sendStatus(0, Bundle().apply {
                putString("rabAutofill", "suggestion=true savePrompt=true declined=true")
            })
        } finally {
            main { host.setVaultEnabled(initialVault) }
            ui.serviceInfo = previous
            TestPages.setTestResponseOverrideForInstrumentation(null)
            main { host.closeTab(tab) }
        }
    }
}
