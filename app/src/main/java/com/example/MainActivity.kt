package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.rbx.ui.BloxViewModel
import com.example.rbx.ui.EnginePlayerScreen
import com.example.rbx.ui.LibraryScreen
import com.example.ui.theme.BloxForgeTheme

private const val ROUTE_LIBRARY = "library"
private const val ROUTE_PLAYER = "player"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val vm: BloxViewModel = viewModel()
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
                            onClearAssetCache = vm::clearAssetCache,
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
}
