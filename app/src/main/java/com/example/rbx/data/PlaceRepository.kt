package com.example.rbx.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.rbx.model.RbxPlace
import com.example.rbx.parser.RbxPlaceLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

private val Context.bloxDataStore by preferencesDataStore(name = "bloxforge_prefs")

data class PlaceCatalogItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val format: String, // "RBXL" or "RBXLX"
    val isBundled: Boolean,
    val assetPath: String? = null,
    val localFileName: String? = null,
    val fileSizeBytes: Long = 0L,
    val partCount: Int = 0,
    val scriptCount: Int = 0,
    val accentHex: Long = 0xFF2D7FF9
)

data class EngineSettings(
    val shadowsEnabled: Boolean = true,
    val studsEnabled: Boolean = true,
    val fovDeg: Float = 70f,
    val cameraSensitivity: Float = 1.0f,
    val darkTheme: Boolean = true,
    val playerDisplayName: String = "Builder",
    val robloxCookie: String = "",
    val openCloudApiKey: String = "",
    val openCloudUniverseId: String = "",
    val multiplayerRelayUrl: String = "",
    val graphicsQualityName: String = "",
    val autoDownloadOnLaunch: Boolean? = null,
    val wifiOnlyDownloads: Boolean = true
) {
    fun hasCredentials(): Boolean = openCloudApiKey.isNotBlank() || robloxCookie.isNotBlank()

    fun effectiveAutoDownload(): Boolean = autoDownloadOnLaunch ?: hasCredentials()

    override fun toString(): String =
        "EngineSettings(shadowsEnabled=$shadowsEnabled, studsEnabled=$studsEnabled, " +
            "fovDeg=$fovDeg, cameraSensitivity=$cameraSensitivity, darkTheme=$darkTheme, " +
            "playerDisplayName=$playerDisplayName, " +
            "robloxCookie=${if (robloxCookie.isBlank()) "" else "[REDACTED]"}, " +
            "openCloudApiKey=${if (openCloudApiKey.isBlank()) "" else "[REDACTED]"}, " +
            "openCloudUniverseId=$openCloudUniverseId, multiplayerRelayUrl=$multiplayerRelayUrl, " +
            "graphicsQualityName=$graphicsQualityName, wifiOnlyDownloads=$wifiOnlyDownloads)"
}

class PlaceRepository(
    private val context: Context,
    private val credentialCipher: CredentialCipher = CredentialCipher()
) {

    private val KEY_IMPORTED_JSON = stringPreferencesKey("imported_places_json")
    private val KEY_SHADOWS = booleanPreferencesKey("shadows_enabled")
    private val KEY_STUDS = booleanPreferencesKey("studs_enabled")
    private val KEY_FOV = floatPreferencesKey("fov_deg")
    private val KEY_SENSITIVITY = floatPreferencesKey("camera_sensitivity")
    private val KEY_DARK_THEME = booleanPreferencesKey("dark_theme")
    private val KEY_DISPLAY_NAME = stringPreferencesKey("player_display_name")
    private val KEY_ROBLOX_COOKIE = stringPreferencesKey("roblox_cookie")
    private val KEY_OPENCLOUD_KEY = stringPreferencesKey("opencloud_api_key")
    private val KEY_OPENCLOUD_UNIVERSE = stringPreferencesKey("opencloud_universe_id")
    private val KEY_RELAY_URL = stringPreferencesKey("multiplayer_relay_url")
    private val KEY_QUALITY_TIER = stringPreferencesKey("graphics_quality_tier")
    private val KEY_AUTO_DOWNLOAD = booleanPreferencesKey("auto_download_on_launch")
    private val KEY_WIFI_ONLY = booleanPreferencesKey("wifi_only_downloads")

    private val parseMutex = Mutex()

    private val placesDir: File
        get() = File(context.filesDir, "places").apply { if (!exists()) mkdirs() }

    val settingsFlow: Flow<EngineSettings> = context.bloxDataStore.data.map { prefs ->
        EngineSettings(
            shadowsEnabled = prefs[KEY_SHADOWS] ?: true,
            studsEnabled = prefs[KEY_STUDS] ?: true,
            fovDeg = prefs[KEY_FOV] ?: 70f,
            cameraSensitivity = prefs[KEY_SENSITIVITY] ?: 1.0f,
            darkTheme = prefs[KEY_DARK_THEME] ?: true,
            playerDisplayName = prefs[KEY_DISPLAY_NAME] ?: "Builder",
            robloxCookie = credentialCipher.decrypt(prefs[KEY_ROBLOX_COOKIE]),
            openCloudApiKey = credentialCipher.decrypt(prefs[KEY_OPENCLOUD_KEY]),
            openCloudUniverseId = prefs[KEY_OPENCLOUD_UNIVERSE] ?: "",
            multiplayerRelayUrl = prefs[KEY_RELAY_URL] ?: "",
            graphicsQualityName = prefs[KEY_QUALITY_TIER] ?: "",
            autoDownloadOnLaunch = prefs[KEY_AUTO_DOWNLOAD],
            wifiOnlyDownloads = prefs[KEY_WIFI_ONLY] ?: true
        )
    }

    suspend fun migratePlaintextCredentials() {
        context.bloxDataStore.edit { prefs ->
            val rawCookie = prefs[KEY_ROBLOX_COOKIE]
            if (!rawCookie.isNullOrBlank() && !credentialCipher.isEncrypted(rawCookie)) {
                prefs[KEY_ROBLOX_COOKIE] = credentialCipher.encrypt(rawCookie)
            }
            val rawKey = prefs[KEY_OPENCLOUD_KEY]
            if (!rawKey.isNullOrBlank() && !credentialCipher.isEncrypted(rawKey)) {
                prefs[KEY_OPENCLOUD_KEY] = credentialCipher.encrypt(rawKey)
            }
        }
    }

    suspend fun initializeProfileDefaultsIfUnset(profile: com.example.rbx.engine.MemoryProfile) {
        context.bloxDataStore.edit { prefs ->
            if (prefs[KEY_QUALITY_TIER].isNullOrBlank()) {
                val defQ = profile.defaultQuality
                prefs[KEY_QUALITY_TIER] = defQ.name
                if (prefs[KEY_SHADOWS] == null) {
                    prefs[KEY_SHADOWS] = defQ == com.example.rbx.engine.GraphicsQuality.HIGH
                }
                if (prefs[KEY_STUDS] == null) {
                    prefs[KEY_STUDS] = defQ != com.example.rbx.engine.GraphicsQuality.LOW
                }
            }
        }
    }

    suspend fun updateSettings(transform: (EngineSettings) -> EngineSettings) {
        context.bloxDataStore.edit { prefs ->
            val current = EngineSettings(
                shadowsEnabled = prefs[KEY_SHADOWS] ?: true,
                studsEnabled = prefs[KEY_STUDS] ?: true,
                fovDeg = prefs[KEY_FOV] ?: 70f,
                cameraSensitivity = prefs[KEY_SENSITIVITY] ?: 1.0f,
                darkTheme = prefs[KEY_DARK_THEME] ?: true,
                playerDisplayName = prefs[KEY_DISPLAY_NAME] ?: "Builder",
                robloxCookie = credentialCipher.decrypt(prefs[KEY_ROBLOX_COOKIE]),
                openCloudApiKey = credentialCipher.decrypt(prefs[KEY_OPENCLOUD_KEY]),
                openCloudUniverseId = prefs[KEY_OPENCLOUD_UNIVERSE] ?: "",
                multiplayerRelayUrl = prefs[KEY_RELAY_URL] ?: "",
                graphicsQualityName = prefs[KEY_QUALITY_TIER] ?: "",
                autoDownloadOnLaunch = prefs[KEY_AUTO_DOWNLOAD],
                wifiOnlyDownloads = prefs[KEY_WIFI_ONLY] ?: true
            )
            val updated = transform(current)
            prefs[KEY_SHADOWS] = updated.shadowsEnabled
            prefs[KEY_STUDS] = updated.studsEnabled
            prefs[KEY_FOV] = updated.fovDeg
            prefs[KEY_SENSITIVITY] = updated.cameraSensitivity
            prefs[KEY_DARK_THEME] = updated.darkTheme
            prefs[KEY_DISPLAY_NAME] = updated.playerDisplayName
            prefs[KEY_ROBLOX_COOKIE] = credentialCipher.encrypt(updated.robloxCookie)
            prefs[KEY_OPENCLOUD_KEY] = credentialCipher.encrypt(updated.openCloudApiKey)
            prefs[KEY_OPENCLOUD_UNIVERSE] = updated.openCloudUniverseId
            prefs[KEY_RELAY_URL] = updated.multiplayerRelayUrl
            if (updated.graphicsQualityName.isNotBlank()) {
                prefs[KEY_QUALITY_TIER] = updated.graphicsQualityName
            }
            updated.autoDownloadOnLaunch?.let { prefs[KEY_AUTO_DOWNLOAD] = it }
            prefs[KEY_WIFI_ONLY] = updated.wifiOnlyDownloads
        }
    }

    val bundledPlaces: List<PlaceCatalogItem> by lazy { discoverBundledPlaces() }

    private fun discoverBundledPlaces(): List<PlaceCatalogItem> {
        val curated = mapOf(
            "classic_crossroads.rbxlx" to PlaceCatalogItem(
                id = "bundled_crossroads",
                title = "Classic Crossroads",
                subtitle = "Iconic brick battleground with towers, stud bridges, trampolines, and unanchored crates.",
                format = "RBXLX",
                isBundled = true,
                assetPath = "places/classic_crossroads.rbxlx",
                partCount = 54,
                scriptCount = 3,
                accentHex = 0xFF2D7FF9
            ),
            "neon_ascent_obby.rbxlx" to PlaceCatalogItem(
                id = "bundled_obby",
                title = "Neon Ascent Obby",
                subtitle = "Multi-stage obstacle course with live Touched kill-bricks, rotating sweepers, and checkpoints.",
                format = "RBXLX",
                isBundled = true,
                assetPath = "places/neon_ascent_obby.rbxlx",
                partCount = 46,
                scriptCount = 3,
                accentHex = 0xFF00D084
            ),
            "midnight_skyline.rbxlx" to PlaceCatalogItem(
                id = "bundled_midnight",
                title = "Midnight Skyline",
                subtitle = "Atmospheric night showcase with PointLights, Glass towers, ForceField core, and Water fountain.",
                format = "RBXLX",
                isBundled = true,
                assetPath = "places/midnight_skyline.rbxlx",
                partCount = 48,
                scriptCount = 2,
                accentHex = 0xFF8B5CF6
            )
        )

        val assetFiles = runCatching { context.assets.list("places")?.toList().orEmpty() }
            .getOrDefault(emptyList())
            .filter { name ->
                val lower = name.lowercase()
                lower.endsWith(".rbxl") || lower.endsWith(".rbxlx")
            }

        val discovered = mutableListOf<PlaceCatalogItem>()
        val extraAccents = longArrayOf(0xFF38BDF8, 0xFFF59E0B, 0xFFEC4899, 0xFF10B981)
        var extraIdx = 0

        // Sort binary .rbxl project maps first after or alongside showcase maps in deterministic order
        val orderedFiles = assetFiles.sortedWith(
            compareBy<String>(
                { it !in curated },
                {
                    when (it) {
                        "classic_crossroads.rbxlx" -> 0
                        "neon_ascent_obby.rbxlx" -> 1
                        "midnight_skyline.rbxlx" -> 2
                        else -> 3
                    }
                },
                { it.lowercase() }
            )
        )

        for (fileName in orderedFiles) {
            val assetPath = "places/$fileName"
            val sizeBytes = runCatching {
                context.assets.openFd(assetPath).use { it.length }
            }.getOrElse {
                runCatching { context.assets.open(assetPath).use { it.available().toLong() } }.getOrDefault(0L)
            }

            val known = curated[fileName]
            if (known != null) {
                discovered.add(known.copy(fileSizeBytes = sizeBytes))
            } else {
                val ext = fileName.substringAfterLast('.', "rbxl").uppercase()
                val rawTitle = fileName.substringBeforeLast('.').ifBlank { fileName }
                val slug = rawTitle.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifBlank { "place_$extraIdx" }
                val accent = extraAccents[extraIdx % extraAccents.size]
                extraIdx++
                discovered.add(
                    PlaceCatalogItem(
                        id = "bundled_$slug",
                        title = rawTitle,
                        subtitle = "Bundled $ext project file ($fileName)",
                        format = ext,
                        isBundled = true,
                        assetPath = assetPath,
                        fileSizeBytes = sizeBytes,
                        partCount = 0,
                        scriptCount = 0,
                        accentHex = accent
                    )
                )
            }
        }
        return discovered
    }

    suspend fun inspectBundledCatalogStats(): List<PlaceCatalogItem> = withContext(Dispatchers.IO) {
        bundledPlaces.map { item ->
            if (item.partCount > 0 || item.assetPath == null) return@map item
            runCatching {
                val sizeBytes = if (item.fileSizeBytes > 0L) {
                    item.fileSizeBytes
                } else {
                    context.assets.open(item.assetPath).use { it.readBytes().size.toLong() }
                }
                val parsed = parseMutex.withLock {
                    context.assets.open(item.assetPath).use { stream ->
                        RbxPlaceLoader.load(item.id, item.title, stream)
                    }
                }
                item.copy(
                    format = parsed.format,
                    fileSizeBytes = sizeBytes,
                    partCount = parsed.allParts.size,
                    scriptCount = parsed.scripts.size,
                    subtitle = "Bundled ${parsed.format} • ${parsed.allParts.size} parts, ${parsed.scripts.size} scripts"
                )
            }.getOrDefault(item)
        }
    }

    val importedPlacesFlow: Flow<List<PlaceCatalogItem>> = context.bloxDataStore.data.map { prefs ->
        parseImportedJson(prefs[KEY_IMPORTED_JSON])
    }

    suspend fun importPlaceFromUri(uri: Uri): Result<PlaceCatalogItem> = withContext(Dispatchers.IO) {
        runCatching {
            val rawName = queryDisplayName(uri) ?: "ImportedPlace.rbxl"
            val ext = rawName.substringAfterLast('.', "").lowercase()
            if (ext != "rbxl" && ext != "rbxlx") {
                // Still attempt to parse by inspecting magic header!
            }
            val cleanTitle = rawName.substringBeforeLast('.').ifBlank { "Imported Place" }
            val id = "imp_${UUID.randomUUID().toString().take(8)}"
            val targetName = "$id.${if (ext == "rbxlx") "rbxlx" else "rbxl"}"
            val destFile = File(placesDir, targetName)

            context.contentResolver.openInputStream(uri)?.use { input ->
                destFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            } ?: throw IllegalStateException("Could not open selected file.")

            // Parse immediately to verify validity & extract part/script counts
            val parsed = destFile.inputStream().use { stream ->
                RbxPlaceLoader.load(id, cleanTitle, stream)
            }

            val item = PlaceCatalogItem(
                id = id,
                title = cleanTitle,
                subtitle = "Imported ${parsed.format} • ${parsed.allParts.size} parts, ${parsed.scripts.size} scripts",
                format = parsed.format,
                isBundled = false,
                localFileName = targetName,
                fileSizeBytes = destFile.length(),
                partCount = parsed.allParts.size,
                scriptCount = parsed.scripts.size,
                accentHex = if (parsed.format == "RBXL") 0xFF38BDF8 else 0xFF2D7FF9
            )

            saveImportedList { current -> listOf(item) + current }
            item
        }
    }

    suspend fun deleteImportedPlace(item: PlaceCatalogItem) = withContext(Dispatchers.IO) {
        item.localFileName?.let { File(placesDir, it).delete() }
        saveImportedList { current -> current.filterNot { it.id == item.id } }
    }

    suspend fun loadPlace(item: PlaceCatalogItem): Result<RbxPlace> = withContext(Dispatchers.IO) {
        runCatching {
            parseMutex.withLock {
                if (item.isBundled && item.assetPath != null) {
                    context.assets.open(item.assetPath).use { stream ->
                        RbxPlaceLoader.load(item.id, item.title, stream)
                    }
                } else if (item.localFileName != null) {
                    val f = File(placesDir, item.localFileName)
                    f.inputStream().use { stream ->
                        RbxPlaceLoader.load(item.id, item.title, stream)
                    }
                } else {
                    throw IllegalArgumentException("Missing file source for ${item.title}")
                }
            }
        }
    }

    private suspend fun saveImportedList(transform: (List<PlaceCatalogItem>) -> List<PlaceCatalogItem>) {
        val current = parseImportedJson(context.bloxDataStore.data.first()[KEY_IMPORTED_JSON])
        val next = transform(current)
        val arr = JSONArray()
        for (item in next) {
            arr.put(JSONObject().apply {
                put("id", item.id)
                put("title", item.title)
                put("subtitle", item.subtitle)
                put("format", item.format)
                put("localFileName", item.localFileName)
                put("fileSizeBytes", item.fileSizeBytes)
                put("partCount", item.partCount)
                put("scriptCount", item.scriptCount)
                put("accentHex", item.accentHex)
            })
        }
        context.bloxDataStore.edit { prefs ->
            prefs[KEY_IMPORTED_JSON] = arr.toString()
        }
    }

    private fun parseImportedJson(raw: String?): List<PlaceCatalogItem> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val obj = arr.getJSONObject(i)
                val fname = obj.optString("localFileName")
                if (fname.isBlank() || !File(placesDir, fname).exists()) return@mapNotNull null
                PlaceCatalogItem(
                    id = obj.getString("id"),
                    title = obj.getString("title"),
                    subtitle = obj.optString("subtitle"),
                    format = obj.optString("format", "RBXL"),
                    isBundled = false,
                    localFileName = fname,
                    fileSizeBytes = obj.optLong("fileSizeBytes", 0L),
                    partCount = obj.optInt("partCount", 0),
                    scriptCount = obj.optInt("scriptCount", 0),
                    accentHex = obj.optLong("accentHex", 0xFF38BDF8)
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun queryDisplayName(uri: Uri): String? {
        if (uri.scheme == "content") {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return cursor.getString(idx)
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }
}
