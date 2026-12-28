package dev.nova.addon.player

import dev.nova.addon.AddonStream

/**
 * Lightweight, zero-coupling bridge between the isolated `dev.nova.addon` lane
 * and the main app's Arvio-based `NovaPlayer` (with `FragmentPreloader`,
 * `BufferingOverlay`, `StreamProbe`, gestures, PiP, Speed, and SubtitleStyle).
 *
 * ZERO imports from `dev.nova.tv.*`.
 */
object AddonServerBridge {
    data class ServerOption(
        val index: Int,
        val label: String,
        val detail: String = "Server",
        val isPlaying: Boolean = false
    )

    @Volatile
    var serverOptions: List<ServerOption> = emptyList()

    @Volatile
    var activeTitleKey: String = ""

    @Volatile
    var onSwitchToServer: ((serverIndex: Int, positionMs: Long) -> Unit)? = null

    /**
     * Registered by the main TV / Mobile shell so tapping any addon source
     * plays directly inside the real Arvio-based `NovaPlayer` (with preload,
     * buffering ring, gestures, PiP, quality/audio/subtitle panels, and
     * seamless in-player `Servers | Addons` switching) — returning `true`
     * when handled so no separate Activity is launched.
     */
    @Volatile
    var onPlayAddonStreams: ((
        title: String,
        streams: List<AddonStream>,
        startIndex: Int,
        startPositionMs: Long
    ) -> Boolean)? = null

    fun registerServers(
        titleKey: String,
        servers: List<ServerOption>,
        switchAction: (serverIndex: Int, positionMs: Long) -> Unit
    ) {
        activeTitleKey = titleKey
        serverOptions = servers
        onSwitchToServer = switchAction
    }

    fun clear() {
        serverOptions = emptyList()
        activeTitleKey = ""
        onSwitchToServer = null
    }
}
