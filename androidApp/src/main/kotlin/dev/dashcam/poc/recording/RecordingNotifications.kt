package dev.dashcam.poc.recording

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import dev.dashcam.poc.MainActivity
import dev.dashcam.poc.R
import dev.dashcam.poc.domain.Sound
import dev.dashcam.poc.presentation.Strings

/** Builds and posts this app's notifications. Without the permission Android drops them silently. */
class RecordingNotifications(private val context: Context) : RecordingAlerts.AlertDisplay {

    private val manager = context.getSystemService(NotificationManager::class.java)

    private val recordingChannel = createRecordingChannel()

    init {
        manager.createNotificationChannel(
            NotificationChannel(
                ALERT_CHANNEL,
                Strings.ALERT_CHANNEL,
                NotificationManager.IMPORTANCE_DEFAULT,
            ),
        )
    }

    /**
     * Above the silent notifications, so that "Save moment" is not at the end of a long list, but without a sound.
     * Android does not let an app raise a channel that exists, so this one replaces the first one.
     *
     * If the user has blocked or minimised the first one, it stays. A new one could not be like that: for a foreground
     * service Android raises it again, unless the user has set it there.
     */
    private fun createRecordingChannel(): String {
        val first = manager.getNotificationChannel(FIRST_RECORDING_CHANNEL)
        if (first != null && first.importance <= NotificationManager.IMPORTANCE_MIN) return FIRST_RECORDING_CHANNEL
        if (first != null) {
            try {
                manager.deleteNotificationChannel(FIRST_RECORDING_CHANNEL)
            } catch (e: SecurityException) {
                // A service that still runs shows in it. The next launch tries again.
                Log.w(TAG, "The first channel is still in use", e)
            }
        }
        val channel =
            NotificationChannel(RECORDING_CHANNEL, Strings.RECORDING_CHANNEL, NotificationManager.IMPORTANCE_DEFAULT)
        channel.setSound(null, null)
        manager.createNotificationChannel(channel)
        return RECORDING_CHANNEL
    }

    /** [answer]: to the button that was just pressed. Android counts the elapsed time itself, so this needs no updates. */
    fun recording(sound: Sound, elapsedMs: Long, answer: String? = null, notes: String? = null): Notification {
        val soundProblem = Strings.soundProblem(sound)
        return ongoing(Strings.recording(sound), linesOf(answer, notes))
            .setWhen(System.currentTimeMillis() - elapsedMs)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .withButtons(
                // A line for each is all that fits, and that it records shows in the time too.
                folded = if (notes == null) {
                    folded(Strings.RECORDING, soundProblem, answer, elapsedMs)
                } else {
                    folded(notes, soundProblem ?: Strings.RECORDING, answer, elapsedMs)
                },
                // The notes can be so long that nothing after them shows.
                unfolded = unfolded(Strings.RECORDING, linesOf(answer, soundProblem, notes)),
            )
            .build()
    }

    /** Before a recording runs, or while it starts again. */
    fun starting(title: String, answer: String? = null, notes: String? = null): Notification =
        ongoing(title, linesOf(answer, notes))
            .setShowWhen(false)
            .withButtons(folded(title, notes, answer, elapsedMs = null), unfolded(title, linesOf(answer, notes)))
            .build()

    private fun linesOf(vararg texts: String?) = texts.filterNotNull().joinToString("\n").ifEmpty { null }

    /**
     * "Save moment" can be tapped without unfolding the notification, because it is meant for the road. "Stop" shows only
     * after unfolding, and in a line of its own.
     */
    private fun Notification.Builder.withButtons(folded: RemoteViews, unfolded: RemoteViews): Notification.Builder {
        val stop = Notification.Action.Builder(null, Strings.STOP, serviceIntent(RecordingService.stopIntent(context)))
        return setStyle(Notification.DecoratedCustomViewStyle())
            .setCustomContentView(folded)
            .setCustomBigContentView(unfolded)
            .addAction(stop.build())
    }

    private fun folded(title: String, text: String?, answer: String?, elapsedMs: Long?) =
        content(R.layout.notification_folded).apply {
            if (answer != null) {
                show(R.id.answer, answer)
                return@apply
            }
            // Before Android 12 there is a line above that has it. Beside large text there is no room for it.
            val showsTime = elapsedMs != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                (text == null || fontScale <= LARGE_TEXT)
            show(R.id.title, title, maxLines = if (text == null && !showsTime) 2 else 1)
            if (text != null) show(R.id.text, text, maxLines = 1)
            if (showsTime) {
                setViewVisibility(R.id.time, View.VISIBLE)
                setChronometer(R.id.time, SystemClock.elapsedRealtime() - elapsedMs, null, true)
            }
            if (fontScale > LARGE_TEXT) {
                for (id in listOf(R.id.title, R.id.time, R.id.text)) {
                    setTextViewTextSize(id, TypedValue.COMPLEX_UNIT_DIP, LARGEST_FOLDED_TEXT)
                }
            }
        }

    private fun unfolded(title: String, text: String?) = content(R.layout.notification_unfolded).apply {
        show(R.id.title, title, maxLines = 2)
        // With more lines, "Stop" would be out of view.
        if (text != null) show(R.id.text, text, maxLines = (MAX_LINES / fontScale.coerceAtLeast(1f)).toInt())
    }

    private val fontScale get() = context.resources.configuration.fontScale

    private fun content(layout: Int) = RemoteViews(context.packageName, layout).apply {
        for (id in listOf(R.id.title, R.id.time, R.id.text, R.id.answer)) setViewVisibility(id, View.GONE)
        setTextViewText(R.id.save_moment, Strings.SAVE_MOMENT)
        setOnClickPendingIntent(R.id.save_moment, serviceIntent(RecordingService.saveMomentIntent(context)))
    }

    private fun RemoteViews.show(id: Int, text: String, maxLines: Int = 2) {
        setViewVisibility(id, View.VISIBLE)
        setTextViewText(id, text)
        setInt(id, "setMaxLines", maxLines)
    }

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
        val builder = Notification.Builder(context, recordingChannel)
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
        private const val TAG = "DashCamService"
        const val RECORDING_ID = 1
        private const val ALERT_ID = 2
        private const val RECORDING_CHANNEL = "recording_in_view"
        private const val FIRST_RECORDING_CHANNEL = "recording"
        private const val MAX_LINES = 8
        private const val LARGE_TEXT = 1.3f

        /** In dp. What the usual size becomes with [LARGE_TEXT], and two lines of it fit even if the row does not grow. */
        private const val LARGEST_FOLDED_TEXT = 18f
        private const val ALERT_CHANNEL = "alerts"
    }
}
