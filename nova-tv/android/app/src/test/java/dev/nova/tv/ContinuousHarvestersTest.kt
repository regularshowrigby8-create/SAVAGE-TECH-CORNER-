package dev.nova.tv

import app.nova.plane.api.FamilyId
import app.nova.plane.api.SourceId
import app.nova.plane.v3.CreditLedger
import app.nova.plane.v3.Ladder
import app.nova.plane.v3.LadderRow
import app.nova.plane.v3.LadderSolver
import app.nova.plane.v3.Obstacle
import app.nova.plane.v3.ObstacleGuesser
import app.nova.plane.v3.SolveCtx
import app.nova.plane.v3.Solved
import dev.nova.addon.AddonContinuousHarvester
import dev.nova.addon.AddonManagerStore
import dev.nova.addon.BundledAddon
import dev.nova.tv.finder.engines.DynamicServerPoolEngine
import dev.nova.tv.finder.engines.ServerContinuousHarvester
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for Engine 1 (AddonContinuousHarvester), Engine 2 (ServerContinuousHarvester), and v3 Obstacle/Ladder/Ledger core. */
class ContinuousHarvestersTest {

    @Test
    fun obstacleGuesser_detectsAllSixClassesFromSourceText() {
        val sample = """
            // uses tls_client.Session + cf_clearance + turnstile + CryptoJS.AES
            // integrity="sha384-abc" WebAssembly.instantiate(_0x1a2b, _0x3c4d, _0x5e6f, _0x789a)
        """.trimIndent()
        val set = ObstacleGuesser.guess(sample)
        assertTrue(Obstacle.TLS_FP in set)
        assertTrue(Obstacle.CF_MANAGED in set)
        assertTrue(Obstacle.TURNSTILE in set)
        assertTrue(Obstacle.JS_CRYPTO in set)
        assertTrue(Obstacle.SRI_TOKEN in set)
        assertTrue(Obstacle.WASM_CRYPTO in set)
        assertTrue(Obstacle.JS_OBFUSCATED in set)
        assertEquals(5, set.minRung)
    }

    @Test
    fun creditLedger_aggressiveCreditPatientDebit() {
        val ledger = CreditLedger()
        val fam = FamilyId("vidfast")
        assertEquals(0, ledger.floorFor(fam))

        // Debit is patient: needs 3 strikes before raising floor
        ledger.debit(fam)
        ledger.debit(fam)
        assertEquals(0, ledger.floorFor(fam))
        ledger.debit(fam)
        assertEquals(1, ledger.floorFor(fam))

        // Credit is aggressive: single success at rung 1 drops floor to 0
        ledger.credit(fam, succeededAtRung = 1)
        assertEquals(0, ledger.floorFor(fam))
    }

    @Test
    fun ladder_promotesAcrossRungsWithoutFailingEarly() = runBlocking {
        val rung0 = object : LadderSolver {
            override val rung = 0
            override suspend fun solve(row: LadderRow, ctx: SolveCtx): Solved =
                Solved.Promote(toRung = 2, why = "cf cookie needed")
        }
        val rung1 = object : LadderSolver {
            override val rung = 1
            override suspend fun solve(row: LadderRow, ctx: SolveCtx): Solved =
                Solved.Failed("should be skipped by Promote(2)", 1L)
        }
        val rung2 = object : LadderSolver {
            override val rung = 2
            override suspend fun solve(row: LadderRow, ctx: SolveCtx): Solved =
                Solved.Media("https://cdn.example/master.m3u8", height = 1080)
        }
        val ledger = CreditLedger()
        val ladder = Ladder(arrayOf(rung0, rung1, rung2), ledger)
        val res = ladder.resolve(LadderRow(SourceId("s1"), FamilyId("f1"), url = "https://host/e"), SolveCtx())
        assertTrue(res is Solved.Media)
        assertEquals("https://cdn.example/master.m3u8", (res as Solved.Media).url)
    }

    @Test
    fun serverHarvester_extractsTemplatesTagsObstaclesAndBlocksTorrents() {
        val pool = DynamicServerPoolEngine()
        val harvester = ServerContinuousHarvester(pool)
        val rawSnippet = """
            // cf_clearance required
            const a = "https://alpha-stream.example.org/embed/movie/27205";
            const b = "https://beta-embed.net/v2/embed/movie/550";
            const bad = "https://torrent-debrid.io/embed/movie/123";
            const dup = "https://alpha-stream.example.org/embed/tv/1429/1/1";
        """.trimIndent()

        val found = harvester.extractServersFromText(rawSnippet, "grep.app")
        // alpha deduped to 1, beta admitted, torrent-debrid blocked
        assertEquals(2, found.size)
        assertTrue(found.any { it.homeUrl == "https://alpha-stream.example.org" })
        assertTrue(found.any { it.homeUrl == "https://beta-embed.net" })
        assertFalse(found.any { "torrent" in it.homeUrl })
        assertTrue(found.first().lastReason.contains("CF_MANAGED"))
    }

    @Test
    fun addonHarvester_extractsCleanHttpsManifestsAndBlocksTorrents() {
        val dummyStore = AddonManagerStore(
            prefs = InMemoryPrefs(),
            seedJson = """{"entries":[]}"""
        )
        val harvester = AddonContinuousHarvester(dummyStore)
        val raw = """
            https://fast-movies.example.org/manifest.json
            https://fast-movies.example.org/manifest.json
            https://real-debrid-torrent.example.org/manifest.json
            https://clean-subs.example.net/v2/manifest.json
            http://insecure.example.org/manifest.json
        """.trimIndent()
        val found = harvester.extractAddonsFromText(raw, "grep.app")
        assertEquals(2, found.size)
        assertTrue(found.all { it.manifestUrl.startsWith("https://") && it.manifestUrl.endsWith("/manifest.json") })
        assertFalse(found.any { "debrid" in it.manifestUrl || "torrent" in it.manifestUrl })
    }

    @Test
    fun addonStore_removedCustomAddonDoesNotReturnOnRediscoveryOrRestart() {
        val prefs = InMemoryPrefs()
        val seed = """{"entries":[]}"""
        val store = AddonManagerStore(prefs, seed)
        val addon = BundledAddon(
            id = "custom-clean",
            name = "Clean Catalog",
            category = "catalog",
            manifestUrl = "https://clean-catalog.example.org/manifest.json",
            providesStreams = false
        )
        assertEquals(1, store.installBatch(listOf(addon)))
        store.remove(addon.id)
        // The hardcoded primaries (Eclipsia, the auto-scraper) are always active,
        // so the assertion is about this addon, not about the list being empty.
        assertTrue(store.activeAddons().none { it.id == addon.id })
        assertEquals(0, store.installBatch(listOf(addon)))

        val reloaded = AddonManagerStore(prefs, seed)
        assertTrue(reloaded.isRemoved(addon.id))
        assertTrue(reloaded.activeAddons().none { it.id == addon.id })
        reloaded.restore(addon.id)
        assertTrue(reloaded.activeAddons().any { it.id == addon.id })
    }

    @Test
    fun dynamicPool_removalSurvivesReinstallAndRestart() {
        val store = DynamicServerPoolEngine.InMemoryDynamicStore()
        val pool = DynamicServerPoolEngine(store = store, minActive = 0)
        val record = DynamicServerPoolEngine.DynamicServerRecord(
            id = "harv-clean",
            name = "Clean Server",
            homeUrl = "https://clean-server.example.org",
            movieTemplate = "https://clean-server.example.org/movie/{tmdb}",
            tvTemplate = "https://clean-server.example.org/tv/{tmdb}/{s}/{e}",
            family = "clean",
            state = DynamicServerPoolEngine.State.ACTIVE.name
        )
        pool.installActive(record)
        pool.remove(record.id)
        pool.installActive(record)
        assertTrue(pool.isRemoved(record.id))
        assertFalse(pool.promotedExtras(emptySet()).any { it.id == record.id })

        val reloaded = DynamicServerPoolEngine(store = store, minActive = 0)
        assertTrue(reloaded.isRemoved(record.id))
        reloaded.restore(record.id)
        reloaded.installActive(record)
        assertTrue(reloaded.promotedExtras(emptySet()).any { it.id == record.id })
    }

    @Test
    fun dynamicPool_batchInstallsOnlyUpToCapacity() {
        val pool = DynamicServerPoolEngine(minActive = 0, capacity = 2)
        val records = (1..3).map { i ->
            DynamicServerPoolEngine.DynamicServerRecord(
                id = "server-$i",
                name = "Server $i",
                homeUrl = "https://server$i.example.org",
                movieTemplate = "https://server$i.example.org/movie/{tmdb}",
                tvTemplate = "",
                family = "test"
            )
        }
        assertEquals(2, pool.installActiveBatch(records))
        assertEquals(2, pool.allRecords().size)
        assertEquals(10_000, DynamicServerPoolEngine.DEFAULT_CAPACITY)
    }

    /** Minimal in-memory SharedPreferences fake for JVM tests. */
    private class InMemoryPrefs : android.content.SharedPreferences {
        private val map = mutableMapOf<String, Any?>()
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
            override fun putString(k: String?, v: String?) = apply { map[k!!] = v }
            override fun putStringSet(k: String?, v: MutableSet<String>?) = apply { map[k!!] = v }
            override fun putInt(k: String?, v: Int) = apply { map[k!!] = v }
            override fun putLong(k: String?, v: Long) = apply { map[k!!] = v }
            override fun putFloat(k: String?, v: Float) = apply { map[k!!] = v }
            override fun putBoolean(k: String?, v: Boolean) = apply { map[k!!] = v }
            override fun remove(k: String?) = apply { map.remove(k) }
            override fun clear() = apply { map.clear() }
            override fun commit(): Boolean = true
            override fun apply() {}
        }
        override fun registerOnSharedPreferenceChangeListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }
}
