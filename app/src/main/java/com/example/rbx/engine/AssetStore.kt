package com.example.rbx.engine

import android.os.StatFs
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class StoreStats(
    val fileCount: Int,
    val totalBytes: Long
) {
    val totalMb: Float get() = totalBytes / (1024f * 1024f)
}

data class BulkZipImportResult(
    val importedCount: Int,
    val skippedCount: Int,
    val rejectedCount: Int,
    val importedAssetIds: List<String>,
    val cancelled: Boolean = false
)

/**
 * Permanent on-device asset store (`filesDir/asset_store/`) + user override index (`filesDir/local_assets/`).
 *
 * - Writes atomically via `<id>.tmp` -> `<id>.<ext>` (extension sniffed from bytes).
 * - Cleans up leftover `.tmp` files and migrates legacy `.bin` files from `asset_cache/` on initialization.
 * - Maintains O(1) in-memory [ConcurrentHashMap] directory indices so asset resolution never performs
 *   7 sequential `File.exists()` probes per asset.
 */
class AssetStore(
    private val filesDir: File
) {
    val localAssetsDir: File
        get() = File(filesDir, LOCAL_ASSETS_DIR).apply { if (!exists()) mkdirs() }

    val assetStoreDir: File
        get() = File(filesDir, ASSET_STORE_DIR).apply { if (!exists()) mkdirs() }

    val legacyCacheDir: File
        get() = File(filesDir, LEGACY_CACHE_DIR).apply { if (!exists()) mkdirs() }

    private val localIndex = ConcurrentHashMap<String, File>()
    private val storeIndex = ConcurrentHashMap<String, File>()
    private val writeLock = Any()

    init {
        initializeAndMigrate()
    }

    fun initializeAndMigrate() {
        localAssetsDir
        assetStoreDir
        cleanupTmpFiles(localAssetsDir)
        cleanupTmpFiles(assetStoreDir)
        migrateLegacyCache()
        rebuildIndices()
    }

    private fun cleanupTmpFiles(dir: File) {
        dir.listFiles()?.forEach { f ->
            if (f.isFile && (f.name.endsWith(".tmp") || f.length() == 0L)) {
                runCatching { f.delete() }
            }
        }
    }

    private fun migrateLegacyCache() {
        val oldDir = File(filesDir, LEGACY_CACHE_DIR)
        if (!oldDir.exists() || !oldDir.isDirectory) return
        val bins = oldDir.listFiles { f -> f.isFile && f.name.endsWith(".bin") } ?: return
        for (binFile in bins) {
            val id = binFile.name.removeSuffix(".bin")
            if (id.isBlank()) continue
            if (binFile.length() <= 0L) {
                runCatching { binFile.delete() }
                continue
            }
            val alreadyInStore = assetStoreDir.listFiles { f ->
                f.isFile && extractIdFromFileName(f.name) == id && f.length() > 0L
            }?.isNotEmpty() == true
            if (alreadyInStore) {
                runCatching { binFile.delete() }
                continue
            }
            runCatching {
                val bytes = binFile.readBytes()
                if (bytes.isNotEmpty()) {
                    putStoredAsset(id, bytes)
                    binFile.delete()
                }
            }.onFailure { err ->
                DiagLog.warn("AssetStore", "Failed migrating legacy cache file ${binFile.name}", err)
            }
        }
    }

    fun rebuildIndices() {
        localIndex.clear()
        indexDirectory(localAssetsDir, localIndex)
        storeIndex.clear()
        indexDirectory(assetStoreDir, storeIndex)
    }

    private fun indexDirectory(dir: File, target: ConcurrentHashMap<String, File>) {
        val files = dir.listFiles() ?: return
        for (f in files) {
            if (!f.isFile || f.name.endsWith(".tmp") || f.length() <= 0L) continue
            val id = extractIdFromFileName(f.name)
            if (id.isNotBlank()) {
                target[id] = f
            }
        }
    }

    fun findLocalFile(assetId: String): File? {
        val f = localIndex[assetId] ?: return null
        if (f.exists() && f.length() > 0L) return f
        localIndex.remove(assetId, f)
        return null
    }

    fun findStoredFile(assetId: String): File? {
        val f = storeIndex[assetId] ?: return null
        if (f.exists() && f.length() > 0L) return f
        storeIndex.remove(assetId, f)
        return null
    }

    fun hasLocalOrStored(assetId: String): Boolean =
        findLocalFile(assetId) != null || findStoredFile(assetId) != null

    fun putStoredAsset(assetId: String, bytes: ByteArray): File? {
        if (assetId.isBlank() || bytes.isEmpty()) return null
        val ext = sniffExtension(bytes)
        val dest = writeAtomic(assetStoreDir, assetId, ext, bytes) ?: return null
        storeIndex[assetId] = dest
        return dest
    }

    fun deleteStoredAsset(assetId: String): Boolean {
        val removed = storeIndex.remove(assetId)
        return if (removed != null) runCatching { removed.delete() }.getOrDefault(false) else false
    }

    fun putLocalAsset(fileName: String, bytes: ByteArray): File? {
        val safeName = sanitizeFlatName(fileName) ?: return null
        if (bytes.isEmpty()) return null
        val id = extractIdFromFileName(safeName)
        val ext = safeName.substringAfterLast('.', "").takeIf { it.isNotBlank() && it != safeName }
        val tmp = File(localAssetsDir, "$safeName.tmp")
        val dest = File(localAssetsDir, if (ext != null) "$id.$ext" else safeName)
        synchronized(writeLock) {
            runCatching {
                tmp.writeBytes(bytes)
                if (dest.exists()) dest.delete()
                if (!tmp.renameTo(dest)) {
                    dest.writeBytes(bytes)
                    tmp.delete()
                }
            }.onFailure {
                runCatching { tmp.delete() }
                return null
            }
        }
        if (dest.exists() && dest.length() > 0L) {
            localIndex[id] = dest
            return dest
        }
        return null
    }

    fun putLocalAssetStream(fileName: String, input: InputStream): File? {
        val safeName = sanitizeFlatName(fileName) ?: return null
        val id = extractIdFromFileName(safeName)
        val tmp = File(localAssetsDir, "$safeName.tmp")
        val dest = File(localAssetsDir, safeName)
        synchronized(writeLock) {
            runCatching {
                tmp.outputStream().use { out -> input.copyTo(out) }
                if (tmp.length() <= 0L) {
                    tmp.delete()
                    return null
                }
                if (dest.exists()) dest.delete()
                if (!tmp.renameTo(dest)) {
                    tmp.copyTo(dest, overwrite = true)
                    tmp.delete()
                }
            }.onFailure {
                runCatching { tmp.delete() }
                return null
            }
        }
        if (dest.exists() && dest.length() > 0L) {
            localIndex[id] = dest
            return dest
        }
        return null
    }

    private fun writeAtomic(dir: File, id: String, ext: String, bytes: ByteArray): File? {
        val safeId = sanitizeFlatName(id) ?: return null
        val destName = "$safeId.$ext"
        val tmp = File(dir, "$safeId.tmp")
        val dest = File(dir, destName)
        synchronized(writeLock) {
            return try {
                tmp.outputStream().use { out ->
                    out.write(bytes)
                    out.flush()
                }
                // Remove older file with a different extension for this ID
                storeIndex[safeId]?.let { prev ->
                    if (prev.name != destName && prev.exists()) {
                        prev.delete()
                    }
                }
                if (dest.exists()) dest.delete()
                if (!tmp.renameTo(dest)) {
                    dest.writeBytes(bytes)
                    tmp.delete()
                }
                if (dest.exists() && dest.length() > 0L) dest else null
            } catch (t: Throwable) {
                runCatching { tmp.delete() }
                DiagLog.warn("AssetStore", "Atomic write failed for $safeId", t)
                null
            }
        }
    }

    fun deleteAllStoredAssets(): Int {
        var deleted = 0
        synchronized(writeLock) {
            assetStoreDir.listFiles()?.forEach { f ->
                if (f.isFile && runCatching { f.delete() }.getOrDefault(false)) {
                    deleted++
                }
            }
            storeIndex.clear()
        }
        return deleted
    }

    fun storedStats(): StoreStats {
        var count = 0
        var bytes = 0L
        for (f in storeIndex.values) {
            if (f.exists() && f.isFile && f.length() > 0L) {
                count++
                bytes += f.length()
            }
        }
        return StoreStats(count, bytes)
    }

    fun localStats(): StoreStats {
        var count = 0
        var bytes = 0L
        for (f in localIndex.values) {
            if (f.exists() && f.isFile && f.length() > 0L) {
                count++
                bytes += f.length()
            }
        }
        return StoreStats(count, bytes)
    }

    fun availableSpaceBytes(): Long = runCatching {
        StatFs(filesDir.absolutePath).availableBytes
    }.getOrElse {
        runCatching { filesDir.usableSpace }.getOrDefault(Long.MAX_VALUE)
    }

    fun hasMinimumFreeSpace(minBytes: Long = MIN_FREE_SPACE_BYTES): Boolean =
        availableSpaceBytes() >= minBytes

    /**
     * Stream-extracts a user-picked `.zip` of `<assetId>.<ext>` files into `local_assets/`.
     * Ignores directory entries, rejects zip-slip / unsafe names, and supports cancellation.
     */
    fun importLocalAssetsZip(
        zipStream: InputStream,
        onProgress: (processed: Int, imported: Int) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false }
    ): BulkZipImportResult {
        var imported = 0
        var skipped = 0
        var rejected = 0
        var processed = 0
        val importedIds = ArrayList<String>()

        ZipInputStream(BufferedInputStream(zipStream)).use { zis ->
            while (true) {
                if (isCancelled()) {
                    return BulkZipImportResult(imported, skipped, rejected, importedIds, cancelled = true)
                }
                val entry = zis.nextEntry ?: break
                processed++
                if (entry.isDirectory) {
                    zis.closeEntry()
                    skipped++
                    continue
                }
                val flatName = sanitizeZipEntryName(entry.name)
                if (flatName == null || flatName.equals("failed.tsv", ignoreCase = true) || flatName.startsWith("README", ignoreCase = true)) {
                    zis.closeEntry()
                    rejected++
                    continue
                }
                val tmp = File(localAssetsDir, "$flatName.tmp")
                val dest = File(localAssetsDir, flatName)
                var wroteBytes = 0L
                val ok = runCatching {
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            if (isCancelled()) {
                                throw InterruptedException("Cancelled")
                            }
                            val n = zis.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            wroteBytes += n
                        }
                    }
                    if (wroteBytes <= 0L) {
                        tmp.delete()
                        false
                    } else {
                        synchronized(writeLock) {
                            if (dest.exists()) dest.delete()
                            if (!tmp.renameTo(dest)) {
                                tmp.copyTo(dest, overwrite = true)
                                tmp.delete()
                            }
                        }
                        true
                    }
                }.getOrElse {
                    runCatching { tmp.delete() }
                    if (isCancelled()) {
                        zis.closeEntry()
                        return BulkZipImportResult(imported, skipped, rejected, importedIds, cancelled = true)
                    }
                    false
                }
                zis.closeEntry()
                if (ok) {
                    val id = extractIdFromFileName(flatName)
                    localIndex[id] = dest
                    importedIds.add(id)
                    imported++
                } else {
                    skipped++
                }
                if (processed % 10 == 0) {
                    onProgress(processed, imported)
                }
            }
        }
        onProgress(processed, imported)
        return BulkZipImportResult(imported, skipped, rejected, importedIds, cancelled = false)
    }

    /**
     * Exports all stored assets in `asset_store/` into an uncompressed (STORED) ZIP stream.
     */
    fun exportStoredAssetsZip(output: OutputStream): Int {
        val files = storeIndex.values.filter { it.exists() && it.isFile && it.length() > 0L }
            .sortedBy { it.name }
        var exported = 0
        ZipOutputStream(output).use { zos ->
            zos.setMethod(ZipOutputStream.STORED)
            val buf = ByteArray(32 * 1024)
            for (f in files) {
                val crc = CRC32()
                var size = 0L
                f.inputStream().use { fis ->
                    while (true) {
                        val n = fis.read(buf)
                        if (n <= 0) break
                        crc.update(buf, 0, n)
                        size += n
                    }
                }
                val entry = ZipEntry(f.name).apply {
                    method = ZipEntry.STORED
                    this.size = size
                    this.compressedSize = size
                    this.crc = crc.value
                }
                zos.putNextEntry(entry)
                f.inputStream().use { fis ->
                    while (true) {
                        val n = fis.read(buf)
                        if (n <= 0) break
                        zos.write(buf, 0, n)
                    }
                }
                zos.closeEntry()
                exported++
            }
        }
        return exported
    }

    companion object {
        const val LOCAL_ASSETS_DIR = "local_assets"
        const val ASSET_STORE_DIR = "asset_store"
        const val LEGACY_CACHE_DIR = "asset_cache"
        const val MIN_FREE_SPACE_BYTES = 300L * 1024L * 1024L

        private val SAFE_NAME_REGEX = Regex("^[0-9A-Za-z._-]+$")

        fun extractIdFromFileName(name: String): String {
            val dot = name.lastIndexOf('.')
            return if (dot > 0) name.substring(0, dot) else name
        }

        fun sanitizeFlatName(raw: String): String? {
            val flat = raw.substringAfterLast('/').substringAfterLast('\\').trim()
            if (flat.isEmpty() || flat == "." || flat == ".." || flat.startsWith(".")) return null
            if (!SAFE_NAME_REGEX.matches(flat)) return null
            return flat
        }

        /**
         * Strict zip-slip guard: rejects entries with `..` path traversal segments before flattening,
         * ignores hidden dotfiles, and restricts final flat name to `[0-9A-Za-z._-]+`.
         */
        fun sanitizeZipEntryName(entryName: String): String? {
            val parts = entryName.replace('\\', '/').split('/')
            if (parts.any { it == ".." }) return null
            val flat = parts.lastOrNull()?.trim().orEmpty()
            if (flat.isEmpty() || flat == "." || flat.startsWith(".")) return null
            if (!SAFE_NAME_REGEX.matches(flat)) return null
            return flat
        }

        fun sniffExtension(bytes: ByteArray): String {
            if (bytes.size >= 8) {
                val head8 = String(bytes, 0, 8, StandardCharsets.US_ASCII)
                if (head8 == "version ") return "mesh"
                if (head8.startsWith("<roblox!")) return "rbxm"
            }
            if (bytes.size >= 4) {
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF
                val b2 = bytes[2].toInt() and 0xFF
                val b3 = bytes[3].toInt() and 0xFF
                if (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47) return "png"
                if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) return "jpg"
                if (b0 == 0x4F && b1 == 0x67 && b2 == 0x67 && b3 == 0x53) return "ogg"
                if ((b0 == 0x49 && b1 == 0x44 && b2 == 0x33) || (b0 == 0xFF && (b1 and 0xE0) == 0xE0)) return "mp3"
                if (b0 == 0x44 && b1 == 0x44 && b2 == 0x53 && b3 == 0x20) return "dds"
                if (b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46 && bytes.size >= 12) {
                    val tag = String(bytes, 8, 4, StandardCharsets.US_ASCII)
                    if (tag == "WAVE") return "wav"
                    if (tag == "WEBP") return "webp"
                }
            }
            val textPrefix = String(bytes, 0, minOf(bytes.size, 32), StandardCharsets.US_ASCII).trimStart().lowercase()
            if (textPrefix.startsWith("<roblox")) return "rbxmx"
            return "bin"
        }
    }
}
