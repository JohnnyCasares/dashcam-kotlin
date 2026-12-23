package dev.dashcam.poc.domain

sealed interface Zoom {
    /** On the main lens; 1 is its normal view. */
    data class Ratio(val value: Float) : Zoom

    /** A separate camera with a wider view, always used without zoom. */
    data object WideLens : Zoom
}

/** Changing the lens needs another camera; changing the ratio does not. */
fun Zoom.usesSameLensAs(other: Zoom): Boolean = (this is Zoom.WideLens) == (other is Zoom.WideLens)

/** [min] and [max] always describe the main lens. */
data class ZoomCapabilities(val min: Float, val max: Float, val hasWideLens: Boolean) {
    fun clamp(ratio: Float): Float = ratio.coerceIn(min, minOf(max, LARGEST_USEFUL_RATIO))

    private companion object {
        /** Beyond this the picture only gets coarser. */
        const val LARGEST_USEFUL_RATIO = 10f
    }
}

data class ZoomState(val current: Zoom, val capabilities: ZoomCapabilities)
