# Plan v10: cool mode (version 6.3)

Extends the earlier plans; what is not mentioned stays. **Cool mode** lets a recording heat the phone less. A phone can have to cool down even at the lowest video quality, so a lower quality is not the answer.

**The main case is Colmena behind another app**: navigation on the screen, screen on, our preview not visible. The second case is Colmena in front.

**The hardest case is both cameras at once.** With both cameras a phone can get too hot. Two cameras work differently inside, so they have a section of their own: section 10. Sections 2 and 3 are about one camera. Data comes first: the log shows what happens, a saving is measured, and only what can be measured is built.

## 1. What the user gets

| Situation | Behaviour |
|---|---|
| Settings, **Pictures per second** | "30" (default) or "15, keeps the phone cooler. Fast things are recorded less well". Counts from the next recording. Hidden if the camera offers no such rate |
| Settings, **Cool mode** | "Automatic" (default) or "Off". Off: the phone's heat is still told, but nothing is changed |
| The phone gets warm, any app in front | The next step of section 4. No sound, no vibration, no window over the map |
| The recording notification | One more line, such as "Phone is hot: 15 pictures per second". Changes silently, and only **after** the step has worked. If the recording began with 30: "Phone is hot. The next recording uses 15 pictures per second" |
| Cooled down, but the recording began with 15 | "15 pictures per second until this recording ends, because the phone was hot" |
| Back in Colmena | The same line on the record page |
| After the recording | "The phone got hot. 12 minutes were recorded with 15 pictures a second." |
| Very hot | The line gives advice: "Phone is very hot. If you can stop: out of the sun, unplug it, darker screen" |
| Colmena in front while recording | A moon button turns the page dark. By itself only if the user chose that: a minute after the last touch, or 10 seconds on a warm phone. See section 6 |
| Trip page | Two more lines: how long Colmena was in front and behind, and the pictures per second that were really recorded |

**No step may stop a recording or leave a gap. A step that does so when measured is not built.** The only possible exception is step 12, described in section 10 and decided in plan v12, part A.

**What Colmena cannot change:** the heat of the screen, of the navigation app, of mobile data, of the charger and of the sun. The help text says so, and what the user can do: lower brightness, dark map, phone out of the sun and in front of an air vent, charger only when needed.

## 2. What runs while Colmena is behind

Measured on a phone with Android 15, with version 6.2, compiled ahead as in a release: 720x480, no sound, behind another app, one run of 45 seconds each. Processor time in percent of one core; idle with the home screen it is 17.

| | Camera driver | Our process | Camera service | Encoder | **Whole phone** |
|---|---|---|---|---|---|
| As today: 30 pictures, preview 1920x1080 | 71 | 53 | 15 | 9 | **162** |
| Preview 640x360 (way A) | | | | | **162** |
| Preview stopped (way B) | | | | | **161** |
| **15 pictures** | 46 | 38 | 10 | 5 | **114** |
| 15 pictures and preview 640x360 | | | | | **114** |
| 15 pictures and preview stopped | | | | | **114** |

No pause and no lost picture in any of them.

- **Fewer pictures is what counts: 30 % less for the whole phone.** The work is done per picture, not per pixel.
- **A smaller or a stopped preview saves the processor nothing.** It may still save heat in the camera's image processor and the memory, which processor time does not show. See the next table.
- An earlier run showed that being in front, behind, or with the screen off makes no difference either: 162, 157 and 162.
- One short run each, so differences of a few points mean nothing.
- **Processor time is not heat.** The image processor, the encoder's own hardware and the display are not in it.

Temperature, on the same phone: one camera, no sound, screen off, on the charger with a full battery, 20 minutes each after cooling to the same start (sensor of the case: 27.8 to 28.3 C). Mean of the last 5 minutes:

| | Sensor near the camera | Sensor near the case | Battery | Change of the battery |
|---|---|---|---|---|
| As in 6.2, first run | 37.8 C | 31.8 C | 27.0 C | +1.1 |
| As in 6.2, again as the last run | 37.1 C | 31.2 C | 26.3 C | +1.4 |
| Smaller preview (way A) | 36.6 C | 30.8 C | 26.0 C | +1.8 |
| **15 pictures** | **32.5 C** | **28.3 C** | **24.9 C** | **-0.4** |
| 15 pictures and smaller preview | 32.0 C | 27.8 C | 24.4 C | -0.1 |

No pause above 100 ms in any run. The longest time between two pictures was 33 ms at 30 and 66 ms at 15.

- **15 pictures keep the case about 3 C cooler.**
- **The smaller preview is not certain to help:** it differs by 0.4 to 1.0 C, and the two equal runs already differ by 0.6 C. So with one camera it is not built.
- Way B has no temperature run. With both cameras nothing was measured on a phone.

Why, from our code and the sources of CameraX 1.7.0:

| Part | Runs behind? | Less of it during a recording? | Less of it from the start? |
|---|---|---|---|
| Camera and image processor, video stream | Yes, 30 a second | Fewer pictures, if the phone can change that without a pause | Yes |
| **Preview stream** | **Yes, in 1920x1080** beside a video of 720x480: six times as many pixels as the video, though nobody looks. Costs no processor time; heat not known. `previewBuilder()` sets only the shape, so CameraX takes the size of the display, at most 1080p | It can be stopped, but not brought back without a gap | Smaller, or none |
| Drawing the preview | No. The view leaves the window when the app is hidden | - | - |
| Work per picture in our process, mostly inside CameraX | Yes, the second largest part | **With fewer pictures** | **With fewer pictures** |
| Our own code | Yes, five times a second: a new state, from which the record page is worked out even when it is not shown | Once a second is enough | - |
| Stabilisation | Not known. CameraX leaves it to the phone unless told | No: on many phones a change means a delay | Can be switched off; the picture may then shake more |
| Video encoder | Yes, but small | Only through fewer pictures | Already the smallest size |
| Sound | If recorded, from start to end, also when muted. Not measured yet | No | Record without sound |
| Location | If trips are logged, once a second. Not measured yet | Yes | Yes |
| Wake lock | Held, but the processor is awake anyway while the screen is on. Needed when it goes off | No | No |

## 3. What can be made smaller

**Fewer pictures, the first step.** `VideoCapture.Builder.setTargetFrameRate` sets the rate when the camera opens. `CameraInfo.getSupportedFrameRateRanges(SessionConfig)` says which ranges work with preview and video together. The test phone runs at 30-30 and offers 15-15 and 8-30, but not 24. So: **ask the camera and choose.** Only a low *upper* end saves anything in daylight, so 8-30 is of no use. First choice 15-15, otherwise the highest range that ends between 15 and 24, otherwise the setting is hidden, because Android guarantees none of them.

- The rate is part of `CameraConfig`, so a changed setting opens the camera again between recordings, as a changed quality does.
- **If opening with the chosen rate fails, the camera is opened once more as in 6.2.** The recording then runs at 30, and the log and the page say 30. After one slow start Settings says that 15 is tried again when the camera starts next.
- **If the camera opens with 15 but delivers nothing, the recording starts again by itself with 30**, as part of the same trip and with the same notification, because with navigation in front nobody would see an alert. The page and the notification say so. Only once per recording, only for this cause, and not if the user has pressed Stop or the phone does not let Colmena record behind another app. **Where it does, leaving Colmena never ends a recording, also while it starts or starts again.** One exception: Android is asked for this permit only once there is room for a video. If old clips have to be deleted for that first and Colmena is left meanwhile, nothing is recorded, and an alert says so. Meanwhile the page and the notification say "Starting again", both with a Stop that works. It starts again with sound only if it began with sound, because otherwise Android gives no microphone to an app that is not in front. 5 to 10 seconds are lost: Colmena waits 5 for a picture, and the camera opens again (1.4 to 1.7 seconds on an emulator). If the recording cannot even be ended, or the camera does not come back, it ends with an alert as before.
- The failure is remembered for the camera until Colmena or Android is updated, unless it has recorded with 15 since the last update: then something else was the reason, and 15 is given up only until the next launch. Choosing 15 once more in Settings tries it again.
- At 15 the time between two pictures is 67 ms, not 33. Texts such as "a gap of about 33 ms is normal" go by the real rate. A pause still counts from 100 ms on.

During a recording, `CameraControl.applyCamera2InteropAsync` can set [`CONTROL_AE_TARGET_FPS_RANGE`](https://developer.android.com/reference/android/hardware/camera2/CaptureRequest#CONTROL_AE_TARGET_FPS_RANGE) without opening the camera again. But if the phone lists this key in [`getAvailableSessionKeys()`](https://developer.android.com/reference/android/hardware/camera2/CameraCharacteristics#getAvailableSessionKeys%28%29), a change can cause "a delay/glitch". Rule: **changed during a recording only if the key is not listed there; otherwise from the next recording.** That the change in the middle of a recording causes no pause must be measured on its own.

What 15 pictures cost: at 100 km/h a car moves 0.9 m between two pictures at 30 a second, and 1.9 m at 15. There are half as many chances of a sharp number plate. In the dark a fixed 15 lets the camera expose longer, so moving things can blur more.

**The preview stream, only if a temperature run shows a difference larger than between two equal runs.** With one camera way A does not, see section 2. Four ways:

| Way | Cost for the user | Risk for the recording |
|---|---|---|
| A. Smaller from the start, for everyone, no switch | A softer preview | None: the size is chosen when the camera opens |
| B. Stop it while behind: `Preview.setSurfaceProvider(null)`. The documentation says the camera "will stop producing data"; only the running request changes, not the session | **The picture stays away until this recording ends**, because setting a provider again rebuilds the session, which leaves a gap in the video. The record page then says "Preview is off to keep the phone cool. The recording goes on" | No pause on the test phone. Other phones: see below |
| C. No preview from the start of the recording | No picture at all, and a later start | None |
| D. Unbind it during the recording | - | Rebuilds the session. Stays forbidden, see plan v2 |

A slower preview beside a faster video is not possible: both come from the same request.

Way A in detail:

- **Size.** No larger than the video, and 1280x720 at most. The preview is for aiming the phone, not for judging sharpness.
- **Shape.** 720x480 is 3:2, but the preview asks for 16:9 first, so a size limit alone may give 640x360. A `ResolutionFilter` prefers the shape of the video. **It only sorts and never removes a size**, so no phone is left without a preview. If opening fails, once more as in 6.2.
- Zoom is applied by the camera to both streams alike. The wide lens has its own list of sizes. With both cameras a smaller preview does more, see section 10.

Way B in detail. It is **the one exception to plan v2**, which forbids `setSurfaceProvider` during a recording:

- Only with `null`, only once per recording, and only after Colmena has been behind for a minute.
- **If no picture of the video arrives for 2 seconds after the change, the provider is set again.** That can leave a gap, but a gap is better than a recording that has stopped. Way B is then not used again until the next launch, and the log says so.
- When the recording has ended, the provider is set again, and only then the page is ready for the next one.

**Heat, as Android tells it.** [Android's thermal page](https://developer.android.com/games/optimize/adpf/thermal): the status (Android 10 and newer) means "no significant impact on performance" at light and moderate, and a significant one from severe on. Some phones always answer "none". Headroom (Android 11 and newer) is 1.0 where severe begins; ask at most every 10 seconds and from one thread, otherwise there is no number. If the first answer is 0 or no number, the phone does not support it. The test phone reports neither. For such phones only the temperature of the battery is left.

**Location.** A navigation app asks for the location itself, so the receiver is probably running anyway. [Android's page on location and battery](https://developer.android.com/develop/sensors-and-location/location/battery) says that more frequent requests use more battery, and that an app can receive positions that others have asked for. It gives no figure for a second app asking. A saving is not promised.

## 4. Automatic steps

One class, `CoolMode` in `:domain`, turns readings into a level. It is pure, so it can be tested with invented drives. It lives with the recording like the battery and heat log, not with a page, so it works the same from the foreground service with no activity.

| Level | Status | or headroom | or battery, only without headroom | Step |
|---|---|---|---|---|
| 0 | none | below 0.85 | below 40 C | - |
| 1 warm | light | 0.85 | 40 C | Location every 5 s; in front, dark screen after 10 s instead of a minute, if it is turned on |
| 2 hot | moderate | 0.95 | 43 C | 15 pictures a second. If built, preview stream off (way B) |
| 3 very hot | severe or more | 1.0 | 45 C | No further step, but the advice of section 1 |

- **The highest of the readings counts.** The battery counts unless headroom has given a number in this recording. Where the phone tells its own limits (`getThermalHeadroomThresholds`, Android 15), those replace the numbers for headroom.
- **A missing number changes nothing**: the level stays. A source that has given none for 5 minutes no longer counts; if that was headroom, the battery counts again, because otherwise no source might be left. A battery temperature outside 0 to 70 C is ignored.
- **The battery temperatures are assumptions**, to be corrected with the first logs. 45 C is often named as the upper limit for charging such batteries, but we found no primary source for it.
- **Up at once, down slowly.** Up: a status counts immediately, any other reading only when the next one confirms it. **Only a newly taken reading confirms**, not the kept answer of the same one. Down: one level at a time, after 5 minutes below the limit by 0.05 or 2 C. So a step changes at most every few minutes.
- **At the start.** The level is read when the camera opens, every 15 seconds while it is ready, and during a recording. The first reading counts without confirmation, or the first recording would begin before there is an answer. One `CoolMode` lasts from opening the camera to closing it, so the camera is not opened differently after every recording. At level 2 or higher the camera is opened with 15 pictures, so the recording starts with them. So that it need not be opened twice, it waits for the first reading, 300 ms at most, and on a hot phone for what the camera can do, 1 second at most. Only if cool mode is on Automatic and 30 is chosen.
- **Behind another app it records as the phone was turned last in front.** A home screen or lock screen turns the display upright, also with the phone lying in its holder, and a file keeps the direction it begins with.
- **A press on "Record" is never lost.** While the camera opens, for the first time or because the level has changed, the press counts and the recording begins when the camera is ready. The page says so, and its button is Stop meanwhile. A second press counts as Stop only from one second after the first, so that a double tap does not take the recording back. If the camera fails then, an alert tells it if Colmena is no longer in front, and the record page if another page was open.
- **An automatic 15 must never cost a recording.** So, other than with 15 chosen in Settings, the camera counts as ready only after its preview has delivered a picture. If none comes within 4 seconds, it is opened with 30, and that counts as a failed opening. One picture is enough, because a preview that nobody draws may hold back the next ones. If the recording still gets nothing, it starts again by itself as described above. The automatic step is not tried again before the camera has been closed.
- **Never during a recording, on any phone.** It keeps the pictures it started with until it ends. For a long drive that began cool, the automatic step then does nothing, and only the setting helps. Settings, page and notification say so. Android tells which phones can change the rate without a new session. The test phone is not one of them, so a change on the way could not be tested, and it is not built.
- If way B is built: not in the same 30 seconds as the change of the rate, so that the log can tell them apart. The preview comes back only with the next recording.
- **Location every 5 seconds** is changed inside the location source, without ending the flow, so no new segment begins (that takes 30 seconds without a position). The signal counts as lost after three intervals, but not before the 10 seconds of today. Curves get slightly shorter.
- **No step switches the sound off or pauses the trip log.** Both would lose something the user asked for, for a saving nobody has shown.
- With both cameras some steps are different, see section 10.
- **Android's heat service can hang.** Colmena waits 10 seconds for an answer at most. Then it shows no level, because an old warning may no longer be true, and the log has rows without heat. The recording never waits for it.
- An error in `CoolMode` or a refused change means: the recording goes on as it is, and the log says so.

**Reading the phone.** The log and cool mode share one reader that keeps its last answer for 10 seconds. Today every log row asks for the headroom itself; two askers could make the phone answer with no number. No timer: as with the log, the recording's own progress is the clock.

## 5. The battery and heat log

The log of 6.2 already works with another app in front and with the screen off. What it lacks to judge such a drive:

| New column | Meaning |
|---|---|
| `app_in_front` | 1 or 0. Also two new events, `app_front` and `app_behind`. **6.2 does not show this** |
| `preview` | `drawn`, `hidden` (delivered, but nobody looks; also while the page is dark) or `off` |
| `pictures` | Pictures since the start, so that the real rate can be worked out for any 30 seconds. 6.2 has it only per clip. Empty if the recording is not split |
| `wanted_pictures_per_second` | Empty: the camera decides |
| `location_interval_ms` | Empty: we are not asking. `trip_log` only shows the setting |
| `brightness`, `brightness_automatic` | The phone's setting, 0 to 255. Reading it needs no permission. An app in front can use another brightness for itself, so this is a hint and no measurement |
| `cool_level`, `cool_reason` | 0 to 3, and `status`, `headroom` or `battery`. Also an event `cool` at every change |

The head also gets the sizes of the video and the preview and the settings of section 1. The whole format is added in one go, with empty values where a feature comes later.

**The reader must change too.** That of 6.2 refuses a row whose number of fields is not exactly the expected one, so every log of 6.2 would disappear from its trip page. It must go by the column names in the file; what is missing is empty.

**Comparing two drives.** Same phone, holder, route and time of day; the same navigation app in front, Colmena behind it. Same brightness, charger, sun and clip length, and the battery within 1 C at the start. Change **one** thing. Compare the temperature after 10, 20, 30 and 40 minutes, and when the first heat event came. Make the same drive twice without any change first: a smaller difference than between those two means nothing.

The app cannot log a drive with navigation alone, because the log belongs to a recording. So it shows which setting of Colmena is better, not how much heat is Colmena's.

## 6. Dark screen, only when Colmena is in front

- On the record page, while recording: black page, lowest brightness for this window, system bars hidden, preview and buttons not drawn. The camera, its preview stream and the recording go on as behind another app.
- **Two ways there.** A moon button on the page, at any time during a recording. And by itself, off until the user turns it on in Settings: one minute after the last touch, or 10 seconds at level 1 or higher with cool mode on Automatic. Not at once: then nobody could press a button on a warm phone.
- Small dim text shows the time of the recording. It moves every minute so that it does not burn in. At level 3 the advice stands below it, just as dim.
- The first tap only wakes the page and does nothing else, so nobody stops a recording by accident. It wakes when the finger comes down. Until the finger is gone and half a second longer, an invisible layer takes all touches. The same finger can make the gesture for going back, which ends only when the page is lit again. So for two seconds more, going back does nothing.
- With a screen reader that reads what is touched, it never goes dark by itself, because then the user finds the buttons by touching.
- It lights up by itself when there is something to know: the end of the recording, a message, a change of the sound. Leaving Colmena lights it up too and gives the brightness back.
- The lowest brightness is asked for as 1 %, not as 0, which may turn the light off completely on some phones. In a split screen the brightness stays, because it would change for the app beside Colmena as well.
- A map in a small window on top of Colmena gets dark too. Android does not tell an app about such a window. This is one reason why it is off by default.
- **Not drawing the preview saves the graphics processor and the display, not the camera**: the measurement shows the same work with the screen off.
- **Measured on the test phone**, rear camera, 480p, 30 pictures, 20 minutes, each from a case of 28 C: with the record page lit at full brightness the case was at 39.2 C in the end, with the dark screen at 31.7 C.
- **The light itself is not the reason**: the lit screen without a recording did not warm the phone. The page is drawn anew for every picture of the preview (a `TextureView`, about 31 times a second, 6 ms of the graphics processor each time). A preview that costs less to draw is an idea for a later version.
- Compared with turning the screen off: the phone stays unlocked and one tap brings everything back, but display and touch still use power. Screen off saves more, and recording goes on there too if the phone lets Colmena record in the background. Settings says so, next to the switch.
- Behind navigation there is no dark screen. It does not help there.

## 7. What is not known

| Question | Answered by |
|---|---|
| How much way B saves in heat, and what 15 pictures save on a drive with the screen on | Temperature runs. The battery current would tell more, but only without a cable. The computer cannot pause the charger of the test phone, so: unplug it by hand, and read the current from our own log afterwards |
| Whether the change to 15 pictures **during** a recording causes a pause, and on other phones than the test phone | Longest pause per clip in the log |
| Which ranges and session keys other phones have, and whether they stabilise | Read-only: `adb shell dumpsys media.camera` |
| Whether the battery rule comes early enough | The first logs. A battery warms up later than the processor |
| Whether a phone maker slows the camera down itself when hot | `pictures` against `wanted_pictures_per_second` |
| What sound, the trip log and our own code add | A run with each |
| Everything about both cameras: heat, processor time, real sizes | Only a phone that can use both |

## 8. Steps to build

Each is a commit of its own. Steps 7 to 12 are built only if a measurement shows a difference larger than between two equal runs.

| No. | Step | |
|---|---|---|
| 1 | Log: new columns and events, reader by column names, two lines on the trip page | Built. Everything else is judged with it |
| 2 | **Setting: 15 pictures a second from the next recording** | Built for one camera. **30 % less processor time** |
| 3 | `CoolMode` without any step: only the level in the log and the line in the notification | Built. Shows on normal drives when it would act |
| 4 | **Step 2 with both cameras, and the text at "Front and rear"** | Built, except for the words in the alert, see section 10. Helps in the hardest case |
| 5 | Both cameras: do not draw the preview while nobody looks | Built. No pause on an emulator, see section 10 |
| 6 | Automatic: a recording starts with 15 pictures at level 2, with one camera or both | Built, without a change during a recording, see section 4 |
| 7 | Way A, smaller preview | **Not built for one camera**: no certain difference. With both cameras it also makes the pictures of both cameras smaller, so it can be worth building for them alone |
| 8 | Way B with one camera, preview stream off while behind | Must save enough beyond way A |
| 9 | Our own code: once a second while behind, and no record page state without a page | **Not built**: probably too little to measure |
| 10 | Automatic: location every 5 seconds | Built. Probably the least useful, and not measured |
| 11 | Dark screen | Built. For Colmena in front only. **Case about 7 C cooler after 20 minutes** than with the lit page, see section 6 |
| 12 | Very hot with both cameras: go on with the rear one | Decided, see plan v12, part A |

**Automatic by default**, because without it the phone does the cooling itself, less gently, and who needs the setting will not know it. Whether it acts too early or too often is to be read from the logs of real drives.

## 9. Tests

Unit tests: choice of the range (15-15, 8-30, only 30-30), opening again after a failure, choice of the preview size (shape of the video, limit, phone without a small size, no size ever removed); levels (each source, highest wins, no number, 5 minutes without one, battery outside 0 to 70 C, Android 9), confirmation only by a new reading, going back, no flickering in an invented drive around a limit; log (old file, new file, empty columns, new events); what the notification says.

On the emulator, with heat status and battery temperature set by hand, and reset afterwards:

| No. | Test |
|---|---|
| 124 | Record, open another app, return, turn the screen off and on: events and columns are right, the trip page shows the shares |
| 125 | Update from 6.2: the old logs are still shown and can be shared |
| 126 | If way A is built: smaller preview, every quality: right shape in all four rotations, zoom from one end to the other, wide lens, and the same edges in the preview as in the video. Size and rate of the video unchanged |
| 127 | Both cameras at 30 pictures: picture and preview as in 6.2 |
| 128 | 15 pictures from the start: rate, length, seams and sound of the clips, normal gap given as 67 ms. Hidden without a fitting range. Opening with the rate made to fail: recording at 30, and nothing claims 15 |
| 128a | Opened with 15, no pictures (debug switch), with another app in front, the activity destroyed and the screen off: the recording goes on with 30 in the same trip |
| 128b | Opened automatically with 15, no preview picture (debug switch): ready with 30 after 4 seconds, nothing claims 15, recording works |
| 128c | As 128a, but the other app is opened, or the screen turned off, only while the page says "Starting again". The recording goes on. Stop on the page and in the notification meanwhile: it ends and is saved |
| 128d | "Record" pressed while the camera opens: at a cold start on a hot phone, while the level has just changed, and while 15 shows no picture with another app opened then. It records each time, and the camera is opened once if it works with 15 |
| 128e | Phone lying in its holder: "Record" pressed while the camera opens and the home screen opened at once, and the home screen opened while it starts again. The video lies too. Turned with Colmena in front, it follows |
| 128f | Both cameras, "Record" pressed while they open, then another app: the preview is no longer drawn 10 seconds after the recording has begun |
| 129 | Another app in front, status none to severe and back, with our activity destroyed: levels, notification without sound, the recording keeps its pictures, and the text says "next recording" |
| 130 | The same with only the battery temperature, status always none |
| 131 | Temperature moving around a limit for 10 minutes: at most one change up and one down |
| 132 | Log and cool mode together: headroom is asked for at most every 10 seconds |
| 133 | If way B is built: preview stopped while behind, then return: text instead of the picture, recording complete, preview back before the next recording. The change made to stop the pictures: provider set again after 2 seconds, recording goes on |
| 134 | Dark screen: comes with the button and by itself, first tap only wakes, Stop is not hit, also by a second tap at once; text moves, brightness comes back when Colmena is left; no pause in the video; portrait, landscape, 200 % text, screen reader |
| 134a | Dark screen with gesture navigation: going back once, twice at once, and from the right edge only lights the page up. Two seconds later it leaves Colmena as usual |
| 135 | Kill the app at level 2: the video is complete until then. The next recording goes by a new reading: still hot, it starts with 15 pictures; cooled down, with 30 |
| 136 | No notification permission: steps still work, the record page shows them |

On a real phone, because the emulator has neither its camera nor its heat:

| No. | Test |
|---|---|
| 137 | The table of section 2 again after step 2, three runs each. `dumpsys media.camera` shows the chosen range |
| 138 | If way A is built: aim the phone in its holder with the smaller preview, in sun and in the dark |
| 139 | Every step up and down ten times during one recording, with another app in front: longest pause not above that of a recording without steps |
| 140 | 40 minutes twice without a change, then once with 15 pictures, and once per further change that is considered, in the situation of section 5 |
| 141 | A phone without heat reports: the battery rule acts |
| 142 | 15 against 30 pictures, by day and by night: is a number plate still readable? |

For both cameras, on an emulator that has two. The numbers from 143 to 157 belong to another plan:

| No. | Test |
|---|---|
| 158 | 15 pictures: `dumpsys media.camera` shows the same range for both, rate, length and seams are right. A range that only one of them has: the choice is hidden. Opening with the rate made to fail: recording at 30, and nothing claims 15 |
| 159 | Leave Colmena and return ten times during one recording, also with the activity destroyed and the screen off: the drawing of the preview stops and comes back, neither camera is opened again, longest pause as without |
| 160 | Smaller preview: size of both camera pictures before and after, against the table of section 10. Same edges in preview and video, both layouts, all four rotations |
| 161 | A camera fails while the level is 3: finished clips and the open one are kept, and the alert says that the phone was very hot |
| 162 | If step 12 is built: level 3 by hand, another app in front, then with the screen off: length of the gap, clips on both sides complete, gap shown on the trip page and in the log. Rear camera made to fail: alert |

On a phone that can use both cameras:

| No. | Test |
|---|---|
| 163 | 20 minutes each, same place and same temperature at the start: both cameras with 30 pictures, the rear one with 30, both with 15, and the first one again |

## 10. Both cameras at once

The test phone cannot use both, so **nothing here is measured on a phone**. It comes from the sources of CameraX 1.7.0 and from calculation.

**What is different**

| Part | With both cameras |
|---|---|
| Cameras | Two sensors run instead of one. Each camera delivers one picture, which serves both preview and video |
| Drawing | CameraX draws both pictures into one, on the graphics processor, from a thread of its own in our process. With one camera there is normally no such step |
| **Preview** | **It is drawn a second time, apart from the video, also when nobody looks.** At 480p it can be 1920x1080 beside a video of 720x480: then six of seven drawn pixels are for nobody |
| Beat | The front camera sets it: a picture is drawn when the front camera delivers one, with the latest picture of the rear camera |

**Size of the pictures.** CameraX makes one list of sizes, from what the *rear* camera offers and from what the preview and the video need, and gives it to both cameras. **So the inset camera cannot get a smaller size of its own**, although the inset is only 216x144 in a video of 720x480. That would need a drawing of our own, which is not worth it now. Calculated with sizes that are common on phones:

| Video | Each camera today | Drawn for each picture | Each camera, with a preview no larger than the video and 1280x720 at most | Drawn |
|---|---|---|---|---|
| 480p | 1920x1440, or 1440x1080 | 2.4 or 1.3 million pixels | 1280x960 | 0.7 million |
| 720p | 1920x1080 | 3.0 million | 1280x720 | 1.8 million |
| 1080p | 1920x1080 | 4.1 million | 1920x1080 | 3.0 million |

So with both cameras a lower quality does not make the cameras work less: at 480p they can even deliver more than at 720p. The preview decides. Whether that is felt as heat is not known. If the front camera lacks the size, opening fails, and then once more as in 6.2.

**15 pictures a second work here too.** The rate set for the video reaches both cameras. But each takes the nearest range from *its own* list, without an error. So only a range that both have is chosen. Android cannot be asked about both cameras together, hence once more as in 6.2 if opening fails. Everything above is done per picture, so a saving like that of one camera is expected.

**Not during a recording.** CameraX hands out only the controls of the rear camera, but the front camera sets the beat. So with both cameras 15 pictures always begin with a recording.

**Not drawing the hidden preview.** `Preview.setSurfaceProvider(null)` does something else here than in way B: it only takes the preview away from the drawing. Both cameras go on unchanged, and by the sources the preview can come back during the recording without a gap. So it needs no heat level: always after 10 seconds behind, back when Colmena is opened. This too is an exception to plan v2.

Measured on an emulator with Android 13, because the test phone cannot use both: the preview was taken away 18 times during recordings, with the screen on and off, and with the activity destroyed. Not once did it cause a pause: at 15 pictures the longest distance between two was 68 ms, before, during and after. Neither camera was opened again. Returning costs a few late pictures there, but just as many when the preview had not been taken away. How much it saves on a phone is not known.

**What the log shows.** Pauses are those of the front camera and of the drawing. If the rear camera stutters, there is no pause: its picture stands still. More late pictures towards the end fit heat, but darkness can cause them as well.

**Automatic steps with both cameras**

| Level | Step |
|---|---|
| Any | Hidden preview not drawn |
| 1 warm | Location every 5 s; in front, dark screen after 10 s instead of a minute, if it is turned on |
| 2 hot | 15 pictures from the next recording. The notification says "Phone is hot. The next recording uses 15 pictures a second" |
| 3 very hot | The advice of section 1, and "Next time, try Rear only" |

**From two cameras to the rear one** needs both cameras closed and one opened again:

| | For | Against |
|---|---|---|
| a. Only the next recording starts with the rear camera | No gap | Does not help on one long drive. After a stop the front picture would be missing without the user having chosen that |
| b. At level 3, during the recording, with a gap | The only one that helps on a long drive. The road goes on being recorded | A gap whose length is not known, probably a few seconds. If the rear camera does not open, the recording is over, which might not have happened otherwise |
| c. Only advice | No risk | The driver cannot act while driving |

**Recommended: c now, and at the start of a recording at level 2 or higher the offer "Rear only this time" on the record page. Later perhaps b, if steps 4 to 7 are not enough.** a is not built: the offer does the same, but asks.

b is decided, see plan v12, part A. Without it the phone may slow down, stop the camera or switch itself off, and nothing more is recorded. With it there is a gap, and the front picture is missing from there on.

If it is built: only with "Cool mode" on Automatic, only after two minutes at level 3, once per recording, never back. The two-camera recording ends normally and a new one of the same trip begins, so the change makes its own clip border. If the rear camera does not open, two more tries, then the alert. Not with "Do not split". Colmena's service keeps running all the time; that it may open a camera again while another app is in front is to be shown by test 162.

**Does Android stop the camera by itself?** [Its page on heat](https://source.android.com/docs/core/power/thermal-mitigation) says for "critical" that the platform "has done everything to reduce power", and for "emergency" that key components "are shutting down", as "the last warning before device shutdown". It does not name the camera. We found no official statement about it; phone makers can decide that themselves. What Colmena does then:

| | |
|---|---|
| The camera reports an error, or delivers nothing for 5 seconds | The recording ends and is saved, and an alert appears. **It does not begin again by itself**, see plan v2 |
| The phone switches off | Finished clips are complete. The open one is recovered at the next start, perhaps without its last seconds |

Not built yet: if the level was 2 or 3, the alert adds "The phone was hot" or "The phone was very hot". It does not say that this was the reason, because nobody knows.

**Text at "Front and rear":**

> Experimental. Two cameras work at once, which makes the phone warmer and uses more battery. If the phone gets too hot, try "Rear only" first, then 15 pictures per second.

The last part only if both cameras have such a rate. How much warmer is not said, because it is not measured.
