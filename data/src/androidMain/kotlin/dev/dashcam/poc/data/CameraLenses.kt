package dev.dashcam.poc.data

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.util.Log
import androidx.camera.camera2.interop.cameraCharacteristics
import androidx.camera.camera2.interop.cameraId
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.DynamicRange
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.Quality
import androidx.camera.video.Recorder

/** Finds the cameras this phone has beside the main one. They do not change, so it looks once. */
internal class CameraLenses(private val context: Context) {

    class Pair(val rear: CameraInfo, val front: CameraInfo)

    private val wideLens = CachedSearch<CameraInfo> { Log.w(TAG, "Cannot look for a wide lens", it) }
    private val pair = CachedSearch<Pair> { Log.w(TAG, "Cannot look for a front and rear pair", it) }

    /** Null if there is none, or if zooming out on the main lens already gives a wider view. */
    fun wideLens(provider: ProcessCameraProvider, mainLens: CameraInfo): CameraInfo? = wideLens.find {
        val main = mainLens.geometry()
        if (main == null || (mainLens.zoomState.value?.minZoomRatio ?: 1f) < 1f) return@find null
        val others = provider.availableCameraInfos
            .filter { it.lensFacing == CameraSelector.LENS_FACING_BACK && it.cameraId != mainLens.cameraId }
            .filter { Recorder.getVideoCapabilities(it).isQualitySupported(Quality.FHD, DynamicRange.SDR) }
        findWideLens(main, others) { it.geometry() }
    }

    /** Two cameras the phone can run at the same time, with its main rear camera if possible. */
    fun frontAndRear(provider: ProcessCameraProvider): Pair? = pair.find {
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_CONCURRENT)) return@find null
        val mainId = provider.getCameraInfo(CameraSelector.DEFAULT_BACK_CAMERA).cameraId
        provider.availableConcurrentCameraInfos
            .filter { it.size == 2 }
            .mapNotNull { cameras ->
                val rear = cameras.find { it.lensFacing == CameraSelector.LENS_FACING_BACK }
                val front = cameras.find { it.lensFacing == CameraSelector.LENS_FACING_FRONT }
                if (rear == null || front == null) null else Pair(rear, front)
            }
            .run { find { it.rear.cameraId == mainId } ?: firstOrNull() }
    }

    private fun CameraInfo.geometry(): LensGeometry? {
        val sensor = cameraCharacteristics.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val focalLength = cameraCharacteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            ?.minOrNull()
        return if (sensor == null || focalLength == null) null else LensGeometry(sensor.width, focalLength)
    }

    private companion object {
        const val TAG = "DashCamCamera"
    }
}
