package dev.dashcam.poc.presentation.record

import dev.dashcam.poc.domain.Zoom
import dev.dashcam.poc.domain.ZoomState
import dev.dashcam.poc.domain.usesSameLensAs
import dev.dashcam.poc.presentation.Strings
import dev.dashcam.poc.presentation.formatZoom

data class ZoomButton(
    val zoom: Zoom,
    val label: String,
    val description: String,
    val isSelected: Boolean,
    /** False when it needs the other lens, which cannot be changed during a recording. */
    val isEnabled: Boolean,
)

private val Presets = listOf(1f, 2f, 3f, 5f)

/** The first to go when there is no room for every button. */
private val LeastNeeded = listOf(3f, 5f, 2f)

/** From wide to narrow. Between two presets, the lower one is selected and shows the real value. */
fun zoomButtons(state: ZoomState, isBusy: Boolean, maxCount: Int): List<ZoomButton> {
    val (current, capabilities) = state
    val ratios = (listOf(capabilities.min).filter { it < 1f } + Presets)
        .filter { it in capabilities.min..capabilities.max }
        .toMutableList()
    val wideCount = if (capabilities.hasWideLens) 1 else 0
    LeastNeeded.forEach { if (ratios.size + wideCount > maxCount) ratios -= it }

    val selectedRatio = (current as? Zoom.Ratio)?.let { zoom -> ratios.lastOrNull { it <= zoom.value } }
    fun isEnabled(zoom: Zoom) = !isBusy || zoom.usesSameLensAs(current)

    val numbers = ratios.map { ratio ->
        val isSelected = ratio == selectedRatio
        val shown = formatZoom(if (isSelected) current.value else ratio)
        val zoom = Zoom.Ratio(ratio)
        ZoomButton(zoom, Strings.zoomLabel(shown), Strings.zoomDescription(shown), isSelected, isEnabled(zoom))
    }
    if (!capabilities.hasWideLens) return numbers
    val wide = ZoomButton(
        zoom = Zoom.WideLens,
        label = Strings.WIDE,
        description = Strings.WIDE_LENS,
        isSelected = current is Zoom.WideLens,
        isEnabled = isEnabled(Zoom.WideLens),
    )
    return listOf(wide) + numbers
}
