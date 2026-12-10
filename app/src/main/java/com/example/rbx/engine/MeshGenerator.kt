package com.example.rbx.engine

import android.opengl.GLES30
import com.example.rbx.model.PartShape
import com.example.rbx.model.Vec3
import com.example.rbx.parser.DecodedMesh
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.nio.ShortBuffer
import java.util.IdentityHashMap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Generates OpenGL ES 3.0 VAO/VBO/IBO meshes for all Roblox PartShapes, FileMesh, CSGMDL, sky sphere, and wireframe.
 * Vertex layout: pos(3), normal(3), uv(2), faceFlag(1) = 9 floats per vertex (36 bytes stride).
 */
class MeshLibrary {

    class GpuMesh(
        val vao: Int,
        val vbo: Int,
        val ibo: Int,
        val indexCount: Int,
        val drawMode: Int = GLES30.GL_TRIANGLES,
        val indexType: Int = GLES30.GL_UNSIGNED_SHORT
    ) {
        fun draw() {
            GLES30.glBindVertexArray(vao)
            if (ibo != 0) {
                GLES30.glDrawElements(drawMode, indexCount, indexType, 0)
            } else {
                GLES30.glDrawArrays(drawMode, 0, indexCount)
            }
            GLES30.glBindVertexArray(0)
        }

        fun release() {
            GLES30.glDeleteVertexArrays(1, intArrayOf(vao), 0)
            GLES30.glDeleteBuffers(1, intArrayOf(vbo), 0)
            if (ibo != 0) GLES30.glDeleteBuffers(1, intArrayOf(ibo), 0)
        }
    }

    data class CustomGpuMesh(
        val gpuMesh: GpuMesh,
        val boundsCenter: Vec3,
        val boundsSize: Vec3,
        val hasSkinAttribs: Boolean = false
    )

    data class TerrainChunkGpu(
        val gpuMesh: GpuMesh,
        var revision: Int
    )

    data class StaticChunkGpu(
        val gpuMesh: GpuMesh,
        var revision: Int
    )

    private val meshes = HashMap<PartShape, GpuMesh>()
    private val customMeshes = HashMap<String, CustomGpuMesh>()
    private val customMeshesByDecoded = IdentityHashMap<DecodedMesh, CustomGpuMesh>()
    private val skinnedMeshes = HashMap<String, CustomGpuMesh>()
    private val terrainChunkMeshes = HashMap<String, TerrainChunkGpu>()
    private val staticChunkMeshes = HashMap<String, StaticChunkGpu>()
    lateinit var skyMesh: GpuMesh
        private set
    lateinit var wireBoxMesh: GpuMesh
        private set
    lateinit var particleQuadMesh: GpuMesh
        private set
    lateinit var fullscreenQuadMesh: GpuMesh
        private set
    private var dynamicRibbonVao = 0
    private var dynamicRibbonVbo = 0
    private var dynamicRibbonBuf: FloatBuffer? = null
    private var dynamicRibbonBufCapFloats = 0
    private var instanceVbo = 0
    private var instanceCapacityFloats = 0
    private var instanceDirectBuf: FloatBuffer? = null
    private var instanceDirectBufCapFloats = 0

    fun initAll() {
        meshes[PartShape.Block] = uploadMesh(buildBlockData())
        meshes[PartShape.Ball] = uploadMesh(buildSphereData(20, 14))
        meshes[PartShape.Cylinder] = uploadMesh(buildRobloxCylinderData(24))
        meshes[PartShape.Wedge] = uploadMesh(buildWedgeData())
        meshes[PartShape.CornerWedge] = uploadMesh(buildCornerWedgeData())
        skyMesh = uploadMesh(buildSphereData(24, 16, inward = true))
        wireBoxMesh = uploadLineMesh(buildWireBoxVertices())
        particleQuadMesh = uploadMesh(buildParticleQuadData())
        fullscreenQuadMesh = uploadMesh(buildParticleQuadData())
        initDynamicRibbon()
        val instVbos = IntArray(1)
        GLES30.glGenBuffers(1, instVbos, 0)
        instanceVbo = instVbos[0]
    }

    private fun initDynamicRibbon() {
        val vaos = IntArray(1)
        val vbos = IntArray(1)
        GLES30.glGenVertexArrays(1, vaos, 0)
        GLES30.glGenBuffers(1, vbos, 0)
        dynamicRibbonVao = vaos[0]
        dynamicRibbonVbo = vbos[0]
        GLES30.glBindVertexArray(dynamicRibbonVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, dynamicRibbonVbo)
        val stride = 5 * 4
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, stride, 3 * 4)
        GLES30.glBindVertexArray(0)
    }

    fun drawDynamicRibbon(vertices: FloatArray, vertexCount: Int) {
        if (dynamicRibbonVao == 0 || vertexCount < 4) return
        val neededFloats = vertices.size
        val buf = if (dynamicRibbonBuf != null && dynamicRibbonBufCapFloats >= neededFloats) {
            dynamicRibbonBuf!!
        } else {
            val newCap = (neededFloats * 3) / 2
            dynamicRibbonBufCapFloats = newCap
            ByteBuffer.allocateDirect(newCap * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer().also { dynamicRibbonBuf = it }
        }
        buf.clear()
        buf.put(vertices, 0, neededFloats)
        buf.flip()
        GLES30.glBindVertexArray(dynamicRibbonVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, dynamicRibbonVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, neededFloats * 4, buf, GLES30.GL_DYNAMIC_DRAW)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, vertexCount)
        GLES30.glBindVertexArray(0)
    }

    fun meshFor(shape: PartShape): GpuMesh = meshes[shape] ?: meshes.getValue(PartShape.Block)

    fun getOrUploadCustomMesh(key: String, decoded: DecodedMesh): CustomGpuMesh {
        customMeshes[key]?.let { return it }
        customMeshesByDecoded[decoded]?.let { shared ->
            customMeshes[key] = shared
            return shared
        }
        val entry = uploadCustomGpuMesh(decoded, dynamic = false)
        customMeshes[key] = entry
        customMeshesByDecoded[decoded] = entry
        return entry
    }

    fun getOrUpdateSkinnedMesh(partKey: String, deformed: DecodedMesh): CustomGpuMesh {
        val existing = skinnedMeshes[partKey]
        if (existing == null || existing.gpuMesh.indexCount != deformed.indices.size) {
            existing?.gpuMesh?.release()
            val created = uploadCustomGpuMesh(deformed, dynamic = true)
            skinnedMeshes[partKey] = created
            return created
        }
        val vBuf: FloatBuffer = ByteBuffer.allocateDirect(deformed.vertices.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(deformed.vertices)
                position(0)
            }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, existing.gpuMesh.vbo)
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, deformed.vertices.size * 4, vBuf)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        return existing
    }

    fun getOrUpdateTerrainChunk(chunkKey: String, revision: Int, vertices: FloatArray, indices: IntArray): GpuMesh? {
        val existing = terrainChunkMeshes[chunkKey]
        if (existing != null && existing.revision == revision) {
            return existing.gpuMesh
        }
        existing?.gpuMesh?.release()
        terrainChunkMeshes.remove(chunkKey)
        if (vertices.isEmpty() || indices.isEmpty()) return null

        val vaos = IntArray(1)
        val vbos = IntArray(1)
        val ibos = IntArray(1)
        GLES30.glGenVertexArrays(1, vaos, 0)
        GLES30.glGenBuffers(1, vbos, 0)
        GLES30.glGenBuffers(1, ibos, 0)

        GLES30.glBindVertexArray(vaos[0])
        val vBuf = ByteBuffer.allocateDirect(vertices.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(vertices)
                position(0)
            }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbos[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, vertices.size * 4, vBuf, GLES30.GL_STATIC_DRAW)

        val iBuf = ByteBuffer.allocateDirect(indices.size * 4)
            .order(ByteOrder.nativeOrder()).asIntBuffer().apply {
                put(indices)
                position(0)
            }
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibos[0])
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, indices.size * 4, iBuf, GLES30.GL_STATIC_DRAW)

        // 11 floats stride: pos(3), normal(3), uv(2), colorRGB(3)
        val stride = 11 * 4
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, stride, 3 * 4)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, stride, 6 * 4)
        GLES30.glDisableVertexAttribArray(3)
        GLES30.glVertexAttrib1f(3, 0f)
        GLES30.glEnableVertexAttribArray(10)
        GLES30.glVertexAttribPointer(10, 3, GLES30.GL_FLOAT, false, stride, 8 * 4)
        GLES30.glBindVertexArray(0)

        val gpu = GpuMesh(vaos[0], vbos[0], ibos[0], indices.size, GLES30.GL_TRIANGLES, GLES30.GL_UNSIGNED_INT)
        terrainChunkMeshes[chunkKey] = TerrainChunkGpu(gpu, revision)
        return gpu
    }

    fun pruneTerrainChunks(activeKeys: Set<String>) {
        val iter = terrainChunkMeshes.entries.iterator()
        while (iter.hasNext()) {
            val e = iter.next()
            if (e.key !in activeKeys) {
                e.value.gpuMesh.release()
                iter.remove()
            }
        }
    }

    fun hasStaticChunk(chunkKey: String, revision: Int): Boolean {
        val existing = staticChunkMeshes[chunkKey]
        return existing != null && existing.revision == revision
    }

    fun getOrUpdateStaticChunk(
        chunkKey: String,
        revision: Int,
        geom: SpatialPartIndex.StaticChunkGeometry
    ): GpuMesh? {
        val existing = staticChunkMeshes[chunkKey]
        if (existing != null && existing.revision == revision) {
            return existing.gpuMesh
        }
        existing?.gpuMesh?.release()
        staticChunkMeshes.remove(chunkKey)
        if (geom.vertices.isEmpty() || geom.indices.isEmpty()) return null

        val vaos = IntArray(1)
        val vbos = IntArray(1)
        val ibos = IntArray(1)
        GLES30.glGenVertexArrays(1, vaos, 0)
        GLES30.glGenBuffers(1, vbos, 0)
        GLES30.glGenBuffers(1, ibos, 0)

        GLES30.glBindVertexArray(vaos[0])
        val vBuf = ByteBuffer.allocateDirect(geom.vertices.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(geom.vertices)
                position(0)
            }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbos[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, geom.vertices.size * 4, vBuf, GLES30.GL_STATIC_DRAW)

        val iBuf = ByteBuffer.allocateDirect(geom.indices.size * 4)
            .order(ByteOrder.nativeOrder()).asIntBuffer().apply {
                put(geom.indices)
                position(0)
            }
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibos[0])
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, geom.indices.size * 4, iBuf, GLES30.GL_STATIC_DRAW)

        // 20 floats stride: pos(3), normal(3), uv(2), faceFlag(1), colorAlpha(4), matParams(4), partSize(3)
        val stride = SpatialPartIndex.STATIC_VERTEX_FLOATS * 4
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, stride, 3 * 4)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, stride, 6 * 4)
        GLES30.glEnableVertexAttribArray(3)
        GLES30.glVertexAttribPointer(3, 1, GLES30.GL_FLOAT, false, stride, 8 * 4)
        GLES30.glEnableVertexAttribArray(8)
        GLES30.glVertexAttribPointer(8, 4, GLES30.GL_FLOAT, false, stride, 9 * 4)
        GLES30.glEnableVertexAttribArray(9)
        GLES30.glVertexAttribPointer(9, 4, GLES30.GL_FLOAT, false, stride, 13 * 4)
        GLES30.glEnableVertexAttribArray(13)
        GLES30.glVertexAttribPointer(13, 3, GLES30.GL_FLOAT, false, stride, 17 * 4)
        GLES30.glBindVertexArray(0)

        val gpu = GpuMesh(vaos[0], vbos[0], ibos[0], geom.indices.size, GLES30.GL_TRIANGLES, GLES30.GL_UNSIGNED_INT)
        staticChunkMeshes[chunkKey] = StaticChunkGpu(gpu, revision)
        return gpu
    }

    fun pruneStaticChunks(activeKeys: Set<String>) {
        val iter = staticChunkMeshes.entries.iterator()
        while (iter.hasNext()) {
            val e = iter.next()
            if (e.key !in activeKeys) {
                e.value.gpuMesh.release()
                iter.remove()
            }
        }
    }

    /**
     * Draws `instanceCount` copies of `mesh` in a single `glDrawElementsInstanced` call.
     * Each instance consumes 24 floats: mat4(16) + colorAlpha(4) + matParams(4).
     */
    fun drawInstanced(mesh: GpuMesh, instanceData: FloatArray, instanceCount: Int) {
        if (instanceCount <= 0 || instanceVbo == 0 || mesh.ibo == 0) return
        val neededFloats = instanceCount * 24
        val buf = if (instanceDirectBuf != null && instanceDirectBufCapFloats >= neededFloats) {
            instanceDirectBuf!!
        } else {
            val newCap = (neededFloats * 3) / 2
            instanceDirectBufCapFloats = newCap
            ByteBuffer.allocateDirect(newCap * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer().also { instanceDirectBuf = it }
        }
        buf.clear()
        buf.put(instanceData, 0, neededFloats)
        buf.flip()
        GLES30.glBindVertexArray(mesh.vao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, instanceVbo)
        if (neededFloats > instanceCapacityFloats) {
            instanceCapacityFloats = (neededFloats * 3) / 2
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, instanceCapacityFloats * 4, null, GLES30.GL_DYNAMIC_DRAW)
        }
        GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, neededFloats * 4, buf)

        val stride = 24 * 4
        for (col in 0 until 4) {
            val loc = 4 + col
            GLES30.glEnableVertexAttribArray(loc)
            GLES30.glVertexAttribPointer(loc, 4, GLES30.GL_FLOAT, false, stride, col * 16)
            GLES30.glVertexAttribDivisor(loc, 1)
        }
        GLES30.glEnableVertexAttribArray(8)
        GLES30.glVertexAttribPointer(8, 4, GLES30.GL_FLOAT, false, stride, 16 * 4)
        GLES30.glVertexAttribDivisor(8, 1)
        GLES30.glEnableVertexAttribArray(9)
        GLES30.glVertexAttribPointer(9, 4, GLES30.GL_FLOAT, false, stride, 20 * 4)
        GLES30.glVertexAttribDivisor(9, 1)

        GLES30.glDrawElementsInstanced(mesh.drawMode, mesh.indexCount, mesh.indexType, 0, instanceCount)

        for (loc in 4..9) {
            GLES30.glVertexAttribDivisor(loc, 0)
            GLES30.glDisableVertexAttribArray(loc)
        }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindVertexArray(0)
    }

    private fun uploadCustomGpuMesh(decoded: DecodedMesh, dynamic: Boolean): CustomGpuMesh {
        val vaos = IntArray(1)
        val vbos = IntArray(1)
        val ibos = IntArray(1)
        GLES30.glGenVertexArrays(1, vaos, 0)
        GLES30.glGenBuffers(1, vbos, 0)
        GLES30.glGenBuffers(1, ibos, 0)

        GLES30.glBindVertexArray(vaos[0])
        val vBuf: FloatBuffer = ByteBuffer.allocateDirect(decoded.vertices.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(decoded.vertices)
                position(0)
            }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbos[0])
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER,
            decoded.vertices.size * 4,
            vBuf,
            if (dynamic) GLES30.GL_DYNAMIC_DRAW else GLES30.GL_STATIC_DRAW
        )

        val iBuf: IntBuffer = ByteBuffer.allocateDirect(decoded.indices.size * 4)
            .order(ByteOrder.nativeOrder()).asIntBuffer().apply {
                put(decoded.indices)
                position(0)
            }
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibos[0])
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, decoded.indices.size * 4, iBuf, GLES30.GL_STATIC_DRAW)

        val stride = 9 * 4
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, stride, 3 * 4)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, stride, 6 * 4)
        GLES30.glEnableVertexAttribArray(3)
        GLES30.glVertexAttribPointer(3, 1, GLES30.GL_FLOAT, false, stride, 8 * 4)

        val skin = decoded.skinData
        val numVerts = decoded.vertices.size / 9
        var hasSkin = false
        if (skin != null && skin.boneIndices.size == numVerts * 4 && skin.boneWeights.size == numVerts * 4) {
            hasSkin = true
            val skinVbo = IntArray(1)
            GLES30.glGenBuffers(1, skinVbo, 0)
            val skinFloats = FloatArray(numVerts * 8)
            for (i in 0 until numVerts) {
                val bOff = i * 4
                val dOff = i * 8
                skinFloats[dOff] = skin.boneIndices[bOff].toFloat()
                skinFloats[dOff + 1] = skin.boneIndices[bOff + 1].toFloat()
                skinFloats[dOff + 2] = skin.boneIndices[bOff + 2].toFloat()
                skinFloats[dOff + 3] = skin.boneIndices[bOff + 3].toFloat()
                skinFloats[dOff + 4] = skin.boneWeights[bOff]
                skinFloats[dOff + 5] = skin.boneWeights[bOff + 1]
                skinFloats[dOff + 6] = skin.boneWeights[bOff + 2]
                skinFloats[dOff + 7] = skin.boneWeights[bOff + 3]
            }
            val sBuf = ByteBuffer.allocateDirect(skinFloats.size * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                    put(skinFloats)
                    position(0)
                }
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, skinVbo[0])
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, skinFloats.size * 4, sBuf, GLES30.GL_STATIC_DRAW)
            GLES30.glEnableVertexAttribArray(11)
            GLES30.glVertexAttribPointer(11, 4, GLES30.GL_FLOAT, false, 8 * 4, 0)
            GLES30.glEnableVertexAttribArray(12)
            GLES30.glVertexAttribPointer(12, 4, GLES30.GL_FLOAT, false, 8 * 4, 4 * 4)
        }
        GLES30.glBindVertexArray(0)

        val gpu = GpuMesh(vaos[0], vbos[0], ibos[0], decoded.indices.size, GLES30.GL_TRIANGLES, GLES30.GL_UNSIGNED_INT)
        return CustomGpuMesh(gpu, decoded.boundsCenter, decoded.boundsSize, hasSkin)
    }

    fun releaseAll() {
        meshes.values.forEach { it.release() }
        meshes.clear()
        val releasedCustom = HashSet<GpuMesh>(customMeshes.size)
        for (entry in customMeshes.values) {
            if (releasedCustom.add(entry.gpuMesh)) {
                entry.gpuMesh.release()
            }
        }
        customMeshes.clear()
        customMeshesByDecoded.clear()
        skinnedMeshes.values.forEach { it.gpuMesh.release() }
        skinnedMeshes.clear()
        terrainChunkMeshes.values.forEach { it.gpuMesh.release() }
        terrainChunkMeshes.clear()
        staticChunkMeshes.values.forEach { it.gpuMesh.release() }
        staticChunkMeshes.clear()
        if (::skyMesh.isInitialized) skyMesh.release()
        if (::wireBoxMesh.isInitialized) wireBoxMesh.release()
        if (::particleQuadMesh.isInitialized) particleQuadMesh.release()
        if (::fullscreenQuadMesh.isInitialized) fullscreenQuadMesh.release()
        if (dynamicRibbonVao != 0) GLES30.glDeleteVertexArrays(1, intArrayOf(dynamicRibbonVao), 0)
        if (dynamicRibbonVbo != 0) GLES30.glDeleteBuffers(1, intArrayOf(dynamicRibbonVbo), 0)
        if (instanceVbo != 0) GLES30.glDeleteBuffers(1, intArrayOf(instanceVbo), 0)
    }

    private fun buildParticleQuadData(): MeshData {
        val verts = floatArrayOf(
            -0.5f, -0.5f, 0f, 0f, 0f, 1f, 0f, 0f, 0f,
            0.5f, -0.5f, 0f, 0f, 0f, 1f, 1f, 0f, 0f,
            0.5f, 0.5f, 0f, 0f, 0f, 1f, 1f, 1f, 0f,
            -0.5f, 0.5f, 0f, 0f, 0f, 1f, 0f, 1f, 0f
        )
        val indices = shortArrayOf(0, 1, 2, 0, 2, 3)
        return MeshData(verts, indices)
    }

    private data class MeshData(val vertices: FloatArray, val indices: ShortArray)

    private fun uploadMesh(data: MeshData): GpuMesh {
        val vaos = IntArray(1)
        val vbos = IntArray(1)
        val ibos = IntArray(1)
        GLES30.glGenVertexArrays(1, vaos, 0)
        GLES30.glGenBuffers(1, vbos, 0)
        GLES30.glGenBuffers(1, ibos, 0)

        GLES30.glBindVertexArray(vaos[0])

        val vBuf: FloatBuffer = ByteBuffer.allocateDirect(data.vertices.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(data.vertices)
                position(0)
            }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbos[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, data.vertices.size * 4, vBuf, GLES30.GL_STATIC_DRAW)

        val iBuf: ShortBuffer = ByteBuffer.allocateDirect(data.indices.size * 2)
            .order(ByteOrder.nativeOrder()).asShortBuffer().apply {
                put(data.indices)
                position(0)
            }
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibos[0])
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, data.indices.size * 2, iBuf, GLES30.GL_STATIC_DRAW)

        val stride = 9 * 4
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, stride, 3 * 4)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, stride, 6 * 4)
        GLES30.glEnableVertexAttribArray(3)
        GLES30.glVertexAttribPointer(3, 1, GLES30.GL_FLOAT, false, stride, 8 * 4)

        GLES30.glBindVertexArray(0)
        return GpuMesh(vaos[0], vbos[0], ibos[0], data.indices.size, GLES30.GL_TRIANGLES)
    }

    private fun uploadLineMesh(vertices: FloatArray): GpuMesh {
        val vaos = IntArray(1)
        val vbos = IntArray(1)
        GLES30.glGenVertexArrays(1, vaos, 0)
        GLES30.glGenBuffers(1, vbos, 0)

        GLES30.glBindVertexArray(vaos[0])
        val vBuf = ByteBuffer.allocateDirect(vertices.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(vertices)
                position(0)
            }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbos[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, vertices.size * 4, vBuf, GLES30.GL_STATIC_DRAW)

        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 3 * 4, 0)
        GLES30.glBindVertexArray(0)
        return GpuMesh(vaos[0], vbos[0], 0, vertices.size / 3, GLES30.GL_LINES)
    }

    private fun buildBlockData(): MeshData {
        // faceFlag: 1 = Top (+Y), 2 = Bottom (-Y), 3 = Front (-Z), 0 = Side
        val verts = ArrayList<Float>(24 * 9)
        val idx = ArrayList<Short>(36)

        fun addFace(
            p0: FloatArray, p1: FloatArray, p2: FloatArray, p3: FloatArray,
            n: FloatArray, faceFlag: Float
        ) {
            val base = (verts.size / 9).toShort()
            fun push(p: FloatArray, u: Float, v: Float) {
                verts.add(p[0]); verts.add(p[1]); verts.add(p[2])
                verts.add(n[0]); verts.add(n[1]); verts.add(n[2])
                verts.add(u); verts.add(v); verts.add(faceFlag)
            }
            push(p0, 0f, 0f)
            push(p1, 1f, 0f)
            push(p2, 1f, 1f)
            push(p3, 0f, 1f)
            idx.add(base); idx.add((base + 1).toShort()); idx.add((base + 2).toShort())
            idx.add(base); idx.add((base + 2).toShort()); idx.add((base + 3).toShort())
        }

        // Top (+Y)
        addFace(
            floatArrayOf(-0.5f, 0.5f, 0.5f), floatArrayOf(0.5f, 0.5f, 0.5f),
            floatArrayOf(0.5f, 0.5f, -0.5f), floatArrayOf(-0.5f, 0.5f, -0.5f),
            floatArrayOf(0f, 1f, 0f), 1f
        )
        // Bottom (-Y)
        addFace(
            floatArrayOf(-0.5f, -0.5f, -0.5f), floatArrayOf(0.5f, -0.5f, -0.5f),
            floatArrayOf(0.5f, -0.5f, 0.5f), floatArrayOf(-0.5f, -0.5f, 0.5f),
            floatArrayOf(0f, -1f, 0f), 2f
        )
        // Front (-Z in Roblox LookVector)
        addFace(
            floatArrayOf(0.5f, -0.5f, -0.5f), floatArrayOf(-0.5f, -0.5f, -0.5f),
            floatArrayOf(-0.5f, 0.5f, -0.5f), floatArrayOf(0.5f, 0.5f, -0.5f),
            floatArrayOf(0f, 0f, -1f), 3f
        )
        // Back (+Z)
        addFace(
            floatArrayOf(-0.5f, -0.5f, 0.5f), floatArrayOf(0.5f, -0.5f, 0.5f),
            floatArrayOf(0.5f, 0.5f, 0.5f), floatArrayOf(-0.5f, 0.5f, 0.5f),
            floatArrayOf(0f, 0f, 1f), 0f
        )
        // Right (+X)
        addFace(
            floatArrayOf(0.5f, -0.5f, 0.5f), floatArrayOf(0.5f, -0.5f, -0.5f),
            floatArrayOf(0.5f, 0.5f, -0.5f), floatArrayOf(0.5f, 0.5f, 0.5f),
            floatArrayOf(1f, 0f, 0f), 0f
        )
        // Left (-X)
        addFace(
            floatArrayOf(-0.5f, -0.5f, -0.5f), floatArrayOf(-0.5f, -0.5f, 0.5f),
            floatArrayOf(-0.5f, 0.5f, 0.5f), floatArrayOf(-0.5f, 0.5f, -0.5f),
            floatArrayOf(-1f, 0f, 0f), 0f
        )

        return MeshData(verts.toFloatArray(), idx.toShortArray())
    }

    private fun buildSphereData(slices: Int, stacks: Int, inward: Boolean = false): MeshData {
        val verts = ArrayList<Float>()
        val idx = ArrayList<Short>()
        val nSign = if (inward) -1f else 1f
        for (i in 0..stacks) {
            val v = i.toFloat() / stacks
            val phi = v * PI.toFloat()
            val y = cos(phi) * 0.5f
            val r = sin(phi) * 0.5f
            for (j in 0..slices) {
                val u = j.toFloat() / slices
                val theta = u * (2f * PI.toFloat())
                val x = r * cos(theta)
                val z = r * sin(theta)
                val nx = (x * 2f) * nSign
                val ny = (y * 2f) * nSign
                val nz = (z * 2f) * nSign
                verts.add(x); verts.add(y); verts.add(z)
                verts.add(nx); verts.add(ny); verts.add(nz)
                verts.add(u); verts.add(v); verts.add(0f)
            }
        }
        val row = slices + 1
        for (i in 0 until stacks) {
            for (j in 0 until slices) {
                val a = (i * row + j).toShort()
                val b = ((i + 1) * row + j).toShort()
                val c = ((i + 1) * row + j + 1).toShort()
                val d = (i * row + j + 1).toShort()
                if (inward) {
                    idx.add(a); idx.add(c); idx.add(b)
                    idx.add(a); idx.add(d); idx.add(c)
                } else {
                    idx.add(a); idx.add(b); idx.add(c)
                    idx.add(a); idx.add(c); idx.add(d)
                }
            }
        }
        return MeshData(verts.toFloatArray(), idx.toShortArray())
    }

    /**
     * Roblox Cylinder parts have circular caps on -X and +X (aligned along the X axis).
     */
    private fun buildRobloxCylinderData(segments: Int): MeshData {
        val verts = ArrayList<Float>()
        val idx = ArrayList<Short>()

        // Side barrel
        val sideStart = 0
        for (i in 0..segments) {
            val u = i.toFloat() / segments
            val ang = u * (2f * PI.toFloat())
            val cy = cos(ang) * 0.5f
            val cz = sin(ang) * 0.5f
            val ny = cos(ang)
            val nz = sin(ang)
            // -X ring
            verts.add(-0.5f); verts.add(cy); verts.add(cz)
            verts.add(0f); verts.add(ny); verts.add(nz)
            verts.add(0f); verts.add(u); verts.add(0f)
            // +X ring
            verts.add(0.5f); verts.add(cy); verts.add(cz)
            verts.add(0f); verts.add(ny); verts.add(nz)
            verts.add(1f); verts.add(u); verts.add(0f)
        }
        for (i in 0 until segments) {
            val a = (sideStart + i * 2).toShort()
            val b = (sideStart + i * 2 + 1).toShort()
            val c = (sideStart + (i + 1) * 2 + 1).toShort()
            val d = (sideStart + (i + 1) * 2).toShort()
            idx.add(a); idx.add(c); idx.add(b)
            idx.add(a); idx.add(d); idx.add(c)
        }

        // +X cap
        val rightCenter = (verts.size / 9).toShort()
        verts.add(0.5f); verts.add(0f); verts.add(0f)
        verts.add(1f); verts.add(0f); verts.add(0f)
        verts.add(0.5f); verts.add(0.5f); verts.add(0f)
        for (i in 0..segments) {
            val ang = (i.toFloat() / segments) * (2f * PI.toFloat())
            val cy = cos(ang) * 0.5f
            val cz = sin(ang) * 0.5f
            verts.add(0.5f); verts.add(cy); verts.add(cz)
            verts.add(1f); verts.add(0f); verts.add(0f)
            verts.add(0.5f + cy); verts.add(0.5f + cz); verts.add(0f)
        }
        for (i in 0 until segments) {
            idx.add(rightCenter)
            idx.add((rightCenter + 1 + i + 1).toShort())
            idx.add((rightCenter + 1 + i).toShort())
        }

        // -X cap
        val leftCenter = (verts.size / 9).toShort()
        verts.add(-0.5f); verts.add(0f); verts.add(0f)
        verts.add(-1f); verts.add(0f); verts.add(0f)
        verts.add(0.5f); verts.add(0.5f); verts.add(0f)
        for (i in 0..segments) {
            val ang = (i.toFloat() / segments) * (2f * PI.toFloat())
            val cy = cos(ang) * 0.5f
            val cz = sin(ang) * 0.5f
            verts.add(-0.5f); verts.add(cy); verts.add(cz)
            verts.add(-1f); verts.add(0f); verts.add(0f)
            verts.add(0.5f + cy); verts.add(0.5f + cz); verts.add(0f)
        }
        for (i in 0 until segments) {
            idx.add(leftCenter)
            idx.add((leftCenter + 1 + i).toShort())
            idx.add((leftCenter + 1 + i + 1).toShort())
        }

        return MeshData(verts.toFloatArray(), idx.toShortArray())
    }

    /**
     * Roblox WedgePart: ramps up toward +Z (+0.5 Y at +0.5 Z, -0.5 Y at -0.5 Z).
     */
    private fun buildWedgeData(): MeshData {
        val verts = ArrayList<Float>()
        val idx = ArrayList<Short>()
        val s = 1f / sqrt(2f)

        fun pushTri(a: FloatArray, b: FloatArray, c: FloatArray, n: FloatArray) {
            val base = (verts.size / 9).toShort()
            fun p(v: FloatArray, u: Float, w: Float) {
                verts.add(v[0]); verts.add(v[1]); verts.add(v[2])
                verts.add(n[0]); verts.add(n[1]); verts.add(n[2])
                verts.add(u); verts.add(w); verts.add(0f)
            }
            p(a, 0f, 0f); p(b, 1f, 0f); p(c, 1f, 1f)
            idx.add(base); idx.add((base + 1).toShort()); idx.add((base + 2).toShort())
        }

        fun pushQuad(a: FloatArray, b: FloatArray, c: FloatArray, d: FloatArray, n: FloatArray, flag: Float) {
            val base = (verts.size / 9).toShort()
            fun p(v: FloatArray, u: Float, w: Float) {
                verts.add(v[0]); verts.add(v[1]); verts.add(v[2])
                verts.add(n[0]); verts.add(n[1]); verts.add(n[2])
                verts.add(u); verts.add(w); verts.add(flag)
            }
            p(a, 0f, 0f); p(b, 1f, 0f); p(c, 1f, 1f); p(d, 0f, 1f)
            idx.add(base); idx.add((base + 1).toShort()); idx.add((base + 2).toShort())
            idx.add(base); idx.add((base + 2).toShort()); idx.add((base + 3).toShort())
        }

        val blf = floatArrayOf(-0.5f, -0.5f, -0.5f)
        val brf = floatArrayOf(0.5f, -0.5f, -0.5f)
        val blb = floatArrayOf(-0.5f, -0.5f, 0.5f)
        val brb = floatArrayOf(0.5f, -0.5f, 0.5f)
        val tlb = floatArrayOf(-0.5f, 0.5f, 0.5f)
        val trb = floatArrayOf(0.5f, 0.5f, 0.5f)

        // Bottom (-Y)
        pushQuad(blf, brf, brb, blb, floatArrayOf(0f, -1f, 0f), 2f)
        // Back (+Z)
        pushQuad(blb, brb, trb, tlb, floatArrayOf(0f, 0f, 1f), 0f)
        // Sloped top-front
        pushQuad(blf, brf, trb, tlb, floatArrayOf(0f, s, -s), 0f)
        // Left (-X)
        pushTri(blf, blb, tlb, floatArrayOf(-1f, 0f, 0f))
        // Right (+X)
        pushTri(brb, brf, trb, floatArrayOf(1f, 0f, 0f))

        return MeshData(verts.toFloatArray(), idx.toShortArray())
    }

    private fun buildCornerWedgeData(): MeshData {
        val verts = ArrayList<Float>()
        val idx = ArrayList<Short>()
        val s = 1f / sqrt(2f)

        fun pushTri(a: FloatArray, b: FloatArray, c: FloatArray, n: FloatArray) {
            val base = (verts.size / 9).toShort()
            fun p(v: FloatArray, u: Float, w: Float) {
                verts.add(v[0]); verts.add(v[1]); verts.add(v[2])
                verts.add(n[0]); verts.add(n[1]); verts.add(n[2])
                verts.add(u); verts.add(w); verts.add(0f)
            }
            p(a, 0f, 0f); p(b, 1f, 0f); p(c, 0.5f, 1f)
            idx.add(base); idx.add((base + 1).toShort()); idx.add((base + 2).toShort())
        }

        val p00 = floatArrayOf(-0.5f, -0.5f, -0.5f)
        val p10 = floatArrayOf(0.5f, -0.5f, -0.5f)
        val p11 = floatArrayOf(0.5f, -0.5f, 0.5f)
        val p01 = floatArrayOf(-0.5f, -0.5f, 0.5f)
        val apex = floatArrayOf(0.5f, 0.5f, -0.5f)

        // Bottom quad (2 tris)
        pushTri(p00, p10, p11, floatArrayOf(0f, -1f, 0f))
        pushTri(p00, p11, p01, floatArrayOf(0f, -1f, 0f))
        // Back (+X)
        pushTri(p11, p10, apex, floatArrayOf(1f, 0f, 0f))
        // Front (-Z)
        pushTri(p10, p00, apex, floatArrayOf(0f, 0f, -1f))
        // Sloped left (-X/+Y)
        pushTri(p00, p01, apex, floatArrayOf(-s, s, 0f))
        // Sloped back (+Z/+Y)
        pushTri(p01, p11, apex, floatArrayOf(0f, s, s))

        return MeshData(verts.toFloatArray(), idx.toShortArray())
    }

    private fun buildWireBoxVertices(): FloatArray {
        val h = 0.506f
        val c = arrayOf(
            floatArrayOf(-h, -h, -h), floatArrayOf(h, -h, -h),
            floatArrayOf(h, h, -h), floatArrayOf(-h, h, -h),
            floatArrayOf(-h, -h, h), floatArrayOf(h, -h, h),
            floatArrayOf(h, h, h), floatArrayOf(-h, h, h)
        )
        val pairs = intArrayOf(
            0, 1, 1, 2, 2, 3, 3, 0,
            4, 5, 5, 6, 6, 7, 7, 4,
            0, 4, 1, 5, 2, 6, 3, 7
        )
        val out = FloatArray(pairs.size * 3)
        for (i in pairs.indices) {
            val v = c[pairs[i]]
            out[i * 3] = v[0]
            out[i * 3 + 1] = v[1]
            out[i * 3 + 2] = v[2]
        }
        return out
    }
}
