package dev.dashcam.poc.data

import android.annotation.SuppressLint
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.camera.video.internal.muxer.Media3MuxerImpl
import androidx.camera.video.internal.muxer.Muxer
import androidx.camera.video.internal.muxer.MuxerException
import dev.dashcam.poc.domain.ClipFigures
import dev.dashcam.poc.domain.RecorderEvent
import dev.dashcam.poc.domain.RecordingDraft
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.time.Duration

/** For testing on a device: what a good phone does not do by itself. */
class RecorderOverrides(
    val clipLength: Duration? = null,
    /** The switch to the next clip that fails. */
    val failingSwitch: Int? = null,
    /** As if the camera accepted fewer pictures per second, but delivered none. */
    val hidesLowRatePictures: Boolean = false,
    /** The same already before a recording. */
    val hidesLowRatePreview: Boolean = false,
    /** How many times the rear camera alone cannot be opened. */
    val failingRearOpenings: Int = 0,
    /** After such a failure, both cameras cannot be opened either. */
    val failsWithBothAgain: Boolean = false,
)

/**
 * Writes one CameraX recording to several files, so that neither camera, encoder nor microphone
 * notices the change. CameraX calls it on its own recorder thread only.
 *
 * CameraX marks these types as internal, but offers no public way to split a recording without a
 * gap. An update can change them, so nothing else may use them.
 */
@SuppressLint("RestrictedApi")
internal class SplittingMuxer(
    private val clipLength: Duration,
    private val files: RecordingFiles,
    private val failingSwitch: Int?,
    private val emit: (RecorderEvent) -> Unit,
    /** Of the recording before, which can belong to the same trip. */
    private val meterBefore: ClipMeter?,
    private val onMeasured: (ClipFigures) -> Unit,
) : Muxer {

    private inner class MuxerWriter(val clip: RecordingDraft, val muxer: Muxer) : ClipWriter {
        override fun write(sample: ClipSample, timeUs: Long) {
            val info = MediaCodec.BufferInfo().apply { set(sample.offset, sample.size, timeUs, sample.flags) }
            muxer.writeSampleData(sample.track, sample.data, info)
            if (sample.track == videoTrack) {
                meter?.picture(clip, sample.timeUs)
                pictures++
            }
        }

        override fun close() {
            try {
                muxer.stop()
            } finally {
                muxer.release()
            }
        }
    }

    private lateinit var first: MuxerWriter
    private lateinit var clips: TripClips

    /** Null until the file is known. */
    var meter: ClipMeter? = null
        private set

    /** What CameraX did to the first file, to be repeated for every other one. */
    private val setup = mutableListOf<(Muxer) -> Unit>()
    private var trackCount = 0
    private var videoTrack = -1
    private var switchCount = 0

    /** In all clips together. Written on one thread, but can be read on any. */
    @Volatile
    var pictures = 0
        private set

    /** Null until started and after closing. */
    private var splitter: ClipSplitter? = null

    override fun setOutput(path: String, format: Int) {
        clips = TripClips(File(path).name, files, emit)
        meter = ClipMeter(clips.first.tripId, SystemClock::elapsedRealtime, meterBefore, onMeasured)
        first = MuxerWriter(clips.first, Media3MuxerImpl())
        first.muxer.setOutput(path, format)
    }

    override fun setOutput(parcelFileDescriptor: ParcelFileDescriptor, format: Int): Unit =
        throw UnsupportedOperationException("The next clips need a directory")

    override fun setOrientationDegrees(degrees: Int) = configure { it.setOrientationDegrees(degrees) }

    override fun setLocation(latitude: Double, longitude: Double) = configure { it.setLocation(latitude, longitude) }

    override fun setCaptureFps(captureFps: Int) = configure { it.setCaptureFps(captureFps) }

    override fun addTrack(format: MediaFormat): Int {
        val track = first.muxer.addTrack(format)
        setup += { it.addTrack(format) }
        trackCount++
        if (format.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/")) videoTrack = track
        return track
    }

    override fun start() {
        first.muxer.start()
        splitter = ClipSplitter(
            first = first,
            clipLengthUs = clipLength.inWholeMicroseconds,
            videoTrack = videoTrack,
            hasSound = trackCount > 1,
            openClip = ::openClip,
            onClosed = { clips.finished((it as MuxerWriter).clip) },
            log = { message, cause -> Log.w(TAG, message, cause) },
        )
    }

    override fun writeSampleData(trackIndex: Int, byteBuffer: ByteBuffer, bufferInfo: MediaCodec.BufferInfo) {
        val splitter = splitter ?: throw MuxerException("Not started", null)
        splitter.write(
            ClipSample(
                track = trackIndex,
                timeUs = bufferInfo.presentationTimeUs,
                isKeyFrame = bufferInfo.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0,
                flags = bufferInfo.flags,
                data = byteBuffer,
                offset = bufferInfo.offset,
                size = bufferInfo.size,
            ),
        )
    }

    override fun stop() {
        val running = splitter ?: return
        splitter = null
        meter?.finish()
        running.close()
    }

    /** CameraX also calls this without [stop], when it could not finish setting up. */
    override fun release() {
        try {
            stop()
        } catch (e: MuxerException) {
            Log.w(TAG, "Cannot finish the last clip", e)
        }
        if (::first.isInitialized) first.muxer.release()
    }

    override fun isInterruptionResilient() = true

    private fun configure(step: (Muxer) -> Unit) {
        step(first.muxer)
        setup += step
    }

    private fun openClip(startUs: Long): ClipWriter = clips.start(startUs) { clip, file ->
        val muxer = Media3MuxerImpl()
        try {
            muxer.setOutput(file.path, Muxer.MUXER_FORMAT_MPEG_4)
            setup.forEach { step -> step(muxer) }
            muxer.start()
            if (++switchCount == failingSwitch) throw IOException("Requested by a test")
        } catch (e: Exception) {
            muxer.release()
            throw e
        }
        MuxerWriter(clip, muxer)
    }

    private companion object {
        const val TAG = "DashCamMuxer"
    }
}
