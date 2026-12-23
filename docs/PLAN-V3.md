# Plan v3: zoom, and front + rear recording

Extends PLAN.md and PLAN-V2.md; everything not mentioned stays. **A (zoom) is independent and comes first. B (dual recording) builds on it.** The dependency rule does not change: CameraX types stay in `:data`.

---

# A. Zoom

## A1. Decisions

| Question | Decision |
|---|---|
| Control | A row of large preset buttons, plus pinch on the preview for values in between. No slider: it needs a precise drag at arm's length. |
| Presets | `1x 2x 3x 5x`, keeping only those inside the camera's range. If the camera's minimum is below 1, that value comes first (for example `0.6x`). |
| Zooming out below 1x | The main camera of the test phone cannot (range 1.0-10.0). Its ultra-wide lens is a separate camera, so it is offered as a **Wide** button that reopens the camera, and is locked during a recording. |
| While recording | Presets and pinch work at any time, with the recording continuing in the same file. |
| Saved | Yes, and applied each time the camera opens. |
| Pinch limit | The camera's range, capped at 10x. |

What the user sees:

| Device | Buttons | During a recording |
|---|---|---|
| Camera range starts below 1 | `0.6x 1x 2x 3x 5x` | All work without interruption |
| Range starts at 1, separate wide lens (expected on the test phone) | `Wide 1x 2x 3x 5x` | `Wide` disabled; if recording on Wide, the numbers are disabled and pinch is off. Tapping a disabled button shows "Stop recording to change lens" |
| Range starts at 1, no wide lens | `1x 2x 3x 5x` | All work; 1x is the widest view |

"Wide" carries no number, because this phone's reported lens data does not give a reliable one (A2).

## A2. Facts behind this

- **Zoom does not restart the camera.** CameraX 1.7.0 `ZoomControl` -> `ZoomCompat.applyAsync` only sets `CONTROL_ZOOM_RATIO` (Android 11+) or `SCALER_CROP_REGION` (older) on the running repeating request. The capture session and its outputs are untouched.
- **It applies to preview and recording**, since both are outputs of that same request. Seen on an emulator: a jump from 1x to 2x during a recording changed the picture inside one file, with no recording error. Smoothness on the phone still has to be measured (tests 44-46).
- **Zoom is lost when the camera is unbound.** `reset()` returns it to 1.0, also seen on the emulator. It must be set again after every bind.
- **`setZoomRatio` rejects values outside the range**, so the value is clamped first.
- **Lenses of the test phone** (`dumpsys media.camera`): id 0 main, range 1.0-10.0; id 21 rear ultra-wide, 4208x3120, in the public list, own range 1.0-10.0; id 22 rear, 1600x1200. The logical multi-camera (id 61) is hidden and also starts at 1.0. No camera reports less than 1.0.
- **The main camera's physical sensor size looks wrong** (14.8 mm wide with a 5.43 mm lens, about 107 degrees). Comparing lenses by that ratio, as `CameraInfo.intrinsicZoomRatio` is meant for, could rank the ultra-wide as the narrower one. So the wide lens is found by its own angle instead.
- **Quality:** above 1x this is a digital crop. The main sensor delivers 4624 pixels across, so a 1920-wide video starts to be enlarged above about 2.4x, and a 1280-wide one above about 3.6x. Beyond that the picture gets larger but not more detailed. Whether the camera driver really uses the full sensor for the crop is unverified; test 44 shows it.

**Finding the wide lens** (data layer, once): only when the main camera's minimum is 1.0 or more. Among `availableCameraInfos`, take rear cameras other than the default that support FHD and whose horizontal angle `2*atan(sensorWidth / (2*focalLength))` is at least 85 degrees; if several, the widest. Read the values with `Camera2CameraInfo`. On this phone id 21 gives about 97 degrees and lists 1920x1080; id 22 does not list it. If opening it fails, the adapter opens the main camera instead and reports `hasWideLens = false` in CameraReady; the session then uses 1x, and `Wide` stays hidden until the next launch.

*Implementation notes:*
- The angle alone picked the wrong camera. CameraX lists more cameras than expected: 61 (logical) and 100 repeat the main lens with its wrong sensor size, so they look 107 degrees wide, and recording from 61 takes the phone's camera service down for about 5 seconds. A wide lens must therefore also have a **shorter focal length than the main lens** (21: 1.86 mm; main, 61 and 100: 5.43 mm).
- A wide lens that reports a fault, or is not ready after 4 seconds, is replaced by the main lens. The main lens is opened 1 second later, because CameraX gives up on a camera opened before it notices that the service is gone; after that it waits for the service by itself. Tested with camera 61 as a really broken lens.
- A wide lens that fails after it was ready is not offered again either, so that "Try again" opens the main lens.
- The search runs until it gets an answer, normally once. An exception during it counts as "no wide lens" for that opening, so a faulty extra camera cannot block the main one.
- **Known limit:** a wide lens that opens and shows a picture but cannot record is not retired. Each attempt ends with "no video was captured", and the user has to choose `1x`. Telling a lens fault from an encoder fault would need a trial recording with the main lens, which is not worth it without a phone that has the problem.

## A3. Domain

```kotlin
sealed interface Zoom {
    data class Ratio(val value: Float) : Zoom      // main lens
    data object WideLens : Zoom                    // a separate camera, always at its own 1x
}
data class ZoomCapabilities(val min: Float, val max: Float, val hasWideLens: Boolean)

data class AppSettings(val videoQuality: VideoQuality = ..., val zoom: Zoom = Zoom.Ratio(1f))
// SettingsRepository: suspend fun setZoom(zoom: Zoom)

data class CameraConfig(val quality: VideoQuality, val zoom: Zoom)

interface VideoRecorder {
    fun openCamera(config: CameraConfig)
    /** Takes effect on the running camera, also while recording. Ignored while it is closed. */
    fun setZoomRatio(ratio: Float)
    ...
}
RecorderEvent.CameraReady(zoom: ZoomCapabilities)
SessionState(phase, notice, zoom: ZoomState?)      // null until the camera is ready
data class ZoomState(val current: Zoom, val capabilities: ZoomCapabilities)
```

`RecordingSession`:

- `setZoom(zoom: Zoom)`, main thread like the rest. Ignored unless the camera is Ready, Starting, Recording or Stopping.
  - **Ratio on the main lens:** clamp to the range, `recorder.setZoomRatio`, update the state. No phase change.
  - **Change of lens:** accepted only in Ready; closes and reopens the camera as a quality change does today.
- `settle()` reopens only if the quality differs, **never for a ratio**.
- *Implementation note:* the session reads the saved zoom once, when it is created, and owns it from then on. Comparing the lens with the settings in `settle()` would undo a lens change until it is saved.
- On CameraReady the session clamps the saved ratio to the range that came with the event.
- The session does not write settings. `RecordViewModel` calls `session.setZoom` for every change and `settings.setZoom` on a tap or when the pinch ends, so a pinch is not one disk write per frame.

## A4. Data

- `OpenCamera` also holds `cameraControl`. After `bindToLifecycle` and **before** moving the lifecycle to RESUMED, call `setZoomRatio(saved)`, so the first visible frame has the right zoom.
- `CameraControl.OperationCanceledException` from the returned future is normal (a newer value replaced it); log anything else.
- `Zoom.WideLens` binds the selector of the wide camera and sets ratio 1. `sensorRotation` must come from the camera that was bound, not from `DEFAULT_BACK_CAMERA`.
- `PreferencesSettingsRepository`: key `zoom`, value `wide` or the number as text. Missing or unreadable means `1.0`.

## A5. Record screen

New `ZoomControl` composable in the content area of `ControlsLayout`, against the control strip and centred on the record button. The record, Gallery and Settings buttons do not move.

- **Portrait:** a horizontal row directly above the strip. **Landscape:** a vertical column directly beside it, using the full safe height, because five buttons just fit on the test phone.
- Buttons 56 dp round, 8 dp apart, translucent dark background, 18 sp bold; the selected one is filled. Five need 312 dp. If less is available, drop `3x`, then `5x`.
- Between presets, the closest lower preset is selected and shows the real value, for example `2.4x`.
- `MessageBar` moves above the row (portrait) or keeps clear of the column (landscape), so neither covers the other.
- Pinch on the whole preview: `detectTransformGestures`, new ratio = current ratio x gesture zoom. On the wide lens it does nothing, also between recordings.
- Accessibility: "Zoom 2 times", with the selected state. Pinch is never the only way, since presets do the same job.
- Hidden until the camera is ready.

## A6. Unit tests

`RecordingSession`: ratio clamped below and above; ratio in Ready and Recording calls the recorder once, without close or open; ratio does not alter phase or elapsed time; saved ratio passed to `openCamera`; saved ratio outside a new range is clamped; lens change in Ready reopens once; lens change while Recording ignored; quality change still reopens; ratio ignored in CameraOff, Opening and Failed; saving the zoom causes no second call; saved wide lens with `hasWideLens = false` becomes 1x, without reopening again.
`RecordViewModel`: presets for ranges 1-10, 0.6-10, 1-2 and with a wide lens; label for 2.4; pinch saves once, at its end; lens buttons disabled while recording. `PreferencesSettingsRepository`: round trip of both kinds, bad value.

## A7. Device tests

Helpers and rules from PLAN.md and PLAN-V2.md section 9. **P+L** means once in portrait and once in landscape. The phone stands still, facing an object with clear edges at 2 m or more.

| # | Test | Steps | Pass |
|---|---|---|---|
| 43 | Wide lens opens | Ready; tap Wide; screenshot; record 10 s; pull | Visibly wider than 1x, upright, file has the chosen resolution, `check` clean. **If it cannot open or record, the Wide button must be hidden on this phone, and this result is reported** |
| 44 P+L | Zoom reaches the file | record 5 s each at 1x, 2x, 5x; pull; extract one frame each | An object's width grows 2x and 5x, each within 5 %; the frame shows the same section as a screenshot of the preview at that moment |
| 45 P+L | No gap | record 60 s, tapping 1x, 2x, 5x in turn every 3 s; pull; `gaps` | One file; largest video gap at most 0.10 s, audio 0.1 s; the event log of `dumpsys media.camera` shows no reopening |
| 46 | Pinch while recording | user pinches in and out for 20 s | Follows the fingers; label correct; continuous |
| 47 | Saved | set 3x; `am force-stop`; launch | 3x selected and first visible preview already at 3x |
| 48 P+L | Background | set 2x; record; Home 2 min; return; stop | Object size equal (within 2 %) in frames before, during and after |
| 49 | Quality change keeps zoom | 2x; Settings; other quality; back | Preview at 2x, button selected |
| 50 P+L | Reach and layout | screenshot at each preset, recording and idle | Record button at the same coordinates as before v3; nothing overlaps; buttons at least 48 dp |
| 51 | Lens locked | record; tap Wide | Message shown; recording continues, one file |

## A8. Steps

1. Domain types, session changes, fakes, tests of A6. The app behaves as before at 1x.
2. Data: `CameraConfig`, `setZoomRatio`, capabilities, persistence.
3. `ZoomControl` with presets, then pinch. Tests 44-50.
4. Wide lens: detection, reopening, lock. Tests 43 and 51. Last, so that a failure here does not hold up zoom.

---

# B. Front + rear recording

## B1. Decisions

| Question | Decision |
|---|---|
| Method | CameraX **composition mode**: both cameras drawn into **one picture and one file** |
| Layouts | **Inset** (default: the rear fills the picture, the front is in a corner) and **Split** (both next to each other). The default is one value, `AppSettings.dualLayout` |
| Offered | Only if the device reports a front + rear combination |
| Test phone | Settings shows the option greyed out: "This phone cannot use both cameras at the same time." Hiding it would look like a missing feature |
| Default | Rear only |

### One file or two

| | One composed file (chosen) | Two files |
|---|---|---|
| Gallery | One trip, one entry, plays in any player | Pairs must be linked, shown, deleted and played in sync |
| Encoder load | One encoder at the chosen quality | Two encoders on top of two cameras |
| Space | Same as rear only | About double |
| Audio | In the file | Belongs to one file, or both |
| Fault handling | Everything ends together, one file | Two recordings can end at different times |
| Drawback | Rear picture smaller in Split; layout cannot be changed afterwards | Both at full size |

The existing draft, commit, storage, service and gallery code works unchanged with one file. The drawback matters for number plates, which is why Inset exists.

## B2. Facts behind this (CameraX 1.7.0 source and an emulator run)

- Composition is used when both `SingleCameraConfig`s carry the **same** `UseCaseGroup` with exactly one `Preview` and one `VideoCapture`. No image capture or analysis is possible beside it.
- The bind fails without `FEATURE_CAMERA_CONCURRENT`, or if the pair is not in `availableConcurrentCameraInfos`.
- **`unbind(preview, videoCapture)`, which `closeCamera()` uses today, throws in this mode** (reproduced). `unbindAll()` is required, also before changing between one and two cameras.
- Android guarantees each camera only up to 1440p while both run ([CameraDevice](https://developer.android.com/reference/android/hardware/camera2/CameraDevice)). FHD fits.
- Each camera's 16:9 picture is scaled into its rectangle **without cropping**. A true half-and-half division would squash both. With equal scale in x and y, side by side leaves black areas.
- **A frame is drawn only when the front (second) camera delivers one.** If the front camera stops, the whole recording stops producing frames. If the rear stops, the video continues with a frozen rear picture.
- `cameraControl` of the bound camera is the **first** camera's. Rear must therefore be first, so that zoom acts on it. Confirmed: 2x changed only the rear part.
- The rotation is drawn into the picture. Preview frames arrive upright for the `Preview`'s own target rotation, with no rotation left to apply (`rotationDegrees=0`, `hasCameraTransform=false`).
- The front picture was not mirrored in the recorded file. The CameraX documentation says the video takes the preview's mirroring, which does not match. Test 57 decides; unmirrored is correct, since text stays readable.

## B3. Layouts

Scale and offset in CameraX units (centre is 0, edges are -1 and 1, y points up). Sizes for a 1920x1080 or 1080x1920 video.

| | Rear | Front | Result |
|---|---|---|---|
| Split, landscape | scale 0.64, offset (-0.36, 0) | 0.36, (0.64, 0) | side by side: 1229x691 and 691x389 |
| Split, portrait | 0.64, (0, 0.36) | 0.36, (0, -0.64) | rear above front: 691x1229 and 389x691 |
| Inset, both | 1.0, (0, 0) | 0.30, (0.66, 0.66), drawn on top | rear full size, front top right |

Split gives the rear more room than an equal division (960x540 each), so the road stays usable. Black fills the rest: about 46 % of the picture. That is the price of Split; Settings describes Inset as the sharper road view.

The preview shows exactly the composed picture, in the same shape. **In this mode the preview is fitted, not cropped to fill**, or the edges with the front picture would be cut off.

## B4. Domain

```kotlin
enum class CameraMode { RearOnly, FrontAndRear }
enum class DualLayout { Inset, Split }
// AppSettings gains cameraMode and dualLayout; CameraConfig gains dualLayout, null for the rear camera only
// CameraCapabilities: suspend fun supportsFrontAndRear(): Boolean
//                     suspend fun supportedQualities(mode: CameraMode): Set<VideoQuality>
CameraProblem.FrontCamera
```

- Mode or layout changed: reopen when not recording, like quality. During a recording they apply to the next one.
- Saved mode is `FrontAndRear` but the device does not support it: open rear only. The adapter decides this at open.
- With both cameras `hasWideLens` is false, and a saved `WideLens` opens as `Ratio(1)`; it returns with rear only, unless a ratio was chosen meanwhile. Zoom acts on the rear picture.
- **Failure of either camera ends the recording** as `CameraLost`: the file is kept, and the existing alert is raised in the background. The Failed screen names the front camera if it failed for no known reason and offers "Use rear camera only" beside Retry. There is no automatic restart in the background, because Android restricts starting camera access from there.
- The existing 5 s stall timeout already covers a front camera that stops silently. A rear camera that freezes without reporting an error is not detected (B8).

## B5. Data and preview

- **Support:** `FEATURE_CAMERA_CONCURRENT` and a pair in `availableConcurrentCameraInfos` with one rear and one front camera. Prefer the pair with the default rear camera. Bind with the selectors of those infos, not with `DEFAULT_*`.
- **Qualities:** those supported by both cameras. If the chosen one is not among them, the next lower one is recorded, or else the next higher, and Settings says which.
- **Bind:** `UseCaseGroup(preview, videoCapture)`, rear first, `bindToLifecycle(listOf(rearConfig, frontConfig))`. Set the target rotation of **both** use cases to the display rotation; otherwise the same offsets mean different things in preview and file.
- **Layout after a rebind:** CameraX 1.7.0 keeps its camera object per lifecycle and pair, and a second bind ignores the composition settings it is given. The picture then has the new orientation but the old layout. So `ConcurrentCamera.setCompositionSettings` is called after every bind, before the camera starts.
- **State:** observe `cameraState` of both infos. CameraReady when both are OPEN; an error of either is CameraFailed.
- **Closing:** `unbindAll()` in both modes. The app owns every use case, so nothing else is affected. **Also after a bind that threw:** CameraX has then already switched to single or concurrent mode and refuses the other one until `unbindAll()`.
- **Rotation:** still frozen while recording. When idle, a rotation rebinds inside the adapter, since the layout depends on it. No extra CameraReady goes to the session. If `start` arrives meanwhile, it waits for the rebind; the 5 s start timeout still applies. A rebind that is not ready after 10 s is reported as a failed camera. After a recording, rebind once if the rotation changed.
- **`PreviewStream`** gains `contentRotation` (`ROTATION_0` for one camera) and `showsWholePicture: Boolean`. In dual mode `sensorRotation` is 0, and `CameraPreviewView` turns the picture by `-90 x (displayRotation - contentRotation)` and scales with `min` instead of `max`.
- The preview shows the front camera mirrored, as people expect from a front camera; the file has it unmirrored.
- With Inset, the buttons on the right partly cover the front picture in the landscape preview. The file is not affected.
- The app-owned preview texture is still what keeps the background recording alive, as CameraX draws the composed preview into it.

Foreground service, permissions, wake lock and audio do not change: the camera type covers both cameras.

## B6. Settings page

Section "Cameras": two cards, "Rear only" and "Front and rear", with a small drawing of the layout. When the second is selected: "Split" and "Inset". Unsupported device: second card disabled, with the sentence from B1. Note: "Experimental. Uses more battery and makes the phone warmer."

## B7. Unit tests

Session: mode and layout reopen when Ready, wait while Recording; ratio still does not reopen; failure of the front camera while Ready, Starting and Recording; "Use rear only" saves the mode and reopens. View model: unsupported, supported, qualities per mode. Data: layout values as a pure function, checking that rectangles stay inside the picture, do not overlap in Split, and keep x and y scale equal. Preview transform as a pure function for 4 display rotations x 4 content rotations, fitted.

## B8. Verification

**The test phone cannot do this:** no `android.hardware.camera.concurrent` in `pm list features`; CameraX logs `Loaded ConcurrentCameraIdsSet {}`; cameras 0 and 1 list each other as conflicting.

**An emulator can.** Verified with emulator 37.2.12 and `system-images;android-33;default;x86_64`, both cameras `emulated`:

- The feature is present, `getConcurrentCameraIds()` returned `{{0, 1}}`, and CameraX offered the front + rear pair.
- A small CameraX 1.7.0 test app recorded three 10 s composed files, all without error: Split portrait 720x1280, Split landscape 1280x720, Inset portrait, with the values of B3. Positions, proportions, orientation and rear-only zoom were correct in the frames.
- These cameras offer HD at most.

Emulator setup:

```bash
SDK=$HOME/Android/Sdk; export ANDROID_AVD_HOME=$T/avd; mkdir -p $ANDROID_AVD_HOME
echo no | $SDK/cmdline-tools/latest/bin/avdmanager create avd -n dual -k 'system-images;android-33;default;x86_64'
# in the config.ini of this AVD: hw.lcd.width=720, hw.lcd.height=1280, hw.lcd.density=320
$SDK/emulator/emulator -avd dual -port 5580 -no-window -no-audio -no-snapshot -no-metrics -memory 2048 -cores 2 \
  -gpu swangle -camera-back emulated -camera-front emulated
adb -s emulator-5580 emu kill      # afterwards; then: avdmanager delete avd -n dual
```

Use `swangle`: with `-gpu swiftshader` the emulator crashed. Watch the log for `Increasing RAM size`: Android 34 forces 2560 MB and the installed 37.0 image 4096 MB. Android 33 stayed at 2048 MB on a 320x640 screen; the larger screen above is untested. The emulator process itself used 2.4 GB.

| # | Test (emulator, except 58) | Pass |
|---|---|---|
| 52 P+L | Record 30 s in Split, then Inset | One file each; positions as in B3 within 2 %; no squashing; orientation right |
| 53 P+L | Preview against file | Same composition; whole picture visible; upright after rotating while idle |
| 54 | Zoom 1x to 2x while recording | Only the rear part changes; one file |
| 55 | Home for 2 min while recording; screen off for 2 min | One file; both parts keep moving; no camera reopening |
| 56 | Change one -> two -> one camera, layout and quality; 10 rounds | No crash; preview returns within 5 s each time |
| 57 | Mirroring | Front picture unmirrored in the file |
| 58 | **Test phone** | Option greyed out with its explanation; rear recording unchanged (repeat 25 and 45) |

The emulated scene does not turn with the display, so in landscape the houses lie on their side, in opposite directions for front and rear. That is correct.

*Notes from running these tests:*
- Android 33 also stayed at 2048 MB with the 720x1280 screen.
- The app reached 11-26 frames/s, with gaps up to 0.3 s in front and one of 0.3-0.6 s at the moment of pressing Home. A real phone has to show whether that is only the emulator.
- The emulated rear scene sways so little that it can look frozen in landscape. Record at 5x to check that it moves.
- Restarting the app hides layout faults after a rebind (B5), so 53 and 56 must switch layout and turn the display without a restart.
- Killing `cameraserver` (after `adb root`) loses both cameras at once: the recording is saved and the alert raised. Losing only the front camera is covered by unit tests alone.

**Unproven until the app runs on a real supporting phone:** frame rate and gaps (the emulator reached only 9-16 frames/s, with gaps up to 0.2 s), heat, battery, FHD with two cameras, long background recordings, true failure of one camera, and a frozen rear picture. Until then, label the option "Experimental" in Settings.

## B9. Steps

1. Replace `unbind(...)` by `unbindAll()`; repeat tests 25 and 26 on the phone.
2. Domain types, session rules, tests. Rear only everywhere.
3. Support check and Settings section. Test 58 on the phone.
4. Composed binding, both camera states, layouts, `PreviewStream` and preview transform. Tests 52-54 and 57 on the emulator.
5. Rebind on rotation, failure handling, background. Tests 55 and 56.
6. Repeat the zoom and background tests 44, 45, 48 on the phone.
