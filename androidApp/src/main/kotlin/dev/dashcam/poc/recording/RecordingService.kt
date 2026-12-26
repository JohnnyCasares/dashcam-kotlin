package dev.dashcam.poc.recording

import android.annotation.SuppressLint
import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import dev.dashcam.poc.AppContainer
import dev.dashcam.poc.DashCamApplication
import dev.dashcam.poc.domain.CoolLevel
import dev.dashcam.poc.domain.MomentCause
import dev.dashcam.poc.domain.Phase
import dev.dashcam.poc.domain.Sound
import dev.dashcam.poc.presentation.Strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * Keeps the process, the camera, the microphone and, for the trip log, the location available while the app is not visible. It
 * decides nothing about recording: [ServiceBackgroundCapture] starts and stops it.
 */
class RecordingService : Service() {
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private var container: AppContainer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var updates: Job? = null
    private var notification: Notification? = null
    private var withAudio = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        container = (application as DashCamApplication).container
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val container = container
        when {
            // A tap on a notification that outlived its process; there is nothing to act on.
            container == null -> Unit
            intent?.action == ACTION_START -> goForeground(
                container,
                token = intent.getIntExtra(EXTRA_TOKEN, 0),
                withAudio = intent.getBooleanExtra(EXTRA_WITH_AUDIO, false),
            )
            intent?.action == ACTION_STOP -> container.dependencies.session.stop()
            intent?.action == ACTION_SAVE_MOMENT -> container.momentKeeper.save(MomentCause.Button)
            intent?.action == ACTION_REPOST -> notification?.let(container.notifications::updateRecording)
        }
        // Only if no newer start is on its way: that one belongs to the next recording.
        if (wakeLock == null) stopSelf(startId)
        // The system could restart the service, but not give it the camera back.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.release()
        super.onDestroy()
    }

    private fun goForeground(container: AppContainer, token: Int, withAudio: Boolean) {
        if (!container.backgroundCapture.isAwaited(token)) return
        val sound = when {
            withAudio -> Sound.On
            container.dependencies.settings.settings.value.recordSound -> Sound.Unavailable
            else -> Sound.Off
        }
        val isCameraReady = container.dependencies.session.state.value.zoom != null
        val initial = if (isCameraReady) {
            container.notifications.recording(sound, elapsedMs = 0)
        } else {
            container.notifications.starting(Strings.STARTING_WITH_CAMERA)
        }
        notification = initial
        this.withAudio = withAudio
        val isForeground = try {
            enterForeground(initial, withAudio, container.dependencies.tripLogger.needsLocation.value)
            isInForeground()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Cannot run in the foreground", e)
            false
        }
        if (isForeground) {
            holdWakeLock()
            if (updates == null) {
                updates = scope.launch {
                    launch { updateNotification(container) }
                    updateLocationAccess(container)
                }
            }
        }
        container.backgroundCapture.onServiceStarted(token, isForeground)
    }

    /** A recording goes on without the location if Android refuses it. */
    private fun enterForeground(notification: Notification, withAudio: Boolean, withLocation: Boolean) {
        // Android 9 knows no types, and Android 10 only takes them from the manifest.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            startForeground(RecordingNotifications.RECORDING_ID, notification)
            return
        }
        val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or
            if (withAudio) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        if (withLocation) {
            try {
                val withThat = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                startForeground(RecordingNotifications.RECORDING_ID, notification, withThat)
                return
            } catch (e: RuntimeException) {
                Log.w(TAG, "Cannot use the location in the background", e)
            }
        }
        startForeground(RecordingNotifications.RECORDING_ID, notification, types)
    }

    /** The user can turn the trip log on and off while recording. */
    private suspend fun updateLocationAccess(container: AppContainer) {
        container.dependencies.tripLogger.needsLocation.drop(1).collect { withLocation ->
            try {
                notification?.let { enterForeground(it, withAudio, withLocation) }
            } catch (e: RuntimeException) {
                // The service keeps the types it has, which are all that the recording needs.
                Log.w(TAG, "Cannot change the use of the location", e)
            }
        }
    }

    /**
     * When the user restricts the app, Android ignores startForeground without any error. Before
     * Android 11 there is no type to ask for, so success has to be assumed.
     */
    private fun isInForeground(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.R || foregroundServiceType != 0

    /** No timeout: a recording has no maximum length, and onDestroy always releases the lock. */
    @SuppressLint("WakelockTimeout")
    private fun holdWakeLock() {
        if (wakeLock != null) return
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
            .apply { acquire() }
    }

    private suspend fun updateNotification(container: AppContainer) {
        combine(
            container.dependencies.session.state,
            container.heatWatch.state,
            container.momentKeeper.state,
        ) { session, heat, moment ->
            val level = heat?.level ?: CoolLevel.Normal
            Triple(session, moment?.let(Strings::moment), Strings.recordingNotes(session.notice, level, session.coolRate))
        }
            .distinctUntilChangedBy { (session, answer, notes) ->
                val phase = session.phase
                listOf(phase::class, (phase as? Phase.Recording)?.sound, session.isStartingAgain, answer, notes)
            }
            .collect { (session, answer, notes) ->
                val phase = session.phase
                val updated = when (phase) {
                    is Phase.Recording -> container.notifications.recording(
                        sound = phase.sound,
                        elapsedMs = phase.elapsedMs,
                        answer = answer,
                        notes = notes,
                    )
                    is Phase.Stopping -> container.notifications.saving()
                    else -> when {
                        session.isStartingAgain -> container.notifications.starting(Strings.STARTING_AGAIN, answer, notes)
                        session.isWaitingForCamera ->
                            container.notifications.starting(Strings.STARTING_WITH_CAMERA, answer, notes)
                        else -> return@collect
                    }
                }
                notification = updated
                container.notifications.updateRecording(updated)
            }
    }

    companion object {
        private const val TAG = "DashCamService"
        private const val WAKE_LOCK_TAG = "DashCam:recording"
        private const val ACTION_START = "dev.dashcam.poc.START"
        private const val ACTION_STOP = "dev.dashcam.poc.STOP"
        private const val ACTION_SAVE_MOMENT = "dev.dashcam.poc.SAVE_MOMENT"
        private const val ACTION_REPOST = "dev.dashcam.poc.REPOST"
        private const val EXTRA_TOKEN = "token"
        private const val EXTRA_WITH_AUDIO = "with_audio"

        fun startIntent(context: Context, token: Int, withAudio: Boolean): Intent = intent(context)
            .setAction(ACTION_START)
            .putExtra(EXTRA_TOKEN, token)
            .putExtra(EXTRA_WITH_AUDIO, withAudio)

        fun stopIntent(context: Context): Intent = intent(context).setAction(ACTION_STOP)

        fun saveMomentIntent(context: Context): Intent = intent(context).setAction(ACTION_SAVE_MOMENT)

        fun repostIntent(context: Context): Intent = intent(context).setAction(ACTION_REPOST)

        fun intent(context: Context) = Intent(context, RecordingService::class.java)
    }
}
