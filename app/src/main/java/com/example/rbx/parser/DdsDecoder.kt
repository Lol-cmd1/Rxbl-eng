package com.example.rbx.parser

import android.graphics.Bitmap
import com.example.rbx.engine.DiagLog
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class DdsImage(
    val width: Int,
    val height: Int,
    val argbPixels: IntArray,
    val hasAlpha: Boolean
) {
    fun toBitmap(useRgb565IfOpaque: Boolean = false): Bitmap {
        val cfg = if (!hasAlpha && useRgb565IfOpaque) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.setPixels(argbPixels, 0, width, 0, 0, width, height)
        if (cfg == Bitmap.Config.RGB_565) {
            val converted = bmp.copy(Bitmap.Config.RGB_565, false)
            if (converted != null) {
                bmp.recycle()
                return converted
            }
        }
        return bmp
    }
}

/**
 * Lightweight DDS decoder supporting top-mip DXT1, DXT3, DXT5, and uncompressed 32-bit RGBA/BGRA.
 */
object DdsDecoder {
    private const val DDS_MAGIC = 0x20534444 // "DDS " little-endian
    private const val HEADER_SIZE = 124
    private const val PIXEL_OFFSET = 128
    private const val MAX_DIM = 2048

    private const val DDPF_ALPHAPIXELS = 0x1
    private const val DDPF_FOURCC = 0x4
    private const val DDPF_RGB = 0x40

    private const val FOURCC_DXT1 = 0x31545844 // "DXT1"
    private const val FOURCC_DXT3 = 0x33545844 // "DXT3"
    private const val FOURCC_DXT5 = 0x35545844 // "DXT5"

    fun isDds(bytes: ByteArray): Boolean =
        bytes.size >= PIXEL_OFFSET &&
            bytes[0] == 'D'.code.toByte() &&
            bytes[1] == 'D'.code.toByte() &&
            bytes[2] == 'S'.code.toByte() &&
            bytes[3] == ' '.code.toByte()

    fun decode(bytes: ByteArray, maxDim: Int = MAX_DIM): DdsImage? {
        if (!isDds(bytes)) return null
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val magic = buf.getInt(0)
        if (magic != DDS_MAGIC) return null
        val dwSize = buf.getInt(4)
        if (dwSize != HEADER_SIZE) {
            DiagLog.warn("DdsDecoder", "Invalid DDS header size: $dwSize")
            return null
        }

        val height = buf.getInt(12)
        val width = buf.getInt(16)
        if (width <= 0 || height <= 0 || width > maxDim || height > maxDim) {
            DiagLog.warn("DdsDecoder", "Unsupported DDS dimensions: ${width}x$height")
            return null
        }

        // DDS_PIXELFORMAT starts at offset 76: dwSize(76), dwFlags(80), dwFourCC(84), dwRGBBitCount(88),
        // dwRBitMask(92), dwGBitMask(96), dwBBitMask(100), dwABitMask(104)
        val pfFlags = buf.getInt(80)
        val fourCc = buf.getInt(84)

        if ((pfFlags and DDPF_FOURCC) != 0) {
            return when (fourCc) {
                FOURCC_DXT1 -> decodeDxt1(bytes, width, height)
                FOURCC_DXT3 -> decodeDxt3(bytes, width, height)
                FOURCC_DXT5 -> decodeDxt5(bytes, width, height)
                else -> {
                    val tag = String(
                        byteArrayOf(
                            (fourCc and 0xFF).toByte(),
                            ((fourCc ushr 8) and 0xFF).toByte(),
                            ((fourCc ushr 16) and 0xFF).toByte(),
                            ((fourCc ushr 24) and 0xFF).toByte()
                        )
                    )
                    DiagLog.warn("DdsDecoder", "Unsupported DDS FourCC: $tag")
                    null
                }
            }
        }

        if ((pfFlags and DDPF_RGB) != 0) {
            val bitCount = buf.getInt(88)
            val rMask = buf.getInt(92)
            val gMask = buf.getInt(96)
            val bMask = buf.getInt(100)
            val aMask = if ((pfFlags and DDPF_ALPHAPIXELS) != 0) buf.getInt(104) else 0
            if (bitCount != 32) {
                DiagLog.warn("DdsDecoder", "Unsupported uncompressed DDS bitCount: $bitCount")
                return null
            }
            return decodeUncompressed32(bytes, width, height, rMask, gMask, bMask, aMask)
        }

        DiagLog.warn("DdsDecoder", "Unsupported DDS pixel format flags=0x${pfFlags.toString(16)}")
        return null
    }

    private fun decodeUncompressed32(
        bytes: ByteArray,
        width: Int,
        height: Int,
        rMask: Int,
        gMask: Int,
        bMask: Int,
        aMask: Int
    ): DdsImage? {
        val needed = PIXEL_OFFSET.toLong() + width.toLong() * height.toLong() * 4L
        if (bytes.size.toLong() < needed) {
            DiagLog.warn("DdsDecoder", "Truncated uncompressed DDS (${bytes.size} < $needed)")
            return null
        }
        val buf = ByteBuffer.wrap(bytes, PIXEL_OFFSET, width * height * 4).order(ByteOrder.LITTLE_ENDIAN)
        val out = IntArray(width * height)
        val rShift = Integer.numberOfTrailingZeros(rMask.takeIf { it != 0 } ?: 0x00FF0000)
        val gShift = Integer.numberOfTrailingZeros(gMask.takeIf { it != 0 } ?: 0x0000FF00)
        val bShift = Integer.numberOfTrailingZeros(bMask.takeIf { it != 0 } ?: 0x000000FF)
        val aShift = if (aMask != 0) Integer.numberOfTrailingZeros(aMask) else 24
        var hasAlpha = false
        for (i in out.indices) {
            val px = buf.int
            val r = (px ushr rShift) and 0xFF
            val g = (px ushr gShift) and 0xFF
            val b = (px ushr bShift) and 0xFF
            val a = if (aMask != 0) ((px ushr aShift) and 0xFF) else 255
            if (a < 254) hasAlpha = true
            out[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        return DdsImage(width, height, out, hasAlpha)
    }

    private fun decodeDxt1(bytes: ByteArray, width: Int, height: Int): DdsImage? {
        val blocksX = (width + 3) / 4
        val blocksY = (height + 3) / 4
        val needed = PIXEL_OFFSET.toLong() + blocksX.toLong() * blocksY.toLong() * 8L
        if (bytes.size.toLong() < needed) {
            DiagLog.warn("DdsDecoder", "Truncated DXT1 DDS (${bytes.size} < $needed)")
            return null
        }
        val buf = ByteBuffer.wrap(bytes, PIXEL_OFFSET, (blocksX * blocksY * 8)).order(ByteOrder.LITTLE_ENDIAN)
        val out = IntArray(width * height)
        val palette = IntArray(4)
        var hasAlpha = false

        for (by in 0 until blocksY) {
            for (bx in 0 until blocksX) {
                val c0 = buf.short.toInt() and 0xFFFF
                val c1 = buf.short.toInt() and 0xFFFF
                val indices = buf.int
                val rgb0 = rgb565ToRgb888(c0)
                val rgb1 = rgb565ToRgb888(c1)
                palette[0] = (0xFF shl 24) or rgb0
                palette[1] = (0xFF shl 24) or rgb1
                if (c0 > c1) {
                    palette[2] = (0xFF shl 24) or blendRgb(rgb0, rgb1, 2, 1, 3)
                    palette[3] = (0xFF shl 24) or blendRgb(rgb0, rgb1, 1, 2, 3)
                } else {
                    palette[2] = (0xFF shl 24) or blendRgb(rgb0, rgb1, 1, 1, 2)
                    palette[3] = 0x00000000
                }

                for (py in 0 until 4) {
                    val y = by * 4 + py
                    if (y >= height) continue
                    for (px in 0 until 4) {
                        val x = bx * 4 + px
                        if (x >= width) continue
                        val code = (indices ushr ((py * 4 + px) * 2)) and 0x3
                        val argb = palette[code]
                        if ((argb ushr 24) < 254) hasAlpha = true
                        out[y * width + x] = argb
                    }
                }
            }
        }
        return DdsImage(width, height, out, hasAlpha)
    }

    private fun decodeDxt3(bytes: ByteArray, width: Int, height: Int): DdsImage? {
        val blocksX = (width + 3) / 4
        val blocksY = (height + 3) / 4
        val needed = PIXEL_OFFSET.toLong() + blocksX.toLong() * blocksY.toLong() * 16L
        if (bytes.size.toLong() < needed) {
            DiagLog.warn("DdsDecoder", "Truncated DXT3 DDS (${bytes.size} < $needed)")
            return null
        }
        val buf = ByteBuffer.wrap(bytes, PIXEL_OFFSET, (blocksX * blocksY * 16)).order(ByteOrder.LITTLE_ENDIAN)
        val out = IntArray(width * height)
        val palette = IntArray(4)
        var hasAlpha = false

        for (by in 0 until blocksY) {
            for (bx in 0 until blocksX) {
                val alpha64 = buf.long
                val c0 = buf.short.toInt() and 0xFFFF
                val c1 = buf.short.toInt() and 0xFFFF
                val indices = buf.int
                val rgb0 = rgb565ToRgb888(c0)
                val rgb1 = rgb565ToRgb888(c1)
                palette[0] = rgb0
                palette[1] = rgb1
                palette[2] = blendRgb(rgb0, rgb1, 2, 1, 3)
                palette[3] = blendRgb(rgb0, rgb1, 1, 2, 3)

                for (py in 0 until 4) {
                    val y = by * 4 + py
                    if (y >= height) continue
                    for (px in 0 until 4) {
                        val x = bx * 4 + px
                        if (x >= width) continue
                        val bitIdx = py * 4 + px
                        val a4 = ((alpha64 ushr (bitIdx * 4)) and 0xFL).toInt()
                        val a8 = (a4 shl 4) or a4
                        if (a8 < 254) hasAlpha = true
                        val code = (indices ushr (bitIdx * 2)) and 0x3
                        out[y * width + x] = (a8 shl 24) or palette[code]
                    }
                }
            }
        }
        return DdsImage(width, height, out, hasAlpha)
    }

    private fun decodeDxt5(bytes: ByteArray, width: Int, height: Int): DdsImage? {
        val blocksX = (width + 3) / 4
        val blocksY = (height + 3) / 4
        val needed = PIXEL_OFFSET.toLong() + blocksX.toLong() * blocksY.toLong() * 16L
        if (bytes.size.toLong() < needed) {
            DiagLog.warn("DdsDecoder", "Truncated DXT5 DDS (${bytes.size} < $needed)")
            return null
        }
        val buf = ByteBuffer.wrap(bytes, PIXEL_OFFSET, (blocksX * blocksY * 16)).order(ByteOrder.LITTLE_ENDIAN)
        val out = IntArray(width * height)
        val alphaPal = IntArray(8)
        val colorPal = IntArray(4)
        var hasAlpha = false

        for (by in 0 until blocksY) {
            for (bx in 0 until blocksX) {
                val a0 = buf.get().toInt() and 0xFF
                val a1 = buf.get().toInt() and 0xFF
                var aBits = 0L
                for (b in 0 until 6) {
                    aBits = aBits or ((buf.get().toLong() and 0xFFL) shl (b * 8))
                }
                alphaPal[0] = a0
                alphaPal[1] = a1
                if (a0 > a1) {
                    for (k in 1..6) alphaPal[k + 1] = ((7 - k) * a0 + k * a1) / 7
                } else {
                    for (k in 1..4) alphaPal[k + 1] = ((5 - k) * a0 + k * a1) / 5
                    alphaPal[6] = 0
                    alphaPal[7] = 255
                }

                val c0 = buf.short.toInt() and 0xFFFF
                val c1 = buf.short.toInt() and 0xFFFF
                val indices = buf.int
                val rgb0 = rgb565ToRgb888(c0)
                val rgb1 = rgb565ToRgb888(c1)
                colorPal[0] = rgb0
                colorPal[1] = rgb1
                colorPal[2] = blendRgb(rgb0, rgb1, 2, 1, 3)
                colorPal[3] = blendRgb(rgb0, rgb1, 1, 2, 3)

                for (py in 0 until 4) {
                    val y = by * 4 + py
                    if (y >= height) continue
                    for (px in 0 until 4) {
                        val x = bx * 4 + px
                        if (x >= width) continue
                        val bitIdx = py * 4 + px
                        val aCode = ((aBits ushr (bitIdx * 3)) and 0x7L).toInt()
                        val a8 = alphaPal[aCode]
                        if (a8 < 254) hasAlpha = true
                        val cCode = (indices ushr (bitIdx * 2)) and 0x3
                        out[y * width + x] = (a8 shl 24) or colorPal[cCode]
                    }
                }
            }
        }
        return DdsImage(width, height, out, hasAlpha)
    }

    private fun rgb565ToRgb888(c: Int): Int {
        val r5 = (c ushr 11) and 0x1F
        val g6 = (c ushr 5) and 0x3F
        val b5 = c and 0x1F
        val r = (r5 shl 3) or (r5 ushr 2)
        val g = (g6 shl 2) or (g6 ushr 4)
        val b = (b5 shl 3) or (b5 ushr 2)
        return (r shl 16) or (g shl 8) or b
    }

    private fun blendRgb(rgb0: Int, rgb1: Int, w0: Int, w1: Int, div: Int): Int {
        val r = (((rgb0 ushr 16) and 0xFF) * w0 + ((rgb1 ushr 16) and 0xFF) * w1) / div
        val g = (((rgb0 ushr 8) and 0xFF) * w0 + ((rgb1 ushr 8) and 0xFF) * w1) / div
        val b = ((rgb0 and 0xFF) * w0 + (rgb1 and 0xFF) * w1) / div
        return (r shl 16) or (g shl 8) or b
    }
}
