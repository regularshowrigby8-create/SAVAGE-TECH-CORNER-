#!/usr/bin/env python3
"""Generate fixtures 09-13 for the Tier-1/Tier-3 protocols (sim v3).

09 Doodstream pass_md5 page (+ simulated endpoint response JSON)
10 Streamtape robotlink page
11 Mixdrop p.a.c.k.e.r-packed wurl page
12 Abyss datas-blob page (real AES-CTR payload, md5-derived key)
13 obfuscator.io string-array page (real comma-operator format, hex rotation)
"""
import base64
import hashlib
import json
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from nova_pipeline_sim import _tok  # noqa: E402  (same packer alphabet as the sim)

from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes  # noqa: E402

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "fixtures")
os.makedirs(OUT, exist_ok=True)


def w(name, text):
    with open(os.path.join(OUT, name), "w", encoding="utf-8") as fh:
        fh.write(text)
    print("wrote", name)


# --- 09 Doodstream ------------------------------------------------------------
w("09_doodstream.html", """<!DOCTYPE html><html><head><title>doodstream embed</title></head><body>
<div id="player"></div>
<script>
var videourl = "/pass_md5/abcDEF123";
function makePlay(){ var el = document.getElementById('player'); return '?token=tok_9f8e7d&ref=1'; }
var expiry = Date.now() / 1000;
makePlay();
</script></body></html>
""")
w("09_doodstream_endpoint.json", json.dumps({
    "endpointResponse": "https://cdn-dood.example.test/d/zx81qv/",
    "expectedSuffix": "?token=tok_9f8e7d&ref=1",
    "expectedSecondsMode": True,
}, indent=2))

# --- 10 Streamtape -------------------------------------------------------------
w("10_streamtape.html", """<!DOCTYPE html><html><body>
<div id="robotlink" style="display:none;">//srvtape01.example.net/dl1/abcd1234?token=WRONG</div>
<script>
document.getElementById('robotlink').innerHTML = '<a href="https://streamtape.example.net/get_token?token=tok999-xyz&x=1">Download</a>';
</script></body></html>
""")

# --- 11 Mixdrop (packed) ---------------------------------------------------------
JS11 = 'var wurl="//mixdrop.example.net/f/animelab99.mp4";load(wurl);'
words = []


def repl11(m):
    word = m.group(0)
    if word not in words:
        words.append(word)
    return _tok(words.index(word), 62)


payload11 = re.sub(r"[A-Za-z_$][\w$]*", repl11, JS11)
w("11_mixdrop_packed.html",
  "<!DOCTYPE html><html><body><script>"
  "eval(function(p,a,c,k,e,d){while(c--){if(k[c]){p=p.replace(new RegExp('\\\\b'+c.toString(a)+'\\\\b','g'),k[c])}}return p}('"
  + payload11 + "',62," + str(len(words)) + ",'" + "|".join(words) + "'.split('|'),0,{}))"
  "</script></body></html>\n")

# --- 12 Abyss -------------------------------------------------------------------
SLUG = "abyssVid42"
USER = "user77"
MD5ID = "md55x"
HEX29 = "0123456789abcdef0123456789abc"
assert len(HEX29) == 29
plain12 = json.dumps({"mp4": {"sources": [{
    "codec": "h264", "label": "HD 1080p",
    "url": "https://srv01.sssrr.org/",
    "path": "a/b/c/%s.1048576.7" % HEX29,
    "size": "1048576", "partSize": 131072,
}]}}, separators=(",", ":"))
key12 = hashlib.md5(("%s:%s:%s" % (USER, SLUG, MD5ID)).encode()).hexdigest().encode()
assert len(key12) == 32
enc = Cipher(algorithms.AES(key12), modes.CTR(key12[:16])).encryptor()
cipher12 = enc.update(plain12.encode()) + enc.finalize()
outer12 = {"slug": SLUG, "user_id": USER, "md5_id": MD5ID,
           "media": cipher12.decode("latin-1")}
datas12 = base64.b64encode(
    json.dumps(outer12, ensure_ascii=True).encode("latin-1")).decode()
w("12_abyss.html",
  "<!DOCTYPE html><html><body><script>const datas = \"%s\";</script></body></html>\n" % datas12)
print("abyss expected:", "https://srv01.sssrr.org/a/b/c/%s.1048576.7" % HEX29)

# --- 13 obfuscator.io string array (real format) ---------------------------------
# checksum indices 0x104..0x107 hold '123','4','5','6' -> 123+4+5+6 = 138 = 0x8a
w("13_string_array.html", """<!DOCTYPE html><html><head><title>obfuscated player</title></head><body>
<script>
function _0xarr(){var _0xa=['https://cdn.obfs.example.test/hls/','master','vid77','.m3u8?tok=zzz','123','4','5','6','x','y'];return _0xarr=function(){return _0xa;},_0xarr();}
function _0xidx(_0xb,_0xc){var _0xd=_0xarr();return _0xidx=function(_0xe,_0xf){_0xe=_0xe-0x100;return _0xd[_0xe];},_0xidx(_0xb,_0xc);}
(function(_0x1,_0x2){var _0x3=_0x1();while(!![]){try{if(parseInt(_0xidx(0x104))/0x1+parseInt(_0xidx(0x105))/0x1+parseInt(_0xidx(0x106))/0x1+parseInt(_0xidx(0x107))/0x1===parseInt(_0x2))break;else _0x1.push(_0x1.shift());}catch(_0x4){_0x1.push(_0x1.shift());}}})(_0xarr,0x8a);
var src=_0xidx(0x100)+_0xidx(0x101)+_0xidx(0x102)+_0xidx(0x103);
player(src);
</script></body></html>
""")
print("done")
