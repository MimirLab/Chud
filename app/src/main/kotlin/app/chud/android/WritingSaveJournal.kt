package app.chud.android

import android.content.Context
import android.util.AtomicFile
import app.chud.core.provider.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal data class WritingSaveIntent(
    val scope: String, val generation: Long, val operation: String, val target: WritingSaveTarget,
    val base: WritingSaveBase, val submittedDigest: String,
    val restoreVersion: WritingLibraryVersion? = null,
    val emailHeadersDigest: String? = null,
) {
    init {
        require(scope.matches(Regex("[a-f0-9]{64}")) && generation >= 0)
        require(UUID.fromString(operation).toString() == operation)
        require(UUID.fromString(target.conversation).toString().equals(target.conversation, true))
        require(listOf(target.head, target.node, target.message).all { it.matches(Regex("[A-Za-z0-9_-]{1,192}")) })
        require(target.key.isNotEmpty() && target.key.length <= 8192)
        require(target.index in -9007199254740991L..9007199254740991L)
        require(listOf(target.sourceDigest, base.digest, submittedDigest).all { it.matches(Regex("[a-f0-9]{64}")) })
        require((target.library == null) == (base.version == null))
        target.library?.let { require(it.matches(Regex("[A-Za-z0-9_-]{1,192}"))) }
        base.version?.let { require(it.file.matches(Regex("[A-Za-z0-9_-]{1,192}")) && it.number in 0..9007199254740991L) }
        restoreVersion?.let {
            require(target.library != null && target.recordPresent && it.number != base.version?.number)
            require(it.file.matches(Regex("[A-Za-z0-9_-]{1,192}")) && it.number in 0..9007199254740991L)
        }
        emailHeadersDigest?.let {
            require(it.matches(Regex("[a-f0-9]{64}")) && restoreVersion == null && target.library == null && !target.recordPresent && target.variant == "email")
        }
    }
    fun json() = JSONObject().put("scope", scope).put("generation", generation).put("operation", operation)
        .put("target", target.json()).put("base", JSONObject().put("digest", base.digest).put("version", base.version?.json()))
        .put("submittedDigest", submittedDigest).put("restoreVersion", restoreVersion?.json()).put("emailHeadersDigest", emailHeadersDigest)
}

internal fun WritingSaveTarget.json() = JSONObject().put("id", conversation).put("head", head).put("node", node).put("message", message)
    .put("key", key).put("index", index).put("recordId", recordId ?: JSONObject.NULL).put("library", library ?: JSONObject.NULL)
    .put("sourceDigest", sourceDigest).put("title", title ?: JSONObject.NULL).put("variant", variant ?: JSONObject.NULL)
    .put("recordPresent", recordPresent)
internal fun WritingLibraryVersion.json() = JSONObject().put("file", file).put("number", number)
internal fun app.chud.core.WritingEmailHeaders.json() = JSONObject().put("subject", subject ?: JSONObject.NULL)
    .put("recipient", recipient ?: JSONObject.NULL).put("cc", cc ?: JSONObject.NULL).put("bcc", bcc ?: JSONObject.NULL)

internal enum class WritingSavePhase { READY, UNKNOWN, SAVED }
internal data class PendingWritingSave(val intent: WritingSaveIntent, val phase: WritingSavePhase, val receipt: WritingLibraryVersion? = null,
    val restoredNumber: Long? = null) {
    init {
        require(restoredNumber == null || intent.restoreVersion != null && restoredNumber in 0..9007199254740991L)
        require(restoredNumber == null || receipt == null || restoredNumber == receipt.number)
    }
}
internal data class WritingSaveResult(val acknowledged: Boolean, val refused: Boolean, val dispatched: Boolean, val code: Int,
    val receipt: WritingLibraryVersion?, val restoredNumber: Long? = null)
internal data class WritingSaveObservation(val digest: String?, val version: WritingLibraryVersion?, val emailHeadersDigest: String? = null)

/** One encrypted unfinished intent per workspace. Hashes and bindings, never document bodies or completed history. */
internal class WritingSaveJournal(context: Context, directory: String = "writing-saves") {
    private val root = File(context.noBackupFilesDir, directory)
    private val cipher = LocalTextCipher("app.chud.android.writing-save.v1")
    suspend fun read(scope: String): PendingWritingSave? = access { readDisk(scope) }
    suspend fun stage(intent: WritingSaveIntent): PendingWritingSave = access {
        check(readDisk(intent.scope) == null)
        PendingWritingSave(intent, WritingSavePhase.READY).also(::write)
    }
    suspend fun claim(intent: WritingSaveIntent): Boolean = access {
        val old = readDisk(intent.scope)
        if (old?.intent != intent || old.phase != WritingSavePhase.READY) false
        else { write(old.copy(phase = WritingSavePhase.UNKNOWN)); true }
    }
    suspend fun acknowledge(intent: WritingSaveIntent, receipt: WritingLibraryVersion?, restoredNumber: Long? = null): Boolean = access {
        val old = readDisk(intent.scope)
        if (old?.intent != intent || old.phase == WritingSavePhase.READY) false
        else {
            check(old.receipt == null || old.receipt == receipt)
            check(old.restoredNumber == null || old.restoredNumber == restoredNumber)
            write(old.copy(phase = WritingSavePhase.SAVED, receipt = receipt, restoredNumber = restoredNumber)); true
        }
    }
    suspend fun clear(expected: PendingWritingSave): Boolean = access {
        val old = readDisk(expected.intent.scope) ?: return@access true
        if (old != expected) false else { file(expected.intent.scope).delete(); true }
    }
    private fun file(scope: String): AtomicFile {
        require(scope.matches(Regex("[a-f0-9]{64}")))
        return AtomicFile(File(root, "$scope.bin"))
    }
    private fun readDisk(scope: String): PendingWritingSave? {
        val source = file(scope); val backup = File(source.baseFile.path + ".bak")
        if (!source.baseFile.exists() && !backup.exists()) return null
        require(source.baseFile.length() <= 65536 && backup.length() <= 65536)
        val bytes = source.readFully().also { require(it.size <= 65536) }
        val data = JSONObject(cipher.open(bytes, arrayOf("writing-save-v1", scope)))
        require(data.getInt("version") == 1)
        val item = data.getJSONObject("intent"); val target = item.getJSONObject("target"); val base = item.getJSONObject("base")
        fun JSONObject.nullable(name: String) = if (isNull(name)) null else getString(name)
        fun JSONObject.version() = WritingLibraryVersion(getString("file"), getLong("number"))
        val intent = WritingSaveIntent(item.getString("scope"), item.getLong("generation"), item.getString("operation"),
            WritingSaveTarget(target.getString("id"), target.getString("head"), target.getString("node"), target.getString("message"),
                target.getString("key"), target.getLong("index"), target.nullable("recordId"), target.nullable("library"),
                target.getString("sourceDigest"), target.nullable("title"), target.nullable("variant"), target.getBoolean("recordPresent")),
            WritingSaveBase(base.getString("digest"), base.optJSONObject("version")?.version()), item.getString("submittedDigest"),
            if (!item.has("restoreVersion") || item.isNull("restoreVersion")) null else item.getJSONObject("restoreVersion").version(),
            if (!item.has("emailHeadersDigest") || item.isNull("emailHeadersDigest")) null else item.getString("emailHeadersDigest"))
        require(intent.scope == scope)
        val restoredNumber = if (!data.has("restoredNumber") || data.isNull("restoredNumber")) null else {
            val raw = data.get("restoredNumber"); require(raw is Number)
            raw.toDouble().also { require(it.isFinite() && it in 0.0..9007199254740991.0 && it % 1.0 == 0.0) }.toLong()
        }
        return PendingWritingSave(intent, WritingSavePhase.valueOf(data.getString("phase")), data.optJSONObject("receipt")?.version(), restoredNumber)
    }
    private fun write(value: PendingWritingSave) {
        check(root.mkdirs() || root.isDirectory)
        val data = JSONObject().put("version", 1).put("intent", value.intent.json()).put("phase", value.phase.name).put("receipt", value.receipt?.json())
            .put("restoredNumber", value.restoredNumber)
        val bytes = cipher.seal(data.toString(), arrayOf("writing-save-v1", value.intent.scope)).also { require(it.size <= 65536) }
        val destination = file(value.intent.scope); val output = destination.startWrite()
        try { output.write(bytes); destination.finishWrite(output) }
        catch (failure: Exception) { destination.failWrite(output); throw failure }
    }
    private suspend fun <T> access(block: () -> T): T = withContext(Dispatchers.IO) {
        lock.withLock { currentCoroutineContext().ensureActive(); block() }
    }
    private companion object { val lock = Mutex() }
}
