package com.example.rbx.model

import java.util.IdentityHashMap

/**
 * Represents a node in the Roblox DataModel hierarchy (Workspace, Part, MeshPart, UnionOperation, Script, Light, etc.).
 */
class RbxInstance(
    val id: String,
    val className: String,
    var name: String = className,
    var parent: RbxInstance? = null
) {
    val children = mutableListOf<RbxInstance>()
    val properties = mutableMapOf<String, Any?>()

    // Cached fast-access fields for 60 FPS engine & physics
    var isBasePart: Boolean = false
    var isSpawnLocation: Boolean = false
    var isSeat: Boolean = false
    var cframe: CFrame = CFrame.IDENTITY
    var size: Vec3 = Vec3(4f, 1.2f, 2f)
    var initialSize: Vec3 = Vec3.ZERO
    var color: Color3 = Color3.MEDIUM_STONE_GREY
    var material: RbxMaterial = RbxMaterial.Plastic
    var shape: PartShape = PartShape.Block
    var transparency: Float = 0f
    var reflectance: Float = 0f
    var anchored: Boolean = true
    var canCollide: Boolean = true
    var canTouch: Boolean = true
    var canQuery: Boolean = true
    var castShadow: Boolean = true
    var topSurface: SurfaceType = SurfaceType.Studs
    var bottomSurface: SurfaceType = SurfaceType.Inlet
    var velocity: Vec3 = Vec3.ZERO
    var rotVelocity: Vec3 = Vec3.ZERO
    var friction: Float = 0.35f
    var restitution: Float = 0.25f
    var density: Float = 1.0f
    var partTags: MutableSet<String> = LinkedHashSet()
    val attributes: MutableMap<String, Any?> = LinkedHashMap()

    // Attachment / Constraint / Mover properties
    var part0: RbxInstance? = null
    var part1: RbxInstance? = null
    var attachment0: RbxInstance? = null
    var attachment1: RbxInstance? = null
    var c0: CFrame = CFrame.IDENTITY
    var c1: CFrame = CFrame.IDENTITY
    var motorTransform: CFrame = CFrame.IDENTITY
    var weldRelCFrame: CFrame? = null
    var constraintEnabled: Boolean = true
    var actuatorType: String = "None"
    var angularVelocityScalar: Float = 0f
    var motorMaxTorque: Float = 10000f
    var ropeLength: Float = 10f
    var springStiffness: Float = 180f
    var springDamping: Float = 14f
    var springFreeLength: Float = 6f
    var maxForce: Vec3 = Vec3(4000f, 4000f, 4000f)
    var moverVelocity: Vec3 = Vec3.ZERO
    var moverForce: Vec3 = Vec3.ZERO
    var moverTargetPos: Vec3 = Vec3.ZERO
    var moverTargetCFrame: CFrame = CFrame.IDENTITY
    var responsiveness: Float = 10f

    // VehicleSeat / Seat properties
    var throttleFloat: Float = 0f
    var steerFloat: Float = 0f
    var maxSpeed: Float = 25f
    var torque: Float = 10f
    var turnSpeed: Float = 1f

    // Animation / KeyframeSequence / Keyframe / Pose properties
    var animationId: String = ""
    var animLoop: Boolean = true
    var animPriority: Int = 2
    var keyframeTime: Float = 0f
    var poseWeight: Float = 1f
    var poseEasingStyle: EasingStyle = EasingStyle.Linear
    var poseEasingDirection: EasingDirection = EasingDirection.Out
    var markerValue: String = ""

    // MeshPart / SpecialMesh / UnionOperation / Decal / Texture / SurfaceAppearance PBR fields
    var meshId: String = ""
    var textureId: String = ""
    var normalMapId: String = ""
    var roughnessMapId: String = ""
    var metalnessMapId: String = ""
    var meshDataBytes: ByteArray? = null
    var childDataBytes: ByteArray? = null
    var meshType: String = ""
    var meshScale: Vec3 = Vec3.ONE

    // Cached visual child lookups for zero-allocation 60 FPS rendering in large places
    var cachedBoundingRadius: Float = 2.4f
    private var visualCachePopulated: Boolean = false
    private var cachedEffectiveTexId: String = ""
    private var cachedSurfaceApp: RbxInstance? = null
    private var cachedSpecialMesh: RbxInstance? = null

    // Light properties
    var lightEnabled: Boolean = true
    var lightColor: Color3 = Color3(1f, 1f, 1f)
    var lightBrightness: Float = 1f
    var lightRange: Float = 16f
    var lightAngle: Float = 90f
    var lightFace: NormalId = NormalId.Front

    // Script properties (including optional binary Luau bytecode & RunContext)
    var scriptSource: String = ""
    var scriptBytecode: ByteArray? = null
    var scriptDisabled: Boolean = false
    var runContext: Int = 0 // 0=Legacy, 1=Server, 2=Client, 3=Plugin

    // Model / Pivot properties
    var primaryPart: RbxInstance? = null
    var worldPivot: CFrame? = null
    var pivotOffset: CFrame = CFrame.IDENTITY

    // ValueBase & UI properties
    var valueData: Any? = null
    var labelText: String = ""
    var placeholderText: String = ""
    var placeholderColor: Color3 = Color3.fromRgb(178, 178, 178)
    var clearTextOnFocus: Boolean = true
    var textEditable: Boolean = true
    var isGuiElement: Boolean = false
    var guiVisible: Boolean = true
    var guiEnabled: Boolean = true
    var ignoreGuiInset: Boolean = false
    var guiPosition: UDim2 = UDim2.ZERO
    var guiSize: UDim2 = UDim2(0f, 100, 0f, 100)
    var anchorPoint: Vec2 = Vec2.ZERO
    var backgroundColor: Color3 = Color3.WHITE
    var backgroundTransparency: Float = 0f
    var borderSizePixel: Int = 1
    var borderColor: Color3 = Color3.fromRgb(27, 42, 53)
    var zIndex: Int = 1
    var clipsDescendants: Boolean = false
    var layoutOrder: Int = 0
    var textColor: Color3 = Color3.BLACK
    var textSize: Float = 14f
    var textTransparency: Float = 0f
    var textScaled: Boolean = false
    var textWrapped: Boolean = false
    var richText: Boolean = false
    var imageUrl: String = ""
    var imageColor: Color3 = Color3.WHITE
    var imageTransparency: Float = 0f
    var cornerRadius: UDim = UDim.ZERO
    var strokeThickness: Float = 1f
    var strokeColor: Color3 = Color3.BLACK
    var listPadding: UDim = UDim.ZERO
    var fillDirectionVertical: Boolean = true
    var horizontalAlignment: Int = 1
    var verticalAlignment: Int = 1
    var paddingTop: UDim = UDim.ZERO
    var paddingBottom: UDim = UDim.ZERO
    var paddingLeft: UDim = UDim.ZERO
    var paddingRight: UDim = UDim.ZERO
    var canvasSize: UDim2 = UDim2(0f, 0, 2f, 0)
    var canvasPosition: Vec2 = Vec2.ZERO
    var scrollingEnabled: Boolean = true
    var scrollBarThickness: Int = 8
    var cellSize: UDim2 = UDim2(0f, 100, 0f, 100)
    var cellPadding: UDim2 = UDim2(0f, 5, 0f, 5)
    var aspectRatio: Float = 1f
    var uiScale: Float = 1f
    var gradientColors: List<ColorSequenceKeypoint> = emptyList()
    var gradientRotation: Float = 0f
    var currentPageIndex: Int = 0
    var studsOffset: Vec3 = Vec3.ZERO
    var maxDistance: Float = 120f
    var adornee: RbxInstance? = null
    var surfaceFace: NormalId = NormalId.Front
    var surfaceCanvasSize: Vec2 = Vec2(800f, 600f)

    // Tool / Backpack properties
    var gripPos: Vec3 = Vec3.ZERO
    var toolTip: String = ""
    var canBeDropped: Boolean = true
    var requiresHandle: Boolean = true

    // ProximityPrompt / ClickDetector properties
    var promptEnabled: Boolean = true
    var actionText: String = "Interact"
    var objectText: String = ""
    var holdDuration: Float = 0f
    var maxActivationDistance: Float = 12f
    var keyboardKeyCode: String = "E"
    var clickMaxDistance: Float = 32f

    // ParticleEmitter / Beam / Trail / Highlight properties
    var emitterEnabled: Boolean = true
    var particleRate: Float = 18f
    var particleSpeed: Float = 5f
    var particleLifetime: Float = 1.6f
    var particleSize: Float = 1f
    var particleColor: Color3 = Color3.WHITE
    var particleLightEmission: Float = 0.6f
    var particleSpreadDeg: Float = 24f
    var beamWidth0: Float = 1f
    var beamWidth1: Float = 1f
    var beamCurveSize0: Float = 0f
    var beamCurveSize1: Float = 0f
    var beamTextureSpeed: Float = 1f
    var trailMinLength: Float = 0.25f
    var highlightFillColor: Color3 = Color3(1f, 0f, 0f)
    var highlightOutlineColor: Color3 = Color3.WHITE
    var highlightFillTransparency: Float = 0.5f
    var highlightOutlineTransparency: Float = 0f

    // Post-processing / Sky / Atmosphere properties
    var ccBrightness: Float = 0f
    var ccContrast: Float = 0f
    var ccSaturation: Float = 0f
    var ccTintColor: Color3 = Color3.WHITE
    var skyBk: String = ""
    var skyDn: String = ""
    var skyFt: String = ""
    var skyLf: String = ""
    var skyRt: String = ""
    var skyUp: String = ""
    var atmoDensity: Float = 0.3f
    var atmoOffset: Float = 0.25f
    var atmoColor: Color3 = Color3.fromRgb(199, 199, 199)
    var atmoDecay: Color3 = Color3.fromRgb(106, 112, 125)
    var atmoGlare: Float = 0f
    var atmoHaze: Float = 0f
    var blurSize: Float = 0f
    var sunRaysIntensity: Float = 0f
    var sunRaysSpread: Float = 0.4f

    // Sound / Audio properties
    var soundId: String = ""
    var soundVolume: Float = 0.5f
    var soundLooped: Boolean = false
    var soundPlaying: Boolean = false
    var soundPlaybackSpeed: Float = 1f
    var rollOffMaxDistance: Float = 120f

    fun addChild(child: RbxInstance) {
        child.parent?.children?.remove(child)
        child.parent = this
        children.add(child)
        visualCachePopulated = false
    }

    fun invalidateVisualCache() {
        visualCachePopulated = false
    }

    private fun copyFieldsTo(copy: RbxInstance) {
        copy.properties.putAll(properties)
        copy.isBasePart = isBasePart
        copy.isSpawnLocation = isSpawnLocation
        copy.isSeat = isSeat
        copy.cframe = cframe
        copy.size = size
        copy.initialSize = initialSize
        copy.color = color
        copy.material = material
        copy.shape = shape
        copy.transparency = transparency
        copy.reflectance = reflectance
        copy.anchored = anchored
        copy.canCollide = canCollide
        copy.canTouch = canTouch
        copy.canQuery = canQuery
        copy.castShadow = castShadow
        copy.topSurface = topSurface
        copy.bottomSurface = bottomSurface
        copy.velocity = velocity
        copy.rotVelocity = rotVelocity
        copy.friction = friction
        copy.restitution = restitution
        copy.density = density
        copy.partTags.addAll(partTags)
        copy.attributes.putAll(attributes)
        copy.part0 = part0
        copy.part1 = part1
        copy.attachment0 = attachment0
        copy.attachment1 = attachment1
        copy.c0 = c0
        copy.c1 = c1
        copy.motorTransform = motorTransform
        copy.weldRelCFrame = weldRelCFrame
        copy.constraintEnabled = constraintEnabled
        copy.actuatorType = actuatorType
        copy.angularVelocityScalar = angularVelocityScalar
        copy.motorMaxTorque = motorMaxTorque
        copy.ropeLength = ropeLength
        copy.springStiffness = springStiffness
        copy.springDamping = springDamping
        copy.springFreeLength = springFreeLength
        copy.maxForce = maxForce
        copy.moverVelocity = moverVelocity
        copy.moverForce = moverForce
        copy.moverTargetPos = moverTargetPos
        copy.moverTargetCFrame = moverTargetCFrame
        copy.responsiveness = responsiveness
        copy.throttleFloat = throttleFloat
        copy.steerFloat = steerFloat
        copy.maxSpeed = maxSpeed
        copy.torque = torque
        copy.turnSpeed = turnSpeed
        copy.animationId = animationId
        copy.animLoop = animLoop
        copy.animPriority = animPriority
        copy.keyframeTime = keyframeTime
        copy.poseWeight = poseWeight
        copy.poseEasingStyle = poseEasingStyle
        copy.poseEasingDirection = poseEasingDirection
        copy.markerValue = markerValue
        copy.meshId = meshId
        copy.textureId = textureId
        copy.normalMapId = normalMapId
        copy.roughnessMapId = roughnessMapId
        copy.metalnessMapId = metalnessMapId
        copy.meshDataBytes = meshDataBytes
        copy.childDataBytes = childDataBytes
        copy.meshType = meshType
        copy.meshScale = meshScale
        copy.lightEnabled = lightEnabled
        copy.lightColor = lightColor
        copy.lightBrightness = lightBrightness
        copy.lightRange = lightRange
        copy.lightAngle = lightAngle
        copy.lightFace = lightFace
        copy.scriptSource = scriptSource
        copy.scriptBytecode = scriptBytecode
        copy.scriptDisabled = scriptDisabled
        copy.runContext = runContext
        copy.primaryPart = primaryPart
        copy.worldPivot = worldPivot
        copy.pivotOffset = pivotOffset
        copy.valueData = valueData
        copy.labelText = labelText
        copy.placeholderText = placeholderText
        copy.placeholderColor = placeholderColor
        copy.clearTextOnFocus = clearTextOnFocus
        copy.textEditable = textEditable
        copy.isGuiElement = isGuiElement
        copy.guiVisible = guiVisible
        copy.guiEnabled = guiEnabled
        copy.ignoreGuiInset = ignoreGuiInset
        copy.guiPosition = guiPosition
        copy.guiSize = guiSize
        copy.anchorPoint = anchorPoint
        copy.backgroundColor = backgroundColor
        copy.backgroundTransparency = backgroundTransparency
        copy.borderSizePixel = borderSizePixel
        copy.borderColor = borderColor
        copy.zIndex = zIndex
        copy.clipsDescendants = clipsDescendants
        copy.layoutOrder = layoutOrder
        copy.textColor = textColor
        copy.textSize = textSize
        copy.textTransparency = textTransparency
        copy.textScaled = textScaled
        copy.textWrapped = textWrapped
        copy.richText = richText
        copy.imageUrl = imageUrl
        copy.imageColor = imageColor
        copy.imageTransparency = imageTransparency
        copy.cornerRadius = cornerRadius
        copy.strokeThickness = strokeThickness
        copy.strokeColor = strokeColor
        copy.listPadding = listPadding
        copy.fillDirectionVertical = fillDirectionVertical
        copy.horizontalAlignment = horizontalAlignment
        copy.verticalAlignment = verticalAlignment
        copy.paddingTop = paddingTop
        copy.paddingBottom = paddingBottom
        copy.paddingLeft = paddingLeft
        copy.paddingRight = paddingRight
        copy.canvasSize = canvasSize
        copy.canvasPosition = canvasPosition
        copy.scrollingEnabled = scrollingEnabled
        copy.scrollBarThickness = scrollBarThickness
        copy.cellSize = cellSize
        copy.cellPadding = cellPadding
        copy.aspectRatio = aspectRatio
        copy.uiScale = uiScale
        copy.gradientColors = gradientColors
        copy.gradientRotation = gradientRotation
        copy.currentPageIndex = currentPageIndex
        copy.studsOffset = studsOffset
        copy.maxDistance = maxDistance
        copy.adornee = adornee
        copy.surfaceFace = surfaceFace
        copy.surfaceCanvasSize = surfaceCanvasSize
        copy.gripPos = gripPos
        copy.toolTip = toolTip
        copy.canBeDropped = canBeDropped
        copy.requiresHandle = requiresHandle
        copy.promptEnabled = promptEnabled
        copy.actionText = actionText
        copy.objectText = objectText
        copy.holdDuration = holdDuration
        copy.maxActivationDistance = maxActivationDistance
        copy.keyboardKeyCode = keyboardKeyCode
        copy.clickMaxDistance = clickMaxDistance
        copy.emitterEnabled = emitterEnabled
        copy.particleRate = particleRate
        copy.particleSpeed = particleSpeed
        copy.particleLifetime = particleLifetime
        copy.particleSize = particleSize
        copy.particleColor = particleColor
        copy.particleLightEmission = particleLightEmission
        copy.particleSpreadDeg = particleSpreadDeg
        copy.beamWidth0 = beamWidth0
        copy.beamWidth1 = beamWidth1
        copy.beamCurveSize0 = beamCurveSize0
        copy.beamCurveSize1 = beamCurveSize1
        copy.beamTextureSpeed = beamTextureSpeed
        copy.trailMinLength = trailMinLength
        copy.highlightFillColor = highlightFillColor
        copy.highlightOutlineColor = highlightOutlineColor
        copy.highlightFillTransparency = highlightFillTransparency
        copy.highlightOutlineTransparency = highlightOutlineTransparency
        copy.ccBrightness = ccBrightness
        copy.ccContrast = ccContrast
        copy.ccSaturation = ccSaturation
        copy.ccTintColor = ccTintColor
        copy.skyBk = skyBk
        copy.skyDn = skyDn
        copy.skyFt = skyFt
        copy.skyLf = skyLf
        copy.skyRt = skyRt
        copy.skyUp = skyUp
        copy.atmoDensity = atmoDensity
        copy.atmoOffset = atmoOffset
        copy.atmoColor = atmoColor
        copy.atmoDecay = atmoDecay
        copy.atmoGlare = atmoGlare
        copy.atmoHaze = atmoHaze
        copy.blurSize = blurSize
        copy.sunRaysIntensity = sunRaysIntensity
        copy.sunRaysSpread = sunRaysSpread
        copy.soundId = soundId
        copy.soundVolume = soundVolume
        copy.soundLooped = soundLooped
        copy.soundPlaying = soundPlaying
        copy.soundPlaybackSpeed = soundPlaybackSpeed
        copy.rollOffMaxDistance = rollOffMaxDistance
    }

    fun deepClone(idSuffix: String = "_CLONE"): RbxInstance {
        val copy = RbxInstance("${id}$idSuffix", className, name)
        copyFieldsTo(copy)

        val cloneMap = IdentityHashMap<RbxInstance, RbxInstance>()
        cloneMap[this] = copy
        fun cloneSubtree(src: RbxInstance, dst: RbxInstance) {
            for (c in src.children) {
                val cc = RbxInstance("${c.id}$idSuffix", c.className, c.name)
                c.copyFieldsTo(cc)
                cloneMap[c] = cc
                dst.addChild(cc)
                cloneSubtree(c, cc)
            }
        }
        cloneSubtree(this, copy)
        // Remap internal references (Welds, Attachments, Adornees, PrimaryPart, ObjectValue) within the cloned hierarchy
        for (cloned in listOf(copy) + copy.getDescendants()) {
            cloned.part0 = cloned.part0?.let { cloneMap[it] ?: it }
            cloned.part1 = cloned.part1?.let { cloneMap[it] ?: it }
            cloned.attachment0 = cloned.attachment0?.let { cloneMap[it] ?: it }
            cloned.attachment1 = cloned.attachment1?.let { cloneMap[it] ?: it }
            cloned.adornee = cloned.adornee?.let { cloneMap[it] ?: it }
            cloned.primaryPart = cloned.primaryPart?.let { cloneMap[it] ?: it }
            if (cloned.valueData is RbxInstance) {
                cloned.valueData = cloneMap[cloned.valueData as RbxInstance] ?: cloned.valueData
            }
        }
        return copy
    }

    fun isDescendantOf(ancestor: RbxInstance?): Boolean {
        if (ancestor == null) return false
        var cur = parent
        while (cur != null) {
            if (cur === ancestor) return true
            cur = cur.parent
        }
        return false
    }

    fun findFirstAncestor(targetName: String): RbxInstance? {
        var cur = parent
        while (cur != null) {
            if (cur.name == targetName) return cur
            cur = cur.parent
        }
        return null
    }

    fun findFirstAncestorOfClass(targetClass: String): RbxInstance? {
        var cur = parent
        while (cur != null) {
            if (cur.className == targetClass) return cur
            cur = cur.parent
        }
        return null
    }

    fun findFirstChild(targetName: String, recursive: Boolean = false): RbxInstance? {
        for (c in children) {
            if (c.name == targetName) return c
        }
        if (recursive) {
            for (c in children) {
                val found = c.findFirstChild(targetName, true)
                if (found != null) return found
            }
        }
        return null
    }

    fun findFirstChildOfClass(targetClass: String): RbxInstance? =
        children.firstOrNull { it.className == targetClass }

    fun getDescendants(): List<RbxInstance> {
        val result = ArrayList<RbxInstance>(64)
        fun walk(node: RbxInstance) {
            for (c in node.children) {
                result.add(c)
                walk(c)
            }
        }
        walk(this)
        return result
    }

    private fun ensureVisualCache() {
        if (visualCachePopulated) return
        visualCachePopulated = true
        cachedSurfaceApp = findFirstChildOfClass("SurfaceAppearance")
        cachedSpecialMesh = findFirstChildOfClass("SpecialMesh")
        cachedEffectiveTexId = when {
            textureId.isNotBlank() -> textureId
            cachedSurfaceApp?.textureId?.isNotBlank() == true -> cachedSurfaceApp!!.textureId
            cachedSpecialMesh?.textureId?.isNotBlank() == true -> cachedSpecialMesh!!.textureId
            else -> children.firstOrNull {
                (it.className == "Decal" || it.className == "Texture") && it.textureId.isNotBlank()
            }?.textureId ?: ""
        }
    }

    fun resolveEffectiveMeshKey(): String? {
        ensureVisualCache()
        if (className == "MeshPart" && meshId.isNotBlank()) return "url:$meshId"
        if ((className == "UnionOperation" || className == "IntersectOperation") && meshDataBytes != null) {
            return "csg:$id"
        }
        val special = cachedSpecialMesh
        if (special != null && special.meshId.isNotBlank()) return "url:${special.meshId}"
        if (className == "MeshPart" && meshDataBytes != null) return "mesh:$id"
        return null
    }

    fun resolveEffectiveTextureId(): String {
        ensureVisualCache()
        return cachedEffectiveTexId
    }

    fun resolveWorldCFrame(): CFrame {
        if (className == "Attachment") {
            val p = parent
            if (p != null && p.isBasePart) return p.cframe * cframe
        }
        return cframe
    }

    fun resolveSurfaceAppearance(): RbxInstance? {
        ensureVisualCache()
        return cachedSurfaceApp
    }

    fun finalizeProperties() {
        isBasePart = className in BASE_PART_CLASSES
        isSpawnLocation = className == "SpawnLocation"
        isSeat = className == "Seat" || className == "VehicleSeat"
        isGuiElement = className in GUI_CLASSES
        name = (properties["Name"] as? String)?.takeIf { it.isNotEmpty() } ?: className

        // Parse Roblox Tags (BinaryString or null-separated String)
        when (val rawTags = properties["Tags"]) {
            is ByteArray -> {
                val decoded = String(rawTags, Charsets.UTF_8)
                decoded.split('\u0000').map { it.trim() }.filter { it.isNotEmpty() }.forEach { partTags.add(it) }
            }
            is String -> {
                rawTags.split('\u0000', ',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { partTags.add(it) }
            }
        }
        (properties["AttributesSerialize"] as? ByteArray)?.let { rawAttrs ->
            decodeAttributesBlob(rawAttrs)
        }

        if (isBasePart) {
            cframe = (properties["CFrame"] as? CFrame) ?: CFrame.IDENTITY
            size = (properties["size"] as? Vec3)
                ?: (properties["Size"] as? Vec3)
                ?: when (className) {
                    "SpawnLocation" -> Vec3(12f, 1f, 12f)
                    else -> Vec3(4f, 1.2f, 2f)
                }
            cachedBoundingRadius = size.length() * 0.5f
            initialSize = (properties["InitialSize"] as? Vec3) ?: Vec3.ZERO

            color = when {
                properties["Color3uint8"] is Color3 -> properties["Color3uint8"] as Color3
                properties["Color"] is Color3 -> properties["Color"] as Color3
                properties["BrickColor"] is Int -> BrickColors.colorFromId(properties["BrickColor"] as Int)
                properties["BrickColor"] is String -> BrickColors.colorFromName(properties["BrickColor"] as String)
                else -> Color3.MEDIUM_STONE_GREY
            }

            material = when (val m = properties["Material"]) {
                is Int -> RbxMaterial.fromEnumValue(m)
                is String -> RbxMaterial.fromName(m)
                else -> RbxMaterial.Plastic
            }

            shape = when (className) {
                "WedgePart" -> PartShape.Wedge
                "CornerWedgePart" -> PartShape.CornerWedge
                else -> when (val s = properties["shape"] ?: properties["Shape"]) {
                    is Int -> PartShape.fromToken(s)
                    is String -> PartShape.fromString(s)
                    else -> PartShape.Block
                }
            }

            transparency = (properties["Transparency"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0f
            reflectance = (properties["Reflectance"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0f
            anchored = (properties["Anchored"] as? Boolean) ?: false
            canCollide = (properties["CanCollide"] as? Boolean) ?: true
            canTouch = (properties["CanTouch"] as? Boolean) ?: true
            canQuery = (properties["CanQuery"] as? Boolean) ?: true
            castShadow = (properties["CastShadow"] as? Boolean) ?: true

            topSurface = when (val ts = properties["TopSurface"]) {
                is Int -> SurfaceType.fromToken(ts)
                is String -> SurfaceType.fromString(ts)
                else -> SurfaceType.Studs
            }
            bottomSurface = when (val bs = properties["BottomSurface"]) {
                is Int -> SurfaceType.fromToken(bs)
                is String -> SurfaceType.fromString(bs)
                else -> SurfaceType.Inlet
            }

            meshId = (properties["MeshId"] as? String)
                ?: (properties["MeshContent"] as? String)
                ?: (properties["AssetId"] as? String)
                ?: ""
            textureId = (properties["TextureID"] as? String)
                ?: (properties["TextureId"] as? String)
                ?: (properties["TextureContent"] as? String)
                ?: ""
            pivotOffset = (properties["PivotOffset"] as? CFrame) ?: CFrame.IDENTITY
            meshDataBytes = (properties["MeshData"] as? ByteArray)
                ?: (properties["MeshData2"] as? ByteArray)
            childDataBytes = properties["ChildData"] as? ByteArray
            velocity = (properties["AssemblyLinearVelocity"] as? Vec3)
                ?: (properties["Velocity"] as? Vec3)
                ?: Vec3.ZERO
            rotVelocity = (properties["AssemblyAngularVelocity"] as? Vec3)
                ?: (properties["RotVelocity"] as? Vec3)
                ?: Vec3.ZERO
            friction = (properties["Friction"] as? Number)?.toFloat()?.coerceIn(0f, 2f) ?: 0.35f
            restitution = (properties["Elasticity"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0.25f
            density = (properties["Density"] as? Number)?.toFloat()?.coerceIn(0.05f, 100f) ?: 1.0f
            if (className == "VehicleSeat") {
                throttleFloat = (properties["ThrottleFloat"] as? Number)?.toFloat()
                    ?: (properties["Throttle"] as? Number)?.toFloat() ?: 0f
                steerFloat = (properties["SteerFloat"] as? Number)?.toFloat()
                    ?: (properties["Steer"] as? Number)?.toFloat() ?: 0f
                maxSpeed = (properties["MaxSpeed"] as? Number)?.toFloat()?.coerceIn(1f, 300f) ?: 25f
                torque = (properties["Torque"] as? Number)?.toFloat()?.coerceIn(0.1f, 500f) ?: 10f
                turnSpeed = (properties["TurnSpeed"] as? Number)?.toFloat()?.coerceIn(0.1f, 20f) ?: 1f
            }
        } else if (isGuiElement) {
            guiVisible = (properties["Visible"] as? Boolean) ?: true
            guiEnabled = (properties["Enabled"] as? Boolean) ?: true
            ignoreGuiInset = (properties["IgnoreGuiInset"] as? Boolean) ?: false
            guiPosition = (properties["Position"] as? UDim2) ?: UDim2.ZERO
            guiSize = (properties["Size"] as? UDim2) ?: when (className) {
                "BillboardGui" -> UDim2(0f, 160, 0f, 44)
                else -> UDim2(0f, 100, 0f, 100)
            }
            anchorPoint = (properties["AnchorPoint"] as? Vec2) ?: Vec2.ZERO
            backgroundColor = (properties["BackgroundColor3"] as? Color3) ?: Color3.WHITE
            backgroundTransparency = (properties["BackgroundTransparency"] as? Number)?.toFloat()?.coerceIn(0f, 1f)
                ?: if (className == "ImageLabel" || className == "ImageButton") 1f else 0f
            borderSizePixel = (properties["BorderSizePixel"] as? Number)?.toInt() ?: 1
            borderColor = (properties["BorderColor3"] as? Color3) ?: Color3.fromRgb(27, 42, 53)
            zIndex = (properties["ZIndex"] as? Number)?.toInt() ?: 1
            clipsDescendants = (properties["ClipsDescendants"] as? Boolean) ?: false
            layoutOrder = (properties["LayoutOrder"] as? Number)?.toInt() ?: 0
            labelText = (properties["Text"] as? String)
                ?: if (className == "TextLabel" || className == "TextButton") name else ""
            placeholderText = (properties["PlaceholderText"] as? String) ?: ""
            placeholderColor = (properties["PlaceholderColor3"] as? Color3) ?: Color3.fromRgb(178, 178, 178)
            clearTextOnFocus = (properties["ClearTextOnFocus"] as? Boolean) ?: true
            textEditable = (properties["TextEditable"] as? Boolean) ?: true
            textColor = (properties["TextColor3"] as? Color3) ?: Color3.fromRgb(27, 42, 53)
            textSize = (properties["TextSize"] as? Number)?.toFloat()?.coerceIn(6f, 96f) ?: 14f
            textTransparency = (properties["TextTransparency"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0f
            textScaled = (properties["TextScaled"] as? Boolean) ?: false
            textWrapped = (properties["TextWrapped"] as? Boolean) ?: false
            richText = (properties["RichText"] as? Boolean) ?: false
            imageUrl = (properties["Image"] as? String) ?: (properties["ImageContent"] as? String) ?: ""
            imageColor = (properties["ImageColor3"] as? Color3) ?: Color3.WHITE
            imageTransparency = (properties["ImageTransparency"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0f
            cornerRadius = (properties["CornerRadius"] as? UDim) ?: UDim(0f, 8)
            strokeThickness = (properties["Thickness"] as? Number)?.toFloat()?.coerceIn(0.5f, 12f) ?: 1f
            strokeColor = (properties["Color"] as? Color3) ?: Color3.BLACK
            listPadding = (properties["Padding"] as? UDim) ?: UDim.ZERO
            val fillDir = properties["FillDirection"]
            fillDirectionVertical = when (fillDir) {
                is Int -> fillDir != 0
                is String -> !fillDir.equals("Horizontal", ignoreCase = true)
                else -> true
            }
            horizontalAlignment = when (val ha = properties["HorizontalAlignment"]) {
                is Int -> ha
                is String -> when {
                    ha.equals("Center", ignoreCase = true) -> 0
                    ha.equals("Right", ignoreCase = true) -> 2
                    else -> 1
                }
                else -> 1
            }
            verticalAlignment = when (val va = properties["VerticalAlignment"]) {
                is Int -> va
                is String -> when {
                    va.equals("Center", ignoreCase = true) -> 0
                    va.equals("Bottom", ignoreCase = true) -> 2
                    else -> 1
                }
                else -> 1
            }
            paddingTop = (properties["PaddingTop"] as? UDim) ?: UDim.ZERO
            paddingBottom = (properties["PaddingBottom"] as? UDim) ?: UDim.ZERO
            paddingLeft = (properties["PaddingLeft"] as? UDim) ?: UDim.ZERO
            paddingRight = (properties["PaddingRight"] as? UDim) ?: UDim.ZERO
            canvasSize = (properties["CanvasSize"] as? UDim2) ?: UDim2(0f, 0, 2f, 0)
            canvasPosition = (properties["CanvasPosition"] as? Vec2) ?: Vec2.ZERO
            scrollingEnabled = (properties["ScrollingEnabled"] as? Boolean) ?: true
            scrollBarThickness = (properties["ScrollBarThickness"] as? Number)?.toInt() ?: 8
            cellSize = (properties["CellSize"] as? UDim2) ?: UDim2(0f, 100, 0f, 100)
            cellPadding = (properties["CellPadding"] as? UDim2) ?: UDim2(0f, 5, 0f, 5)
            aspectRatio = (properties["AspectRatio"] as? Number)?.toFloat()?.coerceIn(0.05f, 20f) ?: 1f
            uiScale = (properties["Scale"] as? Number)?.toFloat()?.coerceIn(0.05f, 10f) ?: 1f
            gradientColors = when (val col = properties["Color"]) {
                is ColorSequence -> col.keypoints
                is Color3 -> listOf(ColorSequenceKeypoint(0f, col), ColorSequenceKeypoint(1f, col))
                else -> emptyList()
            }
            gradientRotation = (properties["Rotation"] as? Number)?.toFloat() ?: 0f
            studsOffset = (properties["StudsOffset"] as? Vec3)
                ?: (properties["StudsOffsetWorldSpace"] as? Vec3)
                ?: Vec3(0f, 2.5f, 0f)
            maxDistance = ((properties["MaxDistance"] as? Number)?.toFloat() ?: 120f).let {
                if (it <= 0f) 1000f else it
            }
            adornee = properties["Adornee"] as? RbxInstance
            surfaceFace = NormalId.fromAny(properties["Face"])
            surfaceCanvasSize = (properties["CanvasSize"] as? Vec2) ?: Vec2(800f, 600f)
        } else {
            when (className) {
                "Tool" -> {
                    gripPos = (properties["GripPos"] as? Vec3)
                        ?: (properties["Grip"] as? CFrame)?.position
                        ?: Vec3.ZERO
                    toolTip = (properties["ToolTip"] as? String) ?: ""
                    canBeDropped = (properties["CanBeDropped"] as? Boolean) ?: true
                    requiresHandle = (properties["RequiresHandle"] as? Boolean) ?: true
                    textureId = (properties["TextureId"] as? String) ?: ""
                }
                "ProximityPrompt" -> {
                    promptEnabled = (properties["Enabled"] as? Boolean) ?: true
                    actionText = (properties["ActionText"] as? String)?.ifBlank { "Interact" } ?: "Interact"
                    objectText = (properties["ObjectText"] as? String) ?: ""
                    holdDuration = (properties["HoldDuration"] as? Number)?.toFloat()?.coerceIn(0f, 10f) ?: 0f
                    maxActivationDistance = (properties["MaxActivationDistance"] as? Number)?.toFloat()?.coerceIn(2f, 48f) ?: 12f
                    keyboardKeyCode = (properties["KeyboardKeyCode"]?.toString()) ?: "E"
                }
                "ClickDetector" -> {
                    clickMaxDistance = (properties["MaxActivationDistance"] as? Number)?.toFloat()?.coerceIn(2f, 128f) ?: 32f
                }
                "ParticleEmitter" -> {
                    emitterEnabled = (properties["Enabled"] as? Boolean) ?: true
                    particleRate = (properties["Rate"] as? Number)?.toFloat()?.coerceIn(0f, 120f) ?: 18f
                    particleSpeed = (properties["Speed"] as? NumberRange)?.mid()?.coerceIn(0f, 80f)
                        ?: (properties["Speed"] as? Number)?.toFloat()?.coerceIn(0f, 80f)
                        ?: 5f
                    particleLifetime = (properties["Lifetime"] as? NumberRange)?.mid()?.coerceIn(0.1f, 15f)
                        ?: (properties["Lifetime"] as? Number)?.toFloat()?.coerceIn(0.1f, 15f)
                        ?: 1.6f
                    particleSize = (properties["Size"] as? NumberSequence)?.firstValue()?.coerceIn(0.1f, 12f)
                        ?: (properties["Size"] as? Number)?.toFloat()?.coerceIn(0.1f, 12f)
                        ?: 1f
                    particleColor = (properties["Color"] as? ColorSequence)?.firstColor()
                        ?: (properties["Color"] as? Color3)
                        ?: Color3.WHITE
                    particleLightEmission = (properties["LightEmission"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0.6f
                    particleSpreadDeg = (properties["SpreadAngle"] as? Vec2)?.x
                        ?: (properties["SpreadAngle"] as? Number)?.toFloat()
                        ?: 24f
                    textureId = (properties["Texture"] as? String) ?: ""
                }
                "ColorCorrectionEffect" -> {
                    lightEnabled = (properties["Enabled"] as? Boolean) ?: true
                    ccBrightness = (properties["Brightness"] as? Number)?.toFloat()?.coerceIn(-1f, 1f) ?: 0f
                    ccContrast = (properties["Contrast"] as? Number)?.toFloat()?.coerceIn(-1f, 1f) ?: 0f
                    ccSaturation = (properties["Saturation"] as? Number)?.toFloat()?.coerceIn(-1f, 1f) ?: 0f
                    ccTintColor = (properties["TintColor"] as? Color3) ?: Color3.WHITE
                }
                "BloomEffect" -> {
                    lightEnabled = (properties["Enabled"] as? Boolean) ?: true
                    lightBrightness = (properties["Intensity"] as? Number)?.toFloat()?.coerceIn(0f, 2f) ?: 0.4f
                }
                "BlurEffect" -> {
                    lightEnabled = (properties["Enabled"] as? Boolean) ?: true
                    blurSize = (properties["Size"] as? Number)?.toFloat()?.coerceIn(0f, 32f) ?: 8f
                }
                "SunRaysEffect" -> {
                    lightEnabled = (properties["Enabled"] as? Boolean) ?: true
                    sunRaysIntensity = (properties["Intensity"] as? Number)?.toFloat()?.coerceIn(0f, 2f) ?: 0.25f
                    sunRaysSpread = (properties["Spread"] as? Number)?.toFloat()?.coerceIn(0.05f, 1f) ?: 0.5f
                }
                "Sky" -> {
                    skyBk = (properties["SkyboxBk"] as? String) ?: ""
                    skyDn = (properties["SkyboxDn"] as? String) ?: ""
                    skyFt = (properties["SkyboxFt"] as? String) ?: ""
                    skyLf = (properties["SkyboxLf"] as? String) ?: ""
                    skyRt = (properties["SkyboxRt"] as? String) ?: ""
                    skyUp = (properties["SkyboxUp"] as? String) ?: ""
                }
                "Atmosphere" -> {
                    atmoDensity = (properties["Density"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0.3f
                    atmoOffset = (properties["Offset"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0.25f
                    atmoColor = (properties["Color"] as? Color3) ?: Color3.fromRgb(199, 199, 199)
                    atmoDecay = (properties["Decay"] as? Color3) ?: Color3.fromRgb(106, 112, 125)
                    atmoGlare = (properties["Glare"] as? Number)?.toFloat()?.coerceIn(0f, 10f) ?: 0f
                    atmoHaze = (properties["Haze"] as? Number)?.toFloat()?.coerceIn(0f, 10f) ?: 0f
                }
                "PointLight", "SpotLight", "SurfaceLight" -> {
                    lightEnabled = (properties["Enabled"] as? Boolean) ?: true
                    lightColor = (properties["Color"] as? Color3) ?: Color3(1f, 1f, 1f)
                    lightBrightness = (properties["Brightness"] as? Number)?.toFloat() ?: 1f
                    lightRange = (properties["Range"] as? Number)?.toFloat() ?: 16f
                    lightAngle = (properties["Angle"] as? Number)?.toFloat() ?: 90f
                    lightFace = NormalId.fromAny(properties["Face"])
                }
                "Beam" -> {
                    emitterEnabled = (properties["Enabled"] as? Boolean) ?: true
                    attachment0 = properties["Attachment0"] as? RbxInstance
                    attachment1 = properties["Attachment1"] as? RbxInstance
                    beamWidth0 = (properties["Width0"] as? Number)?.toFloat()?.coerceIn(0.05f, 32f) ?: 1f
                    beamWidth1 = (properties["Width1"] as? Number)?.toFloat()?.coerceIn(0.05f, 32f) ?: 1f
                    beamCurveSize0 = (properties["CurveSize0"] as? Number)?.toFloat() ?: 0f
                    beamCurveSize1 = (properties["CurveSize1"] as? Number)?.toFloat() ?: 0f
                    beamTextureSpeed = (properties["TextureSpeed"] as? Number)?.toFloat() ?: 1f
                    particleColor = (properties["Color"] as? ColorSequence)?.firstColor()
                        ?: (properties["Color"] as? Color3) ?: Color3.WHITE
                    particleLightEmission = (properties["LightEmission"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0.6f
                    transparency = (properties["Transparency"] as? NumberSequence)?.firstValue()?.coerceIn(0f, 1f)
                        ?: (properties["Transparency"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0f
                    textureId = (properties["Texture"] as? String) ?: ""
                }
                "Trail" -> {
                    emitterEnabled = (properties["Enabled"] as? Boolean) ?: true
                    attachment0 = properties["Attachment0"] as? RbxInstance
                    attachment1 = properties["Attachment1"] as? RbxInstance
                    particleLifetime = (properties["Lifetime"] as? NumberRange)?.mid()?.coerceIn(0.05f, 10f)
                        ?: (properties["Lifetime"] as? Number)?.toFloat()?.coerceIn(0.05f, 10f) ?: 1.2f
                    trailMinLength = (properties["MinLength"] as? Number)?.toFloat()?.coerceIn(0.05f, 5f) ?: 0.2f
                    particleColor = (properties["Color"] as? ColorSequence)?.firstColor()
                        ?: (properties["Color"] as? Color3) ?: Color3.WHITE
                    particleLightEmission = (properties["LightEmission"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0.5f
                    transparency = (properties["Transparency"] as? NumberSequence)?.firstValue()?.coerceIn(0f, 1f)
                        ?: (properties["Transparency"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0f
                    textureId = (properties["Texture"] as? String) ?: ""
                }
                "Highlight" -> {
                    lightEnabled = (properties["Enabled"] as? Boolean) ?: true
                    adornee = properties["Adornee"] as? RbxInstance
                    highlightFillColor = (properties["FillColor"] as? Color3) ?: Color3(1f, 0f, 0f)
                    highlightOutlineColor = (properties["OutlineColor"] as? Color3) ?: Color3.WHITE
                    highlightFillTransparency = (properties["FillTransparency"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0.5f
                    highlightOutlineTransparency = (properties["OutlineTransparency"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0f
                }
                "Attachment" -> {
                    cframe = (properties["CFrame"] as? CFrame)
                        ?: (properties["Position"] as? Vec3)?.let { CFrame.fromTranslation(it.x, it.y, it.z) }
                        ?: CFrame.IDENTITY
                }
                "WeldConstraint", "Weld", "Motor6D", "HingeConstraint", "RopeConstraint", "SpringConstraint",
                "AlignPosition", "AlignOrientation", "LinearVelocity", "BodyVelocity", "BodyForce" -> {
                    constraintEnabled = (properties["Enabled"] as? Boolean) ?: true
                    part0 = properties["Part0"] as? RbxInstance
                    part1 = properties["Part1"] as? RbxInstance
                    attachment0 = properties["Attachment0"] as? RbxInstance
                    attachment1 = properties["Attachment1"] as? RbxInstance
                    c0 = (properties["C0"] as? CFrame) ?: CFrame.IDENTITY
                    c1 = (properties["C1"] as? CFrame) ?: CFrame.IDENTITY
                    motorTransform = (properties["Transform"] as? CFrame) ?: CFrame.IDENTITY
                    actuatorType = (properties["ActuatorType"]?.toString()) ?: "None"
                    angularVelocityScalar = (properties["AngularVelocity"] as? Number)?.toFloat() ?: 0f
                    motorMaxTorque = (properties["MotorMaxTorque"] as? Number)?.toFloat() ?: 10000f
                    ropeLength = (properties["Length"] as? Number)?.toFloat()?.coerceAtLeast(0.1f) ?: 10f
                    springStiffness = (properties["Stiffness"] as? Number)?.toFloat() ?: 180f
                    springDamping = (properties["Damping"] as? Number)?.toFloat() ?: 14f
                    springFreeLength = (properties["FreeLength"] as? Number)?.toFloat()?.coerceAtLeast(0.1f) ?: 6f
                    maxForce = (properties["MaxForce"] as? Vec3)
                        ?: (properties["MaxForce"] as? Number)?.toFloat()?.let { Vec3(it, it, it) }
                        ?: Vec3(4000f, 4000f, 4000f)
                    moverVelocity = (properties["VectorVelocity"] as? Vec3)
                        ?: (properties["Velocity"] as? Vec3)
                        ?: Vec3.ZERO
                    moverForce = (properties["Force"] as? Vec3) ?: Vec3.ZERO
                    moverTargetPos = (properties["Position"] as? Vec3) ?: Vec3.ZERO
                    moverTargetCFrame = (properties["CFrame"] as? CFrame) ?: CFrame.IDENTITY
                    responsiveness = (properties["Responsiveness"] as? Number)?.toFloat()?.coerceIn(1f, 200f) ?: 10f
                }
                "Animation" -> {
                    animationId = (properties["AnimationId"] as? String) ?: ""
                }
                "KeyframeSequence" -> {
                    animLoop = (properties["Loop"] as? Boolean) ?: true
                    animPriority = (properties["Priority"] as? Number)?.toInt() ?: 2
                }
                "Keyframe" -> {
                    keyframeTime = (properties["Time"] as? Number)?.toFloat()?.coerceAtLeast(0f) ?: 0f
                }
                "Pose" -> {
                    cframe = (properties["CFrame"] as? CFrame) ?: CFrame.IDENTITY
                    poseWeight = (properties["Weight"] as? Number)?.toFloat()?.coerceIn(0f, 10f) ?: 1f
                    poseEasingStyle = EasingStyle.fromAny(properties["EasingStyle"])
                    poseEasingDirection = EasingDirection.fromAny(properties["EasingDirection"])
                }
                "NumberPose" -> {
                    valueData = (properties["Value"] as? Number)?.toFloat() ?: 0f
                }
                "KeyframeMarker" -> {
                    markerValue = (properties["Value"] as? String) ?: ""
                }
                "Sound" -> {
                    soundId = (properties["SoundId"] as? String) ?: (properties["AudioContent"] as? String) ?: ""
                    soundVolume = (properties["Volume"] as? Number)?.toFloat()?.coerceIn(0f, 4f) ?: 0.5f
                    soundLooped = (properties["Looped"] as? Boolean) ?: false
                    soundPlaying = (properties["Playing"] as? Boolean) ?: false
                    soundPlaybackSpeed = (properties["PlaybackSpeed"] as? Number)?.toFloat()?.coerceIn(0.25f, 4f) ?: 1f
                    rollOffMaxDistance = (properties["RollOffMaxDistance"] as? Number)?.toFloat()?.coerceAtLeast(5f) ?: 120f
                }
                "Script", "LocalScript", "ModuleScript" -> {
                    scriptSource = (properties["Source"] as? String) ?: ""
                    scriptBytecode = properties["Bytecode"] as? ByteArray
                        ?: properties["ScriptBytecode"] as? ByteArray
                    scriptDisabled = (properties["Disabled"] as? Boolean) ?: false
                    runContext = when (val rc = properties["RunContext"]) {
                        is Number -> rc.toInt()
                        is String -> when (rc.trim().lowercase()) {
                            "server", "1" -> 1
                            "client", "2" -> 2
                            "plugin", "3" -> 3
                            else -> 0
                        }
                        else -> 0
                    }
                }
                "Model" -> {
                    primaryPart = properties["PrimaryPart"] as? RbxInstance
                    worldPivot = properties["WorldPivot"] as? CFrame
                }
                "SpecialMesh", "CylinderMesh", "BlockMesh" -> {
                    meshType = (properties["MeshType"] as? String) ?: (properties["MeshType"]?.toString() ?: "")
                    meshScale = (properties["Scale"] as? Vec3) ?: Vec3.ONE
                    meshId = (properties["MeshId"] as? String) ?: ""
                    textureId = (properties["TextureId"] as? String) ?: ""
                }
                "Decal", "Texture" -> {
                    textureId = (properties["Texture"] as? String)
                        ?: (properties["ColorMapContent"] as? String)
                        ?: (properties["TextureContent"] as? String)
                        ?: ""
                    transparency = (properties["Transparency"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0f
                }
                "SurfaceAppearance" -> {
                    textureId = (properties["ColorMap"] as? String) ?: (properties["ColorMapContent"] as? String) ?: ""
                    normalMapId = (properties["NormalMap"] as? String) ?: (properties["NormalMapContent"] as? String) ?: ""
                    roughnessMapId = (properties["RoughnessMap"] as? String) ?: (properties["RoughnessMapContent"] as? String) ?: ""
                    metalnessMapId = (properties["MetalnessMap"] as? String) ?: (properties["MetalnessMapContent"] as? String) ?: ""
                }
                "Shirt" -> {
                    textureId = (properties["ShirtTemplate"] as? String) ?: ""
                }
                "Pants" -> {
                    textureId = (properties["PantsTemplate"] as? String) ?: ""
                }
                "IntValue", "NumberValue", "StringValue", "BoolValue",
                "ObjectValue", "Color3Value", "Vector3Value", "CFrameValue",
                "BrickColorValue", "Int64Value", "RayValue" -> {
                    valueData = properties["Value"]
                }
            }
        }
    }

    private fun decodeAttributesBlob(bytes: ByteArray) {
        if (bytes.size < 4) return
        runCatching {
            val buf = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            val count = buf.int.coerceIn(0, 256)
            repeat(count) {
                if (buf.remaining() < 5) return
                val nameLen = buf.int
                if (nameLen <= 0 || nameLen > buf.remaining()) return
                val nameBytes = ByteArray(nameLen)
                buf.get(nameBytes)
                val attrName = String(nameBytes, Charsets.UTF_8)
                if (!buf.hasRemaining()) return
                val typeId = buf.get().toInt() and 0xFF
                val parsedVal: Any? = when (typeId) {
                    0x02 -> {
                        if (buf.remaining() < 4) return
                        val len = buf.int
                        if (len < 0 || len > buf.remaining()) return
                        val strB = ByteArray(len)
                        buf.get(strB)
                        String(strB, Charsets.UTF_8)
                    }
                    0x03 -> if (buf.hasRemaining()) (buf.get().toInt() != 0) else return
                    0x05 -> if (buf.remaining() >= 8) buf.double else return
                    0x06 -> if (buf.remaining() >= 4) buf.float.toDouble() else return
                    0x09 -> if (buf.remaining() >= 8) UDim(buf.float, buf.int) else return
                    0x0A -> if (buf.remaining() >= 16) UDim2(buf.float, buf.int, buf.float, buf.int) else return
                    0x0E -> if (buf.remaining() >= 12) Color3(buf.float, buf.float, buf.float) else return
                    0x10 -> if (buf.remaining() >= 12) Vec3(buf.float, buf.float, buf.float) else return
                    0x11 -> if (buf.remaining() >= 8) Vec2(buf.float, buf.float) else return
                    0x13 -> if (buf.remaining() >= 4) BrickColors.colorFromId(buf.int) else return
                    0x17 -> if (buf.remaining() >= 8) NumberRange(buf.float, buf.float) else return
                    0x18 -> {
                        if (buf.remaining() < 4) return
                        val kCnt = buf.int.coerceIn(0, 128)
                        val kps = ArrayList<NumberSequenceKeypoint>(kCnt)
                        repeat(kCnt) {
                            if (buf.remaining() < 12) return
                            kps.add(NumberSequenceKeypoint(buf.float, buf.float, buf.float))
                        }
                        NumberSequence(kps)
                    }
                    0x19 -> {
                        if (buf.remaining() < 4) return
                        val kCnt = buf.int.coerceIn(0, 128)
                        val kps = ArrayList<ColorSequenceKeypoint>(kCnt)
                        repeat(kCnt) {
                            if (buf.remaining() < 20) return
                            val t = buf.float
                            val r = buf.float; val g = buf.float; val b = buf.float
                            buf.float // envelope
                            kps.add(ColorSequenceKeypoint(t, Color3(r, g, b)))
                        }
                        ColorSequence(kps)
                    }
                    0x1A -> if (buf.remaining() >= 16) {
                        RbxRect(Vec2(buf.float, buf.float), Vec2(buf.float, buf.float))
                    } else return
                    else -> return
                }
                attributes[attrName] = parsedVal
            }
        }
    }

    companion object {
        val BASE_PART_CLASSES = setOf(
            "Part", "WedgePart", "CornerWedgePart", "TrussPart",
            "MeshPart", "UnionOperation", "IntersectOperation",
            "SpawnLocation", "Seat", "VehicleSeat"
        )
        val GUI_CLASSES = setOf(
            "ScreenGui", "BillboardGui", "SurfaceGui",
            "Frame", "ScrollingFrame",
            "TextLabel", "TextButton", "TextBox",
            "ImageLabel", "ImageButton",
            "UICorner", "UIStroke", "UIListLayout", "UIGridLayout",
            "UIPageLayout", "UITableLayout", "UIAspectRatioConstraint",
            "UIScale", "UIGradient", "UIPadding"
        )
    }
}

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
    var globalShadows: Boolean = true,
    var tintColor: Color3 = Color3.WHITE,
    var saturation: Float = 0f,
    var contrast: Float = 0f,
    var colorBrightness: Float = 0f,
    var bloomIntensity: Float = 0f,
    var blurSize: Float = 0f,
    var sunRaysIntensity: Float = 0f,
    var sunRaysSpread: Float = 0.4f,
    var atmoDensity: Float = 0f,
    var atmoOffset: Float = 0.25f,
    var atmoColor: Color3 = Color3.fromRgb(199, 199, 199),
    var atmoDecay: Color3 = Color3.fromRgb(106, 112, 125),
    var atmoGlare: Float = 0f,
    var atmoHaze: Float = 0f,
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
    val sounds: List<RbxInstance> = emptyList(),
    val starterGui: RbxInstance? = null,
    val starterPack: RbxInstance? = null,
    val starterPlayer: RbxInstance? = null,
    val starterCharacter: RbxInstance? = null,
    val proximityPrompts: List<RbxInstance> = emptyList(),
    val particleEmitters: List<RbxInstance> = emptyList(),
    val constraints: MutableList<RbxInstance> = mutableListOf(),
    val beamsAndTrails: MutableList<RbxInstance> = mutableListOf(),
    val highlights: MutableList<RbxInstance> = mutableListOf(),
    val avatarRigType: AvatarRigType = AvatarRigType.R6,
    val referencedAssetUrls: Set<String> = emptySet(),
    var gravity: Float = 196.2f,
    var fallenPartsDestroyHeight: Float = -500f,
    val warnings: List<String> = emptyList()
)
