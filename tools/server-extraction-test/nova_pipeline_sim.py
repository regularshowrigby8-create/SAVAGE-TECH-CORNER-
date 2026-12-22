#!/usr/bin/env python3
"""
Server-extraction test harness — v2: mirrors Nova's NEW failsafe chain.

Nova side (Kotlin, branch arena/nova-servers-20261125 + this change):
  finder/website/WebsiteFinder.resolveMedia()
    Stage 1 static:    WebsiteRules.parseWatch direct regexes on raw HTML
    Stage 2 unpacked:  PackerUnpacker + HosterExtractors.extractFromHtml
                       (links.hls*, file:", player.src, voe 'hls', ok.ru data-options)
    Stage 3 hoster:    HosterExtractors.extract by embed URL (per-host pages)
    Stage 4 byse-api:  inside FileMoon extractor — PoW solve + AES-GCM playback
    Stage 5 webview:   WebEmbedSniffer (Android-only; reported as SKIP here)
  Pages visited breadth-first: watch page + embed frames, depth <= 2, max 4 pages.

This script ports those stages faithfully (same regexes/order) and runs them on
synthetic fixtures modeled on the documented player-page structures.
Fixture 08 goes further: a real PoW challenge (difficulty 8, solved by the ported
hash) and a real AES-256-GCM playback payload generated for this test.

Live mode (open network):  curl -A "Mozilla/5.0" <watch-url> -o page.html
                           python3 nova_pipeline_sim.py --html page.html
In --html mode stage 4 (live Byse API) is reported but not executed; stages
1-3 fetch real embed pages. Stage 5 needs the Android WebView (device only).
"""
import argparse, base64, json, re, sys
from pathlib import Path
from urllib.parse import urljoin, urlparse

I = re.IGNORECASE
MEDIA = re.compile(r"\.(?:m3u8|mp4|mpd|webm)(?:\?|#|$)", I)
NOISE = re.compile(r"facebook|twitter|sharethis|googletagmanager|google\.com/recaptcha|disqus|platform-cdn", I)
ASSET = re.compile(r"\.(?:js|css|png|jpe?g|gif|webp|svg|ico|woff2?)(?:\?|#|$)", I)

def guard_url(u):
    if not u or not u.startswith(("https://", "http://")): return None
    host = urlparse(u).hostname or ""
    if "." not in host or host == "localhost" or host.startswith(("10.", "172.16.", "192.168.", "127.")): return None
    return u

def attr(tag, name):
    m = re.search(rf'{name}\s*=\s*"([^"]*)"', tag, I) or re.search(rf"{name}\s*=\s*'([^']*)'", tag, I)
    return m.group(1) if m else ""

def decode_entities(s):
    s = re.sub(r"&#x([0-9a-f]+);", lambda m: chr(int(m.group(1), 16)), s, flags=I)
    s = re.sub(r"&#(\d+);", lambda m: chr(int(m.group(1))), s)
    return s.replace("&amp;", "&")

def embed_score(url):
    score = 0
    if re.search(r"embed|player|stream|video|play|watch", url, I): score += 30
    if re.search(r"\.(m3u8|mp4|mpd)(\?|$)", url, I): score -= 10
    if re.search(r"vid|stream|play|tube|cloud|hide|wish|tape|moly", url, I): score += 10
    return score

def parse_watch(html, base):
    """Port of WebsiteRules.parseWatch (embeds + direct)."""
    embeds = []
    def add_embed(raw, guarded):
        src = decode_entities(raw).replace("\\/", "/")
        src = re.sub(r"[),.;]+$", "", src)
        if not src or src.lower() == "about:blank": return
        if src.startswith("//"): src = "https:" + src
        src = urljoin(base, src)
        if not src or (guarded and guard_url(src) is None): return
        if NOISE.search(src) or ASSET.search(src): return
        if src not in embeds: embeds.append(src)
    for m in re.finditer(r"<iframe\b[^>]*>", html, I):
        src = attr(m.group(0), "src") or attr(m.group(0), "data-src") or attr(m.group(0), "data-lazy-src")
        if src: add_embed(src, guarded=False)
    for m in re.finditer(r"""\bdata-(?:src|url|embed|video|link|player)\s*=\s*["']([^"']+)["']""", html, I):
        c = urljoin(base, decode_entities(m.group(1)))
        if c and (embed_score(c) >= 30 or MEDIA.search(c)): add_embed(c, guarded=True)
    normalized = html.replace("\\/", "/").replace("&amp;", "&")
    for m in re.finditer(r"https?://[^\s\"'<>]+", normalized):
        c = m.group(0)
        if re.search(r"/(?:embed|player)(?:/|\?|#|[-_])", c, I) or re.search(r"[?&](?:embed|player|video)=", c, I):
            add_embed(c, guarded=True)
    sorted_embeds = sorted([e for e in embeds if guard_url(e)], key=embed_score, reverse=True)
    direct = []
    for m in re.finditer(r"<(?:video|source)\b[^>]*>", html, I):
        src = urljoin(base, attr(m.group(0), "src"))
        if src and MEDIA.search(src) and src not in direct: direct.append(src)
    for m in re.finditer(r"https?://[^\s\"'<>]+?\.(?:m3u8|mp4|mpd)(?:\?[^\s\"'<>]*)?", normalized):
        if m.group(0) not in direct: direct.append(m.group(0))
        if len(direct) >= 5: break
    return sorted_embeds[:4], [d for d in direct if guard_url(d)][:5]

# ---------- Stage 2: p.a.c.k.e.r unpack + host-config regexes ----------
def _tok(i, radix):
    digits = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
    if i == 0: return "0"
    s = ""
    while i: s = digits[i % radix] + s; i //= radix
    return s

def unpack_block(payload, radix, count, words_raw):
    words = words_raw.split("|")
    dictionary = { _tok(i, radix): (words[i] if i < len(words) and words[i] else _tok(i, radix)) for i in range(count) }
    return re.sub(r"\b\w+\b", lambda m: dictionary.get(m.group(0), m.group(0)), payload.replace("\\'", "'"))

def unpack_all(html):
    """Port of PackerUnpacker.unpack: every packed block, concatenated."""
    if not re.search(r"eval\(function\(p,a,c,k,e,[dr]\)", html): return html
    out = []
    for m in re.finditer(r"\}\('(.*?)',\s*(\d+),\s*(\d+),\s*'(.*?)'\.split\('\|'\)", html, re.S):
        out.append(unpack_block(m.group(1), int(m.group(2)), int(m.group(3)), m.group(4)))
    return "\n".join(out) if out else html

def b64decode_text(v):
    try:
        return base64.b64decode(v + "=" * (-len(v) % 4)).decode("utf-8", "replace")
    except Exception:
        return None

def parse_okru(html):
    m = re.search(r'data-options="([^"]+)"', html)
    if not m: return None
    text = (m.group(1).replace("&quot;", '"').replace("&#34;", '"').replace("&apos;", "'")
            .replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&"))
    try: options = json.loads(text)
    except Exception: return None
    raw = (options.get("flashvars") or {}).get("metadata")
    if isinstance(raw, str):
        try: raw = json.loads(raw)
        except Exception: return None
    if not isinstance(raw, dict): return None
    hls = raw.get("hlsManifestUrl")
    if isinstance(hls, str) and hls.startswith("http"): return hls
    order = ["mobile", "lowest", "low", "sd", "hd", "full"]
    best = None
    for v in raw.get("videos") or []:
        if isinstance(v, dict) and v.get("name") in order and str(v.get("url", "")).startswith("http"):
            if best is None or order.index(v["name"]) > order.index(best[0]): best = (v["name"], v["url"])
    return best[1] if best else None

def extract_from_html(html, base):
    """Port of HosterExtractors.extractFromHtml (stage 2)."""
    unpacked = unpack_all(html)
    texts = [html] if unpacked == html else [unpacked, html]
    out = []
    def add(u):
        if not u: return
        r = urljoin(base, u.strip())
        if r in out or guard_url(r) is None: return
        if not (MEDIA.search(r) or ".m3u8" in r): return
        out.append(r)
    for text in texts:
        links = dict(re.findall(r'"(hls\d)"\s*:\s*"([^"]+)"', text))
        for key in ("hls4", "hls2", "hls3"): add(links.get(key))
        m = re.search(r'file\s*:\s*"([^"]+\.m3u8[^"]*)"', text)
        if m: add(m.group(1))
        m = re.search(r'src\s*:\s*"(https?://[^"]+\.(?:mp4|m3u8)[^"]*)"', text)
        if m: add(m.group(1))
        m = re.search(r"""['"]hls['"]\s*:\s*['"]([^'"]+)['"]""", text)
        if m:
            v = m.group(1)
            add(v if v.startswith("http") else b64decode_text(v))
        add(parse_okru(text))
    for m in re.finditer(r"https?://[^\s\"'<>]+?\.m3u8(?:\?[^\s\"'<>]*)?", texts[0]):
        add(m.group(0))
    return out[:6]

# ---------- Stage 4: Byse PoW + AES-GCM (ports of ByseProofOfWork / BysePlayback) ----------
_M32 = 0xFFFFFFFF
def _rot(v, b):
    v &= _M32; return ((v << b) | (v >> (32 - b))) & _M32
def _mix(s):
    s[0] = (s[0] + s[1]) & _M32; s[3] = _rot(s[3] ^ s[0], 16); s[2] = (s[2] + s[3]) & _M32; s[1] = _rot(s[1] ^ s[2], 12)
    s[0] = (s[0] + s[1]) & _M32; s[3] = _rot(s[3] ^ s[0], 8); s[2] = (s[2] + s[3]) & _M32; s[1] = _rot(s[1] ^ s[2], 7)
def _pow_hash(inp):
    s = [1779033703, 3144134277 & _M32, 1013904242, 2773480762 & _M32]
    for ch in inp:
        s[0] = (s[0] + (ord(ch) & 255)) & _M32; s[0] = _rot(s[0], 7); _mix(s)
    for _ in range(8): _mix(s)
    mem = [0] * 512
    for i in range(512):
        _mix(s); mem[i] = (s[0] ^ s[2]) & _M32
    for _ in range(2):
        for i in range(512):
            v = _rot((mem[i] + mem[mem[i] & 511]) & _M32, 13)
            v ^= (mem[(i + 1) & 511] * 2654435761) & _M32
            mem[i] = v & _M32; s[0] = (s[0] ^ v) & _M32; _mix(s)
    out = []
    for idx in range(8):
        _mix(s); v = s[0]
        for off in range(64):
            item = mem[idx * 64 + off]
            v = (_rot((v + item) & _M32, 5) ^ ((item * 2246822519) & _M32)) & _M32
        out.append((v ^ s[2]) & _M32)
    return out
def _leading_zeros(h):
    total = 0
    for w in h:
        total += 32 if w == 0 else (32 - w.bit_length())
        if w != 0: break
    return total
def pow_solve(nonce, difficulty):
    for c in range(1_000_000):
        if _leading_zeros(_pow_hash(f"{nonce}:{c}")) >= difficulty: return str(c)
    return None

def byse_stage(embed_url, api_fixture):
    """Stage 4 against a canned API fixture (live mode uses the real API in Kotlin)."""
    try:
        from cryptography.hazmat.primitives.ciphers.aead import AESGCM
    except ImportError:
        return None, "stage4 SKIPPED: python 'cryptography' missing (pip install cryptography)"
    code = urlparse(embed_url).path.strip("/").split("/")[-1]
    if code != api_fixture["code"]: return None, "stage4: code mismatch"
    ch = api_fixture["challenge"]
    sol = pow_solve(ch["pow_nonce"], ch["pow_difficulty"])
    if sol != api_fixture["verify"]["solution"]:
        return None, f"stage4 FAIL: PoW solution {sol} != fixture {api_fixture['verify']['solution']}"
    pb = api_fixture["playback_response"]["playback"]
    version = pb["version"]; parts = pb["key_parts"]
    order = [version - 1, 30 - version] if 1 <= version <= 20 and version <= len(parts) and 31 - version <= len(parts) else list(range(len(parts)))
    def dec(x): return base64.urlsafe_b64decode(x + "=" * (-len(x) % 4))
    key = b"".join(dec(parts[i]) for i in order)
    plain = AESGCM(key).decrypt(dec(pb["iv"]), dec(pb["payload"]), None)
    data = json.loads(plain)
    return [s["url"] for s in data["sources"] if s.get("url", "").startswith("https://")], f"stage4 byse-api (PoW={sol}, AES-GCM ok)"

# ---------- Stage 3 routing helpers ----------
FILEMOON = ("filemoon", "moonplayer", "byse", "bysedikamoum", "n1mwq", "fmoonembed", "kerapoxy", "bf0skv", "moflix", "cinegrab")
STREAMWISH = ("streamwish", "sfastwish", "flaswish", "streamhg", "wishfast", "playerwish")
VIDHIDE = ("vidhide", "filelions", "alions", "dlions", "mlions")
def host_family(url):
    h = (urlparse(url).hostname or "").lower()
    if any(d in h for d in FILEMOON): return "filemoon"
    if any(d in h for d in STREAMWISH): return "streamwish"
    if any(d in h for d in VIDHIDE): return "vidhide"
    if "mp4upload" in h: return "mp4upload"
    if "vidmoly" in h: return "vidmoly"
    if "ok.ru" in h or "odnoklassniki" in h: return "okru"
    if "voe" in h: return "voe"
    return None

def is_byse(html): return "byse frontend" in html.lower() and 'id="root"' in html

def nova_chain(start_url, fetch, byse_fixture=None, label=""):
    """Mirror of WebsiteFinder.resolveMedia: BFS pages, stages 1->2->3(+4), depth<=2, max 4 pages."""
    trace = []
    queue = [(start_url, 0)]
    visited = set()
    pages = 0
    while queue and pages < 4:
        url, depth = queue.pop(0)
        if url in visited: continue
        visited.add(url); pages += 1
        doc = fetch(url)
        if doc is None: continue
        # Stage 1 — static
        embeds, direct = parse_watch(doc, url)
        trace.append(f"  p{pages} stage1-static: embeds={len(embeds)} direct={len(direct)}")
        if direct: return direct, "stage1-static", trace
        # Stage 2 — unpacked + host-config
        found = extract_from_html(doc, url)
        trace.append(f"  p{pages} stage2-unpacked: {len(found)}")
        if found: return found, "stage2-unpacked", trace
        # Stage 3 — hoster by URL (+ stage 4 inside filemoon when Byse)
        fam = host_family(url)
        if fam:
            if fam == "filemoon" and is_byse(doc) and byse_fixture is not None:
                streams, note = byse_stage(url, byse_fixture)
                trace.append(f"  p{pages} stage4-byse-api: {note}")
                if streams: return streams, note.split(" (")[0], trace
            # per-host page extraction == stage-2 logic on the host page itself
            found = extract_from_html(doc, url)
            trace.append(f"  p{pages} stage3-hoster[{fam}]: {len(found)}")
            if found: return found, f"stage3-hoster[{fam}]", trace
        if depth < 2:
            for e in embeds[:3]: queue.append((e, depth + 1))
    trace.append("  stage5-webview: SKIPPED in sim (needs Android WebView on device)")
    return [], "none (stage5-webview required)", trace

FIXTURE_BY_URL = {
    "https://embed.filemoon-example.test/e/xyz789": "02b_filemoon_inner_packed.html",
    "https://embed.byse-example.test/e/byse123": "08b_byse_page.html",
}

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--html", help="test one saved raw-HTML file (live fetched page)")
    ap.add_argument("--base", default="https://bingebox24.org/", help="base URL for --html")
    args = ap.parse_args()
    here = Path(__file__).parent / "fixtures"
    load = lambda n: (here / n).read_text()
    byse_fixture = json.loads(load("08_byse_api_fixture.json"))
    if args.html:
        html = Path(args.html).read_text(errors="replace")
        def fetch(u):
            if u in FIXTURE_BY_URL: return load(FIXTURE_BY_URL[u])
            if u == args.base: return html
            try:
                import urllib.request
                req = urllib.request.Request(u, headers={"User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/126 Safari/537.36"})
                with urllib.request.urlopen(req, timeout=10) as r: return r.read().decode("utf-8", "replace")
            except Exception as e:
                print(f"  (fetch failed {u}: {e})"); return None
        cases = [(f"file {args.html}", args.base, fetch)]
    else:
        def mkfetch(start_html, start_url):
            def fetch(u):
                if u in FIXTURE_BY_URL: return load(FIXTURE_BY_URL[u])
                return start_html if u == start_url else None
            return fetch
        cases = [
            ("01 static inline .m3u8", "https://watch.example.test/movie", mkfetch(load("01_static_inline.html"), "https://watch.example.test/movie")),
            ("02 filemoon packed (iframe>packed)", "https://watch.example.test/movie-filemoon", mkfetch(load("02a_filemoon_outer.html"), "https://watch.example.test/movie-filemoon")),
            ("03 streamwish packed jwplayer links", "https://embed.streamwish-example.test/e/qwe456", mkfetch(load("03_streamwish_packed.html"), "https://embed.streamwish-example.test/e/qwe456")),
            ("04 voe base64 'hls'", "https://voe-example.test/e/rty678", mkfetch(load("04_voe_obfuscated.html"), "https://voe-example.test/e/rty678")),
            ("05 bingebox-style JS player page", "https://bingebox24.org/watch/movie-dune-part-three-2ysl99rc", mkfetch(load("05_bingebox_style_watch.html"), "https://bingebox24.org/watch/movie-dune-part-three-2ysl99rc")),
            ("06 mp4upload packed player.src", "https://www.mp4upload-example.test/embed-abc123def456.html", mkfetch(load("06_mp4upload_packed.html"), "https://www.mp4upload-example.test/embed-abc123def456.html")),
            ("07 ok.ru data-options", "https://ok.ru/videoembed/123456789", mkfetch(load("07_okru_data_options.html"), "https://ok.ru/videoembed/123456789")),
            ("08 byse shell -> PoW + AES-GCM API", "https://embed.byse-example.test/e/byse123", mkfetch(load("08b_byse_page.html"), "https://embed.byse-example.test/e/byse123")),
        ]
    report = []
    for name, start_url, fetch in cases:
        print(f"\n=== {name} ===")
        streams, stage, trace = nova_chain(start_url, fetch, byse_fixture)
        for line in trace: print(line)
        print(f"  RESULT [{stage}]: {streams if streams else '[]  <-- 0 streams'}")
        report.append({"case": name, "stage": stage, "streams": streams})
    print("\n=== SUMMARY ===")
    for r in report:
        print(f"  {r['case']:<42} -> {r['stage']:<28} streams={len(r['streams'])}")
    Path(__file__).with_name("results.json").write_text(json.dumps(report, indent=2))
    print("\nwrote results.json (stage5-webview is device-only and not counted)")

if __name__ == "__main__":
    main()
