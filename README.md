# EduStream - Android app for the school video library

EduStream lets students watch the lessons their API key gives them access to, with a YouTube-style player
(double-tap seeking, hold for 2x, gestures, picture-in-picture, background audio with lock-screen and headset
controls, resume, autoplay) and a built-in **ad blocker** that removes the ads the backend mixes into its responses
and video streams - without touching the access control.

* Native Kotlin, Jetpack Compose, Media3 (ExoPlayer + MediaSession), OkHttp. Android 8.0+ (minSdk 26).
* `:app` - the app. `:adguard` - the ad blocker, a separate module that can be switched off or deleted.
* **Demo mode** is built in: a mock backend with real HLS lessons and ads in every form, so everything can be
  tried without a server.

---

## 1. Run it

**Android Studio (recommended)**

1. Install Android Studio (Ladybug 2024.2 or newer).
2. *File > Open* and choose this folder. Let Gradle sync (it downloads Gradle 8.11.1 and the libraries).
3. Connect a phone with USB debugging (or start an emulator, Android 8.0+), then press **Run**.

**No Android Studio: build the APK on GitHub**

Push the folder to a GitHub repository. The included workflow (`.github/workflows/android.yml`) runs the unit
tests and builds the APK; download **edustream-apk** from the run in the *Actions* tab and install `app-debug.apk`.

**Command line** (Gradle 8.11+ and Android SDK installed): run `gradle wrapper` once to create `./gradlew`, then
`./gradlew :app:assembleDebug` (APK in `app/build/outputs/apk/debug/`) and
`./gradlew :adguard:testDebugUnitTest :app:testDebugUnitTest` for the tests.

## 2. Try it in demo mode

On first launch the app asks for a key. With no server configured it runs in demo mode; tap one of these:

| Key | What you get |
|---|---|
| `SCIENCE-DEMO-KEY` | 4 science lessons. The backend injects ads everywhere: sponsored items, ad schedules, VAST/VMAP, tracking pixels, banners, pre-/mid-roll ads in the streams, an ad baked into one video file. |
| `MATH-DEMO-KEY` | 3 math lessons. Different response format with ads hidden under meaningless field names (`x_pl`, `k9`), a tracking pixel disguised as a thumbnail, same-server SCTE-35 ads. |
| `CLEAN-DEMO-KEY` | Science lessons from an ad-free backend: the ad blocker must leave everything byte-for-byte unchanged. |
| `NOACCESS-DEMO-KEY` | A key with no subjects: shows the "contact your teacher" message. Any other key: "This key isn't valid". |

Lessons show a "Lesson time" clock, so you can see that ad removal never skips lesson content; ads are bright full
screen "ADVERTISEMENT" spots with beeping audio, impossible to miss if one gets through.

## 2b. Lessons and YouTube tabs

The app opens on two bottom tabs. **Lessons** shows the key entry until a key is saved, then the school's lessons.
**YouTube** is a YouTube-style home loaded with a **YouTube Data API v3 key** (enter it in the tab; it is stored encrypted
on the device). It has topic chips (For you, Trending, Learn, Science, Math, ...), search, and a watch page that plays the
video in YouTube's official embedded player with an **Up next** list.

* **Recommendations:** every video opened is saved to a watch history on the device (last 150; *Watched* chip, *Clear
  history*). *For you* and *Up next* are ranked from that history: videos from the channels and about the topics you watch
  most, recent watches count more (a watch's weight halves every 14 days), already-watched videos are dropped and no
  channel fills the top. See `app/src/main/java/org/edustream/app/data/youtube/Recommender.kt`. Until there is history,
  *For you* shows trending videos.
* **Quota:** results are cached for 30 minutes. A search costs 100 units of the default 10,000 per day; a refresh of
  *For you* costs about 100, trending and channel uploads cost 1-2.
* YouTube's own ads play as normal and the app's ad blocker is not involved (the embedded player does not use the app's
  network stack). Liking, commenting and subscribing need a signed-in YouTube account, so the watch page offers *Share*
  and *Open in YouTube*.

## 3. Check the ad blocker

*Settings > Developer options > Ad blocker debug view* (Developer options are visible in debug builds; in a release
build tap *Version* five times).

* **Counters**: ad items removed from API responses, ad/tracking requests stopped, ad segments removed from streams,
  ads skipped during playback, fail-safe activations.
* **Run self-test**: 25 checks with ads in API responses, ad and tracking requests, and ad segments in HLS/DASH
  streams. It also checks that ad-free data passes unchanged, that 401/403 responses and the API key are untouched,
  and the off switch. Runs in a sandbox.
* **Demo backend log**: requests that actually reached the fake ad servers. It stays at **0** while blocking is on.
  Turn blocking off and the sponsored items, the yellow ad screens and the beeps come back, and the log fills.
  *Simulate ad traffic* sends typical ad-SDK requests through the app's real network stack.
* **Event log**: every removal with the evidence that triggered it ("ad macro placeholder in the URL", "inside an ad
  break signalled by SCTE-35 cue tags", ...).
* **Learned sources**, **detection rules** (version, download a newer rules file, reset).

## 4. Connect your API

Either in the app: *Settings > Developer options > API connection* (then *Save*, *Test connection*), or as build
defaults in `app/build.gradle.kts` (`DEFAULT_API_BASE_URL`, ...). Saving a new server turns demo mode off and asks for
the key again.

| Setting | Default | Meaning |
|---|---|---|
| Base URL | (empty = demo) | e.g. `https://videos.example.org/api/v1/` |
| Video list path | `videos` | `GET <base>/videos` returns the videos the key may see |
| Video details path | `videos/{id}` | optional; one video with related videos / playback info. Empty = not used |
| Key header / prefix | `X-API-Key` / empty | e.g. header `Authorization` with prefix `Bearer ` |
| Key as query parameter | empty | e.g. `api_key` to send `?api_key=...` instead of a header |
| Send key to media servers | off | only if your video / image servers also need the key |
| Share time parameter | `t` | "Start at 1:23" share links get `?t=83` |

**What the app reads.** Any JSON shape works as long as it contains a list of video objects. Each needs an id, a title
and a playable URL (HLS `.m3u8`, DASH `.mpd` or MP4). It also uses duration (seconds, ms, `mm:ss` or ISO-8601),
thumbnail, description, category, teacher, captions (WebVTT/SRT) and the original source link (used for sharing)
when present. Field names are matched by alias (`id/videoId/vid`, `title/name`, `thumbnail/img/poster`,
`hls/streamUrl/sources[]`, `captions/subtitles/subs`, `sourceUrl/shareUrl/link`, ...), see
`app/src/main/java/org/edustream/app/data/VideoJsonMapper.kt`. Add an alias there if your API uses another name.

**Errors.** HTTP 401 shows "This key isn't valid", 403 or an empty list shows "This key doesn't have access", both with
"contact your teacher". Offline and server errors get their own messages and retry. The key is stored encrypted
(AES-256-GCM key in the Android Keystore) and can be changed or removed in *Settings*.

## 5. How the ad blocker works (short)

It sits between the API and the player as an OkHttp interceptor plus a player listener:

1. **Clean the data**: every API response is scanned and anything that looks like ad data is deleted before
   the app parses it: sponsored items, ad schedules, VAST/VMAP, tracking pixels/beacons, banners, ad flags. It only
   deletes; it never adds or changes a value and never touches error, access or paging fields.
2. **Stop ad requests**: requests whose URL looks like an ad tag, beacon or pixel are answered locally (empty
   VAST / 204) and never leave the phone. The API and the lesson's stream are always allowed.
3. **Clean the streams**: ad segments are removed from HLS playlists (SCTE-35 cue tags, DATERANGE,
   interstitials, unmarked ads from other servers) and ad periods from DASH manifests, so playback is seamless.
4. **Safety net**: ads baked into a video are skipped when the API's ad schedule and the stream length prove
   they are there. In-stream SCTE-35 signals are skipped too. If playback ever fails after cleaning, the lesson
   reloads without cleaning.

No list of ad servers or field names is used; detection is weighted evidence from ad-industry patterns, configured in
`adguard/src/main/assets/adguard/rules.json`, updatable at runtime. Sources identified with high confidence are
learned. When unsure, it lets content through. Details and limitations: **[docs/AD_BLOCKING.md](docs/AD_BLOCKING.md)**.

**Switch off**: *Developer options > Ad blocking*. **Remove completely** (e.g. once the backend is fixed):
1. `settings.gradle.kts`: delete `include(":adguard")`; `app/build.gradle.kts`: delete `implementation(project(":adguard"))`.
2. Delete the lines marked `// AdGuard` in `AppGraph.kt`, `HttpClients.kt`, `PlaybackService.kt`, `MediaItemFactory.kt`,
   `DeveloperScreen.kt` and the `AD_BLOCKER` route in `AppNavHost.kt`.
3. In `HttpClients.kt` / `ApiKeyInterceptor` replace the `RequestPurpose`/`PurposeTagger` tags with plain clients.
4. Delete the `adguard/` folder.

## 6. Player gestures

Double-tap right/left: +/-10 s (keep tapping: 20 s, 30 s...). Press and hold: 2x. Tap: show/hide controls.
Seek bar: drag to scrub with a frame preview. Swipe up on the player: fullscreen. In fullscreen, swipe down in the
middle: exit. Swipe vertically on the left/right side: brightness/volume. Swipe horizontally: scrub. Gear: quality,
speed, captions. Leaving the app plays on in picture-in-picture. Locking the screen or closing the PiP window
keeps or stops the audio (see *Settings > Background play*).

## 7. Project layout

```
app/       Android app (Compose UI, Media3 playback service, API client, demo backend in data/mock)
adguard/   the ad blocker: rules/, detect/, json/ (layer 1), net/ (layer 2), stream/ (layer 3),
           playback/ (layer 4), selftest/, ui/ (debug screen); unit tests in src/test
tools/mock-media/   regenerates the demo lessons, ads and mock API responses (Python + ffmpeg)
tools/adguard-lab/  Python model of the ad blocker: try rules changes against captured responses offline
docs/      design, limitations, before/after proof images
```
