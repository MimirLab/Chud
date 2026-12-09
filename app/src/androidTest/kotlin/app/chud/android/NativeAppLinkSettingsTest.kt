package app.chud.android

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import app.chud.core.ChatGptDestination
import app.chud.core.ChatGptSettingsPage
import java.io.File
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class NativeAppLinkSettingsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context get() = compose.activity
    private class Access : AppLinkAccess {
        var value = AppLinkState(true, ChatGptDestination.supportedLinkHosts.associateWith { DomainAssociation.NONE })
        var reads = 0; var opens = 0; var fails = false; var opensSuccessfully = true
        override suspend fun read(): AppLinkState { reads++; if (fails) error("Synthetic OS read failure"); return value }
        override fun openSettings(): Boolean { opens++; return opensSuccessfully }
    }
    private fun show(access: Access, openLink: () -> Unit = {}) {
        compose.setContent {
            val jobs = rememberCoroutineScope(); val state = remember { NativeWorkspaceState(ProjectFixtureFeed(), jobs) }
            LaunchedEffect(Unit) { state.showSettings(ChatGptSettingsPage.APP_LINKS) }
            ChudTheme() { state.settingsPage?.let { page ->
                NativeSettingsDialog(state, page, remember { AppearancePreferences(context) }, {}, openLink, access)
            } }
        }
    }
    private fun await(text: String) = compose.waitUntil(8_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    @Test fun domainStatusComesFromAndroidAndRefreshesAfterReturningFromSettings() {
        val access = Access(); show(access)
        await("Choose the domains Chud should open.")
        compose.onAllNodesWithText("Not selected").assertCountEquals(3)
        compose.onNodeWithText("Open Android settings").performScrollTo().performClick(); assertEquals(1, access.opens)
        // Opening settings itself is not evidence that the user selected a domain.
        compose.onAllNodesWithText("Selected in Android").assertCountEquals(0)
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        access.value = AppLinkState(true, mapOf("chatgpt.com" to DomainAssociation.SELECTED,
            "www.chatgpt.com" to DomainAssociation.NONE, "chat.openai.com" to DomainAssociation.VERIFIED))
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        await("Enabled for 2 of 3 domains.")
        compose.onNodeWithText("Selected in Android").assertExists(); compose.onNodeWithText("Verified by Android").assertExists()
        capture()
    }

    @Test fun globalOpeningOffIsNotReportedAsEnabledAndManualOpeningIsExplicit() {
        val access = Access().apply { value = AppLinkState(false, ChatGptDestination.supportedLinkHosts.associateWith { DomainAssociation.SELECTED }) }
        var manual = 0; show(access) { manual++ }
        await("Opening supported links is off in Android.")
        compose.onAllNodesWithText("Enabled for", substring = true).assertCountEquals(0)
        compose.onNodeWithText("Open a ChatGPT link").performScrollTo().performClick()
        assertEquals(1, manual); assertEquals(0, access.opens)
    }

    @Test fun unavailableStateAndSettingsLaunchFailuresHaveNativeRecovery() {
        val access = Access().apply { fails = true; opensSuccessfully = false }; show(access)
        await("Couldn’t read Android’s link settings.")
        compose.onAllNodesWithText("Verified by Android").assertCountEquals(0)
        compose.onNodeWithText("Open Android settings").performScrollTo().performClick()
        await("Android couldn’t open these settings.")
        access.fails = false; compose.onNodeWithText("Check again").performScrollTo().performClick()
        await("Choose the domains Chud should open."); compose.onAllNodesWithText("Not selected").assertCountEquals(3)
    }

    @kotlin.OptIn(ExperimentalTestApi::class)
    private fun capture() {
        if (InstrumentationRegistry.getArguments().getString("fixture-preview") != "true") return
        compose.onNodeWithText("chatgpt.com").performScrollTo(); compose.waitForIdle()
        File(context.cacheDir, "chud-fixture-app-links.png").outputStream().use {
            compose.onNodeWithTag("native_settings").captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
