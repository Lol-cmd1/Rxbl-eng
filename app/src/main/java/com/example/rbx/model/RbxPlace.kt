package com.example.rbx.model

import com.example.rbx.engine.TerrainVoxelEngine
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

data class SurfaceTexInfo(
    val textureId: String,
    val studsPerTileU: Float,
    val studsPerTileV: Float,
    val offsetStudsU: Float,
    val offsetStudsV: Float,
    val faceToken: Int // -1 = whole part, 0..5 = NormalId token
)

data class LightingSettings(
    var clockTime: Float = 14.0f,
    var geographicLatitude: Float = 41.73f,
    var brightness: Float = 2.0f,
    var ambient: Color3 = Color3.fromRgb(70, 70, 70),
    var outdoorAmbient: Color3 = Color3.fromRgb(128, 128, 128),
    var fogColor: Color3 = Color3.fromRgb(192, 192, 192),
    var fogStart: Float = 180f,
    var fogEnd: Float = 1200f,
    var exposureCompensation: Float = 0f,
    var environmentSpecularScale: Float = 1.0f,
    var globalShadows: Boolean = true,
    var tintColor: Color3 = Color3.WHITE,
    var saturation: Float = 0f,
    var contrast: Float = 0f,
    var colorBrightness: Float = 0f,
    var bloomIntensity: Float = 0f,
    var blurSize: Float = 0f,
    var dofEnabled: Boolean = false,
    var dofFocusDistance: Float = 24f,
    var dofInFocusRadius: Float = 16f,
    var dofFarIntensity: Float = 0f,
    var dofNearIntensity: Float = 0f,
    var sunRaysIntensity: Float = 0f,
    var sunRaysSpread: Float = 0.4f,
    var atmoDensity: Float = 0f,
    var atmoOffset: Float = 0.25f,
    var atmoColor: Color3 = Color3.fromRgb(199, 199, 199),
    var atmoDecay: Color3 = Color3.fromRgb(106, 112, 125),
    var atmoGlare: Float = 0f,
    var atmoHaze: Float = 0f,
    var cloudsEnabled: Boolean = false,
    var cloudsCover: Float = 0.5f,
    var cloudsDensity: Float = 0.7f,
    var cloudsColor: Color3 = Color3.WHITE,
    var skyBk: String = "",
    var skyDn: String = "",
    var skyFt: String = "",
    var skyLf: String = "",
    var skyRt: String = "",
    var skyUp: String = ""
)

data class RbxPlace(
    val id: String,
    val title: String,
    val format: String, // "RBXL" or "RBXLX"
    val root: RbxInstance,
    val workspace: RbxInstance,
    val lightingInstance: RbxInstance,
    val lighting: LightingSettings,
    val allParts: MutableList<RbxInstance>,
    val scripts: List<RbxInstance>,
    val spawnLocations: List<RbxInstance>,
    val sounds: MutableList<RbxInstance> = mutableListOf(),
    val starterGui: RbxInstance? = null,
    val starterPack: RbxInstance? = null,
    val starterPlayer: RbxInstance? = null,
    val starterCharacter: RbxInstance? = null,
    val proximityPrompts: List<RbxInstance> = emptyList(),
    val particleEmitters: List<RbxInstance> = emptyList(),
    val constraints: MutableList<RbxInstance> = mutableListOf(),
    val beamsAndTrails: MutableList<RbxInstance> = mutableListOf(),
    val highlights: MutableList<RbxInstance> = mutableListOf(),
    val surfaceGuis: MutableList<RbxInstance> = mutableListOf(),
    val billboardGuis: MutableList<RbxInstance> = mutableListOf(),
    val audioListeners: MutableList<RbxInstance> = mutableListOf(),
    val audioEmitters: MutableList<RbxInstance> = mutableListOf(),
    val audioWires: MutableList<RbxInstance> = mutableListOf(),
    @Volatile var staticPhysicsRevision: Int = 1,
    @Volatile var staticVisualRevision: Int = 1,
    @Volatile var lightsRevision: Int = 1,
    @Volatile var highlightRevision: Int = 1,
    val avatarRigType: AvatarRigType = AvatarRigType.R6,
    val referencedAssetUrls: Set<String> = emptySet(),
    var gravity: Float = 196.2f,
    var fallenPartsDestroyHeight: Float = -500f,
    val terrainVoxelEngine: TerrainVoxelEngine = TerrainVoxelEngine(),
    val spatialIndex: com.example.rbx.engine.SpatialPartIndex = com.example.rbx.engine.SpatialPartIndex(),
    val registeredCollisionGroups: MutableSet<String> = Collections.synchronizedSet(linkedSetOf("Default")),
    val nonCollidableGroupPairs: MutableSet<String> = Collections.synchronizedSet(HashSet()),
    val warnings: List<String> = emptyList()
) {
    /**
     * Phase 5.3: O(1) ID-to-instance index maintained on load/add/remove so multiplayer sync
     * and runtime ID lookups never linearly scan 187k instances.
     */
    val instancesById: ConcurrentHashMap<String, RbxInstance> = ConcurrentHashMap(
        (allParts.size * 2).coerceAtLeast(128)
    )

    init {
        registerSubtree(root)
    }

    fun registerInstance(inst: RbxInstance) {
        instancesById[inst.id] = inst
    }

    fun unregisterInstance(inst: RbxInstance) {
        instancesById.remove(inst.id, inst)
    }

    fun registerSubtree(node: RbxInstance) {
        instancesById[node.id] = node
        val kids = node.children
        for (i in kids.indices) {
            registerSubtree(kids[i])
        }
    }

    fun unregisterSubtree(node: RbxInstance) {
        instancesById.remove(node.id, node)
        val kids = node.children
        for (i in kids.indices) {
            unregisterSubtree(kids[i])
        }
    }

    fun findInstanceById(id: String): RbxInstance? = instancesById[id]

    fun addPart(part: RbxInstance): Boolean {
        instancesById[part.id] = part
        return if (part !in allParts) allParts.add(part) else false
    }

    fun removePart(part: RbxInstance): Boolean {
        return allParts.remove(part)
    }

    fun collisionPairKey(g1: String, g2: String): String =
        if (g1 <= g2) "$g1\u0000$g2" else "$g2\u0000$g1"

    fun registerCollisionGroup(name: String) {
        val clean = name.trim().ifBlank { return }
        registeredCollisionGroups.add(clean)
    }

    fun unregisterCollisionGroup(name: String) {
        val clean = name.trim()
        if (clean.isBlank() || clean == "Default") return
        registeredCollisionGroups.remove(clean)
        nonCollidableGroupPairs.removeAll { key ->
            val parts = key.split('\u0000')
            parts.size == 2 && (parts[0] == clean || parts[1] == clean)
        }
    }

    fun isCollisionGroupRegistered(name: String): Boolean =
        name.trim() in registeredCollisionGroups

    fun getRegisteredCollisionGroups(): List<String> =
        registeredCollisionGroups.toList()

    fun areCollisionGroupsCollidable(g1: String, g2: String): Boolean =
        collisionPairKey(g1.ifBlank { "Default" }, g2.ifBlank { "Default" }) !in nonCollidableGroupPairs

    fun setCollisionGroupsCollidable(g1: String, g2: String, collidable: Boolean) {
        val a = g1.ifBlank { "Default" }
        val b = g2.ifBlank { "Default" }
        registeredCollisionGroups.add(a)
        registeredCollisionGroups.add(b)
        val k = collisionPairKey(a, b)
        if (collidable) nonCollidableGroupPairs.remove(k) else nonCollidableGroupPairs.add(k)
    }
}
