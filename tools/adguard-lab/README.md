# adguard-lab

A Python model of the app's ad blocker (`adguard` module) that reads the same `rules.json`. Use it to try rule
changes against real responses captured from your API without rebuilding the app, then publish the new rules file
(Developer options > Ad blocker > Detection rules).

```
python3 adguard_lab.py json  response.json                       # what layer 1 would remove, and why
python3 adguard_lab.py hls   index.m3u8 https://cdn/.../index.m3u8 # what layer 3 would remove
python3 adguard_lab.py url   "https://..." image|player|other     # layer 2 decision
python3 verify_mock.py  out/   # full check against the demo assets (needs ffmpeg): 112 checks + before/after images
python3 selftest_mirror.py      # 21 of the 25 in-app self-test checks against the model (22 checks)
```
The Kotlin code is the source of truth; keep both in step when changing the algorithm.
