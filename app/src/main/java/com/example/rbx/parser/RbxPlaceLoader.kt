package com.example.rbx.parser

import com.example.rbx.model.AvatarRigType
import com.example.rbx.model.Color3
import com.example.rbx.model.LightingSettings
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxPlace
import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * Auto-detecting loader that parses either binary .rbxl or XML .rbxlx into a playable RbxPlace.
 */
object RbxPlaceLoader {

    fun load(id: String, title: String, input: InputStream): RbxPlace {
        val bytes = input.readBytes()
        val isBinary = RbxlBinaryParser.isBinaryRbxl(bytes)
        val format = if (isBinary) "RBXL" else "RBXLX"

        val (root, warnings) = if (isBinary) {
            val res = RbxlBinaryParser.parse(bytes)
            res.root to res.warnings
        } else {
            val res = RbxlxXmlParser.parse(ByteArrayInputStream(bytes))
            res.root to res.warnings
        }

        val workspace = root.findFirstChildOfClass("Workspace")
            ?: root.findFirstChild("Workspace")
            ?: RbxInstance("WS_AUTO", "Workspace", "Workspace").also { ws ->
                val topLevel = root.children.toList()
                for (child in topLevel) {
                    if (child.isBasePart || child.className == "Model" || child.className == "Folder") {
                        ws.addChild(child)
                    }
                }
                root.addChild(ws)
            }

        val lightingInstance = root.findFirstChildOfClass("Lighting")
            ?: root.findFirstChild("Lighting")
            ?: RbxInstance("LIGHT_AUTO", "Lighting", "Lighting").also { root.addChild(it) }

        val starterGui = root.findFirstChildOfClass("StarterGui") ?: root.findFirstChild("StarterGui")
        val starterPack = root.findFirstChildOfClass("StarterPack") ?: root.findFirstChild("StarterPack")
        val starterPlayer = root.findFirstChildOfClass("StarterPlayer") ?: root.findFirstChild("StarterPlayer")
        val starterCharacter = starterPlayer?.findFirstChild("StarterCharacter")

        val lighting = extractLightingSettings(lightingInstance)

        val allParts = mutableListOf<RbxInstance>()
        val spawnLocations = mutableListOf<RbxInstance>()
        val assetUrls = LinkedHashSet<String>()

        val surfaceGuis = mutableListOf<RbxInstance>()
        val billboardGuis = mutableListOf<RbxInstance>()

        for (node in workspace.getDescendants()) {
            if (node.isBasePart) {
                allParts.add(node)
                if (node.isSpawnLocation) spawnLocations.add(node)
            } else if (node.className == "SurfaceGui") {
                surfaceGuis.add(node)
            } else if (node.className == "BillboardGui") {
                billboardGuis.add(node)
            }
        }

        val serverStorage = root.findFirstChildOfClass("ServerStorage") ?: root.findFirstChild("ServerStorage")
        val replicatedStorage = root.findFirstChildOfClass("ReplicatedStorage") ?: root.findFirstChild("ReplicatedStorage")
        val replicatedFirst = root.findFirstChildOfClass("ReplicatedFirst") ?: root.findFirstChild("ReplicatedFirst")

        val sounds = mutableListOf<RbxInstance>()
        val scripts = mutableListOf<RbxInstance>()
        val proximityPrompts = mutableListOf<RbxInstance>()
        val particleEmitters = mutableListOf<RbxInstance>()
        val constraints = mutableListOf<RbxInstance>()
        val beamsAndTrails = mutableListOf<RbxInstance>()
        val highlights = mutableListOf<RbxInstance>()
        val audioListeners = mutableListOf<RbxInstance>()
        val audioEmitters = mutableListOf<RbxInstance>()
        val audioWires = mutableListOf<RbxInstance>()
        for (node in root.getDescendants()) {
            if (node.meshId.isNotBlank()) assetUrls.add(node.meshId)
            if (node.textureId.isNotBlank()) assetUrls.add(node.textureId)
            if (node.normalMapId.isNotBlank()) assetUrls.add(node.normalMapId)
            if (node.roughnessMapId.isNotBlank()) assetUrls.add(node.roughnessMapId)
            if (node.metalnessMapId.isNotBlank()) assetUrls.add(node.metalnessMapId)
            if (node.imageUrl.isNotBlank()) assetUrls.add(node.imageUrl)
            if (node.soundId.isNotBlank()) assetUrls.add(node.soundId)
            if (node.className == "Sky") {
                listOf(node.skyBk, node.skyDn, node.skyFt, node.skyLf, node.skyRt, node.skyUp)
                    .filter { it.isNotBlank() }.forEach { assetUrls.add(it) }
            }
            when (node.className) {
                "Sound" -> sounds.add(node)
                "AudioPlayer", "AudioDeviceInput" -> {
                    sounds.add(node)
                    audioEmitters.add(node)
                }
                "AudioEmitter" -> audioEmitters.add(node)
                "AudioListener" -> audioListeners.add(node)
                "Wire" -> audioWires.add(node)
                "ProximityPrompt" -> proximityPrompts.add(node)
                "ParticleEmitter" -> particleEmitters.add(node)
                "Beam", "Trail" -> beamsAndTrails.add(node)
                "Highlight" -> highlights.add(node)
                "WeldConstraint", "Weld", "ManualWeld", "Glue", "Snap", "Motor6D", "Rotate",
                "HingeConstraint", "RopeConstraint", "SpringConstraint",
                "BallSocketConstraint", "PrismaticConstraint", "CylindricalConstraint",
                "PlaneConstraint", "RigidConstraint", "RodConstraint", "TorsionSpringConstraint",
                "UniversalConstraint", "LineForce", "NoCollisionConstraint",
                "AlignPosition", "AlignOrientation", "LinearVelocity", "AngularVelocity",
                "BodyVelocity", "BodyForce", "BodyGyro", "BodyPosition", "BodyAngularVelocity",
                "VectorForce", "Torque" -> constraints.add(node)
                "Script", "LocalScript" -> {
                    val hasCode = node.scriptSource.isNotBlank() || node.scriptBytecode != null
                    if (!node.scriptDisabled && hasCode) {
                        val inStorage = node.isDescendantOf(serverStorage) ||
                            node.isDescendantOf(replicatedStorage) ||
                            node.isDescendantOf(lightingInstance)
                        // In 1:1 Roblox, Legacy (0) scripts inside ServerStorage/ReplicatedStorage/Lighting do not auto-run;
                        // modern Scripts/LocalScripts with explicit RunContext Server (1) or Client (2) DO execute.
                        val isExplicitRunContext = (node.runContext == 1 || node.runContext == 2)
                        if (!inStorage || isExplicitRunContext) {
                            scripts.add(node)
                        }
                    }
                }
            }
        }

        if (replicatedFirst != null) {
            val rfScripts = scripts.filter { it.isDescendantOf(replicatedFirst) }
            val otherScripts = scripts.filterNot { it.isDescendantOf(replicatedFirst) }
            scripts.clear()
            scripts.addAll(rfScripts)
            scripts.addAll(otherScripts)
        }

        val rigType = detectAvatarRigType(root, starterPlayer, starterCharacter)

        val gravity = (workspace.getRawProperty("Gravity") as? Number)?.toFloat() ?: 196.2f
        val fallenHeight = (workspace.getRawProperty("FallenPartsDestroyHeight") as? Number)?.toFloat() ?: -500f

        val place = RbxPlace(
            id = id,
            title = title,
            format = format,
            root = root,
            workspace = workspace,
            lightingInstance = lightingInstance,
            lighting = lighting,
            allParts = allParts,
            scripts = scripts,
            spawnLocations = spawnLocations,
            sounds = sounds,
            starterGui = starterGui,
            starterPack = starterPack,
            starterPlayer = starterPlayer,
            starterCharacter = starterCharacter,
            proximityPrompts = proximityPrompts,
            particleEmitters = particleEmitters,
            constraints = constraints,
            beamsAndTrails = beamsAndTrails,
            highlights = highlights,
            surfaceGuis = surfaceGuis,
            billboardGuis = billboardGuis,
            audioListeners = audioListeners,
            audioEmitters = audioEmitters,
            audioWires = audioWires,
            avatarRigType = rigType,
            referencedAssetUrls = assetUrls,
            gravity = gravity,
            fallenPartsDestroyHeight = fallenHeight,
            warnings = warnings
        )

        val terrainNode = workspace.findFirstChildOfClass("Terrain") ?: workspace.findFirstChild("Terrain")
        if (terrainNode != null) {
            (terrainNode.getRawProperty("MaterialColors") as? ByteArray)?.let {
                place.terrainVoxelEngine.parseMaterialColors(it)
            }
            (terrainNode.getRawProperty("SmoothGrid") as? ByteArray)?.let {
                place.terrainVoxelEngine.loadSmoothGrid(it)
            }
            terrainNode.findFirstChildOfClass("Clouds")?.let { c ->
                place.lighting.cloudsEnabled = c.cloudsEnabled
                place.lighting.cloudsCover = c.cloudsCover
                place.lighting.cloudsDensity = c.cloudsDensity
                place.lighting.cloudsColor = c.cloudsColor
            }
        }

        return place
    }

    private fun detectAvatarRigType(
        root: RbxInstance,
        starterPlayer: RbxInstance?,
        starterCharacter: RbxInstance?
    ): AvatarRigType {
        // 1. Explicit StarterCharacter bone check
        if (starterCharacter != null) {
            if (starterCharacter.findFirstChild("UpperTorso", true) != null ||
                starterCharacter.findFirstChild("LeftUpperArm", true) != null
            ) {
                return AvatarRigType.R15
            }
            val hum = starterCharacter.findFirstChildOfClass("Humanoid")
            val rigProp = hum?.getRawProperty("RigType")
            if (rigProp == 1 || rigProp?.toString()?.equals("R15", ignoreCase = true) == true) {
                return AvatarRigType.R15
            }
            if (starterCharacter.findFirstChild("Torso", true) != null) {
                return AvatarRigType.R6
            }
        }

        // 2. StarterPlayer properties (AvatarType / GameAvatarType / RigType)
        if (starterPlayer != null) {
            val spProps = starterPlayer.propertiesOrNull
            if (spProps != null) {
                val candidates = listOf(spProps["GameAvatarType"], spProps["AvatarType"], spProps["RigType"])
                for (c in candidates) {
                    if (c == 1 || c?.toString()?.contains("R15", ignoreCase = true) == true) {
                        return AvatarRigType.R15
                    }
                    if (c == 0 || c?.toString()?.equals("R6", ignoreCase = true) == true) {
                        return AvatarRigType.R6
                    }
                }
            }
            for (desc in starterPlayer.getDescendants()) {
                val r = desc.getRawProperty("RigType")
                if (r == 1 || r?.toString()?.equals("R15", ignoreCase = true) == true) return AvatarRigType.R15
                if (r == 0 || r?.toString()?.equals("R6", ignoreCase = true) == true) return AvatarRigType.R6
            }
        }

        // 3. Fallback heuristic: R15 NPCs/StarterPlayer hints vs classic R6
        val hasR15Model = root.getDescendants().any {
            it.className == "Humanoid" &&
                (it.getRawProperty("RigType") == 1 || it.getRawProperty("RigType")?.toString()?.equals("R15", ignoreCase = true) == true)
        }
        return if (hasR15Model) AvatarRigType.R15 else AvatarRigType.R6
    }

    private fun extractLightingSettings(inst: RbxInstance): LightingSettings {
        val props = inst.properties
        val clockTime = (props["ClockTime"] as? Number)?.toFloat()
            ?: parseTimeOfDay(props["TimeOfDay"] as? String)
            ?: 14.0f
        val settings = LightingSettings(
            clockTime = clockTime,
            geographicLatitude = (props["GeographicLatitude"] as? Number)?.toFloat() ?: 41.73f,
            brightness = (props["Brightness"] as? Number)?.toFloat() ?: 2.0f,
            ambient = (props["Ambient"] as? Color3) ?: Color3.fromRgb(70, 70, 70),
            outdoorAmbient = (props["OutdoorAmbient"] as? Color3) ?: Color3.fromRgb(128, 128, 128),
            fogColor = (props["FogColor"] as? Color3) ?: Color3.fromRgb(192, 192, 192),
            fogStart = (props["FogStart"] as? Number)?.toFloat() ?: 220f,
            fogEnd = (props["FogEnd"] as? Number)?.toFloat() ?: 1400f,
            exposureCompensation = (props["ExposureCompensation"] as? Number)?.toFloat() ?: 0f,
            environmentSpecularScale = (props["EnvironmentSpecularScale"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 1f,
            globalShadows = (props["GlobalShadows"] as? Boolean) ?: true
        )
        for (child in inst.children) {
            when (child.className) {
                "ColorCorrectionEffect" -> if (child.lightEnabled) {
                    settings.tintColor = child.ccTintColor
                    settings.saturation = child.ccSaturation
                    settings.contrast = child.ccContrast
                    settings.colorBrightness = child.ccBrightness
                }
                "BloomEffect" -> if (child.lightEnabled) {
                    settings.bloomIntensity = child.lightBrightness
                }
                "BlurEffect" -> if (child.lightEnabled) {
                    settings.blurSize = child.blurSize
                }
                "DepthOfFieldEffect" -> if (child.lightEnabled) {
                    settings.dofEnabled = true
                    settings.dofFocusDistance = child.dofFocusDistance
                    settings.dofInFocusRadius = child.dofInFocusRadius
                    settings.dofFarIntensity = child.dofFarIntensity
                    settings.dofNearIntensity = child.dofNearIntensity
                }
                "SunRaysEffect" -> if (child.lightEnabled) {
                    settings.sunRaysIntensity = child.sunRaysIntensity
                    settings.sunRaysSpread = child.sunRaysSpread
                }
                "Atmosphere" -> {
                    settings.atmoDensity = child.atmoDensity
                    settings.atmoOffset = child.atmoOffset
                    settings.atmoColor = child.atmoColor
                    settings.atmoDecay = child.atmoDecay
                    settings.atmoGlare = child.atmoGlare
                    settings.atmoHaze = child.atmoHaze
                }
                "Sky" -> {
                    settings.skyBk = child.skyBk
                    settings.skyDn = child.skyDn
                    settings.skyFt = child.skyFt
                    settings.skyLf = child.skyLf
                    settings.skyRt = child.skyRt
                    settings.skyUp = child.skyUp
                }
                "Clouds" -> {
                    settings.cloudsEnabled = child.cloudsEnabled
                    settings.cloudsCover = child.cloudsCover
                    settings.cloudsDensity = child.cloudsDensity
                    settings.cloudsColor = child.cloudsColor
                }
            }
        }
        return settings
    }

    private fun parseTimeOfDay(tod: String?): Float? {
        if (tod.isNullOrBlank()) return null
        val parts = tod.trim().split(":")
        if (parts.size < 2) return null
        val h = parts[0].toFloatOrNull() ?: return null
        val m = parts[1].toFloatOrNull() ?: 0f
        val s = parts.getOrNull(2)?.toFloatOrNull() ?: 0f
        return (h + m / 60f + s / 3600f).coerceIn(0f, 24f)
    }
}
