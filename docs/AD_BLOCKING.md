# How EduStream removes ads

The backend mixes ads into the responses for students' API keys. The app removes them on the device, the way ad
blockers for video sites do, but built in. Everything lives in the `:adguard` module.

```
            API / CDN / ad servers
                     |
      OkHttp  [API-key interceptor] -> [AdGuard interceptor] -> network
                                        |  layer 2: stop ad/tracking requests
                                        |  layer 1: clean API JSON
                                        |  layer 3: clean HLS / DASH manifests
                     v
      app (parses clean JSON)     ExoPlayer (plays clean streams)  <- layer 4: playback safety net
```

## Detecting ads without knowing them

There is no list of ad servers or field names. Every value gets **weighted evidence** from patterns that ad systems
cannot avoid. Something is removed only when its total crosses a threshold. When unsure, it is kept.

| Evidence | Examples | Where |
|---|---|---|
| Ad-industry vocabulary in names (whole words only: `ad` never matches `address`) | `adBreaks`, `preRoll`, `impressionPixels`, `sponsored`, `monetization`, `clickThrough` | field names, host/path words |
| Ad standards | VAST/VMAP documents, VAST-like objects (`impression` + `creatives` + `trackingEvents`), SCTE-35 cue tags, DATERANGE `SCTE35-OUT`, HLS interstitials, DASH SCTE-35 event streams | JSON values, playlists, manifests |
| Ad-tag and tracking URL shapes | unfilled macros (`[CACHEBUSTER]`, `[TIMESTAMP]`, `%%..%%`), `correlator=`, `cust_params=`, `utm_*`, pixel files (`1x1.gif`, `/imp`, `/collect`) | any URL |
| Flags and types | `"isSponsored": true`, `"type": "promo"`, `"kind": "banner"` | list items |
| Structure | a list item shaped like a lesson but flagged as sponsored; an object that is only ad links plus settings; a short run of stream segments between discontinuities from another server with different naming | JSON, playlists |
| Origin | the API server and the lesson servers are trusted; third-party servers add a little suspicion | requests, URLs |
| Consistency with the API | removing ad segments must bring the stream to the lesson length the API reported, otherwise nothing is removed | streams |
| Learning | sources identified with high confidence (e.g. a tracking host) are remembered and blocked next time, even on harmless-looking URLs; obfuscated ad fields (`k9`) are remembered too | all layers |

All terms, weights and thresholds are in `adguard/src/main/assets/adguard/rules.json`. An admin can publish a newer
rules file (HTTPS URL) and apply it from the debug screen without an app update. `tools/adguard-lab` runs the same rules
on captured responses offline (`python3 adguard_lab.py json response.json`).

## The four layers

**1. Clean the data (JSON).** First the lessons are found (objects with an id, a title and a video, duration or
thumbnail). Their own fields (title, description, stream, captions, chapters, licence...) are protected; only ad
fields inside them can go. A lesson is removed only if it declares itself an ad (`sponsored: true`, `type: promo`) or
its video is an ad. Access-control, error and paging fields (`error`, `permissions`, `subject`, `key`, `next`, `total`...)
are never touched, and error responses (4xx/5xx) are never inspected. The cleaner can only **delete**: the result is
always a subset of the original, so it cannot unlock or expose anything. Ad-free responses pass through
byte-for-byte. The timing of ad breaks found in removed schedules is kept for layer 4.

**2. Stop ad requests.** Every request carries its purpose (API, image, player, preview). API calls and the selected
lesson's stream are always allowed. Other requests are scored: VAST/VMAP fetches get an empty "no ads" document,
beacons and pixels get `204`, and none of them leaves the phone. Player requests need much stronger evidence,
because blocking a needed segment would break playback.

**3. Clean the streams.** HLS media playlists lose their ad segments (cue-tag ranges, DATERANGE ranges via
program-date-time, interstitial tags, and unmarked off-server runs). Playback stays seamless: discontinuity tags
are kept, encryption keys and init segments are re-declared where needed, and live playlists get consistent
media-sequence numbers across refreshes. Static multi-period DASH manifests lose their ad periods and are re-timed.

Fail-safes: if removal would make a stream shorter than the lesson, or remove everything or most of it, the
playlist is left untouched.

**4. Safety net while playing** (also in background play):
* Ads baked into the video file are skipped. This only happens when the API declared the break and the stream is
  exactly that much longer than the lesson.
* In-stream SCTE-35 signals (TS splice_insert, emsg) are skipped.
* Queue items that are not one of the student's lessons are skipped.
* If playback fails after cleaning, the lesson reloads once without stream cleaning, so the video plays instead of
  showing an error.

## What was verified (and how)

* **Reference model.** `tools/adguard-lab` is a line-by-line Python model of the Kotlin engine. It uses the same rules
  file and runs against every demo asset: `python3 tools/adguard-lab/verify_mock.py` gives **112/112 checks**.
  * Every ad form is removed from the science and math responses, and all 7 lessons are kept.
  * The ad-free control responses are byte-identical.
  * Ad and tracking requests are blocked; lesson, thumbnail and API requests are allowed.
  * Ad segments are removed from all 5 ad-carrying streams in both qualities, and lengths match the lessons exactly.
  * Every cleaned stream decodes end-to-end with ffmpeg.
  * The lesson with a legitimate discontinuity is untouched, and live sequence numbers stay consistent.
* **Self-test scenarios.** The in-app self-test has 25 checks. `python3 tools/adguard-lab/selftest_mirror.py` re-runs
  21 of them against the Python model as 22 checks (SCTE-35 hex and base64 are counted separately) and gives **22/22**.
  The other 4 (delete-only, 401 and API key untouched, malformed response, off switch) run only in the Kotlin unit tests.
* **Visual proof.** `docs/proof/*_before.png` / `*_after.png` show one frame per stream segment, before and after
  cleaning.
* **Kotlin unit tests.** `adguard/src/test` runs the self-test suite and the demo-asset checks. `app/src/test` covers
  the JSON mapper on raw and cleaned responses. Run them with `gradle :adguard:testDebugUnitTest :app:testDebugUnitTest`
  (CI does this).

## Limitations and how to handle them

| Limitation | Why | What to do |
|---|---|---|
| Ads burned into the video pixels with no markers and no ad schedule in the API | Nothing distinguishes those frames from the lesson on the client | Ask whoever encodes the videos to emit SCTE-35 / DATERANGE markers (standard for ad insertion), or to keep the ad schedule in the API. The safety net logs "stream is N s longer than the lesson" so these videos can be found |
| Ads in **live** streams | You can't skip ahead of the live edge. Removed segments make the player catch up, which can cause a short rebuffer. Low-latency HLS playlists are left untouched | Use on-demand (VOD) packaging for lessons |
| Ad segments served from the lesson's own server, with the same naming and no markers | Indistinguishable by design; removing them could cut real content | Same as row 1: markers |
| An alternate audio/caption rendition without ad markers while the video rendition has them | Each playlist is cleaned on its own evidence | Standard ad-insertion packagers mark every rendition; muxed streams (like the demo) are unaffected |
| Requests made outside the app's HTTP stack (a future WebView or third-party SDK with its own client) | Layer 2 only sees OkHttp traffic | Route them through the same OkHttp client, or add `WebViewClient.shouldInterceptRequest` |
| Encrypted SCTE-35 payloads | Can't be decoded | The cue tag itself still marks the break |
| The ad server may notice missing impressions | Blocking beacons is the point | An organisational / contract decision |
| False positives | A lesson explicitly flagged `sponsored` or `type: promo` is removed by design. Everything else needs strong evidence, and title/description text is never used as evidence | Tune weights/thresholds in `rules.json`. Every removal is listed with its reasons in the event log |
