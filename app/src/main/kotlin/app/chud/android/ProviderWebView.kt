package app.chud.android

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView

/** Apply before any provider page loads, including in debug builds. */
@SuppressLint("SetJavaScriptEnabled")
internal fun createProviderWebView(context: Context): WebView {
    return WebView(context).apply {
        // Construction can initialize WebView's debuggable-app default. Override it afterward,
        // before a credential or session-bearing document is loaded. Debug Android/WebView
        // builds may force this on despite the API; see verification/security.md.
        WebView.setWebContentsDebuggingEnabled(false)
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            safeBrowsingEnabled = true
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
        // The platform's default console sink can put page messages in logcat. Never forward
        // provider-controlled strings, source URLs, or exception text into native diagnostics.
        webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean = true
        }
    }
}

/** Protect only the credential activity; native workspace capture and accessibility still work. */
internal fun Activity.protectProviderSignIn() {
    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    setRecentsScreenshotEnabled(false)
}
