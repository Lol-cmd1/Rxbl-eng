package com.example.rbx.engine

import android.opengl.Matrix
import com.example.rbx.model.NormalId
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxPlace
import com.example.rbx.model.Vec3
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Stateless screen projection and spatial ray-picking helpers shared by EngineController.
 */
internal object EngineProjection {

    fun projectWorldToScreen(
        worldPos: Vec3,
        camMats: CameraMatricesSnapshot,
        worldTmp: FloatArray = FloatArray(4),
        clipTmp: FloatArray = FloatArray(4)
    ): Pair<Float, Float>? {
        if (camMats.width <= 1 || camMats.height <= 1) return null
        worldTmp[0] = worldPos.x
        worldTmp[1] = worldPos.y
        worldTmp[2] = worldPos.z
        worldTmp[3] = 1f
        Matrix.multiplyMV(clipTmp, 0, camMats.viewProj, 0, worldTmp, 0)
        val w = clipTmp[3]
        if (w <= 0.05f) return null
        val ndcX = clipTmp[0] / w
        val ndcY = clipTmp[1] / w
        val sx = ((ndcX + 1f) * 0.5f) * camMats.width
        val sy = ((1f - ndcY) * 0.5f) * camMats.height
        if (sx < -180f || sx > camMats.width + 180f || sy < -180f || sy > camMats.height + 180f) {
            return null
        }
        return sx to sy
    }

    fun rayPickClosestPart(
        place: RbxPlace,
        ray: Math3D.Ray,
        rayQueryScratch: ArrayList<RbxInstance>
    ): RbxInstance? {
        place.spatialIndex.ensureUpToDate(place)
        rayQueryScratch.clear()
        place.spatialIndex.queryRay(
            ray.origin.x, ray.origin.y, ray.origin.z,
            ray.direction.x, ray.direction.y, ray.direction.z,
            2500f,
            rayQueryScratch
        )
        var closestDist = Float.MAX_VALUE
        var hit: RbxInstance? = null
        for (i in rayQueryScratch.indices) {
            val part = rayQueryScratch[i]
            val toPart = part.cframe.position - ray.origin
            val tProj = toPart.dot(ray.direction)
            val rad = part.cachedBoundingRadius + 0.5f
            if (tProj < -rad) continue
            if (toPart.lengthSq() - tProj * tProj > rad * rad) continue
            val dist = Math3D.rayIntersectsObb(ray, part.cframe, part.size)
            if (dist != null && dist < closestDist) {
                closestDist = dist
                hit = part
            }
        }
        return hit
    }

    fun findNearestActivePrompt(
        place: RbxPlace,
        avatarPos: Vec3,
        camMats: CameraMatricesSnapshot,
        worldTmp: FloatArray,
        clipTmp: FloatArray
    ): ActivePromptUi? {
        if (camMats.width <= 1 || camMats.height <= 1) return null
        var bestPrompt: RbxInstance? = null
        var bestDist = Float.MAX_VALUE
        var bestPos = Vec3.ZERO

        for (prompt in place.proximityPrompts) {
            if (!prompt.promptEnabled) continue
            val host = prompt.parent ?: continue
            val pos = when {
                host.isBasePart -> host.cframe.position + Vec3(0f, host.size.y * 0.5f + 1.2f, 0f)
                host.className == "Model" -> {
                    val firstPart = host.children.firstOrNull { it.isBasePart } ?: continue
                    firstPart.cframe.position + Vec3(0f, firstPart.size.y * 0.5f + 1.2f, 0f)
                }
                else -> continue
            }
            val d = (pos - avatarPos).length()
            if (d <= prompt.maxActivationDistance && d < bestDist) {
                bestDist = d
                bestPrompt = prompt
                bestPos = pos
            }
        }
        val prompt = bestPrompt ?: return null
        val (sx, sy) = projectWorldToScreen(bestPos, camMats, worldTmp, clipTmp) ?: return null
        return ActivePromptUi(
            promptId = prompt.id,
            actionText = prompt.actionText,
            objectText = prompt.objectText,
            holdDuration = prompt.holdDuration,
            keyboardKey = prompt.keyboardKeyCode,
            screenX = sx,
            screenY = sy,
            viewWidth = camMats.width,
            viewHeight = camMats.height
        )
    }

    fun projectSurfaceGuis(
        placeSurfaceGuis: List<RbxInstance>,
        playerSurfaceGuis: List<RbxInstance>,
        camPos: Vec3,
        camTarget: Vec3,
        camMats: CameraMatricesSnapshot,
        worldTmp: FloatArray,
        clipTmp: FloatArray
    ): List<ProjectedSurfaceGui> {
        if (camMats.width <= 1 || camMats.height <= 1) return emptyList()
        if (placeSurfaceGuis.isEmpty() && playerSurfaceGuis.isEmpty()) return emptyList()
        val candidates = ArrayList<RbxInstance>()
        for (i in placeSurfaceGuis.indices) {
            val d = placeSurfaceGuis[i]
            if (d.guiEnabled) candidates.add(d)
        }
        for (i in playerSurfaceGuis.indices) {
            val d = playerSurfaceGuis[i]
            if (d.guiEnabled) candidates.add(d)
        }
        if (candidates.isEmpty()) return emptyList()
        val result = ArrayList<ProjectedSurfaceGui>(candidates.size)

        val camDir = (camTarget - camPos).normalized()
        val camRight = camDir.cross(Vec3.UP).normalized().let {
            if (it.lengthSq() < 1e-4f) Vec3(1f, 0f, 0f) else it
        }
        val camUp = camRight.cross(camDir).normalized()

        for (sg in candidates) {
            val targetPart = sg.adornee ?: sg.parent?.takeIf { it.isBasePart } ?: continue
            val half = targetPart.size * 0.5f
            val (localOffset, localU, localV, halfW, halfH) = when (sg.surfaceFace) {
                NormalId.Front -> arrayOf(Vec3(0f, 0f, -half.z - 0.04f), Vec3(-1f, 0f, 0f), Vec3(0f, -1f, 0f), half.x, half.y)
                NormalId.Back -> arrayOf(Vec3(0f, 0f, half.z + 0.04f), Vec3(1f, 0f, 0f), Vec3(0f, -1f, 0f), half.x, half.y)
                NormalId.Top -> arrayOf(Vec3(0f, half.y + 0.04f, 0f), Vec3(1f, 0f, 0f), Vec3(0f, 0f, 1f), half.x, half.z)
                NormalId.Bottom -> arrayOf(Vec3(0f, -half.y - 0.04f, 0f), Vec3(1f, 0f, 0f), Vec3(0f, 0f, -1f), half.x, half.z)
                NormalId.Right -> arrayOf(Vec3(half.x + 0.04f, 0f, 0f), Vec3(0f, 0f, -1f), Vec3(0f, -1f, 0f), half.z, half.y)
                NormalId.Left -> arrayOf(Vec3(-half.x - 0.04f, 0f, 0f), Vec3(0f, 0f, 1f), Vec3(0f, -1f, 0f), half.z, half.y)
            }
            val off = localOffset as Vec3
            val uLocal = localU as Vec3
            val vLocal = localV as Vec3
            val hw = halfW as Float
            val hh = halfH as Float

            val worldAnchor = targetPart.cframe.pointToWorldSpace(off)
            val worldNormal = targetPart.cframe.vectorToWorldSpace(sg.surfaceFace.localNormal).normalized()
            val toCam = (camPos - worldAnchor).normalized()
            val alwaysOnTop = (sg.getRawProperty("AlwaysOnTop") as? Boolean) == true
            if (!alwaysOnTop && worldNormal.dot(toCam) < 0.05f) continue

            val dist = (worldAnchor - camPos).length()
            if (dist > sg.maxDistance || dist < 0.3f) continue
            val (sx, sy) = projectWorldToScreen(worldAnchor, camMats, worldTmp, clipTmp) ?: continue

            val worldU = targetPart.cframe.vectorToWorldSpace(uLocal).normalized()
            val worldV = targetPart.cframe.vectorToWorldSpace(vLocal).normalized()
            val pTL = projectWorldToScreen(worldAnchor - worldU * hw - worldV * hh, camMats, worldTmp, clipTmp)
            val pTR = projectWorldToScreen(worldAnchor + worldU * hw - worldV * hh, camMats, worldTmp, clipTmp)
            val pBL = projectWorldToScreen(worldAnchor - worldU * hw + worldV * hh, camMats, worldTmp, clipTmp)

            val (wPx, hPx, rotZDeg) = if (pTL != null && pTR != null && pBL != null) {
                val dxU = pTR.first - pTL.first
                val dyU = pTR.second - pTL.second
                val dxV = pBL.first - pTL.first
                val dyV = pBL.second - pTL.second
                val w = hypot(dxU.toDouble(), dyU.toDouble()).toFloat().coerceIn(36f, camMats.width * 1.4f)
                val h = hypot(dxV.toDouble(), dyV.toDouble()).toFloat().coerceIn(24f, camMats.height * 1.4f)
                val roll = Math.toDegrees(atan2(dyU.toDouble(), dxU.toDouble())).toFloat()
                Triple(w, h, roll)
            } else {
                val fallbackScale = (30f / dist.coerceAtLeast(8f)).coerceIn(0.4f, 1.4f)
                Triple(180f * fallbackScale, 100f * fallbackScale, 0f)
            }

            val nRight = worldNormal.dot(camRight)
            val nUp = worldNormal.dot(camUp)
            val nFwd = (-worldNormal).dot(camDir).coerceAtLeast(0.05f)
            val rotYDeg = (-Math.toDegrees(atan2(nRight.toDouble(), nFwd.toDouble()))).toFloat().coerceIn(-68f, 68f)
            val rotXDeg = Math.toDegrees(atan2(nUp.toDouble(), nFwd.toDouble())).toFloat().coerceIn(-68f, 68f)

            result.add(
                ProjectedSurfaceGui(
                    surfaceGui = sg,
                    screenX = sx,
                    screenY = sy,
                    widthPx = wPx,
                    heightPx = hPx,
                    rotationXDeg = rotXDeg,
                    rotationYDeg = rotYDeg,
                    rotationZDeg = rotZDeg,
                    viewWidth = camMats.width,
                    viewHeight = camMats.height,
                    distance = dist
                )
            )
        }
        result.sortByDescending { it.distance }
        return result
    }

    fun projectBillboards(
        placeBillboards: List<RbxInstance>,
        playerBillboards: List<RbxInstance>,
        avatarPos: Vec3,
        camPos: Vec3,
        camMats: CameraMatricesSnapshot,
        worldTmp: FloatArray,
        clipTmp: FloatArray
    ): List<ProjectedBillboard> {
        if (camMats.width <= 1 || camMats.height <= 1) return emptyList()
        if (placeBillboards.isEmpty() && playerBillboards.isEmpty()) return emptyList()
        val candidates = ArrayList<RbxInstance>()
        for (i in placeBillboards.indices) {
            val d = placeBillboards[i]
            if (d.guiEnabled) candidates.add(d)
        }
        for (i in playerBillboards.indices) {
            val d = playerBillboards[i]
            if (d.guiEnabled) candidates.add(d)
        }
        if (candidates.isEmpty()) return emptyList()
        val result = ArrayList<ProjectedBillboard>(candidates.size)

        for (bb in candidates) {
            val targetPart = bb.adornee ?: bb.parent?.takeIf { it.isBasePart }
            val anchorPos = when {
                targetPart != null -> targetPart.cframe.position + bb.studsOffset
                bb.parent?.name == "Head" || bb.parent?.name == "HumanoidRootPart" ->
                    avatarPos + Vec3(0f, 2.3f, 0f) + bb.studsOffset
                else -> continue
            }
            val dist = (anchorPos - camPos).length()
            if (dist > bb.maxDistance || dist < 0.25f) continue

            val (sx, sy) = projectWorldToScreen(anchorPos, camMats, worldTmp, clipTmp) ?: continue
            result.add(
                ProjectedBillboard(
                    billboard = bb,
                    screenX = sx,
                    screenY = sy,
                    viewWidth = camMats.width,
                    viewHeight = camMats.height,
                    distance = dist
                )
            )
        }
        result.sortByDescending { it.distance }
        return result
    }
}
