package dev.dashcam.poc

import android.content.pm.ActivityInfo
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.dashcam.poc.domain.RecordingLimits
import dev.dashcam.poc.presentation.DashCamApp

class MainActivity : ComponentActivity() {
    private lateinit var container: AppContainer

    override fun onCreate(savedInstanceState: Bundle?) {
        val barStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
        super.onCreate(savedInstanceState)

        if (BuildConfig.DEBUG && intent.getBooleanExtra(EXTRA_SYSTEM_ROTATION, false)) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        container = (application as DashCamApplication).container(recordingLimits())
        container.permissions.attach(this)
        setContent { DashCamApp(container.dependencies, container.platformViews) }
    }

    override fun onStart() {
        super.onStart()
        container.alerts.setAppVisible(true)
    }

    override fun onStop() {
        container.alerts.setAppVisible(false)
        super.onStop()
    }

    override fun onDestroy() {
        container.permissions.detach(this)
        super.onDestroy()
    }

    /** Debug builds accept other limits as launch extras, to test low storage on a real phone. */
    private fun recordingLimits(): RecordingLimits {
        val limits = RecordingLimits()
        if (!BuildConfig.DEBUG) return limits
        return RecordingLimits(
            minFreeToStart = intent.getLongExtra(EXTRA_MIN_FREE_START, limits.minFreeToStart),
            minFreeToContinue = intent.getLongExtra(EXTRA_MIN_FREE_CONTINUE, limits.minFreeToContinue),
        )
    }

    private companion object {
        const val EXTRA_MIN_FREE_START = "min_free_start"
        const val EXTRA_MIN_FREE_CONTINUE = "min_free_continue"

        /** Lets adb rotate the screen; fullSensor follows only the physical sensor. */
        const val EXTRA_SYSTEM_ROTATION = "system_rotation"
    }
}
