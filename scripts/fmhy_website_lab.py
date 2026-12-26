#!/usr/bin/env python3
"""
FMHY Universal Website Engine Lab — live GitHub Actions probe & simulator.

Fetches the live FMHY Movies/TV/Anime streaming guide (`docs/video.md`),
always includes user-reported sites (`wlext.is`, `anisuge.tv`), and simulates
Nova's 6-stage website extraction pipeline against every site concurrently:

  1. REACH      — HTTP status, redirect, latency, CF/Turnstile/bot-wall, DNS
  2. CLASSIFY   — WordPress, Next.js, Nuxt, SvelteKit, React/Vite SPA, Embed, Anime CMS, Static HTML
  3. SEARCH     — HTML <form> discovery + /?s= + /search?keyword=|q=|query= + /wp-json/wp/v2/search
                  + fake-200 homepage echo detection (the exact wlext.is bug)
  4. WATCH_PAGE — follows best matching title link, detects server dropdowns, ?server=&episode=,
                  data-embed/data-src/data-id, episode lists, VIP/paywall markers
  5. EXTRACT    — direct .m3u8/.mpd/.mp4, <video>, p,a,c,k,e,d, JSON-LD, iframes,
                  AJAX/API endpoints, and hosters matched against Nova's 97 streamflix extractors
  6. STUCK_AT   — exact pipeline stage where extraction stopped + recommended engine strategy

Writes:
  - artifacts/website-lab/fmhy-report.md
  - artifacts/website-lab/fmhy-results.json
"""

from __future__ import annotations

import argparse
import concurrent.futures
import gzip
import hashlib
import html
import json
import os
import re
import socket
import ssl
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from collections import Counter
from dataclasses import asdict, dataclass, field
from typing import Dict, List, Optional, Tuple

FMHY_VIDEO_URLS = [
    "https://raw.githubusercontent.com/fmhy/edit/main/docs/video.md",
    "https://raw.githubusercontent.com/fmhy/edit/refs/heads/main/docs/video.md",
    "https://raw.githubusercontent.com/wiki/fmhy/FMHY/%F0%9F%93%BA-Movies---TV---Anime---Sports.md",
    "https://raw.githubusercontent.com/fmhy/edit/main/docs/videopiracyguide.md",
]
FMHY_VIDEO_URL = FMHY_VIDEO_URLS[0]
BROWSER_UA = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
)

SKIP_HOSTS = (
    "discord.gg", "discord.com", "t.me", "telegram.", "github.com", "gitlab.com",
    "reddit.com", "rentry.co", "rentry.org", "twitter.com", "x.com", "bsky.app",
    "mastodon.", "youtube.com", "youtu.be", "wikipedia.org", "fmhy.net",
    "ko-fi.com", "patreon.com", "buymeacoffee.com", "imgur.com", "ibb.co",
    "status.", "rar.to", "uptime.", "downfor.", "mozilla.org", "google.com",
    "chromewebstore.google.com", "addons.mozilla.org", "greasyfork.org",
    "imdb.com", "themoviedb.org", "trakt.tv", "simkl.com", "anilist.co",
    "myanimelist.net", "letterboxd.com", "justwatch.com", "plex.tv",
    "jellyfin.org", "stremio.com", "kodi.tv", "vlc", "videolan.org",
)

# Hosts matched to existing extractors in Nova's finder/streamflix/extractors/
KNOWN_NOVA_HOSTERS: Dict[str, str] = {
    "filemoon": "FilemoonExtractor",
    "byse": "FilemoonExtractor",
    "streamwish": "StreamWishExtractor",
    "swhls": "StreamWishExtractor",
    "wishembed": "StreamWishExtractor",
    "wishfast": "StreamWishExtractor",
    "vidhide": "VidHideExtractor",
    "streamhide": "VidHideExtractor",
    "filelions": "VidHideExtractor",
    "dood": "DoodLaExtractor",
    "playmogo": "DoodLaExtractor",
    "my3cloud": "DoodLaExtractor",
    "d000d": "DoodLaExtractor",
    "ds2play": "DoodLaExtractor",
    "streamtape": "StreamtapeExtractor",
    "strtape": "StreamtapeExtractor",
    "mixdrop": "MixDropExtractor",
    "ok.ru": "OkruExtractor",
    "odnoklassniki": "OkruExtractor",
    "voe.sx": "VoeExtractor",
    "vidara": "VidaraExtractor",
    "uqload": "UqloadExtractor",
    "luluvdo": "LuluVdoExtractor",
    "lulustream": "LuluVdoExtractor",
    "vidoza": "VidozaExtractor",
    "bigwarp": "BigWarpExtractor",
    "vidmoly": "VidMoLyExtractor",
    "supervideo": "SupervideoExtractor",
    "dropload": "DroploadExtractor",
    "streamruby": "StreamrubyExtractor",
    "streamhub": "StreamhubExtractor",
    "goodstream": "GoodstreamExtractor",
    "hxfile": "HxfileExtractor",
    "rabbitstream": "RabbitstreamExtractor",
    "megacloud": "RabbitstreamExtractor",
    "vidsrc": "VidsrcNetExtractor",
    "vsembed": "VidsrcNetExtractor",
    "vidlink": "VidLinkExtractor",
    "vidrock": "VidrockExtractor",
    "vidzee": "VidzeeExtractor",
    "vixsrc": "VixSrcExtractor",
    "vixcloud": "VixcloudExtractor",
    "vidnest": "VidnestExtractor",
    "multiembed": "MultiEmbedExtractor",
    "superembed": "MultiEmbedExtractor",
    "streamingnow.mov": "MultiEmbedExtractor",
    "2embed": "TwoEmbedExtractor",
    "pstream": "PStreamExtractor",
    "vidfast": "VidFastExtractor",
    "vidguard": "VidGuardExtractor",
    "listeamed": "VidGuardExtractor",
    "dailymotion": "DailymotionExtractor",
    "mail.ru": "MailRuExtractor",
    "sibnet": "VideoSibNet",
    "veev": "VeevExtractor",
    "vtube": "VtubeExtractor",
    "yourupload": "YourUploadExtractor",
}

CF_MARKERS = (
    "just a moment...",
    "cf-browser-verification",
    "challenges.cloudflare.com",
    "attention required! | cloudflare",
    "cf-chl-bypass",
    "ddos-guard",
    "turnstile",
    "checking your browser",
    "enable javascript and cookies to continue",
)

VIP_MARKERS = (
    "become a vip",
    "become vip member",
    "sign up to vip",
    "subscription required",
    "paywall",
    "members only",
)

MEDIA_RE = re.compile(r'https?://[^\s"\'<>\\]+\.(?:m3u8|mpd|mp4|webm|mkv)(?:\?[^\s"\'<>\\]*)?', re.I)
IFRAME_RE = re.compile(r'<iframe\b[^>]*(?:src|data-src|data-lazy-src)\s*=\s*["\']([^"\']+)["\']', re.I)
DATA_EMBED_RE = re.compile(r'\bdata-(?:embed|src|url|video|link|player|server|iframe)\s*=\s*["\']([^"\']+)["\']', re.I)
OPTION_RE = re.compile(r'<option\b[^>]*\bvalue\s*=\s*["\']([^"\']+)["\'][^>]*>(.*?)</option>', re.I | re.S)
FORM_RE = re.compile(r'<form\b[^>]*>.*?</form>', re.I | re.S)
TITLE_RE = re.compile(r'<title[^>]*>(.*?)</title>', re.I | re.S)
LINK_RE = re.compile(r'<a\b[^>]*href\s*=\s*["\']([^"\']+)["\'][^>]*>(.*?)</a>', re.I | re.S)
AJAX_RE = re.compile(r'(?:admin-ajax\.php|/api/[a-z0-9_/-]+|/ajax/[a-z0-9_/-]+|fetch\(["\']([^"\']+)["\'])', re.I)
PACKER_RE = re.compile(r'eval\(function\(p,a,c,k,e,[dr]\)', re.I)
JSONLD_VIDEO_RE = re.compile(r'"@type"\s*:\s*"VideoObject"', re.I)
SERVER_QUERY_RE = re.compile(r'[?&](?:server|sv|player|episode|ep)=\w+', re.I)
META_REFRESH_RE = re.compile(r'http-equiv=["\']refresh["\'][^>]*url=([^"\';\s>]+)', re.I)
SKIP_SECTION_RE = re.compile(
    r'torrent|download|live tv|sports|documentar|educational|tracking|calendar|subtitl|browser|extension|script|app|android|ios|desktop|player|media server|tool|irc|usenet|podcast|radio',
    re.I,
)

SSL_CTX = ssl.create_default_context()
SSL_CTX.check_hostname = False
SSL_CTX.verify_mode = ssl.CERT_NONE


@dataclass
class SiteSeed:
    url: str
    name: str
    section: str
    query: str = "inception"


@dataclass
class SiteResult:
    name: str
    url: str
    final_url: str = ""
    section: str = ""
    query_used: str = ""
    http_status: int = 0
    latency_ms: int = 0
    home_bytes: int = 0
    home_title: str = ""
    platform: str = "UNKNOWN"
    bot_wall: str = ""
    vip_wall: bool = False
    search_template: str = ""
    search_status: str = ""
    search_candidates: List[str] = field(default_factory=list)
    matched_watch_page: str = ""
    watch_status: int = 0
    direct_media_count: int = 0
    direct_media_samples: List[str] = field(default_factory=list)
    iframe_hosts: List[str] = field(default_factory=list)
    matched_extractors: List[str] = field(default_factory=list)
    dropdown_servers: List[str] = field(default_factory=list)
    has_packer: bool = False
    has_jsonld_video: bool = False
    has_server_query_params: bool = False
    ajax_endpoints: List[str] = field(default_factory=list)
    outcome: str = "UNKNOWN"
    stuck_at: str = ""
    recommended_engine: str = ""
    error: str = ""


def fetch_url(url: str, timeout: int = 12, referer: str = "") -> Tuple[int, str, str, int, str]:
    """Returns (status, final_url, body_text, latency_ms, error)."""
    headers = {
        "User-Agent": BROWSER_UA,
        "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,application/json;q=0.8,*/*;q=0.7",
        "Accept-Language": "en-US,en;q=0.9",
        "Accept-Encoding": "gzip, identity",
        "Connection": "close",
    }
    if referer:
        headers["Referer"] = referer
    req = urllib.request.Request(url, headers=headers, method="GET")
    t0 = time.monotonic()
    try:
        with urllib.request.urlopen(req, timeout=timeout, context=SSL_CTX) as resp:
            raw = resp.read(750_000)
            if resp.headers.get("Content-Encoding", "").lower() == "gzip":
                try:
                    raw = gzip.decompress(raw)
                except Exception:
                    pass
            text = raw.decode("utf-8", errors="ignore")
            ms = int((time.monotonic() - t0) * 1000)
            return resp.status, resp.geturl(), text, ms, ""
    except urllib.error.HTTPError as e:
        raw = b""
        try:
            raw = e.read(120_000)
        except Exception:
            pass
        text = raw.decode("utf-8", errors="ignore")
        ms = int((time.monotonic() - t0) * 1000)
        return e.code, getattr(e, "url", url) or url, text, ms, f"HTTP {e.code}"
    except (socket.timeout, TimeoutError):
        return 0, url, "", int((time.monotonic() - t0) * 1000), "timeout"
    except Exception as e:
        return 0, url, "", int((time.monotonic() - t0) * 1000), f"{type(e).__name__}: {str(e)[:80]}"


def strip_tags(s: str) -> str:
    s = re.sub(r'<script[\s\S]*?</script>', ' ', s, flags=re.I)
    s = re.sub(r'<style[\s\S]*?</style>', ' ', s, flags=re.I)
    s = re.sub(r'<[^>]*>', ' ', s)
    return re.sub(r'\s+', ' ', html.unescape(s)).strip()


def host_of(url: str) -> str:
    try:
        return (urllib.parse.urlparse(url).hostname or "").lower().removeprefix("www.")
    except Exception:
        return ""


def origin_of(url: str) -> str:
    try:
        p = urllib.parse.urlparse(url)
        if p.scheme in ("http", "https") and p.netloc:
            return f"{p.scheme}://{p.netloc}"
    except Exception:
        pass
    return ""


def is_skip_url(url: str) -> bool:
    h = host_of(url)
    if not h or "." not in h:
        return True
    if any(sk in h for sk in SKIP_HOSTS):
        return True
    if urllib.parse.urlparse(url).path.lower().endswith((".png", ".jpg", ".jpeg", ".gif", ".svg", ".zip", ".apk")):
        return True
    return False


def detect_bot_wall(code: int, text: str) -> str:
    low = text.lower()
    if any(m in low for m in CF_MARKERS):
        if "ddos-guard" in low:
            return "DDOS_GUARD"
        if "turnstile" in low:
            return "CF_TURNSTILE"
        return "CLOUDFLARE_CHALLENGE"
    if code in (403, 429, 503):
        return f"HTTP_{code}_BLOCK"
    return ""


def classify_platform(text: str, final_url: str) -> str:
    low = text.lower()
    host = host_of(final_url)
    if "wp-content/" in low or "wp-json" in low or "wordpress" in low:
        return "WORDPRESS"
    if "__next_data__" in low or "/_next/static/" in low:
        return "NEXTJS_SPA"
    if "__nuxt__" in low or "/_nuxt/" in low:
        return "NUXT_SPA"
    if "__sveltekit" in low or "/_app/immutable/" in low:
        return "SVELTEKIT_SPA"
    if any(m in low for m in ("vidsrc", "vidlink", "vidnest", "vixsrc", "embed.su", "autoembed", "multiembed")):
        return "EMBED_FRONTEND"
    if any(m in host for m in ("hianime", "aniwatch", "anisuge", "gogoanime", "9anime", "miruro", "kaido", "animekai")):
        return "ANIME_CMS"
    if ('id="root"' in low or 'id="app"' in low) and len(text) < 25_000 and ("<script type=\"module\"" in low or "assets/index-" in low):
        return "VITE_REACT_SPA"
    if "dooplay" in low or "dt_ajax_updater" in low or "psyplay" in low or "toroplay" in low:
        return "STREAM_WP_THEME"
    if "api/" in low and "tmdb" in low:
        return "TMDB_API_FRONTEND"
    if len(text) < 4000 and META_REFRESH_RE.search(text):
        return "REDIRECT_STUB"
    return "STATIC_HTML"


def discover_form_templates(page_html: str, base_url: str) -> List[str]:
    out: List[str] = []
    origin = origin_of(base_url)
    if not origin:
        return out
    for m in FORM_RE.finditer(page_html):
        form = m.group(0)
        input_matches = re.findall(r'<input\b[^>]*>', form, flags=re.I)
        target_name = ""
        for tag in input_matches:
            nm = re.search(r'name\s*=\s*["\']([^"\']+)["\']', tag, flags=re.I)
            tp = re.search(r'type\s*=\s*["\']([^"\']+)["\']', tag, flags=re.I)
            ph = re.search(r'placeholder\s*=\s*["\']([^"\']+)["\']', tag, flags=re.I)
            name_val = nm.group(1) if nm else ""
            type_val = (tp.group(1) if tp else "").lower()
            ph_val = (ph.group(1) if ph else "").lower()
            if name_val.lower() in ("s", "q", "query", "keyword", "search", "title", "k") or type_val == "search" or "search" in ph_val:
                target_name = name_val or "q"
                break
        if not target_name:
            continue
        act = re.search(r'action\s*=\s*["\']([^"\']*)["\']', form.split(">", 1)[0], flags=re.I)
        action = urllib.parse.urljoin(base_url, html.unescape(act.group(1))) if act else base_url
        if host_of(action) != host_of(base_url):
            continue
        p = urllib.parse.urlparse(action)
        qs = urllib.parse.parse_qs(p.query)
        qs[target_name] = ["__Q__"]
        new_q = urllib.parse.urlencode(qs, doseq=True).replace("__Q__", "{q}")
        tpl = urllib.parse.urlunparse((p.scheme, p.netloc, p.path or "/", "", new_q, ""))
        if tpl not in out:
            out.append(tpl)
    return out[:4]


def candidate_search_templates(platform: str, home_html: str, final_url: str) -> List[str]:
    origin = origin_of(final_url)
    if not origin:
        return []
    found = discover_form_templates(home_html, final_url)
    defaults = [
        f"{origin}/?s={{q}}",
        f"{origin}/wp-json/wp/v2/search?search={{q}}&per_page=5",
        f"{origin}/search?keyword={{q}}",
        f"{origin}/search?q={{q}}",
        f"{origin}/search?query={{q}}",
        f"{origin}/filter?keyword={{q}}",
        f"{origin}/explore?q={{q}}",
        f"{origin}/browse?q={{q}}",
        f"{origin}/movies?search={{q}}",
        f"{origin}/search/{{slug}}",
        f"{origin}/search/{{q}}",
        f"{origin}/api/search?q={{q}}",
    ]
    if platform in ("WORDPRESS", "STREAM_WP_THEME"):
        ordered = defaults[:2] + found + defaults[2:]
    else:
        ordered = found + defaults
    seen = set()
    res = []
    for t in ordered:
        if t not in seen:
            seen.add(t)
            res.append(t)
    return res[:7]


def build_search_url(tpl: str, query: str) -> str:
    slug = re.sub(r'[^a-z0-9]+', '-', query.lower()).strip('-')
    return tpl.replace("{slug}", slug).replace("{q}", urllib.parse.quote(query))


def probe_tmdb_routes(final_url: str, is_series: bool) -> Tuple[str, int, str]:
    """Tests whether an SPA/embed site accepts direct TMDB movie/TV URLs."""
    origin = origin_of(final_url)
    if not origin:
        return "", 0, ""
    # Inception (tmdb=27205) / Breaking Bad S1E1 (tmdb=1396)
    paths = (
        ["/watch/tv/1396/1/1", "/tv/1396/1/1", "/embed/tv/1396/1/1", "/series/1396/1/1"]
        if is_series
        else ["/watch/movie/27205", "/movie/27205", "/embed/movie/27205", "/watch/27205"]
    )
    for p in paths:
        u = origin + p
        code, fin, body, _, _ = fetch_url(u, timeout=7, referer=origin + "/")
        if code == 200 and len(body) > 500:
            low = body.lower()
            if "not found" not in low[:3000] and "404" not in (TITLE_RE.search(body).group(1).lower() if TITLE_RE.search(body) else ""):
                return u, code, body
    return "", 0, ""


def inspect_short_redirects(embeds: List[str], referer: str) -> List[str]:
    """Follows known embed shorteners (e.g. short.icu, abyss) to expose the real hoster."""
    resolved: List[str] = []
    for u in embeds[:4]:
        h = host_of(u)
        if any(sh in h for sh in ("short.icu", "bit.ly", "tinyurl", "is.gd", "t.co", "ouo.io")):
            code, fin, body, _, _ = fetch_url(u, timeout=8, referer=referer)
            if fin and host_of(fin) != h:
                resolved.append(f"{h}->{host_of(fin)}")
            else:
                for inner in IFRAME_RE.findall(body)[:2]:
                    ih = host_of(inner)
                    if ih and ih != h:
                        resolved.append(f"{h}->{ih}")
                if not resolved and code == 200:
                    resolved.append(f"{h}(http200/{len(body)}b)")
    return resolved


def find_watch_links(search_html: str, base_url: str, query: str, is_json: bool = False) -> List[Tuple[int, str]]:
    tokens = [t for t in re.sub(r'[^a-z0-9 ]+', ' ', query.lower()).split() if len(t) >= 2]
    scored: List[Tuple[int, str]] = []
    seen = set()
    if is_json:
        try:
            data = json.loads(search_html)
            if isinstance(data, list):
                for item in data[:8]:
                    if not isinstance(item, dict):
                        continue
                    link = str(item.get("url") or item.get("link") or "")
                    title = str(item.get("title") or "").lower()
                    if link.startswith("http") and link not in seen:
                        seen.add(link)
                        sc = sum(25 for t in tokens if t in title or t in link.lower())
                        scored.append((sc + 10, link))
        except Exception:
            pass
        return sorted(scored, key=lambda x: -x[0])[:5]

    base_host = host_of(base_url)
    for m in LINK_RE.finditer(search_html):
        href = html.unescape(m.group(1)).strip()
        if not href or href.startswith(("#", "javascript:", "mailto:")):
            continue
        ab = urllib.parse.urljoin(base_url, href).split("#", 1)[0]
        if host_of(ab) != base_host or ab in seen:
            continue
        path = urllib.parse.urlparse(ab).path.lower()
        if path in ("/", "") or re.search(r'/(login|register|vip|dmca|privacy|terms|contact|about|tag|category|genre|author|page)(/|$)', path):
            continue
        label = strip_tags(m.group(2)).lower()
        if not label and len(path) < 4:
            continue
        sc = 0
        matched_tokens = 0
        for t in tokens:
            in_lbl = t in label
            in_path = t in path
            if in_lbl or in_path:
                matched_tokens += 1
            if in_lbl:
                sc += 25
            if in_path:
                sc += 15
        # Require strong token coverage so "Re Zero" never matches "Cyber Formula Zero".
        if len(tokens) >= 2 and matched_tokens < 2:
            continue
        if re.search(r'/(series|movie|movies|watch|anime|tv|show|film|episode)/', path):
            sc += 20
        if re.search(r'/ep(?:isode)?[-_/]1(?:/|\?|$)', path):
            sc += 15
        elif re.search(r'/ep(?:isode)?[-_/]\d+(?:/|\?|$)', path):
            sc -= 20
        if re.search(r'(movie|ova|special|recap|frozen-bond|memory-snow)', path) and ("zero" in query.lower() or "breaking" in query.lower()):
            sc -= 35
        if sc >= 35:
            seen.add(ab)
            scored.append((sc, ab))
    scored.sort(key=lambda x: -x[0])
    return scored[:5]


def inspect_watch_page(page_html: str, page_url: str, res: SiteResult) -> None:
    low = page_html.lower()
    if any(m in low for m in VIP_MARKERS):
        res.vip_wall = True
    if SERVER_QUERY_RE.search(page_html):
        res.has_server_query_params = True
    if PACKER_RE.search(page_html):
        res.has_packer = True
    if JSONLD_VIDEO_RE.search(page_html):
        res.has_jsonld_video = True

    media = []
    for m in MEDIA_RE.findall(page_html.replace("\\/", "/")):
        if any(ext in m.lower() for ext in (".m3u8", ".mpd", ".mp4", ".webm", ".mkv")):
            if m not in media:
                media.append(m)
    res.direct_media_count = len(media)
    res.direct_media_samples = media[:3]

    embeds: List[str] = []
    for raw in IFRAME_RE.findall(page_html) + DATA_EMBED_RE.findall(page_html):
        u = html.unescape(raw).replace("\\/", "/").strip()
        if not u or u.startswith(("about:", "javascript:", "data:")):
            continue
        if u.startswith("//"):
            u = "https:" + u
        if u.startswith("http") and not any(n in u.lower() for n in ("facebook", "twitter", "recaptcha", "disqus", "googletagmanager", "doubleclick", "adsterra")):
            if u not in embeds:
                embeds.append(u)

    hosts: List[str] = []
    extractors: List[str] = []
    for u in embeds:
        h = host_of(u)
        if h and h not in hosts:
            hosts.append(h)
        lu = u.lower()
        for key, ext_name in KNOWN_NOVA_HOSTERS.items():
            if key in lu and ext_name not in extractors:
                extractors.append(ext_name)
    res.iframe_hosts = hosts[:8]
    res.matched_extractors = extractors[:8]

    # Check dropdown server labels / values (wlext / WordPress player switchers)
    dropdowns: List[str] = []
    for val, lbl in OPTION_RE.findall(page_html):
        clean_lbl = strip_tags(lbl)
        if ("server=" in val.lower() or "http" in val.lower() or len(clean_lbl) <= 24) and clean_lbl and clean_lbl.lower() not in ("select value", "select server", "all"):
            if any(k in val.lower() for k in ("server=", "http", "embed", "player", "ep")) or any(k in clean_lbl.lower() for k in ("server", "cajita", "omma", "romantica", "dood", "stream", "filemoon", "vid")):
                dropdowns.append(f"{clean_lbl}:{val[:40]}")
    res.dropdown_servers = dropdowns[:8]

    ajax_hits = []
    for m in AJAX_RE.finditer(page_html):
        val = m.group(1) or m.group(0)
        if val and val not in ajax_hits and len(val) < 120:
            ajax_hits.append(val)
    res.ajax_endpoints = ajax_hits[:5]


def probe_one_site(seed: SiteSeed) -> SiteResult:
    res = SiteResult(name=seed.name, url=seed.url, section=seed.section, query_used=seed.query)
    code, final_url, body, ms, err = fetch_url(seed.url, timeout=10)
    res.http_status = code
    res.final_url = final_url
    res.latency_ms = ms
    res.home_bytes = len(body)
    res.error = err

    if code == 0:
        if "Name or service not known" in err or "nodename nor servname" in err or "getaddrinfo" in err:
            res.outcome = "DEAD_DNS"
            res.stuck_at = "STAGE_1_REACH"
            res.recommended_engine = "Skip / dead domain"
        else:
            res.outcome = "UNREACHABLE_NET"
            res.stuck_at = "STAGE_1_REACH"
            res.recommended_engine = "Retry with DoH / WebView"
        return res

    title_m = TITLE_RE.search(body)
    res.home_title = strip_tags(title_m.group(1))[:100] if title_m else ""
    res.bot_wall = detect_bot_wall(code, body)
    res.platform = classify_platform(body, final_url)

    if res.bot_wall:
        res.outcome = "BOT_WALLED"
        res.stuck_at = "STAGE_1_REACH"
        res.recommended_engine = "WebView cookie handoff / human browser session"
        return res

    if code >= 400:
        res.outcome = "HTTP_ERROR"
        res.stuck_at = "STAGE_1_REACH"
        res.recommended_engine = "Check mirror / mark degraded"
        return res

    home_hash = hashlib.md5(body[:12000].encode("utf-8", "ignore")).hexdigest()
    home_len = len(body)

    # Also capture any direct embeds / AJAX clues on homepage
    inspect_watch_page(body, final_url, res)

    if res.platform in ("NEXTJS_SPA", "NUXT_SPA", "SVELTEKIT_SPA", "VITE_REACT_SPA", "EMBED_FRONTEND", "TMDB_API_FRONTEND"):
        is_series = "tv" in seed.section.lower() or "anime" in seed.section.lower()
        tmdb_url, tmdb_code, tmdb_body = probe_tmdb_routes(final_url, is_series=is_series)
        if tmdb_url:
            res.matched_watch_page = tmdb_url
            res.watch_status = tmdb_code
            inspect_watch_page(tmdb_body, tmdb_url, res)
            res.outcome = "SPA_TMDB_ROUTE_OK"
            res.stuck_at = "STAGE_5_JS_HYDRATE"
            res.recommended_engine = f"Direct TMDB URL route works ({urllib.parse.urlparse(tmdb_url).path}) -> WebView media sniff"
        else:
            res.outcome = "SPA_NEEDS_WEBVIEW_OR_API"
            res.stuck_at = "STAGE_2_JS_RENDER"
            res.recommended_engine = (
                "TMDB direct URL / API interceptor"
                if res.platform in ("EMBED_FRONTEND", "TMDB_API_FRONTEND")
                else "Headless WebView search + XHR/m3u8 sniffer"
            )
        return res

    # Stage 3: Search discovery (with homepage-echo detection!)
    templates = candidate_search_templates(res.platform, body, final_url)
    saw_echo = False
    winning_tpl = ""
    winning_links: List[Tuple[int, str]] = []
    for tpl in templates:
        s_url = build_search_url(tpl, seed.query)
        s_code, s_final, s_body, _, _ = fetch_url(s_url, timeout=9, referer=final_url)
        if s_code != 200 or not s_body:
            continue
        is_json = "wp-json" in tpl or s_body.lstrip().startswith(("[", "{"))
        if not is_json:
            s_hash = hashlib.md5(s_body[:12000].encode("utf-8", "ignore")).hexdigest()
            s_title_m = TITLE_RE.search(s_body)
            s_title = strip_tags(s_title_m.group(1))[:100] if s_title_m else ""
            if s_hash == home_hash or (abs(len(s_body) - home_len) < 200 and s_title == res.home_title):
                saw_echo = True
                continue
        links = find_watch_links(s_body, s_final, seed.query, is_json=is_json)
        if links:
            winning_tpl = tpl
            winning_links = links
            break

    if winning_tpl:
        res.search_template = winning_tpl
        res.search_status = "MATCHED"
        res.search_candidates = [u for _, u in winning_links]
    elif saw_echo:
        res.search_status = "HOMEPAGE_ECHO_ONLY"
        res.outcome = "SEARCH_HOMEPAGE_ECHO"
        res.stuck_at = "STAGE_3_SEARCH"
        res.recommended_engine = "Try POST search / WebView search bar / site-specific template"
        return res
    else:
        res.search_status = "NO_TEMPLATE_MATCH"
        res.outcome = "SEARCH_MISS"
        res.stuck_at = "STAGE_3_SEARCH"
        res.recommended_engine = "Discover search endpoint via WebView / manual template"
        return res

    # Stage 4 & 5: Follow best matching watch page and extract players/media
    watch_url = winning_links[0][1]
    res.matched_watch_page = watch_url
    w_code, w_final, w_body, _, w_err = fetch_url(watch_url, timeout=10, referer=final_url)
    res.watch_status = w_code
    if w_code != 200 or not w_body:
        res.outcome = "WATCH_PAGE_BLOCKED"
        res.stuck_at = "STAGE_4_WATCH_PAGE"
        res.recommended_engine = f"Retry watch page in WebView ({w_err or w_code})"
        return res

    # Reset homepage observations and inspect actual watch page
    res.direct_media_count = 0
    res.direct_media_samples = []
    res.iframe_hosts = []
    res.matched_extractors = []
    res.dropdown_servers = []
    res.ajax_endpoints = []
    res.has_packer = False
    res.has_jsonld_video = False
    res.has_server_query_params = False
    inspect_watch_page(w_body, w_final, res)

    # Follow wlext-style ?server=<name>&episode=001 links and short.icu redirectors!
    raw_embeds = IFRAME_RE.findall(w_body) + DATA_EMBED_RE.findall(w_body)
    expanded = []
    for u in raw_embeds:
        uu = html.unescape(u).replace("\\/", "/").strip()
        if uu.startswith("//"):
            uu = "https:" + uu
        if uu.startswith("http"):
            expanded.append(uu)
    resolved_hops = inspect_short_redirects(expanded, w_final)
    if resolved_hops:
        res.iframe_hosts = list(dict.fromkeys(res.iframe_hosts + resolved_hops))[:10]
        for hop in resolved_hops:
            low_h = hop.lower()
            for key, ext_name in KNOWN_NOVA_HOSTERS.items():
                if key in low_h and ext_name not in res.matched_extractors:
                    res.matched_extractors.append(ext_name)

    if res.direct_media_count > 0:
        res.outcome = "DIRECT_STREAM_OK"
        res.stuck_at = "NONE"
        res.recommended_engine = "HTTP direct media extractor -> StreamValidator"
    elif res.matched_extractors:
        res.outcome = "HOSTER_MATCHED_IN_APP"
        res.stuck_at = "STAGE_5_HOSTER_DISPATCH"
        res.recommended_engine = f"Dispatch to existing Nova extractor(s): {', '.join(res.matched_extractors)}"
    elif res.has_packer:
        res.outcome = "PACKED_JS_FOUND"
        res.stuck_at = "STAGE_5_UNPACK"
        res.recommended_engine = "Run PackerUnpacker / GenericPackedSourceExtractor"
    elif res.dropdown_servers or res.has_server_query_params:
        res.outcome = "SERVER_DROPDOWN_SWITCHER"
        res.stuck_at = "STAGE_4_SWITCH_SERVER"
        res.recommended_engine = "Iterate ?server=/<option> entries then extract iframe/hoster"
    elif res.iframe_hosts:
        res.outcome = "IFRAME_NEEDS_WEBVIEW"
        res.stuck_at = "STAGE_5_IFRAME_SNIFF"
        res.recommended_engine = "Headless WebView iframe hop + SniffMediaFilter"
    elif res.vip_wall:
        res.outcome = "VIP_PAYWALLED"
        res.stuck_at = "STAGE_4_PAYWALL"
        res.recommended_engine = "Paywall/VIP gated — mark partial/unsupported"
    elif res.ajax_endpoints:
        res.outcome = "AJAX_PLAYER_NEEDS_EXEC"
        res.stuck_at = "STAGE_5_AJAX_API"
        res.recommended_engine = "WebView JS render or AJAX endpoint resolver"
    else:
        res.outcome = "WATCH_PAGE_NO_MEDIA"
        res.stuck_at = "STAGE_5_UNKNOWN_PLAYER"
        res.recommended_engine = "WebView full page render + XHR/media sniff"
    return res


def parse_fmhy_sites(markdown: str, max_sites: int) -> List[SiteSeed]:
    seeds: List[SiteSeed] = [
        SiteSeed("https://wlext.is/", "WLEXT (User)", "User Reported", query="Lola Volcan"),
        SiteSeed("https://anisuge.tv/", "AniSuge (User)", "User Reported", query="Re Zero"),
    ]
    seen_hosts = {host_of(s.url) for s in seeds}
    section = "General"
    skip_section = False
    link_pat = re.compile(r'\[([^\]]{1,45})\]\((https?://[^)\s]+)\)')

    for line in markdown.splitlines():
        st = line.strip()
        if st.startswith("#"):
            section = re.sub(r'^#+\s*[▷►⭐🌟🎬📺🍿]?\s*', '', st).strip()
            skip_section = bool(SKIP_SECTION_RE.search(section))
            continue
        if skip_section or not st.startswith("*"):
            continue
        is_anime = "anime" in section.lower()
        q = "Re Zero" if is_anime else ("Breaking Bad" if "tv" in section.lower() else "Inception")
        # Grab primary site link(s) per bullet (avoid bloating with mirrors [2], [3])
        for label, url in link_pat.findall(st):
            clean_label = label.strip().strip("*_")
            if clean_label in ("2", "3", "4", "5", "6", "Status", "Discord", "Telegram", "GitHub", "Backup", "Mirror", "Mirrors", "Rentry", "Proxy", "Extension", "Blog"):
                continue
            if is_skip_url(url):
                continue
            h = host_of(url)
            if not h or h in seen_hosts:
                continue
            seen_hosts.add(h)
            seeds.append(SiteSeed(url=url, name=clean_label or h, section=section, query=q))
            if len(seeds) >= max_sites:
                return seeds
    return seeds


def write_outputs(results: List[SiteResult], out_dir: str, total_parsed: int) -> None:
    os.makedirs(out_dir, exist_ok=True)
    json_path = os.path.join(out_dir, "fmhy-results.json")
    md_path = os.path.join(out_dir, "fmhy-report.md")

    with open(json_path, "w", encoding="utf-8") as f:
        json.dump(
            {
                "generated_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
                "source": FMHY_VIDEO_URL,
                "total_probed": len(results),
                "total_parsed": total_parsed,
                "results": [asdict(r) for r in results],
            },
            f,
            indent=2,
        )

    outcomes = Counter(r.outcome for r in results)
    platforms = Counter(r.platform for r in results)
    stuck = Counter(r.stuck_at for r in results)
    extractors = Counter(e for r in results for e in r.matched_extractors)

    lines = [
        "# FMHY Universal Website Engine Lab Report",
        "",
        f"- **Generated**: {time.strftime('%Y-%m-%d %H:%M UTC', time.gmtime())}",
        f"- **Sites probed**: **{len(results)}** (live from `fmhy/edit/docs/video.md` + user sites `wlext.is` & `anisuge.tv`)",
        "",
        "## Outcome Breakdown",
        "| Outcome | Count | % |",
        "|---|---:|---:|",
    ]
    for k, v in outcomes.most_common():
        pct = (v * 100.0 / len(results)) if results else 0.0
        lines.append(f"| `{k}` | {v} | {pct:.1f}% |")

    lines += ["", "## Platform Classification", "| Platform | Count |", "|---|---:|"]
    for k, v in platforms.most_common():
        lines.append(f"| `{k}` | {v} |")

    lines += ["", "## Where the Pipeline Gets Stuck", "| Stuck Stage | Count |", "|---|---:|"]
    for k, v in stuck.most_common():
        lines.append(f"| `{k or 'NONE'}` | {v} |")

    if extractors:
        lines += ["", "## Existing Nova Extractors Matched Live", "| Extractor | Hits |", "|---|---:|"]
        for k, v in extractors.most_common(25):
            lines.append(f"| `{k}` | {v} |")

    lines += ["", "## Spotlight: User-Reported Sites (`wlext.is` & `anisuge.tv`)"]
    for r in results:
        if r.section == "User Reported":
            lines += [
                f"### {r.name} — `{r.url}`",
                f"- **HTTP**: `{r.http_status}` ({r.latency_ms}ms, {r.home_bytes}b) · **Platform**: `{r.platform}` · **Bot wall**: `{r.bot_wall or 'none'}` · **VIP**: `{r.vip_wall}`",
                f"- **Winning search template**: `{r.search_template or r.search_status}`",
                f"- **Matched watch page**: `{r.matched_watch_page or 'none'}` (HTTP `{r.watch_status}`)",
                f"- **Direct media**: `{r.direct_media_count}` · **Iframes**: `{', '.join(r.iframe_hosts) or 'none'}`",
                f"- **Matched Nova extractors**: `{', '.join(r.matched_extractors) or 'none'}`",
                f"- **Dropdown/server params**: `{', '.join(r.dropdown_servers[:5]) or 'none'}`",
                f"- **Outcome**: **`{r.outcome}`** (`{r.stuck_at}`) → *{r.recommended_engine}*",
                "",
            ]

    lines += [
        "## Full Site Matrix",
        "| Site | Section | HTTP | Platform | Search | Outcome | Stuck At | Extractors / Iframes |",
        "|---|---|---:|---|---|---|---|---|",
    ]
    for r in results:
        info = ", ".join(r.matched_extractors[:2] or r.iframe_hosts[:2] or [r.bot_wall or r.error[:24] or "-"])
        tpl = r.search_template.replace(origin_of(r.final_url or r.url), "") if r.search_template else r.search_status
        lines.append(
            f"| [{r.name}]({r.url}) | {r.section[:18]} | {r.http_status} | `{r.platform}` | `{tpl[:24]}` | `{r.outcome}` | `{r.stuck_at}` | {info[:40]} |"
        )

    with open(md_path, "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")
    print(f"Wrote {md_path} and {json_path} ({len(results)} sites).")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--max-sites", type=int, default=180)
    parser.add_argument("--workers", type=int, default=20)
    parser.add_argument("--out-dir", default="artifacts/website-lab")
    args = parser.parse_args()

    md = ""
    used_url = ""
    for candidate in FMHY_VIDEO_URLS:
        print(f"Fetching FMHY video guide: {candidate}", flush=True)
        code, _, body, ms, err = fetch_url(candidate, timeout=20)
        print(f"  -> HTTP {code} bytes={len(body)} ms={ms} err={err}", flush=True)
        if code == 200 and len(body) > 1000:
            md = body
            used_url = candidate
            break
    if not md:
        print("WARN: Could not fetch remote FMHY guide; falling back to core seed list.", flush=True)
        seeds = [
            SiteSeed("https://wlext.is/", "WLEXT (User)", "User Reported", query="Lola Volcan"),
            SiteSeed("https://anisuge.tv/", "AniSuge (User)", "User Reported", query="Re Zero"),
        ]
    else:
        print(f"Fetched FMHY list from {used_url} ({len(md)} bytes).", flush=True)
        seeds = parse_fmhy_sites(md, max_sites=args.max_sites)
    print(f"Parsed {len(seeds)} unique candidate sites. Probing with {args.workers} workers...", flush=True)

    results: List[SiteResult] = []
    with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as pool:
        fut_to_seed = {pool.submit(probe_one_site, s): s for s in seeds}
        done = 0
        for fut in concurrent.futures.as_completed(fut_to_seed):
            done += 1
            seed = fut_to_seed[fut]
            try:
                r = fut.result()
            except Exception as e:
                r = SiteResult(
                    name=seed.name,
                    url=seed.url,
                    section=seed.section,
                    query_used=seed.query,
                    outcome="EXCEPTION",
                    stuck_at="SCRIPT_ERROR",
                    error=f"{type(e).__name__}: {str(e)[:100]}",
                )
            results.append(r)
            if done % 20 == 0 or done == len(seeds) or r.section == "User Reported":
                print(f"[{done}/{len(seeds)}] {r.name}: {r.http_status} {r.platform} -> {r.outcome} ({r.stuck_at})", flush=True)

    # Keep user-reported sites at the top, then sort by outcome + name
    results.sort(key=lambda r: (0 if r.section == "User Reported" else 1, r.outcome, r.name.lower()))
    write_outputs(results, args.out_dir, total_parsed=len(seeds))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
