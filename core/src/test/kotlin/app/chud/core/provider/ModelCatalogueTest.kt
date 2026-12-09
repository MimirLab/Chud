package app.chud.core.provider

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ModelCatalogueTest {
    private fun offer(id: String) = ProviderModel(id, id, null)

    @Test
    fun releaseSelectionPreservesTheCurrentTierIncludingDisplayAliases() {
        val oldSol = offer("old-sol")
        val newSol = offer("new-sol")
        val newAstra = offer("new-astra")
        val catalogue = ModelCatalogue(
            listOf(oldSol, newSol, newAstra), newAstra,
            listOf(ModelRelease("6.2", mapOf(ModelTier.ASTRA to newAstra, ModelTier.SOL to newSol)),
                ModelRelease("6.1", mapOf(ModelTier.SOL to oldSol))),
            aliases = mapOf("old-sol-alias" to oldSol.id, "new-sol-alias" to newSol.id),
        )
        assertEquals(newSol, catalogue.modelForRelease("6.2", oldSol.id))
        assertEquals(newSol, catalogue.modelForRelease("6.2", "old-sol-alias"))
        assertEquals(newSol, catalogue.modelForRelease("6.2", "new-sol-alias"))
        assertEquals(oldSol, catalogue.modelForRelease("6.1", newSol.id))
    }

    @Test
    fun missingTiersUseNearestEligibleOfferAndEmptyReleasesCannotSelectRawRows() {
        val oldSol = offer("old-sol")
        val tera = offer("target-tera")
        val astra = offer("target-astra")
        val disabledRaw = offer("raw-disabled-sol")
        val other = offer("chat-model")
        val releases = listOf(ModelRelease("6.2", mapOf(ModelTier.ASTRA to astra, ModelTier.TERA to tera)),
            ModelRelease("6.1", mapOf(ModelTier.SOL to oldSol)), ModelRelease("6.0", emptyMap()))
        val catalogue = ModelCatalogue(listOf(oldSol, tera, astra, disabledRaw, other), astra, releases, listOf(other))
        assertEquals(tera, catalogue.modelForRelease("6.2", oldSol.id))
        assertEquals(astra, catalogue.modelForRelease("6.2", other.id))
        assertEquals(astra, catalogue.modelForRelease("6.2", null))
        assertEquals(tera, catalogue.copy(defaultModel = oldSol).modelForRelease("6.2", other.id))
        assertNull(catalogue.modelForRelease("6.0", oldSol.id))
        assertNull(catalogue.modelForRelease("unknown", oldSol.id))
    }
}
