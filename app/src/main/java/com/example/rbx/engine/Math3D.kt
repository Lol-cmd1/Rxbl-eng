package com.example.rbx.engine

import android.opengl.Matrix
import com.example.rbx.model.CFrame
import com.example.rbx.model.Vec3
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

object Math3D {

    fun perspective(fovDeg: Float, aspect: Float, near: Float, far: Float, out: FloatArray = FloatArray(16)): FloatArray {
        Matrix.perspectiveM(out, 0, fovDeg, aspect.coerceAtLeast(0.1f), near, far)
        return out
    }

    fun lookAt(eye: Vec3, center: Vec3, up: Vec3 = Vec3.UP, out: FloatArray = FloatArray(16)): FloatArray {
        Matrix.setLookAtM(
            out, 0,
            eye.x, eye.y, eye.z,
            center.x, center.y, center.z,
            up.x, up.y, up.z
        )
        return out
    }

    fun ortho(left: Float, right: Float, bottom: Float, top: Float, near: Float, far: Float, out: FloatArray = FloatArray(16)): FloatArray {
        Matrix.orthoM(out, 0, left, right, bottom, top, near, far)
        return out
    }

    fun multiply(lhs: FloatArray, rhs: FloatArray, out: FloatArray = FloatArray(16)): FloatArray {
        Matrix.multiplyMM(out, 0, lhs, 0, rhs, 0)
        return out
    }

    data class Ray(val origin: Vec3, val direction: Vec3)

    fun screenPointToRay(
        touchX: Float,
        touchY: Float,
        viewWidth: Int,
        viewHeight: Int,
        invViewProj: FloatArray
    ): Ray {
        if (viewWidth <= 0 || viewHeight <= 0) return Ray(Vec3.ZERO, Vec3(0f, 0f, -1f))
        val ndcX = (2f * touchX) / viewWidth - 1f
        val ndcY = 1f - (2f * touchY) / viewHeight

        val nearNdc = floatArrayOf(ndcX, ndcY, -1f, 1f)
        val farNdc = floatArrayOf(ndcX, ndcY, 1f, 1f)
        val nearWorld = FloatArray(4)
        val farWorld = FloatArray(4)

        Matrix.multiplyMV(nearWorld, 0, invViewProj, 0, nearNdc, 0)
        Matrix.multiplyMV(farWorld, 0, invViewProj, 0, farNdc, 0)

        val nw = if (abs(nearWorld[3]) > 1e-6f) nearWorld[3] else 1f
        val fw = if (abs(farWorld[3]) > 1e-6f) farWorld[3] else 1f

        val pNear = Vec3(nearWorld[0] / nw, nearWorld[1] / nw, nearWorld[2] / nw)
        val pFar = Vec3(farWorld[0] / fw, farWorld[1] / fw, farWorld[2] / fw)
        return Ray(pNear, (pFar - pNear).normalized())
    }

    /**
     * Exact Ray-OBB slab intersection in part object space. Returns distance along ray or null.
     */
    fun rayIntersectsObb(ray: Ray, cframe: CFrame, size: Vec3): Float? {
        val localOrigin = cframe.pointToObjectSpace(ray.origin)
        val localDir = cframe.vectorToObjectSpace(ray.direction)
        val half = size * 0.5f

        var tMin = 0f
        var tMax = Float.MAX_VALUE

        val axes = arrayOf(
            Triple(localOrigin.x, localDir.x, half.x),
            Triple(localOrigin.y, localDir.y, half.y),
            Triple(localOrigin.z, localDir.z, half.z)
        )
        for ((o, d, h) in axes) {
            if (abs(d) < 1e-6f) {
                if (o < -h || o > h) return null
            } else {
                var t1 = (-h - o) / d
                var t2 = (h - o) / d
                if (t1 > t2) {
                    val tmp = t1; t1 = t2; t2 = tmp
                }
                tMin = max(tMin, t1)
                tMax = min(tMax, t2)
                if (tMin > tMax) return null
            }
        }
        return tMin
    }
}
