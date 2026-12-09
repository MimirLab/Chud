package app.chud.android

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.core.database.sqlite.transaction
import app.chud.core.*
import app.chud.core.provider.ProviderLibraryFile
import app.chud.core.provider.ThinkingLevel
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

internal sealed interface QueueDependency {
    data class Local(val scope: TurnScope, val operation: String) : QueueDependency
    data class Remote(val anchor: QueuedReplyAnchor) : QueueDependency
}

internal data class QueuedDraft(
    val id: String, val text: String, val origin: ComposerAddress,
    val choice: ComposerModelChoice, val workMode: Boolean, val project: String?,
    val files: List<ComposerAttachment>, val snapshot: String = id,
    val tool: app.chud.core.ComposerToolChoice? = null,
) {
    init {
        require(id.isQueueUuid() && snapshot.isQueueUuid() && text.isNotBlank())
        require(choice.model.isQueueKey() && (choice.effort == null || choice.effort.isQueueKey()))
        require(choice.title.length <= 4096 && (choice.effortLabel?.length ?: 0) <= 1024)
        require(listOfNotNull(origin.scope, origin.conversation, origin.parent, project).all { it.isQueueKey() })
        require(files.map { it.id }.distinct().size == files.size)
        require(files.none { it is ComposerAttachment.Local && it.upload != null })
    }
}

internal enum class QueuedPhase { QUEUED, PREPARING, BOUND, FINISHED, CANCELLED }
internal enum class QueuePause { USER, PREPARATION, CONTEXT, RECOVERY }
internal data class QueuedChain(val id: String, val account: String, val workspace: String,
                                val dependency: QueueDependency, val pause: QueuePause?)
internal interface QueuedRecord {
    val chain: QueuedChain
    val id: String
    val revision: Int
    val position: Long
    val phase: QueuedPhase
    val lease: String?
    val owner: String?
    val targetConversation: String?
    val targetParent: String?
    val bound: QueueDependency.Local?
}
internal data class QueuedHeader(override val chain: QueuedChain, override val id: String, override val revision: Int,
    override val position: Long, override val phase: QueuedPhase, override val lease: String?, override val owner: String?,
    override val targetConversation: String?, override val targetParent: String?, override val bound: QueueDependency.Local?,
    val preview: String, val choice: ComposerModelChoice, val fileCount: Int, val digest: String,
    val tool: app.chud.core.ComposerToolChoice? = null) : QueuedRecord
internal data class QueuedItem(val header: QueuedHeader, val draft: QueuedDraft) : QueuedRecord by header
internal data class QueueLease(val item: QueuedItem, val nonce: String, val owner: String,
                               val destination: QueuedReplyResolution.Ready)
internal data class QueuedSendPlan(val store: QueuedPromptStore, val item: QueuedItem, val owner: String,
                                  val destination: QueuedReplyResolution.Ready)

internal fun ComposerAttachment.queueFingerprint(): ComposerAttachment = when (this) {
    is ComposerAttachment.Local -> copy(upload = null)
    is ComposerAttachment.Library -> this
}

internal fun createQueuedPromptTables(db: SQLiteDatabase) {
    db.execSQL("""CREATE TABLE IF NOT EXISTS queue_chain (
        account TEXT NOT NULL, workspace TEXT NOT NULL, chain_id TEXT NOT NULL,
        anchor BLOB NOT NULL, pause TEXT, PRIMARY KEY(account,workspace,chain_id))""")
    db.execSQL("""CREATE TABLE IF NOT EXISTS queued_prompt (
        account TEXT NOT NULL, workspace TEXT NOT NULL, id TEXT NOT NULL, chain_id TEXT NOT NULL,
        position INTEGER NOT NULL CHECK(position >= 0), payload BLOB NOT NULL, summary BLOB NOT NULL, revision INTEGER NOT NULL CHECK(revision > 0),
        phase TEXT NOT NULL, lease TEXT, lease_owner TEXT, target_conversation TEXT, target_parent TEXT,
        bound_conversation TEXT, bound_generation INTEGER, bound_operation TEXT,
        PRIMARY KEY(account,workspace,id), UNIQUE(account,workspace,chain_id,position))""")
    db.execSQL("CREATE INDEX IF NOT EXISTS queued_prompt_order ON queued_prompt(account,workspace,chain_id,position)")
}

/** Queue authorization is checked in the same transaction as the outbox's sole dispatch claim. */
internal fun SQLiteDatabase.allowsQueuedClaim(request: TurnRequest): Boolean {
    val id = request.configuration?.queuedDraftId ?: return true
    return rawQuery("""SELECT 1 FROM queued_prompt q JOIN queue_chain c
        ON c.account=q.account AND c.workspace=q.workspace AND c.chain_id=q.chain_id
        WHERE q.account=? AND q.workspace=? AND q.id=? AND q.phase='BOUND'
        AND q.bound_operation=? AND q.bound_conversation=? AND q.bound_generation=? AND c.pause IS NULL""",
        arrayOf(request.scope.conversation.account, request.scope.conversation.workspace, id, request.operationId,
            request.scope.conversation.conversation, request.scope.accountGeneration.toString())).use { it.moveToFirst() }
}

internal class QueuedPromptStore(private val context: Context, private val database: String,
                                 private val maximum: Int = 256) {
    init { require(maximum > 0) }

    /** Only bounded previews are decrypted here; a full canonical payload is read for one item. */
    fun list(account: String, workspace: String): List<QueuedHeader> = journal { j -> headers(j.readableDatabase, account, workspace) }

    fun inspect(account: String, workspace: String, id: String): QueuedItem? = journal { j -> findItem(j.readableDatabase, account, workspace, id) }

    fun enqueue(account: String, workspace: String, dependency: QueueDependency, draft: QueuedDraft): QueuedItem = journal { j ->
        j.writableDatabase.transaction {
            require(draft.origin.scope == workspace)
            if (dependency is QueueDependency.Local) require(dependency.scope.conversation.let { it.account == account && it.workspace == workspace })
            findItem(this, account, workspace, draft.id)?.let { old ->
                require(old.draft == draft && compatible(old.chain.dependency, dependency)) { "A queued intent cannot be silently replaced." }
                return@transaction old
            }
            val all = headers(this, account, workspace)
            check(all.count { it.phase !in terminalPhases } < maximum) { "The message queue is full." }
            val parent = (dependency as? QueueDependency.Local)?.let { dep -> all.firstOrNull { it.bound == dep }?.chain }
            val chain = parent ?: all.firstOrNull { it.phase !in terminalPhases && compatible(it.chain.dependency, dependency) }?.chain
                ?: QueuedChain(UUID.randomUUID().toString(), account, workspace, dependency, null).also { chain ->
                    insertOrThrow("queue_chain", null, ContentValues().apply {
                        put("account", account); put("workspace", workspace); put("chain_id", chain.id)
                        put("anchor", cipher.seal(dependency.json().toString(), arrayOf(account, workspace, chain.id, "anchor")))
                    })
                }
            val position = Math.addExact(lastPosition(this, chain), 1)
            val payload = draft.json().toString()
            require(payload.length <= 16 * 1024 * 1024) { "The queued message is too large." }
            val digest = payload.queueDigest()
            val end = draft.text.offsetByCodePoints(0, minOf(160, draft.text.codePointCount(0, draft.text.length)))
            val summary = JSONObject().put("preview", draft.text.substring(0, end)).put("choice", draft.choice.json())
                .put("files", draft.files.size).put("digest", digest).put("tool", draft.tool?.json())
            insertOrThrow("queued_prompt", null, ContentValues().apply {
                put("account", account); put("workspace", workspace); put("id", draft.id); put("chain_id", chain.id)
                put("position", position); put("payload", cipher.seal(payload, arrayOf(account, workspace, chain.id, draft.id, "1")))
                put("summary", cipher.seal(summary.toString(), arrayOf(account, workspace, chain.id, draft.id, "summary", "1")))
                put("revision", 1); put("phase", QueuedPhase.QUEUED.name)
            })
            item(this, account, workspace, draft.id)
        }
    }

    fun pause(chain: QueuedChain, reason: QueuePause?) = journal { j -> j.writableDatabase.transaction {
        check(update("queue_chain", ContentValues().apply { put("pause", reason?.name) }, chainWhere, chain.args()) == 1)
    } }

    fun pauseIfUnpaused(chain: QueuedChain, reason: QueuePause) = journal { j -> j.writableDatabase.transaction {
        update("queue_chain", ContentValues().apply { put("pause", reason.name) }, "$chainWhere AND pause IS NULL", chain.args()) == 1
    } }

    fun pauseAll(account: String, workspace: String) = journal { j -> j.writableDatabase.transaction {
        update("queue_chain", ContentValues().apply { put("pause", QueuePause.USER.name) }, "account=? AND workspace=?", arrayOf(account, workspace))
    } }

    fun pauseConversation(account: String, conversation: String) = journal { j -> j.writableDatabase.transaction {
        val chains = headers(this, account, account).filter { item ->
            item.targetConversation == conversation || when (val dependency = item.chain.dependency) {
                is QueueDependency.Remote -> dependency.anchor.conversation == conversation
                is QueueDependency.Local -> dependency.scope.conversation.conversation == conversation ||
                    j.remoteConversation(dependency.scope, dependency.operation) == conversation
            }
        }.map { it.chain.id }.distinct()
        for (chain in chains) update("queue_chain", ContentValues().apply { put("pause", QueuePause.CONTEXT.name) },
            "account=? AND workspace=? AND chain_id=?", arrayOf(account, account, chain))
    } }

    fun cancel(account: String, workspace: String, id: String): Boolean = journal { j -> j.writableDatabase.transaction {
        val value = item(this, account, workspace, id)
        if (value.phase != QueuedPhase.QUEUED) return@transaction false
        setItem(value, ContentValues().apply { put("phase", QueuedPhase.CANCELLED.name) })
        true
    } }

    fun move(account: String, workspace: String, id: String, direction: Int): Boolean = journal { j -> j.writableDatabase.transaction {
        require(direction == -1 || direction == 1)
        val list = headers(this, account, workspace)
        val value = list.single { it.id == id }
        if (value.phase != QueuedPhase.QUEUED) return@transaction false
        val same = list.filter { it.chain.id == value.chain.id && it.phase !in terminalPhases }.sortedBy { it.position }
        val other = same.getOrNull(same.indexOf(value) + direction)?.takeIf { it.phase == QueuedPhase.QUEUED } ?: return@transaction false
        val temporary = Math.addExact(lastPosition(this, value.chain), 1)
        setItem(value, ContentValues().apply { put("position", temporary) })
        setItem(other, ContentValues().apply { put("position", value.position) })
        setItem(value, ContentValues().apply { put("position", other.position) })
        true
    } }

    fun dependency(item: QueuedRecord): QueueDependency = journal { j ->
        j.readableDatabase.rawQuery("""SELECT bound_conversation,bound_generation,bound_operation FROM queued_prompt
            WHERE account=? AND workspace=? AND chain_id=? AND position<? AND phase='FINISHED'
            ORDER BY position DESC LIMIT 1""", item.chain.args() + item.position.toString()).use { rows ->
            if (!rows.moveToFirst()) item.chain.dependency else QueueDependency.Local(TurnScope(
                ConversationKey(item.chain.account, item.chain.workspace, rows.getString(0)), rows.getLong(1)), rows.getString(2))
        }
    }

    fun prepare(account: String, workspace: String, id: String, revision: Int, owner: String,
                destination: QueuedReplyResolution.Ready): QueueLease? = journal { j -> j.writableDatabase.transaction {
        require(owner.isQueueUuid())
        require(destination.conversation.isNotBlank() && destination.conversation.length <= 256 && destination.parent.isNotBlank() && destination.parent.length <= 256)
        val value = item(this, account, workspace, id)
        if (value.phase != QueuedPhase.QUEUED || value.revision != revision || value.chain.pause != null || j.unfinished(account) != null)
            return@transaction null
        if (headers(this, account, workspace).any { it.chain.id == value.chain.id && it.position < value.position && it.phase !in terminalPhases })
            return@transaction null
        val nonce = UUID.randomUUID().toString()
        setItem(value, ContentValues().apply {
            put("phase", QueuedPhase.PREPARING.name); put("lease", nonce); put("lease_owner", owner)
            put("target_conversation", destination.conversation); put("target_parent", destination.parent)
        })
        QueueLease(value, nonce, owner, destination)
    } }

    /** Called only for a known terminal/missing local job, never by age or a speculative timeout. */
    fun releasePreparation(lease: QueueLease, pause: QueuePause?): Boolean = journal { j -> j.writableDatabase.transaction {
        val old = lease.item
        val current = item(this, old.chain.account, old.chain.workspace, old.draft.id)
        if (current.phase != QueuedPhase.PREPARING || current.lease != lease.nonce || current.owner != lease.owner) return@transaction false
        setItem(current, ContentValues().apply {
            put("phase", QueuedPhase.QUEUED.name); putNull("lease"); putNull("lease_owner")
            putNull("target_conversation"); putNull("target_parent")
        })
        if (pause != null) update("queue_chain", ContentValues().apply { put("pause", pause.name) }, "$chainWhere AND pause IS NULL", current.chain.args())
        true
    } }

    /** Stage and bind share one database transaction; no delete-then-stage recovery window. */
    fun bind(lease: QueueLease, request: TurnRequest) = journal { j -> bind(j, lease, request) }

    fun bind(journal: SqliteTurnJournal, lease: QueueLease, request: TurnRequest): PendingTurn = journal.writableDatabase.transaction {
        val old = lease.item
        val value = item(this, old.chain.account, old.chain.workspace, old.draft.id)
        check(value.phase == QueuedPhase.PREPARING && value.lease == lease.nonce && value.owner == lease.owner && value.revision == old.revision)
        check(value.chain.pause == null && journal.unfinished(value.chain.account) == null)
        val config = requireNotNull(request.configuration)
        require(request.scope.conversation.account == value.chain.account && request.scope.conversation.workspace == value.chain.workspace)
        require(request.scope.conversation.conversation == lease.destination.conversation && request.parentMessageId == lease.destination.parent)
        require(value.targetConversation == lease.destination.conversation && value.targetParent == lease.destination.parent)
        require(request.operationId == lease.nonce && request.text == value.draft.text && config.queuedDraftId == value.draft.id)
        require(config.model == value.draft.choice.model && config.workMode == value.draft.workMode && config.projectId == value.draft.project)
        require(config.tool == value.draft.tool)
        require(config.conversationId == lease.destination.conversation && effortMatches(value.draft.choice.effort, config.effort))
        require(config.files.size == value.draft.files.size && config.files.zip(value.draft.files).all { (remote, expected) ->
            remote.attachmentId == expected.id && remote.name == expected.name && remote.mime == expected.mime &&
                (expected !is ComposerAttachment.Library || remote.fileId == expected.file.fileId && remote.libraryId == expected.file.id)
        })
        journal.activate(request.scope)
        val pending = journal.stage(request)
        setItem(value, ContentValues().apply {
            put("phase", QueuedPhase.BOUND.name); put("bound_conversation", request.scope.conversation.conversation)
            put("bound_generation", request.scope.accountGeneration); put("bound_operation", request.operationId)
        })
        pending
    }

    fun finishBound(account: String, workspace: String, id: String): Boolean = journal { j -> j.writableDatabase.transaction {
        val value = item(this, account, workspace, id)
        if (value.phase != QueuedPhase.BOUND) return@transaction false
        val bound = requireNotNull(value.bound)
        val pending = j.inspectFrozen(bound.scope, bound.operation) ?: return@transaction false
        if (!j.finished(bound.scope, bound.operation)) return@transaction false
        if (pending.state == TurnState.REJECTED) {
            // Proven non-dispatch retains the draft, but a new attempt needs explicit
            // Resume. An uncertain or accepted operation never takes this path.
            setItem(value, ContentValues().apply {
                put("phase", QueuedPhase.QUEUED.name); putNull("lease"); putNull("lease_owner")
                putNull("target_conversation"); putNull("target_parent")
                putNull("bound_conversation"); putNull("bound_generation"); putNull("bound_operation")
            })
            update("queue_chain", ContentValues().apply { put("pause", QueuePause.PREPARATION.name) },
                "$chainWhere AND pause IS NULL", value.chain.args())
            return@transaction true
        }
        val phase = when (pending.state) {
            TurnState.ACKNOWLEDGED -> QueuedPhase.FINISHED
            TurnState.READY -> QueuedPhase.CANCELLED
            else -> return@transaction false
        }
        setItem(value, ContentValues().apply { put("phase", phase.name) })
        true
    } }

    private fun headers(db: SQLiteDatabase, account: String, workspace: String): List<QueuedHeader> = db.rawQuery(
        "SELECT $headerColumns FROM queued_prompt q JOIN queue_chain c ON c.account=q.account AND c.workspace=q.workspace AND c.chain_id=q.chain_id WHERE q.account=? AND q.workspace=? AND q.phase NOT IN ('FINISHED','CANCELLED') ORDER BY c.rowid,q.position,q.rowid",
        arrayOf(account, workspace),
    ).use { rows -> buildList { while (rows.moveToNext()) add(rows.header()) } }

    private fun item(db: SQLiteDatabase, account: String, workspace: String, id: String): QueuedItem =
        checkNotNull(findItem(db, account, workspace, id)) { "Queued message is unavailable." }

    private fun findItem(db: SQLiteDatabase, account: String, workspace: String, id: String): QueuedItem? = db.rawQuery(
        "SELECT $headerColumns FROM queued_prompt q JOIN queue_chain c ON c.account=q.account AND c.workspace=q.workspace AND c.chain_id=q.chain_id WHERE q.account=? AND q.workspace=? AND q.id=?",
        arrayOf(account, workspace, id),
    ).use { rows -> if (!rows.moveToFirst()) null else {
        val header = rows.header()
        val encrypted = db.readBlobChunks("queued_prompt", "payload", "account=? AND workspace=? AND id=? AND revision=?",
            arrayOf(account, workspace, id, header.revision.toString()))
        val payload = cipher.open(encrypted, arrayOf(account, workspace, header.chain.id, id, header.revision.toString()))
        check(payload.queueDigest() == header.digest)
        val draft = JSONObject(payload).draft()
        check(draft.id == id && draft.origin.scope == workspace && draft.choice == header.choice && draft.files.size == header.fileCount && draft.tool == header.tool)
        QueuedItem(header, draft)
    } }

    private fun Cursor.header(): QueuedHeader {
        fun text(name: String) = getString(getColumnIndexOrThrow(name))
        fun optional(name: String) = getColumnIndexOrThrow(name).let { if (isNull(it)) null else getString(it) }
        val account = text("account"); val workspace = text("workspace"); val chain = text("chain_id"); val id = text("id")
        val revision = getInt(getColumnIndexOrThrow("revision"))
        val anchor = JSONObject(cipher.open(getBlob(getColumnIndexOrThrow("anchor")), arrayOf(account, workspace, chain, "anchor"))).dependency()
        val summary = JSONObject(cipher.open(getBlob(getColumnIndexOrThrow("summary")), arrayOf(account, workspace, chain, id, "summary", revision.toString())))
        val bound = optional("bound_operation")?.let { operation -> QueueDependency.Local(
            TurnScope(ConversationKey(account, workspace, text("bound_conversation")), getLong(getColumnIndexOrThrow("bound_generation"))), operation) }
        return QueuedHeader(QueuedChain(chain, account, workspace, anchor, optional("pause")?.let(QueuePause::valueOf)), id, revision,
            getLong(getColumnIndexOrThrow("position")), QueuedPhase.valueOf(text("phase")), optional("lease"), optional("lease_owner"),
            optional("target_conversation"), optional("target_parent"), bound, summary.getString("preview"), summary.getJSONObject("choice").choice(),
            summary.getInt("files"), summary.getString("digest"), summary.composerTool())
    }

    private fun SQLiteDatabase.setItem(item: QueuedRecord, values: ContentValues) {
        check(update("queued_prompt", values, "account=? AND workspace=? AND id=?", arrayOf(item.chain.account, item.chain.workspace, item.id)) == 1)
    }

    private fun lastPosition(db: SQLiteDatabase, chain: QueuedChain): Long = db.rawQuery(
        "SELECT MAX(position) FROM queued_prompt WHERE account=? AND workspace=? AND chain_id=?", chain.args(),
    ).use { it.moveToFirst(); if (it.isNull(0)) -1 else it.getLong(0) }

    private fun <T> journal(block: (SqliteTurnJournal) -> T): T = SqliteTurnJournal(context, database).use(block)

    private companion object {
        val cipher = LocalTextCipher("app.chud.android.queued-prompt.v1")
        val terminalPhases = setOf(QueuedPhase.FINISHED, QueuedPhase.CANCELLED)
        const val chainWhere = "account=? AND workspace=? AND chain_id=?"
        const val headerColumns = "q.account,q.workspace,q.id,q.chain_id,q.position,q.revision,q.phase,q.lease,q.lease_owner,q.target_conversation,q.target_parent,q.bound_conversation,q.bound_generation,q.bound_operation,q.summary,c.anchor,c.pause"
        fun QueuedChain.args() = arrayOf(account, workspace, id)
        fun compatible(first: QueueDependency, second: QueueDependency): Boolean = when {
            first is QueueDependency.Local && second is QueueDependency.Local -> first == second
            first is QueueDependency.Remote && second is QueueDependency.Remote -> first.anchor.let { a -> second.anchor.let { b ->
                a.conversation == b.conversation && a.origin == b.origin &&
                    (a.task?.sameTask(b.task) == true || a.promptMessage == b.promptMessage &&
                        (a.task == null || b.task == null || a.task?.sameTask(b.task) == true))
            } }
            else -> false
        }
        fun effortMatches(expected: String?, actual: String?): Boolean = expected == actual ||
            expected != null && actual != null && ThinkingLevel.fromId(expected)?.let { it == ThinkingLevel.fromId(actual) } == true
    }
}

private fun String.isQueueUuid() = runCatching { UUID.fromString(this).toString() == this }.getOrDefault(false)
private fun String.isQueueKey() = isNotBlank() && length <= 256 && all { it.code in 33..126 }
private fun JSONObject.optional(name: String): String? = if (isNull(name)) null else getString(name)
private fun String.queueDigest(): String {
    var index = 0
    while (index < length) {
        val value = this[index++]
        if (Character.isHighSurrogate(value)) {
            require(index < length && Character.isLowSurrogate(this[index++])) { "The queued text contains invalid Unicode." }
        } else require(!Character.isLowSurrogate(value)) { "The queued text contains invalid Unicode." }
    }
    return MessageDigest.getInstance("SHA-256").digest(toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
private fun ComposerModelChoice.json() = JSONObject().put("model", model).put("title", title).put("effort", effort).put("label", effortLabel)
private fun JSONObject.choice() = ComposerModelChoice(getString("model"), getString("title"), optional("effort"), optional("label"))

private fun QueuedDraft.json() = JSONObject().put("id", id).put("snapshot", snapshot).put("text", text)
    .put("tool", tool?.json())
    .put("origin", JSONObject().put("scope", origin.scope).put("conversation", origin.conversation).put("parent", origin.parent))
    .put("choice", choice.json())
    .put("work", workMode).put("project", project).put("files", JSONArray(files.map { file ->
        JSONObject().put("id", file.id).put("name", file.name).put("mime", file.mime).also {
            when (file) {
                is ComposerAttachment.Local -> it.put("kind", "local").put("bytes", file.byteCount).put("sha256", file.sha256)
                is ComposerAttachment.Library -> it.put("kind", "library").put("node", file.file.id).put("file", file.file.fileId)
            }
        }
    }))

private fun JSONObject.draft(): QueuedDraft {
    val origin = getJSONObject("origin"); val choice = getJSONObject("choice"); val files = getJSONArray("files")
    return QueuedDraft(getString("id"), getString("text"), ComposerAddress(origin.getString("scope"), origin.optional("conversation"), origin.optional("parent")),
        ComposerModelChoice(choice.getString("model"), choice.getString("title"), choice.optional("effort"), choice.optional("label")), getBoolean("work"), optional("project"),
        List(files.length()) { index -> files.getJSONObject(index).let { file -> when (file.getString("kind")) {
            "local" -> ComposerAttachment.Local(file.getString("id"), file.getString("name"), file.getString("mime"), file.getLong("bytes"), file.getString("sha256"))
            "library" -> ComposerAttachment.Library(file.getString("id"), ProviderLibraryFile(file.getString("node"), file.getString("file"), file.getString("name"), file.getString("mime")))
            else -> error("Unknown queued attachment")
        } } }, getString("snapshot"), composerTool())
}

private fun QueueDependency.json(): JSONObject = when (this) {
    is QueueDependency.Local -> JSONObject().put("kind", "local").put("account", scope.conversation.account).put("workspace", scope.conversation.workspace)
        .put("conversation", scope.conversation.conversation).put("generation", scope.accountGeneration).put("operation", operation)
    is QueueDependency.Remote -> JSONObject().put("kind", "remote").put("conversation", anchor.conversation).put("promptNode", anchor.promptNode)
        .put("promptMessage", anchor.promptMessage).put("head", anchor.head).put("origin", anchor.origin).put("task", anchor.task?.let {
            JSONObject().put("working", it.working).put("exchange", it.exchange).put("turn", it.turn).put("chime", it.chime)
        })
}

private fun JSONObject.dependency(): QueueDependency = when (getString("kind")) {
    "local" -> QueueDependency.Local(TurnScope(ConversationKey(getString("account"), getString("workspace"), getString("conversation")), getLong("generation")), getString("operation"))
    "remote" -> QueueDependency.Remote(QueuedReplyAnchor(getString("conversation"), getString("promptNode"), getString("promptMessage"), getString("head"), optional("origin"),
        optJSONObject("task")?.let { RemoteTurnIdentity(it.optional("working"), it.optional("exchange"), it.optional("turn"), it.getInt("chime")) }))
    else -> error("Unknown queued dependency")
}
