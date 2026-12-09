package com.example.rbx.model

import android.content.Context
import java.io.File
import java.util.concurrent.ConcurrentHashMap

data class PropertyDescriptor(
    val name: String,
    val valueType: String,
    val defaultValue: Any?
)

data class ClassDescriptor(
    val name: String,
    val superclass: String,
    val ownProperties: Map<String, PropertyDescriptor>,
    val allProperties: Map<String, PropertyDescriptor>,
    val ancestors: Set<String>
) {
    fun isA(targetClass: String): Boolean =
        name.equals(targetClass, ignoreCase = true) ||
            ancestors.any { it.equals(targetClass, ignoreCase = true) }
}

/**
 * Loads and indexes the bundled Roblox API dump (roblox_api_dump.json) into ClassDescriptor and
 * PropertyDescriptor tables so IsA(), property defaults, and dynamic class/property extensions
 * run from schema data without adding per-instance Kotlin fields or depending on android.jar JSON stubs.
 */
object RbxApiSchema {

    private val classes = ConcurrentHashMap<String, ClassDescriptor>()
    private val enums = ConcurrentHashMap<String, Map<String, Int>>()

    @Volatile
    var isInitialized: Boolean = false
        private set

    init {
        ensureLoaded(null)
    }

    fun ensureLoaded(context: Context? = null) {
        if (isInitialized && classes.isNotEmpty()) return
        synchronized(this) {
            if (isInitialized && classes.isNotEmpty()) return
            val jsonText = loadDumpJson(context)
            if (jsonText != null) {
                parseDumpJson(jsonText)
                isInitialized = true
            }
        }
    }

    private fun loadDumpJson(context: Context?): String? {
        if (context != null) {
            runCatching {
                context.assets.open("roblox_api_dump.json").bufferedReader().use { return it.readText() }
            }
        }
        runCatching {
            RbxApiSchema::class.java.classLoader
                ?.getResourceAsStream("assets/roblox_api_dump.json")
                ?.bufferedReader()
                ?.use { return it.readText() }
        }
        val candidates = listOf(
            File("src/main/assets/roblox_api_dump.json"),
            File("app/src/main/assets/roblox_api_dump.json")
        )
        for (f in candidates) {
            if (f.exists() && f.isFile) {
                return f.readText()
            }
        }
        return null
    }

    @Synchronized
    fun loadFromJsonString(jsonText: String) {
        parseDumpJson(jsonText)
        isInitialized = true
    }

    @Synchronized
    fun registerDynamicClass(name: String, superclass: String, ownProps: List<PropertyDescriptor>) {
        ensureLoaded(null)
        val ownMap = LinkedHashMap<String, PropertyDescriptor>(ownProps.size)
        for (p in ownProps) ownMap[p.name] = p
        val superDesc = classes[superclass]
        val merged = LinkedHashMap<String, PropertyDescriptor>()
        if (superDesc != null) merged.putAll(superDesc.allProperties)
        merged.putAll(ownMap)
        val anc = LinkedHashSet<String>()
        anc.add(name)
        if (superDesc != null) anc.addAll(superDesc.ancestors)
        else if (superclass.isNotEmpty()) anc.add(superclass)
        classes[name] = ClassDescriptor(name, superclass, ownMap, merged, anc)
    }

    fun getClassDescriptor(className: String): ClassDescriptor? {
        ensureLoaded(null)
        return classes[className]
    }

    fun getPropertyDescriptor(className: String, propName: String): PropertyDescriptor? {
        ensureLoaded(null)
        return classes[className]?.allProperties?.get(propName)
    }

    fun defaultPropertyValue(className: String, propName: String): Any? {
        ensureLoaded(null)
        return classes[className]?.allProperties?.get(propName)?.defaultValue
    }

    fun isA(className: String, targetClass: String): Boolean {
        if (className.equals(targetClass, ignoreCase = true) || targetClass == "Instance") return true
        ensureLoaded(null)
        val desc = classes[className]
        if (desc != null) return desc.isA(targetClass)
        return false
    }

    fun getEnumMap(enumName: String): Map<String, Int>? {
        ensureLoaded(null)
        return enums[enumName]
    }

    fun classCount(): Int {
        ensureLoaded(null)
        return classes.size
    }

    @Suppress("UNCHECKED_CAST")
    private fun parseDumpJson(jsonText: String) {
        val root = MiniJsonParser(jsonText).parseValue() as? Map<String, Any?> ?: return

        enums.clear()
        val enumsObj = root["enums"] as? Map<String, Any?>
        if (enumsObj != null) {
            for ((enumName, itemsRaw) in enumsObj) {
                val itemsMap = itemsRaw as? Map<String, Any?> ?: continue
                val map = LinkedHashMap<String, Int>(itemsMap.size)
                for ((item, numVal) in itemsMap) {
                    map[item] = (numVal as? Number)?.toInt() ?: 0
                }
                enums[enumName] = map
            }
        }

        val rawClasses = LinkedHashMap<String, Triple<String, String, Map<String, PropertyDescriptor>>>()
        val clsArr = root["classes"] as? List<Any?> ?: emptyList()
        for (entry in clsArr) {
            val cObj = entry as? Map<String, Any?> ?: continue
            val cName = (cObj["name"] as? String)?.ifBlank { null } ?: continue
            val superName = (cObj["superclass"] as? String) ?: ""
            val propsArr = cObj["properties"] as? List<Any?> ?: emptyList()
            val ownProps = LinkedHashMap<String, PropertyDescriptor>(propsArr.size)
            for (pEntry in propsArr) {
                val pObj = pEntry as? Map<String, Any?> ?: continue
                val pName = (pObj["name"] as? String)?.ifBlank { null } ?: continue
                val pType = (pObj["type"] as? String) ?: "string"
                val rawDef = pObj["default"]
                val typedDef = convertDefault(pType, rawDef)
                ownProps[pName] = PropertyDescriptor(pName, pType, typedDef)
            }
            rawClasses[cName] = Triple(cName, superName, ownProps)
        }

        classes.clear()
        fun resolveClass(name: String, visiting: MutableSet<String>): ClassDescriptor? {
            classes[name]?.let { return it }
            val raw = rawClasses[name] ?: return null
            if (!visiting.add(name)) return null
            val superName = raw.second
            val superDesc = if (superName.isNotEmpty()) resolveClass(superName, visiting) else null
            val merged = LinkedHashMap<String, PropertyDescriptor>()
            if (superDesc != null) merged.putAll(superDesc.allProperties)
            merged.putAll(raw.third)
            val anc = LinkedHashSet<String>()
            anc.add(name)
            if (superDesc != null) anc.addAll(superDesc.ancestors)
            else if (superName.isNotEmpty()) anc.add(superName)
            val desc = ClassDescriptor(name, superName, raw.third, merged, anc)
            classes[name] = desc
            visiting.remove(name)
            return desc
        }

        val visit = HashSet<String>()
        for (cName in rawClasses.keys) {
            visit.clear()
            resolveClass(cName, visit)
        }
    }

    private fun convertDefault(type: String, raw: Any?): Any? {
        if (raw == null) return null
        return when (type) {
            "bool" -> raw as? Boolean ?: raw.toString().toBoolean()
            "int", "float", "double" -> (raw as? Number)?.toDouble() ?: raw.toString().toDoubleOrNull() ?: 0.0
            "string", "Content" -> raw.toString()
            "CFrame" -> CFrame.IDENTITY
            "Vector3" -> if (raw is List<*> && raw.size >= 3) {
                Vec3(
                    (raw[0] as? Number)?.toFloat() ?: 0f,
                    (raw[1] as? Number)?.toFloat() ?: 0f,
                    (raw[2] as? Number)?.toFloat() ?: 0f
                )
            } else Vec3.ZERO
            "Color3" -> if (raw is List<*> && raw.size >= 3) {
                Color3(
                    (raw[0] as? Number)?.toFloat() ?: 1f,
                    (raw[1] as? Number)?.toFloat() ?: 1f,
                    (raw[2] as? Number)?.toFloat() ?: 1f
                )
            } else Color3.WHITE
            "NormalId" -> NormalId.fromAny(raw.toString())
            "Material" -> RbxMaterial.fromName(raw.toString())
            "PartType" -> PartShape.fromString(raw.toString())
            "Object" -> null
            else -> raw.toString()
        }
    }

    private class MiniJsonParser(private val s: String) {
        private var pos = 0
        private val len = s.length

        private fun skipWs() {
            while (pos < len) {
                val c = s[pos]
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') pos++ else break
            }
        }

        fun parseValue(): Any? {
            skipWs()
            if (pos >= len) return null
            return when (s[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> { pos += 4; true }
                'f' -> { pos += 5; false }
                'n' -> { pos += 4; null }
                else -> parseNumber()
            }
        }

        private fun parseObject(): Map<String, Any?> {
            pos++ // skip '{'
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (pos < len && s[pos] == '}') { pos++; return map }
            while (pos < len) {
                skipWs()
                val key = parseString()
                skipWs()
                if (pos < len && s[pos] == ':') pos++
                val value = parseValue()
                map[key] = value
                skipWs()
                if (pos < len && s[pos] == ',') {
                    pos++
                } else {
                    if (pos < len && s[pos] == '}') pos++
                    break
                }
            }
            return map
        }

        private fun parseArray(): List<Any?> {
            pos++ // skip '['
            val list = ArrayList<Any?>()
            skipWs()
            if (pos < len && s[pos] == ']') { pos++; return list }
            while (pos < len) {
                list.add(parseValue())
                skipWs()
                if (pos < len && s[pos] == ',') {
                    pos++
                } else {
                    if (pos < len && s[pos] == ']') pos++
                    break
                }
            }
            return list
        }

        private fun parseString(): String {
            pos++ // skip opening '"'
            val start = pos
            var hasEscape = false
            while (pos < len) {
                val c = s[pos]
                if (c == '"') {
                    val end = pos
                    pos++
                    return if (!hasEscape) s.substring(start, end) else unescape(start, end)
                }
                if (c == '\\') {
                    hasEscape = true
                    pos += 2
                } else {
                    pos++
                }
            }
            return s.substring(start, pos)
        }

        private fun unescape(start: Int, end: Int): String {
            val sb = StringBuilder(end - start)
            var i = start
            while (i < end) {
                val c = s[i]
                if (c == '\\' && i + 1 < end) {
                    when (val nxt = s[i + 1]) {
                        '"', '\\', '/' -> { sb.append(nxt); i += 2 }
                        'b' -> { sb.append('\b'); i += 2 }
                        'f' -> { sb.append('\u000C'); i += 2 }
                        'n' -> { sb.append('\n'); i += 2 }
                        'r' -> { sb.append('\r'); i += 2 }
                        't' -> { sb.append('\t'); i += 2 }
                        'u' -> {
                            if (i + 6 <= end) {
                                val code = s.substring(i + 2, i + 6).toIntOrNull(16) ?: 0
                                sb.append(code.toChar())
                                i += 6
                            } else {
                                sb.append(c); i++
                            }
                        }
                        else -> { sb.append(nxt); i += 2 }
                    }
                } else {
                    sb.append(c)
                    i++
                }
            }
            return sb.toString()
        }

        private fun parseNumber(): Number {
            val start = pos
            if (pos < len && s[pos] == '-') pos++
            var isFloat = false
            while (pos < len) {
                val c = s[pos]
                if (c in '0'..'9') {
                    pos++
                } else if (c == '.' || c == 'e' || c == 'E' || c == '+' || c == '-') {
                    isFloat = true
                    pos++
                } else {
                    break
                }
            }
            val token = s.substring(start, pos)
            return if (isFloat) token.toDoubleOrNull() ?: 0.0
            else token.toLongOrNull() ?: token.toDoubleOrNull() ?: 0.0
        }
    }
}
