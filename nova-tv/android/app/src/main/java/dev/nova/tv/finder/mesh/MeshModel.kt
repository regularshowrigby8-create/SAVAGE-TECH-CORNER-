package dev.nova.tv.finder.mesh

import dev.nova.tv.data.model.SubtitleRef
import dev.nova.tv.finder.TitleRequest

/**
 * The mesh contract (`nova-source-mesh-52-systems.md`).
 *
 * The mesh is **one producer among several** — it sits next to the play-first
 * lane, the legacy sweep, SourceFountain and AddonFinder, and it is allowed to
 * be slow, empty or disabled without any of them noticing. Inside itself the
 * mesh is 52 systems; between itself and the rest of the app there is exactly
 * one contract: a [MeshCandidate] list that somebody may or may not read.
 *
 * The rule the spec states and this file keeps: **no common discovery method**.
 * Every system answers "where can this title come from" with its own protocol.
 */
enum class Tier {
    /** Answers in well under a second, no network round trip worth counting. */
    INSTANT,
    /** One request, indexed catalogue, expected to answer first. */
    PRIMARY,
    /** Expensive; starts small at t=0 and ramps while families are scarce. */
    RAMP,
    /** Starts late, runs long, keeps the reservoir fed after the first frame. */
    BACKGROUND,
    /** Post-acquisition work: expansion, verification, prefetch. */
    PIPELINE
}

/** A system's identity; the slug is what DiagTrace prints. */
data class SystemId(val slug: String) {
    override fun toString(): String = slug
}

/**
 * One thing a system found. Deliberately not `dev.nova.tv.data.model.Stream`:
 * a system knows a URL, a family and a label, and the seam converts. That keeps
 * every system testable as a JVM unit test with no Android model in scope.
 */
data class MeshCandidate(
    val url: String,
    val system: SystemId,
    /** Backend identity, not host: ten mirrors of one CDN are one family. */
    val familyKey: String,
    val label: String,
    val qualityHint: String = "",
    val headers: Map<String, String> = emptyMap(),
    val subtitles: List<SubtitleRef> = emptyList(),
    val expiresAtMs: Long = 0L,
    /** Set by a PIPELINE system (S50) after a segment probe, never assumed. */
    val verified: Boolean = false
)

/** What one system did in one session — the unit of the supervisor's reallocation. */
data class MeshYield(
    val system: SystemId,
    val checks: Int = 0,
    /** Candidates emitted. */
    val emitted: Int = 0,
    /** Distinct families those candidates introduced. */
    val families: Int = 0,
    val elapsedMs: Long = 0L,
    val sharePermits: Int = 0,
    val reason: String = ""
)

/**
 * A source system. Nothing here may suspend forever: the supervisor wraps
 * [run] in its own timeout and cancels it, so a system that hangs costs its
 * own share and nothing else.
 */
interface SourceSystem {
    val id: SystemId
    val tier: Tier
    /** Relative pull in the share allocation, before yield is measured. */
    val weight: Int get() = 1
    /**
     * False when the system needs credentials or a device permission the user
     * has not granted. Unconfigured systems stay registered and show as
     * `skipped=setup` in the log — they are not silently deleted.
     */
    fun configured(): Boolean = true

    /** True when this title is even addressable by this mechanic. */
    fun supports(request: TitleRequest): Boolean = true

    suspend fun run(request: TitleRequest, gate: DynamicGate, sink: MeshSink)
}

/**
 * The only shared contract, as the spec puts it: without one emission path
 * there is no integration, only 52 separate apps.
 */
interface MeshSink {
    /** Emit; dedupe, family counting and ordering are the reservoir's job. */
    suspend fun emit(system: SystemId, candidates: List<MeshCandidate>)

    /** One candidate, when a system finds them one at a time. */
    suspend fun candidate(url: String, from: SystemId, label: String, familyKey: String = "") {
        emit(from, listOf(MeshCandidate(url = url, system = from, familyKey = familyKey.ifBlank { url }, label = label)))
    }

    /** Count work done, so cheap-but-useful and expensive-but-useless are distinguishable. */
    fun checked(system: SystemId, n: Int = 1)

    /** Distinct families in the reservoir right now (the ramp trigger). */
    fun families(): Int
}
