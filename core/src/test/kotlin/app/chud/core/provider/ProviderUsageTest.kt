package app.chud.core.provider

import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ProviderUsageTest {
    @Test
    fun readsAllowanceAndCreditsAsIndependentQuantities() {
        val usage = response("""{"plan_type":"test-plan","rate_limit":{"primary_window":null,"secondary_window":{
            "used_percent":19.5,"limit_window_seconds":604800,"reset_at":1800000000
        }},"credits":{"balance":"1250.75","unlimited":false}}""").usage()

        assertEquals("test-plan", usage.plan)
        assertNull(usage.primaryWindow)
        assertEquals(604_800L, usage.secondaryWindow?.seconds)
        assertEquals(1_800_000_000L, usage.secondaryWindow?.resetsAt)
        assertEquals(BigDecimal("80.5"), usage.secondaryWindow?.remainingPercent)
        assertEquals(ProviderCredits(BigDecimal("1250.75"), false), usage.credits)
    }

    @Test
    fun missingOrMalformedUsageDoesNotBecomeZero() {
        val usage = response("""{"rate_limit":{"primary_window":{"used_percent":101,"reset_at":1800000000000}},"credits":{"unlimited":null}}""").usage()
        assertNull(usage.plan)
        assertNull(usage.primaryWindow?.remainingPercent)
        assertNull(usage.primaryWindow?.resetsAt)
        assertEquals(ProviderCredits(null, null), usage.credits)
    }

    private fun response(payload: String): ProviderResponse = ProviderResponse.parse("""{"scope":"${"a".repeat(64)}","payload":$payload}""")
}
