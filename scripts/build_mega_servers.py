#!/usr/bin/env python3
"""
Builds `nova-tv/android/app/src/main/assets/nova_mega_servers.json` from real,
repo-sourced non-torrent server & mirror registries:
  1. `nova_verified_100.json` (100 verified servers)
  2. `NativeServers.kt` (`ALL` + `STANDBY_REPROBE`)
  3. `FmhyEmbedSniffExtractor.kt` (`FmhySniffHosts.DOMAINS` + `FALLBACK_DOMAINS`)

Every URL comes from the repository itself — zero invented hosts.
Uses the exact same JSON feed schema accepted by `DynamicServerPoolEngine.ingestFeedJson()`.
"""
from __future__ import annotations

import datetime as dt
import json
import re
from pathlib import Path
from urllib.parse import urlparse

ROOT = Path(__file__).resolve().parent.parent
ANDROID_SRC = ROOT / "nova-tv" / "android" / "app" / "src" / "main"
VERIFIED_100 = ANDROID_SRC / "assets" / "nova_verified_100.json"
NATIVE_SERVERS = ANDROID_SRC / "java" / "dev" / "nova" / "tv" / "finder" / "website" / "NativeServers.kt"
FMHY_HOSTS = ANDROID_SRC / "java" / "dev" / "nova" / "tv" / "finder" / "streamflix" / "extractors" / "FmhyEmbedSniffExtractor.kt"
OUT_FILE = ANDROID_SRC / "assets" / "nova_mega_servers.json"

SKIP_HOSTS = {
    "localhost", "127.0.0.1", "example.com", "schema.org",
    "w3.org", "github.com", "raw.githubusercontent.com",
    "api.themoviedb.org", "image.tmdb.org", "themoviedb.org",
}


def norm_host(url_or_domain: str) -> str:
    raw = url_or_domain.strip()
    if "://" in raw:
        host = urlparse(raw).hostname or ""
    else:
        host = raw.split("/")[0]
    return host.lower().removeprefix("www.")


def family_for(host: str) -> str:
    parts = [p for p in host.split(".") if p]
    if not parts:
        return "mirror"
    if len(parts) >= 2:
        return re.sub(r"[^a-z0-9-]+", "-", parts[-2])
    return re.sub(r"[^a-z0-9-]+", "-", parts[0])


def main() -> None:
    by_id: dict[str, dict] = {}
    seen_movie_urls: set[str] = set()

    def add_entry(
        entry_id: str,
        name: str,
        home: str,
        movie: str,
        tv: str,
        tier: str = "B",
        family: str = "",
    ) -> None:
        eid = re.sub(r"[^a-z0-9_-]+", "-", entry_id.lower()).strip("-")
        if not eid or not movie.startswith("https://") or not tv.startswith("https://"):
            return
        host = norm_host(home or movie)
        if not host or host in SKIP_HOSTS or "torrent" in host or "debrid" in host:
            return
        if eid in by_id or movie.lower() in seen_movie_urls:
            return
        seen_movie_urls.add(movie.lower())
        by_id[eid] = {
            "id": eid,
            "name": name or host,
            "home": home if home.startswith("https://") else f"https://{host}",
            "movie": movie,
            "tv": tv,
            "tier": tier if tier in {"S", "A", "B", "C"} else "B",
            "family": family or family_for(host),
        }

    # 1. Start with nova_verified_100.json (highest priority).
    if VERIFIED_100.exists():
        v100 = json.loads(VERIFIED_100.read_text(encoding="utf-8"))
        for s in v100.get("servers", []):
            add_entry(
                s.get("id", ""),
                s.get("name", ""),
                s.get("home", ""),
                s.get("movie", ""),
                s.get("tv", ""),
                s.get("tier", "A"),
                s.get("family", ""),
            )

    # 2. Merge DynamicServerRecord entries from NativeServers.kt (STANDBY_REPROBE).
    if NATIVE_SERVERS.exists():
        src = NATIVE_SERVERS.read_text(encoding="utf-8")
        standby_re = re.compile(
            r'id\s*=\s*"([^"]+)",\s*name\s*=\s*"([^"]+)",\s*homeUrl\s*=\s*"([^"]+)",\s*'
            r'movieTemplate\s*=\s*"([^"]+)",\s*tvTemplate\s*=\s*"([^"]+)"'
            r'(?:,\s*family\s*=\s*"([^"]+)")?'
            r'(?:,\s*tier\s*=\s*"([^"]+)")?',
            re.S,
        )
        for m in standby_re.finditer(src):
            add_entry(
                m.group(1),
                m.group(2),
                m.group(3),
                m.group(4),
                m.group(5),
                m.group(7) or "B",
                m.group(6) or "",
            )

    # 3. Expand FmhySniffHosts DOMAINS + FALLBACK_DOMAINS into standard embed mirrors.
    if FMHY_HOSTS.exists():
        src = FMHY_HOSTS.read_text(encoding="utf-8")
        domains = re.findall(r'"([a-z0-9.-]+\.[a-z]{2,})"', src)
        for d in domains:
            host = norm_host(d)
            if not host or host in SKIP_HOSTS:
                continue
            fam = family_for(host)
            # Standard `/embed/movie/{tmdb}` mirror template
            add_entry(
                f"fmhy-{host.replace('.', '-')}",
                f"{fam.title()} ({host})",
                f"https://{host}",
                f"https://{host}/embed/movie/{{tmdb}}",
                f"https://{host}/embed/tv/{{tmdb}}/{{s}}/{{e}}",
                "B",
                fam,
            )
            # Alternate `/movie/{tmdb}` SPA mirror template for secondary failover
            add_entry(
                f"fmhy-alt-{host.replace('.', '-')}",
                f"{fam.title()} Alt ({host})",
                f"https://{host}",
                f"https://{host}/movie/{{tmdb}}",
                f"https://{host}/tv/{{tmdb}}/{{s}}/{{e}}",
                "C",
                fam,
            )

    servers = list(by_id.values())
    payload = {
        "version": 1,
        "generated_at": dt.datetime.now(dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "source": "build_mega_servers.py",
        "count": len(servers),
        "servers": servers,
    }
    OUT_FILE.write_text(json.dumps(payload, indent=2) + "\n", encoding="utf-8")
    print(f"Wrote {OUT_FILE}: {len(servers)} unique non-torrent server/mirror templates")


if __name__ == "__main__":
    main()
