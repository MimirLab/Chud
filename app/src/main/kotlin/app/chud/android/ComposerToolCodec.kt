package app.chud.android

import app.chud.core.ComposerToolChoice
import app.chud.core.provider.ComposerToolsTarget
import org.json.JSONObject

internal fun ComposerToolChoice.json() = JSONObject().put("id", id).put("title", title)
internal fun JSONObject.asComposerTool(): ComposerToolChoice {
    val id = get("id"); val title = get("title")
    require(id is String && title is String)
    return ComposerToolChoice(id, title)
}
internal fun JSONObject.composerTool(): ComposerToolChoice? {
    val value = opt("tool")?.takeUnless { it === JSONObject.NULL } ?: return null
    require(value is JSONObject)
    return value.asComposerTool()
}
internal fun ComposerToolsTarget.json() = JSONObject().put("model", model).put("project", project ?: JSONObject.NULL)
    .put("workMode", workMode).put("temporary", temporary)
