package com.example.rbx.ui

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.rbx.data.EngineSettings
import com.example.rbx.data.PlaceCatalogItem
import com.example.rbx.data.PlaceRepository
import com.example.rbx.engine.AssetMissSummary
import com.example.rbx.engine.BulkDownloadProgress
import com.example.rbx.engine.CameraMode
import com.example.rbx.engine.ConnectionTestResult
import com.example.rbx.engine.ContentStatus
import com.example.rbx.engine.CrashLogger
import com.example.rbx.engine.EngineController
import com.example.rbx.engine.GraphicsQuality
import com.example.rbx.engine.PlaceAssetInventory
import com.example.rbx.engine.RbxAssetManager
import com.example.rbx.engine.StoreStats
import com.example.rbx.model.RbxApiSchema
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

enum class LibraryFilter { ALL, BUNDLED, IMPORTED }

data class ZipTransferProgress(
    val active: Boolean = false,
    val label: String = "",
    val processed: Long = 0L,
    val total: Long = -1L
)

data class LibraryUiState(
    val places: List<PlaceCatalogItem> = emptyList(),
    val filter: LibraryFilter = LibraryFilter.ALL,
    val searchQuery: String = "",
    val isLoadingPlace: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val localAssetCount: Int = 0,
    val localAssetBytes: Long = 0L,
    val cachedAssetCount: Int = 0,
    val storedAssetBytes: Long = 0L,
    val contentStatus: ContentStatus = ContentStatus(false, "None", 0, 0L),
    val placeInventories: Map<String, PlaceAssetInventory> = emptyMap(),
    val placeDownloadSummaries: Map<String, AssetMissSummary> = emptyMap(),
    val bulkDownload: BulkDownloadProgress = BulkDownloadProgress(),
    val zipImportProgress: ZipTransferProgress = ZipTransferProgress(),
    val contentImportProgress: ZipTransferProgress = ZipTransferProgress(),
    val connectionTestRunning: Boolean = false,
    val connectionTestResult: ConnectionTestResult? = null,
    val latestCrashText: String? = null,
    val credentialWarning: String? = null
)

class BloxViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = PlaceRepository(application)
    val assetManager = RbxAssetManager(application)

    val settings: StateFlow<EngineSettings> = repository.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), EngineSettings())

    private val _bundledPlaces = MutableStateFlow(repository.bundledPlaces)
    private val _filter = MutableStateFlow(LibraryFilter.ALL)
    private val _search = MutableStateFlow("")
    private val _loading = MutableStateFlow(false)
    private val _status = MutableStateFlow<String?>(null)
    private val _error = MutableStateFlow<String?>(null)
    private val _assetStatsTick = MutableStateFlow(0)

    private val _storedStats = MutableStateFlow(StoreStats(0, 0L))
    private val _localStats = MutableStateFlow(StoreStats(0, 0L))
    private val _contentStatus = MutableStateFlow(ContentStatus(false, "None", 0, 0L))
    private val _placeInventories = MutableStateFlow<Map<String, PlaceAssetInventory>>(emptyMap())
    private val _placeDownloadSummaries = MutableStateFlow<Map<String, AssetMissSummary>>(emptyMap())
    private val _zipImportProgress = MutableStateFlow(ZipTransferProgress())
    private val _contentImportProgress = MutableStateFlow(ZipTransferProgress())
    private val _connectionTestRunning = MutableStateFlow(false)
    private val _connectionTestResult = MutableStateFlow<ConnectionTestResult?>(null)
    private val _latestCrashText = MutableStateFlow<String?>(null)

    private var zipImportJob: Job? = null
    private val zipImportCancelled = AtomicBoolean(false)
    private var contentImportJob: Job? = null
    private val contentImportCancelled = AtomicBoolean(false)

    init {
        RbxApiSchema.ensureLoaded(application)
        viewModelScope.launch {
            runCatching { repository.migratePlaintextCredentials() }
            runCatching { repository.initializeProfileDefaultsIfUnset(assetManager.memoryProfile) }
            runCatching {
                val initial = repository.settingsFlow.first()
                assetManager.configureAuth(initial.robloxCookie, initial.openCloudApiKey)
                val q = resolveGraphicsQuality(initial)
                assetManager.setGraphicsQuality(q)
                CrashLogger.currentGraphicsTier = q.label
            }
            _bundledPlaces.value = repository.inspectBundledCatalogStats()
            refreshDiskStatsAndCrash()
            recomputeAllPlaceInventories()
        }

        // Keep auth synced whenever settings change
        viewModelScope.launch {
            repository.settingsFlow.collect { s ->
                assetManager.configureAuth(s.robloxCookie, s.openCloudApiKey)
                val q = resolveGraphicsQuality(s)
                assetManager.setGraphicsQuality(q)
                CrashLogger.currentGraphicsTier = q.label
            }
        }
    }

    private fun resolveGraphicsQuality(s: EngineSettings): GraphicsQuality =
        GraphicsQuality.entries.firstOrNull { it.name.equals(s.graphicsQualityName, ignoreCase = true) }
            ?: assetManager.memoryProfile.defaultQuality

    private data class DiskAndTransferSnapshot(
        val stored: StoreStats,
        val local: StoreStats,
        val content: ContentStatus,
        val inventories: Map<String, PlaceAssetInventory>,
        val summaries: Map<String, AssetMissSummary>,
        val bulk: BulkDownloadProgress,
        val zipImport: ZipTransferProgress,
        val contentImport: ZipTransferProgress,
        val testRunning: Boolean,
        val testResult: ConnectionTestResult?,
        val crashText: String?,
        val credWarning: String?
    )

    private val diskAndTransferFlow = combine(
        combine(_storedStats, _localStats, _contentStatus, _placeInventories, _placeDownloadSummaries) { a, b, c, d, e ->
            arrayOf(a, b, c, d, e)
        },
        combine(
            assetManager.bulkDownload,
            _zipImportProgress,
            _contentImportProgress,
            _connectionTestRunning,
            _connectionTestResult
        ) { a, b, c, d, e ->
            arrayOf(a, b, c, d, e)
        },
        _latestCrashText,
        assetManager.credentialWarning
    ) { diskArr, txArr, crashText, credWarn ->
        @Suppress("UNCHECKED_CAST")
        DiskAndTransferSnapshot(
            stored = diskArr[0] as StoreStats,
            local = diskArr[1] as StoreStats,
            content = diskArr[2] as ContentStatus,
            inventories = diskArr[3] as Map<String, PlaceAssetInventory>,
            summaries = diskArr[4] as Map<String, AssetMissSummary>,
            bulk = txArr[0] as BulkDownloadProgress,
            zipImport = txArr[1] as ZipTransferProgress,
            contentImport = txArr[2] as ZipTransferProgress,
            testRunning = txArr[3] as Boolean,
            testResult = txArr[4] as ConnectionTestResult?,
            crashText = crashText,
            credWarning = credWarn
        )
    }

    val libraryState: StateFlow<LibraryUiState> = combine(
        repository.importedPlacesFlow,
        _bundledPlaces,
        _filter,
        _search,
        _loading,
        _status,
        _error,
        _assetStatsTick,
        diskAndTransferFlow
    ) { arr ->
        @Suppress("UNCHECKED_CAST")
        val imported = arr[0] as List<PlaceCatalogItem>
        @Suppress("UNCHECKED_CAST")
        val bundled = arr[1] as List<PlaceCatalogItem>
        val filter = arr[2] as LibraryFilter
        val query = arr[3] as String
        val loading = arr[4] as Boolean
        val status = arr[5] as String?
        val error = arr[6] as String?
        val snap = arr[8] as DiskAndTransferSnapshot

        val all = imported + bundled
        val filtered = all.filter { item ->
            val matchesFilter = when (filter) {
                LibraryFilter.ALL -> true
                LibraryFilter.BUNDLED -> item.isBundled
                LibraryFilter.IMPORTED -> !item.isBundled
            }
            val matchesQuery = query.isBlank() ||
                item.title.contains(query, ignoreCase = true) ||
                item.subtitle.contains(query, ignoreCase = true) ||
                item.format.contains(query, ignoreCase = true)
            matchesFilter && matchesQuery
        }
        LibraryUiState(
            places = filtered,
            filter = filter,
            searchQuery = query,
            isLoadingPlace = loading,
            statusMessage = status,
            errorMessage = error,
            localAssetCount = snap.local.fileCount,
            localAssetBytes = snap.local.totalBytes,
            cachedAssetCount = snap.stored.fileCount,
            storedAssetBytes = snap.stored.totalBytes,
            contentStatus = snap.content,
            placeInventories = snap.inventories,
            placeDownloadSummaries = snap.summaries,
            bulkDownload = snap.bulk,
            zipImportProgress = snap.zipImport,
            contentImportProgress = snap.contentImport,
            connectionTestRunning = snap.testRunning,
            connectionTestResult = snap.testResult,
            latestCrashText = snap.crashText,
            credentialWarning = snap.credWarning
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        LibraryUiState(places = repository.bundledPlaces)
    )

    private val _activeController = MutableStateFlow<EngineController?>(null)
    val activeController: StateFlow<EngineController?> = _activeController.asStateFlow()

    private fun refreshDiskStatsAndCrash() {
        viewModelScope.launch(Dispatchers.IO) {
            _storedStats.value = assetManager.getStoredStats()
            _localStats.value = assetManager.getLocalStats()
            _contentStatus.value = assetManager.contentResolver.getStatus()
            _latestCrashText.value = CrashLogger.readLatestCrash(getApplication())
            _assetStatsTick.value++
        }
    }

    private fun recomputeAllPlaceInventories() {
        viewModelScope.launch(Dispatchers.IO) {
            val all = repository.importedPlacesFlow.first() + _bundledPlaces.value
            val result = HashMap<String, PlaceAssetInventory>(all.size)
            for (item in all) {
                repository.loadPlace(item).onSuccess { place ->
                    result[item.id] = assetManager.computePlaceAssetInventory(place)
                }
            }
            _placeInventories.value = result
        }
    }

    private fun recomputeInventoryForPlace(item: PlaceCatalogItem) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.loadPlace(item).onSuccess { place ->
                val inv = assetManager.computePlaceAssetInventory(place)
                _placeInventories.value = _placeInventories.value.toMutableMap().apply {
                    put(item.id, inv)
                }
            }
        }
    }

    fun setFilter(filter: LibraryFilter) {
        _filter.value = filter
    }

    fun setSearchQuery(q: String) {
        _search.value = q
    }

    fun clearBanner() {
        _status.value = null
        _error.value = null
    }

    fun saveCredentials(apiKey: String, cookie: String) {
        viewModelScope.launch {
            val cleanKey = apiKey.trim()
            val cleanCookie = cookie.trim()
            repository.updateSettings { cur ->
                val enableAuto = if (cur.autoDownloadOnLaunch == null && (cleanKey.isNotEmpty() || cleanCookie.isNotEmpty())) {
                    true
                } else {
                    cur.autoDownloadOnLaunch
                }
                cur.copy(
                    openCloudApiKey = cleanKey,
                    robloxCookie = cleanCookie,
                    autoDownloadOnLaunch = enableAuto
                )
            }
            assetManager.configureAuth(cleanCookie, cleanKey)
            _connectionTestResult.value = null
            _status.value = if (cleanKey.isNotEmpty() || cleanCookie.isNotEmpty()) {
                "Roblox credentials saved cleanly"
            } else {
                "Cleared stored Roblox credentials"
            }
        }
    }

    fun testConnection(apiKeyInput: String, cookieInput: String) {
        if (_connectionTestRunning.value) return
        viewModelScope.launch {
            _connectionTestRunning.value = true
            val res = withContext(Dispatchers.IO) {
                assetManager.testConnectionWithCredentials(apiKeyInput, cookieInput)
            }
            _connectionTestResult.value = res
            _connectionTestRunning.value = false
        }
    }

    fun setGraphicsQualityTier(quality: GraphicsQuality) {
        updateSettings { cur ->
            cur.copy(
                graphicsQualityName = quality.name,
                shadowsEnabled = quality == GraphicsQuality.HIGH,
                studsEnabled = quality != GraphicsQuality.LOW
            )
        }
        assetManager.setGraphicsQuality(quality)
        CrashLogger.currentGraphicsTier = quality.label
    }

    fun importPlace(uri: Uri) {
        viewModelScope.launch {
            _loading.value = true
            _error.value = null
            _status.value = null
            val res = repository.importPlaceFromUri(uri)
            _loading.value = false
            res.onSuccess { item ->
                _status.value = "Imported '${item.title}' (${item.format}, ${item.partCount} parts)"
                recomputeInventoryForPlace(item)
            }.onFailure { err ->
                _error.value = "Import failed: ${err.message ?: "Unsupported or corrupt RBXL file"}"
            }
        }
    }

    fun importLocalAsset(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            _error.value = null
            val res = assetManager.importLocalAsset(uri)
            res.onSuccess { filename ->
                refreshDiskStatsAndCrash()
                recomputeAllPlaceInventories()
                _status.value = "Imported local asset '$filename' (overrides matching Roblox asset ID)"
            }.onFailure { err ->
                _error.value = "Asset import failed: ${err.message ?: "Could not read file"}"
            }
        }
    }

    fun importAssetsZip(uri: Uri) {
        zipImportJob?.cancel()
        zipImportCancelled.set(false)
        zipImportJob = viewModelScope.launch(Dispatchers.IO) {
            _error.value = null
            _zipImportProgress.value = ZipTransferProgress(active = true, label = "Importing assets ZIP...")
            val res = assetManager.importLocalAssetsZip(
                uri = uri,
                onProgress = { processed, imported ->
                    _zipImportProgress.value = ZipTransferProgress(
                        active = true,
                        label = "Processed $processed files ($imported matched)",
                        processed = processed.toLong(),
                        total = -1L
                    )
                },
                isCancelled = { zipImportCancelled.get() }
            )
            _zipImportProgress.value = ZipTransferProgress()
            res.onSuccess { bulk ->
                refreshDiskStatsAndCrash()
                recomputeAllPlaceInventories()
                _status.value = "Imported ${bulk.importedCount} assets from ZIP (${bulk.skippedCount} skipped)"
            }.onFailure { err ->
                _error.value = if (zipImportCancelled.get()) {
                    "Asset ZIP import cancelled"
                } else {
                    "Asset ZIP import failed: ${err.message ?: "Invalid ZIP archive"}"
                }
            }
        }
    }

    fun cancelZipImport() {
        zipImportCancelled.set(true)
        zipImportJob?.cancel()
        _zipImportProgress.value = ZipTransferProgress()
    }

    fun exportStoredAssetsZip(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            _error.value = null
            val res = assetManager.exportStoredAssetsZip(uri)
            res.onSuccess { count ->
                _status.value = "Exported $count stored assets to ZIP"
            }.onFailure { err ->
                _error.value = "Export failed: ${err.message ?: "Could not write ZIP"}"
            }
        }
    }

    fun clearAssetCache() {
        assetManager.clearCache()
        refreshDiskStatsAndCrash()
        _status.value = "Cleared in-memory & negative asset caches (stored files kept)"
    }

    fun deleteDownloadedAssets() {
        viewModelScope.launch(Dispatchers.IO) {
            val prevBytes = assetManager.getStoredStats().totalBytes
            val deletedCount = assetManager.deleteDownloadedAssets()
            refreshDiskStatsAndCrash()
            recomputeAllPlaceInventories()
            val mb = prevBytes / (1024f * 1024f)
            _status.value = String.format("Deleted %d downloaded assets (%.1f MB freed)", deletedCount, mb)
        }
    }

    fun importContentZip(uri: Uri) {
        contentImportJob?.cancel()
        contentImportCancelled.set(false)
        contentImportJob = viewModelScope.launch(Dispatchers.IO) {
            _error.value = null
            val app = getApplication<Application>()
            val expectedSize = runCatching {
                app.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                    val idx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (idx >= 0 && c.moveToFirst()) c.getLong(idx) else -1L
                } ?: -1L
            }.getOrDefault(-1L)

            _contentImportProgress.value = ZipTransferProgress(
                active = true,
                label = "Copying content.zip...",
                processed = 0L,
                total = expectedSize
            )

            val res = runCatching {
                app.contentResolver.openInputStream(uri)?.use { input ->
                    assetManager.contentResolver.importZipStream(
                        input = input,
                        expectedBytes = expectedSize,
                        onProgress = { copied, total ->
                            val copiedMb = copied / (1024f * 1024f)
                            val lbl = if (total > 0L) {
                                String.format("Copying %.1f / %.1f MB...", copiedMb, total / (1024f * 1024f))
                            } else {
                                String.format("Copying %.1f MB...", copiedMb)
                            }
                            _contentImportProgress.value = ZipTransferProgress(true, lbl, copied, total)
                        },
                        isCancelled = { contentImportCancelled.get() }
                    ).getOrThrow()
                } ?: throw IllegalStateException("Cannot read selected content ZIP")
            }

            _contentImportProgress.value = ZipTransferProgress()
            res.onSuccess { status ->
                refreshDiskStatsAndCrash()
                _status.value = status.formatLabel()
            }.onFailure { err ->
                _error.value = if (contentImportCancelled.get()) {
                    "Content ZIP import cancelled"
                } else {
                    "Content import failed: ${err.message ?: "Invalid ZIP archive"}"
                }
            }
        }
    }

    fun cancelContentImport() {
        contentImportCancelled.set(true)
        contentImportJob?.cancel()
        _contentImportProgress.value = ZipTransferProgress()
    }

    fun removeContentZip() {
        viewModelScope.launch(Dispatchers.IO) {
            val removed = assetManager.contentResolver.removeImportedZip()
            refreshDiskStatsAndCrash()
            _status.value = if (removed) "Removed imported Roblox content ZIP" else "No imported content ZIP to remove"
        }
    }

    fun downloadMissingForPlace(item: PlaceCatalogItem) {
        viewModelScope.launch(Dispatchers.IO) {
            _error.value = null
            val res = repository.loadPlace(item)
            res.onSuccess { place ->
                val cfg = settings.value
                val job = assetManager.downloadMissingAssets(
                    placeId = item.id,
                    place = place,
                    wifiOnly = cfg.wifiOnlyDownloads
                ) { summary ->
                    _placeDownloadSummaries.value = _placeDownloadSummaries.value.toMutableMap().apply {
                        put(item.id, summary)
                    }
                    refreshDiskStatsAndCrash()
                    recomputeInventoryForPlace(item)
                }
                job.join()
            }.onFailure { err ->
                _error.value = "Failed to inspect '${item.title}': ${err.message}"
            }
        }
    }

    fun cancelBulkDownload() {
        assetManager.cancelBulkDownload()
    }

    fun deletePlace(item: PlaceCatalogItem) {
        viewModelScope.launch {
            repository.deleteImportedPlace(item)
            _placeInventories.value = _placeInventories.value.toMutableMap().apply { remove(item.id) }
            _status.value = "Removed '${item.title}'"
        }
    }

    fun deleteCrashLogs() {
        viewModelScope.launch(Dispatchers.IO) {
            CrashLogger.deleteAllCrashes(getApplication())
            _latestCrashText.value = null
            _status.value = "Deleted saved crash reports"
        }
    }

    fun buildDiagnosticsReport(): String {
        val summary = _activeController.value?.hudState?.value?.assetMissSummary
            ?: assetManager.missSummary.value
        val s = _storedStats.value
        val l = _localStats.value
        val storeText = String.format(
            "stored=%d (%.1f MB), local=%d, %s",
            s.fileCount,
            s.totalBytes / (1024f * 1024f),
            l.fileCount,
            _contentStatus.value.formatLabel()
        )
        return CrashLogger.buildDiagnosticsReport(
            context = getApplication(),
            assetMissSummary = summary,
            unimplementedApis = _activeController.value?.getUnimplementedApis().orEmpty(),
            storeStatsText = storeText
        )
    }

    fun onTrimMemory(level: Int) {
        assetManager.onTrimMemory(level)
    }

    fun pauseDownloadsForBackground() {
        assetManager.pauseActiveDownloadsForBackground()
    }

    fun launchPlace(item: PlaceCatalogItem, initialMode: CameraMode, onLaunched: () -> Unit) {
        if (_loading.value) return
        viewModelScope.launch {
            _loading.value = true
            _error.value = null
            val res = repository.loadPlace(item)
            res.onSuccess { place ->
                val cfg = settings.value
                val quality = resolveGraphicsQuality(cfg)
                val prev = _activeController.value
                val controllerResult = runCatching {
                    withContext(Dispatchers.Default) {
                        prev?.release()
                        EngineController(
                            place = place,
                            assetManager = assetManager,
                            initialMode = initialMode,
                            initialShadows = cfg.shadowsEnabled,
                            initialStuds = cfg.studsEnabled,
                            initialFov = cfg.fovDeg,
                            initialQuality = quality,
                            allowNetworkAssetDownload = cfg.effectiveAutoDownload(),
                            wifiOnlyAssetDownload = cfg.wifiOnlyDownloads
                        ).also { ctrl ->
                            ctrl.configureNetworkingAndAuth(
                                displayName = cfg.playerDisplayName,
                                robloxCookie = cfg.robloxCookie,
                                openCloudApiKey = cfg.openCloudApiKey,
                                openCloudUniverseId = cfg.openCloudUniverseId,
                                relayUrl = cfg.multiplayerRelayUrl,
                                roomId = item.id
                            )
                        }
                    }
                }
                _loading.value = false
                controllerResult.onSuccess { controller ->
                    _activeController.value = controller
                    onLaunched()
                }.onFailure { err ->
                    _error.value = "Failed to initialize '${item.title}': ${err.message}"
                }
            }.onFailure { err ->
                _loading.value = false
                _error.value = "Failed to open '${item.title}': ${err.message}"
            }
        }
    }

    fun exitPlace() {
        _activeController.value?.release()
        _activeController.value = null
        CrashLogger.currentPlaceName = "Library"
        refreshDiskStatsAndCrash()
        recomputeAllPlaceInventories()
    }

    fun updateSettings(transform: (EngineSettings) -> EngineSettings) {
        viewModelScope.launch {
            repository.updateSettings(transform)
            val s = settings.value
            val q = resolveGraphicsQuality(s)
            _activeController.value?.let { ctrl ->
                ctrl.setGraphicsQuality(q)
                ctrl.setShadowsEnabled(s.shadowsEnabled)
                ctrl.setStudsEnabled(s.studsEnabled)
                ctrl.setFov(s.fovDeg)
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        _activeController.value?.release()
        assetManager.release()
    }
}
