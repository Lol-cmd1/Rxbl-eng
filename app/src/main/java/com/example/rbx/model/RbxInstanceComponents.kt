package com.example.rbx.model

import com.example.rbx.parser.CsgConvexHull

/**
 * Modular, lazy-allocated class-specific property components extracted out of RbxInstance
 * so lightweight nodes (Pose, Keyframe, ValueBase, Part, Folder) do not carry unused constraint,
 * GUI, Light, Audio, Script, or Humanoid fields.
 */
class ConstraintData {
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
    // IKControl & Layered Clothing (WrapLayer)
    var ikType: String = "Transform"
    var ikEndEffector: RbxInstance? = null
    var ikChainRoot: RbxInstance? = null
    var ikTarget: RbxInstance? = null
    var ikPole: RbxInstance? = null
    var ikWeight: Float = 1f
    var wrapOrder: Int = 1
    var wrapPuffiness: Float = 1f
    // VehicleSeat / Seat
    var throttleFloat: Float = 0f
    var steerFloat: Float = 0f
    var maxSpeed: Float = 25f
    var torque: Float = 10f
    var turnSpeed: Float = 1f

    fun copyInto(dst: ConstraintData) {
        dst.part0 = part0
        dst.part1 = part1
        dst.attachment0 = attachment0
        dst.attachment1 = attachment1
        dst.c0 = c0
        dst.c1 = c1
        dst.motorTransform = motorTransform
        dst.desiredAngle = desiredAngle
        dst.currentAngle = currentAngle
        dst.weldRelCFrame = weldRelCFrame
        dst.constraintEnabled = constraintEnabled
        dst.actuatorType = actuatorType
        dst.angularVelocityScalar = angularVelocityScalar
        dst.motorMaxTorque = motorMaxTorque
        dst.ropeLength = ropeLength
        dst.springStiffness = springStiffness
        dst.springDamping = springDamping
        dst.springFreeLength = springFreeLength
        dst.maxForce = maxForce
        dst.moverVelocity = moverVelocity
        dst.moverForce = moverForce
        dst.moverTargetPos = moverTargetPos
        dst.moverTargetCFrame = moverTargetCFrame
        dst.responsiveness = responsiveness
        dst.limitsEnabled = limitsEnabled
        dst.upperAngle = upperAngle
        dst.lowerAngle = lowerAngle
        dst.upperLimit = upperLimit
        dst.lowerLimit = lowerLimit
        dst.motorMaxAcceleration = motorMaxAcceleration
        dst.targetPosition = targetPosition
        dst.targetAngle = targetAngle
        dst.servoMaxTorque = servoMaxTorque
        dst.maxVelocity = maxVelocity
        dst.maxAngularVelocity = maxAngularVelocity
        dst.angularVelocityVec = angularVelocityVec
        dst.torqueVec = torqueVec
        dst.forceVec = forceVec
        dst.relativeTo = relativeTo
        dst.applyAtCenterOfMass = applyAtCenterOfMass
        dst.alignOneAttachment = alignOneAttachment
        dst.rigidityEnabled = rigidityEnabled
        dst.velocityConstraintMode = velocityConstraintMode
        dst.lineDirection = lineDirection
        dst.planeTangent = planeTangent
        dst.planeBinormal = planeBinormal
        dst.lineForceMagnitude = lineForceMagnitude
        dst.inverseSquareLaw = inverseSquareLaw
        dst.restAngle = restAngle
        dst.torsionStiffness = torsionStiffness
        dst.torsionDamping = torsionDamping
        dst.ikType = ikType
        dst.ikEndEffector = ikEndEffector
        dst.ikChainRoot = ikChainRoot
        dst.ikTarget = ikTarget
        dst.ikPole = ikPole
        dst.ikWeight = ikWeight
        dst.wrapOrder = wrapOrder
        dst.wrapPuffiness = wrapPuffiness
        dst.throttleFloat = throttleFloat
        dst.steerFloat = steerFloat
        dst.maxSpeed = maxSpeed
        dst.torque = torque
        dst.turnSpeed = turnSpeed
    }

    companion object {
        val DEFAULT_MAX_FORCE = Vec3(4000f, 4000f, 4000f)
        val UNIT_X = Vec3(1f, 0f, 0f)
        val UNIT_Z = Vec3(0f, 0f, 1f)
    }
}

class MeshTextureData {
    var meshId: String = ""
    var textureId: String = ""
    var normalMapId: String = ""
    var roughnessMapId: String = ""
    var metalnessMapId: String = ""
    var meshDataBytes: ByteArray? = null
    var childDataBytes: ByteArray? = null
    var physicsDataBytes: ByteArray? = null
    @Volatile
    var cachedPhysicsHulls: List<CsgConvexHull>? = null
    var meshType: String = ""
    var meshScale: Vec3 = Vec3.ONE
    var studsPerTileU: Float = 2f
    var studsPerTileV: Float = 2f
    var offsetStudsU: Float = 0f
    var offsetStudsV: Float = 0f
    var decalFace: NormalId = NormalId.Front
    var isTiledTexture: Boolean = false
    // Character appearance / Accessory
    var attachmentPoint: CFrame = CFrame.IDENTITY
    var characterMeshBodyPart: String = ""
    var headColor3: Color3? = null
    var torsoColor3: Color3? = null
    var leftArmColor3: Color3? = null
    var rightArmColor3: Color3? = null
    var leftLegColor3: Color3? = null
    var rightLegColor3: Color3? = null

    fun copyInto(dst: MeshTextureData) {
        dst.meshId = meshId
        dst.textureId = textureId
        dst.normalMapId = normalMapId
        dst.roughnessMapId = roughnessMapId
        dst.metalnessMapId = metalnessMapId
        dst.meshDataBytes = meshDataBytes
        dst.childDataBytes = childDataBytes
        dst.physicsDataBytes = physicsDataBytes
        dst.cachedPhysicsHulls = cachedPhysicsHulls
        dst.meshType = meshType
        dst.meshScale = meshScale
        dst.studsPerTileU = studsPerTileU
        dst.studsPerTileV = studsPerTileV
        dst.offsetStudsU = offsetStudsU
        dst.offsetStudsV = offsetStudsV
        dst.decalFace = decalFace
        dst.isTiledTexture = isTiledTexture
        dst.attachmentPoint = attachmentPoint
        dst.characterMeshBodyPart = characterMeshBodyPart
        dst.headColor3 = headColor3
        dst.torsoColor3 = torsoColor3
        dst.leftArmColor3 = leftArmColor3
        dst.rightArmColor3 = rightArmColor3
        dst.leftLegColor3 = leftLegColor3
        dst.rightLegColor3 = rightLegColor3
    }
}

class EffectData {
    // Light
    var lightEnabled: Boolean = true
    var lightColor: Color3 = Color3.WHITE
    var lightBrightness: Float = 1f
    var lightRange: Float = 16f
    var lightAngle: Float = 90f
    var lightFace: NormalId = NormalId.Front
    // Particle / Beam / Trail / Highlight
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
    // PostFX / Sky / Atmosphere / Clouds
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

    fun copyInto(dst: EffectData) {
        dst.lightEnabled = lightEnabled
        dst.lightColor = lightColor
        dst.lightBrightness = lightBrightness
        dst.lightRange = lightRange
        dst.lightAngle = lightAngle
        dst.lightFace = lightFace
        dst.emitterEnabled = emitterEnabled
        dst.particleRate = particleRate
        dst.particleSpeed = particleSpeed
        dst.particleLifetime = particleLifetime
        dst.particleSize = particleSize
        dst.particleColor = particleColor
        dst.particleLightEmission = particleLightEmission
        dst.particleSpreadDeg = particleSpreadDeg
        dst.beamWidth0 = beamWidth0
        dst.beamWidth1 = beamWidth1
        dst.beamCurveSize0 = beamCurveSize0
        dst.beamCurveSize1 = beamCurveSize1
        dst.beamTextureSpeed = beamTextureSpeed
        dst.trailMinLength = trailMinLength
        dst.highlightFillColor = highlightFillColor
        dst.highlightOutlineColor = highlightOutlineColor
        dst.highlightFillTransparency = highlightFillTransparency
        dst.highlightOutlineTransparency = highlightOutlineTransparency
        dst.highlightAlwaysOnTop = highlightAlwaysOnTop
        dst.ccBrightness = ccBrightness
        dst.ccContrast = ccContrast
        dst.ccSaturation = ccSaturation
        dst.ccTintColor = ccTintColor
        dst.skyBk = skyBk
        dst.skyDn = skyDn
        dst.skyFt = skyFt
        dst.skyLf = skyLf
        dst.skyRt = skyRt
        dst.skyUp = skyUp
        dst.atmoDensity = atmoDensity
        dst.atmoOffset = atmoOffset
        dst.atmoColor = atmoColor
        dst.atmoDecay = atmoDecay
        dst.atmoGlare = atmoGlare
        dst.atmoHaze = atmoHaze
        dst.cloudsEnabled = cloudsEnabled
        dst.cloudsCover = cloudsCover
        dst.cloudsDensity = cloudsDensity
        dst.cloudsColor = cloudsColor
        dst.blurSize = blurSize
        dst.sunRaysIntensity = sunRaysIntensity
        dst.sunRaysSpread = sunRaysSpread
        dst.dofFocusDistance = dofFocusDistance
        dst.dofInFocusRadius = dofInFocusRadius
        dst.dofFarIntensity = dofFarIntensity
        dst.dofNearIntensity = dofNearIntensity
    }

    companion object {
        val DEFAULT_HIGHLIGHT_FILL = Color3(1f, 0f, 0f)
        val DEFAULT_ATMO_COLOR = Color3.fromRgb(199, 199, 199)
        val DEFAULT_ATMO_DECAY = Color3.fromRgb(106, 112, 125)
    }
}

class GuiData {
    var labelText: String = ""
    var placeholderText: String = ""
    var placeholderColor: Color3 = DEFAULT_PLACEHOLDER_COLOR
    var clearTextOnFocus: Boolean = true
    var textEditable: Boolean = true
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
    var fontFamilyUri: String = ""
    var fontWeightValue: Int = 400
    var fontItalic: Boolean = false
    var fontEnumName: String = ""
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
    var surfaceCanvasSize: Vec2 = DEFAULT_SURFACE_CANVAS
    var groupColor: Color3 = Color3.WHITE
    var groupTransparency: Float = 0f
    var listWraps: Boolean = false
    var dragEnabled: Boolean = true
    var dragStyle: String = "TranslatePlane"

    fun copyInto(dst: GuiData) {
        dst.labelText = labelText
        dst.placeholderText = placeholderText
        dst.placeholderColor = placeholderColor
        dst.clearTextOnFocus = clearTextOnFocus
        dst.textEditable = textEditable
        dst.guiVisible = guiVisible
        dst.guiEnabled = guiEnabled
        dst.ignoreGuiInset = ignoreGuiInset
        dst.guiPosition = guiPosition
        dst.guiSize = guiSize
        dst.anchorPoint = anchorPoint
        dst.backgroundColor = backgroundColor
        dst.backgroundTransparency = backgroundTransparency
        dst.borderSizePixel = borderSizePixel
        dst.borderColor = borderColor
        dst.zIndex = zIndex
        dst.clipsDescendants = clipsDescendants
        dst.layoutOrder = layoutOrder
        dst.textColor = textColor
        dst.textSize = textSize
        dst.textTransparency = textTransparency
        dst.textScaled = textScaled
        dst.textWrapped = textWrapped
        dst.richText = richText
        dst.fontFamilyUri = fontFamilyUri
        dst.fontWeightValue = fontWeightValue
        dst.fontItalic = fontItalic
        dst.fontEnumName = fontEnumName
        dst.imageUrl = imageUrl
        dst.imageColor = imageColor
        dst.imageTransparency = imageTransparency
        dst.imageScaleType = imageScaleType
        dst.sliceCenter = sliceCenter
        dst.sliceScale = sliceScale
        dst.cornerRadius = cornerRadius
        dst.strokeThickness = strokeThickness
        dst.strokeColor = strokeColor
        dst.strokeTransparency = strokeTransparency
        dst.applyStrokeMode = applyStrokeMode
        dst.guiRotation = guiRotation
        dst.automaticCanvasSize = automaticCanvasSize
        dst.minSize = minSize
        dst.maxSize = maxSize
        dst.flexMode = flexMode
        dst.growRatio = growRatio
        dst.shrinkRatio = shrinkRatio
        dst.aspectType = aspectType
        dst.dominantAxis = dominantAxis
        dst.currentCamera = currentCamera
        dst.listPadding = listPadding
        dst.fillDirectionVertical = fillDirectionVertical
        dst.horizontalAlignment = horizontalAlignment
        dst.verticalAlignment = verticalAlignment
        dst.paddingTop = paddingTop
        dst.paddingBottom = paddingBottom
        dst.paddingLeft = paddingLeft
        dst.paddingRight = paddingRight
        dst.canvasSize = canvasSize
        dst.canvasPosition = canvasPosition
        dst.scrollingEnabled = scrollingEnabled
        dst.scrollBarThickness = scrollBarThickness
        dst.cellSize = cellSize
        dst.cellPadding = cellPadding
        dst.aspectRatio = aspectRatio
        dst.uiScale = uiScale
        dst.gradientColors = gradientColors
        dst.gradientRotation = gradientRotation
        dst.currentPageIndex = currentPageIndex
        dst.studsOffset = studsOffset
        dst.maxDistance = maxDistance
        dst.adornee = adornee
        dst.surfaceFace = surfaceFace
        dst.surfaceCanvasSize = surfaceCanvasSize
        dst.groupColor = groupColor
        dst.groupTransparency = groupTransparency
        dst.listWraps = listWraps
        dst.dragEnabled = dragEnabled
        dst.dragStyle = dragStyle
    }

    companion object {
        val DEFAULT_PLACEHOLDER_COLOR = Color3.fromRgb(178, 178, 178)
        val DEFAULT_GUI_SIZE = UDim2(0f, 100, 0f, 100)
        val DEFAULT_BORDER_COLOR = Color3.fromRgb(27, 42, 53)
        val DEFAULT_SLICE_CENTER = RbxRect()
        val DEFAULT_MAX_SIZE = Vec2(100000f, 100000f)
        val DEFAULT_CANVAS_SIZE = UDim2(0f, 0, 2f, 0)
        val DEFAULT_CELL_PADDING = UDim2(0f, 5, 0f, 5)
        val DEFAULT_SURFACE_CANVAS = Vec2(800f, 600f)
    }
}

class HumanoidData {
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

    fun copyInto(dst: HumanoidData) {
        dst.humanoidHealth = humanoidHealth
        dst.humanoidMaxHealth = humanoidMaxHealth
        dst.humanoidWalkSpeed = humanoidWalkSpeed
        dst.humanoidJumpPower = humanoidJumpPower
        dst.humanoidJumpHeight = humanoidJumpHeight
        dst.humanoidUseJumpPower = humanoidUseJumpPower
        dst.humanoidHipHeight = humanoidHipHeight
        dst.humanoidAutoRotate = humanoidAutoRotate
        dst.humanoidRigType = humanoidRigType
        dst.humanoidPlatformStand = humanoidPlatformStand
        dst.humanoidSit = humanoidSit
        dst.humanoidSeatPart = humanoidSeatPart
        dst.humanoidMoveDirection = humanoidMoveDirection
        dst.humanoidWalkToPoint = humanoidWalkToPoint
        dst.humanoidWalkToPart = humanoidWalkToPart
        dst.humanoidScale = humanoidScale
    }
}

class AudioData {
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

    fun copyInto(dst: AudioData) {
        dst.soundId = soundId
        dst.soundVolume = soundVolume
        dst.soundLooped = soundLooped
        dst.soundPlaying = soundPlaying
        dst.soundPlaybackSpeed = soundPlaybackSpeed
        dst.rollOffMaxDistance = rollOffMaxDistance
        dst.soundGroup = soundGroup
        dst.eqLowGain = eqLowGain
        dst.eqMidGain = eqMidGain
        dst.eqHighGain = eqHighGain
        dst.reverbWetLevel = reverbWetLevel
        dst.reverbDecayTime = reverbDecayTime
        dst.compressorThreshold = compressorThreshold
        dst.compressorRatio = compressorRatio
        dst.distortionLevel = distortionLevel
        dst.echoDelay = echoDelay
        dst.echoFeedback = echoFeedback
        dst.echoDryLevel = echoDryLevel
        dst.echoWetLevel = echoWetLevel
        dst.tremoloFrequency = tremoloFrequency
        dst.tremoloDepth = tremoloDepth
        dst.pitchShiftOctave = pitchShiftOctave
        dst.audioWireSource = audioWireSource
        dst.audioWireTarget = audioWireTarget
    }
}

class ScriptAnimData {
    // Script
    var scriptSource: String = ""
    var scriptBytecode: ByteArray? = null
    var scriptDisabled: Boolean = false
    var runContext: Int = 0
    // Animation / Pose / Keyframe
    var animationId: String = ""
    var animLoop: Boolean = true
    var animPriority: Int = 2
    var keyframeTime: Float = 0f
    var poseWeight: Float = 1f
    var poseEasingStyle: EasingStyle = EasingStyle.Linear
    var poseEasingDirection: EasingDirection = EasingDirection.Out
    var markerValue: String = ""
    // Model / Pivot
    var primaryPart: RbxInstance? = null
    var worldPivot: CFrame? = null
    var pivotOffset: CFrame = CFrame.IDENTITY
    var modelScale: Float = 1f
    // Tool / Prompt / ClickDetector / ValueBase
    var gripPos: Vec3 = Vec3.ZERO
    var toolTip: String = ""
    var canBeDropped: Boolean = true
    var requiresHandle: Boolean = true
    var promptEnabled: Boolean = true
    var actionText: String = "Interact"
    var objectText: String = ""
    var holdDuration: Float = 0f
    var maxActivationDistance: Float = 12f
    var keyboardKeyCode: String = "E"
    var clickMaxDistance: Float = 32f
    var valueData: Any? = null

    fun copyInto(dst: ScriptAnimData) {
        dst.scriptSource = scriptSource
        dst.scriptBytecode = scriptBytecode
        dst.scriptDisabled = scriptDisabled
        dst.runContext = runContext
        dst.animationId = animationId
        dst.animLoop = animLoop
        dst.animPriority = animPriority
        dst.keyframeTime = keyframeTime
        dst.poseWeight = poseWeight
        dst.poseEasingStyle = poseEasingStyle
        dst.poseEasingDirection = poseEasingDirection
        dst.markerValue = markerValue
        dst.primaryPart = primaryPart
        dst.worldPivot = worldPivot
        dst.pivotOffset = pivotOffset
        dst.modelScale = modelScale
        dst.gripPos = gripPos
        dst.toolTip = toolTip
        dst.canBeDropped = canBeDropped
        dst.requiresHandle = requiresHandle
        dst.promptEnabled = promptEnabled
        dst.actionText = actionText
        dst.objectText = objectText
        dst.holdDuration = holdDuration
        dst.maxActivationDistance = maxActivationDistance
        dst.keyboardKeyCode = keyboardKeyCode
        dst.clickMaxDistance = clickMaxDistance
        dst.valueData = valueData
    }
}
