package com.example.rbx.engine

import com.example.rbx.model.AvatarRigType
import com.example.rbx.model.Color3
import com.example.rbx.model.LightingSettings
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.Vec3

internal class CameraMatricesSnapshot(
    val width: Int,
    val height: Int,
    val viewProj: FloatArray,
    val invViewProj: FloatArray
)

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
    val totalPartCount: Int,
    val viewportFrameParts: Map<String, List<RbxInstance>> = emptyMap(),
    val terrainChunkMeshes: List<TerrainVoxelEngine.TerrainChunkMesh> = emptyList(),
    val terrainMeshVersion: Int = 0,
    val snapshotTimeNs: Long = 0L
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
    val unimplementedApis: List<UnimplementedApiStat> = emptyList(),
    val simExceptionCount: Int = 0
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
