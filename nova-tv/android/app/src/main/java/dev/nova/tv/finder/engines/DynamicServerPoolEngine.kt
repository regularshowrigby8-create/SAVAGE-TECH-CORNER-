package dev.nova.tv.finder.engines

import dev.nova.tv.data.repo.DiagTrace
import dev.nova.tv.finder.website.NativeProvider
import dev.nova.tv.finder.website.SourceDelivery
import dev.nova.tv.finder.website.SourceTier
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Engine 10 — Dynamic Self-Healing Server Pool Engine.
 *
 * Replaces static hardcoded server lists that silently rot over time.
 * Tracks every server's live lifecycle state:
 *
 *   - [State.ACTIVE]      — currently raced on title opens
 *   - [State.STANDBY]     — verified backup waiting to auto-replace any dead server
 *   - [State.DEGRADED]    — slow/intermittent; kept active behind healthy hosts
 *   - [State.QUARANTINED] — hard-dead (DNS_DEAD / 403 / CF / 404 endpoint / timeout)
 *                           with a cooldown before automatic re-probe
 *
 * Whenever an active server is quarantined (or active count drops below [minActive]),
 * [autoReplenish] immediately promotes the best healthy server from [STANDBY] into
 * [ACTIVE] and logs the exact swap + reason to [DiagTrace].
 */
class DynamicServerPoolEngine(
    private val store: DynamicStore = InMemoryDynamicStore(),
    private val minActive: Int = 120,
    private val dnsQuarantineThreshold: Int = 2,
    private val hardFailQuarantineThreshold: Int = 3,
    private val dnsCooldownMs: Long = 6L * 60 * 60 * 1000L,
    private val softCooldownMs: Long = 30L * 60 * 1000L,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    enum class State { ACTIVE, STANDBY, DEGRADED, QUARANTINED }

    @Serializable
    data class DynamicServerRecord(
        val id: String,
        val name: String,
        val homeUrl: String,
        val movieTemplate: String,
        val tvTemplate: String,
        val family: String,
        val tier: String = "B",
        val state: String = State.STANDBY.name,
        val consecutiveFailures: Int = 0,
        val totalSuccesses: Int = 0,
        val totalFailures: Int = 0,
        val lastReason: String = "",
        val lastLatencyMs: Long = 0L,
        val lastCheckedMs: Long = 0L,
        val quarantineUntilMs: Long = 0L,
        val replacedById: String = ""
    ) {
        fun parsedState(): State = runCatching { State.valueOf(state) }.getOrDefault(State.STANDBY)
        fun isCooldownExpired(now: Long): Boolean = quarantineUntilMs <= 0L || now >= quarantineUntilMs

        fun toNativeProvider(): NativeProvider = NativeProvider(
            id = id,
            name = name,
            homeUrl = homeUrl,
            movieUrl = { tmdb -> movieTemplate.replace("{tmdb}", tmdb.toString()) },
            tvUrl = { tmdb, s, e ->
                tvTemplate
                    .replace("{tmdb}", tmdb.toString())
                    .replace("{s}", s.coerceAtLeast(1).toString())
                    .replace("{e}", e.coerceAtLeast(1).toString())
            },
            delivery = SourceDelivery.EMBED_ONLY,
            tier = runCatching { SourceTier.valueOf(tier) }.getOrDefault(SourceTier.B),
            family = family
        )
    }

    @Serializable
    private data class Snapshot(
        val version: Int = 1,
        val records: List<DynamicServerRecord> = emptyList()
    )

    @Serializable
    private data class RemoteFeed(
        val servers: List<RemoteFeedEntry> = emptyList()
    )

    @Serializable
    private data class RemoteFeedEntry(
        val id: String,
        val name: String = "",
        val homeUrl: String = "",
        val home: String = "",
        val movieTemplate: String = "",
        val movie: String = "",
        val tvTemplate: String = "",
        val tv: String = "",
        val family: String = "",
        val tier: String = "B"
    )

    data class PoolStatus(
        val active: Int,
        val degraded: Int,
        val standby: Int,
        val quarantined: Int,
        val totalSwaps: Int
    )

    interface DynamicStore {
        fun read(): String?
        fun write(text: String)
    }

    class InMemoryDynamicStore : DynamicStore {
        @Volatile private var data: String? = null
        override fun read(): String? = data
        override fun write(text: String) { data = text }
    }

    class FileDynamicStore(private val file: File) : DynamicStore {
        override fun read(): String? = runCatching { if (file.exists()) file.readText() else null }.getOrNull()
        override fun write(text: String) {
            runCatching {
                file.parentFile?.mkdirs()
                val tmp = File(file.parentFile, "${file.name}.tmp")
                tmp.writeText(text)
                if (!tmp.renameTo(file)) {
                    file.writeText(text)
                    tmp.delete()
                }
            }
        }
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val records = ConcurrentHashMap<String, DynamicServerRecord>()
    @Volatile private var swapCount = 0

    init {
        load()
    }

    private fun load() {
        val raw = store.read() ?: return
        val snap = runCatching { json.decodeFromString<Snapshot>(raw) }.getOrNull() ?: return
        snap.records.forEach { records[it.id] = it }
    }

    private fun persist() {
        runCatching {
            val snap = Snapshot(records = records.values.sortedBy { it.id })
            store.write(json.encodeToString(snap))
        }
    }

    /** Seeds built-in active and standby providers without clobbering learned health state. */
    fun seedFromRoster(activeProviders: List<NativeProvider>, standbyRecords: List<DynamicServerRecord>) {
        val now = clock()
        var changed = false
        for (p in activeProviders) {
            if (!records.containsKey(p.id)) {
                records[p.id] = DynamicServerRecord(
                    id = p.id,
                    name = p.name,
                    homeUrl = p.homeUrl,
                    movieTemplate = p.movieUrl(0L).replace("/0", "/{tmdb}").replace("=0", "={tmdb}"),
                    tvTemplate = p.tvUrl(0L, 1, 1)
                        .replace("/0/1/1", "/{tmdb}/{s}/{e}")
                        .replace("-0-1-1", "-{tmdb}-{s}-{e}")
                        .replace("=0", "={tmdb}"),
                    family = p.family,
                    tier = p.tier.name,
                    state = State.ACTIVE.name,
                    lastCheckedMs = now
                )
                changed = true
            }
        }
        for (s in standbyRecords) {
            if (!records.containsKey(s.id)) {
                records[s.id] = s.copy(state = State.STANDBY.name)
                changed = true
            }
        }
        if (changed) {
            autoReplenishLocked(reason = "seed")
            persist()
        }
    }

    /** Ingests a remote JSON server feed (adds new standby candidates dynamically). */
    fun ingestFeedJson(rawJson: String): Int {
        val feed = runCatching { json.decodeFromString<RemoteFeed>(rawJson) }.getOrNull() ?: return 0
        var added = 0
        for (e in feed.servers) {
            val resolvedHome = e.homeUrl.ifBlank { e.home }.trim()
            val resolvedMovie = e.movieTemplate.ifBlank { e.movie }.trim()
            val resolvedTv = e.tvTemplate.ifBlank { e.tv }.trim()
            if (e.id.isBlank() || resolvedHome.isBlank() || !resolvedHome.startsWith("https://")) continue
            if (resolvedMovie.isBlank() && resolvedTv.isBlank()) continue
            if (!records.containsKey(e.id)) {
                records[e.id] = DynamicServerRecord(
                    id = e.id.trim(),
                    name = e.name.ifBlank { e.id },
                    homeUrl = resolvedHome,
                    movieTemplate = resolvedMovie,
                    tvTemplate = resolvedTv,
                    family = e.family.ifBlank { e.id.substringBefore('-') },
                    tier = e.tier,
                    state = State.STANDBY.name
                )
                dev.nova.tv.finder.streamflix.extractors.FmhySniffHosts.registerDynamicHost(resolvedHome)
                added++
            } else {
                dev.nova.tv.finder.streamflix.extractors.FmhySniffHosts.registerDynamicHost(resolvedHome)
            }
        }
        if (added > 0) {
            DiagTrace.log("DYNAMIC_POOL", "ingested +$added dynamic server candidate(s) from feed")
            autoReplenishLocked(reason = "feed_ingest")
            persist()
        }
        return added
    }

    /** Records a live success for [id]; promotes recovered standby/degraded hosts back to ACTIVE. */
    fun recordSuccess(id: String, latencyMs: Long, detail: String = "ok") {
        val now = clock()
        val prev = records[id] ?: return
        val next = prev.copy(
            state = State.ACTIVE.name,
            consecutiveFailures = 0,
            totalSuccesses = prev.totalSuccesses + 1,
            lastReason = detail.take(120),
            lastLatencyMs = latencyMs,
            lastCheckedMs = now,
            quarantineUntilMs = 0L
        )
        records[id] = next
        if (prev.parsedState() != State.ACTIVE) {
            DiagTrace.logStage(
                engine = "DYNAMIC_POOL",
                target = id,
                status = "PROMOTED_BACK",
                why = "recovered (${prev.state} -> ACTIVE) latency=${latencyMs}ms",
                action = "ENABLE",
                extra = detail
            )
        }
        persist()
    }

    /**
     * Records a live failure for [id]. Quarantines hard-dead hosts automatically
     * and swaps in the best available STANDBY replacement right away.
     */
    fun recordFailure(
        id: String,
        reason: String,
        isHardDnsOrBlock: Boolean,
        latencyMs: Long = 0L
    ): DynamicServerRecord? {
        val now = clock()
        val prev = records[id] ?: return null
        val fails = prev.consecutiveFailures + 1
        val threshold = if (isHardDnsOrBlock) dnsQuarantineThreshold else hardFailQuarantineThreshold
        val shouldQuarantine = fails >= threshold
        val cooldown = if (isHardDnsOrBlock) dnsCooldownMs else softCooldownMs

        var promoted: DynamicServerRecord? = null
        val nextState = when {
            shouldQuarantine -> State.QUARANTINED
            prev.parsedState() == State.ACTIVE -> State.DEGRADED
            else -> prev.parsedState()
        }
        records[id] = prev.copy(
            state = nextState.name,
            consecutiveFailures = fails,
            totalFailures = prev.totalFailures + 1,
            lastReason = reason.take(140),
            lastLatencyMs = latencyMs,
            lastCheckedMs = now,
            quarantineUntilMs = if (shouldQuarantine) now + cooldown else prev.quarantineUntilMs
        )

        if (shouldQuarantine && prev.parsedState() != State.QUARANTINED) {
            promoted = autoReplenishLocked(reason = "replaced_$id:$reason")
            if (promoted != null) {
                records[id] = records[id]!!.copy(replacedById = promoted.id)
            }
            DiagTrace.logStage(
                engine = "DYNAMIC_POOL",
                target = id,
                status = "QUARANTINED",
                why = "$reason (fails=$fails/$threshold cooldown=${cooldown / 60_000L}m)",
                action = if (promoted != null) "SWAP->${promoted.id}" else "NO_STANDBY_LEFT",
                extra = statusSummary()
            )
        } else {
            DiagTrace.logStage(
                engine = "DYNAMIC_POOL",
                target = id,
                status = nextState.name,
                why = "$reason (fails=$fails/$threshold)",
                action = "KEEP_MONITORING",
                extra = "latency=${latencyMs}ms"
            )
        }
        persist()
        return promoted
    }

    /** True when [id] is currently quarantined and its cooldown hasn't expired. */
    fun isQuarantined(id: String): Boolean {
        val r = records[id] ?: return false
        return r.parsedState() == State.QUARANTINED && !r.isCooldownExpired(clock())
    }

    /** Returns any dynamically promoted providers not already in [baseRoster]. */
    fun promotedExtras(baseIds: Set<String>): List<NativeProvider> {
        val now = clock()
        return records.values
            .filter { r ->
                r.id !in baseIds &&
                    (r.parsedState() == State.ACTIVE || r.parsedState() == State.DEGRADED) &&
                    r.isCooldownExpired(now)
            }
            .sortedByDescending { it.totalSuccesses - it.totalFailures }
            .map { it.toNativeProvider() }
    }

    /** Returns quarantined records whose cooldown has expired so a background probe can re-check them. */
    fun dueForReprobe(limit: Int = 5): List<DynamicServerRecord> {
        val now = clock()
        return records.values
            .filter { it.parsedState() == State.QUARANTINED && it.isCooldownExpired(now) }
            .sortedBy { it.quarantineUntilMs }
            .take(limit)
    }

    fun status(): PoolStatus {
        var active = 0
        var degraded = 0
        var standby = 0
        var quarantined = 0
        val now = clock()
        for (r in records.values) {
            when (r.parsedState()) {
                State.ACTIVE -> active++
                State.DEGRADED -> degraded++
                State.STANDBY -> standby++
                State.QUARANTINED -> if (r.isCooldownExpired(now)) standby++ else quarantined++
            }
        }
        return PoolStatus(active, degraded, standby, quarantined, swapCount)
    }

    fun statusSummary(): String {
        val s = status()
        return "active=${s.active} degraded=${s.degraded} standby=${s.standby} quarantined=${s.quarantined} swaps=${s.totalSwaps}"
    }

    private fun autoReplenishLocked(reason: String): DynamicServerRecord? {
        val now = clock()
        var firstPromoted: DynamicServerRecord? = null
        while (true) {
            val liveActiveCount = records.values.count {
                val st = it.parsedState()
                st == State.ACTIVE || st == State.DEGRADED
            }
            if (liveActiveCount >= minActive) break

            val candidate = records.values
                .filter { r ->
                    val st = r.parsedState()
                    (st == State.STANDBY || (st == State.QUARANTINED && r.isCooldownExpired(now))) &&
                        !isKnownBrokenStandby(r)
                }
                .sortedWith(
                    compareByDescending<DynamicServerRecord> { tierRank(it.tier) }
                        .thenByDescending { it.totalSuccesses }
                        .thenBy { it.totalFailures }
                )
                .firstOrNull() ?: break

            val promoted = candidate.copy(
                state = State.ACTIVE.name,
                consecutiveFailures = 0,
                quarantineUntilMs = 0L,
                lastReason = "auto-promoted ($reason)",
                lastCheckedMs = now
            )
            records[promoted.id] = promoted
            swapCount++
            if (firstPromoted == null) firstPromoted = promoted
        }
        if (firstPromoted != null) {
            DiagTrace.logStage(
                engine = "DYNAMIC_POOL",
                target = firstPromoted.id,
                status = "AUTO_ADDED",
                why = "replenished toward minActive=$minActive ($reason)",
                action = "PROMOTE_FROM_STANDBY",
                extra = statusSummary()
            )
        }
        return firstPromoted
    }

    private fun tierRank(tier: String): Int = when (tier.uppercase()) {
        "S" -> 4
        "A" -> 3
        "B" -> 2
        else -> 1
    }

    /**
     * Prevents auto-promoting retired DNS, parked ad-redirect, Cloudflare-walled,
     * or HTTP-403 standby servers straight back into the active burst (where they
     * only waste WebView slots and 30-second timeouts).
     */
    private fun isKnownBrokenStandby(r: DynamicServerRecord): Boolean {
        val text = (r.name + " " + r.lastReason).lowercase()
        return listOf("retired dns", "standby", "parked ad", "cf turnstile", "http 403", "decoy").any { it in text }
    }

    fun allRecords(): List<DynamicServerRecord> = records.values.sortedBy { it.id }

    /** Installs or promotes a live backup server discovered by the Supabase AI backend. */
    fun installActive(record: DynamicServerRecord) {
        val active = record.copy(
            state = State.ACTIVE.name,
            quarantineUntilMs = 0L,
            lastCheckedMs = clock()
        )
        records[active.id] = active
        persist()
        DiagTrace.log("DYNAMIC_POOL", "supabase_ai installed active=${active.id} (${active.name}) reason=${active.lastReason}")
    }

    fun reset() {
        records.clear()
        swapCount = 0
        persist()
    }
}
