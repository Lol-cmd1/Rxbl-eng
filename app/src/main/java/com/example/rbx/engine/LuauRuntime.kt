package com.example.rbx.engine

import com.example.rbx.model.AvatarRigType
import com.example.rbx.model.CFrame
import com.example.rbx.model.Color3
import com.example.rbx.model.ColorSequence
import com.example.rbx.model.NumberRange
import com.example.rbx.model.PartShape
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxMaterial
import com.example.rbx.model.RbxPlace
import com.example.rbx.model.RbxRay
import com.example.rbx.model.RbxRect
import com.example.rbx.model.TweenInfo
import com.example.rbx.model.UDim
import com.example.rbx.model.UDim2
import com.example.rbx.model.Vec2
import com.example.rbx.model.Vec3
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale
import java.util.PriorityQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Sandboxed pure-Kotlin Luau/Lua-subset coroutine interpreter for executing Roblox place scripts live.
 */
class LuauRuntime(
    internal val place: RbxPlace,
    internal val physics: PhysicsWorld,
    internal val onConsoleLog: (ConsoleEntry.Level, String, String) -> Unit,
    private val onLeaderstatsChanged: (Map<String, String>) -> Unit = {},
    internal val audioEngine: RbxAudioEngine? = null,
    internal val onGuiChanged: () -> Unit = {},
    private val onToolsChanged: () -> Unit = {},
    internal val onEmitParticles: (RbxInstance, Int) -> Unit = { _, _ -> },
    dataStoreDir: File? = null,
    internal val onContextActionsChanged: () -> Unit = {},
    internal val assetManager: RbxAssetManager? = null,
    internal val multiplayerManager: MultiplayerSessionManager? = null,
    internal val onChatPosted: (String, String) -> Unit = { _, _ -> }
) {

    internal val immediateDispatcher = object : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) = block.run()
    }
    internal val scope = CoroutineScope(SupervisorJob() + immediateDispatcher)

    internal class OpsCounter(
        @JvmField var ops: Int = 0,
        @JvmField var slice: Int = 0,
        @JvmField var parallelDepth: Int = 0
    )

    internal var simTime = 0.0
    internal val opsCounterLocal = ThreadLocal.withInitial { OpsCounter() }
    internal var opsBudget: Int
        get() = opsCounterLocal.get()!!.ops
        set(v) { opsCounterLocal.get()!!.ops = v }
    internal var sliceOps: Int
        get() = opsCounterLocal.get()!!.slice
        set(v) { opsCounterLocal.get()!!.slice = v }
    internal var parallelDepth: Int
        get() = opsCounterLocal.get()!!.parallelDepth
        set(v) { opsCounterLocal.get()!!.parallelDepth = v.coerceAtLeast(0) }

    internal val sleepLock = Any()
    internal val pendingMainCallbacks = ConcurrentLinkedQueue<() -> Unit>()
    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }
    @Volatile var httpEnabled: Boolean = true
    @Volatile var streamingEnabled: Boolean = true
    @Volatile var streamingMinRadius: Float = 64f
    @Volatile var streamingTargetRadius: Float = 1024f
    @Volatile var guiTreeRevision: Int = 1
        internal set

    internal fun notifyGuiChanged() {
        guiTreeRevision++
        onGuiChanged()
    }

    internal data class WakeEntry(val wakeTime: Double, val cont: CancellableContinuation<Double>) : Comparable<WakeEntry> {
        override fun compareTo(other: WakeEntry): Int = wakeTime.compareTo(other.wakeTime)
    }

    internal data class DebrisEntry(val destroyTime: Double, val target: RbxInstance) : Comparable<DebrisEntry> {
        override fun compareTo(other: DebrisEntry): Int = destroyTime.compareTo(other.destroyTime)
    }

    internal val sleepQueue = PriorityQueue<WakeEntry>()
    internal val debrisQueue = PriorityQueue<DebrisEntry>()
    private val remoteQueueLock = Any()
    private val pendingRemoteQueue = ArrayDeque<() -> Unit>()
    internal val serverG = Collections.synchronizedMap(mutableMapOf<Any?, Any?>())
    internal val clientG = Collections.synchronizedMap(mutableMapOf<Any?, Any?>())
    internal val serverSharedTable = Collections.synchronizedMap(mutableMapOf<Any?, Any?>())
    internal val clientSharedTable = Collections.synchronizedMap(mutableMapOf<Any?, Any?>())
    internal val frozenTables: MutableSet<Any> = Collections.synchronizedSet(Collections.newSetFromMap(IdentityHashMap()))
    internal val stubServiceProxies = HashMap<String, StubServiceProxy>()

    private val unimplementedCounts = ConcurrentHashMap<String, Int>()
    private val unimplementedFirstSite = ConcurrentHashMap<String, Pair<String, Int>>()

    internal fun resolveRunContext(script: RbxInstance): ScriptRunContext = when (script.runContext) {
        2 -> ScriptRunContext.Client
        1 -> ScriptRunContext.Server
        else -> if (script.className == "LocalScript") ScriptRunContext.Client else ScriptRunContext.Server
    }

    internal suspend fun currentRunContext(): ScriptRunContext =
        kotlin.coroutines.coroutineContext[LuauCallContext]?.runContext ?: ScriptRunContext.Server

    fun getUnimplementedApiReport(): List<UnimplementedApiStat> {
        return unimplementedCounts.entries
            .map { (key, count) ->
                val site = unimplementedFirstSite[key]
                UnimplementedApiStat(
                    apiKey = key,
                    count = count,
                    sampleScript = site?.first ?: "",
                    sampleLine = site?.second ?: 0
                )
            }
            .sortedWith(compareByDescending<UnimplementedApiStat> { it.count }.thenBy { it.apiKey })
    }

    fun formatUnimplementedApiSummary(limit: Int = 15): String {
        val list = getUnimplementedApiReport()
        if (list.isEmpty()) return "Unimplemented APIs: none"
        val top = list.take(limit).joinToString(", ") { "${it.apiKey} (${it.count}x)" }
        return "Unimplemented APIs (${list.size} unique): $top"
    }

    internal suspend fun unimplemented(className: String, member: String): Any? {
        val ctx = kotlin.coroutines.coroutineContext[LuauCallContext]
        val sName = ctx?.scriptName ?: "Engine"
        val ln = ctx?.currentLine ?: 0
        val key = "$className.$member"
        unimplementedCounts.merge(key, 1, Int::plus)
        if (unimplementedFirstSite.putIfAbsent(key, sName to ln) == null) {
            val loc = if (ln > 0) " (line $ln)" else ""
            onConsoleLog(ConsoleEntry.Level.WARN, sName, "Unimplemented API: $key$loc")
        }
        return null
    }

    internal val heartbeatListeners = mutableListOf<SignalEntry>()
    internal val touchedListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val guiClickListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val promptListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val clickDetectorListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val dragStartListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val dragContinueListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val dragEndListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val toolEquippedListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val toolUnequippedListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val toolActivatedListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val remoteServerEventListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val remoteClientEventListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val remoteServerInvokeHandlers = HashMap<String, suspend (List<Any?>) -> Any?>()
    internal val remoteClientInvokeHandlers = HashMap<String, suspend (List<Any?>) -> Any?>()
    internal val bindableEventListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val bindableInvokeHandlers = HashMap<String, suspend (List<Any?>) -> Any?>()
    internal val explosionHitListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val actorMessageBindings = HashMap<String, HashMap<String, MutableList<Pair<Boolean, suspend (List<Any?>) -> Any?>>>>()
    internal val childAddedListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val childRemovedListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val descendantAddedListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val descendantRemovingListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val ancestryChangedListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val propChangedListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val instanceChangedListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val attrChangedListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val waitForChildQueue = HashMap<String, MutableList<WaitForChildEntry>>()
    internal val uisJumpRequestListeners = mutableListOf<SignalEntry>()
    internal val uisInputBeganListeners = mutableListOf<SignalEntry>()
    internal val uisInputEndedListeners = mutableListOf<SignalEntry>()
    internal val uisInputChangedListeners = mutableListOf<SignalEntry>()
    internal val uisTouchTapListeners = mutableListOf<SignalEntry>()
    internal val pressedKeys = LinkedHashSet<String>()
    internal val pressedMouseButtons = LinkedHashSet<String>()
    internal val proximityPromptTriggeredGlobalListeners = mutableListOf<SignalEntry>()
    internal val textChatMessageReceivedListeners = mutableListOf<SignalEntry>()
    internal val guiMenuOpenedListeners = mutableListOf<SignalEntry>()
    internal val guiMenuClosedListeners = mutableListOf<SignalEntry>()
    internal val playerAddedListeners = mutableListOf<SignalEntry>()
    internal val playerRemovingListeners = mutableListOf<SignalEntry>()
    internal val characterAddedListeners = mutableListOf<SignalEntry>()
    internal val characterRemovingListeners = mutableListOf<SignalEntry>()
    internal val humanoidDiedListeners = mutableListOf<SignalEntry>()
    internal val npcDiedListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val humanoidStateChangedListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val humanoidRunningListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val humanoidJumpingListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val humanoidFreeFallingListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val humanoidSeatedListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val humanoidClimbingListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val humanoidSwimmingListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val humanoidMoveToFinishedListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val workspaceNpcHumanoids = mutableListOf<RbxInstance>()
    internal val npcLastHealth = HashMap<String, Float>()
    internal val activeNpcMoves = HashMap<String, NpcMoveState>()
    internal val soundEndedListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val bindToCloseHandlers = mutableListOf<suspend (List<Any?>) -> Any?>()
    internal val scriptContextErrorListeners = mutableListOf<SignalEntry>()
    internal val starterGuiCoreState = HashMap<String, Any?>()
    internal val starterGuiCoreGuiEnabled = HashMap<String, Boolean>()

    init {
        physics.onHumanoidStateChanged = { oldSt, newSt ->
            dispatchSignalList(humanoidStateChangedListeners[localCharHumanoid.id], listOf(oldSt, newSt), "Humanoid")
        }
        physics.onHumanoidRunning = { speed ->
            dispatchSignalList(humanoidRunningListeners[localCharHumanoid.id], listOf(speed.toDouble()), "Humanoid")
        }
        physics.onHumanoidJumping = { active ->
            dispatchSignalList(humanoidJumpingListeners[localCharHumanoid.id], listOf(active), "Humanoid")
        }
        physics.onHumanoidFreeFalling = { active ->
            dispatchSignalList(humanoidFreeFallingListeners[localCharHumanoid.id], listOf(active), "Humanoid")
        }
        physics.onHumanoidSeated = { active, seat ->
            dispatchSignalList(humanoidSeatedListeners[localCharHumanoid.id], listOf(active, seat), "Humanoid")
        }
        physics.onHumanoidClimbing = { speed ->
            dispatchSignalList(humanoidClimbingListeners[localCharHumanoid.id], listOf(speed.toDouble()), "Humanoid")
        }
        physics.onHumanoidSwimming = { speed ->
            dispatchSignalList(humanoidSwimmingListeners[localCharHumanoid.id], listOf(speed.toDouble()), "Humanoid")
        }
        physics.onMoveToFinished = { reached ->
            dispatchSignalList(humanoidMoveToFinishedListeners[localCharHumanoid.id], listOf(reached), "Humanoid")
        }
        physics.onRigRebuildRequested = { newRig ->
            rebuildLocalCharacterForRig(newRig)
        }
        multiplayerManager?.let { mp ->
            val prevJoin = mp.onRemotePlayerJoined
            val prevLeave = mp.onRemotePlayerLeft
            val prevRemote = mp.onRemoteEventReceived
            mp.onRemotePlayerJoined = { rp ->
                prevJoin?.invoke(rp)
                pendingMainCallbacks.add {
                    val pInst = ensureRemotePlayerInstance(rp)
                    dispatchSignalList(playerAddedListeners, listOf(pInst), "Players")
                }
            }
            mp.onRemotePlayerLeft = { name ->
                prevLeave?.invoke(name)
                pendingMainCallbacks.add {
                    val removed = virtualPlayers.firstOrNull { it.name == name }
                    if (removed != null) {
                        virtualPlayers.remove(removed)
                        dispatchSignalList(playerRemovingListeners, listOf(removed), "Players")
                    }
                }
            }
            mp.onRemoteEventReceived = { eventId, senderName, targetName, args ->
                prevRemote?.invoke(eventId, senderName, targetName, args)
                pendingMainCallbacks.add {
                    if (targetName == null) {
                        dispatchSignalList(remoteClientEventListeners[eventId], args, "RemoteEvent")
                    }
                    val senderPlayer = virtualPlayers.firstOrNull { it.name == senderName } ?: localPlayerInstance
                    dispatchSignalList(remoteServerEventListeners[eventId], listOf(senderPlayer) + args, "RemoteEvent")
                }
            }
        }
    }

    internal fun ensureRemotePlayerInstance(rp: RemotePlayerState): RbxInstance {
        virtualPlayers.firstOrNull { it.name == rp.name }?.let { existing ->
            existing.attributes["UserId"] = rp.userId.toDouble()
            existing.attributes["DisplayName"] = rp.displayName
            return existing
        }
        return RbxInstance("PLAYER_${rp.userId}", "Player", rp.name).apply {
            attributes["UserId"] = rp.userId.toDouble()
            attributes["DisplayName"] = rp.displayName
        }.also { virtualPlayers.add(it) }
    }

    internal val localPlayerInstance = RbxInstance("PLAYER_1", "Player", "Builder")
    internal val virtualPlayers = mutableListOf<RbxInstance>()
    internal val playerGuiFolder = RbxInstance("PLAYER_GUI_1", "PlayerGui", "PlayerGui").also {
        localPlayerInstance.addChild(it)
    }
    internal val backpackFolder = RbxInstance("BACKPACK_1", "Backpack", "Backpack").also {
        localPlayerInstance.addChild(it)
    }
    internal val playerScriptsFolder = RbxInstance("PLAYER_SCRIPTS_1", "PlayerScripts", "PlayerScripts").also {
        localPlayerInstance.addChild(it)
    }
    init {
        place.registerSubtree(localPlayerInstance)
    }
    val playerGui: RbxInstance get() = playerGuiFolder
    val backpack: RbxInstance get() = backpackFolder
    val ownedTools = mutableListOf<RbxInstance>()
    var equippedTool: RbxInstance? = null
        private set

    private val moduleCache = HashMap<String, Any?>()
    private val requiringModules = HashSet<String>()
    internal val metatables = IdentityHashMap<Any, MutableMap<Any?, Any?>>()
    internal val activeTweens = mutableListOf<TweenProxy>()
    val dataStoreManager = LuauDataStoreManager(dataStoreDir)
    internal val collectionAddedListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val collectionRemovedListeners = HashMap<String, MutableList<SignalEntry>>()
    val boundContextActions = LinkedHashMap<String, BoundContextAction>()
    internal val ownedGamePasses = HashSet<Long>()
    internal var processReceiptHandler: (suspend (List<Any?>) -> Any?)? = null
    internal val promptGamePassFinishedListeners = mutableListOf<SignalEntry>()
    internal val promptProductFinishedListeners = mutableListOf<SignalEntry>()
    internal val textBoxFocusedListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val textBoxFocusLostListeners = HashMap<String, MutableList<SignalEntry>>()
    internal val coroutineStack = ArrayDeque<CoroutineProxy>()
    private var humanoidWasDead = false
    val animationEngine = AnimationEngine()
    internal val localAvatarAnimatorInstance = RbxInstance("AVATAR_ANIMATOR_1", "Animator", "Animator")
    internal val localCharacterModel = RbxInstance("CHAR_LOCAL", "Model", "Builder")
    internal val localCharHumanoid = RbxInstance("CHAR_HUM", "Humanoid", "Humanoid").also { hum ->
        hum.addChild(localAvatarAnimatorInstance)
        place.registerSubtree(hum)
    }
    private val fallbackCharHrp = RbxInstance("CHAR_HRP", "Part", "HumanoidRootPart").apply {
        isBasePart = true
        size = Vec3(2f, 2f, 1f)
        transparency = 1f
        anchored = false
        canCollide = false
    }
    private val fallbackCharHead = RbxInstance("CHAR_HEAD", "Part", "Head").apply {
        isBasePart = true
        size = Vec3(1.25f, 1.15f, 1.25f)
        anchored = false
        canCollide = false
    }
    private val fallbackCharTorso = RbxInstance("CHAR_TORSO", "Part", "Torso").apply {
        isBasePart = true
        size = Vec3(2f, 2f, 1f)
        anchored = false
        canCollide = true
    }
    internal var activeCharacterRig: CharacterRigHandle? = null
    internal val localCharHrp: RbxInstance get() = activeCharacterRig?.rootPart ?: fallbackCharHrp
    private val localCharHead: RbxInstance get() = activeCharacterRig?.headPart ?: fallbackCharHead
    private val localCharTorso: RbxInstance get() = activeCharacterRig?.torsoPart ?: fallbackCharTorso
    private val trackProxyMap = IdentityHashMap<AnimationTrackState, AnimationTrackProxy>()

    internal val avatarHumanoidProxy = HumanoidProxy()
    internal val currentCameraProxy = CameraProxy()

    internal inner class HumanoidProxy
    internal inner class CameraProxy {
        var fieldOfView: Float = 70f
        var viewportWidth: Float = 1280f
        var viewportHeight: Float = 720f
        var customCFrame: CFrame? = null
        fun effectiveCFrame(): CFrame = customCFrame ?: CFrame.lookAt(
            physics.avatarPos + Vec3(0f, 3f, 12f),
            physics.avatarPos + Vec3(0f, 1.5f, 0f)
        )
    }

    internal data class CharacterHitPartProxy(
        val touchedPart: RbxInstance,
        val parentModel: CharacterModelProxy
    )

    internal inner class CharacterModelProxy {
        val name = "Player1"
        fun findFirstChild(n: String): Any? = if (n == "Humanoid") avatarHumanoidProxy else null
    }

    internal fun syncLeaderstatsIfNeeded() {
        val ls = localPlayerInstance.findFirstChild("leaderstats") ?: return
        val map = LinkedHashMap<String, String>()
        for (c in ls.children) {
            val v = c.valueData
            val str = when (v) {
                is Double -> if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
                null -> "0"
                else -> v.toString()
            }
            map[c.name] = str
        }
        onLeaderstatsChanged(map)
    }

    internal fun isDescendantOf(inst: RbxInstance?, ancestor: RbxInstance?): Boolean {
        if (inst == null || ancestor == null) return false
        var cur = inst.parent
        while (cur != null) {
            if (cur === ancestor) return true
            cur = cur.parent
        }
        return false
    }

    internal val vmHost = object : LuauVmHost {
        override suspend fun getGlobal(env: Any?, name: String): Any? = (env as? Env)?.getGlobal(name)
        override suspend fun setGlobal(env: Any?, name: String, value: Any?) { (env as? Env)?.setGlobal(name, value) }
        override suspend fun getTable(obj: Any?, key: Any?): Any? = getProperty(obj, key)
        override suspend fun setTable(obj: Any?, key: Any?, value: Any?) = setProperty(obj, key, value)
        override suspend fun callValue(callable: Any?, args: List<Any?>): Any? = callCallable(callable, args)
        override suspend fun binaryOp(op: String, lhs: Any?, rhs: Any?): Any? {
            val binOp = BinOp.fromSymbol(op) ?: return null
            return evalBinary(binOp, lhs, rhs)
        }
        override suspend fun unaryMinus(v: Any?): Any? {
            val unm = v?.let { metatables[it]?.get("__unm") }
            if (unm != null) return callCallable(unm, listOf(v))
            return when (v) {
                is Number -> -v.toDouble()
                is Vec3 -> -v
                else -> 0.0
            }
        }
        override suspend fun unaryLength(v: Any?): Any? {
            val lenFn = v?.let { metatables[it]?.get("__len") }
            if (lenFn != null) return callCallable(lenFn, listOf(v))
            return when (v) {
                is String -> v.length.toDouble()
                is Map<*, *> -> luaArrayLen(v).toDouble()
                is LuauBuffer -> v.size.toDouble()
                else -> 0.0
            }
        }
        override suspend fun toStringValue(v: Any?): String = luaToStringMeta(v)
        override fun unpackMulti(v: Any?): List<Any?> = when (v) {
            is MultiReturn -> v.values
            is List<*> -> v
            null -> emptyList()
            else -> listOf(v)
        }
        override fun packMulti(values: List<Any?>): Any? = when (values.size) {
            0 -> null
            1 -> values[0]
            else -> MultiReturn(values)
        }
        override suspend fun getIterMeta(obj: Any?): Any? = obj?.let { metatables[it]?.get("__iter") }
        override suspend fun makeNativeIterForMap(map: Map<*, *>): Any {
            val entries = map.entries.toList()
            var idx = 0
            return NativeFn {
                if (idx < entries.size) {
                    val e = entries[idx++]
                    MultiReturn(listOf(e.key, e.value))
                } else emptyList<Any?>()
            }
        }
        override fun isNativeFn(v: Any?): Boolean = v is NativeFn
        override suspend fun tickStep(isBackwardJump: Boolean) {
            tickBudget(allowPreempt = isBackwardJump)
        }
        override suspend fun onUnimplementedOpcode(op: Int, pc: Int) {
            unimplemented("LuauBytecodeVm", "Opcode_${op}@$pc")
        }
    }

    private fun runScriptInstance(script: RbxInstance) {
        if (script.scriptDisabled) return
        val scriptName = script.name
        val rCtx = resolveRunContext(script)
        if (script.scriptSource.isBlank()) {
            val bc = script.scriptBytecode ?: return
            val module = LuauBytecodeVm.decode(bc)
            if (module == null || module.mainProtoId !in module.protos.indices) {
                onConsoleLog(ConsoleEntry.Level.WARN, scriptName, "Invalid or unsupported Luau bytecode blob (${bc.size} bytes)")
                return
            }
            val launchCtx = LuauCallContext(scriptName, runContext = rCtx).apply {
                frames.addLast(CallFrame(scriptName, "<bytecode>", 1))
            }
            scope.launch(launchCtx) {
                try {
                    opsBudget = 0
                    sliceOps = 0
                    val env = createRootEnv(script, rCtx)
                    LuauBytecodeVm.executeModule(module, env, vmHost)
                } catch (e: Exception) {
                    if (e !is kotlinx.coroutines.CancellationException) {
                        onConsoleLog(ConsoleEntry.Level.ERROR, scriptName, e.message ?: "Bytecode VM error")
                    }
                }
            }
            return
        }
        val launchCtx = LuauCallContext(scriptName, runContext = rCtx).apply {
            frames.addLast(CallFrame(scriptName, "<main>", 1))
        }
        scope.launch(launchCtx) {
            try {
                opsBudget = 0
                sliceOps = 0
                val stmts = Parser(Lexer(script.scriptSource).tokenize(), scriptName).parseBlock()
                val rootSlots = Resolver.resolveBlock(stmts)
                val env = createRootEnv(script, rCtx, rootSlots)
                evalBlock(stmts, env, launchCtx)
            } catch (_: BreakException) {
                // ignore
            } catch (_: ContinueException) {
                // ignore
            } catch (_: ReturnException) {
                // top-level return
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    onConsoleLog(ConsoleEntry.Level.ERROR, scriptName, e.message ?: "Runtime error")
                }
            }
        }
    }

    internal fun syncLocalCharacterModel() {
        physics.syncRigFromPhysics(0f)
    }

    internal fun initLocalCharacterModel(rigOverride: AvatarRigType? = null) {
        val targetRigType = rigOverride ?: physics.rigType
        val rootCf = CFrame.fromTranslation(physics.avatarPos.x, physics.avatarPos.y, physics.avatarPos.z) *
            CFrame.fromAnglesXYZ(0f, physics.avatarYawRad, 0f)
        place.unregisterSubtree(localCharacterModel)
        val rig = CharacterRigBuilder.buildOrCloneRig(
            place = place,
            rigType = targetRigType,
            playerName = localPlayerInstance.name,
            rootCf = rootCf,
            existingModel = localCharacterModel,
            existingHumanoid = localCharHumanoid,
            existingAnimator = localAvatarAnimatorInstance
        )
        activeCharacterRig = rig
        place.allParts.removeAll { it.id in rig.rigPartIds }
        if (localCharacterModel.parent !== place.workspace) {
            place.workspace.addChild(localCharacterModel)
        }
        place.registerSubtree(localCharacterModel)
        physics.attachLocalCharacterRig(rig)
        CharacterRigBuilder.applyAppearanceToRig(rig)
    }

    private fun rebuildLocalCharacterForRig(newRig: AvatarRigType) {
        initLocalCharacterModel(rigOverride = newRig)
        equippedTool?.let { t ->
            if (t.parent !== localCharacterModel) {
                localCharacterModel.addChild(t)
            }
            for (d in t.getDescendants()) {
                if (d.isBasePart) {
                    place.allParts.remove(d)
                    activeCharacterRig?.rigPartIds?.add(d.id)
                }
            }
            physics.syncRigFromPhysics(0f)
        }
    }

    private fun refreshWorkspaceNpcList() {
        workspaceNpcHumanoids.clear()
        npcLastHealth.clear()
        for (d in place.workspace.getDescendants()) {
            if (d.className == "Humanoid" && d !== localCharHumanoid && !isDescendantOf(d, localCharacterModel)) {
                workspaceNpcHumanoids.add(d)
                npcLastHealth[d.id] = d.humanoidHealth
            }
        }
    }

    private fun stepNpcHumanoids(dt: Float) {
        if (workspaceNpcHumanoids.isEmpty() && activeNpcMoves.isEmpty()) return
        val toRemove = ArrayList<RbxInstance>()
        for (hum in workspaceNpcHumanoids.toList()) {
            if (hum.parent == null || hum === localCharHumanoid) {
                toRemove.add(hum)
                continue
            }
            val model = hum.parent!!
            val prevHp = npcLastHealth[hum.id] ?: hum.humanoidHealth
            if (hum.humanoidHealth <= 0f && prevHp > 0f) {
                npcLastHealth[hum.id] = hum.humanoidHealth
                val prevMove = activeNpcMoves.remove(hum.id)
                hum.humanoidMoveDirection = Vec3.ZERO
                dispatchSignalList(npcDiedListeners[hum.id], emptyList(), hum.name)
                dispatchSignalList(humanoidStateChangedListeners[hum.id], listOf(prevMove?.lastState ?: "Idle", "Dead"), hum.name)
                if (prevMove != null) {
                    dispatchSignalList(humanoidMoveToFinishedListeners[hum.id], listOf(false), hum.name)
                }
                continue
            }
            npcLastHealth[hum.id] = hum.humanoidHealth

            val move = activeNpcMoves[hum.id]
            if (move == null) {
                if (model.parent !== place.workspace) {
                    CharacterRigBuilder.solveNpcModelMotors(model, dt)
                }
                continue
            }
            val hrp = model.findFirstChild("HumanoidRootPart")
                ?: model.primaryPart
                ?: model.findFirstChild("Torso")
                ?: model.findFirstChild("UpperTorso")
            if (hrp == null) {
                activeNpcMoves.remove(hum.id)
                dispatchSignalList(humanoidMoveToFinishedListeners[hum.id], listOf(false), hum.name)
                continue
            }

            move.elapsed += dt
            val destWorld = move.walkToPart?.let { it.cframe.pointToWorldSpace(move.localOffset) } ?: move.targetPoint
            val curPos = hrp.cframe.position
            val dx = destWorld.x - curPos.x
            val dz = destWorld.z - curPos.z
            val horizDistSq = dx * dx + dz * dz
            if (horizDistSq <= 1.5f * 1.5f) {
                hum.humanoidMoveDirection = Vec3.ZERO
                hum.humanoidWalkToPoint = destWorld
                activeNpcMoves.remove(hum.id)
                if (move.lastState != "Idle") {
                    dispatchSignalList(humanoidRunningListeners[hum.id], listOf(0.0), hum.name)
                    dispatchSignalList(humanoidStateChangedListeners[hum.id], listOf(move.lastState, "Idle"), hum.name)
                }
                dispatchSignalList(humanoidMoveToFinishedListeners[hum.id], listOf(true), hum.name)
            } else if (move.elapsed >= 8.0f) {
                hum.humanoidMoveDirection = Vec3.ZERO
                activeNpcMoves.remove(hum.id)
                if (move.lastState != "Idle") {
                    dispatchSignalList(humanoidRunningListeners[hum.id], listOf(0.0), hum.name)
                    dispatchSignalList(humanoidStateChangedListeners[hum.id], listOf(move.lastState, "Idle"), hum.name)
                }
                dispatchSignalList(humanoidMoveToFinishedListeners[hum.id], listOf(false), hum.name)
            } else {
                val dist = sqrt(horizDistSq)
                val dir = Vec3(dx / dist, 0f, dz / dist)
                hum.humanoidMoveDirection = dir
                val spd = hum.humanoidWalkSpeed.coerceIn(0f, 120f)
                val stepDist = (spd * dt).coerceAtMost(dist)
                val nextPos = curPos + dir * stepDist
                hrp.cframe = if (hum.humanoidAutoRotate) {
                    val yaw = atan2(-dir.x, -dir.z)
                    CFrame.fromTranslation(nextPos.x, nextPos.y, nextPos.z) * CFrame.fromAnglesXYZ(0f, yaw, 0f)
                } else {
                    hrp.cframe.copy(position = nextPos)
                }
                hrp.velocity = dir * spd

                if (animationEngine.getPlayingTracks(hum).isEmpty()) {
                    move.walkCycle += dt * (spd * 0.6f).coerceIn(3f, 16f)
                    val swing = sin(move.walkCycle) * 0.55f
                    for (m in model.getDescendants()) {
                        if (m.className != "Motor6D") continue
                        val jn = m.part1?.name ?: m.name
                        when (jn) {
                            "Left Arm", "LeftUpperArm" -> m.motorTransform = CFrame.fromAnglesXYZ(-swing, 0f, 0f)
                            "Right Arm", "RightUpperArm" -> m.motorTransform = CFrame.fromAnglesXYZ(swing, 0f, 0f)
                            "Left Leg", "LeftUpperLeg" -> m.motorTransform = CFrame.fromAnglesXYZ(swing, 0f, 0f)
                            "Right Leg", "RightUpperLeg" -> m.motorTransform = CFrame.fromAnglesXYZ(-swing, 0f, 0f)
                        }
                    }
                }
                CharacterRigBuilder.solveNpcModelMotors(model, dt = 0f)

                if (move.lastState != "Running") {
                    val oldSt = move.lastState
                    move.lastState = "Running"
                    dispatchSignalList(humanoidStateChangedListeners[hum.id], listOf(oldSt, "Running"), hum.name)
                    dispatchSignalList(humanoidRunningListeners[hum.id], listOf(spd.toDouble()), hum.name)
                }
            }
        }
        if (toRemove.isNotEmpty()) {
            workspaceNpcHumanoids.removeAll(toRemove.toSet())
        }
    }

    internal fun buildTemporaryNpcHandle(model: RbxInstance, hum: RbxInstance): CharacterRigHandle {
        val hrp = model.findFirstChild("HumanoidRootPart")
            ?: model.primaryPart
            ?: model.findFirstChild("Torso")
            ?: model.findFirstChild("UpperTorso")
            ?: hum
        val torso = model.findFirstChild("Torso") ?: model.findFirstChild("UpperTorso") ?: hrp
        val head = model.findFirstChild("Head") ?: hrp
        val rigType = if (model.findFirstChild("UpperTorso", true) != null) AvatarRigType.R15 else hum.humanoidRigType
        val anim = hum.findFirstChildOfClass("Animator") ?: RbxInstance("NPC_ANIM_${hum.id}", "Animator", "Animator").also {
            hum.addChild(it)
        }
        return CharacterRigHandle(
            model = model,
            rigType = rigType,
            rootPart = hrp,
            torsoPart = torso,
            headPart = head,
            humanoid = hum,
            animator = anim
        ).apply {
            currentScale = model.modelScale.coerceAtLeast(0.1f)
            baseHipHeight = hum.humanoidHipHeight
            rebuildIndices()
        }
    }

    internal fun refreshAppearanceIfCharacterMember(inst: RbxInstance) {
        if (inst === localCharacterModel || isDescendantOf(inst, localCharacterModel)) {
            activeCharacterRig?.let { CharacterRigBuilder.applyAppearanceToRig(it) }
            return
        }
        val npcModel = inst.findFirstAncestorOfClass("Model")
            ?: inst.parent?.takeIf { it.className == "Model" }
        val npcHum = npcModel?.findFirstChildOfClass("Humanoid")
        if (npcModel != null && npcHum != null) {
            CharacterRigBuilder.applyAppearanceToRig(buildTemporaryNpcHandle(npcModel, npcHum))
        }
    }

    internal fun scaleModelInstance(model: RbxInstance, targetScale: Float) {
        val safeTarget = targetScale.coerceIn(0.1f, 20f)
        if (model === localCharacterModel) {
            val rig = activeCharacterRig
            if (rig != null) {
                CharacterRigBuilder.scaleRig(rig, safeTarget)
                physics.hipHeight = rig.humanoid.humanoidHipHeight
            } else {
                val prev = model.modelScale.coerceAtLeast(0.05f)
                CharacterRigBuilder.scaleModelSubtree(model, safeTarget / prev, localCharHrp.cframe.position)
                model.modelScale = safeTarget
            }
            return
        }
        val prev = model.modelScale.coerceAtLeast(0.05f)
        val ratio = safeTarget / prev
        if (abs(ratio - 1f) > 1e-4f) {
            val pivot = model.primaryPart?.cframe?.position ?: computeModelPivot(model).position
            CharacterRigBuilder.scaleModelSubtree(model, ratio, pivot)
            model.modelScale = safeTarget
            model.findFirstChildOfClass("Humanoid")?.let { h ->
                h.humanoidScale = safeTarget
                h.humanoidHipHeight = (h.humanoidHipHeight / prev) * safeTarget
            }
        }
    }

    internal fun handleHumanoidGet(hum: RbxInstance, k: String): Any? {
        val isLocal = hum === localCharHumanoid
        val parentModel = hum.parent?.takeIf { it.className == "Model" } ?: if (isLocal) localCharacterModel else null
        return when (k) {
            "Health" -> (if (isLocal) physics.health else hum.humanoidHealth).toDouble()
            "MaxHealth" -> (if (isLocal) physics.maxHealth else hum.humanoidMaxHealth).toDouble()
            "WalkSpeed" -> (if (isLocal) physics.walkSpeed else hum.humanoidWalkSpeed).toDouble()
            "JumpPower" -> (if (isLocal) physics.jumpPower else hum.humanoidJumpPower).toDouble()
            "JumpHeight" -> (if (isLocal) physics.jumpHeight else hum.humanoidJumpHeight).toDouble()
            "UseJumpPower" -> hum.humanoidUseJumpPower
            "HipHeight" -> (if (isLocal) physics.hipHeight else hum.humanoidHipHeight).toDouble()
            "AutoRotate" -> if (isLocal) physics.autoRotate else hum.humanoidAutoRotate
            "RigType" -> if (isLocal) physics.rigType else hum.humanoidRigType
            "Sit" -> if (isLocal) physics.isSeated else hum.humanoidSit
            "PlatformStand" -> if (isLocal) physics.platformStand else hum.humanoidPlatformStand
            "SeatPart" -> if (isLocal) physics.seatedPart else hum.humanoidSeatPart
            "RootPart" -> if (isLocal) localCharHrp else (parentModel?.findFirstChild("HumanoidRootPart") ?: parentModel?.primaryPart)
            "Torso" -> if (isLocal) localCharTorso else (parentModel?.findFirstChild("Torso") ?: parentModel?.findFirstChild("UpperTorso"))
            "MoveDirection" -> if (isLocal) physics.moveDirection else hum.humanoidMoveDirection
            "WalkToPoint" -> hum.humanoidWalkToPoint
            "WalkToPart" -> hum.humanoidWalkToPart
            "Animator" -> if (isLocal) localAvatarAnimatorInstance else (hum.findFirstChildOfClass("Animator")
                ?: RbxInstance("NPC_ANIM_${hum.id}", "Animator", "Animator").also { hum.addChild(it) })
            "Died" -> SignalProxy(this, if (isLocal) humanoidDiedListeners else npcDiedListeners.getOrPut(hum.id) { mutableListOf() })
            "StateChanged" -> SignalProxy(this, humanoidStateChangedListeners.getOrPut(hum.id) { mutableListOf() })
            "Running" -> SignalProxy(this, humanoidRunningListeners.getOrPut(hum.id) { mutableListOf() })
            "Jumping" -> SignalProxy(this, humanoidJumpingListeners.getOrPut(hum.id) { mutableListOf() })
            "FreeFalling" -> SignalProxy(this, humanoidFreeFallingListeners.getOrPut(hum.id) { mutableListOf() })
            "Seated" -> SignalProxy(this, humanoidSeatedListeners.getOrPut(hum.id) { mutableListOf() })
            "Climbing" -> SignalProxy(this, humanoidClimbingListeners.getOrPut(hum.id) { mutableListOf() })
            "Swimming" -> SignalProxy(this, humanoidSwimmingListeners.getOrPut(hum.id) { mutableListOf() })
            "MoveToFinished" -> SignalProxy(this, humanoidMoveToFinishedListeners.getOrPut(hum.id) { mutableListOf() })
            "GetState" -> NativeFn {
                if (isLocal) physics.getHumanoidState()
                else when {
                    hum.humanoidHealth <= 0f -> "Dead"
                    hum.humanoidPlatformStand -> "PlatformStanding"
                    hum.humanoidSit -> "Seated"
                    hum.id in activeNpcMoves -> "Running"
                    else -> "Idle"
                }
            }
            "ChangeState" -> NativeFn { args ->
                val st = args.firstOrNull()?.toString() ?: ""
                if (st.isNotBlank()) {
                    if (isLocal) {
                        physics.changeHumanoidState(st)
                    } else {
                        val prev = if (hum.id in activeNpcMoves) "Running" else "Idle"
                        dispatchSignalList(humanoidStateChangedListeners[hum.id], listOf(prev, st), hum.name)
                    }
                }
                null
            }
            "MoveTo" -> NativeFn { args ->
                val dest = args.getOrNull(0) as? Vec3
                val part = args.getOrNull(1) as? RbxInstance
                if (dest != null) {
                    if (isLocal) {
                        physics.moveTo(dest, part)
                    } else if (parentModel != null) {
                        if (hum !in workspaceNpcHumanoids && isDescendantOf(hum, place.workspace)) {
                            workspaceNpcHumanoids.add(hum)
                            npcLastHealth[hum.id] = hum.humanoidHealth
                        }
                        val localOff = part?.cframe?.pointToObjectSpace(dest) ?: Vec3.ZERO
                        hum.humanoidWalkToPoint = dest
                        hum.humanoidWalkToPart = part
                        activeNpcMoves[hum.id] = NpcMoveState(
                            humanoid = hum,
                            model = parentModel,
                            targetPoint = dest,
                            walkToPart = part,
                            localOffset = localOff
                        )
                    }
                }
                null
            }
            "Move" -> NativeFn { args ->
                val dir = args.getOrNull(0) as? Vec3 ?: Vec3.ZERO
                val relToCam = (args.getOrNull(1) as? Boolean) ?: false
                if (isLocal) {
                    val flat = Vec3(dir.x, 0f, dir.z)
                    if (flat.lengthSq() > 1e-4f) {
                        val targetPos = if (relToCam) {
                            val cf = currentCameraProxy.effectiveCFrame()
                            val fwd = Vec3(cf.lookVector.x, 0f, cf.lookVector.z).normalized()
                            val right = Vec3(cf.rightVector.x, 0f, cf.rightVector.z).normalized()
                            val worldDir = (right * dir.x + fwd * (-dir.z)).normalized()
                            physics.avatarPos + worldDir * (physics.walkSpeed * 0.25f).coerceAtLeast(2f)
                        } else {
                            physics.avatarPos + flat.normalized() * (physics.walkSpeed * 0.25f).coerceAtLeast(2f)
                        }
                        physics.moveTo(targetPos)
                    }
                } else {
                    hum.humanoidMoveDirection = dir
                }
                null
            }
            "LoadAnimation" -> NativeFn { args ->
                val anim = args.firstOrNull() as? RbxInstance
                val animNode = if (isLocal) localAvatarAnimatorInstance else (hum.findFirstChildOfClass("Animator") ?: hum)
                val track = animationEngine.loadAnimation(place, animNode, anim, isAvatarAnimator = isLocal)
                getOrCreateTrackProxy(track)
            }
            "GetPlayingAnimationTracks" -> NativeFn {
                val tbl = mutableMapOf<Any?, Any?>()
                val animNode = if (isLocal) localAvatarAnimatorInstance else (hum.findFirstChildOfClass("Animator") ?: hum)
                animationEngine.getPlayingTracks(animNode).forEachIndexed { idx, t ->
                    tbl[(idx + 1).toDouble()] = getOrCreateTrackProxy(t)
                }
                tbl
            }
            "TakeDamage" -> NativeFn { args ->
                val dmg = (args.firstOrNull() as? Number)?.toFloat() ?: 0f
                if (isLocal) {
                    physics.health -= dmg
                } else {
                    hum.humanoidHealth = (hum.humanoidHealth - dmg).coerceIn(0f, hum.humanoidMaxHealth)
                }
                null
            }
            "EquipTool" -> NativeFn { args ->
                val t = args.firstOrNull() as? RbxInstance
                if (isLocal && t != null && equippedTool?.id != t.id) equipOrToggleTool(t.id)
                null
            }
            "UnequipTools" -> NativeFn {
                if (isLocal) unequipTools()
                null
            }
            "AddAccessory" -> NativeFn { args ->
                val acc = args.firstOrNull() as? RbxInstance
                if (acc != null) {
                    if (isLocal) {
                        activeCharacterRig?.let { rig ->
                            CharacterRigBuilder.addAccessory(rig, acc)
                            for (d in acc.getDescendants()) {
                                if (d.isBasePart) place.allParts.remove(d)
                            }
                        }
                    } else if (parentModel != null) {
                        val handle = buildTemporaryNpcHandle(parentModel, hum)
                        CharacterRigBuilder.addAccessory(handle, acc)
                    }
                }
                null
            }
            "ApplyDescription" -> NativeFn { args ->
                val desc = args.firstOrNull() as? RbxInstance
                if (desc != null) {
                    if (isLocal) {
                        activeCharacterRig?.let { rig ->
                            CharacterRigBuilder.applyHumanoidDescription(rig, desc)
                            physics.hipHeight = rig.humanoid.humanoidHipHeight
                        }
                    } else if (parentModel != null) {
                        val handle = buildTemporaryNpcHandle(parentModel, hum)
                        CharacterRigBuilder.applyHumanoidDescription(handle, desc)
                    }
                }
                null
            }
            "GetAppliedDescription" -> NativeFn {
                hum.findFirstChildOfClass("HumanoidDescription")
                    ?: RbxInstance("HD_${hum.id}", "HumanoidDescription", "HumanoidDescription").also { desc ->
                        val rigModel = parentModel
                        rigModel?.findFirstChildOfClass("BodyColors")?.let { bc ->
                            bc.headColor3?.let { desc.properties["HeadColor"] = it }
                            bc.torsoColor3?.let { desc.properties["TorsoColor"] = it }
                            bc.leftArmColor3?.let { desc.properties["LeftArmColor"] = it }
                            bc.rightArmColor3?.let { desc.properties["RightArmColor"] = it }
                            bc.leftLegColor3?.let { desc.properties["LeftLegColor"] = it }
                            bc.rightLegColor3?.let { desc.properties["RightLegColor"] = it }
                        }
                        hum.addChild(desc)
                    }
            }
            "ScaleTo" -> NativeFn { args ->
                val s = (args.firstOrNull() as? Number)?.toFloat() ?: 1f
                if (parentModel != null) scaleModelInstance(parentModel, s)
                null
            }
            "GetScale" -> NativeFn {
                (parentModel?.modelScale ?: hum.humanoidScale).toDouble()
            }
            else -> Unit
        }
    }

    internal fun handleHumanoidSet(hum: RbxInstance, k: String, value: Any?): Boolean {
        val isLocal = hum === localCharHumanoid
        when (k) {
            "Health" -> {
                val hp = (value as? Number)?.toFloat() ?: 100f
                if (isLocal) physics.health = hp else hum.humanoidHealth = hp.coerceIn(0f, hum.humanoidMaxHealth)
            }
            "MaxHealth" -> {
                val mh = ((value as? Number)?.toFloat() ?: 100f).coerceAtLeast(1f)
                if (isLocal) physics.maxHealth = mh else hum.humanoidMaxHealth = mh
            }
            "WalkSpeed" -> {
                val ws = (value as? Number)?.toFloat() ?: 18f
                if (isLocal) physics.walkSpeed = ws else hum.humanoidWalkSpeed = ws
            }
            "JumpPower" -> {
                val jp = (value as? Number)?.toFloat() ?: 52f
                if (isLocal) physics.jumpPower = jp else hum.humanoidJumpPower = jp
            }
            "JumpHeight" -> {
                val jh = ((value as? Number)?.toFloat() ?: 7.2f).coerceAtLeast(0f)
                if (isLocal) physics.jumpHeight = jh else hum.humanoidJumpHeight = jh
            }
            "UseJumpPower" -> hum.humanoidUseJumpPower = (value as? Boolean) ?: true
            "HipHeight" -> {
                val hh = ((value as? Number)?.toFloat() ?: 0f).coerceAtLeast(0f)
                if (isLocal) {
                    physics.hipHeight = hh
                    activeCharacterRig?.baseHipHeight = hh / (activeCharacterRig?.currentScale ?: 1f).coerceAtLeast(0.1f)
                } else {
                    hum.humanoidHipHeight = hh
                }
            }
            "AutoRotate" -> {
                val ar = (value as? Boolean) ?: true
                if (isLocal) physics.autoRotate = ar else hum.humanoidAutoRotate = ar
            }
            "Sit" -> {
                val s = (value as? Boolean) ?: false
                if (isLocal) {
                    if (!s) physics.standUp()
                } else {
                    hum.humanoidSit = s
                }
            }
            "PlatformStand" -> {
                val ps = (value as? Boolean) ?: false
                if (isLocal) physics.platformStand = ps else hum.humanoidPlatformStand = ps
            }
            "RigType" -> {
                val rt = when (value) {
                    is AvatarRigType -> value
                    is String -> if (value.contains("15")) AvatarRigType.R15 else AvatarRigType.R6
                    else -> hum.humanoidRigType
                }
                if (isLocal) physics.rigType = rt else hum.humanoidRigType = rt
            }
            "WalkToPoint" -> if (value is Vec3) hum.humanoidWalkToPoint = value
            else -> return false
        }
        return true
    }

    fun startAllScripts() {
        initLocalCharacterModel()
        refreshWorkspaceNpcList()

        playerGuiFolder.children.clear()
        place.starterGui?.children?.forEach { child ->
            playerGuiFolder.addChild(child.deepClone("_PG"))
        }
        notifyGuiChanged()

        backpackFolder.children.clear()
        ownedTools.clear()
        equippedTool = null
        place.starterPack?.children?.forEach { child ->
            val cloned = child.deepClone("_BP")
            backpackFolder.addChild(cloned)
            if (cloned.className == "Tool") {
                ownedTools.add(cloned)
            }
        }
        onToolsChanged()

        playerScriptsFolder.children.clear()
        place.starterPlayer?.findFirstChild("StarterPlayerScripts")?.children?.forEach { child ->
            playerScriptsFolder.addChild(child.deepClone("_PS"))
        }

        physics.onPartTouched = { part ->
            val parentTool = part.parent?.takeIf { it.className == "Tool" && isDescendantOf(it, place.workspace) }
            if (parentTool != null && part.name == "Handle") {
                pickupWorldTool(parentTool)
            }
            val listeners = touchedListeners[part.id]
            if (!listeners.isNullOrEmpty()) {
                dispatchSignalList(listeners, listOf(localCharHrp), part.name)
            }
        }

        val repFirst = place.root.findFirstChild("ReplicatedFirst")
        val replicatedFirstScripts = mutableListOf<RbxInstance>()
        val otherPlaceScripts = mutableListOf<RbxInstance>()
        for (script in place.scripts) {
            if (isDescendantOf(script, place.starterGui) ||
                isDescendantOf(script, place.starterPack) ||
                isDescendantOf(script, place.starterPlayer)
            ) continue
            if (repFirst != null && isDescendantOf(script, repFirst)) {
                replicatedFirstScripts.add(script)
            } else {
                otherPlaceScripts.add(script)
            }
        }

        for (script in replicatedFirstScripts) {
            runScriptInstance(script)
        }

        for (script in otherPlaceScripts) {
            runScriptInstance(script)
        }

        for (node in playerScriptsFolder.getDescendants()) {
            if (node.className == "LocalScript" || node.className == "Script") {
                runScriptInstance(node)
            }
        }

        for (node in localCharacterModel.getDescendants()) {
            if (node.className == "LocalScript" || node.className == "Script") {
                runScriptInstance(node)
            }
        }

        for (node in playerGuiFolder.getDescendants()) {
            if (node.className == "LocalScript" || node.className == "Script") {
                runScriptInstance(node)
            }
        }

        for (node in backpackFolder.getDescendants()) {
            if (node.className == "LocalScript" || node.className == "Script") {
                runScriptInstance(node)
            }
        }

        if (playerAddedListeners.isNotEmpty()) {
            dispatchSignalList(playerAddedListeners, listOf(localPlayerInstance), "Players")
        }
        if (characterAddedListeners.isNotEmpty()) {
            dispatchSignalList(characterAddedListeners, listOf(localCharacterModel), "Player")
        }
    }

    fun equipOrToggleTool(toolId: String) {
        if (equippedTool?.id == toolId) {
            unequipTools()
            return
        }
        val target = ownedTools.firstOrNull { it.id == toolId } ?: return
        unequipTools()
        backpackFolder.children.remove(target)
        localCharacterModel.addChild(target)
        for (d in target.getDescendants()) {
            if (d.isBasePart) {
                place.allParts.remove(d)
                activeCharacterRig?.rigPartIds?.add(d.id)
            }
        }
        equippedTool = target
        physics.equippedTool = target
        physics.syncRigFromPhysics(0f)
        onToolsChanged()
        dispatchSignalList(toolEquippedListeners[target.id], listOf(MouseProxy), target.name)
    }

    fun unequipTools() {
        val current = equippedTool ?: return
        equippedTool = null
        physics.equippedTool = null
        localCharacterModel.children.remove(current)
        if (current !in backpackFolder.children) {
            backpackFolder.addChild(current)
        }
        onToolsChanged()
        dispatchSignalList(toolUnequippedListeners[current.id], emptyList(), current.name)
    }

    fun activateEquippedTool() {
        val current = equippedTool ?: return
        physics.triggerToolSwing()
        dispatchSignalList(toolActivatedListeners[current.id], emptyList(), current.name)
    }

    fun pickupWorldTool(tool: RbxInstance) {
        if (tool in ownedTools) return
        tool.parent?.children?.remove(tool)
        for (d in tool.getDescendants()) {
            if (d.isBasePart) place.allParts.remove(d)
        }
        backpackFolder.addChild(tool)
        ownedTools.add(tool)
        onToolsChanged()
        for (d in tool.getDescendants()) {
            if (d.className == "LocalScript" || d.className == "Script") {
                runScriptInstance(d)
            }
        }
    }

    private fun findInstanceById(id: String): RbxInstance? {
        place.findInstanceById(id)?.let { return it }
        if (localAvatarAnimatorInstance.id == id) return localAvatarAnimatorInstance
        if (localCharacterModel.id == id) return localCharacterModel
        localCharacterModel.getDescendants().firstOrNull { it.id == id }?.let { return it }
        playerGuiFolder.getDescendants().firstOrNull { it.id == id }?.let { return it }
        backpackFolder.getDescendants().firstOrNull { it.id == id }?.let { return it }
        return localPlayerInstance.getDescendants().firstOrNull { it.id == id }
    }

    fun fireGuiButtonClick(guiId: String) {
        dispatchSignalList(guiClickListeners[guiId], emptyList(), "PlayerGui")
        notifyGuiChanged()
    }

    fun fireTextBoxFocused(guiId: String) {
        val tb = findInstanceById(guiId)
        if (tb != null && tb.clearTextOnFocus && tb.textEditable && tb.labelText.isNotEmpty()) {
            tb.labelText = ""
            dispatchSignalList(propChangedListeners["$guiId:Text"], emptyList(), tb.name)
            notifyGuiChanged()
        }
        dispatchSignalList(textBoxFocusedListeners[guiId], emptyList(), tb?.name ?: "TextBox")
    }

    fun updateTextBoxText(guiId: String, newText: String) {
        val tb = findInstanceById(guiId) ?: return
        if (!tb.textEditable) return
        if (tb.labelText != newText) {
            tb.labelText = newText
            dispatchSignalList(propChangedListeners["$guiId:Text"], emptyList(), tb.name)
            notifyGuiChanged()
        }
    }

    fun fireTextBoxFocusLost(guiId: String, enterPressed: Boolean) {
        val tb = findInstanceById(guiId)
        dispatchSignalList(
            textBoxFocusLostListeners[guiId],
            listOf(enterPressed, null),
            tb?.name ?: "TextBox"
        )
    }

    fun fireProximityPrompt(promptId: String) {
        dispatchSignalList(promptListeners[promptId], listOf(localPlayerInstance), "ProximityPrompt")
    }

    fun fireClickDetector(detectorId: String) {
        dispatchSignalList(clickDetectorListeners[detectorId], listOf(localPlayerInstance), "ClickDetector")
    }

    fun fireDragDetectorEvent(detectorId: String, eventName: String, deltaPx: Vec2) {
        val args = listOf(localPlayerInstance, Vec3(deltaPx.x, deltaPx.y, 0f))
        when (eventName) {
            "DragStart" -> dispatchSignalList(dragStartListeners[detectorId], args, "DragDetector")
            "DragContinue" -> dispatchSignalList(dragContinueListeners[detectorId], args, "DragDetector")
            "DragEnd" -> dispatchSignalList(dragEndListeners[detectorId], args, "DragDetector")
        }
        notifyGuiChanged()
    }

    fun fireJumpRequest() {
        dispatchSignalList(uisJumpRequestListeners, emptyList(), "UserInputService")
    }

    fun fireUserInput(began: Boolean, keyName: String, isTouch: Boolean = false) {
        val isMouse = keyName.startsWith("MouseButton")
        val resolvedKey = when {
            isTouch || isMouse -> "Unknown"
            else -> keyName
        }
        val inputType = when {
            isTouch -> "Touch"
            isMouse -> keyName
            else -> "Keyboard"
        }
        if (began) {
            if (!isTouch && !isMouse && resolvedKey != "Unknown") pressedKeys.add(resolvedKey)
            if (isMouse) pressedMouseButtons.add(keyName)
        } else {
            if (!isTouch && !isMouse && resolvedKey != "Unknown") pressedKeys.remove(resolvedKey)
            if (isMouse) pressedMouseButtons.remove(keyName)
        }
        val inputObj = mutableMapOf<Any?, Any?>(
            "UserInputType" to RbxEnumItem("UserInputType", inputType, when (inputType) {
                "MouseButton1" -> 0; "MouseButton2" -> 1; "Touch" -> 7; else -> 8
            }),
            "UserInputState" to if (began) "Begin" else "End",
            "KeyCode" to RbxEnumItem("KeyCode", resolvedKey, resolvedKey.hashCode() and 0x1FF),
            "Position" to Vec3(currentCameraProxy.viewportWidth * 0.5f, currentCameraProxy.viewportHeight * 0.5f, 0f),
            "Delta" to Vec3.ZERO
        )
        if (began) {
            dispatchSignalList(uisInputBeganListeners, listOf(inputObj, false), "UserInputService")
            if (isTouch) {
                dispatchSignalList(uisTouchTapListeners, listOf(mutableMapOf<Any?, Any?>(), false), "UserInputService")
            }
        } else {
            dispatchSignalList(uisInputEndedListeners, listOf(inputObj, false), "UserInputService")
        }
    }

    fun fireContextAction(actionName: String, state: String = "Begin") {
        val action = boundContextActions[actionName] ?: return
        scope.launch {
            try {
                opsBudget = 0
                action.callback(listOf(actionName, state, mutableMapOf<Any?, Any?>("UserInputType" to RbxEnumItem("UserInputType", "Touch", 7))))
            } catch (e: Exception) {
                onConsoleLog(ConsoleEntry.Level.ERROR, "ContextActionService", e.message ?: "Context action error")
            }
        }
    }

    internal fun dispatchSignalList(list: MutableList<SignalEntry>?, args: List<Any?>, source: String) {
        if (list.isNullOrEmpty()) return
        val copy = list.toList()
        for (entry in copy) {
            if (!entry.active) continue
            if (entry.once) {
                entry.active = false
                list.remove(entry)
            }
            val sName = entry.scriptName.ifEmpty { source }
            val launchCtx = LuauCallContext(sName, runContext = entry.runContext).apply {
                frames.addLast(CallFrame(sName, "<signal:$source>", 0))
            }
            scope.launch(launchCtx) {
                try {
                    opsBudget = 0
                    entry.fn(args)
                } catch (e: Exception) {
                    if (e !is kotlinx.coroutines.CancellationException) {
                        onConsoleLog(ConsoleEntry.Level.ERROR, sName, e.message ?: "Callback error")
                    }
                }
            }
        }
    }

    internal fun enqueueRemoteTask(task: () -> Unit) {
        synchronized(remoteQueueLock) {
            pendingRemoteQueue.addLast(task)
        }
    }

    internal fun deepCopyRemoteValue(
        v: Any?,
        seen: IdentityHashMap<Any, Any> = IdentityHashMap()
    ): Any? = when (v) {
        null, is Boolean, is Number, is String, is Vec2, is Vec3, is CFrame, is Color3,
        is UDim, is UDim2, is TweenInfo, is RbxBrickColor, is RbxRay, is RbxRect,
        is NumberRange, is RbxEnumItem, is Enum<*>, is RbxInstance, is LuauBuffer,
        is LuauSharedTable -> v
        is ScriptFn, is NativeFn, is LuauBytecodeClosure, is CoroutineProxy, is TaskHandle -> null
        is Map<*, *> -> {
            seen[v]?.let { return it }
            val copy = mutableMapOf<Any?, Any?>()
            seen[v] = copy
            for ((mk, mv) in v) {
                val ck = deepCopyRemoteValue(mk, seen)
                val cv = deepCopyRemoteValue(mv, seen)
                if (ck != null && cv != null) {
                    copy[ck] = cv
                }
            }
            copy
        }
        else -> v
    }

    fun step(dt: Float) {
        simTime += dt
        opsBudget = 0
        sliceOps = 0
        val remoteBatch = synchronized(remoteQueueLock) {
            if (pendingRemoteQueue.isEmpty()) emptyList()
            else pendingRemoteQueue.toList().also { pendingRemoteQueue.clear() }
        }
        for (remoteTask in remoteBatch) {
            remoteTask()
        }
        while (true) {
            val cb = pendingMainCallbacks.poll() ?: break
            cb()
        }
        syncLocalCharacterModel()

        val deadNow = physics.health <= 0f
        if (deadNow && !humanoidWasDead) {
            humanoidWasDead = true
            dispatchSignalList(humanoidDiedListeners, emptyList(), "Humanoid")
            dispatchSignalList(characterRemovingListeners, listOf(localCharacterModel), "Player")
        } else if (!deadNow && humanoidWasDead) {
            humanoidWasDead = false
            syncLocalCharacterModel()
            dispatchSignalList(characterAddedListeners, listOf(localCharacterModel), "Player")
        }

        stepNpcHumanoids(dt)

        while (true) {
            val item = synchronized(sleepLock) {
                if (sleepQueue.isNotEmpty() && sleepQueue.peek()!!.wakeTime <= simTime) {
                    sleepQueue.poll()
                } else null
            } ?: break
            if (item.cont.isActive) {
                opsBudget = 0
                sliceOps = 0
                item.cont.resume(dt.toDouble())
            }
        }

        if (activeTweens.isNotEmpty()) {
            val copy = activeTweens.toList()
            for (tween in copy) {
                if (tween.step(dt)) {
                    activeTweens.remove(tween)
                    dispatchSignalList(tween.completedListeners, listOf(tween.playbackState), "TweenService")
                }
            }
        }

        animationEngine.step(
            dt = dt,
            avatarHumanoid = localCharHumanoid,
            avatarAnimator = localAvatarAnimatorInstance,
            avatarCharacter = localCharacterModel
        )
        physics.avatarPoseOverrides = animationEngine.activeAvatarPoseOverrides

        while (true) {
            val expired = synchronized(debrisQueue) {
                if (debrisQueue.isNotEmpty() && debrisQueue.peek()!!.destroyTime <= simTime) {
                    debrisQueue.poll()
                } else null
            } ?: break
            if (expired.target.parent != null) {
                destroyRbxInstance(expired.target)
            }
        }

        if (heartbeatListeners.isNotEmpty()) {
            dispatchSignalList(heartbeatListeners, listOf(dt.toDouble()), "Heartbeat")
        }
    }

    fun stop() {
        for (handler in bindToCloseHandlers.toList()) {
            scope.launch {
                runCatching { handler(emptyList()) }
            }
        }
        scope.cancel()
        pendingMainCallbacks.clear()
        synchronized(remoteQueueLock) { pendingRemoteQueue.clear() }
        synchronized(sleepLock) { sleepQueue.clear() }
        synchronized(debrisQueue) { debrisQueue.clear() }
        serverG.clear()
        clientG.clear()
        serverSharedTable.clear()
        clientSharedTable.clear()
        frozenTables.clear()
        heartbeatListeners.clear()
        touchedListeners.clear()
        guiClickListeners.clear()
        promptListeners.clear()
        clickDetectorListeners.clear()
        dragStartListeners.clear()
        dragContinueListeners.clear()
        dragEndListeners.clear()
        toolEquippedListeners.clear()
        toolUnequippedListeners.clear()
        toolActivatedListeners.clear()
        remoteServerEventListeners.clear()
        remoteClientEventListeners.clear()
        remoteServerInvokeHandlers.clear()
        remoteClientInvokeHandlers.clear()
        bindableEventListeners.clear()
        bindableInvokeHandlers.clear()
        explosionHitListeners.clear()
        actorMessageBindings.clear()
        parallelDepth = 0
        virtualPlayers.clear()
        LuauSharedTableRegistry.clearAll()
        scriptContextErrorListeners.clear()
        childAddedListeners.clear()
        childRemovedListeners.clear()
        descendantAddedListeners.clear()
        descendantRemovingListeners.clear()
        ancestryChangedListeners.clear()
        propChangedListeners.clear()
        instanceChangedListeners.clear()
        attrChangedListeners.clear()
        waitForChildQueue.clear()
        uisJumpRequestListeners.clear()
        uisInputBeganListeners.clear()
        uisInputEndedListeners.clear()
        uisInputChangedListeners.clear()
        uisTouchTapListeners.clear()
        pressedKeys.clear()
        pressedMouseButtons.clear()
        proximityPromptTriggeredGlobalListeners.clear()
        textChatMessageReceivedListeners.clear()
        guiMenuOpenedListeners.clear()
        guiMenuClosedListeners.clear()
        playerAddedListeners.clear()
        playerRemovingListeners.clear()
        characterAddedListeners.clear()
        characterRemovingListeners.clear()
        humanoidDiedListeners.clear()
        npcDiedListeners.clear()
        humanoidStateChangedListeners.clear()
        humanoidRunningListeners.clear()
        humanoidJumpingListeners.clear()
        humanoidFreeFallingListeners.clear()
        humanoidSeatedListeners.clear()
        humanoidClimbingListeners.clear()
        humanoidSwimmingListeners.clear()
        humanoidMoveToFinishedListeners.clear()
        workspaceNpcHumanoids.clear()
        npcLastHealth.clear()
        activeNpcMoves.clear()
        activeCharacterRig = null
        soundEndedListeners.clear()
        bindToCloseHandlers.clear()
        activeTweens.clear()
        moduleCache.clear()
        requiringModules.clear()
        collectionAddedListeners.clear()
        collectionRemovedListeners.clear()
        boundContextActions.clear()
        onContextActionsChanged()
        promptGamePassFinishedListeners.clear()
        promptProductFinishedListeners.clear()
        textBoxFocusedListeners.clear()
        textBoxFocusLostListeners.clear()
        animationEngine.clear()
        trackProxyMap.clear()
        physics.avatarPoseOverrides = emptyMap()
        coroutineStack.clear()
        starterGuiCoreState.clear()
        starterGuiCoreGuiEnabled.clear()
        stubServiceProxies.clear()
    }

    internal inner class AnimationTrackProxy(val state: AnimationTrackState) {
        val stoppedListeners = mutableListOf<SignalEntry>()
        val didLoopListeners = mutableListOf<SignalEntry>()
        val keyframeReachedListeners = mutableListOf<SignalEntry>()
        val markerReachedListeners = HashMap<String, MutableList<SignalEntry>>()

        init {
            state.stoppedListeners.add {
                dispatchSignalList(stoppedListeners, emptyList(), "AnimationTrack")
            }
            state.didLoopListeners.add {
                dispatchSignalList(didLoopListeners, emptyList(), "AnimationTrack")
            }
            state.keyframeReachedListeners.add { kfName ->
                dispatchSignalList(keyframeReachedListeners, listOf(kfName), "AnimationTrack")
            }
        }

        fun getMarkerSignal(markerName: String): SignalProxy {
            val list = markerReachedListeners.getOrPut(markerName) {
                state.markerReachedListeners.getOrPut(markerName) { mutableListOf() }.add { param ->
                    dispatchSignalList(markerReachedListeners[markerName], listOf(param), "AnimationTrack")
                }
                mutableListOf()
            }
            return SignalProxy(this@LuauRuntime, list)
        }
    }

    internal fun getOrCreateTrackProxy(state: AnimationTrackState): AnimationTrackProxy {
        return trackProxyMap.getOrPut(state) { AnimationTrackProxy(state) }
    }

    internal fun pageLayoutChildren(pageLayout: RbxInstance): List<RbxInstance> {
        val p = pageLayout.parent ?: return emptyList()
        return p.children
            .filter {
                it.isGuiElement &&
                    !it.className.startsWith("UI") &&
                    it.className !in setOf("ScreenGui", "BillboardGui", "SurfaceGui")
            }
            .sortedWith(compareBy<RbxInstance> { it.layoutOrder }.thenBy { it.zIndex })
    }

    internal class SignalProxy(
        private val rt: LuauRuntime,
        private val list: MutableList<SignalEntry>
    ) {
        fun connect(
            fn: suspend (List<Any?>) -> Any?,
            once: Boolean = false,
            scriptName: String = "",
            runContext: ScriptRunContext = ScriptRunContext.Server
        ): ConnectionProxy {
            val entry = SignalEntry(fn = fn, once = once, scriptName = scriptName, runContext = runContext)
            list.add(entry)
            return ConnectionProxy(entry, list)
        }
        suspend fun awaitNext(): Any? {
            val args = suspendCancellableCoroutine<List<Any?>> { cont ->
                val entry = SignalEntry(
                    fn = { firedArgs ->
                        if (cont.isActive) cont.resume(firedArgs)
                        null
                    },
                    once = true
                )
                list.add(entry)
            }
            return when (args.size) {
                0 -> null
                1 -> args[0]
                else -> MultiReturn(args)
            }
        }
    }

    internal class TweenProxy(
        private val rt: LuauRuntime,
        val target: RbxInstance,
        val info: TweenInfo,
        val goals: Map<String, Any?>
    ) {
        var playbackState: String = "Begin"
        val completedListeners = mutableListOf<SignalEntry>()
        private var elapsed = 0f
        private var delayLeft = info.delayTime
        private var currentRepeat = 0
        private var reversing = false
        private val startValues = HashMap<String, Any?>()

        fun play() {
            captureStartValues()
            elapsed = 0f
            delayLeft = info.delayTime
            currentRepeat = 0
            reversing = false
            playbackState = "Playing"
            rt.activeTweens.removeAll { it.target === target }
            rt.activeTweens.add(this)
        }

        fun cancel() {
            playbackState = "Cancelled"
            rt.activeTweens.remove(this)
            rt.dispatchSignalList(completedListeners, listOf("Cancelled"), "TweenService")
        }

        fun pause() {
            playbackState = "Paused"
            rt.activeTweens.remove(this)
        }

        private fun captureStartValues() {
            startValues.clear()
            for (k in goals.keys) {
                startValues[k] = when (k) {
                    "Position" -> if (target.isGuiElement) target.guiPosition else target.cframe.position
                    "CFrame" -> target.cframe
                    "Size" -> if (target.isGuiElement) target.guiSize else target.size
                    "Color" -> when (target.className) {
                        "UIStroke" -> target.strokeColor
                        "UIGradient" -> target.gradientColors.firstOrNull()?.value ?: Color3.WHITE
                        else -> target.color
                    }
                    "Transparency" -> if (target.className == "UIStroke") target.strokeTransparency.toDouble() else target.transparency.toDouble()
                    "Thickness" -> target.strokeThickness.toDouble()
                    "CornerRadius" -> target.cornerRadius
                    "Scale" -> target.uiScale.toDouble()
                    "BackgroundColor3" -> target.backgroundColor
                    "BackgroundTransparency" -> target.backgroundTransparency.toDouble()
                    "BorderColor3" -> target.borderColor
                    "TextColor3" -> target.textColor
                    "TextTransparency" -> target.textTransparency.toDouble()
                    "ImageTransparency" -> target.imageTransparency.toDouble()
                    "ImageColor3" -> target.imageColor
                    "CanvasPosition" -> target.canvasPosition
                    "Rotation" -> if (target.className == "UIGradient") target.gradientRotation.toDouble() else target.guiRotation.toDouble()
                    "Volume" -> target.soundVolume.toDouble()
                    "Value" -> target.valueData
                    else -> null
                }
            }
        }

        fun step(dt: Float): Boolean {
            if (playbackState != "Playing") return true
            if (delayLeft > 0f) {
                delayLeft -= dt
                return false
            }
            val dur = info.time.coerceAtLeast(0.016f)
            elapsed += dt
            var rawT = (elapsed / dur).coerceIn(0f, 1f)
            if (reversing) rawT = 1f - rawT
            val eased = LuauTweenHelper.applyEasing(rawT, info.easingStyle, info.easingDirection)

            var guiDirty = false
            for ((k, goal) in goals) {
                val start = startValues[k] ?: continue
                when {
                    k == "Position" && start is Vec3 && goal is Vec3 -> {
                        target.cframe = target.cframe.copy(position = LuauTweenHelper.lerpVec3(start, goal, eased))
                        if (target.isBasePart && target.anchored) rt.place.staticPhysicsRevision++
                    }
                    k == "Position" && start is UDim2 && goal is UDim2 -> {
                        target.guiPosition = LuauTweenHelper.lerpUDim2(start, goal, eased)
                        guiDirty = true
                    }
                    k == "CFrame" && start is CFrame && goal is CFrame -> {
                        target.cframe = LuauTweenHelper.lerpCFrame(start, goal, eased)
                        if (target.isBasePart && target.anchored) rt.place.staticPhysicsRevision++
                    }
                    k == "Size" && start is Vec3 && goal is Vec3 -> {
                        target.size = LuauTweenHelper.lerpVec3(start, goal, eased)
                        target.cachedBoundingRadius = target.size.length() * 0.5f
                        if (target.isBasePart && target.anchored) rt.place.staticPhysicsRevision++
                    }
                    k == "Size" && start is UDim2 && goal is UDim2 -> {
                        target.guiSize = LuauTweenHelper.lerpUDim2(start, goal, eased)
                        guiDirty = true
                    }
                    k == "Color" && start is Color3 && goal is Color3 -> {
                        val lerped = LuauTweenHelper.lerpColor3(start, goal, eased)
                        when (target.className) {
                            "UIStroke" -> { target.strokeColor = lerped; guiDirty = true }
                            "UIGradient" -> { target.gradientColors = ColorSequence.single(lerped).keypoints; guiDirty = true }
                            "PointLight", "SpotLight", "SurfaceLight" -> {
                                target.lightColor = lerped
                                target.color = lerped
                                rt.place.lightsRevision++
                            }
                            else -> {
                                target.color = lerped
                                if (target.isBasePart && target.anchored) rt.place.staticVisualRevision++
                            }
                        }
                    }
                    k == "Transparency" && start is Number && goal is Number -> {
                        val v = (start.toFloat() + (goal.toFloat() - start.toFloat()) * eased).coerceIn(0f, 1f)
                        if (target.className == "UIStroke") {
                            target.strokeTransparency = v
                            guiDirty = true
                        } else {
                            target.transparency = v
                            if (target.isBasePart && target.anchored) rt.place.staticVisualRevision++
                        }
                    }
                    k == "Thickness" && start is Number && goal is Number -> {
                        target.strokeThickness = (start.toFloat() + (goal.toFloat() - start.toFloat()) * eased).coerceAtLeast(0f)
                        guiDirty = true
                    }
                    k == "CornerRadius" && start is UDim && goal is UDim -> {
                        target.cornerRadius = UDim(
                            start.scale + (goal.scale - start.scale) * eased,
                            (start.offset + (goal.offset - start.offset) * eased).toInt()
                        )
                        guiDirty = true
                    }
                    k == "Scale" && start is Number && goal is Number -> {
                        target.uiScale = (start.toFloat() + (goal.toFloat() - start.toFloat()) * eased).coerceIn(0.05f, 10f)
                        guiDirty = true
                    }
                    k == "BackgroundColor3" && start is Color3 && goal is Color3 -> {
                        target.backgroundColor = LuauTweenHelper.lerpColor3(start, goal, eased)
                        guiDirty = true
                    }
                    k == "BackgroundTransparency" && start is Number && goal is Number -> {
                        target.backgroundTransparency = (start.toFloat() + (goal.toFloat() - start.toFloat()) * eased).coerceIn(0f, 1f)
                        guiDirty = true
                    }
                    k == "BorderColor3" && start is Color3 && goal is Color3 -> {
                        target.borderColor = LuauTweenHelper.lerpColor3(start, goal, eased)
                        guiDirty = true
                    }
                    k == "TextColor3" && start is Color3 && goal is Color3 -> {
                        target.textColor = LuauTweenHelper.lerpColor3(start, goal, eased)
                        guiDirty = true
                    }
                    k == "TextTransparency" && start is Number && goal is Number -> {
                        target.textTransparency = (start.toFloat() + (goal.toFloat() - start.toFloat()) * eased).coerceIn(0f, 1f)
                        guiDirty = true
                    }
                    k == "ImageTransparency" && start is Number && goal is Number -> {
                        target.imageTransparency = (start.toFloat() + (goal.toFloat() - start.toFloat()) * eased).coerceIn(0f, 1f)
                        guiDirty = true
                    }
                    k == "ImageColor3" && start is Color3 && goal is Color3 -> {
                        target.imageColor = LuauTweenHelper.lerpColor3(start, goal, eased)
                        guiDirty = true
                    }
                    k == "CanvasPosition" && start is Vec2 && goal is Vec2 -> {
                        target.canvasPosition = Vec2(
                            start.x + (goal.x - start.x) * eased,
                            start.y + (goal.y - start.y) * eased
                        )
                        guiDirty = true
                    }
                    k == "Rotation" && start is Number && goal is Number -> {
                        val rot = start.toFloat() + (goal.toFloat() - start.toFloat()) * eased
                        if (target.className == "UIGradient") {
                            target.gradientRotation = rot
                        } else {
                            target.guiRotation = rot
                        }
                        guiDirty = true
                    }
                    k == "Volume" && start is Number && goal is Number -> {
                        target.soundVolume = (start.toFloat() + (goal.toFloat() - start.toFloat()) * eased).coerceIn(0f, 4f)
                    }
                    k == "Value" -> when {
                        start is Number && goal is Number ->
                            target.valueData = start.toDouble() + (goal.toDouble() - start.toDouble()) * eased
                        start is Vec3 && goal is Vec3 ->
                            target.valueData = LuauTweenHelper.lerpVec3(start, goal, eased)
                        start is Color3 && goal is Color3 ->
                            target.valueData = LuauTweenHelper.lerpColor3(start, goal, eased)
                        start is CFrame && goal is CFrame ->
                            target.valueData = LuauTweenHelper.lerpCFrame(start, goal, eased)
                        start is UDim2 && goal is UDim2 ->
                            target.valueData = LuauTweenHelper.lerpUDim2(start, goal, eased)
                    }
                }
            }
            if (guiDirty) rt.notifyGuiChanged()

            if (elapsed >= dur) {
                if (info.reverses && !reversing) {
                    reversing = true
                    elapsed = 0f
                    return false
                }
                if (info.repeatCount < 0 || currentRepeat < info.repeatCount) {
                    currentRepeat++
                    reversing = false
                    elapsed = 0f
                    return false
                }
                playbackState = "Completed"
                return true
            }
            return false
        }
    }

    internal suspend fun requireModule(mod: Any?): Any? {
        val inst = mod as? RbxInstance ?: throw IllegalArgumentException("require expects a ModuleScript")
        val callerCtx = currentRunContext()
        val cacheKey = "${inst.id}:${callerCtx.name}"
        if (moduleCache.containsKey(cacheKey)) return moduleCache[cacheKey]
        if (cacheKey in requiringModules) {
            throw IllegalStateException("Cyclic ModuleScript require on '${inst.name}'")
        }
        requiringModules.add(cacheKey)
        try {
            if (inst.scriptSource.isBlank()) {
                val bc = inst.scriptBytecode
                if (bc != null) {
                    val module = LuauBytecodeVm.decode(bc)
                    if (module != null && module.mainProtoId in module.protos.indices) {
                        opsBudget = 0
                        sliceOps = 0
                        val env = createRootEnv(inst, callerCtx)
                        val exported = LuauBytecodeVm.executeModule(module, env, vmHost)
                        moduleCache[cacheKey] = exported
                        return exported
                    }
                }
                val empty = mutableMapOf<Any?, Any?>()
                moduleCache[cacheKey] = empty
                return empty
            }
            opsBudget = 0
            sliceOps = 0
            val stmts = Parser(Lexer(inst.scriptSource).tokenize(), inst.name).parseBlock()
            val rootSlots = Resolver.resolveBlock(stmts)
            val env = createRootEnv(inst, callerCtx, rootSlots)
            var exported: Any? = null
            val ctx = kotlin.coroutines.coroutineContext[LuauCallContext]
            ctx?.frames?.addLast(CallFrame(inst.name, "<module>", 1))
            try {
                evalBlock(stmts, env, ctx)
            } catch (ret: ReturnException) {
                exported = ret.value
            } catch (_: BreakException) {
            } catch (_: ContinueException) {
            } finally {
                if (ctx != null) ctx.frames.removeLastOrNull()
            }
            moduleCache[cacheKey] = exported
            return exported
        } finally {
            requiringModules.remove(cacheKey)
        }
    }

    internal fun attachInstanceToParent(inst: RbxInstance, parent: RbxInstance) {
        val oldParent = inst.parent
        if (oldParent != null && oldParent !== parent) {
            oldParent.children.remove(inst)
            dispatchSignalList(childRemovedListeners[oldParent.id], listOf(inst), oldParent.name)
            var oldAnc: RbxInstance? = oldParent
            while (oldAnc != null) {
                dispatchSignalList(descendantRemovingListeners[ancOrNull(oldAnc).id], listOf(inst), oldAnc.name)
                oldAnc = oldAnc.parent
            }
        }
        parent.addChild(inst)
        place.registerSubtree(inst)
        val inLocalChar = parent === localCharacterModel || isDescendantOf(parent, localCharacterModel)
        val inWorkspace = parent === place.workspace || isDescendantOf(parent, place.workspace)
        fun registerSubtree(node: RbxInstance) {
            place.registerInstance(node)
            if (inLocalChar) {
                if (node.isBasePart) {
                    place.allParts.remove(node)
                    activeCharacterRig?.rigPartIds?.add(node.id)
                }
            } else if (node.isBasePart && node !in place.allParts) {
                place.allParts.add(node)
                place.staticPhysicsRevision++
                if (place.highlights.isNotEmpty()) place.highlightRevision++
            }
            if (node.className == "PointLight" || node.className == "SpotLight" || node.className == "SurfaceLight") {
                place.lightsRevision++
            }
            if (node.className == "Humanoid" && inWorkspace && !inLocalChar && node !== localCharHumanoid && node !in workspaceNpcHumanoids) {
                workspaceNpcHumanoids.add(node)
                npcLastHealth[node.id] = node.humanoidHealth
            }
            if (node.className in CONSTRAINT_CLASSES && node !in place.constraints) {
                place.constraints.add(node)
            }
            if ((node.className == "Beam" || node.className == "Trail") && node !in place.beamsAndTrails) {
                place.beamsAndTrails.add(node)
            }
            if (node.className == "Highlight") {
                if (node !in place.highlights) place.highlights.add(node)
                place.highlightRevision++
            }
            if ((node.className == "Sound" || node.className == "AudioPlayer" || node.className == "AudioDeviceInput") && node !in place.sounds) {
                place.sounds.add(node)
            }
            if ((node.className == "AudioEmitter" || node.className == "AudioPlayer" || node.className == "AudioDeviceInput") && node !in place.audioEmitters) {
                place.audioEmitters.add(node)
            }
            if (node.className == "AudioListener" && node !in place.audioListeners) {
                place.audioListeners.add(node)
            }
            if (node.className == "Wire" && node !in place.audioWires) {
                place.audioWires.add(node)
            }
            if (inWorkspace && node.className == "SurfaceGui" && node !in place.surfaceGuis) {
                place.surfaceGuis.add(node)
            }
            if (inWorkspace && node.className == "BillboardGui" && node !in place.billboardGuis) {
                place.billboardGuis.add(node)
            }
        }
        registerSubtree(inst)
        if (inWorkspace || inst.children.isNotEmpty()) {
            for (d in inst.getDescendants()) {
                registerSubtree(d)
            }
        }
        if (inLocalChar) {
            activeCharacterRig?.let { rig ->
                if (inst.isBasePart || inst.className == "Motor6D" || inst.className == "Attachment") {
                    rig.rebuildIndices()
                }
                if (inst.className == "Accessory" || inst.className == "Hat") {
                    CharacterRigBuilder.addAccessory(rig, inst)
                } else if (inst.className in setOf("BodyColors", "Shirt", "Pants", "ShirtGraphic", "CharacterMesh", "HumanoidDescription", "Decal")) {
                    if (inst.className == "HumanoidDescription") {
                        CharacterRigBuilder.applyHumanoidDescription(rig, inst)
                    } else {
                        CharacterRigBuilder.applyAppearanceToRig(rig)
                    }
                }
            }
        } else if (inWorkspace) {
            val npcModel = inst.parent?.takeIf { it.className == "Model" && it.findFirstChildOfClass("Humanoid") != null }
                ?: inst.findFirstAncestorOfClass("Model")?.takeIf { it.findFirstChildOfClass("Humanoid") != null }
            if (npcModel != null && inst.className in setOf("BodyColors", "Shirt", "Pants", "ShirtGraphic", "Accessory", "Hat", "CharacterMesh")) {
                val npcHum = npcModel.findFirstChildOfClass("Humanoid")
                if (npcHum != null) {
                    val npcHandle = buildTemporaryNpcHandle(npcModel, npcHum)
                    CharacterRigBuilder.applyAppearanceToRig(npcHandle)
                }
            }
        }
        if (inst.isGuiElement || isDescendantOf(inst, playerGuiFolder)) notifyGuiChanged()
        if (parent === place.lightingInstance || parent.className == "Lighting" || parent.className == "Terrain") {
            syncLightingFromChild(inst)
        }
        syncLeaderstatsIfNeeded()

        waitForChildQueue[parent.id]?.let { queue ->
            val matched = queue.filter { it.childName == inst.name }
            if (matched.isNotEmpty()) {
                queue.removeAll(matched.toSet())
                for (w in matched) {
                    if (w.cont.isActive) {
                        opsBudget = 0
                        w.cont.resume(inst)
                    }
                }
            }
        }
        dispatchSignalList(childAddedListeners[parent.id], listOf(inst), parent.name)
        var anc: RbxInstance? = parent
        while (anc != null) {
            dispatchSignalList(descendantAddedListeners[anc.id], listOf(inst), anc.name)
            anc = anc.parent
        }
        dispatchSignalList(ancestryChangedListeners[inst.id], listOf(inst, parent), inst.name)
        for (d in inst.getDescendants()) {
            dispatchSignalList(ancestryChangedListeners[d.id], listOf(inst, parent), d.name)
        }
        if (inst.className == "Explosion" && inWorkspace) {
            triggerExplosion(inst)
        }
    }

    private fun ancOrNull(a: RbxInstance): RbxInstance = a

    private fun triggerExplosion(exp: RbxInstance) {
        val radius = exp.lightRange.coerceAtLeast(0f)
        if (radius <= 0f) return
        val pressure = exp.motorMaxTorque
        val jointPct = (exp.properties["DestroyJointRadiusPercent"] as? Number)?.toFloat() ?: 1f
        val jointRadius = radius * jointPct.coerceIn(0f, 1f)
        val center = exp.moverTargetPos
        val hitListeners = explosionHitListeners[exp.id]
        for (p in place.allParts.toList()) {
            val delta = p.cframe.position - center
            val dist = delta.length()
            if (dist <= radius) {
                if (!p.anchored && pressure > 0f) {
                    val dir = if (dist > 0.001f) delta * (1f / dist) else Vec3(0f, 1f, 0f)
                    val falloff = (1f - dist / radius).coerceIn(0.05f, 1f)
                    val impulseSpeed = ((pressure / 25000f) * falloff).coerceIn(2f, 120f)
                    p.velocity += dir * impulseSpeed + Vec3(0f, impulseSpeed * 0.25f, 0f)
                }
                if (dist <= jointRadius) {
                    place.constraints.removeAll { c ->
                        c.className in setOf("Weld", "WeldConstraint", "ManualWeld", "Glue", "Snap") &&
                            (c.part0 === p || c.part1 === p || c.parent === p)
                    }
                }
                dispatchSignalList(hitListeners, listOf(p, dist.toDouble()), exp.name)
            }
        }
        val avatarDist = (physics.avatarPos - center).length()
        if (avatarDist <= radius) {
            val dir = if (avatarDist > 0.001f) (physics.avatarPos - center) * (1f / avatarDist) else Vec3(0f, 1f, 0f)
            val falloff = (1f - avatarDist / radius).coerceIn(0.05f, 1f)
            val speed = ((pressure / 30000f) * falloff).coerceIn(2f, 90f)
            physics.applyAvatarImpulse(dir * speed + Vec3(0f, speed * 0.2f, 0f))
            dispatchSignalList(hitListeners, listOf(localCharHrp, avatarDist.toDouble()), exp.name)
        }
    }

    internal fun computeModelBoundingBox(model: RbxInstance): Pair<CFrame, Vec3> {
        val parts = model.getDescendants().filter { it.isBasePart }
        if (parts.isEmpty()) {
            return (model.worldPivot ?: CFrame.IDENTITY) to Vec3.ZERO
        }
        val refRot = (model.primaryPart?.cframe ?: CFrame.IDENTITY).copy(position = Vec3.ZERO)
        val invRef = refRot.inverse()
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var minZ = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        var maxZ = Float.NEGATIVE_INFINITY
        for (p in parts) {
            val h = p.size * 0.5f
            val corners = arrayOf(
                Vec3(-h.x, -h.y, -h.z), Vec3(h.x, -h.y, -h.z),
                Vec3(-h.x, h.y, -h.z), Vec3(h.x, h.y, -h.z),
                Vec3(-h.x, -h.y, h.z), Vec3(h.x, -h.y, h.z),
                Vec3(-h.x, h.y, h.z), Vec3(h.x, h.y, h.z)
            )
            for (c in corners) {
                val wp = p.cframe.pointToWorldSpace(c)
                val lp = invRef.pointToObjectSpace(wp)
                if (lp.x < minX) minX = lp.x
                if (lp.y < minY) minY = lp.y
                if (lp.z < minZ) minZ = lp.z
                if (lp.x > maxX) maxX = lp.x
                if (lp.y > maxY) maxY = lp.y
                if (lp.z > maxZ) maxZ = lp.z
            }
        }
        val localCenter = Vec3((minX + maxX) * 0.5f, (minY + maxY) * 0.5f, (minZ + maxZ) * 0.5f)
        val worldCenter = refRot.pointToWorldSpace(localCenter)
        val size = Vec3(maxX - minX, maxY - minY, maxZ - minZ)
        return refRot.copy(position = worldCenter) to size
    }

    internal fun computeModelPivot(model: RbxInstance): CFrame {
        model.worldPivot?.let { return it }
        model.primaryPart?.let { return it.cframe * it.pivotOffset }
        return computeModelBoundingBox(model).first
    }

    internal fun pivotInstanceTo(inst: RbxInstance, targetCf: CFrame) {
        if (inst === localCharacterModel) {
            physics.teleportAvatarTo(targetCf.position)
            inst.worldPivot = targetCf
            syncLocalCharacterModel()
            return
        }
        if (inst.isBasePart) {
            inst.cframe = targetCf * inst.pivotOffset.inverse()
            if (inst.anchored) place.staticPhysicsRevision++
            if (inst === localCharHrp) {
                physics.teleportAvatarTo(inst.cframe.position)
                syncLocalCharacterModel()
            }
            return
        }
        val oldPivot = computeModelPivot(inst)
        val delta = targetCf * oldPivot.inverse()
        var touchedStatic = false
        for (d in inst.getDescendants()) {
            if (d.isBasePart) {
                d.cframe = delta * d.cframe
                if (d.anchored) touchedStatic = true
            }
        }
        if (touchedStatic) place.staticPhysicsRevision++
        inst.worldPivot = targetCf
    }

    internal fun syncLightingFromChild(inst: RbxInstance) {
        when (inst.className) {
            "Atmosphere" -> {
                place.lighting.atmoDensity = inst.atmoDensity
                place.lighting.atmoOffset = inst.atmoOffset
                place.lighting.atmoColor = inst.atmoColor
                place.lighting.atmoDecay = inst.atmoDecay
                place.lighting.atmoGlare = inst.atmoGlare
                place.lighting.atmoHaze = inst.atmoHaze
            }
            "BlurEffect" -> {
                place.lighting.blurSize = if (inst.lightEnabled) inst.blurSize else 0f
            }
            "SunRaysEffect" -> {
                place.lighting.sunRaysIntensity = if (inst.lightEnabled) inst.sunRaysIntensity else 0f
                place.lighting.sunRaysSpread = inst.sunRaysSpread
            }
            "Sky" -> {
                place.lighting.skyBk = inst.skyBk
                place.lighting.skyDn = inst.skyDn
                place.lighting.skyFt = inst.skyFt
                place.lighting.skyLf = inst.skyLf
                place.lighting.skyRt = inst.skyRt
                place.lighting.skyUp = inst.skyUp
            }
            "Clouds" -> {
                place.lighting.cloudsEnabled = inst.cloudsEnabled && inst.lightEnabled
                place.lighting.cloudsCover = inst.cloudsCover
                place.lighting.cloudsDensity = inst.cloudsDensity
                place.lighting.cloudsColor = inst.cloudsColor
            }
        }
    }

    internal fun ensureTerrainInstance(): RbxInstance {
        place.workspace.findFirstChild("Terrain")?.let { return it }
        return RbxInstance("TERRAIN_1", "Terrain", "Terrain").also { place.workspace.addChild(it) }
    }

    private fun terrainColorForMaterial(mat: RbxMaterial): Color3 = when (mat) {
        RbxMaterial.Water -> Color3.fromRgb(18, 128, 184)
        RbxMaterial.Grass, RbxMaterial.LeafyGrass -> Color3.fromRgb(75, 151, 75)
        RbxMaterial.Sand, RbxMaterial.Sandstone -> Color3.fromRgb(218, 198, 134)
        RbxMaterial.Snow, RbxMaterial.Ice, RbxMaterial.Glacier -> Color3.fromRgb(222, 236, 245)
        RbxMaterial.Mud, RbxMaterial.Ground -> Color3.fromRgb(108, 86, 66)
        RbxMaterial.Slate, RbxMaterial.Rock, RbxMaterial.Cobblestone, RbxMaterial.Granite, RbxMaterial.Pebble, RbxMaterial.CrackedLava -> Color3.fromRgb(99, 95, 98)
        RbxMaterial.Brick -> Color3.fromRgb(163, 75, 75)
        RbxMaterial.WoodPlanks -> Color3.fromRgb(148, 102, 62)
        else -> Color3.fromRgb(138, 142, 145)
    }

    internal fun spawnTerrainVolume(terrain: RbxInstance, method: String, args: List<Any?>) {
        val mat: RbxMaterial
        val shape: PartShape
        val cf: CFrame
        val sz: Vec3
        val voxels = place.terrainVoxelEngine
        when (method) {
            "FillBall" -> {
                val center = args.getOrNull(0) as? Vec3 ?: return
                val radius = ((args.getOrNull(1) as? Number)?.toFloat() ?: 4f).coerceAtLeast(0.5f)
                mat = (args.getOrNull(2) as? RbxMaterial) ?: RbxMaterial.fromName(args.getOrNull(2)?.toString() ?: "Grass")
                voxels.fillBall(center, radius, mat)
                shape = PartShape.Ball
                cf = CFrame.fromTranslation(center.x, center.y, center.z)
                sz = Vec3(radius * 2f, radius * 2f, radius * 2f)
            }
            "FillCylinder" -> {
                val baseCf = args.getOrNull(0) as? CFrame ?: return
                val height = ((args.getOrNull(1) as? Number)?.toFloat() ?: 4f).coerceAtLeast(0.5f)
                val radius = ((args.getOrNull(2) as? Number)?.toFloat() ?: 4f).coerceAtLeast(0.5f)
                mat = (args.getOrNull(3) as? RbxMaterial) ?: RbxMaterial.fromName(args.getOrNull(3)?.toString() ?: "Grass")
                voxels.fillCylinder(baseCf, height, radius, mat)
                shape = PartShape.Cylinder
                cf = baseCf * CFrame.fromAnglesXYZ(0f, 0f, (PI * 0.5).toFloat())
                sz = Vec3(height, radius * 2f, radius * 2f)
            }
            "FillWedge" -> {
                cf = args.getOrNull(0) as? CFrame ?: return
                sz = args.getOrNull(1) as? Vec3 ?: Vec3(8f, 4f, 8f)
                mat = (args.getOrNull(2) as? RbxMaterial) ?: RbxMaterial.fromName(args.getOrNull(2)?.toString() ?: "Grass")
                voxels.fillWedge(cf, sz, mat)
                shape = PartShape.Wedge
            }
            else -> {
                val regionArg = args.getOrNull(0)
                if (method == "FillRegion" && regionArg is Map<*, *>) {
                    val minV = regionArg["Min"] as? Vec3 ?: Vec3.ZERO
                    val maxV = regionArg["Max"] as? Vec3 ?: Vec3(8f, 4f, 8f)
                    cf = CFrame.fromTranslation((minV.x + maxV.x) * 0.5f, (minV.y + maxV.y) * 0.5f, (minV.z + maxV.z) * 0.5f)
                    sz = Vec3(abs(maxV.x - minV.x), abs(maxV.y - minV.y), abs(maxV.z - minV.z))
                    val mArg = if (args.size > 2) args.getOrNull(2) else args.getOrNull(1)
                    mat = (mArg as? RbxMaterial) ?: RbxMaterial.fromName(mArg?.toString() ?: "Grass")
                    voxels.fillBlock(cf, sz, mat)
                } else {
                    cf = regionArg as? CFrame ?: return
                    sz = args.getOrNull(1) as? Vec3 ?: Vec3(8f, 4f, 8f)
                    mat = (args.getOrNull(2) as? RbxMaterial) ?: RbxMaterial.fromName(args.getOrNull(2)?.toString() ?: "Grass")
                    voxels.fillBlock(cf, sz, mat)
                }
                shape = PartShape.Block
            }
        }
        val part = RbxInstance("TERRAIN_${System.nanoTime()}", "Part", "TerrainVoxel").apply {
            isBasePart = true
            cframe = cf
            size = sz
            cachedBoundingRadius = sz.length() * 0.5f
            material = mat
            this.shape = shape
            anchored = true
            canCollide = false
            transparency = 1f
            color = terrainColorForMaterial(mat)
            partTags.add("TerrainVoxel")
        }
        attachInstanceToParent(part, terrain)
    }

    private fun parseRegionBounds(regionArg: Any?): Pair<Vec3, Vec3> {
        return if (regionArg is Map<*, *>) {
            val mn = regionArg["Min"] as? Vec3 ?: (regionArg["Position"] as? Vec3 ?: Vec3.ZERO)
            val mx = regionArg["Max"] as? Vec3 ?: (mn + ((regionArg["Size"] as? Vec3) ?: Vec3(8f, 8f, 8f)))
            mn to mx
        } else {
            Vec3.ZERO to Vec3(8f, 8f, 8f)
        }
    }

    internal fun readTerrainVoxels(args: List<Any?>): MultiReturn {
        val (minW, maxW) = parseRegionBounds(args.getOrNull(0))
        val (mats, occs) = place.terrainVoxelEngine.readVoxels(minW, maxW)
        val sx = mats.size
        val sy = mats.firstOrNull()?.size ?: 0
        val sz = mats.firstOrNull()?.firstOrNull()?.size ?: 0
        val matTbl = mutableMapOf<Any?, Any?>()
        val occTbl = mutableMapOf<Any?, Any?>()
        for (x in 0 until sx) {
            val matY = mutableMapOf<Any?, Any?>()
            val occY = mutableMapOf<Any?, Any?>()
            for (y in 0 until sy) {
                val matZ = mutableMapOf<Any?, Any?>()
                val occZ = mutableMapOf<Any?, Any?>()
                for (z in 0 until sz) {
                    matZ[(z + 1).toDouble()] = mats[x][y][z]
                    occZ[(z + 1).toDouble()] = occs[x][y][z].toDouble()
                }
                matY[(y + 1).toDouble()] = matZ
                occY[(y + 1).toDouble()] = occZ
            }
            matTbl[(x + 1).toDouble()] = matY
            occTbl[(x + 1).toDouble()] = occY
        }
        matTbl["Size"] = Vec3(sx.toFloat(), sy.toFloat(), sz.toFloat())
        return MultiReturn(listOf(matTbl, occTbl))
    }

    internal fun writeTerrainVoxels(args: List<Any?>) {
        val (minW, _) = parseRegionBounds(args.getOrNull(0))
        val matTbl = args.getOrNull(2) as? Map<*, *> ?: return
        val occTbl = args.getOrNull(3) as? Map<*, *> ?: return
        val sx = luaArrayLen(matTbl)
        val firstY = matTbl[1.0] as? Map<*, *>
        val sy = if (firstY != null) luaArrayLen(firstY) else 0
        val firstZ = firstY?.get(1.0) as? Map<*, *>
        val sz = if (firstZ != null) luaArrayLen(firstZ) else 0
        if (sx <= 0 || sy <= 0 || sz <= 0) return
        val mats = Array(sx) { x ->
            val my = matTbl[(x + 1).toDouble()] as? Map<*, *>
            Array(sy) { y ->
                val mz = my?.get((y + 1).toDouble()) as? Map<*, *>
                Array(sz) { z ->
                    val raw = mz?.get((z + 1).toDouble())
                    (raw as? RbxMaterial) ?: RbxMaterial.fromName(raw?.toString() ?: "Air")
                }
            }
        }
        val occs = Array(sx) { x ->
            val oy = occTbl[(x + 1).toDouble()] as? Map<*, *>
            Array(sy) { y ->
                val oz = oy?.get((y + 1).toDouble()) as? Map<*, *>
                FloatArray(sz) { z ->
                    ((oz?.get((z + 1).toDouble()) as? Number)?.toFloat() ?: 0f).coerceIn(0f, 1f)
                }
            }
        }
        place.terrainVoxelEngine.writeVoxels(minW, mats, occs)
    }

    internal suspend fun performHttpAsync(
        method: String,
        url: String,
        bodyText: String?,
        contentType: String?,
        headers: Map<*, *>?
    ): Pair<MutableMap<Any?, Any?>, String> {
        if (!httpEnabled) {
            throw IllegalStateException("HttpService.HttpEnabled is false")
        }
        return suspendCancellableCoroutine { cont ->
            val reqBuilder = Request.Builder().url(url)
            headers?.forEach { (hk, hv) ->
                if (hk != null && hv != null) reqBuilder.header(hk.toString(), hv.toString())
            }
            val ct = (contentType ?: "application/json; charset=utf-8").toMediaType()
            when (method) {
                "POST", "PUT", "PATCH", "DELETE" -> reqBuilder.method(method, (bodyText ?: "").toRequestBody(ct))
                else -> reqBuilder.get()
            }
            val call = httpClient.newCall(reqBuilder.build())
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    pendingMainCallbacks.add {
                        if (cont.isActive) {
                            cont.resumeWith(Result.failure(IllegalStateException("HttpService request failed: ${e.message}")))
                        }
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    val code = response.code
                    val statusMsg = response.message
                    val ok = response.isSuccessful
                    val respBody = runCatching { response.body?.string() ?: "" }.getOrDefault("")
                    val hdrMap = mutableMapOf<Any?, Any?>()
                    for (name in response.headers.names()) {
                        hdrMap[name.lowercase(Locale.US)] = response.headers[name] ?: ""
                    }
                    response.close()
                    val tbl = mutableMapOf<Any?, Any?>(
                        "Success" to ok,
                        "StatusCode" to code.toDouble(),
                        "StatusMessage" to statusMsg,
                        "Body" to respBody,
                        "Headers" to hdrMap
                    )
                    pendingMainCallbacks.add {
                        if (cont.isActive) {
                            cont.resume(tbl to respBody)
                        }
                    }
                }
            })
        }
    }
}
