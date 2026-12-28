package dev.nova.tv

import dev.nova.addon.AddonLaneEngine
import dev.nova.tv.finder.engines.ParallelRaceEngine
import dev.nova.tv.finder.engines.StreamValidatorEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InstantSpeedTest {

    @Test
    fun streamValidator_exposesFastInteractiveTimeoutWhileKeepingSweepDefault() {
        assertEquals(3_800L, StreamValidatorEngine.FAST_TIMEOUT_MS)
        assertEquals(14_000L, StreamValidatorEngine.DEFAULT_TIMEOUT_MS)
    }

    @Test
    fun parallelRaceEngine_firesAll120ActiveServersSimultaneously() {
        assertTrue(
            "Expected global concurrency >= 120, got ${ParallelRaceEngine.DEFAULT_GLOBAL_CONCURRENCY}",
            ParallelRaceEngine.DEFAULT_GLOBAL_CONCURRENCY >= 120
        )
        assertTrue(ParallelRaceEngine.DEFAULT_PER_HOST_CONCURRENCY >= 6)
    }

    @Test
    fun addonLaneEngine_usesFastPerAddonTimeout() {
        assertTrue(
            "Expected fast per-addon timeout <= 4000ms, got ${AddonLaneEngine.PER_ADDON_TIMEOUT_MS}",
            AddonLaneEngine.PER_ADDON_TIMEOUT_MS <= 4_000L
        )
    }
}
