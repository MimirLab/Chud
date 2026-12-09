package app.chud.android

import app.chud.core.*
import org.json.JSONArray
import org.json.JSONObject

internal fun ReplyActionTarget.json() = JSONObject().put("conversation", conversation).put("head", head).put("node", node)
    .put("message", message).put("project", project).put("snapshot", source.snapshot).put("canSave", source.canSave)
internal fun JSONObject.replyTarget() = ReplyActionTarget(getString("conversation"), getString("head"), getString("node"), getString("message"),
    optString("project").takeIf { it.isNotBlank() }, ReplyActionSource(getString("snapshot"), getBoolean("canSave")))
internal fun BranchTarget.json() = JSONObject().put("reply", reply.json()).put("prefix", prefix.fingerprint).put("count", prefix.visibleCount)
internal fun JSONObject.branchTarget() = BranchTarget(getJSONObject("reply").replyTarget(), BranchPrefix(getString("prefix"), getInt("count")))
internal fun RegenerationTarget.json() = JSONObject().put("source", source.json()).put("promptNode", promptNode).put("promptMessage", promptMessage)
    .put("promptSource", promptSource).put("promptPrefix", promptPrefix.fingerprint).put("promptCount", promptPrefix.visibleCount)
    .put("existingMessages", JSONArray(existingMessages)).put("variantCount", variantCount)
    .put("generation", generation?.let { JSONObject().put("reported", it.reportedModel).put("resolved", it.resolvedModel)
        .put("requested", it.requestedModel).put("default", it.conversationDefaultModel).put("effort", it.thinkingEffort) })
internal fun JSONObject.regenerationTarget() = RegenerationTarget(getJSONObject("source").branchTarget(), getString("promptNode"), getString("promptMessage"),
    getString("promptSource"), BranchPrefix(getString("promptPrefix"), getInt("promptCount")),
    getJSONArray("existingMessages").let { list -> List(list.length(), list::getString) }, getInt("variantCount"), optJSONObject("generation")?.let { value ->
        fun optional(key: String) = value.optString(key).takeIf(String::isNotBlank)
        ReplyGeneration(optional("reported"), optional("resolved"), optional("requested"), optional("default"), optional("effort")) })
