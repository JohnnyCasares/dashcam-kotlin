package dev.dashcam.poc.presentation.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.dashcam.poc.domain.AppPermission
import dev.dashcam.poc.domain.AppSettings
import dev.dashcam.poc.domain.CameraMode
import dev.dashcam.poc.domain.ClipLength
import dev.dashcam.poc.domain.CoolChoice
import dev.dashcam.poc.domain.DualLayout
import dev.dashcam.poc.domain.ExpiredVideos
import dev.dashcam.poc.domain.PermissionState
import dev.dashcam.poc.domain.PermissionStatus
import dev.dashcam.poc.domain.Phase
import dev.dashcam.poc.domain.ImpactTotals
import dev.dashcam.poc.domain.LowPictureRate
import dev.dashcam.poc.domain.PictureRate
import dev.dashcam.poc.domain.RetentionPeriod
import dev.dashcam.poc.domain.RetentionUnit
import dev.dashcam.poc.domain.SessionState
import dev.dashcam.poc.domain.Sound
import dev.dashcam.poc.domain.VideoQuality
import dev.dashcam.poc.domain.WhenFull
import dev.dashcam.poc.domain.closestIn
import dev.dashcam.poc.domain.isBusy
import dev.dashcam.poc.presentation.AppDependencies
import dev.dashcam.poc.presentation.SoundSwitch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class QualitySupport { Supported, NotWithBothCameras, NotOnThisPhone }

data class QualityOption(
    val quality: VideoQuality,
    val isSelected: Boolean,
    val support: QualitySupport,
    /** What a recording really gets if this is chosen; differs from [quality] if that is not supported. */
    val recordedAs: VideoQuality,
    /** How much more can be recorded; null if the free space is unknown. */
    val roomMs: Long?,
)

data class CamerasUiState(
    val mode: CameraMode,
    val layout: DualLayout,
    /** Null until the phone has answered. */
    val supportsBoth: Boolean?,
    /** The pictures per second that both can do instead of the normal ones, if they can. */
    val lowRateOfBoth: LowPictureRate? = null,
)

/** What is being chosen, which can be incomplete. */
data class RetentionChoice(
    /** Null for never. */
    val unit: RetentionUnit?,
    val count: String,
) {
    val isComplete: Boolean get() = unit == null || period != null

    /** Null for never, and while incomplete. */
    val period: RetentionPeriod?
        get() {
            val number = count.toIntOrNull()?.takeIf { it in RetentionPeriod.COUNTS } ?: return null
            return unit?.let { RetentionPeriod(number, it) }
        }
}

data class RetentionUiState(
    val choice: RetentionChoice,
    /** The choice is complete and differs from what is stored. */
    val canSave: Boolean,
    /** Videos the choice would delete at once; nothing is saved or deleted before the answer. */
    val question: ExpiredVideos?,
    val storageUnavailable: Boolean,
    val failedDeletions: Int,
)

data class SoundUiState(
    val isOn: Boolean,
    val isMicrophoneAllowed: Boolean,
    /** The running recording was started without sound. */
    val appliesToNextRecording: Boolean,
)

data class PictureRateUiState(
    val selected: PictureRate,
    /** What [PictureRate.Low] means for this camera. */
    val lowRate: LowPictureRate,
)

data class CoolUiState(
    val selected: CoolChoice,
    /** What a recording on a hot phone uses. Null if the camera has no such rate, or has not answered yet. */
    val lowRate: LowPictureRate?,
    val isLowRateKnown: Boolean,
    val logsTrips: Boolean,
)

data class SettingsUiState(
    val cameras: CamerasUiState,
    val qualities: List<QualityOption>,
    /** Null if there is no choice, or until the phone has answered. */
    val pictureRate: PictureRateUiState?,
    val cool: CoolUiState,
    val darkensScreen: Boolean,
    val sound: SoundUiState,
    val tripLog: TripLogSettingUiState,
    val logsPhone: Boolean,
    val clipLength: ClipLength,
    val retention: RetentionUiState,
    val whenFull: WhenFull,
    val appliesToNextRecording: Boolean,
    val notificationsOff: Boolean,
)

class SettingsViewModel(private val dependencies: AppDependencies) : ViewModel() {

    /** What has to be asked for, rather than observed. */
    private data class PhoneState(
        val permissions: PermissionState,
        val supportsBoth: Boolean? = null,
        val supportedQualities: Map<CameraMode, Set<VideoQuality>> = emptyMap(),
        val lowPictureRates: Map<CameraMode, LowPictureRate?> = emptyMap(),
        val freeBytes: Long? = null,
        val isLocationOn: Boolean = true,
    ) {
        /** All of them until the phone has answered. */
        fun qualities(mode: CameraMode) = supportedQualities[mode] ?: VideoQuality.entries.toSet()
    }

    private data class RetentionEdit(
        /** Null shows what is stored. */
        val choice: RetentionChoice? = null,
        val question: ExpiredVideos? = null,
        val storageUnavailable: Boolean = false,
        val failedDeletions: Int = 0,
    )

    private val permissions = dependencies.permissions
    private val soundSwitch = SoundSwitch(dependencies.settings, permissions)
    private val tripLogSwitch = TripLogSwitch(dependencies.settings, permissions, dependencies.tripLogger)
    private val phone = MutableStateFlow(PhoneState(permissions.current()))
    private val retention = MutableStateFlow(RetentionEdit())
    private var retentionCheck: Job? = null
    private var canAsk = true

    val uiState: StateFlow<SettingsUiState> =
        combine(
            dependencies.settings.settings,
            dependencies.session.state,
            phone,
            retention,
            tripLogSwitch.progress,
            ::toUiState,
        ).stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            toUiState(
                dependencies.settings.settings.value,
                dependencies.session.state.value,
                phone.value,
                retention.value,
                tripLogSwitch.progress.value,
            ),
        )

    private data class ImpactTestEdit(val isFull: Boolean = false, val question: ImpactTestQuestion? = null)

    private val impactTestEdit = MutableStateFlow(ImpactTestEdit())

    /** Null if the phone has no sensor for it. */
    val impactTest: StateFlow<ImpactTestUiState?> =
        if (!dependencies.impactLogs.canTest) {
            MutableStateFlow(null)
        } else {
            combine(
                dependencies.settings.settings,
                dependencies.impactLogs.totals,
                impactTestEdit,
                ::toImpactTest,
            ).stateIn(
                viewModelScope,
                SharingStarted.Eagerly,
                toImpactTest(dependencies.settings.settings.value, dependencies.impactLogs.totals.value, impactTestEdit.value),
            )
        }

    private fun toImpactTest(settings: AppSettings, totals: ImpactTotals, edit: ImpactTestEdit) =
        ImpactTestUiState(settings.testsImpacts, totals, edit.isFull, edit.question)

    /** Call whenever the page appears: space and permissions change outside the app. */
    fun refresh() {
        canAsk = true
        phone.update {
            it.copy(permissions = permissions.current(), isLocationOn = dependencies.tripLogger.isPhoneLocationOn)
        }
        viewModelScope.launch { soundSwitch.onReturn() }
        viewModelScope.launch { tripLogSwitch.onReturn() }
        viewModelScope.launch {
            val freeBytes = try {
                dependencies.repository.freeBytes()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            phone.update { it.copy(freeBytes = freeBytes) }
        }
        viewModelScope.launch {
            val supportsBoth = dependencies.capabilities.supportsFrontAndRear()
            phone.update { it.copy(supportsBoth = supportsBoth) }
            val supported = CameraMode.entries.associateWith { dependencies.capabilities.supportedQualities(it) }
            phone.update { it.copy(supportedQualities = supported) }
        }
        viewModelScope.launch { askForLowPictureRates() }
        viewModelScope.launch {
            val isFull = try {
                dependencies.impactLogs.isFull()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            impactTestEdit.update { it.copy(isFull = isFull) }
        }
    }

    private suspend fun askForLowPictureRates() {
        val zoom = dependencies.settings.settings.value.zoom
        val lowPictureRates = CameraMode.entries.associateWith { dependencies.capabilities.lowPictureRate(it, zoom) }
        phone.update { it.copy(lowPictureRates = lowPictureRates) }
    }

    fun selectQuality(quality: VideoQuality) {
        viewModelScope.launch { dependencies.settings.setVideoQuality(quality) }
    }

    /** Choosing the low rate once more tries it again on a camera that did not work with it. */
    fun selectPictureRate(rate: PictureRate) {
        viewModelScope.launch {
            // First, because the setting itself can open the camera again.
            if (rate == PictureRate.Low) dependencies.capabilities.retryLowPictureRate()
            dependencies.settings.setPictureRate(rate)
            askForLowPictureRates()
        }
    }

    fun selectCoolChoice(choice: CoolChoice) {
        viewModelScope.launch { dependencies.settings.setCoolChoice(choice) }
    }

    fun setDarkensScreen(darkensScreen: Boolean) {
        viewModelScope.launch { dependencies.settings.setDarkensScreen(darkensScreen) }
    }

    fun selectCameraMode(mode: CameraMode) {
        viewModelScope.launch { dependencies.settings.setCameraMode(mode) }
    }

    fun selectLayout(layout: DualLayout) {
        viewModelScope.launch { dependencies.settings.setDualLayout(layout) }
    }

    fun setSound(isOn: Boolean) {
        viewModelScope.launch {
            soundSwitch.set(isOn)
            phone.update { it.copy(permissions = permissions.current()) }
        }
    }

    /** Turning it on first explains what it does. */
    fun setLogTrips(isOn: Boolean) {
        viewModelScope.launch { tripLogSwitch.set(isOn) }
    }

    fun setLogPhone(isOn: Boolean) {
        viewModelScope.launch { dependencies.settings.setLogPhone(isOn) }
    }

    /** Turning it on first says what it does not do. */
    fun setTestsImpacts(isOn: Boolean) {
        if (isOn) {
            impactTestEdit.update { it.copy(question = ImpactTestQuestion.TurnOn) }
        } else {
            viewModelScope.launch { dependencies.settings.setTestsImpacts(false) }
        }
    }

    fun askToCountAgain() = impactTestEdit.update { it.copy(question = ImpactTestQuestion.CountAgain) }

    fun cancelImpactTest() = impactTestEdit.update { it.copy(question = null) }

    fun confirmImpactTest() {
        val question = impactTestEdit.value.question
        cancelImpactTest()
        when (question) {
            ImpactTestQuestion.TurnOn -> viewModelScope.launch { dependencies.settings.setTestsImpacts(true) }
            ImpactTestQuestion.CountAgain -> dependencies.impactLogs.clearTotals()
            null -> Unit
        }
    }

    fun confirmLogTrips() = changeLocationAccess { tripLogSwitch.confirm() }

    fun cancelLogTrips() = tripLogSwitch.cancel()

    fun allowLocation() = changeLocationAccess { tripLogSwitch.allowAccess() }

    private fun changeLocationAccess(action: suspend () -> Unit) {
        viewModelScope.launch {
            action()
            phone.update { it.copy(permissions = permissions.current()) }
        }
    }

    fun selectClipLength(length: ClipLength) {
        viewModelScope.launch { dependencies.settings.setClipLength(length) }
    }

    fun selectWhenFull(whenFull: WhenFull) {
        viewModelScope.launch { dependencies.cleanup.setWhenFull(whenFull) }
    }

    /** Only shows the choice; [saveRetention] applies it. */
    fun chooseRetention(choice: RetentionChoice) {
        retentionCheck?.cancel()
        retention.value = RetentionEdit(choice)
    }

    /** Asks first if the choice would delete something at once. */
    fun saveRetention() {
        val choice = retention.value.choice?.takeIf { it.isComplete } ?: return
        val period = choice.period
        retentionCheck?.cancel()
        canAsk = true
        retentionCheck = viewModelScope.launch {
            val expired = try {
                period?.let { dependencies.cleanup.findExpired(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (canAsk) retention.update { it.copy(storageUnavailable = true) } else discardRetention()
                return@launch
            }
            if (expired == null || expired.ids.isEmpty()) {
                applyRetention(period, agreed = null)
            } else if (canAsk) {
                retention.update { it.copy(question = expired, storageUnavailable = false) }
            } else {
                discardRetention()
            }
        }
    }

    fun confirmRetention() {
        val agreed = retention.value.question ?: return
        applyRetention(agreed.period, agreed)
    }

    /**
     * The page is left: an unanswered question is a no. A choice being saved is still saved, unless it
     * turns out that the user would have to be asked.
     */
    fun leaveRetention() {
        if (retentionCheck?.isActive == true) canAsk = false else discardRetention()
    }

    fun discardRetention() {
        retentionCheck?.cancel()
        retention.value = RetentionEdit()
    }

    private fun applyRetention(period: RetentionPeriod?, agreed: ExpiredVideos?) {
        retention.value = RetentionEdit()
        viewModelScope.launch {
            val failed = dependencies.cleanup.changePeriod(period, agreed)
            if (failed > 0) retention.update { it.copy(failedDeletions = failed) }
        }
    }

    fun turnOnNotifications() {
        if (phone.value.permissions.notifications == PermissionStatus.PermanentlyDenied) {
            permissions.openAppSettings()
            return
        }
        viewModelScope.launch {
            val answer = permissions.request(setOf(AppPermission.Notifications))
            phone.update { it.copy(permissions = answer) }
        }
    }

    private fun toUiState(stored: RetentionPeriod?, edit: RetentionEdit): RetentionUiState {
        val choice = edit.choice ?: RetentionChoice(stored?.unit, stored?.count?.toString().orEmpty())
        return RetentionUiState(
            choice = choice,
            canSave = choice.isComplete && choice.period != stored,
            question = edit.question,
            storageUnavailable = edit.storageUnavailable,
            failedDeletions = edit.failedDeletions,
        )
    }

    private fun toUiState(
        settings: AppSettings,
        session: SessionState,
        phone: PhoneState,
        retention: RetentionEdit,
        tripLog: TripLogSwitch.Progress,
    ): SettingsUiState {
        // A choice from another phone, restored here, means the rear camera, and is shown as that.
        val mode = if (phone.supportsBoth == false) CameraMode.RearOnly else settings.cameraMode
        return SettingsUiState(
            cameras = CamerasUiState(
                mode,
                settings.dualLayout,
                phone.supportsBoth,
                lowRateOfBoth = phone.lowPictureRates[CameraMode.FrontAndRear],
            ),
            qualities = VideoQuality.entries.map { quality ->
                QualityOption(
                    quality = quality,
                    isSelected = quality == settings.videoQuality,
                    support = when (quality) {
                        in phone.qualities(mode) -> QualitySupport.Supported
                        in phone.qualities(CameraMode.RearOnly) -> QualitySupport.NotWithBothCameras
                        else -> QualitySupport.NotOnThisPhone
                    },
                    recordedAs = quality.closestIn(phone.qualities(mode)) ?: quality,
                    roomMs = phone.freeBytes?.let { roomMs(it, quality) },
                )
            },
            pictureRate = phone.lowPictureRates[mode]?.let { PictureRateUiState(settings.pictureRate, lowRate = it) },
            cool = CoolUiState(
                settings.coolChoice,
                phone.lowPictureRates[mode],
                isLowRateKnown = mode in phone.lowPictureRates,
                logsTrips = settings.logTrips,
            ),
            darkensScreen = settings.darkensScreen,
            sound = SoundUiState(
                isOn = settings.recordSound,
                isMicrophoneAllowed = phone.permissions.microphone == PermissionStatus.Granted,
                appliesToNextRecording =
                    settings.recordSound && (session.phase as? Phase.Recording)?.sound == Sound.Off,
            ),
            tripLog = TripLogSwitch.toUiState(settings, tripLog, phone.permissions, phone.isLocationOn),
            logsPhone = settings.logPhone,
            clipLength = settings.clipLength,
            retention = toUiState(settings.deleteAfter, retention),
            whenFull = settings.whenFull,
            appliesToNextRecording = session.phase.isBusy,
            notificationsOff = phone.permissions.notifications != PermissionStatus.Granted,
        )
    }

    private fun roomMs(freeBytes: Long, quality: VideoQuality): Long {
        val usableBytes = (freeBytes - dependencies.limits.minFreeToContinue).coerceAtLeast(0)
        return (usableBytes.toDouble() / quality.bytesPerHour * MS_PER_HOUR).toLong()
    }

    private companion object {
        const val MS_PER_HOUR = 3_600_000
    }
}
