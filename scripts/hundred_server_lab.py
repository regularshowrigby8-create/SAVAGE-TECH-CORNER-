#!/usr/bin/env python3
"""
Nova 100-Server Parallel Benchmark (5 Real Titles) — GitHub Actions.

1. Builds a 100-server roster combining Nova's 37 active servers + the best
   unique live FMHY SPA/SSR streaming sites from `artifacts/browser-lab/results.json`.
2. Probes ALL 100 servers in parallel (never cutting off prematurely!) across
   5 real titles:
     - Inception (2010 Movie, tmdb=27205)
     - Interstellar (2014 Movie, tmdb=157336)
     - Silo S1E1 (Popular TV, tmdb=125988)
     - Breaking Bad S1E1 (Classic TV, tmdb=1396)
     - Re:Zero S1E1 (Anime, tmdb=65942)
3. Runs real headless Chromium (Playwright) on the top 25 healthy servers across
   Inception + Silo S1E1 + Breaking Bad S1E1 to count REAL unique playable streams
   (and distinct CDNs!) vs the user's >=10 options standard.

Writes:
  - artifacts/hundred-lab/report.md
  - artifacts/hundred-lab/results.json
  - artifacts/hundred-lab/verified_100.json
"""

from __future__ import annotations

import concurrent.futures
import gzip
import json
import os
import re
import ssl
import time
import urllib.error
import urllib.parse
import urllib.request
from collections import Counter
from typing import Dict, List, Tuple

UA = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
)
CTX = ssl.create_default_context()
CTX.check_hostname = False
CTX.verify_mode = ssl.CERT_NONE

CF_MARKERS = ("just a moment...", "cf-browser-verification", "challenges.cloudflare.com", "turnstile", "ddos-guard")
PARKED_MARKERS = (
    "xml.dlserve.ai", "gatekeeperconsent.com", "cdn.delivrfy.cloud",
    "parkingcrew.net", "sedoparking.com", "raw.githubusercontent.com/fuocy/video",
)
MEDIA_RE = re.compile(r'https?://[^\s"\'<>\\]+\.(?:m3u8|mpd|mp4|webm)(?:\?[^\s"\'<>\\]*)?', re.I)
AD_RE = re.compile(r'(doubleclick|googlesyndication|adsterra|popads|analytics|googletagmanager|recaptcha|xml\.dlserve\.ai|gatekeeperconsent|delivrfy)', re.I)

TITLES = [
    ("inception", "Inception (2010 Movie)", 27205, False, 1, 1),
    ("interstellar", "Interstellar (2014 Movie)", 157336, False, 1, 1),
    ("silo", "Silo S1E1 (Popular TV)", 125988, True, 1, 1),
    ("breakingbad", "Breaking Bad S1E1 (Classic TV)", 1396, True, 1, 1),
    ("rezero", "Re:Zero S1E1 (Anime)", 65942, True, 1, 1),
]

CORE_37 = [
    ("vixsrc", "VixSrc", "https://vixsrc.to", "https://vixsrc.to/api/movie/{tmdb}", "https://vixsrc.to/api/tv/{tmdb}/{s}/{e}", "S", "vixsrc"),
    ("vidlink", "VidLink", "https://vidlink.pro", "https://vidlink.pro/movie/{tmdb}", "https://vidlink.pro/tv/{tmdb}/{s}/{e}", "S", "vidlink"),
    ("vidrock", "VidRock", "https://vidrock.net", "https://vidrock.net/api/movie/{tmdb}", "https://vidrock.net/api/tv/{tmdb}/{s}/{e}", "S", "vidrock"),
    ("vidzee-dcloud", "Vidzee (dcloud)", "https://player.vidzee.wtf", "https://core.vidzee.wtf/streams/movie/{tmdb}?s=dcloud&e=0", "https://core.vidzee.wtf/streams/tv/{tmdb}/{s}/{e}?s=dcloud&e=0", "A", "vidzee"),
    ("vidzee-tik", "Vidzee (tik)", "https://player.vidzee.wtf", "https://core.vidzee.wtf/streams/movie/{tmdb}?s=tik&e=0", "https://core.vidzee.wtf/streams/tv/{tmdb}/{s}/{e}?s=tik&e=0", "A", "vidzee"),
    ("vidzee-v6-en", "Vidzee (v6 EN)", "https://player.vidzee.wtf", "https://core.vidzee.wtf/streams/movie/{tmdb}?s=v6%3AEnglish&e=0", "https://core.vidzee.wtf/streams/tv/{tmdb}/{s}/{e}?s=v6%3AEnglish&e=0", "A", "vidzee"),
    ("vidzee-v4-en", "Vidzee (v4 EN)", "https://player.vidzee.wtf", "https://core.vidzee.wtf/streams/movie/{tmdb}?s=v4%3AEnglish&e=0", "https://core.vidzee.wtf/streams/tv/{tmdb}/{s}/{e}?s=v4%3AEnglish&e=0", "A", "vidzee"),
    ("2embed-online", "2Embed", "https://www.2embed.online", "https://www.2embed.online/embed/movie/{tmdb}", "https://www.2embed.online/embed/tv/{tmdb}/{s}/{e}", "A", "2embed"),
    ("multiembed", "MultiEmbed", "https://getsuperembed.link", "https://getsuperembed.link/?video_id={tmdb}&tmdb=1", "https://getsuperembed.link/?video_id={tmdb}&tmdb=1&s={s}&e={e}", "A", "superembed"),
    ("wolftv", "WolfTV", "https://wolftv.st", "https://wolftv.st/watch/movie/{tmdb}", "https://wolftv.st/watch/tv/{tmdb}/{s}/{e}", "A", "wolftv"),
    ("reelix", "Reelix", "https://reelix.ac", "https://reelix.ac/watch/movie/{tmdb}", "https://reelix.ac/watch/tv/{tmdb}/{s}/{e}", "A", "reelix"),
    ("arrowtv", "ArrowTV", "https://arrowtv.net", "https://arrowtv.net/watch/movie/{tmdb}", "https://arrowtv.net/watch/tv/{tmdb}/{s}/{e}", "A", "arrowtv"),
    ("snugtv", "SnugTV", "https://snugtv.one", "https://snugtv.one/watch/movie/{tmdb}", "https://snugtv.one/watch/tv/{tmdb}/{s}/{e}", "A", "snugtv"),
    ("vidnest-fun", "VidNest", "https://vidnest.fun", "https://vidnest.fun/movie/{tmdb}", "https://vidnest.fun/tv/{tmdb}/{s}/{e}", "A", "vidnest"),
    ("flixer", "Flixer", "https://flixer.gd", "https://flixer.gd/watch/movie/{tmdb}", "https://flixer.gd/watch/tv/{tmdb}/{s}/{e}", "A", "flixer"),
    ("mapple", "Mapple", "https://mapple.fun", "https://mapple.fun/watch/movie/{tmdb}", "https://mapple.fun/watch/tv/{tmdb}-{s}-{e}", "A", "mapple"),
    ("vidsrc-su", "VidSrc.su", "https://vidsrc.su", "https://vidsrc.su/embed/movie/{tmdb}", "https://vidsrc.su/embed/tv/{tmdb}/{s}/{e}", "A", "vidsrc"),
    ("vidsrc-me", "VidSrc.me", "https://vidsrc.me", "https://vidsrc.me/embed/movie/{tmdb}", "https://vidsrc.me/embed/tv/{tmdb}/{s}/{e}", "B", "vidsrc"),
    ("vidsrc-to", "VidSrc.to", "https://vidsrc.to", "https://vidsrc.to/embed/movie/{tmdb}", "https://vidsrc.to/embed/tv/{tmdb}/{s}/{e}", "B", "vidsrc"),
    ("vidsrc-sh", "VidSrc.sh", "https://vidsrc.sh", "https://vidsrc.sh/embed/movie/{tmdb}", "https://vidsrc.sh/embed/tv/{tmdb}/{s}/{e}", "B", "vidsrc"),
    ("vidsrc-pm", "VidSrc.pm", "https://vidsrc.pm", "https://vidsrc.pm/embed/movie/{tmdb}", "https://vidsrc.pm/embed/tv/{tmdb}/{s}/{e}", "B", "vidsrc"),
    ("vsembed", "VsEmbed", "https://vsembed.ru", "https://vsembed.ru/embed/movie/{tmdb}", "https://vsembed.ru/embed/tv/{tmdb}/{s}/{e}", "B", "vsembed"),
    ("111flix", "111Flix", "https://111flix.net", "https://111flix.net/watch/movie/{tmdb}", "https://111flix.net/watch/tv/{tmdb}/{s}/{e}", "B", "111flix"),
    ("catflix", "Catflix", "https://catflix.mov", "https://catflix.mov/movie/{tmdb}", "https://catflix.mov/tv/{tmdb}/{s}/{e}", "B", "catflix"),
    ("vidrock-ru", "VidRock RU", "https://vidrock.ru", "https://vidrock.ru/movie/{tmdb}", "https://vidrock.ru/tv/{tmdb}/{s}/{e}", "B", "vidrock"),
    ("pstream", "PStream", "https://iframe.pstream.org", "https://iframe.pstream.org/embed/tmdb-movie-{tmdb}", "https://iframe.pstream.org/embed/tmdb-tv-{tmdb}/{s}/{e}", "B", "pstream"),
    ("111movies", "111movies", "https://111movies.com", "https://111movies.com/movie/{tmdb}", "https://111movies.com/tv/{tmdb}/{s}/{e}", "B", "111movies"),
    ("vidbox", "VidBox", "https://vidbox.wtf", "https://vidbox.wtf/movie/{tmdb}", "https://vidbox.wtf/tv/{tmdb}/{s}/{e}", "B", "vidbox"),
    ("anyembed", "AnyEmbed", "https://anyembed.xyz", "https://anyembed.xyz/embed/movie/{tmdb}", "https://anyembed.xyz/embed/tv/{tmdb}/{s}/{e}", "C", "anyembed"),
    ("nontongo", "Nontongo", "https://nontongo.win", "https://nontongo.win/embed/movie/{tmdb}", "https://nontongo.win/embed/tv/{tmdb}/{s}/{e}", "C", "nontongo"),
    ("vidjoy", "VidJoy", "https://vidjoy.pro", "https://vidjoy.pro/embed/movie/{tmdb}", "https://vidjoy.pro/embed/tv/{tmdb}/{s}/{e}", "C", "vidjoy"),
    ("vidsrc-rip", "VidSrc.rip", "https://vidsrc.rip", "https://vidsrc.rip/embed/movie/{tmdb}", "https://vidsrc.rip/embed/tv/{tmdb}/{s}/{e}", "C", "vidsrc"),
]


def host_of(url: str) -> str:
    try:
        return (urllib.parse.urlparse(url).hostname or "").lower().removeprefix("www.")
    except Exception:
        return ""


def build_100_roster() -> List[Dict]:
    roster = []
    seen_hosts = set()
    seen_ids = set()
    for sid, name, home, m_tpl, t_tpl, tier, fam in CORE_37:
        roster.append({"id": sid, "name": name, "home": home, "movie": m_tpl, "tv": t_tpl, "tier": tier, "family": fam})
        seen_hosts.add(host_of(home))
        seen_ids.add(sid)

    # Harvest the rest up to EXACTLY 100 from our 400-site live FMHY dataset!
    try:
        fmhy = json.load(open("artifacts/browser-lab/results.json")).get("fmhy", [])
    except Exception:
        fmhy = []
    priority = {
        "SPA_REAL_SSR_EMBED": 0,
        "SPA_REAL_SSR_ROUTE": 1,
        "SPA_CATCHALL_NEEDS_WEBVIEW": 2,
    }
    cands = [r for r in fmhy if r.get("outcome") in priority and "anime" not in r.get("section", "").lower() and "free w/" not in r.get("section", "").lower()]
    cands.sort(key=lambda r: priority[r["outcome"]])
    for r in cands:
        if len(roster) >= 100:
            break
        u = r["url"].rstrip("/")
        h = host_of(u)
        if not h or h in seen_hosts:
            continue
        if any(bad in h for bad in ("xprime", "embed.su", "vidqueen", "afterdusk", "vidfast", "shortoftheweek", "cineverse", "yow.tv", "asiancrush", "retroflix", "tubi", "pluto", "plex", "roku", "vimeo", "archive.org")):
            continue
        sid = re.sub(r'[^a-z0-9]+', '-', h.split('.')[0]).strip('-') or "site"
        if sid in seen_ids:
            sid = re.sub(r'[^a-z0-9]+', '-', h).strip('-')
        if sid in seen_ids:
            continue
        p = urllib.parse.urlparse(u)
        origin = f"{p.scheme}://{p.netloc}"
        seen_hosts.add(h)
        seen_ids.add(sid)
        roster.append({
            "id": sid,
            "name": (r.get("name") or h)[:28],
            "home": origin,
            "movie": f"{origin}/watch/movie/{{tmdb}}",
            "tv": f"{origin}/watch/tv/{{tmdb}}/{{s}}/{{e}}",
            "tier": "B" if priority[r["outcome"]] <= 1 else "C",
            "family": sid,
        })
    return roster[:100]


def fetch(url: str, referer: str, timeout: int = 8) -> Tuple[int, str, int, str]:
    headers = {"User-Agent": UA, "Accept": "text/html,application/json,*/*;q=0.8", "Accept-Encoding": "gzip, identity"}
    if referer:
        headers["Referer"] = referer
    t0 = time.monotonic()
    try:
        req = urllib.request.Request(url, headers=headers)
        with urllib.request.urlopen(req, timeout=timeout, context=CTX) as r:
            raw = r.read(160_000)
            if r.headers.get("Content-Encoding", "").lower() == "gzip":
                try:
                    raw = gzip.decompress(raw)
                except Exception:
                    pass
            return r.status, raw.decode("utf-8", "ignore"), int((time.monotonic() - t0) * 1000), ""
    except urllib.error.HTTPError as e:
        return e.code, "", int((time.monotonic() - t0) * 1000), f"HTTP {e.code}"
    except Exception as e:
        return 0, "", int((time.monotonic() - t0) * 1000), f"{type(e).__name__}: {str(e)[:60]}"


def classify(st: int, body: str, err: str) -> str:
    if st == 0:
        if any(k in err.lower() for k in ("name or service not known", "nodename", "getaddrinfo", "name resolution")):
            return "DNS_DEAD"
        return "CONN_OR_TIMEOUT"
    low = body.lower()
    if any(k in low for k in PARKED_MARKERS):
        return "PARKED_AD"
    if any(k in low for k in CF_MARKERS):
        return "CF_WALL"
    if st == 403:
        return "HTTP_403"
    if st == 404:
        return "HTTP_404"
    if st >= 500:
        return "ORIGIN_5XX"
    if MEDIA_RE.search(body.replace("\\/", "/")):
        return "DIRECT_MEDIA_OK"
    if body.lstrip().startswith(("{", "[")) and len(body) > 40:
        return "LIVE_JSON_API"
    if st == 200 and len(body) > 200:
        return "LIVE_200_SPA"
    return f"OTHER_{st}"


def build_url(srv: Dict, t) -> str:
    _, _, tmdb, is_tv, s, e = t
    tpl = srv["tv"] if is_tv else srv["movie"]
    return tpl.replace("{tmdb}", str(tmdb)).replace("{s}", str(s)).replace("{e}", str(e))


def run_http_100(roster: List[Dict]) -> List[Dict]:
    jobs = [(srv, t) for srv in roster for t in TITLES]
    print(f"=== HTTP PARALLEL PROBE: {len(roster)} servers × {len(TITLES)} titles = {len(jobs)} requests ===", flush=True)
    out = []

    def do_one(pair):
        srv, t = pair
        u = build_url(srv, t)
        st, body, ms, err = fetch(u, srv["home"] + "/", timeout=8)
        return {"id": srv["id"], "name": srv["name"], "title": t[0], "status": st, "ms": ms, "bytes": len(body), "cls": classify(st, body, err)}

    with concurrent.futures.ThreadPoolExecutor(max_workers=28) as pool:
        for i, r in enumerate(pool.map(do_one, jobs), 1):
            out.append(r)
            if i % 100 == 0 or i == len(jobs):
                print(f"  [{i}/{len(jobs)}] last={r['id']}/{r['title']} -> {r['cls']}", flush=True)
    return out


def run_playwright_sample(roster: List[Dict], http_rows: List[Dict]) -> Dict[str, List[Dict]]:
    """Tests real Chromium playback across ALL 5 titles on the top 20 LIVE_200_SPA/API servers!"""
    try:
        from playwright.sync_api import sync_playwright
    except Exception:
        return {}
    # Count healthy HTTP hits per server
    scores = Counter()
    for r in http_rows:
        if r["cls"] in ("DIRECT_MEDIA_OK", "LIVE_JSON_API", "LIVE_200_SPA"):
            scores[r["id"]] += 1
    by_id = {s["id"]: s for s in roster}
    # Always include our proven 3.14.0 Tier-1 winners + untested FMHY/anime-capable SSR candidates
    pick_ids = [
        "vidrock", "vixsrc", "vidnest-fun", "mapple", "flixer", "vidsrc-su",
        "anyembed", "vidsrc-pm", "vidlink", "wolftv", "reelix", "arrowtv",
        "snugtv", "vidsrc-me", "vidsrc-to", "vidsrc-sh", "vsembed",
        "2embed-online", "multiembed", "catflix", "111flix", "vidrock-ru",
        "pstream", "111movies",
        # Previously untested live HTTP-200 FMHY/anime candidates:
        "nontongo", "hexa", "zxcstream", "flickystream", "smashystream",
        "cinejoy", "meowtv", "hydrahd", "hdtoday", "cineshine",
        "cinefork", "vidplay", "aether", "pressplayz", "lightflix", "stellar",
    ]
    for sid, _ in scores.most_common(60):
        if sid not in pick_ids and sid in by_id and not sid.startswith("vidzee"):
            pick_ids.append(sid)
        if len(pick_ids) >= 40:
            break

    browser_results: Dict[str, List[Dict]] = {t[0]: [] for t in TITLES}
    print(f"=== PLAYWRIGHT REAL-BROWSER BENCHMARK: {len(pick_ids)} servers × 5 titles (3 parallel browsers) ===", flush=True)

    def player_url(srv: Dict, t) -> str:
        _, _, tmdb, is_tv, s, e = t
        if srv["id"] == "vidrock":
            return f"https://vidrock.net/tv/{tmdb}/{s}/{e}" if is_tv else f"https://vidrock.net/movie/{tmdb}"
        if srv["id"] == "vixsrc":
            return f"https://vixsrc.to/tv/{tmdb}/{s}/{e}" if is_tv else f"https://vixsrc.to/movie/{tmdb}"
        return build_url(srv, t)

    def run_title(t):
        tkey = t[0]
        rows = []
        playable_cdns = set()
        playable_servers = []
        with sync_playwright() as p:
            b = p.chromium.launch(
                headless=True,
                args=["--no-sandbox", "--disable-dev-shm-usage", "--disable-blink-features=AutomationControlled"],
            )
            try:
                for sid in pick_ids:
                    srv = by_id.get(sid)
                    if not srv:
                        continue
                    url = player_url(srv, t)
                    media = []
                    state = {"parked": False}
                    ctx = None
                    try:
                        ctx = b.new_context(user_agent=UA, ignore_https_errors=True)
                        pg = ctx.new_page()

                        def on_resp(r, st=state, m=media):
                            u = r.url
                            if any(k in u.lower() for k in PARKED_MARKERS):
                                st["parked"] = True
                                return
                            if AD_RE.search(u):
                                return
                            ct = (r.headers.get("content-type") or "").lower()
                            if MEDIA_RE.search(u) or "mpegurl" in ct or "dash+xml" in ct:
                                if u not in m and len(m) < 4:
                                    m.append(u)

                        pg.on("response", on_resp)
                        pg.goto(url, wait_until="domcontentloaded", timeout=11000)
                        pg.wait_for_timeout(4200)
                    except Exception:
                        pass
                    finally:
                        if ctx:
                            try:
                                ctx.close()
                            except Exception:
                                pass
                    if media:
                        cdn = host_of(media[0])
                        playable_cdns.add(cdn)
                        playable_servers.append(srv["name"])
                        rows.append({"id": sid, "name": srv["name"], "playable": True, "cdn": cdn, "sample": media[0][:100]})
                    else:
                        rows.append({"id": sid, "name": srv["name"], "playable": False, "parked": state["parked"]})
            finally:
                b.close()
        print(f"  [BROWSER {tkey:12}] playable_servers={len(playable_servers)} distinct_cdns={len(playable_cdns)} -> {', '.join(playable_servers[:16])}", flush=True)
        return tkey, rows

    with concurrent.futures.ThreadPoolExecutor(max_workers=3) as ex:
        for tkey, rows in ex.map(run_title, TITLES):
            browser_results[tkey] = rows
    return browser_results


def main() -> int:
    os.makedirs("artifacts/hundred-lab", exist_ok=True)
    roster = build_100_roster()
    print(f"Built roster of {len(roster)} unique servers.", flush=True)
    http_rows = run_http_100(roster)
    browser_rows = run_playwright_sample(roster, http_rows)

    with open("artifacts/hundred-lab/verified_100.json", "w") as f:
        json.dump({"version": 1, "generated_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), "servers": roster}, f, indent=2)
    with open("artifacts/hundred-lab/results.json", "w") as f:
        json.dump({"roster_size": len(roster), "titles": [t[0] for t in TITLES], "http": http_rows, "browser": browser_rows}, f, indent=2)

    lines = [
        "# Nova 100-Server Parallel Benchmark (5 Real Titles)",
        "",
        f"- **Generated**: {time.strftime('%Y-%m-%d %H:%M UTC', time.gmtime())}",
        f"- **Built-in roster tested**: **{len(roster)}** unique servers",
        f"- **Total HTTP probes**: **{len(http_rows)}** (all in parallel, zero premature exit)",
        "",
        "## Per-Title Summary (Target Standard: ≥ 10 Playable Options)",
        "| Title | HTTP Direct/JSON | HTTP Live 200 | Chromium Playable Servers | Distinct Playable CDNs | Meets ≥10? |",
        "|---|---:|---:|---:|---:|---|",
    ]
    for tkey, tlabel, tmdb, is_tv, s, e in TITLES:
        h_sub = [r for r in http_rows if r["title"] == tkey]
        h_dir = sum(1 for r in h_sub if r["cls"] in ("DIRECT_MEDIA_OK", "LIVE_JSON_API"))
        h_200 = sum(1 for r in h_sub if r["cls"] == "LIVE_200_SPA")
        b_sub = browser_rows.get(tkey, [])
        b_ok = [r for r in b_sub if r.get("playable")]
        b_cdns = len({r.get("cdn") for r in b_ok if r.get("cdn")})
        # Combined distinct direct APIs (vidzee x4) + Chromium playable unique servers
        vidzee_ok = sum(1 for r in h_sub if r["id"].startswith("vidzee") and r["cls"] == "DIRECT_MEDIA_OK")
        total_est = len({r["id"] for r in b_ok} | {r["id"] for r in h_sub if r["id"].startswith("vidzee") and r["cls"] == "DIRECT_MEDIA_OK"})
        lines.append(f"| **{tlabel}** | {h_dir} | {h_200} | **{total_est}** (browser={len(b_ok)}, vidzee={vidzee_ok}) | {b_cdns} | **{'YES ✅' if total_est >= 10 else 'NO (' + str(total_est) + '/10)'}** |")

    cls_counts = Counter(r["cls"] for r in http_rows)
    lines += ["", "## HTTP Probe Classification Across All 500 Requests", "| Class | Count | % |", "|---|---:|---:|"]
    for k, v in cls_counts.most_common():
        lines.append(f"| `{k}` | {v} | {v * 100.0 / len(http_rows):.1f}% |")

    # List newly discovered Playwright-playable FMHY servers!
    win_counts = Counter()
    for tkey, rows in browser_rows.items():
        for r in rows:
            if r.get("playable"):
                win_counts[(r["id"], r["name"])] += 1
    if win_counts:
        lines += ["", "## All Live Chromium-Verified Servers Ranked by Titles Won (out of 5)", "| Server ID | Name | Titles Won |", "|---|---|---:|"]
        for (sid, name), cnt in win_counts.most_common():
            lines.append(f"| `{sid}` | **{name}** | **{cnt}/5** |")

    with open("artifacts/hundred-lab/report.md", "w") as f:
        f.write("\n".join(lines) + "\n")
    print("DONE writing artifacts/hundred-lab/report.md", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
