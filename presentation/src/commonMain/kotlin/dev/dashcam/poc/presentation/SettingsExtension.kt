package dev.dashcam.poc.presentation

import androidx.compose.runtime.Composable

/** A first section of Settings with pages of its own, which a build can add. */
interface SettingsExtension {
    @Composable
    fun Section(onOpen: () -> Unit)

    /** Fills the screen on top of the main pages, and handles Back itself. */
    @Composable
    fun Pages(platformViews: PlatformViews, recordingBar: @Composable () -> Unit, onClose: () -> Unit)
}
