package com.example.rbx.engine

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import com.example.rbx.model.CFrame
import com.example.rbx.model.PartShape
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxMaterial
import com.example.rbx.model.SurfaceType
import com.example.rbx.model.Vec3
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.min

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
    private val targets = RbxRendererTargets(controller)
    private var glFrameIndex = 0
    private var vpFrameTick = 0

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
        targets.initAll()
        val now = System.nanoTime()
        lastFrameNs = now
        lastFpsTimestampNs = now
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewWidth = width.coerceAtLeast(1)
        viewHeight = height.coerceAtLeast(1)
        GLES30.glViewport(0, 0, viewWidth, viewHeight)
    }

    override fun onDrawFrame(gl: GL10?) {
        try {
            onDrawFrameInternal()
        } catch (oom: OutOfMemoryError) {
            controller.assetManager.shedMemoryCaches(aggressive = true)
            DiagLog.logRateLimited("gl_oom", DiagLog.Severity.ERROR, "GLRenderer", "OutOfMemoryError during GL draw", oom)
        } catch (t: Throwable) {
            DiagLog.logRateLimited(
                "gl_draw_${t::class.java.simpleName}",
                DiagLog.Severity.ERROR,
                "GLRenderer",
                "Render exception: ${t.message}",
                t
            )
        }
    }

    private fun onDrawFrameInternal() {
        glFrameIndex++
        if (controller.assetManager.trimGlRequested) {
            controller.assetManager.trimGlRequested = false
            targets.trimGlTextures()
        }
        val quality = controller.hudState.value.graphicsQuality
        targets.configureTextureBudget(quality)
        val now = System.nanoTime()
        val dt = ((now - lastFrameNs) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.05f)
        lastFrameNs = now
        elapsedSec += dt

        val snapshot = if (controller.isSimulationLoopRunning) {
            val (prevSnap, latestSnap) = controller.readSnapshotPair()
            interpolateSnapshot(prevSnap, latestSnap, now)
        } else {
            controller.stepFrame(dt)
            controller.captureRenderSnapshot()
        }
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
        if (snapshot.viewportFrames.isNotEmpty() && vpFrameTick > 2 && (vpFrameTick % 4 == 2) && targets.vpFbo != 0) {
            targets.renderViewportFramesOffscreen(
                wShader = wShader,
                frames = snapshot.viewportFrames,
                viewportFrameParts = snapshot.viewportFrameParts,
                lighting = snapshot.lighting
            ) { shader, part ->
                val (gpuMesh, scale, offset) = resolvePartGeometry(part)
                val finalCf = if (offset != Vec3.ZERO) part.cframe * CFrame.fromTranslation(offset.x, offset.y, offset.z) else part.cframe
                drawSingleGeometry(shader, part, finalCf, scale, gpuMesh, null, null, null)
            }
        }

        val hasVoxelTerrain = snapshot.terrainChunkMeshes.isNotEmpty()
        val terrainChunks = snapshot.terrainChunkMeshes
        val terrainRev = snapshot.terrainMeshVersion

        val sunDir = targets.computeSunDirection(snapshot.lighting.clockTime, snapshot.lighting.geographicLatitude)
        val sunColor = targets.computeSunColor(sunDir.y, snapshot.lighting.brightness)

        // 1a. Sun Directional Shadow Map Pass
        val shadowsEnabled = snapshot.shadowsEnabled && snapshot.lighting.globalShadows && sunDir.y > -0.05f
        if (shadowsEnabled && targets.shadowFbo != 0) {
            val focus = snapshot.shadowFocus
            val sunEye = focus + sunDir * 160f
            Math3D.ortho(-110f, 110f, -110f, 110f, 10f, 340f, lightProjMatrix)
            Math3D.lookAt(sunEye, focus, Vec3.UP, lightViewMatrix)
            Math3D.multiply(lightProjMatrix, lightViewMatrix, lightViewProjMatrix)

            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targets.shadowFbo)
            GLES30.glViewport(0, 0, targets.shadowSize, targets.shadowSize)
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
        val dynShadowCount = if (snapshot.shadowsEnabled && snapshot.lighting.globalShadows && targets.spotShadowFbo != 0) {
            min(4, snapshot.dynamicLights.size)
        } else 0
        if (dynShadowCount > 0) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targets.spotShadowFbo)
            GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
            GLES30.glCullFace(GLES30.GL_FRONT)
            GLES30.glUseProgram(sShader.programId)
            val quadSize = targets.spotAtlasSize / 2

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

        // Main Pass: bind Post-FX FBO only on HIGH quality when Bloom or DepthOfField is active, else framebuffer 0
        val usePostFx = quality == GraphicsQuality.HIGH &&
            (snapshot.lighting.bloomIntensity > 0.02f || snapshot.lighting.dofEnabled) &&
            postFxShader != null && targets.ensurePostFxFbo(viewWidth, viewHeight)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, if (usePostFx) targets.postFbo else 0)
        GLES30.glViewport(0, 0, viewWidth, viewHeight)
        GLES30.glClearStencil(0)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT or GLES30.GL_STENCIL_BUFFER_BIT)

        var drawCalls = 0

        // 2. Sky Dome + Optional Cubemap + Atmosphere
        val viewNoTrans = viewMatrix.copyOf()
        viewNoTrans[12] = 0f; viewNoTrans[13] = 0f; viewNoTrans[14] = 0f
        Math3D.multiply(projMatrix, viewNoTrans, viewProjNoTrans)

        val cubeTex = targets.resolveSkyboxCubemap(snapshot.lighting)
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
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, targets.shadowTex)
        GLES30.glUniform1i(wShader.uShadowMap, 0)
        GLES30.glUniform1i(wShader.uAlbedoTex, 1)
        GLES30.glUniform1i(wShader.uNormalTex, 2)
        GLES30.glUniform1i(wShader.uRoughnessTex, 3)
        GLES30.glUniform1i(wShader.uMetalnessTex, 4)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE5)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, targets.spotShadowTex)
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

        val envCube = if (cubeTex != 0) cubeTex else targets.ensureProceduralSkyCubemap(sunDir.y)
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
        if (lightCount > 0 && targets.lightTileTex != 0) {
            tileLightGrid.build(snapshot.dynamicLights, viewProjMatrix, snapshot.cameraPos)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE8)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, targets.lightTileTex)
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
                val tex = targets.resolveGlTexture(limb.textureId, glFrameIndex)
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
        if ((hasWaterChunks || hasRefractiveParts) && targets.ensureSceneColorTexture(viewWidth, viewHeight)) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, targets.sceneColorTex)
            GLES30.glCopyTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, 0, 0, viewWidth, viewHeight)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE6)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, targets.sceneColorTex)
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
                val tex = targets.resolveGlTexture(ribbon.textureId, glFrameIndex)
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
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, targets.postColorTex)
            GLES30.glUniform1i(pfx.uSceneTex, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, targets.postDepthStencilTex)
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

        if (quality == GraphicsQuality.LOW) {
            val targetNs = 33_333_333L
            val spentNs = System.nanoTime() - now
            val remainNs = targetNs - spentNs
            if (remainNs > 1_000_000L) {
                try {
                    Thread.sleep(remainNs / 1_000_000L, (remainNs % 1_000_000L).toInt())
                } catch (_: InterruptedException) {
                }
            }
        }
    }

    private fun interpolateSnapshot(
        prev: RenderSnapshot?,
        latest: RenderSnapshot,
        nowNs: Long
    ): RenderSnapshot {
        if (prev == null || prev === latest || latest.snapshotTimeNs <= prev.snapshotTimeNs) return latest
        if ((latest.cameraPos - prev.cameraPos).lengthSq() > 400f) return latest
        val spanNs = (latest.snapshotTimeNs - prev.snapshotTimeNs).coerceIn(1_000_000L, 100_000_000L)
        val alpha = ((nowNs - latest.snapshotTimeNs).toFloat() / spanNs.toFloat()).coerceIn(0f, 1f)
        if (alpha <= 0.001f) return prev.copy(
            opaqueParts = latest.opaqueParts,
            transparentParts = latest.transparentParts,
            viewportFrames = latest.viewportFrames,
            viewportFrameParts = latest.viewportFrameParts,
            terrainChunkMeshes = latest.terrainChunkMeshes,
            terrainMeshVersion = latest.terrainMeshVersion
        )
        if (alpha >= 0.999f) return latest
        val camPos = lerpVec3(prev.cameraPos, latest.cameraPos, alpha)
        val camTarget = lerpVec3(prev.cameraTarget, latest.cameraTarget, alpha)
        val interpLimbs = if (prev.avatarLimbs.size == latest.avatarLimbs.size && latest.avatarLimbs.isNotEmpty()) {
            ArrayList<AvatarLimbRender>(latest.avatarLimbs.size).apply {
                for (i in latest.avatarLimbs.indices) {
                    val p = prev.avatarLimbs[i]
                    val l = latest.avatarLimbs[i]
                    val blendedCf = if ((l.cframe.position - p.cframe.position).lengthSq() < 100f) {
                        l.cframe.copy(position = lerpVec3(p.cframe.position, l.cframe.position, alpha))
                    } else l.cframe
                    add(l.copy(cframe = blendedCf))
                }
            }
        } else {
            latest.avatarLimbs
        }
        return latest.copy(
            cameraPos = camPos,
            cameraTarget = camTarget,
            avatarLimbs = interpLimbs
        )
    }

    private fun lerpVec3(a: Vec3, b: Vec3, t: Float): Vec3 =
        Vec3(
            a.x + (b.x - a.x) * t,
            a.y + (b.y - a.y) * t,
            a.z + (b.z - a.z) * t
        )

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
                part.hasBoneChild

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
                normalizeId = assetMgr::normalizeLookupKey,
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
            val albedoTex = if (bKey.albedoTexId.isNotEmpty()) targets.resolveGlTexture(bKey.albedoTexId, glFrameIndex) else 0
            val normalTex = if (bKey.normalTexId.isNotEmpty()) targets.resolveGlTexture(bKey.normalTexId, glFrameIndex) else 0
            val roughTex = if (bKey.roughnessTexId.isNotEmpty()) targets.resolveGlTexture(bKey.roughnessTexId, glFrameIndex) else 0
            val metalTex = if (bKey.metalnessTexId.isNotEmpty()) targets.resolveGlTexture(bKey.metalnessTexId, glFrameIndex) else 0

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
        val texHandle = targets.resolveGlTexture(texInfo?.textureId ?: part.resolveEffectiveTextureId(), glFrameIndex)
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
        val normalHandle = pbr?.let { targets.resolveGlTexture(it.normalMapId, glFrameIndex) } ?: 0
        if (normalHandle != 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, normalHandle)
            GLES30.glUniform1i(shader.uHasNormalMap, 1)
        } else {
            GLES30.glUniform1i(shader.uHasNormalMap, 0)
        }

        val roughHandle = pbr?.let { targets.resolveGlTexture(it.roughnessMapId, glFrameIndex) } ?: 0
        if (roughHandle != 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, roughHandle)
            GLES30.glUniform1i(shader.uHasRoughnessMap, 1)
        } else {
            GLES30.glUniform1i(shader.uHasRoughnessMap, 0)
        }

        val metalHandle = pbr?.let { targets.resolveGlTexture(it.metalnessMapId, glFrameIndex) } ?: 0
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
                assetMgr.normalizeLookupKey(meshKey.removePrefix("url:"))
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
            } else if (lookupId != null) {
                assetMgr.recordMeshFallbackMissOnce(lookupId)
            }
        }
        return ResolvedGeometry(meshLibrary.meshFor(part.shape), part.size, Vec3.ZERO, null, false)
    }

    private fun resolveLimbMesh(limb: AvatarLimbRender): Pair<MeshLibrary.GpuMesh, Vec3> {
        val key = limb.meshKey
        if (key != null) {
            val lookupId = if (key.startsWith("url:")) {
                controller.assetManager.normalizeLookupKey(key.removePrefix("url:"))
            } else key
            val decoded = lookupId?.let { controller.assetManager.decodedMeshes[it] }
            if (decoded != null) {
                val custom = meshLibrary.getOrUploadCustomMesh(lookupId, decoded)
                val sx = limb.size.x / custom.boundsSize.x.coerceAtLeast(0.001f)
                val sy = limb.size.y / custom.boundsSize.y.coerceAtLeast(0.001f)
                val sz = limb.size.z / custom.boundsSize.z.coerceAtLeast(0.001f)
                return custom.gpuMesh to Vec3(sx, sy, sz)
            } else if (lookupId != null) {
                controller.assetManager.recordMeshFallbackMissOnce(lookupId)
            }
        }
        return meshLibrary.meshFor(limb.shape) to limb.size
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
        targets.release()
    }
}
