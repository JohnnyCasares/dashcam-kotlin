# Plan v12: very hot phone, cooler record page, impact test

Extends the earlier plans; what is not mentioned stays. Three parts that do not depend on each other. Where this plan says "expected" or "estimate", nothing has been measured yet.

| Part | In one sentence | Smallest step that already helps |
|---|---|---|
| A. Both cameras, very hot | The front camera ends, the rear one goes on in the same trip, after a gap of a few seconds | Step 1: a restart no longer breaks the trip log or misplaces a saved moment |
| B. Cooler record page | While recording, the preview is redrawn 5 times a second instead of about 31, until the page is touched | **Measured and not built**, because it gains too little, see B5 |
| C. Impact test | Off by default: notes when the detector would have reacted. Does nothing else | Step 9 |

## A. Both cameras: go on with the rear one

### A1. Can the rear camera simply run on?

**No. The recording has to end and a new one has to begin.** By the sources of CameraX 1.7.0:

- With both cameras, CameraX draws two pictures into one, and it draws **only when the front camera delivers**. Without the front camera no picture reaches the video, although the rear one runs.
- One of the two cannot be taken away from the running session. Both have to be closed (`unbindAll()`), then the rear one is opened alone.

| | For | Against |
|---|---|---|
| **a. End the recording, start a new one in the same trip** | The way Colmena already starts again when 15 pictures do not work. Everything up to the gap is a finished clip before anything risky happens | Sound has the same gap |
| b. Keep one recording across the change (`asPersistentRecording()`) | Sound could go on | Marked as experimental. The open file would have to survive a change of camera; if it does not, the clip is at risk. Not tried with our splitting |

**Chosen: a.**

**Length of the gap: 0.9 to 1.6 seconds on an emulator** (two cameras, 14 changes, Android 13 if not said otherwise, from the last picture before to the first one after, by the phone's clock):

| | Changes | Gap in seconds |
|---|---|---|
| Colmena in front, 30 pictures | 3 | 1.13, 1.20, 1.31 |
| Colmena in front, 15 pictures | 2 | 1.19, 1.24 |
| Another app in front, 30 pictures | 2 | 1.13, 1.16 |
| Another app in front, 15 pictures | 1 | 0.93 |
| Screen off, 30 pictures | 2 | 1.08, 1.09 |
| Screen off, 15 pictures | 1 | 1.17 |
| Another app in front, activity destroyed | 1 | 1.18 |
| Android 17: another app in front | 1 | 1.57 |
| Android 17: screen off | 1 | 1.16 |

The middle is 1.2. The estimate was 2 to 4, and a real phone that is very hot can be slower; nobody has measured one. If the rear camera fails at first, each failure adds up to 5 seconds and a pause of 1 second; with the rear camera made to fail always, both cameras recorded again after 9 seconds. The message gives the number that was measured in that recording. The limits below stay as they are: a real phone needs the room.

### A2. When

All of these:

1. Both cameras are recording, and the recording is split into clips. Not with "Do not split": the user wanted one file.
2. "Cool mode" is on Automatic. **Off means: Colmena tells about the heat and changes nothing.** `CoolSteps.level` is already "normal" then.
3. The level has been "very hot" for two minutes without a break, counted by the progress of the recording, because timers are late with the screen off. A phone that is hot for a moment should not cost a gap. **The level alone does not tell that**: once very hot, it falls only after five minutes in which the phone was cooler. So only the time counts in which the newest reading reaches the limit of "very hot" too. If there is no reading, it does not count.
4. Not yet tried in this recording, whatever came of it.
5. **The service holds the permit to record in the background, or Colmena is in front.** Without the permit and with another app in front, a new camera could not be opened.
6. **At least 400 MB are free (`cleanBelow`), and no old clips are being deleted at the moment.** A storage that runs low has its own way of ending a recording, and the two must not meet.

If only 5 or 6 is missing, the change waits and is looked at again with the next progress. (5 only guards against a race: without the permit, leaving Colmena ends the recording at once, so there is nothing left to change.)

**The front camera does not come back during this recording**, also when the phone has cooled down. Coming back would be a second gap, and the phone would soon be as hot as before. The setting "Front and rear" is not touched: the next recording uses both again. If that one gets very hot too, the same happens again.

### A3. What happens to everything else

| | Today, if the recording were restarted at minute 40 | To build |
|---|---|---|
| Finished clips, kept clips | Not touched. The open clip is ended normally and saved while the rear camera opens | Nothing |
| Saved moments, 30 seconds before and after | Clips on both sides are locked, because the trip stays the same | Nothing |
| **"Save moment" tapped in the gap** | **Would be noted 40 minutes too early.** While starting, the app reckons with the start of the old recording. Harmless so far, because a restart came only in the first seconds | As soon as the change begins, the state's start moves to the end of the old recording; with the first new clip it becomes that clip's start |
| **Trip log** | **Would stop and begin anew**, because it only runs in the phase "recording". The line on the map would have a break, and the distance would lack that part | It goes on while the recording starts again. (The restart that exists today comes after 5 seconds without a picture and passes through "stopping" first. There the log still begins anew, at the start of a trip where there is hardly a position yet) |
| Time of the new clip | Counted from before the camera is open, so all of the clip would seem a few seconds early beside the trip log | The clip gets its start time when the camera is ready |
| Sound | With sound again if the recording began with sound: the service still has its right to the microphone. But if the user has muted it at that moment, the new recording would have no sound track, and turning the sound on would do nothing | **Start already muted**: CameraX 1.7.0 has `withAudioEnabled(initialMuted = true)`. Muting only after the start could record a moment of sound that the user has turned off. `VideoRecorder.start` gets the present choice as a parameter |
| Zoom | The wide lens is kept as a wish while both cameras run, and would now come true: another view in the middle of a trip | The main lens with the present zoom |
| Pictures per second | 15 if the rear camera can do it, as in every recording that begins on a hot phone | Ask for the rear camera alone, not for the pair |
| Timer on the page, the dark page and in the notification | Would jump from 40:00 to 0:00 | Counts on, from a **field of its own**, `earlierMs`: what this trip recorded before the present recording. Only these three texts add it |
| **`elapsedMs` of the recording** | Begins at 0 with each recording | **Stays like that.** If it counted on, the storage would not be looked at for 40 minutes, because `checkStorage` begins anew with each recording, and moments would be noted 40 minutes too late |
| "Starts again by itself" for 15 pictures without a picture | Allowed once per recording | Each of the two reasons has its own "once" |
| **The end of the old recording** | Would have the phase "stopping": the page says "Saving", Stop does nothing, the notification has no buttons, the trip log ends | **It is part of the gap from the first moment.** The state goes straight to "starting again" (`Phase.Starting` with `isStartingAgain`), while the attempt remembers that the old recording is still ending. `Phase.Stopping` is only for a recording that really ends |
| Stop in the gap | Works only while starting again | Works from the first to the last moment, on the page and in the notification: nothing new is begun, everything is saved |
| Leaving Colmena in the gap | With the permit it ends nothing. Without it, the recording ends and is saved, as at any other time | Nothing |
| Dark page | Would light up twice: when the recording ends, and with the message | The gap and the messages of A4 leave it dark. The alert at a real end lights it up as today |
| Battery and heat log | Writes "stop" and "start". The gap between the two recordings is missing from "longest gap" | An event `rear_only`, and the gap measured by the phone's clock |

**If the rear camera does not open.** Today a camera error while starting ends the recording at once, and one opening may take 15 seconds. Here instead, counted from the moment the change begins:

| Time | |
|---|---|
| 0 to 12 s | The rear camera. Each opening may take 5 seconds, but none longer than until second 12; after a failure a pause of 1 second, then again. After second 8 no new one is begun |
| Then, from about second 13, after the same pause, until second 20 | **Both cameras once more, set up as they were before**, because that is known to have worked. The trip goes on with them, and the change is not tried again in this recording |
| Second 20, or both fail too | The recording ends, everything so far is saved, the usual alert appears |

So the change can cost up to 20 seconds, but it ends a recording only if no camera opens any more. That can still happen to one that might have gone on otherwise; the two minutes are there to keep it rare. The limits are chosen, not measured: about three times what an opening took on the emulator. Test 165 gave no reason to change them.

**A camera error while the old recording is ending** changes nothing: the rear camera is opened next anyway.

**If the old recording cannot be ended within 5 seconds**, no new one is begun: the old file could still be written to. It ends as today, with an alert.

**With another app in front**, a camera has to be opened from the background. Our service was started while Colmena was visible and runs all the time, which is what [Android asks for](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start). That page does not say explicitly that such a service may open a camera *again*. The restart with 15 pictures does it on the emulator; test 166 repeats it.

### A4. Texts

| Where | Text |
|---|---|
| In the gap, page and notification | "Going on with the rear camera" |
| Afterwards, notification and page, until the recording ends | "Front camera off, because the phone was very hot" |
| Once, as a message on the page | "Phone very hot: front camera off until this recording ends. 3 seconds are missing." Short, because it has little room with large letters; what does not fit can be scrolled |
| If only both cameras could be opened again: once, as a message on the page, and in the notification | "Rear camera did not start alone: both record again. 15 seconds are missing." |
| Settings, under "Automatic", only on phones that can use both | "If the phone stays very hot, a recording with both cameras goes on with only the rear one. A few seconds are missing then." |

No sound, no vibration, no window over the map.

## B. The record page

**Measured, and nothing of it is built. The result is in B5.** The rest of this part stays as the reason why it was tried.

### B1. What is known

Measured on a test phone with Android 15: one camera, 480p, 30 pictures, 20 minutes each.

| | Case, start to end |
|---|---|
| Record page lit, two runs | 28.1 to 39.2 C, 28.2 to 38.1 C |
| Dark page | 28.0 to 31.7 C |
| Another app lit in front, Colmena behind | 25.4 to 30.4 C (began colder) |

The preview is a `TextureView`, which is part of the window. So for every picture the whole page is put together again. [Android's own page](https://source.android.com/docs/core/graphics/arch-tv) says that "every visible pixel is composited twice" and recommends `SurfaceView`. **That redrawing is the reason for the heat is likely, not proven.** Run 2 of B3 tests that.

### B2. The ways

| | 1. Fewer pictures on the page | 2. `SurfaceView` | 3. Smaller preview |
|---|---|---|---|
| Idea | The camera goes on. Our texture tells the view about only some of the pictures | The picture gets a layer of its own, and the page is drawn only when a text changes | The camera delivers 640x360 instead of 1920x1080 |
| Pages drawn a second | 5 | About 1 | 31, as today |
| Expected | Most of the saving | Most of the saving, with a smooth picture | **Little: the number of drawings and the size of the page stay the same.** With the screen off it changed no more than two equal runs differ (plan v10, section 2) |
| Danger for the recording | None: a hidden preview already takes no pictures at all, and the camera does not wait | See below | None: chosen when the camera opens |
| Buttons and texts on the picture | Unchanged | Stay on top, because the layer lies behind the window. Sliding to the gallery must be looked at | Unchanged |
| Turning the phone | Unchanged | Our matrix of today does not exist there. Turning and cropping have to be written anew | Unchanged |
| Both cameras | Works. CameraX still draws the preview 30 times a second itself; only our part gets less | CameraX must draw into the new kind of target. Not tried | Helps CameraX's own drawing too, see plan v10, section 10 |
| Zoom with two fingers | Would stutter at 5 a second, so any touch brings all pictures back | Unchanged | Unchanged |
| Dark page, leaving Colmena | Unchanged | **The layer is destroyed** when it is hidden | Unchanged |
| Looks | Jerky, but not while somebody touches the page | As today | Softer |
| Work | Small | Large | Very small, a patch exists |

**Why the usual `SurfaceView` is not possible.** `PreviewView` in its mode "performance" hands the layer itself to the camera. The layer goes away with the dark page and with every change to another app, and a camera session cannot lose a target without being rebuilt. **That is a gap in the video, which plan v2 forbids.** So the camera must keep a target that belongs to us, and only copies go to the layer:

| | |
|---|---|
| 2a. Pass on the finished pictures (`ImageReader`, `SurfaceControl.Transaction.setBuffer`) | No drawing of our own. Needs Android 13; older phones keep way 1 |
| 2b. Copy each picture with OpenGL | All versions. One drawing per picture remains, but not that of the page |

**Way 1 in detail**

- All pictures: before and after a recording, and for 10 seconds after the last touch. So aiming and zooming are as today.
- Otherwise while recording: 5 a second. The page says nothing about it. The help text does: "While recording, the preview moves in small steps to keep the phone cool. The video does not. Touch the page for a smooth preview."
- The place is `PreviewTexture`, through which every picture passes already. It decides when the view is told.
- **A call that comes too early is put off, never just left out.** Android reports a picture as "available" only if none is waiting. One that replaces a waiting picture is reported as "replaced", and a `SurfaceTexture` does not pass that on (by the sources of Android). So after one call that was left out, no other might follow, and the preview would stay frozen. The rule:
  - The last call was 200 ms ago or more: tell the view at once.
  - Otherwise start **one** timer for the time that is left. When it ends, it tells the view, which then takes the newest picture. While it runs, further calls change nothing.
  - **A touch, or the end of the recording, ends the timer and tells the view at once**, because a waiting picture would hold back the calls for all later ones. From then on every picture is passed on.
  - The timer tells the view that is there when it ends, and nobody if there is none or the texture has been released.
- Not part of "Cool mode": it does not depend on heat and does not change the recording.

### B3. Order of measuring

As before: same phone, place, brightness and quality, 30 pictures, 20 minutes, no sound, same start temperature within 0.5 C, no other app. **The dark page is off in all runs, also "Go dark by itself"**, otherwise they would measure that. The versions for measuring stay outside the app, as a patch.

| Run | What | Decides |
|---|---|---|
| 1 | As today | The comparison |
| 2 | **Preview frozen** after 10 seconds | **The most that can be gained.** Less than 2 C cooler than run 1: redrawing is not the reason. Stop, build nothing, look for the reason |
| 3 | Way 1, with 5 a second | At least two thirds of the gain of run 2: build it, and leave way 2 out |
| 4 | As today, again | How far two equal runs differ. It was 1.1 C on the lit page |
| 5 | Only if run 3 is not enough: way 2a | Must be at least 1 C cooler than run 3 to be worth its work |
| 6 | Only on request: way 1 and smaller preview | Expected: no difference |

About 40 minutes per run with cooling down, so about three hours for the first four.

**It is kept only if** it is at least 2 C cooler than both runs "as today", and no picture is lost and no pause is above 100 ms. Written down for each run: temperature of case and battery, the number of drawn pages (`dumpsys gfxinfo`), processor time, pictures and pauses from the battery and heat log.

### B4. Who gains from it

Only those who leave the lit record page in front.

| | Gain |
|---|---|
| Lit page in front all the time | At most what run 2 shows. The dark page, which draws hardly anything, was about 7 C cooler |
| Dark page by hand | **None while it is dark.** Nothing is drawn under it already |
| "Go dark by itself" | Only until it goes dark: a minute after each touch, on a warm phone 10 seconds. As the first 10 seconds stay smooth, **on a warm phone nothing** |
| Another app in front, or the screen off | None. Nothing is drawn then either |

So the dark page stays the better advice, and the texts go on saying so.

**The log shows it.** `preview = drawn` would look the same with 31 and with 5 pictures a second. So the battery and heat log gets one more column at its end, `preview_shown_per_second`: how often the view was told since the last row. Empty in older logs.

### B5. Result

Temperature of the case after 20 minutes of recording with the lit record page:

| | |
|---|---|
| As today | 44.2 C |
| 5 pictures a second on the page | 43.2 C |
| Preview frozen | 42.6 C |

**So 1.6 C is the most that can be gained, and way 1 gains 1.0.** B3 asked for at least 2 C. Redrawing the preview is not the main reason for the heat, nothing is built, and the log gets no column for it. The dark page stays the advice.

## C. Impact test

Step 5 of plan v11, made simpler: a switch of its own, off by default. **It locks no clip, shows no alarm, sends nothing and calls nobody.** It is there to learn how often the rule of `ImpactDetector` is wrong on normal drives.

### C1. What is written

One file per trip in `no_backup/impact-tests/`, like the other logs: private, in no backup, deleted with the last video of its trip.

| | Written | Size |
|---|---|---|
| Head | Versions of Colmena and Android, phone model, name and range of the sensor, values a second | Once, below 1 KB |
| **The rule would have reacted** | Time in the trip, highest acceleration, change of speed, how long it was strong, **and every value from 5 seconds before to 3 seconds after, on three axes** | About 25 KB each |
| Nearly: half of the change of speed or more, but no reaction | One line with the same figures, without the values. At most one every 30 seconds and 300 per trip; after that they are only counted, and the count is written at the end | About 60 bytes each, 18 KB at most |
| How long it listened | One line at the start, every 10 minutes, and at the end | About 1 KB in 5 hours |

**Never written:** position, speed of the car, street, sound, picture. Whether the car had been standing for 5 minutes may be added as yes, no or unknown, if the trip log is on (step 11, optional). The rule then notes it, but does not leave anything out.

**Limits:** values for at most 50 reactions per trip (1.3 MB), after that only the line, and after 1,000 reactions only the count. At most 20 MB for all trips; then no more values are written, and Settings says so. Below the free space at which a recording would end, nothing is written.

**Totals outlive the logs**, because old videos are deleted and take their logs with them, but the aim of plan v11 needs 60 hours: hours listened and number of reactions, two numbers in the settings, with "Start counting again".

### C2. Sensor, battery, screen off

| | |
|---|---|
| Rate | 100 values a second. No permission is needed for that |
| Packets | Up to half a second together (`maxReportLatencyUs` = 500,000), which lets the sensor collect while the processor rests. [Android's page](https://developer.android.com/reference/android/hardware/SensorManager): a phone without a store in the sensor hands over each value at once |
| When | Only with the switch on and only from the first picture of a recording to its end. It goes on while a recording starts again |
| Screen off, another app in front | The recording's service and its wake lock already keep the app running; without a running service Android gives no values behind. Android does not turn sensors off with the screen (same page), so Colmena must do that itself at the end |
| Thread | Its own, never the one that writes the video or draws the page |
| No sensor, or it fails | The switch is hidden, or the log says so. The recording never notices |
| Battery | **Expected to be small, because the processor is awake for the camera anyway. Not measured yet**, and the settings and the README say so. Test 180 decides, with real drives. If battery use or heat differs by more than two equal runs do, packets become longer |
| Battery and heat log | Its last column, `impact_test`, is 1 while the switch was on. So two drives can be compared |

### C3. What the user reads

In the settings, all of it visible, not behind a link:

> **Impact test**
> For trying the app out. While you record, Colmena notes when it would have taken a jolt for a hard impact, and how strong the jolt was.
> **This is only a test. It does not call for help, tells nobody, shows no alarm and protects no video.** It misses impacts, also hard ones, and it notes harmless jolts. In an emergency, call the emergency number yourself. To protect a video, use "Save moment".
> No location. Stays on this phone. Uses more battery; how much has not been measured yet.

When it is turned on, a question with the same bold sentences: "Turn on" or "Cancel". After that, below the switch: "Listened for 12 hours. It would have reacted 2 times."

On the trip page, a card "Impact test": number of reactions with their times, "Share" and "Delete". Under it: "Only a test. It called no help, and this test protected no video." (Another tap on "Save moment" may well have.) Before sharing: "The file shows your phone model, the maker and the name of its sensor, the versions of Android and Colmena, when you recorded, how long the test listened and how the phone was shaken. No location, picture or sound."

Never used: "crash detection", "detects crashes", "safety", "protects you".

### C4. What it can and cannot show

- 60 hours without a reaction, or 95 with one, are needed to say "at most one false alarm in 20 hours", and only for the cars, phones and holders that were tried.
- **It cannot show that crashes are found.** Nobody will have one for this test. That stays unknown, and automatic saving will have to say so.
- **An impact that cuts the power, or ends the app, within 3 seconds is not in the log**, because an entry is written when its last values are there. So the worst ones can be missing.
- Already known to be wrong, by calculation: a speed bump with a loose holder, and shaking the phone hard (plan v11, section 4).

**Decided meanwhile:** of the moments that Colmena will later save by itself after an impact, the newest 10 that nobody has watched stay protected (plan v11, section 3). Whether that part is built is decided after this test.

## Corrections in other texts

With the step that makes them true:

| Where | Today | New | Step |
|---|---|---|---|
| `CoolSteps.kt`, comment of the class | "No step may end or disturb a recording" | "No step may end or disturb a recording, except the change from both cameras to the rear one: that leaves a gap of a few seconds, see docs/PLAN-V12.md" | 3 |
| README, "Cool mode" | "A recording that began with 30 keeps them until it ends, however hot the phone gets." | Add: "With both cameras, a phone that stays very hot for two minutes goes on with only the rear one, in the same trip. A few seconds are missing then." And to the limits: "Tested only on an emulator" | 3 |
| README, logs | - | A section "Impact test" with C1 and the bold sentences of C3 | 9 |
| Plan v10, sections 1, 7 and 10 | Step 12 "not decided" | "Decided, see plan v12, part A" | 3 |
| Plan v11, beginning | "That last limit is **not decided yet**. Until it is, only steps 1 to 4 are built." | "That limit is decided. Steps 1 to 4 are built. Step 5 is replaced by the impact test of plan v12." | 9 |
| Plan v11, section 5 | "The sentence that begins with "Look at them soon" depends on the limit, which is not decided yet." | Delete the sentence | 9 |
| Plan v11, section 7, step 6 | "Only after step 5 has met the aim and the limit is decided" | "Only after the impact test of plan v12 has met the aim" | 9 |

## Steps

Each is a commit of its own and leaves a working app. Paths are below `src/.../dev/dashcam/poc/` of their module.

| No. | Step | Files |
|---|---|---|
| 1 | **A restart keeps trip log, moments and clip time right.** Also helps the restart that exists today | domain: `RecordingSession.kt`, `SessionState.kt`, `TripLogger.kt`; tests: `RecordingSessionTest`, `TripLoggerTest`, `MomentKeeperTest` |
| 1b | A restart starts muted if the sound is turned off, and it can be turned on again | domain: `VideoRecorder.kt`, `RecordingSession.kt`; data: `CameraXVideoRecorder.kt`; tests: `RecordingSessionTest` |
| 2 | `RecordingSession.goOnWithRearOnly()`: ends, opens the rear camera, tries again, goes back to both, all within the limit of A3, once per recording. `earlierMs`. `startAgain` gets the reason. For tests, a debug switch that lets the first openings of the rear camera fail, and one for both. Nothing calls it yet | domain: `RecordingSession.kt`, `SessionState.kt`; data: `SplittingMuxer.kt` (`RecorderOverrides`), `CameraXVideoRecorder.kt`; androidApp: `MainActivity.kt`; tests: `RecordingSessionTest` |
| 3 | The rule of A2, texts, notification, timer that counts on, dark page that stays dark | domain: `CoolSteps.kt`; presentation: `Strings.kt`, `RecordingBar.kt`, `record/RecordScreen.kt`, `record/RecordViewModel.kt`, `record/DarkScreen.kt`; androidApp: `recording/RecordingService.kt`, `recording/RecordingNotifications.kt`; `README.md`, `docs/PLAN-V10.md`; tests: `CoolStepsTest`, `RecordViewModelTest` |
| 4 | Gap and event in the battery and heat log | data: `ClipMeter.kt`, `SplittingMuxer.kt`, `CameraXVideoRecorder.kt`; domain: `PhoneLog.kt`, `PhoneLogger.kt`; tests: `ClipMeterTest`, `PhoneLoggerTest`, `PhoneLogTest` |
| 5 | Measure B3. No code in the app. **Done, result in B5** | this file |
| 6 | **Not done, see B5.** Way 1, if run 3 says so, with its column in the log | data: `PreviewStream.kt`, new `PicturePace.kt`, `CameraXVideoRecorder.kt`; domain: `PhoneLog.kt`, `PhoneLogCsv.kt`; presentation: `PlatformViews.kt`, `record/RecordScreen.kt`, `record/RecordViewModel.kt`, `Strings.kt`; androidApp: `AndroidPlatformViews.kt`, `CameraPreviewView.kt`; `README.md`; tests: new `PicturePaceTest`, `RecordViewModelTest`, `PhoneLogTest` |
| 7 | **Not done, see B5.** Way 2a. Only if run 5 says so | As step 6 |
| 8 | `ImpactDetector` also tells its figures: highest, change of speed, strong time. The rule itself does not change | domain: `ImpactDetector.kt`; tests: `ImpactDetectorTest` |
| 9 | Listening and writing: sensor, log, limits, totals, the switch with its text and question | domain: new `ImpactTest.kt`, `ImpactLog.kt`, `AccelerationSource.kt`, `Settings.kt`; data: new `AndroidAccelerationSource.kt`, `FileImpactLogStore.kt` (on `LogFiles`), `PreferencesSettingsRepository.kt`; presentation: `Strings.kt`, `settings/SettingsScreen.kt`, `settings/SettingsViewModel.kt`; androidApp: `AppContainer.kt`; `README.md`, `docs/PLAN-V11.md`; tests for each |
| 10 | The card on the trip page, sharing and deleting | presentation: `gallery/TripScreen.kt`, new `gallery/ImpactTestCard.kt`, `ImpactTestViewModel.kt`; data: sharing as for the battery log; tests |
| 11 | Optional: whether the car stood, from the trip log. And a question for each reaction, "What was it?", with the video from 10 seconds before | domain: `TripLogger.kt`, `ImpactTest.kt`; presentation: `gallery/ImpactTestCard.kt` |

Built in this order: 1 to 4, then 8 to 10.

## Tests

**Unit tests**

- Part A: not with one camera, "Do not split", cool mode off, or below two minutes; the level falls and rises again, the count begins anew; cool mode turned off after a minute; once only; Stop, storage full and leaving in every phase of the change; the old recording does not end; a camera error while it ends; the rear camera fails once, then works; fails until 12 seconds, then both open; both fail too, the recording ends and is saved; an opening that never answers; the whole gap never takes more than 20 seconds before it goes on or ends; after going back to both, no second try; too little space or clean-up running, and the change follows when that is over; the permit is missing and Colmena is left in the gap; 15 pictures do not work after the change; the restart for 15 pictures happened before; muted before, unmuted after; wide lens as the wish; a moment tapped just before, in, just after and 10 minutes after the gap has the right time; **the storage is looked at within 5 seconds after the change**, and running low then still deletes or ends; `elapsedMs` begins at 0 and the timer counts on; the state is never "stopping" in the gap unless Stop was pressed; the dark page stays dark; the trip log writes one line without a break; the next recording uses both cameras again.
- Part B: pace with even and uneven pictures, at 15 and 30; touch, end of touch, start and end of a recording; the first picture always gets through. With a source that, like Android, stays silent while a picture is waiting: at 30 a second the view is told about 5 times a second; after a pause of the camera it is still told; one timer at most; after a touch, also while the timer runs, all pictures again at once; view gone or replaced, and texture released, while the timer runs.
- The log: 31 and 5 a second are told apart, older logs are still read.
- Part C: more than 300 near ones; values in packets, late, missing or faster than asked; two reactions within 8 seconds; the recording ends in the 3 seconds after; each limit; storage full; the log fails and goes on; turned on and off during a recording; totals after the log was deleted; the file contains no position.

**On an emulator with two cameras**, heat set by hand (`cmd thermalservice override-status`):

| No. | Test |
|---|---|
| 164 | Both cameras, level 3 for less than two minutes, then normal: nothing changes. Then for more: the front camera ends |
| 165 | The change ten times, with 30 and with 15 pictures: **length of the gap, shortest, middle and longest**, by the pictures in the files. Clips on both sides play to their end; the number in the message is right within a second |
| 166 | The same with another app in front, with the screen off, and with the activity destroyed. Android 13 and the newest that has two cameras |
| 167 | Rear camera made to fail once: goes on. Always: both record again, with the message and the right number of seconds, and there is no second try. Both made to fail as well: ends saved, with an alert, at most 20 seconds after the end of the old recording. Each with another app in front too |
| 168 | "Save moment" 10 seconds before the change, in the gap, and 10 seconds after: the right clips are kept, the trip page plays from the right place |
| 169 | Trip log through the change: one line, no break, right distance |
| 170 | Cool mode off, and "Do not split": only the text about the heat |
| 171 | Stop in the gap, also in its first half second, on the page and in the notification. App killed in the gap: the first part is there at the next launch |
| 171a | Muted before the change: no sound at all in the new clip, listened to from its first moment. Turned on afterwards: there is sound |
| 171b | Dark page before the change: still dark afterwards, and its time goes on |
| 171c | Storage filled up to below 400 MB, then very hot: no change until there is room. Filled right after the change: old clips are deleted as usual |
| 172 | Next recording: both cameras again. Portrait, landscape, 200 % text, screen reader |

Part B, on the emulator and on a phone. **Not needed any more, because nothing of it is built:**

| No. | Test |
|---|---|
| 173 | Touch: smooth at once. 10 seconds later 5 a second (`dumpsys gfxinfo`). Before and after a recording always smooth. No old picture appears after a pause. **After 10 minutes without a touch the preview still moves**, also after the dark page and after another app |
| 174 | Zoom with two fingers and with the buttons, slide to the gallery and back, turn by 90 and 180 degrees, dark page and back, other app and back, activity destroyed, both cameras. The video has no pause in any of them |
| 175 | On a phone: the runs of B3 |

Part C:

| No. | Test |
|---|---|
| 176 | Off, as after an update: the sensor is not in use (`dumpsys sensorservice`). On: only while recording. Off during a recording: stops at once |
| 177 | Impact through the emulator's console, with another app in front and the screen off: one entry with its values. No clip is kept, no notification changes |
| 178 | A log at each limit; deleting the last video of the trip deletes it; totals stay |
| 179 | Text of C3 complete at 200 % and with a screen reader, portrait and landscape. The question comes each time it is turned on |
| 180 | **Not measured yet. From real drives, not at a desk:** the battery and heat log on, some drives with the impact test and some without, none with a charger. The column `impact_test` tells them apart. Battery use, temperature, pictures lost |

**176 to 179 were run on an emulator with Android 13**, with impacts made by hand through its console:

- 176: no listener while off or not recording, one while recording, none after it is turned off or the recording ends.
- 177: an entry each with Colmena in front, behind another app and with the screen off, with 801 values; one a second before the end has those that were there. All of 5,665 values came in 57 seconds, none more than 10 ms apart. No clip was kept.
- 178: with 20 MB of logs only the line is written, and Settings says so. The log goes with the last video, and the question before that names it. The totals stay. The limits of 50 and 300 and full storage are covered by unit tests only.
- 179: complete at 200 %, portrait and landscape; the question comes each time. **Not tried with a screen reader.** Sharing makes the file; that emulator has no app to send it to.

Not tried on any phone yet: how its sensor delivers values with the screen off, and battery use.
| 181 | On a phone: into and out of the holder, doors, speed bumps, normal drives. For each reaction: what was it? |

**No phone we have can use both cameras.** So the gap, the heat and the saving of part A are only known from an emulator until somebody tries it on such a phone. The notes of the release say so.
