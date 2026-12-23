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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.dashcam.poc.domain.VideoCleanup

/** What clean-up needs to know before it deletes anything. Shows nothing if there is no question. */
@Composable
fun CleanupQuestion(cleanup: VideoCleanup) {
    val state by cleanup.state.collectAsStateWithLifecycle()
    state.ageQuestion?.let { question ->
        QuestionBar(
            text = Strings.askAboutAge(question.ids.size, question.period),
            confirm = Strings.DELETE,
            onConfirm = cleanup::confirmAge,
            dismiss = Strings.NOT_NOW,
            onDismiss = cleanup::postponeAge,
        )
    }
}

/** A question that can wait. */
@Composable
private fun QuestionBar(
    text: String,
    confirm: String,
    onConfirm: () -> Unit,
    dismiss: String,
    onDismiss: () -> Unit,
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
            TextButton(onDismiss, Modifier.heightIn(min = 48.dp)) { Text(dismiss) }
            Button(onConfirm, Modifier.heightIn(min = 48.dp)) { Text(confirm) }
        }
    }
}
