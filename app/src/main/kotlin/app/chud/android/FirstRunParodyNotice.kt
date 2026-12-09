package app.chud.android

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun FirstRunParodyNotice(appearance: AppearancePreferences) {
    if (appearance.hasSeenParodyNotice) return
    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(usePlatformDefaultWidth = false,
            dismissOnBackPress = false, dismissOnClickOutside = false),
    ) {
        Column(
            Modifier.widthIn(max = 520.dp).fillMaxWidth().fillMaxHeight(.9f)
                .windowInsetsPadding(WindowInsets.safeDrawing).padding(12.dp).testTag("parody_intro"),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Image(
                painterResource(R.drawable.chud_scrap_disclaimer),
                contentDescription = stringResource(R.string.chud_mek_disclaimer) + " " +
                    stringResource(R.string.chud_mek_credit) + " WAAAGH!",
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentScale = ContentScale.Fit,
            )
            Button(onClick = appearance::acknowledgeParodyNotice,
                modifier = Modifier.heightIn(min = 48.dp).fillMaxWidth().testTag("parody_intro_accept")) {
                Text("RIGHT. LET’S GO.")
            }
        }
    }
}
