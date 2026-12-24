package dev.dashcam.poc.presentation.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.dashcam.poc.presentation.AppExtension
import dev.dashcam.poc.presentation.CenteredMessage
import dev.dashcam.poc.presentation.PlatformViews
import dev.dashcam.poc.presentation.PrimaryButton
import dev.dashcam.poc.presentation.Strings
import dev.dashcam.poc.presentation.TopBar
import dev.dashcam.poc.presentation.formatDate

/** Plays a clip from [startMs], and then the rest of its trip. */
@Composable
fun PlayerScreen(
    clipId: String,
    startMs: Long,
    viewModel: GalleryViewModel,
    platformViews: PlatformViews,
    extension: AppExtension?,
    onOpenExtension: () -> Unit,
    onBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val isLoaded = state.trips != null
    // Fixed from the start: a trip that grows or loses clips must not interrupt playback.
    val playlist = rememberSaveable(clipId, isLoaded) {
        mutableStateOf(if (isLoaded) state.playlistFrom(clipId) else null)
    }.value
    var currentId by rememberSaveable(clipId) { mutableStateOf(clipId) }
    var failed by remember(clipId) { mutableStateOf(false) }
    DisposableEffect(playlist) {
        viewModel.setPlaylist(playlist.orEmpty())
        onDispose { viewModel.setPlaylist(emptyList()) }
    }
    // Restored without the gallery, which would have loaded the videos.
    LaunchedEffect(viewModel) { if (!isLoaded) viewModel.refresh() }
    platformViews.BackHandler(enabled = true, onBack)

    Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        Column(Modifier.fillMaxSize()) {
            val current = state.clip(currentId)
            TopBar(title = current?.let { formatDate(it.createdAtEpochMs) }.orEmpty(), onBack = onBack) {
                if (current != null) KeepButton(current.isKept, onChange = { viewModel.setKept(current, it) })
            }
            if (current != null) extension?.ClipLine(current, onOpenExtension)
            when {
                // Also with a restored playlist: without storage it could only fail.
                !isLoaded || playlist == null -> NotLoaded(state.storageUnavailable, viewModel)
                failed || playlist.isEmpty() ->
                    CenteredMessage(title = Strings.PLAYBACK_FAILED, text = null) {
                        PrimaryButton(Strings.BACK, onBack)
                    }
                else -> platformViews.VideoPlayer(
                    clipIds = playlist,
                    startMs = startMs,
                    onClipChanged = { currentId = it },
                    onError = { failed = true },
                    modifier = Modifier.fillMaxWidth().weight(1f),
                )
            }
        }
        GalleryMessages(state, viewModel, extension)
    }
}
