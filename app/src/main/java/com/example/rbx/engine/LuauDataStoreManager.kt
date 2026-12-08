package com.example.rbx.engine

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Persistent DataStoreService & OrderedDataStore backing for Roblox scripts (`GetDataStore`, `GetOrderedDataStore`).
 * Persists locally as JSON and optionally mirrors reads/writes to a configurable cloud JSON endpoint when provided.
 */
class LuauDataStoreManager(
    private val storageDir: File? = null,
    @Volatile var remoteEndpointUrl: String? = null,
    @Volatile var openCloudApiKey: String = "",
    @Volatile var openCloudUniverseId: String = ""
) {

    data class OrderedEntry(val key: String, val value: Double)

    private val stores = HashMap<String, MutableMap<String, Any?>>()
    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .build()
    }

    private fun hasOpenCloud(): Boolean =
        openCloudApiKey.isNotBlank() && openCloudUniverseId.isNotBlank()

    private fun openCloudGet(storeName: String, key: String): Any? {
        if (!hasOpenCloud()) return null
        return runCatching {
            val encStore = java.net.URLEncoder.encode(storeName, "UTF-8")
            val encKey = java.net.URLEncoder.encode(key, "UTF-8")
            val url = "https://apis.roblox.com/datastores/v1/universes/${openCloudUniverseId.trim()}/standard-datastores/datastore/entries/entry?datastoreName=$encStore&entryKey=$encKey"
            val req = Request.Builder()
                .url(url)
                .header("x-api-key", openCloudApiKey.trim())
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val body = resp.body?.string().orEmpty().trim()
                if (body.isBlank() || body == "null") null else JsonReader(body).readValue()
            }
        }.getOrNull()
    }

    private fun openCloudSet(storeName: String, key: String, value: Any?) {
        if (!hasOpenCloud()) return
        val jsonText = encodeJsonValue(value)
        Thread {
            runCatching {
                val encStore = java.net.URLEncoder.encode(storeName, "UTF-8")
                val encKey = java.net.URLEncoder.encode(key, "UTF-8")
                val base = "https://apis.roblox.com/datastores/v1/universes/${openCloudUniverseId.trim()}/standard-datastores/datastore/entries/entry?datastoreName=$encStore&entryKey=$encKey"
                val reqBuilder = Request.Builder()
                    .url(base)
                    .header("x-api-key", openCloudApiKey.trim())
                val req = if (value == null) {
                    reqBuilder.delete().build()
                } else {
                    reqBuilder.post(jsonText.toRequestBody("application/json; charset=utf-8".toMediaType())).build()
                }
                httpClient.newCall(req).execute().close()
            }
        }.start()
    }

    private fun sanitizeName(name: String): String =
        name.replace(Regex("[^A-Za-z0-9_.-]"), "_").ifBlank { "default" }

    @Synchronized
    private fun loadStore(name: String): MutableMap<String, Any?> {
        stores[name]?.let { return it }
        val map = LinkedHashMap<String, Any?>()
        val file = storageDir?.let { File(it, "${sanitizeName(name)}.json") }
        if (file != null && file.exists()) {
            runCatching {
                val parsed = parseJsonObject(file.readText())
                for ((k, v) in parsed) {
                    map[k.toString()] = v
                }
            }
        } else {
            val remote = remoteEndpointUrl?.trimEnd('/')
            if (!remote.isNullOrBlank()) {
                runCatching {
                    val req = Request.Builder().url("$remote/${sanitizeName(name)}.json").get().build()
                    httpClient.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val body = resp.body?.string().orEmpty()
                            if (body.isNotBlank()) {
                                val parsed = parseJsonObject(body)
                                for ((k, v) in parsed) map[k.toString()] = v
                            }
                        }
                    }
                }
            }
        }
        stores[name] = map
        return map
    }

    @Synchronized
    private fun persistStore(name: String, map: Map<String, Any?>) {
        val jsonText = encodeJsonValue(map)
        storageDir?.let { dir ->
            runCatching {
                if (!dir.exists()) dir.mkdirs()
                File(dir, "${sanitizeName(name)}.json").writeText(jsonText)
            }
        }
        val remote = remoteEndpointUrl?.trimEnd('/')
        if (!remote.isNullOrBlank()) {
            val url = "$remote/${sanitizeName(name)}.json"
            Thread {
                runCatching {
                    val body = jsonText.toRequestBody("application/json; charset=utf-8".toMediaType())
                    val req = Request.Builder().url(url).put(body).build()
                    httpClient.newCall(req).execute().close()
                }
            }.start()
        }
    }

    @Synchronized
    fun getAsync(storeName: String, key: String): Any? {
        val map = loadStore(storeName)
        if (!map.containsKey(key) && hasOpenCloud()) {
            openCloudGet(storeName, key)?.let { cloudVal ->
                map[key] = deepCopyLuaValue(cloudVal)
            }
        }
        return deepCopyLuaValue(map[key])
    }

    @Synchronized
    fun setAsync(storeName: String, key: String, value: Any?) {
        val map = loadStore(storeName)
        if (value == null) {
            map.remove(key)
        } else {
            map[key] = deepCopyLuaValue(value)
        }
        persistStore(storeName, map)
        openCloudSet(storeName, key, value)
    }

    @Synchronized
    fun incrementAsync(storeName: String, key: String, delta: Double = 1.0): Double {
        val map = loadStore(storeName)
        val cur = (map[key] as? Number)?.toDouble() ?: 0.0
        val next = cur + delta
        map[key] = next
        persistStore(storeName, map)
        openCloudSet(storeName, key, next)
        return next
    }

    @Synchronized
    fun removeAsync(storeName: String, key: String): Any? {
        val map = loadStore(storeName)
        val prev = map.remove(key)
        persistStore(storeName, map)
        openCloudSet(storeName, key, null)
        return prev
    }

    @Synchronized
    fun getSortedAsync(
        storeName: String,
        ascending: Boolean,
        pageSize: Int = 50,
        minValue: Double? = null,
        maxValue: Double? = null
    ): List<List<OrderedEntry>> {
        val map = loadStore(storeName)
        val entries = ArrayList<OrderedEntry>()
        for ((k, raw) in map) {
            val num = (raw as? Number)?.toDouble() ?: continue
            if (minValue != null && num < minValue) continue
            if (maxValue != null && num > maxValue) continue
            entries.add(OrderedEntry(k, num))
        }
        entries.sortWith(
            if (ascending) compareBy<OrderedEntry> { it.value }.thenBy { it.key }
            else compareByDescending<OrderedEntry> { it.value }.thenBy { it.key }
        )
        val step = pageSize.coerceIn(1, 200)
        if (entries.isEmpty()) return listOf(emptyList())
        return entries.chunked(step)
    }

    fun deepCopyLuaValuePublic(v: Any?): Any? = deepCopyLuaValue(v)

    private fun deepCopyLuaValue(v: Any?): Any? = when (v) {
        is Map<*, *> -> {
            val out = LinkedHashMap<Any?, Any?>()
            for ((k, item) in v) out[k] = deepCopyLuaValue(item)
            out
        }
        is Number -> v.toDouble()
        is Boolean, is String, null -> v
        else -> v.toString()
    }

    private fun encodeJsonValue(v: Any?): String = when (v) {
        null -> "null"
        is Boolean -> v.toString()
        is Number -> {
            val d = v.toDouble()
            if (d.isNaN() || d.isInfinite()) "0" else d.toString()
        }
        is String -> buildString {
            append('"')
            for (ch in v) {
                when (ch) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\b' -> append("\\b")
                    '\u000C' -> append("\\f")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> if (ch.code < 32) {
                        append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        append(ch)
                    }
                }
            }
            append('"')
        }
        is Map<*, *> -> buildString {
            append('{')
            var first = true
            for ((k, item) in v) {
                if (k == null) continue
                if (!first) append(',')
                first = false
                append(encodeJsonValue(k.toString()))
                append(':')
                append(encodeJsonValue(item))
            }
            append('}')
        }
        else -> encodeJsonValue(v.toString())
    }

    private fun parseJsonObject(text: String): Map<Any?, Any?> {
        val parser = JsonReader(text)
        val v = parser.readValue()
        @Suppress("UNCHECKED_CAST")
        return (v as? Map<Any?, Any?>) ?: emptyMap()
    }

    private class JsonReader(private val s: String) {
        private var i = 0

        private fun skipWs() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        fun readValue(): Any? {
            skipWs()
            if (i >= s.length) return null
            return when (s[i]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()
                't' -> { i += 4; true }
                'f' -> { i += 5; false }
                'n' -> { i += 4; null }
                else -> readNumber()
            }
        }

        private fun readObject(): Map<Any?, Any?> {
            val map = LinkedHashMap<Any?, Any?>()
            i++ // '{'
            skipWs()
            if (i < s.length && s[i] == '}') { i++; return map }
            while (i < s.length) {
                skipWs()
                val rawKey = readString()
                skipWs()
                if (i < s.length && s[i] == ':') i++
                val value = readValue()
                val parsedKey: Any = rawKey.toDoubleOrNull()?.takeIf { rawKey.matches(Regex("-?\\d+(\\.0)?")) } ?: rawKey
                map[parsedKey] = value
                skipWs()
                if (i < s.length && s[i] == ',') {
                    i++
                } else {
                    if (i < s.length && s[i] == '}') i++
                    break
                }
            }
            return map
        }

        private fun readArray(): Map<Any?, Any?> {
            val map = LinkedHashMap<Any?, Any?>()
            i++ // '['
            skipWs()
            if (i < s.length && s[i] == ']') { i++; return map }
            var idx = 1
            while (i < s.length) {
                map[idx.toDouble()] = readValue()
                idx++
                skipWs()
                if (i < s.length && s[i] == ',') {
                    i++
                } else {
                    if (i < s.length && s[i] == ']') i++
                    break
                }
            }
            return map
        }

        private fun readString(): String {
            if (i < s.length && s[i] == '"') i++
            val sb = StringBuilder()
            while (i < s.length) {
                val ch = s[i++]
                if (ch == '"') break
                if (ch == '\\' && i < s.length) {
                    val esc = s[i++]
                    when (esc) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> if (i + 4 <= s.length) {
                            sb.append(s.substring(i, i + 4).toInt(16).toChar())
                            i += 4
                        }
                        else -> sb.append(esc)
                    }
                } else {
                    sb.append(ch)
                }
            }
            return sb.toString()
        }

        private fun readNumber(): Double {
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] in "-+.eE")) i++
            return s.substring(start, i).toDoubleOrNull() ?: 0.0
        }
    }
}
