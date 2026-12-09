package com.example

import android.content.ContextWrapper
import com.example.rbx.engine.DynamicLightSnapshot
import com.example.rbx.engine.EngineController
import com.example.rbx.engine.LuauTweenHelper
import com.example.rbx.engine.Math3D
import com.example.rbx.engine.OpaqueBatchClassifier
import com.example.rbx.engine.PhysicsWorld
import com.example.rbx.engine.RbxAssetManager
import com.example.rbx.engine.ScreenTileLightGrid
import com.example.rbx.engine.SpatialPartIndex
import com.example.rbx.engine.TransparentPartSorter
import com.example.rbx.model.CFrame
import com.example.rbx.model.Color3
import com.example.rbx.model.NormalId
import com.example.rbx.model.PartShape
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxMaterial
import com.example.rbx.model.Vec3
import com.example.rbx.parser.DecodedMesh
import com.example.rbx.parser.RbxPlaceLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.random.Random

class Phase4RenderingTest {

    private fun testAssetContext(): ContextWrapper {
        val dir = kotlin.io.path.createTempDirectory("bloxforge_phase4_test").toFile().apply {
            deleteOnExit()
        }
        return object : ContextWrapper(null) {
            override fun getFilesDir(): File = dir
        }
    }

    private fun resolvePlaceFile(name: String): File {
        val candidates = listOf(
            File("src/main/assets/places/$name"),
            File("app/src/main/assets/places/$name")
        )
        return candidates.firstOrNull { it.exists() }
            ?: throw AssertionError("Could not find bundled place '$name' in ${candidates.map { it.absolutePath }}")
    }

    private fun makePart(
        id: String,
        x: Float,
        y: Float,
        z: Float,
        sx: Float = 4f,
        sy: Float = 2f,
        sz: Float = 4f,
        anchored: Boolean = true,
        transparency: Float = 0f,
        shape: PartShape = PartShape.Block
    ): RbxInstance {
        return RbxInstance(id = id, className = "Part", name = id).apply {
            this.anchored = anchored
            this.transparency = transparency
            this.shape = shape
            this.size = Vec3(sx, sy, sz)
            this.cframe = CFrame.fromTranslation(x, y, z)
            this.cachedBoundingRadius = sqrt(sx * sx + sy * sy + sz * sz) * 0.5f
        }
    }

    // -------------------------------------------------------------------------
    // 4.1 Instancing for textured parts (MeshPart, Decal, Texture, PBR)
    // -------------------------------------------------------------------------

    @Test
    fun `textured mesh decal texture and pbr parts group cleanly into instanced batches`() {
        val mgr = RbxAssetManager(testAssetContext())
        mgr.decodedMeshes["111111"] = DecodedMesh(
            vertices = FloatArray(27),
            indices = intArrayOf(0, 1, 2),
            boundsMin = Vec3(-1f, -1f, -1f),
            boundsMax = Vec3(1f, 1f, 1f)
        )

        val parts = ArrayList<RbxInstance>()

        // 2 identical textured MeshParts -> should instance together
        for (i in 0 until 2) {
            parts.add(
                RbxInstance("mp_$i", "MeshPart", "Mesh_$i").apply {
                    meshId = "rbxassetid://111111"
                    textureId = "rbxassetid://222222"
                    size = Vec3(4f, 4f, 4f)
                    cframe = CFrame.fromTranslation(i * 10f, 0f, 0f)
                }
            )
        }

        // 3 identical Decal parts -> should instance together
        for (i in 0 until 3) {
            val p = makePart("dec_$i", i * 8f, 5f, 0f)
            val decal = RbxInstance("d_$i", "Decal", "Poster").apply {
                textureId = "http://www.roblox.com/asset/?id=333333"
                lightFace = NormalId.Front
                parent = p
            }
            p.children.add(decal)
            parts.add(p)
        }

        // 2 identical tiled Texture parts vs 1 different tile scale
        for (i in 0 until 2) {
            val p = makePart("tex_$i", i * 8f, 10f, 0f)
            val tex = RbxInstance("t_$i", "Texture", "BrickTex").apply {
                textureId = "rbxassetid://444444"
                lightFace = NormalId.Top
                studsPerTileU = 4f
                studsPerTileV = 4f
                parent = p
            }
            p.children.add(tex)
            parts.add(p)
        }
        val diffTilePart = makePart("tex_diff", 30f, 10f, 0f)
        val diffTex = RbxInstance("t_diff", "Texture", "BrickTexDiff").apply {
            textureId = "rbxassetid://444444"
            lightFace = NormalId.Top
            studsPerTileU = 8f
            studsPerTileV = 8f
            parent = diffTilePart
        }
        diffTilePart.children.add(diffTex)
        parts.add(diffTilePart)

        // 2 identical SurfaceAppearance PBR parts -> should instance together
        for (i in 0 until 2) {
            val p = makePart("pbr_$i", i * 8f, 15f, 0f)
            val sa = RbxInstance("sa_$i", "SurfaceAppearance", "SurfaceAppearance").apply {
                textureId = "rbxassetid://555551"
                normalMapId = "rbxassetid://555552"
                roughnessMapId = "rbxassetid://555553"
                metalnessMapId = "rbxassetid://555554"
                parent = p
            }
            p.children.add(sa)
            parts.add(p)
        }

        val (batches, singles) = OpaqueBatchClassifier.planBatches(
            parts = parts,
            normalizeId = mgr::normalizeAssetId,
            hasDecodedMesh = { mgr.decodedMeshes.containsKey(it) },
            hasUnionFallbackChildren = { false }
        )

        assertEquals(4, batches.size)
        val meshBatch = batches.entries.firstOrNull { it.key.geometryKey == "mesh:111111" }
        assertNotNull("Expected textured MeshPart instanced batch", meshBatch)
        assertEquals(2, meshBatch!!.value.size)
        assertEquals("222222", meshBatch.key.albedoTexId)

        val decalBatch = batches.entries.firstOrNull { it.key.albedoTexId == "333333" }
        assertNotNull("Expected Decal instanced batch", decalBatch)
        assertEquals(3, decalBatch!!.value.size)

        val pbrBatch = batches.entries.firstOrNull { it.key.albedoTexId == "555551" }
        assertNotNull("Expected SurfaceAppearance PBR instanced batch", pbrBatch)
        assertEquals(2, pbrBatch!!.value.size)
        assertEquals("555552", pbrBatch.key.normalTexId)
        assertEquals("555553", pbrBatch.key.roughnessTexId)
        assertEquals("555554", pbrBatch.key.metalnessTexId)

        assertEquals(1, singles.size)
        assertEquals("tex_diff", singles[0].id)

        mgr.release()
    }

    @Test
    fun `real bundled rbxl maps group textured parts into instanced batches`() {
        val mgr = RbxAssetManager(testAssetContext())
        var sawTexturedBatching = false
        for (fileName in listOf("Hm...rbxl", "some game.rbxl")) {
            val file = resolvePlaceFile(fileName)
            val place = FileInputStream(file).use { RbxPlaceLoader.load(fileName, fileName, it) }
            val opaque = place.allParts.filter { it.transparency <= 0.01f && it.material != RbxMaterial.Glass && it.material != RbxMaterial.ForceField }
            val (batches, singles) = OpaqueBatchClassifier.planBatches(
                parts = opaque,
                normalizeId = mgr::normalizeAssetId,
                hasDecodedMesh = { mgr.decodedMeshes.containsKey(it) },
                hasUnionFallbackChildren = { !mgr.unionFallbackChildren[it].isNullOrEmpty() }
            )
            val texturedInstancedParts = batches.entries
                .filter { it.key.albedoTexId.isNotEmpty() }
                .sumOf { it.value.size }
            if (texturedInstancedParts > 0) sawTexturedBatching = true
            val groupedCount = batches.values.sumOf { it.size }
            assertEquals(
                "Batching should account for every eligible opaque part in $fileName",
                opaque.size,
                groupedCount + singles.size
            )
        }
        assertTrue("Expected at least one bundled map to instance textured parts", sawTexturedBatching)
        mgr.release()
    }

    // -------------------------------------------------------------------------
    // 4.2 SpatialPartIndex BVH culling, shared ray/physics queries, static chunks
    // -------------------------------------------------------------------------

    @Test
    fun `spatial index avoids unnecessary rebuilds and frustum matches brute force on bundled maps`() {
        for (fileName in listOf("Hm...rbxl", "some game.rbxl")) {
            val file = resolvePlaceFile(fileName)
            val place = FileInputStream(file).use { RbxPlaceLoader.load(fileName, fileName, it) }

            val idx = place.spatialIndex
            idx.ensureUpToDate(place)
            val initialRebuilds = idx.rebuildCount
            assertEquals(1, initialRebuilds)

            // Repeated queries without mutations must NOT rebuild BVH
            repeat(5) { idx.ensureUpToDate(place) }
            assertEquals(initialRebuilds, idx.rebuildCount)

            // Bumping only visual revision must NOT rebuild BVH
            place.staticVisualRevision++
            idx.ensureUpToDate(place)
            assertEquals(initialRebuilds, idx.rebuildCount)

            // Bumping physics revision triggers BVH rebuild
            place.staticPhysicsRevision++
            idx.ensureUpToDate(place)
            assertEquals(initialRebuilds + 1, idx.rebuildCount)

            // Compare queryFrustum vs brute-force visibility check on exact same camera
            val camPos = Vec3(0f, 35f, 85f)
            val camTarget = Vec3(0f, 5f, 0f)
            val fwd = (camTarget - camPos).normalized()
            val right = fwd.cross(Vec3.UP).normalized()
            val up = right.cross(fwd).normalized()
            val tanHalfV = tan(Math.toRadians(35.0)).toFloat()
            val tanHalfH = tanHalfV * 1.77f
            val secV = sqrt(1f + tanHalfV * tanHalfV)
            val secH = sqrt(1f + tanHalfH * tanHalfH)
            val baseFar = 1800f

            val bvhOpaque = ArrayList<RbxInstance>()
            val bvhTrans = ArrayList<RbxInstance>()
            idx.queryFrustum(
                camPos.x, camPos.y, camPos.z,
                fwd.x, fwd.y, fwd.z,
                right.x, right.y, right.z,
                up.x, up.y, up.z,
                tanHalfV, tanHalfH, secV, secH, baseFar,
                bvhOpaque, bvhTrans
            )

            val bfOpaqueIds = HashSet<String>()
            val bfTransIds = HashSet<String>()
            for (p in place.allParts) {
                if (p.transparency >= 0.995f) continue
                val radius = p.cachedBoundingRadius
                val delta = p.cframe.position - camPos
                val zDepth = delta.dot(fwd)
                if (zDepth + radius < 0.35f) continue
                val maxDrawDist = min(2200f, max(baseFar, radius * 12f))
                if (zDepth - radius > maxDrawDist) continue
                if (zDepth > 220f && radius < zDepth * 0.0025f) continue
                val zPos = max(0f, zDepth)
                if (abs(delta.dot(right)) > zPos * tanHalfH + radius * secH) continue
                if (abs(delta.dot(up)) > zPos * tanHalfV + radius * secV) continue

                val isTrans = p.transparency > 0.01f ||
                    p.material == RbxMaterial.Glass ||
                    p.material == RbxMaterial.ForceField
                if (isTrans) bfTransIds.add(p.id) else bfOpaqueIds.add(p.id)
            }

            assertEquals("Opaque frustum set mismatch for $fileName", bfOpaqueIds, bvhOpaque.map { it.id }.toHashSet())
            assertEquals("Transparent frustum set mismatch for $fileName", bfTransIds, bvhTrans.map { it.id }.toHashSet())
        }
    }

    @Test
    fun `shared spatial index serves raycast blockcast spherecast and physics broadphase accurately`() {
        val place = RbxPlaceLoader.load(
            "spatial_ray_test",
            "Spatial Ray",
            ByteArrayInputStream("<roblox version=\"4\"><Item class=\"Workspace\"><Properties><string name=\"Name\">Workspace</string></Properties></Item></roblox>".toByteArray())
        )
        val ws = place.workspace
        val targetPart = makePart("Wall", 0f, 4f, -30f, sx = 8f, sy = 8f, sz = 4f, anchored = true).apply {
            parent = ws
        }
        val farPart = makePart("FarWall", 200f, 4f, -30f, sx = 8f, sy = 8f, sz = 4f, anchored = true).apply {
            parent = ws
        }
        val dynPart = makePart("Box", 0f, 10f, -15f, sx = 3f, sy = 3f, sz = 3f, anchored = false).apply {
            parent = ws
        }
        ws.children.addAll(listOf(targetPart, farPart, dynPart))
        place.allParts.addAll(listOf(targetPart, farPart, dynPart))

        val physics = PhysicsWorld(place)
        val nearHits = physics.queryAabbParts(0f, 6f, -23f, 5f, 6f, 10f)
        assertTrue(nearHits.any { it.id == "Wall" })
        assertTrue(nearHits.any { it.id == "Box" })
        assertFalse(nearHits.any { it.id == "FarWall" })

        val rayHit = LuauTweenHelper.raycast(place, Vec3(0f, 4f, 0f), Vec3(0f, 0f, -60f))
        assertNotNull(rayHit)
        assertEquals("Wall", rayHit!!.instance.id)

        val sphereHit = LuauTweenHelper.spherecast(place, Vec3(0f, 10f, 0f), 1.0f, Vec3(0f, 0f, -25f))
        assertNotNull(sphereHit)
        assertEquals("Box", sphereHit!!.instance.id)

        val blockHit = LuauTweenHelper.blockcast(place, CFrame.fromTranslation(0f, 4f, 0f), Vec3(2f, 2f, 2f), Vec3(0f, 0f, -50f))
        assertNotNull(blockHit)
        assertEquals("Wall", blockHit!!.instance.id)
    }

    @Test
    fun `static chunk builder merges anchored primitives into valid world-space geometry buffers`() {
        val place = RbxPlaceLoader.load(
            "chunk_test",
            "Chunk Test",
            ByteArrayInputStream("<roblox version=\"4\"><Item class=\"Workspace\"><Properties><string name=\"Name\">Workspace</string></Properties></Item></roblox>".toByteArray())
        )
        val ws = place.workspace

        val blocks = (0 until 6).map { i ->
            makePart("b_$i", i * 4f, 2f, 0f, sx = 3f, sy = 2f, sz = 3f, anchored = true, shape = PartShape.Block).apply {
                parent = ws
            }
        }
        val wedge = makePart("w_0", 24f, 2f, 0f, sx = 4f, sy = 2f, sz = 4f, anchored = true, shape = PartShape.Wedge).apply {
            parent = ws
        }
        val corner = makePart("cw_0", 28f, 2f, 0f, sx = 4f, sy = 2f, sz = 4f, anchored = true, shape = PartShape.CornerWedge).apply {
            parent = ws
        }
        val transIgnored = makePart("t_0", 4f, 4f, 0f, anchored = true, transparency = 0.5f).apply {
            parent = ws
        }
        ws.children.addAll(blocks + listOf(wedge, corner, transIgnored))
        place.allParts.addAll(blocks + listOf(wedge, corner, transIgnored))

        place.spatialIndex.ensureUpToDate(place)
        val chunks = place.spatialIndex.staticChunks
        assertEquals(1, chunks.size)
        val chunk = chunks[0]
        assertEquals(8, chunk.parts.size)
        assertFalse(chunk.partIds.contains("t_0"))
        assertEquals(chunk.chunkId, place.spatialIndex.partChunkIds["b_0"])

        val geom = SpatialPartIndex.buildStaticChunkGeometry(chunk.parts)
        val expectedVerts = 6 * 24 + 18 + 18
        val expectedIndices = 6 * 36 + 24 + 18
        assertEquals(expectedVerts * SpatialPartIndex.STATIC_VERTEX_FLOATS, geom.vertices.size)
        assertEquals(expectedIndices, geom.indices.size)
        for (idx in geom.indices) {
            assertTrue(idx in 0 until expectedVerts)
        }
        for (v in geom.vertices) {
            assertFalse("Static chunk geometry contained NaN", v.isNaN())
        }
    }

    // -------------------------------------------------------------------------
    // 4.3 Cache snapshot scans instead of scanning allParts / getDescendants per frame
    // -------------------------------------------------------------------------

    @Test
    fun `engine controller reuses light highlight gui and lighting caches across idle frames`() {
        val file = resolvePlaceFile("midnight_skyline.rbxlx")
        val place = FileInputStream(file).use { RbxPlaceLoader.load("midnight_skyline.rbxlx", "Midnight", it) }
        val mgr = RbxAssetManager(testAssetContext())
        val controller = EngineController(place, mgr)

        controller.updateCameraMatrices(1280, 720, FloatArray(16).apply { this[0] = 1f; this[5] = 1f; this[10] = 1f; this[15] = 1f }, FloatArray(16).apply { this[0] = 1f; this[5] = 1f; this[10] = 1f; this[15] = 1f })
        controller.toggleScriptsPaused()
        controller.stepFrame(0.016f)
        controller.captureRenderSnapshot()

        val lCount0 = controller.lightScanRebuildCount
        val hCount0 = controller.highlightMapRebuildCount
        val gCount0 = controller.guiCacheRebuildCount
        val litCount0 = controller.lightingCopyCount

        repeat(10) {
            controller.stepFrame(0.016f)
            controller.captureRenderSnapshot()
        }

        assertEquals("Light cache should not rebuild on idle frames", lCount0, controller.lightScanRebuildCount)
        assertEquals("Highlight map should not rebuild on idle frames", hCount0, controller.highlightMapRebuildCount)
        assertEquals("PlayerGui cache should not rebuild on idle frames", gCount0, controller.guiCacheRebuildCount)
        assertEquals("LightingSettings should not copy on idle frames", litCount0, controller.lightingCopyCount)

        // Mutating a light triggers only light rebuild
        place.lightsRevision++
        controller.captureRenderSnapshot()
        assertEquals(lCount0 + 1, controller.lightScanRebuildCount)
        assertEquals(hCount0, controller.highlightMapRebuildCount)
        assertEquals(gCount0, controller.guiCacheRebuildCount)

        // Mutating highlight triggers only highlight rebuild
        place.highlightRevision++
        controller.captureRenderSnapshot()
        assertEquals(hCount0 + 1, controller.highlightMapRebuildCount)
        assertEquals(gCount0, controller.guiCacheRebuildCount)

        // Mutating lighting triggers lighting snapshot refresh
        place.lighting.clockTime = (place.lighting.clockTime + 1f) % 24f
        val snapAfterTime = controller.captureRenderSnapshot()
        assertEquals(litCount0 + 1, controller.lightingCopyCount)
        assertEquals(place.lighting.clockTime, snapAfterTime.lighting.clockTime, 0.001f)

        controller.release()
        mgr.release()
    }

    // -------------------------------------------------------------------------
    // 4.4 Zero-allocation transparent sorting and matrix writing
    // -------------------------------------------------------------------------

    @Test
    fun `transparent part sorter matches exact descending camera distance across edge cases`() {
        val sorter = TransparentPartSorter()
        val camPos = Vec3(5f, 10f, -4f)

        // Empty and 1-item edge cases
        val empty = ArrayList<RbxInstance>()
        sorter.sortDescending(empty, camPos.x, camPos.y, camPos.z)
        assertTrue(empty.isEmpty())

        val single = arrayListOf(makePart("only", 1f, 2f, 3f, transparency = 0.5f))
        sorter.sortDescending(single, camPos.x, camPos.y, camPos.z)
        assertEquals("only", single[0].id)

        // 500 random + tied distances
        val rng = Random(42)
        val parts = ArrayList<RbxInstance>(500)
        for (i in 0 until 500) {
            val px = if (i < 10) 10f else rng.nextFloat() * 400f - 200f
            val py = if (i < 10) 10f else rng.nextFloat() * 100f - 50f
            val pz = if (i < 10) 10f else rng.nextFloat() * 400f - 200f
            parts.add(makePart("t_$i", px, py, pz, transparency = 0.4f))
        }

        val expectedDists = parts
            .map { (it.cframe.position - camPos).lengthSq() }
            .sortedDescending()

        sorter.sortDescending(parts, camPos.x, camPos.y, camPos.z)

        assertEquals(500, parts.size)
        for (i in 0 until parts.size) {
            val actualDistSq = (parts[i].cframe.position - camPos).lengthSq()
            assertEquals("Mismatch at sorted index $i", expectedDists[i], actualDistSq, 1e-2f)
        }
    }

    @Test
    fun `zero alloc matrix overloads match allocating matrix helpers identically`() {
        val cf = CFrame.fromTranslation(12f, -4f, 18f) * CFrame.fromAnglesXYZ(0.3f, 1.1f, -0.45f)
        val sx = 2.5f
        val sy = 0.75f
        val sz = 4.2f
        val ox = -1.2f
        val oy = 0.8f
        val oz = 0.5f

        val expectedScaled = FloatArray(16)
        val actualScaled = FloatArray(16)
        cf.toGlMatrixColumnMajor(Vec3(sx, sy, sz), expectedScaled)
        cf.toGlMatrixColumnMajor(sx, sy, sz, actualScaled)
        for (i in 0 until 16) {
            assertEquals(expectedScaled[i], actualScaled[i], 1e-5f)
        }

        val expectedOffset = FloatArray(16)
        val actualOffset = FloatArray(16)
        (cf * CFrame.fromTranslation(ox, oy, oz)).toGlMatrixColumnMajor(Vec3(sx, sy, sz), expectedOffset)
        OpaqueBatchClassifier.writeGlMatrixWithLocalOffset(cf, ox, oy, oz, sx, sy, sz, actualOffset)
        for (i in 0 until 16) {
            assertEquals("Mismatch at matrix element $i", expectedOffset[i], actualOffset[i], 1e-5f)
        }
    }

    // -------------------------------------------------------------------------
    // 4.5 Lighting beyond 8 lights + 16x8 screen-space tiled light grid
    // -------------------------------------------------------------------------

    private fun buildPureViewProj(
        eye: Vec3,
        target: Vec3,
        fovDeg: Float,
        aspect: Float,
        near: Float,
        far: Float
    ): FloatArray {
        val f = (target - eye).normalized()
        val s = f.cross(Vec3.UP).normalized()
        val u = s.cross(f)

        val view = FloatArray(16)
        view[0] = s.x;  view[4] = s.y;  view[8] = s.z;   view[12] = -s.dot(eye)
        view[1] = u.x;  view[5] = u.y;  view[9] = u.z;   view[13] = -u.dot(eye)
        view[2] = -f.x; view[6] = -f.y; view[10] = -f.z; view[14] = f.dot(eye)
        view[15] = 1f

        val tanHalfFov = tan(Math.toRadians(fovDeg * 0.5)).toFloat()
        val proj = FloatArray(16)
        proj[0] = 1f / (aspect * tanHalfFov)
        proj[5] = 1f / tanHalfFov
        proj[10] = -(far + near) / (far - near)
        proj[11] = -1f
        proj[14] = -(2f * far * near) / (far - near)

        val out = FloatArray(16)
        for (col in 0 until 4) {
            for (row in 0 until 4) {
                var sum = 0f
                for (k in 0 until 4) {
                    sum += proj[k * 4 + row] * view[col * 4 + k]
                }
                out[col * 4 + row] = sum
            }
        }
        return out
    }

    @Test
    fun `tiled light grid keeps 32 scene lights across left and right screen regions and caps per-tile at 8`() {
        val camPos = Vec3(0f, 10f, 40f)
        val camTarget = Vec3(0f, 10f, 0f)
        val viewProj = buildPureViewProj(camPos, camTarget, 70f, 16f / 9f, 0.4f, 1000f)

        // 16 lights split across left side (indices 0..7) and right side (indices 8..15)
        val splitLights = ArrayList<DynamicLightSnapshot>(16)
        for (i in 0 until 8) {
            splitLights.add(
                DynamicLightSnapshot(
                    pos = Vec3(-28f, 8f + (i % 2) * 2f, -4f + i * 0.5f),
                    range = 14f,
                    color = Color3(1f, 0.2f, 0.2f),
                    brightness = 2.0f
                )
            )
        }
        for (i in 0 until 8) {
            splitLights.add(
                DynamicLightSnapshot(
                    pos = Vec3(28f, 8f + (i % 2) * 2f, -4f + i * 0.5f),
                    range = 14f,
                    color = Color3(0.2f, 0.4f, 1f),
                    brightness = 2.0f
                )
            )
        }

        val grid = ScreenTileLightGrid()
        val selected = ScreenTileLightGrid.selectSceneLights(splitLights, camPos, camTarget, 32)
        assertEquals(16, selected.size)

        grid.build(splitLights, viewProj, camPos)

        // Collect union of light indices present on far-left tiles vs far-right tiles
        val leftTileIndices = HashSet<Int>()
        for (tx in 0..4) {
            for (ty in 0 until ScreenTileLightGrid.TILE_ROWS) {
                leftTileIndices.addAll(grid.getTileLightIndices(tx, ty))
            }
        }
        val rightTileIndices = HashSet<Int>()
        for (tx in 11 until ScreenTileLightGrid.TILE_COLS) {
            for (ty in 0 until ScreenTileLightGrid.TILE_ROWS) {
                rightTileIndices.addAll(grid.getTileLightIndices(tx, ty))
            }
        }

        assertTrue("Left screen tiles should receive left lights (0..7)", (0..7).any { it in leftTileIndices })
        assertTrue("Left screen tiles must exclude distant right lights", (8..15).none { it in leftTileIndices })
        assertTrue("Right screen tiles should receive right lights (8..15)", (8..15).any { it in rightTileIndices })
        assertTrue("Right screen tiles must exclude distant left lights", (0..7).none { it in rightTileIndices })

        // Test 24 overlapping center lights -> cap scene at 32 and per-tile strictly <= 8 prioritizing brightest
        val centerLights = ArrayList<DynamicLightSnapshot>(24)
        for (i in 0 until 24) {
            centerLights.add(
                DynamicLightSnapshot(
                    pos = Vec3(0f, 10f, 0f),
                    range = 35f,
                    color = Color3.WHITE,
                    brightness = (i + 1).toFloat()
                )
            )
        }
        val selectedCenter = ScreenTileLightGrid.selectSceneLights(centerLights, camPos, camTarget, 32)
        assertEquals(24, selectedCenter.size)

        grid.build(selectedCenter, viewProj, camPos)
        val centerTileLights = grid.getTileLightIndices(ScreenTileLightGrid.TILE_COLS / 2, ScreenTileLightGrid.TILE_ROWS / 2)
        assertEquals(ScreenTileLightGrid.MAX_LIGHTS_PER_TILE, centerTileLights.size)
        // Selected lights were sorted descending by brightness (since positions equal), so indices 0..7 are brightest
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6, 7), centerTileLights)
    }

    @Test
    fun `midnight skyline retains more than 8 dynamic scene lights in snapshot`() {
        val file = resolvePlaceFile("midnight_skyline.rbxlx")
        val place = FileInputStream(file).use { RbxPlaceLoader.load("midnight_skyline.rbxlx", "Midnight", it) }
        val totalLights = place.allParts.sumOf { p ->
            p.children.count { c ->
                c.lightEnabled && (c.className == "PointLight" || c.className == "SpotLight" || c.className == "SurfaceLight")
            }
        }
        if (totalLights > 8) {
            val mgr = RbxAssetManager(testAssetContext())
            val controller = EngineController(place, mgr)
            controller.stepFrame(0.016f)
            val snap = controller.captureRenderSnapshot()
            assertTrue(
                "Expected more than 8 dynamic lights captured when scene has $totalLights lights, got ${snap.dynamicLights.size}",
                snap.dynamicLights.size > 8 && snap.dynamicLights.size <= ScreenTileLightGrid.MAX_SCENE_LIGHTS
            )
            controller.release()
            mgr.release()
        }
    }
}
