package com.example.rbx.model

import com.example.rbx.parser.CsgConvexHull
import com.example.rbx.parser.DracoAndCsgDecoder
import java.util.IdentityHashMap

/**
 * Represents a node in the Roblox DataModel hierarchy (Workspace, Part, MeshPart, UnionOperation, Script, Light, etc.).
 *
 * Phase 5.2: Hot transform, rendering, and physics fields stay direct on RbxInstance for 60 FPS access;
 * ~220 rare class-specific fields and metadata maps (properties, tags, attributes) are lazily allocated
 * per domain in RbxInstanceComponents.kt, and dynamic properties/IsA queries route through RbxApiSchema.
 */
class RbxInstance(
    val id: String,
    val className: String,
    var name: String = className,
    var parent: RbxInstance? = null
) {
    val children: MutableList<RbxInstance> = ArrayList(0)

    // Lazy metadata maps — null until actually populated so 187k plain nodes stay compact
    private var _properties: MutableMap<String, Any?>? = null
    private var _partTags: MutableSet<String>? = null
    private var _attributes: MutableMap<String, Any?>? = null

    var properties: MutableMap<String, Any?>
        get() = _properties ?: HashMap<String, Any?>(4).also { _properties = it }
        set(value) { _properties = if (value.isEmpty()) null else value }

    var partTags: MutableSet<String>
        get() = _partTags ?: HashSet<String>(4).also { _partTags = it }
        set(value) { _partTags = if (value.isEmpty()) null else value }

    var attributes: MutableMap<String, Any?>
        get() = _attributes ?: HashMap<String, Any?>(4).also { _attributes = it }
        set(value) { _attributes = if (value.isEmpty()) null else value }

    val propertiesOrNull: Map<String, Any?>? get() = _properties
    val tagsOrNull: Set<String>? get() = _partTags
    val attributesOrNull: Map<String, Any?>? get() = _attributes

    fun getRawProperty(key: String): Any? = _properties?.get(key)
    fun setRawProperty(key: String, value: Any?) {
        if (value == null) {
            _properties?.remove(key)
            if (_properties?.isEmpty() == true) _properties = null
        } else {
            properties[key] = value
        }
    }
    fun removeRawProperty(key: String): Any? {
        val m = _properties ?: return null
        val prev = m.remove(key)
        if (m.isEmpty()) _properties = null
        return prev
    }
    fun hasProperties(): Boolean = _properties?.isNotEmpty() == true

    fun hasTag(tag: String): Boolean = _partTags?.contains(tag) == true
    fun addTag(tag: String): Boolean = partTags.add(tag)
    fun removeTag(tag: String): Boolean {
        val t = _partTags ?: return false
        val removed = t.remove(tag)
        if (t.isEmpty()) _partTags = null
        return removed
    }

    fun getAttributeValue(key: String): Any? = _attributes?.get(key)
    fun setAttributeValue(key: String, value: Any?) {
        if (value == null) {
            val a = _attributes ?: return
            a.remove(key)
            if (a.isEmpty()) _attributes = null
        } else {
            attributes[key] = value
        }
    }

    // Cached fast-access hot fields for 60 FPS engine & physics
    var isBasePart: Boolean = className in BASE_PART_CLASSES || RbxApiSchema.isA(className, "BasePart")
    var isSpawnLocation: Boolean = className == "SpawnLocation"
    var isSeat: Boolean = className == "Seat" || className == "VehicleSeat"
    var isGuiElement: Boolean = className in GUI_CLASSES || RbxApiSchema.isA(className, "GuiObject") || RbxApiSchema.isA(className, "LayerCollector")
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
    var collisionGroup: String = "Default"
    var enableFluidForces: Boolean = false
    internal var hasExplicitColor3: Boolean = false

    // Cached visual child lookups for zero-allocation 60 FPS rendering in large places
    var cachedBoundingRadius: Float = 2.4f
    private var visualCachePopulated: Boolean = false
    private var cachedEffectiveTexId: String = ""
    private var cachedSurfaceTexInfo: SurfaceTexInfo? = null
    private var cachedSurfaceApp: RbxInstance? = null
    private var cachedSpecialMesh: RbxInstance? = null
    @Volatile var hasBoneChild: Boolean = false
        private set

    // Lazy domain component containers (remain null unless this node actually needs them)
    internal var _constraint: ConstraintData? = null
    internal var _meshTex: MeshTextureData? = null
    internal var _effect: EffectData? = null
    internal var _gui: GuiData? = null
    internal var _humanoid: HumanoidData? = null
    internal var _audio: AudioData? = null
    internal var _scriptAnim: ScriptAnimData? = null

    private fun ensureConstraint(): ConstraintData = _constraint ?: ConstraintData().also { _constraint = it }
    private fun ensureMeshTex(): MeshTextureData = _meshTex ?: MeshTextureData().also { _meshTex = it }
    private fun ensureEffect(): EffectData = _effect ?: EffectData().also { _effect = it }
    private fun ensureGui(): GuiData = _gui ?: GuiData().also { _gui = it }
    private fun ensureHumanoid(): HumanoidData = _humanoid ?: HumanoidData().also { _humanoid = it }
    private fun ensureAudio(): AudioData = _audio ?: AudioData().also { _audio = it }
    private fun ensureScriptAnim(): ScriptAnimData = _scriptAnim ?: ScriptAnimData().also { _scriptAnim = it }

    val hasConstraintData: Boolean get() = _constraint != null
    val hasMeshTexData: Boolean get() = _meshTex != null
    val hasEffectData: Boolean get() = _effect != null
    val hasGuiData: Boolean get() = _gui != null
    val hasHumanoidData: Boolean get() = _humanoid != null
    val hasAudioData: Boolean get() = _audio != null
    val hasScriptAnimData: Boolean get() = _scriptAnim != null

    // ------------------------------------------------------------------
    // Zero-backing-field delegating properties (preserve exact API compatibility)
    // ------------------------------------------------------------------

    // Attachment / Constraint / Mover / IK / VehicleSeat
    var part0: RbxInstance? get() = _constraint?.part0; set(v) { if (v != null || _constraint != null) ensureConstraint().part0 = v }
    var part1: RbxInstance? get() = _constraint?.part1; set(v) { if (v != null || _constraint != null) ensureConstraint().part1 = v }
    var attachment0: RbxInstance? get() = _constraint?.attachment0; set(v) { if (v != null || _constraint != null) ensureConstraint().attachment0 = v }
    var attachment1: RbxInstance? get() = _constraint?.attachment1; set(v) { if (v != null || _constraint != null) ensureConstraint().attachment1 = v }
    var c0: CFrame get() = _constraint?.c0 ?: CFrame.IDENTITY; set(v) { ensureConstraint().c0 = v }
    var c1: CFrame get() = _constraint?.c1 ?: CFrame.IDENTITY; set(v) { ensureConstraint().c1 = v }
    var motorTransform: CFrame get() = _constraint?.motorTransform ?: CFrame.IDENTITY; set(v) { ensureConstraint().motorTransform = v }
    var desiredAngle: Float get() = _constraint?.desiredAngle ?: 0f; set(v) { ensureConstraint().desiredAngle = v }
    var currentAngle: Float get() = _constraint?.currentAngle ?: 0f; set(v) { ensureConstraint().currentAngle = v }
    var weldRelCFrame: CFrame? get() = _constraint?.weldRelCFrame; set(v) { if (v != null || _constraint != null) ensureConstraint().weldRelCFrame = v }
    var constraintEnabled: Boolean get() = _constraint?.constraintEnabled ?: true; set(v) { ensureConstraint().constraintEnabled = v }
    var actuatorType: String get() = _constraint?.actuatorType ?: "None"; set(v) { ensureConstraint().actuatorType = v }
    var angularVelocityScalar: Float get() = _constraint?.angularVelocityScalar ?: 0f; set(v) { ensureConstraint().angularVelocityScalar = v }
    var motorMaxTorque: Float get() = _constraint?.motorMaxTorque ?: 10000f; set(v) { ensureConstraint().motorMaxTorque = v }
    var ropeLength: Float get() = _constraint?.ropeLength ?: 10f; set(v) { ensureConstraint().ropeLength = v }
    var springStiffness: Float get() = _constraint?.springStiffness ?: 180f; set(v) { ensureConstraint().springStiffness = v }
    var springDamping: Float get() = _constraint?.springDamping ?: 14f; set(v) { ensureConstraint().springDamping = v }
    var springFreeLength: Float get() = _constraint?.springFreeLength ?: 6f; set(v) { ensureConstraint().springFreeLength = v }
    var maxForce: Vec3 get() = _constraint?.maxForce ?: ConstraintData.DEFAULT_MAX_FORCE; set(v) { ensureConstraint().maxForce = v }
    var moverVelocity: Vec3 get() = _constraint?.moverVelocity ?: Vec3.ZERO; set(v) { ensureConstraint().moverVelocity = v }
    var moverForce: Vec3 get() = _constraint?.moverForce ?: Vec3.ZERO; set(v) { ensureConstraint().moverForce = v }
    var moverTargetPos: Vec3 get() = _constraint?.moverTargetPos ?: Vec3.ZERO; set(v) { ensureConstraint().moverTargetPos = v }
    var moverTargetCFrame: CFrame get() = _constraint?.moverTargetCFrame ?: CFrame.IDENTITY; set(v) { ensureConstraint().moverTargetCFrame = v }
    var responsiveness: Float get() = _constraint?.responsiveness ?: 10f; set(v) { ensureConstraint().responsiveness = v }
    var limitsEnabled: Boolean get() = _constraint?.limitsEnabled ?: false; set(v) { ensureConstraint().limitsEnabled = v }
    var upperAngle: Float get() = _constraint?.upperAngle ?: 45f; set(v) { ensureConstraint().upperAngle = v }
    var lowerAngle: Float get() = _constraint?.lowerAngle ?: -45f; set(v) { ensureConstraint().lowerAngle = v }
    var upperLimit: Float get() = _constraint?.upperLimit ?: 10f; set(v) { ensureConstraint().upperLimit = v }
    var lowerLimit: Float get() = _constraint?.lowerLimit ?: -10f; set(v) { ensureConstraint().lowerLimit = v }
    var motorMaxAcceleration: Float get() = _constraint?.motorMaxAcceleration ?: 100f; set(v) { ensureConstraint().motorMaxAcceleration = v }
    var targetPosition: Float get() = _constraint?.targetPosition ?: 0f; set(v) { ensureConstraint().targetPosition = v }
    var targetAngle: Float get() = _constraint?.targetAngle ?: 0f; set(v) { ensureConstraint().targetAngle = v }
    var servoMaxTorque: Float get() = _constraint?.servoMaxTorque ?: 10000f; set(v) { ensureConstraint().servoMaxTorque = v }
    var maxVelocity: Float get() = _constraint?.maxVelocity ?: 100f; set(v) { ensureConstraint().maxVelocity = v }
    var maxAngularVelocity: Float get() = _constraint?.maxAngularVelocity ?: 50f; set(v) { ensureConstraint().maxAngularVelocity = v }
    var angularVelocityVec: Vec3 get() = _constraint?.angularVelocityVec ?: Vec3.ZERO; set(v) { ensureConstraint().angularVelocityVec = v }
    var torqueVec: Vec3 get() = _constraint?.torqueVec ?: Vec3.ZERO; set(v) { ensureConstraint().torqueVec = v }
    var forceVec: Vec3 get() = _constraint?.forceVec ?: Vec3.ZERO; set(v) { ensureConstraint().forceVec = v }
    var relativeTo: String get() = _constraint?.relativeTo ?: "Attachment0"; set(v) { ensureConstraint().relativeTo = v }
    var applyAtCenterOfMass: Boolean get() = _constraint?.applyAtCenterOfMass ?: true; set(v) { ensureConstraint().applyAtCenterOfMass = v }
    var alignOneAttachment: Boolean get() = _constraint?.alignOneAttachment ?: true; set(v) { ensureConstraint().alignOneAttachment = v }
    var rigidityEnabled: Boolean get() = _constraint?.rigidityEnabled ?: false; set(v) { ensureConstraint().rigidityEnabled = v }
    var velocityConstraintMode: String get() = _constraint?.velocityConstraintMode ?: "Vector"; set(v) { ensureConstraint().velocityConstraintMode = v }
    var lineDirection: Vec3 get() = _constraint?.lineDirection ?: ConstraintData.UNIT_X; set(v) { ensureConstraint().lineDirection = v }
    var planeTangent: Vec3 get() = _constraint?.planeTangent ?: ConstraintData.UNIT_X; set(v) { ensureConstraint().planeTangent = v }
    var planeBinormal: Vec3 get() = _constraint?.planeBinormal ?: ConstraintData.UNIT_Z; set(v) { ensureConstraint().planeBinormal = v }
    var lineForceMagnitude: Float get() = _constraint?.lineForceMagnitude ?: 0f; set(v) { ensureConstraint().lineForceMagnitude = v }
    var inverseSquareLaw: Boolean get() = _constraint?.inverseSquareLaw ?: false; set(v) { ensureConstraint().inverseSquareLaw = v }
    var restAngle: Float get() = _constraint?.restAngle ?: 0f; set(v) { ensureConstraint().restAngle = v }
    var torsionStiffness: Float get() = _constraint?.torsionStiffness ?: 100f; set(v) { ensureConstraint().torsionStiffness = v }
    var torsionDamping: Float get() = _constraint?.torsionDamping ?: 10f; set(v) { ensureConstraint().torsionDamping = v }
    var ikType: String get() = _constraint?.ikType ?: "Transform"; set(v) { ensureConstraint().ikType = v }
    var ikEndEffector: RbxInstance? get() = _constraint?.ikEndEffector; set(v) { if (v != null || _constraint != null) ensureConstraint().ikEndEffector = v }
    var ikChainRoot: RbxInstance? get() = _constraint?.ikChainRoot; set(v) { if (v != null || _constraint != null) ensureConstraint().ikChainRoot = v }
    var ikTarget: RbxInstance? get() = _constraint?.ikTarget; set(v) { if (v != null || _constraint != null) ensureConstraint().ikTarget = v }
    var ikPole: RbxInstance? get() = _constraint?.ikPole; set(v) { if (v != null || _constraint != null) ensureConstraint().ikPole = v }
    var ikWeight: Float get() = _constraint?.ikWeight ?: 1f; set(v) { ensureConstraint().ikWeight = v }
    var wrapOrder: Int get() = _constraint?.wrapOrder ?: 1; set(v) { ensureConstraint().wrapOrder = v }
    var wrapPuffiness: Float get() = _constraint?.wrapPuffiness ?: 1f; set(v) { ensureConstraint().wrapPuffiness = v }
    var throttleFloat: Float get() = _constraint?.throttleFloat ?: 0f; set(v) { ensureConstraint().throttleFloat = v }
    var steerFloat: Float get() = _constraint?.steerFloat ?: 0f; set(v) { ensureConstraint().steerFloat = v }
    var maxSpeed: Float get() = _constraint?.maxSpeed ?: 25f; set(v) { ensureConstraint().maxSpeed = v }
    var torque: Float get() = _constraint?.torque ?: 10f; set(v) { ensureConstraint().torque = v }
    var turnSpeed: Float get() = _constraint?.turnSpeed ?: 1f; set(v) { ensureConstraint().turnSpeed = v }

    // Mesh / Texture / Appearance / BodyColors / Accessory
    var meshId: String get() = _meshTex?.meshId ?: ""; set(v) { if (v.isNotEmpty() || _meshTex != null) ensureMeshTex().meshId = v }
    var textureId: String get() = _meshTex?.textureId ?: ""; set(v) { if (v.isNotEmpty() || _meshTex != null) ensureMeshTex().textureId = v }
    var normalMapId: String get() = _meshTex?.normalMapId ?: ""; set(v) { if (v.isNotEmpty() || _meshTex != null) ensureMeshTex().normalMapId = v }
    var roughnessMapId: String get() = _meshTex?.roughnessMapId ?: ""; set(v) { if (v.isNotEmpty() || _meshTex != null) ensureMeshTex().roughnessMapId = v }
    var metalnessMapId: String get() = _meshTex?.metalnessMapId ?: ""; set(v) { if (v.isNotEmpty() || _meshTex != null) ensureMeshTex().metalnessMapId = v }
    var meshDataBytes: ByteArray? get() = _meshTex?.meshDataBytes; set(v) { if (v != null || _meshTex != null) ensureMeshTex().meshDataBytes = v }
    var childDataBytes: ByteArray? get() = _meshTex?.childDataBytes; set(v) { if (v != null || _meshTex != null) ensureMeshTex().childDataBytes = v }
    var physicsDataBytes: ByteArray? get() = _meshTex?.physicsDataBytes; set(v) { if (v != null || _meshTex != null) ensureMeshTex().physicsDataBytes = v }
    var meshType: String get() = _meshTex?.meshType ?: ""; set(v) { if (v.isNotEmpty() || _meshTex != null) ensureMeshTex().meshType = v }
    var meshScale: Vec3 get() = _meshTex?.meshScale ?: Vec3.ONE; set(v) { if (v != Vec3.ONE || _meshTex != null) ensureMeshTex().meshScale = v }
    var studsPerTileU: Float get() = _meshTex?.studsPerTileU ?: 2f; set(v) { ensureMeshTex().studsPerTileU = v }
    var studsPerTileV: Float get() = _meshTex?.studsPerTileV ?: 2f; set(v) { ensureMeshTex().studsPerTileV = v }
    var offsetStudsU: Float get() = _meshTex?.offsetStudsU ?: 0f; set(v) { ensureMeshTex().offsetStudsU = v }
    var offsetStudsV: Float get() = _meshTex?.offsetStudsV ?: 0f; set(v) { ensureMeshTex().offsetStudsV = v }
    var decalFace: NormalId get() = _meshTex?.decalFace ?: NormalId.Front; set(v) { ensureMeshTex().decalFace = v }
    var isTiledTexture: Boolean get() = _meshTex?.isTiledTexture ?: false; set(v) { ensureMeshTex().isTiledTexture = v }
    var attachmentPoint: CFrame get() = _meshTex?.attachmentPoint ?: CFrame.IDENTITY; set(v) { ensureMeshTex().attachmentPoint = v }
    var characterMeshBodyPart: String get() = _meshTex?.characterMeshBodyPart ?: ""; set(v) { ensureMeshTex().characterMeshBodyPart = v }
    var headColor3: Color3? get() = _meshTex?.headColor3; set(v) { if (v != null || _meshTex != null) ensureMeshTex().headColor3 = v }
    var torsoColor3: Color3? get() = _meshTex?.torsoColor3; set(v) { if (v != null || _meshTex != null) ensureMeshTex().torsoColor3 = v }
    var leftArmColor3: Color3? get() = _meshTex?.leftArmColor3; set(v) { if (v != null || _meshTex != null) ensureMeshTex().leftArmColor3 = v }
    var rightArmColor3: Color3? get() = _meshTex?.rightArmColor3; set(v) { if (v != null || _meshTex != null) ensureMeshTex().rightArmColor3 = v }
    var leftLegColor3: Color3? get() = _meshTex?.leftLegColor3; set(v) { if (v != null || _meshTex != null) ensureMeshTex().leftLegColor3 = v }
    var rightLegColor3: Color3? get() = _meshTex?.rightLegColor3; set(v) { if (v != null || _meshTex != null) ensureMeshTex().rightLegColor3 = v }

    // Lights / Particles / Beams / Trails / Highlight / PostFX / Sky
    var lightEnabled: Boolean get() = _effect?.lightEnabled ?: true; set(v) { ensureEffect().lightEnabled = v }
    var lightColor: Color3 get() = _effect?.lightColor ?: Color3.WHITE; set(v) { ensureEffect().lightColor = v }
    var lightBrightness: Float get() = _effect?.lightBrightness ?: 1f; set(v) { ensureEffect().lightBrightness = v }
    var lightRange: Float get() = _effect?.lightRange ?: 16f; set(v) { ensureEffect().lightRange = v }
    var lightAngle: Float get() = _effect?.lightAngle ?: 90f; set(v) { ensureEffect().lightAngle = v }
    var lightFace: NormalId get() = _effect?.lightFace ?: NormalId.Front; set(v) { ensureEffect().lightFace = v }
    var emitterEnabled: Boolean get() = _effect?.emitterEnabled ?: true; set(v) { ensureEffect().emitterEnabled = v }
    var particleRate: Float get() = _effect?.particleRate ?: 18f; set(v) { ensureEffect().particleRate = v }
    var particleSpeed: Float get() = _effect?.particleSpeed ?: 5f; set(v) { ensureEffect().particleSpeed = v }
    var particleLifetime: Float get() = _effect?.particleLifetime ?: 1.6f; set(v) { ensureEffect().particleLifetime = v }
    var particleSize: Float get() = _effect?.particleSize ?: 1f; set(v) { ensureEffect().particleSize = v }
    var particleColor: Color3 get() = _effect?.particleColor ?: Color3.WHITE; set(v) { ensureEffect().particleColor = v }
    var particleLightEmission: Float get() = _effect?.particleLightEmission ?: 0.6f; set(v) { ensureEffect().particleLightEmission = v }
    var particleSpreadDeg: Float get() = _effect?.particleSpreadDeg ?: 24f; set(v) { ensureEffect().particleSpreadDeg = v }
    var beamWidth0: Float get() = _effect?.beamWidth0 ?: 1f; set(v) { ensureEffect().beamWidth0 = v }
    var beamWidth1: Float get() = _effect?.beamWidth1 ?: 1f; set(v) { ensureEffect().beamWidth1 = v }
    var beamCurveSize0: Float get() = _effect?.beamCurveSize0 ?: 0f; set(v) { ensureEffect().beamCurveSize0 = v }
    var beamCurveSize1: Float get() = _effect?.beamCurveSize1 ?: 0f; set(v) { ensureEffect().beamCurveSize1 = v }
    var beamTextureSpeed: Float get() = _effect?.beamTextureSpeed ?: 1f; set(v) { ensureEffect().beamTextureSpeed = v }
    var trailMinLength: Float get() = _effect?.trailMinLength ?: 0.25f; set(v) { ensureEffect().trailMinLength = v }
    var highlightFillColor: Color3 get() = _effect?.highlightFillColor ?: EffectData.DEFAULT_HIGHLIGHT_FILL; set(v) { ensureEffect().highlightFillColor = v }
    var highlightOutlineColor: Color3 get() = _effect?.highlightOutlineColor ?: Color3.WHITE; set(v) { ensureEffect().highlightOutlineColor = v }
    var highlightFillTransparency: Float get() = _effect?.highlightFillTransparency ?: 0.5f; set(v) { ensureEffect().highlightFillTransparency = v }
    var highlightOutlineTransparency: Float get() = _effect?.highlightOutlineTransparency ?: 0f; set(v) { ensureEffect().highlightOutlineTransparency = v }
    var highlightAlwaysOnTop: Boolean get() = _effect?.highlightAlwaysOnTop ?: true; set(v) { ensureEffect().highlightAlwaysOnTop = v }
    var ccBrightness: Float get() = _effect?.ccBrightness ?: 0f; set(v) { ensureEffect().ccBrightness = v }
    var ccContrast: Float get() = _effect?.ccContrast ?: 0f; set(v) { ensureEffect().ccContrast = v }
    var ccSaturation: Float get() = _effect?.ccSaturation ?: 0f; set(v) { ensureEffect().ccSaturation = v }
    var ccTintColor: Color3 get() = _effect?.ccTintColor ?: Color3.WHITE; set(v) { ensureEffect().ccTintColor = v }
    var skyBk: String get() = _effect?.skyBk ?: ""; set(v) { ensureEffect().skyBk = v }
    var skyDn: String get() = _effect?.skyDn ?: ""; set(v) { ensureEffect().skyDn = v }
    var skyFt: String get() = _effect?.skyFt ?: ""; set(v) { ensureEffect().skyFt = v }
    var skyLf: String get() = _effect?.skyLf ?: ""; set(v) { ensureEffect().skyLf = v }
    var skyRt: String get() = _effect?.skyRt ?: ""; set(v) { ensureEffect().skyRt = v }
    var skyUp: String get() = _effect?.skyUp ?: ""; set(v) { ensureEffect().skyUp = v }
    var atmoDensity: Float get() = _effect?.atmoDensity ?: 0.3f; set(v) { ensureEffect().atmoDensity = v }
    var atmoOffset: Float get() = _effect?.atmoOffset ?: 0.25f; set(v) { ensureEffect().atmoOffset = v }
    var atmoColor: Color3 get() = _effect?.atmoColor ?: EffectData.DEFAULT_ATMO_COLOR; set(v) { ensureEffect().atmoColor = v }
    var atmoDecay: Color3 get() = _effect?.atmoDecay ?: EffectData.DEFAULT_ATMO_DECAY; set(v) { ensureEffect().atmoDecay = v }
    var atmoGlare: Float get() = _effect?.atmoGlare ?: 0f; set(v) { ensureEffect().atmoGlare = v }
    var atmoHaze: Float get() = _effect?.atmoHaze ?: 0f; set(v) { ensureEffect().atmoHaze = v }
    var cloudsEnabled: Boolean get() = _effect?.cloudsEnabled ?: true; set(v) { ensureEffect().cloudsEnabled = v }
    var cloudsCover: Float get() = _effect?.cloudsCover ?: 0.5f; set(v) { ensureEffect().cloudsCover = v }
    var cloudsDensity: Float get() = _effect?.cloudsDensity ?: 0.7f; set(v) { ensureEffect().cloudsDensity = v }
    var cloudsColor: Color3 get() = _effect?.cloudsColor ?: Color3.WHITE; set(v) { ensureEffect().cloudsColor = v }
    var blurSize: Float get() = _effect?.blurSize ?: 0f; set(v) { ensureEffect().blurSize = v }
    var sunRaysIntensity: Float get() = _effect?.sunRaysIntensity ?: 0f; set(v) { ensureEffect().sunRaysIntensity = v }
    var sunRaysSpread: Float get() = _effect?.sunRaysSpread ?: 0.4f; set(v) { ensureEffect().sunRaysSpread = v }
    var dofFocusDistance: Float get() = _effect?.dofFocusDistance ?: 24f; set(v) { ensureEffect().dofFocusDistance = v }
    var dofInFocusRadius: Float get() = _effect?.dofInFocusRadius ?: 16f; set(v) { ensureEffect().dofInFocusRadius = v }
    var dofFarIntensity: Float get() = _effect?.dofFarIntensity ?: 0.25f; set(v) { ensureEffect().dofFarIntensity = v }
    var dofNearIntensity: Float get() = _effect?.dofNearIntensity ?: 0.1f; set(v) { ensureEffect().dofNearIntensity = v }

    // GUI
    var labelText: String get() = _gui?.labelText ?: ""; set(v) { ensureGui().labelText = v }
    var placeholderText: String get() = _gui?.placeholderText ?: ""; set(v) { ensureGui().placeholderText = v }
    var placeholderColor: Color3 get() = _gui?.placeholderColor ?: GuiData.DEFAULT_PLACEHOLDER_COLOR; set(v) { ensureGui().placeholderColor = v }
    var clearTextOnFocus: Boolean get() = _gui?.clearTextOnFocus ?: true; set(v) { ensureGui().clearTextOnFocus = v }
    var textEditable: Boolean get() = _gui?.textEditable ?: true; set(v) { ensureGui().textEditable = v }
    var guiVisible: Boolean get() = _gui?.guiVisible ?: true; set(v) { ensureGui().guiVisible = v }
    var guiEnabled: Boolean get() = _gui?.guiEnabled ?: true; set(v) { ensureGui().guiEnabled = v }
    var ignoreGuiInset: Boolean get() = _gui?.ignoreGuiInset ?: false; set(v) { ensureGui().ignoreGuiInset = v }
    var guiPosition: UDim2 get() = _gui?.guiPosition ?: UDim2.ZERO; set(v) { ensureGui().guiPosition = v }
    var guiSize: UDim2 get() = _gui?.guiSize ?: GuiData.DEFAULT_GUI_SIZE; set(v) { ensureGui().guiSize = v }
    var anchorPoint: Vec2 get() = _gui?.anchorPoint ?: Vec2.ZERO; set(v) { ensureGui().anchorPoint = v }
    var backgroundColor: Color3 get() = _gui?.backgroundColor ?: Color3.WHITE; set(v) { ensureGui().backgroundColor = v }
    var backgroundTransparency: Float get() = _gui?.backgroundTransparency ?: 0f; set(v) { ensureGui().backgroundTransparency = v }
    var borderSizePixel: Int get() = _gui?.borderSizePixel ?: 1; set(v) { ensureGui().borderSizePixel = v }
    var borderColor: Color3 get() = _gui?.borderColor ?: GuiData.DEFAULT_BORDER_COLOR; set(v) { ensureGui().borderColor = v }
    var zIndex: Int get() = _gui?.zIndex ?: 1; set(v) { ensureGui().zIndex = v }
    var clipsDescendants: Boolean get() = _gui?.clipsDescendants ?: false; set(v) { ensureGui().clipsDescendants = v }
    var layoutOrder: Int get() = _gui?.layoutOrder ?: 0; set(v) { ensureGui().layoutOrder = v }
    var textColor: Color3 get() = _gui?.textColor ?: Color3.BLACK; set(v) { ensureGui().textColor = v }
    var textSize: Float get() = _gui?.textSize ?: 14f; set(v) { ensureGui().textSize = v }
    var textTransparency: Float get() = _gui?.textTransparency ?: 0f; set(v) { ensureGui().textTransparency = v }
    var textScaled: Boolean get() = _gui?.textScaled ?: false; set(v) { ensureGui().textScaled = v }
    var textWrapped: Boolean get() = _gui?.textWrapped ?: false; set(v) { ensureGui().textWrapped = v }
    var richText: Boolean get() = _gui?.richText ?: false; set(v) { ensureGui().richText = v }
    var fontFamilyUri: String get() = _gui?.fontFamilyUri ?: ""; set(v) { ensureGui().fontFamilyUri = v }
    var fontWeightValue: Int get() = _gui?.fontWeightValue ?: 400; set(v) { ensureGui().fontWeightValue = v }
    var fontItalic: Boolean get() = _gui?.fontItalic ?: false; set(v) { ensureGui().fontItalic = v }
    var fontEnumName: String get() = _gui?.fontEnumName ?: ""; set(v) { ensureGui().fontEnumName = v }
    var imageUrl: String get() = _gui?.imageUrl ?: ""; set(v) { ensureGui().imageUrl = v }
    var imageColor: Color3 get() = _gui?.imageColor ?: Color3.WHITE; set(v) { ensureGui().imageColor = v }
    var imageTransparency: Float get() = _gui?.imageTransparency ?: 0f; set(v) { ensureGui().imageTransparency = v }
    var imageScaleType: String get() = _gui?.imageScaleType ?: "Stretch"; set(v) { ensureGui().imageScaleType = v }
    var sliceCenter: RbxRect get() = _gui?.sliceCenter ?: GuiData.DEFAULT_SLICE_CENTER; set(v) { ensureGui().sliceCenter = v }
    var sliceScale: Float get() = _gui?.sliceScale ?: 1f; set(v) { ensureGui().sliceScale = v }
    var cornerRadius: UDim get() = _gui?.cornerRadius ?: UDim.ZERO; set(v) { ensureGui().cornerRadius = v }
    var strokeThickness: Float get() = _gui?.strokeThickness ?: 1f; set(v) { ensureGui().strokeThickness = v }
    var strokeColor: Color3 get() = _gui?.strokeColor ?: Color3.BLACK; set(v) { ensureGui().strokeColor = v }
    var strokeTransparency: Float get() = _gui?.strokeTransparency ?: 0f; set(v) { ensureGui().strokeTransparency = v }
    var applyStrokeMode: String get() = _gui?.applyStrokeMode ?: "Contextual"; set(v) { ensureGui().applyStrokeMode = v }
    var guiRotation: Float get() = _gui?.guiRotation ?: 0f; set(v) { ensureGui().guiRotation = v }
    var automaticCanvasSize: String get() = _gui?.automaticCanvasSize ?: "None"; set(v) { ensureGui().automaticCanvasSize = v }
    var minSize: Vec2 get() = _gui?.minSize ?: Vec2.ZERO; set(v) { ensureGui().minSize = v }
    var maxSize: Vec2 get() = _gui?.maxSize ?: GuiData.DEFAULT_MAX_SIZE; set(v) { ensureGui().maxSize = v }
    var flexMode: String get() = _gui?.flexMode ?: "None"; set(v) { ensureGui().flexMode = v }
    var growRatio: Float get() = _gui?.growRatio ?: 0f; set(v) { ensureGui().growRatio = v }
    var shrinkRatio: Float get() = _gui?.shrinkRatio ?: 0f; set(v) { ensureGui().shrinkRatio = v }
    var aspectType: String get() = _gui?.aspectType ?: "FitWithinMaxSize"; set(v) { ensureGui().aspectType = v }
    var dominantAxis: String get() = _gui?.dominantAxis ?: "Width"; set(v) { ensureGui().dominantAxis = v }
    var currentCamera: RbxInstance? get() = _gui?.currentCamera; set(v) { if (v != null || _gui != null) ensureGui().currentCamera = v }
    var listPadding: UDim get() = _gui?.listPadding ?: UDim.ZERO; set(v) { ensureGui().listPadding = v }
    var fillDirectionVertical: Boolean get() = _gui?.fillDirectionVertical ?: true; set(v) { ensureGui().fillDirectionVertical = v }
    var horizontalAlignment: Int get() = _gui?.horizontalAlignment ?: 1; set(v) { ensureGui().horizontalAlignment = v }
    var verticalAlignment: Int get() = _gui?.verticalAlignment ?: 1; set(v) { ensureGui().verticalAlignment = v }
    var paddingTop: UDim get() = _gui?.paddingTop ?: UDim.ZERO; set(v) { ensureGui().paddingTop = v }
    var paddingBottom: UDim get() = _gui?.paddingBottom ?: UDim.ZERO; set(v) { ensureGui().paddingBottom = v }
    var paddingLeft: UDim get() = _gui?.paddingLeft ?: UDim.ZERO; set(v) { ensureGui().paddingLeft = v }
    var paddingRight: UDim get() = _gui?.paddingRight ?: UDim.ZERO; set(v) { ensureGui().paddingRight = v }
    var canvasSize: UDim2 get() = _gui?.canvasSize ?: GuiData.DEFAULT_CANVAS_SIZE; set(v) { ensureGui().canvasSize = v }
    var canvasPosition: Vec2 get() = _gui?.canvasPosition ?: Vec2.ZERO; set(v) { ensureGui().canvasPosition = v }
    var scrollingEnabled: Boolean get() = _gui?.scrollingEnabled ?: true; set(v) { ensureGui().scrollingEnabled = v }
    var scrollBarThickness: Int get() = _gui?.scrollBarThickness ?: 8; set(v) { ensureGui().scrollBarThickness = v }
    var cellSize: UDim2 get() = _gui?.cellSize ?: GuiData.DEFAULT_GUI_SIZE; set(v) { ensureGui().cellSize = v }
    var cellPadding: UDim2 get() = _gui?.cellPadding ?: GuiData.DEFAULT_CELL_PADDING; set(v) { ensureGui().cellPadding = v }
    var aspectRatio: Float get() = _gui?.aspectRatio ?: 1f; set(v) { ensureGui().aspectRatio = v }
    var uiScale: Float get() = _gui?.uiScale ?: 1f; set(v) { ensureGui().uiScale = v }
    var gradientColors: List<ColorSequenceKeypoint> get() = _gui?.gradientColors ?: emptyList(); set(v) { ensureGui().gradientColors = v }
    var gradientRotation: Float get() = _gui?.gradientRotation ?: 0f; set(v) { ensureGui().gradientRotation = v }
    var currentPageIndex: Int get() = _gui?.currentPageIndex ?: 0; set(v) { ensureGui().currentPageIndex = v }
    var studsOffset: Vec3 get() = _gui?.studsOffset ?: Vec3.ZERO; set(v) { ensureGui().studsOffset = v }
    var maxDistance: Float get() = _gui?.maxDistance ?: 120f; set(v) { ensureGui().maxDistance = v }
    var adornee: RbxInstance? get() = _gui?.adornee; set(v) { if (v != null || _gui != null) ensureGui().adornee = v }
    var surfaceFace: NormalId get() = _gui?.surfaceFace ?: NormalId.Front; set(v) { ensureGui().surfaceFace = v }
    var surfaceCanvasSize: Vec2 get() = _gui?.surfaceCanvasSize ?: GuiData.DEFAULT_SURFACE_CANVAS; set(v) { ensureGui().surfaceCanvasSize = v }
    var groupColor: Color3 get() = _gui?.groupColor ?: Color3.WHITE; set(v) { ensureGui().groupColor = v }
    var groupTransparency: Float get() = _gui?.groupTransparency ?: 0f; set(v) { ensureGui().groupTransparency = v }
    var listWraps: Boolean get() = _gui?.listWraps ?: false; set(v) { ensureGui().listWraps = v }
    var dragEnabled: Boolean get() = _gui?.dragEnabled ?: true; set(v) { ensureGui().dragEnabled = v }
    var dragStyle: String get() = _gui?.dragStyle ?: "TranslatePlane"; set(v) { ensureGui().dragStyle = v }

    // Humanoid
    var humanoidHealth: Float get() = _humanoid?.humanoidHealth ?: 100f; set(v) { ensureHumanoid().humanoidHealth = v }
    var humanoidMaxHealth: Float get() = _humanoid?.humanoidMaxHealth ?: 100f; set(v) { ensureHumanoid().humanoidMaxHealth = v }
    var humanoidWalkSpeed: Float get() = _humanoid?.humanoidWalkSpeed ?: 16f; set(v) { ensureHumanoid().humanoidWalkSpeed = v }
    var humanoidJumpPower: Float get() = _humanoid?.humanoidJumpPower ?: 50f; set(v) { ensureHumanoid().humanoidJumpPower = v }
    var humanoidJumpHeight: Float get() = _humanoid?.humanoidJumpHeight ?: 7.2f; set(v) { ensureHumanoid().humanoidJumpHeight = v }
    var humanoidUseJumpPower: Boolean get() = _humanoid?.humanoidUseJumpPower ?: true; set(v) { ensureHumanoid().humanoidUseJumpPower = v }
    var humanoidHipHeight: Float get() = _humanoid?.humanoidHipHeight ?: 0f; set(v) { ensureHumanoid().humanoidHipHeight = v }
    var humanoidAutoRotate: Boolean get() = _humanoid?.humanoidAutoRotate ?: true; set(v) { ensureHumanoid().humanoidAutoRotate = v }
    var humanoidRigType: AvatarRigType get() = _humanoid?.humanoidRigType ?: AvatarRigType.R6; set(v) { ensureHumanoid().humanoidRigType = v }
    var humanoidPlatformStand: Boolean get() = _humanoid?.humanoidPlatformStand ?: false; set(v) { ensureHumanoid().humanoidPlatformStand = v }
    var humanoidSit: Boolean get() = _humanoid?.humanoidSit ?: false; set(v) { ensureHumanoid().humanoidSit = v }
    var humanoidSeatPart: RbxInstance? get() = _humanoid?.humanoidSeatPart; set(v) { if (v != null || _humanoid != null) ensureHumanoid().humanoidSeatPart = v }
    var humanoidMoveDirection: Vec3 get() = _humanoid?.humanoidMoveDirection ?: Vec3.ZERO; set(v) { ensureHumanoid().humanoidMoveDirection = v }
    var humanoidWalkToPoint: Vec3 get() = _humanoid?.humanoidWalkToPoint ?: Vec3.ZERO; set(v) { ensureHumanoid().humanoidWalkToPoint = v }
    var humanoidWalkToPart: RbxInstance? get() = _humanoid?.humanoidWalkToPart; set(v) { if (v != null || _humanoid != null) ensureHumanoid().humanoidWalkToPart = v }
    var humanoidScale: Float get() = _humanoid?.humanoidScale ?: 1f; set(v) { ensureHumanoid().humanoidScale = v }

    // Audio & DSP
    var soundId: String get() = _audio?.soundId ?: ""; set(v) { if (v.isNotEmpty() || _audio != null) ensureAudio().soundId = v }
    var soundVolume: Float get() = _audio?.soundVolume ?: 0.5f; set(v) { ensureAudio().soundVolume = v }
    var soundLooped: Boolean get() = _audio?.soundLooped ?: false; set(v) { ensureAudio().soundLooped = v }
    var soundPlaying: Boolean get() = _audio?.soundPlaying ?: false; set(v) { ensureAudio().soundPlaying = v }
    var soundPlaybackSpeed: Float get() = _audio?.soundPlaybackSpeed ?: 1f; set(v) { ensureAudio().soundPlaybackSpeed = v }
    var rollOffMaxDistance: Float get() = _audio?.rollOffMaxDistance ?: 120f; set(v) { ensureAudio().rollOffMaxDistance = v }
    var soundGroup: RbxInstance? get() = _audio?.soundGroup; set(v) { if (v != null || _audio != null) ensureAudio().soundGroup = v }
    var eqLowGain: Float get() = _audio?.eqLowGain ?: 0f; set(v) { ensureAudio().eqLowGain = v }
    var eqMidGain: Float get() = _audio?.eqMidGain ?: 0f; set(v) { ensureAudio().eqMidGain = v }
    var eqHighGain: Float get() = _audio?.eqHighGain ?: 0f; set(v) { ensureAudio().eqHighGain = v }
    var reverbWetLevel: Float get() = _audio?.reverbWetLevel ?: -6f; set(v) { ensureAudio().reverbWetLevel = v }
    var reverbDecayTime: Float get() = _audio?.reverbDecayTime ?: 1.2f; set(v) { ensureAudio().reverbDecayTime = v }
    var compressorThreshold: Float get() = _audio?.compressorThreshold ?: -18f; set(v) { ensureAudio().compressorThreshold = v }
    var compressorRatio: Float get() = _audio?.compressorRatio ?: 3f; set(v) { ensureAudio().compressorRatio = v }
    var distortionLevel: Float get() = _audio?.distortionLevel ?: 0.5f; set(v) { ensureAudio().distortionLevel = v }
    var echoDelay: Float get() = _audio?.echoDelay ?: 0.5f; set(v) { ensureAudio().echoDelay = v }
    var echoFeedback: Float get() = _audio?.echoFeedback ?: 0.4f; set(v) { ensureAudio().echoFeedback = v }
    var echoDryLevel: Float get() = _audio?.echoDryLevel ?: 0f; set(v) { ensureAudio().echoDryLevel = v }
    var echoWetLevel: Float get() = _audio?.echoWetLevel ?: -6f; set(v) { ensureAudio().echoWetLevel = v }
    var tremoloFrequency: Float get() = _audio?.tremoloFrequency ?: 5f; set(v) { ensureAudio().tremoloFrequency = v }
    var tremoloDepth: Float get() = _audio?.tremoloDepth ?: 0.5f; set(v) { ensureAudio().tremoloDepth = v }
    var pitchShiftOctave: Float get() = _audio?.pitchShiftOctave ?: 1f; set(v) { ensureAudio().pitchShiftOctave = v }
    var audioWireSource: RbxInstance? get() = _audio?.audioWireSource; set(v) { if (v != null || _audio != null) ensureAudio().audioWireSource = v }
    var audioWireTarget: RbxInstance? get() = _audio?.audioWireTarget; set(v) { if (v != null || _audio != null) ensureAudio().audioWireTarget = v }

    // Script / Animation / Model / Tool / Prompt / ValueBase
    var scriptSource: String get() = _scriptAnim?.scriptSource ?: ""; set(v) { if (v.isNotEmpty() || _scriptAnim != null) ensureScriptAnim().scriptSource = v }
    var scriptBytecode: ByteArray? get() = _scriptAnim?.scriptBytecode; set(v) { if (v != null || _scriptAnim != null) ensureScriptAnim().scriptBytecode = v }
    var scriptDisabled: Boolean get() = _scriptAnim?.scriptDisabled ?: false; set(v) { ensureScriptAnim().scriptDisabled = v }
    var runContext: Int get() = _scriptAnim?.runContext ?: 0; set(v) { ensureScriptAnim().runContext = v }
    var animationId: String get() = _scriptAnim?.animationId ?: ""; set(v) { if (v.isNotEmpty() || _scriptAnim != null) ensureScriptAnim().animationId = v }
    var animLoop: Boolean get() = _scriptAnim?.animLoop ?: true; set(v) { ensureScriptAnim().animLoop = v }
    var animPriority: Int get() = _scriptAnim?.animPriority ?: 2; set(v) { ensureScriptAnim().animPriority = v }
    var keyframeTime: Float get() = _scriptAnim?.keyframeTime ?: 0f; set(v) { ensureScriptAnim().keyframeTime = v }
    var poseWeight: Float get() = _scriptAnim?.poseWeight ?: 1f; set(v) { ensureScriptAnim().poseWeight = v }
    var poseEasingStyle: EasingStyle get() = _scriptAnim?.poseEasingStyle ?: EasingStyle.Linear; set(v) { ensureScriptAnim().poseEasingStyle = v }
    var poseEasingDirection: EasingDirection get() = _scriptAnim?.poseEasingDirection ?: EasingDirection.Out; set(v) { ensureScriptAnim().poseEasingDirection = v }
    var markerValue: String get() = _scriptAnim?.markerValue ?: ""; set(v) { if (v.isNotEmpty() || _scriptAnim != null) ensureScriptAnim().markerValue = v }
    var primaryPart: RbxInstance? get() = _scriptAnim?.primaryPart; set(v) { if (v != null || _scriptAnim != null) ensureScriptAnim().primaryPart = v }
    var worldPivot: CFrame? get() = _scriptAnim?.worldPivot; set(v) { if (v != null || _scriptAnim != null) ensureScriptAnim().worldPivot = v }
    var pivotOffset: CFrame get() = _scriptAnim?.pivotOffset ?: CFrame.IDENTITY; set(v) { if (v != CFrame.IDENTITY || _scriptAnim != null) ensureScriptAnim().pivotOffset = v }
    var modelScale: Float get() = _scriptAnim?.modelScale ?: 1f; set(v) { if (v != 1f || _scriptAnim != null) ensureScriptAnim().modelScale = v }
    var gripPos: Vec3 get() = _scriptAnim?.gripPos ?: Vec3.ZERO; set(v) { ensureScriptAnim().gripPos = v }
    var toolTip: String get() = _scriptAnim?.toolTip ?: ""; set(v) { ensureScriptAnim().toolTip = v }
    var canBeDropped: Boolean get() = _scriptAnim?.canBeDropped ?: true; set(v) { ensureScriptAnim().canBeDropped = v }
    var requiresHandle: Boolean get() = _scriptAnim?.requiresHandle ?: true; set(v) { ensureScriptAnim().requiresHandle = v }
    var promptEnabled: Boolean get() = _scriptAnim?.promptEnabled ?: true; set(v) { ensureScriptAnim().promptEnabled = v }
    var actionText: String get() = _scriptAnim?.actionText ?: "Interact"; set(v) { ensureScriptAnim().actionText = v }
    var objectText: String get() = _scriptAnim?.objectText ?: ""; set(v) { ensureScriptAnim().objectText = v }
    var holdDuration: Float get() = _scriptAnim?.holdDuration ?: 0f; set(v) { ensureScriptAnim().holdDuration = v }
    var maxActivationDistance: Float get() = _scriptAnim?.maxActivationDistance ?: 12f; set(v) { ensureScriptAnim().maxActivationDistance = v }
    var keyboardKeyCode: String get() = _scriptAnim?.keyboardKeyCode ?: "E"; set(v) { ensureScriptAnim().keyboardKeyCode = v }
    var clickMaxDistance: Float get() = _scriptAnim?.clickMaxDistance ?: 32f; set(v) { ensureScriptAnim().clickMaxDistance = v }
    var valueData: Any? get() = _scriptAnim?.valueData; set(v) { if (v != null || _scriptAnim != null) ensureScriptAnim().valueData = v }

    // ------------------------------------------------------------------
    // Schema-driven type & generic property helpers (Phase 5.2)
    // ------------------------------------------------------------------

    fun isA(targetClass: String): Boolean {
        if (className.equals(targetClass, ignoreCase = true) || targetClass == "Instance") return true
        if (targetClass == "BasePart" || targetClass == "PVInstance") {
            if (isBasePart) return true
        }
        if (targetClass == "GuiObject" || targetClass == "GuiBase2d") {
            if (isGuiElement) return true
        }
        return RbxApiSchema.isA(className, targetClass)
    }

    fun getDescriptorProperty(propName: String): Any? {
        getRawProperty(propName)?.let { return it }
        return RbxApiSchema.defaultPropertyValue(className, propName)
    }

    fun setDescriptorProperty(propName: String, value: Any?) {
        setRawProperty(propName, value)
    }

    fun addChild(child: RbxInstance) {
        val oldParent = child.parent
        if (oldParent != null && oldParent !== this) {
            oldParent.children.remove(child)
            if (child.className == "Bone") {
                oldParent.recomputeHasBoneChild()
            }
            oldParent.invalidateVisualCache()
        }
        child.parent = this
        children.add(child)
        if (child.className == "Bone") {
            hasBoneChild = true
        }
        invalidateVisualCache()
    }

    fun removeChild(child: RbxInstance): Boolean {
        val removed = children.remove(child)
        if (removed) {
            if (child.parent === this) child.parent = null
            if (child.className == "Bone") {
                recomputeHasBoneChild()
            }
            invalidateVisualCache()
        }
        return removed
    }

    fun clearChildren() {
        for (c in children) {
            if (c.parent === this) c.parent = null
        }
        children.clear()
        hasBoneChild = false
        invalidateVisualCache()
    }

    fun recomputeHasBoneChild() {
        var found = false
        for (i in children.indices) {
            if (children[i].className == "Bone") {
                found = true
                break
            }
        }
        hasBoneChild = found
    }

    private fun copyFieldsTo(copy: RbxInstance) {
        _properties?.takeIf { it.isNotEmpty() }?.let { copy.properties.putAll(it) }
        _partTags?.takeIf { it.isNotEmpty() }?.let { copy.partTags.addAll(it) }
        _attributes?.takeIf { it.isNotEmpty() }?.let { copy.attributes.putAll(it) }

        copy.isBasePart = isBasePart
        copy.isSpawnLocation = isSpawnLocation
        copy.isSeat = isSeat
        copy.isGuiElement = isGuiElement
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
        copy.collisionGroup = collisionGroup
        copy.enableFluidForces = enableFluidForces
        copy.cachedBoundingRadius = cachedBoundingRadius
        copy.hasBoneChild = hasBoneChild

        _constraint?.copyInto(copy.ensureConstraint())
        _meshTex?.copyInto(copy.ensureMeshTex())
        _effect?.copyInto(copy.ensureEffect())
        _gui?.copyInto(copy.ensureGui())
        _humanoid?.copyInto(copy.ensureHumanoid())
        _audio?.copyInto(copy.ensureAudio())
        _scriptAnim?.copyInto(copy.ensureScriptAnim())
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
        // Remap internal references only on components actually allocated
        fun remap(cloned: RbxInstance) {
            cloned._constraint?.let { c ->
                c.part0 = c.part0?.let { cloneMap[it] ?: it }
                c.part1 = c.part1?.let { cloneMap[it] ?: it }
                c.attachment0 = c.attachment0?.let { cloneMap[it] ?: it }
                c.attachment1 = c.attachment1?.let { cloneMap[it] ?: it }
            }
            cloned._gui?.let { g ->
                g.adornee = g.adornee?.let { cloneMap[it] ?: it }
            }
            cloned._scriptAnim?.let { sa ->
                sa.primaryPart = sa.primaryPart?.let { cloneMap[it] ?: it }
                if (sa.valueData is RbxInstance) {
                    sa.valueData = cloneMap[sa.valueData as RbxInstance] ?: sa.valueData
                }
            }
            for (ch in cloned.children) remap(ch)
        }
        remap(copy)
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
        val selfTex = _meshTex?.textureId.orEmpty()
        cachedEffectiveTexId = when {
            selfTex.isNotBlank() -> selfTex
            cachedSurfaceApp?.textureId?.isNotBlank() == true -> cachedSurfaceApp!!.textureId
            cachedSpecialMesh?.textureId?.isNotBlank() == true -> cachedSpecialMesh!!.textureId
            surfChild != null -> surfChild.textureId
            else -> ""
        }
        cachedSurfaceTexInfo = when {
            selfTex.isNotBlank() -> SurfaceTexInfo(selfTex, 0f, 0f, 0f, 0f, -1)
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
        _meshTex?.cachedPhysicsHulls?.let { return it }
        val bytes = _meshTex?.physicsDataBytes ?: return emptyList()
        val decoded = DracoAndCsgDecoder.decodeCsgPhysicsData(bytes)
        ensureMeshTex().cachedPhysicsHulls = decoded
        return decoded
    }

    fun resolveEffectiveMeshKey(): String? {
        ensureVisualCache()
        val mid = _meshTex?.meshId.orEmpty()
        val mbytes = _meshTex?.meshDataBytes
        if (className == "MeshPart" && mid.isNotBlank()) return "url:$mid"
        if ((className == "UnionOperation" || className == "IntersectOperation") && mbytes != null) {
            return "csg:$id"
        }
        val special = cachedSpecialMesh
        if (special != null && special.meshId.isNotBlank()) return "url:${special.meshId}"
        if (className == "MeshPart" && mbytes != null) return "mesh:$id"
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
        isBasePart = className in BASE_PART_CLASSES || RbxApiSchema.isA(className, "BasePart")
        isSpawnLocation = className == "SpawnLocation"
        isSeat = className == "Seat" || className == "VehicleSeat"
        isGuiElement = className in GUI_CLASSES || RbxApiSchema.isA(className, "GuiObject") || RbxApiSchema.isA(className, "LayerCollector")
        val props = _properties
        (props?.get("Name") as? String)?.takeIf { it.isNotEmpty() }?.let { name = it }
        if (!preserveDirectFields && props?.get("Name") == null) name = className

        // Parse Roblox Tags (BinaryString or null-separated String)
        when (val rawTags = props?.get("Tags")) {
            is ByteArray -> parseTagsBytes(rawTags)
            is String -> parseTagsString(rawTags)
        }
        (props?.get("AttributesSerialize") as? ByteArray)?.let { rawAttrs ->
            decodeAttributesBlob(rawAttrs)
        }

        if (isBasePart && props != null) {
            if (!preserveDirectFields) {
                cframe = (props["CFrame"] as? CFrame) ?: CFrame.IDENTITY
                size = (props["size"] as? Vec3)
                    ?: (props["Size"] as? Vec3)
                    ?: when (className) {
                        "SpawnLocation" -> Vec3(12f, 1f, 12f)
                        else -> Vec3(4f, 1.2f, 2f)
                    }
                cachedBoundingRadius = size.length() * 0.5f
                initialSize = (props["InitialSize"] as? Vec3) ?: Vec3.ZERO

                color = when {
                    props["Color3uint8"] is Color3 -> props["Color3uint8"] as Color3
                    props["Color"] is Color3 -> props["Color"] as Color3
                    props["BrickColor"] is Int -> BrickColors.colorFromId(props["BrickColor"] as Int)
                    props["BrickColor"] is String -> BrickColors.colorFromName(props["BrickColor"] as String)
                    else -> Color3.MEDIUM_STONE_GREY
                }

                material = when (val m = props["Material"]) {
                    is Int -> RbxMaterial.fromEnumValue(m)
                    is String -> RbxMaterial.fromName(m)
                    else -> RbxMaterial.Plastic
                }

                shape = when (className) {
                    "WedgePart" -> PartShape.Wedge
                    "CornerWedgePart" -> PartShape.CornerWedge
                    else -> when (val s = props["shape"] ?: props["Shape"]) {
                        is Int -> PartShape.fromToken(s)
                        is String -> PartShape.fromString(s)
                        else -> PartShape.Block
                    }
                }

                transparency = (props["Transparency"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0f
                reflectance = (props["Reflectance"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0f
                anchored = (props["Anchored"] as? Boolean) ?: false
                canCollide = (props["CanCollide"] as? Boolean) ?: true
                canTouch = (props["CanTouch"] as? Boolean) ?: true
                canQuery = (props["CanQuery"] as? Boolean) ?: true
                castShadow = (props["CastShadow"] as? Boolean) ?: true

                topSurface = when (val ts = props["TopSurface"]) {
                    is Int -> SurfaceType.fromToken(ts)
                    is String -> SurfaceType.fromString(ts)
                    else -> SurfaceType.Studs
                }
                bottomSurface = when (val bs = props["BottomSurface"]) {
                    is Int -> SurfaceType.fromToken(bs)
                    is String -> SurfaceType.fromString(bs)
                    else -> SurfaceType.Inlet
                }

                ((props["MeshId"] as? String) ?: (props["MeshContent"] as? String) ?: (props["AssetId"] as? String))
                    ?.takeIf { it.isNotEmpty() }?.let { meshId = it }
                ((props["TextureID"] as? String) ?: (props["TextureId"] as? String) ?: (props["TextureContent"] as? String))
                    ?.takeIf { it.isNotEmpty() }?.let { textureId = it }
                (props["PivotOffset"] as? CFrame)?.let { pivotOffset = it }
                ((props["MeshData"] as? ByteArray) ?: (props["MeshData2"] as? ByteArray))?.let { meshDataBytes = it }
                (props["ChildData"] as? ByteArray)?.let { childDataBytes = it }
                (props["PhysicsData"] as? ByteArray)?.let { physicsDataBytes = it }
                _meshTex?.cachedPhysicsHulls = null
                collisionGroup = (props["CollisionGroup"] as? String)?.ifBlank { "Default" } ?: "Default"
                velocity = (props["AssemblyLinearVelocity"] as? Vec3)
                    ?: (props["Velocity"] as? Vec3)
                    ?: Vec3.ZERO
                rotVelocity = (props["AssemblyAngularVelocity"] as? Vec3)
                    ?: (props["RotVelocity"] as? Vec3)
                    ?: Vec3.ZERO
                friction = (props["Friction"] as? Number)?.toFloat()?.coerceIn(0f, 2f) ?: 0.35f
                restitution = (props["Elasticity"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0.25f
                density = (props["Density"] as? Number)?.toFloat()?.coerceIn(0.05f, 100f) ?: 1.0f
                enableFluidForces = (props["EnableFluidForces"] as? Boolean) ?: false
            } else {
                (props["CFrame"] as? CFrame)?.let { cframe = it }
                ((props["size"] as? Vec3) ?: (props["Size"] as? Vec3))?.let {
                    size = it
                    cachedBoundingRadius = it.length() * 0.5f
                }
                (props["InitialSize"] as? Vec3)?.let { initialSize = it }
                ((props["MeshId"] as? String) ?: (props["MeshContent"] as? String) ?: (props["AssetId"] as? String))
                    ?.takeIf { it.isNotEmpty() }?.let { meshId = it }
                ((props["TextureID"] as? String) ?: (props["TextureId"] as? String) ?: (props["TextureContent"] as? String))
                    ?.takeIf { it.isNotEmpty() }?.let { textureId = it }
                ((props["MeshData"] as? ByteArray) ?: (props["MeshData2"] as? ByteArray))?.let { meshDataBytes = it }
                (props["ChildData"] as? ByteArray)?.let { childDataBytes = it }
                (props["PhysicsData"] as? ByteArray)?.let { physicsDataBytes = it }
                _meshTex?.cachedPhysicsHulls = null
            }
            if (className == "VehicleSeat") {
                throttleFloat = (props["ThrottleFloat"] as? Number)?.toFloat()
                    ?: (props["Throttle"] as? Number)?.toFloat() ?: 0f
                steerFloat = (props["SteerFloat"] as? Number)?.toFloat()
                    ?: (props["Steer"] as? Number)?.toFloat() ?: 0f
                maxSpeed = (props["MaxSpeed"] as? Number)?.toFloat()?.coerceIn(1f, 300f) ?: 25f
                torque = (props["Torque"] as? Number)?.toFloat()?.coerceIn(0.1f, 500f) ?: 10f
                turnSpeed = (props["TurnSpeed"] as? Number)?.toFloat()?.coerceIn(0.1f, 20f) ?: 1f
            }
        } else if (isGuiElement) {
            val g = ensureGui()
            val p = props ?: emptyMap()
            g.guiVisible = (p["Visible"] as? Boolean) ?: true
            g.guiEnabled = (p["Enabled"] as? Boolean) ?: true
            g.ignoreGuiInset = (p["IgnoreGuiInset"] as? Boolean) ?: false
            g.guiPosition = (p["Position"] as? UDim2) ?: UDim2.ZERO
            g.guiSize = (p["Size"] as? UDim2) ?: when (className) {
                "BillboardGui" -> UDim2(0f, 160, 0f, 44)
                else -> UDim2(0f, 100, 0f, 100)
            }
            g.anchorPoint = (p["AnchorPoint"] as? Vec2) ?: Vec2.ZERO
            g.backgroundColor = (p["BackgroundColor3"] as? Color3) ?: Color3.WHITE
            g.backgroundTransparency = (p["BackgroundTransparency"] as? Number)?.toFloat()?.coerceIn(0f, 1f)
                ?: if (className == "ImageLabel" || className == "ImageButton") 1f else 0f
            g.borderSizePixel = (p["BorderSizePixel"] as? Number)?.toInt() ?: 1
            g.borderColor = (p["BorderColor3"] as? Color3) ?: GuiData.DEFAULT_BORDER_COLOR
            g.zIndex = (p["ZIndex"] as? Number)?.toInt() ?: 1
            g.clipsDescendants = (p["ClipsDescendants"] as? Boolean) ?: false
            g.layoutOrder = (p["LayoutOrder"] as? Number)?.toInt() ?: 0
            g.labelText = (p["Text"] as? String)
                ?: if (className == "TextLabel" || className == "TextButton") name else ""
            g.placeholderText = (p["PlaceholderText"] as? String) ?: ""
            g.placeholderColor = (p["PlaceholderColor3"] as? Color3) ?: GuiData.DEFAULT_PLACEHOLDER_COLOR
            g.clearTextOnFocus = (p["ClearTextOnFocus"] as? Boolean) ?: true
            g.textEditable = (p["TextEditable"] as? Boolean) ?: true
            g.textColor = (p["TextColor3"] as? Color3) ?: Color3.fromRgb(27, 42, 53)
            g.textSize = (p["TextSize"] as? Number)?.toFloat()?.coerceIn(6f, 96f) ?: 14f
            g.textTransparency = (p["TextTransparency"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0f
            g.textScaled = (p["TextScaled"] as? Boolean) ?: false
            g.textWrapped = (p["TextWrapped"] as? Boolean) ?: false
            g.richText = (p["RichText"] as? Boolean) ?: false
            val ff = p["FontFace"] as? Map<*, *>
            if (ff != null) {
                g.fontFamilyUri = (ff["Family"] as? String)?.trim().orEmpty()
                g.fontWeightValue = (ff["Weight"] as? Number)?.toInt() ?: 400
                val styleVal = ff["Style"]
                g.fontItalic = when (styleVal) {
                    is Number -> styleVal.toInt() != 0
                    is String -> styleVal.equals("Italic", ignoreCase = true)
                    else -> false
                }
            } else {
                g.fontFamilyUri = ""
                g.fontWeightValue = 400
                g.fontItalic = false
            }
            g.fontEnumName = when (val fnt = p["Font"]) {
                is String -> fnt.substringAfterLast('.').trim()
                is Number -> when (fnt.toInt()) {
                    0 -> "Legacy"
                    1 -> "Arial"
                    2 -> "ArialBold"
                    3 -> "SourceSans"
                    4 -> "SourceSansBold"
                    5 -> "SourceSansSemibold"
                    6 -> "SourceSansLight"
                    7 -> "SourceSansItalic"
                    8 -> "Bodoni"
                    9 -> "Garamond"
                    10 -> "Cartoon"
                    11 -> "Code"
                    12 -> "Highway"
                    13 -> "SciFi"
                    14 -> "Arcade"
                    15 -> "Fantasy"
                    16 -> "Antique"
                    17 -> "Gotham"
                    18 -> "GothamSemibold"
                    19 -> "GothamBold"
                    20 -> "GothamBlack"
                    21 -> "GothamMedium"
                    24 -> "Roboto"
                    25 -> "RobotoCondensed"
                    26 -> "RobotoMono"
                    35 -> "FredokaOne"
                    else -> "SourceSans"
                }
                else -> ""
            }
            g.imageUrl = (p["Image"] as? String) ?: (p["ImageContent"] as? String) ?: ""
            g.imageColor = (p["ImageColor3"] as? Color3) ?: Color3.WHITE
            g.imageTransparency = (p["ImageTransparency"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0f
            g.imageScaleType = when (val st = p["ScaleType"]) {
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
            g.sliceCenter = (p["SliceCenter"] as? RbxRect) ?: GuiData.DEFAULT_SLICE_CENTER
            g.sliceScale = (p["SliceScale"] as? Number)?.toFloat()?.coerceIn(0.05f, 10f) ?: 1f
            g.cornerRadius = (p["CornerRadius"] as? UDim) ?: UDim(0f, 8)
            g.strokeThickness = (p["Thickness"] as? Number)?.toFloat()?.coerceIn(0.5f, 12f) ?: 1f
            g.strokeColor = (p["Color"] as? Color3) ?: Color3.BLACK
            g.strokeTransparency = (p["Transparency"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0f
            g.applyStrokeMode = (p["ApplyStrokeMode"]?.toString()) ?: "Contextual"
            g.listPadding = (p["Padding"] as? UDim) ?: UDim.ZERO
            val fillDir = p["FillDirection"]
            g.fillDirectionVertical = when (fillDir) {
                is Int -> fillDir != 0
                is String -> !fillDir.equals("Horizontal", ignoreCase = true)
                else -> true
            }
            g.horizontalAlignment = when (val ha = p["HorizontalAlignment"]) {
                is Int -> ha
                is String -> when {
                    ha.equals("Center", ignoreCase = true) -> 0
                    ha.equals("Right", ignoreCase = true) -> 2
                    else -> 1
                }
                else -> 1
            }
            g.verticalAlignment = when (val va = p["VerticalAlignment"]) {
                is Int -> va
                is String -> when {
                    va.equals("Center", ignoreCase = true) -> 0
                    va.equals("Bottom", ignoreCase = true) -> 2
                    else -> 1
                }
                else -> 1
            }
            g.paddingTop = (p["PaddingTop"] as? UDim) ?: UDim.ZERO
            g.paddingBottom = (p["PaddingBottom"] as? UDim) ?: UDim.ZERO
            g.paddingLeft = (p["PaddingLeft"] as? UDim) ?: UDim.ZERO
            g.paddingRight = (p["PaddingRight"] as? UDim) ?: UDim.ZERO
            g.canvasSize = (p["CanvasSize"] as? UDim2) ?: GuiData.DEFAULT_CANVAS_SIZE
            g.canvasPosition = (p["CanvasPosition"] as? Vec2) ?: Vec2.ZERO
            g.scrollingEnabled = (p["ScrollingEnabled"] as? Boolean) ?: true
            g.scrollBarThickness = (p["ScrollBarThickness"] as? Number)?.toInt() ?: 8
            g.automaticCanvasSize = when (val acs = p["AutomaticCanvasSize"] ?: p["AutomaticSize"]) {
                is Int -> when (acs) { 1 -> "X"; 2 -> "Y"; 3 -> "XY"; else -> "None" }
                is String -> acs.ifBlank { "None" }
                else -> "None"
            }
            g.minSize = (p["MinSize"] as? Vec2) ?: Vec2.ZERO
            g.maxSize = (p["MaxSize"] as? Vec2) ?: GuiData.DEFAULT_MAX_SIZE
            g.flexMode = when (val fm = p["FlexMode"]) {
                is Int -> when (fm) { 1 -> "Fill"; 2 -> "Custom"; 3 -> "Shrink"; else -> "None" }
                is String -> fm.ifBlank { "None" }
                else -> "None"
            }
            g.growRatio = (p["GrowRatio"] as? Number)?.toFloat()?.coerceIn(0f, 20f) ?: 0f
            g.shrinkRatio = (p["ShrinkRatio"] as? Number)?.toFloat()?.coerceIn(0f, 20f) ?: 0f
            g.aspectType = (p["AspectType"]?.toString()) ?: "FitWithinMaxSize"
            g.dominantAxis = (p["DominantAxis"]?.toString()) ?: "Width"
            g.currentCamera = p["CurrentCamera"] as? RbxInstance
            g.cellSize = (p["CellSize"] as? UDim2) ?: GuiData.DEFAULT_GUI_SIZE
            g.cellPadding = (p["CellPadding"] as? UDim2) ?: GuiData.DEFAULT_CELL_PADDING
            g.aspectRatio = (p["AspectRatio"] as? Number)?.toFloat()?.coerceIn(0.05f, 20f) ?: 1f
            g.uiScale = (p["Scale"] as? Number)?.toFloat()?.coerceIn(0.05f, 10f) ?: 1f
            g.gradientColors = when (val col = p["Color"]) {
                is ColorSequence -> col.keypoints
                is Color3 -> listOf(ColorSequenceKeypoint(0f, col), ColorSequenceKeypoint(1f, col))
                else -> emptyList()
            }
            if (className == "UIGradient") {
                g.gradientRotation = (p["Rotation"] as? Number)?.toFloat() ?: 0f
            } else {
                g.guiRotation = (p["Rotation"] as? Number)?.toFloat() ?: 0f
            }
            g.studsOffset = (p["StudsOffset"] as? Vec3)
                ?: (p["StudsOffsetWorldSpace"] as? Vec3)
                ?: Vec3(0f, 2.5f, 0f)
            g.maxDistance = ((p["MaxDistance"] as? Number)?.toFloat() ?: 120f).let {
                if (it <= 0f) 1000f else it
            }
            g.adornee = p["Adornee"] as? RbxInstance
            g.surfaceFace = NormalId.fromAny(p["Face"])
            g.surfaceCanvasSize = (p["CanvasSize"] as? Vec2) ?: GuiData.DEFAULT_SURFACE_CANVAS
            g.groupColor = (p["GroupColor3"] as? Color3) ?: Color3.WHITE
            g.groupTransparency = (p["GroupTransparency"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0f
            g.listWraps = (p["Wraps"] as? Boolean) ?: false
            g.dragEnabled = (p["Enabled"] as? Boolean) ?: true
            g.dragStyle = (p["DragStyle"]?.toString()) ?: "TranslatePlane"
        } else if (props != null) {
            when (className) {
                "Tool" -> {
                    val sa = ensureScriptAnim()
                    sa.gripPos = (props["GripPos"] as? Vec3)
                        ?: (props["Grip"] as? CFrame)?.position
                        ?: Vec3.ZERO
                    sa.toolTip = (props["ToolTip"] as? String) ?: ""
                    sa.canBeDropped = (props["CanBeDropped"] as? Boolean) ?: true
                    sa.requiresHandle = (props["RequiresHandle"] as? Boolean) ?: true
                    (props["TextureId"] as? String)?.takeIf { it.isNotEmpty() }?.let { textureId = it }
                }
                "ProximityPrompt" -> {
                    val sa = ensureScriptAnim()
                    sa.promptEnabled = (props["Enabled"] as? Boolean) ?: true
                    sa.actionText = (props["ActionText"] as? String)?.ifBlank { "Interact" } ?: "Interact"
                    sa.objectText = (props["ObjectText"] as? String) ?: ""
                    sa.holdDuration = (props["HoldDuration"] as? Number)?.toFloat()?.coerceIn(0f, 10f) ?: 0f
                    sa.maxActivationDistance = (props["MaxActivationDistance"] as? Number)?.toFloat()?.coerceIn(2f, 48f) ?: 12f
                    sa.keyboardKeyCode = (props["KeyboardKeyCode"]?.toString()) ?: "E"
                }
                "ClickDetector" -> {
                    clickMaxDistance = (props["MaxActivationDistance"] as? Number)?.toFloat()?.coerceIn(2f, 128f) ?: 32f
                }
                "ParticleEmitter" -> {
                    val ef = ensureEffect()
                    ef.emitterEnabled = (props["Enabled"] as? Boolean) ?: true
                    ef.particleRate = (props["Rate"] as? Number)?.toFloat()?.coerceIn(0f, 120f) ?: 18f
                    ef.particleSpeed = (props["Speed"] as? NumberRange)?.mid()?.coerceIn(0f, 80f)
                        ?: (props["Speed"] as? Number)?.toFloat()?.coerceIn(0f, 80f)
                        ?: 5f
                    ef.particleLifetime = (props["Lifetime"] as? NumberRange)?.mid()?.coerceIn(0.1f, 15f)
                        ?: (props["Lifetime"] as? Number)?.toFloat()?.coerceIn(0.1f, 15f)
                        ?: 1.6f
                    ef.particleSize = (props["Size"] as? NumberSequence)?.firstValue()?.coerceIn(0.1f, 12f)
                        ?: (props["Size"] as? Number)?.toFloat()?.coerceIn(0.1f, 12f)
                        ?: 1f
                    ef.particleColor = (props["Color"] as? ColorSequence)?.firstColor()
                        ?: (props["Color"] as? Color3)
                        ?: Color3.WHITE
                    ef.particleLightEmission = (props["LightEmission"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0.6f
                    ef.particleSpreadDeg = (props["SpreadAngle"] as? Vec2)?.x
                        ?: (props["SpreadAngle"] as? Number)?.toFloat()
                        ?: 24f
                    (props["Texture"] as? String)?.takeIf { it.isNotEmpty() }?.let { textureId = it }
                }
                "ColorCorrectionEffect" -> {
                    val ef = ensureEffect()
                    ef.lightEnabled = (props["Enabled"] as? Boolean) ?: true
                    ef.ccBrightness = (props["Brightness"] as? Number)?.toFloat()?.coerceIn(-1f, 1f) ?: 0f
                    ef.ccContrast = (props["Contrast"] as? Number)?.toFloat()?.coerceIn(-1f, 1f) ?: 0f
                    ef.ccSaturation = (props["Saturation"] as? Number)?.toFloat()?.coerceIn(-1f, 1f) ?: 0f
                    ef.ccTintColor = (props["TintColor"] as? Color3) ?: Color3.WHITE
                }
                "BloomEffect" -> {
                    val ef = ensureEffect()
                    ef.lightEnabled = (props["Enabled"] as? Boolean) ?: true
                    ef.lightBrightness = (props["Intensity"] as? Number)?.toFloat()?.coerceIn(0f, 2f) ?: 0.4f
                }
                "BlurEffect" -> {
                    val ef = ensureEffect()
                    ef.lightEnabled = (props["Enabled"] as? Boolean) ?: true
                    ef.blurSize = (props["Size"] as? Number)?.toFloat()?.coerceIn(0f, 32f) ?: 8f
                }
                "SunRaysEffect" -> {
                    val ef = ensureEffect()
                    ef.lightEnabled = (props["Enabled"] as? Boolean) ?: true
                    ef.sunRaysIntensity = (props["Intensity"] as? Number)?.toFloat()?.coerceIn(0f, 2f) ?: 0.25f
                    ef.sunRaysSpread = (props["Spread"] as? Number)?.toFloat()?.coerceIn(0.05f, 1f) ?: 0.5f
                }
                "Sky" -> {
                    val ef = ensureEffect()
                    ef.skyBk = (props["SkyboxBk"] as? String) ?: ""
                    ef.skyDn = (props["SkyboxDn"] as? String) ?: ""
                    ef.skyFt = (props["SkyboxFt"] as? String) ?: ""
                    ef.skyLf = (props["SkyboxLf"] as? String) ?: ""
                    ef.skyRt = (props["SkyboxRt"] as? String) ?: ""
                    ef.skyUp = (props["SkyboxUp"] as? String) ?: ""
                }
                "Atmosphere" -> {
                    val ef = ensureEffect()
                    ef.atmoDensity = (props["Density"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0.3f
                    ef.atmoOffset = (props["Offset"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0.25f
                    ef.atmoColor = (props["Color"] as? Color3) ?: EffectData.DEFAULT_ATMO_COLOR
                    ef.atmoDecay = (props["Decay"] as? Color3) ?: EffectData.DEFAULT_ATMO_DECAY
                    ef.atmoGlare = (props["Glare"] as? Number)?.toFloat()?.coerceIn(0f, 10f) ?: 0f
                    ef.atmoHaze = (props["Haze"] as? Number)?.toFloat()?.coerceIn(0f, 10f) ?: 0f
                }
                "Clouds" -> {
                    val ef = ensureEffect()
                    ef.cloudsEnabled = (props["Enabled"] as? Boolean) ?: true
                    ef.cloudsCover = (props["Cover"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0.5f
                    ef.cloudsDensity = (props["Density"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0.7f
                    ef.cloudsColor = (props["Color"] as? Color3) ?: Color3.WHITE
                }
                "PointLight", "SpotLight", "SurfaceLight" -> {
                    val ef = ensureEffect()
                    ef.lightEnabled = (props["Enabled"] as? Boolean) ?: true
                    ef.lightColor = (props["Color"] as? Color3) ?: Color3.WHITE
                    ef.lightBrightness = (props["Brightness"] as? Number)?.toFloat() ?: 1f
                    ef.lightRange = (props["Range"] as? Number)?.toFloat() ?: 16f
                    ef.lightAngle = (props["Angle"] as? Number)?.toFloat() ?: 90f
                    ef.lightFace = NormalId.fromAny(props["Face"])
                }
                "Beam" -> {
                    val ef = ensureEffect()
                    ef.emitterEnabled = (props["Enabled"] as? Boolean) ?: true
                    attachment0 = props["Attachment0"] as? RbxInstance
                    attachment1 = props["Attachment1"] as? RbxInstance
                    ef.beamWidth0 = (props["Width0"] as? Number)?.toFloat()?.coerceIn(0.05f, 32f) ?: 1f
                    ef.beamWidth1 = (props["Width1"] as? Number)?.toFloat()?.coerceIn(0.05f, 32f) ?: 1f
                    ef.beamCurveSize0 = (props["CurveSize0"] as? Number)?.toFloat() ?: 0f
                    ef.beamCurveSize1 = (props["CurveSize1"] as? Number)?.toFloat() ?: 0f
                    ef.beamTextureSpeed = (props["TextureSpeed"] as? Number)?.toFloat() ?: 1f
                    ef.particleColor = (props["Color"] as? ColorSequence)?.firstColor()
                        ?: (props["Color"] as? Color3) ?: Color3.WHITE
                    ef.particleLightEmission = (props["LightEmission"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0.6f
                    transparency = (props["Transparency"] as? NumberSequence)?.firstValue()?.coerceIn(0f, 1f)
                        ?: (props["Transparency"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0f
                    (props["Texture"] as? String)?.takeIf { it.isNotEmpty() }?.let { textureId = it }
                }
                "Trail" -> {
                    val ef = ensureEffect()
                    ef.emitterEnabled = (props["Enabled"] as? Boolean) ?: true
                    attachment0 = props["Attachment0"] as? RbxInstance
                    attachment1 = props["Attachment1"] as? RbxInstance
                    ef.particleLifetime = (props["Lifetime"] as? NumberRange)?.mid()?.coerceIn(0.05f, 10f)
                        ?: (props["Lifetime"] as? Number)?.toFloat()?.coerceIn(0.05f, 10f) ?: 1.2f
                    ef.trailMinLength = (props["MinLength"] as? Number)?.toFloat()?.coerceIn(0.05f, 5f) ?: 0.2f
                    ef.particleColor = (props["Color"] as? ColorSequence)?.firstColor()
                        ?: (props["Color"] as? Color3) ?: Color3.WHITE
                    ef.particleLightEmission = (props["LightEmission"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0.5f
                    transparency = (props["Transparency"] as? NumberSequence)?.firstValue()?.coerceIn(0f, 1f)
                        ?: (props["Transparency"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0f
                    (props["Texture"] as? String)?.takeIf { it.isNotEmpty() }?.let { textureId = it }
                }
                "Highlight" -> {
                    val ef = ensureEffect()
                    ef.lightEnabled = (props["Enabled"] as? Boolean) ?: true
                    (props["Adornee"] as? RbxInstance)?.let { adornee = it }
                    ef.highlightFillColor = (props["FillColor"] as? Color3) ?: EffectData.DEFAULT_HIGHLIGHT_FILL
                    ef.highlightOutlineColor = (props["OutlineColor"] as? Color3) ?: Color3.WHITE
                    ef.highlightFillTransparency = (props["FillTransparency"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0.5f
                    ef.highlightOutlineTransparency = (props["OutlineTransparency"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0f
                    val dm = props["DepthMode"]
                    ef.highlightAlwaysOnTop = when (dm) {
                        is Number -> dm.toInt() != 1
                        is String -> !dm.contains("Occluded", ignoreCase = true)
                        else -> true
                    }
                }
                "Attachment", "Bone" -> {
                    cframe = (props["CFrame"] as? CFrame)
                        ?: (props["Position"] as? Vec3)?.let { CFrame.fromTranslation(it.x, it.y, it.z) }
                        ?: CFrame.IDENTITY
                    (props["Transform"] as? CFrame)?.let { motorTransform = it }
                }
                "Camera" -> {
                    cframe = (props["CFrame"] as? CFrame) ?: CFrame.IDENTITY
                    lightAngle = (props["FieldOfView"] as? Number)?.toFloat()?.coerceIn(10f, 120f) ?: 70f
                }
                "WeldConstraint", "Weld", "ManualWeld", "Glue", "Snap", "Motor6D", "Rotate", "HingeConstraint", "RopeConstraint", "SpringConstraint",
                "BallSocketConstraint", "PrismaticConstraint", "CylindricalConstraint",
                "PlaneConstraint", "RigidConstraint", "RodConstraint", "TorsionSpringConstraint",
                "UniversalConstraint", "LineForce", "NoCollisionConstraint",
                "AlignPosition", "AlignOrientation", "LinearVelocity", "BodyVelocity", "BodyForce",
                "BodyGyro", "BodyPosition", "BodyAngularVelocity",
                "VectorForce", "Torque", "AngularVelocity" -> {
                    val c = ensureConstraint()
                    c.constraintEnabled = (props["Enabled"] as? Boolean) ?: true
                    c.part0 = props["Part0"] as? RbxInstance
                    c.part1 = props["Part1"] as? RbxInstance
                    c.attachment0 = props["Attachment0"] as? RbxInstance
                    c.attachment1 = props["Attachment1"] as? RbxInstance
                    c.c0 = (props["C0"] as? CFrame) ?: CFrame.IDENTITY
                    c.c1 = (props["C1"] as? CFrame) ?: CFrame.IDENTITY
                    c.motorTransform = (props["Transform"] as? CFrame) ?: CFrame.IDENTITY
                    c.desiredAngle = (props["DesiredAngle"] as? Number)?.toFloat() ?: 0f
                    c.currentAngle = (props["CurrentAngle"] as? Number)?.toFloat() ?: 0f
                    c.actuatorType = (props["ActuatorType"]?.toString()) ?: "None"
                    c.angularVelocityScalar = (props["AngularVelocity"] as? Number)?.toFloat() ?: 0f
                    c.angularVelocityVec = (props["AngularVelocity"] as? Vec3) ?: Vec3.ZERO
                    c.motorMaxTorque = (props["MotorMaxTorque"] as? Number)?.toFloat()
                        ?: (props["MaxTorque"] as? Number)?.toFloat() ?: 10000f
                    c.ropeLength = (props["Length"] as? Number)?.toFloat()?.coerceAtLeast(0.1f) ?: 10f
                    c.springStiffness = (props["P"] as? Number)?.toFloat()
                        ?: (props["Stiffness"] as? Number)?.toFloat()
                        ?: when (className) {
                            "BodyGyro" -> 3000f
                            "BodyPosition" -> 10000f
                            "BodyAngularVelocity" -> 1250f
                            else -> 180f
                        }
                    c.springDamping = (props["D"] as? Number)?.toFloat()
                        ?: (props["Damping"] as? Number)?.toFloat()
                        ?: when (className) {
                            "BodyGyro" -> 500f
                            "BodyPosition" -> 1250f
                            else -> 14f
                        }
                    c.springFreeLength = (props["FreeLength"] as? Number)?.toFloat()?.coerceAtLeast(0.1f) ?: 6f
                    c.maxForce = if (className == "BodyGyro" || className == "BodyAngularVelocity") {
                        (props["MaxTorque"] as? Vec3)
                            ?: (props["maxTorque"] as? Vec3)
                            ?: (props["MaxTorque"] as? Number)?.toFloat()?.let { Vec3(it, it, it) }
                            ?: if (className == "BodyGyro") Vec3(400000f, 0f, 400000f) else ConstraintData.DEFAULT_MAX_FORCE
                    } else {
                        (props["MaxForce"] as? Vec3)
                            ?: (props["maxForce"] as? Vec3)
                            ?: (props["MaxForce"] as? Number)?.toFloat()?.let { Vec3(it, it, it) }
                            ?: ConstraintData.DEFAULT_MAX_FORCE
                    }
                    c.moverVelocity = (props["VectorVelocity"] as? Vec3)
                        ?: (props["Velocity"] as? Vec3)
                        ?: (props["velocity"] as? Vec3)
                        ?: Vec3.ZERO
                    c.moverForce = (props["Force"] as? Vec3) ?: (props["force"] as? Vec3) ?: Vec3.ZERO
                    c.forceVec = (props["Force"] as? Vec3) ?: Vec3.ZERO
                    c.torqueVec = (props["Torque"] as? Vec3) ?: Vec3.ZERO
                    c.moverTargetPos = (props["Position"] as? Vec3) ?: (props["position"] as? Vec3) ?: Vec3.ZERO
                    c.moverTargetCFrame = (props["CFrame"] as? CFrame) ?: (props["cframe"] as? CFrame) ?: CFrame.IDENTITY
                    c.responsiveness = (props["Responsiveness"] as? Number)?.toFloat()?.coerceIn(1f, 200f) ?: 10f
                    c.limitsEnabled = (props["LimitsEnabled"] as? Boolean) ?: false
                    c.upperAngle = (props["UpperAngle"] as? Number)?.toFloat() ?: 45f
                    c.lowerAngle = (props["LowerAngle"] as? Number)?.toFloat() ?: -45f
                    c.upperLimit = (props["UpperLimit"] as? Number)?.toFloat() ?: 10f
                    c.lowerLimit = (props["LowerLimit"] as? Number)?.toFloat() ?: -10f
                    c.motorMaxAcceleration = (props["MotorMaxAcceleration"] as? Number)?.toFloat() ?: 100f
                    c.targetPosition = (props["TargetPosition"] as? Number)?.toFloat() ?: 0f
                    c.targetAngle = (props["TargetAngle"] as? Number)?.toFloat() ?: 0f
                    c.servoMaxTorque = (props["ServoMaxTorque"] as? Number)?.toFloat() ?: 10000f
                    c.maxVelocity = (props["MaxVelocity"] as? Number)?.toFloat()
                        ?: if (className == "Motor6D" || className == "Rotate") 0.1f else 100f
                    c.maxAngularVelocity = (props["MaxAngularVelocity"] as? Number)?.toFloat() ?: 50f
                    c.relativeTo = (props["RelativeTo"]?.toString()) ?: "Attachment0"
                    c.applyAtCenterOfMass = (props["ApplyAtCenterOfMass"] as? Boolean) ?: true
                    c.alignOneAttachment = (props["Mode"]?.toString()?.equals("TwoAttachment", ignoreCase = true) != true) &&
                        (props["Mode"] != 1)
                    c.rigidityEnabled = (props["RigidityEnabled"] as? Boolean) ?: false
                    c.velocityConstraintMode = (props["VelocityConstraintMode"]?.toString()) ?: "Vector"
                    c.lineDirection = (props["LineDirection"] as? Vec3) ?: ConstraintData.UNIT_X
                    c.planeTangent = (props["PrimaryTangentAxis"] as? Vec3) ?: ConstraintData.UNIT_X
                    c.planeBinormal = (props["SecondaryTangentAxis"] as? Vec3) ?: ConstraintData.UNIT_Z
                    c.lineForceMagnitude = (props["Magnitude"] as? Number)?.toFloat() ?: 0f
                    c.inverseSquareLaw = (props["InverseSquareLaw"] as? Boolean) ?: false
                    c.restAngle = (props["RestAngle"] as? Number)?.toFloat() ?: 0f
                    c.torsionStiffness = (props["Stiffness"] as? Number)?.toFloat() ?: 100f
                    c.torsionDamping = (props["Damping"] as? Number)?.toFloat() ?: 10f
                }
                "Explosion" -> {
                    moverTargetPos = (props["Position"] as? Vec3) ?: Vec3.ZERO
                    lightRange = (props["BlastRadius"] as? Number)?.toFloat()?.coerceAtLeast(0f) ?: 4f
                    motorMaxTorque = (props["BlastPressure"] as? Number)?.toFloat() ?: 500000f
                    guiVisible = (props["Visible"] as? Boolean) ?: true
                }
                "Smoke" -> {
                    val ef = ensureEffect()
                    ef.emitterEnabled = (props["Enabled"] as? Boolean) ?: true
                    ef.particleColor = (props["Color"] as? Color3) ?: Color3.WHITE
                    ef.particleSize = (props["Size"] as? Number)?.toFloat()?.coerceIn(0.1f, 100f) ?: 1f
                }
                "IKControl" -> {
                    val c = ensureConstraint()
                    c.constraintEnabled = (props["Enabled"] as? Boolean) ?: true
                    c.ikType = (props["Type"]?.toString()) ?: "Transform"
                    c.ikEndEffector = props["EndEffector"] as? RbxInstance
                    c.ikChainRoot = props["ChainRoot"] as? RbxInstance
                    c.ikTarget = props["Target"] as? RbxInstance
                    c.ikPole = props["Pole"] as? RbxInstance
                    c.ikWeight = (props["Weight"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 1f
                }
                "WrapLayer", "WrapTarget" -> {
                    val c = ensureConstraint()
                    c.wrapOrder = (props["Order"] as? Number)?.toInt() ?: 1
                    c.wrapPuffiness = (props["Puffiness"] as? Number)?.toFloat()?.coerceIn(0.5f, 3f) ?: 1f
                }
                "Animation" -> {
                    (props["AnimationId"] as? String)?.takeIf { it.isNotEmpty() }?.let { animationId = it }
                }
                "KeyframeSequence" -> {
                    val sa = ensureScriptAnim()
                    sa.animLoop = (props["Loop"] as? Boolean) ?: true
                    sa.animPriority = (props["Priority"] as? Number)?.toInt() ?: 2
                }
                "Keyframe" -> {
                    (props["Time"] as? Number)?.toFloat()?.coerceAtLeast(0f)?.let { if (it != 0f) keyframeTime = it }
                }
                "Pose" -> {
                    cframe = (props["CFrame"] as? CFrame) ?: CFrame.IDENTITY
                    val w = (props["Weight"] as? Number)?.toFloat()?.coerceIn(0f, 10f) ?: 1f
                    val es = EasingStyle.fromAny(props["EasingStyle"])
                    val ed = EasingDirection.fromAny(props["EasingDirection"])
                    if (w != 1f || es != EasingStyle.Linear || ed != EasingDirection.Out) {
                        val sa = ensureScriptAnim()
                        sa.poseWeight = w
                        sa.poseEasingStyle = es
                        sa.poseEasingDirection = ed
                    }
                }
                "NumberPose" -> {
                    valueData = (props["Value"] as? Number)?.toFloat() ?: 0f
                }
                "KeyframeMarker" -> {
                    (props["Value"] as? String)?.takeIf { it.isNotEmpty() }?.let { markerValue = it }
                }
                "DepthOfFieldEffect" -> {
                    val ef = ensureEffect()
                    ef.lightEnabled = (props["Enabled"] as? Boolean) ?: true
                    ef.dofFocusDistance = (props["FocusDistance"] as? Number)?.toFloat()?.coerceAtLeast(1f) ?: 24f
                    ef.dofInFocusRadius = (props["InFocusRadius"] as? Number)?.toFloat()?.coerceAtLeast(1f) ?: 16f
                    ef.dofFarIntensity = (props["FarIntensity"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0.25f
                    ef.dofNearIntensity = (props["NearIntensity"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0.1f
                }
                "Sound", "AudioPlayer", "AudioDeviceInput" -> {
                    val au = ensureAudio()
                    au.soundId = (props["SoundId"] as? String)
                        ?: (props["AssetId"] as? String)
                        ?: (props["AudioContent"] as? String)
                        ?: ""
                    au.soundVolume = (props["Volume"] as? Number)?.toFloat()?.coerceIn(0f, 4f) ?: 0.5f
                    au.soundLooped = (props["Looped"] as? Boolean) ?: (props["Looping"] as? Boolean) ?: false
                    au.soundPlaying = (props["Playing"] as? Boolean) ?: (props["IsPlaying"] as? Boolean) ?: false
                    au.soundPlaybackSpeed = (props["PlaybackSpeed"] as? Number)?.toFloat()?.coerceIn(0.25f, 4f) ?: 1f
                    au.rollOffMaxDistance = (props["RollOffMaxDistance"] as? Number)?.toFloat()?.coerceAtLeast(5f) ?: 120f
                    au.soundGroup = props["SoundGroup"] as? RbxInstance
                }
                "SoundGroup" -> {
                    soundVolume = (props["Volume"] as? Number)?.toFloat()?.coerceIn(0f, 4f) ?: 1f
                }
                "EqualizerSoundEffect", "AudioEqualizer" -> {
                    lightEnabled = (props["Enabled"] as? Boolean) ?: true
                    val au = ensureAudio()
                    au.eqLowGain = (props["LowGain"] as? Number)?.toFloat()?.coerceIn(-30f, 12f) ?: 0f
                    au.eqMidGain = (props["MidGain"] as? Number)?.toFloat()?.coerceIn(-30f, 12f) ?: 0f
                    au.eqHighGain = (props["HighGain"] as? Number)?.toFloat()?.coerceIn(-30f, 12f) ?: 0f
                }
                "ReverbSoundEffect", "AudioReverb" -> {
                    lightEnabled = (props["Enabled"] as? Boolean) ?: true
                    val au = ensureAudio()
                    au.reverbWetLevel = (props["WetLevel"] as? Number)?.toFloat()?.coerceIn(-80f, 0f) ?: -6f
                    au.reverbDecayTime = (props["DecayTime"] as? Number)?.toFloat()?.coerceIn(0.1f, 8f) ?: 1.2f
                }
                "CompressorSoundEffect", "AudioCompressor" -> {
                    lightEnabled = (props["Enabled"] as? Boolean) ?: true
                    val au = ensureAudio()
                    au.compressorThreshold = (props["Threshold"] as? Number)?.toFloat()?.coerceIn(-60f, 0f) ?: -18f
                    au.compressorRatio = (props["Ratio"] as? Number)?.toFloat()?.coerceIn(1f, 20f) ?: 3f
                }
                "DistortionSoundEffect", "AudioDistortion" -> {
                    lightEnabled = (props["Enabled"] as? Boolean) ?: true
                    distortionLevel = (props["Level"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0.5f
                }
                "EchoSoundEffect", "AudioEcho" -> {
                    lightEnabled = (props["Enabled"] as? Boolean) ?: true
                    val au = ensureAudio()
                    au.echoDelay = (props["Delay"] as? Number)?.toFloat()?.coerceIn(0.01f, 5f) ?: 0.5f
                    au.echoFeedback = (props["Feedback"] as? Number)?.toFloat()?.coerceIn(0f, 0.95f) ?: 0.4f
                    au.echoDryLevel = (props["DryLevel"] as? Number)?.toFloat()?.coerceIn(-80f, 10f) ?: 0f
                    au.echoWetLevel = (props["WetLevel"] as? Number)?.toFloat()?.coerceIn(-80f, 10f) ?: -6f
                }
                "TremoloSoundEffect" -> {
                    lightEnabled = (props["Enabled"] as? Boolean) ?: true
                    val au = ensureAudio()
                    au.tremoloFrequency = (props["Frequency"] as? Number)?.toFloat()?.coerceIn(0.1f, 20f) ?: 5f
                    au.tremoloDepth = (props["Depth"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0.5f
                }
                "PitchShiftSoundEffect", "AudioPitchShifter" -> {
                    lightEnabled = (props["Enabled"] as? Boolean) ?: true
                    pitchShiftOctave = (props["Octave"] as? Number)?.toFloat()?.coerceIn(0.5f, 2f) ?: 1f
                }
                "Wire" -> {
                    val au = ensureAudio()
                    au.audioWireSource = props["SourceInstance"] as? RbxInstance
                    au.audioWireTarget = props["TargetInstance"] as? RbxInstance
                }
                "Script", "LocalScript", "ModuleScript" -> {
                    val sa = ensureScriptAnim()
                    sa.scriptSource = (props["Source"] as? String) ?: ""
                    sa.scriptBytecode = (props["Bytecode"] as? ByteArray)
                        ?: (props["ScriptBytecode"] as? ByteArray)
                    sa.scriptDisabled = (props["Disabled"] as? Boolean) ?: false
                    sa.runContext = when (val rc = props["RunContext"]) {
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
                    val pp = props["PrimaryPart"] as? RbxInstance
                    val wp = props["WorldPivot"] as? CFrame
                    if (pp != null || wp != null) {
                        val sa = ensureScriptAnim()
                        sa.primaryPart = pp
                        sa.worldPivot = wp
                    }
                }
                "SpecialMesh", "CylinderMesh", "BlockMesh" -> {
                    val mt = ensureMeshTex()
                    mt.meshType = (props["MeshType"] as? String) ?: (props["MeshType"]?.toString() ?: "")
                    mt.meshScale = (props["Scale"] as? Vec3) ?: Vec3.ONE
                    mt.meshId = (props["MeshId"] as? String) ?: ""
                    mt.textureId = (props["TextureId"] as? String) ?: ""
                }
                "Decal", "Texture" -> {
                    val mt = ensureMeshTex()
                    mt.textureId = (props["Texture"] as? String)
                        ?: (props["ColorMapContent"] as? String)
                        ?: (props["TextureContent"] as? String)
                        ?: ""
                    transparency = (props["Transparency"] as? Number)?.toFloat()?.coerceIn(0f, 1f) ?: 0f
                    mt.isTiledTexture = (className == "Texture")
                    mt.studsPerTileU = (props["StudsPerTileU"] as? Number)?.toFloat()?.coerceAtLeast(0.05f) ?: 2f
                    mt.studsPerTileV = (props["StudsPerTileV"] as? Number)?.toFloat()?.coerceAtLeast(0.05f) ?: 2f
                    mt.offsetStudsU = (props["OffsetStudsU"] as? Number)?.toFloat() ?: 0f
                    mt.offsetStudsV = (props["OffsetStudsV"] as? Number)?.toFloat() ?: 0f
                    mt.decalFace = NormalId.fromAny(props["Face"])
                }
                "SurfaceAppearance" -> {
                    val mt = ensureMeshTex()
                    mt.textureId = (props["ColorMap"] as? String) ?: (props["ColorMapContent"] as? String) ?: ""
                    mt.normalMapId = (props["NormalMap"] as? String) ?: (props["NormalMapContent"] as? String) ?: ""
                    mt.roughnessMapId = (props["RoughnessMap"] as? String) ?: (props["RoughnessMapContent"] as? String) ?: ""
                    mt.metalnessMapId = (props["MetalnessMap"] as? String) ?: (props["MetalnessMapContent"] as? String) ?: ""
                }
                "Shirt" -> {
                    (props["ShirtTemplate"] as? String)?.takeIf { it.isNotEmpty() }?.let { textureId = it }
                }
                "Pants" -> {
                    (props["PantsTemplate"] as? String)?.takeIf { it.isNotEmpty() }?.let { textureId = it }
                }
                "ShirtGraphic" -> {
                    (props["Graphic"] as? String)?.takeIf { it.isNotEmpty() }?.let { textureId = it }
                }
                "CharacterMesh" -> {
                    val mt = ensureMeshTex()
                    mt.characterMeshBodyPart = when (val bp = props["BodyPart"]) {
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
                    val mid = props["MeshId"]
                    mt.meshId = when (mid) {
                        is Number -> if (mid.toLong() > 0L) "rbxassetid://${mid.toLong()}" else ""
                        is String -> mid
                        else -> ""
                    }
                    val otid = props["OverlayTextureId"] ?: props["BaseTextureId"]
                    mt.textureId = when (otid) {
                        is Number -> if (otid.toLong() > 0L) "rbxassetid://${otid.toLong()}" else ""
                        is String -> otid
                        else -> ""
                    }
                }
                "BodyColors" -> {
                    fun pickColor(c3Key: String, bcKey: String): Color3? {
                        (props[c3Key] as? Color3)?.let { return it }
                        return when (val bc = props[bcKey]) {
                            is Int -> BrickColors.colorFromId(bc)
                            is Number -> BrickColors.colorFromId(bc.toInt())
                            is String -> BrickColors.colorFromName(bc)
                            else -> null
                        }
                    }
                    val mt = ensureMeshTex()
                    mt.headColor3 = pickColor("HeadColor3", "HeadColor")
                    mt.torsoColor3 = pickColor("TorsoColor3", "TorsoColor")
                    mt.leftArmColor3 = pickColor("LeftArmColor3", "LeftArmColor")
                    mt.rightArmColor3 = pickColor("RightArmColor3", "RightArmColor")
                    mt.leftLegColor3 = pickColor("LeftLegColor3", "LeftLegColor")
                    mt.rightLegColor3 = pickColor("RightLegColor3", "RightLegColor")
                }
                "Accessory", "Hat" -> {
                    attachmentPoint = (props["AttachmentPoint"] as? CFrame) ?: run {
                        val pos = (props["AttachmentPos"] as? Vec3) ?: Vec3.ZERO
                        val fwd = (props["AttachmentForward"] as? Vec3)
                        val up = (props["AttachmentUp"] as? Vec3)
                        val right = (props["AttachmentRight"] as? Vec3)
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
                    val hu = ensureHumanoid()
                    hu.humanoidMaxHealth = ((props["MaxHealth"] as? Number)?.toFloat() ?: 100f).coerceAtLeast(1f)
                    hu.humanoidHealth = ((props["Health"] as? Number)?.toFloat() ?: hu.humanoidMaxHealth).coerceIn(0f, hu.humanoidMaxHealth)
                    hu.humanoidWalkSpeed = (props["WalkSpeed"] as? Number)?.toFloat() ?: 16f
                    hu.humanoidJumpPower = (props["JumpPower"] as? Number)?.toFloat() ?: 50f
                    hu.humanoidJumpHeight = (props["JumpHeight"] as? Number)?.toFloat() ?: 7.2f
                    hu.humanoidUseJumpPower = (props["UseJumpPower"] as? Boolean) ?: true
                    hu.humanoidRigType = when (val rt = props["RigType"]) {
                        is AvatarRigType -> rt
                        is Number -> if (rt.toInt() == 1) AvatarRigType.R15 else AvatarRigType.R6
                        is String -> if (rt.contains("15", ignoreCase = true)) AvatarRigType.R15 else AvatarRigType.R6
                        else -> AvatarRigType.R6
                    }
                    hu.humanoidHipHeight = (props["HipHeight"] as? Number)?.toFloat()
                        ?: if (hu.humanoidRigType == AvatarRigType.R15) 2.0f else 0f
                    hu.humanoidAutoRotate = (props["AutoRotate"] as? Boolean) ?: true
                    hu.humanoidPlatformStand = (props["PlatformStand"] as? Boolean) ?: false
                    hu.humanoidSit = (props["Sit"] as? Boolean) ?: false
                    hu.humanoidSeatPart = props["SeatPart"] as? RbxInstance
                }
                "IntValue", "NumberValue", "StringValue", "BoolValue",
                "ObjectValue", "Color3Value", "Vector3Value", "CFrameValue",
                "BrickColorValue", "Int64Value", "RayValue" -> {
                    props["Value"]?.let { valueData = it }
                }
            }
        }
        if (pruneConsumed && _properties != null && _properties!!.isNotEmpty()) {
            val map = _properties!!
            if (isBasePart) {
                for (k in CONSUMED_BASE_PART_PROPS) {
                    map.remove(k)
                }
            } else {
                map.remove("Name")
                map.remove("Tags")
                map.remove("AttributesSerialize")
            }
            if (map.isEmpty()) {
                _properties = null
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
                    0x12 -> {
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
                            buf.float
                            kps.add(ColorSequenceKeypoint(t, Color3(r, g, b)))
                        }
                        ColorSequence(kps)
                    }
                    0x1A -> if (buf.remaining() >= 16) {
                        RbxRect(Vec2(buf.float, buf.float), Vec2(buf.float, buf.float))
                    } else return
                    0x1B -> {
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
                setAttributeValue(attrName, parsedVal)
            }
        }
    }

    companion object {
        private val DEFAULT_PART_SIZE = Vec3(4f, 1.2f, 2f)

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
