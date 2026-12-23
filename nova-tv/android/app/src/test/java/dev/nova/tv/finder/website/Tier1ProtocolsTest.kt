package dev.nova.tv.finder.website

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tier-1 packed-host parsers and the Tier-3 obfuscator.io string-array
 * decoder. Fixtures mirror tools/server-extraction-test cases 10-13.
 */
class Tier1ProtocolsTest {

    // Case 13: real obfuscator.io format (comma operator, hex rotation target).
    // Decodes to player('https://cdn.obfs.example.test/hls/mastervid77.m3u8?tok=zzz')
    // after adjacent-literal joining.
    private val obfuscated = """<!DOCTYPE html><html><head><title>obfuscated player</title></head><body>
<script>
function _0xarr(){var _0xa=['https://cdn.obfs.example.test/hls/','master','vid77','.m3u8?tok=zzz','123','4','5','6','x','y'];return _0xarr=function(){return _0xa;},_0xarr();}
function _0xidx(_0xb,_0xc){var _0xd=_0xarr();return _0xidx=function(_0xe,_0xf){_0xe=_0xe-0x100;return _0xd[_0xe];},_0xidx(_0xb,_0xc);}
(function(_0x1,_0x2){var _0x3=_0x1();while(!![]){try{if(parseInt(_0xidx(0x104))/0x1+parseInt(_0xidx(0x105))/0x1+parseInt(_0xidx(0x106))/0x1+parseInt(_0xidx(0x107))/0x1===parseInt(_0x2))break;else _0x1.push(_0x1.shift());}catch(_0x4){_0x1.push(_0x1.shift());}}})(_0xarr,0x8a);
var src=_0xidx(0x100)+_0xidx(0x101)+_0xidx(0x102)+_0xidx(0x103);
player(src);
</script></body></html>"""

    @Test
    fun `string array lookups decode and join into one url`() {
        val out = StringArrayDeobfuscator.decode(obfuscated)
        assertTrue(out.contains("'https://cdn.obfs.example.test/hls/mastervid77.m3u8?tok=zzz'"))
    }

    @Test
    fun `plain page is returned unchanged`() {
        val plain = "<html><body>nothing obfuscated here</body></html>"
        assertEquals(plain, StringArrayDeobfuscator.decode(plain))
    }

    // Case 10: Streamtape robotlink split.
    private val streamtapePage = """<!DOCTYPE html><html><body>
<div id="robotlink" style="display:none;">//srvtape01.example.net/dl1/abcd1234?token=WRONG</div>
<script>
document.getElementById('robotlink').innerHTML = '<a href="https://streamtape.example.net/get_token?token=tok999-xyz&x=1">Download</a>';
</script></body></html>"""

    @Test
    fun `streamtape robotlink joins hidden div prefix and script token`() {
        assertEquals(
            listOf("https://srvtape01.example.net/dl1/abcd1234?token=tok999-xyz"),
            PackedHosts.streamtape(streamtapePage)
        )
    }

    // Case 11: Mixdrop p.a.c.k.e.r-packed wurl.
    private val mixdropPage = """<!DOCTYPE html><html><body><script>eval(function(p,a,c,k,e,d){while(c--){if(k[c]){p=p.replace(new RegExp('\\b'+c.toString(a)+'\\b','g'),k[c])}}return p}('0 1="//2.3.4/5/6.7";8(1);',62,9,'var|wurl|mixdrop|example|net|f|animelab99|mp4|load'.split('|'),0,{}))</script></body></html>"""

    @Test
    fun `mixdrop wurl is read after unpacking`() {
        assertEquals(
            listOf("https://mixdrop.example.net/f/animelab99.mp4"),
            PackedHosts.mixdrop(mixdropPage, "https://mixdrop.example.net/embed/animelab99")
        )
    }

    // Case 12: Abyss datas blob (AES-CTR, MD5-hex key, sssrr.org part file).
    private val abyssPage = """<!DOCTYPE html><html><body><script>const datas = "eyJzbHVnIjogImFieXNzVmlkNDIiLCAidXNlcl9pZCI6ICJ1c2VyNzciLCAibWQ1X2lkIjogIm1kNTV4IiwgIm1lZGlhIjogIlx1MDA5YVx1MDA5Zlx1MDA5N1x1MDBjYyBPXHUwMDk5XHUwMGM5XHUwMGU3SFx1MDBhOFx1MDAxOFx1MDBmMFx1MDA5NWZcdTAwZTlcdTAwMDBcdFx1MDAxN1xcXHUwMGQ5T1x1MDBlMVx1MDBjM1x1MDBiM19cdTAwYTdmQFx1MDA5MXNXcE06XHUwMDk1XHUwMGEwXHUwMGYwXHUwMGEzcXJ7J1x1MDBlOFx1MDBkNlx1MDAxN1x1MDAxNVx1MDBlMFx1MDBmZVx1MDA5OTFcclx1MDBiZVx1MDBjZFx1MDAwZlEkV1xmXHUwMDg3XHUwMGRjXHUwMGNjXGJWXHUwMGY1XHUwMGVhdFx1MDA4YVx1MDBjNlx1MDBjNVx1MDA4YzRzXHUwMDg0XHUwMGU4W1x1MDA5MCgkXHUwMDkyXHUwMDA2XHUwMGU4TW14XHUwMDEwXHUwMDk4XCJcdTAwOTdcdTAwOWN3JFx1MDBkN1x1MDBiNHNcdTAwODNLXHUwMGIwaWBcdTAwOGZcdTAwMDZcdTAwMGZcdTAwYmQ7YVx1MDBiOFx1MDBkYidcdTAwZWEkXHUwMDAzXHUwMGFmXHUwMDllXHUwMDEzXHUwMDg3XHUwMGVjXHUwMGYzXHUwMGUxMVx1MDAxMlx1MDAxNTZcdTAwYzBcdTAwZmRcdTAwODBcdTAwYWFcdTAwODdcdTAwMDFcdTAwN2ZcdTAwYmM+XHUwMGNlXHUwMGU1XHUwMGNmXHUwMDg2XHUwMGVjLVx1MDA4Ylx1MDA3ZiUlXHUwMGY3XHUwMDFlXHUwMGM2XHUwMGI3XHUwMGIyXHUwMGI2XHUwMGYxXHUwMGFiXHUwMDFlXHUwMDFkV1x1MDA5Nlx1MDBiOVx1MDBjZVx1MDAxY1x1MDBhMVExZlx1MDA5NFdcdTAwOTEtXHUwMDBmYVx1MDAxZD41XHUwMDg5XHUwMDk4XHUwMGQ3XHUwMDkwZFx1MDAwMy9cdTAwMDYpXHUwMDFhIn0=";</script></body></html>"""

    @Test
    fun `abyss datas blob decrypts to the validated part file`() {
        assertEquals(
            listOf("https://srv01.sssrr.org/a/b/c/0123456789abcdef0123456789abc.1048576.7"),
            PackedHosts.abyss(abyssPage, "https://abyss.example.net/embed/abyssVid42")
        )
    }

    // MediaFlow Proxy (MIT) Vidoza: file/src URL paired with a res label.
    private val vidozaPage = """<!DOCTYPE html><html><body>
<script>var player={sources:[{file:"https://srv9.vidoza.example.net/vid/abcd1234.mp4", res:"720p"}]};</script>
</body></html>"""

    @Test
    fun `vidoza file and res label yields the mp4`() {
        assertEquals(
            listOf("https://srv9.vidoza.example.net/vid/abcd1234.mp4"),
            PackedHosts.vidoza(vidozaPage, "https://vidoza.net/embed-abc123")
        )
    }
}
