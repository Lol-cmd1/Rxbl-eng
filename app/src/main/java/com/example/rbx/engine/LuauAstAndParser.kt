package com.example.rbx.engine

import com.example.rbx.model.Color3
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.UDim2
import com.example.rbx.model.Vec3
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Job
import java.util.Locale
import java.util.TimeZone
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.math.abs

data class ConsoleEntry(
    val id: Long,
    val level: Level,
    val source: String,
    val message: String
) {
    enum class Level { INFO, WARN, ERROR }
}

data class UnimplementedApiStat(
    val apiKey: String,
    val count: Int,
    val sampleScript: String,
    val sampleLine: Int
)

class LuauScriptError(
    val scriptName: String,
    val line: Int,
    val stackTraceLines: List<String>,
    val rawMessage: String,
    cause: Throwable? = null
) : RuntimeException(
    buildString {
        if (line > 0) append("$scriptName:$line: ") else append("$scriptName: ")
        append(rawMessage)
        if (stackTraceLines.size > 1) {
            append("\nStack Begin")
            for (frame in stackTraceLines) {
                append("\n  ").append(frame)
            }
            append("\nStack End")
        }
    },
    cause
)

data class BoundContextAction(
    val name: String,
    var title: String,
    val createTouchButton: Boolean,
    var position: UDim2? = null,
    val callback: suspend (List<Any?>) -> Any?
)

internal enum class ScriptRunContext { Server, Client }

internal data class CallFrame(
    val scriptName: String,
    val funcName: String,
    var line: Int
)

internal class LuauCallContext(
    val scriptName: String,
    val runContext: ScriptRunContext = ScriptRunContext.Server,
    val frames: ArrayDeque<CallFrame> = ArrayDeque()
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<LuauCallContext>
    val currentLine: Int get() = frames.lastOrNull()?.line ?: 0
    fun formatStackTrace(): List<String> = frames.asReversed().map { f ->
        val loc = if (f.line > 0) "${f.scriptName}:${f.line}" else f.scriptName
        if (f.funcName.isNotEmpty()) "$loc in ${f.funcName}" else loc
    }
}

internal data class RbxEnumItem(val enumType: String, val name: String, val value: Int) {
    override fun toString(): String = "Enum.$enumType.$name"
}

internal class SignalEntry(
    val fn: suspend (List<Any?>) -> Any?,
    val once: Boolean = false,
    var active: Boolean = true,
    val scriptName: String = "",
    val runContext: ScriptRunContext = ScriptRunContext.Server
)

internal class ConnectionProxy(
    private val entry: SignalEntry,
    private val backing: MutableList<SignalEntry>
) {
    val connected: Boolean get() = entry.active
    fun disconnect() {
        entry.active = false
        backing.remove(entry)
    }
}

internal data class WaitForChildEntry(
    val childName: String,
    val cont: CancellableContinuation<RbxInstance?>
)

internal data class NpcMoveState(
    val humanoid: RbxInstance,
    val model: RbxInstance,
    val targetPoint: Vec3,
    val walkToPart: RbxInstance?,
    val localOffset: Vec3,
    var elapsed: Float = 0f,
    var walkCycle: Float = 0f,
    var lastState: String = "Idle"
)

internal class CoroutineProxy(val fn: Any?, var job: Job? = null) {
    var status: String = "suspended"
    var callerCont: CancellableContinuation<List<Any?>>? = null
    var yieldCont: CancellableContinuation<List<Any?>>? = null
}

internal class TaskHandle(var job: Job? = null)

internal class Env(val parent: Env? = null, slotCount: Int = 0) {
    val root: Env = parent?.root ?: this
    val vars: HashMap<String, Any?>? = if (parent == null) HashMap(64) else null
    var slots: Array<Any?> = if (slotCount > 0) arrayOfNulls(slotCount) else EMPTY_SLOTS
    var varargs: List<Any?>? = null

    fun getGlobal(name: String): Any? = root.vars?.get(name)

    fun setGlobal(name: String, value: Any?) {
        root.vars?.set(name, value)
    }

    fun lookupVarargs(): List<Any?> = varargs ?: parent?.lookupVarargs() ?: emptyList()

    fun getSlot(depth: Int, slot: Int): Any? {
        var cur = this
        var d = depth
        while (d > 0) {
            cur = cur.parent ?: return null
            d--
        }
        return cur.slots[slot]
    }

    fun setSlot(depth: Int, slot: Int, value: Any?) {
        var cur = this
        var d = depth
        while (d > 0) {
            cur = cur.parent ?: return
            d--
        }
        cur.slots[slot] = value
    }

    fun defineLocal(name: String, value: Any?) {
        root.vars?.set(name, value)
    }

    companion object {
        val EMPTY_SLOTS = emptyArray<Any?>()
    }
}

internal data class ScriptFn(
    val params: List<String>,
    val hasVarargs: Boolean,
    val body: List<Stmt>,
    val closure: Env,
    val name: String = "<anonymous>",
    val defLine: Int = 0,
    val scriptName: String = "",
    val slotCount: Int = params.size
)

internal class NativeFn(val fn: suspend (List<Any?>) -> Any?)
internal data class MultiReturn(val values: List<Any?>)

internal class BreakException : RuntimeException()
internal class ContinueException : RuntimeException()
internal class ReturnException(val value: Any?) : RuntimeException()

internal enum class BinOp(val symbol: String, val metaName: String?) {
    ADD("+", "__add"),
    SUB("-", "__sub"),
    MUL("*", "__mul"),
    DIV("/", "__div"),
    IDIV("//", "__idiv"),
    MOD("%", "__mod"),
    POW("^", "__pow"),
    CONCAT("..", "__concat"),
    EQ("==", "__eq"),
    NEQ("~=", "__eq"),
    LT("<", "__lt"),
    LTE("<=", "__le"),
    GT(">", "__lt"),
    GTE(">=", "__le"),
    AND("and", null),
    OR("or", null);

    companion object {
        fun fromSymbol(s: String): BinOp? = when (s) {
            "+" -> ADD
            "-" -> SUB
            "*" -> MUL
            "/" -> DIV
            "//" -> IDIV
            "%" -> MOD
            "^" -> POW
            ".." -> CONCAT
            "==" -> EQ
            "~=" -> NEQ
            "<" -> LT
            "<=" -> LTE
            ">" -> GT
            ">=" -> GTE
            "and" -> AND
            "or" -> OR
            else -> null
        }
    }
}

internal enum class UnaryOp(val symbol: String) {
    NEG("-"),
    NOT("not"),
    LEN("#");

    companion object {
        fun fromSymbol(s: String): UnaryOp? = when (s) {
            "-" -> NEG
            "not" -> NOT
            "#" -> LEN
            else -> null
        }
    }
}

internal class IfBranch(val cond: Expr, val body: List<Stmt>, var slotCount: Int = 0)

internal sealed interface Stmt {
    val line: Int
    data class NoOp(override val line: Int = 0) : Stmt
    class DoBlock(val body: List<Stmt>, override val line: Int = 0) : Stmt {
        var slotCount: Int = 0
    }
    class LocalAssign(val names: List<String>, val values: List<Expr>, override val line: Int = 0) : Stmt {
        var slots: IntArray = IntArray(names.size)
    }
    data class Assign(val targets: List<Expr>, val values: List<Expr>, override val line: Int = 0) : Stmt
    data class CompoundAssign(val target: Expr, val op: BinOp, val value: Expr, override val line: Int = 0) : Stmt
    data class ExprStmt(val expr: Expr, override val line: Int = 0) : Stmt
    class If(val branches: List<IfBranch>, val elseBody: List<Stmt>?, override val line: Int = 0) : Stmt {
        var elseSlotCount: Int = 0
    }
    class While(val cond: Expr, val body: List<Stmt>, override val line: Int = 0) : Stmt {
        var slotCount: Int = 0
        var capturesLocals: Boolean = false
    }
    class RepeatUntil(val body: List<Stmt>, val cond: Expr, override val line: Int = 0) : Stmt {
        var slotCount: Int = 0
        var capturesLocals: Boolean = false
    }
    class ForNum(val varName: String, val start: Expr, val stop: Expr, val step: Expr?, val body: List<Stmt>, override val line: Int = 0) : Stmt {
        var slotCount: Int = 1
        var capturesLocals: Boolean = false
    }
    class ForIn(val vars: List<String>, val iterExprs: List<Expr>, val body: List<Stmt>, override val line: Int = 0) : Stmt {
        var slotCount: Int = vars.size
        var capturesLocals: Boolean = false
    }
    class FuncDef(val target: Expr, val params: List<String>, val hasVarargs: Boolean, val body: List<Stmt>, val isLocal: Boolean, override val line: Int = 0) : Stmt {
        var localSlot: Int = -1
        var bodySlotCount: Int = params.size
    }
    data class Return(val exprs: List<Expr>, override val line: Int = 0) : Stmt
    data class Break(override val line: Int = 0) : Stmt
    data class Continue(override val line: Int = 0) : Stmt
}

internal sealed interface Expr {
    val line: Int
    data class Lit(val value: Any?, override val line: Int = 0) : Expr
    class Ident(val name: String, override val line: Int = 0) : Expr {
        var depth: Int = -1
        var slot: Int = -1
    }
    data class Varargs(override val line: Int = 0) : Expr
    data class TableLit(val entries: List<Pair<Expr?, Expr>>, override val line: Int = 0) : Expr
    data class Field(val obj: Expr, val name: String, override val line: Int = 0) : Expr
    data class Index(val obj: Expr, val index: Expr, override val line: Int = 0) : Expr
    data class Call(val fn: Expr, val args: List<Expr>, override val line: Int = 0) : Expr
    data class MethodCall(val obj: Expr, val name: String, val args: List<Expr>, override val line: Int = 0) : Expr
    data class Binary(val op: BinOp, val left: Expr, val right: Expr, override val line: Int = 0) : Expr
    data class Unary(val op: UnaryOp, val expr: Expr, override val line: Int = 0) : Expr
    class Lambda(val params: List<String>, val hasVarargs: Boolean, val body: List<Stmt>, override val line: Int = 0) : Expr {
        var slotCount: Int = params.size
    }
    data class IfExpr(val branches: List<Pair<Expr, Expr>>, val elseExpr: Expr, override val line: Int = 0) : Expr
    data class InterpString(val parts: List<Expr>, override val line: Int = 0) : Expr
}

internal object Resolver {
    private class Scope(
        val parent: Scope?,
        val isFunctionBoundary: Boolean = false
    ) {
        private val names = HashMap<String, Int>()
        var slotCount: Int = 0
        var hasCapturedVars: Boolean = false

        fun declare(name: String): Int {
            val s = slotCount++
            names[name] = s
            return s
        }

        fun resolve(ident: Expr.Ident) {
            var cur: Scope? = this
            var depth = 0
            var crossedFn = false
            while (cur != null) {
                val slot = cur.names[ident.name]
                if (slot != null) {
                    if (crossedFn) cur.hasCapturedVars = true
                    ident.depth = depth
                    ident.slot = slot
                    return
                }
                if (cur.isFunctionBoundary) crossedFn = true
                cur = cur.parent
                depth++
            }
            ident.depth = -1
            ident.slot = -1
        }
    }

    private fun hasImmediateLocals(stmts: List<Stmt>): Boolean {
        for (i in stmts.indices) {
            val s = stmts[i]
            if (s is Stmt.LocalAssign) return true
            if (s is Stmt.FuncDef && s.isLocal && s.target is Expr.Ident) return true
        }
        return false
    }

    fun resolveBlock(stmts: List<Stmt>): Int {
        val rootScope = Scope(null, isFunctionBoundary = true)
        resolveStmts(stmts, rootScope)
        return rootScope.slotCount
    }

    private fun resolveStmts(stmts: List<Stmt>, scope: Scope) {
        for (i in stmts.indices) {
            when (val s = stmts[i]) {
                is Stmt.NoOp, is Stmt.Break, is Stmt.Continue -> Unit
                is Stmt.DoBlock -> {
                    if (hasImmediateLocals(s.body)) {
                        val cs = Scope(scope)
                        resolveStmts(s.body, cs)
                        s.slotCount = cs.slotCount
                    } else {
                        s.slotCount = 0
                        resolveStmts(s.body, scope)
                    }
                }
                is Stmt.LocalAssign -> {
                    for (v in s.values) resolveExpr(v, scope)
                    val slots = IntArray(s.names.size)
                    for (nIdx in s.names.indices) {
                        slots[nIdx] = scope.declare(s.names[nIdx])
                    }
                    s.slots = slots
                }
                is Stmt.Assign -> {
                    for (v in s.values) resolveExpr(v, scope)
                    for (t in s.targets) resolveExpr(t, scope)
                }
                is Stmt.CompoundAssign -> {
                    resolveExpr(s.target, scope)
                    resolveExpr(s.value, scope)
                }
                is Stmt.ExprStmt -> resolveExpr(s.expr, scope)
                is Stmt.If -> {
                    for (br in s.branches) {
                        resolveExpr(br.cond, scope)
                        if (hasImmediateLocals(br.body)) {
                            val cs = Scope(scope)
                            resolveStmts(br.body, cs)
                            br.slotCount = cs.slotCount
                        } else {
                            br.slotCount = 0
                            resolveStmts(br.body, scope)
                        }
                    }
                    val eb = s.elseBody
                    if (eb != null) {
                        if (hasImmediateLocals(eb)) {
                            val cs = Scope(scope)
                            resolveStmts(eb, cs)
                            s.elseSlotCount = cs.slotCount
                        } else {
                            s.elseSlotCount = 0
                            resolveStmts(eb, scope)
                        }
                    }
                }
                is Stmt.While -> {
                    resolveExpr(s.cond, scope)
                    if (hasImmediateLocals(s.body)) {
                        val cs = Scope(scope)
                        resolveStmts(s.body, cs)
                        s.slotCount = cs.slotCount
                        s.capturesLocals = cs.hasCapturedVars
                    } else {
                        s.slotCount = 0
                        s.capturesLocals = false
                        resolveStmts(s.body, scope)
                    }
                }
                is Stmt.RepeatUntil -> {
                    if (hasImmediateLocals(s.body)) {
                        val cs = Scope(scope)
                        resolveStmts(s.body, cs)
                        resolveExpr(s.cond, cs)
                        s.slotCount = cs.slotCount
                        s.capturesLocals = cs.hasCapturedVars
                    } else {
                        s.slotCount = 0
                        s.capturesLocals = false
                        resolveStmts(s.body, scope)
                        resolveExpr(s.cond, scope)
                    }
                }
                is Stmt.ForNum -> {
                    resolveExpr(s.start, scope)
                    resolveExpr(s.stop, scope)
                    s.step?.let { resolveExpr(it, scope) }
                    val loopScope = Scope(scope)
                    loopScope.declare(s.varName)
                    resolveStmts(s.body, loopScope)
                    s.slotCount = loopScope.slotCount
                    s.capturesLocals = loopScope.hasCapturedVars
                }
                is Stmt.ForIn -> {
                    for (e in s.iterExprs) resolveExpr(e, scope)
                    val loopScope = Scope(scope)
                    for (v in s.vars) loopScope.declare(v)
                    resolveStmts(s.body, loopScope)
                    s.slotCount = loopScope.slotCount
                    s.capturesLocals = loopScope.hasCapturedVars
                }
                is Stmt.FuncDef -> {
                    if (s.isLocal && s.target is Expr.Ident) {
                        s.localSlot = scope.declare(s.target.name)
                    } else {
                        resolveExpr(s.target, scope)
                    }
                    val fnScope = Scope(scope, isFunctionBoundary = true)
                    for (p in s.params) fnScope.declare(p)
                    resolveStmts(s.body, fnScope)
                    s.bodySlotCount = fnScope.slotCount
                }
                is Stmt.Return -> {
                    for (e in s.exprs) resolveExpr(e, scope)
                }
            }
        }
    }

    private fun resolveExpr(expr: Expr, scope: Scope) {
        when (expr) {
            is Expr.Lit, is Expr.Varargs -> Unit
            is Expr.Ident -> scope.resolve(expr)
            is Expr.TableLit -> {
                for ((k, v) in expr.entries) {
                    if (k != null) resolveExpr(k, scope)
                    resolveExpr(v, scope)
                }
            }
            is Expr.Field -> resolveExpr(expr.obj, scope)
            is Expr.Index -> {
                resolveExpr(expr.obj, scope)
                resolveExpr(expr.index, scope)
            }
            is Expr.Call -> {
                resolveExpr(expr.fn, scope)
                for (a in expr.args) resolveExpr(a, scope)
            }
            is Expr.MethodCall -> {
                resolveExpr(expr.obj, scope)
                for (a in expr.args) resolveExpr(a, scope)
            }
            is Expr.Binary -> {
                resolveExpr(expr.left, scope)
                resolveExpr(expr.right, scope)
            }
            is Expr.Unary -> resolveExpr(expr.expr, scope)
            is Expr.Lambda -> {
                val fnScope = Scope(scope, isFunctionBoundary = true)
                for (p in expr.params) fnScope.declare(p)
                resolveStmts(expr.body, fnScope)
                expr.slotCount = fnScope.slotCount
            }
            is Expr.IfExpr -> {
                for ((c, v) in expr.branches) {
                    resolveExpr(c, scope)
                    resolveExpr(v, scope)
                }
                resolveExpr(expr.elseExpr, scope)
            }
            is Expr.InterpString -> {
                for (p in expr.parts) resolveExpr(p, scope)
            }
        }
    }
}

internal fun funcTargetName(target: Expr): String = when (target) {
    is Expr.Ident -> target.name
    is Expr.Field -> "${funcTargetName(target.obj)}.${target.name}"
    else -> "<fn>"
}

internal fun isTruthy(v: Any?): Boolean = v != null && v != false

internal fun luaToString(v: Any?): String = when (v) {
    null -> "nil"
    is MultiReturn -> luaToString(v.values.firstOrNull())
    is Double -> if (v % 1.0 == 0.0 && abs(v) < 1e12) v.toLong().toString() else v.toString()
    is Vec3 -> "${v.x}, ${v.y}, ${v.z}"
    is Color3 -> "${(v.r * 255).toInt()}, ${(v.g * 255).toInt()}, ${(v.b * 255).toInt()}"
    is RbxInstance -> v.name
    else -> v.toString()
}

internal fun luaArrayLen(tbl: Map<*, *>): Int {
    var i = 1
    while (tbl.containsKey(i.toDouble()) && tbl[i.toDouble()] != null) i++
    return i - 1
}

internal fun buildDateTable(millis: Long, utc: Boolean): MutableMap<Any?, Any?> {
    val cal = java.util.Calendar.getInstance(
        if (utc) TimeZone.getTimeZone("UTC") else TimeZone.getDefault(),
        Locale.US
    )
    cal.timeInMillis = millis
    return mutableMapOf<Any?, Any?>(
        "year" to cal.get(java.util.Calendar.YEAR).toDouble(),
        "month" to (cal.get(java.util.Calendar.MONTH) + 1).toDouble(),
        "day" to cal.get(java.util.Calendar.DAY_OF_MONTH).toDouble(),
        "hour" to cal.get(java.util.Calendar.HOUR_OF_DAY).toDouble(),
        "min" to cal.get(java.util.Calendar.MINUTE).toDouble(),
        "sec" to cal.get(java.util.Calendar.SECOND).toDouble(),
        "wday" to cal.get(java.util.Calendar.DAY_OF_WEEK).toDouble(),
        "yday" to cal.get(java.util.Calendar.DAY_OF_YEAR).toDouble(),
        "isdst" to (cal.get(java.util.Calendar.DST_OFFSET) != 0)
    )
}

internal val THREE_CHAR_OPS = setOf("...", "//=", "..=")
internal val TWO_CHAR_OPS = setOf("==", "~=", "<=", ">=", "..", "+=", "-=", "*=", "/=", "//", "%=", "^=", "::", "->")
internal val SINGLE_CHAR_OPS = charArrayOf('+', '-', '*', '/', '%', '^', '#', '<', '>', '=')
internal val COMPARE_OPS = setOf("==", "~=", "<", "<=", ">", ">=")
internal val MUL_DIV_OPS = setOf("*", "/", "//", "%")
internal val UNARY_OPS = setOf("-", "not", "#")

internal enum class TokType {
    IDENT, NUMBER, STRING, INTERP, OP, PUNCT, EOF
}

internal data class Token(
    val type: TokType,
    val text: String,
    val interpSegs: List<Pair<Boolean, String>> = emptyList(),
    val line: Int = 1
)

internal class Lexer(private val src: String, private val startLine: Int = 1) {
    private var pos = 0
    private var line = startLine

    private fun matchLongBracketOpen(at: Int): Int? {
        if (at >= src.length || src[at] != '[') return null
        var p = at + 1
        var eqCount = 0
        while (p < src.length && src[p] == '=') {
            eqCount++
            p++
        }
        return if (p < src.length && src[p] == '[') eqCount else null
    }

    private fun readLongBracket(startBracket: Int, eqCount: Int): String {
        var p = startBracket + 2 + eqCount
        if (p < src.length && src[p] == '\r') p++
        if (p < src.length && src[p] == '\n') p++
        val closeMarker = "]" + "=".repeat(eqCount) + "]"
        val endIdx = src.indexOf(closeMarker, p)
        val newPos = if (endIdx >= 0) endIdx + closeMarker.length else src.length
        for (k in startBracket until newPos) {
            if (src[k] == '\n') line++
        }
        pos = newPos
        return if (endIdx >= 0) src.substring(p, endIdx) else src.substring(p)
    }

    private fun appendEscapedChar(sb: StringBuilder) {
        pos++
        if (pos >= src.length) return
        when (src[pos]) {
            'n' -> sb.append('\n')
            't' -> sb.append('\t')
            'r' -> sb.append('\r')
            'a' -> sb.append('\u0007')
            'b' -> sb.append('\b')
            'f' -> sb.append('\u000C')
            '\n' -> {
                line++
                sb.append('\n')
            }
            'z' -> {
                while (pos + 1 < src.length && src[pos + 1].isWhitespace()) {
                    pos++
                    if (src[pos] == '\n') line++
                }
            }
            'u' -> {
                if (pos + 1 < src.length && src[pos + 1] == '{') {
                    val closeBrace = src.indexOf('}', pos + 2)
                    if (closeBrace > pos + 2) {
                        val cp = src.substring(pos + 2, closeBrace).toIntOrNull(16)
                        if (cp != null && Character.isValidCodePoint(cp)) {
                            sb.append(String(Character.toChars(cp)))
                            pos = closeBrace
                        } else {
                            sb.append('u')
                        }
                    } else {
                        sb.append('u')
                    }
                } else {
                    sb.append('u')
                }
            }
            'x' -> if (pos + 2 < src.length) {
                val hex = src.substring(pos + 1, pos + 3).toIntOrNull(16)
                if (hex != null) {
                    sb.append(hex.toChar())
                    pos += 2
                } else sb.append('x')
            } else sb.append('x')
            in '0'..'9' -> {
                var digits = src[pos].toString()
                if (pos + 1 < src.length && src[pos + 1] in '0'..'9') {
                    digits += src[++pos]
                    if (pos + 1 < src.length && src[pos + 1] in '0'..'9') {
                        digits += src[++pos]
                    }
                }
                sb.append((digits.toIntOrNull() ?: 0).toChar())
            }
            else -> sb.append(src[pos])
        }
        pos++
    }

    fun tokenize(): List<Token> {
        val out = ArrayList<Token>()
        while (pos < src.length) {
            val c = src[pos]
            if (c.isWhitespace()) {
                if (c == '\n') line++
                pos++; continue
            }
            if (c == '-' && pos + 1 < src.length && src[pos + 1] == '-') {
                pos += 2
                val eqCount = matchLongBracketOpen(pos)
                if (eqCount != null) {
                    readLongBracket(pos, eqCount)
                } else {
                    while (pos < src.length && src[pos] != '\n') pos++
                }
                continue
            }
            val tokLine = line
            if (c == '[') {
                val eqCount = matchLongBracketOpen(pos)
                if (eqCount != null) {
                    out.add(Token(TokType.STRING, readLongBracket(pos, eqCount), line = tokLine))
                    continue
                }
            }
            if (c == '`') {
                pos++
                val segs = mutableListOf<Pair<Boolean, String>>()
                val sb = StringBuilder()
                while (pos < src.length && src[pos] != '`') {
                    if (src[pos] == '\\' && pos + 1 < src.length) {
                        appendEscapedChar(sb)
                    } else if (src[pos] == '{') {
                        if (sb.isNotEmpty()) {
                            segs.add(false to sb.toString())
                            sb.clear()
                        }
                        pos++
                        val codeStart = pos
                        var depth = 1
                        var inQ: Char? = null
                        while (pos < src.length && depth > 0) {
                            val ch = src[pos]
                            if (ch == '\n') line++
                            if (inQ != null) {
                                if (ch == '\\' && pos + 1 < src.length) {
                                    pos++
                                    if (src[pos] == '\n') line++
                                } else if (ch == inQ) {
                                    inQ = null
                                }
                            } else {
                                when (ch) {
                                    '"', '\'' -> inQ = ch
                                    '{' -> depth++
                                    '}' -> depth--
                                }
                            }
                            if (depth > 0) pos++
                        }
                        val exprCode = src.substring(codeStart, pos)
                        if (pos < src.length && src[pos] == '}') pos++
                        segs.add(true to exprCode)
                    } else {
                        if (src[pos] == '\n') line++
                        sb.append(src[pos])
                        pos++
                    }
                }
                if (pos < src.length && src[pos] == '`') pos++
                if (sb.isNotEmpty()) segs.add(false to sb.toString())
                out.add(Token(TokType.INTERP, "", segs, line = tokLine))
                continue
            }
            if (c == '"' || c == '\'') {
                val quote = c
                pos++
                val sb = StringBuilder()
                while (pos < src.length && src[pos] != quote) {
                    if (src[pos] == '\\' && pos + 1 < src.length) {
                        appendEscapedChar(sb)
                    } else {
                        if (src[pos] == '\n') line++
                        sb.append(src[pos])
                        pos++
                    }
                }
                if (pos < src.length) pos++
                out.add(Token(TokType.STRING, sb.toString(), line = tokLine))
                continue
            }
            if (c.isDigit() || (c == '.' && pos + 1 < src.length && src[pos + 1].isDigit())) {
                val start = pos
                if (c == '0' && pos + 1 < src.length && (src[pos + 1] == 'x' || src[pos + 1] == 'X')) {
                    pos += 2
                    while (pos < src.length && (src[pos].isDigit() || src[pos] in 'a'..'f' || src[pos] in 'A'..'F' || src[pos] == '_')) {
                        pos++
                    }
                } else if (c == '0' && pos + 1 < src.length && (src[pos + 1] == 'b' || src[pos + 1] == 'B')) {
                    pos += 2
                    while (pos < src.length && (src[pos] == '0' || src[pos] == '1' || src[pos] == '_')) {
                        pos++
                    }
                } else {
                    while (pos < src.length && (src[pos].isDigit() || src[pos] == '.' || src[pos] == '_')) {
                        pos++
                    }
                    if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                        pos++
                        if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                        while (pos < src.length && (src[pos].isDigit() || src[pos] == '_')) pos++
                    }
                }
                out.add(Token(TokType.NUMBER, src.substring(start, pos).replace("_", ""), line = tokLine))
                continue
            }
            if (c.isLetter() || c == '_') {
                val start = pos
                while (pos < src.length && (src[pos].isLetterOrDigit() || src[pos] == '_')) pos++
                out.add(Token(TokType.IDENT, src.substring(start, pos), line = tokLine))
                continue
            }
            val three = if (pos + 2 < src.length) src.substring(pos, pos + 3) else ""
            if (three in THREE_CHAR_OPS) {
                out.add(Token(TokType.OP, three, line = tokLine))
                pos += 3
                continue
            }
            val two = if (pos + 1 < src.length) src.substring(pos, pos + 2) else ""
            if (two in TWO_CHAR_OPS) {
                out.add(Token(TokType.OP, two, line = tokLine))
                pos += 2
                continue
            }
            if (c in SINGLE_CHAR_OPS) {
                out.add(Token(TokType.OP, c.toString(), line = tokLine))
                pos++
                continue
            }
            out.add(Token(TokType.PUNCT, c.toString(), line = tokLine))
            pos++
        }
        out.add(Token(TokType.EOF, "", line = line))
        return out
    }
}

internal data class FuncBody(val params: List<String>, val hasVarargs: Boolean, val body: List<Stmt>)

internal class Parser(
    private val tokens: List<Token>,
    private val scriptName: String = ""
) {
    private var idx = 0

    private fun peek(offset: Int = 0): Token = tokens.getOrElse(idx + offset) { tokens.last() }
    private fun next(): Token {
        val t = tokens.getOrElse(idx) { tokens.last() }
        if (idx < tokens.size) idx++
        return t
    }
    private fun Token.isSym(s: String): Boolean =
        type != TokType.STRING && type != TokType.INTERP && text == s

    private fun Token.isSymIn(set: Set<String>): Boolean =
        type != TokType.STRING && type != TokType.INTERP && text in set

    private fun match(text: String): Boolean {
        if (peek().isSym(text)) {
            next(); return true
        }
        return false
    }

    private fun skipBalanced(open: String, close: String) {
        if (!match(open)) return
        var depth = 1
        while (depth > 0 && peek().type != TokType.EOF) {
            val tk = next()
            if (tk.isSym(open)) depth++ else if (tk.isSym(close)) depth--
        }
    }

    private fun skipGenericParams() {
        if (!peek().isSym("<")) return
        next()
        var depth = 1
        while (depth > 0 && peek().type != TokType.EOF) {
            val tk = next()
            if (tk.isSym("<")) depth++ else if (tk.isSym(">")) depth--
        }
    }

    private fun skipTypeAtom() {
        val t = peek()
        when {
            t.isSym("typeof") && peek(1).isSym("(") -> {
                next()
                skipBalanced("(", ")")
            }
            t.isSym("<") -> {
                skipGenericParams()
                if (peek().isSym("(")) {
                    skipBalanced("(", ")")
                    if (match("->")) skipTypeExpr()
                }
            }
            t.isSym("(") -> {
                skipBalanced("(", ")")
                if (match("->")) skipTypeExpr()
            }
            t.isSym("{") -> skipBalanced("{", "}")
            t.isSym("...") -> {
                next()
                if (!peek().isSymIn(setOf(")", ",", ">", "=", "->", "|", "&", ";")) && peek().type != TokType.EOF) {
                    skipTypeAtom()
                }
            }
            t.type == TokType.IDENT || t.type == TokType.STRING -> {
                next()
                while (match(".")) {
                    if (peek().type == TokType.IDENT) next()
                }
                if (peek().isSym("<")) skipGenericParams()
            }
            else -> {}
        }
        while (match("?")) {}
    }

    private fun skipTypeExpr() {
        while (peek().isSym("|") || peek().isSym("&")) next()
        skipTypeAtom()
        while (peek().isSym("|") || peek().isSym("&") || peek().isSym("->")) {
            next()
            skipTypeAtom()
        }
    }

    private fun parseTypedVarName(): String {
        val name = next().text
        if (match(":")) skipTypeExpr()
        return name
    }

    fun parseBlock(stopWords: Set<String> = emptySet()): List<Stmt> {
        val stmts = mutableListOf<Stmt>()
        while (peek().type != TokType.EOF && !peek().isSymIn(stopWords)) {
            if (match(";")) continue
            try {
                stmts.add(parseStatement())
            } catch (e: LuauScriptError) {
                throw e
            } catch (e: Exception) {
                throw LuauScriptError(
                    scriptName = scriptName.ifEmpty { "Script" },
                    line = peek().line,
                    stackTraceLines = emptyList(),
                    rawMessage = e.message ?: "Syntax error",
                    cause = e
                )
            }
        }
        return stmts
    }

    private fun parseStatement(): Stmt {
        val t = peek()
        val stmtLine = t.line
        return when {
            t.isSym("export") && peek(1).isSym("type") -> {
                next(); next()
                if (peek().type == TokType.IDENT) next()
                skipGenericParams()
                if (match("=")) skipTypeExpr()
                Stmt.NoOp(stmtLine)
            }
            t.isSym("type") && peek(1).type == TokType.IDENT && !peek(1).isSymIn(setOf("and", "or", "then", "do", "end")) -> {
                next()
                next()
                skipGenericParams()
                if (match("=")) skipTypeExpr()
                Stmt.NoOp(stmtLine)
            }
            t.isSym("local") -> {
                next()
                if (match("function")) {
                    val nameTok = next()
                    skipGenericParams()
                    val fb = parseFuncBody()
                    Stmt.FuncDef(Expr.Ident(nameTok.text, nameTok.line), fb.params, fb.hasVarargs, fb.body, isLocal = true, line = stmtLine)
                } else {
                    val names = mutableListOf(parseTypedVarName())
                    while (match(",")) names.add(parseTypedVarName())
                    val vals = if (match("=")) parseExprList() else emptyList()
                    Stmt.LocalAssign(names, vals, stmtLine)
                }
            }
            t.isSym("function") -> {
                next()
                val firstTok = next()
                var target: Expr = Expr.Ident(firstTok.text, firstTok.line)
                var hasColon = false
                while (true) {
                    if (match(".")) {
                        val fld = next()
                        target = Expr.Field(target, fld.text, fld.line)
                    } else if (match(":")) {
                        hasColon = true
                        val fld = next()
                        target = Expr.Field(target, fld.text, fld.line)
                    } else break
                }
                skipGenericParams()
                val fb = parseFuncBody()
                val params = if (hasColon) listOf("self") + fb.params else fb.params
                Stmt.FuncDef(target, params, fb.hasVarargs, fb.body, isLocal = false, line = stmtLine)
            }
            t.isSym("do") -> {
                next()
                val body = parseBlock(setOf("end"))
                match("end")
                Stmt.DoBlock(body, stmtLine)
            }
            t.isSym("if") -> {
                next()
                val branches = mutableListOf<IfBranch>()
                val cond = parseExpr()
                match("then")
                branches.add(IfBranch(cond, parseBlock(setOf("elseif", "else", "end"))))
                while (match("elseif")) {
                    val ec = parseExpr()
                    match("then")
                    branches.add(IfBranch(ec, parseBlock(setOf("elseif", "else", "end"))))
                }
                val elseBody = if (match("else")) parseBlock(setOf("end")) else null
                match("end")
                Stmt.If(branches, elseBody, stmtLine)
            }
            t.isSym("while") -> {
                next()
                val cond = parseExpr()
                match("do")
                val body = parseBlock(setOf("end"))
                match("end")
                Stmt.While(cond, body, stmtLine)
            }
            t.isSym("repeat") -> {
                next()
                val body = parseBlock(setOf("until"))
                match("until")
                val cond = parseExpr()
                Stmt.RepeatUntil(body, cond, stmtLine)
            }
            t.isSym("for") -> {
                next()
                val firstVar = parseTypedVarName()
                if (match("=")) {
                    val start = parseExpr()
                    match(",")
                    val stop = parseExpr()
                    val step = if (match(",")) parseExpr() else null
                    match("do")
                    val body = parseBlock(setOf("end"))
                    match("end")
                    Stmt.ForNum(firstVar, start, stop, step, body, stmtLine)
                } else {
                    val vars = mutableListOf(firstVar)
                    while (match(",")) vars.add(parseTypedVarName())
                    match("in")
                    val iterExprs = parseExprList()
                    match("do")
                    val body = parseBlock(setOf("end"))
                    match("end")
                    Stmt.ForIn(vars, iterExprs, body, stmtLine)
                }
            }
            t.isSym("return") -> {
                next()
                val exprs = if (peek().isSymIn(setOf("end", "else", "elseif", "until", ";")) || peek().type == TokType.EOF) {
                    emptyList()
                } else {
                    parseExprList()
                }
                Stmt.Return(exprs, stmtLine)
            }
            t.isSym("break") -> {
                next()
                Stmt.Break(stmtLine)
            }
            t.isSym("continue") && !peek(1).isSymIn(
                setOf("=", ",", ".", ":", "[", "(", "+=", "-=", "*=", "/=", "//=", "..=", "%=", "^=")
            ) -> {
                next()
                Stmt.Continue(stmtLine)
            }
            else -> {
                val expr = parseSuffixedExpr()
                val opTok = peek()
                when {
                    opTok.isSym("=") -> {
                        next()
                        Stmt.Assign(listOf(expr), parseExprList(), stmtLine)
                    }
                    opTok.isSym(",") -> {
                        val targets = mutableListOf(expr)
                        while (match(",")) targets.add(parseSuffixedExpr())
                        match("=")
                        Stmt.Assign(targets, parseExprList(), stmtLine)
                    }
                    opTok.isSymIn(setOf("+=", "-=", "*=", "/=", "//=", "..=", "%=", "^=")) -> {
                        val tok = next().text
                        val op = BinOp.fromSymbol(tok.dropLast(1)) ?: BinOp.ADD
                        Stmt.CompoundAssign(expr, op, parseExpr(), stmtLine)
                    }
                    else -> Stmt.ExprStmt(expr, stmtLine)
                }
            }
        }
    }

    private fun parseFuncBody(): FuncBody {
        match("(")
        val params = mutableListOf<String>()
        var hasVarargs = false
        while (!peek().isSym(")") && peek().type != TokType.EOF) {
            if (match("...")) {
                hasVarargs = true
                if (match(":")) skipTypeExpr()
                match(",")
                break
            }
            val p = parseTypedVarName()
            if (p != ",") params.add(p)
            if (!match(",")) break
        }
        match(")")
        if (match(":")) skipTypeExpr()
        val body = parseBlock(setOf("end"))
        match("end")
        return FuncBody(params, hasVarargs, body)
    }

    private fun parseExprList(): List<Expr> {
        val list = mutableListOf(parseExpr())
        while (match(",")) list.add(parseExpr())
        return list
    }

    private fun parseExpr(): Expr {
        val t = peek()
        if (t.isSym("if")) {
            next()
            val branches = mutableListOf<Pair<Expr, Expr>>()
            val c0 = parseExpr()
            match("then")
            val v0 = parseExpr()
            branches.add(c0 to v0)
            while (match("elseif")) {
                val ce = parseExpr()
                match("then")
                val ve = parseExpr()
                branches.add(ce to ve)
            }
            match("else")
            val ve = parseExpr()
            return Expr.IfExpr(branches, ve, t.line)
        }
        return parseOr()
    }

    private fun parseOr(): Expr {
        var left = parseAnd()
        while (peek().isSym("or")) {
            val opTok = next()
            left = Expr.Binary(BinOp.OR, left, parseAnd(), opTok.line)
        }
        return left
    }

    private fun parseAnd(): Expr {
        var left = parseCompare()
        while (peek().isSym("and")) {
            val opTok = next()
            left = Expr.Binary(BinOp.AND, left, parseCompare(), opTok.line)
        }
        return left
    }

    private fun parseCompare(): Expr {
        var left = parseConcat()
        while (peek().isSymIn(COMPARE_OPS)) {
            val opTok = next()
            left = Expr.Binary(BinOp.fromSymbol(opTok.text) ?: BinOp.EQ, left, parseConcat(), opTok.line)
        }
        return left
    }

    private fun parseConcat(): Expr {
        var left = parseAddSub()
        while (peek().isSym("..")) {
            val opTok = next()
            left = Expr.Binary(BinOp.CONCAT, left, parseAddSub(), opTok.line)
        }
        return left
    }

    private fun parseAddSub(): Expr {
        var left = parseMulDiv()
        while (peek().isSym("+") || peek().isSym("-")) {
            val opTok = next()
            val binOp = if (opTok.text == "+") BinOp.ADD else BinOp.SUB
            left = Expr.Binary(binOp, left, parseMulDiv(), opTok.line)
        }
        return left
    }

    private fun parseMulDiv(): Expr {
        var left = parseUnary()
        while (peek().isSymIn(MUL_DIV_OPS)) {
            val opTok = next()
            left = Expr.Binary(BinOp.fromSymbol(opTok.text) ?: BinOp.MUL, left, parseUnary(), opTok.line)
        }
        return left
    }

    private fun parseUnary(): Expr {
        if (peek().isSymIn(UNARY_OPS)) {
            val opTok = next()
            return Expr.Unary(UnaryOp.fromSymbol(opTok.text) ?: UnaryOp.NOT, parseUnary(), opTok.line)
        }
        return parsePower()
    }

    private fun parsePower(): Expr {
        var left = parseSuffixedExpr()
        if (peek().isSym("^")) {
            val opTok = next()
            left = Expr.Binary(BinOp.POW, left, parseUnary(), opTok.line)
        }
        return left
    }

    private fun parseSuffixedExpr(): Expr {
        var expr = parsePrimary()
        while (true) {
            val cur = peek()
            when {
                match(".") -> {
                    val fld = next()
                    expr = Expr.Field(expr, fld.text, fld.line)
                }
                match(":") -> {
                    val meth = next()
                    val args = parseCallArgs()
                    expr = Expr.MethodCall(expr, meth.text, args, meth.line)
                }
                match("[") -> {
                    val idxExpr = parseExpr()
                    match("]")
                    expr = Expr.Index(expr, idxExpr, cur.line)
                }
                cur.isSym("(") || cur.type == TokType.STRING || cur.isSym("{") -> {
                    expr = Expr.Call(expr, parseCallArgs(), cur.line)
                }
                match("::") -> skipTypeExpr()
                else -> break
            }
        }
        return expr
    }

    private fun parseCallArgs(): List<Expr> {
        val t = peek()
        if (t.type == TokType.STRING) {
            next()
            return listOf(Expr.Lit(t.text, t.line))
        }
        if (t.isSym("{")) {
            return listOf(parseTableLiteral())
        }
        match("(")
        val args = mutableListOf<Expr>()
        while (!peek().isSym(")") && peek().type != TokType.EOF) {
            args.add(parseExpr())
            if (!match(",")) break
        }
        match(")")
        return args
    }

    private fun parsePrimary(): Expr {
        val t = peek()
        return when {
            t.type == TokType.NUMBER -> {
                next()
                val num = when {
                    t.text.startsWith("0x", ignoreCase = true) ->
                        t.text.drop(2).toLongOrNull(16)?.toDouble() ?: 0.0
                    t.text.startsWith("0b", ignoreCase = true) ->
                        t.text.drop(2).toLongOrNull(2)?.toDouble() ?: 0.0
                    else -> t.text.toDoubleOrNull() ?: 0.0
                }
                Expr.Lit(num, t.line)
            }
            t.type == TokType.STRING -> {
                next()
                Expr.Lit(t.text, t.line)
            }
            t.type == TokType.INTERP -> {
                next()
                val parts = t.interpSegs.map { (isCode, text) ->
                    if (!isCode) Expr.Lit(text, t.line)
                    else Parser(Lexer(text, t.line).tokenize(), scriptName).parseExpr()
                }
                Expr.InterpString(parts, t.line)
            }
            t.text == "..." -> { next(); Expr.Varargs(t.line) }
            t.text == "true" -> { next(); Expr.Lit(true, t.line) }
            t.text == "false" -> { next(); Expr.Lit(false, t.line) }
            t.text == "nil" -> { next(); Expr.Lit(null, t.line) }
            t.text == "function" -> {
                next()
                skipGenericParams()
                val fb = parseFuncBody()
                Expr.Lambda(fb.params, fb.hasVarargs, fb.body, t.line)
            }
            t.text == "(" -> {
                next()
                val inner = parseExpr()
                match(")")
                inner
            }
            t.text == "{" -> parseTableLiteral()
            else -> {
                next()
                Expr.Ident(t.text, t.line)
            }
        }
    }

    private fun parseTableLiteral(): Expr {
        val openTok = peek()
        match("{")
        val entries = mutableListOf<Pair<Expr?, Expr>>()
        while (!peek().isSym("}") && peek().type != TokType.EOF) {
            if (peek().isSym("[")) {
                next()
                val key = parseExpr()
                match("]")
                match("=")
                entries.add(key to parseExpr())
            } else if (peek().type == TokType.IDENT && peek(1).isSym("=")) {
                val keyTok = next()
                val key = Expr.Lit(keyTok.text, keyTok.line)
                next()
                entries.add(key to parseExpr())
            } else {
                entries.add(null to parseExpr())
            }
            if (!match(",") && !match(";")) break
        }
        match("}")
        return Expr.TableLit(entries, openTok.line)
    }
}
