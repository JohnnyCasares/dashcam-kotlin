package dev.dashcam.poc.recording

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import dev.dashcam.poc.MainActivity
import dev.dashcam.poc.R
import dev.dashcam.poc.domain.Sound
import dev.dashcam.poc.presentation.Strings

/** Builds and posts this app's notifications. Without the permission Android drops them silently. */
class RecordingNotifications(private val context: Context) : RecordingAlerts.AlertDisplay {

    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        manager.createNotificationChannel(
            NotificationChannel(
                RECORDING_CHANNEL,
                Strings.RECORDING_CHANNEL,
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        manager.createNotificationChannel(
            NotificationChannel(
                ALERT_CHANNEL,
                Strings.ALERT_CHANNEL,
                NotificationManager.IMPORTANCE_DEFAULT,
            ),
        )
    }

    /** Android counts the elapsed time from [startedAtEpochMs] itself, so this needs no updates. */
    fun recording(sound: Sound, startedAtEpochMs: Long, text: String? = null): Notification =
        ongoing(Strings.recording(sound), text)
            .setWhen(startedAtEpochMs)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .withActions()
            .build()

    /** Before a recording runs, or while it starts again. */
    fun starting(title: String, text: String? = null): Notification =
        ongoing(title, text).setShowWhen(false).withActions().build()

    private fun Notification.Builder.withActions() =
        addAction(action(Strings.STOP, RecordingService.stopIntent(context)))
            .addAction(action(Strings.SAVE_MOMENT, RecordingService.saveMomentIntent(context)))

    private fun action(title: String, intent: Intent) =
        Notification.Action.Builder(null, title, serviceIntent(intent)).build()

    fun saving(): Notification = ongoing(Strings.SAVING).setShowWhen(false).build()

    fun updateRecording(notification: Notification) = manager.notify(RECORDING_ID, notification)

    override fun showAlert(text: String) = manager.notify(
        ALERT_ID,
        Notification.Builder(context, ALERT_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .build(),
    )

    override fun cancelAlert() = manager.cancel(ALERT_ID)

    private fun ongoing(title: String, text: String? = null): Notification.Builder {
        val builder = Notification.Builder(context, RECORDING_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp())
            // Since Android 14 even ongoing notifications can be swiped away.
            .setDeleteIntent(serviceIntent(RecordingService.repostIntent(context)))
        // A long text needs the style, or it is cut off.
        if (text != null) builder.setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return builder
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        Intent(context, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE,
    )

    private fun serviceIntent(intent: Intent): PendingIntent =
        PendingIntent.getService(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)

    companion object {
        const val RECORDING_ID = 1
        private const val ALERT_ID = 2
        private const val RECORDING_CHANNEL = "recording"
        private const val ALERT_CHANNEL = "alerts"
    }
}
