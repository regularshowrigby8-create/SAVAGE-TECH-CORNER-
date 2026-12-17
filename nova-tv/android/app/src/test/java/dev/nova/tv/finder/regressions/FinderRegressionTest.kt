package dev.nova.tv.finder.regressions

import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * The same executable scenarios run locally with the focused compiler and in
 * Gradle against each flavor's actual networking/serialization dependencies.
 */
@RunWith(Parameterized::class)
class FinderRegressionTest(private val scenario: String) {
    @Test
    fun productionFinderScenario() {
        main(arrayOf(scenario))
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun cases(): Collection<Array<String>> = listOf(
            "clean-start",
            "resume",
            "escape-detail",
            "unresolved",
            "exactly-once",
            "invalid-config",
            "scheduler-dry",
            "scheduler-budget",
            "scheduler-ownership",
            "scheduler-recovery",
            "cancellation-propagates",
            "fatal-propagates",
            "recoverable-result",
            "corporate-admission",
            "tenant-identity",
            "asset-paths",
            "unsafe-candidates",
            "url-literal-safety",
            "transport-host",
            "configured-addon",
            "root-manifest",
            "duplicate-catalogue",
            "structured-streams",
            "exact-resources",
            "live-media",
            "fake-video-type",
            "manifest-field-types",
            "site-detail-embed",
            "site-pagination",
            "relative-redirect",
            "stream-classification-parity",
            "redundant-name-token-precision",
            "filter-tally-summary",
            "route-status-line",
            "candidate-score-order",
            "curated-http-sources",
            "seed-file-and-health-gate",
            "stream-signals-content-type"
        ).map { arrayOf(it) }
    }
}
