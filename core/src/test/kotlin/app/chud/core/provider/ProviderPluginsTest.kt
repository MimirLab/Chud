package app.chud.core.provider

import kotlin.test.*

class ProviderPluginsTest {
    private fun packet(body: String) = ProviderResponse.parse("""{"scope":"${"a".repeat(64)}","payload":$body}""")
    @Test fun availabilityRequiresReportedAccountAndRuntimeEligibility() {
        val page = packet("""{"items":[
            {"id":"plugin-ready","title":"Ready","enabled":true,"status":"ENABLED","requiresLocalExecutor":false},
            {"id":"plugin-off","title":"Off","enabled":false,"status":"ENABLED","requiresLocalExecutor":false},
            {"id":"plugin-admin","title":"Admin","enabled":true,"status":"DISABLED_BY_ADMIN","requiresLocalExecutor":false},
            {"id":"plugin-local","title":"Local","enabled":true,"status":"ENABLED","requiresLocalExecutor":true},
            {"id":"plugin-unknown","title":"Unknown","enabled":true,"status":"FUTURE_STATUS"}
        ],"cursor":"opaque-next"}""").plugins()
        assertEquals(listOf(true, false, false, false, false), page.items.map { it.available })
        assertEquals("opaque-next", page.nextCursor)
        assertEquals("FUTURE_STATUS", page.items.last().status)
        assertFailsWith<IllegalArgumentException> { packet("""{"items":[{"id":"bad/path","title":"Bad"}]}""").plugins() }
    }
    @Test fun workProjectsNeedTheirOwnMatchingIdentityReportedMemoryAndPrivateOrdinaryType() {
        val id = "g-p-" + "1".repeat(32)
        val good = """{"id":"$id","title":"Synthetic project","memoryScope":"global","memoryReported":true,"privateProject":true,"ordinaryType":true}"""
        assertTrue(packet(good).projectDetails(id).supportsWork)
        for (bad in listOf(good.replace("global", "project_v2"), good.replace("\"privateProject\":true", "\"privateProject\":false"),
            good.replace("\"memoryReported\":true", "\"memoryReported\":false"), good.replace("\"ordinaryType\":true", "\"ordinaryType\":false"))) {
            assertFalse(packet(bad).projectDetails(id).supportsWork)
        }
        assertFailsWith<IllegalArgumentException> { packet(good).projectDetails("g-p-" + "2".repeat(32)) }
    }
}
