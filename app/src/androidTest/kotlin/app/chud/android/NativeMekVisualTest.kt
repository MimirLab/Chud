package app.chud.android

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.annotation.OptIn
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import android.content.res.Configuration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.Density
import androidx.media3.common.util.UnstableApi
import androidx.test.platform.app.InstrumentationRegistry
import app.chud.core.ConversationPrivacy
import app.chud.core.provider.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@OptIn(UnstableApi::class)
class NativeMekVisualTest {
    @get:Rule val compose=createAndroidComposeRule<ComponentActivity>()
    private val prefix="mek-visual-fixture-${UUID.randomUUID()}"
    private val base get()=compose.activity
    private val root by lazy{File(base.cacheDir,prefix).apply{mkdirs()}}
    private val preferenceFiles=mutableSetOf<String>()
    private val storage by lazy{object:ContextWrapper(base){
        override fun getApplicationContext():Context=this
        override fun getSharedPreferences(name:String,mode:Int):android.content.SharedPreferences {
            val mapped="$prefix.$name";preferenceFiles.add(mapped)
            return base.getSharedPreferences(mapped,mode)
        }
        override fun getCacheDir()=root
        override fun getNoBackupFilesDir()=root
    }}
    private val feed=MekFixtureFeed()
    private var playback:ReadAloudPlayback?=null
    @Before fun nativeWindow(){compose.runOnUiThread{
        base.enableEdgeToEdge();base.window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }}
    @After fun clean(){
        compose.runOnUiThread{playback?.close()}
        base.databaseList().filter{it.startsWith(prefix)}.forEach(base::deleteDatabase)
        preferenceFiles.forEach(base::deleteSharedPreferences);root.deleteRecursively()
    }
    private fun await(value:()->Boolean)=compose.waitUntil(10_000,value)
    private fun text(value:String)=await{compose.onAllNodesWithText(value,substring=true).fetchSemanticsNodes().isNotEmpty()}
    private fun capture(name:String,tag:String?=null){
        if(InstrumentationRegistry.getArguments().getString("fixture-preview")!="true")return
        File(base.cacheDir,"chud-fixture-mek-$name.png").outputStream().use{
            check((if(tag==null)compose.onRoot() else compose.onNodeWithTag(tag)).captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG,100,it))
        }
    }
    private fun show(appearance:AppearancePreferences,systemNight:State<Boolean>,fontScale:State<Float>,audio:ReadAloudPlayback?=null):NativeWorkspaceState {
        lateinit var workspace:NativeWorkspaceState
        compose.setContent{
            val jobs=rememberCoroutineScope();val density=LocalDensity.current
            workspace=remember{NativeWorkspaceState(feed,jobs)}
            LaunchedEffect(Unit){workspace.refresh()}
            val device=Configuration(LocalConfiguration.current).apply {
                uiMode=(uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    if(systemNight.value)Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            }
            CompositionLocalProvider(LocalContext provides storage,LocalConfiguration provides device,
                LocalDensity provides Density(density.density,fontScale.value)){
                SideEffect {
                    val bars=androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                    base.enableEdgeToEdge(bars,bars)
                }
                ChudTheme(systemTypeface=appearance.systemTypeface){
                    NativeWorkspaceScreen(workspace,BranchDraftStore(storage,prefix),{}, {error("No external browser in a visual fixture")},
                        audio=audio,appearance=appearance,composerStore=remember{ComposerDraftStore(storage,"$prefix.composer")},turnDatabase="$prefix.turns")
                }
            }
        }
        await{workspace.modelCatalogue!=null};return workspace
    }

    @Test fun fixedMekPaletteAndSystemTypefaceKeepTheNativeDraftSelectionAndModelChoiceAtLargeType() {
        storage.getSharedPreferences(prefix,Context.MODE_PRIVATE).edit().putString("theme","LIGHT").commit()
        val appearance=AppearancePreferences(storage,prefix);val systemNight=mutableStateOf(true);val scale=mutableStateOf(1f)
        assertFalse(storage.getSharedPreferences(prefix,Context.MODE_PRIVATE).contains("theme"))
        show(appearance,systemNight,scale)
        text("Wot’s the plan?");capture("home")
        val editor=compose.onNodeWithTag("home_composer")
        editor.performTextInput("Keep this draft while changing the chrome.")
        editor.performTextInputSelection(TextRange(5,15))
        compose.onNodeWithTag("composer_model_choice").performClick()
        compose.onNodeWithTag("model_tier_astra").performClick()
        await{compose.onNodeWithTag("model_tier_astra").fetchSemanticsNode().config[SemanticsProperties.Selected]}
        capture("models")
        compose.onNodeWithText("Done").performScrollTo().performClick()
        editor.assertTextContains("Keep this draft while changing the chrome.")
        assertEquals(TextRange(5,15),editor.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
        compose.runOnUiThread{systemNight.value=false;scale.value=1.6f;appearance.selectSystemTypeface(true)}
        editor.assertTextContains("Keep this draft while changing the chrome.")
        assertEquals(TextRange(5,15),editor.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
        compose.onNodeWithTag("composer_model_choice").assertTextContains("GPT-6.2 Astra")
        compose.onNodeWithContentDescription("Send message").assertIsDisplayed()
        val bounds=compose.onNodeWithContentDescription("Send message").fetchSemanticsNode().boundsInRoot
        val px=base.resources.displayMetrics.density
        assertTrue("Send target $bounds must be at least 48 dp at density $px",bounds.width>=48*px-1&&bounds.height>=48*px-1)
        assertTrue(AppearancePreferences(storage,prefix).systemTypeface)
        capture("large-system-font")
    }

    @Test fun firstRunScrapSignRequiresAcknowledgementAndStaysDismissedAfterReload() {
        val appearance = mutableStateOf(AppearancePreferences(storage, prefix))
        appearance.value.selectSystemTypeface(true)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.8f)) {
                ChudTheme(systemTypeface = true) {
                    androidx.compose.material3.Text("Synthetic native workspace")
                    FirstRunParodyNotice(appearance.value)
                }
            }
        }
        compose.onNodeWithTag("parody_intro").assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.onNodeWithTag("parody_intro").assertIsDisplayed()
        val button = compose.onNodeWithTag("parody_intro_accept").assertIsDisplayed()
        val bounds = button.fetchSemanticsNode().boundsInRoot
        assertTrue(bounds.height >= 48 * base.resources.displayMetrics.density - 1)
        capture("first-run-sign", "parody_intro")
        button.performClick()
        compose.onNodeWithTag("parody_intro").assertDoesNotExist()
        compose.runOnIdle { appearance.value = AppearancePreferences(storage, prefix) }
        compose.onNodeWithTag("parody_intro").assertDoesNotExist()
        assertTrue(appearance.value.hasSeenParodyNotice)
        assertTrue(appearance.value.systemTypeface)
    }

    @Test fun parodyIdentityCreditsOpenAiAndKeepsTheDraftAcrossAboutAtLargeText() {
        val appearance = AppearancePreferences(storage, prefix)
        val scale = mutableStateOf(1f)
        val workspace = show(appearance, mutableStateOf(true), scale)
        await { workspace.accountScope != null }
        compose.onNodeWithText(base.getString(R.string.chud_identity)).assertDoesNotExist()
        compose.onNodeWithText(base.getString(R.string.chud_service_credit)).assertDoesNotExist()
        capture("parody-home")
        val draft = "Keep my draft while I inspect the client identity."
        compose.onNodeWithTag("home_composer").performTextInput(draft)
        compose.runOnIdle { workspace.showSettings() }
        compose.onNodeWithText("About Chud").performScrollTo().performClick()
        compose.onNodeWithTag("chud_about").assertIsDisplayed()
        compose.onNode(hasText(base.getString(R.string.chud_identity)) and hasAnyAncestor(hasTestTag("chud_about"))).assertIsDisplayed()
        capture("parody-about", "chud_about")
        compose.runOnUiThread { scale.value = 1.8f }
        compose.onNode(hasText(base.getString(R.string.chud_connection_explanation)) and hasAnyAncestor(hasTestTag("chud_about"))).performScrollTo().assertIsDisplayed()
        compose.onNode(hasText(base.getString(R.string.chud_affiliation)) and hasAnyAncestor(hasTestTag("chud_about"))).performScrollTo().assertIsDisplayed()
        capture("parody-about-large", "chud_about")
        compose.onNodeWithText("Done").performClick()
        await { compose.onAllNodesWithTag("chud_about").fetchSemanticsNodes().isEmpty() }
        compose.runOnIdle { workspace.showSettings(app.chud.core.ChatGptSettingsPage.ACCOUNT) }
        compose.onNode(hasText(base.getString(R.string.chud_service_credit)) and hasAnyAncestor(hasTestTag("native_settings"))).performScrollTo().assertIsDisplayed()
        compose.onNode(hasText(base.getString(R.string.chud_connection_explanation)) and hasAnyAncestor(hasTestTag("native_settings"))).performScrollTo().assertIsDisplayed()
        compose.runOnIdle { workspace.backSettings(); workspace.backSettings() }
        compose.onNodeWithTag("home_composer").assertTextContains(draft)
    }

    @Test fun drawerAndSettingsKeepTheSameDraftModelAndTypefaceAtLargeText() {
        val appearance=AppearancePreferences(storage,prefix);val systemNight=mutableStateOf(true);val scale=mutableStateOf(1f)
        show(appearance,systemNight,scale)
        val draft="Keep this draft while browsing the workbench."
        compose.onNodeWithTag("home_composer").performTextInput(draft)
        compose.onNodeWithTag("composer_model_choice").performClick()
        compose.onNodeWithTag("model_tier_astra").performClick()
        compose.onNodeWithText("Done").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Open history").performClick()
        compose.onNodeWithText("Chat home").assertIsDisplayed()
        compose.onNodeWithText("Your Dot").assertIsDisplayed()
        capture("drawer","history_drawer")
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithTag("native_settings").assertIsDisplayed()
        compose.onNodeWithText("Usage").assertIsDisplayed()
        capture("settings","native_settings")
        compose.onNodeWithText("Appearance").performScrollTo().performClick()
        compose.onNodeWithText("Light").assertDoesNotExist()
        compose.onNodeWithText("Dark").assertDoesNotExist()
        compose.onNodeWithText("Use Android setting").assertDoesNotExist()
        compose.onNodeWithText("Android system font").performScrollTo().performClick()
        compose.runOnIdle{assertTrue(appearance.systemTypeface)}
        compose.runOnUiThread{scale.value=1.8f}
        compose.onNodeWithText("Android system font").performScrollTo().assertIsDisplayed()
        capture("appearance-large","native_settings")
        compose.onNodeWithContentDescription("Back to settings").performClick()
        compose.onNodeWithContentDescription("Close settings").performClick()
        compose.onNodeWithTag("home_composer").assertTextContains(draft)
        compose.onNodeWithTag("composer_model_choice").assertTextContains("GPT-6.2 Astra")
        compose.onNodeWithContentDescription("Open history").performClick()
        compose.onNodeWithText("Settings").assertIsDisplayed()
        compose.onNodeWithText("Refresh history").assertIsDisplayed()
        fun controlHeight(label:String)=compose.onNodeWithText(label).fetchSemanticsNode().boundsInRoot.height
        assertEquals(controlHeight("Chat home"),controlHeight("Your Dot"),1f)
        assertEquals(controlHeight("Settings"),controlHeight("Refresh history"),1f)
        capture("drawer-large","history_drawer")
        compose.onNodeWithContentDescription("Close history").performClick()
        compose.onNodeWithTag("home_composer").assertTextContains(draft)
    }

    @Test fun persistentAudioDeckSeeksMinimizesAndPreservesTheSelectedSpeedAcrossReplies() {
        val appearance=AppearancePreferences(storage,prefix);val systemNight=mutableStateOf(true);val scale=mutableStateOf(1f)
        val data=silentWav(90);var acquisitions=0
        val audio=ReadAloudPlayback(storage,ReadAloudQueueStore(storage,"$prefix.audio"),verifyReply={ConversationPrivacy.Ordinary}){_,write->
            acquisitions++;write(data);data.size.toLong()
        }
        playback=audio
        val workspace=show(appearance,systemNight,scale,audio)
        compose.onAllNodesWithText("Chud design").onFirst().assertIsDisplayed().performClick();text("Keep the chat fast. Put the loud bits in the chrome.")
        val revision=workspace.thread!!.visibleAssistantReply("reply",MekFixtureFeed.reply)!!.readAloudRevision()
        val item=ReadAloudItem(ReadAloudTarget(feed.account,MekFixtureFeed.chat,MekFixtureFeed.reply),revision,"Chud design · Message 1",node="reply",privacy=ConversationPrivacy.Ordinary,threadTitle="Chud design")
        compose.runOnUiThread{audio.play(item)}
        await{audio.seekable}
        compose.runOnIdle {
            assertEquals("Chud", audio.sessionPlayer().mediaMetadata.title.toString())
            assertEquals("Chud design", audio.sessionPlayer().mediaMetadata.artist.toString())
        }
        compose.onAllNodesWithText("Read Aloud", substring = false).assertCountEquals(0)
        compose.onNodeWithContentDescription("Pause audio").assertExists()
        compose.onNodeWithContentDescription("Expand player").performClick()
        compose.onNodeWithContentDescription("Pause playing reply").performClick()
        await{!audio.playRequested}
        compose.onNodeWithContentDescription("Resume audio").assertExists()
        compose.onNodeWithTag("reply_audio_seek").performTouchInput { click(androidx.compose.ui.geometry.Offset(width * .75f, centerY)) }
        // Pointer coordinates include the Slider thumb inset; check the intended seek region.
        await { audio.positionMs in 63_000L..72_000L }
        compose.onNodeWithTag("reply_audio_seek").performTouchInput { click(androidx.compose.ui.geometry.Offset(width * .25f, centerY)) }
        await { audio.positionMs in 18_000L..27_000L }
        compose.onNodeWithTag("reply_audio_seek").performTouchInput {
            swipe(androidx.compose.ui.geometry.Offset(width * .25f, centerY), androidx.compose.ui.geometry.Offset(width * .5f, centerY), 250)
        }
        await { audio.positionMs in 42_000L..48_000L }
        assertEquals(1, acquisitions)
        compose.runOnUiThread{audio.seek(30_000)}
        await{audio.positionMs in 29_500L..30_500L}
        compose.onNodeWithContentDescription("Forward 15 seconds").performClick()
        await{audio.positionMs in 44_500L..45_500L}
        compose.onNodeWithContentDescription("Back 15 seconds").performClick()
        await{audio.positionMs in 29_500L..30_500L}
        compose.onNodeWithContentDescription("Playback speed").performClick();compose.onNodeWithText("2.5×").performClick()
        await{audio.speed==2.5f}
        compose.onNodeWithContentDescription("Minimize player").performClick()
        compose.onNodeWithTag("reply_audio_seek").assertDoesNotExist()
        compose.onNodeWithContentDescription("Resume playing reply").assertIsDisplayed()
        capture("compact-player")
        compose.onNodeWithContentDescription("Expand player").performClick()
        compose.onNodeWithTag("reply_audio_seek").assertIsDisplayed()
        compose.onNodeWithContentDescription("Resume playing reply").performClick()
        await{audio.playRequested}
        compose.onNodeWithTag("reply_audio_seek").performTouchInput { click(androidx.compose.ui.geometry.Offset(width * .6f, centerY)) }
        await { audio.positionMs in 51_000L..57_000L }
        assertTrue(audio.playRequested)
        assertEquals(1, acquisitions)
        compose.onNodeWithTag("read_aloud_source").assertTextEquals("Chud design")
        capture("chat-audio")
        compose.runOnUiThread{audio.enqueue(item.copy(target=item.target.copy(message="second-synthetic-message"),revision="synthetic-audio-v2"))}
        await{audio.queue.size==1}
        compose.runOnUiThread{audio.next()}
        await{acquisitions==2&&audio.seekable}
        compose.runOnIdle { assertEquals("Chud design", audio.sessionPlayer().mediaMetadata.artist.toString()) }
        assertEquals(2.5f,audio.speed)
        compose.runOnUiThread{if(audio.playRequested)audio.toggle();systemNight.value=false}
        capture("system-day-audio")
        compose.runOnUiThread{scale.value=1.8f}
        val rootBounds=compose.onRoot().fetchSemanticsNode().boundsInRoot
        val px=base.resources.displayMetrics.density
        for(label in listOf("Back 15 seconds","Forward 15 seconds","Playback speed","Resume playing reply","Minimize player")) {
            val control=compose.onNodeWithContentDescription(label).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("$label has a real 48 dp target: $control at density $px",control.width>=48*px-1&&control.height>=48*px-1)
            assertTrue("$label stays inside the viewport at large type",control.left>=rootBounds.left-1&&control.right<=rootBounds.right+1&&control.top>=rootBounds.top-1&&control.bottom<=rootBounds.bottom+1)
        }
        compose.onNodeWithTag("read_aloud_source").assertTextEquals("Chud design")
        capture("large-player")
        compose.onNodeWithContentDescription("Minimize player").performClick()
        compose.onNodeWithContentDescription("Resume playing reply").assertIsDisplayed()
        compose.onNodeWithContentDescription("Expand player").assertIsDisplayed()
        compose.onNodeWithContentDescription("Audio queue").assertIsDisplayed()
        capture("large-compact-player")
        compose.runOnUiThread { audio.toggle() }
        await { audio.playRequested }
        val current = audio.current
        compose.onNodeWithContentDescription("Hide audio controls").performClick()
        compose.onNodeWithTag("read_aloud_player").assertDoesNotExist()
        compose.runOnIdle { assertTrue(audio.playRequested); assertEquals(current, audio.current); assertEquals(2.5f, audio.speed) }
        compose.onNodeWithContentDescription("Open activity").performClick()
        compose.onNodeWithText("Show audio controls").performClick()
        compose.onNodeWithContentDescription("Expand player").assertIsDisplayed()
        compose.runOnIdle { assertTrue(audio.playRequested); assertEquals(current, audio.current); assertEquals(2, acquisitions) }
        compose.runOnIdle{assertEquals(feed.account,workspace.accountScope)}
    }
}

private class MekFixtureFeed:ProjectFixtureFeed(){
    companion object{const val chat="00000000-0000-4000-8000-000000000650";const val reply="00000000-0000-4000-8000-000000000651"}
    private val levels=listOf(ProviderThinkingEffort("low","Low",null),ProviderThinkingEffort("medium","Medium",null),
        ProviderThinkingEffort("high","High",null),ProviderThinkingEffort("xhigh","Extra High",null),ProviderThinkingEffort("ultra","Ultra",null,available=false))
    private fun release(version:String)=ModelRelease(version,ModelTier.entries.associateWith{tier->
        ProviderModel("gpt-$version-${tier.name.lowercase()}","GPT-$version ${tier.label}",null,levels,"xhigh",workMode=true)
    })
    private val releases=listOf(release("6.2"),release("6.1"))
    private val catalogue=ModelCatalogue(releases.flatMap{it.models.values},releases[0].models[ModelTier.SOL],releases,emptyList())
    override suspend fun cachedModelCatalogue(scope:String)=catalogue
    override suspend fun modelCatalogue(scope:String)=catalogue
    override suspend fun list(offset:Int,scope:String?)=ProviderConversationPage(account,listOf(ProviderConversation(chat,"Chud design"),
        ProviderConversation("00000000-0000-4000-8000-000000000652","Local model research"),ProviderConversation("00000000-0000-4000-8000-000000000653","Audiobook pipeline")),null)
    override suspend fun thread(id:String,scope:String):ProviderThread {
        fun message(id:String,role:String,text:String)=JSONObject().put("id",id).put("author",JSONObject().put("role",role))
            .put("content",text).put("status","finished_successfully").put("end_turn",role=="assistant")
        val mapping=JSONObject().put("root",JSONObject().put("parent",JSONObject.NULL))
            .put("question",JSONObject().put("parent","root").put("message",message("00000000-0000-4000-8000-000000000654","user","How should the finished app feel?")))
            .put("reply",JSONObject().put("parent","question").put("message",message(reply,"assistant","Like a proper Mek built it.\n\nHeavy plates. Big controls. Clear words.\n\nKeep the chat fast. Put the loud bits in the chrome.")))
        return ProviderResponse.parse(JSONObject().put("scope",scope).put("payload",JSONObject().put("conversation_id",id).put("title","Chud design")
            .put("gizmo_id",JSONObject.NULL).put("is_temporary_chat",false).put("current_node","reply").put("mapping",mapping)).toString()).thread(id)
    }
}
