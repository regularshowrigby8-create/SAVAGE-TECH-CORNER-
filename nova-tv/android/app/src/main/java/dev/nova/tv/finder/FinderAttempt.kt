package dev.nova.tv.finder

import kotlinx.coroutines.CancellationException

/**
 * Capture an ordinary provider failure while preserving structured cancellation.
 * Kotlin's runCatching catches Throwable, including cancellation and fatal JVM
 * errors. Turning either into an empty list hides a terminated harvest.
 */
inline fun <T> finderAttempt(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Exception) {
    Result.failure(failure)
}
