package dev.m0browser.test

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewFeature
import dev.m0browser.MainActivity
import dev.m0browser.browser.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class RabFeaturesTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val host get() = rule.activity.hostForTest()
    private val context get() = M0TestSupport.context()
    private val tabs = mutableListOf<String>()
    private val fixture = TestPages.BASE + "p9874.html"
    private var initialForms = true
    private fun <T> main(body: () -> T) = M0TestSupport.runOnMainSyncReturn(body)
    private fun node(tag: String) = rule.onNodeWithTag(tag)
    private fun reportServerError(view: RabWebView, targetUrl: String) {
        val request = object : WebResourceRequest {
            override fun getUrl(): Uri = Uri.parse(targetUrl)
            override fun isForMainFrame() = true
            override fun isRedirect() = false
            override fun hasGesture() = false
            override fun getMethod() = "GET"
            override fun getRequestHeaders() = emptyMap<String, String>()
        }
        val response = WebResourceResponse("text/html", "UTF-8", 503, "Unavailable", emptyMap(), null)
        view.webViewClient.onReceivedHttpError(view, request, response)
    }
    private fun tap(tag: String) {
        node(tag).performScrollTo().assertIsDisplayed().performClick()
        rule.waitForIdle()
    }
    private fun openMore() {
        rule.awaitAddressControl("page_menu")
        node("page_menu").performClick()
        tap("menu_more")
    }
    private fun capture(tag: String) {
        if (InstrumentationRegistry.getArguments().getString("captureMotion") != "true") return
        check(main { host.currentSnapshot().tabs.none { it.mode == 1u } })
        val image = node(tag).captureToImage().asAndroidBitmap()
        try {
            val reports = File(context.getExternalFilesDir(null), "m0-reports").apply { mkdirs() }
            File(reports, "rab-" + tag + ".png").outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { image.recycle() }
    }
    @Before fun start() {
        M0TestSupport.waitUntil("Rab controls ready", 30_000L) {
            main { rule.activity.isRealBridgeReadyForTest() && host.currentSnapshot().selectedTabId != null }
        }
        initialForms = host.autofillEnabled
    }
    @After fun finish() {
        main {
            host.setAutofillEnabled(initialForms)
            for (id in listOf("read", "images", "fixture")) host.extensions.uninstall(id)
            host.refreshExtensions()
            for (tab in tabs.asReversed()) host.closeTab(tab)
        }
    }
    private fun visit(mode: Int = 0): BrowserHost.ViewInstance {
        val tab = main { host.openTab(mode) }
        tabs.add(tab)
        M0TestSupport.loadUrlBlocking(host, tab, fixture)
        M0TestSupport.waitUntil("visible test page") {
            // AndroidView.update reveals the WebView container on the next Compose frame.
            rule.waitForIdle()
            main {
                val view = host.getViewInstance(tab)?.webView
                val current = host.currentSnapshot().tabs.singleOrNull { it.isSelected }
                check(current?.tabId == tab && !current.loading && current.confirmedUrl == fixture &&
                    view?.url == fixture && view.isShown) {
                    "selected=" + (current?.tabId == tab) + " loading=" + current?.loading +
                        " committed=" + (current?.confirmedUrl == fixture) + " visible=" + view?.isShown
                }
                true
            }
        }
        return main { requireNotNull(host.getViewInstance(tab)) }
    }

    @Test fun formsRequireCurrentNormalSecureDocumentAndRespectOptOut() {
        val first = visit()
        val field = first.webView as RabWebView
        fun excluded() = main { field.importantForAutofill == View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS && !field.acceptsForms() }
        assertTrue(main { field.acceptsForms() && field.isImportantForAutofill })
        openMore()
        tap("more_passwords")
        assertTrue(main { rule.activity.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0 })
        node("passwords_switch").performScrollTo().assertIsOn().performClick().assertIsOff()
        assertTrue(excluded())
        assertFalse(main { host.requestFormSave(first.tabId, first.binding.navSeq) })
        assertEquals(mapOf("enabled" to false), context.getSharedPreferences("rab_forms", Context.MODE_PRIVATE).all)
        node("passwords_close").performClick()
        rule.waitForIdle()
        val second = visit()
        assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, main { second.webView.importantForAutofill })
        main { host.setAutofillEnabled(true) }
        assertTrue(excluded())
        assertFalse(main { host.requestFormSave(first.tabId, first.binding.navSeq) })
        assertFalse(main { host.requestFormSave(second.tabId, second.binding.navSeq + 1uL) })
        main { host.selectTab(first.tabId) }
        rule.waitForIdle()
        assertTrue(main { field.acceptsForms() })
        main { field.allowForms("http://appassets.androidplatform.net") }
        assertTrue(excluded())
        main { field.allowForms("https://other.example.test") }
        assertFalse(main { field.acceptsForms() })
        main { host.setAutofillEnabled(true) }
        assertTrue(main { field.acceptsForms() })
        M0TestSupport.loadUrlBlocking(host, first.tabId, TestPages.BASE + "http404.html")
        M0TestSupport.waitForJsTrue(host, first.tabId, "document.title === 'Err404'", "rendered HTTP error")
        rule.waitForIdle()
        M0TestSupport.awaitDraw(field)
        assertTrue("HTTP errors must not restore form access at visual commit", excluded())
        assertEquals("服务器返回 HTTP 404", main { first.lastManualError })
        main { host.selectTab(second.tabId); host.selectTab(first.tabId); host.setAutofillEnabled(true) }
        assertTrue("Reselecting an error page must not enable forms", excluded())
        assertFalse(main { host.requestFormSave(first.tabId, first.binding.navSeq) })
        M0TestSupport.loadUrlBlocking(host, first.tabId, fixture)
        M0TestSupport.waitUntil("autofill restored on the next successful page") {
            rule.waitForIdle()
            main { field.acceptsForms() }
        }
        main { reportServerError(field, TestPages.BASE + "http404.html") }
        assertTrue("A late error from the last page must be ignored", main { field.acceptsForms() })
        // Exercise the platform callback arriving before page start for a URL that
        // normally succeeds, independently of the asset loader's own error handling.
        val early = TestPages.BASE + "p9873.html"
        main {
            host.submitAddressInput(first.tabId, early)
            reportServerError(field, early)
        }
        M0TestSupport.waitForJsTrue(host, first.tabId, "document.title === 'Page9873'", "early 503 document")
        M0TestSupport.awaitDraw(field)
        assertTrue("Early network HTTP error lost after start", excluded())
        assertEquals("服务器返回 HTTP 503", main { first.lastManualError })
        M0TestSupport.loadUrlBlocking(host, first.tabId, TestPages.BASE + "subresource404.html")
        M0TestSupport.waitForJsTrue(host, first.tabId, "document.images[0].complete", "missing image completed")
        M0TestSupport.waitUntil("a missing image must not disable a successful page") {
            rule.waitForIdle()
            main { field.acceptsForms() && first.lastManualError == null }
        }
        M0TestSupport.loadUrlBlocking(host, first.tabId, early)
        M0TestSupport.waitUntil("same URL successful in a new round") {
            rule.waitForIdle()
            main { field.acceptsForms() && first.lastManualError == null }
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            val secret = visit(1)
            assertTrue(excluded())
            assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, main { secret.webView.importantForAutofill })
            assertFalse(main { host.requestFormSave(secret.tabId, secret.binding.navSeq) })
            openMore()
            node("more_passwords").assertIsNotEnabled()
            node("more_extensions").assertIsNotEnabled()
            node("more_back").performClick()
            node("page_menu_return").performClick()
            rule.waitForIdle()
        }
    }

    @Test fun installingGrantingDisablingAndRemovingChangesActualWebSettings() {
        val page = visit()
        val view = page.webView
        val originalFont = main { view.settings.minimumFontSize }
        main { view.settings.textZoom = 110 }
        openMore()
        tap("more_extensions")
        tap("install_read")
        assertEquals(110, main { view.settings.textZoom })
        tap("site_read")
        node("scope_read").assertTextContains("已启用 · " + TestPages.ORIGIN)
        assertEquals(125, main { view.settings.textZoom })
        assertEquals(16, main { view.settings.minimumFontSize })
        val installed = RabExtensions(context).installed.single { it.plugin.id == "read" }
        assertTrue(installed.appliesTo(webOrigin(fixture)))
        assertFalse(installed.appliesTo(webOrigin(TestPages.ORIGIN + ":8443/path")))
        assertFalse(installed.appliesTo(webOrigin("https://child.appassets.androidplatform.net/")))
        assertFalse(installed.appliesTo(webOrigin("http://appassets.androidplatform.net/")))
        capture("extensions")
        tap("disable_read")
        assertEquals(110, main { view.settings.textZoom })
        assertEquals(originalFont, main { view.settings.minimumFontSize })
        tap("all_read")
        assertEquals(125, main { view.settings.textZoom })
        tap("install_images")
        tap("all_images")
        assertTrue(main { view.settings.blockNetworkImage })
        tap("uninstall_images")
        node("uninstall_confirm").performClick()
        rule.waitForIdle()
        assertFalse(main { view.settings.blockNetworkImage })
        node("extensions_close").performClick()
        rule.waitForIdle()
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            val privatePage = visit(1)
            assertEquals(100, main { privatePage.webView.settings.textZoom })
            assertFalse(main { privatePage.webView.settings.blockNetworkImage })
            main { host.closeTab(privatePage.tabId); host.selectTab(page.tabId) }
            tabs.remove(privatePage.tabId)
        }
        main {
            host.extensions.setScope("read", "https://another.example.test")
            host.refreshExtensions()
            assertEquals(110, view.settings.textZoom)
            host.extensions.setScope("read", TestPages.ORIGIN)
            host.refreshExtensions()
            assertEquals(125, view.settings.textZoom)
            host.extensions.clearSites()
            host.refreshExtensions()
            assertEquals(110, view.settings.textZoom)
        }
        assertFalse(RabExtensions(context).installed.single { it.plugin.id == "read" }.enabled)
    }

    @Test fun scriptHelpAndPasteReviewRemainReachableWithoutInstalling() {
        visit()
        openMore()
        tap("more_extensions")
        tap("userscript_help")
        node("userscript_instructions").assertIsDisplayed()
        capture("userscript_instructions")
        node("userscript_help_close").performClick()
        tap("userscript_paste")
        val source = """
            // ==UserScript==
            // @name UI review fixture
            // @match https://appassets.androidplatform.net/*
            // @grant none
            // ==/UserScript==
            document.body.dataset.review='yes';
        """.trimIndent()
        node("userscript_source").performTextInput(source)
        node("userscript_check").performClick()
        node("userscript_install").assertIsDisplayed()
        rule.onNodeWithText("取消").performClick()
        assertFalse(main { host.userScripts.installed.any { it.name == "UI review fixture" } })
        node("extensions_close").performClick()
    }

    @Test fun importedRulesAreBoundedValidatedAndApplyOnlyToExactResourceHosts() {
        val valid = """{"format":1,"id":"fixture","name":"网页阅读","minimumFont":17,"blockHosts":["media.example.test"]}"""
        fun parse(json: String) = RabExtension.importFile(json.byteInputStream())
        val plugin = parse(valid)
        assertEquals(plugin, parse(plugin.encode()))
        for (bad in listOf(valid + "x", valid + " ".repeat(8192), valid.replace("17", "25"),
            valid.replace("17", "0.1"), valid.replace("17", "null"), valid.replace("fixture", "read"),
            valid.replace("17", "17,\"minimumFont\":18"), valid.replace("minimumFont", "script"),
            valid.replace("media.example.test", "*.test"), valid.replace("media.example.test", "https://media.example.test"))) {
            assertTrue("Invalid plugin must be rejected", runCatching { parse(bad) }.isFailure)
        }
        assertNull(webOrigin("https://user@site.example/"))
        assertNull(webOrigin("file:///example.test"))
        assertNull(webOrigin(" https://site.example/"))
        assertEquals("https://site.example", webOrigin("HTTPS://SITE.EXAMPLE:443/page?q=42#anchor"))
        val page = visit()
        val view = page.webView as RabWebView
        main {
            assertTrue(host.extensions.install(plugin))
            assertFalse(host.extensions.install(plugin))
            host.extensions.setScope("fixture", TestPages.ORIGIN)
            host.refreshExtensions()
            assertEquals(17, view.settings.minimumFontSize)
        }
        assertTrue(view.extensions.blocks(Uri.parse("https://media.example.test/photo")))
        assertFalse(view.extensions.blocks(Uri.parse("https://media.example.test.test/photo")))
        assertFalse(view.extensions.blocks(Uri.parse("https://example.test/media.example.test")))
        M0TestSupport.evalJsBlocking(host, page.tabId, """
            window.pluginStatus = 0;
            var probe = new XMLHttpRequest();
            probe.open('GET', 'p9875.html');
            probe.onload = () => window.pluginStatus = probe.status;
            probe.send();
        """.trimIndent())
        M0TestSupport.waitForJsTrue(host, page.tabId, "window.pluginStatus === 200", "unblocked local fixture")
        main {
            host.extensions.uninstall("fixture")
            host.extensions.install(plugin.copy(blockHosts = setOf("appassets.androidplatform.net")))
            host.extensions.setScope("fixture", TestPages.ORIGIN)
            host.refreshExtensions()
        }
        M0TestSupport.evalJsBlocking(host, page.tabId, "probe.open('GET','p9876.html');probe.send()")
        M0TestSupport.waitForJsTrue(host, page.tabId, "window.pluginStatus === 403", "blocked local fixture")
        M0TestSupport.loadUrlBlocking(host, page.tabId, TestPages.BASE + "p9877.html")
        M0TestSupport.waitForJsTrue(host, page.tabId, "document.title === 'Page9877'", "top navigation always available")
    }
}
