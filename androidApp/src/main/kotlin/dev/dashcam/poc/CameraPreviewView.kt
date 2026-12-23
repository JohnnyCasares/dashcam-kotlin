package dev.dashcam.poc

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import dev.dashcam.poc.data.PreviewStream
import kotlin.math.max

/**
 * Shows a [PreviewStream] while its window is visible, cropped to fill, and never destroys it.
 *
 * A hidden `TextureView` keeps its texture, and on Android 15 it puts a frame rate listener on that
 * texture when it is shown again. The listener cannot be removed and would keep the Activity in
 * memory for the rest of the recording, so the inner view leaves the window whenever it is hidden.
 */
@SuppressLint("ViewConstructor")
class CameraPreviewView(context: Context, stream: PreviewStream) : FrameLayout(context) {

    private val streamView = StreamView(context, stream)

    fun setDisplayRotation(rotation: Int) = streamView.setDisplayRotation(rotation)

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != View.VISIBLE) {
            removeView(streamView)
        } else if (streamView.parent == null) {
            addView(streamView)
        }
    }
}

@SuppressLint("ViewConstructor")
private class StreamView(context: Context, private val stream: PreviewStream) :
    TextureView(context), TextureView.SurfaceTextureListener {

    private var displayRotation = 0

    init {
        surfaceTextureListener = this
    }

    fun setDisplayRotation(rotation: Int) {
        displayRotation = rotation
        updateTransform()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        updateTransform()
    }

    /**
     * The view starts with an empty texture of its own whenever it enters a window. The stream must
     * not be attached any earlier, because that first texture gets the frame rate listener.
     */
    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) = attachStream()

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    /** False: the camera still draws into the texture, and the next view will show it. */
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        if (texture !== stream.texture) return true
        // TextureView leaves its frame listener behind, which would keep this view and its Activity
        // in memory for the rest of the recording.
        if (stream.borrower === this) {
            texture.setOnFrameAvailableListener(null)
            stream.borrower = null
        }
        return false
    }

    private fun attachStream() {
        if (stream.texture.isReleased || surfaceTexture === stream.texture) return
        setSurfaceTexture(stream.texture)
        stream.borrower = this
    }

    /**
     * TextureView stretches the picture, which is upright for the phone's natural orientation, over
     * its own bounds. This restores the proportions, turns it with the display and crops to fill.
     */
    private fun updateTransform() {
        if (width == 0 || height == 0) return
        val viewWidth = width.toFloat()
        val viewHeight = height.toFloat()
        val centerX = viewWidth / 2
        val centerY = viewHeight / 2
        val isSensorTurned = stream.sensorRotation % 180 != 0
        val buffer = stream.bufferSize
        val pictureWidth = (if (isSensorTurned) buffer.height else buffer.width).toFloat()
        val pictureHeight = (if (isSensorTurned) buffer.width else buffer.height).toFloat()
        val picture = RectF(0f, 0f, pictureWidth, pictureHeight)
        picture.offset(centerX - pictureWidth / 2, centerY - pictureHeight / 2)

        val isDisplayTurned = displayRotation % 2 != 0
        val scale = max(
            viewWidth / (if (isDisplayTurned) pictureHeight else pictureWidth),
            viewHeight / (if (isDisplayTurned) pictureWidth else pictureHeight),
        )
        val matrix = Matrix()
        matrix.setRectToRect(RectF(0f, 0f, viewWidth, viewHeight), picture, Matrix.ScaleToFit.FILL)
        matrix.postRotate(-90f * displayRotation, centerX, centerY)
        matrix.postScale(scale, scale, centerX, centerY)
        setTransform(matrix)
    }
}
