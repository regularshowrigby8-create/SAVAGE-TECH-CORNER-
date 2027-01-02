package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import dev.nova.tv.finder.website.PackerUnpacker

/** Port of Streamflix `VidGuardExtractor` (§58): packed JS window.svg stream + sigDecode. */
class VidGuardExtractor(http: HttpClient) : Extractor(http) {
    override val name = "VidGuard"
    override val mainUrl = "https://vidguard.to"
    override val aliasUrls = listOf(
        "vembed.net", "bembed.cc", "vgfplay.com", "listeamed.net", "vidguard.to"
    )

    override suspend fun extract(link: String): Video {
        val pageHtml = try {
            http.get(link)
        } catch (e: Exception) {
            // A veces la URL viene sin el protocolo https
            http.get("https:$link")
        }

        val scriptData = pageHtml
            .substringAfter("eval(function(p,a,c,k,e,d)")
            .substringBefore("</script>")
            .let { "eval(function(p,a,c,k,e,d)$it" }

        if (!scriptData.startsWith("eval")) {
            throw Exception("No se encontró el script eval. El HTML puede haber cambiado.")
        }

        val unpackedScript = PackerUnpacker.unpack(scriptData)
        if (unpackedScript == scriptData) {
            throw Exception("No se pudo desempacar el script..")
        }

        val urlEncoded = unpackedScript
            .substringAfter("window.svg={\"stream\":\"")
            .substringBefore("\",\"hash")

        val finalUrl = sigDecode(urlEncoded)

        return Video(
            source = finalUrl,
            headers = mapOf("Referer" to mainUrl)
        )
    }

    private fun sigDecode(url: String): String {
        val sig = url.split("sig=")[1].split("&")[0]
        val decodedSig = sig.chunked(2)
            .joinToString("") { (Integer.parseInt(it, 16) xor 2).toChar().toString() }
            .let {
                val padding = when (it.length % 4) {
                    2 -> "=="
                    3 -> "="
                    else -> ""
                }
                sfB64DecodeString(it + padding)
            }
            .dropLast(5)
            .reversed()
            .toCharArray()
            .apply {
                for (i in indices step 2) {
                    if (i + 1 < size) {
                        this[i] = this[i + 1].also { this[i + 1] = this[i] }
                    }
                }
            }
            .concatToString()
            .dropLast(5)
        return url.replace(sig, decodedSig)
    }
}
