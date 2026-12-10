package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.rbx.engine.CrashLogger
import com.example.rbx.ui.BloxViewModel
import com.example.rbx.ui.EnginePlayerScreen
import com.example.rbx.ui.LibraryScreen
import com.example.ui.theme.BloxForgeTheme

private const val ROUTE_LIBRARY = "library"
private const val ROUTE_PLAYER = "player"

class MainActivity : ComponentActivity() {
    private var appViewModel: BloxViewModel? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        CrashLogger.install(this)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val vm = ViewModelProvider(this)[BloxViewModel::class.java]
            appViewModel = vm
            val settings by vm.settings.collectAsStateWithLifecycle()
            val libraryState by vm.libraryState.collectAsStateWithLifecycle()
            val activeController by vm.activeController.collectAsStateWithLifecycle()
            val navController = rememberNavController()

            BloxForgeTheme(darkTheme = settings.darkTheme) {
                NavHost(
                    navController = navController,
                    startDestination = ROUTE_LIBRARY,
                    enterTransition = { EnterTransition.None },
                    exitTransition = { ExitTransition.None },
                    popEnterTransition = { EnterTransition.None },
                    popExitTransition = { ExitTransition.None }
                ) {
                    composable(ROUTE_LIBRARY) {
                        LibraryScreen(
                            uiState = libraryState,
                            settings = settings,
                            onFilterChange = vm::setFilter,
                            onSearchChange = vm::setSearchQuery,
                            onImportUri = vm::importPlace,
                            onImportAssetUri = vm::importLocalAsset,
                            onImportAssetsZipUri = vm::importAssetsZip,
                            onCancelZipImport = vm::cancelZipImport,
                            onExportStoredAssetsZipUri = vm::exportStoredAssetsZip,
                            onClearAssetCache = vm::clearAssetCache,
                            onDeleteDownloadedAssets = vm::deleteDownloadedAssets,
                            onImportContentZipUri = vm::importContentZip,
                            onCancelContentImport = vm::cancelContentImport,
                            onRemoveContentZip = vm::removeContentZip,
                            onDownloadMissing = vm::downloadMissingForPlace,
                            onCancelBulkDownload = vm::cancelBulkDownload,
                            onSaveCredentials = vm::saveCredentials,
                            onTestConnection = vm::testConnection,
                            onSelectQuality = vm::setGraphicsQualityTier,
                            onDeleteCrashLogs = vm::deleteCrashLogs,
                            onBuildDiagnosticsReport = vm::buildDiagnosticsReport,
                            onDeletePlace = vm::deletePlace,
                            onPlayPlace = { item, mode ->
                                vm.launchPlace(item, mode) {
                                    navController.navigate(ROUTE_PLAYER) {
                                        launchSingleTop = true
                                    }
                                }
                            },
                            onUpdateSettings = vm::updateSettings,
                            onClearBanner = vm::clearBanner
                        )
                    }
                    composable(ROUTE_PLAYER) {
                        val ctrl = activeController
                        if (ctrl != null) {
                            EnginePlayerScreen(
                                controller = ctrl,
                                cameraSensitivity = settings.cameraSensitivity,
                                onExit = {
                                    vm.exitPlace()
                                    navController.popBackStack()
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        appViewModel?.pauseDownloadsForBackground()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        appViewModel?.onTrimMemory(level)
    }
}
