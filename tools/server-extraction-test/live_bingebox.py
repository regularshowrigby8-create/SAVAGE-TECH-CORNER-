#!/usr/bin/env python3
"""Live BingeBox24 server-extraction harness (GitHub Actions).

Runs the real integrated extractors against https://bingebox24.org watch
pages and reports the servers each method finds:

  fetch   - raw-fetch homepage + a watch page (auto-discovered), follow
            embeds, run Nova's static chain (sim v2 parse_watch /
            extract_from_html + sim v3 Tier-1/Tier-3 parsers) over every
            fetched page. Writes artifacts/live/{results_fetch.json,embeds.txt}.
  extract - streamvid CLI and yt-dlp over the discovered embeds, a headless
            Chromium sniff (Playwright, the stage-5 equivalent), Nova chain
            re-run over post-JS HTML, and merges MoonGetter JVM results
            (moongetter-results.json, produced by the moonggetter-harness
            Gradle job step) when present.
  report  - writes artifacts/live/report.md (+ $GITHUB_STEP_SUMMARY).

Every method is isolated: a failure is recorded in the report, never fatal.
"""
import argparse
import json
import os
import re
import requests
import subprocess
import sys
from pathlib import Path
from urllib.parse import urljoin, urlparse

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
OUT = ROOT / "artifacts" / "live"
BASE = "https://bingebox24.org"
UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36")
MEDIA_RE = re.compile(r"https?://[^\s\"'<>]+\.(?:m3u8|mp4|mpd|webm)(?:\?[^\s\"'<>]*)?", re.I)
MEDIA_REQ_RE = re.compile(r"\.(?:m3u8|mp4|mpd|webm)(?:\?|#|$)", re.I)

sys.path.insert(0, str(HERE))


def log(*args):
    print(*args, flush=True)


def save(name, text):
    OUT.mkdir(parents=True, exist_ok=True)
    path = OUT / name
    path.write_text(text, encoding="utf-8", errors="ignore")
    return path


def save_json(name, obj):
    save(name, json.dumps(obj, indent=2, ensure_ascii=False))


def load_json(name, default=None):
    path = OUT / name
    if not path.exists():
        return default
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except Exception:
        return default


def fetch(url, timeout=25):
    import requests
    resp = requests.get(
        url,
        headers={"User-Agent": UA, "Accept-Language": "en-US,en;q=0.9",
                 "Accept": "text/html,application/xhtml+xml,*/*;q=0.8"},
        timeout=timeout,
    )
    return resp.text, str(resp.url), resp.status_code


def static_scan(html, url):
    """Nova stages 1+2 and sim-v3 Tier-1/Tier-3 parsers over one page."""
    out = {"direct": [], "embeds": [], "stage2": [], "tier13": []}
    try:
        import nova_pipeline_sim as sim
        embeds, direct = sim.parse_watch(html, url)
        out["embeds"] = list(embeds)
        out["direct"] = list(direct)
        out["stage2"] = list(sim.extract_from_html(html, url))
    except Exception as exc:  # noqa: BLE001
        out["error"] = str(exc)
    try:
        import nova_pipeline_sim3 as sim3
        texts = [html]
        try:
            decoded = sim3.deobfuscate(html)
            if decoded != html:
                texts.append(decoded)
        except Exception:
            pass
        found = []
        for text in texts:
            for fn in (sim3.streamtape,):
                try:
                    found += fn(text)
                except Exception:
                    pass
            try:
                found += sim3.abyss(text, url)
            except Exception:
                pass
            try:
                u = sim3.mixdrop(text, url)
                if u:
                    found.append(u)
            except Exception:
                pass
            found += MEDIA_RE.findall(text)
        out["tier13"] = sorted(set(found))
    except Exception as exc:  # noqa: BLE001
        out["tier13_error"] = str(exc)
    return out


def discover_watch(home_html, home_url):
    hrefs = re.findall(r'href=["\']([^"\']+)["\']', home_html, re.I)
    seen = []
    host = urlparse(home_url).netloc
    for h in hrefs:
        u = urljoin(home_url, h)
        if urlparse(u).netloc == host and u not in seen:
            seen.append(u)

    def score(u):
        parsed = urlparse(u)
        path, query = parsed.path.lower(), parsed.query.lower()
        s = 0
        if "/watch" in path:
            s += 40
        if "/movie" in path:
            s += 20
        if "/title" in path:
            s += 15
        if "/play" in path:
            s += 10
        if "s=" in query and "e=" in query:
            s += 8
        if re.search(r"/[a-z0-9][a-z0-9-]{4,}", path):
            s += 5
        for bad in ("login", "search", "genre", "categor", "dmca", "support",
                    "about", "contact", "privacy", "terms", "request",
                    "trending", "latest", "/home"):
            if bad in path:
                s -= 30
        if path.count("/") > 3:
            s -= 10
        return s

    scored = sorted(((score(u), u) for u in seen), reverse=True)
    return [(u, s) for s, u in scored if s > 0][:10]


def phase_fetch(args):
    # Fresh-run hygiene: artifacts/live is committed back by publish-back, so
    # a stale file from a previous run must never be readable as this run's
    # output (a crash before write would otherwise resurrect the old report
    # under a new run id -- a false green).
    for _stale in ("results_fetch.json", "results.json", "embeds.txt", "report.md",
                   "moongetter-results.json", "home.html", "watch.html",
                   "watch_postjs.html", "moonggetter-gradle.log"):
        try:
            (OUT / _stale).unlink()
        except FileNotFoundError:
            pass

    watch_url = args.watch_url
    if not watch_url:
        try:
            _tf = Path(__file__).with_name("target_watch_url.txt")
            if _tf.exists():
                lines_tf = _tf.read_text().strip().splitlines()
                if lines_tf and lines_tf[0].strip():
                    watch_url = lines_tf[0].strip()
                    log("watch_url from target file:", watch_url)
        except Exception as exc:  # noqa: BLE001
            log("target file read failed:", exc)

    if watch_url:
        home_html, home_final, home_code = "", BASE, 0
        candidates = []
        log("preset watch_url, skipping homepage discovery:", watch_url)
    else:
        home_html, home_final, home_code = fetch(BASE + "/")
        save("home.html", home_html)
        log("home:", home_final, home_code, len(home_html), "bytes")
        candidates = discover_watch(home_html, home_final)
        log("watch candidates:", candidates[:5])

    if not watch_url and candidates:
        watch_url = candidates[0][0]
    if not watch_url:
        # last resort: sitemap
        try:
            sm_text, sm_final, _ = fetch(BASE + "/sitemap.xml")
            locs = re.findall(r"<loc>([^<]+)</loc>", sm_text)
            locs = [u for u in locs if "/watch" in u or "/movie" in u]
            if locs:
                watch_url = locs[0]
                log("watch from sitemap:", watch_url)
        except Exception as exc:  # noqa: BLE001
            log("sitemap failed:", exc)
    if not watch_url:
        save_json("results_fetch.json", {"error": "no watch page discovered",
                                         "candidates": candidates})
        log("ERROR: no watch page discovered")
        return 1

    watch_html, watch_final, watch_code = fetch(watch_url)
    save("watch.html", watch_html)
    log("watch:", watch_final, watch_code, len(watch_html), "bytes")

    watch_scan = static_scan(watch_html, watch_final)
    embed_scans = {}
    all_embeds = []

    def note_embeds(urls):
        for u in urls:
            if u not in all_embeds:
                all_embeds.append(u)

    note_embeds(watch_scan["embeds"])
    queue = [(u, 1) for u in list(all_embeds)]
    visited = set()
    pages = 0
    while queue and pages < 10 and len(all_embeds) < 24:
        url, depth = queue.pop(0)
        if url in visited:
            continue
        visited.add(url)
        pages += 1
        try:
            html, final_url, _ = fetch(url)
        except Exception as exc:  # noqa: BLE001
            embed_scans[url] = {"error": str(exc)}
            continue
        save("embed_%02d.html" % pages, html)
        scan = static_scan(html, final_url)
        embed_scans[url] = scan
        log("embed", url, "-> direct", len(scan["direct"]),
            "stage2", len(scan["stage2"]), "tier13", len(scan["tier13"]))
        if depth < 2:
            for nxt in scan["embeds"]:
                note_embeds([nxt])
                if nxt not in visited:
                    queue.append((nxt, depth + 1))

    direct_servers = set(watch_scan["direct"] + watch_scan["stage2"] + watch_scan["tier13"])
    for scan in embed_scans.values():
        if isinstance(scan, dict):
            direct_servers |= set(scan.get("direct", []))
            direct_servers |= set(scan.get("stage2", []))
            direct_servers |= set(scan.get("tier13", []))

    results = {
        "watch_url": watch_final,
        "watch_requested": watch_url,
        "home_final": home_final,
        "candidates": candidates,
        "watch_scan": watch_scan,
        "embed_scans": embed_scans,
        "all_embeds": all_embeds,
        "direct_servers": sorted(direct_servers),
    }
    save_json("results_fetch.json", results)
    save("embeds.txt", "\n".join(all_embeds) + ("\n" if all_embeds else ""))
    log("fetch done: embeds=%d direct_servers=%d" % (len(all_embeds), len(direct_servers)))
    return 0


def run_cmd(argv, timeout=90):
    try:
        proc = subprocess.run(argv, capture_output=True, text=True, timeout=timeout)
        out = (proc.stdout or "") + (proc.stderr or "")
        return proc.returncode, re.sub(r"\x1b\[[0-9;]*[A-Za-z]", "", out)
    except subprocess.TimeoutExpired:
        return -1, "TIMEOUT after %ss" % timeout
    except Exception as exc:  # noqa: BLE001
        return -2, str(exc)


def harvest_json_embeds(bodies):
    """Site-agnostic: pull (label, embed_url) pairs out of captured API/JSON
    response bodies. Covers Re:ANIME-style {"serverName","dataLink"} lists,
    generic {"embedUrl"|"iframeUrl"|"sourceUrl"} fields, and any URL string
    whose path looks like a player/embed endpoint. No site constants."""
    out = []
    seen = set()
    embed_path = r"/(e|embed|stream|player|watch)/"
    for ab in bodies or []:
        body = ab.get("body") or ""
        if not body:
            continue
        for name, url in re.findall(
                r'"serverName"\s*:\s*"([^"]*)"[^}]{0,300}?"dataLink"\s*:\s*"([^"]+)"', body):
            if url and (name, url) not in seen:
                seen.add((name, url))
                out.append((name, url))
        for key_re in (r'"(?:dataLink|embedUrl|embed_url|iframeUrl|embed)"\s*:\s*"(https?://[^"]+)"',
                       r'"(?:sourceUrl|source_url|url|link|src)"\s*:\s*"(https?://[^"]+)"'):
            for url in re.findall(key_re, body):
                if not url or url in seen:
                    continue
                if "dataLink" not in key_re and not re.search(embed_path, urlparse(url).path):
                    continue
                seen.add(url)
                out.append(("", url))
        for m in re.finditer(r'"(https?://[^"\s]+)"', body):
            url = m.group(1)
            if url not in seen and re.search(embed_path, urlparse(url).path):
                seen.add(url)
                out.append(("", url))
    return out


def playwright_sniff(watch_url):
    from playwright.sync_api import sync_playwright
    media = []
    interesting = []
    labels = []
    clickables = []
    errors = []
    api_bodies = []
    iframes = []
    title = ""
    inner_sample = ""
    html = ""
    final_url = watch_url
    with sync_playwright() as pw:
        browser = pw.chromium.launch(
            headless=True,
            ignore_default_args=["--enable-automation"],
            args=["--no-sandbox", "--autoplay-policy=no-user-gesture-required",
                  "--disable-blink-features=AutomationControlled", "--window-size=1280,800"],
        )
        ctx = browser.new_context(user_agent=UA, viewport={"width": 1280, "height": 800}, locale="en-US")
        page = ctx.new_page()

        def on_request(req):
            if MEDIA_REQ_RE.search(req.url):
                media.append(req.url)
            parsed = urlparse(req.url)
            if parsed.netloc == urlparse(watch_url).netloc and re.search(
                    r"api|server|source|stream|play|embed", parsed.path, re.I):
                interesting.append("%s %s" % (req.method, req.url[:220]))

        def on_failed(req):
            errors.append("REQFAIL %s %s %s" % (req.method, req.url[:160], req.failure))

        def on_response(resp):
            try:
                if len(api_bodies) >= 30:
                    return
                parsed_r = urlparse(resp.url)
                if parsed_r.netloc == urlparse(watch_url).netloc and re.search(r"/(api|ajax)/", parsed_r.path):
                    ctype = (resp.headers.get("content-type") or "")
                    body = ""
                    if any(k in ctype for k in ("json", "html", "text", "javascript")):
                        try:
                            raw_text = resp.text() or ""
                            body = raw_text[:20000] if "dataLink" in raw_text else raw_text[:2500]
                        except Exception:
                            body = ""
                    api_bodies.append({"url": resp.url[:220], "status": resp.status, "body": body})
            except Exception:
                pass

        def on_console(msg):
            if msg.type in ("error", "warning"):
                errors.append("console.%s: %s" % (msg.type, msg.text[:200]))

        page.on("request", on_request)
        page.on("requestfailed", on_failed)
        page.on("response", on_response)
        page.on("console", on_console)
        page.goto(watch_url, wait_until="domcontentloaded", timeout=60000)

        click_script = (
            "() => {"
            " const click = el => { try { el.click(); } catch(e) {} };"
            " document.querySelectorAll('.sn-no,.tg-mlater,.btn-close,[aria-label=Close]').forEach(click);"
            " document.querySelectorAll('button,a,[role=button]').forEach(b => {"
            "   const t = ((b.innerText || b.title || '') + '').toLowerCase();"
            "   if (/not now|later|close|got it|dismiss|play|server|watch|verify|check|continue|start/.test(t)) click(b); });"
            " document.querySelectorAll('.player-main.playable,.movie-player,.player-bg,[class*=playable]').forEach(click);"
            " document.querySelectorAll('.fa-circle-play').forEach(i => { const p = i.closest('button,a,div'); if (p) click(p); });"
            " const v = document.querySelector('video'); if (v) { v.muted = true; v.play().catch(() => {}); }"
            " document.querySelectorAll('button,a,[role=button],li,div,span').forEach(b => {"
            "   const t = ((b.innerText || '') + '').trim().toLowerCase();"
            "   if (t.length < 60 && /^(server \\d+|keepfast|vidfast|vidbuzz|vidsrc|vidapi|vidcore|cinextream|1taptv|111movies|vidrift|embedmaster|embedbandit|vidlink|vidnest|vixsrc|vip|vidstream|vidplay|hd[- ]?2|kiwi|gdrive|megacloud|upcloud|rapidcloud|vizcloud|gogocdn|streamsb|filemoon|streamwish|doodstream)/.test(t)) click(b); });"
            " document.querySelectorAll('div,button,a,li,span').forEach(b => {"
            "   const c = (b.className && b.className.toString) ? b.className.toString() : '';"
            "   const t = ((b.innerText || '') + '').trim();"
            "   if (t && t.length < 40 && /(^|[\\s_-])server($|[\\s_-])/.test(c)) click(b); });"
            " document.querySelectorAll('[data-link-id],[data-sv-id],[data-ep-id],[data-server],[data-embed],[data-source]').forEach(b => click(b.closest('button,a,[role=button],div,li') || b));"
            " window.scrollTo(0, Math.floor(document.body.scrollHeight / 2));"
            " }")

        iframe_history = []
        for i in range(24):
            page.wait_for_timeout(5000)
            try:
                page.evaluate(click_script)
            except Exception:
                pass
            try:
                for fr in page.frames[1:]:
                    try:
                        fr.evaluate(
                            "() => { const v = document.querySelector('video'); "
                            "if (v) { v.muted = true; v.play().catch(() => {}); } "
                            "document.querySelectorAll('.vjs-big-play-button,[class*=play-btn],[class*=big-play],button,[role=button]')"
                            ".forEach(b => { try { b.click(); } catch(e) {} }); }")
                    except Exception:
                        pass
            except Exception:
                pass
            try:
                state = page.evaluate(
                    "() => ({ iframes: Array.from(document.querySelectorAll('iframe')).map(f => f.src).filter(Boolean), "
                    "videos: document.querySelectorAll('video').length, title: document.title || '' })")
            except Exception:
                state = {}
            title = state.get("title", title)
            for src in state.get("iframes", []):
                if src not in iframe_history:
                    iframe_history.append(src)
            if media:
                break
        picker = {}
        server_names = []
        harvested = []
        harvest_debug = []
        embed_visits = []
        browser_playback = {}
        try:
            picker = page.evaluate(
                "() => { const f = document.querySelector('#embed-iframe'); "
                "const btns = Array.from(document.querySelectorAll('button.wo-b'))"
                ".map(b => ({x: b.value, title: b.title || ''})); "
                "return {names: f ? f.getAttribute('data-names') : null, "
                "curx: f ? f.getAttribute('data-x') : null, btns: btns}; }") or {}
        except Exception:
            picker = {}
        try:
            import json as _json
            if picker.get("names"):
                server_names = _json.loads(picker["names"])
        except Exception:
            server_names = []
        xs = []
        for b in picker.get("btns") or []:
            xv = str(b.get("x", ""))
            if xv.isdigit() and xv not in xs:
                xs.append(xv)
        if picker.get("curx") and str(picker["curx"]) not in xs:
            xs.insert(0, str(picker["curx"]))
        if len(server_names) > len(xs):
            try:
                page.evaluate(
                    "() => { const el = Array.from(document.querySelectorAll('button,a,div,span'))"
                    ".find(e => ((e.innerText || '').trim().toLowerCase().startsWith('show all'))); "
                    "if (el) el.click(); }")
                page.wait_for_timeout(1500)
                more = page.evaluate(
                    "() => Array.from(document.querySelectorAll('button.wo-b'))"
                    ".map(b => b.value)") or []
                for xv in more:
                    xv = str(xv)
                    if xv.isdigit() and xv not in xs:
                        xs.append(xv)
            except Exception:
                pass
        base_url = watch_url.split("?")[0]
        for xv in xs[:20]:
            dbg = {"x": xv, "via": "goto", "found": None}
            try:
                page.goto(base_url + "?x=" + xv, wait_until="domcontentloaded", timeout=45000)
                try:
                    page.evaluate(click_script)
                except Exception:
                    pass
                info = None
                for _wait in range(15):
                    page.wait_for_timeout(1000)
                    try:
                        info = page.evaluate(
                            "() => { const f = document.querySelector('#embed-iframe'); "
                            "if (f && f.src) return {src: f.src, srv: f.getAttribute('data-srv'), "
                            "h: f.getAttribute('data-h')}; "
                            "const g = Array.from(document.querySelectorAll('iframe'))"
                            ".find(x => x.src && x.src.startsWith('http')); "
                            "return g ? {src: g.src, srv: g.getAttribute('data-srv'), "
                            "h: g.getAttribute('data-h')} : null; }")
                    except Exception:
                        info = None
                    if info and info.get("src"):
                        break
                try:
                    dbg["title"] = page.title()
                except Exception:
                    dbg["title"] = ""
                if info and info.get("src"):
                    harvested.append({"x": xv, "url": info["src"],
                                      "srv": info.get("srv") or "",
                                      "host": info.get("h") or ""})
                    dbg["found"] = info["src"]
            except Exception as exc:  # noqa: BLE001
                dbg["error"] = str(exc)[:200]
            harvest_debug.append(dbg)
        try:
            labels = page.evaluate(
                "() => Array.from(document.querySelectorAll('button,a,li,span,div'))"
                ".map(e => (e.innerText || '').trim()).filter(t => "
                "/server|watch now|play|hd|4k|fhd|fast|no ads/i.test(t)).slice(0, 80)")
        except Exception:
            labels = []
        try:
            clickables = page.evaluate(
                "() => Array.from(document.querySelectorAll('button,a,[role=button]'))"
                ".map(e => (e.innerText || e.getAttribute('aria-label') || '').trim())"
                ".filter(t => t && t.length < 80).slice(0, 100)")
        except Exception:
            clickables = []
        try:
            iframes = page.evaluate(
                "() => Array.from(document.querySelectorAll('iframe')).map(f => f.src).filter(Boolean)")
        except Exception:
            iframes = []
        try:
            inner_sample = page.evaluate(
                "() => document.body ? document.body.innerText.slice(0, 3000) : ''") or ""
        except Exception:
            inner_sample = ""
        try:
            html = page.content()
        except Exception:
            html = ""
        if not harvested:
            seen_urls = []
            for u in list(iframe_history) + list(iframes):
                if u and u not in seen_urls and not MEDIA_REQ_RE.search(u):
                    seen_urls.append(u)
            harvested = [{"url": u, "srv": "", "host": urlparse(u).netloc}
                         for u in seen_urls[:14]]
        for nm_m, dl_m in harvest_json_embeds(api_bodies):
            if dl_m and dl_m not in [hh.get("url") for hh in harvested]:
                harvested.append({"url": dl_m, "srv": nm_m,
                                  "host": urlparse(dl_m).netloc})
        deduped_h = {}
        order_h = []
        for hh in harvested:
            key_h = urlparse(hh["url"]).netloc + urlparse(hh["url"]).path
            if key_h not in deduped_h:
                deduped_h[key_h] = hh
                order_h.append(key_h)
            elif hh.get("srv") and not deduped_h[key_h].get("srv"):
                deduped_h[key_h] = hh
        harvested = [deduped_h[k] for k in order_h]
        for h in harvested[:14]:
            before = len(media)
            visit = {"url": h.get("url"), "srv": h.get("srv"), "title": "", "media": []}
            try:
                page.goto(h["url"], wait_until="domcontentloaded", timeout=45000,
                          referer=watch_url)
                page.wait_for_timeout(1500)
                try:
                    if "Just a moment" in page.title():
                        page.wait_for_timeout(8000)
                except Exception:
                    pass
                try:
                    page.evaluate(
                        "() => { const v = document.querySelector('video'); "
                        "if (v) { v.muted = true; v.play().catch(() => {}); } "
                        "document.querySelectorAll('.vjs-big-play-button,[class*=play-btn],[class*=big-play],button,[role=button],a')"
                        ".forEach(b => { try { b.click(); } catch(e) {} }); }")
                except Exception:
                    pass
                page.wait_for_timeout(4000)
                try:
                    page.evaluate(
                        "() => { const v = document.querySelector('video'); "
                        "if (v) { v.muted = true; v.play().catch(() => {}); } }")
                except Exception:
                    pass
                page.wait_for_timeout(2000)
                if len(media) == before:
                    try:
                        page.evaluate(click_script)
                    except Exception:
                        pass
                    page.wait_for_timeout(4000)
                    try:
                        page.evaluate(
                            "() => { const v = document.querySelector('video'); "
                            "if (v) { v.muted = true; v.play().catch(() => {}); } "
                            "document.querySelectorAll('.vjs-big-play-button,[class*=play-btn],[class*=big-play],button,[role=button],a')"
                            ".forEach(b => { try { b.click(); } catch(e) {} }); }")
                    except Exception:
                        pass
                    page.wait_for_timeout(3000)
                visit["title"] = page.title()
            except Exception as exc:  # noqa: BLE001
                visit["error"] = str(exc)[:200]
            visit["media"] = list(dict.fromkeys(media[before:]))
            for mu in visit["media"]:
                if mu in browser_playback:
                    continue
                entry_ip = {"status": None, "extm3u": False}
                try:
                    info_ip = page.evaluate(
                        "async ([u, r]) => { try { const resp = await fetch(u, {headers: {Referer: r}, credentials: 'include'}); "
                        "const t = await resp.text(); return {status: resp.status, extm3u: t.includes('#EXTM3U')}; } "
                        "catch (e) { return {status: null, error: String(e)}; } }",
                        [mu, h.get("url") or ""])
                    entry_ip["status"] = info_ip.get("status")
                    entry_ip["extm3u"] = bool(info_ip.get("extm3u"))
                    if info_ip.get("error"):
                        entry_ip["error"] = str(info_ip["error"])[:160]
                except Exception as exc:  # noqa: BLE001
                    entry_ip["error"] = str(exc)[:160]
                browser_playback[mu] = entry_ip
            embed_visits.append(visit)
        for v in embed_visits:
            for mu in v.get("media", []):
                if mu in browser_playback:
                    continue
                entry_bp = {"status": None, "extm3u": False}
                try:
                    resp = ctx.request.get(mu, headers={"Referer": v.get("url") or ""}, timeout=20000)
                    body = resp.text() or ""
                    entry_bp["status"] = resp.status
                    entry_bp["extm3u"] = "#EXTM3U" in body[:4096]
                except Exception as exc:  # noqa: BLE001
                    entry_bp["error"] = str(exc)[:160]
                browser_playback[mu] = entry_bp
        final_url = page.url
        browser.close()
    return {"media_requests": sorted(set(media)),
            "interesting_requests": interesting[:60],
            "labels": [str(x).strip()[:200] for x in labels if str(x).strip()],
            "clickables": [str(x).strip()[:120] for x in clickables if str(x).strip()],
            "iframes": iframes,
            "iframe_history": iframe_history,
            "server_names": server_names,
            "harvested_embeds": harvested,
            "harvest_debug": harvest_debug,
            "embed_visits": embed_visits,
            "browser_playback": browser_playback,
            "api_bodies": api_bodies,
            "title": title,
            "final_url": final_url,
            "inner_text_sample": inner_sample,
            "errors": errors[:40],
            "html_len": len(html)}, html

def phase_extract(args):
    data = load_json("results_fetch.json", {}) or {}
    watch_url = data.get("watch_url", "")
    all_embeds = list(data.get("all_embeds", []))
    servers = {}
    detail = {"streamvid": [], "yt_dlp": [], "playwright": None, "nova_postjs": None}

    def add(urls, method):
        for u in urls or []:
            if u and MEDIA_RE.match(u):
                servers.setdefault(u, set()).add(method)

    add(data.get("direct_servers", []), "nova-static-chain")

    # --- streamvid (real library CLI) ---
    for embed in all_embeds[:8]:
        code, out = run_cmd(["streamvid", embed], timeout=90)
        urls = MEDIA_RE.findall(out)
        detail["streamvid"].append({"embed": embed, "rc": code, "urls": urls,
                                    "output_tail": out[-600:]})
        add(urls, "streamvid")
        log("streamvid", embed, "rc=", code, "urls=", len(urls))

    # --- yt-dlp ---
    for target in ([watch_url] if watch_url else []) + all_embeds[:6]:
        code, out = run_cmd(["yt-dlp", "-g", "--no-warnings", "--socket-timeout", "15", target], timeout=90)
        urls = [ln.strip() for ln in out.splitlines() if MEDIA_RE.match(ln.strip())]
        detail["yt_dlp"].append({"target": target, "rc": code, "urls": urls,
                                 "output_tail": out[-600:]})
        add(urls, "yt-dlp")
        log("yt-dlp", target, "rc=", code, "urls=", len(urls))

    # --- Playwright sniff (stage-5 equivalent) ---
    if watch_url:
        try:
            pw_result, pw_html = playwright_sniff(watch_url)
            detail["playwright"] = pw_result
            add(pw_result["media_requests"], "playwright-sniff")
            save("watch_postjs.html", pw_html)
            log("playwright media requests:", len(pw_result["media_requests"]),
                "labels:", len(pw_result["labels"]))
            if pw_html:
                scan = static_scan(pw_html, watch_url)
                detail["nova_postjs"] = scan
                add(scan["direct"] + scan["stage2"] + scan["tier13"], "nova-postjs-chain")
                new_embeds = [u for u in scan["embeds"] if u not in all_embeds]
                log("post-JS new embeds:", len(new_embeds))
                for embed in new_embeds[:8]:
                    try:
                        html, final_url, _ = fetch(embed)
                        scan2 = static_scan(html, final_url)
                        add(scan2["direct"] + scan2["stage2"] + scan2["tier13"],
                            "nova-postjs-chain")
                    except Exception as exc:  # noqa: BLE001
                        log("post-JS embed fetch failed", embed, exc)
                    code, out = run_cmd(["streamvid", embed], timeout=90)
                    add(MEDIA_RE.findall(out), "streamvid")
                    detail["streamvid"].append({"embed": embed, "rc": code,
                                                "urls": MEDIA_RE.findall(out),
                                                "output_tail": out[-600:]})
                if new_embeds:
                    all_embeds += new_embeds
                    save("embeds.txt", "\n".join(all_embeds) + "\n")
            harvested = pw_result.get("harvested_embeds") or []
            harv_urls = []
            for h in harvested:
                u = h.get("url") if isinstance(h, dict) else None
                if u and u not in all_embeds and u not in harv_urls:
                    harv_urls.append(u)
            log("harvested ?x= embeds:", len(harv_urls))
            for embed in harv_urls[:10]:
                try:
                    htmlx, finalx, _ = fetch(embed)
                    scanx = static_scan(htmlx, finalx)
                    add(scanx["direct"] + scanx["stage2"] + scanx["tier13"], "nova-postjs-chain")
                except Exception as exc:  # noqa: BLE001
                    log("harvested embed fetch failed", embed, exc)
                code, out = run_cmd(["streamvid", embed], timeout=90)
                found = MEDIA_RE.findall(out)
                add(found, "streamvid")
                detail["streamvid"].append({"embed": embed, "rc": code, "urls": found,
                                             "output_tail": out[-600:]})
            if harv_urls:
                all_embeds = harv_urls + [u for u in all_embeds if u not in harv_urls]
                save("embeds.txt", "\n".join(all_embeds) + "\n")
        except Exception as exc:  # noqa: BLE001
            detail["playwright"] = {"error": str(exc)}
            log("playwright failed:", exc)

    # --- MoonGetter JVM harness results (separate workflow step) ---
    mg = load_json("moongetter-results.json", None)
    if isinstance(mg, list):
        detail["moonggetter"] = mg
        for entry in mg:
            if isinstance(entry, dict):
                add(entry.get("videos", []), "moonggetter")
    else:
        detail["moonggetter"] = None

    # --- playback verification: fetch each server the way Nova's own player
    # does (ExoPlayer + ProxyHeaders: browser UA, Referer = origin embed page).
    pw_entry = detail.get("playwright") or {}
    origin_of = {}
    if isinstance(pw_entry, dict):
        for v in pw_entry.get("embed_visits", []) or []:
            if isinstance(v, dict):
                for mu in v.get("media", []) or []:
                    origin_of.setdefault(mu, v.get("url"))
    playback = {}
    for url in list(servers.keys())[:20]:
        referer = origin_of.get(url) or watch_url
        verdict = {"playable": False, "via": None, "attempts": [], "referer_used": referer}
        for label, hdrs in (("bare", {}), ("nova-referer", {"Referer": referer})):
            try:
                resp = requests.get(url, headers={"User-Agent": UA, **hdrs},
                                    timeout=20, stream=True)
                chunk = next(resp.iter_content(4096), b"") or b""
                head = chunk.decode("utf-8", "ignore")
                is_extm3u = "#EXTM3U" in head
                is_video = (resp.headers.get("content-type") or "").startswith("video/")
                ok = resp.status_code == 200 and (is_extm3u or is_video)
                verdict["attempts"].append({"via": label, "status": resp.status_code,
                                            "extm3u": is_extm3u, "ok": ok,
                                            "ctype": (resp.headers.get("content-type") or "")[:60],
                                            "body": head[:160]})
                resp.close()
                if ok:
                    verdict["playable"] = True
                    verdict["via"] = label
                    break
            except Exception as exc:  # noqa: BLE001
                verdict["attempts"].append({"via": label, "error": str(exc)[:160]})
        if not verdict["playable"]:
            bp = (pw_entry.get("browser_playback") or {}).get(url) or {}
            bp_ok = bp.get("status") == 200 and bp.get("extm3u")
            verdict["attempts"].append({"via": "browser-session", "status": bp.get("status"),
                                        "extm3u": bool(bp.get("extm3u")), "ok": bp_ok})
            if bp_ok:
                verdict["playable"] = True
                verdict["via"] = "browser-session"
        playback[url] = verdict
        log("playback", urlparse(url).netloc, verdict["playable"], verdict["via"])
    detail["playback"] = playback

    # --- app listing simulation: would Nova list each embed as its own
    # server row (label + playable media), and via which stage?
    visit_by_url = {}
    harv_by_url = {}
    if isinstance(pw_entry, dict):
        for v in pw_entry.get("embed_visits", []) or []:
            if isinstance(v, dict) and v.get("url"):
                visit_by_url[v["url"]] = v
        for h in pw_entry.get("harvested_embeds", []) or []:
            if isinstance(h, dict) and h.get("url"):
                harv_by_url[h["url"]] = h
    fetch_scans = data.get("embed_scans") or {}
    app_listing = []
    for embed in all_embeds:
        v = visit_by_url.get(embed) or {}
        h = harv_by_url.get(embed) or {}
        scan = fetch_scans.get(embed) or {}
        static_hits = 0
        if isinstance(scan, dict):
            static_hits = len(scan.get("direct", []) or []) + len(scan.get("stage2", []) or []) \
                + len(scan.get("tier13", []) or [])
        media = v.get("media") or []
        label = h.get("srv") or v.get("srv") or urlparse(embed).netloc
        poll_media = []
        if isinstance(pw_entry, dict):
            ifr_hist = pw_entry.get("iframe_history") or []
            ifr_keys = {urlparse(u).netloc + urlparse(u).path for u in ifr_hist}
            if (urlparse(embed).netloc + urlparse(embed).path) in ifr_keys:
                poll_media = pw_entry.get("media_requests") or []
        if media or poll_media:
            via, listed = "stage5-sniff", True
            if poll_media and not media:
                media = poll_media
        elif static_hits:
            via, listed = "nova-static", True
        else:
            via, listed = "none", False
        app_listing.append({"embed": embed, "label": label, "listed": listed,
                            "media_count": len(media), "static_hits": static_hits,
                            "via": via})
    detail["app_listing"] = app_listing

    final = {
        "playback": playback,
        "app_listing": app_listing,
        "watch_url": watch_url,
        "all_embeds": all_embeds,
        "servers": {u: sorted(ms) for u, ms in sorted(servers.items())},
        "detail": detail,
    }
    save_json("results.json", final)
    log("extract done: %d servers via %s" % (len(servers), sorted({m for ms in servers.values() for m in ms})))
    return 0


def phase_report(args):
    data = load_json("results.json", None)
    if data is None:
        data = load_json("results_fetch.json", {}) or {}
        data["servers"] = {u: ["nova-static-chain"] for u in data.get("direct_servers", [])}
        data["detail"] = {}
    mg_data = load_json("moongetter-results.json", None)
    if isinstance(mg_data, list):
        merged = {k: set(v) for k, v in (data.get("servers", {}) or {}).items()}
        for entry in mg_data:
            if isinstance(entry, dict):
                for u in entry.get("videos", []) or []:
                    if u and MEDIA_RE.match(u):
                        merged.setdefault(u, set()).add("moonggetter")
        data["servers"] = {k: sorted(v) for k, v in merged.items()}
        data.setdefault("detail", {})["moonggetter"] = mg_data
    servers = data.get("servers", {})
    embeds = data.get("all_embeds", [])
    playback_map = data.get("playback") or (data.get("detail") or {}).get("playback") or {}
    from collections import Counter
    host_counts = Counter(urlparse(u).netloc for u in embeds)
    lines = []
    lines.append("# BingeBox24 live extraction report")
    lines.append("")
    lines.append("- Watch page: %s" % data.get("watch_url", "?"))
    lines.append("- Embed URLs discovered: %d %s" % (len(embeds), dict(host_counts)))
    lines.append("- **Servers extracted: %d**" % len(servers))
    lines.append("")
    lines.append("## Servers")
    lines.append("")
    if servers:
        lines.append("| # | Server URL | Found by | Playable by app player |")
        lines.append("|---|---|---|---|")
        for i, (url, methods) in enumerate(sorted(servers.items()), 1):
            pbv = playback_map.get(url) or {}
            verdict = ("YES via " + str(pbv.get("via"))) if pbv.get("playable") else "no"
            lines.append("| %d | `%s` | %s | %s |" % (i, url, ", ".join(methods), verdict))
    else:
        lines.append("No direct media URLs extracted by any method on this run "
                     "(see per-method detail below).")
    lines.append("")
    if playback_map:
        lines.append("## Playback verification (Nova own-player headers)")
        lines.append("")
        lines.append("Each extracted server fetched the way Nova's player fetches it "
                     "(browser UA; Referer = origin embed page when needed).")
        lines.append("")
        for u in sorted(playback_map):
            v = playback_map.get(u) or {}
            short = u[:170] + ("..." if len(u) > 170 else "")
            lines.append("- `%s` host=%s playable=%s via=%s referer=%s attempts=%s" % (
                short, urlparse(u).netloc, v.get("playable"), v.get("via"),
                v.get("referer_used"), v.get("attempts")))
        lines.append("")
    listing = data.get("app_listing") or (data.get("detail") or {}).get("app_listing") or []
    if listing:
        lines.append("## Would the app list these as individual usable servers?")
        lines.append("")
        lines.append("| Embed | Label in app | Listed | Media | Static hits | Via |")
        lines.append("|---|---|---|---|---|---|")
        for e in listing:
            lines.append("| `%s` | %s | %s | %s | %s | %s |" % (
                e.get("embed"), e.get("label"), e.get("listed"),
                e.get("media_count"), e.get("static_hits"), e.get("via")))
        lines.append("")
    lines.append("## Embeds discovered")
    lines.append("")
    for u in embeds:
        lines.append("- `%s`" % u)
    detail = data.get("detail", {}) or {}
    lines.append("")
    lines.append("## Per-method detail")
    lines.append("")
    for tool in ("nova_postjs", "playwright", "moonggetter", "streamvid", "yt_dlp"):
        entry = detail.get(tool)
        if entry is None:
            lines.append("### %s\n\n_Not run / no results file._\n" % tool)
            continue
        lines.append("### %s\n" % tool)
        if tool == "playwright" and isinstance(entry, dict):
            lines.append("- media requests captured: %d" % len(entry.get("media_requests", [])))
            for u in entry.get("media_requests", [])[:20]:
                lines.append("  - `%s`" % u)
            labels = entry.get("labels", [])
            if labels:
                lines.append("- server-picker / play labels seen in DOM:")
                for lab in labels:
                    lines.append("  - %s" % lab.replace("\n", " / ")[:160])
            if entry.get("title") or entry.get("final_url"):
                lines.append("- page title: %s | final url: %s" % (entry.get("title"), entry.get("final_url")))
            for u in entry.get("iframes", [])[:12]:
                lines.append("- iframe: `%s`" % u)
            for u in entry.get("iframe_history", [])[:20]:
                lines.append("- iframe seen during polling: `%s`" % u)
            names = entry.get("server_names") or []
            if names:
                lines.append("- server names (%d): %s" % (len(names), ", ".join(str(x) for x in names)))
            for d in entry.get("harvest_debug", [])[:15]:
                if isinstance(d, dict):
                    lines.append("- harvest ?x=%s via=%s title=%r found=%s err=%s" % (
                        d.get("x"), d.get("via"), d.get("title"), d.get("found"), d.get("error")))
            for v in entry.get("embed_visits", [])[:12]:
                if isinstance(v, dict):
                    vmedia = v.get("media") or []
                    lines.append("- embed visit srv=%s title=%r media=%d url=`%s`" % (
                        v.get("srv"), v.get("title"), len(vmedia), v.get("url")))
                    for mu in vmedia[:3]:
                        lines.append("    media: `%s`" % mu[:220])
            for h in entry.get("harvested_embeds", [])[:15]:
                if isinstance(h, dict):
                    lines.append("- harvested ?x=%s srv=%s host=%s: `%s`" % (
                        h.get("x"), h.get("srv"), h.get("host"), h.get("url")))
            for ab in entry.get("api_bodies", [])[:15]:
                if isinstance(ab, dict):
                    lines.append("- api response %s %s body: `%s`" % (
                        ab.get("status"), ab.get("url"), (ab.get("body") or "")[:200]))
            sample = entry.get("inner_text_sample") or ""
            if sample:
                lines.append("- visible text sample:")
                lines.append("  ```")
                for ln in sample.splitlines()[:25]:
                    lines.append("  " + ln[:160])
                lines.append("  ```")
            for u in entry.get("interesting_requests", [])[:25]:
                lines.append("- api-ish request: `%s`" % u[:220])
            cl = entry.get("clickables", [])
            if cl:
                lines.append("- clickable texts (%d): %s" % (len(cl), "; ".join(sorted(set(cl))[:40])))
            for err in entry.get("errors", [])[:10]:
                lines.append("- page error: `%s`" % err[:240])
            if entry.get("error"):
                lines.append("- error: `%s`" % entry["error"][:500])
        elif tool == "moonggetter":
            if isinstance(entry, list):
                for e in entry:
                    if isinstance(e, dict):
                        lines.append("- `%s` identifier=%s videos=%s error=%s" % (
                            e.get("url"), e.get("identifier"), e.get("videos"),
                            (e.get("error") or "")[:200]))
                    else:
                        lines.append("- %s" % str(e)[:300])
            else:
                lines.append("- no results (harness step failed or was skipped; see job log)")
        elif tool == "nova_postjs" and isinstance(entry, dict):
            lines.append("- direct: %s" % entry.get("direct"))
            lines.append("- stage2: %s" % entry.get("stage2"))
            lines.append("- tier13: %s" % entry.get("tier13"))
            lines.append("- embeds: %s" % entry.get("embeds"))
        else:
            for item in entry if isinstance(entry, list) else []:
                target = item.get("embed") or item.get("target")
                lines.append("- `%s` rc=%s urls=%s" % (target, item.get("rc"), item.get("urls")))
                tail = (item.get("output_tail") or "").strip()
                if tail:
                    lines.append("  ```\n  %s\n  ```" % tail.replace("\n", "\n  ")[:900])
        lines.append("")
    report = "\n".join(lines)
    save("report.md", report)
    summary_path = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary_path:
        try:
            with open(summary_path, "a", encoding="utf-8") as fh:
                fh.write(report + "\n")
        except Exception:
            pass
    log(report)
    return 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--phase", choices=["fetch", "extract", "report"], required=True)
    parser.add_argument("--watch-url", default="")
    args = parser.parse_args()
    if args.phase == "fetch":
        return phase_fetch(args)
    if args.phase == "extract":
        return phase_extract(args)
    return phase_report(args)


if __name__ == "__main__":
    raise SystemExit(main())
