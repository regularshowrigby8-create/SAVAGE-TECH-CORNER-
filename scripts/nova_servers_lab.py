#!/usr/bin/env python3
"""
Nova Installed Servers Live Lab — probes ALL 36 servers in NativeServers.ALL
against 4 real titles (Movie, Popular TV, Obscure Telenovela, Anime) on
GitHub Actions and reports what TRULY happens at each step when Nova opens a title.

Writes:
  - artifacts/servers-lab/servers-report.md
  - artifacts/servers-lab/servers-results.json
"""

from __future__ import annotations

import concurrent.futures
import gzip
import json
import os
import re
import socket
import ssl
import time
import urllib.error
import urllib.parse
import urllib.request
from collections import Counter
from dataclasses import asdict, dataclass, field
from typing import Callable, Dict, List, Tuple

BROWSER_UA = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
)
SSL_CTX = ssl.create_default_context()
SSL_CTX.check_hostname = False
SSL_CTX.verify_mode = ssl.CERT_NONE

CF_MARKERS = (
    "just a moment...",
    "cf-browser-verification",
    "challenges.cloudflare.com",
    "attention required! | cloudflare",
    "ddos-guard",
    "turnstile",
    "checking your browser",
)

M3U8_RE = re.compile(r'https?://[^\s"\'<>\\]+\.(?:m3u8|mpd|mp4|webm|mkv)(?:\?[^\s"\'<>\\]*)?', re.I)
IFRAME_RE = re.compile(r'<iframe\b[^>]*(?:src|data-src)\s*=\s*["\']([^"\']+)["\']', re.I)
RCP_RE = re.compile(r'(?:/rcp/|/prorcp/|data-hash=["\']([^"\']+)["\']|data-id=["\']([^"\']+)["\'])', re.I)
TITLE_RE = re.compile(r'<title[^>]*>(.*?)</title>', re.I | re.S)


@dataclass
class TitleCase:
    key: str
    label: str
    tmdb_id: int
    imdb_id: str
    is_series: bool
    season: int = 1
    episode: int = 1


TITLES: List[TitleCase] = [
    TitleCase("inception", "Inception (2010 Movie)", 27205, "tt1375666", False),
    TitleCase("silo", "Silo S1E1 (Popular TV)", 125988, "tt14688458", True, 1, 1),
    TitleCase("lola", "Lola Volcán S1E1 (Telenovela)", 35281, "tt1929755", True, 1, 1),
    TitleCase("rezero", "Re:Zero S1E1 (Anime)", 65942, "tt5607616", True, 1, 1),
]


@dataclass
class ServerSpec:
    id: str
    name: str
    family: str
    tier: str
    delivery: str
    home_url: str
    build_url: Callable[[TitleCase], str]


def _q(val: str) -> str:
    return urllib.parse.quote(val, safe="")


def _vidzee_specs() -> List[ServerSpec]:
    # Mirrors VidzeeExtractor.ENGLISH_SERVERS in Nova
    backends = [
        ("vidzee-dcloud", "Vidzee (dcloud)", "dcloud"),
        ("vidzee-tik", "Vidzee (tik)", "tik"),
        ("vidzee-v6-en", "Vidzee (v6 EN)", "v6:English"),
        ("vidzee-v4-en", "Vidzee (v4 EN)", "v4:English"),
    ]
    out = []
    for sid, name, srv in backends:
        enc = _q(srv)
        out.append(
            ServerSpec(
                sid, name, "vidzee", "A", "JSON_LINKS", "https://player.vidzee.wtf",
                lambda t, e=enc: (
                    f"https://core.vidzee.wtf/streams/tv/{t.tmdb_id}/{t.season}/{t.episode}?s={e}&e=0"
                    if t.is_series else
                    f"https://core.vidzee.wtf/streams/movie/{t.tmdb_id}?s={e}&e=0"
                ),
            )
        )
    return out


# Exact mirror of NativeServers.ALL in Nova (36 providers)
SERVERS: List[ServerSpec] = [
    ServerSpec("vixsrc", "VixSrc", "vixsrc", "S", "JSON_LINKS", "https://vixsrc.to",
               lambda t: f"https://vixsrc.to/api/tv/{t.tmdb_id}/{t.season}/{t.episode}" if t.is_series else f"https://vixsrc.to/api/movie/{t.tmdb_id}"),
    ServerSpec("vidlink", "VidLink", "vidlink", "S", "ENCRYPTED_JSON", "https://vidlink.pro",
               lambda t: f"https://vidlink.pro/tv/{t.tmdb_id}/{t.season}/{t.episode}" if t.is_series else f"https://vidlink.pro/movie/{t.tmdb_id}"),
    ServerSpec("vidspark", "VidSpark", "vidspark", "A", "JSON_LINKS", "https://vidspark.to",
               lambda t: f"https://vidspark.to/api/vidora/v1/tv/{t.tmdb_id}/{t.season}/{t.episode}" if t.is_series else f"https://vidspark.to/api/vidora/v1/movie/{t.tmdb_id}"),
    ServerSpec("vidrock", "VidRock", "vidrock", "S", "JSON_LINKS", "https://vidrock.net",
               lambda t: f"https://vidrock.net/api/tv/{t.tmdb_id}/{t.season}/{t.episode}" if t.is_series else f"https://vidrock.net/api/movie/{t.tmdb_id}"),
] + _vidzee_specs() + [
    ServerSpec("chq", "CHQ", "chq", "A", "JSON_LINKS", "https://chq-api.ddns.me",
               lambda t: f"https://chq-api.ddns.me/api/streams/{t.tmdb_id}/{t.season}/{t.episode}" if t.is_series else f"https://chq-api.ddns.me/api/streams/{t.tmdb_id}"),
    ServerSpec("2embed-online", "2Embed", "2embed", "A", "JSON_LINKS", "https://www.2embed.online",
               lambda t: f"https://www.2embed.online/embed/tv/{t.tmdb_id}/{t.season}/{t.episode}" if t.is_series else f"https://www.2embed.online/embed/movie/{t.tmdb_id}"),
    ServerSpec("net27", "Net27", "net27", "A", "JSON_LINKS", "https://net27.cc",
               lambda t: f"https://net27.cc/api/embed-tmdb/{t.tmdb_id}?type=tv&s={t.season}&e={t.episode}" if t.is_series else f"https://net27.cc/api/embed-tmdb/{t.tmdb_id}"),
    ServerSpec("multiembed", "MultiEmbed", "superembed", "A", "JSON_LINKS", "https://getsuperembed.link",
               lambda t: f"https://getsuperembed.link/?video_id={t.tmdb_id}&tmdb=1&s={t.season}&e={t.episode}" if t.is_series else f"https://getsuperembed.link/?video_id={t.tmdb_id}&tmdb=1"),
    ServerSpec("bingebox", "BingeBox", "bingebox", "S", "EMBED_ONLY", "https://bingebox.bz",
               lambda t: f"https://bingebox.bz/embed/tv/{t.tmdb_id}/{t.season}/{t.episode}" if t.is_series else f"https://bingebox.bz/embed/movie/{t.tmdb_id}"),
    ServerSpec("vidsrc-cc", "VidSrc.cc", "vidsrc", "A", "EMBED_ONLY", "https://vidsrc.cc",
               lambda t: f"https://vidsrc.cc/v2/embed/tv/{t.tmdb_id}/{t.season}/{t.episode}" if t.is_series else f"https://vidsrc.cc/v2/embed/movie/{t.tmdb_id}"),
    ServerSpec("vidrock-ru", "VidRock RU", "vidrock", "B", "EMBED_ONLY", "https://vidrock.ru",
               lambda t: f"https://vidrock.ru/tv/{t.tmdb_id}/{t.season}/{t.episode}" if t.is_series else f"https://vidrock.ru/movie/{t.tmdb_id}"),
    ServerSpec("vidjoy", "VidJoy", "vidjoy", "C", "EMBED_ONLY", "https://vidjoy.pro",
               lambda t: f"https://vidjoy.pro/embed/tv/{t.tmdb_id}/{t.season}/{t.episode}" if t.is_series else f"https://vidjoy.pro/embed/movie/{t.tmdb_id}"),
    ServerSpec("vidify", "Vidify", "vidify", "C", "EMBED_ONLY", "https://vidify.top",
               lambda t: f"https://vidify.top/embed/tv/{t.tmdb_id}/{t.season}/{t.episode}" if t.is_series else f"https://vidify.top/embed/movie/{t.tmdb_id}"),
    ServerSpec("123embed", "123Embed", "123embed", "C", "EMBED_ONLY", "https://play.123embed.net",
               lambda t: f"https://play.123embed.net/tv/{t.tmdb_id}/{t.season}/{t.episode}" if t.is_series else f"https://play.123embed.net/movie/{t.tmdb_id}"),
    ServerSpec("anyembed", "AnyEmbed", "anyembed", "C", "EMBED_ONLY", "https://anyembed.xyz",
               lambda t: f"https://anyembed.xyz/embed/tv/{t.tmdb_id}/{t.season}/{t.episode}" if t.is_series else f"https://anyembed.xyz/embed/movie/{t.tmdb_id}"),
    ServerSpec("nontongo", "Nontongo", "nontongo", "C", "EMBED_ONLY", "https://nontongo.win",
               lambda t: f"https://nontongo.win/embed/tv/{t.tmdb_id}/{t.season}/{t.episode}" if t.is_series else f"https://nontongo.win/embed/movie/{t.tmdb_id}"),
    ServerSpec("godriveplayer", "GoDrive", "godrive", "C", "EMBED_ONLY", "https://godriveplayer.com",
               lambda t: f"https://godriveplayer.com/player.php?tmdb={t.tmdb_id}&s={t.season}&e={t.episode}" if t.is_series else f"https://godriveplayer.com/player.php?tmdb={t.tmdb_id}"),
    ServerSpec("vidsrc-rip", "VidSrc.rip", "vidsrc", "C", "EMBED_ONLY", "https://vidsrc.rip",
               lambda t: f"https://vidsrc.rip/embed/tv/{t.tmdb_id}/{t.season}/{t.episode}" if t.is_series else f"https://vidsrc.rip/embed/movie/{t.tmdb_id}"),
    ServerSpec("vidsrc-net-path", "VidSrc.net", "vidsrc", "B", "EMBED_ONLY", "https://vidsrc.net",
               lambda t: f"https://vidsrc.net/embed/tv/{t.tmdb_id}/{t.season}/{t.episode}" if t.is_series else f"https://vidsrc.net/embed/movie/{t.tmdb_id}"),
    ServerSpec("vidsrc-sh", "VidSrc.sh", "vidsrc", "B", "EMBED_ONLY", "https://vidsrc.sh",
               lambda t: f"https://vidsrc.sh/embed/tv/{t.tmdb_id}/{t.season}/{t.episode}" if t.is_series else f"https://vidsrc.sh/embed/movie/{t.tmdb_id}"),
    ServerSpec("vidsrc-pm", "VidSrc.pm", "vidsrc", "B", "EMBED_ONLY", "https://vidsrc.pm",
               lambda t: f"https://vidsrc.pm/embed/tv/{t.tmdb_id}/{t.season}/{t.episode}" if t.is_series else f"https://vidsrc.pm/embed/movie/{t.tmdb_id}"),
    ServerSpec("vsembed", "VsEmbed", "vsembed", "B", "EMBED_ONLY", "https://vsembed.ru",
               lambda t: f"https://vsembed.ru/embed/tv/{t.tmdb_id}/{t.season}/{t.episode}" if t.is_series else f"https://vsembed.ru/embed/movie/{t.tmdb_id}"),
    ServerSpec("vidnest-fun", "VidNest", "vidnest", "B", "EMBED_ONLY", "https://vidnest.fun",
               lambda t: f"https://vidnest.fun/tv/{t.tmdb_id}/{t.season}/{t.episode}" if t.is_series else f"https://vidnest.fun/movie/{t.tmdb_id}"),
    ServerSpec("pstream", "PStream", "pstream", "B", "EMBED_ONLY", "https://iframe.pstream.org",
               lambda t: f"https://iframe.pstream.org/embed/tmdb-tv-{t.tmdb_id}/{t.season}/{t.episode}" if t.is_series else f"https://iframe.pstream.org/embed/tmdb-movie-{t.tmdb_id}"),
    ServerSpec("vidking", "VidKing", "vidking", "B", "EMBED_ONLY", "https://www.vidking.net",
               lambda t: f"https://www.vidking.net/embed/tv/{t.tmdb_id}/{t.season}/{t.episode}" if t.is_series else f"https://www.vidking.net/embed/movie/{t.tmdb_id}"),
    ServerSpec("cinemaos", "CinemaOS", "cinemaos", "B", "EMBED_ONLY", "https://cinemaos.live",
               lambda t: f"https://cinemaos.live/watch/tv/{t.tmdb_id}/{t.season}/{t.episode}" if t.is_series else f"https://cinemaos.live/watch/movie/{t.tmdb_id}"),
    ServerSpec("rivestream", "RiveStream", "rivestream", "B", "EMBED_ONLY", "https://www.rivestream.app",
               lambda t: f"https://www.rivestream.app/embed?type=tv&id={t.tmdb_id}&season={t.season}&episode={t.episode}" if t.is_series else f"https://www.rivestream.app/embed?type=movie&id={t.tmdb_id}"),
    ServerSpec("flixer", "Flixer", "flixer", "B", "EMBED_ONLY", "https://flixer.gd",
               lambda t: f"https://flixer.gd/watch/tv/{t.tmdb_id}/{t.season}/{t.episode}" if t.is_series else f"https://flixer.gd/watch/movie/{t.tmdb_id}"),
    ServerSpec("catflix", "Catflix", "catflix", "B", "EMBED_ONLY", "https://catflix.mov",
               lambda t: f"https://catflix.mov/tv/{t.tmdb_id}/{t.season}/{t.episode}" if t.is_series else f"https://catflix.mov/movie/{t.tmdb_id}"),
    ServerSpec("mapple", "Mapple", "mapple", "B", "EMBED_ONLY", "https://mapple.fun",
               lambda t: f"https://mapple.fun/watch/tv/{t.tmdb_id}-{t.season}-{t.episode}" if t.is_series else f"https://mapple.fun/watch/movie/{t.tmdb_id}"),
    ServerSpec("vidbox", "VidBox", "vidbox", "B", "EMBED_ONLY", "https://vidbox.wtf",
               lambda t: f"https://vidbox.wtf/tv/{t.tmdb_id}/{t.season}/{t.episode}" if t.is_series else f"https://vidbox.wtf/movie/{t.tmdb_id}"),
    ServerSpec("111movies", "111movies", "111movies", "B", "EMBED_ONLY", "https://111movies.com",
               lambda t: f"https://111movies.com/tv/{t.tmdb_id}/{t.season}/{t.episode}" if t.is_series else f"https://111movies.com/movie/{t.tmdb_id}"),
]


@dataclass
class ProbeCell:
    server_id: str
    server_name: str
    tier: str
    delivery: str
    title_key: str
    request_url: str
    final_url: str = ""
    http_status: int = 0
    content_type: str = ""
    latency_ms: int = 0
    body_bytes: int = 0
    outcome: str = ""
    detail: str = ""
    body_snippet: str = ""
    direct_media: List[str] = field(default_factory=list)
    iframe_urls: List[str] = field(default_factory=list)


def fetch(url: str, referer: str = "", timeout: int = 10) -> Tuple[int, str, str, str, int, str]:
    headers = {
        "User-Agent": BROWSER_UA,
        "Accept": "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8",
        "Accept-Language": "en-US,en;q=0.9",
        "Accept-Encoding": "gzip, identity",
        "Connection": "close",
    }
    if referer:
        headers["Referer"] = referer
        p = urllib.parse.urlparse(referer)
        if p.scheme and p.netloc:
            headers["Origin"] = f"{p.scheme}://{p.netloc}"
    req = urllib.request.Request(url, headers=headers, method="GET")
    t0 = time.monotonic()
    try:
        with urllib.request.urlopen(req, timeout=timeout, context=SSL_CTX) as resp:
            raw = resp.read(300_000)
            if resp.headers.get("Content-Encoding", "").lower() == "gzip":
                try:
                    raw = gzip.decompress(raw)
                except Exception:
                    pass
            ct = resp.headers.get("Content-Type", "")
            return resp.status, resp.geturl(), ct, raw.decode("utf-8", "ignore"), int((time.monotonic() - t0) * 1000), ""
    except urllib.error.HTTPError as e:
        raw = b""
        try:
            raw = e.read(60_000)
        except Exception:
            pass
        ct = e.headers.get("Content-Type", "") if e.headers else ""
        return e.code, getattr(e, "url", url) or url, ct, raw.decode("utf-8", "ignore"), int((time.monotonic() - t0) * 1000), f"HTTP {e.code}"
    except (socket.timeout, TimeoutError):
        return 0, url, "", "", int((time.monotonic() - t0) * 1000), "TIMEOUT"
    except Exception as e:
        msg = f"{type(e).__name__}: {str(e)[:90]}"
        return 0, url, "", "", int((time.monotonic() - t0) * 1000), msg


def classify_response(spec: ServerSpec, status: int, final_url: str, ct: str, body: str, err: str) -> Tuple[str, str, List[str], List[str]]:
    if status == 0:
        if any(k in err.lower() for k in ("name or service not known", "nodename", "getaddrinfo", "temporary failure in name")):
            return "DNS_DEAD", err, [], []
        if "timeout" in err.lower():
            return "TIMEOUT", err, [], []
        if "ssl" in err.lower() or "tls" in err.lower():
            return "TLS_ERROR", err, [], []
        return "CONN_ERROR", err, [], []

    low = body.lower()
    if any(m in low for m in CF_MARKERS):
        return "CF_CHALLENGE", f"HTTP {status} bot challenge ({len(body)}b)", [], []
    if status == 404:
        return "HTTP_404_ABSENT", f"404 ({body[:60].strip().replace(chr(10),' ')})", [], []
    if status == 403:
        return "HTTP_403_BLOCKED", f"403 ({len(body)}b)", [], []
    if status == 429:
        return "HTTP_429_RATELIMIT", f"429", [], []
    if status in (502, 503, 504, 520, 521, 522, 523, 524):
        return f"ORIGIN_{status}", f"Server/CF error {status}", [], []
    if status >= 400:
        return f"HTTP_{status}", f"{status} ({len(body)}b)", [], []

    norm = body.replace("\\/", "/")
    media = list(dict.fromkeys(M3U8_RE.findall(norm)))[:5]
    iframes = []
    for raw in IFRAME_RE.findall(body):
        u = raw.strip()
        if u.startswith("//"):
            u = "https:" + u
        if u and not u.startswith(("about:", "javascript:")):
            iframes.append(u)
    iframes = list(dict.fromkeys(iframes))[:5]

    if media:
        return "DIRECT_MEDIA_OK", f"{len(media)} stream URL(s) in response", media, iframes

    st = body.lstrip()
    if "json" in ct.lower() or st.startswith(("{", "[")):
        try:
            obj = json.loads(body)
            keys = list(obj.keys())[:8] if isinstance(obj, dict) else [f"list[{len(obj)}]"]
            if isinstance(obj, dict) and any(k in obj for k in ("error", "message")) and not any(k in obj for k in ("url", "src", "streams", "sources", "data", "result")):
                return "JSON_ERROR_OR_EMPTY", f"keys={keys} val={str(obj)[:80]}", [], []
            if obj in ({}, [], None):
                return "JSON_EMPTY", f"empty JSON ({body[:40]})", [], []
            if "encrypted" in low or "cipher" in low or (isinstance(obj, dict) and "src" in obj):
                return "JSON_DATA_OK", f"keys={keys} ({len(body)}b)", [], []
            return "JSON_UNKNOWN_SCHEMA", f"keys={keys} ({len(body)}b)", [], []
        except Exception:
            return "JSON_PARSE_FAIL", f"len={len(body)}b", [], []

    # Detect RCP/ProRCP embed chain (vidsrc / vsembed)
    if "/rcp/" in low or "/prorcp/" in low or "data-hash=" in low:
        return "RCP_CHAIN_HTML", f"rcp/prorcp shell ({len(body)}b, iframes={len(iframes)})", [], iframes

    if iframes:
        ih = [urllib.parse.urlparse(u).hostname or u[:30] for u in iframes[:3]]
        return "IFRAME_SHELL", f"redirect/iframe -> {', '.join(ih)}", [], iframes

    if "__next_data__" in low or "/_next/" in low or 'id="root"' in low or 'id="app"' in low or "type=\"module\"" in low:
        return "SPA_JS_SHELL", f"JS app ({len(body)}b) — needs WebView sniff", [], []

    if len(body.strip()) < 40:
        return "EMPTY_200", f"only {len(body.strip())}b returned", [], []

    tm = TITLE_RE.search(body)
    title = (tm.group(1).strip()[:50] if tm else "").replace("\n", " ")
    return "HTML_UNKNOWN", f"title='{title}' ({len(body)}b)", [], []


def probe_one(spec: ServerSpec, t: TitleCase) -> ProbeCell:
    url = spec.build_url(t)
    status, final_url, ct, body, ms, err = fetch(url, referer=spec.home_url + "/", timeout=10)
    outcome, detail, media, iframes = classify_response(spec, status, final_url, ct, body, err)
    snippet = re.sub(r'\s+', ' ', body[:160]).strip() if body else err
    return ProbeCell(
        server_id=spec.id,
        server_name=spec.name,
        tier=spec.tier,
        delivery=spec.delivery,
        title_key=t.key,
        request_url=url,
        final_url=final_url,
        http_status=status,
        content_type=ct.split(";")[0][:30],
        latency_ms=ms,
        body_bytes=len(body),
        outcome=outcome,
        detail=detail,
        body_snippet=snippet,
        direct_media=media,
        iframe_urls=iframes,
    )


def main() -> int:
    os.makedirs("artifacts/servers-lab", exist_ok=True)
    jobs = [(s, t) for s in SERVERS for t in TITLES]
    print(f"Probing {len(SERVERS)} installed Nova servers × {len(TITLES)} titles = {len(jobs)} live requests...", flush=True)

    cells: List[ProbeCell] = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=24) as pool:
        futs = [pool.submit(probe_one, s, t) for s, t in jobs]
        done = 0
        for f in concurrent.futures.as_completed(futs):
            done += 1
            c = f.result()
            cells.append(c)
            if done % 24 == 0 or done == len(jobs):
                print(f"[{done}/{len(jobs)}] {c.server_name} / {c.title_key}: {c.http_status} -> {c.outcome}", flush=True)

    # Sort in Nova's NativeServers.ALL order
    s_order = {s.id: i for i, s in enumerate(SERVERS)}
    t_order = {t.key: i for i, t in enumerate(TITLES)}
    cells.sort(key=lambda c: (s_order.get(c.server_id, 999), t_order.get(c.title_key, 99)))

    # Save full JSON
    with open("artifacts/servers-lab/servers-results.json", "w", encoding="utf-8") as f:
        json.dump(
            {
                "generated_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
                "server_count": len(SERVERS),
                "titles": [asdict(t) for t in TITLES],
                "results": [asdict(c) for c in cells],
            },
            f,
            indent=2,
        )

    # Build human-readable Markdown report
    by_server: Dict[str, Dict[str, ProbeCell]] = {}
    for c in cells:
        by_server.setdefault(c.server_id, {})[c.title_key] = c

    outcome_counts = Counter(c.outcome for c in cells)
    dead_servers = []
    live_media_servers = []
    blocked_servers = []
    for s in SERVERS:
        row = by_server.get(s.id, {})
        outs = [c.outcome for c in row.values()]
        if all(o in ("DNS_DEAD", "TIMEOUT", "CONN_ERROR", "TLS_ERROR") for o in outs):
            dead_servers.append((s, outs[0], row["inception"].detail))
        elif any(o in ("DIRECT_MEDIA_OK", "JSON_DATA_OK", "JSON_UNKNOWN_SCHEMA") for o in outs):
            live_media_servers.append(s.name)
        elif all(o in ("CF_CHALLENGE", "HTTP_403_BLOCKED", "HTTP_429_RATELIMIT") for o in outs):
            blocked_servers.append((s, outs[0]))

    lines = [
        "# Nova Installed Servers Live Probe Report (All 36 Servers)",
        "",
        f"- **Generated**: {time.strftime('%Y-%m-%d %H:%M UTC', time.gmtime())}",
        f"- **Servers tested**: **{len(SERVERS)}** (exact mirror of `NativeServers.ALL`)",
        f"- **Titles tested**: Inception (2010 Movie, `tmdb=27205`), Silo S1E1 (`tmdb=125988`), Lola Volcán S1E1 (`tmdb=35281`), Re:Zero S1E1 (`tmdb=65942`)",
        f"- **Total probes**: **{len(cells)}**",
        "",
        "## Headline Findings",
        f"- **Direct media / live JSON responders**: **{len(live_media_servers)}** ({', '.join(live_media_servers) or 'none'})",
        f"- **Completely unreachable (DNS/timeout/TLS)**: **{len(dead_servers)}**",
        f"- **Hard bot-walled / 403 / 429 on all 4 titles**: **{len(blocked_servers)}**",
        "",
        "## Outcome Breakdown (across all 144 probes)",
        "| Outcome | Count | % |",
        "|---|---:|---:|",
    ]
    for k, v in outcome_counts.most_common():
        lines.append(f"| `{k}` | {v} | {v * 100.0 / len(cells):.1f}% |")

    lines += [
        "",
        "## Per-Server Matrix (what TRULY happens on each title)",
        "| # | Server | Tier | Inception (Movie) | Silo S1E1 (TV) | Lola Volcán S1E1 | Re:Zero S1E1 (Anime) |",
        "|---:|---|---|---|---|---|---|",
    ]
    for idx, s in enumerate(SERVERS, 1):
        row = by_server.get(s.id, {})
        def fmt(k: str) -> str:
            c = row.get(k)
            if not c:
                return "-"
            return f"`{c.outcome}` ({c.http_status}/{c.latency_ms}ms)"
        lines.append(f"| {idx} | **{s.name}** | {s.tier} | {fmt('inception')} | {fmt('silo')} | {fmt('lola')} | {fmt('rezero')} |")

    lines += ["", "## Exact Response Diagnostics (Silo S1E1 & Lola Volcán S1E1)"]
    for s in SERVERS:
        silo = by_server[s.id]["silo"]
        lola = by_server[s.id]["lola"]
        inc = by_server[s.id]["inception"]
        lines.append(f"- **{s.name}** (`{s.id}`): Inception=`{inc.outcome}` ({inc.detail}) | Silo=`{silo.outcome}` ({silo.detail}) | Lola=`{lola.outcome}` ({lola.detail})")
        if silo.iframe_urls:
            lines.append(f"  - Silo iframe(s): `{', '.join(silo.iframe_urls[:3])}`")
        if silo.direct_media:
            lines.append(f"  - Silo media: `{silo.direct_media[0][:100]}`")
        if silo.outcome in ("JSON_DATA_OK", "JSON_UNKNOWN_SCHEMA", "JSON_ERROR_OR_EMPTY") and silo.body_snippet:
            lines.append(f"  - Silo sample: `{silo.body_snippet[:130]}`")

    with open("artifacts/servers-lab/servers-report.md", "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")
    print("Wrote artifacts/servers-lab/servers-report.md and servers-results.json", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
