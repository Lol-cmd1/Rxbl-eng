package com.example.rbx.engine

/**
 * Inspects Roblox compiled Luau bytecode blobs found inside binary `.rbxl` Script/LocalScript/ModuleScript objects.
 * Reads the header version, string table, and prototype count cleanly for diagnostics without crashing.
 */
object LuauBytecodeInspector {

    data class BytecodeSummary(
        val version: Int,
        val typesVersion: Int,
        val stringCount: Int,
        val sampleStrings: List<String>
    )

    fun inspect(bytes: ByteArray): BytecodeSummary? {
        if (bytes.size < 4) return null
        val version = bytes[0].toInt() and 0xFF
        if (version == 0 || version > 12) return null

        var offset = 1
        val typesVersion = if (version >= 4 && offset < bytes.size) {
            bytes[offset++].toInt() and 0xFF
        } else 0

        fun readVarInt(): Int {
            var res = 0
            var shift = 0
            while (offset < bytes.size) {
                val b = bytes[offset++].toInt() and 0xFF
                res = res or ((b and 0x7F) shl shift)
                if ((b and 0x80) == 0) break
                shift += 7
                if (shift > 28) break
            }
            return res
        }

        val strCount = readVarInt().coerceIn(0, 4096)
        val strings = ArrayList<String>(strCount.coerceAtMost(32))
        for (i in 0 until strCount) {
            val len = readVarInt()
            if (len < 0 || offset + len > bytes.size) break
            if (len > 0 && strings.size < 24) {
                val s = String(bytes, offset, len, Charsets.UTF_8)
                if (s.all { it.code in 32..126 }) {
                    strings.add(s)
                }
            }
            offset += len
        }

        return BytecodeSummary(
            version = version,
            typesVersion = typesVersion,
            stringCount = strCount,
            sampleStrings = strings
        )
    }
}
