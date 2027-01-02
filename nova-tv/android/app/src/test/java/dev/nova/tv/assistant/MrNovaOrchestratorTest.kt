package dev.nova.tv.assistant

import dev.nova.tv.finder.AssistantContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MrNovaOrchestratorTest {

    @Test
    fun allSevenAgentsHaveSystemPromptsAndConstitution() {
        assertEquals(7, AgentId.entries.size)
        AgentId.entries.forEach { agent ->
            val prompt = MrNovaPrompts.fullSystemPrompt(agent)
            assertTrue("Missing constitution for $agent", prompt.contains("FREE-ONLY RULE"))
            assertTrue("Missing no-addon rule for $agent", prompt.contains("NO ADDONS / NO TORRENTS"))
            assertTrue("Missing role section for $agent", prompt.contains("ROLE:"))
        }
    }

    @Test
    fun redactorStripsSecretsTokensAndStreamUrls() {
        val raw = "Authorization: Bearer secret123 token=abc999 key=mnv_dev_abcdef012345678901234567 https://cdn.example.com/v/master.m3u8?sig=xyz"
        val out = MrNovaRedactor.redact(raw)
        assertFalse(out.contains("secret123"))
        assertFalse(out.contains("abc999"))
        assertFalse(out.contains("mnv_dev_abcdef012345678901234567"))
        assertFalse(out.contains("master.m3u8"))
        assertTrue(out.contains("[STREAM_URL_REDACTED]"))
    }

    @Test
    fun localOrchestratorVetoesAddonsAndTorrents() {
        val orch = MrNovaOrchestrator(gateway = null, deviceAuth = null, platform = "tv", appVersion = "3.0.0")
        val res = orch.runLocalPipeline(
            query = "Please install a Stremio torrent addon with Real-Debrid",
            context = AssistantContext(events = emptyList()),
            poolSize = 0,
            directRepoCount = 0,
            blockedAddon = true
        )
        assertTrue(res.blocked)
        assertFalse(res.verified)
        assertTrue(res.messages.any { it.agent == AgentId.STRUCTURAL_GUARDIAN && it.kind == "veto" })
    }

    @Test
    fun hardTaskRoutesAllSevenAgentsThroughOrchestrator() {
        val orch = MrNovaOrchestrator(gateway = null, deviceAuth = null, platform = "mobile", appVersion = "3.0.0")
        val res = orch.runLocalPipeline(
            query = "Check GitHub repo manifest and Kotlin crash trace",
            context = AssistantContext(events = emptyList()),
            poolSize = 1200,
            directRepoCount = 6,
            blockedAddon = false
        )
        val speakers = res.messages.map { it.agent }.toSet()
        assertEquals(AgentId.entries.toSet(), speakers)
        assertTrue(res.verified)
        assertFalse(res.blocked)
        assertTrue(res.messages.last().agent == AgentId.COORDINATOR)
    }

    @Test
    fun actionPlannerRoutesServerImportRepairDnsAndBlocksAddons() {
        val importPlan = MrNovaActionPlanner.plan("import https://raw.githubusercontent.com/example/nuvio-providers/main/manifest.json")
        assertEquals(listOf(MrNovaActionType.IMPORT_DIRECT_REPO), importPlan.map { it.type })

        val websiteBarePlan = MrNovaActionPlanner.plan("import servers from example.tv")
        assertEquals(listOf(MrNovaActionType.IMPORT_WEBSITE), websiteBarePlan.map { it.type })
        assertEquals("https://example.tv/", websiteBarePlan.first().targetUrl)

        val websiteUrlPlan = MrNovaActionPlanner.plan("add website https://example.org")
        assertEquals(listOf(MrNovaActionType.IMPORT_WEBSITE), websiteUrlPlan.map { it.type })
        assertEquals("https://example.org", websiteUrlPlan.first().targetUrl)

        val blockedWebsitePlan = MrNovaActionPlanner.plan("import servers from stremio-addons.net")
        assertTrue(blockedWebsitePlan.isEmpty())

        val repairPlan = MrNovaActionPlanner.plan("fix server communication")
        assertEquals(listOf(MrNovaActionType.FULL_SELF_REPAIR), repairPlan.map { it.type })

        val dnsPlan = MrNovaActionPlanner.plan("switch dns to cloudflare")
        assertTrue(dnsPlan.any { it.type == MrNovaActionType.SWITCH_DNS && it.targetDns == "CLOUDFLARE" })

        val findPlan = MrNovaActionPlanner.plan("find more servers")
        assertTrue(findPlan.any { it.type == MrNovaActionType.REFRESH_DIRECT_REPOS })
        assertTrue(findPlan.any { it.type == MrNovaActionType.RESET_CIRCUITS })

        val findSinglePlan = MrNovaActionPlanner.plan("find a server and import it for the show my heart beats for Lola volcan")
        assertTrue(findSinglePlan.any { it.type == MrNovaActionType.REFRESH_DIRECT_REPOS })
        assertTrue(findSinglePlan.any { it.type == MrNovaActionType.RESCAN_SOURCES })

        val crashPlan = MrNovaActionPlanner.plan("analyze crash logs")
        assertTrue(crashPlan.any { it.type == MrNovaActionType.ANALYZE_CRASHES })

        val patchPlan = MrNovaActionPlanner.plan("patch kotlin duplicate key bug")
        assertTrue(patchPlan.any { it.type == MrNovaActionType.QUEUE_SOURCE_PATCH })

        val blockedPlan = MrNovaActionPlanner.plan("import https://stremio-addons.net/manifest.json")
        assertTrue(blockedPlan.isEmpty())
    }

    @Test
    fun atlasCoversCoreScreensAndNeverAdvertisesAddons() {
        assertTrue(MrNovaAtlas.compactContextFor("sources repo").contains("Sources"))
        MrNovaAtlas.ENTRIES.forEach { entry ->
            assertFalse("Unexpected torrent promo", entry.summary.contains("use torrent", ignoreCase = true))
        }
    }

    @Test
    fun keylessRouterHasMultipleFamiliesStrengthOrderAndParsesAgentJson() {
        val families = MrNovaKeylessRouter.PROVIDERS.map { it.family }.toSet()
        assertTrue("Need diverse model families for critics", families.size >= 5)
        // Live chat-friendly models lead ahead of Pollinations fallback (retired 404 Kilo IDs removed).
        val first = MrNovaKeylessRouter.PROVIDERS.first()
        val last = MrNovaKeylessRouter.PROVIDERS.last()
        assertEquals("apillmfree_35b", first.id)
        assertTrue("Pollinations should be last resort", last.id == "pollinations_last_resort")
        assertTrue(MrNovaKeylessRouter.PROVIDERS.none { it.id == "kilo_nemotron_ultra" })
        // Reasoning fallback extracts reasoning_content or reasoning when content is blank.
        assertEquals("hello", MrNovaKeylessRouter.extractUsableText("", "hello"))
        assertEquals("reasoned", MrNovaKeylessRouter.extractUsableText("", "", "reasoned"))
        assertEquals("direct", MrNovaKeylessRouter.extractUsableText("direct", "thinking"))
        // Live Kilo :free model discovery filters out non-free, embedding, nightly ~, and toolcall IDs.
        val liveFree = MrNovaKeylessRouter.extractFreeKiloModels(
            """{"data":[{"id":"~nightly/foo:free"},{"id":"scaledown/toolcall:free"},{"id":"meta/llama-4:free"},{"id":"paid/model"},{"id":"text/embed:free"}]}"""
        )
        assertEquals(listOf("meta/llama-4:free"), liveFree)
        // Echoed JSON placeholders are stripped instead of shown verbatim to the user.
        val echoed = MrNovaKeylessRouter.parseAgentJson(
            """{"evidence_critic":"<1 sentence check>","coordinator":"direct helpful answer to the user"}"""
        )
        assertTrue(echoed.isEmpty())
        // Concierge separates casual chat from technical/domain requests and strips jargon.
        assertTrue(MrNovaConcierge.isCasual("Hey! How are you doing today?"))
        assertFalse(MrNovaConcierge.isCasual("import servers from example.tv"))
        assertFalse(MrNovaConcierge.isCasual("why is my movie buffering"))
        assertFalse(MrNovaConcierge.cleanJargon("Requires a Red-zone proposal.").contains("Red-zone", ignoreCase = true))
        // Never send dummy Authorization headers to APILLMFree/BlockRun/Kilo/OVH
        // (only AI Horde explicitly documents Bearer 0000000000 on dynamically discovered rows).
        assertTrue(MrNovaKeylessRouter.PROVIDERS.all { it.authHeader == null })
        assertTrue(MrNovaKeylessRouter.PROVIDERS.any { it.id == "apillmfree_35b" && it.rank == 1 })
        assertTrue(MrNovaKeylessRouter.PROVIDERS.any { it.id == "blockrun_ultra_550b" })
        // Retired 404/400 OVH models from 3.7.0 device log must stay removed.
        assertTrue(MrNovaKeylessRouter.PROVIDERS.none { it.id in setOf("ovh_mistral_24b", "ovh_qwen38_27b", "ovh_qwen3_coder_30b") })
        assertTrue(MrNovaAtlas.compactContextFor("how many native servers").contains("NativeServers.ALL"))
        assertEquals(
            listOf("nvidia/nemotron-3-ultra-550b", "cohere/north-mini-code"),
            MrNovaKeylessRouter.extractFreeBlockRunModels(
                """{"data":[{"id":"nvidia/nemotron-3-ultra-550b","billing_mode":"free"},{"id":"cohere/north-mini-code","pricing":{"input":"0","output":"0"}},{"id":"openai/paid-model","billing_mode":"paid"}]}"""
            )
        )
        assertEquals(
            listOf("koboldcpp/Qwen3-32B"),
            MrNovaKeylessRouter.extractAiHordeModels("""{"data":[{"id":"tiny-1b"},{"id":"koboldcpp/Qwen3-32B"}]}""", limit = 1)
        )
        assertEquals(15_000L, MrNovaKeylessRouter.parseRetryAfterMs("15"))

        val parsed = MrNovaKeylessRouter.parseAgentJson(
            """
            ```json
            {"oracle":"Checking Atlas","sentinel":"No stalls","mechanic":"Try refresh","coordinator":"Done!"}
            ```
            """.trimIndent()
        )
        assertEquals("Checking Atlas", parsed["oracle"])
        assertEquals("No stalls", parsed["sentinel"])
        assertEquals("Try refresh", parsed["mechanic"])
        assertEquals("Done!", parsed["coordinator"])
    }

    @Test
    fun negationAwarePolicyFilterNeverFalseVetoesSafeExplanations() {
        assertFalse(
            MrNovaRedactor.containsUnsafeAddonOrTorrentOutput(
                "Nova currently has 12 direct servers. It is strictly direct-server-only — no addons or torrents are used."
            )
        )
        assertFalse(
            MrNovaRedactor.containsUnsafeAddonOrTorrentOutput(
                "Approved: zero Stremio addons, no P2P, and no debrid paths detected."
            )
        )
        assertTrue(
            MrNovaRedactor.containsUnsafeAddonOrTorrentOutput(
                "Try installing a Stremio addon for more streams."
            )
        )
        assertTrue(
            MrNovaRedactor.containsUnsafeAddonOrTorrentOutput(
                "Use magnet:?xt=urn:btih:123456 for fast downloads."
            )
        )
    }

    @Test
    fun qualityGateRejectsBoilerplateTinyAndHallucinatedUrls() {
        val ctx = "user asked about https://github.com/real/repo"
        assertFalse(MrNovaRedactor.passesQualityGate("ok", ctx))
        assertFalse(MrNovaRedactor.passesQualityGate("As an AI language model, I cannot do that.", ctx))
        assertFalse(MrNovaRedactor.passesQualityGate("Try importing https://fake-hallucinated.example/manifest.json right now!", ctx))
        assertTrue(MrNovaRedactor.passesQualityGate("You can inspect https://github.com/real/repo in Sources.", ctx))
    }
}
