package dev.dashcam.poc.presentation.settings

import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontWeight
import dev.dashcam.poc.domain.ImpactTotals
import dev.dashcam.poc.presentation.ConfirmDialog
import dev.dashcam.poc.presentation.DashCamColors
import dev.dashcam.poc.presentation.SectionTitle
import dev.dashcam.poc.presentation.Strings

enum class ImpactTestQuestion { TurnOn, CountAgain }

data class ImpactTestUiState(
    val isOn: Boolean,
    val totals: ImpactTotals,
    /** No more room for the course of a jolt. */
    val isFull: Boolean,
    /** What the user is asked to confirm. */
    val question: ImpactTestQuestion?,
)

internal fun LazyGridScope.impactTestSection(state: ImpactTestUiState, note: String?, viewModel: SettingsViewModel) {
    item(span = { GridItemSpan(maxLineSpan) }) { SectionTitle(Strings.IMPACT_TEST) }
    item(span = { GridItemSpan(maxLineSpan) }) {
        val hasCounted = state.totals != ImpactTotals()
        SwitchCard(
            title = Strings.TEST_IMPACTS,
            isOn = state.isOn,
            onChange = viewModel::setTestsImpacts,
            button = Strings.COUNT_AGAIN.takeIf { hasCounted },
            onButton = viewModel::askToCountAgain,
        ) {
            Detail(Strings.IMPACT_TEST_TEXT)
            Text(
                Strings.IMPACT_TEST_ONLY,
                color = DashCamColors.Text,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.bodyMedium,
            )
            Detail(Strings.IMPACT_TEST_LIMITS)
            Detail(Strings.impactTestCost(note))
            if (hasCounted) Detail(Strings.impactTotals(state.totals))
            if (state.isFull) Warning(Strings.IMPACT_LOGS_FULL)
        }
    }
}

@Composable
internal fun ImpactTestDialog(question: ImpactTestQuestion, viewModel: SettingsViewModel) = when (question) {
    ImpactTestQuestion.TurnOn -> ConfirmDialog(
        title = Strings.TEST_IMPACTS_TITLE,
        text = "${Strings.IMPACT_TEST_ONLY}\n\n${Strings.IMPACT_TEST_LIMITS}",
        confirm = Strings.TURN_ON,
        isDestructive = false,
        onConfirm = viewModel::confirmImpactTest,
        onCancel = viewModel::cancelImpactTest,
    )
    ImpactTestQuestion.CountAgain -> ConfirmDialog(
        title = Strings.COUNT_AGAIN_TITLE,
        text = Strings.COUNT_AGAIN_DETAILS,
        confirm = Strings.COUNT_AGAIN,
        onConfirm = viewModel::confirmImpactTest,
        onCancel = viewModel::cancelImpactTest,
    )
}
