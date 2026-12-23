package dev.dashcam.poc

import kotlin.math.max
import kotlin.math.min

/** How to draw a picture in a view: first [scale] it, then turn it clockwise, both around its centre. */
data class PreviewPlacement(val scale: Float, val degrees: Int)

/**
 * [pictureWidth] and [pictureHeight] are for [contentRotation]; the display is at [displayRotation].
 * Both are `Surface.ROTATION_` values, which count quarter turns.
 */
fun placePreview(
    viewWidth: Float,
    viewHeight: Float,
    pictureWidth: Float,
    pictureHeight: Float,
    displayRotation: Int,
    contentRotation: Int,
    showsWholePicture: Boolean,
): PreviewPlacement {
    val turns = (displayRotation - contentRotation).mod(4)
    val isTurned = turns % 2 != 0
    val horizontal = viewWidth / (if (isTurned) pictureHeight else pictureWidth)
    val vertical = viewHeight / (if (isTurned) pictureWidth else pictureHeight)
    return PreviewPlacement(
        scale = if (showsWholePicture) min(horizontal, vertical) else max(horizontal, vertical),
        degrees = -90 * turns,
    )
}
