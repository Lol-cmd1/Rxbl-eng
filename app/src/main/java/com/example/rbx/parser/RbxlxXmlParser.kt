package com.example.rbx.parser

import com.example.rbx.model.CFrame
import com.example.rbx.model.Color3
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxRay
import com.example.rbx.model.RbxRect
import com.example.rbx.model.UDim
import com.example.rbx.model.UDim2
import com.example.rbx.model.Vec2
import com.example.rbx.model.Vec3
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayOutputStream
import java.io.InputStream
import javax.xml.parsers.SAXParserFactory

/**
 * Full XML parser for Roblox .rbxlx place files using SAXParserFactory (works on Android & JVM).
 * Supports <Content><url>, <BinaryString>, <SharedString>, <UDim2>, <UDim>, <Vector2>, <Ref>, CFrame, Vector3, Color3.
 */
object RbxlxXmlParser {

    data class ParseResult(
        val root: RbxInstance,
        val warnings: List<String>
    )

    fun parse(input: InputStream): ParseResult {
        val root = RbxInstance("RBX_ROOT", "DataModel", "Game")
        val stack = ArrayDeque<RbxInstance>()
        stack.addLast(root)
        val warnings = mutableListOf<String>()
        val sharedStringTable = HashMap<String, ByteArray>()
        val instancesByRef = HashMap<String, RbxInstance>()
        val pendingRefs = mutableListOf<Triple<RbxInstance, String, String>>()

        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = false
        val saxParser = factory.newSAXParser()

        val handler = object : DefaultHandler() {
            private var inProperties = false
            private var inSharedStrings = false
            private var sharedKey: String? = null
            private var currentPropTag: String? = null
            private var currentPropName: String? = null
            private var subTag: String? = null
            private var nestedAxis: String? = null
            private val textBuf = StringBuilder()

            private var vecX = 0f; private var vecY = 0f; private var vecZ = 0f
            private var rayDX = 0f; private var rayDY = 0f; private var rayDZ = -1f
            private var rectMinX = 0f; private var rectMinY = 0f; private var rectMaxX = 0f; private var rectMaxY = 0f
            private var udimXS = 0f; private var udimXO = 0; private var udimYS = 0f; private var udimYO = 0
            private var udimS = 0f; private var udimO = 0
            private var cfX = 0f; private var cfY = 0f; private var cfZ = 0f
            private var r00 = 1f; private var r01 = 0f; private var r02 = 0f
            private var r10 = 0f; private var r11 = 1f; private var r12 = 0f
            private var r20 = 0f; private var r21 = 0f; private var r22 = 1f
            private var optCfHasValue = false
            private var colR = 0.64f; private var colG = 0.64f; private var colB = 0.64f
            private var contentUrl = ""
            private var fontFamily = ""
            private var fontWeight = 400
            private var fontStyle = 0
            private var fontCachedFaceId = ""
            private var autoRef = 1

            override fun startElement(uri: String?, localName: String?, qName: String, attributes: Attributes) {
                textBuf.setLength(0)
                when {
                    qName == "SharedStrings" -> {
                        inSharedStrings = true
                    }
                    inSharedStrings && qName == "SharedString" -> {
                        sharedKey = attributes.getValue("md5")
                    }
                    qName == "Item" -> {
                        val cls = attributes.getValue("class") ?: "Instance"
                        val ref = attributes.getValue("referent") ?: "XML_${autoRef++}"
                        val inst = RbxInstance(ref, cls, cls)
                        instancesByRef[ref] = inst
                        stack.last().addChild(inst)
                        stack.addLast(inst)
                    }
                    qName == "Properties" -> {
                        inProperties = true
                    }
                    inProperties && currentPropTag == null -> {
                        currentPropTag = qName
                        currentPropName = attributes.getValue("name") ?: qName
                        contentUrl = ""
                        nestedAxis = null
                        when (qName) {
                            "CoordinateFrame", "OptionalCoordinateFrame" -> {
                                cfX = 0f; cfY = 0f; cfZ = 0f
                                r00 = 1f; r01 = 0f; r02 = 0f
                                r10 = 0f; r11 = 1f; r12 = 0f
                                r20 = 0f; r21 = 0f; r22 = 1f
                                optCfHasValue = (qName == "CoordinateFrame")
                            }
                            "Vector3", "Vector2", "Vector2int16" -> {
                                vecX = 0f; vecY = 0f; vecZ = 0f
                            }
                            "Ray" -> {
                                vecX = 0f; vecY = 0f; vecZ = 0f
                                rayDX = 0f; rayDY = 0f; rayDZ = -1f
                            }
                            "Rect2D" -> {
                                rectMinX = 0f; rectMinY = 0f; rectMaxX = 0f; rectMaxY = 0f
                            }
                            "UDim2" -> {
                                udimXS = 0f; udimXO = 0; udimYS = 0f; udimYO = 0
                            }
                            "UDim" -> {
                                udimS = 0f; udimO = 0
                            }
                            "Color3", "Color3uint8" -> {
                                colR = 0.64f; colG = 0.64f; colB = 0.64f
                            }
                            "PhysicalProperties" -> {
                                vecX = 0.35f // friction
                                vecY = 0.25f // elasticity
                                vecZ = 1.0f  // density
                            }
                            "Font" -> {
                                fontFamily = ""
                                fontWeight = 400
                                fontStyle = 0
                                fontCachedFaceId = ""
                            }
                        }
                    }
                    inProperties && currentPropTag == "UDim2" && (qName == "X" || qName == "Y") -> {
                        nestedAxis = qName
                    }
                    inProperties && currentPropTag == "Ray" && (qName == "origin" || qName == "direction") -> {
                        nestedAxis = qName
                    }
                    inProperties && currentPropTag == "Rect2D" && (qName == "min" || qName == "max") -> {
                        nestedAxis = qName
                    }
                    inProperties && currentPropTag == "OptionalCoordinateFrame" && qName == "CFrame" -> {
                        optCfHasValue = true
                        nestedAxis = qName
                    }
                    inProperties && currentPropTag == "Font" -> {
                        if (qName == "Family" || qName == "CachedFaceId" || qName == "Weight" || qName == "Style") {
                            nestedAxis = qName
                        }
                        subTag = qName
                    }
                    inProperties && currentPropTag != null -> {
                        if (currentPropTag == "OptionalCoordinateFrame" && qName in setOf("X", "Y", "Z", "R00")) {
                            optCfHasValue = true
                        }
                        subTag = qName
                    }
                }
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if ((inProperties && currentPropTag != null) || (inSharedStrings && sharedKey != null)) {
                    textBuf.append(ch, start, length)
                }
            }

            override fun endElement(uri: String?, localName: String?, qName: String) {
                val text = textBuf.toString()
                textBuf.setLength(0)

                when {
                    qName == "SharedStrings" -> {
                        inSharedStrings = false
                    }
                    inSharedStrings && qName == "SharedString" -> {
                        val key = sharedKey
                        if (!key.isNullOrBlank()) {
                            sharedStringTable[key] = decodeBase64(text)
                        }
                        sharedKey = null
                    }
                    qName == "Item" -> {
                        if (stack.size > 1) {
                            stack.removeLast().finalizeProperties()
                        }
                    }
                    qName == "Properties" -> {
                        inProperties = false
                        currentPropTag = null
                        currentPropName = null
                        subTag = null
                        nestedAxis = null
                    }
                    inProperties && currentPropTag == "UDim2" && (qName == "X" || qName == "Y") -> {
                        nestedAxis = null
                    }
                    inProperties && currentPropTag == "Ray" && (qName == "origin" || qName == "direction") -> {
                        nestedAxis = null
                    }
                    inProperties && currentPropTag == "Rect2D" && (qName == "min" || qName == "max") -> {
                        nestedAxis = null
                    }
                    inProperties && currentPropTag == "OptionalCoordinateFrame" && qName == "CFrame" -> {
                        nestedAxis = null
                    }
                    inProperties && subTag == qName -> {
                        when (currentPropTag) {
                            "Vector3" -> when (qName) {
                                "X" -> vecX = text.trim().toFloatOrNull() ?: vecX
                                "Y" -> vecY = text.trim().toFloatOrNull() ?: vecY
                                "Z" -> vecZ = text.trim().toFloatOrNull() ?: vecZ
                            }
                            "Vector2", "Vector2int16" -> when (qName) {
                                "X" -> vecX = text.trim().toFloatOrNull() ?: vecX
                                "Y" -> vecY = text.trim().toFloatOrNull() ?: vecY
                            }
                            "Ray" -> {
                                val v = text.trim().toFloatOrNull() ?: 0f
                                if (nestedAxis == "direction") {
                                    when (qName) {
                                        "X" -> rayDX = v
                                        "Y" -> rayDY = v
                                        "Z" -> rayDZ = v
                                    }
                                } else {
                                    when (qName) {
                                        "X" -> vecX = v
                                        "Y" -> vecY = v
                                        "Z" -> vecZ = v
                                    }
                                }
                            }
                            "Rect2D" -> {
                                val v = text.trim().toFloatOrNull() ?: 0f
                                if (nestedAxis == "max") {
                                    when (qName) {
                                        "X" -> rectMaxX = v
                                        "Y" -> rectMaxY = v
                                    }
                                } else {
                                    when (qName) {
                                        "X" -> rectMinX = v
                                        "Y" -> rectMinY = v
                                    }
                                }
                            }
                            "UDim" -> when (qName) {
                                "S" -> udimS = text.trim().toFloatOrNull() ?: udimS
                                "O" -> udimO = text.trim().toIntOrNull() ?: udimO
                            }
                            "UDim2" -> when (qName) {
                                "XS" -> udimXS = text.trim().toFloatOrNull() ?: udimXS
                                "XO" -> udimXO = text.trim().toIntOrNull() ?: udimXO
                                "YS" -> udimYS = text.trim().toFloatOrNull() ?: udimYS
                                "YO" -> udimYO = text.trim().toIntOrNull() ?: udimYO
                                "S" -> {
                                    val v = text.trim().toFloatOrNull() ?: 0f
                                    if (nestedAxis == "Y") udimYS = v else udimXS = v
                                }
                                "O" -> {
                                    val v = text.trim().toIntOrNull() ?: 0
                                    if (nestedAxis == "Y") udimYO = v else udimXO = v
                                }
                            }
                            "CoordinateFrame", "OptionalCoordinateFrame" -> when (qName) {
                                "X" -> cfX = text.trim().toFloatOrNull() ?: cfX
                                "Y" -> cfY = text.trim().toFloatOrNull() ?: cfY
                                "Z" -> cfZ = text.trim().toFloatOrNull() ?: cfZ
                                "R00" -> r00 = text.trim().toFloatOrNull() ?: r00
                                "R01" -> r01 = text.trim().toFloatOrNull() ?: r01
                                "R02" -> r02 = text.trim().toFloatOrNull() ?: r02
                                "R10" -> r10 = text.trim().toFloatOrNull() ?: r10
                                "R11" -> r11 = text.trim().toFloatOrNull() ?: r11
                                "R12" -> r12 = text.trim().toFloatOrNull() ?: r12
                                "R20" -> r20 = text.trim().toFloatOrNull() ?: r20
                                "R21" -> r21 = text.trim().toFloatOrNull() ?: r21
                                "R22" -> r22 = text.trim().toFloatOrNull() ?: r22
                            }
                            "Color3" -> when (qName) {
                                "R" -> colR = text.trim().toFloatOrNull() ?: colR
                                "G" -> colG = text.trim().toFloatOrNull() ?: colG
                                "B" -> colB = text.trim().toFloatOrNull() ?: colB
                            }
                            "Content" -> if (qName == "url" || qName == "uri") {
                                contentUrl = text.trim()
                            }
                            "PhysicalProperties" -> when (qName) {
                                "Friction" -> vecX = text.trim().toFloatOrNull() ?: vecX
                                "Elasticity" -> vecY = text.trim().toFloatOrNull() ?: vecY
                                "Density" -> vecZ = text.trim().toFloatOrNull() ?: vecZ
                            }
                            "Font" -> {
                                val t = text.trim()
                                when {
                                    (qName == "url" || qName == "uri" || qName == "Family") && t.isNotEmpty() -> {
                                        if (nestedAxis == "CachedFaceId") fontCachedFaceId = t else fontFamily = t
                                    }
                                    qName == "CachedFaceId" && t.isNotEmpty() -> fontCachedFaceId = t
                                    qName == "Weight" -> fontWeight = t.toIntOrNull() ?: fontWeight
                                    qName == "Style" -> fontStyle = when {
                                        t.equals("Italic", ignoreCase = true) -> 1
                                        t.toIntOrNull() != null -> t.toInt()
                                        else -> 0
                                    }
                                }
                            }
                        }
                        if (currentPropTag == "Font" && qName == nestedAxis) {
                            nestedAxis = null
                        }
                        subTag = null
                    }
                    inProperties && currentPropTag == qName -> {
                        val inst = stack.last()
                        val propName = currentPropName ?: ""
                        when (qName) {
                            "Vector3" -> inst.properties[propName] = Vec3(vecX, vecY, vecZ)
                            "Vector2", "Vector2int16" -> inst.properties[propName] = Vec2(vecX, vecY)
                            "Ray" -> inst.properties[propName] = RbxRay(Vec3(vecX, vecY, vecZ), Vec3(rayDX, rayDY, rayDZ))
                            "Rect2D" -> inst.properties[propName] = RbxRect(Vec2(rectMinX, rectMinY), Vec2(rectMaxX, rectMaxY))
                            "UDim" -> inst.properties[propName] = UDim(udimS, udimO)
                            "UDim2" -> inst.properties[propName] = UDim2(udimXS, udimXO, udimYS, udimYO)
                            "CoordinateFrame" -> inst.properties[propName] = CFrame(
                                Vec3(cfX, cfY, cfZ),
                                r00, r01, r02, r10, r11, r12, r20, r21, r22
                            )
                            "OptionalCoordinateFrame" -> if (optCfHasValue) {
                                inst.properties[propName] = CFrame(
                                    Vec3(cfX, cfY, cfZ),
                                    r00, r01, r02, r10, r11, r12, r20, r21, r22
                                )
                            }
                            "Color3" -> inst.properties[propName] = Color3(colR, colG, colB)
                            "Color3uint8" -> {
                                val packed = text.trim().toLongOrNull()
                                if (packed != null) {
                                    val r = ((packed shr 16) and 0xFF).toInt()
                                    val g = ((packed shr 8) and 0xFF).toInt()
                                    val b = (packed and 0xFF).toInt()
                                    inst.properties[propName] = Color3.fromRgb(r, g, b)
                                }
                            }
                            "Content" -> {
                                val finalUrl = contentUrl.ifBlank { text.trim() }
                                if (finalUrl.isNotBlank() && !finalUrl.equals("null", ignoreCase = true)) {
                                    inst.properties[propName] = finalUrl
                                }
                            }
                            "Ref" -> {
                                val refKey = text.trim()
                                if (refKey.isNotEmpty() && !refKey.equals("null", ignoreCase = true)) {
                                    pendingRefs.add(Triple(inst, propName, refKey))
                                }
                            }
                            "BinaryString" -> {
                                inst.properties[propName] = decodeBase64(text)
                            }
                            "SharedString" -> {
                                val md5Key = text.trim()
                                sharedStringTable[md5Key]?.let { inst.properties[propName] = it }
                            }
                            "string", "ProtectedString" -> {
                                inst.properties[propName] = text
                            }
                            "bool" -> {
                                val t = text.trim()
                                if (t.isNotEmpty()) inst.properties[propName] = t.equals("true", ignoreCase = true)
                            }
                            "int", "token", "BrickColor" -> {
                                text.trim().toIntOrNull()?.let { inst.properties[propName] = it }
                            }
                            "int64" -> {
                                text.trim().toLongOrNull()?.let { inst.properties[propName] = it }
                            }
                            "float" -> {
                                text.trim().toFloatOrNull()?.let { inst.properties[propName] = it }
                            }
                            "double" -> {
                                text.trim().toDoubleOrNull()?.let { inst.properties[propName] = it }
                            }
                            "NumberSequence" -> {
                                val tokens = text.trim().split(Regex("\\s+")).mapNotNull { it.toFloatOrNull() }
                                val kps = mutableListOf<com.example.rbx.model.NumberSequenceKeypoint>()
                                var idx = 0
                                while (idx + 2 < tokens.size) {
                                    kps.add(com.example.rbx.model.NumberSequenceKeypoint(tokens[idx], tokens[idx + 1], tokens[idx + 2]))
                                    idx += 3
                                }
                                if (kps.isNotEmpty()) {
                                    inst.properties[propName] = com.example.rbx.model.NumberSequence(kps)
                                } else if (tokens.size >= 2) {
                                    inst.properties[propName] = com.example.rbx.model.NumberSequence(
                                        listOf(com.example.rbx.model.NumberSequenceKeypoint(tokens[0], tokens[1], 0f))
                                    )
                                } else if (tokens.size == 1) {
                                    inst.properties[propName] = tokens[0]
                                }
                            }
                            "ColorSequence" -> {
                                val tokens = text.trim().split(Regex("\\s+")).mapNotNull { it.toFloatOrNull() }
                                val kps = mutableListOf<com.example.rbx.model.ColorSequenceKeypoint>()
                                var idx = 0
                                while (idx + 4 < tokens.size) {
                                    kps.add(
                                        com.example.rbx.model.ColorSequenceKeypoint(
                                            tokens[idx],
                                            Color3(tokens[idx + 1], tokens[idx + 2], tokens[idx + 3])
                                        )
                                    )
                                    idx += 5
                                }
                                if (kps.isNotEmpty()) {
                                    inst.properties[propName] = com.example.rbx.model.ColorSequence(kps)
                                } else if (tokens.size >= 4) {
                                    inst.properties[propName] = com.example.rbx.model.ColorSequence.single(
                                        Color3(tokens[1], tokens[2], tokens[3])
                                    )
                                }
                            }
                            "NumberRange" -> {
                                val tokens = text.trim().split(Regex("\\s+")).mapNotNull { it.toFloatOrNull() }
                                if (tokens.size >= 2) {
                                    inst.properties[propName] = com.example.rbx.model.NumberRange(tokens[0], tokens[1])
                                } else if (tokens.size == 1) {
                                    inst.properties[propName] = com.example.rbx.model.NumberRange(tokens[0], tokens[0])
                                }
                            }
                            "PhysicalProperties" -> {
                                inst.properties["Friction"] = vecX
                                inst.properties["Elasticity"] = vecY
                                inst.properties["Density"] = vecZ
                            }
                            "Font" -> {
                                inst.properties[propName] = mapOf(
                                    "Family" to fontFamily,
                                    "Weight" to fontWeight,
                                    "Style" to fontStyle,
                                    "CachedFaceId" to fontCachedFaceId
                                )
                            }
                        }
                        currentPropTag = null
                        currentPropName = null
                        subTag = null
                        nestedAxis = null
                    }
                }
            }
        }

        saxParser.parse(input, handler)
        while (stack.size > 1) {
            stack.removeLast().finalizeProperties()
        }
        for ((inst, propName, refKey) in pendingRefs) {
            instancesByRef[refKey]?.let { target ->
                inst.properties[propName] = target
                inst.finalizeProperties()
            }
        }
        return ParseResult(root, warnings)
    }

    private fun decodeBase64(input: String): ByteArray {
        val out = ByteArrayOutputStream()
        var buffer = 0
        var bits = 0
        for (ch in input) {
            val v = when (ch) {
                in 'A'..'Z' -> ch - 'A'
                in 'a'..'z' -> ch - 'a' + 26
                in '0'..'9' -> ch - '0' + 52
                '+' -> 62
                '/' -> 63
                else -> continue
            }
            buffer = (buffer shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((buffer ushr bits) and 0xFF)
            }
        }
        return out.toByteArray()
    }
}
