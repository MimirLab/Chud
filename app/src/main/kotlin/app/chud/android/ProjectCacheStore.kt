package app.chud.android

import android.content.Context
import android.util.AtomicFile
import app.chud.core.provider.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

internal data class CachedProjects(
    val projects: ProjectSnapshot<ProviderProject>, val chats: Map<String, ProjectSnapshot<ProviderConversation>>,
    val details: Map<String, ProviderProjectDetails> = emptyMap(),
)
internal interface ProjectCache {
    suspend fun load(scope: String): CachedProjects?
    suspend fun save(scope: String, value: CachedProjects)
    suspend fun invalidate(scope: String) { save(scope, CachedProjects(ProjectSnapshot(), emptyMap())) }
}

/** Owner-requested list metadata only, encrypted and excluded from backup. Session proof precedes reads. */
internal class ProjectCacheStore(context: Context, directory: String = "project-cache") : ProjectCache {
    private val directory = File(context.noBackupFilesDir, directory)
    private val cipher = LocalTextCipher("app.chud.android.project-cache.v1")
    private fun file(scope: String): AtomicFile {
        require(scope.matches(Regex("[0-9a-f]{64}")))
        return AtomicFile(File(directory, "$scope.bin"))
    }
    override suspend fun invalidate(scope: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            val target = file(scope)
            target.delete()
            check(!target.baseFile.exists() && !File(target.baseFile.path + ".bak").exists())
        }
    }
    override suspend fun load(scope: String): CachedProjects? = access {
        val disk = file(scope)
        if (!disk.baseFile.isFile || disk.baseFile.length() > limit) return@access null
        val data = JSONObject(cipher.open(disk.readFully(), arrayOf("v1", scope)))
        require(data.getInt("version") == 1)
        val projects = decode(data.getJSONObject("projects")) { rows -> packet(scope, rows).projects().items }
        val chats = data.getJSONObject("chats")
        val details = data.optJSONObject("details")
        CachedProjects(projects, chats.keys().asSequence().associateWith { id ->
            decode(chats.getJSONObject(id)) { rows -> packet(scope, rows).projectThreads(id).items }
        }, details?.keys()?.asSequence()?.associateWith { id ->
            ProviderResponse.parse(JSONObject().put("scope", scope).put("payload", details.getJSONObject(id)).toString()).projectDetails(id)
        }.orEmpty())
    }
    override suspend fun save(scope: String, value: CachedProjects) { access {
        val chats = JSONObject()
        value.chats.forEach { (id, snapshot) -> chats.put(id, encode(snapshot) { item ->
            JSONObject().put("id", item.id).put("title", item.title).put("project", id)
        }) }
        val details = JSONObject()
        value.details.forEach { (id, item) -> details.put(id, JSONObject().put("id", item.project.id).put("title", item.project.title)
            .put("memoryScope", item.memoryScope).put("memoryReported", item.memoryReported)
            .put("privateProject", item.privateProject).put("ordinaryType", item.ordinaryType).put("chatCompatible", item.chatCompatible)
            .put("canWrite", item.canWrite).put("sourcesCompatible", item.sourcesCompatible)) }
        val data = JSONObject().put("version", 1).put("chats", chats).put("details", details).put("projects", encode(value.projects) { item ->
            JSONObject().put("id", item.id).put("title", item.title)
        }).toString()
        val sealed = cipher.seal(data, arrayOf("v1", scope))
        if (sealed.size > limit) return@access Unit
        check(directory.mkdirs() || directory.isDirectory)
        val disk = file(scope)
        val stream = disk.startWrite()
        try { stream.write(sealed); disk.finishWrite(stream) }
        catch (failure: Exception) { disk.failWrite(stream); throw failure }
    } }
    private suspend fun <T> access(block: () -> T): T? = withContext(Dispatchers.IO) {
        lock.withLock {
            currentCoroutineContext().ensureActive()
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null } // A cache failure never invalidates the live provider list.
        }
    }
    private fun packet(scope: String, rows: JSONArray) = ProviderResponse.parse(
        JSONObject().put("scope", scope).put("payload", JSONObject().put("items", rows)).toString())
    private fun <T> encode(page: ProjectSnapshot<T>, item: (T) -> JSONObject): JSONObject = JSONObject()
        .put("items", JSONArray(page.items.map(item))).put("cursor", page.nextCursor)
        .put("pages", page.pages).put("consumed", JSONArray(page.consumedCursors.toList()))
    private fun <T> decode(data: JSONObject, items: (JSONArray) -> List<T>): ProjectSnapshot<T> {
        val pages = data.getInt("pages").also { require(it >= 0) }
        val cursor = data.optString("cursor").takeIf(String::isNotBlank)?.also { require(it.length <= 4096) }
        val consumed = data.getJSONArray("consumed").let { list -> (0 until list.length()).map { list.getString(it).also { s -> require(s.isNotBlank() && s.length <= 4096) } }.toSet() }
        require(cursor == null || cursor !in consumed)
        val rows = items(data.getJSONArray("items"))
        require(pages > 0 || rows.isEmpty() && cursor == null && consumed.isEmpty())
        return ProjectSnapshot(rows, cursor, pages, consumed)
    }
    private companion object {
        const val limit = 8 * 1024 * 1024
        val lock = Mutex()
    }
}
