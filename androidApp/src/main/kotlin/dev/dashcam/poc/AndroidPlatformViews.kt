package dev.dashcam.poc

import android.net.Uri
import androidx.activity.compose.BackHandler as SystemBackHandler
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import dev.dashcam.poc.data.PreviewStream
import dev.dashcam.poc.data.RecordingFiles
import dev.dashcam.poc.presentation.PlatformViews
import kotlinx.coroutines.flow.StateFlow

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
    override fun VideoPlayer(
        clipIds: List<String>,
        startMs: Long,
        onClipChanged: (String) -> Unit,
        onError: () -> Unit,
        modifier: Modifier,
    ) {
        val currentOnClipChanged by rememberUpdatedState(onClipChanged)
        val currentOnError by rememberUpdatedState(onError)
        PlaylistPlayer(clipIds, startMs, files, { currentOnClipChanged(it) }, { currentOnError() }, modifier)
    }

    @Composable
    override fun BackHandler(enabled: Boolean, onBack: () -> Unit) {
        SystemBackHandler(enabled = enabled, onBack = onBack)
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun PlaylistPlayer(
    clipIds: List<String>,
    startMs: Long,
    files: RecordingFiles,
    onClipChanged: (String) -> Unit,
    onError: () -> Unit,
    modifier: Modifier,
) {
    val context = LocalContext.current
    val player = remember(clipIds) {
        // Looked up at every opening, because keeping a clip moves its file.
        val source = ResolvingDataSource.Factory(FileDataSource.Factory()) { request ->
            request.withUri(Uri.fromFile(files.finished(checkNotNull(request.uri.lastPathSegment))))
        }
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(source))
            .setAudioAttributes(AudioAttributes.DEFAULT, /* handleAudioFocus = */ true)
            .build()
            .apply {
                addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) = onError()

                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        mediaItem?.let { onClipChanged(it.mediaId) }
                    }
                })
                setMediaItems(clipIds.map(::mediaItem), /* startIndex = */ 0, startMs)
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
                setShowNextButton(clipIds.size > 1)
                setShowPreviousButton(clipIds.size > 1)
                // Otherwise the phone goes to sleep in the middle of a long video.
                keepScreenOn = true
            }
        },
        update = { view -> view.player = player },
        onRelease = { view -> view.player = null },
        modifier = modifier,
    )
}

private fun mediaItem(clipId: String) = MediaItem.Builder()
    .setMediaId(clipId)
    .setUri(Uri.Builder().scheme("clip").appendPath(clipId).build())
    .build()
