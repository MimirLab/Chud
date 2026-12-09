package app.chud.core.provider

import app.chud.core.PromptEdit
import kotlin.test.*

class PromptEditingTest {
    private val id = "00000000-0000-4000-8000-a00000001025"
    private fun thread(message: String = prompt, extra: String = "", origin: String = "chat", head: String = "reply") =
        ProviderResponse.parse("""{"scope":"${"a".repeat(64)}","payload":{"conversation_origin":"$origin","current_node":"$head","mapping":{
            "root":{"message":null},"input":{"parent":"root","message":$message},
            "reply":{"parent":"input","message":{"id":"answer","author":{"role":"assistant"},"content":"Original answer","end_turn":true}},
            "other":{"parent":"root","message":{"id":"other-source","author":{"role":"user"},"content":"Other branch"}}$extra}}}""").thread(id)

    @Test fun sourceSnapshotPreservesTheSelectedAncestryAndOriginalBranch() {
        val original = thread()
        val edit = assertNotNull(original.promptEdit("input"))
        assertEquals("root", edit.parent)
        assertEquals("source-input", edit.message)
        assertEquals("Original prompt", original.visibleMessages().first().editablePrompt?.text)
        assertEquals(edit, PromptEdit.parseJson(edit.toJson()))
        assertNull(original.promptEdit("input", "other"))
        assertNull(original.promptEdit("reply"))
        assertNull(original.copy(archived = true).promptEdit("input"))
        val branched = thread(extra = """, "edited":{"parent":"root","message":{"id":"edit-operation","author":{"role":"user"},"content":"Edited prompt"}}""", head = "edited")
        assertTrue(branched.retainsEditSource(edit))
        assertTrue(branched.containsInput("edit-operation", "root", "Edited prompt"))
        assertEquals(listOf("source-input", "answer"), branched.visibleMessages("reply").map { it.sourceMessageId })
        assertFalse(branched.containsInput("edit-operation", "input", "Edited prompt"))
    }

    @Test fun contentAndAttachmentChangesRequireReviewButJsonKeyOrderDoesNot() {
        val edit = assertNotNull(thread().promptEdit("input"))
        assertFalse(thread(prompt.replace("Original prompt", "Changed prompt")).retainsEditSource(edit))
        val reordered = """{"metadata":{"attachments":[]},"content":{"parts":["Original prompt"],"content_type":"text"},"author":{"role":"user"},"id":"source-input"}"""
        assertTrue(thread(reordered).retainsEditSource(edit))
        assertFalse(thread(prompt.replace("[]", "[{\"id\":\"file_changed\"}]")).retainsEditSource(edit))
        assertFalse(thread(origin = "tpp").retainsEditSource(edit))
    }

    @Test fun anEditedReceiptMustRetainItsOwnFilesRatherThanBorrowAnotherBranchs() {
        val source = prompt.replace("[]", "[{\"id\":\"file_original\",\"name\":\"Fixture.txt\",\"mime_type\":\"text/plain\"}]")
        val original = thread(source)
        val edit = assertNotNull(original.promptEdit("input"))
        fun saved(message: String) = thread(source, extra = """, "edited":{"parent":"root","message":$message}""", head = "edited")
        val retained = source.replace("source-input", "edited-source").replace("Original prompt", "Edited prompt")
        assertTrue(saved(retained).retainsEditedAttachments(edit, "edited-source"))
        assertFalse(saved(retained.replace("file_original", "file_different")).retainsEditedAttachments(edit, "edited-source"))
        assertFalse(saved(retained.replace("Fixture.txt", "Other.txt")).retainsEditedAttachments(edit, "edited-source"))
        assertFalse(saved(prompt.replace("source-input", "edited-source")).retainsEditedAttachments(edit, "edited-source"))
    }

    @Test fun imageAndFileSourcesAreRetainedWithoutGivingSpecialMessagesEditAuthority() {
        val image = """{"id":"source-input","author":{"role":"user"},"content":{"content_type":"multimodal_text","parts":[{"content_type":"image_asset_pointer","asset_pointer":"sediment://file_fixture","width":32,"height":16},"Describe"]},"metadata":{"attachments":[{"id":"file_fixture","name":"Fixture.png","mime_type":"image/png"}]}}"""
        val parsed = thread(image)
        val edit = assertNotNull(parsed.promptEdit("input"))
        assertEquals("Describe", parsed.visibleMessages().first().editablePrompt?.text)
        assertTrue(edit.source.contains("sediment://file_fixture"))
        for (metadata in listOf("\"is_visually_hidden_from_conversation\":true", "\"targeted_reply\":\"Target\"", "\"attachments\":[{\"is_big_paste\":true}]")) {
            assertNull(thread(prompt.replace("\"attachments\":[]", metadata)).promptEdit("input"))
        }
        assertNull(thread(prompt.replace("\"Original prompt\"", "23")).promptEdit("input"))
        assertNull(thread(prompt.replace("\"text\"", "\"unknown\"")).promptEdit("input"))
    }

    @Test fun workEditsKeepTheOriginalParentAndUseTheUserNodeAsTheirSubmissionParent() {
        val source = prompt.replace("source-input", "input")
        val original = thread(source, origin = "tpp")
        val edit = assertNotNull(original.promptEdit("input"))
        assertEquals(app.chud.core.PromptEditMode.WORK_FOLLOWUP, edit.mode)
        assertEquals("root", edit.parent)
        assertEquals("input", edit.submissionParent)
        assertTrue(original.canSubmitEdit(edit))
        val saved = thread(source, origin = "tpp", head = "edited", extra = """,
            "edited":{"parent":"input","message":{"id":"edit-operation","author":{"role":"user"},"content":"Revised Work prompt"}}""")
        assertTrue(saved.retainsEditSource(edit))
        assertFalse(saved.canSubmitEdit(edit))
        assertNull(saved.promptEdit("input", "reply"))
        val reviewed = assertNotNull(saved.promptEdit("input"))
        assertEquals("edited", reviewed.head)
        assertTrue(saved.canSubmitEdit(reviewed))
        assertTrue(saved.containsInput("edit-operation", "input", "Revised Work prompt"))
        assertFalse(saved.containsInput("edit-operation", "root", "Revised Work prompt"))
        assertEquals(listOf("input", "answer"), saved.visibleMessages("reply").map { it.sourceMessageId })
        val configured = app.chud.core.TurnConfiguration("work-model", "high", true, id, promptEdit = edit)
        val scope = app.chud.core.TurnScope(app.chud.core.ConversationKey("account", "workspace", id), 3)
        app.chud.core.TurnRequest("new-input", scope, "input", "Revised", configured)
        assertFailsWith<IllegalArgumentException> { app.chud.core.TurnRequest("new-input", scope, "root", "Revised", configured) }
        assertFailsWith<IllegalArgumentException> { app.chud.core.TurnRequest("new-input", scope, "input", "Revised", configured.copy(workMode = false)) }
        assertNull(thread(source.replace("\"attachments\":[]", "\"codex_optimistic_steering_user\":true"), origin = "tpp").promptEdit("input"))
        assertNull(thread(origin = "tpp").promptEdit("input")) // Different node/source IDs are not this provider contract.
    }

    @Test fun editCodecDefaultsOldChatRequestsWithoutReinterpretingThemAsWork() {
        val chat = assertNotNull(thread().promptEdit("input"))
        val old = com.google.gson.JsonParser.parseString(chat.toJson()).asJsonObject.apply { remove("mode") }.toString()
        assertEquals(chat, PromptEdit.parseJson(old))
        val work = assertNotNull(thread(prompt.replace("source-input", "input"), origin = "tpp").promptEdit("input"))
        assertEquals(work, PromptEdit.parseJson(work.toJson()))
        assertFailsWith<IllegalArgumentException> { PromptEdit.parseJson(work.toJson().replace("WORK_FOLLOWUP", "UNKNOWN_MODE")) }
    }

    companion object {
        private const val prompt = """{"id":"source-input","author":{"role":"user"},"content":{"content_type":"text","parts":["Original prompt"]},"metadata":{"attachments":[]}}"""
    }
}
