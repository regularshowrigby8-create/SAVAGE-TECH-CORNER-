package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import dev.nova.tv.finder.website.PackerUnpacker
import java.net.URI

/**
 * Port of Streamflix `StreamWishExtractor` (§58) + its Uqloads/Swish/
 * Hlswish/Playerwish/SwiftPlayers subclasses: packed-JS page ->
 * unpack -> best `hls<N>`/`file` m3u8 + caption tracks.
 * Adaptations: JsUnpacker -> [PackerUnpacker]; the WebView redirect
 * chaser -> [HttpClient.getMeta] final-URL resolution (same guarded
 * client, redirects followed); android.net.Uri -> [URI].
 */
open class StreamWishExtractor(http: HttpClient) : Extractor(http) {

    override val name = "Streamwish"
    override val mainUrl = "https://streamwish.to"
    override val aliasUrls = listOf(
        "https://streamwish.com",
        "https://streamwish.to",
        "https://hanerix.com",
        "https://ajmidyad.sbs",
        "https://khadhnayad.sbs",
        "https://yadmalik.sbs",
        "https://hayaatieadhab.sbs",
        "https://kharabnahs.sbs",
        "https://atabkhha.sbs",
        "https://atabknha.sbs",
        "https://atabknhk.sbs",
        "https://atabknhs.sbs",
        "https://abkrzkr.sbs",
        "https://abkrzkz.sbs",
        "https://wishembed.pro",
        "https://mwish.pro",
        "https://strmwis.xyz",
        "https://awish.pro",
        "https://dwish.pro",
        "https://vidmoviesb.xyz",
        "https://embedwish.com",
        "https://cilootv.store",
        "https://uqloads.xyz",
        "https://tuktukcinema.store",
        "https://doodporn.xyz",
        "https://ankrzkz.sbs",
        "https://volvovideo.top",
        "https://streamwish.site",
        "https://wishfast.top",
        "https://ankrznm.sbs",
        "https://sfastwish.com",
        "https://eghjrutf.sbs",
        "https://eghzrutw.sbs",
        "https://playembed.online",
        "https://egsyxurh.sbs",
        "https://egtpgrvh.sbs",
        "https://flaswish.com",
        "https://obeywish.com",
        "https://cdnwish.com",
        "https://javsw.me",
        "https://cinemathek.online",
        "https://trgsfjll.sbs",
        "https://fsdcmo.sbs",
        "https://anime4low.sbs",
        "https://mohahhda.site",
        "https://ma2d.store",
        "https://dancima.shop",
        "https://swhoi.com",
        "https://gsfqzmqu.sbs",
        "https://jodwish.com",
        "https://swdyu.com",
        "https://strwish.com",
        "https://asnwish.com",
        "https://wishonly.site",
        "https://playerwish.com",
        "https://katomen.store",
        "https://streamwish.fun",
        "https://swishsrv.com",
        "https://iplayerhls.com",
        "https://hlsflast.com",
        "https://4yftwvrdz7.sbs",
        "https://ghbrisk.com",
        "https://eb8gfmjn71.sbs",
        "https://cybervynx.com",
        "https://edbrdl7pab.sbs",
        "https://stbhg.click",
        "https://dhcplay.com",
        "https://gradehgplus.com",
        "https://ultpreplayer.com",
        "https://hglink.to",
        "https://haxloppd.com",
        "https://streamwish.club",
        "https://streamwish.cc",
        "https://streamwish.biz",
        "https://swish.site",
        "https://wishon.site",
        "https://vidwish.site",
        "https://awish.top",
        "https://dwish.top",
        "https://mwish.top",
        "https://streamwish.info",
        "https://streamwish.net",
        "https://streamwish.org",
        "https://streamwish.live",
        "https://streamwish.me",
    )

    protected var referer = ""

    override suspend fun extract(link: String): Video {
        if (referer.isEmpty()) {
            val uri = runCatching { URI(link) }.getOrNull()
            if (uri?.scheme != null && uri.host != null) {
                referer = "${uri.scheme}://${uri.host}/"
            }
        }
        val redirectedUrl = resolveRedirect(link, mainUrl)
        val document = http.doc(redirectedUrl, mapOf("Referer" to referer))


        val script = Regex(
            "<script .*>(eval.*?)</script>",
            RegexOption.DOT_MATCHES_ALL
        ).findAll(document.toString())
            .map { PackerUnpacker.unpack(it.groupValues[1]) }
            .firstOrNull { it.contains("m3u8") }
            ?: throw Exception("Can't retrieve script")

        val source = Regex("""(?:["']?hls(\d*)["']?|["']?file["']?)\s*[:=]\s*["']((?:https?://|/)[^"']+\.m3u8[^"']*)["']""")
            .findAll(script)
            .map { (it.groupValues[1].toIntOrNull() ?: 0) to it.groupValues[2] }
            .sortedByDescending { it.first }
            .map { it.second }
            .firstOrNull()
            ?: throw Exception("Can't retrieve m3u8")

        val finalSource = if (source.startsWith("/")) {
            val uri = URI(redirectedUrl)
            "${uri.scheme}://${uri.host}$source"
        } else {
            source
        }

        val subtitles =
            Regex("file:\\s*\"(.*?)\"(?:,label:\\s*\"(.*?)\")?,kind:\\s*\"(.*?)\"").findAll(
                Regex("tracks:\\s*\\[(.*?)]").find(script)
                    ?.groupValues?.get(1)
                    ?: ""
            )
                .filter { it.groupValues[3] == "captions" }
                .map {
                    Video.Subtitle(
                        label = it.groupValues[2],
                        file = it.groupValues[1],
                    )
                }
                .toList()

        val video = Video(
            source = finalSource,
            subtitles = subtitles,
            headers = mapOf(
                "Referer" to referer,
                "Origin" to "https://${URI(redirectedUrl).host}",
                "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
                "Accept" to "*/*",
                "Accept-Language" to "en-US,en;q=0.5",
                "Connection" to "keep-alive",
            ),
        )

        return video
    }

    /**
     * Upstream loads the URL in a WebView and stops at the first URL
     * containing mainUrl or "/e/". Nova follows redirects on the
     * guarded client and uses the landed URL — same destination,
     * no WebView needed.
     */
    private suspend fun resolveRedirect(url: String, mainUrl: String): String {
        return try {
            val meta = http.getMeta(url)
            val landed = meta.finalUrl
            if (landed.contains(mainUrl) || landed.contains("/e/")) landed else url
        } catch (e: Exception) {
            url // Fallback to original URL on failure (upstream behavior)
        }
    }


    class UqloadsXyz(http: HttpClient) : StreamWishExtractor(http) {
        override val name = "Uqloads"
        override val mainUrl = "https://uqloads.xyz"

        suspend fun extract(link: String, referer: String): Video {
            this.referer = referer
            return extract(link)
        }
    }

    class SwiftPlayersExtractor(http: HttpClient) : StreamWishExtractor(http) {
        override val name = "SwiftPlayer"
        override val mainUrl = "https://swiftplayers.com/"
    }

    class SwishExtractor(http: HttpClient) : StreamWishExtractor(http) {
        override val name = "Swish"
        override val mainUrl = "https://swishsrv.com/"
    }

    class HlswishExtractor(http: HttpClient) : StreamWishExtractor(http) {
        override val name = "Hlswish"
        override val mainUrl = "https://hlswish.com/"
    }

    class PlayerwishExtractor(http: HttpClient) : StreamWishExtractor(http) {
        override val name = "Playerwish"
        override val mainUrl = "https://playerwish.com/"
    }
}
