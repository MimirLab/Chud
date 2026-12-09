package app.chud.android

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.chud.core.ChatGptDestination
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AndroidAppLinkContractTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    @Suppress("DEPRECATION")
    @Test fun theInstalledManifestHandlesOnlyDeclaredWebHostsAndTextSharing() {
        fun resolves(url: String) = context.packageManager.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addCategory(Intent.CATEGORY_BROWSABLE).setPackage(context.packageName), PackageManager.MATCH_DEFAULT_ONLY)
        for (host in ChatGptDestination.supportedLinkHosts) for (scheme in listOf("http", "https")) {
            val match = resolves("$scheme://$host/unsupported/synthetic")
            assertEquals(1, match.size); assertEquals(MainActivity::class.java.name, match.single().activityInfo.name)
            assertTrue(match.single().activityInfo.exported)
        }
        for (url in listOf("https://example.test/", "https://chatgpt.com.example.test/", "https://auth.openai.com/", "file:///synthetic", "content://synthetic")) {
            assertTrue(url, resolves(url).isEmpty())
        }
        val share = context.packageManager.queryIntentActivities(Intent(Intent.ACTION_SEND).setType("text/plain")
            .setPackage(context.packageName), PackageManager.MATCH_DEFAULT_ONLY)
        assertEquals(MainActivity::class.java.name, share.single().activityInfo.name)
    }

    @Test fun settingsIntentTargetsOnlyThisPackageAndTheSystemReportsItsDeclaredDomains() = runBlocking {
        val intent = AndroidAppLinkAccess.settingsIntent(context)
        assertEquals(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, intent.action)
        assertEquals("package:${context.packageName}", intent.dataString)
        val status = AndroidAppLinkAccess(context).read()
        assertEquals(ChatGptDestination.supportedLinkHosts, status.domains.keys)
        assertFalse(status.domains.values.contains(DomainAssociation.UNKNOWN))
        if (InstrumentationRegistry.getArguments().getString("expect-selected-links") == "true") {
            assertTrue(status.allowed)
            assertTrue(status.domains.values.all { it == DomainAssociation.SELECTED })
        }
    }
}
