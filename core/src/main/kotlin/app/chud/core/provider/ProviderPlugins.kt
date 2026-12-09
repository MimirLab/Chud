package app.chud.core.provider

internal val providerPluginId = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,255}")

data class ProviderPlugin(
    val id: String, val title: String, val description: String?,
    val enabled: Boolean?, val status: String?, val requiresLocalExecutor: Boolean?,
) {
    val available get() = enabled == true && status == "ENABLED" && requiresLocalExecutor == false
}

fun ProviderResponse.plugins(): ProviderCursorPage<ProviderPlugin> {
    val items = requireNotNull(payload.array("items")).map { item ->
        val row = item.asJsonObject
        val id = requireNotNull(row.string("id")).also { require(providerPluginId.matches(it)) }
        val title = requireNotNull(row.string("title")?.trim()?.takeIf(String::isNotBlank))
        ProviderPlugin(id, title, row.string("description"), row.boolean("enabled"), row.string("status"), row.boolean("requiresLocalExecutor"))
    }.distinctBy(ProviderPlugin::id)
    val cursor = payload.string("cursor")?.takeIf(String::isNotBlank)?.also { require(it.length <= 4096) }
    return ProviderCursorPage(items, cursor)
}
