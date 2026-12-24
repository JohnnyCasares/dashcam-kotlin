# Plan v9: battery and heat log (version 6.2)

Extends the earlier plans; what is not mentioned stays. A **battery and heat log** says how a recording went for the phone: battery, temperature, storage, and whether the clips follow each other without a gap. It is for trying the app out on a real phone, without writing numbers down. It is off until the user turns it on.

## 1. What the user gets

| Situation | Behaviour |
|---|---|
| Settings, **Log battery and heat** | Off by default. No permission is asked for, because none is needed. Says what is stored and that no location is part of it |
| Turned on or off during a recording | Begins or ends at once. What was logged stays |
| Trip page | Duration, battery from and to, percent per hour with its margin, highest and average temperature, Android's heat warnings, the longest gap between two clips, and two small charts over time: temperature and battery. Nothing at all if there is no log |
| The phone was charging | The page says that the drive tells nothing about battery use, and shows no percent per hour |
| Shorter than 30 minutes, or the level rose without a charger | Battery from and to, and why there is no percent per hour |
| **Share log** | Says first what is in the file. Then Android's own share sheet with one CSV file |
| **Delete log** | Asks first. The videos stay |
| Log of the running trip | Shown and updated, but shared or deleted only when the recording has ended |

A trip of one clip opens the trip page instead of the player if it has this log, as with the trip log.

## 2. What Android tells, and what not

From the official pages of [BatteryManager](https://developer.android.com/reference/android/os/BatteryManager), [PowerManager](https://developer.android.com/reference/android/os/PowerManager) and [SystemHealthManager](https://developer.android.com/reference/android/os/health/SystemHealthManager):

- **An app cannot find out how much battery it uses.** `SystemHealthManager.takeMyUidSnapshot` gives an app some estimates about itself, for the processor, Bluetooth, mobile data and Wi-Fi. The one for the processor has been deprecated since Android 8 as "vendor-dependent and not reliable", and there is none for the camera, the video encoder or the screen, which use the most here. So the log shows what **the whole phone** used during the recording, and says so.
- **Battery level** comes in whole percent. So the difference of two levels is up to 1 % off, which makes up to 6 % per hour after ten minutes and 2 after thirty. Percent per hour is shown from 30 minutes on, rounded, and with this margin.
- **Charge** in microampere hours and **current** in microamperes are finer, but not every phone has them, and Android then answers with a fixed number that means nothing. By the documentation a negative current is discharging. In practice phones differ in sign and unit. Some always answer 0 for what they do not measure. Both are only in the file, unchanged, and never on the page. The head of the file says how little they can be compared.
- **Temperature** is that of the battery, in tenths of a degree Celsius. No other temperature is available to an app.
- **Heat status** (Android 10 and newer) is the best sign of trouble: none, light, moderate, severe, critical, emergency, shutdown. From severe on the phone slows down clearly.
- **Thermal headroom** (Android 11 and newer): 1.0 is where severe begins. Not a number if the phone does not support it or is asked too often; once a second is the limit, and we ask about twice a minute.
- **Processor time** of the app's own process is exact. The encoder and the camera service are other processes and not in it.

## 3. Rules

1. **A recording never depends on the log.** As with the trip log, a separate class watches the session, which does not know about it. An error costs one line, or at worst the rest of this log.
2. **It costs nothing worth mentioning.** No timer: a line is written when the running recording reports its progress and 30 seconds have passed, or when something happens. Everything else is asked for only at that moment. No wake lock, no alarm, no sensor.
3. **Private.** Internal storage, never part of a backup, nothing of it in the system's log. No location, no picture, no sound, no file name.
4. No new permission.

## 4. Structure

| Part | Where | Task |
|---|---|---|
| `PhoneLogRow`, `PhoneLogSummary` | `:domain` | The figures, and what the page shows of them. Pure |
| `PhoneLogCsv` | `:domain` | Writes and reads the file format. Pure |
| `PhoneMonitor` | `:domain`, Android part in `:data` | Reads the phone, and reports screen, charger and heat changes |
| `ClipMonitor` | `:domain`, part of the recorder in `:data` | What was measured about each finished clip |
| `PhoneLogger` | `:domain` | Watches the session and the setting, and stores the rows |
| `PhoneLogStore`, `PhoneLogs`, `PhoneLogSharing` | as for the trip log | One log per trip, for the page, deleted with the last video of the trip |

**Clips.** The class that spreads a recording over several files sees every picture with its time, so it can measure without extra work: a few additions per picture. Per clip: where it begins in the trip, its length from the first to the last picture, how long that took by the phone's own clock, the time from the last picture of the clip before to its first one, the number of pictures, how many pauses between two pictures were longer than 100 ms, and the longest. A recording that is not split has no such figures, because CameraX then writes the file itself.

"Gap" is the time from one picture to the next across two clips. About 0.03 s is as it should be: that is the time between any two pictures at 30 a second.

## 5. The file

- CSV, one per trip, `no_backup/phone-logs/<trip id>.csv`. It begins with lines marked `#`: phone model, Android and app version, the chosen quality, cameras and clip length, and what the figures mean. Then the names of the columns, then one line per event: `start`, `regular`, `clip`, `screen_on`, `screen_off`, `charger_on`, `charger_off`, `heat`, `stop`.
- What the phone does not tell stays empty, as far as it says so. A 0 in `charge_uah` or `current_ua` that never changes can also mean that. Any other zero is a measured one.
- Each line is written at once, to the end of the file. A killed app loses at most the last 30 seconds. After a loss of power a broken last line is ignored, and cut off by the next write.
- A log without `stop` after its last `start` tells that the recording was cut off, or the log turned off. The page says so. What follows `stop`, until the video is saved, is in the file, but the page takes only the last clip from it: the phone may already be plugged in by then.
- About 150 bytes a line, so 20 KB an hour.
- Times are those of the trip, as in the trip log and in the names of the videos.

## 6. When a log is deleted

As the trip log: with the last clip of its trip, by hand, and never when the storage cannot be read. Both are deleted independently of each other by hand, and together with the videos. The same goes for the copies that were made for sharing: a new one replaces only the old one of its kind.

## 7. Tests

Unit tests: rows (every event, 30 seconds, errors of the phone and of the storage, turned on and off midway, the last clip after the end), file (round trip, empty fields, broken end), summary (charging, short, midnight, one clip, no temperature), clip figures, clean-up, settings and the page.

On the emulator, whose battery and heat can be set:

| No. | Test |
|---|---|
| 114 | Turn on, record, change level, temperature and heat, turn the screen off and on: the file and the page show it. The screen and charger rows also on Android 14 or newer, which is stricter about who may listen |
| 115 | Charging: the page says so and shows no percent per hour |
| 116 | Same seams with the log on and off |
| 117 | Kill the app during a recording: the log is valid, ends early and says so |
| 118 | Share: the text, the file with its head, nothing else reachable. Delete the log; the videos stay |
| 119 | Delete the videos of a trip: the log goes with the last one |
| 120 | Nothing of the log in the system's log |
| 121 | Portrait, landscape and 200 % text |
| 122 | `checkRelease` unchanged |
| 123 | Update from 6.1: videos and trip logs stay, the new log is off |
