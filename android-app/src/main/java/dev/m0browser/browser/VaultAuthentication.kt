package dev.m0browser.browser

import android.os.CancellationSignal

/** One foreground confirmation at a time. The system can finish before or after onPostResume. */
internal class VaultAuthentication {
    class Request(internal var callback: ((Boolean) -> Unit)?) {
        val cancellation = CancellationSignal()
        internal var result: Boolean? = null
    }

    private var resumed = false
    private var pending: Request? = null

    fun resume() {
        resumed = true
        deliverIfReady()
    }

    fun pause(): Boolean {
        resumed = false
        return pending != null
    }

    fun start(callback: (Boolean) -> Unit): Request? {
        if (!resumed || pending != null) return null
        return Request(callback).also { pending = it }
    }

    fun complete(request: Request, accepted: Boolean) {
        if (pending !== request || request.result != null) return
        request.result = accepted
        deliverIfReady()
    }

    fun cancel() {
        val request = pending ?: return
        pending = null
        // Release the operation (and any pending form) before a synchronous cancellation callback.
        request.callback = null
        request.cancellation.cancel()
    }

    private fun deliverIfReady() {
        if (!resumed) return
        val request = pending ?: return
        val accepted = request.result ?: return
        pending = null
        val callback = request.callback
        request.callback = null
        callback?.invoke(accepted)
    }
}
