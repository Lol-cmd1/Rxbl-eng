package com.example.rbx.engine

import com.example.rbx.model.CFrame
import com.example.rbx.model.EasingDirection
import com.example.rbx.model.EasingStyle
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxPlace
import com.example.rbx.model.Vec3
import com.example.rbx.parser.DecodedMesh
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.IdentityHashMap
import kotlin.math.abs

data class AnimationPoseSample(
    val cframe: CFrame,
    val weight: Float = 1f,
    val easingStyle: EasingStyle = EasingStyle.Linear,
    val easingDirection: EasingDirection = EasingDirection.Out
)

data class AnimationKeyframeSample(
    val time: Float,
    val name: String,
    val poses: Map<String, AnimationPoseSample>,
    val markers: List<Pair<String, String>> = emptyList()
)

data class AnimationClip(
    val name: String,
    val looped: Boolean = true,
    val priority: Int = 2,
    val length: Float = 1f,
    val keyframes: List<AnimationKeyframeSample>
)

class AnimationTrackState(
    val id: String,
    val clip: AnimationClip,
    val animatorNode: RbxInstance,
    val animationInstance: RbxInstance? = null,
    val isAvatarAnimator: Boolean = false
) {
    var isPlaying: Boolean = false
    var looped: Boolean = clip.looped
    var priority: Int = clip.priority
    var speed: Float = 1f
    var weight: Float = 1f
    var targetWeight: Float = 1f
    var fadeRemaining: Float = 0f
    var fadeTotal: Float = 0f
    var stopping: Boolean = false
    var timePosition: Float = 0f
    val length: Float get() = clip.length

    val stoppedListeners = mutableListOf<() -> Unit>()
    val didLoopListeners = mutableListOf<() -> Unit>()
    val keyframeReachedListeners = mutableListOf<(String) -> Unit>()
    val markerReachedListeners = mutableMapOf<String, MutableList<(String) -> Unit>>()

    fun play(fadeTime: Float = 0.1f, targetW: Float = 1f, playSpeed: Float = 1f) {
        stopping = false
        speed = playSpeed
        targetWeight = targetW.coerceIn(0f, 10f)
        if (fadeTime <= 0.001f) {
            weight = targetWeight
            fadeRemaining = 0f
            fadeTotal = 0f
        } else {
            if (!isPlaying) weight = 0f
            fadeRemaining = fadeTime
            fadeTotal = fadeTime
        }
        if (!isPlaying) {
            timePosition = if (playSpeed < 0f) length else 0f
        }
        isPlaying = true
    }

    fun stop(fadeTime: Float = 0.1f) {
        if (!isPlaying) return
        if (fadeTime <= 0.001f) {
            isPlaying = false
            stopping = false
            weight = 0f
            fadeRemaining = 0f
            stoppedListeners.toList().forEach { it() }
        } else {
            stopping = true
            targetWeight = 0f
            fadeRemaining = fadeTime
            fadeTotal = fadeTime
        }
    }

    fun adjustSpeed(newSpeed: Float) {
        speed = newSpeed
    }

    fun adjustWeight(newWeight: Float, fadeTime: Float = 0.1f) {
        targetWeight = newWeight.coerceIn(0f, 10f)
        if (fadeTime <= 0.001f) {
            weight = targetWeight
            fadeRemaining = 0f
            fadeTotal = 0f
        } else {
            fadeRemaining = fadeTime
            fadeTotal = fadeTime
        }
    }
}

/**
 * Roblox-compatible Animator & AnimationTrack engine supporting:
 * - KeyframeSequence / Keyframe / Pose / KeyframeMarker sampling & easing
 * - Multi-track priority/weight blending
 * - Avatar joint pose overrides (R6 & R15) AND workspace Model Motor6D.Transform updates
 */
class AnimationEngine {
    private val tracksByAnimator = IdentityHashMap<RbxInstance, MutableList<AnimationTrackState>>()
    private val allTracks = mutableListOf<AnimationTrackState>()
    private var nextTrackId = 1

    var activeAvatarPoseOverrides: Map<String, CFrame> = emptyMap()
        private set

    fun resolveAnimatorKey(animatorOrHumanoid: RbxInstance): RbxInstance {
        return if (animatorOrHumanoid.className == "Animator") {
            animatorOrHumanoid
        } else {
            animatorOrHumanoid.findFirstChildOfClass("Animator") ?: animatorOrHumanoid
        }
    }

    fun getPlayingTracks(animatorOrHumanoid: RbxInstance): List<AnimationTrackState> {
        val key = resolveAnimatorKey(animatorOrHumanoid)
        val list = tracksByAnimator[key] ?: tracksByAnimator[animatorOrHumanoid] ?: return emptyList()
        return list.filter { it.isPlaying }
    }

    fun loadAnimation(
        place: RbxPlace,
        animatorOrHumanoid: RbxInstance,
        animationOrSeq: RbxInstance?,
        isAvatarAnimator: Boolean
    ): AnimationTrackState {
        val key = resolveAnimatorKey(animatorOrHumanoid)
        val clip = resolveAnimationClip(place, animationOrSeq)
        val track = AnimationTrackState(
            id = "TRACK_${nextTrackId++}",
            clip = clip,
            animatorNode = key,
            animationInstance = animationOrSeq,
            isAvatarAnimator = isAvatarAnimator
        )
        tracksByAnimator.getOrPut(key) { mutableListOf() }.add(track)
        allTracks.add(track)
        return track
    }

    val registeredKeyframeSequences = HashMap<String, RbxInstance>()

    fun clear() {
        tracksByAnimator.clear()
        allTracks.clear()
        registeredKeyframeSequences.clear()
        activeAvatarPoseOverrides = emptyMap()
    }

    fun step(
        dt: Float,
        avatarHumanoid: RbxInstance? = null,
        avatarAnimator: RbxInstance? = null,
        avatarCharacter: RbxInstance? = null
    ) {
        if (dt <= 0f || allTracks.isEmpty()) {
            activeAvatarPoseOverrides = emptyMap()
            return
        }

        // 1. Advance active tracks & fire keyframe / marker / loop / stopped callbacks
        val tracksToEvaluate = allTracks.filter { it.isPlaying }
        for (track in tracksToEvaluate) {
            if (track.fadeRemaining > 0f && track.fadeTotal > 0f) {
                val stepFrac = (dt / track.fadeRemaining).coerceIn(0f, 1f)
                track.weight += (track.targetWeight - track.weight) * stepFrac
                track.fadeRemaining = (track.fadeRemaining - dt).coerceAtLeast(0f)
                if (track.fadeRemaining <= 0f) {
                    track.weight = track.targetWeight
                    if (track.stopping) {
                        track.isPlaying = false
                        track.stopping = false
                        track.stoppedListeners.toList().forEach { it() }
                        continue
                    }
                }
            }

            val len = track.clip.length.coerceAtLeast(0.01f)
            val prevT = track.timePosition
            var nextT = prevT + dt * track.speed

            fireCrossedKeyframes(track, prevT, nextT)

            if (nextT >= len) {
                if (track.looped) {
                    val wrapped = nextT % len
                    track.timePosition = wrapped
                    track.didLoopListeners.toList().forEach { it() }
                    if (wrapped > 0f) {
                        fireCrossedKeyframes(track, -0.001f, wrapped)
                    }
                } else {
                    track.timePosition = len
                    track.isPlaying = false
                    track.stopping = false
                    track.stoppedListeners.toList().forEach { it() }
                    continue
                }
            } else if (nextT < 0f) {
                if (track.looped) {
                    val wrapped = ((nextT % len) + len) % len
                    track.timePosition = wrapped
                    track.didLoopListeners.toList().forEach { it() }
                } else {
                    track.timePosition = 0f
                    track.isPlaying = false
                    track.stopping = false
                    track.stoppedListeners.toList().forEach { it() }
                    continue
                }
            } else {
                track.timePosition = nextT
            }
        }

        // 2. Blend poses per animator and apply to Avatar / Model Motor6Ds
        val avatarOverrides = HashMap<String, CFrame>()
        for ((animator, tracks) in tracksByAnimator) {
            val active = tracks.filter { it.isPlaying && it.weight > 0.001f }
                .sortedBy { it.priority }
            if (active.isEmpty()) continue

            val blendedBones = HashMap<String, CFrame>()
            for (track in active) {
                val sample = sampleClipPoses(track.clip, track.timePosition)
                val effectiveWeight = track.weight.coerceIn(0f, 1f)
                for ((boneName, targetCf) in sample) {
                    val baseCf = blendedBones[boneName] ?: CFrame.IDENTITY
                    blendedBones[boneName] = if (effectiveWeight >= 0.999f) {
                        targetCf
                    } else {
                        LuauTweenHelper.lerpCFrame(baseCf, targetCf, effectiveWeight)
                    }
                }
            }

            val isAvatar = active.any { it.isAvatarAnimator } ||
                animator === avatarAnimator ||
                animator === avatarHumanoid ||
                (avatarHumanoid != null && animator.parent === avatarHumanoid)

            if (isAvatar) {
                avatarOverrides.putAll(blendedBones)
                if (avatarCharacter != null) {
                    applyPosesToModelMotors(avatarCharacter, blendedBones)
                }
            } else {
                // Apply to Model Motor6Ds in the ancestor Model
                val rigModel = animator.findFirstAncestorOfClass("Model")
                    ?: animator.parent?.parent?.takeIf { it.className == "Model" }
                    ?: animator.parent
                if (rigModel != null) {
                    applyPosesToModelMotors(rigModel, blendedBones)
                }
            }
        }
        activeAvatarPoseOverrides = avatarOverrides
    }

    private fun fireCrossedKeyframes(track: AnimationTrackState, prevT: Float, nextT: Float) {
        val kfs = track.clip.keyframes
        if (kfs.isEmpty()) return
        val lo = minOf(prevT, nextT)
        val hi = maxOf(prevT, nextT)
        val forward = nextT >= prevT
        for (kf in kfs) {
            val crossed = if (forward) {
                kf.time > lo && kf.time <= hi + 1e-4f
            } else {
                kf.time >= lo - 1e-4f && kf.time < hi
            }
            if (crossed) {
                if (kf.name.isNotBlank() && kf.name != "Keyframe") {
                    track.keyframeReachedListeners.toList().forEach { it(kf.name) }
                }
                for ((markerName, markerVal) in kf.markers) {
                    track.markerReachedListeners[markerName]?.toList()?.forEach { it(markerVal) }
                }
            }
        }
    }

    private fun sampleClipPoses(clip: AnimationClip, t: Float): Map<String, CFrame> {
        val kfs = clip.keyframes
        if (kfs.isEmpty()) return emptyMap()
        if (kfs.size == 1) {
            return kfs[0].poses.mapValues { (_, p) ->
                if (p.weight >= 0.999f) p.cframe else LuauTweenHelper.lerpCFrame(CFrame.IDENTITY, p.cframe, p.weight.coerceIn(0f, 1f))
            }
        }

        val allBones = LinkedHashSet<String>()
        for (kf in kfs) allBones.addAll(kf.poses.keys)
        val result = HashMap<String, CFrame>(allBones.size)

        for (bone in allBones) {
            // Find surrounding keyframes that contain this bone
            var prevKf: AnimationKeyframeSample? = null
            var nextKf: AnimationKeyframeSample? = null
            for (kf in kfs) {
                if (!kf.poses.containsKey(bone)) continue
                if (kf.time <= t) {
                    prevKf = kf
                } else if (nextKf == null) {
                    nextKf = kf
                    break
                }
            }
            val pose = when {
                prevKf != null && nextKf != null -> {
                    val p0 = prevKf.poses[bone]!!
                    val p1 = nextKf.poses[bone]!!
                    val span = (nextKf.time - prevKf.time).coerceAtLeast(1e-4f)
                    val rawAlpha = ((t - prevKf.time) / span).coerceIn(0f, 1f)
                    val eased = LuauTweenHelper.applyEasing(rawAlpha, p0.easingStyle, p0.easingDirection)
                    val cf = LuauTweenHelper.lerpCFrame(p0.cframe, p1.cframe, eased)
                    val w = (p0.weight + (p1.weight - p0.weight) * rawAlpha).coerceIn(0f, 1f)
                    if (w >= 0.999f) cf else LuauTweenHelper.lerpCFrame(CFrame.IDENTITY, cf, w)
                }
                prevKf != null -> {
                    val p0 = prevKf.poses[bone]!!
                    val w = p0.weight.coerceIn(0f, 1f)
                    if (w >= 0.999f) p0.cframe else LuauTweenHelper.lerpCFrame(CFrame.IDENTITY, p0.cframe, w)
                }
                nextKf != null -> {
                    val p1 = nextKf.poses[bone]!!
                    val w = p1.weight.coerceIn(0f, 1f)
                    if (w >= 0.999f) p1.cframe else LuauTweenHelper.lerpCFrame(CFrame.IDENTITY, p1.cframe, w)
                }
                else -> CFrame.IDENTITY
            }
            result[bone] = pose
        }
        return result
    }

    private fun applyPosesToModelMotors(model: RbxInstance, blendedBones: Map<String, CFrame>) {
        if (blendedBones.isEmpty()) return
        for (desc in model.getDescendants()) {
            if (desc.className == "Motor6D") {
                val bonePose = blendedBones[desc.part1?.name]
                    ?: blendedBones[desc.name]
                    ?: blendedBones[normalizeBoneName(desc.part1?.name ?: desc.name)]
                if (bonePose != null) {
                    desc.motorTransform = bonePose
                    desc.properties["Transform"] = bonePose
                }
            }
        }
    }

    fun buildBoneSkinMatrixPalette(
        baseMesh: DecodedMesh,
        part: RbxInstance,
        maxBones: Int = 32
    ): FloatArray? {
        val skin = baseMesh.skinData ?: return null
        if (skin.bones.isEmpty() || skin.bones.size > maxBones) return null
        val boneInstances = part.getDescendants().filter { it.className == "Bone" }.associateBy { it.name }
        if (boneInstances.isEmpty()) return null

        val numBones = skin.bones.size
        val worldBind = Array(numBones) { CFrame.IDENTITY }
        val worldPose = Array(numBones) { CFrame.IDENTITY }
        val palette = FloatArray(maxBones * 16)
        // Fill defaults with identity matrices
        for (i in 0 until maxBones) {
            palette[i * 16 + 0] = 1f
            palette[i * 16 + 5] = 1f
            palette[i * 16 + 10] = 1f
            palette[i * 16 + 15] = 1f
        }

        var anyDeformed = false
        for (i in 0 until numBones) {
            val mb = skin.bones[i]
            val bindLocal = mb.bindPose
            worldBind[i] = if (mb.parentIndex in 0 until i) worldBind[mb.parentIndex] * bindLocal else bindLocal
            val boneInst = boneInstances[mb.name]
            val localPose = if (boneInst != null) {
                if (boneInst.motorTransform != CFrame.IDENTITY) {
                    anyDeformed = true
                    boneInst.cframe * boneInst.motorTransform
                } else {
                    if (boneInst.cframe != CFrame.IDENTITY && boneInst.cframe != mb.bindPose) anyDeformed = true
                    boneInst.cframe
                }
            } else {
                bindLocal
            }
            worldPose[i] = if (mb.parentIndex in 0 until i) worldPose[mb.parentIndex] * localPose else localPose
            val skinCf = worldPose[i] * worldBind[i].inverse()
            val mat = FloatArray(16)
            skinCf.toGlMatrixColumnMajor(Vec3.ONE, mat)
            System.arraycopy(mat, 0, palette, i * 16, 16)
        }
        return if (anyDeformed) palette else null
    }

    private fun resolveAnimationClip(place: RbxPlace, source: RbxInstance?): AnimationClip {
        if (source != null) {
            if (source.className == "KeyframeSequence") {
                return buildClipFromKeyframeSequence(source)
            }
            if (source.className == "CurveAnimation") {
                return buildClipFromCurveAnimation(source)
            }
            source.findFirstChildOfClass("KeyframeSequence")?.let {
                return buildClipFromKeyframeSequence(it)
            }
            source.findFirstChildOfClass("CurveAnimation")?.let {
                return buildClipFromCurveAnimation(it)
            }
            val animId = source.animationId.ifBlank { (source.properties["AnimationId"] as? String) ?: "" }
            registeredKeyframeSequences[animId]?.let { reg ->
                return if (reg.className == "CurveAnimation") {
                    buildClipFromCurveAnimation(reg)
                } else {
                    buildClipFromKeyframeSequence(reg)
                }
            }
            val numericId = animId.substringAfterLast("id=", "").ifBlank { animId.substringAfterLast("/", "") }
            val matchedSeq = place.root.getDescendants().firstOrNull { node ->
                (node.className == "KeyframeSequence" || node.className == "CurveAnimation") && (
                    (source.name.isNotBlank() && node.name.equals(source.name, ignoreCase = true)) ||
                        (numericId.isNotBlank() && node.name.contains(numericId, ignoreCase = true))
                    )
            }
            if (matchedSeq != null) {
                return if (matchedSeq.className == "CurveAnimation") {
                    buildClipFromCurveAnimation(matchedSeq)
                } else {
                    buildClipFromKeyframeSequence(matchedSeq)
                }
            }
            return buildProceduralClip(source.name, animId)
        }
        return buildProceduralClip("Animation", "")
    }

    data class FloatCurveKey(
        val time: Float,
        val value: Float,
        val interpolation: Int = 1, // 0=Constant, 1=Linear, 2=Cubic
        val leftTangent: Float = 0f,
        val rightTangent: Float = 0f
    )

    fun evaluateFloatCurve(keys: List<FloatCurveKey>, t: Float): Float {
        if (keys.isEmpty()) return 0f
        if (keys.size == 1 || t <= keys.first().time) return keys.first().value
        if (t >= keys.last().time) return keys.last().value
        var idx = 0
        while (idx + 1 < keys.size && keys[idx + 1].time < t) idx++
        val k0 = keys[idx]
        val k1 = keys[idx + 1]
        val dt = (k1.time - k0.time).coerceAtLeast(1e-5f)
        val u = ((t - k0.time) / dt).coerceIn(0f, 1f)
        return when (k0.interpolation) {
            0 -> k0.value
            2 -> {
                val u2 = u * u
                val u3 = u2 * u
                val h00 = 2f * u3 - 3f * u2 + 1f
                val h10 = u3 - 2f * u2 + u
                val h01 = -2f * u3 + 3f * u2
                val h11 = u3 - u2
                h00 * k0.value + h10 * (k0.rightTangent * dt) + h01 * k1.value + h11 * (k1.leftTangent * dt)
            }
            else -> k0.value + (k1.value - k0.value) * u
        }
    }

    fun decodeFloatCurveBlob(raw: Any?): List<FloatCurveKey> {
        val bytes = raw as? ByteArray ?: return emptyList()
        if (bytes.size < 12) return emptyList()
        return runCatching {
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            // Binary FloatCurve ValuesAndTimes: version/header (uint32) or direct key count (uint32)
            val first = buf.int
            val count = if (first in 1..4096 && bytes.size >= 4 + first * 12) {
                first
            } else {
                if (buf.remaining() < 4) return emptyList()
                buf.int.coerceIn(0, 4096)
            }
            val out = ArrayList<FloatCurveKey>(count)
            repeat(count) {
                if (buf.remaining() < 9) return@repeat
                val interp = buf.get().toInt() and 0xFF
                val time = buf.float
                val value = buf.float
                val lt = if (buf.remaining() >= 4) buf.float else 0f
                val rt = if (buf.remaining() >= 4) buf.float else 0f
                out.add(FloatCurveKey(time, value, interp, lt, rt))
            }
            out.sortedBy { it.time }
        }.getOrDefault(emptyList())
    }

    private fun buildClipFromCurveAnimation(curveAnim: RbxInstance): AnimationClip {
        val boneCurves = LinkedHashMap<String, MutableMap<String, List<FloatCurveKey>>>()
        val timePoints = sortedSetOf<Float>()

        for (desc in curveAnim.getDescendants()) {
            if (desc.className == "FloatCurve") {
                val keys = decodeFloatCurveBlob(desc.properties["ValuesAndTimes"])
                if (keys.isEmpty()) continue
                keys.forEach { timePoints.add(it.time) }
                // Walk up to bone/joint ancestor Folder/MarkerCurve under CurveAnimation
                val parentFolder = desc.parent
                val boneNode = parentFolder?.parent?.takeIf { it !== curveAnim && (parentFolder.name == "Position" || parentFolder.name == "Rotation") }
                    ?: parentFolder?.takeIf { it !== curveAnim }
                    ?: desc
                val channel = when {
                    parentFolder?.name == "Position" && desc.name in setOf("X", "Y", "Z") -> "pos.${desc.name}"
                    parentFolder?.name == "Rotation" && desc.name in setOf("X", "Y", "Z") -> "rot.${desc.name}"
                    desc.name in setOf("X", "Y", "Z") -> "rot.${desc.name}"
                    else -> desc.name
                }
                boneCurves.getOrPut(boneNode.name) { HashMap() }[channel] = keys
            }
        }

        if (timePoints.isEmpty()) {
            return buildProceduralClip(curveAnim.name, "")
        }

        val maxTime = timePoints.last().coerceAtLeast(0.1f)
        // Sample curve uniformly at 24fps (or exact key times) for clean blending & markers
        val sampleTimes = (timePoints + listOf(0f, maxTime)).distinct().sorted()
        val kfs = sampleTimes.map { t ->
            val poses = LinkedHashMap<String, AnimationPoseSample>()
            for ((boneName, channels) in boneCurves) {
                val px = channels["pos.X"]?.let { evaluateFloatCurve(it, t) } ?: 0f
                val py = channels["pos.Y"]?.let { evaluateFloatCurve(it, t) } ?: 0f
                val pz = channels["pos.Z"]?.let { evaluateFloatCurve(it, t) } ?: 0f
                val rx = channels["rot.X"]?.let { evaluateFloatCurve(it, t) } ?: 0f
                val ry = channels["rot.Y"]?.let { evaluateFloatCurve(it, t) } ?: 0f
                val rz = channels["rot.Z"]?.let { evaluateFloatCurve(it, t) } ?: 0f
                val cf = CFrame.fromOrientationYXZ(rx, ry, rz).copy(position = Vec3(px, py, pz))
                val sample = AnimationPoseSample(cf, 1f, EasingStyle.Linear, EasingDirection.Out)
                poses[boneName] = sample
                val norm = normalizeBoneName(boneName)
                if (norm != boneName) poses.putIfAbsent(norm, sample)
            }
            AnimationKeyframeSample(t, "Curve_${(t * 100).toInt()}", poses)
        }
        return AnimationClip(
            name = curveAnim.name,
            looped = curveAnim.animLoop,
            priority = curveAnim.animPriority,
            length = maxTime,
            keyframes = kfs
        )
    }

    private fun buildClipFromKeyframeSequence(seq: RbxInstance): AnimationClip {
        val keyframeNodes = seq.children
            .filter { it.className == "Keyframe" }
            .sortedBy { it.keyframeTime }

        val samples = mutableListOf<AnimationKeyframeSample>()
        var maxTime = 0f

        for (kf in keyframeNodes) {
            maxTime = maxOf(maxTime, kf.keyframeTime)
            val poses = LinkedHashMap<String, AnimationPoseSample>()
            val markers = mutableListOf<Pair<String, String>>()

            for (desc in kf.getDescendants()) {
                when (desc.className) {
                    "Pose" -> {
                        val poseSample = AnimationPoseSample(
                            cframe = desc.cframe,
                            weight = desc.poseWeight,
                            easingStyle = desc.poseEasingStyle,
                            easingDirection = desc.poseEasingDirection
                        )
                        poses[desc.name] = poseSample
                        val norm = normalizeBoneName(desc.name)
                        if (norm != desc.name) poses.putIfAbsent(norm, poseSample)
                    }
                    "KeyframeMarker" -> {
                        markers.add(desc.name to desc.markerValue)
                    }
                }
            }
            samples.add(AnimationKeyframeSample(kf.keyframeTime, kf.name, poses, markers))
        }

        val length = maxTime.coerceAtLeast(0.1f)
        return AnimationClip(
            name = seq.name,
            looped = seq.animLoop,
            priority = seq.animPriority,
            length = length,
            keyframes = samples
        )
    }

    private fun buildProceduralClip(name: String, animId: String): AnimationClip {
        val hint = "$name $animId".lowercase()
        val kfs = when {
            "wave" in hint || "emote" in hint || "dance" in hint -> listOf(
                AnimationKeyframeSample(0f, "Start", mapOf("Right Arm" to AnimationPoseSample(CFrame.IDENTITY))),
                AnimationKeyframeSample(0.25f, "Raise", mapOf(
                    "Right Arm" to AnimationPoseSample(CFrame.fromAnglesXYZ(2.4f, 0f, 0.35f)),
                    "RightUpperArm" to AnimationPoseSample(CFrame.fromAnglesXYZ(2.4f, 0f, 0.35f))
                )),
                AnimationKeyframeSample(0.55f, "WaveOut", mapOf(
                    "Right Arm" to AnimationPoseSample(CFrame.fromAnglesXYZ(2.4f, 0f, -0.35f)),
                    "RightUpperArm" to AnimationPoseSample(CFrame.fromAnglesXYZ(2.4f, 0f, -0.35f))
                )),
                AnimationKeyframeSample(0.9f, "End", mapOf("Right Arm" to AnimationPoseSample(CFrame.IDENTITY)))
            )
            "slash" in hint || "swing" in hint || "attack" in hint || "punch" in hint -> listOf(
                AnimationKeyframeSample(0f, "Windup", mapOf(
                    "Right Arm" to AnimationPoseSample(CFrame.fromAnglesXYZ(2.2f, 0f, 0f)),
                    "RightUpperArm" to AnimationPoseSample(CFrame.fromAnglesXYZ(2.2f, 0f, 0f))
                )),
                AnimationKeyframeSample(0.18f, "Hit", mapOf(
                    "Right Arm" to AnimationPoseSample(CFrame.fromAnglesXYZ(-0.5f, 0f, 0f)),
                    "RightUpperArm" to AnimationPoseSample(CFrame.fromAnglesXYZ(-0.5f, 0f, 0f)),
                    "Torso" to AnimationPoseSample(CFrame.fromAnglesXYZ(0f, 0.25f, 0f))
                )),
                AnimationKeyframeSample(0.4f, "Recover", mapOf(
                    "Right Arm" to AnimationPoseSample(CFrame.IDENTITY),
                    "Torso" to AnimationPoseSample(CFrame.IDENTITY)
                ))
            )
            else -> listOf(
                AnimationKeyframeSample(0f, "Start", mapOf(
                    "Head" to AnimationPoseSample(CFrame.IDENTITY),
                    "UpperTorso" to AnimationPoseSample(CFrame.IDENTITY)
                )),
                AnimationKeyframeSample(0.5f, "Mid", mapOf(
                    "Head" to AnimationPoseSample(CFrame.fromAnglesXYZ(0.08f, 0f, 0f)),
                    "UpperTorso" to AnimationPoseSample(CFrame.fromAnglesXYZ(0f, 0.06f, 0f))
                )),
                AnimationKeyframeSample(1.0f, "End", mapOf(
                    "Head" to AnimationPoseSample(CFrame.IDENTITY),
                    "UpperTorso" to AnimationPoseSample(CFrame.IDENTITY)
                ))
            )
        }
        val maxT = kfs.maxOfOrNull { it.time }?.coerceAtLeast(0.4f) ?: 1f
        return AnimationClip(
            name = name.ifBlank { "Animation" },
            looped = "slash" !in hint && "swing" !in hint && "attack" !in hint,
            priority = 3,
            length = maxT,
            keyframes = kfs
        )
    }

    private fun normalizeBoneName(name: String): String = when (name.trim()) {
        "Left Arm", "LeftShoulder" -> "LeftArm"
        "Right Arm", "RightShoulder" -> "RightArm"
        "Left Leg", "LeftHip" -> "LeftLeg"
        "Right Leg", "RightHip" -> "RightLeg"
        else -> name.trim()
    }
}
