package com.example.rbx.engine

import android.graphics.Bitmap
import android.opengl.GLES30
import android.opengl.GLUtils
import com.example.rbx.model.CFrame
import com.example.rbx.model.Color3
import com.example.rbx.model.LightingSettings
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.Vec3
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

object ViewportFrameTextureCache {
    val bitmaps = androidx.compose.runtime.mutableStateMapOf<String, Bitmap>()
}

data class RenderTelemetry(
    val fps: Int = 0,
    val drawCalls: Int = 0,
    val partCount: Int = 0,
    val visibleParts: Int = 0,
    val frameMs: Float = 0f,
    val physicsMs: Float = 0f,
    val luauMs: Float = 0f,
    val audioMs: Float = 0f,
    val snapshotMs: Float = 0f,
    val glMs: Float = 0f,
    val hitchCount: Int = 0,
    val lastHitchMs: Float = 0f
)

/**
 * Manages GPU FBO render targets, texture uploads, skybox/procedural cubemaps,
 * ViewportFrame offscreen rendering, and sun lighting math for RbxGLRenderer.
 */
internal class RbxRendererTargets(
    private val controller: EngineController
) {
    val glTextures = GpuTextureLruCache()
    var supportsEtc2 = true
        private set

    var skyboxCubeTex = 0
        private set
    private var skyboxKey = ""
    var proceduralSkyCubeTex = 0
        private set
    private var proceduralCubeDayBand = -1

    // Sun Shadow Map FBO
    var shadowFbo = 0
        private set
    var shadowTex = 0
        private set
    val shadowSize = 1024

    // Dynamic Light 2x2 Shadow Atlas FBO (top 4 active lights -> 256x256 per quadrant)
    var spotShadowFbo = 0
        private set
    var spotShadowTex = 0
        private set
    val spotAtlasSize = 512

    // Offscreen Post-FX FBO (Bloom + DepthOfField) with Depth24_Stencil8
    var postFbo = 0
        private set
    var postColorTex = 0
        private set
    var postDepthStencilTex = 0
        private set
    private var postFboW = 0
    private var postFboH = 0

    // Offscreen ViewportFrame FBO (256x256)
    var vpFbo = 0
        private set
    private var vpColorTex = 0
    private var vpDepthRbo = 0
    private val vpSize = 256
    private var vpPixelBuf: ByteBuffer? = null

    // Scene Color Texture for Screen-Space Refraction (Glass / Water)
    var sceneColorTex = 0
        private set
    private var sceneColorW = 0
    private var sceneColorH = 0

    var lightTileTex = 0
        private set

    fun initAll() {
        initShadowFbos()
        initViewportFrameFbo()
        initLightTileTex()
        supportsEtc2 = queryEtc2Support()
    }

    fun configureTextureBudget(quality: GraphicsQuality) {
        val profile = controller.assetManager.memoryProfile
        val baseBytes = profile.glTextureCacheBytes
        val baseEntries = profile.glTextureMaxEntries
        when (quality) {
            GraphicsQuality.LOW -> {
                glTextures.maxBytes = baseBytes.coerceAtMost(32L * 1024L * 1024L)
                glTextures.maxEntries = baseEntries.coerceAtMost(96)
            }
            GraphicsQuality.MEDIUM -> {
                glTextures.maxBytes = (baseBytes * 2L).coerceAtMost(64L * 1024L * 1024L)
                glTextures.maxEntries = (baseEntries * 2).coerceAtMost(192)
            }
            GraphicsQuality.HIGH -> {
                glTextures.maxBytes = (baseBytes * 3L).coerceAtMost(128L * 1024L * 1024L)
                glTextures.maxEntries = (baseEntries * 3).coerceAtMost(384)
            }
        }
    }

    fun trimGlTextures() {
        glTextures.clear()
        if (postFbo != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(postFbo), 0)
            postFbo = 0
        }
        if (postColorTex != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(postColorTex), 0)
            postColorTex = 0
        }
        if (postDepthStencilTex != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(postDepthStencilTex), 0)
            postDepthStencilTex = 0
        }
        postFboW = 0
        postFboH = 0
    }

    private fun initLightTileTex() {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        lightTileTex = ids[0]
        if (lightTileTex == 0) return
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, lightTileTex)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
            ScreenTileLightGrid.TEX_WIDTH, ScreenTileLightGrid.TEX_HEIGHT,
            0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    private fun queryEtc2Support(): Boolean {
        val countArr = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_NUM_COMPRESSED_TEXTURE_FORMATS, countArr, 0)
        val count = countArr[0]
        if (count <= 0) return true // Mandatory in OpenGL ES 3.0 core
        val fmts = IntArray(count)
        GLES30.glGetIntegerv(GLES30.GL_COMPRESSED_TEXTURE_FORMATS, fmts, 0)
        var hasRgb = false
        var hasRgba = false
        for (f in fmts) {
            if (f == Etc2Compressor.GL_COMPRESSED_RGB8_ETC2) hasRgb = true
            if (f == Etc2Compressor.GL_COMPRESSED_RGBA8_ETC2_EAC) hasRgba = true
        }
        return hasRgb && hasRgba
    }

    fun resolveSkyboxCubemap(lighting: LightingSettings): Int {
        val urls = listOf(lighting.skyRt, lighting.skyLf, lighting.skyUp, lighting.skyDn, lighting.skyBk, lighting.skyFt)
        if (urls.all { it.isBlank() }) return 0
        val key = urls.joinToString("|")
        val bitmaps = urls.map { u ->
            val id = controller.assetManager.normalizeLookupKey(u)
            id?.let {
                val bmp = controller.assetManager.decodedBitmaps[it]
                if (bmp == null) {
                    controller.assetManager.requestReloadFromCache(it)
                }
                bmp
            }
        }
        val readyCount = bitmaps.count { it != null && !it.isRecycled }
        if (readyCount == 0) return 0
        if (skyboxCubeTex != 0 && skyboxKey == key) return skyboxCubeTex

        if (skyboxCubeTex == 0) {
            val ids = IntArray(1)
            GLES30.glGenTextures(1, ids, 0)
            skyboxCubeTex = ids[0]
        }
        if (skyboxCubeTex == 0) return 0

        val fallback = bitmaps.first { it != null && !it.isRecycled }!!
        val cubeTargets = intArrayOf(
            GLES30.GL_TEXTURE_CUBE_MAP_POSITIVE_X,
            GLES30.GL_TEXTURE_CUBE_MAP_NEGATIVE_X,
            GLES30.GL_TEXTURE_CUBE_MAP_POSITIVE_Y,
            GLES30.GL_TEXTURE_CUBE_MAP_NEGATIVE_Y,
            GLES30.GL_TEXTURE_CUBE_MAP_POSITIVE_Z,
            GLES30.GL_TEXTURE_CUBE_MAP_NEGATIVE_Z
        )
        GLES30.glBindTexture(GLES30.GL_TEXTURE_CUBE_MAP, skyboxCubeTex)
        for (i in 0 until 6) {
            val faceBmp = bitmaps[i]?.takeIf { !it.isRecycled } ?: fallback
            GLUtils.texImage2D(cubeTargets[i], 0, faceBmp, 0)
        }
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_CUBE_MAP, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_CUBE_MAP, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_CUBE_MAP, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_CUBE_MAP, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_CUBE_MAP, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_CUBE_MAP, 0)
        if (readyCount == 6) skyboxKey = key
        return skyboxCubeTex
    }

    fun resolveGlTexture(rawUrl: String, glFrameIndex: Int): Int {
        if (rawUrl.isBlank()) return 0
        val assetMgr = controller.assetManager
        val id = assetMgr.normalizeLookupKey(rawUrl) ?: return 0
        val qualityGen = assetMgr.textureQualityGeneration

        val cached = glTextures.getEntry(id, glFrameIndex)
        if (cached != null && cached.qualityGeneration == qualityGen) {
            return cached.texId
        }

        // Prefer background-prepared mip chain / ETC2 compressed buffers
        val prepared = assetMgr.preparedTextures[id]
        if (prepared != null) {
            val uploaded = uploadPreparedTexture(prepared)
            if (uploaded != 0) {
                glTextures.put(id, uploaded, prepared.totalBytes, qualityGen, glFrameIndex)
                return uploaded
            }
        }

        val bmp = assetMgr.decodedBitmaps[id]
        if (bmp != null && !bmp.isRecycled) {
            val texId = uploadBitmapTexture(bmp)
            if (texId != 0) {
                val estBytes = (bmp.width.toLong() * bmp.height.toLong() * 4L * 4L) / 3L
                glTextures.put(id, texId, estBytes, qualityGen, glFrameIndex)
                return texId
            }
        }

        // If a lower-res GL texture exists while higher-res reload runs asynchronously, keep displaying it
        assetMgr.requestReloadFromCache(id)
        return cached?.texId ?: 0
    }

    private fun uploadPreparedTexture(prepared: PreparedTextureData): Int {
        if (prepared.mipLevels.isEmpty()) return 0
        val useCompressed = prepared.compressedFormat != 0 && supportsEtc2
        if (prepared.compressedFormat != 0 && !supportsEtc2) {
            val bmp = controller.assetManager.decodedBitmaps[prepared.assetId] ?: return 0
            return uploadBitmapTexture(bmp)
        }
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        val tex = ids[0]
        if (tex == 0) return 0

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAX_LEVEL, prepared.mipLevels.size - 1)

        for ((level, mip) in prepared.mipLevels.withIndex()) {
            val buf = mip.data.duplicate()
            buf.position(0)
            if (useCompressed) {
                GLES30.glCompressedTexImage2D(
                    GLES30.GL_TEXTURE_2D,
                    level,
                    prepared.compressedFormat,
                    mip.width,
                    mip.height,
                    0,
                    mip.byteSize,
                    buf
                )
            } else {
                GLES30.glTexImage2D(
                    GLES30.GL_TEXTURE_2D,
                    level,
                    GLES30.GL_RGBA,
                    mip.width,
                    mip.height,
                    0,
                    GLES30.GL_RGBA,
                    GLES30.GL_UNSIGNED_BYTE,
                    buf
                )
            }
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        return tex
    }

    private fun uploadBitmapTexture(bitmap: Bitmap): Int {
        if (bitmap.isRecycled) return 0
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        val tex = ids[0]
        if (tex == 0) return 0
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_REPEAT)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        return tex
    }

    private fun initShadowFbos() {
        val fbos = IntArray(2)
        val texs = IntArray(2)
        GLES30.glGenFramebuffers(2, fbos, 0)
        GLES30.glGenTextures(2, texs, 0)

        // Sun shadow FBO
        shadowFbo = fbos[0]
        shadowTex = texs[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadowTex)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_DEPTH_COMPONENT24,
            shadowSize, shadowSize, 0, GLES30.GL_DEPTH_COMPONENT, GLES30.GL_UNSIGNED_INT, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, shadowFbo)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT, GLES30.GL_TEXTURE_2D, shadowTex, 0
        )
        GLES30.glDrawBuffers(1, intArrayOf(GLES30.GL_NONE), 0)
        GLES30.glReadBuffer(GLES30.GL_NONE)

        // Dynamic light 2x2 shadow atlas FBO
        spotShadowFbo = fbos[1]
        spotShadowTex = texs[1]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, spotShadowTex)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_DEPTH_COMPONENT24,
            spotAtlasSize, spotAtlasSize, 0, GLES30.GL_DEPTH_COMPONENT, GLES30.GL_UNSIGNED_INT, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, spotShadowFbo)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT, GLES30.GL_TEXTURE_2D, spotShadowTex, 0
        )
        GLES30.glDrawBuffers(1, intArrayOf(GLES30.GL_NONE), 0)
        GLES30.glReadBuffer(GLES30.GL_NONE)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    fun ensureSceneColorTexture(viewWidth: Int, viewHeight: Int): Boolean {
        if (viewWidth <= 0 || viewHeight <= 0) return false
        if (sceneColorTex != 0 && sceneColorW == viewWidth && sceneColorH == viewHeight) return true
        if (sceneColorTex != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(sceneColorTex), 0)
            sceneColorTex = 0
        }
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        sceneColorTex = ids[0]
        if (sceneColorTex == 0) return false
        sceneColorW = viewWidth
        sceneColorH = viewHeight
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sceneColorTex)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA,
            sceneColorW, sceneColorH, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        return true
    }

    fun ensureProceduralSkyCubemap(sunElev: Float): Int {
        val band = when {
            sunElev < -0.08f -> 0
            sunElev < 0.15f -> 1
            else -> 2
        }
        if (proceduralSkyCubeTex != 0 && proceduralCubeDayBand == band) return proceduralSkyCubeTex
        if (proceduralSkyCubeTex == 0) {
            val ids = IntArray(1)
            GLES30.glGenTextures(1, ids, 0)
            proceduralSkyCubeTex = ids[0]
        }
        if (proceduralSkyCubeTex == 0) return 0
        proceduralCubeDayBand = band
        val topRgb = when (band) {
            0 -> intArrayOf(10, 16, 42)
            1 -> intArrayOf(75, 110, 185)
            else -> intArrayOf(65, 138, 232)
        }
        val horRgb = when (band) {
            0 -> intArrayOf(25, 35, 65)
            1 -> intArrayOf(240, 138, 86)
            else -> intArrayOf(178, 212, 245)
        }
        val gndRgb = when (band) {
            0 -> intArrayOf(12, 14, 22)
            1 -> intArrayOf(58, 52, 54)
            else -> intArrayOf(82, 92, 102)
        }
        val sz = 16
        val buf = ByteBuffer.allocateDirect(sz * sz * 4)
        val targets = intArrayOf(
            GLES30.GL_TEXTURE_CUBE_MAP_POSITIVE_X,
            GLES30.GL_TEXTURE_CUBE_MAP_NEGATIVE_X,
            GLES30.GL_TEXTURE_CUBE_MAP_POSITIVE_Y,
            GLES30.GL_TEXTURE_CUBE_MAP_NEGATIVE_Y,
            GLES30.GL_TEXTURE_CUBE_MAP_POSITIVE_Z,
            GLES30.GL_TEXTURE_CUBE_MAP_NEGATIVE_Z
        )
        GLES30.glBindTexture(GLES30.GL_TEXTURE_CUBE_MAP, proceduralSkyCubeTex)
        for (face in 0 until 6) {
            buf.clear()
            for (y in 0 until sz) {
                val fy = 1f - (y.toFloat() / (sz - 1)) * 2f
                val dirY = when (face) {
                    2 -> 1f
                    3 -> -1f
                    else -> fy
                }
                val (r, g, b) = when {
                    dirY >= 0f -> {
                        val t = dirY.coerceIn(0f, 1f)
                        Triple(
                            (horRgb[0] + (topRgb[0] - horRgb[0]) * t).toInt(),
                            (horRgb[1] + (topRgb[1] - horRgb[1]) * t).toInt(),
                            (horRgb[2] + (topRgb[2] - horRgb[2]) * t).toInt()
                        )
                    }
                    else -> {
                        val t = (-dirY).coerceIn(0f, 1f)
                        Triple(
                            (horRgb[0] + (gndRgb[0] - horRgb[0]) * t).toInt(),
                            (horRgb[1] + (gndRgb[1] - horRgb[1]) * t).toInt(),
                            (horRgb[2] + (gndRgb[2] - horRgb[2]) * t).toInt()
                        )
                    }
                }
                for (x in 0 until sz) {
                    buf.put(r.toByte()); buf.put(g.toByte()); buf.put(b.toByte()); buf.put((-1).toByte())
                }
            }
            buf.flip()
            GLES30.glTexImage2D(targets[face], 0, GLES30.GL_RGBA, sz, sz, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        }
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_CUBE_MAP, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_CUBE_MAP, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_CUBE_MAP, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_CUBE_MAP, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_CUBE_MAP, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_CUBE_MAP, 0)
        return proceduralSkyCubeTex
    }

    fun ensurePostFxFbo(viewWidth: Int, viewHeight: Int): Boolean {
        if (viewWidth <= 0 || viewHeight <= 0) return false
        if (postFbo != 0 && postFboW == viewWidth && postFboH == viewHeight) return true
        if (postFbo != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(postFbo), 0)
        if (postColorTex != 0) GLES30.glDeleteTextures(1, intArrayOf(postColorTex), 0)
        if (postDepthStencilTex != 0) GLES30.glDeleteTextures(1, intArrayOf(postDepthStencilTex), 0)
        postFboW = viewWidth
        postFboH = viewHeight
        val fbos = IntArray(1); val texs = IntArray(2)
        GLES30.glGenFramebuffers(1, fbos, 0)
        GLES30.glGenTextures(2, texs, 0)
        postFbo = fbos[0]; postColorTex = texs[0]; postDepthStencilTex = texs[1]

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, postColorTex)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, postFboW, postFboH, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, postDepthStencilTex)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_DEPTH24_STENCIL8,
            postFboW, postFboH, 0, GLES30.GL_DEPTH_STENCIL, GLES30.GL_UNSIGNED_INT_24_8, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, postFbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, postColorTex, 0)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_STENCIL_ATTACHMENT, GLES30.GL_TEXTURE_2D, postDepthStencilTex, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        return true
    }

    private fun initViewportFrameFbo() {
        val fbos = IntArray(1); val texs = IntArray(1); val rbos = IntArray(1)
        GLES30.glGenFramebuffers(1, fbos, 0)
        GLES30.glGenTextures(1, texs, 0)
        GLES30.glGenRenderbuffers(1, rbos, 0)
        vpFbo = fbos[0]; vpColorTex = texs[0]; vpDepthRbo = rbos[0]

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, vpColorTex)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, vpSize, vpSize, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)

        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, vpDepthRbo)
        GLES30.glRenderbufferStorage(GLES30.GL_RENDERBUFFER, GLES30.GL_DEPTH_COMPONENT16, vpSize, vpSize)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, vpFbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, vpColorTex, 0)
        GLES30.glFramebufferRenderbuffer(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT, GLES30.GL_RENDERBUFFER, vpDepthRbo)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, 0)
    }

    fun renderViewportFramesOffscreen(
        wShader: WorldShaderProgram,
        frames: List<RbxInstance>,
        viewportFrameParts: Map<String, List<RbxInstance>>,
        lighting: LightingSettings,
        drawPart: (WorldShaderProgram, RbxInstance) -> Unit
    ) {
        val vpProj = FloatArray(16)
        val vpView = FloatArray(16)
        val vpViewProj = FloatArray(16)
        val pBuf = vpPixelBuf ?: ByteBuffer.allocateDirect(vpSize * vpSize * 4)
            .order(ByteOrder.nativeOrder()).also { vpPixelBuf = it }

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, vpFbo)
        GLES30.glViewport(0, 0, vpSize, vpSize)

        for (vf in frames.take(4)) {
            val parts = viewportFrameParts[vf.id].orEmpty()
            if (parts.isEmpty()) continue
            val cam = vf.currentCamera
            var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var minZ = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
            for (p in parts) {
                val pos = p.cframe.position
                val r = p.cachedBoundingRadius
                minX = kotlin.math.min(minX, pos.x - r); minY = kotlin.math.min(minY, pos.y - r); minZ = kotlin.math.min(minZ, pos.z - r)
                maxX = kotlin.math.max(maxX, pos.x + r); maxY = kotlin.math.max(maxY, pos.y + r); maxZ = kotlin.math.max(maxZ, pos.z + r)
            }
            val center = Vec3((minX + maxX) * 0.5f, (minY + maxY) * 0.5f, (minZ + maxZ) * 0.5f)
            val span = Vec3(maxX - minX, maxY - minY, maxZ - minZ).length().coerceAtLeast(4f)
            val eye = cam?.cframe?.position ?: (center + Vec3(span * 0.7f, span * 0.45f, span * 0.95f))
            val target = if (cam != null) eye + cam.cframe.lookVector * 10f else center
            val fov = cam?.lightAngle?.coerceIn(20f, 110f) ?: 60f

            Math3D.perspective(fov, 1f, 0.2f, 500f, vpProj)
            Math3D.lookAt(eye, target, Vec3.UP, vpView)
            Math3D.multiply(vpProj, vpView, vpViewProj)

            GLES30.glClearColor(0f, 0f, 0f, 0f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

            GLES30.glUseProgram(wShader.programId)
            GLES30.glUniformMatrix4fv(wShader.uViewProj, 1, false, vpViewProj, 0)
            GLES30.glUniform3f(wShader.uCameraPos, eye.x, eye.y, eye.z)
            GLES30.glUniform3f(wShader.uSunDir, 0.45f, 0.8f, 0.35f)
            GLES30.glUniform3f(wShader.uSunColor, 1f, 0.96f, 0.9f)
            GLES30.glUniform3f(wShader.uAmbientColor, 0.45f, 0.48f, 0.54f)
            GLES30.glUniform3f(wShader.uOutdoorAmbient, 0.62f, 0.65f, 0.72f)
            GLES30.glUniform3f(wShader.uFogColor, 0f, 0f, 0f)
            GLES30.glUniform1f(wShader.uFogStart, 800f)
            GLES30.glUniform1f(wShader.uFogEnd, 1200f)
            GLES30.glUniform1i(wShader.uShadowEnabled, 0)
            GLES30.glUniform1i(wShader.uStudsEnabled, 0)
            GLES30.glUniform1i(wShader.uLightCount, 0)
            GLES30.glUniform1i(wShader.uHasLightGrid, 0)
            GLES30.glUniform1i(wShader.uStaticBatch, 0)
            GLES30.glUniform1i(wShader.uHasEnvCube, 0)
            GLES30.glUniform1f(wShader.uEnvSpecularScale, lighting.environmentSpecularScale)
            GLES30.glUniform1f(wShader.uBloomIntensity, 0f)
            GLES30.glUniform1f(wShader.uAtmoDensity, 0f)
            GLES30.glUniform1f(wShader.uBlurSize, 0f)
            GLES30.glUniform3f(wShader.uTintColor, 1f, 1f, 1f)
            GLES30.glUniform1f(wShader.uSaturation, 0f)
            GLES30.glUniform1f(wShader.uContrast, 0f)
            GLES30.glUniform1f(wShader.uColorBrightness, 0f)
            for (part in parts) {
                drawPart(wShader, part)
            }

            pBuf.clear()
            GLES30.glReadPixels(0, 0, vpSize, vpSize, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pBuf)
            val bmp = Bitmap.createBitmap(vpSize, vpSize, Bitmap.Config.ARGB_8888)
            val rowStride = vpSize * 4
            val flipped = ByteBuffer.allocateDirect(rowStride * vpSize).order(ByteOrder.nativeOrder())
            val row = ByteArray(rowStride)
            for (y in 0 until vpSize) {
                pBuf.position((vpSize - 1 - y) * rowStride)
                pBuf.get(row)
                flipped.put(row)
            }
            flipped.flip()
            bmp.copyPixelsFromBuffer(flipped)
            ViewportFrameTextureCache.bitmaps[vf.id] = bmp
        }

        GLES30.glClearColor(0.05f, 0.08f, 0.14f, 1f)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    fun computeSunDirection(clockTime: Float, latDeg: Float): Vec3 {
        val hourAngle = ((clockTime - 12f) / 24f) * (2f * PI.toFloat())
        val latRad = latDeg * (PI.toFloat() / 180f)
        val y = cos(hourAngle) * cos(latRad * 0.45f)
        val x = sin(hourAngle)
        val z = -sin(latRad * 0.45f) * 0.6f
        val len = sqrt(x * x + y * y + z * z).coerceAtLeast(0.001f)
        return Vec3(x / len, y / len, z / len)
    }

    fun computeSunColor(sunElev: Float, brightness: Float): Color3 {
        val day = ((sunElev + 0.1f) / 0.4f).coerceIn(0f, 1f)
        val warm = (1f - (sunElev / 0.35f).coerceIn(0f, 1f)) * day
        val scale = (0.18f + 0.82f * day) * (brightness.coerceIn(0.2f, 4f) * 0.5f)
        return Color3(
            (1.0f * scale).coerceAtMost(1.8f),
            ((0.96f - 0.30f * warm) * scale).coerceAtMost(1.8f),
            ((0.90f - 0.52f * warm) * scale).coerceAtMost(1.8f)
        )
    }

    fun release() {
        glTextures.clear()
        if (skyboxCubeTex != 0) GLES30.glDeleteTextures(1, intArrayOf(skyboxCubeTex), 0)
        if (proceduralSkyCubeTex != 0) GLES30.glDeleteTextures(1, intArrayOf(proceduralSkyCubeTex), 0)
        if (shadowFbo != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(shadowFbo), 0)
        if (shadowTex != 0) GLES30.glDeleteTextures(1, intArrayOf(shadowTex), 0)
        if (spotShadowFbo != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(spotShadowFbo), 0)
        if (spotShadowTex != 0) GLES30.glDeleteTextures(1, intArrayOf(spotShadowTex), 0)
        if (postFbo != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(postFbo), 0)
        if (postColorTex != 0) GLES30.glDeleteTextures(1, intArrayOf(postColorTex), 0)
        if (postDepthStencilTex != 0) GLES30.glDeleteTextures(1, intArrayOf(postDepthStencilTex), 0)
        if (vpFbo != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(vpFbo), 0)
        if (vpColorTex != 0) GLES30.glDeleteTextures(1, intArrayOf(vpColorTex), 0)
        if (vpDepthRbo != 0) GLES30.glDeleteRenderbuffers(1, intArrayOf(vpDepthRbo), 0)
        if (sceneColorTex != 0) GLES30.glDeleteTextures(1, intArrayOf(sceneColorTex), 0)
        if (lightTileTex != 0) GLES30.glDeleteTextures(1, intArrayOf(lightTileTex), 0)
    }
}
