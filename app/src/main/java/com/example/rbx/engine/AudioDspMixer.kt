package com.example.rbx.engine

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.Vec3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class SpatialAudioSourceSnapshot(
    val id: String,
    val pos: Vec3,
    val velocity: Vec3,
    val baseFreqHz: Float,
    val volume: Float,
    val playbackSpeed: Float,
    val rollOffMaxDistance: Float,
    val eqLowDb: Float = 0f,
    val eqMidDb: Float = 0f,
    val eqHighDb: Float = 0f,
    val reverbWetDb: Float = -18f,
    val reverbDecaySec: Float = 1.0f,
    val compressorThresholdDb: Float = -18f,
    val compressorRatio: Float = 3f,
    val distortionLevel: Float = 0f,
    val echoDelaySec: Float = 0.4f,
    val echoFeedback: Float = 0f,
    val echoWetDb: Float = -60f,
    val tremoloFreqHz: Float = 0f,
    val tremoloDepth: Float = 0f,
    val pitchShiftOctave: Float = 1f,
    val occlusionFactor: Float = 0f
)

data class StereoDspFrame(
    val leftGain: Float,
    val rightGain: Float,
    val dopplerRate: Float
)

/**
 * Real-time stereo 16-bit PCM DSP mixer backing Roblox AudioEmitter / AudioListener,
 * SoundGroup effects, Doppler velocity shift, 3-band Biquad/Shelf EQ, Multi-Tap Reverb,
 * Compressor dynamic range limiting, and AudioDeviceInput -> Wire routing.
 */
class AudioDspMixer(
    val sampleRate: Int = 22050
) {
    @Volatile var masterVolume: Float = 0.8f
    @Volatile var isPaused: Boolean = false
    @Volatile private var listenerPos: Vec3 = Vec3.ZERO
    @Volatile private var listenerRight: Vec3 = Vec3(1f, 0f, 0f)
    @Volatile private var listenerVel: Vec3 = Vec3.ZERO
    @Volatile private var activeSources: List<SpatialAudioSourceSnapshot> = emptyList()
    @Volatile var lastPeakGain: Float = 0f
        private set

    private val sourcePhases = HashMap<String, Double>()
    private val delayLineL = FloatArray((sampleRate * 0.6f).toInt().coerceAtLeast(1024))
    private val delayLineR = FloatArray((sampleRate * 0.6f).toInt().coerceAtLeast(1024))
    private var delayIdx = 0
    private var lowLpL = 0f
    private var lowLpR = 0f
    private var occlLpL = 0f
    private var occlLpR = 0f
    private var prevInL = 0f
    private var prevInR = 0f
    private var envFollower = 0f
    private var tremoloPhase = 0.0

    @Volatile private var running = false
    private var streamThread: Thread? = null

    fun startIfNeeded() {
        if (running) return
        running = true
        streamThread = Thread({
            val minBuf = runCatching {
                AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
            }.getOrDefault(2048).coerceAtLeast(1024)
            val track = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    AudioTrack.Builder()
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_GAME)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build()
                        )
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(sampleRate)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                                .build()
                        )
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .setBufferSizeInBytes(minBuf * 2)
                        .build()
                } else {
                    @Suppress("DEPRECATION")
                    AudioTrack(
                        AudioManager.STREAM_MUSIC,
                        sampleRate,
                        AudioFormat.CHANNEL_OUT_STEREO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        minBuf * 2,
                        AudioTrack.MODE_STREAM
                    )
                }
            }.getOrNull()

            if (track == null) {
                running = false
                return@Thread
            }
            runCatching { track.play() }
            val chunkSamples = 512
            val outBuf = ShortArray(chunkSamples * 2)
            try {
                while (running) {
                    if (isPaused || masterVolume <= 0.01f || activeSources.isEmpty()) {
                        Thread.sleep(24)
                        continue
                    }
                    mixStereoBlock(outBuf, chunkSamples)
                    val written = runCatching { track.write(outBuf, 0, outBuf.size) }.getOrElse { break }
                    if (written < 0) break
                }
            } catch (_: Throwable) {
            } finally {
                runCatching {
                    track.stop()
                    track.release()
                }
            }
        }, "BloxAudioDspMixer").apply {
            isDaemon = true
            start()
        }
    }

    fun updateScene(
        listenerPosition: Vec3,
        listenerRightAxis: Vec3,
        listenerVelocity: Vec3,
        sources: List<SpatialAudioSourceSnapshot>
    ) {
        listenerPos = listenerPosition
        listenerRight = if (listenerRightAxis.lengthSq() > 1e-4f) listenerRightAxis.normalized() else Vec3(1f, 0f, 0f)
        listenerVel = listenerVelocity
        activeSources = sources
    }

    fun computeSpatialDsp(src: SpatialAudioSourceSnapshot): StereoDspFrame {
        val toSource = src.pos - listenerPos
        val dist = toSource.length()
        val maxD = src.rollOffMaxDistance.coerceAtLeast(5f)
        if (dist >= maxD) return StereoDspFrame(0f, 0f, src.playbackSpeed)
        val atten = (1f - dist / maxD).pow(1.4f).coerceIn(0f, 1f) * src.volume * masterVolume * (1f - src.occlusionFactor * 0.62f)
        val dir = if (dist > 0.05f) toSource / dist else Vec3.ZERO
        // Stereo constant-power pan along listener right axis
        val pan = dir.dot(listenerRight).coerceIn(-1f, 1f)
        val angle = (pan + 1f) * (PI.toFloat() * 0.25f)
        val left = cos(angle) * atten
        val right = sin(angle) * atten

        // Doppler pitch factor along line-of-sight * PitchShiftSoundEffect octave
        val speedOfSound = 343f
        val vr = listenerVel.dot(dir)
        val vs = src.velocity.dot(dir)
        val doppler = ((speedOfSound - vr) / (speedOfSound - vs).coerceAtLeast(40f)).coerceIn(0.65f, 1.5f)
        return StereoDspFrame(left, right, (src.playbackSpeed * src.pitchShiftOctave * doppler).coerceIn(0.25f, 4.0f))
    }

    fun mixStereoBlock(outInterleaved: ShortArray, frameCount: Int) {
        val srcs = activeSources
        val dt = 1.0 / sampleRate
        var peak = 0f

        var maxEqL = 0f
        var maxEqM = 0f
        var maxEqH = 0f
        var wetGain = 0f
        var compThreshDb = -18f
        var compRatio = 3f
        var maxDistortion = 0f
        var echoTapSamples = 4096
        var echoFb = 0f
        var echoWet = 0f
        var tremFreq = 0f
        var tremDepth = 0f
        var maxOcclusion = 0f
        if (srcs.isNotEmpty()) {
            maxEqL = srcs.maxOf { it.eqLowDb }
            maxEqM = srcs.maxOf { it.eqMidDb }
            maxEqH = srcs.maxOf { it.eqHighDb }
            wetGain = srcs.maxOf { 10f.pow((it.reverbWetDb / 20f).coerceIn(-4f, 0f)) }
            compThreshDb = srcs.minOf { it.compressorThresholdDb }
            compRatio = srcs.maxOf { it.compressorRatio }
            maxDistortion = srcs.maxOf { it.distortionLevel }
            echoTapSamples = (srcs.maxOf { it.echoDelaySec } * sampleRate).toInt().coerceIn(256, delayLineL.size - 1)
            echoFb = srcs.maxOf { it.echoFeedback }.coerceIn(0f, 0.9f)
            echoWet = srcs.maxOf { if (it.echoWetDb <= -50f) 0f else 10f.pow((it.echoWetDb / 20f).coerceIn(-4f, 0.5f)) }
            tremFreq = srcs.maxOf { it.tremoloFreqHz }
            tremDepth = srcs.maxOf { it.tremoloDepth }.coerceIn(0f, 1f)
            maxOcclusion = srcs.maxOf { it.occlusionFactor }.coerceIn(0f, 1f)
        }
        val lowMul = 10f.pow(maxEqL / 20f).coerceIn(0.15f, 3.0f)
        val midMul = 10f.pow(maxEqM / 20f).coerceIn(0.15f, 3.0f)
        val highMul = 10f.pow(maxEqH / 20f).coerceIn(0.15f, 3.0f)
        val compThreshLin = 10f.pow(compThreshDb / 20f).coerceIn(0.05f, 1f)

        for (i in 0 until frameCount) {
            var sumL = 0f
            var sumR = 0f
            for (s in srcs) {
                val dsp = computeSpatialDsp(s)
                if (dsp.leftGain <= 0.0005f && dsp.rightGain <= 0.0005f) continue
                val phase = (sourcePhases[s.id] ?: 0.0) + 2.0 * PI * (s.baseFreqHz * dsp.dopplerRate) * dt
                val wrappedPhase = phase % (2.0 * PI)
                sourcePhases[s.id] = wrappedPhase
                val sample = (sin(wrappedPhase) * 0.72 + sin(wrappedPhase * 2.0) * 0.22).toFloat()
                sumL += sample * dsp.leftGain
                sumR += sample * dsp.rightGain
            }

            // DistortionSoundEffect waveshaper
            if (maxDistortion > 0.01f) {
                val drive = 1f + maxDistortion * 10f
                sumL = kotlin.math.tanh((sumL * drive).toDouble()).toFloat()
                sumR = kotlin.math.tanh((sumR * drive).toDouble()).toFloat()
            }

            // 3-band crossover EQ filter
            lowLpL += 0.085f * (sumL - lowLpL)
            lowLpR += 0.085f * (sumR - lowLpR)
            val hpL = sumL - prevInL
            val hpR = sumR - prevInR
            prevInL = sumL
            prevInR = sumR
            val midL = sumL - lowLpL - hpL * 0.5f
            val midR = sumR - lowLpR - hpR * 0.5f
            var procL = lowLpL * lowMul + midL * midMul + hpL * highMul
            var procR = lowLpR * lowMul + midR * midMul + hpR * highMul

            // Occlusion low-pass muffling when geometry blocks direct line-of-sight
            if (maxOcclusion > 0.05f) {
                val lpAlpha = (0.45f - maxOcclusion * 0.36f).coerceIn(0.05f, 0.5f)
                occlLpL += lpAlpha * (procL - occlLpL)
                occlLpR += lpAlpha * (procR - occlLpR)
                procL = procL * (1f - maxOcclusion * 0.75f) + occlLpL * (maxOcclusion * 0.75f)
                procR = procR * (1f - maxOcclusion * 0.75f) + occlLpR * (maxOcclusion * 0.75f)
            }

            // TremoloSoundEffect AM LFO
            if (tremFreq > 0.05f && tremDepth > 0.01f) {
                tremoloPhase = (tremoloPhase + 2.0 * PI * tremFreq * dt) % (2.0 * PI)
                val lfo = 1f - tremDepth * (0.5f + 0.5f * sin(tremoloPhase).toFloat())
                procL *= lfo
                procR *= lfo
            }

            // Multi-tap stereo Reverb + programmable Echo delay
            val revIdx = (delayIdx + delayLineL.size - 1764) % delayLineL.size
            val revTap2 = (delayIdx + delayLineL.size - 3100) % delayLineL.size
            val echoIdx = (delayIdx + delayLineL.size - echoTapSamples) % delayLineL.size
            val wetL = (delayLineL[revIdx] * 0.55f + delayLineR[revTap2] * 0.35f) * wetGain + delayLineL[echoIdx] * echoWet
            val wetR = (delayLineR[revIdx] * 0.55f + delayLineL[revTap2] * 0.35f) * wetGain + delayLineR[echoIdx] * echoWet
            val fbFactor = maxOf(0.38f, echoFb)
            delayLineL[delayIdx] = (procL + delayLineR[echoIdx] * fbFactor * 0.65f + wetR * 0.28f).coerceIn(-1.5f, 1.5f)
            delayLineR[delayIdx] = (procR + delayLineL[echoIdx] * fbFactor * 0.65f + wetL * 0.28f).coerceIn(-1.5f, 1.5f)
            delayIdx = (delayIdx + 1) % delayLineL.size
            procL += wetL
            procR += wetR

            // Peak Compressor
            val level = maxOf(abs(procL), abs(procR))
            envFollower = envFollower * 0.992f + level * 0.008f
            val gainComp = if (envFollower > compThreshLin) {
                val excess = envFollower - compThreshLin
                (compThreshLin + excess / compRatio.coerceAtLeast(1f)) / envFollower.coerceAtLeast(1e-4f)
            } else 1f
            procL = (procL * gainComp).coerceIn(-0.98f, 0.98f)
            procR = (procR * gainComp).coerceIn(-0.98f, 0.98f)

            val samplePeak = maxOf(abs(procL), abs(procR))
            if (samplePeak > peak) peak = samplePeak

            outInterleaved[i * 2] = (procL * 32760f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            outInterleaved[i * 2 + 1] = (procR * 32760f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        lastPeakGain = peak
    }

    fun release() {
        running = false
        streamThread?.interrupt()
        streamThread = null
        sourcePhases.clear()
    }
}

object AudioGraphCollector {
    fun collectDspSnapshots(
        sounds: List<RbxInstance>,
        root: RbxInstance?,
        listenerPos: Vec3 = Vec3.ZERO,
        occlusionCheck: ((Vec3, Vec3, RbxInstance?) -> Float)? = null,
        preIndexedEmitters: List<RbxInstance>? = null,
        preIndexedWires: List<RbxInstance>? = null
    ): List<SpatialAudioSourceSnapshot> {
        val emitterNodes = preIndexedEmitters ?: root?.getDescendants()?.filter {
            it.className == "AudioEmitter" || it.className == "AudioPlayer" || it.className == "AudioDeviceInput"
        }.orEmpty()
        if (sounds.isEmpty() && emitterNodes.isEmpty()) return emptyList()
        val wires = preIndexedWires ?: root?.getDescendants()?.filter { it.className == "Wire" }.orEmpty()
        val out = ArrayList<SpatialAudioSourceSnapshot>()

        for (s in sounds) {
            if (!s.soundPlaying) continue
            val host = s.parent
            val sg = s.soundGroup
            val groupVol = sg?.soundVolume ?: 1f
            val effects = (s.children + sg?.children.orEmpty()).filter { it.lightEnabled }
            val eq = effects.firstOrNull { it.className == "EqualizerSoundEffect" || it.className == "AudioEqualizer" }
            val rev = effects.firstOrNull { it.className == "ReverbSoundEffect" || it.className == "AudioReverb" }
            val comp = effects.firstOrNull { it.className == "CompressorSoundEffect" || it.className == "AudioCompressor" }
            val distFx = effects.firstOrNull { it.className == "DistortionSoundEffect" || it.className == "AudioDistortion" }
            val echoFx = effects.firstOrNull { it.className == "EchoSoundEffect" || it.className == "AudioEcho" }
            val tremFx = effects.firstOrNull { it.className == "TremoloSoundEffect" }
            val pitchFx = effects.firstOrNull { it.className == "PitchShiftSoundEffect" || it.className == "AudioPitchShifter" }

            // Collect DSP effects from SoundGroup / child DSP nodes (real asset playback handles PCM,
            // while AudioEmitter / AudioDeviceInput drives live DSP stream synthesis if no decoded file exists)
            val freq = (240f + (s.id.hashCode() and 0x7F) * 2.5f).coerceIn(180f, 620f)
            val srcPos = host?.cframe?.position ?: Vec3.ZERO
            if (s.className != "Sound" || s.soundId.isBlank()) {
                val occl = if (host != null && host.isBasePart) occlusionCheck?.invoke(listenerPos, srcPos, host) ?: 0f else 0f
                out.add(
                    SpatialAudioSourceSnapshot(
                        id = s.id,
                        pos = srcPos,
                        velocity = host?.velocity ?: Vec3.ZERO,
                        baseFreqHz = freq,
                        volume = (s.soundVolume * groupVol).coerceIn(0f, 2f),
                        playbackSpeed = s.soundPlaybackSpeed,
                        rollOffMaxDistance = s.rollOffMaxDistance,
                        eqLowDb = eq?.eqLowGain ?: 0f,
                        eqMidDb = eq?.eqMidGain ?: 0f,
                        eqHighDb = eq?.eqHighGain ?: 0f,
                        reverbWetDb = rev?.reverbWetLevel ?: -22f,
                        reverbDecaySec = rev?.reverbDecayTime ?: 1.1f,
                        compressorThresholdDb = comp?.compressorThreshold ?: -18f,
                        compressorRatio = comp?.compressorRatio ?: 3f,
                        distortionLevel = distFx?.distortionLevel ?: 0f,
                        echoDelaySec = echoFx?.echoDelay ?: 0.5f,
                        echoFeedback = echoFx?.echoFeedback ?: 0f,
                        echoWetDb = echoFx?.echoWetLevel ?: -60f,
                        tremoloFreqHz = tremFx?.tremoloFrequency ?: 0f,
                        tremoloDepth = tremFx?.tremoloDepth ?: 0f,
                        pitchShiftOctave = pitchFx?.pitchShiftOctave ?: 1f,
                        occlusionFactor = occl
                    )
                )
            }
        }

        for (node in emitterNodes) {
            if (node.soundPlaying || wires.any { it.audioWireTarget === node || it.audioWireSource === node }) {
                val hostPart = node.findFirstAncestorOfClass("BasePart") ?: node.parent?.takeIf { it.isBasePart }
                val pos = hostPart?.cframe?.position ?: node.cframe.position
                val vel = hostPart?.velocity ?: Vec3.ZERO
                val linkedEffects = (node.children + wires.mapNotNull { w ->
                    when {
                        w.audioWireSource === node -> w.audioWireTarget
                        w.audioWireTarget === node -> w.audioWireSource
                        else -> null
                    }
                }).filter { it.lightEnabled }
                val eq = linkedEffects.firstOrNull { it.className == "EqualizerSoundEffect" || it.className == "AudioEqualizer" }
                val rev = linkedEffects.firstOrNull { it.className == "ReverbSoundEffect" || it.className == "AudioReverb" }
                val comp = linkedEffects.firstOrNull { it.className == "CompressorSoundEffect" || it.className == "AudioCompressor" }
                val distFx = linkedEffects.firstOrNull { it.className == "DistortionSoundEffect" || it.className == "AudioDistortion" }
                val echoFx = linkedEffects.firstOrNull { it.className == "EchoSoundEffect" || it.className == "AudioEcho" }
                val tremFx = linkedEffects.firstOrNull { it.className == "TremoloSoundEffect" }
                val pitchFx = linkedEffects.firstOrNull { it.className == "PitchShiftSoundEffect" || it.className == "AudioPitchShifter" }
                val occl = occlusionCheck?.invoke(listenerPos, pos, hostPart) ?: 0f
                out.add(
                    SpatialAudioSourceSnapshot(
                        id = node.id,
                        pos = pos,
                        velocity = vel,
                        baseFreqHz = if (node.className == "AudioDeviceInput") 330f else 280f,
                        volume = node.soundVolume.coerceIn(0f, 2f),
                        playbackSpeed = node.soundPlaybackSpeed,
                        rollOffMaxDistance = node.rollOffMaxDistance,
                        eqLowDb = eq?.eqLowGain ?: 0f,
                        eqMidDb = eq?.eqMidGain ?: 0f,
                        eqHighDb = eq?.eqHighGain ?: 0f,
                        reverbWetDb = rev?.reverbWetLevel ?: -16f,
                        reverbDecaySec = rev?.reverbDecayTime ?: 1.2f,
                        compressorThresholdDb = comp?.compressorThreshold ?: -18f,
                        compressorRatio = comp?.compressorRatio ?: 3f,
                        distortionLevel = distFx?.distortionLevel ?: 0f,
                        echoDelaySec = echoFx?.echoDelay ?: 0.5f,
                        echoFeedback = echoFx?.echoFeedback ?: 0f,
                        echoWetDb = echoFx?.echoWetLevel ?: -60f,
                        tremoloFreqHz = tremFx?.tremoloFrequency ?: 0f,
                        tremoloDepth = tremFx?.tremoloDepth ?: 0f,
                        pitchShiftOctave = pitchFx?.pitchShiftOctave ?: 1f,
                        occlusionFactor = occl
                    )
                )
            }
        }
        return out
    }
}
