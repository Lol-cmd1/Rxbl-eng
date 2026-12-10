package com.example.rbx.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.rbx.data.EngineSettings
import com.example.rbx.data.PlaceCatalogItem
import com.example.rbx.engine.AssetMissSummary
import com.example.rbx.engine.BulkDownloadProgress
import com.example.rbx.engine.CameraMode
import com.example.rbx.engine.GraphicsQuality
import com.example.rbx.engine.PlaceAssetInventory
import com.example.rbx.engine.RbxAssetManager
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CoralDanger
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.ElectricCobalt
import com.example.ui.theme.EmeraldPlay
import com.example.ui.theme.StudioBorder

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    uiState: LibraryUiState,
    settings: EngineSettings,
    onFilterChange: (LibraryFilter) -> Unit,
    onSearchChange: (String) -> Unit,
    onImportUri: (Uri) -> Unit,
    onImportAssetUri: (Uri) -> Unit,
    onImportAssetsZipUri: (Uri) -> Unit,
    onCancelZipImport: () -> Unit,
    onExportStoredAssetsZipUri: (Uri) -> Unit,
    onClearAssetCache: () -> Unit,
    onDeleteDownloadedAssets: () -> Unit,
    onImportContentZipUri: (Uri) -> Unit,
    onCancelContentImport: () -> Unit,
    onRemoveContentZip: () -> Unit,
    onDownloadMissing: (PlaceCatalogItem) -> Unit,
    onCancelBulkDownload: () -> Unit,
    onSaveCredentials: (String, String) -> Unit,
    onTestConnection: (String, String) -> Unit,
    onSelectQuality: (GraphicsQuality) -> Unit,
    onDeleteCrashLogs: () -> Unit,
    onBuildDiagnosticsReport: () -> String,
    onDeletePlace: (PlaceCatalogItem) -> Unit,
    onPlayPlace: (PlaceCatalogItem, CameraMode) -> Unit,
    onUpdateSettings: ((EngineSettings) -> EngineSettings) -> Unit,
    onClearBanner: () -> Unit
) {
    val context = LocalContext.current
    var showSettingsSheet by remember { mutableStateOf(false) }

    val openDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onImportUri(uri)
    }

    val openAssetLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onImportAssetUri(uri)
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = MaterialTheme.colorScheme.background
    ) { padding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            val columns = when {
                maxWidth >= 900.dp -> 3
                maxWidth >= 600.dp -> 2
                else -> 1
            }

            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                contentPadding = PaddingValues(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
            ) {
                item(span = { GridItemSpan(columns) }) {
                    HeroHeader(
                        onImportClick = {
                            openDocLauncher.launch(arrayOf("*/*"))
                        },
                        onImportAssetClick = {
                            openAssetLauncher.launch(arrayOf("*/*"))
                        },
                        onShareDiagnostics = {
                            shareDiagnosticsText(
                                context,
                                "BloxForge Diagnostics",
                                onBuildDiagnosticsReport()
                            )
                        },
                        onSettingsClick = { showSettingsSheet = true }
                    )
                }

                item(span = { GridItemSpan(columns) }) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        uiState.latestCrashText?.let { crashText ->
                            CrashReportCard(
                                crashText = crashText,
                                onDeleteCrashLogs = onDeleteCrashLogs
                            )
                        }

                        AnimatedVisibility(visible = uiState.statusMessage != null || uiState.errorMessage != null) {
                            val isErr = uiState.errorMessage != null
                            val msg = uiState.errorMessage ?: uiState.statusMessage ?: ""
                            Surface(
                                color = if (isErr) CoralDanger.copy(alpha = 0.16f) else EmeraldPlay.copy(alpha = 0.15f),
                                shape = MaterialTheme.shapes.medium,
                                border = BorderStroke(
                                    1.dp,
                                    if (isErr) CoralDanger.copy(alpha = 0.6f) else EmeraldPlay.copy(alpha = 0.6f)
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onClearBanner() }
                            ) {
                                Text(
                                    text = msg,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (isErr) CoralDanger else EmeraldPlay,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }

                        if (uiState.isLoadingPlace) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(MaterialTheme.shapes.medium)
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .padding(12.dp)
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.5.dp,
                                    color = ElectricCobalt
                                )
                                Text(
                                    text = "Parsing DataModel & building 3D scene...",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        }

                        OutlinedTextField(
                            value = uiState.searchQuery,
                            onValueChange = onSearchChange,
                            placeholder = { Text("Search .rbxl / .rbxlx places...") },
                            leadingIcon = {
                                Icon(Icons.Default.Search, contentDescription = "Search places")
                            },
                            singleLine = true,
                            shape = MaterialTheme.shapes.medium,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = MaterialTheme.colorScheme.surface,
                                unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                                focusedBorderColor = ElectricCobalt,
                                unfocusedBorderColor = MaterialTheme.colorScheme.outline
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("search_places_input")
                        )

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            FilterChipItem(
                                label = "All Places",
                                selected = uiState.filter == LibraryFilter.ALL,
                                testTag = "filter_all",
                                onClick = { onFilterChange(LibraryFilter.ALL) }
                            )
                            FilterChipItem(
                                label = "Showcase",
                                selected = uiState.filter == LibraryFilter.BUNDLED,
                                testTag = "filter_bundled",
                                onClick = { onFilterChange(LibraryFilter.BUNDLED) }
                            )
                            FilterChipItem(
                                label = "Imported",
                                selected = uiState.filter == LibraryFilter.IMPORTED,
                                testTag = "filter_imported",
                                onClick = { onFilterChange(LibraryFilter.IMPORTED) }
                            )
                        }
                    }
                }

                if (uiState.places.isEmpty()) {
                    item(span = { GridItemSpan(columns) }) {
                        EmptyPlacesCard(
                            onImportClick = { openDocLauncher.launch(arrayOf("*/*")) }
                        )
                    }
                } else {
                    items(uiState.places, key = { it.id }) { item ->
                        Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                            PlaceCatalogCard(
                                item = item,
                                inventory = uiState.placeInventories[item.id],
                                bulkDownload = uiState.bulkDownload,
                                downloadSummary = uiState.placeDownloadSummaries[item.id],
                                hasCredentials = settings.hasCredentials(),
                                onDownloadMissing = { onDownloadMissing(item) },
                                onCancelDownload = onCancelBulkDownload,
                                onOpenSettings = { showSettingsSheet = true },
                                onPlay = { onPlayPlace(item, CameraMode.PLAY_THIRD_PERSON) },
                                onInspect = { onPlayPlace(item, CameraMode.STUDIO_FREE_CAM) },
                                onDelete = { onDeletePlace(item) }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showSettingsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSettingsSheet = false },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            EngineSettingsSheetContent(
                uiState = uiState,
                settings = settings,
                onImportLocalAsset = { openAssetLauncher.launch(arrayOf("*/*")) },
                onImportAssetsZipUri = onImportAssetsZipUri,
                onCancelZipImport = onCancelZipImport,
                onExportStoredAssetsZipUri = onExportStoredAssetsZipUri,
                onClearAssetCache = onClearAssetCache,
                onDeleteDownloadedAssets = onDeleteDownloadedAssets,
                onImportContentZipUri = onImportContentZipUri,
                onCancelContentImport = onCancelContentImport,
                onRemoveContentZip = onRemoveContentZip,
                onSaveCredentials = onSaveCredentials,
                onTestConnection = onTestConnection,
                onSelectQuality = onSelectQuality,
                onUpdateSettings = onUpdateSettings,
                onShareDiagnostics = {
                    shareDiagnosticsText(
                        context,
                        "BloxForge Diagnostics",
                        onBuildDiagnosticsReport()
                    )
                },
                onClose = { showSettingsSheet = false }
            )
        }
    }
}

@Composable
private fun HeroHeader(
    onImportClick: () -> Unit,
    onImportAssetClick: () -> Unit,
    onShareDiagnostics: () -> Unit,
    onSettingsClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(280.dp)
    ) {
        Image(
            painter = painterResource(id = R.drawable.img_engine_hero),
            contentDescription = "BloxForge 3D Engine Viewport",
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(0xAA0B0F17),
                            Color(0x880B0F17),
                            Color(0xFF0B0F17)
                        )
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = Color(0xCC121824),
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, StudioBorder)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(EmeraldPlay)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "OPENGLES 3.0 • CUSTOM RBXL ENGINE",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFE2E8F0)
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    IconButton(
                        onClick = onShareDiagnostics,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(Color(0xCC121824))
                            .testTag("share_diagnostics_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = "Share Diagnostics",
                            tint = Color.White
                        )
                    }

                    IconButton(
                        onClick = onSettingsClick,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(Color(0xCC121824))
                            .testTag("engine_settings_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = "Engine settings",
                            tint = Color.White
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    RobloxTiltMenuIcon(tint = Color.White)
                    Text(
                        text = "BloxForge",
                        style = MaterialTheme.typography.displayLarge,
                        color = Color.White
                    )
                }
                Text(
                    text = "Run ZSTD/LZ4 .rbxl & .rbxlx Roblox worlds locally with FileMesh, CSG Unions, real sun shadows, and Luau scripts.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFFCBD5E1),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = onImportClick,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ElectricCobalt,
                            contentColor = Color.White
                        ),
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("import_rbxl_button")
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Import .rbxl / .rbxlx", style = MaterialTheme.typography.labelLarge)
                    }
                    OutlinedButton(
                        onClick = onImportAssetClick,
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.4f)),
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("import_local_asset_button")
                    ) {
                        Text("Local Asset", style = MaterialTheme.typography.labelLarge, color = Color.White)
                    }
                }
            }
        }
    }
}

@Composable
private fun FilterChipItem(
    label: String,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, style = MaterialTheme.typography.labelLarge) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = ElectricCobalt.copy(alpha = 0.22f),
            selectedLabelColor = CyanAccent
        ),
        modifier = Modifier
            .height(48.dp)
            .testTag(testTag)
    )
}

@Composable
private fun PlaceCatalogCard(
    item: PlaceCatalogItem,
    inventory: PlaceAssetInventory?,
    bulkDownload: BulkDownloadProgress,
    downloadSummary: AssetMissSummary?,
    hasCredentials: Boolean,
    onDownloadMissing: () -> Unit,
    onCancelDownload: () -> Unit,
    onOpenSettings: () -> Unit,
    onPlay: () -> Unit,
    onInspect: () -> Unit,
    onDelete: () -> Unit
) {
    val context = LocalContext.current
    val accent = Color(item.accentHex)
    val isDownloadingThis = bulkDownload.active && bulkDownload.placeId == item.id

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("place_card_${item.id}")
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(MaterialTheme.shapes.medium)
                            .background(accent.copy(alpha = 0.16f))
                            .border(1.dp, accent.copy(alpha = 0.45f), MaterialTheme.shapes.medium)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ViewInAr,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = item.title,
                                style = MaterialTheme.typography.titleLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            Surface(
                                color = accent.copy(alpha = 0.18f),
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = item.format,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = accent,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = item.subtitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (!item.isBundled) {
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("delete_place_${item.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteOutline,
                            contentDescription = "Delete imported place",
                            tint = CoralDanger
                        )
                    }
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StatChip(Icons.Default.Layers, "${item.partCount} Parts")
                StatChip(Icons.Default.Code, "${item.scriptCount} Scripts")
                if (item.fileSizeBytes > 0) {
                    val kb = (item.fileSizeBytes / 1024).coerceAtLeast(1)
                    StatChip(Icons.Default.Tune, "${kb} KB")
                } else {
                    StatChip(Icons.Default.Tune, "Built-in")
                }
            }

            // Part C: Place asset inventory + download missing + failure breakdown
            if (inventory != null) {
                if (inventory.needed == 0) {
                    Text(
                        text = "Assets: Built-in / procedural (0 external)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Assets: ${inventory.needed} needed • ${inventory.stored} stored • ${inventory.missing} missing",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (inventory.missing == 0) EmeraldPlay else CyanAccent,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("asset_inventory_${item.id}")
                        )
                        if (inventory.missing > 0 && !isDownloadingThis) {
                            OutlinedButton(
                                onClick = onDownloadMissing,
                                modifier = Modifier
                                    .height(40.dp)
                                    .testTag("download_missing_${item.id}")
                            ) {
                                Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Download missing", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }

                    if (!hasCredentials && inventory.missing > 0) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenSettings() }
                        ) {
                            Icon(
                                imageVector = Icons.Default.WarningAmber,
                                contentDescription = "Credentials required",
                                tint = AmberWarn,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = RbxAssetManager.NO_CREDS_BANNER,
                                style = MaterialTheme.typography.labelSmall,
                                color = AmberWarn
                            )
                        }
                    }
                }
            }

            if (isDownloadingThis) {
                val frac = if (bulkDownload.total > 0) {
                    (bulkDownload.done.toFloat() / bulkDownload.total.toFloat()).coerceIn(0f, 1f)
                } else 0f
                LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Downloading ${bulkDownload.done}/${bulkDownload.total} • ${bulkDownload.succeeded} ok • ${bulkDownload.failed} failed",
                        style = MaterialTheme.typography.labelSmall,
                        color = CyanAccent
                    )
                    TextButton(
                        onClick = onCancelDownload,
                        modifier = Modifier.testTag("cancel_download_${item.id}")
                    ) {
                        Text("Cancel")
                    }
                }
            } else if (bulkDownload.placeId == item.id && !bulkDownload.stoppedReason.isNullOrBlank()) {
                Text(
                    text = bulkDownload.stoppedReason,
                    style = MaterialTheme.typography.labelSmall,
                    color = AmberWarn
                )
            }

            if (downloadSummary != null && downloadSummary.failed > 0) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = downloadSummary.formatSummaryLine(),
                        style = MaterialTheme.typography.labelSmall,
                        color = CoralDanger,
                        modifier = Modifier.weight(1f)
                    )
                    if (downloadSummary.failedIds.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                copyTextToClipboard(
                                    context,
                                    "Failed Roblox Asset IDs",
                                    downloadSummary.failedIds.joinToString("\n")
                                )
                            },
                            modifier = Modifier.testTag("copy_failed_ids_${item.id}")
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Copy failed IDs", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Button(
                    onClick = onPlay,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = EmeraldPlay,
                        contentColor = Color(0xFF042216)
                    ),
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("play_place_${item.id}")
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Play", style = MaterialTheme.typography.labelLarge)
                }

                OutlinedButton(
                    onClick = onInspect,
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, ElectricCobalt.copy(alpha = 0.65f)),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("inspect_place_${item.id}")
                ) {
                    Icon(Icons.Default.ViewInAr, contentDescription = null, tint = ElectricCobalt)
                    Spacer(Modifier.width(6.dp))
                    Text("Studio", style = MaterialTheme.typography.labelLarge, color = ElectricCobalt)
                }
            }
        }
    }
}

@Composable
private fun StatChip(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(14.dp)
        )
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun EmptyPlacesCard(onImportClick: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(28.dp)
        ) {
            Icon(
                imageVector = Icons.Default.ViewInAr,
                contentDescription = null,
                tint = AmberWarn,
                modifier = Modifier.size(44.dp)
            )
            Text("No matching places found", style = MaterialTheme.typography.titleLarge)
            Text(
                text = "Import any personal .rbxl or .rbxlx file from your device storage to run it natively.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(
                onClick = onImportClick,
                modifier = Modifier.height(48.dp)
            ) {
                Text("Choose .rbxl / .rbxlx File")
            }
        }
    }
}
