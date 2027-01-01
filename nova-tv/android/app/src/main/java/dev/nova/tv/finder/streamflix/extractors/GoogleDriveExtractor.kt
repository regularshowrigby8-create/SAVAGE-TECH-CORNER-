package dev.nova.tv.finder.streamflix.extractors

import dev.nova.tv.data.remote.HttpClient
import dev.nova.tv.finder.streamflix.models.Video
import org.json.JSONObject

/** Port of Streamflix `GoogleDriveExtractor` (§58): workspacevideo playback API -> hlsManifestUrl. */
class GoogleDriveExtractor(http: HttpClient) : Extractor(http) {

    override val name = "GoogleDrive"
    override val mainUrl = "https://drive.google.com"

    override suspend fun extract(link: String): Video {
        val fileIdMatch = Regex("""/file/d/([^/]+)""").find(link)
        val fileId = fileIdMatch?.groupValues?.get(1)
            ?: throw Exception("File ID not found in URL")

        val requestHeaders = mapOf(
            "accept" to "*/*",
            "accept-language" to "it-IT,it;q=0.9,en-US;q=0.8,en;q=0.7",
            "cache-control" to "no-cache",
            "origin" to mainUrl,
            "pragma" to "no-cache",
            "priority" to "u=1, i",
            "referer" to "$mainUrl/",
            "sec-ch-ua" to "\"Chromium\";v=\"142\", \"Google Chrome\";v=\"142\", \"Not_A Brand\";v=\"99\"",
            "sec-ch-ua-mobile" to "?0",
            "sec-ch-ua-platform" to "\"Windows\"",
            "sec-fetch-dest" to "empty",
            "sec-fetch-mode" to "cors",
            "sec-fetch-site" to "cross-site",
            "user-agent" to DEFAULT_USER_AGENT,
            "x-browser-channel" to "stable",
            "x-browser-copyright" to "Copyright 2025 Google LLC. All Rights reserved.",
            "x-browser-validation" to "Aj9fzfu+SaGLBY9Oqr3S7RokOtM=",
            "x-browser-year" to "2025",
            "x-clientdetails" to "appVersion=5.0%20(Windows%20NT%2010.0%3B%20Win64%3B%20x64)%20AppleWebKit%2F537.36%20(KHTML%2C%20like%20Gecko)%20Chrome%2F142.0.0.0%20Safari%2F537.36&platform=Win32&userAgent=Mozilla%2F5.0%20(Windows%20NT%2010.0%3B%20Win64%3B%20x64)%20AppleWebKit%2F537.36%20(KHTML%2C%20like%20Gecko)%20Chrome%2F142.0.0.0%20Safari%2F537.36",
            "x-goog-encode-response-if-executable" to "base64",
            "x-javascript-user-agent" to "google-api-javascript-client/1.1.0",
            "x-requested-with" to "XMLHttpRequest"
        )
        val responseString = http.get(
            "https://content-workspacevideo-pa.googleapis.com/v1/drive/media/$fileId/playback?key=AIzaSyDVQw45DwoYh632gvsP5vPDqEKvb-Ywnb8&\$unique=gc999",
            requestHeaders
        )
        val jsonObject = JSONObject(responseString)

        val mediaStreamingData = jsonObject.optJSONObject("mediaStreamingData")
        val hlsManifestUrl = mediaStreamingData?.optString("hlsManifestUrl")?.takeIf { it.isNotEmpty() }
            ?: throw Exception("HLS manifest URL not found")

        val headers = mapOf(
            "Accept" to "*/*",
            "Accept-Language" to "it-IT,it;q=0.9,en-US;q=0.8,en;q=0.7",
            "Cache-Control" to "no-cache",
            "Connection" to "keep-alive",
            "Origin" to "https://youtube.googleapis.com",
            "Pragma" to "no-cache",
            "Referer" to "https://youtube.googleapis.com/",
            "Sec-Fetch-Dest" to "empty",
            "Sec-Fetch-Mode" to "cors",
            "Sec-Fetch-Site" to "cross-site",
            "Sec-Fetch-Storage-Access" to "active",
            "User-Agent" to DEFAULT_USER_AGENT,
            "X-Browser-Channel" to "stable",
            "X-Browser-Copyright" to "Copyright 2025 Google LLC. All Rights reserved.",
            "X-Browser-Validation" to "Aj9fzfu+SaGLBY9Oqr3S7RokOtM=",
            "X-Browser-Year" to "2025",
            "sec-ch-ua" to "\"Chromium\";v=\"142\", \"Google Chrome\";v=\"142\", \"Not_A Brand\";v=\"99\"",
            "sec-ch-ua-mobile" to "?0",
            "sec-ch-ua-platform" to "\"Windows\"",
            "Content-Type" to "application/x-www-form-urlencoded"
        )

        return Video(
            source = hlsManifestUrl,
            headers = headers,
            type = "application/vnd.apple.mpegurl"
        )
    }

    companion object {
        private const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36"
    }
}
