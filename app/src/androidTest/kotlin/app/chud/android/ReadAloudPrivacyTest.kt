package app.chud.android

import android.content.Context
import android.content.ContextWrapper
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import app.chud.core.ConversationPrivacy
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

@OptIn(UnstableApi::class)
class ReadAloudPrivacyTest {
    private val base = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "audio-privacy-${UUID.randomUUID()}"
    private val root = File(base.cacheDir, name).apply { mkdirs() }
    private val context = object : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getCacheDir() = root
        override fun getNoBackupFilesDir() = root
        override fun getSharedPreferences(file: String, mode: Int) = base.getSharedPreferences(name, mode)
    }
    private val database = "$name.db"
    private val store = ReadAloudQueueStore(context, database)
    private val files = ReadAloudFiles(context)
    private val scope = "fixture-workspace"
    private val ordinary = ReadAloudItem(ReadAloudTarget(scope, "fixture-chat", "first"), "v1", "First", privacy = ConversationPrivacy.Ordinary)
    private val temporary = ordinary.copy(target = ordinary.target.copy(message = "temporary"), privacy = ConversationPrivacy(true, false))
    private val restricted = ordinary.copy(target = ordinary.target.copy(message = "restricted"), privacy = ConversationPrivacy(false, true))

    @After fun cleanup() {
        base.deleteDatabase(database)
        base.deleteSharedPreferences(name)
        root.deleteRecursively()
    }

    @Test fun mixedQueueKeepsItsVisitOrderButOnlyOrdinaryEntriesSurviveReopen() = runBlocking<Unit> {
        val second = ordinary.copy(target = ordinary.target.copy(message = "second"))
        val unknown = ordinary.copy(target = ordinary.target.copy(message = "unknown"), privacy = ConversationPrivacy.Unknown)
        val all = listOf(ordinary, temporary, second, restricted, unknown)
        assertEquals(all, store.update(scope) { all })
        assertEquals(all, store.load(scope).entries)
        val reopened = ReadAloudQueueStore(context, database).load(scope).entries
        assertEquals(listOf(ordinary, second).map { it.copy(name = "") }, reopened)
        context.openOrCreateDatabase(database, 0, null).use { db ->
            db.rawQuery("SELECT COUNT(*) FROM listening_queue WHERE message IN ('temporary','restricted','unknown')", null).use {
                assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0))
            }
        }
        store.forgetSession()
        assertEquals(reopened, store.load(scope).entries)
    }

    @Test fun anotherStoreCanUpdateDurableEntriesWithoutErasingTheVisitQueue() = runBlocking<Unit> {
        store.update(scope) { listOf(ordinary, temporary) }
        val other = ReadAloudQueueStore(context, database)
        val second = ordinary.copy(target = ordinary.target.copy(message = "second"))
        other.update(scope) { listOf(second) }
        assertEquals(listOf(temporary, second.copy(name = "")), store.load(scope).entries)
        store.update(scope) { it.filterNot(temporary::sameReply) }
        assertEquals(listOf(second), other.load(scope).entries)
    }

    @Test fun legacyMigrationDoesNotClaimPrivacyAndFreshPrivateClassificationRemovesItsStoredReference() = runBlocking<Unit> {
        context.openOrCreateDatabase(database, 0, null).use { db ->
            db.execSQL("CREATE TABLE listening_queue(scope TEXT NOT NULL,ordinal INTEGER NOT NULL,conversation TEXT NOT NULL,message TEXT NOT NULL,node TEXT NOT NULL,revision TEXT NOT NULL,PRIMARY KEY(scope,ordinal),UNIQUE(scope,conversation,message,revision))")
            db.execSQL("CREATE TABLE listening_options(scope TEXT PRIMARY KEY NOT NULL,speed REAL NOT NULL)")
            db.execSQL("INSERT INTO listening_queue VALUES(?,0,?,?,?,?)", arrayOf(scope, ordinary.target.conversation, ordinary.target.message, ordinary.node, ordinary.revision))
            db.version = 1
        }
        val loaded = store.load(scope).entries.single()
        assertEquals(ConversationPrivacy.Unknown, loaded.privacy)
        assertFalse(loaded.privacy.permitsAutomaticPersistence)
        store.update(scope) { listOf(loaded.copy(privacy = ConversationPrivacy(true, false))) }
        assertEquals(1, store.load(scope).entries.size)
        assertTrue(ReadAloudQueueStore(context, database).load(scope).entries.isEmpty())
        store.forgetSession()
        assertTrue(store.load(scope).entries.isEmpty())
        context.openOrCreateDatabase(database, 0, null).use { assertEquals(2, it.version) }
    }

    @Test fun privatePolicyIgnoresOldSavedBytesAndRemovesCheckpointsEvenAfterALateOldWrite() = runBlocking<Unit> {
        var retained: File? = null
        files.prepare(ordinary).use { capture ->
            capture.write(silentWav(1)); capture.finish(); files.save(ordinary, capture)
        }
        files.prepare(ordinary).use { retained = it.retainedFile }
        files.position(ordinary)
        files.savePosition(ordinary, 300) { error("Fixture position write failed") }.join()
        assertEquals(300L, files.position(ordinary))
        val privateItem = ordinary.copy(privacy = ConversationPrivacy(true, false))
        val freshFiles = ReadAloudFiles(context)
        assertEquals(0L, freshFiles.position(privateItem))
        files.savePosition(ordinary, 700) { error("A stale write should be suppressed") }.join()
        // Inspect before another private read could hide an incorrectly committed write.
        assertTrue(base.getSharedPreferences(name, 0).all.isEmpty())
        files.prepare(privateItem).use { capture ->
            assertFalse(capture.retained)
            assertNull(capture.retainedFile)
            capture.write(byteArrayOf(1, 2)); capture.finish()
            assertTrue(runCatching { files.save(privateItem, capture) }.exceptionOrNull() is IllegalArgumentException)
        }
        assertTrue(retained?.isFile == true) // An earlier explicit save remains separate.
        files.prepare(ordinary).use { assertFalse(it.retained) } // A stale ordinary hint cannot bypass the downgrade.
        assertTrue(File(root, "read-aloud").listFiles().orEmpty().none { it.name.startsWith("clip-") })
    }

    @Test fun freshlyPrivateQueueAndPlaybackStayFunctionalUntilLeavingTheConversation() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            var verifications = 0
            val bytes = silentWav(8)
            val audio = ReadAloudPlayback(context, store, verifyReply = { verifications++; temporary.privacy }) { _, write ->
                write(bytes); bytes.size.toLong()
            }
            try {
                audio.restrictTo(scope)
                audio.enterConversation(scope, ordinary.target.conversation)
                // A stale ordinary hint from a reader cannot force durable storage.
                audio.enqueue(ordinary)
                await { audio.queue.size == 1 }
                assertEquals(temporary.privacy, audio.queue.single().privacy)
                assertTrue(ReadAloudQueueStore(context, database).load(scope).entries.isEmpty())
                audio.toggle()
                await { audio.captureState == AudioCaptureState.COMPLETE && audio.positionMs > 100 }
                assertEquals(temporary.privacy, audio.current?.privacy)
                assertTrue(verifications >= 2)
                assertEquals(0L, files.position(ordinary.copy(privacy = temporary.privacy)))
                audio.leaveConversation(scope, ordinary.target.conversation)
                assertNull(audio.current)
                assertTrue(audio.queue.isEmpty())
                await { audio.current == null && audio.queue.isEmpty() }
                assertFalse(audio.playRequested)
                assertTrue(base.getSharedPreferences(name, 0).all.isEmpty())
            } finally { audio.close() }
        }
    }

    @Test fun aLateQueueCheckCannotRestorePrivateDataAfterWorkspaceDeparture() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val settled = CompletableDeferred<Unit>()
            val audio = ReadAloudPlayback(context, store, verifyReply = {
                withContext(NonCancellable) {
                    entered.complete(Unit); release.await(); settled.complete(Unit); temporary.privacy
                }
            }) { _, _ -> error("The departed queue cannot synthesize") }
            try {
                audio.restrictTo(scope)
                audio.enterConversation(scope, temporary.target.conversation)
                audio.enqueue(temporary)
                withTimeout(5_000) { entered.await() }
                audio.restrictTo("other-workspace")
                release.complete(Unit)
                withTimeout(5_000) { settled.await() }
                await { audio.belongsTo("other-workspace") }
                assertTrue(audio.queue.isEmpty())
                assertTrue(ReadAloudQueueStore(context, database).load(scope).entries.isEmpty())
                assertTrue(ReadAloudQueueStore(context, database).load("other-workspace").entries.isEmpty())
            } finally { release.complete(Unit); audio.close() }
        }
    }

    @Test fun aLatePrivateQueueCheckCannotPublishInAnotherReaderInTheSameWorkspace() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val settled = CompletableDeferred<Unit>()
            val audio = ReadAloudPlayback(context, store, verifyReply = {
                withContext(NonCancellable) {
                    entered.complete(Unit); release.await(); settled.complete(Unit); temporary.privacy
                }
            }) { _, _ -> error("A departed visit cannot synthesize") }
            try {
                audio.restrictTo(scope)
                audio.enterConversation(scope, temporary.target.conversation)
                audio.enqueue(temporary)
                withTimeout(5_000) { entered.await() }
                audio.leaveConversation(scope, temporary.target.conversation)
                audio.enterConversation(scope, "other-fixture-chat")
                release.complete(Unit)
                withTimeout(5_000) { settled.await() }
                delay(80)
                assertTrue(audio.queue.isEmpty())
                assertTrue(store.load(scope).entries.isEmpty())
            } finally { release.complete(Unit); audio.close() }
        }
    }

    @Test fun aDiskOperationFinishingAfterSessionDiscardCannotReinstallItsVisitSnapshot() = runBlocking<Unit> {
        val entered = CompletableDeferred<Unit>()
        val release = java.util.concurrent.CountDownLatch(1)
        val writing = async(Dispatchers.Default) {
            store.update(scope) {
                entered.complete(Unit)
                assertTrue(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                listOf(temporary)
            }
        }
        try {
            withTimeout(5_000) { entered.await() }
            store.forgetSession()
            release.countDown()
            withTimeout(5_000) { writing.await() }
            assertTrue(store.load(scope).entries.isEmpty())
            assertTrue(ReadAloudQueueStore(context, database).load(scope).entries.isEmpty())
        } finally { release.countDown(); writing.cancelAndJoin() }
    }

    @Test fun leavingDiscardsVisitStorageEvenWhileTheQueueWorkerIsWaiting() = runBlocking<Unit> {
        withContext(Dispatchers.Main) {
            val waiting = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val second = ordinary.copy(target = ordinary.target.copy(conversation = "other-fixture-chat"))
            val audio = ReadAloudPlayback(context, store, verifyReply = { item ->
                if (item.sameReply(second)) { waiting.complete(Unit); release.await(); ConversationPrivacy.Ordinary }
                else temporary.privacy
            }) { _, _ -> error("This test only queues references") }
            try {
                audio.restrictTo(scope)
                audio.enterConversation(scope, ordinary.target.conversation)
                audio.enqueue(ordinary)
                await { audio.queue.size == 1 }
                audio.enqueue(second)
                withTimeout(5_000) { waiting.await() }
                audio.leaveConversation(scope, ordinary.target.conversation)
                assertTrue(audio.queue.isEmpty())
                // The asynchronous cleanup cannot run while verification holds the
                // command lane. The visit snapshot must already be gone nonetheless.
                assertTrue(store.load(scope).entries.isEmpty())
                release.complete(Unit)
                await { audio.queue.size == 1 }
                assertTrue(audio.queue.single().sameReply(second))
            } finally { release.complete(Unit); audio.close() }
        }
    }

    @Test fun visitDiscardPreservesAnotherConversationAndDurableReferences() = runBlocking<Unit> {
        val anotherVisit = restricted.copy(target = restricted.target.copy(conversation = "another-visit"))
        store.update(scope) { listOf(ordinary, temporary, anotherVisit) }
        store.forgetConversation(scope, temporary.target.conversation)
        assertEquals(listOf(ordinary, anotherVisit), store.load(scope).entries)
        assertEquals(listOf(ordinary.copy(name = "")), ReadAloudQueueStore(context, database).load(scope).entries)
    }

    private suspend fun await(predicate: () -> Boolean) = withTimeout(8_000) { while (!predicate()) delay(20) }
}
