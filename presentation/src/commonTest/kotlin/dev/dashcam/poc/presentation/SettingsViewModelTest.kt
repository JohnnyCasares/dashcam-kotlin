package dev.dashcam.poc.presentation

import dev.dashcam.poc.domain.AccelerationSensor
import dev.dashcam.poc.domain.AppPermission
import dev.dashcam.poc.domain.AppSettings
import dev.dashcam.poc.domain.CameraMode
import dev.dashcam.poc.domain.ClipLength
import dev.dashcam.poc.domain.CoolChoice
import dev.dashcam.poc.domain.CoolLevel
import dev.dashcam.poc.domain.DualLayout
import dev.dashcam.poc.domain.ExpiredVideos
import dev.dashcam.poc.domain.ImpactTest
import dev.dashcam.poc.domain.ImpactTotals
import dev.dashcam.poc.domain.LowPictureRate
import dev.dashcam.poc.domain.Notice
import dev.dashcam.poc.domain.PermissionStatus.Denied
import dev.dashcam.poc.domain.PermissionStatus.Granted
import dev.dashcam.poc.domain.PermissionStatus.PermanentlyDenied
import dev.dashcam.poc.domain.PictureRate
import dev.dashcam.poc.domain.RateObstacle
import dev.dashcam.poc.domain.RecordingLimits
import dev.dashcam.poc.domain.RecordingSession
import dev.dashcam.poc.domain.RetentionPeriod
import dev.dashcam.poc.domain.RetentionUnit
import dev.dashcam.poc.domain.SpaceNews
import dev.dashcam.poc.domain.SpaceObstacle
import dev.dashcam.poc.domain.SpaceReport
import dev.dashcam.poc.domain.StopReason
import dev.dashcam.poc.domain.VideoQuality
import dev.dashcam.poc.domain.WhenFull
import dev.dashcam.poc.domain.Zoom
import dev.dashcam.poc.presentation.settings.CamerasUiState
import dev.dashcam.poc.presentation.settings.CoolUiState
import dev.dashcam.poc.presentation.settings.ImpactTestQuestion
import dev.dashcam.poc.presentation.settings.ImpactTestUiState
import dev.dashcam.poc.presentation.settings.PictureRateUiState
import dev.dashcam.poc.presentation.settings.QualitySupport
import dev.dashcam.poc.presentation.settings.RetentionChoice
import dev.dashcam.poc.presentation.settings.SettingsViewModel
import dev.dashcam.poc.presentation.settings.SoundUiState
import dev.dashcam.poc.presentation.settings.TripLogProblem
import dev.dashcam.poc.presentation.settings.TripLogSettingUiState
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    private val repository = FakeRecordingRepository()
    private val settings = FakeSettingsRepository()
    private val cleanupStore = FakeCleanupStore()
    private val capabilities = FakeCameraCapabilities()
    private val permissions = FakePermissionGateway(permissions())
    private val location = FakeLocationSource()
    private val impactLogStore = FakeImpactLogStore()
    private val impactTotals = FakeImpactTotals()
    private var impactSensor: AccelerationSensor? = AccelerationSensor("Sensor", range = 16f)
    private val dispatcher = UnconfinedTestDispatcher()

    @BeforeTest
    fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private inner class Harness(private val test: TestScope) {
        private val cleanup = videoCleanup(repository, settings, test.backgroundScope, cleanupStore)
        val session = RecordingSession(
            FakeVideoRecorder(),
            repository,
            FakeBackgroundCapture,
            cleanup,
            settings.settings,
            test.backgroundScope,
        )
        val viewModel = SettingsViewModel(
            AppDependencies(
                session,
                repository,
                cleanup,
                settings,
                capabilities,
                permissions,
                RecordingLimits(minFreeToContinue = 1_000_000_000),
                tripLogger(session, settings, permissions, test.backgroundScope, location),
                tripLogs(repository, session.state, test.backgroundScope),
                phoneLogs(repository, session.state, test.backgroundScope),
                impactLogs(repository, session.state, test.backgroundScope, impactLogStore, impactTotals, impactSensor),
                momentKeeper(session, repository, cleanup, test.backgroundScope),
                moments = emptyFlow(),
                cool = MutableStateFlow(null),
                coolStep = MutableStateFlow(CoolLevel.Normal),
                isExploredByTouch = { false },
            ),
        )
        val state get() = viewModel.uiState.value

        fun settle() = test.runCurrent()
    }

    private fun settingsTest(block: Harness.() -> Unit) = runTest(dispatcher) { Harness(this).block() }

    private fun Harness.tripLog(isOn: Boolean, problem: TripLogProblem? = null, needsPhoneSettings: Boolean = false) =
        assertEquals(TripLogSettingUiState(isOn, isExplained = false, problem, needsPhoneSettings), state.tripLog)

    @Test
    fun theImpactTestIsOffAndTurnedOnOnlyAfterAQuestionEachTime() = settingsTest {
        val off = ImpactTestUiState(isOn = false, ImpactTotals(), isFull = false, question = null)
        assertEquals(off, viewModel.impactTest.value)
        repeat(2) {
            viewModel.setTestsImpacts(true)
            assertEquals(off.copy(question = ImpactTestQuestion.TurnOn), viewModel.impactTest.value)
            viewModel.cancelImpactTest()
            assertEquals(off, viewModel.impactTest.value)
            viewModel.setTestsImpacts(true)
            viewModel.confirmImpactTest()
            assertEquals(off.copy(isOn = true), viewModel.impactTest.value)
            viewModel.setTestsImpacts(false)
            assertEquals(off, viewModel.impactTest.value)
        }
    }

    @Test
    fun theImpactTestCountsAgainOnlyAfterAQuestion() = settingsTest {
        val counted = ImpactTotals(listenedMs = 12 * 3_600_000L, reactions = 2)
        impactTotals.add(counted.listenedMs, counted.reactions)
        assertEquals("Listened for 12 h. It would have reacted 2 times.", Strings.impactTotals(counted))
        viewModel.askToCountAgain()
        viewModel.cancelImpactTest()
        assertEquals(counted, viewModel.impactTest.value?.totals)
        viewModel.askToCountAgain()
        viewModel.confirmImpactTest()
        assertEquals(ImpactTotals(), viewModel.impactTest.value?.totals)
        assertEquals(false, viewModel.impactTest.value?.isOn)
    }

    @Test
    fun saysWhenTheLogsOfTheImpactTestAreFull() = settingsTest {
        impactLogStore.size = ImpactTest.MAX_BYTES
        viewModel.refresh()
        assertEquals(true, viewModel.impactTest.value?.isFull)
        impactLogStore.size = null
        viewModel.refresh()
        assertEquals(false, viewModel.impactTest.value?.isFull, "Unknown is not full")
    }

    @Test
    fun withoutASensorThereIsNoImpactTest() {
        impactSensor = null
        settingsTest { assertNull(viewModel.impactTest.value) }
    }

    @Test
    fun coolModeSaysWhatItCanDoWithThisCamera() = settingsTest {
        assertEquals(CoolUiState(CoolChoice.Automatic, lowRate = null, isLowRateKnown = false, logsTrips = false), state.cool)
        viewModel.refresh()
        assertEquals(CoolUiState(CoolChoice.Automatic, LowPictureRate(15), isLowRateKnown = true, logsTrips = false), state.cool)
        viewModel.selectCoolChoice(CoolChoice.Off)
        assertEquals(CoolChoice.Off, settings.settings.value.coolChoice)
        capabilities.lowRateOfBoth = null
        viewModel.refresh()
        viewModel.selectCameraMode(CameraMode.FrontAndRear)
        assertEquals(CoolUiState(CoolChoice.Off, lowRate = null, isLowRateKnown = true, logsTrips = false), state.cool)
        fun text(rate: LowPictureRate?) = Strings.coolChoiceDescription(CoolChoice.Automatic, rate, isRateKnown = true)
        assertTrue(text(null).startsWith("Your camera can only record with 30"))
        assertTrue(text(LowPictureRate(15, RateObstacle.DoesNotWork)).startsWith("The camera did not work with 15"))
        listOf(LowPictureRate(15), LowPictureRate(15, RateObstacle.SlowStart)).forEach {
            assertTrue(text(it).startsWith("A recording that begins on a hot phone uses 15"))
        }
    }

    @Test
    fun theTripLogIsOffAndIsExplainedBeforeAnythingIsAsked() = settingsTest {
        tripLog(isOn = false)
        viewModel.setLogTrips(true)
        assertTrue(state.tripLog.isExplained)
        assertFalse(state.tripLog.isOn)
        viewModel.cancelLogTrips()
        tripLog(isOn = false)
        assertTrue(permissions.requests.isEmpty())
    }

    @Test
    fun agreeingAsksForTheLocationAndTurnsTheLogOn() = settingsTest {
        permissions.answer = permissions(location = Granted)
        viewModel.setLogTrips(true)
        viewModel.confirmLogTrips()
        assertEquals(listOf(setOf(AppPermission.Location)), permissions.requests)
        tripLog(isOn = true)
        assertTrue(settings.settings.value.logTrips)
        viewModel.setLogTrips(false)
        tripLog(isOn = false)
        viewModel.setLogTrips(true)
        viewModel.confirmLogTrips()
        assertEquals(1, permissions.requests.size, "Allowed already")
        tripLog(isOn = true)
    }

    @Test
    fun aRefusalKeepsTheLogOffAndCanBeReconsidered() = settingsTest {
        viewModel.setLogTrips(true)
        viewModel.confirmLogTrips()
        tripLog(isOn = false, TripLogProblem.Refused)
        permissions.answer = permissions(location = PermanentlyDenied)
        viewModel.allowLocation()
        assertEquals(0, permissions.settingsOpened)
        tripLog(isOn = false, TripLogProblem.Refused, needsPhoneSettings = true)
        viewModel.allowLocation()
        assertEquals(1, permissions.settingsOpened)
        viewModel.refresh()
        tripLog(isOn = false, TripLogProblem.Refused, needsPhoneSettings = true)
        viewModel.allowLocation()
        permissions.state = permissions(location = Granted)
        viewModel.refresh()
        tripLog(isOn = true)
    }

    @Test
    fun allowingTheLocationLaterTurnsNothingOnByItself() = settingsTest {
        permissions.state = permissions(location = Granted)
        viewModel.refresh()
        tripLog(isOn = false)
    }

    @Test
    fun theApproximateLocationIsAcceptedAndSaid() = settingsTest {
        permissions.answer = permissions(location = Granted, preciseLocation = Denied)
        viewModel.setLogTrips(true)
        viewModel.confirmLogTrips()
        tripLog(isOn = true, TripLogProblem.Approximate)
        permissions.answer = permissions(location = Granted, preciseLocation = PermanentlyDenied)
        viewModel.allowLocation()
        tripLog(isOn = true, TripLogProblem.Approximate, needsPhoneSettings = true)
        viewModel.allowLocation()
        assertEquals(1, permissions.settingsOpened)
        permissions.state = permissions(location = Granted)
        viewModel.refresh()
        tripLog(isOn = true)
    }

    @Test
    fun whatStopsTheLogLaterIsSaid() = settingsTest {
        settings.settings.value = AppSettings(logTrips = true)
        viewModel.refresh()
        tripLog(isOn = true, TripLogProblem.NotAllowed)
        permissions.state = permissions(location = Granted)
        location.isOn = false
        viewModel.refresh()
        tripLog(isOn = true, TripLogProblem.TurnedOff)
        location.isOn = true
        viewModel.refresh()
        tripLog(isOn = true)
    }

    @Test
    fun selectingAQualityStoresIt() = settingsTest {
        assertEquals(VideoQuality.High, state.qualities.single { it.isSelected }.quality)
        viewModel.selectQuality(VideoQuality.SpaceSaver)
        assertEquals(VideoQuality.SpaceSaver, settings.settings.value.videoQuality)
        assertEquals(VideoQuality.SpaceSaver, state.qualities.single { it.isSelected }.quality)
    }

    @Test
    fun unsupportedQualityIsMarked() = settingsTest {
        capabilities.supported = setOf(VideoQuality.Standard, VideoQuality.SpaceSaver)
        viewModel.refresh()
        assertEquals(
            listOf(VideoQuality.High),
            state.qualities.filter { it.support == QualitySupport.NotOnThisPhone }.map { it.quality },
        )
        assertEquals(VideoQuality.Standard, state.qualities.first().recordedAs)

        viewModel.selectCameraMode(CameraMode.FrontAndRear)
        capabilities.supportedByBoth = setOf(VideoQuality.Standard)
        viewModel.refresh()
        assertEquals(
            listOf(QualitySupport.NotOnThisPhone, QualitySupport.Supported, QualitySupport.NotWithBothCameras),
            state.qualities.map { it.support },
        )
    }

    @Test
    fun frontAndRearIsOfferedOnlyIfThePhoneSupportsIt() = settingsTest {
        assertEquals(null, state.cameras.supportsBoth)
        viewModel.refresh()
        assertEquals(true, state.cameras.supportsBoth)
        viewModel.selectCameraMode(CameraMode.FrontAndRear)
        viewModel.selectLayout(DualLayout.Split)
        assertEquals(CamerasUiState(CameraMode.FrontAndRear, DualLayout.Split, supportsBoth = true, LowPictureRate(15)), state.cameras)
        assertEquals(CameraMode.FrontAndRear, settings.settings.value.cameraMode)

        capabilities.supportsBoth = false
        viewModel.refresh()
        assertEquals(CamerasUiState(CameraMode.RearOnly, DualLayout.Split, supportsBoth = false, LowPictureRate(15)), state.cameras)
    }

    @Test
    fun fewerPicturesAreOfferedAsWhatTheCameraReallyDoes() = settingsTest {
        capabilities.lowRate = LowPictureRate(20)
        assertNull(state.pictureRate, "Not known yet")
        viewModel.refresh()
        assertEquals(PictureRateUiState(PictureRate.Normal, lowRate = LowPictureRate(20)), state.pictureRate)
        viewModel.selectPictureRate(PictureRate.Low)
        assertEquals(PictureRate.Low, settings.settings.value.pictureRate)
        assertEquals(PictureRateUiState(PictureRate.Low, lowRate = LowPictureRate(20)), state.pictureRate)
        assertEquals(listOf("30", "20"), PictureRate.entries.map { Strings.pictureRateName(it, lowRate = 20) })
    }

    @Test
    fun fewerPicturesAreHiddenWhereTheyAreNotPossible() = settingsTest {
        capabilities.lowRateOfBoth = null
        viewModel.refresh()
        viewModel.selectCameraMode(CameraMode.FrontAndRear)
        assertNull(state.pictureRate)
        viewModel.selectCameraMode(CameraMode.RearOnly)
        assertEquals(15, state.pictureRate?.lowRate?.perSecond)
        capabilities.lowRate = null
        viewModel.refresh()
        assertNull(state.pictureRate)
    }

    @Test
    fun bothCamerasOfferWhatBothCanDo() = settingsTest {
        capabilities.lowRateOfBoth = LowPictureRate(20)
        viewModel.refresh()
        assertEquals(15, state.pictureRate?.lowRate?.perSecond)
        assertEquals(LowPictureRate(20), state.cameras.lowRateOfBoth)
        viewModel.selectCameraMode(CameraMode.FrontAndRear)
        assertEquals(20, state.pictureRate?.lowRate?.perSecond)
        // A phone that cannot use both records with the rear one, and at its rate.
        capabilities.supportsBoth = false
        viewModel.refresh()
        assertEquals(15, state.pictureRate?.lowRate?.perSecond)
    }

    @Test
    fun theWideLensHasItsOwnRate() = settingsTest {
        capabilities.lowRateOfWideLens = null
        settings.settings.value = settings.settings.value.copy(zoom = Zoom.WideLens)
        viewModel.refresh()
        assertNull(state.pictureRate)
    }

    @Test
    fun aRateTheCameraDidNotWorkWithStaysVisibleAndCanBeChosenAnew() = settingsTest {
        for (obstacle in RateObstacle.entries) {
            viewModel.selectPictureRate(PictureRate.Low)
            capabilities.lowRate = LowPictureRate(15, obstacle)
            viewModel.refresh()
            assertEquals(PictureRateUiState(PictureRate.Low, LowPictureRate(15, obstacle)), state.pictureRate)
            viewModel.selectPictureRate(PictureRate.Normal)
            assertEquals(obstacle, state.pictureRate?.lowRate?.obstacle, "Only choosing the low rate tries it again")
            viewModel.selectPictureRate(PictureRate.Low)
            assertEquals(PictureRateUiState(PictureRate.Low, LowPictureRate(15)), state.pictureRate)
        }
        assertEquals(
            "The camera started too slowly with 15, so it uses 30 for now. When it starts next, Colmena tries 15 again.",
            Strings.rateObstacle(RateObstacle.SlowStart, 15),
        )
        assertEquals(
            "The camera did not work with 15, so Colmena uses 30. To try 15 again, choose it once more.",
            Strings.rateObstacle(RateObstacle.DoesNotWork, 15),
        )
    }

    @Test
    fun theHintAboutHeatNamesOnlyWhatCanBeChosen() {
        val withRate = "try \"Rear only\" first, then 20 pictures per second."
        for (rate in listOf(LowPictureRate(20), LowPictureRate(20, RateObstacle.SlowStart))) {
            assertTrue(Strings.dualCost(rate).endsWith(withRate))
        }
        for (rate in listOf(null, LowPictureRate(20, RateObstacle.DoesNotWork))) {
            assertTrue(Strings.dualCost(rate).endsWith("try \"Rear only\"."))
        }
    }

    @Test
    fun clipLengthIsShownAndSaved() = settingsTest {
        assertEquals(ClipLength.ThreeMinutes, state.clipLength)
        viewModel.selectClipLength(ClipLength.DoNotSplit)
        assertEquals(ClipLength.DoNotSplit, state.clipLength)
        assertEquals(ClipLength.DoNotSplit, settings.settings.value.clipLength)
        assertEquals(
            listOf("1 min", "3 min", "5 min", "10 min", "Do not split"),
            ClipLength.entries.map(Strings::clipLengthName),
        )
    }

    // Old videos

    private val twoDays = RetentionPeriod(2, RetentionUnit.Days)
    private val oldClip = recording("old", (TestTime - 3.days).toEpochMilliseconds(), sizeBytes = 5)

    private fun Harness.choose(unit: RetentionUnit?, count: String) =
        viewModel.chooseRetention(RetentionChoice(unit, count))

    @Test
    fun choosingAPeriodStoresNothingUntilItIsSaved() = settingsTest {
        assertEquals(RetentionChoice(null, ""), state.retention.choice)
        assertFalse(state.retention.canSave)
        choose(RetentionUnit.Days, "")
        assertFalse(state.retention.canSave)
        choose(RetentionUnit.Days, "0")
        assertFalse(state.retention.canSave)
        viewModel.saveRetention()
        choose(RetentionUnit.Days, "2")
        assertTrue(state.retention.canSave)
        assertNull(settings.settings.value.deleteAfter)

        viewModel.saveRetention()
        assertEquals(twoDays, settings.settings.value.deleteAfter)
        assertEquals(RetentionChoice(RetentionUnit.Days, "2"), state.retention.choice)
        assertFalse(state.retention.canSave)
        assertEquals(TestTime, cleanupStore.lastAgeCheck)
    }

    @Test
    fun nothingIsSavedOrDeletedBeforeTheAnswer() = settingsTest {
        repository.stored = listOf(oldClip)
        choose(RetentionUnit.Days, "2")
        viewModel.saveRetention()
        assertEquals(ExpiredVideos(twoDays, listOf("old"), sizeBytes = 5), state.retention.question)
        assertNull(settings.settings.value.deleteAfter)
        assertEquals(emptyList(), repository.deleted)

        viewModel.discardRetention()
        viewModel.confirmRetention()
        assertNull(state.retention.question)
        assertEquals(RetentionChoice(null, ""), state.retention.choice)
        assertNull(settings.settings.value.deleteAfter)
        assertEquals(emptyList(), repository.deleted)
    }

    /** Presses Save, leaves the page while the videos are still being listed, and lets that end. */
    private fun Harness.saveAndLeaveAtOnce() {
        repository.refreshGate = CompletableDeferred()
        choose(RetentionUnit.Days, "2")
        viewModel.saveRetention()
        viewModel.leaveRetention()
        assertNull(settings.settings.value.deleteAfter)
        repository.refreshGate?.complete(Unit)
    }

    @Test
    fun leavingAtOnceStillSavesWhatNeedsNoQuestion() = settingsTest {
        saveAndLeaveAtOnce()
        assertEquals(twoDays, settings.settings.value.deleteAfter)
        assertEquals(emptyList(), repository.deleted)
    }

    @Test
    fun leavingAtOnceSavesAndDeletesNothingThatNeedsAQuestion() = settingsTest {
        repository.stored = listOf(oldClip)
        saveAndLeaveAtOnce()
        assertNull(settings.settings.value.deleteAfter)
        assertNull(state.retention.question)
        assertEquals(RetentionChoice(null, ""), state.retention.choice)
        assertEquals(emptyList(), repository.deleted)
    }

    @Test
    fun returningInTimeStillBringsTheQuestion() = settingsTest {
        repository.stored = listOf(oldClip)
        repository.refreshGate = CompletableDeferred()
        choose(RetentionUnit.Days, "2")
        viewModel.saveRetention()
        viewModel.leaveRetention()
        viewModel.refresh()
        repository.refreshGate?.complete(Unit)
        assertEquals(listOf("old"), state.retention.question?.ids)
        assertNull(settings.settings.value.deleteAfter)
        assertEquals(emptyList(), repository.deleted)
    }

    @Test
    fun leavingDropsAnOpenQuestionAndAnUnsavedChoice() = settingsTest {
        repository.stored = listOf(oldClip)
        choose(RetentionUnit.Days, "2")
        viewModel.saveRetention()
        viewModel.leaveRetention()
        assertNull(state.retention.question)
        choose(RetentionUnit.Days, "3")
        viewModel.leaveRetention()
        assertEquals(RetentionChoice(null, ""), state.retention.choice)
        assertNull(settings.settings.value.deleteAfter)
        assertEquals(emptyList(), repository.deleted)
    }

    @Test
    fun agreeingSavesAndDeletes() = settingsTest {
        repository.stored = listOf(oldClip, oldClip.copy(id = "stuck"))
        repository.undeletable += "stuck"
        choose(RetentionUnit.Days, "2")
        viewModel.saveRetention()
        viewModel.confirmRetention()
        assertEquals(twoDays, settings.settings.value.deleteAfter)
        assertEquals(listOf("old"), repository.deleted)
        assertEquals(1, state.retention.failedDeletions)
        assertNull(state.retention.question)
    }

    @Test
    fun neverIsSavedWithoutAQuestion() = settingsTest {
        settings.settings.value = settings.settings.value.copy(deleteAfter = twoDays)
        repository.stored = listOf(oldClip)
        assertEquals(RetentionChoice(RetentionUnit.Days, "2"), state.retention.choice)
        choose(null, "2")
        viewModel.saveRetention()
        assertNull(settings.settings.value.deleteAfter)
        assertEquals(emptyList(), repository.deleted)
    }

    @Test
    fun aPeriodIsNotSavedWhileTheVideosAreUnknown() = settingsTest {
        repository.refreshError = IllegalStateException("no storage")
        choose(RetentionUnit.Days, "2")
        viewModel.saveRetention()
        assertTrue(state.retention.storageUnavailable)
        assertNull(settings.settings.value.deleteAfter)
    }

    @Test
    fun choosingWhatHappensWhenFullStoresItAndAnswersTheNews() = settingsTest {
        cleanupStore.spaceNews = SpaceNews.Unanswered
        assertEquals(WhenFull.DeleteOldest, state.whenFull)
        viewModel.selectWhenFull(WhenFull.StopRecording)
        assertEquals(WhenFull.StopRecording, state.whenFull)
        assertEquals(SpaceNews.Answered, cleanupStore.spaceNews)
    }

    @Test
    fun spaceTexts() {
        fun saved(reason: StopReason, deleted: Int, onlyKept: Boolean = false) =
            Strings.notice(Notice.Saved(reason, SpaceReport(deleted, obstacle = SpaceObstacle.OnlyKeptLeft.takeIf { onlyKept })))
        val full = "Storage is full, and only kept videos are left."
        assertEquals("Video saved", saved(StopReason.User, 0))
        assertEquals("Video saved. The oldest clip was deleted to make room.", saved(StopReason.User, 1))
        assertEquals("Video saved. 3 of the oldest clips were deleted to make room.", saved(StopReason.User, 3))
        assertEquals("$full Recording stopped and saved.", saved(StopReason.LowStorage, 0, onlyKept = true))
        assertEquals("Storage is almost full. Recording stopped and saved.", saved(StopReason.LowStorage, 0))
        fun ownTrip(deleted: Int) = Strings.notice(Notice.StartCancelled(SpaceReport(deleted, includesThisTrip = true)))
        assertEquals("The beginning of this trip was deleted to make room.", ownTrip(1))
        assertEquals(
            "5 of the oldest clips were deleted to make room, including the beginning of this trip.",
            ownTrip(5),
        )
        val cannotStart = Notice.StorageLowCannotStart(SpaceReport(obstacle = SpaceObstacle.OnlyKeptLeft))
        assertEquals("$full Delete some to record.", Strings.notice(cannotStart))
        assertEquals(
            "Storage is full, and deleting old videos would not free enough space. Free up space to record.",
            Strings.notice(Notice.StorageLowCannotStart(SpaceReport(obstacle = SpaceObstacle.TooLittleToGain))),
        )
        assertEquals(
            "2 of the oldest clips were deleted to make room.",
            Strings.notice(Notice.StartCancelled(SpaceReport(deletedClips = 2))),
        )
        assertEquals(
            "Not enough free space. Delete some videos to record.",
            Strings.notice(Notice.StorageLowCannotStart()),
        )
    }

    @Test
    fun retentionTexts() {
        val twoWeeks = RetentionPeriod(2, RetentionUnit.Weeks)
        val month = RetentionPeriod(1, RetentionUnit.Months)
        assertEquals("Delete 12 clips now?", Strings.deleteNow(12))
        assertEquals("They are older than 2 weeks (3.4 GB). Kept clips stay.", Strings.deleteNowDetails(12, twoWeeks, "3.4 GB"))
        assertEquals("It is older than 1 month (5 MB). Kept clips stay.", Strings.deleteNowDetails(1, month, "5 MB"))
        assertEquals("12 clips are older than 2 weeks. Delete them?", Strings.askAboutAge(12, twoWeeks))
        assertEquals("1 clip is older than 1 month. Delete it?", Strings.askAboutAge(1, month))
    }

    @Test
    fun qualitiesBelongToTheChosenCameras() = settingsTest {
        capabilities.supportedByBoth = setOf(VideoQuality.Standard)
        viewModel.refresh()
        assertTrue(state.qualities.all { it.support == QualitySupport.Supported && it.recordedAs == it.quality })
        viewModel.selectCameraMode(CameraMode.FrontAndRear)
        assertEquals(
            listOf(QualitySupport.NotWithBothCameras, QualitySupport.Supported, QualitySupport.NotWithBothCameras),
            state.qualities.map { it.support },
        )
        assertEquals(List(3) { VideoQuality.Standard }, state.qualities.map { it.recordedAs })
        assertEquals(VideoQuality.High, state.qualities.single { it.isSelected }.quality)
        viewModel.selectCameraMode(CameraMode.RearOnly)
        assertTrue(state.qualities.all { it.support == QualitySupport.Supported })
    }

    @Test
    fun roomLeavesTheReserveFree() = settingsTest {
        assertEquals(listOf(null, null, null), state.qualities.map { it.roomMs })
        repository.free = 1_000_000_000 + 2 * VideoQuality.High.bytesPerHour
        viewModel.refresh()
        val room = state.qualities.associate { it.quality to it.roomMs }
        assertEquals(2 * 3_600_000L, room[VideoQuality.High])
        assertTrue(room.getValue(VideoQuality.SpaceSaver)!! > room.getValue(VideoQuality.Standard)!!)

        repository.free = 10
        viewModel.refresh()
        assertEquals(listOf<Long?>(0, 0, 0), state.qualities.map { it.roomMs })

        repository.free = null
        viewModel.refresh()
        assertEquals(listOf(null, null, null), state.qualities.map { it.roomMs })
    }

    @Test
    fun notesThatAChangeAppliesToTheNextRecording() = settingsTest {
        session.setCameraWanted(true)
        settle()
        assertFalse(state.appliesToNextRecording)
        session.start(canRecordSound = true)
        settle()
        assertTrue(state.appliesToNextRecording)
        session.stop()
        settle()
        assertFalse(state.appliesToNextRecording)
    }

    @Test
    fun soundCanBeChanged() = settingsTest {
        assertEquals(SoundUiState(isOn = true, isMicrophoneAllowed = true, appliesToNextRecording = false), state.sound)
        viewModel.setSound(false)
        assertFalse(state.sound.isOn)

        session.setCameraWanted(true)
        settle()
        session.start(canRecordSound = true)
        settle()
        assertFalse(state.sound.appliesToNextRecording)
        viewModel.setSound(true)
        settle()
        assertEquals(SoundUiState(isOn = true, isMicrophoneAllowed = true, appliesToNextRecording = true), state.sound)
        session.stop()
        settle()
        assertFalse(state.sound.appliesToNextRecording)
    }

    @Test
    fun soundStaysOffIfTheMicrophoneIsRefused() = settingsTest {
        permissions.state = permissions(microphone = Denied)
        permissions.answer = permissions(microphone = Denied)
        viewModel.setSound(false)
        viewModel.setSound(true)
        assertEquals(SoundUiState(isOn = false, isMicrophoneAllowed = false, appliesToNextRecording = false), state.sound)
    }

    @Test
    fun notificationSectionAppearsOnlyWhenTheyAreOff() = settingsTest {
        assertFalse(state.notificationsOff)
        permissions.state = permissions(notifications = Denied)
        viewModel.refresh()
        assertTrue(state.notificationsOff)

        permissions.answer = permissions(notifications = PermanentlyDenied)
        viewModel.turnOnNotifications()
        assertEquals(listOf(setOf(AppPermission.Notifications)), permissions.requests)
        assertTrue(state.notificationsOff)
        assertEquals(0, permissions.settingsOpened)

        viewModel.turnOnNotifications()
        assertEquals(1, permissions.requests.size)
        assertEquals(1, permissions.settingsOpened)

        permissions.state = permissions(notifications = Granted)
        viewModel.refresh()
        assertFalse(state.notificationsOff)
    }

    @Test
    fun batteryAndHeatAreLoggedOnlyOnRequestAndWithoutAnyPermission() = settingsTest {
        assertFalse(state.logsPhone)
        viewModel.setLogPhone(true)
        assertTrue(state.logsPhone)
        assertTrue(settings.settings.value.logPhone)
        assertTrue(permissions.requests.isEmpty())
        viewModel.setLogPhone(false)
        assertFalse(state.logsPhone)
    }

    @Test
    fun theSentenceAboutWhereTheLogsStayCanBeAnother() {
        assertEquals(
            "Saves where you drive and how fast while you record. Stays on this phone. Uses more battery.",
            Strings.logTripsText(note = null),
        )
        assertEquals(
            "While you record, Colmena saves where the phone is, when, and how fast it moves. The log stays on this " +
                "phone until you delete it or the last video of its trip is gone. Android will ask you to allow the " +
                "location; choose the precise one to get a route.",
            Strings.logTripsDetails(note = null),
        )
        assertEquals(
            "Saves where you drive and how fast while you record. A note. Uses more battery.",
            Strings.logTripsText("A note."),
        )
        assertEquals(
            "While you record, Colmena saves where the phone is, when, and how fast it moves. A note. Android will ask " +
                "you to allow the location; choose the precise one to get a route.",
            Strings.logTripsDetails("A note."),
        )
        for (text in listOf(Strings::logPhoneText, Strings::impactTestCost)) {
            assertContains(text(null), "No location. Stays on this phone.")
            assertContains(text("A note."), "No location. A note.")
            assertFalse("Stays on" in text("A note."))
        }
    }
}
