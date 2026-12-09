package app.chud.android

import android.content.Context

/** Share wire eligibility between catalogue reads and the final Send preflight. No payload is executable. */
internal fun Context.providerScript(name: String): String {
    var source = assets.open(name).bufferedReader().use { it.readText() }
    for ((marker, asset) in listOf("/*CHUD_COMPOSER_TOOLS*/" to "composer-tools.js", "/*CHUD_TEMPORARY_CHAT*/" to "temporary-chat.js")) {
        if (marker !in source) continue
        val helper = assets.open(asset).bufferedReader().use { it.readText() }
        source = source.replace(marker, "return ($helper)(input);")
    }
    return source
}
