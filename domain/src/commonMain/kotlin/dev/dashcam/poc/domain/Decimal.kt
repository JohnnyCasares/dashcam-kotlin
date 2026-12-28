package dev.dashcam.poc.domain

import kotlin.math.abs
import kotlin.math.roundToLong

/** For files: always with a point, and never with an exponent. */
internal fun decimal(value: Double, digits: Int): String {
    var factor = 1L
    repeat(digits) { factor *= 10 }
    val scaled = (value * factor).roundToLong()
    val sign = if (scaled < 0) "-" else ""
    return "$sign${abs(scaled) / factor}.${(abs(scaled) % factor).toString().padStart(digits, '0')}"
}
