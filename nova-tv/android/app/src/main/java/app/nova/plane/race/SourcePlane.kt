package app.nova.plane.race

import app.nova.plane.api.Delivery
import app.nova.plane.api.DeviceProfile
import app.nova.plane.api.FailureClass
import app.nova.plane.api.IdBag
import app.nova.plane.api.Outcome
import app.nova.plane.api.PlayRequest
import app.nova.plane.api.PlaybackTarget
import app.nova.plane.api.toDelivery
import app.nova.plane.pack.SourcePack
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Engine contract for the zero-probe play-first Source Plane (§9). */
data class RawLink(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val height: Int = 0,
    val expiresAt: Long = 0L
)

sealed interface EngineResult {
    data class Links(val items: List<RawLink>) : EngineResult
    /** Host answered with CF / bot challenge — demote to Iframe, never retire! */
    data class Challenge(val pageUrl: String, val headers: Map<String, String> = emptyMap()) : EngineResult
    data class Failed(val failureClass: FailureClass, val reason: String = "") : EngineResult
}

interface PlaneEngine {
    val delivery: Delivery
    val budgetMs: Long
    suspend fun resolve(row: SourcePack.Row, expandedUrl: String, bag: IdBag): EngineResult
}

/**
 * Zero-probe, play-first Source Plane scheduler (§10–11 of nova-source-plane.md).
 *
 * Pure Kotlin (zero Android/Media3 imports) so `FortyDead`, `ChannelDemotion`,
 * `MediaDedupe`, `BreakerRamp`, and `ExpiryResolve` run natively on JVM in CI.
 */
class SourcePlane(
    private val pack: SourcePack,
    private val breakers: BreakerStore = BreakerStore(),
    private val engines: Map<Delivery, PlaneEngine>,
    val profile: DeviceProfile = DeviceProfile.PHONE,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private data class CacheEntry(val targets: List<PlaybackTarget>, val expiresAtMs: Long)
    private val resolveCache = ConcurrentHashMap<String, CacheEntry>()

    fun cacheKey(req: PlayRequest): String =
        "${req.bag.type.name}:${req.bag.tmdbId}:${req.season ?: 0}:${req.episode ?: 0}"

    fun activeHosts(): Set<String> = pack.activeHosts()

    fun resolve(req: PlayRequest, bypassCache: Boolean = false): Flow<PlaybackTarget> = channelFlow {
        val now = clock()
        val key = cacheKey(req)
        if (!bypassCache) {
            resolveCache[key]?.takeIf { it.expiresAtMs > now }?.let { cached ->
                val fresh = cached.targets.filterNot { it.isExpired(now) }
                if (fresh.isNotEmpty()) {
                    for (t in fresh) send(t)
                    return@channelFlow
                }
            }
        }

        val rows = pack.candidates(req.bag, req.bag.type, limit = req.maxCandidates)
            .filter { !breakers.isCooling(it.familyId) }
            .toList()
        if (rows.isEmpty()) return@channelFlow

        val laneCount = profile.maxLanes.coerceIn(profile.minLanes, maxOf(profile.minLanes, rows.size))
        val sem = Semaphore(laneCount)
        val seenMedia = ConcurrentHashMap.newKeySet<Long>()
        val hits = AtomicInteger(0)
        val emittedTargets = java.util.Collections.synchronizedList(mutableListOf<PlaybackTarget>())

        supervisorScope {
            for (row in rows) {
                launch {
                    sem.withPermit {
                        if (hits.get() >= profile.stopIssuing) return@withPermit
                        val expandedUrl = row.expandUrl(req.bag, req.season, req.episode)
                        val requestedDelivery = row.delivery.toDelivery()
                        val engine = engines[requestedDelivery] ?: engines[Delivery.Iframe] ?: return@withPermit
                        val timeoutMs = engine.budgetMs.coerceAtLeast(profile.earlyAbandonMs)
                        val result = try {
                            withTimeout(timeoutMs) {
                                engine.resolve(row, expandedUrl, req.bag)
                            }
                        } catch (_: TimeoutCancellationException) {
                            breakers.recordFailure(row.familyId, FailureClass.SLOW_FAIL)
                            return@withPermit
                        } catch (t: Throwable) {
                            breakers.recordFailure(row.familyId, FailureClass.IMMEDIATE_FAIL)
                            return@withPermit
                        }

                        when (result) {
                            is EngineResult.Failed -> {
                                breakers.recordFailure(row.familyId, result.failureClass)
                            }
                            is EngineResult.Challenge -> {
                                // Demote to Iframe — NEVER retire a live challenged host!
                                breakers.recordFailure(row.familyId, FailureClass.CHALLENGE)
                                val mk = MediaKey.hash64("iframe:${result.pageUrl}")
                                if (seenMedia.add(mk)) {
                                    val target = PlaybackTarget(
                                        source = row.sourceId,
                                        family = row.familyId,
                                        label = "${row.label} (iframe)",
                                        delivery = Delivery.Iframe,
                                        pageUrl = result.pageUrl,
                                        headers = result.headers,
                                        height = row.height,
                                        weight = (row.weight - 400).coerceAtLeast(1),
                                        meta = mapOf("nova.plane" to "B", "nova.demoted" to "challenge")
                                    )
                                    emittedTargets += target
                                    hits.incrementAndGet()
                                    send(target)
                                }
                            }
                            is EngineResult.Links -> {
                                val emittedAny = result.items.fold(false) { acc, link ->
                                    if (link.expiresAt > 0L && clock() >= link.expiresAt - 30_000L) {
                                        return@fold acc
                                    }
                                    val mk = MediaKey.hash64(link.url)
                                    if (!seenMedia.add(mk)) return@fold acc
                                    val target = PlaybackTarget(
                                        source = row.sourceId,
                                        family = row.familyId,
                                        label = row.label,
                                        delivery = requestedDelivery,
                                        mediaUrl = if (requestedDelivery == Delivery.Iframe) null else link.url,
                                        pageUrl = if (requestedDelivery == Delivery.Iframe) link.url else expandedUrl,
                                        headers = link.headers,
                                        height = if (link.height > 0) link.height else row.height,
                                        weight = row.weight,
                                        expiresAt = link.expiresAt,
                                        meta = mapOf("nova.plane" to "B", "nova.slot" to row.slot.toString())
                                    )
                                    emittedTargets += target
                                    hits.incrementAndGet()
                                    send(target)
                                    true
                                }
                                if (emittedAny) breakers.recordSuccess(row.familyId)
                            }
                        }
                    }
                }
            }
        }

        val snap = synchronized(emittedTargets) { emittedTargets.toList() }
        if (snap.isNotEmpty()) {
            if (resolveCache.size >= 128) resolveCache.clear()
            resolveCache[key] = CacheEntry(snap, clock() + DEFAULT_CACHE_TTL_MS)
        }
    }

    fun report(target: PlaybackTarget, outcome: Outcome) {
        when (outcome) {
            Outcome.PLAYING -> breakers.recordSuccess(target.family)
            Outcome.DEAD, Outcome.GEO_REFUSED -> breakers.recordFailure(target.family, FailureClass.IMMEDIATE_FAIL)
            Outcome.STALLED -> breakers.recordFailure(target.family, FailureClass.SLOW_FAIL)
            Outcome.CODEC_REFUSED, Outcome.USER_SKIPPED -> Unit
        }
    }

    companion object {
        private const val DEFAULT_CACHE_TTL_MS = 20 * 60_000L
    }
}
