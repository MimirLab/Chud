package app.chud.android

import android.content.ComponentName
import android.content.pm.ApplicationInfo
import android.os.Process
import android.security.NetworkSecurityPolicy
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ProviderCredentialSecurityTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun signInProtectionDoesNotChangeWorkspaceWindowDefaults() {
        compose.runOnUiThread {
            val activity = compose.activity
            assertEquals(0, activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            activity.protectProviderSignIn()
            assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
        }
    }

    @Test fun providerPolicyPreservesWebSessionFacilitiesAndClosesUnneededAccess() {
        compose.runOnUiThread {
            val web = createProviderWebView(compose.activity)
            try {
                assertTrue(web.settings.javaScriptEnabled)
                assertTrue(web.settings.domStorageEnabled)
                assertFalse(web.settings.allowFileAccess)
                assertFalse(web.settings.allowContentAccess)
                assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, web.settings.mixedContentMode)
                assertTrue(web.settings.safeBrowsingEnabled)
                assertFalse(CookieManager.getInstance().acceptThirdPartyCookies(web))
            } finally { web.destroy() }
        }
    }

    @Test fun providerConsoleCanaryIsSuppressedWithAWorkingPlatformPositiveControl() {
        val marker = "CHUD_SYNTHETIC_CONSOLE_${UUID.randomUUID().toString().replace("-", "")}_"
        // The control uses the same factory and a default console client. Only synthetic HTML runs.
        consolePage(marker + "CONTROL", suppress = false)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!syntheticLog(marker).contains(marker + "CONTROL") && System.nanoTime() < deadline) Thread.sleep(50)
        assertTrue("platform console positive control", syntheticLog(marker).contains(marker + "CONTROL"))
        consolePage(marker + "PROTECTED", suppress = true)
        instrumentation.waitForIdleSync()
        assertFalse("provider console must not reach logcat", syntheticLog(marker).contains(marker + "PROTECTED"))
    }

    @Test fun factoryDisablesAnAlreadyEnabledWebDebuggingSocket() {
        // Chromium can ignore the opt-out on debug Android/app builds. A skip is an explicit
        // qualification gap, never evidence that the socket was closed on this environment.
        org.junit.Assume.assumeFalse(
            "WebView debug opt-out requires a nondebuggable release on a user Android image",
            shell("getprop ro.debuggable").trim() == "1" ||
                instrumentation.targetContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0,
        )
        lateinit var control: WebView
        compose.runOnUiThread {
            control = WebView(compose.activity)
            WebView.setWebContentsDebuggingEnabled(true)
        }
        val socket = "webview_devtools_remote_${Process.myPid()}"
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!shell("cat /proc/net/unix").contains(socket) && System.nanoTime() < deadline) Thread.sleep(50)
            assertTrue("debug socket positive control", shell("cat /proc/net/unix").contains(socket))
        } finally { compose.runOnUiThread { control.destroy() } }
        consolePage("CHUD_SYNTHETIC_DEBUG_POLICY", suppress = true)
        // Status only. Do not dump sockets or any page contents into evidence.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (shell("cat /proc/net/unix").contains(socket) && System.nanoTime() < deadline) Thread.sleep(50)
        assertFalse("provider factory must close the debugging socket", shell("cat /proc/net/unix").contains(socket))
    }

    @Suppress("DEPRECATION")
    @Test fun installedComponentBackupAndNetworkBoundariesRemainClosed() {
        val context = instrumentation.targetContext
        val activity = context.packageManager.getActivityInfo(ComponentName(context, ProviderSignInActivity::class.java), 0)
        assertFalse(activity.exported)
        assertEquals(0, context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
        assertFalse(NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted("chatgpt.com"))
    }

    private fun consolePage(marker: String, suppress: Boolean) {
        val loaded = CountDownLatch(1)
        val evaluated = CountDownLatch(1)
        lateinit var web: WebView
        compose.runOnUiThread {
            web = createProviderWebView(compose.activity)
            if (!suppress) web.webChromeClient = WebChromeClient()
            web.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) { loaded.countDown() }
            }
            compose.activity.setContentView(web)
            web.loadDataWithBaseURL("https://chud.invalid/fixture", "<html><body>Synthetic credential fixture</body></html>", "text/html", "UTF-8", null)
        }
        try {
            assertTrue("synthetic page loaded", loaded.await(10, TimeUnit.SECONDS))
            compose.runOnUiThread {
                web.evaluateJavascript("console.error('$marker'); true") { evaluated.countDown() }
            }
            assertTrue("synthetic JavaScript still works", evaluated.await(5, TimeUnit.SECONDS))
        } finally {
            compose.runOnUiThread { compose.activity.setContentView(android.view.View(compose.activity)); web.destroy() }
        }
    }

    // Filter at logcat before reading: never collect the owner's unrelated app logs.
    private fun syntheticLog(marker: String) = shell("logcat -d --pid=${Process.myPid()} -e $marker")
    private fun shell(command: String): String = android.os.ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand(command),
    ).bufferedReader().use { it.readText() }
}
