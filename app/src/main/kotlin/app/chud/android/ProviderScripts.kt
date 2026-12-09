package app.chud.android

import android.content.Context

/** Share wire eligibility between catalogue reads and the final Send preflight. No payload is executable. */
internal fun Context.providerScript(name: String): String {
    val source = assets.open(name).bufferedReader().use { it.readText() }
    val marker = "/*CHUD_COMPOSER_TOOLS*/"
    if (marker !in source) return source
    val tools = assets.open("composer-tools.js").bufferedReader().use { it.readText() }
    return source.replace(marker, "return ($tools)(input);")
}
