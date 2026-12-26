package dev.dashcam.poc.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.dashcam.poc.domain.Phase
import dev.dashcam.poc.domain.SessionState
import kotlinx.coroutines.flow.StateFlow

/** Shown on the other screens while a recording is running; tapping it leads back to it. */
@Composable
fun RecordingBar(session: StateFlow<SessionState>, onClick: () -> Unit) {
    val state by session.collectAsStateWithLifecycle()
    val phase = state.phase
    val text = when (phase) {
        is Phase.Recording -> Strings.recordingTime(formatTimer(phase.elapsedMs))
        is Phase.Stopping -> Strings.SAVING
        else -> if (state.isStartingAgain) Strings.STARTING_AGAIN else return
    }
    val sound = (phase as? Phase.Recording)?.sound
    val soundProblem = sound?.let(Strings::soundProblem)
    // Without the background permit, the screen going off would end the recording.
    val mustStayOpen = phase is Phase.Recording && !phase.continuesInBackground
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(PanelShape)
            .background(DashCamColors.Surface)
            .clickable(onClick = onClick)
            .then(if (mustStayOpen) Modifier.keepScreenOn() else Modifier)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Box(Modifier.size(12.dp).background(DashCamColors.Record, CircleShape))
        Column {
            Text(
                text,
                color = DashCamColors.Text,
                style = MaterialTheme.typography.titleMedium.merge(TextStyle(fontFeatureSettings = "tnum")),
            )
            if (sound != null && soundProblem != null) {
                Text(soundProblem, color = soundColor(sound), style = MaterialTheme.typography.bodyMedium)
            }
            if (mustStayOpen) {
                Text(
                    Strings.KEEP_APP_OPEN,
                    color = DashCamColors.Warning,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}
