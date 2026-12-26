#!/usr/bin/env python3
"""Quick Playwright Chromium verification of the 5 Phase-B SSR-embed additions + wlext/abyss."""

import json, os, re, time, urllib.parse
from playwright.sync_api import sync_playwright

UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
MEDIA_RE = re.compile(r'\.(?:m3u8|mpd|mp4|webm)(?:[?#]|$)', re.I)
AD_RE = re.compile(r'(doubleclick|googlesyndication|adsterra|popads|analytics|googletagmanager|recaptcha|xml\.dlserve\.ai|gatekeeperconsent|delivrfy)', re.I)
CF_MARKERS = ("just a moment...", "cf-browser-verification", "challenges.cloudflare.com", "turnstile", "ddos-guard")

TARGETS = [
    ("wolftv", "https://wolftv.st/watch/movie/27205"),
    ("reelix", "https://reelix.ac/watch/movie/27205"),
    ("snugtv", "https://snugtv.one/watch/movie/27205"),
    ("arrowtv", "https://arrowtv.net/watch/movie/27205"),
    ("pressplay", "https://pressplayz.top/"),
    ("wlext-lola", "https://wlext.is/series/mi-corazon-insiste-en-lola-volcan/"),
]

rows = []
with sync_playwright() as p:
    b = p.chromium.launch(headless=True, args=["--no-sandbox", "--disable-dev-shm-usage"])
    for tid, url in TARGETS:
        media, iframes, cf, status = [], [], False, 0
        state = {"parked": False}
        ctx = b.new_context(user_agent=UA, ignore_https_errors=True)
        pg = ctx.new_page()
        def on_resp(r, st=state, m=media):
            u = r.url
            if any(k in u.lower() for k in ("xml.dlserve.ai", "gatekeeperconsent.com", "delivrfy.cloud")):
                st["parked"] = True
                return
            if AD_RE.search(u):
                return
            ct = (r.headers.get("content-type") or "").lower()
            if MEDIA_RE.search(u) or "mpegurl" in ct or "dash+xml" in ct:
                if u not in m:
                    m.append(u)
        pg.on("response", on_resp)
        try:
            resp = pg.goto(url, wait_until="domcontentloaded", timeout=16000)
            status = resp.status if resp else 0
            pg.wait_for_timeout(6000)
            html = (pg.content() or "")[:20000].lower()
            cf = any(m in html for m in CF_MARKERS)
            for fr in pg.frames:
                if fr.url.startswith("http") and fr.url != url:
                    h = (urllib.parse.urlparse(fr.url).hostname or "").lower()
                    if h and h not in iframes:
                        iframes.append(h)
        except Exception as e:
            print(f"ERR {tid}: {e}")
        ctx.close()
        verdict = "PLAYABLE" if media else ("PARKED_AD" if state["parked"] else ("CF_WALL" if cf else ("IFRAMES" if iframes else "NO_MEDIA")))
        print(f"{tid:12} | {verdict:10} | http={status} media={len(media)} iframes={iframes[:3]}")
        rows.append({"id": tid, "url": url, "status": status, "verdict": verdict, "media": len(media), "iframes": iframes[:4]})
    b.close()

os.makedirs("artifacts/browser-lab", exist_ok=True)
with open("artifacts/browser-lab/new-targets.json", "w") as f:
    json.dump(rows, f, indent=2)
with open("artifacts/browser-lab/new-targets.md", "w") as f:
    f.write("# Phase-B SSR-Embed Real Chromium Verification\n\n| Target | Verdict | HTTP | Media | Iframes |\n|---|---|---:|---:|---|\n")
    for r in rows:
        f.write(f"| `{r['id']}` | `{r['verdict']}` | {r['status']} | {r['media']} | {', '.join(r['iframes'][:3]) or '-'} |\n")
