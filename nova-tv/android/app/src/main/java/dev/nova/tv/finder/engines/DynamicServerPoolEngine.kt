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
    /**
     * Hard ceiling on ACTIVE+DEGRADED. Growth is what made ranking worse: the
     * trace reached `active=136` (plus degraded) mid-resolve, and 136 slots of
     * mostly-mirror sniff hosts crowd out the four fast API families. The floor
     * stays [minActive]; the ceiling keeps the pool from becoming a directory.
     */
    private val maxActive: Int = 140,
    private val dnsQuarantineThreshold: Int = 2,
    private val hardFailQuarantineThreshold: Int = 3,
    private val dnsCooldownMs: Long = 6L * 60 * 60 * 1000L,
    private val softCooldownMs: Long = 30L * 60 * 1000L,
    private val clock: () -> Long = { System.currentTimeMillis() },
    val capacity: Int = DEFAULT_CAPACITY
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
        val records: List<DynamicServerRecord> = emptyList(),
        val removedIds: Set<String> = emptySet()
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
    private val removedIds = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var swapCount = 0

    init {
        load()
    }

    private fun load() {
        val raw = store.read() ?: return
        val snap = runCatching { json.decodeFromString<Snapshot>(raw) }.getOrNull() ?: return
        snap.records.forEach { records[it.id] = it }
        removedIds.addAll(snap.removedIds)
    }

    private fun persist() {
        synchronized(records) {
            runCatching {
                val snap = Snapshot(
                    records = records.values.sortedBy { it.id },
                    removedIds = removedIds.toSet()
                )
                store.write(json.encodeToString(snap))
            }
        }
    }

    /** Seeds built-in active and standby providers without clobbering learned health state. */
    fun seedFromRoster(activeProviders: List<NativeProvider>, standbyRecords: List<DynamicServerRecord>) {
        val now = clock()
        var changed = false
        for (p in activeProviders) {
            if (!records.containsKey(p.id) && !removedIds.contains(p.id) && records.size < capacity) {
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
            if (!records.containsKey(s.id) && !removedIds.contains(s.id) && records.size < capacity) {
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
            val id = e.id.trim()
            val resolvedHome = e.homeUrl.ifBlank { e.home }.trim()
            val resolvedMovie = e.movieTemplate.ifBlank { e.movie }.trim()
            val resolvedTv = e.tvTemplate.ifBlank { e.tv }.trim()
            if (id.isBlank() || removedIds.contains(id) || resolvedHome.isBlank() ||
                !resolvedHome.startsWith("https://")
            ) continue
            if (resolvedMovie.isBlank() && resolvedTv.isBlank()) continue
            if (!records.containsKey(id)) {
                if (records.size >= capacity) continue
                records[id] = DynamicServerRecord(
                    id = id,
                    name = e.name.ifBlank { id },
                    homeUrl = resolvedHome,
                    movieTemplate = resolvedMovie,
                    tvTemplate = resolvedTv,
                    family = e.family.ifBlank { id.substringBefore('-') },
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
            demoteSurplusLocked(reason = "feed_ingest")
            persist()
        }
        return added
    }

    /** Records a live success for [id]; promotes recovered standby/degraded hosts back to ACTIVE. */
    fun recordSuccess(id: String, latencyMs: Long, detail: String = "ok") {
        if (removedIds.contains(id)) return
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
        if (removedIds.contains(id)) return null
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
                // "NO_STANDBY_LEFT" was printed while standby=218: say what
                // actually happened.
                action = when {
                    promoted != null -> "SWAP->${promoted.id}"
                    status().standby == 0 -> "NO_STANDBY_LEFT"
                    else -> "NO_ELIGIBLE_STANDBY"
                },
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
        if (removedIds.contains(id)) return false
        val r = records[id] ?: return false
        return r.parsedState() == State.QUARANTINED && !r.isCooldownExpired(clock())
    }

    /** Returns any dynamically promoted providers not already in [baseRoster]. */
    fun promotedExtras(baseIds: Set<String>): List<NativeProvider> {
        val now = clock()
        return records.values
            .filter { r ->
                r.id !in baseIds && !removedIds.contains(r.id) &&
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
            .filter { !removedIds.contains(it.id) && it.parsedState() == State.QUARANTINED && it.isCooldownExpired(now) }
            .sortedBy { it.quarantineUntilMs }
            .take(limit)
    }

    /**
     * Keeps the active burst at [maxActive] by sending the worst surplus back to
     * standby — lowest tier first, then most failures, then lowest successes.
     * Mirrors of one family are demoted before a second family is touched, so
     * ten VidSrc mirrors can never occupy ten slots.
     */
    private fun demoteSurplusLocked(reason: String) {
        fun liveActive(): List<DynamicServerRecord> = records.values.filter {
            !removedIds.contains(it.id) &&
                (it.parsedState() == State.ACTIVE || it.parsedState() == State.DEGRADED)
        }
        var live = liveActive()
        if (live.size <= maxActive) return
        val byFamily = live.groupBy { it.family.ifBlank { it.id.substringBefore('-') } }
        val demoted = ArrayList<String>()
        // First pass: families that hold more than [FAMILY_ACTIVE_CAP] actives.
        for ((family, members) in byFamily) {
            if (live.size <= maxActive) break
            if (members.size <= FAMILY_ACTIVE_CAP) continue
            val surplus = members
                .sortedWith(
                    compareBy<DynamicServerRecord> { tierRank(it.tier) }
                        .thenByDescending { it.totalFailures }
                        .thenBy { it.totalSuccesses }
                )
                .take(members.size - FAMILY_ACTIVE_CAP)
            for (r in surplus) {
                if (live.size <= maxActive) break
                records[r.id] = r.copy(state = State.STANDBY.name, lastReason = "demoted surplus ($reason)")
                live = liveActive()
                demoted += "${r.id}($family)"
            }
        }
        // Second pass: still over the ceiling — demote the worst rows overall.
        while (live.size > maxActive) {
            val worst = live.minWithOrNull(
                compareBy<DynamicServerRecord> { tierRank(it.tier) }
                    .thenByDescending { it.totalFailures }
                    .thenBy { it.totalSuccesses }
            ) ?: break
            records[worst.id] = worst.copy(state = State.STANDBY.name, lastReason = "demoted surplus ($reason)")
            demoted += worst.id
            live = liveActive()
        }
        if (demoted.isNotEmpty()) {
            DiagTrace.log(
                "DYNAMIC_POOL",
                "ceiling maxActive=$maxActive demoted=" + demoted.size + " (" + reason + ") kept=" + live.size
            )
        }
    }

    fun status(): PoolStatus {
        var active = 0
        var degraded = 0
        var standby = 0
        var quarantined = 0
        val now = clock()
        for (r in records.values) {
            if (removedIds.contains(r.id)) continue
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
                !removedIds.contains(it.id) && (it.parsedState() == State.ACTIVE || it.parsedState() == State.DEGRADED)
            }
            if (liveActiveCount >= minActive) break

            val candidate = records.values
                .filter { r ->
                    val st = r.parsedState()
                    !removedIds.contains(r.id) &&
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

    /** True when a user removed this server; automatic discovery must not undo it. */
    fun isRemoved(id: String): Boolean = removedIds.contains(id)

    /** Removes a server from every active/promotion path while retaining its tombstone. */
    fun remove(id: String) {
        if (id.isBlank()) return
        removedIds += id
        persist()
    }

    /** Explicitly restores a previously removed server. */
    fun restore(id: String) {
        removedIds.remove(id)
        persist()
    }

    fun restoreAll() {
        removedIds.clear()
        persist()
    }

    /** Installs or promotes a live backup server without reviving a user removal. */
    /**
     * Anchor promotion: one row per anchor family is lifted to ACTIVE at boot,
     * so the ten wide-catalogue families are resident before the first title is
     * opened rather than waiting for a health cycle to notice them.
     *
     * Two rows per family at most: the mirrors of one family are one backend, and
     * promoting eighteen `vidsrc` mirrors would recreate exactly the crowding the
     * ceiling exists to prevent.
     */
    fun promoteAnchorFamilies(families: List<String>, perFamily: Int = 2): Int {
        if (families.isEmpty()) return 0
        var promoted = 0
        synchronized(records) {
            for (family in families) {
                val wanted = families.indexOf(family)
                val members = records.values
                    .filter { r ->
                        !removedIds.contains(r.id) &&
                            r.parsedState() != State.ACTIVE &&
                            dev.nova.tv.finder.website.AnchorFleet.normalize(r.family.ifBlank { r.id }) == family
                    }
                    .sortedWith(
                        compareBy<DynamicServerRecord> { tierRank(it.tier) }
                            .thenByDescending { it.totalSuccesses }
                            .thenBy { it.totalFailures }
                    )
                    .take(perFamily)
                for (r in members) {
                    records[r.id] = r.copy(
                        state = State.ACTIVE.name,
                        lastReason = "anchor#${wanted + 1} $family",
                        quarantineUntilMs = 0L
                    )
                    promoted++
                }
            }
        }
        if (promoted > 0) {
            // The anchor gives a family a slot; the ceiling still decides how
            // many slots exist in total.
            demoteSurplusLocked(reason = "anchor_promote")
            DiagTrace.log(
                "DYNAMIC_POOL",
                "anchor promotion families=" + families.size + " rows=" + promoted + " " + statusSummary()
            )
        }
        return promoted
    }

    fun installActive(record: DynamicServerRecord) {
        if (installActiveBatch(listOf(record)) > 0) {
            DiagTrace.log("DYNAMIC_POOL", "installed active=${record.id} (${record.name}) reason=${record.lastReason}")
        // AI installs were the growth path (120 -> 136 mid-resolve): every
        // install now pays the ceiling and the per-family cap.
        demoteSurplusLocked(reason = "install:${record.id}")
        }
    }

    /** Installs a discovery wave with one persistence write instead of one write per row. */
    fun installActiveBatch(incoming: List<DynamicServerRecord>): Int {
        val installed = synchronized(records) {
            var count = 0
            for (record in incoming) {
                if (removedIds.contains(record.id)) continue
                if (!records.containsKey(record.id) && records.size >= capacity) continue
                val active = record.copy(
                    state = State.ACTIVE.name,
                    quarantineUntilMs = 0L,
                    lastCheckedMs = clock()
                )
                records[active.id] = active
                count++
            }
            count
        }
        if (installed > 0) persist()
        return installed
    }

    fun reset() {
        records.clear()
        removedIds.clear()
        swapCount = 0
        persist()
    }

    companion object {
        const val DEFAULT_CAPACITY = 10_000
        /** Max simultaneously active rows from one family (mirrors are one backend). */
        const val FAMILY_ACTIVE_CAP = 4
    }
}
