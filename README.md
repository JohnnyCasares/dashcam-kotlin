# DashCam

A proof-of-concept dashcam app in Kotlin Multiplatform. Mount the phone, press the red button, and
every recording appears in the gallery, where it can be played and deleted. It works on Android;
the shared code already compiles for iOS, but there is no iOS app yet.

The full design, including the reasons behind it, is in [docs/PLAN.md](docs/PLAN.md).

## Modules

| Module | Contents | May depend on |
|---|---|---|
| `:domain` | Recording rules (`RecordingSession`) and the interfaces they need. Plain Kotlin. | nothing |
| `:data` | Android implementations: CameraX, files, permissions. | `:domain` |
| `:presentation` | Shared Compose screens and ViewModels. | `:domain` |
| `:androidApp` | Entry point; creates and connects everything; camera preview and player views. | all |

Dependencies point inwards only, and the module boundaries make the compiler enforce that.

## Build, test, install

Needs JDK 17 or newer (developed with 25), the Android SDK with platform 37.0 and build-tools 36.0.0, and a
`local.properties` file containing `sdk.dir=/path/to/Android/Sdk`.

```bash
./gradlew :domain:jvmTest :data:testAndroidHostTest :presentation:testAndroidHostTest  # unit tests
./gradlew :androidApp:lintDebug :androidApp:assembleDebug
adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk

# checks that the shared code stays platform-neutral; works on Linux
./gradlew :domain:compileKotlinIosArm64 :presentation:compileKotlinIosArm64
```

Tests on a real phone are described in section 9 of the plan.

Videos are in `Android/data/dev.dashcam.poc/files/Movies/recordings` on the phone, reachable over
USB or `adb pull`.

## Known limits

- Recording stops, and is saved, when the app leaves the screen: Home, another app such as
  navigation, or the screen being switched off.
- **Uninstalling the app deletes the videos.** They do not appear in the phone's own gallery.
- There is no loop recording: when storage runs low, recording stops.
- If the app is killed, roughly the last second of the video can be missing.
- Turning the phone during a recording does not change the orientation of that video.
- Tested on one phone only (POCO X3 NFC, Android 15).
