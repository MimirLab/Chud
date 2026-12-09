package app.chud.core.provider

data class ComposerToolsTarget(val model: String, val project: String?, val workMode: Boolean, val temporary: Boolean) {
    init {
        require(model.isNotBlank() && model.length <= 256)
        require(project == null || project.matches(Regex("g-p-[a-f0-9]{32}", RegexOption.IGNORE_CASE)))
    }
}
enum class ComposerToolUnavailable { ACCOUNT, MODEL, MODE, TEMPORARY }
data class ProviderComposerTool(val id: String, val title: String, val description: String?, val available: Boolean, val unavailable: ComposerToolUnavailable?)
data class ProviderComposerTools(val target: ComposerToolsTarget, val tools: List<ProviderComposerTool>)

fun ProviderResponse.composerTools(target: ComposerToolsTarget): ProviderComposerTools {
    val source = requireNotNull(payload.get("target")?.takeIf { it.isJsonObject }?.asJsonObject)
    require(source.string("model") == target.model && source.string("project") == target.project &&
        source.boolean("workMode") == target.workMode && source.boolean("temporary") == target.temporary)
    val tools = requireNotNull(payload.array("tools")).map { element ->
        require(element.isJsonObject); val item = element.asJsonObject
        val id = requireNotNull(item.string("id")).also { require(it.matches(Regex("[a-z][a-z0-9_]{0,63}"))) }
        val title = requireNotNull(item.string("title")).also { require(it.isNotBlank() && it.length <= 1024) }
        val description = item.string("description")?.also { require(it.length <= 8192) }
        val available = requireNotNull(item.boolean("available"))
        val unavailable = item.string("unavailable")?.let { ComposerToolUnavailable.valueOf(it.uppercase()) }
        require(available == (unavailable == null))
        ProviderComposerTool(id, title, description, available, unavailable)
    }
    require(tools.size <= 32 && tools.distinctBy { it.id }.size == tools.size)
    return ProviderComposerTools(target, tools)
}
