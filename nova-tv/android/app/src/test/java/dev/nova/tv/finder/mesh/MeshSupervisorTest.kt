package dev.nova.tv.finder.mesh

import dev.nova.tv.data.model.MetaPreview
import dev.nova.tv.finder.TitleRequest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MeshSupervisorTest {

    private fun request(name: String = "Night of the Living Dead") =
        TitleRequest(meta = MetaPreview(id = "tmdb:10331", type = "movie", name = name), season = 0, episode = 0)

    /** Emits one candidate, then returns — the shape of a well-behaved system. */
    private class QuietSystem(override val id: SystemId, override val tier: Tier = Tier.PRIMARY, private val url: String) : SourceSystem {
        override suspend fun run(request: TitleRequest, gate: DynamicGate, sink: MeshSink) {
            sink.checked(id)
            sink.candidate(url, id, "quiet")
        }
    }

    /** Never returns until cancelled — the shape of a stuck sniffer. */
    private class StuckSystem(override val id: SystemId, override val tier: Tier = Tier.RAMP) : SourceSystem {
        override suspend fun run(request: TitleRequest, gate: DynamicGate, sink: MeshSink) {
            sink.checked(id)
            kotlinx.coroutines.delay(60_000)
        }
    }

    /** Throws on every call — must never reach the supervisor. */
    private class BrokenSystem(override val id: SystemId, override val tier: Tier = Tier.PRIMARY) : SourceSystem {
        override suspend fun run(request: TitleRequest, gate: DynamicGate, sink: MeshSink) {
            error("boom")
        }
    }

    @Test
    fun `a stuck system cannot hold a finished one`() = runBlocking {
        val supervisor = MeshSupervisor(
            listOf(
                QuietSystem(SystemId("S25-archive"), url = "https://fast.test/a.mp4"),
                StuckSystem(SystemId("S27-peertube"))
            )
        )
        val started = System.currentTimeMillis()
        val reservoir = supervisor.run(request(), phaseMs = 400L)
        val elapsed = System.currentTimeMillis() - started
        assertEquals(1, reservoir.size())
        assertTrue("phase budget must bound the session, was ${elapsed}ms", elapsed < 5_000L)
        assertTrue(supervisor.explain().contains("S27-peertube"))
    }

    @Test
    fun `a throwing system is reported, not propagated`() = runBlocking {
        val supervisor = MeshSupervisor(
            listOf(
                BrokenSystem(SystemId("S26-commons")),
                QuietSystem(SystemId("S25-archive"), url = "https://fast.test/b.mp4")
            )
        )
        val reservoir = supervisor.run(request(), phaseMs = 2_000L)
        assertEquals(1, reservoir.size())
        val yields = supervisor.lastYields.associateBy { it.system.slug }
        assertTrue(yields.containsKey("S26-commons"))
    }

    @Test
    fun `an unsupported or unconfigured system is skipped and says so`() = runBlocking {
        val needsSetup = object : SourceSystem {
            override val id = SystemId("S12-jellyfin")
            override val tier = Tier.PRIMARY
            override fun configured(): Boolean = false
            override suspend fun run(request: TitleRequest, gate: DynamicGate, sink: MeshSink) =
                error("must not run")
        }
        val supervisor = MeshSupervisor(listOf(needsSetup))
        val reservoir = supervisor.run(request(), phaseMs = 500L)
        assertEquals(0, reservoir.size())
        assertEquals("skipped=setup", supervisor.lastYields.first { it.system.slug == "S12-jellyfin" }.reason)
    }

    @Test
    fun `an expired gate dispatches nothing`() = runBlocking {
        val gate = DynamicGate(permits = 4, deadlineAtMs = System.currentTimeMillis() - 1)
        assertTrue(gate.expired)
        assertNull(gate.call { 1 })
    }

    @Test
    fun `the gate bounds a call that ignores its own timeout`() = runBlocking {
        val gate = DynamicGate(permits = 1, deadlineAtMs = System.currentTimeMillis() + 150L)
        val result = gate.call { kotlinx.coroutines.delay(30_000); "late" }
        assertNull(result)
    }

    @Test
    fun `registry ids are unique and every system has a tier`() {
        val systems = MeshRegistry.default()
        assertEquals(systems.size, systems.map { it.id.slug }.distinct().size)
        assertTrue(systems.all { it.id.slug.isNotBlank() })
        assertTrue(systems.all { it.weight > 0 })
        assertTrue(systems.all { it.id.slug.startsWith("S") })
    }
}
