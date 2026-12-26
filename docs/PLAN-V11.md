# Plan v11: saved moments (version 6.4)

Extends the earlier plans; what is not mentioned stays. A **saved moment** is a point in time that must not be lost: the clips around it are kept, so that no clean-up deletes them. The user saves one with a button. Colmena can also do it by itself after a hard impact, if the user turns that on. **Moments saved with the button are kept until the user decides otherwise. Of those saved by itself, only the newest 10 that nobody has looked at stay protected, fewer if storage runs low (section 3).**

That last limit is **not decided yet**. Until it is, only steps 1 to 4 are built.

The recording already exists, so nothing has to be recorded "before and after". A moment is a mark, and a lock on the clips that contain it. Both must work with another app in front: the main case is navigation on the screen and Colmena behind it.

## 1. What the user gets

| Situation | Behaviour |
|---|---|
| Recording notification, while any app is in front | **Save moment**, a large button that shows without unfolding the notification: one swipe down, one tap. "Stop" shows only after unfolding, in a line of its own. Also on the lock screen. The notification is above the silent ones, but makes no sound. If the user has hidden or minimised the notification of an older version, it stays like that. Newer Android versions can show only its icon on the lock screen: one tap more |
| Record page | The same button, in the lower left corner of the picture, away from "Stop". Not on the dark page: the first tap there only lights it up, so the notification is quicker |
| After a tap | "Saving moment", then "Moment saved, 14:05" for a few seconds, in the notification, also folded, and on the page. Not before there is a picture: until then the start can still fail. No sound, no window over the map |
| A tap while nothing is being recorded, on a notification that was left over | Nothing happens |
| What is kept | Every clip that contains any of the 30 seconds before and the 30 seconds after. Whole clips, so usually one or two |
| Trip page | The moments with their time and cause; a tap plays from 30 seconds before, or from the first thing after it that is left. If nothing of it can be played yet, or any more, the page says so |
| Settings, **Save after a hard impact** | Off by default, with the text of section 5 |
| Impact noticed | The same as after a tap: "Moment saved after an impact, 14:05". It asks nothing and does nothing else |
| Next time Colmena is opened | "2 moments were saved after an impact. Look at them soon: only the newest 10 stay protected, fewer if storage runs low." With "Look at them", and there "Keep" or "Not needed" |

The button is for a passenger or for when the car stands. The notification has to be pulled down first. The help text says so.

## 2. One path for both

`MomentKeeper` in `:domain` has one function, `save(cause)`. The time is that of the video when it is called. The button and the detector call it. It lives with the recording, not with a page, and is reached through the foreground service, as "Stop" is today.

Protecting never waits for writing. On `save`, in this order:

1. **Hold, at once.** Every finished clip in the window is reported to the clean-up as in use (`setInUse`, with a holder of its own), and nothing deletes a clip by itself that a mark needs. A clip that is still being written is unknown to the clean-up.
2. **Lock what is finished**: `keepMoments` moves each finished clip in the window to `recordings-kept`.
3. **At the same time, write the mark**: one line in `no_backup/moments/<trip id>.csv` with time, cause, and for an impact its figures, written through to the storage (`FileDescriptor.sync`). On its own thread, never on the one that writes the video. If it fails, again after 1, 5 and 30 seconds and with every new clip.
4. **"Moment saved" appears only when the finished clips are locked and the mark is on the storage.** The seconds after a tap always lie in the clip that is still being written. Until that one is finished, only the mark protects it against the app being killed. If the mark cannot be written or a clip cannot be locked: "Moment is protected, but not everything could be saved yet".

**The rest is locked when it is saved.** `commitFile` moves a marked clip straight from `recordings-pending` to `recordings-kept`, so there is no moment in which it lies unprotected. This covers all three ways: saved normally, saved late, and recovered after an interruption. A clip whose length cannot be read is locked if it could overlap.

**At the next launch** the marks are applied to finished clips before the list of videos is published for the first time. The clean-up waits for that list, so it cannot come first.

**Each mark is applied once.** The file also notes which clips the moment locked itself, written before the clip is moved, and whether the moment was looked at or released. Otherwise a clip that the user no longer wants to keep would be locked again at every launch. Releasing a moment frees **only the clips that this moment locked itself, and only if no other moment names them**. A clip the user had kept before stays kept.

**Time** is that of the trip (`TripClock`), as in the names of the clips and in the logs, not the phone's clock.

| Edge | What happens |
|---|---|
| The window crosses the border of two clips | Both are kept |
| Less than 30 seconds after the start | From the start |
| The recording ends within the 30 seconds after | Until the end. A new recording is not added |
| "Record" was pressed, but the camera is still opening | "Saving moment". It counts from the first picture of the recording |
| The recording starts again by itself, because the camera gave nothing with fewer pictures | Same trip, same moment: the clip before and the one after are kept, as far as they lie in the window. A tap in between counts from the start of the recording, which is a few seconds earlier |
| Another tap or impact while the window is still open | One moment, whose end moves on. A shaking car makes one moment, not twenty |
| Colmena is killed | The mark is on the storage. At the next launch the recovered clip goes straight to the kept ones |
| The phone loses power | As above. But the last seconds of the *video* can be missing, half a minute or more, because the system writes it out later: also at the end of a clip that was just finished, and all of a clip that is shorter. If nothing is left of a trip, its marks go too. Many phones use another file system than the emulator we measured with, and can lose more (section 6). Writing the video through after a mark would help, but it is **not built** |
| The impact itself destroys the phone, or ends the power before the mark | Nothing can be promised. If the phone starts again: a recording without an end counts as a moment, cause "cut off", and its last clip is kept. Only with the automatic part on |
| "Do not split" | The button keeps the whole recording, **at once**. On the record page Colmena then asks, the first time: "Keep" or "Do not keep", which takes the moment back. It asks only if this moment is the only one of the recording: an earlier one needs all of it too, so nothing could be taken back. Without an answer it stays kept. After a tap in the notification, or before the recording has begun, Colmena explains it when it is next opened, until the text was tapped. The automatic part is not available: "Needs shorter clips" |

**A mark is a file of the trip**, like the trip log: private, no location in it, deleted with the last video of the trip.

**A separate short file** is not needed to protect anything. It would be good for sharing: a cut at full seconds needs no new encoding, because there is a complete picture every second. It costs the space twice, so it is made on request on the trip page, never by itself. Last step, optional.

## 3. Limits, so that false alarms cannot fill the storage

Kept clips are never deleted automatically, and if only kept clips are left, a full storage stops the recording. So what Colmena locks by itself needs a limit. **A moment that is given up becomes a normal clip again, and a normal clip can be deleted.** The texts say so.

- **At most 10 moments after an impact that nobody has looked at.** With the eleventh, the oldest is given up. The newest is the likeliest to matter, and after a real crash the user looks soon.
- **"Cut off" moments are counted on their own**, at most 3. An empty battery or a forced stop also cuts a recording off, and that must not push out an impact.
- **At most a tenth of the storage** that videos can use, for both together; "cut off" ones go first.
- **When the storage is full**, moments nobody has looked at are given up only inside `makeRoom`, only after all other clips that may go, oldest first, and never the newest one. With "Stop recording" as the choice for a full storage, none is given up: the recording stops, as the user wanted.
- "Keep" or "Stop keeping" on such a clip in the gallery counts as having looked at it.
- **Moments saved with the button have no limit.** When kept videos pass half of the space for videos, Colmena says so on its pages, until it was read, and again only if they had been below that: "Kept videos use half of the space. They are never deleted by themselves, and when only kept videos are left, recording stops." Not while recording: the driver could do nothing about it. (Built with step 3.)

Ten moments with two clips each: about 1 GB with clips of 3 minutes at "Space saver", 4.6 GB at "High", and 15 GB with clips of 10 minutes at "High".

## 4. Noticing an impact

**What the phone gives.** [Android's sensor page](https://developer.android.com/develop/sensors-and-location/sensors/sensors_overview): no permission is needed up to 200 values a second, and in the background only an app with a foreground service gets values; ours has one. [Android's rules for phone makers](https://source.android.com/docs/compatibility/14/android-14-cdd) ask for at least 4 g on every axis and 100 values a second on a handheld device. **So on some phones everything above 4 g looks like 4 g.** Therefore the peak alone is a poor sign; length and change of speed count.

**What sources say:**

| Event | Figure | Source |
|---|---|---|
| Event recorders in US cars start | Speed changes by 8 km/h within 150 ms | [49 CFR 563.5](https://www.law.cornell.edu/cfr/text/49/563.5) |
| Rapid braking | Studied from 0.35 g; "very few" events of 0.75 g or more | [AAA LongROAD study](https://aaafoundation.org/predictors-of-rapid-deceleration-events-among-older-drivers-aaa-longroad-study) |
| Phone dropped inside a car | About 2 g on each axis, nearly 3 g on one | [WreckWatch](https://www.dre.vanderbilt.edu/~schmidt/PDF/wreckwatchj.pdf). One phone of 2009, one shown fall, onto the seat |
| Limit used against false alarms | 4 g, together with speed | WreckWatch. Chosen by its authors, not found by crash tests |
| Potholes | Found by phones from about 0.4 g up and down | [Mednis and others](https://www.edi.lv/publications/real-time-pothole-detection-using-android-smartphones-with-accelerometers/), taken from their slides |

We found no study that compares a phone in a holder with the car in a real crash.

**What public crash tests show.** Three tests of the US road safety authority NHTSA, worked out by us from sensors on the car's body away from the point of impact, averaged over 10 ms as a phone would roughly see it:

| Test | Highest | Time above 4 g | Change of speed in 150 ms | The same, if the sensor stops at 4 g |
|---|---|---|---|---|
| 10000, front, 57 km/h | 33 to 35 g | 90 ms | 64 km/h | 13 to 15 km/h |
| 5366, front, 40 km/h | 20 to 21 g | 90 ms | 42 to 44 km/h | 12 km/h |
| 6284, side against a pole, 32 km/h | 11 to 18 g | 110 to 150 ms | 35 to 42 km/h | 15 to 20 km/h |

So these severe crashes are **long**: about a tenth of a second. A sensor that stops at 4 g still shows 12 to 20 km/h, which is above 8, but not by much. A weaker or shorter crash can fall below on such a phone.

Gravity takes part of the range. On a level road it is across the force of a crash, and in any position of the phone about 12 km/h remain from 90 ms. If the force comes along gravity, as in a rollover or a hard landing, only 3 g are left before a 4 g sensor stops: 9.5 km/h.

**The rule to start with.** `ImpactDetector` in `:domain`, pure, 100 values a second. It only begins to calculate when the total passes 2.2 g. Gravity is then the median, per axis, of the 10 seconds before. A median is not moved by potholes, and unlike a value that is frozen in unrest it does not depend on a smooth road. With less than 2 seconds of values nothing is decided.

**Each value counts with the time the sensor gave it**, not when it arrived, because values come in packets. Android defines that time on the same clock as the trip's. Then all of these:

1. The speed changes by 8 km/h or more within 150 ms, over all axes, because nobody knows how the phone is turned.
2. For at least 40 ms of that time: more than 2 g without gravity, **and more than 2.2 g in total with it**. Turning the phone by 100 degrees or more meets rule 1 on its own, because gravity then points elsewhere; but the total stays near 1 g.
3. No fall just before: less than 0.3 g in total, for 150 ms or more, within the last second. A falling phone is weightless; a car is not.
4. Not if the car has stood for the last 5 minutes. **This rejects only if the position was known all that time**, so never without the trip log, without a signal or with only the approximate location. The settings say that it works better with the trip log. Speed at the moment itself is no condition, because a standing car can be hit too.

| Not a crash | Why it should not count | How sure |
|---|---|---|
| Hard braking | 1 g for 150 ms is only 5.3 km/h | Sure |
| Phone falls down | Weightless before, then very short. From 1 m it falls for 0.45 s | Likely. It can hit something twice on the way |
| Pothole, speed bump | Short, and up and down cancel out | Must be measured. A loose holder can swing |
| Door, boot | Short and weak | Must be measured |
| Taken out of the holder, turned over | Long, but the total stays near 1 g | Likely. Must be measured |

| A crash that it misses | |
|---|---|
| Slow ones, such as parking bumps | Below 8 km/h by design |
| The car leaves the road or rolls over | It can be weightless for a moment, which rule 3 takes for a falling phone |
| The phone flies out of its holder first | It then measures itself, not the car, and may be weightless too |
| A phone whose sensor stops at 4 g, and a crash that is not severe | Too little is left above the limit |
| A soft holder, a bag, a pocket | Stretches the impact and makes it weaker. WreckWatch says the same |
| The recording is not running | Nothing is noticed |

**What the rule does with made-up signals.** Built and tested, used by nothing yet. The signals are calculated, not measured: a push that swells and fades, with some unrest of the road, each in 100 positions of the phone and for a sensor that stops at 4, 8 and 16 g. The severe crashes have the height and the change of speed of the three tests above and are above 4 g for a little less time. We did not use NHTSA's own signals, because we could not read under which terms they may be passed on. **So this table shows what the rule does, not how cars and phones behave.** Only step 5 can show that.

| Signal | Result |
|---|---|
| Like tests 10000, 5366 and 6284; level, up and down. Level also in a soft holder, and 5366 on a very bad road | Found in every position, with every sensor |
| Weaker, level, over 100 to 200 ms | Found from 10 km/h. At 7 km/h not |
| Weaker, over 300 ms | Found from 11 km/h |
| The same, but the force takes weight off | Found from 11 km/h over 150 ms, and only from 19 km/h over 300 ms |
| Short, 60 ms, and a sensor that stops at 4 g | **Missed in some positions**, most of all if the force lies along one axis: at 10 km/h in three of four, at 20 in one of seven, at 40 in one of 40, and at 70 still in one of 100. With a sensor up to 8 g found in every position from 9 km/h |
| Any crash within a second after 200 ms without weight | **Missed** |
| Parking bump, 5 km/h | Missed, by design |
| 10 km/h, phone in a bag | **Missed** |
| Braking with 1 g, pothole with 3 g for 30 ms, speed bump with 1.5 g, the same taken fast with 3 g, door, dip | No false alarm. The bump taken fast has the least room: at twice the force it is one |
| The same in a holder that swings 8 times a second or faster | No false alarm |
| Speed bump in a **loose holder** that swings 3 or 4 times a second; taken fast, up to 5 times | **False alarm** |
| Phone falls from 5 to 120 cm, onto something hard, a mat or a seat | No false alarm, except from 11 to 13 cm onto a seat that throws it up again strongly |
| Phone **spins while it falls** onto a seat | **False alarm**: it is not weightless at the sensor. Onto a mat or something hard, none |
| Phone is taken out of the holder, turned over, then a speed bump | No false alarm |
| Phone is **shaken hard** in the hand | **False alarm** at 4 times a second from about 3 g. Slower shaking needs less, about 2 g (tried once, in no test) |

The loose holder is the most likely one in daily use. The rule stays as it is until step 5 shows how often this happens.

Left open by the rule above and decided while building: values more than 50 ms apart say nothing about the time between them; a position counts as known while they come at least every 10 seconds; after an impact the next is told after a second at the earliest.

**Power.** The sensor runs only while recording with the setting on. Values are handed over in packets of half a second, so the processor is not woken a hundred times a second. What it costs is measured with the battery and heat log.

**The phone's own crash detection is something else.** [Google's page](https://support.google.com/pixelphone/answer/7055029) says that it uses location, motion and sound, "may not be able to detect all crashes", and can be set off by other "high-impact activities". Colmena neither uses nor replaces it.

## 5. What the user reads

Under the switch, always visible, not behind a link:

> **Save after a hard impact.** If the phone feels a hard impact while recording, Colmena keeps the clips around it. Look at them soon: only the newest 10 stay protected, fewer if storage runs low. It will miss some crashes, and it can react to other things, such as a dropped phone. **It never calls for help and tells nobody.** In an emergency, call the emergency number yourself.

The sentence that begins with "Look at them soon" depends on the limit, which is not decided yet.

Never used, in the app, on its pages or in a store: "crash detection", "detects crashes", "safety", "protects you".

## 6. What is not known

| Question | Answered by |
|---|---|
| How strong potholes, doors and handling are in a holder | Step 5, on normal drives |
| How much a holder changes an impact | Not by us. No crash with a phone is tried. This stays unknown, and is why the text above says so |
| Light crashes | Hardly in the public data: the tests there are mostly at 32 km/h and more |
| How often it is wrong | Step 5: how many hours of driving would have had a false moment. **Aim: at most one in 20 hours, otherwise it is not published.** 20 hours without any do not show that: the true rate could still be one in 7. It takes **60 hours without any, or 95 hours with one**, to be 95 % sure. And that holds only for the cars, phones and holders that were tried |
| Whether writing the open clip through after a mark causes a pause | **It holds up the recorder** (below). Whether pictures are lost by that must be measured on a phone, with its amounts of data |
| Whether the phone's own crash detection still gets sound while Colmena records sound | Not tested. No official statement found |

**Writing the open clip through, measured on an emulator with Android 13** (ext4, almost still picture, about 0.05 MB a second; a phone writes about 1.25 MB a second at "High"). The power was cut by ending the emulator the hard way, 2 seconds after "Moment saved".

| | Without | With, at once, after 5 and after 30 seconds |
|---|---|---|
| Longest time the recorder waited for one write, 4 moments in 2.5 minutes | 11 ms | 34 ms, and 4 times more than 20 ms |
| Left of the 27 s of a clip after the power was cut | 12 s in one run, nothing in another | 24 s |
| Left of 42 s | 33 s | Not tried |
| Tap 2 s after the border: left of the 60 s before it, and of the clip after it | 53 s, and nothing | 53 s, and 2 s |
| The mark, and the lock on what was left | There each time | There each time |

A write waits until the storage is done with the same part of the file, so the more there is to write out, the longer it takes: on a phone perhaps 20 times as much at once. The encoder can bridge a short wait, but how long has not been measured. So it stays out until a phone shows that no picture is lost.

**On a phone more can be missing.** The emulator uses the file system ext4. Many phones use F2FS, which by default makes a safe state of everything only every 60 seconds, so there it may be more than in the table. Not measured.

## 7. Steps to build

Each is a commit of its own.

Steps 1 to 4 are built, step 3 without the writing through.

| No. | Step | |
|---|---|---|
| 1 | `MomentKeeper`, the file of marks, locking at once and when saving (normal, late, recovered), and the button in the notification | **Smallest step that already helps, also behind navigation** |
| 2 | The button on the record page, and the moments on the trip page | |
| 3 | After an interruption: recover, lock, clean up. Writing the open clip through after a mark, if it causes no pause | The second part would protect the video itself when the power fails |
| 4 | `ImpactDetector` with its tests. Nothing uses it yet | |
| 5 | Only watching: with the battery and heat log on, the log gets the strongest jolt and the largest change of speed of every 30 seconds, and whether the rule would have acted. Changes the rule of plan v9 that the log uses no sensor, so its text in the settings changes too | Data from normal drives. Takes the longest |
| 6 | The setting, the limits of section 3, "cut off", and the notice at the next opening | Only after step 5 has met the aim and the limit is decided |
| 7 | A tile in Android's quick settings: one swipe and one tap from any app | Optional |
| 8 | Short file for sharing | Optional |

## 8. Tests

**Data for the detector**

- **Crash tests:** not done, calculated signals are used instead (section 4). NHTSA's [vehicle database](https://nrd.api.nhtsa.dot.gov/nhtsa/vehicle/swagger-ui/index.html) can be read by anybody, but its terms have to be read first; the signals of one test are 2 to 8 MB. Ten tests: front, side, rear, different speeds. Only the few channels needed go into the tests, reduced to 100 values a second, with the number of the test. **What they mean:** those sensors are screwed to the car. They show what the car feels, not what a phone in a holder feels. So they can prove that the rule misses a severe crash, but never that it finds all.
- Each signal is also tried turned to any position, with gravity added, cut off at 4, 8 and 16 g, and made weaker and longer, to see where the rule stops noticing. Also along gravity, and with a weightless moment before.
- **Not crashes:** the drives of step 5; and with a phone nobody minds: falls onto a car seat and a floor mat, in and out of the holder, doors.

Unit tests: detector as above, turning the phone by any angle, missing and uneven values, packets that arrive late, position known only partly, no sensor; window over one, two and three clips, start, end, merging; locking when saved normally, late and recovered, and with an unknown length; the mark fails, then succeeds; a mark is applied once; release with a clip that two moments name, or that the user had kept before; every limit, "cut off" beside impacts; `makeRoom` with both choices for a full storage; "Do not split".

On the emulator. Its console can set the sensor (`sensor set acceleration`), but holds each value far longer than 10 ms, so it tests the path and not the rule:

| No. | Test |
|---|---|
| 143 | Another app in front, activity destroyed: button in the notification, folded and unfolded, clip kept, text silent. Portrait, landscape, lock screen, dark, large text. Android 9, 13 and 17. A tap after the recording has ended does nothing |
| 144 | Tap 10 seconds after the start, 10 seconds before the end, and 5 seconds before and after the border of two clips |
| 145 | Tap five times in 20 seconds: one moment |
| 146 | Tap, then kill the app at once, before and after "Moment saved": at the next launch the recovered clip is kept if the mark was written, also with "delete after" due. Stop keeping it, start again: it stays not kept |
| 147 | Storage nearly full, "Delete oldest": normal clips go first, then unseen automatic moments, never the newest and never what the user kept. "Stop recording": nothing is given up. Storage too full for the mark: the text says so, the clip stays while the app runs |
| 148 | Automatic off: the sensor is not in use (`dumpsys sensorservice`). On: only while recording |
| 149 | Impact through the console, another app in front and with the screen off: moment saved |
| 150 | Eleven impacts: ten are kept. One looked at and kept stays, whatever follows. Five recordings cut off: no impact is given up for them |
| 151 | "Do not split": both buttons lock first. That on the page asks afterwards, and "Do not keep" takes it back; that in the notification explains later; the automatic part is not available |
| 152 | Delete the videos of a trip: its marks go with the last one |
| 153 | Update from 6.3: kept clips stay kept, the setting is off |
| 154 | 200 % text and screen reader; the text of section 5 is there in full |

On a real phone:

| No. | Test |
|---|---|
| 155 | 20 moments during one recording: longest pause as without them |
| 156 | 40 minutes with the sensor on and off: battery and temperature |
| 157 | Normal driving, watching only: 60 hours without a false moment, or 95 with one. For each: what was it? |
