package dev.dashcam.poc.presentation

import dev.dashcam.poc.domain.BatteryUse
import dev.dashcam.poc.domain.CameraMode
import dev.dashcam.poc.domain.CameraProblem
import dev.dashcam.poc.domain.ClipLength
import dev.dashcam.poc.domain.CoolChoice
import dev.dashcam.poc.domain.CoolLevel
import dev.dashcam.poc.domain.CoolRate
import dev.dashcam.poc.domain.DualLayout
import dev.dashcam.poc.domain.HeatStatus
import dev.dashcam.poc.domain.ImpactFigures
import dev.dashcam.poc.domain.ImpactTotals
import dev.dashcam.poc.domain.LowPictureRate
import dev.dashcam.poc.domain.MomentCause
import dev.dashcam.poc.domain.MomentState
import dev.dashcam.poc.domain.Notice
import dev.dashcam.poc.domain.PictureRate
import dev.dashcam.poc.domain.RateObstacle
import dev.dashcam.poc.domain.Restart
import dev.dashcam.poc.domain.RetentionPeriod
import dev.dashcam.poc.domain.RetentionUnit
import dev.dashcam.poc.domain.SessionState
import dev.dashcam.poc.domain.Sound
import dev.dashcam.poc.domain.SpaceObstacle
import dev.dashcam.poc.domain.SpaceReport
import dev.dashcam.poc.domain.StopReason
import dev.dashcam.poc.domain.TripLogState
import dev.dashcam.poc.domain.VideoQuality
import dev.dashcam.poc.domain.WhenFull
import dev.dashcam.poc.presentation.gallery.LogFailure
import dev.dashcam.poc.presentation.record.RecordHint
import dev.dashcam.poc.presentation.settings.TripLogProblem
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Of the computer: 2 can come out as slightly more than that. */
private const val ROUNDING_ERROR = 0.000_001

object Strings {
    const val START_RECORDING = "Start recording"
    const val STOP_RECORDING = "Stop recording"
    const val GALLERY = "Gallery"
    const val STARTING_CAMERA = "Starting camera..."
    const val SAVING = "Saving..."
    const val NO_SOUND = "No sound: microphone not available"
    const val SOUND_OFF = "Sound off"
    const val SOUND_FROM_NEXT = "Sound will be on from the next recording."
    const val RECORD_SOUND = "Record sound"
    const val ON_WITHOUT_ACCESS = "On, but the microphone is not allowed"
    const val TRY_AGAIN = "Try again"
    const val FRONT_CAMERA_OFF = "Front camera off, because the phone was very hot"
    const val STARTING_WITH_CAMERA = "Starts when the camera is ready"
    const val KEEP_APP_OPEN = "Keep this app open to record"

    const val WIDE = "Wide"
    const val WIDE_LENS = "Wide lens"
    const val LENS_LOCKED = "Stop recording to change lens"

    const val PERMISSION_TITLE = "Camera access needed"
    const val PERMISSION_TEXT =
        "Colmena uses the camera to record and the microphone for sound. " +
            "Notifications show when a recording is running and let you stop it."
    const val PERMISSION_NOTE = "Videos stay on this phone."
    const val PERMISSION_DENIED_TITLE = "Camera access is turned off"
    const val ALLOW_ACCESS = "Allow access"
    const val OPEN_SETTINGS = "Open settings"

    const val BACK = "Back"
    const val VIDEOS = "Videos"
    const val LOADING = "Loading..."
    const val EMPTY_TITLE = "No videos yet"
    const val EMPTY_TEXT = "Videos you record will appear here"
    const val RECORD = "Record"
    const val DAMAGED = "Can't be played"
    const val PLAYBACK_FAILED = "This video can't be played"
    const val STORAGE_UNAVAILABLE = "Phone storage is not available."

    const val VIDEO_MISSING = "Your last video is safe but not in this list yet. Tap to try again."

    const val DELETE = "Delete"
    const val CANCEL = "Cancel"
    const val DELETE_TITLE = "Delete this video?"
    const val DELETE_KEPT_TITLE = "This clip is kept. Delete it anyway?"
    const val DELETE_TRIP = "Delete trip"
    const val DELETE_TRIP_TITLE = "Delete this trip?"
    const val KEEP = "Keep"
    const val KEPT = "Kept"
    const val KEEP_FAILED = "Couldn't change this. Try again."
    const val RELEASE = "Stop keeping"
    const val RELEASE_TITLE = "Stop keeping this clip?"
    const val RECORDING_NOW = "Recording now"

    const val SETTINGS = "Settings"
    const val VIDEO_QUALITY = "Video quality"
    const val APPLIES_TO_NEXT = "Applies to your next recording"
    const val QUALITY_UNAVAILABLE = "Not available on this phone"
    const val QUALITY_NOT_WITH_BOTH = "Not available with both cameras"
    const val CAMERAS = "Cameras"
    const val DUAL_UNAVAILABLE = "This phone cannot use both cameras at the same time."
    const val DUAL_LAYOUT = "Layout"
    const val USE_REAR_ONLY = "Use rear camera only"
    const val SOUND = "Sound"
    const val RECORD_SOUND_TEXT = "Can be changed at any time, also while recording."
    const val MICROPHONE_NOT_ALLOWED = "Colmena may not use the microphone, so videos have no sound."
    const val TRIP_LOG = "Trip log"
    const val LOG_TRIPS = "Log trips"
    const val LOG_TRIPS_TITLE = "Log your trips?"
    const val ALLOW_PRECISE = "Allow precise location"
    const val DISTANCE = "Distance"
    const val DURATION = "Duration"
    const val AVERAGE_SPEED = "Average"
    const val TOP_SPEED = "Top speed"
    const val START = "Start"
    const val END = "End"
    const val ROUTE = "Route of this trip"
    const val NO_ROUTE = "No route: the phone did not move, or its position was not precise enough."
    const val LOG_HAS_GAPS = "There were gaps without a position. They are not part of the distance."
    const val LOG_IS_RUNNING = "You can share or delete the log when the recording has ended."
    const val SHARE = "Share"
    const val SHARE_LOG = "Share trip log"
    const val SHARE_LOG_TITLE = "Share this trip log?"
    const val SHARE_LOG_DETAILS =
        "The file shows where you drove, when and how fast, also places like your home. Whoever gets it can see that."
    const val DELETE_LOG = "Delete trip log"
    const val DELETE_LOG_TITLE = "Delete this trip log?"
    const val DELETE_LOG_DETAILS = "The videos stay. This can't be undone."
    const val PHONE_LOG = "Battery and heat"
    const val LOG_PHONE = "Log battery and heat"
    private const val STAYS_HERE = "Stays on this phone."

    /** [note] is what to say instead of that it stays on this phone, if anything. So it is for the other logs. */
    fun logPhoneText(note: String?) =
        "For trying the app out. While you record, saves about twice a minute how battery, charger, temperature and " +
            "free space are, how bright the screen is, whether screen and sound are on and Colmena is on the screen, " +
            "how the clips are recorded, and whether the impact test is on. Also your phone model and the recording " +
            "settings. No location. ${note ?: STAYS_HERE}"
    const val BATTERY = "Battery"
    const val BATTERY_USE = "Battery use"
    const val TEMPERATURE = "Battery temperature"
    const val HIGHEST_TEMPERATURE = "Highest temperature"
    const val AVERAGE_TEMPERATURE = "Average temperature"
    const val HEAT_WARNINGS = "Heat warning"
    const val LONGEST_GAP = "Longest gap between clips"
    const val IN_FRONT = "Colmena on the screen"
    const val BEHIND = "Colmena in the background"
    const val PICTURES_PER_SECOND = "Pictures per second"
    const val COOL_MODE = "Cool mode"
    const val COOL_BOTH_CAMERAS =
        "If the phone stays very hot, a recording with both cameras goes on with only the rear one. A few seconds are " +
            "missing then."
    const val COOL_LOCATION = "On a warm phone, the trip log takes your position every 5 seconds instead of every second."
    const val DARK_SCREEN = "Dark screen"
    const val DARKEN_SCREEN = "Go dark by itself"
    const val TAP_TO_LIGHT_UP = "Tap to bring everything back"
    const val LIGHT_UP = "Bring everything back"
    const val WAS_CHARGING = "The phone was charging, so this trip tells nothing about battery use."
    const val TOO_SHORT_FOR_BATTERY_USE =
        "Battery use per hour is shown from 30 minutes on. Android tells the level in whole percent only, which is " +
            "too coarse for a shorter trip."
    const val BATTERY_LEVEL_ROSE =
        "The battery level rose without a charger, because the phone corrected it. So this trip does not tell how " +
            "much battery was used."
    const val PHONE_LOG_ENDS_EARLY =
        "This log ends early: it was turned off, or the app was closed during the recording."
    const val PHONE_LOG_IS_ABOUT_THE_PHONE =
        "Battery use is that of the whole phone, with the screen and other apps. Android does not tell what Colmena " +
            "uses. The temperature is that of the battery."
    const val SHARE_PHONE_LOG = "Share battery log"
    const val SHARE_PHONE_LOG_TITLE = "Share this battery log?"
    const val SHARE_PHONE_LOG_DETAILS =
        "The file shows your phone model, the versions of Android and Colmena, when you recorded and with which " +
            "settings, when the screen, the charger, the sound, the trip log and the impact test were on, when Colmena was on " +
            "the screen, and how battery, temperature, brightness, free space and the clips did. No location, picture or " +
            "sound."
    const val DELETE_PHONE_LOG = "Delete battery log"
    const val DELETE_PHONE_LOG_TITLE = "Delete this battery log?"
    const val IMPACT_TEST = "Impact test"
    const val TEST_IMPACTS = "Test for impacts"
    const val TEST_IMPACTS_TITLE = "Turn on the impact test?"
    const val IMPACT_TEST_TEXT =
        "For trying the app out. While you record, Colmena notes when it would have taken a jolt for a hard impact, and " +
            "how strong the jolt was."

    /** In bold. */
    const val IMPACT_TEST_ONLY =
        "This is only a test. It does not call for help, tells nobody, shows no alarm and protects no video."
    val IMPACT_TEST_LIMITS get() =
        "It misses impacts, also hard ones, and it notes harmless jolts. In an emergency, call the emergency number " +
            "yourself. To protect a video, use \"$SAVE_MOMENT\"."
    fun impactTestCost(note: String?) =
        "No location. ${note ?: STAYS_HERE} Uses more battery; how much has not been measured yet."
    const val IMPACT_LOGS_FULL =
        "The logs of this test have reached 20 MB. New jolts are still noted, but without their course. To make room, " +
            "delete some of these logs on the pages of your trips."
    const val COUNT_AGAIN = "Start counting again"
    const val COUNT_AGAIN_TITLE = "Start counting again?"
    const val COUNT_AGAIN_DETAILS = "The hours and the number begin at zero. The logs of your trips stay."
    const val IMPACTS_WERE_TESTED = "The impact test was on. It uses battery too."
    const val WOULD_HAVE_REACTED = "Would have reacted"
    const val LISTENED = "Listened"
    const val SENSOR_FAILED = "The sensor could not be used, at least for a part of this trip."
    const val IMPACT_LOG_ONLY = "Only a test. It called no help, and this test protected no video."
    const val SHARE_IMPACT_LOG = "Share impact test"
    const val SHARE_IMPACT_LOG_TITLE = "Share this impact test?"
    const val SHARE_IMPACT_LOG_DETAILS =
        "The file shows your phone model, the maker and the name of its sensor, the versions of Android and Colmena, " +
            "when you recorded, how long the test listened and how the phone was shaken. No location, picture or sound."
    const val DELETE_IMPACT_LOG = "Delete impact test"
    const val DELETE_IMPACT_LOG_TITLE = "Delete this impact test?"
    const val CLIP_LENGTH = "Clip length"
    const val CLIP_LENGTH_TEXT = "Long recordings are saved as several files, without gaps."
    const val DELETE_OLD = "Delete old videos"
    const val DELETE_OLD_TEXT = "Checked when you open the app and while recording. Kept videos are never deleted."
    const val WHEN_FULL = "When storage is full"
    const val SPACE_NEWS = "New: when storage runs low, the oldest videos are deleted. " +
        "Keep the ones you need, or change this in Settings."
    const val HALF_IS_KEPT = "Kept videos use half of the space. They are never deleted by themselves, and when only " +
        "kept videos are left, recording stops."
    const val OK = "OK"
    private const val ONLY_KEPT_LEFT = "Storage is full, and only kept videos are left."
    const val NEVER = "Never"
    const val DELETE_AFTER = "Older than"
    const val SAVE = "Save"
    const val NOT_NOW = "Not now"
    const val NOTIFICATION_SECTION = "Recording notification"
    const val NOTIFICATION_TEXT = "Turn on to save moments and stop a recording while another app is open"
    const val TURN_ON = "Turn on"

    const val RECORDING = "Recording"
    private const val RECORDING_SOUND_OFF = "Recording, sound off"
    private const val RECORDING_WITHOUT_SOUND = "Recording without sound: microphone not available"
    const val STOP = "Stop"
    const val SAVE_MOMENT = "Save moment"
    const val MOMENTS = "Saved moments"
    const val MOMENT_NOT_READY = "Can be played when its clip is saved"
    const val MOMENT_GONE = "Its videos are deleted"
    const val MOMENT_NOT_PLAYABLE = "Cannot be played"
    const val ONE_FILE_TITLE = "Keep the whole recording?"
    const val ONE_FILE_TEXT = "This recording is not split, so saving a moment keeps all of it. Kept videos are " +
        "never deleted by themselves. With shorter clips, only those around the moment are kept."
    const val DO_NOT_KEEP = "Do not keep"
    const val ONE_FILE_NEWS = "Saving a moment has kept a whole recording, because it was not split. Kept videos are " +
        "never deleted by themselves. With shorter clips, only those around the moment are kept."
    const val RECORDING_CHANNEL = "Recording"
    const val ALERT_CHANNEL = "Recording problems"

    fun hint(hint: RecordHint) = when (hint) {
        RecordHint.LensLocked -> LENS_LOCKED
        RecordHint.SoundFromNext -> SOUND_FROM_NEXT
    }

    /** Null while there is nothing to tell. */
    fun tripLogState(state: TripLogState) = when (state) {
        TripLogState.Off -> null
        TripLogState.Logging -> "Logging trip"
        TripLogState.Searching -> "Trip log: looking for a signal"
        TripLogState.Approximate -> "Trip log: only the approximate location"
        TripLogState.TurnedOff -> "Trip log: location is turned off"
        TripLogState.NotAllowed -> "Trip log: location is not allowed"
        TripLogState.Unavailable -> "Trip log: not available"
    }

    fun logTripsText(note: String?) =
        "Saves where you drive and how fast while you record. ${note ?: STAYS_HERE} Uses more battery."

    fun logTripsDetails(note: String?): String {
        val whereItStays =
            note ?: "The log stays on this phone until you delete it or the last video of its trip is gone."
        return "While you record, Colmena saves where the phone is, when, and how fast it moves. $whereItStays " +
            "Android will ask you to allow the location; choose the precise one to get a route."
    }

    fun tripLogProblem(problem: TripLogProblem) = when (problem) {
        TripLogProblem.Refused -> "Not turned on, because Colmena may not use the location."
        TripLogProblem.NotAllowed -> "Colmena may not use the location, so nothing is logged."
        TripLogProblem.Approximate ->
            "Only the approximate location is allowed, so there is no route, distance or speed."
        TripLogProblem.TurnedOff -> "The location of this phone is turned off, so nothing is logged."
    }

    fun logFailure(failure: LogFailure) = when (failure) {
        LogFailure.Unreadable -> "This log can't be read."
        LogFailure.Share -> "Couldn't share the log. Try again."
        LogFailure.Delete -> "Couldn't delete the log. Try again."
    }

    /** Null if no log goes. */
    fun logsGoToo(tripLog: Boolean, phoneLog: Boolean, impactLog: Boolean): String? {
        val logs = listOfNotNull(
            "the trip log".takeIf { tripLog },
            "the battery log".takeIf { phoneLog },
            "the impact test".takeIf { impactLog },
        )
        if (logs.isEmpty()) return null
        val names = (listOf(logs.dropLast(1).joinToString(", ")).filter { it.isNotEmpty() } + logs.last()).joinToString(" and ")
        return "${names.replaceFirstChar { it.uppercase() }} ${if (logs.size == 1) "is" else "are"} deleted too."
    }

    fun times(count: Int) = if (count == 1) "Once" else "$count times"

    /** For example "10:32:07: 11.3 g, speed changed by 20 km/h". */
    fun reaction(time: String, figures: ImpactFigures): String {
        val tenths = (figures.highest * 10).roundToInt()
        return "$time: ${tenths / 10}.${tenths % 10} g, speed changed by ${figures.changeOfSpeed.roundToInt()} km/h"
    }

    fun moreReactions(count: Int) = "And $count more, which are in the file."

    fun fromTo(from: String, to: String) = "$from to $to"

    /** In whole percent, with a margin that makes up for it. */
    fun percentPerHour(use: BatteryUse.PerHour): String {
        val percent = use.percent.roundToInt()
        val margin = ceil(use.margin + abs(use.percent - percent) - ROUNDING_ERROR).toInt()
        return "$percent ± $margin % per hour"
    }

    fun milliseconds(ms: Long) = "$ms ms"

    fun normalGap(picturesPerSecond: Double) =
        "A gap of about ${(1_000 / picturesPerSecond).roundToInt()} ms is normal: the time from one picture to the next."

    fun heatStatus(status: HeatStatus) = when (status) {
        HeatStatus.None -> "None"
        HeatStatus.Light -> "Light"
        HeatStatus.Moderate -> "Moderate"
        HeatStatus.Severe -> "Severe"
        HeatStatus.Critical -> "Critical"
        HeatStatus.Emergency -> "Emergency"
        HeatStatus.Shutdown -> "Shutdown"
    }

    fun chart(title: String, from: Int, to: Int) = "$title over time, from $from to $to"

    fun zoomLabel(ratio: String) = "${ratio}x"

    fun zoomDescription(ratio: String) = "Zoom $ratio times"

    /** Null if there is nothing to tell. */
    fun soundProblem(sound: Sound) = when (sound) {
        Sound.On -> null
        Sound.Muted, Sound.Off -> SOUND_OFF
        Sound.Unavailable -> NO_SOUND
    }

    fun recording(sound: Sound) = when (sound) {
        Sound.On -> RECORDING
        Sound.Muted, Sound.Off -> RECORDING_SOUND_OFF
        Sound.Unavailable -> RECORDING_WITHOUT_SOUND
    }

    /** Null if there is nothing to tell. [rate] is what is done about it. */
    fun heat(level: CoolLevel, rate: CoolRate?): String? {
        val pictures = rate?.let { "${it.perSecond} pictures per second" }
        val step = when {
            rate == null -> ""
            rate.isUsed -> ": $pictures"
            else -> ". The next recording uses $pictures"
        }
        // The rate cannot go back before the recording ends.
        val rest = "$pictures until this recording ends".takeIf { rate?.isUsed == true }
        return when (level) {
            CoolLevel.Normal -> rest?.let { "$it, because the phone was hot" }
            CoolLevel.Warm -> listOfNotNull("Phone is warm", rest).joinToString(". ")
            CoolLevel.Hot -> "Phone is hot$step"
            CoolLevel.VeryHot -> "Phone is very hot$step. If you can stop: out of the sun, unplug it, darker screen"
        }
    }

    /** What the notification says besides that it records. Null if there is nothing to tell. */
    fun recordingNotes(session: SessionState, heat: CoolLevel): String? =
        listOfNotNull(
            FRONT_CAMERA_OFF.takeIf { session.isFrontCameraOff },
            heat(heat, session.coolRate),
            session.notice?.takeIf { it == Notice.StartedAgain || it is Notice.BothCamerasAgain }?.let(::notice),
        )
            .joinToString("\n")
            .ifEmpty { null }

    fun momentCause(cause: MomentCause) = when (cause) {
        MomentCause.Button -> "Saved with the button"
    }

    fun moment(state: MomentState) = when (state) {
        MomentState.Saving -> "Saving moment"
        is MomentState.Saved -> "Moment saved, ${formatHourAndMinute(state.timeMs)}"
        MomentState.Incomplete -> "Moment is protected, but not everything could be saved yet"
    }

    fun startingAgain(restart: Restart) = when (restart) {
        Restart.NoPictures -> "Starting again"
        Restart.VeryHot -> "Going on with the rear camera"
    }

    fun recordingTime(time: String) = "Recording $time"

    fun qualityName(quality: VideoQuality) = when (quality) {
        VideoQuality.High -> "High"
        VideoQuality.Standard -> "Standard"
        VideoQuality.SpaceSaver -> "Space saver"
    }

    fun qualityDescription(quality: VideoQuality) = when (quality) {
        VideoQuality.High -> "${resolution(quality)}. Best for reading number plates"
        VideoQuality.Standard -> "${resolution(quality)}. Good detail, half the space"
        VideoQuality.SpaceSaver -> "${resolution(quality)}. Longest recording time"
    }

    fun recordsInstead(quality: VideoQuality) = "Records in ${resolution(quality)} instead"

    private fun resolution(quality: VideoQuality) = when (quality) {
        VideoQuality.High -> "1080p"
        VideoQuality.Standard -> "720p"
        VideoQuality.SpaceSaver -> "480p"
    }

    fun pictureRateName(rate: PictureRate, lowRate: Int) = when (rate) {
        PictureRate.Normal -> "30"
        PictureRate.Low -> "$lowRate"
    }

    fun rateObstacle(obstacle: RateObstacle, lowRate: Int) = when (obstacle) {
        RateObstacle.SlowStart ->
            "The camera started too slowly with $lowRate, so it uses 30 for now. When it starts next, Colmena tries " +
                "$lowRate again."
        RateObstacle.DoesNotWork ->
            "The camera did not work with $lowRate, so Colmena uses 30. To try $lowRate again, choose it once more."
    }

    fun pictureRateDescription(rate: PictureRate) = when (rate) {
        PictureRate.Normal -> "Best for fast things"
        PictureRate.Low -> "Keeps the phone cooler. Movement looks less smooth"
    }

    fun coolChoiceName(choice: CoolChoice) = when (choice) {
        CoolChoice.Automatic -> "Automatic"
        CoolChoice.Off -> "Off"
    }

    /** [lowRate] is null if the camera has no such rate, or if [isRateKnown] is false. */
    fun coolChoiceDescription(choice: CoolChoice, lowRate: LowPictureRate?, isRateKnown: Boolean) = when {
        choice == CoolChoice.Off -> "Colmena only tells you when the phone gets hot."
        isRateKnown && lowRate == null -> "Your camera can only record with 30 pictures per second, so nothing changes there."
        lowRate?.obstacle == RateObstacle.DoesNotWork ->
            "The camera did not work with ${lowRate.perSecond} pictures per second, so nothing changes there. To try " +
                "again, choose ${lowRate.perSecond} once above."
        else ->
            "A recording that begins on a hot phone uses ${lowRate?.perSecond ?: "fewer"} pictures per second. One that began with 30 keeps " +
                "them until it ends, however hot the phone gets, unless the front camera is left out."
    }

    /** [isEarlierWhenWarm] is part of cool mode. */
    fun darkenScreenText(isEarlierWhenWarm: Boolean): String {
        val whenWarm = if (isEarlierWhenWarm) ", on a warm phone after 10 seconds" else ""
        return "While you record with Colmena on the screen, the screen goes dark a minute after your last " +
            "touch$whenWarm. The moon button does it at once. A tap brings everything back. Turning the screen off " +
            "with the power button saves more. Recording goes on then, unless the record page asks you to keep the " +
            "app open."
    }

    /** For a screen reader. */
    fun darkScreen(time: String, warning: String?) = listOfNotNull("$DARK_SCREEN. Recording, $time", warning).joinToString(". ")

    fun clipLengthName(length: ClipLength) =
        length.duration?.let { "${it.inWholeMinutes} min" } ?: "Do not split"

    fun whenFullName(whenFull: WhenFull) = when (whenFull) {
        WhenFull.DeleteOldest -> "Delete the oldest videos"
        WhenFull.StopRecording -> "Stop recording"
    }

    fun whenFullText(whenFull: WhenFull) = when (whenFull) {
        WhenFull.DeleteOldest -> "Recording goes on. Kept videos are never deleted."
        WhenFull.StopRecording -> "Nothing is deleted. Recording stops and is saved."
    }

    fun unitName(unit: RetentionUnit) = when (unit) {
        RetentionUnit.Days -> "Days"
        RetentionUnit.Weeks -> "Weeks"
        RetentionUnit.Months -> "Months"
        RetentionUnit.Years -> "Years"
    }

    private fun period(period: RetentionPeriod): String {
        val unit = unitName(period.unit).lowercase()
        return if (period.count == 1) "1 ${unit.dropLast(1)}" else "${period.count} $unit"
    }

    fun deleteNow(count: Int) = "Delete ${clipCount(count)} now?"

    fun deleteNowDetails(count: Int, period: RetentionPeriod, size: String): String {
        val subject = if (count == 1) "It is" else "They are"
        return "$subject older than ${period(period)} ($size). Kept clips stay."
    }

    fun askAboutAge(count: Int, period: RetentionPeriod) =
        if (count == 1) "1 clip is older than ${period(period)}. Delete it?"
        else "$count clips are older than ${period(period)}. Delete them?"

    fun releaseDetails(period: RetentionPeriod) =
        "This clip is older than ${period(period)} and will be deleted soon."

    /** Names only what can be chosen: [lowRate] is what both cameras can do, if they can. */
    fun dualCost(lowRate: LowPictureRate?): String {
        val fewerPictures = if (lowRate == null || lowRate.obstacle == RateObstacle.DoesNotWork) {
            "."
        } else {
            " first, then ${lowRate.perSecond} pictures per second."
        }
        return "Experimental. Two cameras work at once, which makes the phone warmer and uses more battery. " +
            "If the phone gets too hot, try \"Rear only\"$fewerPictures"
    }

    fun cameraModeName(mode: CameraMode) = when (mode) {
        CameraMode.RearOnly -> "Rear only"
        CameraMode.FrontAndRear -> "Front and rear"
    }

    fun layoutName(layout: DualLayout) = when (layout) {
        DualLayout.Inset -> "Inset"
        DualLayout.Split -> "Split"
    }

    fun layoutDescription(layout: DualLayout) = when (layout) {
        DualLayout.Inset -> "Sharper road view, with the front camera in a corner"
        DualLayout.Split -> "Both pictures complete, but smaller"
    }

    fun sizePerHour(size: String) = "About $size per hour"

    fun impactTotals(totals: ImpactTotals): String {
        val listened = "Listened for ${formatApproximateDuration(totals.listenedMs)}."
        return when (totals.reactions) {
            0 -> "$listened It would not have reacted."
            1 -> "$listened It would have reacted once."
            else -> "$listened It would have reacted ${totals.reactions} times."
        }
    }

    fun roomFor(duration: String) = "Room for about $duration"

    fun deleteVideo(date: String) = "Delete video from $date"

    fun deleteTrip(date: String) = "Delete trip from $date"

    fun clipCount(count: Int) = if (count == 1) "1 clip" else "$count clips"

    fun deleteTripDetails(count: Int, keptCount: Int): String {
        val kept = if (keptCount == 1) " 1 kept clip stays." else " $keptCount kept clips stay."
        return "${clipCount(count)} will be deleted." + if (keptCount > 0) kept else ""
    }

    fun deletionsFailed(count: Int) =
        if (count == 1) "Couldn't delete the video." else "Couldn't delete $count clips."

    fun deleteDetails(date: String, duration: String?) =
        listOfNotNull(date, duration).joinToString(", ") + ". This can't be undone."

    fun cameraProblem(problem: CameraProblem) = when (problem) {
        CameraProblem.InUse -> "Another app is using the camera"
        CameraProblem.Disabled -> "The camera is turned off on this phone"
        CameraProblem.NoCamera -> "No back camera found"
        CameraProblem.FrontCamera -> "The front camera stopped working"
        CameraProblem.Timeout, CameraProblem.Unknown -> "The camera stopped working"
    }

    fun notice(notice: Notice): String = when (notice) {
        is Notice.Saved -> outcome(notice) + madeRoom(notice.space)
        is Notice.NotSaved -> outcome(notice) + madeRoom(notice.space)
        is Notice.SavedLater -> outcome(notice) + madeRoom(notice.space)
        is Notice.StorageLowCannotStart -> outcome(notice) + madeRoom(notice.space)
        is Notice.StorageUnavailable -> outcome(notice) + madeRoom(notice.space)
        Notice.StartedAgain, is Notice.FrontCameraOff, is Notice.BothCamerasAgain -> outcome(notice)
        is Notice.StartCancelled -> madeRoom(notice.space).trim()
    }

    private fun madeRoom(space: SpaceReport): String {
        val thisTrip = if (space.includesThisTrip) ", including the beginning of this trip" else ""
        return when (space.deletedClips) {
            0 -> ""
            1 ->
                if (space.includesThisTrip) " The beginning of this trip was deleted to make room."
                else " The oldest clip was deleted to make room."
            else -> " ${space.deletedClips} of the oldest clips were deleted to make room$thisTrip."
        }
    }

    private fun outcome(notice: Notice) = when (notice) {
        is Notice.Saved -> when (notice.reason) {
            StopReason.User -> if (notice.space.deletedClips == 0) "Video saved" else "Video saved."
            StopReason.Background -> "Recording stopped when you left the app. Video saved."
            StopReason.LowStorage ->
                if (notice.space.obstacle == SpaceObstacle.OnlyKeptLeft) "$ONLY_KEPT_LEFT Recording stopped and saved."
                else "Storage is almost full. Recording stopped and saved."
            StopReason.CameraLost, StopReason.Error -> "Recording stopped unexpectedly. Video saved."
        }
        is Notice.NotSaved -> "Recording stopped before any video was captured."
        is Notice.SavedLater -> "The video is safe but not in the gallery yet. Open Gallery to try again."
        is Notice.StorageLowCannotStart -> when (notice.space.obstacle) {
            SpaceObstacle.OnlyKeptLeft -> "$ONLY_KEPT_LEFT Delete some to record."
            SpaceObstacle.TooLittleToGain ->
                "Storage is full, and deleting old videos would not free enough space. Free up space to record."
            null -> "Not enough free space. Delete some videos to record."
        }
        is Notice.StorageUnavailable -> STORAGE_UNAVAILABLE
        Notice.StartedAgain ->
            "The camera delivered no pictures at first, so the recording began again with the usual number of " +
                "pictures per second. A few seconds are missing."
        is Notice.FrontCameraOff ->
            "Phone very hot: front camera off until this recording ends. " +
                missing(notice.missingSeconds)
        is Notice.BothCamerasAgain ->
            "Rear camera did not start alone: both record again. " + missing(notice.missingSeconds)
        is Notice.StartCancelled -> ""
    }

    private fun missing(seconds: Int) = if (seconds == 1) "1 second is missing." else "$seconds seconds are missing."
}
