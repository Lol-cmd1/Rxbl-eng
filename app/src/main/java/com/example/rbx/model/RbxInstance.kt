package com.example.rbx.model

import com.example.rbx.engine.TerrainVoxelEngine
import com.example.rbx.parser.CsgConvexHull
import com.example.rbx.parser.DracoAndCsgDecoder
import java.util.Collections
import java.util.IdentityHashMap

data class SurfaceTexInfo(
    val textureId: String,
    val studsPerTileU: Float,
    val studsPerTileV: Float,
    val offsetStudsU: Float,
    val offsetStudsV: Float,
    val faceToken: Int // -1 = whole part, 0..5 = NormalId token
)

/**
 * Represents a node in the Roblox DataModel hierarchy (Workspace, Part, MeshPart, UnionOperation, Script, Light, etc.).
 */
class RbxInstance(
    val id: String,
    val className: String,
    var name: String = className,
    var parent: RbxInstance? = null
) {
    val children: MutableList<RbxInstance> = ArrayList(0)
    var properties: MutableMap<String, Any?> = HashMap(0)

    // Cached fast-access fields for 60 FPS engine & physics
    var isBasePart: Boolean = className in BASE_PART_CLASSES
    var isSpawnLocation: Boolean = className == "SpawnLocation"
    var isSeat: Boolean = className == "Seat" || className == "VehicleSeat"
    var cframe: CFrame = CFrame.IDENTITY
    var size: Vec3 = DEFAULT_PART_SIZE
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
    var partTags: MutableSet<String> = HashSet(0)
    var attributes: MutableMap<String, Any?> = HashMap(0)
    var collisionGroup: String = "Default"

    // Attachment / Constraint / Mover properties
    var part0: RbxInstance? = null
    var part1: RbxInstance? = null
    var attachment0: RbxInstance? = null
    var attachment1: RbxInstance? = null
    var c0: CFrame = CFrame.IDENTITY
    var c1: CFrame = CFrame.IDENTITY
    var motorTransform: CFrame = CFrame.IDENTITY
    var desiredAngle: Float = 0f
    var currentAngle: Float = 0f
    var weldRelCFrame: CFrame? = null
    var constraintEnabled: Boolean = true
    var actuatorType: String = "None"
    var angularVelocityScalar: Float = 0f
    var motorMaxTorque: Float = 10000f
    var ropeLength: Float = 10f
    var springStiffness: Float = 180f
    var springDamping: Float = 14f
    var springFreeLength: Float = 6f
    var maxForce: Vec3 = DEFAULT_MAX_FORCE
    var moverVelocity: Vec3 = Vec3.ZERO
    var moverForce: Vec3 = Vec3.ZERO
    var moverTargetPos: Vec3 = Vec3.ZERO
    var moverTargetCFrame: CFrame = CFrame.IDENTITY
    var responsiveness: Float = 10f
    var limitsEnabled: Boolean = false
    var upperAngle: Float = 45f
    var lowerAngle: Float = -45f
    var upperLimit: Float = 10f
    var lowerLimit: Float = -10f
    var motorMaxAcceleration: Float = 100f
    var targetPosition: Float = 0f
    var targetAngle: Float = 0f
    var servoMaxTorque: Float = 10000f
    var maxVelocity: Float = 100f
    var maxAngularVelocity: Float = 50f
    var angularVelocityVec: Vec3 = Vec3.ZERO
    var torqueVec: Vec3 = Vec3.ZERO
    var forceVec: Vec3 = Vec3.ZERO
    var relativeTo: String = "Attachment0"
    var applyAtCenterOfMass: Boolean = true
    var alignOneAttachment: Boolean = true
    var rigidityEnabled: Boolean = false
    var velocityConstraintMode: String = "Vector"
    var lineDirection: Vec3 = UNIT_X
    var planeTangent: Vec3 = UNIT_X
    var planeBinormal: Vec3 = UNIT_Z
    var lineForceMagnitude: Float = 0f
    var inverseSquareLaw: Boolean = false
    var restAngle: Float = 0f
    var torsionStiffness: Float = 100f
    var torsionDamping: Float = 10f
    var enableFluidForces: Boolean = false

    // IKControl & Layered Clothing (WrapLayer)
    var ikType: String = "Transform"
    var ikEndEffector: RbxInstance? = null
    var ikChainRoot: RbxInstance? = null
    var ikTarget: RbxInstance? = null
    var ikPole: RbxInstance? = null
    var ikWeight: Float = 1f
    var wrapOrder: Int = 1
    var wrapPuffiness: Float = 1f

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
    var physicsDataBytes: ByteArray? = null
    @Volatile
    private var cachedPhysicsHulls: List<CsgConvexHull>? = null
    internal var hasExplicitColor3: Boolean = false
    var meshType: String = ""
    var meshScale: Vec3 = Vec3.ONE
    var studsPerTileU: Float = 2f
    var studsPerTileV: Float = 2f
    var offsetStudsU: Float = 0f
    var offsetStudsV: Float = 0f
    var decalFace: NormalId = NormalId.Front
    var isTiledTexture: Boolean = false

    // Cached visual child lookups for zero-allocation 60 FPS rendering in large places
    var cachedBoundingRadius: Float = 2.4f
    private var visualCachePopulated: Boolean = false
    private var cachedEffectiveTexId: String = ""
    private var cachedSurfaceTexInfo: SurfaceTexInfo? = null
    private var cachedSurfaceApp: RbxInstance? = null
    private var cachedSpecialMesh: RbxInstance? = null

    // Light properties
    var lightEnabled: Boolean = true
    var lightColor: Color3 = Color3.WHITE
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
    var modelScale: Float = 1f

    // Humanoid / Rig / Character Appearance properties
    var humanoidHealth: Float = 100f
    var humanoidMaxHealth: Float = 100f
    var humanoidWalkSpeed: Float = 16f
    var humanoidJumpPower: Float = 50f
    var humanoidJumpHeight: Float = 7.2f
    var humanoidUseJumpPower: Boolean = true
    var humanoidHipHeight: Float = 0f
    var humanoidAutoRotate: Boolean = true
    var humanoidRigType: AvatarRigType = AvatarRigType.R6
    var humanoidPlatformStand: Boolean = false
    var humanoidSit: Boolean = false
    var humanoidSeatPart: RbxInstance? = null
    var humanoidMoveDirection: Vec3 = Vec3.ZERO
    var humanoidWalkToPoint: Vec3 = Vec3.ZERO
    var humanoidWalkToPart: RbxInstance? = null
    var humanoidScale: Float = 1f
    var attachmentPoint: CFrame = CFrame.IDENTITY
    var characterMeshBodyPart: String = ""
    var headColor3: Color3? = null
    var torsoColor3: Color3? = null
    var leftArmColor3: Color3? = null
    var rightArmColor3: Color3? = null
    var leftLegColor3: Color3? = null
    var rightLegColor3: Color3? = null

    // ValueBase & UI properties
    var valueData: Any? = null
    var labelText: String = ""
    var placeholderText: String = ""
    var placeholderColor: Color3 = DEFAULT_PLACEHOLDER_COLOR
    var clearTextOnFocus: Boolean = true
    var textEditable: Boolean = true
    var isGuiElement: Boolean = className in GUI_CLASSES
    var guiVisible: Boolean = true
    var guiEnabled: Boolean = true
    var ignoreGuiInset: Boolean = false
    var guiPosition: UDim2 = UDim2.ZERO
    var guiSize: UDim2 = DEFAULT_GUI_SIZE
    var anchorPoint: Vec2 = Vec2.ZERO
    var backgroundColor: Color3 = Color3.WHITE
    var backgroundTransparency: Float = 0f
    var borderSizePixel: Int = 1
    var borderColor: Color3 = DEFAULT_BORDER_COLOR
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
    var imageScaleType: String = "Stretch"
    var sliceCenter: RbxRect = DEFAULT_SLICE_CENTER
    var sliceScale: Float = 1f
    var cornerRadius: UDim = UDim.ZERO
    var strokeThickness: Float = 1f
    var strokeColor: Color3 = Color3.BLACK
    var strokeTransparency: Float = 0f
    var applyStrokeMode: String = "Contextual"
    var guiRotation: Float = 0f
    var automaticCanvasSize: String = "None"
    var minSize: Vec2 = Vec2.ZERO
    var maxSize: Vec2 = DEFAULT_MAX_SIZE
    var flexMode: String = "None"
    var growRatio: Float = 0f
    var shrinkRatio: Float = 0f
    var aspectType: String = "FitWithinMaxSize"
    var dominantAxis: String = "Width"
    var currentCamera: RbxInstance? = null
    var listPadding: UDim = UDim.ZERO
    var fillDirectionVertical: Boolean = true
    var horizontalAlignment: Int = 1
    var verticalAlignment: Int = 1
    var paddingTop: UDim = UDim.ZERO
    var paddingBottom: UDim = UDim.ZERO
    var paddingLeft: UDim = UDim.ZERO
    var paddingRight: UDim = UDim.ZERO
    var canvasSize: UDim2 = DEFAULT_CANVAS_SIZE
    var canvasPosition: Vec2 = Vec2.ZERO
    var scrollingEnabled: Boolean = true
    var scrollBarThickness: Int = 8
    var cellSize: UDim2 = DEFAULT_GUI_SIZE
    var cellPadding: UDim2 = DEFAULT_CELL_PADDING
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
    var groupColor: Color3 = Color3.WHITE
    var groupTransparency: Float = 0f
    var listWraps: Boolean = false
    var dragEnabled: Boolean = true
    var dragStyle: String = "TranslatePlane"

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
    var highlightFillColor: Color3 = DEFAULT_HIGHLIGHT_FILL
    var highlightOutlineColor: Color3 = Color3.WHITE
    var highlightFillTransparency: Float = 0.5f
    var highlightOutlineTransparency: Float = 0f
    var highlightAlwaysOnTop: Boolean = true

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
    var atmoColor: Color3 = DEFAULT_ATMO_COLOR
    var atmoDecay: Color3 = DEFAULT_ATMO_DECAY
    var atmoGlare: Float = 0f
    var atmoHaze: Float = 0f
    var cloudsEnabled: Boolean = true
    var cloudsCover: Float = 0.5f
    var cloudsDensity: Float = 0.7f
    var cloudsColor: Color3 = Color3.WHITE
    var blurSize: Float = 0f
    var sunRaysIntensity: Float = 0f
    var sunRaysSpread: Float = 0.4f
    var dofFocusDistance: Float = 24f
    var dofInFocusRadius: Float = 16f
    var dofFarIntensity: Float = 0.25f
    var dofNearIntensity: Float = 0.1f

    // Sound / Audio / DSP properties
    var soundId: String = ""
    var soundVolume: Float = 0.5f
    var soundLooped: Boolean = false
    var soundPlaying: Boolean = false
    var soundPlaybackSpeed: Float = 1f
    var rollOffMaxDistance: Float = 120f
    var soundGroup: RbxInstance? = null
    var eqLowGain: Float = 0f
    var eqMidGain: Float = 0f
    var eqHighGain: Float = 0f
    var reverbWetLevel: Float = -6f
    var reverbDecayTime: Float = 1.2f
    var compressorThreshold: Float = -18f
    var compressorRatio: Float = 3f
    var distortionLevel: Float = 0.5f
    var echoDelay: Float = 0.5f
    var echoFeedback: Float = 0.4f
    var echoDryLevel: Float = 0f
    var echoWetLevel: Float = -6f
    var tremoloFrequency: Float = 5f
    var tremoloDepth: Float = 0.5f
    var pitchShiftOctave: Float = 1f
    var audioWireSource: RbxInstance? = null
    var audioWireTarget: RbxInstance? = null

    fun addChild(child: RbxInstance) {
        child.parent?.children?.remove(child)
        child.parent = this
        children.add(child)
        invalidateVisualCache()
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
        copy.collisionGroup = collisionGroup
        copy.part0 = part0
        copy.part1 = part1
        copy.attachment0 = attachment0
        copy.attachment1 = attachment1
        copy.c0 = c0
        copy.c1 = c1
        copy.motorTransform = motorTransform
        copy.desiredAngle = desiredAngle
        copy.currentAngle = currentAngle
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
        copy.limitsEnabled = limitsEnabled
        copy.upperAngle = upperAngle
        copy.lowerAngle = lowerAngle
        copy.upperLimit = upperLimit
        copy.lowerLimit = lowerLimit
        copy.motorMaxAcceleration = motorMaxAcceleration
        copy.targetPosition = targetPosition
        copy.targetAngle = targetAngle
        copy.servoMaxTorque = servoMaxTorque
        copy.maxVelocity = maxVelocity
        copy.maxAngularVelocity = maxAngularVelocity
        copy.angularVelocityVec = angularVelocityVec
        copy.torqueVec = torqueVec
        copy.forceVec = forceVec
        copy.relativeTo = relativeTo
        copy.applyAtCenterOfMass = applyAtCenterOfMass
        copy.alignOneAttachment = alignOneAttachment
        copy.rigidityEnabled = rigidityEnabled
        copy.velocityConstraintMode = velocityConstraintMode
        copy.lineDirection = lineDirection
        copy.planeTangent = planeTangent
        copy.planeBinormal = planeBinormal
        copy.lineForceMagnitude = lineForceMagnitude
        copy.inverseSquareLaw = inverseSquareLaw
        copy.restAngle = restAngle
        copy.torsionStiffness = torsionStiffness
        copy.torsionDamping = torsionDamping
        copy.enableFluidForces = enableFluidForces
        copy.ikType = ikType
        copy.ikEndEffector = ikEndEffector
        copy.ikChainRoot = ikChainRoot
        copy.ikTarget = ikTarget
        copy.ikPole = ikPole
        copy.ikWeight = ikWeight
        copy.wrapOrder = wrapOrder
        copy.wrapPuffiness = wrapPuffiness
        copy.groupColor = groupColor
        copy.groupTransparency = groupTransparency
        copy.listWraps = listWraps
        copy.dragEnabled = dragEnabled
        copy.dragStyle = dragStyle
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
        copy.physicsDataBytes = physicsDataBytes
        copy.cachedPhysicsHulls = cachedPhysicsHulls
        copy.meshType = meshType
        copy.meshScale = meshScale
        copy.studsPerTileU = studsPerTileU
        copy.studsPerTileV = studsPerTileV
        copy.offsetStudsU = offsetStudsU
        copy.offsetStudsV = offsetStudsV
        copy.decalFace = decalFace
        copy.isTiledTexture = isTiledTexture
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
        copy.modelScale = modelScale
        copy.humanoidHealth = humanoidHealth
        copy.humanoidMaxHealth = humanoidMaxHealth
        copy.humanoidWalkSpeed = humanoidWalkSpeed
        copy.humanoidJumpPower = humanoidJumpPower
        copy.humanoidJumpHeight = humanoidJumpHeight
        copy.humanoidUseJumpPower = humanoidUseJumpPower
        copy.humanoidHipHeight = humanoidHipHeight
        copy.humanoidAutoRotate = humanoidAutoRotate
        copy.humanoidRigType = humanoidRigType
        copy.humanoidPlatformStand = humanoidPlatformStand
        copy.humanoidSit = humanoidSit
        copy.humanoidSeatPart = humanoidSeatPart
        copy.humanoidMoveDirection = humanoidMoveDirection
        copy.humanoidWalkToPoint = humanoidWalkToPoint
        copy.humanoidWalkToPart = humanoidWalkToPart
        copy.humanoidScale = humanoidScale
        copy.attachmentPoint = attachmentPoint
        copy.characterMeshBodyPart = characterMeshBodyPart
        copy.headColor3 = headColor3
        copy.torsoColor3 = torsoColor3
        copy.leftArmColor3 = leftArmColor3
        copy.rightArmColor3 = rightArmColor3
        copy.leftLegColor3 = leftLegColor3
        copy.rightLegColor3 = rightLegColor3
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
        copy.imageScaleType = imageScaleType
        copy.sliceCenter = sliceCenter
        copy.sliceScale = sliceScale
        copy.cornerRadius = cornerRadius
        copy.strokeThickness = strokeThickness
        copy.strokeColor = strokeColor
        copy.strokeTransparency = strokeTransparency
        copy.applyStrokeMode = applyStrokeMode
        copy.guiRotation = guiRotation
        copy.automaticCanvasSize = automaticCanvasSize
        copy.minSize = minSize
        copy.maxSize = maxSize
        copy.flexMode = flexMode
        copy.growRatio = growRatio
        copy.shrinkRatio = shrinkRatio
        copy.aspectType = aspectType
        copy.dominantAxis = dominantAxis
        copy.currentCamera = currentCamera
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
        copy.highlightAlwaysOnTop = highlightAlwaysOnTop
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
        copy.cloudsEnabled = cloudsEnabled
        copy.cloudsCover = cloudsCover
        copy.cloudsDensity = cloudsDensity
        copy.cloudsColor = cloudsColor
        copy.blurSize = blurSize
        copy.sunRaysIntensity = sunRaysIntensity
        copy.sunRaysSpread = sunRaysSpread
        copy.dofFocusDistance = dofFocusDistance
        copy.dofInFocusRadius = dofInFocusRadius
        copy.dofFarIntensity = dofFarIntensity
        copy.dofNearIntensity = dofNearIntensity
        copy.soundId = soundId
        copy.soundVolume = soundVolume
        copy.soundLooped = soundLooped
        copy.soundPlaying = soundPlaying
        copy.soundPlaybackSpeed = soundPlaybackSpeed
        copy.rollOffMaxDistance = rollOffMaxDistance
        copy.soundGroup = soundGroup
        copy.eqLowGain = eqLowGain
        copy.eqMidGain = eqMidGain
        copy.eqHighGain = eqHighGain
        copy.reverbWetLevel = reverbWetLevel
        copy.reverbDecayTime = reverbDecayTime
        copy.compressorThreshold = compressorThreshold
        copy.compressorRatio = compressorRatio
        copy.distortionLevel = distortionLevel
        copy.echoDelay = echoDelay
        copy.echoFeedback = echoFeedback
        copy.echoDryLevel = echoDryLevel
        copy.echoWetLevel = echoWetLevel
        copy.tremoloFrequency = tremoloFrequency
        copy.tremoloDepth = tremoloDepth
        copy.pitchShiftOctave = pitchShiftOctave
        copy.audioWireSource = audioWireSource
        copy.audioWireTarget = audioWireTarget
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

    fun invalidateVisualCache() {
        visualCachePopulated = false
        cachedEffectiveTexId = ""
        cachedSurfaceTexInfo = null
        cachedSurfaceApp = null
        cachedSpecialMesh = null
    }

    private fun ensureVisualCache() {
        if (visualCachePopulated) return
        visualCachePopulated = true
        cachedSurfaceApp = findFirstChildOfClass("SurfaceAppearance")
        cachedSpecialMesh = findFirstChildOfClass("SpecialMesh")
        val surfChild = children.firstOrNull {
            (it.className == "Texture" || it.className == "Decal") && it.textureId.isNotBlank()
        }
        cachedEffectiveTexId = when {
            textureId.isNotBlank() -> textureId
            cachedSurfaceApp?.textureId?.isNotBlank() == true -> cachedSurfaceApp!!.textureId
            cachedSpecialMesh?.textureId?.isNotBlank() == true -> cachedSpecialMesh!!.textureId
            surfChild != null -> surfChild.textureId
            else -> ""
        }
        cachedSurfaceTexInfo = when {
            textureId.isNotBlank() -> SurfaceTexInfo(textureId, 0f, 0f, 0f, 0f, -1)
            cachedSurfaceApp?.textureId?.isNotBlank() == true ->
                SurfaceTexInfo(cachedSurfaceApp!!.textureId, 0f, 0f, 0f, 0f, -1)
            cachedSpecialMesh?.textureId?.isNotBlank() == true ->
                SurfaceTexInfo(cachedSpecialMesh!!.textureId, 0f, 0f, 0f, 0f, -1)
            surfChild != null -> SurfaceTexInfo(
                textureId = surfChild.textureId,
                studsPerTileU = if (surfChild.className == "Texture") surfChild.studsPerTileU else 0f,
                studsPerTileV = if (surfChild.className == "Texture") surfChild.studsPerTileV else 0f,
                offsetStudsU = surfChild.offsetStudsU,
                offsetStudsV = surfChild.offsetStudsV,
                faceToken = surfChild.decalFace.token
            )
            else -> null
        }
    }

    fun resolvePhysicsHulls(): List<CsgConvexHull> {
        cachedPhysicsHulls?.let { return it }
        val bytes = physicsDataBytes
        val decoded = if (bytes != null) DracoAndCsgDecoder.decodeCsgPhysicsData(bytes) else emptyList()
        cachedPhysicsHulls = decoded
        return decoded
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

    fun resolveEffectiveSurfaceTexInfo(): SurfaceTexInfo? {
        ensureVisualCache()
        return cachedSurfaceTexInfo
    }

    fun resolveWorldCFrame(): CFrame {
        if (className == "Attachment" || className == "Bone") {
            val p = parent
            if (p != null && (p.isBasePart || p.className == "Bone")) {
                return p.resolveWorldCFrame() * cframe * motorTransform
            }
        }
        return cframe
    }

    fun resolveSurfaceAppearance(): RbxInstance? {
        ensureVisualCache()
        return cachedSurfaceApp
    }

    fun finalizeProperties(pruneConsumed: Boolean = false, preserveDirectFields: Boolean = false) {
        isBasePart = className in BASE_PART_CLASSES
        isSpawnLocation = className == "SpawnLocation"
        isSeat = className == "Seat" || className == "VehicleSeat"
        isGuiElement = className in GUI_CLASSES
        (properties["Name"] as? String)?.takeIf { it.isNotEmpty() }?.let { name = it }
        if (!preserveDirectFields && properties["Name"] == null) name = className

        // Parse Roblox Tags (BinaryString or null-separated String)
        when (val rawTags = properties["Tags"]) {
            is ByteArray -> parseTagsBytes(rawTags)
            is String -> parseTagsString(rawTags)
        }
        (properties["AttributesSerialize"] as? ByteArray)?.let { rawAttrs ->
            decodeAttributesBlob(rawAttrs)
        }

        if (isBasePart) {
            if (!preserveDirectFields) {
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
                physicsDataBytes = properties["PhysicsData"] as? ByteArray
                cachedPhysicsHulls = null
                collisionGroup = (properties["CollisionGroup"] as? String)?.ifBlank { "Default" } ?: "Default"
                velocity = (properties["AssemblyLinearVelocity"] as? Vec3)
                    ?: (properties["Velocity"] as? Vec3)
                    ?: Vec3.ZERO
                rotVelocity = (properties["AssemblyAngularVelocity"] as? Vec3)
                    ?: (properties["RotVelocity"] as? Vec3)
                    ?: Vec3.ZERO
                friction = (properties["Friction"] as? Number)?.toFloat()?.coerceIn(0f, 2f) ?: 0.35f
                restitution = (properties["Elasticity"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0.25f
                density = (properties["Density"] as? Number)?.toFloat()?.coerceIn(0.05f, 100f) ?: 1.0f
                enableFluidForces = (properties["EnableFluidForces"] as? Boolean) ?: false
            } else {
                (properties["CFrame"] as? CFrame)?.let { cframe = it }
                ((properties["size"] as? Vec3) ?: (properties["Size"] as? Vec3))?.let {
                    size = it
                    cachedBoundingRadius = it.length() * 0.5f
                }
                (properties["InitialSize"] as? Vec3)?.let { initialSize = it }
                (properties["MeshId"] as? String
                    ?: properties["MeshContent"] as? String
                    ?: properties["AssetId"] as? String)?.let { meshId = it }
                (properties["TextureID"] as? String
                    ?: properties["TextureId"] as? String
                    ?: properties["TextureContent"] as? String)?.let { textureId = it }
                (properties["MeshData"] as? ByteArray ?: properties["MeshData2"] as? ByteArray)?.let { meshDataBytes = it }
                (properties["ChildData"] as? ByteArray)?.let { childDataBytes = it }
                (properties["PhysicsData"] as? ByteArray)?.let { physicsDataBytes = it }
                cachedPhysicsHulls = null
            }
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
            imageScaleType = when (val st = properties["ScaleType"]) {
                is Number -> when (st.toInt()) {
                    1 -> "Slice"
                    2 -> "Tile"
                    3 -> "Fit"
                    4 -> "Crop"
                    else -> "Stretch"
                }
                is String -> st.substringAfterLast('.').ifBlank { "Stretch" }
                else -> "Stretch"
            }
            sliceCenter = (properties["SliceCenter"] as? RbxRect) ?: RbxRect()
            sliceScale = (properties["SliceScale"] as? Number)?.toFloat()?.coerceIn(0.05f, 10f) ?: 1f
            cornerRadius = (properties["CornerRadius"] as? UDim) ?: UDim(0f, 8)
            strokeThickness = (properties["Thickness"] as? Number)?.toFloat()?.coerceIn(0.5f, 12f) ?: 1f
            strokeColor = (properties["Color"] as? Color3) ?: Color3.BLACK
            strokeTransparency = (properties["Transparency"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0f
            applyStrokeMode = (properties["ApplyStrokeMode"]?.toString()) ?: "Contextual"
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
            automaticCanvasSize = when (val acs = properties["AutomaticCanvasSize"] ?: properties["AutomaticSize"]) {
                is Int -> when (acs) { 1 -> "X"; 2 -> "Y"; 3 -> "XY"; else -> "None" }
                is String -> acs.ifBlank { "None" }
                else -> "None"
            }
            minSize = (properties["MinSize"] as? Vec2) ?: Vec2.ZERO
            maxSize = (properties["MaxSize"] as? Vec2) ?: Vec2(100000f, 100000f)
            flexMode = when (val fm = properties["FlexMode"]) {
                is Int -> when (fm) { 1 -> "Fill"; 2 -> "Custom"; 3 -> "Shrink"; else -> "None" }
                is String -> fm.ifBlank { "None" }
                else -> "None"
            }
            growRatio = (properties["GrowRatio"] as? Number)?.toFloat()?.coerceIn(0f, 20f) ?: 0f
            shrinkRatio = (properties["ShrinkRatio"] as? Number)?.toFloat()?.coerceIn(0f, 20f) ?: 0f
            aspectType = (properties["AspectType"]?.toString()) ?: "FitWithinMaxSize"
            dominantAxis = (properties["DominantAxis"]?.toString()) ?: "Width"
            currentCamera = properties["CurrentCamera"] as? RbxInstance
            cellSize = (properties["CellSize"] as? UDim2) ?: UDim2(0f, 100, 0f, 100)
            cellPadding = (properties["CellPadding"] as? UDim2) ?: UDim2(0f, 5, 0f, 5)
            aspectRatio = (properties["AspectRatio"] as? Number)?.toFloat()?.coerceIn(0.05f, 20f) ?: 1f
            uiScale = (properties["Scale"] as? Number)?.toFloat()?.coerceIn(0.05f, 10f) ?: 1f
            gradientColors = when (val col = properties["Color"]) {
                is ColorSequence -> col.keypoints
                is Color3 -> listOf(ColorSequenceKeypoint(0f, col), ColorSequenceKeypoint(1f, col))
                else -> emptyList()
            }
            if (className == "UIGradient") {
                gradientRotation = (properties["Rotation"] as? Number)?.toFloat() ?: 0f
            } else {
                guiRotation = (properties["Rotation"] as? Number)?.toFloat() ?: 0f
            }
            studsOffset = (properties["StudsOffset"] as? Vec3)
                ?: (properties["StudsOffsetWorldSpace"] as? Vec3)
                ?: Vec3(0f, 2.5f, 0f)
            maxDistance = ((properties["MaxDistance"] as? Number)?.toFloat() ?: 120f).let {
                if (it <= 0f) 1000f else it
            }
            adornee = properties["Adornee"] as? RbxInstance
            surfaceFace = NormalId.fromAny(properties["Face"])
            surfaceCanvasSize = (properties["CanvasSize"] as? Vec2) ?: Vec2(800f, 600f)
            groupColor = (properties["GroupColor3"] as? Color3) ?: Color3.WHITE
            groupTransparency = (properties["GroupTransparency"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0f
            listWraps = (properties["Wraps"] as? Boolean) ?: false
            dragEnabled = (properties["Enabled"] as? Boolean) ?: true
            dragStyle = (properties["DragStyle"]?.toString()) ?: "TranslatePlane"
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
                "Clouds" -> {
                    cloudsEnabled = (properties["Enabled"] as? Boolean) ?: true
                    cloudsCover = (properties["Cover"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0.5f
                    cloudsDensity = (properties["Density"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0.7f
                    cloudsColor = (properties["Color"] as? Color3) ?: Color3.WHITE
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
                    val dm = properties["DepthMode"]
                    highlightAlwaysOnTop = when (dm) {
                        is Number -> dm.toInt() != 1
                        is String -> !dm.contains("Occluded", ignoreCase = true)
                        else -> true
                    }
                }
                "Attachment", "Bone" -> {
                    cframe = (properties["CFrame"] as? CFrame)
                        ?: (properties["Position"] as? Vec3)?.let { CFrame.fromTranslation(it.x, it.y, it.z) }
                        ?: CFrame.IDENTITY
                    motorTransform = (properties["Transform"] as? CFrame) ?: CFrame.IDENTITY
                }
                "Camera" -> {
                    cframe = (properties["CFrame"] as? CFrame) ?: CFrame.IDENTITY
                    lightAngle = (properties["FieldOfView"] as? Number)?.toFloat()?.coerceIn(10f, 120f) ?: 70f
                }
                "WeldConstraint", "Weld", "ManualWeld", "Glue", "Snap", "Motor6D", "Rotate", "HingeConstraint", "RopeConstraint", "SpringConstraint",
                "BallSocketConstraint", "PrismaticConstraint", "CylindricalConstraint",
                "PlaneConstraint", "RigidConstraint", "RodConstraint", "TorsionSpringConstraint",
                "UniversalConstraint", "LineForce", "NoCollisionConstraint",
                "AlignPosition", "AlignOrientation", "LinearVelocity", "BodyVelocity", "BodyForce",
                "BodyGyro", "BodyPosition", "BodyAngularVelocity",
                "VectorForce", "Torque", "AngularVelocity" -> {
                    constraintEnabled = (properties["Enabled"] as? Boolean) ?: true
                    part0 = properties["Part0"] as? RbxInstance
                    part1 = properties["Part1"] as? RbxInstance
                    attachment0 = properties["Attachment0"] as? RbxInstance
                    attachment1 = properties["Attachment1"] as? RbxInstance
                    c0 = (properties["C0"] as? CFrame) ?: CFrame.IDENTITY
                    c1 = (properties["C1"] as? CFrame) ?: CFrame.IDENTITY
                    motorTransform = (properties["Transform"] as? CFrame) ?: CFrame.IDENTITY
                    desiredAngle = (properties["DesiredAngle"] as? Number)?.toFloat() ?: 0f
                    currentAngle = (properties["CurrentAngle"] as? Number)?.toFloat() ?: 0f
                    actuatorType = (properties["ActuatorType"]?.toString()) ?: "None"
                    angularVelocityScalar = (properties["AngularVelocity"] as? Number)?.toFloat() ?: 0f
                    angularVelocityVec = (properties["AngularVelocity"] as? Vec3) ?: Vec3.ZERO
                    motorMaxTorque = (properties["MotorMaxTorque"] as? Number)?.toFloat()
                        ?: (properties["MaxTorque"] as? Number)?.toFloat() ?: 10000f
                    ropeLength = (properties["Length"] as? Number)?.toFloat()?.coerceAtLeast(0.1f) ?: 10f
                    springStiffness = (properties["P"] as? Number)?.toFloat()
                        ?: (properties["Stiffness"] as? Number)?.toFloat()
                        ?: when (className) {
                            "BodyGyro" -> 3000f
                            "BodyPosition" -> 10000f
                            "BodyAngularVelocity" -> 1250f
                            else -> 180f
                        }
                    springDamping = (properties["D"] as? Number)?.toFloat()
                        ?: (properties["Damping"] as? Number)?.toFloat()
                        ?: when (className) {
                            "BodyGyro" -> 500f
                            "BodyPosition" -> 1250f
                            else -> 14f
                        }
                    springFreeLength = (properties["FreeLength"] as? Number)?.toFloat()?.coerceAtLeast(0.1f) ?: 6f
                    maxForce = if (className == "BodyGyro" || className == "BodyAngularVelocity") {
                        (properties["MaxTorque"] as? Vec3)
                            ?: (properties["maxTorque"] as? Vec3)
                            ?: (properties["MaxTorque"] as? Number)?.toFloat()?.let { Vec3(it, it, it) }
                            ?: if (className == "BodyGyro") Vec3(400000f, 0f, 400000f) else Vec3(4000f, 4000f, 4000f)
                    } else {
                        (properties["MaxForce"] as? Vec3)
                            ?: (properties["maxForce"] as? Vec3)
                            ?: (properties["MaxForce"] as? Number)?.toFloat()?.let { Vec3(it, it, it) }
                            ?: Vec3(4000f, 4000f, 4000f)
                    }
                    moverVelocity = (properties["VectorVelocity"] as? Vec3)
                        ?: (properties["Velocity"] as? Vec3)
                        ?: (properties["velocity"] as? Vec3)
                        ?: Vec3.ZERO
                    moverForce = (properties["Force"] as? Vec3) ?: (properties["force"] as? Vec3) ?: Vec3.ZERO
                    forceVec = (properties["Force"] as? Vec3) ?: Vec3.ZERO
                    torqueVec = (properties["Torque"] as? Vec3) ?: Vec3.ZERO
                    moverTargetPos = (properties["Position"] as? Vec3) ?: (properties["position"] as? Vec3) ?: Vec3.ZERO
                    moverTargetCFrame = (properties["CFrame"] as? CFrame) ?: (properties["cframe"] as? CFrame) ?: CFrame.IDENTITY
                    responsiveness = (properties["Responsiveness"] as? Number)?.toFloat()?.coerceIn(1f, 200f) ?: 10f
                    limitsEnabled = (properties["LimitsEnabled"] as? Boolean) ?: false
                    upperAngle = (properties["UpperAngle"] as? Number)?.toFloat() ?: 45f
                    lowerAngle = (properties["LowerAngle"] as? Number)?.toFloat() ?: -45f
                    upperLimit = (properties["UpperLimit"] as? Number)?.toFloat() ?: 10f
                    lowerLimit = (properties["LowerLimit"] as? Number)?.toFloat() ?: -10f
                    motorMaxAcceleration = (properties["MotorMaxAcceleration"] as? Number)?.toFloat() ?: 100f
                    targetPosition = (properties["TargetPosition"] as? Number)?.toFloat() ?: 0f
                    targetAngle = (properties["TargetAngle"] as? Number)?.toFloat() ?: 0f
                    servoMaxTorque = (properties["ServoMaxTorque"] as? Number)?.toFloat() ?: 10000f
                    maxVelocity = (properties["MaxVelocity"] as? Number)?.toFloat()
                        ?: if (className == "Motor6D" || className == "Rotate") 0.1f else 100f
                    maxAngularVelocity = (properties["MaxAngularVelocity"] as? Number)?.toFloat() ?: 50f
                    relativeTo = (properties["RelativeTo"]?.toString()) ?: "Attachment0"
                    applyAtCenterOfMass = (properties["ApplyAtCenterOfMass"] as? Boolean) ?: true
                    alignOneAttachment = (properties["Mode"]?.toString()?.equals("TwoAttachment", ignoreCase = true) != true) &&
                        (properties["Mode"] != 1)
                    rigidityEnabled = (properties["RigidityEnabled"] as? Boolean) ?: false
                    velocityConstraintMode = (properties["VelocityConstraintMode"]?.toString()) ?: "Vector"
                    lineDirection = (properties["LineDirection"] as? Vec3) ?: Vec3(1f, 0f, 0f)
                    planeTangent = (properties["PrimaryTangentAxis"] as? Vec3) ?: Vec3(1f, 0f, 0f)
                    planeBinormal = (properties["SecondaryTangentAxis"] as? Vec3) ?: Vec3(0f, 0f, 1f)
                    lineForceMagnitude = (properties["Magnitude"] as? Number)?.toFloat() ?: 0f
                    inverseSquareLaw = (properties["InverseSquareLaw"] as? Boolean) ?: false
                    restAngle = (properties["RestAngle"] as? Number)?.toFloat() ?: 0f
                    torsionStiffness = (properties["Stiffness"] as? Number)?.toFloat() ?: 100f
                    torsionDamping = (properties["Damping"] as? Number)?.toFloat() ?: 10f
                }
                "Explosion" -> {
                    moverTargetPos = (properties["Position"] as? Vec3) ?: Vec3.ZERO
                    lightRange = (properties["BlastRadius"] as? Number)?.toFloat()?.coerceAtLeast(0f) ?: 4f
                    motorMaxTorque = (properties["BlastPressure"] as? Number)?.toFloat() ?: 500000f
                    guiVisible = (properties["Visible"] as? Boolean) ?: true
                }
                "Smoke" -> {
                    emitterEnabled = (properties["Enabled"] as? Boolean) ?: true
                    particleColor = (properties["Color"] as? Color3) ?: Color3.WHITE
                    particleSize = (properties["Size"] as? Number)?.toFloat()?.coerceIn(0.1f, 100f) ?: 1f
                }
                "IKControl" -> {
                    constraintEnabled = (properties["Enabled"] as? Boolean) ?: true
                    ikType = (properties["Type"]?.toString()) ?: "Transform"
                    ikEndEffector = properties["EndEffector"] as? RbxInstance
                    ikChainRoot = properties["ChainRoot"] as? RbxInstance
                    ikTarget = properties["Target"] as? RbxInstance
                    ikPole = properties["Pole"] as? RbxInstance
                    ikWeight = (properties["Weight"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 1f
                }
                "WrapLayer", "WrapTarget" -> {
                    wrapOrder = (properties["Order"] as? Number)?.toInt() ?: 1
                    wrapPuffiness = (properties["Puffiness"] as? Number)?.toFloat()?.coerceIn(0.5f, 3f) ?: 1f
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
                "DepthOfFieldEffect" -> {
                    lightEnabled = (properties["Enabled"] as? Boolean) ?: true
                    dofFocusDistance = (properties["FocusDistance"] as? Number)?.toFloat()?.coerceAtLeast(1f) ?: 24f
                    dofInFocusRadius = (properties["InFocusRadius"] as? Number)?.toFloat()?.coerceAtLeast(1f) ?: 16f
                    dofFarIntensity = (properties["FarIntensity"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0.25f
                    dofNearIntensity = (properties["NearIntensity"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0.1f
                }
                "Sound", "AudioPlayer", "AudioDeviceInput" -> {
                    soundId = (properties["SoundId"] as? String)
                        ?: (properties["AssetId"] as? String)
                        ?: (properties["AudioContent"] as? String)
                        ?: ""
                    soundVolume = (properties["Volume"] as? Number)?.toFloat()?.coerceIn(0f, 4f) ?: 0.5f
                    soundLooped = (properties["Looped"] as? Boolean) ?: (properties["Looping"] as? Boolean) ?: false
                    soundPlaying = (properties["Playing"] as? Boolean) ?: (properties["IsPlaying"] as? Boolean) ?: false
                    soundPlaybackSpeed = (properties["PlaybackSpeed"] as? Number)?.toFloat()?.coerceIn(0.25f, 4f) ?: 1f
                    rollOffMaxDistance = (properties["RollOffMaxDistance"] as? Number)?.toFloat()?.coerceAtLeast(5f) ?: 120f
                    soundGroup = properties["SoundGroup"] as? RbxInstance
                }
                "SoundGroup" -> {
                    soundVolume = (properties["Volume"] as? Number)?.toFloat()?.coerceIn(0f, 4f) ?: 1f
                }
                "EqualizerSoundEffect", "AudioEqualizer" -> {
                    lightEnabled = (properties["Enabled"] as? Boolean) ?: true
                    eqLowGain = (properties["LowGain"] as? Number)?.toFloat()?.coerceIn(-30f, 12f) ?: 0f
                    eqMidGain = (properties["MidGain"] as? Number)?.toFloat()?.coerceIn(-30f, 12f) ?: 0f
                    eqHighGain = (properties["HighGain"] as? Number)?.toFloat()?.coerceIn(-30f, 12f) ?: 0f
                }
                "ReverbSoundEffect", "AudioReverb" -> {
                    lightEnabled = (properties["Enabled"] as? Boolean) ?: true
                    reverbWetLevel = (properties["WetLevel"] as? Number)?.toFloat()?.coerceIn(-80f, 0f) ?: -6f
                    reverbDecayTime = (properties["DecayTime"] as? Number)?.toFloat()?.coerceIn(0.1f, 8f) ?: 1.2f
                }
                "CompressorSoundEffect", "AudioCompressor" -> {
                    lightEnabled = (properties["Enabled"] as? Boolean) ?: true
                    compressorThreshold = (properties["Threshold"] as? Number)?.toFloat()?.coerceIn(-60f, 0f) ?: -18f
                    compressorRatio = (properties["Ratio"] as? Number)?.toFloat()?.coerceIn(1f, 20f) ?: 3f
                }
                "DistortionSoundEffect", "AudioDistortion" -> {
                    lightEnabled = (properties["Enabled"] as? Boolean) ?: true
                    distortionLevel = (properties["Level"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0.5f
                }
                "EchoSoundEffect", "AudioEcho" -> {
                    lightEnabled = (properties["Enabled"] as? Boolean) ?: true
                    echoDelay = (properties["Delay"] as? Number)?.toFloat()?.coerceIn(0.01f, 5f) ?: 0.5f
                    echoFeedback = (properties["Feedback"] as? Number)?.toFloat()?.coerceIn(0f, 0.95f) ?: 0.4f
                    echoDryLevel = (properties["DryLevel"] as? Number)?.toFloat()?.coerceIn(-80f, 10f) ?: 0f
                    echoWetLevel = (properties["WetLevel"] as? Number)?.toFloat()?.coerceIn(-80f, 10f) ?: -6f
                }
                "TremoloSoundEffect" -> {
                    lightEnabled = (properties["Enabled"] as? Boolean) ?: true
                    tremoloFrequency = (properties["Frequency"] as? Number)?.toFloat()?.coerceIn(0.1f, 20f) ?: 5f
                    tremoloDepth = (properties["Depth"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0.5f
                }
                "PitchShiftSoundEffect", "AudioPitchShifter" -> {
                    lightEnabled = (properties["Enabled"] as? Boolean) ?: true
                    pitchShiftOctave = (properties["Octave"] as? Number)?.toFloat()?.coerceIn(0.5f, 2f) ?: 1f
                }
                "Wire" -> {
                    audioWireSource = properties["SourceInstance"] as? RbxInstance
                    audioWireTarget = properties["TargetInstance"] as? RbxInstance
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
                    isTiledTexture = (className == "Texture")
                    studsPerTileU = (properties["StudsPerTileU"] as? Number)?.toFloat()?.coerceAtLeast(0.05f) ?: 2f
                    studsPerTileV = (properties["StudsPerTileV"] as? Number)?.toFloat()?.coerceAtLeast(0.05f) ?: 2f
                    offsetStudsU = (properties["OffsetStudsU"] as? Number)?.toFloat() ?: 0f
                    offsetStudsV = (properties["OffsetStudsV"] as? Number)?.toFloat() ?: 0f
                    decalFace = NormalId.fromAny(properties["Face"])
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
                "ShirtGraphic" -> {
                    textureId = (properties["Graphic"] as? String) ?: ""
                }
                "CharacterMesh" -> {
                    characterMeshBodyPart = when (val bp = properties["BodyPart"]) {
                        is Number -> when (bp.toInt()) {
                            0 -> "Head"
                            1 -> "Torso"
                            2 -> "LeftArm"
                            3 -> "RightArm"
                            4 -> "LeftLeg"
                            5 -> "RightLeg"
                            else -> "Torso"
                        }
                        is String -> bp.substringAfterLast('.').ifBlank { "Torso" }
                        else -> "Torso"
                    }
                    val mid = properties["MeshId"]
                    meshId = when (mid) {
                        is Number -> if (mid.toLong() > 0L) "rbxassetid://${mid.toLong()}" else ""
                        is String -> mid
                        else -> ""
                    }
                    val otid = properties["OverlayTextureId"] ?: properties["BaseTextureId"]
                    textureId = when (otid) {
                        is Number -> if (otid.toLong() > 0L) "rbxassetid://${otid.toLong()}" else ""
                        is String -> otid
                        else -> ""
                    }
                }
                "BodyColors" -> {
                    fun pickColor(c3Key: String, bcKey: String): Color3? {
                        (properties[c3Key] as? Color3)?.let { return it }
                        return when (val bc = properties[bcKey]) {
                            is Int -> BrickColors.colorFromId(bc)
                            is Number -> BrickColors.colorFromId(bc.toInt())
                            is String -> BrickColors.colorFromName(bc)
                            else -> null
                        }
                    }
                    headColor3 = pickColor("HeadColor3", "HeadColor")
                    torsoColor3 = pickColor("TorsoColor3", "TorsoColor")
                    leftArmColor3 = pickColor("LeftArmColor3", "LeftArmColor")
                    rightArmColor3 = pickColor("RightArmColor3", "RightArmColor")
                    leftLegColor3 = pickColor("LeftLegColor3", "LeftLegColor")
                    rightLegColor3 = pickColor("RightLegColor3", "RightLegColor")
                }
                "Accessory", "Hat" -> {
                    attachmentPoint = (properties["AttachmentPoint"] as? CFrame) ?: run {
                        val pos = (properties["AttachmentPos"] as? Vec3) ?: Vec3.ZERO
                        val fwd = (properties["AttachmentForward"] as? Vec3)
                        val up = (properties["AttachmentUp"] as? Vec3)
                        val right = (properties["AttachmentRight"] as? Vec3)
                        if (fwd != null && up != null && right != null) {
                            CFrame(
                                position = pos,
                                r00 = right.x, r01 = up.x, r02 = -fwd.x,
                                r10 = right.y, r11 = up.y, r12 = -fwd.y,
                                r20 = right.z, r21 = up.z, r22 = -fwd.z
                            )
                        } else {
                            CFrame.fromTranslation(pos.x, pos.y, pos.z)
                        }
                    }
                }
                "Humanoid" -> {
                    humanoidMaxHealth = ((properties["MaxHealth"] as? Number)?.toFloat() ?: 100f).coerceAtLeast(1f)
                    humanoidHealth = ((properties["Health"] as? Number)?.toFloat() ?: humanoidMaxHealth).coerceIn(0f, humanoidMaxHealth)
                    humanoidWalkSpeed = (properties["WalkSpeed"] as? Number)?.toFloat() ?: 16f
                    humanoidJumpPower = (properties["JumpPower"] as? Number)?.toFloat() ?: 50f
                    humanoidJumpHeight = (properties["JumpHeight"] as? Number)?.toFloat() ?: 7.2f
                    humanoidUseJumpPower = (properties["UseJumpPower"] as? Boolean) ?: true
                    humanoidRigType = when (val rt = properties["RigType"]) {
                        is AvatarRigType -> rt
                        is Number -> if (rt.toInt() == 1) AvatarRigType.R15 else AvatarRigType.R6
                        is String -> if (rt.contains("15", ignoreCase = true)) AvatarRigType.R15 else AvatarRigType.R6
                        else -> AvatarRigType.R6
                    }
                    humanoidHipHeight = (properties["HipHeight"] as? Number)?.toFloat()
                        ?: if (humanoidRigType == AvatarRigType.R15) 2.0f else 0f
                    humanoidAutoRotate = (properties["AutoRotate"] as? Boolean) ?: true
                    humanoidPlatformStand = (properties["PlatformStand"] as? Boolean) ?: false
                    humanoidSit = (properties["Sit"] as? Boolean) ?: false
                    humanoidSeatPart = properties["SeatPart"] as? RbxInstance
                }
                "IntValue", "NumberValue", "StringValue", "BoolValue",
                "ObjectValue", "Color3Value", "Vector3Value", "CFrameValue",
                "BrickColorValue", "Int64Value", "RayValue" -> {
                    valueData = properties["Value"]
                }
            }
        }
        if (pruneConsumed && properties.isNotEmpty()) {
            if (isBasePart) {
                for (k in CONSUMED_BASE_PART_PROPS) {
                    properties.remove(k)
                }
            } else {
                properties.remove("Name")
                properties.remove("Tags")
                properties.remove("AttributesSerialize")
            }
            if (properties.isEmpty()) {
                properties = HashMap(0)
            }
        }
    }

    internal fun parseTagsBytes(rawTags: ByteArray) {
        if (rawTags.isEmpty()) return
        val decoded = String(rawTags, Charsets.UTF_8)
        parseTagsString(decoded)
    }

    internal fun parseTagsString(rawTags: String) {
        if (rawTags.isEmpty()) return
        rawTags.split('\u0000', ',').forEach { part ->
            val trimmed = part.trim()
            if (trimmed.isNotEmpty()) partTags.add(trimmed)
        }
    }

    internal fun decodeAttributesBlob(bytes: ByteArray) {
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
                    0x04 -> if (buf.remaining() >= 4) buf.int else return
                    0x05 -> if (buf.remaining() >= 8) buf.double else return
                    0x06 -> if (buf.remaining() >= 4) buf.float.toDouble() else return
                    0x07 -> if (buf.remaining() >= 8) buf.long else return
                    0x09 -> if (buf.remaining() >= 8) UDim(buf.float, buf.int) else return
                    0x0A -> if (buf.remaining() >= 16) UDim2(buf.float, buf.int, buf.float, buf.int) else return
                    0x0D -> if (buf.remaining() >= 24) {
                        RbxRay(Vec3(buf.float, buf.float, buf.float), Vec3(buf.float, buf.float, buf.float))
                    } else return
                    0x0E -> if (buf.remaining() >= 12) Color3(buf.float, buf.float, buf.float) else return
                    0x10 -> if (buf.remaining() >= 12) Vec3(buf.float, buf.float, buf.float) else return
                    0x11 -> if (buf.remaining() >= 8) Vec2(buf.float, buf.float) else return
                    0x12 -> { // CFrame (3 floats pos + 1 byte orientId + optional 9 rotation floats)
                        if (buf.remaining() < 13) return
                        val pos = Vec3(buf.float, buf.float, buf.float)
                        val oid = buf.get().toInt() and 0xFF
                        if (oid > 0) {
                            CFrame.fromBinaryRotationId(oid, pos)
                        } else {
                            if (buf.remaining() < 36) return
                            val m = FloatArray(9) { buf.float }
                            CFrame(pos, m[0], m[1], m[2], m[3], m[4], m[5], m[6], m[7], m[8])
                        }
                    }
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
                    0x1B -> { // Font (len+family, weight uint16, style uint8, len+cachedFaceId)
                        if (buf.remaining() < 4) return
                        val famLen = buf.int
                        if (famLen < 0 || famLen > buf.remaining()) return
                        val famBytes = ByteArray(famLen)
                        buf.get(famBytes)
                        val weight = if (buf.remaining() >= 2) buf.short.toInt() and 0xFFFF else 400
                        val style = if (buf.hasRemaining()) buf.get().toInt() and 0xFF else 0
                        val faceLen = if (buf.remaining() >= 4) buf.int else 0
                        val faceStr = if (faceLen in 1..buf.remaining()) {
                            val fb = ByteArray(faceLen); buf.get(fb); String(fb, Charsets.UTF_8)
                        } else ""
                        mapOf(
                            "Family" to String(famBytes, Charsets.UTF_8),
                            "Weight" to weight,
                            "Style" to style,
                            "CachedFaceId" to faceStr
                        )
                    }
                    else -> return
                }
                attributes[attrName] = parsedVal
            }
        }
    }

    companion object {
        private val DEFAULT_PART_SIZE = Vec3(4f, 1.2f, 2f)
        private val DEFAULT_MAX_FORCE = Vec3(4000f, 4000f, 4000f)
        private val UNIT_X = Vec3(1f, 0f, 0f)
        private val UNIT_Z = Vec3(0f, 0f, 1f)
        private val DEFAULT_PLACEHOLDER_COLOR = Color3.fromRgb(178, 178, 178)
        private val DEFAULT_GUI_SIZE = UDim2(0f, 100, 0f, 100)
        private val DEFAULT_BORDER_COLOR = Color3.fromRgb(27, 42, 53)
        private val DEFAULT_SLICE_CENTER = RbxRect()
        private val DEFAULT_MAX_SIZE = Vec2(100000f, 100000f)
        private val DEFAULT_CANVAS_SIZE = UDim2(0f, 0, 2f, 0)
        private val DEFAULT_CELL_PADDING = UDim2(0f, 5, 0f, 5)
        private val DEFAULT_HIGHLIGHT_FILL = Color3(1f, 0f, 0f)
        private val DEFAULT_ATMO_COLOR = Color3.fromRgb(199, 199, 199)
        private val DEFAULT_ATMO_DECAY = Color3.fromRgb(106, 112, 125)

        val BASE_PART_CLASSES = setOf(
            "Part", "WedgePart", "CornerWedgePart", "TrussPart",
            "MeshPart", "UnionOperation", "IntersectOperation",
            "SpawnLocation", "Seat", "VehicleSeat"
        )
        val GUI_CLASSES = setOf(
            "ScreenGui", "BillboardGui", "SurfaceGui",
            "Frame", "CanvasGroup", "ScrollingFrame", "ViewportFrame",
            "TextLabel", "TextButton", "TextBox",
            "ImageLabel", "ImageButton",
            "UICorner", "UIStroke", "UIListLayout", "UIGridLayout",
            "UIPageLayout", "UITableLayout", "UIAspectRatioConstraint",
            "UISizeConstraint", "UIFlexItem",
            "UIScale", "UIGradient", "UIPadding", "DragDetector"
        )
        private val CONSUMED_BASE_PART_PROPS = arrayOf(
            "Name", "CFrame", "size", "Size", "InitialSize",
            "Color3uint8", "Color", "BrickColor", "Material",
            "shape", "Shape", "Transparency", "Reflectance",
            "Anchored", "CanCollide", "CanTouch", "CanQuery", "CastShadow",
            "TopSurface", "BottomSurface", "MeshId", "MeshContent",
            "TextureID", "TextureId", "TextureContent", "PivotOffset",
            "MeshData", "MeshData2", "ChildData", "PhysicsData",
            "CollisionGroup", "AssemblyLinearVelocity", "Velocity",
            "AssemblyAngularVelocity", "RotVelocity", "Friction",
            "Elasticity", "Density", "EnableFluidForces",
            "Tags", "AttributesSerialize"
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
