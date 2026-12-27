package dev.m0browser.browser

import android.content.Context
import android.view.View
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import java.util.WeakHashMap

enum class BrowserPreset(val label: String, val isDesktop: Boolean = false) {
    DEFAULT("默认"),
    ANDROID_PHONE("Android (手机)"),
    ANDROID_TABLET("Android (平板)"),
    WINDOWS_CHROME("Windows (Chrome)", true),
    WINDOWS_IE("Windows (IE 11)", true),
    MACOS("macOS", true),
    IPHONE("iPhone"),
    IPAD("iPad"),
    SYMBIAN("塞班 (Symbian)"),
}

/** Desktop mode temporarily overrides mobile identities without overwriting the user's
 * selection. Neither page URLs nor per-site state are persisted. */
data class BrowserIdentity(
    val preset: BrowserPreset = BrowserPreset.DEFAULT,
    val desktop: Boolean = false,
) {
    private val effective get() = if (desktop && !preset.isDesktop) BrowserPreset.WINDOWS_CHROME else preset
    val label get() = preset.label
    val effectiveLabel get() = effective.label

    fun save(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("preset", preset.name).putBoolean("desktop", desktop).apply()
    }

    /** Apply after binding the profile on the main thread. Returns whether an already
     * loaded page needs to be requested again. */
    fun applyTo(view: WebView): Boolean {
        val settings = view.settings
        val viewportChanged = settings.useWideViewPort != desktop || settings.loadWithOverviewMode != desktop
        if (viewportChanged) {
            settings.useWideViewPort = desktop
            settings.loadWithOverviewMode = desktop
            // A live background tab keeps its document, form fields and history. Changing
            // WebSettings alone leaves a responsive viewport pinned to the previous mode.
            view.url?.let { applyDesktopViewport(view, it) }
        }
        val original = WebSettings.getDefaultUserAgent(view.context)
        val agent = effective.agent(original)
        if (settings.userAgentString == agent) return viewportChanged

        // Preserve the provider's client hints before changing its UA. Older Chromium
        // versions only support the classic header and navigator.userAgent.
        val reset = effective == BrowserPreset.DEFAULT
        val baseline = if (reset) defaults.remove(view) else defaults[view] ?: optionalMetadata {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
                WebSettingsCompat.getUserAgentMetadata(settings)
            } else null
        }?.also { defaults[view] = it }
        settings.userAgentString = if (reset) "" else agent
        if (baseline != null) optionalMetadata {
            WebSettingsCompat.setUserAgentMetadata(settings, if (reset) baseline else effective.hints(agent))
        }
        return true
    }

    companion object {
        private const val PREFS = "browser_identity"
        private val defaults = WeakHashMap<WebView, UserAgentMetadata>()
        private val desktopViews = java.util.Collections.newSetFromMap(WeakHashMap<WebView, Boolean>())

        fun load(context: Context): BrowserIdentity {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val saved = prefs.getString("preset", null)
            return BrowserIdentity(BrowserPreset.entries.find { it.name == saved } ?: BrowserPreset.DEFAULT,
                prefs.getBoolean("desktop", false))
        }

        /** Run on a mode change, main-frame commit/finish or a tab returning to the front.
         * Keep the original content on its own DOM node, never in native state. No bridge,
         * page-derived code, observers or handlers that would fight manual zoom. */
        fun applyDesktopViewport(view: WebView, url: String) {
            val desktop = view.settings.useWideViewPort && view.settings.loadWithOverviewMode
            if (!desktop && view !in desktopViews) return
            if (view.url != url || !NavigationSecurityPolicy.isWebUrl(url)) return
            if (desktop) desktopViews.add(view)
            // A hidden WebView may defer JavaScript. Retry the idempotent restoration
            // once when visible, then leave future mobile pages untouched.
            else if (view.visibility == View.VISIBLE) desktopViews.remove(view)
            view.evaluateJavascript(if (desktop) widen else restore, null)
        }

        private val widen = viewportScript(true)
        private val restore = viewportScript(false)

        private fun viewportScript(desktop: Boolean) = """
            (function() {
                if (window !== window.top || !/^https?:$/.test(location.protocol) ||
                    document.contentType !== 'text/html' || !document.head) return;
                var tags = document.head.querySelectorAll('meta[name="viewport" i]');
                var saved = Symbol.for('rab.originalViewport');
                var target = 'width=1024, user-scalable=yes';
                if (!$desktop) {
                    for (var i = 0; i < tags.length; i++) {
                        var tag = tags[i];
                        if (!Object.prototype.hasOwnProperty.call(tag, saved)) continue;
                        var original = tag[saved];
                        delete tag[saved];
                        if (tag.content !== target) continue;
                        if (original === null) tag.removeAttribute('content');
                        else if (typeof original === 'string') tag.content = original;
                    }
                    return;
                }
                if (!tags.length || document.documentElement.clientWidth >= 1024) return;
                var meta = tags[tags.length - 1];
                if (meta.content === target) return;
                meta[saved] = meta.getAttribute('content');
                meta.content = target;
            })();
        """.trimIndent()
    }
}

private val chromeVersion = Regex("Chrome/([0-9.]+)")

// Vendor providers can advertise client hints but reject metadata fields or expose an
// older adapter. Only the optional metadata path may fail open, never WebView settings.
private inline fun <T> optionalMetadata(block: () -> T): T? = try {
    block()
} catch (_: RuntimeException) {
    null
} catch (_: LinkageError) {
    null
}

private fun BrowserPreset.agent(original: String): String {
    val chrome = chromeVersion.find(original)?.value ?: "Chrome/120.0.0.0"
    val webKit = "AppleWebKit/537.36 (KHTML, like Gecko) $chrome"
    val safari = "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0"
    return when (this) {
        BrowserPreset.DEFAULT -> original
        BrowserPreset.ANDROID_PHONE -> "Mozilla/5.0 (Linux; Android 10; K) $webKit Mobile Safari/537.36"
        BrowserPreset.ANDROID_TABLET -> "Mozilla/5.0 (Linux; Android 10; K) $webKit Safari/537.36"
        BrowserPreset.WINDOWS_CHROME -> "Mozilla/5.0 (Windows NT 10.0; Win64; x64) $webKit Safari/537.36"
        BrowserPreset.WINDOWS_IE -> "Mozilla/5.0 (Windows NT 10.0; Win64; x64; Trident/7.0; rv:11.0) like Gecko"
        BrowserPreset.MACOS -> "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) $safari Safari/605.1.15"
        BrowserPreset.IPHONE -> "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) $safari Mobile/15E148 Safari/604.1"
        BrowserPreset.IPAD -> "Mozilla/5.0 (iPad; CPU OS 18_0 like Mac OS X) $safari Mobile/15E148 Safari/604.1"
        BrowserPreset.SYMBIAN -> "Mozilla/5.0 (SymbianOS/9.4; Series60/5.0 Nokia5800d-1/52.0.007; Profile/MIDP-2.1; " +
            "Configuration/CLDC-1.1) AppleWebKit/525 (KHTML, like Gecko) BrowserNG/7.2.6.9 3gpp-gba"
    }
}

private fun BrowserPreset.hints(agent: String): UserAgentMetadata {
    val (brand, version) = when (this) {
        BrowserPreset.WINDOWS_IE -> "Internet Explorer" to "11.0"
        BrowserPreset.MACOS, BrowserPreset.IPHONE, BrowserPreset.IPAD -> "Safari" to "18.0"
        BrowserPreset.SYMBIAN -> "BrowserNG" to "7.2.6.9"
        else -> "Google Chrome" to requireNotNull(chromeVersion.find(agent)).groupValues[1]
    }
    val (platform, release) = when (this) {
        BrowserPreset.WINDOWS_IE, BrowserPreset.WINDOWS_CHROME -> "Windows" to "10.0.0"
        BrowserPreset.MACOS -> "macOS" to "10.15.7"
        BrowserPreset.IPHONE, BrowserPreset.IPAD -> "iOS" to "18.0.0"
        BrowserPreset.SYMBIAN -> "Symbian" to "9.4"
        else -> "Android" to "10.0.0"
    }
    val entry = UserAgentMetadata.BrandVersion.Builder().setBrand(brand)
        .setMajorVersion(version.substringBefore('.')).setFullVersion(version).build()
    val tablet = this == BrowserPreset.ANDROID_TABLET || this == BrowserPreset.IPAD
    val builder = UserAgentMetadata.Builder().setBrandVersionList(listOf(entry)).setFullVersion(version)
        .setPlatform(platform).setPlatformVersion(release).setModel("")
        .setArchitecture(if (isDesktop) "x86" else "arm")
        .setMobile(!isDesktop && !tablet)
    if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA_FORM_FACTORS)) {
        val factor = when {
            isDesktop -> UserAgentMetadata.FORM_FACTOR_DESKTOP
            tablet -> UserAgentMetadata.FORM_FACTOR_TABLET
            else -> UserAgentMetadata.FORM_FACTOR_MOBILE
        }
        builder.setFormFactors(listOf(factor))
    }
    return builder.build()
}
