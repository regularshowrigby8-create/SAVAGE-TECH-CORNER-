package dev.nova.tv.finder.website

import dev.nova.tv.data.model.Stream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Dedicated search engine for the built-in FMHY sites (and the viewer's
 * own saved websites, which ride the same path): searches [SITE_PARALLELISM]
 * sites at a time for one title, in list order — the viewer's sites and
 * the FMHY head go first, the rotating long-tail slice follows as slots
 * free up. Each site's results are handed to [onFound] the moment that
 * site finishes, so servers stream into the sheet while later sites are
 * still queued on the gate.
 *
 * Site-level parallelism is deliberately bounded here rather than by the
 * shared OkHttp dispatcher: one site search fans out into several page
 * fetches internally, and ten sites at a time keeps those fetches — and
 * the queues behind them — predictable. Per-site time is bounded by
 * WebsiteFinder's own site budget.
 */
class BuiltinSiteEngine(private val websites: WebsiteFinder) {

    suspend fun search(
        sites: List<SavedWebsite>,
        query: WebsiteRules.Query,
        onFound: suspend (SavedWebsite, List<Stream>) -> Unit
    ) {
        if (sites.isEmpty()) return
        val gate = Semaphore(SITE_PARALLELISM)
        coroutineScope {
            sites.map { site ->
                async {
                    gate.withPermit {
                        val found = try {
                            websites.findStreams(site, query).filter { it.url != null }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            emptyList()
                        }
                        if (found.isNotEmpty()) {
                            try {
                                onFound(site, found)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                            }
                        }
                    }
                }
            }.awaitAll()
        }
    }

    companion object {
        /** Sites searched concurrently; the rest queue on the gate in list order. */
        const val SITE_PARALLELISM = 50
    }
}
