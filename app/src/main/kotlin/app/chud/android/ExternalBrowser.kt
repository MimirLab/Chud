package app.chud.android

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import app.chud.core.ChatGptDestination
import app.chud.core.ChatGptLink

internal fun Context.openExternalLink(link: ChatGptLink.External): Boolean {
    val external = ChatGptDestination.classify(link.url) as? ChatGptLink.External ?: return false
    val intent = Intent(Intent.ACTION_VIEW, external.url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
    return try {
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
