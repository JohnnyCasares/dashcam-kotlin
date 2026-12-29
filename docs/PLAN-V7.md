# Plan v7: trip log (version 6.1)

Extends the earlier plans; what is not mentioned stays. A **trip log** is the route of one trip: where the phone was, when, and how fast. It is off until the user turns it on.

## 1. What the user gets

| Situation | Behaviour |
|---|---|
| Settings, **Log trips** | Off by default. Turning it on first explains what is stored and where; only then does Android ask for the location, "while using the app" |
| Permission refused | The switch stays off. A line says why, with a button to the phone's settings if Android no longer asks. Coming back with the permission turns it on |
| Only the approximate location allowed | On, with a warning: Android then gives only an area of a few kilometres, so there is no route, distance or speed. A button asks for the precise one, or opens the phone's settings if Android no longer asks |
| Recording | A small sign shows the state: logging, looking for a signal, only approximate, location turned off on the phone, not allowed, or not available on this phone |
| Turned off during a recording | Logging stops at once. What was logged stays until it is deleted |
| Turned on during a recording | Logging starts at once |
| Trip page | Route as a line without a map, distance, duration, average and top speed, start and end; miles where road signs use them. Nothing at all if there is no log |
| **Share trip log** | Says first that the file shows where, when and how fast the user drove, also places like home. Then Android's own share sheet with a GPX file |
| **Delete trip log** | Asks first. The videos stay |
| Log of the running trip | Shown and updated, but shared or deleted only when the recording has ended |

A trip of one clip opens the player from the gallery. If it has a log, it opens the trip page instead, because the log is shown there.

## 2. Rules

1. **A recording never depends on the log.** `RecordingSession` does not know about it. A separate class watches the session, and every error in it ends in a gap in the log, or at worst in the end of the log of this trip.
2. **Only while recording**, never otherwise, and never with Android's background location permission.
3. **Private.** The log lies in the app's internal storage, which other apps and a USB connection cannot reach, and which is never part of a backup or a move to a new phone. No coordinates in log messages, notifications, videos or file names. The app never sends the log anywhere; only the user can share it.
4. No Google Play services. Android's own `LocationManager`.

## 3. What Android allows

From the official pages on [service types](https://developer.android.com/develop/background-work/services/fgs/service-types), [starting services](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start) and [location permissions](https://developer.android.com/develop/sensors-and-location/location/permissions/runtime):

- Location in the background needs a foreground service with the type `location`, the permission `FOREGROUND_SERVICE_LOCATION`, and one of the two location permissions. "While using the app" is enough if the service starts while the app is visible. Ours does.
- Since Android 14, starting with a type whose permission is missing throws a `SecurityException`. Location should also be turned on in the phone. So the service takes the type only if a log is wanted and permitted, and goes on without it if Android refuses.
- Precise and approximate must be requested together. The user can allow only the approximate one.
- **Withdrawing the permission, or changing precise to approximate, makes Android end the app**, also during a recording. The app cannot prevent that. The video and the log are recovered at the next launch, as after any kill.

## 4. Structure

| Part | Where | Task |
|---|---|---|
| `TrackPoint`, `TripTrack`, `TripSummary` | `:domain` | Points in segments, and the distance and speed maths. Pure |
| `Gpx` | `:domain` | Writes and reads the file format. Pure |
| `LocationSource` | `:domain`, Android part in `:data` | The phone's positions as a flow. An iOS app would add its own |
| `TripLogStore` | `:domain`, files in `:data` | One log per trip |
| `TripLogger` | `:domain` | Watches the session and the setting, and stores the points |
| `TripLogs` | `:domain` | The stored logs for the pages; deletes those whose videos are gone |
| `FinishedLogs` | `:domain` | Read-only access to the logs of ended trips, for what a build adds to the app. The logs of battery and heat and of the impact test have it too |
| `TripLogSharing` | `:domain`, Android part in `:data` | Opens the share sheet |
| `RecordingService` | `:androidApp` | Adds the type `location` while a log is wanted and permitted |

## 5. The file

- GPX 1.1, one file per trip, `no_backup/trip-logs/<trip id>.gpx`. Speed is stored as Garmin's `TrackPointExtension` 2, which many programs read; GPX 1.1 has no field of its own for it. Accuracy in metres has no standard field, so it gets one in a namespace of the app.
- **The file is complete after every write.** New points replace the closing tags and bring them along again, in one write. If the phone loses power in the middle, the last line can be broken: reading stops there, and the next write or share repairs the file.
- Points are written every 5 seconds, so a killed app loses at most that much. No `fsync`, because that could hold up the video; losing power can cost about half a minute.
- About 250 bytes a point, so less than 1 MB an hour.

**Which points.** Android is asked for one a second. While standing, one in ten seconds is stored. Refused are positions without sense, older than ten seconds, or not newer than the last. A speed or accuracy without sense is left out, and the position stays. A pause of more than 30 seconds starts a new segment.

## 6. The maths

- **Distance** counts only positions of 50 m accuracy or better, and only once the phone has moved farther than both positions can be wrong, at least 10 m, so standing still adds nothing. A jump that would need more than 90 m/s is ignored, unless the next position confirms it; then it starts anew from there. Distance across a gap is not guessed, so it is a little too low after a tunnel, and the page says that there were gaps.
- **Average speed** is the distance divided by the logged time without gaps, with stops.
- **Top speed** comes from the measured speeds. Two positions in a row must have it, so that one wrong value does not count.
- Times come from the phone's clock as it was when the trip started, the same that names its first video. So they match the videos and never run backwards, even if the clock is changed meanwhile. They are absolute, so midnight and time zones change nothing.

## 7. When a log is deleted

- **With the last clip of its trip**, whether deleted by hand, for its age or for space. As long as one clip is left, kept or not, the whole log stays, also the part of the clips that are gone. Cutting it would leave a file that no longer matches what the user has seen, and the user can delete it at any time.
- A clip that is still being saved or recovered counts. If the storage cannot be read, nothing is deleted.
- The question before deleting a trip says that the log goes too.
- A copy made for sharing is deleted with the next share, with the log, or at the next launch.

## 8. Battery

GPS adds a noticeable load to that of the camera and the screen. How much depends on the phone, and an emulator cannot tell. Settings say that it uses more battery.

## 9. Tests

Unit tests: GPX (times, broken end), distance and speed (standing, jumps, bad accuracy, gaps, midnight, date line), logger (every state, errors of the source and of the storage, turned on and off midway), files (repair, storage errors), clean-up (last clip, kept, being saved, unreadable storage), permission states and the pages.

On the emulator, with a simulated route:

| No. | Test |
|---|---|
| 100 | Turn on: explanation, permission, sign while recording, trip page. Distance and speeds match the simulated route |
| 101 | Refused, refused for good, only approximate, and back from the phone's settings |
| 102 | Test 25 (background, screen off) with the log on: no gaps in the log, same clip seams |
| 103 | Test 60 with the log on, also with both cameras |
| 104 | Kill the app during a recording: video and log recovered, the log is valid and misses seconds only |
| 105 | Turn off the phone's location, and withdraw the permission, during a recording |
| 106 | Turn logging off and on during a recording |
| 107 | Share: the text, the file, and nothing else reachable. Delete the log; the videos stay |
| 108 | Delete the videos of a trip, one by one, with one kept, and by clean-up |
| 109 | Portrait, landscape and 200 % text |
| 110 | The type `location` on the newest Android, where the rules of section 3 are enforced |
| 111 | `checkRelease`: exactly three new permissions, nothing new open to other apps |
| 112 | Update from 6.0: the videos stay, the log is off |
| 113 | A write fails while a position arrives, and an error inside the log: the recording goes on, on an Android older than 15 |

`checkReleaseCalls` and `checkDebugCalls` search the finished app for calls to list methods that Android has only since version 15. Such code passes every test on a computer.
