package app.chud.android

import android.content.Context
import android.util.AtomicFile
import app.chud.core.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal enum class ReplySharePhase { READY, UNKNOWN, CONFIRMED, REFUSED, CANCELLED, REVIEWED, UNAVAILABLE }
internal data class PendingReplyShare(val intent:ReplyShareIntent,val phase:ReplySharePhase,val receipt:ReplyShareReceipt?=null) {
    val terminal get()=phase !in setOf(ReplySharePhase.READY,ReplySharePhase.UNKNOWN)
}
/** Each immutable operation keeps its own record. Moving the active index never discards an old link or unknown write. */
internal class ReplyShareJournal(context:Context,name:String="reply-share-actions") {
    private val root=File(context.noBackupFilesDir,name)
    private val cipher=LocalTextCipher("app.chud.android.reply-shares.v1")
    suspend fun read(scope:String):PendingReplyShare?=access{readDisk(scope)}
    suspend fun stage(intent:ReplyShareIntent):PendingReplyShare=access{
        val old=readDisk(intent.scope)
        if(old?.intent==intent)return@access old
        check(old==null||old.terminal)
        val record=recordFile(intent.scope,intent.operation)
        check(!record.baseFile.exists()&&!File(record.baseFile.path+".bak").exists())
        val next=PendingReplyShare(intent,ReplySharePhase.READY);writeRecord(next)
        write(indexFile(intent.scope),cipher.seal(JSONObject().put("version",1).put("operation",intent.operation).toString(),arrayOf("index-v1",intent.scope)))
        next
    }
    suspend fun claim(intent:ReplyShareIntent):Boolean=access{
        val old=requireNotNull(readDisk(intent.scope));require(old.intent==intent)
        if(old.phase!=ReplySharePhase.READY)false else {writeRecord(old.copy(phase=ReplySharePhase.UNKNOWN));true}
    }
    suspend fun receive(intent:ReplyShareIntent,result:ReplyShareResult)=change(intent){old->
        check(old.phase==ReplySharePhase.UNKNOWN);require(!result.refused||result.receipt==null)
        result.receipt?.let{require(it.kind==intent.kind);require(old.receipt==null||old.receipt==it)}
        old.copy(phase=if(result.refused)ReplySharePhase.REFUSED else old.phase,receipt=result.receipt?:old.receipt)
    }
    suspend fun confirm(intent:ReplyShareIntent,link:ReplyShareReceipt)=change(intent){
        check(it.phase==ReplySharePhase.UNKNOWN&&it.receipt==link);it.copy(phase=ReplySharePhase.CONFIRMED)
    }
    suspend fun unavailable(intent:ReplyShareIntent,receipt:ReplyShareReceipt)=change(intent){
        check(it.phase==ReplySharePhase.CONFIRMED&&it.receipt==receipt);it.copy(phase=ReplySharePhase.UNAVAILABLE)
    }
    suspend fun cancel(intent:ReplyShareIntent)=transition(intent,ReplySharePhase.READY,ReplySharePhase.CANCELLED)
    suspend fun reviewed(intent:ReplyShareIntent)=transition(intent,ReplySharePhase.UNKNOWN,ReplySharePhase.REVIEWED)
    private suspend fun transition(intent:ReplyShareIntent,from:ReplySharePhase,to:ReplySharePhase)=change(intent){check(it.phase==from);it.copy(phase=to)}
    private suspend fun change(intent:ReplyShareIntent,update:(PendingReplyShare)->PendingReplyShare)=access{
        val old=requireNotNull(readDisk(intent.scope));require(old.intent==intent);update(old).also(::writeRecord)
    }
    private fun directory(scope:String):File {require(scope.matches(Regex("[0-9a-f]{64}")));return File(root,scope)}
    private fun indexFile(scope:String)=AtomicFile(File(directory(scope),"active.bin"))
    private fun recordFile(scope:String,operation:String):AtomicFile {
        require(UUID.fromString(operation).toString()==operation);return AtomicFile(File(directory(scope),"$operation.bin"))
    }
    private fun exists(file:AtomicFile)=file.baseFile.exists()||File(file.baseFile.path+".bak").exists()
    private fun bytes(file:AtomicFile):ByteArray {
        require(file.baseFile.length()<=8*1024*1024&&File(file.baseFile.path+".bak").length()<=8*1024*1024)
        return file.readFully().also{require(it.size<=8*1024*1024)}
    }
    suspend fun known(scope:String,target:ReplyShareTarget,kind:ReplyShareKind,audience:ShareAudience):PendingReplyShare?=access {
        directory(scope).listFiles().orEmpty().map { it.name.removeSuffix(".bak").removeSuffix(".bin") }
            .distinct().filter { runCatching { UUID.fromString(it).toString()==it }.getOrDefault(false) }
            .asSequence().mapNotNull { runCatching { readRecord(scope,it) }.getOrNull() }.firstOrNull { record ->
                val old=record.intent.target
                record.phase==ReplySharePhase.CONFIRMED&&record.intent.kind==kind&&record.intent.audience==audience&&
                    old.source.reply.conversation==target.source.reply.conversation&&old.source.reply.message==target.source.reply.message&&
                    old.source.reply.project==target.source.reply.project&&old.title==target.title&&old.source.prefix==target.source.prefix&&old.conversationPrefix==target.conversationPrefix
            }
    }
    suspend fun select(record:PendingReplyShare)=access {
        check(readDisk(record.intent.scope)?.terminal!=false);require(readRecord(record.intent.scope,record.intent.operation)==record)
        write(indexFile(record.intent.scope),cipher.seal(JSONObject().put("version",1).put("operation",record.intent.operation).toString(),arrayOf("index-v1",record.intent.scope)))
        record
    }
    private fun readDisk(scope:String):PendingReplyShare? {
        val index=indexFile(scope);if(!exists(index))return null
        val pointer=JSONObject(cipher.open(bytes(index),arrayOf("index-v1",scope)));require(pointer.getInt("version")==1)
        return readRecord(scope,pointer.getString("operation"))
    }
    private fun readRecord(scope:String,operation:String):PendingReplyShare {
        val value=JSONObject(cipher.open(bytes(recordFile(scope,operation)),arrayOf("record-v1",scope,operation)))
        require(value.getInt("version")==1)
        val intent=ReplyShareIntent.parse(value.getJSONObject("intent"));require(intent.scope==scope&&intent.operation==operation)
        val phase=ReplySharePhase.valueOf(value.getString("phase"));val receipt=value.optJSONObject("receipt")?.replyShareReceipt()
        require(receipt==null||receipt.kind==intent.kind)
        require(phase!=ReplySharePhase.CONFIRMED||receipt!=null)
        return PendingReplyShare(intent,phase,receipt)
    }
    private fun writeRecord(value:PendingReplyShare) {
        val json=JSONObject().put("version",1).put("intent",value.intent.json()).put("phase",value.phase.name).put("receipt",value.receipt?.json())
        write(recordFile(value.intent.scope,value.intent.operation),cipher.seal(json.toString(),arrayOf("record-v1",value.intent.scope,value.intent.operation)))
    }
    private fun write(file:AtomicFile,bytes:ByteArray) {
        require(bytes.size<=8*1024*1024);val directory=requireNotNull(file.baseFile.parentFile);check(directory.mkdirs()||directory.isDirectory)
        val out=file.startWrite();try{out.write(bytes);file.finishWrite(out)}catch(e:Exception){file.failWrite(out);throw e}
    }
    private suspend fun<T>access(block:()->T):T=withContext(Dispatchers.IO){lock.withLock{currentCoroutineContext().ensureActive();block()}}
    private companion object {val lock=Mutex()}
}
