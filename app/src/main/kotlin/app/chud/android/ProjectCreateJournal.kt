package app.chud.android

import android.content.Context
import android.util.AtomicFile
import app.chud.core.provider.ProviderProject
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class ProjectCreateIntent(val scope: String, val generation: Long, val operation: String,
                                        val name: String, val workMode: Boolean) {
    init {
        require(scope.matches(Regex("[0-9a-f]{64}")) && generation >= 0)
        require(UUID.fromString(operation).toString() == operation)
        require(name == name.trim() && name.length in 1..50)
    }
}
internal enum class ProjectCreatePhase { READY, UNKNOWN, RECEIPT, CONFIRMED, RESOLVED, REFUSED, CANCELLED, REVIEWED }
internal data class PendingProjectCreate(val intent: ProjectCreateIntent, val phase: ProjectCreatePhase,
                                        val project: ProviderProject? = null) {
    val terminal get() = phase in setOf(ProjectCreatePhase.RESOLVED, ProjectCreatePhase.REFUSED, ProjectCreatePhase.CANCELLED, ProjectCreatePhase.REVIEWED)
}
internal data class ProjectCreateResult(val project: ProviderProject? = null, val refused: Boolean = false)

/** There is no observed provider idempotency key. UNKNOWN can only be read/reviewed, never sent again. */
internal class ProjectCreateJournal(context: Context, name: String = "project-actions") {
    private val root = File(context.noBackupFilesDir, name)
    private val cipher = LocalTextCipher("app.chud.android.project-actions.v1")
    suspend fun read(scope: String): PendingProjectCreate? = access { readDisk(scope) }
    suspend fun stage(intent: ProjectCreateIntent): PendingProjectCreate = access {
        val existing = readDisk(intent.scope)
        if (existing?.intent == intent) return@access existing
        check(existing == null || existing.terminal) { "Resolve the previous project action first." }
        PendingProjectCreate(intent, ProjectCreatePhase.READY).also(::writeDisk)
    }
    suspend fun claim(intent: ProjectCreateIntent): Boolean = access {
        val current = requireNotNull(readDisk(intent.scope))
        require(current.intent == intent)
        if (current.phase != ProjectCreatePhase.READY) false else {
            writeDisk(current.copy(phase = ProjectCreatePhase.UNKNOWN)); true
        }
    }
    suspend fun receipt(intent: ProjectCreateIntent, result: ProjectCreateResult): PendingProjectCreate = change(intent) { current ->
        check(current.phase == ProjectCreatePhase.UNKNOWN)
        require(!result.refused || result.project == null)
        when {
            result.project != null -> { require(projectId.matches(result.project.id)); current.copy(phase = ProjectCreatePhase.RECEIPT, project = result.project) }
            result.refused -> current.copy(phase = ProjectCreatePhase.REFUSED)
            else -> current
        }
    }
    suspend fun confirm(intent: ProjectCreateIntent, observed: ProviderProject) = change(intent) { current ->
        check(current.phase in setOf(ProjectCreatePhase.RECEIPT, ProjectCreatePhase.CONFIRMED))
        require(observed.id == current.project?.id)
        current.copy(phase = ProjectCreatePhase.CONFIRMED, project = observed)
    }
    suspend fun resolve(intent: ProjectCreateIntent) = transition(intent, ProjectCreatePhase.CONFIRMED, ProjectCreatePhase.RESOLVED)
    suspend fun cancelReady(intent: ProjectCreateIntent) = transition(intent, ProjectCreatePhase.READY, ProjectCreatePhase.CANCELLED)
    // Explicit user review of the directory is distinct from proving which remote POST created an item.
    suspend fun reviewedUnknown(intent: ProjectCreateIntent) = transition(intent, ProjectCreatePhase.UNKNOWN, ProjectCreatePhase.REVIEWED)
    private suspend fun transition(intent: ProjectCreateIntent, from: ProjectCreatePhase, to: ProjectCreatePhase) = change(intent) {
        check(it.phase == from); it.copy(phase = to)
    }
    private suspend fun change(intent: ProjectCreateIntent, update: (PendingProjectCreate) -> PendingProjectCreate) = access {
        val current = requireNotNull(readDisk(intent.scope)); require(current.intent == intent)
        update(current).also(::writeDisk)
    }
    private fun file(scope: String): AtomicFile {
        require(scope.matches(Regex("[0-9a-f]{64}")))
        return AtomicFile(File(root, "$scope.bin"))
    }
    private fun readDisk(scope: String): PendingProjectCreate? {
        val file = file(scope)
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return null
        val bytes = file.readFully().also { require(it.size <= 32 * 1024) }
        val data = JSONObject(cipher.open(bytes, arrayOf("v1", scope)))
        require(data.getInt("version") == 1)
        val intent = ProjectCreateIntent(scope, data.getLong("generation"), data.getString("operation"), data.getString("name"), data.getBoolean("work"))
        val project = data.optJSONObject("project")?.let { ProviderProject(it.getString("id").also { id -> require(projectId.matches(id)) }, it.getString("title")) }
        val phase = ProjectCreatePhase.valueOf(data.getString("phase"))
        require((project != null) == (phase in setOf(ProjectCreatePhase.RECEIPT, ProjectCreatePhase.CONFIRMED, ProjectCreatePhase.RESOLVED)))
        return PendingProjectCreate(intent, phase, project)
    }
    private fun writeDisk(value: PendingProjectCreate) {
        val intent = value.intent
        val data = JSONObject().put("version", 1).put("generation", intent.generation).put("operation", intent.operation)
            .put("name", intent.name).put("work", intent.workMode).put("phase", value.phase.name)
            .put("project", value.project?.let { JSONObject().put("id", it.id).put("title", it.title ?: intent.name) })
        val sealed = cipher.seal(data.toString(), arrayOf("v1", intent.scope))
        check(root.mkdirs() || root.isDirectory)
        val file = file(intent.scope); val stream = file.startWrite()
        try { stream.write(sealed); file.finishWrite(stream) }
        catch (failure: Exception) { file.failWrite(stream); throw failure }
    }
    private suspend fun <T> access(block: () -> T): T = withContext(Dispatchers.IO) {
        lock.withLock { currentCoroutineContext().ensureActive(); block() }
    }
    private companion object { val lock = Mutex(); val projectId = Regex("g-p-[0-9a-f]{32}", RegexOption.IGNORE_CASE) }
}
