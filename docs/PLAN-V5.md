# Plan v5: shorter files and clean-up

Extends the earlier plans; what is not mentioned stays. Words: a **trip** is everything from pressing record to stopping; a **clip** is one file of it.

## 0. Separate test app (first commit)

- Debug build type: `applicationIdSuffix = ".debug"`, `versionNameSuffix = "-dev"`. `androidApp/src/debug/res/values/strings.xml` sets `app_name` to `Colmena Dev`. The `namespace` and the shared signing block stay.
- No content provider authorities exist and the service intents are explicit, so the code needs no change.
- **Launching changes:** the short name `.MainActivity` expands with the application id and no longer works. Use `com.kasahiro.colmena.debug/dev.dashcam.poc.MainActivity`.
- Docs: in PLAN.md section 9 set `P=com.kasahiro.colmena.debug` and use the full activity name in `launch`; the `.MainActivity` calls in PLAN-V2 and PLAN-V3 follow. README: the debug build installs beside the release and keeps its own videos; the video path stays the release one.
- Log tags and the wake lock name are the same in both apps. On the phone, filter logs with `--pid`, wake locks by uid, services and camera clients by the full package name.

**Two apps still share one camera.** Opening the test app can take the camera from a recording in the release app and end it. Before every phone run, read-only:

```bash
for R in com.kasahiro.colmena dev.dashcam.poc; do   # the release since 6.0, and before
  $A shell dumpsys activity services $R | grep -q 'isForeground=true' && echo "$R IS RECORDING: STOP"
  $A shell dumpsys window | grep mCurrentFocus | grep -q " $R/" && echo "$R IS IN FRONT: STOP"
done
```

## 1. Splitting a recording

### Decision

**One CameraX recording for the whole trip, with our own muxer that starts a new file at a keyframe.** Expected gap: none.

CameraX 1.7.0 writes files through a `Muxer` interface, and `Recorder.Builder.setMuxerFactory` accepts another implementation. Ours wraps CameraX's `Media3MuxerImpl`, one instance per file. Camera, encoder and microphone never notice the change of file.

| Option | Gap | Judgement |
|---|---|---|
| **Splitting muxer** | None | Chosen. About 150 lines in one class. Timer, stall and start timeouts, wake lock, notification, sound, zoom and both cameras stay as they are, since nothing restarts |
| `stop()` then `start()` on the same recorder | 0.34-0.39 s measured on the emulator; unknown on phones | Public API and officially queued by CameraX, but every clip restarts encoder and microphone in the background, and a failed start ends the trip |
| Two alternating recorders | None if they overlap | Two encoders, two uses of the microphone, more than CameraX guarantees beside a preview |
| Own `MediaCodec` pipeline | None | Rebuilds what CameraX does already: weeks, with device quirks |
| Cut one long file afterwards | None | Does not free space or protect earlier footage during the trip |

**Evidence** (emulator, Android 13, 720p with sound, 10 s clips):

- At all switches the step between the last frame of one clip and the first of the next was 33 ms, one normal frame.
- Opening the next file took about 0.5 ms, closing the old one 1-3 ms. All files decode completely.
- With a forced failure at one switch, the recording continued in the same file and split later.
- Force-stopping the app left all earlier clips intact and the unfinished one playable.

**The price:** `setMuxerFactory`, `Muxer` and `Media3MuxerImpl` are marked as internal to CameraX (`RestrictTo`). They are callable, but an update may change them. Therefore:

- Only `SplittingMuxer.kt` and the one builder call use them, with `@SuppressLint("RestrictedApi")` and the reason.
- A comment at the CameraX version in `libs.versions.toml`: tests 60 and 61 must pass before changing it.
- If an update breaks it, `stop()`/`start()` is the replacement behind the same events of section 3.

### Setting

**Clip length:** 1, 3, 5, 10 minutes, or "Do not split". **Default 3 minutes** (about 230, 115 or 50 MB). Applies from the next recording. Stored as `clip_length` with the keys `1m 3m 5m 10m off`.

### SplittingMuxer rules

Every call arrives on CameraX's single recorder thread. Times are relative to the first frame of the trip.

1. The first file comes from `setOutput`. Remember rotation and track formats for later files.
2. A clip is **due** once a sample's time reaches clip start + clip length.
3. **Video:** due and a keyframe (CameraX asks for one per second): switch, then write it to the new file as time 0. Not a keyframe: keep writing to the old file.
4. **Sound often arrives before the picture it belongs to.** Once due, copy sound samples into a queue. At the switch, samples before the cut go to the old file, the rest to the new one.
5. **Sound also arrives late.** Keep the old file open after the switch. Samples before the cut still go there; the first one at or after the cut closes it. If none comes, for example because the microphone failed, close it when video is 2 s past the cut.
6. Subtract the clip's start from every time, in a copy of `BufferInfo`. Never change the one passed in.
7. If no keyframe comes within 5 s of being due, write the queue to the current file and continue there until one does.
8. **Switching:** create, configure and start the new file completely before touching the old one. If anything fails, delete the attempt, write the queue to the old file, continue there and try again 10 s later. Log it; the user loses nothing and sees nothing.
9. **Closing the old file fails:** log it and still report the clip as finished. The repository judges the file.
10. Write errors in the current file are thrown on unchanged, so that CameraX ends the recording as today, including its "storage full" detection.
11. `stop()` writes the queue, closes the old file if still open, then the current one. `release()` does the same without failing, also when `stop()` was never called.
12. "Do not split": the factory returns a plain `Media3MuxerImpl`, which is CameraX's default.

The logic (rules 2-11) takes a small `ClipWriter` interface instead of `Muxer`, so it can be tested without Android media classes.

### Situations

| Situation | Result |
|---|---|
| Background, screen off, zoom, both cameras | Nothing special: one recording |
| Sound lost or silenced during the trip | Track stays; rule 5 keeps closing files |
| Notification and on-screen timer | Show the whole trip, as now |
| Stop or camera lost during a switch | Rule 11 closes both files; both are saved |
| Storage runs out during a switch | Rule 8, then section 6; at worst CameraX ends the recording and everything so far is saved |
| App killed | Earlier clips are already in the gallery; the last is recovered at the next launch with its trip |
| Stop just after a switch | A very short last clip is kept if it is readable |

## 2. Files, trips and the keep lock

**Names:** `DashCam_<local time>_<clip start>_t<trip start>.mp4`, both in epoch ms. The clip start is the trip start plus the cut time, not the clock, so changing the clock during a trip cannot mix up the order. Files without `_t...` are trips of one clip. Files with any other name are listed as before, with `isDateKnown = false`.

`createDraft` raises its time by 1 ms while a file with the same clip or trip start exists in any folder.

**Keep = folder `recordings-kept/`.** Locking renames the file from `recordings/` to `recordings-kept/`, unlocking renames it back.

- A rename within one volume either happens or does not, so a crash cannot leave half a state. No database or list can get lost.
- The file name, and with it the id, does not change.
- **Automatic deletion only ever opens files in `recordings/`,** so it cannot reach a kept clip even with a fault elsewhere.
- `finished(id)` looks in kept, then recordings, then kept again, in case of a rename in between. If a name is in both folders, the kept one is shown, and locking or unlocking is refused.

**Drafts of the running trip.** `refresh()` recovers every pending file it does not know, and would move a clip that is still being written. `RecordingFiles` therefore gets a thread-safe set `openDrafts`, replacing `draftsOfThisProcess`. The muxer adds a name **before** creating its file; commit and discard remove it. Recovery lists the folder first and reads the set afterwards.

**Loading many clips.** Reading a duration opens the video, and splitting multiplies the number of files. Store durations (name, size, ms) in a file in `cacheDir`, written after each refresh and rebuilt if missing. Test 68 sets the target.

```kotlin
data class Recording(id, tripId: Long, createdAtEpochMs, isDateKnown, durationMs, sizeBytes, isKept)

// RecordingRepository, added
suspend fun setKept(id: String, kept: Boolean): Boolean
/** For automatic deletion: false, without touching it, if the clip is kept or gone. */
suspend fun deleteUnlessKept(id: String): Boolean
```

## 3. Session

```kotlin
// VideoRecorder
fun start(draft: RecordingDraft, withAudio: Boolean, clipLength: Duration?)   // null: do not split
// RecorderEvent; draftId is always the draft the recording was started with
data class ClipStarted(draftId: String, clip: RecordingDraft)
data class ClipFinished(draftId: String, clip: RecordingDraft)
```

- `Attempt` keeps `openClips`, starting with the first draft. `ClipStarted` adds one. `ClipFinished` removes it and commits it in the background while recording continues, followed by a clean-up run (section 5).
- An intermediate commit that fails stays pending. The existing late-commit handling retries it at the next clip and the next refresh. It is no reason to stop.
- At the end, `save` commits all remaining `openClips` in order. **Saved** if any clip of the trip was saved, **NotSaved** if none was. **SavedLater** now holds the set of waiting ids, and whether other clips were saved, and is resolved when none waits any more.
- `discard` applies only while nothing was recorded.
- Events for clips not in `openClips` are ignored: after a forced ending they may arrive late.
- The recorder sends clip events from CameraX's thread into the existing channel, which allows that. `Finished` always comes after them.
- No change to phases, timeouts, zoom, or background permit.

## 4. Gallery and player

- **List:** one card per trip, newest first: picture of the first clip, date, total duration, "12 clips", size, and a lock if any clip is kept. A trip of one clip opens the player directly, as today. The bin on a card deletes the whole trip, with the question below. The picture is that of the first readable clip. The number in the title counts trips.
- **Trip screen** (new): its clips in order, each with time, duration, size, lock and bin. "Delete trip" at the top. The running trip shows its finished clips and "Recording now".
- **Player:** receives the trip's clips from the chosen one on and plays them as an ExoPlayer playlist, with previous and next buttons. Title and lock follow the current clip. Files are resolved by id each time they are opened (`ResolvingDataSource`), because locking moves the file during playback.
- **Lock button** on clip cards and in the player: "Keep" / "Kept", 48 dp, filled when on.
- **Deleting by hand:** a clip asks as today; a kept one says "This clip is kept. Delete it anyway?". "Delete trip" removes only unlocked clips and says so: "8 clips will be deleted. 2 kept clips stay."
- If some clips cannot be deleted: "Couldn't delete 2 clips."

## 5. Deleting old videos

**Setting:** "Delete old videos": **Never** (default), or a number from 1 to 99 and days, weeks, months or years. Stored as `delete_after`, for example `2w`; anything unreadable means Never.

**Age:** a clip is old if it began before *now minus the period*, by calendar and in the phone's current time zone. One month before 31 March is 28 or 29 February. Needs kotlinx-datetime in `:domain`; it is multiplatform and has no Android part.

**Never deleted automatically:** kept clips, clips in the player's playlist, unfinished files, clips whose date is unknown or in the future, and damaged files under 1 day old.

**Turning on, shortening or changing the unit:** first count what qualifies.

- None: the setting is saved.
- Some: "Delete 12 clips now? They are older than 2 weeks (3.4 GB). Kept clips stay." with **Delete** and **Cancel**. Cancel leaves the old setting. Nothing is deleted or saved before the answer. Leaving the page is Cancel.

Choosing a number does nothing until "Save" is pressed, so passing through "1" on the way to "14" asks nothing.

**Unlocking a clip that is already old:** "Stop keeping this clip? This clip is older than 2 weeks and will be deleted soon."

**When it runs:** when the app becomes visible after a launch, once the list is loaded; when it becomes visible again after more than an hour; after each finished clip while recording goes on; and after confirming the setting. Never merely because the process started. **No WorkManager:** nothing new is recorded while the app is closed, so waiting costs no space, and a background job would be one more thing that deletes unseen. The Settings text says so.

**Wrong clock.** A clock that jumps ahead would make every video old. The time of the last run is stored:

| Now compared with the last run | Action |
|---|---|
| Earlier | Delete nothing, store the new time |
| Up to 7 days later | Run |
| More than 7 days later, or the last run is unknown, and something qualifies | **Ask** in the gallery and on the record screen: "12 clips are older than 2 weeks. Delete them?" with Delete and Not now. Until answered, nothing goes by age and the stored time stays |
| More than 7 days later or unknown, nothing qualifies | Run, store the time |

Delete removes only clips that were in the question **and** are still old by the clock at that moment, so a clock that was corrected meanwhile costs nothing. A video in the player is not deleted or counted, but it keeps the question due. Changing the period stops a running clean-up after the current file.

After a long break the user sees one question; that is intended. "Not now" asks again at the next launch. A wrong clock by less than 7 days can delete up to 7 days early; this remains.

**Failures:** a clip that cannot be deleted is skipped and tried at the next run. Storage unavailable: nothing happens. A failed clean-up never affects a recording.

## 6. When storage runs low

**Setting:** "When storage is full": **Delete the oldest videos** (default) or **Stop recording**. Stored as `when_full`.

| Free space | Delete the oldest | Stop recording |
|---|---|---|
| At start below 500 MB | If the deletable videos can bring it to 500 MB: delete until 600 MB should be free, then check again. Otherwise delete nothing. Still below 500 MB: not started, message | Not started, message |
| While recording below 400 MB | If the deletable videos are worth it: delete until 600 MB should be free | - |
| While recording below 200 MB | Stop and save | Stop and save |

- **Choose first, then delete:** take the oldest clips until their sizes cover the missing space, delete them, and look at the free space again only at the next check, 5 s later. Reading it in a loop could delete far too much on storage that reports freed space late.
- **Worth it** while recording means: all deletable videos together make room for at least 2 more minutes in the quality being recorded (152 MB, 77 MB or 32 MB). That is less than one clip of the default length on purpose: a clip without sound, or of a calm scene, is smaller than estimated and must still be enough. Otherwise nobody would gain anything from losing them; the recording stops at 200 MB and is saved.
- **Order:** oldest first across all other trips; clips of the running trip only after those.
- Not deleted: the same as in section 5, except damaged files, which may go at any age. A clip that cannot be deleted is skipped and no longer counted; the next one is taken only if deleting is still worth it.
- Deleting happens only when starting or recording, never because the phone is full for another reason while DashCam is idle.
- At most one clean-up at a time, by age or by space.

**Telling the user**

- At the end of a trip: "Video saved. 3 of the oldest clips were deleted to make room." If clips of the trip itself were among them: "..., including the beginning of this trip."
- Nothing left to delete: "Storage is full, and only kept videos are left. Recording stopped and saved." If starting: "Storage is full, and only kept videos are left. Delete some to record." If there are no videos at all, today's texts.
- Deleting would not help at the start: "Storage is full, and deleting old videos would not free enough space. Free up space to record."
- A start that is cancelled or fails after something was deleted: "2 of the oldest clips were deleted to make room.", after the reason if there is one.
- **Once, at the first launch with this version, if there are videos already:** "New: when storage runs low, the oldest videos are deleted. Keep the ones you need, or change this in Settings." With "OK" and "Settings". **Until it is answered, nothing is deleted for space**, and recording stops when full, as before. "Settings" only opens the page; choosing an option there, or "OK", is the answer. New users with no videos do not see it.

**Settings texts** (section "Videos")

| Title | Text |
|---|---|
| Clip length | "Long recordings are saved as several files, without gaps." |
| Delete old videos | "Checked when you open the app and while recording. Kept videos are never deleted." |
| When storage is full | Delete the oldest videos: "Recording goes on. Kept videos are never deleted." / Stop recording: "Nothing is deleted. Recording stops and is saved." |

"Room for about 4 h" on the quality cards stays and still means free space only.

## 7. Domain and changed files

Pure functions, without clock or storage:

```kotlin
data class RetentionPeriod(val count: Int, val unit: RetentionUnit)          // Days, Weeks, Months, Years
fun RetentionPeriod.cutoff(now: Instant, zone: TimeZone): Instant
fun expiredClips(clips, cutoff, now, inUse: Set<String>): List<Recording>
fun clipsForSpace(clips, runningTripId: Long?, now, inUse: Set<String>): List<Recording>
fun ageCheck(now, lastRun: Instant?, hasExpired: Boolean): AgeCheck          // Run, Ask, Skip
fun tripsOf(clips): List<Trip>
```

`VideoCleanup` (domain, one instance, main thread, own mutex) applies them: `runByAge()`, `findExpired(period)`, `changePeriod(period, agreed)`, `makeRoom(below, until, runningTripId, isWorthIt, onDeleted)`, `spaceObstacle()`, `confirmAge()`, `confirmSpaceNews()`, `state` (the pending questions), `setInUse(holder, ids)`, `setAppVisible(visible)`. It uses `RecordingRepository`, `SettingsRepository`, and a clock and time zone passed in. `RecordingSession` receives it for sections 3 and 6.

| Module | Files |
|---|---|
| `:domain` | new `VideoCleanup.kt`, `Retention.kt`, `Trip.kt`; `Recording`, `RecordingRepository`, `VideoRecorder`, `SessionState`, `Settings`, `RecordingSession`, `RecordingLimits` (two thresholds more) |
| `:data` | new `SplittingMuxer.kt` (CameraX side), `ClipSplitter.kt` (rules 2-11), `TripClips.kt` (names and events), `ClipName.kt`, `DurationCache.kt`; `RecordingFiles`, `FileRecordingRepository`, `CameraXVideoRecorder`, `PreferencesSettingsRepository` |
| `:presentation` | new `gallery/TripScreen.kt`, `settings/VideosSection.kt`; `GalleryScreen`, `GalleryViewModel`, `PlayerScreen`, `RecordScreen`, `RecordViewModel`, `SettingsScreen`, `SettingsViewModel`, `DashCamApp`, `PlatformViews`, `Strings`, `Format`, `AppDependencies` |
| `:androidApp` | build file, debug strings, `AppContainer`, `AndroidPlatformViews`, `MainActivity` |

**Extra launch parameters, debug only:** `clip_seconds` (int), `clock_offset_ms` (long, added to the clean-up clock only), `clean_below`, `clean_until` (long), `fail_switch` (int, the switch that fails).

## 8. Unit tests

- **SplittingMuxer:** no switch before a keyframe; exact times in both files; early and late sound go to the right file; no sound track; sound ends; no keyframe for 5 s; failure to open, to close, to write; stop and release in every state; sample count in equals sample count out in every test; name registered before the file is created.
- **Session:** clip committed while recording; failed intermediate commit continues; final result with 0, 1, many saved and waiting; stop between the two clip events; forced ending with two open clips; late events; draft id and timers unchanged across clips; low storage in both modes; only kept clips left; notice question unanswered means no deletion.
- **Retention:** all units; 31 March; leap year; summer time; unknown and future dates; kept, in use; shortened period; clock back, 7 days, more than 7 days; two answers in a row.
- **Space:** order, running trip last, exact sum, skip after a failure, nothing left.
- **Files:** old and new names, foreign names, collisions, lock and unlock, name in both folders, refresh while a clip is being written, recovery of several clips of one trip, broken duration cache.
- **View models:** grouping, trip deletion with kept clips, confirmation shown and cancelled, unlock warning.

## 9. Device tests

Emulator as in PLAN-V3 section B8, 2 GB, Android 33, `P=com.kasahiro.colmena.debug`. **Phone: only the rows marked "phone", only the .debug app, and only after both checks of section 0.** Never write to `com.kasahiro.colmena` or `dev.dashcam.poc`. Clean up with the app's own files only.

New helper, for neighbouring clips `$1` and `$2`. The end of the first clip must meet the start of the second:

```bash
# video: clip start difference from the file names, minus the duration of the first clip, in ms
seam(){ a=$(basename $1); b=$(basename $2); a=$(echo $a | cut -d_ -f4); b=$(echo $b | cut -d_ -f4)
  d=$(ffprobe -v error -select_streams v -show_entries stream=duration -of csv=p=0 $1); awk -v a=$a -v b=$b -v d=$d 'BEGIN{printf "seam %.0f ms\n", b-a-d*1000}'; }
```

| # | Test | Pass |
|---|---|---|
| 59 | Install debug beside a release build (emulator) | Two apps, "Colmena" and "Colmena Dev"; deleting in one leaves the other's files unchanged |
| 60 | `clip_seconds 20`, record 110 s with sound | 6 clips; every seam within +-50 ms; each clip starts with a keyframe and passes `check`; sum of durations equals the timer within 0.35 s (the timer is updated every 0.2 s, and the last frames arrive after the press; recordings without a switch differ as much); **sum of sound durations within 0.1 s of the sum of video** |
| 61 phone | As 60 at each quality; also film a running stopwatch with tenths | As 60; stopwatch readings of last and first frame differ by at most 0.1 s. Highest keyframe distance noted |
| 62 phone | Default 3 min, 20 min, Home and screen off for most of it | Continuous across clips; one camera opening in the event log; timer and notification run through; wake lock held |
| 63 | Both cameras, and zoom during a switch | As 60 |
| 64 | Stop within 1 s before and after a switch, 10 times | No lost clip, no pending file, "Video saved" |
| 65 | `fail_switch 2` | Recording continues; clip 2 is longer; no gap; no message |
| 66 | Force-stop in the middle of clip 3; launch | 3 clips in one trip, the last playable |
| 67 | Gallery opened repeatedly while recording with 10 s clips | No clip damaged or missing; list grows |
| 68 | 300 clips (copies with valid names) | Second launch shows the gallery within 2 s; scrolling smooth |
| 69 | Lock, force-stop at once, launch; lock during playback and seek | Still kept; playback goes on |
| 70 | Trip with kept clips: delete trip, delete one clip | Texts and result as in section 4 |
| 71 | Old files via names with old dates; choose 2 weeks | Correct count; Cancel changes nothing; Delete removes exactly those |
| 72 | `clock_offset_ms` +3 days, +60 days, -60 days | Runs; asks; does nothing |
| 73 | `clean_below` set above the free space while recording 20 s clips | Oldest go first, kept stay, recording continuous, message at the end |
| 74 | As 73, only kept clips left; also "Stop recording" | Stops with the right text; nothing deleted |
| 75 | Update from 4.1 with videos | Old videos listed and playable; the "New" message appears; nothing deleted before the answer |
| 76 | Play the oldest clip while space is made | It survives and plays to its end |
| 77 P+L | Gallery, trip, player, Settings in both orientations | Nothing cut off or overlapping; recording bar visible |
| 78 | Too little to delete: at the start with all videos together smaller than what is missing; while recording in high quality with less than 152 MB of deletable videos | Nothing deleted; the start says why; the recording stops at its limit and is saved |
| 79 | Leave the app while a start is deleting many videos | No recording; no video goes after that; on return the message names exactly the number that is missing |
| 80 emulator | Question open because the system clock is 60 days ahead; put the clock back; tap Delete | Nothing deleted, question gone |
| 81 emulator | Kill the process with the trip or the player open, make the recordings folder unreadable, return | "Phone storage is not available." with "Try again", which works once the folder is back |

**Accepted when** all unit tests and lint pass, 59-81 pass, tests 25, 26, 41 and 45 still pass, and the release build installs over 4.1 on the emulator with all videos intact.

## 10. Sound on or off (5.1)

One saved setting, `record_sound`, on by default. A microphone button on the record screen and a switch in Settings both change it, before and during a recording.

| Situation | Behaviour |
|---|---|
| Off before the recording | Microphone not opened, no microphone type for the service, no sound track |
| Turned off while recording | `Recording.mute(true)`: CameraX replaces the samples with zeros. Encoder and timestamps go on, so clip changes stay as they are |
| Turned on again | Sound returns |
| Recording started without sound, then turned on | Saved for the next one, with a message. A track cannot be added to a running file |
| Turned on without the permission | Asked for first. If refused, it stays off. If Android no longer asks, the phone's settings open, and it goes on when the user comes back with the permission |
| Off, and no permission | No warning |

- **What is shown while recording is what the recorder reports,** not what is chosen: "Sound off" in white by choice, "No sound: microphone not available" in yellow when it is missing against the user's wish. The recording bar on other pages and the notification say the same. `soundOf` in the domain decides.
- Until the end of a recording that began with sound, Android shows the microphone as in use, also while it is off.
- CameraX reports "silenced" for a moment after sound is turned on again, so a running recording counts as failed only the second time.

| # | Test | Pass |
|---|---|---|
| 82 | Off, then record | `ffprobe`: no sound track. `dumpsys audio`: microphone not used. Turning it on shows the message; the next recording has sound |
| 83 | 20 s clips, switched every second or faster, also in the same moment as start and stop, with both cameras, and in the background | Seams as in 60, every clip decodes, last choice wins |
| 84 phone | 20 s clips: on, off, on. Measure loudness, never listen; delete afterwards | Digital silence exactly while off |
| 85 P+L | Record screen and Settings with font 200% at 360 dp; permission refused | Nothing overlaps; record button where it was; states told apart |

## 11. Sliding between the pages (5.1)

Gallery, Record and Settings lie side by side in a pager, in the order of their buttons. The page follows the finger. The buttons and Back use the same movement; from Gallery to Settings the app jumps, because the way leads past the camera.

- **Trip and player open on top.** The pager is not composed meanwhile, so nothing slides beneath them. A later page that isn't one of the three opens in the same way.
- **Touch:** a slide starts after three times the usual distance (24 dp), so lists, buttons and an unsteady finger come first. Under 24 dp, a touch on a button is still a tap. Two fingers zoom. A touch stays what it began as: a second finger does not turn a slide into a zoom, and a pinch that ends with one finger does not slide. A number field being edited keeps sideways swipes for its cursor.
- **Camera:** on as soon as any part of the record page is in view, off one second after the last part has left. So it is already starting while the page slides in, and sliding to and fro does not switch it. When the app is hidden, it goes off at once, as before. A recording is not affected.
- **Only what is in view is composed.** The pager prepares one more page in the direction of the slide, which would load videos and thumbnails nobody sees; `MainPages` leaves that page empty. Hidden pages are therefore not there for screen readers either.
- **Questions:** while a dialog of the gallery or of Settings is open, nothing slides. If it opens during a slide, its page comes back. A period that was chosen but not saved is dropped when Settings has left the screen, as with Cancel. If Save was pressed just before, it is still saved, unless a question would be needed. The clean-up bar is no dialog and does not hold the user.
- Scroll positions stay when a page leaves the view.
- The page survives rotation and process death; a restored page is never halfway.

| # | Test | Pass |
|---|---|---|
| 86 P+L | Every way by slide, button and Back; 15 dp nudge; slow short and long drags; vertical swipe; flings | Expected page each time; a nudge and a short slow drag return |
| 87 | Idle: count `phase=Opening` while dragging to and fro and flinging | At most once per stay; off in Gallery and Settings |
| 88 | Two fingers apart, side by side, pinch then one finger, slide then second finger; tap with a finger resting | As in "Touch" |
| 89 | 60 with continuous sliding; Activity count after leaving by Back and Home with slides | Seams as in 60, camera not reopened, one Activity |
| 90 | Dialogs, trip, process death on Settings, back gesture from both edges | No slide under a dialog or trip; same page back; Back leads to Record |

## 12. Steps

Each step ends with unit tests, the listed device tests and a commit. The app works after each one.

1. Test app (59).
2. Names, trips, kept folder, open drafts, duration cache, repository tests. No visible change (66, 68, 75 without its message).
3. SplittingMuxer, clip events, session, clip length setting (60, 63-67). **Then 61 on the phone before anything is built on it.**
4. Trips in the gallery, trip screen, playlist (70, 77).
5. Keep lock (69).
6. Retention rules, setting, question (71, 72).
7. Making room, texts, the one-time message (73-76).
8. Test 62 on the phone. README: features, new folder, clean-up; remove "There is no loop recording". Version 5.0, versionCode 6.

If test 61 shows seams over 50 ms or broken files on the phone, stop and use `stop()`/`start()` with the same events. The Settings text then says "with short gaps".

## 13. Known limits

- Clips can be up to a keyframe interval longer than chosen (about 1 s).
- Updating CameraX needs tests 60 and 61 again.
- The microphone and encoder of real phones were not part of the evidence above.
- Clips are deleted when the app runs, not at the exact moment they become old.
- If the app is killed within about a second after a new clip began, that clip cannot be read. It stays in its trip as "Can't be played" and is never used as the picture of the trip.
- A video that is opened in the very milliseconds in which clean-up deletes it cannot be played.
- Installing 4.1 over 5.0 is not supported: it would not show kept clips.
