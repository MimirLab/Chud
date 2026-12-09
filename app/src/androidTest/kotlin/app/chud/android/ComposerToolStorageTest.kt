package app.chud.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.chud.core.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class ComposerToolStorageTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "tools-storage-fixture-${UUID.randomUUID()}"
    private val address = ComposerAddress("a".repeat(64))
    @After fun cleanup() {
        File(context.noBackupFilesDir, name).deleteRecursively(); File(context.noBackupFilesDir, "$name-copy").deleteRecursively(); context.deleteDatabase("$name.db")
    }
    @Test fun toolModelEffortAndFilesPersistIndependentlyAndSnapshotsKeepTheirOwnChoice() = runBlocking {
        val store = ComposerDraftStore(context, name); val copy = ComposerDraftStore(context, "$name-copy")
        val search = ComposerToolChoice("search", "Web search"); val image = ComposerToolChoice("picture_v2", "Create image")
        val model = ComposerModelChoice("synthetic-model", "Synthetic model", "high", "High")
        val file = store.stage(address, "synthetic.txt", "text/plain", "Synthetic file".byteInputStream())
        store.tool(address, search); store.choose(address, model)
        val original = store.read(address); assertEquals(search, original.tool); assertEquals(listOf(file), original.attachments)
        store.snapshotTo(address, copy, original, UUID.randomUUID().toString())
        store.choose(address, model.copy(model = "another-model", title = "Another model")); store.tool(address, image)
        val reopened = ComposerDraftStore(context, name).read(address)
        assertEquals(image, reopened.tool); assertEquals("high", reopened.choice?.effort); assertEquals(listOf(file), reopened.attachments)
        assertEquals(search, copy.read(address).tool)
        assertNull(store.read(ComposerAddress("b".repeat(64))).tool)
        store.tool(address, null); assertNull(store.read(address).tool); assertEquals(reopened.choice, store.read(address).choice)
    }
    @Test fun stagedTurnsReopenTheExactToolAndMalformedToolObjectsCannotDowngradeToAutomatic() {
        val tool = ComposerToolChoice("search", "Web search")
        val scope = TurnScope(ConversationKey(address.scope, address.scope, "00000000-0000-4000-8000-000000000092"), 1)
        val request = TurnRequest("00000000-0000-4000-8000-000000000093", scope, "parent", "Synthetic request",
            TurnConfiguration("synthetic-model", "high", true, null, tool = tool))
        SqliteTurnJournal(context, "$name.db").use { journal -> journal.activate(scope); journal.stage(request) }
        SqliteTurnJournal(context, "$name.db").use { journal -> assertEquals(tool, journal.read(scope, request.operationId)?.request?.configuration?.tool) }
        assertNull(JSONObject().composerTool())
        assertThrows(IllegalArgumentException::class.java) { JSONObject().put("tool", "search").composerTool() }
        assertThrows(IllegalArgumentException::class.java) { JSONObject().put("tool", JSONObject().put("id", "search").put("title", 7)).composerTool() }
    }
}
