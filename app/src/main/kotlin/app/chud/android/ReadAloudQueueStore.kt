package app.chud.android

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import app.chud.core.ConversationPrivacy
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class ReadAloudQueueSettings(val entries: List<ReadAloudItem>, val speed: Float)

internal class ReadAloudQueueStore(context: Context, private val name: String = "read-aloud.db") {
    private val context = context.applicationContext
    private val operations = Mutex()
    private val session = Any()
    private var epoch = 0L
    private val snapshots = mutableMapOf<String, Snapshot>()
    private data class Snapshot(val entries: List<ReadAloudItem>, val persisted: Set<Pair<ReadAloudTarget, String>>)
    private fun key(item: ReadAloudItem) = item.target to item.revision

    fun forgetSession() = synchronized(session) { epoch++; snapshots.clear() }

    fun forgetConversation(scope: String, conversation: String) = synchronized(session) {
        epoch++
        snapshots[scope]?.let { snapshot ->
            snapshots[scope] = snapshot.copy(entries = snapshot.entries.filterNot {
                it.target.conversation == conversation && !it.privacy.permitsAutomaticPersistence
            })
        }
    }

    private fun merge(persisted: List<ReadAloudItem>, snapshot: Snapshot?): List<ReadAloudItem> {
        if (snapshot == null) return persisted
        val fresh = persisted.associateBy(::key).toMutableMap()
        return buildList {
            for (item in snapshot.entries) {
                val replacement = fresh.remove(key(item))
                if (key(item) !in snapshot.persisted) add(item)
                else if (replacement != null) add(replacement.copy(name = item.name))
            }
            addAll(fresh.values)
        }
    }

    suspend fun load(scope: String): ReadAloudQueueSettings = access { database ->
        val (version, snapshot) = synchronized(session) { epoch to snapshots[scope] }
        val (saved, speed) = database.transaction {
            val speed = rawQuery("SELECT speed FROM listening_options WHERE scope = ?", arrayOf(scope)).use {
                if (it.moveToFirst()) it.getFloat(0) else 1f
            }
            entries(scope) to speed
        }
        val combined = merge(saved, snapshot)
        synchronized(session) {
            if (version == epoch) snapshots[scope] = Snapshot(combined, saved.map(::key).toSet())
        }
        ReadAloudQueueSettings(combined, speed)
    }

    suspend fun update(
        scope: String,
        transform: (List<ReadAloudItem>) -> List<ReadAloudItem>,
    ): List<ReadAloudItem> = access { database ->
        val (version, snapshot) = synchronized(session) { epoch to snapshots[scope] }
        val (updated, persisted) = database.transaction {
            val previous = entries(scope)
            val updated = transform(merge(previous, snapshot))
            require(updated.all { it.target.scope == scope }) { "Read Aloud queue crossed a workspace." }
            if (updated.map(::key).distinct().size != updated.size) throw SQLiteConstraintException("Duplicate Read Aloud reply")
            // Legacy references keep their existing unqualified identity until freshly
            // classified or explicitly removed. A new unknown/private entry stays in RAM.
            val legacy = previous.filter { it.privacy == ConversationPrivacy.Unknown }.map(::key).toSet()
            val durable = updated.filter { it.privacy.permitsAutomaticPersistence || it.privacy == ConversationPrivacy.Unknown && key(it) in legacy }
            delete("listening_queue", "scope = ?", arrayOf(scope))
            durable.forEachIndexed { index, item ->
                val row = ContentValues().apply {
                    put("scope", scope)
                    put("ordinal", index)
                    put("conversation", item.target.conversation)
                    put("message", item.target.message)
                    put("node", item.node)
                    put("revision", item.revision)
                    put("privacy_confirmed", if (item.privacy.permitsAutomaticPersistence) 1 else 0)
                }
                insertOrThrow("listening_queue", null, row)
            }
            updated to durable.map(::key).toSet()
        }
        synchronized(session) {
            if (version == epoch) snapshots[scope] = Snapshot(updated, persisted)
        }
        updated
    }

    suspend fun saveSpeed(scope: String, speed: Float) = access { database ->
        val row = ContentValues().apply {
            put("scope", scope)
            put("speed", speed)
        }
        check(database.insertWithOnConflict("listening_options", null, row, SQLiteDatabase.CONFLICT_REPLACE) >= 0)
    }

    private fun SQLiteDatabase.entries(scope: String): List<ReadAloudItem> =
        rawQuery(
            """
            SELECT conversation, message, node, revision, privacy_confirmed FROM listening_queue
            WHERE scope = ? ORDER BY ordinal
            """.trimIndent(),
            arrayOf(scope),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(ReadAloudItem(
                        target = ReadAloudTarget(scope, cursor.getString(0), cursor.getString(1)),
                        revision = cursor.getString(3),
                        name = "",
                        node = cursor.getString(2),
                        privacy = if (cursor.getInt(4) == 1) ConversationPrivacy.Ordinary else ConversationPrivacy.Unknown,
                    ))
                }
            }
        }

    private suspend fun <T> access(action: (SQLiteDatabase) -> T): T = withContext(Dispatchers.IO) {
        operations.withLock { Database(context, name).use { action(it.writableDatabase) } }
    }

    private class Database(context: Context, name: String) : SQLiteOpenHelper(context, name, null, 2) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("""
                CREATE TABLE listening_queue (
                    scope TEXT NOT NULL,
                    ordinal INTEGER NOT NULL,
                    conversation TEXT NOT NULL,
                    message TEXT NOT NULL,
                    node TEXT NOT NULL,
                    revision TEXT NOT NULL,
                    privacy_confirmed INTEGER NOT NULL DEFAULT 0 CHECK(privacy_confirmed IN (0, 1)),
                    PRIMARY KEY (scope, ordinal),
                    UNIQUE (scope, conversation, message, revision)
                )
            """.trimIndent())
            db.execSQL("""
                CREATE TABLE listening_options (
                    scope TEXT PRIMARY KEY NOT NULL,
                    speed REAL NOT NULL CHECK (speed BETWEEN 0.5 AND 3.0)
                )
            """.trimIndent())
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            check(oldVersion == 1 && newVersion == 2)
            db.execSQL("ALTER TABLE listening_queue ADD COLUMN privacy_confirmed INTEGER NOT NULL DEFAULT 0 CHECK(privacy_confirmed IN (0, 1))")
        }
    }
}
