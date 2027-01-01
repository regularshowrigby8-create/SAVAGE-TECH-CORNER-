package app.nova.plane

import app.nova.plane.api.Delivery
import app.nova.plane.api.DeviceProfile
import app.nova.plane.api.FailureClass
import app.nova.plane.api.FamilyId
import app.nova.plane.api.IdBag
import app.nova.plane.api.MediaType
import app.nova.plane.api.PlayRequest
import app.nova.plane.pack.SourcePack
import app.nova.plane.race.BreakerStore
import app.nova.plane.race.EngineResult
import app.nova.plane.race.MediaKey
import app.nova.plane.race.PlaneEngine
import app.nova.plane.race.RawLink
import app.nova.plane.race.SourcePlane
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.random.Random

/** Gating test matrix from nova-source-plane.md §18. */
class SourcePlaneTest {

    private fun buildSyntheticPack(count: Int, deliveryCode: Int = 0): ByteArray {
        val famBlob = java.io.ByteArrayOutputStream()
        fun writeStr(out: java.io.ByteArrayOutputStream, s: String) {
            val b = s.toByteArray(Charsets.UTF_8)
            out.write(b.size and 0xFF)
            out.write((b.size shr 8) and 0xFF)
            out.write(b)
        }
        fun writeShort(out: java.io.ByteArrayOutputStream, v: Int) {
            out.write(v and 0xFF)
            out.write((v shr 8) and 0xFF)
        }
        fun writeInt(out: java.io.ByteArrayOutputStream, v: Int) {
            out.write(v and 0xFF)
            out.write((v shr 8) and 0xFF)
            out.write((v shr 16) and 0xFF)
            out.write((v shr 24) and 0xFF)
        }
        for (i in 0 until count) {
            writeStr(famBlob, "fam$i")
            writeStr(famBlob, "https://host$i.example")
            writeShort(famBlob, 1)
        }
        val rowBlob = java.io.ByteArrayOutputStream()
        for (i in 0 until count) {
            writeShort(rowBlob, i) // famIdx
            writeShort(rowBlob, 0) // slot
            rowBlob.write(0x3)     // typeMask BOTH
            rowBlob.write(0x3)     // acceptsMask TMDB|IMDB
            rowBlob.write(deliveryCode)
            rowBlob.write(0)       // UNPROBED
            writeInt(rowBlob, 2000 - i)
            writeInt(rowBlob, 1800)
            writeShort(rowBlob, 1080)
            writeStr(rowBlob, "src-$i")
            writeStr(rowBlob, "Host $i")
            writeStr(rowBlob, "/embed/{type}/{tmdb}")
        }
        val fBytes = famBlob.toByteArray()
        val rBytes = rowBlob.toByteArray()
        val body = fBytes + rBytes
        val sha = MessageDigest.getInstance("SHA-256").digest(body)
        val header = ByteBuffer.allocate(60).order(ByteOrder.LITTLE_ENDIAN)
        header.put("NVPK".toByteArray(Charsets.US_ASCII))
        header.putShort(1)
        header.putShort(2)
        header.putInt(20767)
        header.putInt(count)
        header.putInt(count)
        header.putInt(60)
        header.putInt(60 + fBytes.size)
        header.put(sha)
        return header.array() + body
    }

    @Test
    fun fortyDead_resolveUnder1Point1Seconds() = runBlocking {
        val pack = SourcePack.openBytes(buildSyntheticPack(40, deliveryCode = 0))
        val deadEngine = object : PlaneEngine {
            override val delivery: Delivery = Delivery.Direct
            override val budgetMs: Long = 700L
            override suspend fun resolve(row: SourcePack.Row, expandedUrl: String, bag: IdBag): EngineResult {
                delay(150L) // simulated fast failure (NXDOMAIN / 404 / refused)
                return EngineResult.Failed(FailureClass.IMMEDIATE_FAIL, "refused")
            }
        }
        val plane = SourcePlane(
            pack = pack,
            breakers = BreakerStore(),
            engines = mapOf(Delivery.Direct to deadEngine),
            profile = DeviceProfile.TV // 12 lanes!
        )
        val bag = IdBag(tmdbId = 27205, type = MediaType.MOVIE)
        val startMs = System.currentTimeMillis()
        val results = plane.resolve(PlayRequest(bag)).toList()
        val elapsedMs = System.currentTimeMillis() - startMs
        assertTrue(results.isEmpty())
        // 40 rows on 12 lanes at 150ms each ≈ 600ms (well under 1,100ms hard gating budget!)
        assertTrue("Expected FortyDead <= 1100ms, got ${elapsedMs}ms", elapsedMs <= 1_100L)
    }

    @Test
    fun channelDemotion_turnsChallengeIntoIframeTarget() = runBlocking {
        val pack = SourcePack.openBytes(buildSyntheticPack(1, deliveryCode = 0))
        val cfEngine = object : PlaneEngine {
            override val delivery: Delivery = Delivery.Direct
            override val budgetMs: Long = 4_500L
            override suspend fun resolve(row: SourcePack.Row, expandedUrl: String, bag: IdBag): EngineResult =
                EngineResult.Challenge(expandedUrl, mapOf("Referer" to row.baseUrl))
        }
        val breakers = BreakerStore()
        val plane = SourcePlane(pack, breakers, mapOf(Delivery.Direct to cfEngine))
        val targets = plane.resolve(PlayRequest(IdBag(1429, MediaType.TV), season = 1, episode = 1)).toList()
        assertEquals(1, targets.size)
        assertEquals(Delivery.Iframe, targets.first().delivery)
        assertEquals("challenge", targets.first().meta["nova.demoted"])
        assertFalse("Challenge must NEVER open family breaker", breakers.isCooling(FamilyId("fam0")))
    }

    @Test
    fun mediaDedupe_collapsesSixFrontsToOneTarget() = runBlocking {
        val pack = SourcePack.openBytes(buildSyntheticPack(6, deliveryCode = 0))
        val sameCdn = object : PlaneEngine {
            override val delivery: Delivery = Delivery.Direct
            override val budgetMs: Long = 2_000L
            override suspend fun resolve(row: SourcePack.Row, expandedUrl: String, bag: IdBag): EngineResult =
                EngineResult.Links(listOf(RawLink("https://cdn.example/abcdefghijklmnopqrstuvwxyz/master.m3u8?tok=${row.sourceId.v}")))
        }
        val plane = SourcePlane(pack, BreakerStore(), mapOf(Delivery.Direct to sameCdn))
        val targets = plane.resolve(PlayRequest(IdBag(27205, MediaType.MOVIE))).toList()
        assertEquals(1, targets.size)
    }

    @Test
    fun breakerRamp_opensAfterFourFailuresAndIgnoresChallenges() {
        var now = 1_000L
        val breakers = BreakerStore(clock = { now })
        val fam = FamilyId("vidtest")
        repeat(10) { breakers.recordFailure(fam, FailureClass.CHALLENGE) }
        assertFalse(breakers.isCooling(fam))

        repeat(3) { breakers.recordFailure(fam, FailureClass.IMMEDIATE_FAIL) }
        assertFalse(breakers.isCooling(fam))
        breakers.recordFailure(fam, FailureClass.IMMEDIATE_FAIL)
        assertTrue(breakers.isCooling(fam))
        assertEquals(1, breakers.openCount(fam))

        now += 31_000L
        assertFalse(breakers.isCooling(fam))
    }

    @Test
    fun readerFuzz_neverCrashesOnTruncatedOrCorruptPacks() {
        val rng = Random(42)
        repeat(200) {
            val len = rng.nextInt(0, 128)
            val noise = ByteArray(len).also { rng.nextBytes(it) }
            val pack = SourcePack.openBytes(noise, verifyHash = true)
            assertEquals(0, pack.rowCount)
        }
        val good = buildSyntheticPack(3)
        val truncated = good.copyOf(good.size / 2)
        assertEquals(0, SourcePack.openBytes(truncated, verifyHash = true).rowCount)
    }

    @Test
    fun bundledNovaPlanePack_loadsOver1000SlotsAcross100Families() {
        val candidates = listOf(
            File("src/main/assets/nova_plane.pack"),
            File("app/src/main/assets/nova_plane.pack"),
            File("nova-tv/android/app/src/main/assets/nova_plane.pack")
        )
        val f = candidates.firstOrNull { it.exists() }
            ?: error("nova_plane.pack not found from cwd=${File(".").absolutePath}")
        val pack = SourcePack.openFile(f)
        assertTrue("Expected >= 1000 compiled slots, got ${pack.rowCount}", pack.rowCount >= 1000)
        assertTrue("Expected >= 100 families, got ${pack.familyCount}", pack.familyCount >= 100)
        assertTrue("Pack file must stay well under 9 MB gate", f.length() < 9 * 1024 * 1024)
        val sample = pack.candidates(IdBag(27205, MediaType.MOVIE, imdb = "tt1375666"), MediaType.MOVIE, limit = 10).toList()
        assertEquals(10, sample.size)
        val expanded = sample.first().expandUrl(IdBag(27205, MediaType.MOVIE), null, null)
        assertTrue("Expected expanded HTTPS URL with tmdb id, got $expanded", expanded.startsWith("https://") && "27205" in expanded)
    }

    @Test
    fun expiryResolve_skipsExpiredLinks() = runBlocking {
        val now = 100_000L
        val pack = SourcePack.openBytes(buildSyntheticPack(1, deliveryCode = 0))
        val expEngine = object : PlaneEngine {
            override val delivery: Delivery = Delivery.Direct
            override val budgetMs: Long = 2_000L
            override suspend fun resolve(row: SourcePack.Row, expandedUrl: String, bag: IdBag): EngineResult =
                EngineResult.Links(
                    listOf(
                        RawLink("https://expired.example/a.m3u8", expiresAt = now + 10_000L), // inside 30s margin
                        RawLink("https://fresh.example/b.m3u8", expiresAt = now + 120_000L)
                    )
                )
        }
        val plane = SourcePlane(pack, BreakerStore(), mapOf(Delivery.Direct to expEngine), clock = { now })
        val targets = plane.resolve(PlayRequest(IdBag(27205, MediaType.MOVIE))).toList()
        assertEquals(1, targets.size)
        assertEquals("https://fresh.example/b.m3u8", targets.first().mediaUrl)
    }

    @Test
    fun dualSourceRacer_emitsFastestFirstAndDedupes() = runBlocking {
        val sysA = flow {
            delay(200L)
            emit("https://cdn-shared.example/master.m3u8")
            emit("https://cdn-a-only.example/master.m3u8")
        }
        val sysB = flow {
            delay(30L)
            emit("https://cdn-shared.example/master.m3u8")
            emit("https://cdn-b-only.example/master.m3u8")
        }
        val emitted = DualSourceRacer.race(sysA, sysB) { it }.toList()
        assertEquals(DualSourceRacer.Winner.SYSTEM_B_PLANE, emitted.first().winner)
        assertEquals(3, emitted.size)
        assertEquals(setOf("https://cdn-shared.example/master.m3u8", "https://cdn-b-only.example/master.m3u8", "https://cdn-a-only.example/master.m3u8"), emitted.map { it.value }.toSet())
    }
}
