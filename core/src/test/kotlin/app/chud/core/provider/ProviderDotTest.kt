package app.chud.core.provider

import kotlin.test.*
import org.junit.Test

class ProviderDotTest {
    private fun response(edit: (com.google.gson.JsonObject) -> Unit = {}) : ProviderResponse {
        val result = ProviderResponse.parse("""{"scope":"${"a".repeat(64)}","payload":{
          "profile":{"id":"fixture-account~fixture-dot","active_root_thread_id":"00000000-0000-4000-8000-000000000061","display_name":"Fixture Dot"},
          "record":{"id":"fixture-account~fixture-dot","messaging_room_id":"fixture-room","is_paused":false},
          "room":{"id":"fixture-room","creator_account_user_id":"fixture-owner"},
          "page":{"items":[
            {"id":"second","created_at":"2026-12-07T12:00:02Z","account_user_id":"fixture-dot","content":{"text":"Answer","attachments":[{"id":"opaque","name":"Fixture.txt","future_field":{"exact":true}}]}},
            {"id":"first","created_at":"2026-12-07T12:00:01Z","account_user_id":"fixture-owner","content":{"text":"Question"}},
            {"id":"deleted","created_at":"2026-12-07T12:00:03Z","account_user_id":"fixture-owner","deleted_at":"2026-12-07T12:00:04Z","content":{"text":"Removed"}}
          ]}
        }}""")
        edit(result.payload)
        return result
    }

    @Test fun preservesSeparateIdentityOriginalAttachmentsAndChronologicalVisibleMessages() {
        val dot = response().dot()
        assertEquals("a".repeat(64), dot.scope)
        assertEquals("fixture-account~fixture-dot", dot.identity.dot)
        assertEquals("fixture-room", dot.identity.room)
        assertEquals(listOf("first", "second"), dot.messages.map { it.id })
        assertEquals("Question", dot.messages.first().text)
        val attachment = dot.messages.last().attachments.single()
        assertEquals("Fixture.txt", attachment.name)
        assertTrue(com.google.gson.JsonParser.parseString(attachment.originalPayload).asJsonObject["future_field"].asJsonObject["exact"].asBoolean)
        assertFalse(dot.paused)
    }

    @Test fun rejectsMismatchedDotAndRoomRatherThanCombiningTheirContent() {
        for ((part, key, wrong) in listOf(Triple("record", "id", "other~dot"), Triple("room", "id", "another-room"))) {
            assertFails { response { it[part].asJsonObject.addProperty(key, wrong) }.dot() }
        }
    }

    @Test fun rejectsPathLikeOrTruncatedIdentitiesAndNonBooleanPause() {
        for ((part, key, wrong) in listOf(Triple("profile", "id", "../dot"), Triple("profile", "active_root_thread_id", "../thread"),
            Triple("record", "messaging_room_id", "room/other"), Triple("record", "is_paused", "false"),
            Triple("room", "creator_account_user_id", "x".repeat(513)))) {
            assertFails { response { it[part].asJsonObject.addProperty(key, wrong) }.dot() }
        }
    }

    @Test fun rejectsConflictingDuplicateMessageIdsAndInvalidTimes() {
        assertFails { response { p -> val rows=p["page"].asJsonObject["items"].asJsonArray; rows.add(rows[0].deepCopy()) }.dot() }
        assertFails { response { it["page"].asJsonObject["items"].asJsonArray[0].asJsonObject.addProperty("created_at", "yesterday") }.dot() }
    }

    @Test fun unknownContentRemainsAvailableWithoutInventingTextOrDownloadAuthority() {
        val dot = response { it["page"].asJsonObject["items"].asJsonArray[0].asJsonObject.add("content",
            com.google.gson.JsonParser.parseString("""{"future_blocks":[{"kind":"new-widget","body":"source"}]}""")) }.dot()
        val message = dot.messages.last()
        assertNull(message.text)
        assertTrue(message.attachments.isEmpty())
        assertEquals("new-widget", com.google.gson.JsonParser.parseString(message.originalPayload).asJsonObject["content"].asJsonObject["future_blocks"].asJsonArray[0].asJsonObject["kind"].asString)
    }

    @Test fun rejectsOversizedPageAndTextWithoutSilentlyTruncatingTheMessage() {
        val oversized = response { p ->
            val rows=p["page"].asJsonObject["items"].asJsonArray
            val prototype=rows[0].deepCopy().asJsonObject
            rows.removeAll { true }
            repeat(33) { n -> rows.add(prototype.deepCopy().apply { addProperty("id", "message-$n") }) }
        }
        assertFailsWith<IllegalArgumentException> { oversized.dot() }
        assertFails { response { it["page"].asJsonObject["items"].asJsonArray[0].asJsonObject["content"].asJsonObject.addProperty("text", "x".repeat(512*1024+1)) }.dot() }
    }
}
