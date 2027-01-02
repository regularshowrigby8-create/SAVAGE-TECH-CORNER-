package dev.nova.tv.finder.servers

import dev.nova.finder.addon.AddonFinder
import dev.nova.finder.addon.BaseGate
import dev.nova.finder.addon.Funnel
import dev.nova.finder.addon.Manifest
import dev.nova.finder.addon.Resource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files

/**
 * Guardrails for the addon-finder power pass and the server orchestrator:
 * deep hosted addon hosts pass the gate, `/configure` HTML never kills an
 * addon, the funnel ledger accounts for configurable stub admissions, and the
 * discovery frontier no longer burns a domain key on a parked source or parks
 * a source forever.
 */
class AddonFunnelAndOrchestratorTest {

    @Before
    fun resetState() {
        Admission.reset()
        dev.nova.tv.player.HostHealth.reset()
    }

    @Test
    fun `deep hosted addon hosts are no longer rejected`() {
        val gate = BaseGate()
        assertTrue(gate.check("https://addon.foo.bar.example.com/").pass)
        assertTrue(gate.check("https://a.b.c.d.e.f/manifest.json").pass)
        assertFalse(gate.check("https://a.b.c.d.e.f.g.example.com/").pass)
        assertFalse(gate.check("http://example.com/style.css").pass)
    }

    @Test
    fun `configurable html page keeps the stub manifest instead of rejecting it`() {
        val stub = Manifest(
            id = "org.example.addon", name = "Example", version = "1.0.0",
            resources = listOf(Resource("stream", listOf("movie", "series"), emptyList())),
            types = listOf("movie", "series"), idPrefixes = emptyList(),
            catalogs = emptyList(), configurable = true
        )
        assertFalse("freshly parsed manifests are not flagged", stub.needsConfig)
        val flagged = stub.copy(needsConfig = true)
        assertTrue(flagged.needsConfig)
        // The stub must still validate as a usable addon, otherwise the HTML
        // config page silently deletes it from the pool.
        assertEquals(null, Manifest.validate(flagged))
        assertTrue(Manifest.score(flagged, configured = false) > 0)
    }

    @Test
    fun `funnel tally accounts for configurable admissions as terminal`() {
        val funnel = Funnel("test-run")
        funnel.admit()
        funnel.admit()
        funnel.admit()
        funnel.record("probe", "manifest.needsConfig")
        funnel.record("pool", "pool.add_needs_config")
        funnel.record("pool", "pool.add_streams")
        val audit = funnel.estimateFunnel()
        assertTrue("entered=${audit.entered} sum=${audit.sum}", audit.ok)
        val tally = funnel.tally()
        assertEquals(1, tally["pool.pool.add_needs_config"] ?: 0)
        assertEquals(1, tally["pool.pool.add_streams"] ?: 0)
        assertEquals(1, tally["probe.manifest.needsConfig"] ?: 0)
    }

    @Test
    fun `harvest is capped at a quarter of the run budget`() {
        assertEquals(0.25, AddonFinder.HARVEST_BUDGET_FRACTION, 0.0001)
        assertEquals(12, AddonFinder.QUIET_WORKERS)
    }

    @Test
    fun `parked source does not burn the domain key and decays instead of dying`() {
        var now = 1_000_000L
        val file = Files.createTempFile("discovery", ".json").toFile().also { it.delete() }
        val discovery = Discovery(file) { now }

        // Listicles are expected to run ~5% precision: drive one to parking.
        repeat(40) { discovery.record(Source.LISTICLE, false) }
        assertFalse(discovery.enabled(Source.LISTICLE))

        // A parked source must not claim the domain key for later sources.
        assertFalse(discovery.offer("https://freesite.example/", Source.LISTICLE))
        assertTrue(discovery.offer("https://freesite.example/", Source.STEM_TLD))
        val queued = discovery.poll()
        assertTrue(queued != null && queued.source == Source.STEM_TLD)

        // Parking is a cooldown, not a life sentence.
        now += 7L * 60 * 60 * 1_000
        assertTrue("parking must decay", discovery.enabled(Source.LISTICLE))
        assertTrue(discovery.offer("https://others.example/", Source.LISTICLE))
    }
}
