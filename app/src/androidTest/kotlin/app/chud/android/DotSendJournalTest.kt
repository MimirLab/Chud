package app.chud.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.chud.core.provider.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class DotSendJournalTest {
    private val context=ApplicationProvider.getApplicationContext<Context>()
    private val name="dot-send-journal-fixture-${UUID.randomUUID()}"
    private val scope="a".repeat(64)
    private fun intent()=DotSendIntent(scope,UUID.randomUUID().toString(),DotMessageTarget("fixture~dot","fixture-room","fixture-owner"),"Synthetic private Dot message")
    @After fun clean(){File(context.noBackupFilesDir,name).deleteRecursively()}

    @Test fun crossInstanceClaimGrantsOnceAndRestartCannotRearmAnUnknownSend()=runBlocking<Unit>{
        val journal=DotSendJournal(context,name);val value=intent();journal.stage(value)
        val claims=(1..6).map{async(Dispatchers.Default){DotSendJournal(context,name).claim(value)}}.awaitAll()
        assertEquals(1,claims.count{it});val restored=DotSendJournal(context,name)
        assertEquals(DotSendPhase.UNKNOWN,restored.read(scope)?.phase);assertFalse(restored.claim(value))
        assertTrue(runCatching{restored.stage(intent())}.isFailure);assertTrue(runCatching{restored.cancel(value)}.isFailure)
        assertTrue(runCatching{restored.receipt(value.copy(text="Changed"),"receipt")}.isFailure)
    }
    @Test fun receiptIsImmutableAndConfirmedOrDismissedBodiesAreRetired()=runBlocking<Unit>{
        val journal=DotSendJournal(context,name);val value=intent();journal.stage(value);journal.claim(value);journal.receipt(value,"receipt-one")
        assertTrue(runCatching{journal.receipt(value,"receipt-two")}.isFailure)
        assertTrue(runCatching{journal.confirm(value,"receipt-two")}.isFailure)
        journal.confirm(value,"receipt-one")
        val confirmed=DotSendJournal(context,name).read(scope)!!
        assertEquals(DotSendPhase.SENT,confirmed.phase);assertNull(confirmed.text);assertEquals("receipt-one",confirmed.receipt)
        val next=intent();journal.stage(next);journal.claim(next);journal.dismiss(next)
        assertEquals(DotSendPhase.DISMISSED,journal.read(scope)?.phase);assertNull(journal.read(scope)?.text)
        assertFalse(journal.claim(next));assertTrue(runCatching{journal.confirm(next,"invented")}.isFailure)
    }
    @Test fun cancelledReadyAndExplicitRefusalDiscardBodiesWithoutClaimingDelivery()=runBlocking<Unit>{
        val journal=DotSendJournal(context,name);val value=intent();journal.stage(value);journal.cancel(value)
        assertEquals(DotSendPhase.CANCELLED,journal.read(scope)?.phase);assertNull(journal.read(scope)?.text)
        val next=intent();journal.stage(next);journal.claim(next);journal.refuse(next)
        assertEquals(DotSendPhase.REFUSED,journal.read(scope)?.phase);assertNull(journal.read(scope)?.text)
        assertNull(journal.read(scope)?.receipt)
    }
    @Test fun ciphertextCannotBeReboundToAnotherWorkspace()=runBlocking<Unit>{
        val journal=DotSendJournal(context,name);val value=intent();journal.stage(value)
        val root=File(context.noBackupFilesDir,name);val raw=File(root,"$scope.bin").readBytes()
        assertFalse(raw.toString(Charsets.UTF_8).contains(value.text))
        val other="b".repeat(64);File(root,"$other.bin").writeBytes(raw)
        assertTrue(runCatching{journal.read(other)}.isFailure)
        assertEquals(value.text,journal.read(scope)?.text)
    }
}
