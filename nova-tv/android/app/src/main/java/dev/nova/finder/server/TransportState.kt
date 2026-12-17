package dev.nova.finder.server

import java.util.concurrent.ConcurrentHashMap

class CircuitBreaker {

    private data class State(val fails: Int, val until: Long)

    private val states = ConcurrentHashMap<String, State>()

    fun allowed(host: String): Boolean {
        val s = states[host] ?: return true
        if (s.fails < 3) return true
        return System.currentTimeMillis() >= s.until
    }

    fun cooldownMs(host: String): Long {
        val s = states[host] ?: return 0
        return (s.until - System.currentTimeMillis()).coerceAtLeast(0)
    }

    fun fail(host: String) {
        val prev = states[host]?.fails ?: 0
        val n = prev + 1
        val backoff = if (n < 3) 0L else 60_000L shl (n - 3).coerceAtMost(4)
        states[host] = State(n, System.currentTimeMillis() + backoff)
    }

    fun ok(host: String) { states.remove(host) }
}
