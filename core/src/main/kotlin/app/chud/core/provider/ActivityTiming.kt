package app.chud.core.provider

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import kotlin.math.roundToLong

/** Provider-reported reasoning times, in seconds on the wire and milliseconds here. */
data class ActivityTiming(val startedAtMs: Long? = null, val completedAtMs: Long? = null, val durationMs: Long? = null) {
    init { require(listOfNotNull(startedAtMs, completedAtMs, durationMs).all { it >= 0 }) }
}

data class ActivityClock(val startedAtMs: Long? = null, val completedAtMs: Long? = null, val durationMs: Long? = null,
                         val state: ActivityState? = null) {
    val completed: Boolean get() = state == ActivityState.COMPLETE || completedAtMs != null || durationMs != null
}

/** One complete snapshot per source prevents a revised duration from being counted twice. */
fun Map<String, ActivityTiming>.receiveActivityTiming(source: String, value: ActivityTiming?): Map<String, ActivityTiming> =
    if (value == null) { if (source in this) this - source else this }
    else if (this[source] == value) this else this + (source to value)

fun Map<String, ActivityTiming>.activityClock(): ActivityClock {
    val start = values.mapNotNull(ActivityTiming::startedAtMs).minOrNull()
    val end = values.mapNotNull(ActivityTiming::completedAtMs).maxOrNull()?.takeIf { start == null || it >= start }
    val reported = values.mapNotNull(ActivityTiming::durationMs)
    val duration = if (start != null && end != null) end - start else if (reported.isNotEmpty())
        runCatching { reported.fold(0L) { total, value -> Math.addExact(total, value) } }.getOrNull() else null
    return ActivityClock(start, end, duration)
}

fun ProviderResponse.messageActivityTiming(): ActivityTiming? = payload.get("message")?.takeIf(JsonElement::isJsonObject)
    ?.asJsonObject?.activityTiming()

internal fun JsonObject.activityTiming(): ActivityTiming? {
    val metadata = get("metadata")?.takeIf(JsonElement::isJsonObject)?.asJsonObject ?: return null
    fun milliseconds(name: String): Long? = metadata.get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
        ?.asDouble?.takeIf { it.isFinite() && it >= 0.0 && it <= 253_402_300_799.0 }?.let { (it * 1000).roundToLong() }
    val start = milliseconds("reasoning_start_time")
    val end = milliseconds("reasoning_end_time")?.takeIf { start == null || it >= start }
    val duration = milliseconds("finished_duration_sec")
    return ActivityTiming(start, end, duration).takeIf { start != null || end != null || duration != null }
}
