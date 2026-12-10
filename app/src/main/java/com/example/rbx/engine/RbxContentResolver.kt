package com.example.rbx.engine

import android.content.Context
import android.os.StatFs
import java.io.File
import java.io.InputStream
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

data class ContentStatus(
    val imported: Boolean,
    val sourceLabel: String,
    val fileCount: Int,
    val sizeBytes: Long
) {
    fun formatLabel(): String {
        if (!imported) return "Content: Not imported"
        val mb = sizeBytes / (1024f * 1024f)
        return String.format("Content: %d files, %.1f MB (%s)", fileCount, mb, sourceLabel)
    }
}

data class RobloxFontFaceEntry(
    val name: String,
    val weight: Int,
    val style: String,
    val assetId: String
)

data class RobloxFontFamilySpec(
    val familyName: String,
    val faces: List<RobloxFontFaceEntry>
)

/**
 * Resolves `rbxasset://` URIs from either:
 * 1. User-imported `filesDir/content.zip` (random-access ZipFile, case-insensitive index)
 * 2. Plain directory at `getExternalFilesDir(null)/content` (plus sibling `PlatformContent/pc` and `ExtraContent`)
 *
 * Never puts Roblox files in the APK and never hits the network.
 */
class RbxContentResolver(
    private val filesDir: File,
    private val cacheDir: File,
    private val externalFilesDir: File? = null
) {
    constructor(context: Context) : this(
        filesDir = runCatching { context.filesDir }.getOrElse {
            File(System.getProperty("java.io.tmpdir") ?: "/tmp", "bloxforge_files").apply { mkdirs() }
        },
        cacheDir = runCatching { context.cacheDir }.getOrElse {
            runCatching { File(context.filesDir, "cache").apply { mkdirs() } }
                .getOrElse { File(System.getProperty("java.io.tmpdir") ?: "/tmp", "bloxforge_cache").apply { mkdirs() } }
        },
        externalFilesDir = runCatching { context.getExternalFilesDir(null) }.getOrNull()
    )

    private val zipFileDest: File get() = File(filesDir, "content.zip")
    private val extractCacheDir: File get() = File(cacheDir, "content_extract").apply { if (!exists()) mkdirs() }

    private val lock = Any()
    @Volatile private var zipHandle: ZipFile? = null
    @Volatile private var zipEntryMap: Map<String, String> = emptyMap()
    @Volatile private var zipCountedEntries: Int = 0
    @Volatile private var loggedTopLevelFolders = false

    private val missLogged = ConcurrentHashMap.newKeySet<String>()
    private val hitCache = ConcurrentHashMap<String, Boolean>()
    private val fontFamilyCache = ConcurrentHashMap<String, RobloxFontFamilySpec>()

    fun hasContent(): Boolean {
        if (zipFileDest.exists() && zipFileDest.length() > 0L) return true
        return candidateContentDirs().any { it.exists() && it.isDirectory }
    }

    fun getStatus(): ContentStatus {
        val z = zipFileDest
        if (z.exists() && z.length() > 0L) {
            ensureZipIndexed()
            return ContentStatus(
                imported = true,
                sourceLabel = "ZIP",
                fileCount = zipCountedEntries,
                sizeBytes = z.length()
            )
        }
        val dirs = candidateContentDirs().filter { it.exists() && it.isDirectory }
        if (dirs.isNotEmpty()) {
            var count = 0
            var bytes = 0L
            for (d in dirs) {
                d.walkTopDown().filter { it.isFile }.forEach { f ->
                    count++
                    bytes += f.length()
                }
            }
            return ContentStatus(
                imported = true,
                sourceLabel = "Folder",
                fileCount = count,
                sizeBytes = bytes
            )
        }
        return ContentStatus(imported = false, sourceLabel = "None", fileCount = 0, sizeBytes = 0L)
    }

    fun removeImportedZip(): Boolean {
        synchronized(lock) {
            closeZipLocked()
            hitCache.clear()
            missLogged.clear()
            fontFamilyCache.clear()
            runCatching { extractCacheDir.deleteRecursively() }
            return if (zipFileDest.exists()) zipFileDest.delete() else false
        }
    }

    fun availableSpaceBytes(): Long = runCatching {
        StatFs(filesDir.absolutePath).availableBytes
    }.getOrElse {
        runCatching { filesDir.usableSpace }.getOrDefault(Long.MAX_VALUE)
    }

    fun importZipStream(
        input: InputStream,
        expectedBytes: Long = -1L,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false }
    ): Result<ContentStatus> = runCatching {
        if (!filesDir.exists()) filesDir.mkdirs()
        val avail = availableSpaceBytes()
        val required = if (expectedBytes > 0L) expectedBytes + 32L * 1024L * 1024L else 64L * 1024L * 1024L
        if (avail < required) {
            throw IllegalStateException("Not enough free space (${avail / (1024 * 1024)} MB free)")
        }

        val tmp = File(filesDir, "content.zip.tmp")
        var copied = 0L
        try {
            tmp.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    if (isCancelled()) throw InterruptedException("Cancelled")
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    copied += n
                    onProgress(copied, expectedBytes)
                }
                out.flush()
            }
            if (copied <= 0L) throw IllegalStateException("Selected ZIP file is empty")
            synchronized(lock) {
                closeZipLocked()
                if (zipFileDest.exists()) zipFileDest.delete()
                if (!tmp.renameTo(zipFileDest)) {
                    tmp.copyTo(zipFileDest, overwrite = true)
                    tmp.delete()
                }
                hitCache.clear()
                missLogged.clear()
                fontFamilyCache.clear()
                loggedTopLevelFolders = false
                runCatching { extractCacheDir.deleteRecursively() }
            }
            // Validate ZIP readability immediately
            ensureZipIndexed()
            if (zipCountedEntries == 0) {
                throw IllegalStateException("ZIP archive contains no entries")
            }
            getStatus()
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            throw t
        }
    }

    fun open(rawUriOrPath: String): InputStream? {
        val rel = normalizeContentRelativePath(rawUriOrPath) ?: return null
        // 1. Check ZIP archive first
        if (zipFileDest.exists() && zipFileDest.length() > 0L) {
            ensureZipIndexed()
            val entryName = findZipEntryName(rel)
            if (entryName != null) {
                val zf = zipHandle
                val entry = zf?.getEntry(entryName)
                if (zf != null && entry != null) {
                    hitCache[rel] = true
                    return runCatching { zf.getInputStream(entry) }.getOrNull()
                }
            }
        }
        // 2. Check plain external content directories
        val fileOnDisk = findInContentDirectories(rel)
        if (fileOnDisk != null) {
            hitCache[rel] = true
            return runCatching { fileOnDisk.inputStream() }.getOrNull()
        }
        logMissOnce(rel)
        return null
    }

    fun readBytes(rawUriOrPath: String): ByteArray? = open(rawUriOrPath)?.use { it.readBytes() }

    /**
     * Resolves a real [File] path (needed for fonts / MediaPlayer audio).
     * Extracts ZIP entries into `cacheDir/content_extract/` with a ~64 MB cap and oldest-first eviction.
     */
    fun resolveFile(rawUriOrPath: String): File? {
        val rel = normalizeContentRelativePath(rawUriOrPath) ?: return null

        // Direct directory source requires no extraction
        findInContentDirectories(rel)?.let {
            hitCache[rel] = true
            return it
        }

        if (zipFileDest.exists() && zipFileDest.length() > 0L) {
            ensureZipIndexed()
            val entryName = findZipEntryName(rel) ?: run {
                logMissOnce(rel)
                return null
            }
            val safeKey = rel.replace('/', '_').replace(Regex("[^0-9A-Za-z._-]"), "_")
            val extracted = File(extractCacheDir, safeKey)
            if (extracted.exists() && extracted.length() > 0L) {
                extracted.setLastModified(System.currentTimeMillis())
                return extracted
            }
            val zf = zipHandle ?: return null
            val entry = zf.getEntry(entryName) ?: return null
            val tmp = File(extractCacheDir, "$safeKey.tmp")
            return runCatching {
                zf.getInputStream(entry).use { input ->
                    tmp.outputStream().use { out -> input.copyTo(out) }
                }
                if (tmp.length() <= 0L) {
                    tmp.delete()
                    return null
                }
                if (extracted.exists()) extracted.delete()
                if (!tmp.renameTo(extracted)) {
                    tmp.copyTo(extracted, overwrite = true)
                    tmp.delete()
                }
                enforceExtractCacheCap()
                hitCache[rel] = true
                extracted
            }.getOrElse {
                runCatching { tmp.delete() }
                null
            }
        }
        logMissOnce(rel)
        return null
    }

    fun listPaths(prefix: String = "", extensionFilter: String? = null): List<String> {
        val cleanPrefix = prefix.trim().replace('\\', '/').trimStart('/').lowercase()
        val extLower = extensionFilter?.lowercase()
        val results = LinkedHashSet<String>()

        if (zipFileDest.exists() && zipFileDest.length() > 0L) {
            ensureZipIndexed()
            for ((lowerKey, _) in zipEntryMap) {
                val rel = stripLeadingContentPrefix(lowerKey)
                if (cleanPrefix.isEmpty() || rel.startsWith(cleanPrefix)) {
                    if (extLower == null || rel.endsWith(extLower)) {
                        results.add(rel)
                    }
                }
            }
        }
        for (dir in candidateContentDirs()) {
            if (!dir.exists() || !dir.isDirectory) continue
            val rootPath = dir.canonicalFile.toPath()
            dir.walkTopDown().filter { it.isFile }.forEach { f ->
                val rel = rootPath.relativize(f.canonicalFile.toPath()).toString().replace('\\', '/')
                val relLower = rel.lowercase()
                if (cleanPrefix.isEmpty() || relLower.startsWith(cleanPrefix)) {
                    if (extLower == null || relLower.endsWith(extLower)) {
                        results.add(rel)
                    }
                }
            }
        }
        return results.sorted()
    }

    fun parseFontFamily(rawFamilyUriOrName: String): RobloxFontFamilySpec? {
        val normalized = normalizeContentRelativePath(rawFamilyUriOrName)
            ?: if (!rawFamilyUriOrName.contains("/")) "fonts/families/${rawFamilyUriOrName.trim()}.json" else return null
        fontFamilyCache[normalized.lowercase()]?.let { return it }

        val bytes = readBytes(normalized) ?: return null
        val spec = runCatching {
            val text = String(bytes, StandardCharsets.UTF_8)
            val name = extractJsonString(text, "name") ?: normalized
            val facesBlock = extractJsonArrayBlock(text, "faces")
            val faces = ArrayList<RobloxFontFaceEntry>()
            if (facesBlock != null) {
                for (m in JSON_OBJECT_REGEX.findAll(facesBlock)) {
                    val objStr = m.value
                    val assetId = extractJsonString(objStr, "assetId")?.trim().orEmpty()
                    if (assetId.isNotEmpty()) {
                        faces.add(
                            RobloxFontFaceEntry(
                                name = extractJsonString(objStr, "name") ?: "Regular",
                                weight = extractJsonInt(objStr, "weight") ?: 400,
                                style = extractJsonString(objStr, "style") ?: "normal",
                                assetId = assetId
                            )
                        )
                    }
                }
            }
            RobloxFontFamilySpec(name, faces)
        }.getOrNull() ?: return null

        fontFamilyCache[normalized.lowercase()] = spec
        return spec
    }

    fun resolveFontFile(familyOrFontPath: String, desiredWeight: Int = 400, italic: Boolean = false): File? {
        val clean = normalizeContentRelativePath(familyOrFontPath)
            ?: familyOrFontPath.trim().takeIf { it.isNotEmpty() && !it.contains('/') && !it.contains("..") }
            ?: return null
        if (clean.endsWith(".ttf", ignoreCase = true) || clean.endsWith(".otf", ignoreCase = true)) {
            return resolveFile(clean)
        }
        val jsonPath = if (clean.endsWith(".json", ignoreCase = true)) clean else "fonts/families/$clean.json"
        val spec = parseFontFamily(jsonPath) ?: return null
        if (spec.faces.isEmpty()) return null

        val desiredStyle = if (italic) "italic" else "normal"
        val candidates = spec.faces.sortedBy { face ->
            val localPenalty = if (isContentUri(face.assetId) || !face.assetId.contains("://")) 0 else 100_000
            val stylePenalty = if (face.style.equals(desiredStyle, ignoreCase = true)) 0 else 1_000
            val weightDiff = kotlin.math.abs(face.weight - desiredWeight)
            localPenalty + stylePenalty + weightDiff
        }
        for (face in candidates) {
            if (!isContentUri(face.assetId) && face.assetId.contains("://")) continue
            resolveFile(face.assetId)?.let { return it }
        }
        return null
    }

    fun resolveGuiFontFile(
        fontFamilyUri: String,
        fontEnumName: String,
        desiredWeight: Int = 400,
        italic: Boolean = false
    ): File? {
        if (!hasContent()) return null
        if (fontFamilyUri.isNotBlank()) {
            resolveFontFile(fontFamilyUri, desiredWeight, italic)?.let { return it }
            if (fontFamilyUri.contains("Gotham", ignoreCase = true)) {
                resolveFontFile("rbxasset://fonts/families/Montserrat.json", desiredWeight, italic)?.let { return it }
            }
            if (fontFamilyUri.contains("Arial", ignoreCase = true)) {
                resolveFontFile("rbxasset://fonts/families/LegacyArial.json", desiredWeight, italic)?.let { return it }
            }
        }
        if (fontEnumName.isNotBlank()) {
            val mapped = mapEnumFontToFamilyAndStyle(fontEnumName)
            if (mapped != null) {
                resolveFontFile(mapped.first, mapped.second, mapped.third)?.let { return it }
                if (mapped.first.contains("Gotham", ignoreCase = true)) {
                    resolveFontFile("rbxasset://fonts/families/Montserrat.json", mapped.second, mapped.third)?.let { return it }
                }
            }
            resolveFontFile(fontEnumName, desiredWeight, italic)?.let { return it }
        }
        return null
    }

    private fun mapEnumFontToFamilyAndStyle(enumName: String): Triple<String, Int, Boolean>? = when (enumName.trim()) {
        "Legacy", "Arial" -> Triple("rbxasset://fonts/families/LegacyArial.json", 400, false)
        "ArialBold" -> Triple("rbxasset://fonts/families/LegacyArial.json", 700, false)
        "SourceSans" -> Triple("rbxasset://fonts/families/SourceSansPro.json", 400, false)
        "SourceSansBold" -> Triple("rbxasset://fonts/families/SourceSansPro.json", 700, false)
        "SourceSansSemibold" -> Triple("rbxasset://fonts/families/SourceSansPro.json", 600, false)
        "SourceSansLight" -> Triple("rbxasset://fonts/families/SourceSansPro.json", 300, false)
        "SourceSansItalic" -> Triple("rbxasset://fonts/families/SourceSansPro.json", 400, true)
        "Code", "RobotoMono" -> Triple("rbxasset://fonts/families/RobotoMono.json", 400, false)
        "Roboto" -> Triple("rbxasset://fonts/families/Roboto.json", 400, false)
        "RobotoCondensed" -> Triple("rbxasset://fonts/families/RobotoCondensed.json", 400, false)
        "Gotham" -> Triple("rbxasset://fonts/families/GothamSSm.json", 400, false)
        "GothamMedium" -> Triple("rbxasset://fonts/families/GothamSSm.json", 500, false)
        "GothamSemibold" -> Triple("rbxasset://fonts/families/GothamSSm.json", 600, false)
        "GothamBold" -> Triple("rbxasset://fonts/families/GothamSSm.json", 700, false)
        "GothamBlack" -> Triple("rbxasset://fonts/families/GothamSSm.json", 900, false)
        "BuilderSans" -> Triple("rbxasset://fonts/families/BuilderSans.json", 400, false)
        "BuilderSansMedium" -> Triple("rbxasset://fonts/families/BuilderSans.json", 500, false)
        "BuilderSansBold" -> Triple("rbxasset://fonts/families/BuilderSans.json", 700, false)
        "BuilderSansExtraBold" -> Triple("rbxasset://fonts/families/BuilderSans.json", 800, false)
        "Cartoon" -> Triple("rbxasset://fonts/families/ComicNeueAngular.json", 700, false)
        "FredokaOne" -> Triple("rbxasset://fonts/families/FredokaOne.json", 400, false)
        "Highway" -> Triple("rbxasset://fonts/families/HighwayGothic.json", 400, false)
        "SciFi" -> Triple("rbxasset://fonts/families/Zekton.json", 400, false)
        "Arcade" -> Triple("rbxasset://fonts/families/PressStart2P.json", 400, false)
        "Fantasy" -> Triple("rbxasset://fonts/families/Balthazar.json", 400, false)
        "Bodoni" -> Triple("rbxasset://fonts/families/AccanthisADFStd.json", 400, false)
        "Garamond" -> Triple("rbxasset://fonts/families/Guru.json", 400, false)
        else -> null
    }

    private fun enforceExtractCacheCap() {
        val files = extractCacheDir.listFiles { f -> f.isFile && !f.name.endsWith(".tmp") } ?: return
        var total = files.sumOf { it.length() }
        if (total <= MAX_EXTRACT_CACHE_BYTES) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= MAX_EXTRACT_CACHE_BYTES * 3 / 4) break
            val len = f.length()
            if (runCatching { f.delete() }.getOrDefault(false)) {
                total -= len
            }
        }
    }

    private fun ensureZipIndexed() {
        if (zipHandle != null) return
        synchronized(lock) {
            if (zipHandle != null) return
            val zfFile = zipFileDest
            if (!zfFile.exists() || zfFile.length() <= 0L) return
            runCatching {
                val zf = ZipFile(zfFile)
                val map = HashMap<String, String>(4096)
                val topFolders = LinkedHashSet<String>()
                var fileCount = 0
                val entries = zf.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory) continue
                    val norm = entry.name.replace('\\', '/').trimStart('/')
                    if (norm.isEmpty()) continue
                    fileCount++
                    val lower = norm.lowercase()
                    map[lower] = entry.name
                    val stripped = stripLeadingContentPrefix(lower)
                    if (stripped != lower) {
                        map.putIfAbsent(stripped, entry.name)
                    }
                    val firstSeg = stripped.substringBefore('/', "")
                    if (firstSeg.isNotEmpty() && topFolders.size < 20) {
                        topFolders.add(firstSeg)
                    }
                }
                zipHandle = zf
                zipEntryMap = map
                zipCountedEntries = fileCount
                if (!loggedTopLevelFolders) {
                    loggedTopLevelFolders = true
                    DiagLog.info("Content", "Indexed content.zip ($fileCount files), top folders: ${topFolders.joinToString(", ")}")
                }
            }.onFailure { err ->
                DiagLog.warn("Content", "Failed opening content.zip", err)
            }
        }
    }

    private fun findZipEntryName(relLowerPath: String): String? {
        val key = relLowerPath.lowercase()
        return zipEntryMap[key] ?: zipEntryMap["content/$key"]
    }

    private fun candidateContentDirs(): List<File> {
        val ext = externalFilesDir ?: return emptyList()
        return listOf(
            File(ext, "content"),
            File(ext, "PlatformContent/pc"),
            File(ext, "ExtraContent")
        )
    }

    private fun findInContentDirectories(relPath: String): File? {
        val parts = relPath.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        for (root in candidateContentDirs()) {
            if (!root.exists() || !root.isDirectory) continue
            val rootCanon = runCatching { root.canonicalFile }.getOrNull() ?: continue
            // Try direct relative path first
            val direct = File(rootCanon, relPath)
            if (isSafeChildFile(rootCanon, direct)) return direct

            // Fallback: case-insensitive segment walk
            var cur = rootCanon
            var matched = true
            for (seg in parts) {
                val kids = cur.listFiles() ?: run { matched = false; break }
                val next = kids.firstOrNull { it.name.equals(seg, ignoreCase = true) }
                if (next == null) {
                    matched = false
                    break
                }
                cur = next
            }
            if (matched && isSafeChildFile(rootCanon, cur)) return cur
        }
        return null
    }

    private fun isSafeChildFile(rootCanon: File, candidate: File): Boolean {
        if (!candidate.exists() || !candidate.isFile || candidate.length() <= 0L) return false
        val candCanon = runCatching { candidate.canonicalFile }.getOrNull() ?: return false
        val rootPath = rootCanon.path.trimEnd(File.separatorChar) + File.separatorChar
        return candCanon.path.startsWith(rootPath)
    }

    private fun closeZipLocked() {
        runCatching { zipHandle?.close() }
        zipHandle = null
        zipEntryMap = emptyMap()
        zipCountedEntries = 0
    }

    private fun logMissOnce(rel: String) {
        if (hasContent() && missLogged.add(rel.lowercase())) {
            DiagLog.info("Content", "Unresolved rbxasset://$rel")
        }
    }

    fun close() {
        synchronized(lock) { closeZipLocked() }
    }

    companion object {
        private const val MAX_EXTRACT_CACHE_BYTES = 64L * 1024L * 1024L
        private val JSON_OBJECT_REGEX = Regex("\\{[^{}]*\\}")

        private fun extractJsonString(json: String, field: String): String? {
            val regex = Regex("\"${Regex.escape(field)}\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
            val raw = regex.find(json)?.groupValues?.getOrNull(1) ?: return null
            return raw.replace("\\/", "/").replace("\\\"", "\"").replace("\\\\", "\\")
        }

        private fun extractJsonInt(json: String, field: String): Int? {
            val regex = Regex("\"${Regex.escape(field)}\"\\s*:\\s*(-?\\d+)")
            return regex.find(json)?.groupValues?.getOrNull(1)?.toIntOrNull()
        }

        private fun extractJsonArrayBlock(json: String, field: String): String? {
            val keyMatch = Regex("\"${Regex.escape(field)}\"\\s*:\\s*\\[").find(json) ?: return null
            val startIdx = keyMatch.range.last
            var depth = 0
            var inStr = false
            var escaped = false
            for (i in startIdx until json.length) {
                val c = json[i]
                if (escaped) {
                    escaped = false
                    continue
                }
                if (c == '\\' && inStr) {
                    escaped = true
                    continue
                }
                if (c == '"') {
                    inStr = !inStr
                    continue
                }
                if (!inStr) {
                    if (c == '[') depth++
                    else if (c == ']') {
                        depth--
                        if (depth == 0) return json.substring(startIdx, i + 1)
                    }
                }
            }
            return null
        }

        fun isContentUri(raw: String): Boolean =
            raw.trim().lowercase().startsWith("rbxasset://")

        private fun stripLeadingContentPrefix(lowerPath: String): String = when {
            lowerPath.startsWith("content/") -> lowerPath.removePrefix("content/")
            else -> lowerPath
        }

        /**
         * Normalizes `rbxasset://...`, decodes URL escapes, converts `\` to `/`, strips query/fragment,
         * and strictly rejects `..` traversal or absolute filesystem paths.
         */
        fun normalizeContentRelativePath(raw: String): String? {
            var s = raw.trim()
            if (s.isEmpty()) return null
            if (s.lowercase().startsWith("rbxasset://")) {
                s = s.substring("rbxasset://".length)
            }
            // Strip query and fragment
            s = s.substringBefore('?').substringBefore('#')
            // URL-decode safely
            s = runCatching { URLDecoder.decode(s, StandardCharsets.UTF_8.name()) }.getOrDefault(s)
            s = s.replace('\\', '/').trim()
            // Reject absolute filesystem paths (Unix / Windows drive / UNC)
            if (s.startsWith("/") || s.startsWith("//") || (s.length >= 2 && s[1] == ':')) {
                return null
            }
            val segments = s.split('/').filter { it.isNotEmpty() }
            if (segments.isEmpty()) return null
            for (seg in segments) {
                if (seg == "." || seg == ".." || seg.contains('\u0000')) {
                    return null
                }
            }
            val joined = segments.joinToString("/")
            return if (joined.lowercase().startsWith("content/")) {
                joined.substring("content/".length).takeIf { it.isNotEmpty() }
            } else {
                joined
            }
        }
    }
}
