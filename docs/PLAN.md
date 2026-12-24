# DashCam proof of concept: implementation plan

Status: implemented for Android. Written 2026-12-22; updated the same day where the implementation showed something different.

## 1. Scope

Two features, on **Android now**, in a Kotlin Multiplatform structure that iOS can join later.

1. **Record**: live preview, one large start/stop button, elapsed time.
2. **Gallery**: every video recorded, newest first; play and delete.

**Out of scope (do not build):** loop recording or automatic deletion, clip splitting, GPS/speed overlay, crash detection, event locking, background or screen-off recording, auto-start, front/dual camera, quality or audio settings, zoom, export/share, cloud, accounts, analytics, localisation, tablet layouts, an iOS app.

### Decisions

| Topic | Decision | Reason |
|---|---|---|
| Backgrounding | Recording **stops and is saved** when the app stops being visible (Home, another app, screen off, full-screen call). It does not resume by itself; a notice explains on return. | iOS forbids background camera use, so behaviour is the same on both platforms. Avoids a foreground service and covert recording. |
| Rotation | Recording **continues**. UI and preview rotate; the file keeps the orientation it started with. | MP4 has one rotation value per track. |
| Orientation source | `screenOrientation="fullSensor"` | The test phone has auto-rotate off. A mounted phone must still turn to landscape. |
| File storage | `getExternalFilesDir(DIRECTORY_MOVIES)/recordings` | No storage permission, private from other apps, reachable by USB/adb, atomic rename, and the listing cannot be broken by MediaStore ownership changes. Cost: **uninstalling deletes the videos** and they do not appear in the system gallery. |
| Unfinished files | Written to a sibling `recordings-pending/`, renamed into `recordings/` when finished | The gallery lists only `recordings/`, so it can never show a file still being written. |
| One file per recording | No splitting | The muxer used writes 64-bit offsets (section 2), so there is no 4 GB limit. |
| Audio | Recorded if microphone is granted; otherwise video only, with a "No sound" label | Camera is essential, sound is not. |
| Quality | 1080p, fall back to 720p then 480p; H.264, 10 Mbit/s; frame rate left to the device | About 4.6 GB per hour. |
| Gallery while recording | Button disabled; system Back is consumed with a hint | Leaving the screen would stop the recording. |
| Architecture | Four Gradle modules (section 3) | The compiler enforces the dependency rule. |
| iOS targets | **Declared now on `:domain` and `:presentation`**, compile check only. No iOS source files or stubs. | Verified on this Linux machine (section 2). It proves no Android type leaks into shared code. |

## 2. Versions

Checked 2026-12-22 against `maven-metadata.xml` on Google Maven / Maven Central, AAR metadata and official docs. **Bold** = older than the latest stable, deliberately.

| Component | Version | Notes |
|---|---|---|
| Kotlin + Compose compiler plugin | 2.5.0 | Latest stable. kotlinlang.org compatibility guide: Gradle 8.14-9.8.1, AGP 8.8.2-9.4.1 |
| Gradle | **9.8.1** | Latest is 9.9.4, above Kotlin's tested range |
| Android Gradle Plugin | **9.4.1** | Latest is 9.5.3, above Kotlin's tested range. Needs Gradle 9.6+, build-tools 36.0.0 (installed) |
| Compose Multiplatform | **1.12.2** | 1.13.0 requires compileSdk 37.1 (release notes and AAR metadata); only 37.0 is installed |
| Compose Material3 (JetBrains) | 1.12.0-alpha03 | The version listed for 1.12.2 in its release notes; there is no stable 1.12.x |
| JetBrains lifecycle (`lifecycle-runtime-compose`, `lifecycle-viewmodel-compose`) | 2.11.0 | Listed for 1.12.2 |
| CameraX (camera2, lifecycle, video, compose) | 1.7.0 | minCompileSdk 36, minSdk 24 |
| Media3 (exoplayer, ui) | 1.11.2 | minCompileSdk 36, minSdk 23 |
| activity-compose | 1.13.1 | minCompileSdk 36 |
| kotlinx-coroutines | 1.11.0 | |
| kotlinx-datetime | 0.9.1 | Use `kotlin.time.Instant` |
| compileSdk / targetSdk / minSdk | 37 (37.0) / 36 / 28 | 28 gives `getScaledFrameAtTime` |
| JDK | 25 (`javac` present), JVM target 17 | |

Do not add `androidx.core:core-ktx` or `material-icons-*`: neither is needed.

**Verified by a throwaway build** (outside the project) with these versions and the four-module layout: `:androidApp:assembleDebug`, `lintDebug`, `:domain:jvmTest`, `:presentation:testAndroidHostTest`, `:domain:compileKotlinIosArm64` and `:presentation:compileKotlinIosSimulatorArm64` all succeeded on this machine. The iOS tasks downloaded the Kotlin/Native toolchain to `~/.konan` (about 700 MB). iOS **linking and tests cannot run on Linux**.

**Muxer finding (from CameraX 1.7.0 and Media3 muxer sources):** CameraX records MP4 with the Media3 muxer by default. It rewrites the file index about once a second, so a killed process should leave a playable file missing only the last moments. It uses `co64` (64-bit) offsets. Do not call `setMuxerFactory` or `setOutputFormat`, which could lose this.

## 3. Architecture

### Dependency rule

**Source dependencies point inward only. `:domain` knows nothing about any other module. `:data` and `:presentation` know only `:domain`, never each other. Only `:androidApp` sees everything, and it alone creates and connects objects.**

```
            :androidApp   (composition root, Android entry point, platform views)
             /        \
   :presentation     :data
             \        /
              :domain
```

Enforced by Gradle modules rather than packages, because a forbidden import then fails to compile without extra tooling. Four modules is the minimum for this. `:domain` may use only the Kotlin standard library and `kotlinx-coroutines-core` (needed for `Flow`/`suspend`).

Shared state is confined to the main thread. Only `:data` switches to `Dispatchers.IO`.

There are no pass-through use cases. Recording has real rules, so it gets one: `RecordingSession`. The gallery only lists and deletes, so its ViewModel calls the repository interface directly.

### Files

Base package: `dev.dashcam.poc`. applicationId: `com.kasahiro.colmena` since 6.0, before that `dev.dashcam.poc`; debug builds add `.debug` (PLAN-V5 section 0). (Another dashcam app is installed on the phone. **Never touch it**.)

```
settings.gradle.kts  build.gradle.kts  gradle.properties  gradle/libs.versions.toml  .gitignore
domain/src/commonMain/kotlin/dev/dashcam/poc/domain/
  Recording.kt             Recording, RecordingDraft
  SessionState.kt          SessionState, Phase, StopReason, CameraProblem, Notice
  VideoRecorder.kt         port + RecorderEvent, FinishCause
  RecordingRepository.kt   port
  PermissionGateway.kt     port + PermissionState
  RecordingSession.kt      use case: recording state machine + RecordingLimits
domain/src/commonTest/...  RecordingSessionTest, fakes
data/src/androidMain/kotlin/dev/dashcam/poc/data/
  RecordingFiles.kt        directories, file names, id <-> File
  FileRecordingRepository.kt   VideoInspector.kt (MediaMetadataRetriever)
  CameraXVideoRecorder.kt  AndroidPermissionGateway.kt
data/src/androidHostTest/...   RecordingFilesTest, FileRecordingRepositoryTest
presentation/src/commonMain/kotlin/dev/dashcam/poc/presentation/
  DashCamApp.kt            root composable, theme, screen switch
  AppDependencies.kt       holder of domain types
  PlatformViews.kt         slots for native views
  Theme.kt  Strings.kt  Format.kt  MessageBar.kt  CenteredMessage.kt
  record/RecordViewModel.kt  record/RecordScreen.kt  record/RecordButton.kt
  gallery/GalleryViewModel.kt  gallery/GalleryScreen.kt  gallery/PlayerScreen.kt  gallery/TopBar.kt
presentation/src/commonTest/...  RecordViewModelTest, GalleryViewModelTest, FormatTest
androidApp/src/main/
  AndroidManifest.xml  res/ (name, theme, adaptive icon)
  kotlin/dev/dashcam/poc/  DashCamApplication.kt  AppContainer.kt  MainActivity.kt  AndroidPlatformViews.kt
```

### Build configuration

- Root: declare all plugins with `apply false`.
- `:domain`: `org.jetbrains.kotlin.multiplatform`; targets `jvm()` (consumed by the Android modules), `iosArm64()`, `iosSimulatorArm64()`. `api(coroutines-core)`.
- `:data`: KMP + `com.android.kotlin.multiplatform.library`; Android target only. An iOS target is added with its first real implementation.
- `:presentation`: as `:data`, plus `org.jetbrains.compose` and `org.jetbrains.kotlin.plugin.compose`; Android + both iOS targets.
- `:androidApp`: `com.android.application` + `org.jetbrains.kotlin.plugin.compose`. **Do not apply `org.jetbrains.kotlin.android`**: AGP 9 has built-in Kotlin. Enable `buildFeatures.buildConfig`.

AGP 9 KMP library block (`android {}`, not `androidTarget {}` or `androidLibrary {}`):

```kotlin
kotlin {
    android {
        namespace = "dev.dashcam.poc.data"
        compileSdk { version = release(37) }
        minSdk = 28
        withHostTest {}
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
}
```

Android sources go in `src/androidMain`, tests in `src/androidHostTest`; `src/main` is ignored.

`gradle.properties` (this machine is short of memory; the unreduced settings filled RAM and swap):

```
org.gradle.jvmargs=-Xmx1536m -XX:MaxMetaspaceSize=768m -Dfile.encoding=UTF-8
org.gradle.workers.max=2
org.gradle.caching=true
kotlin.compiler.execution.strategy=in-process
kotlin.native.ignoreDisabledTargets=true
android.useAndroidX=true
android.builder.sdkDownload=false
```

## 4. Domain contracts

```kotlin
data class Recording(
    val id: String,                 // file name; opaque to other layers
    val createdAtEpochMs: Long,
    val durationMs: Long?,          // null = unreadable file; still listed and deletable
    val sizeBytes: Long,
)
data class RecordingDraft(val id: String)

interface RecordingRepository {
    val recordings: StateFlow<List<Recording>?>      // null = not loaded; newest first
    suspend fun refresh()                            // throws if storage is unavailable
    suspend fun createDraft(): RecordingDraft        // throws if storage is unavailable
    suspend fun commit(draft: RecordingDraft): Recording?   // null = nothing worth keeping
    suspend fun discard(draft: RecordingDraft)
    suspend fun recoverInterrupted(): Int            // commits drafts left by a dead process
    suspend fun delete(id: String): Boolean
    suspend fun thumbnail(id: String): ByteArray?    // JPEG
    suspend fun freeBytes(): Long
}

interface VideoRecorder {                            // call on the main thread
    val events: Flow<RecorderEvent>                  // single collector, no event dropped
    fun openCamera()
    fun closeCamera()                                // forces finalisation if recording
    fun start(draft: RecordingDraft, withAudio: Boolean)
    fun stop()                                       // idempotent; Finished follows
}
sealed interface RecorderEvent {
    data object CameraReady : RecorderEvent
    data class CameraFailed(val problem: CameraProblem) : RecorderEvent
    data class Started(val draftId: String, val hasAudio: Boolean) : RecorderEvent
    data class Progress(val draftId: String, val durationMs: Long) : RecorderEvent
    data class Finished(val draftId: String, val cause: FinishCause) : RecorderEvent
}
enum class FinishCause { Requested, StorageFull, SourceLost, EncoderError, NoData }
enum class CameraProblem { InUse, Disabled, NoCamera, Timeout, Unknown }

enum class PermissionStatus { Granted, Denied, PermanentlyDenied }
data class PermissionState(val camera: PermissionStatus, val microphone: PermissionStatus)
interface PermissionGateway {
    fun current(): PermissionState                   // never PermanentlyDenied before a request
    suspend fun request(): PermissionState           // camera + microphone together
    fun openAppSettings()
}
```

### RecordingSession

```kotlin
data class RecordingLimits(
    val minFreeToStart: Long = 500_000_000,
    val minFreeToContinue: Long = 200_000_000,
)
enum class StopReason { User, Background, LowStorage, CameraLost, Error }

sealed interface Phase {
    data object CameraOff : Phase
    data object Opening : Phase
    data object Ready : Phase
    data object Starting : Phase
    data class Recording(val elapsedMs: Long, val hasAudio: Boolean) : Phase
    data class Stopping(val reason: StopReason, val elapsedMs: Long) : Phase
    data class Failed(val problem: CameraProblem) : Phase
}
sealed interface Notice {
    data class Saved(val reason: StopReason) : Notice
    data class NotSaved(val reason: StopReason) : Notice
    data object StorageLowCannotStart : Notice
    data object StorageUnavailable : Notice
}
data class SessionState(val phase: Phase = Phase.CameraOff, val notice: Notice? = null)

class RecordingSession(
    recorder: VideoRecorder, repository: RecordingRepository,
    scope: CoroutineScope,              // application lifetime, single main thread
    limits: RecordingLimits,
) {
    val state: StateFlow<SessionState>
    fun setCameraWanted(wanted: Boolean)   // screen visible AND camera permission granted
    fun start(withAudio: Boolean)
    fun stop()
    fun retry()
    fun dismissNotice()
}
```

It outlives any screen, so finalising and committing always complete. `after stopping` below means: `Ready` if the camera is still wanted, otherwise `closeCamera()` and `CameraOff`.

| Phase | Input | Action -> next phase |
|---|---|---|
| CameraOff | wanted = true | `openCamera()` -> Opening |
| Opening | CameraReady | -> Ready |
| Opening | CameraFailed(p) / 10 s pass | `closeCamera()` -> Failed(p / Timeout) |
| Opening, Ready, Failed | wanted = false | `closeCamera()` -> CameraOff |
| Ready | CameraFailed(p) | `closeCamera()` -> Failed(p) |
| Failed | retry() | `openCamera()` -> Opening |
| Ready | start() | clear notice -> Starting **at once** (blocks double taps); then check free space, `createDraft()`, `recorder.start()` |
| Starting | free < minFreeToStart | notice StorageLowCannotStart -> Ready |
| Starting | createDraft throws | notice StorageUnavailable -> Ready |
| Starting | Started | -> Recording(0) |
| Starting | stop() / wanted = false, before `recorder.start()` | cancel, discard draft -> after stopping |
| Starting | same, after `recorder.start()` | `recorder.stop()` -> Stopping(User / Background) |
| Starting | CameraFailed / 5 s pass, after `recorder.start()` | `recorder.stop()` -> Stopping(CameraLost / Error) |
| Starting | same, before `recorder.start()` | discard draft; CameraFailed(p): `closeCamera()` -> Failed(p); 5 s: notice StorageUnavailable -> after stopping |
| Recording | Progress | update elapsed; every 5 s of recording check free space |
| Recording | free < minFreeToContinue | `recorder.stop()` -> Stopping(LowStorage) |
| Recording | stop() / wanted = false | `recorder.stop()` -> Stopping(User / Background) |
| Recording | CameraFailed / no Progress for 5 s | `recorder.stop()` -> Stopping(CameraLost) |
| Starting, Recording | Finished (unrequested) | StorageFull -> LowStorage, SourceLost -> CameraLost, others -> Error; go through Stopping, then commit |
| Stopping | Finished | `commit()`; notice Saved or NotSaved(reason) -> after stopping |
| Stopping | 5 s without Finished | `closeCamera()`; after 5 s more commit anyway, set notice -> Failed(Timeout), or CameraOff if not wanted |
| Stopping | wanted changes | remember only; used by "after stopping" |
| Stopping | CameraFailed | remember; after the commit `closeCamera()` -> Failed(that problem) if still wanted |
| any | Started/Progress/Finished for another draft | ignore |
| any | anything else | ignore |

Rules:
- **Always call `commit()`, whatever the finish cause.** The repository decides by inspecting the file.
- If `commit()` throws, keep the draft for recovery and show SavedLater (see PLAN-V2.md, section 5).
- After CameraLost, close the camera and go to Failed with the reported problem, or Unknown, so the user can retry.
- Saved(User) is the quiet normal case; the other reasons explain what happened.

## 5. Data layer (Android)

### Files and repository

- Name: `DashCam_yyyyMMdd_HHmmss_<epochMillis>.mp4` (local time, readable over USB). The epoch part is authoritative for date and sort order. For a file that does not match, fall back to `lastModified`, so every `.mp4` is listed.
- `commit`: missing or 0 bytes -> delete, null. Readable with duration > 0 -> rename. A duration of 0 counts as unreadable. Unreadable and under 256 KB (header only) -> delete, null. Unreadable but larger -> **rename and list it as damaged**; never silently destroy footage. Check the `renameTo` result; on failure throw.
- `recoverInterrupted`: call once at process start. Snapshot the pending directory and skip drafts created by this process (keep an in-memory set). Guard file mutations with one `Mutex`.
- `refresh`: list files on IO, sort by epoch descending. Cache durations by id + size. Update the StateFlow after commit, delete, recover and refresh.
- `VideoInspector` is an interface inside `:data` so repository tests run on the JVM without Android. Its real implementation uses `MediaMetadataRetriever`; catch `RuntimeException`, always release.
- Thumbnail: `getScaledFrameAtTime(0, OPTION_CLOSEST_SYNC, 480, 480)` as JPEG quality 80; at most two at once (`Semaphore(2)`); memory `LruCache` of 60.
- Directory: if `getExternalFilesDir` returns null, throw an `IOException`; do not fall back to a second location, which would hide videos.

### CameraXVideoRecorder

- `val surfaceRequests: StateFlow<SurfaceRequest?>`, fed by `Preview.setSurfaceProvider`; this is Android-only and read by `AndroidPlatformViews`. Set to null on close.
- Bind to a **private `LifecycleOwner`** (a `LifecycleRegistry` moved to RESUMED on open and CREATED on close), never to the Activity. The domain controls the camera.
- `ProcessCameraProvider.awaitInstance(context)` suspends. Use a generation counter so a `closeCamera()` during the wait cancels the open.
- Use cases: `Preview` + `VideoCapture<Recorder>`, back camera. `QualitySelector.fromOrderedList(listOf(FHD, HD, SD), FallbackStrategy.lowerQualityOrHigherThan(SD))`, `setTargetVideoEncodingBitRate(10_000_000)`. Leave the recorder's 50 MB storage guard as a backstop.
- Emit `CameraReady` when `cameraInfo.cameraState` first reaches OPEN. Ignore the value delivered while subscribing: it still describes the previous opening. Map state errors: `CAMERA_IN_USE`, `MAX_CAMERAS_IN_USE` -> InUse; `CAMERA_DISABLED`, `DO_NOT_DISTURB_MODE_ENABLED` -> Disabled; others -> Unknown. Ignore `ERROR_OTHER_RECOVERABLE_ERROR` (CameraX retries; the 10 s and 5 s timeouts cover failure). Bind exceptions: no back camera -> NoCamera, else Unknown.
- `start`: `recorder.prepareRecording(context, FileOutputOptions.Builder(file).build())`; `withAudioEnabled()` only if RECORD_AUDIO is granted; `start(mainExecutor, listener)`. **Keep a strong reference to `Recording`**; if garbage collected, recording stops.
- Map events: Start -> Started; Status -> Progress (`recordingStats.recordedDurationNanos`, passed on at most every 200 ms of recording); Finalize -> Finished: NONE -> Requested, INSUFFICIENT_STORAGE -> StorageFull, SOURCE_INACTIVE -> SourceLost, NO_VALID_DATA -> NoData, others -> EncoderError.
- `stop()` ends the `Recording`. **Do not unbind until Finalize arrives**; the session closes the camera afterwards.
- Rotation: a `DisplayManager.DisplayListener` sets `targetRotation` on both use cases. It is needed because a 180 degree flip causes no configuration change. During a recording CameraX applies the video value only to the next recording.
- Events go through `Channel(UNLIMITED).receiveAsFlow()`.

### AndroidPermissionGateway

`attach(activity)` in `onCreate` registers `RequestMultiplePermissions`; detach in `onDestroy`. After a request, not granted and `shouldShowRequestPermissionRationale == false` means PermanentlyDenied. Dismissing the first dialog looks the same to Android, so that screen also offers "Try again". Settings: `ACTION_APPLICATION_DETAILS_SETTINGS`.

## 6. Android app module

- **Manifest**: `CAMERA`, `RECORD_AUDIO`; `uses-feature camera.any required=true`; `allowBackup="false"`. Activity: `exported`, `launchMode="singleTask"`, `screenOrientation="fullSensor"`, `resizeableActivity="true"`, and
  `configChanges="orientation|screenSize|smallestScreenSize|screenLayout|keyboard|keyboardHidden|navigation|uiMode|density|fontScale|locale|layoutDirection"`.
  This matters: an Activity recreation sends ON_STOP, which would end a recording, for example when dark mode switches on at sunset.
- **AppContainer** (created by the Application): the composition root. Builds files, repository, recorder, permission gateway, `CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)` and the session; launches `recoverInterrupted()` then `refresh()`. Logs each phase or notice change with `Log.i("DashCam", ...)`, limited to once per 5 s for elapsed time. The tests rely on this tag.
- **MainActivity**: `enableEdgeToEdge` with dark transparent bars; attach the permission gateway; `setContent { DashCamApp(dependencies, platformViews) }`.
- **Debug-only launch extras** (ignored unless `BuildConfig.DEBUG`), read in `onCreate` before the session is created: `--el min_free_start`, `--el min_free_continue`, `--ez system_rotation true` (uses `SCREEN_ORIENTATION_UNSPECIFIED` so adb can rotate the screen).
- **AndroidPlatformViews** implements:

```kotlin
interface PlatformViews {
    @Composable fun CameraPreview(modifier: Modifier)
    @Composable fun VideoPlayer(recordingId: String, onError: () -> Unit, modifier: Modifier)
    @Composable fun BackHandler(enabled: Boolean, onBack: () -> Unit)
}
```

  Interface slots are used instead of `expect/actual`, so shared code compiles for iOS without stubs. `CameraPreview` uses `CameraXViewfinder` with `ContentScale.Crop`. It must be in the composition while the camera is opening: CameraX reports OPEN only once the preview surface exists, so the screen covers it with the opening message instead of leaving it out. `VideoPlayer` uses ExoPlayer + `PlayerView` in an `AndroidView`: auto-play, pause on ON_STOP, release on dispose, screen kept on while the player is open (otherwise the phone sleeps during a long video), `onPlayerError` -> `onError`.

## 7. Presentation

- `AppDependencies(session, repository, permissions)` holds domain types only.
- `RecordViewModel` combines session and permission state into `RecordUiState` (`NeedsPermission(permanent)`, `Camera(phase, notice, micMissing)`). `RecordScreen` uses `LifecycleStartEffect` to report visible/hidden, covering both backgrounding and navigation, and `LifecycleResumeEffect` to re-read permissions after Settings. `cameraWanted = visible && camera granted`.
- `GalleryViewModel` exposes recordings, the item awaiting delete confirmation, and a delete error; calls `refresh()` when opened. Thumbnails load per visible item and decode with `ByteArray.decodeToImageBitmap()` off the main thread.
- Navigation: a `rememberSaveable` value (`Record`, `Gallery`, `Player(id)`); no navigation library.
- Keep the screen on with common `Modifier.keepScreenOn()` only in Starting, Recording and Stopping. (The player keeps the screen on by itself, section 6.)

### Look

Always dark, for night driving. Material3 `darkColorScheme` with:

| Role | Colour | | Role | Colour |
|---|---|---|---|---|
| Background | `#0E1113` | | Text | `#F2F4F5` |
| Surface (cards) | `#1A1F23` | | Secondary text | `#A9B2B8` |
| Record / destructive | `#E5383B` | | Accent (buttons) | `#8FD3FF`, text `#06202E` |
| Overlay behind text on preview | black 60% | | Warning | `#FFC857` |

Minimum touch target 48 dp. No endless animation: it distracts, uses battery, and stops `uiautomator` from finding an idle screen. Icons are drawn shapes or text.

### Record screen

Preview fills the whole screen, edge to edge. Controls stay inside `WindowInsets.safeDrawing`.

```
PORTRAIT                      LANDSCAPE
+----------------------+      +-----------------------------------------+
| [* 00:12:34]         |      | [* 00:12:34]                 |          |
| [No sound]           |      | [No sound]                   |  (STOP)  |
|       preview        |      |            preview           |          |
|  [notice]            |      |  [notice]                    | [Gallery]|
| [Gallery]  (STOP)    |      +-----------------------------------------+
+----------------------+
```

- Portrait: bottom control strip 168 dp high, record button centred, Gallery at start. Landscape (width > height): strip 168 dp wide at the end edge, record button centred, Gallery at the bottom.
- **Record button: 104 dp**, white 4 dp ring. Idle: red disc. Recording: red 44 dp rounded square. It must not move between idle and recording. Descriptions: "Start recording" / "Stop recording".
- Timer: 40 sp bold, tabular digits, `HH:MM:SS`, red dot, on the dark overlay; visible only while recording or stopping.
- Gallery: 56 dp high text button; 38% alpha and disabled unless Ready, Failed or CameraOff.

| State | Display |
|---|---|
| Needs permission | "Camera access needed", "Colmena uses the camera to record and the microphone for sound. Videos stay on this phone." **Allow access**. Gallery still reachable. |
| Permanently denied | "Camera access is turned off", **Open settings**, secondary **Try again** |
| Opening | Dark background, "Starting camera..." |
| Ready | Preview, red disc; "No sound" label if microphone is missing (tap requests it, or opens settings if permanently denied) |
| Starting / Stopping | Button disabled at 50%; Stopping shows "Saving..." |
| Failed | InUse "Another app is using the camera"; Disabled "The camera is turned off on this phone"; NoCamera "No back camera found"; others "The camera stopped working"; **Try again** |

Notices are a bar above the controls. Saved(User) hides after 4 s; others stay until tapped or a new recording starts.

| Notice | Text |
|---|---|
| Saved: User / Background | "Video saved" / "Recording stopped when you left the app. Video saved." |
| Saved: LowStorage / CameraLost, Error | "Storage is almost full. Recording stopped and saved." / "Recording stopped unexpectedly. Video saved." |
| NotSaved | "Recording stopped before any video was captured." |
| StorageLowCannotStart / StorageUnavailable | "Not enough free space. Delete some videos to record." / "Phone storage is not available." |

### Gallery and player

- Top bar: Back, "Videos", count. `LazyVerticalGrid(GridCells.Adaptive(300.dp))`: one column in portrait, two or more in landscape; 12 dp gaps.
- Card: 16:9 thumbnail 128 dp wide, date "22 Dec 2026, 17:42", then "12:34 | 940 MB"; 48 dp delete button described as "Delete video from <date>". Damaged file: grey thumbnail, "Can't be played", not tappable; delete still works.
- States: loading; storage unavailable ("Phone storage is not available.", **Try again**); empty ("No videos yet", "Videos you record will appear here", **Record**); list.
- Delete dialog: "Delete this video?", "<date>, <duration>. This can't be undone.", **Delete** (red) / **Cancel**. Failure: "Couldn't delete the video."
- Player: black, video fitted, standard Media3 controls, Back and date on top. On error: "This video can't be played", Back.

## 8. Unit tests

`./gradlew :domain:jvmTest :data:testAndroidHostTest :presentation:testAndroidHostTest :androidApp:testDebugUnitTest`

Session tests use `runTest`, virtual time and fakes. Cover **every row** of the transition table, in particular:

1. Normal start, progress, stop; exactly one commit.
2. Double start makes one draft; repeated stop is harmless.
3. Leaving during Starting (before and after `recorder.start`), Recording, Stopping; returning during Stopping.
4. Low storage before start and during recording.
5. Unrequested Finished for each cause; camera failure; progress stall; both stop timeouts.
6. Late events for an old draft are ignored; commit returning null or throwing.

Repository (temporary directory, fake inspector): name round trip and foreign names; sort order; pending files never listed; each commit rule; recovery skips the active draft; delete. ViewModels: permission mapping, wanted = visible && granted, delete confirm/cancel/fail. Format: 0 s, 59:59, over 1 h, over 24 h, KB/MB/GB.

## 9. On-device tests

Device `<serial>`: POCO X3 NFC, LineageOS 22.2, Android 15. **It is the user's personal phone.** Touch only the test app `com.kasahiro.colmena.debug`, never `com.kasahiro.colmena` or `dev.dashcam.poc`, which the user records with (PLAN-V5 section 0); no global wipes, no changes to other apps; restore every setting. If the phone is locked, ask the user to unlock it. Delete pulled footage when finished: it shows the user's surroundings.

```bash
A="adb -s <serial>"; P=com.kasahiro.colmena.debug; T=$(mktemp -d)
D=/sdcard/Android/data/$P/files/Movies/recordings
launch(){ $A shell am force-stop $P; $A shell am start -W -n $P/dev.dashcam.poc.MainActivity "$@"; sleep 3; }
shot(){ $A exec-out screencap -p > $T/$1.png; }
# tap the centre of the node whose text/description contains $1 (idle screens only)
tap(){ $A shell uiautomator dump /sdcard/dc.xml >/dev/null; $A exec-out cat /sdcard/dc.xml > $T/ui.xml; $A shell rm /sdcard/dc.xml
  read x y < <(python3 - "$1" "$T/ui.xml" <<'PY'
import re,sys
for n in re.findall(r'<node[^>]*>',open(sys.argv[2]).read()):
    if sys.argv[1] in n:
        a,b,c,d=map(int,re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',n).groups()); print((a+c)//2,(b+d)//2); break
PY
); $A shell input tap $x $y; }
log(){ $A logcat -d -s DashCam:I AndroidRuntime:E | tail -${1:-20}; }
check(){ ffprobe -v error -show_entries stream=codec_name,width,height,avg_frame_rate:stream_side_data=rotation:format=duration,size -of default=nw=1 "$1"; ffmpeg -v error -i "$1" -f null -; }
```

The timer keeps the screen changing, so `uiautomator dump` may fail while recording. Note the record button's coordinates while idle and reuse them to stop. Clear only our evidence between tests by checking timestamps; do not clear the system log.

| # | Test | Steps | Pass |
|---|---|---|---|
| 1 | Install, first permission | `$A install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk`; launch; Allow access; allow in the system dialog | Rationale first; preview appears and is upright |
| 2 | Record 20 s | tap Start recording; wait 20 s; tap the same point; `$A pull $D $T/` | `check`: h264, 1920x1080, aac, 24 fps or more, duration 20 s +/- 1.5, no decode errors |
| 3 | Gallery | record 3 clips of different lengths; open Videos | Count equals `ls $D | wc -l`; newest first; thumbnail, date, duration, size agree with ffprobe/`ls -l` |
| 4 | Play, delete | tap item; Back; delete -> Cancel; delete -> Delete | Plays; Cancel keeps the file; Delete removes only that file; deleting all shows the empty state |
| 5 | Home while recording | record 10 s; `input keyevent KEYCODE_HOME`; wait 5 s; `ls` both directories; reopen | Pending is empty, file is valid, notice shown, preview returns, not recording |
| 6 | Screen off | as 5 with `KEYCODE_POWER` (user may need to unlock) | As 5 |
| 7 | Process kill | record 20 s; `am force-stop $P`; launch; pull | One new item, playable, duration 17 s or more, pending empty |
| 8 | Rotation while recording | see below | Same process and one file; elapsed keeps rising; controls correct in both; ffprobe rotation matches the starting orientation |
| 9 | Landscape recording | start in landscape | Plays upright and landscape |
| 10 | Permission denied | `$A shell pm revoke $P android.permission.CAMERA` (kills our app), then `$A shell pm clear-permission-flags $P android.permission.CAMERA user-set user-fixed` (otherwise Android counts the first denial as the second); launch; Allow access; Don't allow; twice | First denial can ask again; second shows Open settings; Gallery still opens |
| 11 | Return from Settings | from 10, Open settings; grant (by hand, or `pm grant` while Settings is open); Back | Preview starts without restarting the app |
| 12 | No microphone | revoke RECORD_AUDIO; launch; record 5 s | "No sound" shown; file has video and no audio stream. Grant again afterwards |
| 13 | Low storage, start | `launch --el min_free_start 999999999999`; Start | Message shown, no file in either directory |
| 14 | Low storage, recording | `F=$(( $($A shell df -k /data | awk 'NR==2{print $4}')*1024 - 60000000 ))`; `launch --el min_free_continue $F`; record up to 2 min | Stops by itself, notice shown, file valid |
| 15 | Camera taken | While recording, the user opens another camera app | Recording saved; returning works or shows Try again |
| 16 | Quick taps | start then stop at once; 5 rapid taps | No crash, no stuck state, pending empty |
| 17 | Screen stays on | the phone is set to stay awake while charging, so first set `settings put global stay_on_while_plugged_in 0` and restore it (15) afterwards; record longer than the 60 s screen timeout | `dumpsys power \| grep mWakefulness` is Awake, still recording |
| 18 | Longer run | record 15 min | Valid; elapsed within 2 s of ffprobe; no growing lag; memory steady (`dumpsys meminfo $P`) |
| 19 | Crash check | `log 200` after all tests | No `AndroidRuntime` entry for our app |

Portrait and landscape are equally important. Each row is checked once per orientation, using `--ez system_rotation true` and `wm user-rotation lock 0` (portrait) or `1` (landscape):

| # | Test | Pass, in portrait and in landscape |
|---|---|---|
| 20 | Record screen, idle and recording | Preview upright and not stretched; all controls visible and inside the safe area |
| 21 | Clip recorded entirely in one orientation | Portrait: 1920x1080 with rotation -90 (shown as 1080x1920); landscape: 1920x1080, no rotation. The frame matches the preview; the player shows it upright, fitted, not cropped |
| 22 | Gallery list, empty state, delete dialog, player | Nothing cut off or overlapping; thumbnails of portrait and landscape clips upright |
| 23 | Turn during recording | Portrait to landscape, and landscape to portrait: one valid file each, with the starting orientation from first to last frame |
| 24 | Turn while idle, then record (rotations 1, 3, 0) | Preview follows; the file has the new orientation. 1 to 3 is the 180 degree flip |

Do not use `pm clear` or uninstall once the user has recordings worth keeping: both delete them.

Rotation (test 8), restoring what was there before:

```bash
R0=$($A shell settings get system user_rotation); AR0=$($A shell settings get system accelerometer_rotation)
trap '$A shell settings put system user_rotation $R0; $A shell settings put system accelerometer_rotation $AR0' EXIT
launch --ez system_rotation true          # then start recording
$A shell wm user-rotation lock 1; sleep 5; shot land; $A shell wm user-rotation lock 0; sleep 5; shot port
```

At planning time both settings were `0`. Because this uses the debug switch, the user should also **turn the phone by hand** once with a normal launch to confirm `fullSensor`, including a 180 degree landscape flip.

## 10. Implementation order

Each step ends with a passing build.

1. Gradle skeleton of four modules. Create the wrapper with `~/.gradle/wrapper/dists/gradle-9.9.4-bin/*/gradle-9.9.4/bin/gradle wrapper --gradle-version 9.8.1`. `local.properties` holds `sdk.dir` and is git-ignored.
2. `:domain` contracts, `RecordingSession`, all its tests.
3. `:data` files and repository with tests, then CameraX recorder and permissions.
4. `:presentation` theme, formatting, ViewModels with tests, then screens.
5. `:androidApp` container, activity, platform views. Install; run tests 1-4.
6. Full checks, then all device tests:

```bash
./gradlew :domain:jvmTest :data:testAndroidHostTest :presentation:testAndroidHostTest :androidApp:testDebugUnitTest :androidApp:lintDebug :androidApp:assembleDebug
./gradlew :domain:compileKotlinIosArm64 :domain:compileKotlinIosSimulatorArm64 :presentation:compileKotlinIosArm64 :presentation:compileKotlinIosSimulatorArm64
# dependency rule: each must print nothing
grep -rnE '^import (android|androidx|java|javax)\.' domain/src
grep -rnE '^import (android|java|javax)\.|dev\.dashcam\.poc\.data' presentation/src/commonMain
grep -rn 'dev\.dashcam\.poc\.presentation' data/src
./gradlew --stop      # stops only this Gradle version's daemons
```

A Gradle 9.9.4 daemon that belongs to the user may be running; leave it alone.

## 11. Adding iOS later

Needs a Mac with Xcode. No change to `:domain` or to shared screens is expected.

1. `:data`: add the iOS targets and `iosMain` with
   - `VideoRecorder`: `AVCaptureSession` + `AVCaptureMovieFileOutput`; set `movieFragmentInterval` for crash safety; map session interruption notifications to `SourceLost`; use the rotation coordinator (iOS 17+) for orientation.
   - `RecordingRepository`: `NSFileManager` in Documents, excluded from backup; `AVAssetImageGenerator` for thumbnails. Move naming and commit rules to `commonMain` at that point.
   - `PermissionGateway`: `AVCaptureDevice` authorisation; iOS asks only once, so any denial is permanent.
2. `PlatformViews`: `AVCaptureVideoPreviewLayer` and `AVPlayerViewController` through UIKit interop; `BackHandler` does nothing.
3. A composition root exposing `MainViewController()`, a framework binary, and an `iosApp` Xcode project with camera and microphone usage descriptions.

These notes are from general knowledge of the APIs, not tested here.

## 12. Known limits

- Recording stops when the app is not visible, including for a navigation app or a full-screen call. This is the first thing to revisit (a foreground service on Android) if the user wants navigation alongside recording.
- Uninstalling the app deletes the videos; there is no export except USB/adb.
- After a kill or power loss, about the last second or more can be missing. Power loss itself is not tested.
- The muxer rewrites a growing index every second. Cost over several hours is unmeasured; test 18 covers 15 minutes only.
- The user can switch the camera or microphone off in Android quick settings; recordings are then black or silent and the app does not detect it.
- Only one phone model is tested. Heat in a sunny windscreen is not managed.
- Shared code compiles for iOS, but nothing has been linked or run there.
