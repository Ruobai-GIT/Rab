package dev.m0browser.test

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.m0browser.MainActivity
import dev.m0browser.browser.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RabUserScriptsTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private fun <T> main(block: () -> T) = M0TestSupport.runOnMainSyncReturn(block)
    private val context get() = M0TestSupport.context()
    private fun source(extra: String = "", body: String = "document.body.dataset.rabScript='ran';") = """
        // ==UserScript==
        // @name Rab fixture
        // @match https://*.example.test/path*
        // @exclude-match https://private.example.test/*
        // @grant none
        $extra
        // ==/UserScript==
        $body
    """.trimIndent()
    private fun rejects(text: String) { assertTrue(runCatching { RabUserScript.parse(text) }.isFailure) }

    @Test fun metadataAndMatchingRespectHttpsHostAndPathBoundaries() {
        val script = RabUserScript.parse(source())
        assertEquals(script.name, RabUserScript.parse(source().replace("// @grant none", "\n  \n// @grant none\n")).name)
        assertTrue(script.matchesUrl("https://example.test/path?a=1"))
        assertTrue(script.matchesUrl("https://sub.example.test/path/next"))
        assertFalse(script.matchesUrl("https://private.example.test/path"))
        assertFalse(script.matchesUrl("https://example.test.evil.test/path"))
        assertFalse(script.matchesUrl("http://example.test/path"))
        assertFalse(script.matchesUrl("https://example.test/other"))
        assertFalse(script.matchesUrl("https://user@example.test/path"))
        assertFalse(script.appliesTo("https://example.test/path"))
        val allowed = script.copy(origins = setOf("https://example.test"))
        assertTrue(allowed.appliesTo("https://example.test/path"))
        assertFalse(allowed.appliesTo("https://sub.example.test/path"))
        assertFalse(allowed.appliesTo("https://example.test:8443/path"))
    }

    @Test fun unsupportedPermissionsAndOversizedSourcesFailExplicitly() {
        for (line in listOf("// @grant GM_xmlhttpRequest", "// @require https://example.test/a.js",
            "// @resource file https://example.test/data", "// @connect *", "// @run-at document-start",
            "// @include *", "// @run-at invalid")) rejects(source(line))
        rejects(source().replace("// @grant none", ""))
        rejects(source("document.title='invalid metadata';"))
        rejects(source().replace("// @match https://*.example.test/path*", "// @match file:///*"))
        rejects(source() + "x".repeat(RabUserScript.FILE_LIMIT))
        assertTrue(runCatching { RabUserScript.read(ByteArray(RabUserScript.FILE_LIMIT + 1).inputStream()) }.isFailure)
        val style = RabUserScript.parse(source().replace("@grant none", "@grant GM_addStyle"))
        assertEquals(setOf("GM_addStyle"), style.grants)
    }

    @Test fun installsDisabledPersistsExactGrantsAndRemovesThem() {
        val store = RabUserScripts(context)
        val unique = source().replace("Rab fixture", "Persistence fixture " + java.util.UUID.randomUUID().toString().take(8))
        val script = store.install(unique)
        try {
            assertTrue(script.origins.isEmpty())
            store.setSite(script.id, "https://example.test", true)
            assertEquals(setOf("https://example.test"), RabUserScripts(context).installed.single { it.id == script.id }.origins)
            assertTrue(runCatching { store.setSite(script.id, "https://example.test/path", true) }.isFailure)
            store.disable(script.id)
            assertTrue(RabUserScripts(context).installed.single { it.id == script.id }.origins.isEmpty())
        } finally { store.remove(script.id) }
        assertFalse(RabUserScripts(context).installed.any { it.id == script.id })
    }

    @Test fun authorizedScriptRunsOnceOnReloadAndNeverInPrivateOrErrorPages() {
        M0TestSupport.waitUntil("real browser", 30_000) { main { rule.activity.isRealBridgeReadyForTest() } }
        val host = main { rule.activity.hostForTest() }
        val text = source(body = "GM_addStyle('body { line-height: 2; }').dataset.rabFixture='style';document.body.dataset.rabScript=String(Number(document.body.dataset.rabScript||0)+1);")
            .replace("https://*.example.test/path*", TestPages.ORIGIN + "/test/*")
            .replace("@grant none", "@grant GM_addStyle")
        val script = main { host.userScripts.install(text) }
        val tabs = mutableListOf<String>()
        try {
            main { host.userScripts.setSite(script.id, TestPages.ORIGIN, true) }
            val tab = main { host.openTab(0) }.also { tabs.add(it) }
            M0TestSupport.loadUrlBlocking(host, tab, TestPages.BASE + "p9861.html")
            M0TestSupport.waitForJsTrue(host, tab, "document.body.dataset.rabScript==='1'", "script ran once")
            M0TestSupport.waitForJsTrue(host, tab, "!!document.querySelector('style[data-rab-fixture=style]')", "GM_addStyle created a page style")
            val beforeReload = main { host.getViewInstance(tab)!!.binding.navSeq }
            main { host.reloadSelected() }
            M0TestSupport.waitUntil("new reload document committed") { main {
                host.getViewInstance(tab)?.let { it.binding.navSeq > beforeReload && it.committedSeq == it.binding.navSeq } == true
            } }
            M0TestSupport.waitForJsTrue(host, tab, "document.body.dataset.rabScript==='1'", "script ran after reload")
            if (main { (rule.activity.application as dev.m0browser.M0Application).ensureProfileController().multiProfileSupported }) {
                val privateTab = main { host.openTab(1) }.also { tabs.add(it) }
                M0TestSupport.loadUrlBlocking(host, privateTab, TestPages.BASE + "p9862.html")
                M0TestSupport.waitForJsTrue(host, privateTab, "!document.body.dataset.rabScript", "private script exclusion")
            }
            main { host.selectTab(tab) }
            M0TestSupport.loadUrlBlocking(host, tab, TestPages.BASE + "http404.html")
            M0TestSupport.waitForJsTrue(host, tab, "document.title==='Err404'&&!document.body.dataset.rabScript", "error script exclusion")
            main { host.userScripts.disable(script.id) }
            M0TestSupport.loadUrlBlocking(host, tab, TestPages.BASE + "p9863.html")
            M0TestSupport.waitForJsTrue(host, tab, "!document.body.dataset.rabScript", "disabled script exclusion")
        } finally { main { host.userScripts.remove(script.id); for (tab in tabs.asReversed()) host.closeTab(tab) } }
    }
}
