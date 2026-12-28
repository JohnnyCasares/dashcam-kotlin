package dev.dashcam.poc.domain

import kotlinx.coroutines.flow.Flow

/** [key] is what gets stored; it must never change. */
enum class PowerSource(val key: String) {
    Battery("battery"),
    Mains("mains"),
    Usb("usb"),
    Wireless("wireless"),
    Other("other"),
}

/** How hot Android says the phone is, coolest first. [key] is what gets stored; it must never change. */
enum class HeatStatus(val key: String) {
    None("none"),
    Light("light"),
    Moderate("moderate"),
    Severe("severe"),
    Critical("critical"),
    Emergency("emergency"),
    Shutdown("shutdown"),
}

/** How the phone is at one moment. Null is what it does not tell. All of it is about the whole phone, not the app. */
data class PhoneFigures(
    val batteryPercent: Int? = null,
    /** As the phone tells it, like the current. How exact that is, unit and sign differ between phones. */
    val chargeMicroampereHours: Int? = null,
    val currentMicroamperes: Int? = null,
    val power: PowerSource? = null,
    val isCharging: Boolean? = null,
    /** Of the battery, in degrees Celsius. */
    val temperature: Float? = null,
    val heat: HeatStatus? = null,
    /** 1 is where [HeatStatus.Severe] begins. */
    val headroom: Float? = null,
    /** The exception: what the app's own process has used since it was started. */
    val appProcessorMs: Long? = null,
    val freeStorageBytes: Long? = null,
    val freeMemoryBytes: Long? = null,
    val isScreenOn: Boolean? = null,
    /** What the phone is set to, from 0 to 255. While [isBrightnessAutomatic] it can shine differently. */
    val brightness: Int? = null,
    val isBrightnessAutomatic: Boolean? = null,
)

/** What happens to the preview pictures of the camera. [key] is what gets stored; it must never change. */
enum class PreviewUse(val key: String) {
    Drawn("drawn"),

    /** The camera delivers them, but nobody looks. */
    Hidden("hidden"),
    Off("off"),
}

/** How the camera works at one moment. */
data class CameraFigures(
    val preview: PreviewUse? = null,
    /** Recorded since the start. Null if they are not counted, which is so for a recording that is not split. */
    val pictures: Int? = null,
    /** Null: the camera decides. */
    val wantedPicturesPerSecond: Int? = null,
)

data class PictureSize(val width: Int, val height: Int)

/** As the camera delivers them, before they are turned. Null is what is not known. */
data class StreamSizes(val video: PictureSize? = null, val preview: PictureSize? = null)

/** Measured from the pictures of one finished clip. */
data class ClipFigures(
    val tripId: Long,
    /** Counts from 1 in each trip. */
    val number: Int,
    /** Of the first picture, from the first one of the trip. */
    val startMs: Long,
    /** From the first picture to the last. */
    val lengthMs: Long,
    /** How long the same took by the phone's clock. */
    val clockMs: Long,
    /**
     * From the last picture of the clip before to the first of this one; null for the first clip. If another recording
     * began in between, it is measured by the phone's clock.
     */
    val gapBeforeMs: Long?,
    val pictures: Int,
    /**
     * How often it took more than 100 ms from one picture to the next. At 15 pictures per second a single missing
     * one is enough, at 30 it is not, so this can only be compared between recordings with the same rate.
     */
    val longPauses: Int,
    val longestPauseMs: Long,
)

/** Why a row was written. [key] is what gets stored; it must never change. */
enum class PhoneLogEvent(val key: String) {
    Start("start"),
    Regular("regular"),
    Clip("clip"),
    ScreenOn("screen_on"),
    ScreenOff("screen_off"),
    ChargerOn("charger_on"),
    ChargerOff("charger_off"),
    Heat("heat"),
    /** The app takes the phone to be hotter or cooler than before. */
    Cool("cool"),
    /** The phone was very hot, so from here on only the rear camera records. */
    RearOnly("rear_only"),
    AppFront("app_front"),
    AppBehind("app_behind"),
    Stop("stop"),
}

data class PhoneLogRow(
    /** In the time of the trip, which goes on evenly also when the phone's clock is changed. */
    val timeMs: Long,
    val event: PhoneLogEvent,
    /** What the recording says about its length. */
    val recordedMs: Long,
    val sound: Sound?,
    val logsTrip: Boolean,
    val phone: PhoneFigures,
    /** Only for [PhoneLogEvent.Clip]. */
    val clip: ClipFigures? = null,
    /** False also while the screen is off. Null in logs that are older than this. */
    val isAppInFront: Boolean? = null,
    val camera: CameraFigures = CameraFigures(),
    /** How often the phone was asked where it is. Null: not at all. */
    val locationIntervalMs: Long? = null,
    /** Null if the phone was not watched. */
    val cool: CoolState? = null,
    /** The impact test uses battery too. Null in logs that are older than this. */
    val testsImpacts: Boolean? = null,
)

/** What stays the same during a recording. */
data class RecordingSetup(
    val quality: VideoQuality,
    val cameraMode: CameraMode,
    val clipLength: ClipLength,
    val pictureRate: PictureRate,
    val coolChoice: CoolChoice = CoolChoice.Automatic,
) {
    constructor(settings: AppSettings) :
        this(settings.videoQuality, settings.cameraMode, settings.clipLength, settings.pictureRate, settings.coolChoice)
}

data class PhoneDescription(val model: String, val system: String, val appVersion: String)

/** The phone's own figures. */
interface PhoneMonitor {
    val description: PhoneDescription

    /** Now, in the time of this trip. */
    fun timeMs(tripId: Long): Long

    suspend fun read(): PhoneFigures

    /** The part of [read] that is about heat, for whoever needs it more often. Null if the phone does not answer. */
    suspend fun readHeat(): HeatReading?

    /** Where the phone's own limits are on the scale of the headroom. Empty if it does not say. */
    suspend fun headroomLimits(): Map<HeatStatus, Float>

    /** Screen, charger and heat, as they change, for as long as this is collected. */
    fun events(): Flow<PhoneLogEvent>
}

/** What the camera and the recording do. */
interface CameraMonitor {
    /** Every clip, once it is finished. Sent whether anybody listens or not. */
    val finishedClips: Flow<ClipFigures>

    /** Of the camera as it is open now. */
    val sizes: StreamSizes

    /** Call on the main thread. */
    fun read(): CameraFigures
}

/** At most one log per trip, stored on this phone only. */
interface PhoneLogStore : LogStore {
    /** Adds whole lines to the end of the log. [head] only begins a new one. Throws if that is impossible. */
    suspend fun append(tripId: Long, head: String, rows: String)

    /** Its whole lines. Null if there is none. Throws if it cannot be read. */
    suspend fun read(tripId: Long): String?
}

/** Hands a copy of a log to another app that the user chooses. */
interface PhoneLogSharing {
    /** Throws if the copy cannot be made or no app can be asked. */
    suspend fun share(tripId: Long, csv: String)

    /** Deletes the copies. */
    suspend fun clear()
}
