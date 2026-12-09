package app.chud.android

import android.content.Context
import android.util.AtomicFile
import app.chud.core.provider.ProviderProjectSource
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal enum class ProjectSourcePhase { READY, UNKNOWN, CONFIRMED, REFUSED, CANCELLED, REVIEWED }
internal data class PendingProjectSource(val intent: ProjectSourceIntent, val phase: ProjectSourcePhase,
                                        val receipt: ProviderProjectSource? = null) {
    val terminal get() = phase !in setOf(ProjectSourcePhase.READY, ProjectSourcePhase.UNKNOWN)
}

/** A receipt identifies a saved response; independently observed membership establishes the effect. */
internal class ProjectSourceJournal(context: Context, name: String = "project-source-actions") {
    private val root = File(context.noBackupFilesDir, name)
    private val cipher = LocalTextCipher("app.chud.android.project-source-actions.v1")
    suspend fun read(scope: String): PendingProjectSource? = access { readDisk(scope) }
    suspend fun stage(intent: ProjectSourceIntent): PendingProjectSource = access {
        val old = readDisk(intent.scope)
        if (old?.intent == intent) return@access old
        check(old == null || old.terminal)
        PendingProjectSource(intent, ProjectSourcePhase.READY).also(::writeDisk)
    }
    suspend fun claim(intent: ProjectSourceIntent): Boolean = access {
        val old = requireNotNull(readDisk(intent.scope)); require(old.intent == intent)
        if (old.phase != ProjectSourcePhase.READY) false else {
            writeDisk(old.copy(phase = ProjectSourcePhase.UNKNOWN)); true
        }
    }
    suspend fun receipt(intent: ProjectSourceIntent, result: ProjectSourceMutationResult) = change(intent) {
        check(it.phase == ProjectSourcePhase.UNKNOWN)
        val receipt = result.receipt
        require(!result.refused || receipt == null)
        require(receipt == null || intent.remove == null && receipt.conversation == intent.target.conversation && receipt.message == intent.target.message)
        it.copy(phase = if (result.refused) ProjectSourcePhase.REFUSED else it.phase, receipt = receipt)
    }
    suspend fun confirm(intent: ProjectSourceIntent, observation: ProviderProjectSource?) = change(intent) {
        check(it.phase == ProjectSourcePhase.UNKNOWN)
        if (intent.remove == null) {
            require(observation != null && observation.conversation == intent.target.conversation && observation.message == intent.target.message)
            require(it.receipt == null || it.receipt.id == observation.id)
        } else require(observation == null)
        it.copy(phase = ProjectSourcePhase.CONFIRMED, receipt = observation ?: it.receipt)
    }
    suspend fun cancel(intent: ProjectSourceIntent) = transition(intent, ProjectSourcePhase.READY, ProjectSourcePhase.CANCELLED)
    suspend fun reviewed(intent: ProjectSourceIntent) = transition(intent, ProjectSourcePhase.UNKNOWN, ProjectSourcePhase.REVIEWED)
    private suspend fun transition(intent: ProjectSourceIntent, from: ProjectSourcePhase, to: ProjectSourcePhase) = change(intent) {
        check(it.phase == from); it.copy(phase = to)
    }
    private suspend fun change(intent: ProjectSourceIntent, update: (PendingProjectSource) -> PendingProjectSource) = access {
        val old = requireNotNull(readDisk(intent.scope)); require(old.intent == intent)
        update(old).also(::writeDisk)
    }
    private fun file(scope: String): AtomicFile {
        require(scope.matches(Regex("[0-9a-f]{64}")))
        return AtomicFile(File(root, "$scope.bin"))
    }
    private fun readDisk(scope: String): PendingProjectSource? {
        val file = file(scope)
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return null
        require(file.baseFile.length() <= 8 * 1024 * 1024)
        val data = JSONObject(cipher.open(file.readFully(), arrayOf("v1", scope)))
        require(data.getInt("version") == 1)
        val intent = ProjectSourceIntent.parse(data.getJSONObject("intent")); require(intent.scope == scope)
        return PendingProjectSource(intent, ProjectSourcePhase.valueOf(data.getString("phase")), data.optJSONObject("receipt")?.projectSource()).also {
            val receipt = it.receipt
            require(receipt == null || receipt.conversation == intent.target.conversation && receipt.message == intent.target.message)
        }
    }
    private fun writeDisk(value: PendingProjectSource) {
        val data = JSONObject().put("version", 1).put("intent", value.intent.json()).put("phase", value.phase.name).put("receipt", value.receipt?.json())
        val sealed = cipher.seal(data.toString(), arrayOf("v1", value.intent.scope))
        require(sealed.size <= 8 * 1024 * 1024)
        check(root.mkdirs() || root.isDirectory)
        val file = file(value.intent.scope); val stream = file.startWrite()
        try { stream.write(sealed); file.finishWrite(stream) }
        catch (failure: Exception) { file.failWrite(stream); throw failure }
    }
    private suspend fun <T> access(block: () -> T): T = withContext(Dispatchers.IO) {
        lock.withLock { currentCoroutineContext().ensureActive(); block() }
    }
    private companion object { val lock = Mutex() }
}
