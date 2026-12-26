package dev.dashcam.poc.recording

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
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

    init {
        createRecordingChannel()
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
     */
    private fun createRecordingChannel() {
        val isBlocked = manager.getNotificationChannel(FIRST_RECORDING_CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE
        manager.deleteNotificationChannel(FIRST_RECORDING_CHANNEL)
        val channel = NotificationChannel(
            RECORDING_CHANNEL,
            Strings.RECORDING_CHANNEL,
            if (isBlocked) NotificationManager.IMPORTANCE_NONE else NotificationManager.IMPORTANCE_DEFAULT,
        )
        channel.setSound(null, null)
        manager.createNotificationChannel(channel)
    }

    /** [answer]: to the button that was just pressed. Android counts the elapsed time itself, so this needs no updates. */
    fun recording(sound: Sound, elapsedMs: Long, answer: String? = null, notes: String? = null): Notification =
        ongoing(Strings.recording(sound), linesOf(answer, notes))
            .setWhen(System.currentTimeMillis() - elapsedMs)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .withButtons(
                title = Strings.RECORDING,
                answer = answer,
                notes = linesOf(notes, Strings.soundProblem(sound)),
                elapsedMs = elapsedMs,
            )
            .build()

    /** Before a recording runs, or while it starts again. */
    fun starting(title: String, answer: String? = null, notes: String? = null): Notification =
        ongoing(title, linesOf(answer, notes))
            .setShowWhen(false)
            .withButtons(title, answer, notes, elapsedMs = null)
            .build()

    private fun linesOf(vararg texts: String?) = texts.filterNotNull().joinToString("\n").ifEmpty { null }

    /**
     * "Save moment" can be tapped without unfolding the notification, because it is meant for the road. "Stop" shows only
     * after unfolding, and in a line of its own.
     */
    private fun Notification.Builder.withButtons(
        title: String,
        answer: String?,
        notes: String?,
        elapsedMs: Long?,
    ): Notification.Builder {
        val stop = Notification.Action.Builder(null, Strings.STOP, serviceIntent(RecordingService.stopIntent(context)))
        return setStyle(Notification.DecoratedCustomViewStyle())
            .setCustomContentView(folded(title, answer, notes, elapsedMs))
            .setCustomBigContentView(unfolded(title, linesOf(answer, notes)))
            .addAction(stop.build())
    }

    private fun folded(title: String, answer: String?, notes: String?, elapsedMs: Long?) = content().apply {
        if (answer != null) {
            show(R.id.answer, answer)
            return@apply
        }
        // Before Android 12 there is a line above that has it.
        val showsTime = elapsedMs != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        show(R.id.title, title, maxLines = if (notes == null && !showsTime) 2 else 1)
        if (notes != null) show(R.id.text, notes, maxLines = 1)
        if (showsTime) {
            setViewVisibility(R.id.time, View.VISIBLE)
            setChronometer(R.id.time, SystemClock.elapsedRealtime() - elapsedMs, null, true)
        }
    }

    private fun unfolded(title: String, text: String?) = content().apply {
        show(R.id.title, title, maxLines = 2)
        if (text != null) show(R.id.text, text, maxLines = MAX_LINES)
        // A tap beside the button opens the app, so it should be hard to miss.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setViewLayoutHeight(R.id.save_moment, UNFOLDED_BUTTON_HEIGHT, TypedValue.COMPLEX_UNIT_DIP)
        }
    }

    private fun content() = RemoteViews(context.packageName, R.layout.notification_recording).apply {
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
        private const val RECORDING_CHANNEL = "recording_in_view"
        private const val FIRST_RECORDING_CHANNEL = "recording"
        private const val MAX_LINES = 6
        private const val UNFOLDED_BUTTON_HEIGHT = 64f
        private const val ALERT_CHANNEL = "alerts"
    }
}
