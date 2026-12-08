package com.example.rbx.engine

import com.example.rbx.model.CFrame
import com.example.rbx.model.EasingDirection
import com.example.rbx.model.EasingStyle
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxPlace
import com.example.rbx.model.Vec3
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

    fun clear() {
        tracksByAnimator.clear()
        allTracks.clear()
        activeAvatarPoseOverrides = emptyMap()
    }

    fun step(dt: Float, avatarHumanoid: RbxInstance? = null, avatarAnimator: RbxInstance? = null) {
        if (dt <= 0f || allTracks.isEmpty()) return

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

    private fun resolveAnimationClip(place: RbxPlace, source: RbxInstance?): AnimationClip {
        if (source != null) {
            if (source.className == "KeyframeSequence") {
                return buildClipFromKeyframeSequence(source)
            }
            // Child KeyframeSequence directly inside Animation
            source.findFirstChildOfClass("KeyframeSequence")?.let {
                return buildClipFromKeyframeSequence(it)
            }
            // Matching KeyframeSequence anywhere in place by Name or AnimationId
            val animId = source.animationId.ifBlank { (source.properties["AnimationId"] as? String) ?: "" }
            val numericId = animId.substringAfterLast("id=", "").ifBlank { animId.substringAfterLast("/", "") }
            val matchedSeq = place.root.getDescendants().firstOrNull { node ->
                node.className == "KeyframeSequence" && (
                    (source.name.isNotBlank() && node.name.equals(source.name, ignoreCase = true)) ||
                        (numericId.isNotBlank() && node.name.contains(numericId, ignoreCase = true))
                    )
            }
            if (matchedSeq != null) {
                return buildClipFromKeyframeSequence(matchedSeq)
            }
            return buildProceduralClip(source.name, animId)
        }
        return buildProceduralClip("Animation", "")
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
