package dev.nova.finder.addon

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FunnelTest {
    @Test
    fun `all gate reasons and isolated worker failures are terminal outcomes`() {
        val funnel = Funnel("test")
        listOf("scheme", "asset", "host", "long").forEach { reason ->
            funnel.admit()
            funnel.record("gate", "gate.rejected:$reason")
        }
        funnel.admit()
        funnel.record("probe", "worker.exception:IllegalStateException")
        assertTrue(funnel.estimateFunnel().ok)
    }

    @Test
    fun `an unaccounted addon is not reported as ok`() {
        val funnel = Funnel("test")
        funnel.admit()
        funnel.record("probe", "manifest.ok")
        assertFalse(funnel.estimateFunnel().ok)
    }
}
