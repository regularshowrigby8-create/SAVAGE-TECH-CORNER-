package dev.nova.tv.finder

import org.junit.Assert.assertTrue
import org.junit.Test

/** The assistant answers from the event log + live board; routing by topic. */
class AssistantBrainTest {

    private fun ctx(
        serverCount: Int = 3,
        addonCount: Int = 2,
        events: List<AssistantEvent> = emptyList(),
        lastCrash: String = ""
    ) = AssistantContext(
        events = events,
        titleName = "Consuelo",
        titleOverview = "A sweeping saga of love and power in 1970s Madrid.",
        titleYear = "2024",
        isSeries = true,
        serverCount = serverCount,
        addonCount = addonCount,
        websitesSaved = 2,
        embedServersOffered = 265,
        nativeProvidersOffered = 10,
        lastCrash = lastCrash
    )

    @Test
    fun `diagnostics reports the recorded history`() {
        val events = listOf(
            AssistantEvent(1L, "RESOLVE", "Source sweep started for Consuelo."),
            AssistantEvent(2L, "FAIL", "Playback failure: timeout."),
            AssistantEvent(3L, "FAIL", "Playback failure: http 404.")
        )
        val a = AssistantBrain.answer("Run diagnostics", ctx(events = events))
        assertTrue(a.contains("Diagnostics"))
        assertTrue(a.contains("Resolves run: 1"))
        assertTrue(a.contains("http 404"))
        assertTrue(a.contains("265 embed servers offered"))
    }

    @Test
    fun `diagnostics quotes the last persisted crash`() {
        val a = AssistantBrain.answer(
            "Run diagnostics",
            ctx(lastCrash = "java.lang.IllegalStateException: boom at 2026-12-23 04:12:00")
        )
        assertTrue(a.contains("Last crash"))
        assertTrue(a.contains("IllegalStateException"))
    }

    @Test
    fun `plot answers with the catalogue overview`() {
        val a = AssistantBrain.answer("What's the plot?", ctx())
        assertTrue(a.contains("Consuelo (2024)"))
        assertTrue(a.contains("1970s Madrid"))
    }

    @Test
    fun `wiring explains the tiers`() {
        val a = AssistantBrain.answer("How are sources wired?", ctx())
        assertTrue(a.contains("primary tier"))
        assertTrue(a.contains("SeekEngine"))
    }

    @Test
    fun `missing servers explains where servers come from`() {
        val a = AssistantBrain.answer("Why are my servers missing?", ctx(serverCount = 0, addonCount = 5))
        assertTrue(a.contains("No server sources"))
        assertTrue(a.contains("saved websites"))
    }

    @Test
    fun `suggestions point at the server tier when present`() {
        val a = AssistantBrain.answer("Suggest sources for this title", ctx(serverCount = 4))
        assertTrue(a.contains("start with a server"))
        assertTrue(a.contains("4 to choose from"))
    }

    @Test
    fun `buffering recounts the last stall`() {
        val events = listOf(
            AssistantEvent(1L, "STALL", "Playback stalled on source 2 of 5; waiting for your keep/change choice.")
        )
        val a = AssistantBrain.answer("Why is it buffering?", ctx(events = events))
        assertTrue(a.contains("Last stall"))
        assertTrue(a.contains("keep/change"))
    }

    @Test
    fun `greeting names the title and the last event`() {
        val events = listOf(AssistantEvent(1L, "PLAY", "Playing Consuelo from source 1 of 5."))
        val g = AssistantBrain.greeting(ctx(events = events))
        assertTrue(g.contains("Consuelo"))
        assertTrue(g.contains("Playing Consuelo"))
    }
}
