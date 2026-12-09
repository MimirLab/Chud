package app.chud.core.provider

import app.chud.core.ReplyGeneration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProviderHistoryTest {
    private val id = "00000000-0000-4000-8000-a00000001025"
    private val scope = "a".repeat(64)

    @Test
    fun toolImageArtifactsKeepTheirPositionWithoutExposingTheToolBody() {
        val parsed = response("""{"current_node":"answer","mapping":{
            "prompt":{"message":{"id":"prompt","author":{"role":"user"},"content":"Create an image"}},
            "asset":{"parent":"prompt","message":{"id":"asset","author":{"role":"tool","name":"image_gen.text2im"},"recipient":"assistant",
                "content":{"content_type":"multimodal_text","parts":["Unqualified tool body",{"content_type":"image_asset_pointer","asset_pointer":"sediment://file_fixture","width":64,"height":64}]}}},
            "answer":{"parent":"asset","message":{"id":"answer","author":{"role":"assistant"},"channel":"final","content":"Image ready","end_turn":true}}
        }}""").thread(id)
        assertEquals(listOf("prompt", "asset", "answer"), parsed.visibleMessages().map { it.id })
        val image = parsed.visibleMessages()[1]
        assertEquals("tool", image.authorRole)
        assertEquals("sediment://file_fixture", image.blocks.single().image?.assetPointer)
        assertNull(image.blocks.single().displayText)
        assertNull(image.generation)
        assertNull(parsed.visibleAssistantReply("asset", "asset"))
        assertEquals(ProviderStreamStatus.UNKNOWN, response("""{"status":"NEW_PROVIDER_STATUS"}""").streamStatus())
        assertEquals(ProviderStreamStatus.STREAMING, response("""{"status":"IS_STREAMING"}""").streamStatus())
    }

    @Test
    fun progressAndToolsHaveNoReplyActionsAndHistoricalActivityFollowsTheSelectedBranch() {
        val parsed = response("""{"current_node":"answer","async_status":"UNREAD","mapping":{
            "root":{"message":null},"prompt":{"parent":"root","message":{"id":"prompt","author":{"role":"user"},"content":"Prompt"}},
            "progress":{"parent":"prompt","message":{"id":"progress","author":{"role":"assistant"},"channel":"commentary","status":"finished_successfully",
                "content":{"content_type":"text","parts":["Checking the references."]},"end_turn":true}},
            "thought":{"parent":"progress","message":{"id":"thought","author":{"role":"assistant"},"content":{"content_type":"thoughts",
                "thoughts":[{"summary":"Comparing sources.","finished":true}]}}},
            "tool":{"parent":"thought","message":{"id":"tool","author":{"role":"tool","name":"search"},"content":"Private tool body"}},
            "answer":{"parent":"tool","message":{"id":"answer","author":{"role":"assistant"},"channel":"final","content":"Final answer","end_turn":true}},
            "alternate":{"parent":"prompt","message":{"id":"alternate","author":{"role":"assistant"},"content":"Alternate answer","end_turn":true}},
            "flagged":{"parent":"prompt","message":{"id":"flagged","author":{"role":"assistant"},"content":"Unqualified reasoning body","metadata":{"reasoning_status":"is_reasoning"}}}
        }}""").thread(id)
        assertEquals(listOf("prompt", "answer"), parsed.visibleMessages().map { it.id })
        assertEquals("answer", parsed.completedReplyHead("prompt"))
        assertEquals("UNREAD", parsed.asyncStatus)
        val activity = parsed.activityGroups().getValue("prompt").map { it.entry.activity }
        assertEquals(listOf("Checking the references.", "Comparing sources.", null), activity.map { it.text })
        assertEquals("search result", activity.last().title)
        assertNull(parsed.visibleAssistantReply("progress", "progress"))
        assertNull(parsed.locateVisibleMessage("tool", "answer"))
        assertTrue(parsed.activityGroups("alternate").isEmpty())
        assertTrue(parsed.visibleMessages("flagged").none { it.id == "flagged" })
        assertTrue(parsed.activityGroups("flagged").isEmpty())
        assertEquals("prompt", parsed.latestPrompt()?.sourceMessageId)
        assertTrue(parsed.acceptsFollowPreview("prompt", "progress"))
        assertFalse(parsed.acceptsFollowPreview("prompt", "alternate"))
        assertFalse(parsed.acceptsFollowPreview("other-prompt", "progress"))
    }

    @Test
    fun streamNormalizationAndReadbackKeepExactInputAndCompletionBoundaries() {
        val assistant = """{"id":"source-answer","author":{"role":"assistant"},"content":{"content_type":"text","parts":["Visible fixture"]},"end_turn":true}"""
        val parsed = response("""{"current_node":"later-answer","mapping":{
            "root":{"message":null},
            "input":{"parent":"root","message":{"id":"source-input","author":{"role":"user"},"content":{"parts":["Exact fixture"]}}},
            "answer":{"parent":"input","message":$assistant},
            "next-user":{"parent":"answer","message":{"author":{"role":"user"},"content":"A later request"}},
            "next-answer":{"parent":"next-user","message":{"author":{"role":"assistant"},"content":"A later answer","end_turn":true}},
            "unanswered":{"parent":"root","message":{"id":"source-unanswered","author":{"role":"user"},"content":"Earlier fixture"}},
            "later-user":{"parent":"unanswered","message":{"author":{"role":"user"},"content":"Different request"}},
            "later-answer":{"parent":"later-user","message":{"author":{"role":"assistant"},"content":"Different answer","end_turn":true}},
            "stopped-input":{"parent":"root","message":{"author":{"role":"user"},"content":"Stop fixture"}},
            "stopped":{"parent":"stopped-input","message":{"author":{"role":"assistant"},"content":"Partial fixture","metadata":{"finish_details":{"type":"interrupted"}}}}
        }}""").thread(id)
        val streamed = response("""{"message":$assistant}""").streamMessage()
        assertEquals(parsed.visibleAssistantReply("answer", "source-answer")?.blocks, streamed.blocks)
        assertTrue(streamed.terminal)
        assertTrue(parsed.containsInput("source-input", "root", "Exact fixture"))
        assertFalse(parsed.containsInput("source-input", "wrong-parent", "Exact fixture"))
        assertFalse(parsed.containsInput("source-input", "root", "Changed fixture"))
        assertEquals("answer", parsed.completedReplyHead("source-input"))
        assertTrue(parsed.acceptsTurnPreview("source-input", "root", setOf("source-answer"), "answer"))
        assertFalse(parsed.acceptsTurnPreview("source-input", "root", emptySet(), "answer"))
        assertFalse(parsed.acceptsTurnPreview("source-input", "root", setOf("source-answer", "next-answer"), "next-answer"))
        assertTrue(parsed.acceptsTurnPreview("source-input", "root", emptySet(), "root"))
        assertFalse(parsed.acceptsTurnPreview("source-unanswered", "root", setOf("later-answer"), "later-answer"))
        assertNull(parsed.completedReplyHead("source-unanswered"))
        assertEquals("stopped", parsed.completedReplyHead("stopped-input"))
        assertTrue(response("""{"message":{"id":"hidden","author":{"role":"assistant"},"channel":"analysis","content":"Hidden fixture"}}""").streamMessage().isHidden)
    }

    @Test
    fun voiceSettingsKeepProviderSamplesAndValidateConfirmedSelection() {
        val catalogue = """{"selected":"arbor","voices":[
            {"id":"arbor","name":"Arbor","preview_url":"https://persistent.oaistatic.com/sample.mp3"},
            {"id":"other","name":"Other","preview_url":"https://persistent.oaistatic.com.evil.example/sample.mp3"}
        ]}"""
        val parsed = response(catalogue).voices()
        assertEquals("arbor", parsed.selected)
        assertEquals("persistent.oaistatic.com", parsed.voices.first().preview?.host)
        assertNull(parsed.voices.last().preview)
        assertFailsWith<IllegalArgumentException> {
            response("""{"outcome":"confirmed","catalogue":$catalogue}""").voiceUpdate("other")
        }
    }

    @Test
    fun modelGridSortsNumericallyAndRequiresAnEligiblePickerEntry() {
        val catalogue = response(
            """
            {"default_model_slug":"baseline","models":[
              {"slug":"sol","title":"GPT-6.2 Sol","default_effort":"standard","efforts":[{"id":"standard","label":"Standard"}]},
              {"slug":"astra","title":"GPT-6.10 Astra"},
              {"slug":"luna","title":"GPT-6.10 Luna"},
              {"slug":"tera","title":"GPT-6.10 Terra"},
              {"slug":"baseline","title":"GPT-6.2"}
            ],"versions":[
              {"label":"6.2 Sol","slugs":["sol"],"enabled":true},
              {"label":"6.10 Astra","slugs":["astra"],"enabled":true},
              {"label":"6.10 Luna","slugs":["luna"],"enabled":true,"disabled":true},
              {"label":"6.10 Terra","slugs":["tera"],"range":true,"enabled":true},
              {"label":"6.2","slugs":["baseline"],"enabled":true}
            ]}
            """,
        ).modelCatalogue()
        assertEquals(listOf("6.10", "6.2"), catalogue.releases.map { it.version })
        assertEquals(setOf(ModelTier.ASTRA), catalogue.releases.first().models.keys)
        assertFalse(catalogue.allows("luna"))
        assertFalse(catalogue.allows("tera"))
        assertEquals("standard", catalogue.releases.last().models[ModelTier.SOL]?.defaultEffort)
        assertEquals("GPT-6.2", catalogue.defaultModel?.title)
    }

    @Test
    fun modelGridHidesDuplicateOffersAndScopesEffortAvailability() {
        val catalogue = response(
            """
            {"default_model_slug":"sol-alias","work_efforts":["low","high","max"],"models":[
              {"slug":"sol","title":"GPT-6.2 Sol","work_mode":true,"efforts":[
                {"id":"min","label":"Light"},
                {"id":"standard","label":"Medium"},
                {"id":"extended","label":"High"},
                {"id":"max","label":"Max","available":false}
              ]},
              {"slug":"sol-alias","title":"6.2 Sol"},
              {"slug":"sol-hidden","title":"GPT-6.2 Sol"},
              {"slug":"sol-legacy","title":"GPT-6.2 Sol Legacy"},
              {"slug":"single","title":"Chat example","efforts":[
                {"id":"standard","label":"Standard"},
                {"id":"extended","label":"Extended","available":false}
              ]}
            ],"versions":[
              {"label":"6.2 Sol","slugs":["sol","sol-alias","sol-legacy"],"enabled":true},
              {"label":"Historical models","slugs":["sol-alias","single"],"enabled":true},
              {"label":"Hidden","slugs":["sol-hidden"],"disabled":true}
            ]}
            """,
        ).modelCatalogue()
        val primary = catalogue.releases.single().models.getValue(ModelTier.SOL)
        assertEquals("sol", primary.id)
        assertEquals(listOf("sol-legacy", "single"), catalogue.otherModels.map(ProviderModel::id))
        assertEquals("sol-alias", catalogue.defaultModel?.id)
        assertEquals("sol", catalogue.displayedId("sol-alias"))
        assertTrue(catalogue.allows("sol-alias"))
        assertFalse(catalogue.allows("sol-hidden"))
        assertEquals(listOf(true, false, true, false), primary.efforts.map(ProviderThinkingEffort::available))
        assertEquals(listOf(true, false), catalogue.otherModels.last().efforts.map(ProviderThinkingEffort::available))
        assertEquals(primary.efforts.first(), primary.effort("low"))
        assertEquals(primary.efforts[1], primary.effort("medium"))
        assertNull(primary.effort("ultra"))
    }

    @Test
    fun exactAncestryKeepsVisibleTextAndLeavesHiddenMessagesOut() {
        val parsed = response(
            """
            {"id":"$id","current_node":"b","mapping":{
              "root":{"message":null},
              "u":{"parent":"root","message":{"author":{"role":"user"},"content":"Prompt"}},
              "hidden":{"parent":"u","message":{"author":{"role":"assistant"},"content":{
                "content_type":"thoughts","parts":["Fixture hidden text"]
              }}},
              "a":{"parent":"u","message":{"id":"first-reply","author":{"role":"assistant"},"content":"First"}},
              "b":{"parent":"hidden","message":{"author":{"role":"assistant"},"content":"Selected"}}
            }}
            """.trimIndent()
        ).thread(id)

        assertEquals(listOf("b", "a"), parsed.heads)
        assertEquals(listOf("Prompt", "Selected"), parsed.visibleMessages().flatMap { message -> message.blocks.map { it.displayText } })
        assertEquals(listOf("u", "a"), parsed.visibleMessages("a").map { it.id })
        assertEquals("a", parsed.visibleAssistantReply("a", "first-reply")?.id)
        assertNull(parsed.visibleAssistantReply("a", "b"))
        assertNull(parsed.visibleAssistantReply("hidden", "hidden"))
        assertNull(parsed.visibleAssistantReply("u", "u"))
        assertEquals(ProviderMessageLocation("a", 1), parsed.locateVisibleMessage("first-reply", "b"))
        assertEquals(ProviderMessageLocation("a", 0), parsed.locateVisibleMessage("u", "a"))
        assertNull(parsed.locateVisibleMessage("hidden", "b"))
    }

    @Test
    fun archivedAndDuplicateRowsDoNotChangeProviderOffset() {
        val page = response(
            """{"total":8,"items":[{"id":"$id","title":"Fixture"},{"id":"$id"},{"id":"00000000-0000-4000-8000-a00000001026","archived":true}]}"""
        ).conversations(offset = 2, pageSize = 3)

        assertEquals(5, page.nextOffset)
        assertEquals(listOf(ProviderConversation(id, "Fixture")), page.items)
    }

    @Test
    fun sharedConversationUsesTheShareIdAndDisplaysOnlyTheSelectedSnapshot() {
        val parsed = response(
            """{"conversation_id":"$id","backing_conversation_id":"different","current_node":"public-reply","mapping":{
               "question":{"message":{"author":{"role":"user"},"content":"Question"}},
               "public-reply":{"parent":"question","message":{"author":{"role":"assistant"},"content":"Shared reply"}},
               "other-reply":{"parent":"question","message":{"author":{"role":"assistant"},"content":"Other branch"}}
            }}""",
        ).sharedThread(id)
        assertEquals(listOf("public-reply"), parsed.heads)
        assertEquals(listOf("question", "public-reply"), parsed.visibleMessages().map { it.id })
        assertNull(parsed.locateVisibleMessage("other-reply", parsed.selectedHead))
    }

    @Test
    fun projectPagesKeepCursorsAndValidateTheConversationMembership() {
        val project = "g-p-0123456789abcdef0123456789abcdef"
        val directory = response("""{"items":[{"id":"$project","title":"Writing"}],"cursor":"next"}""").projects()
        assertEquals(ProviderCursorPage(listOf(ProviderProject(project, "Writing")), "next"), directory)
        val threads = response("""{"items":[{"id":"$id","project":"$project","title":"Outline"}]}""").projectThreads(project)
        assertEquals(ProviderCursorPage(listOf(ProviderConversation(id, "Outline")), null), threads)
        assertFailsWith<IllegalArgumentException> {
            response("""{"items":[{"id":"$id","project":"g-p-1123456789abcdef0123456789abcdef"}]}""").projectThreads(project)
        }
    }

    @Test
    fun modelEffortsStayWithTheirModelAndRequireProviderLabels() {
        val models = response(
            """{"models":[
              {"slug":"adaptive","title":"Adaptive","efforts":[
                {"id":"standard","label":"Standard"},
                {"id":"extended","label":"Extended","description":"More time"},
                {"id":"extended","label":"Duplicate"},
                {"id":"invalid"}
              ]},
              {"slug":"fixed","title":"Fixed"}
            ]}""",
        ).models()

        assertEquals(
            listOf(ProviderThinkingEffort("standard", "Standard", null), ProviderThinkingEffort("extended", "Extended", "More time")),
            models.first().efforts,
        )
        assertEquals(emptyList(), models.last().efforts)
    }

    @Test
    fun titleUpdateRequiresTheExactConversationAndObservedRequestedTitle() {
        val confirmed = response("""{"id":"$id","outcome":"confirmed","observed":true,"title":"New title"}""").titleUpdate(id, "New title")
        assertEquals(ProviderTitleUpdate(ConversationTitleOutcome.CONFIRMED, ProviderConversation(id, "New title")), confirmed)
        assertFailsWith<IllegalArgumentException> {
            response("""{"id":"$id","outcome":"confirmed","observed":false}""").titleUpdate(id, "New title")
        }
        assertFailsWith<IllegalArgumentException> {
            response("""{"id":"$id","outcome":"confirmed","observed":true,"title":"Other title"}""").titleUpdate(id, "New title")
        }
        assertFailsWith<IllegalArgumentException> {
            response("""{"id":"00000000-0000-4000-8000-a00000001026","outcome":"confirmed","observed":true,"title":"New title"}""")
                .titleUpdate(id, "New title")
        }
    }

    @Test
    fun generationMetadataBelongsToTheExactVisibleAssistantReply() {
        val parsed = response(
            """{"id":"$id","current_node":"main","mapping":{
                 "user":{"message":{"author":{"role":"user"},"content":"Prompt","metadata":{"model_slug":"untrusted-user-model"}}},
                 "hidden":{"parent":"user","message":{"author":{"role":"assistant"},"content":{"content_type":"thoughts"},"metadata":{"model_slug":"hidden-model"}}},
                 "main":{"parent":"hidden","message":{"id":"assistant-main","author":{"role":"assistant"},"content":"Main reply",
                   "metadata":{"model_slug":"returned","resolved_model_slug":"resolved","requested_model_slug":"requested",
                     "default_model_slug":"default","thinking_effort":"extended","unrelated_field":"ignored"}}},
                 "alternate":{"parent":"user","message":{"id":"assistant-alternate","author":{"role":"assistant"},"content":"Alternate reply",
                   "metadata":{"resolved_model_slug":"other","requested_model_slug":" ","thinking_effort":{"raw":"high"}}}}
               }}""",
        ).thread(id)
        assertNull(parsed.visibleMessages().first().generation)
        assertNull(parsed.visibleAssistantReply("hidden", "hidden"))
        assertEquals(
            ReplyGeneration("returned", "resolved", "requested", "default", "extended"),
            parsed.visibleAssistantReply("main", "assistant-main")?.generation,
        )
        assertEquals(ReplyGeneration(null, "other", null, null, null), parsed.visibleMessages("alternate").last().generation)
    }

    @Test
    fun mismatchedConversationAndCyclicParentsAreRejected() {
        assertFailsWith<IllegalArgumentException> {
            response("""{"conversation_id":"00000000-0000-4000-8000-a00000001026","messages":[]}""").thread(id)
        }
        assertFailsWith<IllegalArgumentException> {
            response("""{"current_node":"a","mapping":{"a":{"parent":"b"},"b":{"parent":"a"}}}""").thread(id)
        }
    }

    private fun response(payload: String): ProviderResponse = ProviderResponse.parse("""{"scope":"$scope","payload":$payload}""")
}
