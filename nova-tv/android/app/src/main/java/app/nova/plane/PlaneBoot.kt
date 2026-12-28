package app.nova.plane

import android.app.Application
import android.os.Build
import android.os.SystemClock
import app.nova.plane.api.BootTrace
import app.nova.plane.api.DeviceProfile
import app.nova.plane.engines.PlaneEngineRegistry
import app.nova.plane.pack.SourcePack
import app.nova.plane.race.BreakerStore
import app.nova.plane.race.SourcePlane
import okhttp3.OkHttpClient
import java.io.File
import java.io.FileInputStream

/**
 * Zero-network-bytes cold boot loader for System B (`app.nova.plane`, §4).
 *
 * Opens `assets/nova_plane.pack` via `AssetFileDescriptor` + `FileChannel.map`
 * (requires `androidResources.noCompress += "pack"`). Failure is non-fatal:
 * falls back to an empty pack and lets System A (`SourceEngine`) keep running.
 */
object PlaneBoot {
    const val PACK_ASSET = "nova_plane.pack"

    @Volatile
    var plane: SourcePlane? = null
        private set

    fun start(app: Application, httpClient: OkHttpClient, isTv: Boolean = false): SourcePlane {
        val existing = plane
        if (existing != null) return existing
        val t0 = SystemClock.elapsedRealtime()
        val pack = loadPack(app)
        val profile = if (isTv) DeviceProfile.TV else DeviceProfile.PHONE
        val created = SourcePlane(
            pack = pack,
            breakers = BreakerStore(),
            engines = PlaneEngineRegistry.defaults(httpClient),
            profile = profile
        )
        plane = created
        val elapsed = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(0L)
        if (pack.rowCount > 0) {
            BootTrace.markReady(elapsed, pack.rowCount, pack.familyCount)
        } else {
            BootTrace.markDegraded("pack missing or invalid")
        }
        return created
    }

    private fun loadPack(app: Application): SourcePack {
        // 1. Prefer mmap from uncompressed bundled asset (0 heap copy, 0 network).
        runCatching {
            app.assets.openFd(PACK_ASSET).use { afd ->
                FileInputStream(afd.fileDescriptor).use { fis ->
                    val p = SourcePack.openChannel(fis.channel, afd.startOffset, afd.length)
                    if (p.rowCount > 0) return p
                }
            }
        }
        // 2. Fallback to delta/cached pack in filesDir if present.
        val local = File(app.filesDir, PACK_ASSET)
        if (local.exists()) {
            val p = SourcePack.openFile(local)
            if (p.rowCount > 0) return p
        }
        // 3. Final non-fatal fallback if compressed asset wrapper prevented openFd.
        return runCatching {
            val bytes = app.assets.open(PACK_ASSET).use { it.readBytes() }
            SourcePack.openBytes(bytes, verifyHash = true)
        }.getOrDefault(SourcePack.empty())
    }
}
