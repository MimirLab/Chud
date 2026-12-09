package app.chud.android

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.IBinder
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.MediaStyleNotificationHelper
import androidx.media3.session.SessionCommands

@OptIn(UnstableApi::class)
class ReadAloudService : MediaSessionService() {
    private lateinit var source: LiveConversationSource
    private lateinit var audio: ReadAloudPlayback
    private lateinit var session: MediaSession
    private var starting = false
    private var abandonedStart = false
    private var preparingNotification = false
    private var destroying = false

    internal class LocalBinder(val playback: ReadAloudPlayback) : Binder()

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Read Aloud", NotificationManager.IMPORTANCE_LOW))
        val provider = DefaultMediaNotificationProvider.Builder(this)
            .setNotificationId(NOTIFICATION_ID)
            .setChannelId(CHANNEL)
            .build()
        provider.setSmallIcon(R.drawable.ic_read_aloud_notification)
        setMediaNotificationProvider(provider)

        source = LiveConversationSource(this)
        audio = ReadAloudPlayback(
            this,
            verifyReply = source::verifyReadAloudReply,
            requestForeground = ::requestPlaybackStart,
            onPreparing = ::keepForegroundDuringHandoff,
            onIdle = ::finishPreparing,
            acquire = source::readAloud,
        )
        session = MediaSession.Builder(this, audio.sessionPlayer())
            .setSessionActivity(openChud())
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                ): MediaSession.ConnectionResult {
                    if (!allowed(controller)) return MediaSession.ConnectionResult.reject()
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(SessionCommands.EMPTY)
                        .setAvailablePlayerCommands(PLAYBACK_COMMANDS)
                        .build()
                }
            })
            .build()
        addSession(session)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        session.takeIf { allowed(controllerInfo) }

    override fun onBind(intent: Intent?): IBinder? =
        if (intent?.action == BIND_IN_APP) LocalBinder(audio) else super.onBind(intent)

    private fun allowed(controller: MediaSession.ControllerInfo): Boolean =
        controller.packageName == packageName || controller.isTrusted

    private fun requestPlaybackStart(): Boolean {
        abandonedStart = false
        if (isPlaybackOngoing() || starting || preparingNotification) return true
        starting = true
        return try {
            ContextCompat.startForegroundService(this, Intent(this, ReadAloudService::class.java).setAction(BEGIN))
            true
        } catch (_: IllegalStateException) {
            starting = false
            false
        } catch (_: SecurityException) {
            starting = false
            false
        }
    }

    private fun keepForegroundDuringHandoff() {
        if (!preparingNotification && isPlaybackOngoing()) showPreparingNotification()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            BEGIN -> {
                starting = false
                if (isPlaybackOngoing()) {
                    onUpdateNotification(session, true)
                } else {
                    showPreparingNotification()
                    if (abandonedStart) finishPreparing()
                }
                return START_NOT_STICKY
            }
            CANCEL_PREPARATION -> {
                audio.stop()
                return START_NOT_STICKY
            }
            else -> return super.onStartCommand(intent, flags, startId)
        }
    }

    private fun showPreparingNotification() {
        val cancel = PendingIntent.getService(
            this, 1, Intent(this, ReadAloudService::class.java).setAction(CANCEL_PREPARATION), PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_read_aloud_notification)
            .setContentTitle("Read Aloud")
            .setContentText("Preparing audio")
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(openChud())
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setStyle(MediaStyleNotificationHelper.MediaStyle(session).setShowActionsInCompactView(0))
            .addAction(android.R.drawable.ic_media_pause, "Cancel", cancel)
            .build()
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        preparingNotification = true
    }

    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        if (startInForegroundRequired) preparingNotification = false
        if (!preparingNotification) super.onUpdateNotification(session, startInForegroundRequired)
    }

    private fun finishPreparing() {
        if (destroying || audio.playRequested) return
        if (starting) abandonedStart = true
        if (!preparingNotification) return
        preparingNotification = false
        stopForeground(Service.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!starting && !preparingNotification && !audio.playRequested) super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        destroying = true
        removeSession(session)
        session.release()
        audio.close()
        source.close()
        super.onDestroy()
    }

    private fun openChud(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        private const val CHANNEL = "read-aloud"
        private const val NOTIFICATION_ID = 201
        private const val BIND_IN_APP = "app.chud.android.read-aloud.BIND_IN_APP"
        private const val BEGIN = "app.chud.android.read-aloud.BEGIN"
        private const val CANCEL_PREPARATION = "app.chud.android.read-aloud.CANCEL_PREPARATION"

        private val PLAYBACK_COMMANDS = Player.Commands.Builder().addAll(
            Player.COMMAND_PLAY_PAUSE,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SEEK_BACK,
            Player.COMMAND_SEEK_FORWARD,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            Player.COMMAND_GET_TIMELINE,
            Player.COMMAND_GET_METADATA,
        ).build()

        internal fun bindIntent(context: Context): Intent =
            Intent(context, ReadAloudService::class.java).setAction(BIND_IN_APP)
    }
}
