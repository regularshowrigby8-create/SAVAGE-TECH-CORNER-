package dev.nova.tv.data.repo

import android.content.Context
import android.content.SharedPreferences

/**
 * How many times an addon has failed to answer, remembered across launches.
 *
 * The bug this replaces: `NovaViewModel.refresh()` asked `deadAddons()` once per
 * boot and deleted every addon that missed a single 6 s manifest fetch. On a
 * phone that is a coin toss — the launch trace shows the app paused 700 ms in,
 * the network still warming up, and manifests arriving after the fetch that
 * judged them. One slow radio deleted the viewer's addons, every launch, and the
 * `installDefaults` placeholder fix could not save them because the prune ran
 * straight afterwards and removed the placeholder.
 *
 * A strike ledger turns "it did not answer" into "it has not answered the last
 * three checks, and has been quiet for more than six hours". Even then the addon
 * is *paused*, never deleted: its URL stays installed, its row stays in Manage
 * Addons, and one tap restores it.
 *
 * Encoding is one line per addon (`url \t fails \t lastOk \t lastCheck`) so the
 * ledger is pure Kotlin and testable without Android's `org.json` stubs.
 */
class AddonHealthLedger(
    /** Raw strike blob, so the ledger is testable without Android. */
    private val read: () -> String?,
    private val write: (String?) -> Unit
) {
    constructor(prefs: SharedPreferences) : this(
        { prefs.getString(KEY_STRIKES, null) },
        { raw ->
            if (raw == null) prefs.edit().remove(KEY_STRIKES).apply()
            else prefs.edit().putString(KEY_STRIKES, raw).apply()
        }
    )

    data class Strike(
        val failures: Int = 0,
        val lastOkAt: Long = 0L,
        val lastCheckAt: Long = 0L
    ) {
        val neverAnswered: Boolean get() = lastOkAt == 0L
    }

    fun strike(baseUrl: String): Strike = entries()[key(baseUrl)] ?: Strike()

    /** One probe result. Alive clears the strikes; dead adds one. */
    fun record(baseUrl: String, alive: Boolean, nowMs: Long = System.currentTimeMillis()): Strike {
        val k = key(baseUrl)
        val all = entries().toMutableMap()
        val prev = all[k] ?: Strike()
        val next = if (alive) Strike(0, nowMs, nowMs)
        else Strike(prev.failures + 1, prev.lastOkAt, nowMs)
        all[k] = next
        write(encode(all))
        return next
    }

    /**
     * True only when the addon has missed [MIN_FAILURES] checks *and* has either
     * never answered or has not answered for [QUIET_MS]. A single bad launch can
     * never reach this, and a working addon that blips keeps its place.
     */
    fun shouldPause(baseUrl: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val s = strike(baseUrl)
        if (s.failures < MIN_FAILURES) return false
        if (s.neverAnswered) return true
        return nowMs - s.lastOkAt >= QUIET_MS
    }

    fun forget(baseUrl: String) {
        val all = entries().toMutableMap()
        if (all.remove(key(baseUrl)) != null) write(encode(all))
    }

    fun forgetAll() = write(null)

    /** Diagnostics line: what the ledger believes right now. */
    fun summary(): String {
        val all = entries()
        val pausable = all.keys.count { shouldPause(it) }
        return "ledger=${all.size} pausable=$pausable"
    }

    private fun entries(): Map<String, Strike> =
        parse(read())

    private fun key(baseUrl: String): String =
        baseUrl.trim().substringBefore('?').lowercase().trimEnd('/')

    private fun encode(all: Map<String, Strike>): String =
        all.entries.joinToString("\n") { (k, s) ->
            k + "\t" + s.failures + "\t" + s.lastOkAt + "\t" + s.lastCheckAt
        }

    private fun parse(raw: String?): Map<String, Strike> {
        if (raw.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<String, Strike>()
        raw.lineSequence().forEach { line ->
            if (line.isBlank()) return@forEach
            val parts = line.split('\t')
            if (parts.size < 4) return@forEach
            val fails = parts[1].toIntOrNull() ?: 0
            val ok = parts[2].toLongOrNull() ?: 0L
            val at = parts[3].toLongOrNull() ?: 0L
            out[parts[0]] = Strike(fails, ok, at)
        }
        return out
    }

    companion object {
        private const val PREFS_NAME = "nova_addon_health"
        private const val KEY_STRIKES = "strikes"

        /** Three misses, not one. */
        const val MIN_FAILURES = 3

        /** …and at least six hours since it last answered. */
        const val QUIET_MS = 6L * 60 * 60 * 1000

        fun create(context: Context): AddonHealthLedger =
            AddonHealthLedger(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))
    }
}
