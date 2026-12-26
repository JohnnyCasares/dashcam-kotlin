package dev.dashcam.poc

import android.content.Context
import android.net.Uri
import android.view.LayoutInflater
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler as SystemBackHandler
import androidx.activity.compose.LocalActivity
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import dev.dashcam.poc.data.PreviewStream
import dev.dashcam.poc.data.RecordingFiles
import dev.dashcam.poc.presentation.PlatformViews
import kotlinx.coroutines.flow.StateFlow
import java.io.File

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
        val items = remember(clipIds) { clipIds.map(::mediaItem) }
        PlaylistPlayer(items, startMs, clipSource(files), { currentOnClipChanged(it) }, { currentOnError() }, modifier)
    }

    @OptIn(UnstableApi::class)
    @Composable
    override fun FilePlayer(path: String, onError: () -> Unit, modifier: Modifier) {
        val currentOnError by rememberUpdatedState(onError)
        val items = remember(path) { listOf(MediaItem.fromUri(Uri.fromFile(File(path)))) }
        PlaylistPlayer(items, startMs = 0, FileDataSource.Factory(), onItemChanged = {}, { currentOnError() }, modifier) { context ->
            // The frame only tells the layout whose parameters it has; Compose decides the size.
            LayoutInflater.from(context).inflate(R.layout.player_in_page, FrameLayout(context), false) as PlayerView
        }
    }

    @Composable
    override fun DarkWindow() {
        val activity = LocalActivity.current ?: return
        // In a split screen both would affect the app beside this one too.
        val isAlone = key(LocalConfiguration.current) { !activity.isInMultiWindowMode }
        // Not only when this disappears: a page that is not in front is not drawn again, so it would stay dim.
        LifecycleResumeEffect(activity, isAlone) {
            val window = activity.window
            val bars = WindowCompat.getInsetsController(window, window.decorView)
            if (isAlone) {
                window.setBrightness(LOWEST_BRIGHTNESS)
                bars.hide(WindowInsetsCompat.Type.systemBars())
            }
            onPauseOrDispose {
                window.setBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
                bars.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    @Composable
    override fun BackHandler(enabled: Boolean, onBack: () -> Unit) {
        SystemBackHandler(enabled = enabled, onBack = onBack)
    }
}

/** Not 0, which may turn the light off completely; then nobody would see that it still records. */
private const val LOWEST_BRIGHTNESS = 0.01f

private fun Window.setBrightness(brightness: Float) {
    attributes = attributes.apply { screenBrightness = brightness }
}

/** Looks a clip up at every opening, because keeping it moves its file. */
@OptIn(UnstableApi::class)
private fun clipSource(files: RecordingFiles) = ResolvingDataSource.Factory(FileDataSource.Factory()) { request ->
    request.withUri(Uri.fromFile(files.finished(checkNotNull(request.uri.lastPathSegment))))
}

@OptIn(UnstableApi::class)
@Composable
private fun PlaylistPlayer(
    items: List<MediaItem>,
    startMs: Long,
    source: DataSource.Factory,
    onItemChanged: (id: String) -> Unit,
    onError: () -> Unit,
    modifier: Modifier,
    createView: (Context) -> PlayerView = { PlayerView(it) },
) {
    val context = LocalContext.current
    val player = remember(items) {
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(source))
            .setAudioAttributes(AudioAttributes.DEFAULT, /* handleAudioFocus = */ true)
            .build()
            .apply {
                addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) = onError()

                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        mediaItem?.let { onItemChanged(it.mediaId) }
                    }
                })
                setMediaItems(items, /* startIndex = */ 0, startMs)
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
            createView(it).apply {
                setShowNextButton(items.size > 1)
                setShowPreviousButton(items.size > 1)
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
