package dev.nova.addon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AddonLaneEngineTest {

    private val dummyAddon = BundledAddon(
        id = "test-http",
        name = "Test HTTP Addon",
        manifestUrl = "https://addon.example/manifest.json"
    )

    private val engine = AddonLaneEngine(
        store = AddonManagerStore(
            prefs = InMemorySharedPrefs(),
            seedJson = """{"schema":3,"torrentFree":true,"count":0,"entries":[]}"""
        )
    )

    @Test
    fun encodeVideoId_preservesColonsAndEncodesSpaces() {
        assertEquals("tt0137523:1:2", AddonLaneEngine.encodeVideoId("tt0137523:1:2"))
        assertEquals("kitsu:12345:1", AddonLaneEngine.encodeVideoId("kitsu:12345:1"))
        assertEquals("tt0137523%20extra", AddonLaneEngine.encodeVideoId("tt0137523 extra"))
    }

    @Test
    fun parseStreamsJson_blocksTorrentsAndToleratesNonObjectBehaviorHints() {
        val raw = """
            {
              "streams": [
                {
                  "name": "Torrent",
                  "infoHash": "0123456789abcdef0123456789abcdef01234567"
                },
                {
                  "name": "BadHints 1080p",
                  "url": "https://cdn.example/video.m3u8",
                  "behaviorHints": ["unexpected", "array"],
                  "headers": { "Referer": "https://embed.example/v/1" }
                },
                {
                  "name": "Good 720p",
                  "url": "https://cdn.example/video720.mp4",
                  "behaviorHints": {
                    "proxyHeaders": {
                      "request": { "User-Agent": "CustomUA/1.0" }
                    }
                  },
                  "subtitles": [
                    { "url": "https://subs.example/en.vtt", "lang": "en" }
                  ]
                }
              ]
            }
        """.trimIndent()

        var blocked = 0
        val parsed = engine.parseStreamsJson(dummyAddon, raw) { blocked++ }
        assertEquals(1, blocked)
        assertEquals(2, parsed.size)
        assertEquals("1080P", parsed[0].qualityHint)
        assertEquals("https://embed.example/v/1", parsed[0].headers["Referer"])
        assertEquals("CustomUA/1.0", parsed[1].headers["User-Agent"])
        assertEquals(1, parsed[1].subtitles.size)
    }

    @Test
    fun dedupeMergeAndRank_mergesHeadersAndSubtitlesAndRanksQuality() {
        val s1 = AddonStream(
            addonId = "a", addonName = "A", title = "1080p",
            url = "https://cdn.example/movie.m3u8#",
            headers = mapOf("Referer" to "https://a.example"),
            subtitles = listOf(AddonSubtitle("https://s.example/en.vtt", "en", "EN")),
            qualityHint = "1080P"
        )
        val s2 = AddonStream(
            addonId = "b", addonName = "B", title = "1080p",
            url = "https://cdn.example/movie.m3u8",
            headers = mapOf("Origin" to "https://a.example"),
            subtitles = listOf(AddonSubtitle("https://s.example/es.srt", "es", "ES")),
            qualityHint = "1080P"
        )
        val s4k = AddonStream(
            addonId = "c", addonName = "C", title = "2160p UHD",
            url = "https://cdn.example/uhd.m3u8",
            qualityHint = "2160P"
        )

        val ranked = engine.dedupeMergeAndRank(listOf(s1, s2, s4k))
        assertEquals(2, ranked.size)
        assertEquals("2160P", ranked[0].qualityHint)
        assertEquals(2, ranked[1].headers.size)
        assertEquals(2, ranked[1].subtitles.size)
    }

    @Test
    fun parseSubtitlesJson_filtersNonHttpAndDefaultsLang() {
        val raw = """
            {
              "subtitles": [
                { "url": "https://subs.example/1.srt", "lang": "en" },
                { "url": "ftp://bad.example/2.srt", "lang": "es" },
                { "url": "https://subs.example/3.vtt" }
              ]
            }
        """.trimIndent()
        val subs = engine.parseSubtitlesJson(raw)
        assertEquals(2, subs.size)
        assertEquals("en", subs[0].lang)
        assertEquals("en", subs[1].lang)
        assertFalse(subs.any { it.url.startsWith("ftp:") })
    }

    private class InMemorySharedPrefs : android.content.SharedPreferences {
        private val map = HashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = map
        override fun getString(key: String?, defValue: String?): String? = (map[key] as? String) ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? MutableSet<String>) ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = (map[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (map[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (map[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (map[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): android.content.SharedPreferences.Editor = object : android.content.SharedPreferences.Editor {
            override fun putString(key: String?, value: String?) = apply { map[key!!] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { map[key!!] = values }
            override fun putInt(key: String?, value: Int) = apply { map[key!!] = value }
            override fun putLong(key: String?, value: Long) = apply { map[key!!] = value }
            override fun putFloat(key: String?, value: Float) = apply { map[key!!] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { map[key!!] = value }
            override fun remove(key: String?) = apply { map.remove(key) }
            override fun clear() = apply { map.clear() }
            override fun commit(): Boolean = true
            override fun apply() {}
        }
        override fun registerOnSharedPreferenceChangeListener(listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }
}
