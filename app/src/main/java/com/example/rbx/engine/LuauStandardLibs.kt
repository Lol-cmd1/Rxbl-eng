package com.example.rbx.engine

import com.example.rbx.model.CFrame
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxPlace
import com.example.rbx.model.Vec3
import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure-Kotlin implementations of Roblox/Luau standard libraries (`bit32`, `utf8`, full Lua patterns, and 3D A* Pathfinding).
 */
object LuauBit32 {
    private fun toU32(v: Any?): Long {
        val d = (v as? Number)?.toDouble() ?: 0.0
        return d.toLong() and 0xFFFFFFFFL
    }

    fun band(args: List<Any?>): Double {
        if (args.isEmpty()) return 0xFFFFFFFFL.toDouble()
        var acc = 0xFFFFFFFFL
        for (a in args) acc = acc and toU32(a)
        return (acc and 0xFFFFFFFFL).toDouble()
    }

    fun bor(args: List<Any?>): Double {
        var acc = 0L
        for (a in args) acc = acc or toU32(a)
        return (acc and 0xFFFFFFFFL).toDouble()
    }

    fun bxor(args: List<Any?>): Double {
        var acc = 0L
        for (a in args) acc = acc xor toU32(a)
        return (acc and 0xFFFFFFFFL).toDouble()
    }

    fun bnot(v: Any?): Double = ((toU32(v).inv()) and 0xFFFFFFFFL).toDouble()

    fun btest(args: List<Any?>): Boolean {
        if (args.isEmpty()) return true
        var acc = 0xFFFFFFFFL
        for (a in args) acc = acc and toU32(a)
        return (acc and 0xFFFFFFFFL) != 0L
    }

    fun lshift(n: Any?, disp: Any?): Double {
        val d = (disp as? Number)?.toInt() ?: 0
        val u = toU32(n)
        val res = when {
            d >= 32 || d <= -32 -> 0L
            d >= 0 -> (u shl d) and 0xFFFFFFFFL
            else -> (u ushr (-d)) and 0xFFFFFFFFL
        }
        return res.toDouble()
    }

    fun rshift(n: Any?, disp: Any?): Double {
        val d = (disp as? Number)?.toInt() ?: 0
        val u = toU32(n)
        val res = when {
            d >= 32 || d <= -32 -> 0L
            d >= 0 -> (u ushr d) and 0xFFFFFFFFL
            else -> (u shl (-d)) and 0xFFFFFFFFL
        }
        return res.toDouble()
    }

    fun arshift(n: Any?, disp: Any?): Double {
        val d = (disp as? Number)?.toInt() ?: 0
        val signed = toU32(n).toInt()
        val res = when {
            d >= 32 -> if (signed < 0) 0xFFFFFFFFL else 0L
            d <= -32 -> 0L
            d >= 0 -> ((signed shr d).toLong()) and 0xFFFFFFFFL
            else -> ((signed shl (-d)).toLong()) and 0xFFFFFFFFL
        }
        return res.toDouble()
    }

    fun lrotate(n: Any?, disp: Any?): Double {
        val u = toU32(n).toInt()
        val d = ((disp as? Number)?.toInt() ?: 0) and 31
        val rotated = (u shl d) or (u ushr (32 - d))
        return (rotated.toLong() and 0xFFFFFFFFL).toDouble()
    }

    fun rrotate(n: Any?, disp: Any?): Double {
        val u = toU32(n).toInt()
        val d = ((disp as? Number)?.toInt() ?: 0) and 31
        val rotated = (u ushr d) or (u shl (32 - d))
        return (rotated.toLong() and 0xFFFFFFFFL).toDouble()
    }

    fun extract(n: Any?, field: Any?, width: Any?): Double {
        val u = toU32(n)
        val f = ((field as? Number)?.toInt() ?: 0).coerceIn(0, 31)
        val w = ((width as? Number)?.toInt() ?: 1).coerceIn(1, 32 - f)
        val mask = if (w >= 32) 0xFFFFFFFFL else (1L shl w) - 1L
        return ((u ushr f) and mask).toDouble()
    }

    fun replace(n: Any?, v: Any?, field: Any?, width: Any?): Double {
        val u = toU32(n)
        val rep = toU32(v)
        val f = ((field as? Number)?.toInt() ?: 0).coerceIn(0, 31)
        val w = ((width as? Number)?.toInt() ?: 1).coerceIn(1, 32 - f)
        val mask = if (w >= 32) 0xFFFFFFFFL else (1L shl w) - 1L
        val cleared = u and ((mask shl f).inv() and 0xFFFFFFFFL)
        val combined = cleared or ((rep and mask) shl f)
        return (combined and 0xFFFFFFFFL).toDouble()
    }
}

object LuauUtf8 {
    fun len(s: String, iArg: Int? = null, jArg: Int? = null): Double {
        val i = resolvePos(s.length, iArg ?: 1)
        val j = resolvePos(s.length, jArg ?: s.length)
        if (i > j || i < 0 || j >= s.length) return 0.0
        return s.codePointCount(i, j + 1).toDouble()
    }

    fun charFromCodepoints(args: List<Any?>): String {
        val sb = StringBuilder()
        for (a in args) {
            val cp = (a as? Number)?.toInt() ?: continue
            if (Character.isValidCodePoint(cp)) {
                sb.appendCodePoint(cp)
            }
        }
        return sb.toString()
    }

    fun codepoint(s: String, iArg: Int? = null, jArg: Int? = null): List<Double> {
        if (s.isEmpty()) return emptyList()
        val i = resolvePos(s.length, iArg ?: 1).coerceIn(0, s.length - 1)
        val j = resolvePos(s.length, jArg ?: (i + 1)).coerceIn(i, s.length - 1)
        val out = mutableListOf<Double>()
        var idx = i
        while (idx <= j) {
            val cp = s.codePointAt(idx)
            out.add(cp.toDouble())
            idx += Character.charCount(cp)
        }
        return out
    }

    fun offset(s: String, n: Int, iArg: Int? = null): Double? {
        val start = if (iArg != null) resolvePos(s.length, iArg) else if (n >= 0) 0 else s.length
        if (start < 0 || start > s.length) return null
        return try {
            val target = when {
                n == 0 -> {
                    if (start < s.length && Character.isLowSurrogate(s[start]) && start > 0) start - 1 else start
                }
                n > 0 -> s.offsetByCodePoints(start, n - 1)
                else -> s.offsetByCodePoints(start, n)
            }
            (target + 1).toDouble()
        } catch (_: IndexOutOfBoundsException) {
            null
        }
    }

    private fun resolvePos(len: Int, luaIdx: Int): Int =
        if (luaIdx < 0) (len + luaIdx).coerceAtLeast(0) else (luaIdx - 1).coerceAtLeast(0)
}

/**
 * Full Lua pattern matcher supporting `%d %a %w %s %p %l %u %c %x %z` (+ uppercase complements),
 * character sets `[...]`, `[^...]`, quantifiers `* + - ?`, anchors `^ $`, captures `(...)`, and `()` position captures.
 */
object LuaPatternMatcher {

    data class MatchResult(
        val start1: Int,
        val end1: Int,
        val matched: String,
        val captures: List<Any>
    )

    private sealed interface Atom {
        data object AnyChar : Atom
        data class Literal(val ch: Char) : Atom
        data class EscapedClass(val code: Char) : Atom
        data class CharSet(val negated: Boolean, val items: List<Atom>, val ranges: List<Pair<Char, Char>>) : Atom
        data class BackRef(val index: Int) : Atom
        data class Balanced(val open: Char, val close: Char) : Atom
        data class Frontier(val set: Atom) : Atom
    }

    private data class PatNode(
        val atom: Atom?, // null means capture open/close/position
        val quantifier: Char = '1', // '1', '*', '+', '-', '?'
        val captureOp: Int = 0, // +N open capture, -N close capture, 1000+N position capture
        val captureSlot: Int = -1
    )

    private data class CompiledPattern(
        val anchoredStart: Boolean,
        val anchoredEnd: Boolean,
        val nodes: List<PatNode>,
        val captureCount: Int
    )

    private fun matchClass(code: Char, c: Char): Boolean {
        val lower = code.lowercaseChar()
        val res = when (lower) {
            'a' -> c.isLetter()
            'c' -> c.code in 0..31 || c.code == 127
            'd' -> c.isDigit()
            'l' -> c.isLowerCase()
            'u' -> c.isUpperCase()
            's' -> c.isWhitespace()
            'w' -> c.isLetterOrDigit()
            'x' -> c.isDigit() || c in 'a'..'f' || c in 'A'..'F'
            'z' -> c.code == 0
            'p' -> !c.isLetterOrDigit() && !c.isWhitespace() && c.code >= 32
            else -> return c == code
        }
        return if (code.isUpperCase()) !res else res
    }

    private fun matchAtom(atom: Atom, c: Char): Boolean = when (atom) {
        is Atom.AnyChar -> true
        is Atom.Literal -> c == atom.ch
        is Atom.EscapedClass -> matchClass(atom.code, c)
        is Atom.CharSet -> {
            var hit = atom.ranges.any { (a, b) -> c in a..b }
            if (!hit) {
                hit = atom.items.any { matchAtom(it, c) }
            }
            if (atom.negated) !hit else hit
        }
        is Atom.BackRef, is Atom.Balanced, is Atom.Frontier -> false
    }

    private fun compile(pat: String): CompiledPattern {
        var i = 0
        var anchoredStart = false
        var anchoredEnd = false
        if (pat.startsWith("^")) {
            anchoredStart = true
            i = 1
        }
        val nodes = mutableListOf<PatNode>()
        val openStack = ArrayDeque<Int>()
        var nextCapture = 0

        fun readEscapedAtom(): Atom {
            if (i >= pat.length) return Atom.Literal('%')
            val code = pat[i++]
            return if (code in "acdlpsuwxyzACDLPSUWXYZ") {
                Atom.EscapedClass(code)
            } else {
                Atom.Literal(code)
            }
        }

        fun readSetAtom(): Atom {
            val negated = i < pat.length && pat[i] == '^'
            if (negated) i++
            val items = mutableListOf<Atom>()
            val ranges = mutableListOf<Pair<Char, Char>>()
            var first = true
            while (i < pat.length && (first || pat[i] != ']')) {
                first = false
                if (pat[i] == '%' && i + 1 < pat.length) {
                    i++
                    items.add(readEscapedAtom())
                } else if (i + 2 < pat.length && pat[i + 1] == '-' && pat[i + 2] != ']') {
                    val startC = pat[i]
                    val endC = pat[i + 2]
                    ranges.add(startC to endC)
                    i += 3
                } else {
                    items.add(Atom.Literal(pat[i++]))
                }
            }
            if (i < pat.length && pat[i] == ']') i++
            return Atom.CharSet(negated, items, ranges)
        }

        while (i < pat.length) {
            val ch = pat[i]
            if (ch == '$' && i == pat.lastIndex) {
                anchoredEnd = true
                i++
                break
            }
            when (ch) {
                '(' -> {
                    i++
                    if (i < pat.length && pat[i] == ')') {
                        i++
                        val slot = nextCapture++
                        nodes.add(PatNode(null, captureOp = 2, captureSlot = slot))
                    } else {
                        val slot = nextCapture++
                        openStack.addLast(slot)
                        nodes.add(PatNode(null, captureOp = 1, captureSlot = slot))
                    }
                }
                ')' -> {
                    i++
                    val slot = if (openStack.isNotEmpty()) openStack.removeLast() else 0
                    nodes.add(PatNode(null, captureOp = -1, captureSlot = slot))
                }
                else -> {
                    var allowQuantifier = true
                    val atom: Atom = when (ch) {
                        '.' -> { i++; Atom.AnyChar }
                        '%' -> {
                            i++
                            when {
                                i < pat.length && pat[i] in '1'..'9' -> {
                                    val ref = pat[i++] - '0'
                                    Atom.BackRef(ref - 1)
                                }
                                i + 2 < pat.length && pat[i] == 'b' -> {
                                    val openC = pat[i + 1]
                                    val closeC = pat[i + 2]
                                    i += 3
                                    allowQuantifier = false
                                    Atom.Balanced(openC, closeC)
                                }
                                i + 1 < pat.length && pat[i] == 'f' && pat[i + 1] == '[' -> {
                                    i += 2
                                    allowQuantifier = false
                                    Atom.Frontier(readSetAtom())
                                }
                                else -> readEscapedAtom()
                            }
                        }
                        '[' -> { i++; readSetAtom() }
                        else -> { i++; Atom.Literal(ch) }
                    }
                    val quant = if (allowQuantifier && i < pat.length && pat[i] in "*+-?") {
                        pat[i++]
                    } else '1'
                    nodes.add(PatNode(atom, quantifier = quant))
                }
            }
        }
        return CompiledPattern(anchoredStart, anchoredEnd, nodes, nextCapture)
    }

    private fun tryMatchAt(s: String, compiled: CompiledPattern, startPos: Int): MatchResult? {
        val capStarts = IntArray(compiled.captureCount) { -1 }
        val capEnds = IntArray(compiled.captureCount) { -1 }
        val capIsPos = BooleanArray(compiled.captureCount) { false }

        fun matchNode(nodeIdx: Int, strPos: Int): Int? {
            if (nodeIdx >= compiled.nodes.size) {
                return if (!compiled.anchoredEnd || strPos == s.length) strPos else null
            }
            val node = compiled.nodes[nodeIdx]
            if (node.atom == null) {
                val slot = node.captureSlot
                return when (node.captureOp) {
                    1 -> {
                        val prev = capStarts[slot]
                        capStarts[slot] = strPos
                        val res = matchNode(nodeIdx + 1, strPos)
                        if (res == null) capStarts[slot] = prev
                        res
                    }
                    -1 -> {
                        val prev = capEnds[slot]
                        capEnds[slot] = strPos
                        val res = matchNode(nodeIdx + 1, strPos)
                        if (res == null) capEnds[slot] = prev
                        res
                    }
                    else -> {
                        capIsPos[slot] = true
                        capStarts[slot] = strPos + 1
                        val res = matchNode(nodeIdx + 1, strPos)
                        if (res == null) {
                            capIsPos[slot] = false
                            capStarts[slot] = -1
                        }
                        res
                    }
                }
            }

            if (node.atom is Atom.BackRef) {
                val refIdx = node.atom.index
                if (refIdx !in 0 until compiled.captureCount || capStarts[refIdx] < 0 || capEnds[refIdx] < 0) return null
                val captured = s.substring(capStarts[refIdx], capEnds[refIdx])
                return if (s.startsWith(captured, strPos)) matchNode(nodeIdx + 1, strPos + captured.length) else null
            }

            if (node.atom is Atom.Balanced) {
                if (strPos >= s.length || s[strPos] != node.atom.open) return null
                var count = 1
                var p = strPos + 1
                while (p < s.length) {
                    val ch = s[p++]
                    if (ch == node.atom.close) {
                        count--
                        if (count == 0) return matchNode(nodeIdx + 1, p)
                    } else if (ch == node.atom.open) {
                        count++
                    }
                }
                return null
            }

            if (node.atom is Atom.Frontier) {
                val prevCh = if (strPos > 0) s[strPos - 1] else '\u0000'
                val curCh = if (strPos < s.length) s[strPos] else '\u0000'
                val prevIn = matchAtom(node.atom.set, prevCh)
                val curIn = matchAtom(node.atom.set, curCh)
                return if (!prevIn && curIn) matchNode(nodeIdx + 1, strPos) else null
            }

            return when (node.quantifier) {
                '1' -> {
                    if (strPos < s.length && matchAtom(node.atom, s[strPos])) {
                        matchNode(nodeIdx + 1, strPos + 1)
                    } else null
                }
                '?' -> {
                    if (strPos < s.length && matchAtom(node.atom, s[strPos])) {
                        matchNode(nodeIdx + 1, strPos + 1)?.let { return it }
                    }
                    matchNode(nodeIdx + 1, strPos)
                }
                '*', '+' -> {
                    val minCount = if (node.quantifier == '+') 1 else 0
                    var maxPos = strPos
                    while (maxPos < s.length && matchAtom(node.atom, s[maxPos])) {
                        maxPos++
                    }
                    if (maxPos - strPos < minCount) return null
                    for (p in maxPos downTo (strPos + minCount)) {
                        matchNode(nodeIdx + 1, p)?.let { return it }
                    }
                    null
                }
                '-' -> {
                    var p = strPos
                    while (true) {
                        matchNode(nodeIdx + 1, p)?.let { return it }
                        if (p < s.length && matchAtom(node.atom, s[p])) {
                            p++
                        } else {
                            break
                        }
                    }
                    null
                }
                else -> null
            }
        }

        val endPos = matchNode(0, startPos) ?: return null
        val captures = ArrayList<Any>(compiled.captureCount)
        for (c in 0 until compiled.captureCount) {
            if (capIsPos[c]) {
                captures.add(capStarts[c].toDouble())
            } else if (capStarts[c] >= 0 && capEnds[c] >= capStarts[c]) {
                captures.add(s.substring(capStarts[c], capEnds[c]))
            }
        }
        return MatchResult(
            start1 = startPos + 1,
            end1 = endPos,
            matched = s.substring(startPos, endPos),
            captures = captures
        )
    }

    fun find(s: String, pattern: String, initArg: Int = 1, plain: Boolean = false): MatchResult? {
        val init0 = (if (initArg < 0) s.length + initArg else initArg - 1).coerceIn(0, s.length)
        if (plain) {
            val idx = s.indexOf(pattern, init0)
            if (idx < 0) return null
            return MatchResult(idx + 1, idx + pattern.length, pattern, emptyList())
        }
        val compiled = compile(pattern)
        val maxStart = if (compiled.anchoredStart) init0 else s.length
        if (compiled.anchoredStart && init0 > 0) return null
        for (pos in init0..maxStart) {
            tryMatchAt(s, compiled, pos)?.let { return it }
        }
        return null
    }

    fun findAll(s: String, pattern: String): List<MatchResult> {
        val compiled = compile(pattern)
        val results = mutableListOf<MatchResult>()
        var pos = 0
        val limit = if (compiled.anchoredStart) 0 else s.length
        while (pos <= limit) {
            val m = tryMatchAt(s, compiled, pos)
            if (m != null) {
                results.add(m)
                pos = if (m.end1 > pos) m.end1 else pos + 1
                if (compiled.anchoredStart) break
            } else {
                if (compiled.anchoredStart) break
                pos++
            }
        }
        return results
    }

    suspend fun gsub(
        s: String,
        pattern: String,
        repl: Any?,
        maxReplacements: Int = Int.MAX_VALUE,
        fnInvoker: suspend (Any?, List<Any?>) -> Any?
    ): Pair<String, Int> {
        val compiled = compile(pattern)
        val out = StringBuilder()
        var pos = 0
        var count = 0
        while (pos <= s.length && count < maxReplacements) {
            val m = tryMatchAt(s, compiled, pos)
            if (m != null) {
                count++
                val replArgs = m.captures.ifEmpty { listOf(m.matched) }
                val replacementText: String = when (repl) {
                    is String -> expandReplacementString(repl, m)
                    is Number -> repl.toString()
                    is Map<*, *> -> repl[replArgs.firstOrNull()]?.toString() ?: m.matched
                    else -> {
                        val ret = fnInvoker(repl, replArgs)
                        ret?.toString() ?: m.matched
                    }
                }
                out.append(replacementText)
                val nextPos = m.end1
                if (nextPos == pos) {
                    if (pos < s.length) out.append(s[pos])
                    pos++
                } else {
                    pos = nextPos
                }
                if (compiled.anchoredStart) break
            } else {
                if (pos < s.length) out.append(s[pos])
                pos++
                if (compiled.anchoredStart) break
            }
        }
        if (pos < s.length) out.append(s.substring(pos))
        return out.toString() to count
    }

    private fun expandReplacementString(repl: String, m: MatchResult): String {
        val sb = StringBuilder()
        var i = 0
        while (i < repl.length) {
            val c = repl[i]
            if (c == '%' && i + 1 < repl.length) {
                val n = repl[i + 1]
                when {
                    n == '%' -> { sb.append('%'); i += 2 }
                    n == '0' -> { sb.append(m.matched); i += 2 }
                    n in '1'..'9' -> {
                        val capIdx = n - '1'
                        sb.append(m.captures.getOrNull(capIdx)?.toString() ?: "")
                        i += 2
                    }
                    else -> { sb.append(n); i += 2 }
                }
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }
}

/**
 * 3D grid-based A* PathfindingService implementation over the place's collidable workspace parts.
 */
object LuauPathfinder {
    data class Waypoint(val position: Vec3, val action: String = "Walk")

    data class PathResult(
        val status: String,
        val waypoints: List<Waypoint>
    )

    private data class GridKey(val x: Int, val y: Int, val z: Int)
    private data class Node(val key: GridKey, val g: Float, val f: Float) : Comparable<Node> {
        override fun compareTo(other: Node): Int = f.compareTo(other.f)
    }

    fun computePath(
        place: RbxPlace,
        start: Vec3,
        finish: Vec3,
        agentRadius: Float = 2.0f,
        canJump: Boolean = true
    ): PathResult {
        val stepSize = max(3f, agentRadius * 2f).coerceIn(3f, 8f)
        val directDist = (finish - start).length()
        if (directDist < stepSize * 1.1f) {
            return PathResult("Success", listOf(Waypoint(start), Waypoint(finish)))
        }

        val collidables = place.allParts.filter { it.canCollide && it.anchored }

        fun toKey(p: Vec3): GridKey = GridKey(
            ((p.x - start.x) / stepSize).roundToInt(),
            ((p.y - start.y) / stepSize).roundToInt(),
            ((p.z - start.z) / stepSize).roundToInt()
        )

        fun toWorld(k: GridKey): Vec3 = Vec3(
            start.x + k.x * stepSize,
            start.y + k.y * stepSize,
            start.z + k.z * stepSize
        )

        fun isBlocked(worldPos: Vec3): Boolean {
            for (part in collidables) {
                val local = part.cframe.pointToObjectSpace(worldPos)
                val half = part.size * 0.5f
                if (abs(local.x) < half.x + agentRadius * 0.7f &&
                    abs(local.y) < half.y + 1.5f &&
                    abs(local.z) < half.z + agentRadius * 0.7f
                ) {
                    return true
                }
            }
            return false
        }

        val startKey = GridKey(0, 0, 0)
        val goalKey = toKey(finish)

        val open = PriorityQueue<Node>()
        val gScore = HashMap<GridKey, Float>()
        val cameFrom = HashMap<GridKey, GridKey>()
        val closed = HashSet<GridKey>()

        fun heuristic(a: GridKey, b: GridKey): Float {
            val dx = (a.x - b.x).toFloat()
            val dy = (a.y - b.y).toFloat()
            val dz = (a.z - b.z).toFloat()
            return sqrt(dx * dx + dy * dy + dz * dz)
        }

        gScore[startKey] = 0f
        open.add(Node(startKey, 0f, heuristic(startKey, goalKey)))

        val dirs = buildList {
            for (dx in -1..1) {
                for (dz in -1..1) {
                    for (dy in if (canJump) -1..1 else 0..0) {
                        if (dx == 0 && dy == 0 && dz == 0) continue
                        add(Triple(dx, dy, dz))
                    }
                }
            }
        }

        var reached: GridKey? = null
        var iterations = 0
        val maxIterations = 900

        while (open.isNotEmpty() && iterations < maxIterations) {
            iterations++
            val current = open.poll()!!
            if (current.key == goalKey || heuristic(current.key, goalKey) <= 1.5f) {
                reached = current.key
                break
            }
            if (!closed.add(current.key)) continue

            for ((dx, dy, dz) in dirs) {
                val neighbor = GridKey(current.key.x + dx, current.key.y + dy, current.key.z + dz)
                if (neighbor in closed) continue
                // Bound search space around start/finish
                if (abs(neighbor.x) > 36 || abs(neighbor.z) > 36 || abs(neighbor.y) > 16) continue

                val worldPt = toWorld(neighbor)
                if (neighbor != goalKey && isBlocked(worldPt)) continue

                val stepCost = sqrt((dx * dx + dy * dy + dz * dz).toFloat()) + if (dy > 0) 0.5f else 0f
                val tentativeG = (gScore[current.key] ?: Float.MAX_VALUE) + stepCost
                if (tentativeG < (gScore[neighbor] ?: Float.MAX_VALUE)) {
                    cameFrom[neighbor] = current.key
                    gScore[neighbor] = tentativeG
                    open.add(Node(neighbor, tentativeG, tentativeG + heuristic(neighbor, goalKey)))
                }
            }
        }

        if (reached == null) {
            // Fallback straight-line waypoints if obstacle layout prevented grid path
            val mid = start + (finish - start) * 0.5f + Vec3(0f, 1.5f, 0f)
            return PathResult("NoPath", listOf(Waypoint(start), Waypoint(mid), Waypoint(finish)))
        }

        val keys = ArrayList<GridKey>()
        var cur: GridKey? = reached
        while (cur != null) {
            keys.add(cur)
            cur = cameFrom[cur]
        }
        keys.reverse()

        val waypoints = ArrayList<Waypoint>(keys.size + 1)
        var prevY = start.y
        for (k in keys) {
            val wp = toWorld(k)
            val action = if (wp.y > prevY + stepSize * 0.45f) "Jump" else "Walk"
            waypoints.add(Waypoint(wp, action))
            prevY = wp.y
        }
        if ((waypoints.lastOrNull()?.position?.minus(finish)?.length() ?: 999f) > 0.5f) {
            waypoints.add(Waypoint(finish, if (finish.y > prevY + 1.5f) "Jump" else "Walk"))
        }
        return PathResult("Success", waypoints)
    }
}

/**
 * Pure-Kotlin HttpService utilities (JSONEncode, JSONDecode, GenerateGUID, UrlEncode).
 */
object LuauHttpService {
    fun generateGuid(wrapInCurlyBraces: Boolean = true): String {
        val uuid = java.util.UUID.randomUUID().toString().uppercase()
        return if (wrapInCurlyBraces) "{$uuid}" else uuid
    }

    fun urlEncode(s: String): String =
        java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    fun jsonEncode(v: Any?): String = when (v) {
        null -> "null"
        is Boolean -> v.toString()
        is Number -> {
            val d = v.toDouble()
            if (d.isNaN() || d.isInfinite()) "null"
            else if (d % 1.0 == 0.0 && kotlin.math.abs(d) < 1e15) d.toLong().toString()
            else d.toString()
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
                    } else append(ch)
                }
            }
            append('"')
        }
        is Map<*, *> -> {
            val n = v.size
            val isArray = n > 0 && (1..n).all { idx -> v.containsKey(idx.toDouble()) }
            if (isArray) {
                (1..n).joinToString(prefix = "[", postfix = "]", separator = ",") { idx ->
                    jsonEncode(v[idx.toDouble()])
                }
            } else {
                v.entries.filter { it.key != null }.joinToString(prefix = "{", postfix = "}", separator = ",") { (k, item) ->
                    "${jsonEncode(k.toString())}:${jsonEncode(item)}"
                }
            }
        }
        else -> jsonEncode(v.toString())
    }

    fun jsonDecode(text: String): Any? = JsonDecoder(text).readValue()

    private class JsonDecoder(private val s: String) {
        private var i = 0
        private fun skipWs() { while (i < s.length && s[i].isWhitespace()) i++ }

        fun readValue(): Any? {
            skipWs()
            if (i >= s.length) throw IllegalArgumentException("Unexpected end of JSON")
            return when (s[i]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()
                't' -> if (s.startsWith("true", i)) { i += 4; true } else throw IllegalArgumentException("Invalid JSON literal")
                'f' -> if (s.startsWith("false", i)) { i += 5; false } else throw IllegalArgumentException("Invalid JSON literal")
                'n' -> if (s.startsWith("null", i)) { i += 4; null } else throw IllegalArgumentException("Invalid JSON literal")
                else -> readNumber()
            }
        }

        private fun readObject(): MutableMap<Any?, Any?> {
            val map = LinkedHashMap<Any?, Any?>()
            i++ // '{'
            skipWs()
            if (i < s.length && s[i] == '}') { i++; return map }
            while (i < s.length) {
                skipWs()
                val key = readString()
                skipWs()
                if (i >= s.length || s[i] != ':') throw IllegalArgumentException("Expected ':' in JSON object")
                i++
                map[key] = readValue()
                skipWs()
                if (i < s.length && s[i] == ',') i++
                else if (i < s.length && s[i] == '}') { i++; break }
                else throw IllegalArgumentException("Malformed JSON object")
            }
            return map
        }

        private fun readArray(): MutableMap<Any?, Any?> {
            val map = LinkedHashMap<Any?, Any?>()
            i++ // '['
            skipWs()
            if (i < s.length && s[i] == ']') { i++; return map }
            var idx = 1
            while (i < s.length) {
                map[idx.toDouble()] = readValue()
                idx++
                skipWs()
                if (i < s.length && s[i] == ',') i++
                else if (i < s.length && s[i] == ']') { i++; break }
                else throw IllegalArgumentException("Malformed JSON array")
            }
            return map
        }

        private fun readString(): String {
            if (i >= s.length || s[i] != '"') throw IllegalArgumentException("Expected string")
            i++
            val sb = StringBuilder()
            while (i < s.length) {
                val ch = s[i++]
                if (ch == '"') return sb.toString()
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
            throw IllegalArgumentException("Unterminated JSON string")
        }

        private fun readNumber(): Double {
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] in "-+.eE")) i++
            return s.substring(start, i).toDoubleOrNull()
                ?: throw IllegalArgumentException("Invalid JSON number")
        }
    }
}

/**
 * Classic 3D Perlin noise matching Roblox `math.noise(x, y, z)`.
 */
object LuauPerlinNoise {
    private val p = IntArray(512).also { arr ->
        val perm = intArrayOf(
            151,160,137,91,90,15,131,13,201,95,96,53,194,233,7,225,140,36,103,30,69,142,8,99,37,240,21,10,23,
            190,6,148,247,120,234,75,0,26,197,62,94,252,219,203,117,35,11,32,57,177,33,88,237,149,56,87,174,20,
            125,136,171,168,68,175,74,165,71,134,139,48,27,166,77,146,158,231,83,111,229,122,60,211,133,230,220,
            105,92,41,55,46,245,40,244,102,143,54,65,25,63,161,1,216,80,73,209,76,132,187,208,89,18,169,200,196,
            135,130,116,188,159,86,164,100,109,198,173,186,3,64,52,217,226,250,124,123,5,202,38,147,118,126,255,
            82,85,212,207,206,59,227,47,16,58,17,182,189,28,42,223,183,170,213,119,248,152,2,44,154,163,70,221,
            153,101,155,167,43,172,9,129,22,39,253,19,98,108,110,79,113,224,232,178,185,112,104,218,246,97,228,
            251,34,242,193,238,210,144,12,191,179,162,241,81,51,145,235,249,14,239,107,49,192,214,31,181,199,106,
            157,184,84,204,176,115,121,50,45,127,4,150,254,138,236,205,93,222,114,67,29,24,72,243,141,128,195,78,
            66,215,61,156,180
        )
        for (i in 0 until 256) {
            arr[i] = perm[i]
            arr[i + 256] = perm[i]
        }
    }

    private fun fade(t: Double): Double = t * t * t * (t * (t * 6.0 - 15.0) + 10.0)
    private fun lerp(t: Double, a: Double, b: Double): Double = a + t * (b - a)
    private fun grad(hash: Int, x: Double, y: Double, z: Double): Double {
        val h = hash and 15
        val u = if (h < 8) x else y
        val v = if (h < 4) y else if (h == 12 || h == 14) x else z
        return (if ((h and 1) == 0) u else -u) + (if ((h and 2) == 0) v else -v)
    }

    fun noise(xIn: Double, yIn: Double = 0.0, zIn: Double = 0.0): Double {
        val xi = floor(xIn).toInt() and 255
        val yi = floor(yIn).toInt() and 255
        val zi = floor(zIn).toInt() and 255
        val x = xIn - floor(xIn)
        val y = yIn - floor(yIn)
        val z = zIn - floor(zIn)
        val u = fade(x)
        val v = fade(y)
        val w = fade(z)
        val a = p[xi] + yi; val aa = p[a] + zi; val ab = p[a + 1] + zi
        val b = p[xi + 1] + yi; val ba = p[b] + zi; val bb = p[b + 1] + zi
        return lerp(
            w,
            lerp(v, lerp(u, grad(p[aa], x, y, z), grad(p[ba], x - 1, y, z)), lerp(u, grad(p[ab], x, y - 1, z), grad(p[bb], x - 1, y - 1, z))),
            lerp(v, lerp(u, grad(p[aa + 1], x, y, z - 1), grad(p[ba + 1], x - 1, y, z - 1)), lerp(u, grad(p[ab + 1], x, y - 1, z - 1), grad(p[bb + 1], x - 1, y - 1, z - 1)))
        )
    }
}

/**
 * Spatial overlap queries for Workspace:GetPartBoundsInBox and Workspace:GetPartsInPart.
 */
object LuauSpatialQuery {

    private fun obbOverlapsObb(cfA: CFrame, sizeA: Vec3, cfB: CFrame, sizeB: Vec3): Boolean {
        val hA = sizeA * 0.5f
        val hB = sizeB * 0.5f
        val axesA = arrayOf(cfA.rightVector, cfA.upVector, -cfA.lookVector)
        val axesB = arrayOf(cfB.rightVector, cfB.upVector, -cfB.lookVector)
        val d = cfB.position - cfA.position

        fun testAxis(axis: Vec3): Boolean {
            if (axis.lengthSq() < 1e-6f) return true
            val n = axis.normalized()
            val projA = abs(n.dot(axesA[0])) * hA.x + abs(n.dot(axesA[1])) * hA.y + abs(n.dot(axesA[2])) * hA.z
            val projB = abs(n.dot(axesB[0])) * hB.x + abs(n.dot(axesB[1])) * hB.y + abs(n.dot(axesB[2])) * hB.z
            return abs(d.dot(n)) <= projA + projB
        }

        for (ax in axesA) if (!testAxis(ax)) return false
        for (ax in axesB) if (!testAxis(ax)) return false
        for (a in axesA) {
            for (b in axesB) {
                if (!testAxis(a.cross(b))) return false
            }
        }
        return true
    }

    private fun sphereOverlapsObb(center: Vec3, radius: Float, boxCf: CFrame, boxSize: Vec3): Boolean {
        val local = boxCf.pointToObjectSpace(center)
        val h = boxSize * 0.5f
        val cx = local.x.coerceIn(-h.x, h.x)
        val cy = local.y.coerceIn(-h.y, h.y)
        val cz = local.z.coerceIn(-h.z, h.z)
        return (local - Vec3(cx, cy, cz)).lengthSq() <= radius * radius + 1e-5f
    }

    private fun wedgeOverlapsObb(wedgeCf: CFrame, wedgeSize: Vec3, boxCf: CFrame, boxSize: Vec3): Boolean {
        if (!obbOverlapsObb(wedgeCf, wedgeSize, boxCf, boxSize)) return false
        // Additional exact separating axis test along the wedge's sloped ramp plane
        val slopeLocal = Vec3(0f, wedgeSize.z, -wedgeSize.y).normalized()
        val slopeWorld = wedgeCf.vectorToWorldSpace(slopeLocal).normalized()
        val hB = boxSize * 0.5f
        val projB = abs(slopeWorld.dot(boxCf.rightVector)) * hB.x +
            abs(slopeWorld.dot(boxCf.upVector)) * hB.y +
            abs(slopeWorld.dot(-boxCf.lookVector)) * hB.z
        val distCenter = (boxCf.position - wedgeCf.position).dot(slopeWorld)
        // Wedge stays at slopeWorld · (p - wedgeCenter) <= 0
        if (distCenter - projB > 1e-4f) return false
        return true
    }

    private fun cylinderOverlapsObb(cylCf: CFrame, cylSize: Vec3, boxCf: CFrame, boxSize: Vec3): Boolean {
        if (!obbOverlapsObb(cylCf, cylSize, boxCf, boxSize)) return false
        val hx = cylSize.x * 0.5f
        val r = kotlin.math.min(cylSize.y, cylSize.z) * 0.5f
        // Sample capsule-like axis along cylinder's local X axis against box OBB
        val steps = 5
        for (i in 0..steps) {
            val fx = -hx + (i.toFloat() / steps) * (hx * 2f)
            val worldPt = cylCf.pointToWorldSpace(Vec3(fx, 0f, 0f))
            if (sphereOverlapsObb(worldPt, r, boxCf, boxSize)) return true
        }
        return false
    }

    private fun boxOverlapsPart(boxCf: CFrame, boxSize: Vec3, part: RbxInstance): Boolean =
        when (part.shape) {
            com.example.rbx.model.PartShape.Ball -> {
                val r = kotlin.math.min(part.size.x, kotlin.math.min(part.size.y, part.size.z)) * 0.5f
                sphereOverlapsObb(part.cframe.position, r, boxCf, boxSize)
            }
            com.example.rbx.model.PartShape.Cylinder -> cylinderOverlapsObb(part.cframe, part.size, boxCf, boxSize)
            com.example.rbx.model.PartShape.Wedge -> wedgeOverlapsObb(part.cframe, part.size, boxCf, boxSize)
            else -> obbOverlapsObb(boxCf, boxSize, part.cframe, part.size)
        }

    private fun partOverlapsPart(a: RbxInstance, b: RbxInstance): Boolean {
        if (a.shape == com.example.rbx.model.PartShape.Ball && b.shape == com.example.rbx.model.PartShape.Ball) {
            val rA = kotlin.math.min(a.size.x, kotlin.math.min(a.size.y, a.size.z)) * 0.5f
            val rB = kotlin.math.min(b.size.x, kotlin.math.min(b.size.y, b.size.z)) * 0.5f
            return (a.cframe.position - b.cframe.position).lengthSq() <= (rA + rB) * (rA + rB) + 1e-5f
        }
        return boxOverlapsPart(a.cframe, a.size, b) && boxOverlapsPart(b.cframe, b.size, a)
    }

    private fun sphereOverlapsPart(center: Vec3, radius: Float, part: RbxInstance): Boolean =
        when (part.shape) {
            com.example.rbx.model.PartShape.Ball -> {
                val r = kotlin.math.min(part.size.x, kotlin.math.min(part.size.y, part.size.z)) * 0.5f
                (center - part.cframe.position).lengthSq() <= (r + radius) * (r + radius) + 1e-5f
            }
            else -> sphereOverlapsObb(center, radius, part.cframe, part.size)
        }

    fun getPartBoundsInBox(
        place: RbxPlace,
        boxCFrame: CFrame,
        boxSize: Vec3,
        filterList: List<RbxInstance> = emptyList(),
        isInclude: Boolean = false,
        maxParts: Int = 0,
        collisionGroup: String = "Default"
    ): List<RbxInstance> {
        val results = mutableListOf<RbxInstance>()
        for (part in place.allParts) {
            if (part.name == "TerrainVoxel" && part.parent?.className == "Terrain" && place.terrainVoxelEngine.hasVoxels) continue
            if (!part.canQuery && !isInclude) continue
            if (!place.areCollisionGroupsCollidable(collisionGroup, part.collisionGroup)) continue
            val matched = filterList.any { root -> part === root || part.isDescendantOf(root) }
            if (isInclude && !matched) continue
            if (!isInclude && matched) continue

            if (boxOverlapsPart(boxCFrame, boxSize, part)) {
                results.add(part)
                if (maxParts > 0 && results.size >= maxParts) break
            }
        }
        return results
    }

    fun getPartBoundsInRadius(
        place: RbxPlace,
        position: Vec3,
        radius: Float,
        filterList: List<RbxInstance> = emptyList(),
        isInclude: Boolean = false,
        maxParts: Int = 0,
        collisionGroup: String = "Default"
    ): List<RbxInstance> {
        val r = radius.coerceAtLeast(0f)
        val results = mutableListOf<RbxInstance>()
        for (part in place.allParts) {
            if (part.name == "TerrainVoxel" && part.parent?.className == "Terrain" && place.terrainVoxelEngine.hasVoxels) continue
            if (!part.canQuery && !isInclude) continue
            if (!place.areCollisionGroupsCollidable(collisionGroup, part.collisionGroup)) continue
            val matched = filterList.any { root -> part === root || part.isDescendantOf(root) }
            if (isInclude && !matched) continue
            if (!isInclude && matched) continue

            if (sphereOverlapsPart(position, r, part)) {
                results.add(part)
                if (maxParts > 0 && results.size >= maxParts) break
            }
        }
        return results
    }

    fun getPartsInPart(
        place: RbxPlace,
        sourcePart: RbxInstance,
        filterList: List<RbxInstance> = emptyList(),
        isInclude: Boolean = false,
        maxParts: Int = 0,
        collisionGroup: String? = null
    ): List<RbxInstance> {
        val queryGroup = collisionGroup ?: sourcePart.collisionGroup
        val results = mutableListOf<RbxInstance>()
        for (part in place.allParts) {
            if (part === sourcePart) continue
            if (part.name == "TerrainVoxel" && part.parent?.className == "Terrain" && place.terrainVoxelEngine.hasVoxels) continue
            if (!part.canQuery && !isInclude) continue
            if (!place.areCollisionGroupsCollidable(queryGroup, part.collisionGroup)) continue
            val matched = filterList.any { root -> part === root || part.isDescendantOf(root) }
            if (isInclude && !matched) continue
            if (!isInclude && matched) continue

            if (partOverlapsPart(sourcePart, part)) {
                results.add(part)
                if (maxParts > 0 && results.size >= maxParts) break
            }
        }
        return results
    }
}

