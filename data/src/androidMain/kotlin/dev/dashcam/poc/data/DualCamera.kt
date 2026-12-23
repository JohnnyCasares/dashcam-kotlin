package dev.dashcam.poc.data

import androidx.camera.core.CompositionSettings
import dev.dashcam.poc.domain.CameraProblem
import dev.dashcam.poc.domain.DualLayout
import dev.dashcam.poc.domain.RecorderEvent

/**
 * Where one camera is drawn in the video, in CameraX's units: the centre is 0, the edges are -1 and
 * 1, and y points up. One scale for both directions, because anything else would squash the picture.
 */
internal data class PicturePlacement(val scale: Float, val offsetX: Float, val offsetY: Float)

internal data class DualPlacement(val rear: PicturePlacement, val front: PicturePlacement)

internal fun placementFor(layout: DualLayout, isPortrait: Boolean): DualPlacement = when (layout) {
    DualLayout.Inset -> DualPlacement(
        rear = PicturePlacement(1f, 0f, 0f),
        front = PicturePlacement(0.3f, 0.66f, 0.66f),
    )
    // The road gets more than half, or number plates would be too small.
    DualLayout.Split -> if (isPortrait) {
        DualPlacement(PicturePlacement(0.64f, 0f, 0.36f), PicturePlacement(0.36f, 0f, -0.64f))
    } else {
        DualPlacement(PicturePlacement(0.64f, -0.36f, 0f), PicturePlacement(0.36f, 0.64f, 0f))
    }
}

internal fun PicturePlacement.toCompositionSettings(zOrder: Int): CompositionSettings =
    CompositionSettings.Builder()
        .setScale(scale, scale)
        .setOffset(offsetX, offsetY)
        .setZOrder(zOrder)
        .build()

/** Makes one camera out of two: ready when both are, failed when either is. */
internal class DualCameraEvents(private val emit: (RecorderEvent) -> Unit) {
    private var rearReady: RecorderEvent.CameraReady? = null
    private var isFrontReady = false

    fun onRear(event: RecorderEvent) {
        if (event is RecorderEvent.CameraReady) {
            rearReady = event
            emitIfBothReady()
        } else {
            emit(event)
        }
    }

    fun onFront(event: RecorderEvent) {
        when (event) {
            is RecorderEvent.CameraReady -> {
                isFrontReady = true
                emitIfBothReady()
            }
            is RecorderEvent.CameraFailed -> {
                val isUnexplained = event.problem == CameraProblem.Unknown
                emit(if (isUnexplained) RecorderEvent.CameraFailed(CameraProblem.FrontCamera) else event)
            }
            else -> Unit
        }
    }

    private fun emitIfBothReady() {
        rearReady?.takeIf { isFrontReady }?.let(emit)
    }
}
