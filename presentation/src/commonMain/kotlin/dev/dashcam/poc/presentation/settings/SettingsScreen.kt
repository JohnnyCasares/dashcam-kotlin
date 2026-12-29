package dev.dashcam.poc.presentation.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.dashcam.poc.domain.CameraMode
import dev.dashcam.poc.domain.CoolChoice
import dev.dashcam.poc.domain.DualLayout
import dev.dashcam.poc.domain.PictureRate
import dev.dashcam.poc.presentation.ConfirmDialog
import dev.dashcam.poc.presentation.DashCamColors
import dev.dashcam.poc.presentation.PanelShape
import dev.dashcam.poc.presentation.PrimaryButton
import dev.dashcam.poc.presentation.SectionTitle
import dev.dashcam.poc.presentation.Strings
import dev.dashcam.poc.presentation.TopBar
import dev.dashcam.poc.presentation.formatApproximateDuration
import dev.dashcam.poc.presentation.formatSize

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    extension: (@Composable () -> Unit)?,
    logNote: String?,
    recordingBar: @Composable () -> Unit,
    onBack: () -> Unit,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val impactTest by viewModel.impactTest.collectAsStateWithLifecycle()
    LifecycleResumeEffect(viewModel) {
        viewModel.refresh()
        onPauseOrDispose {}
    }
    DisposableEffect(viewModel) {
        onDispose { viewModel.leaveRetention() }
    }
    state.retention.question?.let { question ->
        ConfirmDialog(
            title = Strings.deleteNow(question.ids.size),
            text = Strings.deleteNowDetails(question.ids.size, question.period, formatSize(question.sizeBytes)),
            confirm = Strings.DELETE,
            onConfirm = viewModel::confirmRetention,
            onCancel = viewModel::discardRetention,
        )
    }

    if (state.tripLog.isExplained) {
        ConfirmDialog(
            title = Strings.LOG_TRIPS_TITLE,
            text = Strings.logTripsDetails(logNote),
            confirm = Strings.TURN_ON,
            isDestructive = false,
            onConfirm = viewModel::confirmLogTrips,
            onCancel = viewModel::cancelLogTrips,
        )
    }

    impactTest?.question?.let { ImpactTestDialog(it, viewModel) }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        TopBar(title = Strings.SETTINGS, onBack = onBack)
        recordingBar()
        LazyVerticalGrid(
            columns = GridCells.Adaptive(300.dp),
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (extension != null) item(span = { GridItemSpan(maxLineSpan) }) { extension() }
            item(span = { GridItemSpan(maxLineSpan) }) {
                SectionTitle(
                    Strings.VIDEO_QUALITY,
                    note = Strings.APPLIES_TO_NEXT.takeIf { state.appliesToNextRecording },
                )
            }
            items(state.qualities, key = { it.quality }) { option ->
                QualityCard(option, onSelect = { viewModel.selectQuality(option.quality) })
            }
            state.pictureRate?.let { pictureRateSection(it, state.appliesToNextRecording, viewModel::selectPictureRate) }
            coolSection(state.cool, state.cameras.supportsBoth == true, viewModel::selectCoolChoice)
            item(span = { GridItemSpan(maxLineSpan) }) { SectionTitle(Strings.DARK_SCREEN) }
            item(span = { GridItemSpan(maxLineSpan) }) {
                SwitchCard(Strings.DARKEN_SCREEN, isOn = state.darkensScreen, onChange = viewModel::setDarkensScreen) {
                    Detail(Strings.darkenScreenText(isEarlierWhenWarm = state.cool.selected == CoolChoice.Automatic))
                }
            }
            camerasSection(state, viewModel)
            soundSection(state.sound, viewModel::setSound)
            tripLogSection(state.tripLog, logNote, viewModel)
            videosSection(state, viewModel)
            item(span = { GridItemSpan(maxLineSpan) }) { SectionTitle(Strings.PHONE_LOG) }
            item(span = { GridItemSpan(maxLineSpan) }) {
                SwitchCard(title = Strings.LOG_PHONE, isOn = state.logsPhone, onChange = viewModel::setLogPhone) {
                    Detail(Strings.logPhoneText(logNote))
                }
            }
            impactTest?.let { impactTestSection(it, logNote, viewModel) }
            if (state.notificationsOff) {
                item(span = { GridItemSpan(maxLineSpan) }) { SectionTitle(Strings.NOTIFICATION_SECTION) }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    NotificationCard(onTurnOn = viewModel::turnOnNotifications)
                }
            }
        }
    }
}

private fun LazyGridScope.pictureRateSection(
    state: PictureRateUiState,
    appliesToNextRecording: Boolean,
    onSelect: (PictureRate) -> Unit,
) {
    item(span = { GridItemSpan(maxLineSpan) }) {
        SectionTitle(Strings.PICTURES_PER_SECOND, note = Strings.APPLIES_TO_NEXT.takeIf { appliesToNextRecording })
    }
    items(PictureRate.entries, key = { it }) { rate ->
        OptionCard(
            title = Strings.pictureRateName(rate, state.lowRate.perSecond),
            isSelected = state.selected == rate,
            onSelect = { onSelect(rate) },
        ) {
            Detail(Strings.pictureRateDescription(rate))
            val obstacle = state.lowRate.obstacle.takeIf { rate == PictureRate.Low && state.selected == rate }
            if (obstacle != null) Warning(Strings.rateObstacle(obstacle, state.lowRate.perSecond))
        }
    }
}

private fun LazyGridScope.coolSection(state: CoolUiState, supportsBothCameras: Boolean, onSelect: (CoolChoice) -> Unit) {
    item(span = { GridItemSpan(maxLineSpan) }) { SectionTitle(Strings.COOL_MODE) }
    items(CoolChoice.entries, key = { it }) { choice ->
        OptionCard(
            title = Strings.coolChoiceName(choice),
            isSelected = state.selected == choice,
            onSelect = { onSelect(choice) },
        ) {
            Detail(Strings.coolChoiceDescription(choice, state.lowRate, state.isLowRateKnown))
            if (choice == CoolChoice.Automatic && supportsBothCameras) Detail(Strings.COOL_BOTH_CAMERAS)
            if (choice == CoolChoice.Automatic && state.logsTrips) Detail(Strings.COOL_LOCATION)
        }
    }
}

private fun LazyGridScope.soundSection(sound: SoundUiState, onChange: (Boolean) -> Unit) {
    item(span = { GridItemSpan(maxLineSpan) }) { SectionTitle(Strings.SOUND) }
    item(span = { GridItemSpan(maxLineSpan) }) { SoundCard(sound, onChange) }
}

@Composable
private fun SoundCard(sound: SoundUiState, onChange: (Boolean) -> Unit) {
    val isBlocked = sound.isOn && !sound.isMicrophoneAllowed
    SwitchCard(
        title = Strings.RECORD_SOUND,
        isOn = sound.isOn,
        onChange = onChange,
        button = Strings.ALLOW_ACCESS.takeIf { isBlocked },
        onButton = { onChange(true) },
    ) {
        Detail(Strings.RECORD_SOUND_TEXT)
        if (isBlocked) Warning(Strings.MICROPHONE_NOT_ALLOWED)
        if (sound.appliesToNextRecording) Warning(Strings.SOUND_FROM_NEXT)
    }
}

private fun LazyGridScope.tripLogSection(tripLog: TripLogSettingUiState, note: String?, viewModel: SettingsViewModel) {
    item(span = { GridItemSpan(maxLineSpan) }) { SectionTitle(Strings.TRIP_LOG) }
    item(span = { GridItemSpan(maxLineSpan) }) {
        SwitchCard(
            title = Strings.LOG_TRIPS,
            isOn = tripLog.isOn,
            onChange = viewModel::setLogTrips,
            button = when {
                tripLog.problem == null || tripLog.problem == TripLogProblem.TurnedOff -> null
                tripLog.needsPhoneSettings -> Strings.OPEN_SETTINGS
                tripLog.problem == TripLogProblem.Approximate -> Strings.ALLOW_PRECISE
                else -> Strings.ALLOW_ACCESS
            },
            onButton = viewModel::allowLocation,
        ) {
            Detail(Strings.logTripsText(note))
            tripLog.problem?.let { Warning(Strings.tripLogProblem(it)) }
        }
    }
}

/** The whole card is the switch, except for the [button], if there is one. */
@Composable
internal fun SwitchCard(
    title: String,
    isOn: Boolean,
    onChange: (Boolean) -> Unit,
    button: String? = null,
    onButton: () -> Unit = {},
    details: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxWidth().clip(PanelShape).background(DashCamColors.Surface)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .toggleable(value = isOn, role = Role.Switch, onValueChange = onChange)
                .padding(16.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, color = DashCamColors.Text, style = MaterialTheme.typography.titleMedium)
                details()
            }
            Switch(checked = isOn, onCheckedChange = null)
        }
        if (button != null) {
            TextButton(onButton, Modifier.padding(start = 4.dp, bottom = 4.dp).heightIn(min = 48.dp)) { Text(button) }
        }
    }
}

private fun LazyGridScope.camerasSection(state: SettingsUiState, viewModel: SettingsViewModel) {
    val cameras = state.cameras
    val note = Strings.APPLIES_TO_NEXT.takeIf { state.appliesToNextRecording }
    item(span = { GridItemSpan(maxLineSpan) }) { SectionTitle(Strings.CAMERAS, note) }
    items(CameraMode.entries, key = { it }) { mode ->
        val needsBoth = mode == CameraMode.FrontAndRear
        OptionCard(
            title = Strings.cameraModeName(mode),
            isSelected = cameras.mode == mode,
            isEnabled = !needsBoth || cameras.supportsBoth == true,
            onSelect = { viewModel.selectCameraMode(mode) },
            drawing = { LayoutDrawing(cameras.layout.takeIf { needsBoth }) },
        ) {
            if (needsBoth) {
                val isUnavailable = cameras.supportsBoth == false
                Detail(if (isUnavailable) Strings.DUAL_UNAVAILABLE else Strings.dualCost(cameras.lowRateOfBoth))
            }
        }
    }
    if (cameras.mode == CameraMode.FrontAndRear) {
        item(span = { GridItemSpan(maxLineSpan) }) { SectionTitle(Strings.DUAL_LAYOUT) }
        items(DualLayout.entries, key = { it }) { layout ->
            OptionCard(
                title = Strings.layoutName(layout),
                isSelected = cameras.layout == layout,
                onSelect = { viewModel.selectLayout(layout) },
                drawing = { LayoutDrawing(layout) },
            ) {
                Detail(Strings.layoutDescription(layout))
            }
        }
    }
}

@Composable
private fun QualityCard(option: QualityOption, onSelect: () -> Unit) {
    OptionCard(
        title = Strings.qualityName(option.quality),
        isSelected = option.isSelected,
        isEnabled = option.support == QualitySupport.Supported,
        onSelect = onSelect,
    ) {
        Detail(Strings.qualityDescription(option.quality))
        when (option.support) {
            QualitySupport.Supported -> Unit
            QualitySupport.NotWithBothCameras -> Detail(Strings.QUALITY_NOT_WITH_BOTH)
            QualitySupport.NotOnThisPhone -> Detail(Strings.QUALITY_UNAVAILABLE)
        }
        if (option.isSelected && option.recordedAs != option.quality) {
            Warning(Strings.recordsInstead(option.recordedAs))
        }
        if (option.isSelected || option.support == QualitySupport.Supported) {
            Detail(Strings.sizePerHour(formatSize(option.quality.bytesPerHour)))
            option.roomMs?.let { Detail(Strings.roomFor(formatApproximateDuration(it))) }
        }
    }
}

@Composable
private fun OptionCard(
    title: String,
    isSelected: Boolean,
    onSelect: () -> Unit,
    isEnabled: Boolean = true,
    drawing: @Composable () -> Unit = {},
    details: @Composable () -> Unit,
) {
    val borderColor = if (isSelected) DashCamColors.Accent else Color.Transparent
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .alpha(if (isEnabled || isSelected) 1f else 0.5f)
            .clip(PanelShape)
            .background(DashCamColors.Surface)
            .border(2.dp, borderColor, PanelShape)
            .selectable(selected = isSelected, enabled = isEnabled, role = Role.RadioButton, onClick = onSelect)
            .padding(16.dp),
    ) {
        RadioButton(selected = isSelected, onClick = null)
        Column(Modifier.weight(1f)) {
            Text(title, color = DashCamColors.Text, style = MaterialTheme.typography.titleMedium)
            details()
        }
        drawing()
    }
}

/** The video as it will look: the road in grey, the front camera in the accent colour. */
@Composable
private fun LayoutDrawing(layout: DualLayout?) {
    Canvas(Modifier.size(width = 64.dp, height = 36.dp)) {
        fun picture(color: Color, left: Float, top: Float, scale: Float) =
            drawRect(color, Offset(size.width * left, size.height * top), size * scale)

        drawRect(Color.Black)
        when (layout) {
            null -> picture(DashCamColors.SecondaryText, left = 0f, top = 0f, scale = 1f)
            DualLayout.Inset -> {
                picture(DashCamColors.SecondaryText, left = 0f, top = 0f, scale = 1f)
                picture(DashCamColors.Accent, left = 0.68f, top = 0.02f, scale = 0.3f)
            }
            DualLayout.Split -> {
                picture(DashCamColors.SecondaryText, left = 0f, top = 0.18f, scale = 0.64f)
                picture(DashCamColors.Accent, left = 0.64f, top = 0.32f, scale = 0.36f)
            }
        }
    }
}

@Composable
private fun NotificationCard(onTurnOn: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(PanelShape)
            .background(DashCamColors.Surface)
            .padding(16.dp),
    ) {
        Text(
            Strings.NOTIFICATION_TEXT,
            color = DashCamColors.Text,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        PrimaryButton(Strings.TURN_ON, onTurnOn)
    }
}

@Composable
internal fun Detail(text: String) {
    Text(text, color = DashCamColors.SecondaryText, style = MaterialTheme.typography.bodyMedium)
}

@Composable
internal fun Warning(text: String) {
    Text(text, color = DashCamColors.Warning, style = MaterialTheme.typography.bodyMedium)
}
