package dev.dashcam.poc.presentation.gallery

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import dev.dashcam.poc.presentation.Strings
import dev.dashcam.poc.presentation.formatDuration
import dev.dashcam.poc.presentation.formatTime
import dev.dashcam.poc.presentation.settings.Detail
import dev.dashcam.poc.presentation.settings.Warning

private val texts = LogTexts(
    title = Strings.IMPACT_TEST,
    share = Strings.SHARE_IMPACT_LOG,
    shareTitle = Strings.SHARE_IMPACT_LOG_TITLE,
    shareDetails = Strings.SHARE_IMPACT_LOG_DETAILS,
    delete = Strings.DELETE_IMPACT_LOG,
    deleteTitle = Strings.DELETE_IMPACT_LOG_TITLE,
)

/** When the rule for hard impacts would have reacted. */
@Composable
internal fun ImpactTestCard(state: LogUiState<ImpactTestView>, isRunning: Boolean, viewModel: ImpactTestViewModel) {
    LogCard(texts, state, isRunning, viewModel) { view ->
        Figures {
            Figure(Strings.WOULD_HAVE_REACTED, Strings.times(view.reactions.size))
            // Before the end it can be ten minutes behind.
            if (!isRunning) Figure(Strings.LISTENED, formatDuration(view.counts.listenedMs))
        }
        if (view.reactions.isNotEmpty()) {
            Column {
                view.reactions.take(MAX_SHOWN).forEach { Detail(Strings.reaction(formatTime(it.timeMs), it.figures)) }
                val more = view.reactions.size - MAX_SHOWN
                if (more > 0) Detail(Strings.moreReactions(more))
            }
        }
        if (view.hasFailed) Warning(Strings.SENSOR_FAILED)
        Detail(Strings.IMPACT_LOG_ONLY)
    }
}

@Composable
internal fun ImpactTestQuestion(state: LogUiState<ImpactTestView>, viewModel: ImpactTestViewModel) =
    LogQuestion(texts, state, viewModel)

/** The others are in the file. */
private const val MAX_SHOWN = 20
