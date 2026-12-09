package app.chud.core.provider

data class ProviderProjectDetails(
    val project: ProviderProject, val memoryScope: String?, val memoryReported: Boolean,
    val privateProject: Boolean, val ordinaryType: Boolean,
    val chatCompatible: Boolean = ordinaryType,
    val canWrite: Boolean? = null,
    val sourcesCompatible: Boolean = ordinaryType,
) {
    val supportsWork get() = memoryReported && memoryScope != "project_v2" && privateProject && ordinaryType
}

fun ProviderResponse.projectDetails(expected: String): ProviderProjectDetails {
    val id = requireNotNull(payload.string("id"))
    require(id == expected && Regex("g-p-[0-9a-f]{32}", RegexOption.IGNORE_CASE).matches(id))
    return ProviderProjectDetails(ProviderProject(id, payload.string("title")), payload.string("memoryScope"),
        payload.boolean("memoryReported") == true, payload.boolean("privateProject") == true, payload.boolean("ordinaryType") == true,
        payload.boolean("chatCompatible") ?: (payload.boolean("ordinaryType") == true), payload.boolean("canWrite"),
        payload.boolean("sourcesCompatible") ?: (payload.boolean("ordinaryType") == true))
}
