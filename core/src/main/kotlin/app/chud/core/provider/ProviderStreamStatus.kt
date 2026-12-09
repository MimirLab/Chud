package app.chud.core.provider

enum class ProviderStreamStatus { STREAMING, COMPLETE, FAILED, UNAVAILABLE, UNKNOWN }

fun ProviderResponse.streamStatus(): ProviderStreamStatus = when (payload.string("status")) {
    "IS_STREAMING" -> ProviderStreamStatus.STREAMING
    "COMPLETE" -> ProviderStreamStatus.COMPLETE
    "FAILURE" -> ProviderStreamStatus.FAILED
    "UNAVAILABLE" -> ProviderStreamStatus.UNAVAILABLE
    else -> ProviderStreamStatus.UNKNOWN
}
