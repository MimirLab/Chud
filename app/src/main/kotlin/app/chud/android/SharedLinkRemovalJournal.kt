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

internal data class SharedLinkRemovalIntent(
    val scope: String,
    val generation: Long,
    val operation: String,
    val id: String,
    val workspaceLink: Boolean,
) {
    init {
        require(scope.matches(Regex("[0-9a-f]{64}")) && generation >= 0)
        require(UUID.fromString(operation).toString() == operation)
        require(UUID.fromString(id).toString().equals(id, ignoreCase = true))
    }
    fun json() = JSONObject().put("scope", scope).put("generation", generation)
        .put("operation", operation).put("id", id).put("workspaceLink", workspaceLink)
}

internal enum class SharedLinkRemovalPhase { READY, UNKNOWN }
internal data class PendingSharedLinkRemoval(val intent: SharedLinkRemovalIntent, val phase: SharedLinkRemovalPhase)

/** One bounded recovery record per workspace; no titles, transcript or completed-operation archive. */
internal class SharedLinkRemovalJournal(context: Context, directory: String = "shared-link-removals") {
    private val root = File(context.noBackupFilesDir, directory)
    private val cipher = LocalTextCipher("app.chud.android.shared-link-removal.v1")

    suspend fun read(scope: String): PendingSharedLinkRemoval? = access { readDisk(scope) }

    suspend fun stage(intent: SharedLinkRemovalIntent): PendingSharedLinkRemoval = access {
        val old = readDisk(intent.scope)
        if (old?.intent == intent) return@access old
        check(old == null)
        PendingSharedLinkRemoval(intent, SharedLinkRemovalPhase.READY).also(::write)
    }

    suspend fun claim(intent: SharedLinkRemovalIntent): Boolean = access {
        val old = readDisk(intent.scope)
        if (old?.intent != intent || old.phase != SharedLinkRemovalPhase.READY) false
        else { write(old.copy(phase = SharedLinkRemovalPhase.UNKNOWN)); true }
    }

    suspend fun clear(intent: SharedLinkRemovalIntent, onlyReady: Boolean = false): Boolean = access {
        val old = readDisk(intent.scope) ?: return@access true
        if (old.intent != intent || onlyReady && old.phase != SharedLinkRemovalPhase.READY) return@access false
        file(intent.scope).delete()
        true
    }

    private fun file(scope: String): AtomicFile {
        require(scope.matches(Regex("[0-9a-f]{64}")))
        return AtomicFile(File(root, "$scope.bin"))
    }

    private fun readDisk(scope: String): PendingSharedLinkRemoval? {
        val source = file(scope)
        val backup = File(source.baseFile.path + ".bak")
        if (!source.baseFile.exists() && !backup.exists()) return null
        require(source.baseFile.length() <= 4096 && backup.length() <= 4096)
        val bytes = source.readFully().also { require(it.size <= 4096) }
        val value = JSONObject(cipher.open(bytes, arrayOf("removal-v1", scope)))
        require(value.getInt("version") == 1)
        val item = value.getJSONObject("intent")
        val intent = SharedLinkRemovalIntent(item.getString("scope"), item.getLong("generation"),
            item.getString("operation"), item.getString("id"), item.getBoolean("workspaceLink"))
        require(intent.scope == scope)
        return PendingSharedLinkRemoval(intent, SharedLinkRemovalPhase.valueOf(value.getString("phase")))
    }

    private fun write(value: PendingSharedLinkRemoval) {
        check(root.mkdirs() || root.isDirectory)
        val data = JSONObject().put("version", 1).put("intent", value.intent.json()).put("phase", value.phase.name)
        val bytes = cipher.seal(data.toString(), arrayOf("removal-v1", value.intent.scope))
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
