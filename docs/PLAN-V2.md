# DashCam v2: background recording and settings

Amends [PLAN.md](PLAN.md). Written 2026-12-22 against the v1 source; implemented the same day, with the deviations marked *Implementation note*. Where the two differ, this document wins; everything else in PLAN.md still holds (versions, build settings, dependency rule, device rules).

## 1. What changes

1. **A recording the user started continues** when the app is minimised, the screen is off, or the app is swiped from Recents. It can be stopped from a notification.
2. **A Settings page** with video quality.
3. The gallery and settings can be used while recording.

| Topic | Decision |
|---|---|
| Idle in background | Camera released, no service, no wake lock. Only a running recording continues. |
| Mechanism | Foreground service, types camera + microphone, started while the app is visible and **before** the recorder starts |
| Preview | The app owns one preview surface for as long as the camera is open. Views only borrow it. Camera session and file are never touched by minimising or returning. |
| Service cannot start | Recording still works, but only while the app is visible, as in v1. The screen says so. |
| Recents swipe | Recording continues; the notification stays. Losing a drive to a stray swipe is worse. |
| "Stop" in Android's active-apps list | Android kills the process without warning. The file is recovered at next launch. |
| Default quality | High (1080p, 10 Mbit/s), as v1: number plates need detail |
| Picture-in-picture | Excluded. Recording does not need it, and it would cover the navigation map. |
| Camera taken by another app | Recording is saved and an alert is shown. No automatic restart. |
| New library versions | None |

**iOS: background recording cannot carry over.** Apple stops camera capture when an app leaves the foreground. The shared code expresses this through one domain port, `BackgroundCapture`: where it answers "not available", the session stops and saves on leaving, exactly as v1 did. There is no platform check in shared code.

## 2. Keeping the camera alive without a visible preview

This is the main risk. **It must be proven on the phone first (step 1 in section 10).**

### The problem in v1

`CameraXViewfinder` supplies a surface owned by the view. When its composition goes away (Gallery, Activity destroyed), that surface session ends. CameraX then needs a new surface, which `SurfaceRequest.invalidate()` documents as "will cause the camera to be reconfigured". A camera session needs all of its surfaces, so with no view to supply one, video could stall as well.

### Mechanism

`:data` owns a `SurfaceTexture`, created detached and independent of any view:

```kotlin
/** TextureView resizes the buffers of any texture it is given; the camera's size must win. */
class PreviewTexture(size: Size) : SurfaceTexture(/* singleBufferMode = */ false) {
    init { super.setDefaultBufferSize(size.width, size.height) }
    override fun setDefaultBufferSize(width: Int, height: Int) = Unit
}
class PreviewStream(val texture: SurfaceTexture, val bufferSize: Size, val sensorRotation: Int)
```

- `CameraXVideoRecorder` answers each `SurfaceRequest` **immediately**: create a `PreviewTexture(request.resolution)`, wrap it in a `Surface`, call `provideSurface`. In the result callback release both the surface and the texture, and nowhere else.
- It publishes `previewStream: StateFlow<PreviewStream?>` (null when closed) and `displayRotation: StateFlow<Int>`, replacing `surfaceRequests`.
- `AndroidPlatformViews.CameraPreview` shows a `TextureView` in an `AndroidView`, keyed on the stream: `setSurfaceTexture(stream.texture)` once, and a listener whose `onSurfaceTextureDestroyed` returns **false**. A later view, even in a new Activity, attaches to the same texture. Skip attaching if `texture.isReleased`.
- **During a recording never call** `bind`, `unbind`, `setSurfaceProvider`, `invalidate`, or change any target rotation.

*Implementation note:* on Android 15 `TextureView` puts a frame rate listener, which cannot be removed, on the texture it holds whenever it creates its layer. On a stream texture that keeps the Activity in memory for the rest of the recording. Two rules in `androidApp/.../CameraPreviewView.kt` avoid it. The stream is attached only in `onSurfaceTextureAvailable`, after the layer was made with an empty texture. And because a hidden window destroys only the layer, not the texture, the `TextureView` sits in a container that removes it while the window is hidden and adds it again afterwards, so it always starts with an empty texture. Measured on the test phone after record, Home, return, swipe from Recents: 1 Activity retained without the container, 0 with it. The frame listener is removed in `onSurfaceTextureDestroyed`, unless a newer view has borrowed the stream.

With no view attached, the camera keeps delivering frames and the queue drops old ones. Encoding uses a separate surface.

A `TextureView` needs its own transform, applied on every size or `displayRotation` change:

```kotlin
val swap = stream.sensorRotation % 180 != 0
val w = if (swap) buffer.height else buffer.width      // picture in the phone's natural position
val h = if (swap) buffer.width else buffer.height
val picture = RectF(0f, 0f, w, h).apply { offset(viewW / 2 - w / 2, viewH / 2 - h / 2) }
matrix.setRectToRect(RectF(0f, 0f, viewW, viewH), picture, Matrix.ScaleToFit.FILL)
matrix.postRotate(-90f * displayRotation, viewW / 2, viewH / 2)
val odd = displayRotation % 2 != 0
val scale = max(viewW / (if (odd) h else w), viewH / (if (odd) w else h))   // crop to fill
matrix.postScale(scale, scale, viewW / 2, viewH / 2)
```

Remove the `camera-compose` dependency.

### Evidence

| Claim | Source read |
|---|---|
| A view can hand back a texture without destroying it, and another view can adopt it | AOSP 15 `TextureView`: `releaseSurfaceTexture()` honours a `false` answer; `setSurfaceTexture()`. CameraX's own `TextureViewImplementation` keeps and re-attaches detached textures this way |
| An unread texture does not block the camera | AOSP 15 `SessionConfigurationUtils.cpp`: "Forcing asynchronous mode" for texture consumers. `Camera3OutputStream.cpp` skips the dequeue timeout for them because it "will disable the non-blocking (async) mode". `BufferQueueProducer.cpp` then marks queued frames droppable |
| Attaching a view would change the buffer size | AOSP 15 `TextureView.getTextureLayer()` calls `setDefaultBufferSize(getWidth(), getHeight())`; hence the override |
| Unbinding is the wrong tool | CameraX `PendingRecording.asPersistentRecording` docs: a persistent recording survives unbinding but gets no data until the stream is active again |

These are source readings, not a test on this phone, whose vendor camera code could behave differently.

**Result of step 1: the mechanism works, the fallback was not needed.** With a minimal service on the test phone, ten Home/return cycles and five minutes in the background gave one file each, with no camera reopening and a largest video gap of 0.10 s (0.033 s in the portrait runs). The preview was correct in all four display rotations and live after returning.

**If step 1 fails** (a video gap over 250 ms at a transition, or the recording ends): make recordings persistent, unbind only `Preview` when the app becomes invisible, and rebind it on return. That reconfigures the session, so a short gap is then accepted, limited to 1 s, and listed under known limits.

## 3. Foreground service (Android)

Checked against developer.android.com (foreground service types, launch, background-start restrictions, changes, user stopping, notification permission) and AOSP 15.

**Manifest additions**

```xml
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_CAMERA" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MICROPHONE" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
<uses-permission android:name="android.permission.WAKE_LOCK" />
<service android:name=".recording.RecordingService" android:exported="false"
    android:foregroundServiceType="camera|microphone" android:stopWithTask="false" />
```

**By version**

| API | Rule | Handling |
|---|---|---|
| 28-29 | No camera/microphone type | `startForeground(id, notification)` |
| 30+ | Types must be declared; access needs a start while in use | Pass `CAMERA`, plus `MICROPHONE` **only if** sound is recorded |
| 31+ | Foreground start from background is forbidden; notification may be delayed 10 s | Always start while visible; `FOREGROUND_SERVICE_IMMEDIATE` |
| 33+ | Notifications need permission; users can stop the app from the system list | Section 4; recovery at launch |
| 34+ | Type permissions required, missing runtime permission throws `SecurityException`; ongoing notifications can be dismissed | Type matches granted permissions; repost on dismissal |
| 35-36 | New time limits apply to other types (`dataSync`, `mediaProcessing`) only | Nothing needed |

**Rules**

- Start with `context.startService`, not `startForegroundService`. The app is visible, so it is allowed, and a failure cannot trigger the "did not then call startForeground" crash.
- Catch `RuntimeException` around both `startService` and `startForeground`: log, stop the service, report unavailable. The controller also gives up after 2 s.
- *Implementation note:* a restricted app gets no error from `startForeground`; Android just ignores it. From API 30 on the service therefore checks `foregroundServiceType` afterwards and reports unavailable if it is 0. Tested with `cmd appops set $P START_FOREGROUND ignore` (then `default`).
- `START_NOT_STICKY`: a restarted service could not get the camera back.
- Hold one partial wake lock (`DashCam:recording`) from a successful start until `onDestroy`, without a timeout. A foreground service alone does not keep the processor awake with the screen off.
- After a Recents swipe Android marks the process "waiting to kill" and may kill it once the service ends. The service must therefore be released **after** the file is committed.
- If the service is created with no `AppContainer` in the process, it stops itself.

**Orientation.** The file keeps the orientation it started with. Other apps can rotate the display while we are in the background, so `rotationListener` updates `displayRotation` always, but the video target rotation only when nothing is recording; apply the current value when a recording ends.

**Screen.** `keepScreenOn` applies to the Record screen while recording. The recording bar on the other screens sets it, and shows "Keep this app open to record", only without the background permit.

## 4. Notifications

**Recording** (channel "Recording", low importance, ongoing, category service):

- Title "Recording", or "Recording without sound"; elapsed time by `setUsesChronometer(true)` with the start time, so no updates are needed; "Saving..." while stopping.
- Tap opens `MainActivity`. One action, **Stop**: an immutable service `PendingIntent` that calls `session.stop()`.
- A delete intent makes the service post it again. Recording must never be hidden; Android's green camera indicator (Android 12+) is also never suppressed.

**Alert** (channel "Recording problems", default importance): posted when a recording ends for any reason other than the user, or could not be saved yet, while the app is not visible. Same text as the in-app notice. Removed when the app opens.

**Permission** (Android 13+): requested in the same "Allow access" step as camera and microphone, never while driving. The explanation gains: "Notifications show when a recording is running and let you stop it." If denied, recording works the same: Android still lists the app among active apps, and the Settings page offers to turn notifications on.

## 5. Domain

```kotlin
/** Lets a recording continue while the app is not visible, where the platform permits it. */
interface BackgroundCapture {
    /** Call while visible, before recording. False: the recording must stop when the app is left. */
    suspend fun acquire(withAudio: Boolean): Boolean
    fun release()                              // idempotent
}

enum class VideoQuality(val key: String, val videoBitsPerSecond: Int) {
    High("high", 10_000_000), Standard("standard", 5_000_000), SpaceSaver("space_saver", 2_000_000);
    val bytesPerHour: Long get() = (videoBitsPerSecond + 128_000L) * 3_600 / 8
}
data class AppSettings(val videoQuality: VideoQuality = VideoQuality.High)
interface SettingsRepository {
    val settings: StateFlow<AppSettings>       // correct from the first read
    suspend fun setVideoQuality(quality: VideoQuality)
}
interface CameraCapabilities { suspend fun supportedQualities(): Set<VideoQuality> }

enum class AppPermission { Camera, Microphone, Notifications }
data class PermissionState(
    val camera: PermissionStatus, val microphone: PermissionStatus,
    val notifications: PermissionStatus,       // Granted where no permission is needed
)
interface PermissionGateway {
    fun current(): PermissionState
    suspend fun request(permissions: Set<AppPermission>): PermissionState
    fun openAppSettings()
}
```

Other changes:

- `VideoRecorder.openCamera(quality: VideoQuality)`.
- `Phase.Recording(elapsedMs, hasAudio, continuesInBackground: Boolean)`.
- `RecordingSession` gains `background: BackgroundCapture` and `settings: StateFlow<AppSettings>`, and a new input `setAppVisible(visible)`. `setCameraWanted` now means: Record screen shown, app visible, camera permission granted.
- `Attempt` gains `holdsBackground`; the session remembers `openedQuality`.

### Complete state machine

"**Finish**" always runs in this order: commit (or discard) the draft; set the notice; then
- camera not wanted -> `closeCamera()` -> CameraOff
- else camera problem -> `closeCamera()` -> Failed
- else quality setting differs from `openedQuality` -> `closeCamera()`, `openCamera(new)` -> Opening
- else -> Ready;

and **last**, `background.release()`.

| Phase | Input | Action -> next phase |
|---|---|---|
| CameraOff | wanted = true | `openCamera(setting)` -> Opening |
| Opening | CameraReady | -> Ready |
| Opening | CameraFailed(p) / 10 s | `closeCamera()` -> Failed(p / Timeout) |
| Opening, Ready, Failed | wanted = false | `closeCamera()` -> CameraOff |
| Ready | CameraFailed(p) | `closeCamera()` -> Failed(p) |
| Ready | quality setting changed | reopen -> Opening |
| Failed | retry() | `openCamera(setting)` -> Opening |
| Ready | start() | clear notice -> Starting at once. Then in order: free space, `createDraft()`, `background.acquire()`, `recorder.start()` |
| Starting | free < minFreeToStart | notice StorageLowCannotStart, Finish |
| Starting | storage error / 5 s before the draft exists | notice StorageUnavailable, Finish |
| Starting | acquire returns false | continue with `holdsBackground = false` |
| Starting | stop(), before `recorder.start()` | discard, Finish without notice |
| Starting | app not visible, before acquire has succeeded | discard, Finish without notice |
| Starting | app not visible, `holdsBackground` | continue |
| Starting | stop(), after `recorder.start()` | `recorder.stop()` -> Stopping(User) |
| Starting | CameraFailed, before `recorder.start()` | discard, Finish with that problem |
| Starting | CameraFailed / 5 s, after `recorder.start()` | `recorder.stop()` -> Stopping(CameraLost / Error) |
| Starting | Started | -> Recording(0, hasAudio, holdsBackground) |
| Starting, Recording | wanted = false | remember only |
| Recording | Progress | update time; every 5 s of recording check free space |
| Recording | free < minFreeToContinue | `recorder.stop()` -> Stopping(LowStorage) |
| Recording | stop() (button or notification) | `recorder.stop()` -> Stopping(User) |
| Recording | app not visible, `holdsBackground` | **continue** |
| Recording | app not visible, not `holdsBackground` | `recorder.stop()` -> Stopping(Background) |
| Recording | CameraFailed / no Progress for 5 s | `recorder.stop()` -> Stopping(CameraLost) |
| Starting, Recording | Finished, not requested | StorageFull -> LowStorage, SourceLost -> CameraLost, others -> Error; Finish |
| Stopping | Finished | notice Saved or NotSaved(reason), Finish |
| Stopping | 5 s without Finished | `closeCamera()`; 5 s later Finish with problem Timeout |
| Stopping | CameraFailed | remember the problem for Finish |
| Stopping | wanted or visible changes | remember only |
| any | event for another draft, or anything not listed | ignore |

The app being not visible while Starting after `recorder.start()` without `holdsBackground` is treated as in Recording: -> Stopping(Background). The 5 s Starting timeout restarts when the draft exists, so a slow service start is not mistaken for a storage fault. If an attempt is cancelled while `acquire` is still running, call `release()` when it returns. CameraLost still ends in Failed when the camera is wanted, so the user can retry.

*Implementation notes:*

- If `acquire` is still running 5 s after the draft exists, the draft is discarded and the attempt Finishes with notice NotSaved(Error).
- A new attempt waits until the `acquire` of a cancelled earlier one has returned; otherwise that one's late `release()` would take away the new permit.
- A quality change while Opening is applied when the camera reports ready, by the same check as in Finish.

*Changes after the review of v2:*

- The app becoming not visible is ignored while Stopping, with or without a permit; the first reason stays.
- If `commit()` throws, the notice is `SavedLater`, not NotSaved: the footage still exists. The gallery refreshes itself at once and shows a message with a retry while the video is missing; when the video appears in the list, the session replaces the notice with `Saved`. The draft stops counting as active, and the next `refresh()` (opening the gallery) or launch saves it.
- The first specific camera problem is kept through Stopping and shown afterwards; Unknown and Timeout are only used when nothing better was reported.
- `Progress` carries `hasAudio`, read from CameraX's audio state, so sound lost during a recording shows on screen and in the notification.
- An unreadable file under 256 KB is read three times, 200 ms apart, before it is deleted. Failed reads are not cached.
- The value of the camera state delivered while subscribing is ignored completely; it always describes the previous opening.
- Each service start carries a token, so a start that comes too late neither counts for the next request nor stops its service.

## 6. Where the code goes

| Module | New or changed |
|---|---|
| `:domain` | `BackgroundCapture.kt`, `Settings.kt` (settings, quality, capabilities); changed session, state, recorder, permission files |
| `:data` | `PreviewStream.kt`; `PreferencesSettingsRepository.kt`; changed recorder (also implements `CameraCapabilities`) and permission gateway (remember requests per permission; closing the dialog without an answer does not count as a denial) |
| `:androidApp` | `recording/RecordingService.kt`, `recording/ServiceBackgroundCapture.kt` (implements the port), `recording/RecordingNotifications.kt`, `recording/RecordingAlerts.kt`; `CameraPreviewView.kt`; changed container, manifest, platform views |
| `:presentation` | `settings/SettingsViewModel.kt`, `settings/SettingsScreen.kt`, `RecordingBar.kt`; `TopBar.kt` moved out of `gallery/`; changed app, record screen, strings, dependencies |

The service is an outer-layer mechanism: it links to the Activity and shows UI text, so it lives in `:androidApp`. It contains no recording rules. The dependency rule is unchanged, and `:domain` still has no Android type.

`DashCamApp` reports `setAppVisible` with a `LifecycleStartEffect` at the root. `RecordingAlerts` learns visibility from `MainActivity.onStart/onStop`.

## 7. Settings

**Presets** (CameraX quality, falling back downwards, then to the nearest available):

| Name | Text | Video | Per hour, with sound |
|---|---|---|---|
| High | 1080p. Best for reading number plates | 10 Mbit/s | about 4.5 GB |
| Standard | 720p. Good detail, half the space | 5 Mbit/s | about 2.3 GB |
| Space saver | 480p. Longest recording time | 2 Mbit/s | about 957 MB |

- Each preset also shows "Room for about 4 h 50 min": `(freeBytes - minFreeToContinue) / bytesPerHour`, never negative; omitted if free space cannot be read.
- **Unsupported resolution:** `Recorder.getVideoCapabilities(cameraInfo).getSupportedQualities(SDR)`, read without opening the camera. The preset is disabled with "Not available on this phone". A stored but unsupported value still records through the fallback. If the capabilities cannot be read, every preset is offered, because the fallback makes that harmless. This phone's media profile lists all three.
- **Changing it while recording** affects the next recording; the page shows "Applies to your next recording" for as long as a recording runs. CameraX fixes the bit rate when its `Recorder` is built, so the camera is reopened after the current recording (state machine).
- **Storage:** `SharedPreferences` file `settings`, value = `key`; unknown value -> default. It is read synchronously, so the first camera opening already has the right quality. DataStore would add a dependency for one value.
- **Bit rate:** CameraX passes the requested value to the encoder, clamped to its supported range (`EncoderImpl.clampBitrateIfNotSupported`). Whether this phone's encoder respects it is device test 34.

**Screen.** Route `Screen.Settings`. Top bar with Back and "Settings"; section "Video quality" as an adaptive grid (`GridCells.Adaptive(300.dp)`, as in the gallery): one column in portrait, two or more in landscape. The whole card, at least 72 dp high, is one radio option; the selected one has a 2 dp accent border and a filled radio mark. A second section, "Recording notification", appears **only** when notifications are denied: "Turn on to see and stop a recording from other apps", button **Turn on** (request, or phone settings if permanently denied). Nothing else is on the page.

**Record screen**

- New **Settings** button, same style as Gallery: right end of the strip in portrait, top of the strip in landscape. The record button does not move.
- Gallery and Settings are always enabled. Remove the Back hint: Back now leaves the app and recording continues.
- If `continuesInBackground` is false: warning label "Keep this app open to record".
- Gallery and Settings show a 48 dp bar while recording: red dot, "Recording 00:12:34", tap to return.

### Later features (not built, no placeholders)

- **Other storage destinations:** another `RecordingRepository` implementation, or an uploader observing finished recordings; the choice becomes a field in `AppSettings`.
- **Streaming:** a new domain port beside `VideoRecorder`, started by `RecordingSession`; the service already keeps the camera alive.
- Each brings its own section on the Settings page.

## 8. Unit tests

Session tests: again **every row** above. New cases:

1. Order: acquire after the draft, before `recorder.start`; release only after commit and camera close, exactly once, on every path.
2. App not visible: recording continues when held; stops with reason Background when not held; both cases during Starting.
3. acquire returns false or is still running when stop() arrives.
4. Record screen left while the app stays visible: recording continues, held or not.
5. Finish while not visible closes the camera; finish on another screen closes it too.
6. Quality changed while Recording: no reopen until finished, then exactly one; changed while CameraOff: used at next opening.

Replace these v1 tests: `leavingWhileRecordingSavesAndDoesNotResume`, `leavingAfterRecorderStartedSavesThenClosesCamera`, `leavingBeforeRecorderStartedClosesCamera`. Update the fakes, `cameraIsWantedOnlyWhenVisibleAndGranted` and `enablingSoundAsksOrOpensSettings`.

Others: settings repository (default, round trip, unknown key); settings ViewModel (unsupported preset, room left, note while recording, notification section); permissions requested per set; duration text for "4 h 50 min".

## 9. Device tests

Use the helpers, orientation method and personal-phone rules of PLAN.md section 9. Pulled videos are deleted afterwards. Add:

```bash
RP=/sdcard/Android/data/$P/files/Movies/recordings-pending
svc(){ $A shell dumpsys activity services $P | grep -E 'ServiceRecord|isForeground|types='; }
cam(){ $A shell dumpsys media.camera | grep "Client Package Name: $P"; }
wake(){ $A shell dumpsys power | grep 'DashCam:recording'; }
newest(){ $A shell ls -t $D | head -1 | tr -d '\r'; }
# largest gaps between frames, in seconds; video, then audio
gaps(){ for s in v a; do ffprobe -v error -select_streams $s:0 -show_entries packet=pts_time -of csv=p=0 "$1" | tr -d ',' | sort -n |
  awk -v s=$s 'NR>1&&$1-p>m{m=$1-p;at=p}{p=$1}END{printf "%s packets=%d end=%.2f maxgap=%.3f at %.1f\n",s,NR,p,m,at}'; done; }
```

**Continuous** below means: `check` shows no errors, video gap at most 0.25 s, audio gap at most 0.1 s, and both tracks end within 0.5 s of each other. Duration alone is not enough.

**Rows marked P+L run once in portrait and once in landscape** (`launch --ez system_rotation true`, `wm user-rotation lock 0` / `1`, then restore).

| # | Test | Steps | Pass |
|---|---|---|---|
| 25 P+L | Home for minutes | record; note `pidof $P`; Home; wait 5 min; `svc; cam; wake`; return; wait 10 s; stop; pull | Foreground service with camera and microphone types (0xc0), camera client and wake lock present; same pid; preview live again and upright; one file, continuous, starting orientation |
| 26 P+L | Repeated leave/return | record; 10 times: Home 5 s, return 5 s | One file, continuous; `dumpsys media.camera` event log shows no camera reopening |
| 27 P+L | Other screens | while recording: Gallery, play an older video, delete another, Settings, back | Red bar shown on Gallery and Settings; one continuous file; preview returns |
| 28 | Rotate in background | record in portrait; Home; rotate to landscape and back; also open system Settings (`am start -a android.settings.SETTINGS`); return | Starting orientation throughout; continuous |
| 29 | Screen off | record; `KEYCODE_POWER`; 5 min; `KEYCODE_WAKEUP` (the user may need to unlock) | As 25 |
| 30 | Recents swipe | record; `KEYCODE_APP_SWITCH`; **check by screenshot that our card is in front**; swipe up; wait 60 s; `svc; cam`; launch without `force-stop`; stop | Still recording after the swipe; app shows the running time; one continuous file |
| 31 | Stop from notification | record; Home; `cmd statusbar expand-notifications`; screenshot; tap Stop; `cmd statusbar collapse` | Within 5 s: file in `$D`, `$RP` empty, `svc`, `cam`, `wake` all empty |
| 32 | Notification dismissed | swipe the notification away while recording | It returns; recording unaffected |
| 33 | Notifications denied | `pm revoke $P android.permission.POST_NOTIFICATIONS`; launch; record; Home 60 s; return | Records and continues normally; Settings offers "Turn on". Grant again |
| 34 P+L | Quality | with the phone still, facing the same detailed scene, 60 s per preset | 1080, 720, 480 lines; size falls at each step; no preset over 1.25 times its stated rate; frame rate and orientation correct |
| 35 | Quality during recording | change to Standard while recording High; stop; record again | First file 1080p and continuous, second 720p; the choice survives `force-stop` |
| 36 | No microphone | revoke RECORD_AUDIO; record; Home 60 s | Service type camera only (0x40); no audio track; no crash. Grant again |
| 37 | Low storage in background | test 14 with Home after 5 s | Saved, alert notification shown, service gone |
| 38 | Process death in background | record; Home; 30 s; `am crash $P`. Repeat with `cmd activity stop-app $P` | After launch the file is listed, playable, at most 3 s short |
| 39 | Idle in background | launch, do not record, Home, wait 5 s; also after a finished recording, and from Gallery and Settings | `svc`, `cam`, `wake` empty every time |
| 40 | Leave at once | tap record and press Home immediately, 5 times | Each time either a recording is running with its service, or nothing is running and `$RP` is empty; no crash |
| 41 | Long run | record 60 min, mostly minimised with the screen off | One continuous file; duration within 2 s of real time; steady memory; note the temperature (`dumpsys battery`) |
| 42 P+L | Layout | Settings page, Record screen with both buttons, red bar | Nothing cut off or overlapping |

**v1 tests:** 5 and 6 are **replaced** by 25 and 29. Test 15 now also expects the alert. Rerun 1, 2, 7, 8, 13, 14, 16, 17, 19 and 20-24, because the preview and the start sequence change.

**By hand, by the user** (these use personal apps or need the phone itself):

1. Navigation for 10 minutes, then music, while recording. Expect a complete video; music may be audible in it.
2. A phone call while recording. Expect continuous video; sound may be silent during the call.
3. Another camera app while recording. Expect the alert and a saved video.
4. A drive of 30 minutes or more on battery, without USB, with the screen off part of the time.
5. Turning the phone by hand with a normal launch, including upside-down landscape.

*Notes on method:*

- Home resets `user_rotation` on this phone, so after returning set `wm user-rotation lock` again before tapping by coordinates.
- The running time in the notification keeps `uiautomator` from finding an idle screen; locate our notification by screenshot and delete it at once.
- ffmpeg's null muxer rounds times to 1/30 s and then reports "non monotonically increasing dts". The files are fine: raw packet times always increase. `-fps_mode passthrough -enc_time_base:v 1:90000` avoids the messages.

## 10. Implementation steps

Start once v1 tests are finished, and keep a copy of that working v1 (the project is not in git).

1. **Prove section 2 first.** Preview texture and view only, plus the smallest possible service. Check the preview in all four rotations, then tests 25 and 26. Decide between the mechanism and its fallback here, before anything else is built.
2. `:domain`: ports, quality, state machine, tests.
3. `:data`: quality in the recorder, frozen rotation, capabilities, settings, permissions, tests.
4. `:androidApp`: full service, notifications, alerts, wiring. Tests 25-33, 36-40.
5. `:presentation`: settings, buttons, recording bar, texts, tests. Tests 34, 35, 42.
6. All checks from PLAN.md section 10, including iOS compilation and the dependency greps; rerun the listed v1 tests; test 41; then hand over the user's list.
7. Update `README.md` (background behaviour, settings, limits).

## 11. Known limits

- Background recording is Android only.
- Some manufacturers' battery savers kill background apps despite a foreground service. Only LineageOS on one phone is tested. The file is recovered, but recording does not resume.
- If another app takes the camera, recording ends and must be restarted by hand.
- During calls, or when another app has priority on the microphone, Android may record silence.
- With notifications denied there is no quick Stop button outside the app.
- The preview stream keeps running while minimised, which costs some battery. Removing it would risk gaps.
- Space saver records 720x480 on this phone, a slightly different shape from the preview.
- Bit rates are targets; actual sizes vary with the scene.
- Heat over long drives is noted in test 41 but not managed.
- Uninstalling still deletes all videos, and recording still stops when storage is low.
