package dev.dashcam.poc.presentation.gallery

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.dashcam.poc.domain.PlaybackStart
import dev.dashcam.poc.domain.Recording
import dev.dashcam.poc.presentation.AppExtension
import dev.dashcam.poc.presentation.PlatformViews
import dev.dashcam.poc.presentation.Strings
import dev.dashcam.poc.presentation.TopBar
import dev.dashcam.poc.presentation.formatDate
import dev.dashcam.poc.presentation.formatTime
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay

private val RUNNING_LOG_INTERVAL = 10.seconds

/** The clips of one trip. Closes itself once none is left. */
@Composable
fun TripScreen(
    tripId: Long,
    viewModel: GalleryViewModel,
    tripLogViewModel: TripLogViewModel,
    phoneLogViewModel: PhoneLogViewModel,
    impactTestViewModel: ImpactTestViewModel,
    platformViews: PlatformViews,
    extension: AppExtension?,
    onOpenExtension: () -> Unit,
    recordingBar: @Composable () -> Unit,
    onOpenClip: (Recording) -> Unit,
    onPlay: (PlaybackStart) -> Unit,
    onBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val trip = state.trips?.find { it.id == tripId }
    val isGone = state.trips != null && trip == null
    LaunchedEffect(isGone) { if (isGone) onBack() }
    // Restored without the gallery, which would have loaded the videos.
    LaunchedEffect(viewModel) { if (state.trips == null) viewModel.refresh() }
    platformViews.BackHandler(enabled = true, onBack)

    val isRunning = tripId == state.runningTripId
    val hasTripLog = tripId in state.loggedTrips
    val tripLog by tripLogViewModel.uiState.collectAsStateWithLifecycle()
    KeepLoaded(tripLogViewModel, tripId, hasTripLog, isRunning)
    val hasPhoneLog = tripId in state.phoneLoggedTrips
    val phoneLog by phoneLogViewModel.uiState.collectAsStateWithLifecycle()
    KeepLoaded(phoneLogViewModel, tripId, hasPhoneLog, isRunning)
    val hasImpactTest = tripId in state.impactTestedTrips
    val impactTest by impactTestViewModel.uiState.collectAsStateWithLifecycle()
    KeepLoaded(impactTestViewModel, tripId, hasImpactTest, isRunning)

    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
        Column {
            TopBar(title = trip?.let { formatDate(it.startedAtEpochMs) }.orEmpty(), onBack = onBack) {
                if (trip != null) {
                    TextButton(
                        onClick = { viewModel.askToDelete(trip) },
                        enabled = trip.clips.any { !it.isKept },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(Strings.DELETE_TRIP) }
                }
            }
            recordingBar()
            if (state.trips == null) {
                NotLoaded(state.storageUnavailable, viewModel)
            } else {
                CardGrid {
                    if (trip != null && extension != null) {
                        item(span = { GridItemSpan(maxLineSpan) }) { extension.TripLine(trip, onOpenExtension) }
                    }
                    val moments = state.moments[tripId].orEmpty()
                    if (trip != null && moments.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            MomentsCard(moments, trip.clips, isRunning, state.hasUnsavedVideos, onPlay)
                        }
                    }
                    // There from the start: a card that comes later pushes itself out of view, above the clips.
                    if (trip != null && hasTripLog) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            TripLogCard(tripLog.of(tripId), isRunning, tripLogViewModel)
                        }
                    }
                    if (trip != null && hasPhoneLog) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            PhoneLogCard(phoneLog.of(tripId), isRunning, phoneLogViewModel)
                        }
                    }
                    if (trip != null && hasImpactTest) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            ImpactTestCard(impactTest.of(tripId), isRunning, impactTestViewModel)
                        }
                    }
                    items(trip?.clips.orEmpty(), key = { it.id }) { clip ->
                        ClipCard(
                            clip,
                            viewModel,
                            footer = { extension?.ClipLine(clip, onOpenExtension) },
                            onOpen = { onOpenClip(clip) },
                        )
                    }
                    if (trip != null && isRunning) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Box(Modifier.padding(horizontal = 4.dp)) { RecordingNow() }
                        }
                    }
                }
            }
        }
        GalleryMessages(state, viewModel, extension)
    }
    if (hasTripLog) TripLogQuestion(tripLog.of(tripId), tripLogViewModel)
    if (hasPhoneLog) PhoneLogQuestion(phoneLog.of(tripId), phoneLogViewModel)
    if (hasImpactTest) ImpactTestQuestion(impactTest.of(tripId), impactTestViewModel)
}

@Composable
private fun KeepLoaded(viewModel: LogViewModel<*>, tripId: Long, hasLog: Boolean, isRunning: Boolean) {
    LaunchedEffect(viewModel, tripId, hasLog, isRunning) {
        if (!hasLog) return@LaunchedEffect
        viewModel.load(tripId)
        while (isRunning) {
            delay(RUNNING_LOG_INTERVAL)
            viewModel.load(tripId)
        }
    }
}

@Composable
private fun ClipCard(
    clip: Recording,
    viewModel: GalleryViewModel,
    footer: @Composable () -> Unit,
    onOpen: () -> Unit,
) {
    val time = formatTime(clip.createdAtEpochMs)
    VideoCard(
        picture = clip,
        title = time,
        durationMs = clip.durationMs,
        sizeBytes = clip.sizeBytes,
        loadThumbnail = viewModel::thumbnail,
        onOpen = onOpen,
        pictureWidth = 104.dp,
        footer = footer,
    ) {
        KeepButton(clip.isKept, onChange = { viewModel.setKept(clip, it) }, description = time)
        BinButton(Strings.deleteVideo(time)) { viewModel.askToDelete(clip) }
    }
}
