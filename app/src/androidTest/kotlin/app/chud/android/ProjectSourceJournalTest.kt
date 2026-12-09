package app.chud.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.chud.core.ReplyActionSource
import app.chud.core.ReplyActionTarget
import app.chud.core.provider.ProviderProjectSource
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class ProjectSourceJournalTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "source-journal-fixture-${UUID.randomUUID()}"
    private val scope = "a".repeat(64)
    private val target = ReplyActionTarget("00000000-0000-0000-0000-000000000001", "reply", "reply", "reply-source", "g-p-" + "1".repeat(32), ReplyActionSource("{\"content\":\"Synthetic private reply\"}", true))
    private val source = ProviderProjectSource("source-1", target.conversation, target.message, "Synthetic source")
    private fun intent(remove: ProviderProjectSource? = null) = ProjectSourceIntent(scope, 1, UUID.randomUUID().toString(), target, remove)
    @After fun clean() { File(context.noBackupFilesDir, name).deleteRecursively() }

    @Test fun concurrentClaimsGrantOnceAndUnknownSurvivesRestartWithoutRearming() = runBlocking {
        val value = intent(); val journal = ProjectSourceJournal(context, name); journal.stage(value)
        val grants = (1..5).map { async(Dispatchers.Default) { ProjectSourceJournal(context, name).claim(value) } }.awaitAll()
        assertEquals(1, grants.count { it })
        val restored = ProjectSourceJournal(context, name)
        assertEquals(ProjectSourcePhase.UNKNOWN, restored.read(scope)?.phase)
        assertFalse(restored.claim(value))
        assertTrue(runCatching { restored.stage(intent()) }.isFailure)
        assertTrue(runCatching { restored.cancel(value) }.isFailure)
    }
    @Test fun aKnownReceiptRequiresItsExactIdentityAndAnUnacknowledgedAddCanConfirmMembership() = runBlocking {
        val value = intent(); val journal = ProjectSourceJournal(context, name)
        journal.stage(value); journal.claim(value)
        assertTrue(runCatching { journal.receipt(value, ProjectSourceMutationResult(source.copy(message = "other"), false, true)) }.isFailure)
        journal.receipt(value, ProjectSourceMutationResult(source, false, true))
        assertTrue(runCatching { journal.confirm(value, source.copy(id = "other-id")) }.isFailure)
        journal.confirm(value, source)
        assertEquals(ProjectSourcePhase.CONFIRMED, ProjectSourceJournal(context, name).read(scope)?.phase)
        val next = intent(); journal.stage(next); journal.claim(next)
        journal.confirm(next, source)
        assertEquals(source, journal.read(scope)?.receipt)
    }
    @Test fun exactRemovalAndExplicitReviewDoNotTurnUnknownIntoAnUnsentRequest() = runBlocking {
        val journal = ProjectSourceJournal(context, name); val value = intent(source)
        journal.stage(value); journal.claim(value)
        assertTrue(runCatching { journal.confirm(value, source) }.isFailure)
        journal.confirm(value, null)
        val next = intent(); journal.stage(next); journal.claim(next); journal.reviewed(next)
        assertEquals(ProjectSourcePhase.REVIEWED, journal.read(scope)?.phase)
        assertFalse(journal.claim(next))
    }
    @Test fun ciphertextBindsTheWholeIntentToItsWorkspaceAndReadyCanCancelLocally() = runBlocking {
        val journal = ProjectSourceJournal(context, name); val value = intent(); journal.stage(value)
        val root = File(context.noBackupFilesDir, name); val bytes = File(root, "$scope.bin").readBytes()
        assertFalse(bytes.toString(Charsets.UTF_8).contains("Synthetic private reply"))
        val other = "b".repeat(64); File(root, "$other.bin").writeBytes(bytes)
        assertTrue(runCatching { journal.read(other) }.isFailure)
        journal.cancel(value); assertFalse(journal.claim(value))
    }
}
