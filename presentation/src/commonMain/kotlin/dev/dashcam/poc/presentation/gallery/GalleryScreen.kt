package dev.dashcam.poc.presentation.gallery

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.dashcam.poc.domain.Recording
import dev.dashcam.poc.domain.Trip
import dev.dashcam.poc.presentation.AppExtension
import dev.dashcam.poc.presentation.CenteredMessage
import dev.dashcam.poc.presentation.DashCamColors
import dev.dashcam.poc.presentation.PrimaryButton
import dev.dashcam.poc.presentation.Strings
import dev.dashcam.poc.presentation.TopBar
import dev.dashcam.poc.presentation.formatDate

@Composable
fun GalleryScreen(
    viewModel: GalleryViewModel,
    extension: AppExtension?,
    onOpenExtension: () -> Unit,
    recordingBar: @Composable () -> Unit,
    question: @Composable () -> Unit,
    onOpenTrip: (Trip) -> Unit,
    onOpenClip: (Recording) -> Unit,
    onBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) {
        viewModel.refresh()
        extension?.onGalleryOpened()
    }

    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
        Column {
            TopBar(title = Strings.VIDEOS, onBack = onBack) {
                val count = state.trips?.size
                if (count != null) {
                    Text(
                        "$count",
                        color = DashCamColors.SecondaryText,
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(end = 16.dp),
                    )
                }
            }
            recordingBar()
            Box(Modifier.padding(horizontal = 12.dp)) { question() }
            val trips = state.trips
            when {
                state.storageUnavailable || trips == null -> NotLoaded(state.storageUnavailable, viewModel)
                trips.isEmpty() ->
                    CenteredMessage(Strings.EMPTY_TITLE, Strings.EMPTY_TEXT) {
                        PrimaryButton(Strings.RECORD, onBack)
                    }
                else -> CardGrid {
                    items(trips, key = { it.id }) { trip ->
                        val isRunning = trip.id == state.runningTripId
                        // The trip screen also shows what a single clip does not: that it goes on, and the log.
                        val hasMore = isRunning || trip.id in state.loggedTrips
                        TripCard(trip, isRunning, hasMore, viewModel, extension, onOpenExtension) {
                            val single = trip.clips.singleOrNull()
                            if (single == null || hasMore) onOpenTrip(trip) else onOpenClip(single)
                        }
                    }
                }
            }
        }
        GalleryMessages(state, viewModel, extension)
    }
}

@Composable
internal fun CardGrid(content: LazyGridScope.() -> Unit) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(300.dp),
        contentPadding = PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
        content = content,
    )
}

@Composable
private fun TripCard(
    trip: Trip,
    isRunning: Boolean,
    hasMore: Boolean,
    viewModel: GalleryViewModel,
    extension: AppExtension?,
    onOpenExtension: () -> Unit,
    onOpen: () -> Unit,
) {
    val date = formatDate(trip.startedAtEpochMs)
    val single = trip.clips.singleOrNull()
    VideoCard(
        picture = trip.cover,
        title = date,
        durationMs = trip.durationMs,
        sizeBytes = trip.sizeBytes,
        loadThumbnail = viewModel::thumbnail,
        onOpen = onOpen,
        isOpenable = trip.durationMs != null || single == null || hasMore,
        details = {
            if (single == null) {
                Text(
                    Strings.clipCount(trip.clips.size),
                    color = DashCamColors.SecondaryText,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (isRunning) RecordingNow()
        },
        footer = { if (single != null) extension?.ClipLine(single, onOpenExtension) else extension?.TripSummary(trip) },
    ) {
        if (trip.clips.any { it.isKept }) {
            Box(Modifier.semantics { contentDescription = Strings.KEPT }) {
                LockIcon(isClosed = true, DashCamColors.Accent)
            }
        }
        when {
            single != null -> BinButton(Strings.deleteVideo(date)) { viewModel.askToDelete(single) }
            trip.clips.any { !it.isKept } -> BinButton(Strings.deleteTrip(date)) { viewModel.askToDelete(trip) }
        }
    }
}

@Composable
internal fun RecordingNow() {
    Text(Strings.RECORDING_NOW, color = DashCamColors.Record, style = MaterialTheme.typography.bodyMedium)
}
