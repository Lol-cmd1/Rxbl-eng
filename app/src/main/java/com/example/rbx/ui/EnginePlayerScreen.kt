package com.example.rbx.ui

import android.opengl.GLSurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.roundToInt
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.rbx.engine.CameraMode
import com.example.rbx.engine.EngineController
import com.example.rbx.engine.RbxGLRenderer
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CoralDanger
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.ElectricCobalt
import com.example.ui.theme.EmeraldPlay
import com.example.ui.theme.StudioBorder
import kotlin.math.hypot

@Composable
fun EnginePlayerScreen(
    controller: EngineController,
    cameraSensitivity: Float,
    onExit: () -> Unit
) {
    val hudState by controller.hudState.collectAsStateWithLifecycle()

    var showExplorer by remember { mutableStateOf(hudState.cameraMode == CameraMode.STUDIO_FREE_CAM) }
    var showConsole by remember { mutableStateOf(false) }
    var showEnvPopover by remember { mutableStateOf(false) }
    var showChat by remember { mutableStateOf(false) }
    var showLeaderboard by remember { mutableStateOf(hudState.cameraMode == CameraMode.PLAY_THIRD_PERSON) }
    var showEscapeMenu by remember { mutableStateOf(false) }

    val renderer = remember(controller) { RbxGLRenderer(controller) }

    LaunchedEffect(showChat) {
        controller.setChatVisible(showChat)
    }

    LaunchedEffect(showEscapeMenu) {
        controller.setAudioPaused(showEscapeMenu)
    }

    BackHandler {
        when {
            showEscapeMenu -> showEscapeMenu = false
            showEnvPopover -> showEnvPopover = false
            showConsole -> showConsole = false
            showExplorer -> showExplorer = false
            showChat -> showChat = false
            else -> onExit()
        }
    }

    val glSurfaceViewHolder = remember { arrayOfNulls<GLSurfaceView>(1) }
    var viewWidthPx by remember { mutableIntStateOf(0) }
    var viewHeightPx by remember { mutableIntStateOf(0) }
    val renderScale = controller.assetManager.memoryProfile.renderScaleForQuality(hudState.graphicsQuality)
    val surfaceWidthPx = if (viewWidthPx > 0) (viewWidthPx * renderScale).roundToInt().coerceAtLeast(1) else 0
    val surfaceHeightPx = if (viewHeightPx > 0) (viewHeightPx * renderScale).roundToInt().coerceAtLeast(1) else 0

    LaunchedEffect(surfaceWidthPx, surfaceHeightPx) {
        val view = glSurfaceViewHolder[0] ?: return@LaunchedEffect
        if (surfaceWidthPx > 0 && surfaceHeightPx > 0) {
            if (renderScale >= 0.999f) {
                view.holder.setSizeFromLayout()
            } else {
                view.holder.setFixedSize(surfaceWidthPx, surfaceHeightPx)
            }
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner, renderer, controller) {
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            controller.startSimulationLoop()
        }
        val observer = LifecycleEventObserver { _, event ->
            val view = glSurfaceViewHolder[0]
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    view?.onResume()
                    controller.startSimulationLoop()
                }
                Lifecycle.Event.ON_PAUSE -> {
                    controller.stopSimulationLoop()
                    view?.onPause()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            controller.stopSimulationLoop()
            val view = glSurfaceViewHolder[0]
            glSurfaceViewHolder[0] = null
            if (view != null) {
                view.onPause()
                view.queueEvent { renderer.release() }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { sz ->
                viewWidthPx = sz.width
                viewHeightPx = sz.height
            }
            .onPreviewKeyEvent { ev ->
                val kc = composeKeyToRobloxKeyCode(ev.key)
                if (kc != null && (ev.type == KeyEventType.KeyDown || ev.type == KeyEventType.KeyUp)) {
                    controller.fireUserInput(ev.type == KeyEventType.KeyDown, kc, isTouch = false)
                }
                false
            }
    ) {
        // 1. Native OpenGL ES 3.0 Custom Engine Viewport
        AndroidView(
            factory = { ctx ->
                GLSurfaceView(ctx).apply {
                    setEGLContextClientVersion(3)
                    preserveEGLContextOnPause = true
                    setRenderer(renderer)
                    renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                    glSurfaceViewHolder[0] = this
                }
            },
            onRelease = { view ->
                if (glSurfaceViewHolder[0] === view) {
                    glSurfaceViewHolder[0] = null
                }
                view.onPause()
                view.queueEvent { renderer.release() }
            },
            modifier = Modifier
                .fillMaxSize()
                .testTag("gl_engine_viewport")
        )

        // 2. Right-half Camera Orbit, Pinch-to-Zoom & Tap-to-Pick Touch Layer
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(cameraSensitivity, showExplorer, hudState.cameraMode) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val startPos = down.position
                        controller.fireUserInput(true, "Touch", isTouch = true)
                        var movedDist = 0f
                        try {
                            do {
                                val event = awaitPointerEvent()
                                val zoom = event.calculateZoom()
                                val pan = event.calculatePan()
                                if (zoom != 1f) {
                                    controller.zoomCamera(zoom)
                                }
                                if (pan != Offset.Zero) {
                                    movedDist += hypot(pan.x, pan.y)
                                    val sens = 0.0055f * cameraSensitivity
                                    controller.rotateCamera(-pan.x * sens, pan.y * sens)
                                }
                            } while (event.changes.any { it.pressed })
                        } finally {
                            controller.fireUserInput(false, "Touch", isTouch = true)
                        }

                        // Short tap triggers Studio part picking or Play ClickDetector / equipped Tool activation
                        if (movedDist < 14f) {
                            val sx = if (viewWidthPx > 0 && surfaceWidthPx > 0) {
                                startPos.x * (surfaceWidthPx.toFloat() / viewWidthPx.toFloat())
                            } else startPos.x
                            val sy = if (viewHeightPx > 0 && surfaceHeightPx > 0) {
                                startPos.y * (surfaceHeightPx.toFloat() / viewHeightPx.toFloat())
                            } else startPos.y
                            controller.handleViewportTap(
                                sx,
                                sy,
                                isStudioPick = showExplorer || hudState.cameraMode == CameraMode.STUDIO_FREE_CAM
                            )
                        }
                    }
                }
        )

        // 2.5 Live StarterGui / PlayerGui ScreenGuis & Projected 3D BillboardGuis
        ExperienceGuiOverlay(
            hudState = hudState,
            controller = controller,
            assetManager = controller.assetManager
        )

        // 3. Modern Roblox Topbar v2 (Left: Roblox Tilt Menu + Chat + Asset Progress; Right: Leaderboard + Studio Tools)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                // Left CoreGui Pill Cluster
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        color = Color(0xCC111622),
                        shape = RoundedCornerShape(999.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, StudioBorder)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { showEscapeMenu = true },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("roblox_menu_button")
                            ) {
                                RobloxTiltMenuIcon(tint = Color.White)
                            }
                            Box(contentAlignment = Alignment.TopEnd) {
                                IconButton(
                                    onClick = { showChat = !showChat },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("toggle_chat_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ChatBubbleOutline,
                                        contentDescription = "Experience Chat",
                                        tint = if (showChat) CyanAccent else Color.White
                                    )
                                }
                                if (hudState.unreadChatCount > 0 && !showChat) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .padding(top = 6.dp, end = 6.dp)
                                            .size(16.dp)
                                            .clip(CircleShape)
                                            .background(ElectricCobalt)
                                    ) {
                                        Text(
                                            text = "${hudState.unreadChatCount}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = Color.White
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (hudState.assetProgress.active) {
                        Surface(
                            color = Color(0xCC111622),
                            shape = RoundedCornerShape(999.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, StudioBorder)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                    color = CyanAccent
                                )
                                Text(
                                    text = "Assets ${hudState.assetProgress.resolved}/${hudState.assetProgress.total}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White
                                )
                            }
                        }
                    }
                }

                // Right CoreGui & Studio Tool Cluster
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    HudPillIcon(
                        icon = Icons.Default.Group,
                        desc = "Toggle Leaderboard",
                        active = showLeaderboard,
                        testTag = "toggle_leaderboard_button",
                        onClick = { showLeaderboard = !showLeaderboard }
                    )
                    HudPillIcon(
                        icon = if (hudState.cameraMode == CameraMode.PLAY_THIRD_PERSON) Icons.Default.Explore else Icons.Default.Videocam,
                        desc = "Toggle Play / Studio Free-Cam",
                        active = hudState.cameraMode == CameraMode.STUDIO_FREE_CAM,
                        testTag = "toggle_camera_mode_button",
                        onClick = { controller.toggleCameraMode() }
                    )
                    HudPillIcon(
                        icon = Icons.Default.AccountTree,
                        desc = "Explorer & Properties",
                        active = showExplorer,
                        testTag = "toggle_explorer_button",
                        onClick = { showExplorer = !showExplorer }
                    )
                    HudPillIcon(
                        icon = Icons.Default.Terminal,
                        desc = "Developer Console",
                        active = showConsole,
                        testTag = "toggle_console_button",
                        onClick = {
                            val next = !showConsole
                            if (next) controller.refreshDiagnostics()
                            showConsole = next
                        }
                    )
                    if (hudState.cameraMode == CameraMode.STUDIO_FREE_CAM) {
                        HudPillIcon(
                            icon = Icons.Default.Tune,
                            desc = "Environment & Lighting",
                            active = showEnvPopover,
                            testTag = "toggle_env_button",
                            onClick = { showEnvPopover = !showEnvPopover }
                        )
                    }
                }
            }

            // Compact Place Telemetry & Health Strip
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(
                        color = Color(0xAA0E131D),
                        shape = RoundedCornerShape(999.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, StudioBorder.copy(alpha = 0.7f))
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = hudState.placeTitle,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White
                            )
                            val t = hudState.telemetry
                            val frameStr = String.format("%.1fms", t.frameMs)
                            val hitchSuffix = if (t.hitchCount > 0) " • ${t.hitchCount}h" else ""
                            val simErrSuffix = if (hudState.simExceptionCount > 0) " • ${hudState.simExceptionCount}err" else ""
                            Text(
                                text = "${t.fps} FPS ($frameStr)$hitchSuffix$simErrSuffix • ${t.partCount}p",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (hudState.simExceptionCount > 0 || t.frameMs > 33.3f) CoralDanger else if (t.hitchCount > 0) AmberWarn else CyanAccent
                            )
                            if (hudState.cameraMode == CameraMode.PLAY_THIRD_PERSON) {
                                LinearProgressIndicator(
                                    progress = { (hudState.avatarHealth / hudState.avatarMaxHealth).coerceIn(0f, 1f) },
                                    color = if (hudState.avatarHealth > 35f) EmeraldPlay else CoralDanger,
                                    trackColor = Color(0x44FFFFFF),
                                    modifier = Modifier
                                        .width(46.dp)
                                        .height(5.dp)
                                        .clip(CircleShape)
                                )
                            }
                            if (hudState.isSwimming) {
                                Text(
                                    text = "Swimming",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = CyanAccent
                                )
                            }
                        }
                    }

                    if (showChat) {
                        ModernChatWindow(
                            hudState = hudState,
                            onSendMessage = { controller.sendChatMessage(it) },
                            onClose = { showChat = false }
                        )
                    }
                }

                if (showLeaderboard && !showExplorer) {
                    ModernLeaderboardPanel(hudState = hudState)
                }
            }
        }

        // 4. Bottom Left Virtual Thumbstick (Move Avatar or Fly Free-Cam)
        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .navigationBarsPadding()
                .padding(start = 24.dp, bottom = 28.dp)
        ) {
            VirtualThumbstick(
                onMove = { x, y -> controller.setJoystick(x, y) }
            )
        }

        // 5. Bottom Right ContextActionService + Action Controls (Shift-Lock, Respawn, Jump)
        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(end = 24.dp, bottom = 28.dp)
        ) {
            if (hudState.cameraMode == CameraMode.PLAY_THIRD_PERSON && hudState.contextActions.isNotEmpty()) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    for (action in hudState.contextActions) {
                        Surface(
                            color = Color(0xCC111622),
                            shape = RoundedCornerShape(999.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, CyanAccent.copy(alpha = 0.7f)),
                            onClick = { controller.triggerContextAction(action.name) },
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("context_action_${action.name}")
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 16.dp)
                            ) {
                                Text(
                                    text = action.title,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White
                                )
                            }
                        }
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (hudState.cameraMode == CameraMode.PLAY_THIRD_PERSON) {
                    if (hudState.equippedToolId != null) {
                        Surface(
                            color = ElectricCobalt.copy(alpha = 0.9f),
                            shape = CircleShape,
                            border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.7f))
                        ) {
                            IconButton(
                                onClick = { controller.activateEquippedTool() },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("use_tool_button")
                            ) {
                                Icon(Icons.Default.AutoFixHigh, contentDescription = "Activate tool", tint = Color.White)
                            }
                        }
                    }

                    Surface(
                        color = Color(0xCC0E131D),
                        shape = CircleShape,
                        border = androidx.compose.foundation.BorderStroke(1.dp, StudioBorder)
                    ) {
                        IconButton(
                            onClick = { controller.respawnAvatar() },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("respawn_button")
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "Respawn avatar", tint = Color.White)
                        }
                    }

                    Surface(
                        color = if (hudState.shiftLock) ElectricCobalt.copy(alpha = 0.85f) else Color(0xCC0E131D),
                        shape = CircleShape,
                        border = androidx.compose.foundation.BorderStroke(1.dp, StudioBorder)
                    ) {
                        IconButton(
                            onClick = { controller.toggleShiftLock() },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("shift_lock_button")
                        ) {
                            Icon(
                                imageVector = if (hudState.shiftLock) Icons.Default.Lock else Icons.Default.LockOpen,
                                contentDescription = "Toggle Shift-Lock",
                                tint = Color.White
                            )
                        }
                    }
                }

                // Classic Roblox Jump / Ascend Button
                Surface(
                    color = Color(0xCC0E131D),
                    shape = CircleShape,
                    border = androidx.compose.foundation.BorderStroke(2.dp, Color.White.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                controller.requestJump()
                            }
                        }
                        .testTag("jump_button")
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        Icon(
                            imageVector = Icons.Default.ArrowUpward,
                            contentDescription = "Jump",
                            tint = Color.White,
                            modifier = Modifier.size(32.dp)
                        )
                    }
                }
            }
        }

        // 5b. Bottom-Center Roblox Backpack Hotbar
        if (hudState.cameraMode == CameraMode.PLAY_THIRD_PERSON && !showConsole && hudState.backpackTools.isNotEmpty()) {
            ModernBackpackHotbar(
                tools = hudState.backpackTools,
                onSlotClick = { controller.equipOrToggleTool(it) },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 18.dp)
            )
        }

        // 6. Slide-over Explorer & Properties Panel
        AnimatedVisibility(
            visible = showExplorer,
            enter = slideInHorizontally(initialOffsetX = { it }),
            exit = slideOutHorizontally(targetOffsetX = { it }),
            modifier = Modifier.align(Alignment.CenterEnd)
        ) {
            ExplorerPropertiesDrawer(
                controller = controller,
                hudState = hudState,
                onClose = { showExplorer = false }
            )
        }

        // 7. Bottom Developer Console Drawer
        AnimatedVisibility(
            visible = showConsole,
            enter = slideInVertically(initialOffsetY = { it }),
            exit = slideOutVertically(targetOffsetY = { it }),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            DeveloperConsoleDrawer(
                hudState = hudState,
                onClear = { controller.clearConsole() },
                onClose = { showConsole = false },
                onRetryAssets = { controller.retryFailedAssets() }
            )
        }

        // 8. Top-right Environment & Lighting Popover
        if (showEnvPopover) {
            Box(modifier = Modifier.align(Alignment.TopEnd)) {
                EnvironmentSettingsPopover(
                    controller = controller,
                    hudState = hudState,
                    onClose = { showEnvPopover = false }
                )
            }
        }

        // 9. Modern Roblox Escape Menu Overlay
        if (showEscapeMenu) {
            ModernEscapeMenuOverlay(
                controller = controller,
                hudState = hudState,
                onResume = { showEscapeMenu = false },
                onLeave = onExit
            )
        }
    }
}

@Composable
private fun HudPillIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    desc: String,
    active: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    Surface(
        color = if (active) ElectricCobalt else Color(0xCC111622),
        shape = CircleShape,
        border = androidx.compose.foundation.BorderStroke(1.dp, if (active) ElectricCobalt else StudioBorder)
    ) {
        IconButton(
            onClick = onClick,
            modifier = Modifier
                .size(48.dp)
                .testTag(testTag)
        ) {
            Icon(icon, contentDescription = desc, tint = Color.White)
        }
    }
}

@Composable
private fun VirtualThumbstick(
    onMove: (Float, Float) -> Unit
) {
    var knobOffset by remember { mutableStateOf(Offset.Zero) }

    Canvas(
        modifier = Modifier
            .size(128.dp)
            .testTag("virtual_thumbstick")
            .pointerInput(Unit) {
                val maxRadius = size.width * 0.36f
                val center = Offset(size.width / 2f, size.height / 2f)
                awaitEachGesture {
                    val down = awaitFirstDown()
                    fun updateStick(pos: Offset) {
                        val delta = pos - center
                        val dist = hypot(delta.x, delta.y)
                        val clamped = if (dist > maxRadius && dist > 0f) {
                            delta * (maxRadius / dist)
                        } else delta
                        knobOffset = clamped
                        onMove(clamped.x / maxRadius, -clamped.y / maxRadius)
                    }
                    updateStick(down.position)
                    do {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (change.pressed) {
                            change.consume()
                            updateStick(change.position)
                        }
                    } while (event.changes.any { it.pressed })
                    knobOffset = Offset.Zero
                    onMove(0f, 0f)
                }
            }
    ) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val outerR = size.minDimension * 0.45f
        val knobR = size.minDimension * 0.21f

        drawCircle(
            color = Color(0x660E131D),
            radius = outerR,
            center = center
        )
        drawCircle(
            color = Color.White.copy(alpha = 0.28f),
            radius = outerR,
            center = center,
            style = Stroke(width = 2.dp.toPx())
        )
        drawCircle(
            color = Color.White.copy(alpha = 0.72f),
            radius = knobR,
            center = center + knobOffset
        )
    }
}

private fun composeKeyToRobloxKeyCode(key: Key): String? = when (key) {
    Key.A -> "A"
    Key.B -> "B"
    Key.C -> "C"
    Key.D -> "D"
    Key.E -> "E"
    Key.F -> "F"
    Key.G -> "G"
    Key.H -> "H"
    Key.I -> "I"
    Key.J -> "J"
    Key.K -> "K"
    Key.L -> "L"
    Key.M -> "M"
    Key.N -> "N"
    Key.O -> "O"
    Key.P -> "P"
    Key.Q -> "Q"
    Key.R -> "R"
    Key.S -> "S"
    Key.T -> "T"
    Key.U -> "U"
    Key.V -> "V"
    Key.W -> "W"
    Key.X -> "X"
    Key.Y -> "Y"
    Key.Z -> "Z"
    Key.Zero -> "Zero"
    Key.One -> "One"
    Key.Two -> "Two"
    Key.Three -> "Three"
    Key.Four -> "Four"
    Key.Five -> "Five"
    Key.Six -> "Six"
    Key.Seven -> "Seven"
    Key.Eight -> "Eight"
    Key.Nine -> "Nine"
    Key.Spacebar -> "Space"
    Key.ShiftLeft -> "LeftShift"
    Key.ShiftRight -> "RightShift"
    Key.CtrlLeft -> "LeftControl"
    Key.CtrlRight -> "RightControl"
    Key.AltLeft -> "LeftAlt"
    Key.AltRight -> "RightAlt"
    Key.Enter -> "Return"
    Key.Escape -> "Escape"
    Key.Tab -> "Tab"
    Key.Backspace -> "Backspace"
    Key.DirectionUp -> "Up"
    Key.DirectionDown -> "Down"
    Key.DirectionLeft -> "Left"
    Key.DirectionRight -> "Right"
    Key.F1 -> "F1"
    Key.F2 -> "F2"
    Key.F3 -> "F3"
    Key.F4 -> "F4"
    Key.F5 -> "F5"
    Key.F6 -> "F6"
    else -> null
}

