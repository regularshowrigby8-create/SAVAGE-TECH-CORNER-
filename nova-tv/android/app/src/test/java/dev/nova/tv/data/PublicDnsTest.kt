package dev.nova.tv.data

import dev.nova.tv.data.remote.PublicDns
import dev.nova.tv.data.remote.UrlSafety
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

class PublicDnsTest {
    @Test(expected = UnknownHostException::class)
    fun `private DNS answers cannot become sockets`() {
        val resolver = PublicDns(Dns { listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))) })
        resolver.lookup("public-looking.example")
    }

    @Test
    fun `mixed DNS answers keep only public addresses`() {
        val public = InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))
        val private = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 1))
        val resolver = PublicDns(Dns { listOf(private, public) })
        assertEquals(listOf(public), resolver.lookup("public-looking.example"))
    }

    @Test
    fun `ambiguous loopback authorities and credentials are refused`() {
        for (url in listOf(
            "http://127.1/", "http://2130706433/", "http://0x7f000001/",
            "http://0177.0.0.1/", "http://localhost./", "https://user:secret@example.org/"
        )) assertFalse(url, UrlSafety.isAllowedUrl(url))
        assertTrue(UrlSafety.isAllowedUrl("https://example.org/config/manifest.json"))
    }
}
