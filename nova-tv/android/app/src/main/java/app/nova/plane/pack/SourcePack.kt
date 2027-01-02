package app.nova.plane.pack

import app.nova.plane.api.DeliveryKind
import app.nova.plane.api.FamilyId
import app.nova.plane.api.IdBag
import app.nova.plane.api.IdSpace
import app.nova.plane.api.MediaType
import app.nova.plane.api.SourceId
import app.nova.plane.api.Verdict
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.security.MessageDigest

/**
 * Memory-mapped binary `NVPK` pack reader (zero heap copy, fuzz-safe).
 *
 * Binary layout (little-endian):
 *   0   4B  magic        "NVPK"
 *   4   u16 version      (1)
 *   6   u16 flags        (bit0 delta, bit1 sha256-verified)
 *   8   u32 sweepDay
 *  12   u32 rowCount
 *  16   u32 familyCount
 *  20   u32 familyOffset
 *  24   u32 rowOffset
 *  28   32B sha256 of bytes [60, limit)
 *  60   ... family table + row table (already sorted by descending weight!)
 *
 * Storing compiled template-slot rows lets a single <1 MB mmap pack cover every
 * movie and TV episode with zero network bytes at boot and nanosecond expansion.
 */
class SourcePack private constructor(
    private val buf: ByteBuffer,
    val sweepDay: Int,
    val rowCount: Int,
    val familyCount: Int,
    private val familyOffset: Int,
    private val rowOffset: Int,
    private val families: Array<FamilyEntry>,
    private val rowOffsets: IntArray
) {
    data class FamilyEntry(
        val id: FamilyId,
        val baseUrl: String,
        val mirrorCount: Int
    )

    data class Row(
        val sourceId: SourceId,
        val familyId: FamilyId,
        val label: String,
        val baseUrl: String,
        val pathTemplate: String,
        val slot: Int,
        val typeMask: Int,
        val delivery: DeliveryKind,
        val verdict: Verdict,
        val weight: Int,
        val ttlSec: Int,
        val height: Int,
        val acceptsMask: Int
    ) {
        /** Expands `{tmdb}`, `{imdb}`, `{type}`, `{s}`, `{e}`, `{slot}` in nanoseconds. */
        fun expandUrl(bag: IdBag, season: Int?, episode: Int?): String {
            val typeStr = if (bag.type == MediaType.MOVIE) "movie" else "tv"
            val sStr = (season ?: 1).coerceAtLeast(1).toString()
            val eStr = (episode ?: 1).coerceAtLeast(1).toString()
            val rawPath = pathTemplate
                .replace("{tmdb}", bag.tmdbId.toString())
                .replace("{imdb}", bag.imdb.orEmpty())
                .replace("{type}", typeStr)
                .replace("{s}", sStr)
                .replace("{season}", sStr)
                .replace("{e}", eStr)
                .replace("{episode}", eStr)
                .replace("{slot}", slot.toString())
            return if (rawPath.startsWith("https://") || rawPath.startsWith("http://")) rawPath
            else baseUrl.trimEnd('/') + if (rawPath.startsWith('/')) rawPath else "/$rawPath"
        }

        fun accepts(space: IdSpace): Boolean = (acceptsMask and (1 shl space.code)) != 0
    }

    /** Lazy candidate sequence in pre-sorted descending-weight order. */
    fun candidates(bag: IdBag, type: MediaType, limit: Int = 400): Sequence<Row> = sequence {
        if (limit <= 0 || rowCount <= 0) return@sequence
        val availableSpacesMask =
            (if (bag.idFor(IdSpace.TMDB) != null) 1 shl IdSpace.TMDB.code else 0) or
                (if (bag.idFor(IdSpace.IMDB) != null) 1 shl IdSpace.IMDB.code else 0) or
                (if (bag.idFor(IdSpace.TITLEKEY) != null) 1 shl IdSpace.TITLEKEY.code else 0)
        var emitted = 0
        for (i in 0 until rowCount) {
            if (emitted >= limit) break
            val row = readRow(i) ?: continue
            if ((row.typeMask and type.bit) == 0) continue
            if ((row.acceptsMask and availableSpacesMask) == 0) continue
            yield(row)
            emitted++
        }
    }

    fun activeHosts(): Set<String> = families.mapNotNullTo(LinkedHashSet()) { f ->
        runCatching { java.net.URI(f.baseUrl).host?.lowercase()?.removePrefix("www.") }.getOrNull()
    }

    fun readRow(index: Int): Row? {
        if (index < 0 || index >= rowCount) return null
        return runCatching {
            val pos = rowOffsets[index]
            val local = buf.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            local.position(pos)
            val famIdx = local.getShort().toInt() and 0xFFFF
            if (famIdx >= families.size) return null
            val fam = families[famIdx]
            val slot = local.getShort().toInt() and 0xFFFF
            val typeMask = local.get().toInt() and 0xFF
            val acceptsMask = local.get().toInt() and 0xFF
            val delivery = DeliveryKind.fromCode(local.get().toInt() and 0xFF)
            val verdict = Verdict.fromCode(local.get().toInt() and 0xFF)
            val weight = local.getInt()
            val ttlSec = local.getInt()
            val height = local.getShort().toInt() and 0xFFFF
            val srcId = readShortString(local)
            val label = readShortString(local)
            val pathTpl = readShortString(local)
            Row(
                sourceId = SourceId(srcId),
                familyId = fam.id,
                label = label,
                baseUrl = fam.baseUrl,
                pathTemplate = pathTpl,
                slot = slot,
                typeMask = typeMask,
                delivery = delivery,
                verdict = verdict,
                weight = weight,
                ttlSec = ttlSec,
                height = height,
                acceptsMask = acceptsMask
            )
        }.getOrNull()
    }

    companion object {
        const val MAGIC = "NVPK"
        const val SUPPORTED_VERSION = 1
        const val HEADER_SIZE = 60

        fun empty(): SourcePack = SourcePack(
            buf = ByteBuffer.allocate(0),
            sweepDay = 0,
            rowCount = 0,
            familyCount = 0,
            familyOffset = 0,
            rowOffset = 0,
            families = emptyArray(),
            rowOffsets = IntArray(0)
        )

        /** Memory-maps a pack file directly from disk (zero Dalvik heap copy). */
        fun openFile(file: File): SourcePack {
            if (!file.exists() || file.length() < HEADER_SIZE) return empty()
            return runCatching {
                RandomAccessFile(file, "r").use { raf ->
                    val mapped = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0L, raf.length())
                    openBuffer(mapped, verifyHash = true)
                }
            }.getOrDefault(empty())
        }

        /** Memory-maps an uncompressed Android asset file descriptor directly (`noCompress += "pack"`). */
        fun openChannel(channel: FileChannel, offset: Long, length: Long): SourcePack {
            if (length < HEADER_SIZE) return empty()
            return runCatching {
                val mapped = channel.map(FileChannel.MapMode.READ_ONLY, offset, length)
                openBuffer(mapped, verifyHash = true)
            }.getOrDefault(empty())
        }

        /** Opens from raw bytes (used by JVM unit tests and `ReaderFuzz`). */
        fun openBytes(bytes: ByteArray, verifyHash: Boolean = true): SourcePack =
            runCatching { openBuffer(ByteBuffer.wrap(bytes), verifyHash = verifyHash) }.getOrDefault(empty())

        /** Fuzz-safe parser: returns [empty] instead of throwing on any corrupt or truncated buffer. */
        fun openBuffer(raw: ByteBuffer, verifyHash: Boolean = true): SourcePack {
            return runCatching {
                val limit = raw.limit()
                if (limit < HEADER_SIZE) return empty()
                val buf = raw.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                buf.position(0)
                val magic = ByteArray(4)
                buf.get(magic)
                if (String(magic, Charsets.US_ASCII) != MAGIC) return empty()
                val version = buf.getShort().toInt() and 0xFFFF
                if (version <= 0 || version > SUPPORTED_VERSION) return empty()
                buf.getShort() // flags
                val sweepDay = buf.getInt()
                val rowCount = buf.getInt()
                val familyCount = buf.getInt()
                val familyOffset = buf.getInt()
                val rowOffset = buf.getInt()
                if (rowCount < 0 || familyCount < 0 || rowCount > 250_000 || familyCount > 50_000) return empty()
                if (familyOffset < HEADER_SIZE || rowOffset < familyOffset || rowOffset > limit) return empty()

                val storedHash = ByteArray(32)
                buf.get(storedHash)
                if (verifyHash) {
                    val md = MessageDigest.getInstance("SHA-256")
                    val body = buf.duplicate()
                    body.position(HEADER_SIZE)
                    val chunk = ByteArray(minOf(8192, limit - HEADER_SIZE).coerceAtLeast(1))
                    while (body.hasRemaining()) {
                        val take = minOf(chunk.size, body.remaining())
                        body.get(chunk, 0, take)
                        md.update(chunk, 0, take)
                    }
                    if (!md.digest().contentEquals(storedHash)) return empty()
                }

                buf.position(familyOffset)
                val families = Array(familyCount) {
                    val id = FamilyId(readShortString(buf))
                    val base = readShortString(buf)
                    val mirrors = buf.getShort().toInt() and 0xFFFF
                    FamilyEntry(id, base, mirrors)
                }

                buf.position(rowOffset)
                val rowOffsets = IntArray(rowCount)
                for (i in 0 until rowCount) {
                    if (buf.remaining() < 18) return empty()
                    rowOffsets[i] = buf.position()
                    buf.position(buf.position() + 18)
                    val srcLen = buf.getShort().toInt() and 0xFFFF
                    if (srcLen > buf.remaining()) return empty()
                    buf.position(buf.position() + srcLen)
                    val lblLen = buf.getShort().toInt() and 0xFFFF
                    if (lblLen > buf.remaining()) return empty()
                    buf.position(buf.position() + lblLen)
                    val pathLen = buf.getShort().toInt() and 0xFFFF
                    if (pathLen > buf.remaining()) return empty()
                    buf.position(buf.position() + pathLen)
                }

                SourcePack(
                    buf = buf,
                    sweepDay = sweepDay,
                    rowCount = rowCount,
                    familyCount = familyCount,
                    familyOffset = familyOffset,
                    rowOffset = rowOffset,
                    families = families,
                    rowOffsets = rowOffsets
                )
            }.getOrDefault(empty())
        }

        private fun readShortString(buf: ByteBuffer): String {
            val len = buf.getShort().toInt() and 0xFFFF
            if (len == 0) return ""
            if (len > buf.remaining()) error("truncated string")
            val b = ByteArray(len)
            buf.get(b)
            return String(b, Charsets.UTF_8)
        }
    }
}
