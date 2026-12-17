package dev.nova.finder.server

import android.content.Context
import android.net.Uri

/**
 * Share-sheet / paste intake. Runs the same driver, the same probe, the same
 * proxy. Pinned entries win ties and never decay.
 */
class UserRescue(private val ctx: Context) {

    data class Result(val ok: Boolean, val added: Int, val note: String)

    fun rescue(input: String, pool: ServerPool): Result {
        val uri = Uri.parse(input.trim())
        if (uri.scheme != "http" && uri.scheme != "https") return Result(false, 0, "not a URL")

        val sniffer = StreamSniffer()
        val driver = WebDriver(ctx, Transport(ctx))
        val probe = StreamProbe()
        val proxy = ReplayProxy().apply { start() }

        // A pasted .m3u8 is taken directly; a pasted page is walked.
        val direct = input.contains(".m3u8") || input.contains(".mpd")
        val candidates = if (direct) {
            listOf(RawCandidate(input, RawCandidate.Kind.HLS, mapOf("Referer" to input), input, input))
        } else {
            driver.walk(input, 0, System.currentTimeMillis() + 60_000) { page -> sniffer.attach(page, input) }
                .flatMap { sniffer.unpack(it) }
        }

        var added = 0
        candidates.forEach { c ->
            val v = probe.run(c)
            if (v is StreamProbe.Verdict.Hls || v is StreamProbe.Verdict.Dash) {
                if (pool.add(c, v, 0)) { proxy.ticket(c); added++ }
            }
        }
        return Result(added > 0, added, if (added > 0) "pinned $added" else "no stream found")
    }
}
