package dev.nova.tv.finder.engines

import dev.nova.tv.data.model.ProxyHeaders
import dev.nova.tv.data.model.Stream
import dev.nova.tv.data.model.StreamHints
import dev.nova.tv.finder.CatalogueIdentity
import dev.nova.tv.finder.website.HeaderPolicy
import dev.nova.tv.finder.website.NativeProvider
import dev.nova.tv.finder.website.NativeServers
import dev.nova.tv.finder.website.SourceDelivery
import java.net.URI
import java.net.URLEncoder
import java.util.Locale

/**
 * Turns a Supabase zero-source suggestion into a title-specific playback entry.
 *
 * The fallback service can return a provider homepage when it only probed the
 * provider. That is not a stream and must never be sent to ExoPlayer or opened
 * as a backup player. Known native providers supply their title URL here;
 * explicit backend templates are expanded as a second source of truth.
 */
object AiFallbackPlayback {

    data class Resolved(
        val stream: Stream,
        val targetUrl: String,
        /** Persist only explicit templates; built-in providers are already registered. */
        val dynamicRecord: DynamicServerPoolEngine.DynamicServerRecord?,
        /** True when an embed-only provider may use the in-app WebView after extraction fails. */
        val webFallback: Boolean
    )

    fun resolve(
        server: SupabaseSourcesClient.FallbackServer,
        identity: CatalogueIdentity,
        mediaType: String = if (identity.isSeries) "series" else "movie",
        audio: String = server.audio ?: "sub",
        extraProviders: List<NativeProvider> = emptyList()
    ): Resolved? {
        val providers = (NativeServers.ALL +
            NativeServers.STANDBY_REPROBE.map { it.toNativeProvider() } + extraProviders)
            .distinctBy { it.id }
        val provider = findProvider(server, providers)
        val suppliedUrl = server.url.trim()
        val target = suppliedUrl.takeIf { isDirectMedia(it) }
            ?: expandTemplate(templateFor(server, mediaType), server, identity, audio)
            ?: providerUrl(provider, identity)
            ?: suppliedUrl.takeIf { usableFallbackUrl(it) }
            ?: server.homeUrl.trim().takeIf { usableFallbackUrl(it) }
            ?: return null
        if (!isHttpUrl(target) || isHomepage(target)) return null

        val directMedia = isDirectMedia(target)
        val nativeEntry = !directMedia
        val home = provider?.homeUrl?.takeIf { it.isNotBlank() }
            ?: server.homeUrl.trim().takeIf { it.isNotBlank() }
            ?: target
        val headers = if (nativeEntry) {
            HeaderPolicy.buildBrowserHeaders(
                targetUrl = target,
                referer = home,
                extra = server.headers
            )
        } else {
            server.headers
        }
        val group = if (nativeEntry) {
            "website:native:${provider?.id ?: server.id}"
        } else {
            "supabase-ai:${server.id}"
        }
        val stream = Stream(
            url = target,
            name = "AI Backup · ${server.name}",
            title = server.name + if (server.latencyMs > 0) " (${server.latencyMs}ms)" else "",
            behaviorHints = StreamHints(
                proxyHeaders = if (headers.isNotEmpty()) ProxyHeaders(request = headers) else null,
                bingeGroup = group,
                qualityHint = server.quality.orEmpty()
            ),
            sourceName = server.name,
            sourceBase = home
        )
        val hasExplicitTemplates = !server.movieTemplate.isNullOrBlank() ||
            !server.tvTemplate.isNullOrBlank() || !server.animeTemplate.isNullOrBlank()
        return Resolved(
            stream = stream,
            targetUrl = target,
            dynamicRecord = if (hasExplicitTemplates) server.toDynamicRecord() else null,
            webFallback = nativeEntry && isWebPage(target) && (
                provider == null || provider.delivery == SourceDelivery.EMBED_ONLY || isEmbedRoute(target)
                )
        )
    }

    private fun findProvider(
        server: SupabaseSourcesClient.FallbackServer,
        providers: List<NativeProvider>
    ): NativeProvider? {
        providers.firstOrNull { it.id.equals(server.id, ignoreCase = true) }?.let { return it }

        val wantedName = normalizeName(server.name)
        if (wantedName.isNotEmpty()) {
            val exact = providers.filter { normalizeName(it.name) == wantedName }
            if (exact.size == 1) return exact.first()
            val partial = providers.filter { candidate ->
                val candidateName = normalizeName(candidate.name)
                wantedName.length >= 5 && (
                    candidateName.startsWith(wantedName) || wantedName.startsWith(candidateName)
                    )
            }
            if (partial.size == 1) return partial.first()
        }

        val home = server.homeUrl.trim().ifBlank { server.url.trim() }
        val host = hostOf(home)
        if (host.isEmpty()) return null
        val hostMatches = providers.filter { hostOf(it.homeUrl) == host }
        return hostMatches.singleOrNull()
    }

    private fun templateFor(
        server: SupabaseSourcesClient.FallbackServer,
        mediaType: String
    ): String? {
        val template = when (mediaType.lowercase(Locale.ROOT)) {
            "anime" -> server.animeTemplate ?: server.tvTemplate ?: server.movieTemplate
            "series", "tv", "drama", "telenovela" ->
                server.tvTemplate ?: server.animeTemplate ?: server.movieTemplate
            else -> server.movieTemplate ?: server.tvTemplate
        }
        return template?.takeIf { it.isNotBlank() }
            ?: server.url.trim().takeIf { it.contains("{tmdb}") || it.contains("{query}") }
    }

    private fun expandTemplate(
        template: String?,
        server: SupabaseSourcesClient.FallbackServer,
        identity: CatalogueIdentity,
        audio: String
    ): String? {
        if (template.isNullOrBlank()) return null
        val tmdb = identity.tmdbId?.toString().orEmpty()
        val anilist = identity.rawId.removePrefix("anilist:").toLongOrNull()?.toString() ?: tmdb
        val mirror = server.homeUrl.trim().ifBlank { HeaderPolicy.originOf(server.url) }.trimEnd('/')
        val expanded = template
            .replace("{mirror}", mirror)
            .replace("{tmdb}", tmdb)
            .replace("{anilist}", anilist)
            .replace("{id}", tmdb)
            .replace("{s}", identity.season.coerceAtLeast(1).toString())
            .replace("{e}", identity.episode.coerceAtLeast(1).toString())
            .replace("{query}", URLEncoder.encode(identity.title, "UTF-8"))
            .replace("{audio}", audio.lowercase(Locale.ROOT))
            .replace("{isDub}", if (audio.equals("dub", ignoreCase = true)) "true" else "false")
        return expanded.takeIf { isHttpUrl(it) && !isHomepage(it) && !it.contains('{') }
    }

    private fun providerUrl(provider: NativeProvider?, identity: CatalogueIdentity): String? {
        if (provider == null) return null
        val tmdb = identity.tmdbId ?: return null
        val url = HeaderPolicy.resolveProviderUrl(
            provider = provider,
            tmdbId = tmdb,
            title = identity.title,
            year = identity.year,
            imdbId = identity.imdbId.orEmpty(),
            isSeries = identity.isSeries,
            season = identity.season,
            episode = identity.episode
        )
        return url.takeIf { isHttpUrl(it) && !isHomepage(it) && !it.endsWith("/0") }
    }

    private fun usableFallbackUrl(raw: String): Boolean {
        if (!isHttpUrl(raw) || isHomepage(raw)) return false
        val path = runCatching { URI(raw).path.orEmpty().trim('/').lowercase(Locale.ROOT) }
            .getOrDefault("")
        return path !in setOf("search", "home", "index") && !path.endsWith("/search")
    }

    private fun isHomepage(raw: String): Boolean {
        val uri = runCatching { URI(raw) }.getOrNull() ?: return true
        if (uri.path.orEmpty().trim('/').isNotEmpty()) return false
        val query = uri.query.orEmpty()
        val hasTitleQuery = Regex(
            """(?:^|&)(?:tmdb|video_id|imdb|id|s|e)=""",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(query)
        return !hasTitleQuery
    }

    private fun isDirectMedia(raw: String): Boolean {
        if (raw.startsWith("data:application/vnd.apple.mpegurl", ignoreCase = true)) return true
        if (isHomepage(raw)) return false
        val path = raw.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        return listOf(".m3u8", ".mpd", ".mp4", ".m4v", ".mov", ".webm", ".mkv", ".avi", ".ts")
            .any { path.endsWith(it) }
    }

    private fun isWebPage(raw: String): Boolean {
        if (isDirectMedia(raw) || isHomepage(raw)) return false
        val path = runCatching { URI(raw).path.orEmpty().lowercase(Locale.ROOT) }
            .getOrDefault("")
        return !path.contains("/api/") && !path.contains("/streams/") && !path.contains("/search")
    }

    private fun isEmbedRoute(raw: String): Boolean {
        val path = runCatching { URI(raw).path.orEmpty().lowercase(Locale.ROOT) }
            .getOrDefault("")
        return path.contains("/embed") || path.contains("/watch") ||
            path.contains("/player") || path.contains("/pl/") || path.contains("/mv/")
    }

    private fun isHttpUrl(raw: String): Boolean {
        val uri = runCatching { URI(raw) }.getOrNull() ?: return false
        return (uri.scheme?.equals("https", ignoreCase = true) == true ||
            uri.scheme?.equals("http", ignoreCase = true) == true) && !uri.host.isNullOrBlank()
    }

    private fun hostOf(raw: String): String = runCatching {
        URI(raw).host?.lowercase(Locale.ROOT)?.removePrefix("www.").orEmpty()
    }.getOrDefault("")

    private fun normalizeName(raw: String): String =
        raw.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "")
}
