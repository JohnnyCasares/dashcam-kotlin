package dev.dashcam.poc.presentation.gallery

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.dashcam.poc.presentation.AppExtension
import dev.dashcam.poc.presentation.CenteredMessage
import dev.dashcam.poc.presentation.ConfirmDialog
import dev.dashcam.poc.presentation.DashCamColors
import dev.dashcam.poc.presentation.MessageBar
import dev.dashcam.poc.presentation.PrimaryButton
import dev.dashcam.poc.presentation.Strings
import dev.dashcam.poc.presentation.formatDate
import dev.dashcam.poc.presentation.formatDuration

/** In place of the videos, on every screen that shows some. */
@Composable
internal fun NotLoaded(isStorageUnavailable: Boolean, viewModel: GalleryViewModel) {
    if (isStorageUnavailable) {
        CenteredMessage(title = null, text = Strings.STORAGE_UNAVAILABLE) {
            PrimaryButton(Strings.TRY_AGAIN, viewModel::refresh)
        }
    } else {
        CenteredMessage(title = null, text = Strings.LOADING)
    }
}

/** What the gallery and the trip screen report and ask in the same way. */
@Composable
internal fun BoxScope.GalleryMessages(state: GalleryUiState, viewModel: GalleryViewModel, extension: AppExtension?) {
    val (text, onClick) = when {
        state.failedDeletions > 0 ->
            Strings.deletionsFailed(state.failedDeletions) to viewModel::dismissDeleteError
        state.keepFailed -> Strings.KEEP_FAILED to viewModel::dismissKeepError
        state.lastVideoMissing -> Strings.VIDEO_MISSING to viewModel::refresh
        else -> null to {}
    }
    if (text != null) {
        MessageBar(
            text,
            onClick = onClick,
            background = DashCamColors.Warning,
            color = DashCamColors.Background,
            modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp),
        )
    }
    state.releaseRequest?.let {
        ConfirmDialog(
            title = Strings.RELEASE_TITLE,
            text = Strings.releaseDetails(it.period),
            confirm = Strings.RELEASE,
            onConfirm = viewModel::confirmRelease,
            onCancel = viewModel::cancelRelease,
        )
    }
    state.deleteRequest?.let { request ->
        val clips = when (request) {
            is DeleteRequest.Clip -> listOf(request.clip)
            is DeleteRequest.WholeTrip -> request.clips
        }
        val notes = listOfNotNull(
            clips.first().tripId.takeIf { state.deletesLogs(request) }?.let {
                Strings.logsGoToo(
                    tripLog = it in state.loggedTrips,
                    phoneLog = it in state.phoneLoggedTrips,
                    impactLog = it in state.impactTestedTrips,
                )
            },
            extension?.deletionNote(clips),
        )
        DeleteDialog(request, notes, viewModel::confirmDelete, viewModel::cancelDelete)
    }
}

private fun withNotes(text: String, notes: List<String>) = (listOf(text) + notes).joinToString("\n\n")

@Composable
private fun DeleteDialog(request: DeleteRequest, notes: List<String>, onConfirm: () -> Unit, onCancel: () -> Unit) {
    when (request) {
        is DeleteRequest.Clip -> {
            val clip = request.clip
            val details = Strings.deleteDetails(
                date = formatDate(clip.createdAtEpochMs),
                duration = clip.durationMs?.let(::formatDuration),
            )
            ConfirmDialog(
                title = if (clip.isKept) Strings.DELETE_KEPT_TITLE else Strings.DELETE_TITLE,
                text = withNotes(details, notes),
                confirm = Strings.DELETE,
                onConfirm = onConfirm,
                onCancel = onCancel,
            )
        }
        is DeleteRequest.WholeTrip -> ConfirmDialog(
            title = Strings.DELETE_TRIP_TITLE,
            text = withNotes(Strings.deleteTripDetails(request.clips.size, request.keptCount), notes),
            confirm = Strings.DELETE,
            onConfirm = onConfirm,
            onCancel = onCancel,
        )
    }
}
