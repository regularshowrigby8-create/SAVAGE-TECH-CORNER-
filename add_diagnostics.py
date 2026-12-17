from pathlib import Path
p=Path('nova-tv/android/app/src/main/java/dev/nova/tv/ui/screens/NovaViewModel.kt')
s=p.read_text()
s=s.replace('data class SeedlessLaneState(\n', '''data class FinderDiagnostic(
    val timestamp: Long = System.currentTimeMillis(),
    val lane: String,
    val stage: String,
    val detail: String
) {
    fun line(): String = "${timestamp} [$lane] $stage: $detail"
}

data class SeedlessLaneState(
''')
s=s.replace('    val seedlessAddons: SeedlessLaneState = SeedlessLaneState()\n', '    val seedlessAddons: SeedlessLaneState = SeedlessLaneState(),\n    val finderDiagnostics: List<FinderDiagnostic> = emptyList()\n')
marker='''    private fun runSeedlessLane(kind: FinderKind) {
'''
methods='''    fun recordFinderDiagnostic(lane: String, stage: String, detail: String) {
        _state.update { it.copy(finderDiagnostics = (it.finderDiagnostics + FinderDiagnostic(lane = lane, stage = stage, detail = detail)).takeLast(300)) }
    }

    fun diagnosticsText(): String = _state.value.finderDiagnostics.joinToString("\\n") { it.line() }

    fun clearFinderDiagnostics() {
        _state.update { it.copy(finderDiagnostics = emptyList()) }
    }

    private fun runSeedlessLane(kind: FinderKind) {
'''
if marker not in s: print('marker missing')
s=s.replace(marker,methods)
s=s.replace('''        val isServer = kind == FinderKind.ZEROPLAY
        val current = if (isServer) _state.value.seedlessServers else _state.value.seedlessAddons
''','''        val isServer = kind == FinderKind.ZEROPLAY
        val lane = if (isServer) "server" else "addon"
        val current = if (isServer) _state.value.seedlessServers else _state.value.seedlessAddons
        recordFinderDiagnostic(lane, "requested", "kind=$kind")
''')
s=s.replace('''        _state.update {
            if (isServer) it.copy(seedlessServers = initial, poolBusy = true)
''','''        recordFinderDiagnostic(lane, "state", "running=true")
        _state.update {
            if (isServer) it.copy(seedlessServers = initial, poolBusy = true)
''')
s=s.replace('''                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) app.startForegroundService(service) else app.startService(service)
                    try {
''','''                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) app.startForegroundService(service) else app.startService(service)
                    recordFinderDiagnostic(lane, "service", "foreground service started")
                    try {
                        recordFinderDiagnostic(lane, "run", "begin budget=${if (isServer) 240000 else 180000}ms")
''')
s=s.replace('''                            val r = app.seedlessServerFinder.run()
                            SeedlessLaneState(added = r.added, probed = r.probed, entered = r.entered)
''','''                            val r = app.seedlessServerFinder.run()
                            recordFinderDiagnostic(lane, "result", "added=${r.added}, probed=${r.probed}, entered=${r.entered}, auditOk=${r.auditOk}, elapsedMs=${r.ms}")
                            SeedlessLaneState(added = r.added, probed = r.probed, entered = r.entered)
''')
s=s.replace('''                            val r = app.seedlessAddonFinder.run()
                            SeedlessLaneState(added = r.addons, probed = r.streamUrls, streams = r.streamUrls, entered = r.entered)
''','''                            val r = app.seedlessAddonFinder.run()
                            recordFinderDiagnostic(lane, "result", "addons=${r.addons}, streamUrls=${r.streamUrls}, entered=${r.entered}, auditOk=${r.auditOk}")
                            SeedlessLaneState(added = r.addons, probed = r.streamUrls, streams = r.streamUrls, entered = r.entered)
''')
s=s.replace('''                    } finally {
                        app.stopService(service)
                    }
''','''                    } finally {
                        recordFinderDiagnostic(lane, "service", "foreground service stopping")
                        app.stopService(service)
                    }
''')
s=s.replace('''            val finished = result.getOrElse { SeedlessLaneState(error = it.message ?: it.javaClass.simpleName) }
''','''            val finished = result.getOrElse {
                recordFinderDiagnostic(lane, "failure", "${it.javaClass.name}: ${it.message}")
                SeedlessLaneState(error = it.message ?: it.javaClass.simpleName)
            }
            if (finished.error == null) recordFinderDiagnostic(lane, "complete", "state=idle added=${finished.added} probed=${finished.probed} streams=${finished.streams}")
''')
p.write_text(s)
