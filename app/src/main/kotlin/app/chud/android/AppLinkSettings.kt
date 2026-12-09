package app.chud.android

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.verify.domain.DomainVerificationManager
import android.content.pm.verify.domain.DomainVerificationUserState
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.chud.core.ChatGptDestination
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class DomainAssociation(val label: String) {
    NONE("Not selected"), SELECTED("Selected in Android"), VERIFIED("Verified by Android"), UNKNOWN("Unavailable"),
}
internal data class AppLinkState(val allowed: Boolean, val domains: Map<String, DomainAssociation>)
internal interface AppLinkAccess {
    suspend fun read(): AppLinkState
    fun openSettings(): Boolean
}
internal class AndroidAppLinkAccess(private val context: Context) : AppLinkAccess {
    override suspend fun read(): AppLinkState = withContext(Dispatchers.IO) {
        val manager = context.getSystemService(DomainVerificationManager::class.java) ?: error("Unavailable")
        val state = manager.getDomainVerificationUserState(context.packageName) ?: error("No domains")
        AppLinkState(state.isLinkHandlingAllowed, ChatGptDestination.supportedLinkHosts.associateWith { host ->
            when (state.hostToStateMap[host]) {
                DomainVerificationUserState.DOMAIN_STATE_NONE -> DomainAssociation.NONE
                DomainVerificationUserState.DOMAIN_STATE_SELECTED -> DomainAssociation.SELECTED
                DomainVerificationUserState.DOMAIN_STATE_VERIFIED -> DomainAssociation.VERIFIED
                else -> DomainAssociation.UNKNOWN
            }
        })
    }

    override fun openSettings(): Boolean {
        for (action in listOf(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, Settings.ACTION_APPLICATION_DETAILS_SETTINGS)) {
            try {
                context.startActivity(settingsIntent(context, action))
                return true
            } catch (_: android.content.ActivityNotFoundException) { }
              catch (_: SecurityException) { }
        }
        return false
    }

    companion object {
        fun settingsIntent(context: Context, action: String = Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS) =
            Intent(action, Uri.fromParts("package", context.packageName, null)).apply {
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
    }
}

@Composable
internal fun AppLinkSettings(openLink: () -> Unit, access: AppLinkAccess? = null) {
    val context = LocalContext.current
    val source = remember(context, access) { access ?: AndroidAppLinkAccess(context) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var revision by remember(source) { mutableIntStateOf(0) }
    var state by remember(source) { mutableStateOf<AppLinkState?>(null) }
    var loading by remember(source) { mutableStateOf(false) }
    var error by remember(source) { mutableStateOf<String?>(null) }
    DisposableEffect(lifecycle, source) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) revision++ }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(source, revision) {
        loading = true
        try { state = source.read(); error = null }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = if (state == null) "Couldn’t read Android’s link settings." else "Couldn’t refresh. Shown settings may have changed." }
        finally { loading = false }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).testTag("app_link_settings"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Open ChatGPT links directly in Chud.", style = MaterialTheme.typography.bodyLarge)
        Text(when (val current = state) {
            null -> if (loading) "Checking Android settings…" else "Link settings are unavailable."
            else -> if (!current.allowed) "Opening supported links is off in Android."
                else {
                    val count = current.domains.values.count { it == DomainAssociation.SELECTED || it == DomainAssociation.VERIFIED }
                    if (count == 0) "Choose the domains Chud should open." else "Enabled for $count of ${ChatGptDestination.supportedLinkHosts.size} domains."
                }
        }, style = MaterialTheme.typography.bodyMedium)
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        for (host in ChatGptDestination.supportedLinkHosts) {
            Column {
                Text(host, style = MaterialTheme.typography.titleMedium)
                Text(state?.domains?.get(host)?.label ?: "Not checked", style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Text("Choose the ChatGPT domains in Android’s supported-link settings.", style = MaterialTheme.typography.bodyMedium)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(onClick = { if (!source.openSettings()) error = "Android couldn’t open these settings." }) { Text("Open Android settings") }
        TextButton(onClick = { revision++ }, enabled = !loading) { Text("Check again") }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        TextButton(onClick = openLink) { Text("Open a ChatGPT link") }
    }
}
