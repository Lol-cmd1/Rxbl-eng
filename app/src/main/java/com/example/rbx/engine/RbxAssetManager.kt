package com.example.rbx.engine

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.OpenableColumns
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxPlace
import com.example.rbx.model.Vec3
import com.example.rbx.parser.DdsDecoder
import com.example.rbx.parser.DecodedMesh
import com.example.rbx.parser.RobloxMeshDecoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

enum class DecodeStatus {
    OK,
    OOM,
    UNSUPPORTED,
    CORRUPT
}

data class AssetFetchProgress(
    val total: Int = 0,
    val resolved: Int = 0,
    val active: Boolean = false
)

data class PlaceAssetInventory(
    val needed: Int,
    val stored: Int,
    val missing: Int,
    val neededIds: List<String>
)

data class BulkDownloadProgress(
    val placeId: String = "",
    val total: Int = 0,
    val done: Int = 0,
    val succeeded: Int = 0,
    val failed: Int = 0,
    val active: Boolean = false,
    val stoppedReason: String? = null
)

data class AssetMissSummary(
    val requested: Int = 0,
    val succeeded: Int = 0,
    val failed: Int = 0,
    val byReason: Map<String, Int> = emptyMap(),
    val sampleFailures: List<String> = emptyList(),
    val failedIds: List<String> = emptyList()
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
 * Unified Asset Delivery, Permanent Store, Content Resolver & Cache Manager.
 *
 * Lookup priority:
 * 1. In-memory decoded caches
 * 2. Local overrides (`filesDir/local_assets/`) and `rbxasset://` content archive/folder (`RbxContentResolver`)
 * 3. Permanent downloaded asset store (`filesDir/asset_store/<id>.<ext>`)
 * 4. Negative cache check
 * 5. Network download via `AssetDeliveryClient` (Open Cloud API Key -> Cookie -> skipped when unauthenticated)
 */
class RbxAssetManager(
    private val context: Context,
    internal val httpClient: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build(),
    private val concurrency: Int? = null,
    private val maxTransientRetries: Int = DEFAULT_MAX_RETRIES,
    private val baseRetryDelayMs: Long = DEFAULT_BASE_RETRY_DELAY_MS,
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() },
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
    memoryProfileOverride: MemoryProfile? = null
) {

    val memoryProfile: MemoryProfile = memoryProfileOverride ?: MemoryProfile.fromContext(context)
    private val effectiveConcurrency: Int = (concurrency ?: memoryProfile.downloadConcurrency).coerceIn(1, 12)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val assetStore = AssetStore(context.filesDir)
    val deliveryClient = AssetDeliveryClient(httpClient, maxTransientRetries, baseRetryDelayMs, sleeper)
    val contentResolver = RbxContentResolver(context)

    internal var assetDeliveryBaseUrl: String
        get() = deliveryClient.legacyBaseUrl
        set(value) { deliveryClient.legacyBaseUrl = value }

    internal var openCloudBaseUrl: String
        get() = deliveryClient.openCloudBaseUrl
        set(value) { deliveryClient.openCloudBaseUrl = value }

    internal var skipUnauthenticatedDownloads: Boolean
        get() = deliveryClient.skipUnauthenticatedDownloads
        set(value) { deliveryClient.skipUnauthenticatedDownloads = value }

    internal var enableBatchResolution: Boolean = true
    internal var backgroundTextureCompression: Boolean = false
    internal var bitmapDecoderOverride: ((ByteArray, Int, Bitmap.Config) -> Bitmap?)? = null
    internal var wifiConnectedProvider: (() -> Boolean)? = null

    val dataStoreDir: File
        get() = File(context.filesDir, "datastore")

    private val negativeCache by lazy {
        NegativeAssetCache(File(assetStore.legacyCacheDir, "negative_cache.json"), nowMsProvider)
    }

    val decodedMeshes = ConcurrentHashMap<String, DecodedMesh>()
    val decodedBitmaps = BitmapLruCache(maxBytes = memoryProfile.bitmapCacheBytes)
    val preparedTextures = PreparedTextureLruCache(maxBytes = memoryProfile.preparedCacheBytes)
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
    private val loggedMeshFallbackMisses = ConcurrentHashMap.newKeySet<String>()

    @Volatile private var activePrepareJob: Job? = null
    @Volatile private var activeBulkDownloadJob: Job? = null
    @Volatile private var lastRequestedIds: List<String> = emptyList()
    @Volatile private var lastAudioHintMap: Map<String, Boolean> = emptyMap()

    @Volatile var graphicsQuality: GraphicsQuality = memoryProfile.defaultQuality
        private set

    @Volatile var textureQualityGeneration: Int = 1
        private set

    @Volatile var trimGlRequested: Boolean = false
        internal set

    private val _progress = MutableStateFlow(AssetFetchProgress())
    val progress: StateFlow<AssetFetchProgress> = _progress.asStateFlow()

    private val _missSummary = MutableStateFlow(AssetMissSummary())
    val missSummary: StateFlow<AssetMissSummary> = _missSummary.asStateFlow()

    private val _bulkDownload = MutableStateFlow(BulkDownloadProgress())
    val bulkDownload: StateFlow<BulkDownloadProgress> = _bulkDownload.asStateFlow()

    private val _credentialWarning = MutableStateFlow<String?>(null)
    val credentialWarning: StateFlow<String?> = _credentialWarning.asStateFlow()

    var onAssetReady: (() -> Unit)? = null
    var onAssetSummary: ((AssetMissSummary, String) -> Unit)? = null

    fun setGraphicsQuality(quality: GraphicsQuality) {
        val prev = graphicsQuality
        graphicsQuality = quality
        decodedBitmaps.maxBytes = minOf(quality.bitmapCacheBytes(), memoryProfile.bitmapCacheBytes.coerceAtLeast(16L * 1024L * 1024L))
        preparedTextures.maxBytes = minOf(quality.preparedCacheBytes(), memoryProfile.preparedCacheBytes.coerceAtLeast(8L * 1024L * 1024L))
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

    /**
     * Normalizes external numeric Roblox asset references (`rbxassetid://123`, `?id=123`, `"123"`).
     * Intentionally returns `null` for `rbxasset://` local content URIs so they never enter network queues.
     */
    fun normalizeAssetId(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (RbxContentResolver.isContentUri(trimmed)) return null
        val regex = Regex("(?:rbxassetid://|[?&]id=)(\\d+)", RegexOption.IGNORE_CASE)
        regex.find(trimmed)?.groupValues?.getOrNull(1)?.let { return it }
        if (trimmed.all { it.isDigit() } && trimmed.length >= 4) return trimmed
        return null
    }

    /**
     * Normalizes either an external numeric asset ID OR a local `rbxasset://` content URI
     * for in-memory mesh/texture/audio lookup.
     */
    fun normalizeLookupKey(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (RbxContentResolver.isContentUri(trimmed)) {
            return RbxContentResolver.normalizeContentRelativePath(trimmed)?.let {
                "$CONTENT_KEY_PREFIX${it.lowercase()}"
            }
        }
        return normalizeAssetId(trimmed)
    }

    fun resolveAudioFile(rawUrl: String): File? {
        val key = normalizeLookupKey(rawUrl) ?: return null
        decodedAudioFiles[key]?.let { if (it.exists() && it.length() > 0L) return it }

        if (key.startsWith(CONTENT_KEY_PREFIX)) {
            val rel = key.removePrefix(CONTENT_KEY_PREFIX)
            val resolved = contentResolver.resolveFile(rel)
            if (resolved != null && resolved.length() > 0L) {
                decodedAudioFiles[key] = resolved
                return resolved
            }
            return null
        }

        val local = assetStore.findLocalFile(key)
        if (local != null && isLikelyAudioFile(local)) {
            decodedAudioFiles[key] = local
            return local
        }
        val stored = assetStore.findStoredFile(key)
        if (stored != null && isLikelyAudioFile(stored)) {
            decodedAudioFiles[key] = stored
            return stored
        }
        return null
    }

    private fun isLikelyAudioFile(file: File): Boolean = runCatching {
        val head = ByteArray(16)
        val n = file.inputStream().use { it.read(head) }
        n >= 4 && isLikelyAudio(head)
    }.getOrDefault(false)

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

        listOf(
            place.lighting.skyBk, place.lighting.skyDn, place.lighting.skyFt,
            place.lighting.skyLf, place.lighting.skyRt, place.lighting.skyUp
        ).forEachIndexed { idx, skyUrl ->
            register(skyUrl, AssetPriorityTier.SKY_AND_UI, idx.toFloat(), isTextureLikely = true)
        }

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

    /**
     * Computes exact external asset inventory for a place:
     * needed vs stored (`asset_store/` or `local_assets/`) vs missing.
     */
    fun computePlaceAssetInventory(place: RbxPlace): PlaceAssetInventory {
        val queue = buildPrioritizedAssetQueue(place)
        val neededIds = queue.map { it.assetId }
        var storedCount = 0
        for (id in neededIds) {
            if (assetStore.hasLocalOrStored(id)) {
                storedCount++
            }
        }
        val missing = (neededIds.size - storedCount).coerceAtLeast(0)
        return PlaceAssetInventory(
            needed = neededIds.size,
            stored = storedCount,
            missing = missing,
            neededIds = neededIds
        )
    }

    fun preparePlaceAssets(
        place: RbxPlace,
        focusPos: Vec3? = null,
        allowNetworkDownload: Boolean = true,
        wifiOnly: Boolean = false
    ): Job? {
        activePrepareJob?.cancel()
        loggedMeshFallbackMisses.clear()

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

        // Preload any rbxasset:// content URIs present in the scene or local rig off the GL thread
        val contentUris = collectContentUris(place)

        // Clear transient failure markers from prior runs so transient timeouts/5xx/429/OOM are retried
        for (transientId in transientFailedKeys.toList()) {
            transientFailedKeys.remove(transientId)
            failedKeys.remove(transientId)
            failureReasons.remove(transientId)
        }

        val queue = buildPrioritizedAssetQueue(place, focusPos)
        if (queue.isEmpty() && contentUris.isEmpty()) {
            lastRequestedIds = emptyList()
            lastAudioHintMap = emptyMap()
            _progress.value = AssetFetchProgress()
            _missSummary.value = AssetMissSummary()
            return null
        }

        val orderedIds = queue.map { it.assetId }
        lastRequestedIds = orderedIds
        lastAudioHintMap = queue.associate { it.assetId to it.isAudioHint }

        val networkAllowedByCreds = !skipUnauthenticatedDownloads || deliveryClient.hasCredentials()
        if (allowNetworkDownload && !networkAllowedByCreds) {
            _credentialWarning.value = NO_CREDS_BANNER
            DiagLog.info("Assets", NO_CREDS_BANNER)
        } else {
            _credentialWarning.value = null
        }
        val canHitNetwork = allowNetworkDownload && networkAllowedByCreds && (!wifiOnly || isOnUnmeteredOrWifi())

        _progress.value = AssetFetchProgress(total = queue.size, resolved = 0, active = queue.isNotEmpty())
        _missSummary.value = AssetMissSummary(requested = queue.size)

        val job = scope.launch {
            // Load local rbxasset:// URIs asynchronously on IO
            if (contentUris.isNotEmpty() && contentResolver.hasContent()) {
                for (uri in contentUris) {
                    if (!isActive) break
                    resolveContentUri(uri)
                }
                onAssetReady?.invoke()
            }

            if (queue.isEmpty()) {
                _progress.value = AssetFetchProgress()
                return@launch
            }

            if (canHitNetwork && enableBatchResolution && deliveryClient.authMode() == AssetAuthMode.COOKIE) {
                val uncachedRemoteIds = queue.asSequence()
                    .map { it.assetId }
                    .filter { id -> !hasInMemoryOrDiskCache(id) && negativeCache.getValidFailureReason(id, currentAuthFingerprint()) == null }
                    .toList()
                if (uncachedRemoteIds.size >= 2) {
                    deliveryClient.prefetchBatchLocations(uncachedRemoteIds, preResolvedLocations)
                }
            }

            val nextIndex = AtomicInteger(0)
            val doneCounter = AtomicInteger(0)
            val total = queue.size
            val workerCount = effectiveConcurrency.coerceAtMost(total)

            val workers = (0 until workerCount).map {
                launch(Dispatchers.IO) {
                    while (isActive) {
                        val idx = nextIndex.getAndIncrement()
                        if (idx >= total) break
                        val req = queue[idx]
                        if (inFlightKeys.add(req.assetId)) {
                            try {
                                resolveAssetById(
                                    assetId = req.assetId,
                                    isAudioHint = req.isAudioHint,
                                    allowNetwork = canHitNetwork
                                )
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

    /**
     * Explicit user-triggered "Download missing" bulk downloader for a place (Library card).
     * Checks free disk space, Wi-Fi-only preference, skips stored/negative-cached IDs, and can be cancelled & resumed.
     */
    fun downloadMissingAssets(
        placeId: String,
        place: RbxPlace,
        wifiOnly: Boolean,
        onComplete: ((AssetMissSummary) -> Unit)? = null
    ): Job {
        activeBulkDownloadJob?.cancel()

        val inventory = computePlaceAssetInventory(place)
        val targets = buildPrioritizedAssetQueue(place).filter { req ->
            !assetStore.hasLocalOrStored(req.assetId) &&
                negativeCache.getValidFailureReason(req.assetId, currentAuthFingerprint()) == null
        }

        if (skipUnauthenticatedDownloads && !deliveryClient.hasCredentials()) {
            _credentialWarning.value = NO_CREDS_BANNER
            val summary = buildMissSummaryForIds(inventory.neededIds)
            _bulkDownload.value = BulkDownloadProgress(
                placeId = placeId,
                total = targets.size,
                done = 0,
                active = false,
                stoppedReason = "No Roblox credentials configured"
            )
            onComplete?.invoke(summary)
            return scope.launch { }
        }

        if (wifiOnly && !isOnUnmeteredOrWifi()) {
            _bulkDownload.value = BulkDownloadProgress(
                placeId = placeId,
                total = targets.size,
                done = 0,
                active = false,
                stoppedReason = "Waiting for Wi-Fi connection"
            )
            val summary = buildMissSummaryForIds(inventory.neededIds)
            onComplete?.invoke(summary)
            return scope.launch { }
        }

        if (!assetStore.hasMinimumFreeSpace()) {
            val freeMb = assetStore.availableSpaceBytes() / (1024L * 1024L)
            _bulkDownload.value = BulkDownloadProgress(
                placeId = placeId,
                total = targets.size,
                done = 0,
                active = false,
                stoppedReason = "Low storage ($freeMb MB free; 300 MB minimum recommended)"
            )
            val summary = buildMissSummaryForIds(inventory.neededIds)
            onComplete?.invoke(summary)
            return scope.launch { }
        }

        if (targets.isEmpty()) {
            val summary = buildMissSummaryForIds(inventory.neededIds)
            _bulkDownload.value = BulkDownloadProgress(
                placeId = placeId,
                total = 0,
                done = 0,
                succeeded = inventory.stored,
                active = false,
                stoppedReason = null
            )
            onComplete?.invoke(summary)
            return scope.launch { }
        }

        val total = targets.size
        _bulkDownload.value = BulkDownloadProgress(
            placeId = placeId,
            total = total,
            done = 0,
            succeeded = 0,
            failed = 0,
            active = true,
            stoppedReason = null
        )

        val job = scope.launch {
            val nextIdx = AtomicInteger(0)
            val doneCount = AtomicInteger(0)
            val okCount = AtomicInteger(0)
            val failCount = AtomicInteger(0)
            val workerCount = effectiveConcurrency.coerceIn(1, 4).coerceAtMost(total)

            try {
                val workers = (0 until workerCount).map {
                    launch(Dispatchers.IO) {
                        while (isActive) {
                            if (wifiOnly && !isOnUnmeteredOrWifi()) {
                                break
                            }
                            if (!assetStore.hasMinimumFreeSpace(100L * 1024L * 1024L)) {
                                break
                            }
                            val idx = nextIdx.getAndIncrement()
                            if (idx >= total) break
                            val req = targets[idx]
                            val ok = resolveAssetToStoreOnly(req.assetId)
                            if (ok) okCount.incrementAndGet() else failCount.incrementAndGet()
                            val d = doneCount.incrementAndGet()
                            _bulkDownload.value = BulkDownloadProgress(
                                placeId = placeId,
                                total = total,
                                done = d,
                                succeeded = okCount.get(),
                                failed = failCount.get(),
                                active = d < total
                            )
                        }
                    }
                }
                workers.joinAll()
                val summary = buildMissSummaryForIds(inventory.neededIds)
                _missSummary.value = summary
                _bulkDownload.value = BulkDownloadProgress(
                    placeId = placeId,
                    total = total,
                    done = doneCount.get(),
                    succeeded = okCount.get(),
                    failed = failCount.get(),
                    active = false,
                    stoppedReason = when {
                        wifiOnly && !isOnUnmeteredOrWifi() -> "Paused (Wi-Fi disconnected)"
                        !assetStore.hasMinimumFreeSpace(100L * 1024L * 1024L) -> "Stopped: low storage"
                        else -> null
                    }
                )
                onComplete?.invoke(summary)
            } catch (_: CancellationException) {
                _bulkDownload.value = _bulkDownload.value.copy(
                    active = false,
                    stoppedReason = "Cancelled"
                )
            }
        }
        activeBulkDownloadJob = job
        return job
    }

    fun cancelBulkDownload() {
        activeBulkDownloadJob?.cancel()
        activeBulkDownloadJob = null
        _bulkDownload.value = _bulkDownload.value.copy(active = false, stoppedReason = "Cancelled")
    }

    fun pauseActiveDownloadsForBackground() {
        if (activeBulkDownloadJob?.isActive == true) {
            cancelBulkDownload()
        }
    }

    private fun resolveAssetToStoreOnly(assetId: String): Boolean {
        if (assetStore.hasLocalOrStored(assetId)) return true
        val res = deliveryClient.fetchAssetWithRetry(assetId, preResolvedLocations.remove(assetId))
        val bytes = res.bytes
        if (bytes != null && bytes.isNotEmpty()) {
            val saved = assetStore.putStoredAsset(assetId, bytes)
            if (saved != null) {
                clearFailureMarkers(assetId)
                return true
            }
            recordTransientFailure(assetId, "Disk write failed")
            return false
        }
        val reason = res.failureReason ?: "Empty body"
        val kind = res.failureKind ?: classifyReasonKind(reason)
        if (res.skippedNoAuth) {
            recordTransientFailure(assetId, reason)
        } else if (kind == FailureKind.PERMANENT) {
            recordPermanentFailure(assetId, reason)
        } else {
            recordTransientFailure(assetId, reason)
        }
        return false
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
        val canHitNetwork = !skipUnauthenticatedDownloads || deliveryClient.hasCredentials()
        _progress.value = AssetFetchProgress(total = retryIds.size, resolved = 0, active = true)
        return scope.launch {
            val nextIndex = AtomicInteger(0)
            val doneCounter = AtomicInteger(0)
            val workerCount = effectiveConcurrency.coerceAtMost(retryIds.size)
            val workers = (0 until workerCount).map {
                launch(Dispatchers.IO) {
                    while (isActive) {
                        val idx = nextIndex.getAndIncrement()
                        if (idx >= retryIds.size) break
                        val id = retryIds[idx]
                        if (inFlightKeys.add(id)) {
                            try {
                                resolveAssetById(id, audioMap[id] == true, allowNetwork = canHitNetwork)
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
     * Asynchronously reloads an asset from local/stored disk cache or `rbxasset://` content archive
     * if it was evicted from the CPU LRU cache. Never hits the network.
     */
    fun requestReloadFromCache(rawKeyOrUrl: String, isAudioHint: Boolean = false) {
        val key = normalizeLookupKey(rawKeyOrUrl) ?: rawKeyOrUrl.takeIf { it.startsWith(CONTENT_KEY_PREFIX) } ?: return
        if (decodedMeshes.containsKey(key) ||
            decodedBitmaps.containsKey(key) ||
            preparedTextures[key] != null ||
            decodedAudioFiles.containsKey(key)
        ) {
            return
        }
        if (!reloadInFlightKeys.add(key)) return
        scope.launch {
            try {
                if (key.startsWith(CONTENT_KEY_PREFIX)) {
                    val rel = key.removePrefix(CONTENT_KEY_PREFIX)
                    if (resolveContentPath(rel)) {
                        onAssetReady?.invoke()
                    }
                } else if (tryLoadFromLocalOrDiskCache(key, isAudioHint)) {
                    onAssetReady?.invoke()
                }
            } finally {
                reloadInFlightKeys.remove(key)
            }
        }
    }

    fun recordMeshFallbackMissOnce(lookupId: String) {
        if (loggedMeshFallbackMisses.add(lookupId)) {
            DiagLog.info("MeshFallback", "Using fallback geometry for mesh $lookupId")
        }
    }

    fun shedMemoryCaches(aggressive: Boolean = false) {
        if (aggressive) {
            decodedBitmaps.clear(recycleBitmaps = false)
            preparedTextures.clear()
            decodedBitmapMeta.clear()
        } else {
            val prevCap = decodedBitmaps.maxBytes
            decodedBitmaps.maxBytes = (prevCap / 2L).coerceAtLeast(4L * 1024L * 1024L)
            preparedTextures.clear()
        }
        trimGlRequested = true
    }

    fun onTrimMemory(level: Int) {
        @Suppress("DEPRECATION")
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> {
                DiagLog.warn("Memory", "onTrimMemory($level) — aggressive cache shed")
                shedMemoryCaches(aggressive = true)
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> {
                DiagLog.info("Memory", "onTrimMemory($level) — trimming half bitmap cache")
                shedMemoryCaches(aggressive = false)
            }
        }
    }

    fun getFailedAssetIds(): List<String> {
        val set = LinkedHashSet<String>()
        set.addAll(failedKeys)
        set.addAll(transientFailedKeys)
        return set.sorted()
    }

    fun buildMissSummaryForIds(requestedIds: Collection<String>): AssetMissSummary {
        var succeeded = 0
        var failed = 0
        val counts = LinkedHashMap<String, Int>()
        val samples = mutableListOf<String>()
        val failIds = mutableListOf<String>()
        for (id in requestedIds) {
            val hasFailureMarker = failedKeys.contains(id) || transientFailedKeys.contains(id) || failureReasons.containsKey(id)
            if (decodedMeshes.containsKey(id) ||
                decodedBitmaps.containsKey(id) ||
                preparedTextures[id] != null ||
                decodedAudioFiles.containsKey(id) ||
                (!hasFailureMarker && assetStore.hasLocalOrStored(id))
            ) {
                succeeded++
            } else if (hasFailureMarker) {
                failed++
                failIds.add(id)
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
            sampleFailures = samples,
            failedIds = failIds
        )
    }

    internal fun recordDecodeOrFailure(assetId: String, bytes: ByteArray, isAudioHint: Boolean = false): Boolean {
        if (bytes.isEmpty()) {
            recordPermanentFailure(assetId, "Empty body")
            return false
        }
        assetStore.putStoredAsset(assetId, bytes)
        return when (decodeAndStore(assetId, bytes, assetStore.findStoredFile(assetId), isAudioHint)) {
            DecodeStatus.OK -> {
                clearFailureMarkers(assetId)
                true
            }
            DecodeStatus.OOM -> {
                // Keep stored file on disk for next play session; do not negative-cache
                recordTransientFailure(assetId, "Out of memory")
                false
            }
            DecodeStatus.UNSUPPORTED -> {
                assetStore.deleteStoredAsset(assetId)
                recordPermanentFailure(assetId, "Unsupported format")
                false
            }
            DecodeStatus.CORRUPT -> {
                assetStore.deleteStoredAsset(assetId)
                recordPermanentFailure(assetId, "Decode failed")
                false
            }
        }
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
        return assetStore.hasLocalOrStored(assetId)
    }

    private fun tryLoadFromLocalOrDiskCache(assetId: String, isAudioHint: Boolean): Boolean {
        val f = assetStore.findLocalFile(assetId) ?: assetStore.findStoredFile(assetId) ?: return false
        val bytes = runCatching { f.readBytes() }.getOrNull() ?: return false
        return when (decodeAndStore(assetId, bytes, f, isAudioHint)) {
            DecodeStatus.OK -> {
                clearFailureMarkers(assetId)
                true
            }
            DecodeStatus.OOM -> {
                recordTransientFailure(assetId, "Out of memory")
                false
            }
            DecodeStatus.UNSUPPORTED -> {
                recordPermanentFailure(assetId, "Unsupported format")
                false
            }
            DecodeStatus.CORRUPT -> false
        }
    }

    private fun resolveAssetById(
        assetId: String,
        isAudioHint: Boolean = false,
        allowNetwork: Boolean = true
    ) {
        if (decodedMeshes.containsKey(assetId) ||
            decodedBitmaps.containsKey(assetId) ||
            preparedTextures[assetId] != null ||
            decodedAudioFiles.containsKey(assetId) ||
            failedKeys.contains(assetId)
        ) {
            return
        }

        // 1. Check user-imported local overrides first
        val localFile = assetStore.findLocalFile(assetId)
        if (localFile != null) {
            val bytes = runCatching { localFile.readBytes() }.getOrNull()
            if (bytes != null && bytes.isNotEmpty()) {
                when (decodeAndStore(assetId, bytes, localFile, isAudioHint)) {
                    DecodeStatus.OK -> {
                        clearFailureMarkers(assetId)
                        return
                    }
                    DecodeStatus.OOM -> {
                        recordTransientFailure(assetId, "Out of memory")
                        return
                    }
                    else -> Unit
                }
            }
        }

        // 2. Check permanent asset_store/
        val storedFile = assetStore.findStoredFile(assetId)
        var hadDecodeFailure = false
        if (storedFile != null) {
            val bytes = runCatching { storedFile.readBytes() }.getOrNull()
            if (bytes != null && bytes.isNotEmpty()) {
                when (decodeAndStore(assetId, bytes, storedFile, isAudioHint)) {
                    DecodeStatus.OK -> {
                        clearFailureMarkers(assetId)
                        return
                    }
                    DecodeStatus.OOM -> {
                        // Never delete stored file and never mark permanent negative cache on OOM
                        recordTransientFailure(assetId, "Out of memory")
                        return
                    }
                    DecodeStatus.UNSUPPORTED -> {
                        recordPermanentFailure(assetId, "Unsupported format")
                        return
                    }
                    DecodeStatus.CORRUPT -> {
                        hadDecodeFailure = true
                    }
                }
            }
        }

        // 3. Check persistent negative cache before hitting the network
        negativeCache.getValidFailureReason(assetId, currentAuthFingerprint())?.let { cachedReason ->
            failedKeys.add(assetId)
            failureReasons[assetId] = cachedReason
            return
        }

        if (!allowNetwork) {
            val reason = if (hadDecodeFailure) "Decode failed" else "Not cached locally"
            recordTransientFailure(assetId, reason)
            return
        }

        // 4. Download via unified delivery client -> save raw bytes to permanent store BEFORE decoding
        val result = deliveryClient.fetchAssetWithRetry(assetId, preResolvedLocations.remove(assetId))
        val bytes = result.bytes
        if (bytes != null && bytes.isNotEmpty()) {
            val savedFile = assetStore.putStoredAsset(assetId, bytes)
            when (decodeAndStore(assetId, bytes, savedFile, isAudioHint)) {
                DecodeStatus.OK -> {
                    clearFailureMarkers(assetId)
                    onAssetReady?.invoke()
                }
                DecodeStatus.OOM -> {
                    recordTransientFailure(assetId, "Out of memory")
                }
                DecodeStatus.UNSUPPORTED -> {
                    recordPermanentFailure(assetId, "Unsupported format")
                }
                DecodeStatus.CORRUPT -> {
                    recordPermanentFailure(assetId, "Decode failed")
                }
            }
            return
        }

        val finalReason = result.failureReason ?: if (hadDecodeFailure) "Decode failed" else "Empty body"
        val kind = result.failureKind ?: classifyReasonKind(finalReason)
        if (result.skippedNoAuth) {
            recordTransientFailure(assetId, finalReason)
        } else if (kind == FailureKind.PERMANENT) {
            recordPermanentFailure(assetId, finalReason)
        } else {
            recordTransientFailure(assetId, finalReason)
        }
    }

    private fun collectContentUris(place: RbxPlace): List<String> {
        val set = LinkedHashSet<String>()
        for (part in place.allParts) {
            val m = part.resolveEffectiveMeshKey()?.removePrefix("url:")
            if (!m.isNullOrBlank() && RbxContentResolver.isContentUri(m)) set.add(m)
            val t = part.resolveEffectiveTextureId()
            if (t.isNotBlank() && RbxContentResolver.isContentUri(t)) set.add(t)
        }
        fun scanGuiContent(inst: RbxInstance) {
            if (inst.imageUrl.isNotBlank() && RbxContentResolver.isContentUri(inst.imageUrl)) set.add(inst.imageUrl)
            if (inst.textureId.isNotBlank() && RbxContentResolver.isContentUri(inst.textureId)) set.add(inst.textureId)
            for (c in inst.children) scanGuiContent(c)
        }
        place.starterGui?.let { scanGuiContent(it) }
        place.starterPack?.let { scanGuiContent(it) }
        for (sg in place.surfaceGuis) scanGuiContent(sg)
        for (bg in place.billboardGuis) scanGuiContent(bg)
        for (s in place.sounds) {
            if (s.soundId.isNotBlank() && RbxContentResolver.isContentUri(s.soundId)) set.add(s.soundId)
        }
        if (contentResolver.hasContent()) {
            set.add("rbxasset://textures/face.png")
            val avatarStems = setOf(
                "head", "torso", "leftarm", "rightarm", "leftleg", "rightleg",
                "uppertorso", "lowertorso", "leftupperarm", "leftlowerarm", "lefthand",
                "rightupperarm", "rightlowerarm", "righthand", "leftupperleg", "leftlowerleg", "leftfoot",
                "rightupperleg", "rightlowerleg", "rightfoot"
            )
            for (rel in contentResolver.listPaths("avatar", ".mesh")) {
                val stem = rel.substringAfterLast('/').substringBeforeLast('.').lowercase().replace("_", "").replace(" ", "")
                if (stem in avatarStems) {
                    set.add("rbxasset://$rel")
                }
            }
        }
        return set.toList()
    }

    private fun resolveContentUri(rawUri: String): Boolean {
        val rel = RbxContentResolver.normalizeContentRelativePath(rawUri) ?: return false
        return resolveContentPath(rel)
    }

    private fun resolveContentPath(relPath: String): Boolean {
        val key = "$CONTENT_KEY_PREFIX${relPath.lowercase()}"
        if (decodedMeshes.containsKey(key) ||
            decodedBitmaps.containsKey(key) ||
            decodedAudioFiles.containsKey(key)
        ) {
            return true
        }
        val lower = relPath.lowercase()
        if (lower.endsWith(".ogg") || lower.endsWith(".mp3") || lower.endsWith(".wav")) {
            val f = contentResolver.resolveFile(relPath) ?: return false
            decodedAudioFiles[key] = f
            return true
        }
        val bytes = contentResolver.readBytes(relPath) ?: return false
        return decodeAndStore(key, bytes, null, isAudioHint = false) == DecodeStatus.OK
    }

    var robloxCookie: String
        get() = deliveryClient.robloxCookie
        private set(value) { deliveryClient.robloxCookie = value }

    var openCloudApiKey: String
        get() = deliveryClient.openCloudApiKey
        private set(value) { deliveryClient.openCloudApiKey = value }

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
            if (deliveryClient.hasCredentials()) {
                _credentialWarning.value = null
            }
        }
    }

    fun testConnection(testAssetId: String = AssetDeliveryClient.DEFAULT_TEST_ASSET_ID): ConnectionTestResult =
        deliveryClient.testConnection(testAssetId)

    fun testConnectionWithCredentials(
        apiKey: String,
        cookie: String,
        testAssetId: String = AssetDeliveryClient.DEFAULT_TEST_ASSET_ID
    ): ConnectionTestResult {
        val cleanKey = apiKey.trim()
        val cleanCookie = cookie.trim()
        if (cleanKey == openCloudApiKey && cleanCookie == robloxCookie) {
            return deliveryClient.testConnection(testAssetId)
        }
        val probeClient = AssetDeliveryClient(
            httpClient = httpClient,
            maxTransientRetries = 1,
            baseRetryDelayMs = baseRetryDelayMs,
            sleeper = sleeper
        ).apply {
            openCloudApiKey = cleanKey
            robloxCookie = cleanCookie
            openCloudBaseUrl = this@RbxAssetManager.openCloudBaseUrl
            legacyBaseUrl = this@RbxAssetManager.assetDeliveryBaseUrl
            skipUnauthenticatedDownloads = this@RbxAssetManager.skipUnauthenticatedDownloads
        }
        return probeClient.testConnection(testAssetId)
    }

    internal fun prefetchBatchLocations(assetIds: List<String>) {
        deliveryClient.prefetchBatchLocations(assetIds, preResolvedLocations)
    }

    internal fun classifyHttpStatus(code: Int): FailureKind =
        AssetDeliveryClient.classifyHttpStatus(code)

    private fun classifyReasonKind(reason: String): FailureKind {
        if (reason == "Timeout" || reason == "Offline / DNS" || reason == "Network error" ||
            reason == "Out of memory" || reason == "No Roblox credentials" || reason == "Not cached locally"
        ) {
            return FailureKind.TRANSIENT
        }
        val codeMatch = Regex("(?:CDN )?HTTP (\\d{3})").find(reason)
        val code = codeMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (code != null) return classifyHttpStatus(code)
        return FailureKind.PERMANENT
    }

    internal fun decodeAndStore(
        assetId: String,
        bytes: ByteArray,
        fileRef: File?,
        isAudioHint: Boolean
    ): DecodeStatus {
        if (RobloxMeshDecoder.isFileMesh(bytes)) {
            val outcome = RobloxMeshDecoder.decodeFileMeshWithOutcome(bytes)
            if (outcome.mesh != null) {
                decodedMeshes[assetId] = outcome.mesh
                return DecodeStatus.OK
            }
            DiagLog.warn("Decode", "Mesh $assetId failed (${outcome.errorKind}): ${outcome.reason ?: "unknown"}")
            return outcome.errorKind
        }

        if (isLikelyAudio(bytes)) {
            val audioFile = fileRef ?: assetStore.putStoredAsset(assetId, bytes)
            if (audioFile != null) {
                decodedAudioFiles[assetId] = audioFile
                return DecodeStatus.OK
            }
            return DecodeStatus.CORRUPT
        }

        val cap = maxTextureDimForQuality()
        if (DdsDecoder.isDds(bytes)) {
            return try {
                val dds = DdsDecoder.decode(bytes, maxDim = cap.coerceAtLeast(1024))
                if (dds == null) {
                    DiagLog.warn("Decode", "DDS texture $assetId decode failed (${bytes.size} bytes)")
                    DecodeStatus.UNSUPPORTED
                } else {
                    val bmp = dds.toBitmap(useRgb565IfOpaque = graphicsQuality == GraphicsQuality.LOW)
                    decodedBitmaps[assetId] = bmp
                    decodedBitmapMeta[assetId] = DecodedBitmapMeta(maxOf(dds.width, dds.height), cap)
                    maybePrepareCompressed(assetId, bmp, cap)
                    DecodeStatus.OK
                }
            } catch (oom: OutOfMemoryError) {
                DiagLog.warn("Decode", "OOM decoding DDS $assetId", oom)
                shedMemoryCaches()
                DecodeStatus.OOM
            } catch (t: Throwable) {
                DiagLog.warn("Decode", "Error decoding DDS $assetId", t)
                DecodeStatus.CORRUPT
            }
        }

        // Standard raster image (PNG / JPG / WEBP)
        return try {
            val override = bitmapDecoderOverride
            if (override != null) {
                val cfg = if (graphicsQuality == GraphicsQuality.LOW) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
                val bmp = override(bytes, 1, cfg)
                if (bmp != null) {
                    decodedBitmaps[assetId] = bmp
                    decodedBitmapMeta[assetId] = DecodedBitmapMeta(maxOf(bmp.width, bmp.height), cap)
                    maybePrepareCompressed(assetId, bmp, cap)
                    return DecodeStatus.OK
                }
            }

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
                    inPreferredConfig = if (graphicsQuality == GraphicsQuality.LOW) {
                        Bitmap.Config.RGB_565
                    } else {
                        Bitmap.Config.ARGB_8888
                    }
                }
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                if (bmp != null) {
                    decodedBitmaps[assetId] = bmp
                    decodedBitmapMeta[assetId] = DecodedBitmapMeta(origMaxDim, cap)
                    maybePrepareCompressed(assetId, bmp, cap)
                    return DecodeStatus.OK
                }
            }
            val headProbe = String(bytes, 0, minOf(bytes.size, 24), StandardCharsets.US_ASCII)
                .replace(Regex("[^\\x20-\\x7E]"), ".")
            DiagLog.warn("Decode", "Asset $assetId decode failed (${bytes.size} bytes, head='$headProbe')")
            DecodeStatus.CORRUPT
        } catch (oom: OutOfMemoryError) {
            DiagLog.warn("Decode", "OOM decoding bitmap $assetId (${bytes.size} bytes)", oom)
            shedMemoryCaches()
            DecodeStatus.OOM
        } catch (t: Throwable) {
            DiagLog.warn("Decode", "Bitmap $assetId threw ${t::class.java.simpleName}", t)
            DecodeStatus.CORRUPT
        }
    }

    private fun maybePrepareCompressed(assetId: String, bmp: Bitmap, cap: Int) {
        if (!backgroundTextureCompression) return
        runCatching {
            val prepared = Etc2Compressor.prepareFromBitmap(
                assetId = assetId,
                bitmap = bmp,
                qualityCapUsed = cap,
                enableCompression = true
            )
            preparedTextures.put(assetId, prepared)
        }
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
        val safeName = AssetStore.sanitizeFlatName(name) ?: name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val dest = context.contentResolver.openInputStream(uri)?.use { input ->
            assetStore.putLocalAssetStream(safeName, input)
        } ?: throw IllegalStateException("Cannot read selected asset file")
        val idPart = AssetStore.extractIdFromFileName(dest.name)
        invalidateDecodedId(idPart)
        dest.name
    }

    fun importLocalAssetsZip(
        uri: Uri,
        onProgress: (processed: Int, imported: Int) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false }
    ): Result<BulkZipImportResult> = runCatching {
        val res = context.contentResolver.openInputStream(uri)?.use { input ->
            assetStore.importLocalAssetsZip(input, onProgress, isCancelled)
        } ?: throw IllegalStateException("Cannot read selected ZIP file")
        for (id in res.importedAssetIds) {
            invalidateDecodedId(id)
        }
        res
    }

    fun exportStoredAssetsZip(uri: Uri): Result<Int> = runCatching {
        context.contentResolver.openOutputStream(uri)?.use { out ->
            assetStore.exportStoredAssetsZip(out)
        } ?: throw IllegalStateException("Cannot open destination ZIP for writing")
    }

    private fun invalidateDecodedId(idPart: String) {
        decodedMeshes.remove(idPart)
        decodedBitmaps.remove(idPart)
        preparedTextures.remove(idPart)
        decodedBitmapMeta.remove(idPart)
        decodedAudioFiles.remove(idPart)
        clearFailureMarkers(idPart)
    }

    fun fetchRawAssetBytes(assetId: String): ByteArray? {
        val clean = normalizeAssetId(assetId) ?: assetId.trim().takeIf { it.isNotEmpty() } ?: return null
        assetStore.findLocalFile(clean)?.let { f ->
            return runCatching { f.readBytes() }.getOrNull()
        }
        assetStore.findStoredFile(clean)?.let { f ->
            return runCatching { f.readBytes() }.getOrNull()
        }
        if (negativeCache.getValidFailureReason(clean, currentAuthFingerprint()) != null) {
            return null
        }
        if (skipUnauthenticatedDownloads && !deliveryClient.hasCredentials()) {
            return null
        }
        val res = deliveryClient.fetchAssetWithRetry(clean)
        val bytes = res.bytes
        if (bytes != null && bytes.isNotEmpty()) {
            assetStore.putStoredAsset(clean, bytes)
            return bytes
        }
        if (res.failureKind == FailureKind.PERMANENT && res.failureReason != null && !res.skippedNoAuth) {
            recordPermanentFailure(clean, res.failureReason)
        }
        return null
    }

    fun fetchRobloxJson(url: String): org.json.JSONObject? {
        if (!url.startsWith("https://") && !url.startsWith("http://")) return null
        val reqBuilder = okhttp3.Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", AssetDeliveryClient.ROBLOX_UA)
        if (robloxCookie.isNotBlank() && url.contains(".roblox.com")) {
            val cookieVal = if (robloxCookie.contains(".ROBLOSECURITY=")) robloxCookie else ".ROBLOSECURITY=$robloxCookie"
            reqBuilder.header("Cookie", cookieVal)
        }
        return runCatching {
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string()?.trim() ?: return@use null
                if (!body.startsWith("{")) return@use null
                org.json.JSONObject(body)
            }
        }.getOrNull()
    }

    private fun isOnUnmeteredOrWifi(): Boolean {
        wifiConnectedProvider?.let { return it() }
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return true
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }.getOrDefault(true)
    }

    fun getLocalAssetCount(): Int = assetStore.localStats().fileCount
    fun getCachedAssetCount(): Int = assetStore.storedStats().fileCount
    fun getStoredStats(): StoreStats = assetStore.storedStats()
    fun getLocalStats(): StoreStats = assetStore.localStats()

    /**
     * Clears only in-memory caches and negative cache. Leaves `asset_store/` and `local_assets/` intact.
     */
    fun clearCache() {
        activePrepareJob?.cancel()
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

    /**
     * Deletes all downloaded files in `asset_store/` (user `local_assets/` overrides stay intact)
     * and clears in-memory caches.
     */
    fun deleteDownloadedAssets(): Int {
        activePrepareJob?.cancel()
        activeBulkDownloadJob?.cancel()
        clearCache()
        return assetStore.deleteAllStoredAssets()
    }

    fun release() {
        activePrepareJob?.cancel()
        activeBulkDownloadJob?.cancel()
        scope.cancel()
        contentResolver.close()
        decodedBitmaps.clear(recycleBitmaps = true)
        preparedTextures.clear()
        decodedBitmapMeta.clear()
        decodedMeshes.clear()
    }

    companion object {
        const val DEFAULT_CONCURRENCY = 4
        const val DEFAULT_MAX_RETRIES = 3
        const val DEFAULT_BASE_RETRY_DELAY_MS = 350L
        const val CONTENT_KEY_PREFIX = "content:"
        const val NO_CREDS_BANNER = "No Roblox credentials: downloads will fail with 401. Add an API key in Settings."
        private const val NEAR_FOCUS_RADIUS = 120f
    }
}

private fun GraphicsQuality.maxTextureDim(): Int = when (this) {
    GraphicsQuality.LOW -> 256
    GraphicsQuality.MEDIUM -> 512
    GraphicsQuality.HIGH -> 1024
}

private fun GraphicsQuality.bitmapCacheBytes(): Long = when (this) {
    GraphicsQuality.LOW -> 20L * 1024L * 1024L
    GraphicsQuality.MEDIUM -> 40L * 1024L * 1024L
    GraphicsQuality.HIGH -> 80L * 1024L * 1024L
}

private fun GraphicsQuality.preparedCacheBytes(): Long = when (this) {
    GraphicsQuality.LOW -> 12L * 1024L * 1024L
    GraphicsQuality.MEDIUM -> 24L * 1024L * 1024L
    GraphicsQuality.HIGH -> 48L * 1024L * 1024L
}
