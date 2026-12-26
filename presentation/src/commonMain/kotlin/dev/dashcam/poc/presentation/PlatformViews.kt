package dev.dashcam.poc.presentation

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** Native views, supplied by each platform's app module. */
interface PlatformViews {
    @Composable
    fun CameraPreview(modifier: Modifier)

    /** Plays [clipIds] one after another, from [startMs] of the first; [onClipChanged] also reports the first. */
    @Composable
    fun VideoPlayer(
        clipIds: List<String>,
        startMs: Long,
        onClipChanged: (String) -> Unit,
        onError: () -> Unit,
        modifier: Modifier,
    )

    /** Plays one video that is not in the gallery. */
    @Composable
    fun FilePlayer(path: String, onError: () -> Unit, modifier: Modifier)

    /** While this is shown: lowest brightness for this app only, and no system bars. */
    @Composable
    fun DarkWindow()

    /** Intercepts the system back gesture while [enabled]. */
    @Composable
    fun BackHandler(enabled: Boolean, onBack: () -> Unit)
}
