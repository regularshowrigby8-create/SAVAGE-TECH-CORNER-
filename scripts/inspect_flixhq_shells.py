#!/usr/bin/env python3
"""Deep read-only Playwright HTML + JS + XHR inspection of 1movies.stream, 123serieshd.org,
and the standalone embed targets (vidcore, vidfast.vc, vidsrcme.ru, vidsrc.in, vidsrc.to).

Captures:
  - Search form action & watch-page URL slug format
  - Server-selector button DOM & data-* attributes
  - Script src list & ajax/server/embed JS snippets
  - XHR / fetch endpoints, HTTP status, content-type, and truncated JSON/HTML samples
  - Iframe origins & detected HLS/DASH/MP4 URL patterns + MIME types
"""

import json
import os
import re
import urllib.parse
from playwright.sync_api import sync_playwright

UA = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
    "AppleWebKit/537.36 (KHTML, like Gecko) "
    "Chrome/131.0.0.0 Safari/537.36"
)
MEDIA_RE = re.compile(r"\.(?:m3u8|mpd|mp4|webm)(?:[?#]|$)", re.I)
AD_RE = re.compile(
    r"(doubleclick|googlesyndication|adsterra|popads|analytics|googletagmanager|"
    r"recaptcha|sharethis|pushub|explmclk|xml\.dlserve\.ai|gatekeeperconsent|delivrfy)",
    re.I,
)
INTERESTING_XHR_RE = re.compile(
    r"(ajax|episode|season|server|source|embed|get_link|stream|playlist|api/|/b/)",
    re.I,
)
CF_MARKERS = (
    "just a moment...",
    "cf-browser-verification",
    "challenges.cloudflare.com",
    "turnstile",
    "ddos-guard",
)

SHELL_SITES = [
    ("1movies", "https://1movies.stream/home", ["1Movies", "Vidmoly", "Vidcore"]),
    ("123serieshd", "https://123serieshd.org/home", ["UpCloud", "Vidsrc", "Vidfast"]),
]

EMBED_TARGETS = [
    ("vidcore-net", "https://vidcore.net/movie/550"),
    ("vidcore-org", "https://vidcore.org/embed/movie/550"),
    ("vidfast-vc", "https://vidfast.vc/movie/550"),
    ("vidsrcme-ru", "https://vidsrcme.ru/embed/movie/550"),
    ("vidsrc-in", "https://vidsrc.in/embed/movie/550"),
    ("vidsrc-to", "https://vidsrc.to/embed/movie/550"),
    ("1movies-tmdb", "https://1movies.stream/movie/550"),
    ("123series-tmdb", "https://123serieshd.org/movie/550"),
]


def short(text: str, n: int = 500) -> str:
    if not text:
        return ""
    return re.sub(r"\s+", " ", text).strip()[:n]


def inspect_shell(browser, name: str, home_url: str, server_names: list[str]) -> dict:
    info = {
        "name": name,
        "home_url": home_url,
        "home_status": 0,
        "home_final_url": "",
        "home_title": "",
        "cf_wall": False,
        "search_forms": [],
        "sample_links": [],
        "watch_url": "",
        "watch_status": 0,
        "watch_title": "",
        "scripts": [],
        "inline_js_hits": [],
        "server_buttons": [],
        "season_elements": [],
        "xhrs": [],
        "iframes": [],
        "media_urls": [],
        "server_clicks": [],
        "errors": [],
    }
    ctx = browser.new_context(user_agent=UA, ignore_https_errors=True)
    pg = ctx.new_page()

    def on_resp(resp):
        u = resp.url
        if AD_RE.search(u):
            return
        ct = (resp.headers.get("content-type") or "").lower()
        if MEDIA_RE.search(u) or "mpegurl" in ct or "dash+xml" in ct:
            entry = {"url": u[:260], "status": resp.status, "ct": ct}
            if entry not in info["media_urls"] and len(info["media_urls"]) < 25:
                info["media_urls"].append(entry)
        rt = resp.request.resource_type
        if (rt in ("xhr", "fetch") or INTERESTING_XHR_RE.search(u)) and len(info["xhrs"]) < 40:
            body_preview = ""
            if any(k in ct for k in ("json", "text/html", "text/plain", "javascript")) and resp.status < 500:
                try:
                    body_preview = short(resp.text(), 600)
                except Exception:
                    body_preview = ""
            info["xhrs"].append({
                "method": resp.request.method,
                "url": u[:260],
                "status": resp.status,
                "ct": ct,
                "rt": rt,
                "body": body_preview,
            })

    pg.on("response", on_resp)
    try:
        r = pg.goto(home_url, wait_until="domcontentloaded", timeout=20000)
        info["home_status"] = r.status if r else 0
        info["home_final_url"] = pg.url
        pg.wait_for_timeout(3500)
        info["home_title"] = pg.title()
        html_low = (pg.content() or "")[:25000].lower()
        info["cf_wall"] = any(m in html_low for m in CF_MARKERS)

        # Grab search forms and candidate watch links
        dom = pg.evaluate("""() => {
            const forms = Array.from(document.querySelectorAll('form')).map(f => ({
                action: f.getAttribute('action') || '',
                method: f.getAttribute('method') || 'GET',
                inputs: Array.from(f.querySelectorAll('input')).map(i => ({name: i.name, type: i.type, placeholder: i.placeholder}))
            })).slice(0, 6);
            const links = Array.from(document.querySelectorAll('a[href]')).map(a => ({
                href: a.getAttribute('href') || '',
                text: (a.innerText || '').trim().slice(0, 60)
            })).filter(l => /\/(movie|tv|series|watch)/i.test(l.href) && !/\/(movies|tv-shows)\/?$/i.test(l.href)).slice(0, 20);
            return {forms, links};
        }""")
        info["search_forms"] = dom.get("forms", [])
        info["sample_links"] = dom.get("links", [])

        # Test search endpoint for "The Sopranos" to uncover search URL & card link format
        origin = f"{urllib.parse.urlparse(pg.url).scheme}://{urllib.parse.urlparse(pg.url).netloc}"
        search_candidates = []
        for f in info["search_forms"]:
            act = (f.get("action") or "").strip()
            inps = f.get("inputs") or []
            qname = inps[0].get("name") if inps and inps[0].get("name") else "q"
            if act:
                full = urllib.parse.urljoin(origin, act)
                search_candidates.append(f"{full}?{qname}=the+sopranos")
        search_candidates += [
            f"{origin}/search/the-sopranos",
            f"{origin}/search?keyword=the+sopranos",
            f"{origin}/browser?keyword=the+sopranos",
        ]
        for su in search_candidates[:3]:
            try:
                sr = pg.goto(su, wait_until="domcontentloaded", timeout=12000)
                if sr and sr.status == 200:
                    pg.wait_for_timeout(1500)
                    slinks = pg.evaluate("""() => Array.from(document.querySelectorAll('a[href]'))
                        .map(a => ({href: a.getAttribute('href') || '', text: (a.innerText || a.getAttribute('title') || '').trim().slice(0, 60)}))
                        .filter(l => /sopranos/i.test(l.text + ' ' + l.href))
                        .slice(0, 10)""")
                    if slinks:
                        info["search_url"] = su
                        info["search_links"] = slinks
                        break
            except Exception:
                pass

        # Prefer a TV series link (Sopranos if found!) so we see season/episode/server wiring
        pick = None
        for lk in info["search_links"]:
            if re.search(r"/(tv|series|watch-tv|watch)/", lk["href"], re.I):
                pick = lk["href"]
                break
        if not pick:
            for lk in info["sample_links"]:
                if re.search(r"/(tv|series|watch-tv)/", lk["href"], re.I):
                    pick = lk["href"]
                    break
        if not pick and info["sample_links"]:
            pick = info["sample_links"][0]["href"]

        if pick:
            watch_url = urllib.parse.urljoin(pg.url, pick)
            info["watch_url"] = watch_url
            wr = pg.goto(watch_url, wait_until="domcontentloaded", timeout=20000)
            info["watch_status"] = wr.status if wr else 0
            pg.wait_for_timeout(4500)
            info["watch_title"] = pg.title()

            details = pg.evaluate("""() => {
                const scripts = Array.from(document.querySelectorAll('script[src]'))
                    .map(s => s.getAttribute('src') || '')
                    .filter(s => s && !/google|sharethis|doubleclick|analytics|recaptcha/i.test(s))
                    .slice(0, 25);
                const inlineHits = [];
                for (const s of Array.from(document.querySelectorAll('script:not([src])'))) {
                    const t = s.textContent || '';
                    if (/ajax|data-linkid|data-id|episode|server|embed|source|get_link/i.test(t)) {
                        inlineHits.push(t.replace(/\\s+/g, ' ').trim().slice(0, 700));
                    }
                    if (inlineHits.length >= 10) break;
                }
                const serverBtns = Array.from(document.querySelectorAll('a,button,li,div[data-id],div[data-linkid],div[data-server]'))
                    .filter(el => {
                        const attrs = Array.from(el.attributes).map(a => a.name).join(' ');
                        const txt = (el.innerText || '').trim();
                        return (/data-(id|linkid|server|embed|sv|url|src)/i.test(attrs) && txt.length > 0 && txt.length < 60)
                            || (/^server\\s+/i.test(txt) && txt.length < 40);
                    })
                    .slice(0, 25)
                    .map(el => {
                        const a = {};
                        for (const attr of Array.from(el.attributes)) {
                            if (['id','class','href','onclick','title'].includes(attr.name) || attr.name.startsWith('data-')) {
                                a[attr.name] = String(attr.value).slice(0, 140);
                            }
                        }
                        return {tag: el.tagName, text: (el.innerText || '').replace(/\\s+/g, ' ').trim().slice(0, 60), attrs: a};
                    });
                const seasons = Array.from(document.querySelectorAll('[id*="season"], [class*="season"], select option'))
                    .slice(0, 12)
                    .map(el => ({tag: el.tagName, id: el.id || '', cls: (el.className || '').toString().slice(0, 60), text: (el.innerText || '').trim().slice(0, 40)}));
                const iframes = Array.from(document.querySelectorAll('iframe')).map(f => ({
                    src: f.getAttribute('src') || '',
                    dataSrc: f.getAttribute('data-src') || '',
                    id: f.id || ''
                }));
                const domEl = document.querySelector('#servers-content, .server-list, .list-server, .watching_player, .watch-player, #list-sv, .detail_page-watch, [class*="server"], [id*="server"]')
                    || document.querySelector('[data-linkid], [data-id]')?.closest('div,section,ul');
                const playerDomHtml = domEl ? domEl.outerHTML.replace(/\\s+/g, ' ').slice(0, 2200) : '';
                return {scripts, inlineHits, serverBtns, seasons, iframes, playerDomHtml};
            }""")
            info["scripts"] = details.get("scripts", [])
            info["inline_js_hits"] = details.get("inlineHits", [])
            info["server_buttons"] = details.get("serverBtns", [])
            info["season_elements"] = details.get("seasons", [])
            info["iframes"] = details.get("iframes", [])
            info["player_dom_html"] = details.get("playerDomHtml", "")

            # Pull key same-origin JS bundles to extract exact ajax/server/episode endpoint templates
            for sc in info["scripts"][:10]:
                full_sc = urllib.parse.urljoin(pg.url, sc)
                if urllib.parse.urlparse(full_sc).netloc == urllib.parse.urlparse(pg.url).netloc or re.search(r"(app|main|watch|player|bundle|movie|series|script)", sc, re.I):
                    try:
                        jr = ctx.request.get(full_sc, timeout=8000)
                        if jr.ok:
                            jt = jr.text()
                            hits = []
                            for m in re.finditer(r"(/ajax/[A-Za-z0-9_/\-?=&{}]+|data-linkid|data-id|get_link|episode/servers|episode/sources|season/list|season/episodes|links/list|links/view|enc-dec|megacloud|rabbitstream|upcloud|vidmoly|vidcore|vidfast)", jt, re.I):
                                st = max(0, m.start() - 60)
                                en = min(len(jt), m.end() + 100)
                                snip = re.sub(r"\s+", " ", jt[st:en]).strip()
                                if snip not in hits:
                                    hits.append(snip)
                                if len(hits) >= 12:
                                    break
                            if hits:
                                info["external_js_hits"].append({"script": full_sc[:180], "hits": hits})
                    except Exception:
                        pass

            # Inspect each named server button click to see the exact XHR/iframe switch
            for sname in server_names:
                before_xhr = len(info["xhrs"])
                before_media = len(info["media_urls"])
                clicked = False
                try:
                    loc = pg.locator(f"text=/{re.escape(sname)}/i").first
                    if loc.count() > 0:
                        loc.click(timeout=3000)
                        clicked = True
                        pg.wait_for_timeout(3000)
                except Exception as ce:
                    info["errors"].append(f"click {sname}: {str(ce)[:140]}")
                cur_iframes = [fr.url[:220] for fr in pg.frames if fr.url.startswith("http") and fr.url != pg.url]
                info["server_clicks"].append({
                    "server": sname,
                    "clicked": clicked,
                    "new_xhrs": info["xhrs"][before_xhr:before_xhr + 6],
                    "new_media": info["media_urls"][before_media:before_media + 5],
                    "frames_after": cur_iframes[:6],
                })
    except Exception as e:
        info["errors"].append(str(e)[:260])
    ctx.close()
    return info


def inspect_embed(browser, eid: str, url: str) -> dict:
    res = {
        "id": eid,
        "url": url,
        "status": 0,
        "final_url": "",
        "title": "",
        "cf_wall": False,
        "iframes": [],
        "xhrs": [],
        "media_urls": [],
        "scripts": [],
        "verdict": "UNKNOWN",
        "error": "",
    }
    ctx = browser.new_context(user_agent=UA, ignore_https_errors=True)
    pg = ctx.new_page()

    def on_resp(resp):
        u = resp.url
        if AD_RE.search(u):
            return
        ct = (resp.headers.get("content-type") or "").lower()
        if MEDIA_RE.search(u) or "mpegurl" in ct or "dash+xml" in ct:
            item = {"url": u[:260], "status": resp.status, "ct": ct}
            if item not in res["media_urls"] and len(res["media_urls"]) < 15:
                res["media_urls"].append(item)
        if (resp.request.resource_type in ("xhr", "fetch") or INTERESTING_XHR_RE.search(u)) and len(res["xhrs"]) < 20:
            body_preview = ""
            if "json" in ct and resp.status < 500:
                try:
                    body_preview = short(resp.text(), 350)
                except Exception:
                    pass
            res["xhrs"].append({"method": resp.request.method, "url": u[:220], "status": resp.status, "ct": ct, "body": body_preview})

    pg.on("response", on_resp)
    try:
        r = pg.goto(url, wait_until="domcontentloaded", timeout=18000)
        res["status"] = r.status if r else 0
        res["final_url"] = pg.url
        pg.wait_for_timeout(5500)
        res["title"] = pg.title()
        html = (pg.content() or "")[:20000].lower()
        res["cf_wall"] = any(m in html for m in CF_MARKERS)
        res["iframes"] = [fr.url[:220] for fr in pg.frames if fr.url.startswith("http") and fr.url != pg.url][:8]
        res["scripts"] = pg.evaluate("""() => Array.from(document.querySelectorAll('script[src]'))
            .map(s => s.getAttribute('src') || '')
            .filter(s => s && !/google|analytics|recaptcha/i.test(s))
            .slice(0, 12)""")
        res["verdict"] = (
            "MEDIA" if res["media_urls"]
            else "CF_WALL" if res["cf_wall"]
            else "IFRAMES" if res["iframes"]
            else f"HTTP_{res['status']}"
        )
    except Exception as e:
        res["error"] = str(e)[:220]
        res["verdict"] = "ERROR"
    ctx.close()
    print(f"{eid:16} | {res['verdict']:8} | http={res['status']} media={len(res['media_urls'])} xhrs={len(res['xhrs'])} iframes={len(res['iframes'])}")
    return res


def main():
    out = {"shells": [], "embeds": []}
    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True, args=["--no-sandbox", "--disable-dev-shm-usage"])
        for name, home, servers in SHELL_SITES:
            print(f"=== Inspecting shell: {name} ({home}) ===")
            data = inspect_shell(browser, name, home, servers)
            out["shells"].append(data)
            print(
                f"  home={data['home_status']} cf={data['cf_wall']} watch={data['watch_url']} "
                f"btns={len(data['server_buttons'])} xhrs={len(data['xhrs'])} media={len(data['media_urls'])}"
            )
        for eid, url in EMBED_TARGETS:
            out["embeds"].append(inspect_embed(browser, eid, url))
        browser.close()

    os.makedirs("artifacts/site-inspect", exist_ok=True)
    with open("artifacts/site-inspect/report.json", "w") as f:
        json.dump(out, f, indent=2)

    lines = ["# HTML / XHR Architecture Inspection\n"]
    for s in out["shells"]:
        lines.append(f"## Shell: `{s['name']}` ({s['home_url']})\n")
        lines.append(f"- Home HTTP: `{s['home_status']}` → `{s['home_final_url']}` (CF wall: `{s['cf_wall']}`, title: `{s['home_title']}`)")
        lines.append(f"- Watch URL: `{s['watch_url']}` (HTTP `{s['watch_status']}`, title: `{s['watch_title']}`)")
        lines.append(f"- Search URL: `{s['search_url']}` → links: `{json.dumps(s['search_links'][:5])}`")
        lines.append(f"- Search forms: `{json.dumps(s['search_forms'])[:500]}`")
        if s["player_dom_html"]:
            lines.append(f"- Player/server DOM HTML (sample): `{s['player_dom_html'][:800]}`")
        if s["external_js_hits"]:
            lines.append(f"- External JS hits ({len(s['external_js_hits'])}):")
            for j in s["external_js_hits"][:6]:
                lines.append(f"  - `{j['script']}`: " + " | ".join(f"`{h[:140]}`" for h in j["hits"][:6]))
        lines.append(f"- Sample links ({len(s['sample_links'])}): " + ", ".join(f"`{l['href']}`" for l in s["sample_links"][:6]))
        lines.append(f"- Iframes: `{json.dumps(s['iframes'])[:600]}`")
        lines.append(f"- Server buttons ({len(s['server_buttons'])}):")
        for b in s["server_buttons"][:12]:
            lines.append(f"  - `<{b['tag']}>` `{b['text']}` attrs=`{json.dumps(b['attrs'])[:260]}`")
        lines.append(f"- Scripts ({len(s['scripts'])}): " + ", ".join(f"`{sc}`" for sc in s["scripts"][:10]))
        lines.append(f"- XHRs ({len(s['xhrs'])}):")
        for x in s["xhrs"][:15]:
            lines.append(f"  - `{x['method']} {x['status']}` `{x['url']}` ({x['ct']}) body=`{x['body'][:220]}`")
        lines.append(f"- Media URLs ({len(s['media_urls'])}):")
        for m in s["media_urls"][:8]:
            lines.append(f"  - `{m['status']}` `{m['url']}` ({m['ct']})")
        if s["errors"]:
            lines.append(f"- Errors: `{s['errors'][:5]}`")
        lines.append("")

    lines.append("## Standalone Embed Targets\n")
    lines.append("| ID | Verdict | HTTP | Media | XHRs | Iframes | Final URL |")
    lines.append("|---|---|---:|---:|---:|---:|---|")
    for e in out["embeds"]:
        lines.append(
            f"| `{e['id']}` | `{e['verdict']}` | {e['status']} | {len(e['media_urls'])} | "
            f"{len(e['xhrs'])} | {len(e['iframes'])} | `{e['final_url'][:80]}` |"
        )
    with open("artifacts/site-inspect/report.md", "w") as f:
        f.write("\n".join(lines) + "\n")


if __name__ == "__main__":
    main()
