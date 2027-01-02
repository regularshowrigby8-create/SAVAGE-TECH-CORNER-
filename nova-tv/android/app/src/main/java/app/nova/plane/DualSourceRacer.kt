package app.nova.plane

import app.nova.plane.race.MediaKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import java.util.concurrent.ConcurrentHashMap

/**
 * Competing Dual-System Racer: runs System A (existing `SourceEngine` /
 * `SourceEngineOrchestrator`) and System B (`app.nova.plane` zero-probe plane)
 * head-to-head on every title open.
 *
 * - Whichever system produces a usable target FIRST emits immediately.
 * - The other system keeps running right beside it, feeding unique backups.
 * - Shared canonical `MediaKey.hash64` collapses identical upstream CDNs while
 *   keeping distinct servers/mirrors from both systems available.
 */
object DualSourceRacer {
    enum class Winner { SYSTEM_A_LEGACY, SYSTEM_B_PLANE }

    data class Emitted<T>(val winner: Winner, val value: T, val elapsedMs: Long)

    fun <T> race(
        systemA: Flow<T>,
        systemB: Flow<T>,
        urlOf: (T) -> String?
    ): Flow<Emitted<T>> = channelFlow {
        val startedMs = System.currentTimeMillis()
        val seen = ConcurrentHashMap.newKeySet<Long>()
        supervisorScope {
            launch {
                systemA.collect { item ->
                    val url = urlOf(item)
                    val key = if (!url.isNullOrBlank()) MediaKey.hash64(url) else item.hashCode().toLong()
                    if (seen.add(key)) {
                        send(Emitted(Winner.SYSTEM_A_LEGACY, item, System.currentTimeMillis() - startedMs))
                    }
                }
            }
            launch {
                systemB.collect { item ->
                    val url = urlOf(item)
                    val key = if (!url.isNullOrBlank()) MediaKey.hash64(url) else item.hashCode().toLong()
                    if (seen.add(key)) {
                        send(Emitted(Winner.SYSTEM_B_PLANE, item, System.currentTimeMillis() - startedMs))
                    }
                }
            }
        }
    }
}
