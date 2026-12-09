package com.example.rbx.engine

import com.example.rbx.model.CFrame
import com.example.rbx.model.UDim
import com.example.rbx.model.UDim2
import com.example.rbx.model.Vec2
import com.example.rbx.model.Vec3
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.coroutineContext
import kotlin.math.floor
import kotlin.math.pow

internal fun LuauRuntime.checkSyncBudget() {
    val ctr = opsCounterLocal.get()!!
    val ops = ++ctr.ops
    ctr.slice++
    if (ops > 2_500_000) {
        throw IllegalStateException("Script execution budget exceeded")
    }
}

internal suspend fun LuauRuntime.tickBudget(allowPreempt: Boolean = true) {
    val ctr = opsCounterLocal.get()!!
    val ops = ++ctr.ops
    val slice = ++ctr.slice
    if (allowPreempt && slice >= 40_000 && coroutineStack.isEmpty()) {
        ctr.slice = 0
        if (ctr.parallelDepth > 0) {
            kotlinx.coroutines.yield()
        } else {
            suspendCancellableCoroutine<Double> { cont ->
                synchronized(sleepLock) {
                    sleepQueue.add(LuauRuntime.WakeEntry(simTime + 0.001, cont))
                }
            }
        }
        return
    }
    if (ops > 2_500_000) {
        throw IllegalStateException("Script execution budget exceeded")
    }
}

internal suspend fun LuauRuntime.luaToStringMeta(v: Any?): String {
    if (v != null) {
        val fn = metatables[v]?.get("__tostring")
        if (fn != null) return callCallable(fn, listOf(v))?.toString() ?: ""
    }
    return luaToString(v)
}

internal suspend fun LuauRuntime.callCallable(callable: Any?, args: List<Any?>): Any? {
    return when (callable) {
        is NativeFn -> callable.fn(args)
        is LuauBytecodeClosure -> LuauBytecodeVm.executeClosure(callable, args, vmHost)
        is ScriptFn -> {
            val fnEnv = Env(callable.closure, callable.slotCount)
            for (i in callable.params.indices) {
                fnEnv.slots[i] = args.getOrNull(i)
            }
            if (callable.hasVarargs) {
                fnEnv.varargs = if (args.size > callable.params.size) args.drop(callable.params.size) else emptyList()
            }
            val ctx = coroutineContext[LuauCallContext]
            val fnScript = callable.scriptName.ifEmpty { ctx?.scriptName ?: "Script" }
            if (ctx != null) {
                ctx.frames.addLast(CallFrame(fnScript, callable.name, callable.defLine))
            }
            try {
                evalBlock(callable.body, fnEnv, ctx)
                null
            } catch (ret: ReturnException) {
                ret.value
            } finally {
                if (ctx != null) ctx.frames.removeLastOrNull()
            }
        }
        is Map<*, *> -> {
            val callMeta = metatables[callable]?.get("__call")
            if (callMeta != null) callCallable(callMeta, listOf(callable) + args) else null
        }
        else -> null
    }
}

internal fun LuauRuntime.unpackValues(exprs: List<Any?>): List<Any?> {
    if (exprs.isEmpty()) return emptyList()
    val out = ArrayList<Any?>(exprs.size)
    for (i in exprs.indices) {
        val v = exprs[i]
        if (i == exprs.lastIndex && v is MultiReturn) {
            out.addAll(v.values)
        } else if (v is MultiReturn) {
            out.add(v.values.firstOrNull())
        } else {
            out.add(v)
        }
    }
    return out
}

internal suspend fun LuauRuntime.evalExprList(exprs: List<Expr>, env: Env, ctx: LuauCallContext?): List<Any?> {
    val n = exprs.size
    if (n == 0) return emptyList()
    if (n == 1) {
        val v = evalExpr(exprs[0], env, ctx)
        return when (v) {
            is MultiReturn -> v.values
            else -> listOf(v)
        }
    }
    val out = ArrayList<Any?>(n)
    for (i in 0 until n) {
        val v = evalExpr(exprs[i], env, ctx)
        if (i == n - 1 && v is MultiReturn) {
            out.addAll(v.values)
        } else if (v is MultiReturn) {
            out.add(v.values.firstOrNull())
        } else {
            out.add(v)
        }
    }
    return out
}

internal fun readIdent(ident: Expr.Ident, env: Env): Any? = when (ident.depth) {
    0 -> env.slots[ident.slot]
    -1 -> env.root.vars?.get(ident.name)
    else -> env.getSlot(ident.depth, ident.slot)
}

internal fun writeIdent(ident: Expr.Ident, value: Any?, env: Env) {
    when (ident.depth) {
        0 -> env.slots[ident.slot] = value
        -1 -> env.root.vars?.set(ident.name, value)
        else -> env.setSlot(ident.depth, ident.slot, value)
    }
}

internal suspend fun LuauRuntime.evalBlock(
    stmts: List<Stmt>,
    env: Env,
    ctx: LuauCallContext?
) {
    for (sIdx in stmts.indices) {
        val s = stmts[sIdx]
        if (s.line > 0) ctx?.frames?.lastOrNull()?.line = s.line
        try {
            checkSyncBudget()
            when (s) {
                is Stmt.NoOp -> {}
                is Stmt.DoBlock -> {
                    val subEnv = if (s.slotCount > 0) Env(env, s.slotCount) else env
                    evalBlock(s.body, subEnv, ctx)
                }
                is Stmt.LocalAssign -> {
                    val slots = s.slots
                    val values = s.values
                    if (slots.size == 1 && values.size == 1) {
                        val raw = evalExpr(values[0], env, ctx)
                        env.slots[slots[0]] = if (raw is MultiReturn) raw.values.firstOrNull() else raw
                    } else {
                        val vals = evalExprList(values, env, ctx)
                        for (i in slots.indices) {
                            env.slots[slots[i]] = vals.getOrNull(i)
                        }
                    }
                }
                is Stmt.Assign -> {
                    val targets = s.targets
                    val values = s.values
                    if (targets.size == 1 && values.size == 1) {
                        val raw = evalExpr(values[0], env, ctx)
                        assignTarget(targets[0], if (raw is MultiReturn) raw.values.firstOrNull() else raw, env, ctx)
                    } else {
                        val vals = evalExprList(values, env, ctx)
                        for (i in targets.indices) {
                            assignTarget(targets[i], vals.getOrNull(i), env, ctx)
                        }
                    }
                }
                is Stmt.CompoundAssign -> {
                    when (val tgt = s.target) {
                        is Expr.Ident -> {
                            val cur = readIdent(tgt, env)
                            val rhs = evalExpr(s.value, env, ctx)
                            writeIdent(tgt, evalBinary(s.op, cur, rhs), env)
                        }
                        is Expr.Field -> {
                            val baseObj = evalExpr(tgt.obj, env, ctx)
                            val cur = getProperty(baseObj, tgt.name)
                            val rhs = evalExpr(s.value, env, ctx)
                            setProperty(baseObj, tgt.name, evalBinary(s.op, cur, rhs))
                        }
                        is Expr.Index -> {
                            val baseObj = evalExpr(tgt.obj, env, ctx)
                            val idxVal = evalExpr(tgt.index, env, ctx)
                            val cur = getProperty(baseObj, idxVal)
                            val rhs = evalExpr(s.value, env, ctx)
                            setProperty(baseObj, idxVal, evalBinary(s.op, cur, rhs))
                        }
                        else -> {
                            val cur = evalExpr(tgt, env, ctx)
                            val rhs = evalExpr(s.value, env, ctx)
                            assignTarget(tgt, evalBinary(s.op, cur, rhs), env, ctx)
                        }
                    }
                }
                is Stmt.ExprStmt -> evalExpr(s.expr, env, ctx)
                is Stmt.If -> {
                    var matched = false
                    for (bIdx in s.branches.indices) {
                        val br = s.branches[bIdx]
                        if (isTruthy(evalExpr(br.cond, env, ctx))) {
                            val subEnv = if (br.slotCount > 0) Env(env, br.slotCount) else env
                            evalBlock(br.body, subEnv, ctx)
                            matched = true
                            break
                        }
                    }
                    val eb = s.elseBody
                    if (!matched && eb != null) {
                        val subEnv = if (s.elseSlotCount > 0) Env(env, s.elseSlotCount) else env
                        evalBlock(eb, subEnv, ctx)
                    }
                }
                is Stmt.While -> {
                    val reusedEnv = if (s.slotCount > 0 && !s.capturesLocals) Env(env, s.slotCount) else null
                    while (isTruthy(evalExpr(s.cond, env, ctx))) {
                        tickBudget(allowPreempt = true)
                        val loopEnv = when {
                            s.slotCount == 0 -> env
                            reusedEnv != null -> {
                                java.util.Arrays.fill(reusedEnv.slots, null)
                                reusedEnv
                            }
                            else -> Env(env, s.slotCount)
                        }
                        try {
                            evalBlock(s.body, loopEnv, ctx)
                        } catch (_: ContinueException) {
                            continue
                        } catch (_: BreakException) {
                            break
                        }
                    }
                }
                is Stmt.RepeatUntil -> {
                    val reusedEnv = if (s.slotCount > 0 && !s.capturesLocals) Env(env, s.slotCount) else null
                    do {
                        tickBudget(allowPreempt = true)
                        val loopEnv = when {
                            s.slotCount == 0 -> env
                            reusedEnv != null -> {
                                java.util.Arrays.fill(reusedEnv.slots, null)
                                reusedEnv
                            }
                            else -> Env(env, s.slotCount)
                        }
                        try {
                            evalBlock(s.body, loopEnv, ctx)
                        } catch (_: ContinueException) {
                            // evaluate until condition inside loopEnv
                        } catch (_: BreakException) {
                            break
                        }
                    } while (!isTruthy(evalExpr(s.cond, loopEnv, ctx)))
                }
                is Stmt.ForNum -> {
                    val start = (evalExpr(s.start, env, ctx) as? Number)?.toDouble() ?: 0.0
                    val stop = (evalExpr(s.stop, env, ctx) as? Number)?.toDouble() ?: 0.0
                    val step = (s.step?.let { evalExpr(it, env, ctx) } as? Number)?.toDouble() ?: 1.0
                    val reusedEnv = if (!s.capturesLocals) Env(env, s.slotCount) else null
                    var i = start
                    while ((step > 0.0 && i <= stop) || (step < 0.0 && i >= stop)) {
                        tickBudget(allowPreempt = true)
                        val loopEnv = if (reusedEnv != null) {
                            if (s.slotCount > 1) {
                                java.util.Arrays.fill(reusedEnv.slots, 1, s.slotCount, null)
                            }
                            reusedEnv
                        } else {
                            Env(env, s.slotCount)
                        }
                        loopEnv.slots[0] = i
                        try {
                            evalBlock(s.body, loopEnv, ctx)
                        } catch (_: ContinueException) {
                            // proceed to increment
                        } catch (_: BreakException) {
                            break
                        }
                        i += step
                    }
                }
                is Stmt.ForIn -> {
                    var evaled = evalExprList(s.iterExprs, env, ctx)
                    var iter = evaled.getOrNull(0)
                    val iterMeta = if (iter != null) metatables[iter]?.get("__iter") else null
                    if (iterMeta != null) {
                        val metaRes = callCallable(iterMeta, listOf(iter))
                        evaled = if (metaRes is MultiReturn) metaRes.values else listOf(metaRes)
                        iter = evaled.getOrNull(0)
                    }
                    val nVars = s.vars.size
                    val reusedEnv = if (!s.capturesLocals) Env(env, s.slotCount) else null
                    if (iter is Map<*, *>) {
                        for ((k, v) in iter.entries.toList()) {
                            tickBudget(allowPreempt = true)
                            val loopEnv = if (reusedEnv != null) {
                                if (s.slotCount > nVars) {
                                    java.util.Arrays.fill(reusedEnv.slots, nVars, s.slotCount, null)
                                }
                                reusedEnv
                            } else {
                                Env(env, s.slotCount)
                            }
                            if (nVars > 0) loopEnv.slots[0] = k
                            if (nVars > 1) loopEnv.slots[1] = v
                            for (extra in 2 until nVars) loopEnv.slots[extra] = null
                            try {
                                evalBlock(s.body, loopEnv, ctx)
                            } catch (_: ContinueException) {
                                continue
                            } catch (_: BreakException) {
                                break
                            }
                        }
                    } else {
                        val state = evaled.getOrNull(1)
                        var controlVar = evaled.getOrNull(2)
                        while (true) {
                            tickBudget(allowPreempt = true)
                            val res = callCallable(iter, listOf(state, controlVar))
                            val pair = when (res) {
                                is MultiReturn -> res.values
                                is List<*> -> res
                                null -> break
                                else -> listOf(res)
                            }
                            if (pair.isEmpty() || pair[0] == null) break
                            controlVar = pair[0]
                            val loopEnv = if (reusedEnv != null) {
                                if (s.slotCount > nVars) {
                                    java.util.Arrays.fill(reusedEnv.slots, nVars, s.slotCount, null)
                                }
                                reusedEnv
                            } else {
                                Env(env, s.slotCount)
                            }
                            for (idx in 0 until nVars) {
                                loopEnv.slots[idx] = pair.getOrNull(idx)
                            }
                            try {
                                evalBlock(s.body, loopEnv, ctx)
                            } catch (_: ContinueException) {
                                continue
                            } catch (_: BreakException) {
                                break
                            }
                        }
                    }
                }
                is Stmt.FuncDef -> {
                    val fnName = funcTargetName(s.target)
                    val fn = ScriptFn(s.params, s.hasVarargs, s.body, env, fnName, s.line, ctx?.scriptName ?: "", s.bodySlotCount)
                    if (s.isLocal && s.localSlot >= 0) {
                        env.slots[s.localSlot] = fn
                    } else {
                        assignTarget(s.target, fn, env, ctx)
                    }
                }
                is Stmt.Return -> {
                    if (s.exprs.isEmpty()) throw ReturnException(null)
                    if (s.exprs.size == 1) {
                        throw ReturnException(evalExpr(s.exprs[0], env, ctx))
                    }
                    val evaled = evalExprList(s.exprs, env, ctx)
                    val finalRet = when (evaled.size) {
                        0 -> null
                        1 -> evaled[0]
                        else -> MultiReturn(evaled)
                    }
                    throw ReturnException(finalRet)
                }
                is Stmt.Break -> throw BreakException()
                is Stmt.Continue -> throw ContinueException()
            }
        } catch (e: BreakException) {
            throw e
        } catch (e: ContinueException) {
            throw e
        } catch (e: ReturnException) {
            throw e
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: LuauScriptError) {
            throw e
        } catch (e: Exception) {
            val scriptName = ctx?.scriptName ?: "Script"
            val errLine = if (s.line > 0) s.line else (ctx?.currentLine ?: 0)
            throw LuauScriptError(
                scriptName = scriptName,
                line = errLine,
                stackTraceLines = ctx?.formatStackTrace() ?: emptyList(),
                rawMessage = e.message ?: "Runtime error",
                cause = e
            )
        }
    }
}

internal suspend fun LuauRuntime.assignTarget(target: Expr, value: Any?, env: Env, ctx: LuauCallContext?) {
    when (target) {
        is Expr.Ident -> writeIdent(target, value, env)
        is Expr.Field -> setProperty(evalExpr(target.obj, env, ctx), target.name, value)
        is Expr.Index -> setProperty(evalExpr(target.obj, env, ctx), evalExpr(target.index, env, ctx), value)
        else -> {}
    }
}

internal suspend fun LuauRuntime.evalExpr(expr: Expr, env: Env, ctx: LuauCallContext?): Any? {
    if (expr.line > 0) ctx?.frames?.lastOrNull()?.line = expr.line
    return when (expr) {
        is Expr.Lit -> expr.value
        is Expr.Ident -> readIdent(expr, env)
        is Expr.Varargs -> {
            val va = env.lookupVarargs()
            when (va.size) {
                0 -> null
                1 -> va[0]
                else -> MultiReturn(va)
            }
        }
        is Expr.Lambda -> ScriptFn(expr.params, expr.hasVarargs, expr.body, env, "<lambda>", expr.line, ctx?.scriptName ?: "", expr.slotCount)
        is Expr.TableLit -> {
            val map = mutableMapOf<Any?, Any?>()
            var arrIdx = 1
            for (i in expr.entries.indices) {
                val (kExpr, vExpr) = expr.entries[i]
                val v = evalExpr(vExpr, env, ctx)
                if (kExpr == null) {
                    if (i == expr.entries.lastIndex && v is MultiReturn) {
                        for (item in v.values) {
                            map[(arrIdx++).toDouble()] = item
                        }
                    } else {
                        map[(arrIdx++).toDouble()] = if (v is MultiReturn) v.values.firstOrNull() else v
                    }
                } else {
                    map[evalExpr(kExpr, env, ctx)] = if (v is MultiReturn) v.values.firstOrNull() else v
                }
            }
            map
        }
        is Expr.Field -> getProperty(evalExpr(expr.obj, env, ctx), expr.name)
        is Expr.Index -> getProperty(evalExpr(expr.obj, env, ctx), evalExpr(expr.index, env, ctx))
        is Expr.Call -> {
            checkSyncBudget()
            val fn = evalExpr(expr.fn, env, ctx)
            val args = evalExprList(expr.args, env, ctx)
            callCallable(fn, args)
        }
        is Expr.MethodCall -> {
            checkSyncBudget()
            val obj = evalExpr(expr.obj, env, ctx)
            val fn = getProperty(obj, expr.name)
            val args = evalExprList(expr.args, env, ctx)
            if (fn is ScriptFn || (fn is Map<*, *> && metatables[fn]?.get("__call") != null)) {
                val callArgs = ArrayList<Any?>(args.size + 1)
                callArgs.add(obj)
                callArgs.addAll(args)
                callCallable(fn, callArgs)
            } else {
                callCallable(fn, args)
            }
        }
        is Expr.IfExpr -> {
            for ((cond, valExpr) in expr.branches) {
                if (isTruthy(evalExpr(cond, env, ctx))) return evalExpr(valExpr, env, ctx)
            }
            evalExpr(expr.elseExpr, env, ctx)
        }
        is Expr.InterpString -> buildString {
            for (part in expr.parts) {
                append(luaToStringMeta(evalExpr(part, env, ctx)))
            }
        }
        is Expr.Unary -> {
            val v = evalExpr(expr.expr, env, ctx)
            when (expr.op) {
                UnaryOp.NEG -> {
                    if (v is Double) -v
                    else {
                        val unm = if (v != null && metatables.isNotEmpty()) metatables[v]?.get("__unm") else null
                        if (unm != null) callCallable(unm, listOf(v))
                        else when (v) {
                            is Number -> -v.toDouble()
                            is Vec3 -> -v
                            else -> 0.0
                        }
                    }
                }
                UnaryOp.NOT -> !isTruthy(v)
                UnaryOp.LEN -> when (v) {
                    is String -> v.length.toDouble()
                    is LuauBuffer -> v.size.toDouble()
                    else -> {
                        val lenFn = if (v != null && metatables.isNotEmpty()) metatables[v]?.get("__len") else null
                        if (lenFn != null) callCallable(lenFn, listOf(v))
                        else if (v is Map<*, *>) luaArrayLen(v).toDouble()
                        else 0.0
                    }
                }
            }
        }
        is Expr.Binary -> {
            when (expr.op) {
                BinOp.AND -> {
                    val l = evalExpr(expr.left, env, ctx)
                    if (!isTruthy(l)) l else evalExpr(expr.right, env, ctx)
                }
                BinOp.OR -> {
                    val l = evalExpr(expr.left, env, ctx)
                    if (isTruthy(l)) l else evalExpr(expr.right, env, ctx)
                }
                else -> {
                    val l = evalExpr(expr.left, env, ctx)
                    val r = evalExpr(expr.right, env, ctx)
                    evalBinary(expr.op, l, r)
                }
            }
        }
    }
}

internal suspend fun LuauRuntime.evalBinary(op: BinOp, l: Any?, r: Any?): Any? {
    if (l is Double && r is Double) {
        return when (op) {
            BinOp.ADD -> l + r
            BinOp.SUB -> l - r
            BinOp.MUL -> l * r
            BinOp.DIV -> if (r == 0.0) 0.0 else l / r
            BinOp.IDIV -> if (r == 0.0) 0.0 else floor(l / r)
            BinOp.MOD -> if (r == 0.0) 0.0 else l % r
            BinOp.POW -> l.pow(r)
            BinOp.EQ -> l == r
            BinOp.NEQ -> l != r
            BinOp.LT -> l < r
            BinOp.LTE -> l <= r
            BinOp.GT -> l > r
            BinOp.GTE -> l >= r
            BinOp.CONCAT -> luaToString(l) + luaToString(r)
            BinOp.AND, BinOp.OR -> l
        }
    }
    val metaOp = op.metaName
    if (metaOp != null && op != BinOp.EQ && op != BinOp.NEQ && op != BinOp.LT && op != BinOp.LTE && op != BinOp.GT && op != BinOp.GTE) {
        if (metatables.isNotEmpty() && (l != null || r != null)) {
            val metaFn = (l?.let { metatables[it]?.get(metaOp) }) ?: (r?.let { metatables[it]?.get(metaOp) })
            if (metaFn != null) return callCallable(metaFn, listOf(l, r))
        }
    }
    return when (op) {
        BinOp.EQ, BinOp.NEQ -> {
            val eqFn = if (metatables.isNotEmpty() && l is Map<*, *> && r is Map<*, *>) {
                metatables[l]?.get("__eq") ?: metatables[r]?.get("__eq")
            } else null
            val eqRes = if (eqFn != null) isTruthy(callCallable(eqFn, listOf(l, r))) else (l == r)
            if (op == BinOp.EQ) eqRes else !eqRes
        }
        BinOp.LT, BinOp.LTE, BinOp.GT, BinOp.GTE -> {
            val swap = op == BinOp.GT || op == BinOp.GTE
            val lhs = if (swap) r else l
            val rhs = if (swap) l else r
            val isLt = op == BinOp.LT || op == BinOp.GT
            if (metatables.isNotEmpty()) {
                val metaKey = if (isLt) "__lt" else "__le"
                val mFn = (lhs?.let { metatables[it]?.get(metaKey) }) ?: (rhs?.let { metatables[it]?.get(metaKey) })
                if (mFn != null) return isTruthy(callCallable(mFn, listOf(lhs, rhs)))
            }
            if (lhs is String && rhs is String) {
                val cmp = lhs.compareTo(rhs)
                return if (isLt) cmp < 0 else cmp <= 0
            }
            val a = (lhs as? Number)?.toDouble() ?: 0.0
            val b = (rhs as? Number)?.toDouble() ?: 0.0
            if (isLt) a < b else a <= b
        }
        BinOp.ADD -> when {
            l is Number && r is Number -> l.toDouble() + r.toDouble()
            l is Vec3 && r is Vec3 -> l + r
            l is Vec2 && r is Vec2 -> l + r
            l is UDim2 && r is UDim2 -> l + r
            l is UDim && r is UDim -> UDim(l.scale + r.scale, l.offset + r.offset)
            l is CFrame && r is Vec3 -> l.copy(position = l.position + r)
            else -> 0.0
        }
        BinOp.SUB -> when {
            l is Number && r is Number -> l.toDouble() - r.toDouble()
            l is Vec3 && r is Vec3 -> l - r
            l is Vec2 && r is Vec2 -> l - r
            l is UDim2 && r is UDim2 -> l - r
            l is UDim && r is UDim -> UDim(l.scale - r.scale, l.offset - r.offset)
            l is CFrame && r is Vec3 -> l.copy(position = l.position - r)
            else -> 0.0
        }
        BinOp.MUL -> when {
            l is Number && r is Number -> l.toDouble() * r.toDouble()
            l is Vec3 && r is Number -> l * r.toFloat()
            l is Number && r is Vec3 -> r * l.toFloat()
            l is Vec2 && r is Number -> l * r.toFloat()
            l is Number && r is Vec2 -> r * l.toFloat()
            l is CFrame && r is CFrame -> l * r
            l is CFrame && r is Vec3 -> l.pointToWorldSpace(r)
            else -> 0.0
        }
        BinOp.DIV -> when {
            l is Number && r is Number -> {
                val d = r.toDouble()
                if (d == 0.0) 0.0 else l.toDouble() / d
            }
            l is Vec3 && r is Number -> l / r.toFloat()
            else -> 0.0
        }
        BinOp.IDIV -> {
            val a = (l as? Number)?.toDouble() ?: 0.0
            val b = (r as? Number)?.toDouble() ?: 1.0
            if (b == 0.0) 0.0 else floor(a / b)
        }
        BinOp.MOD -> {
            val a = (l as? Number)?.toDouble() ?: 0.0
            val b = (r as? Number)?.toDouble() ?: 1.0
            if (b == 0.0) 0.0 else a % b
        }
        BinOp.POW -> ((l as? Number)?.toDouble() ?: 0.0).pow((r as? Number)?.toDouble() ?: 1.0)
        BinOp.CONCAT -> luaToStringMeta(l) + luaToStringMeta(r)
        BinOp.AND, BinOp.OR -> null
    }
}
