package dev.dashcam.poc.presentation.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.dashcam.poc.presentation.CenteredMessage
import dev.dashcam.poc.presentation.PlatformViews
import dev.dashcam.poc.presentation.PrimaryButton
import dev.dashcam.poc.presentation.Strings
import dev.dashcam.poc.presentation.TopBar
import dev.dashcam.poc.presentation.formatDate

@Composable
fun PlayerScreen(
    recordingId: String,
    viewModel: GalleryViewModel,
    platformViews: PlatformViews,
    onBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val recording = state.recordings?.find { it.id == recordingId }
    var failed by remember(recordingId) { mutableStateOf(false) }
    platformViews.BackHandler(enabled = true, onBack)

    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        TopBar(title = recording?.let { formatDate(it.createdAtEpochMs) }.orEmpty(), onBack = onBack)
        if (failed) {
            CenteredMessage(title = Strings.PLAYBACK_FAILED, text = null) {
                PrimaryButton(Strings.BACK, onBack)
            }
        } else {
            platformViews.VideoPlayer(
                recordingId = recordingId,
                onError = { failed = true },
                modifier = Modifier.fillMaxWidth().weight(1f),
            )
        }
    }
}
