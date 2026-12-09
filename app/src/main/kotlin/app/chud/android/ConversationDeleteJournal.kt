package app.chud.android

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class ConversationDeleteIntent(
    val scope: String,
    val generation: Long,
    val operation: String,
    val id: String,
    val deleteFiles: Boolean,
) {
    init {
        require(scope.matches(Regex("[0-9a-f]{64}")) && generation >= 0)
        require(UUID.fromString(operation).toString() == operation)
        require(UUID.fromString(id).toString().equals(id, ignoreCase = true))
    }
    fun json() = JSONObject().put("scope", scope).put("generation", generation)
        .put("operation", operation).put("id", id).put("deleteFiles", deleteFiles)
}

internal enum class ConversationDeleteOutcome { DELETED, REFUSED, UNKNOWN }
internal enum class ConversationDeletionState { DELETED, PRESENT }
internal data class ConversationDeleteTarget(val scope: String, val generation: Long, val id: String, val title: String?)
internal enum class ConversationDeletePhase { READY, UNKNOWN, DELETED }
internal data class PendingConversationDelete(val intent: ConversationDeleteIntent, val phase: ConversationDeletePhase)

/** One bounded recovery record per workspace; no titles, transcript or completed-operation archive. */
internal class ConversationDeleteJournal(context: Context, directory: String = "conversation-deletions") {
    private val root = File(context.noBackupFilesDir, directory)
    private val cipher = LocalTextCipher("app.chud.android.conversation-delete.v1")

    suspend fun read(scope: String): PendingConversationDelete? = access { readDisk(scope) }

    suspend fun stage(intent: ConversationDeleteIntent): PendingConversationDelete = access {
        val old = readDisk(intent.scope)
        if (old?.intent == intent) return@access old
        check(old == null)
        PendingConversationDelete(intent, ConversationDeletePhase.READY).also(::write)
    }

    suspend fun claim(intent: ConversationDeleteIntent): Boolean = access {
        val old = readDisk(intent.scope)
        if (old?.intent != intent || old.phase != ConversationDeletePhase.READY) false
        else { write(old.copy(phase = ConversationDeletePhase.UNKNOWN)); true }
    }

    suspend fun confirm(intent: ConversationDeleteIntent) = access {
        val old = requireNotNull(readDisk(intent.scope))
        check(old.intent == intent)
        write(old.copy(phase = ConversationDeletePhase.DELETED))
    }

    suspend fun clear(intent: ConversationDeleteIntent, onlyReady: Boolean = false, expectedPhase: ConversationDeletePhase? = null): Boolean = access {
        val old = readDisk(intent.scope) ?: return@access true
        if (old.intent != intent || onlyReady && old.phase != ConversationDeletePhase.READY || expectedPhase != null && old.phase != expectedPhase) return@access false
        file(intent.scope).delete()
        true
    }

    private fun file(scope: String): AtomicFile {
        require(scope.matches(Regex("[0-9a-f]{64}")))
        return AtomicFile(File(root, "$scope.bin"))
    }

    private fun readDisk(scope: String): PendingConversationDelete? {
        val source = file(scope)
        val backup = File(source.baseFile.path + ".bak")
        if (!source.baseFile.exists() && !backup.exists()) return null
        require(source.baseFile.length() <= 4096 && backup.length() <= 4096)
        val bytes = source.readFully().also { require(it.size <= 4096) }
        val value = JSONObject(cipher.open(bytes, arrayOf("delete-v1", scope)))
        require(value.getInt("version") == 1)
        val item = value.getJSONObject("intent")
        val intent = ConversationDeleteIntent(item.getString("scope"), item.getLong("generation"),
            item.getString("operation"), item.getString("id"), item.getBoolean("deleteFiles"))
        require(intent.scope == scope)
        return PendingConversationDelete(intent, ConversationDeletePhase.valueOf(value.getString("phase")))
    }

    private fun write(value: PendingConversationDelete) {
        check(root.mkdirs() || root.isDirectory)
        val data = JSONObject().put("version", 1).put("intent", value.intent.json()).put("phase", value.phase.name)
        val bytes = cipher.seal(data.toString(), arrayOf("delete-v1", value.intent.scope))
        require(bytes.size <= 4096)
        val destination = file(value.intent.scope)
        val output = destination.startWrite()
        try { output.write(bytes); destination.finishWrite(output) }
        catch (failure: Exception) { destination.failWrite(output); throw failure }
    }

    private suspend fun <T> access(block: () -> T): T = withContext(Dispatchers.IO) {
        lock.withLock { currentCoroutineContext().ensureActive(); block() }
    }
    private companion object { val lock = Mutex() }
}
