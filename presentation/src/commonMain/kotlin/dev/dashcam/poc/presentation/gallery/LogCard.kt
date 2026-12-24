package dev.dashcam.poc.presentation.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.dashcam.poc.presentation.ConfirmDialog
import dev.dashcam.poc.presentation.DashCamColors
import dev.dashcam.poc.presentation.PanelShape
import dev.dashcam.poc.presentation.Strings
import dev.dashcam.poc.presentation.settings.Detail
import dev.dashcam.poc.presentation.settings.Warning

internal class LogTexts(
    val title: String,
    val share: String,
    val shareTitle: String,
    val shareDetails: String,
    val delete: String,
    val deleteTitle: String,
)

/** What a log says, and what the user can do with it. */
@Composable
internal fun <V : Any> LogCard(
    texts: LogTexts,
    state: LogUiState<V>,
    isRunning: Boolean,
    viewModel: LogViewModel<V>,
    content: @Composable (V) -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().clip(PanelShape).background(DashCamColors.Surface).padding(16.dp),
    ) {
        Text(texts.title, color = DashCamColors.Text, style = MaterialTheme.typography.titleMedium)
        state.view?.let { content(it) }
        state.failure?.let { Warning(Strings.logFailure(it)) }
        if (isRunning) {
            Detail(Strings.LOG_IS_RUNNING)
        } else if (!state.isLoading) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.view != null) LogButton(texts.share) { viewModel.ask(LogRequest.Share) }
                LogButton(texts.delete) { viewModel.ask(LogRequest.Delete) }
            }
        }
    }
}

/** What the user is asked. Not in the list with the card, where it would close when the card is scrolled away. */
@Composable
internal fun <V : Any> LogQuestion(texts: LogTexts, state: LogUiState<V>, viewModel: LogViewModel<V>) {
    when (state.request) {
        LogRequest.Share -> ConfirmDialog(
            title = texts.shareTitle,
            text = texts.shareDetails,
            confirm = Strings.SHARE,
            isDestructive = false,
            onConfirm = viewModel::confirm,
            onCancel = viewModel::cancel,
        )
        LogRequest.Delete -> ConfirmDialog(
            title = texts.deleteTitle,
            text = Strings.DELETE_LOG_DETAILS,
            confirm = Strings.DELETE,
            onConfirm = viewModel::confirm,
            onCancel = viewModel::cancel,
        )
        null -> Unit
    }
}

@Composable
private fun LogButton(text: String, onClick: () -> Unit) {
    TextButton(onClick, Modifier.heightIn(min = 48.dp)) { Text(text) }
}

@Composable
internal fun Figures(content: @Composable () -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

@Composable
internal fun Figure(name: String, value: String) {
    Column(Modifier.semantics(mergeDescendants = true) {}) {
        Text(name, color = DashCamColors.SecondaryText, style = MaterialTheme.typography.bodyMedium)
        Text(value, color = DashCamColors.Text, style = MaterialTheme.typography.titleMedium)
    }
}
