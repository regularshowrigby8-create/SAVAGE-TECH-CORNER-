#!/usr/bin/env python3
"""
tools/packgen/packgen.py — Compiles repo-sourced server & mirror registries into
an uncompressed, SHA-256-verified, memory-mappable `NVPK` binary pack:
  nova-tv/android/app/src/main/assets/nova_plane.pack

Applies Slot Algebra (`template x mirrors x slots`) across real non-torrent
families from the repository (`nova_mega_servers.json`, `nova_verified_100.json`,
`FmhyEmbedSniffExtractor.kt`) — zero invented hosts!
"""
from __future__ import annotations

import datetime as dt
import hashlib
import json
import re
import struct
from pathlib import Path
from urllib.parse import urlparse

ROOT = Path(__file__).resolve().parent.parent.parent
ASSETS = ROOT / "nova-tv" / "android" / "app" / "src" / "main" / "assets"
MEGA_JSON = ASSETS / "nova_mega_servers.json"
VERIFIED_100 = ASSETS / "nova_verified_100.json"
OUT_PACK = ASSETS / "nova_plane.pack"

HEADER_SIZE = 60
MAGIC = b"NVPK"
VERSION = 1
FLAG_SHA256 = 0x0002

TIER_WEIGHT = {"S": 3000, "A": 2000, "B": 1000, "C": 500}
DELIVERY_DIRECT = 0
DELIVERY_IFRAME = 1
DELIVERY_CHAIN = 2

TYPE_MOVIE = 0x1
TYPE_TV = 0x2
TYPE_BOTH = 0x3

# Accept TMDB (bit 0) + IMDB (bit 1)
ACCEPTS_TMDB = 1 << 0
ACCEPTS_TMDB_IMDB = (1 << 0) | (1 << 1)

# Multi-server slot fanout for embed providers that support `?server=N` switching
SLOT_RANGE = (1, 2, 3, 4, 5, 6)
SLOT_CAPABLE_FAMILIES = {
    "vidsrc", "vidsrcme", "vidfast", "vidcore", "vidlink", "vidrock",
    "vidzee", "vidnest", "vidbox", "vidjoy", "vidify", "rivestream",
    "flixer", "mapple", "anyembed", "autoembed", "multiembed", "2embed",
    "smashystream", "vsembed", "bingebox", "nontongo", "pstream",
    "reelix", "arrowtv", "wolftv", "pressplayz", "embed", "moviesapi",
    "111movies", "111flix", "catflix", "cinemaos", "vidking",
}


def encode_short_str(s: str) -> bytes:
    b = s.encode("utf-8")[:65535]
    return struct.pack("<H", len(b)) + b


def host_of(url: str) -> str:
    return (urlparse(url).hostname or "").lower().removeprefix("www.")


def main() -> None:
    src_files = [p for p in [MEGA_JSON, VERIFIED_100] if p.exists()]
    raw_servers: list[dict] = []
    for p in src_files:
        data = json.loads(p.read_text(encoding="utf-8"))
        raw_servers.extend(data.get("servers", []))

    families_map: dict[str, tuple[str, set[str]]] = {}
    rows: list[dict] = []
    seen_keys: set[tuple[str, str, int, int]] = set()

    def ensure_family(fam_id: str, home_url: str) -> int:
        fid = re.sub(r"[^a-z0-9_-]+", "-", fam_id.lower()).strip("-") or "mirror"
        base = home_url.rstrip("/")
        if fid not in families_map:
            families_map[fid] = (base, {host_of(base)})
        else:
            families_map[fid][1].add(host_of(base))
        return list(families_map.keys()).index(fid)

    def add_row(
        fam_id: str,
        home_url: str,
        src_id: str,
        label: str,
        path_tpl: str,
        slot: int,
        type_mask: int,
        delivery: int,
        tier: str,
        height: int = 1080,
        accepts_mask: int = ACCEPTS_TMDB,
        ttl_sec: int = 1800,
    ) -> None:
        fid = re.sub(r"[^a-z0-9_-]+", "-", fam_id.lower()).strip("-") or "mirror"
        key = (fid, path_tpl, slot, type_mask)
        if key in seen_keys:
            return
        seen_keys.add(key)
        base_w = TIER_WEIGHT.get(tier, 1000)
        slot_penalty = slot * 5
        deliv_bonus = 200 if delivery == DELIVERY_DIRECT else (100 if delivery == DELIVERY_CHAIN else 0)
        weight = max(1, base_w + deliv_bonus + (height // 10) - slot_penalty)
        ensure_family(fid, home_url)
        rows.append({
            "fam_id": fid,
            "src_id": src_id,
            "label": label,
            "path_tpl": path_tpl,
            "slot": slot,
            "type_mask": type_mask,
            "accepts_mask": accepts_mask,
            "delivery": delivery,
            "verdict": 0,  # UNPROBED (Law 2: play-first!)
            "weight": weight,
            "ttl_sec": ttl_sec,
            "height": height,
        })

    for s in raw_servers:
        sid = s.get("id", "").strip()
        name = s.get("name", sid).strip()
        home = s.get("home", "").strip()
        movie = s.get("movie", "").strip()
        tv = s.get("tv", "").strip()
        tier = s.get("tier", "B").strip().upper()
        fam = (s.get("family") or host_of(home).split(".")[0] or "mirror").strip().lower()
        if not home.startswith("https://") or "torrent" in home.lower() or "debrid" in home.lower():
            continue

        is_api = "/api/" in movie or "/streams/" in movie
        delivery = DELIVERY_DIRECT if is_api else DELIVERY_IFRAME
        if "vidsrc" in fam:
            delivery = DELIVERY_CHAIN if not is_api else DELIVERY_DIRECT

        if movie.startswith("https://"):
            rel_m = movie.removeprefix(home.rstrip("/")) if movie.startswith(home.rstrip("/")) else movie
            add_row(fam, home, f"{sid}-m0", f"{name}", rel_m, 0, TYPE_MOVIE, delivery, tier, 1080, ACCEPTS_TMDB_IMDB)
            # Slot algebra: expand `?server={slot}` for multi-server embed families!
            if fam in SLOT_CAPABLE_FAMILIES and "server=" not in rel_m and not is_api:
                sep = "&" if "?" in rel_m else "?"
                for sl in SLOT_RANGE:
                    add_row(
                        fam, home, f"{sid}-ms{sl}", f"{name} · {sl}",
                        f"{rel_m}{sep}server={sl}", sl, TYPE_MOVIE, DELIVERY_IFRAME, tier, 1080, ACCEPTS_TMDB
                    )
        if tv.startswith("https://"):
            rel_t = tv.removeprefix(home.rstrip("/")) if tv.startswith(home.rstrip("/")) else tv
            add_row(fam, home, f"{sid}-t0", f"{name}", rel_t, 0, TYPE_TV, delivery, tier, 1080, ACCEPTS_TMDB_IMDB)
            if fam in SLOT_CAPABLE_FAMILIES and "server=" not in rel_t and not is_api:
                sep = "&" if "?" in rel_t else "?"
                for sl in SLOT_RANGE:
                    add_row(
                        fam, home, f"{sid}-ts{sl}", f"{name} · {sl}",
                        f"{rel_t}{sep}server={sl}", sl, TYPE_TV, DELIVERY_IFRAME, tier, 1080, ACCEPTS_TMDB
                    )

    # Physical order in pack = descending weight (reader never sorts!)
    rows.sort(key=lambda r: (-r["weight"], r["fam_id"], r["slot"], r["src_id"]))

    fam_ids = list(families_map.keys())
    fam_index = {fid: i for i, fid in enumerate(fam_ids)}

    fam_blob = bytearray()
    for fid in fam_ids:
        base, hosts = families_map[fid]
        fam_blob += encode_short_str(fid)
        fam_blob += encode_short_str(base)
        fam_blob += struct.pack("<H", min(len(hosts), 65535))

    row_blob = bytearray()
    for r in rows:
        row_blob += struct.pack(
            "<HHBBBBIIH",
            fam_index[r["fam_id"]],
            r["slot"],
            r["type_mask"],
            r["accepts_mask"],
            r["delivery"],
            r["verdict"],
            r["weight"],
            r["ttl_sec"],
            r["height"],
        )
        row_blob += encode_short_str(r["src_id"])
        row_blob += encode_short_str(r["label"])
        row_blob += encode_short_str(r["path_tpl"])

    family_offset = HEADER_SIZE
    row_offset = family_offset + len(fam_blob)
    body = bytes(fam_blob) + bytes(row_blob)
    sha = hashlib.sha256(body).digest()
    sweep_day = (dt.datetime.now(dt.timezone.utc).date() - dt.date(1970, 1, 1)).days

    header = struct.pack(
        "<4sHHIIIII32s",
        MAGIC,
        VERSION,
        FLAG_SHA256,
        sweep_day,
        len(rows),
        len(fam_ids),
        family_offset,
        row_offset,
        sha,
    )
    assert len(header) == HEADER_SIZE, f"bad header size {len(header)}"
    OUT_PACK.write_bytes(header + body)
    print(f"Wrote {OUT_PACK}: {len(rows)} compiled slots across {len(fam_ids)} families ({len(header) + len(body):,} bytes)")


if __name__ == "__main__":
    main()
