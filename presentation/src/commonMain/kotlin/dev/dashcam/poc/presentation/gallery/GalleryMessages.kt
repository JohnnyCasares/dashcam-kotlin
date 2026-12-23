package dev.dashcam.poc.presentation.gallery

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.dashcam.poc.presentation.DashCamColors
import dev.dashcam.poc.presentation.MessageBar
import dev.dashcam.poc.presentation.Strings
import dev.dashcam.poc.presentation.formatDate
import dev.dashcam.poc.presentation.formatDuration

/** What the gallery and the trip screen report and ask in the same way. */
@Composable
internal fun BoxScope.GalleryMessages(state: GalleryUiState, viewModel: GalleryViewModel) {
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
    state.deleteRequest?.let { DeleteDialog(it, viewModel::confirmDelete, viewModel::cancelDelete) }
}

@Composable
private fun DeleteDialog(request: DeleteRequest, onConfirm: () -> Unit, onCancel: () -> Unit) {
    when (request) {
        is DeleteRequest.Clip -> {
            val clip = request.clip
            val details = Strings.deleteDetails(
                date = formatDate(clip.createdAtEpochMs),
                duration = clip.durationMs?.let(::formatDuration),
            )
            ConfirmDialog(
                title = if (clip.isKept) Strings.DELETE_KEPT_TITLE else Strings.DELETE_TITLE,
                text = details,
                confirm = Strings.DELETE,
                onConfirm = onConfirm,
                onCancel = onCancel,
            )
        }
        is DeleteRequest.WholeTrip -> ConfirmDialog(
            title = Strings.DELETE_TRIP_TITLE,
            text = Strings.deleteTripDetails(request.clips.size, request.keptCount),
            confirm = Strings.DELETE,
            onConfirm = onConfirm,
            onCancel = onCancel,
        )
    }
}

/** For decisions that cannot be undone. */
@Composable
internal fun ConfirmDialog(
    title: String,
    text: String,
    confirm: String,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(
                    containerColor = DashCamColors.Record,
                    contentColor = DashCamColors.Text,
                ),
            ) { Text(confirm) }
        },
        dismissButton = { TextButton(onCancel) { Text(Strings.CANCEL) } },
    )
}
