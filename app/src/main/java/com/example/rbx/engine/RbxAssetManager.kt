package com.example.rbx.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxPlace
import com.example.rbx.parser.DecodedMesh
import com.example.rbx.parser.RobloxMeshDecoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class AssetFetchProgress(
    val total: Int = 0,
    val resolved: Int = 0,
    val active: Boolean = false
)

data class AssetMissSummary(
    val requested: Int = 0,
    val succeeded: Int = 0,
    val failed: Int = 0,
    val byReason: Map<String, Int> = emptyMap(),
    val sampleFailures: List<String> = emptyList()
) {
    fun formatSummaryLine(): String {
        if (requested == 0 && failed == 0) return "No external assets requested"
        val breakdown = byReason.entries
            .sortedByDescending { it.value }
            .joinToString(", ") { "${it.value} ${it.key}" }
        return if (breakdown.isNotEmpty()) {
            "$requested requested, $succeeded ok, $breakdown"
        } else {
            "$requested requested, $succeeded ok, $failed failed"
        }
    }
}

/**
 * Hybrid Asset Delivery & Cache Manager:
 * 1. Checks user-imported local assets (filesDir/local_assets/<id>*)
 * 2. Checks persistent disk cache (filesDir/asset_cache/<id>.bin)
 * 3. Fetches public Roblox asset IDs via HTTPS when online and caches locally
 * 4. Decodes FileMesh v1-v5, CSGMDL UnionOperation MeshData, and Bitmaps cleanly
 */
class RbxAssetManager(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val httpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    private val localAssetsDir: File
        get() = File(context.filesDir, "local_assets").apply { if (!exists()) mkdirs() }

    private val cacheDir: File
        get() = File(context.filesDir, "asset_cache").apply { if (!exists()) mkdirs() }

    val dataStoreDir: File
        get() = File(context.filesDir, "datastore")

    val decodedMeshes = ConcurrentHashMap<String, DecodedMesh>()
    val decodedBitmaps = ConcurrentHashMap<String, Bitmap>()
    val decodedAudioFiles = ConcurrentHashMap<String, File>()
    val unionFallbackChildren = ConcurrentHashMap<String, List<RbxInstance>>()
    private val failedKeys = ConcurrentHashMap.newKeySet<String>()
    val failureReasons = ConcurrentHashMap<String, String>()
    private val inFlightKeys = ConcurrentHashMap.newKeySet<String>()

    private val _progress = MutableStateFlow(AssetFetchProgress())
    val progress: StateFlow<AssetFetchProgress> = _progress.asStateFlow()

    private val _missSummary = MutableStateFlow(AssetMissSummary())
    val missSummary: StateFlow<AssetMissSummary> = _missSummary.asStateFlow()

    var onAssetReady: (() -> Unit)? = null
    var onAssetSummary: ((AssetMissSummary, String) -> Unit)? = null

    fun normalizeAssetId(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        // Extract trailing digits from rbxassetid://12345 or https://...?id=12345
        val regex = Regex("(?:rbxassetid://|[?&]id=)(\\d+)", RegexOption.IGNORE_CASE)
        regex.find(trimmed)?.groupValues?.getOrNull(1)?.let { return it }
        if (trimmed.all { it.isDigit() } && trimmed.length >= 4) return trimmed
        return null
    }

    fun resolveAudioFile(rawUrl: String): File? {
        val id = normalizeAssetId(rawUrl) ?: return null
        decodedAudioFiles[id]?.let { if (it.exists()) return it }
        val exts = listOf("", ".ogg", ".mp3", ".wav")
        for (ext in exts) {
            val f = File(localAssetsDir, "$id$ext")
            if (f.exists() && f.length() > 0 && isLikelyAudio(f.readBytes().take(16).toByteArray())) {
                decodedAudioFiles[id] = f
                return f
            }
        }
        val cached = File(cacheDir, "$id.bin")
        if (cached.exists() && cached.length() > 0 && isLikelyAudio(cached.readBytes().take(16).toByteArray())) {
            decodedAudioFiles[id] = cached
            return cached
        }
        return null
    }

    fun preparePlaceAssets(place: RbxPlace) {
        // 1. Decode inline MeshData & UnionOperation ChildData immediately, deduplicating shared blobs
        val meshBlobCache = java.util.IdentityHashMap<ByteArray, DecodedMesh>()
        val childBlobCache = java.util.IdentityHashMap<ByteArray, List<RbxInstance>>()
        for (part in place.allParts) {
            val meshBytes = part.meshDataBytes
            if (meshBytes != null && meshBytes.isNotEmpty()) {
                val decoded = meshBlobCache[meshBytes] ?: (
                    RobloxMeshDecoder.decodeUnionMeshData(meshBytes)
                        ?: RobloxMeshDecoder.decodeFileMesh(meshBytes)
                    )?.also { meshBlobCache[meshBytes] = it }
                if (decoded != null) {
                    val key = if (part.className == "UnionOperation" || part.className == "IntersectOperation") {
                        "csg:${part.id}"
                    } else {
                        "mesh:${part.id}"
                    }
                    decodedMeshes[key] = decoded
                }
            }
            val childBytes = part.childDataBytes
            if ((part.className == "UnionOperation" || part.className == "IntersectOperation") &&
                !decodedMeshes.containsKey("csg:${part.id}") &&
                childBytes != null
            ) {
                val children = childBlobCache[childBytes] ?: RobloxMeshDecoder.extractUnionChildParts(childBytes).also {
                    if (it.isNotEmpty()) childBlobCache[childBytes] = it
                }
                if (children.isNotEmpty()) {
                    unionFallbackChildren[part.id] = children
                }
            }
        }

        // 2. Collect unique external asset URLs/IDs across parts, GUI, characters, and sounds
        val uniqueIds = LinkedHashMap<String, Boolean>() // id -> isAudioLikely
        for (url in place.referencedAssetUrls) {
            normalizeAssetId(url)?.let { uniqueIds.putIfAbsent(it, false) }
        }
        for (part in place.allParts) {
            val mUrl = part.resolveEffectiveMeshKey()?.removePrefix("url:")
            if (!mUrl.isNullOrBlank()) {
                normalizeAssetId(mUrl)?.let { uniqueIds.putIfAbsent(it, false) }
            }
            val tUrl = part.resolveEffectiveTextureId()
            if (tUrl.isNotBlank()) {
                normalizeAssetId(tUrl)?.let { uniqueIds.putIfAbsent(it, false) }
            }
            part.resolveSurfaceAppearance()?.let { sa ->
                listOf(sa.textureId, sa.normalMapId, sa.roughnessMapId, sa.metalnessMapId).forEach { pbr ->
                    if (pbr.isNotBlank()) normalizeAssetId(pbr)?.let { uniqueIds.putIfAbsent(it, false) }
                }
            }
        }
        listOf(
            place.lighting.skyBk, place.lighting.skyDn, place.lighting.skyFt,
            place.lighting.skyLf, place.lighting.skyRt, place.lighting.skyUp
        ).forEach { skyUrl ->
            if (skyUrl.isNotBlank()) normalizeAssetId(skyUrl)?.let { uniqueIds.putIfAbsent(it, false) }
        }
        for (bt in place.beamsAndTrails) {
            if (bt.textureId.isNotBlank()) {
                normalizeAssetId(bt.textureId)?.let { uniqueIds.putIfAbsent(it, false) }
            }
        }
        for (s in place.sounds) {
            if (s.soundId.isNotBlank()) {
                normalizeAssetId(s.soundId)?.let { uniqueIds[it] = true }
            }
        }

        if (uniqueIds.isEmpty()) {
            _missSummary.value = AssetMissSummary()
            return
        }

        _progress.value = AssetFetchProgress(total = uniqueIds.size, resolved = 0, active = true)
        _missSummary.value = AssetMissSummary(requested = uniqueIds.size)
        scope.launch {
            var done = 0
            for ((assetId, isAudioHint) in uniqueIds) {
                if (inFlightKeys.add(assetId)) {
                    try {
                        resolveAssetById(assetId, isAudioHint)
                    } finally {
                        inFlightKeys.remove(assetId)
                    }
                }
                done++
                _progress.value = AssetFetchProgress(total = uniqueIds.size, resolved = done, active = done < uniqueIds.size)
                if (done % 15 == 0 || done == uniqueIds.size) {
                    _missSummary.value = buildMissSummaryForIds(uniqueIds.keys)
                }
            }
            val summary = buildMissSummaryForIds(uniqueIds.keys)
            _missSummary.value = summary
            onAssetSummary?.invoke(summary, summary.formatSummaryLine())
            onAssetReady?.invoke()
        }
    }

    fun buildMissSummaryForIds(requestedIds: Collection<String>): AssetMissSummary {
        var succeeded = 0
        var failed = 0
        val counts = LinkedHashMap<String, Int>()
        val samples = mutableListOf<String>()
        for (id in requestedIds) {
            if (decodedMeshes.containsKey(id) ||
                decodedBitmaps.containsKey(id) ||
                decodedAudioFiles.containsKey(id)
            ) {
                succeeded++
            } else if (failedKeys.contains(id) || failureReasons.containsKey(id)) {
                failed++
                val reason = failureReasons[id] ?: "Unknown error"
                counts[reason] = (counts[reason] ?: 0) + 1
                if (samples.size < 25) {
                    samples.add("$id ($reason)")
                }
            }
        }
        return AssetMissSummary(
            requested = requestedIds.size,
            succeeded = succeeded,
            failed = failed,
            byReason = counts,
            sampleFailures = samples
        )
    }

    internal fun recordDecodeOrFailure(assetId: String, bytes: ByteArray, isAudioHint: Boolean = false): Boolean {
        if (bytes.isEmpty()) {
            failedKeys.add(assetId)
            failureReasons[assetId] = "Empty body"
            return false
        }
        if (decodeAndStore(assetId, bytes, null, isAudioHint)) {
            failedKeys.remove(assetId)
            failureReasons.remove(assetId)
            return true
        }
        failedKeys.add(assetId)
        failureReasons[assetId] = "Decode failed"
        return false
    }

    internal fun recordExternalFailure(assetId: String, reason: String) {
        failedKeys.add(assetId)
        failureReasons[assetId] = reason
    }

    private fun resolveAssetById(assetId: String, isAudioHint: Boolean = false) {
        if (decodedMeshes.containsKey(assetId) ||
            decodedBitmaps.containsKey(assetId) ||
            decodedAudioFiles.containsKey(assetId) ||
            failedKeys.contains(assetId)
        ) {
            return
        }

        // 1. Check user-imported local assets first
        val localCandidates = listOf(
            File(localAssetsDir, assetId),
            File(localAssetsDir, "$assetId.mesh"),
            File(localAssetsDir, "$assetId.png"),
            File(localAssetsDir, "$assetId.jpg"),
            File(localAssetsDir, "$assetId.ogg"),
            File(localAssetsDir, "$assetId.mp3"),
            File(localAssetsDir, "$assetId.wav")
        )
        for (f in localCandidates) {
            if (f.exists() && f.length() > 0) {
                if (decodeAndStore(assetId, f.readBytes(), f, isAudioHint)) {
                    failureReasons.remove(assetId)
                    return
                }
            }
        }

        // 2. Check persistent disk cache
        val cached = File(cacheDir, "$assetId.bin")
        var hadDecodeFailure = false
        if (cached.exists() && cached.length() > 0) {
            if (decodeAndStore(assetId, cached.readBytes(), cached, isAudioHint)) {
                failureReasons.remove(assetId)
                return
            } else {
                hadDecodeFailure = true
            }
        }

        // 3. Fetch from public Roblox AssetDelivery API when online
        val (bytes, fetchReason) = fetchFromPublicCdnWithReason(assetId)
        if (bytes != null && bytes.isNotEmpty()) {
            runCatching { cached.writeBytes(bytes) }
            if (decodeAndStore(assetId, bytes, cached, isAudioHint)) {
                failureReasons.remove(assetId)
                onAssetReady?.invoke()
                return
            }
            failureReasons[assetId] = "Decode failed"
        } else {
            failureReasons[assetId] = fetchReason ?: if (hadDecodeFailure) "Decode failed" else "Empty body"
        }
        failedKeys.add(assetId)
    }

    @Volatile var robloxCookie: String = ""
    @Volatile var openCloudApiKey: String = ""

    fun configureAuth(cookie: String, apiKey: String = "") {
        val cleanedCookie = cookie.trim()
        val cleanedKey = apiKey.trim()
        if (cleanedCookie != robloxCookie || cleanedKey != openCloudApiKey) {
            robloxCookie = cleanedCookie
            openCloudApiKey = cleanedKey
            failedKeys.clear()
            failureReasons.clear()
        }
    }

    private fun fetchFromPublicCdnWithReason(assetId: String): Pair<ByteArray?, String?> {
        return try {
            val url = "https://assetdelivery.roblox.com/v1/asset/?id=$assetId"
            val builder = Request.Builder()
                .url(url)
                .header("User-Agent", "Roblox/WinInet")
            val cookie = robloxCookie.trim()
            if (cookie.isNotEmpty()) {
                val cookieHdr = if (cookie.startsWith(".ROBLOSECURITY=")) cookie else ".ROBLOSECURITY=$cookie"
                builder.header("Cookie", cookieHdr)
            }
            val apiKey = openCloudApiKey.trim()
            if (apiKey.isNotEmpty()) {
                builder.header("x-api-key", apiKey)
            }
            httpClient.newCall(builder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val reason = when (resp.code) {
                        401, 403 -> if (robloxCookie.isBlank() && openCloudApiKey.isBlank()) "HTTP ${resp.code} (no auth)" else "HTTP ${resp.code}"
                        else -> "HTTP ${resp.code}"
                    }
                    return null to reason
                }
                val bodyBytes = resp.body?.bytes()
                if (bodyBytes == null || bodyBytes.isEmpty()) {
                    return null to "Empty body"
                }
                // Some endpoints return a JSON descriptor with { "location": "https://..." }
                if (bodyBytes[0] == '{'.code.toByte()) {
                    val json = JSONObject(String(bodyBytes))
                    val loc = json.optString("location")
                    if (loc.startsWith("http")) {
                        val cdnReq = Request.Builder().url(loc).build()
                        httpClient.newCall(cdnReq).execute().use { cdnResp ->
                            if (!cdnResp.isSuccessful) {
                                return null to "CDN HTTP ${cdnResp.code}"
                            }
                            val cdnBytes = cdnResp.body?.bytes()
                            if (cdnBytes == null || cdnBytes.isEmpty()) {
                                return null to "Empty CDN body"
                            }
                            return cdnBytes to null
                        }
                    }
                    val errCode = json.optJSONArray("errors")?.optJSONObject(0)?.optInt("code", -1) ?: -1
                    return null to if (errCode >= 0) "API error $errCode" else "No redirect location"
                }
                bodyBytes to null
            }
        } catch (_: java.net.SocketTimeoutException) {
            null to "Timeout"
        } catch (_: java.net.UnknownHostException) {
            null to "Offline / DNS"
        } catch (_: java.io.IOException) {
            null to "Network error"
        } catch (_: Exception) {
            null to "Fetch error"
        }
    }

    fun fetchRobloxJson(url: String): JSONObject? {
        return runCatching {
            val builder = Request.Builder()
                .url(url)
                .header("User-Agent", "Roblox/WinInet")
            val cookie = robloxCookie.trim()
            if (cookie.isNotEmpty()) {
                val cookieHdr = if (cookie.startsWith(".ROBLOSECURITY=")) cookie else ".ROBLOSECURITY=$cookie"
                builder.header("Cookie", cookieHdr)
            }
            val apiKey = openCloudApiKey.trim()
            if (apiKey.isNotEmpty()) {
                builder.header("x-api-key", apiKey)
            }
            httpClient.newCall(builder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val text = resp.body?.string() ?: return@runCatching null
                JSONObject(text)
            }
        }.getOrNull()
    }

    private fun decodeAndStore(assetId: String, bytes: ByteArray, fileRef: File?, isAudioHint: Boolean): Boolean {
        if (RobloxMeshDecoder.isFileMesh(bytes)) {
            val mesh = RobloxMeshDecoder.decodeFileMesh(bytes)
            if (mesh != null) {
                decodedMeshes[assetId] = mesh
                return true
            }
        }
        if (fileRef != null && (isAudioHint || isLikelyAudio(bytes))) {
            decodedAudioFiles[assetId] = fileRef
            return true
        }
        // Try Bitmap decode (PNG, JPEG, WebP) downsampled to max 512px
        try {
            val optsBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, optsBounds)
            if (optsBounds.outWidth > 0 && optsBounds.outHeight > 0) {
                var sample = 1
                while ((optsBounds.outWidth / sample) > 512 || (optsBounds.outHeight / sample) > 512) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                if (bmp != null) {
                    decodedBitmaps[assetId] = bmp
                    return true
                }
            }
        } catch (_: Throwable) {
            return false
        }
        return false
    }

    private fun isLikelyAudio(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        val b3 = bytes[3].toInt() and 0xFF
        // OggS
        if (b0 == 0x4F && b1 == 0x67 && b2 == 0x67 && b3 == 0x53) return true
        // RIFF (WAV)
        if (b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46) return true
        // ID3 or MP3 sync
        if ((b0 == 0x49 && b1 == 0x44 && b2 == 0x33) || (b0 == 0xFF && (b1 and 0xE0) == 0xE0)) return true
        // fLaC
        if (b0 == 0x66 && b1 == 0x4C && b2 == 0x61 && b3 == 0x43) return true
        return false
    }

    /**
     * Allows user to import local .mesh / .png / .jpg assets named with their Roblox asset ID.
     */
    fun importLocalAsset(uri: Uri): Result<String> = runCatching {
        var name = "asset"
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) name = c.getString(idx)
            }
        }
        val safeName = name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val dest = File(localAssetsDir, safeName)
        context.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { out -> input.copyTo(out) }
        } ?: throw IllegalStateException("Cannot read selected asset file")
        val idPart = safeName.substringBeforeLast('.')
        decodedMeshes.remove(idPart)
        decodedBitmaps.remove(idPart)
        failedKeys.remove(idPart)
        failureReasons.remove(idPart)
        safeName
    }

    fun fetchRawAssetBytes(assetId: String): ByteArray? {
        val clean = normalizeAssetId(assetId) ?: assetId.trim().takeIf { it.isNotEmpty() } ?: return null
        val localCandidates = listOf(
            File(localAssetsDir, "$clean.rbxm"),
            File(localAssetsDir, "$clean.rbxmx"),
            File(localAssetsDir, "$clean.bin"),
            File(localAssetsDir, clean)
        )
        for (f in localCandidates) {
            if (f.exists() && f.length() > 0) {
                return runCatching { f.readBytes() }.getOrNull()
            }
        }
        val cached = File(cacheDir, "$clean.bin")
        if (cached.exists() && cached.length() > 0) {
            return runCatching { cached.readBytes() }.getOrNull()
        }
        val (bytes, _) = fetchFromPublicCdnWithReason(clean)
        if (bytes != null && bytes.isNotEmpty()) {
            runCatching { cached.writeBytes(bytes) }
            return bytes
        }
        return null
    }

    fun getLocalAssetCount(): Int = localAssetsDir.listFiles()?.size ?: 0
    fun getCachedAssetCount(): Int = cacheDir.listFiles()?.size ?: 0

    fun clearCache() {
        cacheDir.listFiles()?.forEach { it.delete() }
        decodedMeshes.clear()
        decodedBitmaps.clear()
        decodedAudioFiles.clear()
        failedKeys.clear()
        failureReasons.clear()
        _missSummary.value = AssetMissSummary()
    }

    fun release() {
        scope.cancel()
        decodedBitmaps.values.forEach { if (!it.isRecycled) it.recycle() }
        decodedBitmaps.clear()
        decodedMeshes.clear()
    }
}
