package app.chud.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.chud.core.MessageAttachment

@Composable
internal fun MessageAttachmentCards(files: List<MessageAttachment>, download: ((MessageAttachment) -> Unit)?) {
    if (files.isEmpty()) return
    val visible = remember(files) { files.distinctBy(MessageAttachment::key) }
    LazyRow(Modifier.fillMaxWidth().testTag("message_attachments"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(visible, key = { _, file -> file.key }) { index, file ->
            Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.widthIn(min = 168.dp, max = 248.dp).testTag("message_attachment")) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(file.displayName, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val extension = file.displayName.substringAfterLast('.', "").takeIf { it.matches(Regex("[A-Za-z0-9]{1,8}")) }
                    val kind = extension?.uppercase() ?: when {
                        file.mime?.startsWith("image/") == true -> "Image"
                        file.mime?.startsWith("audio/") == true -> "Audio"
                        file.mime?.startsWith("video/") == true -> "Video"
                        file.mime?.startsWith("text/") == true -> "Text"
                        else -> "File"
                    }
                    Text(listOfNotNull(kind, file.byteCount?.fileSize()).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = { download?.invoke(file) }, enabled = download != null && file.reference != null,
                        modifier = Modifier.testTag("message_attachment_download_$index").semantics { contentDescription = "Download attachment ${file.displayName}" }) {
                        Text(when { file.reference == null -> "Unavailable"; download == null -> "Confirming…"; else -> "Download" })
                    }
                }
            }
        }
    }
}
