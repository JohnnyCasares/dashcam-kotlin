package dev.dashcam.poc.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.dashcam.poc.presentation.gallery.GalleryScreen
import dev.dashcam.poc.presentation.gallery.GalleryViewModel
import dev.dashcam.poc.presentation.gallery.ImpactTestViewModel
import dev.dashcam.poc.presentation.gallery.PlayerScreen
import dev.dashcam.poc.presentation.gallery.PhoneLogViewModel
import dev.dashcam.poc.presentation.gallery.TripLogViewModel
import dev.dashcam.poc.presentation.gallery.TripScreen
import dev.dashcam.poc.presentation.record.RecordScreen
import dev.dashcam.poc.presentation.record.RecordViewModel
import dev.dashcam.poc.presentation.settings.SettingsScreen
import dev.dashcam.poc.presentation.settings.SettingsViewModel

/** Opened on top of the main pages, which cannot slide meanwhile. */
private sealed interface Opened {
    data class Trip(val tripId: Long) : Opened

    /** [origin] is what to go back to, or null for the gallery. */
    data class Player(val clipId: String, val startMs: Long, val origin: Opened?) : Opened

    data object Extension : Opened
}

private const val PAGES_KEY = "pages"
private const val TRIP_PREFIX = "trip:"
private const val PLAYER_PREFIX = "player:"
private const val EXTENSION_KEY = "extension"

private val openedSaver = Saver<Opened?, String>(
    save = { opened ->
        when (opened) {
            null -> ""
            is Opened.Trip -> "$TRIP_PREFIX${opened.tripId}"
            Opened.Extension -> EXTENSION_KEY
            is Opened.Player -> {
                val origin = when (val origin = opened.origin) {
                    is Opened.Trip -> "${origin.tripId}"
                    Opened.Extension -> EXTENSION_KEY
                    else -> ""
                }
                "$PLAYER_PREFIX$origin:${opened.startMs}:${opened.clipId}"
            }
        }
    },
    restore = { key ->
        when {
            key.startsWith(TRIP_PREFIX) -> Opened.Trip(key.removePrefix(TRIP_PREFIX).toLong())
            key.startsWith(PLAYER_PREFIX) -> {
                val (origin, startMs, clipId) = key.removePrefix(PLAYER_PREFIX).split(':', limit = 3)
                Opened.Player(
                    clipId,
                    startMs.toLong(),
                    if (origin == EXTENSION_KEY) Opened.Extension else origin.toLongOrNull()?.let(Opened::Trip),
                )
            }
            key == EXTENSION_KEY -> Opened.Extension
            else -> null
        }
    },
)

@Composable
fun DashCamApp(dependencies: AppDependencies, platformViews: PlatformViews) {
    val pages = rememberMainPagesState()
    var opened by rememberSaveable(stateSaver = openedSaver) { mutableStateOf(null) }
    val savedScreens = rememberSaveableStateHolder()
    val recordViewModel = viewModel {
        RecordViewModel(
            dependencies.session,
            dependencies.permissions,
            dependencies.settings,
            dependencies.tripLogger,
            dependencies.momentKeeper,
            dependencies.cool,
            dependencies.coolStep,
            dependencies.isExploredByTouch,
        )
    }
    val galleryViewModel = viewModel {
        GalleryViewModel(
            dependencies.repository,
            dependencies.cleanup,
            dependencies.session.state,
            dependencies.tripLogs.trips,
            dependencies.phoneLogs.trips,
            dependencies.impactLogs.trips,
            dependencies.moments,
            onDeleted = { dependencies.extension?.onDeleted(it) },
        )
    }
    val tripLogViewModel = viewModel { TripLogViewModel(dependencies.tripLogs) }
    val phoneLogViewModel = viewModel { PhoneLogViewModel(dependencies.phoneLogs) }
    val impactTestViewModel = viewModel { ImpactTestViewModel(dependencies.impactLogs) }
    val settingsViewModel = viewModel { SettingsViewModel(dependencies) }

    LifecycleStartEffect(dependencies) {
        dependencies.session.setAppVisible(true)
        dependencies.cleanup.setAppVisible(true)
        recordViewModel.onAppVisibleChanged(true)
        onStopOrDispose {
            dependencies.session.setAppVisible(false)
            dependencies.cleanup.setAppVisible(false)
            recordViewModel.onAppVisibleChanged(false)
        }
    }
    LaunchedEffect(pages, recordViewModel) {
        snapshotFlow { opened == null && pages.isInView(MainPage.Record) }
            .collect(recordViewModel::onInViewChanged)
    }
    val recordingBar: @Composable () -> Unit = {
        RecordingBar(
            dependencies.session.state,
            onClick = {
                if (opened == null) {
                    pages.slideTo(MainPage.Record)
                } else {
                    pages.jumpTo(MainPage.Record)
                    opened = null
                }
            },
        )
    }
    val cleanupQuestion: @Composable () -> Unit = {
        CleanupQuestion(dependencies.cleanup, onOpenSettings = { pages.slideTo(MainPage.Settings) })
    }

    val extension = dependencies.extension
    val onOpenExtension = { opened = Opened.Extension }
    if (extension != null) {
        val wantsToOpen by extension.wantsToOpen.collectAsStateWithLifecycle()
        LaunchedEffect(wantsToOpen) { if (wantsToOpen) onOpenExtension() }
    }

    DashCamTheme {
        Box(Modifier.fillMaxSize().background(DashCamColors.Background)) {
            when (val current = opened) {
                // Keeps the page and the scroll positions while a trip or video is open.
                null -> savedScreens.SaveableStateProvider(PAGES_KEY) {
                    val questionPage = questionPage(galleryViewModel, settingsViewModel)
                    LaunchedEffect(questionPage) {
                        // Asked in the middle of a slide, the question would leave the screen unanswered.
                        if (questionPage != null) pages.jumpTo(questionPage)
                    }
                    platformViews.BackHandler(enabled = pages.target != MainPage.Record) {
                        pages.slideTo(MainPage.Record)
                    }
                    MainPages(pages, canSlide = questionPage == null) { page ->
                        when (page) {
                            MainPage.Gallery -> GalleryScreen(
                                viewModel = galleryViewModel,
                                extension = extension,
                                onOpenExtension = onOpenExtension,
                                recordingBar = recordingBar,
                                question = cleanupQuestion,
                                onOpenTrip = { opened = Opened.Trip(it.id) },
                                onOpenClip = { opened = Opened.Player(it.id, startMs = 0, origin = null) },
                                onBack = { pages.slideTo(MainPage.Record) },
                            )
                            MainPage.Record -> RecordScreen(
                                viewModel = recordViewModel,
                                platformViews = platformViews,
                                permissionNote = extension?.permissionNote ?: Strings.PERMISSION_NOTE,
                                question = cleanupQuestion,
                                isSliding = { pages.isSliding },
                                onOpenGallery = { pages.slideTo(MainPage.Gallery) },
                                onOpenSettings = { pages.slideTo(MainPage.Settings) },
                            )
                            MainPage.Settings -> SettingsScreen(
                                viewModel = settingsViewModel,
                                extension = extension?.let {
                                    { it.Section(onOpenExtension) }
                                },
                                tripLogNote = extension?.tripLogNote,
                                recordingBar = recordingBar,
                                onBack = { pages.slideTo(MainPage.Record) },
                            )
                        }
                    }
                }
                is Opened.Trip -> savedScreens.SaveableStateProvider("$TRIP_PREFIX${current.tripId}") {
                    TripScreen(
                        tripId = current.tripId,
                        viewModel = galleryViewModel,
                        tripLogViewModel = tripLogViewModel,
                        phoneLogViewModel = phoneLogViewModel,
                        impactTestViewModel = impactTestViewModel,
                        platformViews = platformViews,
                        extension = extension,
                        onOpenExtension = onOpenExtension,
                        recordingBar = recordingBar,
                        onOpenClip = { opened = Opened.Player(it.id, startMs = 0, origin = current) },
                        onPlay = { opened = Opened.Player(it.clipId, it.startMs, origin = current) },
                        onBack = { opened = null },
                    )
                }
                // Keeps the page while a video is open that was opened from there.
                Opened.Extension -> savedScreens.SaveableStateProvider(EXTENSION_KEY) {
                    fun close() {
                        savedScreens.removeState(EXTENSION_KEY)
                        opened = null
                    }
                    extension?.Pages(
                        platformViews,
                        recordingBar,
                        ExtensionNavigation(
                            onClose = ::close,
                            onOpenSettings = {
                                pages.jumpTo(MainPage.Settings)
                                close()
                            },
                            onOpenClip = { clipId, startMs ->
                                opened = Opened.Player(clipId, startMs, origin = Opened.Extension)
                            },
                        ),
                    )
                }
                is Opened.Player -> PlayerScreen(
                    clipId = current.clipId,
                    startMs = current.startMs,
                    viewModel = galleryViewModel,
                    platformViews = platformViews,
                    extension = extension,
                    onOpenExtension = onOpenExtension,
                    onBack = { opened = current.origin },
                )
            }
        }
    }
}

/** The page with an open question; the user answers it before going anywhere else. */
@Composable
private fun questionPage(gallery: GalleryViewModel, settings: SettingsViewModel): MainPage? {
    val galleryState by gallery.uiState.collectAsStateWithLifecycle()
    val settingsState by settings.uiState.collectAsStateWithLifecycle()
    return when {
        galleryState.deleteRequest != null || galleryState.releaseRequest != null -> MainPage.Gallery
        settingsState.retention.question != null -> MainPage.Settings
        else -> null
    }
}
