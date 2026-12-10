package com.example.rbx.engine

import com.example.rbx.model.Color3
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxPlace
import com.example.rbx.model.Vec3
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

data class ParticleRender(
    val pos: Vec3,
    val size: Float,
    val color: Color3,
    val alpha: Float,
    val additive: Boolean
)

/**
 * Lightweight simulation engine for Roblox ParticleEmitter instances & Luau :Emit(n) bursts.
 */
class ParticleSystem(private val place: RbxPlace) {

    private data class SimParticle(
        var pos: Vec3,
        var vel: Vec3,
        var age: Float,
        val lifetime: Float,
        val baseSize: Float,
        val color: Color3,
        val additive: Boolean
    )

    private val active = ArrayList<SimParticle>(256)
    private val rateAccumulators = HashMap<String, Float>()
    private val maxParticles = 240

    fun step(dt: Float, equippedTool: RbxInstance? = null) {
        val it = active.iterator()
        while (it.hasNext()) {
            val p = it.next()
            p.age += dt
            if (p.age >= p.lifetime) {
                it.remove()
            } else {
                p.pos += p.vel * dt
                p.vel = p.vel + Vec3(0f, 0.45f * dt, 0f)
            }
        }

        for (emitter in place.particleEmitters) {
            if (!emitter.emitterEnabled || emitter.particleRate <= 0.1f) continue
            val origin = resolveEmitterOrigin(emitter, equippedTool) ?: continue
            val acc = (rateAccumulators[emitter.id] ?: 0f) + emitter.particleRate * dt
            val spawnCount = acc.toInt().coerceAtMost(8)
            rateAccumulators[emitter.id] = acc - acc.toInt()
            repeat(spawnCount) {
                spawnOne(emitter, origin)
            }
        }
    }

    fun emitBurst(emitter: RbxInstance, count: Int, equippedTool: RbxInstance? = null, fallbackPos: Vec3? = null) {
        val origin = resolveEmitterOrigin(emitter, equippedTool) ?: fallbackPos ?: return
        repeat(count.coerceIn(1, 60)) {
            spawnOne(emitter, origin)
        }
    }

    private fun resolveEmitterOrigin(emitter: RbxInstance, equippedTool: RbxInstance?): Vec3? {
        val parent = emitter.parent ?: return null
        if (parent.isBasePart) {
            // If parent is inside an equipped tool in Backpack/Hand, only emit if part is in Workspace or equipped
            if (parent in place.allParts) return parent.cframe.position
            if (equippedTool != null && parent.parent === equippedTool) {
                return parent.cframe.position
            }
        }
        return null
    }

    private fun spawnOne(emitter: RbxInstance, origin: Vec3) {
        if (active.size >= maxParticles) {
            active.removeAt(0)
        }
        val spreadRad = (emitter.particleSpreadDeg.coerceIn(0f, 180f)) * (PI.toFloat() / 180f)
        val theta = Random.nextFloat() * 2f * PI.toFloat()
        val tilt = Random.nextFloat() * spreadRad
        val sx = sin(tilt) * cos(theta)
        val sz = sin(tilt) * sin(theta)
        val sy = cos(tilt)
        val speed = emitter.particleSpeed * (0.75f + Random.nextFloat() * 0.5f)
        val jitter = Vec3(
            (Random.nextFloat() - 0.5f) * 0.8f,
            (Random.nextFloat() - 0.5f) * 0.6f,
            (Random.nextFloat() - 0.5f) * 0.8f
        )
        active.add(
            SimParticle(
                pos = origin + jitter,
                vel = Vec3(sx, sy, sz) * speed,
                age = 0f,
                lifetime = emitter.particleLifetime.coerceIn(0.15f, 12f),
                baseSize = emitter.particleSize.coerceIn(0.15f, 8f),
                color = emitter.particleColor,
                additive = emitter.particleLightEmission > 0.35f
            )
        )
    }

    fun snapshotRenders(): List<ParticleRender> {
        if (active.isEmpty()) return emptyList()
        val out = ArrayList<ParticleRender>(active.size)
        for (p in active) {
            val t = (p.age / p.lifetime).coerceIn(0f, 1f)
            val fadeIn = (t * 5f).coerceIn(0f, 1f)
            val fadeOut = (1f - t).coerceIn(0f, 1f)
            out.add(
                ParticleRender(
                    pos = p.pos,
                    size = p.baseSize * (0.75f + t * 0.55f),
                    color = p.color,
                    alpha = fadeIn * fadeOut * 0.92f,
                    additive = p.additive
                )
            )
        }
        return out
    }
}
