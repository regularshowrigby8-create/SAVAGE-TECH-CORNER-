package dev.nova.tv.finder.website

import dev.nova.tv.data.repo.LibraryStore
import dev.nova.tv.finder.engines.SupabaseSourcesClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** Unified catalog item for the Servers & Sources Store. */
data class StoreServerEntry(
    val id: String,
    val name: String,
    val category: String, // "multi", "standby", "cloud", "website"
    val badge: String,
    val description: String,
    val homeUrl: String,
    val movieTemplate: String = "",
    val tvTemplate: String = "",
    val family: String = "custom",
    val tier: String = "A",
    val subServers: List<String> = emptyList(),
    val isWebsite: Boolean = false
)

data class ServerHealthResult(
    val ok: Boolean,
    val latencyMs: Long
)

/**
 * Unified discovery + health-probe client for the Servers & Sources Store.
 *
 * Combines:
 *  - [NativeServers.STANDBY_REPROBE] (12 standby / retired mirrors users can test & re-enable)
 *  - [SupabaseSourcesClient] (`nova_servers` remote core + 126+ reserve pool)
 *  - [LibraryStore.builtinWebsites] (curated FMHY websites)
 */
class ServerDirectory(
    private val client: OkHttpClient = defaultClient()
) {
    private val supabase = SupabaseSourcesClient(client)

    suspend fun fetchCatalog(library: LibraryStore): List<StoreServerEntry> = withContext(Dispatchers.IO) {
        val out = LinkedHashMap<String, StoreServerEntry>()

        // 1. Multi-server & built-in native hosts (so removed/disabled ones can always be re-added)
        for (p in NativeServers.ALL) {
            val movieTpl = p.movieUrl(0L).replace("/0", "/{tmdb}").replace("=0", "={tmdb}")
            val tvTpl = p.tvUrl(0L, 1, 1)
                .replace("/0/1/1", "/{tmdb}/{s}/{e}")
                .replace("-0-1-1", "-{tmdb}-{s}-{e}")
                .replace("=0", "={tmdb}")
            out[p.id] = StoreServerEntry(
                id = p.id,
                name = p.name,
                category = if (p.isMultiServer) "multi" else "standby",
                badge = if (p.isMultiServer) "MULTI" else p.tier.name,
                description = if (p.isMultiServer) {
                    "${p.subServers.size} built-in servers · ${p.delivery.name.replace('_', ' ').lowercase()}"
                } else {
                    "Built-in TMDB server"
                },
                homeUrl = p.homeUrl,
                movieTemplate = movieTpl,
                tvTemplate = tvTpl,
                family = p.family,
                tier = p.tier.name,
                subServers = p.subServers
            )
        }

        // 2. Cloud Core-10 from SupabaseSourcesClient (live if reachable, defaults otherwise)
        val cloudConfigs = runCatching {
            supabase.fetchCoreConfig()?.core?.takeIf { it.isNotEmpty() }
        }.getOrNull() ?: SupabaseSourcesClient.core10Defaults()

        for (c in cloudConfigs) {
            val id = "cloud-${c.id}"
            val home = c.mirrors.firstOrNull().orEmpty()
            val movieTpl = c.movieTemplate?.replace("{mirror}", home).orEmpty()
            val tvTpl = c.tvTemplate?.replace("{mirror}", home).orEmpty()
            if (home.startsWith("http") && movieTpl.startsWith("http") && tvTpl.startsWith("http")) {
                out.putIfAbsent(
                    id,
                    StoreServerEntry(
                        id = id,
                        name = c.name,
                        category = if (c.subServers.size >= 2) "multi" else "cloud",
                        badge = "CLOUD",
                        description = if (c.subServers.isNotEmpty()) {
                            "Cloud · ${c.subServers.take(3).joinToString(", ")}"
                        } else {
                            "Cloud-synced ${c.category.replace('_', ' ')} server"
                        },
                        homeUrl = home,
                        movieTemplate = movieTpl,
                        tvTemplate = tvTpl,
                        family = c.id,
                        tier = "A",
                        subServers = c.subServers
                    )
                )
            }
        }

        // 3. Standby / re-probe mirrors
        for (r in NativeServers.STANDBY_REPROBE) {
            out.putIfAbsent(
                r.id,
                StoreServerEntry(
                    id = r.id,
                    name = r.name.substringBefore(" (").trim(),
                    category = "standby",
                    badge = "STANDBY",
                    description = r.name.substringAfter("(", "").removeSuffix(")").ifBlank { "Standby mirror" },
                    homeUrl = r.homeUrl,
                    movieTemplate = r.movieTemplate,
                    tvTemplate = r.tvTemplate,
                    family = r.family,
                    tier = r.tier
                )
            )
        }

        // 4. Built-in FMHY websites
        for (site in library.builtinWebsites().take(24)) {
            val key = "site:${site.url.lowercase().trimEnd('/')}"
            out.putIfAbsent(
                key,
                StoreServerEntry(
                    id = key,
                    name = site.name,
                    category = "website",
                    badge = "SITE",
                    description = "Watch website",
                    homeUrl = site.url,
                    isWebsite = true
                )
            )
        }

        out.values.toList()
    }

    suspend fun checkLiveBatch(targets: List<Pair<String, String>>, maxCheck: Int = 36): Map<String, ServerHealthResult> =
        withContext(Dispatchers.IO) {
            val gate = Semaphore(10)
            supervisorScope {
                targets.take(maxCheck).map { (id, url) ->
                    async {
                        gate.withPermit {
                            id to probeOne(url)
                        }
                    }
                }.awaitAll().toMap()
            }
        }

    private fun probeOne(url: String): ServerHealthResult {
        val t0 = System.currentTimeMillis()
        val ok = runCatching {
            WebsiteRules.guardUrl(url) ?: return@runCatching false
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", WebsiteRules.BROWSER_UA)
                .header("Accept", "text/html,*/*;q=0.8")
                .build()
            client.newCall(req).execute().use { it.code in 100..599 }
        }.getOrDefault(false)
        return ServerHealthResult(ok = ok, latencyMs = (System.currentTimeMillis() - t0).coerceAtLeast(1L))
    }

    companion object {
        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(7, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
}
