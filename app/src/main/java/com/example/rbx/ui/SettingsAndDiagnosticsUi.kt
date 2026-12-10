package com.example.rbx.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.rbx.data.EngineSettings
import com.example.rbx.engine.GraphicsQuality
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CoralDanger
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.ElectricCobalt
import com.example.ui.theme.EmeraldPlay

internal fun copyTextToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

internal fun shareDiagnosticsText(context: Context, subject: String, text: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_TEXT, text)
    }
    val chooser = Intent.createChooser(send, subject)
    runCatching { context.startActivity(chooser) }
}

@Composable
fun CrashReportCard(
    crashText: String,
    onDeleteCrashLogs: () -> Unit
) {
    val context = LocalContext.current
    val previewLine = remember(crashText) {
        crashText.lineSequence()
            .dropWhile { !it.startsWith("--- Stack Trace ---") }
            .drop(1)
            .firstOrNull { it.isNotBlank() }
            ?: crashText.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
    }

    Surface(
        color = CoralDanger.copy(alpha = 0.14f),
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, CoralDanger.copy(alpha = 0.65f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("crash_report_card")
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.BugReport,
                    contentDescription = "Crash detected",
                    tint = CoralDanger
                )
                Text(
                    text = "App crashed last session",
                    style = MaterialTheme.typography.titleMedium,
                    color = CoralDanger,
                    fontWeight = FontWeight.Bold
                )
            }
            if (previewLine.isNotBlank()) {
                Text(
                    text = previewLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedButton(
                    onClick = { copyTextToClipboard(context, "BloxForge Crash Log", crashText) },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("crash_copy_button")
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Copy")
                }
                OutlinedButton(
                    onClick = { shareDiagnosticsText(context, "BloxForge Crash Report", crashText) },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("crash_share_button")
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Share")
                }
                OutlinedButton(
                    onClick = onDeleteCrashLogs,
                    border = BorderStroke(1.dp, CoralDanger.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("crash_delete_button")
                ) {
                    Text("Delete", color = CoralDanger)
                }
            }
        }
    }
}

@Composable
fun EngineSettingsSheetContent(
    uiState: LibraryUiState,
    settings: EngineSettings,
    onImportLocalAsset: () -> Unit,
    onImportAssetsZipUri: (android.net.Uri) -> Unit,
    onCancelZipImport: () -> Unit,
    onExportStoredAssetsZipUri: (android.net.Uri) -> Unit,
    onClearAssetCache: () -> Unit,
    onDeleteDownloadedAssets: () -> Unit,
    onImportContentZipUri: (android.net.Uri) -> Unit,
    onCancelContentImport: () -> Unit,
    onRemoveContentZip: () -> Unit,
    onSaveCredentials: (apiKey: String, cookie: String) -> Unit,
    onTestConnection: (apiKey: String, cookie: String) -> Unit,
    onSelectQuality: (GraphicsQuality) -> Unit,
    onUpdateSettings: ((EngineSettings) -> EngineSettings) -> Unit,
    onShareDiagnostics: () -> Unit,
    onClose: () -> Unit
) {
    val openAssetsZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) onImportAssetsZipUri(uri) }

    val exportAssetsZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri -> if (uri != null) onExportStoredAssetsZipUri(uri) }

    val openContentZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) onImportContentZipUri(uri) }

    var apiKeyText by remember(settings.openCloudApiKey) { mutableStateOf(settings.openCloudApiKey) }
    var showApiKey by remember { mutableStateOf(false) }
    var cookieText by remember(settings.robloxCookie) { mutableStateOf(settings.robloxCookie) }
    var showCookie by remember { mutableStateOf(false) }
    var showAdvancedCookie by remember { mutableStateOf(false) }
    var showDeleteConfirmDialog by remember { mutableStateOf(false) }

    val selectedQuality = GraphicsQuality.entries.firstOrNull {
        it.name.equals(settings.graphicsQualityName, ignoreCase = true)
    } ?: GraphicsQuality.MEDIUM

    val storedMb = uiState.storedAssetBytes / (1024f * 1024f)

    if (showDeleteConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirmDialog = false },
            title = { Text("Delete Downloaded Assets?") },
            text = {
                Text(
                    String.format(
                        "This permanently deletes %d downloaded files (%.1f MB) from the asset store. User local overrides and places are kept.",
                        uiState.cachedAssetCount,
                        storedMb
                    )
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteConfirmDialog = false
                        onDeleteDownloadedAssets()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CoralDanger, contentColor = Color.White),
                    modifier = Modifier.testTag("confirm_delete_assets_button")
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirmDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .navigationBarsPadding()
    ) {
        Text("Engine Graphics & Assets", style = MaterialTheme.typography.headlineMedium)

        // Graphics Quality Tier
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Graphics Quality Tier", style = MaterialTheme.typography.titleMedium)
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                GraphicsQuality.entries.forEach { q ->
                    FilterChip(
                        selected = selectedQuality == q,
                        onClick = { onSelectQuality(q) },
                        label = { Text(q.label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ElectricCobalt.copy(alpha = 0.24f),
                            selectedLabelColor = CyanAccent
                        ),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("quality_chip_${q.name.lowercase()}")
                    )
                }
            }
        }

        SettingSwitchRow(
            title = "Real-Time Sun Shadows",
            subtitle = "PCF directional shadow map pass (costly on low-end GPUs)",
            checked = settings.shadowsEnabled,
            onCheckedChange = { v -> onUpdateSettings { it.copy(shadowsEnabled = v) } }
        )

        SettingSwitchRow(
            title = "Classic Plastic Studs",
            subtitle = "Render procedural stud & inlet patterns",
            checked = settings.studsEnabled,
            onCheckedChange = { v -> onUpdateSettings { it.copy(studsEnabled = v) } }
        )

        SettingSwitchRow(
            title = "Studio Dark Theme",
            subtitle = "Obsidian interface optimized for 3D viewports",
            checked = settings.darkTheme,
            onCheckedChange = { v -> onUpdateSettings { it.copy(darkTheme = v) } }
        )

        Column {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Default Field of View", style = MaterialTheme.typography.titleMedium)
                Text("${settings.fovDeg.toInt()}°", style = MaterialTheme.typography.labelMedium, color = CyanAccent)
            }
            Slider(
                value = settings.fovDeg,
                onValueChange = { v -> onUpdateSettings { it.copy(fovDeg = v) } },
                valueRange = 50f..100f
            )
        }

        Column {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Camera Sensitivity", style = MaterialTheme.typography.titleMedium)
                Text(String.format("%.1fx", settings.cameraSensitivity), style = MaterialTheme.typography.labelMedium, color = CyanAccent)
            }
            Slider(
                value = settings.cameraSensitivity,
                onValueChange = { v -> onUpdateSettings { it.copy(cameraSensitivity = v) } },
                valueRange = 0.5f..2.2f
            )
        }

        // Part A: Roblox Credentials (Open Cloud API Key + Advanced Cookie + Test Connection)
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Default.Key, contentDescription = null, tint = CyanAccent, modifier = Modifier.size(18.dp))
                        Text("Roblox Credentials", style = MaterialTheme.typography.titleMedium)
                    }
                    val keySet = settings.openCloudApiKey.isNotBlank()
                    Surface(
                        color = if (keySet) EmeraldPlay.copy(alpha = 0.18f) else AmberWarn.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Text(
                            text = if (keySet) "API Key Set" else if (settings.robloxCookie.isNotBlank()) "Cookie Set" else "Not set",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (keySet) EmeraldPlay else AmberWarn,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }

                Text(
                    text = "Paste a Roblox Open Cloud API Key (Asset Delivery read permission) to download external meshes, textures, and audio.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = apiKeyText,
                    onValueChange = { apiKeyText = it },
                    label = { Text("Open Cloud API Key") },
                    singleLine = true,
                    visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(
                            onClick = { showApiKey = !showApiKey },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = if (showApiKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = if (showApiKey) "Hide API key" else "Show API key"
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("api_key_input")
                )

                // Collapsible Advanced .ROBLOSECURITY section
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showAdvancedCookie = !showAdvancedCookie }
                        .padding(vertical = 4.dp)
                        .testTag("toggle_advanced_cookie")
                ) {
                    Text(
                        text = "Advanced: .ROBLOSECURITY Cookie (${if (settings.robloxCookie.isNotBlank()) "Set" else "Not set"})",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Icon(
                        imageVector = if (showAdvancedCookie) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = "Toggle cookie options"
                    )
                }

                AnimatedVisibility(visible = showAdvancedCookie) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Warning: Cookies grant full account access. Prefer an Open Cloud API Key or a throwaway alt account if legacy private assets are needed.",
                            style = MaterialTheme.typography.labelSmall,
                            color = AmberWarn
                        )
                        OutlinedTextField(
                            value = cookieText,
                            onValueChange = { cookieText = it },
                            label = { Text(".ROBLOSECURITY Cookie") },
                            singleLine = true,
                            visualTransformation = if (showCookie) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(
                                    onClick = { showCookie = !showCookie },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = if (showCookie) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                        contentDescription = if (showCookie) "Hide cookie" else "Show cookie"
                                    )
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("cookie_input")
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Button(
                        onClick = { onSaveCredentials(apiKeyText, cookieText) },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("save_credentials_button")
                    ) {
                        Text("Save")
                    }
                    OutlinedButton(
                        onClick = { onTestConnection(apiKeyText, cookieText) },
                        enabled = !uiState.connectionTestRunning,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("test_connection_button")
                    ) {
                        if (uiState.connectionTestRunning) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(6.dp))
                        }
                        Text("Test Connection")
                    }
                }

                if (settings.hasCredentials() || apiKeyText.isNotBlank() || cookieText.isNotBlank()) {
                    TextButton(
                        onClick = {
                            apiKeyText = ""
                            cookieText = ""
                            onSaveCredentials("", "")
                        },
                        modifier = Modifier.testTag("clear_credentials_button")
                    ) {
                        Text("Clear saved credentials", color = CoralDanger)
                    }
                }

                uiState.connectionTestResult?.let { res ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = if (res.ok) Icons.Default.CheckCircle else Icons.Default.WarningAmber,
                            contentDescription = null,
                            tint = if (res.ok) EmeraldPlay else CoralDanger,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = res.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (res.ok) EmeraldPlay else CoralDanger,
                            modifier = Modifier.testTag("connection_test_result")
                        )
                    }
                }

                SettingSwitchRow(
                    title = "Auto-download on launch",
                    subtitle = "Fetch missing remote assets when opening a place",
                    checked = settings.effectiveAutoDownload(),
                    onCheckedChange = { v -> onUpdateSettings { it.copy(autoDownloadOnLaunch = v) } }
                )

                SettingSwitchRow(
                    title = "Wi-Fi only downloads",
                    subtitle = "Prevent cellular data usage for asset & bulk downloads",
                    checked = settings.wifiOnlyDownloads,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(wifiOnlyDownloads = v) } }
                )
            }
        }

        // Part B: Permanent Asset Store & Bulk ZIP Import/Export
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(12.dp)
            ) {
                Text("Permanent Asset Store", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = String.format(
                        "Stored: %d files (%.1f MB) • Local overrides: %d files",
                        uiState.cachedAssetCount,
                        storedMb,
                        uiState.localAssetCount
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("store_stats_label")
                )

                if (uiState.zipImportProgress.active) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(uiState.zipImportProgress.label, style = MaterialTheme.typography.labelSmall)
                        TextButton(onClick = onCancelZipImport) {
                            Text("Cancel")
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = onImportLocalAsset,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                    ) {
                        Text("Import .mesh/.png", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = { openAssetsZipLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "*/*")) },
                        enabled = !uiState.zipImportProgress.active,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("import_assets_zip_button")
                    ) {
                        Icon(Icons.Default.FolderZip, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Import ZIP", maxLines = 1)
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { exportAssetsZipLauncher.launch("bloxforge_assets.zip") },
                        enabled = uiState.cachedAssetCount > 0,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("export_assets_zip_button")
                    ) {
                        Text("Export ZIP", maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onClearAssetCache,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("clear_asset_cache_button")
                    ) {
                        Text("Clear Cache", color = AmberWarn, maxLines = 1)
                    }
                }

                OutlinedButton(
                    onClick = { showDeleteConfirmDialog = true },
                    enabled = uiState.cachedAssetCount > 0,
                    border = BorderStroke(1.dp, CoralDanger.copy(alpha = 0.65f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("delete_downloaded_assets_button")
                ) {
                    Icon(Icons.Default.DeleteForever, contentDescription = null, tint = CoralDanger, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Delete Downloaded Assets", color = CoralDanger)
                }
            }
        }

        // Task 3: Roblox Content (rbxasset://) Archive Import
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(12.dp)
            ) {
                Text("Roblox Content (rbxasset://)", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = uiState.contentStatus.formatLabel(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (uiState.contentStatus.imported) EmeraldPlay else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("content_status_label")
                )

                if (uiState.contentImportProgress.active) {
                    val prog = uiState.contentImportProgress
                    if (prog.total > 0L) {
                        LinearProgressIndicator(
                            progress = { (prog.processed.toFloat() / prog.total.toFloat()).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(prog.label, style = MaterialTheme.typography.labelSmall)
                        TextButton(onClick = onCancelContentImport) {
                            Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Cancel")
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { openContentZipLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "*/*")) },
                        enabled = !uiState.contentImportProgress.active,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("import_content_zip_button")
                    ) {
                        Text("Import content.zip", maxLines = 1)
                    }
                    if (uiState.contentStatus.imported && uiState.contentStatus.sourceLabel == "ZIP") {
                        OutlinedButton(
                            onClick = onRemoveContentZip,
                            border = BorderStroke(1.dp, CoralDanger.copy(alpha = 0.6f)),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("remove_content_zip_button")
                        ) {
                            Text("Remove", color = CoralDanger)
                        }
                    }
                }
            }
        }

        OutlinedButton(
            onClick = onShareDiagnostics,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("settings_share_diagnostics_button")
        ) {
            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Share Diagnostics")
        }

        Button(
            onClick = onClose,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            Text("Done")
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
