#!/usr/bin/env python3
"""
Generates EduStream "demo mode" assets (no backend needed):

  * short lesson videos and ad creatives (rendered with ffmpeg + libopenh264/x264, packaged as HLS, 2 qualities)
  * HLS playlists that carry ads in the forms real ad systems use:
      - SCTE-35 cue tags (#EXT-X-CUE-OUT / -CONT / -IN, #EXT-OATCLS-SCTE35, #EXT-X-SPLICEPOINT-SCTE35)
      - #EXT-X-DATERANGE with SCTE35-OUT
      - an UNMARKED mid-roll from a different server (only structure gives it away)
      - an HLS interstitial (#EXT-X-DATERANGE CLASS="com.apple.hls.interstitial")
      - an ad BAKED INTO the video file (no markers; only the API's ad schedule reveals it)
      - a lesson with a legitimate discontinuity (must NOT be touched)
  * WebVTT captions, thumbnails, sponsored images, VAST/VMAP documents, a 1x1 tracking pixel
  * mock API responses (JSON) with ad data embedded in many shapes, plus an ad-free control set

Usage:  python3 generate_mock_assets.py <assets/mock dir> [--fixtures <adguard test resources dir>]
Requires ffmpeg with drawtext and an H.264 encoder (libx264 or libopenh264). Set FONT_DIR to a folder
containing DejaVuSans.ttf, DejaVuSans-Bold.ttf and DejaVuSansMono-Bold.ttf if they are not found automatically.
"""
import argparse, base64, json, os, shutil, subprocess, sys, tempfile

FFMPEG = os.environ.get("FFMPEG", "ffmpeg")
FPS = 24
RENDS = [("360p", 640, 360, 170), ("240p", 426, 240, 90)]   # name, width, height, video kbps
AUDIO_KBPS = 32
CONTENT_SEG = 4
AD_SEG = 2

API_HOST = "api.edustream.mock"
MEDIA_HOST = "media.edustream.mock"
WEB_HOST = "learn.edustream.mock"
SPONSOR_HOST = "cdn.sponsorhub.mock"
X93_HOST = "delivery.x93cdn.mock"
ADNET_HOST = "ads.adnet-demo.mock"
CLK_HOST = "clk.adnet-demo.mock"
PX_HOST = "px.mtrk.mock"
METRICS_HOST = "t.metricsbeam.mock"
PROMO_IMG_HOST = "img.promo-cdn.mock"

LESSONS = [
    dict(id="sci-photosynthesis", subject="science", category="Biology", teacher="Ms. Rivera",
         title="Photosynthesis Basics", bg="0x0e3b2c", accent="0x3ddc84", duration=48,
         points=["Plants turn light into food", "Chlorophyll absorbs sunlight", "Water + CO2 make glucose + oxygen",
                 "Light reactions happen in thylakoids", "The Calvin cycle builds sugar", "Recap: light becomes chemical energy"],
         points_es=["Las plantas convierten la luz en alimento", "La clorofila absorbe la luz solar", "Agua + CO2 forman glucosa + oxigeno",
                    "Las reacciones de luz ocurren en los tilacoides", "El ciclo de Calvin produce azucar", "Resumen: la luz se vuelve energia quimica"],
         description="How plants capture sunlight and turn it into chemical energy. Covers chlorophyll, the light reactions and the Calvin cycle, with a quick recap at the end.",
         chapters=[("Light reactions", 0), ("Calvin cycle", 24)], recipe="preroll_cue__midroll_daterange"),
    dict(id="sci-newtons-laws", subject="science", category="Physics", teacher="Mr. Okafor",
         title="Newton\u2019s Three Laws of Motion", bg="0x14284b", accent="0x5ab0ff", duration=40,
         points=["First law: things keep doing what they do", "Inertia resists changes in motion", "Second law: F = m x a",
                 "Third law: every action has a reaction", "Recap: forces change motion"],
         description="Inertia, force and action-reaction pairs explained with everyday examples.",
         chapters=[("First law", 0), ("Second law", 16), ("Third law", 24)], recipe="midroll_unmarked_foreign"),
    dict(id="sci-states-of-matter", subject="science", category="Chemistry", teacher="Dr. Chen",
         title="States of Matter", bg="0x3b1f4a", accent="0xc58cff", duration=40, split_at=20,
         points=["Solids keep their shape", "Liquids take the shape of the container", "Gases fill the space they are in",
                 "Part 2: changing state", "Melting, freezing, boiling, condensing"],
         description="Solids, liquids and gases, and how matter changes from one state to another. Recorded in two parts.",
         chapters=[("Three states", 0), ("Changing state", 20)], recipe="legit_discontinuity__interstitial"),
    dict(id="sci-persuasion", subject="science", category="Psychology", teacher="Ms. Rivera",
         title="The Science of Persuasion: How Ads Work", bg="0x4a2a12", accent="0xffb347", duration=40,
         baked_ad=dict(at=18, ad="snack"),
         points=["Ads compete for your attention", "Repetition builds familiarity", "Social proof: everyone uses it!",
                 "Spot the persuasion technique", "Recap: think before you buy"],
         description="A media-literacy lesson: the psychology behind advertising and how to spot persuasion techniques. (This lesson is about ads - it is not an ad!)",
         chapters=[("Attention", 0), ("Techniques", 18)], recipe="baked_in_ad"),
    dict(id="math-fractions", subject="math", category="Fractions", teacher="Mr. Patel",
         title="Fractions Made Easy", bg="0x1b2a49", accent="0xffd166", duration=44,
         points=["A fraction is part of a whole", "Numerator over denominator", "Equivalent fractions: 1/2 = 2/4",
                 "Adding fractions: find a common denominator", "Recap: practice with pizza slices"],
         description="What fractions mean, equivalent fractions and adding fractions with a common denominator.",
         chapters=[("Basics", 0), ("Adding", 26)], recipe="preroll_cue_oatcls__postroll_cue"),
    dict(id="math-pythagoras", subject="math", category="Geometry", teacher="Ms. Novak",
         title="The Pythagorean Theorem", bg="0x123c3c", accent="0x4fd1c5", duration=40,
         points=["Right triangles have a 90 degree angle", "a squared + b squared = c squared", "c is the hypotenuse",
                 "Example: 3, 4, 5", "Recap: find any missing side"],
         description="The relationship between the sides of a right triangle, with a worked 3-4-5 example.",
         chapters=[("The rule", 0), ("Example", 24)], recipe="midroll_same_host_splicepoint"),
    dict(id="math-linear-equations", subject="math", category="Algebra", teacher="Mr. Patel",
         title="Solving Linear Equations", bg="0x2d1b49", accent="0xff7eb6", duration=40,
         points=["An equation is a balance", "Do the same thing to both sides", "Example: 2x + 3 = 11",
                 "Subtract 3, then divide by 2", "Recap: x = 4"],
         description="Step-by-step solving of one-variable linear equations.",
         chapters=[("Balance", 0), ("Example", 16)], recipe="clean"),
]

ADS = {
    "snack":      dict(host=SPONSOR_HOST, path="spots/snack", prefix="ad_", start=0, brand="SuperSnack Bars", tagline="Crunchy fuel for study time!", duration=6, bg="0xffd400", fg="black"),
    "brainboost": dict(host=SPONSOR_HOST, path="spots/brainboost", prefix="ad_", start=0, brand="BrainBoost Pro", tagline="Ace every exam - download now!", duration=8, bg="0xff4fa3", fg="black"),
    "creative6":  dict(host=X93_HOST, path="v/7f3a", prefix="creative_6s_", start=1, digits=5, brand="GameZone Arcade", tagline="Play free all night!", duration=6, bg="0x00e5ff", fg="black"),
    "codecamp":   dict(host=SPONSOR_HOST, path="spots/codecamp", prefix="ad_", start=0, brand="CodeCamp Kids", tagline="50% off summer coding camp", duration=8, bg="0x9dff00", fg="black"),
    "pyth_ssai":  dict(host=MEDIA_HOST, path="hls/math-pythagoras/ads", prefix="ad_", start=0, brand="MegaMart", tagline="Back-to-school deals today", duration=8, bg="0xff8a00", fg="black"),
}

PIXEL_GIF = base64.b64decode("R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7")

# ---------------------------------------------------------------- helpers

def find_fonts():
    cands = [os.environ.get("FONT_DIR", ""), "/mnt/workspace/working/fonts", "/usr/share/fonts/truetype/dejavu",
             "/usr/share/fonts/dejavu", "/Library/Fonts", "C:/Windows/Fonts"]
    for d in cands:
        if d and all(os.path.exists(os.path.join(d, f)) for f in ("DejaVuSans.ttf", "DejaVuSans-Bold.ttf", "DejaVuSansMono-Bold.ttf")):
            return {k: os.path.join(d, f) for k, f in (("reg", "DejaVuSans.ttf"), ("bold", "DejaVuSans-Bold.ttf"), ("mono", "DejaVuSansMono-Bold.ttf"))}
    sys.exit("DejaVu fonts not found - set FONT_DIR")

def h264_encoder():
    enc = subprocess.run([FFMPEG, "-hide_banner", "-encoders"], capture_output=True, text=True).stdout
    return "libx264" if " libx264 " in enc else "libopenh264"

class Tmp:
    def __init__(self):
        self.dir = tempfile.mkdtemp(prefix="edustream_gen_")
        self.n = 0
    def textfile(self, text):
        self.n += 1
        p = os.path.join(self.dir, f"t{self.n}.txt")
        with open(p, "w", encoding="utf-8") as f:
            f.write(text)
        return p

def dt(font, tf, size, color, x, y, enable=None, box=None):
    s = f"drawtext=fontfile={font}:textfile={tf}:fontsize={size}:fontcolor={color}:x={x}:y={y}"
    if box:
        s += f":box=1:boxcolor={box}:boxborderw={max(4, size // 4)}"
    if enable:
        s += f":enable='{enable}'"
    return s

def fit_size(text, width, base, factor=0.56):
    return int(max(10, min(base, (width * 0.9) / max(1, len(text) * factor))))

def content_video(L, w, h, piece_start, piece_dur, fonts, tmp, label):
    s = h / 360.0
    total = L["duration"]
    parts = [
        f"color=c={L['bg']}:s={w}x{h}:r={FPS}:d={piece_dur}[{label}bg0]",
        f"color=c={L['accent']}:s={w}x{max(3, int(6 * s))}:r={FPS}:d={piece_dur}[{label}bar]",
        f"color=c=white:s={max(4, int(12 * s))}x{max(4, int(12 * s))}:r={FPS}:d={piece_dur}[{label}dot]",
        f"[{label}bg0][{label}bar]overlay=x='-W+W*(t+{piece_start})/{total}':y=H-h:shortest=1[{label}bg1]",
        f"[{label}bg1][{label}dot]overlay=x='W*0.86+W*0.06*sin(2*PI*t/3)':y='H*0.10':shortest=1[{label}bg2]",
    ]
    chain = []
    header = f"{L['subject'].upper()}  \u2022  {L['category']}"
    chain.append(dt(fonts["bold"], tmp.textfile(header), int(17 * s), "white@0.75", int(w * 0.05), int(h * 0.07)))
    chain.append(dt(fonts["bold"], tmp.textfile(L["title"]), fit_size(L["title"], w, int(30 * s), 0.66), "white", int(w * 0.05), int(h * 0.20)))
    pts = L["points"]
    per = total / len(pts)
    for i, p in enumerate(pts):
        a, b = i * per - piece_start, (i + 1) * per - piece_start
        if b <= 0 or a >= piece_dur:
            continue
        en = f"between(t,{max(0, a):.3f},{min(piece_dur, b) - 0.001:.3f})"
        chain.append(dt(fonts["reg"], tmp.textfile(f"Key idea {i + 1} of {len(pts)}"), int(15 * s), L["accent"], int(w * 0.05), int(h * 0.42), en))
        chain.append(dt(fonts["bold"], tmp.textfile(p), fit_size(p, w, int(24 * s), 0.66), "white", int(w * 0.05), int(h * 0.52), en))
    clock = "Lesson time %{eif:trunc((t+" + str(piece_start) + ")/60):d}:%{eif:mod(trunc(t+" + str(piece_start) + "),60):d:2}"
    chain.append(dt(fonts["mono"], tmp.textfile(clock), int(16 * s), "white@0.9", int(w * 0.05), int(h * 0.80)))
    chain.append(dt(fonts["reg"], tmp.textfile("EduStream demo lesson"), int(12 * s), "white@0.5", f"w-tw-{int(w * 0.05)}", int(h * 0.82)))
    parts.append(f"[{label}bg2]" + ",".join(chain) + f"[{label}v]")
    audio = (f"aevalsrc='0.05*sin(2*PI*220*t)+0.035*sin(2*PI*330*t)+0.06*sin(2*PI*880*t)*exp(-25*mod(t,1))':"
             f"s=44100:d={piece_dur}[{label}a]")
    return ";".join(parts + [audio])

def ad_video(ad, w, h, fonts, tmp, label):
    s = h / 360.0
    d = ad["duration"]
    fg = ad["fg"]
    chain = [
        dt(fonts["bold"], tmp.textfile("ADVERTISEMENT"), int(15 * s), "white", int(w * 0.05), int(h * 0.07), box="black@0.85"),
        dt(fonts["bold"], tmp.textfile(ad["brand"]), fit_size(ad["brand"], w, int(46 * s), 0.66), fg, int(w * 0.05), int(h * 0.26)),
        dt(fonts["bold"], tmp.textfile(ad["tagline"]), fit_size(ad["tagline"], w, int(24 * s), 0.6), fg, int(w * 0.05), int(h * 0.48)),
        dt(fonts["reg"], tmp.textfile("You should NOT see or hear this when ad blocking is ON"), fit_size("You should NOT see or hear this when ad blocking is ON", w, int(14 * s), 0.6), fg, int(w * 0.05), int(h * 0.66)),
        dt(fonts["mono"], tmp.textfile("Ad ends in %{eif:ceil(" + str(d) + "-t):d}s"), int(18 * s), "white", int(w * 0.05), int(h * 0.80), box="black@0.85"),
    ]
    v = f"color=c={ad['bg']}:s={w}x{h}:r={FPS}:d={d}," + ",".join(chain) + f"[{label}v]"
    a = (f"aevalsrc='0.22*sin(2*PI*988*t)*lt(mod(t,0.4),0.2)+0.12*sin(2*PI*660*t)':s=44100:d={d}[{label}a]")
    return v + ";" + a

def encode(graph, out_dir, seg_pattern, playlist, rend, hls_time, start_number, duration, encoder):
    os.makedirs(out_dir, exist_ok=True)
    name, w, h, vk = rend
    cmd = [FFMPEG, "-y", "-hide_banner", "-loglevel", "error", "-filter_complex", graph, "-map", "[v]", "-map", "[a]",
           "-t", f"{duration}", "-c:v", encoder, "-b:v", f"{vk}k", "-g", str(FPS * 2),
           "-force_key_frames", "expr:gte(t,n_forced*2)", "-pix_fmt", "yuv420p", "-r", str(FPS),
           "-c:a", "aac", "-b:a", f"{AUDIO_KBPS}k", "-ac", "1", "-ar", "44100",
           "-f", "hls", "-hls_time", str(hls_time), "-hls_playlist_type", "vod", "-hls_flags", "independent_segments",
           "-start_number", str(start_number), "-hls_segment_filename", os.path.join(out_dir, seg_pattern),
           os.path.join(out_dir, playlist)]
    if encoder == "libx264":
        cmd[cmd.index("-b:v"):cmd.index("-b:v")] = ["-profile:v", "baseline", "-preset", "veryslow"]
    subprocess.run(cmd, check=True)
    segs = []
    with open(os.path.join(out_dir, playlist)) as f:
        dur = None
        for line in f:
            line = line.strip()
            if line.startswith("#EXTINF:"):
                dur = float(line[8:].split(",")[0])
            elif line and not line.startswith("#"):
                segs.append((line, dur))
    os.remove(os.path.join(out_dir, playlist))
    return segs

def wrap_concat(graphs_and_labels):
    graphs = [g for g, _ in graphs_and_labels]
    ins = "".join(f"[{l}v][{l}a]" for _, l in graphs_and_labels)
    return ";".join(graphs) + f";{ins}concat=n={len(graphs_and_labels)}:v=1:a=1[v][a]"

def single(graph_and_label):
    g, l = graph_and_label
    return g + f";[{l}v]null[v];[{l}a]anull[a]"

# ---------------------------------------------------------------- SCTE-35 (splice_insert) builder

class BitWriter:
    def __init__(self):
        self.bits = []
    def w(self, value, n):
        for i in range(n - 1, -1, -1):
            self.bits.append((value >> i) & 1)
    def bytes(self):
        assert len(self.bits) % 8 == 0, len(self.bits)
        return bytes(int("".join(map(str, self.bits[i:i + 8])), 2) for i in range(0, len(self.bits), 8))

def crc32_mpeg2(data):
    crc = 0xFFFFFFFF
    for b in data:
        crc ^= b << 24
        for _ in range(8):
            crc = ((crc << 1) ^ 0x04C11DB7) if crc & 0x80000000 else (crc << 1)
            crc &= 0xFFFFFFFF
    return crc

def scte35_splice_insert(event_id, out, duration_s=None):
    cmd = BitWriter()
    cmd.w(event_id, 32); cmd.w(0, 1); cmd.w(0x7F, 7)
    cmd.w(1 if out else 0, 1); cmd.w(1, 1); cmd.w(1 if duration_s else 0, 1); cmd.w(1, 1); cmd.w(0xF, 4)
    if duration_s:
        cmd.w(1, 1); cmd.w(0x3F, 6); cmd.w(int(round(duration_s * 90000)), 33)
    cmd.w(1, 16); cmd.w(0, 8); cmd.w(0, 8)
    cmd_bytes = cmd.bytes()
    body = BitWriter()
    body.w(0, 8); body.w(0, 1); body.w(0, 6); body.w(0, 33); body.w(0, 8); body.w(0xFFF, 12)
    body.w(len(cmd_bytes), 12); body.w(0x05, 8)
    rest = body.bytes() + cmd_bytes + b"\x00\x00"
    hdr = BitWriter()
    hdr.w(0xFC, 8); hdr.w(0, 1); hdr.w(0, 1); hdr.w(3, 2); hdr.w(len(rest) + 4, 12)
    data = hdr.bytes() + rest
    return data + crc32_mpeg2(data).to_bytes(4, "big")

# ---------------------------------------------------------------- playlist helpers

def pdt(base_minute, seconds):
    total = int(round(seconds * 1000))
    s, ms = divmod(total, 1000)
    m, s = divmod(s, 60)
    return f"2026-12-01T10:{base_minute + m:02d}:{s:02d}.{ms:03d}Z"

def media_playlist(blocks, target, vod=True):
    out = ["#EXTM3U", "#EXT-X-VERSION:3", f"#EXT-X-TARGETDURATION:{target}", "#EXT-X-MEDIA-SEQUENCE:0"]
    if vod:
        out.append("#EXT-X-PLAYLIST-TYPE:VOD")
    out.append("#EXT-X-INDEPENDENT-SEGMENTS")
    for tags, uri, dur in blocks:
        out.extend(tags)
        out.append(f"#EXTINF:{dur:.3f},")
        out.append(uri)
    if vod:
        out.append("#EXT-X-ENDLIST")
    return "\n".join(out) + "\n"

def write(path, data, mode="w"):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    if isinstance(data, (bytes, bytearray)):
        with open(path, "wb") as f:
            f.write(data)
    else:
        with open(path, "w", encoding="utf-8") as f:
            f.write(data)

def vtt(cues):
    def ts(x):
        ms = int(round(x * 1000)); s, ms = divmod(ms, 1000); m, s = divmod(s, 60); h, m = divmod(m, 60)
        return f"{h:02d}:{m:02d}:{s:02d}.{ms:03d}"
    lines = ["WEBVTT", ""]
    for a, b, text in cues:
        lines += [f"{ts(a)} --> {ts(b)}", text, ""]
    return "\n".join(lines)

# ---------------------------------------------------------------- main build

def build(root, fixtures):
    fonts = find_fonts()
    encoder = h264_encoder()
    tmp = Tmp()
    hosts = os.path.join(root, "hosts")
    if os.path.exists(root):
        shutil.rmtree(root)
    print(f"encoder: {encoder}")

    # ---- ad creatives (each in both renditions)
    ad_segs = {}
    for key, ad in ADS.items():
        for rend in RENDS:
            name, w, h, _ = rend
            out_dir = os.path.join(hosts, ad["host"], ad["path"], name)
            digits = ad.get("digits", 3)
            g = ad_video(ad, w, h, fonts, tmp, "ad")
            segs = encode(single((g, "ad")), out_dir, f"{ad['prefix']}%0{digits}d.ts", "tmp.m3u8", rend, AD_SEG, ad["start"], ad["duration"], encoder)
            ad_segs[(key, name)] = [(f"https://{ad['host']}/{ad['path']}/{name}/{f}", d, os.path.join(out_dir, f)) for f, d in segs]
        print(f"ad creative {key}: {[round(d, 3) for _, d, _ in ad_segs[(key, RENDS[0][0])]]}")

    # playable master for the 'sponsored video' that the bad backend puts into the lesson list
    for key in ("brainboost",):
        ad = ADS[key]
        var = []
        for rend in RENDS:
            name = rend[0]
            blocks = [([], f"{f.rsplit('/', 1)[1]}", d) for f, d, _ in ad_segs[(key, name)]]
            write(os.path.join(hosts, ad["host"], ad["path"], name, "index.m3u8"), media_playlist(blocks, AD_SEG))
            var.append(f"#EXT-X-STREAM-INF:BANDWIDTH={rend[3] * 1400},RESOLUTION={rend[1]}x{rend[2]}\n{name}/index.m3u8")
        write(os.path.join(hosts, ad["host"], ad["path"], "master.m3u8"), "#EXTM3U\n#EXT-X-VERSION:3\n" + "\n".join(var) + "\n")

    # ---- lessons
    manifest = {}
    for L in LESSONS:
        lid = L["id"]
        base_dir = os.path.join(hosts, MEDIA_HOST, "hls", lid)
        info = dict(renditions={})
        for rend in RENDS:
            name, w, h, _ = rend
            out_dir = os.path.join(base_dir, name)
            if L.get("split_at"):
                a = L["split_at"]
                s1 = encode(single((content_video(L, w, h, 0, a, fonts, tmp, "c1"), "c1")), out_dir, "seg_%03d.ts", "p1.m3u8", rend, CONTENT_SEG, 0, a, encoder)
                s2 = encode(single((content_video(L, w, h, a, L["duration"] - a, fonts, tmp, "c2"), "c2")), out_dir, "seg_%03d.ts", "p2.m3u8", rend, CONTENT_SEG, len(s1), L["duration"] - a, encoder)
                parts = [s1, s2]
            elif L.get("baked_ad"):
                at = L["baked_ad"]["at"]; ad = ADS[L["baked_ad"]["ad"]]
                g = wrap_concat([(content_video(L, w, h, 0, at, fonts, tmp, "ca"), "ca"),
                                 (ad_video(ad, w, h, fonts, tmp, "ad"), "ad"),
                                 (content_video(L, w, h, at, L["duration"] - at, fonts, tmp, "cb"), "cb")])
                total = L["duration"] + ad["duration"]
                parts = [encode(g, out_dir, "seg_%03d.ts", "p.m3u8", rend, CONTENT_SEG, 0, total, encoder)]
            else:
                parts = [encode(single((content_video(L, w, h, 0, L["duration"], fonts, tmp, "c"), "c")), out_dir, "seg_%03d.ts", "p.m3u8", rend, CONTENT_SEG, 0, L["duration"], encoder)]
            info["renditions"][name] = parts
            sizes = [os.path.getsize(os.path.join(out_dir, f)) for p in parts for f, _ in p]
            durs = [d for p in parts for _, d in p]
            info.setdefault("bandwidth", {})[name] = (int(max(s * 8 / d for s, d in zip(sizes, durs)) * 1.1), int(sum(sizes) * 8 / sum(durs)))
        manifest[lid] = info
        print(f"lesson {lid}: segments {[len(p) for p in info['renditions'][RENDS[0][0]]]}")

    # ---- compose playlists per lesson
    scte = {}
    for L in LESSONS:
        lid = L["id"]
        base_dir = os.path.join(hosts, MEDIA_HOST, "hls", lid)
        recipe = L["recipe"]
        variants, variants_clean = [], []
        for rend in RENDS:
            name = rend[0]
            parts = manifest[lid]["renditions"][name]
            content = [(f, d) for p in parts for f, d in p]
            ad = lambda key: ad_segs[(key, name)]
            blocks, clean_blocks = [], None
            if recipe == "preroll_cue__midroll_daterange":
                out_hex = "0x" + scte35_splice_insert(1001, True, 8.0).hex().upper()
                scte["daterange_out_8s_hex"] = out_hex
                pre = ad("snack")
                t = 0.0
                for i, (u, d, _) in enumerate(pre):
                    tags = []
                    if i == 0:
                        tags += [f"#EXT-X-PROGRAM-DATE-TIME:{pdt(0, t)}", "#EXT-X-CUE-OUT:6.000"]
                    else:
                        tags += [f"#EXT-X-CUE-OUT-CONT:ElapsedTime={t:.3f},Duration=6.000"]
                    blocks.append((tags, u, d)); t += d
                mid_at = 24
                ct = 0.0
                for i, (f, d) in enumerate(content):
                    tags = []
                    if i == 0:
                        tags += ["#EXT-X-CUE-IN", "#EXT-X-DISCONTINUITY", f"#EXT-X-PROGRAM-DATE-TIME:{pdt(0, t)}"]
                    if abs(ct - mid_at) < 0.01:
                        mid = ad("brainboost")
                        start = pdt(0, t)
                        for j, (u, ad_d, _) in enumerate(mid):
                            mt = []
                            if j == 0:
                                mt += ["#EXT-X-DISCONTINUITY", f"#EXT-X-PROGRAM-DATE-TIME:{start}",
                                       f'#EXT-X-DATERANGE:ID="ad-break-24",CLASS="urn:example:ad-break",START-DATE="{start}",DURATION=8.000,SCTE35-OUT={out_hex}']
                            blocks.append((mt, u, ad_d)); t += ad_d
                        tags += ["#EXT-X-DISCONTINUITY", f"#EXT-X-PROGRAM-DATE-TIME:{pdt(0, t)}"]
                    blocks.append((tags, f, d)); t += d; ct += d
                clean_blocks = [([], f, d) for f, d in content]
            elif recipe == "midroll_unmarked_foreign":
                ct = 0.0
                for i, (f, d) in enumerate(content):
                    tags = []
                    if abs(ct - 20) < 0.01:
                        for j, (u, ad_d, _) in enumerate(ad("creative6")):
                            blocks.append(((["#EXT-X-DISCONTINUITY"] if j == 0 else []), u, ad_d))
                        tags.append("#EXT-X-DISCONTINUITY")
                    blocks.append((tags, f, d)); ct += d
                clean_blocks = [([], f, d) for f, d in content]
            elif recipe == "legit_discontinuity__interstitial":
                n1 = len(parts[0])
                t = 0.0
                for i, (f, d) in enumerate(content):
                    tags = []
                    if i == 0:
                        tags.append(f"#EXT-X-PROGRAM-DATE-TIME:{pdt(60, t)}")
                    if i == n1:
                        tags += ["#EXT-X-DISCONTINUITY", f"#EXT-X-PROGRAM-DATE-TIME:{pdt(60, t)}"]
                    blocks.append((tags, f, d)); t += d
                clean_blocks = [list(b) for b in blocks]
                clean_blocks = [(list(tg), f, d) for tg, f, d in clean_blocks]
                # interstitial ad announced 8 s in (before the 3rd segment) - the content itself is untouched
                tg, f, d = blocks[2]
                blocks[2] = (tg + [f'#EXT-X-DATERANGE:ID="interstitial-1",CLASS="com.apple.hls.interstitial",START-DATE="{pdt(60, 8)}",DURATION=15.0,X-ASSET-URI="https://{ADNET_HOST}/interstitial/snack.m3u8",X-RESTRICT="SKIP,JUMP"'], f, d)
            elif recipe == "baked_in_ad":
                blocks = [([], f, d) for f, d in content]
            elif recipe == "preroll_cue_oatcls__postroll_cue":
                pre_b64 = base64.b64encode(scte35_splice_insert(2001, True, 8.0)).decode()
                post_b64 = base64.b64encode(scte35_splice_insert(2002, True, 6.0)).decode()
                scte["oatcls_out_8s_b64"] = pre_b64
                t = 0.0
                for j, (u, d, _) in enumerate(ad("codecamp")):
                    tags = [f"#EXT-OATCLS-SCTE35:{pre_b64}", "#EXT-X-CUE-OUT:8.000"] if j == 0 else [f"#EXT-X-CUE-OUT-CONT:ElapsedTime={t:.3f},Duration=8.000,SCTE35={pre_b64}"]
                    blocks.append((tags, u, d)); t += d
                for i, (f, d) in enumerate(content):
                    blocks.append(((["#EXT-X-CUE-IN", "#EXT-X-DISCONTINUITY"] if i == 0 else []), f, d))
                for j, (u, d, _) in enumerate(ad("snack")):
                    blocks.append(((["#EXT-X-DISCONTINUITY", f"#EXT-OATCLS-SCTE35:{post_b64}", "#EXT-X-CUE-OUT:6.000"] if j == 0 else []), u, d))
                clean_blocks = [([], f, d) for f, d in content]
            elif recipe == "midroll_same_host_splicepoint":
                sp_b64 = base64.b64encode(scte35_splice_insert(3001, True, 8.0)).decode()
                scte["splicepoint_out_8s_b64"] = sp_b64
                ct = 0.0
                for i, (f, d) in enumerate(content):
                    tags = []
                    if abs(ct - 16) < 0.01:
                        for j, (u, ad_d, _) in enumerate(ad("pyth_ssai")):
                            rel = "../ads/" + name + "/" + u.rsplit("/", 1)[1]
                            blocks.append(((["#EXT-X-DISCONTINUITY", f"#EXT-X-SPLICEPOINT-SCTE35:{sp_b64}", "#EXT-X-CUE-OUT:DURATION=8"] if j == 0 else []), rel, ad_d))
                        tags += ["#EXT-X-CUE-IN", "#EXT-X-DISCONTINUITY"]
                    blocks.append((tags, f, d)); ct += d
                clean_blocks = [([], f, d) for f, d in content]
            elif recipe == "clean":
                blocks = [([], f, d) for f, d in content]
            target = max(CONTENT_SEG, int(max(d for _, _, d in blocks) + 0.999))
            write(os.path.join(base_dir, name, "index.m3u8"), media_playlist(blocks, target))
            if clean_blocks is not None:
                write(os.path.join(base_dir, name, "index_clean.m3u8"), media_playlist(clean_blocks, target))
            peak, avg = manifest[lid]["bandwidth"][name]
            inf = f"#EXT-X-STREAM-INF:BANDWIDTH={peak},AVERAGE-BANDWIDTH={avg},RESOLUTION={rend[1]}x{rend[2]},FRAME-RATE={FPS}.000,CODECS=\"avc1.42c01e,mp4a.40.2\""
            variants.append(f"{inf}\n{name}/index.m3u8")
            if clean_blocks is not None:
                variants_clean.append(f"{inf}\n{name}/index_clean.m3u8")
        head = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-INDEPENDENT-SEGMENTS\n"
        write(os.path.join(base_dir, "master.m3u8"), head + "\n".join(variants) + "\n")
        if variants_clean:
            write(os.path.join(base_dir, "master_clean.m3u8"), head + "\n".join(variants_clean) + "\n")

        # captions (content timeline) + thumbnail
        per = L["duration"] / len(L["points"])
        write(os.path.join(hosts, MEDIA_HOST, "captions", f"{lid}.en.vtt"),
              vtt([(i * per, (i + 1) * per - 0.05, f"Key idea {i + 1}: {p}") for i, p in enumerate(L["points"])]))
        if L.get("points_es"):
            write(os.path.join(hosts, MEDIA_HOST, "captions", f"{lid}.es.vtt"),
                  vtt([(i * per, (i + 1) * per - 0.05, f"Idea {i + 1}: {p}") for i, p in enumerate(L["points_es"])]))
        first_seg = os.path.join(base_dir, RENDS[0][0], manifest[lid]["renditions"][RENDS[0][0]][0][0][0])
        thumb = os.path.join(hosts, MEDIA_HOST, "thumbs", f"{lid}.jpg")
        os.makedirs(os.path.dirname(thumb), exist_ok=True)
        subprocess.run([FFMPEG, "-y", "-hide_banner", "-loglevel", "error", "-ss", "2.5", "-i", first_seg, "-frames:v", "1",
                        "-vf", "scale=480:270", "-pix_fmt", "yuvj420p", "-q:v", "5", thumb], check=True)

    # ---- sponsored images (served by the fake ad CDN)
    for rel, text, bg in [("thumbs/brainboost.jpg", "BrainBoost Pro - SPONSORED", "0xff4fa3"), ("thumbs/codecamp.jpg", "CodeCamp Kids - AD", "0x9dff00"),
                          ("banners/snack.jpg", "SuperSnack Bars - AD", "0xffd400"), ("banners/backtoschool.jpg", "Back to School SALE - AD", "0xff8a00"),
                          ("banners/codecamp.jpg", "CodeCamp Kids - 50% off - AD", "0x9dff00")]:
        out = os.path.join(hosts, PROMO_IMG_HOST, rel)
        os.makedirs(os.path.dirname(out), exist_ok=True)
        tf = tmp.textfile(text)
        subprocess.run([FFMPEG, "-y", "-hide_banner", "-loglevel", "error", "-f", "lavfi", "-i", f"color=c={bg}:s=480x270:d=1",
                        "-vf", dt(fonts["bold"], tf, fit_size(text, 480, 34), "black", "(w-tw)/2", "(h-th)/2"), "-frames:v", "1", "-pix_fmt", "yuvj420p", "-q:v", "6", out], check=True)

    # ---- ad-tech documents and pixels
    vast = """<?xml version="1.0" encoding="UTF-8"?>
<VAST version="4.2">
  <Ad id="snack-preroll">
    <InLine>
      <AdSystem>DemoAdServer</AdSystem>
      <AdTitle>SuperSnack Bars</AdTitle>
      <Impression><![CDATA[https://px.mtrk.mock/i.gif?e=imp&cid=991&cb=[CACHEBUSTING]]]></Impression>
      <Creatives>
        <Creative>
          <Linear skipoffset="00:00:05">
            <Duration>00:00:06</Duration>
            <TrackingEvents>
              <Tracking event="start"><![CDATA[https://t.metricsbeam.mock/collect?ev=start&cid=991]]></Tracking>
              <Tracking event="complete"><![CDATA[https://t.metricsbeam.mock/collect?ev=complete&cid=991]]></Tracking>
            </TrackingEvents>
            <VideoClicks><ClickThrough><![CDATA[https://clk.adnet-demo.mock/c?cid=991]]></ClickThrough></VideoClicks>
            <MediaFiles>
              <MediaFile delivery="streaming" type="application/x-mpegURL" width="640" height="360"><![CDATA[https://cdn.sponsorhub.mock/spots/snack/master.m3u8]]></MediaFile>
            </MediaFiles>
          </Linear>
        </Creative>
      </Creatives>
    </InLine>
  </Ad>
</VAST>
"""
    vmap = """<?xml version="1.0" encoding="UTF-8"?>
<vmap:VMAP xmlns:vmap="http://www.iab.net/videosuite/vmap" version="1.0">
  <vmap:AdBreak timeOffset="start" breakType="linear" breakId="preroll">
    <vmap:AdSource id="preroll-ad" allowMultipleAds="false" followRedirects="true">
      <vmap:AdTagURI templateType="vast3"><![CDATA[https://ads.adnet-demo.mock/vast?pos=pre&correlator=[TIMESTAMP]]]></vmap:AdTagURI>
    </vmap:AdSource>
  </vmap:AdBreak>
  <vmap:AdBreak timeOffset="00:00:20.000" breakType="linear" breakId="midroll-1">
    <vmap:AdSource id="midroll-ad" allowMultipleAds="false" followRedirects="true">
      <vmap:AdTagURI templateType="vast3"><![CDATA[https://ads.adnet-demo.mock/vast?pos=mid&correlator=[TIMESTAMP]]]></vmap:AdTagURI>
    </vmap:AdSource>
  </vmap:AdBreak>
</vmap:VMAP>
"""
    write(os.path.join(hosts, ADNET_HOST, "vast"), vast)
    write(os.path.join(hosts, ADNET_HOST, "vmap"), vmap)
    write(os.path.join(hosts, PX_HOST, "i.gif"), PIXEL_GIF)
    write(os.path.join(hosts, PX_HOST, "imp", "thumb.jpg"), PIXEL_GIF)

    # ---- mock API responses
    write_api(root, manifest, vmap)
    write(os.path.join(root, "README.txt"), README)

    if fixtures:
        os.makedirs(fixtures, exist_ok=True)
        for sub in ("api/science/videos.json", "api/math/videos.json", "api/clean/videos.json",
                    "api/science/video_sci-photosynthesis.json", "api/math/video_math-pythagoras.json"):
            shutil.copy(os.path.join(root, sub), os.path.join(fixtures, sub.replace("/", "_")))
        for lid in ("sci-photosynthesis", "sci-newtons-laws", "sci-states-of-matter", "sci-persuasion", "math-fractions", "math-pythagoras", "math-linear-equations"):
            shutil.copy(os.path.join(hosts, MEDIA_HOST, "hls", lid, "360p", "index.m3u8"), os.path.join(fixtures, f"hls_{lid}.m3u8"))
            cp = os.path.join(hosts, MEDIA_HOST, "hls", lid, "360p", "index_clean.m3u8")
            if os.path.exists(cp):
                shutil.copy(cp, os.path.join(fixtures, f"hls_{lid}_clean.m3u8"))
        write(os.path.join(fixtures, "scte35_vectors.json"), json.dumps(scte, indent=2))
        write(os.path.join(fixtures, "durations.json"), json.dumps({L["id"]: L["duration"] for L in LESSONS}, indent=2))
    shutil.rmtree(tmp.dir, ignore_errors=True)

README = """EduStream demo-mode assets (generated by tools/mock-media/generate_mock_assets.py).

api/<set>/videos.json, api/<set>/video_<id>.json : mock API responses. 'science' and 'math' contain ads in many
    shapes; 'clean' is an ad-free control set (it must pass through the ad blocker byte-for-byte).
hosts/<host>/<path> : files served for https://<host>/<path> while demo mode is on. Only the
    media.edustream.mock host carries lesson content; every other host is a fake ad / tracking server, and the
    mock backend logs every request that reaches one of them (Developer options > Ad blocker > Mock server log).
"""

# ---------------------------------------------------------------- API JSON

def write_api(root, manifest, vmap_xml):
    by_id = {L["id"]: L for L in LESSONS}
    def url(host, path):
        return f"https://{host}/{path}"
    def thumb(lid):
        return url(MEDIA_HOST, f"thumbs/{lid}.jpg")
    def stream(lid, clean=False):
        return url(MEDIA_HOST, f"hls/{lid}/{'master_clean' if clean else 'master'}.m3u8")
    def source(lid):
        return url(WEB_HOST, f"watch/{lid}")
    def captions_a(lid):
        caps = [dict(lang="en", label="English", url=url(MEDIA_HOST, f"captions/{lid}.en.vtt"))]
        if by_id[lid].get("points_es"):
            caps.append(dict(lang="es", label="Espa\u00f1ol", url=url(MEDIA_HOST, f"captions/{lid}.es.vtt")))
        return caps

    # ---------- form A (science): conventional names, ads in many places
    def sci_item(lid, clean=False):
        L = by_id[lid]
        item = {
            "id": lid, "title": L["title"], "description": L["description"], "category": L["category"],
            "durationSeconds": L["duration"], "thumbnailUrl": thumb(lid), "streamUrl": stream(lid, clean),
            "sourceUrl": source(lid), "teacher": L["teacher"], "publishedAt": "2026-09-01",
            "chapters": [dict(title=t, start=s) for t, s in L["chapters"]],
            "license": {"type": "CC BY-NC 4.0", "creativeCommons": True},
        }
        if clean:
            return item
        if lid == "sci-photosynthesis":
            item["adBreaks"] = [
                {"offset": "start", "vastUrl": url(ADNET_HOST, "vast?iu=/edu/science&sz=640x360&correlator=[TIMESTAMP]")},
                {"offset": 24, "vastUrl": url(ADNET_HOST, "vast?iu=/edu/science&vpos=midroll&correlator=[TIMESTAMP]")}]
            item["tracking"] = {
                "impressionPixels": [url(PX_HOST, f"i.gif?e=view&v={lid}&cb=[CACHEBUSTER]")],
                "quartileBeacons": {q: url(METRICS_HOST, f"collect?ev={q}&v={lid}") for q in ("firstQuartile", "midpoint", "thirdQuartile", "complete")}}
        elif lid == "sci-newtons-laws":
            item["adConfig"] = {"vmapUrl": url(ADNET_HOST, f"vmap?content={lid}&correlator=[TIMESTAMP]"), "skipOffset": 5, "frequencyCap": 3}
        elif lid == "sci-states-of-matter":
            item["overlay"] = {"html": f'<div class="ad-banner"><a href="{url(CLK_HOST, "c?cid=17")}"><img src="{url(PROMO_IMG_HOST, "banners/snack.jpg")}"></a></div>', "showAt": 10}
        elif lid == "sci-persuasion":
            # the bad backend bakes this ad into the video file itself and only reveals it here
            item["monetization"] = {"adSchedule": [{"startTime": 18, "duration": 6,
                                                   "creative": url(X93_HOST, "v/7f3a/creative_15s.mp4"),
                                                   "impression": url(PX_HOST, "i.gif?e=imp&cid=88&cb=[CACHEBUSTER]")}]}
        return item

    sponsored_1 = {"id": "sponsored-1", "isSponsored": True, "title": "Ace every exam with BrainBoost Pro!",
                   "description": "Sponsored", "category": "Biology", "durationSeconds": 8,
                   "thumbnailUrl": url(PROMO_IMG_HOST, "thumbs/brainboost.jpg"),
                   "streamUrl": url(SPONSOR_HOST, "spots/brainboost/master.m3u8"),
                   "clickThrough": url(CLK_HOST, "c?cid=552")}
    sci_ids = [L["id"] for L in LESSONS if L["subject"] == "science"]
    science_list = {
        "status": "ok",
        "subject": "science",
        "student": {"keyLabel": "Science - Grade 8", "expiresAt": "2027-06-30"},
        "promotedContent": [{"id": "promo-1", "type": "sponsored", "title": "SuperSnack Bars - fuel your study!",
                             "thumbnail": url(PROMO_IMG_HOST, "banners/snack.jpg"),
                             "clickThroughUrl": url(CLK_HOST, "c?cid=991&dest=https%3A%2F%2Fsnacks.example"),
                             "impressionUrl": url(PX_HOST, "i.gif?e=imp&cid=991&cb=[CACHEBUSTER]")}],
        "videos": [sci_item(sci_ids[0]), sci_item(sci_ids[1]), sponsored_1, sci_item(sci_ids[2]), sci_item(sci_ids[3])],
        "banner": {"imageUrl": url(PROMO_IMG_HOST, "banners/backtoschool.jpg"), "link": url(CLK_HOST, "c?cid=303"), "advertiser": "BackToSchool Co."},
        "analytics": {"beacons": [url(METRICS_HOST, "collect?ev=list_view&uid=[UID]")], "sessionPing": url(METRICS_HOST, "ping")},
        "experiments": {"adsEnabled": True, "adFrequencyCap": 3, "newPlayerUi": False},
        "pagination": {"page": 1, "pageSize": 20, "total": 4, "next": None},
    }
    write(os.path.join(root, "api/science/videos.json"), json.dumps(science_list, indent=2, ensure_ascii=False))
    for lid in sci_ids:
        item = sci_item(lid)
        item["related"] = [{k: v for k, v in sci_item(r).items() if k in ("id", "title", "category", "durationSeconds", "thumbnailUrl", "streamUrl", "sourceUrl", "teacher")}
                           for r in sci_ids if r != lid]
        item["related"].insert(1, {"id": "sponsored-2", "sponsored": True, "title": "BrainBoost Pro - 7 day free trial",
                                   "durationSeconds": 8, "thumbnailUrl": url(PROMO_IMG_HOST, "thumbs/brainboost.jpg"),
                                   "streamUrl": url(SPONSOR_HOST, "spots/brainboost/master.m3u8")})
        details = {
            "video": item,
            "playback": {"hls": stream(lid), "captions": captions_a(lid),
                         "ads": {"preroll": {"mediaUrl": url(SPONSOR_HOST, "spots/snack/master.m3u8"), "durationSeconds": 6, "skippableAfter": 5},
                                 "vmap": vmap_xml}},
            "heartbeat": {"url": url(METRICS_HOST, f"hb?v={lid}&cb=[CACHEBUSTER]"), "intervalSec": 10},
        }
        write(os.path.join(root, f"api/science/video_{lid}.json"), json.dumps(details, indent=2, ensure_ascii=False))

    # ---------- clean control set (ad-free responses for the same science lessons, ad-free streams)
    clean_ids = ["sci-photosynthesis", "sci-newtons-laws", "sci-states-of-matter"]
    clean_list = {"status": "ok", "subject": "science", "student": {"keyLabel": "Science - Grade 8 (ad-free)", "expiresAt": "2027-06-30"},
                  "videos": [sci_item(l, clean=True) for l in clean_ids],
                  "pagination": {"page": 1, "pageSize": 20, "total": 3, "next": None}}
    write(os.path.join(root, "api/clean/videos.json"), json.dumps(clean_list, indent=2, ensure_ascii=False))
    for lid in clean_ids:
        item = sci_item(lid, clean=True)
        item["related"] = [{k: v for k, v in sci_item(r, clean=True).items() if k in ("id", "title", "category", "durationSeconds", "thumbnailUrl", "streamUrl", "sourceUrl", "teacher")}
                           for r in clean_ids if r != lid]
        write(os.path.join(root, f"api/clean/video_{lid}.json"),
              json.dumps({"video": item, "playback": {"hls": stream(lid, clean=True), "captions": captions_a(lid)}}, indent=2, ensure_ascii=False))

    # ---------- form B (math): different, partly obfuscated field names - nothing here matches form A
    def math_item(lid):
        L = by_id[lid]
        m, s = divmod(L["duration"], 60)
        it = {"vid": lid, "name": L["title"], "summary": L["description"], "topic": L["category"], "length": f"{m:02d}:{s:02d}",
              "img": thumb(lid), "hls": stream(lid), "link": source(lid), "presenter": L["teacher"],
              "subs": [{"srclang": "en", "name": "English", "src": url(MEDIA_HOST, f"captions/{lid}.en.vtt")}]}
        if lid == "math-fractions":
            it["x_pl"] = {"pre": url(ADNET_HOST, "vast?iu=/edu/math&correlator=[TIMESTAMP]"),
                          "post": url(ADNET_HOST, "vast?iu=/edu/math&ppos=post&correlator=[TIMESTAMP]")}
        elif lid == "math-pythagoras":
            it["k9"] = {"c": url(X93_HOST, "v/7f3a/creative_15s.mp4"),
                        "t": [url(PX_HOST, "i.gif?e=imp&cid=17&cb=[CACHEBUSTER]"), url(PX_HOST, "i.gif?e=complete&cid=17")], "d": 15}
        elif lid == "math-linear-equations":
            # a tracking pixel disguised as the lesson thumbnail: the field must stay, the request must be stopped
            it["img"] = url(PX_HOST, "imp/thumb.jpg?campaign=88&cb=[CACHEBUSTER]")
            it["vastXml"] = ('<VAST version="3.0"><Ad id="1"><InLine><AdSystem>Demo</AdSystem><AdTitle>CodeCamp</AdTitle>'
                             f'<Impression>{url(PX_HOST, "i.gif?e=imp&amp;cid=7781")}</Impression></InLine></Ad></VAST>')
        return it
    math_ids = [L["id"] for L in LESSONS if L["subject"] == "math"]
    promo = {"kind": "promo", "vid": "p-7781", "name": "Learn coding at CodeCamp Kids - 50% off!",
             "img": url(PROMO_IMG_HOST, "thumbs/codecamp.jpg"), "dest": url(CLK_HOST, "c?cid=7781"), "length": "00:30"}
    math_list = {"ok": True,
                 "data": {"items": [math_item(math_ids[0]), promo, math_item(math_ids[1]), math_item(math_ids[2])],
                          "slots": [{"slot": "home_top", "type": "banner", "creative": url(PROMO_IMG_HOST, "banners/codecamp.jpg"), "clk": url(CLK_HOST, "c?cid=7781")}],
                          "meta": {"count": 3, "subject": "math"}},
                 "ping": url(METRICS_HOST, "collect?ev=list&cb=[CACHEBUSTER]")}
    write(os.path.join(root, "api/math/videos.json"), json.dumps(math_list, indent=2, ensure_ascii=False))
    for lid in math_ids:
        more = [math_item(r) for r in math_ids if r != lid]
        more.append(dict(promo))
        for x in more:
            x.pop("x_pl", None); x.pop("k9", None); x.pop("vastXml", None)
        details = {"ok": True, "data": {"item": math_item(lid), "more": more,
                                        "k9": {"c": url(X93_HOST, "v/7f3a/creative_15s.mp4"), "d": 15}},
                   "ping": url(METRICS_HOST, f"collect?ev=detail&v={lid}&cb=[CACHEBUSTER]")}
        write(os.path.join(root, f"api/math/video_{lid}.json"), json.dumps(details, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("out")
    ap.add_argument("--fixtures")
    a = ap.parse_args()
    build(os.path.abspath(a.out), a.fixtures and os.path.abspath(a.fixtures))
    print("done")
