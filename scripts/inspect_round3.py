#!/usr/bin/env python3
"""Round 3: Click #btn-big-play on 1movies.stream (Sopranos TV + Hunger Games movie)
and dump the COMPLETE inline player script + AJAX response + server buttons + iframe URLs,
plus capture 123serieshd.org TV series episode/server wiring.
"""

import json
import os
import re
from playwright.sync_api import sync_playwright

UA = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
    "AppleWebKit/537.36 (KHTML, like Gecko) "
    "Chrome/131.0.0.0 Safari/537.36"
)
AD_RE = re.compile(
    r"(doubleclick|googlesyndication|adsterra|popads|analytics|googletagmanager|"
    r"recaptcha|sharethis|pushub|explmclk|luugy|rtmark|pippio|llvpn|adsco\.re|"
    r"histats|dtscout|dtscdn|lijit|tynt|33across|mrktmtrcs|crwdcntrl|yamaexchange|"
    r"antiadblocksystems|afders|createlouisville|wallabooks|1xbet|disqus)",
    re.I,
)
MEDIA_RE = re.compile(r"\.(?:m3u8|mpd|mp4|webm)(?:[?#]|$)", re.I)


def inspect_1movies(browser, label: str, url: str) -> dict:
    ctx = browser.new_context(user_agent=UA, ignore_https_errors=True)
    ctx.route("**/*", lambda route: route.abort() if AD_RE.search(route.request.url) else route.continue_())
    pg = ctx.new_page()
    res = {
        "label": label,
        "url": url,
        "status": 0,
        "full_player_js": "",
        "search_js": "",
        "xhrs": [],
        "server_list_html": "",
        "server_items": [],
        "clicks": [],
        "media": [],
        "errors": [],
    }

    def on_resp(resp):
        u = resp.url
        if AD_RE.search(u):
            return
        ct = (resp.headers.get("content-type") or "").lower()
        if MEDIA_RE.search(u) or "mpegurl" in ct or "dash+xml" in ct:
            res["media"].append({"url": u[:300], "status": resp.status, "ct": ct})
        rt = resp.request.resource_type
        if rt in ("xhr", "fetch") or "ajax" in u.lower():
            if "cdn-cgi/rum" in u.lower():
                return
            body = ""
            try:
                body = resp.text()[:2500]
            except Exception:
                pass
            res["xhrs"].append({
                "method": resp.request.method,
                "url": u[:300],
                "status": resp.status,
                "ct": ct,
                "post": (resp.request.post_data or "")[:400],
                "body": body,
            })

    pg.on("response", on_resp)
    try:
        r = pg.goto(url, wait_until="domcontentloaded", timeout=20000)
        res["status"] = r.status if r else 0
        pg.wait_for_timeout(2500)

        # Grab full un-truncated inline player script & live-search script
        scripts = pg.evaluate("""() => {
            let playerJs = '';
            let searchJs = '';
            for (const s of document.querySelectorAll('script:not([src])')) {
                const t = s.textContent || '';
                if (t.includes('btn-big-play') && t.includes('server-list')) playerJs = t;
                if (t.includes('search-result-pop') && t.includes('search-suggest')) searchJs = t;
            }
            return {playerJs, searchJs};
        }""")
        res["full_player_js"] = scripts["playerJs"][:10000]
        res["search_js"] = scripts["searchJs"][:4000]

        # Click #btn-big-play!
        btn = pg.locator("#btn-big-play").first
        if btn.count() > 0:
            btn.click(timeout=5000, force=True)
            pg.wait_for_timeout(4500)

        # Read populated #server-list and #iframe-embed
        after = pg.evaluate("""() => {
            const sl = document.getElementById('server-list');
            const ifr = document.getElementById('iframe-embed');
            const items = Array.from(document.querySelectorAll('#server-list a, #server-list button, .server-item, [data-embed], [data-link], [data-src]'))
                .slice(0, 20)
                .map(el => ({
                    tag: el.tagName,
                    text: (el.innerText || '').trim().slice(0, 50),
                    attrs: Object.fromEntries(Array.from(el.attributes).map(a => [a.name, a.value.slice(0, 220)]))
                }));
            return {
                serverListHtml: sl ? sl.outerHTML.slice(0, 3000) : '',
                iframeSrc: ifr ? (ifr.getAttribute('src') || '') : '',
                items
            };
        }""")
        res["server_list_html"] = after["serverListHtml"]
        res["iframe_after_play"] = after["iframeSrc"]
        res["server_items"] = after["items"]

        # Click each server item inside #server-list
        items = pg.locator("#server-list a, #server-list button")
        for i in range(min(items.count(), 6)):
            try:
                it = items.nth(i)
                name = (it.inner_text() or "").strip()
                bx = len(res["xhrs"])
                bm = len(res["media"])
                it.click(timeout=3000, force=True)
                pg.wait_for_timeout(3000)
                ifr_src = pg.evaluate("() => (document.getElementById('iframe-embed') || {}).src || ''")
                res["clicks"].append({
                    "name": name,
                    "iframe_src": ifr_src[:320],
                    "frames": [f.url[:280] for f in pg.frames if f.url.startswith("http") and f.url != pg.url][:6],
                    "new_xhrs": res["xhrs"][bx:bx + 4],
                    "new_media": res["media"][bm:bm + 4],
                })
            except Exception as ce:
                res["errors"].append(f"server[{i}]: {str(ce)[:140]}")
    except Exception as e:
        res["errors"].append(str(e)[:240])
    ctx.close()
    print(f"{label:18} | http={res['status']} js={len(res['full_player_js'])} servers={len(res['server_items'])} xhrs={len(res['xhrs'])} media={len(res['media'])}")
    return res


def inspect_123_tv(browser, url: str) -> dict:
    ctx = browser.new_context(user_agent=UA, ignore_https_errors=True)
    ctx.route("**/*", lambda route: route.abort() if AD_RE.search(route.request.url) else route.continue_())
    pg = ctx.new_page()
    res = {"url": url, "status": 0, "title": "", "xhrs": [], "server_buttons": [], "episode_buttons": [], "iframe_src": "", "custom_js": ""}
    def on_resp(resp):
        u = resp.url
        if AD_RE.search(u):
            return
        if "ajax" in u.lower() or resp.request.resource_type in ("xhr", "fetch"):
            if "cdn-cgi" in u.lower():
                return
            body = ""
            try:
                body = resp.text()[:2200]
            except Exception:
                pass
            res["xhrs"].append({"method": resp.request.method, "url": u[:300], "status": resp.status, "body": body})
    pg.on("response", on_resp)
    try:
        r = pg.goto(url, wait_until="domcontentloaded", timeout=20000)
        res["status"] = r.status if r else 0
        pg.wait_for_timeout(4500)
        res["title"] = pg.title()
        try:
            jr = ctx.request.get("https://123serieshd.org/assets/js/custom.js", timeout=8000)
            if jr.ok:
                res["custom_js"] = jr.text()[:8000]
        except Exception:
            pass
        dom = pg.evaluate("""() => {
            const ifr = document.getElementById('iframe-player');
            const sv = Array.from(document.querySelectorAll('.sv-item, [data-srv]')).slice(0, 10).map(el => ({
                text: (el.innerText || '').trim(),
                srv: el.getAttribute('data-srv') || '',
                id: el.getAttribute('data-id') || '',
            }));
            const ep = Array.from(document.querySelectorAll('[data-ep], [data-episode], .ep-item, .eps-item, a[data-ss]')).slice(0, 10).map(el => ({
                text: (el.innerText || '').trim().slice(0, 40),
                attrs: Object.fromEntries(Array.from(el.attributes).map(a => [a.name, a.value.slice(0, 160)]))
            }));
            return {iframeSrc: ifr ? (ifr.getAttribute('src') || '') : '', sv, ep};
        }""")
        res["iframe_src"] = dom["iframeSrc"]
        res["server_buttons"] = dom["sv"]
        res["episode_buttons"] = dom["ep"]
    except Exception as e:
        res["error"] = str(e)[:220]
    ctx.close()
    print(f"123series-tv       | http={res['status']} title={res['title'][:40]} sv={len(res['server_buttons'])} ep={len(res['episode_buttons'])} xhrs={len(res['xhrs'])}")
    return res


def main():
    out = {
        "one_movies": [
            inspect_1movies(None, "", "") if False else None
        ],
        "series123": None,
    }
    with sync_playwright() as p:
        b = p.chromium.launch(headless=True, args=["--no-sandbox", "--disable-dev-shm-usage"])
        out["one_movies"] = [
            inspect_1movies(b, "1movies-sopranos", "https://1movies.stream/watch-series/the-sopranos-1999-watch-online/"),
            inspect_1movies(b, "1movies-movie", "https://1movies.stream/watch-movie/the-hunger-games-sunrise-on-the-reaping-2026-watch-online/"),
        ]
        out["series123"] = inspect_123_tv(b, "https://123serieshd.org/series/mobland-50327/")
        b.close()

    os.makedirs("artifacts/site-inspect", exist_ok=True)
    with open("artifacts/site-inspect/round3.json", "w") as f:
        json.dump(out, f, indent=2)

    lines = ["# Round 3 — Exact `1movies.stream` Player JS + Server Clicks & `123serieshd.org` TV\n"]
    for m in out["one_movies"]:
        lines.append(f"## `{m['label']}` (`{m['status']}`)\n")
        lines.append(f"- `iframe_after_play`: `{m.get('iframe_after_play', '')}`")
        lines.append(f"- `server_items`: `{json.dumps(m['server_items'][:8])}`")
        lines.append(f"- `server_list_html`:\n```html\n{m['server_list_html'][:1800]}\n```")
        lines.append(f"- Clicks:")
        for c in m["clicks"]:
            lines.append(f"  - **{c['name']}** → iframe=`{c['iframe_src']}` frames=`{c['frames'][:3]}` media=`{len(c['new_media'])}`")
        lines.append(f"- XHRs ({len(m['xhrs'])}):")
        for x in m["xhrs"][:8]:
            lines.append(f"  - `{x['method']} {x['status']}` `{x['url']}` post=`{x['post'][:200]}` body=`{x['body'][:400]}`")
        lines.append(f"- Player JS (first 4000 chars):\n```js\n{m['full_player_js'][:4000]}\n```\n")
    s = out["series123"]
    lines.append(f"## `123serieshd.org` TV (`{s['status']}`, title=`{s['title']}`)\n")
    lines.append(f"- `iframe_src`: `{s['iframe_src']}`")
    lines.append(f"- `server_buttons`: `{json.dumps(s['server_buttons'][:8])}`")
    lines.append(f"- `episode_buttons`: `{json.dumps(s['episode_buttons'][:6])}`")
    lines.append(f"- XHRs ({len(s['xhrs'])}):")
    for x in s["xhrs"][:8]:
        lines.append(f"  - `{x['method']} {x['status']}` `{x['url']}` body=`{x['body'][:400]}`")
    lines.append(f"- `custom.js` (first 4000 chars):\n```js\n{s['custom_js'][:4000]}\n```\n")
    with open("artifacts/site-inspect/round3.md", "w") as f:
        f.write("\n".join(lines) + "\n")


if __name__ == "__main__":
    main()
