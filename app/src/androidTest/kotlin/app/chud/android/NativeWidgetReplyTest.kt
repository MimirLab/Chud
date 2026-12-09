package app.chud.android

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import app.chud.core.provider.ProviderResponse
import app.chud.core.provider.streamMessage
import org.junit.Rule
import org.junit.Test
import java.io.File
import org.json.JSONObject
import org.json.JSONArray

class NativeWidgetReplyTest {
    @get:Rule val compose=createAndroidComposeRule<ComponentActivity>()
    private fun reply(readable: Boolean): app.chud.core.ConversationMessage {
        val widget=JSONObject()
        if(readable) widget.put("fallbackMarkdown","## Comparing options\n\nChoose the option that fits your task.\n\n| Option | Result |\n| --- | --- |\n| Quick | Short tasks |\n| Thorough | Complex tasks |")
        val message=JSONObject().put("id","widget-reply").put("author",JSONObject().put("role","assistant")).put("channel","final")
            .put("content",JSONObject().put("content_type","text").put("parts",JSONArray().put("<box>DIL.useState(0)</box>")))
            .put("metadata",JSONObject().put("model_dil_v2",widget))
        return ProviderResponse.parse(JSONObject().put("scope","a".repeat(64)).put("payload",JSONObject().put("message",message)).toString()).streamMessage()
    }

    @Test fun aReadableWidgetArrivesNativelyAndRetractsWithoutShowingItsProgram() {
        var message by mutableStateOf(reply(false))
        compose.setContent { ChudTheme() { Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxWidth().padding(16.dp).testTag("widget_fixture"),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                MessageContent(message,{error("No fixture navigation")},null,{error("No fixture image")},{error("No fixture image")})
            }
        } } }
        compose.onNodeWithText("A readable version of this interactive reply isn’t available yet.").assertIsDisplayed()
        compose.onNodeWithText("DIL.useState",substring=true).assertDoesNotExist()
        compose.runOnIdle { message=reply(true) }
        compose.onNodeWithText("Comparing options").assertIsDisplayed()
        compose.onNodeWithText("Complex tasks").assertIsDisplayed()
        compose.onNodeWithText("DIL.useState",substring=true).assertDoesNotExist()
        if(InstrumentationRegistry.getArguments().getString("fixture-preview")=="true") {
            File(compose.activity.cacheDir,"chud-fixture-widget.png").outputStream().use {
                compose.onNodeWithTag("widget_fixture").captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it)
            }
        }
        compose.runOnIdle { message=reply(false) }
        compose.onNodeWithText("A readable version of this interactive reply isn’t available yet.").assertIsDisplayed()
        compose.onNodeWithText("Comparing options").assertDoesNotExist()
    }
}
