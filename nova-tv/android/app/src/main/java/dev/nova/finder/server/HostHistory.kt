package dev.nova.finder.server

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class HostHistory(private val dir: File) {

    private val hosts = ConcurrentHashMap<String, MutableList<String>>()
    private val tlds = ConcurrentHashMap<String, MutableList<String>>()
    private val pending = AtomicBoolean(false)

    private val file = File(dir.apply { mkdirs() }, "history.json")

    init { load() }

    fun record(label: String, host: String, ok: Boolean) {
        val bare = host.substringAfterLast('.', "")
        if (bare.isNotBlank()) push(tlds, label, bare, ok)
        push(hosts, label, host, ok)
        if (pending.compareAndSet(false, true)) {
            Thread {
                try { Thread.sleep(400) } catch (_: InterruptedException) {}
                pending.set(false)
                flush()
            }.start()
        }
    }

    fun hostsFor(label: String): List<String> = hosts[label].orEmpty().toList()

    fun tldsFor(label: String): List<String> = tlds[label].orEmpty().toList()

    private fun push(map: ConcurrentHashMap<String, MutableList<String>>, label: String, value: String, ok: Boolean) {
        val list = map.getOrPut(label) { java.util.Collections.synchronizedList(mutableListOf()) }
        synchronized(list) {
            val at = if (ok) 0 else list.size
            if (!list.contains(value)) list.add(at, value)
            while (list.size > CAP) list.removeAt(list.size - 1)
        }
    }

    fun load() {
        if (!file.exists()) return
        runCatching {
            val root = JSONObject(file.readText())
            for (key in root.keys()) {
                root.optJSONArray(key)?.let { arr ->
                    val target = hosts.getOrPut(key) { java.util.Collections.synchronizedList(mutableListOf()) }
                    for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { target += it }
                }
            }
        }
    }

    fun flush() {
        val root = JSONObject()
        for ((k, v) in hosts) root.put(k, JSONArray(v.toList()))
        runCatching { file.writeText(root.toString()) }
    }

    private companion object { const val CAP = 20 }
}
