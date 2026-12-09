package com.example.rbx.engine

import com.example.rbx.model.Vec3
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor
import kotlin.math.pow

/**
 * Host bridge allowing [LuauBytecodeVm] to interoperate seamlessly with [LuauRuntime]
 * environments, tables, metatables, Roblox Instances, and AST closures.
 */
interface LuauVmHost {
    suspend fun getGlobal(env: Any?, name: String): Any?
    suspend fun setGlobal(env: Any?, name: String, value: Any?)
    suspend fun getTable(obj: Any?, key: Any?): Any?
    suspend fun setTable(obj: Any?, key: Any?, value: Any?)
    suspend fun callValue(callable: Any?, args: List<Any?>): Any?
    suspend fun binaryOp(op: String, lhs: Any?, rhs: Any?): Any?
    suspend fun unaryMinus(v: Any?): Any?
    suspend fun unaryLength(v: Any?): Any?
    suspend fun toStringValue(v: Any?): String
    fun unpackMulti(v: Any?): List<Any?>
    fun packMulti(values: List<Any?>): Any?
    suspend fun getIterMeta(obj: Any?): Any?
    suspend fun makeNativeIterForMap(map: Map<*, *>): Any?
    fun isNativeFn(v: Any?): Boolean
    suspend fun tickStep(isBackwardJump: Boolean)
    suspend fun onUnimplementedOpcode(op: Int, pc: Int) {}
}

class LuauUpval(
    var openStack: Array<Any?>? = null,
    var stackIndex: Int = 0,
    var closedValue: Any? = null
) {
    fun get(): Any? = openStack?.let { it[stackIndex] } ?: closedValue
    fun set(v: Any?) {
        val st = openStack
        if (st != null) st[stackIndex] = v else closedValue = v
    }
    fun close() {
        val st = openStack
        if (st != null) {
            closedValue = st[stackIndex]
            openStack = null
        }
    }
}

class LuauBytecodeClosure(
    val proto: LuauBytecodeModule.Proto,
    val module: LuauBytecodeModule,
    val upvals: Array<LuauUpval>,
    val env: Any?
)

class LuauBytecodeModule(
    val version: Int,
    val typesVersion: Int,
    val strings: List<String>,
    val protos: List<Proto>,
    val mainProtoId: Int
) {
    sealed interface Const {
        data object Nil : Const
        data class Bool(val value: Boolean) : Const
        data class Num(val value: Double) : Const
        data class Str(val value: String) : Const
        data class Import(val path: List<String>) : Const
        data class TableTemplate(val keys: List<Any?>) : Const
        data class Closure(val protoId: Int) : Const
        data class Vec(val value: Vec3) : Const
    }

    class Proto(
        val id: Int,
        val maxStackSize: Int,
        val numParams: Int,
        val numUpvals: Int,
        val isVararg: Boolean,
        val code: IntArray,
        val constants: List<Const>,
        val childProtos: IntArray
    )
}

/**
 * Pure-Kotlin Luau Bytecode (versions 3..8) decoder and register-based VM.
 * Executes compiled Roblox Studio scripts & ModuleScripts cleanly without requiring Source text.
 */
object LuauBytecodeVm {

    val SUPPORTED_OPCODES: Set<Int> = (0..83).toSet()

    private val TWO_WORD_OPCODES = setOf(7, 8, 12, 15, 16, 20, 27, 28, 29, 30, 31, 32, 53, 55, 58, 60, 66, 74, 75, 77, 78, 79, 80)

    fun collectUsedOpcodes(module: LuauBytecodeModule): Set<Int> {
        val used = LinkedHashSet<Int>()
        for (proto in module.protos) {
            var pc = 0
            val code = proto.code
            while (pc < code.size) {
                val op = code[pc++] and 0xFF
                used.add(op)
                if (op in TWO_WORD_OPCODES && pc < code.size) {
                    pc++
                }
            }
        }
        return used
    }

    private class MethodSkipSelfNative(val fn: Any?, val obj: Any?)

    fun decode(bytes: ByteArray): LuauBytecodeModule? {
        if (bytes.size < 4) return null
        val version = bytes[0].toInt() and 0xFF
        if (version !in 3..8) return null
        var offset = 1
        val typesVersion = if (version >= 4 && offset < bytes.size) bytes[offset++].toInt() and 0xFF else 0

        fun readU8(): Int = if (offset < bytes.size) bytes[offset++].toInt() and 0xFF else 0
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
        fun readIntLE(): Int {
            if (offset + 4 > bytes.size) return 0
            val v = ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int
            offset += 4
            return v
        }
        fun readDoubleLE(): Double {
            if (offset + 8 > bytes.size) return 0.0
            val v = ByteBuffer.wrap(bytes, offset, 8).order(ByteOrder.LITTLE_ENDIAN).double
            offset += 8
            return v
        }
        fun readFloatLE(): Float {
            if (offset + 4 > bytes.size) return 0f
            val v = ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.LITTLE_ENDIAN).float
            offset += 4
            return v
        }

        val strCount = readVarInt().coerceIn(0, 100_000)
        val strings = ArrayList<String>(strCount)
        for (i in 0 until strCount) {
            val len = readVarInt().coerceAtLeast(0)
            if (offset + len > bytes.size) return null
            strings.add(String(bytes, offset, len, Charsets.UTF_8))
            offset += len
        }

        if (typesVersion == 3) {
            while (offset < bytes.size) {
                val idx = readVarInt()
                if (idx == 0) break
            }
        }

        val protoCount = readVarInt().coerceIn(0, 50_000)
        val protos = ArrayList<LuauBytecodeModule.Proto>(protoCount)
        for (pIdx in 0 until protoCount) {
            val maxStack = readU8().coerceAtLeast(8)
            val numParams = readU8()
            val numUpvals = readU8()
            val isVararg = readU8() != 0
            if (version >= 4) {
                readU8() // flags
                val typeSize = readVarInt().coerceAtLeast(0)
                offset = (offset + typeSize).coerceAtMost(bytes.size)
            }
            val sizeCode = readVarInt().coerceIn(0, 1_000_000)
            val code = IntArray(sizeCode) { readIntLE() }

            val sizeK = readVarInt().coerceIn(0, 200_000)
            val constants = ArrayList<LuauBytecodeModule.Const>(sizeK)
            for (k in 0 until sizeK) {
                when (readU8()) {
                    0 -> constants.add(LuauBytecodeModule.Const.Nil)
                    1 -> constants.add(LuauBytecodeModule.Const.Bool(readU8() != 0))
                    2 -> constants.add(LuauBytecodeModule.Const.Num(readDoubleLE()))
                    3 -> {
                        val sIdx = readVarInt()
                        val str = if (sIdx in 1..strings.size) strings[sIdx - 1] else ""
                        constants.add(LuauBytecodeModule.Const.Str(str))
                    }
                    4 -> {
                        val id = readIntLE()
                        val count = (id ushr 30) and 3
                        val path = ArrayList<String>(count)
                        val kIds = intArrayOf((id ushr 20) and 0x3FF, (id ushr 10) and 0x3FF, id and 0x3FF)
                        for (c in 0 until count) {
                            val refK = constants.getOrNull(kIds[c])
                            path.add((refK as? LuauBytecodeModule.Const.Str)?.value ?: "")
                        }
                        constants.add(LuauBytecodeModule.Const.Import(path))
                    }
                    5 -> {
                        val keysCount = readVarInt().coerceIn(0, 65_536)
                        val keys = ArrayList<Any?>(keysCount)
                        for (ki in 0 until keysCount) {
                            val refIdx = readVarInt()
                            val kc = constants.getOrNull(refIdx)
                            keys.add(constValue(kc))
                        }
                        constants.add(LuauBytecodeModule.Const.TableTemplate(keys))
                    }
                    6 -> constants.add(LuauBytecodeModule.Const.Closure(readVarInt()))
                    7 -> {
                        val x = readFloatLE()
                        val y = readFloatLE()
                        val z = readFloatLE()
                        readFloatLE() // w padding
                        constants.add(LuauBytecodeModule.Const.Vec(Vec3(x, y, z)))
                    }
                    else -> constants.add(LuauBytecodeModule.Const.Nil)
                }
            }

            val sizeP = readVarInt().coerceIn(0, 50_000)
            val childProtos = IntArray(sizeP) { readVarInt() }

            readVarInt() // linedefined
            readVarInt() // debugname

            val hasLineInfo = readU8() != 0
            if (hasLineInfo) {
                val gapLog2 = readU8().coerceIn(0, 24)
                val intervals = if (sizeCode > 0) ((sizeCode - 1) ushr gapLog2) + 1 else 0
                offset = (offset + sizeCode + intervals * 4).coerceAtMost(bytes.size)
            }
            val hasDebugInfo = readU8() != 0
            if (hasDebugInfo) {
                val sizeLoc = readVarInt().coerceAtLeast(0)
                repeat(sizeLoc) {
                    readVarInt(); readVarInt(); readVarInt(); readU8()
                }
                val sizeUps = readVarInt().coerceAtLeast(0)
                repeat(sizeUps) { readVarInt() }
            }

            protos.add(
                LuauBytecodeModule.Proto(
                    id = pIdx,
                    maxStackSize = maxStack,
                    numParams = numParams,
                    numUpvals = numUpvals,
                    isVararg = isVararg,
                    code = code,
                    constants = constants,
                    childProtos = childProtos
                )
            )
        }

        val mainId = if (offset < bytes.size) readVarInt().coerceIn(0, (protos.size - 1).coerceAtLeast(0)) else 0
        if (protos.isEmpty()) return null
        return LuauBytecodeModule(version, typesVersion, strings, protos, mainId)
    }

    suspend fun executeModule(module: LuauBytecodeModule, env: Any?, host: LuauVmHost): Any? {
        val mainProto = module.protos.getOrNull(module.mainProtoId) ?: return null
        val closure = LuauBytecodeClosure(mainProto, module, emptyArray(), env)
        return executeClosure(closure, emptyList(), host)
    }

    @Suppress("UNCHECKED_CAST")
    suspend fun executeClosure(closure: LuauBytecodeClosure, args: List<Any?>, host: LuauVmHost): Any? {
        val proto = closure.proto
        val regs = arrayOfNulls<Any?>(proto.maxStackSize.coerceAtLeast(args.size + 8) + 8)
        for (i in 0 until proto.numParams) {
            regs[i] = args.getOrNull(i)
        }
        val varargs = if (proto.isVararg && args.size > proto.numParams) {
            args.drop(proto.numParams)
        } else {
            emptyList()
        }

        val openUpvals = ArrayList<LuauUpval>()
        fun captureOpenUpval(slot: Int): LuauUpval {
            val existing = openUpvals.firstOrNull { it.openStack === regs && it.stackIndex == slot }
            if (existing != null) return existing
            return LuauUpval(openStack = regs, stackIndex = slot).also { openUpvals.add(it) }
        }
        fun closeUpvalsFrom(minSlot: Int) {
            val it = openUpvals.iterator()
            while (it.hasNext()) {
                val u = it.next()
                if (u.openStack === regs && u.stackIndex >= minSlot) {
                    u.close()
                    it.remove()
                }
            }
        }

        val code = proto.code
        val constants = proto.constants
        var pc = 0
        var top = proto.numParams

        try {
            while (pc < code.size) {
                val insn = code[pc++]
                val op = insn and 0xFF
                val a = (insn ushr 8) and 0xFF
                val b = (insn ushr 16) and 0xFF
                val c = (insn ushr 24) and 0xFF
                val d = insn shr 16
                val e = insn shr 8

                when (op) {
                    0, 1, 69 -> Unit // NOP, BREAK, COVERAGE
                    2 -> regs[a] = null // LOADNIL
                    3 -> { // LOADB
                        regs[a] = (b != 0)
                        if (c != 0) pc += c
                    }
                    4 -> regs[a] = d.toDouble() // LOADN
                    5 -> regs[a] = constValue(constants.getOrNull(d)) // LOADK
                    6 -> regs[a] = regs[b] // MOVE
                    7 -> { // GETGLOBAL
                        val aux = code[pc++]
                        val kName = constStr(constants.getOrNull(aux))
                        regs[a] = host.getGlobal(closure.env, kName)
                    }
                    8 -> { // SETGLOBAL
                        val aux = code[pc++]
                        val kName = constStr(constants.getOrNull(aux))
                        host.setGlobal(closure.env, kName, regs[a])
                    }
                    9 -> regs[a] = closure.upvals.getOrNull(b)?.get() // GETUPVAL
                    10 -> closure.upvals.getOrNull(b)?.set(regs[a]) // SETUPVAL
                    11 -> closeUpvalsFrom(a) // CLOSEUPVALS
                    12 -> { // GETIMPORT
                        val aux = code[pc++]
                        val cnt = (aux ushr 30) and 3
                        val id0 = (aux ushr 20) and 0x3FF
                        val id1 = (aux ushr 10) and 0x3FF
                        val id2 = aux and 0x3FF
                        var v: Any? = if (cnt >= 1) host.getGlobal(closure.env, constStr(constants.getOrNull(id0))) else null
                        if (cnt >= 2) v = host.getTable(v, constStr(constants.getOrNull(id1)))
                        if (cnt >= 3) v = host.getTable(v, constStr(constants.getOrNull(id2)))
                        regs[a] = v
                    }
                    13 -> regs[a] = host.getTable(regs[b], regs[c]) // GETTABLE
                    14 -> host.setTable(regs[b], regs[c], regs[a]) // SETTABLE
                    15 -> { // GETTABLEKS
                        val aux = code[pc++]
                        val key = constValue(constants.getOrNull(aux))
                        regs[a] = host.getTable(regs[b], key)
                    }
                    16 -> { // SETTABLEKS
                        val aux = code[pc++]
                        val key = constValue(constants.getOrNull(aux))
                        host.setTable(regs[b], key, regs[a])
                    }
                    17 -> regs[a] = host.getTable(regs[b], (c + 1).toDouble()) // GETTABLEN
                    18 -> host.setTable(regs[b], (c + 1).toDouble(), regs[a]) // SETTABLEN
                    19, 64 -> { // NEWCLOSURE / DUPCLOSURE
                        val childProtoId = if (op == 19) {
                            proto.childProtos.getOrNull(d) ?: 0
                        } else {
                            (constants.getOrNull(d) as? LuauBytecodeModule.Const.Closure)?.protoId ?: 0
                        }
                        val childProto = closure.module.protos.getOrNull(childProtoId)
                        if (childProto != null) {
                            val childUps = Array(childProto.numUpvals) { uIdx ->
                                if (pc < code.size && (code[pc] and 0xFF) == 70) { // LOP_CAPTURE
                                    val capInsn = code[pc++]
                                    val capType = (capInsn ushr 8) and 0xFF
                                    val capSlot = (capInsn ushr 16) and 0xFF
                                    when (capType) {
                                        0 -> LuauUpval(closedValue = regs[capSlot])
                                        1 -> captureOpenUpval(capSlot)
                                        2 -> closure.upvals.getOrNull(capSlot) ?: LuauUpval()
                                        else -> LuauUpval()
                                    }
                                } else {
                                    LuauUpval()
                                }
                            }
                            regs[a] = LuauBytecodeClosure(childProto, closure.module, childUps, closure.env)
                        } else {
                            regs[a] = null
                        }
                    }
                    20 -> { // NAMECALL
                        val aux = code[pc++]
                        val obj = regs[b]
                        val mName = constValue(constants.getOrNull(aux))
                        val methodFn = host.getTable(obj, mName)
                        regs[a + 1] = obj
                        regs[a] = if (obj !is Map<*, *> && host.isNativeFn(methodFn)) {
                            MethodSkipSelfNative(methodFn, obj)
                        } else {
                            methodFn
                        }
                    }
                    21 -> { // CALL
                        val fnVal = regs[a]
                        val nArgs = if (b == 0) (top - (a + 1)).coerceAtLeast(0) else (b - 1).coerceAtLeast(0)
                        if (fnVal is MethodSkipSelfNative) {
                            val list = ArrayList<Any?>((nArgs - 1).coerceAtLeast(0))
                            for (i in 1 until nArgs) list.add(regs[a + 1 + i])
                            val res = host.callValue(fnVal.fn, list)
                            storeCallResults(res, regs, a, c, host).also { newTop ->
                                if (newTop >= 0) top = newTop
                            }
                            continue
                        } else {
                            val list = ArrayList<Any?>(nArgs)
                            for (i in 0 until nArgs) list.add(regs[a + 1 + i])
                            val res = host.callValue(fnVal, list)
                            val newTop = storeCallResults(res, regs, a, c, host)
                            if (newTop >= 0) top = newTop
                        }
                    }
                    22 -> { // RETURN
                        val nRet = if (b == 0) (top - a).coerceAtLeast(0) else (b - 1).coerceAtLeast(0)
                        return when (nRet) {
                            0 -> null
                            1 -> regs[a]
                            else -> {
                                val out = ArrayList<Any?>(nRet)
                                for (i in 0 until nRet) out.add(regs[a + i])
                                host.packMulti(out)
                            }
                        }
                    }
                    23 -> pc += d // JUMP
                    24 -> { // JUMPBACK
                        host.tickStep(true)
                        pc += d
                    }
                    25 -> if (isTruthy(regs[a])) pc += d // JUMPIF
                    26 -> if (!isTruthy(regs[a])) pc += d // JUMPIFNOT
                    27 -> { // JUMPIFEQ
                        val aux = code[pc++]
                        if (isTruthy(host.binaryOp("==", regs[a], regs[aux and 0xFF]))) pc += d - 1
                    }
                    28 -> { // JUMPIFLE
                        val aux = code[pc++]
                        if (isTruthy(host.binaryOp("<=", regs[a], regs[aux and 0xFF]))) pc += d - 1
                    }
                    29 -> { // JUMPIFLT
                        val aux = code[pc++]
                        if (isTruthy(host.binaryOp("<", regs[a], regs[aux and 0xFF]))) pc += d - 1
                    }
                    30 -> { // JUMPIFNOTEQ
                        val aux = code[pc++]
                        if (!isTruthy(host.binaryOp("==", regs[a], regs[aux and 0xFF]))) pc += d - 1
                    }
                    31 -> { // JUMPIFNOTLE
                        val aux = code[pc++]
                        if (!isTruthy(host.binaryOp("<=", regs[a], regs[aux and 0xFF]))) pc += d - 1
                    }
                    32 -> { // JUMPIFNOTLT
                        val aux = code[pc++]
                        if (!isTruthy(host.binaryOp("<", regs[a], regs[aux and 0xFF]))) pc += d - 1
                    }
                    33 -> regs[a] = host.binaryOp("+", regs[b], regs[c]) // ADD
                    34 -> regs[a] = host.binaryOp("-", regs[b], regs[c]) // SUB
                    35 -> regs[a] = host.binaryOp("*", regs[b], regs[c]) // MUL
                    36 -> regs[a] = host.binaryOp("/", regs[b], regs[c]) // DIV
                    37 -> regs[a] = host.binaryOp("%", regs[b], regs[c]) // MOD
                    38 -> regs[a] = host.binaryOp("^", regs[b], regs[c]) // POW
                    39 -> regs[a] = host.binaryOp("+", regs[b], constValue(constants.getOrNull(c))) // ADDK
                    40 -> regs[a] = host.binaryOp("-", regs[b], constValue(constants.getOrNull(c))) // SUBK
                    41 -> regs[a] = host.binaryOp("*", regs[b], constValue(constants.getOrNull(c))) // MULK
                    42 -> regs[a] = host.binaryOp("/", regs[b], constValue(constants.getOrNull(c))) // DIVK
                    43 -> regs[a] = host.binaryOp("%", regs[b], constValue(constants.getOrNull(c))) // MODK
                    44 -> regs[a] = host.binaryOp("^", regs[b], constValue(constants.getOrNull(c))) // POWK
                    45 -> regs[a] = if (isTruthy(regs[b])) regs[c] else regs[b] // AND
                    46 -> regs[a] = if (isTruthy(regs[b])) regs[b] else regs[c] // OR
                    47 -> { // ANDK
                        val kv = constValue(constants.getOrNull(c))
                        regs[a] = if (isTruthy(regs[b])) kv else regs[b]
                    }
                    48 -> { // ORK
                        val kv = constValue(constants.getOrNull(c))
                        regs[a] = if (isTruthy(regs[b])) regs[b] else kv
                    }
                    49 -> { // CONCAT
                        val sb = StringBuilder()
                        for (rIdx in b..c) sb.append(host.toStringValue(regs[rIdx]))
                        regs[a] = sb.toString()
                    }
                    50 -> regs[a] = !isTruthy(regs[b]) // NOT
                    51 -> regs[a] = host.unaryMinus(regs[b]) // MINUS
                    52 -> regs[a] = host.unaryLength(regs[b]) // LENGTH
                    53 -> { // NEWTABLE
                        pc++ // skip aux hash size
                        regs[a] = mutableMapOf<Any?, Any?>()
                    }
                    54 -> { // DUPTABLE
                        val tpl = constants.getOrNull(d) as? LuauBytecodeModule.Const.TableTemplate
                        val tbl = mutableMapOf<Any?, Any?>()
                        tpl?.keys?.forEach { k -> if (k != null) tbl[k] = null }
                        regs[a] = tbl
                    }
                    55 -> { // SETLIST
                        val startIdx = code[pc++]
                        val tbl = regs[a] as? MutableMap<Any?, Any?>
                        val count = if (c == 0) (top - b).coerceAtLeast(0) else (c - 1).coerceAtLeast(0)
                        if (tbl != null) {
                            for (i in 0 until count) {
                                tbl[(startIdx + i).toDouble()] = regs[b + i]
                            }
                        }
                    }
                    56 -> { // FORNPREP
                        val limit = (regs[a] as? Number)?.toDouble() ?: 0.0
                        val step = (regs[a + 1] as? Number)?.toDouble() ?: 1.0
                        val idx = (regs[a + 2] as? Number)?.toDouble() ?: 0.0
                        regs[a] = limit; regs[a + 1] = step; regs[a + 2] = idx
                        val enter = if (step > 0.0) idx <= limit else idx >= limit
                        if (!enter) pc += d
                    }
                    57 -> { // FORNLOOP
                        host.tickStep(true)
                        val limit = (regs[a] as? Number)?.toDouble() ?: 0.0
                        val step = (regs[a + 1] as? Number)?.toDouble() ?: 1.0
                        val nextIdx = ((regs[a + 2] as? Number)?.toDouble() ?: 0.0) + step
                        regs[a + 2] = nextIdx
                        val cont = if (step > 0.0) nextIdx <= limit else nextIdx >= limit
                        if (cont) pc += d
                    }
                    58 -> { // FORGLOOP
                        host.tickStep(true)
                        val aux = code[pc]
                        val nRes = (aux and 0xFF).coerceAtLeast(1)
                        val gen = regs[a]
                        val res = host.callValue(gen, listOf(regs[a + 1], regs[a + 2]))
                        val vals = host.unpackMulti(res)
                        val firstVal = vals.firstOrNull()
                        if (firstVal != null) {
                            for (i in 0 until nRes) {
                                regs[a + 3 + i] = vals.getOrNull(i)
                            }
                            regs[a + 2] = firstVal
                            pc += d
                        } else {
                            pc += 1 // skip aux
                        }
                    }
                    59, 61, 76 -> { // FORGPREP_INEXT, FORGPREP_NEXT, FORGPREP
                        val gen = regs[a]
                        if (gen is Map<*, *>) {
                            val meta = host.getIterMeta(gen)
                            if (meta != null) {
                                val iterRes = host.unpackMulti(host.callValue(meta, listOf(gen)))
                                regs[a] = iterRes.getOrNull(0)
                                regs[a + 1] = iterRes.getOrNull(1)
                                regs[a + 2] = iterRes.getOrNull(2)
                            } else {
                                regs[a] = host.makeNativeIterForMap(gen)
                                regs[a + 1] = gen
                                regs[a + 2] = null
                            }
                        } else if (gen is LuauSharedTable) {
                            val snap = gen.entriesSnapshot().toMap()
                            regs[a] = host.makeNativeIterForMap(snap)
                            regs[a + 1] = snap
                            regs[a + 2] = null
                        }
                        pc += d
                    }
                    60, 74, 75 -> { // FASTCALL3, FASTCALL2, FASTCALL2K -> fall through by skipping aux
                        pc++
                    }
                    62, 68, 73 -> Unit // NATIVECALL, FASTCALL, FASTCALL1 -> fall through
                    63 -> { // GETVARARGS
                        val count = if (b == 0) varargs.size else (b - 1).coerceAtLeast(0)
                        for (i in 0 until count) {
                            regs[a + i] = varargs.getOrNull(i)
                        }
                        if (b == 0) top = a + count
                    }
                    65 -> { // PREPVARARGS
                        // Parameters and varargs already prepared on entry
                    }
                    66 -> { // LOADKX
                        val aux = code[pc++]
                        regs[a] = constValue(constants.getOrNull(aux))
                    }
                    67 -> { // JUMPX
                        if (e < 0) host.tickStep(true)
                        pc += e
                    }
                    70 -> Unit // CAPTURE (consumed by NEWCLOSURE / DUPCLOSURE)
                    71 -> regs[a] = host.binaryOp("-", constValue(constants.getOrNull(b)), regs[c]) // SUBRK
                    72 -> regs[a] = host.binaryOp("/", constValue(constants.getOrNull(b)), regs[c]) // DIVRK
                    77 -> { // JUMPXEQKNIL
                        val aux = code[pc++]
                        val notch = (aux ushr 31) != 0
                        val cond = (regs[a] == null) xor notch
                        if (cond) pc += d - 1
                    }
                    78 -> { // JUMPXEQKB
                        val aux = code[pc++]
                        val notch = (aux ushr 31) != 0
                        val bVal = (aux and 1) != 0
                        val eq = (regs[a] is Boolean) && (regs[a] == bVal)
                        if (eq xor notch) pc += d - 1
                    }
                    79 -> { // JUMPXEQKN
                        val aux = code[pc++]
                        val notch = (aux ushr 31) != 0
                        val kVal = (constValue(constants.getOrNull(aux and 0xFFFFFF)) as? Number)?.toDouble()
                        val rNum = (regs[a] as? Number)?.toDouble()
                        val eq = rNum != null && kVal != null && rNum == kVal
                        if (eq xor notch) pc += d - 1
                    }
                    80 -> { // JUMPXEQKS
                        val aux = code[pc++]
                        val notch = (aux ushr 31) != 0
                        val kVal = constValue(constants.getOrNull(aux and 0xFFFFFF)) as? String
                        val eq = regs[a] is String && regs[a] == kVal
                        if (eq xor notch) pc += d - 1
                    }
                    81 -> regs[a] = host.binaryOp("//", regs[b], regs[c]) // IDIV
                    82 -> regs[a] = host.binaryOp("//", regs[b], constValue(constants.getOrNull(c))) // IDIVK
                    83 -> { // VECTOR / SUB_VEC fallback
                        regs[a] = host.binaryOp("vector_op", regs[b], regs[c])
                    }
                    else -> {
                        host.onUnimplementedOpcode(op, pc - 1)
                        host.tickStep(false)
                    }
                }
            }
        } finally {
            closeUpvalsFrom(0)
        }
        return null
    }

    private fun storeCallResults(
        res: Any?,
        regs: Array<Any?>,
        a: Int,
        c: Int,
        host: LuauVmHost
    ): Int {
        val retVals = host.unpackMulti(res)
        return if (c == 0) {
            for (i in retVals.indices) regs[a + i] = retVals[i]
            a + retVals.size
        } else {
            val nRes = c - 1
            for (i in 0 until nRes) regs[a + i] = retVals.getOrNull(i)
            -1
        }
    }

    private fun constValue(c: LuauBytecodeModule.Const?): Any? = when (c) {
        null, LuauBytecodeModule.Const.Nil -> null
        is LuauBytecodeModule.Const.Bool -> c.value
        is LuauBytecodeModule.Const.Num -> c.value
        is LuauBytecodeModule.Const.Str -> c.value
        is LuauBytecodeModule.Const.Vec -> c.value
        else -> null
    }

    private fun constStr(c: LuauBytecodeModule.Const?): String =
        (c as? LuauBytecodeModule.Const.Str)?.value ?: ""

    private fun isTruthy(v: Any?): Boolean = v != null && v != false
}
