package app.chud.android

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class DraftConversation(val scope: String, val id: String) {
    fun args() = arrayOf(scope, id)
}

internal data class BranchDraft(val parent: String, val text: String)

internal class BranchDraftStore(context: Context, private val databaseName: String = "turn-outbox.db") {
    private val context = context.applicationContext
    private val lock = Mutex()

    suspend fun read(conversation: DraftConversation, parent: String): BranchDraft? = access { db ->
        db.rawQuery(
            "SELECT encrypted_text FROM branch_draft WHERE $branchWhere",
            conversation.args() + parent,
        ).use { cursor ->
            if (!cursor.moveToFirst()) return@access null
            BranchDraft(parent, draftCipher.open(cursor.getBlob(0), conversation.args() + parent))
        }
    }

    suspend fun hasSaved(conversation: DraftConversation): Boolean = access { db ->
        db.rawQuery("SELECT 1 FROM branch_draft WHERE $conversationWhere LIMIT 1", conversation.args()).use {
            it.moveToFirst()
        }
    }

    suspend fun saved(conversation: DraftConversation): List<BranchDraft> = access { db ->
        db.rawQuery(
            """
            SELECT parent_id, encrypted_text FROM branch_draft
            WHERE $conversationWhere ORDER BY saved_at DESC, parent_id
            """.trimIndent(),
            conversation.args(),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val parent = cursor.getString(0)
                    val text = draftCipher.open(cursor.getBlob(1), conversation.args() + parent)
                    add(BranchDraft(parent, text))
                }
            }
        }
    }

    suspend fun save(conversation: DraftConversation, parent: String, text: String) {
        require(parent.isNotBlank() && text.isNotBlank())
        access { db ->
            val row = ContentValues().apply {
                put("workspace_scope", conversation.scope)
                put("conversation", conversation.id)
                put("parent_id", parent)
                put("saved_at", System.currentTimeMillis())
                put("encrypted_text", draftCipher.seal(text, conversation.args() + parent))
            }
            check(db.insertWithOnConflict("branch_draft", null, row, SQLiteDatabase.CONFLICT_REPLACE) != -1L)
        }
    }

    suspend fun delete(conversation: DraftConversation, parent: String) {
        access { db -> db.delete("branch_draft", branchWhere, conversation.args() + parent) }
    }

    private suspend fun <T> access(operation: (SQLiteDatabase) -> T): T = withContext(Dispatchers.IO) {
        lock.withLock { SqliteTurnJournal(context, databaseName).use { operation(it.writableDatabase) } }
    }

    private companion object {
        const val conversationWhere = "workspace_scope = ? AND conversation = ?"
        const val branchWhere = "$conversationWhere AND parent_id = ?"
        val draftCipher = LocalTextCipher("app.chud.android.branch-draft.v1")
    }
}

internal class LocalTextCipher(private val alias: String) {
    fun seal(text: String, identity: Array<String>): ByteArray {
        val cipher = sealingCipher(identity)
        return cipher.iv + cipher.doFinal(text.toByteArray(Charsets.UTF_8))
    }

    fun sealingCipher(identity: Array<String>): Cipher {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
        check(cipher.iv.size == ivBytes)
        cipher.updateAAD(associatedData(identity))
        return cipher
    }

    fun open(value: ByteArray, identity: Array<String>): String = openBytes(value, identity).toString(Charsets.UTF_8)

    fun openBytes(value: ByteArray, identity: Array<String>): ByteArray {
        require(value.size >= ivBytes + 16)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(create = false), GCMParameterSpec(128, value, 0, ivBytes))
        cipher.updateAAD(associatedData(identity))
        return cipher.doFinal(value, ivBytes, value.size - ivBytes)
    }

    private fun associatedData(identity: Array<String>): ByteArray =
        identity.joinToString("") { "${it.length}:$it" }.toByteArray(Charsets.UTF_8)

    @Synchronized
    private fun key(create: Boolean): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create) { "The local text encryption key is unavailable." }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey()
        }
    }

    private companion object {
        const val ivBytes = 12
    }
}
