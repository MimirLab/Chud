package app.chud.android

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import java.io.ByteArrayInputStream
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ProviderSignInRedirectTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun callbackDocumentCompletesBeforeNativeSessionVerification() {
        val marker = "chudSyntheticSignIn" + UUID.randomUUID().toString().replace("-", "")
        val finished = CountDownLatch(1)
        val showingForm = AtomicBoolean(true)
        val callbackCompleted = AtomicBoolean(false)
        val callbackLoads = AtomicInteger()
        val sessionChecks = AtomicInteger()
        val failures = ConcurrentLinkedQueue<String>()
        lateinit var web: WebView
        compose.runOnUiThread {
            web = createProviderWebView(compose.activity)
            web.webViewClient = object : ProviderSignInWebViewClient(
                isShowingForm = showingForm::get,
                verifySession = {
                    sessionChecks.incrementAndGet()
                    showingForm.set(false)
                    web.evaluateJavascript("sessionStorage.getItem('$marker') === 'callback-complete'") {
                        callbackCompleted.set(it == "true")
                        finished.countDown()
                    }
                },
                externalProvider = { failures.add("unexpected external identity provider"); finished.countDown() },
                failure = { failures.add(it); finished.countDown() },
                rendererGone = { failures.add("renderer closed"); finished.countDown() },
            ) {
                // Every request receives synthetic HTML. Never contact the provider, read its
                // session, change cookies, or record a real sign-in URL/credential.
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                    val script = when (request.url.path) {
                        "/auth/login" -> "location.replace('/api/auth/callback/openai?code=synthetic-code&state=synthetic-state')"
                        "/api/auth/callback/openai" -> {
                            callbackLoads.incrementAndGet()
                            "sessionStorage.setItem('$marker', 'callback-complete'); location.replace('/')"
                        }
                        else -> ""
                    }
                    val html = "<html><head><meta charset='utf-8'></head><body>" +
                        "Synthetic sign-in redirect<script>$script</script></body></html>"
                    return WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(html.toByteArray()))
                }
            }
            compose.activity.setContentView(web)
            web.loadUrl("https://chatgpt.com/auth/login")
        }
        try {
            assertTrue("synthetic redirect returned for verification", finished.await(15, TimeUnit.SECONDS))
            assertTrue("no credential page failure", failures.isEmpty())
            assertEquals("the callback response was allowed to run", 1, callbackLoads.get())
            assertTrue("verification happens after callback completion", callbackCompleted.get())
            assertEquals("one native return, without a sign-in loop", 1, sessionChecks.get())
        } finally {
            compose.runOnUiThread {
                compose.activity.setContentView(android.view.View(compose.activity))
                web.destroy()
            }
        }
    }
}
