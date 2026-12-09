package com.example.rbx.engine

import com.example.rbx.model.CFrame
import com.example.rbx.model.Color3
import com.example.rbx.model.ColorSequence
import com.example.rbx.model.NormalId
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxMaterial
import com.example.rbx.model.RbxRect
import com.example.rbx.model.UDim
import com.example.rbx.model.UDim2
import com.example.rbx.model.Vec2
import com.example.rbx.model.Vec3

private fun RbxInstance.isLightClass(): Boolean =
    className == "PointLight" || className == "SpotLight" || className == "SurfaceLight"

internal fun LuauRuntime.destroyRbxInstance(obj: RbxInstance) {
    val wasGui = obj.isGuiElement || isDescendantOf(obj, playerGuiFolder)
    val oldParent = obj.parent
    oldParent?.children?.remove(obj)
    obj.parent = null
    if (place.allParts.remove(obj)) {
        place.staticPhysicsRevision++
        if (place.highlights.isNotEmpty()) place.highlightRevision++
    }
    if (obj.isLightClass()) place.lightsRevision++
    place.constraints.remove(obj)
    place.beamsAndTrails.remove(obj)
    if (place.highlights.remove(obj)) place.highlightRevision++
    place.surfaceGuis.remove(obj)
    place.billboardGuis.remove(obj)
    place.sounds.remove(obj)
    place.audioListeners.remove(obj)
    place.audioEmitters.remove(obj)
    place.audioWires.remove(obj)
    if (obj.className == "Humanoid") {
        workspaceNpcHumanoids.remove(obj)
        activeNpcMoves.remove(obj.id)
        npcLastHealth.remove(obj.id)
    }
    val descendants = obj.getDescendants()
    for (d in descendants) {
        if (place.allParts.remove(d)) {
            place.staticPhysicsRevision++
            if (place.highlights.isNotEmpty()) place.highlightRevision++
        }
        if (d.isLightClass()) place.lightsRevision++
        if (d.className == "Humanoid") {
            workspaceNpcHumanoids.remove(d)
            activeNpcMoves.remove(d.id)
            npcLastHealth.remove(d.id)
        }
        place.constraints.remove(d)
        place.beamsAndTrails.remove(d)
        if (place.highlights.remove(d)) place.highlightRevision++
        place.surfaceGuis.remove(d)
        place.billboardGuis.remove(d)
        place.sounds.remove(d)
        place.audioListeners.remove(d)
        place.audioEmitters.remove(d)
        place.audioWires.remove(d)
    }
    if (oldParent != null) {
        dispatchSignalList(childRemovedListeners[oldParent.id], listOf(obj), oldParent.name)
        var anc: RbxInstance? = oldParent
        while (anc != null) {
            dispatchSignalList(descendantRemovingListeners[anc.id], listOf(obj), anc.name)
            anc = anc.parent
        }
    }
    dispatchSignalList(ancestryChangedListeners[obj.id], listOf(obj, null), obj.name)
    for (d in descendants) {
        dispatchSignalList(ancestryChangedListeners[d.id], listOf(obj, null), d.name)
    }
    if (wasGui) notifyGuiChanged()
}

internal suspend fun LuauRuntime.setProperty(obj: Any?, key: Any?, value: Any?) {
    val k = key?.toString() ?: return
    if (obj is LuauSharedTable) {
        obj.set(key, value)
        return
    }
    when (obj) {
        is MutableMap<*, *> -> {
            if (obj in frozenTables) {
                throw IllegalStateException("attempt to modify a readonly table")
            }
            val niMeta = metatables[obj]?.get("__newindex")
            if (niMeta != null && !obj.containsKey(key)) {
                when (niMeta) {
                    is MutableMap<*, *> -> {
                        @Suppress("UNCHECKED_CAST")
                        (niMeta as MutableMap<Any?, Any?>)[key] = value
                    }
                    else -> callCallable(niMeta, listOf(obj, key, value))
                }
                return
            }
            @Suppress("UNCHECKED_CAST")
            (obj as MutableMap<Any?, Any?>)[key] = value
        }
        is RaycastParamsProxy -> when (k) {
            "FilterDescendantsInstances" -> {
                obj.filterList.clear()
                val tbl = value as? Map<*, *>
                tbl?.values?.forEach { v -> if (v is RbxInstance) obj.filterList.add(v) }
            }
            "FilterType" -> {
                val s = value?.toString() ?: "Exclude"
                obj.isInclude = s.contains("Include", ignoreCase = true) || s.contains("White", ignoreCase = true)
            }
            "CollisionGroup" -> obj.collisionGroup = value?.toString() ?: "Default"
        }
        is OverlapParamsProxy -> when (k) {
            "FilterDescendantsInstances" -> {
                obj.filterList.clear()
                val tbl = value as? Map<*, *>
                tbl?.values?.forEach { v -> if (v is RbxInstance) obj.filterList.add(v) }
            }
            "FilterType" -> {
                val s = value?.toString() ?: "Exclude"
                obj.isInclude = s.contains("Include", ignoreCase = true) || s.contains("White", ignoreCase = true)
            }
            "MaxParts" -> obj.maxParts = ((value as? Number)?.toInt() ?: 0).coerceAtLeast(0)
            "CollisionGroup" -> obj.collisionGroup = value?.toString() ?: "Default"
        }
        is LuauRuntime.CameraProxy -> when (k) {
            "CFrame" -> if (value is CFrame) obj.customCFrame = value
            "FieldOfView" -> obj.fieldOfView = ((value as? Number)?.toFloat() ?: 70f).coerceIn(10f, 120f)
        }
        is LightingServiceProxy -> when (k) {
            "ClockTime" -> place.lighting.clockTime = ((value as? Number)?.toFloat() ?: 14f) % 24f
            "Brightness" -> place.lighting.brightness = (value as? Number)?.toFloat() ?: 2f
            "FogStart" -> place.lighting.fogStart = (value as? Number)?.toFloat() ?: 200f
            "FogEnd" -> place.lighting.fogEnd = (value as? Number)?.toFloat() ?: 1200f
            "FogColor" -> if (value is Color3) place.lighting.fogColor = value
        }
        is MarketplaceServiceProxy -> when (k) {
            "ProcessReceipt" -> {
                processReceiptHandler = { callArgs -> callCallable(value, callArgs) }
            }
        }
        is LuauRuntime.HumanoidProxy -> {
            handleHumanoidSet(localCharHumanoid, k, value)
        }
        is LuauRuntime.AnimationTrackProxy -> when (k) {
            "Looped" -> obj.state.looped = (value as? Boolean) ?: true
            "Priority" -> obj.state.priority = (value as? Number)?.toInt() ?: obj.state.priority
            "TimePosition" -> obj.state.timePosition = ((value as? Number)?.toFloat() ?: 0f).coerceIn(0f, obj.state.length)
        }
        is RbxInstance -> {
            if (obj.className == "Humanoid" && handleHumanoidSet(obj, k, value)) {
                val propKey = "${obj.id}:$k"
                if (propChangedListeners.containsKey(propKey)) {
                    dispatchSignalList(propChangedListeners[propKey], emptyList(), obj.name)
                }
                dispatchSignalList(instanceChangedListeners[obj.id], listOf(k), obj.name)
                return
            }
            when (k) {
                "Name" -> {
                    obj.name = value?.toString() ?: obj.name
                    syncLeaderstatsIfNeeded()
                }
                "Gravity" -> if (obj === place.workspace) {
                    place.gravity = ((value as? Number)?.toFloat() ?: 196.2f).coerceIn(0f, 1000f)
                }
                "FallenPartsDestroyHeight" -> if (obj === place.workspace) {
                    place.fallenPartsDestroyHeight = (value as? Number)?.toFloat() ?: -500f
                }
                "StreamingEnabled" -> if (obj === place.workspace) {
                    streamingEnabled = (value as? Boolean) ?: true
                }
                "StreamingMinRadius" -> if (obj === place.workspace) {
                    streamingMinRadius = ((value as? Number)?.toFloat() ?: 64f).coerceAtLeast(16f)
                }
                "StreamingTargetRadius" -> if (obj === place.workspace) {
                    streamingTargetRadius = ((value as? Number)?.toFloat() ?: 1024f).coerceAtLeast(64f)
                }
                "PrimaryPart" -> if (obj.className == "Model") {
                    obj.primaryPart = value as? RbxInstance
                }
                "WorldPivot" -> if (obj.className == "Model" && value is CFrame) {
                    obj.worldPivot = value
                }
                "PivotOffset" -> if (value is CFrame) obj.pivotOffset = value
                "Value" -> {
                    if (obj.className == "KeyframeMarker") {
                        obj.markerValue = luaToString(value)
                    } else {
                        obj.valueData = value
                        syncLeaderstatsIfNeeded()
                    }
                }
                "OnServerInvoke" -> {
                    remoteServerInvokeHandlers[obj.id] = { callArgs -> callCallable(value, callArgs) }
                }
                "OnClientInvoke" -> {
                    remoteClientInvokeHandlers[obj.id] = { callArgs -> callCallable(value, callArgs) }
                }
                "OnInvoke" -> {
                    if (value == null) bindableInvokeHandlers.remove(obj.id)
                    else bindableInvokeHandlers[obj.id] = { callArgs -> callCallable(value, callArgs) }
                }
                "Parent" -> {
                    val p = value as? RbxInstance
                    if (p != null) {
                        attachInstanceToParent(obj, p)
                    } else {
                        val wasGui = obj.isGuiElement || isDescendantOf(obj, playerGuiFolder)
                        val oldParent = obj.parent
                        oldParent?.children?.remove(obj)
                        obj.parent = null
                        if (place.allParts.remove(obj)) {
                            place.staticPhysicsRevision++
                            if (place.highlights.isNotEmpty()) place.highlightRevision++
                        }
                        if (obj.isLightClass()) place.lightsRevision++
                        place.constraints.remove(obj)
                        place.beamsAndTrails.remove(obj)
                        if (place.highlights.remove(obj)) place.highlightRevision++
                        place.surfaceGuis.remove(obj)
                        place.billboardGuis.remove(obj)
                        place.sounds.remove(obj)
                        place.audioListeners.remove(obj)
                        place.audioEmitters.remove(obj)
                        place.audioWires.remove(obj)
                        if (obj.children.isNotEmpty()) {
                            for (d in obj.getDescendants()) {
                                if (place.allParts.remove(d)) {
                                    place.staticPhysicsRevision++
                                    if (place.highlights.isNotEmpty()) place.highlightRevision++
                                }
                                if (d.isLightClass()) place.lightsRevision++
                                place.constraints.remove(d)
                                place.beamsAndTrails.remove(d)
                                if (place.highlights.remove(d)) place.highlightRevision++
                                place.surfaceGuis.remove(d)
                                place.billboardGuis.remove(d)
                                place.sounds.remove(d)
                                place.audioListeners.remove(d)
                                place.audioEmitters.remove(d)
                                place.audioWires.remove(d)
                            }
                        }
                        if (oldParent != null) {
                            dispatchSignalList(childRemovedListeners[oldParent.id], listOf(obj), oldParent.name)
                            var anc: RbxInstance? = oldParent
                            while (anc != null) {
                                dispatchSignalList(descendantRemovingListeners[anc.id], listOf(obj), anc.name)
                                anc = anc.parent
                            }
                        }
                        dispatchSignalList(ancestryChangedListeners[obj.id], listOf(obj, null), obj.name)
                        if (wasGui) notifyGuiChanged()
                        syncLeaderstatsIfNeeded()
                    }
                }
                "Position" -> if (obj.isGuiElement && value is UDim2) {
                    obj.guiPosition = value
                    notifyGuiChanged()
                } else if (value is Vec3) {
                    if (obj.className in setOf("BodyPosition", "AlignPosition", "Explosion")) {
                        obj.moverTargetPos = value
                    } else {
                        obj.cframe = obj.cframe.copy(position = value)
                        if (obj.isBasePart && obj.anchored) place.staticPhysicsRevision++
                        if (obj === localCharHrp) {
                            physics.teleportAvatarTo(value)
                            syncLocalCharacterModel()
                        }
                    }
                }
                "CFrame" -> if (value is CFrame) {
                    if (obj.className in setOf("BodyGyro", "AlignOrientation")) {
                        obj.moverTargetCFrame = value
                    } else {
                        obj.cframe = value
                        if (obj.isBasePart && obj.anchored) place.staticPhysicsRevision++
                        if (obj === localCharHrp) {
                            physics.teleportAvatarTo(value.position)
                            syncLocalCharacterModel()
                        }
                    }
                }
                "Orientation" -> if (value is Vec3) {
                    val cf = CFrame.fromOrientationYXZ(
                        Math.toRadians(value.x.toDouble()).toFloat(),
                        Math.toRadians(value.y.toDouble()).toFloat(),
                        Math.toRadians(value.z.toDouble()).toFloat()
                    )
                    obj.cframe = cf.copy(position = obj.cframe.position)
                    if (obj.isBasePart && obj.anchored) place.staticPhysicsRevision++
                }
                "Transform" -> if (value is CFrame) {
                    obj.motorTransform = value
                    if (isDescendantOf(obj, localCharacterModel)) {
                        physics.syncRigFromPhysics(0f)
                    } else {
                        obj.findFirstAncestorOfClass("Model")?.let { CharacterRigBuilder.solveNpcModelMotors(it, 0f) }
                    }
                }
                "DesiredAngle" -> obj.desiredAngle = (value as? Number)?.toFloat() ?: 0f
                "CurrentAngle" -> {
                    obj.currentAngle = (value as? Number)?.toFloat() ?: 0f
                    obj.motorTransform = CFrame.fromAnglesXYZ(obj.currentAngle, 0f, 0f)
                }
                "MaxVelocity" -> obj.maxVelocity = ((value as? Number)?.toFloat() ?: 0.1f).coerceAtLeast(0f)
                "ShirtTemplate", "PantsTemplate", "Graphic" -> {
                    obj.textureId = value?.toString() ?: ""
                    refreshAppearanceIfCharacterMember(obj)
                }
                "MeshId" -> {
                    obj.meshId = value?.toString() ?: ""
                    obj.invalidateVisualCache()
                    refreshAppearanceIfCharacterMember(obj)
                }
                "OverlayTextureId", "BaseTextureId" -> {
                    obj.textureId = value?.toString() ?: ""
                    obj.invalidateVisualCache()
                    refreshAppearanceIfCharacterMember(obj)
                }
                "BodyPart" -> {
                    if (obj.className == "CharacterMesh") {
                        obj.characterMeshBodyPart = value?.toString()?.substringAfterLast('.') ?: "Torso"
                        refreshAppearanceIfCharacterMember(obj)
                    } else {
                        obj.properties[k] = value
                    }
                }
                "AttachmentPoint" -> if (value is CFrame) {
                    obj.attachmentPoint = value
                    refreshAppearanceIfCharacterMember(obj)
                }
                "HeadColor3" -> if (value is Color3) {
                    obj.headColor3 = value
                    refreshAppearanceIfCharacterMember(obj)
                }
                "TorsoColor3" -> if (value is Color3) {
                    obj.torsoColor3 = value
                    refreshAppearanceIfCharacterMember(obj)
                }
                "LeftArmColor3" -> if (value is Color3) {
                    obj.leftArmColor3 = value
                    refreshAppearanceIfCharacterMember(obj)
                }
                "RightArmColor3" -> if (value is Color3) {
                    obj.rightArmColor3 = value
                    refreshAppearanceIfCharacterMember(obj)
                }
                "LeftLegColor3" -> if (value is Color3) {
                    obj.leftLegColor3 = value
                    refreshAppearanceIfCharacterMember(obj)
                }
                "RightLegColor3" -> if (value is Color3) {
                    obj.rightLegColor3 = value
                    refreshAppearanceIfCharacterMember(obj)
                }
                "HeadColor" -> if (obj.className == "BodyColors") {
                    obj.headColor3 = (value as? Color3) ?: RbxBrickColor.fromAny(value).color
                    refreshAppearanceIfCharacterMember(obj)
                } else {
                    obj.properties[k] = value
                }
                "TorsoColor" -> if (obj.className == "BodyColors") {
                    obj.torsoColor3 = (value as? Color3) ?: RbxBrickColor.fromAny(value).color
                    refreshAppearanceIfCharacterMember(obj)
                } else {
                    obj.properties[k] = value
                }
                "LeftArmColor" -> if (obj.className == "BodyColors") {
                    obj.leftArmColor3 = (value as? Color3) ?: RbxBrickColor.fromAny(value).color
                    refreshAppearanceIfCharacterMember(obj)
                } else {
                    obj.properties[k] = value
                }
                "RightArmColor" -> if (obj.className == "BodyColors") {
                    obj.rightArmColor3 = (value as? Color3) ?: RbxBrickColor.fromAny(value).color
                    refreshAppearanceIfCharacterMember(obj)
                } else {
                    obj.properties[k] = value
                }
                "LeftLegColor" -> if (obj.className == "BodyColors") {
                    obj.leftLegColor3 = (value as? Color3) ?: RbxBrickColor.fromAny(value).color
                    refreshAppearanceIfCharacterMember(obj)
                } else {
                    obj.properties[k] = value
                }
                "RightLegColor" -> if (obj.className == "BodyColors") {
                    obj.rightLegColor3 = (value as? Color3) ?: RbxBrickColor.fromAny(value).color
                    refreshAppearanceIfCharacterMember(obj)
                } else {
                    obj.properties[k] = value
                }
                "AnimationId" -> obj.animationId = value?.toString() ?: ""
                "Time" -> obj.keyframeTime = ((value as? Number)?.toFloat() ?: 0f).coerceAtLeast(0f)
                "Loop" -> obj.animLoop = (value as? Boolean) ?: true
                "Priority" -> obj.animPriority = (value as? Number)?.toInt() ?: 2
                "Weight" -> obj.poseWeight = ((value as? Number)?.toFloat() ?: 1f).coerceIn(0f, 10f)
                "Throttle", "ThrottleFloat" -> obj.throttleFloat = ((value as? Number)?.toFloat() ?: 0f).coerceIn(-1f, 1f)
                "Steer", "SteerFloat" -> obj.steerFloat = ((value as? Number)?.toFloat() ?: 0f).coerceIn(-1f, 1f)
                "MaxSpeed" -> obj.maxSpeed = ((value as? Number)?.toFloat() ?: 25f).coerceIn(1f, 300f)
                "Torque" -> obj.torque = ((value as? Number)?.toFloat() ?: 10f).coerceIn(0.1f, 500f)
                "TurnSpeed" -> obj.turnSpeed = ((value as? Number)?.toFloat() ?: 1f).coerceIn(0.1f, 20f)
                "MaxForce" -> when (value) {
                    is Vec3 -> obj.maxForce = value
                    is Number -> {
                        val f = value.toFloat()
                        obj.maxForce = Vec3(f, f, f)
                    }
                }
                "MaxTorque" -> when (value) {
                    is Vec3 -> obj.maxForce = value
                    is Number -> {
                        val f = value.toFloat()
                        obj.motorMaxTorque = f
                        if (obj.className in setOf("BodyGyro", "BodyAngularVelocity")) {
                            obj.maxForce = Vec3(f, f, f)
                        }
                    }
                }
                "P" -> obj.springStiffness = (value as? Number)?.toFloat() ?: obj.springStiffness
                "D" -> obj.springDamping = (value as? Number)?.toFloat() ?: obj.springDamping
                "BlastRadius" -> obj.lightRange = ((value as? Number)?.toFloat() ?: 4f).coerceAtLeast(0f)
                "BlastPressure" -> obj.motorMaxTorque = (value as? Number)?.toFloat() ?: 500000f
                "DestroyJointRadiusPercent" -> obj.properties["DestroyJointRadiusPercent"] = (value as? Number)?.toDouble() ?: 1.0
                "Opacity" -> obj.properties["Opacity"] = (value as? Number)?.toDouble() ?: 0.5
                "RiseVelocity" -> obj.properties["RiseVelocity"] = (value as? Number)?.toDouble() ?: 1.0
                "Size" -> when {
                    obj.isGuiElement && value is UDim2 -> {
                        obj.guiSize = value
                        notifyGuiChanged()
                    }
                    obj.className == "BlurEffect" -> {
                        obj.blurSize = ((value as? Number)?.toFloat() ?: 8f).coerceIn(0f, 32f)
                        if (obj.lightEnabled) place.lighting.blurSize = obj.blurSize
                    }
                    obj.className == "Smoke" -> {
                        obj.particleSize = ((value as? Number)?.toFloat() ?: 1f).coerceIn(0.1f, 100f)
                    }
                    value is Vec3 -> {
                        obj.size = value
                        obj.cachedBoundingRadius = value.length() * 0.5f
                        if (obj.isBasePart && obj.anchored) place.staticPhysicsRevision++
                    }
                }
                "Velocity", "AssemblyLinearVelocity" -> if (value is Vec3) {
                    if (obj.className in setOf("LinearVelocity", "BodyVelocity")) {
                        obj.moverVelocity = value
                    } else {
                        obj.velocity = value
                    }
                }
                "RotVelocity", "AssemblyAngularVelocity" -> if (value is Vec3) obj.rotVelocity = value
                "Part0" -> {
                    obj.part0 = value as? RbxInstance
                    obj.weldRelCFrame = null
                }
                "Part1" -> {
                    obj.part1 = value as? RbxInstance
                    obj.weldRelCFrame = null
                }
                "Attachment0" -> obj.attachment0 = value as? RbxInstance
                "Attachment1" -> obj.attachment1 = value as? RbxInstance
                "C0" -> if (value is CFrame) obj.c0 = value
                "C1" -> if (value is CFrame) obj.c1 = value
                "ActuatorType" -> obj.actuatorType = value?.toString() ?: "None"
                "AngularVelocity" -> if (value is Vec3) {
                    obj.angularVelocityVec = value
                } else {
                    obj.angularVelocityScalar = (value as? Number)?.toFloat() ?: 0f
                }
                "Length" -> obj.ropeLength = ((value as? Number)?.toFloat() ?: 10f).coerceAtLeast(0.1f)
                "Stiffness" -> obj.springStiffness = (value as? Number)?.toFloat() ?: 180f
                "Damping" -> obj.springDamping = (value as? Number)?.toFloat() ?: 14f
                "FreeLength" -> obj.springFreeLength = ((value as? Number)?.toFloat() ?: 6f).coerceAtLeast(0.1f)
                "VectorVelocity" -> if (value is Vec3) obj.moverVelocity = value
                "Force" -> if (value is Vec3) obj.moverForce = value
                "Angle" -> {
                    obj.lightAngle = ((value as? Number)?.toFloat() ?: 90f).coerceIn(1f, 180f)
                    if (obj.isLightClass()) place.lightsRevision++
                }
                "Face" -> when (obj.className) {
                    "SurfaceGui" -> {
                        obj.surfaceFace = NormalId.fromAny(value)
                        notifyGuiChanged()
                    }
                    "HumanoidDescription" -> {
                        obj.properties["Face"] = value
                    }
                    else -> {
                        obj.lightFace = NormalId.fromAny(value)
                        if (obj.isLightClass()) place.lightsRevision++
                    }
                }
                "Density" -> {
                    val d = (value as? Number)?.toFloat() ?: 0.3f
                    when (obj.className) {
                        "Atmosphere" -> {
                            obj.atmoDensity = d.coerceIn(0f, 1f)
                            place.lighting.atmoDensity = obj.atmoDensity
                        }
                        "Clouds" -> {
                            obj.cloudsDensity = d.coerceIn(0f, 1f)
                            place.lighting.cloudsDensity = obj.cloudsDensity
                        }
                        else -> obj.density = d.coerceIn(0.05f, 100f)
                    }
                }
                "Cover" -> {
                    obj.cloudsCover = ((value as? Number)?.toFloat() ?: 0.5f).coerceIn(0f, 1f)
                    place.lighting.cloudsCover = obj.cloudsCover
                }
                "Offset" -> if (obj.className == "Atmosphere") {
                    obj.atmoOffset = ((value as? Number)?.toFloat() ?: 0.25f).coerceIn(0f, 1f)
                    place.lighting.atmoOffset = obj.atmoOffset
                }
                "Haze" -> {
                    obj.atmoHaze = ((value as? Number)?.toFloat() ?: 0f).coerceIn(0f, 10f)
                    place.lighting.atmoHaze = obj.atmoHaze
                }
                "Glare" -> {
                    obj.atmoGlare = ((value as? Number)?.toFloat() ?: 0f).coerceIn(0f, 10f)
                    place.lighting.atmoGlare = obj.atmoGlare
                }
                "Spread" -> {
                    obj.sunRaysSpread = ((value as? Number)?.toFloat() ?: 0.4f).coerceIn(0.05f, 1f)
                    place.lighting.sunRaysSpread = obj.sunRaysSpread
                }
                "FillColor" -> if (value is Color3) {
                    obj.highlightFillColor = value
                    if (obj.className == "Highlight") place.highlightRevision++
                }
                "OutlineColor" -> if (value is Color3) {
                    obj.highlightOutlineColor = value
                    if (obj.className == "Highlight") place.highlightRevision++
                }
                "FillTransparency" -> {
                    obj.highlightFillTransparency = ((value as? Number)?.toFloat() ?: 0.5f).coerceIn(0f, 1f)
                    if (obj.className == "Highlight") place.highlightRevision++
                }
                "OutlineTransparency" -> {
                    obj.highlightOutlineTransparency = ((value as? Number)?.toFloat() ?: 0f).coerceIn(0f, 1f)
                    if (obj.className == "Highlight") place.highlightRevision++
                }
                "Width0" -> obj.beamWidth0 = ((value as? Number)?.toFloat() ?: 1f).coerceIn(0.05f, 32f)
                "Width1" -> obj.beamWidth1 = ((value as? Number)?.toFloat() ?: 1f).coerceIn(0.05f, 32f)
                "Color", "BrickColor" -> when {
                    k == "BrickColor" -> {
                        obj.color = RbxBrickColor.fromAny(value).color
                        if (obj.isBasePart && obj.anchored) place.staticVisualRevision++
                    }
                    value is ColorSequence -> {
                        when (obj.className) {
                            "UIGradient" -> {
                                obj.gradientColors = value.keypoints
                                notifyGuiChanged()
                            }
                            "ParticleEmitter", "Beam", "Trail" -> obj.particleColor = value.firstColor()
                        }
                    }
                    value is Color3 -> when (obj.className) {
                        "UIGradient" -> {
                            obj.gradientColors = ColorSequence.single(value).keypoints
                            notifyGuiChanged()
                        }
                        "ParticleEmitter", "Beam", "Trail" -> obj.particleColor = value
                        "PointLight", "SpotLight", "SurfaceLight" -> {
                            obj.lightColor = value
                            obj.color = value
                            place.lightsRevision++
                        }
                        "Atmosphere" -> {
                            obj.atmoColor = value
                            place.lighting.atmoColor = value
                        }
                        "Clouds" -> {
                            obj.cloudsColor = value
                            place.lighting.cloudsColor = value
                        }
                        "BodyPartDescription" -> obj.properties["Color"] = value
                        else -> {
                            obj.color = value
                            if (obj.isBasePart && obj.anchored) place.staticVisualRevision++
                        }
                    }
                }
                "Material" -> when (value) {
                    is RbxMaterial -> {
                        obj.material = value
                        if (obj.isBasePart && obj.anchored) place.staticVisualRevision++
                    }
                    is String -> {
                        obj.material = RbxMaterial.fromName(value)
                        if (obj.isBasePart && obj.anchored) place.staticVisualRevision++
                    }
                }
                "Transparency" -> if (obj.className == "UIStroke") {
                    obj.strokeTransparency = ((value as? Number)?.toFloat() ?: 0f).coerceIn(0f, 1f)
                    notifyGuiChanged()
                } else {
                    obj.transparency = ((value as? Number)?.toFloat() ?: 0f).coerceIn(0f, 1f)
                    if (obj.isBasePart && obj.anchored) place.staticVisualRevision++
                }
                "Thickness" -> {
                    obj.strokeThickness = ((value as? Number)?.toFloat() ?: 1.5f).coerceAtLeast(0f)
                    notifyGuiChanged()
                }
                "ApplyStrokeMode" -> {
                    obj.applyStrokeMode = value?.toString()?.substringAfterLast('.') ?: "Contextual"
                    notifyGuiChanged()
                }
                "CornerRadius" -> if (value is UDim) {
                    obj.cornerRadius = value
                    notifyGuiChanged()
                }
                "Reflectance" -> {
                    obj.reflectance = ((value as? Number)?.toFloat() ?: 0f).coerceIn(0f, 1f)
                    if (obj.isBasePart && obj.anchored) place.staticVisualRevision++
                }
                "Anchored" -> {
                    obj.anchored = (value as? Boolean) ?: true
                    if (obj.isBasePart) place.staticPhysicsRevision++
                }
                "CanCollide" -> {
                    obj.canCollide = (value as? Boolean) ?: true
                    if (obj.isBasePart) place.staticPhysicsRevision++
                }
                "CanTouch" -> obj.canTouch = (value as? Boolean) ?: true
                "CanQuery" -> obj.canQuery = (value as? Boolean) ?: true
                "CastShadow" -> obj.castShadow = (value as? Boolean) ?: true
                "CollisionGroup" -> {
                    val g = value?.toString() ?: "Default"
                    place.registerCollisionGroup(g)
                    obj.collisionGroup = g
                }
                "MaxAngle" -> obj.upperAngle = ((value as? Number)?.toFloat() ?: 45f).coerceIn(0f, 180f)
                "UpperAngle" -> obj.upperAngle = ((value as? Number)?.toFloat() ?: 45f).coerceIn(0f, 180f)
                "LowerAngle" -> obj.lowerAngle = ((value as? Number)?.toFloat() ?: -45f).coerceIn(-180f, 0f)
                "TwistLimitsEnabled" -> obj.limitsEnabled = (value as? Boolean) ?: false
                "TwistLowerAngle" -> obj.lowerAngle = (value as? Number)?.toFloat() ?: -45f
                "TwistUpperAngle" -> obj.upperAngle = (value as? Number)?.toFloat() ?: 45f
                "LimitsEnabled" -> obj.limitsEnabled = (value as? Boolean) ?: false
                "LowerLimit" -> obj.lowerLimit = (value as? Number)?.toFloat() ?: -5f
                "UpperLimit" -> obj.upperLimit = (value as? Number)?.toFloat() ?: 5f
                "TargetPosition" -> obj.targetPosition = (value as? Number)?.toFloat() ?: 0f
                "TargetAngle" -> obj.targetAngle = (value as? Number)?.toFloat() ?: 0f
                "RelativeTo" -> obj.relativeTo = value?.toString()?.substringAfterLast('.') ?: "Attachment0"
                "ApplyAtCenterOfMass" -> obj.applyAtCenterOfMass = (value as? Boolean) ?: true
                "Responsiveness" -> obj.responsiveness = ((value as? Number)?.toFloat() ?: 10f).coerceIn(0.1f, 200f)
                "RigidityEnabled" -> obj.rigidityEnabled = (value as? Boolean) ?: false
                "StudsPerTileU" -> obj.studsPerTileU = ((value as? Number)?.toFloat() ?: 4f).coerceAtLeast(0.05f)
                "StudsPerTileV" -> obj.studsPerTileV = ((value as? Number)?.toFloat() ?: 4f).coerceAtLeast(0.05f)
                "OffsetStudsU" -> obj.offsetStudsU = (value as? Number)?.toFloat() ?: 0f
                "OffsetStudsV" -> obj.offsetStudsV = (value as? Number)?.toFloat() ?: 0f
                "Texture" -> obj.textureId = value?.toString() ?: ""
                "CurrentCamera" -> {
                    obj.currentCamera = value as? RbxInstance
                    notifyGuiChanged()
                }
                "Enabled" -> when {
                    obj.isGuiElement -> {
                        obj.guiEnabled = (value as? Boolean) ?: true
                        notifyGuiChanged()
                    }
                    obj.className in setOf("ParticleEmitter", "Beam", "Trail") -> obj.emitterEnabled = (value as? Boolean) ?: true
                    obj.className == "ProximityPrompt" -> obj.promptEnabled = (value as? Boolean) ?: true
                    obj.className in CONSTRAINT_CLASSES -> obj.constraintEnabled = (value as? Boolean) ?: true
                    obj.className == "ColorCorrectionEffect" -> {
                        val en = (value as? Boolean) ?: true
                        obj.lightEnabled = en
                        if (!en) {
                            place.lighting.tintColor = Color3.WHITE
                            place.lighting.saturation = 0f
                            place.lighting.contrast = 0f
                            place.lighting.colorBrightness = 0f
                        } else {
                            place.lighting.tintColor = obj.ccTintColor
                            place.lighting.saturation = obj.ccSaturation
                            place.lighting.contrast = obj.ccContrast
                            place.lighting.colorBrightness = obj.ccBrightness
                        }
                    }
                    obj.className == "BloomEffect" -> {
                        val en = (value as? Boolean) ?: true
                        obj.lightEnabled = en
                        place.lighting.bloomIntensity = if (en) obj.lightBrightness else 0f
                    }
                    obj.className == "BlurEffect" -> {
                        val en = (value as? Boolean) ?: true
                        obj.lightEnabled = en
                        place.lighting.blurSize = if (en) obj.blurSize else 0f
                    }
                    obj.className == "SunRaysEffect" -> {
                        val en = (value as? Boolean) ?: true
                        obj.lightEnabled = en
                        place.lighting.sunRaysIntensity = if (en) obj.sunRaysIntensity else 0f
                    }
                    obj.className == "DepthOfFieldEffect" -> {
                        val en = (value as? Boolean) ?: true
                        obj.lightEnabled = en
                        place.lighting.dofEnabled = en
                        place.lighting.dofFocusDistance = obj.dofFocusDistance
                        place.lighting.dofInFocusRadius = obj.dofInFocusRadius
                        place.lighting.dofFarIntensity = if (en) obj.dofFarIntensity else 0f
                        place.lighting.dofNearIntensity = if (en) obj.dofNearIntensity else 0f
                    }
                    obj.className == "Clouds" -> {
                        val en = (value as? Boolean) ?: true
                        obj.lightEnabled = en
                        obj.cloudsEnabled = en
                        place.lighting.cloudsEnabled = en
                    }
                    else -> {
                        obj.lightEnabled = (value as? Boolean) ?: true
                        if (obj.isLightClass()) place.lightsRevision++
                        if (obj.className == "Highlight") place.highlightRevision++
                    }
                }
                "FocusDistance" -> if (obj.className == "DepthOfFieldEffect") {
                    obj.dofFocusDistance = ((value as? Number)?.toFloat() ?: 24f).coerceAtLeast(1f)
                    if (obj.lightEnabled) place.lighting.dofFocusDistance = obj.dofFocusDistance
                }
                "InFocusRadius" -> if (obj.className == "DepthOfFieldEffect") {
                    obj.dofInFocusRadius = ((value as? Number)?.toFloat() ?: 16f).coerceAtLeast(1f)
                    if (obj.lightEnabled) place.lighting.dofInFocusRadius = obj.dofInFocusRadius
                }
                "FarIntensity" -> if (obj.className == "DepthOfFieldEffect") {
                    obj.dofFarIntensity = ((value as? Number)?.toFloat() ?: 0.25f).coerceIn(0f, 1f)
                    if (obj.lightEnabled) place.lighting.dofFarIntensity = obj.dofFarIntensity
                }
                "NearIntensity" -> if (obj.className == "DepthOfFieldEffect") {
                    obj.dofNearIntensity = ((value as? Number)?.toFloat() ?: 0.1f).coerceIn(0f, 1f)
                    if (obj.lightEnabled) place.lighting.dofNearIntensity = obj.dofNearIntensity
                }
                "DepthMode" -> if (obj.className == "Highlight") {
                    val s = value?.toString() ?: "AlwaysOnTop"
                    obj.highlightAlwaysOnTop = !s.contains("Occluded", ignoreCase = true)
                    place.highlightRevision++
                }
                "Brightness" -> if (obj.className == "ColorCorrectionEffect") {
                    obj.ccBrightness = (value as? Number)?.toFloat() ?: 0f
                    if (obj.lightEnabled) place.lighting.colorBrightness = obj.ccBrightness
                } else {
                    obj.lightBrightness = (value as? Number)?.toFloat() ?: 1f
                    if (obj.isLightClass()) place.lightsRevision++
                }
                "Intensity" -> when (obj.className) {
                    "BloomEffect" -> {
                        obj.lightBrightness = ((value as? Number)?.toFloat() ?: 0.4f).coerceIn(0f, 2f)
                        if (obj.lightEnabled) place.lighting.bloomIntensity = obj.lightBrightness
                    }
                    "SunRaysEffect" -> {
                        obj.sunRaysIntensity = ((value as? Number)?.toFloat() ?: 0.25f).coerceIn(0f, 2f)
                        if (obj.lightEnabled) place.lighting.sunRaysIntensity = obj.sunRaysIntensity
                    }
                }
                "TintColor" -> if (value is Color3) {
                    obj.ccTintColor = value
                    if (obj.className == "ColorCorrectionEffect" && obj.lightEnabled) {
                        place.lighting.tintColor = value
                    }
                }
                "Saturation" -> {
                    obj.ccSaturation = (value as? Number)?.toFloat() ?: 0f
                    if (obj.className == "ColorCorrectionEffect" && obj.lightEnabled) {
                        place.lighting.saturation = obj.ccSaturation
                    }
                }
                "Contrast" -> {
                    obj.ccContrast = (value as? Number)?.toFloat() ?: 0f
                    if (obj.className == "ColorCorrectionEffect" && obj.lightEnabled) {
                        place.lighting.contrast = obj.ccContrast
                    }
                }
                "Range" -> {
                    obj.lightRange = (value as? Number)?.toFloat() ?: 16f
                    if (obj.isLightClass()) place.lightsRevision++
                }
                "ActionText" -> obj.actionText = luaToString(value)
                "ObjectText" -> obj.objectText = luaToString(value)
                "HoldDuration" -> obj.holdDuration = ((value as? Number)?.toFloat() ?: 0f).coerceAtLeast(0f)
                "MaxActivationDistance" -> {
                    val d = ((value as? Number)?.toFloat() ?: 10f).coerceAtLeast(1f)
                    if (obj.className == "ClickDetector") obj.clickMaxDistance = d else obj.maxActivationDistance = d
                }
                "Rate" -> obj.particleRate = ((value as? Number)?.toFloat() ?: 20f).coerceAtLeast(0f)
                "Visible" -> {
                    obj.guiVisible = (value as? Boolean) ?: true
                    notifyGuiChanged()
                }
                "Text" -> {
                    obj.labelText = luaToString(value)
                    notifyGuiChanged()
                }
                "PlaceholderText" -> {
                    obj.placeholderText = luaToString(value)
                    notifyGuiChanged()
                }
                "TextEditable" -> obj.textEditable = (value as? Boolean) ?: true
                "ClearTextOnFocus" -> obj.clearTextOnFocus = (value as? Boolean) ?: true
                "LayoutOrder" -> {
                    obj.layoutOrder = (value as? Number)?.toInt() ?: 0
                    notifyGuiChanged()
                }
                "CanvasSize" -> if (obj.className == "SurfaceGui" && value is Vec2) {
                    obj.surfaceCanvasSize = value
                    notifyGuiChanged()
                } else if (value is UDim2) {
                    obj.canvasSize = value
                    notifyGuiChanged()
                }
                "AutomaticCanvasSize" -> {
                    obj.automaticCanvasSize = when (value) {
                        is Number -> when (value.toInt()) { 1 -> "X"; 2 -> "Y"; 3 -> "XY"; else -> "None" }
                        else -> value?.toString()?.substringAfterLast('.') ?: "None"
                    }
                    notifyGuiChanged()
                }
                "CanvasPosition" -> if (value is Vec2) {
                    obj.canvasPosition = value
                    notifyGuiChanged()
                }
                "ScrollingEnabled" -> {
                    obj.scrollingEnabled = (value as? Boolean) ?: true
                    notifyGuiChanged()
                }
                "CellSize" -> if (value is UDim2) {
                    obj.cellSize = value
                    notifyGuiChanged()
                }
                "CellPadding" -> if (value is UDim2) {
                    obj.cellPadding = value
                    notifyGuiChanged()
                }
                "AspectRatio" -> {
                    obj.aspectRatio = ((value as? Number)?.toFloat() ?: 1f).coerceIn(0.05f, 20f)
                    notifyGuiChanged()
                }
                "AspectType" -> {
                    obj.aspectType = value?.toString()?.substringAfterLast('.') ?: "FitWithinMaxSize"
                    notifyGuiChanged()
                }
                "DominantAxis" -> {
                    obj.dominantAxis = value?.toString()?.substringAfterLast('.') ?: "Width"
                    notifyGuiChanged()
                }
                "MinSize" -> if (value is Vec2) {
                    obj.minSize = value
                    notifyGuiChanged()
                }
                "MaxSize" -> if (value is Vec2) {
                    obj.maxSize = value
                    notifyGuiChanged()
                }
                "FlexMode" -> {
                    obj.flexMode = value?.toString()?.substringAfterLast('.') ?: "None"
                    notifyGuiChanged()
                }
                "GrowRatio" -> {
                    obj.growRatio = ((value as? Number)?.toFloat() ?: 0f).coerceAtLeast(0f)
                    notifyGuiChanged()
                }
                "ShrinkRatio" -> {
                    obj.shrinkRatio = ((value as? Number)?.toFloat() ?: 0f).coerceAtLeast(0f)
                    notifyGuiChanged()
                }
                "Scale" -> {
                    obj.uiScale = ((value as? Number)?.toFloat() ?: 1f).coerceIn(0.05f, 10f)
                    notifyGuiChanged()
                }
                "Rotation" -> {
                    if (obj.isBasePart && value is Vec3) {
                        val cf = CFrame.fromAnglesXYZ(
                            Math.toRadians(value.x.toDouble()).toFloat(),
                            Math.toRadians(value.y.toDouble()).toFloat(),
                            Math.toRadians(value.z.toDouble()).toFloat()
                        )
                        obj.cframe = cf.copy(position = obj.cframe.position)
                        if (obj.anchored) place.staticPhysicsRevision++
                    } else if (obj.className == "UIGradient") {
                        obj.gradientRotation = (value as? Number)?.toFloat() ?: 0f
                        notifyGuiChanged()
                    } else {
                        obj.guiRotation = (value as? Number)?.toFloat() ?: 0f
                        notifyGuiChanged()
                    }
                }
                "FillDirection" -> {
                    obj.fillDirectionVertical = when (value) {
                        is Number -> value.toInt() != 0
                        is String -> !value.equals("Horizontal", ignoreCase = true)
                        else -> true
                    }
                    notifyGuiChanged()
                }
                "PaddingTop" -> if (value is UDim) { obj.paddingTop = value; notifyGuiChanged() }
                "PaddingBottom" -> if (value is UDim) { obj.paddingBottom = value; notifyGuiChanged() }
                "PaddingLeft" -> if (value is UDim) { obj.paddingLeft = value; notifyGuiChanged() }
                "PaddingRight" -> if (value is UDim) { obj.paddingRight = value; notifyGuiChanged() }
                "BackgroundColor3" -> if (value is Color3) {
                    obj.backgroundColor = value
                    notifyGuiChanged()
                }
                "BackgroundTransparency" -> {
                    obj.backgroundTransparency = ((value as? Number)?.toFloat() ?: 0f).coerceIn(0f, 1f)
                    notifyGuiChanged()
                }
                "BorderColor3" -> if (value is Color3) {
                    obj.borderColor = value
                    notifyGuiChanged()
                }
                "TextColor3" -> if (value is Color3) {
                    obj.textColor = value
                    notifyGuiChanged()
                }
                "TextSize" -> {
                    obj.textSize = ((value as? Number)?.toFloat() ?: 14f).coerceIn(6f, 96f)
                    notifyGuiChanged()
                }
                "TextTransparency" -> {
                    obj.textTransparency = ((value as? Number)?.toFloat() ?: 0f).coerceIn(0f, 1f)
                    notifyGuiChanged()
                }
                "RichText" -> {
                    obj.richText = (value as? Boolean) ?: false
                    notifyGuiChanged()
                }
                "Image" -> {
                    obj.imageUrl = value?.toString() ?: ""
                    notifyGuiChanged()
                }
                "ImageColor3" -> if (value is Color3) {
                    obj.imageColor = value
                    notifyGuiChanged()
                }
                "ImageTransparency" -> {
                    obj.imageTransparency = ((value as? Number)?.toFloat() ?: 0f).coerceIn(0f, 1f)
                    notifyGuiChanged()
                }
                "ScaleType" -> {
                    obj.imageScaleType = when (value) {
                        is Number -> when (value.toInt()) {
                            1 -> "Slice"
                            2 -> "Tile"
                            3 -> "Fit"
                            4 -> "Crop"
                            else -> "Stretch"
                        }
                        else -> value?.toString()?.substringAfterLast('.') ?: "Stretch"
                    }
                    notifyGuiChanged()
                }
                "SliceCenter" -> if (value is RbxRect) {
                    obj.sliceCenter = value
                    notifyGuiChanged()
                }
                "SliceScale" -> {
                    obj.sliceScale = ((value as? Number)?.toFloat() ?: 1f).coerceIn(0.05f, 10f)
                    notifyGuiChanged()
                }
                "AnchorPoint" -> if (value is Vec2) {
                    obj.anchorPoint = value
                    notifyGuiChanged()
                }
                "ZIndex" -> {
                    obj.zIndex = (value as? Number)?.toInt() ?: 1
                    notifyGuiChanged()
                }
                "Adornee" -> {
                    obj.adornee = value as? RbxInstance
                    notifyGuiChanged()
                    if (obj.className == "Highlight") place.highlightRevision++
                }
                "StudsOffset" -> if (value is Vec3) {
                    obj.studsOffset = value
                    notifyGuiChanged()
                }
                "SoundId" -> obj.soundId = value?.toString() ?: ""
                "Volume" -> obj.soundVolume = ((value as? Number)?.toFloat() ?: 0.5f).coerceIn(0f, 4f)
                "Looped" -> obj.soundLooped = (value as? Boolean) ?: false
                "Playing" -> {
                    val play = (value as? Boolean) ?: false
                    if (play) {
                        if (audioEngine != null) audioEngine.playSoundNow(obj) else obj.soundPlaying = true
                    } else {
                        if (audioEngine != null) audioEngine.stopSound(obj) else obj.soundPlaying = false
                    }
                }
                "PlaybackSpeed" -> obj.soundPlaybackSpeed = ((value as? Number)?.toFloat() ?: 1f).coerceIn(0.25f, 4f)
                "RollOffMaxDistance" -> obj.rollOffMaxDistance = ((value as? Number)?.toFloat() ?: 120f).coerceAtLeast(5f)
                "LowGain" -> obj.eqLowGain = ((value as? Number)?.toFloat() ?: 0f).coerceIn(-30f, 12f)
                "MidGain" -> obj.eqMidGain = ((value as? Number)?.toFloat() ?: 0f).coerceIn(-30f, 12f)
                "HighGain" -> obj.eqHighGain = ((value as? Number)?.toFloat() ?: 0f).coerceIn(-30f, 12f)
                "WetLevel" -> {
                    val w = (value as? Number)?.toFloat() ?: -6f
                    if (obj.className == "EchoSoundEffect" || obj.className == "AudioEcho") {
                        obj.echoWetLevel = w.coerceIn(-80f, 10f)
                    } else {
                        obj.reverbWetLevel = w.coerceIn(-80f, 0f)
                    }
                }
                "DryLevel" -> obj.echoDryLevel = ((value as? Number)?.toFloat() ?: 0f).coerceIn(-80f, 10f)
                "DecayTime" -> obj.reverbDecayTime = ((value as? Number)?.toFloat() ?: 1.2f).coerceIn(0.1f, 8f)
                "Threshold" -> obj.compressorThreshold = ((value as? Number)?.toFloat() ?: -18f).coerceIn(-60f, 0f)
                "Ratio" -> obj.compressorRatio = ((value as? Number)?.toFloat() ?: 3f).coerceIn(1f, 20f)
                "Level" -> obj.distortionLevel = ((value as? Number)?.toFloat() ?: 0.5f).coerceIn(0f, 1f)
                "Delay" -> obj.echoDelay = ((value as? Number)?.toFloat() ?: 0.5f).coerceIn(0.01f, 5f)
                "Feedback" -> obj.echoFeedback = ((value as? Number)?.toFloat() ?: 0.4f).coerceIn(0f, 0.95f)
                "Frequency" -> obj.tremoloFrequency = ((value as? Number)?.toFloat() ?: 5f).coerceIn(0.1f, 20f)
                "Depth" -> obj.tremoloDepth = ((value as? Number)?.toFloat() ?: 0.5f).coerceIn(0f, 1f)
                "Octave" -> obj.pitchShiftOctave = ((value as? Number)?.toFloat() ?: 1f).coerceIn(0.5f, 2f)
                "WaterColor" -> if (obj.className == "Terrain" && value is Color3) {
                    obj.attributes["WaterColor"] = value
                }
                "WaterTransparency" -> if (obj.className == "Terrain" && value is Number) {
                    obj.attributes["WaterTransparency"] = value.toDouble().coerceIn(0.0, 1.0)
                }
                "WaterWaveSize" -> if (obj.className == "Terrain" && value is Number) {
                    obj.attributes["WaterWaveSize"] = value.toDouble().coerceIn(0.0, 2.0)
                }
                else -> {
                    if (obj.className in setOf("HumanoidDescription", "BodyPartDescription", "AccessoryDescription")) {
                        obj.properties[k] = value
                    }
                }
            }
            val propKey = "${obj.id}:$k"
            if (propChangedListeners.containsKey(propKey)) {
                dispatchSignalList(propChangedListeners[propKey], emptyList(), obj.name)
            }
            if (instanceChangedListeners.containsKey(obj.id)) {
                val changedArg: Any? = if (k == "Value" && obj.className in setOf(
                        "IntValue", "NumberValue", "StringValue", "BoolValue",
                        "ObjectValue", "Color3Value", "Vector3Value", "CFrameValue",
                        "BrickColorValue", "Int64Value", "RayValue"
                    )
                ) obj.valueData else k
                dispatchSignalList(instanceChangedListeners[obj.id], listOf(changedArg), obj.name)
            }
        }
    }
}
