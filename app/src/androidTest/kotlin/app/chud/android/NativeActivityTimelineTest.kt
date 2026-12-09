package app.chud.android

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.chud.core.provider.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class NativeActivityTimelineTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun rows() = emptyList<ActivityEntry>().receiveActivities(listOf(
        ProviderActivity("group", ActivityKind.GROUP, "Used Library and searched the web", ActivityState.ACTIVE),
        ProviderActivity("read", ActivityKind.TOOL, "Reading a synthetic reference", ActivityState.INACTIVE,
            sourceMessageId = "synthetic-source", callId = "opaque-call-id", parentActivityKey = "group"),
        ProviderActivity("nested", ActivityKind.GROUP, "Checking implementation details", ActivityState.ACTIVE, parentActivityKey = "group"),
        ProviderActivity("nested-read", ActivityKind.TOOL, "Comparing lifecycle designs", ActivityState.ACTIVE, parentActivityKey = "nested"),
        ProviderActivity("search", ActivityKind.TOOL, "Checking Android documentation", ActivityState.INACTIVE, parentActivityKey = "group"),
    ), 10).activityRows()

    @Test fun liveGroupsRemainReadableAndCompletionUsesTheReportedDurationWithExplicitDisclosure() {
        var live by mutableStateOf(true)
        var clock by mutableStateOf(ActivityClock())
        compose.setContent { ChudTheme() { Surface(Modifier.fillMaxSize()) { Column(Modifier.padding(horizontal = 16.dp)) { NativeActivityTimeline(rows(), live, {}, clock = clock) } } } }
        compose.onNodeWithText("Thinking").assertIsDisplayed()
        compose.onNodeWithText("Reading a synthetic reference").assertIsDisplayed()
        compose.onNodeWithText("Comparing lifecycle designs").assertIsDisplayed()
        compose.onNodeWithText("opaque-call-id").assertDoesNotExist()
        compose.onNodeWithText("Checking implementation details").performClick()
        compose.onNodeWithText("Comparing lifecycle designs").assertDoesNotExist()
        compose.runOnIdle { live = false; clock = ActivityClock(1_000_000, 1_132_000, 132_000, ActivityState.COMPLETE) }
        compose.onNodeWithText("Worked 2m 12s").assertIsDisplayed().performClick()
        compose.onNodeWithText("Reading a synthetic reference").assertIsDisplayed()
        compose.onNodeWithText("Comparing lifecycle designs").assertDoesNotExist()
        compose.onNodeWithText("Checking implementation details").performClick()
        compose.onNodeWithText("Comparing lifecycle designs").assertIsDisplayed()
        if (InstrumentationRegistry.getArguments().getString("fixture-preview") == "true") {
            val context = ApplicationProvider.getApplicationContext<Context>()
            compose.mainClock.advanceTimeBy(500)
            compose.waitForIdle()
            val bitmap = compose.onNodeWithTag("native_activity").captureToImage().asAndroidBitmap()
            File(context.cacheDir, "chud-activity-tree-fixture.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        }
        compose.onNodeWithContentDescription("Inspect Reading a synthetic reference activity").performClick()
        compose.onNodeWithText("opaque-call-id").assertDoesNotExist()
        compose.onNodeWithText("synthetic-source").assertDoesNotExist()
        compose.onNodeWithText("2m 12s").assertIsDisplayed()
        compose.onNodeWithText("Inactive").assertIsDisplayed()
        compose.onNodeWithText("Close activity").performClick()
        compose.onAllNodes(hasContentDescription("Copy reply") and hasAnyAncestor(hasTestTag("native_activity"))).assertCountEquals(0)
        compose.onAllNodes(hasText("Read aloud") and hasAnyAncestor(hasTestTag("native_activity"))).assertCountEquals(0)
    }

    @Test fun anUnconfirmedEndDoesNotClaimWorkedAndACompletedEmptyGroupHasNoFakeDuration() {
        var live by mutableStateOf(false)
        var clock by mutableStateOf(ActivityClock())
        compose.setContent { ChudTheme() { Surface(Modifier.fillMaxSize()) { Column(Modifier.padding(horizontal = 16.dp)) { NativeActivityTimeline(rows(), live, {}, clock = clock) } } } }
        compose.onNodeWithText("Activity", substring = false).assertIsDisplayed()
        compose.onNodeWithText("Worked", substring = true).assertDoesNotExist()
        compose.runOnIdle { live = true }
        compose.onNodeWithText("Thinking").assertIsDisplayed()
        compose.runOnIdle { live = false; clock = ActivityClock(state = ActivityState.COMPLETE) }
        compose.onNodeWithText("Worked", substring = false).assertIsDisplayed()
        assertEquals("0s", activityDuration(0))
        assertEquals("1h 2m 3s", activityDuration(3_723_000))
    }
}
