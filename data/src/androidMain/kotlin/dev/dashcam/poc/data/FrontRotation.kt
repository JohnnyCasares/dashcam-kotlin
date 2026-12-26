package dev.dashcam.poc.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * How the display is turned while the app is in front, as a `Surface.ROTATION_` value. Otherwise the last one stays:
 * behind another app or the lock screen the display is turned as those want it, which says nothing about how the
 * phone is mounted.
 */
internal class FrontRotation(private val readDisplay: () -> Int) {
    private val _value = MutableStateFlow(readDisplay())
    val value: StateFlow<Int> = _value.asStateFlow()

    private var isInFront = false

    fun setInFront(isInFront: Boolean) {
        this.isInFront = isInFront
        onDisplayChanged()
    }

    fun onDisplayChanged() {
        if (isInFront) _value.value = readDisplay()
    }
}
