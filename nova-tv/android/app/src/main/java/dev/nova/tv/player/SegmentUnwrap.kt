package dev.nova.tv.player

/**
 * Unwraps image-prefixed MPEG-TS segments used by anime CDNs:
 *  - MegaPlay (`tcdn`): 252-byte PNG prefix before the MPEG-TS `0x47` sync byte.
 *  - FlixCloud (`HD-2`): 8-byte PNG or 12-byte WebP header, optionally XOR-masked
 *    with a repeating 16-byte key.
 */
object SegmentUnwrap {
    private val flixXorKey = byteArrayOf(
        157.toByte(), 42, 241.toByte(), 71, 179.toByte(), 142.toByte(), 92, 112,
        166.toByte(), 25, 228.toByte(), 59, 216.toByte(), 98, 15, 197.toByte()
    )

    private val pngMagic = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    )

    fun unwrap(raw: ByteArray): ByteArray {
        if (raw.size > 260 && hasPngHeader(raw) && raw[252] == 0x47.toByte()) {
            return raw.copyOfRange(252, raw.size)
        }
        val offset = when {
            isWebp(raw) -> 12
            hasPngHeader(raw) -> 8
            else -> return raw
        }
        if (raw.size <= offset) return raw
        val out = raw.copyOfRange(offset, raw.size)
        if (out[0] != 0x47.toByte()) {
            for (i in out.indices) {
                out[i] = (out[i].toInt() xor flixXorKey[i % flixXorKey.size].toInt()).toByte()
            }
        }
        return out
    }

    private fun hasPngHeader(b: ByteArray): Boolean =
        b.size >= pngMagic.size && pngMagic.indices.all { b[it] == pngMagic[it] }

    private fun isWebp(b: ByteArray): Boolean =
        b.size > 12 &&
            b[0] == 'R'.code.toByte() && b[1] == 'I'.code.toByte() &&
            b[2] == 'F'.code.toByte() && b[3] == 'F'.code.toByte() &&
            b[8] == 'W'.code.toByte() && b[9] == 'E'.code.toByte() &&
            b[10] == 'B'.code.toByte() && b[11] == 'P'.code.toByte()
}
