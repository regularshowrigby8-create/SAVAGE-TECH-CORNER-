package dev.nova.tv.finder.website

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** p.a.c.k.e.r unpacking is what makes packed FileMoon/StreamWish pages readable. */
class PackerUnpackerTest {

    // eval(function(p,a,c,k,e,d){...}('payload',62,21,'dict'.split('|'),0,{}))
    // Unpacks to: var cfg={file:"https://cdn.filemoon.example.test/hls2/xyz789/master.m3u8?t=tok123",...}
    private val packed =
        """eval(function(p,a,c,k,e,d){while(c--){if(k[c]){p=p.replace(new RegExp('\\b'+c.toString(a)+'\\b','g'),k[c])}}return p}('0 1={2:"3://4.5-6.7/8/9/a.b?c=d",e:"f",g:"h%"};i("j").k(1);',62,21,'var|cfg|file|https|cdn|filemoon|example|test|hls2|xyz789|master|m3u8|t|tok123|type|hls|width|100|jwplayer|vplayer|setup'.split('|'),0,{}))"""

    @Test
    fun `unpacks a packed player config back to readable script`() {
        val out = PackerUnpacker.unpack(packed)
        assertTrue(out.contains("""file:"https://cdn.filemoon.example.test/hls2/xyz789/master.m3u8?t=tok123""""))
        assertTrue(out.contains("jwplayer"))
    }

    @Test
    fun `plain script is returned unchanged and not detected as packed`() {
        val plain = """var cfg={file:"https://cdn.example.test/master.m3u8"};"""
        assertFalse(PackerUnpacker.hasPacked(plain))
        assertEquals(plain, PackerUnpacker.unpack(plain))
    }

    @Test
    fun `packed script surrounded by html still unpacks`() {
        assertTrue(PackerUnpacker.hasPacked("<script>$packed</script>"))
        assertTrue(PackerUnpacker.unpack("<script>$packed</script>").contains("master.m3u8"))
    }
}
