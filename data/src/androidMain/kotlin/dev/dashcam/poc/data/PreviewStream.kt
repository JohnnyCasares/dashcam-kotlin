package dev.dashcam.poc.data

import android.graphics.SurfaceTexture
import android.util.Size
import android.view.Surface

/**
 * The live camera picture. It belongs to the open camera, not to a view: views borrow [texture] and
 * hand it back, so the camera session is never disturbed when the preview leaves the screen.
 */
class PreviewStream(
    val texture: SurfaceTexture,
    val bufferSize: Size,
    /** Clockwise degrees from the sensor's picture to the phone's natural orientation. */
    val sensorRotation: Int,
    /** The `Surface.ROTATION_` value the picture is already turned for; 0 is the natural orientation. */
    val contentRotation: Int = Surface.ROTATION_0,
    /** The picture must stay complete, because it has content at its edges. */
    val showsWholePicture: Boolean = false,
) {
    /** The view that borrowed [texture] last; a new screen can take it before the old one is gone. */
    var borrower: Any? = null
}

/** TextureView resizes the buffers of any texture it is given; the camera's size must win. */
internal class PreviewTexture(size: Size) : SurfaceTexture(/* singleBufferMode = */ false) {
    init {
        super.setDefaultBufferSize(size.width, size.height)
    }

    override fun setDefaultBufferSize(width: Int, height: Int) = Unit
}
