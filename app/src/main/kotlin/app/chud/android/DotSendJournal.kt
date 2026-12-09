package app.chud.android

import android.content.Context
import android.util.AtomicFile
import app.chud.core.provider.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal enum class DotSendPhase { READY, UNKNOWN, RECEIPT, SENT, CANCELLED, REFUSED, DISMISSED }
internal data class PendingDotSend(val scope: String, val operation: String, val target: DotMessageTarget,
    val phase: DotSendPhase, val text: String?, val receipt: String? = null) {
    val terminal get() = phase in setOf(DotSendPhase.SENT, DotSendPhase.CANCELLED, DotSendPhase.REFUSED, DotSendPhase.DISMISSED)
    fun intent(): DotSendIntent = DotSendIntent(scope, operation, target, requireNotNull(text))
}

/** One outstanding send per workspace. Terminal records discard the submitted body. */
internal class DotSendJournal(context: Context, name: String = "dot-send") {
    private val root = File(context.noBackupFilesDir, name)
    private val cipher = LocalTextCipher("app.chud.android.dot-send.v1")
    suspend fun read(scope: String): PendingDotSend? = access { readDisk(scope) }
    suspend fun stage(intent: DotSendIntent): PendingDotSend = access {
        val current = readDisk(intent.scope)
        if (current?.operation == intent.operation) {
            require(current.target == intent.target && (current.text == null || current.text == intent.text)); return@access current
        }
        check(current == null || current.terminal)
        PendingDotSend(intent.scope,intent.operation,intent.target,DotSendPhase.READY,intent.text).also(::writeDisk)
    }
    suspend fun claim(intent: DotSendIntent): Boolean = access {
        val value = requireNotNull(readDisk(intent.scope)); require(value.operation == intent.operation && value.target == intent.target)
        if(value.phase != DotSendPhase.READY) false else {
            require(value.text == intent.text);writeDisk(value.copy(phase=DotSendPhase.UNKNOWN));true
        }
    }
    suspend fun receipt(intent: DotSendIntent, message: String): PendingDotSend = change(intent) {
        check(it.phase == DotSendPhase.UNKNOWN || it.phase == DotSendPhase.RECEIPT)
        require(message.isNotBlank() && message.length <= 512 && message.none(Char::isISOControl))
        require(it.receipt == null || it.receipt == message)
        it.copy(phase=DotSendPhase.RECEIPT,receipt=message)
    }
    suspend fun confirm(intent: DotSendIntent, message: String): PendingDotSend = change(intent) {
        check(it.phase in setOf(DotSendPhase.UNKNOWN,DotSendPhase.RECEIPT))
        require(it.receipt == null || it.receipt == message)
        it.copy(phase=DotSendPhase.SENT,text=null,receipt=message)
    }
    suspend fun cancel(intent: DotSendIntent): PendingDotSend = change(intent) {
        check(it.phase == DotSendPhase.READY);it.copy(phase=DotSendPhase.CANCELLED,text=null)
    }
    suspend fun refuse(intent: DotSendIntent): PendingDotSend = change(intent) {
        check(it.phase==DotSendPhase.UNKNOWN);it.copy(phase=DotSendPhase.REFUSED,text=null)
    }
    suspend fun dismiss(intent: DotSendIntent): PendingDotSend = change(intent) {
        check(it.phase in setOf(DotSendPhase.UNKNOWN,DotSendPhase.RECEIPT));it.copy(phase=DotSendPhase.DISMISSED,text=null)
    }
    private suspend fun change(intent: DotSendIntent, transform: (PendingDotSend)->PendingDotSend) = access {
        val value=requireNotNull(readDisk(intent.scope));require(value.operation==intent.operation && value.target==intent.target && value.text==intent.text)
        transform(value).also(::writeDisk)
    }
    private fun file(scope: String): AtomicFile {
        require(scope.matches(Regex("[0-9a-f]{64}")));return AtomicFile(File(root,"$scope.bin"))
    }
    private fun readDisk(scope: String): PendingDotSend? {
        val f=file(scope)
        if(!f.baseFile.exists() && !File(f.baseFile.path+".bak").exists())return null
        val raw=f.readFully().also { require(it.size<=8*1024*1024) }
        val data=JSONObject(cipher.open(raw,arrayOf("v1",scope)));require(data.getInt("version")==1)
        val target=data.getJSONObject("target").let { DotMessageTarget(it.getString("dot"),it.getString("room"),it.getString("owner")) }
        val phase=DotSendPhase.valueOf(data.getString("phase"));val text=data.optString("text").takeUnless { data.isNull("text") }
        val receipt=data.optString("receipt").takeUnless { data.isNull("receipt") }
        // Validate retained identity even after the body has been retired.
        DotSendIntent(scope,data.getString("operation"),target,text?:"Retired")
        val value=PendingDotSend(scope,data.getString("operation"),target,phase,text,receipt)
        require((text==null)==value.terminal)
        require(phase !in setOf(DotSendPhase.RECEIPT,DotSendPhase.SENT)||!receipt.isNullOrBlank())
        return value
    }
    private fun writeDisk(value: PendingDotSend) {
        val data=JSONObject().put("version",1).put("operation",value.operation).put("phase",value.phase.name)
            .put("text",value.text?:JSONObject.NULL).put("receipt",value.receipt?:JSONObject.NULL)
            .put("target",JSONObject().put("dot",value.target.dot).put("room",value.target.room).put("owner",value.target.owner))
        val bytes=cipher.seal(data.toString(),arrayOf("v1",value.scope));check(root.mkdirs()||root.isDirectory)
        val f=file(value.scope);val stream=f.startWrite()
        try{stream.write(bytes);f.finishWrite(stream)}catch(failure:Exception){f.failWrite(stream);throw failure}
    }
    private suspend fun <T> access(block:()->T):T=withContext(Dispatchers.IO){lock.withLock { currentCoroutineContext().ensureActive();block() }}
    private companion object { val lock=Mutex() }
}
