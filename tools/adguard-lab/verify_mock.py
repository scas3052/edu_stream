#!/usr/bin/env python3
"""
Runs the adguard reference model against every demo-mode asset and checks the expected outcome:
  * JSON (layer 1): every ad shape removed, every lesson kept, the ad-free control set byte-identical
  * requests (layer 2): ad / tracking requests stopped, lesson / API / thumbnail requests allowed
  * streams (layer 3): ad segments removed, lesson segments kept in order, lengths match the API,
    ad-free playlists byte-identical; cleaned playlists decoded end-to-end with ffmpeg
  * safety net (layer 4) input: the ad baked into a video file is found through the API's ad schedule
Writes contact sheets (one frame per segment, before vs after) to <out>/.
"""
import json, os, re, shutil, subprocess, sys, tempfile
from urllib.parse import urlsplit, urljoin
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import adguard_lab as lab

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
MOCK = os.path.join(ROOT, "app", "src", "main", "assets", "mock")
HOSTS = os.path.join(MOCK, "hosts")
FFMPEG = os.environ.get("FFMPEG", "ffmpeg")
FFPROBE = os.environ.get("FFPROBE", "ffprobe")

results = []
def check(name, ok, detail=""):
    results.append((name, bool(ok), detail))
    print(("PASS " if ok else "FAIL ") + name + (f"  -- {detail}" if detail and not ok else ""))

def load(p):
    with open(os.path.join(MOCK, p), encoding="utf-8") as f:
        return f.read()

def ids_in(node, out):
    if isinstance(node, dict):
        for k in ("id", "vid"):
            if isinstance(node.get(k), str):
                out.add(node[k])
        for v in node.values():
            ids_in(v, out)
    elif isinstance(node, list):
        for v in node:
            ids_in(v, out)
    return out

def all_strings(node, out):
    if isinstance(node, str):
        out.append(node)
    elif isinstance(node, dict):
        for k, v in node.items():
            out.append(k); all_strings(v, out)
    elif isinstance(node, list):
        for v in node:
            all_strings(v, out)
    return out

def is_subset(a, b):
    """every path/value in a exists identically in b (deletion-only transformation)"""
    if isinstance(a, dict):
        return isinstance(b, dict) and all(k in b and is_subset(v, b[k]) for k, v in a.items())
    if isinstance(a, list):
        if not isinstance(b, list):
            return False
        j = 0
        for x in a:
            while j < len(b) and not is_subset(x, b[j]):
                j += 1
            if j == len(b):
                return False
            j += 1
        return True
    return a == b

AD_HOSTS = ("sponsorhub", "x93cdn", "adnet-demo", "mtrk", "metricsbeam", "promo-cdn")

def json_suite(eng):
    print("\n== Layer 1: API responses ==")
    durations = {}
    # science list
    for subset, lessons, ad_ids in [("science", ["sci-photosynthesis", "sci-newtons-laws", "sci-states-of-matter", "sci-persuasion"], ["sponsored-1", "promo-1"]),
                                    ("math", ["math-fractions", "math-pythagoras", "math-linear-equations"], ["p-7781"])]:
        text = load(f"api/{subset}/videos.json")
        out, res = eng.clean_json_text(text)
        before, after = json.loads(text), json.loads(out)
        ids = ids_in(after, set())
        check(f"{subset} list: all {len(lessons)} lessons kept", all(l in ids for l in lessons), str(ids))
        check(f"{subset} list: sponsored items removed ({', '.join(ad_ids)})", not any(a in ids for a in ad_ids), str(ids))
        leftovers = [s for s in all_strings(after, []) if any(h in s for h in AD_HOSTS) and "px.mtrk.mock/imp/thumb.jpg" not in s]
        check(f"{subset} list: no ad/tracking URLs or markup left", not leftovers and "<VAST" not in out, str(leftovers[:3]))
        check(f"{subset} list: deletion-only (nothing added or altered)", is_subset(after, before))
        check(f"{subset} list: access/pagination fields untouched",
              all(k in after for k in (("status", "subject", "pagination") if subset == "science" else ("ok",))))
        print(f"   {len(res['removals'])} removals:")
        for r in res["removals"]:
            print(f"     - {r['path']}  (score {r['score']}) {r['reasons'][:2]}")
        for lid in lessons:
            dt = load(f"api/{subset}/video_{lid}.json")
            o2, r2 = eng.clean_json_text(dt)
            a2 = json.loads(o2)
            ids2 = ids_in(a2, set())
            left2 = [s for s in all_strings(a2, []) if any(h in s for h in AD_HOSTS) and "px.mtrk.mock/imp/thumb.jpg" not in s]
            check(f"{subset} details {lid}: ads removed, lesson + related lessons kept",
                  lid in ids2 and not left2 and not any(x.startswith(("sponsored", "p-")) for x in ids2) and is_subset(a2, json.loads(dt)),
                  f"left={left2[:3]} ids={ids2} removals={[x['path'] for x in r2['removals']]}")
    # declared (baked-in) ad schedule
    check("baked-in ad: API ad schedule captured for the safety net (sci-persuasion 18s+6s)",
          any(d["start"] == 18 and d["duration"] == 6 for d in eng.declared.get("sci-persuasion", [])), str(eng.declared))
    # learning
    check("learning: tracking host learned from removed data", eng.k.is_learned_host("px.mtrk.mock"), str(eng.k.hosts))
    check("learning: lesson/API hosts never learned", not eng.k.is_learned_host("media.edustream.mock") and not eng.k.is_learned_host("api.edustream.mock"))
    # clean control set: byte identical
    for p in ["api/clean/videos.json"] + [f"api/clean/video_{l}.json" for l in ("sci-photosynthesis", "sci-newtons-laws", "sci-states-of-matter")]:
        text = load(p)
        out, res = eng.clean_json_text(text)
        check(f"ad-free response passes unchanged: {p}", out == text and not res["removals"], str([r["path"] for r in res["removals"]]))
    # obfuscated-key learning: k9 in details after the list taught it
    check("learning: obfuscated ad field 'k9' remembered", eng.k.is_learned_key("k9"), str(eng.k.keys))

def request_suite(eng):
    print("\n== Layer 2: outgoing requests ==")
    cases = [
        ("https://ads.adnet-demo.mock/vast?iu=/edu/sci&correlator=[TIMESTAMP]", "other", "block"),
        ("https://ads.adnet-demo.mock/vmap?content=x&correlator=123", "other", "block"),
        ("https://px.mtrk.mock/i.gif?e=imp&cid=991&cb=[CACHEBUSTER]", "image", "block"),
        ("https://px.mtrk.mock/imp/thumb.jpg?campaign=88&cb=[CACHEBUSTER]", "image", "block"),
        ("https://t.metricsbeam.mock/collect?ev=quartile&q=50", "other", "block"),
        ("https://t.metricsbeam.mock/ping", "other", "block"),
        ("https://clk.adnet-demo.mock/c?cid=552", "other", "block"),
        ("https://img.promo-cdn.mock/banners/snack.jpg", "image", "block"),
        ("https://media.edustream.mock/thumbs/sci-photosynthesis.jpg", "image", "allow"),
        ("https://media.edustream.mock/thumbs/sci-persuasion.jpg", "image", "allow"),
        ("https://api.edustream.mock/v1/videos", "api", "allow"),
        ("https://media.edustream.mock/hls/sci-photosynthesis/360p/seg_003.ts", "player", "allow"),
        ("https://media.edustream.mock/captions/sci-photosynthesis.en.vtt", "player", "allow"),
        ("https://cdn.example-university.edu/lectures/ads-and-society/seg_001.ts", "player", "allow"),
        ("https://images.example.org/courses/advertising-101/cover.jpg", "image", "allow"),
    ]
    for url, purpose, want in cases:
        d = eng.requests.decide(url, purpose)
        check(f"{want:5s} {purpose:6s} {url}", d[0] == want, f"got {d[0]} score={d[1]:.2f} {d[2][:3]}")

def to_local(url):
    p = urlsplit(url)
    return os.path.join(HOSTS, p.hostname, p.path.lstrip("/"))

def localize(text, url, dest):
    out = []
    for line in text.split("\n"):
        t = line.strip()
        if t and not t.startswith("#"):
            out.append(to_local(urljoin(url, t)))
        else:
            out.append(line)
    with open(dest, "w") as f:
        f.write("\n".join(out))

def seg_uris(text, url):
    return [urljoin(url, l.strip()) for l in text.split("\n") if l.strip() and not l.strip().startswith("#")]

def seg_durs(text):
    return [float(l.split(":")[1].split(",")[0]) for l in text.split("\n") if l.startswith("#EXTINF:")]

def decode_ok(local_m3u8):
    p = subprocess.run([FFMPEG, "-v", "error", "-i", local_m3u8, "-map", "0:v", "-map", "0:a", "-f", "null", "-"], capture_output=True, text=True)
    errs = [l for l in p.stderr.splitlines() if l.strip() and "Non-monotonic" not in l and "non monotonically" not in l.lower()]
    return p.returncode == 0, errs

def contact_sheet(uris, out_png, title):
    try:
        from PIL import Image, ImageDraw, ImageFont
    except ImportError:
        return False
    tmp = tempfile.mkdtemp()
    frames = []
    for i, u in enumerate(uris):
        f = os.path.join(tmp, f"{i:03d}.png")
        subprocess.run([FFMPEG, "-v", "error", "-y", "-i", to_local(u), "-vf", "select=gte(n\\,20),scale=192:108", "-frames:v", "1", f])
        if os.path.exists(f):
            frames.append((f, urlsplit(u).hostname))
    cols = 8
    rows = (len(frames) + cols - 1) // cols
    W, H = 192, 108
    sheet = Image.new("RGB", (cols * (W + 6) + 6, rows * (H + 22) + 34), (15, 15, 15))
    d = ImageDraw.Draw(sheet)
    try:
        font = ImageFont.truetype("/mnt/workspace/working/fonts/DejaVuSans-Bold.ttf", 15)
        small = ImageFont.truetype("/mnt/workspace/working/fonts/DejaVuSans.ttf", 11)
    except OSError:
        font = small = ImageFont.load_default()
    d.text((8, 8), title, fill=(241, 241, 241), font=font)
    for i, (f, host) in enumerate(frames):
        x, y = 6 + (i % cols) * (W + 6), 34 + (i // cols) * (H + 22)
        sheet.paste(Image.open(f), (x, y))
        d.text((x + 2, y + H + 3), f"#{i + 1}  {host}", fill=(170, 170, 170), font=small)
    sheet.save(out_png)
    shutil.rmtree(tmp, ignore_errors=True)
    return True

def hls_suite(eng, out_dir):
    print("\n== Layer 3: video streams ==")
    durations = {"sci-photosynthesis": 48, "sci-newtons-laws": 40, "sci-states-of-matter": 40, "sci-persuasion": 40,
                 "math-fractions": 44, "math-pythagoras": 40, "math-linear-equations": 40}
    expect = {  # lesson -> (ads expected in stream?, playlist must stay byte-identical?)
        "sci-photosynthesis": "ads", "sci-newtons-laws": "ads", "sci-states-of-matter": "interstitial",
        "sci-persuasion": "baked", "math-fractions": "ads", "math-pythagoras": "ads", "math-linear-equations": "clean"}
    tmp = tempfile.mkdtemp()
    sheets = []
    for lid, kind in expect.items():
        for rend in ("360p", "240p"):
            url = f"https://media.edustream.mock/hls/{lid}/{rend}/index.m3u8"
            master = f"https://media.edustream.mock/hls/{lid}/master.m3u8"
            scope = eng.trust.begin_playback(lid, master, durations[lid] * 1000)
            text = open(to_local(url)).read()
            res = eng.hls.sanitize(text, url, scope)
            cleaned = res["text"] if res["text"] is not None else text
            before_uris, after_uris = seg_uris(text, url), seg_uris(cleaned, url)
            content_before = [u for u in before_uris if "media.edustream.mock" in u and "/ads/" not in u]
            content_after = [u for u in after_uris if "media.edustream.mock" in u and "/ads/" not in u]
            ads_after = [u for u in after_uris if u not in content_before]
            total_after = sum(seg_durs(cleaned))
            tag = f"{lid} [{rend}]"
            if kind == "ads":
                check(f"{tag}: ad segments removed ({res['removed_segments']} segs, {res['removed_seconds']:.0f}s)", not ads_after and res["removed_segments"] > 0, f"{ads_after[:2]} notes={res['notes']}")
                check(f"{tag}: every lesson segment kept, in order", content_after == content_before)
                check(f"{tag}: length {total_after:.1f}s matches the lesson ({durations[lid]}s)", abs(total_after - durations[lid]) <= 2.5, f"{total_after}")
                check(f"{tag}: ad markers gone", not re.search(r"CUE-OUT|CUE-IN|OATCLS|SPLICEPOINT|SCTE35", cleaned))
            elif kind == "interstitial":
                check(f"{tag}: interstitial ad tag removed, lesson untouched", "interstitial" not in cleaned and content_after == content_before and res["removed_segments"] == 0)
                check(f"{tag}: legitimate discontinuity preserved", cleaned.count("#EXT-X-DISCONTINUITY") == text.count("#EXT-X-DISCONTINUITY") == 1)
            elif kind == "baked":
                check(f"{tag}: no stream markers -> playlist left unchanged (safety net handles it)", res["text"] is None, str(res["notes"]))
            elif kind == "clean":
                check(f"{tag}: ad-free playlist passes byte-for-byte", res["text"] is None)
            if kind in ("ads", "interstitial"):
                lp = os.path.join(tmp, f"{lid}_{rend}.m3u8")
                localize(cleaned, url, lp)
                ok, errs = decode_ok(lp)
                check(f"{tag}: cleaned stream decodes end-to-end (ffmpeg)", ok and not errs, "; ".join(errs[:3]))
            clean_path = to_local(url.replace("index.m3u8", "index_clean.m3u8"))
            if os.path.exists(clean_path):
                ct = open(clean_path).read()
                r2 = eng.hls.sanitize(ct, url.replace("index.m3u8", "index_clean.m3u8"), scope)
                check(f"{tag}: ad-free variant passes byte-for-byte", r2["text"] is None, str(r2["notes"]))
            if rend == "360p" and kind == "ads":
                b = os.path.join(out_dir, f"{lid}_before.png"); a = os.path.join(out_dir, f"{lid}_after.png")
                if contact_sheet(before_uris, b, f"{lid}: playlist as sent by the backend ({len(before_uris)} segments)") and \
                   contact_sheet(after_uris, a, f"{lid}: after the ad blocker ({len(after_uris)} segments)"):
                    sheets.append((b, a))
            for r in res["ranges"][:3]:
                if rend == "360p":
                    print(f"     removed {r['t0']:.0f}s-{r['t1']:.0f}s (score {r['score']}): {r['reasons'][:3]}")
            for n in res["notes"]:
                if rend == "360p":
                    print(f"     note: {n}")
    # master playlists untouched
    for lid in expect:
        url = f"https://media.edustream.mock/hls/{lid}/master.m3u8"
        res = eng.hls.sanitize(open(to_local(url)).read(), url, None)
        check(f"{lid}: master playlist untouched", res["text"] is None)
    # live playlist sequence remap
    live = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:100\n" + \
           "#EXTINF:4.0,\nhttps://media.edustream.mock/live/c100.ts\n#EXT-X-DISCONTINUITY\n#EXT-X-CUE-OUT:4\n#EXTINF:4.0,\nhttps://cdn.sponsorhub.mock/live/a101.ts\n" + \
           "#EXT-X-CUE-IN\n#EXT-X-DISCONTINUITY\n#EXTINF:4.0,\nhttps://media.edustream.mock/live/c102.ts\n#EXTINF:4.0,\nhttps://media.edustream.mock/live/c103.ts\n"
    r1 = eng.hls.sanitize(live, "https://media.edustream.mock/live/index.m3u8", None)
    live2 = live.replace("#EXT-X-MEDIA-SEQUENCE:100", "#EXT-X-MEDIA-SEQUENCE:101").replace("#EXTINF:4.0,\nhttps://media.edustream.mock/live/c100.ts\n", "") + "#EXTINF:4.0,\nhttps://media.edustream.mock/live/c104.ts\n"
    r2 = eng.hls.sanitize(live2, "https://media.edustream.mock/live/index.m3u8", None)
    def seqmap(t):
        seq = int(re.search(r"MEDIA-SEQUENCE:(\d+)", t).group(1))
        return {u: seq + i for i, u in enumerate(seg_uris(t, "https://x/"))}
    m1, m2 = seqmap(r1["text"]), seqmap(r2["text"])
    common = set(m1) & set(m2)
    check("live playlist: ad removed and media sequence numbers stay consistent across refreshes", common and all(m1[u] == m2[u] for u in common), f"{m1} {m2}")
    shutil.rmtree(tmp, ignore_errors=True)
    return sheets

def scte_suite():
    print("\n== SCTE-35 decoding ==")
    fx = os.path.join(ROOT, "adguard", "src", "test", "resources", "fixtures", "scte35_vectors.json")
    vec = json.load(open(fx))
    for name, val in vec.items():
        info = lab.scte35_from_text(val)
        check(f"SCTE-35 {name}: splice_insert out with break duration", info and info["command"] == 5 and info["out"] is True and info["duration"] and info["duration"] > 5, str(info))

def safety_net_suite(eng):
    print("\n== Layer 4 inputs (playback safety net) ==")
    # stream for sci-persuasion is 46 s; API says 40 s; declared break 18s+6s -> 40+6 = 46 -> skip [18,24)
    p = subprocess.run([FFPROBE, "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", to_local("https://media.edustream.mock/hls/sci-persuasion/360p/index.m3u8")], capture_output=True, text=True)
    dur = float(p.stdout.strip() or 0)
    breaks = eng.declared.get("sci-persuasion", [])
    total = 40 + sum(b["duration"] for b in breaks)
    check(f"baked-in ad: stream {dur:.1f}s = lesson 40s + declared ads {total - 40:.0f}s -> safety net will skip 18s-24s", abs(dur - total) <= 2.5, f"{dur} vs {total}")
    # visual proof that 18-24 s really is the ad
    f = "/tmp/baked_check.png"
    subprocess.run([FFMPEG, "-v", "error", "-y", "-i", to_local("https://media.edustream.mock/hls/sci-persuasion/360p/seg_004.ts"), "-ss", "3", "-frames:v", "1", f])
    return f

def main():
    out_dir = sys.argv[1] if len(sys.argv) > 1 else os.path.join(ROOT, "build-proof")
    os.makedirs(out_dir, exist_ok=True)
    eng = lab.Engine()
    json_suite(eng)
    request_suite(eng)
    scte_suite()
    sheets = hls_suite(eng, out_dir)
    safety_net_suite(eng)
    passed = sum(1 for _, ok, _ in results if ok)
    print(f"\n{passed}/{len(results)} checks passed")
    with open(os.path.join(out_dir, "verification.json"), "w") as f:
        json.dump([dict(check=n, passed=ok, detail=d) for n, ok, d in results], f, indent=1)
    print("contact sheets:", [os.path.basename(a) for pair in sheets for a in pair])
    return 0 if passed == len(results) else 1

if __name__ == "__main__":
    sys.exit(main())
