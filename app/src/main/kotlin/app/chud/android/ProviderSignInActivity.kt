package app.chud.android

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import app.chud.core.ChatGptDestination
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch

class ProviderSignInActivity : ComponentActivity() {
    private sealed interface Step {
        data object Checking : Step
        data object ProviderForm : Step
        data object ExternalProvider : Step
        data class Retry(val message: String) : Step
    }

    private lateinit var source: LiveConversationSource
    private lateinit var container: LinearLayout
    private lateinit var connectionStatus: ComposeView
    private var form: WebView? = null
    private var step by mutableStateOf<Step>(Step.Checking)
    private var check: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        protectProviderSignIn()
        val transparent = android.graphics.Color.TRANSPARENT
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(transparent),
            navigationBarStyle = SystemBarStyle.dark(transparent),
        )
        source = LiveConversationSource(this)
        val header = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent { ConnectionHeader() }
        }
        connectionStatus = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                ChudTheme {
                    Surface(Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                            ConnectionStep(step)
                        }
                    }
                }
            }
        }
        val colors = chudMekColors
        container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(colors.background.toArgb())
            addView(header, LinearLayout.LayoutParams(-1, -2))
            addView(connectionStatus, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        ViewCompat.setOnApplyWindowInsetsListener(container) { view, insets ->
            val safeInsets = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime(),
            )
            view.setPadding(safeInsets.left, safeInsets.top, safeInsets.right, safeInsets.bottom)
            insets
        }
        setContentView(container)
        verifySession(openFormIfNeeded = true)
    }

    @Composable
    private fun ConnectionHeader() {
        ChudTheme {
            Surface {
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Chud · ChatGPT connection", style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.chud_sign_in_identity), style = MaterialTheme.typography.bodySmall)
                        Text(stringResource(R.string.chud_service_credit), style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { finish() }) { Text("Close") }
                }
            }
        }
    }

    @Composable
    private fun ConnectionStep(current: Step) {
        Column(
            Modifier.widthIn(max = 380.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (current) {
                Step.Checking -> {
                    CircularProgressIndicator()
                    Text("Checking your ChatGPT session", style = MaterialTheme.typography.titleLarge)
                }
                Step.ExternalProvider -> {
                    Text("Choose another sign-in method", style = MaterialTheme.typography.titleLarge)
                    Text("This identity provider requires a separate browser session.")
                    Button(onClick = ::openProviderForm) { Text("Back to ChatGPT sign-in") }
                }
                is Step.Retry -> {
                    Text(current.message, style = MaterialTheme.typography.titleLarge)
                    Button(onClick = { verifySession() }) { Text("Check connection") }
                    TextButton(onClick = ::openProviderForm) { Text("Continue with ChatGPT") }
                }
                Step.ProviderForm -> Unit
            }
        }
    }

    private fun verifySession(openFormIfNeeded: Boolean = false) {
        if (check?.isActive == true || isFinishing) return
        show(Step.Checking)
        check = lifecycleScope.launch {
            try {
                source.session()
                CookieManager.getInstance().flush()
                setResult(RESULT_OK)
                finish()
            } catch (_: TimeoutCancellationException) {
                show(Step.Retry("ChatGPT took too long to respond."))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: ProviderReadFailure) {
                when {
                    failure.code == 401 && openFormIfNeeded -> openProviderForm()
                    failure.code == 401 -> show(Step.Retry("ChatGPT sign-in is still required."))
                    else -> show(Step.Retry("Chud couldn’t confirm the ChatGPT session."))
                }
            } catch (_: Exception) {
                show(Step.Retry("Chud couldn’t confirm the ChatGPT session."))
            }
        }
    }

    private fun openProviderForm() {
        val web = form ?: createForm().also {
            form = it
            container.addView(it, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        show(Step.ProviderForm)
        web.requestFocus()
        web.loadUrl(SIGN_IN)
    }

    private fun show(current: Step) {
        step = current
        connectionStatus.visibility = if (current == Step.ProviderForm) View.GONE else View.VISIBLE
        form?.visibility = if (current == Step.ProviderForm) View.VISIBLE else View.GONE
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createForm() = createProviderWebView(this).apply {
        id = R.id.live_chatgpt
        isFocusable = true
        isFocusableInTouchMode = true
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.isForMainFrame && handleNavigation(request.url.toString())

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (handleNavigation(url)) view.stopLoading()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame && step == Step.ProviderForm) {
                    show(Step.Retry("ChatGPT’s sign-in page couldn’t load."))
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (form === view) {
                    releaseForm()
                    if (step == Step.ProviderForm) show(Step.Retry("ChatGPT’s sign-in page closed."))
                }
                return true
            }
        }
    }

    private fun handleNavigation(url: String): Boolean {
        if (step != Step.ProviderForm) return true
        if (ChatGptDestination.isProviderSignInPage(url)) return false
        when {
            ChatGptDestination.requiresExternalIdentityProvider(url) -> show(Step.ExternalProvider)
            ChatGptDestination.inAppHost(url) != null -> verifySession()
            else -> show(Step.Retry("Chud couldn’t open that sign-in page."))
        }
        return true
    }

    private fun releaseForm() {
        form?.let { web ->
            (web.parent as? ViewGroup)?.removeView(web)
            web.destroy()
        }
        form = null
    }

    override fun onDestroy() {
        check?.cancel()
        source.close()
        releaseForm()
        super.onDestroy()
    }

    private companion object {
        const val SIGN_IN = "https://chatgpt.com/auth/login"
    }
}
