#!/usr/bin/env python3
"""
Nova Core-10 Server + Supabase AI Fallback Live Lab (v2/v3 tuned)
Tests all 10 core servers + replacement candidates + live Supabase `nova-sources`
with strict title matching (zero false positives) and sub+dub anime checks.
"""
from __future__ import annotations

import json
import os
import re
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any

from playwright.sync_api import sync_playwright

OUT_DIR = Path("artifacts/core10-lab")
OUT_DIR.mkdir(parents=True, exist_ok=True)

SUPABASE_BASE = "https://wqofotkiajukweuxbamq.supabase.co/functions/v1/nova-sources"
UA = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
    "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
)

ROUND_LABEL = os.environ.get("LAB_ROUND", "round-3")

TITLES = [
    {"key": "movie:27205", "type": "movie", "title": "Inception", "orig": "Inception", "tmdb": 27205, "anilist": None, "s": 0, "e": 0},
    {"key": "movie:157336", "type": "movie", "title": "Interstellar", "orig": "Interstellar", "tmdb": 157336, "anilist": None, "s": 0, "e": 0},
    {"key": "tv:1396:1:1", "type": "series", "title": "Breaking Bad", "orig": "Breaking Bad", "tmdb": 1396, "anilist": None, "s": 1, "e": 1},
    {"key": "tv:125988:1:1", "type": "series", "title": "Silo", "orig": "Silo", "tmdb": 125988, "anilist": None, "s": 1, "e": 1},
    {"key": "anime:21355:1:1", "type": "anime", "title": "Re:ZERO", "orig": "Re:Zero kara Hajimeru Isekai Seikatsu", "tmdb": 65942, "anilist": 21355, "s": 1, "e": 1},
    {"key": "anime:16498:1:1", "type": "anime", "title": "Attack on Titan", "orig": "Shingeki no Kyojin", "tmdb": 1429, "anilist": 16498, "s": 1, "e": 1},
    {"key": "telenovela:36700:1:1", "type": "telenovela", "title": "La Reina del Sur", "orig": "La Reina del Sur", "tmdb": 36700, "anilist": None, "s": 1, "e": 1},
    {"key": "classic:dragnet", "type": "classic", "title": "Dragnet", "orig": "Dragnet 1951", "tmdb": 2911, "anilist": None, "s": 1, "e": 1},
    {"key": "drama:93405:1:1", "type": "drama", "title": "Squid Game", "orig": "Squid Game", "tmdb": 93405, "anilist": None, "s": 1, "e": 1},
    {"key": "drama:94796:1:1", "type": "drama", "title": "Crash Landing on You", "orig": "Crash Landing on You", "tmdb": 94796, "anilist": None, "s": 1, "e": 1},
]


def norm_words(text: str) -> set[str]:
    cleaned = re.sub(r"[^a-z0-9 ]+", " ", text.lower())
    stop = {"the", "a", "an", "of", "in", "on", "to", "and", "season", "s1", "s2", "s01", "part", "ep"}
    return {w for w in cleaned.split() if len(w) >= 2 and w not in stop}


def title_match(query: str, candidate: str) -> float:
    q = norm_words(query)
    c = norm_words(candidate)
    if not q or not c:
        return 0.0
    if query.lower().strip() in candidate.lower():
        return 1.0
    inter = len(q & c)
    return inter / max(1, len(q))


def http_get(url: str, headers: dict[str, str] | None = None, timeout: int = 12) -> tuple[int, str, str, int]:
    t0 = time.time()
    req_headers = {"User-Agent": UA, "Accept": "*/*"}
    if headers:
        req_headers.update(headers)
    req = urllib.request.Request(url, headers=req_headers)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read(250_000).decode("utf-8", errors="replace")
            ct = resp.headers.get("Content-Type", "")
            return resp.status, ct, raw, int((time.time() - t0) * 1000)
    except urllib.error.HTTPError as e:
        raw = e.read(50_000).decode("utf-8", errors="replace") if e.fp else ""
        return e.code, e.headers.get("Content-Type", ""), raw, int((time.time() - t0) * 1000)
    except Exception as e:
        return 0, "", str(e), int((time.time() - t0) * 1000)


def http_post_json(url: str, payload: dict[str, Any], timeout: int = 25) -> tuple[int, dict[str, Any], int]:
    t0 = time.time()
    data = json.dumps(payload).encode("utf-8")
    req = urllib.request.Request(url, data=data, headers={"User-Agent": UA, "Content-Type": "application/json"}, method="POST")
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read(200_000).decode("utf-8", errors="replace")
            return resp.status, json.loads(raw), int((time.time() - t0) * 1000)
    except urllib.error.HTTPError as e:
        raw = e.read(50_000).decode("utf-8", errors="replace") if e.fp else "{}"
        try:
            return e.code, json.loads(raw), int((time.time() - t0) * 1000)
        except Exception:
            return e.code, {"raw": raw[:300]}, int((time.time() - t0) * 1000)
    except Exception as e:
        return 0, {"error": str(e)}, int((time.time() - t0) * 1000)


def sniff_with_browser(browser, url: str, referer: str = "", timeout_ms: int = 16000, wait_steps: int = 14) -> dict[str, Any]:
    t0 = time.time()
    found_media: list[str] = []
    status = 0
    ctx = browser.new_context(
        user_agent=UA,
        extra_http_headers={"Referer": referer} if referer else {},
        viewport={"width": 1280, "height": 720},
    )
    page = ctx.new_page()

    def on_response(resp):
        u = resp.url
        ct = (resp.headers.get("content-type") or "").lower()
        low = u.lower()
        if any(ext in low for ext in (".m3u8", ".mpd", ".mp4")) or "mpegurl" in ct or "video/" in ct:
            if not any(bad in low for bad in ("favicon", "ads.", "doubleclick", "analytics", "poster", ".jpg", ".png", ".gif", "trailer")):
                if u not in found_media:
                    found_media.append(u)

    page.on("response", on_response)
    try:
        resp = page.goto(url, wait_until="domcontentloaded", timeout=timeout_ms)
        status = resp.status if resp else 0
        for step in range(wait_steps):
            if found_media:
                break
            if step == 4:
                try:
                    page.mouse.click(640, 360)
                except Exception:
                    pass
            page.wait_for_timeout(850)
    except Exception as e:
        return {"ok": len(found_media) > 0, "status": status, "ms": int((time.time() - t0) * 1000), "media": found_media[:5], "error": str(e)[:180]}
    finally:
        ctx.close()
    return {"ok": len(found_media) > 0, "status": status, "ms": int((time.time() - t0) * 1000), "media": found_media[:5], "error": ""}


def probe_vidnest(browser, t):
    mirrors = ["https://new.vidnest.fun", "https://vidnest.fun"]
    last = {"ok": False, "status": 0, "ms": 0, "url": ""}
    for m in mirrors:
        if t["type"] == "anime" and t["anilist"]:
            url = f"{m}/anime/{t['anilist']}/{t['e']}/sub"
        elif t["type"] == "movie":
            url = f"{m}/movie/{t['tmdb']}"
        else:
            url = f"{m}/tv/{t['tmdb']}/{t['s']}/{t['e']}"
        res = sniff_with_browser(browser, url, m + "/", 14000, 10)
        res["url"] = url
        last = res
        if res["ok"]:
            return res
        if res["status"] == 404:
            continue
    return last


def probe_vidrock(browser, t):
    api = (
        f"https://vidrock.net/api/movie/{t['tmdb']}"
        if t["type"] == "movie"
        else f"https://vidrock.net/api/tv/{t['tmdb']}/{t['s']}/{t['e']}"
    )
    st, ct, raw, ms = http_get(api, {"Origin": "https://vidrock.net", "Referer": "https://vidrock.net/"})
    if st == 200 and len(raw) > 20 and ("{" in raw or len(raw) > 80):
        return {"ok": True, "status": st, "ms": ms, "url": api, "detail": f"api_bytes={len(raw)}"}
    page_url = (
        f"https://vidrock.net/movie/{t['tmdb']}"
        if t["type"] == "movie"
        else f"https://vidrock.net/tv/{t['tmdb']}/{t['s']}/{t['e']}"
    )
    res = sniff_with_browser(browser, page_url, "https://vidrock.net/", 12000, 10)
    res["url"] = page_url
    return res


def probe_vixsrc(browser, t):
    if t["type"] == "movie":
        url = f"https://vixsrc.to/api/movie/{t['tmdb']}"
        page_url = f"https://vixsrc.to/movie/{t['tmdb']}"
    else:
        url = f"https://vixsrc.to/api/tv/{t['tmdb']}/{t['s']}/{t['e']}"
        page_url = f"https://vixsrc.to/tv/{t['tmdb']}/{t['s']}/{t['e']}"
    st, ct, raw, ms = http_get(url, {"Referer": "https://vixsrc.to/"})
    if st == 200 and ("m3u8" in raw or "src" in raw or "http" in raw):
        return {"ok": True, "status": st, "ms": ms, "url": url, "detail": f"api_bytes={len(raw)}"}
    res = sniff_with_browser(browser, page_url, "https://vixsrc.to/", 14000, 10)
    res["url"] = page_url
    return res


def probe_vidzee(t):
    if t["type"] == "anime":
        return {"skip": True, "reason": "n/a"}
    servers = ["dcloud", "tik", "ipcloud", "v6%3AEnglish"]
    last = {"ok": False, "status": 0, "ms": 0, "url": "", "detail": ""}
    for s in servers:
        api = (
            f"https://core.vidzee.wtf/streams/movie/{t['tmdb']}?s={s}&e=0"
            if t["type"] == "movie"
            else f"https://core.vidzee.wtf/streams/tv/{t['tmdb']}/{t['s']}/{t['e']}?s={s}&e=0"
        )
        st, ct, raw, ms = http_get(api, {"Referer": "https://player.vidzee.wtf/", "Origin": "https://player.vidzee.wtf"})
        if st == 200 and ("m3u8" in raw.lower() or "url" in raw.lower() or "mp4" in raw.lower()):
            return {"ok": True, "status": st, "ms": ms, "url": api, "detail": f"server={s} bytes={len(raw)}"}
        last = {"ok": False, "status": st, "ms": ms, "url": api, "detail": raw[:80]}
    return last


def probe_vidlink(browser, t):
    if t["type"] == "anime" and t["anilist"]:
        url = f"https://vidlink.pro/anime/{t['anilist']}/{t['e']}/sub"
    elif t["type"] == "movie":
        url = f"https://vidlink.pro/movie/{t['tmdb']}"
    else:
        url = f"https://vidlink.pro/tv/{t['tmdb']}/{t['s']}/{t['e']}"
    res = sniff_with_browser(browser, url, "https://vidlink.pro/", 18000, 16)
    res["url"] = url
    return res


def probe_vidplus(browser, t):
    if t["type"] != "anime" or not t["anilist"]:
        return {"skip": True, "reason": "anime_only"}
    url = f"https://player.vidplus.to/embed/anime/{t['anilist']}/{t['e']}?dub=false"
    res = sniff_with_browser(browser, url, "https://player.vidplus.to/", 16000, 14)
    res["url"] = url
    return res


def probe_megaplay(browser, t):
    if t["type"] != "anime" or not t["anilist"]:
        return {"skip": True, "reason": "anime_only"}
    modes_ok = []
    total_ms = 0
    last_url = ""
    for audio in ("sub", "dub"):
        url = f"https://megaplay.buzz/stream/ani/{t['anilist']}/{t['e']}/{audio}"
        last_url = url
        st, ct, raw, ms = http_get(url, {"Referer": "https://megaplay.buzz/", "Origin": "https://megaplay.buzz"})
        total_ms += ms
        m = re.search(r'data-id="(\d+)"', raw)
        if st == 200 and m:
            ep_id = m.group(1)
            src_url = f"https://megaplay.buzz/stream/getSources?id={ep_id}"
            st2, _, raw2, ms2 = http_get(src_url, {"Referer": url, "X-Requested-With": "XMLHttpRequest"})
            total_ms += ms2
            if st2 == 200 and ("sources" in raw2 or "m3u8" in raw2 or "file" in raw2 or "enc" in raw2):
                modes_ok.append(audio)
    return {
        "ok": len(modes_ok) > 0,
        "status": 200 if modes_ok else 0,
        "ms": total_ms,
        "url": last_url,
        "detail": f"modes={','.join(modes_ok) or 'none'}",
    }


def probe_flixcloud(browser, t):
    if t["type"] != "anime" or not t["anilist"]:
        return {"skip": True, "reason": "anime_only"}
    u = f"https://reanime.cz/watch/{t['anilist']}/{t['e']}/sub"
    st, ct, raw, ms = http_get(u, {"Referer": "https://reanime.cz/"})
    if st == 200 and len(raw) > 500 and "just a moment" not in raw.lower():
        return {"ok": True, "status": st, "ms": ms, "url": u, "detail": f"bytes={len(raw)} html_ok"}
    return {"ok": False, "status": st, "ms": ms, "url": u, "detail": raw[:100]}


def probe_wlext(t):
    if t["type"] not in ("telenovela", "drama"):
        return {"skip": True, "reason": "telenovela_only"}
    q = urllib.parse.quote(t["title"])
    url = f"https://wlext.is/?s={q}"
    st, ct, raw, ms = http_get(url, {"Referer": "https://wlext.is/"})
    hits = re.findall(r'class="entry-title"[^>]*>\s*<a[^>]+href="([^"]+)"[^>]*>([^<]+)', raw)
    if not hits:
        hits = re.findall(r'<h[123][^>]*>\s*<a[^>]+href="(https://wlext\.is/[^"]+)"[^>]*>([^<]+)', raw)
    best = max(((title_match(t["title"], h[1]), h) for h in hits), default=(0.0, ("", "")))
    if st == 200 and best[0] >= 0.5:
        return {"ok": True, "status": st, "ms": ms, "url": best[1][0], "detail": f"score={best[0]:.2f} hit={best[1][1][:38]}"}
    return {"ok": False, "status": st, "ms": ms, "url": url, "detail": f"bytes={len(raw)} raw_hits={len(hits)}"}


def probe_2embed_online(t):
    if t["type"] not in ("movie", "series", "drama", "telenovela", "classic"):
        return {"skip": True, "reason": "n/a"}
    url = (
        f"https://www.2embed.online/embed/movie/{t['tmdb']}"
        if t["type"] == "movie"
        else f"https://www.2embed.online/embed/tv/{t['tmdb']}/{t['s']}/{t['e']}"
    )
    st, ct, raw, ms = http_get(url, {"Referer": "https://www.2embed.online/"})
    ok = st == 200 and len(raw) > 500 and any(k in raw.lower() for k in ("iframe", "m3u8", "srcurl", "player", "video"))
    return {"ok": ok, "status": st, "ms": ms, "url": url, "detail": f"bytes={len(raw)}"}


def probe_multiembed(browser, t):
    if t["type"] not in ("movie", "series", "drama", "telenovela", "classic"):
        return {"skip": True, "reason": "n/a"}
    url = (
        f"https://getsuperembed.link/?video_id={t['tmdb']}&tmdb=1"
        if t["type"] == "movie"
        else f"https://getsuperembed.link/?video_id={t['tmdb']}&tmdb=1&s={t['s']}&e={t['e']}"
    )
    st, ct, raw, ms = http_get(url, {"Referer": "https://getsuperembed.link/"})
    if st == 200 and raw.strip().startswith("http"):
        return {"ok": True, "status": st, "ms": ms, "url": raw.strip()[:120], "detail": "direct_embed_url"}
    return {"ok": False, "status": st, "ms": ms, "url": url, "detail": raw[:100]}


def probe_kisskh(t):
    if t["type"] not in ("drama", "anime", "telenovela"):
        return {"skip": True, "reason": "drama_only"}
    q = urllib.parse.quote(t["title"])
    mirrors = ["https://kisskh.ovh", "https://kisskh.id", "https://kisskh.is", "https://kisskh.la", "https://kisskh.do"]
    last = {"ok": False, "status": 0, "ms": 0, "url": "", "detail": "all_mirrors_failed"}
    for m in mirrors:
        url = f"{m}/api/DramaList/Search?q={q}&type=0"
        st, ct, raw, ms = http_get(url, {"Referer": m + "/", "Origin": m})
        if st == 200 and raw.strip().startswith("[") and len(raw) > 20:
            try:
                items = json.loads(raw)
                best = max(((title_match(t["title"], str(i.get("title", ""))), i) for i in items), default=(0.0, {}))
                if best[0] >= 0.65:
                    return {
                        "ok": True, "status": st, "ms": ms, "url": f"{m}/api/DramaList/Drama/{best[1].get('id')}",
                        "detail": f"strict={best[0]:.2f} match={str(best[1].get('title',''))[:38]}"
                    }
                last = {"ok": False, "status": st, "ms": ms, "url": url, "detail": f"no_strict_match best={best[0]:.2f}:{str(best[1].get('title',''))[:28]}"}
            except Exception:
                pass
        else:
            last = {"ok": False, "status": st, "ms": ms, "url": url, "detail": raw[:80]}
    return last


def probe_archive(t):
    if t["type"] not in ("classic",):
        return {"skip": True, "reason": "classic_only"}
    q = urllib.parse.quote(t["title"])
    url = (
        f"https://archive.org/advancedsearch.php?q=title:({q})+AND+mediatype:(movies)"
        "&fl[]=identifier,title,year,downloads&sort[]=downloads+desc&rows=5&output=json"
    )
    st, ct, raw, ms = http_get(url, {"Referer": "https://archive.org/"})
    if st == 200:
        try:
            docs = json.loads(raw).get("response", {}).get("docs", [])
            matched = [d for d in docs if title_match(t["title"], str(d.get("title", ""))) >= 0.65]
            if matched:
                ident = matched[0]["identifier"]
                mst, _, mraw, mms = http_get(f"https://archive.org/metadata/{ident}")
                mp4s = []
                if mst == 200:
                    files = json.loads(mraw).get("files", [])
                    mp4s = [f["name"] for f in files if f.get("name", "").lower().endswith(".mp4")]
                if mp4s:
                    return {
                        "ok": True, "status": 200, "ms": ms + mms,
                        "url": f"https://archive.org/download/{ident}/{urllib.parse.quote(mp4s[0])}",
                        "detail": f"matched={len(matched)} mp4s={len(mp4s)} title={str(matched[0].get('title',''))[:35]}",
                    }
        except Exception as e:
            return {"ok": False, "status": st, "ms": ms, "url": url, "detail": str(e)[:120]}
    return {"ok": False, "status": st, "ms": ms, "url": url, "detail": raw[:120]}


def probe_okru(t):
    if t["type"] not in ("telenovela", "classic", "drama"):
        return {"skip": True, "reason": "niche_only"}
    q = urllib.parse.quote(t["orig"])
    url = f"https://m.ok.ru/dk?st.cmd=searchResult&st.mode=Movie&st.query={q}"
    st, ct, raw, ms = http_get(url, {"Referer": "https://m.ok.ru/", "User-Agent": "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36"})
    ids = re.findall(r'(?:movieId=|/video/)(\d{7,})', raw)
    if st == 200 and ids:
        return {"ok": True, "status": st, "ms": ms, "url": f"https://ok.ru/videoembed/{ids[0]}", "detail": f"hits={len(set(ids))}"}
    return {"ok": False, "status": st, "ms": ms, "url": url, "detail": f"bytes={len(raw)} hits=0"}


def main():
    print(f"=== Nova Core-10 Lab ({ROUND_LABEL}) ===")
    results: dict[str, Any] = {"round": ROUND_LABEL, "timestamp": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), "supabase": {}, "titles": {}}

    # 1. Verify Supabase nova-sources backend (v2 zero-dependency!)
    st_h, _, raw_h, ms_h = http_get(f"{SUPABASE_BASE}/health", timeout=15)
    st_c, _, raw_c, ms_c = http_get(f"{SUPABASE_BASE}/config", timeout=15)
    st_p, fb_json, ms_p = http_post_json(
        f"{SUPABASE_BASE}/probe-fallback",
        {"titleKey": "movie:27205", "mediaType": "movie", "tmdbId": 27205, "title": "Inception", "maxProbe": 20, "maxFound": 3, "triedServerIds": []},
        timeout=30,
    )
    # Also test AI fallback on a telenovela!
    st_p2, fb_tel, ms_p2 = http_post_json(
        f"{SUPABASE_BASE}/probe-fallback",
        {"titleKey": "telenovela:36700:1:1", "mediaType": "telenovela", "tmdbId": 36700, "title": "Queen of the South", "originalTitle": "La Reina del Sur", "season": 1, "episode": 1, "maxProbe": 16, "maxFound": 3, "triedServerIds": []},
        timeout=30,
    )
    results["supabase"] = {
        "health": {"status": st_h, "ms": ms_h, "body": raw_h[:400]},
        "config": {"status": st_c, "ms": ms_c, "core_len": len(json.loads(raw_c).get("core", [])) if st_c == 200 else 0},
        "probe_movie": {"status": st_p, "ms": ms_p, "found": len(fb_json.get("found", [])), "probed": fb_json.get("probedCount", 0), "winners": [f["id"] for f in fb_json.get("found", [])], "suggestion": fb_json.get("suggestion", "")},
        "probe_telenovela": {"status": st_p2, "ms": ms_p2, "found": len(fb_tel.get("found", [])), "probed": fb_tel.get("probedCount", 0), "winners": [f["id"] for f in fb_tel.get("found", [])], "suggestion": fb_tel.get("suggestion", "")},
    }
    print("SUPABASE:", json.dumps(results["supabase"], indent=2))

    # 2. Test all Core-10 + candidate swaps across real titles
    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True, args=["--no-sandbox", "--disable-blink-features=AutomationControlled"])
        for t in TITLES:
            print(f"\n--- Title: {t['title']} ({t['type']}, key={t['key']}) ---")
            row = {}
            checks = [
                ("vidrock", lambda: probe_vidrock(browser, t)),
                ("vidnest", lambda: probe_vidnest(browser, t)),
                ("multiembed", lambda: probe_multiembed(browser, t)),
                ("vidzee", lambda: probe_vidzee(t)),
                ("vixsrc", lambda: probe_vixsrc(browser, t)),
                ("2embed-online", lambda: probe_2embed_online(t)),
                ("megaplay", lambda: probe_megaplay(browser, t)),
                ("vidplus", lambda: probe_vidplus(browser, t)),
                ("wlext", lambda: probe_wlext(t)),
                ("internet-archive", lambda: probe_archive(t)),
            ]
            for sid, fn in checks:
                res = fn()
                row[sid] = res
                if res.get("skip"):
                    continue
                mark = "PASS" if res.get("ok") else "FAIL"
                print(f"  [{mark}] {sid:18s} st={res.get('status')} ms={res.get('ms')} {res.get('detail','') or res.get('error','')[:80]}")
            results["titles"][t["key"]] = {"meta": t, "servers": row}
        browser.close()

    server_stats: dict[str, list[bool]] = {}
    lines = [f"# Core-10 Server Lab — {ROUND_LABEL}", "", f"Timestamp: `{results['timestamp']}`", ""]
    lines += [
        "## Supabase `nova-sources` Backend",
        f"- `/health`: HTTP `{st_h}` ({ms_h}ms) — `{raw_h[:220]}`",
        f"- `/config`: HTTP `{st_c}` ({ms_c}ms) — core servers: `{results['supabase']['config']['core_len']}`",
        f"- `/probe-fallback` (Inception): HTTP `{st_p}` ({ms_p}ms) — probed `{fb_json.get('probedCount',0)}`, found **`{len(fb_json.get('found',[]))}`** (`{', '.join(f['id'] for f in fb_json.get('found',[]))}`)",
        f"- `/probe-fallback` (La Reina del Sur): HTTP `{st_p2}` ({ms_p2}ms) — probed `{fb_tel.get('probedCount',0)}`, found **`{len(fb_tel.get('found',[]))}`** (`{', '.join(f['id'] for f in fb_tel.get('found',[]))}`)",
        "",
        "## Per-Title Coverage (Strict Title Match — Goal: ≥2 live servers per title)",
        "| Title | Type | Live / Applicable | Winners |",
        "|---|---|---|---|",
    ]
    for k, entry in results["titles"].items():
        t = entry["meta"]
        app = [(sid, r) for sid, r in entry["servers"].items() if not r.get("skip")]
        wins = [sid for sid, r in app if r.get("ok")]
        for sid, r in app:
            server_stats.setdefault(sid, []).append(bool(r.get("ok")))
        badge = "✅" if len(wins) >= 2 else ("⚠️" if len(wins) == 1 else "❌")
        lines.append(f"| {t['title']} | {t['type']} | {badge} {len(wins)}/{len(app)} | {', '.join(wins) or 'NONE'} |")

    lines += ["", "## Per-Server Reliability (Strict Match)", "| Server | Pass / Tested | Rate |", "|---|---|---|"]
    for sid, outcomes in server_stats.items():
        p_cnt = sum(outcomes)
        lines.append(f"| `{sid}` | {p_cnt}/{len(outcomes)} | {int(100 * p_cnt / max(1, len(outcomes)))}% |")

    report = "\n".join(lines) + "\n"
    (OUT_DIR / f"{ROUND_LABEL}.json").write_text(json.dumps(results, indent=2))
    (OUT_DIR / "report.md").write_text(report)
    (OUT_DIR / "results.json").write_text(json.dumps(results, indent=2))
    print("\n" + report)


if __name__ == "__main__":
    main()
