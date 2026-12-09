package app.chud.core.provider

import kotlin.math.abs

enum class ModelTier(val label: String) { LUNA("Luna"), TERA("Tera"), SOL("Sol"), ASTRA("Astra") }

data class ModelRelease(val version: String, val models: Map<ModelTier, ProviderModel>)

data class ModelCatalogue(
    val models: List<ProviderModel>,
    val defaultModel: ProviderModel? = null,
    val releases: List<ModelRelease> = emptyList(),
    val otherModels: List<ProviderModel> = models,
    private val aliases: Map<String, String> = emptyMap(),
) {
    fun displayedId(id: String): String = aliases[id] ?: id

    fun allows(id: String): Boolean = displayedId(id).let { visibleId ->
        releases.any { release -> release.models.values.any { it.id == visibleId } } ||
            otherModels.any { it.id == visibleId }
    }

    /** Resolve only picker-eligible offers; raw catalogue rows cannot enable a release or tier. */
    fun modelForRelease(version: String, currentId: String?): ProviderModel? {
        val target = releases.firstOrNull { it.version == version } ?: return null
        val current = currentId?.let(::displayedId)
        target.models.values.firstOrNull { it.id == current }?.let { return it }
        val tier = releases.firstNotNullOfOrNull { release ->
            release.models.entries.firstOrNull { it.value.id == current }?.key
        }
        if (tier != null) return target.models.entries.minWithOrNull(
            compareBy<Map.Entry<ModelTier, ProviderModel>> { abs(it.key.ordinal - tier.ordinal) }
                .thenBy { it.key.ordinal },
        )?.value
        val accountDefault = defaultModel?.id?.let(::displayedId)
        return target.models.values.firstOrNull { it.id == accountDefault }
            ?: ModelTier.entries.firstNotNullOfOrNull { target.models[it] }
    }
}

private val tierRelease = Regex(
    "(?:GPT[- ]+)?([0-9]{1,4}(?:[.][0-9]{1,4}){0,2}) +(Luna|Tera|Terra|Sol|Astra)",
    RegexOption.IGNORE_CASE,
)

private fun tierName(name: String): ModelTier =
    if (name.equals("Terra", ignoreCase = true)) ModelTier.TERA else ModelTier.valueOf(name.uppercase())

private fun ProviderModel.displayKey(): String {
    val label = title.trim()
    val match = tierRelease.matchEntire(label) ?: return label.lowercase()
    val (version, name) = match.destructured
    return "$version ${tierName(name)}"
}

fun ProviderResponse.modelCatalogue(): ModelCatalogue {
    val models = models()
    val indexed = models.associateBy(ProviderModel::id)
    val default = indexed[payload.string("default_model_slug")]
    val versions = payload.array("versions")?.toList().orEmpty()
    val grouped = linkedMapOf<String, MutableMap<ModelTier, ProviderModel>>()
    val eligible = linkedSetOf<String>()
    if (versions.isEmpty()) eligible.addAll(indexed.keys)
    for (entry in versions) {
        if (!entry.isJsonObject) continue
        val version = entry.asJsonObject
        if (version.boolean("range") == true) continue
        val label = version.string("label").orEmpty()
        val slugs = version.array("slugs")?.mapNotNull { slug ->
            slug.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        }.orEmpty()
        val inPicker = version.boolean("enabled") != false && version.boolean("disabled") != true
        if (inPicker) eligible.addAll(slugs)
        val knownTier = tierRelease.matchEntire(label)
            ?: slugs.singleOrNull()?.let(indexed::get)?.title?.let(tierRelease::matchEntire)
        if (knownTier != null) {
            val (number, name) = knownTier.destructured
            val tier = tierName(name)
            val family = grouped.getOrPut(number, ::linkedMapOf)
            if (inPicker) slugs.firstNotNullOfOrNull(indexed::get)?.let { family.putIfAbsent(tier, it) }
        }
    }
    val releases = grouped.map { (number, entries) -> ModelRelease(number, entries.toMap()) }.sortedWith(
        compareByDescending<ModelRelease> { it.version.substringBefore('.').toInt() }
            .thenByDescending { it.version.split('.').getOrNull(1)?.toInt() ?: 0 }
            .thenByDescending { it.version.split('.').getOrNull(2)?.toInt() ?: 0 },
    )
    val displayed = releases.flatMap { it.models.values }
    val displayedIds = displayed.mapTo(hashSetOf(), ProviderModel::id)
    val titleToModel = displayed.associateByTo(linkedMapOf(), ProviderModel::displayKey)
    val aliases = mutableMapOf<String, String>()
    val other = eligible.mapNotNull(indexed::get).filter { model ->
        if (model.id in displayedIds) return@filter false
        val visible = titleToModel.putIfAbsent(model.displayKey(), model)
        if (visible != null) aliases[model.id] = visible.id
        visible == null
    }
    return ModelCatalogue(models, default, releases, other, aliases)
}
