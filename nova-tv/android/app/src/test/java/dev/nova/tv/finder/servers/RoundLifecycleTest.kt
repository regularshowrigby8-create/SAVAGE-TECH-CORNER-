package dev.nova.tv.finder.servers

import dev.nova.tv.finder.finderAttempt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/** Runs against the application's declared coroutine dependency in both flavors. */
class RoundLifecycleTest {
    @Test
    fun `clean installation creates the ledger and only settles once`() {
        val directory = Files.createTempDirectory("nova-ledger-test-").toFile()
        try {
            val file = File(directory, "finder/rounds/first.log")
            RoundLog(file, "first").use { log ->
                val ticket = log.enter("example.org", Source.LISTICLE)
                ticket.resolve(Outcome.NO_EMBEDS, "detail\twith\r\ncontrols")
                ticket.resolve(Outcome.ACCEPT_SITE)
                ticket.close()
                log.audit()
                assertEquals(1, log.snapshot().values.sum())
            }
            assertEquals(1, file.readLines().size)
            assertEquals(5, file.readLines().single().split('\t').size)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `empty frontier terminates instead of spinning`() = runBlocking {
        var polls = 0
        RoundScheduler().run(1_000, 10_000, next = { polls++; null }, full = { false }) {}
        assertTrue("unexpected repeated polls: $polls", polls <= 2)
    }

    @Test
    fun `fresh work cannot queue thousands of jobs beyond its budget`() = runBlocking {
        var offered = 0
        RoundScheduler().run(100, 80, next = {
            Candidate("https://site${offered++}.example", Source.LISTICLE)
        }, full = { false }) { delay(1_000) }
        assertTrue("unbounded fresh queue: $offered", offered <= RoundScheduler.FRESH_LIMIT + 1)
    }

    @Test
    fun `concurrent rounds cannot overlap mutable finder state`() = runBlocking {
        val scheduler = RoundScheduler()
        val active = AtomicInteger()
        val peak = AtomicInteger()
        suspend fun round() {
            scheduler.run(2_000, 1, next = {
                Candidate("https://site.example", Source.LISTICLE)
            }, full = { false }) {
                val count = active.incrementAndGet()
                peak.updateAndGet { previous -> maxOf(previous, count) }
                try {
                    delay(25)
                } finally {
                    active.decrementAndGet()
                }
            }
        }
        val first = async { round() }
        val second = async { round() }
        first.await()
        second.await()
        assertEquals(1, peak.get())
    }

    @Test(expected = CancellationException::class)
    fun `cancellation is not an empty provider result`() {
        finderAttempt<Unit> { throw CancellationException("cancelled") }
    }
}
