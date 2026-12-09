package app.chud.core.provider

import com.google.gson.JsonObject

data class ProviderDataControls(
    val trainingAllowed: Boolean?,
    val codexTrainingAllowed: Boolean?,
    val personal: Boolean,
    val trainingEditable: Boolean,
)

enum class TrainingUpdateOutcome { CONFIRMED, DECLINED, UNCONFIRMED }
data class ProviderTrainingUpdate(val outcome: TrainingUpdateOutcome, val observation: ProviderDataControls?)

data class ProviderSharedLink(val id: String, val title: String?, val createdAt: String?, val workspaceLink: Boolean)
data class ProviderSharedLinkPage(val links: List<ProviderSharedLink>, val nextOffset: Int?)

enum class SharedLinkRemovalState { REMOVED, SHARED, UNCONFIRMED }

fun ProviderResponse.conversationDeleteFilesAvailable(): Boolean = requireNotNull(payload.boolean("delete_files_available"))

fun ProviderResponse.conversationDeleted(id: String): Boolean {
    require(shareId.matches(id) && payload.string("id") == id)
    return when (payload.string("state")) {
        "deleted" -> true
        "present" -> false
        else -> error("Unknown conversation deletion status")
    }
}

fun ProviderResponse.sharedLinkRemoval(id: String, workspaceLink: Boolean): SharedLinkRemovalState {
    require(shareId.matches(id) && payload.string("id") == id)
    require(payload.boolean("workspace_link") == workspaceLink)
    return when (payload.string("state")) {
        "removed" -> SharedLinkRemovalState.REMOVED
        "shared" -> SharedLinkRemovalState.SHARED
        "unconfirmed" -> SharedLinkRemovalState.UNCONFIRMED
        else -> error("Unknown shared-link removal status")
    }
}

private val shareId = Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}", RegexOption.IGNORE_CASE)

fun ProviderResponse.dataControls(): ProviderDataControls = payload.dataControls()

fun ProviderResponse.trainingUpdate(allowed: Boolean): ProviderTrainingUpdate {
    val outcome = when (payload.string("outcome")) {
        "confirmed" -> TrainingUpdateOutcome.CONFIRMED
        "declined" -> TrainingUpdateOutcome.DECLINED
        "unconfirmed" -> TrainingUpdateOutcome.UNCONFIRMED
        else -> error("Unknown training update result")
    }
    val observed = payload.get("observation")?.takeIf { it.isJsonObject }?.asJsonObject?.dataControls()
    require((observed?.trainingAllowed == allowed) == (outcome == TrainingUpdateOutcome.CONFIRMED))
    return ProviderTrainingUpdate(outcome, observed)
}

fun ProviderResponse.sharedLinks(offset: Int, pageSize: Int): ProviderSharedLinkPage {
    val rows = requireNotNull(payload.array("items"))
    val links = rows.map { row ->
        val link = row.asJsonObject
        require(link.boolean("mismatched_workspace") != true)
        val id = requireNotNull(link.string("id")).also { require(shareId.matches(it)) }
        ProviderSharedLink(id, link.string("title")?.takeIf(String::isNotBlank), link.string("created_at"),
            workspaceLink = link.boolean("workspace_link") == true)
    }.distinctBy(ProviderSharedLink::id)
    val next = Math.addExact(offset, rows.size())
    val total = payload.get("total")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asInt
    val hasMore = rows.size() > 0 && if (total != null) next < total else rows.size() >= pageSize
    return ProviderSharedLinkPage(links, next.takeIf { hasMore })
}

private fun JsonObject.dataControls(): ProviderDataControls {
    val personal = boolean("personal") == true
    val training = boolean("training")
    return ProviderDataControls(training, boolean("codex_training"), personal,
        trainingEditable = personal && training != null && boolean("training_editable") == true)
}
