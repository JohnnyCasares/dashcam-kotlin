package dev.dashcam.poc.presentation.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.dashcam.poc.domain.ClipLength
import dev.dashcam.poc.domain.RetentionUnit
import dev.dashcam.poc.domain.WhenFull
import dev.dashcam.poc.presentation.DashCamColors
import dev.dashcam.poc.presentation.PanelShape
import dev.dashcam.poc.presentation.Strings

internal fun LazyGridScope.videosSection(state: SettingsUiState, viewModel: SettingsViewModel) {
    item(span = { GridItemSpan(maxLineSpan) }) {
        SectionTitle(Strings.VIDEOS, note = Strings.APPLIES_TO_NEXT.takeIf { state.appliesToNextRecording })
    }
    item(span = { GridItemSpan(maxLineSpan) }) {
        ClipLengthCard(state.clipLength, viewModel::selectClipLength)
    }
    item(span = { GridItemSpan(maxLineSpan) }) {
        RetentionCard(state.retention, viewModel::chooseRetention, viewModel::saveRetention)
    }
    item(span = { GridItemSpan(maxLineSpan) }) {
        WhenFullCard(state.whenFull, viewModel::selectWhenFull)
    }
}

@Composable
private fun ClipLengthCard(selected: ClipLength, onSelect: (ClipLength) -> Unit) {
    ChoiceCard(Strings.CLIP_LENGTH, Strings.CLIP_LENGTH_TEXT) {
        Choices {
            ClipLength.entries.forEach { length ->
                Choice(Strings.clipLengthName(length), length == selected, onSelect = { onSelect(length) })
            }
        }
    }
}

/** Nothing is stored before [onSave], so a number can be typed digit by digit. */
@Composable
private fun RetentionCard(state: RetentionUiState, onChoose: (RetentionChoice) -> Unit, onSave: () -> Unit) {
    val choice = state.choice
    ChoiceCard(Strings.DELETE_OLD, Strings.DELETE_OLD_TEXT) {
        Choices {
            Choice(Strings.NEVER, choice.unit == null, onSelect = { onChoose(choice.copy(unit = null)) })
            RetentionUnit.entries.forEach { unit ->
                Choice(Strings.unitName(unit), choice.unit == unit, onSelect = { onChoose(choice.copy(unit = unit)) })
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (choice.unit != null) {
                OutlinedTextField(
                    value = choice.count,
                    onValueChange = { text -> onChoose(choice.copy(count = text.filter(Char::isDigit).take(2))) },
                    label = { Text(Strings.DELETE_AFTER) },
                    placeholder = { Text("1-99") },
                    suffix = { Text(Strings.unitName(choice.unit).lowercase()) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    modifier = Modifier.width(180.dp),
                )
            }
            if (state.canSave) {
                Button(onSave, Modifier.heightIn(min = 48.dp)) { Text(Strings.SAVE) }
            }
        }
        if (state.storageUnavailable) Problem(Strings.STORAGE_UNAVAILABLE)
        if (state.failedDeletions > 0) Problem(Strings.deletionsFailed(state.failedDeletions))
    }
}

@Composable
private fun WhenFullCard(selected: WhenFull, onSelect: (WhenFull) -> Unit) {
    ChoiceCard(Strings.WHEN_FULL, Strings.whenFullText(selected)) {
        Choices {
            WhenFull.entries.forEach { whenFull ->
                Choice(Strings.whenFullName(whenFull), whenFull == selected, onSelect = { onSelect(whenFull) })
            }
        }
    }
}

@Composable
private fun Problem(text: String) {
    Text(text, color = DashCamColors.Warning, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun ChoiceCard(title: String, text: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(PanelShape)
            .background(DashCamColors.Surface)
            .padding(16.dp),
    ) {
        Text(title, color = DashCamColors.Text, style = MaterialTheme.typography.titleMedium)
        Detail(text)
        content()
    }
}

@Composable
private fun Choices(content: @Composable FlowRowScope.() -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.selectableGroup(),
        content = content,
    )
}

@Composable
private fun Choice(text: String, isSelected: Boolean, onSelect: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clip(CircleShape)
            .background(if (isSelected) DashCamColors.Accent else DashCamColors.Background)
            .selectable(selected = isSelected, role = Role.RadioButton, onClick = onSelect)
            .heightIn(min = 48.dp)
            .widthIn(min = 72.dp)
            .padding(horizontal = 16.dp),
    ) {
        Text(
            text,
            color = if (isSelected) DashCamColors.OnAccent else DashCamColors.Text,
            style = MaterialTheme.typography.titleMedium,
        )
    }
}
