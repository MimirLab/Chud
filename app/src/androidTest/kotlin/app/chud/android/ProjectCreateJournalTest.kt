package app.chud.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.chud.core.provider.ProviderProject
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class ProjectCreateJournalTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "project-action-fixture-${UUID.randomUUID()}"
    private val root = File(context.noBackupFilesDir, name)
    private val scope = "a".repeat(64)
    private val project = ProviderProject("g-p-" + "1".repeat(32), "Synthetic new project")
    private fun intent() = ProjectCreateIntent(scope, 3, UUID.randomUUID().toString(), "Synthetic new project", true)
    @After fun clean() { root.deleteRecursively() }

    @Test fun unknownSurvivesRestartAndCannotBeClaimedCancelledOrOverwritten() = runBlocking {
        val value = intent()
        val journal = ProjectCreateJournal(context, name)
        journal.stage(value)
        assertTrue(journal.claim(value))
        val restored = ProjectCreateJournal(context, name)
        assertEquals(ProjectCreatePhase.UNKNOWN, restored.read(scope)?.phase)
        assertFalse(restored.claim(value))
        assertTrue(runCatching { restored.cancelReady(value) }.isFailure)
        assertTrue(runCatching { restored.stage(intent()) }.isFailure)
        assertNull(restored.read("b".repeat(64)))
        restored.reviewedUnknown(value)
        assertEquals(ProjectCreatePhase.READY, restored.stage(intent()).phase)
    }

    @Test fun concurrentGrantsAllowOnlyOneAndReceiptsRequireExactFreshIdentity() = runBlocking {
        val value = intent()
        ProjectCreateJournal(context, name).stage(value)
        val claims = (1..6).map { async(Dispatchers.Default) { ProjectCreateJournal(context, name).claim(value) } }.awaitAll()
        assertEquals(1, claims.count { it })
        val journal = ProjectCreateJournal(context, name)
        journal.receipt(value, ProjectCreateResult(project))
        assertTrue(runCatching { journal.confirm(value, project.copy(id = "g-p-" + "2".repeat(32))) }.isFailure)
        assertTrue(runCatching { journal.resolve(value) }.isFailure)
        journal.confirm(value, project.copy(title = "Renamed after creation"))
        assertEquals(ProjectCreatePhase.CONFIRMED, ProjectCreateJournal(context, name).read(scope)?.phase)
        journal.resolve(value)
        assertEquals(ProjectCreatePhase.RESOLVED, journal.read(scope)?.phase)
    }

    @Test fun readyCancellationIsLocalAndNamesAreEncryptedWithWorkspaceAssociatedData() = runBlocking {
        val value = intent()
        val journal = ProjectCreateJournal(context, name)
        journal.stage(value)
        val bytes = File(root, "$scope.bin").readBytes()
        assertFalse(bytes.toString(Charsets.UTF_8).contains(value.name))
        File(root, "${"b".repeat(64)}.bin").writeBytes(bytes)
        assertTrue(runCatching { journal.read("b".repeat(64)) }.isFailure)
        journal.cancelReady(value)
        assertFalse(journal.claim(value))
        val next = intent(); journal.stage(next); journal.claim(next)
        journal.receipt(next, ProjectCreateResult(refused = true))
        assertEquals(ProjectCreatePhase.REFUSED, journal.read(scope)?.phase)
    }
}
