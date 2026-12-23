package dev.dashcam.poc.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.dashcam.poc.presentation.gallery.GalleryScreen
import dev.dashcam.poc.presentation.gallery.GalleryViewModel
import dev.dashcam.poc.presentation.gallery.PlayerScreen
import dev.dashcam.poc.presentation.record.RecordScreen
import dev.dashcam.poc.presentation.record.RecordViewModel
import dev.dashcam.poc.presentation.settings.SettingsScreen
import dev.dashcam.poc.presentation.settings.SettingsViewModel

private sealed interface Screen {
    data object Record : Screen
    data object Gallery : Screen
    data object Settings : Screen
    data class Player(val recordingId: String) : Screen
}

private const val RECORD_KEY = "record"
private const val GALLERY_KEY = "gallery"
private const val SETTINGS_KEY = "settings"
private const val PLAYER_PREFIX = "player:"

private val screenSaver = Saver<Screen, String>(
    save = { screen ->
        when (screen) {
            Screen.Record -> RECORD_KEY
            Screen.Gallery -> GALLERY_KEY
            Screen.Settings -> SETTINGS_KEY
            is Screen.Player -> PLAYER_PREFIX + screen.recordingId
        }
    },
    restore = { key ->
        when (key) {
            RECORD_KEY -> Screen.Record
            GALLERY_KEY -> Screen.Gallery
            SETTINGS_KEY -> Screen.Settings
            else -> Screen.Player(key.removePrefix(PLAYER_PREFIX))
        }
    },
)

@Composable
fun DashCamApp(dependencies: AppDependencies, platformViews: PlatformViews) {
    var screen by rememberSaveable(stateSaver = screenSaver) { mutableStateOf(Screen.Record) }
    val savedScreens = rememberSaveableStateHolder()
    val recordViewModel = viewModel {
        RecordViewModel(dependencies.session, dependencies.permissions, dependencies.settings)
    }
    val galleryViewModel = viewModel { GalleryViewModel(dependencies.repository, dependencies.session.state) }
    val settingsViewModel = viewModel { SettingsViewModel(dependencies) }

    LifecycleStartEffect(dependencies) {
        dependencies.session.setAppVisible(true)
        onStopOrDispose { dependencies.session.setAppVisible(false) }
    }
    val recordingBar: @Composable () -> Unit = {
        RecordingBar(dependencies.session.state, onClick = { screen = Screen.Record })
    }

    DashCamTheme {
        Box(Modifier.fillMaxSize().background(DashCamColors.Background)) {
            when (val current = screen) {
                Screen.Record -> RecordScreen(
                    viewModel = recordViewModel,
                    platformViews = platformViews,
                    onOpenGallery = { screen = Screen.Gallery },
                    onOpenSettings = { screen = Screen.Settings },
                )
                // Keeps the scroll position while a video is playing.
                Screen.Gallery -> savedScreens.SaveableStateProvider(GALLERY_KEY) {
                    GalleryScreen(
                        viewModel = galleryViewModel,
                        platformViews = platformViews,
                        recordingBar = recordingBar,
                        onOpenVideo = { screen = Screen.Player(it) },
                        onBack = { screen = Screen.Record },
                    )
                }
                Screen.Settings -> SettingsScreen(
                    viewModel = settingsViewModel,
                    platformViews = platformViews,
                    recordingBar = recordingBar,
                    onBack = { screen = Screen.Record },
                )
                is Screen.Player -> PlayerScreen(
                    recordingId = current.recordingId,
                    viewModel = galleryViewModel,
                    platformViews = platformViews,
                    onBack = { screen = Screen.Gallery },
                )
            }
        }
    }
}
