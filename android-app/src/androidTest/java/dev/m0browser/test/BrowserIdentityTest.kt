package dev.m0browser.test

import android.graphics.Bitmap
import android.os.Bundle
import android.os.Process
import android.util.Base64
import android.view.WindowManager
import android.webkit.WebSettings
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import dev.m0browser.MainActivity
import dev.m0browser.browser.BrowserIdentity
import dev.m0browser.browser.BrowserPreset
import dev.m0browser.browser.TestPages
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors

/** Reflect the actual request header into the document, using base64 rather than HTML
 * interpolation of client input. The page behaves like a responsive phone-first site. */
private class IdentityOrigin : Closeable {
    private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    private val workers = Executors.newCachedThreadPool()
    val url = "http://127.0.0.1:${server.localPort}/responsive"

    init {
        workers.submit {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                // A canceled navigation can reset this connection mid-response.
                workers.submit {
                    socket.use {
                        it.soTimeout = 5000
                        val input = it.getInputStream().bufferedReader(Charsets.US_ASCII)
                        var ua = ""
                        while (true) {
                            val line = input.readLine()?.takeIf { line -> line.isNotEmpty() } ?: break
                            if (line.startsWith("User-Agent:", ignoreCase = true)) ua = line.substringAfter(':').trim()
                        }
                        val agent = Base64.encodeToString(ua.toByteArray(), Base64.NO_WRAP)
                        val html = """<!doctype html><html lang="zh"><head><meta charset="utf-8">
                            <meta name="viewport" content="width=device-width,initial-scale=1">
                            <title>Rab · 浏览布局</title><style>
                            body{margin:0;background:#f3f6fa;color:#133047;font:18px sans-serif}
                            header{background:#153e57;color:white;padding:25px;font-weight:bold}
                            main{display:grid;gap:16px;padding:22px}article{padding:22px;border-radius:18px;background:white}
                            article b{display:block;color:#297678;margin-bottom:10px}p{overflow-wrap:anywhere;line-height:1.5}
                            @media(min-width:900px){main{grid-template-columns:1fr 1fr}}</style></head>
                            <body data-agent="$agent"><header>Rab &nbsp; / &nbsp; 浏览布局</header><main>
                            <article><b>页面宽度</b><h1 id="width"></h1>CSS 像素</article>
                            <article><b>网页收到的浏览器标识</b><p id="ua"></p></article></main>
                            <script>document.querySelector('#ua').textContent = atob(document.body.dataset.agent);
                            function measure(){document.querySelector('#width').textContent=document.documentElement.clientWidth}
                            measure(); addEventListener('resize', measure);</script></body></html>""".toByteArray()
                        val headers = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                            "Cache-Control: no-store\r\nContent-Length: ${html.size}\r\nConnection: close\r\n\r\n"
                        it.getOutputStream().apply { write(headers.toByteArray()); write(html) }
                    }
                }
            }
        }
    }

    override fun close() {
        server.close()
        workers.shutdownNow()
    }
}

@RunWith(AndroidJUnit4::class)
class BrowserIdentityTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val host get() = rule.activity.hostForTest()
    private val context get() = M0TestSupport.context()
    private val initial = BrowserIdentity.load(context)
    private val tabs = mutableListOf<String>()
    private val origin = IdentityOrigin()
    private fun <T> main(block: () -> T): T = M0TestSupport.runOnMainSyncReturn(block)

    @Before fun start() {
        M0TestSupport.waitUntil("ready for identity controls", 30_000) {
            main { rule.activity.isRealBridgeReadyForTest() && host.currentSnapshot().selectedTabId != null }
        }
        newTab()
        if (initial.desktop) pageAction("desktop_mode")
        if (initial.preset != BrowserPreset.DEFAULT) choose(BrowserPreset.DEFAULT)
    }

    @After fun cleanup() {
        initial.save(context)
        main { tabs.asReversed().forEach { host.closeTab(it) } }
        origin.close()
    }

    private fun newTab() {
        tabs += main { host.openTab(0) }
        rule.waitForIdle()
    }

    private fun pageAction(tag: String) {
        rule.onNodeWithTag("page_menu").performClick()
        val saved = BrowserIdentity.load(context)
        val desktop = rule.onNodeWithTag("desktop_mode").assertTextContains("电脑模式")
        if (saved.desktop) desktop.assertIsOn() else desktop.assertIsOff()
        if (tag == "browser_identity") {
            rule.onNodeWithTag("menu_more").performScrollTo().performClick()
            rule.onNodeWithTag(tag).assertTextContains("浏览器标识").assertTextContains(saved.effectiveLabel)
        }
        rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().performClick()
        rule.waitForIdle()
    }

    private fun choose(preset: BrowserPreset) {
        pageAction("browser_identity")
        rule.onNodeWithTag("identity_${BrowserIdentity.load(context).preset.ordinal}").assertIsSelected()
        rule.onNodeWithTag("identity_${preset.ordinal}").performScrollTo().assertIsDisplayed()
            .assertTextEquals(preset.label).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("identity_panel").assertDoesNotExist()
        assertEquals(preset, BrowserIdentity.load(context).preset)
    }

    private fun capture(tag: String, name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureMotion") != "true") return
        main {
            check(rule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0)
            check(host.currentSnapshot().tabs.none { it.mode == 1u })
        }
        val image = rule.onNodeWithTag(tag).captureToImage().asAndroidBitmap()
        val reports = File(context.getExternalFilesDir(null), "m0-reports").apply { mkdirs() }
        File(reports, "identity-$name.png").outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    private fun awaitPage(marker: String, desktop: Boolean = false): String {
        val id = tabs.last()
        val expected = main { requireNotNull(host.getViewInstance(id)).webView.settings.userAgentString }
        assertTrue("expected $marker in $expected", expected.contains(marker))
        // A settings change updates the UA on the old document before reload commits.
        // Only the new response may satisfy both the request and the DOM checks.
        val expression = "document.readyState === 'complete' && document.body.dataset.agent && " +
            "atob(document.body.dataset.agent) === navigator.userAgent && navigator.userAgent === ${JSONObject.quote(expected)} && " +
            "matchMedia('(min-width:900px)').matches === $desktop"
        M0TestSupport.waitForJsTrue(host, id, expression, "wire UA, JS and viewport for $marker")
        M0TestSupport.waitUntil("page committed after changing identity") {
            rule.waitForIdle()
            main {
                val tab = host.currentSnapshot().tabs.single { it.isSelected }
                tab.tabId == id && !tab.loading && tab.confirmedUrl == origin.url
            }
        }
        val agent = M0TestSupport.decodeJsStringLiteral(requireNotNull(M0TestSupport.evalJsBlocking(host, id, "navigator.userAgent")))
        val width = M0TestSupport.evalJsBlocking(host, id, "document.documentElement.clientWidth")
        val view = main { requireNotNull(host.getViewInstance(id)).webView }
        main {
            assertEquals(agent, view.settings.userAgentString)
            assertEquals(desktop, view.settings.useWideViewPort)
            assertEquals(desktop, view.settings.loadWithOverviewMode)
        }
        M0TestSupport.awaitDraw(view)
        val result = Bundle().apply {
            putString("identityMeasurement", "matchedRequestHeader=true marker=$marker desktop=$desktop width=$width")
        }
        InstrumentationRegistry.getInstrumentation().sendStatus(0, result)
        return agent
    }

    @Test fun nineChoicesReachRequestHeadersAndJavascript() {
        M0TestSupport.loadUrlBlocking(host, tabs.last(), origin.url)
        val original = main { WebSettings.getDefaultUserAgent(context) }
        assertEquals(original, awaitPage(original))
        pageAction("browser_identity")
        rule.onNodeWithTag("identity_0").assertIsSelected()
        capture("identity_panel", "picker")
        rule.onNodeWithTag("identity_close").performClick()
        rule.waitForIdle()
        assertEquals(BrowserIdentity(), BrowserIdentity.load(context))
        val expected = listOf("默认", "Android (手机)", "Android (平板)", "Windows (Chrome)", "Windows (IE 11)",
            "macOS", "iPhone", "iPad", "塞班 (Symbian)")
        assertEquals(expected, BrowserPreset.entries.map { it.label })
        val signatures = listOf("K) AppleWebKit", "K) AppleWebKit", "Windows NT", "Trident/7.0", "Macintosh", "iPhone", "iPad", "SymbianOS")
        BrowserPreset.entries.drop(1).forEachIndexed { index, option ->
            choose(option)
            val ua = awaitPage(signatures[index])
            if (option == BrowserPreset.ANDROID_PHONE) assertTrue(ua.contains("Mobile Safari"))
            if (option == BrowserPreset.ANDROID_TABLET) assertFalse(ua.contains("Mobile Safari"))
            if (option == BrowserPreset.WINDOWS_CHROME) assertTrue(ua.contains("Chrome/"))
        }
        choose(BrowserPreset.DEFAULT)
        assertEquals(original, awaitPage(original))
    }

    @Test fun desktopWidensResponsivePagesAndRestoresMobileAfterNewTab() {
        choose(BrowserPreset.IPHONE)
        M0TestSupport.loadUrlBlocking(host, tabs.last(), origin.url)
        val phone = awaitPage("iPhone")
        capture("document_viewport", "phone")
        pageAction("desktop_mode")
        val pc = awaitPage("Windows NT", desktop = true)
        assertTrue(pc.contains("Chrome/"))
        assertEquals(BrowserIdentity(BrowserPreset.IPHONE, desktop = true), BrowserIdentity.load(context))
        capture("document_viewport", "desktop")
        newTab()
        M0TestSupport.loadUrlBlocking(host, tabs.last(), origin.url)
        assertEquals(pc, awaitPage("Windows NT", desktop = true))
        pageAction("desktop_mode")
        assertEquals(phone, awaitPage("iPhone"))
        M0TestSupport.waitForJsTrue(host, tabs.last(),
            "document.querySelector('meta[name=viewport]').content.includes('width=device-width')", "restored viewport")
        choose(BrowserPreset.MACOS)
        val mac = awaitPage("Macintosh")
        pageAction("desktop_mode")
        assertEquals(mac, awaitPage("Macintosh", desktop = true))
        pageAction("desktop_mode")
        assertEquals(mac, awaitPage("Macintosh"))
        choose(BrowserPreset.DEFAULT)
        awaitPage(main { WebSettings.getDefaultUserAgent(context) })
    }

    @Test fun desktopAndMobileReflowTheBackgroundDocumentWithoutLosingItsDraft() {
        val draftTab = tabs.last()
        val original = main { WebSettings.getDefaultUserAgent(context) }
        M0TestSupport.loadUrlBlocking(host, draftTab, origin.url)
        awaitPage(original)
        val binding = main { requireNotNull(host.getViewInstance(draftTab)).binding }
        val siteViewport = "width=device-width,initial-scale=1.0,viewport-fit=cover"
        M0TestSupport.evalJsBlocking(host, draftTab, """
            (function() {
                document.querySelector('meta[name=viewport]').content = '$siteViewport';
                var field = document.createElement('input');
                field.id = 'draft';
                field.value = '未提交的表单';
                document.body.appendChild(field);
            })();
        """.trimIndent())
        fun select(id: String) {
            main { host.selectTab(id) }
            rule.waitForIdle()
            M0TestSupport.waitUntil("selected WebView is visible") {
                main { host.currentSnapshot().selectedTabId == id && host.getViewInstance(id)?.webView?.isShown == true }
            }
        }
        fun checkDraft(desktop: Boolean) {
            select(draftTab)
            val expected = if (desktop) "width=1024, user-scalable=yes" else siteViewport
            M0TestSupport.waitForJsTrue(host, draftTab,
                "document.querySelector('#draft').value === '未提交的表单' && " +
                    "matchMedia('(min-width:900px)').matches === $desktop && " +
                    "document.querySelector('meta[name=viewport]').content === '$expected'",
                "background form, page width and viewport after desktop=$desktop")
            assertEquals(binding, main { host.getViewInstance(draftTab)?.binding })
            val width = M0TestSupport.evalJsBlocking(host, draftTab, "document.documentElement.clientWidth")
            InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
                putString("identityMeasurement", "backgroundDraftPreserved=true desktop=$desktop width=$width")
            })
        }
        newTab()
        val controlsTab = tabs.last()
        M0TestSupport.loadUrlBlocking(host, controlsTab, origin.url)
        awaitPage(original)
        pageAction("desktop_mode")
        awaitPage("Windows NT", desktop = true)
        checkDraft(true)
        select(controlsTab)
        pageAction("desktop_mode")
        awaitPage(original)
        checkDraft(false)
    }

    @Test fun desktopOverridesOnlyMobilePresetsAndRestoresProviderHints() {
        main {
            val view = requireNotNull(host.getViewInstance(tabs.last())).webView
            val settings = view.settings
            val original = settings.userAgentString
            val hints = WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)
            val before = if (hints) WebSettingsCompat.getUserAgentMetadata(settings) else null
            assertTrue(BrowserIdentity(BrowserPreset.IPAD, true).applyTo(view))
            assertFalse(BrowserIdentity(BrowserPreset.IPHONE, true).applyTo(view))
            assertTrue(settings.userAgentString.contains("Windows NT"))
            if (hints) assertEquals("Windows", WebSettingsCompat.getUserAgentMetadata(settings).platform)
            assertTrue(BrowserIdentity(BrowserPreset.WINDOWS_IE, true).applyTo(view))
            assertTrue(settings.userAgentString.contains("Trident/7.0"))
            assertTrue(BrowserIdentity().applyTo(view))
            assertEquals(original, settings.userAgentString)
            assertFalse(settings.useWideViewPort)
            assertFalse(settings.loadWithOverviewMode)
            if (hints) assertEquals(before?.platform, WebSettingsCompat.getUserAgentMetadata(settings).platform)
        }
    }
}

/** Two separate am instrument invocations prove startup restoration without sharing a
 * ViewModel, WebView, SharedPreferences memory cache or instrumentation process. */
@RunWith(AndroidJUnit4::class)
class IdentityStartupTest {
    private val context get() = M0TestSupport.context()
    private val marker get() = File(context.cacheDir, "identity-startup-test")
    private val selection = BrowserIdentity(BrowserPreset.IPAD, desktop = true)

    @Before fun requireSeparateInvocations() {
        val selector = InstrumentationRegistry.getArguments().getString("class")
        org.junit.Assume.assumeTrue(selector?.contains("IdentityStartupTest#") == true)
    }

    @Test fun saveOnFirstLaunch() {
        val original = BrowserIdentity.load(context)
        marker.writeText(listOf(Process.myPid(), original.preset.name, original.desktop).joinToString("\n"))
        selection.save(context)
        // Flush asynchronous writes before the instrumented process exits.
        assertTrue(context.getSharedPreferences("browser_identity", android.content.Context.MODE_PRIVATE).edit().commit())
        assertEquals(selection, BrowserIdentity.load(context))
    }

    @Test fun restoreOnNextLaunch() {
        val (pid, preset, desktop) = marker.readLines()
        var id: String? = null
        try {
            assertNotEquals(pid, Process.myPid().toString())
            assertEquals(selection, BrowserIdentity.load(context))
            val host = M0TestSupport.launchReadyActivity().hostForTest()
            val created = M0TestSupport.runOnMainSyncReturn { host.openTab(0) }
            id = created
            M0TestSupport.loadUrlBlocking(host, created, TestPages.BASE + "p81.html")
            M0TestSupport.waitForJsTrue(host, created, "navigator.userAgent.includes('Windows NT') && innerWidth >= 900",
                "fresh WebView starts with desktop identity")
            InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
                putString("identityMeasurement", "coldStart=$pid->${Process.myPid()} preset=IPAD desktop=true")
            })
        } finally {
            BrowserIdentity(BrowserPreset.valueOf(preset), desktop.toBooleanStrict()).save(context)
            context.getSharedPreferences("browser_identity", android.content.Context.MODE_PRIVATE).edit().commit()
            marker.delete()
            M0TestSupport.runOnMainSync { id?.let { M0TestSupport.app().pendingActivity?.hostForTest()?.closeTab(it) } }
        }
    }
}
