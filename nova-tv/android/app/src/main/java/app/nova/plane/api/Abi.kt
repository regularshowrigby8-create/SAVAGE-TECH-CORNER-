package app.nova.plane.api

import kotlinx.serialization.Serializable

/**
 * Pure Kotlin ABI for the Nova Source Plane (zero Android / Media3 imports).
 *
 * System B (`app.nova.plane`) competes directly alongside the existing
 * `SourceEngine` / `SourceEngineOrchestrator` stack (System A): whichever
 * produces a playable target first wins playback while the other keeps filling
 * the backup queue.
 */
@JvmInline
@Serializable
value class SourceId(val v: String)

@JvmInline
@Serializable
value class FamilyId(val v: String)

enum class IdSpace(val code: Int) {
    TMDB(0),
    IMDB(1),
    TITLEKEY(2);

    companion object {
        fun fromCode(code: Int): IdSpace? = entries.firstOrNull { it.code == code }
    }
}

enum class MediaType(val bit: Int) {
    MOVIE(0x1),
    TV(0x2)
}

enum class Verdict(val code: Int) {
    UNPROBED(0),
    OK(1),
    REFUSED(2),
    CHALLENGE(3),
    NO_MEDIA(4),
    PARKED(5),
    DNS(6),
    NOT_FOUND(7),
    AUTH(8);

    companion object {
        fun fromCode(code: Int): Verdict = entries.firstOrNull { it.code == code } ?: UNPROBED
    }
}

/**
 * Failure class splitting (§11.4 of nova-source-plane.md):
 * decides whether a lane aborts at 700ms, 2.5s, demotes to Iframe, or burns budget.
 */
enum class FailureClass {
    IMMEDIATE_FAIL,
    SLOW_FAIL,
    CHALLENGE,
    BURN
}

enum class DeliveryKind(val code: Int) {
    DIRECT(0),
    IFRAME(1),
    CHAIN(2),
    DEFERRED(3);

    companion object {
        fun fromCode(code: Int): DeliveryKind = entries.firstOrNull { it.code == code } ?: DIRECT
    }
}

@Serializable
sealed interface Delivery {
    @Serializable
    data object Direct : Delivery

    @Serializable
    data object Iframe : Delivery

    @Serializable
    data object Chain : Delivery

    @Serializable
    data object Deferred : Delivery
}

fun DeliveryKind.toDelivery(): Delivery = when (this) {
    DeliveryKind.DIRECT -> Delivery.Direct
    DeliveryKind.IFRAME -> Delivery.Iframe
    DeliveryKind.CHAIN -> Delivery.Chain
    DeliveryKind.DEFERRED -> Delivery.Deferred
}

@Serializable
data class IdBag(
    val tmdbId: Int,
    val type: MediaType,
    val imdb: String? = null,
    val tvdb: Int? = null,
    val title: String = "",
    val year: Int? = null,
    val builtAt: Long = 0L
) {
    fun idFor(space: IdSpace): String? = when (space) {
        IdSpace.TMDB -> tmdbId.takeIf { it > 0 }?.toString()
        IdSpace.IMDB -> imdb?.takeIf { it.isNotBlank() }
        IdSpace.TITLEKEY -> title.trim().takeIf { it.isNotBlank() }?.let { "${it.lowercase()}|${year ?: 0}" }
    }
}

data class PlayRequest(
    val bag: IdBag,
    val season: Int? = null,
    val episode: Int? = null,
    val maxCandidates: Int = 400
)

@Serializable
data class PlaybackTarget(
    val source: SourceId,
    val family: FamilyId,
    val label: String,
    val delivery: Delivery,
    val mediaUrl: String? = null,
    val pageUrl: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val height: Int = 0,
    val weight: Int = 0,
    val expiresAt: Long = 0L,
    val meta: Map<String, String> = emptyMap()
) {
    fun isExpired(nowMs: Long, marginMs: Long = 30_000L): Boolean =
        expiresAt > 0L && nowMs >= (expiresAt - marginMs)
}

enum class Outcome {
    PLAYING,
    STALLED,
    CODEC_REFUSED,
    GEO_REFUSED,
    DEAD,
    USER_SKIPPED
}

interface PreparedStream {
    val target: PlaybackTarget
    val firstFrame: kotlinx.coroutines.Deferred<Unit>
}

interface PlaybackBridge {
    suspend fun prepare(target: PlaybackTarget, scope: kotlinx.coroutines.CoroutineScope): PreparedStream
    fun play(prepared: PreparedStream)
    fun release(prepared: PreparedStream)
}

/** Tuning profile per device class (§10.1 / §20). */
data class DeviceProfile(
    val maxLanes: Int,
    val minLanes: Int = 4,
    val warmBuffer: Int = 3,
    val stopIssuing: Int = 24,
    val failWindowMs: Long = 6_500L,
    val earlyAbandonMs: Long = 700L,
    val slowFailMs: Long = 2_500L
) {
    companion object {
        val TV = DeviceProfile(maxLanes = 12, minLanes = 4, warmBuffer = 3, stopIssuing = 24)
        val PHONE = DeviceProfile(maxLanes = 16, minLanes = 4, warmBuffer = 3, stopIssuing = 32)
    }
}

/** Lightweight boot marker utility (zero external dependencies). */
object BootTrace {
    @Volatile var planeReadyMs: Long = -1L; private set
    @Volatile var packRowCount: Int = 0; private set
    @Volatile var packFamilyCount: Int = 0; private set
    @Volatile var degradedReason: String? = null; private set

    fun markReady(elapsedMs: Long, rows: Int, families: Int) {
        planeReadyMs = elapsedMs
        packRowCount = rows
        packFamilyCount = families
        degradedReason = null
    }

    fun markDegraded(reason: String) {
        degradedReason = reason
    }
}
