package com.example.rbx.engine

import com.example.rbx.model.AvatarRigType
import com.example.rbx.model.Color3
import com.example.rbx.model.LightingSettings
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxMaterial
import com.example.rbx.model.RbxPlace
import com.example.rbx.model.Vec3
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Coordinates PhysicsWorld, LuauRuntime, RbxAssetManager, ParticleSystem, Camera, Picking, and RenderSnapshots.
 */
class EngineController(
    val place: RbxPlace,
    val assetManager: RbxAssetManager,
    initialMode: CameraMode = CameraMode.PLAY_THIRD_PERSON,
    initialShadows: Boolean = true,
    initialStuds: Boolean = true,
    initialFov: Float = 70f,
    initialQuality: GraphicsQuality? = null,
    private val allowNetworkAssetDownload: Boolean = true,
    private val wifiOnlyAssetDownload: Boolean = false
) {

    private val resolvedInitialQuality: GraphicsQuality = initialQuality ?: assetManager.memoryProfile.defaultQuality
    private val effectiveInitialShadows: Boolean = if (initialQuality != null) {
        initialShadows
    } else {
        initialShadows && resolvedInitialQuality != GraphicsQuality.LOW
    }
    private val effectiveInitialStuds: Boolean = if (initialQuality != null) {
        initialStuds
    } else {
        initialStuds && resolvedInitialQuality != GraphicsQuality.LOW
    }

    private val physics = PhysicsWorld(place, assetManager.contentResolver)
    private val particleSystem = ParticleSystem(place)
    private val beamTrailSystem = BeamTrailSystem(place)
    val audioEngine = RbxAudioEngine(assetManager)
    private val logSeq = AtomicLong(1L)
    private val chatSeq = AtomicLong(1L)
    private val simExceptionCounter = AtomicInteger(0)

    private val _hudState = MutableStateFlow(
        EngineHudState(
            placeTitle = place.title,
            placeFormat = place.format,
            cameraMode = initialMode,
            rigType = place.avatarRigType,
            clockTime = place.lighting.clockTime,
            shadowsEnabled = effectiveInitialShadows,
            studsEnabled = effectiveInitialStuds,
            graphicsQuality = resolvedInitialQuality,
            fovDeg = initialFov,
            chatMessages = listOf(
                ChatMessage(
                    id = 0L,
                    sender = "System",
                    text = "Joined '${place.title}'. Type /respawn, /freecam, or /time <0-24>.",
                    isSystem = true
                )
            )
        )
    )
    val hudState: StateFlow<EngineHudState> = _hudState.asStateFlow()

    private val lock = Any()
    private val simInputQueue = ConcurrentLinkedQueue<() -> Unit>()
    private val previousSnapshot = AtomicReference<RenderSnapshot?>(null)
    private val publishedSnapshot = AtomicReference<RenderSnapshot?>(null)
    private val cameraMatricesRef = AtomicReference(
        CameraMatricesSnapshot(1, 1, FloatArray(16), FloatArray(16))
    )
    private val simStopRequested = AtomicBoolean(false)
    private var simThread: Thread? = null
    internal var hudThrottleIntervalNs: Long = 50_000_000L
    @Volatile private var lastHudStepEmitNs: Long = 0L
    @Volatile private var lastTelemetryEmitNs: Long = 0L
    val hudEmissionCount = AtomicInteger(0)
    @Volatile var isSimulationLoopRunning: Boolean = false
        private set
    @Volatile var simTickCount: Long = 0L
        private set

    @Volatile private var joyX: Float = 0f
    @Volatile private var joyY: Float = 0f
    @Volatile private var jumpQueued: Boolean = false
    @Volatile private var isChatOpen: Boolean = false

    private var camYawRad: Float = 0f
    private var camPitchRad: Float = 0.28f
    private var camDistance: Float = 16f
    private var freeCamPos: Vec3 = Vec3(0f, 18f, 34f)
    private var freeCamYawRad: Float = 0f
    private var freeCamPitchRad: Float = 0.22f
    private var lastCamPos: Vec3 = Vec3(0f, 18f, 34f)
    private var lastCamTarget: Vec3 = Vec3(0f, 4f, 0f)

    private val clipTmp = FloatArray(4)
    private val worldTmp = FloatArray(4)

    private var selectedInstance: RbxInstance? = null
    private var scriptsPaused: Boolean = false
    val multiplayerManager = MultiplayerSessionManager()
    private var localStats: Map<String, String> = emptyMap()
    @Volatile var phaseTimings: SimPhaseTimings = SimPhaseTimings()
        private set
    val frameTimings = FrameTimingAccumulator()

    // Phase 4: Reusable scratch buffers & invalidation caches
    private class CachedLightHost(
        val part: RbxInstance,
        val light: RbxInstance
    )
    private val opaqueScratch = ArrayList<RbxInstance>(1024)
    private val transparentScratch = ArrayList<RbxInstance>(128)
    private val lightsScratch = ArrayList<DynamicLightSnapshot>(32)
    private val rayQueryScratch = ArrayList<RbxInstance>(64)
    private val transparentSorter = TransparentPartSorter()

    private var cachedLightHosts: List<CachedLightHost> = emptyList()
    private var cachedLightsRevision: Int = -1
    private var cachedLightsPhysicsRev: Int = -1
    private var cachedLightsPartCount: Int = -1
    var lightScanRebuildCount: Int = 0
        private set

    private var cachedHighlightMap: HashMap<String, HighlightRenderInfo> = HashMap()
    private var cachedHighlightRevision: Int = -1
    private var cachedHighlightCount: Int = -1
    private var cachedHighlightPhysicsRev: Int = -1
    var highlightMapRebuildCount: Int = 0
        private set

    private var cachedPlayerGuiRev: Int = -1
    private var cachedPlayerViewportFrames: List<RbxInstance> = emptyList()
    private var cachedPlayerSurfaceGuis: List<RbxInstance> = emptyList()
    private var cachedPlayerBillboardGuis: List<RbxInstance> = emptyList()
    var guiCacheRebuildCount: Int = 0
        private set

    private var cachedLightingSnapshot: LightingSettings = place.lighting.copy()
    var lightingCopyCount: Int = 0
        private set

    private val luauRuntime: LuauRuntime = LuauRuntime(
        place = place,
        physics = physics,
        onConsoleLog = { level, source, msg -> appendConsole(level, source, msg) },
        onLeaderstatsChanged = { stats ->
            localStats = stats
            refreshLeaderboardLocked()
        },
        audioEngine = audioEngine,
        onGuiChanged = { refreshPlayerGui() },
        onToolsChanged = { refreshTools() },
        onEmitParticles = { emitter, count ->
            particleSystem.emitBurst(emitter, count, physics.equippedTool, physics.avatarPos)
        },
        dataStoreDir = assetManager.dataStoreDir,
        onContextActionsChanged = { refreshContextActions() },
        assetManager = assetManager,
        multiplayerManager = multiplayerManager,
        onChatPosted = { sender, text -> appendChat(sender, text, isSystem = false) }
    )

    init {
        multiplayerManager.onRemotePlayerJoined = { rp ->
            appendChat("System", "${rp.displayName} joined the session.", isSystem = true)
            refreshLeaderboardLocked()
        }
        multiplayerManager.onRemotePlayerLeft = { name ->
            appendChat("System", "$name left the session.", isSystem = true)
            refreshLeaderboardLocked()
        }
        multiplayerManager.onChatReceived = { sender, text ->
            appendChat(sender, text, isSystem = false)
        }
        multiplayerManager.onPartTransformReceived = { partId, cf, vel ->
            enqueueSimAction {
                place.findInstanceById(partId)?.takeIf { it.isBasePart }?.let { p ->
                    p.cframe = cf
                    p.velocity = vel
                    if (p.anchored) place.staticPhysicsRevision++
                }
            }
        }
        physics.onAvatarStep = { audioEngine.playFootstep() }
        physics.onAvatarJump = { audioEngine.playJump() }
        physics.onAvatarLand = { audioEngine.playLand() }
        physics.onAvatarDied = { audioEngine.playDeath() }

        assetManager.onAssetSummary = { summary, line ->
            val lvl = if (summary.failed > 0) ConsoleEntry.Level.WARN else ConsoleEntry.Level.INFO
            appendConsole(lvl, "Assets", line)
            _hudState.update { it.copy(assetMissSummary = summary) }
        }
        appendConsole(
            ConsoleEntry.Level.INFO,
            "Engine",
            "Loaded '${place.title}' (${place.format}) — ${place.allParts.size} BaseParts, ${place.scripts.size} Scripts, Rig=${place.avatarRigType.label}"
        )
        place.warnings.forEach { w ->
            appendConsole(ConsoleEntry.Level.WARN, "Parser", w)
        }
        CrashLogger.currentPlaceName = place.title
        CrashLogger.currentGraphicsTier = _hudState.value.graphicsQuality.label
        assetManager.setGraphicsQuality(_hudState.value.graphicsQuality)
        if (place.terrainVoxelEngine.hasVoxels) {
            place.terrainVoxelEngine.stepDirtyChunkMeshing(maxChunks = 8)
        }
        val initialFocus = place.spawnLocations.firstOrNull()?.cframe?.position ?: physics.avatarPos
        assetManager.preparePlaceAssets(
            place = place,
            focusPos = initialFocus,
            allowNetworkDownload = allowNetworkAssetDownload,
            wifiOnly = wifiOnlyAssetDownload
        )
        luauRuntime.startAllScripts()
        refreshPlayerGui()
        refreshTools()
        refreshContextActions()
        refreshDiagnostics()
        publishedSnapshot.set(captureRenderSnapshot())
    }

    fun enqueueSimAction(action: () -> Unit) {
        if (isSimulationLoopRunning) {
            simInputQueue.add(action)
        } else {
            synchronized(lock) { action() }
        }
    }

    private fun drainSimInputQueueLocked() {
        while (true) {
            val action = simInputQueue.poll() ?: break
            action()
        }
    }

    fun readLatestSnapshot(): RenderSnapshot =
        publishedSnapshot.get() ?: captureRenderSnapshot()

    fun readSnapshotPair(): Pair<RenderSnapshot?, RenderSnapshot> {
        val latest = publishedSnapshot.get() ?: captureRenderSnapshot().also { publishedSnapshot.set(it) }
        return previousSnapshot.get() to latest
    }

    @Synchronized
    fun startSimulationLoop() {
        if (isSimulationLoopRunning) return
        if (publishedSnapshot.get() == null) {
            publishedSnapshot.set(captureRenderSnapshot())
        }
        simStopRequested.set(false)
        isSimulationLoopRunning = true
        val t = Thread({
            val fixedPeriodNs = 16_666_667L
            var prevNs = System.nanoTime()
            while (!simStopRequested.get()) {
                val tickStartNs = System.nanoTime()
                val dt = ((tickStartNs - prevNs) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.05f)
                prevNs = tickStartNs
                try {
                    stepFrame(dt)
                    val prevSnap = publishedSnapshot.get()
                    val nextSnap = captureRenderSnapshot()
                    previousSnapshot.set(prevSnap)
                    publishedSnapshot.set(nextSnap)
                    simTickCount++
                } catch (oom: OutOfMemoryError) {
                    val count = simExceptionCounter.incrementAndGet()
                    assetManager.shedMemoryCaches(aggressive = true)
                    DiagLog.logRateLimited("sim_oom", DiagLog.Severity.ERROR, "SimLoop", "OOM in sim loop (#$count)", oom)
                } catch (t: Throwable) {
                    val count = simExceptionCounter.incrementAndGet()
                    val frame = t.stackTrace.firstOrNull()?.let { "${it.fileName}:${it.lineNumber}" } ?: "unknown"
                    DiagLog.logRateLimited(
                        "sim_${t::class.java.simpleName}_$frame",
                        DiagLog.Severity.ERROR,
                        "SimLoop",
                        "Sim exception #$count at $frame: ${t.message}",
                        t
                    )
                }
                val elapsedNs = System.nanoTime() - tickStartNs
                val sleepNs = fixedPeriodNs - elapsedNs
                if (sleepNs > 1_000_000L) {
                    try {
                        Thread.sleep(sleepNs / 1_000_000L, (sleepNs % 1_000_000L).toInt())
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            }
            isSimulationLoopRunning = false
        }, "BloxForge-Sim").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY + 1
        }
        simThread = t
        t.start()
    }

    @Synchronized
    fun stopSimulationLoop() {
        simStopRequested.set(true)
        val t = simThread
        simThread = null
        isSimulationLoopRunning = false
        if (t != null && t !== Thread.currentThread()) {
            try {
                t.interrupt()
                t.join(500L)
            } catch (_: InterruptedException) {
            }
        }
    }

    fun retryFailedAssets() {
        assetManager.retryTransientFailures()
    }

    fun getUnimplementedApis(): List<UnimplementedApiStat> = luauRuntime.getUnimplementedApiReport()

    fun refreshDiagnostics() {
        _hudState.update {
            it.copy(
                assetMissSummary = assetManager.missSummary.value,
                unimplementedApis = luauRuntime.getUnimplementedApiReport()
            )
        }
    }

    private fun refreshContextActions() {
        val actions = luauRuntime.boundContextActions.values
            .filter { it.createTouchButton }
            .map { ContextActionUi(name = it.name, title = it.title) }
        _hudState.update { it.copy(contextActions = actions) }
    }

    private fun refreshPlayerGui() {
        val guis = luauRuntime.playerGui.children.filter { it.className == "ScreenGui" && it.guiEnabled }
        _hudState.update { state ->
            state.copy(
                screenGuis = guis,
                guiRevision = state.guiRevision + 1
            )
        }
    }

    private fun refreshTools() {
        val eqId = luauRuntime.equippedTool?.id
        val slots = luauRuntime.ownedTools.map { t ->
            ToolSlotUi(
                id = t.id,
                name = t.name,
                toolTip = t.toolTip,
                textureId = t.textureId,
                isEquipped = t.id == eqId
            )
        }
        _hudState.update { state ->
            state.copy(
                backpackTools = slots,
                equippedToolId = eqId
            )
        }
    }

    private fun refreshLeaderboardLocked() {
        val list = ArrayList<LeaderboardPlayer>()
        list.add(LeaderboardPlayer("Player1", "Builder", localStats))
        for (rp in multiplayerManager.getRemotePlayers()) {
            list.add(LeaderboardPlayer(rp.name, rp.displayName))
        }
        _hudState.update {
            it.copy(
                leaderboardPlayers = list,
                networkSession = multiplayerManager.sessionState.value
            )
        }
    }

    fun configureNetworkingAndAuth(
        displayName: String,
        robloxCookie: String,
        openCloudApiKey: String,
        openCloudUniverseId: String,
        relayUrl: String,
        roomId: String = place.id.ifBlank { "lobby" }
    ) {
        val cleanName = displayName.trim().ifBlank { "Builder" }
        multiplayerManager.configureLocalIdentity(1001L, "Player1", cleanName)
        assetManager.configureAuth(robloxCookie, openCloudApiKey)
        luauRuntime.dataStoreManager.openCloudApiKey = openCloudApiKey.trim()
        luauRuntime.dataStoreManager.openCloudUniverseId = openCloudUniverseId.trim()
        if (relayUrl.isNotBlank()) {
            if (!multiplayerManager.sessionState.value.connected ||
                multiplayerManager.sessionState.value.relayUrl != relayUrl.trim() ||
                multiplayerManager.sessionState.value.roomId != roomId
            ) {
                multiplayerManager.connect(relayUrl.trim(), roomId)
            }
        } else {
            multiplayerManager.disconnect()
        }
        _hudState.update { it.copy(networkSession = multiplayerManager.sessionState.value) }
    }

    fun getBoneSkinPalette(decoded: com.example.rbx.parser.DecodedMesh, part: RbxInstance): FloatArray? =
        luauRuntime.animationEngine.buildBoneSkinMatrixPalette(decoded, part, maxBones = 32)

    fun setChatVisible(visible: Boolean) {
        isChatOpen = visible
        if (visible) {
            _hudState.update { it.copy(unreadChatCount = 0) }
        }
    }

    fun sendChatMessage(rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty()) return

        if (!text.startsWith("/") && multiplayerManager.sessionState.value.connected) {
            multiplayerManager.broadcastChat("Builder", text)
        }

        if (text.startsWith("/")) {
            val parts = text.drop(1).split(" ")
            when (parts[0].lowercase()) {
                "respawn", "reset" -> {
                    respawnAvatar()
                    appendChat("System", "Character respawned.", isSystem = true)
                    return
                }
                "freecam" -> {
                    toggleCameraMode()
                    appendChat("System", "Toggled camera mode.", isSystem = true)
                    return
                }
                "time" -> {
                    val hr = parts.getOrNull(1)?.toFloatOrNull()
                    if (hr != null) {
                        setClockTime(hr)
                        appendChat("System", "ClockTime set to ${hr.coerceIn(0f, 24f)}.", isSystem = true)
                    }
                    return
                }
                "clear" -> {
                    _hudState.update { it.copy(chatMessages = emptyList()) }
                    return
                }
                "apis" -> {
                    val summary = luauRuntime.formatUnimplementedApiSummary()
                    appendConsole(ConsoleEntry.Level.INFO, "Luau", summary)
                    appendChat("System", summary, isSystem = true)
                    return
                }
                "assets" -> {
                    val summary = assetManager.missSummary.value.formatSummaryLine()
                    appendConsole(ConsoleEntry.Level.INFO, "Assets", summary)
                    appendChat("System", "Assets: $summary", isSystem = true)
                    return
                }
            }
        }

        appendChat("Builder", text, isSystem = false)
    }

    private fun appendChat(sender: String, text: String, isSystem: Boolean) {
        val msg = ChatMessage(chatSeq.getAndIncrement(), sender, text, isSystem)
        _hudState.update { state ->
            state.copy(
                chatMessages = (state.chatMessages + msg).takeLast(60),
                unreadChatCount = if (isChatOpen) 0 else (state.unreadChatCount + 1).coerceAtMost(99)
            )
        }
    }

    fun appendConsole(level: ConsoleEntry.Level, source: String, msg: String) {
        val entry = ConsoleEntry(logSeq.getAndIncrement(), level, source, msg)
        _hudState.update { state ->
            state.copy(consoleLogs = (state.consoleLogs + entry).takeLast(120))
        }
    }

    fun clearConsole() {
        _hudState.update { it.copy(consoleLogs = emptyList()) }
    }

    fun setJoystick(x: Float, y: Float) {
        joyX = x.coerceIn(-1f, 1f)
        joyY = y.coerceIn(-1f, 1f)
    }

    fun requestJump() {
        jumpQueued = true
        enqueueSimAction { luauRuntime.fireJumpRequest() }
    }

    fun equipOrToggleTool(toolId: String) {
        enqueueSimAction {
            audioEngine.playClick()
            luauRuntime.equipOrToggleTool(toolId)
        }
    }

    fun activateEquippedTool() {
        enqueueSimAction {
            luauRuntime.activateEquippedTool()
        }
    }

    fun triggerProximityPrompt(promptId: String) {
        enqueueSimAction {
            audioEngine.playClick()
            luauRuntime.fireProximityPrompt(promptId)
        }
    }

    fun triggerContextAction(actionName: String) {
        enqueueSimAction {
            audioEngine.playClick()
            luauRuntime.fireContextAction(actionName)
        }
    }

    fun fireUserInput(began: Boolean, keyName: String, isTouch: Boolean = false) {
        enqueueSimAction {
            luauRuntime.fireUserInput(began, keyName, isTouch)
        }
    }

    fun rotateCamera(deltaYawRad: Float, deltaPitchRad: Float) {
        enqueueSimAction {
            if (_hudState.value.cameraMode == CameraMode.STUDIO_FREE_CAM) {
                freeCamYawRad += deltaYawRad
                freeCamPitchRad = (freeCamPitchRad + deltaPitchRad).coerceIn(-1.45f, 1.45f)
            } else {
                camYawRad += deltaYawRad
                camPitchRad = (camPitchRad + deltaPitchRad).coerceIn(-1.15f, 1.38f)
            }
        }
    }

    fun zoomCamera(scaleFactor: Float) {
        enqueueSimAction {
            if (_hudState.value.cameraMode == CameraMode.PLAY_THIRD_PERSON) {
                camDistance = (camDistance / scaleFactor).coerceIn(0.6f, 65f)
            }
        }
    }

    fun toggleCameraMode() {
        enqueueSimAction {
            val next = if (_hudState.value.cameraMode == CameraMode.PLAY_THIRD_PERSON) {
                freeCamPos = computePlayCameraPos()
                freeCamYawRad = camYawRad
                freeCamPitchRad = camPitchRad
                CameraMode.STUDIO_FREE_CAM
            } else {
                CameraMode.PLAY_THIRD_PERSON
            }
            _hudState.update { it.copy(cameraMode = next) }
        }
    }

    fun toggleShiftLock() {
        _hudState.update { it.copy(shiftLock = !it.shiftLock) }
    }

    fun toggleScriptsPaused() {
        enqueueSimAction {
            scriptsPaused = !scriptsPaused
            _hudState.update { it.copy(scriptsPaused = scriptsPaused) }
        }
    }

    fun respawnAvatar() {
        enqueueSimAction {
            physics.respawnAvatar()
        }
    }

    fun setClockTime(hour: Float) {
        enqueueSimAction {
            val h = hour.coerceIn(0f, 24f)
            place.lighting.clockTime = h
            _hudState.update { it.copy(clockTime = h) }
        }
    }

    fun setShadowsEnabled(enabled: Boolean) {
        _hudState.update { it.copy(shadowsEnabled = enabled) }
    }

    fun setStudsEnabled(enabled: Boolean) {
        _hudState.update { it.copy(studsEnabled = enabled) }
    }

    fun setGraphicsQuality(quality: GraphicsQuality) {
        CrashLogger.currentGraphicsTier = quality.label
        assetManager.setGraphicsQuality(quality)
        _hudState.update {
            it.copy(
                graphicsQuality = quality,
                shadowsEnabled = quality != GraphicsQuality.LOW,
                studsEnabled = quality != GraphicsQuality.LOW
            )
        }
    }

    fun setFov(fov: Float) {
        _hudState.update { it.copy(fovDeg = fov.coerceIn(45f, 110f)) }
    }

    fun setRigType(rig: AvatarRigType) {
        enqueueSimAction {
            physics.rigType = rig
            _hudState.update { it.copy(rigType = rig) }
        }
    }

    fun setMasterVolume(vol: Float) {
        val v = vol.coerceIn(0f, 1f)
        audioEngine.masterVolume = v
        _hudState.update { it.copy(masterVolume = v) }
    }

    fun setAudioPaused(paused: Boolean) {
        audioEngine.isPaused = paused
        _hudState.update { it.copy(audioPaused = paused) }
    }

    fun fireGuiButtonClick(guiId: String) {
        enqueueSimAction {
            audioEngine.playClick()
            luauRuntime.fireGuiButtonClick(guiId)
        }
    }

    fun fireTextBoxFocused(guiId: String) {
        enqueueSimAction {
            luauRuntime.fireTextBoxFocused(guiId)
        }
    }

    fun updateTextBoxText(guiId: String, newText: String) {
        enqueueSimAction {
            luauRuntime.updateTextBoxText(guiId, newText)
        }
    }

    fun fireTextBoxFocusLost(guiId: String, enterPressed: Boolean) {
        enqueueSimAction {
            luauRuntime.fireTextBoxFocusLost(guiId, enterPressed)
        }
    }

    fun fireDragDetectorEvent(detectorId: String, eventName: String, deltaPx: com.example.rbx.model.Vec2) {
        enqueueSimAction {
            luauRuntime.fireDragDetectorEvent(detectorId, eventName, deltaPx)
        }
    }

    fun selectInstance(inst: RbxInstance?) {
        enqueueSimAction {
            selectedInstance = inst
            _hudState.update {
                it.copy(selectedInstance = inst, inspectorVersion = it.inspectorVersion + 1)
            }
        }
    }

    fun focusFreeCamOn(inst: RbxInstance) {
        if (!inst.isBasePart) return
        enqueueSimAction {
            val dist = (inst.size.length() * 1.4f).coerceIn(8f, 45f)
            freeCamPos = inst.cframe.position + Vec3(dist * 0.6f, dist * 0.45f, dist * 0.7f)
            val toPart = (inst.cframe.position - freeCamPos).normalized()
            freeCamYawRad = kotlin.math.atan2(-toPart.x, -toPart.z)
            freeCamPitchRad = kotlin.math.asin((-toPart.y).coerceIn(-0.99f, 0.99f))
            _hudState.update { it.copy(cameraMode = CameraMode.STUDIO_FREE_CAM) }
        }
    }

    fun updatePartProperty(
        inst: RbxInstance,
        color: Color3? = null,
        material: RbxMaterial? = null,
        transparency: Float? = null,
        anchored: Boolean? = null,
        canCollide: Boolean? = null,
        posDelta: Vec3? = null
    ) {
        enqueueSimAction {
            color?.let {
                inst.color = it
                if (inst.isBasePart && inst.anchored) place.staticVisualRevision++
            }
            material?.let {
                inst.material = it
                if (inst.isBasePart && inst.anchored) place.staticVisualRevision++
            }
            transparency?.let {
                inst.transparency = it.coerceIn(0f, 1f)
                if (inst.isBasePart && inst.anchored) place.staticVisualRevision++
            }
            anchored?.let {
                inst.anchored = it
                if (inst.isBasePart) place.staticPhysicsRevision++
            }
            canCollide?.let {
                inst.canCollide = it
                if (inst.isBasePart) place.staticPhysicsRevision++
            }
            posDelta?.let {
                inst.cframe = inst.cframe.copy(position = inst.cframe.position + it)
                if (inst.isBasePart && inst.anchored) place.staticPhysicsRevision++
            }
            _hudState.update { it.copy(inspectorVersion = it.inspectorVersion + 1) }
        }
    }

    private fun rayPickClosestPartLocked(ray: Math3D.Ray): RbxInstance? =
        EngineProjection.rayPickClosestPart(place, ray, rayQueryScratch)

    private fun pickPartAtScreenLocked(x: Float, y: Float) {
        val camMats = cameraMatricesRef.get()
        val ray = Math3D.screenPointToRay(x, y, camMats.width, camMats.height, camMats.invViewProj)
        val hit = rayPickClosestPartLocked(ray)
        selectedInstance = hit
        _hudState.update {
            it.copy(selectedInstance = hit, inspectorVersion = it.inspectorVersion + 1)
        }
    }

    fun pickPartAtScreen(x: Float, y: Float) {
        enqueueSimAction {
            pickPartAtScreenLocked(x, y)
        }
    }

    fun handleViewportTap(x: Float, y: Float, isStudioPick: Boolean) {
        enqueueSimAction {
            if (isStudioPick || _hudState.value.cameraMode == CameraMode.STUDIO_FREE_CAM) {
                pickPartAtScreenLocked(x, y)
                return@enqueueSimAction
            }
            val camMats = cameraMatricesRef.get()
            val ray = Math3D.screenPointToRay(x, y, camMats.width, camMats.height, camMats.invViewProj)
            val hitPart = rayPickClosestPartLocked(ray)
            val detector = hitPart?.findFirstChildOfClass("ClickDetector")
                ?: hitPart?.parent?.takeIf { it.className == "Model" }?.findFirstChildOfClass("ClickDetector")
            if (detector != null && hitPart != null) {
                val distFromAvatar = (hitPart.cframe.position - physics.avatarPos).length()
                if (distFromAvatar <= detector.clickMaxDistance) {
                    audioEngine.playClick()
                    luauRuntime.fireClickDetector(detector.id)
                    return@enqueueSimAction
                }
            }
            if (luauRuntime.equippedTool != null) {
                luauRuntime.activateEquippedTool()
            }
        }
    }

    fun updateCameraMatrices(
        width: Int,
        height: Int,
        viewProj: FloatArray,
        invViewProj: FloatArray
    ) {
        cameraMatricesRef.set(
            CameraMatricesSnapshot(
                width = width,
                height = height,
                viewProj = viewProj.copyOf(),
                invViewProj = invViewProj.copyOf()
            )
        )
    }

    fun updateTelemetry(t: RenderTelemetry) {
        val now = System.nanoTime()
        val prev = lastTelemetryEmitNs
        if (prev != 0L && now - prev < hudThrottleIntervalNs) return
        lastTelemetryEmitNs = now
        hudEmissionCount.incrementAndGet()
        _hudState.update {
            it.copy(
                telemetry = t,
                avatarHealth = physics.health,
                avatarMaxHealth = physics.maxHealth,
                clockTime = place.lighting.clockTime,
                assetProgress = assetManager.progress.value,
                assetMissSummary = assetManager.missSummary.value,
                unimplementedApis = luauRuntime.getUnimplementedApiReport()
            )
        }
    }

    private fun smoothMs(prev: Float, sample: Float): Float =
        if (prev == 0f) sample else prev * 0.85f + sample * 0.15f

    fun stepFrame(dt: Float) {
        synchronized(lock) {
            drainSimInputQueueLocked()
            val hud = _hudState.value
            val isFreeCam = hud.cameraMode == CameraMode.STUDIO_FREE_CAM
            val t0 = System.nanoTime()

            if (isFreeCam) {
                val forward = Vec3(
                    -sin(freeCamYawRad) * cos(freeCamPitchRad),
                    -sin(freeCamPitchRad),
                    -cos(freeCamYawRad) * cos(freeCamPitchRad)
                ).normalized()
                val right = Vec3(cos(freeCamYawRad), 0f, -sin(freeCamYawRad))
                val flySpeed = 38f
                freeCamPos += (forward * joyY + right * joyX) * (flySpeed * dt)
                if (jumpQueued) {
                    freeCamPos += Vec3(0f, 1.8f, 0f)
                    jumpQueued = false
                }
            } else {
                val j = jumpQueued
                jumpQueued = false
                if (hud.shiftLock) {
                    physics.avatarYawRad = camYawRad
                }
                physics.step(dt, joyX, joyY, camYawRad, j, isFreeCam = false)
            }
            val t1 = System.nanoTime()

            if (!scriptsPaused) {
                luauRuntime.step(dt)
            }
            if (place.terrainVoxelEngine.hasVoxels) {
                place.terrainVoxelEngine.stepDirtyChunkMeshing(maxChunks = 2)
            }
            val t2 = System.nanoTime()

            particleSystem.step(dt, luauRuntime.equippedTool)
            beamTrailSystem.step(dt)
            val camDir = (lastCamTarget - lastCamPos).normalized()
            val camRight = camDir.cross(Vec3.UP).let {
                if (it.lengthSq() < 1e-4f) Vec3(1f, 0f, 0f) else it.normalized()
            }
            audioEngine.syncSounds(
                sounds = place.sounds,
                cameraPos = lastCamPos,
                cameraRight = camRight,
                dt = dt,
                root = place.root,
                audioListeners = place.audioListeners,
                audioEmitters = place.audioEmitters,
                audioWires = place.audioWires
            ) { lPos, sPos, hostPart ->
                val delta = sPos - lPos
                if (delta.lengthSq() < 1f) 0f
                else {
                    val filter = if (hostPart != null) listOf(hostPart) else emptyList()
                    if (LuauTweenHelper.raycast(place, lPos, delta, filterList = filter) != null) 0.75f else 0f
                }
            }
            val t3 = System.nanoTime()
            val curPhysMs = (t1 - t0) / 1_000_000f
            val curLuauMs = (t2 - t1) / 1_000_000f
            val curAudioMs = (t3 - t2) / 1_000_000f
            val prev = phaseTimings
            phaseTimings = prev.copy(
                physicsMs = smoothMs(prev.physicsMs, curPhysMs),
                luauMs = smoothMs(prev.luauMs, curLuauMs),
                audioMs = smoothMs(prev.audioMs, curAudioMs)
            )
            if (multiplayerManager.sessionState.value.connected) {
                val horizSpd = kotlin.math.hypot(physics.avatarVel.x.toDouble(), physics.avatarVel.z.toDouble()).toFloat()
                val animState = when {
                    physics.isSeated -> "Seated"
                    physics.isSwimming -> "Swimming"
                    !physics.isGrounded -> "Jump"
                    horizSpd > 1f -> "Walk"
                    else -> "Idle"
                }
                multiplayerManager.broadcastAvatarState(
                    pos = physics.avatarPos,
                    vel = physics.avatarVel,
                    yawRad = physics.avatarYawRad,
                    rigType = physics.rigType,
                    animState = animState
                )
            }

            val hudNowNs = System.nanoTime()
            if (lastHudStepEmitNs == 0L || hudNowNs - lastHudStepEmitNs >= hudThrottleIntervalNs) {
                lastHudStepEmitNs = hudNowNs
                val projected = projectBillboardsLocked()
                val surfaceGuis = projectSurfaceGuisLocked()
                val nearestPrompt = findNearestActivePromptLocked()
                val exCount = simExceptionCounter.get()
                if (
                    projected != hud.projectedBillboards ||
                    surfaceGuis != hud.projectedSurfaceGuis ||
                    nearestPrompt != hud.activePrompt ||
                    physics.rigType != hud.rigType ||
                    physics.isSeated != hud.isSeated ||
                    physics.isSwimming != hud.isSwimming ||
                    exCount != hud.simExceptionCount
                ) {
                    hudEmissionCount.incrementAndGet()
                    _hudState.update {
                        it.copy(
                            projectedBillboards = projected,
                            projectedSurfaceGuis = surfaceGuis,
                            activePrompt = nearestPrompt,
                            rigType = physics.rigType,
                            isSeated = physics.isSeated,
                            isSwimming = physics.isSwimming,
                            simExceptionCount = exCount
                        )
                    }
                }
            }
        }
    }

    private fun findNearestActivePromptLocked(): ActivePromptUi? =
        EngineProjection.findNearestActivePrompt(place, physics.avatarPos, cameraMatricesRef.get(), worldTmp, clipTmp)

    private fun ensurePlayerGuiCacheLocked() {
        val rev = luauRuntime.guiTreeRevision
        if (rev == cachedPlayerGuiRev) return
        cachedPlayerGuiRev = rev
        guiCacheRebuildCount++

        if (luauRuntime.playerGui.children.isEmpty()) {
            cachedPlayerViewportFrames = emptyList()
            cachedPlayerSurfaceGuis = emptyList()
            cachedPlayerBillboardGuis = emptyList()
            return
        }
        val vps = ArrayList<RbxInstance>(2)
        val sgs = ArrayList<RbxInstance>(4)
        val bbs = ArrayList<RbxInstance>(4)
        val stack = ArrayList<RbxInstance>(32)
        val rootKids = luauRuntime.playerGui.children
        for (i in rootKids.indices) stack.add(rootKids[i])
        while (stack.isNotEmpty()) {
            val node = stack.removeAt(stack.size - 1)
            when (node.className) {
                "ViewportFrame" -> vps.add(node)
                "SurfaceGui" -> sgs.add(node)
                "BillboardGui" -> bbs.add(node)
            }
            val kids = node.children
            for (k in kids.indices) stack.add(kids[k])
        }
        cachedPlayerViewportFrames = vps
        cachedPlayerSurfaceGuis = sgs
        cachedPlayerBillboardGuis = bbs
    }

    private fun ensureLightCacheLocked() {
        val rev = place.lightsRevision
        val physRev = place.staticPhysicsRevision
        val partCount = place.allParts.size
        if (rev == cachedLightsRevision &&
            physRev == cachedLightsPhysicsRev &&
            partCount == cachedLightsPartCount
        ) {
            return
        }
        cachedLightsRevision = rev
        cachedLightsPhysicsRev = physRev
        cachedLightsPartCount = partCount
        lightScanRebuildCount++

        val hosts = ArrayList<CachedLightHost>()
        val parts = place.allParts
        for (i in parts.indices) {
            val part = parts[i]
            val kids = part.children
            if (kids.isEmpty()) continue
            for (k in kids.indices) {
                val child = kids[k]
                val cn = child.className
                if (cn == "PointLight" || cn == "SpotLight" || cn == "SurfaceLight") {
                    hosts.add(CachedLightHost(part, child))
                }
            }
        }
        cachedLightHosts = hosts
    }

    private fun ensureHighlightMapLocked(): Map<String, HighlightRenderInfo> {
        val rev = place.highlightRevision
        val count = place.highlights.size
        val physRev = place.staticPhysicsRevision
        if (rev == cachedHighlightRevision &&
            count == cachedHighlightCount &&
            physRev == cachedHighlightPhysicsRev
        ) {
            return cachedHighlightMap
        }
        cachedHighlightRevision = rev
        cachedHighlightCount = count
        cachedHighlightPhysicsRev = physRev
        highlightMapRebuildCount++

        if (count == 0) {
            if (cachedHighlightMap.isNotEmpty()) {
                cachedHighlightMap = HashMap()
            }
            return cachedHighlightMap
        }

        val map = HashMap<String, HighlightRenderInfo>()
        for (i in place.highlights.indices) {
            val hl = place.highlights[i]
            if (!hl.lightEnabled) continue
            val target = hl.adornee ?: hl.parent ?: continue
            val info = HighlightRenderInfo(
                fillColor = hl.highlightFillColor,
                outlineColor = hl.highlightOutlineColor,
                fillAlpha = (1f - hl.highlightFillTransparency).coerceIn(0f, 1f),
                outlineAlpha = (1f - hl.highlightOutlineTransparency).coerceIn(0f, 1f),
                alwaysOnTop = hl.highlightAlwaysOnTop
            )
            if (target.isBasePart) {
                map[target.id] = info
            } else {
                val desc = target.getDescendants()
                for (j in desc.indices) {
                    val d = desc[j]
                    if (d.isBasePart) map[d.id] = info
                }
            }
        }
        cachedHighlightMap = map
        return cachedHighlightMap
    }

    private fun projectSurfaceGuisLocked(): List<ProjectedSurfaceGui> {
        ensurePlayerGuiCacheLocked()
        return EngineProjection.projectSurfaceGuis(
            placeSurfaceGuis = place.surfaceGuis,
            playerSurfaceGuis = cachedPlayerSurfaceGuis,
            camPos = lastCamPos,
            camTarget = lastCamTarget,
            camMats = cameraMatricesRef.get(),
            worldTmp = worldTmp,
            clipTmp = clipTmp
        )
    }

    private fun projectBillboardsLocked(): List<ProjectedBillboard> {
        ensurePlayerGuiCacheLocked()
        return EngineProjection.projectBillboards(
            placeBillboards = place.billboardGuis,
            playerBillboards = cachedPlayerBillboardGuis,
            avatarPos = physics.avatarPos,
            camPos = lastCamPos,
            camMats = cameraMatricesRef.get(),
            worldTmp = worldTmp,
            clipTmp = clipTmp
        )
    }

    fun captureRenderSnapshot(): RenderSnapshot {
        val snapStart = System.nanoTime()
        synchronized(lock) {
            val hud = _hudState.value
            val isFreeCam = hud.cameraMode == CameraMode.STUDIO_FREE_CAM
            val camPos: Vec3
            val camTarget: Vec3
            val isFirstPerson = !isFreeCam && camDistance < 1.3f

            if (isFreeCam) {
                camPos = freeCamPos
                val forward = Vec3(
                    -sin(freeCamYawRad) * cos(freeCamPitchRad),
                    -sin(freeCamPitchRad),
                    -cos(freeCamYawRad) * cos(freeCamPitchRad)
                )
                camTarget = camPos + forward * 10f
            } else {
                val headTarget = physics.avatarPos + Vec3(0f, 1.55f, 0f) +
                    if (hud.shiftLock) Vec3(cos(camYawRad) * 1.4f, 0f, -sin(camYawRad) * 1.4f) else Vec3.ZERO
                camTarget = headTarget
                camPos = if (isFirstPerson) headTarget else computePlayCameraPos()
            }
            lastCamPos = camPos
            lastCamTarget = camTarget

            opaqueScratch.clear()
            transparentScratch.clear()
            lightsScratch.clear()

            val camForward = (camTarget - camPos).normalized()
            val camRight = camForward.cross(Vec3.UP).let {
                if (it.lengthSq() < 1e-4f) Vec3(1f, 0f, 0f) else it.normalized()
            }
            val camUp = camRight.cross(camForward).normalized()
            val camMats = cameraMatricesRef.get()
            val aspect = (camMats.width.toFloat() / camMats.height.coerceAtLeast(1).toFloat()).coerceIn(0.45f, 2.8f)
            val tanHalfV = tan(Math.toRadians((hud.fovDeg * 0.5).coerceIn(10.0, 75.0))).toFloat()
            val tanHalfH = tanHalfV * aspect
            val secV = sqrt(1f + tanHalfV * tanHalfV)
            val secH = sqrt(1f + tanHalfH * tanHalfH)
            val baseFar = when (hud.graphicsQuality) {
                GraphicsQuality.LOW -> 550f
                GraphicsQuality.MEDIUM -> 1100f
                GraphicsQuality.HIGH -> 1800f
            }

            // 4.2 Spatial BVH frustum culling + static chunk readiness
            place.spatialIndex.ensureUpToDate(place)
            place.spatialIndex.queryFrustum(
                camPos.x, camPos.y, camPos.z,
                camForward.x, camForward.y, camForward.z,
                camRight.x, camRight.y, camRight.z,
                camUp.x, camUp.y, camUp.z,
                tanHalfV, tanHalfH, secV, secH,
                baseFar,
                opaqueScratch,
                transparentScratch
            )

            // 4.3 Cached lights iteration (~dozens instead of all parts) + 4.5 expand scene lights to 32
            ensureLightCacheLocked()
            val lightHosts = cachedLightHosts
            for (i in lightHosts.indices) {
                val host = lightHosts[i]
                val child = host.light
                if (!child.lightEnabled) continue
                val part = host.part
                val lp = part.cframe.position
                val maxLightDist = child.lightRange + 260f
                val dx = lp.x - camTarget.x
                val dy = lp.y - camTarget.y
                val dz = lp.z - camTarget.z
                val camDx = lp.x - camPos.x
                val camDy = lp.y - camPos.y
                val camDz = lp.z - camPos.z
                val nearTarget = dx * dx + dy * dy + dz * dz <= maxLightDist * maxLightDist
                val inFrustumZ = camDx * camForward.x + camDy * camForward.y + camDz * camForward.z
                val nearCamFrustum = inFrustumZ + child.lightRange >= 0f &&
                    camDx * camDx + camDy * camDy + camDz * camDz <= (baseFar + child.lightRange) * (baseFar + child.lightRange)
                if (!nearTarget && !nearCamFrustum) continue

                val isDirectional = child.className == "SpotLight" || child.className == "SurfaceLight"
                val dir = if (isDirectional) {
                    part.cframe.vectorToWorldSpace(child.lightFace.localNormal).normalized()
                } else {
                    Vec3(0f, -1f, 0f)
                }
                val cosHalf = if (isDirectional) {
                    cos(Math.toRadians((child.lightAngle * 0.5).coerceIn(2.0, 88.0))).toFloat()
                } else {
                    -1f
                }
                lightsScratch.add(
                    DynamicLightSnapshot(
                        pos = lp,
                        range = child.lightRange,
                        color = child.lightColor,
                        brightness = child.lightBrightness,
                        dir = dir,
                        cosHalfAngle = cosHalf
                    )
                )
            }

            val selectedLights = ScreenTileLightGrid.selectSceneLights(
                lightsScratch,
                camPos,
                camTarget,
                ScreenTileLightGrid.MAX_SCENE_LIGHTS
            )

            // 4.3 Cached highlight lookup map
            val highlightMap = ensureHighlightMapLocked()

            // 4.4 Primitive array depth sort (zero comparator / Pair allocations)
            transparentSorter.sortDescending(transparentScratch, camPos.x, camPos.y, camPos.z)

            val showAvatar = !isFirstPerson && physics.respawnCooldown <= 0f
            val limbs = ArrayList<AvatarLimbRender>()
            if (showAvatar) limbs.addAll(physics.buildAvatarLimbs())
            val remoteElapsedSec = (System.currentTimeMillis() % 1_000_000L) * 0.001f
            limbs.addAll(multiplayerManager.buildRemoteAvatarLimbs(remoteElapsedSec))

            // 4.3 Cached ViewportFrames from PlayerGui + prebuilt part lists off GL thread
            ensurePlayerGuiCacheLocked()
            val viewportFrames: List<RbxInstance>
            val viewportFrameParts: Map<String, List<RbxInstance>>
            if (cachedPlayerViewportFrames.isEmpty()) {
                viewportFrames = emptyList()
                viewportFrameParts = emptyMap()
            } else {
                val activeVps = ArrayList<RbxInstance>(cachedPlayerViewportFrames.size)
                val vpMap = HashMap<String, List<RbxInstance>>(cachedPlayerViewportFrames.size)
                for (i in cachedPlayerViewportFrames.indices) {
                    val vp = cachedPlayerViewportFrames[i]
                    if (vp.guiVisible) {
                        activeVps.add(vp)
                        vpMap[vp.id] = vp.getDescendants().filter { it.isBasePart && it.transparency < 0.99f }
                    }
                }
                viewportFrames = activeVps
                viewportFrameParts = vpMap
            }

            val terrainChunks = if (place.terrainVoxelEngine.hasVoxels) {
                place.terrainVoxelEngine.getReadyChunkMeshesSnapshot()
            } else {
                emptyList()
            }

            // 4.3 Avoid copying LightingSettings every frame when unchanged
            if (cachedLightingSnapshot != place.lighting) {
                cachedLightingSnapshot = place.lighting.copy()
                lightingCopyCount++
            }

            val captureNowNs = System.nanoTime()
            val snapMs = (captureNowNs - snapStart) / 1_000_000f
            val prev = phaseTimings
            phaseTimings = prev.copy(snapshotMs = smoothMs(prev.snapshotMs, snapMs))

            return RenderSnapshot(
                opaqueParts = ArrayList(opaqueScratch),
                transparentParts = ArrayList(transparentScratch),
                dynamicLights = selectedLights,
                particles = particleSystem.snapshotRenders(),
                beamRibbons = beamTrailSystem.snapshotRibbons(camPos),
                highlightByPartId = highlightMap,
                avatarLimbs = limbs,
                showAvatar = limbs.isNotEmpty(),
                viewportFrames = viewportFrames,
                selectedPart = selectedInstance?.takeIf { it.isBasePart },
                selectedPartId = selectedInstance?.id,
                cameraPos = camPos,
                cameraTarget = camTarget,
                shadowFocus = if (isFreeCam) camPos else physics.avatarPos,
                fovDeg = hud.fovDeg,
                lighting = cachedLightingSnapshot,
                shadowsEnabled = hud.shadowsEnabled,
                studsEnabled = hud.studsEnabled,
                totalPartCount = place.allParts.size,
                viewportFrameParts = viewportFrameParts,
                terrainChunkMeshes = terrainChunks,
                terrainMeshVersion = place.terrainVoxelEngine.meshVersion,
                snapshotTimeNs = captureNowNs
            )
        }
    }

    private fun computePlayCameraPos(): Vec3 {
        val focus = physics.avatarPos + Vec3(0f, 1.6f, 0f)
        val horiz = cos(camPitchRad) * camDistance
        val vert = sin(camPitchRad) * camDistance
        val offset = Vec3(
            sin(camYawRad) * horiz,
            vert,
            cos(camYawRad) * horiz
        )
        return focus + offset
    }

    fun release() {
        stopSimulationLoop()
        multiplayerManager.disconnect()
        luauRuntime.stop()
        audioEngine.release()
    }
}
