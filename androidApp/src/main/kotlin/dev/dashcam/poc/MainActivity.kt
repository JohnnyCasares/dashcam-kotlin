package dev.dashcam.poc

import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.dashcam.poc.data.RecorderOverrides
import dev.dashcam.poc.domain.RecordingLimits
import dev.dashcam.poc.presentation.DashCamApp
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class MainActivity : ComponentActivity() {
    private lateinit var container: AppContainer

    override fun onCreate(savedInstanceState: Bundle?) {
        val barStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
        super.onCreate(savedInstanceState)

        if (BuildConfig.DEBUG && intent.getBooleanExtra(EXTRA_SYSTEM_ROTATION, false)) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        container = (application as DashCamApplication).container(recordingLimits(), recorderOverrides(), cleanupClock())
        container.permissions.attach(this)
        // A later one is a repetition: Android restores the pages itself.
        if (savedInstanceState == null) followLink(intent)
        setContent { DashCamApp(container.dependencies, container.platformViews) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        followLink(intent)
    }

    override fun onStart() {
        super.onStart()
        container.setAppVisible(true)
    }

    override fun onResume() {
        super.onResume()
        container.setInFront(true)
    }

    override fun onPause() {
        container.setInFront(false)
        super.onPause()
    }

    override fun onStop() {
        container.setAppVisible(false)
        super.onStop()
    }

    override fun onDestroy() {
        container.permissions.detach(this)
        super.onDestroy()
    }

    private fun followLink(intent: Intent) {
        val extension = container.extension ?: return
        readForeign { intent.getStringExtra(EXTRA_LINK) }?.let(extension::onLink)
    }

    /** Debug builds accept other limits as launch extras, to test low storage on a real phone. */
    private fun recordingLimits(): RecordingLimits {
        val limits = RecordingLimits()
        if (!BuildConfig.DEBUG) return limits
        return RecordingLimits(
            minFreeToStart = intent.getLongExtra(EXTRA_MIN_FREE_START, limits.minFreeToStart),
            minFreeToContinue = intent.getLongExtra(EXTRA_MIN_FREE_CONTINUE, limits.minFreeToContinue),
            cleanBelow = intent.getLongExtra(EXTRA_CLEAN_BELOW, limits.cleanBelow),
            cleanUntil = intent.getLongExtra(EXTRA_CLEAN_UNTIL, limits.cleanUntil),
        )
    }

    private fun recorderOverrides(): RecorderOverrides {
        if (!BuildConfig.DEBUG) return RecorderOverrides()
        return RecorderOverrides(
            clipLength = intent.getIntExtra(EXTRA_CLIP_SECONDS, 0).takeIf { it > 0 }?.seconds,
            failingSwitch = intent.getIntExtra(EXTRA_FAIL_SWITCH, 0).takeIf { it > 0 },
            hidesLowRatePictures = intent.getBooleanExtra(EXTRA_NO_LOW_RATE_PICTURES, false),
            hidesLowRatePreview = intent.getBooleanExtra(EXTRA_NO_LOW_RATE_PREVIEW, false),
            failingRearOpenings = intent.getIntExtra(EXTRA_FAIL_REAR, 0),
            failsWithBothAgain = intent.getBooleanExtra(EXTRA_FAIL_BOTH_AGAIN, false),
        )
    }

    /** Only clean-up sees the shifted time; new videos are still named after the real one. */
    private fun cleanupClock(): Clock {
        val offset = if (BuildConfig.DEBUG) intent.getLongExtra(EXTRA_CLOCK_OFFSET, 0).milliseconds else Duration.ZERO
        if (offset == Duration.ZERO) return Clock.System
        return object : Clock {
            override fun now() = Clock.System.now() + offset
        }
    }

    private companion object {
        /** For [dev.dashcam.poc.presentation.AppExtension.onLink]. */
        const val EXTRA_LINK = "link"
        const val EXTRA_MIN_FREE_START = "min_free_start"
        const val EXTRA_MIN_FREE_CONTINUE = "min_free_continue"
        const val EXTRA_CLIP_SECONDS = "clip_seconds"
        const val EXTRA_CLEAN_BELOW = "clean_below"
        const val EXTRA_CLEAN_UNTIL = "clean_until"
        const val EXTRA_CLOCK_OFFSET = "clock_offset_ms"
        const val EXTRA_FAIL_SWITCH = "fail_switch"
        const val EXTRA_NO_LOW_RATE_PICTURES = "no_low_rate_pictures"
        const val EXTRA_NO_LOW_RATE_PREVIEW = "no_low_rate_preview"
        const val EXTRA_FAIL_REAR = "fail_rear"
        const val EXTRA_FAIL_BOTH_AGAIN = "fail_both_again"

        /** Lets adb rotate the screen; fullSensor follows only the physical sensor. */
        const val EXTRA_SYSTEM_ROTATION = "system_rotation"
    }
}
