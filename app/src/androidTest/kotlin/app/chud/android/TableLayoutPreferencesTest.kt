package app.chud.android

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.chud.core.ConversationPrivacy
import app.chud.core.ChatGptSettingsPage
import app.chud.core.provider.*
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.UUID
import java.io.File

class TableLayoutPreferencesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val file = "table-fixture-${UUID.randomUUID()}"
    @After fun clean() { listOf(file, "$file.tables").forEach(context::deleteSharedPreferences) }
    private fun reader(store: TableLayoutPreferences, account: String = "a", conversation: String = "thread",
        privacy: ConversationPrivacy = ConversationPrivacy.Ordinary) = TableLayoutReader(store, account, conversation, privacy)

    @Test fun savedChoicesSurviveRecreationStayScopedAndUseABoundedTextFreeStore() {
        val store = TableLayoutPreferences(context, file)
        store.selectDefault(TableLayout.TABLE)
        reader(store).select("private-message:table:1", TableLayout.ROWS)
        val reopened = TableLayoutPreferences(context, file)
        assertEquals(TableLayout.TABLE, reopened.defaultLayout)
        assertEquals(TableLayout.ROWS, reader(reopened).choice("private-message:table:1"))
        assertNull(reader(reopened, account = "b").choice("private-message:table:1"))
        assertNull(reader(reopened, conversation = "other").choice("private-message:table:1"))
        assertNull(reader(reopened).choice("private-message:table:2"))
        for (i in 0..TableLayoutPreferences.LIMIT) reader(reopened).select("table:$i", TableLayout.TABLE)
        val raw = context.getSharedPreferences(file, Context.MODE_PRIVATE).getString("choices", "[]")!!
        assertEquals(TableLayoutPreferences.LIMIT, JSONArray(raw).length())
        assertFalse(raw.contains("private-message")); assertFalse(raw.contains("thread")); assertFalse(raw.contains("table:"))
        val final = reader(TableLayoutPreferences(context, file))
        assertNull(final.choice("table:0")); assertEquals(TableLayout.TABLE, final.choice("table:${TableLayoutPreferences.LIMIT}"))
    }

    @Test fun temporaryUnknownAndRestrictedChoicesStayInTheVisitAndDowngradesRemoveSavedChoices() {
        for (privacy in listOf(ConversationPrivacy.Unknown, ConversationPrivacy(true, false), ConversationPrivacy(false, true))) {
            context.deleteSharedPreferences(file)
            val store = TableLayoutPreferences(context, file)
            val visit = reader(store, privacy = privacy)
            visit.select("table", TableLayout.TABLE)
            assertEquals(TableLayout.TABLE, visit.choice("table"))
            assertNull(reader(TableLayoutPreferences(context, file), privacy = privacy).choice("table"))
            visit.updatePrivacy(ConversationPrivacy.Ordinary)
            assertNull(reader(TableLayoutPreferences(context, file)).choice("table"))
        }
        val store = TableLayoutPreferences(context, file)
        val visit = reader(store); visit.select("table", TableLayout.ROWS)
        visit.updatePrivacy(ConversationPrivacy.Unknown)
        assertNull(reader(TableLayoutPreferences(context, file)).choice("table"))
    }

    @Test fun perTableChoicesSurviveLeavingTheReaderAndStreamingWhileTheDefaultAffectsOnlyUnchosenTables() {
        var store by mutableStateOf(TableLayoutPreferences(context, file).apply { selectDefault(TableLayout.ROWS) })
        var open by mutableStateOf(true)
        var tail by mutableStateOf("")
        val table = "| Part | Description |\n| --- | --- |\n| Bolts | A long explanation of the parts and how they fit together in the workshop. |"
        compose.setContent {
            val visit = remember(store, open) { reader(store) }
            CompositionLocalProvider(LocalTableLayoutPreferences provides store, LocalTableLayoutReader provides visit) { ChudTheme {
                Surface(color = MaterialTheme.colorScheme.background) { Column(Modifier.width(360.dp)) {
                    if (open) {
                        Box(Modifier.testTag("first_table")) { NativeMarkdown(table + tail, {}, tableOwner = "first-message") }
                        Box(Modifier.testTag("second_table")) { NativeMarkdown(table, {}, tableOwner = "second-message") }
                    }
                } }
            } }
        }
        fun inFirst(tag: String) = compose.onNode(hasTestTag(tag) and hasAnyAncestor(hasTestTag("first_table")))
        fun inSecond(tag: String) = compose.onNode(hasTestTag(tag) and hasAnyAncestor(hasTestTag("second_table")))
        compose.onNode(hasText("Table") and hasAnyAncestor(hasTestTag("first_table"))).performClick()
        inFirst("table_grid").assertIsDisplayed(); inSecond("table_rows").assertExists()
        compose.runOnIdle { tail = "\n| Tape | A second long explanation arrives as the stream continues. |" }
        inFirst("table_grid").assertIsDisplayed()
        compose.runOnIdle { open = false }; compose.waitForIdle()
        compose.runOnIdle { store = TableLayoutPreferences(context, file); open = true }
        inFirst("table_grid").assertIsDisplayed(); inSecond("table_rows").assertExists()
        compose.runOnIdle { store.selectDefault(TableLayout.TABLE) }
        inFirst("table_grid").assertExists(); inSecond("table_grid").assertExists()
        compose.runOnIdle { store.selectDefault(TableLayout.ROWS) }
        inFirst("table_grid").assertExists(); inSecond("table_rows").assertExists()
        compose.runOnIdle { store.resetSavedChoices() }
        inFirst("table_rows").assertExists()
    }

    @Test fun settingsOffersAutomaticTableAndRowsAndPersistsTheSelectedDefault() {
        val appearance = AppearancePreferences(context, file)
        val source = object : FixtureFeed() {
            override suspend fun list(offset: Int, scope: String?) = ProviderConversationPage("a".repeat(64), emptyList(), null)
            override suspend fun thread(id: String, scope: String): ProviderThread = error("Unexpected read")
            override suspend fun models(scope: String) = emptyList<ProviderModel>()
        }
        compose.setContent { ChudTheme {
            val jobs = rememberCoroutineScope()
            val workspace = remember { NativeWorkspaceState(source, jobs) }
            NativeSettingsDialog(workspace, ChatGptSettingsPage.APPEARANCE, appearance, {}, {})
        } }
        compose.onNodeWithText("Default table layout").assertIsDisplayed()
        compose.onNodeWithText("Rows", substring = false).performClick()
        compose.runOnIdle { assertEquals(TableLayout.ROWS, AppearancePreferences(context, file).tables.defaultLayout) }
        compose.onNodeWithText("Table", substring = false).performClick()
        compose.runOnIdle { assertEquals(TableLayout.TABLE, AppearancePreferences(context, file).tables.defaultLayout) }
        if (InstrumentationRegistry.getArguments().getString("fixture-preview") == "true")
            File(compose.activity.cacheDir, "chud-fixture-table-settings.png").outputStream().use {
                compose.onNodeWithTag("native_settings").captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        compose.onNodeWithText("Automatic", substring = false).performClick()
        compose.runOnIdle { assertEquals(TableLayout.AUTOMATIC, AppearancePreferences(context, file).tables.defaultLayout) }
    }

    @Test fun aWritingTableUsesTheSameChoiceInItsReplyPreviewAndExpandedBody() {
        val store = TableLayoutPreferences(context, file).apply { selectDefault(TableLayout.ROWS) }; val visit = reader(store)
        val source = ":::writing{id=\"doc\"}\n| Part | Description |\n| --- | --- |\n| Bolts | A long explanation of how these parts fit together and support the workshop. |\n:::"
        val message = org.json.JSONObject().put("id", "message").put("author", org.json.JSONObject().put("role", "assistant"))
            .put("content", org.json.JSONObject().put("content_type", "text").put("parts", JSONArray().put(source)))
        val block = ProviderResponse.parse(org.json.JSONObject().put("scope", "a".repeat(64))
            .put("payload", org.json.JSONObject().put("message", message)).toString()).streamMessage().blocks.single()
        val document = block.documents.single()
        var expanded by mutableStateOf(false)
        compose.setContent { ChudTheme {
            CompositionLocalProvider(LocalTableLayoutPreferences provides store, LocalTableLayoutReader provides visit) {
                Column(Modifier.width(360.dp)) {
                    if (expanded) NativeMarkdown(requireNotNull(document.content), {}, tableOwner = "writing:message:doc")
                    else NativeMarkdown(block.displayText.orEmpty(), {}, documents = block.documents, tableOwner = "message:message:block:0", writingTableOwner = "writing:message")
                }
            }
        } }
        compose.onNodeWithText("Table", substring = false).performClick()
        compose.onNodeWithTag("table_grid").assertExists()
        compose.runOnIdle { expanded = true }
        compose.onNodeWithTag("table_grid").assertExists()
        compose.onNodeWithText("Rows", substring = false).performClick()
        compose.runOnIdle { expanded = false }
        compose.onNodeWithTag("table_rows").assertExists()
    }
}
