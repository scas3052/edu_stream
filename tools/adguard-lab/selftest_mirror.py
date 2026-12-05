#!/usr/bin/env python3
"""Runs the scenarios of adguard/.../selftest/AdGuardSelfTest.kt against the Python model, using the very same
fixtures (extracted from SelfTestFixtures.kt), to check that every built-in self-test is expected to pass."""
import json, os, re, sys, textwrap
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import adguard_lab as lab

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
KT = open(os.path.join(ROOT, "adguard/src/main/java/org/edustream/adguard/selftest/SelfTestFixtures.kt")).read()

def const(name):
    return re.search(r'const val %s = "([^"]*)"' % name, KT).group(1)

def raw(name):
    body = re.search(r'val %s = """(.*?)"""\.trimIndent\(\)' % name, KT, re.S).group(1)
    body = body.replace("$SCTE35_OUT_B64", const("SCTE35_OUT_B64")).replace("$SCTE35_OUT_HEX", const("SCTE35_OUT_HEX"))
    return textwrap.dedent(body).strip("\n")

HEAD = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-PLAYLIST-TYPE:VOD\n"
def content(a, b): return "".join("#EXTINF:4.000,\nseg_%03d.ts\n" % i for i in range(a, b + 1))
HEX, B64 = const("SCTE35_OUT_HEX"), const("SCTE35_OUT_B64")
HLS_CUE = HEAD + "#EXT-X-CUE-OUT:6.000\n#EXTINF:2.000,\nhttps://cdn.promo-partner.example/spots/snack/ad_000.ts\n" + \
    "#EXT-X-CUE-OUT-CONT:ElapsedTime=2.000,Duration=6.000\n#EXTINF:2.000,\nhttps://cdn.promo-partner.example/spots/snack/ad_001.ts\n" + \
    "#EXT-X-CUE-OUT-CONT:ElapsedTime=4.000,Duration=6.000\n#EXTINF:2.000,\nhttps://cdn.promo-partner.example/spots/snack/ad_002.ts\n" + \
    "#EXT-X-CUE-IN\n#EXT-X-DISCONTINUITY\n" + content(0, 5) + "#EXT-X-ENDLIST\n"
HLS_DATERANGE = HEAD + "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00.000Z\n" + content(0, 2) + \
    "#EXT-X-DISCONTINUITY\n#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:12.000Z\n" + \
    f'#EXT-X-DATERANGE:ID="break-1",START-DATE="2026-01-01T00:00:12.000Z",DURATION=8.000,SCTE35-OUT={HEX}\n' + \
    "#EXTINF:4.000,\nhttps://cdn.promo-partner.example/spots/boost/ad_000.ts\n#EXTINF:4.000,\nhttps://cdn.promo-partner.example/spots/boost/ad_001.ts\n" + \
    "#EXT-X-DISCONTINUITY\n#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:20.000Z\n" + content(3, 5) + "#EXT-X-ENDLIST\n"
HLS_UNMARKED = HEAD + content(0, 2) + "#EXT-X-DISCONTINUITY\n" + \
    "".join("#EXTINF:2.000,\nhttps://delivery.cdn-x93.example/v/7f3a/creative_6s_%05d.ts\n" % i for i in range(1, 4)) + \
    "#EXT-X-DISCONTINUITY\n" + content(3, 5) + "#EXT-X-ENDLIST\n"
HLS_LEGIT = HEAD + content(0, 2) + "#EXT-X-DISCONTINUITY\n" + content(3, 5) + "#EXT-X-ENDLIST\n"
HLS_INTERSTITIAL = HEAD + "#EXT-X-PROGRAM-DATE-TIME:2026-01-01T00:00:00.000Z\n" + content(0, 1) + \
    '#EXT-X-DATERANGE:ID="i1",CLASS="com.apple.hls.interstitial",START-DATE="2026-01-01T00:00:08.000Z",DURATION=15.0,X-ASSET-URI="https://ads.adserve-example.net/i/snack.m3u8"\n' + \
    content(2, 5) + "#EXT-X-ENDLIST\n"
HLS_CLEAN = HEAD + content(0, 5) + "#EXT-X-ENDLIST\n"
HLS_PROTECT = HEAD + content(0, 2) + "#EXT-X-DISCONTINUITY\n" + \
    "".join("#EXTINF:4.000,\nhttps://cdn2.school-mirror.example/promo-lessons/lesson-9/seg_%03d.ts\n" % i for i in range(3, 6)) + "#EXT-X-ENDLIST\n"

results = []
def check(name, ok, detail=""):
    results.append(ok)
    print(("PASS " if ok else "FAIL ") + name + ("" if ok else f"  -- {detail}"))

def ids_in(node, out):
    if isinstance(node, dict):
        if isinstance(node.get("id"), str): out.add(node["id"])
        for v in node.values(): ids_in(v, out)
    elif isinstance(node, list):
        for v in node: ids_in(v, out)
    return out

eng = lab.Engine(api_base=const("API_BASE"))
src = raw("JSON_WITH_ADS")
out, res = eng.clean_json_text(src)
after = json.loads(out)
ids = ids_in(after, set())
check("ads removed from response", all(x in ids for x in ["lesson-1", "lesson-2", "lesson-3"]) and not any(x in ids for x in ["sp-1", "promo-9"]) and
      not any(w in out for w in ["adserve-example", "trk-example", "promo-partner", "metrics-example"]), [r["path"] for r in res["removals"]] + [out[:400]])
for r in res["removals"]: print("     -", r["path"], r["score"], r["reasons"][:2])
check("advertising lesson kept with chapters + licence", "How Advertising Works" in out and '"chapters"' in out and "creativeCommons" in out)
clean = raw("JSON_CLEAN")
o2, r2 = eng.clean_json_text(clean)
check("clean response byte-identical", o2 == clean, [r["path"] for r in r2["removals"]])
check("declared break 12s+5s for lesson-3", any(d["start"] == 12 and d["duration"] == 5 for d in eng.declared.get("lesson-3", [])), eng.declared)
for url, purpose, want in [
        ("https://ads.adserve-example.net/vast?iu=/1/edu&correlator=[TIMESTAMP]", "other", "block"),
        ("https://px.trk-example.net/p.gif?e=imp&cb=[CACHEBUSTER]", "image", "block"),
        ("https://beacon.metrics-example.io/collect?ev=view&utm_source=app", "other", "block"),
        ("https://clk.adserve-example.net/click?adid=77&cb=123", "other", "block"),
        ("https://media.school.example/thumbs/lesson-1.jpg", "image", "allow"),
        ("https://media.school.example/thumbs/how-ads-work.jpg", "image", "allow"),
        (const("API_BASE") + "ads-and-media/videos", "api", "allow"),
        ("https://px.trk-example.net/static/logo.png", "image", "block")]:
    d = eng.requests.decide(url, purpose)
    check(f"{want} {url}", d[0] == want, f"{d[0]} {d[1]:.2f} {d[2]}")
segs = ["seg_%03d.ts" % i for i in range(6)]
def uris(t): return [l.strip() for l in t.split("\n") if l.strip() and not l.startswith("#")]
def secs(t): return sum(float(l[8:].split(",")[0]) for l in t.split("\n") if l.startswith("#EXTINF:"))
for name, pl, lesson, check_fn in [
        ("cue preroll", HLS_CUE, "l-cue", lambda t: uris(t) == segs and secs(t) == 24 and "CUE-OUT" not in t),
        ("daterange midroll", HLS_DATERANGE, "l-daterange", lambda t: uris(t) == segs and "DATERANGE" not in t),
        ("unmarked foreign midroll", HLS_UNMARKED, "l-unmarked", lambda t: uris(t) == segs and secs(t) == 24),
        ("interstitial", HLS_INTERSTITIAL, "l-interstitial", lambda t: uris(t) == segs and "interstitial" not in t),
        ("legit discontinuity untouched", HLS_LEGIT, "l-legit", lambda t: t == HLS_LEGIT),
        ("clean untouched", HLS_CLEAN, "l-clean", lambda t: t == HLS_CLEAN),
        ("never cut into lesson", HLS_PROTECT, "l-protect", lambda t: t == HLS_PROTECT)]:
    scope = eng.trust.begin_playback(lesson, f"https://media.school.example/hls/{lesson}/master.m3u8", 24000)
    r = eng.hls.sanitize(pl, f"https://media.school.example/hls/{lesson}/360p/index.m3u8", scope)
    t = r["text"] if r["text"] is not None else pl
    check("HLS " + name, check_fn(t), r["notes"] + [t[:300]])
dash = lab.DashSanitizer(eng.rules, eng.scorer)
scope = eng.trust.begin_playback("dash-lesson", "https://media.school.example/dash/lesson-1/manifest.mpd", 40000)
rd = dash.sanitize(raw("DASH_WITH_AD_PERIOD"), "https://media.school.example/dash/lesson-1/manifest.mpd", scope)
t = rd["text"] or ""
check("DASH ad period removed + re-timed", "ad-break-1" not in t and "content-1" in t and "content-2" in t and 'PT40.000S' in t and 'start="PT20.000S"' in t, rd)
for v in (HEX, B64):
    i = lab.scte35_from_text(v)
    check("SCTE-35 " + v[:12], lab.scte35_is_ad_start(i) and abs(i["duration"] - 8.0) < 1e-6, i)
print(f"\n{sum(results)}/{len(results)} self-test scenarios pass in the model")
sys.exit(0 if all(results) else 1)
