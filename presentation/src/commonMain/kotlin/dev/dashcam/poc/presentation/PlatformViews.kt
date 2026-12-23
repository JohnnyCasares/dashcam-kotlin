package dev.dashcam.poc.presentation

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** Native views, supplied by each platform's app module. */
interface PlatformViews {
    @Composable
    fun CameraPreview(modifier: Modifier)

    @Composable
    fun VideoPlayer(recordingId: String, onError: () -> Unit, modifier: Modifier)

    /** Intercepts the system back gesture while [enabled]. */
    @Composable
    fun BackHandler(enabled: Boolean, onBack: () -> Unit)
}
