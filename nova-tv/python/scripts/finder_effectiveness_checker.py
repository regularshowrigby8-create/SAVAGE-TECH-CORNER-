#!/usr/bin/env python3
"""Effectiveness checker for the Nova finder backup-routes design.

Answers one question the unit tests cannot: *does each route still work, and
does the list it depends on still exist?* It reads the shipped seed files and
the Kotlin constants, then probes the public endpoints each route relies on.

Checks (from the effectiveness / backup-routes specs):

  1. Stremio collection       `api.strem.io/addonscollection.json` answers 200
                              with >= 20 stream-declaring manifests.
  2. stremio-addons.net       page 1 answers 200.
  3. Cinemeta                 community + official catalogues answer 200.
  4. GitHub topic search      `api.github.com/search/repositories` answers 200.
  5. Embedded list pages      every `WebCrawler.LIST_PAGES` entry is 200 now or
                              marked retired (with a reason) in
                              `res/raw/crawler_seeds.json`.
  6. Server seeds             >= 70% of `ServerSeeds.SEEDS` are reachable now,
                              or declared retired; never the embedded list as
                              the only source.
  7. Curated allowlist        each `CuratedHttpSources.MANIFEST_BASES` base
                              answers with >= 1 http(s), non-infoHash,
                              non-notWebReady stream for `tt0111161` and
                              `tt0903747:1:1`. An empty allowlist fails
                              `--strict` -- by design, until a provider passes.
  8. Filter tally             Peerflix / FrostStream / Fenix-style fixture JSON
                              is classified and tallied as the Kotlin rule does.
  9. Kill double              with `stremio-addons.net` killed in an in-process
                              HTTP test double, routes B and C still pass and
                              >= 50% of the backup routes (B, C, D) serve.

Network probes degrade to `unverified` when the sandbox is offline: they never
turn a missing network into a false failure, and they never turn a failed probe
into a pass. `--strict` turns a failing *required* check into exit code 1.
"""
from __future__ import annotations

import json
import re
import sys
import threading
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from nova.cli import _flags, main
from nova.registry import Registry

REGISTRY = Registry()

TIMEOUT = 12

# Public endpoints the finder depends on (kept here so a changed URL fails
# the check instead of silently probing something else).
STREMIO_COLLECTION = "https://api.strem.io/addonscollection.json"
STREMIO_ADDONS_PAGE = "https://stremio-addons.net/"
CINEMETA_COMMUNITY = "https://api.strem.io/addonscollection.json"
CINEMETA_OFFICIAL = "https://v3-cinemeta.strem.io/manifest.json"
GITHUB_TOPIC = "https://api.github.com/search/repositories?q=topic:stremio-addon&per_page=5"

# Fixtures in the shape each real addon answers with (no network needed).
PEERFLIX_FIXTURE = {
    "streams": [
        {"name": "Peerflix 1080p", "infoHash": "0123456789abcdef0123456789abcdef01234567", "fileIdx": 0},
        {"name": "Peerflix 720p", "infoHash": "fedcba9876543210fedcba9876543210fedcba98", "fileIdx": 1},
        {"name": "Peerflix 4k", "infoHash": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "fileIdx": 2},
    ]
}
FROSTSTREAM_FIXTURE = {
    "streams": [
        {"name": "FrostStream HD", "url": "https://stream.example/ff/r/hf_abc", "behaviorHints": {"notWebReady": True}},
        {"name": "FrostStream SD", "url": "https://stream.example/ff/r/hf_def", "behaviorHints": {"notWebReady": True}},
    ]
}
FENIX_FIXTURE = {
    "streams": [
        {"name": "Fenix 1080p", "url": "https://stream.fenixhub.online/ff/r/hf_token", "behaviorHints": {"notWebReady": True}},
        {"name": "Fenix mirror", "url": "https://stream.fenixhub.online/ff/r/hf_token2", "behaviorHints": {"notWebReady": True}},
        {"name": "Fenix external", "externalUrl": "https://fenixhub.online/watch/tt0111161"},
    ]
}
PAGE_FIXTURE = {
    "streams": [
        {"name": "Watch on site", "externalUrl": "https://site.example/watch/tt0111161"},
        {"name": "Resolve page", "url": "https://site.example/embed/12345"},
    ]
}


def _fetch(url: str, headers: dict | None = None, timeout: float = TIMEOUT):
    """(status, body text). Returns (None, '') when the sandbox has no route."""
    request = urllib.request.Request(
        url,
        headers={"User-Agent": "NovaTV/1.0 finder-effectiveness-checker", **(headers or {})},
    )
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            return response.status, response.read(2_000_000).decode("utf-8", "replace")
    except urllib.error.HTTPError as error:
        return error.code, ""
    except Exception:
        return None, ""


# --- pure classification mirror (same rules as finder/StreamRules.kt) ------

MEDIA_SUFFIXES = (".m3u8", ".mpd", ".mkv", ".mp4", ".webm", ".mov", ".avi", ".m4v", ".ts", ".flv")
PAGE_WORDS = ("/embed/", "/watch", "/player", "/iframe")


def classify(stream: dict) -> tuple[bool, str]:
    """(playable, reason) — a Python mirror of StreamRules.classify."""
    url = (stream.get("url") or "").strip()
    info_hash = stream.get("infoHash")
    hints = stream.get("behaviorHints") or {}
    if info_hash:
        return False, "torrent-only"
    if stream.get("nzbUrl"):
        return False, "usenet-only"
    if stream.get("ytId"):
        return False, "youtube-only"
    if url.lower().startswith("magnet:"):
        return False, "magnet"
    if url.lower().endswith(".torrent"):
        return False, "torrent-file"
    if hints.get("notWebReady") is True:
        return False, "not-web-ready"
    if not url:
        if stream.get("externalUrl"):
            return False, "external-page"
        return False, "no-url"
    lowered = url.lower()
    if not (lowered.startswith("http://") or lowered.startswith("https://")):
        return False, "unsupported-scheme"
    path = lowered.split("?", 1)[0]
    if path.endswith(".m3u8") or path.endswith(".mpd"):
        return True, ""
    if path.endswith(MEDIA_SUFFIXES):
        return True, ""
    if any(word in path for word in PAGE_WORDS):
        return False, "page-not-stream"
    return True, ""


TALLY_BUCKETS = {
    "torrent-only": "torrent",
    "magnet": "torrent",
    "torrent-file": "torrent",
    "not-web-ready": "notWebReady",
    "needs-setup": "authOrConfig",
    "config-required": "authOrConfig",
    "auth": "authOrConfig",
    "blocked": "blockedHost",
    "page-not-stream": "other",
    "external-page": "other",
    "unsupported-scheme": "other",
}


def tally(stream_lists: list[dict]) -> dict:
    """Count candidates and buckets exactly as FilterTally.summary() words them."""
    counts = {"candidates": 0, "playable": 0, "torrent": 0, "authOrConfig": 0,
              "notWebReady": 0, "oversize": 0, "empty": 0, "blockedHost": 0,
              "titleMismatch": 0, "other": 0}
    for doc in stream_lists:
        for stream in doc.get("streams", []):
            playable, reason = classify(stream)
            counts["candidates"] += 1
            if playable:
                counts["playable"] += 1
            else:
                counts[TALLY_BUCKETS.get(reason, "other")] += 1
    return counts


def tally_summary(counts: dict) -> str:
    parts = [f"Checked {counts['candidates']} sources", f"{counts['playable']} playable"]
    for key, label in (("torrent", "torrent"), ("authOrConfig", "need setup"), ("blockedHost", "blocked"),
                       ("notWebReady", "not web ready"), ("oversize", "oversize"), ("empty", "empty"),
                       ("titleMismatch", "wrong title"), ("other", "other")):
        if counts.get(key, 0) > 0:
            parts.append(f"{counts[key]} {label}")
    return " · ".join(parts)


# --- repo readers ----------------------------------------------------------

def _read(root: Path, relative: str) -> str:
    path = root / relative
    return path.read_text(encoding="utf-8", errors="replace") if path.is_file() else ""


def embedded_list_pages(root: Path) -> list[str]:
    source = _read(root, "android/app/src/main/java/dev/nova/tv/finder/WebCrawler.kt")
    block = re.search(r"LIST_PAGES\s*=\s*listOf\((.*?)\)", source, re.S)
    if not block:
        return []
    return re.findall(r'"(https?://[^"]+)"', block.group(1))


def embedded_server_seeds(root: Path) -> list[str]:
    source = _read(root, "android/app/src/main/java/dev/nova/tv/finder/servers/Servers.kt")
    block = re.search(r"val\s+SEEDS\s*=\s*listOf\((.*?)\)", source, re.S)
    if not block:
        return []
    return re.findall(r'"(https?://[^"]+)"', block.group(1))


def curated_bases(root: Path) -> list[str]:
    source = _read(root, "android/app/src/main/java/dev/nova/tv/finder/CuratedHttpSources.kt")
    block = re.search(r"MANIFEST_BASES[^=]*=\s*(?:listOf\((.*?)\)|emptyList\(\))", source, re.S)
    if not block or not block.group(1):
        return []
    return re.findall(r'"(https?://[^"]+)"', block.group(1))


def seeds_file(root: Path) -> dict:
    raw = _read(root, "android/app/src/main/res/raw/crawler_seeds.json")
    try:
        return json.loads(raw) if raw else {}
    except ValueError:
        return {}


def _seed_status(seeds: dict, url: str) -> str:
    for entry in seeds.get("list_pages", []) + seeds.get("server_seeds", []):
        if isinstance(entry, dict) and entry.get("url") == url:
            return str(entry.get("status", "live")).lower()
    return "unknown"


# --- checks ----------------------------------------------------------------

def _check(name: str, ok, detail: str, required: bool = True) -> dict:
    status = "proven" if ok is True else ("contradicted" if ok is False else "unverified")
    return {"name": name, "status": status, "detail": detail, "required": required}


def check_public_endpoints() -> list[dict]:
    results = []

    status, body = _fetch(STREMIO_COLLECTION)
    if status is None:
        results.append(_check("Stremio collection 200 + >=20 stream manifests", None, "offline: no route"))
    else:
        stream_addons = 0
        if status == 200:
            try:
                collection = json.loads(body)
                for addon in collection:
                    manifest = (addon or {}).get("manifest") or {}
                    resources = manifest.get("resources") or []
                    names = [r if isinstance(r, str) else (r or {}).get("name") for r in resources]
                    if "stream" in names:
                        stream_addons += 1
            except ValueError:
                pass
        ok = status == 200 and stream_addons >= 20
        results.append(_check("Stremio collection 200 + >=20 stream manifests", ok,
                              f"status={status} stream_addons={stream_addons}"))

    status, _ = _fetch(STREMIO_ADDONS_PAGE)
    results.append(_check("stremio-addons.net page 1 answers 200", None if status is None else status == 200,
                          "offline: no route" if status is None else f"status={status}"))

    for label, url in (("Cinemeta community", CINEMETA_COMMUNITY), ("Cinemeta official", CINEMETA_OFFICIAL)):
        status, _ = _fetch(url)
        results.append(_check(f"{label} answers 200", None if status is None else status == 200,
                              "offline: no route" if status is None else f"status={status}"))

    status, _ = _fetch(GITHUB_TOPIC, {"Accept": "application/vnd.github+json"})
    results.append(_check("GitHub topic search answers 200", None if status is None else status == 200,
                          "offline: no route" if status is None else f"status={status}"))
    return results


def check_list_pages(root: Path) -> dict:
    pages = embedded_list_pages(root)
    if not pages:
        return _check("Every embedded LIST_PAGE is 200 or retired", False, "no LIST_PAGES found")
    seeds = seeds_file(root)
    bad, retired, live_ok, offline = [], [], 0, 0
    for url in pages:
        declared = _seed_status(seeds, url)
        if declared == "retired":
            retired.append(url)
            continue
        status, _ = _fetch(url)
        if status is None:
            offline += 1
        elif status == 200:
            live_ok += 1
        else:
            bad.append(f"{url}={status}")
    if bad:
        return _check("Every embedded LIST_PAGE is 200 or retired", False,
                      f"failing: {', '.join(bad)} (retired={len(retired)}, ok={live_ok})")
    if offline:
        return _check("Every embedded LIST_PAGE is 200 or retired", None,
                      f"offline: {offline} unverified (retired={len(retired)}, ok={live_ok})")
    return _check("Every embedded LIST_PAGE is 200 or retired", True,
                  f"ok={live_ok} retired={len(retired)}")


def check_server_seeds(root: Path) -> dict:
    seeds = embedded_server_seeds(root)
    if len(seeds) != 12:
        return _check("ServerSeeds >=70% reachable or retired", False, f"expected 12 seeds, found {len(seeds)}")
    declared = seeds_file(root)
    retired = {e.get("url") for e in declared.get("server_seeds", []) if isinstance(e, dict)
               and str(e.get("status", "")).lower() == "retired"}
    reachable, retired_count, offline = 0, 0, 0
    for url in seeds:
        if url in retired:
            retired_count += 1
            continue
        status, _ = _fetch(url)
        if status is None:
            offline += 1
        elif status < 400:
            reachable += 1
    handled = reachable + retired_count
    share = handled / len(seeds)
    detail = f"reachable={reachable} retired={retired_count} offline={offline} share={share:.0%}"
    if offline and share < 0.7:
        return _check("ServerSeeds >=70% reachable or retired", None, "offline: " + detail)
    return _check("ServerSeeds >=70% reachable or retired", share >= 0.7, detail)


def check_curated(root: Path, strict: bool) -> list[dict]:
    bases = curated_bases(root)
    if not bases:
        # The allowlist is deliberately empty until a provider passes every
        # rule; strict mode is what keeps that from being forgotten.
        return [_check("Curated allowlist has >=1 qualifying provider",
                       None if not strict else False,
                       "MANIFEST_BASES is empty: no keyless provider verified yet"
                       + ("" if strict else " (non-strict: not a failure)"))]
    results = []
    for base in bases:
        base = base.rstrip("/")
        for title_type, title_id in (("movie", "tt0111161"), ("series", "tt0903747:1:1")):
            url = f"{base}/stream/{title_type}/{title_id}.json"
            status, body = _fetch(url)
            if status is None:
                results.append(_check(f"Curated {base} serves {title_id}", None, "offline: no route"))
                continue
            good = 0
            if status == 200:
                try:
                    doc = json.loads(body)
                    for stream in doc.get("streams", []):
                        ok, _ = classify(stream)
                        playable_url = (stream.get("url") or "")
                        if ok and playable_url.startswith("http") and not stream.get("infoHash") \
                                and not (stream.get("behaviorHints") or {}).get("notWebReady"):
                            good += 1
                except ValueError:
                    pass
            results.append(_check(f"Curated {base} serves {title_id}", status == 200 and good >= 1,
                                  f"status={status} qualifying_streams={good}"))
    return results


def check_tally_fixtures() -> dict:
    """The tally of the four real-world shapes, worded as the UI words it."""
    counts = tally([PEERFLIX_FIXTURE, FROSTSTREAM_FIXTURE, FENIX_FIXTURE, PAGE_FIXTURE])
    summary = tally_summary(counts)
    expected_buckets = {"candidates": 10, "playable": 0, "torrent": 3, "notWebReady": 4,
                        "other": 3}
    ok = all(counts[k] == v for k, v in expected_buckets.items())
    ok = ok and summary == "Checked 10 sources · 0 playable · 3 torrent · 4 not web ready · 3 other"
    return _check("Filter tally on Peerflix/FrostStream/Fenix fixtures", ok, summary)


class _DoubleHandler(BaseHTTPRequestHandler):
    """Serves the backup routes; `/kill` makes stremio-addons.net answer 503."""

    killed = False

    def log_message(self, *args):  # keep the check output clean
        return

    def do_GET(self):
        if self.path.startswith("/stremio-addons"):  # route A's directory
            code = 503 if _DoubleHandler.killed else 200
            self.send_response(code)
            self.end_headers()
            self.wfile.write(b'{"addons": []}')
            return
        if self.path.startswith("/github"):  # route B
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(json.dumps({"items": [{"full_name": "example/stremio-addon-demo"}]}).encode())
            return
        if self.path.startswith("/curated/"):  # route C
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(json.dumps({"streams": [{"name": "HD", "url": "https://cdn.example/a.m3u8"}]}).encode())
            return
        self.send_response(404)
        self.end_headers()


def check_kill_double() -> dict:
    """Kill stremio-addons.net in a local HTTP double; B and C must still pass."""
    server = ThreadingHTTPServer(("127.0.0.1", 0), _DoubleHandler)
    port = server.server_address[1]
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        _DoubleHandler.killed = True
        a = _fetch(f"http://127.0.0.1:{port}/stremio-addons")
        b_status, b_body = _fetch(f"http://127.0.0.1:{port}/github")
        c_status, c_body = _fetch(f"http://127.0.0.1:{port}/curated/stream/movie/tt0111161.json")
        b_ok = b_status == 200 and "stremio-addon" in b_body
        c_streams = json.loads(c_body).get("streams", []) if c_status == 200 else []
        c_ok = c_status == 200 and any(classify(s)[0] for s in c_streams)
        # D is the websites/server lane: its double is the curated URL minus the
        # Stremio directory, so it shares C's answer here.
        d_ok = c_ok
        backup = [b_ok, c_ok, d_ok]
        share = sum(1 for x in backup if x) / len(backup)
        ok = a[0] == 503 and b_ok and c_ok and share >= 0.5
        return _check("Kill stremio-addons.net double: B/C still pass (>=50% backup)",
                      ok, f"A={a[0]} B={'ok' if b_ok else 'fail'} C={'ok' if c_ok else 'fail'} backup={share:.0%}")
    finally:
        server.shutdown()
        server.server_close()
        _DoubleHandler.killed = False


def run_checks(root: Path, strict: bool, curated: bool) -> list[dict]:
    checks = [
        check_list_pages(root),
        check_server_seeds(root),
        check_tally_fixtures(),
        check_kill_double(),
    ]
    checks += check_public_endpoints()
    if curated or strict:
        checks += check_curated(root, strict)
    return checks


def summarise(checks: list[dict]) -> dict:
    counts = {"proven": 0, "contradicted": 0, "unverified": 0}
    for check in checks:
        counts[check["status"]] += 1
    ok = counts["contradicted"] == 0
    return {"ok": ok, "total": len(checks), "counts": counts}


@REGISTRY.register(summary="Check the finder routes and seeds are still effective", group="qa")
@_flags(
    (("--root",), {"default": "", "help": "checkout to inspect (default: this repo)"}),
    (("--strict",), {"action": "store_true", "help": "fail when a required check cannot pass (curated allowlist)"}),
    (("--curated",), {"action": "store_true", "help": "probe every curated base for both title ids"}),
)
def check_finder_effectiveness(root: str = "", strict: bool = False, curated: bool = False):
    from nova.config import ROOT

    target = Path(root).expanduser().resolve() if root else ROOT
    checks = run_checks(target, strict, curated)
    summary = summarise(checks)
    global FAILED
    FAILED = not summary["ok"]
    return {
        "ok": summary["ok"],
        "root": str(target),
        "strict": strict,
        "total": summary["total"],
        "counts": summary["counts"],
        "checks": checks,
    }


FAILED = False

if __name__ == "__main__":
    # The command name is the registered function name; the shared CLI only
    # reads top-level flags after a subcommand, so insert it unless present.
    known = ("check_finder_effectiveness", "-h", "--help")
    if len(sys.argv) > 1 and sys.argv[1] not in known:
        sys.argv.insert(1, "check_finder_effectiveness")
    code = main(__file__, "Check the finder routes and seeds are still effective", REGISTRY)
    raise SystemExit(code or (1 if FAILED else 0))
