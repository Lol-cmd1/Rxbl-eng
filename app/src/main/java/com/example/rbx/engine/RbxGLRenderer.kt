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
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class RenderTelemetry(
    val fps: Int = 0,
    val drawCalls: Int = 0,
    val partCount: Int = 0,
    val visibleParts: Int = 0
)

/**
 * Custom OpenGL ES 3.0 Renderer for .rbxl / .rbxlx environments.
 * Supports Shadow Map FBO, Procedural Sky, FileMesh/CSGMDL custom geometry, GL_TEXTURE_2D decals/textures, R6 Avatar, and Selection Box.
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
    private val meshLibrary = MeshLibrary()
    private val glTextures = HashMap<String, Int>()
    private var skyboxCubeTex = 0
    private var skyboxKey = ""

    // Shadow Map FBO
    private var shadowFbo = 0
    private var shadowTex = 0
    private val shadowSize = 1024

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
    private val modelMatrix = FloatArray(16)

    private val lightPosRange = FloatArray(8 * 4)
    private val lightColorBright = FloatArray(8 * 4)
    private val lightDirCone = FloatArray(8 * 4)

    private var frameCounter = 0
    private var lastFpsTimestampNs = System.nanoTime()
    private var lastFrameNs = System.nanoTime()
    private var elapsedSec = 0f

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
        meshLibrary.initAll()
        initShadowFbo()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewWidth = width.coerceAtLeast(1)
        viewHeight = height.coerceAtLeast(1)
        GLES30.glViewport(0, 0, viewWidth, viewHeight)
    }

    override fun onDrawFrame(gl: GL10?) {
        val now = System.nanoTime()
        val dt = ((now - lastFrameNs) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.05f)
        lastFrameNs = now
        elapsedSec += dt

        controller.stepFrame(dt)

        val snapshot = controller.captureRenderSnapshot()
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

        val sunDir = computeSunDirection(snapshot.lighting.clockTime, snapshot.lighting.geographicLatitude)
        val sunColor = computeSunColor(sunDir.y, snapshot.lighting.brightness)

        // Shadow map pass
        val shadowsEnabled = snapshot.shadowsEnabled && snapshot.lighting.globalShadows && sunDir.y > -0.05f
        if (shadowsEnabled) {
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
                val shadowRad = part.cachedBoundingRadius + 145f
                if ((part.cframe.position - focus).lengthSq() > shadowRad * shadowRad) continue
                val (gpuMesh, scale, offset) = resolvePartGeometry(part)
                val cf = if (offset != Vec3.ZERO) part.cframe * CFrame.fromTranslation(offset.x, offset.y, offset.z) else part.cframe
                cf.toGlMatrixColumnMajor(scale, modelMatrix)
                GLES30.glUniformMatrix4fv(sShader.uModel, 1, false, modelMatrix, 0)
                gpuMesh.draw()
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

        // Main pass
        GLES30.glViewport(0, 0, viewWidth, viewHeight)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

        var drawCalls = 0

        // 1. Sky Dome + Optional Cubemap + Atmosphere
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

        // 2. World Shader uniforms
        GLES30.glUseProgram(wShader.programId)
        GLES30.glUniformMatrix4fv(wShader.uViewProj, 1, false, viewProjMatrix, 0)
        GLES30.glUniformMatrix4fv(wShader.uLightViewProj, 1, false, lightViewProjMatrix, 0)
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

        val lightCount = snapshot.dynamicLights.size.coerceAtMost(8)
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

        // 3. Draw Opaque Parts (with FileMesh, CSGMDL Unions, ChildData fallback, PBR SurfaceAppearance, and Highlights)
        for (part in snapshot.opaqueParts) {
            drawCalls += drawPartOrUnion(wShader, part, snapshot.selectedPartId, snapshot.highlightByPartId[part.id])
        }

        // 4. Draw R6/R15 Avatar Limbs & Accessories
        if (snapshot.showAvatar) {
            GLES30.glUniform1i(wShader.uHasNormalMap, 0)
            GLES30.glUniform1i(wShader.uHasRoughnessMap, 0)
            GLES30.glUniform1i(wShader.uHasMetalnessMap, 0)
            GLES30.glUniform1f(wShader.uHighlightFillAlpha, 0f)
            GLES30.glUniform1f(wShader.uHighlightOutlineAlpha, 0f)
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

        // 5. Draw Transparent Parts
        if (snapshot.transparentParts.isNotEmpty()) {
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            GLES30.glDepthMask(false)
            for (part in snapshot.transparentParts) {
                drawCalls += drawPartOrUnion(wShader, part, snapshot.selectedPartId, snapshot.highlightByPartId[part.id])
            }
            GLES30.glDepthMask(true)
            GLES30.glDisable(GLES30.GL_BLEND)
        }

        // 5b. Draw Billboard Particles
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

        // 5c. Draw Beams & Trails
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

        // 6. Studio Selection Wireframe Box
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

        frameCounter++
        if (now - lastFpsTimestampNs >= 500_000_000L) {
            val secs = (now - lastFpsTimestampNs) / 1_000_000_000.0
            val fps = (frameCounter / secs).toInt()
            frameCounter = 0
            lastFpsTimestampNs = now
            controller.updateTelemetry(
                RenderTelemetry(
                    fps = fps,
                    drawCalls = drawCalls,
                    partCount = snapshot.totalPartCount,
                    visibleParts = snapshot.opaqueParts.size + snapshot.transparentParts.size
                )
            )
        }
    }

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

        val (gpuMesh, scale, offset) = resolvePartGeometry(part)
        val finalCf = if (offset != Vec3.ZERO) {
            part.cframe * CFrame.fromTranslation(offset.x, offset.y, offset.z)
        } else {
            part.cframe
        }
        drawSingleGeometry(shader, part, finalCf, scale, gpuMesh, selectedId, highlight)
        return 1
    }

    private fun drawSingleGeometry(
        shader: WorldShaderProgram,
        part: RbxInstance,
        overrideCf: CFrame,
        overrideSize: Vec3,
        mesh: MeshLibrary.GpuMesh,
        selectedId: String?,
        highlight: HighlightRenderInfo?
    ) {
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

        if (highlight != null) {
            GLES30.glUniform3f(shader.uHighlightFillColor, highlight.fillColor.r, highlight.fillColor.g, highlight.fillColor.b)
            GLES30.glUniform3f(shader.uHighlightOutlineColor, highlight.outlineColor.r, highlight.outlineColor.g, highlight.outlineColor.b)
            GLES30.glUniform1f(shader.uHighlightFillAlpha, highlight.fillAlpha)
            GLES30.glUniform1f(shader.uHighlightOutlineAlpha, highlight.outlineAlpha)
        } else {
            GLES30.glUniform1f(shader.uHighlightFillAlpha, 0f)
            GLES30.glUniform1f(shader.uHighlightOutlineAlpha, 0f)
        }

        val texHandle = resolveGlTexture(part.resolveEffectiveTextureId())
        if (texHandle != 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texHandle)
            GLES30.glUniform1i(shader.uHasTexture, 1)
        } else {
            GLES30.glUniform1i(shader.uHasTexture, 0)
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
    }

    private fun resolvePartGeometry(part: RbxInstance): Triple<MeshLibrary.GpuMesh, Vec3, Vec3> {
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
                return Triple(custom.gpuMesh, Vec3(sx, sy, sz), offset)
            }
        }
        return Triple(meshLibrary.meshFor(part.shape), part.size, Vec3.ZERO)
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
            id?.let { controller.assetManager.decodedBitmaps[it] }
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
        val id = controller.assetManager.normalizeAssetId(rawUrl) ?: return 0
        glTextures[id]?.let { return it }
        val bmp = controller.assetManager.decodedBitmaps[id] ?: return 0
        val texId = uploadBitmapTexture(bmp)
        if (texId != 0) glTextures[id] = texId
        return texId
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

    private fun initShadowFbo() {
        val fbos = IntArray(1)
        val texs = IntArray(1)
        GLES30.glGenFramebuffers(1, fbos, 0)
        GLES30.glGenTextures(1, texs, 0)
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
        meshLibrary.releaseAll()
        if (glTextures.isNotEmpty()) {
            val arr = glTextures.values.toIntArray()
            GLES30.glDeleteTextures(arr.size, arr, 0)
            glTextures.clear()
        }
        if (skyboxCubeTex != 0) GLES30.glDeleteTextures(1, intArrayOf(skyboxCubeTex), 0)
        if (shadowFbo != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(shadowFbo), 0)
        if (shadowTex != 0) GLES30.glDeleteTextures(1, intArrayOf(shadowTex), 0)
    }
}
