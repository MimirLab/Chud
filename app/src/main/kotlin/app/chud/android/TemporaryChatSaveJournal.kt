package app.chud.android

import android.content.Context
import android.util.AtomicFile
import app.chud.core.BranchPrefix
import app.chud.core.TemporaryChatSaveTarget
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class TemporaryChatSaveIntent(val scope: String, val operation: String, val target: TemporaryChatSaveTarget) {
    init {
        require(scope.matches(Regex("[0-9a-f]{64}")))
        require(UUID.fromString(operation).toString() == operation)
    }
    fun json() = JSONObject().put("scope", scope).put("operation", operation).put("target", target.json())
}
internal fun TemporaryChatSaveTarget.json() = JSONObject().put("conversation", conversation).put("head", head)
    .put("prefix", prefix.fingerprint).put("count", prefix.visibleCount)

internal enum class TemporaryChatSavePhase { READY, UNKNOWN, RECEIPT, CONFIRMED, RESOLVED, REFUSED, CANCELLED, REVIEWED }
internal data class PendingTemporaryChatSave(val intent: TemporaryChatSaveIntent, val phase: TemporaryChatSavePhase,
    val conversation: String? = null, val head: String? = null) {
    val terminal get() = phase in setOf(TemporaryChatSavePhase.RESOLVED, TemporaryChatSavePhase.REFUSED,
        TemporaryChatSavePhase.CANCELLED, TemporaryChatSavePhase.REVIEWED)
}
internal data class TemporaryChatSaveResult(val conversation: String? = null, val refused: Boolean = false)

/** One bounded encrypted recovery record per workspace. No title, transcript or completed-operation archive. */
internal class TemporaryChatSaveJournal(context: Context, directory: String = "temporary-chat-save") {
    private val root = File(context.noBackupFilesDir, directory)
    private val cipher = LocalTextCipher("app.chud.android.temporary-chat-save.v1")
    suspend fun read(scope: String): PendingTemporaryChatSave? = access { readDisk(scope) }
    suspend fun stage(intent: TemporaryChatSaveIntent): PendingTemporaryChatSave = access {
        val old = readDisk(intent.scope)
        if (old?.intent == intent) return@access old
        check(old == null || old.terminal)
        PendingTemporaryChatSave(intent, TemporaryChatSavePhase.READY).also(::write)
    }
    suspend fun claim(intent: TemporaryChatSaveIntent): Boolean = access {
        val old = requireNotNull(readDisk(intent.scope)); check(old.intent == intent)
        if (old.phase != TemporaryChatSavePhase.READY) false
        else { write(old.copy(phase = TemporaryChatSavePhase.UNKNOWN)); true }
    }
    suspend fun receipt(intent: TemporaryChatSaveIntent, result: TemporaryChatSaveResult) = change(intent) { old ->
        check(old.phase == TemporaryChatSavePhase.UNKNOWN)
        require(!result.refused || result.conversation == null)
        when {
            result.conversation != null -> {
                require(uuid.matches(result.conversation))
                old.copy(phase = TemporaryChatSavePhase.RECEIPT, conversation = result.conversation)
            }
            result.refused -> old.copy(phase = TemporaryChatSavePhase.REFUSED)
            else -> old
        }
    }
    suspend fun confirm(intent: TemporaryChatSaveIntent, head: String) = change(intent) {
        check(it.phase in setOf(TemporaryChatSavePhase.RECEIPT, TemporaryChatSavePhase.CONFIRMED))
        require(!it.conversation.isNullOrBlank() && head.isNotBlank() && head.length <= 256)
        it.copy(phase = TemporaryChatSavePhase.CONFIRMED, head = head)
    }
    suspend fun resolve(intent: TemporaryChatSaveIntent) = transition(intent, TemporaryChatSavePhase.CONFIRMED, TemporaryChatSavePhase.RESOLVED)
    suspend fun cancelReady(intent: TemporaryChatSaveIntent) = transition(intent, TemporaryChatSavePhase.READY, TemporaryChatSavePhase.CANCELLED)
    suspend fun finishReview(intent: TemporaryChatSaveIntent, expected: TemporaryChatSavePhase) = change(intent) {
        require(expected in setOf(TemporaryChatSavePhase.UNKNOWN, TemporaryChatSavePhase.RECEIPT))
        check(it.phase == expected); it.copy(phase = TemporaryChatSavePhase.REVIEWED)
    }
    private suspend fun transition(intent: TemporaryChatSaveIntent, from: TemporaryChatSavePhase, to: TemporaryChatSavePhase) = change(intent) {
        check(it.phase == from); it.copy(phase = to)
    }
    private suspend fun change(intent: TemporaryChatSaveIntent, action: (PendingTemporaryChatSave) -> PendingTemporaryChatSave) = access {
        val old = requireNotNull(readDisk(intent.scope)); check(old.intent == intent); action(old).also(::write)
    }
    private fun file(scope: String): AtomicFile {
        require(scope.matches(Regex("[0-9a-f]{64}")))
        return AtomicFile(File(root, "$scope.bin"))
    }
    private fun readDisk(scope: String): PendingTemporaryChatSave? {
        val file = file(scope); val backup = File(file.baseFile.path + ".bak")
        if (!file.baseFile.exists() && !backup.exists()) return null
        require(file.baseFile.length() <= 4096 && backup.length() <= 4096)
        val bytes = file.readFully().also { require(it.size <= 4096) }
        val value = JSONObject(cipher.open(bytes, arrayOf("temporary-save-v1", scope)))
        require(value.getInt("version") == 1)
        val source = value.getJSONObject("intent"); val target = source.getJSONObject("target")
        val intent = TemporaryChatSaveIntent(source.getString("scope"), source.getString("operation"),
            TemporaryChatSaveTarget(target.getString("conversation"), target.getString("head"), BranchPrefix(target.getString("prefix"), target.getInt("count"))))
        require(intent.scope == scope)
        val phase = TemporaryChatSavePhase.valueOf(value.getString("phase"))
        val conversation = value.optString("conversation").takeUnless { value.isNull("conversation") }
        val head = value.optString("head").takeUnless { value.isNull("head") }
        require(conversation == null || uuid.matches(conversation))
        require(head == null || head.isNotBlank() && head.length <= 256)
        require(phase !in setOf(TemporaryChatSavePhase.RECEIPT, TemporaryChatSavePhase.CONFIRMED, TemporaryChatSavePhase.RESOLVED) || conversation != null)
        require(phase !in setOf(TemporaryChatSavePhase.CONFIRMED, TemporaryChatSavePhase.RESOLVED) || head != null)
        return PendingTemporaryChatSave(intent, phase, conversation, head)
    }
    private fun write(value: PendingTemporaryChatSave) {
        check(root.mkdirs() || root.isDirectory)
        val data = JSONObject().put("version", 1).put("intent", value.intent.json()).put("phase", value.phase.name)
            .put("conversation", value.conversation).put("head", value.head)
        val bytes = cipher.seal(data.toString(), arrayOf("temporary-save-v1", value.intent.scope)); require(bytes.size <= 4096)
        val file = file(value.intent.scope); val output = file.startWrite()
        try { output.write(bytes); file.finishWrite(output) }
        catch (failure: Exception) { file.failWrite(output); throw failure }
    }
    private suspend fun <T> access(action: () -> T): T = withContext(Dispatchers.IO) {
        lock.withLock { currentCoroutineContext().ensureActive(); action() }
    }
    private companion object {
        val lock = Mutex()
        val uuid = Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}", RegexOption.IGNORE_CASE)
    }
}
