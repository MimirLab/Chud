package app.chud.android

import app.chud.core.provider.ProviderProject
import org.json.JSONArray
import org.json.JSONObject

/** Preferences belong to the existing home draft, independent of its text/model/files. */
internal data class ComposerNewChatContext(
    val project: ProviderProject? = null, val disabledPluginIds: List<String>? = null,
) {
    init {
        require(project == null || Regex("g-p-[0-9a-f]{32}", RegexOption.IGNORE_CASE).matches(project.id))
        require(disabledPluginIds == null || disabledPluginIds.size <= 4096 && disabledPluginIds.distinct() == disabledPluginIds &&
            disabledPluginIds.all { Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,255}").matches(it) })
    }
    fun toJson(): JSONObject = JSONObject().put("version", 1)
        .put("project", project?.let { JSONObject().put("id", it.id).put("title", it.title) })
        .put("disabledPluginIds", disabledPluginIds?.let(::JSONArray))

    companion object {
        fun fromJson(value: JSONObject): ComposerNewChatContext {
            require(value.getInt("version") == 1)
            val project = if (!value.has("project") || value.isNull("project")) null else value.getJSONObject("project").let {
                ProviderProject(it.getString("id"), if (it.isNull("title")) null else it.optString("title").takeIf(String::isNotBlank))
            }
            val disabled = if (!value.has("disabledPluginIds") || value.isNull("disabledPluginIds")) null else value.getJSONArray("disabledPluginIds").let {
                ids -> (0 until ids.length()).map(ids::getString)
            }
            return ComposerNewChatContext(project, disabled)
        }
    }
}
