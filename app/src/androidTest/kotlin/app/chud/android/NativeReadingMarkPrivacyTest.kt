package app.chud.android

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import app.chud.core.ConversationPrivacy
import java.util.UUID
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class NativeReadingMarkPrivacyTest {
    private val base = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "reading-privacy-${UUID.randomUUID()}"
    private val context = object : ContextWrapper(base) {
        override fun getSharedPreferences(file: String, mode: Int) = base.getSharedPreferences(name, mode)
    }
    private fun mark(privacy: ConversationPrivacy, account: String = "fixture-account", conversation: String = "fixture-chat") =
        NativeReadingMark(context, account, conversation, privacy)

    @After fun cleanup() { base.deleteSharedPreferences(name) }

    @Test fun ordinaryPositionReopensOnlyAtItsExactAccountAndConversation() {
        mark(ConversationPrivacy.Ordinary).save("fixture-message", 17)
        assertEquals("fixture-message" to 17, mark(ConversationPrivacy.Ordinary).position)
        assertNull(mark(ConversationPrivacy.Ordinary, account = "other-account").position)
        assertNull(mark(ConversationPrivacy.Ordinary, conversation = "other-chat").position)
    }

    @Test fun privateAndUnknownPositionsWorkForTheVisitWithoutDiskEntries() {
        for (privacy in listOf(ConversationPrivacy(true, false), ConversationPrivacy(false, true), ConversationPrivacy.Unknown)) {
            val current = mark(privacy)
            current.save("private-fixture", 23)
            assertEquals("private-fixture" to 23, current.position)
            assertNull(mark(privacy).position)
            assertTrue(base.getSharedPreferences(name, 0).all.isEmpty())
        }
    }

    @Test fun downgradeRemovesTheOldDurableMarkWithoutPromotingVisitStateLater() {
        val current = mark(ConversationPrivacy.Ordinary)
        current.save("old-fixture", 9)
        current.updatePrivacy(ConversationPrivacy(true, false))
        assertTrue(base.getSharedPreferences(name, 0).all.isEmpty())
        current.save("visit-fixture", 44)
        current.updatePrivacy(ConversationPrivacy.Ordinary)
        assertEquals("visit-fixture" to 44, current.position)
        assertNull(mark(ConversationPrivacy.Ordinary).position)
        current.save("explicit-fixture", 45)
        assertEquals("explicit-fixture" to 45, mark(ConversationPrivacy.Ordinary).position)
    }

    @Test fun privateCleanupDoesNotEraseAnotherConversationsPosition() {
        mark(ConversationPrivacy.Ordinary, conversation = "other-chat").save("public-fixture", 5)
        val current = mark(ConversationPrivacy.Unknown)
        current.save("private-fixture", 12)
        current.clear()
        assertNull(current.position)
        assertEquals("public-fixture" to 5, mark(ConversationPrivacy.Ordinary, conversation = "other-chat").position)
    }
}
