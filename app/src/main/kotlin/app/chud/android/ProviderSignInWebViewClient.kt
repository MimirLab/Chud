package app.chud.android

import android.graphics.Bitmap
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import app.chud.core.ChatGptDestination

/** Share the actual credential-navigation boundary with network-free redirect tests. */
internal open class ProviderSignInWebViewClient(
    private val isShowingForm: () -> Boolean,
    private val verifySession: () -> Unit,
    private val externalProvider: () -> Unit,
    private val failure: (String) -> Unit,
    private val rendererGone: (WebView) -> Unit,
) : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
        request.isForMainFrame && handleNavigation(request.url.toString())

    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
        if (handleNavigation(url)) view.stopLoading()
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        if (request.isForMainFrame && isShowingForm()) failure("ChatGPT’s sign-in page couldn’t load.")
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        rendererGone(view)
        return true
    }

    private fun handleNavigation(url: String): Boolean {
        if (!isShowingForm()) return true
        if (ChatGptDestination.isProviderSignInPage(url)) return false
        when {
            ChatGptDestination.requiresExternalIdentityProvider(url) -> externalProvider()
            ChatGptDestination.inAppHost(url) != null -> verifySession()
            else -> failure("Chud couldn’t open that sign-in page.")
        }
        return true
    }
}
