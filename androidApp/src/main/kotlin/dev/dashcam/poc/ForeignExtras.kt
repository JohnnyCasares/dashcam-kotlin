package dev.dashcam.poc

/**
 * For the extras of an intent that any app can have sent. Until Android 12, a single one of an unknown class makes
 * reading all of them fail, and that must not end a recording. Null then.
 */
internal fun <T : Any> readForeign(read: () -> T?): T? = try {
    read()
} catch (_: RuntimeException) {
    null
}
