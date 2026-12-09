package app.chud.core.provider

import app.chud.core.ConversationPrivacy
import kotlin.test.*
import org.junit.Test

class ConversationPrivacyTest {
    private val scope = "a".repeat(64)
    private val id = "00000000-0000-4000-8000-000000000001"
    private fun thread(fields: String) = ProviderResponse.parse("""{"scope":"$scope","payload":{
        "conversation_id":"$id","current_node":"root","mapping":{"root":{}},$fields}}""").thread(id)

    @Test fun automaticPersistenceRequiresBothPositiveOrdinaryFacts() {
        for (temporary in listOf(null, false, true)) for (restricted in listOf(null, false, true)) {
            assertEquals(temporary == false && restricted == false, ConversationPrivacy(temporary, restricted).permitsAutomaticPersistence)
        }
    }

    @Test fun temporaryAndRestrictedFactsStayIndependentInTheNativeGraph() {
        assertEquals(ConversationPrivacy(true, false), thread(""""is_temporary_chat":true,"chud_privacy":{"restricted":false}""").privacy)
        assertEquals(ConversationPrivacy(false, true), thread(""""is_temporary_chat":false,"chud_privacy":{"restricted":true}""").privacy)
        assertTrue(thread(""""is_temporary_chat":false,"chud_privacy":{"restricted":false}""").privacy.permitsAutomaticPersistence)
    }

    @Test fun absentMalformedAndUnclassifiedFieldsCannotBecomeDurablePermission() {
        for (fields in listOf(""""title":"Fixture"""", """"is_temporary_chat":false,"gizmo_id":null""",
            """"is_temporary_chat":"false","chud_privacy":{"restricted":false}""",
            """"is_temporary_chat":false,"chud_privacy":{"restricted":"false"}""",
            """"is_temporary_chat":false,"chud_privacy":[]""")) {
            assertFalse(thread(fields).privacy.permitsAutomaticPersistence)
        }
    }

    @Test fun sharedSnapshotHasItsOwnQualifiedRetentionBoundary() {
        val response = ProviderResponse.parse("""{"scope":"$scope","payload":{
            "conversation_id":"$id","current_node":"root","mapping":{"root":{}},
            "is_public":true,"is_visible":true,"is_temporary_chat":true,"chud_privacy":{"restricted":true}}}""")
        assertEquals(ConversationPrivacy.Ordinary, response.sharedThread(id).privacy)
        assertFalse(response.thread(id).privacy.permitsAutomaticPersistence)
    }
}
