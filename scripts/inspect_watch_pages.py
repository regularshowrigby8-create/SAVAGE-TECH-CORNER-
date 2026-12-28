#!/usr/bin/env python3
"""Round 2 Playwright HTML + JS + XHR inspection on the ACTUAL watch pages:
  - 1movies.stream/watch-series/the-sopranos-1999-watch-online/
  - 1movies.stream/watch-movie/the-hunger-games-sunrise-on-the-reaping-2026-watch-online/
  - 123serieshd.org/search?keyword=the+sopranos -> real watch page (fallback: /series/mobland-50327/)
  - 123serieshd.org/movie/focker-in-law-76071/
  - vidsrcme.ru/embed/movie/550 (raw HTML preview)
  - vidsrc.sh data API schema check
  - vidnest.pro API schema check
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
    r"recaptcha|sharethis|pushub|explmclk|luugy|rtmark|pippio|llvpn|adsco\.re|"
    r"histats|dtscout|dtscdn|lijit|tynt|33across|mrktmtrcs|crwdcntrl|yamaexchange|"
    r"antiadblocksystems|afders|createlouisville|wallabooks|1xbet)",
    re.I,
)


def compact(s: str, n: int = 1200) -> str:
    return re.sub(r"\s+", " ", s or "").strip()[:n]


def inspect_watch(browser, label: str, url: str, server_labels: list[str], search_first: str = "", fallback_url: str = "") -> dict:
    out = {
        "label": label,
        "requested_url": url,
        "final_url": "",
        "status": 0,
        "title": "",
        "search_hits": [],
        "iframes_initial": [],
        "server_buttons": [],
        "season_episode_dom": [],
        "player_html": "",
        "inline_js_snippets": [],
        "script_srcs": [],
        "js_ajax_hits": [],
        "xhrs": [],
        "media_urls": [],
        "clicks": [],
        "errors": [],
    }
    ctx = browser.new_context(user_agent=UA, ignore_https_errors=True)
    # Block noisy ad/tracker hosts so we capture clean player XHRs only
    ctx.route("**/*", lambda route: route.abort() if AD_RE.search(route.request.url) else route.continue_())
    pg = ctx.new_page()

    def on_resp(resp):
        u = resp.url
        if AD_RE.search(u):
            return
        ct = (resp.headers.get("content-type") or "").lower()
        if MEDIA_RE.search(u) or "mpegurl" in ct or "dash+xml" in ct:
            entry = {"url": u[:300], "status": resp.status, "ct": ct}
            if entry not in out["media_urls"] and len(out["media_urls"]) < 25:
                out["media_urls"].append(entry)
        rt = resp.request.resource_type
        if rt in ("xhr", "fetch") or re.search(r"(ajax|embed|source|server|episode|season|stream|api\.php|vs_src|player)", u, re.I):
            if any(skip in u.lower() for skip in ("cdn-cgi/rum", "cloudflareinsights", "font-awesome", "lazysizes", "bootstrap", "jquery", "swiper", "popper", "sweetalert")):
                return
            body = ""
            if any(k in ct for k in ("json", "text/html", "text/plain")) and resp.status < 500:
                try:
                    body = compact(resp.text(), 1000)
                except Exception:
                    pass
            if len(out["xhrs"]) < 40:
                out["xhrs"].append({
                    "method": resp.request.method,
                    "url": u[:280],
                    "status": resp.status,
                    "ct": ct,
                    "post": compact(resp.request.post_data or "", 300),
                    "body": body,
                })

    pg.on("response", on_resp)
    try:
        target = url
        if search_first:
            sr = pg.goto(search_first, wait_until="domcontentloaded", timeout=18000)
            pg.wait_for_timeout(2000)
            hits = pg.evaluate("""() => Array.from(document.querySelectorAll('a[href]'))
                .map(a => ({href: a.getAttribute('href') || '', text: (a.innerText || a.getAttribute('title') || '').trim().slice(0, 70)}))
                .filter(l => /sopranos/i.test(l.text + ' ' + l.href) && /\\/(movie|series|watch)/i.test(l.href))
                .slice(0, 10)""")
            out["search_hits"] = hits
            if hits:
                target = urllib.parse.urljoin(pg.url, hits[0]["href"])
            elif fallback_url:
                target = fallback_url

        r = pg.goto(target, wait_until="domcontentloaded", timeout=20000)
        out["status"] = r.status if r else 0
        out["final_url"] = pg.url
        pg.wait_for_timeout(5500)
        out["title"] = pg.title()

        dom = pg.evaluate(r"""() => {
            const iframes = Array.from(document.querySelectorAll('iframe')).map(f => ({
                id: f.id || '', cls: f.className || '', src: f.getAttribute('src') || '', dataSrc: f.getAttribute('data-src') || ''
            }));
            const scripts = Array.from(document.querySelectorAll('script[src]'))
                .map(s => s.getAttribute('src') || '')
                .filter(s => s && !/cdn\.jsdelivr|cdnjs|code\.jquery|cloudflareinsights|bootstrap|popper|swiper/i.test(s))
                .slice(0, 20);
            const inlineSnips = [];
            for (const s of Array.from(document.querySelectorAll('script:not([src])'))) {
                const t = s.textContent || '';
                if (/ajax|server|episode|season|iframe|embed|data-id|data-link|data-sv|source|video_url|watching|loadEpisode|loadServer/i.test(t)
                    && !/schema\.org|__cf_bm|load-login-modal|trailerModal/i.test(t)) {
                    inlineSnips.push(t.replace(/\s+/g, ' ').trim().slice(0, 1400));
                }
                if (inlineSnips.length >= 12) break;
            }
            const btns = Array.from(document.querySelectorAll('a,button,li,span,div'))
                .filter(el => {
                    const txt = (el.innerText || '').replace(/\s+/g, ' ').trim();
                    const attrNames = Array.from(el.attributes).map(a => a.name).join(' ');
                    const cls = (el.className || '').toString();
                    if (txt.length === 0 || txt.length > 48) return false;
                    if (el.children.length > 4) return false;
                    return /data-(id|linkid|link|server|sv|ep|episode|season|embed|src|url|hash|num|vid|movie)/i.test(attrNames)
                        || /server-item|btn-play|sv-item|eps-item|ep-item|episode-item/i.test(cls)
                        || /^(server\s*\d|1movies|vidmoly|vidcore|upcloud|vidsrc|vidfast|megacloud|vidcloud)/i.test(txt);
                })
                .slice(0, 40)
                .map(el => {
                    const a = {};
                    for (const attr of Array.from(el.attributes)) {
                        if (['id','class','href','onclick','title','value'].includes(attr.name) || attr.name.startsWith('data-')) {
                            a[attr.name] = String(attr.value).slice(0, 160);
                        }
                    }
                    return {tag: el.tagName, text: (el.innerText || '').replace(/\s+/g, ' ').trim().slice(0, 50), attrs: a};
                });
            const epDom = Array.from(document.querySelectorAll('[class*="season"], [id*="season"], [class*="episode"], [id*="episode"], [data-ep], [data-episode]'))
                .slice(0, 18)
                .map(el => ({tag: el.tagName, id: el.id || '', cls: (el.className || '').toString().slice(0, 60), text: (el.innerText || '').replace(/\s+/g, ' ').trim().slice(0, 50)}));
            const playerEl = document.querySelector('#content-episodes, #servers-content, .server-list, .list-server, .watching_player, .watch-player, .detail_page-watch, #list-sv, .servers, [class*="server-"], [id*="player"]')
                || document.querySelector('[data-linkid], [data-sv], [data-server]')?.closest('div,section');
            const playerHtml = playerEl ? playerEl.outerHTML.replace(/\s+/g, ' ').slice(0, 2200) : '';
            return {iframes, scripts, inlineSnips, btns, epDom, playerHtml};
        }""")
        out["iframes_initial"] = dom["iframes"]
        out["script_srcs"] = dom["scripts"]
        out["inline_js_snippets"] = dom["inlineSnips"]
        out["server_buttons"] = dom["btns"]
        out["season_episode_dom"] = dom["epDom"]
        out["player_html"] = dom["playerHtml"]

        # Also inspect same-origin JS files for exact ajax endpoints
        page_host = urllib.parse.urlparse(pg.url).netloc
        for sc in out["script_srcs"][:10]:
            full = urllib.parse.urljoin(pg.url, sc)
            if urllib.parse.urlparse(full).netloc != page_host:
                continue
            try:
                jr = ctx.request.get(full, timeout=8000)
                if jr.ok:
                    txt = jr.text()
                    hits = []
                    for m in re.finditer(r"(/ajax/[A-Za-z0-9_.\-/=?&]+|ajax/[A-Za-z0-9_.\-/=?&]+|data-linkid|data-server|data-sv|data-ep|get_link|episode/servers|episode/sources|season/list|vidmoly|vidcore|vidfast|upcloud|vidsrc|megacloud|iframe\.src|embedUrl|loadSource|loadServer|changeServer)", txt, re.I):
                        s = max(0, m.start() - 70)
                        e = min(len(txt), m.end() + 120)
                        sn = compact(txt[s:e], 220)
                        if sn not in hits:
                            hits.append(sn)
                        if len(hits) >= 15:
                            break
                    if hits:
                        out["js_ajax_hits"].append({"src": full, "hits": hits})
            except Exception as je:
                out["errors"].append(f"js {full}: {str(je)[:100]}")

        # Try clicking an episode link first if it's a series landing page with no server buttons yet
        if not out["iframes_initial"] and not any(re.search(r"server|upcloud|vidmoly|vidcore|vidfast|vidsrc", b["text"], re.I) for b in out["server_buttons"]):
            try:
                ep = pg.locator("a:has-text('Eps 1'), a:has-text('Episode 1'), a:has-text('Ep 1'), .eps-item, .ep-item, .btn-play, a:has-text('Watch now')").first
                if ep.count() > 0:
                    ep.click(timeout=3000)
                    pg.wait_for_timeout(3500)
                    out["final_url"] = pg.url
            except Exception:
                pass

        # Click each requested server label and record exact XHR + iframe + media deltas
        for slabel in server_labels:
            b_xhr = len(out["xhrs"])
            b_med = len(out["media_urls"])
            clicked = False
            matched_tag = ""
            try:
                loc = pg.locator(f"xpath=//*[contains(translate(normalize-space(.), 'ABCDEFGHIJKLMNOPQRSTUVWXYZ', 'abcdefghijklmnopqrstuvwxyz'), '{slabel.lower()}') and not(*) ]").first
                if loc.count() == 0:
                    loc = pg.locator(f"text=/{re.escape(slabel)}/i").first
                if loc.count() > 0:
                    matched_tag = compact(loc.evaluate("el => el.outerHTML") or "", 260)
                    loc.click(timeout=3000, force=True)
                    clicked = True
                    pg.wait_for_timeout(3500)
            except Exception as ce:
                out["errors"].append(f"click {slabel}: {str(ce)[:140]}")
            frames = [fr.url[:260] for fr in pg.frames if fr.url.startswith("http") and fr.url != pg.url]
            out["clicks"].append({
                "server": slabel,
                "clicked": clicked,
                "matched_html": matched_tag,
                "frames_after": frames[:8],
                "new_xhrs": out["xhrs"][b_xhr:b_xhr + 8],
                "new_media": out["media_urls"][b_med:b_med + 5],
            })
    except Exception as e:
        out["errors"].append(str(e)[:260])
    ctx.close()
    print(
        f"{label:20} | http={out['status']} btns={len(out['server_buttons'])} "
        f"xhrs={len(out['xhrs'])} iframes={len(out['iframes_initial'])} media={len(out['media_urls'])} "
        f"js_hits={len(out['js_ajax_hits'])} clicks={[(c['server'], c['clicked'], len(c['frames_after'])) for c in out['clicks']]}"
    )
    return out


def probe_raw(browser, label: str, url: str) -> dict:
    ctx = browser.new_context(user_agent=UA, ignore_https_errors=True)
    ctx.route("**/*", lambda route: route.abort() if AD_RE.search(route.request.url) else route.continue_())
    pg = ctx.new_page()
    info = {"label": label, "url": url, "status": 0, "final_url": "", "html_preview": "", "frames": []}
    try:
        r = pg.goto(url, wait_until="domcontentloaded", timeout=15000)
        info["status"] = r.status if r else 0
        pg.wait_for_timeout(2500)
        info["final_url"] = pg.url
        info["html_preview"] = compact(pg.content() or "", 1800)
        info["frames"] = [fr.url[:240] for fr in pg.frames if fr.url.startswith("http") and fr.url != pg.url][:8]
    except Exception as e:
        info["html_preview"] = f"ERR: {e}"
    ctx.close()
    print(f"RAW {label:16} | http={info['status']} len={len(info['html_preview'])} frames={len(info['frames'])}")
    return info


def main():
    report = {"watches": [], "raw": []}
    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True, args=["--no-sandbox", "--disable-dev-shm-usage"])
        report["watches"].append(inspect_watch(
            browser,
            "1movies-sopranos",
            "https://1movies.stream/watch-series/the-sopranos-1999-watch-online/",
            ["1Movies", "Vidmoly", "Vidcore"],
        ))
        report["watches"].append(inspect_watch(
            browser,
            "1movies-movie",
            "https://1movies.stream/watch-movie/the-hunger-games-sunrise-on-the-reaping-2026-watch-online/",
            ["1Movies", "Vidmoly", "Vidcore"],
        ))
        report["watches"].append(inspect_watch(
            browser,
            "123series-sopranos",
            "https://123serieshd.org/series/mobland-50327/",
            ["UpCloud", "Vidsrc", "Vidfast"],
            search_first="https://123serieshd.org/search?keyword=the+sopranos",
            fallback_url="https://123serieshd.org/series/mobland-50327/",
        ))
        report["watches"].append(inspect_watch(
            browser,
            "123series-movie",
            "https://123serieshd.org/movie/focker-in-law-76071/",
            ["UpCloud", "Vidsrc", "Vidfast"],
        ))
        report["raw"].append(probe_raw(browser, "vidsrcme-ru", "https://vidsrcme.ru/embed/movie/550"))
        report["raw"].append(probe_raw(browser, "vidnest-api", "https://vidnest.pro/api/stream/v1/movie/550"))
        report["raw"].append(probe_raw(browser, "vidsrc-sh-api", "https://data.vidsrc.sh/api.php?type=movie&tmdb=550"))
        browser.close()

    os.makedirs("artifacts/site-inspect", exist_ok=True)
    with open("artifacts/site-inspect/round2.json", "w") as f:
        json.dump(report, f, indent=2)

    md = ["# Round 2 — Actual Watch Pages HTML + JS + XHR Wiring\n"]
    for w in report["watches"]:
        md.append(f"## `{w['label']}` → `{w['final_url']}` (HTTP `{w['status']}`)\n")
        md.append(f"- Title: `{w['title']}`")
        if w["search_hits"]:
            md.append(f"- Search hits: `{json.dumps(w['search_hits'][:4])}`")
        md.append(f"- Initial iframes: `{json.dumps(w['iframes_initial'])[:500]}`")
        md.append(f"- Server buttons ({len(w['server_buttons'])}):")
        for b in w["server_buttons"][:15]:
            md.append(f"  - `<{b['tag']}>` `{b['text']}` attrs=`{json.dumps(b['attrs'])[:240]}`")
        md.append(f"- Same-origin JS hits ({len(w['js_ajax_hits'])}):")
        for j in w["js_ajax_hits"][:4]:
            md.append(f"  - `{j['src']}`: " + " | ".join(f"`{h[:160]}`" for h in j["hits"][:6]))
        md.append(f"- XHRs ({len(w['xhrs'])}):")
        for x in w["xhrs"][:15]:
            md.append(f"  - `{x['method']} {x['status']}` `{x['url']}` body=`{x['body'][:240]}`")
        md.append(f"- Clicks:")
        for c in w["clicks"]:
            md.append(f"  - **{c['server']}** clicked=`{c['clicked']}` frames=`{c['frames_after'][:4]}` new_media=`{len(c['new_media'])}` new_xhrs=`{len(c['new_xhrs'])}`")
        if w["media_urls"]:
            md.append(f"- Media URLs: `{json.dumps(w['media_urls'][:6])}`")
        if w["errors"]:
            md.append(f"- Errors: `{w['errors'][:4]}`")
        md.append("")
    md.append("## Raw Endpoint Probes\n")
    for rw in report["raw"]:
        md.append(f"### `{rw['label']}` (`{rw['status']}` → `{rw['final_url']}`)\n```\n{rw['html_preview'][:900]}\n```\n")
    with open("artifacts/site-inspect/round2.md", "w") as f:
        f.write("\n".join(md) + "\n")


if __name__ == "__main__":
    main()
