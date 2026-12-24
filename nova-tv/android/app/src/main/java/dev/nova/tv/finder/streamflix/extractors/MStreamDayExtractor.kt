package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video

// based on:
// https://github.com/doGior/doGiorsHadEnough/blob/master/AnimeWorld/src/main/kotlin/it/dogior/hadEnough/VidguardExtractor.kt
// https://github.com/Gujal00/ResolveURL/blob/master/script.module.resolveurl/lib/resolveurl/plugins/vidguard.py
/** Port of Streamflix `MStreamDayExtractor` (§58): ADBLOCKER blob -> AADecoder -> window.svg sigDecode. */
class MStreamDayExtractor(http: HttpClient) : Extractor(http) {
    override val name = sfB64DecodeString("bW9mbGl4") + sfB64DecodeString("LXN0cmVhbS5kYXk=")
    override val mainUrl = sfB64DecodeString("aHR0cHM6Ly9tb2ZsaXg=") + sfB64DecodeString("LXN0cmVhbS5kYXk=")

    override suspend fun extract(link: String): Video {
        val source = sf.doc(link)
        val html = source.html()
        var encodedSource = html.split("window.ADBLOCKER = false;\\n")[1].split("\\");</script>")[0]

        encodedSource = encodedSource.replace("\\u002b", "+")
        encodedSource = encodedSource.replace("\\u0027", "'")
        encodedSource = encodedSource.replace("\\u0022", "\"")
        encodedSource = encodedSource.replace("\\/", "/")
        encodedSource = encodedSource.replace("\\\\", "\\")
        encodedSource = encodedSource.replace("\\\"", "\"")

        var decodedSource = try {
            AADecoder.decode(encodedSource, true)
        } catch (e: Exception) {
            null
        }

        if (decodedSource == null || !decodedSource.contains("window.svg")) {
            decodedSource = try {
                AADecoder.decodeWithRhino(encodedSource)
            } catch (e: Exception) {
                null
            }
        }

        if (decodedSource != null && decodedSource.contains("window.svg={\"stream\":\"")) {
            val urlEncoded = decodedSource
                .split("window.svg={\"stream\":\"")[1]
                .split("\",\"hash")[0]
            val urlSigDecoded = sigDecode(urlEncoded)
            return Video(source = urlSigDecoded)
        }
        throw Exception("Could not extract MStreamDayVideo")
    }

    private fun sigDecode(url: String): String {
        val sig = url.split("sig=")[1].split("&")[0]
        val sigChunkedXOR =
            sig.chunked(2).joinToString("") { (Integer.parseInt(it, 16) xor 2).toChar().toString() }
        val sigBase64Decoded = sigChunkedXOR.let {
            val padding = when (it.length % 4) {
                2 -> "=="
                3 -> "="
                else -> ""
            }
            sfB64DecodeString(it + padding)
        }
        val sigNew = sigBase64Decoded.dropLast(5).reversed().toCharArray().apply {
            for (i in indices step 2) {
                if (i + 1 < size) {
                    this[i] = this[i + 1].also { this[i + 1] = this[i] }
                }
            }
        }.concatToString().dropLast(5)
        return url.replace(sig, sigNew)
    }
}
