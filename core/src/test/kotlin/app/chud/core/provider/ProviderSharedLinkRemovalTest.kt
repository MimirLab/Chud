package app.chud.core.provider

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

class ProviderSharedLinkRemovalTest {
    private val id = "00000000-0000-4000-8000-000000000075"
    private fun response(state: String, returned: String = id, audience: String = "false") =
        ProviderResponse.parse("""{"scope":"${"a".repeat(64)}","payload":{"id":"$returned","workspace_link":$audience,"state":"$state"}}""")

    @Test fun onlyAnExactTargetAndAudienceCanConfirmRemoval() {
        assertEquals(SharedLinkRemovalState.REMOVED, response("removed").sharedLinkRemoval(id, false))
        assertEquals(SharedLinkRemovalState.SHARED, response("shared").sharedLinkRemoval(id, false))
        assertEquals(SharedLinkRemovalState.UNCONFIRMED, response("unconfirmed").sharedLinkRemoval(id, false))
        assertFails { response("removed", "00000000-0000-4000-8000-000000000076").sharedLinkRemoval(id, false) }
        assertFails { response("removed", audience = "true").sharedLinkRemoval(id, false) }
        assertFails { response("removed", audience = "null").sharedLinkRemoval(id, false) }
        assertFails { response("unknown").sharedLinkRemoval(id, false) }
    }
}
