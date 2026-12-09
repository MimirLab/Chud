package app.chud.core.provider

import com.google.gson.JsonObject
import java.net.URI

data class ProviderVoice(val id: String, val name: String, val description: String?, val preview: URI?)
data class ProviderVoiceCatalogue(val selected: String?, val voices: List<ProviderVoice>)
enum class VoiceUpdateOutcome { CONFIRMED, DECLINED, UNCONFIRMED }
data class ProviderVoiceUpdate(val outcome: VoiceUpdateOutcome, val catalogue: ProviderVoiceCatalogue?)

private val voiceId = Regex("[a-z0-9_-]{1,128}", RegexOption.IGNORE_CASE)
private val previewHosts = setOf("cdn.openai.com", "cdn.oaistatic.com", "persistent.oaistatic.com")

fun ProviderResponse.voices(): ProviderVoiceCatalogue = payload.voiceCatalogue()

fun ProviderResponse.voiceUpdate(requestedId: String): ProviderVoiceUpdate {
    require(voiceId.matches(requestedId))
    val outcome = when (payload.string("outcome")) {
        "confirmed" -> VoiceUpdateOutcome.CONFIRMED
        "declined" -> VoiceUpdateOutcome.DECLINED
        "unconfirmed" -> VoiceUpdateOutcome.UNCONFIRMED
        else -> error("Unknown voice update result")
    }
    val catalogue = payload.get("catalogue")?.takeIf { it.isJsonObject }?.asJsonObject?.voiceCatalogue()
    require((catalogue?.selected == requestedId) == (outcome == VoiceUpdateOutcome.CONFIRMED))
    return ProviderVoiceUpdate(outcome, catalogue)
}

private fun JsonObject.voiceCatalogue(): ProviderVoiceCatalogue {
    val entries = requireNotNull(array("voices")).map { row ->
        val value = row.asJsonObject
        val id = requireNotNull(value.string("id")).also { require(voiceId.matches(it)) }
        val name = value.string("name")?.trim()?.takeIf(String::isNotEmpty) ?: id
        ProviderVoice(id, name, value.string("description")?.trim()?.takeIf(String::isNotEmpty), voicePreview(value.string("preview_url")))
    }.distinctBy(ProviderVoice::id)
    return ProviderVoiceCatalogue(string("selected")?.takeIf(voiceId::matches), entries)
}

private fun voicePreview(value: String?): URI? = value?.let {
    runCatching { URI(it) }.getOrNull()?.takeIf { uri ->
        uri.scheme.equals("https", ignoreCase = true) &&
            uri.host?.lowercase() in previewHosts && uri.rawUserInfo == null && uri.port == -1 && uri.rawFragment == null
    }
}
