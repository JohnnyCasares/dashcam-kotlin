# Colmena

A proof-of-concept dashcam app in Kotlin Multiplatform. Mount the phone, press the red button, and
every recording appears in the gallery, where it can be played and deleted. It works on Android;
the shared code already compiles for iOS, but there is no iOS app yet.

- **Recording continues in the background**: use navigation or music, or switch the screen off. A
  notification shows the running time, has a "Save moment" button and, after unfolding it, a Stop button. Swiping the app
  away from the recent apps does not stop the recording either.
- **Long recordings become short clips** of 1, 3, 5 or 10 minutes, without a gap between them, or stay one file if
  you prefer. The gallery shows them as one trip, and the player goes on from clip to clip.
- **Old videos make room for new ones.** When storage runs low, the oldest clips are deleted and recording goes on; in
  Settings you can have it stop instead. You can also have clips deleted after some days, weeks, months or years,
  which is off until you choose it.
- **Keep** a clip with the lock next to it, and it is never deleted automatically. Kept clips can fill the storage: when
  they use half of the space, Colmena says so, and when only kept clips are left, recording stops.
- **Save moment**: a button on the record page and in the recording notification, there also while navigation is on the
  screen or the phone is locked. It keeps the clips with the 30 seconds before and after, so usually one or two, until you
  decide otherwise. The page of the trip lists its moments, and a tap plays from 30 seconds before. A recording that is not
  split is kept as a whole, unless you decide against it. From another app it takes one swipe down and one tap. Meant for
  a passenger, or for when the car stands.
- **Settings** offers three video qualities, from about 4.5 GB down to 1 GB per hour, and shows how
  much recording time is left with each. A change during a recording applies to the next one.
- **15 instead of 30 pictures per second**, if the camera can do that, so that the phone stays cooler. On our test phone,
  with the rear camera and the screen off, 15 pictures per second kept the case about 3 °C cooler after 20 minutes than
  30. Movement looks less smooth, and fast things such as the number plates of other cars are in fewer pictures. You
  choose it in Settings, and it counts from the next recording.
- **Cool mode**: when a recording begins on a hot phone, Colmena uses 15 pictures per second by itself, if the camera can.
  A recording that began with 30 keeps them until it ends, however hot the phone gets, except when the front camera is
  left out: with both cameras, a phone that stays very hot for two minutes goes on with only the rear one, in the same
  trip and with 15 if that camera can. A few seconds are missing then. The
  record page and the recording
  notification say when the phone is warm, hot or very hot and what was changed, also while you use another app. "Off" in
  Settings leaves only the messages.
- **Dark screen** while Colmena itself is on the screen: the moon button on the record page turns the page black, with
  the lowest brightness and only the time in dim figures. A tap brings everything back, and so do the end of the
  recording, a message on the record page and a change of the sound. In Settings you can let it go dark by itself, a
  minute after your last touch, or on a warm phone after 10 seconds. On our test phone the dark screen kept the case
  about 7 °C cooler after 20 minutes of recording than the record page at full brightness. Turning the screen off with
  the power button saves more. Recording goes on then, unless the record page asks you to keep the app open.
- **Slide** right for the gallery and left for the settings, or use the buttons. A running recording goes on.
- **Record without sound** if you prefer: the microphone button on the record screen, or the switch in Settings, turns
  sound off and on, also in the middle of a recording.
- **Zoom** with large buttons, also during a recording, or by pinching the preview. The choice is kept.
  Phones with a separate wide-angle lens get a **Wide** button, which works between recordings.
- **Front and rear camera together** in one video, on phones that can run both at once: the front camera in a
  corner of the road picture, or both next to each other. Experimental; other phones show the option greyed out.
- **Trip log**, off until you turn it on in Settings: while you record, the app saves where the phone is and how fast it
  moves. The trip then shows its route as a line, distance, duration, average and top speed. More [below](#trip-log).
- **Battery and heat log**, off until you turn it on in Settings: how battery, temperature and free space changed during a
  recording, and how large the gaps between the clips are. For trying the app out. More [below](#battery-and-heat-log).
- **Impact test**, off until you turn it on in Settings: while you record, the app notes when it would have taken a jolt
  for a hard impact. **Only a test: it does not call for help and protects no video.** More [below](#impact-test).
- When nothing is being recorded, leaving the app releases the camera.

The design and the reasons behind it are in [docs/PLAN.md](docs/PLAN.md) and, for background
recording and settings, [docs/PLAN-V2.md](docs/PLAN-V2.md), which wins where they differ. Zoom and
recording with both cameras are in [docs/PLAN-V3.md](docs/PLAN-V3.md), clips, trips and clean-up in
[docs/PLAN-V5.md](docs/PLAN-V5.md), the trip log in [docs/PLAN-V7.md](docs/PLAN-V7.md), and the battery and heat log in
[docs/PLAN-V9.md](docs/PLAN-V9.md). What is done against heat is in [docs/PLAN-V10.md](docs/PLAN-V10.md), and
saved moments are in [docs/PLAN-V11.md](docs/PLAN-V11.md). The front camera on a very hot phone and the impact test are in
[docs/PLAN-V12.md](docs/PLAN-V12.md).

## Download

Get the APK from the [latest release](https://github.com/JohnnyCasares/dashcam-kotlin/releases/latest) and open it on
a phone with Android 9 or newer. Android asks once to allow installing apps from your browser. Newer releases install
over older ones and keep your videos.

### If you have DashCam 5.1 or older

The app was called DashCam before version 6.0. **Colmena is a new app for Android and installs beside it.** It starts with
its own settings and an empty gallery, because Android gives no app access to the videos of another one. Both work side by
side, but only one of them can use the camera at a time.

**Uninstalling DashCam deletes its videos.** To keep some, copy them to a computer first:

1. Connect the phone by USB, tap the USB notification on the phone and choose **File transfer**.
2. On the computer, open `Android/data/dev.dashcam.poc/files/Movies` on the phone.
3. Copy the folders `recordings` and `recordings-kept`. The second one, with the videos you locked, exists since 5.0.
4. Play one or two of the copies. Only then uninstall DashCam.

## Trip log

- **Off by default.** Turn it on or off under Settings, Log trips, also during a recording. Android then asks for the
  location "while using the app"; the app never asks for it in the background. The camera and the recording do not need it.
- **What is stored:** time, position, speed and accuracy, about once a second while you drive, or every 5 seconds on a warm
  phone with cool mode on Automatic. Only while you record. It is one [GPX](https://www.topografix.com/gpx.asp) file per trip in the app's private storage, where neither other apps nor a
  computer can read it. It is not part of backups, and the app has no internet permission, so it cannot send it anywhere.
- **Sharing a log shows where you drove, when and how fast, also places like your home.** "Share trip log" on the page of a trip
  makes a copy for the app that you choose.
- **Deleting:** "Delete trip log" on the page of a trip keeps the videos. Without that, the log goes with the last video of
  its trip, whoever deletes it. Turning the setting off keeps the logs you have.
- It uses more battery, because the phone's GPS runs all the time.

## Battery and heat log

- **Off by default.** Turn it on under Settings, Log battery and heat, at the end of the page. It needs no permission.
- **What you see** on the page of a trip: battery from and to, percent per hour, the highest and the average temperature,
  heat warnings from Android, how long Colmena was on the screen and in the background, how many pictures per second
  were really recorded, the longest gap between two clips, and two small charts.
- **It shows what the whole phone used, not what Colmena used.** Android does not tell an app its own battery use. So the
  screen and other apps are part of it, and the temperature is that of the battery.
- **Drives while charging tell nothing about battery use.** The page then says so and shows no percent per hour. It also
  shows none for less than 30 minutes, because the battery level comes in whole percent only.
- **What is stored:** one line about every 30 seconds, and at the start, at every new clip, when the screen or the charger is
  turned on or off, when you leave Colmena or come back, when Android warns of heat, when Colmena takes the phone to be
  hotter or cooler than before, and at the end. It also says whether the impact test was on. It has no location,
  picture or sound, is not part of backups, and stays in the app's private storage.
- **Sharing** makes a CSV file, for a spreadsheet for example. It names your phone model, the versions of Android and
  Colmena, and when and with which settings you recorded.
- **Deleting** works as with the trip log.

## Impact test

**This is only a test. It does not call for help, tells nobody, shows no alarm and protects no video.** It misses impacts,
also hard ones, and it notes harmless jolts. In an emergency, call the emergency number yourself. To protect a video, use
"Save moment".

- **Off by default.** Turn it on under Settings, Test for impacts, at the end of the page. It needs no permission. It is
  there to learn how often a rule for hard impacts would be wrong on normal drives.
- **How it works:** while you record, also with the screen off, Colmena reads the acceleration sensor 100 times a second.
  The rule reacts to a strong force that changes the speed of the phone by 8 km/h or more within 150 ms.
- **What is stored:** when the rule would have reacted, how strong that was, and the acceleration from 5 seconds before to 3
  seconds after. For jolts with at least half of that change of speed, one line, at most every 30 seconds. And how long it
  has listened. No location, speed of the car, picture or sound. Not part of backups, only in the app's private storage.
- **On the page of a trip** you see when the rule would have reacted, and how strong the jolt was. From there you can share
  the log as a CSV file, which also names your phone model, or delete it.
- **In Settings** you see for how many hours it has listened and how often it would have reacted, over all recordings.
- **Limits:** the course of the acceleration is stored for 50 reactions in a recording, and until all these logs together
  have 20 MB. After 1,000 reactions in a recording they are only counted. The log goes with the last video of its trip.
- **It uses more battery. How much is not measured yet.** That needs real drives, with "Log battery and heat" turned on too:
  that log says whether the test was on.
- An impact that cuts the power or ends the app within 3 seconds is not in the log.

## Modules

| Module | Contents | May depend on |
|---|---|---|
| `:domain` | Recording rules (`RecordingSession`), settings, and the interfaces they need. Plain Kotlin. | nothing |
| `:data` | Android implementations: CameraX, location, files, stored settings, permissions. | `:domain` |
| `:presentation` | Shared Compose screens and ViewModels. | `:domain` |
| `:androidApp` | Entry point; creates and connects everything; foreground service, notifications, camera preview and player views. | all |

Dependencies point inwards only, and the module boundaries make the compiler enforce that.

## Build, test, install

Needs JDK 17 or newer (developed with 25), the Android SDK with platform 37.0 and build-tools 36.0.0, and a
`local.properties` file containing `sdk.dir=/path/to/Android/Sdk`.

```bash
./gradlew :domain:jvmTest :data:testAndroidHostTest :presentation:testAndroidHostTest :androidApp:testDebugUnitTest  # unit tests
./gradlew :androidApp:lintDebug :androidApp:assembleDebug
adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk

# checks that the shared code stays platform-neutral; works on Linux
./gradlew :domain:compileKotlinIosArm64 :presentation:compileKotlinIosArm64
```

The debug build is a separate app, **Colmena Dev** (`com.kasahiro.colmena.debug`). It installs beside the release and
keeps its own videos. Both share the camera: opening one can end a recording in the other.

In the debug build, Settings can have an optional extra section, and videos can have extra lines. The code for that is
not here: a line `dashcam.extras=/path/to/folder` in `local.properties` adds the modules of that folder to the build.
Nothing else needs them, and `:androidApp:checkRelease`, a part of every release build, stops a release that would contain them.

Tests on a real phone are described in section 9 of the plans, and section A7 of the third.
Section B8 there sets up an emulator with two cameras.

The release keeps its videos in `Android/data/com.kasahiro.colmena/files/Movies/recordings` on the phone, and the ones
you keep in `recordings-kept` next to it. Both are reachable over USB or `adb pull`.

## Known limits

- Background recording is Android only; iOS does not allow it.
- If Android refuses the background service, the app says "Keep this app open to record", and leaving
  the app then stops and saves the recording.
- If another app takes the camera, the recording ends, is saved, and has to be started again by hand.
- "Stop" in Android's list of active apps, and some manufacturers' battery savers, kill the app. The
  video is recovered at the next launch, but recording does not resume.
- During phone calls Android may record silence.
- A recording that was started without sound stays without it; turning sound on applies to the next one. If you turn
  sound off during a recording, only silence is saved, but Android still shows the microphone as in use until the end.
- Bit rates are targets, so real file sizes vary with the scene.
- **Uninstalling the app deletes the videos.** They do not appear in the phone's own gallery.
- Zoom is digital: far beyond 2x the picture gets larger, not more detailed.
- The lens cannot be changed during a recording.
- Not every camera can do 15 pictures per second, and the setting is hidden then. Front and rear together need two
  cameras that can. If the camera does not work with them, Settings says so, and it records with 30 until the app is
  started again. If a recording gets no pictures at all in its first seconds, it starts again by itself with 30, once,
  as part of the same trip; 5 to 10 seconds are missing then. You can use another app meanwhile. If the camera hangs so
  badly that the recording cannot even be ended within 5 seconds, it does not start again, and a notification tells you.
  If none with 15 has worked before, it stays with 30 until the app or Android is updated. Choosing 15 once more in
  Settings tries it again at once. One slow start of the camera is forgiven.
- The dark screen dims the whole display. With a map in a small window on top of Colmena, leave "Go dark by itself" off. In
  a split screen only Colmena's half turns black. The banner of a call is as dim as the rest until you touch the page.
  With a screen reader that reads what you touch, the page never goes dark by itself.
- If cool mode chooses 15, the camera must have delivered a picture with it before the recording begins. If none comes
  within 4 seconds, it is opened with 30. You can press Record at any time; the recording begins when the camera is ready.
- Recording with both cameras was tested only on an emulator, so its frame rate, heat and battery use on a real
  phone are unknown. If one camera fails, the recording ends and is saved. A rear camera that
  freezes without reporting an error is not noticed. Going on with only the rear camera on a very hot phone was tested
  only there too. If the rear camera does not start alone, both record again, after up to 20 seconds.
- Clips are deleted while the app is open or recording, not at the exact moment they become old. If the phone's clock
  is wrong by less than a week, they can go that much too early.
- If all clips that may be deleted are too small to be worth it, recording stops when storage runs low.
- If the app is killed, the last seconds of the video can be missing, or a clip that had just begun cannot be played.
  If the phone loses power, half a minute or more of the video can be missing, even after "Moment saved".
- Turning the phone during a recording does not change the orientation of that video.
- The trip log needs a view of the sky. Without a signal, as in a tunnel, it has gaps, and the distance is a little too low.
  With only the approximate location allowed there is no route, distance or speed.
- If you withdraw the location permission during a recording, or change it from precise to approximate, Android ends the
  app. The video and the log are recovered at the next launch. The switch in the app has no such effect.
- When a phone counts as warm or hot goes by what Android says. If it says nothing, the temperature of the battery is used,
  with limits that are assumed until there are logs of real drives. A battery gets warm later than the rest of the phone.
- The battery and heat log has no gaps between clips if you chose not to split recordings. Many phones do not tell some of the
  figures, which are then missing. The log was tested only on an emulator.
- The trip log was tested only on an emulator with simulated routes, so its accuracy and battery use on a real phone are
  unknown.
- Tested on one phone only (POCO X3 NFC, Android 15).
