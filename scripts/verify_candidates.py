#!/usr/bin/env python3
"""
Candidate Replacement Server Verifier + VidRock Key Audit (GitHub Actions).

Tests live candidate TMDB-addressable servers to replace the 6 dead ones
(VidSpark, Net27, BingeBox, Vidify, VidKing, CHQ) AND checks whether VidRock's
frontend AES key changed.
"""

from __future__ import annotations

import concurrent.futures
import gzip
import json
import re
import ssl
import time
import urllib.error
import urllib.request
from typing import List, Tuple

UA = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
)
CTX = ssl.create_default_context()
CTX.check_hostname = False
CTX.verify_mode = ssl.CERT_NONE

# Candidate replacements pulled from live late-2026 FMHY / streaming ecosystem
CANDIDATES = [
    ("vidsrc-su", "https://vidsrc.su", "https://vidsrc.su/embed/movie/27205", "https://vidsrc.su/embed/tv/125988/1/1"),
    ("vidsrc-xyz", "https://vidsrc.xyz", "https://vidsrc.xyz/embed/movie/27205", "https://vidsrc.xyz/embed/tv/125988/1/1"),
    ("vidsrc-me", "https://vidsrc.me", "https://vidsrc.me/embed/movie/27205", "https://vidsrc.me/embed/tv/125988/1/1"),
    ("vidsrc-to", "https://vidsrc.to", "https://vidsrc.to/embed/movie/27205", "https://vidsrc.to/embed/tv/125988/1/1"),
    ("vidsrc-in", "https://vidsrc.in", "https://vidsrc.in/embed/movie/27205", "https://vidsrc.in/embed/tv/125988/1/1"),
    ("embed-su", "https://embed.su", "https://embed.su/embed/movie/27205", "https://embed.su/embed/tv/125988/1/1"),
    ("autoembed", "https://player.autoembed.cc", "https://player.autoembed.cc/embed/movie/27205", "https://player.autoembed.cc/embed/tv/125988/1/1"),
    ("videasy", "https://player.videasy.net", "https://player.videasy.net/movie/27205", "https://player.videasy.net/tv/125988/1/1"),
    ("vidfast", "https://vidfast.pro", "https://vidfast.pro/movie/27205", "https://vidfast.pro/tv/125988/1/1"),
    ("smashystream", "https://player.smashy.stream", "https://player.smashy.stream/movie/27205", "https://player.smashy.stream/tv/125988?s=1&e=1"),
    ("moviesapi", "https://moviesapi.club", "https://moviesapi.club/movie/27205", "https://moviesapi.club/tv/125988-1-1"),
    ("moviesapi-to", "https://moviesapi.to", "https://moviesapi.to/movie/27205", "https://moviesapi.to/tv/125988-1-1"),
    ("embedmaster", "https://embedmaster.link", "https://embedmaster.link/movie/27205", "https://embedmaster.link/tv/125988/1/1"),
    ("warezcdn", "https://embed.warezcdn.link", "https://embed.warezcdn.link/filme/tt1375666", "https://embed.warezcdn.link/serie/tt14688458/1/1"),
    ("111flix", "https://111flix.net", "https://111flix.net/watch/movie/27205", "https://111flix.net/watch/tv/125988/1/1"),
    ("arrowtv", "https://arrowtv.net", "https://arrowtv.net/watch/movie/27205", "https://arrowtv.net/watch/tv/125988/1/1"),
    ("afterdusk", "https://afterdusk.app", "https://afterdusk.app/embed/movie/27205", "https://afterdusk.app/embed/tv/125988/1/1"),
    ("cineby", "https://www.cineby.app", "https://www.cineby.app/movie/27205", "https://www.cineby.app/tv/125988/1/1"),
    ("7movies", "https://7movies.mn", "https://7movies.mn/watch/movie/27205", "https://7movies.mn/watch/tv/125988/1/1"),
    ("xprime", "https://xprime.tv", "https://xprime.tv/watch/27205", "https://xprime.tv/watch/125988?s=1&e=1"),
]


def fetch(url: str, referer: str = "", timeout: int = 8) -> Tuple[int, str, str, int]:
    hdr = {"User-Agent": UA, "Accept": "text/html,application/json,*/*;q=0.8", "Accept-Encoding": "gzip, identity"}
    if referer:
        hdr["Referer"] = referer
    t0 = time.monotonic()
    try:
        req = urllib.request.Request(url, headers=hdr)
        with urllib.request.urlopen(req, timeout=timeout, context=CTX) as r:
            raw = r.read(200_000)
            if r.headers.get("Content-Encoding", "").lower() == "gzip":
                try:
                    raw = gzip.decompress(raw)
                except Exception:
                    pass
            return r.status, r.geturl(), raw.decode("utf-8", "ignore"), int((time.monotonic() - t0) * 1000)
    except urllib.error.HTTPError as e:
        return e.code, url, "", int((time.monotonic() - t0) * 1000)
    except Exception as e:
        return 0, url, f"{type(e).__name__}: {str(e)[:70]}", int((time.monotonic() - t0) * 1000)


def check_one(item):
    cid, home, mov, tv = item
    ms, mf, mb, mms = fetch(mov, home + "/")
    ts, tf, tb, tms = fetch(tv, home + "/")
    cf = any(k in (mb + tb).lower() for k in ("just a moment", "turnstile", "challenges.cloudflare.com", "ddos-guard"))
    media = re.findall(r'https?://[^\s"\'<>\\]+\.(?:m3u8|mp4)', (mb + tb).replace("\\/", "/"))
    iframes = re.findall(r'<iframe[^>]+src=["\']([^"\']+)["\']', mb, re.I)
    return {
        "id": cid,
        "home": home,
        "movie_url": mov,
        "tv_url": tv,
        "movie_status": ms,
        "movie_ms": mms,
        "movie_bytes": len(mb),
        "tv_status": ts,
        "tv_ms": tms,
        "tv_bytes": len(tb),
        "cf_wall": cf,
        "media_count": len(media),
        "iframes": iframes[:2],
        "ok": (ms == 200 and ts == 200 and not cf and len(mb) > 200),
    }


def main() -> int:
    rows = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=16) as pool:
        for res in pool.map(check_one, CANDIDATES):
            rows.append(res)
            print(f"{res['id']:14} | mov={res['movie_status']:3}/{res['movie_bytes']:7}b/{res['movie_ms']:4}ms | tv={res['tv_status']:3}/{res['tv_bytes']:7}b | cf={res['cf_wall']} | ok={res['ok']}")

    # Quick VidRock key audit: check if 64-hex key exists in VidRock homepage/JS chunks
    vr_status, _, vr_body, _ = fetch("https://vidrock.net/movie/27205", "https://vidrock.net/")
    hex_keys = sorted(set(re.findall(r'\b[0-9a-f]{64}\b', vr_body.lower())))
    js_paths = re.findall(r'src=["\']([^"\']*\.js[^"\']*)["\']', vr_body)
    key_match = "7f3e9c2a8b5d1f4e6a9c3b7d2e5f8a1c4b6d9e2f5a8c1b4d7e9f2a5c8b1d4e7f" in vr_body.lower()
    for jp in js_paths[:5]:
        u = jp if jp.startswith("http") else ("https://vidrock.net" + (jp if jp.startswith("/") else "/" + jp))
        sc, _, jb, _ = fetch(u, "https://vidrock.net/")
        if sc == 200:
            if "7f3e9c2a8b5d1f4e6a9c3b7d2e5f8a1c4b6d9e2f5a8c1b4d7e9f2a5c8b1d4e7f" in jb.lower():
                key_match = True
            hex_keys.extend(re.findall(r'\b[0-9a-f]{64}\b', jb.lower()))
    hex_keys = sorted(set(hex_keys))[:5]

    import os
    os.makedirs("artifacts/servers-lab", exist_ok=True)
    with open("artifacts/servers-lab/candidates-report.json", "w") as f:
        json.dump({"candidates": rows, "vidrock_key_in_js": key_match, "vidrock_hex_samples": hex_keys}, f, indent=2)
    lines = [
        "# Replacement Candidate Verification Report",
        "",
        f"- **VidRock shipped key match in JS**: `{key_match}` (hex64 samples: `{len(hex_keys)}`)",
        "",
        "| Candidate | Movie | TV | CF | Iframes | Verified |",
        "|---|---|---|---|---|---|",
    ]
    for r in rows:
        lines.append(f"| `{r['id']}` (`{r['home']}`) | {r['movie_status']} ({r['movie_bytes']}b/{r['movie_ms']}ms) | {r['tv_status']} ({r['tv_bytes']}b) | {r['cf_wall']} | {', '.join(r['iframes'])[:36] or '-'} | **{'YES' if r['ok'] else 'no'}** |")
    with open("artifacts/servers-lab/candidates-report.md", "w") as f:
        f.write("\n".join(lines) + "\n")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
