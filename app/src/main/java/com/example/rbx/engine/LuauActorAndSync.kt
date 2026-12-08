package com.example.rbx.engine

import com.example.rbx.model.Vec3
import org.json.JSONObject
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Thread-safe Roblox SharedTable container & global SharedTableRegistry for Parallel Luau Actors.
 */
class LuauSharedTable(
    initial: Map<Any?, Any?> = emptyMap(),
    val isFrozen: Boolean = false
) {
    private val map = ConcurrentHashMap<Any?, Any?>()

    init {
        initial.forEach { (k, v) ->
            if (k != null && v != null) map[k] = v
        }
    }

    fun get(key: Any?): Any? = if (key == null) null else map[key]

    fun set(key: Any?, value: Any?) {
        if (isFrozen) throw IllegalStateException("attempt to modify a frozen SharedTable")
        if (key == null) return
        if (value == null) map.remove(key) else map[key] = value
    }

    fun size(): Int = map.size

    fun clear() {
        if (isFrozen) throw IllegalStateException("attempt to clear a frozen SharedTable")
        map.clear()
    }

    fun increment(key: Any?, delta: Double): Double {
        if (isFrozen) throw IllegalStateException("attempt to modify a frozen SharedTable")
        if (key == null) return 0.0
        var out = 0.0
        map.compute(key) { _, prev ->
            val cur = (prev as? Number)?.toDouble() ?: 0.0
            out = cur + delta
            out
        }
        return out
    }

    fun clone(deep: Boolean = false): LuauSharedTable {
        if (!deep) return LuauSharedTable(map)
        val copy = ConcurrentHashMap<Any?, Any?>()
        map.forEach { (k, v) ->
            copy[k] = if (v is LuauSharedTable) v.clone(true) else v
        }
        return LuauSharedTable(copy)
    }

    fun entriesSnapshot(): List<Pair<Any?, Any?>> = map.entries.map { it.key to it.value }
}

object LuauSharedTableRegistry {
    private val registry = ConcurrentHashMap<String, LuauSharedTable>()

    fun getOrCreate(name: String): LuauSharedTable =
        registry.getOrPut(name) { LuauSharedTable() }

    fun set(name: String, table: LuauSharedTable?) {
        if (table == null) registry.remove(name) else registry[name] = table
    }

    fun clearAll() = registry.clear()
}

/**
 * Pure Kotlin helpers for Luau's native `vector` value library (`vector.create`, `vector.magnitude`, etc.).
 */
object LuauVectorMath {
    fun create(x: Float, y: Float, z: Float): Vec3 = Vec3(x, y, z)
    fun dot(a: Vec3, b: Vec3): Double = (a.x * b.x + a.y * b.y + a.z * b.z).toDouble()
    fun cross(a: Vec3, b: Vec3): Vec3 = a.cross(b)
    fun magnitude(v: Vec3): Double = v.length().toDouble()
    fun normalize(v: Vec3): Vec3 = v.normalized()
    fun lerp(a: Vec3, b: Vec3, t: Float): Vec3 = a.lerp(b, t)
    fun floorVec(v: Vec3): Vec3 = Vec3(floor(v.x), floor(v.y), floor(v.z))
    fun ceilVec(v: Vec3): Vec3 = Vec3(ceil(v.x), ceil(v.y), ceil(v.z))
    fun absVec(v: Vec3): Vec3 = Vec3(abs(v.x), abs(v.y), abs(v.z))
    fun minVec(a: Vec3, b: Vec3): Vec3 = Vec3(min(a.x, b.x), min(a.y, b.y), min(a.z, b.z))
    fun maxVec(a: Vec3, b: Vec3): Vec3 = Vec3(max(a.x, b.x), max(a.y, b.y), max(a.z, b.z))
    fun clampVec(v: Vec3, lo: Vec3, hi: Vec3): Vec3 = Vec3(
        v.x.coerceIn(min(lo.x, hi.x), max(lo.x, hi.x)),
        v.y.coerceIn(min(lo.y, hi.y), max(lo.y, hi.y)),
        v.z.coerceIn(min(lo.z, hi.z), max(lo.z, hi.z))
    )

    fun angle(a: Vec3, b: Vec3, axis: Vec3? = null): Double {
        val lenSq = a.lengthSquared() * b.lengthSquared()
        if (lenSq <= 1e-10f) return 0.0
        val cosTheta = (a.dot(b) / sqrt(lenSq)).coerceIn(-1f, 1f)
        var ang = acos(cosTheta.toDouble())
        if (axis != null) {
            val cross = a.cross(b)
            if (cross.dot(axis) < 0f) ang = -ang
        }
        return ang
    }
}

/**
 * Live Roblox REST catalog/badge/group metadata helper backed by [RbxAssetManager] HTTP auth.
 */
object RobloxWebApiHelper {
    private val cache = Collections.synchronizedMap(HashMap<String, Map<Any?, Any?>>())

    fun fetchProductInfo(assetManager: RbxAssetManager?, assetId: Long): Map<Any?, Any?> {
        val key = "prod:$assetId"
        cache[key]?.let { return it.toMutableMap() }
        val jsonStr = assetManager?.fetchRobloxJson("https://economy.roblox.com/v2/assets/$assetId/details")
        val result = if (!jsonStr.isNullOrBlank()) {
            runCatching {
                val j = JSONObject(jsonStr)
                mutableMapOf<Any?, Any?>(
                    "AssetId" to j.optLong("AssetId", assetId).toDouble(),
                    "Name" to j.optString("Name", "Asset $assetId"),
                    "Description" to j.optString("Description", ""),
                    "PriceInRobux" to if (j.isNull("PriceInRobux")) 0.0 else j.optDouble("PriceInRobux", 0.0),
                    "IsForSale" to j.optBoolean("IsForSale", false),
                    "AssetTypeId" to j.optInt("AssetTypeId", 0).toDouble()
                )
            }.getOrNull()
        } else null

        val finalMap = result ?: mutableMapOf(
            "AssetId" to assetId.toDouble(),
            "Name" to "Asset $assetId",
            "Description" to "",
            "PriceInRobux" to 0.0,
            "IsForSale" to false,
            "AssetTypeId" to 0.0
        )
        cache[key] = finalMap
        return finalMap.toMutableMap()
    }

    fun fetchBadgeInfo(assetManager: RbxAssetManager?, badgeId: Long): Map<Any?, Any?> {
        val key = "badge:$badgeId"
        cache[key]?.let { return it.toMutableMap() }
        val jsonStr = assetManager?.fetchRobloxJson("https://badges.roblox.com/v1/badges/$badgeId")
        val result = if (!jsonStr.isNullOrBlank()) {
            runCatching {
                val j = JSONObject(jsonStr)
                mutableMapOf<Any?, Any?>(
                    "Name" to j.optString("name", "Badge $badgeId"),
                    "Description" to j.optString("description", ""),
                    "IsEnabled" to j.optBoolean("enabled", true),
                    "IconImageId" to j.optLong("iconImageId", 0L).toDouble()
                )
            }.getOrNull()
        } else null
        val finalMap = result ?: mutableMapOf(
            "Name" to "Badge $badgeId",
            "Description" to "",
            "IsEnabled" to true,
            "IconImageId" to 0.0
        )
        cache[key] = finalMap
        return finalMap.toMutableMap()
    }

    fun fetchGroupInfo(assetManager: RbxAssetManager?, groupId: Long): Map<Any?, Any?> {
        val key = "group:$groupId"
        cache[key]?.let { return it.toMutableMap() }
        val jsonStr = assetManager?.fetchRobloxJson("https://groups.roblox.com/v1/groups/$groupId")
        val result = if (!jsonStr.isNullOrBlank()) {
            runCatching {
                val j = JSONObject(jsonStr)
                mutableMapOf<Any?, Any?>(
                    "Id" to j.optLong("id", groupId).toDouble(),
                    "Name" to j.optString("name", "Group $groupId"),
                    "Description" to j.optString("description", ""),
                    "Roles" to mutableMapOf<Any?, Any?>()
                )
            }.getOrNull()
        } else null
        val finalMap = result ?: mutableMapOf(
            "Id" to groupId.toDouble(),
            "Name" to "Group $groupId",
            "Description" to "",
            "Roles" to mutableMapOf<Any?, Any?>()
        )
        cache[key] = finalMap
        return finalMap.toMutableMap()
    }
}
