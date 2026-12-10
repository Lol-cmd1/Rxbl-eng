package com.example.rbx.parser

import java.io.IOException

/**
 * Pure-Kotlin LZ4 raw block decompressor for Roblox binary (.rbxl) chunk payloads.
 */
object Lz4BlockDecoder {

    fun decompress(src: ByteArray, uncompressedLength: Int): ByteArray {
        if (uncompressedLength <= 0) return ByteArray(0)
        val dst = ByteArray(uncompressedLength)
        var sOff = 0
        var dOff = 0
        val sEnd = src.size

        while (sOff < sEnd) {
            val token = src[sOff++].toInt() and 0xFF
            var literalLen = token ushr 4
            if (literalLen == 0x0F) {
                var lenByte: Int
                do {
                    if (sOff >= sEnd) throw IOException("Truncated LZ4 literal length")
                    lenByte = src[sOff++].toInt() and 0xFF
                    literalLen += lenByte
                } while (lenByte == 0xFF)
            }

            if (literalLen > 0) {
                if (sOff + literalLen > sEnd || dOff + literalLen > uncompressedLength) {
                    throw IOException("LZ4 literal out of bounds (sOff=$sOff, dOff=$dOff, len=$literalLen)")
                }
                System.arraycopy(src, sOff, dst, dOff, literalLen)
                sOff += literalLen
                dOff += literalLen
            }

            if (sOff >= sEnd || dOff >= uncompressedLength) break

            if (sOff + 2 > sEnd) throw IOException("Truncated LZ4 match offset")
            val offset = (src[sOff].toInt() and 0xFF) or ((src[sOff + 1].toInt() and 0xFF) shl 8)
            sOff += 2
            if (offset == 0 || offset > dOff) {
                throw IOException("Invalid LZ4 match offset: $offset at dOff=$dOff")
            }

            var matchLen = (token and 0x0F) + 4
            if ((token and 0x0F) == 0x0F) {
                var lenByte: Int
                do {
                    if (sOff >= sEnd) throw IOException("Truncated LZ4 match length")
                    lenByte = src[sOff++].toInt() and 0xFF
                    matchLen += lenByte
                } while (lenByte == 0xFF)
            }

            if (dOff + matchLen > uncompressedLength) {
                throw IOException("LZ4 match exceeds uncompressedLength ($dOff + $matchLen > $uncompressedLength)")
            }

            var matchPos = dOff - offset
            // Copy byte-by-byte to correctly handle overlapping RLE matches (offset < matchLen)
            for (i in 0 until matchLen) {
                dst[dOff++] = dst[matchPos++]
            }
        }
        return dst
    }
}
