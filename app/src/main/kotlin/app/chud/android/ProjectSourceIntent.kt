package app.chud.android

import app.chud.core.ReplyActionTarget
import app.chud.core.provider.ProviderProjectSource
import java.util.UUID
import org.json.JSONObject

internal data class ProjectSourceIntent(val scope: String, val generation: Long, val operation: String,
                                       val target: ReplyActionTarget, val remove: ProviderProjectSource? = null) {
    init {
        require(scope.matches(Regex("[0-9a-f]{64}")) && generation >= 0)
        require(UUID.fromString(operation).toString() == operation)
        require(target.project != null && target.source.canSave)
        require(remove == null || remove.conversation == target.conversation && remove.message == target.message && remove.id.matches(Regex("[A-Za-z0-9_-]{1,256}")))
    }
    fun json() = JSONObject().put("version", 1).put("scope", scope).put("generation", generation).put("operation", operation)
        .put("target", target.json()).put("remove", remove?.json())
    companion object {
        fun parse(value: JSONObject): ProjectSourceIntent {
            require(value.getInt("version") == 1)
            return ProjectSourceIntent(value.getString("scope"), value.getLong("generation"), value.getString("operation"),
                value.getJSONObject("target").replyTarget(), value.optJSONObject("remove")?.projectSource())
        }
    }
}
internal fun ProviderProjectSource.json() = JSONObject().put("id", id).put("conversation_id", conversation).put("message_id", message).put("title", title)
internal fun JSONObject.projectSource() = ProviderProjectSource(getString("id").also { require(it.matches(Regex("[A-Za-z0-9_-]{1,256}"))) },
    getString("conversation_id"), getString("message_id"), getString("title"))
internal data class ProjectSourceMutationResult(val receipt: ProviderProjectSource?, val refused: Boolean, val dispatched: Boolean, val code: Int = 0)
