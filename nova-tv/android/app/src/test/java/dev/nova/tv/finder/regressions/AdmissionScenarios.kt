package dev.nova.tv.finder.regressions

import dev.nova.tv.data.remote.UrlSafety
import dev.nova.tv.finder.servers.Admission
import dev.nova.tv.finder.servers.Outcome
import dev.nova.tv.finder.servers.hostOf

/** Offline admission exercises the exact code shared by both APK flavors. */
fun runAdmissionScenario(name: String): Boolean {
    when (name) {
        "corporate-admission" -> {
            for (host in listOf(
                "fonts.gstatic.com", "www.googleapis.com", "assets.nflxext.com",
                "occ.a.nflxso.net", "accounts.google.com", "images.cloudfront.net"
            )) {
                check(Admission.classify("https://$host/") == Outcome.STATIC_ASSET) {
                    "corporate infrastructure must be rejected offline: $host"
                }
            }
            check(Admission.classify("https://notgoogle.com/") == null) {
                "domain exclusions must use label boundaries"
            }
        }
        "tenant-identity" -> {
            check(Admission.key("https://first.co.uk/") != Admission.key("https://second.co.uk/")) {
                "unrelated co.uk sites must not share one frontier key"
            }
            check(Admission.key("https://one.vercel.app/") != Admission.key("https://two.vercel.app/"))
            check(Admission.key("https://a.workers.dev/") != Admission.key("https://b.workers.dev/"))
            check(Admission.key("https://www.example.org/") == Admission.key("https://example.org/"))
        }
        "asset-paths" -> {
            for (url in listOf(
                "https://EXAMPLE.ORG/assets/logo.png", "https://example.org/movie%2Ejs?q=1",
                "https://example.org/logo.PNG#preview", "https://example.org/font.woff2?version=3"
            )) {
                check(Admission.classify(url) == Outcome.STATIC_ASSET) { "asset path escaped admission: $url" }
            }
            check(Admission.classify("https://example.org/manifest.json?config=abc") == null)
        }
        "unsafe-candidates" -> {
            for (url in listOf(
                "file://example.org/", "ftp://example.org/", "https://user:password@example.org/",
                "http://127.0.0.1/", "http://192.168.1.1/", "http://router.local/"
            )) {
                check(Admission.classify(url) == Outcome.NOT_A_SITE) { "unsafe candidate admitted: $url" }
            }
        }
        "url-literal-safety" -> {
            for (url in listOf(
                "http://127.1/", "http://2130706433/", "http://0x7f000001/", "http://0177.0.0.1/",
                "http://localhost./", "https://name:secret@example.org/", "https://example.org:99999/",
                "http://[::ffff:127.0.0.1]/", "http://[::]/", "http://[fd00::1]/"
            )) {
                check(!UrlSafety.isAllowedUrl(url)) { "unsafe literal/authority accepted: $url" }
            }
            check(UrlSafety.isAllowedUrl("https://example.org/addon/config/manifest.json"))
            check(UrlSafety.isAllowedUrl("http://example.org:8080/video.m3u8"))
        }
        "transport-host" -> {
            check(hostOf("https://WWW.Example.org/path") == "www.example.org") {
                "transport host must preserve www instead of changing the requested origin"
            }
        }
        else -> return false
    }
    return true
}
