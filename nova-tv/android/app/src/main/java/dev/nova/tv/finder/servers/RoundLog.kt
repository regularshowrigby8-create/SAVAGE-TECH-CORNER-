package dev.nova.tv.finder.servers

import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Append-only terminal-outcome ledger. Closing an unresolved ticket records
 * UNRECORDED and makes [audit] fail rather than treating missing work as success.
 *
 * A normal exception/cancellation can close a ticket; SIGKILL or power loss
 * cannot run cleanup. This ledger is not a write-ahead journal and does not
 * claim to reconstruct work interrupted before its terminal record was written.
 */
class RoundLog(
    private val file: File,
    private val roundId: String,
    private val flushEvery: Int = 20
) : Closeable {

    private val lock = Any()
    private val seen = ConcurrentHashMap<String, Byte>()
    private var sequence = 0
    private var entered = 0
    private var settled = 0
    private var closed = false
    private val previousEntries: Int
    private val out: FileOutputStream

    init {
        require(roundId.isNotBlank() && roundId.none { it.isISOControl() }) {
            "round ID must be nonblank and contain no control characters"
        }
        require(flushEvery > 0) { "flushEvery must be positive" }
        val parent = file.absoluteFile.parentFile
        check(parent == null || parent.isDirectory || parent.mkdirs()) {
            "cannot create round-log directory: $parent"
        }
        var previous = 0
        if (file.exists()) {
            file.forEachLine { line ->
                val fields = line.split('\t')
                check(fields.size == 5) { "malformed round-log row in $file" }
                seen[fields[3]] = 1
                if (fields[0] == roundId) {
                    val number = fields[1].toIntOrNull()
                    check(number != null && number > sequence) { "invalid round-log sequence in $file" }
                    check(Outcome.entries.any { it.name == fields[2] }) { "unknown round-log outcome in $file" }
                    sequence = number
                    previous++
                }
            }
        }
        previousEntries = previous
        out = FileOutputStream(file, true)
    }

    fun enter(host: String, source: Source): Ticket = synchronized(lock) {
        check(!closed) { "round log is closed" }
        require(host.isNotBlank() && host.none { it.isISOControl() }) { "invalid ledger host" }
        entered++
        val fresh = seen.putIfAbsent(host, 1) == null
        Ticket(host, source, fresh)
    }

    inner class Ticket internal constructor(
        val host: String,
        private val source: Source,
        private val fresh: Boolean
    ) : Closeable {
        private val done = AtomicBoolean()
        val isNewHost: Boolean get() = fresh
        val from: Source get() = source

        fun resolve(outcome: Outcome, detail: String = "") {
            if (!done.compareAndSet(false, true)) return
            synchronized(lock) {
                check(!closed) { "cannot settle a ticket after closing its log" }
                val safeDetail = detail.map { if (it.isISOControl()) ' ' else it }.joinToString("").take(280)
                val next = sequence + 1
                val line = "$roundId\t$next\t${outcome.name}\t$host\t$safeDetail\n"
                out.write(line.toByteArray(Charsets.UTF_8))
                sequence = next
                settled++
                if (settled % flushEvery == 0) out.flush()
            }
        }

        override fun close() = resolve(Outcome.UNRECORDED)
    }

    fun hosts(): Set<String> = seen.keys.toSet()

    fun snapshot(): Map<Outcome, Int> = synchronized(lock) {
        if (!closed) out.flush()
        val counts = Outcome.entries.associateWith { 0 }.toMutableMap()
        file.forEachLine { line ->
            val fields = line.split('\t')
            check(fields.size == 5) { "malformed round-log row in $file" }
            if (fields[0] == roundId) {
                val outcome = Outcome.valueOf(fields[2])
                counts[outcome] = counts.getValue(outcome) + 1
            }
        }
        counts
    }

    fun audit() = synchronized(lock) {
        check(settled == entered) { "round $roundId has ${entered - settled} unsettled tickets" }
        val counts = snapshot()
        val expected = previousEntries + entered
        check(counts.values.sum() == expected) { "round $roundId ledger count does not match $expected tickets" }
        check(counts.getValue(Outcome.UNRECORDED) == 0) { "round $roundId contains UNRECORDED work" }
    }

    override fun close() = synchronized(lock) {
        if (!closed) {
            try {
                out.flush()
            } finally {
                closed = true
                out.close()
            }
        }
    }
}
