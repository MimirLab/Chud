package app.chud.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.chud.core.*
import app.chud.core.provider.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ReplyShareJournalTest {
    private val context=ApplicationProvider.getApplicationContext<Context>()
    private fun run(test:suspend(ReplyShareJournal,String)->Unit)=runBlocking{
        val name="share-journal-fixture-${UUID.randomUUID()}"
        try{test(ReplyShareJournal(context,name),name)}finally{File(context.noBackupFilesDir,name).deleteRecursively()}
    }
    private suspend fun intent():ReplyShareIntent {
        val feed=ShareFixtureFeed();val target=requireNotNull(feed.thread(feed.conversation,feed.account).shareTarget("final-node"))
        return ReplyShareIntent(feed.account,1,UUID.randomUUID().toString(),target,ReplyShareKind.REPLY,ShareAudience.PUBLIC)
    }
    @Test fun oneConcurrentClaimRetainsTheFrozenIntentAndAnImmutableReceipt()=run{journal,_->
        val value=intent();journal.stage(value)
        val claims=coroutineScope{List(12){async(Dispatchers.IO){journal.claim(value)}}.awaitAll()};assertEquals(1,claims.count{it})
        val receipt=ReplyShareReceipt("post_fixture",ReplyShareKind.REPLY)
        journal.receive(value,ReplyShareResult(receipt,false,true));assertEquals(value,journal.read(value.scope)?.intent)
        assertTrue(runCatching{journal.receive(value,ReplyShareResult(receipt.copy(id="other_post"),false,true))}.isFailure)
        assertTrue(runCatching{journal.stage(value.copy(operation=UUID.randomUUID().toString()))}.isFailure)
        assertEquals(receipt,journal.read(value.scope)?.receipt);journal.confirm(value,receipt)
        assertNotNull(journal.known(value.scope,value.target,value.kind,value.audience))
    }
    @Test fun unknownCannotCancelOrBeConfirmedWithoutAnObservedIdentity()=run{journal,_->
        val value=intent();journal.stage(value);journal.claim(value)
        assertTrue(runCatching{journal.cancel(value)}.isFailure)
        assertTrue(runCatching{journal.confirm(value,ReplyShareReceipt("post_fixture",ReplyShareKind.REPLY))}.isFailure)
        assertEquals(ReplySharePhase.UNKNOWN,journal.read(value.scope)?.phase)
        journal.reviewed(value);assertEquals(ReplySharePhase.REVIEWED,journal.read(value.scope)?.phase)
    }
    @Test fun encryptedRecordsAndIndexCannotMoveAcrossScopesOrOperations()=run{journal,name->
        val value=intent();journal.stage(value);journal.claim(value)
        val root=File(context.noBackupFilesDir,name);val original=File(root,"${value.scope}/${value.operation}.bin")
        val bytes=original.readBytes();assertFalse(bytes.toString(Charsets.ISO_8859_1).contains("Original answer"))
        val second=value.copy(scope="b".repeat(64),operation=UUID.randomUUID().toString());journal.stage(second)
        val other=File(root,"${second.scope}/${second.operation}.bin");other.writeBytes(bytes)
        assertTrue(runCatching{journal.read(second.scope)}.isFailure)
        val pointer=File(root,"${second.scope}/active.bin");pointer.writeBytes(File(root,"${value.scope}/active.bin").readBytes())
        assertTrue(runCatching{journal.read(second.scope)}.isFailure)
        assertEquals(ReplySharePhase.UNKNOWN,journal.read(value.scope)?.phase)
    }
}
