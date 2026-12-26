# Plan v10: cool mode (version 6.3)

Extends the earlier plans; what is not mentioned stays. **Cool mode** lets a recording heat the phone less. A phone can have to cool down even at the lowest video quality, so a lower quality is not the answer.

**The main case is Colmena behind another app**: navigation on the screen, screen on, our preview not visible. The second case is Colmena in front. Data comes first: the log shows what happens, a saving is measured, and only what can be measured is built.

## 1. What the user gets

| Situation | Behaviour |
|---|---|
| Always, no setting | The camera no longer delivers a large preview beside a small video (section 3) |
| Settings, **Pictures per second** | "30" (default) or "15, keeps the phone cooler. Fast things are recorded less well". Counts from the next recording. Hidden if the camera offers no such rate |
| Settings, **Cool mode** | "Automatic" or "Off". Comes later, see section 8 |
| The phone gets warm, any app in front | The next step of section 4. No sound, no vibration, no window over the map |
| The recording notification | One more line, such as "Phone is hot: 15 pictures a second". Changes silently |
| Back in Colmena | The same line on the record page |
| After the recording | "The phone got hot. 12 minutes were recorded with 15 pictures a second." |
| Very hot | The line gives advice: "Phone is very hot. If you can stop: out of the sun, unplug it, darker screen" |
| Colmena in front, a minute without a touch | Dark screen, see section 6 |
| Trip page | Two more lines: how long Colmena was in front and behind, and the pictures per second that were really recorded |

A recording never stops, and never loses a picture, because of a step.

**What Colmena cannot change:** the heat of the screen, of the navigation app, of mobile data, of the charger and of the sun. The help text says so, and what the user can do: lower brightness, dark map, phone out of the sun and in front of an air vent, charger only when needed.

## 2. What runs while Colmena is behind

First measurement on a phone with Android 15: 720x480, 30 pictures a second, no sound, debug build, one run of 45 seconds each. Processor time in percent of one core:

| | Camera driver | Our process | Camera service | Encoder | Screen composer | **Whole phone** |
|---|---|---|---|---|---|---|
| Idle, home screen | | | | | | **17** |
| Camera open, preview only | 60 | 28 | 15 | - | 17 | **145** |
| Recording, Colmena in front | 55 | 41 | 16 | 9 | 17 | **162** |
| Recording, behind another app | 72 | 49 | 16 | 9 | | **157** |
| Recording, screen off | 74 | 53 | 16 | 9 | | **162** |

- **Being behind, or the screen being off, saves the processor nothing today.** Most of the work is the camera, not the encoder.
- Differences of a few points mean nothing: one short run each, and the percentage also depends on the clock speed at that moment.
- **Processor time is not heat.** The camera's image processor, the encoder's own hardware and the display are not in it. A debug build also works harder than a release.

Why, from our code and the sources of CameraX 1.7.0:

| Part | Runs behind? | Less of it during a recording? | Less of it from the start? |
|---|---|---|---|
| Camera and image processor, video stream | Yes, 30 a second | Fewer pictures, if the phone can change that without a pause | Yes |
| **Preview stream** | **Yes, in 1920x1080** beside a video of 720x480: six times as many pixels as the video, though nobody looks. `previewBuilder()` sets only the shape, so CameraX takes the size of the display, at most 1080p | It can be stopped, but not brought back without a gap | **Smaller**, or none |
| Drawing the preview | No. The view leaves the window when the app is hidden | - | - |
| Work per picture in our process, mostly inside CameraX | Yes | With fewer pictures | With fewer pictures |
| Our own code | Yes, five times a second: a new state, from which the record page is worked out even when it is not shown | Once a second is enough | - |
| Stabilisation | Not known. CameraX leaves it to the phone unless told | No: on many phones a change means a delay | Can be switched off; the picture may then shake more |
| Video encoder | Yes, but small | Only through fewer pictures | Already the smallest size |
| Sound | If recorded, from start to end, also when muted. Not measured yet | No | Record without sound |
| Location | If trips are logged, once a second. Not measured yet | Yes | Yes |
| Wake lock | Held, but the processor is awake anyway while the screen is on. Needed when it goes off | No | No |

## 3. What can be made smaller

**The preview stream.** Four ways:

| Way | Cost for the user | Risk for the recording |
|---|---|---|
| **A. Smaller from the start, for everyone, no switch** | A softer preview | None: the size is chosen when the camera opens |
| B. Stop it while behind: `Preview.setSurfaceProvider(null)`. The documentation says the camera "will stop producing data"; in the source only the running request changes, not the session | **The picture stays away until this recording ends**, because setting a provider again rebuilds the session, which leaves a gap in the video. The record page then says "Preview is off to keep the phone cool. The recording goes on" | The change itself could cause a pause: measure |
| C. No preview from the start of the recording | No picture at all, and a later start | None |
| D. Unbind it during the recording | - | Rebuilds the session. Stays forbidden, see plan v2 |

A slower preview beside a faster video is not possible: both come from the same request.

**A is the first step.** Details:

- **Size.** "Space saver": no larger than the video. "Standard" and "High": 1280x720 at most, so that these gain too. The preview is for aiming the phone, not for judging sharpness. Look at 720x480 on a large screen once: if a holder cannot be aimed with it, 1280x720 for all, which is still less than half of today.
- **Shape.** 720x480 is 3:2, but the preview asks for 16:9 first. With only a size limit of 720x480 the phone may therefore choose 640x360. A `ResolutionFilter` should prefer the shape of the video, then the largest size within the limit. This also makes the preview show exactly what is recorded, which at "Space saver" it does not quite do today.
- **Fallback:** closest lower size, then the closest higher one, so that no phone is left without a preview.
- **Zoom** is applied by the camera to both streams alike. No effect. The same rule applies to the wide lens, with that lens's own list of sizes.
- **Two cameras in one picture: unchanged.** There the preview and the video share one composed picture, and the size of one could affect the other. A separate step after a measurement, if at all.
- Thumbnails come from the videos. No effect.

**Fewer pictures.** `VideoCapture.Builder.setTargetFrameRate` sets the rate when the camera opens. `CameraInfo.getSupportedFrameRateRanges(SessionConfig)` says which ranges work with preview and video together. The test phone runs at 30-30 and offers 15-15 and 8-30, but not 24. So: **ask the camera and choose.** Only a low *upper* end saves anything in daylight, so 8-30 is of no use. First choice 15-15, otherwise the highest range that ends between 15 and 24, otherwise the setting is hidden, because Android guarantees none of them.

During a recording, `CameraControl.applyCamera2InteropAsync` can set [`CONTROL_AE_TARGET_FPS_RANGE`](https://developer.android.com/reference/android/hardware/camera2/CaptureRequest#CONTROL_AE_TARGET_FPS_RANGE) without opening the camera again. But if the phone lists this key in [`getAvailableSessionKeys()`](https://developer.android.com/reference/android/hardware/camera2/CameraCharacteristics#getAvailableSessionKeys%28%29), a change can cause "a delay/glitch". Rule: **changed during a recording only if the key is not listed there; otherwise from the next recording.**

What 15 pictures cost: at 100 km/h a car moves 0.9 m between two pictures at 30 a second, and 1.9 m at 15. There are half as many chances of a sharp number plate. In the dark a fixed 15 lets the camera expose longer, so moving things can blur more.

**Heat, as Android tells it.** [Android's thermal page](https://developer.android.com/games/optimize/adpf/thermal): the status (Android 10 and newer) means "no significant impact on performance" at light and moderate, and a significant one from severe on. Some phones always answer "none". Headroom (Android 11 and newer) is 1.0 where severe begins; ask at most every 10 seconds and from one thread, otherwise there is no number. If the first answer is 0 or no number, the phone does not support it. The test phone reports neither. For such phones only the temperature of the battery is left.

**Location.** A navigation app asks for the location itself, so the receiver is probably running anyway. [Android's page on location and battery](https://developer.android.com/develop/sensors-and-location/location/battery) says that more frequent requests use more battery, and that an app can receive positions that others have asked for. It gives no figure for a second app asking. A saving is not promised.

## 4. Automatic steps

One class, `CoolMode` in `:domain`, turns readings into a level. It is pure, so it can be tested with invented drives. It lives with the recording like the battery and heat log, not with a page, so it works the same from the foreground service with no activity.

| Level | Status | or headroom | or battery, only without both | Step |
|---|---|---|---|---|
| 0 | none | below 0.85 | below 40 C | - |
| 1 warm | light | 0.85 | 40 C | Preview stream off (way B) if Colmena has been behind for a minute; location every 5 s; in front, dark screen at once |
| 2 hot | moderate | 0.95 | 43 C | 15 pictures a second |
| 3 very hot | severe or more | 1.0 | 45 C | No further step, but the advice of section 1 |

- The highest of the readings counts. The battery rule is used only if headroom gives no number and the status is none. Where the phone tells its own limits (`getThermalHeadroomThresholds`, Android 15), those replace the numbers for headroom.
- **The battery temperatures are assumptions**, to be corrected with the first logs. 45 C is often named as the upper limit for charging such batteries, but we found no primary source for it.
- **Up at once, down slowly.** Up: a status counts immediately, any other reading only when the next one confirms it. Down: one level at a time, after 5 minutes below the limit by 0.05 or 2 C. So a step changes at most every few minutes.
- The preview is the exception: after way B it comes back only with the next recording.
- Location every 5 seconds stays far below the 30 seconds after which the trip log begins a new segment. Curves get slightly shorter.
- **No step switches the sound off or pauses the trip log.** Both would lose something the user asked for, for a saving nobody has shown.
- With two cameras in one picture, only the location and the dark screen are used.
- An error in `CoolMode` or a refused change means: the recording goes on as it is, and the log says so.

**Reading the phone.** The log and cool mode share one reader that keeps its last answer for 10 seconds. Today every log row asks for the headroom itself; two askers could make the phone answer with no number. No timer: as with the log, the recording's own progress is the clock.

## 5. The battery and heat log

The log of 6.2 already works with another app in front and with the screen off. What it lacks to judge such a drive:

| New column | Meaning |
|---|---|
| `app_in_front` | 1 or 0. Also two new events, `app_front` and `app_behind`. **6.2 does not show this** |
| `preview` | `drawn`, `hidden` (delivered, but nobody looks) or `off` |
| `pictures` | Pictures since the start, so that the real rate can be worked out for any 30 seconds. 6.2 has it only per clip. Empty if the recording is not split |
| `wanted_pictures_per_second` | Empty: the camera decides |
| `location_interval_ms` | Empty: we are not asking. `trip_log` only shows the setting |
| `brightness`, `brightness_automatic` | The phone's setting, 0 to 255. Reading it needs no permission. An app in front can use another brightness for itself, so this is a hint and no measurement |
| `cool_level`, `cool_reason` | 0 to 3, and `status`, `headroom` or `battery`. Also an event `cool` at every change |

The head also gets the sizes of the video and the preview and the settings of section 1. The whole format is added in one go, with empty values where a feature comes later.

**The reader must change too.** It refuses a row whose number of fields is not exactly the expected one, so every log of 6.2 would disappear from its trip page. It must go by the column names in the file; what is missing is empty.

**Comparing two drives.** Same phone, holder, route and time of day; the same navigation app in front, Colmena behind it. Same brightness, charger, sun and clip length, and the battery within 1 C at the start. Change **one** thing. Compare the temperature after 10, 20, 30 and 40 minutes, and when the first heat event came. Make the same drive twice without any change first: a smaller difference than between those two means nothing.

The app cannot log a drive with navigation alone, because the log belongs to a recording. So it shows which setting of Colmena is better, not how much heat is Colmena's.

## 6. Dark screen, only when Colmena is in front

- One minute after the last touch, on the record page, while recording: black page, lowest brightness for this window, system bars hidden, preview not drawn. Can be turned off.
- Small dim text shows that it records, and moves a little every minute so that it does not burn in.
- The first tap only wakes the page and does nothing else, so nobody stops a recording by accident.
- **Not drawing the preview saves the graphics processor and the display, not the camera**: the measurement shows the same camera work with the screen off.
- Compared with turning the screen off: the phone stays unlocked and one tap brings everything back, but display and touch still use power. Screen off saves more, and recording goes on there too. The first dark screen says so once.
- Behind navigation there is no dark screen. It does not help there.

## 7. What is not known

| Question | Answered by |
|---|---|
| How much ways A and B and 15 pictures save, in processor time and in heat | Step 2 and step 5. Also compare the battery current, without a charger, on a release build |
| Whether the change to 15 pictures, or stopping the preview, causes a pause | Longest pause per clip in the log |
| Which ranges and session keys other phones have, and whether they stabilise | Read-only: `adb shell dumpsys media.camera` |
| Whether the battery rule comes early enough | The first logs. A battery warms up later than the processor |
| Whether a phone maker slows the camera down itself when hot | `pictures` against `wanted_pictures_per_second` |
| What sound and the trip log add | A run with each |

## 8. Steps to build

Each is a commit of its own. Steps 6 to 10 are built only if a measurement shows a difference larger than between two equal runs.

| No. | Step | |
|---|---|---|
| 1 | Log: new columns and events, reader by column names, two lines on the trip page | **First. Everything else is judged with it** |
| 2 | **Preview no larger than needed (way A), one camera only** | **Smallest step that already helps, for everyone and without a switch** |
| 3 | Setting: 15 pictures a second from the next recording | First thing the user can do about the heat |
| 4 | Our own code: once a second while behind, and no record page state without a page | Probably small; no loss |
| 5 | Measure, with overrides for tests only: ways A and B, 15 pictures, both, sound, trip log; 30 minutes each, another app in front | Decides on 6 to 10 |
| 6 | `CoolMode` without any step: only the level in the log and the line in the notification | Shows on normal drives when it would act |
| 7 | Automatic: 15 pictures during a recording, where the phone allows it | |
| 8 | Automatic: preview stream off while behind | Only if it causes no pause, and saves enough beyond way A |
| 9 | Automatic: location every 5 seconds | Probably the least useful |
| 10 | Dark screen | Independent of the others |

**Automatic by default?** Recommended: yes, once step 6 has shown on real drives that it acts neither too early nor all the time. Without it the phone does the cooling itself, less gently, and who needs the setting will not know it.

## 9. Tests

Unit tests: choice of the preview size (shape of the video, limit, phone without a small size, each quality), choice of the range (15-15, 8-30, only 30-30); levels (each source, highest wins, phone without status, without headroom, without both, Android 9), confirmation, going back, no flickering in an invented drive around a limit; log (old file, new file, empty columns, new events); what the notification says.

On the emulator, with heat status and battery temperature set by hand, and reset afterwards:

| No. | Test |
|---|---|
| 124 | Record, open another app, return, turn the screen off and on: events and columns are right, the trip page shows the shares |
| 125 | Update from 6.2: the old logs are still shown and can be shared |
| 126 | Smaller preview, every quality: right shape in all four rotations, zoom from one end to the other, wide lens, and the same edges in the preview as in the video. Size and rate of the video unchanged |
| 127 | Two cameras: picture and preview as in 6.2 |
| 128 | 15 pictures from the start: rate, length, seams and sound of the clips. Hidden without a fitting range |
| 129 | Another app in front, status none to severe and back, with our activity destroyed: levels, steps, notification without sound, everything back after the waiting time |
| 130 | The same with only the battery temperature, status always none |
| 131 | Temperature moving around a limit for 10 minutes: at most one change up and one down |
| 132 | Log and cool mode together: headroom is asked for at most every 10 seconds |
| 133 | Preview stopped while behind, then return: text instead of the picture, recording complete, preview back with the next recording |
| 134 | Dark screen: comes, first tap only wakes, Stop is not hit, text moves; portrait, landscape, 200 % text, screen reader |
| 135 | Kill the app at level 2: the video is complete until then, the next recording begins at level 0 |
| 136 | No notification permission: steps still work, the record page shows them |

On a real phone, because the emulator has neither its camera nor its heat:

| No. | Test |
|---|---|
| 137 | The table of section 2 again after steps 2 and 3, three runs each. `dumpsys media.camera` shows the smaller stream |
| 138 | Aim the phone in its holder with the smaller preview, in sun and in the dark |
| 139 | Every step up and down ten times during one recording, with another app in front: longest pause not above that of a recording without steps |
| 140 | 40 minutes twice without a change, then once per change of step 5, in the situation of section 5 |
| 141 | A phone without heat reports: the battery rule acts |
| 142 | 15 against 30 pictures, by day and by night: is a number plate still readable? |
