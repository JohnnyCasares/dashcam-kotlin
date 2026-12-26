package dev.dashcam.poc.data

import android.graphics.SurfaceTexture
import android.os.Handler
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

/**
 * TextureView resizes the buffers of any texture it is given; the camera's size must win. [onFirstPicture] is called on
 * the main thread, whether a view shows the picture or not.
 */
internal class PreviewTexture(size: Size, private var onFirstPicture: (() -> Unit)? = null) :
    SurfaceTexture(/* singleBufferMode = */ false) {

    private var viewer: OnFrameAvailableListener? = null

    init {
        super.setDefaultBufferSize(size.width, size.height)
        // Only while it is needed, because behind another app every picture would wake the main thread.
        if (onFirstPicture != null) setOnFrameAvailableListener(null)
    }

    /** A texture has only one listener, and the view that shows it takes that place. */
    override fun setOnFrameAvailableListener(listener: OnFrameAvailableListener?, handler: Handler?) {
        viewer = listener
        super.setOnFrameAvailableListener(if (onFirstPicture == null) listener else OnFrameAvailableListener(::onPicture), handler)
    }

    private fun onPicture(texture: SurfaceTexture) {
        onFirstPicture?.let {
            onFirstPicture = null
            if (viewer == null) super.setOnFrameAvailableListener(null, null)
            it()
        }
        viewer?.onFrameAvailable(texture)
    }

    override fun setDefaultBufferSize(width: Int, height: Int) = Unit
}
