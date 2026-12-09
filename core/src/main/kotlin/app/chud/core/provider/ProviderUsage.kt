package app.chud.core.provider

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import java.math.BigDecimal

data class ProviderUsageWindow(val seconds: Long?, val usedPercent: BigDecimal?, val resetsAt: Long?) {
    val remainingPercent: BigDecimal? get() = usedPercent?.let { BigDecimal.valueOf(100L) - it }
}

data class ProviderCredits(val balance: BigDecimal?, val unlimited: Boolean?)

data class ProviderUsage(
    val plan: String?,
    val primaryWindow: ProviderUsageWindow?,
    val secondaryWindow: ProviderUsageWindow?,
    val credits: ProviderCredits?,
)

fun ProviderResponse.usage(): ProviderUsage {
    val plan = payload.get("plan_type")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
        ?.asString?.takeIf { it.isNotBlank() && it.length <= 64 && it.none(Char::isISOControl) }
    val limits = payload.obj("rate_limit")
    val credits = payload.obj("credits")?.let { record ->
        val unlimited = record.get("unlimited")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean
        ProviderCredits(record.decimal("balance"), unlimited)
    }
    require(plan != null || limits != null || credits != null)
    return ProviderUsage(plan, limits?.obj("primary_window")?.window(), limits?.obj("secondary_window")?.window(), credits)
}

private fun JsonObject.window(): ProviderUsageWindow {
    val used = decimal("used_percent")?.takeIf { it.signum() >= 0 && it <= BigDecimal.valueOf(100L) }
    val reset = positiveLong("reset_at")?.takeIf { it <= 253_402_300_799L }
    return ProviderUsageWindow(positiveLong("limit_window_seconds"), used, reset)
}

private fun JsonObject.obj(key: String): JsonObject? = get(key)?.takeIf(JsonElement::isJsonObject)?.asJsonObject

private fun JsonObject.decimal(key: String): BigDecimal? = get(key)?.takeIf(JsonElement::isJsonPrimitive)
    ?.asString?.takeIf { it.length <= 64 }?.toBigDecimalOrNull()
    ?.takeIf { it.precision() <= 30 && it.scale() in -12..12 }

private fun JsonObject.positiveLong(key: String): Long? = decimal(key)?.let { value ->
    runCatching { value.longValueExact() }.getOrNull()?.takeIf { it > 0 }
}
