package dev.nova.tv.finder.regressions

import dev.nova.tv.finder.finderAttempt
import dev.nova.tv.finder.servers.Candidate
import kotlinx.coroutines.CancellationException
import dev.nova.tv.finder.servers.Outcome
import dev.nova.tv.finder.servers.RoundScheduler
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicInteger
import dev.nova.tv.finder.servers.RoundLog
import dev.nova.tv.finder.servers.Source
import java.io.File
import java.nio.file.Files

/** Executes the production ledger directly; no Android mocks or network needed. */
fun main(args: Array<String>) {
    val directory = Files.createTempDirectory("nova-round-log-").toFile()
    try {
        when (args.single()) {
            "clean-start" -> {
                val file = File(directory, "finder/rounds/new.log")
                RoundLog(file, "new").use { log ->
                    log.enter("site.example", Source.LISTICLE).use { ticket ->
                        ticket.resolve(Outcome.NO_EMBEDS)
                    }
                    log.audit()
                }
                check(file.isFile) { "clean install must create the round log" }
            }
            "resume" -> {
                val file = File(directory, "round.log")
                repeat(2) { iteration ->
                    RoundLog(file, "same-round").use { log ->
                        log.enter("site$iteration.example", Source.LISTICLE).use { ticket ->
                            ticket.resolve(Outcome.NO_EMBEDS)
                        }
                        log.audit()
                    }
                }
                val sequences = file.readLines().map { it.split('\t')[1].toInt() }
                check(sequences == listOf(1, 2)) { "resumed round must preserve sequence numbers" }
            }
            "escape-detail" -> {
                val file = File(directory, "round.log")
                RoundLog(file, "escape").use { log ->
                    log.enter("site.example", Source.GITHUB).use { ticket ->
                        ticket.resolve(Outcome.DEAD_HTTP, "bad\tfield\r\nforged")
                    }
                    log.audit()
                }
                val rows = file.readLines()
                check(rows.size == 1) { "detail must not inject ledger rows" }
                check(rows.single().split('\t').size == 5) { "detail must not inject ledger columns" }
            }
            "unresolved" -> {
                RoundLog(File(directory, "round.log"), "unresolved").use { log ->
                    log.enter("site.example", Source.LISTICLE).close()
                    val failure = runCatching { log.audit() }.exceptionOrNull()
                    check(failure is IllegalStateException) { "UNRECORDED must fail the audit" }
                }
            }
            "exactly-once" -> {
                RoundLog(File(directory, "round.log"), "once").use { log ->
                    val ticket = log.enter("site.example", Source.LISTICLE)
                    ticket.resolve(Outcome.NO_EMBEDS)
                    ticket.resolve(Outcome.ACCEPT_SITE)
                    ticket.close()
                    log.audit()
                    check(log.snapshot().values.sum() == 1)
                    check(log.snapshot()[Outcome.ACCEPT_SITE] == 0)
                }
            }
            "invalid-config" -> {
                val failure = runCatching {
                    RoundLog(File(directory, "round.log"), "bad", flushEvery = 0).use { log ->
                        log.enter("site.example", Source.LISTICLE).resolve(Outcome.NO_EMBEDS)
                    }
                }.exceptionOrNull()
                check(failure is IllegalArgumentException) { "invalid flush interval must fail before opening the log" }
            }
            "scheduler-dry" -> runBlocking {
                var polls = 0
                RoundScheduler().run(1_000, 10_000, next = { polls++; null }, full = { false }) {}
                check(polls <= 2) { "empty frontier must terminate instead of polling $polls times" }
            }
            "scheduler-budget" -> runBlocking {
                var offered = 0
                val started = System.nanoTime()
                RoundScheduler().run(100, 80, next = {
                    Candidate("https://site${offered++}.example", Source.LISTICLE)
                }, full = { false }) { delay(100) }
                val elapsedMs = (System.nanoTime() - started) / 1_000_000
                check(elapsedMs < 700) { "round budget must cover queued work: ${elapsedMs}ms" }
                check(offered <= 9) { "fresh lane must not queue $offered candidates behind eight workers" }
            }
            "scheduler-ownership" -> runBlocking {
                val scheduler = RoundScheduler()
                val active = AtomicInteger()
                val peak = AtomicInteger()
                suspend fun runOne() {
                    scheduler.run(1_000, 1, next = {
                        Candidate("https://site.example", Source.LISTICLE)
                    }, full = { false }) {
                        val current = active.incrementAndGet()
                        peak.updateAndGet { previous -> maxOf(previous, current) }
                        try {
                            delay(50)
                        } finally {
                            active.decrementAndGet()
                        }
                    }
                }
                val first = async { runOne() }
                val second = async { runOne() }
                first.await()
                second.await()
                check(peak.get() == 1) { "overlapping rounds must not share mutable finder state" }
            }
            "scheduler-recovery" -> runBlocking {
                val scheduler = RoundScheduler()
                var firstOffered = false
                scheduler.run(30, 1, next = {
                    if (firstOffered) null else {
                        firstOffered = true
                        Candidate("https://first.example", Source.LISTICLE)
                    }
                }, full = { false }) { delay(100) }
                var completed = false
                scheduler.run(1_000, 1, next = {
                    Candidate("https://second.example", Source.LISTICLE)
                }, full = { false }) { completed = true }
                check(completed) { "expired round must release its ownership" }
            }
            "cancellation-propagates" -> {
                val cancellation = CancellationException("round cancelled")
                val thrown = runCatching { finderAttempt<Unit> { throw cancellation } }.exceptionOrNull()
                check(thrown === cancellation) { "cancellation must propagate, not become an empty finder result" }
            }
            "fatal-propagates" -> {
                val fatal = AssertionError("broken invariant")
                val thrown = runCatching { finderAttempt<Unit> { throw fatal } }.exceptionOrNull()
                check(thrown === fatal) { "fatal errors must not become recoverable finder results" }
            }
            "recoverable-result" -> {
                val error = java.io.IOException("provider unavailable")
                check(finderAttempt<Unit> { throw error }.exceptionOrNull() === error)
                check(finderAttempt { 42 }.getOrThrow() == 42)
            }
            else -> check(runAdmissionScenario(args.single()) || runVerifierScenario(args.single()) || runEffectivenessScenario(args.single())) { "unknown finder scenario" }
        }
        println("scenario passed: ${args.single()}")
    } finally {
        directory.deleteRecursively()
    }
}
