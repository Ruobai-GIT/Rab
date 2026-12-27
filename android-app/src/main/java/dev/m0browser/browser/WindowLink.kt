package dev.m0browser.browser

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat

/** Android supplies the destination of a new-window link only through a fresh WebView.
 * Use it solely to receive the first main-frame GET, then navigate in the visible tab.
 * Nothing is attached, persisted, fetched from the network or sent to an outside app here. */
internal class WindowLink(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var pending: WebView? = null
    private var owner: String? = null
    private val timeout = Runnable { cancel() }

    fun capture(message: Message, tabId: String, profile: String?, follow: (String) -> Unit): Boolean {
        val transport = message.obj as? WebView.WebViewTransport ?: return false
        if (message.target == null) return false
        cancel() // A fresh tap supersedes a previous empty window without waiting for its timeout.
        val child = try { WebView(context) } catch (_: RuntimeException) { return false }
        pending = child
        owner = tabId
        try {
            // The opener's private profile was already bound and verified by BrowserHost.
            // Never fall back to the normal profile on a binding error.
            if (profile != null) WebViewCompat.setProfile(child, profile)
            child.settings.apply {
                allowFileAccess = false
                allowContentAccess = false
                blockNetworkLoads = true
                javaScriptEnabled = false
                setSupportMultipleWindows(true)
            }
            child.webViewClient = object : WebViewClient() {
                private fun accept(request: WebResourceRequest) {
                    if (!request.isForMainFrame) return
                    val url = request.url.toString()
                    if (url == "about:blank") return
                    val get = request.method == "GET"
                    // Never navigate or destroy a WebView reentrantly inside a Chromium callback.
                    main.post {
                        if (pending !== child) return@post
                        cancel()
                        if (get && NavigationSecurityPolicy.isAllowedExternalViewUri(url)) follow(url)
                    }
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    accept(request)
                    return true
                }

                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                    // Some providers skip shouldOverrideUrlLoading on the initial request.
                    accept(request)
                    return WebResourceResponse("text/plain", "UTF-8", 204, "No Content", emptyMap(), null)
                }

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    if (pending === view) cancel()
                    return true
                }
            }
            transport.webView = child
            message.sendToTarget()
            main.postDelayed(timeout, 4000L)
            return true
        } catch (_: RuntimeException) {
            cancel()
            return false
        }
    }

    fun cancelFor(tabId: String) { if (owner == tabId) cancel() }
    fun cancelUnlessSelected(tabId: String?) { if (owner != tabId) cancel() }

    fun cancel() {
        val child = pending ?: return
        pending = null
        owner = null
        main.removeCallbacks(timeout)
        child.destroy()
    }
}
