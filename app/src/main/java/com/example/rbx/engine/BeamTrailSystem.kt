package com.example.rbx.engine

import com.example.rbx.model.Color3
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxPlace
import com.example.rbx.model.Vec3

data class BeamRibbonRender(
    val vertices: FloatArray, // pos(3), uv(2) = 5 floats per vertex (triangle strip)
    val vertexCount: Int,
    val color: Color3,
    val alpha: Float,
    val lightEmission: Float,
    val textureId: String,
    val texOffset: Float
)

/**
 * Steps active Roblox Beam (cubic Bezier spline between Attachment0..Attachment1)
 * and Trail (motion ribbon history) instances into camera-aligned triangle-strip ribbons.
 */
class BeamTrailSystem(private val place: RbxPlace) {

    private data class TrailSample(
        val p0: Vec3,
        val p1: Vec3,
        val timestamp: Float
    )

    private val trailHistories = HashMap<String, ArrayDeque<TrailSample>>()
    private var simTime = 0f

    fun step(dt: Float) {
        simTime += dt
        for (inst in place.beamsAndTrails) {
            if (inst.className != "Trail") continue
            val history = trailHistories.getOrPut(inst.id) { ArrayDeque() }
            val maxAge = inst.particleLifetime.coerceIn(0.05f, 10f)
            while (history.isNotEmpty() && simTime - history.first().timestamp > maxAge) {
                history.removeFirst()
            }
            if (!inst.emitterEnabled) continue
            val a0 = inst.attachment0
            val a1 = inst.attachment1
            val p0: Vec3
            val p1: Vec3
            if (a0 != null && a1 != null) {
                p0 = a0.resolveWorldCFrame().position
                p1 = a1.resolveWorldCFrame().position
            } else {
                val host = inst.parent?.takeIf { it.isBasePart } ?: continue
                p0 = host.cframe.pointToWorldSpace(Vec3(0f, host.size.y * 0.45f, 0f))
                p1 = host.cframe.pointToWorldSpace(Vec3(0f, -host.size.y * 0.45f, 0f))
            }
            val last = history.lastOrNull()
            val moved = if (last == null) 999f else ((p0 - last.p0).length() + (p1 - last.p1).length()) * 0.5f
            if (moved >= inst.trailMinLength) {
                history.addLast(TrailSample(p0, p1, simTime))
                if (history.size > 48) history.removeFirst()
            }
        }
    }

    fun snapshotRibbons(cameraPos: Vec3): List<BeamRibbonRender> {
        if (place.beamsAndTrails.isEmpty()) return emptyList()
        val out = ArrayList<BeamRibbonRender>(place.beamsAndTrails.size)
        for (inst in place.beamsAndTrails) {
            if (!inst.emitterEnabled || inst.transparency >= 0.99f) continue
            when (inst.className) {
                "Beam" -> buildBeamRibbon(inst, cameraPos)?.let { out.add(it) }
                "Trail" -> buildTrailRibbon(inst)?.let { out.add(it) }
            }
        }
        return out
    }

    private fun buildBeamRibbon(beam: RbxInstance, cameraPos: Vec3): BeamRibbonRender? {
        val a0 = beam.attachment0 ?: return null
        val a1 = beam.attachment1 ?: return null
        val cf0 = a0.resolveWorldCFrame()
        val cf1 = a1.resolveWorldCFrame()
        val p0 = cf0.position
        val p3 = cf1.position
        if ((p3 - p0).lengthSq() < 0.0001f) return null

        val p1 = p0 + cf0.rightVector * beam.beamCurveSize0
        val p2 = p3 - cf1.rightVector * beam.beamCurveSize1

        val segments = 16
        val verts = FloatArray((segments + 1) * 2 * 5)
        var ptr = 0
        var prevSide = Vec3(0f, 1f, 0f)

        for (i in 0..segments) {
            val t = i.toFloat() / segments
            val u = 1f - t
            val pos = p0 * (u * u * u) +
                p1 * (3f * u * u * t) +
                p2 * (3f * u * t * t) +
                p3 * (t * t * t)

            val tangent = (
                (p1 - p0) * (3f * u * u) +
                    (p2 - p1) * (6f * u * t) +
                    (p3 - p2) * (3f * t * t)
                ).normalized().let { if (it.lengthSq() < 1e-6f) (p3 - p0).normalized() else it }

            val toCam = (cameraPos - pos).normalized()
            var side = tangent.cross(toCam).normalized()
            if (side.lengthSq() < 1e-6f) side = prevSide else prevSide = side

            val halfW = (beam.beamWidth0 + (beam.beamWidth1 - beam.beamWidth0) * t) * 0.5f
            val top = pos + side * halfW
            val bot = pos - side * halfW

            verts[ptr++] = top.x; verts[ptr++] = top.y; verts[ptr++] = top.z
            verts[ptr++] = t; verts[ptr++] = 0f

            verts[ptr++] = bot.x; verts[ptr++] = bot.y; verts[ptr++] = bot.z
            verts[ptr++] = t; verts[ptr++] = 1f
        }

        return BeamRibbonRender(
            vertices = verts,
            vertexCount = (segments + 1) * 2,
            color = beam.particleColor,
            alpha = (1f - beam.transparency).coerceIn(0f, 1f),
            lightEmission = beam.particleLightEmission,
            textureId = beam.textureId,
            texOffset = (simTime * beam.beamTextureSpeed) % 1f
        )
    }

    private fun buildTrailRibbon(trail: RbxInstance): BeamRibbonRender? {
        val history = trailHistories[trail.id] ?: return null
        if (history.size < 2) return null
        val count = history.size
        val verts = FloatArray(count * 2 * 5)
        var ptr = 0
        history.forEachIndexed { idx, sample ->
            val u = idx.toFloat() / (count - 1).coerceAtLeast(1)
            verts[ptr++] = sample.p0.x; verts[ptr++] = sample.p0.y; verts[ptr++] = sample.p0.z
            verts[ptr++] = u; verts[ptr++] = 0f

            verts[ptr++] = sample.p1.x; verts[ptr++] = sample.p1.y; verts[ptr++] = sample.p1.z
            verts[ptr++] = u; verts[ptr++] = 1f
        }
        return BeamRibbonRender(
            vertices = verts,
            vertexCount = count * 2,
            color = trail.particleColor,
            alpha = (1f - trail.transparency).coerceIn(0f, 1f),
            lightEmission = trail.particleLightEmission,
            textureId = trail.textureId,
            texOffset = 0f
        )
    }
}
