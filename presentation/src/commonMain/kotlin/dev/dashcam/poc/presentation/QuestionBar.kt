package dev.dashcam.poc.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.dashcam.poc.domain.VideoCleanup
import kotlinx.coroutines.launch

/** What the user has to answer before clean-up deletes anything, or has to know; one at a time, or none. */
@Composable
fun CleanupQuestion(cleanup: VideoCleanup, onOpenSettings: () -> Unit) {
    val scope = rememberCoroutineScope()
    val state by cleanup.state.collectAsStateWithLifecycle()
    val ageQuestion = state.ageQuestion
    if (state.hasSpaceNews) {
        QuestionBar(
            text = Strings.SPACE_NEWS,
            confirm = Strings.OK,
            onConfirm = { scope.launch { cleanup.confirmSpaceNews() } },
            dismiss = Strings.SETTINGS,
            // Still unanswered: nothing may be deleted while the user looks for the setting.
            onDismiss = onOpenSettings,
        )
    } else if (ageQuestion != null) {
        QuestionBar(
            text = Strings.askAboutAge(ageQuestion.ids.size, ageQuestion.period),
            confirm = Strings.DELETE,
            onConfirm = { cleanup.confirmAge(ageQuestion) },
            dismiss = Strings.NOT_NOW,
            onDismiss = cleanup::postponeAge,
        )
    } else if (state.tellsHalfIsKept) {
        QuestionBar(
            text = Strings.HALF_IS_KEPT,
            confirm = Strings.OK,
            onConfirm = { scope.launch { cleanup.confirmHalfIsKept() } },
        )
    }
}

/** A question that can wait. */
@Composable
private fun QuestionBar(
    text: String,
    confirm: String,
    onConfirm: () -> Unit,
    dismiss: String? = null,
    onDismiss: () -> Unit = {},
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .widthIn(max = 480.dp)
            .fillMaxWidth()
            .clip(PanelShape)
            .background(DashCamColors.Surface)
            .padding(start = 16.dp, top = 12.dp, end = 8.dp, bottom = 4.dp),
    ) {
        Text(text, color = DashCamColors.Text, style = MaterialTheme.typography.bodyLarge)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (dismiss != null) TextButton(onDismiss, Modifier.heightIn(min = 48.dp)) { Text(dismiss) }
            Button(onConfirm, Modifier.heightIn(min = 48.dp)) { Text(confirm) }
        }
    }
}
