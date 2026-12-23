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
import dev.dashcam.poc.presentation.gallery.TripScreen
import dev.dashcam.poc.presentation.record.RecordScreen
import dev.dashcam.poc.presentation.record.RecordViewModel
import dev.dashcam.poc.presentation.settings.SettingsScreen
import dev.dashcam.poc.presentation.settings.SettingsViewModel

private sealed interface Screen {
    data object Record : Screen
    data object Gallery : Screen
    data object Settings : Screen
    data class Trip(val tripId: Long) : Screen

    /** [tripId] is the trip screen to go back to, or null for the gallery. */
    data class Player(val clipId: String, val tripId: Long?) : Screen
}

private const val RECORD_KEY = "record"
private const val GALLERY_KEY = "gallery"
private const val SETTINGS_KEY = "settings"
private const val TRIP_PREFIX = "trip:"
private const val PLAYER_PREFIX = "player:"

private val screenSaver = Saver<Screen, String>(
    save = { screen ->
        when (screen) {
            Screen.Record -> RECORD_KEY
            Screen.Gallery -> GALLERY_KEY
            Screen.Settings -> SETTINGS_KEY
            is Screen.Trip -> "$TRIP_PREFIX${screen.tripId}"
            is Screen.Player -> "$PLAYER_PREFIX${screen.tripId ?: ""}:${screen.clipId}"
        }
    },
    restore = { key ->
        when {
            key == GALLERY_KEY -> Screen.Gallery
            key == SETTINGS_KEY -> Screen.Settings
            key.startsWith(TRIP_PREFIX) -> Screen.Trip(key.removePrefix(TRIP_PREFIX).toLong())
            key.startsWith(PLAYER_PREFIX) -> {
                val (tripId, clipId) = key.removePrefix(PLAYER_PREFIX).split(':', limit = 2)
                Screen.Player(clipId, tripId.toLongOrNull())
            }
            else -> Screen.Record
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
    val galleryViewModel = viewModel {
        GalleryViewModel(dependencies.repository, dependencies.cleanup, dependencies.session.state)
    }
    val settingsViewModel = viewModel { SettingsViewModel(dependencies) }

    LifecycleStartEffect(dependencies) {
        dependencies.session.setAppVisible(true)
        dependencies.cleanup.setAppVisible(true)
        onStopOrDispose {
            dependencies.session.setAppVisible(false)
            dependencies.cleanup.setAppVisible(false)
        }
    }
    val recordingBar: @Composable () -> Unit = {
        RecordingBar(dependencies.session.state, onClick = { screen = Screen.Record })
    }
    val cleanupQuestion: @Composable () -> Unit = {
        CleanupQuestion(dependencies.cleanup, onOpenSettings = { screen = Screen.Settings })
    }

    DashCamTheme {
        Box(Modifier.fillMaxSize().background(DashCamColors.Background)) {
            when (val current = screen) {
                Screen.Record -> RecordScreen(
                    viewModel = recordViewModel,
                    platformViews = platformViews,
                    question = cleanupQuestion,
                    onOpenGallery = { screen = Screen.Gallery },
                    onOpenSettings = { screen = Screen.Settings },
                )
                // Keeps the scroll position while a trip or video is open.
                Screen.Gallery -> savedScreens.SaveableStateProvider(GALLERY_KEY) {
                    GalleryScreen(
                        viewModel = galleryViewModel,
                        platformViews = platformViews,
                        recordingBar = recordingBar,
                        question = cleanupQuestion,
                        onOpenTrip = { screen = Screen.Trip(it.id) },
                        onOpenClip = { screen = Screen.Player(it.id, tripId = null) },
                        onBack = { screen = Screen.Record },
                    )
                }
                is Screen.Trip -> savedScreens.SaveableStateProvider("$TRIP_PREFIX${current.tripId}") {
                    TripScreen(
                        tripId = current.tripId,
                        viewModel = galleryViewModel,
                        platformViews = platformViews,
                        recordingBar = recordingBar,
                        onOpenClip = { screen = Screen.Player(it.id, current.tripId) },
                        onBack = { screen = Screen.Gallery },
                    )
                }
                Screen.Settings -> SettingsScreen(
                    viewModel = settingsViewModel,
                    platformViews = platformViews,
                    recordingBar = recordingBar,
                    onBack = { screen = Screen.Record },
                )
                is Screen.Player -> PlayerScreen(
                    clipId = current.clipId,
                    viewModel = galleryViewModel,
                    platformViews = platformViews,
                    onBack = { screen = current.tripId?.let(Screen::Trip) ?: Screen.Gallery },
                )
            }
        }
    }
}
