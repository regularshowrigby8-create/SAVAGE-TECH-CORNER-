package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video

/** Port of Streamflix `MyFileStorageExtractor` (§58): MP4 host, probe link then -1.mp4 fallback. */
class MyFileStorageExtractor(http: HttpClient) : Extractor(http) {

    override val name = "MyFileStorage"
    override val mainUrl = "https://myfilestorage.xyz"

    fun nowTvServer(videoType: Video.Type): Video.Server {
        return Video.Server(
            id = name,
            name = name,
            src = when (videoType) {
                is Video.Type.Episode -> {
                    val episode = when {
                        videoType.number < 10 -> "0${videoType.number}"
                        else -> "${videoType.number}"
                    }
                    "$mainUrl/tv/${videoType.id}/s${videoType.season.number}e${episode}.mp4"
                }

                is Video.Type.Movie -> "$mainUrl/${videoType.id}.mp4"
            },
        )
    }

    override suspend fun extract(link: String): Video {
        suspend fun String.isSuccess(): Boolean {
            return try {
                http.getMeta(this, mapOf("Referer" to "https://bflix.gs/"))
                true
            } catch (e: Exception) {
                false
            }
        }

        var url = link

        if (!url.isSuccess()) {
            url = link.replace(".mp4", "-1.mp4")

            if (!url.isSuccess()) {
                url = link
                if (!url.isSuccess()) throw Exception("404 not found")
            }
        }

        val video = Video(
            source = url,
            subtitles = emptyList(),
            headers = mapOf(
                "Referer" to "https://bflix.gs/",
            ),
        )

        return video
    }
}
