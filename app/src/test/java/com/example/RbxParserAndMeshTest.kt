package com.example

import com.example.rbx.engine.Math3D
import com.example.rbx.engine.PhysicsWorld
import com.example.rbx.engine.LuauRuntime
import com.example.rbx.model.AvatarRigType
import com.example.rbx.model.CFrame
import com.example.rbx.model.RbxMaterial
import com.example.rbx.model.UDim2
import com.example.rbx.model.Vec3
import com.example.rbx.parser.DracoAndCsgDecoder
import com.example.rbx.parser.Lz4BlockDecoder
import com.example.rbx.parser.RbxPlaceLoader
import com.example.rbx.parser.RbxlBinaryParser
import com.example.rbx.parser.RobloxMeshDecoder
import com.example.rbx.ui.parseRobloxRichText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

class RbxParserAndMeshTest {

    @Test
    fun testXmlRbxlxPlaceLoadAndRayPicking() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="SpawnLocation">
                  <Properties>
                    <string name="Name">StartPad</string>
                    <bool name="Anchored">true</bool>
                    <int name="BrickColor">23</int>
                    <token name="Material">272</token>
                    <Vector3 name="size"><X>12</X><Y>2</Y><Z>12</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>0</X><Y>1</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
                <Item class="Part">
                  <Properties>
                    <string name="Name">NeonBlock</string>
                    <bool name="Anchored">true</bool>
                    <token name="Material">288</token>
                    <Vector3 name="size"><X>4</X><Y>4</Y><Z>4</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>10</X><Y>2</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
              </Item>
              <Item class="Lighting">
                <Properties><float name="ClockTime">15.5</float></Properties>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("test", "Test Place", ByteArrayInputStream(xml.toByteArray()))
        assertEquals("RBXLX", place.format)
        assertEquals(2, place.allParts.size)
        assertEquals(1, place.spawnLocations.size)
        assertEquals(15.5f, place.lighting.clockTime, 0.01f)

        val neon = place.allParts.first { it.name == "NeonBlock" }
        assertEquals(RbxMaterial.Neon, neon.material)

        val ray = Math3D.Ray(Vec3(10f, 2f, 20f), Vec3(0f, 0f, -1f))
        val hitDist = Math3D.rayIntersectsObb(ray, neon.cframe, neon.size)
        assertNotNull(hitDist)
        assertEquals(18f, hitDist!!, 0.01f)

        val physics = PhysicsWorld(place)
        assertTrue(physics.avatarPos.y > 2f)
    }

    @Test
    fun testXmlMeshPartContentUrlAndDecal() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="MeshPart">
                  <Properties>
                    <string name="Name">CustomCrate</string>
                    <Content name="MeshId"><url>rbxassetid://12345678</url></Content>
                    <Content name="TextureID"><url>rbxassetid://87654321</url></Content>
                    <Vector3 name="InitialSize"><X>2</X><Y>2</Y><Z>2</Z></Vector3>
                    <Vector3 name="size"><X>4</X><Y>4</Y><Z>4</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>0</X><Y>2</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("mesh", "Mesh Test", ByteArrayInputStream(xml.toByteArray()))
        val crate = place.allParts.first()
        assertEquals("url:rbxassetid://12345678", crate.resolveEffectiveMeshKey())
        assertEquals("rbxassetid://87654321", crate.resolveEffectiveTextureId())
        assertTrue(place.referencedAssetUrls.contains("rbxassetid://12345678"))
        assertTrue(place.referencedAssetUrls.contains("rbxassetid://87654321"))
    }

    @Test
    fun testFileMeshV1AndV2Decode() {
        // FileMesh v1.01 ASCII triangle
        val v1 = """
            version 1.01
            1
            [0,0,0][0,1,0][0,0,0][1,0,0][0,1,0][1,0,0][0,0,1][0,1,0][0,1,0]
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)
        val meshV1 = RobloxMeshDecoder.decodeFileMesh(v1)
        assertNotNull(meshV1)
        assertEquals(3, meshV1!!.indices.size)
        assertEquals(27, meshV1.vertices.size)

        // FileMesh v2.00 binary triangle (36-byte vertex, 12-byte face)
        val out = ByteArrayOutputStream()
        out.write("version 2.00\n".toByteArray(StandardCharsets.US_ASCII))
        val hdr = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        hdr.putShort(12) // sizeof header
        hdr.put(36)      // vertSize (pos3+norm3+uv2+rgba4 = 36)
        hdr.put(12)      // faceSize
        hdr.putInt(3)    // numVerts
        hdr.putInt(1)    // numFaces
        out.write(hdr.array())

        val body = ByteBuffer.allocate(3 * 36 + 12).order(ByteOrder.LITTLE_ENDIAN)
        val coords = listOf(0f to 0f, 1f to 0f, 0f to 1f)
        for ((x, z) in coords) {
            body.putFloat(x); body.putFloat(0f); body.putFloat(z) // pos
            body.putFloat(0f); body.putFloat(1f); body.putFloat(0f) // normal
            body.putFloat(x); body.putFloat(z) // uv
            body.putInt(0xFFFFFFFF.toInt()) // rgba
        }
        body.putInt(0); body.putInt(1); body.putInt(2)
        out.write(body.array())

        val meshV2 = RobloxMeshDecoder.decodeFileMesh(out.toByteArray())
        assertNotNull(meshV2)
        assertEquals(3, meshV2!!.indices.size)
        assertEquals(1f, meshV2.boundsMax.x, 0.001f)
    }

    @Test
    fun testUnionCsgmdlXorDecode() {
        val xorKey = intArrayOf(
            86, 46, 110, 88, 49, 32, 48, 4, 52, 105, 12, 119, 12, 1, 94, 0,
            26, 96, 55, 105, 29, 82, 43, 7, 79, 36, 89, 101, 83, 4, 122
        )
        val buf = ByteBuffer.allocate(6 + 4 + 16 + 8 + 3 * 36 + 4 + 12).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("CSGMDL".toByteArray(StandardCharsets.US_ASCII))
        buf.putInt(2) // version 2
        buf.put(ByteArray(16)) // 16-byte hash
        buf.putInt(3) // vCount
        buf.putInt(36) // vStride
        for (i in 0 until 3) {
            buf.putFloat(i.toFloat()); buf.putFloat(0f); buf.putFloat(0f)
            buf.putFloat(0f); buf.putFloat(1f); buf.putFloat(0f)
            buf.putFloat(0f); buf.putFloat(0f); buf.putFloat(0f)
        }
        buf.putInt(3)
        buf.putInt(0); buf.putInt(1); buf.putInt(2)

        val clear = buf.array()
        val masked = ByteArray(clear.size) { i -> (clear[i].toInt() xor xorKey[i % xorKey.size]).toByte() }

        val decoded = RobloxMeshDecoder.decodeUnionMeshData(masked)
        assertNotNull(decoded)
        assertEquals(3, decoded!!.indices.size)
        assertEquals(2f, decoded.boundsMax.x, 0.001f)
    }

    @Test
    fun testBinaryRbxlHeaderAndUncompressedChunk() {
        val out = ByteArrayOutputStream()
        out.write(
            byteArrayOf(
                0x3C, 0x72, 0x6F, 0x62, 0x6C, 0x6F, 0x78, 0x21,
                0x89.toByte(), 0xFF.toByte(), 0x0D, 0x0A, 0x1A, 0x0A
            )
        )
        val hdr = ByteBuffer.allocate(18).order(ByteOrder.LITTLE_ENDIAN)
        hdr.putShort(0) // version
        hdr.putInt(1)   // classCount
        hdr.putInt(1)   // instanceCount
        hdr.putLong(0)  // reserved
        out.write(hdr.array())

        val instPayload = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN)
        instPayload.putInt(0) // classIndex
        val clsBytes = "Workspace".toByteArray(StandardCharsets.UTF_8)
        instPayload.putInt(clsBytes.size)
        instPayload.put(clsBytes)
        instPayload.put(1) // service format
        instPayload.putInt(1) // count
        instPayload.putInt(0) // interleaved ref 0
        instPayload.put(1) // service marker
        val instBytes = instPayload.array().copyOf(instPayload.position())

        writeChunk(out, "INST", instBytes)
        writeChunk(out, "END\u0000", ByteArray(0))

        val bytes = out.toByteArray()
        assertTrue(RbxlBinaryParser.isBinaryRbxl(bytes))
        val parsed = RbxlBinaryParser.parse(bytes)
        assertEquals("Workspace", parsed.root.children.first().className)
    }

    @Test
    fun testLz4DecompressLiteralOnly() {
        val compressed = byteArrayOf(0x50, 'H'.code.toByte(), 'e'.code.toByte(), 'l'.code.toByte(), 'l'.code.toByte(), 'o'.code.toByte())
        val result = Lz4BlockDecoder.decompress(compressed, 5)
        assertEquals("Hello", String(result, StandardCharsets.UTF_8))
    }

    @Test
    fun testXmlGuiUDim2Vector2AndBillboardAdornee() {
        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="Part" referent="PART_GOAL">
                  <Properties>
                    <string name="Name">GoalPart</string>
                    <bool name="Anchored">true</bool>
                    <Vector3 name="size"><X>4</X><Y>4</Y><Z>4</Z></Vector3>
                    <CoordinateFrame name="CFrame"><X>0</X><Y>5</Y><Z>0</Z></CoordinateFrame>
                  </Properties>
                </Item>
              </Item>
              <Item class="StarterPlayer">
                <Properties>
                  <string name="Name">StarterPlayer</string>
                  <token name="GameAvatarType">1</token>
                </Properties>
              </Item>
              <Item class="SoundService">
                <Properties><string name="Name">SoundService</string></Properties>
                <Item class="Sound">
                  <Properties>
                    <string name="Name">ThemeMusic</string>
                    <Content name="SoundId"><url>rbxassetid://1843536100</url></Content>
                    <float name="Volume">0.75</float>
                    <bool name="Looped">true</bool>
                    <bool name="Playing">true</bool>
                  </Properties>
                </Item>
              </Item>
              <Item class="StarterGui">
                <Properties><string name="Name">StarterGui</string></Properties>
                <Item class="ScreenGui">
                  <Properties><string name="Name">MainHud</string></Properties>
                  <Item class="TextButton">
                    <Properties>
                      <string name="Name">ActionBtn</string>
                      <string name="Text">Tap Me</string>
                      <UDim2 name="Position"><X><S>0.5</S><O>-20</O></X><Y><S>0.8</S><O>10</O></Y></UDim2>
                      <UDim2 name="Size"><XS>0</XS><XO>160</XO><YS>0</YS><YO>48</YO></UDim2>
                      <Vector2 name="AnchorPoint"><X>0.5</X><Y>1</Y></Vector2>
                    </Properties>
                  </Item>
                </Item>
                <Item class="BillboardGui">
                  <Properties>
                    <string name="Name">GoalTag</string>
                    <Ref name="Adornee">PART_GOAL</Ref>
                  </Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("gui", "GUI Test", ByteArrayInputStream(xml.toByteArray()))
        assertEquals(AvatarRigType.R15, place.avatarRigType)
        assertEquals(1, place.sounds.size)
        assertEquals("rbxassetid://1843536100", place.sounds.first().soundId)
        assertTrue(place.referencedAssetUrls.contains("rbxassetid://1843536100"))

        val sg = requireNotNull(place.starterGui)
        val btn = requireNotNull(sg.findFirstChild("ActionBtn", true))
        assertEquals(UDim2(0.5f, -20, 0.8f, 10), btn.guiPosition)
        assertEquals(UDim2(0f, 160, 0f, 48), btn.guiSize)
        assertEquals(0.5f, btn.anchorPoint.x, 0.001f)
        assertEquals(1.0f, btn.anchorPoint.y, 0.001f)

        val bb = requireNotNull(sg.findFirstChild("GoalTag"))
        assertEquals("GoalPart", bb.adornee?.name)
    }

    @Test
    fun testBundledShowcasePlacesParseCleanly() {
        val crossroads = java.io.File("src/main/assets/places/classic_crossroads.rbxlx")
        val obby = java.io.File("src/main/assets/places/neon_ascent_obby.rbxlx")
        if (crossroads.exists()) {
            val place = RbxPlaceLoader.load("cc", "Classic Crossroads", crossroads.inputStream())
            assertTrue(place.beamsAndTrails.isNotEmpty())
            assertTrue(place.highlights.isNotEmpty())
            assertTrue(place.constraints.isNotEmpty())
            assertTrue(place.lighting.atmoDensity > 0f)
        }
        if (obby.exists()) {
            val place = RbxPlaceLoader.load("obby", "Neon Ascent Obby", obby.inputStream())
            assertTrue(place.beamsAndTrails.size >= 2)
            assertTrue(place.highlights.isNotEmpty())
            assertTrue(place.lighting.atmoDensity > 0f)
        }
    }

    @Test
    fun testBinaryRbxlModernTypesAndGenericRefs() {
        val out = ByteArrayOutputStream()
        out.write(
            byteArrayOf(
                0x3C, 0x72, 0x6F, 0x62, 0x6C, 0x6F, 0x78, 0x21,
                0x89.toByte(), 0xFF.toByte(), 0x0D, 0x0A, 0x1A, 0x0A
            )
        )
        val hdr = ByteBuffer.allocate(18).order(ByteOrder.LITTLE_ENDIAN)
        hdr.putShort(0) // version
        hdr.putInt(6)   // classCount
        hdr.putInt(6)   // instanceCount
        hdr.putLong(0)  // reserved
        out.write(hdr.array())

        fun writeInstChunk(classIdx: Int, clsName: String, refId: Int, isService: Boolean) {
            val p = ByteArrayOutputStream()
            val hdrB = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            hdrB.putInt(classIdx)
            val cb = clsName.toByteArray(StandardCharsets.UTF_8)
            hdrB.putInt(cb.size)
            p.write(hdrB.array())
            p.write(cb)
            p.write(if (isService) 1 else 0)
            p.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(1).array())
            p.write(writeTransformedInts(intArrayOf(int32ZigZag(refId))))
            if (isService) p.write(1)
            writeChunk(out, "INST", p.toByteArray())
        }

        writeInstChunk(0, "Workspace", 0, true)
        writeInstChunk(1, "Model", 1, false)
        writeInstChunk(2, "Part", 2, false)
        writeInstChunk(3, "ObjectValue", 3, false)
        writeInstChunk(4, "RayValue", 4, false)
        writeInstChunk(5, "MeshPart", 5, false)

        fun propHeader(classIdx: Int, name: String, typeId: Int): ByteArrayOutputStream {
            val p = ByteArrayOutputStream()
            val b = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            b.putInt(classIdx)
            val nb = name.toByteArray(StandardCharsets.UTF_8)
            b.putInt(nb.size)
            p.write(b.array())
            p.write(nb)
            p.write(typeId)
            return p
        }

        propHeader(2, "Name", 0x01).apply {
            val sb = "TargetPart".toByteArray(StandardCharsets.UTF_8)
            write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(sb.size).array())
            write(sb)
            writeChunk(out, "PROP", toByteArray())
        }
        propHeader(2, "size", 0x10).apply {
            write(byteArrayOf(0x01))
            write(writeTransformedFloats(floatArrayOf(0f)))
            write(writeTransformedFloats(floatArrayOf(0f)))
            write(writeTransformedFloats(floatArrayOf(0f)))
            writeChunk(out, "PROP", toByteArray())
        }
        propHeader(2, "size", 0x0E).apply {
            write(writeTransformedFloats(floatArrayOf(4f)))
            write(writeTransformedFloats(floatArrayOf(6f)))
            write(writeTransformedFloats(floatArrayOf(8f)))
            writeChunk(out, "PROP", toByteArray())
        }

        propHeader(1, "PrimaryPart", 0x13).apply {
            write(writeTransformedInts(intArrayOf(int32ZigZag(2))))
            writeChunk(out, "PROP", toByteArray())
        }
        propHeader(1, "WorldPivot", 0x1E).apply {
            write(byteArrayOf(0x01))
            write(writeTransformedFloats(floatArrayOf(12f)))
            write(writeTransformedFloats(floatArrayOf(5f)))
            write(writeTransformedFloats(floatArrayOf(-3f)))
            write(0x02)
            write(byteArrayOf(0x01))
            writeChunk(out, "PROP", toByteArray())
        }

        propHeader(3, "Value", 0x13).apply {
            write(writeTransformedInts(intArrayOf(int32ZigZag(2))))
            writeChunk(out, "PROP", toByteArray())
        }
        propHeader(3, "BigCount", 0x1B).apply {
            write(writeTransformedLongs(longArrayOf(int64ZigZag(9876543210123L))))
            writeChunk(out, "PROP", toByteArray())
        }

        propHeader(4, "Value", 0x08).apply {
            val rb = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
            rb.putFloat(1f); rb.putFloat(2f); rb.putFloat(3f)
            rb.putFloat(0f); rb.putFloat(1f); rb.putFloat(0f)
            write(rb.array())
            writeChunk(out, "PROP", toByteArray())
        }
        propHeader(4, "ClipRect", 0x18).apply {
            write(writeTransformedFloats(floatArrayOf(10f)))
            write(writeTransformedFloats(floatArrayOf(20f)))
            write(writeTransformedFloats(floatArrayOf(110f)))
            write(writeTransformedFloats(floatArrayOf(220f)))
            writeChunk(out, "PROP", toByteArray())
        }

        propHeader(5, "MeshContent", 0x22).apply {
            val uriBytes = "rbxassetid://99887766".toByteArray(StandardCharsets.UTF_8)
            write(writeTransformedInts(intArrayOf(1)))
            write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(1).array())
            write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(uriBytes.size).array())
            write(uriBytes)
            write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(0).array())
            write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(0).array())
            writeChunk(out, "PROP", toByteArray())
        }
        propHeader(5, "Capabilities", 0x21).apply {
            write(writeTransformedLongs(longArrayOf(0x15L)))
            writeChunk(out, "PROP", toByteArray())
        }

        ByteArrayOutputStream().apply {
            write(0)
            write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(6).array())
            write(writeTransformedInts(intArrayOf(int32ZigZag(0), int32ZigZag(1), int32ZigZag(1), int32ZigZag(1), int32ZigZag(1), int32ZigZag(1))))
            write(writeTransformedInts(intArrayOf(int32ZigZag(-1), int32ZigZag(1), int32ZigZag(1), int32ZigZag(-1), int32ZigZag(0), int32ZigZag(0))))
            writeChunk(out, "PRNT", toByteArray())
        }
        writeChunk(out, "END\u0000", ByteArray(0))

        val place = RbxPlaceLoader.load("bin_modern", "Binary Modern", ByteArrayInputStream(out.toByteArray()))
        val model = place.workspace.findFirstChild("Model")!!
        val targetPart = model.findFirstChild("TargetPart")!!
        val objVal = place.workspace.findFirstChild("ObjectValue")!!
        val rayVal = place.workspace.findFirstChild("RayValue")!!
        val meshPart = place.workspace.findFirstChild("MeshPart")!!

        assertEquals(targetPart, model.primaryPart)
        assertNotNull(model.worldPivot)
        assertEquals(12f, model.worldPivot!!.position.x, 0.01f)
        assertEquals(targetPart, objVal.valueData)
        assertEquals(9876543210123L, objVal.properties["BigCount"])
        val decodedRay = rayVal.valueData as com.example.rbx.model.RbxRay
        assertEquals(Vec3(1f, 2f, 3f), decodedRay.origin)
        assertEquals(Vec3(0f, 1f, 0f), decodedRay.direction)
        val decodedRect = rayVal.properties["ClipRect"] as com.example.rbx.model.RbxRect
        assertEquals(100f, decodedRect.width, 0.01f)
        assertEquals(200f, decodedRect.height, 0.01f)
        assertEquals("rbxassetid://99887766", meshPart.meshId)
        assertEquals(0x15L, meshPart.properties["Capabilities"])
    }

    @Test
    fun testLargeBinaryRbxlTypesPhysicalPropsAttributesAndSharedMesh() {
        val out = ByteArrayOutputStream()
        out.write(
            byteArrayOf(
                0x3C, 0x72, 0x6F, 0x62, 0x6C, 0x6F, 0x78, 0x21,
                0x89.toByte(), 0xFF.toByte(), 0x0D, 0x0A, 0x1A, 0x0A
            )
        )
        val hdr = ByteBuffer.allocate(18).order(ByteOrder.LITTLE_ENDIAN)
        hdr.putShort(0)
        hdr.putInt(3)
        hdr.putInt(3)
        hdr.putLong(0)
        out.write(hdr.array())

        fun writeInstChunk(classIdx: Int, clsName: String, refId: Int, isService: Boolean) {
            val p = ByteArrayOutputStream()
            val hdrB = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            hdrB.putInt(classIdx)
            val cb = clsName.toByteArray(StandardCharsets.UTF_8)
            hdrB.putInt(cb.size)
            p.write(hdrB.array())
            p.write(cb)
            p.write(if (isService) 1 else 0)
            p.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(1).array())
            p.write(writeTransformedInts(intArrayOf(int32ZigZag(refId))))
            if (isService) p.write(1)
            writeChunk(out, "INST", p.toByteArray())
        }

        writeInstChunk(0, "Workspace", 0, true)
        writeInstChunk(1, "Part", 1, false)
        writeInstChunk(2, "Terrain", 2, false)

        fun propHeader(classIdx: Int, name: String, typeId: Int): ByteArrayOutputStream {
            val p = ByteArrayOutputStream()
            val b = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            b.putInt(classIdx)
            val nb = name.toByteArray(StandardCharsets.UTF_8)
            b.putInt(nb.size)
            p.write(b.array())
            p.write(nb)
            p.write(typeId)
            return p
        }

        propHeader(1, "CustomPhysicalProperties", 0x19).apply {
            val pb = ByteBuffer.allocate(1 + 24).order(ByteOrder.LITTLE_ENDIAN)
            pb.put(0x03.toByte())
            pb.putFloat(2.5f)
            pb.putFloat(0.45f)
            pb.putFloat(0.8f)
            pb.putFloat(1.0f)
            pb.putFloat(1.0f)
            pb.putFloat(0.33f)
            write(pb.array())
            writeChunk(out, "PROP", toByteArray())
        }

        propHeader(1, "GridCell", 0x0F).apply {
            val v2b = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
            v2b.putShort((-12).toShort())
            v2b.putShort(34.toShort())
            write(v2b.array())
            writeChunk(out, "PROP", toByteArray())
        }

        propHeader(1, "AttributesSerialize", 0x01).apply {
            val attrOut = ByteArrayOutputStream()
            attrOut.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(2).array())
            fun writeKey(k: String) {
                val kb = k.toByteArray(StandardCharsets.UTF_8)
                attrOut.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(kb.size).array())
                attrOut.write(kb)
            }
            writeKey("DamageFloat")
            attrOut.write(0x06)
            attrOut.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(99.5f).array())
            writeKey("ClipRect")
            attrOut.write(0x1A)
            attrOut.write(ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putFloat(10f).putFloat(20f).putFloat(50f).putFloat(80f).array())
            val ab = attrOut.toByteArray()
            write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(ab.size).array())
            write(ab)
            writeChunk(out, "PROP", toByteArray())
        }

        val rawGrid = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05)
        propHeader(2, "SmoothGrid", 0x01).apply {
            write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(rawGrid.size).array())
            write(rawGrid)
            writeChunk(out, "PROP", toByteArray())
        }

        ByteArrayOutputStream().apply {
            write(0)
            write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(3).array())
            write(writeTransformedInts(intArrayOf(int32ZigZag(0), int32ZigZag(1), int32ZigZag(1))))
            write(writeTransformedInts(intArrayOf(int32ZigZag(-1), int32ZigZag(1), int32ZigZag(0))))
            writeChunk(out, "PRNT", toByteArray())
        }
        writeChunk(out, "END\u0000", ByteArray(0))

        val place = RbxPlaceLoader.load("bin_ext", "Binary Ext", ByteArrayInputStream(out.toByteArray()))
        val part = place.workspace.findFirstChild("Part")!!
        val terrain = place.workspace.findFirstChild("Terrain")!!

        assertEquals(0.45f, part.friction, 0.01f)
        assertEquals(0.8f, part.restitution, 0.01f)
        assertEquals(2.5f, part.density, 0.01f)
        assertEquals(com.example.rbx.model.Vec2(-12f, 34f), part.properties["GridCell"])
        assertEquals(99.5, (part.attributes["DamageFloat"] as Number).toDouble(), 0.01)
        val clipRect = part.attributes["ClipRect"] as com.example.rbx.model.RbxRect
        assertEquals(40f, clipRect.width, 0.01f)
        assertEquals(60f, clipRect.height, 0.01f)
        assertTrue(terrain.properties["SmoothGrid"] is ByteArray)
        assertEquals(5, (terrain.properties["SmoothGrid"] as ByteArray).size)
    }

    @Test
    fun testSmoothVoxelTerrainDecodeManipulateCollideAndRaycast() {
        val sgOut = ByteArrayOutputStream()
        sgOut.write("SGVD".toByteArray(StandardCharsets.US_ASCII))
        val hdr = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
        hdr.putInt(1)
        hdr.putInt(0); hdr.putInt(0); hdr.putInt(0)
        hdr.putInt(2)
        sgOut.write(hdr.array())
        sgOut.write(byteArrayOf(1, 255.toByte(), 64))
        sgOut.write(byteArrayOf(4, 255.toByte(), 32))

        val b64Smooth = java.util.Base64.getEncoder().encodeToString(sgOut.toByteArray())
        val matColors = byteArrayOf(50, 180.toByte(), 60, 210.toByte(), 190.toByte(), 120, 100, 100, 100, 20, 130.toByte(), 220.toByte())
        val b64Colors = java.util.Base64.getEncoder().encodeToString(matColors)

        val xml = """
            <roblox version="4">
              <Item class="Workspace">
                <Properties><string name="Name">Workspace</string></Properties>
                <Item class="Terrain">
                  <Properties>
                    <string name="Name">Terrain</string>
                    <BinaryString name="SmoothGrid">$b64Smooth</BinaryString>
                    <BinaryString name="MaterialColors">$b64Colors</BinaryString>
                  </Properties>
                </Item>
                <Item class="Script">
                  <Properties>
                    <string name="Name">TerrainScript</string>
                    <ProtectedString name="Source"><![CDATA[
local t = workspace.Terrain
t:FillBlock(CFrame.new(12, 8, 12), Vector3.new(12, 8, 12), Enum.Material.Rock)
t:FillBall(Vector3.new(32, 8, 12), 6, Enum.Material.Sand)
local mats, occs = t:ReadVoxels(Region3.new(Vector3.new(8, 4, 8), Vector3.new(16, 12, 16)), 4)
assert(mats[1][1][1] ~= nil and occs[1][1][1] >= 0)
t:WriteVoxels(Region3.new(Vector3.new(40, 4, 40), Vector3.new(44, 8, 44)), 4, mats, occs)
local hit = workspace:Raycast(Vector3.new(12, 30, 12), Vector3.new(0, -40, 0))
local out = Instance.new("BoolValue", workspace)
out.Name = "TerrainRayOk"
out.Value = (hit ~= nil and hit.Instance == t and hit.Position.Y > 6)
                    ]]></ProtectedString>
                  </Properties>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()

        val place = RbxPlaceLoader.load("terrain_vox", "Voxel Terrain", ByteArrayInputStream(xml.toByteArray()))
        val engine = place.terrainVoxelEngine
        assertTrue(engine.hasVoxels)
        val chunks = engine.getChunkMeshes()
        assertTrue("Expected Surface Nets terrain chunks", chunks.isNotEmpty())
        assertTrue("Expected solid geometry", chunks.any { it.solidIndices.isNotEmpty() })
        assertTrue("Expected water geometry", chunks.any { it.waterIndices.isNotEmpty() })

        val physics = PhysicsWorld(place)
        val runtime = LuauRuntime(place, physics, { _, _, _ -> })
        runtime.startAllScripts()
        runtime.stop()

        assertEquals(true, place.workspace.findFirstChild("TerrainRayOk")?.valueData)
        val push = engine.collideSphere(Vec3(12f, 12.2f, 12f), 1.5f)
        assertNotNull(push)
        assertTrue(push!!.y > 0.05f)
    }

    @Test
    fun testFileMeshV6DracoSkinningAndCsgPhysicsHulls() {
        val out = ByteArrayOutputStream()
        out.write("version 6.00\n".toByteArray(StandardCharsets.US_ASCII))

        val draco = ByteArrayOutputStream()
        draco.write("DRACO".toByteArray(StandardCharsets.US_ASCII))
        draco.write(byteArrayOf(2, 2, 1, 0, 0, 0))
        draco.write(2)
        draco.write(4)
        draco.write(0)
        draco.write(byteArrayOf(0, 1, 2, 0, 2, 3))
        draco.write(1)
        draco.write(0)
        draco.write(3)
        val posBuf = ByteBuffer.allocate(4 * 12).order(ByteOrder.LITTLE_ENDIAN)
        posBuf.putFloat(0f).putFloat(0f).putFloat(0f)
        posBuf.putFloat(2f).putFloat(0f).putFloat(0f)
        posBuf.putFloat(2f).putFloat(2f).putFloat(0f)
        posBuf.putFloat(0f).putFloat(2f).putFloat(0f)
        draco.write(posBuf.array())

        val coreChunk = ByteArrayOutputStream()
        val dracoBytes = draco.toByteArray()
        val cb = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(dracoBytes.size)
        coreChunk.write(cb.array())
        coreChunk.write(dracoBytes)

        fun writeChunkHdr(tag: String, ver: Int, payload: ByteArray) {
            out.write(tag.padEnd(8, '\u0000').toByteArray(StandardCharsets.US_ASCII))
            val h = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(ver).putInt(payload.size)
            out.write(h.array())
            out.write(payload)
        }
        writeChunkHdr("COREMESH", 2, coreChunk.toByteArray())

        val skinChunk = ByteArrayOutputStream()
        skinChunk.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(4).array())
        repeat(4) {
            skinChunk.write(byteArrayOf(0, 0, 0, 0, 255.toByte(), 0, 0, 0))
        }
        skinChunk.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(1).putInt(5).array())
        val boneBuf = ByteBuffer.allocate(60).order(ByteOrder.LITTLE_ENDIAN)
        boneBuf.putInt(0)
        boneBuf.putShort(-1)
        boneBuf.putShort(0)
        boneBuf.putFloat(0f)
        boneBuf.putFloat(1f).putFloat(0f).putFloat(0f)
        boneBuf.putFloat(0f).putFloat(1f).putFloat(0f)
        boneBuf.putFloat(0f).putFloat(0f).putFloat(1f)
        boneBuf.putFloat(0f).putFloat(0f).putFloat(0f)
        skinChunk.write(boneBuf.array())
        skinChunk.write("Root\u0000".toByteArray(StandardCharsets.UTF_8))
        writeChunkHdr("SKINNING", 1, skinChunk.toByteArray())

        val mesh = RobloxMeshDecoder.decodeFileMesh(out.toByteArray())
        assertNotNull(mesh)
        assertNotNull(mesh!!.skinData)
        assertEquals(6, mesh.indices.size)
        assertEquals("Root", mesh.skinData!!.bones[0].name)

        val meshPart = com.example.rbx.model.RbxInstance("mp", "MeshPart", "RigPart")
        val bone = com.example.rbx.model.RbxInstance("b0", "Bone", "Root")
        bone.cframe = CFrame.fromTranslation(0f, 5f, 0f)
        meshPart.addChild(bone)
        val deformed = DracoAndCsgDecoder.applySkeletalSkinning(mesh, meshPart)
        assertTrue(deformed.boundsMax.y > 6.5f)

        val csgRaw = ByteArrayOutputStream()
        csgRaw.write("CSGPHS".toByteArray(StandardCharsets.US_ASCII))
        csgRaw.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(2).putInt(1).array())
        val hullVerts = arrayOf(
            Vec3(-1f, -1f, -1f), Vec3(1f, -1f, -1f), Vec3(1f, 1f, -1f), Vec3(-1f, 1f, -1f),
            Vec3(-1f, -1f, 1f), Vec3(1f, -1f, 1f), Vec3(1f, 1f, 1f), Vec3(-1f, 1f, 1f)
        )
        val triIdx = intArrayOf(
            0, 2, 1, 0, 3, 2, 4, 5, 6, 4, 6, 7,
            0, 1, 5, 0, 5, 4, 2, 3, 7, 2, 7, 6,
            0, 7, 3, 0, 4, 7, 1, 2, 6, 1, 6, 5
        )
        csgRaw.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(hullVerts.size).putInt(triIdx.size).array())
        val hvBuf = ByteBuffer.allocate(hullVerts.size * 12).order(ByteOrder.LITTLE_ENDIAN)
        hullVerts.forEach { v -> hvBuf.putFloat(v.x).putFloat(v.y).putFloat(v.z) }
        csgRaw.write(hvBuf.array())
        val hiBuf = ByteBuffer.allocate(triIdx.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        triIdx.forEach { hiBuf.putInt(it) }
        csgRaw.write(hiBuf.array())

        val xorKey = intArrayOf(
            86, 46, 110, 88, 49, 32, 48, 4, 52, 105, 12, 119, 12, 1, 94, 0,
            26, 96, 55, 105, 29, 82, 43, 7, 79, 36, 89, 101, 83, 4, 122
        )
        val rawBytes = csgRaw.toByteArray()
        val masked = ByteArray(rawBytes.size) { i -> (rawBytes[i].toInt() xor xorKey[i % xorKey.size]).toByte() }
        val hulls = DracoAndCsgDecoder.decodeCsgPhysicsData(masked)
        assertEquals(1, hulls.size)
        val rayHit = DracoAndCsgDecoder.raycastConvexHullsLocal(Vec3(0f, 5f, 0f), Vec3(0f, -1f, 0f), hulls, 20f)
        assertNotNull(rayHit)
        assertEquals(4f, rayHit!!.first, 0.05f)
        val push = DracoAndCsgDecoder.collideSphereWithHullsLocal(Vec3(0f, 1.3f, 0f), 0.6f, hulls)
        assertNotNull(push)
        assertEquals(0.3f, push!!.y, 0.05f)
    }

    @Test
    fun testRichTextParserAndSurfaceTextureTiling() {
        val annotated = parseRobloxRichText(
            "<b>Bold</b> <font color=\"#FF0000\">Red</font>",
            androidx.compose.ui.graphics.Color.White,
            16f
        )
        assertEquals("Bold Red", annotated.text)
        assertTrue(annotated.spanStyles.size >= 2)

        val xml = """
            <roblox version="4">
              <Item class="Workspace"><Properties><string name="Name">Workspace</string></Properties>
                <Item class="Part">
                  <Properties><string name="Name">TiledPart</string></Properties>
                  <Item class="Texture">
                    <Properties>
                      <string name="Name">BrickTex</string>
                      <Content name="Texture"><url>rbxassetid://555</url></Content>
                      <float name="StudsPerTileU">4.5</float>
                      <float name="StudsPerTileV">3.0</float>
                      <float name="OffsetStudsU">1.2</float>
                      <token name="Face">1</token>
                    </Properties>
                  </Item>
                </Item>
              </Item>
            </roblox>
        """.trimIndent()
        val place = RbxPlaceLoader.load("tex", "Tex Tile", ByteArrayInputStream(xml.toByteArray()))
        val part = place.workspace.findFirstChild("TiledPart")!!
        val texInfo = part.resolveEffectiveSurfaceTexInfo()
        assertNotNull(texInfo)
        assertEquals(4.5f, texInfo!!.studsPerTileU, 0.01f)
        assertEquals(3.0f, texInfo.studsPerTileV, 0.01f)
        assertEquals(1.2f, texInfo.offsetStudsU, 0.01f)
        assertEquals(1, texInfo.faceToken)
    }

    private fun int32ZigZag(v: Int): Int = (v shl 1) xor (v shr 31)
    private fun int64ZigZag(v: Long): Long = (v shl 1) xor (v shr 63)

    private fun writeTransformedInts(values: IntArray): ByteArray {
        val b = ByteArray(values.size * 4)
        for (idx in values.indices) {
            val v = values[idx]
            b[idx] = ((v ushr 24) and 0xFF).toByte()
            b[values.size + idx] = ((v ushr 16) and 0xFF).toByte()
            b[values.size * 2 + idx] = ((v ushr 8) and 0xFF).toByte()
            b[values.size * 3 + idx] = (v and 0xFF).toByte()
        }
        return b
    }

    private fun writeTransformedLongs(values: LongArray): ByteArray {
        val b = ByteArray(values.size * 8)
        for (idx in values.indices) {
            val v = values[idx]
            for (s in 0 until 8) {
                b[s * values.size + idx] = ((v ushr (56 - s * 8)) and 0xFFL).toByte()
            }
        }
        return b
    }

    private fun writeTransformedFloats(values: FloatArray): ByteArray {
        val ints = IntArray(values.size) { i ->
            val raw = java.lang.Float.floatToRawIntBits(values[i])
            (raw shl 1) or (raw ushr 31)
        }
        return writeTransformedInts(ints)
    }

    private fun writeChunk(out: ByteArrayOutputStream, name: String, payload: ByteArray) {
        out.write(name.toByteArray(StandardCharsets.US_ASCII))
        val b = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0)
        b.putInt(payload.size)
        b.putInt(0)
        out.write(b.array())
        out.write(payload)
    }
}
