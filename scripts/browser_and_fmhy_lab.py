#!/usr/bin/env python3
"""
Phase A: Real Headless Chromium (Playwright) sniff lab on Nova's key servers +
         user sites (`wlext.is`, `anisuge.tv`) — captures REAL `.m3u8`/`.mpd`/`.mp4`,
         API JSON payloads, iframe chains, and CF/Turnstile blocks!

Phase B: Full FMHY Streaming Guide probe (ALL sites in `docs/video.md`, up to 400)
         using Nova's exact `UniversalWebsiteEngine` + `UniversalProbingEngine`
         pipeline, WITH real-vs-catch-all-shell SPA diff detection!

Writes:
  - artifacts/browser-lab/report.md
  - artifacts/browser-lab/results.json
"""

from __future__ import annotations

import concurrent.futures
import gzip
import hashlib
import html
import json
import os
import re
import ssl
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from collections import Counter
from typing import Dict, List, Tuple

FMHY_URLS = [
    "https://raw.githubusercontent.com/fmhy/edit/main/docs/video.md",
    "https://raw.githubusercontent.com/fmhy/edit/refs/heads/main/docs/video.md",
]
UA = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
)
CTX = ssl.create_default_context()
CTX.check_hostname = False
CTX.verify_mode = ssl.CERT_NONE

MEDIA_EXT_RE = re.compile(r'\.(?:m3u8|mpd|mp4|webm)(?:[?#]|$)', re.I)
AD_NOISE_RE = re.compile(r'(doubleclick|googlesyndication|adsterra|popads|analytics|googletagmanager|recaptcha|favicon|\.png|\.jpg|\.webp|\.gif|\.css|\.woff)', re.I)
CF_MARKERS = ("just a moment...", "cf-browser-verification", "challenges.cloudflare.com", "turnstile", "ddos-guard")
SKIP_HOSTS = (
    "discord.gg", "discord.com", "t.me", "telegram.", "github.com", "gitlab.com",
    "reddit.com", "rentry.", "twitter.com", "x.com", "bsky.app", "youtube.com",
    "wikipedia.org", "fmhy.net", "ko-fi.com", "patreon.com", "imgur.com",
    "imdb.com", "themoviedb.org", "trakt.tv", "simkl.com", "anilist.co",
    "myanimelist.net", "letterboxd.com", "justwatch.com", "plex.tv",
    "jellyfin.org", "stremio.com", "kodi.tv", "videolan.org", "google.com",
    "mozilla.org", "greasyfork.org",
)
SKIP_SECTION_RE = re.compile(
    r'torrent|download|live tv|sports|documentar|educational|tracking|calendar|subtitl|browser|extension|script|app|android|ios|desktop|player|media server|tool|irc|usenet|podcast|radio',
    re.I,
)

# Real browser sniff targets (Inception tmdb=27205 / Silo S1E1 tmdb=125988 + user sites)
BROWSER_TARGETS = [
    ("vidrock-movie", "VidRock (Movie)", "https://vidrock.net/movie/27205"),
    ("vidrock-tv", "VidRock (Silo S1E1)", "https://vidrock.net/tv/125988/1/1"),
    ("vixsrc-movie", "VixSrc (Movie)", "https://vixsrc.to/movie/27205"),
    ("vidlink-movie", "VidLink (Movie)", "https://vidlink.pro/movie/27205"),
    ("111flix-movie", "111Flix (Movie)", "https://111flix.net/watch/movie/27205"),
    ("vidqueen-movie", "VidQueen (Movie)", "https://player.vidqueen.st/embed/movie/27205"),
    ("vidfast-movie", "VidFast (Movie)", "https://vidfast.pro/movie/27205"),
    ("xprime-movie", "XPrime (Movie)", "https://xprime.tv/watch/27205"),
    ("afterdusk-movie", "Afterdusk (Movie)", "https://afterdusk.app/embed/movie/27205"),
    ("embedsu-movie", "Embed.su (Movie)", "https://embed.su/embed/movie/27205"),
    ("vidsrc-me-movie", "VidSrc.me (Movie)", "https://vidsrc.me/embed/movie/27205"),
    ("vidsrc-su-movie", "VidSrc.su (Movie)", "https://vidsrc.su/embed/movie/27205"),
    ("vidsrc-to-movie", "VidSrc.to (Movie)", "https://vidsrc.to/embed/movie/27205"),
    ("vidsrc-sh-movie", "VidSrc.sh (Movie)", "https://vidsrc.sh/embed/movie/27205"),
    ("vsembed-movie", "VsEmbed (Movie)", "https://vsembed.ru/embed/movie/27205"),
    ("2embed-online", "2Embed.online (Movie)", "https://www.2embed.online/embed/movie/27205"),
    ("flixer-movie", "Flixer (Movie)", "https://flixer.gd/watch/movie/27205"),
    ("mapple-movie", "Mapple (Movie)", "https://mapple.fun/watch/movie/27205"),
    ("catflix-movie", "Catflix (Movie)", "https://catflix.mov/movie/27205"),
    ("vidnest-movie", "VidNest (Movie)", "https://vidnest.fun/movie/27205"),
    ("wlext-lola", "WLEXT (Lola Volcan)", "https://wlext.is/series/mi-corazon-insiste-en-lola-volcan/"),
    ("anisuge-home", "AniSuge (Filter Re:Zero)", "https://anisuge.tv/filter?keyword=Re+Zero"),
]


def host_of(url: str) -> str:
    try:
        return (urllib.parse.urlparse(url).hostname or "").lower().removeprefix("www.")
    except Exception:
        return ""


def run_browser_phase() -> List[Dict]:
    results: List[Dict] = []
    try:
        from playwright.sync_api import sync_playwright
    except Exception as e:
        print(f"WARN: Playwright unavailable: {e}", flush=True)
        return [{"id": "playwright", "name": "Playwright", "status": "UNAVAILABLE", "error": str(e)}]

    print(f"=== PHASE A: Headless Chromium sniffing {len(BROWSER_TARGETS)} live targets ===", flush=True)
    with sync_playwright() as p:
        browser = p.chromium.launch(
            headless=True,
            args=["--no-sandbox", "--disable-dev-shm-usage", "--disable-blink-features=AutomationControlled"],
        )
        for tid, name, url in BROWSER_TARGETS:
            t0 = time.monotonic()
            media_hits: List[str] = []
            api_hits: List[str] = []
            iframes: List[str] = []
            cf_seen = False
            http_status = 0
            err = ""
            vidrock_crypto_hint = ""
            context = None
            try:
                context = browser.new_context(
                    user_agent=UA,
                    viewport={"width": 1280, "height": 720},
                    ignore_https_errors=True,
                )
                page = context.new_page()

                def on_response(resp):
                    nonlocal cf_seen
                    ru = resp.url
                    if AD_NOISE_RE.search(ru):
                        return
                    ct = (resp.headers.get("content-type") or "").lower()
                    if MEDIA_EXT_RE.search(ru) or "mpegurl" in ct or "dash+xml" in ct:
                        if ru not in media_hits and len(media_hits) < 6:
                            media_hits.append(ru)
                    elif ("json" in ct or "/api/" in ru.lower() or "streams" in ru.lower()) and resp.status == 200:
                        if ru not in api_hits and len(api_hits) < 6:
                            api_hits.append(ru)

                page.on("response", on_response)
                resp = page.goto(url, wait_until="domcontentloaded", timeout=18_000)
                if resp:
                    http_status = resp.status
                # Let SPAs hydrate & fire player XHRs
                page.wait_for_timeout(6_500)
                title = (page.title() or "").lower()
                body_text = ""
                try:
                    body_text = (page.content() or "")[:20_000].lower()
                except Exception:
                    pass
                if any(m in title or m in body_text for m in CF_MARKERS):
                    cf_seen = True
                try:
                    for fr in page.frames:
                        fu = fr.url
                        if fu and fu.startswith("http") and fu != url and not AD_NOISE_RE.search(fu):
                            fh = host_of(fu)
                            if fh and fh not in iframes:
                                iframes.append(fh)
                except Exception:
                    pass
                if tid.startswith("vidrock"):
                    vidrock_crypto_hint = f"api_hits={len(api_hits)} media_hits={len(media_hits)}"
            except Exception as e:
                err = f"{type(e).__name__}: {str(e)[:90]}"
            finally:
                if context:
                    try:
                        context.close()
                    except Exception:
                        pass

            ms = int((time.monotonic() - t0) * 1000)
            if media_hits:
                verdict = "PLAYABLE_MEDIA_SNIFFED"
            elif cf_seen:
                verdict = "CF_CHALLENGE"
            elif http_status in (403, 429):
                verdict = f"HTTP_{http_status}"
            elif http_status == 404:
                verdict = "HTTP_404"
            elif api_hits:
                verdict = "API_JSON_ONLY"
            elif iframes:
                verdict = "IFRAME_CHAIN_ONLY"
            elif err:
                verdict = "ERROR"
            else:
                verdict = "NO_MEDIA_DETECTED"

            row = {
                "id": tid,
                "name": name,
                "url": url,
                "http_status": http_status,
                "latency_ms": ms,
                "verdict": verdict,
                "cf_seen": cf_seen,
                "media_count": len(media_hits),
                "media_samples": [u[:120] for u in media_hits[:3]],
                "api_count": len(api_hits),
                "api_samples": [u[:110] for u in api_hits[:3]],
                "iframe_hosts": iframes[:5],
                "note": vidrock_crypto_hint,
                "error": err,
            }
            results.append(row)
            print(f"  [BROWSER] {name:24} | {verdict:22} | http={http_status} media={len(media_hits)} api={len(api_hits)} iframes={len(iframes)} ({ms}ms)", flush=True)
        browser.close()
    return results


def http_get(url: str, referer: str = "", timeout: int = 9) -> Tuple[int, str, str, int, str]:
    headers = {"User-Agent": UA, "Accept": "text/html,application/json,*/*;q=0.8", "Accept-Encoding": "gzip, identity"}
    if referer:
        headers["Referer"] = referer
    t0 = time.monotonic()
    try:
        req = urllib.request.Request(url, headers=headers)
        with urllib.request.urlopen(req, timeout=timeout, context=CTX) as r:
            raw = r.read(350_000)
            if r.headers.get("Content-Encoding", "").lower() == "gzip":
                try:
                    raw = gzip.decompress(raw)
                except Exception:
                    pass
            return r.status, r.geturl(), raw.decode("utf-8", "ignore"), int((time.monotonic() - t0) * 1000), ""
    except urllib.error.HTTPError as e:
        raw = b""
        try:
            raw = e.read(50_000)
        except Exception:
            pass
        return e.code, url, raw.decode("utf-8", "ignore"), int((time.monotonic() - t0) * 1000), f"HTTP {e.code}"
    except Exception as e:
        return 0, url, "", int((time.monotonic() - t0) * 1000), f"{type(e).__name__}: {str(e)[:70]}"


def parse_all_fmhy_sites(md: str, max_sites: int = 400) -> List[Tuple[str, str, str]]:
    seeds = [
        ("WLEXT (User)", "https://wlext.is/", "User"),
        ("AniSuge (User)", "https://anisuge.tv/", "User"),
    ]
    seen = {host_of(u) for _, u, _ in seeds}
    section = "General"
    skip = False
    pat = re.compile(r'\[([^\]]{1,45})\]\((https?://[^)\s]+)\)')
    for line in md.splitlines():
        st = line.strip()
        if st.startswith("#"):
            section = re.sub(r'^#+\s*[▷►⭐🌟🎬📺🍿]?\s*', '', st).strip()
            skip = bool(SKIP_SECTION_RE.search(section))
            continue
        if skip or not st.startswith("*"):
            continue
        for lbl, url in pat.findall(st):
            cl = lbl.strip().strip("*_")
            if cl in ("2", "3", "4", "5", "6", "Status", "Discord", "Telegram", "GitHub", "Backup", "Mirror", "Mirrors", "Rentry", "Proxy", "Extension", "Blog"):
                continue
            h = host_of(url)
            if not h or "." not in h or h in seen or any(sk in h for sk in SKIP_HOSTS):
                continue
            if urllib.parse.urlparse(url).path.lower().endswith((".png", ".jpg", ".zip", ".apk")):
                continue
            seen.add(h)
            seeds.append((cl or h, url, section[:24]))
            if len(seeds) >= max_sites:
                return seeds
    return seeds


def probe_fmhy_site(item: Tuple[str, str, str]) -> Dict:
    name, url, section = item
    st, fin, body, ms, err = http_get(url, timeout=9)
    if st == 0:
        dead_dns = any(k in err.lower() for k in ("name or service not known", "nodename", "getaddrinfo", "name resolution"))
        return {"name": name, "url": url, "section": section, "http": 0, "platform": "UNKNOWN", "outcome": "DNS_DEAD" if dead_dns else "UNREACHABLE", "ms": ms}
    low = body.lower()
    if any(m in low for m in CF_MARKERS):
        return {"name": name, "url": url, "section": section, "http": st, "platform": "BOT_WALL", "outcome": "CF_CHALLENGE", "ms": ms}
    if st in (403, 429, 451, 503):
        return {"name": name, "url": url, "section": section, "http": st, "platform": "BLOCKED", "outcome": f"HTTP_{st}", "ms": ms}
    if st >= 400:
        return {"name": name, "url": url, "section": section, "http": st, "platform": "ERROR", "outcome": f"HTTP_{st}", "ms": ms}

    is_wp = "wp-content/" in low or "wp-json" in low
    is_spa = any(m in low for m in ("__next_data__", "/_next/", "__nuxt__", "__sveltekit", 'id="root"', 'id="app"', 'type="module"'))
    platform = "WORDPRESS" if is_wp else ("SPA_JS" if is_spa else "STATIC_HTML")
    p = urllib.parse.urlparse(fin)
    origin = f"{p.scheme}://{p.netloc}"

    home_hash = hashlib.md5(body[:12000].encode("utf-8", "ignore")).hexdigest()
    # Test real-vs-catch-all-shell SPA route difference!
    if is_spa:
        r_st, _, r_body, _, _ = http_get(f"{origin}/watch/movie/27205", referer=origin + "/", timeout=7)
        if r_st == 200 and r_body:
            r_hash = hashlib.md5(r_body[:12000].encode("utf-8", "ignore")).hexdigest()
            is_real_ssr = (r_hash != home_hash and abs(len(r_body) - len(body)) > 300)
            has_iframe = bool(re.search(r'<iframe[^>]+src=["\']http', r_body, re.I))
            outcome = "SPA_REAL_SSR_EMBED" if has_iframe else ("SPA_REAL_SSR_ROUTE" if is_real_ssr else "SPA_CATCHALL_NEEDS_WEBVIEW")
            return {"name": name, "url": url, "section": section, "http": st, "platform": platform, "outcome": outcome, "ms": ms}
        return {"name": name, "url": url, "section": section, "http": st, "platform": platform, "outcome": "SPA_NO_TMDB_ROUTE", "ms": ms}

    # HTML / WordPress search check (`/?s=` FIRST!)
    q = "Lola Volcan" if "wlext" in url.lower() else ("Re Zero" if "anime" in section.lower() else "Inception")
    q_enc = urllib.parse.quote(q)
    for tpl in ("/?s={q}", "/search?keyword={q}", "/search?q={q}", "/filter?keyword={q}", "/explore?q={q}"):
        s_url = origin + tpl.replace("{q}", q_enc)
        ss, _, sb, _, _ = http_get(s_url, referer=origin + "/", timeout=7)
        if ss != 200 or not sb:
            continue
        sh = hashlib.md5(sb[:12000].encode("utf-8", "ignore")).hexdigest()
        if sh == home_hash or abs(len(sb) - len(body)) < 200:
            continue
        # Check whether search page actually has matching links
        first_tok = q.lower().split()[0]
        if first_tok in sb.lower():
            return {"name": name, "url": url, "section": section, "http": st, "platform": platform, "outcome": f"SEARCH_OK:{tpl}", "ms": ms}
    return {"name": name, "url": url, "section": section, "http": st, "platform": platform, "outcome": "SEARCH_ECHO_OR_MISS", "ms": ms}


def run_fmhy_phase() -> Tuple[int, List[Dict]]:
    print("=== PHASE B: Full FMHY Streaming Catalog Probe (max 400 sites) ===", flush=True)
    md = ""
    for u in FMHY_URLS:
        st, _, body, _, _ = http_get(u, timeout=20)
        if st == 200 and len(body) > 1000:
            md = body
            break
    if not md:
        print("WARN: Could not fetch FMHY video.md", flush=True)
        return 0, []
    seeds = parse_all_fmhy_sites(md, max_sites=400)
    print(f"Parsed {len(seeds)} unique FMHY streaming sites. Probing concurrently...", flush=True)
    rows: List[Dict] = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=24) as pool:
        for idx, r in enumerate(pool.map(probe_fmhy_site, seeds), 1):
            rows.append(r)
            if idx % 50 == 0 or idx == len(seeds):
                print(f"  [FMHY {idx}/{len(seeds)}] {r['name']}: {r['platform']} -> {r['outcome']}", flush=True)
    return len(seeds), rows


def main() -> int:
    os.makedirs("artifacts/browser-lab", exist_ok=True)
    browser_rows = run_browser_phase()
    fmhy_total, fmhy_rows = run_fmhy_phase()

    with open("artifacts/browser-lab/results.json", "w") as f:
        json.dump({
            "generated_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
            "browser": browser_rows,
            "fmhy_total": fmhy_total,
            "fmhy": fmhy_rows,
        }, f, indent=2)

    b_counts = Counter(r.get("verdict", "?") for r in browser_rows)
    f_counts = Counter(
        r["outcome"].split(":")[0] for r in fmhy_rows
    )
    playable_browser = [r["name"] for r in browser_rows if r.get("verdict") == "PLAYABLE_MEDIA_SNIFFED"]
    cf_browser = [r["name"] for r in browser_rows if r.get("verdict") == "CF_CHALLENGE"]

    lines = [
        "# Headless Chromium + Full FMHY Website Engine Lab Report",
        "",
        f"- **Generated**: {time.strftime('%Y-%m-%d %H:%M UTC', time.gmtime())}",
        f"- **Browser targets sniffed**: **{len(browser_rows)}** · **Live `.m3u8`/`.mp4` sniffed in real Chromium**: **`{len(playable_browser)}`**",
        f"- **Full FMHY streaming sites probed**: **{fmhy_total}**",
        "",
        "## Phase A — Real Chromium Sniff Results (Playwright)",
        f"- **PLAYABLE_MEDIA_SNIFFED ({len(playable_browser)})**: {', '.join(playable_browser) or 'none'}",
        f"- **CF_CHALLENGE ({len(cf_browser)})**: {', '.join(cf_browser) or 'none'}",
        "",
        "| Target | Verdict | HTTP | Media | API JSON | Iframe Hosts | Latency |",
        "|---|---|---:|---:|---:|---|---:|",
    ]
    for r in browser_rows:
        if "verdict" not in r:
            continue
        lines.append(
            f"| **{r['name']}** | `{r['verdict']}` | {r['http_status']} | {r['media_count']} | {r['api_count']} | {', '.join(r['iframe_hosts'][:3]) or '-'} | {r['latency_ms']}ms |"
        )

    lines += [
        "",
        "## Phase B — Full FMHY Catalog Breakdown (Universal Website Engine)",
        "| Outcome Cluster | Count | % |",
        "|---|---:|---:|",
    ]
    for k, v in f_counts.most_common():
        pct = (v * 100.0 / fmhy_total) if fmhy_total else 0.0
        lines.append(f"| `{k}` | {v} | {pct:.1f}% |")

    ssr_embeds = [r for r in fmhy_rows if r["outcome"] == "SPA_REAL_SSR_EMBED"]
    if ssr_embeds:
        lines += ["", "## Top Live SSR-Embed FMHY Sites (Instant TMDB-Route Compatible)", "| Site | URL | Section |", "|---|---|---|"]
        for r in ssr_embeds[:20]:
            lines.append(f"| **{r['name']}** | {r['url']} | {r['section']} |")

    with open("artifacts/browser-lab/report.md", "w") as f:
        f.write("\n".join(lines) + "\n")
    print(f"DONE: browser_playable={len(playable_browser)}/{len(browser_rows)}, fmhy_probed={fmhy_total}", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
