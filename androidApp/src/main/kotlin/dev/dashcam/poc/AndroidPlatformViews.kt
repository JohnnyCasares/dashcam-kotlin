package dev.dashcam.poc

import android.net.Uri
import androidx.activity.compose.BackHandler as SystemBackHandler
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import dev.dashcam.poc.data.PreviewStream
import dev.dashcam.poc.data.RecordingFiles
import dev.dashcam.poc.presentation.PlatformViews
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.IOException

class AndroidPlatformViews(
    private val previewStream: StateFlow<PreviewStream?>,
    private val displayRotation: StateFlow<Int>,
    private val files: RecordingFiles,
) : PlatformViews {

    @Composable
    override fun CameraPreview(modifier: Modifier) {
        val stream by previewStream.collectAsStateWithLifecycle()
        val rotation by displayRotation.collectAsStateWithLifecycle()
        stream?.let {
            key(it) {
                AndroidView(
                    factory = { context -> CameraPreviewView(context, it) },
                    update = { view -> view.setDisplayRotation(rotation) },
                    modifier = modifier,
                )
            }
        }
    }

    @Composable
    override fun VideoPlayer(recordingId: String, onError: () -> Unit, modifier: Modifier) {
        val currentOnError by rememberUpdatedState(onError)
        val file = remember(recordingId) {
            try {
                files.finished(recordingId)
            } catch (_: IOException) {
                null
            }
        }
        if (file == null) {
            LaunchedEffect(Unit) { currentOnError() }
        } else {
            FilePlayer(file, onError = { currentOnError() }, modifier)
        }
    }

    @Composable
    override fun BackHandler(enabled: Boolean, onBack: () -> Unit) {
        SystemBackHandler(enabled = enabled, onBack = onBack)
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun FilePlayer(file: File, onError: () -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    val player = remember(file) {
        ExoPlayer.Builder(context)
            .setAudioAttributes(AudioAttributes.DEFAULT, /* handleAudioFocus = */ true)
            .build()
            .apply {
                addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) = onError()
                })
                setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
                playWhenReady = true
                prepare()
            }
    }
    DisposableEffect(player) {
        onDispose { player.release() }
    }
    LifecycleStartEffect(player) {
        onStopOrDispose { player.pause() }
    }
    AndroidView(
        factory = {
            PlayerView(it).apply {
                setShowNextButton(false)
                setShowPreviousButton(false)
                // Otherwise the phone goes to sleep in the middle of a long video.
                keepScreenOn = true
            }
        },
        update = { view -> view.player = player },
        onRelease = { view -> view.player = null },
        modifier = modifier,
    )
}
