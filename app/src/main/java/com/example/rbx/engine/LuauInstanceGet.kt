package com.example.rbx.engine

import com.example.rbx.model.BrickColors
import com.example.rbx.model.CFrame
import com.example.rbx.model.Color3
import com.example.rbx.model.ColorSequence
import com.example.rbx.model.EasingDirection
import com.example.rbx.model.EasingStyle
import com.example.rbx.model.NormalId
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxMaterial
import com.example.rbx.model.RbxRay
import com.example.rbx.model.TweenInfo
import com.example.rbx.model.Vec2
import com.example.rbx.model.Vec3
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max

internal suspend fun LuauRuntime.getRbxInstanceProperty(obj: RbxInstance, k: String): Any? {
    if (obj.className == "Humanoid") {
        val humVal = handleHumanoidGet(obj, k)
        if (humVal !== Unit) return humVal
    }
    return when (k) {
        "Name" -> obj.name
        "Parent" -> obj.parent
        "ClassName", "className" -> obj.className
        "CurrentCamera" -> if (obj === place.workspace) currentCameraProxy else obj.findFirstChild("CurrentCamera")
        "Terrain" -> if (obj === place.workspace) ensureTerrainInstance() else obj.findFirstChild("Terrain")
        "Gravity" -> if (obj === place.workspace) place.gravity.toDouble() else obj.findFirstChild("Gravity")
        "FallenPartsDestroyHeight" -> if (obj === place.workspace) place.fallenPartsDestroyHeight.toDouble() else obj.findFirstChild("FallenPartsDestroyHeight")
        "DistributedGameTime" -> if (obj === place.workspace) simTime else obj.findFirstChild("DistributedGameTime")
        "StreamingEnabled" -> if (obj === place.workspace) streamingEnabled else obj.findFirstChild("StreamingEnabled")
        "StreamingMinRadius" -> if (obj === place.workspace) streamingMinRadius.toDouble() else obj.findFirstChild("StreamingMinRadius")
        "StreamingTargetRadius" -> if (obj === place.workspace) streamingTargetRadius.toDouble() else obj.findFirstChild("StreamingTargetRadius")
        "GetServerTimeNow" -> NativeFn { System.currentTimeMillis() / 1000.0 }
        "Character" -> if (obj === localPlayerInstance) localCharacterModel else obj.findFirstChild("Character")
        "CharacterAdded" -> if (obj === localPlayerInstance) LuauRuntime.SignalProxy(this, characterAddedListeners) else null
        "CharacterRemoving" -> if (obj === localPlayerInstance) LuauRuntime.SignalProxy(this, characterRemovingListeners) else null
        "UserId" -> if (obj === localPlayerInstance) 1.0 else (obj.attributes["UserId"] ?: obj.findFirstChild("UserId"))
        "DisplayName" -> if (obj === localPlayerInstance) obj.name else (obj.attributes["DisplayName"] ?: obj.findFirstChild("DisplayName"))
        "AccountAge" -> if (obj === localPlayerInstance) 1000.0 else obj.findFirstChild("AccountAge")
        "RequestStreamAroundAsync" -> if (obj === localPlayerInstance) {
            NativeFn { args ->
                val targetPos = args.firstOrNull() as? Vec3
                if (targetPos != null) {
                    physics.teleportAvatarTo(physics.avatarPos)
                }
                null
            }
        } else obj.findFirstChild("RequestStreamAroundAsync")
        "DistanceFromCharacter" -> if (obj === localPlayerInstance) {
            NativeFn { args ->
                val pt = args.firstOrNull() as? Vec3 ?: Vec3.ZERO
                (physics.avatarPos - pt).length().toDouble()
            }
        } else obj.findFirstChild("DistanceFromCharacter")
        "GetMouse" -> if (obj === localPlayerInstance) NativeFn { MouseProxy } else null
        "LoadCharacter" -> if (obj === localPlayerInstance) {
            NativeFn {
                physics.health = physics.maxHealth
                initLocalCharacterModel()
                dispatchSignalList(characterAddedListeners, listOf(localCharacterModel), "Player")
                null
            }
        } else null
        "Kick" -> if (obj === localPlayerInstance) {
            NativeFn { args ->
                onConsoleLog(ConsoleEntry.Level.WARN, "Player", "Kick called: ${args.firstOrNull() ?: ""}")
                null
            }
        } else null
        "BindToClose" -> if (obj === place.root) {
            NativeFn { args ->
                val fn = args.firstOrNull()
                if (fn != null) {
                    bindToCloseHandlers.add { callArgs -> callCallable(fn, callArgs) }
                }
                null
            }
        } else null
        "IsLoaded" -> if (obj === place.root) NativeFn { true } else true
        "Loaded" -> if (obj === place.root) LuauRuntime.SignalProxy(this, mutableListOf()) else null
        "PlaceId", "GameId" -> if (obj === place.root) 0.0 else obj.findFirstChild(k)
        "Backpack" -> if (obj === localPlayerInstance) backpackFolder else obj.findFirstChild("Backpack")
        "PlayerGui" -> if (obj === localPlayerInstance) playerGuiFolder else obj.findFirstChild("PlayerGui")
        "PlayerScripts" -> if (obj === localPlayerInstance) playerScriptsFolder else obj.findFirstChild("PlayerScripts")
        "PrimaryPart" -> if (obj.className == "Model") obj.primaryPart else obj.findFirstChild("PrimaryPart")
        "WorldPivot" -> if (obj.className == "Model") computeModelPivot(obj) else obj.findFirstChild("WorldPivot")
        "GetPivot" -> NativeFn { if (obj.className == "Model") computeModelPivot(obj) else obj.cframe * obj.pivotOffset }
        "PivotTo" -> NativeFn { args ->
            val cf = args.firstOrNull() as? CFrame
            if (cf != null) pivotInstanceTo(obj, cf)
            null
        }
        "SetPrimaryPartCFrame" -> NativeFn { args ->
            val cf = args.firstOrNull() as? CFrame
            if (cf != null) {
                val pp = obj.primaryPart
                if (pp != null) {
                    val rel = cf * pp.cframe.inverse()
                    var touchedStatic = false
                    for (d in obj.getDescendants()) {
                        if (d.isBasePart) {
                            d.cframe = rel * d.cframe
                            if (d.anchored) touchedStatic = true
                        }
                    }
                    if (touchedStatic) place.staticPhysicsRevision++
                    obj.worldPivot = cf
                } else {
                    pivotInstanceTo(obj, cf)
                }
            }
            null
        }
        "GetPrimaryPartCFrame" -> NativeFn { obj.primaryPart?.cframe ?: computeModelPivot(obj) }
        "MoveTo" -> NativeFn { args ->
            val pos = args.firstOrNull() as? Vec3
            if (pos != null && obj.className == "Model") {
                val cur = computeModelPivot(obj)
                pivotInstanceTo(obj, cur.copy(position = pos))
            }
            null
        }
        "ScaleTo" -> NativeFn { args ->
            val s = (args.firstOrNull() as? Number)?.toFloat() ?: 1f
            if (obj.className == "Model") scaleModelInstance(obj, s)
            null
        }
        "GetScale" -> NativeFn { obj.modelScale.toDouble() }
        "GetBoundingBox" -> NativeFn {
            val (cf, sz) = if (obj.className == "Model") computeModelBoundingBox(obj) else (obj.cframe to obj.size)
            MultiReturn(listOf(cf, sz))
        }
        "GetExtentsSize" -> NativeFn {
            if (obj.className == "Model") computeModelBoundingBox(obj).second else obj.size
        }
        "DesiredAngle" -> obj.desiredAngle.toDouble()
        "CurrentAngle" -> obj.currentAngle.toDouble()
        "MaxVelocity" -> obj.maxVelocity.toDouble()
        "SetDesiredAngle" -> NativeFn { args ->
            obj.desiredAngle = (args.firstOrNull() as? Number)?.toFloat() ?: 0f
            null
        }
        "ShirtTemplate", "PantsTemplate", "Graphic" -> obj.textureId
        "MeshId" -> obj.meshId
        "OverlayTextureId", "BaseTextureId" -> obj.textureId
        "BodyPart" -> if (obj.className == "CharacterMesh") obj.characterMeshBodyPart else (obj.getRawProperty(k) ?: obj.findFirstChild(k))
        "AttachmentPoint" -> obj.attachmentPoint
        "HeadColor3" -> obj.headColor3 ?: (obj.getRawProperty("HeadColor3") as? Color3) ?: BrickColors.colorFromId(24)
        "TorsoColor3" -> obj.torsoColor3 ?: (obj.getRawProperty("TorsoColor3") as? Color3) ?: BrickColors.colorFromId(23)
        "LeftArmColor3" -> obj.leftArmColor3 ?: (obj.getRawProperty("LeftArmColor3") as? Color3) ?: BrickColors.colorFromId(24)
        "RightArmColor3" -> obj.rightArmColor3 ?: (obj.getRawProperty("RightArmColor3") as? Color3) ?: BrickColors.colorFromId(24)
        "LeftLegColor3" -> obj.leftLegColor3 ?: (obj.getRawProperty("LeftLegColor3") as? Color3) ?: BrickColors.colorFromId(119)
        "RightLegColor3" -> obj.rightLegColor3 ?: (obj.getRawProperty("RightLegColor3") as? Color3) ?: BrickColors.colorFromId(119)
        "HeadColor" -> if (obj.className == "BodyColors") RbxBrickColor.fromColor3(obj.headColor3 ?: BrickColors.colorFromId(24)) else (obj.getRawProperty(k) ?: obj.findFirstChild(k))
        "TorsoColor" -> if (obj.className == "BodyColors") RbxBrickColor.fromColor3(obj.torsoColor3 ?: BrickColors.colorFromId(23)) else (obj.getRawProperty(k) ?: obj.findFirstChild(k))
        "LeftArmColor" -> if (obj.className == "BodyColors") RbxBrickColor.fromColor3(obj.leftArmColor3 ?: BrickColors.colorFromId(24)) else (obj.getRawProperty(k) ?: obj.findFirstChild(k))
        "RightArmColor" -> if (obj.className == "BodyColors") RbxBrickColor.fromColor3(obj.rightArmColor3 ?: BrickColors.colorFromId(24)) else (obj.getRawProperty(k) ?: obj.findFirstChild(k))
        "LeftLegColor" -> if (obj.className == "BodyColors") RbxBrickColor.fromColor3(obj.leftLegColor3 ?: BrickColors.colorFromId(119)) else (obj.getRawProperty(k) ?: obj.findFirstChild(k))
        "RightLegColor" -> if (obj.className == "BodyColors") RbxBrickColor.fromColor3(obj.rightLegColor3 ?: BrickColors.colorFromId(119)) else (obj.getRawProperty(k) ?: obj.findFirstChild(k))
        "Value" -> obj.valueData ?: when (obj.className) {
            "IntValue", "NumberValue", "Int64Value", "NumberPose" -> 0.0
            "BoolValue" -> false
            "StringValue" -> ""
            "Color3Value" -> Color3.WHITE
            "Vector3Value" -> Vec3.ZERO
            "CFrameValue" -> CFrame.IDENTITY
            "BrickColorValue" -> RbxBrickColor.fromId(194)
            "RayValue" -> RbxRay()
            "KeyframeMarker" -> obj.markerValue
            else -> null
        }
        "Position" -> when {
            obj.isGuiElement -> obj.guiPosition
            obj.className in setOf("BodyPosition", "AlignPosition", "Explosion") -> obj.moverTargetPos
            else -> obj.cframe.position
        }
        "CFrame" -> if (obj.className in setOf("BodyGyro", "AlignOrientation")) obj.moverTargetCFrame else obj.cframe
        "Transform" -> obj.motorTransform
        "AnimationId" -> obj.animationId
        "Time" -> obj.keyframeTime.toDouble()
        "Loop" -> obj.animLoop
        "Priority" -> obj.animPriority.toDouble()
        "Weight" -> obj.poseWeight.toDouble()
        "Throttle", "ThrottleFloat" -> obj.throttleFloat.toDouble()
        "Steer", "SteerFloat" -> obj.steerFloat.toDouble()
        "MaxSpeed" -> obj.maxSpeed.toDouble()
        "Torque" -> obj.torque.toDouble()
        "TurnSpeed" -> obj.turnSpeed.toDouble()
        "MaxForce" -> obj.maxForce
        "MaxTorque" -> if (obj.className in setOf("BodyGyro", "BodyAngularVelocity")) obj.maxForce else obj.motorMaxTorque.toDouble()
        "P" -> obj.springStiffness.toDouble()
        "D" -> obj.springDamping.toDouble()
        "BlastRadius" -> obj.lightRange.toDouble()
        "BlastPressure" -> obj.motorMaxTorque.toDouble()
        "DestroyJointRadiusPercent" -> (obj.getRawProperty("DestroyJointRadiusPercent") as? Number)?.toDouble() ?: 1.0
        "Opacity" -> (obj.getRawProperty("Opacity") as? Number)?.toDouble() ?: 0.5
        "RiseVelocity" -> (obj.getRawProperty("RiseVelocity") as? Number)?.toDouble() ?: 1.0
        "LoadAnimation" -> NativeFn { args ->
            val anim = args.firstOrNull() as? RbxInstance
            val isAvatar = obj === localAvatarAnimatorInstance
            val track = animationEngine.loadAnimation(place, obj, anim, isAvatarAnimator = isAvatar)
            getOrCreateTrackProxy(track)
        }
        "GetPlayingAnimationTracks" -> NativeFn {
            val tbl = mutableMapOf<Any?, Any?>()
            animationEngine.getPlayingTracks(obj).forEachIndexed { idx, t ->
                tbl[(idx + 1).toDouble()] = getOrCreateTrackProxy(t)
            }
            tbl
        }
        "Size" -> when {
            obj.isGuiElement -> obj.guiSize
            obj.className == "BlurEffect" -> obj.blurSize.toDouble()
            obj.className == "Smoke" -> obj.particleSize.toDouble()
            else -> obj.size
        }
        "Velocity", "AssemblyLinearVelocity" -> if (obj.className in setOf("LinearVelocity", "BodyVelocity")) obj.moverVelocity else obj.velocity
        "RotVelocity", "AssemblyAngularVelocity" -> obj.rotVelocity
        "Part0" -> obj.part0
        "Part1" -> obj.part1
        "Attachment0" -> obj.attachment0
        "Attachment1" -> obj.attachment1
        "C0" -> obj.c0
        "C1" -> obj.c1
        "Length" -> obj.ropeLength.toDouble()
        "Stiffness" -> obj.springStiffness.toDouble()
        "Damping" -> obj.springDamping.toDouble()
        "FreeLength" -> obj.springFreeLength.toDouble()
        "AngularVelocity" -> if (obj.className == "BodyAngularVelocity" || obj.className == "AngularVelocity") obj.angularVelocityVec else obj.angularVelocityScalar.toDouble()
        "VectorVelocity" -> obj.moverVelocity
        "Force" -> obj.moverForce
        "Angle" -> obj.lightAngle.toDouble()
        "Face" -> when (obj.className) {
            "SurfaceGui" -> obj.surfaceFace
            "HumanoidDescription" -> obj.getRawProperty("Face") ?: 0.0
            else -> obj.lightFace
        }
        "Density" -> when (obj.className) {
            "Atmosphere" -> obj.atmoDensity.toDouble()
            "Clouds" -> obj.cloudsDensity.toDouble()
            else -> obj.density.toDouble()
        }
        "Cover" -> obj.cloudsCover.toDouble()
        "Haze" -> obj.atmoHaze.toDouble()
        "Glare" -> obj.atmoGlare.toDouble()
        "Offset" -> obj.atmoOffset.toDouble()
        "Spread" -> obj.sunRaysSpread.toDouble()
        "FillColor" -> obj.highlightFillColor
        "OutlineColor" -> obj.highlightOutlineColor
        "FillTransparency" -> obj.highlightFillTransparency.toDouble()
        "OutlineTransparency" -> obj.highlightOutlineTransparency.toDouble()
        "Width0" -> obj.beamWidth0.toDouble()
        "Width1" -> obj.beamWidth1.toDouble()
        "Color" -> when (obj.className) {
            "UIGradient" -> if (obj.gradientColors.isNotEmpty()) ColorSequence(obj.gradientColors) else ColorSequence.single(Color3.WHITE)
            "ParticleEmitter", "Beam", "Trail" -> obj.particleColor
            "Atmosphere" -> obj.atmoColor
            "Clouds" -> obj.cloudsColor
            "BodyPartDescription" -> obj.getRawProperty("Color") ?: obj.color
            else -> obj.color
        }
        "BrickColor" -> RbxBrickColor.fromColor3(obj.color)
        "Material" -> obj.material
        "Transparency" -> if (obj.className == "UIStroke") obj.strokeTransparency.toDouble() else obj.transparency.toDouble()
        "Thickness" -> obj.strokeThickness.toDouble()
        "ApplyStrokeMode" -> obj.applyStrokeMode
        "CornerRadius" -> obj.cornerRadius
        "Reflectance" -> obj.reflectance.toDouble()
        "Anchored" -> obj.anchored
        "CanCollide" -> obj.canCollide
        "CanTouch" -> obj.canTouch
        "CanQuery" -> obj.canQuery
        "CastShadow" -> obj.castShadow
        "CollisionGroup" -> obj.collisionGroup
        "MaxAngle" -> obj.upperAngle.toDouble()
        "UpperAngle" -> obj.upperAngle.toDouble()
        "LowerAngle" -> obj.lowerAngle.toDouble()
        "TwistLimitsEnabled" -> obj.limitsEnabled
        "TwistLowerAngle" -> obj.lowerAngle.toDouble()
        "TwistUpperAngle" -> obj.upperAngle.toDouble()
        "LimitsEnabled" -> obj.limitsEnabled
        "LowerLimit" -> obj.lowerLimit.toDouble()
        "UpperLimit" -> obj.upperLimit.toDouble()
        "TargetPosition" -> obj.targetPosition.toDouble()
        "TargetAngle" -> obj.targetAngle.toDouble()
        "RelativeTo" -> obj.relativeTo
        "ApplyAtCenterOfMass" -> obj.applyAtCenterOfMass
        "Responsiveness" -> obj.responsiveness.toDouble()
        "RigidityEnabled" -> obj.rigidityEnabled
        "StudsPerTileU" -> obj.studsPerTileU.toDouble()
        "StudsPerTileV" -> obj.studsPerTileV.toDouble()
        "OffsetStudsU" -> obj.offsetStudsU.toDouble()
        "OffsetStudsV" -> obj.offsetStudsV.toDouble()
        "Texture" -> obj.textureId
        "SendMessage" -> if (obj.className == "Actor") {
            NativeFn { args ->
                val topic = args.getOrNull(0)?.toString() ?: ""
                val payload = if (args.size > 1) args.drop(1) else emptyList()
                val bindings = actorMessageBindings[obj.id]?.get(topic)?.toList()
                if (!bindings.isNullOrEmpty()) {
                    for ((isParallel, handler) in bindings) {
                        val disp = if (isParallel) kotlinx.coroutines.Dispatchers.Default else immediateDispatcher
                        val senderCtx = coroutineContext[LuauCallContext]
                        val actorCtx = LuauCallContext(
                            scriptName = senderCtx?.scriptName ?: obj.name,
                            runContext = senderCtx?.runContext ?: ScriptRunContext.Server
                        )
                        scope.launch(disp + actorCtx) {
                            if (isParallel) parallelDepth += 1
                            try {
                                opsBudget = 0
                                sliceOps = 0
                                handler(payload)
                            } finally {
                                if (isParallel && parallelDepth > 0) parallelDepth -= 1
                            }
                        }
                    }
                }
                null
            }
        } else obj.findFirstChild("SendMessage")
        "BindToMessage", "BindToMessageParallel" -> if (obj.className == "Actor") {
            NativeFn { args ->
                val topic = args.getOrNull(0)?.toString() ?: ""
                val fn = args.getOrNull(1) ?: return@NativeFn null
                val isParallel = k == "BindToMessageParallel"
                val list = actorMessageBindings.getOrPut(obj.id) { HashMap() }
                    .getOrPut(topic) { mutableListOf() }
                val pair: Pair<Boolean, suspend (List<Any?>) -> Any?> = isParallel to { callArgs -> callCallable(fn, callArgs) }
                list.add(pair)
                val sig = SignalEntry(fn = pair.second)
                ConnectionProxy(sig, mutableListOf(sig).also { _ -> })
            }
        } else obj.findFirstChild(k)
        "SetNetworkOwner" -> if (obj.isBasePart) {
            NativeFn { args ->
                val target = args.firstOrNull() as? RbxInstance
                multiplayerManager?.setNetworkOwner(obj.id, target?.name)
                null
            }
        } else obj.findFirstChild("SetNetworkOwner")
        "GetNetworkOwner" -> if (obj.isBasePart) {
            NativeFn {
                val ownerName = multiplayerManager?.getNetworkOwner(obj.id) ?: return@NativeFn null
                if (ownerName == "Server") null
                else if (ownerName == localPlayerInstance.name) localPlayerInstance
                else virtualPlayers.firstOrNull { it.name == ownerName }
            }
        } else obj.findFirstChild("GetNetworkOwner")
        "SendAsync" -> if (obj.className == "TextChannel") {
            NativeFn { args ->
                val text = args.getOrNull(0)?.toString() ?: ""
                if (text.isNotBlank()) {
                    multiplayerManager?.broadcastChat(localPlayerInstance.name, text)
                    onChatPosted(localPlayerInstance.name, text)
                    dispatchSignalList(
                        textChatMessageReceivedListeners,
                        listOf(mutableMapOf<Any?, Any?>("Text" to text, "PrefixText" to localPlayerInstance.name)),
                        "TextChatService"
                    )
                }
                null
            }
        } else obj.findFirstChild("SendAsync")
        "PivotOffset" -> obj.pivotOffset
        "Orientation" -> {
            val (rx, ry, rz) = obj.cframe.toOrientation()
            Vec3(
                Math.toDegrees(rx.toDouble()).toFloat(),
                Math.toDegrees(ry.toDouble()).toFloat(),
                Math.toDegrees(rz.toDouble()).toFloat()
            )
        }
        "AssemblyMass" -> max(0.01f, obj.size.x * obj.size.y * obj.size.z * obj.density).toDouble()
        "GetMass" -> NativeFn { max(0.01f, obj.size.x * obj.size.y * obj.size.z * obj.density).toDouble() }
        "ApplyImpulse" -> NativeFn { args ->
            val imp = args.firstOrNull() as? Vec3
            if (imp != null && !obj.anchored) {
                val mass = max(0.01f, obj.size.x * obj.size.y * obj.size.z * obj.density)
                obj.velocity += imp / mass
            }
            null
        }
        "ApplyImpulseAtPosition" -> NativeFn { args ->
            val imp = args.getOrNull(0) as? Vec3
            val worldPos = args.getOrNull(1) as? Vec3
            if (imp != null && !obj.anchored) {
                val mass = max(0.01f, obj.size.x * obj.size.y * obj.size.z * obj.density)
                obj.velocity += imp / mass
                if (worldPos != null) {
                    val r = worldPos - obj.cframe.position
                    val torqueImp = r.cross(imp)
                    val inertiaApprox = max(0.01f, mass * (obj.size.x * obj.size.x + obj.size.y * obj.size.y + obj.size.z * obj.size.z) / 12f)
                    obj.rotVelocity += torqueImp / inertiaApprox
                }
            }
            null
        }
        "ApplyAngularImpulse" -> NativeFn { args ->
            val imp = args.firstOrNull() as? Vec3
            if (imp != null && !obj.anchored) {
                obj.rotVelocity += imp
            }
            null
        }
        "GetTouchingParts" -> NativeFn {
            val found = LuauSpatialQuery.getPartsInPart(place, obj)
            val tbl = mutableMapOf<Any?, Any?>()
            found.forEachIndexed { idx, p -> tbl[(idx + 1).toDouble()] = p }
            tbl
        }
        "Enabled" -> when {
            obj.isGuiElement -> obj.guiEnabled
            obj.className in setOf("ParticleEmitter", "Beam", "Trail") -> obj.emitterEnabled
            obj.className == "ProximityPrompt" -> obj.promptEnabled
            obj.className in CONSTRAINT_CLASSES -> obj.constraintEnabled
            obj.className == "Clouds" -> obj.cloudsEnabled && obj.lightEnabled
            else -> obj.lightEnabled
        }
        "Brightness" -> if (obj.className == "ColorCorrectionEffect") obj.ccBrightness.toDouble() else obj.lightBrightness.toDouble()
        "Range" -> obj.lightRange.toDouble()
        "Intensity" -> if (obj.className == "SunRaysEffect") obj.sunRaysIntensity.toDouble() else obj.lightBrightness.toDouble()
        "TintColor" -> obj.ccTintColor
        "Saturation" -> obj.ccSaturation.toDouble()
        "Contrast" -> obj.ccContrast.toDouble()
        "Visible" -> obj.guiVisible
        "Text" -> obj.labelText
        "PlaceholderText" -> obj.placeholderText
        "TextEditable" -> obj.textEditable
        "ClearTextOnFocus" -> obj.clearTextOnFocus
        "Focused" -> LuauRuntime.SignalProxy(this, textBoxFocusedListeners.getOrPut(obj.id) { mutableListOf() })
        "FocusLost" -> LuauRuntime.SignalProxy(this, textBoxFocusLostListeners.getOrPut(obj.id) { mutableListOf() })
        "LayoutOrder" -> obj.layoutOrder.toDouble()
        "CanvasSize" -> if (obj.className == "SurfaceGui") obj.surfaceCanvasSize else obj.canvasSize
        "AutomaticCanvasSize" -> obj.automaticCanvasSize
        "CanvasPosition" -> obj.canvasPosition
        "ScrollingEnabled" -> obj.scrollingEnabled
        "CellSize" -> obj.cellSize
        "CellPadding" -> obj.cellPadding
        "AspectRatio" -> obj.aspectRatio.toDouble()
        "AspectType" -> obj.aspectType
        "DominantAxis" -> obj.dominantAxis
        "MinSize" -> obj.minSize
        "MaxSize" -> obj.maxSize
        "FlexMode" -> obj.flexMode
        "GrowRatio" -> obj.growRatio.toDouble()
        "ShrinkRatio" -> obj.shrinkRatio.toDouble()
        "Scale" -> obj.uiScale.toDouble()
        "Rotation" -> when {
            obj.isBasePart -> {
                val (rx, ry, rz) = obj.cframe.toEulerAnglesXYZ()
                Vec3(
                    Math.toDegrees(rx.toDouble()).toFloat(),
                    Math.toDegrees(ry.toDouble()).toFloat(),
                    Math.toDegrees(rz.toDouble()).toFloat()
                )
            }
            obj.className == "UIGradient" -> obj.gradientRotation.toDouble()
            else -> obj.guiRotation.toDouble()
        }
        "PaddingTop" -> obj.paddingTop
        "PaddingBottom" -> obj.paddingBottom
        "PaddingLeft" -> obj.paddingLeft
        "PaddingRight" -> obj.paddingRight
        "CurrentPage" -> if (obj.className == "UIPageLayout") pageLayoutChildren(obj).getOrNull(obj.currentPageIndex) else obj.findFirstChild("CurrentPage")
        "Next" -> if (obj.className == "UIPageLayout") {
            NativeFn {
                val pages = pageLayoutChildren(obj)
                if (pages.isNotEmpty()) {
                    obj.currentPageIndex = (obj.currentPageIndex + 1).coerceAtMost(pages.lastIndex)
                    onGuiChanged()
                }
                null
            }
        } else obj.findFirstChild("Next")
        "Previous" -> if (obj.className == "UIPageLayout") {
            NativeFn {
                if (obj.currentPageIndex > 0) {
                    obj.currentPageIndex -= 1
                    onGuiChanged()
                }
                null
            }
        } else obj.findFirstChild("Previous")
        "JumpTo" -> NativeFn { args ->
            val target = args.firstOrNull() as? RbxInstance
            val pages = pageLayoutChildren(obj)
            val idx = pages.indexOfFirst { it === target }
            if (idx >= 0) {
                obj.currentPageIndex = idx
                onGuiChanged()
            }
            null
        }
        "JumpToIndex" -> NativeFn { args ->
            val pages = pageLayoutChildren(obj)
            val idx = ((args.firstOrNull() as? Number)?.toInt() ?: 0).coerceIn(0, (pages.size - 1).coerceAtLeast(0))
            obj.currentPageIndex = idx
            onGuiChanged()
            null
        }
        "BackgroundColor3" -> obj.backgroundColor
        "BackgroundTransparency" -> obj.backgroundTransparency.toDouble()
        "BorderColor3" -> obj.borderColor
        "TextColor3" -> obj.textColor
        "TextSize" -> obj.textSize.toDouble()
        "TextTransparency" -> obj.textTransparency.toDouble()
        "RichText" -> obj.richText
        "AbsoluteSize" -> Vec2(
            obj.guiSize.xScale * currentCameraProxy.viewportWidth + obj.guiSize.xOffset,
            obj.guiSize.yScale * currentCameraProxy.viewportHeight + obj.guiSize.yOffset
        )
        "AbsolutePosition" -> Vec2(
            obj.guiPosition.xScale * currentCameraProxy.viewportWidth + obj.guiPosition.xOffset,
            obj.guiPosition.yScale * currentCameraProxy.viewportHeight + obj.guiPosition.yOffset
        )
        "TweenPosition" -> NativeFn { args ->
            val endPos = args.getOrNull(0) as? com.example.rbx.model.UDim2
            val callerCtx = currentRunContext()
            if (endPos != null) {
                val dir = EasingDirection.fromAny(args.getOrNull(1))
                val style = EasingStyle.fromAny(args.getOrNull(2))
                val time = (args.getOrNull(3) as? Number)?.toFloat() ?: 1f
                val cb = args.getOrNull(5)
                val tween = LuauRuntime.TweenProxy(this, obj, TweenInfo(time, style, dir), mapOf("Position" to endPos))
                if (cb != null) {
                    tween.completedListeners.add(SignalEntry(fn = { callArgs -> callCallable(cb, callArgs) }, once = true, runContext = callerCtx))
                }
                tween.play()
            }
            true
        }
        "TweenSize" -> NativeFn { args ->
            val endSize = args.getOrNull(0) as? com.example.rbx.model.UDim2
            val callerCtx = currentRunContext()
            if (endSize != null) {
                val dir = EasingDirection.fromAny(args.getOrNull(1))
                val style = EasingStyle.fromAny(args.getOrNull(2))
                val time = (args.getOrNull(3) as? Number)?.toFloat() ?: 1f
                val cb = args.getOrNull(5)
                val tween = LuauRuntime.TweenProxy(this, obj, TweenInfo(time, style, dir), mapOf("Size" to endSize))
                if (cb != null) {
                    tween.completedListeners.add(SignalEntry(fn = { callArgs -> callCallable(cb, callArgs) }, once = true, runContext = callerCtx))
                }
                tween.play()
            }
            true
        }
        "TweenSizeAndPosition" -> NativeFn { args ->
            val endSize = args.getOrNull(0) as? com.example.rbx.model.UDim2
            val endPos = args.getOrNull(1) as? com.example.rbx.model.UDim2
            val callerCtx = currentRunContext()
            val goals = HashMap<String, Any?>()
            if (endSize != null) goals["Size"] = endSize
            if (endPos != null) goals["Position"] = endPos
            if (goals.isNotEmpty()) {
                val dir = EasingDirection.fromAny(args.getOrNull(2))
                val style = EasingStyle.fromAny(args.getOrNull(3))
                val time = (args.getOrNull(4) as? Number)?.toFloat() ?: 1f
                val cb = args.getOrNull(6)
                val tween = LuauRuntime.TweenProxy(this, obj, TweenInfo(time, style, dir), goals)
                if (cb != null) {
                    tween.completedListeners.add(SignalEntry(fn = { callArgs -> callCallable(cb, callArgs) }, once = true, runContext = callerCtx))
                }
                tween.play()
            }
            true
        }
        "Image" -> obj.imageUrl
        "ImageColor3" -> obj.imageColor
        "ImageTransparency" -> obj.imageTransparency.toDouble()
        "ScaleType" -> obj.imageScaleType
        "SliceCenter" -> obj.sliceCenter
        "SliceScale" -> obj.sliceScale.toDouble()
        "AnchorPoint" -> obj.anchorPoint
        "ZIndex" -> obj.zIndex.toDouble()
        "Adornee" -> obj.adornee
        "StudsOffset" -> obj.studsOffset
        "MaxDistance" -> obj.maxDistance.toDouble()
        "ActionText" -> obj.actionText
        "ObjectText" -> obj.objectText
        "HoldDuration" -> obj.holdDuration.toDouble()
        "MaxActivationDistance" -> if (obj.className == "ClickDetector") obj.clickMaxDistance.toDouble() else obj.maxActivationDistance.toDouble()
        "Triggered" -> LuauRuntime.SignalProxy(this, promptListeners.getOrPut(obj.id) { mutableListOf() })
        "MouseClick" -> LuauRuntime.SignalProxy(this, clickDetectorListeners.getOrPut(obj.id) { mutableListOf() })
        "DragStart" -> LuauRuntime.SignalProxy(this, dragStartListeners.getOrPut(obj.id) { mutableListOf() })
        "DragContinue" -> LuauRuntime.SignalProxy(this, dragContinueListeners.getOrPut(obj.id) { mutableListOf() })
        "DragEnd" -> LuauRuntime.SignalProxy(this, dragEndListeners.getOrPut(obj.id) { mutableListOf() })
        "ToolTip" -> obj.toolTip
        "CanBeDropped" -> obj.canBeDropped
        "RequiresHandle" -> obj.requiresHandle
        "GripPos" -> obj.gripPos
        "Equipped" -> LuauRuntime.SignalProxy(this, toolEquippedListeners.getOrPut(obj.id) { mutableListOf() })
        "Unequipped" -> LuauRuntime.SignalProxy(this, toolUnequippedListeners.getOrPut(obj.id) { mutableListOf() })
        "Rate" -> obj.particleRate.toDouble()
        "Emit" -> NativeFn { args ->
            val count = (args.firstOrNull() as? Number)?.toInt() ?: 10
            onEmitParticles(obj, count.coerceIn(1, 80))
            null
        }
        "FireServer" -> NativeFn { args ->
            if (currentRunContext() != ScriptRunContext.Client) {
                throw IllegalStateException("FireServer can only be called from a client script")
            }
            val copiedArgs = args.map { deepCopyRemoteValue(it) }
            enqueueRemoteTask {
                multiplayerManager?.sendRemoteEvent(obj.id, null, copiedArgs)
                dispatchSignalList(remoteServerEventListeners[obj.id], listOf(localPlayerInstance) + copiedArgs, obj.name)
            }
            null
        }
        "FireClient" -> NativeFn { args ->
            if (currentRunContext() != ScriptRunContext.Server) {
                throw IllegalStateException("FireClient can only be called from a server script")
            }
            val targetPlayer = args.getOrNull(0) as? RbxInstance
            val payload = if (args.size > 1) args.drop(1) else emptyList()
            val copiedPayload = payload.map { deepCopyRemoteValue(it) }
            enqueueRemoteTask {
                multiplayerManager?.sendRemoteEvent(obj.id, targetPlayer?.name, copiedPayload)
                if (targetPlayer == null || targetPlayer === localPlayerInstance) {
                    dispatchSignalList(remoteClientEventListeners[obj.id], copiedPayload, obj.name)
                } else {
                    dispatchSignalList(remoteClientEventListeners["${obj.id}:${targetPlayer.id}"], copiedPayload, obj.name)
                }
            }
            null
        }
        "FireAllClients" -> NativeFn { args ->
            if (currentRunContext() != ScriptRunContext.Server) {
                throw IllegalStateException("FireAllClients can only be called from a server script")
            }
            val copiedArgs = args.map { deepCopyRemoteValue(it) }
            enqueueRemoteTask {
                multiplayerManager?.sendRemoteEvent(obj.id, null, copiedArgs)
                dispatchSignalList(remoteClientEventListeners[obj.id], copiedArgs, obj.name)
                for (vp in virtualPlayers) {
                    dispatchSignalList(remoteClientEventListeners["${obj.id}:${vp.id}"], copiedArgs, obj.name)
                }
            }
            null
        }
        "OnServerEvent" -> LuauRuntime.SignalProxy(this, remoteServerEventListeners.getOrPut(obj.id) { mutableListOf() })
        "OnClientEvent" -> LuauRuntime.SignalProxy(this, remoteClientEventListeners.getOrPut(obj.id) { mutableListOf() })
        "InvokeServer" -> NativeFn { args ->
            if (currentRunContext() != ScriptRunContext.Client) {
                throw IllegalStateException("InvokeServer can only be called from a client script")
            }
            val copiedArgs = args.map { deepCopyRemoteValue(it) }
            suspendCancellableCoroutine<Any?> { cont ->
                enqueueRemoteTask {
                    multiplayerManager?.sendRemoteEvent(obj.id, null, copiedArgs)
                    val handler = remoteServerInvokeHandlers[obj.id]
                    if (handler == null) {
                        if (cont.isActive) cont.resume(null)
                    } else {
                        scope.launch(LuauCallContext(obj.name, runContext = ScriptRunContext.Server).apply {
                            frames.addLast(CallFrame(obj.name, "<OnServerInvoke>", 0))
                        }) {
                            try {
                                opsBudget = 0
                                val res = handler.invoke(listOf(localPlayerInstance) + copiedArgs)
                                if (cont.isActive) cont.resume(deepCopyRemoteValue(res))
                            } catch (e: Exception) {
                                if (cont.isActive) cont.resumeWithException(e)
                            }
                        }
                    }
                }
            }
        }
        "InvokeClient" -> NativeFn { args ->
            if (currentRunContext() != ScriptRunContext.Server) {
                throw IllegalStateException("InvokeClient can only be called from a server script")
            }
            val targetPlayer = args.getOrNull(0) as? RbxInstance
            val payload = if (args.size > 1) args.drop(1) else emptyList()
            val copiedPayload = payload.map { deepCopyRemoteValue(it) }
            suspendCancellableCoroutine<Any?> { cont ->
                enqueueRemoteTask {
                    multiplayerManager?.sendRemoteEvent(obj.id, targetPlayer?.name, copiedPayload)
                    val handler = remoteClientInvokeHandlers[obj.id]
                    if (handler == null) {
                        if (cont.isActive) cont.resume(null)
                    } else {
                        scope.launch(LuauCallContext(obj.name, runContext = ScriptRunContext.Client).apply {
                            frames.addLast(CallFrame(obj.name, "<OnClientInvoke>", 0))
                        }) {
                            try {
                                opsBudget = 0
                                val res = handler.invoke(copiedPayload)
                                if (cont.isActive) cont.resume(deepCopyRemoteValue(res))
                            } catch (e: Exception) {
                                if (cont.isActive) cont.resumeWithException(e)
                            }
                        }
                    }
                }
            }
        }
        "Fire" -> NativeFn { args ->
            dispatchSignalList(bindableEventListeners[obj.id], args, obj.name)
            null
        }
        "Event" -> LuauRuntime.SignalProxy(this, bindableEventListeners.getOrPut(obj.id) { mutableListOf() })
        "Invoke" -> NativeFn { args ->
            val handler = bindableInvokeHandlers[obj.id]
            handler?.invoke(args)
        }
        "MouseButton1Click", "MouseButton1Down", "Activated" -> if (obj.className == "Tool") {
            LuauRuntime.SignalProxy(this, toolActivatedListeners.getOrPut(obj.id) { mutableListOf() })
        } else {
            LuauRuntime.SignalProxy(this, guiClickListeners.getOrPut(obj.id) { mutableListOf() })
        }
        "ChildAdded" -> LuauRuntime.SignalProxy(this, childAddedListeners.getOrPut(obj.id) { mutableListOf() })
        "ChildRemoved" -> LuauRuntime.SignalProxy(this, childRemovedListeners.getOrPut(obj.id) { mutableListOf() })
        "DescendantAdded" -> LuauRuntime.SignalProxy(this, descendantAddedListeners.getOrPut(obj.id) { mutableListOf() })
        "DescendantRemoving" -> LuauRuntime.SignalProxy(this, descendantRemovingListeners.getOrPut(obj.id) { mutableListOf() })
        "AncestryChanged" -> LuauRuntime.SignalProxy(this, ancestryChangedListeners.getOrPut(obj.id) { mutableListOf() })
        "Changed" -> LuauRuntime.SignalProxy(this, instanceChangedListeners.getOrPut(obj.id) { mutableListOf() })
        "GetPropertyChangedSignal" -> NativeFn { args ->
            val prop = args.firstOrNull()?.toString() ?: ""
            LuauRuntime.SignalProxy(this, propChangedListeners.getOrPut("${obj.id}:$prop") { mutableListOf() })
        }
        "GetAttribute" -> NativeFn { args ->
            val attr = args.firstOrNull()?.toString() ?: ""
            obj.getAttributeValue(attr)
        }
        "SetAttribute" -> NativeFn { args ->
            val attr = args.getOrNull(0)?.toString() ?: return@NativeFn null
            val v = args.getOrNull(1)
            obj.setAttributeValue(attr, v)
            dispatchSignalList(attrChangedListeners["${obj.id}:$attr"], emptyList(), obj.name)
            null
        }
        "GetAttributes" -> NativeFn {
            val tbl = mutableMapOf<Any?, Any?>()
            obj.attributesOrNull?.forEach { (ak, av) -> tbl[ak] = av }
            tbl
        }
        "GetAttributeChangedSignal" -> NativeFn { args ->
            val attr = args.firstOrNull()?.toString() ?: ""
            LuauRuntime.SignalProxy(this, attrChangedListeners.getOrPut("${obj.id}:$attr") { mutableListOf() })
        }
        "SoundId" -> obj.soundId
        "Volume" -> obj.soundVolume.toDouble()
        "Looped" -> obj.soundLooped
        "Playing", "IsPlaying" -> obj.soundPlaying
        "PlaybackSpeed" -> obj.soundPlaybackSpeed.toDouble()
        "RollOffMaxDistance" -> obj.rollOffMaxDistance.toDouble()
        "LowGain" -> obj.eqLowGain.toDouble()
        "MidGain" -> obj.eqMidGain.toDouble()
        "HighGain" -> obj.eqHighGain.toDouble()
        "WetLevel" -> if (obj.className == "EchoSoundEffect" || obj.className == "AudioEcho") obj.echoWetLevel.toDouble() else obj.reverbWetLevel.toDouble()
        "DryLevel" -> obj.echoDryLevel.toDouble()
        "DecayTime" -> obj.reverbDecayTime.toDouble()
        "Threshold" -> obj.compressorThreshold.toDouble()
        "Ratio" -> obj.compressorRatio.toDouble()
        "Level" -> obj.distortionLevel.toDouble()
        "Delay" -> obj.echoDelay.toDouble()
        "Feedback" -> obj.echoFeedback.toDouble()
        "Frequency" -> obj.tremoloFrequency.toDouble()
        "Depth" -> obj.tremoloDepth.toDouble()
        "Octave" -> obj.pitchShiftOctave.toDouble()
        "Ended" -> LuauRuntime.SignalProxy(this, soundEndedListeners.getOrPut(obj.id) { mutableListOf() })
        "TimeLength" -> 0.0
        "TimePosition" -> 0.0
        "Play", "Resume" -> NativeFn {
            if (audioEngine != null) {
                audioEngine.playSoundNow(obj)
            } else {
                obj.soundPlaying = true
            }
            null
        }
        "Stop" -> NativeFn {
            if (audioEngine != null) {
                audioEngine.stopSound(obj)
            } else {
                obj.soundPlaying = false
            }
            dispatchSignalList(soundEndedListeners[obj.id], listOf(obj.soundId), obj.name)
            null
        }
        "Pause" -> NativeFn {
            if (audioEngine != null) {
                audioEngine.pauseSound(obj)
            } else {
                obj.soundPlaying = false
            }
            null
        }
        "Clone" -> NativeFn {
            obj.deepClone("_CLONE_${System.nanoTime()}")
        }
        "Touched" -> LuauRuntime.SignalProxy(this, touchedListeners.getOrPut(obj.id) { mutableListOf() })
        "Hit" -> if (obj.className == "Explosion") LuauRuntime.SignalProxy(this, explosionHitListeners.getOrPut(obj.id) { mutableListOf() }) else obj.findFirstChild("Hit")
        "Raycast" -> NativeFn { args ->
            val origin = args.getOrNull(0) as? Vec3 ?: return@NativeFn null
            val dir = args.getOrNull(1) as? Vec3 ?: return@NativeFn null
            val params = args.getOrNull(2) as? RaycastParamsProxy
            LuauTweenHelper.raycast(
                place = place,
                origin = origin,
                direction = dir,
                filterList = params?.filterList ?: emptyList(),
                isInclude = params?.isInclude ?: false,
                collisionGroup = params?.collisionGroup ?: "Default"
            )
        }
        "Spherecast" -> NativeFn { args ->
            val origin = args.getOrNull(0) as? Vec3 ?: return@NativeFn null
            val radius = (args.getOrNull(1) as? Number)?.toFloat() ?: 1f
            val dir = args.getOrNull(2) as? Vec3 ?: return@NativeFn null
            val params = args.getOrNull(3) as? RaycastParamsProxy
            LuauTweenHelper.spherecast(
                place = place,
                origin = origin,
                radius = radius,
                direction = dir,
                filterList = params?.filterList ?: emptyList(),
                isInclude = params?.isInclude ?: false,
                collisionGroup = params?.collisionGroup ?: "Default"
            )
        }
        "Blockcast" -> NativeFn { args ->
            val cf = args.getOrNull(0) as? CFrame ?: return@NativeFn null
            val sz = args.getOrNull(1) as? Vec3 ?: Vec3.ONE
            val dir = args.getOrNull(2) as? Vec3 ?: return@NativeFn null
            val params = args.getOrNull(3) as? RaycastParamsProxy
            LuauTweenHelper.blockcast(
                place = place,
                cframe = cf,
                size = sz,
                direction = dir,
                filterList = params?.filterList ?: emptyList(),
                isInclude = params?.isInclude ?: false,
                collisionGroup = params?.collisionGroup ?: "Default"
            )
        }
        "GetPartBoundsInBox" -> NativeFn { args ->
            val cf = args.getOrNull(0) as? CFrame ?: CFrame.IDENTITY
            val sz = args.getOrNull(1) as? Vec3 ?: Vec3(4f, 4f, 4f)
            val op = args.getOrNull(2) as? OverlapParamsProxy
            val found = LuauSpatialQuery.getPartBoundsInBox(
                place = place,
                boxCFrame = cf,
                boxSize = sz,
                filterList = op?.filterList ?: emptyList(),
                isInclude = op?.isInclude ?: false,
                maxParts = op?.maxParts ?: 0,
                collisionGroup = op?.collisionGroup ?: "Default"
            )
            val tbl = mutableMapOf<Any?, Any?>()
            found.forEachIndexed { idx, p -> tbl[(idx + 1).toDouble()] = p }
            tbl
        }
        "GetPartBoundsInRadius" -> NativeFn { args ->
            val pos = args.getOrNull(0) as? Vec3 ?: Vec3.ZERO
            val radius = (args.getOrNull(1) as? Number)?.toFloat() ?: 4f
            val op = args.getOrNull(2) as? OverlapParamsProxy
            val found = LuauSpatialQuery.getPartBoundsInRadius(
                place = place,
                position = pos,
                radius = radius,
                filterList = op?.filterList ?: emptyList(),
                isInclude = op?.isInclude ?: false,
                maxParts = op?.maxParts ?: 0,
                collisionGroup = op?.collisionGroup ?: "Default"
            )
            val tbl = mutableMapOf<Any?, Any?>()
            found.forEachIndexed { idx, p -> tbl[(idx + 1).toDouble()] = p }
            tbl
        }
        "GetPartsInPart" -> NativeFn { args ->
            val part = args.getOrNull(0) as? RbxInstance ?: return@NativeFn mutableMapOf<Any?, Any?>()
            val op = args.getOrNull(1) as? OverlapParamsProxy
            val found = LuauSpatialQuery.getPartsInPart(
                place = place,
                sourcePart = part,
                filterList = op?.filterList ?: emptyList(),
                isInclude = op?.isInclude ?: false,
                maxParts = op?.maxParts ?: 0,
                collisionGroup = op?.collisionGroup
            )
            val tbl = mutableMapOf<Any?, Any?>()
            found.forEachIndexed { idx, p -> tbl[(idx + 1).toDouble()] = p }
            tbl
        }
        "GetTeams" -> if (obj.className == "Teams") {
            NativeFn {
                val tbl = mutableMapOf<Any?, Any?>()
                obj.children.filter { it.className == "Team" }.forEachIndexed { idx, t ->
                    tbl[(idx + 1).toDouble()] = t
                }
                tbl
            }
        } else obj.findFirstChild("GetTeams")
        "WaterColor" -> if (obj.className == "Terrain") {
            (obj.getAttributeValue("WaterColor") as? Color3) ?: Color3.fromRgb(12, 84, 92)
        } else obj.findFirstChild("WaterColor")
        "WaterTransparency" -> if (obj.className == "Terrain") {
            (obj.getAttributeValue("WaterTransparency") as? Double) ?: 0.35
        } else obj.findFirstChild("WaterTransparency")
        "WaterWaveSize" -> if (obj.className == "Terrain") {
            (obj.getAttributeValue("WaterWaveSize") as? Double) ?: 0.15
        } else obj.findFirstChild("WaterWaveSize")
        "Clear" -> if (obj.className == "Terrain") {
            NativeFn {
                place.terrainVoxelEngine.clear()
                obj.children.filter { it.hasTag("TerrainVoxel") }.forEach { destroyRbxInstance(it) }
                null
            }
        } else obj.findFirstChild("Clear")
        "FillBlock", "FillBall", "FillCylinder", "FillWedge", "FillRegion" -> if (obj.className == "Terrain") {
            NativeFn { args ->
                spawnTerrainVolume(obj, k, args)
                null
            }
        } else obj.findFirstChild(k)
        "ReadVoxels" -> if (obj.className == "Terrain") {
            NativeFn { args -> readTerrainVoxels(args) }
        } else obj.findFirstChild("ReadVoxels")
        "WriteVoxels" -> if (obj.className == "Terrain") {
            NativeFn { args -> writeTerrainVoxels(args); null }
        } else obj.findFirstChild("WriteVoxels")
        "SetCore" -> if (obj.className == "StarterGui") {
            NativeFn { args ->
                val coreName = args.getOrNull(0)?.toString() ?: ""
                val coreVal = args.getOrNull(1)
                starterGuiCoreState[coreName] = coreVal
                if (coreName == "ChatMakeSystemMessage" && coreVal is Map<*, *>) {
                    val txt = coreVal["Text"]?.toString() ?: ""
                    if (txt.isNotBlank()) onChatPosted("System", txt)
                }
                null
            }
        } else obj.findFirstChild("SetCore")
        "GetCore" -> if (obj.className == "StarterGui") {
            NativeFn { args ->
                val coreName = args.getOrNull(0)?.toString() ?: ""
                starterGuiCoreState[coreName] ?: when (coreName) {
                    "ChatActive", "ResetButtonCallback", "TopbarEnabled" -> true
                    else -> null
                }
            }
        } else obj.findFirstChild("GetCore")
        "SetCoreGuiEnabled" -> if (obj.className == "StarterGui") {
            NativeFn { args ->
                val coreType = args.getOrNull(0)?.toString() ?: "All"
                val enabled = args.getOrNull(1) as? Boolean ?: true
                starterGuiCoreGuiEnabled[coreType] = enabled
                null
            }
        } else obj.findFirstChild("SetCoreGuiEnabled")
        "GetCoreGuiEnabled" -> if (obj.className == "StarterGui") {
            NativeFn { args ->
                val coreType = args.getOrNull(0)?.toString() ?: "All"
                starterGuiCoreGuiEnabled[coreType] ?: true
            }
        } else obj.findFirstChild("GetCoreGuiEnabled")
        "GetService" -> NativeFn { args ->
            val svc = args.firstOrNull()?.toString() ?: ""
            resolveRobloxService(svc)
        }
        "Players" -> PlayersServiceProxy
        "Workspace" -> place.workspace
        "Lighting" -> LightingServiceProxy
        "GetFullName" -> NativeFn {
            val parts = mutableListOf<String>()
            var cur: RbxInstance? = obj
            while (cur != null && cur !== place.root) {
                parts.add(cur.name)
                cur = cur.parent
            }
            parts.reversed().joinToString(".")
        }
        "FindFirstChild" -> NativeFn { args ->
            val target = args.firstOrNull()?.toString() ?: ""
            val rec = args.getOrNull(1) as? Boolean ?: false
            if (obj === place.root &&
                (target == "ServerStorage" || target == "ServerScriptService") &&
                currentRunContext() == ScriptRunContext.Client
            ) {
                null
            } else {
                obj.findFirstChild(target, rec)
            }
        }
        "FindFirstDescendant" -> NativeFn { args ->
            val target = args.firstOrNull()?.toString() ?: ""
            if (obj === place.root &&
                (target == "ServerStorage" || target == "ServerScriptService") &&
                currentRunContext() == ScriptRunContext.Client
            ) {
                null
            } else {
                obj.findFirstChild(target, true)
            }
        }
        "WaitForChild" -> NativeFn { args ->
            val target = args.firstOrNull()?.toString() ?: ""
            if (obj === place.root &&
                (target == "ServerStorage" || target == "ServerScriptService") &&
                currentRunContext() == ScriptRunContext.Client
            ) {
                return@NativeFn null
            }
            obj.findFirstChild(target)?.let { return@NativeFn it }
            val timeoutSec = (args.getOrNull(1) as? Number)?.toDouble()
            suspendCancellableCoroutine<RbxInstance?> { cont ->
                val entry = WaitForChildEntry(target, cont)
                val queue = waitForChildQueue.getOrPut(obj.id) { mutableListOf() }
                queue.add(entry)
                if (timeoutSec != null) {
                    scope.launch {
                        suspendCancellableCoroutine<Double> { tCont ->
                            synchronized(sleepLock) {
                                sleepQueue.add(LuauRuntime.WakeEntry(simTime + timeoutSec.coerceAtLeast(0.016), tCont))
                            }
                        }
                        if (cont.isActive) {
                            queue.remove(entry)
                            cont.resume(obj.findFirstChild(target))
                        }
                    }
                }
            }
        }
        "FindFirstChildOfClass" -> NativeFn { args ->
            val targetCls = args.firstOrNull()?.toString() ?: ""
            val rec = args.getOrNull(1) as? Boolean ?: false
            if (obj === place.root &&
                (targetCls == "ServerStorage" || targetCls == "ServerScriptService") &&
                currentRunContext() == ScriptRunContext.Client
            ) {
                return@NativeFn null
            }
            val pool = if (rec) obj.getDescendants() else obj.children
            pool.firstOrNull { it.className.equals(targetCls, ignoreCase = true) }
        }
        "FindFirstChildWhichIsA" -> NativeFn { args ->
            val targetCls = args.firstOrNull()?.toString() ?: ""
            val rec = args.getOrNull(1) as? Boolean ?: false
            if (obj === place.root &&
                (targetCls == "ServerStorage" || targetCls == "ServerScriptService") &&
                currentRunContext() == ScriptRunContext.Client
            ) {
                return@NativeFn null
            }
            val pool = if (rec) obj.getDescendants() else obj.children
            pool.firstOrNull { it.isA(targetCls) }
        }
        "FindFirstAncestor" -> NativeFn { args ->
            obj.findFirstAncestor(args.firstOrNull()?.toString() ?: "")
        }
        "FindFirstAncestorOfClass", "FindFirstAncestorWhichIsA" -> NativeFn { args ->
            obj.findFirstAncestorOfClass(args.firstOrNull()?.toString() ?: "")
        }
        "IsDescendantOf" -> NativeFn { args ->
            obj.isDescendantOf(args.firstOrNull() as? RbxInstance)
        }
        "IsAncestorOf" -> NativeFn { args ->
            (args.firstOrNull() as? RbxInstance)?.isDescendantOf(obj) == true
        }
        "IsA" -> NativeFn { args ->
            val targetCls = args.firstOrNull()?.toString() ?: ""
            obj.isA(targetCls)
        }
        "GetChildren" -> NativeFn {
            val tbl = mutableMapOf<Any?, Any?>()
            val list = if (obj === place.root && currentRunContext() == ScriptRunContext.Client) {
                obj.children.filter { it.name != "ServerStorage" && it.name != "ServerScriptService" }
            } else obj.children
            list.forEachIndexed { idx, c -> tbl[(idx + 1).toDouble()] = c }
            tbl
        }
        "GetDescendants" -> NativeFn {
            val tbl = mutableMapOf<Any?, Any?>()
            obj.getDescendants().forEachIndexed { idx, c -> tbl[(idx + 1).toDouble()] = c }
            tbl
        }
        "ClearAllChildren" -> NativeFn {
            obj.children.toList().forEach { destroyRbxInstance(it) }
            null
        }
        "Destroy" -> NativeFn {
            destroyRbxInstance(obj)
            null
        }
        else -> {
            if (obj === place.root && (k == "ServerStorage" || k == "ServerScriptService") && currentRunContext() == ScriptRunContext.Client) {
                val sName = coroutineContext[LuauCallContext]?.scriptName ?: "LocalScript"
                onConsoleLog(ConsoleEntry.Level.ERROR, sName, "Client scripts cannot access $k")
                null
            } else {
                val resolvedServiceOrChild =
                    (if (obj === place.root && k in KNOWN_ROBLOX_STUB_SERVICES) resolveRobloxService(k) else null)
                        ?: obj.findFirstChild(k)
                        ?: obj.getRawProperty(k)
                if (resolvedServiceOrChild != null) {
                    resolvedServiceOrChild
                } else {
                    val schemaProp = com.example.rbx.model.RbxApiSchema.getPropertyDescriptor(obj.className, k)
                    if (schemaProp != null) schemaProp.defaultValue else unimplemented(obj.className, k)
                }
            }
        }
    }
}
