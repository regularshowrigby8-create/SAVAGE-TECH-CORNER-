package dev.nova.tv

import androidx.media3.ui.AspectRatioFrameLayout
import dev.nova.finder.addon.AddonFinder
import dev.nova.tv.finder.FinderRules
import dev.nova.tv.player.AspectRatioRules
import dev.nova.tv.player.engine.ResizeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AspectRatioAndAddonFinderTest {

    @Test
    fun resizeModeMapping_coversAllSixModes() {
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FIT, AspectRatioRules.toPlayerViewResizeMode(ResizeMode.AUTO))
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FIT, AspectRatioRules.toPlayerViewResizeMode(ResizeMode.FIT))
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_ZOOM, AspectRatioRules.toPlayerViewResizeMode(ResizeMode.CROP))
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FILL, AspectRatioRules.toPlayerViewResizeMode(ResizeMode.STRETCH))
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FIT, AspectRatioRules.toPlayerViewResizeMode(ResizeMode.FIT_16_9))
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FIT, AspectRatioRules.toPlayerViewResizeMode(ResizeMode.FIT_4_3))
    }

    @Test
    fun forcedContainerRatio_returnsExactOverridesOrNull() {
        assertNull(AspectRatioRules.forcedContainerRatio(ResizeMode.AUTO))
        assertNull(AspectRatioRules.forcedContainerRatio(ResizeMode.FIT))
        assertNull(AspectRatioRules.forcedContainerRatio(ResizeMode.CROP))
        assertNull(AspectRatioRules.forcedContainerRatio(ResizeMode.STRETCH))
        assertEquals(16f / 9f, AspectRatioRules.forcedContainerRatio(ResizeMode.FIT_16_9)!!, 0.001f)
        assertEquals(4f / 3f, AspectRatioRules.forcedContainerRatio(ResizeMode.FIT_4_3)!!, 0.001f)
    }

    @Test
    fun displayAspectRatio_appliesPixelWidthHeightRatio() {
        // Anamorphic 720x480 with PAR 1.185 (~16:9 / 1.777)
        val dar = AspectRatioRules.displayAspectRatio(720, 480, 1.185f)!!
        assertEquals(1.7775f, dar, 0.01f)
        assertNull(AspectRatioRules.displayAspectRatio(0, 0, 1f))
        assertNull(AspectRatioRules.displayAspectRatio(1920, -1, 1f))
    }

    @Test
    fun safePipPair_clampsExtremeRatiosToAndroidPipBounds() {
        val (wn, wd) = AspectRatioRules.safePipPair(4000, 1000, 1f)
        assertTrue((wn.toFloat() / wd) <= 2.39f)
        val (tn, td) = AspectRatioRules.safePipPair(1000, 4000, 1f)
        assertTrue((tn.toFloat() / td) >= (1f / 2.39f))
        val (nn, nd) = AspectRatioRules.safePipPair(1920, 1080, 1f)
        assertEquals(16f / 9f, nn.toFloat() / nd, 0.02f)
    }

    @Test
    fun addonFinder_targetsTenThousandAddonPool() {
        assertEquals(10_000, AddonFinder.TARGET_POOL_SIZE)
        assertEquals(64, AddonFinder.DEFAULT_WORKERS)
    }

    @Test
    fun defaultCatalogAddons_includeNewPublicNonTorrentSources() {
        val list = FinderRules.DEFAULT_CATALOG_ADDONS
        assertTrue("Expected at least 9 public catalog addons, got ${list.size}", list.size >= 9)
        assertTrue(list.any { it.contains("rpdb.baby-beamup.club") })
        assertTrue(list.any { it.contains("addic7ed.baby-beamup.club") })
        list.forEach { url ->
            assertTrue("Expected https:// URL: $url", url.startsWith("https://"))
            val low = url.lowercase()
            assertTrue("Unexpected torrent/debrid URL: $url", "torrent" !in low && "debrid" !in low && "torbox" !in low)
        }
    }
}
