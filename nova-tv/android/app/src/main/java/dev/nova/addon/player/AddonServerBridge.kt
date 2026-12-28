package dev.nova.addon.player

/**
 * Lightweight, zero-coupling bridge allowing the standalone [AddonPlayerActivity]
 * and the main Server player to show BOTH `Servers` and `Addons` tabs inside
 * their player Sources drawer and switch seamlessly at the current position.
 *
 * ZERO imports from `dev.nova.tv.*` — the main app registers the active server
 * list and switch lambda right before opening addons or the addon player.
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
