package dev.dashcam.poc.domain

/** What the recorder does with sound at this moment. */
enum class RecordedSound {
    On,
    Muted,

    /** The recording was started without sound, and none can be added later. */
    NoTrack,

    /** Another app has the microphone, or something does not work. */
    Failed,
}

/** What the user has to know about the sound of a recording. */
enum class Sound {
    On,

    /** Turned off by the user, and back as soon as they turn it on. */
    Muted,

    /** Turned off by the user, until the next recording. */
    Off,

    /** Missing although the user wants it. */
    Unavailable,
}

/** [wasWanted] is what the user had chosen when the recording started, [isWanted] what they choose now. */
fun soundOf(recorded: RecordedSound, wasWanted: Boolean, isWanted: Boolean): Sound = when (recorded) {
    // What is really recorded wins over what is chosen, because changing it can take a moment.
    RecordedSound.On -> Sound.On
    RecordedSound.Muted -> Sound.Muted
    RecordedSound.NoTrack -> if (wasWanted && isWanted) Sound.Unavailable else Sound.Off
    RecordedSound.Failed -> if (isWanted) Sound.Unavailable else Sound.Muted
}
