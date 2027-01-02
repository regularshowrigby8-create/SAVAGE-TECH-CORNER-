package dev.nova.tv.finder.fountain

import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.repo.DiagTrace
import dev.nova.tv.data.repo.LibraryStore
import dev.nova.tv.finder.CatalogueIdentity
import dev.nova.tv.finder.SourceEngine
import dev.nova.tv.finder.TitleRequest
import dev.nova.tv.finder.engines.SourceEngineOrchestrator
import dev.nova.tv.finder.website.NativeProvider
import dev.nova.tv.finder.plugin.PluginRegistry

/**
 * The native spout: the built-in providers, poured in growing waves.
 *
 * This is the lane the play-first path used to cap at six. It is also the lane
 * the trace showed starving itself: one shared cursor walked by four fast
 * workers in about a millisecond, past 98 EMBED_ONLY rows, so the fast API
 * families were never reached. Here a wave is ranked by the orchestrator's
 * health ranking (`skipOpen`), the ledger excludes only what was really
 * checked, and every worker takes the next *unchecked* id — so a wave of 384
 * means 384 distinct providers got a chance, not 384 attempts at the first
 * handful.
 */
class NativeFountainSpout(
    private val library: LibraryStore,
    private val orchestrator: SourceEngineOrchestrator?,
    private val engine: SourceEngine,
    private val request: TitleRequest,
    private val identity: CatalogueIdentity
) : FountainSpout {

    override val id: String = "native"

    private val ranked: List<NativeProvider> by lazy {
        val dead = library.deadNativeIds()
        val eligible = library.nativeSweepTargets()
            .filter { it.id !in dead }
            .filter { !library.isPluginDisabled(PluginRegistry.nativePluginId(it.id)) }
        val ordered = runCatching {
            orchestrator?.rankSeeded(
                providers = eligible,
                skipOpen = true,
                titleKey = identity.canonicalKey
            )
        }.getOrNull() ?: eligible
        DiagTrace.log(
            "FOUNTAIN",
            "native ranked eligible=" + ordered.size + " of " + eligible.size
        )
        ordered
    }

    override suspend fun pour(wave: Int, size: Int, exclude: Set<String>): List<FountainOffer> {
        if (size <= 0) return emptyList()
        val batch = ranked
            .asSequence()
            .filter { ("native:" + it.id) !in exclude }
            .take(size)
            .toList()
        if (batch.isEmpty()) return emptyList()
        return batch.map { provider ->
            FountainOffer(
                providerId = "native:" + provider.id,
                familyKey = "native:" + provider.id,
                label = provider.name
            ) {
                val result = engine.fountainNativeCheck(provider, request)
                result.stream
            }
        }
    }
}

/**
 * The pool spout: dynamic-pool entries the health ranking already promoted.
 *
 * A pool entry is already a URL, so its check is a segment validation rather
 * than an extraction — cheaper, and it is the same validator the idle verifier
 * uses, so a pool row that survives the fountain is a row the player may start
 * on. `failed`/`absent` still land in the ledger, so a pool entry that probed
 * dead is not retried this session.
 */
class PoolFountainSpout(
    private val orchestrator: SourceEngineOrchestrator?,
    private val engine: SourceEngine,
    private val request: TitleRequest,
    private val identity: CatalogueIdentity,
    private val maxPoolPerWave: Int = 64
) : FountainSpout {

    override val id: String = "pool"

    private val used = HashSet<String>()

    override suspend fun pour(wave: Int, size: Int, exclude: Set<String>): List<FountainOffer> {
        val orch = orchestrator ?: return emptyList()
        val tmdb = identity.tmdbId ?: return emptyList()
        val take = minOf(size, maxPoolPerWave)
        if (take <= 0) return emptyList()
        val candidates = runCatching {
            orch.poolCandidates(
                tmdbId = tmdb,
                isSeries = request.meta.isSeries,
                season = request.season,
                episode = request.episode,
                titleKey = identity.canonicalKey,
                excludeIds = exclude,
                maxCount = take
            )
        }.getOrDefault(emptyList())
        if (candidates.isEmpty()) return emptyList()
        val offers = ArrayList<FountainOffer>()
        for (stream in candidates) {
            val url = stream.url?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val key = "pool:" + url
            if (key in exclude || !synchronized(used) { used.add(key) }) continue
            offers += FountainOffer(
                providerId = key,
                familyKey = "pool:" + (stream.name ?: Reservoir0.hostOf(url)),
                label = stream.name ?: "pool"
            ) {
                engine.preverifyTopCandidates(identity, listOf(stream), limit = 1)
                    .firstOrNull()
                    ?.let { if (it.verified) stream else null }
            }
        }
        return offers
    }

    /** Host helper kept local so the spout needs nothing from the reservoir. */
    private object Reservoir0 {
        fun hostOf(url: String): String =
            url.substringAfter("://", url).substringBefore('/').substringBefore(':')
    }
}
