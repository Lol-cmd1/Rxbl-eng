package com.example.rbx.engine

import android.graphics.Bitmap
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import com.example.rbx.model.CFrame
import com.example.rbx.model.Color3
import com.example.rbx.model.PartShape
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxMaterial
import com.example.rbx.model.SurfaceType
import com.example.rbx.model.Vec3
import com.example.rbx.parser.DracoAndCsgDecoder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.min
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
 * Custom OpenGL ES 3.0 Renderer for .rbxl / .rbxlx environments.
 * Supports:
 * - Sun PCF Shadow Map + 2x2 Dynamic Light Shadow Atlas (SpotLight/SurfaceLight/PointLight)
 * - Sky Cubemap Specular IBL + Cook-Torrance GGX Fresnel PBR
 * - Stencil-masked 2-Pass Highlight Outlines (AlwaysOnTop / Occluded)
 * - Offscreen HDR Post-FX FBO (BloomEffect + DepthOfFieldEffect)
 * - GPU Vertex Skinning Matrix Palette (uBoneMatrices[32])
 * - Offscreen ViewportFrame GL FBO Render Target
 */
class RbxGLRenderer(
    private val controller: EngineController
) : GLSurfaceView.Renderer {

    private var worldShader: WorldShaderProgram? = null
    private var shadowShader: ShadowShaderProgram? = null
    private var skyShader: SkyShaderProgram? = null
    private var wireShader: WireframeShaderProgram? = null
    private var particleShader: ParticleShaderProgram? = null
    private var beamShader: BeamTrailShaderProgram? = null
    private var postFxShader: PostFxShaderProgram? = null
    private val meshLibrary = MeshLibrary()
    private val glTextures = GpuTextureLruCache()
    private var glFrameIndex = 0
    private var supportsEtc2 = true
    private var skyboxCubeTex = 0
    private var skyboxKey = ""
    private var proceduralSkyCubeTex = 0
    private var proceduralCubeDayBand = -1

    // Sun Shadow Map FBO
    private var shadowFbo = 0
    private var shadowTex = 0
    private val shadowSize = 1024

    // Dynamic Light 2x2 Shadow Atlas FBO (top 4 active lights -> 256x256 per quadrant)
    private var spotShadowFbo = 0
    private var spotShadowTex = 0
    private val spotAtlasSize = 512

    // Offscreen Post-FX FBO (Bloom + DepthOfField) with Depth24_Stencil8
    private var postFbo = 0
    private var postColorTex = 0
    private var postDepthStencilTex = 0
    private var postFboW = 0
    private var postFboH = 0

    // Offscreen ViewportFrame FBO (256x256)
    private var vpFbo = 0
    private var vpColorTex = 0
    private var vpDepthRbo = 0
    private val vpSize = 256
    private var vpFrameTick = 0
    private var vpPixelBuf: ByteBuffer? = null

    // Scene Color Texture for Screen-Space Refraction (Glass / Water)
    private var sceneColorTex = 0
    private var sceneColorW = 0
    private var sceneColorH = 0

    private var viewWidth = 1
    private var viewHeight = 1

    private val projMatrix = FloatArray(16)
    private val viewMatrix = FloatArray(16)
    private val viewProjMatrix = FloatArray(16)
    private val invViewProjMatrix = FloatArray(16)
    private val viewProjNoTrans = FloatArray(16)
    private val lightProjMatrix = FloatArray(16)
    private val lightViewMatrix = FloatArray(16)
    private val lightViewProjMatrix = FloatArray(16)
    private val dynProjMatrix = FloatArray(16)
    private val dynViewMatrix = FloatArray(16)
    private val dynViewProjMatrix = FloatArray(16)
    private val lightShadowMatrices = FloatArray(4 * 16)
    private val modelMatrix = FloatArray(16)
    private val identityMatrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }

    private val lightPosRange = FloatArray(ScreenTileLightGrid.MAX_SCENE_LIGHTS * 4)
    private val lightColorBright = FloatArray(ScreenTileLightGrid.MAX_SCENE_LIGHTS * 4)
    private val lightDirCone = FloatArray(ScreenTileLightGrid.MAX_SCENE_LIGHTS * 4)
    private val tileLightGrid = ScreenTileLightGrid()
    private var lightTileTex = 0

    // Reusable instance batching buffers (24 floats/instance)
    private var instanceScratch = FloatArray(24 * 64)
    private val instanceBatches = HashMap<InstanceBatchKey, BatchGroup>()
    private val nonBatchableParts = ArrayList<RbxInstance>()
    private val activeStaticChunkKeys = HashSet<String>()
    private val drawnStaticChunkIds = HashSet<Int>()
    private val excludedStaticChunkIds = HashSet<Int>()
    private val readyStaticChunkMeshes = ArrayList<MeshLibrary.GpuMesh>()

    private class BatchGroup(
        val key: InstanceBatchKey,
        val gpuMesh: MeshLibrary.GpuMesh,
        val boundsCenter: Vec3,
        val boundsSize: Vec3,
        val hasBoundsScale: Boolean
    ) {
        val parts = ArrayList<RbxInstance>()
    }

    private var frameCounter = 0
    private var lastFpsTimestampNs = System.nanoTime()
    private var lastFrameNs = System.nanoTime()
    private var elapsedSec = 0f

    private val bonePaletteScratch = FloatArray(32 * 16)
    private val highlightedQueue = ArrayList<Pair<RbxInstance, HighlightRenderInfo>>()

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_CULL_FACE)
        GLES30.glCullFace(GLES30.GL_BACK)
        GLES30.glClearColor(0.05f, 0.08f, 0.14f, 1f)

        worldShader = WorldShaderProgram()
        shadowShader = ShadowShaderProgram()
        skyShader = SkyShaderProgram()
        wireShader = WireframeShaderProgram()
        particleShader = ParticleShaderProgram()
        beamShader = BeamTrailShaderProgram()
        postFxShader = PostFxShaderProgram()
        meshLibrary.initAll()
        initShadowFbos()
        initViewportFrameFbo()
        initLightTileTex()
        supportsEtc2 = queryEtc2Support()
        val now = System.nanoTime()
        lastFrameNs = now
        lastFpsTimestampNs = now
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

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewWidth = width.coerceAtLeast(1)
        viewHeight = height.coerceAtLeast(1)
        GLES30.glViewport(0, 0, viewWidth, viewHeight)
    }

    override fun onDrawFrame(gl: GL10?) {
        glFrameIndex++
        when (controller.hudState.value.graphicsQuality) {
            GraphicsQuality.LOW -> {
                glTextures.maxBytes = 32L * 1024L * 1024L
                glTextures.maxEntries = 96
            }
            GraphicsQuality.MEDIUM -> {
                glTextures.maxBytes = 64L * 1024L * 1024L
                glTextures.maxEntries = 192
            }
            GraphicsQuality.HIGH -> {
                glTextures.maxBytes = 128L * 1024L * 1024L
                glTextures.maxEntries = 384
            }
        }
        val now = System.nanoTime()
        val dt = ((now - lastFrameNs) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.05f)
        lastFrameNs = now
        elapsedSec += dt

        controller.stepFrame(dt)

        val snapshot = controller.captureRenderSnapshot()
        val glStartNs = System.nanoTime()
        val wShader = worldShader ?: return
        val sShader = shadowShader ?: return
        val skShader = skyShader ?: return
        val wrShader = wireShader ?: return

        val aspect = viewWidth.toFloat() / viewHeight.toFloat()
        Math3D.perspective(snapshot.fovDeg, aspect, 0.4f, 2200f, projMatrix)
        Math3D.lookAt(snapshot.cameraPos, snapshot.cameraTarget, Vec3.UP, viewMatrix)
        Math3D.multiply(projMatrix, viewMatrix, viewProjMatrix)
        Matrix.invertM(invViewProjMatrix, 0, viewProjMatrix, 0)
        controller.updateCameraMatrices(viewWidth, viewHeight, viewProjMatrix, invViewProjMatrix)

        // Render any visible ViewportFrame children offscreen into cached Bitmaps
        vpFrameTick++
        if (snapshot.viewportFrames.isNotEmpty() && vpFrameTick > 2 && (vpFrameTick % 4 == 2) && vpFbo != 0) {
            renderViewportFramesOffscreen(wShader, skShader, snapshot.viewportFrames, snapshot.lighting)
        }

        val terrainEngine = controller.place.terrainVoxelEngine
        val hasVoxelTerrain = terrainEngine.hasVoxels
        val terrainChunks = if (hasVoxelTerrain) terrainEngine.getChunkMeshes() else emptyList()
        val terrainRev = terrainEngine.meshVersion

        val sunDir = computeSunDirection(snapshot.lighting.clockTime, snapshot.lighting.geographicLatitude)
        val sunColor = computeSunColor(sunDir.y, snapshot.lighting.brightness)

        // 1a. Sun Directional Shadow Map Pass
        val shadowsEnabled = snapshot.shadowsEnabled && snapshot.lighting.globalShadows && sunDir.y > -0.05f
        if (shadowsEnabled && shadowFbo != 0) {
            val focus = snapshot.shadowFocus
            val sunEye = focus + sunDir * 160f
            Math3D.ortho(-110f, 110f, -110f, 110f, 10f, 340f, lightProjMatrix)
            Math3D.lookAt(sunEye, focus, Vec3.UP, lightViewMatrix)
            Math3D.multiply(lightProjMatrix, lightViewMatrix, lightViewProjMatrix)

            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, shadowFbo)
            GLES30.glViewport(0, 0, shadowSize, shadowSize)
            GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT)
            GLES30.glCullFace(GLES30.GL_FRONT)
            GLES30.glUseProgram(sShader.programId)
            GLES30.glUniformMatrix4fv(sShader.uLightViewProj, 1, false, lightViewProjMatrix, 0)

            for (part in snapshot.opaqueParts) {
                if (!part.castShadow) continue
                if (hasVoxelTerrain && isTerrainVoxelMarker(part)) continue
                val shadowRad = part.cachedBoundingRadius + 145f
                if ((part.cframe.position - focus).lengthSq() > shadowRad * shadowRad) continue
                val (gpuMesh, scale, offset) = resolvePartGeometry(part)
                val cf = if (offset != Vec3.ZERO) part.cframe * CFrame.fromTranslation(offset.x, offset.y, offset.z) else part.cframe
                cf.toGlMatrixColumnMajor(scale, modelMatrix)
                GLES30.glUniformMatrix4fv(sShader.uModel, 1, false, modelMatrix, 0)
                gpuMesh.draw()
            }
            if (terrainChunks.isNotEmpty()) {
                GLES30.glUniformMatrix4fv(sShader.uModel, 1, false, identityMatrix, 0)
                for (chunk in terrainChunks) {
                    if (chunk.solidIndices.isEmpty()) continue
                    if ((chunk.boundsCenter - focus).lengthSq() > (chunk.boundsRadius + 150f) * (chunk.boundsRadius + 150f)) continue
                    meshLibrary.getOrUpdateTerrainChunk("s_${chunk.chunkKey}", terrainRev, chunk.solidVertices, chunk.solidIndices)?.draw()
                }
            }
            if (snapshot.showAvatar) {
                for (limb in snapshot.avatarLimbs) {
                    limb.cframe.toGlMatrixColumnMajor(limb.size, modelMatrix)
                    GLES30.glUniformMatrix4fv(sShader.uModel, 1, false, modelMatrix, 0)
                    meshLibrary.meshFor(limb.shape).draw()
                }
            }
            GLES30.glCullFace(GLES30.GL_BACK)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        }

        // 1b. Dynamic PointLight / SpotLight / SurfaceLight 2x2 Shadow Atlas Pass
        val dynShadowCount = if (snapshot.shadowsEnabled && snapshot.lighting.globalShadows && spotShadowFbo != 0) {
            min(4, snapshot.dynamicLights.size)
        } else 0
        if (dynShadowCount > 0) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, spotShadowFbo)
            GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
            GLES30.glCullFace(GLES30.GL_FRONT)
            GLES30.glUseProgram(sShader.programId)
            val quadSize = spotAtlasSize / 2

            for (i in 0 until dynShadowCount) {
                val l = snapshot.dynamicLights[i]
                val qx = (i % 2) * quadSize
                val qy = (i / 2) * quadSize
                GLES30.glViewport(qx, qy, quadSize, quadSize)
                GLES30.glScissor(qx, qy, quadSize, quadSize)
                GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT)

                val aimDir = if (l.cosHalfAngle > -0.95f) {
                    l.dir.normalized()
                } else {
                    val toFocus = snapshot.shadowFocus - l.pos
                    if (toFocus.lengthSq() > 0.04f) toFocus.normalized() else Vec3(0f, -1f, 0f)
                }
                val upVec = if (abs(aimDir.y) > 0.94f) Vec3(0f, 0f, 1f) else Vec3.UP
                val fovDeg = if (l.cosHalfAngle > -0.95f) {
                    (2.0 * acos(l.cosHalfAngle.toDouble().coerceIn(-1.0, 1.0)) * 180.0 / PI * 1.15)
                        .toFloat().coerceIn(28f, 145f)
                } else {
                    115f
                }
                val farPlane = l.range.coerceAtLeast(4f)
                Math3D.perspective(fovDeg, 1f, 0.4f, farPlane, dynProjMatrix)
                Math3D.lookAt(l.pos, l.pos + aimDir * 10f, upVec, dynViewMatrix)
                Math3D.multiply(dynProjMatrix, dynViewMatrix, dynViewProjMatrix)
                System.arraycopy(dynViewProjMatrix, 0, lightShadowMatrices, i * 16, 16)

                GLES30.glUniformMatrix4fv(sShader.uLightViewProj, 1, false, dynViewProjMatrix, 0)
                for (part in snapshot.opaqueParts) {
                    if (!part.castShadow) continue
                    if (hasVoxelTerrain && isTerrainVoxelMarker(part)) continue
                    val reach = farPlane + part.cachedBoundingRadius
                    if ((part.cframe.position - l.pos).lengthSq() > reach * reach) continue
                    val (gpuMesh, scale, offset) = resolvePartGeometry(part)
                    val cf = if (offset != Vec3.ZERO) part.cframe * CFrame.fromTranslation(offset.x, offset.y, offset.z) else part.cframe
                    cf.toGlMatrixColumnMajor(scale, modelMatrix)
                    GLES30.glUniformMatrix4fv(sShader.uModel, 1, false, modelMatrix, 0)
                    gpuMesh.draw()
                }
                if (terrainChunks.isNotEmpty()) {
                    GLES30.glUniformMatrix4fv(sShader.uModel, 1, false, identityMatrix, 0)
                    for (chunk in terrainChunks) {
                        if (chunk.solidIndices.isEmpty()) continue
                        val reach = farPlane + chunk.boundsRadius
                        if ((chunk.boundsCenter - l.pos).lengthSq() > reach * reach) continue
                        meshLibrary.getOrUpdateTerrainChunk("s_${chunk.chunkKey}", terrainRev, chunk.solidVertices, chunk.solidIndices)?.draw()
                    }
                }
                if (snapshot.showAvatar) {
                    for (limb in snapshot.avatarLimbs) {
                        if ((limb.cframe.position - l.pos).lengthSq() > farPlane * farPlane) continue
                        limb.cframe.toGlMatrixColumnMajor(limb.size, modelMatrix)
                        GLES30.glUniformMatrix4fv(sShader.uModel, 1, false, modelMatrix, 0)
                        meshLibrary.meshFor(limb.shape).draw()
                    }
                }
            }
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
            GLES30.glCullFace(GLES30.GL_BACK)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        }

        // Main Pass: bind Post-FX FBO when Bloom or DepthOfField is active, else framebuffer 0
        val usePostFx = (snapshot.lighting.bloomIntensity > 0.02f || snapshot.lighting.dofEnabled) &&
            postFxShader != null && ensurePostFxFbo()
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, if (usePostFx) postFbo else 0)
        GLES30.glViewport(0, 0, viewWidth, viewHeight)
        GLES30.glClearStencil(0)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT or GLES30.GL_STENCIL_BUFFER_BIT)

        var drawCalls = 0

        // 2. Sky Dome + Optional Cubemap + Atmosphere
        val viewNoTrans = viewMatrix.copyOf()
        viewNoTrans[12] = 0f; viewNoTrans[13] = 0f; viewNoTrans[14] = 0f
        Math3D.multiply(projMatrix, viewNoTrans, viewProjNoTrans)

        val cubeTex = resolveSkyboxCubemap(snapshot.lighting)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glDepthMask(false)
        GLES30.glUseProgram(skShader.programId)
        GLES30.glUniformMatrix4fv(skShader.uViewProjNoTrans, 1, false, viewProjNoTrans, 0)
        GLES30.glUniform3f(skShader.uSunDir, sunDir.x, sunDir.y, sunDir.z)
        GLES30.glUniform1f(skShader.uClockTime, snapshot.lighting.clockTime)
        GLES30.glUniform3f(
            skShader.uFogColor,
            snapshot.lighting.fogColor.r,
            snapshot.lighting.fogColor.g,
            snapshot.lighting.fogColor.b
        )
        GLES30.glUniform1f(skShader.uAtmoDensity, snapshot.lighting.atmoDensity)
        GLES30.glUniform1f(skShader.uAtmoHaze, snapshot.lighting.atmoHaze)
        GLES30.glUniform1f(skShader.uAtmoGlare, snapshot.lighting.atmoGlare)
        GLES30.glUniform3f(skShader.uAtmoColor, snapshot.lighting.atmoColor.r, snapshot.lighting.atmoColor.g, snapshot.lighting.atmoColor.b)
        GLES30.glUniform3f(skShader.uAtmoDecay, snapshot.lighting.atmoDecay.r, snapshot.lighting.atmoDecay.g, snapshot.lighting.atmoDecay.b)
        GLES30.glUniform1f(skShader.uSunRaysIntensity, snapshot.lighting.sunRaysIntensity)
        GLES30.glUniform1f(skShader.uSunRaysSpread, snapshot.lighting.sunRaysSpread)
        GLES30.glUniform1f(skShader.uTime, elapsedSec)
        GLES30.glUniform1i(skShader.uCloudsEnabled, if (snapshot.lighting.cloudsEnabled) 1 else 0)
        GLES30.glUniform1f(skShader.uCloudsCover, snapshot.lighting.cloudsCover)
        GLES30.glUniform1f(skShader.uCloudsDensity, snapshot.lighting.cloudsDensity)
        GLES30.glUniform3f(skShader.uCloudsColor, snapshot.lighting.cloudsColor.r, snapshot.lighting.cloudsColor.g, snapshot.lighting.cloudsColor.b)
        if (cubeTex != 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE5)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_CUBE_MAP, cubeTex)
            GLES30.glUniform1i(skShader.uSkybox, 5)
            GLES30.glUniform1i(skShader.uHasSkybox, 1)
        } else {
            GLES30.glUniform1i(skShader.uHasSkybox, 0)
        }
        meshLibrary.skyMesh.draw()
        drawCalls++
        GLES30.glDepthMask(true)
        GLES30.glDepthFunc(GLES30.GL_LESS)

        // 3. World Shader Shared Frame Uniforms
        GLES30.glUseProgram(wShader.programId)
        GLES30.glUniformMatrix4fv(wShader.uViewProj, 1, false, viewProjMatrix, 0)
        GLES30.glUniformMatrix4fv(wShader.uLightViewProj, 1, false, lightViewProjMatrix, 0)
        GLES30.glUniform1i(wShader.uInstanced, 0)
        GLES30.glUniform1i(wShader.uStaticBatch, 0)
        GLES30.glUniform1i(wShader.uUseVertexColor, 0)
        GLES30.glUniform1f(wShader.uTime, elapsedSec)
        GLES30.glUniform3f(wShader.uCameraPos, snapshot.cameraPos.x, snapshot.cameraPos.y, snapshot.cameraPos.z)
        GLES30.glUniform3f(wShader.uSunDir, sunDir.x, sunDir.y, sunDir.z)
        GLES30.glUniform3f(wShader.uSunColor, sunColor.r, sunColor.g, sunColor.b)
        GLES30.glUniform3f(wShader.uAmbientColor, snapshot.lighting.ambient.r, snapshot.lighting.ambient.g, snapshot.lighting.ambient.b)
        GLES30.glUniform3f(wShader.uOutdoorAmbient, snapshot.lighting.outdoorAmbient.r, snapshot.lighting.outdoorAmbient.g, snapshot.lighting.outdoorAmbient.b)
        GLES30.glUniform3f(wShader.uFogColor, snapshot.lighting.fogColor.r, snapshot.lighting.fogColor.g, snapshot.lighting.fogColor.b)
        GLES30.glUniform1f(wShader.uFogStart, snapshot.lighting.fogStart)
        GLES30.glUniform1f(wShader.uFogEnd, snapshot.lighting.fogEnd)
        GLES30.glUniform1i(wShader.uShadowEnabled, if (shadowsEnabled) 1 else 0)
        GLES30.glUniform1i(wShader.uStudsEnabled, if (snapshot.studsEnabled) 1 else 0)
        GLES30.glUniform3f(
            wShader.uTintColor,
            snapshot.lighting.tintColor.r,
            snapshot.lighting.tintColor.g,
            snapshot.lighting.tintColor.b
        )
        GLES30.glUniform1f(wShader.uSaturation, snapshot.lighting.saturation)
        GLES30.glUniform1f(wShader.uContrast, snapshot.lighting.contrast)
        GLES30.glUniform1f(wShader.uColorBrightness, snapshot.lighting.colorBrightness)
        GLES30.glUniform1f(wShader.uBloomIntensity, snapshot.lighting.bloomIntensity)
        GLES30.glUniform1f(wShader.uAtmoDensity, snapshot.lighting.atmoDensity)
        GLES30.glUniform3f(wShader.uAtmoColor, snapshot.lighting.atmoColor.r, snapshot.lighting.atmoColor.g, snapshot.lighting.atmoColor.b)
        GLES30.glUniform3f(wShader.uAtmoDecay, snapshot.lighting.atmoDecay.r, snapshot.lighting.atmoDecay.g, snapshot.lighting.atmoDecay.b)
        GLES30.glUniform1f(wShader.uAtmoHaze, snapshot.lighting.atmoHaze)
        GLES30.glUniform1f(wShader.uSunRaysIntensity, snapshot.lighting.sunRaysIntensity)
        GLES30.glUniform1f(wShader.uSunRaysSpread, snapshot.lighting.sunRaysSpread)
        GLES30.glUniform1f(wShader.uBlurSize, snapshot.lighting.blurSize)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadowTex)
        GLES30.glUniform1i(wShader.uShadowMap, 0)
        GLES30.glUniform1i(wShader.uAlbedoTex, 1)
        GLES30.glUniform1i(wShader.uNormalTex, 2)
        GLES30.glUniform1i(wShader.uRoughnessTex, 3)
        GLES30.glUniform1i(wShader.uMetalnessTex, 4)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE5)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, spotShadowTex)
        GLES30.glUniform1i(wShader.uSpotShadowMap, 5)
        GLES30.glUniform1i(wShader.uLightShadowCount, dynShadowCount)
        if (dynShadowCount > 0) {
            GLES30.glUniformMatrix4fv(wShader.uLightShadowMatrices, dynShadowCount, false, lightShadowMatrices, 0)
        }
        GLES30.glUniform1i(wShader.uHasSceneColor, 0)
        GLES30.glUniform2f(wShader.uViewportSize, viewWidth.toFloat(), viewHeight.toFloat())
        GLES30.glUniform4f(wShader.uTexScaleOffset, 0f, 0f, 0f, 0f)
        GLES30.glUniform1i(wShader.uDecalFace, -1)
        GLES30.glUniform1i(wShader.uShapeType, 0)
        GLES30.glUniform1i(wShader.uUseSkinning, 0)
        GLES30.glUniform1f(wShader.uOutlineExpand, 0f)
        GLES30.glUniform1i(wShader.uOutlinePass, 0)

        val envCube = if (cubeTex != 0) cubeTex else ensureProceduralSkyCubemap(sunDir.y)
        if (envCube != 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE7)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_CUBE_MAP, envCube)
            GLES30.glUniform1i(wShader.uEnvCube, 7)
            GLES30.glUniform1i(wShader.uHasEnvCube, 1)
            GLES30.glUniform1f(wShader.uEnvSpecularScale, snapshot.lighting.environmentSpecularScale)
        } else {
            GLES30.glUniform1i(wShader.uHasEnvCube, 0)
            GLES30.glUniform1f(wShader.uEnvSpecularScale, 1f)
        }

        highlightedQueue.clear()

        val lightCount = snapshot.dynamicLights.size.coerceAtMost(ScreenTileLightGrid.MAX_SCENE_LIGHTS)
        GLES30.glUniform1i(wShader.uLightCount, lightCount)
        for (i in 0 until lightCount) {
            val l = snapshot.dynamicLights[i]
            lightPosRange[i * 4] = l.pos.x
            lightPosRange[i * 4 + 1] = l.pos.y
            lightPosRange[i * 4 + 2] = l.pos.z
            lightPosRange[i * 4 + 3] = l.range
            lightColorBright[i * 4] = l.color.r
            lightColorBright[i * 4 + 1] = l.color.g
            lightColorBright[i * 4 + 2] = l.color.b
            lightColorBright[i * 4 + 3] = l.brightness
            lightDirCone[i * 4] = l.dir.x
            lightDirCone[i * 4 + 1] = l.dir.y
            lightDirCone[i * 4 + 2] = l.dir.z
            lightDirCone[i * 4 + 3] = l.cosHalfAngle
        }
        if (lightCount > 0) {
            GLES30.glUniform4fv(wShader.uLightPosRange, lightCount, lightPosRange, 0)
            GLES30.glUniform4fv(wShader.uLightColorBright, lightCount, lightColorBright, 0)
            GLES30.glUniform4fv(wShader.uLightDirCone, lightCount, lightDirCone, 0)
        }
        if (lightCount > 0 && lightTileTex != 0) {
            tileLightGrid.build(snapshot.dynamicLights, viewProjMatrix, snapshot.cameraPos)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE8)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, lightTileTex)
            GLES30.glTexSubImage2D(
                GLES30.GL_TEXTURE_2D, 0, 0, 0,
                ScreenTileLightGrid.TEX_WIDTH, ScreenTileLightGrid.TEX_HEIGHT,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, tileLightGrid.pixelBuffer
            )
            GLES30.glUniform1i(wShader.uLightTileTex, 8)
            GLES30.glUniform1i(wShader.uHasLightGrid, 1)
        } else {
            GLES30.glUniform1i(wShader.uHasLightGrid, 0)
        }

        // 4. Opaque Parts with Static Chunk Merging + Textured/PBR Instanced Batching
        drawCalls += drawOpaquePartsBatched(wShader, snapshot, hasVoxelTerrain)

        // 5. Smooth Voxel Terrain Solid Surface Nets Chunks
        if (terrainChunks.isNotEmpty()) {
            drawCalls += drawTerrainSolidChunks(wShader, terrainChunks, terrainRev)
        }

        // 6. R6/R15 Avatar Limbs & Accessories
        if (snapshot.showAvatar) {
            GLES30.glUniform1i(wShader.uInstanced, 0)
            GLES30.glUniform1i(wShader.uUseVertexColor, 0)
            GLES30.glUniform1i(wShader.uHasNormalMap, 0)
            GLES30.glUniform1i(wShader.uHasRoughnessMap, 0)
            GLES30.glUniform1i(wShader.uHasMetalnessMap, 0)
            GLES30.glUniform1f(wShader.uHighlightFillAlpha, 0f)
            GLES30.glUniform1f(wShader.uHighlightOutlineAlpha, 0f)
            GLES30.glUniform4f(wShader.uTexScaleOffset, 0f, 0f, 0f, 0f)
            GLES30.glUniform1i(wShader.uDecalFace, -1)
            for (limb in snapshot.avatarLimbs) {
                val (gpuMesh, scale) = resolveLimbMesh(limb)
                limb.cframe.toGlMatrixColumnMajor(scale, modelMatrix)
                GLES30.glUniformMatrix4fv(wShader.uModel, 1, false, modelMatrix, 0)
                GLES30.glUniform3f(wShader.uPartSize, limb.size.x, limb.size.y, limb.size.z)
                GLES30.glUniform3f(wShader.uBaseColor, limb.color.r, limb.color.g, limb.color.b)
                GLES30.glUniform1f(wShader.uAlpha, 1f)
                GLES30.glUniform1f(wShader.uReflectance, 0f)
                GLES30.glUniform1i(wShader.uMaterialId, RbxMaterial.SmoothPlastic.shaderId)
                GLES30.glUniform1i(wShader.uTopSurface, SurfaceType.Smooth.token)
                GLES30.glUniform1i(wShader.uBottomSurface, SurfaceType.Smooth.token)
                GLES30.glUniform1i(wShader.uSpecialFlag, if (limb.isHead) 2 else 0)
                GLES30.glUniform1i(wShader.uIsSelected, 0)
                val tex = resolveGlTexture(limb.textureId)
                if (tex != 0) {
                    GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
                    GLES30.glUniform1i(wShader.uHasTexture, 1)
                } else {
                    GLES30.glUniform1i(wShader.uHasTexture, 0)
                }
                gpuMesh.draw()
                drawCalls++
            }
        }

        // Capture framebuffer scene color into sceneColorTex for Glass & Water screen-space refraction
        val hasWaterChunks = terrainChunks.any { it.waterIndices.isNotEmpty() }
        val hasRefractiveParts = snapshot.transparentParts.any {
            it.material == RbxMaterial.Glass || it.material == RbxMaterial.Water
        }
        if ((hasWaterChunks || hasRefractiveParts) && ensureSceneColorTexture()) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sceneColorTex)
            GLES30.glCopyTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, 0, 0, viewWidth, viewHeight)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE6)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sceneColorTex)
            GLES30.glUniform1i(wShader.uSceneColorTex, 6)
            GLES30.glUniform1i(wShader.uHasSceneColor, 1)
        } else {
            GLES30.glUniform1i(wShader.uHasSceneColor, 0)
        }

        // 7. Smooth Voxel Terrain Water Chunks & Transparent Parts
        if (hasWaterChunks || snapshot.transparentParts.isNotEmpty()) {
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            GLES30.glDepthMask(false)
            if (hasWaterChunks) {
                drawCalls += drawTerrainWaterChunks(wShader, terrainChunks, terrainRev)
            }
            for (part in snapshot.transparentParts) {
                if (hasVoxelTerrain && isTerrainVoxelMarker(part)) continue
                drawCalls += drawPartOrUnion(wShader, part, snapshot.selectedPartId, snapshot.highlightByPartId[part.id])
            }
            GLES30.glDepthMask(true)
            GLES30.glDisable(GLES30.GL_BLEND)
        }
        GLES30.glUniform1i(wShader.uHasSceneColor, 0)

        // Prune unused GPU terrain chunk buffers
        if (terrainChunks.isNotEmpty()) {
            val activeKeys = HashSet<String>(terrainChunks.size * 2)
            for (c in terrainChunks) {
                if (c.solidIndices.isNotEmpty()) activeKeys.add("s_${c.chunkKey}")
                if (c.waterIndices.isNotEmpty()) activeKeys.add("w_${c.chunkKey}")
            }
            meshLibrary.pruneTerrainChunks(activeKeys)
        } else {
            meshLibrary.pruneTerrainChunks(emptySet())
        }

        // 8. Draw Billboard Particles
        val pShader = particleShader
        if (pShader != null && snapshot.particles.isNotEmpty()) {
            val camRight = Vec3(viewMatrix[0], viewMatrix[4], viewMatrix[8]).normalized()
            val camUp = Vec3(viewMatrix[1], viewMatrix[5], viewMatrix[9]).normalized()
            GLES30.glDisable(GLES30.GL_CULL_FACE)
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glDepthMask(false)
            GLES30.glUseProgram(pShader.programId)
            GLES30.glUniformMatrix4fv(pShader.uViewProj, 1, false, viewProjMatrix, 0)
            GLES30.glUniform3f(pShader.uCamRight, camRight.x, camRight.y, camRight.z)
            GLES30.glUniform3f(pShader.uCamUp, camUp.x, camUp.y, camUp.z)

            for (p in snapshot.particles) {
                if (p.additive) {
                    GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE)
                } else {
                    GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
                }
                GLES30.glUniform3f(pShader.uCenter, p.pos.x, p.pos.y, p.pos.z)
                GLES30.glUniform1f(pShader.uSize, p.size)
                GLES30.glUniform3f(pShader.uColor, p.color.r, p.color.g, p.color.b)
                GLES30.glUniform1f(pShader.uAlpha, p.alpha)
                meshLibrary.particleQuadMesh.draw()
                drawCalls++
            }
            GLES30.glDepthMask(true)
            GLES30.glDisable(GLES30.GL_BLEND)
            GLES30.glEnable(GLES30.GL_CULL_FACE)
        }

        // 9. Draw Beams & Trails
        val bShader = beamShader
        if (bShader != null && snapshot.beamRibbons.isNotEmpty()) {
            GLES30.glDisable(GLES30.GL_CULL_FACE)
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glDepthMask(false)
            GLES30.glUseProgram(bShader.programId)
            GLES30.glUniformMatrix4fv(bShader.uViewProj, 1, false, viewProjMatrix, 0)
            GLES30.glUniform1i(bShader.uAlbedoTex, 1)
            for (ribbon in snapshot.beamRibbons) {
                if (ribbon.lightEmission > 0.45f) {
                    GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE)
                } else {
                    GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
                }
                GLES30.glUniform3f(bShader.uColor, ribbon.color.r, ribbon.color.g, ribbon.color.b)
                GLES30.glUniform1f(bShader.uAlpha, ribbon.alpha)
                GLES30.glUniform1f(bShader.uLightEmission, ribbon.lightEmission)
                GLES30.glUniform1f(bShader.uTexOffset, ribbon.texOffset)
                val tex = resolveGlTexture(ribbon.textureId)
                if (tex != 0) {
                    GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
                    GLES30.glUniform1i(bShader.uHasTexture, 1)
                } else {
                    GLES30.glUniform1i(bShader.uHasTexture, 0)
                }
                meshLibrary.drawDynamicRibbon(ribbon.vertices, ribbon.vertexCount)
                drawCalls++
            }
            GLES30.glDepthMask(true)
            GLES30.glDisable(GLES30.GL_BLEND)
            GLES30.glEnable(GLES30.GL_CULL_FACE)
        }

        // 9b. Two-Pass Stencil Highlight Outlines (AlwaysOnTop / Occluded)
        if (highlightedQueue.isNotEmpty()) {
            GLES30.glUseProgram(wShader.programId)
            GLES30.glEnable(GLES30.GL_STENCIL_TEST)
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            GLES30.glStencilFunc(GLES30.GL_NOTEQUAL, 1, 0xFF)
            GLES30.glStencilMask(0x00)
            GLES30.glDepthMask(false)
            GLES30.glCullFace(GLES30.GL_FRONT)
            GLES30.glUniform1i(wShader.uOutlinePass, 1)
            GLES30.glUniform1f(wShader.uOutlineExpand, 0.045f)
            for ((part, hl) in highlightedQueue) {
                if (hl.outlineAlpha <= 0.01f) continue
                if (hl.alwaysOnTop) GLES30.glDisable(GLES30.GL_DEPTH_TEST) else GLES30.glEnable(GLES30.GL_DEPTH_TEST)
                val (gpuMesh, scale, offset, _, _) = resolvePartGeometryFull(part)
                val finalCf = if (offset != Vec3.ZERO) part.cframe * CFrame.fromTranslation(offset.x, offset.y, offset.z) else part.cframe
                finalCf.toGlMatrixColumnMajor(scale, modelMatrix)
                GLES30.glUniformMatrix4fv(wShader.uModel, 1, false, modelMatrix, 0)
                GLES30.glUniform3f(wShader.uHighlightOutlineColor, hl.outlineColor.r, hl.outlineColor.g, hl.outlineColor.b)
                GLES30.glUniform1f(wShader.uHighlightOutlineAlpha, hl.outlineAlpha)
                gpuMesh.draw()
                drawCalls++
            }
            GLES30.glUniform1i(wShader.uOutlinePass, 0)
            GLES30.glUniform1f(wShader.uOutlineExpand, 0f)
            GLES30.glEnable(GLES30.GL_DEPTH_TEST)
            GLES30.glCullFace(GLES30.GL_BACK)
            GLES30.glDepthMask(true)
            GLES30.glStencilMask(0xFF)
            GLES30.glDisable(GLES30.GL_STENCIL_TEST)
            GLES30.glDisable(GLES30.GL_BLEND)
        }

        // 10. Studio Selection Wireframe Box
        val selected = snapshot.selectedPart
        if (selected != null) {
            GLES30.glUseProgram(wrShader.programId)
            selected.cframe.toGlMatrixColumnMajor(selected.size, modelMatrix)
            GLES30.glUniformMatrix4fv(wrShader.uModel, 1, false, modelMatrix, 0)
            GLES30.glUniformMatrix4fv(wrShader.uViewProj, 1, false, viewProjMatrix, 0)
            GLES30.glUniform4f(wrShader.uColor, 0.18f, 0.56f, 1.0f, 1.0f)
            GLES30.glLineWidth(3.5f)
            meshLibrary.wireBoxMesh.draw()
            drawCalls++
        }

        // 11. Offscreen Post-FX FBO Composite Pass (Bloom + DepthOfField) onto Screen
        if (usePostFx) {
            val pfx = postFxShader!!
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, viewWidth, viewHeight)
            GLES30.glDisable(GLES30.GL_DEPTH_TEST)
            GLES30.glDisable(GLES30.GL_CULL_FACE)
            GLES30.glUseProgram(pfx.programId)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, postColorTex)
            GLES30.glUniform1i(pfx.uSceneTex, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, postDepthStencilTex)
            GLES30.glUniform1i(pfx.uDepthTex, 1)
            GLES30.glUniform2f(pfx.uTexelSize, 1f / viewWidth.toFloat(), 1f / viewHeight.toFloat())
            GLES30.glUniform1f(pfx.uBloomIntensity, snapshot.lighting.bloomIntensity)
            GLES30.glUniform1i(pfx.uDofEnabled, if (snapshot.lighting.dofEnabled) 1 else 0)
            GLES30.glUniform1f(pfx.uDofFocusDistance, snapshot.lighting.dofFocusDistance)
            GLES30.glUniform1f(pfx.uDofInFocusRadius, snapshot.lighting.dofInFocusRadius)
            GLES30.glUniform1f(pfx.uDofFarIntensity, snapshot.lighting.dofFarIntensity)
            GLES30.glUniform1f(pfx.uDofNearIntensity, snapshot.lighting.dofNearIntensity)
            GLES30.glUniform1f(pfx.uExposure, snapshot.lighting.exposureCompensation)
            meshLibrary.fullscreenQuadMesh.draw()
            drawCalls++
            GLES30.glEnable(GLES30.GL_DEPTH_TEST)
            GLES30.glEnable(GLES30.GL_CULL_FACE)
        }

        val frameEndNs = System.nanoTime()
        val frameMs = (frameEndNs - now) / 1_000_000f
        val glMs = (frameEndNs - glStartNs) / 1_000_000f
        controller.frameTimings.recordFrame(frameMs, glMs)

        frameCounter++
        if (frameEndNs - lastFpsTimestampNs >= 500_000_000L) {
            val secs = (frameEndNs - lastFpsTimestampNs) / 1_000_000_000.0
            val fps = (frameCounter / secs).toInt()
            frameCounter = 0
            lastFpsTimestampNs = frameEndNs
            val phases = controller.phaseTimings
            val ft = controller.frameTimings
            controller.updateTelemetry(
                RenderTelemetry(
                    fps = fps,
                    drawCalls = drawCalls,
                    partCount = snapshot.totalPartCount,
                    visibleParts = snapshot.opaqueParts.size + snapshot.transparentParts.size,
                    frameMs = ft.smoothFrameMs,
                    physicsMs = phases.physicsMs,
                    luauMs = phases.luauMs,
                    audioMs = phases.audioMs,
                    snapshotMs = phases.snapshotMs,
                    glMs = ft.smoothGlMs,
                    hitchCount = ft.hitchCount,
                    lastHitchMs = ft.lastHitchMs
                )
            )
        }
    }

    private fun drawOpaquePartsBatched(
        shader: WorldShaderProgram,
        snapshot: RenderSnapshot,
        hasVoxelTerrain: Boolean
    ): Int {
        var calls = 0

        // 4a. Static spatial merged chunks (Block / Wedge / CornerWedge untextured anchored geometry)
        val spatialIndex = controller.place.spatialIndex
        val staticChunks = spatialIndex.staticChunks
        val coveredPartChunkIds = spatialIndex.partChunkIds
        activeStaticChunkKeys.clear()
        drawnStaticChunkIds.clear()
        excludedStaticChunkIds.clear()
        readyStaticChunkMeshes.clear()

        if (staticChunks.isNotEmpty()) {
            snapshot.selectedPartId?.let { selId ->
                coveredPartChunkIds[selId]?.let { excludedStaticChunkIds.add(it) }
            }
            for (hlPartId in snapshot.highlightByPartId.keys) {
                coveredPartChunkIds[hlPartId]?.let { excludedStaticChunkIds.add(it) }
            }

            val camFwd = (snapshot.cameraTarget - snapshot.cameraPos).normalized()
            val camPos = snapshot.cameraPos
            var builtThisFrame = 0

            for (i in staticChunks.indices) {
                val chunk = staticChunks[i]
                activeStaticChunkKeys.add(chunk.chunkKey)
                if (chunk.chunkId in excludedStaticChunkIds) continue

                val toChunkX = chunk.boundsCenter.x - camPos.x
                val toChunkY = chunk.boundsCenter.y - camPos.y
                val toChunkZ = chunk.boundsCenter.z - camPos.z
                val depth = toChunkX * camFwd.x + toChunkY * camFwd.y + toChunkZ * camFwd.z
                if (depth + chunk.boundsRadius < 0.35f) continue
                val distSq = toChunkX * toChunkX + toChunkY * toChunkY + toChunkZ * toChunkZ
                val maxDrawDist = 1400f + chunk.boundsRadius * 4f
                if (distSq > maxDrawDist * maxDrawDist) continue

                if (meshLibrary.hasStaticChunk(chunk.chunkKey, chunk.revision)) {
                    val gpu = meshLibrary.getOrUpdateStaticChunk(
                        chunk.chunkKey,
                        chunk.revision,
                        SpatialPartIndex.StaticChunkGeometry(FloatArray(0), IntArray(0))
                    )
                    if (gpu != null) {
                        readyStaticChunkMeshes.add(gpu)
                        drawnStaticChunkIds.add(chunk.chunkId)
                    }
                } else if (builtThisFrame < 4) {
                    val geom = SpatialPartIndex.buildStaticChunkGeometry(chunk.parts)
                    builtThisFrame++
                    val gpu = meshLibrary.getOrUpdateStaticChunk(chunk.chunkKey, chunk.revision, geom)
                    if (gpu != null) {
                        readyStaticChunkMeshes.add(gpu)
                        drawnStaticChunkIds.add(chunk.chunkId)
                    }
                }
            }

            if (readyStaticChunkMeshes.isNotEmpty()) {
                GLES30.glUniform1i(shader.uStaticBatch, 1)
                GLES30.glUniform1i(shader.uInstanced, 0)
                GLES30.glUniform1i(shader.uUseVertexColor, 0)
                GLES30.glUniformMatrix4fv(shader.uModel, 1, false, identityMatrix, 0)
                GLES30.glUniform1i(shader.uShapeType, 0)
                GLES30.glUniform1i(shader.uHasTexture, 0)
                GLES30.glUniform1i(shader.uHasNormalMap, 0)
                GLES30.glUniform1i(shader.uHasRoughnessMap, 0)
                GLES30.glUniform1i(shader.uHasMetalnessMap, 0)
                GLES30.glUniform1i(shader.uSpecialFlag, 0)
                GLES30.glUniform1i(shader.uIsSelected, 0)
                GLES30.glUniform1i(shader.uDecalFace, -1)
                GLES30.glUniform4f(shader.uTexScaleOffset, 0f, 0f, 0f, 0f)
                GLES30.glUniform1f(shader.uHighlightFillAlpha, 0f)
                GLES30.glUniform1f(shader.uHighlightOutlineAlpha, 0f)
                for (i in readyStaticChunkMeshes.indices) {
                    readyStaticChunkMeshes[i].draw()
                    calls++
                }
                GLES30.glUniform1i(shader.uStaticBatch, 0)
            }
        }
        meshLibrary.pruneStaticChunks(activeStaticChunkKeys)

        // 4b. Classify remaining opaque parts for instanced batching (including textured / Decal / SurfaceAppearance PBR)
        instanceBatches.values.forEach { it.parts.clear() }
        nonBatchableParts.clear()

        val assetMgr = controller.assetManager
        val opaque = snapshot.opaqueParts
        for (i in opaque.indices) {
            val part = opaque[i]
            if (hasVoxelTerrain && isTerrainVoxelMarker(part)) continue

            val chunkId = coveredPartChunkIds[part.id]
            if (chunkId != null && chunkId in drawnStaticChunkIds) continue

            val isSpecial = part.isSpawnLocation ||
                part.id == snapshot.selectedPartId ||
                snapshot.highlightByPartId.containsKey(part.id) ||
                part.hasBoneChild()

            if (isSpecial) {
                nonBatchableParts.add(part)
                continue
            }

            if ((part.className == "UnionOperation" || part.className == "IntersectOperation") &&
                !assetMgr.decodedMeshes.containsKey("csg:${part.id}") &&
                !assetMgr.unionFallbackChildren[part.id].isNullOrEmpty()
            ) {
                nonBatchableParts.add(part)
                continue
            }

            val info = OpaqueBatchClassifier.resolveBatchInfo(
                part = part,
                normalizeId = assetMgr::normalizeAssetId,
                hasDecodedMesh = { assetMgr.decodedMeshes.containsKey(it) }
            )

            var batch = instanceBatches[info.key]
            if (batch == null) {
                if (info.isCustomMesh && info.lookupMeshId != null) {
                    val decoded = assetMgr.decodedMeshes[info.lookupMeshId]
                    if (decoded != null) {
                        val custom = meshLibrary.getOrUploadCustomMesh(info.lookupMeshId, decoded)
                        batch = BatchGroup(info.key, custom.gpuMesh, custom.boundsCenter, custom.boundsSize, true)
                        instanceBatches[info.key] = batch
                    }
                }
                if (batch == null) {
                    batch = BatchGroup(
                        info.key,
                        meshLibrary.meshFor(part.shape),
                        Vec3.ZERO,
                        Vec3.ONE,
                        false
                    )
                    instanceBatches[info.key] = batch
                }
            }
            batch.parts.add(part)
        }

        // 4c. Draw instanced batches with >= MIN_INSTANCE_GROUP_SIZE (2) parts, including textured/PBR batches
        for (group in instanceBatches.values) {
            val count = group.parts.size
            if (count == 0) continue
            if (count < OpaqueBatchClassifier.MIN_INSTANCE_GROUP_SIZE) {
                for (k in 0 until count) nonBatchableParts.add(group.parts[k])
                continue
            }

            val bKey = group.key
            val albedoTex = if (bKey.albedoTexId.isNotEmpty()) resolveGlTexture(bKey.albedoTexId) else 0
            val normalTex = if (bKey.normalTexId.isNotEmpty()) resolveGlTexture(bKey.normalTexId) else 0
            val roughTex = if (bKey.roughnessTexId.isNotEmpty()) resolveGlTexture(bKey.roughnessTexId) else 0
            val metalTex = if (bKey.metalnessTexId.isNotEmpty()) resolveGlTexture(bKey.metalnessTexId) else 0

            val neededFloats = count * 24
            if (instanceScratch.size < neededFloats) {
                instanceScratch = FloatArray(neededFloats)
            }
            var ptr = 0
            for (i in 0 until count) {
                val p = group.parts[i]
                if (group.hasBoundsScale) {
                    val sx = p.size.x / group.boundsSize.x.coerceAtLeast(0.001f)
                    val sy = p.size.y / group.boundsSize.y.coerceAtLeast(0.001f)
                    val sz = p.size.z / group.boundsSize.z.coerceAtLeast(0.001f)
                    val ox = -group.boundsCenter.x * sx
                    val oy = -group.boundsCenter.y * sy
                    val oz = -group.boundsCenter.z * sz
                    OpaqueBatchClassifier.writeGlMatrixWithLocalOffset(p.cframe, ox, oy, oz, sx, sy, sz, modelMatrix)
                } else {
                    p.cframe.toGlMatrixColumnMajor(p.size.x, p.size.y, p.size.z, modelMatrix)
                }
                System.arraycopy(modelMatrix, 0, instanceScratch, ptr, 16)
                ptr += 16
                instanceScratch[ptr++] = p.color.r
                instanceScratch[ptr++] = p.color.g
                instanceScratch[ptr++] = p.color.b
                instanceScratch[ptr++] = (1f - p.transparency).coerceIn(0f, 1f)
                instanceScratch[ptr++] = p.material.shaderId.toFloat()
                instanceScratch[ptr++] = p.topSurface.token.toFloat()
                instanceScratch[ptr++] = p.bottomSurface.token.toFloat()
                instanceScratch[ptr++] = p.reflectance
            }

            GLES30.glUniform1i(shader.uStaticBatch, 0)
            GLES30.glUniform1i(shader.uInstanced, 1)
            GLES30.glUniform1i(shader.uUseVertexColor, 0)
            GLES30.glUniform1i(shader.uShapeType, bKey.shapeType)
            GLES30.glUniform1i(shader.uSpecialFlag, 0)
            GLES30.glUniform1i(shader.uIsSelected, 0)
            GLES30.glUniform1f(shader.uHighlightFillAlpha, 0f)
            GLES30.glUniform1f(shader.uHighlightOutlineAlpha, 0f)

            if (albedoTex != 0) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, albedoTex)
                GLES30.glUniform1i(shader.uHasTexture, 1)
                GLES30.glUniform1i(shader.uDecalFace, bKey.decalFace)
                GLES30.glUniform4f(
                    shader.uTexScaleOffset,
                    bKey.studsPerTileU,
                    bKey.studsPerTileV,
                    bKey.offsetStudsU,
                    bKey.offsetStudsV
                )
            } else {
                GLES30.glUniform1i(shader.uHasTexture, 0)
                GLES30.glUniform1i(shader.uDecalFace, -1)
                GLES30.glUniform4f(shader.uTexScaleOffset, 0f, 0f, 0f, 0f)
            }
            if (normalTex != 0) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, normalTex)
                GLES30.glUniform1i(shader.uHasNormalMap, 1)
            } else {
                GLES30.glUniform1i(shader.uHasNormalMap, 0)
            }
            if (roughTex != 0) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, roughTex)
                GLES30.glUniform1i(shader.uHasRoughnessMap, 1)
            } else {
                GLES30.glUniform1i(shader.uHasRoughnessMap, 0)
            }
            if (metalTex != 0) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE4)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, metalTex)
                GLES30.glUniform1i(shader.uHasMetalnessMap, 1)
            } else {
                GLES30.glUniform1i(shader.uHasMetalnessMap, 0)
            }

            meshLibrary.drawInstanced(group.gpuMesh, instanceScratch, count)
            GLES30.glUniform1i(shader.uInstanced, 0)
            GLES30.glUniform1i(shader.uShapeType, 0)
            GLES30.glUniform1i(shader.uHasTexture, 0)
            GLES30.glUniform1i(shader.uHasNormalMap, 0)
            GLES30.glUniform1i(shader.uHasRoughnessMap, 0)
            GLES30.glUniform1i(shader.uHasMetalnessMap, 0)
            GLES30.glUniform1i(shader.uDecalFace, -1)
            GLES30.glUniform4f(shader.uTexScaleOffset, 0f, 0f, 0f, 0f)
            calls++
        }

        // 4d. Draw remaining non-instanced / skeletal / selected / union fallback parts
        for (i in nonBatchableParts.indices) {
            val part = nonBatchableParts[i]
            calls += drawPartOrUnion(shader, part, snapshot.selectedPartId, snapshot.highlightByPartId[part.id])
        }
        return calls
    }

    private fun RbxInstance.hasBoneChild(): Boolean {
        for (i in children.indices) {
            if (children[i].className == "Bone") return true
        }
        return false
    }

    private fun drawTerrainSolidChunks(
        shader: WorldShaderProgram,
        chunks: List<TerrainVoxelEngine.TerrainChunkMesh>,
        rev: Int
    ): Int {
        var calls = 0
        GLES30.glUniform1i(shader.uInstanced, 0)
        GLES30.glUniform1i(shader.uUseVertexColor, 1)
        GLES30.glUniformMatrix4fv(shader.uModel, 1, false, identityMatrix, 0)
        GLES30.glUniform3f(shader.uPartSize, 4f, 4f, 4f)
        GLES30.glUniform3f(shader.uBaseColor, 1f, 1f, 1f)
        GLES30.glUniform1f(shader.uAlpha, 1f)
        GLES30.glUniform1f(shader.uReflectance, 0f)
        GLES30.glUniform1i(shader.uMaterialId, RbxMaterial.Grass.shaderId)
        GLES30.glUniform1i(shader.uTopSurface, SurfaceType.Smooth.token)
        GLES30.glUniform1i(shader.uBottomSurface, SurfaceType.Smooth.token)
        GLES30.glUniform1i(shader.uSpecialFlag, 0)
        GLES30.glUniform1i(shader.uIsSelected, 0)
        GLES30.glUniform1i(shader.uHasTexture, 0)
        GLES30.glUniform1i(shader.uHasNormalMap, 0)
        GLES30.glUniform1i(shader.uHasRoughnessMap, 0)
        GLES30.glUniform1i(shader.uHasMetalnessMap, 0)
        GLES30.glUniform1i(shader.uDecalFace, -1)
        GLES30.glUniform4f(shader.uTexScaleOffset, 0f, 0f, 0f, 0f)
        GLES30.glUniform1f(shader.uHighlightFillAlpha, 0f)
        GLES30.glUniform1f(shader.uHighlightOutlineAlpha, 0f)

        for (c in chunks) {
            if (c.solidIndices.isEmpty()) continue
            val gpu = meshLibrary.getOrUpdateTerrainChunk("s_${c.chunkKey}", rev, c.solidVertices, c.solidIndices)
            if (gpu != null) {
                gpu.draw()
                calls++
            }
        }
        GLES30.glUniform1i(shader.uUseVertexColor, 0)
        return calls
    }

    private fun drawTerrainWaterChunks(
        shader: WorldShaderProgram,
        chunks: List<TerrainVoxelEngine.TerrainChunkMesh>,
        rev: Int
    ): Int {
        var calls = 0
        GLES30.glUniform1i(shader.uInstanced, 0)
        GLES30.glUniform1i(shader.uUseVertexColor, 1)
        GLES30.glUniformMatrix4fv(shader.uModel, 1, false, identityMatrix, 0)
        GLES30.glUniform3f(shader.uPartSize, 4f, 4f, 4f)
        GLES30.glUniform3f(shader.uBaseColor, 1f, 1f, 1f)
        GLES30.glUniform1f(shader.uAlpha, 0.70f)
        GLES30.glUniform1f(shader.uReflectance, 0.22f)
        GLES30.glUniform1i(shader.uMaterialId, RbxMaterial.Water.shaderId)
        GLES30.glUniform1i(shader.uTopSurface, SurfaceType.Smooth.token)
        GLES30.glUniform1i(shader.uBottomSurface, SurfaceType.Smooth.token)
        GLES30.glUniform1i(shader.uSpecialFlag, 0)
        GLES30.glUniform1i(shader.uIsSelected, 0)
        GLES30.glUniform1i(shader.uHasTexture, 0)
        GLES30.glUniform1i(shader.uHasNormalMap, 0)
        GLES30.glUniform1i(shader.uHasRoughnessMap, 0)
        GLES30.glUniform1i(shader.uHasMetalnessMap, 0)
        GLES30.glUniform1i(shader.uDecalFace, -1)
        GLES30.glUniform4f(shader.uTexScaleOffset, 0f, 0f, 0f, 0f)
        GLES30.glUniform1f(shader.uHighlightFillAlpha, 0f)
        GLES30.glUniform1f(shader.uHighlightOutlineAlpha, 0f)

        for (c in chunks) {
            if (c.waterIndices.isEmpty()) continue
            val gpu = meshLibrary.getOrUpdateTerrainChunk("w_${c.chunkKey}", rev, c.waterVertices, c.waterIndices)
            if (gpu != null) {
                gpu.draw()
                calls++
            }
        }
        GLES30.glUniform1i(shader.uUseVertexColor, 0)
        return calls
    }

    private fun isTerrainVoxelMarker(part: RbxInstance): Boolean =
        part.name == "TerrainVoxel" && part.parent?.className == "Terrain"

    private fun drawPartOrUnion(
        shader: WorldShaderProgram,
        part: RbxInstance,
        selectedId: String?,
        highlight: HighlightRenderInfo?
    ): Int {
        // Check if UnionOperation has ChildData fallback primitives & no decoded CSGMDL
        val assetMgr = controller.assetManager
        if ((part.className == "UnionOperation" || part.className == "IntersectOperation") &&
            !assetMgr.decodedMeshes.containsKey("csg:${part.id}")
        ) {
            val unionKids = assetMgr.unionFallbackChildren[part.id]
            if (!unionKids.isNullOrEmpty()) {
                var calls = 0
                for (child in unionKids) {
                    val worldCf = part.cframe * child.cframe
                    drawSingleGeometry(
                        shader = shader,
                        part = part,
                        overrideCf = worldCf,
                        overrideSize = child.size,
                        mesh = meshLibrary.meshFor(child.shape),
                        selectedId = selectedId,
                        highlight = highlight
                    )
                    calls++
                }
                return calls
            }
        }

        val (gpuMesh, scale, offset, decodedMesh, hasSkin) = resolvePartGeometryFull(part)
        val finalCf = if (offset != Vec3.ZERO) {
            part.cframe * CFrame.fromTranslation(offset.x, offset.y, offset.z)
        } else {
            part.cframe
        }
        val gpuPalette = if (hasSkin && decodedMesh != null) {
            controller.getBoneSkinPalette(decodedMesh, part)
        } else null
        drawSingleGeometry(shader, part, finalCf, scale, gpuMesh, selectedId, highlight, gpuPalette)
        return 1
    }

    private fun drawSingleGeometry(
        shader: WorldShaderProgram,
        part: RbxInstance,
        overrideCf: CFrame,
        overrideSize: Vec3,
        mesh: MeshLibrary.GpuMesh,
        selectedId: String?,
        highlight: HighlightRenderInfo?,
        bonePalette: FloatArray? = null
    ) {
        GLES30.glUniform1i(shader.uInstanced, 0)
        GLES30.glUniform1i(shader.uStaticBatch, 0)
        GLES30.glUniform1i(shader.uUseVertexColor, 0)
        overrideCf.toGlMatrixColumnMajor(overrideSize, modelMatrix)
        GLES30.glUniformMatrix4fv(shader.uModel, 1, false, modelMatrix, 0)
        GLES30.glUniform3f(shader.uPartSize, overrideSize.x, overrideSize.y, overrideSize.z)
        GLES30.glUniform3f(shader.uBaseColor, part.color.r, part.color.g, part.color.b)
        GLES30.glUniform1f(shader.uAlpha, (1f - part.transparency).coerceIn(0f, 1f))
        GLES30.glUniform1f(shader.uReflectance, part.reflectance)
        GLES30.glUniform1i(shader.uMaterialId, part.material.shaderId)
        GLES30.glUniform1i(shader.uTopSurface, part.topSurface.token)
        GLES30.glUniform1i(shader.uBottomSurface, part.bottomSurface.token)
        GLES30.glUniform1i(shader.uSpecialFlag, if (part.isSpawnLocation) 1 else 0)
        GLES30.glUniform1i(shader.uIsSelected, if (part.id == selectedId) 1 else 0)
        GLES30.glUniform1i(
            shader.uShapeType,
            when (part.shape) {
                PartShape.Ball -> 1
                PartShape.Cylinder -> 2
                else -> 0
            }
        )
        if (bonePalette != null && bonePalette.size >= 16) {
            val matCount = (bonePalette.size / 16).coerceIn(1, 32)
            GLES30.glUniform1i(shader.uUseSkinning, 1)
            GLES30.glUniformMatrix4fv(shader.uBoneMatrices, matCount, false, bonePalette, 0)
        } else {
            GLES30.glUniform1i(shader.uUseSkinning, 0)
        }

        if (highlight != null) {
            highlightedQueue.add(part to highlight)
            GLES30.glEnable(GLES30.GL_STENCIL_TEST)
            GLES30.glStencilFunc(GLES30.GL_ALWAYS, 1, 0xFF)
            GLES30.glStencilOp(GLES30.GL_KEEP, GLES30.GL_KEEP, GLES30.GL_REPLACE)
            GLES30.glStencilMask(0xFF)
            GLES30.glUniform3f(shader.uHighlightFillColor, highlight.fillColor.r, highlight.fillColor.g, highlight.fillColor.b)
            GLES30.glUniform3f(shader.uHighlightOutlineColor, highlight.outlineColor.r, highlight.outlineColor.g, highlight.outlineColor.b)
            GLES30.glUniform1f(shader.uHighlightFillAlpha, highlight.fillAlpha)
            GLES30.glUniform1f(shader.uHighlightOutlineAlpha, highlight.outlineAlpha)
        } else {
            GLES30.glUniform1f(shader.uHighlightFillAlpha, 0f)
            GLES30.glUniform1f(shader.uHighlightOutlineAlpha, 0f)
        }

        val texInfo = part.resolveEffectiveSurfaceTexInfo()
        val texHandle = resolveGlTexture(texInfo?.textureId ?: part.resolveEffectiveTextureId())
        if (texHandle != 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texHandle)
            GLES30.glUniform1i(shader.uHasTexture, 1)
            GLES30.glUniform1i(shader.uDecalFace, texInfo?.faceToken ?: -1)
            GLES30.glUniform4f(
                shader.uTexScaleOffset,
                texInfo?.studsPerTileU ?: 0f,
                texInfo?.studsPerTileV ?: 0f,
                texInfo?.offsetStudsU ?: 0f,
                texInfo?.offsetStudsV ?: 0f
            )
        } else {
            GLES30.glUniform1i(shader.uHasTexture, 0)
            GLES30.glUniform1i(shader.uDecalFace, -1)
            GLES30.glUniform4f(shader.uTexScaleOffset, 0f, 0f, 0f, 0f)
        }

        val pbr = part.resolveSurfaceAppearance()
        val normalHandle = pbr?.let { resolveGlTexture(it.normalMapId) } ?: 0
        if (normalHandle != 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, normalHandle)
            GLES30.glUniform1i(shader.uHasNormalMap, 1)
        } else {
            GLES30.glUniform1i(shader.uHasNormalMap, 0)
        }

        val roughHandle = pbr?.let { resolveGlTexture(it.roughnessMapId) } ?: 0
        if (roughHandle != 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, roughHandle)
            GLES30.glUniform1i(shader.uHasRoughnessMap, 1)
        } else {
            GLES30.glUniform1i(shader.uHasRoughnessMap, 0)
        }

        val metalHandle = pbr?.let { resolveGlTexture(it.metalnessMapId) } ?: 0
        if (metalHandle != 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE4)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, metalHandle)
            GLES30.glUniform1i(shader.uHasMetalnessMap, 1)
        } else {
            GLES30.glUniform1i(shader.uHasMetalnessMap, 0)
        }

        mesh.draw()
        GLES30.glUniform1i(shader.uUseSkinning, 0)
        GLES30.glUniform1i(shader.uShapeType, 0)
        if (highlight != null) {
            GLES30.glDisable(GLES30.GL_STENCIL_TEST)
        }
    }

    private data class ResolvedGeometry(
        val gpuMesh: MeshLibrary.GpuMesh,
        val scale: Vec3,
        val offset: Vec3,
        val decoded: com.example.rbx.parser.DecodedMesh?,
        val hasGpuSkin: Boolean
    )

    private fun resolvePartGeometry(part: RbxInstance): Triple<MeshLibrary.GpuMesh, Vec3, Vec3> {
        val full = resolvePartGeometryFull(part)
        return Triple(full.gpuMesh, full.scale, full.offset)
    }

    private fun resolvePartGeometryFull(part: RbxInstance): ResolvedGeometry {
        val assetMgr = controller.assetManager
        val meshKey = part.resolveEffectiveMeshKey()
        if (meshKey != null) {
            val lookupId = if (meshKey.startsWith("url:")) {
                assetMgr.normalizeAssetId(meshKey.removePrefix("url:"))
            } else {
                meshKey
            }
            val decoded = lookupId?.let { assetMgr.decodedMeshes[it] }
            if (decoded != null) {
                val custom = meshLibrary.getOrUploadCustomMesh(lookupId, decoded)
                val sx = part.size.x / custom.boundsSize.x.coerceAtLeast(0.001f)
                val sy = part.size.y / custom.boundsSize.y.coerceAtLeast(0.001f)
                val sz = part.size.z / custom.boundsSize.z.coerceAtLeast(0.001f)
                val offset = Vec3(
                    -custom.boundsCenter.x * sx,
                    -custom.boundsCenter.y * sy,
                    -custom.boundsCenter.z * sz
                )
                return ResolvedGeometry(custom.gpuMesh, Vec3(sx, sy, sz), offset, decoded, custom.hasSkinAttribs)
            }
        }
        return ResolvedGeometry(meshLibrary.meshFor(part.shape), part.size, Vec3.ZERO, null, false)
    }

    private fun resolveLimbMesh(limb: AvatarLimbRender): Pair<MeshLibrary.GpuMesh, Vec3> {
        val key = limb.meshKey
        if (key != null) {
            val lookupId = if (key.startsWith("url:")) {
                controller.assetManager.normalizeAssetId(key.removePrefix("url:"))
            } else key
            val decoded = lookupId?.let { controller.assetManager.decodedMeshes[it] }
            if (decoded != null) {
                val custom = meshLibrary.getOrUploadCustomMesh(lookupId, decoded)
                val sx = limb.size.x / custom.boundsSize.x.coerceAtLeast(0.001f)
                val sy = limb.size.y / custom.boundsSize.y.coerceAtLeast(0.001f)
                val sz = limb.size.z / custom.boundsSize.z.coerceAtLeast(0.001f)
                return custom.gpuMesh to Vec3(sx, sy, sz)
            }
        }
        return meshLibrary.meshFor(limb.shape) to limb.size
    }

    private fun resolveSkyboxCubemap(lighting: com.example.rbx.model.LightingSettings): Int {
        val urls = listOf(lighting.skyRt, lighting.skyLf, lighting.skyUp, lighting.skyDn, lighting.skyBk, lighting.skyFt)
        if (urls.all { it.isBlank() }) return 0
        val key = urls.joinToString("|")
        val bitmaps = urls.map { u ->
            val id = controller.assetManager.normalizeAssetId(u)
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

    private fun resolveGlTexture(rawUrl: String): Int {
        if (rawUrl.isBlank()) return 0
        val assetMgr = controller.assetManager
        val id = assetMgr.normalizeAssetId(rawUrl) ?: return 0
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
            // Fall back to Bitmap upload if device somehow doesn't report ETC2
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

    private fun ensureSceneColorTexture(): Boolean {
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

    private fun ensureProceduralSkyCubemap(sunElev: Float): Int {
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

    private fun ensurePostFxFbo(): Boolean {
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

    private fun renderViewportFramesOffscreen(
        wShader: WorldShaderProgram,
        skShader: SkyShaderProgram,
        frames: List<RbxInstance>,
        lighting: com.example.rbx.model.LightingSettings
    ) {
        val vpProj = FloatArray(16)
        val vpView = FloatArray(16)
        val vpViewProj = FloatArray(16)
        val pBuf = vpPixelBuf ?: ByteBuffer.allocateDirect(vpSize * vpSize * 4)
            .order(ByteOrder.nativeOrder()).also { vpPixelBuf = it }

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, vpFbo)
        GLES30.glViewport(0, 0, vpSize, vpSize)

        for (vf in frames.take(4)) {
            val parts = vf.getDescendants().filter { it.isBasePart && it.transparency < 0.99f }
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
                val (gpuMesh, scale, offset) = resolvePartGeometry(part)
                val finalCf = if (offset != Vec3.ZERO) part.cframe * CFrame.fromTranslation(offset.x, offset.y, offset.z) else part.cframe
                drawSingleGeometry(wShader, part, finalCf, scale, gpuMesh, null, null, null)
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

    private fun computeSunDirection(clockTime: Float, latDeg: Float): Vec3 {
        val hourAngle = ((clockTime - 12f) / 24f) * (2f * PI.toFloat())
        val latRad = latDeg * (PI.toFloat() / 180f)
        val y = cos(hourAngle) * cos(latRad * 0.45f)
        val x = sin(hourAngle)
        val z = -sin(latRad * 0.45f) * 0.6f
        val len = sqrt(x * x + y * y + z * z).coerceAtLeast(0.001f)
        return Vec3(x / len, y / len, z / len)
    }

    private fun computeSunColor(sunElev: Float, brightness: Float): Color3 {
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
        worldShader?.release()
        shadowShader?.release()
        skyShader?.release()
        wireShader?.release()
        particleShader?.release()
        beamShader?.release()
        postFxShader?.release()
        meshLibrary.releaseAll()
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
