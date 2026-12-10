package app.chud.android

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import app.chud.core.PendingTurn
import app.chud.core.TurnJournal
import app.chud.core.TurnReceipt
import app.chud.core.TurnRequest
import app.chud.core.TurnScope
import app.chud.core.TurnState
import app.chud.core.TurnConfiguration
import app.chud.core.TurnFile
import app.chud.core.QuestionReply
import app.chud.core.ConversationKey
import app.chud.core.SavedInstructionProof
import app.chud.core.turnInputDigest
import org.json.JSONArray
import org.json.JSONObject

internal class SqliteTurnJournal(context: Context, name: String = "turn-outbox.db") :
    SQLiteOpenHelper(context.applicationContext, name, null, 8), TurnJournal {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE active_scope (
                slot INTEGER PRIMARY KEY CHECK (slot = 1),
                account TEXT NOT NULL,
                workspace TEXT NOT NULL,
                conversation TEXT NOT NULL,
                generation INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE pending_turn (
                account TEXT NOT NULL,
                workspace TEXT NOT NULL,
                conversation TEXT NOT NULL,
                generation INTEGER NOT NULL,
                operation_id TEXT NOT NULL,
                parent_id TEXT NOT NULL,
                payload BLOB NOT NULL,
                state TEXT NOT NULL,
                receipt TEXT,
                observed_parent TEXT,
                payload_format INTEGER NOT NULL DEFAULT 0,
                remote_conversation TEXT,
                finished INTEGER NOT NULL DEFAULT 0,
                response_ids BLOB,
                PRIMARY KEY (account, workspace, conversation, generation, operation_id)
            )
            """.trimIndent(),
        )
        createDraftTable(db)
        createQueuedPromptTables(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(oldVersion in 1..7 && newVersion == 8)
        if (oldVersion == 1) createDraftTable(db)
        var lastRow: Long? = null
        while (true) {
            val record = db.rawQuery("""SELECT rowid,account,workspace,conversation,generation,operation_id,parent_id
                FROM pending_turn WHERE typeof(payload)='text' ${if (lastRow == null) "" else "AND rowid>?"} ORDER BY rowid LIMIT 1""",
                lastRow?.let { arrayOf(it.toString()) }).use { cursor ->
                if (!cursor.moveToFirst()) null else cursor.getLong(0) to Array(6) { cursor.getString(it + 1) }
            } ?: break
            val text = db.readBlobChunks("pending_turn", "payload", "rowid=?", arrayOf(record.first.toString())).toString(Charsets.UTF_8)
            val updated = ContentValues().apply { put("payload", turnCipher.seal(text, record.second)) }
            check(db.update("pending_turn", updated, "rowid=?", arrayOf(record.first.toString())) == 1)
            lastRow = record.first
        }
        val columns = db.rawQuery("PRAGMA table_info(pending_turn)", null).use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getString(1)) }
        }
        if ("payload_format" !in columns) db.execSQL("ALTER TABLE pending_turn ADD COLUMN payload_format INTEGER NOT NULL DEFAULT 0")
        if ("remote_conversation" !in columns) db.execSQL("ALTER TABLE pending_turn ADD COLUMN remote_conversation TEXT")
        if ("finished" !in columns) db.execSQL("ALTER TABLE pending_turn ADD COLUMN finished INTEGER NOT NULL DEFAULT 0")
        if ("observed_parent" !in columns) db.execSQL("ALTER TABLE pending_turn ADD COLUMN observed_parent TEXT")
        if ("response_ids" !in columns) db.execSQL("ALTER TABLE pending_turn ADD COLUMN response_ids BLOB")
        createQueuedPromptTables(db)
    }

    private fun createDraftTable(db: SQLiteDatabase) = db.execSQL(
        """
        CREATE TABLE branch_draft (
            workspace_scope TEXT NOT NULL,
            conversation TEXT NOT NULL,
            parent_id TEXT NOT NULL,
            saved_at INTEGER NOT NULL,
            encrypted_text BLOB NOT NULL,
            PRIMARY KEY (workspace_scope, conversation, parent_id)
        )
        """.trimIndent(),
    )

    fun activate(scope: TurnScope) {
        writableDatabase.transaction {
            val record = scope.values().apply { put("slot", 1) }
            check(insertWithOnConflict("active_scope", null, record, SQLiteDatabase.CONFLICT_REPLACE) != -1L)
        }
    }

    fun deactivate() {
        writableDatabase.transaction { delete("active_scope", "slot = 1", null) }
    }

    override fun stage(request: TurnRequest): PendingTurn = writableDatabase.transaction {
        requireActive(request.scope)
        val existing = find(request.scope, request.operationId)
        if (existing != null) {
            require(existing.request == request) { "A staged operation is immutable." }
            return@transaction existing
        }
        val record = request.scope.values().apply {
            put("operation_id", request.operationId)
            put("parent_id", request.parentMessageId)
            val identity = request.scope.args() + arrayOf(request.operationId, request.parentMessageId)
            val value = JSONObject().put("text", request.text).put("configuration", request.configuration?.json())
            put("payload", turnCipher.seal(value.toString(), identity))
            // Older same-schema readers reject this format instead of dropping privacy intent.
            put("payload_format", if (request.configuration?.temporaryChat != null) temporaryCreationFormat else 1)
            put("state", TurnState.READY.name)
        }
        insertOrThrow("pending_turn", null, record)
        PendingTurn(request, TurnState.READY, null)
    }

    override fun read(scope: TurnScope, operationId: String): PendingTurn = writableDatabase.transaction {
        requireActive(scope)
        requestedTurn(scope, operationId)
    }

    override fun claim(scope: TurnScope, operationId: String): TurnRequest? = writableDatabase.transaction {
        requireActive(scope)
        if (rawQuery("SELECT finished FROM pending_turn WHERE $turnWhere", scope.args() + operationId).use { it.moveToFirst() && it.getInt(0) == 1 }) return@transaction null
        val pending = requestedTurn(scope, operationId)
        if (pending.state != TurnState.READY) return@transaction null
        if (!allowsQueuedClaim(pending.request)) return@transaction null
        changeState(scope, operationId, TurnState.ACCEPTANCE_UNKNOWN)
        pending.request
    }

    override fun settle(receipt: TurnReceipt): PendingTurn = writableDatabase.transaction {
        requireActive(receipt.scope)
        val pending = requestedTurn(receipt.scope, receipt.operationId)
        require(pending.request.parentMessageId == receipt.parentMessageId) { "Receipt parent changed." }
        if (pending.receipt == receipt) return@transaction pending
        check(pending.state == TurnState.ACCEPTANCE_UNKNOWN) { "Turn cannot accept this receipt." }
        val (state, value) = when (receipt) {
            is TurnReceipt.Accepted -> TurnState.ACKNOWLEDGED to receipt.remoteTurnId
            is TurnReceipt.Rejected -> TurnState.REJECTED to receipt.code
        }
        changeState(receipt.scope, receipt.operationId, state, value, (receipt as? TurnReceipt.Accepted)?.observedParentMessageId)
        pending.copy(state = state, receipt = receipt)
    }

    /** A stream may retire early fragments. Keep every observed identity without replacing its first receipt. */
    fun observeRegeneration(request: TurnRequest, message: String): PendingTurn = writableDatabase.transaction {
        requireActive(request.scope)
        val pending = requestedTurn(request.scope, request.operationId)
        require(pending.request == request)
        val target = requireNotNull(request.configuration?.regeneration)
        require(message.isNotBlank() && message.length <= 256 && message !in target.existingMessages)
        check(pending.state in setOf(TurnState.ACCEPTANCE_UNKNOWN, TurnState.ACKNOWLEDGED))
        val observed = observedRegenerationMessages(request)
        if (message !in observed) {
            check(observed.size < 8192)
            val bytes = turnCipher.seal(JSONArray(observed + message).toString(), request.scope.args() + arrayOf(request.operationId, request.parentMessageId, "regeneration-responses-v1"))
            require(bytes.size <= 8 * 1024 * 1024)
            check(update("pending_turn", ContentValues().apply { put("response_ids", bytes) }, turnWhere, request.scope.args() + request.operationId) == 1)
        }
        if (pending.state == TurnState.ACCEPTANCE_UNKNOWN) {
            changeState(request.scope, request.operationId, TurnState.ACKNOWLEDGED, message)
            pending.copy(state = TurnState.ACKNOWLEDGED, receipt = TurnReceipt.Accepted(request.operationId, request.scope, request.parentMessageId, message))
        } else pending
    }

    fun observedRegenerationMessages(request: TurnRequest): List<String> = readableDatabase.transaction {
        requireActive(request.scope)
        val pending = requestedTurn(request.scope, request.operationId)
        require(pending.request == request && request.configuration?.regeneration != null)
        val absent = rawQuery("SELECT response_ids IS NULL FROM pending_turn WHERE $turnWhere", request.scope.args() + request.operationId).use {
            check(it.moveToFirst()); it.getInt(0) != 0
        }
        val observed = if (absent) emptyList() else {
            val bytes = readBlobChunks("pending_turn", "response_ids", turnWhere, request.scope.args() + request.operationId, maximum = 8 * 1024 * 1024)
            val list = JSONArray(turnCipher.open(bytes, request.scope.args() + arrayOf(request.operationId, request.parentMessageId, "regeneration-responses-v1")))
            require(list.length() <= 8192)
            List(list.length(), list::getString).also { ids -> require(ids.distinct() == ids && ids.all { it.isNotBlank() && it.length <= 256 && it !in requireNotNull(request.configuration?.regeneration).existingMessages }) }
        }
        (listOfNotNull((pending.receipt as? TurnReceipt.Accepted)?.remoteTurnId) + observed).distinct()
    }

    private fun SQLiteDatabase.requireActive(scope: TurnScope) {
        rawQuery("SELECT 1 FROM active_scope WHERE slot = 1 AND $scopeWhere", scope.args()).use {
            check(it.moveToFirst()) { "Turn scope is no longer active." }
        }
    }

    private fun SQLiteDatabase.requestedTurn(scope: TurnScope, operationId: String): PendingTurn =
        checkNotNull(find(scope, operationId)) { "Staged turn is unavailable." }

    /** Caller holds one transaction across metadata and the chunked payload. */
    private fun SQLiteDatabase.find(scope: TurnScope, operationId: String): PendingTurn? =
        rawQuery(
            "SELECT parent_id, state, receipt, payload_format, observed_parent FROM pending_turn WHERE $turnWhere",
            scope.args() + operationId,
        ).use {
            if (!it.moveToFirst()) return@use null
            val format = it.getInt(3)
            check(format in 0..1 || format == temporaryCreationFormat) { "Request content is retired or its format is unavailable." }
            val parent = it.getString(0)
            val encrypted = readBlobChunks("pending_turn", "payload", turnWhere, scope.args() + operationId)
            val payload = turnCipher.open(encrypted, scope.args() + arrayOf(operationId, parent))
            val value = if (format != 0) JSONObject(payload) else null
            val request = TurnRequest(operationId, scope, parent, value?.getString("text") ?: payload,
                value?.optJSONObject("configuration")?.configuration())
            check((format == temporaryCreationFormat) == (request.configuration?.temporaryChat != null)) { "Temporary creation requires its privacy-aware record format." }
            val state = TurnState.valueOf(it.getString(1))
            val receipt = when (state) {
                TurnState.ACKNOWLEDGED -> TurnReceipt.Accepted(operationId, scope, request.parentMessageId, it.getString(2), it.getString(4))
                TurnState.REJECTED -> TurnReceipt.Rejected(operationId, scope, request.parentMessageId, it.getString(2))
                TurnState.READY, TurnState.ACCEPTANCE_UNKNOWN -> null
            }
            PendingTurn(request, state, receipt)
        }

    fun checkpointConversation(scope: TurnScope, operationId: String, conversation: String) = writableDatabase.transaction {
        requireActive(scope)
        val old = remoteConversation(scope, operationId)
        require(old == null || old == conversation)
        check(update("pending_turn", ContentValues().apply { put("remote_conversation", conversation) },
            turnWhere, scope.args() + operationId) == 1)
    }

    fun remoteConversation(scope: TurnScope, operationId: String): String? =
        readableDatabase.rawQuery("SELECT remote_conversation FROM pending_turn WHERE $turnWhere", scope.args() + operationId).use {
            check(it.moveToFirst())
            it.getString(0)
        }

    // Keep selection, metadata and every ciphertext slice in one snapshot while finish can reseal rows.
    fun unfinished(account: String): PendingTurn? = readableDatabase.transaction(exclusive = false) {
        rawQuery(
            "SELECT account, workspace, conversation, generation, operation_id FROM pending_turn WHERE account = ? AND finished = 0 ORDER BY rowid DESC LIMIT 1",
            arrayOf(account),
        ).use {
            if (!it.moveToFirst()) return@use null
            val scope = TurnScope(ConversationKey(it.getString(0), it.getString(1), it.getString(2)), it.getLong(3))
            find(scope, it.getString(4))
        }
    }

    /** A dependency observation does not activate another operation's dispatch scope. */
    fun inspectFrozen(scope: TurnScope, operationId: String): PendingTurn? = readableDatabase.transaction(exclusive = false) {
        find(scope, operationId)
    }

    fun dependencyReference(scope: TurnScope, operationId: String): TurnDependencyReference? = readableDatabase.transaction {
        rawQuery("SELECT parent_id,state,receipt,observed_parent,payload_format,finished,remote_conversation FROM pending_turn WHERE $turnWhere",
            scope.args() + operationId).use { row ->
            if (!row.moveToFirst()) return@use null
            if (row.getInt(4) != 2) {
                val pending = requestedTurn(scope, operationId)
                return@use TurnDependencyReference(operationId, pending.request.parentMessageId, turnInputDigest(pending.request.text),
                    pending.state, pending.receipt, row.getInt(5) == 1, row.getString(6) ?: pending.request.configuration?.conversationId)
            }
            check(row.getInt(5) == 1)
            val parent = row.getString(0)
            val value = retiredPayload(scope, operationId, parent)
            val state = TurnState.valueOf(row.getString(1))
            check(state != TurnState.ACCEPTANCE_UNKNOWN)
            val receipt = when (state) {
                TurnState.ACKNOWLEDGED -> TurnReceipt.Accepted(operationId, scope, parent, row.getString(2), row.getString(3))
                TurnState.REJECTED -> TurnReceipt.Rejected(operationId, scope, parent, row.getString(2))
                TurnState.READY -> null
                TurnState.ACCEPTANCE_UNKNOWN -> error("Uncertain content cannot be retired.")
            }
            TurnDependencyReference(operationId, parent, value.getString("inputDigest").also { require(it.matches(Regex("[0-9a-f]{64}"))) },
                state, receipt, true, row.getString(6) ?: value.optional("conversation"))
        }
    }

    fun finished(scope: TurnScope, operationId: String): Boolean = readableDatabase.rawQuery(
        "SELECT finished FROM pending_turn WHERE $turnWhere", scope.args() + operationId,
    ).use { it.moveToFirst() && it.getInt(0) == 1 }

    fun finish(scope: TurnScope, operationId: String, instruction: SavedInstructionProof? = null) {
        writableDatabase.transaction {
            requireActive(scope)
            val retired = rawQuery("SELECT payload_format FROM pending_turn WHERE $turnWhere", scope.args() + operationId).use {
                check(it.moveToFirst()); it.getInt(0) == 2
            }
            if (retired) return@transaction
            val pending = requestedTurn(scope, operationId)
            val request = pending.request
            instruction?.let { proof ->
                require(pending.state == TurnState.ACKNOWLEDGED && proof.operationId == operationId &&
                    proof.requestedParent == request.parentMessageId && proof.target == request.configuration?.steering &&
                    proof.observedParent == (pending.receipt as? TurnReceipt.Accepted)?.observedParentMessageId)
            }
            val values = ContentValues().apply {
                put("finished", 1)
                // Uncertainty still needs the original intent. A verified Work instruction
                // needs its structural proof before its text/files can be discarded.
                if (pending.state != TurnState.ACCEPTANCE_UNKNOWN &&
                    (pending.state != TurnState.ACKNOWLEDGED || request.configuration?.steering == null || instruction != null)) {
                    val value = JSONObject().put("inputDigest", turnInputDigest(request.text))
                        .put("conversation", request.configuration?.conversationId).put("instruction", instruction?.json())
                    put("payload", turnCipher.seal(value.toString(), scope.args() + arrayOf(operationId, request.parentMessageId)))
                    put("payload_format", 2)
                }
            }
            check(update("pending_turn", values, turnWhere, scope.args() + operationId) == 1)
        }
    }

    /** Retire local work without falsifying its delivery state or erasing an uncertain receipt. */
    fun retireConversation(account: String, conversation: String) = writableDatabase.transaction {
        update("pending_turn", ContentValues().apply { put("finished", 1) },
            "account=? AND workspace=? AND (conversation=? OR remote_conversation=?)", arrayOf(account, account, conversation, conversation))
    }

    fun verifyInputParent(scope: TurnScope, operationId: String, parent: String): PendingTurn = writableDatabase.transaction {
        requireActive(scope)
        val pending = requestedTurn(scope, operationId)
        val accepted = pending.receipt as? TurnReceipt.Accepted ?: error("An input must be acknowledged before verifying its parent")
        if (accepted.observedParentMessageId != null) return@transaction pending
        val verified = accepted.copy(observedParentMessageId = parent)
        changeState(scope, operationId, pending.state, accepted.remoteTurnId, parent)
        pending.copy(receipt = verified)
    }

    /** Read only; finished controls are requalified against the current saved graph after restart. */
    fun confirmedInstructions(account: String, conversation: String): List<InstructionReference> = readableDatabase.transaction(exclusive = false) {
        rawQuery(
            "SELECT account,workspace,conversation,generation,operation_id,parent_id,payload_format FROM pending_turn WHERE workspace = ? AND conversation = ? AND finished = 1 AND state = ? ORDER BY rowid",
            arrayOf(account, conversation, TurnState.ACKNOWLEDGED.name),
        ).use { rows -> buildList {
            while (rows.moveToNext()) {
                val scope = TurnScope(ConversationKey(rows.getString(0), rows.getString(1), rows.getString(2)), rows.getLong(3))
                if (rows.getInt(6) == 2) {
                    retiredPayload(scope, rows.getString(4), rows.getString(5)).optJSONObject("instruction")?.instructionProof()?.let {
                        check(it.operationId == rows.getString(4) && it.requestedParent == rows.getString(5) && it.target.conversation == conversation)
                        add(InstructionReference.Verified(scope, it))
                    }
                } else {
                    val request = requestedTurn(scope, rows.getString(4)).request
                    if (request.configuration?.steering != null) add(InstructionReference.Intent(request))
                }
            }
        } }
    }

    private fun SQLiteDatabase.retiredPayload(scope: TurnScope, operation: String, parent: String): JSONObject = JSONObject(
        turnCipher.open(readBlobChunks("pending_turn", "payload", turnWhere, scope.args() + operation, maximum = 65536),
            scope.args() + arrayOf(operation, parent)))

    private fun SavedInstructionProof.json() = JSONObject().put("operation", operationId).put("parent", requestedParent)
        .put("node", node).put("observedParent", observedParent).put("fingerprint", fingerprint).put("target", JSONObject(target.toJson()))

    private fun JSONObject.instructionProof() = SavedInstructionProof(getString("operation"), getString("parent"), getString("node"),
        getString("observedParent"), getString("fingerprint"), app.chud.core.TurnSteering.parseJson(getJSONObject("target").toString()))

    private fun TurnConfiguration.json(): JSONObject = JSONObject()
        .put("model", model).put("effort", effort).put("work", workMode)
        .put("conversation", conversationId).put("project", projectId)
        .put("questionReply", questionReply?.let { JSONObject(it.toJson()) })
        .put("promptEdit", promptEdit?.let { JSONObject(it.toJson()) })
        .put("steering", steering?.let { JSONObject(it.toJson()) })
        .put("composerParent", composerParent)
        .put("queuedDraftId", queuedDraftId)
        .put("temporaryChat", temporaryChat?.let { JSONObject().put("personalized", it.personalized) })
        .put("disabledPluginIds", disabledPluginIds?.let(::JSONArray))
        .put("tool", tool?.json())
        .put("branchTarget", branchTarget?.json())
        .put("regeneration", regeneration?.json())
        .put("files", JSONArray(files.map { file -> JSONObject().put("file", file.fileId)
            .put("library", file.libraryId).put("name", file.name).put("mime", file.mime).put("attachment", file.attachmentId) }))

    private fun JSONObject.configuration() = TurnConfiguration(
        getString("model"), optional("effort"), getBoolean("work"), optional("conversation"), optional("project"),
        getJSONArray("files").let { files -> List(files.length()) { index ->
            files.getJSONObject(index).let { TurnFile(it.getString("file"), it.getString("library"), it.getString("name"), it.getString("mime"), it.optional("attachment")) }
        } },
        optJSONObject("questionReply")?.let { QuestionReply.parseJson(it.toString()) },
        optJSONObject("promptEdit")?.let { app.chud.core.PromptEdit.parseJson(it.toString()) },
        optJSONObject("steering")?.let { app.chud.core.TurnSteering.parseJson(it.toString()) },
        optional("composerParent"),
        optional("queuedDraftId"),
        if (isNull("disabledPluginIds")) null else getJSONArray("disabledPluginIds").let { list -> List(list.length(), list::getString) },
        optJSONObject("branchTarget")?.branchTarget(),
        optJSONObject("regeneration")?.regenerationTarget(),
        composerTool(),
        optJSONObject("temporaryChat")?.let { value -> app.chud.core.TemporaryChatCreation(
            if (value.isNull("personalized")) null else (value.get("personalized") as? Boolean ?: error("Invalid temporary-chat choice"))) },
    )

    private fun JSONObject.optional(key: String): String? = if (isNull(key)) null else getString(key)

    private fun SQLiteDatabase.changeState(scope: TurnScope, operationId: String, state: TurnState, receipt: String? = null, observedParent: String? = null) {
        val values = ContentValues().apply {
            put("state", state.name)
            put("receipt", receipt)
            put("observed_parent", observedParent)
        }
        check(update("pending_turn", values, turnWhere, scope.args() + operationId) == 1)
    }

    private fun TurnScope.values() = ContentValues().apply {
        put("account", conversation.account)
        put("workspace", conversation.workspace)
        put("conversation", conversation.conversation)
        put("generation", accountGeneration)
    }

    private fun TurnScope.args() = arrayOf(conversation.account, conversation.workspace, conversation.conversation, accountGeneration.toString())

    private companion object {
        const val temporaryCreationFormat = 3
        const val scopeWhere = "account = ? AND workspace = ? AND conversation = ? AND generation = ?"
        const val turnWhere = "$scopeWhere AND operation_id = ?"
        val turnCipher = LocalTextCipher("app.chud.android.staged-turn.v1")
    }
}
