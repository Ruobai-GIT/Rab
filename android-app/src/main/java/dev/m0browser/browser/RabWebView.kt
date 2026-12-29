package dev.m0browser.browser

import android.content.Context
import android.util.SparseArray
import android.view.ViewStructure
import android.view.autofill.AutofillManager
import android.view.autofill.AutofillValue
import android.webkit.WebView

/** WebView and the user's AutofillService own form recognition and the save UI.
 * Keep the app out of that exchange. Exclusion flags alone do not cover explicit
 * autofill requests, so also gate virtual structure creation and late fills. */
internal class RabWebView(context: Context, private val privateMode: Boolean) : WebView(context) {
    private var allowedOrigin: String? = null
    val extensions = PageExtensions()
    var onDocumentShown: (() -> Unit)? = null

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        // The document can finish while Compose still hides the start-page container.
        if (isVisible && !privateMode) onDocumentShown?.invoke()
    }

    fun allowForms(origin: String?, cancelPrevious: Boolean = false) {
        val previous = allowedOrigin
        allowedOrigin = origin?.takeIf { !privateMode && it.startsWith("https://") }
        importantForAutofill = if (allowedOrigin != null) IMPORTANT_FOR_AUTOFILL_YES
            else IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (cancelPrevious && previous != null) {
            runCatching { context.getSystemService(AutofillManager::class.java)?.cancel() }
        }
    }

    fun acceptsForms(): Boolean {
        val origin = allowedOrigin ?: return false
        return isShown && isAttachedToWindow && webOrigin(url) == origin
    }

    override fun onProvideAutofillVirtualStructure(structure: ViewStructure, flags: Int) {
        if (acceptsForms()) super.onProvideAutofillVirtualStructure(structure, flags)
    }

    override fun autofill(values: SparseArray<AutofillValue>) {
        if (acceptsForms()) super.autofill(values)
    }
}
