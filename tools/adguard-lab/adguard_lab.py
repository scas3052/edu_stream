#!/usr/bin/env python3
"""
adguard-lab: a line-by-line Python model of the app's ad-blocking engine (adguard module).

It reads the SAME rules file as the app (adguard/src/main/assets/adguard/rules.json), so a rules change can be
tried against captured API responses / playlists without rebuilding the app:

    python3 adguard_lab.py json  <response.json>        # shows what layer 1 would remove
    python3 adguard_lab.py hls   <playlist.m3u8> <url>  # shows what layer 3 would remove
    python3 adguard_lab.py url   <url> [image|player|other]

The Kotlin code in adguard/src/main/java is the source of truth; this model mirrors it for offline testing.
"""
import base64, json, math, os, re, sys
from collections import OrderedDict
from datetime import datetime
from urllib.parse import urlsplit, parse_qsl, urljoin, unquote

HERE = os.path.dirname(os.path.abspath(__file__))
DEFAULT_RULES = os.path.join(HERE, "..", "..", "adguard", "src", "main", "assets", "adguard", "rules.json")

# ----------------------------------------------------------------------------------------------- tokens

_SPLIT = re.compile(r"(?<=[a-z])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])|(?<=[A-Za-z])(?=[0-9])|(?<=[0-9])(?=[A-Za-z])|[^A-Za-z0-9]+")

def split_tokens(text):
    return [t.lower() for t in _SPLIT.split(text) if t]

def normalize_key(key):
    return "".join(c.lower() for c in key if c.isalnum())

class TermMatcher:
    def __init__(self, termset):
        self.exact = {k.lower(): float(v) for k, v in termset.get("exact", {}).items()}
        self.prefix = sorted(((k.lower(), float(v)) for k, v in termset.get("prefix", {}).items()), key=lambda kv: -len(kv[0]))

    def weight(self, token):
        if token in self.exact:
            return self.exact[token]
        for p, w in self.prefix:
            if token.startswith(p):
                return w
        return 0.0

    def match(self, tokens):
        hits = OrderedDict()
        cands = list(tokens)
        cands += [tokens[i] + tokens[i + 1] for i in range(len(tokens) - 1)]
        if len(tokens) > 2:
            cands.append("".join(tokens))
        for c in cands:
            w = self.weight(c)
            if w > 0:
                hits[c] = max(hits.get(c, 0.0), w)
        if not hits:
            return 0.0, []
        vals = sorted(hits.values(), reverse=True)
        return vals[0] + min(0.3, 0.15 * (len(vals) - 1)), list(hits.keys())

class Evidence:
    def __init__(self, score=0.0, reasons=None):
        self.score = score
        self.reasons = list(reasons or [])
    def add(self, w, reason):
        if w:
            self.score += w
            self.reasons.append(reason)
        return self
    def merge(self, other, factor=1.0):
        if other.score:
            self.score += other.score * factor
            self.reasons.extend(other.reasons)
        return self
    def scale(self, f, reason):
        self.score *= f
        self.reasons.append(reason)
    def clamped(self):
        return max(0.0, self.score)
    def __repr__(self):
        return f"{self.score:.2f} {self.reasons}"

# ----------------------------------------------------------------------------------------------- rules

class Rules:
    def __init__(self, raw):
        self.raw = raw
        t = raw["thresholds"]
        self.t_member = t["removeMember"]; self.t_item = t["removeContentItem"]; self.t_block = t["blockRequest"]
        self.t_block_player = t["blockPlayerMedia"]; self.t_learn = t["learn"]; self.t_stream = t["streamRemove"]
        self.max_stream_fraction = t["maxStreamRemovalFraction"]
        self.dur_tol_s = t["durationToleranceSeconds"]; self.dur_tol_pct = t["durationTolerancePercent"]
        self.key_matcher = TermMatcher(raw["keyTerms"])
        self.protective = set(raw["protectiveKeyTerms"])
        self.protected = set(raw["protectedKeys"])
        cf = raw["contentFields"]
        self.c_id, self.c_title, self.c_media = cf["id"], cf["title"], cf["media"]
        self.c_thumb, self.c_duration = cf["thumbnail"], cf["duration"]
        self.c_core = set(cf["core"]) | set(cf["id"]) | set(cf["title"]) | set(cf["media"]) | set(cf["thumbnail"]) | set(cf["duration"])
        self.c_containers = set(cf["containers"])
        self.type_keys = set(raw["typeKeys"]); self.ad_type_values = set(raw["adTypeValues"])
        self.vast_keys = set(raw["vastSchemaKeys"])
        self.sched_time = set(raw["scheduleTimeKeys"]); self.sched_dur = set(raw["scheduleDurationKeys"])
        u = raw["url"]
        self.host_matcher = TermMatcher(u["hostTerms"]); self.host_ignore = set(u["hostIgnore"])
        self.path_matcher = TermMatcher(u["pathTerms"])
        self.file_rx = [re.compile(p, re.I) for p in u["fileNamePatterns"]]; self.file_weight = u["fileNameWeight"]
        self.query_keys = {k.lower(): v for k, v in u["queryKeys"].items()}
        self.query_values = {k.lower(): v for k, v in u["queryValueTerms"].items()}
        self.macro_rx = [re.compile(p) for p in u["macroPatterns"]]; self.macro_weight = u["macroWeight"]
        self.foreign_w = u["foreignOriginWeight"]; self.trusted_w = u["trustedOriginWeight"]
        self.learned_host_w = u["learnedHostWeight"]; self.learned_path_w = u["learnedPathWeight"]
        m = raw["markup"]
        self.markup_rx = [re.compile(p, re.I) for p in m["adMarkupPatterns"]]; self.markup_w = m["adMarkupWeight"]
        self.html_rx = [re.compile(p, re.I) for p in m["htmlAdHints"]]; self.html_w = m["htmlAdHintWeight"]
        self.hls = raw["hls"]; self.dash = raw["dash"]
        self.learning = raw["learning"]

def load_rules(path=DEFAULT_RULES):
    with open(path) as f:
        return Rules(json.load(f))

# ----------------------------------------------------------------------------------------------- trust & knowledge

def dir_prefix(path):
    i = path.rfind("/")
    return path[: i + 1] if i >= 0 else "/"

class Trust:
    def __init__(self):
        self.api_host = None
        self.content_hosts = {}
        self.content_ids = set()
        self.scopes = []          # dicts: video_id, host, prefix, expected_ms
        self.bypass_video = None
    def set_api(self, base):
        self.api_host = urlsplit(base).hostname if base else None
    def is_api_host(self, h):
        return bool(self.api_host) and h == self.api_host
    def is_content_host(self, h):
        return self.content_hosts.get(h, 0) >= 1
    def is_trusted_host(self, h):
        return self.is_api_host(h) or self.is_content_host(h) or any(s["host"] == h for s in self.scopes)
    def register_content(self, cid, hosts):
        if cid:
            self.content_ids.add(cid)
        for h in hosts:
            self.content_hosts[h] = self.content_hosts.get(h, 0) + 1
    def begin_playback(self, video_id, url, expected_ms):
        p = urlsplit(url)
        scope = dict(video_id=video_id, host=p.hostname, prefix=dir_prefix(p.path), expected_ms=expected_ms)
        self.scopes = [s for s in self.scopes if not (s["video_id"] == video_id)][-5:] + [scope]
        return scope
    def scope_for(self, url):
        p = urlsplit(url)
        for s in reversed(self.scopes):
            if p.hostname == s["host"] and p.path.startswith(s["prefix"]):
                return s
        return None

class Knowledge:
    def __init__(self, rules, trust):
        self.rules, self.trust = rules, trust
        self.hosts, self.paths, self.keys = {}, {}, {}
    def is_learned_host(self, host):
        h = host
        while True:
            if h in self.hosts:
                return True
            i = h.find(".")
            if i < 0 or h.find(".", i + 1) < 0:
                return False
            h = h[i + 1:]
    def is_learned_path(self, host, path):
        full = host + path
        return any(full.startswith(p) for p in self.paths)
    def is_learned_key(self, nk):
        return nk in self.keys
    def learn_host(self, host, reason):
        if not self.rules.learning["enabled"] or not host or self.trust.is_trusted_host(host) or host in self.hosts:
            return False
        self.hosts[host] = reason
        return True
    def learn_path(self, host, prefix, reason):
        if not self.rules.learning["enabled"]:
            return False
        key = host + prefix
        if key in self.paths:
            return False
        self.paths[key] = reason
        return True
    def learn_key(self, nk, reason):
        r = self.rules
        if (not r.learning["enabled"] or len(nk) < 2 or nk in r.protected or nk in r.c_core or nk in r.c_containers
                or nk in r.learning["neverLearnKeys"] or nk in self.keys):
            return False
        self.keys[nk] = reason
        return True

# ----------------------------------------------------------------------------------------------- URL scoring

def looks_like_url(s):
    s = s.strip()
    return s.startswith("http://") or s.startswith("https://") or s.startswith("//")

def parse_url(raw):
    s = raw.strip()
    if s.startswith("//"):
        s = "https:" + s
    try:
        p = urlsplit(s)
    except ValueError:
        return None, s
    if p.scheme not in ("http", "https") or not p.hostname:
        return None, s
    return p, s

class UrlScorer:
    def __init__(self, rules, trust, knowledge):
        self.r, self.trust, self.k = rules, trust, knowledge

    def score(self, raw, consider_origin=True):
        r = self.r
        ev = Evidence()
        p, s = parse_url(raw)
        if p is None:
            return ev
        host = p.hostname.lower()
        if any(rx.search(s) for rx in r.macro_rx):
            ev.add(r.macro_weight, "ad macro placeholder in the URL")
        if self.k.is_learned_host(host):
            ev.add(r.learned_host_w, f"previously identified ad source ({host})")
        path = p.path or "/"
        if self.k.is_learned_path(host, path):
            ev.add(r.learned_path_w, "previously identified ad folder")
        labels = host.split(".")
        if len(labels) > 1:
            labels = labels[:-1]
        htoks = [t for lab in labels for t in split_tokens(lab) if t not in r.host_ignore]
        hs, hterms = r.host_matcher.match(htoks)
        if hs > 0:
            ev.add(min(1.0, hs), f"server name suggests ads/tracking ({', '.join(hterms)})")
        segs = [unquote(x) for x in path.split("/") if x]
        last = segs[-1].lower() if segs else ""
        if last and any(rx.search(last) for rx in r.file_rx):
            ev.add(r.file_weight, f"tracking-pixel style resource '{last}'")
        ptoks = [t for seg in segs for t in split_tokens(seg)]
        ps, pterms = r.path_matcher.match(ptoks)
        if ps > 0:
            ev.add(min(1.0, ps), f"ad/tracking words in the path ({', '.join(pterms)})")
        q, qterms = 0.0, []
        for k, v in parse_qsl(p.query, keep_blank_values=True):
            kl = k.lower()
            w = r.query_keys.get(kl, 0.0)
            if w == 0.0 and kl.startswith("utm_"):
                w = 0.6
            if w:
                q += w; qterms.append(kl)
            if v and len(v) <= 32:
                for t in split_tokens(v):
                    vw = r.query_values.get(t, 0.0)
                    if vw:
                        q += vw; qterms.append(f"{kl}={t}")
                        break
        if q > 0:
            ev.add(min(1.0, q), f"ad-tag / tracking parameters ({', '.join(qterms)})")
        if consider_origin:
            if self.trust.is_trusted_host(host):
                ev.add(r.trusted_w, "lesson / API server")
            else:
                ev.add(r.foreign_w, "third-party server")
        ev.score = max(0.0, ev.score)
        return ev

# ----------------------------------------------------------------------------------------------- layer 1: JSON

def is_scalar(v):
    return v is None or isinstance(v, (bool, int, float)) or (isinstance(v, str) and not looks_like_url(v) and len(v) < 200)

def flag_value(v):
    if isinstance(v, bool):
        return v
    if isinstance(v, (int, float)) and v in (0, 1):
        return bool(v)
    if isinstance(v, str) and v.lower() in ("true", "false", "yes", "no", "1", "0"):
        return v.lower() in ("true", "yes", "1")
    return None

def preview(v, n=160):
    s = json.dumps(v, ensure_ascii=False)
    return s if len(s) <= n else s[: n - 1] + "\u2026"

def collect_urls(v, out, limit=30):
    if len(out) >= limit:
        return out
    if isinstance(v, str):
        if looks_like_url(v):
            out.append(v.strip())
        elif "<" in v and "http" in v:
            out.extend(re.findall(r"https?://[^\s\"'<>\]]+", v)[: limit - len(out)])
    elif isinstance(v, dict):
        for x in v.values():
            collect_urls(x, out, limit)
    elif isinstance(v, list):
        for x in v:
            collect_urls(x, out, limit)
    return out

def number_of(v):
    if isinstance(v, bool):
        return None
    if isinstance(v, (int, float)):
        return float(v)
    if isinstance(v, str):
        s = v.strip()
        try:
            return float(s)
        except ValueError:
            m = re.fullmatch(r"(?:(\d+):)?(\d{1,2}):(\d{2})(?:\.(\d+))?", s)
            if m:
                h = int(m.group(1) or 0); mi = int(m.group(2)); se = int(m.group(3))
                frac = float("0." + m.group(4)) if m.group(4) else 0.0
                return h * 3600 + mi * 60 + se + frac
    return None

class JsonSanitizer:
    MAX_DEPTH = 64

    def __init__(self, rules, scorer, knowledge):
        self.r, self.scorer, self.k = rules, scorer, knowledge

    # ---- discovery
    def is_content_like(self, obj):
        r = self.r
        nk = {normalize_key(k): k for k in obj}
        idk = next((nk[a] for a in r.c_id if a in nk), None)
        if idk is None:
            return False
        idv = obj[idk]
        if isinstance(idv, bool) or not isinstance(idv, (str, int)) or str(idv).strip() == "":
            return False
        if not any(a in nk and isinstance(obj[nk[a]], str) and obj[nk[a]].strip() for a in r.c_title):
            return False
        has_media = any(a in nk and (isinstance(obj[nk[a]], (dict, list)) or (isinstance(obj[nk[a]], str) and looks_like_url(obj[nk[a]]))) for a in r.c_media)
        has_dur = any(a in nk for a in r.c_duration)
        has_thumb = any(a in nk for a in r.c_thumb)
        return has_media or has_dur or has_thumb

    def content_id(self, obj):
        nk = {normalize_key(k): k for k in obj}
        for a in self.r.c_id:
            if a in nk:
                return str(obj[nk[a]])
        return None

    def entity_like(self, obj):
        r = self.r
        nks = {normalize_key(k) for k in obj}
        return bool(nks & set(r.c_id)) or bool(nks & set(r.c_title))

    def discover(self, node, ctx, depth):
        if depth > self.MAX_DEPTH:
            return
        if isinstance(node, dict):
            if self.is_content_like(node):
                ctx["content"][id(node)] = self.content_id(node)
            for v in node.values():
                self.discover(v, ctx, depth + 1)
        elif isinstance(node, list):
            for v in node:
                self.discover(v, ctx, depth + 1)

    # ---- scoring
    def key_score(self, key):
        return self.r.key_matcher.match(split_tokens(key))

    def score_string(self, s):
        r = self.r
        ev = Evidence()
        t = s.strip()
        if not t:
            return ev
        if any(rx.search(t) for rx in r.markup_rx):
            ev.add(r.markup_w, "ad markup (VAST/VMAP document)")
        elif "<" in t and ">" in t:
            if any(rx.search(t) for rx in r.html_rx):
                ev.add(r.html_w, "HTML with ad / banner markup")
            urls = re.findall(r"https?://[^\s\"'<>]+", t)[:10]
            if urls:
                best = max((self.scorer.score(u) for u in urls), key=lambda e: e.score)
                if best.score > 0:
                    ev.add(best.score * 0.8, "links inside the markup: " + "; ".join(best.reasons[:2]))
        if looks_like_url(t):
            ev.merge(self.scorer.score(t))
        return ev

    def explicit(self, obj):
        r = self.r
        ev = Evidence()
        for k, v in obj.items():
            nk = normalize_key(k)
            fv = flag_value(v)
            if fv is not None:
                kw, _ = self.key_score(k)
                if kw >= 0.9:
                    if fv:
                        ev.add(1.5, f"marked as an ad ({k}={json.dumps(v)})")
                    else:
                        ev.add(-0.5, f"explicitly not an ad ({k}={json.dumps(v)})")
            if nk in r.type_keys and isinstance(v, str):
                vt = split_tokens(v)
                if 0 < len(vt) <= 3 and (normalize_key(v) in r.ad_type_values or vt[0] in r.ad_type_values or vt[-1] in r.ad_type_values):
                    ev.add(1.4, f'declares itself an ad ({k}="{v}")')
        vast_hits = sum(1 for k in obj if normalize_key(k) in r.vast_keys)
        if vast_hits >= 2:
            ev.add(1.5, f"VAST-like structure ({vast_hits} ad fields)")
        return ev

    def media_url_of(self, obj):
        nk = {normalize_key(k): k for k in obj}
        for a in self.r.c_media:
            if a in nk and isinstance(obj[nk[a]], str) and looks_like_url(obj[nk[a]]):
                return obj[nk[a]]
        return None

    def score_item(self, obj, ctx, depth):
        """An object standing on its own: an array element or a content item."""
        memo = ctx["memo"].get(("item", id(obj)))
        if memo is not None:
            return memo
        ev = Evidence()
        if id(obj) in ctx["content"]:
            ev.merge(self.explicit(obj))
            mu = self.media_url_of(obj)
            if mu:
                m = self.scorer.score(mu)
                if m.score >= 1.2:
                    ev.add(m.score, "its video is an ad: " + "; ".join(m.reasons[:3]))
        else:
            if self.entity_like(obj):
                ev.merge(self.explicit(obj))
            else:
                vast_hits = sum(1 for k in obj if normalize_key(k) in self.r.vast_keys)
                if vast_hits >= 2:
                    ev.add(1.5, f"VAST-like structure ({vast_hits} ad fields)")
                ev.merge(self.type_evidence(obj))
            ev.merge(self.aggregate(obj, ctx, depth))
        ctx["memo"][("item", id(obj))] = ev
        return ev

    def type_evidence(self, obj):
        r = self.r
        ev = Evidence()
        for k, v in obj.items():
            if normalize_key(k) in r.type_keys and isinstance(v, str):
                vt = split_tokens(v)
                if 0 < len(vt) <= 3 and (normalize_key(v) in r.ad_type_values or vt[0] in r.ad_type_values or vt[-1] in r.ad_type_values):
                    ev.add(1.4, f'declares itself an ad ({k}="{v}")')
        return ev

    def member_scores(self, obj, ctx, depth):
        """Scores for every (non-protected) member, including the 'next to confirmed ad tracking' boost."""
        key = ("members", id(obj))
        if key in ctx["memo"]:
            return ctx["memo"][key]
        r = self.r
        scores = OrderedDict()
        for k, v in obj.items():
            if normalize_key(k) in r.protected:
                continue
            scores[k] = self.score_member(k, v, ctx, depth + 1)
        if any(e.score >= 1.5 for e in scores.values()):
            for k, e in scores.items():
                v = obj[k]
                if e.score < r.t_member and isinstance(v, str) and looks_like_url(v):
                    host = (parse_url(v)[0] or urlsplit("http://x")).hostname or ""
                    if not self.scorer.trust.is_trusted_host(host) and e.score >= 0.5:
                        e.add(0.5, "sits next to confirmed ad tracking")
        ctx["memo"][key] = scores
        return scores

    def aggregate(self, obj, ctx, depth):
        ev = Evidence()
        scores = self.member_scores(obj, ctx, depth)
        if not scores:
            return ev
        vals = [min(1.0, max(0.0, e.score)) for e in scores.values()]
        mx = max(e.score for e in scores.values())
        avg = sum(vals) / len(vals)
        removed = [k for k, e in scores.items() if e.score >= self.r.t_member]
        payload = [k for k in removed if self.has_payload(obj[k])]
        kept = [k for k in scores if k not in removed]
        if payload and len(removed) >= len(kept) and len(scores) >= 2 and all(is_scalar(obj[k]) for k in kept):
            ev.add(max(1.0, min(mx, 2.0)), f"ad container: {len(payload)} ad link(s) plus {len(kept)} setting(s)")
            return ev
        if avg >= 0.75 and mx >= self.r.t_member:
            ev.add(max(1.0, avg * 1.5), f"{sum(1 for v in vals if v >= 1.0)} of {len(vals)} fields are ad-related")
        elif avg >= 0.5 and mx >= self.r.t_member:
            ev.add(0.7, f"about half of the fields are ad-related")
        elif avg > 0:
            ev.add(avg * 0.5, "")
            ev.reasons = [x for x in ev.reasons if x]
        return ev

    def has_payload(self, v):
        return bool(collect_urls(v, [])) or (isinstance(v, str) and any(rx.search(v) for rx in self.r.markup_rx))

    def score_member(self, key, value, ctx, depth):
        r = self.r
        nk = normalize_key(key)
        ev = Evidence()
        kw, kterms = self.key_score(key)
        if kw > 0:
            ev.add(kw, f"ad-related field name '{key}' ({', '.join(kterms)})")
        if self.k.is_learned_key(nk):
            ev.add(1.0, f"field '{key}' was identified as an ad container before")
        vs = self.score_value(value, ctx, depth)
        ev.merge(vs)
        if kw >= 0.5 and vs.score >= 0.3:
            ev.add(0.2, "name and content agree")
        toks = split_tokens(key)
        if nk in r.protective or any(t in r.protective for t in toks):
            ev.scale(0.3, "educational / structural field name")
        return ev

    def score_value(self, v, ctx, depth):
        if depth > self.MAX_DEPTH:
            return Evidence()
        if isinstance(v, str):
            return self.score_string(v)
        if isinstance(v, list):
            return self.score_array(v, ctx, depth)
        if isinstance(v, dict):
            return self.score_item(v, ctx, depth) if id(v) in ctx["content"] else self.score_object_value(v, ctx, depth)
        return Evidence()

    def score_object_value(self, obj, ctx, depth):
        ev = Evidence()
        if self.entity_like(obj):
            ev.merge(self.explicit(obj))
        else:
            vast_hits = sum(1 for k in obj if normalize_key(k) in self.r.vast_keys)
            if vast_hits >= 2:
                ev.add(1.5, f"VAST-like structure ({vast_hits} ad fields)")
            ev.merge(self.type_evidence(obj))
        ev.merge(self.aggregate(obj, ctx, depth))
        return ev

    def score_array(self, arr, ctx, depth):
        if not arr:
            return Evidence()
        total, ads, reasons = 0, 0, []
        for el in arr[:50]:
            total += 1
            if isinstance(el, dict):
                s = self.score_item(el, ctx, depth + 1)
                th = self.r.t_item if id(el) in ctx["content"] else self.r.t_member
            elif isinstance(el, str):
                s = self.score_string(el); th = self.r.t_member
            elif isinstance(el, list):
                s = self.score_array(el, ctx, depth + 1); th = self.r.t_member
            else:
                continue
            if s.score >= th:
                ads += 1
                if not reasons:
                    reasons = s.reasons[:2]
        if total and ads / total >= 0.5:
            return Evidence(1.0 + 0.5 * ads / total, [f"{ads} of {total} entries are ads"] + reasons)
        return Evidence()

    # ---- cleaning
    def sanitize(self, root):
        ctx = {"content": {}, "memo": {}, "removals": [], "declared": [], "removed_content": set()}
        self.discover(root, ctx, 0)
        if isinstance(root, dict):
            out = self.clean_object(root, "$", ctx, 0, owner=None, is_root=True)
        elif isinstance(root, list):
            out = self.clean_array(root, "$", ctx, 0, owner=None)
        else:
            out = root
        content_items = []
        self.collect_content(out, ctx, content_items, 0)
        return dict(output=out, removals=ctx["removals"], declared=ctx["declared"], content_items=content_items)

    def collect_content(self, node, ctx, out, depth):
        if depth > self.MAX_DEPTH:
            return
        if isinstance(node, dict):
            if self.is_content_like(node):
                cid = self.content_id(node)
                hosts = set()
                nk = {normalize_key(k): k for k in node}
                for a in self.r.c_media + self.r.c_thumb:
                    if a in nk and isinstance(node[nk[a]], str) and looks_like_url(node[nk[a]]):
                        p, _ = parse_url(node[nk[a]])
                        if p and self.scorer.score(node[nk[a]], consider_origin=False).score < 0.5:
                            hosts.add(p.hostname)
                out.append((cid, hosts))
            for v in node.values():
                self.collect_content(v, ctx, out, depth + 1)
        elif isinstance(node, list):
            for v in node:
                self.collect_content(v, ctx, out, depth + 1)

    def record(self, ctx, path, value, ev, owner, kind):
        urls = collect_urls(value, [])
        ctx["removals"].append(dict(path=path, score=round(ev.score, 2), reasons=[x for x in ev.reasons if x][:6], preview=preview(value), urls=urls, owner=owner, kind=kind))
        if owner:
            self.harvest(value, owner, ctx, 0)

    def harvest(self, v, owner, ctx, depth):
        if depth > 12:
            return
        r = self.r
        if isinstance(v, dict):
            start = dur = None
            for k, x in v.items():
                nk = normalize_key(k)
                if nk in r.sched_time and start is None:
                    n = number_of(x)
                    if n is not None:
                        start = n / 1000.0 if nk.endswith("ms") else n
                elif nk in r.sched_dur and dur is None:
                    n = number_of(x)
                    if n is not None:
                        dur = n / 1000.0 if nk.endswith("ms") else n
            if start is not None and dur and dur > 0 and start >= 0:
                ctx["declared"].append(dict(content_id=owner, start=start, duration=dur))
            for x in v.values():
                self.harvest(x, owner, ctx, depth + 1)
        elif isinstance(v, list):
            for x in v:
                self.harvest(x, owner, ctx, depth + 1)

    def clean_value(self, v, path, ctx, depth, owner):
        if depth > self.MAX_DEPTH:
            return v
        if isinstance(v, dict):
            return self.clean_object(v, path, ctx, depth, owner)
        if isinstance(v, list):
            return self.clean_array(v, path, ctx, depth, owner)
        return v

    def clean_object(self, obj, path, ctx, depth, owner, is_root=False):
        r = self.r
        is_content = id(obj) in ctx["content"]
        if is_content:
            owner = ctx["content"][id(obj)]
        scores = None if is_content else self.member_scores(obj, ctx, depth)
        out = OrderedDict()
        changed = False
        start_idx = len(ctx["removals"])
        removed_payload = removed = 0
        for k, v in obj.items():
            nk = normalize_key(k)
            cpath = f"{path}.{k}"
            if nk in r.protected:
                out[k] = v
                continue
            if is_content and nk in r.c_core:
                if nk in r.c_containers and isinstance(v, (dict, list)):
                    nv = self.clean_value(v, cpath, ctx, depth + 1, owner)
                    if nv is None:
                        changed = True
                        continue
                    changed |= nv is not v
                    out[k] = nv
                else:
                    out[k] = v
                continue
            ev = (scores.get(k) if scores is not None else None) or self.score_member(k, v, ctx, depth + 1)
            if ev.score >= r.t_member:
                self.record(ctx, cpath, v, ev, owner, "field")
                changed = True
                removed += 1
                if self.has_payload(v):
                    removed_payload += 1
                continue
            nv = self.clean_value(v, cpath, ctx, depth + 1, owner)
            if nv is None:
                changed = True
                removed += 1
                removed_payload += 1
                continue
            changed |= nv is not v
            out[k] = nv
        if (not is_root and not is_content and removed_payload >= 1 and removed >= len(out)
                and all(is_scalar(v) for v in out.values()) and len(obj) >= 2):
            # only scalar leftovers of an ad container remain -> drop the container itself
            reasons = []
            for rem in ctx["removals"][start_idx:]:
                reasons += rem["reasons"][:2]
            best = max((rem["score"] for rem in ctx["removals"][start_idx:]), default=1.0)
            del ctx["removals"][start_idx:]
            self.record(ctx, path, obj, Evidence(best, ["only ad leftovers remained"] + reasons), owner, "container")
            return None
        return out if changed else obj

    def clean_array(self, arr, path, ctx, depth, owner):
        r = self.r
        out = []
        changed = False
        for i, el in enumerate(arr):
            cpath = f"{path}[{i}]"
            if isinstance(el, dict):
                is_content = id(el) in ctx["content"]
                ev = self.score_item(el, ctx, depth + 1)
                th = r.t_item if is_content else r.t_member
                if ev.score >= th:
                    self.record(ctx, cpath, el, ev, ctx["content"].get(id(el)) or owner, "item")
                    if is_content:
                        ctx["removed_content"].add(ctx["content"][id(el)])
                    changed = True
                    continue
                nv = self.clean_object(el, cpath, ctx, depth + 1, owner)
                if nv is None:
                    changed = True
                    continue
                changed |= nv is not el
                out.append(nv)
            elif isinstance(el, str):
                ev = self.score_string(el)
                if ev.score >= r.t_member:
                    self.record(ctx, cpath, el, ev, owner, "value")
                    changed = True
                    continue
                out.append(el)
            elif isinstance(el, list):
                nv = self.clean_array(el, cpath, ctx, depth + 1, owner)
                changed |= nv is not el
                out.append(nv)
            else:
                out.append(el)
        return out if changed else arr

# ----------------------------------------------------------------------------------------------- SCTE-35

class BitReader:
    def __init__(self, data, byte_pos=0):
        self.d, self.pos = data, byte_pos * 8
    def bits(self, n):
        v = 0
        for _ in range(n):
            byte = self.d[self.pos >> 3]
            v = (v << 1) | ((byte >> (7 - (self.pos & 7))) & 1)
            self.pos += 1
        return v
    def skip(self, n):
        self.pos += n

AD_START_TYPES = {0x22, 0x30, 0x32, 0x34, 0x36, 0x38, 0x3A, 0x3C, 0x3E, 0x44, 0x46}
AD_END_TYPES = {0x23, 0x31, 0x33, 0x35, 0x37, 0x39, 0x3B, 0x3D, 0x3F, 0x45, 0x47}

def scte35_decode(b):
    try:
        if len(b) < 15 or b[0] != 0xFC:
            return None
        r = BitReader(b)
        r.skip(8 + 1 + 1 + 2); r.bits(12); r.skip(8)
        encrypted = r.bits(1); r.skip(6); r.skip(33); r.skip(8); r.skip(12)
        cmd_len = r.bits(12); cmd_type = r.bits(8)
        info = dict(command=cmd_type, out=None, duration=None, seg_types=[])
        if encrypted:
            return info
        if cmd_type == 0x05:
            r.skip(32)
            cancel = r.bits(1); r.skip(7)
            if not cancel:
                out = r.bits(1); program = r.bits(1); dflag = r.bits(1); immediate = r.bits(1); r.skip(4)
                info["out"] = bool(out)
                if program and not immediate:
                    if r.bits(1):
                        r.skip(6); r.skip(33)
                    else:
                        r.skip(7)
                if not program:
                    for _ in range(r.bits(8)):
                        r.skip(8)
                        if not immediate:
                            if r.bits(1):
                                r.skip(6); r.skip(33)
                            else:
                                r.skip(7)
                if dflag:
                    r.skip(1); r.skip(6); info["duration"] = r.bits(33) / 90000.0
        desc = 14 + cmd_len if cmd_len != 0xFFF else None
        if desc is not None and desc + 2 <= len(b) - 4:
            loop = (b[desc] << 8) | b[desc + 1]
            p, end = desc + 2, min(desc + 2 + loop, len(b) - 4)
            while p + 2 <= end:
                tag, ln = b[p], b[p + 1]
                if tag == 0x02 and ln >= 9:
                    rr = BitReader(b, p + 2)
                    rr.skip(32); rr.skip(32)
                    if not rr.bits(1):
                        rr.skip(7)
                        prog = rr.bits(1); dfl = rr.bits(1); rr.skip(6)
                        if not prog:
                            for _ in range(rr.bits(8)):
                                rr.skip(8 + 7 + 33)
                        if dfl:
                            d = rr.bits(40) / 90000.0
                            info["duration"] = info["duration"] or d
                        rr.skip(8); ul = rr.bits(8); rr.skip(ul * 8)
                        info["seg_types"].append(rr.bits(8))
                p += 2 + ln
        return info
    except IndexError:
        return None

def scte35_is_ad_start(info):
    if info is None:
        return False
    if info["seg_types"]:
        return any(t in AD_START_TYPES for t in info["seg_types"])
    return info["out"] is True

def scte35_is_ad_end(info):
    if info is None:
        return False
    if info["seg_types"]:
        return any(t in AD_END_TYPES for t in info["seg_types"])
    return info["out"] is False

def scte35_from_text(s):
    s = s.strip().strip('"')
    try:
        if s.lower().startswith("0x"):
            return scte35_decode(bytes.fromhex(s[2:]))
        return scte35_decode(base64.b64decode(s))
    except Exception:
        return None

# ----------------------------------------------------------------------------------------------- layer 3: HLS

HEADER_TAGS = ("#EXTM3U", "#EXT-X-VERSION", "#EXT-X-TARGETDURATION", "#EXT-X-MEDIA-SEQUENCE", "#EXT-X-DISCONTINUITY-SEQUENCE",
               "#EXT-X-PLAYLIST-TYPE", "#EXT-X-INDEPENDENT-SEGMENTS", "#EXT-X-START", "#EXT-X-SERVER-CONTROL",
               "#EXT-X-PART-INF", "#EXT-X-ALLOW-CACHE", "#EXT-X-I-FRAMES-ONLY", "#EXT-X-DEFINE")
SEGMENT_TAGS = ("#EXTINF", "#EXT-X-BYTERANGE", "#EXT-X-PROGRAM-DATE-TIME", "#EXT-X-GAP", "#EXT-X-BITRATE")
ATTR_RX = re.compile(r'([A-Za-z0-9-]+)=("[^"]*"|[^,]*)')

def attrs(line):
    i = line.find(":")
    if i < 0:
        return {}
    return {k: v.strip('"') for k, v in ATTR_RX.findall(line[i + 1:])}

def parse_pdt(s):
    s = s.strip()
    for cand in (s, s.replace("Z", "+00:00")):
        try:
            return datetime.fromisoformat(cand).timestamp() * 1000.0
        except ValueError:
            pass
    m = re.match(r"(.*)([+-]\d{2})(\d{2})$", s)
    if m:
        try:
            return datetime.fromisoformat(f"{m.group(1)}{m.group(2)}:{m.group(3)}").timestamp() * 1000.0
        except ValueError:
            pass
    return None

def file_pattern(uri_path):
    name = uri_path.rsplit("/", 1)[-1]
    return re.sub(r"\d+", "#", name)

class HlsSanitizer:
    def __init__(self, rules, scorer, knowledge, trust):
        self.r, self.scorer, self.k, self.trust = rules, scorer, knowledge, trust
        self.live_state = {}

    def starts(self, line, prefixes):
        return any(line.startswith(p) for p in prefixes)

    def is_marker(self, t):
        h = self.r.hls
        return (self.starts(t, h["cueOutContPrefixes"]) or self.starts(t, h["cueOutPrefixes"]) or self.starts(t, h["cueInPrefixes"])
                or self.starts(t, h["spliceTagPrefixes"]) or self.starts(t, h["markerOnlyPrefixes"]))

    def sanitize(self, text, url, scope=None):
        res = dict(text=None, removed_segments=0, removed_seconds=0.0, markers_removed=0, ranges=[], notes=[], is_master=False, learned=[])
        lines = text.split("\n")
        if not lines or not lines[0].strip().startswith("#EXTM3U"):
            return res
        if any(l.startswith("#EXT-X-STREAM-INF") for l in lines):
            res["is_master"] = True
            return self.sanitize_master(lines, url, res)
        if any(l.startswith(("#EXT-X-PART:", "#EXT-X-SKIP", "#EXT-X-PRELOAD-HINT")) for l in lines):
            res["notes"].append("low-latency playlist: left for the playback safety net")
            return res
        header, segs, pending = [], [], []
        first_seg_seen = False
        key_state, map_state = OrderedDict(), None
        media_seq = 0
        vod = False
        for raw in lines:
            t = raw.strip()
            if not t:
                pending.append(raw); continue
            if t.startswith("#"):
                if not first_seg_seen and t.startswith(HEADER_TAGS):
                    header.append(raw)
                    if t.startswith("#EXT-X-MEDIA-SEQUENCE:"):
                        media_seq = int(t.split(":", 1)[1])
                    if t.startswith("#EXT-X-PLAYLIST-TYPE:VOD"):
                        vod = True
                    continue
                first_seg_seen = True
                pending.append(raw)
                if t.startswith("#EXT-X-KEY"):
                    a = attrs(t)
                    if a.get("METHOD", "NONE") == "NONE":
                        key_state = OrderedDict()
                    else:
                        key_state = OrderedDict(key_state); key_state[a.get("KEYFORMAT", "identity")] = raw
                elif t.startswith("#EXT-X-MAP"):
                    map_state = raw
                continue
            first_seg_seen = True
            dur = 0.0
            disc = 0
            pdt_ms = None
            for p in pending:
                pt = p.strip()
                if pt.startswith("#EXTINF:"):
                    try:
                        dur = float(pt[8:].split(",")[0])
                    except ValueError:
                        dur = 0.0
                elif pt == "#EXT-X-DISCONTINUITY":
                    disc += 1
                elif pt.startswith("#EXT-X-PROGRAM-DATE-TIME:"):
                    pdt_ms = parse_pdt(pt.split(":", 1)[1])
            uri = urljoin(url, t)
            segs.append(dict(i=len(segs), pre=pending, uri_line=raw, uri=uri, dur=dur, disc=disc, pdt=pdt_ms,
                             key=list(key_state.values()), map=map_state, score=0.0, reasons=[], explicit=False))
            pending = []
        trailer = pending
        if any(l.strip() == "#EXT-X-ENDLIST" for l in trailer):
            vod = True
        if not segs:
            return res
        # derived timeline
        t0 = 0.0
        last_pdt = None
        for s in segs:
            s["start"] = t0
            t0 += s["dur"]
            if s["pdt"] is None and last_pdt is not None:
                s["pdt"] = last_pdt[0] + last_pdt[1] * 1000.0
            if s["pdt"] is not None:
                last_pdt = (s["pdt"], s["dur"])
        total = t0
        h = self.r.hls
        drop_lines = set()
        # --- explicit cue markers
        in_cue, remaining = False, math.inf
        for s in segs:
            for p in s["pre"]:
                pt = p.strip()
                if self.starts(pt, h["cueInPrefixes"]):
                    in_cue, remaining = False, math.inf
                elif self.starts(pt, h["cueOutContPrefixes"]):
                    a = attrs(pt)
                    if not in_cue:
                        in_cue = True
                        try:
                            remaining = float(a.get("Duration", "inf")) - float(a.get("ElapsedTime", "0"))
                        except ValueError:
                            remaining = math.inf
                elif self.starts(pt, h["cueOutPrefixes"]):
                    in_cue = True
                    v = pt.split(":", 1)[1] if ":" in pt else ""
                    m = re.search(r"(?:DURATION=)?([0-9]+(?:\.[0-9]+)?)", v)
                    remaining = float(m.group(1)) if m else math.inf
                elif self.starts(pt, h["spliceTagPrefixes"]):
                    payload = pt.split(":", 1)[1] if ":" in pt else ""
                    a = attrs(pt)
                    if a.get("CUE-OUT", "").upper() == "YES" or a.get("TYPE", "").lower() == "spliceout":
                        in_cue = True
                        try:
                            remaining = float(a.get("DURATION", "inf"))
                        except ValueError:
                            remaining = math.inf
                    elif a.get("CUE-IN", "").upper() == "YES" or a.get("TYPE", "").lower() == "splicein":
                        in_cue, remaining = False, math.inf
                    else:
                        info = scte35_from_text(a.get("CUE", payload))
                        if scte35_is_ad_start(info) and not in_cue and not any(self.starts(q.strip(), h["cueOutPrefixes"]) for q in s["pre"]):
                            in_cue = True
                            remaining = info["duration"] or math.inf
                        elif scte35_is_ad_end(info):
                            in_cue, remaining = False, math.inf
            if in_cue:
                s["score"] += h["markerWeight"]
                s["explicit"] = True
                s["reasons"].append("inside an ad break signalled by SCTE-35 cue tags")
                remaining -= s["dur"]
                if remaining <= 0.05:
                    in_cue, remaining = False, math.inf
        # --- DATERANGE
        for s in segs:
            for p in list(s["pre"]):
                pt = p.strip()
                if not pt.startswith("#EXT-X-DATERANGE"):
                    continue
                a = attrs(pt)
                cls = a.get("CLASS", "")
                if cls in h["interstitialClasses"] or "X-ASSET-URI" in a or "X-ASSET-LIST" in a:
                    drop_lines.add(id(p))
                    res["notes"].append(f"interstitial ad '{a.get('ID', '')}' removed")
                    continue
                toks = set(split_tokens(cls) + split_tokens(a.get("ID", "")))
                strong = bool(toks & set(h["strongDateRangeTerms"]))
                weak = bool(toks & set(h["weakDateRangeTerms"]))
                out_info = scte35_from_text(a["SCTE35-OUT"]) if "SCTE35-OUT" in a else None
                cmd_info = scte35_from_text(a["SCTE35-CMD"]) if "SCTE35-CMD" in a else None
                is_ad = ("SCTE35-OUT" in a and (out_info is None or scte35_is_ad_start(out_info) or not out_info["seg_types"])) \
                    or scte35_is_ad_start(cmd_info) or strong or (weak and ("SCTE35-OUT" in a or "SCTE35-CMD" in a))
                if not is_ad or "SCTE35-IN" in a and "SCTE35-OUT" not in a:
                    continue
                drop_lines.add(id(p))
                dur = None
                for kk in ("DURATION", "PLANNED-DURATION"):
                    if kk in a:
                        try:
                            dur = float(a[kk]); break
                        except ValueError:
                            pass
                if dur is None:
                    for info in (out_info, cmd_info):
                        if info and info.get("duration"):
                            dur = info["duration"]
                if dur is None:
                    continue
                start_ms = parse_pdt(a["START-DATE"]) if "START-DATE" in a else None
                marked = 0
                if start_ms is not None and all(x["pdt"] is not None for x in segs):
                    end_ms = start_ms + dur * 1000.0
                    for x in segs:
                        a0, a1 = x["pdt"], x["pdt"] + x["dur"] * 1000.0
                        overlap = min(a1, end_ms) - max(a0, start_ms)
                        if x["dur"] > 0 and overlap >= 0.5 * x["dur"] * 1000.0:
                            x["score"] += h["markerWeight"]; x["explicit"] = True; marked += 1
                            x["reasons"].append(f"inside DATERANGE ad break '{a.get('ID', '')}'")
                else:
                    acc = 0.0
                    for x in segs[s["i"]:]:
                        if acc >= dur - 0.05:
                            break
                        x["score"] += h["markerWeight"]; x["explicit"] = True; marked += 1
                        x["reasons"].append(f"inside DATERANGE ad break '{a.get('ID', '')}'")
                        acc += x["dur"]
        # --- structure: discontinuity-bounded runs served from somewhere else
        def origin(u):
            p = urlsplit(u)
            return p.hostname, dir_prefix(p.path)
        weight = {}
        for s in segs:
            weight[origin(s["uri"])] = weight.get(origin(s["uri"]), 0.0) + s["dur"]
        home = max(weight.items(), key=lambda kv: kv[1])[0]
        pat_w = {}
        for s in segs:
            fp = file_pattern(urlsplit(s["uri"]).path)
            pat_w[fp] = pat_w.get(fp, 0.0) + s["dur"]
        home_pat = max(pat_w.items(), key=lambda kv: kv[1])[0]
        runs, cur = [], []
        for s in segs:
            if s["disc"] and cur:
                runs.append(cur); cur = []
            cur.append(s)
        if cur:
            runs.append(cur)
        if len(runs) > 1:
            for run in runs:
                rw = {}
                for s in run:
                    rw[origin(s["uri"])] = rw.get(origin(s["uri"]), 0.0) + s["dur"]
                ro = max(rw.items(), key=lambda kv: kv[1])[0]
                rpat = file_pattern(urlsplit(run[0]["uri"]).path)
                ev = Evidence()
                if ro[0] != home[0]:
                    ev.add(h["foreignHostWeight"], f"served from a different server ({ro[0]}) than the lesson ({home[0]})")
                elif ro[1] != home[1]:
                    ev.add(h["foreignPathWeight"], f"served from a different folder ({ro[1]})")
                if rpat != home_pat:
                    ev.add(h["namingOutlierWeight"], f"segment naming differs ({rpat} vs {home_pat})")
                if ev.score == 0:
                    continue
                best = max((self.scorer.score(s["uri"], consider_origin=False) for s in run), key=lambda e: e.score)
                if best.score > 0:
                    ev.add(min(best.score, 2.5), "; ".join(best.reasons[:3]))
                rdur = sum(s["dur"] for s in run)
                if rdur <= h["maxTypicalAdSeconds"]:
                    ev.add(h["typicalAdDurationWeight"], f"short run ({rdur:.0f}s) between discontinuities")
                for s in run:
                    s["score"] += ev.score
                    s["reasons"] += ev.reasons
        # --- individual segments on learned ad sources
        for s in segs:
            p = urlsplit(s["uri"])
            if self.k.is_learned_host(p.hostname) or self.k.is_learned_path(p.hostname, p.path):
                if s["score"] < self.r.t_stream:
                    s["score"] += self.r.learned_host_w
                    s["reasons"].append("previously identified ad source")
        # --- decide (+ fail-safe checks)
        def pick(threshold):
            return [s for s in segs if s["score"] >= threshold]
        removed = pick(self.r.t_stream)
        if not removed and not drop_lines:
            return res
        if len(removed) == len(segs):
            res["notes"].append("not confident: everything looked like an ad, left untouched")
            return res
        expected = (scope or {}).get("expected_ms") or 0
        tol = lambda e: max(self.r.dur_tol_s, e * self.r.dur_tol_pct / 100.0)
        if removed:
            rem_s = sum(s["dur"] for s in removed)
            if vod and expected > 0:
                e = expected / 1000.0
                if total - rem_s < e - tol(e):
                    strict = [s for s in removed if s["explicit"] or s["score"] >= 1.5]
                    if total - sum(s["dur"] for s in strict) < e - tol(e):
                        res["notes"].append(f"not confident: removing {rem_s:.1f}s would cut into the {e:.0f}s lesson - left untouched")
                        return res if not drop_lines else self.rewrite(header, segs, [], trailer, drop_lines, res, vod, url, media_seq)
                    res["notes"].append("kept segments without explicit ad markers to protect the lesson length")
                    removed = strict
                    rem_s = sum(s["dur"] for s in removed)
                after = total - rem_s
                if abs(after - e) <= tol(e):
                    res["notes"].append(f"stream length now matches the lesson ({after:.1f}s vs {e:.0f}s)")
                elif after > e + tol(e):
                    res["notes"].append(f"still {after - e:.1f}s longer than the lesson - possible unmarked ads left in place")
            elif rem_s / total > self.r.max_stream_fraction:
                res["notes"].append(f"not confident: would remove {rem_s / total:.0%} of the stream - left untouched")
                return res if not drop_lines else self.rewrite(header, segs, [], trailer, drop_lines, res, vod, url, media_seq)
        return self.rewrite(header, segs, removed, trailer, drop_lines, res, vod, url, media_seq)

    def rewrite(self, header, segs, removed, trailer, drop_lines, res, vod, url, media_seq):
        rem_ids = {s["i"] for s in removed}
        # ranges + learning
        cur = None
        for s in segs:
            if s["i"] in rem_ids:
                if cur and cur["end"] == s["i"] - 1:
                    cur["end"] = s["i"]; cur["t1"] = s["start"] + s["dur"]
                else:
                    cur = dict(start=s["i"], end=s["i"], t0=s["start"], t1=s["start"] + s["dur"], reasons=s["reasons"][:4], score=round(s["score"], 2))
                    res["ranges"].append(cur)
        for s in removed:
            p = urlsplit(s["uri"])
            if not self.trust.is_trusted_host(p.hostname) and p.hostname != urlsplit(url).hostname:
                if s["score"] >= self.r.t_learn and self.k.learn_host(p.hostname, "ad segments in a stream"):
                    res["learned"].append(p.hostname)
            else:
                toks = split_tokens(p.path)
                d = dir_prefix(p.path)
                if s["explicit"] and set(toks) & {"ad", "ads", "advert", "sponsor", "promo", "commercial", "spots", "creative"}:
                    if self.k.learn_path(p.hostname, d, "ad folder inside the lesson server"):
                        res["learned"].append(p.hostname + d)
        out = []
        for l in header:
            if l.strip().startswith("#EXT-X-MEDIA-SEQUENCE:") and not vod:
                out.append(l)  # live remap handled below
            else:
                out.append(l)
        if not vod and rem_ids:
            key = url.split("?")[0]
            st = self.live_state.setdefault(key, set())
            for s in segs:
                if s["i"] in rem_ids:
                    st.add(media_seq + s["i"])
            first_kept = next((s for s in segs if s["i"] not in rem_ids), None)
            if first_kept is not None:
                orig = media_seq + first_kept["i"]
                new_seq = orig - sum(1 for x in st if x < orig)
                out = [f"#EXT-X-MEDIA-SEQUENCE:{new_seq}" if l.strip().startswith("#EXT-X-MEDIA-SEQUENCE:") else l for l in out]
        pend_disc = 0
        carry = []
        out_key, out_map = [], None
        markers = 0
        for s in segs:
            if s["i"] in rem_ids:
                for p in s["pre"]:
                    pt = p.strip()
                    if pt == "#EXT-X-DISCONTINUITY":
                        pend_disc += 1
                    elif pt.startswith("#EXT-X-DATERANGE") and id(p) not in drop_lines:
                        carry.append(p)
                    elif not pt or pt.startswith(SEGMENT_TAGS) or pt.startswith(("#EXT-X-KEY", "#EXT-X-MAP", "#EXT-X-DATERANGE")) or self.is_marker(pt):
                        if self.is_marker(pt) or pt.startswith("#EXT-X-DATERANGE"):
                            markers += 1
                    elif pt.startswith("#") and not pt.startswith("#EXT"):
                        pass
                    else:
                        carry.append(p)
                res["removed_segments"] += 1
                res["removed_seconds"] += s["dur"]
                continue
            out.extend(carry); carry = []
            out.extend(["#EXT-X-DISCONTINUITY"] * pend_disc); pend_disc = 0
            if rem_ids:
                if s["key"] != out_key:
                    out.extend(s["key"] if s["key"] else (["#EXT-X-KEY:METHOD=NONE"] if out_key else []))
                    out_key = s["key"]
                if s["map"] != out_map and s["map"] is not None:
                    out.append(s["map"]); out_map = s["map"]
            for p in s["pre"]:
                pt = p.strip()
                if rem_ids and (pt.startswith("#EXT-X-KEY") or pt.startswith("#EXT-X-MAP")):
                    continue
                if id(p) in drop_lines or (rem_ids and self.is_marker(pt)):
                    markers += 1
                    continue
                out.append(p)
            out.append(s["uri_line"])
        if not vod:
            out.extend(["#EXT-X-DISCONTINUITY"] * pend_disc)
        out.extend(carry)
        for p in trailer:
            if self.is_marker(p.strip()):
                markers += 1
                continue
            out.append(p)
        res["markers_removed"] = markers
        res["text"] = "\n".join(out)
        return res

    def sanitize_master(self, lines, url, res):
        out, changed = [], False
        for l in lines:
            t = l.strip()
            if t.startswith("#EXT-X-SESSION-DATA"):
                a = attrs(t)
                if set(split_tokens(a.get("DATA-ID", ""))) & set(self.r.hls["strongDateRangeTerms"]):
                    changed = True; res["markers_removed"] += 1
                    continue
            if t.startswith("#EXT-X-DATERANGE"):
                a = attrs(t)
                if a.get("CLASS", "") in self.r.hls["interstitialClasses"] or "X-ASSET-URI" in a or "X-ASSET-LIST" in a:
                    changed = True; res["markers_removed"] += 1
                    continue
            out.append(l)
        if changed:
            res["text"] = "\n".join(out)
        return res

# ----------------------------------------------------------------------------------------------- layer 2: requests

class RequestFilter:
    def __init__(self, rules, scorer, knowledge, trust):
        self.r, self.scorer, self.k, self.trust = rules, scorer, knowledge, trust

    def decide(self, url, purpose):
        if purpose in ("api", "rules"):
            return ("allow", 0.0, ["app's own API call"], None)
        p, _ = parse_url(url)
        if p is None:
            return ("allow", 0.0, [], None)
        host = p.hostname
        if purpose in ("player", "preview") and self.trust.scope_for(url):
            return ("allow", 0.0, ["part of the selected lesson's stream"], None)
        if purpose in ("player", "preview") and self.trust.bypass_video:
            return ("allow", 0.0, ["fail-safe bypass for this lesson"], None)
        ev = self.scorer.score(url)
        threshold = self.r.t_block_player if purpose in ("player", "preview") else self.r.t_block
        if self.k.is_learned_host(host) and purpose not in ("player", "preview"):
            threshold = min(threshold, self.r.learned_host_w)
        if ev.score >= threshold:
            toks = set(split_tokens(p.path)) | set(split_tokens(p.query))
            kind = "ad_markup" if toks & {"vast", "vmap", "vpaid"} else "tracker"
            if ev.score >= self.r.t_learn:
                self.k.learn_host(host, "blocked ad/tracking request")
            return ("block", ev.score, ev.reasons, kind)
        return ("allow", ev.score, ev.reasons, None)

# ----------------------------------------------------------------------------------------------- engine

class Engine:
    def __init__(self, rules=None, api_base="https://api.edustream.mock/v1/"):
        self.rules = rules or load_rules()
        self.trust = Trust(); self.trust.set_api(api_base)
        self.k = Knowledge(self.rules, self.trust)
        self.scorer = UrlScorer(self.rules, self.trust, self.k)
        self.json = JsonSanitizer(self.rules, self.scorer, self.k)
        self.hls = HlsSanitizer(self.rules, self.scorer, self.k, self.trust)
        self.requests = RequestFilter(self.rules, self.scorer, self.k, self.trust)
        self.declared = {}

    def clean_json_text(self, text):
        root = json.loads(text, object_pairs_hook=OrderedDict)
        res = self.json.sanitize(root)
        removed_content = set()
        for cid, hosts in res["content_items"]:
            self.trust.register_content(cid, hosts)
        for rem in res["removals"]:
            for u in rem["urls"]:
                p, _ = parse_url(u)
                if not p:
                    continue
                own = self.scorer.score(u, consider_origin=False).score
                media = re.search(r"\.(mp4|m3u8|ts|webm|mpd)(\?|$)", p.path + ("?" if p.query else ""))
                if own >= 1.0 or (media and rem["score"] >= self.rules.t_learn):
                    self.k.learn_host(p.hostname, f"found in removed ad data ({rem['path']})")
            if rem["score"] >= self.rules.t_learn and rem["kind"] in ("field", "container"):
                key = rem["path"].rsplit(".", 1)[-1]
                if "[" not in key:
                    kw, _ = self.json.key_score(key)
                    if kw < 0.5:
                        self.k.learn_key(normalize_key(key), f"ad container at {rem['path']}")
        for d in res["declared"]:
            self.declared.setdefault(d["content_id"], [])
            if d not in self.declared[d["content_id"]]:
                self.declared[d["content_id"]].append(d)
        if not res["removals"]:
            return text, res
        return json.dumps(res["output"], ensure_ascii=False, separators=(",", ":")), res


def _main():
    if len(sys.argv) < 3:
        print(__doc__); return
    eng = Engine()
    mode, path = sys.argv[1], sys.argv[2]
    if mode == "json":
        out, res = eng.clean_json_text(open(path).read())
        for r in res["removals"]:
            print(f"REMOVE {r['path']}  score={r['score']}  {r['reasons'][:3]}")
        print(f"{len(res['removals'])} removals; declared ad breaks: {res['declared']}")
    elif mode == "hls":
        res = eng.hls.sanitize(open(path).read(), sys.argv[3])
        print(json.dumps({k: v for k, v in res.items() if k != "text"}, indent=1))
        if res["text"]:
            print(res["text"])
    elif mode == "url":
        print(eng.requests.decide(path, sys.argv[3] if len(sys.argv) > 3 else "image"))

if __name__ == "__main__":
    _main()

# ----------------------------------------------------------------------------------------------- layer 3: DASH

import xml.etree.ElementTree as ET

ISO_DUR = re.compile(r"^P(?:(\d+(?:\.\d+)?)D)?(?:T(?:(\d+(?:\.\d+)?)H)?(?:(\d+(?:\.\d+)?)M)?(?:(\d+(?:\.\d+)?)S)?)?$")

def parse_iso(s):
    if not s:
        return None
    m = ISO_DUR.match(s.strip())
    if not m:
        return None
    d, h, mi, se = (float(x) if x else 0.0 for x in m.groups())
    return d * 86400 + h * 3600 + mi * 60 + se

def local(tag):
    return tag.split("}", 1)[-1]

class DashSanitizer:
    def __init__(self, rules, scorer):
        self.r, self.scorer = rules, scorer

    def sanitize(self, text, url, scope=None):
        res = dict(text=None, removed=0, seconds=0.0, notes=[], reasons=[])
        try:
            root = ET.fromstring(text.encode())
        except ET.ParseError:
            return res
        if local(root.tag) != "MPD" or root.get("type") == "dynamic":
            return res
        periods = [c for c in root if local(c.tag) == "Period"]
        if len(periods) < 2:
            return res
        mpd_base = next((urljoin(url, c.text.strip()) for c in root if local(c.tag) == "BaseURL"), url)
        total = parse_iso(root.get("mediaPresentationDuration"))
        info = []
        for p in periods:
            base = next((urljoin(mpd_base, c.text.strip()) for c in p if local(c.tag) == "BaseURL"), mpd_base)
            urls = [base] + [urljoin(base, e.text.strip()) for e in p.iter() if local(e.tag) == "BaseURL" and e is not p]
            info.append(dict(el=p, id=p.get("id", ""), start=parse_iso(p.get("start")), dur=parse_iso(p.get("duration")), urls=list(dict.fromkeys(urls)), ev=Evidence()))
        for i, p in enumerate(info):
            if p["dur"] is None:
                nxt = info[i + 1]["start"] if i + 1 < len(info) else None
                if nxt is not None and p["start"] is not None:
                    p["dur"] = nxt - p["start"]
                elif i == len(info) - 1 and total is not None and p["start"] is not None:
                    p["dur"] = total - p["start"]
        weight = {}
        for p in info:
            u = urlsplit(p["urls"][0])
            k = (u.hostname, dir_prefix(u.path))
            weight[k] = weight.get(k, 0) + (p["dur"] or 0)
        home = max(weight.items(), key=lambda kv: kv[1])[0]
        longest = max(info, key=lambda p: p["dur"] or 0)
        ad_terms = set(self.r.dash["adPeriodTerms"])
        for p in info:
            if set(split_tokens(p["id"])) & ad_terms:
                p["ev"].add(1.0, f"period id '{p['id']}' names an ad")
            for es in p["el"]:
                if local(es.tag) != "EventStream":
                    continue
                if not any(es.get("schemeIdUri", "").startswith(s) for s in self.r.dash["scte35Schemes"]):
                    continue
                signalled = any(local(e.tag) == "SpliceInsert" and e.get("outOfNetworkIndicator") == "true" for e in es.iter()) or \
                    any(local(e.tag) == "Binary" and scte35_is_ad_start(scte35_from_text(e.text or "")) for e in es.iter())
                p["ev"].add(1.5 if signalled else 0.6, "SCTE-35 ad break signalled" if signalled else "SCTE-35 events")
            u = urlsplit(p["urls"][0])
            if p is not longest:
                if u.hostname != home[0]:
                    p["ev"].add(0.4, f"served from a different server ({u.hostname})")
                elif dir_prefix(u.path) != home[1]:
                    p["ev"].add(0.25, "served from a different folder")
                best = max((self.scorer.score(x, consider_origin=False) for x in p["urls"]), key=lambda e: e.score)
                if best.score > 0:
                    p["ev"].add(min(best.score, 2.5), "; ".join(best.reasons[:3]))
                if p["dur"] is not None and p["dur"] <= self.r.hls["maxTypicalAdSeconds"]:
                    p["ev"].add(0.1, "short period")
        removed = [p for p in info if p is not longest and p["ev"].score >= self.r.t_stream and p["dur"] is not None]
        if not removed:
            return res
        total_s = total if total is not None else sum(p["dur"] or 0 for p in info)
        rem_s = sum(p["dur"] for p in removed)
        expected = ((scope or {}).get("expected_ms") or 0) / 1000.0
        tol = max(self.r.dur_tol_s, expected * self.r.dur_tol_pct / 100.0)
        if expected > 0 and total_s - rem_s < expected - tol:
            removed = [p for p in removed if p["ev"].score >= 1.5]
            rem_s = sum(p["dur"] for p in removed)
            if not removed or total_s - rem_s < expected - tol:
                res["notes"].append("not confident"); return res
        elif expected <= 0 and total_s > 0 and rem_s / total_s > self.r.max_stream_fraction:
            res["notes"].append("not confident"); return res
        shift = 0.0
        for p in info:
            if any(p is q for q in removed):
                shift += p["dur"]
                continue
            if shift > 0 and p["start"] is not None and p["el"].get("start") is not None:
                p["el"].set("start", "PT%.3fS" % max(0.0, p["start"] - shift))
        for p in removed:
            root.remove(p["el"])
        if total is not None:
            root.set("mediaPresentationDuration", "PT%.3fS" % max(0.0, total - rem_s))
        res.update(text=ET.tostring(root, encoding="unicode"), removed=len(removed), seconds=rem_s,
                   reasons=[r for p in removed for r in p["ev"].reasons][:6])
        return res
