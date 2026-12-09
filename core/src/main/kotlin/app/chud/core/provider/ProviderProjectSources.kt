package app.chud.core.provider

data class ProviderProjectSource(val id: String, val conversation: String, val message: String, val title: String)

fun ProviderResponse.projectSources(): ProviderCursorPage<ProviderProjectSource> {
    val rows = requireNotNull(payload.array("items")).map { item ->
        val row = item.asJsonObject
        ProviderProjectSource(requireNotNull(row.string("id")).also { require(it.matches(Regex("[A-Za-z0-9_-]{1,256}"))) },
            requireNotNull(row.string("conversation_id")).also { require(it.matches(Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}", RegexOption.IGNORE_CASE))) },
            requireNotNull(row.string("message_id")).also { require(it.isNotBlank() && it.length <= 256) }, requireNotNull(row.string("title")))
    }
    require(rows.distinctBy { it.id }.size == rows.size)
    val rawCursor = payload.get("cursor")?.takeUnless { it.isJsonNull }
    require(rawCursor == null || rawCursor.isJsonPrimitive && rawCursor.asJsonPrimitive.isString)
    val cursor = rawCursor?.asString?.also { require(it.isNotBlank() && it.length <= 4096) }
    return ProviderCursorPage(rows, cursor)
}
