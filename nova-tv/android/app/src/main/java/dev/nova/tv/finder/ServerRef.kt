package dev.nova.tv.finder

import dev.nova.tv.data.model.Stream

/**
 * Instant server refs (§52): the unified entry model behind
 * [SourceSnapshot.entries]. Adapted from the "instant authorized server
 * refs" prototype and hardened against Streamflix Reborn's proven
 * two-operation provider contract (`getServers(id, type)` lists
 * `Video.Server` rows; `getVideo(server)` resolves one picked server
 * through the extractor registry) and CloudStream's `load`/`loadLinks`
 * split:
 *
 *  - **List** (this model): build refs from local state only — the
 *    directory, cached sessions/links, saved bindings. No network, no
 *    probing, no token exchange. Rows exist from the first frame.
 *  - **Resolve**: exchange one listed ref for playable media
 *    (ServerPlaybackEngine for native servers, WebsiteFinder
 *    direct-link extraction for sites/pages). Runs for the picked
 *    server at priority, or for a small warm-up set in the background.
 *  - **Probe**: rank ready media for failover only. It never hides a
 *    row and never gates listing or Play.
 *
 * Caveat (the prototype's one rule): a server that cannot honor the
 * resolve contract FAILS — it becomes a FAILED/UNAVAILABLE row with a
 * reason in diagnostics instead of silently vanishing or blocking the
 * list. Embed-host-only registry domains (§51 EMBED_HOST_ONLY) have no
 * list/resolve contract at all and are never listed as servers.
 */

/** Lifecycle of one listed server ref. */
enum class SourceEntryState {
    /** Known server, not yet checked for this title (the §50 unchecked row). */
    LISTED,

    /** Resolve is in flight for this ref right now. */
    RESOLVING,

    /** Playable media is attached and can start immediately. */
    READY,

    /** Checked: this server does not carry the title/episode. */
    UNAVAILABLE,

    /** Resolve/probe failed (transient or broken); retryable manually. */
    FAILED
}

/** Which server class a ref belongs to (the §51 capability split). */
enum class SourceEntryKind {
    /** ID-addressed native provider (TMDB id -> embed -> media). */
    NATIVE,

    /** Searchable site result (title search produced media). */
    SITE,

    /** Persisted direct media link for this exact title/episode. */
    DIRECT,

    /** Matched title page offered intact (in-app WebView playback). */
    PAGE,

    /** Addon stream (arrives resolved; secondary tier). */
    ADDON
}

/**
 * One row of the Sources sheet: a stable ref plus, once resolved, the
 * playable [stream]. [refId] is stable for the resolve (never a list
 * index) so background upgrades land on the same row and focus never
 * jumps. Rows with `stream == null` are outcome rows (UNAVAILABLE /
 * FAILED): visible, explained, never playable.
 */
data class SourceEntry(
    val refId: String,
    val kind: SourceEntryKind,
    val label: String,
    val state: SourceEntryState,
    val stream: Stream? = null,
    val pageUrl: String? = null,
    val detail: String = ""
) {
    /** Playable right now: ready media attached. */
    val isReady: Boolean get() = state == SourceEntryState.READY && stream?.url != null

    /** A listed server the user can pick (the player resolves it on pick). */
    val isPickable: Boolean get() = stream?.url != null || pageUrl != null

    fun withState(newState: SourceEntryState, newDetail: String = detail): SourceEntry =
        copy(state = newState, detail = newDetail)
}

/**
 * Classify a [Stream] into its entry identity. Pure and total: every
 * stream the engine emits gets a stable ref, so warm-up, outcomes and
 * UI rows all meet on the same ids. (Companion of the §50/§51
 * classification in [Stream.isNativeServerEntry]/`isWebsiteServer`.)
 */
fun Stream.sourceKind(): SourceEntryKind {
    val group = behaviorHints?.bingeGroup.orEmpty()
    return when {
        group.startsWith("website:native:") -> SourceEntryKind.NATIVE
        group.startsWith("website:direct:") -> SourceEntryKind.DIRECT
        group.startsWith("webpage:") -> SourceEntryKind.PAGE
        isWebsiteServer -> SourceEntryKind.SITE
        else -> SourceEntryKind.ADDON
    }
}

/** Stable ref id for a stream row (see [SourceEntry.refId]). */
fun Stream.sourceRefId(): String {
    val group = behaviorHints?.bingeGroup.orEmpty()
    val urlHash = (url ?: "").hashCode().toUInt().toString(16)
    return when (sourceKind()) {
        // One row per native server, keyed by provider id (§50 tag).
        SourceEntryKind.NATIVE -> group
        // Sites/pages: one row per host+page identity the tag carries.
        SourceEntryKind.SITE, SourceEntryKind.PAGE -> "$group:$urlHash"
        SourceEntryKind.DIRECT -> "direct:$group:$urlHash"
        SourceEntryKind.ADDON -> "addon:${sourceName.ifBlank { name.orEmpty() }}:$urlHash"
    }
}

/** Wrap a resolved/listed stream as a [SourceEntry] in [state]. */
fun Stream.toSourceEntry(state: SourceEntryState, detail: String = ""): SourceEntry =
    SourceEntry(
        refId = sourceRefId(),
        kind = sourceKind(),
        label = sourceName.ifBlank { name ?: "Source" },
        state = state,
        stream = this,
        pageUrl = takeIf { sourceKind() == SourceEntryKind.PAGE }?.url,
        detail = detail
    )

/** Short state caption for sheet rows; null = nothing to say (ready+probed). */
fun SourceEntry.stateCaption(): String? = when (state) {
    SourceEntryState.READY -> null
    SourceEntryState.LISTED -> "Listed — tap to check"
    SourceEntryState.RESOLVING -> "Checking…"
    SourceEntryState.UNAVAILABLE -> "Unavailable" + detail.takeIf { it.isNotBlank() }
        ?.let { " · $it" }.orEmpty()

    SourceEntryState.FAILED -> "Failed" + detail.takeIf { it.isNotBlank() }
        ?.let { " · $it" }.orEmpty()
}
