package com.example.rbx.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxPlace
import com.example.rbx.model.Vec3
import com.example.rbx.parser.DecodedMesh
import com.example.rbx.parser.RobloxMeshDecoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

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

enum class AssetPriorityTier(val rank: Int) {
    NEAR_FOCUS(0),
    SKY_AND_UI(1),
    WORLD_PARTS(2),
    AUDIO_AND_OTHER(3)
}

data class PrioritizedAssetRequest(
    val assetId: String,
    val tier: AssetPriorityTier,
    val distanceSq: Float,
    val isAudioHint: Boolean,
    val isTextureLikely: Boolean
) : Comparable<PrioritizedAssetRequest> {
    override fun compareTo(other: PrioritizedAssetRequest): Int {
        val tierCmp = tier.rank.compareTo(other.tier.rank)
        if (tierCmp != 0) return tierCmp
        return distanceSq.compareTo(other.distanceSq)
    }
}

enum class FailureKind {
    PERMANENT,
    TRANSIENT
}

/**
 * Hybrid Asset Delivery & Cache Manager (Phase 3):
 * 1. Prioritized queue (near spawn/camera -> sky & UI -> distant world -> audio) with bounded parallel workers
 * 2. Roblox AssetDelivery batch pre-resolution + exponential-backoff retry on transient failures
 * 3. Persistent negative cache with expiry TTL for permanent failures (403/404/decode)
 * 4. Quality-tiered texture resolution cap, bounded LRU caches, and background mipmap/ETC2 prep
 */
class RbxAssetManager(
    private val context: Context,
    internal val httpClient: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build(),
    private val concurrency: Int = DEFAULT_CONCURRENCY,
    private val maxTransientRetries: Int = DEFAULT_MAX_RETRIES,
    private val baseRetryDelayMs: Long = DEFAULT_BASE_RETRY_DELAY_MS,
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() },
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) }
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    internal var assetDeliveryBaseUrl: String = "https://assetdelivery.roblox.com"
    internal var enableBatchResolution: Boolean = true
    internal var backgroundTextureCompression: Boolean = true

    private val localAssetsDir: File
        get() = File(context.filesDir, "local_assets").apply { if (!exists()) mkdirs() }

    private val cacheDir: File
        get() = File(context.filesDir, "asset_cache").apply { if (!exists()) mkdirs() }

    val dataStoreDir: File
        get() = File(context.filesDir, "datastore")

    private val negativeCache by lazy {
        NegativeAssetCache(File(cacheDir, "negative_cache.json"), nowMsProvider)
    }

    val decodedMeshes = ConcurrentHashMap<String, DecodedMesh>()
    val decodedBitmaps = BitmapLruCache(maxBytes = GraphicsQuality.HIGH.bitmapCacheBytes())
    val preparedTextures = PreparedTextureLruCache(maxBytes = GraphicsQuality.HIGH.preparedCacheBytes())
    val decodedAudioFiles = ConcurrentHashMap<String, File>()
    val unionFallbackChildren = ConcurrentHashMap<String, List<RbxInstance>>()

    private data class DecodedBitmapMeta(val originalMaxDim: Int, val appliedCap: Int)
    private val decodedBitmapMeta = ConcurrentHashMap<String, DecodedBitmapMeta>()

    private val failedKeys = ConcurrentHashMap.newKeySet<String>()
    private val transientFailedKeys = ConcurrentHashMap.newKeySet<String>()
    val failureReasons = ConcurrentHashMap<String, String>()
    private val inFlightKeys = ConcurrentHashMap.newKeySet<String>()
    private val reloadInFlightKeys = ConcurrentHashMap.newKeySet<String>()
    private val preResolvedLocations = ConcurrentHashMap<String, String>()

    @Volatile private var activePrepareJob: Job? = null
    @Volatile private var lastRequestedIds: List<String> = emptyList()
    @Volatile private var lastAudioHintMap: Map<String, Boolean> = emptyMap()

    @Volatile var graphicsQuality: GraphicsQuality = GraphicsQuality.HIGH
        private set

    @Volatile var textureQualityGeneration: Int = 1
        private set

    private val _progress = MutableStateFlow(AssetFetchProgress())
    val progress: StateFlow<AssetFetchProgress> = _progress.asStateFlow()

    private val _missSummary = MutableStateFlow(AssetMissSummary())
    val missSummary: StateFlow<AssetMissSummary> = _missSummary.asStateFlow()

    var onAssetReady: (() -> Unit)? = null
    var onAssetSummary: ((AssetMissSummary, String) -> Unit)? = null

    fun setGraphicsQuality(quality: GraphicsQuality) {
        val prev = graphicsQuality
        graphicsQuality = quality
        decodedBitmaps.maxBytes = quality.bitmapCacheBytes()
        preparedTextures.maxBytes = quality.preparedCacheBytes()
        if (quality.maxTextureDim() > prev.maxTextureDim()) {
            val newCap = quality.maxTextureDim()
            var upgraded = false
            for ((id, meta) in decodedBitmapMeta) {
                if (meta.originalMaxDim > meta.appliedCap && meta.appliedCap < newCap) {
                    decodedBitmaps.remove(id)
                    preparedTextures.remove(id)
                    decodedBitmapMeta.remove(id)
                    upgraded = true
                }
            }
            if (upgraded) {
                textureQualityGeneration++
                onAssetReady?.invoke()
            }
        }
    }

    fun maxTextureDimForQuality(): Int = graphicsQuality.maxTextureDim()

    fun normalizeAssetId(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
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

    fun buildPrioritizedAssetQueue(place: RbxPlace, focusPos: Vec3? = null): List<PrioritizedAssetRequest> {
        val focus = focusPos
            ?: place.spawnLocations.firstOrNull()?.cframe?.position
            ?: Vec3.ZERO

        val bestById = LinkedHashMap<String, PrioritizedAssetRequest>()

        fun register(
            rawUrl: String?,
            tier: AssetPriorityTier,
            distanceSq: Float,
            isAudioHint: Boolean = false,
            isTextureLikely: Boolean = false
        ) {
            if (rawUrl.isNullOrBlank()) return
            val id = normalizeAssetId(rawUrl) ?: return
            val candidate = PrioritizedAssetRequest(
                assetId = id,
                tier = tier,
                distanceSq = distanceSq,
                isAudioHint = isAudioHint,
                isTextureLikely = isTextureLikely
            )
            val prev = bestById[id]
            if (prev == null || candidate < prev) {
                bestById[id] = candidate.copy(
                    isAudioHint = prev?.isAudioHint == true || isAudioHint,
                    isTextureLikely = prev?.isTextureLikely == true || isTextureLikely
                )
            } else if (isAudioHint != prev.isAudioHint || isTextureLikely != prev.isTextureLikely) {
                bestById[id] = prev.copy(
                    isAudioHint = prev.isAudioHint || isAudioHint,
                    isTextureLikely = prev.isTextureLikely || isTextureLikely
                )
            }
        }

        // 1. Skybox faces (always high priority for environment framing)
        listOf(
            place.lighting.skyBk, place.lighting.skyDn, place.lighting.skyFt,
            place.lighting.skyLf, place.lighting.skyRt, place.lighting.skyUp
        ).forEachIndexed { idx, skyUrl ->
            register(skyUrl, AssetPriorityTier.SKY_AND_UI, idx.toFloat(), isTextureLikely = true)
        }

        // 2. UI images (StarterGui / SurfaceGui / BillboardGui)
        fun scanGuiImages(inst: RbxInstance, depthDist: Float) {
            if (inst.imageUrl.isNotBlank()) {
                register(inst.imageUrl, AssetPriorityTier.SKY_AND_UI, depthDist, isTextureLikely = true)
            }
            if (inst.textureId.isNotBlank()) {
                register(inst.textureId, AssetPriorityTier.SKY_AND_UI, depthDist, isTextureLikely = true)
            }
            for (child in inst.children) scanGuiImages(child, depthDist + 0.1f)
        }
        place.starterGui?.let { scanGuiImages(it, 10f) }
        place.starterPack?.let { scanGuiImages(it, 12f) }
        for (sg in place.surfaceGuis) scanGuiImages(sg, 14f)
        for (bg in place.billboardGuis) scanGuiImages(bg, 14f)

        // 3. Parts prioritized by distance to spawn/camera focus
        val nearThresholdSq = NEAR_FOCUS_RADIUS * NEAR_FOCUS_RADIUS
        for (part in place.allParts) {
            val dSq = (part.cframe.position - focus).lengthSq()
            val tier = if (dSq <= nearThresholdSq) AssetPriorityTier.NEAR_FOCUS else AssetPriorityTier.WORLD_PARTS

            val mUrl = part.resolveEffectiveMeshKey()?.removePrefix("url:")
            if (!mUrl.isNullOrBlank()) {
                register(mUrl, tier, dSq, isTextureLikely = false)
            }
            val tUrl = part.resolveEffectiveTextureId()
            if (tUrl.isNotBlank()) {
                register(tUrl, tier, dSq, isTextureLikely = true)
            }
            part.resolveSurfaceAppearance()?.let { sa ->
                listOf(sa.textureId, sa.normalMapId, sa.roughnessMapId, sa.metalnessMapId).forEach { pbr ->
                    if (pbr.isNotBlank()) register(pbr, tier, dSq, isTextureLikely = true)
                }
            }
        }

        // 4. Beams, trails, particles, sounds, and remaining referenced URLs
        for (bt in place.beamsAndTrails) {
            register(bt.textureId, AssetPriorityTier.AUDIO_AND_OTHER, 100f, isTextureLikely = true)
        }
        for (pe in place.particleEmitters) {
            register(pe.textureId, AssetPriorityTier.AUDIO_AND_OTHER, 120f, isTextureLikely = true)
        }
        for (s in place.sounds) {
            register(s.soundId, AssetPriorityTier.AUDIO_AND_OTHER, 200f, isAudioHint = true)
        }
        for (url in place.referencedAssetUrls) {
            register(url, AssetPriorityTier.AUDIO_AND_OTHER, 500f)
        }

        return bestById.values.sorted()
    }

    fun preparePlaceAssets(place: RbxPlace, focusPos: Vec3? = null): Job? {
        activePrepareJob?.cancel()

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

        // Clear transient failure markers from prior runs so transient timeouts/5xx/429 are retried
        for (transientId in transientFailedKeys.toList()) {
            transientFailedKeys.remove(transientId)
            failedKeys.remove(transientId)
            failureReasons.remove(transientId)
        }

        // 2. Collect & prioritize unique external assets
        val queue = buildPrioritizedAssetQueue(place, focusPos)
        if (queue.isEmpty()) {
            lastRequestedIds = emptyList()
            lastAudioHintMap = emptyMap()
            _progress.value = AssetFetchProgress()
            _missSummary.value = AssetMissSummary()
            return null
        }

        val orderedIds = queue.map { it.assetId }
        lastRequestedIds = orderedIds
        lastAudioHintMap = queue.associate { it.assetId to it.isAudioHint }

        _progress.value = AssetFetchProgress(total = queue.size, resolved = 0, active = true)
        _missSummary.value = AssetMissSummary(requested = queue.size)

        val job = scope.launch {
            // Pre-resolve uncached remote asset locations in batches before fanning out downloads
            if (enableBatchResolution) {
                val uncachedRemoteIds = queue.asSequence()
                    .map { it.assetId }
                    .filter { id -> !hasInMemoryOrDiskCache(id) && negativeCache.getValidFailureReason(id, currentAuthFingerprint()) == null }
                    .toList()
                if (uncachedRemoteIds.size >= 2) {
                    prefetchBatchLocations(uncachedRemoteIds)
                }
            }

            val nextIndex = AtomicInteger(0)
            val doneCounter = AtomicInteger(0)
            val total = queue.size
            val workerCount = concurrency.coerceIn(1, 16).coerceAtMost(total)

            val workers = (0 until workerCount).map {
                launch(Dispatchers.IO) {
                    while (true) {
                        val idx = nextIndex.getAndIncrement()
                        if (idx >= total) break
                        val req = queue[idx]
                        if (inFlightKeys.add(req.assetId)) {
                            try {
                                resolveAssetById(req.assetId, req.isAudioHint)
                            } finally {
                                inFlightKeys.remove(req.assetId)
                            }
                        }
                        val done = doneCounter.incrementAndGet()
                        _progress.value = AssetFetchProgress(
                            total = total,
                            resolved = done,
                            active = done < total
                        )
                        if (done % 12 == 0 || done == total) {
                            _missSummary.value = buildMissSummaryForIds(orderedIds)
                        }
                    }
                }
            }
            workers.joinAll()

            val summary = buildMissSummaryForIds(orderedIds)
            _progress.value = AssetFetchProgress(total = total, resolved = total, active = false)
            _missSummary.value = summary
            onAssetSummary?.invoke(summary, summary.formatSummaryLine())
            onAssetReady?.invoke()
        }
        activePrepareJob = job
        return job
    }

    fun retryTransientFailures(): Job? {
        val retryIds = transientFailedKeys.toList()
        if (retryIds.isEmpty()) return null
        for (id in retryIds) {
            transientFailedKeys.remove(id)
            failedKeys.remove(id)
            failureReasons.remove(id)
        }
        val audioMap = lastAudioHintMap
        val requested = lastRequestedIds.ifEmpty { retryIds }
        _progress.value = AssetFetchProgress(total = retryIds.size, resolved = 0, active = true)
        return scope.launch {
            val nextIndex = AtomicInteger(0)
            val doneCounter = AtomicInteger(0)
            val workerCount = concurrency.coerceIn(1, 16).coerceAtMost(retryIds.size)
            val workers = (0 until workerCount).map {
                launch(Dispatchers.IO) {
                    while (true) {
                        val idx = nextIndex.getAndIncrement()
                        if (idx >= retryIds.size) break
                        val id = retryIds[idx]
                        if (inFlightKeys.add(id)) {
                            try {
                                resolveAssetById(id, audioMap[id] == true)
                            } finally {
                                inFlightKeys.remove(id)
                            }
                        }
                        val done = doneCounter.incrementAndGet()
                        _progress.value = AssetFetchProgress(
                            total = retryIds.size,
                            resolved = done,
                            active = done < retryIds.size
                        )
                    }
                }
            }
            workers.joinAll()
            val summary = buildMissSummaryForIds(requested)
            _missSummary.value = summary
            onAssetSummary?.invoke(summary, summary.formatSummaryLine())
            onAssetReady?.invoke()
        }
    }

    /**
     * Asynchronously reloads an asset from local/disk cache if it was evicted from the CPU LRU cache.
     */
    fun requestReloadFromCache(assetId: String, isAudioHint: Boolean = false) {
        if (decodedMeshes.containsKey(assetId) ||
            decodedBitmaps.containsKey(assetId) ||
            preparedTextures[assetId] != null ||
            decodedAudioFiles.containsKey(assetId)
        ) {
            return
        }
        if (!reloadInFlightKeys.add(assetId)) return
        scope.launch {
            try {
                if (tryLoadFromLocalOrDiskCache(assetId, isAudioHint)) {
                    onAssetReady?.invoke()
                }
            } finally {
                reloadInFlightKeys.remove(assetId)
            }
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
                preparedTextures[id] != null ||
                decodedAudioFiles.containsKey(id)
            ) {
                succeeded++
            } else if (failedKeys.contains(id) || transientFailedKeys.contains(id) || failureReasons.containsKey(id)) {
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
            recordPermanentFailure(assetId, "Empty body")
            return false
        }
        if (decodeAndStore(assetId, bytes, null, isAudioHint)) {
            clearFailureMarkers(assetId)
            return true
        }
        recordPermanentFailure(assetId, "Decode failed")
        return false
    }

    internal fun recordExternalFailure(assetId: String, reason: String) {
        if (classifyReasonKind(reason) == FailureKind.PERMANENT) {
            recordPermanentFailure(assetId, reason)
        } else {
            recordTransientFailure(assetId, reason)
        }
    }

    internal fun isNegativelyCached(assetId: String): Boolean =
        negativeCache.getValidFailureReason(assetId, currentAuthFingerprint()) != null

    internal fun negativeCacheSize(): Int = negativeCache.size()

    private fun clearFailureMarkers(assetId: String) {
        failedKeys.remove(assetId)
        transientFailedKeys.remove(assetId)
        failureReasons.remove(assetId)
        negativeCache.remove(assetId)
    }

    private fun recordPermanentFailure(assetId: String, reason: String) {
        transientFailedKeys.remove(assetId)
        failedKeys.add(assetId)
        failureReasons[assetId] = reason
        val ttl = if (reason.startsWith("HTTP 401") || reason.startsWith("HTTP 403")) {
            NegativeAssetCache.AUTH_FAIL_TTL_MS
        } else {
            NegativeAssetCache.DEFAULT_PERM_TTL_MS
        }
        negativeCache.putPermanentFailure(assetId, reason, ttl, currentAuthFingerprint())
    }

    private fun recordTransientFailure(assetId: String, reason: String) {
        failedKeys.remove(assetId)
        transientFailedKeys.add(assetId)
        failureReasons[assetId] = reason
    }

    private fun hasInMemoryOrDiskCache(assetId: String): Boolean {
        if (decodedMeshes.containsKey(assetId) ||
            decodedBitmaps.containsKey(assetId) ||
            preparedTextures[assetId] != null ||
            decodedAudioFiles.containsKey(assetId)
        ) return true
        val exts = arrayOf("", ".mesh", ".png", ".jpg", ".ogg", ".mp3", ".wav")
        for (ext in exts) {
            val f = File(localAssetsDir, "$assetId$ext")
            if (f.exists() && f.length() > 0) return true
        }
        val cached = File(cacheDir, "$assetId.bin")
        return cached.exists() && cached.length() > 0
    }

    private fun tryLoadFromLocalOrDiskCache(assetId: String, isAudioHint: Boolean): Boolean {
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
                    clearFailureMarkers(assetId)
                    return true
                }
            }
        }
        val cached = File(cacheDir, "$assetId.bin")
        if (cached.exists() && cached.length() > 0) {
            if (decodeAndStore(assetId, cached.readBytes(), cached, isAudioHint)) {
                clearFailureMarkers(assetId)
                return true
            }
        }
        return false
    }

    private fun resolveAssetById(assetId: String, isAudioHint: Boolean = false) {
        if (decodedMeshes.containsKey(assetId) ||
            decodedBitmaps.containsKey(assetId) ||
            preparedTextures[assetId] != null ||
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
                    clearFailureMarkers(assetId)
                    return
                }
            }
        }

        // 2. Check persistent disk cache
        val cached = File(cacheDir, "$assetId.bin")
        var hadDecodeFailure = false
        if (cached.exists() && cached.length() > 0) {
            if (decodeAndStore(assetId, cached.readBytes(), cached, isAudioHint)) {
                clearFailureMarkers(assetId)
                return
            } else {
                hadDecodeFailure = true
            }
        }

        // 3. Check persistent negative cache before hitting the network
        negativeCache.getValidFailureReason(assetId, currentAuthFingerprint())?.let { cachedReason ->
            failedKeys.add(assetId)
            failureReasons[assetId] = cachedReason
            return
        }

        // 4. Fetch from Roblox AssetDelivery API with exponential backoff for transient errors
        val result = fetchFromPublicCdnWithRetry(assetId)
        val bytes = result.bytes
        if (bytes != null && bytes.isNotEmpty()) {
            runCatching { cached.writeBytes(bytes) }
            if (decodeAndStore(assetId, bytes, cached, isAudioHint)) {
                clearFailureMarkers(assetId)
                onAssetReady?.invoke()
                return
            }
            recordPermanentFailure(assetId, "Decode failed")
            return
        }

        val finalReason = result.failureReason ?: if (hadDecodeFailure) "Decode failed" else "Empty body"
        val kind = result.failureKind ?: classifyReasonKind(finalReason)
        if (kind == FailureKind.PERMANENT) {
            recordPermanentFailure(assetId, finalReason)
        } else {
            recordTransientFailure(assetId, finalReason)
        }
    }

    @Volatile var robloxCookie: String = ""
    @Volatile var openCloudApiKey: String = ""

    private fun currentAuthFingerprint(): String =
        NegativeAssetCache.computeAuthFingerprint(robloxCookie, openCloudApiKey)

    fun configureAuth(cookie: String, apiKey: String = "") {
        val cleanedCookie = cookie.trim()
        val cleanedKey = apiKey.trim()
        if (cleanedCookie != robloxCookie || cleanedKey != openCloudApiKey) {
            robloxCookie = cleanedCookie
            openCloudApiKey = cleanedKey
            failedKeys.clear()
            transientFailedKeys.clear()
            failureReasons.clear()
            preResolvedLocations.clear()
        }
    }

    private fun applyAuthHeaders(builder: Request.Builder): Request.Builder {
        builder.header("User-Agent", "Roblox/WinInet")
        val cookie = robloxCookie.trim()
        if (cookie.isNotEmpty()) {
            val cookieHdr = if (cookie.startsWith(".ROBLOSECURITY=")) cookie else ".ROBLOSECURITY=$cookie"
            builder.header("Cookie", cookieHdr)
        }
        val apiKey = openCloudApiKey.trim()
        if (apiKey.isNotEmpty()) {
            builder.header("x-api-key", apiKey)
        }
        return builder
    }

    internal fun prefetchBatchLocations(assetIds: List<String>) {
        val chunks = assetIds.chunked(BATCH_CHUNK_SIZE)
        val jsonMedia = "application/json; charset=utf-8".toMediaType()
        for (chunk in chunks) {
            val payload = JSONArray()
            chunk.forEachIndexed { idx, id ->
                val numericId = id.toLongOrNull() ?: return@forEachIndexed
                payload.put(
                    JSONObject().apply {
                        put("requestId", idx.toString())
                        put("assetId", numericId)
                    }
                )
            }
            if (payload.length() == 0) continue

            val req = applyAuthHeaders(
                Request.Builder()
                    .url("$assetDeliveryBaseUrl/v1/assets/batch")
                    .post(payload.toString().toRequestBody(jsonMedia))
            ).build()

            runCatching {
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val body = resp.body?.string()?.trim() ?: return@use
                    if (!body.startsWith("[")) return@use
                    val arr = JSONArray(body)
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        val reqIdx = item.optString("requestId").toIntOrNull() ?: i
                        val assetId = chunk.getOrNull(reqIdx) ?: continue
                        val loc = item.optString("location")
                        if (loc.startsWith("http")) {
                            preResolvedLocations[assetId] = loc
                        } else {
                            val errObj = item.optJSONArray("errors")?.optJSONObject(0)
                            if (errObj != null) {
                                val code = errObj.optInt("code", -1)
                                val customMsg = errObj.optString("customErrorMessage").ifBlank { errObj.optString("message") }
                                if (code == 403 || code == 404 || code == 401 || customMsg.contains("forbidden", true)) {
                                    // Allow single-asset fallback only if transient; otherwise batch confirmed permanent
                                    val reason = if (code in listOf(401, 403)) {
                                        if (robloxCookie.isBlank() && openCloudApiKey.isBlank()) "HTTP $code (no auth)" else "HTTP $code"
                                    } else if (code == 404) {
                                        "HTTP 404"
                                    } else {
                                        "API error $code"
                                    }
                                    preResolvedLocations.remove(assetId)
                                    recordPermanentFailure(assetId, reason)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private data class FetchAttemptResult(
        val bytes: ByteArray? = null,
        val failureReason: String? = null,
        val failureKind: FailureKind? = null,
        val retryAfterMs: Long? = null
    )

    private fun fetchFromPublicCdnWithRetry(assetId: String): FetchAttemptResult {
        var attempt = 0
        var lastResult = FetchAttemptResult()
        while (attempt <= maxTransientRetries) {
            if (attempt > 0) {
                val backoff = lastResult.retryAfterMs ?: (baseRetryDelayMs * (1L shl (attempt - 1)))
                if (backoff > 0L) {
                    runCatching { sleeper(backoff.coerceAtMost(MAX_RETRY_DELAY_MS)) }
                }
            }

            // Use pre-resolved CDN location on attempt 0 if available; on retry, refresh via v1/asset
            val directCdnUrl = if (attempt == 0) preResolvedLocations.remove(assetId) else null
            val res = if (directCdnUrl != null) {
                fetchDirectCdnUrl(directCdnUrl).let { cdnRes ->
                    // If a pre-resolved signed URL expired/errored, fall back to full assetdelivery call
                    if (cdnRes.bytes != null) cdnRes else fetchFromAssetDeliverySingle(assetId)
                }
            } else {
                fetchFromAssetDeliverySingle(assetId)
            }

            if (res.bytes != null) return res
            lastResult = res
            if (res.failureKind != FailureKind.TRANSIENT) {
                return res
            }
            attempt++
        }
        return lastResult
    }

    private fun fetchDirectCdnUrl(cdnUrl: String): FetchAttemptResult {
        return try {
            val cdnReq = Request.Builder().url(cdnUrl).build()
            httpClient.newCall(cdnReq).execute().use { cdnResp ->
                if (!cdnResp.isSuccessful) {
                    val kind = classifyHttpStatus(cdnResp.code)
                    val retryAfter = parseRetryAfterMs(cdnResp.header("Retry-After"))
                    return FetchAttemptResult(
                        failureReason = "CDN HTTP ${cdnResp.code}",
                        failureKind = kind,
                        retryAfterMs = retryAfter
                    )
                }
                val cdnBytes = cdnResp.body?.bytes()
                if (cdnBytes == null || cdnBytes.isEmpty()) {
                    return FetchAttemptResult(failureReason = "Empty CDN body", failureKind = FailureKind.PERMANENT)
                }
                FetchAttemptResult(bytes = cdnBytes)
            }
        } catch (_: java.net.SocketTimeoutException) {
            FetchAttemptResult(failureReason = "Timeout", failureKind = FailureKind.TRANSIENT)
        } catch (_: java.net.UnknownHostException) {
            FetchAttemptResult(failureReason = "Offline / DNS", failureKind = FailureKind.TRANSIENT)
        } catch (_: java.io.IOException) {
            FetchAttemptResult(failureReason = "Network error", failureKind = FailureKind.TRANSIENT)
        } catch (_: Exception) {
            FetchAttemptResult(failureReason = "Fetch error", failureKind = FailureKind.PERMANENT)
        }
    }

    private fun fetchFromAssetDeliverySingle(assetId: String): FetchAttemptResult {
        return try {
            val url = "$assetDeliveryBaseUrl/v1/asset/?id=$assetId"
            val req = applyAuthHeaders(Request.Builder().url(url)).build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val reason = when (resp.code) {
                        401, 403 -> if (robloxCookie.isBlank() && openCloudApiKey.isBlank()) "HTTP ${resp.code} (no auth)" else "HTTP ${resp.code}"
                        else -> "HTTP ${resp.code}"
                    }
                    return FetchAttemptResult(
                        failureReason = reason,
                        failureKind = classifyHttpStatus(resp.code),
                        retryAfterMs = parseRetryAfterMs(resp.header("Retry-After"))
                    )
                }
                val bodyBytes = resp.body?.bytes()
                if (bodyBytes == null || bodyBytes.isEmpty()) {
                    return FetchAttemptResult(failureReason = "Empty body", failureKind = FailureKind.PERMANENT)
                }
                if (bodyBytes[0] == '{'.code.toByte()) {
                    val json = JSONObject(String(bodyBytes))
                    val loc = json.optString("location")
                    if (loc.startsWith("http")) {
                        return fetchDirectCdnUrl(loc)
                    }
                    val errCode = json.optJSONArray("errors")?.optJSONObject(0)?.optInt("code", -1) ?: -1
                    return FetchAttemptResult(
                        failureReason = if (errCode >= 0) "API error $errCode" else "No redirect location",
                        failureKind = FailureKind.PERMANENT
                    )
                }
                FetchAttemptResult(bytes = bodyBytes)
            }
        } catch (_: java.net.SocketTimeoutException) {
            FetchAttemptResult(failureReason = "Timeout", failureKind = FailureKind.TRANSIENT)
        } catch (_: java.net.UnknownHostException) {
            FetchAttemptResult(failureReason = "Offline / DNS", failureKind = FailureKind.TRANSIENT)
        } catch (_: java.io.IOException) {
            FetchAttemptResult(failureReason = "Network error", failureKind = FailureKind.TRANSIENT)
        } catch (_: Exception) {
            FetchAttemptResult(failureReason = "Fetch error", failureKind = FailureKind.PERMANENT)
        }
    }

    private fun parseRetryAfterMs(headerVal: String?): Long? {
        val secs = headerVal?.trim()?.toLongOrNull() ?: return null
        return (secs * 1000L).coerceIn(0L, MAX_RETRY_DELAY_MS)
    }

    internal fun classifyHttpStatus(code: Int): FailureKind = when {
        code == 408 || code == 429 || code in 500..599 -> FailureKind.TRANSIENT
        else -> FailureKind.PERMANENT
    }

    private fun classifyReasonKind(reason: String): FailureKind {
        if (reason == "Timeout" || reason == "Offline / DNS" || reason == "Network error") {
            return FailureKind.TRANSIENT
        }
        val codeMatch = Regex("(?:CDN )?HTTP (\\d{3})").find(reason)
        val code = codeMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (code != null) return classifyHttpStatus(code)
        return FailureKind.PERMANENT
    }

    fun fetchRobloxJson(url: String): JSONObject? {
        return runCatching {
            val req = applyAuthHeaders(Request.Builder().url(url)).build()
            httpClient.newCall(req).execute().use { resp ->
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
        // Decode Bitmap capped by current GraphicsQuality tier
        val cap = maxTextureDimForQuality()
        try {
            val optsBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, optsBounds)
            if (optsBounds.outWidth > 0 && optsBounds.outHeight > 0) {
                val origMaxDim = maxOf(optsBounds.outWidth, optsBounds.outHeight)
                var sample = 1
                while ((optsBounds.outWidth / sample) > cap || (optsBounds.outHeight / sample) > cap) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                if (bmp != null) {
                    decodedBitmaps[assetId] = bmp
                    decodedBitmapMeta[assetId] = DecodedBitmapMeta(origMaxDim, cap)
                    // Build mipmap chain (and ETC2 compression for large textures) on this background thread
                    runCatching {
                        val prepared = Etc2Compressor.prepareFromBitmap(
                            assetId = assetId,
                            bitmap = bmp,
                            qualityCapUsed = cap,
                            enableCompression = backgroundTextureCompression
                        )
                        preparedTextures.put(assetId, prepared)
                    }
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
        if (b0 == 0x4F && b1 == 0x67 && b2 == 0x67 && b3 == 0x53) return true
        if (b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46) return true
        if ((b0 == 0x49 && b1 == 0x44 && b2 == 0x33) || (b0 == 0xFF && (b1 and 0xE0) == 0xE0)) return true
        if (b0 == 0x66 && b1 == 0x4C && b2 == 0x61 && b3 == 0x43) return true
        return false
    }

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
        preparedTextures.remove(idPart)
        decodedBitmapMeta.remove(idPart)
        clearFailureMarkers(idPart)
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
        if (negativeCache.getValidFailureReason(clean, currentAuthFingerprint()) != null) {
            return null
        }
        val res = fetchFromPublicCdnWithRetry(clean)
        val bytes = res.bytes
        if (bytes != null && bytes.isNotEmpty()) {
            runCatching { cached.writeBytes(bytes) }
            return bytes
        }
        if (res.failureKind == FailureKind.PERMANENT && res.failureReason != null) {
            recordPermanentFailure(clean, res.failureReason)
        }
        return null
    }

    fun getLocalAssetCount(): Int = localAssetsDir.listFiles()?.size ?: 0
    fun getCachedAssetCount(): Int =
        cacheDir.listFiles { f -> f.isFile && f.name.endsWith(".bin") }?.size ?: 0

    fun clearCache() {
        activePrepareJob?.cancel()
        cacheDir.listFiles()?.forEach { it.delete() }
        decodedMeshes.clear()
        decodedBitmaps.clear(recycleBitmaps = false)
        preparedTextures.clear()
        decodedBitmapMeta.clear()
        decodedAudioFiles.clear()
        failedKeys.clear()
        transientFailedKeys.clear()
        failureReasons.clear()
        preResolvedLocations.clear()
        negativeCache.clear()
        _progress.value = AssetFetchProgress()
        _missSummary.value = AssetMissSummary()
    }

    fun release() {
        activePrepareJob?.cancel()
        scope.cancel()
        decodedBitmaps.clear(recycleBitmaps = true)
        preparedTextures.clear()
        decodedBitmapMeta.clear()
        decodedMeshes.clear()
    }

    companion object {
        const val DEFAULT_CONCURRENCY = 8
        const val DEFAULT_MAX_RETRIES = 3
        const val DEFAULT_BASE_RETRY_DELAY_MS = 350L
        private const val MAX_RETRY_DELAY_MS = 10_000L
        private const val NEAR_FOCUS_RADIUS = 120f
        private const val BATCH_CHUNK_SIZE = 50
    }
}

private fun GraphicsQuality.maxTextureDim(): Int = when (this) {
    GraphicsQuality.LOW -> 256
    GraphicsQuality.MEDIUM -> 512
    GraphicsQuality.HIGH -> 1024
}

private fun GraphicsQuality.bitmapCacheBytes(): Long = when (this) {
    GraphicsQuality.LOW -> 24L * 1024L * 1024L
    GraphicsQuality.MEDIUM -> 48L * 1024L * 1024L
    GraphicsQuality.HIGH -> 96L * 1024L * 1024L
}

private fun GraphicsQuality.preparedCacheBytes(): Long = when (this) {
    GraphicsQuality.LOW -> 24L * 1024L * 1024L
    GraphicsQuality.MEDIUM -> 48L * 1024L * 1024L
    GraphicsQuality.HIGH -> 96L * 1024L * 1024L
}
