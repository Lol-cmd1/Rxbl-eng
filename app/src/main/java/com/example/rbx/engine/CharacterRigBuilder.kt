package com.example.rbx.engine

import com.example.rbx.model.AvatarRigType
import com.example.rbx.model.BrickColors
import com.example.rbx.model.CFrame
import com.example.rbx.model.Color3
import com.example.rbx.model.NormalId
import com.example.rbx.model.PartShape
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxMaterial
import com.example.rbx.model.RbxPlace
import com.example.rbx.model.Vec3
import kotlin.math.abs

/**
 * Holds references to a real Roblox R6/R15 character Model rig and its parts/joints/appearance state.
 */
class CharacterRigHandle(
    val model: RbxInstance,
    val rigType: AvatarRigType,
    val rootPart: RbxInstance,
    val torsoPart: RbxInstance,
    val headPart: RbxInstance,
    val humanoid: RbxInstance,
    val animator: RbxInstance,
    val isCustomStarterCharacter: Boolean = false
) {
    val partsByName = HashMap<String, RbxInstance>(24)
    val motorsByName = HashMap<String, RbxInstance>(24)
    val motorsOrdered = ArrayList<RbxInstance>(24)
    val attachmentsByName = HashMap<String, Pair<RbxInstance, RbxInstance>>(24) // attName -> (hostPart, attachment)
    val rigPartIds = HashSet<String>(32)

    var shirtTextureUrl: String = ""
    var pantsTextureUrl: String = ""
    var shirtGraphicUrl: String = ""
    var currentScale: Float = 1f
    var baseHipHeight: Float = if (rigType == AvatarRigType.R15) 2.0f else 0f

    fun rebuildIndices() {
        partsByName.clear()
        motorsByName.clear()
        motorsOrdered.clear()
        attachmentsByName.clear()
        rigPartIds.clear()

        for (desc in model.getDescendants()) {
            if (desc.isBasePart) {
                rigPartIds.add(desc.id)
                partsByName.putIfAbsent(desc.name, desc)
            } else if (desc.className == "Motor6D") {
                motorsByName.putIfAbsent(desc.name, desc)
                desc.part1?.name?.let { p1Name -> motorsByName.putIfAbsent(p1Name, desc) }
                motorsOrdered.add(desc)
            } else if (desc.className == "Attachment") {
                val host = desc.parent
                if (host != null && host.isBasePart) {
                    // Prefer body-part attachments over Accessory Handle attachments
                    val isAccessoryHandle = host.parent?.let { it.className == "Accessory" || it.className == "Hat" } == true
                    if (!isAccessoryHandle) {
                        attachmentsByName.putIfAbsent(desc.name, host to desc)
                    }
                }
            }
        }
        sortMotorsTopologically()
    }

    private fun sortMotorsTopologically() {
        if (motorsOrdered.size <= 1) return
        val result = ArrayList<RbxInstance>(motorsOrdered.size)
        val visited = HashSet<String>(motorsOrdered.size)
        val readyParts = HashSet<String>(partsByName.size + 4)
        readyParts.add(rootPart.id)

        var progressed = true
        while (progressed && result.size < motorsOrdered.size) {
            progressed = false
            for (m in motorsOrdered) {
                if (m.id in visited) continue
                val p0 = m.part0
                val p1 = m.part1
                if (p0 != null && p0.id in readyParts) {
                    result.add(m)
                    visited.add(m.id)
                    if (p1 != null) readyParts.add(p1.id)
                    progressed = true
                }
            }
        }
        for (m in motorsOrdered) {
            if (m.id !in visited) result.add(m)
        }
        motorsOrdered.clear()
        motorsOrdered.addAll(result)
    }
}

object CharacterRigBuilder {

    private var idSeq = 1
    private fun nextId(prefix: String): String = "${prefix}_${idSeq++}"

    fun buildOrCloneRig(
        place: RbxPlace,
        rigType: AvatarRigType,
        playerName: String,
        rootCf: CFrame,
        existingModel: RbxInstance? = null,
        existingHumanoid: RbxInstance? = null,
        existingAnimator: RbxInstance? = null,
        contentResolver: RbxContentResolver? = null
    ): CharacterRigHandle {
        val starterChar = place.starterCharacter
        if (starterChar != null) {
            val cloned = starterChar.deepClone("_SC_${idSeq++}")
            cloned.name = playerName
            val model = if (existingModel != null) {
                existingModel.name = playerName
                existingModel.clearChildren()
                for (c in cloned.children.toList()) existingModel.addChild(c)
                existingModel.primaryPart = cloned.primaryPart
                existingModel.modelScale = cloned.modelScale
                existingModel
            } else {
                cloned
            }
            return normalizeExistingModelAsRig(
                place = place,
                model = model,
                requestedRigType = rigType,
                rootCf = rootCf,
                reuseHumanoid = existingHumanoid,
                reuseAnimator = existingAnimator,
                isStarterChar = true
            )
        }

        val model = existingModel ?: RbxInstance(nextId("CHAR_MODEL"), "Model", playerName)
        model.name = playerName
        model.clearChildren()
        model.modelScale = 1f

        val rig = if (rigType == AvatarRigType.R15) {
            buildR15Rig(model, rootCf, existingHumanoid, existingAnimator)
        } else {
            buildR6Rig(model, rootCf, existingHumanoid, existingAnimator)
        }

        // Inherit StarterPlayer appearance & scripts
        place.starterPlayer?.let { sp ->
            for (c in sp.children) {
                when (c.className) {
                    "BodyColors", "Shirt", "Pants", "ShirtGraphic", "Accessory", "Hat", "CharacterMesh", "HumanoidDescription" -> {
                        if (c.className == "BodyColors") {
                            rig.model.findFirstChildOfClass("BodyColors")?.let { rig.model.children.remove(it) }
                        }
                        rig.model.addChild(c.deepClone("_SP_${idSeq++}"))
                    }
                    "StarterCharacterScripts" -> {
                        for (sc in c.children) {
                            rig.model.addChild(sc.deepClone("_CS_${idSeq++}"))
                        }
                    }
                }
            }
        }

        rig.rebuildIndices()
        applyAppearanceToRig(rig)
        applyOptionalContentAssets(rig, contentResolver)
        solveRigMotorHierarchy(rig, rootCf, dt = 0f, autoStepDesiredAngles = false)
        return rig
    }

    private fun applyOptionalContentAssets(rig: CharacterRigHandle, resolver: RbxContentResolver?) {
        if (rig.isCustomStarterCharacter || resolver == null || !resolver.hasContent()) return

        // Attach default face decal if present in imported content
        val faceDecal = rig.headPart.findFirstChild("face")?.takeIf { it.className == "Decal" }
        if (faceDecal != null && faceDecal.textureId.isBlank()) {
            val hasFace = runCatching { resolver.open("textures/face.png")?.use { true } ?: false }.getOrDefault(false)
            if (hasFace) {
                faceDecal.textureId = "rbxasset://textures/face.png"
                rig.headPart.invalidateVisualCache()
            }
        }

        // Attach optional avatar limb .mesh files when present in content/avatar/
        val meshPaths = resolver.listPaths("avatar", ".mesh")
        if (meshPaths.isEmpty()) return
        DiagLog.info("AvatarContent", "Detected ${meshPaths.size} avatar meshes: ${meshPaths.take(6).joinToString()}")
        val byStem = HashMap<String, String>(meshPaths.size)
        for (p in meshPaths) {
            val stem = p.substringAfterLast('/').substringBeforeLast('.').lowercase().replace("_", "").replace(" ", "")
            byStem.putIfAbsent(stem, p)
        }
        for ((partName, part) in rig.partsByName) {
            if (part === rig.rootPart || part.name == "HumanoidRootPart") continue
            if (part.findFirstChildOfClass("SpecialMesh") != null) continue
            val stem = partName.lowercase().replace(" ", "")
            val matchedPath = byStem[stem] ?: byStem["${stem}v2"] ?: continue
            val sm = RbxInstance(nextId("AVMESH"), "SpecialMesh", "Mesh").apply {
                meshId = "rbxasset://$matchedPath"
            }
            part.addChild(sm)
            part.invalidateVisualCache()
        }
    }

    private fun normalizeExistingModelAsRig(
        place: RbxPlace,
        model: RbxInstance,
        requestedRigType: AvatarRigType,
        rootCf: CFrame,
        reuseHumanoid: RbxInstance?,
        reuseAnimator: RbxInstance?,
        isStarterChar: Boolean
    ): CharacterRigHandle {
        val detectedRig = if (model.findFirstChild("UpperTorso", true) != null ||
            model.findFirstChild("LeftUpperArm", true) != null
        ) AvatarRigType.R15 else requestedRigType

        val hrp = model.findFirstChild("HumanoidRootPart")
            ?: model.primaryPart
            ?: model.findFirstChild("Torso")
            ?: model.findFirstChild("UpperTorso")
            ?: makePart("HumanoidRootPart", Vec3(2f, 2f, 1f), Color3.MEDIUM_STONE_GREY, transparency = 1f, canCollide = false)
                .also { model.addChild(it) }
        hrp.anchored = false
        hrp.canCollide = false
        model.primaryPart = hrp

        val torso = model.findFirstChild("Torso")
            ?: model.findFirstChild("UpperTorso")
            ?: hrp
        val head = model.findFirstChild("Head")
            ?: makePart("Head", Vec3(1.25f, 1.15f, 1.25f), BrickColors.colorFromId(24), canCollide = false)
                .also { model.addChild(it) }

        val existingHum = model.findFirstChildOfClass("Humanoid")
        val hum = if (reuseHumanoid != null) {
            if (existingHum != null && existingHum !== reuseHumanoid) {
                reuseHumanoid.humanoidHealth = existingHum.humanoidHealth
                reuseHumanoid.humanoidMaxHealth = existingHum.humanoidMaxHealth
                reuseHumanoid.humanoidWalkSpeed = existingHum.humanoidWalkSpeed
                reuseHumanoid.humanoidJumpPower = existingHum.humanoidJumpPower
                reuseHumanoid.humanoidJumpHeight = existingHum.humanoidJumpHeight
                reuseHumanoid.humanoidHipHeight = existingHum.humanoidHipHeight
                reuseHumanoid.humanoidAutoRotate = existingHum.humanoidAutoRotate
                reuseHumanoid.humanoidRigType = detectedRig
                existingHum.children.toList().forEach { reuseHumanoid.addChild(it) }
                model.children.remove(existingHum)
            }
            if (reuseHumanoid.parent !== model) model.addChild(reuseHumanoid)
            reuseHumanoid
        } else {
            existingHum ?: RbxInstance(nextId("CHAR_HUM"), "Humanoid", "Humanoid").also {
                it.humanoidRigType = detectedRig
                it.humanoidHipHeight = if (detectedRig == AvatarRigType.R15) 2.0f else 0f
                model.addChild(it)
            }
        }
        val anim = reuseAnimator ?: hum.findFirstChildOfClass("Animator")
            ?: RbxInstance(nextId("CHAR_ANIM"), "Animator", "Animator").also { hum.addChild(it) }
        if (anim.parent !== hum) hum.addChild(anim)

        // Ensure StarterCharacterScripts also get cloned
        place.starterPlayer?.findFirstChild("StarterCharacterScripts")?.children?.forEach { sc ->
            if (model.findFirstChild(sc.name) == null) {
                model.addChild(sc.deepClone("_CS_${idSeq++}"))
            }
        }

        // Standardize joints/unanchored state
        for (d in model.getDescendants()) {
            if (d.isBasePart) d.anchored = false
        }
        ensureAttachment(head, "HatAttachment", CFrame.fromTranslation(0f, 0.58f, 0f))
        ensureAttachment(head, "HairAttachment", CFrame.fromTranslation(0f, 0.58f, 0f))
        ensureAttachment(head, "FaceFrontAttachment", CFrame.fromTranslation(0f, 0f, -0.58f))
        ensureAttachment(head, "FaceCenterAttachment", CFrame.IDENTITY)

        val handle = CharacterRigHandle(
            model = model,
            rigType = detectedRig,
            rootPart = hrp,
            torsoPart = torso,
            headPart = head,
            humanoid = hum,
            animator = anim,
            isCustomStarterCharacter = isStarterChar
        )
        handle.baseHipHeight = hum.humanoidHipHeight
        handle.rebuildIndices()
        applyAppearanceToRig(handle)
        solveRigMotorHierarchy(handle, rootCf, dt = 0f, autoStepDesiredAngles = false)
        return handle
    }

    private fun buildR6Rig(
        model: RbxInstance,
        rootCf: CFrame,
        reuseHumanoid: RbxInstance?,
        reuseAnimator: RbxInstance?
    ): CharacterRigHandle {
        val skinColor = BrickColors.colorFromId(24)
        val torsoColor = BrickColors.colorFromId(23)
        val legColor = BrickColors.colorFromId(119)

        val hrp = makePart("HumanoidRootPart", Vec3(2f, 2f, 1f), torsoColor, transparency = 1f, canCollide = false)
        val torso = makePart("Torso", Vec3(2f, 2f, 1f), torsoColor, canCollide = true)
        val head = makePart("Head", Vec3(1.25f, 1.15f, 1.25f), skinColor, canCollide = false)
        val leftArm = makePart("Left Arm", Vec3(0.95f, 2f, 0.95f), skinColor, canCollide = false)
        val rightArm = makePart("Right Arm", Vec3(0.95f, 2f, 0.95f), skinColor, canCollide = false)
        val leftLeg = makePart("Left Leg", Vec3(0.95f, 2f, 0.95f), legColor, canCollide = false)
        val rightLeg = makePart("Right Leg", Vec3(0.95f, 2f, 0.95f), legColor, canCollide = false)

        // Default face Decal
        val face = RbxInstance(nextId("FACE"), "Decal", "face").apply {
            decalFace = NormalId.Front
        }
        head.addChild(face)

        // Standard R6 Attachments
        ensureAttachment(hrp, "RootAttachment", CFrame.IDENTITY)
        ensureAttachment(head, "HatAttachment", CFrame.fromTranslation(0f, 0.58f, 0f))
        ensureAttachment(head, "HairAttachment", CFrame.fromTranslation(0f, 0.58f, 0f))
        ensureAttachment(head, "FaceFrontAttachment", CFrame.fromTranslation(0f, 0f, -0.60f))
        ensureAttachment(head, "FaceCenterAttachment", CFrame.IDENTITY)
        ensureAttachment(torso, "NeckAttachment", CFrame.fromTranslation(0f, 1f, 0f))
        ensureAttachment(torso, "BodyFrontAttachment", CFrame.fromTranslation(0f, 0f, -0.5f))
        ensureAttachment(torso, "BodyBackAttachment", CFrame.fromTranslation(0f, 0f, 0.5f))
        ensureAttachment(torso, "LeftCollarAttachment", CFrame.fromTranslation(-1f, 0.5f, 0f))
        ensureAttachment(torso, "RightCollarAttachment", CFrame.fromTranslation(1f, 0.5f, 0f))
        ensureAttachment(torso, "WaistFrontAttachment", CFrame.fromTranslation(0f, -1f, -0.5f))
        ensureAttachment(torso, "WaistBackAttachment", CFrame.fromTranslation(0f, -1f, 0.5f))
        ensureAttachment(torso, "WaistCenterAttachment", CFrame.fromTranslation(0f, -1f, 0f))
        ensureAttachment(leftArm, "LeftShoulderAttachment", CFrame.fromTranslation(0f, 1f, 0f))
        ensureAttachment(leftArm, "LeftGripAttachment", CFrame.fromTranslation(0f, -1f, 0f))
        ensureAttachment(rightArm, "RightShoulderAttachment", CFrame.fromTranslation(0f, 1f, 0f))
        ensureAttachment(rightArm, "RightGripAttachment", CFrame.fromTranslation(0f, -1f, 0f))
        ensureAttachment(leftLeg, "LeftFootAttachment", CFrame.fromTranslation(0f, -1f, 0f))
        ensureAttachment(rightLeg, "RightFootAttachment", CFrame.fromTranslation(0f, -1f, 0f))

        // Standard R6 Motor6D Joints (C0/C1 at exact pivot points matching character axes)
        makeMotor6D("RootJoint", hrp, hrp, torso, CFrame.IDENTITY, CFrame.IDENTITY)
        makeMotor6D("Neck", torso, torso, head, CFrame.fromTranslation(0f, 1f, 0f), CFrame.fromTranslation(0f, -0.575f, 0f))
        makeMotor6D("Left Shoulder", torso, torso, leftArm, CFrame.fromTranslation(-1f, 0.85f, 0f), CFrame.fromTranslation(0.5f, 0.85f, 0f))
        makeMotor6D("Right Shoulder", torso, torso, rightArm, CFrame.fromTranslation(1f, 0.85f, 0f), CFrame.fromTranslation(-0.5f, 0.85f, 0f))
        makeMotor6D("Left Hip", torso, torso, leftLeg, CFrame.fromTranslation(-0.5f, -1f, 0f), CFrame.fromTranslation(0f, 1f, 0f))
        makeMotor6D("Right Hip", torso, torso, rightLeg, CFrame.fromTranslation(0.5f, -1f, 0f), CFrame.fromTranslation(0f, 1f, 0f))

        model.addChild(hrp)
        model.addChild(torso)
        model.addChild(head)
        model.addChild(leftArm)
        model.addChild(rightArm)
        model.addChild(leftLeg)
        model.addChild(rightLeg)
        model.primaryPart = hrp

        val bc = RbxInstance(nextId("BC"), "BodyColors", "Body Colors").apply {
            headColor3 = skinColor
            torsoColor3 = torsoColor
            leftArmColor3 = skinColor
            rightArmColor3 = skinColor
            leftLegColor3 = legColor
            rightLegColor3 = legColor
        }
        model.addChild(bc)

        val hum = (reuseHumanoid ?: RbxInstance(nextId("CHAR_HUM"), "Humanoid", "Humanoid")).apply {
            humanoidRigType = AvatarRigType.R6
            humanoidHipHeight = 0f
        }
        val anim = (reuseAnimator ?: RbxInstance(nextId("CHAR_ANIM"), "Animator", "Animator"))
        if (anim.parent !== hum) hum.addChild(anim)
        model.addChild(hum)

        hrp.cframe = rootCf
        val handle = CharacterRigHandle(
            model = model,
            rigType = AvatarRigType.R6,
            rootPart = hrp,
            torsoPart = torso,
            headPart = head,
            humanoid = hum,
            animator = anim
        )
        handle.baseHipHeight = 0f
        return handle
    }

    private fun buildR15Rig(
        model: RbxInstance,
        rootCf: CFrame,
        reuseHumanoid: RbxInstance?,
        reuseAnimator: RbxInstance?
    ): CharacterRigHandle {
        val skinColor = BrickColors.colorFromId(24)
        val torsoColor = BrickColors.colorFromId(23)
        val legColor = BrickColors.colorFromId(119)

        val hrp = makePart("HumanoidRootPart", Vec3(2f, 2f, 1f), torsoColor, transparency = 1f, canCollide = false)
        val lowerTorso = makePart("LowerTorso", Vec3(1.92f, 0.66f, 0.98f), torsoColor, canCollide = true)
        val upperTorso = makePart("UpperTorso", Vec3(1.96f, 1.32f, 1.02f), torsoColor, canCollide = true)
        val head = makePart("Head", Vec3(1.22f, 1.16f, 1.22f), skinColor, canCollide = false)

        val leftUpperArm = makePart("LeftUpperArm", Vec3(0.88f, 0.86f, 0.88f), skinColor, canCollide = false)
        val leftLowerArm = makePart("LeftLowerArm", Vec3(0.84f, 0.74f, 0.84f), skinColor, canCollide = false)
        val leftHand = makePart("LeftHand", Vec3(0.82f, 0.34f, 0.82f), skinColor, canCollide = false)

        val rightUpperArm = makePart("RightUpperArm", Vec3(0.88f, 0.86f, 0.88f), skinColor, canCollide = false)
        val rightLowerArm = makePart("RightLowerArm", Vec3(0.84f, 0.74f, 0.84f), skinColor, canCollide = false)
        val rightHand = makePart("RightHand", Vec3(0.82f, 0.34f, 0.82f), skinColor, canCollide = false)

        val leftUpperLeg = makePart("LeftUpperLeg", Vec3(0.92f, 0.92f, 0.92f), legColor, canCollide = false)
        val leftLowerLeg = makePart("LeftLowerLeg", Vec3(0.88f, 0.86f, 0.88f), legColor, canCollide = false)
        val leftFoot = makePart("LeftFoot", Vec3(0.88f, 0.28f, 0.94f), legColor, canCollide = false)

        val rightUpperLeg = makePart("RightUpperLeg", Vec3(0.92f, 0.92f, 0.92f), legColor, canCollide = false)
        val rightLowerLeg = makePart("RightLowerLeg", Vec3(0.88f, 0.86f, 0.88f), legColor, canCollide = false)
        val rightFoot = makePart("RightFoot", Vec3(0.88f, 0.28f, 0.94f), legColor, canCollide = false)

        val face = RbxInstance(nextId("FACE"), "Decal", "face").apply {
            decalFace = NormalId.Front
        }
        head.addChild(face)

        // R15 Attachments
        ensureAttachment(hrp, "RootAttachment", CFrame.IDENTITY)
        ensureAttachment(head, "HatAttachment", CFrame.fromTranslation(0f, 0.58f, 0f))
        ensureAttachment(head, "HairAttachment", CFrame.fromTranslation(0f, 0.58f, 0f))
        ensureAttachment(head, "FaceFrontAttachment", CFrame.fromTranslation(0f, 0f, -0.58f))
        ensureAttachment(head, "FaceCenterAttachment", CFrame.IDENTITY)
        ensureAttachment(upperTorso, "NeckAttachment", CFrame.fromTranslation(0f, 0.68f, 0f))
        ensureAttachment(upperTorso, "BodyFrontAttachment", CFrame.fromTranslation(0f, 0f, -0.5f))
        ensureAttachment(upperTorso, "BodyBackAttachment", CFrame.fromTranslation(0f, 0f, 0.5f))
        ensureAttachment(upperTorso, "LeftCollarAttachment", CFrame.fromTranslation(-0.98f, 0.52f, 0f))
        ensureAttachment(upperTorso, "RightCollarAttachment", CFrame.fromTranslation(0.98f, 0.52f, 0f))
        ensureAttachment(lowerTorso, "WaistFrontAttachment", CFrame.fromTranslation(0f, 0f, -0.5f))
        ensureAttachment(lowerTorso, "WaistBackAttachment", CFrame.fromTranslation(0f, 0f, 0.5f))
        ensureAttachment(lowerTorso, "WaistCenterAttachment", CFrame.IDENTITY)
        ensureAttachment(leftUpperArm, "LeftShoulderAttachment", CFrame.fromTranslation(0f, 0.43f, 0f))
        ensureAttachment(rightUpperArm, "RightShoulderAttachment", CFrame.fromTranslation(0f, 0.43f, 0f))
        ensureAttachment(leftHand, "LeftGripAttachment", CFrame.fromTranslation(0f, -0.15f, 0f))
        ensureAttachment(rightHand, "RightGripAttachment", CFrame.fromTranslation(0f, -0.15f, 0f))
        ensureAttachment(leftFoot, "LeftFootAttachment", CFrame.fromTranslation(0f, -0.14f, 0f))
        ensureAttachment(rightFoot, "RightFootAttachment", CFrame.fromTranslation(0f, -0.14f, 0f))

        // R15 Motor6D hierarchy
        makeMotor6D("Root", lowerTorso, hrp, lowerTorso, CFrame.fromTranslation(0f, -0.62f, 0f), CFrame.IDENTITY)
        makeMotor6D("Waist", upperTorso, lowerTorso, upperTorso, CFrame.fromTranslation(0f, 0.33f, 0f), CFrame.fromTranslation(0f, -0.63f, 0f))
        makeMotor6D("Neck", head, upperTorso, head, CFrame.fromTranslation(0f, 0.68f, 0f), CFrame.fromTranslation(0f, -0.60f, 0f))

        makeMotor6D("LeftShoulder", leftUpperArm, upperTorso, leftUpperArm, CFrame.fromTranslation(-1.46f, 0.52f, 0f), CFrame.fromTranslation(0f, 0.42f, 0f))
        makeMotor6D("LeftElbow", leftLowerArm, leftUpperArm, leftLowerArm, CFrame.fromTranslation(0f, -0.42f, 0f), CFrame.fromTranslation(0f, 0.36f, 0f))
        makeMotor6D("LeftWrist", leftHand, leftLowerArm, leftHand, CFrame.fromTranslation(0f, -0.36f, 0f), CFrame.fromTranslation(0f, 0.16f, 0f))

        makeMotor6D("RightShoulder", rightUpperArm, upperTorso, rightUpperArm, CFrame.fromTranslation(1.46f, 0.52f, 0f), CFrame.fromTranslation(0f, 0.42f, 0f))
        makeMotor6D("RightElbow", rightLowerArm, rightUpperArm, rightLowerArm, CFrame.fromTranslation(0f, -0.42f, 0f), CFrame.fromTranslation(0f, 0.36f, 0f))
        makeMotor6D("RightWrist", rightHand, rightLowerArm, rightHand, CFrame.fromTranslation(0f, -0.36f, 0f), CFrame.fromTranslation(0f, 0.16f, 0f))

        makeMotor6D("LeftHip", leftUpperLeg, lowerTorso, leftUpperLeg, CFrame.fromTranslation(-0.50f, -0.36f, 0f), CFrame.fromTranslation(0f, 0.45f, 0f))
        makeMotor6D("LeftKnee", leftLowerLeg, leftUpperLeg, leftLowerLeg, CFrame.fromTranslation(0f, -0.45f, 0f), CFrame.fromTranslation(0f, 0.42f, 0f))
        makeMotor6D("LeftAnkle", leftFoot, leftLowerLeg, leftFoot, CFrame.fromTranslation(0f, -0.36f, 0f), CFrame.fromTranslation(0f, 0.14f, 0f))

        makeMotor6D("RightHip", rightUpperLeg, lowerTorso, rightUpperLeg, CFrame.fromTranslation(0.50f, -0.36f, 0f), CFrame.fromTranslation(0f, 0.45f, 0f))
        makeMotor6D("RightKnee", rightLowerLeg, rightUpperLeg, rightLowerLeg, CFrame.fromTranslation(0f, -0.45f, 0f), CFrame.fromTranslation(0f, 0.42f, 0f))
        makeMotor6D("RightAnkle", rightFoot, rightLowerLeg, rightFoot, CFrame.fromTranslation(0f, -0.36f, 0f), CFrame.fromTranslation(0f, 0.14f, 0f))

        listOf(
            hrp, lowerTorso, upperTorso, head,
            leftUpperArm, leftLowerArm, leftHand,
            rightUpperArm, rightLowerArm, rightHand,
            leftUpperLeg, leftLowerLeg, leftFoot,
            rightUpperLeg, rightLowerLeg, rightFoot
        ).forEach { model.addChild(it) }
        model.primaryPart = hrp

        val bc = RbxInstance(nextId("BC"), "BodyColors", "Body Colors").apply {
            headColor3 = skinColor
            torsoColor3 = torsoColor
            leftArmColor3 = skinColor
            rightArmColor3 = skinColor
            leftLegColor3 = legColor
            rightLegColor3 = legColor
        }
        model.addChild(bc)

        val hum = (reuseHumanoid ?: RbxInstance(nextId("CHAR_HUM"), "Humanoid", "Humanoid")).apply {
            humanoidRigType = AvatarRigType.R15
            humanoidHipHeight = 2.0f
        }
        val anim = (reuseAnimator ?: RbxInstance(nextId("CHAR_ANIM"), "Animator", "Animator"))
        if (anim.parent !== hum) hum.addChild(anim)
        model.addChild(hum)

        hrp.cframe = rootCf
        val handle = CharacterRigHandle(
            model = model,
            rigType = AvatarRigType.R15,
            rootPart = hrp,
            torsoPart = upperTorso,
            headPart = head,
            humanoid = hum,
            animator = anim
        )
        handle.baseHipHeight = 2.0f
        return handle
    }

    private fun makePart(
        name: String,
        size: Vec3,
        color: Color3,
        transparency: Float = 0f,
        canCollide: Boolean = false
    ): RbxInstance = RbxInstance(nextId("PART"), "Part", name).apply {
        isBasePart = true
        this.size = size
        this.cachedBoundingRadius = size.length() * 0.5f
        this.color = color
        this.material = RbxMaterial.SmoothPlastic
        this.shape = PartShape.Block
        this.transparency = transparency
        this.anchored = false
        this.canCollide = canCollide
    }

    private fun ensureAttachment(part: RbxInstance, name: String, localCf: CFrame): RbxInstance {
        part.findFirstChild(name)?.takeIf { it.className == "Attachment" }?.let { return it }
        return RbxInstance(nextId("ATT"), "Attachment", name).apply {
            cframe = localCf
            part.addChild(this)
        }
    }

    private fun makeMotor6D(
        name: String,
        parent: RbxInstance,
        part0: RbxInstance,
        part1: RbxInstance,
        c0: CFrame,
        c1: CFrame
    ): RbxInstance = RbxInstance(nextId("M6D"), "Motor6D", name).apply {
        this.part0 = part0
        this.part1 = part1
        this.c0 = c0
        this.c1 = c1
        this.maxVelocity = 0.1f
        parent.addChild(this)
    }

    fun applyAppearanceToRig(rig: CharacterRigHandle) {
        val model = rig.model
        val bc = model.findFirstChildOfClass("BodyColors")
        if (bc != null) {
            val hc = bc.headColor3 ?: (bc.properties["HeadColor3"] as? Color3)
            val tc = bc.torsoColor3 ?: (bc.properties["TorsoColor3"] as? Color3)
            val lac = bc.leftArmColor3 ?: (bc.properties["LeftArmColor3"] as? Color3)
            val rac = bc.rightArmColor3 ?: (bc.properties["RightArmColor3"] as? Color3)
            val llc = bc.leftLegColor3 ?: (bc.properties["LeftLegColor3"] as? Color3)
            val rlc = bc.rightLegColor3 ?: (bc.properties["RightLegColor3"] as? Color3)

            hc?.let { c -> rig.partsByName["Head"]?.color = c }
            tc?.let { c ->
                for (n in arrayOf("Torso", "UpperTorso", "LowerTorso")) rig.partsByName[n]?.color = c
            }
            lac?.let { c ->
                for (n in arrayOf("Left Arm", "LeftUpperArm", "LeftLowerArm", "LeftHand")) rig.partsByName[n]?.color = c
            }
            rac?.let { c ->
                for (n in arrayOf("Right Arm", "RightUpperArm", "RightLowerArm", "RightHand")) rig.partsByName[n]?.color = c
            }
            llc?.let { c ->
                for (n in arrayOf("Left Leg", "LeftUpperLeg", "LeftLowerLeg", "LeftFoot")) rig.partsByName[n]?.color = c
            }
            rlc?.let { c ->
                for (n in arrayOf("Right Leg", "RightUpperLeg", "RightLowerLeg", "RightFoot")) rig.partsByName[n]?.color = c
            }
        }

        val shirt = model.findFirstChildOfClass("Shirt")?.textureId?.takeIf { it.isNotBlank() } ?: ""
        val pants = model.findFirstChildOfClass("Pants")?.textureId?.takeIf { it.isNotBlank() } ?: ""
        val graphic = model.findFirstChildOfClass("ShirtGraphic")?.textureId?.takeIf { it.isNotBlank() } ?: ""
        rig.shirtTextureUrl = shirt
        rig.pantsTextureUrl = pants
        rig.shirtGraphicUrl = graphic

        val torsoTex = shirt.ifBlank { graphic }
        if (torsoTex.isNotBlank() || !rig.isCustomStarterCharacter) {
            for (n in arrayOf("Torso", "UpperTorso")) {
                rig.partsByName[n]?.let { p -> p.textureId = torsoTex; p.invalidateVisualCache() }
            }
        }
        if (shirt.isNotBlank() || !rig.isCustomStarterCharacter) {
            for (n in arrayOf("Left Arm", "Right Arm", "LeftUpperArm", "LeftLowerArm", "RightUpperArm", "RightLowerArm")) {
                rig.partsByName[n]?.let { p -> p.textureId = shirt; p.invalidateVisualCache() }
            }
        }
        if (pants.isNotBlank() || !rig.isCustomStarterCharacter) {
            for (n in arrayOf("LowerTorso", "Left Leg", "Right Leg", "LeftUpperLeg", "LeftLowerLeg", "RightUpperLeg", "RightLowerLeg")) {
                rig.partsByName[n]?.let { p -> p.textureId = pants; p.invalidateVisualCache() }
            }
        }

        // CharacterMesh overrides
        for (cm in model.children) {
            if (cm.className != "CharacterMesh") continue
            val targets = when (cm.characterMeshBodyPart.lowercase()) {
                "head" -> listOf("Head")
                "torso" -> listOf("Torso", "UpperTorso")
                "leftarm" -> listOf("Left Arm", "LeftUpperArm")
                "rightarm" -> listOf("Right Arm", "RightUpperArm")
                "leftleg" -> listOf("Left Leg", "LeftUpperLeg")
                "rightleg" -> listOf("Right Leg", "RightUpperLeg")
                else -> emptyList()
            }
            for (tn in targets) {
                rig.partsByName[tn]?.let { p ->
                    if (cm.meshId.isNotBlank()) p.meshId = cm.meshId
                    if (cm.textureId.isNotBlank()) p.textureId = cm.textureId
                    p.invalidateVisualCache()
                }
            }
        }

        // Position Accessories
        for (c in model.children) {
            if (c.className == "Accessory" || c.className == "Hat") {
                positionAccessoryHandle(rig, c)
            }
        }
    }

    fun addAccessory(rig: CharacterRigHandle, accessory: RbxInstance) {
        if (accessory.parent !== rig.model) {
            rig.model.addChild(accessory)
        }
        val handle = accessory.findFirstChild("Handle")?.takeIf { it.isBasePart }
        if (handle != null) {
            handle.anchored = false
            handle.canCollide = false
            rig.rigPartIds.add(handle.id)
        }
        positionAccessoryHandle(rig, accessory)
    }

    fun positionAccessoryHandle(rig: CharacterRigHandle, accessory: RbxInstance) {
        val handle = accessory.findFirstChild("Handle")?.takeIf { it.isBasePart } ?: return
        handle.anchored = false
        handle.canCollide = false
        rig.rigPartIds.add(handle.id)

        // Find matching Attachment between Accessory.Handle and character body parts
        var matchedBodyPart: RbxInstance? = null
        var matchedBodyAtt: RbxInstance? = null
        var matchedHandleAtt: RbxInstance? = null
        for (child in handle.children) {
            if (child.className == "Attachment") {
                val match = rig.attachmentsByName[child.name]
                if (match != null) {
                    matchedBodyPart = match.first
                    matchedBodyAtt = match.second
                    matchedHandleAtt = child
                    break
                }
            }
        }

        if (matchedBodyPart != null && matchedBodyAtt != null && matchedHandleAtt != null) {
            handle.cframe = matchedBodyPart.cframe * matchedBodyAtt.cframe * matchedHandleAtt.cframe.inverse()
            ensureAccessoryWeld(handle, matchedBodyPart, matchedHandleAtt.cframe, matchedBodyAtt.cframe)
        } else {
            val headCf = rig.headPart.cframe
            handle.cframe = headCf * CFrame.fromTranslation(0f, 0.58f, 0f) * accessory.attachmentPoint.inverse()
            ensureAccessoryWeld(handle, rig.headPart, accessory.attachmentPoint, CFrame.fromTranslation(0f, 0.58f, 0f))
        }
    }

    private fun ensureAccessoryWeld(handle: RbxInstance, bodyPart: RbxInstance, c0: CFrame, c1: CFrame) {
        val weld = handle.findFirstChild("AccessoryWeld")?.takeIf { it.className == "Weld" }
            ?: RbxInstance(nextId("ACW"), "Weld", "AccessoryWeld").also { handle.addChild(it) }
        weld.part0 = handle
        weld.part1 = bodyPart
        weld.c0 = c0
        weld.c1 = c1
    }

    fun applyHumanoidDescription(rig: CharacterRigHandle, desc: RbxInstance) {
        val model = rig.model
        val props = desc.properties
        val bc = model.findFirstChildOfClass("BodyColors") ?: RbxInstance(nextId("BC"), "BodyColors", "Body Colors").also {
            model.addChild(it)
        }
        (props["HeadColor"] as? Color3)?.let { bc.headColor3 = it }
        (props["TorsoColor"] as? Color3)?.let { bc.torsoColor3 = it }
        (props["LeftArmColor"] as? Color3)?.let { bc.leftArmColor3 = it }
        (props["RightArmColor"] as? Color3)?.let { bc.rightArmColor3 = it }
        (props["LeftLegColor"] as? Color3)?.let { bc.leftLegColor3 = it }
        (props["RightLegColor"] as? Color3)?.let { bc.rightLegColor3 = it }

        // BodyPartDescription children (used inside AvatarEditor / Hm...rbxl)
        for (child in desc.children) {
            if (child.className == "BodyPartDescription") {
                val bpName = child.properties["BodyPart"]?.toString()?.lowercase() ?: child.name.lowercase()
                val col = child.properties["Color"] as? Color3
                if (col != null) {
                    when {
                        "head" in bpName -> bc.headColor3 = col
                        "torso" in bpName -> bc.torsoColor3 = col
                        "leftarm" in bpName -> bc.leftArmColor3 = col
                        "rightarm" in bpName -> bc.rightArmColor3 = col
                        "leftleg" in bpName -> bc.leftLegColor3 = col
                        "rightleg" in bpName -> bc.rightLegColor3 = col
                    }
                }
            } else if (child.className == "AccessoryDescription") {
                val aid = (child.properties["AssetId"] as? Number)?.toLong() ?: 0L
                if (aid > 0L) {
                    val accName = child.name.ifBlank { "Accessory_$aid" }
                    if (model.findFirstChild(accName) == null) {
                        val acc = RbxInstance(nextId("ACC"), "Accessory", accName)
                        val h = makePart("Handle", Vec3(1.1f, 0.7f, 1.1f), Color3.fromRgb(220, 220, 225))
                        h.meshId = "rbxassetid://$aid"
                        ensureAttachment(h, "HatAttachment", CFrame.IDENTITY)
                        acc.addChild(h)
                        addAccessory(rig, acc)
                    }
                }
            }
        }

        fun toAssetUrl(v: Any?): String = when (v) {
            is Number -> if (v.toLong() > 0L) "rbxassetid://${v.toLong()}" else ""
            is String -> v.trim().let { s ->
                if (s.isBlank() || s == "0") "" else if (s.all { it.isDigit() }) "rbxassetid://$s" else s
            }
            else -> ""
        }

        val shirtUrl = toAssetUrl(props["Shirt"])
        if (shirtUrl.isNotBlank()) {
            val s = model.findFirstChildOfClass("Shirt") ?: RbxInstance(nextId("SHIRT"), "Shirt", "Shirt").also { model.addChild(it) }
            s.textureId = shirtUrl
        }
        val pantsUrl = toAssetUrl(props["Pants"])
        if (pantsUrl.isNotBlank()) {
            val p = model.findFirstChildOfClass("Pants") ?: RbxInstance(nextId("PANTS"), "Pants", "Pants").also { model.addChild(it) }
            p.textureId = pantsUrl
        }
        val graphicUrl = toAssetUrl(props["GraphicTShirt"])
        if (graphicUrl.isNotBlank()) {
            val g = model.findFirstChildOfClass("ShirtGraphic") ?: RbxInstance(nextId("SG"), "ShirtGraphic", "Shirt Graphic").also { model.addChild(it) }
            g.textureId = graphicUrl
        }
        val faceUrl = toAssetUrl(props["Face"])
        if (faceUrl.isNotBlank()) {
            val faceDecal = rig.headPart.findFirstChild("face")?.takeIf { it.className == "Decal" }
                ?: RbxInstance(nextId("FACE"), "Decal", "face").also {
                    it.decalFace = NormalId.Front
                    rig.headPart.addChild(it)
                }
            faceDecal.textureId = faceUrl
            rig.headPart.invalidateVisualCache()
        }

        val hScale = (props["HeightScale"] as? Number)?.toFloat() ?: 1f
        val wScale = (props["WidthScale"] as? Number)?.toFloat() ?: 1f
        val dScale = (props["DepthScale"] as? Number)?.toFloat() ?: 1f
        val avgScale = ((hScale + wScale + dScale) / 3f).coerceIn(0.25f, 10f)
        if (abs(avgScale - rig.currentScale) > 0.01f) {
            scaleRig(rig, avgScale)
        }

        // Preserve description copy inside Humanoid
        val existingDesc = rig.humanoid.findFirstChildOfClass("HumanoidDescription")
        if (existingDesc !== desc) {
            existingDesc?.let { rig.humanoid.children.remove(it) }
            rig.humanoid.addChild(desc.deepClone("_HD_${idSeq++}"))
        }
        applyAppearanceToRig(rig)
    }

    fun scaleRig(rig: CharacterRigHandle, targetScale: Float) {
        val safeTarget = targetScale.coerceIn(0.1f, 20f)
        val prev = rig.currentScale.coerceAtLeast(0.05f)
        val ratio = safeTarget / prev
        if (abs(ratio - 1f) < 1e-4f) return

        scaleModelSubtree(rig.model, ratio, rig.rootPart.cframe.position)
        rig.currentScale = safeTarget
        rig.model.modelScale = safeTarget
        rig.humanoid.humanoidScale = safeTarget
        rig.humanoid.humanoidHipHeight = rig.baseHipHeight * safeTarget
        solveRigMotorHierarchy(rig, rig.rootPart.cframe, dt = 0f, autoStepDesiredAngles = false)
    }

    fun scaleModelSubtree(model: RbxInstance, ratio: Float, pivotPos: Vec3) {
        if (abs(ratio - 1f) < 1e-4f) return
        for (d in model.getDescendants()) {
            when {
                d.isBasePart -> {
                    d.size = d.size * ratio
                    d.cachedBoundingRadius = d.size.length() * 0.5f
                    val rel = d.cframe.position - pivotPos
                    d.cframe = d.cframe.copy(position = pivotPos + rel * ratio)
                }
                d.className == "Motor6D" || d.className == "Weld" -> {
                    d.c0 = d.c0.copy(position = d.c0.position * ratio)
                    d.c1 = d.c1.copy(position = d.c1.position * ratio)
                }
                d.className == "Attachment" -> {
                    d.cframe = d.cframe.copy(position = d.cframe.position * ratio)
                }
            }
        }
    }

    /**
     * Evaluates Motor6D forward kinematics in topological joint order from rootPart, then updates
     * attached Accessory Handle CFrames and equipped Tool Handle CFrame.
     */
    fun solveRigMotorHierarchy(
        rig: CharacterRigHandle,
        rootCf: CFrame,
        dt: Float = 0f,
        autoStepDesiredAngles: Boolean = true,
        proceduralPoses: Map<String, CFrame>? = null,
        animationOverrides: Map<String, CFrame>? = null,
        ikOverrides: Map<String, CFrame>? = null,
        equippedTool: RbxInstance? = null
    ) {
        rig.rootPart.cframe = rootCf
        val scale = rig.currentScale.coerceAtLeast(0.1f)

        for (motor in rig.motorsOrdered) {
            if (!motor.constraintEnabled) continue
            val p0 = motor.part0 ?: continue
            val p1 = motor.part1 ?: continue

            val p1Name = p1.name
            val mName = motor.name

            // Optional Motor6D DesiredAngle -> CurrentAngle stepping (when not overridden by Animation/IK)
            val hasDesiredMotion = abs(motor.desiredAngle) > 1e-4f || abs(motor.currentAngle) > 1e-4f
            val override = resolvePoseOverride(mName, p1Name, ikOverrides)
                ?: resolvePoseOverride(mName, p1Name, animationOverrides)
                ?: if (!hasDesiredMotion) resolvePoseOverride(mName, p1Name, proceduralPoses) else null

            if (override != null) {
                val scaledPos = if (override.position != Vec3.ZERO && scale != 1f) {
                    override.position * scale
                } else override.position
                motor.motorTransform = override.copy(position = scaledPos)
            } else if (autoStepDesiredAngles && dt > 0f && abs(motor.desiredAngle - motor.currentAngle) > 1e-4f) {
                val step = (motor.maxVelocity.coerceAtLeast(0.01f) * 60f * dt)
                val diff = motor.desiredAngle - motor.currentAngle
                motor.currentAngle = if (abs(diff) <= step) motor.desiredAngle else motor.currentAngle + kotlin.math.sign(diff) * step
                motor.motorTransform = CFrame.fromAnglesXYZ(motor.currentAngle, 0f, 0f)
            }

            p1.cframe = p0.cframe * motor.c0 * motor.motorTransform * motor.c1.inverse()
            p1.velocity = p0.velocity
        }

        // Update attached Accessory Handles
        for (c in rig.model.children) {
            if (c.className == "Accessory" || c.className == "Hat") {
                positionAccessoryHandle(rig, c)
            }
        }

        // Position equipped Tool Handle onto Right Arm / RightHand via RightGripAttachment
        val tool = equippedTool
        val toolHandle = tool?.findFirstChild("Handle")?.takeIf { it.isBasePart }
        if (tool != null && toolHandle != null) {
            val handMatch = rig.attachmentsByName["RightGripAttachment"]
            val handCf = if (handMatch != null) {
                handMatch.first.cframe * handMatch.second.cframe
            } else {
                val rArm = rig.partsByName["RightHand"] ?: rig.partsByName["Right Arm"] ?: rig.torsoPart
                rArm.cframe * CFrame.fromTranslation(0f, -0.85f * scale, 0f)
            }
            toolHandle.cframe = handCf *
                CFrame.fromTranslation(-tool.gripPos.x, -tool.gripPos.y - 0.1f, -0.75f - tool.gripPos.z) *
                CFrame.fromAnglesXYZ(-0.35f, 0f, 0f)
        }
    }

    /**
     * Evaluates Motor6D hierarchy for any non-player NPC Model containing a Humanoid & Motor6Ds.
     */
    fun solveNpcModelMotors(model: RbxInstance, dt: Float) {
        val motors = model.getDescendants().filter { it.className == "Motor6D" && it.constraintEnabled }
        if (motors.isEmpty()) return
        val rootPart = model.findFirstChild("HumanoidRootPart") ?: model.primaryPart
        val ready = HashSet<String>(motors.size + 2)
        if (rootPart != null) {
            ready.add(rootPart.id)
        } else {
            // Roots are any part0 that is never a part1
            val p1Ids = motors.mapNotNull { it.part1?.id }.toHashSet()
            motors.mapNotNull { it.part0 }.filter { it.id !in p1Ids }.forEach { ready.add(it.id) }
        }
        val visited = HashSet<String>(motors.size)
        var progressed = true
        while (progressed && visited.size < motors.size) {
            progressed = false
            for (m in motors) {
                if (m.id in visited) continue
                val p0 = m.part0 ?: continue
                val p1 = m.part1 ?: continue
                if (p0.id in ready) {
                    if (dt > 0f && abs(m.desiredAngle - m.currentAngle) > 1e-4f) {
                        val step = (m.maxVelocity.coerceAtLeast(0.01f) * 60f * dt)
                        val diff = m.desiredAngle - m.currentAngle
                        m.currentAngle = if (abs(diff) <= step) m.desiredAngle else m.currentAngle + kotlin.math.sign(diff) * step
                        m.motorTransform = CFrame.fromAnglesXYZ(m.currentAngle, 0f, 0f)
                    }
                    if (!p1.anchored) {
                        p1.cframe = p0.cframe * m.c0 * m.motorTransform * m.c1.inverse()
                        p1.velocity = p0.velocity
                    }
                    ready.add(p1.id)
                    visited.add(m.id)
                    progressed = true
                }
            }
        }
    }

    private fun resolvePoseOverride(motorName: String, part1Name: String, map: Map<String, CFrame>?): CFrame? {
        if (map.isNullOrEmpty()) return null
        map[part1Name]?.let { return it }
        map[motorName]?.let { return it }
        val compact = part1Name.replace(" ", "")
        if (compact != part1Name) map[compact]?.let { return it }
        // R6 <-> R15 cross-mapping fallback
        val alias = when (part1Name) {
            "UpperTorso" -> "Torso"
            "LowerTorso" -> "Root"
            "LeftUpperArm" -> "Left Arm"
            "RightUpperArm" -> "Right Arm"
            "LeftUpperLeg" -> "Left Leg"
            "RightUpperLeg" -> "Right Leg"
            else -> null
        }
        if (alias != null) map[alias]?.let { return it }
        return null
    }
}
