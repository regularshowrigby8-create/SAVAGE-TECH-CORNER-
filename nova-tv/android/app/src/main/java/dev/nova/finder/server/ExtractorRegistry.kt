package dev.nova.finder.server

class ExtractorRegistry {

    interface Module {
        val hosts: Set<String>
        fun extract(page: String, html: String): List<RawCandidate>
    }

    private val modules: List<Module> = listOf(StreamWish, Filemoon, VidHide, Dood, Mp4Upload, StreamTape)

    private var rules: ExtractorRules? = null

    /** Rules first — they update without an APK. Compiled modules answer what a regex cannot. */
    fun attach(context: android.content.Context) { rules = ExtractorRules(context) }

    fun forHost(host: String): Module? = modules.firstOrNull { m -> m.hosts.any { host.endsWith(it) } }

    fun ruleFor(host: String): ExtractorRules.Rule? = rules?.forHost(host)

    /** Rule pipeline, then the compiled module, then the static scrape. */
    fun extractAny(host: String, page: String, html: String): List<RawCandidate> {
        ruleFor(host)?.let { r -> rules?.apply(r, html)?.takeIf { it.isNotEmpty() }?.let { return it } }
        forHost(host)?.let { m -> m.extract(page, html).takeIf { it.isNotEmpty() }?.let { return it } }
        return StreamSniffer.scrapeStatic(html, page)
    }

    private object StreamWish : Module {
        override val hosts = setOf("streamwish", "swish", "flaswish", "hgcloud", "awish")
        override fun extract(page: String, html: String) =
            StreamSniffer.scrapeStatic(html, page) + unpackFile(html, page)
    }

    private object Filemoon : Module {
        override val hosts = setOf("filemoon", "fmoon", "moonplayer")
        override fun extract(page: String, html: String) = unpackFile(html, page)
    }

    private object VidHide : Module {
        override val hosts = setOf("vidhide", "vhide", "vhidepro", "vidhidepro", "callistanise")
        override fun extract(page: String, html: String) = unpackFile(html, page)
    }

    private object Dood : Module {
        override val hosts = setOf("dood", "doodstream", "d0000d", "ds2play", "doodcdn")
        override fun extract(page: String, html: String): List<RawCandidate> {
            val pass = Regex("""/pass_md5/([^"']+)""").find(html)?.groupValues?.get(1) ?: return emptyList()
            val token = Regex("""token=([A-Za-z0-9]+)""").find(html)?.groupValues?.get(1) ?: return emptyList()
            val base = "https://${page.substringAfter("://").substringBefore('/')}/pass_md5/$pass"
            val direct = Http.get(base, mapOf("Referer" to page)).body.trim()
            if (direct.isBlank() || !direct.startsWith("http")) return emptyList()
            return listOf(RawCandidate(direct + token, RawCandidate.Kind.MP4, mapOf("Referer" to page), page, base))
        }
    }

    private object Mp4Upload : Module {
        override val hosts = setOf("mp4upload")
        override fun extract(page: String, html: String) = StreamSniffer.scrapeStatic(html, page)
    }

    private object StreamTape : Module {
        override val hosts = setOf("streamtape", "tapeadvertisement")
        override fun extract(page: String, html: String): List<RawCandidate> {
            val m = Regex("""id=["']robotlink["'][^>]*>([^<]+)<""").find(html) ?: return emptyList()
            val raw = m.groupValues[1]
            val tail = Regex("""\('([^']{12,})'\)""").find(html)?.groupValues?.get(1) ?: return emptyList()
            val url = "https:" + raw.substringAfter("//").let { "//$it" } + tail
            return listOf(RawCandidate(url, RawCandidate.Kind.MP4, mapOf("Referer" to page), page, page))
        }
    }

    private fun unpackFile(html: String, page: String): List<RawCandidate> {
        val fake = RawCandidate(page, RawCandidate.Kind.HLS, mapOf("Referer" to page), page, page, html)
        return StreamSniffer().unpack(fake).drop(1)
    }
}
