package dev.nova.tv.finder

import dev.nova.tv.finder.engines.ServerPoolEngine
import dev.nova.tv.finder.engines.SourceRegistryEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PoolHygieneTest {

    @Test
    fun rejectsUnrunnableCs3AndNonEnglishJsPlugins() {
        val pool = ServerPoolEngine()
        val reg = SourceRegistryEngine(pool = pool)
        val raw = """
            [
              {"internalName":"DeadBinary","url":"https://raw.githubusercontent.com/x/y/builds/DeadBinary.cs3"},
              {"internalName":"TamilCrow","url":"https://raw.githubusercontent.com/a/tamil-nuvio/main/providers/tamilcrow.js"},
              {"internalName":"GermanKino","url":"https://raw.githubusercontent.com/a/nuvio-german-selected/main/providers/kkiste.js"},
              {"internalName":"Movies321","url":"https://raw.githubusercontent.com/KhooLy/nuvio-providers/master/providers/321movies.js"}
            ]
        """.trimIndent()
        val parsed = reg.parseEntries(raw, registryId = "test")
        assertEquals(1, parsed.size)
        assertEquals("Movies321", parsed.first().name)
    }

    @Test
    fun nextJsBatchSkipsStaleNonEnglishEntriesOnUpgrade() {
        val pool = ServerPoolEngine()
        pool.upsertAll(
            listOf(
                ServerPoolEngine.Entry("kkiste", "KKiste", "https://raw.githubusercontent.com/a/nuvio-german-selected/main/providers/kkiste.js"),
                ServerPoolEngine.Entry("tamilcrow", "TamilCrow", "https://raw.githubusercontent.com/a/tamil/main/providers/tamilcrow.js"),
                ServerPoolEngine.Entry("321movies", "321Movies", "https://raw.githubusercontent.com/KhooLy/nuvio-providers/master/providers/321movies.js")
            )
        )
        val batch = pool.nextJsBatch(maxCount = 10)
        assertEquals(listOf("321movies"), batch.map { it.id })
        assertTrue(SourceRegistryEngine.isNonEnglishSource("nuvio-providers-pl/tvp_vod.js"))
        assertFalse(SourceRegistryEngine.isNonEnglishSource("KhooLy/nuvio-providers/321movies.js"))
    }
}
