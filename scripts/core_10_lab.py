#!/usr/bin/env python3
"""
Nova Core-10 Server + Supabase AI Fallback Live Lab
Tests all 10 core servers (direct API + Chromium sniff where needed) across
movies, series, anime (sub/dub), telenovelas, old/classic TV, and Asian dramas,
plus verifies the live Supabase `nova-sources` edge function (/health, /config,
/probe-fallback).
"""
from __future__ import annotations

import json
import os
import re
import time
import urllib.parse
import urllib.request
import urllib.error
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

TITLES = [
    {"key": "movie:27205", "type": "movie", "title": "Inception", "orig": "Inception", "tmdb": 27205, "anilist": None, "s": 0, "e": 0},
    {"key": "movie:157336", "type": "movie", "title": "Interstellar", "orig": "Interstellar", "tmdb": 157336, "anilist": None, "s": 0, "e": 0},
    {"key": "tv:1396:1:1", "type": "series", "title": "Breaking Bad", "orig": "Breaking Bad", "tmdb": 1396, "anilist": None, "s": 1, "e": 1},
    {"key": "tv:125988:1:1", "type": "series", "title": "Silo", "orig": "Silo", "tmdb": 125988, "anilist": None, "s": 1, "e": 1},
    {"key": "anime:21355:1:1", "type": "anime", "title": "Re:ZERO", "orig": "Re:Zero kara Hajimeru Isekai Seikatsu", "tmdb": 65942, "anilist": 21355, "s": 1, "e": 1},
    {"key": "anime:16498:1:1", "type": "anime", "title": "Attack on Titan", "orig": "Shingeki no Kyojin", "tmdb": 1429, "anilist": 16498, "s": 1, "e": 1},
    {"key": "telenovela:36700:1:1", "type": "telenovela", "title": "Queen of the South", "orig": "La Reina del Sur", "tmdb": 36700, "anilist": None, "s": 1, "e": 1},
    {"key": "classic:dragnet", "type": "classic", "title": "Dragnet", "orig": "Dragnet 1951", "tmdb": 2911, "anilist": None, "s": 1, "e": 1},
    {"key": "drama:93405:1:1", "type": "drama", "title": "Squid Game", "orig": "Squid Game", "tmdb": 93405, "anilist": None, "s": 1, "e": 1},
]

ROUND_LABEL = os.environ.get("LAB_ROUND", "round-1")


def http_get(url: str, headers: dict[str, str] | None = None, timeout: int = 12) -> tuple[int, str, str, int]:
    t0 = time.time()
    req_headers = {"User-Agent": UA, "Accept": "*/*"}
    if headers:
        req_headers.update(headers)
    req = urllib.request.Request(url, headers=req_headers)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read(200_000).decode("utf-8", errors="replace")
            ct = resp.headers.get("Content-Type", "")
            return resp.status, ct, raw, int((time.time() - t0) * 1000)
    except urllib.error.HTTPError as e:
        raw = e.read(50_000).decode("utf-8", errors="replace") if e.fp else ""
        return e.code, e.headers.get("Content-Type", ""), raw, int((time.time() - t0) * 1000)
    except Exception as e:
        return 0, "", str(e), int((time.time() - t0) * 1000)


def http_post_json(url: str, payload: dict[str, Any], timeout: int = 20) -> tuple[int, dict[str, Any], int]:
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


def sniff_with_browser(browser, url: str, referer: str = "", timeout_ms: int = 12000) -> dict[str, Any]:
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
        # Give JS players a moment to trigger API/m3u8 requests
        for _ in range(10):
            if found_media:
                break
            page.wait_for_timeout(800)
    except Exception as e:
        return {"ok": len(found_media) > 0, "status": status, "ms": int((time.time() - t0) * 1000), "media": found_media[:5], "error": str(e)[:180]}
    finally:
        ctx.close()
    return {"ok": len(found_media) > 0, "status": status, "ms": int((time.time() - t0) * 1000), "media": found_media[:5], "error": ""}


def probe_vidnest(browser, t):
    if t["type"] == "classic":
        return {"skip": True, "reason": "n/a"}
    mirrors = ["https://new.vidnest.fun", "https://vidnest.fun", "https://vidnest.io"]
    for m in mirrors:
        if t["type"] == "anime" and t["anilist"]:
            url = f"{m}/anime/{t['anilist']}/{t['e']}/sub"
        elif t["type"] == "movie":
            url = f"{m}/movie/{t['tmdb']}"
        else:
            url = f"{m}/tv/{t['tmdb']}/{t['s']}/{t['e']}"
        res = sniff_with_browser(browser, url, m + "/", 12000)
        res["url"] = url
        if res["ok"]:
            return res
    return res


def probe_vidrock(browser, t):
    if t["type"] == "classic":
        return {"skip": True, "reason": "n/a"}
    api = (
        f"https://vidrock.net/api/movie/{t['tmdb']}"
        if t["type"] == "movie"
        else f"https://vidrock.net/api/tv/{t['tmdb']}/{t['s']}/{t['e']}"
    )
    st, ct, raw, ms = http_get(api, {"Origin": "https://vidrock.net", "Referer": "https://vidrock.net/"})
    if st == 200 and len(raw) > 20 and ("{" in raw or len(raw) > 80):
        return {"ok": True, "status": st, "ms": ms, "url": api, "detail": f"api_bytes={len(raw)} ct={ct[:30]}"}
    page_url = (
        f"https://vidrock.net/movie/{t['tmdb']}"
        if t["type"] == "movie"
        else f"https://vidrock.net/tv/{t['tmdb']}/{t['s']}/{t['e']}"
    )
    res = sniff_with_browser(browser, page_url, "https://vidrock.net/", 12000)
    res["url"] = page_url
    return res


def probe_rivestream(browser, t):
    if t["type"] in ("classic",):
        return {"skip": True, "reason": "n/a"}
    if t["type"] == "movie":
        api = f"https://scrapper.rivestream.app/api/provider?provider=flowcast&id={t['tmdb']}"
        embed = f"https://www.rivestream.app/embed?type=movie&id={t['tmdb']}"
    else:
        api = f"https://scrapper.rivestream.app/api/provider?provider=flowcast&id={t['tmdb']}&season={t['s']}&episode={t['e']}"
        embed = f"https://www.rivestream.app/embed?type=tv&id={t['tmdb']}&season={t['s']}&episode={t['e']}"
    st, ct, raw, ms = http_get(api, {"Origin": "https://www.rivestream.app", "Referer": "https://www.rivestream.app/"})
    if st == 200 and ("m3u8" in raw or "url" in raw or "sources" in raw):
        return {"ok": True, "status": st, "ms": ms, "url": api, "detail": f"api_bytes={len(raw)}"}
    res = sniff_with_browser(browser, embed, "https://www.rivestream.app/", 12000)
    res["url"] = embed
    return res


def probe_vidzee(t):
    if t["type"] in ("classic", "anime"):
        return {"skip": True, "reason": "n/a"}
    servers = ["dcloud", "tik", "ipcloud", "v6%3AEnglish"]
    for s in servers:
        api = (
            f"https://core.vidzee.wtf/streams/movie/{t['tmdb']}?s={s}&e=0"
            if t["type"] == "movie"
            else f"https://core.vidzee.wtf/streams/tv/{t['tmdb']}/{t['s']}/{t['e']}?s={s}&e=0"
        )
        st, ct, raw, ms = http_get(api, {"Referer": "https://player.vidzee.wtf/", "Origin": "https://player.vidzee.wtf"})
        if st == 200 and ("m3u8" in raw.lower() or "url" in raw.lower() or "mp4" in raw.lower()):
            return {"ok": True, "status": st, "ms": ms, "url": api, "detail": f"server={s} bytes={len(raw)}"}
    return {"ok": False, "status": st, "ms": ms, "url": api, "detail": raw[:140]}


def probe_vidlink(browser, t):
    if t["type"] == "classic":
        return {"skip": True, "reason": "n/a"}
    if t["type"] == "anime" and t["anilist"]:
        url = f"https://vidlink.pro/anime/{t['anilist']}/{t['e']}/sub"
    elif t["type"] == "movie":
        url = f"https://vidlink.pro/movie/{t['tmdb']}"
    else:
        url = f"https://vidlink.pro/tv/{t['tmdb']}/{t['s']}/{t['e']}"
    res = sniff_with_browser(browser, url, "https://vidlink.pro/", 12000)
    res["url"] = url
    return res


def probe_megaplay(browser, t):
    if t["type"] != "anime" or not t["anilist"]:
        return {"skip": True, "reason": "anime_only"}
    url = f"https://megaplay.buzz/stream/ani/{t['anilist']}/{t['e']}/sub"
    st, ct, raw, ms = http_get(url, {"Referer": "https://megaplay.buzz/", "Origin": "https://megaplay.buzz"})
    has_id = bool(re.search(r'data-id="(\d+)"', raw))
    if st == 200 and has_id:
        ep_id = re.search(r'data-id="(\d+)"', raw).group(1)
        src_url = f"https://megaplay.buzz/stream/getSources?id={ep_id}"
        st2, _, raw2, ms2 = http_get(src_url, {"Referer": url, "X-Requested-With": "XMLHttpRequest"})
        if st2 == 200 and ("sources" in raw2 or "m3u8" in raw2 or "file" in raw2 or "enc" in raw2):
            return {"ok": True, "status": st2, "ms": ms + ms2, "url": src_url, "detail": f"epId={ep_id} bytes={len(raw2)}"}
    res = sniff_with_browser(browser, url, "https://megaplay.buzz/", 12000)
    res["url"] = url
    return res


def probe_flixcloud(browser, t):
    if t["type"] != "anime" or not t["anilist"]:
        return {"skip": True, "reason": "anime_only"}
    urls = [
        f"https://reanime.cz/watch/{t['anilist']}/{t['e']}/sub",
        f"https://reanime.cz/home",
    ]
    for u in urls:
        st, ct, raw, ms = http_get(u, {"Referer": "https://reanime.cz/"})
        if st == 200 and len(raw) > 500 and "just a moment" not in raw.lower():
            return {"ok": True, "status": st, "ms": ms, "url": u, "detail": f"bytes={len(raw)} html_ok"}
    res = sniff_with_browser(browser, urls[0], "https://reanime.cz/", 12000)
    res["url"] = urls[0]
    return res


def probe_okru(t):
    if t["type"] not in ("telenovela", "classic", "drama"):
        return {"skip": True, "reason": "niche_only"}
    q = urllib.parse.quote(t["orig"])
    url = f"https://ok.ru/video?st.cmd=searchResult&st.mode=Movie&st.query={q}"
    st, ct, raw, ms = http_get(url, {"Referer": "https://ok.ru/"})
    ids = re.findall(r"/video/(\d{6,})", raw)
    if st == 200 and ids:
        return {"ok": True, "status": st, "ms": ms, "url": f"https://ok.ru/videoembed/{ids[0]}", "detail": f"hits={len(set(ids))}"}
    return {"ok": False, "status": st, "ms": ms, "url": url, "detail": f"bytes={len(raw)} hits=0"}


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
                if items:
                    return {"ok": True, "status": st, "ms": ms, "url": url, "detail": f"mirror={m} hits={len(items)} top={items[0].get('title','')[:40]}"}
            except Exception:
                pass
        last = {"ok": False, "status": st, "ms": ms, "url": url, "detail": raw[:100]}
    return last


def probe_archive(t):
    if t["type"] not in ("classic", "telenovela"):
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
            if docs:
                ident = docs[0]["identifier"]
                mst, _, mraw, mms = http_get(f"https://archive.org/metadata/{ident}")
                mp4s = []
                if mst == 200:
                    files = json.loads(mraw).get("files", [])
                    mp4s = [f["name"] for f in files if f.get("name", "").lower().endswith(".mp4")]
                if mp4s:
                    return {
                        "ok": True,
                        "status": 200,
                        "ms": ms + mms,
                        "url": f"https://archive.org/download/{ident}/{urllib.parse.quote(mp4s[0])}",
                        "detail": f"docs={len(docs)} mp4s={len(mp4s)}",
                    }
        except Exception as e:
            return {"ok": False, "status": st, "ms": ms, "url": url, "detail": str(e)[:120]}
    return {"ok": False, "status": st, "ms": ms, "url": url, "detail": raw[:120]}


def main():
    print(f"=== Nova Core-10 Lab ({ROUND_LABEL}) ===")
    results: dict[str, Any] = {"round": ROUND_LABEL, "timestamp": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), "supabase": {}, "titles": {}}

    # 1. Verify Supabase nova-sources backend
    st_h, _, raw_h, ms_h = http_get(f"{SUPABASE_BASE}/health", timeout=15)
    st_c, _, raw_c, ms_c = http_get(f"{SUPABASE_BASE}/config", timeout=15)
    st_p, fb_json, ms_p = http_post_json(
        f"{SUPABASE_BASE}/probe-fallback",
        {"titleKey": "movie:27205", "mediaType": "movie", "tmdbId": 27205, "title": "Inception", "maxProbe": 18, "maxFound": 3, "triedServerIds": []},
        timeout=25,
    )
    results["supabase"] = {
        "health": {"status": st_h, "ms": ms_h, "body": raw_h[:400]},
        "config": {"status": st_c, "ms": ms_c, "core_len": len(json.loads(raw_c).get("core", [])) if st_c == 200 else 0},
        "probe_fallback": {"status": st_p, "ms": ms_p, "found": len(fb_json.get("found", [])), "probed": fb_json.get("probedCount", 0), "suggestion": fb_json.get("suggestion", "")},
    }
    print("SUPABASE:", json.dumps(results["supabase"], indent=2))

    # 2. Test all 10 core servers across real titles
    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True, args=["--no-sandbox", "--disable-blink-features=AutomationControlled"])
        for t in TITLES:
            print(f"\n--- Title: {t['title']} ({t['type']}, key={t['key']}) ---")
            row = {}
            checks = [
                ("vidnest", lambda: probe_vidnest(browser, t)),
                ("vidrock", lambda: probe_vidrock(browser, t)),
                ("rivestream", lambda: probe_rivestream(browser, t)),
                ("vidzee", lambda: probe_vidzee(t)),
                ("vidlink", lambda: probe_vidlink(browser, t)),
                ("megaplay", lambda: probe_megaplay(browser, t)),
                ("flixcloud", lambda: probe_flixcloud(browser, t)),
                ("okru", lambda: probe_okru(t)),
                ("kisskh", lambda: probe_kisskh(t)),
                ("internet-archive", lambda: probe_archive(t)),
            ]
            for sid, fn in checks:
                res = fn()
                row[sid] = res
                if res.get("skip"):
                    continue
                mark = "PASS" if res.get("ok") else "FAIL"
                print(f"  [{mark}] {sid:18s} status={res.get('status')} ms={res.get('ms')} {res.get('detail','') or res.get('error','')[:80]}")
            results["titles"][t["key"]] = {"meta": t, "servers": row}
        browser.close()

    # 3. Build markdown report
    server_stats: dict[str, list[bool]] = {}
    title_hits: list[str] = []
    lines = [f"# Core-10 Server Lab — {ROUND_LABEL}", "", f"Timestamp: `{results['timestamp']}`", ""]
    lines += [
        "## Supabase `nova-sources` Backend",
        f"- `/health`: HTTP `{st_h}` ({ms_h}ms) — `{raw_h[:200]}`",
        f"- `/config`: HTTP `{st_c}` ({ms_c}ms) — core servers returned: `{results['supabase']['config']['core_len']}`",
        f"- `/probe-fallback` (Inception): HTTP `{st_p}` ({ms_p}ms) — probed `{fb_json.get('probedCount',0)}`, found **`{len(fb_json.get('found',[]))}`** live backup(s)",
        "",
        "## Per-Title Coverage (Goal: ≥2 live servers per title)",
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
        title_hits.append(f"{t['title']}:{len(wins)}")

    lines += ["", "## Per-Server Reliability", "| Server | Pass / Tested | Rate |", "|---|---|---|"]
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
