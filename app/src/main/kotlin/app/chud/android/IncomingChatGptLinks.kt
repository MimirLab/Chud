package app.chud.android

import android.content.Intent
import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.chud.core.ChatGptDestination
import app.chud.core.ChatGptLink
import java.util.UUID

internal data class PendingNativeLink(val target: ChatGptLink.AccountDestination, val scope: String?)
internal data class IncomingLinkDelivery(val id: String, val target: ChatGptLink, val scope: String? = null)

@Composable
internal fun HandleIncomingChatGptLinks(incoming: IncomingChatGptLinks, workspace: NativeWorkspaceState) {
    val delivery = incoming.pending
    LaunchedEffect(delivery?.id) {
        delivery?.let { workspace.followIncoming(it); incoming.consume(it.id) }
    }
}

/** A delivery is distinct from its URL, so repeated singleTop intents remain observable. */
internal class IncomingChatGptLinks {
    var pending by mutableStateOf<IncomingLinkDelivery?>(null)
        private set

    fun accept(intent: Intent?) {
        if (intent == null) return
        val address = when (intent.action) {
            Intent.ACTION_VIEW -> runCatching { intent.dataString }.getOrNull()?.let(ChatGptDestination::browserAddress)
            Intent.ACTION_SEND -> {
                if (intent.type != "text/plain") return
                runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.takeIf { it.length in 1..8192 }?.toString() }.getOrNull()
            }
            else -> return
        }
        val target = address?.let { ChatGptDestination.classify(ChatGptDestination.browserAddress(it) ?: it) } ?: ChatGptLink.Invalid
        pending = IncomingLinkDelivery(UUID.randomUUID().toString(), target)
    }

    fun consume(id: String) { if (pending?.id == id) pending = null }

    fun restore(saved: Bundle?, launch: Intent?) {
        if (saved == null) { accept(launch); return }
        if (!saved.getBoolean(HANDLED)) return
        val address = saved.getString(TARGET) ?: return
        val scope = saved.getString(SCOPE)
        if (scope != null && !Regex("[0-9a-f]{64}").matches(scope)) return
        val target = ChatGptDestination.classify(address) as? ChatGptLink.AccountDestination ?: return
        if (ChatGptDestination.accountAddress(target) != address) return
        pending = IncomingLinkDelivery(UUID.randomUUID().toString(), target, scope)
    }

    fun save(bundle: Bundle, workspace: PendingNativeLink?) {
        bundle.putBoolean(HANDLED, true)
        val current = pending
        val target = current?.target as? ChatGptLink.AccountDestination
        val retained = if (current != null) target?.let { PendingNativeLink(it, current.scope) } else workspace
        bundle.remove(TARGET); bundle.remove(SCOPE)
        retained?.let { bundle.putString(TARGET, ChatGptDestination.accountAddress(it.target)); bundle.putString(SCOPE, it.scope) }
    }

    private companion object {
        const val HANDLED = "chud.incoming.handled"
        const val TARGET = "chud.incoming.target"
        const val SCOPE = "chud.incoming.scope"
    }
}
