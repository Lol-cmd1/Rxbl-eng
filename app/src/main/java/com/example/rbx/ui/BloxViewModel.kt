package com.example.rbx.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.rbx.data.EngineSettings
import com.example.rbx.data.PlaceCatalogItem
import com.example.rbx.data.PlaceRepository
import com.example.rbx.engine.CameraMode
import com.example.rbx.engine.EngineController
import com.example.rbx.engine.RbxAssetManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class LibraryFilter { ALL, BUNDLED, IMPORTED }

data class LibraryUiState(
    val places: List<PlaceCatalogItem> = emptyList(),
    val filter: LibraryFilter = LibraryFilter.ALL,
    val searchQuery: String = "",
    val isLoadingPlace: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val localAssetCount: Int = 0,
    val cachedAssetCount: Int = 0
)

class BloxViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = PlaceRepository(application)
    val assetManager = RbxAssetManager(application)

    val settings: StateFlow<EngineSettings> = repository.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), EngineSettings())

    private val _filter = MutableStateFlow(LibraryFilter.ALL)
    private val _search = MutableStateFlow("")
    private val _loading = MutableStateFlow(false)
    private val _status = MutableStateFlow<String?>(null)
    private val _error = MutableStateFlow<String?>(null)
    private val _assetStatsTick = MutableStateFlow(0)

    val libraryState: StateFlow<LibraryUiState> = combine(
        repository.importedPlacesFlow,
        _filter,
        _search,
        _loading,
        _status,
        _assetStatsTick
    ) { arr ->
        @Suppress("UNCHECKED_CAST")
        val imported = arr[0] as List<PlaceCatalogItem>
        val filter = arr[1] as LibraryFilter
        val query = arr[2] as String
        val loading = arr[3] as Boolean
        val status = arr[4] as String?

        val all = imported + repository.bundledPlaces
        val filtered = all.filter { item ->
            val matchesFilter = when (filter) {
                LibraryFilter.ALL -> true
                LibraryFilter.BUNDLED -> item.isBundled
                LibraryFilter.IMPORTED -> !item.isBundled
            }
            val matchesQuery = query.isBlank() ||
                item.title.contains(query, ignoreCase = true) ||
                item.format.contains(query, ignoreCase = true)
            matchesFilter && matchesQuery
        }
        LibraryUiState(
            places = filtered,
            filter = filter,
            searchQuery = query,
            isLoadingPlace = loading,
            statusMessage = status,
            errorMessage = _error.value,
            localAssetCount = assetManager.getLocalAssetCount(),
            cachedAssetCount = assetManager.getCachedAssetCount()
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        LibraryUiState(
            places = repository.bundledPlaces,
            localAssetCount = assetManager.getLocalAssetCount(),
            cachedAssetCount = assetManager.getCachedAssetCount()
        )
    )

    private val _activeController = MutableStateFlow<EngineController?>(null)
    val activeController: StateFlow<EngineController?> = _activeController.asStateFlow()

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

    fun importPlace(uri: Uri) {
        viewModelScope.launch {
            _loading.value = true
            _error.value = null
            _status.value = null
            val res = repository.importPlaceFromUri(uri)
            _loading.value = false
            res.onSuccess { item ->
                _status.value = "Imported '${item.title}' (${item.format}, ${item.partCount} parts)"
            }.onFailure { err ->
                _error.value = "Import failed: ${err.message ?: "Unsupported or corrupt RBXL file"}"
            }
        }
    }

    fun importLocalAsset(uri: Uri) {
        viewModelScope.launch {
            _error.value = null
            val res = assetManager.importLocalAsset(uri)
            res.onSuccess { filename ->
                _assetStatsTick.value++
                _status.value = "Imported local asset '$filename' (overrides matching Roblox asset ID)"
            }.onFailure { err ->
                _error.value = "Asset import failed: ${err.message ?: "Could not read file"}"
            }
        }
    }

    fun clearAssetCache() {
        assetManager.clearCache()
        _assetStatsTick.value++
        _status.value = "Cleared downloaded asset cache"
    }

    fun deletePlace(item: PlaceCatalogItem) {
        viewModelScope.launch {
            repository.deleteImportedPlace(item)
            _status.value = "Removed '${item.title}'"
        }
    }

    fun launchPlace(item: PlaceCatalogItem, initialMode: CameraMode, onLaunched: () -> Unit) {
        viewModelScope.launch {
            _loading.value = true
            _error.value = null
            val res = repository.loadPlace(item)
            _loading.value = false
            res.onSuccess { place ->
                _activeController.value?.release()
                val cfg = settings.value
                _activeController.value = EngineController(
                    place = place,
                    assetManager = assetManager,
                    initialMode = initialMode,
                    initialShadows = cfg.shadowsEnabled,
                    initialStuds = cfg.studsEnabled,
                    initialFov = cfg.fovDeg
                )
                onLaunched()
            }.onFailure { err ->
                _error.value = "Failed to open '${item.title}': ${err.message}"
            }
        }
    }

    fun exitPlace() {
        _activeController.value?.release()
        _activeController.value = null
        _assetStatsTick.value++
    }

    fun updateSettings(transform: (EngineSettings) -> EngineSettings) {
        viewModelScope.launch {
            repository.updateSettings(transform)
            val s = settings.value
            _activeController.value?.let { ctrl ->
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
