package app.chud.android

import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.media3.common.util.UnstableApi

@OptIn(UnstableApi::class)
class MainActivity : ComponentActivity() {
    private lateinit var source: LiveConversationSource
    private var audio by mutableStateOf<ReadAloudPlayback?>(null)
    private val incoming = IncomingChatGptLinks()
    private var activeWorkspace: NativeWorkspaceState? = null
    private var bound = false
    private val audioConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            audio = (service as ReadAloudService.LocalBinder).playback
        }

        override fun onServiceDisconnected(name: ComponentName) {
            audio = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        incoming.restore(savedInstanceState, intent)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        source = LiveConversationSource(this)
        bound = bindService(ReadAloudService.bindIntent(this), audioConnection, BIND_AUTO_CREATE)
        val drafts = BranchDraftStore(this)
        val appearance = AppearancePreferences(this)
        setContent {
            val scope = rememberCoroutineScope()
            val workspace = remember { NativeWorkspaceState(source, scope, ProjectCacheStore(this@MainActivity)) }
            SideEffect { activeWorkspace = workspace }
            val signIn = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                if (result.resultCode == RESULT_OK) workspace.refresh()
            }
            LaunchedEffect(Unit) { workspace.refresh() }
            HandleIncomingChatGptLinks(incoming, workspace)
            BackHandler(enabled = workspace.selected != null || workspace.projectsOpen, onBack = workspace::back)
            ChudTheme(systemTypeface = appearance.systemTypeface) {
                NativeWorkspaceScreen(
                    workspace = workspace,
                    drafts = drafts,
                    signIn = {
                        audio?.restrictTo(null)
                        signIn.launch(Intent(this, ProviderSignInActivity::class.java))
                    },
                    openExternal = { openExternalLink(it) },
                    audio = audio,
                    appearance = appearance,
                )
                FirstRunParodyNotice(appearance)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        incoming.accept(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        incoming.save(outState, activeWorkspace?.pendingNativeLink())
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        if (bound) unbindService(audioConnection)
        audio = null
        activeWorkspace = null
        source.close()
        super.onDestroy()
    }
}
