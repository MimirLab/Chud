package app.chud.android

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import app.chud.core.ConversationPrivacy
import java.security.MessageDigest

internal class NativeReadingMark(context: Context, account: String, conversation: String, privacy: ConversationPrivacy) {
    private val preferences = context.getSharedPreferences("native_reading", Context.MODE_PRIVATE)
    private val key = MessageDigest.getInstance("SHA-256").digest("$account:$conversation".toByteArray()).toHexString()
    private var privacy = privacy
    var position by mutableStateOf(if (privacy.permitsAutomaticPersistence) read() else null)
        private set

    init { if (!privacy.permitsAutomaticPersistence) removeStored() }

    fun updatePrivacy(value: ConversationPrivacy) {
        if (privacy == value) return
        privacy = value
        if (!value.permitsAutomaticPersistence) removeStored()
        else if (position == null) position = read()
        // A visit-only position is never promoted to disk by a policy change.
    }

    fun save(id: String, offset: Int) {
        require(id.isNotBlank() && offset >= 0)
        position = id to offset
        if (privacy.permitsAutomaticPersistence) preferences.edit { putString(key, "$id:$offset") }
    }

    fun clear() {
        position = null
        removeStored()
    }

    private fun read(): Pair<String, Int>? = preferences.getString(key, null)?.let { value ->
        val offset = value.substringAfterLast(':').toIntOrNull()
        offset?.takeIf { it >= 0 }?.let { value.substringBeforeLast(':') to it }
    }

    private fun removeStored() {
        if (preferences.contains(key)) preferences.edit { remove(key) }
    }
}
