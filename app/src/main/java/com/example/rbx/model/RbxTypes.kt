package com.example.rbx.model

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class Vec3(val x: Float = 0f, val y: Float = 0f, val z: Float = 0f) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = Vec3(x * s, y * s, z * s)
    operator fun div(s: Float) = if (s != 0f) Vec3(x / s, y / s, z / s) else ZERO
    operator fun unaryMinus() = Vec3(-x, -y, -z)

    fun dot(o: Vec3): Float = x * o.x + y * o.y + z * o.z
    fun cross(o: Vec3): Vec3 = Vec3(
        y * o.z - z * o.y,
        z * o.x - x * o.z,
        x * o.y - y * o.x
    )
    fun lengthSq(): Float = x * x + y * y + z * z
    fun length(): Float = sqrt(lengthSq())
    fun normalized(): Vec3 {
        val len = length()
        return if (len > 1e-6f) Vec3(x / len, y / len, z / len) else ZERO
    }

    companion object {
        val ZERO = Vec3(0f, 0f, 0f)
        val ONE = Vec3(1f, 1f, 1f)
        val UP = Vec3(0f, 1f, 0f)
    }
}

data class Color3(val r: Float = 0.639f, val g: Float = 0.635f, val b: Float = 0.647f) {
    fun toIntArgb(): Int {
        val ri = (r.coerceIn(0f, 1f) * 255f).toInt()
        val gi = (g.coerceIn(0f, 1f) * 255f).toInt()
        val bi = (b.coerceIn(0f, 1f) * 255f).toInt()
        return (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
    }

    fun toHex(): String {
        val ri = (r.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
        val gi = (g.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
        val bi = (b.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255)
        return "%02x%02x%02x".format(java.util.Locale.US, ri, gi, bi)
    }

    fun toHSV(): Triple<Float, Float, Float> {
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val d = max - min
        val h = when {
            d <= 1e-6f -> 0f
            max == r -> ((g - b) / d + (if (g < b) 6f else 0f)) / 6f
            max == g -> ((b - r) / d + 2f) / 6f
            else -> ((r - g) / d + 4f) / 6f
        }
        val s = if (max <= 1e-6f) 0f else d / max
        return Triple(h.coerceIn(0f, 1f), s.coerceIn(0f, 1f), max.coerceIn(0f, 1f))
    }

    companion object {
        val MEDIUM_STONE_GREY = Color3(163f / 255f, 162f / 255f, 165f / 255f)
        val WHITE = Color3(1f, 1f, 1f)
        val BLACK = Color3(0f, 0f, 0f)
        fun fromRgb(r: Int, g: Int, b: Int) = Color3(
            r.coerceIn(0, 255) / 255f,
            g.coerceIn(0, 255) / 255f,
            b.coerceIn(0, 255) / 255f
        )

        fun fromHex(hex: String): Color3 {
            val clean = hex.trim().removePrefix("#")
            if (clean.length == 3) {
                val r = clean[0].toString().repeat(2).toIntOrNull(16) ?: 255
                val g = clean[1].toString().repeat(2).toIntOrNull(16) ?: 255
                val b = clean[2].toString().repeat(2).toIntOrNull(16) ?: 255
                return fromRgb(r, g, b)
            }
            if (clean.length >= 6) {
                val r = clean.substring(0, 2).toIntOrNull(16) ?: 255
                val g = clean.substring(2, 4).toIntOrNull(16) ?: 255
                val b = clean.substring(4, 6).toIntOrNull(16) ?: 255
                return fromRgb(r, g, b)
            }
            return WHITE
        }
    }
}

data class Vec2(val x: Float = 0f, val y: Float = 0f) {
    operator fun plus(o: Vec2) = Vec2(x + o.x, y + o.y)
    operator fun minus(o: Vec2) = Vec2(x - o.x, y - o.y)
    operator fun times(s: Float) = Vec2(x * s, y * s)
    operator fun div(s: Float) = if (s != 0f) Vec2(x / s, y / s) else ZERO
    operator fun unaryMinus() = Vec2(-x, -y)

    companion object {
        val ZERO = Vec2(0f, 0f)
    }
}

data class UDim(val scale: Float = 0f, val offset: Int = 0) {
    fun resolve(parentPx: Float, density: Float): Float = scale * parentPx + offset * density
    companion object {
        val ZERO = UDim(0f, 0)
    }
}

data class UDim2(
    val xScale: Float = 0f,
    val xOffset: Int = 0,
    val yScale: Float = 0f,
    val yOffset: Int = 0
) {
    operator fun plus(o: UDim2) = UDim2(
        xScale + o.xScale,
        xOffset + o.xOffset,
        yScale + o.yScale,
        yOffset + o.yOffset
    )

    operator fun minus(o: UDim2) = UDim2(
        xScale - o.xScale,
        xOffset - o.xOffset,
        yScale - o.yScale,
        yOffset - o.yOffset
    )

    fun lerp(goal: UDim2, alpha: Float): UDim2 = UDim2(
        xScale = xScale + (goal.xScale - xScale) * alpha,
        xOffset = (xOffset + (goal.xOffset - xOffset) * alpha).toInt(),
        yScale = yScale + (goal.yScale - yScale) * alpha,
        yOffset = (yOffset + (goal.yOffset - yOffset) * alpha).toInt()
    )

    companion object {
        val ZERO = UDim2(0f, 0, 0f, 0)
        val FULL = UDim2(1f, 0, 1f, 0)
    }
}

data class RbxRay(
    val origin: Vec3 = Vec3.ZERO,
    val direction: Vec3 = Vec3(0f, 0f, -1f)
) {
    val unit: RbxRay get() = RbxRay(origin, direction.normalized())
    fun closestPoint(point: Vec3): Vec3 {
        val lenSq = direction.lengthSq()
        if (lenSq < 1e-8f) return origin
        val t = ((point - origin).dot(direction) / lenSq).coerceAtLeast(0f)
        return origin + direction * t
    }
    fun distance(point: Vec3): Float = (point - closestPoint(point)).length()
}

data class RbxRect(
    val min: Vec2 = Vec2.ZERO,
    val max: Vec2 = Vec2.ZERO
) {
    val width: Float get() = max.x - min.x
    val height: Float get() = max.y - min.y
}

enum class AvatarRigType(val label: String) {
    R6("R6"),
    R15("R15")
}

enum class NormalId(val token: Int, val localNormal: Vec3) {
    Right(0, Vec3(1f, 0f, 0f)),
    Top(1, Vec3(0f, 1f, 0f)),
    Back(2, Vec3(0f, 0f, 1f)),
    Left(3, Vec3(-1f, 0f, 0f)),
    Bottom(4, Vec3(0f, -1f, 0f)),
    Front(5, Vec3(0f, 0f, -1f));

    companion object {
        fun fromAny(v: Any?): NormalId = when (v) {
            is NormalId -> v
            is Int -> entries.firstOrNull { it.token == v } ?: Front
            is String -> entries.firstOrNull { it.name.equals(v.trim(), ignoreCase = true) }
                ?: v.trim().toIntOrNull()?.let { t -> entries.firstOrNull { it.token == t } }
                ?: Front
            else -> Front
        }
    }
}

enum class EasingStyle {
    Linear, Sine, Back, Quad, Quart, Quint, Bounce, Elastic, Exponential, Circular, Cubic;

    companion object {
        fun fromAny(v: Any?): EasingStyle = when (v) {
            is EasingStyle -> v
            is Int -> entries.getOrElse(v) { Quad }
            is String -> entries.firstOrNull { it.name.equals(v.trim(), ignoreCase = true) } ?: Quad
            else -> Quad
        }
    }
}

enum class EasingDirection {
    In, Out, InOut;

    companion object {
        fun fromAny(v: Any?): EasingDirection = when (v) {
            is EasingDirection -> v
            is Int -> entries.getOrElse(v) { Out }
            is String -> entries.firstOrNull { it.name.equals(v.trim(), ignoreCase = true) } ?: Out
            else -> Out
        }
    }
}

data class TweenInfo(
    val time: Float = 1f,
    val easingStyle: EasingStyle = EasingStyle.Quad,
    val easingDirection: EasingDirection = EasingDirection.Out,
    val repeatCount: Int = 0,
    val reverses: Boolean = false,
    val delayTime: Float = 0f
)

data class ColorSequenceKeypoint(
    val time: Float = 0f,
    val value: Color3 = Color3.WHITE
)

data class ColorSequence(
    val keypoints: List<ColorSequenceKeypoint>
) {
    fun firstColor(): Color3 = keypoints.firstOrNull()?.value ?: Color3.WHITE
    fun sample(t: Float): Color3 {
        if (keypoints.isEmpty()) return Color3.WHITE
        val tc = t.coerceIn(0f, 1f)
        if (tc <= keypoints.first().time) return keypoints.first().value
        if (tc >= keypoints.last().time) return keypoints.last().value
        for (i in 0 until keypoints.size - 1) {
            val a = keypoints[i]
            val b = keypoints[i + 1]
            if (tc in a.time..b.time) {
                val span = (b.time - a.time).coerceAtLeast(1e-5f)
                val f = ((tc - a.time) / span).coerceIn(0f, 1f)
                return Color3(
                    a.value.r + (b.value.r - a.value.r) * f,
                    a.value.g + (b.value.g - a.value.g) * f,
                    a.value.b + (b.value.b - a.value.b) * f
                )
            }
        }
        return keypoints.last().value
    }
    companion object {
        fun single(color: Color3) = ColorSequence(
            listOf(ColorSequenceKeypoint(0f, color), ColorSequenceKeypoint(1f, color))
        )
    }
}

data class NumberSequenceKeypoint(
    val time: Float = 0f,
    val value: Float = 0f,
    val envelope: Float = 0f
)

data class NumberSequence(
    val keypoints: List<NumberSequenceKeypoint>
) {
    fun firstValue(): Float = keypoints.firstOrNull()?.value ?: 0f
    fun sample(t: Float): Float {
        if (keypoints.isEmpty()) return 0f
        val tc = t.coerceIn(0f, 1f)
        if (tc <= keypoints.first().time) return keypoints.first().value
        if (tc >= keypoints.last().time) return keypoints.last().value
        for (i in 0 until keypoints.size - 1) {
            val a = keypoints[i]
            val b = keypoints[i + 1]
            if (tc in a.time..b.time) {
                val span = (b.time - a.time).coerceAtLeast(1e-5f)
                val f = ((tc - a.time) / span).coerceIn(0f, 1f)
                return a.value + (b.value - a.value) * f
            }
        }
        return keypoints.last().value
    }
}

data class NumberRange(
    val min: Float = 0f,
    val max: Float = 0f
) {
    fun mid(): Float = (min + max) * 0.5f
}

/**
 * Roblox CFrame: 3D position + 3x3 orthonormal rotation matrix (row-major R00..R22).
 */
data class CFrame(
    val position: Vec3 = Vec3.ZERO,
    val r00: Float = 1f, val r01: Float = 0f, val r02: Float = 0f,
    val r10: Float = 0f, val r11: Float = 1f, val r12: Float = 0f,
    val r20: Float = 0f, val r21: Float = 0f, val r22: Float = 1f
) {
    val rightVector: Vec3 get() = Vec3(r00, r10, r20)
    val upVector: Vec3 get() = Vec3(r01, r11, r21)
    val lookVector: Vec3 get() = Vec3(-r02, -r12, -r22)
    val xVector: Vec3 get() = Vec3(r00, r10, r20)
    val yVector: Vec3 get() = Vec3(r01, r11, r21)
    val zVector: Vec3 get() = Vec3(r02, r12, r22)

    fun getComponents(): List<Float> = listOf(
        position.x, position.y, position.z,
        r00, r01, r02,
        r10, r11, r12,
        r20, r21, r22
    )

    fun orthonormalize(): CFrame {
        val x = xVector.normalized().let { if (it.lengthSq() < 1e-6f) Vec3(1f, 0f, 0f) else it }
        var z = x.cross(yVector).normalized()
        if (z.lengthSq() < 1e-6f) z = zVector.normalized().let { if (it.lengthSq() < 1e-6f) Vec3(0f, 0f, 1f) else it }
        val y = z.cross(x).normalized()
        return CFrame(
            position = position,
            r00 = x.x, r01 = y.x, r02 = z.x,
            r10 = x.y, r11 = y.y, r12 = z.y,
            r20 = x.z, r21 = y.z, r22 = z.z
        )
    }

    operator fun times(other: CFrame): CFrame {
        val nx = r00 * other.position.x + r01 * other.position.y + r02 * other.position.z + position.x
        val ny = r10 * other.position.x + r11 * other.position.y + r12 * other.position.z + position.y
        val nz = r20 * other.position.x + r21 * other.position.y + r22 * other.position.z + position.z
        return CFrame(
            position = Vec3(nx, ny, nz),
            r00 = r00 * other.r00 + r01 * other.r10 + r02 * other.r20,
            r01 = r00 * other.r01 + r01 * other.r11 + r02 * other.r21,
            r02 = r00 * other.r02 + r01 * other.r12 + r02 * other.r22,
            r10 = r10 * other.r00 + r11 * other.r10 + r12 * other.r20,
            r11 = r10 * other.r01 + r11 * other.r11 + r12 * other.r21,
            r12 = r10 * other.r02 + r11 * other.r12 + r12 * other.r22,
            r20 = r20 * other.r00 + r21 * other.r10 + r22 * other.r20,
            r21 = r20 * other.r01 + r21 * other.r11 + r22 * other.r21,
            r22 = r20 * other.r02 + r21 * other.r12 + r22 * other.r22,
        )
    }

    fun pointToWorldSpace(v: Vec3): Vec3 = Vec3(
        r00 * v.x + r01 * v.y + r02 * v.z + position.x,
        r10 * v.x + r11 * v.y + r12 * v.z + position.y,
        r20 * v.x + r21 * v.y + r22 * v.z + position.z
    )

    fun pointToObjectSpace(v: Vec3): Vec3 {
        val dx = v.x - position.x
        val dy = v.y - position.y
        val dz = v.z - position.z
        return Vec3(
            r00 * dx + r10 * dy + r20 * dz,
            r01 * dx + r11 * dy + r21 * dz,
            r02 * dx + r12 * dy + r22 * dz
        )
    }

    fun vectorToObjectSpace(v: Vec3): Vec3 = Vec3(
        r00 * v.x + r10 * v.y + r20 * v.z,
        r01 * v.x + r11 * v.y + r21 * v.z,
        r02 * v.x + r12 * v.y + r22 * v.z
    )

    fun vectorToWorldSpace(v: Vec3): Vec3 = Vec3(
        r00 * v.x + r01 * v.y + r02 * v.z,
        r10 * v.x + r11 * v.y + r12 * v.z,
        r20 * v.x + r21 * v.y + r22 * v.z
    )

    fun inverse(): CFrame {
        val invPos = Vec3(
            -(r00 * position.x + r10 * position.y + r20 * position.z),
            -(r01 * position.x + r11 * position.y + r21 * position.z),
            -(r02 * position.x + r12 * position.y + r22 * position.z)
        )
        return CFrame(
            position = invPos,
            r00 = r00, r01 = r10, r02 = r20,
            r10 = r01, r11 = r11, r12 = r21,
            r20 = r02, r21 = r12, r22 = r22
        )
    }

    fun toGlMatrixColumnMajor(scale: Vec3 = Vec3.ONE, out: FloatArray = FloatArray(16)): FloatArray =
        toGlMatrixColumnMajor(scale.x, scale.y, scale.z, out)

    fun toGlMatrixColumnMajor(sx: Float, sy: Float, sz: Float, out: FloatArray = FloatArray(16)): FloatArray {
        out[0] = r00 * sx
        out[1] = r10 * sx
        out[2] = r20 * sx
        out[3] = 0f

        out[4] = r01 * sy
        out[5] = r11 * sy
        out[6] = r21 * sy
        out[7] = 0f

        out[8] = r02 * sz
        out[9] = r12 * sz
        out[10] = r22 * sz
        out[11] = 0f

        out[12] = position.x
        out[13] = position.y
        out[14] = position.z
        out[15] = 1f
        return out
    }

    fun toEulerAnglesXYZ(): Triple<Float, Float, Float> {
        val ry = kotlin.math.asin(r02.coerceIn(-1f, 1f))
        val rx: Float
        val rz: Float
        if (kotlin.math.abs(r02) < 0.9999f) {
            rx = kotlin.math.atan2(-r12, r22)
            rz = kotlin.math.atan2(-r01, r00)
        } else {
            rx = kotlin.math.atan2(r21, r11)
            rz = 0f
        }
        return Triple(rx, ry, rz)
    }

    fun toOrientation(): Triple<Float, Float, Float> {
        val rx = kotlin.math.asin((-r12).coerceIn(-1f, 1f))
        val ry: Float
        val rz: Float
        if (kotlin.math.abs(r12) < 0.9999f) {
            ry = kotlin.math.atan2(r02, r22)
            rz = kotlin.math.atan2(r10, r11)
        } else {
            ry = kotlin.math.atan2(-r20, r00)
            rz = 0f
        }
        return Triple(rx, ry, rz)
    }

    companion object {
        val IDENTITY = CFrame()

        fun fromTranslation(x: Float, y: Float, z: Float) = CFrame(position = Vec3(x, y, z))

        fun fromAxisAngle(axis: Vec3, angle: Float): CFrame {
            val n = axis.normalized()
            if (n.lengthSq() < 1e-6f) return IDENTITY
            val c = cos(angle)
            val s = sin(angle)
            val t = 1f - c
            return CFrame(
                r00 = t * n.x * n.x + c,
                r01 = t * n.x * n.y - s * n.z,
                r02 = t * n.x * n.z + s * n.y,
                r10 = t * n.x * n.y + s * n.z,
                r11 = t * n.y * n.y + c,
                r12 = t * n.y * n.z - s * n.x,
                r20 = t * n.x * n.z - s * n.y,
                r21 = t * n.y * n.z + s * n.x,
                r22 = t * n.z * n.z + c
            )
        }

        fun fromAnglesXYZ(rx: Float, ry: Float, rz: Float): CFrame {
            val cx = cos(rx); val sx = sin(rx)
            val cy = cos(ry); val sy = sin(ry)
            val cz = cos(rz); val sz = sin(rz)
            // Rx * Ry * Rz
            return CFrame(
                r00 = cy * cz,
                r01 = -cy * sz,
                r02 = sy,
                r10 = sx * sy * cz + cx * sz,
                r11 = -sx * sy * sz + cx * cz,
                r12 = -sx * cy,
                r20 = -cx * sy * cz + sx * sz,
                r21 = cx * sy * sz + sx * cz,
                r22 = cx * cy
            )
        }

        fun fromOrientationYXZ(rx: Float, ry: Float, rz: Float): CFrame {
            val cy = cos(ry); val sy = sin(ry)
            val cx = cos(rx); val sx = sin(rx)
            val cz = cos(rz); val sz = sin(rz)
            val yCFrame = CFrame(r00 = cy, r02 = sy, r20 = -sy, r22 = cy)
            val xCFrame = CFrame(r11 = cx, r12 = -sx, r21 = sx, r22 = cx)
            val zCFrame = CFrame(r00 = cz, r01 = -sz, r10 = sz, r11 = cz)
            return yCFrame * xCFrame * zCFrame
        }

        fun lookAt(eye: Vec3, target: Vec3, upHint: Vec3 = Vec3.UP): CFrame {
            val forward = (target - eye).normalized()
            if (forward.lengthSq() < 1e-6f) return fromTranslation(eye.x, eye.y, eye.z)
            var right = forward.cross(upHint).normalized()
            if (right.lengthSq() < 1e-6f) {
                right = forward.cross(Vec3(0f, 0f, 1f)).normalized()
            }
            val up = right.cross(forward).normalized()
            return CFrame(
                position = eye,
                r00 = right.x, r01 = up.x, r02 = -forward.x,
                r10 = right.y, r11 = up.y, r12 = -forward.y,
                r20 = right.z, r21 = up.z, r22 = -forward.z
            )
        }

        /**
         * Roblox binary format uses compact 1..36 rotation IDs for axis-aligned orientations.
         */
        fun fromBinaryRotationId(id: Int, pos: Vec3): CFrame {
            if (id <= 0 || id > 36) return CFrame(position = pos)
            val orientIndex = id - 1
            // Standard Roblox CFrame orient IDs encode the normal/up basis permutation
            val r0 = orientIndex / 6
            val r1 = orientIndex % 6
            val c0 = axisVec(r0)
            val c1 = axisVec(r1)
            val c2 = c0.cross(c1)
            if (c2.lengthSq() < 0.5f) return CFrame(position = pos)
            return CFrame(
                position = pos,
                r00 = c0.x, r01 = c1.x, r02 = c2.x,
                r10 = c0.y, r11 = c1.y, r12 = c2.y,
                r20 = c0.z, r21 = c1.z, r22 = c2.z
            )
        }

        fun fromMatrix(pos: Vec3, vX: Vec3, vY: Vec3, vZ: Vec3? = null): CFrame {
            val vx = vX.normalized().let { if (it.lengthSq() < 1e-6f) Vec3(1f, 0f, 0f) else it }
            val vy = vY.normalized().let { if (it.lengthSq() < 1e-6f) Vec3(0f, 1f, 0f) else it }
            val vz = (vZ ?: vx.cross(vy)).normalized().let { if (it.lengthSq() < 1e-6f) Vec3(0f, 0f, 1f) else it }
            return CFrame(
                position = pos,
                r00 = vx.x, r01 = vy.x, r02 = vz.x,
                r10 = vx.y, r11 = vy.y, r12 = vz.y,
                r20 = vx.z, r21 = vy.z, r22 = vz.z
            )
        }

        private fun axisVec(idx: Int): Vec3 = when (idx) {
            0 -> Vec3(1f, 0f, 0f)
            1 -> Vec3(0f, 1f, 0f)
            2 -> Vec3(0f, 0f, 1f)
            3 -> Vec3(-1f, 0f, 0f)
            4 -> Vec3(0f, -1f, 0f)
            else -> Vec3(0f, 0f, -1f)
        }
    }
}

enum class PartShape(val token: Int) {
    Ball(0),
    Block(1),
    Cylinder(2),
    Wedge(3),
    CornerWedge(4);

    companion object {
        fun fromToken(v: Int): PartShape = entries.firstOrNull { it.token == v } ?: Block
        fun fromString(s: String): PartShape = when (s.trim().lowercase()) {
            "0", "ball", "sphere" -> Ball
            "2", "cylinder" -> Cylinder
            "3", "wedge" -> Wedge
            "4", "cornerwedge" -> CornerWedge
            else -> Block
        }
    }
}

enum class SurfaceType(val token: Int) {
    Smooth(0),
    Glue(1),
    Weld(2),
    Studs(3),
    Inlet(4),
    Universal(5),
    Hinge(6),
    Motor(7),
    SteppingMotor(8),
    SmoothNoOutlines(10);

    companion object {
        fun fromToken(v: Int): SurfaceType = entries.firstOrNull { it.token == v } ?: Smooth
        fun fromString(s: String): SurfaceType = when (s.trim().lowercase()) {
            "1", "glue" -> Glue
            "2", "weld" -> Weld
            "3", "studs" -> Studs
            "4", "inlet" -> Inlet
            "5", "universal" -> Universal
            "6", "hinge" -> Hinge
            "7", "motor" -> Motor
            "8", "steppingmotor" -> SteppingMotor
            "10", "smoothnooutlines" -> SmoothNoOutlines
            else -> Smooth
        }
    }
}

enum class RbxMaterial(val enumValue: Int, val shaderId: Int) {
    Plastic(256, 0),
    SmoothPlastic(272, 1),
    Wood(512, 2),
    WoodPlanks(528, 3),
    Marble(784, 4),
    Slate(800, 5),
    Concrete(816, 6),
    Granite(832, 7),
    Brick(848, 8),
    Pebble(864, 9),
    Cobblestone(880, 10),
    Rock(896, 5),
    Sandstone(912, 6),
    CorrodedMetal(1040, 11),
    DiamondPlate(1056, 12),
    Foil(1072, 13),
    Metal(1088, 14),
    Grass(1280, 15),
    Sand(1296, 16),
    Fabric(1312, 17),
    Snow(1328, 16),
    Mud(1344, 15),
    Ground(1360, 15),
    Asphalt(1376, 6),
    Salt(1392, 16),
    Ice(1536, 18),
    Glacier(1552, 18),
    Glass(1568, 19),
    ForceField(1584, 20),
    Neon(288, 21),
    CrackedLava(2304, 21),
    Water(2048, 22),
    Air(1792, 0),
    Cardboard(2320, 2),
    Carpet(2336, 17),
    CeramicTiles(2352, 8),
    ClayRoofTiles(2368, 8),
    Leather(2384, 17),
    Plaster(2400, 6),
    RoofShingles(2416, 2),
    Rubber(2432, 1),
    LeafyGrass(1284, 15),
    Sandstone2(912, 6),
    Limestone(928, 6),
    Basalt(944, 5),
    Pavement(960, 6);

    companion object {
        fun fromEnumValue(value: Int): RbxMaterial =
            entries.firstOrNull { it.enumValue == value } ?: Plastic

        fun fromName(name: String): RbxMaterial {
            val trimmed = name.trim()
            trimmed.toIntOrNull()?.let { return fromEnumValue(it) }
            return entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) } ?: Plastic
        }
    }
}
