package dev.dashcam.poc.presentation.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import dev.dashcam.poc.domain.Moment
import dev.dashcam.poc.domain.PlaybackStart
import dev.dashcam.poc.domain.Recording
import dev.dashcam.poc.presentation.DashCamColors
import dev.dashcam.poc.presentation.PanelShape
import dev.dashcam.poc.presentation.Strings
import dev.dashcam.poc.presentation.formatTime
import dev.dashcam.poc.presentation.settings.Detail

/** Of a moment without anything to play among [clips]. */
internal fun whyNotPlayable(moment: Moment, clips: List<Recording>, isRunning: Boolean, hasUnsavedVideos: Boolean) = when {
    isRunning -> Strings.MOMENT_NOT_READY
    hasUnsavedVideos || clips.any(moment::touches) -> Strings.MOMENT_NOT_PLAYABLE
    else -> Strings.MOMENT_GONE
}

/** The saved moments of one trip. A tap plays from shortly before. */
@Composable
internal fun MomentsCard(
    moments: List<Moment>,
    clips: List<Recording>,
    isRunning: Boolean,
    hasUnsavedVideos: Boolean,
    onPlay: (PlaybackStart) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().clip(PanelShape).background(DashCamColors.Surface).padding(vertical = 8.dp),
    ) {
        Text(
            Strings.MOMENTS,
            color = DashCamColors.Text,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        for (moment in moments) {
            val start = moment.startIn(clips)
            Column(
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clickable(enabled = start != null) { start?.let(onPlay) }
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            ) {
                Text(
                    formatTime(moment.timeMs),
                    color = DashCamColors.Text,
                    style = MaterialTheme.typography.titleSmall,
                )
                Detail(
                    if (start != null) Strings.momentCause(moment.cause)
                    else whyNotPlayable(moment, clips, isRunning, hasUnsavedVideos),
                )
            }
        }
    }
}
