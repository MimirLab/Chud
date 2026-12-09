package app.chud.android

import android.content.Context
import androidx.compose.runtime.*
import androidx.core.content.edit
import app.chud.core.ConversationPrivacy
import app.chud.core.provider.writingBodyDigest
import org.json.JSONArray

internal enum class TableLayout(val label: String) { AUTOMATIC("Automatic"), TABLE("Table"), ROWS("Rows") }

/** Stores layout choices only: no cell text, provider identities, or conversation bodies. */
internal class TableLayoutPreferences(context: Context, file: String = "chud_table_layouts") {
    private val stored = context.getSharedPreferences(file, Context.MODE_PRIVATE)
    private val choices = linkedMapOf<String, TableLayout>()
    private var revision by mutableIntStateOf(0)
    var defaultLayout by mutableStateOf(parse(stored.getString("default", null)) ?: TableLayout.AUTOMATIC)
        private set
    init {
        runCatching { JSONArray(stored.getString("choices", "[]")) }.getOrNull()?.let { rows ->
            for (i in maxOf(0, rows.length() - LIMIT) until rows.length()) {
                val row = rows.optJSONArray(i) ?: continue
                val key = row.optString(0)
                val value = parse(row.optString(1))
                if (key.matches(Regex("[a-f0-9]{64}\\.[a-f0-9]{64}")) && value != null && value != TableLayout.AUTOMATIC) choices[key] = value
            }
        }
    }
    fun selectDefault(value: TableLayout) { defaultLayout = value; stored.edit { putString("default", value.name) } }
    fun choice(key: String): TableLayout? { revision; return choices[key] }
    fun select(key: String, value: TableLayout) {
        require(value != TableLayout.AUTOMATIC)
        choices.remove(key); choices[key] = value
        while (choices.size > LIMIT) choices.remove(choices.keys.first())
        save()
    }
    fun forget(reader: String) {
        if (choices.keys.removeAll { it.startsWith("$reader.") }) save()
    }
    fun resetSavedChoices() { choices.clear(); save() }
    private fun save() {
        val rows = JSONArray(); choices.forEach { (key, value) -> rows.put(JSONArray().put(key).put(value.name)) }
        stored.edit { putString("choices", rows.toString()) }; revision++
    }
    private fun parse(value: String?) = TableLayout.entries.firstOrNull { it.name == value }
    companion object { const val LIMIT = 256 }
}

/** Nonordinary choices live only with this reader visit and are never promoted to disk. */
internal class TableLayoutReader(private val store: TableLayoutPreferences, account: String, conversation: String, privacy: ConversationPrivacy) {
    private val reader = writingBodyDigest("chud-table-reader-v1\n$account\n$conversation")
    private var durable = privacy.permitsAutomaticPersistence
    private val visit = mutableStateMapOf<String, TableLayout>()
    init { if (!durable) store.forget(reader) }
    fun updatePrivacy(value: ConversationPrivacy) {
        if (durable && !value.permitsAutomaticPersistence) store.forget(reader)
        durable = value.permitsAutomaticPersistence
    }
    private fun key(owner: String) = "$reader.${writingBodyDigest("chud-table-owner-v1\n$owner") }"
    fun choice(owner: String) = visit[owner] ?: if (durable) store.choice(key(owner)) else null
    fun select(owner: String, value: TableLayout) {
        if (durable) { visit.remove(owner); store.select(key(owner), value) }
        else {
            if (visit.size >= TableLayoutPreferences.LIMIT && !visit.containsKey(owner)) visit.remove(visit.keys.first())
            visit[owner] = value
        }
    }
}

internal val LocalTableLayoutPreferences = staticCompositionLocalOf<TableLayoutPreferences?> { null }
internal val LocalTableLayoutReader = staticCompositionLocalOf<TableLayoutReader?> { null }
