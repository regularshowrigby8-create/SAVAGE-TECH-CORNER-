#!/usr/bin/env python3
"""Sim v3: Tier-1 handshake protocols + Tier-3 string-array deobfuscator.

Mirrors, function-for-function, the new Kotlin in
finder/website/ProviderProtocols.kt (PackedHosts + doodstream), and
finder/website/StringArrayDeobfuscator.kt. The p.a.c.k.e.r unpacker is
Nova's sim-v2 `unpack_all`. Network handshakes are replayed from fixtures:
the /pass_md5 endpoint body and page HTML are local files, exactly as the
Kotlin sees them after fetch.

Cases:
  09 Doodstream /pass_md5 handshake (seconds-mode expiry)
  10 Streamtape robotlink split
  11 Mixdrop packed wurl
  12 Abyss datas blob (AES-CTR, MD5-hex key) + sssrr.org validation
  13 obfuscator.io string array (comma-operator format, hex rotation target)
  14 VidPlay RC4 id encoding + fuToken math (pure functions)
  15 VidSrc.to base64url+RC4 wrap/unwrap round-trip (pure functions)

Run: PYTHONPATH=/tmp/pycrypt python3 nova_pipeline_sim3.py
Writes results3.json / results3.txt next to this script.
"""
import base64
import hashlib
import json
import os
import re
import sys
import time
import urllib.parse

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from nova_pipeline_sim import unpack_all  # noqa: E402

from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes  # noqa: E402

HERE = os.path.dirname(os.path.abspath(__file__))
FIX = os.path.join(HERE, "fixtures")


def read_fixture(name):
    with open(os.path.join(FIX, name), encoding="utf-8") as fh:
        return fh.read()


# --- RC4 (ProviderProtocols.ProtocolCrypto.rc4) --------------------------------
def rc4(key: bytes, data: bytes) -> bytes:
    S = list(range(256))
    j = 0
    for i in range(256):
        j = (j + S[i] + key[i % len(key)]) & 0xFF
        S[i], S[j] = S[j], S[i]
    out = bytearray(len(data))
    i = j = 0
    for n in range(len(data)):
        i = (i + 1) & 0xFF
        j = (j + S[i]) & 0xFF
        S[i], S[j] = S[j], S[i]
        out[n] = data[n] ^ S[(S[i] + S[j]) & 0xFF]
    return bytes(out)


# --- Doodstream (HostProtocols.doodstream, endpoint response replayed) ----------
def doodstream_final(page_html, endpoint_response):
    endpoint = re.search(r"""["'](/pass_md5/[^"']+)["']""", page_html).group(1)
    suffix = re.search(
        r"""makePlay[\s\S]*?return[\s\S]*?["'](\?token=[^"']+)["']""", page_html).group(1)
    suffix = suffix.replace("&amp;", "&")
    seconds = bool(re.search(r"(?:Date\.now\(\)|getTime\(\))\s*/\s*1000", page_html))
    base = endpoint_response.strip()
    assert base.startswith("https://") and not any(c.isspace() for c in base)
    import random
    random.seed(42)  # deterministic shape check only; shape asserted by regex below
    rand = "".join(random.choice("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789")
                   for _ in range(10))
    expiry = int(time.time()) if seconds else int(time.time() * 1000)
    return base + rand + suffix + str(expiry), seconds, suffix


# --- Streamtape (PackedHosts.streamtape) ----------------------------------------
def streamtape(html):
    pre = re.search(
        r'div id="robotlink" style="display:none;">(.*?token=)[^&]*', html).group(1)
    token = re.search(
        r"document\.getElementById\('robotlink'\)\.innerHTML\s*=\s*.*?token=([\w-]+)", html).group(1)
    pre = pre.replace("&amp;", "&")
    return "https:" + pre + token


# --- Mixdrop (PackedHosts.mixdrop) ----------------------------------------------
def mixdrop(html, page_url="https://mixdrop.example.net/embed/animelab99"):
    text = unpack_all(html)
    m = re.search(r"""wurl\s*=\s*"?'?([^"';\s]+)""", text)
    if not m:
        return None
    found = m.group(1)
    return ("https:" + found) if found.startswith("//") else urllib.parse.urljoin(page_url, found)


# --- Abyss (PackedHosts.abyss) ----------------------------------------------------
def abyss(html, page_url):
    slug = page_url.rstrip("/").rsplit("/", 1)[-1]
    m = re.search(r"""\bconst\s+datas\s*=\s*["']([A-Za-z0-9+/=]+)["']""", html)
    if not m or len(m.group(1)) > 262144:
        return []
    outer = json.loads(base64.b64decode(m.group(1)).decode("latin-1"))
    if outer.get("slug") != slug:
        return []
    media = outer["media"]
    if isinstance(media, str):
        secret = "%s:%s:%s" % (outer.get("user_id", ""), slug, outer.get("md5_id", ""))
        key = hashlib.md5(secret.encode()).hexdigest().encode()
        cipher = Cipher(algorithms.AES(key), modes.CTR(key[:16])).decryptor()
        plain = (cipher.update(bytes(ord(c) & 0xFF for c in media)) + cipher.finalize()).decode("utf-8")
        sources = json.loads(plain)["mp4"]["sources"]
    else:
        sources = media["mp4"]["sources"]
    path_re = re.compile(r"[a-f0-9]/[a-f0-9]/[a-f0-9]/[a-f0-9]{29}\.[0-9]+\.[0-9]+")
    out = {}
    for src in sources:
        if src.get("codec") not in ("h264", None):
            continue
        base, path = src["url"], src["path"]
        size, part = src["size"], int(src["partSize"])
        bu = urllib.parse.urlparse(base)
        if not bu.netloc.endswith(".sssrr.org") or bu.path != "/":
            continue
        if not path_re.search(path):
            continue
        if path.split(".")[1] != size:
            continue
        if not (65536 <= part <= int(size)):
            continue
        out[src.get("label", path)] = base.rstrip("/") + "/" + path
    return list(dict.fromkeys(out.values()))


# --- String-array deobfuscator (StringArrayDeobfuscator.kt port) ------------------
ARRAY_BLOCK = re.compile(
    r"function\s+([A-Za-z_$][\w$]*)\s*\(\s*\)\s*\{\s*(?:var|let|const)?\s*[A-Za-z_$][\w$]*\s*=\s*\[([^\]]*)\]\s*;",
    re.S)
ROTATION_BLOCK = re.compile(
    r"\(\s*function\s*\(\s*[A-Za-z_$][\w$]*\s*,\s*[A-Za-z_$][\w$]*\s*\)\s*\{([\s\S]{0,2000}?)\}\s*\)\s*\(\s*([A-Za-z_$][\w$]*)\s*,",
    re.S)
ROTATION_CHECKSUM = re.compile(
    r"parseInt\(\s*([A-Za-z_$][\w$]*)\(\s*([^()]+?)\s*\)\s*\)\s*/\s*(0x[0-9a-fA-F]+|\d+(?:\.\d+)?)")
INDEX_FN = re.compile(
    r"function\s+([A-Za-z_$][\w$]*)\s*\([^)]*\)\s*\{\s*var\s+[A-Za-z_$][\w$]*\s*=\s*"
    r"([A-Za-z_$][\w$]*)\(\)\s*;\s*(?:return\s+)?\1\s*=\s*function\s*\(\s*([A-Za-z_$][\w$]*)"
    r"(?:\s*,[^)]*)?\s*\)\s*\{\s*([A-Za-z_$][\w$]*)\s*=\s*\3\s*-\s*(0x[0-9a-fA-F]+|\d+)\s*;\s*"
    r"return\s+([A-Za-z_$][\w$]*)\s*\[\s*\4\s*\]")
_SQ, _DQ = chr(39), chr(34)
STRING_LITERAL = re.compile(
    _SQ + r"((?:\\.|[^" + _SQ + r"\\])*)" + _SQ + "|"
    + _DQ + r"((?:\\.|[^" + _DQ + r"\\])*)" + _DQ)


def parse_js_int(t):
    t = t.strip()
    return int(t, 16) if t.lower().startswith("0x") else int(t)


def parse_js_number(t):
    t = t.strip()
    return float(int(t, 16)) if t.lower().startswith("0x") else float(t)


def parse_js_leading_int(s):
    t = s.lstrip()
    sign = 1
    i = 0
    if i < len(t) and t[i] in "+-":
        if t[i] == "-":
            sign = -1
        i += 1
    if t[i:i + 2].lower() == "0x":
        m = re.match(r"[0-9a-fA-F]+", t[i + 2:])
        return int(m.group(0), 16) * sign if m else None
    m = re.match(r"\d+", t[i:])
    return int(m.group(0)) * sign if m else None


def js_unescape(raw):
    out, i = [], 0
    while i < len(raw):
        c = raw[i]
        if c == "\\" and i + 1 < len(raw):
            n = raw[i + 1]
            out.append({"n": "\n", "r": "\r", "\\": "\\", "'": "'", '"': '"'}.get(n, n))
            i += 2
        else:
            out.append(c)
            i += 1
    return "".join(out)


def js_quote(v):
    return "'" + v.replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n") + "'"


def apply_rotation(html, arrays, index_fns):
    block = ROTATION_BLOCK.search(html)
    if not block:
        return None
    body, array_arg = block.group(1), block.group(2)
    base = arrays.get(array_arg)
    if base is None:
        return None
    by_name = {fn[0]: fn for fn in index_fns}
    terms = []
    for fn_name, arg, divisor in ROTATION_CHECKSUM.findall(body):
        fn = by_name.get(fn_name)
        if fn is None:
            continue
        terms.append((fn, parse_js_int(arg), parse_js_number(divisor)))
    if not terms:
        return None
    tm = re.search(r"\(\s*" + re.escape(array_arg) + r"\s*,\s*(0x[0-9a-fA-F]+|\d+(?:\.\d+)?)\s*\)\s*;",
                   html[block.start():])
    if not tm:
        return None
    target = parse_js_number(tm.group(1))
    for rotation in range(len(base)):
        rotated = base[rotation:] + base[:rotation]
        total, ok = 0.0, True
        for fn, raw_index, divisor in terms:
            idx = raw_index - fn[2]
            if not (0 <= idx < len(rotated)):
                ok = False
                break
            total += (parse_js_leading_int(rotated[idx]) or 0) / divisor
        if ok and abs(total - target) < 1e-9:
            return {**arrays, array_arg: rotated}
    return None


def join_adjacent(text):
    pair = re.compile(r"""'((?:\\.|[^'\\])*)'\s*\+\s*'((?:\\.|[^'\\])*)'""")
    for _ in range(64):
        new_text, n = pair.subn(
            lambda m: js_quote(js_unescape(m.group(1)) + js_unescape(m.group(2))), text)
        text = new_text
        if n == 0:
            break
    return text


def deobfuscate(html):
    if len(html) < 80:
        return html
    arrays = {}
    for m in ARRAY_BLOCK.finditer(html):
        strings = [js_unescape(g1 or g2) for g1, g2 in STRING_LITERAL.findall(m.group(2))]
        if len(strings) >= 8:
            arrays[m.group(1)] = strings
    if not arrays:
        return html
    index_fns = []  # (name, arrayName, offset)
    for m in INDEX_FN.finditer(html):
        if m.group(2) in arrays:
            index_fns.append((m.group(1), m.group(2), parse_js_int(m.group(5))))
    if not index_fns:
        return html
    table = apply_rotation(html, arrays, index_fns) or arrays
    pattern = re.compile("|".join(
        re.escape(fn[0]) + r"\(\s*(0x[0-9a-fA-F]+|\d+)\s*\)" for fn in index_fns))
    out, cursor, replaced = [], 0, 0
    for m in pattern.finditer(html):
        fn = next(f for f in index_fns if html.startswith(f[0] + "(", m.start()))
        raw = next(g for g in m.groups() if g)
        idx = parse_js_int(raw) - fn[2]
        arr = table.get(fn[1], [])
        if not (0 <= idx < len(arr)):
            continue
        out.append(html[cursor:m.start()])
        out.append(js_quote(arr[idx]))
        cursor = m.end()
        replaced += 1
    out.append(html[cursor:])
    if replaced == 0:
        return html
    return join_adjacent("".join(out))


# --- VidPlay math (ProviderExtractors.vidplay pure steps) -------------------------
def vidplay_futoken(video_id, keys, fu_key):
    decoded_id = rc4(keys[0].encode(), video_id.encode("latin-1")).decode("latin-1")
    encoded = rc4(keys[1].encode(), decoded_id.encode("latin-1"))
    encoded_id = base64.b64encode(encoded).decode().replace("/", "_")
    tokens = [ord(fu_key[i % len(fu_key)]) + ord(encoded_id[i]) for i in range(len(encoded_id))]
    return "%s,%s" % (fu_key, ",".join(str(t) for t in tokens)), encoded_id


# --- VidSrc.to wrap/unwrap ---------------------------------------------------------
def vidsrcto_unwrap(wrapped):
    padded = wrapped.strip() + "=" * ((4 - len(wrapped.strip()) % 4) % 4)
    data = base64.urlsafe_b64decode(padded.encode())
    plain = rc4(b"WXrUARXb1aDLaZjI", data).decode("latin-1")
    return urllib.parse.unquote(urllib.parse.unquote(plain))


def vidsrcto_wrap(url):
    once = urllib.parse.quote(url, safe="")
    twice = urllib.parse.quote(once, safe="")
    return base64.urlsafe_b64encode(rc4(b"WXrUARXb1aDLaZjI", twice.encode("latin-1"))).decode().rstrip("=")


def main():
    results = []

    def case(cid, name, stage, ok, detail):
        results.append({"case": cid, "name": name, "stage": stage,
                        "status": "EXTRACT" if ok else "FAIL", "detail": detail})

    # 09 Doodstream
    page09 = read_fixture("09_doodstream.html")
    cfg09 = json.loads(read_fixture("09_doodstream_endpoint.json"))
    final09, seconds09, suffix09 = doodstream_final(page09, cfg09["endpointResponse"])
    shape = re.compile(r"^" + re.escape(cfg09["endpointResponse"]) +
                       r"[A-Za-z0-9]{10}" + re.escape(cfg09["expectedSuffix"]) + r"\d{10}$")
    case("09", "doodstream-handshake", "tier1-handshake",
         bool(shape.match(final09)) and seconds09,
         "final=%s" % final09)

    # 10 Streamtape
    url10 = streamtape(read_fixture("10_streamtape.html"))
    case("10", "streamtape-robotlink", "tier1-handshake",
         url10 == "https://srvtape01.example.net/dl1/abcd1234?token=tok999-xyz",
         "url=%s" % url10)

    # 11 Mixdrop packed
    url11 = mixdrop(read_fixture("11_mixdrop_packed.html"))
    case("11", "mixdrop-packed-wurl", "tier1-packed",
         url11 == "https://mixdrop.example.net/f/animelab99.mp4",
         "url=%s" % url11)

    # 12 Abyss
    urls12 = abyss(read_fixture("12_abyss.html"), "https://abyss.example.net/embed/abyssVid42")
    case("12", "abyss-datas-blob", "tier1-handshake",
         urls12 == ["https://srv01.sssrr.org/a/b/c/0123456789abcdef0123456789abc.1048576.7"],
         "urls=%s" % urls12)

    # 13 String array
    decoded13 = deobfuscate(read_fixture("13_string_array.html"))
    m13 = re.search(r"https?://[^\s\"'<>]+?\.m3u8(?:\?[^\s\"'<>]*)?", decoded13)
    case("13", "obfuscator-string-array", "tier3-deobfuscate",
         bool(m13) and m13.group(0) == "https://cdn.obfs.example.test/hls/mastervid77.m3u8?tok=zzz",
         "found=%s" % (m13.group(0) if m13 else None))

    # 14 VidPlay math
    futoken14, encoded14 = vidplay_futoken("vid77xyz", ["k3yAlpha", "k3yBeta"], "FUKEY123")
    roundtrip14 = rc4(b"k3yAlpha", rc4(b"k3yBeta", base64.b64decode(encoded14))) == b"vid77xyz"
    parts14 = futoken14.split(",")
    case("14", "vidplay-rc4-futoken", "tier2-provider-math",
         futoken14.startswith("FUKEY123,") and len(parts14) == 1 + len(encoded14) and roundtrip14,
         "fuToken=%s... encodedId=%s" % (futoken14[:40], encoded14))

    # 15 VidSrc.to wrap/unwrap
    original15 = "https://cdn.filemoon.example.test/hls2/zz77/master.m3u8?t=abc"
    case("15", "vidsrcto-wrap-unwrap", "tier2-provider-math",
         vidsrcto_unwrap(vidsrcto_wrap(original15)) == original15,
         "url=%s" % original15)

    passed = sum(1 for r in results if r["status"] == "EXTRACT")
    lines = [
        "Nova extraction chain - sim v3 (Tier-1 handshakes, Tier-3 deobfuscator, Tier-2 crypto)",
        "=" * 88,
    ]
    for r in results:
        lines.append("%s %-26s %-24s %s" % (r["case"], r["name"], r["stage"], r["status"]))
        lines.append("     %s" % r["detail"])
    lines.append("=" * 88)
    lines.append("TOTAL: %d/%d extract" % (passed, len(results)))
    lines.append("Note: Kotlin mirrors these functions; network stages replayed from fixtures.")
    text = "\n".join(lines) + "\n"
    with open(os.path.join(HERE, "results3.txt"), "w", encoding="utf-8") as fh:
        fh.write(text)
    with open(os.path.join(HERE, "results3.json"), "w", encoding="utf-8") as fh:
        json.dump({"generatedBy": "nova_pipeline_sim3.py", "passed": passed,
                   "total": len(results), "cases": results}, fh, indent=2)
    print(text)
    return 0 if passed == len(results) else 1


if __name__ == "__main__":
    raise SystemExit(main())
