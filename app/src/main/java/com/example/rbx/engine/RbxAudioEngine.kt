package com.example.rbx.engine

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.os.Build
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.Vec3
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * In-experience Roblox Audio Engine:
 * - Plays local/cached/fetched SoundId files (.ogg/.mp3/.wav) via MediaPlayer with 3D spatial rolloff
 * - Synthesizes crisp procedural PCM SFX for avatar footsteps, jump, landing, death, and UI click
 */
class RbxAudioEngine(
    private val assetManager: RbxAssetManager
) {
    private val sfxExecutor = Executors.newSingleThreadExecutor()
    private val players = ConcurrentHashMap<String, MediaPlayer>()
    private val failedSoundIds = ConcurrentHashMap.newKeySet<String>()

    @Volatile var masterVolume: Float = 0.8f
        set(value) {
            field = value
            dspMixer.masterVolume = value
        }
    @Volatile var isPaused: Boolean = false
        set(value) {
            field = value
            dspMixer.isPaused = value
        }

    val dspMixer = AudioDspMixer()
    private var prevListenerPos: Vec3 = Vec3.ZERO
    private var hasPrevListener = false

    private data class CachedOcclusion(val timestampNs: Long, val value: Float)
    private val occlusionCache = ConcurrentHashMap<String, CachedOcclusion>()

    private fun queryThrottledOcclusion(
        soundId: String,
        listenerPos: Vec3,
        sourcePos: Vec3,
        hostPart: RbxInstance,
        occlusionCheck: ((Vec3, Vec3, RbxInstance?) -> Float)?
    ): Float {
        if (occlusionCheck == null) return 0f
        val now = System.nanoTime()
        val cached = occlusionCache[soundId]
        if (cached != null && now - cached.timestampNs < 200_000_000L) {
            return cached.value
        }
        val measured = occlusionCheck(listenerPos, sourcePos, hostPart)
        occlusionCache[soundId] = CachedOcclusion(now, measured)
        return measured
    }

    private val footstepSamples = buildFootstepPcm()
    private val jumpSamples = buildJumpPcm()
    private val landSamples = buildLandPcm()
    private val deathSamples = buildDeathPcm()
    private val clickSamples = buildClickPcm()

    fun syncSounds(
        sounds: List<RbxInstance>,
        cameraPos: Vec3,
        cameraRight: Vec3 = Vec3(1f, 0f, 0f),
        dt: Float = 0.016f,
        root: RbxInstance? = null,
        audioListeners: List<RbxInstance>? = null,
        audioEmitters: List<RbxInstance>? = null,
        audioWires: List<RbxInstance>? = null,
        occlusionCheck: ((Vec3, Vec3, RbxInstance?) -> Float)? = null
    ) {
        if (isPaused || masterVolume <= 0.01f) {
            players.values.forEach { mp ->
                runCatching { if (mp.isPlaying) mp.pause() }
            }
            dspMixer.updateScene(cameraPos, cameraRight, Vec3.ZERO, emptyList())
            return
        }

        if (sounds.isEmpty() && audioEmitters.isNullOrEmpty() && audioListeners.isNullOrEmpty() && players.isEmpty()) {
            return
        }

        val listenerVel = if (hasPrevListener && dt > 1e-4f) {
            (cameraPos - prevListenerPos) * (1f / dt)
        } else Vec3.ZERO
        prevListenerPos = cameraPos
        hasPrevListener = true

        val listenerNode = if (audioListeners != null) {
            audioListeners.firstOrNull()
        } else {
            root?.getDescendants()?.firstOrNull { it.className == "AudioListener" }
        }
        val effectivePos = listenerNode?.parent?.takeIf { it.isBasePart }?.cframe?.position ?: cameraPos
        val throttledOccl: ((Vec3, Vec3, RbxInstance?) -> Float)? = if (occlusionCheck != null) {
            { lPos, sPos, host ->
                val cacheKey = host?.id ?: "global"
                queryThrottledOcclusion(cacheKey, lPos, sPos, host ?: listenerNode ?: sounds.first(), occlusionCheck)
            }
        } else null

        val dspSnapshots = AudioGraphCollector.collectDspSnapshots(
            sounds = sounds,
            root = root,
            listenerPos = effectivePos,
            occlusionCheck = throttledOccl,
            preIndexedEmitters = audioEmitters,
            preIndexedWires = audioWires
        )
        if (dspSnapshots.isNotEmpty()) {
            dspMixer.startIfNeeded()
        }
        dspMixer.updateScene(effectivePos, cameraRight, listenerVel, dspSnapshots)

        for (sound in sounds) {
            if (!sound.soundPlaying || sound.soundId.isBlank()) {
                players[sound.id]?.let { mp ->
                    runCatching { if (mp.isPlaying) mp.pause() }
                }
                continue
            }
            if (failedSoundIds.contains(sound.id)) continue

            val file = assetManager.resolveAudioFile(sound.soundId) ?: continue
            val mp = players[sound.id] ?: createMediaPlayer(sound, file)
            if (mp == null) {
                failedSoundIds.add(sound.id)
                continue
            }

            val groupVol = sound.soundGroup?.soundVolume ?: 1f
            val pitchFx = (sound.children + sound.soundGroup?.children.orEmpty()).firstOrNull {
                it.lightEnabled && (it.className == "PitchShiftSoundEffect" || it.className == "AudioPitchShifter")
            }
            val effectiveSpeed = (sound.soundPlaybackSpeed * (pitchFx?.pitchShiftOctave ?: 1f)).coerceIn(0.25f, 3f)
            val hostPart = sound.parent?.takeIf { it.isBasePart }
            val (leftVol, rightVol) = if (hostPart != null) {
                val toSrc = hostPart.cframe.position - effectivePos
                val dist = toSrc.length()
                val maxD = sound.rollOffMaxDistance.coerceAtLeast(10f)
                val baseGain = (1f - (dist / maxD)).coerceIn(0f, 1f) * sound.soundVolume * groupVol * masterVolume
                if (dist >= maxD || baseGain <= 0.005f) {
                    0f to 0f
                } else {
                    val occl = queryThrottledOcclusion(sound.id, effectivePos, hostPart.cframe.position, hostPart, occlusionCheck)
                    val atten = baseGain * (1f - occl * 0.65f)
                    val dir = if (dist > 0.05f) toSrc / dist else Vec3.ZERO
                    val pan = dir.dot(cameraRight).coerceIn(-1f, 1f)
                    val l = (atten * (1f - pan * 0.5f)).coerceIn(0f, 1f)
                    val r = (atten * (1f + pan * 0.5f)).coerceIn(0f, 1f)
                    l to r
                }
            } else {
                val v = (sound.soundVolume * groupVol * masterVolume).coerceIn(0f, 1f)
                v to v
            }
            runCatching {
                mp.setVolume(leftVol, rightVol)
                mp.isLooping = sound.soundLooped
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && (effectiveSpeed != 1f || kotlin.math.abs(mp.playbackParams.speed - effectiveSpeed) > 0.05f)) {
                    val params = mp.playbackParams
                    if (kotlin.math.abs(params.speed - effectiveSpeed) > 0.05f) {
                        mp.playbackParams = params.setSpeed(effectiveSpeed)
                    }
                }
                if (!mp.isPlaying) {
                    mp.start()
                }
            }
        }
    }

    fun playSoundNow(sound: RbxInstance) {
        sound.soundPlaying = true
        val file = assetManager.resolveAudioFile(sound.soundId)
        if (file == null) {
            // Subtle click/chime fallback when a SoundId hasn't finished downloading or is offline
            playClick()
            return
        }
        val mp = players[sound.id] ?: createMediaPlayer(sound, file) ?: return
        val vol = (sound.soundVolume * masterVolume).coerceIn(0f, 1f)
        runCatching {
            mp.setVolume(vol, vol)
            mp.isLooping = sound.soundLooped
            mp.seekTo(0)
            mp.start()
        }
    }

    fun stopSound(sound: RbxInstance) {
        sound.soundPlaying = false
        players[sound.id]?.let { mp ->
            runCatching {
                if (mp.isPlaying) mp.pause()
                mp.seekTo(0)
            }
        }
    }

    fun pauseSound(sound: RbxInstance) {
        sound.soundPlaying = false
        players[sound.id]?.let { mp ->
            runCatching { if (mp.isPlaying) mp.pause() }
        }
    }

    private fun createMediaPlayer(sound: RbxInstance, file: File): MediaPlayer? {
        return runCatching {
            val mp = MediaPlayer()
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            mp.setDataSource(file.absolutePath)
            mp.isLooping = sound.soundLooped
            mp.prepare()
            mp.setOnCompletionListener {
                if (!sound.soundLooped) sound.soundPlaying = false
            }
            players[sound.id] = mp
            mp
        }.getOrNull()
    }

    private fun computeSpatialGain(sound: RbxInstance, cameraPos: Vec3): Float {
        val parent = sound.parent
        if (parent != null && parent.isBasePart) {
            val dist = (parent.cframe.position - cameraPos).length()
            val maxD = sound.rollOffMaxDistance.coerceAtLeast(10f)
            if (dist >= maxD) return 0f
            return (1f - (dist / maxD)).coerceIn(0f, 1f)
        }
        return 1f
    }

    fun playFootstep() = playPcmAsync(footstepSamples, 0.25f)
    fun playJump() = playPcmAsync(jumpSamples, 0.35f)
    fun playLand() = playPcmAsync(landSamples, 0.3f)
    fun playDeath() = playPcmAsync(deathSamples, 0.45f)
    fun playClick() = playPcmAsync(clickSamples, 0.28f)

    private fun playPcmAsync(samples: ShortArray, baseGain: Float) {
        if (isPaused || masterVolume <= 0.01f) return
        val gain = (baseGain * masterVolume).coerceIn(0f, 1f)
        sfxExecutor.execute {
            runCatching {
                val sampleRate = 22050
                val minBuf = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                val byteLen = (samples.size * 2).coerceAtLeast(minBuf)
                val track = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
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
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                .build()
                        )
                        .setTransferMode(AudioTrack.MODE_STATIC)
                        .setBufferSizeInBytes(byteLen)
                        .build()
                } else {
                    @Suppress("DEPRECATION")
                    AudioTrack(
                        AudioManager.STREAM_MUSIC,
                        sampleRate,
                        AudioFormat.CHANNEL_OUT_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        byteLen,
                        AudioTrack.MODE_STATIC
                    )
                }
                val scaled = ShortArray(samples.size) { i ->
                    (samples[i] * gain).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                }
                track.write(scaled, 0, scaled.size)
                track.play()
                Thread.sleep((samples.size * 1000L) / sampleRate + 20L)
                track.stop()
                track.release()
            }
        }
    }

    fun release() {
        dspMixer.release()
        players.values.forEach { mp ->
            runCatching {
                if (mp.isPlaying) mp.stop()
                mp.release()
            }
        }
        players.clear()
        sfxExecutor.shutdownNow()
    }

    private fun buildFootstepPcm(): ShortArray {
        val n = (22050 * 0.055f).toInt()
        return ShortArray(n) { i ->
            val t = i / 22050.0
            val env = exp(-t * 65.0)
            val wave = sin(2.0 * PI * 145.0 * t) * 0.65 + sin(2.0 * PI * 320.0 * t) * 0.35
            (wave * env * 14000.0).toInt().toShort()
        }
    }

    private fun buildJumpPcm(): ShortArray {
        val n = (22050 * 0.14f).toInt()
        return ShortArray(n) { i ->
            val t = i / 22050.0
            val freq = 260.0 + t * 1800.0
            val env = exp(-t * 14.0)
            (sin(2.0 * PI * freq * t) * env * 12000.0).toInt().toShort()
        }
    }

    private fun buildLandPcm(): ShortArray {
        val n = (22050 * 0.08f).toInt()
        return ShortArray(n) { i ->
            val t = i / 22050.0
            val env = exp(-t * 48.0)
            (sin(2.0 * PI * 95.0 * t) * env * 16000.0).toInt().toShort()
        }
    }

    private fun buildDeathPcm(): ShortArray {
        // Classic retro descending oof-like chime
        val n = (22050 * 0.32f).toInt()
        return ShortArray(n) { i ->
            val t = i / 22050.0
            val freq = 340.0 - t * 420.0
            val env = exp(-t * 7.0)
            val s = sin(2.0 * PI * freq.coerceAtLeast(110.0) * t) + 0.35 * sin(4.0 * PI * freq.coerceAtLeast(110.0) * t)
            (s * env * 12000.0).toInt().toShort()
        }
    }

    private fun buildClickPcm(): ShortArray {
        val n = (22050 * 0.045f).toInt()
        return ShortArray(n) { i ->
            val t = i / 22050.0
            val env = exp(-t * 75.0)
            (sin(2.0 * PI * 680.0 * t) * env * 11000.0).toInt().toShort()
        }
    }
}
