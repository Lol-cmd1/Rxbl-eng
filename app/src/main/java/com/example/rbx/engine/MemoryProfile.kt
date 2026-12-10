package com.example.rbx.engine

import android.app.ActivityManager
import android.content.Context

/**
 * Hardware-derived low-end / mid-range / high-end profile computed from
 * [ActivityManager.getMemoryClass], [ActivityManager.isLowRamDevice], and total RAM.
 */
data class MemoryProfile(
    val memoryClassMb: Int,
    val isLowRamDevice: Boolean,
    val totalRamMb: Long,
    val defaultQuality: GraphicsQuality,
    val downloadConcurrency: Int,
    val bitmapCacheBytes: Long,
    val preparedCacheBytes: Long,
    val glTextureCacheBytes: Long,
    val glTextureMaxEntries: Int,
    val renderScaleForQuality: (GraphicsQuality) -> Float
) {
    companion object {
        fun fromContext(context: Context): MemoryProfile {
            val am = runCatching { context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager }.getOrNull()
            val memClass = am?.memoryClass?.coerceAtLeast(64) ?: 192
            val isLowRam = am?.isLowRamDevice ?: false
            val mi = ActivityManager.MemoryInfo()
            val totalMb = if (am != null) {
                runCatching {
                    am.getMemoryInfo(mi)
                    mi.totalMem / (1024L * 1024L)
                }.getOrDefault(0L)
            } else {
                0L
            }
            return compute(memClass, isLowRam, totalMb)
        }

        fun compute(
            memoryClassMb: Int,
            isLowRamDevice: Boolean,
            totalRamMb: Long = 0L
        ): MemoryProfile {
            val effectiveMem = memoryClassMb.coerceAtLeast(64)
            val isLowTier = isLowRamDevice || effectiveMem <= 192 || (totalRamMb in 1L..2500L)
            val isMidTier = !isLowTier && (effectiveMem <= 384 || (totalRamMb in 2501L..4500L))

            val defaultQuality = when {
                isLowTier -> GraphicsQuality.LOW
                isMidTier -> GraphicsQuality.MEDIUM
                else -> GraphicsQuality.HIGH
            }
            val concurrency = when {
                isLowTier -> 2
                isMidTier -> 4
                else -> 6
            }

            // Cap caches to a conservative fraction of memoryClass so low-end phones never OOM
            val heapBytes = effectiveMem.toLong() * 1024L * 1024L
            val bitmapCap = when {
                isLowTier -> (heapBytes / 8L).coerceIn(12L * 1024L * 1024L, 28L * 1024L * 1024L)
                isMidTier -> (heapBytes / 7L).coerceIn(24L * 1024L * 1024L, 48L * 1024L * 1024L)
                else -> (heapBytes / 6L).coerceIn(36L * 1024L * 1024L, 84L * 1024L * 1024L)
            }
            val preparedCap = (bitmapCap / 2L).coerceAtLeast(8L * 1024L * 1024L)
            val glCap = when {
                isLowTier -> 24L * 1024L * 1024L
                isMidTier -> 56L * 1024L * 1024L
                else -> 96L * 1024L * 1024L
            }
            val glEntries = when {
                isLowTier -> 96
                isMidTier -> 192
                else -> 320
            }

            return MemoryProfile(
                memoryClassMb = effectiveMem,
                isLowRamDevice = isLowRamDevice,
                totalRamMb = totalRamMb,
                defaultQuality = defaultQuality,
                downloadConcurrency = concurrency,
                bitmapCacheBytes = bitmapCap,
                preparedCacheBytes = preparedCap,
                glTextureCacheBytes = glCap,
                glTextureMaxEntries = glEntries,
                renderScaleForQuality = { q ->
                    when (q) {
                        GraphicsQuality.LOW -> 0.65f
                        GraphicsQuality.MEDIUM -> 0.85f
                        GraphicsQuality.HIGH -> 1.0f
                    }
                }
            )
        }
    }
}
