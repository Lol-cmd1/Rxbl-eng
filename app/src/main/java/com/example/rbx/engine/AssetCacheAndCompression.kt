package com.example.rbx.engine

import android.graphics.Bitmap
import android.opengl.GLES30
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Thread-safe byte-bounded LRU cache for decoded [Bitmap] assets.
 * Preserves map-like accessors (`get`, `set`, `containsKey`, `remove`, `clear`)
 * while bounding heap/native bitmap memory.
 */
class BitmapLruCache(
    maxBytes: Long = 48L * 1024L * 1024L,
    private val byteSizer: (Bitmap) -> Long = { bmp ->
        val bytes = bmp.allocationByteCount.toLong()
        if (bytes > 0L) bytes else (bmp.width.toLong() * bmp.height.toLong() * 4L).coerceAtLeast(1024L)
    }
) {
    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry>(32, 0.75f, true)

    private class Entry(val bitmap: Bitmap, val bytes: Long)

    var maxBytes: Long = maxBytes.coerceAtLeast(1024L * 1024L)
        set(value) {
            val clamped = value.coerceAtLeast(1024L * 1024L)
            synchronized(lock) {
                field = clamped
                trimToSizeLocked(clamped)
            }
        }

    var currentBytes: Long = 0L
        private set

    var evictionCount: Long = 0L
        private set

    val size: Int
        get() = synchronized(lock) { entries.size }

    val values: List<Bitmap>
        get() = synchronized(lock) { entries.values.map { it.bitmap } }

    operator fun get(key: String): Bitmap? = synchronized(lock) {
        val e = entries[key] ?: return null
        if (e.bitmap.isRecycled) {
            entries.remove(key)
            currentBytes = (currentBytes - e.bytes).coerceAtLeast(0L)
            return null
        }
        e.bitmap
    }

    operator fun set(key: String, value: Bitmap) {
        put(key, value)
    }

    fun put(key: String, value: Bitmap) {
        val bytes = byteSizer(value).coerceAtLeast(1L)
        synchronized(lock) {
            val prev = entries.remove(key)
            if (prev != null) {
                currentBytes = (currentBytes - prev.bytes).coerceAtLeast(0L)
            }
            if (bytes <= maxBytes) {
                entries[key] = Entry(value, bytes)
                currentBytes += bytes
                trimToSizeLocked(maxBytes)
            } else {
                // Single bitmap exceeds total budget: store temporarily or evict everything else if small enough
                trimToSizeLocked(0L)
                entries[key] = Entry(value, bytes)
                currentBytes = bytes
            }
        }
    }

    fun containsKey(key: String): Boolean = get(key) != null

    fun remove(key: String): Bitmap? = synchronized(lock) {
        val prev = entries.remove(key) ?: return null
        currentBytes = (currentBytes - prev.bytes).coerceAtLeast(0L)
        prev.bitmap
    }

    fun clear(recycleBitmaps: Boolean = false) {
        val toRecycle = if (recycleBitmaps) ArrayList<Bitmap>() else null
        synchronized(lock) {
            if (toRecycle != null) {
                entries.values.forEach { toRecycle.add(it.bitmap) }
            }
            entries.clear()
            currentBytes = 0L
        }
        toRecycle?.forEach { if (!it.isRecycled) it.recycle() }
    }

    fun keysSnapshot(): Set<String> = synchronized(lock) { LinkedHashSet(entries.keys) }

    private fun trimToSizeLocked(limit: Long) {
        val iter = entries.entries.iterator()
        while (currentBytes > limit && iter.hasNext()) {
            val eldest = iter.next()
            currentBytes = (currentBytes - eldest.value.bytes).coerceAtLeast(0L)
            iter.remove()
            evictionCount++
        }
    }
}

data class PreparedMipLevel(
    val width: Int,
    val height: Int,
    val data: ByteBuffer,
    val byteSize: Int
)

data class PreparedTextureData(
    val assetId: String,
    val width: Int,
    val height: Int,
    val compressedFormat: Int, // 0 = uncompressed RGBA8888, else GLES30.GL_COMPRESSED_*
    val hasAlpha: Boolean,
    val mipLevels: List<PreparedMipLevel>,
    val totalBytes: Long,
    val qualityCapUsed: Int
)

/**
 * Thread-safe byte-bounded LRU cache for CPU-prepared mipmap / ETC2 texture payloads.
 */
class PreparedTextureLruCache(maxBytes: Long = 48L * 1024L * 1024L) {
    private val lock = Any()
    private val entries = LinkedHashMap<String, PreparedTextureData>(32, 0.75f, true)

    var maxBytes: Long = maxBytes.coerceAtLeast(1024L * 1024L)
        set(value) {
            val clamped = value.coerceAtLeast(1024L * 1024L)
            synchronized(lock) {
                field = clamped
                trimToSizeLocked(clamped)
            }
        }

    var currentBytes: Long = 0L
        private set

    val size: Int
        get() = synchronized(lock) { entries.size }

    operator fun get(key: String): PreparedTextureData? = synchronized(lock) { entries[key] }

    fun put(key: String, data: PreparedTextureData) {
        synchronized(lock) {
            val prev = entries.remove(key)
            if (prev != null) {
                currentBytes = (currentBytes - prev.totalBytes).coerceAtLeast(0L)
            }
            entries[key] = data
            currentBytes += data.totalBytes
            trimToSizeLocked(maxBytes)
        }
    }

    fun remove(key: String): PreparedTextureData? = synchronized(lock) {
        val prev = entries.remove(key) ?: return null
        currentBytes = (currentBytes - prev.totalBytes).coerceAtLeast(0L)
        prev
    }

    fun clear() = synchronized(lock) {
        entries.clear()
        currentBytes = 0L
    }

    private fun trimToSizeLocked(limit: Long) {
        val iter = entries.entries.iterator()
        while (currentBytes > limit && iter.hasNext()) {
            val eldest = iter.next()
            currentBytes = (currentBytes - eldest.value.totalBytes).coerceAtLeast(0L)
            iter.remove()
        }
    }
}

data class GpuTextureEntry(
    val texId: Int,
    val byteSize: Long,
    val qualityGeneration: Int,
    var lastUsedFrame: Int
)

/**
 * VRAM-bounded LRU cache for OpenGL ES texture handles.
 * Protects textures already bound in [currentFrame] from mid-frame eviction.
 */
class GpuTextureLruCache(
    maxBytes: Long = 96L * 1024L * 1024L,
    maxEntries: Int = 384,
    private val onDeleteTexture: (Int) -> Unit = { texId ->
        GLES30.glDeleteTextures(1, intArrayOf(texId), 0)
    }
) {
    private val entries = LinkedHashMap<String, GpuTextureEntry>(64, 0.75f, true)

    var maxBytes: Long = maxBytes.coerceAtLeast(4L * 1024L * 1024L)
    var maxEntries: Int = maxEntries.coerceAtLeast(1)
    var currentBytes: Long = 0L
        private set
    var evictionCount: Long = 0L
        private set

    val size: Int get() = entries.size

    fun getEntry(key: String, currentFrame: Int): GpuTextureEntry? {
        val e = entries[key] ?: return null
        e.lastUsedFrame = currentFrame
        return e
    }

    fun put(key: String, texId: Int, byteSize: Long, qualityGeneration: Int, currentFrame: Int) {
        val clampedBytes = byteSize.coerceAtLeast(1024L)
        val prev = entries.remove(key)
        if (prev != null) {
            currentBytes = (currentBytes - prev.byteSize).coerceAtLeast(0L)
            if (prev.texId != texId && prev.texId != 0) {
                onDeleteTexture(prev.texId)
            }
        }
        entries[key] = GpuTextureEntry(texId, clampedBytes, qualityGeneration, currentFrame)
        currentBytes += clampedBytes
        trim(currentFrame)
    }

    fun trim(currentFrame: Int) {
        val iter = entries.entries.iterator()
        while ((currentBytes > maxBytes || entries.size > maxEntries) && iter.hasNext()) {
            val eldest = iter.next()
            if (eldest.value.lastUsedFrame >= currentFrame) {
                continue
            }
            currentBytes = (currentBytes - eldest.value.byteSize).coerceAtLeast(0L)
            val texId = eldest.value.texId
            iter.remove()
            evictionCount++
            if (texId != 0) onDeleteTexture(texId)
        }
    }

    fun clear() {
        for (e in entries.values) {
            if (e.texId != 0) onDeleteTexture(e.texId)
        }
        entries.clear()
        currentBytes = 0L
    }
}

/**
 * Pure-Kotlin background mipmap builder and ETC2 block compressor (OpenGL ES 3.0 mandatory formats):
 * - [GLES30.GL_COMPRESSED_RGB8_ETC2] (8 bytes per 4x4 block) for opaque textures
 * - [GLES30.GL_COMPRESSED_RGBA8_ETC2_EAC] (16 bytes per 4x4 block) for alpha textures
 */
object Etc2Compressor {

    const val GL_COMPRESSED_RGB8_ETC2 = 0x9274
    const val GL_COMPRESSED_RGBA8_ETC2_EAC = 0x9278

    // Minimum max(width, height) threshold to use ETC2 block compression vs raw RGBA mips
    const val COMPRESSION_MIN_DIM = 128

    private val ETC_MOD_TABLES = arrayOf(
        intArrayOf(2, 8, -2, -8),
        intArrayOf(5, 17, -5, -17),
        intArrayOf(9, 29, -9, -29),
        intArrayOf(13, 42, -13, -42),
        intArrayOf(18, 60, -18, -60),
        intArrayOf(24, 80, -24, -80),
        intArrayOf(33, 106, -33, -106),
        intArrayOf(47, 183, -47, -183)
    )

    private val EAC_MOD_TABLES = arrayOf(
        intArrayOf(-3, -6, -9, -15, 2, 5, 8, 14),
        intArrayOf(-3, -7, -10, -13, 2, 6, 9, 12),
        intArrayOf(-2, -5, -8, -13, 1, 4, 7, 12),
        intArrayOf(-2, -4, -6, -13, 1, 3, 5, 12),
        intArrayOf(-3, -6, -8, -12, 2, 5, 7, 11),
        intArrayOf(-3, -7, -9, -11, 2, 6, 8, 10),
        intArrayOf(-4, -7, -8, -11, 3, 6, 7, 10),
        intArrayOf(-3, -5, -8, -11, 2, 4, 7, 10),
        intArrayOf(-2, -6, -8, -10, 1, 5, 7, 9),
        intArrayOf(-2, -5, -8, -10, 1, 4, 7, 9),
        intArrayOf(-2, -4, -8, -10, 1, 3, 7, 9),
        intArrayOf(-2, -4, -7, -10, 1, 3, 6, 9),
        intArrayOf(-1, -3, -6, -10, 0, 2, 5, 9),
        intArrayOf(-1, -2, -4, -10, 0, 1, 3, 9),
        intArrayOf(-1, -2, -3, -9, 0, 1, 2, 8),
        intArrayOf(-1, -2, -3, -8, 0, 1, 2, 7)
    )

    fun prepareFromBitmap(
        assetId: String,
        bitmap: Bitmap,
        qualityCapUsed: Int,
        enableCompression: Boolean = true
    ): PreparedTextureData {
        val w = bitmap.width.coerceAtLeast(1)
        val h = bitmap.height.coerceAtLeast(1)
        val argb = IntArray(w * h)
        bitmap.getPixels(argb, 0, w, 0, 0, w, h)
        return prepareFromArgb(assetId, argb, w, h, qualityCapUsed, enableCompression)
    }

    fun prepareFromArgb(
        assetId: String,
        baseArgb: IntArray,
        width: Int,
        height: Int,
        qualityCapUsed: Int,
        enableCompression: Boolean = true
    ): PreparedTextureData {
        val hasAlpha = detectAlpha(baseArgb)
        val useEtc2 = enableCompression && max(width, height) >= COMPRESSION_MIN_DIM
        val format = when {
            !useEtc2 -> 0
            hasAlpha -> GL_COMPRESSED_RGBA8_ETC2_EAC
            else -> GL_COMPRESSED_RGB8_ETC2
        }

        val mips = ArrayList<PreparedMipLevel>(12)
        var curW = width.coerceAtLeast(1)
        var curH = height.coerceAtLeast(1)
        var curPixels = baseArgb
        var totalBytes = 0L

        while (true) {
            val level = if (useEtc2) {
                compressMipLevel(curPixels, curW, curH, hasAlpha)
            } else {
                packRgbaMipLevel(curPixels, curW, curH)
            }
            mips.add(level)
            totalBytes += level.byteSize.toLong()
            if (curW == 1 && curH == 1) break
            val nextW = max(1, curW / 2)
            val nextH = max(1, curH / 2)
            curPixels = downsample2x2(curPixels, curW, curH, nextW, nextH)
            curW = nextW
            curH = nextH
        }

        return PreparedTextureData(
            assetId = assetId,
            width = width,
            height = height,
            compressedFormat = format,
            hasAlpha = hasAlpha,
            mipLevels = mips,
            totalBytes = totalBytes,
            qualityCapUsed = qualityCapUsed
        )
    }

    private fun detectAlpha(argb: IntArray): Boolean {
        for (px in argb) {
            if (((px ushr 24) and 0xFF) < 254) return true
        }
        return false
    }

    internal fun downsample2x2(src: IntArray, srcW: Int, srcH: Int, dstW: Int, dstH: Int): IntArray {
        val dst = IntArray(dstW * dstH)
        for (y in 0 until dstH) {
            val sy0 = min(y * 2, srcH - 1)
            val sy1 = min(sy0 + 1, srcH - 1)
            val row0 = sy0 * srcW
            val row1 = sy1 * srcW
            val dstRow = y * dstW
            for (x in 0 until dstW) {
                val sx0 = min(x * 2, srcW - 1)
                val sx1 = min(sx0 + 1, srcW - 1)
                val p00 = src[row0 + sx0]
                val p10 = src[row0 + sx1]
                val p01 = src[row1 + sx0]
                val p11 = src[row1 + sx1]
                val a = (((p00 ushr 24) and 0xFF) + ((p10 ushr 24) and 0xFF) + ((p01 ushr 24) and 0xFF) + ((p11 ushr 24) and 0xFF) + 2) ushr 2
                val r = (((p00 ushr 16) and 0xFF) + ((p10 ushr 16) and 0xFF) + ((p01 ushr 16) and 0xFF) + ((p11 ushr 16) and 0xFF) + 2) ushr 2
                val g = (((p00 ushr 8) and 0xFF) + ((p10 ushr 8) and 0xFF) + ((p01 ushr 8) and 0xFF) + ((p11 ushr 8) and 0xFF) + 2) ushr 2
                val b = ((p00 and 0xFF) + (p10 and 0xFF) + (p01 and 0xFF) + (p11 and 0xFF) + 2) ushr 2
                dst[dstRow + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return dst
    }

    private fun packRgbaMipLevel(argb: IntArray, width: Int, height: Int): PreparedMipLevel {
        val byteSize = width * height * 4
        val buf = ByteBuffer.allocateDirect(byteSize).order(ByteOrder.nativeOrder())
        for (px in argb) {
            buf.put(((px ushr 16) and 0xFF).toByte())
            buf.put(((px ushr 8) and 0xFF).toByte())
            buf.put((px and 0xFF).toByte())
            buf.put(((px ushr 24) and 0xFF).toByte())
        }
        buf.flip()
        return PreparedMipLevel(width, height, buf, byteSize)
    }

    private fun compressMipLevel(argb: IntArray, width: Int, height: Int, hasAlpha: Boolean): PreparedMipLevel {
        val blocksX = (width + 3) / 4
        val blocksY = (height + 3) / 4
        val blockBytes = if (hasAlpha) 16 else 8
        val totalBytes = blocksX * blocksY * blockBytes
        val out = ByteArray(totalBytes)
        val blockR = IntArray(16)
        val blockG = IntArray(16)
        val blockB = IntArray(16)
        val blockA = IntArray(16)
        val tmpIdxA = IntArray(16)
        val tmpIdxB = IntArray(16)
        val bestIdx = IntArray(16)
        var outPtr = 0

        for (by in 0 until blocksY) {
            val baseY = by * 4
            for (bx in 0 until blocksX) {
                val baseX = bx * 4
                // Load 4x4 block in ETC column-major pixel order: i = x * 4 + y
                for (x in 0 until 4) {
                    val px = min(baseX + x, width - 1)
                    for (y in 0 until 4) {
                        val py = min(baseY + y, height - 1)
                        val c = argb[py * width + px]
                        val i = x * 4 + y
                        blockA[i] = (c ushr 24) and 0xFF
                        blockR[i] = (c ushr 16) and 0xFF
                        blockG[i] = (c ushr 8) and 0xFF
                        blockB[i] = c and 0xFF
                    }
                }
                if (hasAlpha) {
                    encodeEacAlphaBlock(blockA, out, outPtr, tmpIdxA, bestIdx)
                    outPtr += 8
                }
                encodeEtc2IndividualRgbBlock(blockR, blockG, blockB, out, outPtr, tmpIdxA, tmpIdxB)
                outPtr += 8
            }
        }

        val buf = ByteBuffer.allocateDirect(totalBytes).order(ByteOrder.nativeOrder())
        buf.put(out)
        buf.flip()
        return PreparedMipLevel(width, height, buf, totalBytes)
    }

    private fun encodeEacAlphaBlock(
        alpha: IntArray,
        out: ByteArray,
        offset: Int,
        tmpIdx: IntArray,
        bestIdx: IntArray
    ) {
        var minA = 255
        var maxA = 0
        var sumA = 0
        for (i in 0 until 16) {
            val a = alpha[i]
            if (a < minA) minA = a
            if (a > maxA) maxA = a
            sumA += a
        }
        if (minA == maxA) {
            out[offset] = minA.toByte()
            out[offset + 1] = 0
            for (b in 2 until 8) out[offset + b] = 0
            return
        }

        val base = ((minA + maxA) / 2).coerceIn(0, 255)
        val span = max(abs(maxA - base), abs(minA - base))
        val estMult = ((span + 6) / 11).coerceIn(1, 15)

        var bestErr = Int.MAX_VALUE
        var bestMult = estMult
        var bestTable = 0

        val minMult = (estMult - 1).coerceAtLeast(1)
        val maxMult = (estMult + 1).coerceAtMost(15)
        for (mult in minMult..maxMult) {
            for (t in 0 until 16) {
                val mod = EAC_MOD_TABLES[t]
                var err = 0
                for (i in 0 until 16) {
                    val target = alpha[i]
                    var bestP = 0
                    var bestPErr = Int.MAX_VALUE
                    for (k in 0 until 8) {
                        val pred = (base + mod[k] * mult).coerceIn(0, 255)
                        val d = target - pred
                        val d2 = d * d
                        if (d2 < bestPErr) {
                            bestPErr = d2
                            bestP = k
                        }
                    }
                    tmpIdx[i] = bestP
                    err += bestPErr
                    if (err >= bestErr) break
                }
                if (err < bestErr) {
                    bestErr = err
                    bestMult = mult
                    bestTable = t
                    System.arraycopy(tmpIdx, 0, bestIdx, 0, 16)
                }
            }
        }

        out[offset] = base.toByte()
        out[offset + 1] = (((bestMult and 0xF) shl 4) or (bestTable and 0xF)).toByte()
        var packed48 = 0L
        for (i in 0 until 16) {
            packed48 = (packed48 shl 3) or (bestIdx[i].toLong() and 7L)
        }
        for (b in 0 until 6) {
            out[offset + 2 + b] = ((packed48 ushr ((5 - b) * 8)) and 0xFFL).toByte()
        }
    }

    private fun encodeEtc2IndividualRgbBlock(
        r: IntArray,
        g: IntArray,
        b: IntArray,
        out: ByteArray,
        offset: Int,
        bestIndices: IntArray,
        tmpSubIndices: IntArray
    ) {
        var bestTotalErr = Int.MAX_VALUE
        var bestFlip = 0
        var bestR1 = 0; var bestG1 = 0; var bestB1 = 0; var bestT1 = 0
        var bestR2 = 0; var bestG2 = 0; var bestB2 = 0; var bestT2 = 0

        for (flip in 0..1) {
            val (r1, g1, b1, t1, err1) = fitSubblock(r, g, b, flip, subblockIndex = 0, tmpSubIndices)
            val s1 = tmpSubIndices.copyOfRange(0, 8)
            val (r2, g2, b2, t2, err2) = fitSubblock(r, g, b, flip, subblockIndex = 1, tmpSubIndices)
            val totalErr = err1 + err2
            if (totalErr < bestTotalErr) {
                bestTotalErr = totalErr
                bestFlip = flip
                bestR1 = r1; bestG1 = g1; bestB1 = b1; bestT1 = t1
                bestR2 = r2; bestG2 = g2; bestB2 = b2; bestT2 = t2
                if (flip == 0) {
                    for (i in 0 until 8) bestIndices[i] = s1[i]
                    for (i in 0 until 8) bestIndices[8 + i] = tmpSubIndices[i]
                } else {
                    // flip == 1: subblock 0 is y in 0..1 -> pixel indices x*4 + y where y=0,1
                    var k0 = 0
                    var k1 = 0
                    for (x in 0 until 4) {
                        bestIndices[x * 4 + 0] = s1[k0++]
                        bestIndices[x * 4 + 1] = s1[k0++]
                        bestIndices[x * 4 + 2] = tmpSubIndices[k1++]
                        bestIndices[x * 4 + 3] = tmpSubIndices[k1++]
                    }
                }
            }
        }

        out[offset] = ((bestR1 shl 4) or bestR2).toByte()
        out[offset + 1] = ((bestG1 shl 4) or bestG2).toByte()
        out[offset + 2] = ((bestB1 shl 4) or bestB2).toByte()
        out[offset + 3] = ((bestT1 shl 5) or (bestT2 shl 2) or bestFlip).toByte()

        var msb16 = 0
        var lsb16 = 0
        for (i in 0 until 16) {
            val idx = bestIndices[i]
            if ((idx and 2) != 0) msb16 = msb16 or (1 shl i)
            if ((idx and 1) != 0) lsb16 = lsb16 or (1 shl i)
        }
        out[offset + 4] = ((msb16 ushr 8) and 0xFF).toByte()
        out[offset + 5] = (msb16 and 0xFF).toByte()
        out[offset + 6] = ((lsb16 ushr 8) and 0xFF).toByte()
        out[offset + 7] = (lsb16 and 0xFF).toByte()
    }

    private data class SubblockFit(
        val r4: Int,
        val g4: Int,
        val b4: Int,
        val table: Int,
        val error: Int
    )

    private fun fitSubblock(
        r: IntArray,
        g: IntArray,
        b: IntArray,
        flip: Int,
        subblockIndex: Int,
        outSubIndices: IntArray
    ): SubblockFit {
        var sumR = 0; var sumG = 0; var sumB = 0
        for (k in 0 until 8) {
            val i = subblockPixelIndex(flip, subblockIndex, k)
            sumR += r[i]; sumG += g[i]; sumB += b[i]
        }
        val r4 = ((sumR / 8 + 8) / 17).coerceIn(0, 15)
        val g4 = ((sumG / 8 + 8) / 17).coerceIn(0, 15)
        val b4 = ((sumB / 8 + 8) / 17).coerceIn(0, 15)
        val baseR = (r4 shl 4) or r4
        val baseG = (g4 shl 4) or g4
        val baseB = (b4 shl 4) or b4

        var bestErr = Int.MAX_VALUE
        var bestTable = 0
        val bestLocal = IntArray(8)

        for (t in 0 until 8) {
            val mods = ETC_MOD_TABLES[t]
            var err = 0
            for (k in 0 until 8) {
                val i = subblockPixelIndex(flip, subblockIndex, k)
                val pr = r[i]; val pg = g[i]; val pb = b[i]
                var bestM = 0
                var bestMErr = Int.MAX_VALUE
                for (m in 0 until 4) {
                    val mod = mods[m]
                    val dr = pr - (baseR + mod).coerceIn(0, 255)
                    val dg = pg - (baseG + mod).coerceIn(0, 255)
                    val db = pb - (baseB + mod).coerceIn(0, 255)
                    val d2 = dr * dr + dg * dg + db * db
                    if (d2 < bestMErr) {
                        bestMErr = d2
                        bestM = m
                    }
                }
                err += bestMErr
                outSubIndices[k] = bestM
                if (err >= bestErr) break
            }
            if (err < bestErr) {
                bestErr = err
                bestTable = t
                System.arraycopy(outSubIndices, 0, bestLocal, 0, 8)
            }
        }
        System.arraycopy(bestLocal, 0, outSubIndices, 0, 8)
        return SubblockFit(r4, g4, b4, bestTable, bestErr)
    }

    private fun subblockPixelIndex(flip: Int, subblockIndex: Int, k: Int): Int {
        return if (flip == 0) {
            subblockIndex * 8 + k
        } else {
            val x = k / 2
            val y = (k % 2) + subblockIndex * 2
            x * 4 + y
        }
    }

    /**
     * Decodes a compressed ETC2 RGB8 or RGBA8_EAC 4x4 block back to ARGB_8888 pixels.
     * Used for verifying spec-compliant bit-packing in unit tests.
     */
    internal fun decodeBlockToArgb(
        block: ByteArray,
        offset: Int,
        hasAlpha: Boolean
    ): IntArray {
        val out = IntArray(16)
        val alphas = IntArray(16) { 255 }
        var rgbOffset = offset
        if (hasAlpha) {
            val base = block[offset].toInt() and 0xFF
            val b1 = block[offset + 1].toInt() and 0xFF
            val mult = (b1 ushr 4) and 0xF
            val tbl = b1 and 0xF
            val mod = EAC_MOD_TABLES[tbl]
            var packed48 = 0L
            for (b in 0 until 6) {
                packed48 = (packed48 shl 8) or (block[offset + 2 + b].toLong() and 0xFFL)
            }
            for (i in 0 until 16) {
                val shift = (15 - i) * 3
                val idx = ((packed48 ushr shift) and 7L).toInt()
                alphas[i] = (base + mod[idx] * mult).coerceIn(0, 255)
            }
            rgbOffset = offset + 8
        }

        val b0 = block[rgbOffset].toInt() and 0xFF
        val b1 = block[rgbOffset + 1].toInt() and 0xFF
        val b2 = block[rgbOffset + 2].toInt() and 0xFF
        val b3 = block[rgbOffset + 3].toInt() and 0xFF
        val r1 = (b0 ushr 4) * 17; val r2 = (b0 and 0xF) * 17
        val g1 = (b1 ushr 4) * 17; val g2 = (b1 and 0xF) * 17
        val b1c = (b2 ushr 4) * 17; val b2c = (b2 and 0xF) * 17
        val t1 = (b3 ushr 5) and 7
        val t2 = (b3 ushr 2) and 7
        val flip = b3 and 1
        val msb16 = ((block[rgbOffset + 4].toInt() and 0xFF) shl 8) or (block[rgbOffset + 5].toInt() and 0xFF)
        val lsb16 = ((block[rgbOffset + 6].toInt() and 0xFF) shl 8) or (block[rgbOffset + 7].toInt() and 0xFF)

        for (x in 0 until 4) {
            for (y in 0 until 4) {
                val i = x * 4 + y
                val sub = if (flip == 0) (if (x < 2) 0 else 1) else (if (y < 2) 0 else 1)
                val baseR = if (sub == 0) r1 else r2
                val baseG = if (sub == 0) g1 else g2
                val baseB = if (sub == 0) b1c else b2c
                val mods = ETC_MOD_TABLES[if (sub == 0) t1 else t2]
                val idx = (((msb16 ushr i) and 1) shl 1) or ((lsb16 ushr i) and 1)
                val m = mods[idx]
                val rr = (baseR + m).coerceIn(0, 255)
                val gg = (baseG + m).coerceIn(0, 255)
                val bb = (baseB + m).coerceIn(0, 255)
                out[i] = (alphas[i] shl 24) or (rr shl 16) or (gg shl 8) or bb
            }
        }
        return out
    }
}

data class NegativeCacheEntry(
    val reason: String,
    val expiresAtMs: Long,
    val authFingerprint: String
)

/**
 * Persistent disk-backed negative cache with per-entry expiry TTL and auth-fingerprint matching.
 * Never persists raw credentials — only a SHA-256 prefix hash.
 */
class NegativeAssetCache(
    private val file: File,
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()
    private val entries = LinkedHashMap<String, NegativeCacheEntry>()
    private var loaded = false

    fun getValidFailureReason(assetId: String, currentAuthFingerprint: String): String? {
        synchronized(lock) {
            ensureLoadedLocked()
            val entry = entries[assetId] ?: return null
            val now = nowMsProvider()
            if (now >= entry.expiresAtMs || entry.authFingerprint != currentAuthFingerprint) {
                entries.remove(assetId)
                saveLocked()
                return null
            }
            return entry.reason
        }
    }

    fun putPermanentFailure(
        assetId: String,
        reason: String,
        ttlMs: Long,
        authFingerprint: String
    ) {
        synchronized(lock) {
            ensureLoadedLocked()
            val now = nowMsProvider()
            entries[assetId] = NegativeCacheEntry(
                reason = reason,
                expiresAtMs = now + ttlMs.coerceAtLeast(1000L),
                authFingerprint = authFingerprint
            )
            pruneExpiredLocked(now)
            saveLocked()
        }
    }

    fun remove(assetId: String) {
        synchronized(lock) {
            ensureLoadedLocked()
            if (entries.remove(assetId) != null) {
                saveLocked()
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            loaded = true
            runCatching { if (file.exists()) file.delete() }
        }
    }

    fun size(): Int = synchronized(lock) {
        ensureLoadedLocked()
        pruneExpiredLocked(nowMsProvider())
        entries.size
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        if (!file.exists() || file.length() == 0L) return
        val now = nowMsProvider()
        runCatching {
            val arr = JSONArray(file.readText())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id")
                val reason = obj.optString("reason")
                val expiresAt = obj.optLong("expiresAtMs", 0L)
                val authFp = obj.optString("auth", "")
                if (id.isNotBlank() && reason.isNotBlank() && expiresAt > now) {
                    entries[id] = NegativeCacheEntry(reason, expiresAt, authFp)
                }
            }
        }
    }

    private fun pruneExpiredLocked(nowMs: Long) {
        val iter = entries.entries.iterator()
        while (iter.hasNext()) {
            if (nowMs >= iter.next().value.expiresAtMs) {
                iter.remove()
            }
        }
    }

    private fun saveLocked() {
        runCatching {
            file.parentFile?.let { if (!it.exists()) it.mkdirs() }
            val arr = JSONArray()
            for ((id, e) in entries) {
                arr.put(
                    JSONObject().apply {
                        put("id", id)
                        put("reason", e.reason)
                        put("expiresAtMs", e.expiresAtMs)
                        put("auth", e.authFingerprint)
                    }
                )
            }
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(file)) {
                file.writeText(arr.toString())
                tmp.delete()
            }
        }
    }

    companion object {
        const val DEFAULT_PERM_TTL_MS = 24L * 60L * 60L * 1000L
        const val AUTH_FAIL_TTL_MS = 6L * 60L * 60L * 1000L

        fun computeAuthFingerprint(cookie: String, apiKey: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("${cookie.trim()}\u0000${apiKey.trim()}".toByteArray(Charsets.UTF_8))
            return digest.take(8).joinToString("") { "%02x".format(it) }
        }
    }
}
