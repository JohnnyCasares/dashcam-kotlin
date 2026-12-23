# Backend direction

A direction for later, not something to build now. Facts were checked in the linked official pages in December 2026; points marked (judgement) are not from a source. Prices were not checked, so none are given.

## Recommendation

One Kotlin API server, managed services for the hard parts, and separate GPU jobs for AI, all on Google Cloud, with LiveKit for live video.

| Part | Choice | Why | Alternative |
|---|---|---|---|
| API | **Ktor** (3.6.3) on Cloud Run | Kotlin like the app; [JWT and OpenID Connect built in](https://ktor.io/docs/server-auth.html) | Spring Boot: more built in, heavier |
| Login | **Firebase Authentication** | [Email, phone, Google and others](https://firebase.google.com/docs/auth) with ready SDKs; the server [verifies the token](https://firebase.google.com/docs/auth/admin/verify-id-tokens) | Keycloak: self-run |
| Database | **PostgreSQL** (Cloud SQL) | Users, devices, recordings, jobs and plate results are related data | Firestore: weaker for searching results |
| Video files | **Cloud Storage** | [Resumable uploads](https://docs.cloud.google.com/storage/docs/resumable-uploads), expiry rules | Any S3-compatible storage |
| Live | **LiveKit** (WebRTC) | Kotlin Android SDK, browser support, open source, hosted or self-run | RTMP in, HLS out |
| AI | **Queue + Cloud Run GPU jobs** | Long work with a GPU, paid only while running | Cloud Functions, see below |
| Dashboard | **TypeScript web app** | Best support for video and LiveKit in browsers (judgement) | Compose for Web: still [Beta](https://www.jetbrains.com/help/kotlin-multiplatform-dev/supported-platforms.html) |

**Shared with the app:** a new Kotlin Multiplatform module `:contract` holding only the request and response types (kotlinx.serialization), used by server and app. `:domain` stays free of it; `:data` translates.

## Uploads

1. The app asks the API to upload a finished recording. The API checks the user and creates a resumable session.
2. The phone sends the file **directly to storage**, never through the API. A session [lasts a week](https://docs.cloud.google.com/storage/docs/resumable-uploads), so a lost connection only means continuing.
3. [WorkManager](https://developer.android.com/develop/background-work/background-tasks/persistent) runs it, Wi-Fi only by default. Not a long `dataSync` service: Android limits those to [6 hours in 24](https://developer.android.com/develop/background-work/services/fgs/timeout).
4. The dashboard plays files through short-lived [signed links](https://docs.cloud.google.com/storage/docs/access-control/signed-urls).

An hour of video is about 4.5, 2.25 or 0.9 GB at our three qualities. Upload chosen clips first, not everything.

## Live viewing

Each phone publishes to a LiveKit room of its account; the dashboard or another phone joins as viewer. Ktor issues the [access token](https://docs.livekit.io/frontends/authentication/tokens/), whose permissions decide who may publish or watch.

- **WebRTC, not HLS:** HLS works in segments and lags by seconds. That suits many viewers, but not "tap in and look" (judgement).
- **Hosting:** start with LiveKit Cloud. LiveKit needs [open UDP ports](https://docs.livekit.io/transport/self-hosting/ports-firewall/), so self-hosting means a virtual machine, not Cloud Run.
- **Hard part: live and local recording at the same time.** Only one owner can hold the camera. LiveKit's own camera support would compete with our recorder. Our recorder must stay the owner and hand frames to LiveKit, with a second, lower-quality encoding for the network. Heat, data use and gap-free local recording must be proven in a trial **before** promising this feature.
- The foreground service already keeps camera and microphone alive in the background, so publishing can run there too.

## AI analysis

`upload finished -> message in Pub/Sub -> job -> results in PostgreSQL -> dashboard or push message`

The job reads frames at an interval (start with 1-2 per second), detects vehicles and plates, reads the text, and combines readings of the same plate over several frames. Store text, time, confidence and a small crop. Containers use Python, where these models live; Kotlin gains nothing here.

**Are Google functions suitable? Your doubt is right for the analysis, not for small steps.**

- Functions started by an event stop after [540 seconds, HTTP ones after 60 minutes](https://docs.cloud.google.com/functions/quotas). Requests are limited to 32 MB. An hour of footage does not fit reliably.
- Cloud Run **jobs** run up to [7 days, or 12 hours with a GPU](https://cloud.google.com/run/quotas) (GPU duration in preview), with [NVIDIA L4 or RTX PRO 6000](https://docs.cloud.google.com/run/docs/configuring/jobs/gpu). Long GPU tasks can be interrupted, so split videos into pieces and make each repeatable.
- A function is fine as the small link that reacts to a finished upload and starts a job.
- Pub/Sub can deliver a message [more than once](https://docs.cloud.google.com/pubsub/docs/subscription-overview): use one job per recording and model version.

For a first trial without own models: Google's [Video Intelligence text detection](https://docs.cloud.google.com/video-intelligence/docs/text-detection) on a few real recordings. How well it reads moving plates is unknown. Expect limits: at 2 Mbit/s, at night or at a distance many plates are not readable by anyone.

## Order

1. Login, API, database, list of recordings.
2. Upload of chosen clips, dashboard with playback, deletion.
3. AI on uploaded clips.
4. Trial of live plus local recording; then live viewing.

Uploads come before live: they are simpler, and AI needs them.

**Main costs:** GPU time (frames analysed), live minutes and traffic, stored video and its downloads, the always-on database. Limits per user, expiry dates and sampling few frames help most. Set a budget alert on the first day.

## Privacy

Plates, faces and voices in public footage are personal data in many places; the EU has [guidelines for video devices](https://www.edpb.europa.eu/our-work-tools/our-documents/guidelines/guidelines-32019-processing-personal-data-through-video_en). Rules differ by country, and some restrict dash cams, plate reading or audio. Get legal advice before other people use this.

- **Scope:** analyse only the user's own footage, for that user. No search across accounts, no shared plate database, no tracking of a plate over time.
- **Consent:** upload, live and AI are separate switches, all off by default. Audio upload is a further choice.
- **Retention:** automatic expiry, for example 30 days, unless a clip is kept. Plate results expire with their video.
- **Access:** every request checked against the account; short-lived links; a log of who viewed; live always visible on the phone.
- **Deletion:** removing a recording removes file, crops and results. Deleting the account removes everything.

## Fit with today's app

| Existing | Used for |
|---|---|
| `SessionState` / `RecordingSession` | Live status; rules for when publishing is allowed |
| `RecordingRepository.commit` | The moment a file is complete and may be queued |
| `VideoRecorder` port | Owner of the camera; live frames must come from its adapter |
| `SettingsRepository`, Settings page | Upload, live and AI switches |
| `BackgroundCapture`, foreground service | Live in the background |
| `AppContainer` | Connecting the new adapters |

**What will need work:**

- **Recordings have no lasting identity or upload state,** only files and names. A local database (id, account, upload state) is needed with uploads.
- **One file per trip.** Uploading or analysing starts only after the trip, and the files are large. Segments of a few minutes would help both; that is a change to the recorder.
- **The recorder has two outputs, preview and file.** Live needs a third. With front + rear recording, CameraX allows no further one, so live would have to take the composed picture.
- **The app has no accounts.** Existing recordings need a rule at first login: ask, never upload automatically.
- **Recordings contain no location or driving data.** If insights should use it, it has to be recorded from the start, with its own consent.

Nothing needs to change today. Do not add empty interfaces for this in advance.
