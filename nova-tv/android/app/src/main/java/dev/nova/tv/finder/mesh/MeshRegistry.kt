package dev.nova.tv.finder.mesh

import dev.nova.tv.finder.mesh.systems.InternetArchiveSystem
import dev.nova.tv.finder.mesh.systems.LibriVoxSystem
import dev.nova.tv.finder.mesh.systems.PeerTubeSystem
import dev.nova.tv.finder.mesh.systems.WikimediaSystem

/**
 * The mesh's system list (`nova-source-mesh-52-systems.md`).
 *
 * Implemented here: the four credential-free systems of group D that each use a
 * different mechanic — a movie archive index, a MediaWiki file search, a
 * federated video index, and a public-domain audio catalogue. The remaining
 * groups (A local, B LAN, C sync, E feeds, F plugins, G expansion) are stage 2+:
 * every one of them needs either a device permission, a user credential, or a
 * signing story, and a system that cannot answer must not be registered as if
 * it could.
 *
 * Nothing outside this file knows how many systems there are. Adding one is a
 * line here plus its own class, and the supervisor picks it up with its own
 * share and its own timeout.
 */
object MeshRegistry {
    fun default(): List<SourceSystem> = listOf(
        InternetArchiveSystem(),
        WikimediaSystem(),
        PeerTubeSystem(),
        LibriVoxSystem()
    )
}
