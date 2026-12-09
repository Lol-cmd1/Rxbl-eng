package com.example.rbx.engine

import android.opengl.Matrix
import com.example.rbx.model.AvatarRigType
import com.example.rbx.model.Color3
import com.example.rbx.model.LightingSettings
import com.example.rbx.model.NormalId
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxMaterial
import com.example.rbx.model.RbxPlace
import com.example.rbx.model.Vec3
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

enum class CameraMode {
    PLAY_THIRD_PERSON,
    STUDIO_FREE_CAM
}

enum class GraphicsQuality(val label: String) {
    LOW("Low"),
    MEDIUM("Medium"),
    HIGH("High")
}

data class ChatMessage(
    val id: Long,
    val sender: String,
    val text: String,
    val isSystem: Boolean = false
)

data class LeaderboardPlayer(
    val name: String,
    val displayName: String,
    val stats: Map<String, String> = emptyMap()
)

data class DynamicLightSnapshot(
    val pos: Vec3,
    val range: Float,
    val color: Color3,
    val brightness: Float,
    val dir: Vec3 = Vec3(0f, -1f, 0f),
    val cosHalfAngle: Float = -1f
)

data class HighlightRenderInfo(
    val fillColor: Color3,
    val outlineColor: Color3,
    val fillAlpha: Float,
    val outlineAlpha: Float,
    val alwaysOnTop: Boolean = true
)

data class ContextActionUi(
    val name: String,
    val title: String
)

data class ProjectedBillboard(
    val billboard: RbxInstance,
    val screenX: Float,
    val screenY: Float,
    val viewWidth: Int,
    val viewHeight: Int,
    val distance: Float
)

data class ProjectedSurfaceGui(
    val surfaceGui: RbxInstance,
    val screenX: Float,
    val screenY: Float,
    val widthPx: Float,
    val heightPx: Float,
    val rotationXDeg: Float,
    val rotationYDeg: Float,
    val rotationZDeg: Float,
    val viewWidth: Int,
    val viewHeight: Int,
    val distance: Float
)

data class ToolSlotUi(
    val id: String,
    val name: String,
    val toolTip: String,
    val textureId: String,
    val isEquipped: Boolean
)

data class ActivePromptUi(
    val promptId: String,
    val actionText: String,
    val objectText: String,
    val holdDuration: Float,
    val keyboardKey: String,
    val screenX: Float,
    val screenY: Float,
    val viewWidth: Int,
    val viewHeight: Int
)

data class RenderSnapshot(
    val opaqueParts: List<RbxInstance>,
    val transparentParts: List<RbxInstance>,
    val dynamicLights: List<DynamicLightSnapshot>,
    val particles: List<ParticleRender>,
    val beamRibbons: List<BeamRibbonRender>,
    val highlightByPartId: Map<String, HighlightRenderInfo>,
    val avatarLimbs: List<AvatarLimbRender>,
    val showAvatar: Boolean,
    val viewportFrames: List<RbxInstance>,
    val selectedPart: RbxInstance?,
    val selectedPartId: String?,
    val cameraPos: Vec3,
    val cameraTarget: Vec3,
    val shadowFocus: Vec3,
    val fovDeg: Float,
    val lighting: LightingSettings,
    val shadowsEnabled: Boolean,
    val studsEnabled: Boolean,
    val totalPartCount: Int
)

data class EngineHudState(
    val placeTitle: String = "",
    val placeFormat: String = "",
    val cameraMode: CameraMode = CameraMode.PLAY_THIRD_PERSON,
    val shiftLock: Boolean = false,
    val rigType: AvatarRigType = AvatarRigType.R6,
    val masterVolume: Float = 0.8f,
    val audioPaused: Boolean = false,
    val avatarHealth: Float = 100f,
    val avatarMaxHealth: Float = 100f,
    val isSeated: Boolean = false,
    val isSwimming: Boolean = false,
    val telemetry: RenderTelemetry = RenderTelemetry(),
    val selectedInstance: RbxInstance? = null,
    val inspectorVersion: Int = 0,
    val consoleLogs: List<ConsoleEntry> = emptyList(),
    val chatMessages: List<ChatMessage> = emptyList(),
    val unreadChatCount: Int = 0,
    val leaderboardPlayers: List<LeaderboardPlayer> = listOf(LeaderboardPlayer("Player1", "Builder")),
    val networkSession: NetworkSessionState = NetworkSessionState(),
    val assetProgress: AssetFetchProgress = AssetFetchProgress(),
    val clockTime: Float = 14f,
    val shadowsEnabled: Boolean = true,
    val studsEnabled: Boolean = true,
    val graphicsQuality: GraphicsQuality = GraphicsQuality.HIGH,
    val fovDeg: Float = 70f,
    val scriptsPaused: Boolean = false,
    val screenGuis: List<RbxInstance> = emptyList(),
    val projectedBillboards: List<ProjectedBillboard> = emptyList(),
    val projectedSurfaceGuis: List<ProjectedSurfaceGui> = emptyList(),
    val backpackTools: List<ToolSlotUi> = emptyList(),
    val equippedToolId: String? = null,
    val activePrompt: ActivePromptUi? = null,
    val contextActions: List<ContextActionUi> = emptyList(),
    val guiRevision: Int = 0,
    val assetMissSummary: AssetMissSummary = AssetMissSummary(),
    val unimplementedApis: List<UnimplementedApiStat> = emptyList()
)

data class SimPhaseTimings(
    val physicsMs: Float = 0f,
    val luauMs: Float = 0f,
    val audioMs: Float = 0f,
    val snapshotMs: Float = 0f
)

class FrameTimingAccumulator {
    var hitchCount: Int = 0
        private set
    var lastHitchMs: Float = 0f
        private set
    var smoothFrameMs: Float = 0f
        private set
    var smoothGlMs: Float = 0f
        private set

    fun recordFrame(frameMs: Float, glMs: Float) {
        smoothFrameMs = if (smoothFrameMs == 0f) frameMs else smoothFrameMs * 0.85f + frameMs * 0.15f
        smoothGlMs = if (smoothGlMs == 0f) glMs else smoothGlMs * 0.85f + glMs * 0.15f
        if (frameMs > 33.3f) {
            hitchCount++
            lastHitchMs = frameMs
        }
    }
}

/**
 * Coordinates PhysicsWorld, LuauRuntime, RbxAssetManager, ParticleSystem, Camera, Picking, and RenderSnapshots.
 */
class EngineController(
    val place: RbxPlace,
    val assetManager: RbxAssetManager,
    initialMode: CameraMode = CameraMode.PLAY_THIRD_PERSON,
    initialShadows: Boolean = true,
    initialStuds: Boolean = true,
    initialFov: Float = 70f
) {

    private val physics = PhysicsWorld(place)
    private val particleSystem = ParticleSystem(place)
    private val beamTrailSystem = BeamTrailSystem(place)
    val audioEngine = RbxAudioEngine(assetManager)
    private val logSeq = AtomicLong(1L)
    private val chatSeq = AtomicLong(1L)

    private val _hudState = MutableStateFlow(
        EngineHudState(
            placeTitle = place.title,
            placeFormat = place.format,
            cameraMode = initialMode,
            rigType = place.avatarRigType,
            clockTime = place.lighting.clockTime,
            shadowsEnabled = initialShadows,
            studsEnabled = initialStuds,
            graphicsQuality = if (initialShadows) GraphicsQuality.HIGH else GraphicsQuality.LOW,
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

    private var lastViewWidth = 1
    private var lastViewHeight = 1
    private val lastViewProj = FloatArray(16)
    private val lastInvViewProj = FloatArray(16)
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
            synchronized(lock) {
                place.allParts.firstOrNull { it.id == partId }?.let { p ->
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
        assetManager.setGraphicsQuality(_hudState.value.graphicsQuality)
        val initialFocus = place.spawnLocations.firstOrNull()?.cframe?.position ?: physics.avatarPos
        assetManager.preparePlaceAssets(place, initialFocus)
        luauRuntime.startAllScripts()
        refreshPlayerGui()
        refreshTools()
        refreshContextActions()
        refreshDiagnostics()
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
        luauRuntime.fireJumpRequest()
    }

    fun equipOrToggleTool(toolId: String) {
        synchronized(lock) {
            audioEngine.playClick()
            luauRuntime.equipOrToggleTool(toolId)
        }
    }

    fun activateEquippedTool() {
        synchronized(lock) {
            luauRuntime.activateEquippedTool()
        }
    }

    fun triggerProximityPrompt(promptId: String) {
        synchronized(lock) {
            audioEngine.playClick()
            luauRuntime.fireProximityPrompt(promptId)
        }
    }

    fun triggerContextAction(actionName: String) {
        synchronized(lock) {
            audioEngine.playClick()
            luauRuntime.fireContextAction(actionName)
        }
    }

    fun fireUserInput(began: Boolean, keyName: String, isTouch: Boolean = false) {
        synchronized(lock) {
            luauRuntime.fireUserInput(began, keyName, isTouch)
        }
    }

    fun rotateCamera(deltaYawRad: Float, deltaPitchRad: Float) {
        synchronized(lock) {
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
        synchronized(lock) {
            if (_hudState.value.cameraMode == CameraMode.PLAY_THIRD_PERSON) {
                camDistance = (camDistance / scaleFactor).coerceIn(0.6f, 65f)
            }
        }
    }

    fun toggleCameraMode() {
        synchronized(lock) {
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
        synchronized(lock) {
            scriptsPaused = !scriptsPaused
            _hudState.update { it.copy(scriptsPaused = scriptsPaused) }
        }
    }

    fun respawnAvatar() {
        synchronized(lock) {
            physics.respawnAvatar()
        }
    }

    fun setClockTime(hour: Float) {
        synchronized(lock) {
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
        synchronized(lock) {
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
        audioEngine.playClick()
        luauRuntime.fireGuiButtonClick(guiId)
    }

    fun fireTextBoxFocused(guiId: String) {
        luauRuntime.fireTextBoxFocused(guiId)
    }

    fun updateTextBoxText(guiId: String, newText: String) {
        luauRuntime.updateTextBoxText(guiId, newText)
    }

    fun fireTextBoxFocusLost(guiId: String, enterPressed: Boolean) {
        luauRuntime.fireTextBoxFocusLost(guiId, enterPressed)
    }

    fun fireDragDetectorEvent(detectorId: String, eventName: String, deltaPx: com.example.rbx.model.Vec2) {
        luauRuntime.fireDragDetectorEvent(detectorId, eventName, deltaPx)
    }

    fun selectInstance(inst: RbxInstance?) {
        synchronized(lock) {
            selectedInstance = inst
            _hudState.update {
                it.copy(selectedInstance = inst, inspectorVersion = it.inspectorVersion + 1)
            }
        }
    }

    fun focusFreeCamOn(inst: RbxInstance) {
        if (!inst.isBasePart) return
        synchronized(lock) {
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
        synchronized(lock) {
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

    private fun rayPickClosestPartLocked(ray: Math3D.Ray): RbxInstance? {
        place.spatialIndex.ensureUpToDate(place)
        rayQueryScratch.clear()
        place.spatialIndex.queryRay(
            ray.origin.x, ray.origin.y, ray.origin.z,
            ray.direction.x, ray.direction.y, ray.direction.z,
            2500f,
            rayQueryScratch
        )
        var closestDist = Float.MAX_VALUE
        var hit: RbxInstance? = null
        for (i in rayQueryScratch.indices) {
            val part = rayQueryScratch[i]
            val toPart = part.cframe.position - ray.origin
            val tProj = toPart.dot(ray.direction)
            val rad = part.cachedBoundingRadius + 0.5f
            if (tProj < -rad) continue
            if (toPart.lengthSq() - tProj * tProj > rad * rad) continue
            val dist = Math3D.rayIntersectsObb(ray, part.cframe, part.size)
            if (dist != null && dist < closestDist) {
                closestDist = dist
                hit = part
            }
        }
        return hit
    }

    fun pickPartAtScreen(x: Float, y: Float) {
        synchronized(lock) {
            val ray = Math3D.screenPointToRay(x, y, lastViewWidth, lastViewHeight, lastInvViewProj)
            val hit = rayPickClosestPartLocked(ray)
            selectedInstance = hit
            _hudState.update {
                it.copy(selectedInstance = hit, inspectorVersion = it.inspectorVersion + 1)
            }
        }
    }

    fun handleViewportTap(x: Float, y: Float, isStudioPick: Boolean) {
        if (isStudioPick || _hudState.value.cameraMode == CameraMode.STUDIO_FREE_CAM) {
            pickPartAtScreen(x, y)
            return
        }
        synchronized(lock) {
            val ray = Math3D.screenPointToRay(x, y, lastViewWidth, lastViewHeight, lastInvViewProj)
            val hitPart = rayPickClosestPartLocked(ray)
            val detector = hitPart?.findFirstChildOfClass("ClickDetector")
                ?: hitPart?.parent?.takeIf { it.className == "Model" }?.findFirstChildOfClass("ClickDetector")
            if (detector != null && hitPart != null) {
                val distFromAvatar = (hitPart.cframe.position - physics.avatarPos).length()
                if (distFromAvatar <= detector.clickMaxDistance) {
                    audioEngine.playClick()
                    luauRuntime.fireClickDetector(detector.id)
                    return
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
        synchronized(lock) {
            lastViewWidth = width
            lastViewHeight = height
            System.arraycopy(viewProj, 0, lastViewProj, 0, 16)
            System.arraycopy(invViewProj, 0, lastInvViewProj, 0, 16)
        }
    }

    fun updateTelemetry(t: RenderTelemetry) {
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

            val projected = projectBillboardsLocked()
            val surfaceGuis = projectSurfaceGuisLocked()
            val nearestPrompt = findNearestActivePromptLocked()
            if (
                projected != hud.projectedBillboards ||
                surfaceGuis != hud.projectedSurfaceGuis ||
                nearestPrompt != hud.activePrompt ||
                physics.rigType != hud.rigType ||
                physics.isSeated != hud.isSeated ||
                physics.isSwimming != hud.isSwimming
            ) {
                _hudState.update {
                    it.copy(
                        projectedBillboards = projected,
                        projectedSurfaceGuis = surfaceGuis,
                        activePrompt = nearestPrompt,
                        rigType = physics.rigType,
                        isSeated = physics.isSeated,
                        isSwimming = physics.isSwimming
                    )
                }
            }
        }
    }

    private fun projectWorldToScreen(worldPos: Vec3): Pair<Float, Float>? {
        if (lastViewWidth <= 1 || lastViewHeight <= 1) return null
        worldTmp[0] = worldPos.x
        worldTmp[1] = worldPos.y
        worldTmp[2] = worldPos.z
        worldTmp[3] = 1f
        Matrix.multiplyMV(clipTmp, 0, lastViewProj, 0, worldTmp, 0)
        val w = clipTmp[3]
        if (w <= 0.05f) return null
        val ndcX = clipTmp[0] / w
        val ndcY = clipTmp[1] / w
        val sx = ((ndcX + 1f) * 0.5f) * lastViewWidth
        val sy = ((1f - ndcY) * 0.5f) * lastViewHeight
        if (sx < -180f || sx > lastViewWidth + 180f || sy < -180f || sy > lastViewHeight + 180f) {
            return null
        }
        return sx to sy
    }

    private fun findNearestActivePromptLocked(): ActivePromptUi? {
        if (lastViewWidth <= 1 || lastViewHeight <= 1) return null
        var bestPrompt: RbxInstance? = null
        var bestDist = Float.MAX_VALUE
        var bestPos = Vec3.ZERO

        for (prompt in place.proximityPrompts) {
            if (!prompt.promptEnabled) continue
            val host = prompt.parent ?: continue
            val pos = when {
                host.isBasePart -> host.cframe.position + Vec3(0f, host.size.y * 0.5f + 1.2f, 0f)
                host.className == "Model" -> {
                    val firstPart = host.children.firstOrNull { it.isBasePart } ?: continue
                    firstPart.cframe.position + Vec3(0f, firstPart.size.y * 0.5f + 1.2f, 0f)
                }
                else -> continue
            }
            val d = (pos - physics.avatarPos).length()
            if (d <= prompt.maxActivationDistance && d < bestDist) {
                bestDist = d
                bestPrompt = prompt
                bestPos = pos
            }
        }
        val prompt = bestPrompt ?: return null
        val (sx, sy) = projectWorldToScreen(bestPos) ?: return null
        return ActivePromptUi(
            promptId = prompt.id,
            actionText = prompt.actionText,
            objectText = prompt.objectText,
            holdDuration = prompt.holdDuration,
            keyboardKey = prompt.keyboardKeyCode,
            screenX = sx,
            screenY = sy,
            viewWidth = lastViewWidth,
            viewHeight = lastViewHeight
        )
    }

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
        if (lastViewWidth <= 1 || lastViewHeight <= 1) return emptyList()
        ensurePlayerGuiCacheLocked()
        if (place.surfaceGuis.isEmpty() && cachedPlayerSurfaceGuis.isEmpty()) return emptyList()
        val candidates = ArrayList<RbxInstance>()
        for (i in place.surfaceGuis.indices) {
            val d = place.surfaceGuis[i]
            if (d.guiEnabled) candidates.add(d)
        }
        for (i in cachedPlayerSurfaceGuis.indices) {
            val d = cachedPlayerSurfaceGuis[i]
            if (d.guiEnabled) candidates.add(d)
        }
        if (candidates.isEmpty()) return emptyList()
        val result = ArrayList<ProjectedSurfaceGui>(candidates.size)

        val camDir = (lastCamTarget - lastCamPos).normalized()
        val camRight = camDir.cross(Vec3.UP).normalized().let {
            if (it.lengthSq() < 1e-4f) Vec3(1f, 0f, 0f) else it
        }
        val camUp = camRight.cross(camDir).normalized()

        for (sg in candidates) {
            val targetPart = sg.adornee ?: sg.parent?.takeIf { it.isBasePart } ?: continue
            val half = targetPart.size * 0.5f
            val (localOffset, localU, localV, halfW, halfH) = when (sg.surfaceFace) {
                NormalId.Front -> arrayOf(Vec3(0f, 0f, -half.z - 0.04f), Vec3(-1f, 0f, 0f), Vec3(0f, -1f, 0f), half.x, half.y)
                NormalId.Back -> arrayOf(Vec3(0f, 0f, half.z + 0.04f), Vec3(1f, 0f, 0f), Vec3(0f, -1f, 0f), half.x, half.y)
                NormalId.Top -> arrayOf(Vec3(0f, half.y + 0.04f, 0f), Vec3(1f, 0f, 0f), Vec3(0f, 0f, 1f), half.x, half.z)
                NormalId.Bottom -> arrayOf(Vec3(0f, -half.y - 0.04f, 0f), Vec3(1f, 0f, 0f), Vec3(0f, 0f, -1f), half.x, half.z)
                NormalId.Right -> arrayOf(Vec3(half.x + 0.04f, 0f, 0f), Vec3(0f, 0f, -1f), Vec3(0f, -1f, 0f), half.z, half.y)
                NormalId.Left -> arrayOf(Vec3(-half.x - 0.04f, 0f, 0f), Vec3(0f, 0f, 1f), Vec3(0f, -1f, 0f), half.z, half.y)
            }
            val off = localOffset as Vec3
            val uLocal = localU as Vec3
            val vLocal = localV as Vec3
            val hw = halfW as Float
            val hh = halfH as Float

            val worldAnchor = targetPart.cframe.pointToWorldSpace(off)
            val worldNormal = targetPart.cframe.vectorToWorldSpace(sg.surfaceFace.localNormal).normalized()
            val toCam = (lastCamPos - worldAnchor).normalized()
            val alwaysOnTop = (sg.properties["AlwaysOnTop"] as? Boolean) == true
            if (!alwaysOnTop && worldNormal.dot(toCam) < 0.05f) continue

            val dist = (worldAnchor - lastCamPos).length()
            if (dist > sg.maxDistance || dist < 0.3f) continue
            val (sx, sy) = projectWorldToScreen(worldAnchor) ?: continue

            val worldU = targetPart.cframe.vectorToWorldSpace(uLocal).normalized()
            val worldV = targetPart.cframe.vectorToWorldSpace(vLocal).normalized()
            val pTL = projectWorldToScreen(worldAnchor - worldU * hw - worldV * hh)
            val pTR = projectWorldToScreen(worldAnchor + worldU * hw - worldV * hh)
            val pBL = projectWorldToScreen(worldAnchor - worldU * hw + worldV * hh)

            val (wPx, hPx, rotZDeg) = if (pTL != null && pTR != null && pBL != null) {
                val dxU = pTR.first - pTL.first
                val dyU = pTR.second - pTL.second
                val dxV = pBL.first - pTL.first
                val dyV = pBL.second - pTL.second
                val w = kotlin.math.hypot(dxU.toDouble(), dyU.toDouble()).toFloat().coerceIn(36f, lastViewWidth * 1.4f)
                val h = kotlin.math.hypot(dxV.toDouble(), dyV.toDouble()).toFloat().coerceIn(24f, lastViewHeight * 1.4f)
                val roll = Math.toDegrees(kotlin.math.atan2(dyU.toDouble(), dxU.toDouble())).toFloat()
                Triple(w, h, roll)
            } else {
                val fallbackScale = (30f / dist.coerceAtLeast(8f)).coerceIn(0.4f, 1.4f)
                Triple(180f * fallbackScale, 100f * fallbackScale, 0f)
            }

            // Compute face tilt angles relative to camera basis for 3D perspective graphicsLayer
            val nRight = worldNormal.dot(camRight)
            val nUp = worldNormal.dot(camUp)
            val nFwd = (-worldNormal).dot(camDir).coerceAtLeast(0.05f)
            val rotYDeg = (-Math.toDegrees(kotlin.math.atan2(nRight.toDouble(), nFwd.toDouble()))).toFloat().coerceIn(-68f, 68f)
            val rotXDeg = Math.toDegrees(kotlin.math.atan2(nUp.toDouble(), nFwd.toDouble())).toFloat().coerceIn(-68f, 68f)

            result.add(
                ProjectedSurfaceGui(
                    surfaceGui = sg,
                    screenX = sx,
                    screenY = sy,
                    widthPx = wPx,
                    heightPx = hPx,
                    rotationXDeg = rotXDeg,
                    rotationYDeg = rotYDeg,
                    rotationZDeg = rotZDeg,
                    viewWidth = lastViewWidth,
                    viewHeight = lastViewHeight,
                    distance = dist
                )
            )
        }
        result.sortByDescending { it.distance }
        return result
    }

    private fun projectBillboardsLocked(): List<ProjectedBillboard> {
        if (lastViewWidth <= 1 || lastViewHeight <= 1) return emptyList()
        ensurePlayerGuiCacheLocked()
        if (place.billboardGuis.isEmpty() && cachedPlayerBillboardGuis.isEmpty()) return emptyList()
        val candidates = ArrayList<RbxInstance>()
        for (i in place.billboardGuis.indices) {
            val d = place.billboardGuis[i]
            if (d.guiEnabled) candidates.add(d)
        }
        for (i in cachedPlayerBillboardGuis.indices) {
            val d = cachedPlayerBillboardGuis[i]
            if (d.guiEnabled) candidates.add(d)
        }
        if (candidates.isEmpty()) return emptyList()
        val result = ArrayList<ProjectedBillboard>(candidates.size)

        for (bb in candidates) {
            val targetPart = bb.adornee ?: bb.parent?.takeIf { it.isBasePart }
            val anchorPos = when {
                targetPart != null -> targetPart.cframe.position + bb.studsOffset
                bb.parent?.name == "Head" || bb.parent?.name == "HumanoidRootPart" ->
                    physics.avatarPos + Vec3(0f, 2.3f, 0f) + bb.studsOffset
                else -> continue
            }
            val dist = (anchorPos - lastCamPos).length()
            if (dist > bb.maxDistance || dist < 0.25f) continue

            val (sx, sy) = projectWorldToScreen(anchorPos) ?: continue
            result.add(
                ProjectedBillboard(
                    billboard = bb,
                    screenX = sx,
                    screenY = sy,
                    viewWidth = lastViewWidth,
                    viewHeight = lastViewHeight,
                    distance = dist
                )
            )
        }
        result.sortByDescending { it.distance }
        return result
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
            val aspect = (lastViewWidth.toFloat() / lastViewHeight.coerceAtLeast(1).toFloat()).coerceIn(0.45f, 2.8f)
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

            // 4.3 Cached ViewportFrames from PlayerGui
            ensurePlayerGuiCacheLocked()
            val viewportFrames = if (cachedPlayerViewportFrames.isEmpty()) {
                emptyList()
            } else {
                val activeVps = ArrayList<RbxInstance>(cachedPlayerViewportFrames.size)
                for (i in cachedPlayerViewportFrames.indices) {
                    val vp = cachedPlayerViewportFrames[i]
                    if (vp.guiVisible) activeVps.add(vp)
                }
                activeVps
            }

            // 4.3 Avoid copying LightingSettings every frame when unchanged
            if (cachedLightingSnapshot != place.lighting) {
                cachedLightingSnapshot = place.lighting.copy()
                lightingCopyCount++
            }

            val snapMs = (System.nanoTime() - snapStart) / 1_000_000f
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
                totalPartCount = place.allParts.size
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
        multiplayerManager.disconnect()
        luauRuntime.stop()
        audioEngine.release()
    }
}
