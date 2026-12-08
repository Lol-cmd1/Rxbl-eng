package com.example.rbx.engine

import com.example.rbx.model.AvatarRigType
import com.example.rbx.model.BrickColors
import com.example.rbx.model.CFrame
import com.example.rbx.model.Color3
import com.example.rbx.model.ColorSequence
import com.example.rbx.model.ColorSequenceKeypoint
import com.example.rbx.model.EasingDirection
import com.example.rbx.model.EasingStyle
import com.example.rbx.model.NormalId
import com.example.rbx.model.NumberRange
import com.example.rbx.model.NumberSequence
import com.example.rbx.model.NumberSequenceKeypoint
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
import kotlinx.coroutines.Job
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
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.IdentityHashMap
import java.util.Locale
import java.util.PriorityQueue
import java.util.TimeZone
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.random.Random

data class ConsoleEntry(
    val id: Long,
    val level: Level,
    val source: String,
    val message: String
) {
    enum class Level { INFO, WARN, ERROR }
}

data class BoundContextAction(
    val name: String,
    var title: String,
    val createTouchButton: Boolean,
    var position: UDim2? = null,
    val callback: suspend (List<Any?>) -> Any?
)

/**
 * Sandboxed pure-Kotlin Luau/Lua-subset coroutine interpreter for executing Roblox place scripts live.
 */
class LuauRuntime(
    private val place: RbxPlace,
    private val physics: PhysicsWorld,
    private val onConsoleLog: (ConsoleEntry.Level, String, String) -> Unit,
    private val onLeaderstatsChanged: (Map<String, String>) -> Unit = {},
    private val audioEngine: RbxAudioEngine? = null,
    private val onGuiChanged: () -> Unit = {},
    private val onToolsChanged: () -> Unit = {},
    private val onEmitParticles: (RbxInstance, Int) -> Unit = { _, _ -> },
    dataStoreDir: File? = null,
    private val onContextActionsChanged: () -> Unit = {},
    private val assetManager: RbxAssetManager? = null,
    private val multiplayerManager: MultiplayerSessionManager? = null,
    private val onChatPosted: (String, String) -> Unit = { _, _ -> }
) {

    private val immediateDispatcher = object : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) = block.run()
    }
    private val scope = CoroutineScope(SupervisorJob() + immediateDispatcher)

    private var simTime = 0.0
    private val opsBudgetLocal = ThreadLocal<Int>()
    private val sliceOpsLocal = ThreadLocal<Int>()
    private val parallelDepthLocal = ThreadLocal<Int>()
    private var opsBudget: Int
        get() = opsBudgetLocal.get() ?: 0
        set(v) { opsBudgetLocal.set(v) }
    private var sliceOps: Int
        get() = sliceOpsLocal.get() ?: 0
        set(v) { sliceOpsLocal.set(v) }
    private var parallelDepth: Int
        get() = parallelDepthLocal.get() ?: 0
        set(v) { parallelDepthLocal.set(v.coerceAtLeast(0)) }

    private val sleepLock = Any()
    private val pendingMainCallbacks = ConcurrentLinkedQueue<() -> Unit>()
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

    private data class WakeEntry(val wakeTime: Double, val cont: CancellableContinuation<Double>) : Comparable<WakeEntry> {
        override fun compareTo(other: WakeEntry): Int = wakeTime.compareTo(other.wakeTime)
    }

    private data class DebrisEntry(val destroyTime: Double, val target: RbxInstance) : Comparable<DebrisEntry> {
        override fun compareTo(other: DebrisEntry): Int = destroyTime.compareTo(other.destroyTime)
    }

    private val sleepQueue = PriorityQueue<WakeEntry>()
    private val debrisQueue = PriorityQueue<DebrisEntry>()
    private val sharedG = Collections.synchronizedMap(mutableMapOf<Any?, Any?>())
    private val sharedTable = Collections.synchronizedMap(mutableMapOf<Any?, Any?>())
    private val frozenTables: MutableSet<Any> = Collections.synchronizedSet(Collections.newSetFromMap(IdentityHashMap()))

    private data class RbxEnumItem(val enumType: String, val name: String, val value: Int) {
        override fun toString(): String = "Enum.$enumType.$name"
    }

    private class SignalEntry(
        val fn: suspend (List<Any?>) -> Any?,
        val once: Boolean = false,
        var active: Boolean = true
    )

    private class ConnectionProxy(
        private val entry: SignalEntry,
        private val backing: MutableList<SignalEntry>
    ) {
        val connected: Boolean get() = entry.active
        fun disconnect() {
            entry.active = false
            backing.remove(entry)
        }
    }

    private data class WaitForChildEntry(
        val childName: String,
        val cont: CancellableContinuation<RbxInstance?>
    )

    private val heartbeatListeners = mutableListOf<SignalEntry>()
    private val touchedListeners = HashMap<String, MutableList<SignalEntry>>()
    private val guiClickListeners = HashMap<String, MutableList<SignalEntry>>()
    private val promptListeners = HashMap<String, MutableList<SignalEntry>>()
    private val clickDetectorListeners = HashMap<String, MutableList<SignalEntry>>()
    private val dragStartListeners = HashMap<String, MutableList<SignalEntry>>()
    private val dragContinueListeners = HashMap<String, MutableList<SignalEntry>>()
    private val dragEndListeners = HashMap<String, MutableList<SignalEntry>>()
    private val toolEquippedListeners = HashMap<String, MutableList<SignalEntry>>()
    private val toolUnequippedListeners = HashMap<String, MutableList<SignalEntry>>()
    private val toolActivatedListeners = HashMap<String, MutableList<SignalEntry>>()
    private val remoteServerEventListeners = HashMap<String, MutableList<SignalEntry>>()
    private val remoteClientEventListeners = HashMap<String, MutableList<SignalEntry>>()
    private val remoteServerInvokeHandlers = HashMap<String, suspend (List<Any?>) -> Any?>()
    private val remoteClientInvokeHandlers = HashMap<String, suspend (List<Any?>) -> Any?>()
    private val bindableEventListeners = HashMap<String, MutableList<SignalEntry>>()
    private val bindableInvokeHandlers = HashMap<String, suspend (List<Any?>) -> Any?>()
    private val actorMessageBindings = HashMap<String, HashMap<String, MutableList<Pair<Boolean, suspend (List<Any?>) -> Any?>>>>()
    private val childAddedListeners = HashMap<String, MutableList<SignalEntry>>()
    private val childRemovedListeners = HashMap<String, MutableList<SignalEntry>>()
    private val descendantAddedListeners = HashMap<String, MutableList<SignalEntry>>()
    private val descendantRemovingListeners = HashMap<String, MutableList<SignalEntry>>()
    private val ancestryChangedListeners = HashMap<String, MutableList<SignalEntry>>()
    private val propChangedListeners = HashMap<String, MutableList<SignalEntry>>()
    private val instanceChangedListeners = HashMap<String, MutableList<SignalEntry>>()
    private val attrChangedListeners = HashMap<String, MutableList<SignalEntry>>()
    private val waitForChildQueue = HashMap<String, MutableList<WaitForChildEntry>>()
    private val uisJumpRequestListeners = mutableListOf<SignalEntry>()
    private val uisInputBeganListeners = mutableListOf<SignalEntry>()
    private val uisInputEndedListeners = mutableListOf<SignalEntry>()
    private val uisInputChangedListeners = mutableListOf<SignalEntry>()
    private val uisTouchTapListeners = mutableListOf<SignalEntry>()
    private val pressedKeys = LinkedHashSet<String>()
    private val pressedMouseButtons = LinkedHashSet<String>()
    private val proximityPromptTriggeredGlobalListeners = mutableListOf<SignalEntry>()
    private val textChatMessageReceivedListeners = mutableListOf<SignalEntry>()
    private val guiMenuOpenedListeners = mutableListOf<SignalEntry>()
    private val guiMenuClosedListeners = mutableListOf<SignalEntry>()
    private val playerAddedListeners = mutableListOf<SignalEntry>()
    private val playerRemovingListeners = mutableListOf<SignalEntry>()
    private val characterAddedListeners = mutableListOf<SignalEntry>()
    private val characterRemovingListeners = mutableListOf<SignalEntry>()
    private val humanoidDiedListeners = mutableListOf<SignalEntry>()
    private val soundEndedListeners = HashMap<String, MutableList<SignalEntry>>()
    private val bindToCloseHandlers = mutableListOf<suspend (List<Any?>) -> Any?>()
    private val scriptContextErrorListeners = mutableListOf<SignalEntry>()

    init {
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

    private fun ensureRemotePlayerInstance(rp: RemotePlayerState): RbxInstance {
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

    private val localPlayerInstance = RbxInstance("PLAYER_1", "Player", "Builder")
    private val virtualPlayers = mutableListOf<RbxInstance>()
    private val playerGuiFolder = RbxInstance("PLAYER_GUI_1", "PlayerGui", "PlayerGui").also {
        localPlayerInstance.addChild(it)
    }
    private val backpackFolder = RbxInstance("BACKPACK_1", "Backpack", "Backpack").also {
        localPlayerInstance.addChild(it)
    }
    private val playerScriptsFolder = RbxInstance("PLAYER_SCRIPTS_1", "PlayerScripts", "PlayerScripts").also {
        localPlayerInstance.addChild(it)
    }
    val playerGui: RbxInstance get() = playerGuiFolder
    val backpack: RbxInstance get() = backpackFolder
    val ownedTools = mutableListOf<RbxInstance>()
    var equippedTool: RbxInstance? = null
        private set

    private val moduleCache = HashMap<String, Any?>()
    private val requiringModules = HashSet<String>()
    private val metatables = IdentityHashMap<Any, MutableMap<Any?, Any?>>()
    private val activeTweens = mutableListOf<TweenProxy>()
    val dataStoreManager = LuauDataStoreManager(dataStoreDir)
    private val collectionAddedListeners = HashMap<String, MutableList<SignalEntry>>()
    private val collectionRemovedListeners = HashMap<String, MutableList<SignalEntry>>()
    val boundContextActions = LinkedHashMap<String, BoundContextAction>()
    private val ownedGamePasses = HashSet<Long>()
    private var processReceiptHandler: (suspend (List<Any?>) -> Any?)? = null
    private val promptGamePassFinishedListeners = mutableListOf<SignalEntry>()
    private val promptProductFinishedListeners = mutableListOf<SignalEntry>()
    private val textBoxFocusedListeners = HashMap<String, MutableList<SignalEntry>>()
    private val textBoxFocusLostListeners = HashMap<String, MutableList<SignalEntry>>()
    private val coroutineStack = ArrayDeque<CoroutineProxy>()
    private var humanoidWasDead = false
    val animationEngine = AnimationEngine()
    private val localAvatarAnimatorInstance = RbxInstance("AVATAR_ANIMATOR_1", "Animator", "Animator")
    private val localCharacterModel = RbxInstance("CHAR_LOCAL", "Model", "Builder")
    private val localCharHumanoid = RbxInstance("CHAR_HUM", "Humanoid", "Humanoid").also { hum ->
        hum.addChild(localAvatarAnimatorInstance)
    }
    private val localCharHrp = RbxInstance("CHAR_HRP", "Part", "HumanoidRootPart").apply {
        isBasePart = true
        size = Vec3(2f, 2f, 1f)
        transparency = 1f
        anchored = false
        canCollide = false
    }
    private val localCharHead = RbxInstance("CHAR_HEAD", "Part", "Head").apply {
        isBasePart = true
        size = Vec3(2f, 1f, 1f)
        anchored = false
        canCollide = false
    }
    private val localCharTorso = RbxInstance("CHAR_TORSO", "Part", "Torso").apply {
        isBasePart = true
        size = Vec3(2f, 2f, 1f)
        anchored = false
        canCollide = true
    }
    private val trackProxyMap = IdentityHashMap<AnimationTrackState, AnimationTrackProxy>()

    private val avatarHumanoidProxy = HumanoidProxy()
    private val currentCameraProxy = CameraProxy()

    inner class HumanoidProxy
    inner class CameraProxy {
        var fieldOfView: Float = 70f
        var viewportWidth: Float = 1280f
        var viewportHeight: Float = 720f
        var customCFrame: CFrame? = null
        fun effectiveCFrame(): CFrame = customCFrame ?: CFrame.lookAt(
            physics.avatarPos + Vec3(0f, 3f, 12f),
            physics.avatarPos + Vec3(0f, 1.5f, 0f)
        )
    }

    private class CoroutineProxy(val fn: Any?, var job: Job? = null) {
        var status: String = "suspended"
        var callerCont: CancellableContinuation<List<Any?>>? = null
        var yieldCont: CancellableContinuation<List<Any?>>? = null
    }

    private fun syncLeaderstatsIfNeeded() {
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

    private fun isDescendantOf(inst: RbxInstance?, ancestor: RbxInstance?): Boolean {
        if (inst == null || ancestor == null) return false
        var cur = inst.parent
        while (cur != null) {
            if (cur === ancestor) return true
            cur = cur.parent
        }
        return false
    }

    private val vmHost = object : LuauVmHost {
        override suspend fun getGlobal(env: Any?, name: String): Any? = (env as? Env)?.get(name)
        override suspend fun setGlobal(env: Any?, name: String, value: Any?) { (env as? Env)?.set(name, value) }
        override suspend fun getTable(obj: Any?, key: Any?): Any? = getProperty(obj, key)
        override suspend fun setTable(obj: Any?, key: Any?, value: Any?) = setProperty(obj, key, value)
        override suspend fun callValue(callable: Any?, args: List<Any?>): Any? = callCallable(callable, args)
        override suspend fun binaryOp(op: String, lhs: Any?, rhs: Any?): Any? = evalBinary(op, lhs, rhs)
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
    }

    private fun runScriptInstance(script: RbxInstance) {
        if (script.scriptDisabled) return
        val scriptName = script.name
        if (script.scriptSource.isBlank()) {
            val bc = script.scriptBytecode ?: return
            val module = LuauBytecodeVm.decode(bc)
            if (module == null || module.mainProtoId !in module.protos.indices) {
                onConsoleLog(ConsoleEntry.Level.WARN, scriptName, "Invalid or unsupported Luau bytecode blob (${bc.size} bytes)")
                return
            }
            scope.launch {
                try {
                    opsBudget = 0
                    sliceOps = 0
                    val env = createRootEnv(script)
                    val mainClosure = LuauBytecodeClosure(
                        proto = module.protos[module.mainProtoId],
                        module = module,
                        upvals = emptyArray(),
                        env = env
                    )
                    LuauBytecodeVm.executeModule(module, env, vmHost)
                } catch (e: Exception) {
                    if (e !is kotlinx.coroutines.CancellationException) {
                        onConsoleLog(ConsoleEntry.Level.ERROR, scriptName, e.message ?: "Bytecode VM error")
                    }
                }
            }
            return
        }
        scope.launch {
            try {
                opsBudget = 0
                sliceOps = 0
                val stmts = Parser(Lexer(script.scriptSource).tokenize()).parseBlock()
                val env = createRootEnv(script)
                evalBlock(stmts, env)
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

    private fun syncLocalCharacterModel() {
        val rootCf = CFrame.fromTranslation(physics.avatarPos.x, physics.avatarPos.y, physics.avatarPos.z) *
            CFrame.fromAnglesXYZ(0f, physics.avatarYawRad, 0f)
        localCharHrp.cframe = rootCf
        localCharTorso.cframe = rootCf
        localCharHead.cframe = rootCf * CFrame.fromTranslation(0f, 1.55f, 0f)
        localCharHrp.velocity = physics.avatarVel
        localCharTorso.velocity = physics.avatarVel
    }

    private fun initLocalCharacterModel() {
        localCharacterModel.name = localPlayerInstance.name
        localCharacterModel.children.clear()
        localCharacterModel.addChild(localCharHrp)
        localCharacterModel.addChild(localCharTorso)
        localCharacterModel.addChild(localCharHead)
        localCharacterModel.addChild(localCharHumanoid)
        localCharacterModel.primaryPart = localCharHrp
        if (localAvatarAnimatorInstance.parent !== localCharHumanoid) {
            localCharHumanoid.addChild(localAvatarAnimatorInstance)
        }
        place.starterPlayer?.findFirstChild("StarterCharacterScripts")?.children?.forEach { child ->
            localCharacterModel.addChild(child.deepClone("_CS"))
        }
        if (localCharacterModel.parent !== place.workspace) {
            place.workspace.addChild(localCharacterModel)
        }
        syncLocalCharacterModel()
    }

    fun startAllScripts() {
        initLocalCharacterModel()

        playerGuiFolder.children.clear()
        place.starterGui?.children?.forEach { child ->
            playerGuiFolder.addChild(child.deepClone("_PG"))
        }
        onGuiChanged()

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

        for (script in place.scripts) {
            // StarterGui, StarterPack, StarterPlayerScripts, StarterCharacterScripts execute from cloned player containers
            if (isDescendantOf(script, place.starterGui) ||
                isDescendantOf(script, place.starterPack) ||
                isDescendantOf(script, place.starterPlayer)
            ) continue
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

        // Fire Players.PlayerAdded and CharacterAdded for LocalPlayer after scripts connect listeners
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
        equippedTool = target
        physics.equippedTool = target
        onToolsChanged()
        dispatchSignalList(toolEquippedListeners[target.id], listOf(MouseProxy), target.name)
    }

    fun unequipTools() {
        val current = equippedTool ?: return
        equippedTool = null
        physics.equippedTool = null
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
        if (localAvatarAnimatorInstance.id == id) return localAvatarAnimatorInstance
        if (localCharacterModel.id == id) return localCharacterModel
        localCharacterModel.getDescendants().firstOrNull { it.id == id }?.let { return it }
        playerGuiFolder.getDescendants().firstOrNull { it.id == id }?.let { return it }
        backpackFolder.getDescendants().firstOrNull { it.id == id }?.let { return it }
        localPlayerInstance.getDescendants().firstOrNull { it.id == id }?.let { return it }
        return place.root.getDescendants().firstOrNull { it.id == id }
    }

    fun fireGuiButtonClick(guiId: String) {
        dispatchSignalList(guiClickListeners[guiId], emptyList(), "PlayerGui")
        onGuiChanged()
    }

    fun fireTextBoxFocused(guiId: String) {
        val tb = findInstanceById(guiId)
        if (tb != null && tb.clearTextOnFocus && tb.textEditable && tb.labelText.isNotEmpty()) {
            tb.labelText = ""
            dispatchSignalList(propChangedListeners["$guiId:Text"], emptyList(), tb.name)
            onGuiChanged()
        }
        dispatchSignalList(textBoxFocusedListeners[guiId], emptyList(), tb?.name ?: "TextBox")
    }

    fun updateTextBoxText(guiId: String, newText: String) {
        val tb = findInstanceById(guiId) ?: return
        if (!tb.textEditable) return
        if (tb.labelText != newText) {
            tb.labelText = newText
            dispatchSignalList(propChangedListeners["$guiId:Text"], emptyList(), tb.name)
            onGuiChanged()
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

    fun fireDragDetectorEvent(detectorId: String, eventName: String, deltaPx: com.example.rbx.model.Vec2) {
        val args = listOf(localPlayerInstance, com.example.rbx.model.Vec3(deltaPx.x, deltaPx.y, 0f))
        when (eventName) {
            "DragStart" -> dispatchSignalList(dragStartListeners[detectorId], args, "DragDetector")
            "DragContinue" -> dispatchSignalList(dragContinueListeners[detectorId], args, "DragDetector")
            "DragEnd" -> dispatchSignalList(dragEndListeners[detectorId], args, "DragDetector")
        }
        onGuiChanged()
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

    private fun dispatchSignalList(list: MutableList<SignalEntry>?, args: List<Any?>, source: String) {
        if (list.isNullOrEmpty()) return
        val copy = list.toList()
        for (entry in copy) {
            if (!entry.active) continue
            if (entry.once) {
                entry.active = false
                list.remove(entry)
            }
            scope.launch {
                try {
                    opsBudget = 0
                    entry.fn(args)
                } catch (e: Exception) {
                    onConsoleLog(ConsoleEntry.Level.ERROR, source, e.message ?: "Callback error")
                }
            }
        }
    }

    fun step(dt: Float) {
        simTime += dt
        opsBudget = 0
        sliceOps = 0
        while (true) {
            val cb = pendingMainCallbacks.poll() ?: break
            cb()
        }
        syncLocalCharacterModel()

        // Detect Humanoid Died / Respawn state transitions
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

        // Resume sleeping task.wait() / wait() / preempted loop coroutines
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

        // Step active TweenService tweens
        if (activeTweens.isNotEmpty()) {
            val copy = activeTweens.toList()
            for (tween in copy) {
                if (tween.step(dt)) {
                    activeTweens.remove(tween)
                    dispatchSignalList(tween.completedListeners, listOf(tween.playbackState), "TweenService")
                }
            }
        }

        // Step AnimationEngine tracks & sync avatar limb pose overrides
        animationEngine.step(dt, avatarHumanoid = null, avatarAnimator = localAvatarAnimatorInstance)
        physics.avatarPoseOverrides = animationEngine.activeAvatarPoseOverrides

        // Drain scheduled Debris:AddItem removals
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

        // Fire RunService.Heartbeat listeners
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
        synchronized(sleepLock) { sleepQueue.clear() }
        synchronized(debrisQueue) { debrisQueue.clear() }
        sharedG.clear()
        sharedTable.clear()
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
    }

    // ---- Environment & Roblox API Bindings ----

    private class Env(val parent: Env? = null) {
        val vars = HashMap<String, Any?>()
        var varargs: List<Any?>? = null
        fun get(name: String): Any? =
            if (vars.containsKey(name)) vars[name] else parent?.get(name)

        fun lookupVarargs(): List<Any?> = varargs ?: parent?.lookupVarargs() ?: emptyList()

        fun set(name: String, value: Any?) {
            var cur: Env? = this
            while (cur != null) {
                if (cur.vars.containsKey(name)) {
                    cur.vars[name] = value
                    return
                }
                cur = cur.parent
            }
            // Global assignment falls back to root env
            var root = this
            while (root.parent != null) root = root.parent
            root.vars[name] = value
        }

        fun defineLocal(name: String, value: Any?) {
            vars[name] = value
        }
    }

    private data class CharacterHitPartProxy(
        val touchedPart: RbxInstance,
        val parentModel: CharacterModelProxy
    )

    private inner class CharacterModelProxy {
        val name = "Player1"
        fun findFirstChild(n: String): Any? = if (n == "Humanoid") avatarHumanoidProxy else null
    }

    private data class ScriptFn(
        val params: List<String>,
        val hasVarargs: Boolean,
        val body: List<Stmt>,
        val closure: Env
    )

    private class NativeFn(val fn: suspend (List<Any?>) -> Any?)
    private data class MultiReturn(val values: List<Any?>)

    private object RunServiceProxy
    private object LightingServiceProxy
    private object PlayersServiceProxy
    private object TweenServiceProxy
    private object UserInputServiceProxy
    private object CollectionServiceProxy
    private object DebrisServiceProxy
    private object ContextActionServiceProxy
    private object PathfindingServiceProxy
    private object DataStoreServiceProxy
    private object MarketplaceServiceProxy
    private object HttpServiceProxy
    private object ContentProviderProxy
    private object GuiServiceProxy
    private object TextServiceProxy
    private object TextChatServiceProxy
    private object ChatServiceProxy
    private object TeleportServiceProxy
    private object BadgeServiceProxy
    private object PolicyServiceProxy
    private object LocalizationServiceProxy
    private object ProximityPromptServiceProxy
    private object PhysicsServiceProxy
    private object HapticServiceProxy
    private object GroupServiceProxy
    private object SharedTableRegistryProxy
    private object ScriptContextProxy
    private object MouseProxy
    private data class DataStoreProxy(val storeName: String, val isOrdered: Boolean = false)
    private class OrderedPagesProxy(private val pages: List<List<LuauDataStoreManager.OrderedEntry>>) {
        var pageIndex: Int = 0
        val isFinished: Boolean get() = pageIndex >= pages.lastIndex
        fun currentPage(): MutableMap<Any?, Any?> {
            val out = mutableMapOf<Any?, Any?>()
            pages.getOrNull(pageIndex)?.forEachIndexed { idx, entry ->
                out[(idx + 1).toDouble()] = mutableMapOf<Any?, Any?>(
                    "key" to entry.key,
                    "value" to entry.value
                )
            }
            return out
        }
        fun advance() {
            if (!isFinished) pageIndex++
        }
    }
    private class PathProxy(
        val agentRadius: Float = 2.0f,
        val canJump: Boolean = true
    ) {
        var status: String = "Success"
        var waypoints: List<LuauPathfinder.Waypoint> = emptyList()
    }
    private data class RaycastParamsProxy(
        var filterList: MutableList<RbxInstance> = mutableListOf(),
        var isInclude: Boolean = false,
        var collisionGroup: String = "Default"
    )
    private data class OverlapParamsProxy(
        var filterList: MutableList<RbxInstance> = mutableListOf(),
        var isInclude: Boolean = false,
        var maxParts: Int = 0,
        var collisionGroup: String = "Default"
    )
    private data class DateTimeProxy(val millis: Long)
    private class TaskHandle(var job: Job? = null)
    private inner class AnimationTrackProxy(val state: AnimationTrackState) {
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
            return SignalProxy(list)
        }
    }

    private fun getOrCreateTrackProxy(state: AnimationTrackState): AnimationTrackProxy {
        return trackProxyMap.getOrPut(state) { AnimationTrackProxy(state) }
    }

    private fun pageLayoutChildren(pageLayout: RbxInstance): List<RbxInstance> {
        val p = pageLayout.parent ?: return emptyList()
        return p.children
            .filter {
                it.isGuiElement &&
                    !it.className.startsWith("UI") &&
                    it.className !in setOf("ScreenGui", "BillboardGui", "SurfaceGui")
            }
            .sortedWith(compareBy<RbxInstance> { it.layoutOrder }.thenBy { it.zIndex })
    }

    private inner class SignalProxy(private val list: MutableList<SignalEntry>) {
        fun connect(fn: suspend (List<Any?>) -> Any?, once: Boolean = false): ConnectionProxy {
            val entry = SignalEntry(fn = fn, once = once)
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

    private inner class TweenProxy(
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
            activeTweens.removeAll { it.target === target }
            activeTweens.add(this)
        }

        fun cancel() {
            playbackState = "Cancelled"
            activeTweens.remove(this)
            dispatchSignalList(completedListeners, listOf("Cancelled"), "TweenService")
        }

        fun pause() {
            playbackState = "Paused"
            activeTweens.remove(this)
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
                        if (target.isBasePart && target.anchored) place.staticPhysicsRevision++
                    }
                    k == "Position" && start is UDim2 && goal is UDim2 -> {
                        target.guiPosition = LuauTweenHelper.lerpUDim2(start, goal, eased)
                        guiDirty = true
                    }
                    k == "CFrame" && start is CFrame && goal is CFrame -> {
                        target.cframe = LuauTweenHelper.lerpCFrame(start, goal, eased)
                        if (target.isBasePart && target.anchored) place.staticPhysicsRevision++
                    }
                    k == "Size" && start is Vec3 && goal is Vec3 -> {
                        target.size = LuauTweenHelper.lerpVec3(start, goal, eased)
                        target.cachedBoundingRadius = target.size.length() * 0.5f
                        if (target.isBasePart && target.anchored) place.staticPhysicsRevision++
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
                            else -> target.color = lerped
                        }
                    }
                    k == "Transparency" && start is Number && goal is Number -> {
                        val v = (start.toFloat() + (goal.toFloat() - start.toFloat()) * eased).coerceIn(0f, 1f)
                        if (target.className == "UIStroke") {
                            target.strokeTransparency = v
                            guiDirty = true
                        } else {
                            target.transparency = v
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
            if (guiDirty) onGuiChanged()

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

    private suspend fun requireModule(mod: Any?): Any? {
        val inst = mod as? RbxInstance ?: throw IllegalArgumentException("require expects a ModuleScript")
        if (moduleCache.containsKey(inst.id)) return moduleCache[inst.id]
        if (inst.id in requiringModules) {
            throw IllegalStateException("Cyclic ModuleScript require on '${inst.name}'")
        }
        requiringModules.add(inst.id)
        try {
            if (inst.scriptSource.isBlank()) {
                val bc = inst.scriptBytecode
                if (bc != null) {
                    val module = LuauBytecodeVm.decode(bc)
                    if (module != null && module.mainProtoId in module.protos.indices) {
                        opsBudget = 0
                        sliceOps = 0
                        val env = createRootEnv(inst)
                        val closure = LuauBytecodeClosure(module.protos[module.mainProtoId], module, emptyArray(), env)
                        val exported = LuauBytecodeVm.executeModule(module, env, vmHost)
                        moduleCache[inst.id] = exported
                        return exported
                    }
                }
                val empty = mutableMapOf<Any?, Any?>()
                moduleCache[inst.id] = empty
                return empty
            }
            opsBudget = 0
            sliceOps = 0
            val stmts = Parser(Lexer(inst.scriptSource).tokenize()).parseBlock()
            val env = createRootEnv(inst)
            var exported: Any? = null
            try {
                evalBlock(stmts, env)
            } catch (ret: ReturnException) {
                exported = ret.value
            } catch (_: BreakException) {
            } catch (_: ContinueException) {
            }
            moduleCache[inst.id] = exported
            return exported
        } finally {
            requiringModules.remove(inst.id)
        }
    }

    private fun luaArrayLen(tbl: Map<*, *>): Int {
        var i = 1
        while (tbl.containsKey(i.toDouble()) && tbl[i.toDouble()] != null) i++
        return i - 1
    }

    private fun buildDateTable(millis: Long, utc: Boolean): MutableMap<Any?, Any?> {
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

    private fun createRootEnv(scriptInst: RbxInstance): Env {
        val env = Env()
        val sName = scriptInst.name

        env.defineLocal("script", scriptInst)
        env.defineLocal("game", place.root)
        env.defineLocal("workspace", place.workspace)
        env.defineLocal("Workspace", place.workspace)
        env.defineLocal("_G", sharedG)
        env.defineLocal("shared", sharedTable)

        env.defineLocal("print", NativeFn { args ->
            onConsoleLog(ConsoleEntry.Level.INFO, sName, args.map { luaToStringMeta(it) }.joinToString(" "))
            null
        })
        env.defineLocal("warn", NativeFn { args ->
            onConsoleLog(ConsoleEntry.Level.WARN, sName, args.map { luaToStringMeta(it) }.joinToString(" "))
            null
        })
        env.defineLocal("tostring", NativeFn { args -> luaToStringMeta(args.firstOrNull()) })
        env.defineLocal("tonumber", NativeFn { args ->
            val v = args.getOrNull(0)
            val base = (args.getOrNull(1) as? Number)?.toInt()
            when {
                base != null && v is String && base in 2..36 -> v.trim().toLongOrNull(base)?.toDouble()
                v is Number -> v.toDouble()
                v is String -> v.trim().toDoubleOrNull()
                else -> null
            }
        })
        env.defineLocal("type", NativeFn { args ->
            when (args.firstOrNull()) {
                null -> "nil"
                is Number -> "number"
                is Boolean -> "boolean"
                is String -> "string"
                is MutableMap<*, *>, is Map<*, *> -> "table"
                is ScriptFn, is NativeFn, is LuauBytecodeClosure -> "function"
                is CoroutineProxy, is TaskHandle -> "thread"
                else -> "userdata"
            }
        })
        env.defineLocal("typeof", NativeFn { args ->
            when (args.firstOrNull()) {
                null -> "nil"
                is Number -> "number"
                is Boolean -> "boolean"
                is String -> "string"
                is Map<*, *> -> "table"
                is ScriptFn, is NativeFn, is LuauBytecodeClosure -> "function"
                is CoroutineProxy, is TaskHandle -> "thread"
                is Vec3 -> "Vector3"
                is Vec2 -> "Vector2"
                is CFrame -> "CFrame"
                is Color3 -> "Color3"
                is UDim -> "UDim"
                is UDim2 -> "UDim2"
                is TweenInfo -> "TweenInfo"
                is ColorSequence -> "ColorSequence"
                is ColorSequenceKeypoint -> "ColorSequenceKeypoint"
                is NumberSequence -> "NumberSequence"
                is NumberSequenceKeypoint -> "NumberSequenceKeypoint"
                is NumberRange -> "NumberRange"
                is RaycastParamsProxy -> "RaycastParams"
                is OverlapParamsProxy -> "OverlapParams"
                is RaycastResult -> "RaycastResult"
                is SignalProxy -> "RBXScriptSignal"
                is ConnectionProxy -> "RBXScriptConnection"
                is DateTimeProxy -> "DateTime"
                is LuauBuffer -> "buffer"
                is LuauSharedTable -> "SharedTable"
                is LuauRandom -> "Random"
                is RbxBrickColor -> "BrickColor"
                is RbxRay -> "Ray"
                is RbxRect -> "Rect"
                is AnimationTrackProxy, is RbxInstance, is CharacterModelProxy, is CharacterHitPartProxy, is HumanoidProxy, is CameraProxy -> "Instance"
                is RbxEnumItem, is RbxMaterial, is PartShape, is AvatarRigType, is EasingStyle, is EasingDirection, is NormalId -> "EnumItem"
                else -> "userdata"
            }
        })
        env.defineLocal("tick", NativeFn { System.currentTimeMillis() / 1000.0 })
        env.defineLocal("time", NativeFn { simTime })
        env.defineLocal("elapsedTime", NativeFn { simTime })

        env.defineLocal("require", NativeFn { args -> requireModule(args.firstOrNull()) })

        env.defineLocal("setmetatable", NativeFn { args ->
            val tbl = args.getOrNull(0)
            @Suppress("UNCHECKED_CAST")
            val mt = args.getOrNull(1) as? MutableMap<Any?, Any?>
            if (tbl != null) {
                if (mt == null) metatables.remove(tbl) else metatables[tbl] = mt
            }
            tbl
        })
        env.defineLocal("getmetatable", NativeFn { args ->
            args.firstOrNull()?.let { metatables[it] }
        })
        env.defineLocal("rawget", NativeFn { args ->
            val tbl = args.getOrNull(0) as? Map<*, *>
            val key = args.getOrNull(1)
            tbl?.get(key)
        })
        env.defineLocal("rawset", NativeFn { args ->
            @Suppress("UNCHECKED_CAST")
            val tbl = args.getOrNull(0) as? MutableMap<Any?, Any?>
            if (tbl != null) tbl[args.getOrNull(1)] = args.getOrNull(2)
            tbl
        })
        env.defineLocal("rawequal", NativeFn { args -> args.getOrNull(0) == args.getOrNull(1) })
        env.defineLocal("rawlen", NativeFn { args ->
            when (val v = args.firstOrNull()) {
                is String -> v.length.toDouble()
                is Map<*, *> -> luaArrayLen(v).toDouble()
                else -> 0.0
            }
        })
        env.defineLocal("next", NativeFn { args ->
            val tbl = args.getOrNull(0) as? Map<*, *> ?: return@NativeFn null
            val key = args.getOrNull(1)
            val entries = tbl.entries.filter { it.value != null }
            if (entries.isEmpty()) return@NativeFn null
            if (key == null) {
                val e = entries.first()
                MultiReturn(listOf(e.key, e.value))
            } else {
                val idx = entries.indexOfFirst { it.key == key }
                if (idx >= 0 && idx + 1 < entries.size) {
                    val e = entries[idx + 1]
                    MultiReturn(listOf(e.key, e.value))
                } else null
            }
        })
        env.defineLocal("select", NativeFn { args ->
            val sel = args.getOrNull(0)
            val rest = if (args.size > 1) args.drop(1) else emptyList()
            if (sel?.toString() == "#") {
                rest.size.toDouble()
            } else {
                val n = (sel as? Number)?.toInt() ?: 1
                val startIdx = if (n < 0) (rest.size + n).coerceAtLeast(0) else (n - 1).coerceAtLeast(0)
                if (startIdx >= rest.size) null
                else {
                    val slice = rest.subList(startIdx, rest.size)
                    if (slice.size == 1) slice[0] else MultiReturn(slice)
                }
            }
        })
        val unpackFn = NativeFn { args ->
            val tbl = args.getOrNull(0) as? Map<*, *> ?: return@NativeFn null
            val i = (args.getOrNull(1) as? Number)?.toInt() ?: 1
            val j = (args.getOrNull(2) as? Number)?.toInt() ?: luaArrayLen(tbl)
            if (i > j) return@NativeFn null
            val list = (i..j).map { tbl[it.toDouble()] }
            if (list.size == 1) list[0] else MultiReturn(list)
        }
        env.defineLocal("unpack", unpackFn)

        env.defineLocal("pcall", NativeFn { args ->
            val fn = args.firstOrNull()
            val callArgs = if (args.size > 1) args.drop(1) else emptyList()
            try {
                when (val res = callCallable(fn, callArgs)) {
                    is MultiReturn -> MultiReturn(listOf(true) + res.values)
                    null -> MultiReturn(listOf(true))
                    else -> MultiReturn(listOf(true, res))
                }
            } catch (e: Exception) {
                MultiReturn(listOf(false, e.message ?: "error"))
            }
        })
        env.defineLocal("xpcall", NativeFn { args ->
            val fn = args.getOrNull(0)
            val errHandler = args.getOrNull(1)
            val callArgs = if (args.size > 2) args.drop(2) else emptyList()
            try {
                when (val res = callCallable(fn, callArgs)) {
                    is MultiReturn -> MultiReturn(listOf(true) + res.values)
                    null -> MultiReturn(listOf(true))
                    else -> MultiReturn(listOf(true, res))
                }
            } catch (e: Exception) {
                val rawMsg = e.message ?: "error"
                val handled = if (errHandler != null) {
                    runCatching { callCallable(errHandler, listOf(rawMsg)) }.getOrNull() ?: rawMsg
                } else rawMsg
                MultiReturn(listOf(false, handled))
            }
        })
        env.defineLocal("assert", NativeFn { args ->
            val cond = args.firstOrNull()
            if (!isTruthy(cond)) {
                throw IllegalStateException(args.getOrNull(1)?.toString() ?: "assertion failed!")
            }
            if (args.size <= 1) cond else MultiReturn(args)
        })
        env.defineLocal("error", NativeFn { args ->
            throw IllegalStateException(args.firstOrNull()?.toString() ?: "Lua error")
        })

        val waitFn = NativeFn { args ->
            val sec = ((args.firstOrNull() as? Number)?.toDouble() ?: 0.016).coerceAtLeast(0.016)
            suspendCancellableCoroutine<Double> { cont ->
                synchronized(sleepLock) { sleepQueue.add(WakeEntry(simTime + sec, cont)) }
            }
        }
        env.defineLocal("wait", waitFn)
        env.defineLocal("delay", NativeFn { args ->
            val sec = ((args.getOrNull(0) as? Number)?.toDouble() ?: 0.016).coerceAtLeast(0.016)
            val fn = args.getOrNull(1)
            val callArgs = if (args.size > 2) args.drop(2) else emptyList()
            val handle = TaskHandle()
            handle.job = scope.launch {
                try {
                    suspendCancellableCoroutine<Double> { cont ->
                        synchronized(sleepLock) { sleepQueue.add(WakeEntry(simTime + sec, cont)) }
                    }
                    opsBudget = 0
                    callCallable(fn, callArgs)
                } catch (e: Exception) {
                    if (e !is kotlinx.coroutines.CancellationException) {
                        onConsoleLog(ConsoleEntry.Level.ERROR, sName, e.message ?: "delay error")
                    }
                }
            }
            handle
        })
        env.defineLocal("task", mutableMapOf<String, Any?>(
            "wait" to waitFn,
            "spawn" to NativeFn { args ->
                val fn = args.firstOrNull()
                val callArgs = if (args.size > 1) args.drop(1) else emptyList()
                val handle = TaskHandle()
                handle.job = scope.launch {
                    try {
                        opsBudget = 0
                        callCallable(fn, callArgs)
                    } catch (e: Exception) {
                        if (e !is kotlinx.coroutines.CancellationException) {
                            onConsoleLog(ConsoleEntry.Level.ERROR, sName, e.message ?: "task.spawn error")
                        }
                    }
                }
                handle
            },
            "defer" to NativeFn { args ->
                val fn = args.firstOrNull()
                val callArgs = if (args.size > 1) args.drop(1) else emptyList()
                val handle = TaskHandle()
                handle.job = scope.launch {
                    try {
                        opsBudget = 0
                        callCallable(fn, callArgs)
                    } catch (e: Exception) {
                        if (e !is kotlinx.coroutines.CancellationException) {
                            onConsoleLog(ConsoleEntry.Level.ERROR, sName, e.message ?: "task.defer error")
                        }
                    }
                }
                handle
            },
            "delay" to NativeFn { args ->
                val sec = ((args.getOrNull(0) as? Number)?.toDouble() ?: 0.016).coerceAtLeast(0.016)
                val fn = args.getOrNull(1)
                val callArgs = if (args.size > 2) args.drop(2) else emptyList()
                val handle = TaskHandle()
                handle.job = scope.launch {
                    try {
                        suspendCancellableCoroutine<Double> { cont ->
                            synchronized(sleepLock) { sleepQueue.add(WakeEntry(simTime + sec, cont)) }
                        }
                        opsBudget = 0
                        callCallable(fn, callArgs)
                    } catch (e: Exception) {
                        if (e !is kotlinx.coroutines.CancellationException) {
                            onConsoleLog(ConsoleEntry.Level.ERROR, sName, e.message ?: "task.delay error")
                        }
                    }
                }
                handle
            },
            "cancel" to NativeFn { args ->
                when (val h = args.firstOrNull()) {
                    is TaskHandle -> h.job?.cancel()
                    is CoroutineProxy -> {
                        h.job?.cancel()
                        h.status = "dead"
                    }
                }
                null
            },
            "synchronize" to NativeFn {
                if (parallelDepth > 0) parallelDepth -= 1
                suspendCancellableCoroutine<Unit> { cont ->
                    pendingMainCallbacks.add {
                        if (cont.isActive) cont.resume(Unit)
                    }
                }
                null
            },
            "desynchronize" to NativeFn {
                parallelDepth += 1
                suspendCancellableCoroutine<Unit> { cont ->
                    kotlinx.coroutines.Dispatchers.Default.dispatch(cont.context) {
                        if (cont.isActive) cont.resume(Unit)
                    }
                }
                null
            }
        ))

        env.defineLocal("pairs", NativeFn { args ->
            val t = args.firstOrNull() as? Map<*, *> ?: return@NativeFn NativeFn { emptyList<Any?>() }
            val entries = t.entries.toList()
            var idx = 0
            NativeFn {
                if (idx < entries.size) {
                    val e = entries[idx++]
                    MultiReturn(listOf(e.key, e.value))
                } else emptyList<Any?>()
            }
        })
        env.defineLocal("ipairs", NativeFn { args ->
            val t = args.firstOrNull() as? Map<*, *> ?: return@NativeFn NativeFn { emptyList<Any?>() }
            var idx = 1
            NativeFn {
                val k = idx.toDouble()
                if (t.containsKey(k) && t[k] != null) {
                    idx++
                    MultiReturn(listOf(k, t[k]))
                } else emptyList<Any?>()
            }
        })

        env.defineLocal("string", buildStringLib())
        env.defineLocal("bit32", buildBit32Lib())
        env.defineLocal("utf8", buildUtf8Lib())
        env.defineLocal("coroutine", buildCoroutineLib())
        env.defineLocal("buffer", buildBufferLib())
        env.defineLocal("debug", buildDebugLib())
        env.defineLocal("SharedTable", buildSharedTableLib())
        env.defineLocal("vector", buildVectorLib())

        env.defineLocal("os", mutableMapOf<String, Any?>(
            "clock" to NativeFn { simTime },
            "time" to NativeFn { (System.currentTimeMillis() / 1000L).toDouble() },
            "difftime" to NativeFn { args ->
                val t2 = (args.getOrNull(0) as? Number)?.toDouble() ?: 0.0
                val t1 = (args.getOrNull(1) as? Number)?.toDouble() ?: 0.0
                t2 - t1
            },
            "date" to NativeFn { args ->
                var fmt = args.getOrNull(0)?.toString() ?: "%c"
                val timeSec = (args.getOrNull(1) as? Number)?.toDouble()
                val millis = if (timeSec != null) (timeSec * 1000.0).toLong() else System.currentTimeMillis()
                val utc = fmt.startsWith("!")
                if (utc) fmt = fmt.drop(1)
                if (fmt == "*t") {
                    buildDateTable(millis, utc)
                } else {
                    val tz = if (utc) TimeZone.getTimeZone("UTC") else TimeZone.getDefault()
                    val dateObj = Date(millis)
                    fun f(pat: String) = SimpleDateFormat(pat, Locale.US).apply { timeZone = tz }.format(dateObj)
                    fmt.replace("%Y", f("yyyy"))
                        .replace("%m", f("MM"))
                        .replace("%d", f("dd"))
                        .replace("%H", f("HH"))
                        .replace("%M", f("mm"))
                        .replace("%S", f("ss"))
                        .replace("%c", f("yyyy-MM-dd HH:mm:ss"))
                }
            }
        ))

        env.defineLocal("DateTime", mutableMapOf<String, Any?>(
            "now" to NativeFn { DateTimeProxy(System.currentTimeMillis()) },
            "fromUnixTimestamp" to NativeFn { args ->
                val sec = (args.firstOrNull() as? Number)?.toDouble() ?: 0.0
                DateTimeProxy((sec * 1000.0).toLong())
            },
            "fromUnixTimestampMillis" to NativeFn { args ->
                DateTimeProxy((args.firstOrNull() as? Number)?.toLong() ?: 0L)
            }
        ))

        env.defineLocal("table", mutableMapOf<String, Any?>(
            "insert" to NativeFn { args ->
                @Suppress("UNCHECKED_CAST")
                val tbl = args.getOrNull(0) as? MutableMap<Any?, Any?> ?: return@NativeFn null
                val len = luaArrayLen(tbl)
                if (args.size >= 3) {
                    val pos = (args[1] as? Number)?.toInt() ?: (len + 1)
                    for (i in len downTo pos) {
                        tbl[(i + 1).toDouble()] = tbl[i.toDouble()]
                    }
                    tbl[pos.toDouble()] = args[2]
                } else if (args.size == 2) {
                    tbl[(len + 1).toDouble()] = args[1]
                }
                null
            },
            "remove" to NativeFn { args ->
                @Suppress("UNCHECKED_CAST")
                val tbl = args.getOrNull(0) as? MutableMap<Any?, Any?> ?: return@NativeFn null
                val len = luaArrayLen(tbl)
                if (len == 0) return@NativeFn null
                val pos = (args.getOrNull(1) as? Number)?.toInt() ?: len
                val removed = tbl[pos.toDouble()]
                for (i in pos until len) {
                    tbl[i.toDouble()] = tbl[(i + 1).toDouble()]
                }
                tbl.remove(len.toDouble())
                removed
            },
            "concat" to NativeFn { args ->
                val tbl = args.getOrNull(0) as? Map<*, *> ?: return@NativeFn ""
                val sep = args.getOrNull(1)?.toString() ?: ""
                val i = (args.getOrNull(2) as? Number)?.toInt() ?: 1
                val j = (args.getOrNull(3) as? Number)?.toInt() ?: luaArrayLen(tbl)
                if (i > j) "" else (i..j).mapNotNull { tbl[it.toDouble()]?.let { v -> luaToString(v) } }.joinToString(sep)
            },
            "find" to NativeFn { args ->
                val tbl = args.getOrNull(0) as? Map<*, *> ?: return@NativeFn null
                val needle = args.getOrNull(1)
                val init = (args.getOrNull(2) as? Number)?.toInt() ?: 1
                val len = luaArrayLen(tbl)
                var found: Double? = null
                for (i in init..len) {
                    if (tbl[i.toDouble()] == needle) {
                        found = i.toDouble()
                        break
                    }
                }
                found
            },
            "sort" to NativeFn { args ->
                @Suppress("UNCHECKED_CAST")
                val tbl = args.getOrNull(0) as? MutableMap<Any?, Any?> ?: return@NativeFn null
                val cmp = args.getOrNull(1)
                val len = luaArrayLen(tbl)
                if (len > 1) {
                    val items = (1..len).map { tbl[it.toDouble()] }.toMutableList()
                    if (cmp == null) {
                        items.sortWith { a, b ->
                            when {
                                a is Number && b is Number -> a.toDouble().compareTo(b.toDouble())
                                a is String && b is String -> a.compareTo(b)
                                else -> luaToString(a).compareTo(luaToString(b))
                            }
                        }
                    } else {
                        // Simple insertion/selection sort supporting suspend comparator
                        for (i in 1 until items.size) {
                            val cur = items[i]
                            var j = i - 1
                            while (j >= 0) {
                                val res = callCallable(cmp, listOf(cur, items[j]))
                                if (isTruthy(res)) {
                                    items[j + 1] = items[j]
                                    j--
                                } else break
                            }
                            items[j + 1] = cur
                        }
                    }
                    for (i in items.indices) {
                        tbl[(i + 1).toDouble()] = items[i]
                    }
                }
                null
            },
            "pack" to NativeFn { args ->
                val out = mutableMapOf<Any?, Any?>()
                args.forEachIndexed { idx, v -> out[(idx + 1).toDouble()] = v }
                out["n"] = args.size.toDouble()
                out
            },
            "unpack" to unpackFn,
            "create" to NativeFn { args ->
                val count = ((args.getOrNull(0) as? Number)?.toInt() ?: 0).coerceIn(0, 100_000)
                val fill = args.getOrNull(1)
                val out = mutableMapOf<Any?, Any?>()
                if (fill != null) {
                    for (i in 1..count) out[i.toDouble()] = fill
                }
                out
            },
            "move" to NativeFn { args ->
                @Suppress("UNCHECKED_CAST")
                val src = args.getOrNull(0) as? Map<Any?, Any?> ?: return@NativeFn null
                val a = (args.getOrNull(1) as? Number)?.toInt() ?: 1
                val b = (args.getOrNull(2) as? Number)?.toInt() ?: 0
                val t = (args.getOrNull(3) as? Number)?.toInt() ?: 1
                @Suppress("UNCHECKED_CAST")
                val dst = (args.getOrNull(4) as? MutableMap<Any?, Any?>) ?: (src as? MutableMap<Any?, Any?>) ?: return@NativeFn null
                val slice = (a..b).map { src[it.toDouble()] }
                slice.forEachIndexed { idx, v -> dst[(t + idx).toDouble()] = v }
                dst
            },
            "freeze" to NativeFn { args ->
                val tbl = args.firstOrNull()
                if (tbl != null) frozenTables.add(tbl)
                tbl
            },
            "isfrozen" to NativeFn { args ->
                val tbl = args.firstOrNull()
                tbl != null && tbl in frozenTables
            },
            "getn" to NativeFn { args ->
                val tbl = args.firstOrNull() as? Map<*, *> ?: return@NativeFn 0.0
                luaArrayLen(tbl).toDouble()
            },
            "clone" to NativeFn { args ->
                val tbl = args.getOrNull(0) as? Map<*, *> ?: return@NativeFn mutableMapOf<Any?, Any?>()
                tbl.toMutableMap()
            },
            "clear" to NativeFn { args ->
                @Suppress("UNCHECKED_CAST")
                val tbl = args.getOrNull(0) as? MutableMap<Any?, Any?>
                tbl?.clear()
                null
            },
            "maxn" to NativeFn { args ->
                val tbl = args.firstOrNull() as? Map<*, *> ?: return@NativeFn 0.0
                var maxIdx = 0.0
                for ((tk, tv) in tbl) {
                    if (tv != null && tk is Number) {
                        val d = tk.toDouble()
                        if (d > maxIdx && d % 1.0 == 0.0) maxIdx = d
                    }
                }
                maxIdx
            }
        ))

        env.defineLocal("TweenInfo", mutableMapOf<String, Any?>(
            "new" to NativeFn { args ->
                TweenInfo(
                    time = (args.getOrNull(0) as? Number)?.toFloat() ?: 1f,
                    easingStyle = EasingStyle.fromAny(args.getOrNull(1)),
                    easingDirection = EasingDirection.fromAny(args.getOrNull(2)),
                    repeatCount = (args.getOrNull(3) as? Number)?.toInt() ?: 0,
                    reverses = (args.getOrNull(4) as? Boolean) ?: false,
                    delayTime = (args.getOrNull(5) as? Number)?.toFloat() ?: 0f
                )
            }
        ))

        env.defineLocal("RaycastParams", mutableMapOf<String, Any?>(
            "new" to NativeFn { RaycastParamsProxy() }
        ))
        env.defineLocal("OverlapParams", mutableMapOf<String, Any?>(
            "new" to NativeFn { OverlapParamsProxy() }
        ))
        env.defineLocal("Random", mutableMapOf<String, Any?>(
            "new" to NativeFn { args ->
                val seed = (args.firstOrNull() as? Number)?.toLong()
                LuauRandom(seed)
            }
        ))
        env.defineLocal("Ray", mutableMapOf<String, Any?>(
            "new" to NativeFn { args ->
                RbxRay(
                    origin = args.getOrNull(0) as? Vec3 ?: Vec3.ZERO,
                    direction = args.getOrNull(1) as? Vec3 ?: Vec3(0f, 0f, -1f)
                )
            }
        ))
        env.defineLocal("Rect", mutableMapOf<String, Any?>(
            "new" to NativeFn { args ->
                val a = args.getOrNull(0)
                val b = args.getOrNull(1)
                if (a is Vec2 && b is Vec2) {
                    RbxRect(a, b)
                } else {
                    RbxRect(
                        min = Vec2((a as? Number)?.toFloat() ?: 0f, (b as? Number)?.toFloat() ?: 0f),
                        max = Vec2((args.getOrNull(2) as? Number)?.toFloat() ?: 0f, (args.getOrNull(3) as? Number)?.toFloat() ?: 0f)
                    )
                }
            }
        ))

        env.defineLocal("math", mutableMapOf<String, Any?>(
            "pi" to PI,
            "huge" to Double.POSITIVE_INFINITY,
            "abs" to NativeFn { args -> abs((args.firstOrNull() as? Number)?.toDouble() ?: 0.0) },
            "sin" to NativeFn { args -> sin((args.firstOrNull() as? Number)?.toDouble() ?: 0.0) },
            "cos" to NativeFn { args -> cos((args.firstOrNull() as? Number)?.toDouble() ?: 0.0) },
            "tan" to NativeFn { args -> tan((args.firstOrNull() as? Number)?.toDouble() ?: 0.0) },
            "sinh" to NativeFn { args -> kotlin.math.sinh((args.firstOrNull() as? Number)?.toDouble() ?: 0.0) },
            "cosh" to NativeFn { args -> kotlin.math.cosh((args.firstOrNull() as? Number)?.toDouble() ?: 0.0) },
            "tanh" to NativeFn { args -> kotlin.math.tanh((args.firstOrNull() as? Number)?.toDouble() ?: 0.0) },
            "asin" to NativeFn { args -> asin((args.firstOrNull() as? Number)?.toDouble() ?: 0.0) },
            "acos" to NativeFn { args -> acos((args.firstOrNull() as? Number)?.toDouble() ?: 0.0) },
            "atan" to NativeFn { args -> atan((args.firstOrNull() as? Number)?.toDouble() ?: 0.0) },
            "atan2" to NativeFn { args ->
                atan2(
                    (args.getOrNull(0) as? Number)?.toDouble() ?: 0.0,
                    (args.getOrNull(1) as? Number)?.toDouble() ?: 1.0
                )
            },
            "log" to NativeFn { args ->
                val x = (args.getOrNull(0) as? Number)?.toDouble() ?: 1.0
                val base = (args.getOrNull(1) as? Number)?.toDouble()
                if (base != null && base > 0.0) ln(x) / ln(base) else ln(x)
            },
            "log10" to NativeFn { args -> log10((args.firstOrNull() as? Number)?.toDouble() ?: 1.0) },
            "exp" to NativeFn { args -> exp((args.firstOrNull() as? Number)?.toDouble() ?: 0.0) },
            "ldexp" to NativeFn { args ->
                val m = (args.getOrNull(0) as? Number)?.toDouble() ?: 0.0
                val e = (args.getOrNull(1) as? Number)?.toInt() ?: 0
                m * 2.0.pow(e)
            },
            "frexp" to NativeFn { args ->
                val x = (args.firstOrNull() as? Number)?.toDouble() ?: 0.0
                if (x == 0.0) MultiReturn(listOf(0.0, 0.0))
                else {
                    val expVal = floor(ln(abs(x)) / ln(2.0)).toInt() + 1
                    val mant = x / 2.0.pow(expVal)
                    MultiReturn(listOf(mant, expVal.toDouble()))
                }
            },
            "fmod" to NativeFn { args ->
                val a = (args.getOrNull(0) as? Number)?.toDouble() ?: 0.0
                val b = (args.getOrNull(1) as? Number)?.toDouble() ?: 1.0
                if (b == 0.0) Double.NaN else a % b
            },
            "modf" to NativeFn { args ->
                val x = (args.firstOrNull() as? Number)?.toDouble() ?: 0.0
                val intPart = kotlin.math.truncate(x)
                MultiReturn(listOf(intPart, x - intPart))
            },
            "map" to NativeFn { args ->
                val x = (args.getOrNull(0) as? Number)?.toDouble() ?: 0.0
                val inMin = (args.getOrNull(1) as? Number)?.toDouble() ?: 0.0
                val inMax = (args.getOrNull(2) as? Number)?.toDouble() ?: 1.0
                val outMin = (args.getOrNull(3) as? Number)?.toDouble() ?: 0.0
                val outMax = (args.getOrNull(4) as? Number)?.toDouble() ?: 1.0
                val span = inMax - inMin
                if (span == 0.0) outMin else outMin + (x - inMin) * (outMax - outMin) / span
            },
            "sign" to NativeFn { args -> sign((args.firstOrNull() as? Number)?.toDouble() ?: 0.0) },
            "noise" to NativeFn { args ->
                LuauPerlinNoise.noise(
                    (args.getOrNull(0) as? Number)?.toDouble() ?: 0.0,
                    (args.getOrNull(1) as? Number)?.toDouble() ?: 0.0,
                    (args.getOrNull(2) as? Number)?.toDouble() ?: 0.0
                )
            },
            "floor" to NativeFn { args -> floor((args.firstOrNull() as? Number)?.toDouble() ?: 0.0) },
            "ceil" to NativeFn { args -> ceil((args.firstOrNull() as? Number)?.toDouble() ?: 0.0) },
            "round" to NativeFn { args -> round((args.firstOrNull() as? Number)?.toDouble() ?: 0.0) },
            "sqrt" to NativeFn { args -> sqrt((args.firstOrNull() as? Number)?.toDouble() ?: 0.0) },
            "rad" to NativeFn { args -> Math.toRadians((args.firstOrNull() as? Number)?.toDouble() ?: 0.0) },
            "deg" to NativeFn { args -> Math.toDegrees((args.firstOrNull() as? Number)?.toDouble() ?: 0.0) },
            "min" to NativeFn { args -> args.mapNotNull { (it as? Number)?.toDouble() }.minOrNull() ?: 0.0 },
            "max" to NativeFn { args -> args.mapNotNull { (it as? Number)?.toDouble() }.maxOrNull() ?: 0.0 },
            "clamp" to NativeFn { args ->
                val x = (args.getOrNull(0) as? Number)?.toDouble() ?: 0.0
                val lo = (args.getOrNull(1) as? Number)?.toDouble() ?: 0.0
                val hi = (args.getOrNull(2) as? Number)?.toDouble() ?: 1.0
                x.coerceIn(lo, hi)
            },
            "random" to NativeFn { args ->
                when (args.size) {
                    0 -> Random.nextDouble()
                    1 -> Random.nextInt(1, ((args[0] as? Number)?.toInt() ?: 1).coerceAtLeast(2)).toDouble()
                    else -> {
                        val a = (args[0] as? Number)?.toInt() ?: 0
                        val b = (args[1] as? Number)?.toInt() ?: 1
                        Random.nextInt(min(a, b), max(a, b) + 1).toDouble()
                    }
                }
            }
        ))

        env.defineLocal("Vector2", mutableMapOf<String, Any?>(
            "new" to NativeFn { args ->
                Vec2(
                    (args.getOrNull(0) as? Number)?.toFloat() ?: 0f,
                    (args.getOrNull(1) as? Number)?.toFloat() ?: 0f
                )
            },
            "zero" to Vec2.ZERO,
            "one" to Vec2(1f, 1f)
        ))

        env.defineLocal("UDim", mutableMapOf<String, Any?>(
            "new" to NativeFn { args ->
                UDim(
                    (args.getOrNull(0) as? Number)?.toFloat() ?: 0f,
                    (args.getOrNull(1) as? Number)?.toInt() ?: 0
                )
            }
        ))

        env.defineLocal("UDim2", mutableMapOf<String, Any?>(
            "new" to NativeFn { args ->
                UDim2(
                    (args.getOrNull(0) as? Number)?.toFloat() ?: 0f,
                    (args.getOrNull(1) as? Number)?.toInt() ?: 0,
                    (args.getOrNull(2) as? Number)?.toFloat() ?: 0f,
                    (args.getOrNull(3) as? Number)?.toInt() ?: 0
                )
            },
            "fromScale" to NativeFn { args ->
                UDim2(
                    (args.getOrNull(0) as? Number)?.toFloat() ?: 0f,
                    0,
                    (args.getOrNull(1) as? Number)?.toFloat() ?: 0f,
                    0
                )
            },
            "fromOffset" to NativeFn { args ->
                UDim2(
                    0f,
                    (args.getOrNull(0) as? Number)?.toInt() ?: 0,
                    0f,
                    (args.getOrNull(1) as? Number)?.toInt() ?: 0
                )
            }
        ))

        env.defineLocal("Vector3", mutableMapOf<String, Any?>(
            "new" to NativeFn { args ->
                Vec3(
                    (args.getOrNull(0) as? Number)?.toFloat() ?: 0f,
                    (args.getOrNull(1) as? Number)?.toFloat() ?: 0f,
                    (args.getOrNull(2) as? Number)?.toFloat() ?: 0f
                )
            },
            "FromNormalId" to NativeFn { args ->
                NormalId.fromAny(args.firstOrNull()).localNormal
            },
            "FromAxis" to NativeFn { args ->
                when (args.firstOrNull()?.toString()?.lowercase()) {
                    "x", "0" -> Vec3(1f, 0f, 0f)
                    "y", "1" -> Vec3(0f, 1f, 0f)
                    else -> Vec3(0f, 0f, 1f)
                }
            },
            "zero" to Vec3.ZERO,
            "one" to Vec3.ONE,
            "xAxis" to Vec3(1f, 0f, 0f),
            "yAxis" to Vec3(0f, 1f, 0f),
            "zAxis" to Vec3(0f, 0f, 1f)
        ))

        val anglesFn = NativeFn { args ->
            CFrame.fromAnglesXYZ(
                (args.getOrNull(0) as? Number)?.toFloat() ?: 0f,
                (args.getOrNull(1) as? Number)?.toFloat() ?: 0f,
                (args.getOrNull(2) as? Number)?.toFloat() ?: 0f
            )
        }
        val orientFn = NativeFn { args ->
            CFrame.fromOrientationYXZ(
                (args.getOrNull(0) as? Number)?.toFloat() ?: 0f,
                (args.getOrNull(1) as? Number)?.toFloat() ?: 0f,
                (args.getOrNull(2) as? Number)?.toFloat() ?: 0f
            )
        }
        env.defineLocal("CFrame", mutableMapOf<String, Any?>(
            "identity" to CFrame.IDENTITY,
            "new" to NativeFn { args ->
                when {
                    args.isEmpty() -> CFrame.IDENTITY
                    args[0] is Vec3 && args.getOrNull(1) is Vec3 -> CFrame.lookAt(args[0] as Vec3, args[1] as Vec3)
                    args[0] is Vec3 -> {
                        val v = args[0] as Vec3
                        CFrame.fromTranslation(v.x, v.y, v.z)
                    }
                    args.size >= 12 -> CFrame(
                        position = Vec3(
                            (args[0] as? Number)?.toFloat() ?: 0f,
                            (args[1] as? Number)?.toFloat() ?: 0f,
                            (args[2] as? Number)?.toFloat() ?: 0f
                        ),
                        r00 = (args[3] as? Number)?.toFloat() ?: 1f,
                        r01 = (args[4] as? Number)?.toFloat() ?: 0f,
                        r02 = (args[5] as? Number)?.toFloat() ?: 0f,
                        r10 = (args[6] as? Number)?.toFloat() ?: 0f,
                        r11 = (args[7] as? Number)?.toFloat() ?: 1f,
                        r12 = (args[8] as? Number)?.toFloat() ?: 0f,
                        r20 = (args[9] as? Number)?.toFloat() ?: 0f,
                        r21 = (args[10] as? Number)?.toFloat() ?: 0f,
                        r22 = (args[11] as? Number)?.toFloat() ?: 1f
                    )
                    else -> CFrame.fromTranslation(
                        (args.getOrNull(0) as? Number)?.toFloat() ?: 0f,
                        (args.getOrNull(1) as? Number)?.toFloat() ?: 0f,
                        (args.getOrNull(2) as? Number)?.toFloat() ?: 0f
                    )
                }
            },
            "lookAt" to NativeFn { args ->
                val eye = args.getOrNull(0) as? Vec3 ?: Vec3.ZERO
                val target = args.getOrNull(1) as? Vec3 ?: Vec3.ZERO
                val up = args.getOrNull(2) as? Vec3 ?: Vec3.UP
                CFrame.lookAt(eye, target, up)
            },
            "Angles" to anglesFn,
            "fromEulerAnglesXYZ" to anglesFn,
            "fromEulerAnglesYXZ" to orientFn,
            "fromOrientation" to orientFn,
            "fromMatrix" to NativeFn { args ->
                val pos = args.getOrNull(0) as? Vec3 ?: Vec3.ZERO
                val vX = args.getOrNull(1) as? Vec3 ?: Vec3(1f, 0f, 0f)
                val vY = args.getOrNull(2) as? Vec3 ?: Vec3(0f, 1f, 0f)
                val vZ = args.getOrNull(3) as? Vec3
                CFrame.fromMatrix(pos, vX, vY, vZ)
            },
            "fromAxisAngle" to NativeFn { args ->
                val axis = args.getOrNull(0) as? Vec3 ?: Vec3.UP
                val angle = (args.getOrNull(1) as? Number)?.toFloat() ?: 0f
                CFrame.fromAxisAngle(axis, angle)
            }
        ))

        env.defineLocal("Color3", mutableMapOf<String, Any?>(
            "new" to NativeFn { args ->
                Color3(
                    (args.getOrNull(0) as? Number)?.toFloat() ?: 0f,
                    (args.getOrNull(1) as? Number)?.toFloat() ?: 0f,
                    (args.getOrNull(2) as? Number)?.toFloat() ?: 0f
                )
            },
            "fromRGB" to NativeFn { args ->
                Color3.fromRgb(
                    (args.getOrNull(0) as? Number)?.toInt() ?: 0,
                    (args.getOrNull(1) as? Number)?.toInt() ?: 0,
                    (args.getOrNull(2) as? Number)?.toInt() ?: 0
                )
            },
            "fromHSV" to NativeFn { args ->
                val h = ((args.getOrNull(0) as? Number)?.toFloat() ?: 0f) * 360f
                val s = (args.getOrNull(1) as? Number)?.toFloat() ?: 1f
                val v = (args.getOrNull(2) as? Number)?.toFloat() ?: 1f
                val argb = android.graphics.Color.HSVToColor(floatArrayOf(h, s, v))
                Color3.fromRgb(
                    android.graphics.Color.red(argb),
                    android.graphics.Color.green(argb),
                    android.graphics.Color.blue(argb)
                )
            },
            "fromHex" to NativeFn { args ->
                Color3.fromHex(args.firstOrNull()?.toString() ?: "#FFFFFF")
            }
        ))

        env.defineLocal("BrickColor", mutableMapOf<String, Any?>(
            "new" to NativeFn { args ->
                when (val v = args.firstOrNull()) {
                    is Number -> RbxBrickColor.fromId(v.toInt())
                    is String -> RbxBrickColor.fromName(v)
                    is Color3 -> RbxBrickColor.fromColor3(v)
                    is RbxBrickColor -> v
                    else -> {
                        if (args.size >= 3 && args[0] is Number && args[1] is Number && args[2] is Number) {
                            RbxBrickColor.fromColor3(
                                Color3(
                                    (args[0] as Number).toFloat(),
                                    (args[1] as Number).toFloat(),
                                    (args[2] as Number).toFloat()
                                )
                            )
                        } else {
                            RbxBrickColor.fromId(194)
                        }
                    }
                }
            },
            "White" to NativeFn { RbxBrickColor.fromId(1) },
            "Black" to NativeFn { RbxBrickColor.fromId(26) },
            "Red" to NativeFn { RbxBrickColor.fromId(21) },
            "Blue" to NativeFn { RbxBrickColor.fromId(23) },
            "Green" to NativeFn { RbxBrickColor.fromId(28) },
            "Yellow" to NativeFn { RbxBrickColor.fromId(24) },
            "Gray" to NativeFn { RbxBrickColor.fromId(194) },
            "DarkGray" to NativeFn { RbxBrickColor.fromId(199) },
            "palette" to NativeFn { args ->
                val e = BrickColors.paletteEntry((args.firstOrNull() as? Number)?.toInt() ?: 0)
                RbxBrickColor(e.id, e.name, e.color)
            },
            "Random" to NativeFn {
                val e = BrickColors.randomEntry()
                RbxBrickColor(e.id, e.name, e.color)
            },
            "random" to NativeFn {
                val e = BrickColors.randomEntry()
                RbxBrickColor(e.id, e.name, e.color)
            }
        ))

        env.defineLocal("ColorSequenceKeypoint", mutableMapOf<String, Any?>(
            "new" to NativeFn { args ->
                ColorSequenceKeypoint(
                    time = ((args.getOrNull(0) as? Number)?.toFloat() ?: 0f).coerceIn(0f, 1f),
                    value = (args.getOrNull(1) as? Color3) ?: Color3.WHITE
                )
            }
        ))

        env.defineLocal("ColorSequence", mutableMapOf<String, Any?>(
            "new" to NativeFn { args ->
                val a = args.getOrNull(0)
                val b = args.getOrNull(1)
                when {
                    a is Color3 && b is Color3 -> ColorSequence(
                        listOf(ColorSequenceKeypoint(0f, a), ColorSequenceKeypoint(1f, b))
                    )
                    a is Color3 -> ColorSequence.single(a)
                    a is Map<*, *> -> {
                        val kps = a.entries.mapNotNull { it.value as? ColorSequenceKeypoint }.sortedBy { it.time }
                        if (kps.isNotEmpty()) ColorSequence(kps) else ColorSequence.single(Color3.WHITE)
                    }
                    else -> ColorSequence.single(Color3.WHITE)
                }
            }
        ))

        env.defineLocal("NumberSequenceKeypoint", mutableMapOf<String, Any?>(
            "new" to NativeFn { args ->
                NumberSequenceKeypoint(
                    time = ((args.getOrNull(0) as? Number)?.toFloat() ?: 0f).coerceIn(0f, 1f),
                    value = (args.getOrNull(1) as? Number)?.toFloat() ?: 0f,
                    envelope = (args.getOrNull(2) as? Number)?.toFloat() ?: 0f
                )
            }
        ))

        env.defineLocal("NumberSequence", mutableMapOf<String, Any?>(
            "new" to NativeFn { args ->
                val a = args.getOrNull(0)
                val b = args.getOrNull(1)
                when {
                    a is Number && b is Number -> NumberSequence(
                        listOf(
                            NumberSequenceKeypoint(0f, a.toFloat()),
                            NumberSequenceKeypoint(1f, b.toFloat())
                        )
                    )
                    a is Number -> NumberSequence(
                        listOf(
                            NumberSequenceKeypoint(0f, a.toFloat()),
                            NumberSequenceKeypoint(1f, a.toFloat())
                        )
                    )
                    a is Map<*, *> -> {
                        val kps = a.entries.mapNotNull { it.value as? NumberSequenceKeypoint }.sortedBy { it.time }
                        if (kps.isNotEmpty()) NumberSequence(kps) else NumberSequence(listOf(NumberSequenceKeypoint(0f, 0f), NumberSequenceKeypoint(1f, 0f)))
                    }
                    else -> NumberSequence(listOf(NumberSequenceKeypoint(0f, 0f), NumberSequenceKeypoint(1f, 0f)))
                }
            }
        ))

        env.defineLocal("NumberRange", mutableMapOf<String, Any?>(
            "new" to NativeFn { args ->
                val minV = (args.getOrNull(0) as? Number)?.toFloat() ?: 0f
                val maxV = (args.getOrNull(1) as? Number)?.toFloat() ?: minV
                NumberRange(minV, maxV)
            }
        ))

        env.defineLocal("Instance", mutableMapOf<String, Any?>(
            "new" to NativeFn { args ->
                val cls = args.getOrNull(0)?.toString() ?: "Part"
                val parent = args.getOrNull(1) as? RbxInstance
                val inst = RbxInstance("DYN_${System.nanoTime()}", cls, cls)
                when (cls) {
                    "IntValue", "NumberValue", "Int64Value" -> inst.valueData = 0.0
                    "StringValue" -> inst.valueData = ""
                    "BoolValue" -> inst.valueData = false
                    "Color3Value" -> inst.valueData = Color3.WHITE
                    "Vector3Value" -> inst.valueData = Vec3.ZERO
                    "CFrameValue" -> inst.valueData = CFrame.IDENTITY
                    "BrickColorValue" -> inst.valueData = RbxBrickColor.fromId(194)
                    "RayValue" -> inst.valueData = RbxRay()
                }
                inst.finalizeProperties()
                if (parent != null) {
                    attachInstanceToParent(inst, parent)
                }
                inst
            }
        ))

        env.defineLocal("Enum", buildEnumTable())
        return env
    }

    private fun attachInstanceToParent(inst: RbxInstance, parent: RbxInstance) {
        val oldParent = inst.parent
        if (oldParent != null && oldParent !== parent) {
            oldParent.children.remove(inst)
            dispatchSignalList(childRemovedListeners[oldParent.id], listOf(inst), oldParent.name)
            var oldAnc: RbxInstance? = oldParent
            while (oldAnc != null) {
                dispatchSignalList(descendantRemovingListeners[oldAnc.id], listOf(inst), oldAnc.name)
                oldAnc = oldAnc.parent
            }
        }
        parent.addChild(inst)
        val inWorkspace = parent === place.workspace || isDescendantOf(parent, place.workspace)
        fun registerSubtree(node: RbxInstance) {
            if (node.isBasePart && node !in place.allParts) {
                place.allParts.add(node)
                place.staticPhysicsRevision++
            }
            if (node.className in CONSTRAINT_CLASSES && node !in place.constraints) {
                place.constraints.add(node)
            }
            if ((node.className == "Beam" || node.className == "Trail") && node !in place.beamsAndTrails) {
                place.beamsAndTrails.add(node)
            }
            if (node.className == "Highlight" && node !in place.highlights) {
                place.highlights.add(node)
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
        if (inst.isGuiElement || isDescendantOf(inst, playerGuiFolder)) onGuiChanged()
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
    }

    private fun computeModelBoundingBox(model: RbxInstance): Pair<CFrame, Vec3> {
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

    private fun computeModelPivot(model: RbxInstance): CFrame {
        model.worldPivot?.let { return it }
        model.primaryPart?.let { return it.cframe * it.pivotOffset }
        return computeModelBoundingBox(model).first
    }

    private fun pivotInstanceTo(inst: RbxInstance, targetCf: CFrame) {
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

    private fun syncLightingFromChild(inst: RbxInstance) {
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

    private fun buildBit32Lib(): Map<String, Any?> = mutableMapOf(
        "band" to NativeFn { args -> LuauBit32.band(args) },
        "bor" to NativeFn { args -> LuauBit32.bor(args) },
        "bxor" to NativeFn { args -> LuauBit32.bxor(args) },
        "bnot" to NativeFn { args -> LuauBit32.bnot(args.firstOrNull()) },
        "btest" to NativeFn { args -> LuauBit32.btest(args) },
        "lshift" to NativeFn { args -> LuauBit32.lshift(args.getOrNull(0), args.getOrNull(1)) },
        "rshift" to NativeFn { args -> LuauBit32.rshift(args.getOrNull(0), args.getOrNull(1)) },
        "arshift" to NativeFn { args -> LuauBit32.arshift(args.getOrNull(0), args.getOrNull(1)) },
        "lrotate" to NativeFn { args -> LuauBit32.lrotate(args.getOrNull(0), args.getOrNull(1)) },
        "rrotate" to NativeFn { args -> LuauBit32.rrotate(args.getOrNull(0), args.getOrNull(1)) },
        "extract" to NativeFn { args -> LuauBit32.extract(args.getOrNull(0), args.getOrNull(1), args.getOrNull(2)) },
        "replace" to NativeFn { args -> LuauBit32.replace(args.getOrNull(0), args.getOrNull(1), args.getOrNull(2), args.getOrNull(3)) }
    )

    private fun buildUtf8Lib(): Map<String, Any?> = mutableMapOf(
        "len" to NativeFn { args ->
            LuauUtf8.len(
                args.getOrNull(0)?.toString() ?: "",
                (args.getOrNull(1) as? Number)?.toInt(),
                (args.getOrNull(2) as? Number)?.toInt()
            )
        },
        "char" to NativeFn { args -> LuauUtf8.charFromCodepoints(args) },
        "codepoint" to NativeFn { args ->
            val res = LuauUtf8.codepoint(
                args.getOrNull(0)?.toString() ?: "",
                (args.getOrNull(1) as? Number)?.toInt(),
                (args.getOrNull(2) as? Number)?.toInt()
            )
            if (res.size <= 1) res.firstOrNull() else MultiReturn(res)
        },
        "offset" to NativeFn { args ->
            LuauUtf8.offset(
                args.getOrNull(0)?.toString() ?: "",
                (args.getOrNull(1) as? Number)?.toInt() ?: 0,
                (args.getOrNull(2) as? Number)?.toInt()
            )
        },
        "codes" to NativeFn { args ->
            val s = args.firstOrNull()?.toString() ?: ""
            var bytePos = 0
            NativeFn {
                if (bytePos < s.length) {
                    val cp = s.codePointAt(bytePos)
                    val p = (bytePos + 1).toDouble()
                    bytePos += Character.charCount(cp)
                    MultiReturn(listOf(p, cp.toDouble()))
                } else emptyList<Any?>()
            }
        }
    )

    private fun buildCoroutineLib(): Map<String, Any?> = mutableMapOf(
        "create" to NativeFn { args -> CoroutineProxy(args.firstOrNull()) },
        "status" to NativeFn { args ->
            (args.firstOrNull() as? CoroutineProxy)?.status ?: "dead"
        },
        "running" to NativeFn { coroutineStack.lastOrNull() },
        "isyieldable" to NativeFn { coroutineStack.isNotEmpty() },
        "resume" to NativeFn { args ->
            val co = args.firstOrNull() as? CoroutineProxy
                ?: return@NativeFn MultiReturn(listOf(false, "bad argument #1 to 'resume' (thread expected)"))
            val resumeArgs = if (args.size > 1) args.drop(1) else emptyList()
            resumeLuaCoroutine(co, resumeArgs)
        },
        "yield" to NativeFn { args ->
            val active = coroutineStack.lastOrNull()
                ?: throw IllegalStateException("attempt to yield from outside a coroutine")
            coroutineStack.removeLast()
            active.status = "suspended"
            val callerC = active.callerCont
            active.callerCont = null
            val resumedArgs = suspendCancellableCoroutine<List<Any?>> { yCont ->
                active.yieldCont = yCont
                callerC?.resume(listOf(true) + args)
            }
            when (resumedArgs.size) {
                0 -> null
                1 -> resumedArgs[0]
                else -> MultiReturn(resumedArgs)
            }
        },
        "wrap" to NativeFn { args ->
            val co = CoroutineProxy(args.firstOrNull())
            NativeFn { callArgs ->
                val res = resumeLuaCoroutine(co, callArgs) as MultiReturn
                val ok = res.values.firstOrNull() == true
                if (!ok) {
                    throw IllegalStateException(res.values.getOrNull(1)?.toString() ?: "coroutine error")
                }
                val rest = res.values.drop(1)
                when (rest.size) {
                    0 -> null
                    1 -> rest[0]
                    else -> MultiReturn(rest)
                }
            }
        }
    )

    private suspend fun resumeLuaCoroutine(co: CoroutineProxy, resumeArgs: List<Any?>): Any? {
        if (co.status == "dead") {
            return MultiReturn(listOf(false, "cannot resume dead coroutine"))
        }
        if (co.status != "suspended") {
            return MultiReturn(listOf(false, "cannot resume non-suspended coroutine"))
        }
        val parentCo = coroutineStack.lastOrNull()
        if (parentCo != null) parentCo.status = "normal"

        val resultList = suspendCancellableCoroutine<List<Any?>> { callerC ->
            val pendingYield = co.yieldCont
            co.callerCont = callerC
            co.status = "running"
            coroutineStack.addLast(co)
            if (pendingYield != null) {
                co.yieldCont = null
                opsBudget = 0
                pendingYield.resume(resumeArgs)
            } else {
                co.job = scope.launch {
                    try {
                        opsBudget = 0
                        val ret = callCallable(co.fn, resumeArgs)
                        if (coroutineStack.lastOrNull() === co) coroutineStack.removeLast()
                        co.status = "dead"
                        val c = co.callerCont
                        co.callerCont = null
                        val outVals = when (ret) {
                            is MultiReturn -> ret.values
                            null -> emptyList()
                            else -> listOf(ret)
                        }
                        c?.resume(listOf(true) + outVals)
                    } catch (e: Exception) {
                        if (coroutineStack.lastOrNull() === co) coroutineStack.removeLast()
                        co.status = "dead"
                        val c = co.callerCont
                        co.callerCont = null
                        c?.resume(listOf(false, e.message ?: "coroutine error"))
                    }
                }
            }
        }
        if (parentCo != null) parentCo.status = "running"
        return MultiReturn(resultList)
    }

    private fun buildStringLib(): Map<String, Any?> = mutableMapOf(
        "len" to NativeFn { args -> (args.firstOrNull()?.toString() ?: "").length.toDouble() },
        "upper" to NativeFn { args -> (args.firstOrNull()?.toString() ?: "").uppercase() },
        "lower" to NativeFn { args -> (args.firstOrNull()?.toString() ?: "").lowercase() },
        "reverse" to NativeFn { args -> (args.firstOrNull()?.toString() ?: "").reversed() },
        "rep" to NativeFn { args ->
            val s = args.getOrNull(0)?.toString() ?: ""
            val n = ((args.getOrNull(1) as? Number)?.toInt() ?: 1).coerceIn(0, 500)
            s.repeat(n)
        },
        "sub" to NativeFn { args ->
            val s = args.getOrNull(0)?.toString() ?: ""
            val i = (args.getOrNull(1) as? Number)?.toInt() ?: 1
            val j = (args.getOrNull(2) as? Number)?.toInt() ?: s.length
            val start = (if (i < 0) s.length + i else i - 1).coerceIn(0, s.length)
            val end = (if (j < 0) s.length + j + 1 else j).coerceIn(start, s.length)
            s.substring(start, end)
        },
        "split" to NativeFn { args ->
            val s = args.getOrNull(0)?.toString() ?: ""
            val sep = args.getOrNull(1)?.toString() ?: ","
            val parts = if (sep.isEmpty()) s.map { it.toString() } else s.split(sep)
            val out = mutableMapOf<Any?, Any?>()
            parts.forEachIndexed { idx, p -> out[(idx + 1).toDouble()] = p }
            out
        },
        "byte" to NativeFn { args ->
            val s = args.getOrNull(0)?.toString() ?: ""
            val i = ((args.getOrNull(1) as? Number)?.toInt() ?: 1).coerceAtLeast(1)
            val j = ((args.getOrNull(2) as? Number)?.toInt() ?: i).coerceAtMost(s.length)
            if (s.isEmpty() || i > s.length || i > j) null
            else {
                val list = (i..j).map { s[it - 1].code.toDouble() }
                if (list.size == 1) list[0] else MultiReturn(list)
            }
        },
        "char" to NativeFn { args ->
            buildString {
                for (a in args) {
                    val code = (a as? Number)?.toInt() ?: 0
                    append(code.toChar())
                }
            }
        },
        "find" to NativeFn { args ->
            val s = args.getOrNull(0)?.toString() ?: ""
            val pat = args.getOrNull(1)?.toString() ?: ""
            val init = (args.getOrNull(2) as? Number)?.toInt() ?: 1
            val plain = args.getOrNull(3) as? Boolean ?: false
            val m = LuaPatternMatcher.find(s, pat, init, plain)
            if (m == null) null
            else MultiReturn(listOf(m.start1.toDouble(), m.end1.toDouble()) + m.captures)
        },
        "match" to NativeFn { args ->
            val s = args.getOrNull(0)?.toString() ?: ""
            val pat = args.getOrNull(1)?.toString() ?: ""
            val init = (args.getOrNull(2) as? Number)?.toInt() ?: 1
            val m = LuaPatternMatcher.find(s, pat, init, plain = false)
            if (m == null) null
            else if (m.captures.isEmpty()) m.matched
            else if (m.captures.size == 1) m.captures[0]
            else MultiReturn(m.captures)
        },
        "gmatch" to NativeFn { args ->
            val s = args.getOrNull(0)?.toString() ?: ""
            val pat = args.getOrNull(1)?.toString() ?: ""
            val matches = LuaPatternMatcher.findAll(s, pat)
            var idx = 0
            NativeFn {
                if (idx >= matches.size) emptyList<Any?>()
                else {
                    val m = matches[idx++]
                    val vals = m.captures.ifEmpty { listOf(m.matched) }
                    MultiReturn(vals)
                }
            }
        },
        "gsub" to NativeFn { args ->
            val s = args.getOrNull(0)?.toString() ?: ""
            val pat = args.getOrNull(1)?.toString() ?: ""
            val rep = args.getOrNull(2)
            val maxN = (args.getOrNull(3) as? Number)?.toInt() ?: Int.MAX_VALUE
            val (out, count) = LuaPatternMatcher.gsub(s, pat, rep, maxN) { fn, cArgs ->
                callCallable(fn, cArgs)
            }
            MultiReturn(listOf(out, count.toDouble()))
        },
        "format" to NativeFn { args ->
            val fmt = args.firstOrNull()?.toString() ?: ""
            val fArgs: Array<Any?> = args.drop(1).map<Any?, Any?> {
                when (it) {
                    is Double -> if (it % 1.0 == 0.0 && abs(it) < 1e12) it.toLong() else it
                    else -> it?.toString() ?: "nil"
                }
            }.toTypedArray()
            runCatching { String.format(fmt, *fArgs) }.getOrElse { fmt }
        }
    )

    private fun buildEnumTable(): Map<String, Any?> {
        val matMap = RbxMaterial.entries.associate { it.name to it }
        val shapeMap = PartShape.entries.associate { it.name to it }
        val rigMap = AvatarRigType.entries.associate { it.name to it }
        val easeStyle = EasingStyle.entries.associate { it.name to it }
        val easeDir = EasingDirection.entries.associate { it.name to it }
        val normalMap = NormalId.entries.associate { it.name to it }
        return mapOf(
            "Material" to matMap,
            "PartType" to shapeMap,
            "HumanoidRigType" to rigMap,
            "EasingStyle" to easeStyle,
            "EasingDirection" to easeDir,
            "NormalId" to normalMap,
            "HumanoidStateType" to mapOf(
                "Idle" to "Idle",
                "Running" to "Running",
                "Jumping" to "Jumping",
                "Freefall" to "Freefall",
                "Climbing" to "Climbing",
                "Seated" to "Seated",
                "PlatformStanding" to "PlatformStanding",
                "Ragdoll" to "Ragdoll",
                "FallingDown" to "FallingDown",
                "GettingUp" to "GettingUp",
                "Swimming" to "Swimming",
                "Dead" to "Dead"
            ),
            "AnimationPriority" to mapOf(
                "Core" to 0.0,
                "Idle" to 1.0,
                "Movement" to 2.0,
                "Action" to 3.0,
                "Action2" to 4.0,
                "Action3" to 5.0,
                "Action4" to 6.0
            ),
            "FillDirection" to mapOf("Horizontal" to 0.0, "Vertical" to 1.0),
            "HorizontalAlignment" to mapOf("Center" to 0.0, "Left" to 1.0, "Right" to 2.0),
            "VerticalAlignment" to mapOf("Center" to 0.0, "Top" to 1.0, "Bottom" to 2.0),
            "PathStatus" to mapOf("Success" to "Success", "NoPath" to "NoPath"),
            "PathWaypointAction" to mapOf("Walk" to "Walk", "Jump" to "Jump"),
            "ContextActionResult" to mapOf("Sink" to "Sink", "Pass" to "Pass"),
            "UserInputState" to mapOf("Begin" to "Begin", "Change" to "Change", "End" to "End"),
            "ActuatorType" to mapOf("None" to "None", "Motor" to "Motor", "Servo" to "Servo"),
            "RaycastFilterType" to mapOf("Exclude" to "Exclude", "Include" to "Include", "Blacklist" to "Exclude", "Whitelist" to "Include"),
            "KeyCode" to listOf(
                "A", "B", "C", "D", "E", "F", "G", "H", "I", "J", "K", "L", "M", "N",
                "O", "P", "Q", "R", "S", "T", "U", "V", "W", "X", "Y", "Z",
                "Zero", "One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight", "Nine",
                "Space", "LeftShift", "RightShift", "LeftControl", "RightControl", "LeftAlt",
                "Return", "Escape", "Tab", "Backspace", "Up", "Down", "Left", "Right",
                "F1", "F2", "F3", "F4", "F5", "F6", "Unknown"
            ).associateWith { name -> RbxEnumItem("KeyCode", name, name.hashCode() and 0x1FF) },
            "UserInputType" to mapOf(
                "MouseButton1" to RbxEnumItem("UserInputType", "MouseButton1", 0),
                "MouseButton2" to RbxEnumItem("UserInputType", "MouseButton2", 1),
                "Touch" to RbxEnumItem("UserInputType", "Touch", 7),
                "Keyboard" to RbxEnumItem("UserInputType", "Keyboard", 8)
            ),
            "PlaybackState" to mapOf("Begin" to "Begin", "Playing" to "Playing", "Paused" to "Paused", "Completed" to "Completed", "Cancelled" to "Cancelled"),
            "RunContext" to mapOf("Legacy" to 0.0, "Server" to 1.0, "Client" to 2.0, "Plugin" to 3.0),
            "Axis" to mapOf("X" to "X", "Y" to "Y", "Z" to "Z"),
            "TextXAlignment" to mapOf("Left" to 0.0, "Right" to 1.0, "Center" to 2.0),
            "TextYAlignment" to mapOf("Top" to 0.0, "Center" to 1.0, "Bottom" to 2.0),
            "AutomaticSize" to mapOf("None" to 0.0, "X" to 1.0, "Y" to 2.0, "XY" to 3.0),
            "SortOrder" to mapOf("Name" to 0.0, "Custom" to 1.0, "LayoutOrder" to 2.0),
            "ScaleType" to mapOf("Stretch" to 0.0, "Slice" to 1.0, "Tile" to 2.0, "Fit" to 3.0, "Crop" to 4.0),
            "Font" to mapOf(
                "Legacy" to "Legacy", "Arial" to "Arial", "ArialBold" to "ArialBold",
                "SourceSans" to "SourceSans", "SourceSansBold" to "SourceSansBold",
                "SourceSansSemibold" to "SourceSansSemibold", "Gotham" to "Gotham",
                "GothamBold" to "GothamBold", "Code" to "Code", "RobotoMono" to "RobotoMono"
            ),
            "MouseBehavior" to mapOf("Default" to "Default", "LockCenter" to "LockCenter", "LockCurrentPosition" to "LockCurrentPosition"),
            "ApplyStrokeMode" to mapOf("Contextual" to "Contextual", "Border" to "Border"),
            "AspectType" to mapOf("FitWithinMaxSize" to "FitWithinMaxSize", "ScaleWithParentSize" to "ScaleWithParentSize"),
            "DominantAxis" to mapOf("Width" to "Width", "Height" to "Height"),
            "UIFlexMode" to mapOf("None" to "None", "Grow" to "Grow", "Shrink" to "Shrink", "Fill" to "Fill", "Custom" to "Custom"),
            "HttpContentType" to mapOf(
                "ApplicationJson" to "application/json",
                "ApplicationXml" to "application/xml",
                "ApplicationUrlEncoded" to "application/x-www-form-urlencoded",
                "TextPlain" to "text/plain",
                "TextXml" to "text/xml"
            )
        )
    }

    private fun buildBufferLib(): Map<String, Any?> = mutableMapOf(
        "create" to NativeFn { args -> LuauBuffer.create((args.firstOrNull() as? Number)?.toInt() ?: 0) },
        "fromstring" to NativeFn { args -> LuauBuffer.fromString(args.firstOrNull()?.toString() ?: "") },
        "tostring" to NativeFn { args ->
            val b = args.firstOrNull() as? LuauBuffer ?: return@NativeFn ""
            String(b.data, Charsets.ISO_8859_1)
        },
        "len" to NativeFn { args -> ((args.firstOrNull() as? LuauBuffer)?.size ?: 0).toDouble() },
        "readi8" to NativeFn { args ->
            val b = args.getOrNull(0) as? LuauBuffer ?: return@NativeFn 0.0
            b.readI8((args.getOrNull(1) as? Number)?.toInt() ?: 0).toDouble()
        },
        "readu8" to NativeFn { args ->
            val b = args.getOrNull(0) as? LuauBuffer ?: return@NativeFn 0.0
            b.readU8((args.getOrNull(1) as? Number)?.toInt() ?: 0).toDouble()
        },
        "readi16" to NativeFn { args ->
            val b = args.getOrNull(0) as? LuauBuffer ?: return@NativeFn 0.0
            b.readI16((args.getOrNull(1) as? Number)?.toInt() ?: 0).toDouble()
        },
        "readu16" to NativeFn { args ->
            val b = args.getOrNull(0) as? LuauBuffer ?: return@NativeFn 0.0
            b.readU16((args.getOrNull(1) as? Number)?.toInt() ?: 0).toDouble()
        },
        "readi32" to NativeFn { args ->
            val b = args.getOrNull(0) as? LuauBuffer ?: return@NativeFn 0.0
            b.readI32((args.getOrNull(1) as? Number)?.toInt() ?: 0).toDouble()
        },
        "readu32" to NativeFn { args ->
            val b = args.getOrNull(0) as? LuauBuffer ?: return@NativeFn 0.0
            b.readU32((args.getOrNull(1) as? Number)?.toInt() ?: 0).toDouble()
        },
        "readf32" to NativeFn { args ->
            val b = args.getOrNull(0) as? LuauBuffer ?: return@NativeFn 0.0
            b.readF32((args.getOrNull(1) as? Number)?.toInt() ?: 0)
        },
        "readf64" to NativeFn { args ->
            val b = args.getOrNull(0) as? LuauBuffer ?: return@NativeFn 0.0
            b.readF64((args.getOrNull(1) as? Number)?.toInt() ?: 0)
        },
        "readstring" to NativeFn { args ->
            val b = args.getOrNull(0) as? LuauBuffer ?: return@NativeFn ""
            b.readString((args.getOrNull(1) as? Number)?.toInt() ?: 0, (args.getOrNull(2) as? Number)?.toInt() ?: 0)
        },
        "writei8" to NativeFn { args ->
            (args.getOrNull(0) as? LuauBuffer)?.writeI8(
                (args.getOrNull(1) as? Number)?.toInt() ?: 0,
                (args.getOrNull(2) as? Number)?.toInt() ?: 0
            )
            null
        },
        "writeu8" to NativeFn { args ->
            (args.getOrNull(0) as? LuauBuffer)?.writeU8(
                (args.getOrNull(1) as? Number)?.toInt() ?: 0,
                (args.getOrNull(2) as? Number)?.toInt() ?: 0
            )
            null
        },
        "writei16" to NativeFn { args ->
            (args.getOrNull(0) as? LuauBuffer)?.writeI16(
                (args.getOrNull(1) as? Number)?.toInt() ?: 0,
                (args.getOrNull(2) as? Number)?.toInt() ?: 0
            )
            null
        },
        "writeu16" to NativeFn { args ->
            (args.getOrNull(0) as? LuauBuffer)?.writeU16(
                (args.getOrNull(1) as? Number)?.toInt() ?: 0,
                (args.getOrNull(2) as? Number)?.toInt() ?: 0
            )
            null
        },
        "writei32" to NativeFn { args ->
            (args.getOrNull(0) as? LuauBuffer)?.writeI32(
                (args.getOrNull(1) as? Number)?.toInt() ?: 0,
                (args.getOrNull(2) as? Number)?.toInt() ?: 0
            )
            null
        },
        "writeu32" to NativeFn { args ->
            (args.getOrNull(0) as? LuauBuffer)?.writeU32(
                (args.getOrNull(1) as? Number)?.toInt() ?: 0,
                (args.getOrNull(2) as? Number)?.toLong() ?: 0L
            )
            null
        },
        "writef32" to NativeFn { args ->
            (args.getOrNull(0) as? LuauBuffer)?.writeF32(
                (args.getOrNull(1) as? Number)?.toInt() ?: 0,
                (args.getOrNull(2) as? Number)?.toFloat() ?: 0f
            )
            null
        },
        "writef64" to NativeFn { args ->
            (args.getOrNull(0) as? LuauBuffer)?.writeF64(
                (args.getOrNull(1) as? Number)?.toInt() ?: 0,
                (args.getOrNull(2) as? Number)?.toDouble() ?: 0.0
            )
            null
        },
        "writestring" to NativeFn { args ->
            val b = args.getOrNull(0) as? LuauBuffer ?: return@NativeFn null
            val off = (args.getOrNull(1) as? Number)?.toInt() ?: 0
            val str = args.getOrNull(2)?.toString() ?: ""
            val count = (args.getOrNull(3) as? Number)?.toInt()
            b.writeString(off, str, count)
            null
        },
        "fill" to NativeFn { args ->
            val b = args.getOrNull(0) as? LuauBuffer ?: return@NativeFn null
            val off = (args.getOrNull(1) as? Number)?.toInt() ?: 0
            val value = (args.getOrNull(2) as? Number)?.toInt() ?: 0
            val count = (args.getOrNull(3) as? Number)?.toInt() ?: (b.size - off)
            b.fill(off, count, value)
            null
        },
        "copy" to NativeFn { args ->
            val dst = args.getOrNull(0) as? LuauBuffer ?: return@NativeFn null
            val dstOff = (args.getOrNull(1) as? Number)?.toInt() ?: 0
            val src = args.getOrNull(2) as? LuauBuffer ?: return@NativeFn null
            val srcOff = (args.getOrNull(3) as? Number)?.toInt() ?: 0
            val count = (args.getOrNull(4) as? Number)?.toInt() ?: (src.size - srcOff)
            dst.copyTo(dstOff, src, srcOff, count)
            null
        },
        "readbits" to NativeFn { args ->
            val b = args.getOrNull(0) as? LuauBuffer ?: return@NativeFn 0.0
            b.readBits((args.getOrNull(1) as? Number)?.toInt() ?: 0, (args.getOrNull(2) as? Number)?.toInt() ?: 0).toDouble()
        },
        "writebits" to NativeFn { args ->
            (args.getOrNull(0) as? LuauBuffer)?.writeBits(
                (args.getOrNull(1) as? Number)?.toInt() ?: 0,
                (args.getOrNull(2) as? Number)?.toInt() ?: 0,
                (args.getOrNull(3) as? Number)?.toLong() ?: 0L
            )
            null
        }
    )

    private fun buildDebugLib(): Map<String, Any?> = mutableMapOf(
        "traceback" to NativeFn { args -> args.getOrNull(0)?.toString() ?: "stack traceback:" },
        "info" to NativeFn { MultiReturn(listOf("", 0.0, "", 0.0, false)) },
        "profilebegin" to NativeFn { null },
        "profileend" to NativeFn { null },
        "setmemorycategory" to NativeFn { null },
        "resetmemorycategory" to NativeFn { null }
    )

    private suspend fun callCallable(callable: Any?, args: List<Any?>): Any? {
        return when (callable) {
            is NativeFn -> callable.fn(args)
            is LuauBytecodeClosure -> LuauBytecodeVm.executeClosure(callable, args, vmHost)
            is ScriptFn -> {
                val fnEnv = Env(callable.closure)
                for (i in callable.params.indices) {
                    fnEnv.defineLocal(callable.params[i], args.getOrNull(i))
                }
                if (callable.hasVarargs) {
                    fnEnv.varargs = if (args.size > callable.params.size) args.drop(callable.params.size) else emptyList()
                }
                try {
                    evalBlock(callable.body, fnEnv)
                    null
                } catch (ret: ReturnException) {
                    ret.value
                }
            }
            is Map<*, *> -> {
                val callMeta = metatables[callable]?.get("__call")
                if (callMeta != null) callCallable(callMeta, listOf(callable) + args) else null
            }
            else -> null
        }
    }

    private fun buildSharedTableLib(): Map<String, Any?> = mutableMapOf(
        "new" to NativeFn { args ->
            val src = args.firstOrNull() as? Map<*, *> ?: emptyMap<Any?, Any?>()
            LuauSharedTable(src, isFrozen = false)
        },
        "clone" to NativeFn { args ->
            val st = args.firstOrNull() as? LuauSharedTable ?: return@NativeFn LuauSharedTable()
            st.clone(args.getOrNull(1) as? Boolean ?: false)
        },
        "cloneAndFreeze" to NativeFn { args ->
            val st = args.firstOrNull() as? LuauSharedTable ?: return@NativeFn LuauSharedTable(isFrozen = true)
            val snap = st.entriesSnapshot().toMap()
            LuauSharedTable(snap, isFrozen = true)
        },
        "clear" to NativeFn { args ->
            (args.firstOrNull() as? LuauSharedTable)?.clear()
            null
        },
        "increment" to NativeFn { args ->
            val st = args.getOrNull(0) as? LuauSharedTable ?: return@NativeFn 0.0
            val key = args.getOrNull(1)
            val delta = (args.getOrNull(2) as? Number)?.toDouble() ?: 1.0
            st.increment(key, delta)
        },
        "update" to NativeFn { args ->
            val st = args.getOrNull(0) as? LuauSharedTable ?: return@NativeFn null
            val key = args.getOrNull(1)
            val fn = args.getOrNull(2)
            val prev = st.get(key)
            val next = if (fn != null) callCallable(fn, listOf(prev)) else prev
            st.set(key, next)
            next
        },
        "size" to NativeFn { args ->
            (args.firstOrNull() as? LuauSharedTable)?.size()?.toDouble() ?: 0.0
        },
        "isFrozen" to NativeFn { args ->
            (args.firstOrNull() as? LuauSharedTable)?.isFrozen ?: false
        }
    )

    private fun buildVectorLib(): Map<String, Any?> = mutableMapOf(
        "zero" to Vec3.ZERO,
        "one" to Vec3.ONE,
        "create" to NativeFn { args ->
            LuauVectorMath.create(
                (args.getOrNull(0) as? Number)?.toFloat() ?: 0f,
                (args.getOrNull(1) as? Number)?.toFloat() ?: 0f,
                (args.getOrNull(2) as? Number)?.toFloat() ?: 0f
            )
        },
        "magnitude" to NativeFn { args ->
            LuauVectorMath.magnitude(args.firstOrNull() as? Vec3 ?: Vec3.ZERO)
        },
        "normalize" to NativeFn { args ->
            LuauVectorMath.normalize(args.firstOrNull() as? Vec3 ?: Vec3.ZERO)
        },
        "dot" to NativeFn { args ->
            LuauVectorMath.dot(
                args.getOrNull(0) as? Vec3 ?: Vec3.ZERO,
                args.getOrNull(1) as? Vec3 ?: Vec3.ZERO
            )
        },
        "cross" to NativeFn { args ->
            LuauVectorMath.cross(
                args.getOrNull(0) as? Vec3 ?: Vec3.ZERO,
                args.getOrNull(1) as? Vec3 ?: Vec3.ZERO
            )
        },
        "lerp" to NativeFn { args ->
            LuauVectorMath.lerp(
                args.getOrNull(0) as? Vec3 ?: Vec3.ZERO,
                args.getOrNull(1) as? Vec3 ?: Vec3.ZERO,
                (args.getOrNull(2) as? Number)?.toFloat() ?: 0f
            )
        },
        "floor" to NativeFn { args -> LuauVectorMath.floorVec(args.firstOrNull() as? Vec3 ?: Vec3.ZERO) },
        "ceil" to NativeFn { args -> LuauVectorMath.ceilVec(args.firstOrNull() as? Vec3 ?: Vec3.ZERO) },
        "abs" to NativeFn { args -> LuauVectorMath.absVec(args.firstOrNull() as? Vec3 ?: Vec3.ZERO) },
        "min" to NativeFn { args ->
            LuauVectorMath.minVec(
                args.getOrNull(0) as? Vec3 ?: Vec3.ZERO,
                args.getOrNull(1) as? Vec3 ?: Vec3.ZERO
            )
        },
        "max" to NativeFn { args ->
            LuauVectorMath.maxVec(
                args.getOrNull(0) as? Vec3 ?: Vec3.ZERO,
                args.getOrNull(1) as? Vec3 ?: Vec3.ZERO
            )
        },
        "clamp" to NativeFn { args ->
            LuauVectorMath.clampVec(
                args.getOrNull(0) as? Vec3 ?: Vec3.ZERO,
                args.getOrNull(1) as? Vec3 ?: Vec3.ZERO,
                args.getOrNull(2) as? Vec3 ?: Vec3.ONE
            )
        },
        "angle" to NativeFn { args ->
            LuauVectorMath.angle(
                args.getOrNull(0) as? Vec3 ?: Vec3.ZERO,
                args.getOrNull(1) as? Vec3 ?: Vec3.ZERO,
                args.getOrNull(2) as? Vec3
            )
        }
    )

    private suspend fun getProperty(obj: Any?, key: Any?): Any? {
        val k = key?.toString() ?: return null
        if (obj is LuauSharedTable) {
            return obj.get(key)
        }
        return when (obj) {
            is Map<*, *> -> {
                val direct = obj[key] ?: obj[k]
                if (direct != null) return direct
                val idxMeta = metatables[obj]?.get("__index") ?: return null
                when (idxMeta) {
                    is Map<*, *> -> idxMeta[key] ?: idxMeta[k]
                    else -> callCallable(idxMeta, listOf(obj, key))
                }
            }
            is String -> {
                val libFn = buildStringLib()[k] as? NativeFn ?: return null
                NativeFn { args -> libFn.fn(listOf(obj) + args) }
            }
            is Vec2 -> when (k) {
                "X", "x" -> obj.x.toDouble()
                "Y", "y" -> obj.y.toDouble()
                else -> null
            }
            is UDim -> when (k) {
                "Scale" -> obj.scale.toDouble()
                "Offset" -> obj.offset.toDouble()
                else -> null
            }
            is UDim2 -> when (k) {
                "X", "Width" -> UDim(obj.xScale, obj.xOffset)
                "Y", "Height" -> UDim(obj.yScale, obj.yOffset)
                "Lerp" -> NativeFn { args ->
                    val goal = args.getOrNull(0) as? UDim2 ?: obj
                    val alpha = (args.getOrNull(1) as? Number)?.toFloat() ?: 0f
                    obj.lerp(goal, alpha)
                }
                else -> null
            }
            is Vec3 -> when (k) {
                "X", "x" -> obj.x.toDouble()
                "Y", "y" -> obj.y.toDouble()
                "Z", "z" -> obj.z.toDouble()
                "Magnitude" -> obj.length().toDouble()
                "Unit" -> obj.normalized()
                "Abs" -> NativeFn { Vec3(abs(obj.x), abs(obj.y), abs(obj.z)) }
                "Ceil" -> NativeFn { Vec3(ceil(obj.x.toDouble()).toFloat(), ceil(obj.y.toDouble()).toFloat(), ceil(obj.z.toDouble()).toFloat()) }
                "Floor" -> NativeFn { Vec3(floor(obj.x.toDouble()).toFloat(), floor(obj.y.toDouble()).toFloat(), floor(obj.z.toDouble()).toFloat()) }
                "Sign" -> NativeFn { Vec3(sign(obj.x), sign(obj.y), sign(obj.z)) }
                "Min" -> NativeFn { args ->
                    val o = args.firstOrNull() as? Vec3 ?: obj
                    Vec3(min(obj.x, o.x), min(obj.y, o.y), min(obj.z, o.z))
                }
                "Max" -> NativeFn { args ->
                    val o = args.firstOrNull() as? Vec3 ?: obj
                    Vec3(max(obj.x, o.x), max(obj.y, o.y), max(obj.z, o.z))
                }
                "FuzzyEq" -> NativeFn { args ->
                    val o = args.getOrNull(0) as? Vec3 ?: return@NativeFn false
                    val eps = (args.getOrNull(1) as? Number)?.toFloat() ?: 1e-5f
                    abs(obj.x - o.x) <= eps && abs(obj.y - o.y) <= eps && abs(obj.z - o.z) <= eps
                }
                "Angle" -> NativeFn { args ->
                    val o = args.getOrNull(0) as? Vec3 ?: return@NativeFn 0.0
                    val axis = args.getOrNull(1) as? Vec3
                    val d = obj.length() * o.length()
                    if (d < 1e-6f) 0.0 else {
                        val cosT = (obj.dot(o) / d).coerceIn(-1f, 1f).toDouble()
                        val ang = acos(cosT)
                        if (axis != null && obj.cross(o).dot(axis) < 0f) -ang else ang
                    }
                }
                "Dot" -> NativeFn { args ->
                    val o = args.firstOrNull() as? Vec3 ?: Vec3.ZERO
                    obj.dot(o).toDouble()
                }
                "Cross" -> NativeFn { args ->
                    val o = args.firstOrNull() as? Vec3 ?: Vec3.ZERO
                    obj.cross(o)
                }
                "Lerp" -> NativeFn { args ->
                    val goal = args.getOrNull(0) as? Vec3 ?: obj
                    val alpha = (args.getOrNull(1) as? Number)?.toFloat() ?: 0f
                    LuauTweenHelper.lerpVec3(obj, goal, alpha)
                }
                else -> null
            }
            is CFrame -> when (k) {
                "Position", "p" -> obj.position
                "X" -> obj.position.x.toDouble()
                "Y" -> obj.position.y.toDouble()
                "Z" -> obj.position.z.toDouble()
                "Rotation" -> obj.copy(position = Vec3.ZERO)
                "LookVector" -> obj.lookVector
                "RightVector" -> obj.rightVector
                "UpVector" -> obj.upVector
                "XVector" -> obj.xVector
                "YVector" -> obj.yVector
                "ZVector" -> obj.zVector
                "GetComponents", "components" -> NativeFn {
                    MultiReturn(obj.getComponents().map { it.toDouble() })
                }
                "Orthonormalize" -> NativeFn { obj.orthonormalize() }
                "FuzzyEq" -> NativeFn { args ->
                    val o = args.getOrNull(0) as? CFrame ?: return@NativeFn false
                    val eps = (args.getOrNull(1) as? Number)?.toFloat() ?: 1e-5f
                    obj.getComponents().zip(o.getComponents()).all { (a, b) -> abs(a - b) <= eps }
                }
                "Inverse" -> NativeFn { obj.inverse() }
                "ToEulerAnglesXYZ" -> NativeFn {
                    val (rx, ry, rz) = obj.toEulerAnglesXYZ()
                    MultiReturn(listOf(rx.toDouble(), ry.toDouble(), rz.toDouble()))
                }
                "ToOrientation", "ToEulerAnglesYXZ" -> NativeFn {
                    val (rx, ry, rz) = obj.toOrientation()
                    MultiReturn(listOf(rx.toDouble(), ry.toDouble(), rz.toDouble()))
                }
                "ToWorldSpace" -> NativeFn { args -> obj * (args.firstOrNull() as? CFrame ?: CFrame.IDENTITY) }
                "ToObjectSpace" -> NativeFn { args -> obj.inverse() * (args.firstOrNull() as? CFrame ?: CFrame.IDENTITY) }
                "PointToWorldSpace" -> NativeFn { args -> obj.pointToWorldSpace(args.firstOrNull() as? Vec3 ?: Vec3.ZERO) }
                "PointToObjectSpace" -> NativeFn { args -> obj.pointToObjectSpace(args.firstOrNull() as? Vec3 ?: Vec3.ZERO) }
                "VectorToWorldSpace" -> NativeFn { args -> obj.vectorToWorldSpace(args.firstOrNull() as? Vec3 ?: Vec3.ZERO) }
                "VectorToObjectSpace" -> NativeFn { args -> obj.vectorToObjectSpace(args.firstOrNull() as? Vec3 ?: Vec3.ZERO) }
                "Lerp" -> NativeFn { args ->
                    val goal = args.getOrNull(0) as? CFrame ?: obj
                    val alpha = (args.getOrNull(1) as? Number)?.toFloat() ?: 0f
                    LuauTweenHelper.lerpCFrame(obj, goal, alpha)
                }
                else -> null
            }
            is Color3 -> when (k) {
                "R" -> obj.r.toDouble()
                "G" -> obj.g.toDouble()
                "B" -> obj.b.toDouble()
                "ToHSV" -> NativeFn {
                    val (h, s, v) = obj.toHSV()
                    MultiReturn(listOf(h.toDouble(), s.toDouble(), v.toDouble()))
                }
                "ToHex" -> NativeFn { obj.toHex() }
                "Lerp" -> NativeFn { args ->
                    val goal = args.getOrNull(0) as? Color3 ?: obj
                    val alpha = (args.getOrNull(1) as? Number)?.toFloat() ?: 0f
                    LuauTweenHelper.lerpColor3(obj, goal, alpha)
                }
                else -> null
            }
            is LuauRandom -> when (k) {
                "NextNumber" -> NativeFn { args ->
                    val minV = (args.getOrNull(0) as? Number)?.toDouble() ?: 0.0
                    val maxV = (args.getOrNull(1) as? Number)?.toDouble() ?: 1.0
                    obj.nextNumber(minV, maxV)
                }
                "NextInteger" -> NativeFn { args ->
                    val minV = (args.getOrNull(0) as? Number)?.toInt() ?: 1
                    val maxV = (args.getOrNull(1) as? Number)?.toInt() ?: minV
                    obj.nextInteger(minV, maxV).toDouble()
                }
                "NextUnitVector" -> NativeFn { obj.nextUnitVector() }
                "Shuffle" -> NativeFn { args ->
                    @Suppress("UNCHECKED_CAST")
                    val tbl = args.firstOrNull() as? MutableMap<Any?, Any?>
                    if (tbl != null) obj.shuffle(tbl)
                    null
                }
                "Clone" -> NativeFn { obj.clone() }
                else -> null
            }
            is RbxBrickColor -> when (k) {
                "Name" -> obj.name
                "Number" -> obj.id.toDouble()
                "Color" -> obj.color
                "r" -> obj.color.r.toDouble()
                "g" -> obj.color.g.toDouble()
                "b" -> obj.color.b.toDouble()
                else -> null
            }
            is RbxRay -> when (k) {
                "Origin" -> obj.origin
                "Direction" -> obj.direction
                "Unit" -> obj.unit
                "ClosestPoint" -> NativeFn { args -> obj.closestPoint(args.firstOrNull() as? Vec3 ?: Vec3.ZERO) }
                "Distance" -> NativeFn { args -> obj.distance(args.firstOrNull() as? Vec3 ?: Vec3.ZERO).toDouble() }
                else -> null
            }
            is RbxRect -> when (k) {
                "Min" -> obj.min
                "Max" -> obj.max
                "Width" -> obj.width.toDouble()
                "Height" -> obj.height.toDouble()
                else -> null
            }
            is ColorSequenceKeypoint -> when (k) {
                "Time" -> obj.time.toDouble()
                "Value" -> obj.value
                else -> null
            }
            is ColorSequence -> when (k) {
                "Keypoints" -> {
                    val tbl = mutableMapOf<Any?, Any?>()
                    obj.keypoints.forEachIndexed { idx, kp -> tbl[(idx + 1).toDouble()] = kp }
                    tbl
                }
                else -> null
            }
            is NumberSequenceKeypoint -> when (k) {
                "Time" -> obj.time.toDouble()
                "Value" -> obj.value.toDouble()
                "Envelope" -> obj.envelope.toDouble()
                else -> null
            }
            is NumberSequence -> when (k) {
                "Keypoints" -> {
                    val tbl = mutableMapOf<Any?, Any?>()
                    obj.keypoints.forEachIndexed { idx, kp -> tbl[(idx + 1).toDouble()] = kp }
                    tbl
                }
                else -> null
            }
            is NumberRange -> when (k) {
                "Min" -> obj.min.toDouble()
                "Max" -> obj.max.toDouble()
                else -> null
            }
            is RaycastParamsProxy -> when (k) {
                "FilterDescendantsInstances" -> {
                    val t = mutableMapOf<Any?, Any?>()
                    obj.filterList.forEachIndexed { idx, inst -> t[(idx + 1).toDouble()] = inst }
                    t
                }
                "FilterType" -> if (obj.isInclude) "Include" else "Exclude"
                "CollisionGroup" -> obj.collisionGroup
                "AddToFilter" -> NativeFn { args ->
                    when (val item = args.firstOrNull()) {
                        is RbxInstance -> obj.filterList.add(item)
                        is Map<*, *> -> item.values.forEach { if (it is RbxInstance) obj.filterList.add(it) }
                    }
                    null
                }
                else -> null
            }
            is OverlapParamsProxy -> when (k) {
                "FilterDescendantsInstances" -> {
                    val t = mutableMapOf<Any?, Any?>()
                    obj.filterList.forEachIndexed { idx, inst -> t[(idx + 1).toDouble()] = inst }
                    t
                }
                "FilterType" -> if (obj.isInclude) "Include" else "Exclude"
                "MaxParts" -> obj.maxParts.toDouble()
                "CollisionGroup" -> obj.collisionGroup
                "AddToFilter" -> NativeFn { args ->
                    when (val item = args.firstOrNull()) {
                        is RbxInstance -> obj.filterList.add(item)
                        is Map<*, *> -> item.values.forEach { if (it is RbxInstance) obj.filterList.add(it) }
                    }
                    null
                }
                else -> null
            }
            is RaycastResult -> when (k) {
                "Instance" -> obj.instance
                "Position" -> obj.position
                "Normal" -> obj.normal
                "Distance" -> obj.distance.toDouble()
                "Material" -> obj.material
                else -> null
            }
            is HttpServiceProxy -> when (k) {
                "HttpEnabled" -> httpEnabled
                "GenerateGUID" -> NativeFn { args -> LuauHttpService.generateGuid(args.firstOrNull() as? Boolean ?: true) }
                "JSONEncode" -> NativeFn { args -> LuauHttpService.jsonEncode(args.firstOrNull()) }
                "JSONDecode" -> NativeFn { args -> LuauHttpService.jsonDecode(args.firstOrNull()?.toString() ?: "null") }
                "UrlEncode" -> NativeFn { args -> LuauHttpService.urlEncode(args.firstOrNull()?.toString() ?: "") }
                "GetAsync" -> NativeFn { args ->
                    val url = args.getOrNull(0)?.toString() ?: throw IllegalArgumentException("Missing URL")
                    val headers = args.getOrNull(2) as? Map<*, *>
                    performHttpAsync("GET", url, null, null, headers).second
                }
                "PostAsync" -> NativeFn { args ->
                    val url = args.getOrNull(0)?.toString() ?: throw IllegalArgumentException("Missing URL")
                    val data = args.getOrNull(1)?.toString() ?: ""
                    val contentType = args.getOrNull(2)?.toString() ?: "application/json"
                    val headers = args.getOrNull(4) as? Map<*, *>
                    performHttpAsync("POST", url, data, contentType, headers).second
                }
                "RequestAsync" -> NativeFn { args ->
                    val reqTbl = args.firstOrNull() as? Map<*, *> ?: throw IllegalArgumentException("Request table expected")
                    val url = reqTbl["Url"]?.toString() ?: throw IllegalArgumentException("Missing Url")
                    val method = reqTbl["Method"]?.toString()?.uppercase() ?: "GET"
                    val body = reqTbl["Body"]?.toString()
                    val headers = reqTbl["Headers"] as? Map<*, *>
                    val ct = headers?.entries?.firstOrNull { it.key?.toString().equals("Content-Type", ignoreCase = true) }?.value?.toString()
                    val (respTbl, _) = performHttpAsync(method, url, body, ct, headers)
                    respTbl
                }
                else -> null
            }
            is ContentProviderProxy -> when (k) {
                "PreloadAsync" -> NativeFn { null }
                "RequestQueueSize" -> 0.0
                else -> null
            }
            is GuiServiceProxy -> when (k) {
                "MenuIsOpen" -> false
                "TopbarInset" -> RbxRect(Vec2.ZERO, Vec2(0f, 36f))
                "MenuOpened" -> SignalProxy(guiMenuOpenedListeners)
                "MenuClosed" -> SignalProxy(guiMenuClosedListeners)
                "GetGuiInset" -> NativeFn { MultiReturn(listOf(Vec2(0f, 36f), Vec2.ZERO)) }
                "IsTenFootInterface" -> NativeFn { false }
                else -> null
            }
            is TextServiceProxy -> when (k) {
                "GetTextSize" -> NativeFn { args ->
                    val txt = args.getOrNull(0)?.toString() ?: ""
                    val sz = (args.getOrNull(1) as? Number)?.toFloat() ?: 16f
                    val frameW = (args.getOrNull(3) as? Vec2)?.x ?: 10000f
                    val rawW = txt.length * sz * 0.52f
                    val lines = if (frameW > 1f && rawW > frameW) kotlin.math.ceil((rawW / frameW).toDouble()).toFloat() else 1f
                    Vec2(min(rawW, frameW), lines * sz * 1.25f)
                }
                "FilterStringAsync" -> NativeFn { args ->
                    val raw = args.getOrNull(0)?.toString() ?: ""
                    mutableMapOf<Any?, Any?>(
                        "GetNonChatStringForBroadcastAsync" to NativeFn { raw },
                        "GetNonChatStringForUserAsync" to NativeFn { raw },
                        "GetChatForUserAsync" to NativeFn { raw }
                    )
                }
                else -> null
            }
            is TextChatServiceProxy -> when (k) {
                "ChatVersion" -> "TextChatService"
                "MessageReceived" -> SignalProxy(textChatMessageReceivedListeners)
                "DisplayBubble" -> NativeFn { args ->
                    val adornee = args.getOrNull(0) as? RbxInstance
                    val msg = args.getOrNull(1)?.toString() ?: ""
                    if (adornee != null && msg.isNotBlank()) {
                        val b = RbxInstance("BUBBLE_${System.nanoTime()}", "BillboardGui", "ChatBubble").apply {
                            this.adornee = adornee
                            this.studsOffset = Vec3(0f, 2.5f, 0f)
                            this.guiSize = UDim2(0f, 180, 0f, 38)
                        }
                        val lbl = RbxInstance("BUBBLE_LBL_${System.nanoTime()}", "TextLabel", "BubbleLabel").apply {
                            labelText = msg
                            textSize = 13f
                            backgroundColor = Color3.WHITE
                            textColor = Color3.fromRgb(25, 28, 34)
                            guiSize = UDim2(1f, 0, 1f, 0)
                        }
                        b.addChild(lbl)
                        attachInstanceToParent(b, playerGuiFolder)
                        synchronized(debrisQueue) { debrisQueue.add(DebrisEntry(simTime + 4.5, b)) }
                        onChatPosted(adornee.name, msg)
                    }
                    null
                }
                "FindFirstChild", "WaitForChild" -> NativeFn { args ->
                    val childName = args.firstOrNull()?.toString() ?: ""
                    place.root.findFirstChild("TextChatService")?.findFirstChild(childName)
                        ?: if (childName == "TextChannels") {
                            RbxInstance("TEXT_CHANNELS_1", "Folder", "TextChannels").also { f ->
                                f.addChild(RbxInstance("TC_GENERAL", "TextChannel", "RBXGeneral"))
                            }
                        } else null
                }
                else -> place.root.findFirstChild("TextChatService")?.findFirstChild(k)
            }
            is SharedTableRegistryProxy -> when (k) {
                "GetSharedTable" -> NativeFn { args ->
                    LuauSharedTableRegistry.getOrCreate(args.firstOrNull()?.toString() ?: "Default")
                }
                "SetSharedTable" -> NativeFn { args ->
                    val n = args.getOrNull(0)?.toString() ?: "Default"
                    val st = args.getOrNull(1) as? LuauSharedTable
                    LuauSharedTableRegistry.set(n, st)
                    null
                }
                else -> null
            }
            is ScriptContextProxy -> when (k) {
                "Error" -> SignalProxy(scriptContextErrorListeners)
                "ScriptsDisabled" -> false
                else -> null
            }
            is ChatServiceProxy -> when (k) {
                "Chat" -> NativeFn { args ->
                    val partOrHead = args.getOrNull(0) as? RbxInstance
                    val msg = args.getOrNull(1)?.toString() ?: ""
                    if (msg.isNotBlank()) {
                        multiplayerManager?.broadcastChat(localPlayerInstance.name, msg)
                        onChatPosted(partOrHead?.name ?: localPlayerInstance.name, msg)
                    }
                    null
                }
                "FilterStringAsync" -> NativeFn { args -> args.getOrNull(0)?.toString() ?: "" }
                "FilterStringForBroadcast" -> NativeFn { args -> args.getOrNull(0)?.toString() ?: "" }
                else -> place.root.findFirstChild("Chat")?.findFirstChild(k)
            }
            is TeleportServiceProxy -> when (k) {
                "Teleport", "TeleportAsync", "TeleportToPlaceInstance", "TeleportToPrivateServer" -> NativeFn { args ->
                    val targetId = (args.getOrNull(0) as? Number)?.toLong() ?: 0L
                    onConsoleLog(ConsoleEntry.Level.INFO, "TeleportService", "Teleport requested to place $targetId")
                    null
                }
                "GetLocalPlayerTeleportData" -> NativeFn { null }
                else -> null
            }
            is BadgeServiceProxy -> when (k) {
                "AwardBadge" -> NativeFn { true }
                "UserHasBadgeAsync" -> NativeFn { true }
                "GetBadgeInfoAsync" -> NativeFn { args ->
                    val badgeId = (args.firstOrNull() as? Number)?.toLong() ?: 0L
                    RobloxWebApiHelper.fetchBadgeInfo(assetManager, badgeId)
                }
                else -> null
            }
            is PolicyServiceProxy -> when (k) {
                "GetPolicyInfoForPlayerAsync" -> NativeFn {
                    mutableMapOf<Any?, Any?>(
                        "AreAdsAllowed" to false,
                        "IsPaidItemTradingAllowed" to true,
                        "IsSubjectToChinaPolicies" to false,
                        "AllowedExternalLinkReferences" to mutableMapOf<Any?, Any?>()
                    )
                }
                else -> null
            }
            is LocalizationServiceProxy -> when (k) {
                "RobloxLocaleId", "SystemLocaleId" -> "en-us"
                "GetTranslatorForPlayerAsync", "GetTranslatorForPlayer" -> NativeFn {
                    mutableMapOf<Any?, Any?>(
                        "LocaleId" to "en-us",
                        "FormatByKey" to NativeFn { args -> args.getOrNull(0)?.toString() ?: "" }
                    )
                }
                else -> null
            }
            is ProximityPromptServiceProxy -> when (k) {
                "Enabled" -> true
                "PromptTriggered" -> SignalProxy(proximityPromptTriggeredGlobalListeners)
                else -> null
            }
            is PhysicsServiceProxy -> when (k) {
                "RegisterCollisionGroup", "CreateCollisionGroup" -> NativeFn { args ->
                    val name = args.firstOrNull()?.toString() ?: ""
                    if (name.isNotBlank()) place.registerCollisionGroup(name)
                    null
                }
                "UnregisterCollisionGroup", "RemoveCollisionGroup" -> NativeFn { args ->
                    val name = args.firstOrNull()?.toString() ?: ""
                    if (name.isNotBlank()) place.unregisterCollisionGroup(name)
                    null
                }
                "RenameCollisionGroup" -> NativeFn { args ->
                    val oldName = args.getOrNull(0)?.toString() ?: ""
                    val newName = args.getOrNull(1)?.toString() ?: ""
                    if (oldName.isNotBlank() && newName.isNotBlank() && oldName != "Default") {
                        place.registerCollisionGroup(newName)
                        for (part in place.allParts) {
                            if (part.collisionGroup == oldName) part.collisionGroup = newName
                        }
                        place.unregisterCollisionGroup(oldName)
                    }
                    null
                }
                "CollisionGroupSetCollidable" -> NativeFn { args ->
                    val g1 = args.getOrNull(0)?.toString() ?: "Default"
                    val g2 = args.getOrNull(1)?.toString() ?: "Default"
                    val collidable = args.getOrNull(2) as? Boolean ?: true
                    place.setCollisionGroupsCollidable(g1, g2, collidable)
                    null
                }
                "CollisionGroupsAreCollidable" -> NativeFn { args ->
                    val g1 = args.getOrNull(0)?.toString() ?: "Default"
                    val g2 = args.getOrNull(1)?.toString() ?: "Default"
                    place.areCollisionGroupsCollidable(g1, g2)
                }
                "IsCollisionGroupRegistered" -> NativeFn { args ->
                    val name = args.firstOrNull()?.toString() ?: ""
                    place.isCollisionGroupRegistered(name)
                }
                "GetRegisteredCollisionGroups" -> NativeFn {
                    val tbl = mutableMapOf<Any?, Any?>()
                    place.getRegisteredCollisionGroups().forEachIndexed { idx, gName ->
                        tbl[(idx + 1).toDouble()] = mutableMapOf<Any?, Any?>("name" to gName)
                    }
                    tbl
                }
                "SetPartCollisionGroup" -> NativeFn { args ->
                    val part = args.getOrNull(0) as? RbxInstance
                    val gName = args.getOrNull(1)?.toString() ?: "Default"
                    if (part != null) {
                        place.registerCollisionGroup(gName)
                        part.collisionGroup = gName
                    }
                    null
                }
                else -> null
            }
            is HapticServiceProxy -> when (k) {
                "IsVibrationSupported", "IsMotorSupported" -> NativeFn { false }
                "SetMotor" -> NativeFn { null }
                else -> null
            }
            is GroupServiceProxy -> when (k) {
                "GetGroupsAsync" -> NativeFn { mutableMapOf<Any?, Any?>() }
                "GetGroupInfoAsync" -> NativeFn { args ->
                    val groupId = (args.firstOrNull() as? Number)?.toLong() ?: 0L
                    RobloxWebApiHelper.fetchGroupInfo(assetManager, groupId)
                }
                else -> null
            }
            is CollectionServiceProxy -> when (k) {
                "AddTag" -> NativeFn { args ->
                    val inst = args.getOrNull(0) as? RbxInstance
                    val tag = args.getOrNull(1)?.toString()
                    if (inst != null && !tag.isNullOrEmpty() && inst.partTags.add(tag)) {
                        dispatchSignalList(collectionAddedListeners[tag], listOf(inst), "CollectionService")
                    }
                    null
                }
                "RemoveTag" -> NativeFn { args ->
                    val inst = args.getOrNull(0) as? RbxInstance
                    val tag = args.getOrNull(1)?.toString()
                    if (inst != null && !tag.isNullOrEmpty() && inst.partTags.remove(tag)) {
                        dispatchSignalList(collectionRemovedListeners[tag], listOf(inst), "CollectionService")
                    }
                    null
                }
                "HasTag" -> NativeFn { args ->
                    val inst = args.getOrNull(0) as? RbxInstance
                    val tag = args.getOrNull(1)?.toString() ?: ""
                    inst?.partTags?.contains(tag) == true
                }
                "GetTags" -> NativeFn { args ->
                    val inst = args.getOrNull(0) as? RbxInstance
                    val tbl = mutableMapOf<Any?, Any?>()
                    inst?.partTags?.forEachIndexed { idx, t -> tbl[(idx + 1).toDouble()] = t }
                    tbl
                }
                "GetTagged" -> NativeFn { args ->
                    val tag = args.firstOrNull()?.toString() ?: ""
                    val tbl = mutableMapOf<Any?, Any?>()
                    var outIdx = 1
                    val seen = HashSet<String>()
                    fun scan(root: RbxInstance) {
                        for (d in root.getDescendants()) {
                            if (tag in d.partTags && seen.add(d.id)) {
                                tbl[outIdx.toDouble()] = d
                                outIdx++
                            }
                        }
                    }
                    scan(place.root)
                    scan(localPlayerInstance)
                    tbl
                }
                "GetInstanceAddedSignal" -> NativeFn { args ->
                    val tag = args.firstOrNull()?.toString() ?: ""
                    SignalProxy(collectionAddedListeners.getOrPut(tag) { mutableListOf() })
                }
                "GetInstanceRemovedSignal" -> NativeFn { args ->
                    val tag = args.firstOrNull()?.toString() ?: ""
                    SignalProxy(collectionRemovedListeners.getOrPut(tag) { mutableListOf() })
                }
                else -> null
            }
            is DebrisServiceProxy -> when (k) {
                "AddItem" -> NativeFn { args ->
                    val item = args.getOrNull(0) as? RbxInstance
                    val lifetime = (args.getOrNull(1) as? Number)?.toDouble() ?: 10.0
                    if (item != null) {
                        if (lifetime <= 0.0) {
                            destroyRbxInstance(item)
                        } else {
                            synchronized(debrisQueue) { debrisQueue.add(DebrisEntry(simTime + lifetime, item)) }
                        }
                    }
                    null
                }
                else -> null
            }
            is ContextActionServiceProxy -> when (k) {
                "BindAction", "BindActionAtPriority" -> NativeFn { args ->
                    val actionName = args.getOrNull(0)?.toString() ?: return@NativeFn null
                    val fn = args.getOrNull(1) ?: return@NativeFn null
                    val createTouch = args.getOrNull(2) as? Boolean ?: false
                    boundContextActions[actionName] = BoundContextAction(
                        name = actionName,
                        title = actionName,
                        createTouchButton = createTouch,
                        callback = { callArgs -> callCallable(fn, callArgs) }
                    )
                    onContextActionsChanged()
                    null
                }
                "UnbindAction" -> NativeFn { args ->
                    val actionName = args.firstOrNull()?.toString()
                    if (actionName != null && boundContextActions.remove(actionName) != null) {
                        onContextActionsChanged()
                    }
                    null
                }
                "SetTitle" -> NativeFn { args ->
                    val actionName = args.getOrNull(0)?.toString()
                    val title = args.getOrNull(1)?.toString()
                    val existing = actionName?.let { boundContextActions[it] }
                    if (existing != null && title != null) {
                        existing.title = title
                        onContextActionsChanged()
                    }
                    null
                }
                "SetPosition" -> NativeFn { args ->
                    val actionName = args.getOrNull(0)?.toString()
                    val pos = args.getOrNull(1) as? UDim2
                    val existing = actionName?.let { boundContextActions[it] }
                    if (existing != null && pos != null) {
                        existing.position = pos
                        onContextActionsChanged()
                    }
                    null
                }
                else -> null
            }
            is PathfindingServiceProxy -> when (k) {
                "CreatePath" -> NativeFn { args ->
                    val params = args.firstOrNull() as? Map<*, *>
                    val radius = (params?.get("AgentRadius") as? Number)?.toFloat() ?: 2.0f
                    val canJump = params?.get("AgentCanJump") as? Boolean ?: true
                    PathProxy(agentRadius = radius, canJump = canJump)
                }
                else -> null
            }
            is PathProxy -> when (k) {
                "Status" -> obj.status
                "ComputeAsync" -> NativeFn { args ->
                    val start = args.getOrNull(0) as? Vec3 ?: Vec3.ZERO
                    val finish = args.getOrNull(1) as? Vec3 ?: Vec3.ZERO
                    val res = LuauPathfinder.computePath(place, start, finish, obj.agentRadius, obj.canJump)
                    obj.status = res.status
                    obj.waypoints = res.waypoints
                    null
                }
                "GetWaypoints" -> NativeFn {
                    val tbl = mutableMapOf<Any?, Any?>()
                    obj.waypoints.forEachIndexed { idx, wp ->
                        tbl[(idx + 1).toDouble()] = mutableMapOf<Any?, Any?>(
                            "Position" to wp.position,
                            "Action" to wp.action
                        )
                    }
                    tbl
                }
                "Blocked" -> SignalProxy(mutableListOf())
                else -> null
            }
            is DataStoreServiceProxy -> when (k) {
                "GetDataStore" -> NativeFn { args ->
                    DataStoreProxy(args.firstOrNull()?.toString() ?: "GlobalStore", isOrdered = false)
                }
                "GetOrderedDataStore" -> NativeFn { args ->
                    DataStoreProxy(args.firstOrNull()?.toString() ?: "OrderedStore", isOrdered = true)
                }
                else -> null
            }
            is DataStoreProxy -> when (k) {
                "GetAsync" -> NativeFn { args ->
                    val key = args.firstOrNull()?.toString() ?: return@NativeFn null
                    dataStoreManager.getAsync(obj.storeName, key)
                }
                "SetAsync" -> NativeFn { args ->
                    val key = args.getOrNull(0)?.toString() ?: return@NativeFn null
                    val v = args.getOrNull(1)
                    dataStoreManager.setAsync(obj.storeName, key, v)
                    null
                }
                "IncrementAsync" -> NativeFn { args ->
                    val key = args.getOrNull(0)?.toString() ?: return@NativeFn 0.0
                    val delta = (args.getOrNull(1) as? Number)?.toDouble() ?: 1.0
                    dataStoreManager.incrementAsync(obj.storeName, key, delta)
                }
                "RemoveAsync" -> NativeFn { args ->
                    val key = args.firstOrNull()?.toString() ?: return@NativeFn null
                    dataStoreManager.removeAsync(obj.storeName, key)
                }
                "UpdateAsync" -> NativeFn { args ->
                    val key = args.getOrNull(0)?.toString() ?: return@NativeFn null
                    val fn = args.getOrNull(1)
                    val cur = dataStoreManager.getAsync(obj.storeName, key)
                    val updated = if (fn != null) callCallable(fn, listOf(cur)) else cur
                    dataStoreManager.setAsync(obj.storeName, key, updated)
                    updated
                }
                "GetSortedAsync" -> NativeFn { args ->
                    val ascending = args.getOrNull(0) as? Boolean ?: false
                    val pageSize = (args.getOrNull(1) as? Number)?.toInt() ?: 50
                    val minVal = (args.getOrNull(2) as? Number)?.toDouble()
                    val maxVal = (args.getOrNull(3) as? Number)?.toDouble()
                    OrderedPagesProxy(dataStoreManager.getSortedAsync(obj.storeName, ascending, pageSize, minVal, maxVal))
                }
                else -> null
            }
            is OrderedPagesProxy -> when (k) {
                "IsFinished" -> obj.isFinished
                "GetCurrentPage" -> NativeFn { obj.currentPage() }
                "AdvanceToNextPageAsync" -> NativeFn {
                    obj.advance()
                    null
                }
                else -> null
            }
            is MarketplaceServiceProxy -> when (k) {
                "GetProductInfo" -> NativeFn { args ->
                    val assetId = (args.getOrNull(0) as? Number)?.toLong() ?: 0L
                    RobloxWebApiHelper.fetchProductInfo(assetManager, assetId)
                }
                "PromptGamePassPurchase" -> NativeFn { args ->
                    val passId = (args.getOrNull(1) as? Number)?.toLong() ?: 0L
                    ownedGamePasses.add(passId)
                    dispatchSignalList(
                        promptGamePassFinishedListeners,
                        listOf(localPlayerInstance, passId.toDouble(), true),
                        "MarketplaceService"
                    )
                    null
                }
                "UserOwnsGamePassAsync" -> NativeFn { args ->
                    val passId = (args.getOrNull(1) as? Number)?.toLong() ?: 0L
                    passId in ownedGamePasses
                }
                "PromptProductPurchase" -> NativeFn { args ->
                    val productId = (args.getOrNull(1) as? Number)?.toLong() ?: 0L
                    val receipt = mutableMapOf<Any?, Any?>(
                        "PlayerId" to 1.0,
                        "ProductId" to productId.toDouble(),
                        "PurchaseId" to LuauHttpService.generateGuid(false)
                    )
                    processReceiptHandler?.invoke(listOf(receipt))
                    dispatchSignalList(
                        promptProductFinishedListeners,
                        listOf(1.0, productId.toDouble(), true),
                        "MarketplaceService"
                    )
                    null
                }
                "PromptGamePassPurchaseFinished" -> SignalProxy(promptGamePassFinishedListeners)
                "PromptProductPurchaseFinished" -> SignalProxy(promptProductFinishedListeners)
                else -> null
            }
            is MouseProxy -> when (k) {
                "Hit" -> CFrame(physics.avatarPos + Vec3(0f, 1.5f, -10f))
                "Origin" -> currentCameraProxy.effectiveCFrame()
                "Button1Down", "Button1Up", "Move" -> SignalProxy(mutableListOf())
                else -> null
            }
            is CameraProxy -> when (k) {
                "CFrame" -> obj.effectiveCFrame()
                "FieldOfView" -> obj.fieldOfView.toDouble()
                "ViewportSize" -> Vec2(obj.viewportWidth, obj.viewportHeight)
                "WorldToViewportPoint", "WorldToScreenPoint" -> NativeFn { args ->
                    val pt = args.firstOrNull() as? Vec3 ?: Vec3.ZERO
                    val cf = obj.effectiveCFrame()
                    val local = cf.pointToObjectSpace(pt)
                    val depth = -local.z
                    val tanHalfFov = kotlin.math.tan(Math.toRadians(obj.fieldOfView * 0.5)).toFloat().coerceAtLeast(0.01f)
                    val aspect = (obj.viewportWidth / obj.viewportHeight.coerceAtLeast(1f)).coerceAtLeast(0.1f)
                    val ndcX = if (depth > 0.01f) local.x / (depth * tanHalfFov * aspect) else 0f
                    val ndcY = if (depth > 0.01f) local.y / (depth * tanHalfFov) else 0f
                    val sx = (ndcX * 0.5f + 0.5f) * obj.viewportWidth
                    val sy = (0.5f - ndcY * 0.5f) * obj.viewportHeight
                    val onScreen = depth > 0.1f && sx in 0f..obj.viewportWidth && sy in 0f..obj.viewportHeight
                    MultiReturn(listOf(Vec3(sx, sy, depth), onScreen))
                }
                else -> null
            }
            is DateTimeProxy -> when (k) {
                "UnixTimestamp" -> (obj.millis / 1000L).toDouble()
                "UnixTimestampMillis" -> obj.millis.toDouble()
                "ToIsoDate" -> NativeFn {
                    val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
                    fmt.timeZone = TimeZone.getTimeZone("UTC")
                    fmt.format(Date(obj.millis))
                }
                "ToUniversalTime", "ToLocalTime" -> NativeFn {
                    buildDateTable(obj.millis, utc = k == "ToUniversalTime")
                }
                else -> null
            }
            is TweenServiceProxy -> when (k) {
                "Create" -> NativeFn { args ->
                    val target = args.getOrNull(0) as? RbxInstance
                    val info = args.getOrNull(1) as? TweenInfo ?: TweenInfo()
                    val goalTbl = args.getOrNull(2) as? Map<*, *> ?: emptyMap<Any?, Any?>()
                    val goals = HashMap<String, Any?>()
                    for ((gk, gv) in goalTbl) {
                        if (gk != null) goals[gk.toString()] = gv
                    }
                    if (target != null) TweenProxy(target, info, goals) else null
                }
                "GetValue" -> NativeFn { args ->
                    val alpha = (args.getOrNull(0) as? Number)?.toFloat() ?: 0f
                    val style = EasingStyle.fromAny(args.getOrNull(1))
                    val dir = EasingDirection.fromAny(args.getOrNull(2))
                    LuauTweenHelper.applyEasing(alpha, style, dir).toDouble()
                }
                else -> null
            }
            is TweenProxy -> when (k) {
                "Play" -> NativeFn { obj.play(); null }
                "Cancel" -> NativeFn { obj.cancel(); null }
                "Pause" -> NativeFn { obj.pause(); null }
                "PlaybackState" -> obj.playbackState
                "Completed" -> SignalProxy(obj.completedListeners)
                else -> null
            }
            is UserInputServiceProxy -> when (k) {
                "TouchEnabled" -> true
                "KeyboardEnabled" -> true
                "GamepadEnabled" -> false
                "MouseIconEnabled" -> true
                "MouseBehavior" -> "Default"
                "JumpRequest" -> SignalProxy(uisJumpRequestListeners)
                "InputBegan" -> SignalProxy(uisInputBeganListeners)
                "InputEnded" -> SignalProxy(uisInputEndedListeners)
                "InputChanged" -> SignalProxy(uisInputChangedListeners)
                "TouchTap" -> SignalProxy(uisTouchTapListeners)
                "IsKeyDown" -> NativeFn { args ->
                    val kc = (args.firstOrNull() as? RbxEnumItem)?.name
                        ?: args.firstOrNull()?.toString()?.substringAfterLast('.')
                        ?: ""
                    kc in pressedKeys
                }
                "IsMouseButtonPressed" -> NativeFn { args ->
                    val mb = (args.firstOrNull() as? RbxEnumItem)?.name
                        ?: args.firstOrNull()?.toString()?.substringAfterLast('.')
                        ?: ""
                    mb in pressedMouseButtons
                }
                "GetKeysPressed" -> NativeFn {
                    val tbl = mutableMapOf<Any?, Any?>()
                    pressedKeys.forEachIndexed { idx, kc ->
                        tbl[(idx + 1).toDouble()] = mutableMapOf<Any?, Any?>(
                            "UserInputType" to RbxEnumItem("UserInputType", "Keyboard", 8),
                            "UserInputState" to "Begin",
                            "KeyCode" to RbxEnumItem("KeyCode", kc, kc.hashCode() and 0x1FF)
                        )
                    }
                    tbl
                }
                "GetMouseButtonsPressed" -> NativeFn {
                    val tbl = mutableMapOf<Any?, Any?>()
                    pressedMouseButtons.forEachIndexed { idx, mb ->
                        tbl[(idx + 1).toDouble()] = mutableMapOf<Any?, Any?>(
                            "UserInputType" to RbxEnumItem("UserInputType", mb, if (mb == "MouseButton2") 1 else 0),
                            "UserInputState" to "Begin",
                            "KeyCode" to RbxEnumItem("KeyCode", "Unknown", 0)
                        )
                    }
                    tbl
                }
                "GetPlatform" -> NativeFn { "Android" }
                "GetMouseLocation" -> NativeFn { Vec2(currentCameraProxy.viewportWidth * 0.5f, currentCameraProxy.viewportHeight * 0.5f) }
                else -> null
            }
            is RunServiceProxy -> when (k) {
                "Heartbeat", "RenderStepped", "Stepped",
                "PreRender", "PreSimulation", "PostSimulation" -> SignalProxy(heartbeatListeners)
                "IsClient" -> NativeFn { true }
                "IsServer" -> NativeFn { true }
                "IsStudio" -> NativeFn { false }
                "IsRunning" -> NativeFn { true }
                "IsEdit" -> NativeFn { false }
                "BindToRenderStep" -> NativeFn { args ->
                    val fn = args.getOrNull(2)
                    if (fn != null) {
                        heartbeatListeners.add(SignalEntry(fn = { callArgs -> callCallable(fn, callArgs) }))
                    }
                    null
                }
                "UnbindFromRenderStep" -> NativeFn { null }
                else -> null
            }
            is LightingServiceProxy -> when (k) {
                "ClockTime" -> place.lighting.clockTime.toDouble()
                "Brightness" -> place.lighting.brightness.toDouble()
                "FogStart" -> place.lighting.fogStart.toDouble()
                "FogEnd" -> place.lighting.fogEnd.toDouble()
                "FogColor" -> place.lighting.fogColor
                else -> place.lightingInstance.findFirstChild(k)
            }
            is PlayersServiceProxy -> when (k) {
                "LocalPlayer" -> localPlayerInstance
                "PlayerAdded" -> SignalProxy(playerAddedListeners)
                "PlayerRemoving" -> SignalProxy(playerRemovingListeners)
                "GetPlayers" -> NativeFn {
                    multiplayerManager?.getRemotePlayers()?.forEach { ensureRemotePlayerInstance(it) }
                    val tbl = mutableMapOf<Any?, Any?>()
                    tbl[1.0] = localPlayerInstance
                    virtualPlayers.forEachIndexed { idx, vp ->
                        tbl[(idx + 2).toDouble()] = vp
                    }
                    tbl
                }
                "CreateVirtualPlayer" -> NativeFn { args ->
                    val vpName = args.firstOrNull()?.toString()?.ifBlank { null }
                        ?: "Player${virtualPlayers.size + 2}"
                    val uid = (virtualPlayers.size + 2).toLong()
                    val vp = RbxInstance("PLAYER_${uid}", "Player", vpName).apply {
                        attributes["UserId"] = uid.toDouble()
                    }
                    virtualPlayers.add(vp)
                    dispatchSignalList(playerAddedListeners, listOf(vp), "Players")
                    vp
                }
                "GetPlayerFromCharacter" -> NativeFn { args ->
                    val c = args.firstOrNull()
                    if (c === localCharacterModel || c is CharacterModelProxy) localPlayerInstance else null
                }
                "GetPlayerByUserId" -> NativeFn { args ->
                    val uid = (args.firstOrNull() as? Number)?.toLong()
                    when {
                        uid == 1L -> localPlayerInstance
                        uid != null -> virtualPlayers.firstOrNull { (it.attributes["UserId"] as? Number)?.toLong() == uid }
                        else -> null
                    }
                }
                else -> null
            }
            is CharacterHitPartProxy -> when (k) {
                "Parent" -> obj.parentModel
                "Name" -> "HumanoidRootPart"
                else -> null
            }
            is CharacterModelProxy -> when (k) {
                "Name" -> obj.name
                "Humanoid" -> avatarHumanoidProxy
                "FindFirstChild", "WaitForChild" -> NativeFn { args -> obj.findFirstChild(args.firstOrNull()?.toString() ?: "") }
                else -> null
            }
            is HumanoidProxy -> when (k) {
                "Health" -> physics.health.toDouble()
                "MaxHealth" -> physics.maxHealth.toDouble()
                "WalkSpeed" -> physics.walkSpeed.toDouble()
                "JumpPower" -> physics.jumpPower.toDouble()
                "RigType" -> physics.rigType
                "Sit" -> physics.isSeated
                "PlatformStand" -> physics.platformStand
                "SeatPart" -> physics.seatedPart
                "Animator" -> localAvatarAnimatorInstance
                "Died" -> SignalProxy(humanoidDiedListeners)
                "GetState" -> NativeFn { physics.getHumanoidState() }
                "ChangeState" -> NativeFn { args ->
                    val st = args.firstOrNull()?.toString() ?: ""
                    if (st.isNotBlank()) physics.changeHumanoidState(st)
                    null
                }
                "MoveTo" -> NativeFn { args ->
                    val dest = args.getOrNull(0) as? Vec3
                    if (dest != null) physics.moveTo(dest)
                    null
                }
                "LoadAnimation" -> NativeFn { args ->
                    val anim = args.firstOrNull() as? RbxInstance
                    val track = animationEngine.loadAnimation(place, localAvatarAnimatorInstance, anim, isAvatarAnimator = true)
                    getOrCreateTrackProxy(track)
                }
                "GetPlayingAnimationTracks" -> NativeFn {
                    val tbl = mutableMapOf<Any?, Any?>()
                    animationEngine.getPlayingTracks(localAvatarAnimatorInstance).forEachIndexed { idx, t ->
                        tbl[(idx + 1).toDouble()] = getOrCreateTrackProxy(t)
                    }
                    tbl
                }
                "FindFirstChild", "FindFirstChildOfClass" -> NativeFn { args ->
                    val n = args.firstOrNull()?.toString() ?: ""
                    if (n == "Animator") localAvatarAnimatorInstance else null
                }
                "TakeDamage" -> NativeFn { args ->
                    val dmg = (args.firstOrNull() as? Number)?.toFloat() ?: 0f
                    physics.health -= dmg
                    null
                }
                "EquipTool" -> NativeFn { args ->
                    val t = args.firstOrNull() as? RbxInstance
                    if (t != null && equippedTool?.id != t.id) equipOrToggleTool(t.id)
                    null
                }
                "UnequipTools" -> NativeFn {
                    unequipTools()
                    null
                }
                else -> null
            }
            is AnimationTrackProxy -> when (k) {
                "IsPlaying" -> obj.state.isPlaying
                "Looped" -> obj.state.looped
                "Priority" -> obj.state.priority.toDouble()
                "Speed" -> obj.state.speed.toDouble()
                "WeightCurrent", "Weight" -> obj.state.weight.toDouble()
                "WeightTarget" -> obj.state.targetWeight.toDouble()
                "TimePosition" -> obj.state.timePosition.toDouble()
                "Length" -> obj.state.length.toDouble()
                "Animation" -> obj.state.animationInstance
                "Stopped" -> SignalProxy(obj.stoppedListeners)
                "DidLoop" -> SignalProxy(obj.didLoopListeners)
                "KeyframeReached" -> SignalProxy(obj.keyframeReachedListeners)
                "Play" -> NativeFn { args ->
                    val fade = (args.getOrNull(0) as? Number)?.toFloat() ?: 0.1f
                    val w = (args.getOrNull(1) as? Number)?.toFloat() ?: 1f
                    val sp = (args.getOrNull(2) as? Number)?.toFloat() ?: 1f
                    obj.state.play(fade, w, sp)
                    null
                }
                "Stop" -> NativeFn { args ->
                    val fade = (args.getOrNull(0) as? Number)?.toFloat() ?: 0.1f
                    obj.state.stop(fade)
                    null
                }
                "AdjustSpeed" -> NativeFn { args ->
                    val sp = (args.getOrNull(0) as? Number)?.toFloat() ?: 1f
                    obj.state.adjustSpeed(sp)
                    null
                }
                "AdjustWeight" -> NativeFn { args ->
                    val w = (args.getOrNull(0) as? Number)?.toFloat() ?: 1f
                    val fade = (args.getOrNull(1) as? Number)?.toFloat() ?: 0.1f
                    obj.state.adjustWeight(w, fade)
                    null
                }
                "GetMarkerReachedSignal" -> NativeFn { args ->
                    val mName = args.firstOrNull()?.toString() ?: ""
                    obj.getMarkerSignal(mName)
                }
                "IsA" -> NativeFn { args ->
                    val cls = args.firstOrNull()?.toString() ?: ""
                    cls == "AnimationTrack" || cls == "Instance"
                }
                else -> null
            }
            is ConnectionProxy -> when (k) {
                "Connected", "connected" -> obj.connected
                "Disconnect", "disconnect" -> NativeFn {
                    obj.disconnect()
                    null
                }
                else -> null
            }
            is SignalProxy -> when (k) {
                "Connect", "connect" -> NativeFn { args ->
                    val fn = args.firstOrNull() ?: return@NativeFn null
                    obj.connect({ callArgs -> callCallable(fn, callArgs) }, once = false)
                }
                "Once", "once" -> NativeFn { args ->
                    val fn = args.firstOrNull() ?: return@NativeFn null
                    obj.connect({ callArgs -> callCallable(fn, callArgs) }, once = true)
                }
                "Wait", "wait" -> NativeFn { obj.awaitNext() }
                else -> null
            }
            is RbxInstance -> {
                if (obj === localCharHumanoid) {
                    val humVal: Any? = when (k) {
                        "Health" -> physics.health.toDouble()
                        "MaxHealth" -> physics.maxHealth.toDouble()
                        "WalkSpeed" -> physics.walkSpeed.toDouble()
                        "JumpPower" -> physics.jumpPower.toDouble()
                        "RigType" -> physics.rigType
                        "Sit" -> physics.isSeated
                        "PlatformStand" -> physics.platformStand
                        "SeatPart" -> physics.seatedPart
                        "RootPart" -> localCharHrp
                        "Torso" -> localCharTorso
                        "MoveDirection" -> Vec3.ZERO
                        "Animator" -> localAvatarAnimatorInstance
                        "Died" -> SignalProxy(humanoidDiedListeners)
                        "GetState" -> NativeFn { physics.getHumanoidState() }
                        "ChangeState" -> NativeFn { args ->
                            val st = args.firstOrNull()?.toString() ?: ""
                            if (st.isNotBlank()) physics.changeHumanoidState(st)
                            null
                        }
                        "MoveTo" -> NativeFn { args ->
                            val dest = args.getOrNull(0) as? Vec3
                            if (dest != null) physics.moveTo(dest)
                            null
                        }
                        "LoadAnimation" -> NativeFn { args ->
                            val anim = args.firstOrNull() as? RbxInstance
                            val track = animationEngine.loadAnimation(place, localAvatarAnimatorInstance, anim, isAvatarAnimator = true)
                            getOrCreateTrackProxy(track)
                        }
                        "GetPlayingAnimationTracks" -> NativeFn {
                            val tbl = mutableMapOf<Any?, Any?>()
                            animationEngine.getPlayingTracks(localAvatarAnimatorInstance).forEachIndexed { idx, t ->
                                tbl[(idx + 1).toDouble()] = getOrCreateTrackProxy(t)
                            }
                            tbl
                        }
                        "TakeDamage" -> NativeFn { args ->
                            val dmg = (args.firstOrNull() as? Number)?.toFloat() ?: 0f
                            physics.health -= dmg
                            null
                        }
                        "EquipTool" -> NativeFn { args ->
                            val t = args.firstOrNull() as? RbxInstance
                            if (t != null && equippedTool?.id != t.id) equipOrToggleTool(t.id)
                            null
                        }
                        "UnequipTools" -> NativeFn {
                            unequipTools()
                            null
                        }
                        else -> Unit
                    }
                    if (humVal !== Unit) return humVal
                }
                when (k) {
                "Name" -> obj.name
                "Parent" -> obj.parent
                "ClassName" -> obj.className
                "CurrentCamera" -> if (obj === place.workspace) currentCameraProxy else obj.findFirstChild("CurrentCamera")
                "Terrain" -> if (obj === place.workspace) ensureTerrainInstance() else obj.findFirstChild("Terrain")
                "Gravity" -> if (obj === place.workspace) place.gravity.toDouble() else obj.findFirstChild("Gravity")
                "FallenPartsDestroyHeight" -> if (obj === place.workspace) place.fallenPartsDestroyHeight.toDouble() else obj.findFirstChild("FallenPartsDestroyHeight")
                "DistributedGameTime" -> if (obj === place.workspace) simTime else obj.findFirstChild("DistributedGameTime")
                "StreamingEnabled" -> if (obj === place.workspace) streamingEnabled else obj.findFirstChild("StreamingEnabled")
                "StreamingMinRadius" -> if (obj === place.workspace) streamingMinRadius.toDouble() else obj.findFirstChild("StreamingMinRadius")
                "StreamingTargetRadius" -> if (obj === place.workspace) streamingTargetRadius.toDouble() else obj.findFirstChild("StreamingTargetRadius")
                "GetServerTimeNow" -> NativeFn { System.currentTimeMillis() / 1000.0 }
                "Character" -> if (obj === localPlayerInstance) localCharacterModel else obj.findFirstChild("Character")
                "CharacterAdded" -> if (obj === localPlayerInstance) SignalProxy(characterAddedListeners) else null
                "CharacterRemoving" -> if (obj === localPlayerInstance) SignalProxy(characterRemovingListeners) else null
                "UserId" -> if (obj === localPlayerInstance) 1.0 else (obj.attributes["UserId"] ?: obj.findFirstChild("UserId"))
                "DisplayName" -> if (obj === localPlayerInstance) obj.name else (obj.attributes["DisplayName"] ?: obj.findFirstChild("DisplayName"))
                "AccountAge" -> if (obj === localPlayerInstance) 1000.0 else obj.findFirstChild("AccountAge")
                "RequestStreamAroundAsync" -> if (obj === localPlayerInstance) {
                    NativeFn { args ->
                        val targetPos = args.firstOrNull() as? Vec3
                        if (targetPos != null) {
                            physics.teleportAvatarTo(physics.avatarPos)
                        }
                        null
                    }
                } else obj.findFirstChild("RequestStreamAroundAsync")
                "DistanceFromCharacter" -> if (obj === localPlayerInstance) {
                    NativeFn { args ->
                        val pt = args.firstOrNull() as? Vec3 ?: Vec3.ZERO
                        (physics.avatarPos - pt).length().toDouble()
                    }
                } else obj.findFirstChild("DistanceFromCharacter")
                "GetMouse" -> if (obj === localPlayerInstance) NativeFn { MouseProxy } else null
                "LoadCharacter" -> if (obj === localPlayerInstance) {
                    NativeFn {
                        physics.health = physics.maxHealth
                        initLocalCharacterModel()
                        dispatchSignalList(characterAddedListeners, listOf(localCharacterModel), "Player")
                        null
                    }
                } else null
                "Kick" -> if (obj === localPlayerInstance) {
                    NativeFn { args ->
                        onConsoleLog(ConsoleEntry.Level.WARN, "Player", "Kick called: ${args.firstOrNull() ?: ""}")
                        null
                    }
                } else null
                "BindToClose" -> if (obj === place.root) {
                    NativeFn { args ->
                        val fn = args.firstOrNull()
                        if (fn != null) {
                            bindToCloseHandlers.add { callArgs -> callCallable(fn, callArgs) }
                        }
                        null
                    }
                } else null
                "IsLoaded" -> if (obj === place.root) NativeFn { true } else true
                "Loaded" -> if (obj === place.root) SignalProxy(mutableListOf()) else null
                "PlaceId", "GameId" -> if (obj === place.root) 0.0 else obj.findFirstChild(k)
                "Backpack" -> if (obj === localPlayerInstance) backpackFolder else obj.findFirstChild("Backpack")
                "PlayerGui" -> if (obj === localPlayerInstance) playerGuiFolder else obj.findFirstChild("PlayerGui")
                "PlayerScripts" -> if (obj === localPlayerInstance) playerScriptsFolder else obj.findFirstChild("PlayerScripts")
                "PrimaryPart" -> if (obj.className == "Model") obj.primaryPart else obj.findFirstChild("PrimaryPart")
                "WorldPivot" -> if (obj.className == "Model") computeModelPivot(obj) else obj.findFirstChild("WorldPivot")
                "GetPivot" -> NativeFn { if (obj.className == "Model") computeModelPivot(obj) else obj.cframe * obj.pivotOffset }
                "PivotTo" -> NativeFn { args ->
                    val cf = args.firstOrNull() as? CFrame
                    if (cf != null) pivotInstanceTo(obj, cf)
                    null
                }
                "SetPrimaryPartCFrame" -> NativeFn { args ->
                    val cf = args.firstOrNull() as? CFrame
                    if (cf != null) {
                        val pp = obj.primaryPart
                        if (pp != null) {
                            val rel = cf * pp.cframe.inverse()
                            var touchedStatic = false
                            for (d in obj.getDescendants()) {
                                if (d.isBasePart) {
                                    d.cframe = rel * d.cframe
                                    if (d.anchored) touchedStatic = true
                                }
                            }
                            if (touchedStatic) place.staticPhysicsRevision++
                            obj.worldPivot = cf
                        } else {
                            pivotInstanceTo(obj, cf)
                        }
                    }
                    null
                }
                "GetPrimaryPartCFrame" -> NativeFn { obj.primaryPart?.cframe ?: computeModelPivot(obj) }
                "MoveTo" -> NativeFn { args ->
                    val pos = args.firstOrNull() as? Vec3
                    if (pos != null && obj.className == "Model") {
                        val cur = computeModelPivot(obj)
                        pivotInstanceTo(obj, cur.copy(position = pos))
                    }
                    null
                }
                "GetBoundingBox" -> NativeFn {
                    val (cf, sz) = if (obj.className == "Model") computeModelBoundingBox(obj) else (obj.cframe to obj.size)
                    MultiReturn(listOf(cf, sz))
                }
                "GetExtentsSize" -> NativeFn {
                    if (obj.className == "Model") computeModelBoundingBox(obj).second else obj.size
                }
                "Value" -> obj.valueData ?: when (obj.className) {
                    "IntValue", "NumberValue", "Int64Value", "NumberPose" -> 0.0
                    "BoolValue" -> false
                    "StringValue" -> ""
                    "Color3Value" -> Color3.WHITE
                    "Vector3Value" -> Vec3.ZERO
                    "CFrameValue" -> CFrame.IDENTITY
                    "BrickColorValue" -> RbxBrickColor.fromId(194)
                    "RayValue" -> RbxRay()
                    "KeyframeMarker" -> obj.markerValue
                    else -> null
                }
                "Position" -> if (obj.isGuiElement) obj.guiPosition else obj.cframe.position
                "CFrame" -> obj.cframe
                "Transform" -> obj.motorTransform
                "AnimationId" -> obj.animationId
                "Time" -> obj.keyframeTime.toDouble()
                "Loop" -> obj.animLoop
                "Priority" -> obj.animPriority.toDouble()
                "Weight" -> obj.poseWeight.toDouble()
                "Throttle", "ThrottleFloat" -> obj.throttleFloat.toDouble()
                "Steer", "SteerFloat" -> obj.steerFloat.toDouble()
                "MaxSpeed" -> obj.maxSpeed.toDouble()
                "Torque" -> obj.torque.toDouble()
                "TurnSpeed" -> obj.turnSpeed.toDouble()
                "MaxForce" -> obj.maxForce
                "LoadAnimation" -> NativeFn { args ->
                    val anim = args.firstOrNull() as? RbxInstance
                    val isAvatar = obj === localAvatarAnimatorInstance
                    val track = animationEngine.loadAnimation(place, obj, anim, isAvatarAnimator = isAvatar)
                    getOrCreateTrackProxy(track)
                }
                "GetPlayingAnimationTracks" -> NativeFn {
                    val tbl = mutableMapOf<Any?, Any?>()
                    animationEngine.getPlayingTracks(obj).forEachIndexed { idx, t ->
                        tbl[(idx + 1).toDouble()] = getOrCreateTrackProxy(t)
                    }
                    tbl
                }
                "Size" -> when {
                    obj.isGuiElement -> obj.guiSize
                    obj.className == "BlurEffect" -> obj.blurSize.toDouble()
                    else -> obj.size
                }
                "Velocity", "AssemblyLinearVelocity" -> obj.velocity
                "RotVelocity", "AssemblyAngularVelocity" -> obj.rotVelocity
                "Part0" -> obj.part0
                "Part1" -> obj.part1
                "Attachment0" -> obj.attachment0
                "Attachment1" -> obj.attachment1
                "C0" -> obj.c0
                "C1" -> obj.c1
                "Length" -> obj.ropeLength.toDouble()
                "Stiffness" -> obj.springStiffness.toDouble()
                "Damping" -> obj.springDamping.toDouble()
                "FreeLength" -> obj.springFreeLength.toDouble()
                "AngularVelocity" -> obj.angularVelocityScalar.toDouble()
                "VectorVelocity" -> obj.moverVelocity
                "Force" -> obj.moverForce
                "Angle" -> obj.lightAngle.toDouble()
                "Face" -> if (obj.className == "SurfaceGui") obj.surfaceFace else obj.lightFace
                "Density" -> when (obj.className) {
                    "Atmosphere" -> obj.atmoDensity.toDouble()
                    "Clouds" -> obj.cloudsDensity.toDouble()
                    else -> obj.density.toDouble()
                }
                "Cover" -> obj.cloudsCover.toDouble()
                "Haze" -> obj.atmoHaze.toDouble()
                "Glare" -> obj.atmoGlare.toDouble()
                "Offset" -> obj.atmoOffset.toDouble()
                "Spread" -> obj.sunRaysSpread.toDouble()
                "FillColor" -> obj.highlightFillColor
                "OutlineColor" -> obj.highlightOutlineColor
                "FillTransparency" -> obj.highlightFillTransparency.toDouble()
                "OutlineTransparency" -> obj.highlightOutlineTransparency.toDouble()
                "Width0" -> obj.beamWidth0.toDouble()
                "Width1" -> obj.beamWidth1.toDouble()
                "Color" -> when (obj.className) {
                    "UIGradient" -> if (obj.gradientColors.isNotEmpty()) ColorSequence(obj.gradientColors) else ColorSequence.single(Color3.WHITE)
                    "ParticleEmitter", "Beam", "Trail" -> obj.particleColor
                    "Atmosphere" -> obj.atmoColor
                    "Clouds" -> obj.cloudsColor
                    else -> obj.color
                }
                "BrickColor" -> RbxBrickColor.fromColor3(obj.color)
                "Material" -> obj.material
                "Transparency" -> if (obj.className == "UIStroke") obj.strokeTransparency.toDouble() else obj.transparency.toDouble()
                "Thickness" -> obj.strokeThickness.toDouble()
                "ApplyStrokeMode" -> obj.applyStrokeMode
                "CornerRadius" -> obj.cornerRadius
                "Reflectance" -> obj.reflectance.toDouble()
                "Anchored" -> obj.anchored
                "CanCollide" -> obj.canCollide
                "CanTouch" -> obj.canTouch
                "CanQuery" -> obj.canQuery
                "CastShadow" -> obj.castShadow
                "CollisionGroup" -> obj.collisionGroup
                "MaxAngle" -> obj.upperAngle.toDouble()
                "UpperAngle" -> obj.upperAngle.toDouble()
                "LowerAngle" -> obj.lowerAngle.toDouble()
                "TwistLimitsEnabled" -> obj.limitsEnabled
                "TwistLowerAngle" -> obj.lowerAngle.toDouble()
                "TwistUpperAngle" -> obj.upperAngle.toDouble()
                "LimitsEnabled" -> obj.limitsEnabled
                "LowerLimit" -> obj.lowerLimit.toDouble()
                "UpperLimit" -> obj.upperLimit.toDouble()
                "TargetPosition" -> obj.targetPosition.toDouble()
                "TargetAngle" -> obj.targetAngle.toDouble()
                "RelativeTo" -> obj.relativeTo
                "ApplyAtCenterOfMass" -> obj.applyAtCenterOfMass
                "Responsiveness" -> obj.responsiveness.toDouble()
                "RigidityEnabled" -> obj.rigidityEnabled
                "StudsPerTileU" -> obj.studsPerTileU.toDouble()
                "StudsPerTileV" -> obj.studsPerTileV.toDouble()
                "OffsetStudsU" -> obj.offsetStudsU.toDouble()
                "OffsetStudsV" -> obj.offsetStudsV.toDouble()
                "Texture" -> obj.textureId
                "SendMessage" -> if (obj.className == "Actor") {
                    NativeFn { args ->
                        val topic = args.getOrNull(0)?.toString() ?: ""
                        val payload = if (args.size > 1) args.drop(1) else emptyList()
                        val bindings = actorMessageBindings[obj.id]?.get(topic)?.toList()
                        if (!bindings.isNullOrEmpty()) {
                            for ((isParallel, handler) in bindings) {
                                val disp = if (isParallel) kotlinx.coroutines.Dispatchers.Default else immediateDispatcher
                                scope.launch(disp) {
                                    if (isParallel) parallelDepth += 1
                                    try {
                                        opsBudget = 0
                                        sliceOps = 0
                                        handler(payload)
                                    } finally {
                                        if (isParallel && parallelDepth > 0) parallelDepth -= 1
                                    }
                                }
                            }
                        }
                        null
                    }
                } else obj.findFirstChild("SendMessage")
                "BindToMessage", "BindToMessageParallel" -> if (obj.className == "Actor") {
                    NativeFn { args ->
                        val topic = args.getOrNull(0)?.toString() ?: ""
                        val fn = args.getOrNull(1) ?: return@NativeFn null
                        val isParallel = k == "BindToMessageParallel"
                        val list = actorMessageBindings.getOrPut(obj.id) { HashMap() }
                            .getOrPut(topic) { mutableListOf() }
                        val pair: Pair<Boolean, suspend (List<Any?>) -> Any?> = isParallel to { callArgs -> callCallable(fn, callArgs) }
                        list.add(pair)
                        val sig = SignalEntry(fn = pair.second)
                        ConnectionProxy(sig, mutableListOf(sig).also { _ -> })
                    }
                } else obj.findFirstChild(k)
                "SetNetworkOwner" -> if (obj.isBasePart) {
                    NativeFn { args ->
                        val target = args.firstOrNull() as? RbxInstance
                        multiplayerManager?.setNetworkOwner(obj.id, target?.name)
                        null
                    }
                } else obj.findFirstChild("SetNetworkOwner")
                "GetNetworkOwner" -> if (obj.isBasePart) {
                    NativeFn {
                        val ownerName = multiplayerManager?.getNetworkOwner(obj.id) ?: return@NativeFn null
                        if (ownerName == "Server") null
                        else if (ownerName == localPlayerInstance.name) localPlayerInstance
                        else virtualPlayers.firstOrNull { it.name == ownerName }
                    }
                } else obj.findFirstChild("GetNetworkOwner")
                "SendAsync" -> if (obj.className == "TextChannel") {
                    NativeFn { args ->
                        val text = args.getOrNull(0)?.toString() ?: ""
                        if (text.isNotBlank()) {
                            multiplayerManager?.broadcastChat(localPlayerInstance.name, text)
                            onChatPosted(localPlayerInstance.name, text)
                            dispatchSignalList(
                                textChatMessageReceivedListeners,
                                listOf(mutableMapOf<Any?, Any?>("Text" to text, "PrefixText" to localPlayerInstance.name)),
                                "TextChatService"
                            )
                        }
                        null
                    }
                } else obj.findFirstChild("SendAsync")
                "PivotOffset" -> obj.pivotOffset
                "Orientation" -> {
                    val (rx, ry, rz) = obj.cframe.toOrientation()
                    Vec3(
                        Math.toDegrees(rx.toDouble()).toFloat(),
                        Math.toDegrees(ry.toDouble()).toFloat(),
                        Math.toDegrees(rz.toDouble()).toFloat()
                    )
                }
                "AssemblyMass" -> max(0.01f, obj.size.x * obj.size.y * obj.size.z * obj.density).toDouble()
                "GetMass" -> NativeFn { max(0.01f, obj.size.x * obj.size.y * obj.size.z * obj.density).toDouble() }
                "ApplyImpulse" -> NativeFn { args ->
                    val imp = args.firstOrNull() as? Vec3
                    if (imp != null && !obj.anchored) {
                        val mass = max(0.01f, obj.size.x * obj.size.y * obj.size.z * obj.density)
                        obj.velocity += imp / mass
                    }
                    null
                }
                "ApplyImpulseAtPosition" -> NativeFn { args ->
                    val imp = args.getOrNull(0) as? Vec3
                    val worldPos = args.getOrNull(1) as? Vec3
                    if (imp != null && !obj.anchored) {
                        val mass = max(0.01f, obj.size.x * obj.size.y * obj.size.z * obj.density)
                        obj.velocity += imp / mass
                        if (worldPos != null) {
                            val r = worldPos - obj.cframe.position
                            val torqueImp = r.cross(imp)
                            val inertiaApprox = max(0.01f, mass * (obj.size.x * obj.size.x + obj.size.y * obj.size.y + obj.size.z * obj.size.z) / 12f)
                            obj.rotVelocity += torqueImp / inertiaApprox
                        }
                    }
                    null
                }
                "ApplyAngularImpulse" -> NativeFn { args ->
                    val imp = args.firstOrNull() as? Vec3
                    if (imp != null && !obj.anchored) {
                        obj.rotVelocity += imp
                    }
                    null
                }
                "GetTouchingParts" -> NativeFn {
                    val found = LuauSpatialQuery.getPartsInPart(place, obj)
                    val tbl = mutableMapOf<Any?, Any?>()
                    found.forEachIndexed { idx, p -> tbl[(idx + 1).toDouble()] = p }
                    tbl
                }
                "Enabled" -> when {
                    obj.isGuiElement -> obj.guiEnabled
                    obj.className in setOf("ParticleEmitter", "Beam", "Trail") -> obj.emitterEnabled
                    obj.className == "ProximityPrompt" -> obj.promptEnabled
                    obj.className in CONSTRAINT_CLASSES -> obj.constraintEnabled
                    obj.className == "Clouds" -> obj.cloudsEnabled && obj.lightEnabled
                    else -> obj.lightEnabled
                }
                "Brightness" -> if (obj.className == "ColorCorrectionEffect") obj.ccBrightness.toDouble() else obj.lightBrightness.toDouble()
                "Range" -> obj.lightRange.toDouble()
                "Intensity" -> if (obj.className == "SunRaysEffect") obj.sunRaysIntensity.toDouble() else obj.lightBrightness.toDouble()
                "TintColor" -> obj.ccTintColor
                "Saturation" -> obj.ccSaturation.toDouble()
                "Contrast" -> obj.ccContrast.toDouble()
                "Visible" -> obj.guiVisible
                "Text" -> obj.labelText
                "PlaceholderText" -> obj.placeholderText
                "TextEditable" -> obj.textEditable
                "ClearTextOnFocus" -> obj.clearTextOnFocus
                "Focused" -> SignalProxy(textBoxFocusedListeners.getOrPut(obj.id) { mutableListOf() })
                "FocusLost" -> SignalProxy(textBoxFocusLostListeners.getOrPut(obj.id) { mutableListOf() })
                "LayoutOrder" -> obj.layoutOrder.toDouble()
                "CanvasSize" -> if (obj.className == "SurfaceGui") obj.surfaceCanvasSize else obj.canvasSize
                "AutomaticCanvasSize" -> obj.automaticCanvasSize
                "CanvasPosition" -> obj.canvasPosition
                "ScrollingEnabled" -> obj.scrollingEnabled
                "CellSize" -> obj.cellSize
                "CellPadding" -> obj.cellPadding
                "AspectRatio" -> obj.aspectRatio.toDouble()
                "AspectType" -> obj.aspectType
                "DominantAxis" -> obj.dominantAxis
                "MinSize" -> obj.minSize
                "MaxSize" -> obj.maxSize
                "FlexMode" -> obj.flexMode
                "GrowRatio" -> obj.growRatio.toDouble()
                "ShrinkRatio" -> obj.shrinkRatio.toDouble()
                "Scale" -> obj.uiScale.toDouble()
                "Rotation" -> when {
                    obj.isBasePart -> {
                        val (rx, ry, rz) = obj.cframe.toEulerAnglesXYZ()
                        Vec3(
                            Math.toDegrees(rx.toDouble()).toFloat(),
                            Math.toDegrees(ry.toDouble()).toFloat(),
                            Math.toDegrees(rz.toDouble()).toFloat()
                        )
                    }
                    obj.className == "UIGradient" -> obj.gradientRotation.toDouble()
                    else -> obj.guiRotation.toDouble()
                }
                "PaddingTop" -> obj.paddingTop
                "PaddingBottom" -> obj.paddingBottom
                "PaddingLeft" -> obj.paddingLeft
                "PaddingRight" -> obj.paddingRight
                "CurrentPage" -> if (obj.className == "UIPageLayout") pageLayoutChildren(obj).getOrNull(obj.currentPageIndex) else obj.findFirstChild("CurrentPage")
                "Next" -> if (obj.className == "UIPageLayout") {
                    NativeFn {
                        val pages = pageLayoutChildren(obj)
                        if (pages.isNotEmpty()) {
                            obj.currentPageIndex = (obj.currentPageIndex + 1).coerceAtMost(pages.lastIndex)
                            onGuiChanged()
                        }
                        null
                    }
                } else obj.findFirstChild("Next")
                "Previous" -> if (obj.className == "UIPageLayout") {
                    NativeFn {
                        if (obj.currentPageIndex > 0) {
                            obj.currentPageIndex -= 1
                            onGuiChanged()
                        }
                        null
                    }
                } else obj.findFirstChild("Previous")
                "JumpTo" -> NativeFn { args ->
                    val target = args.firstOrNull() as? RbxInstance
                    val pages = pageLayoutChildren(obj)
                    val idx = pages.indexOfFirst { it === target }
                    if (idx >= 0) {
                        obj.currentPageIndex = idx
                        onGuiChanged()
                    }
                    null
                }
                "JumpToIndex" -> NativeFn { args ->
                    val pages = pageLayoutChildren(obj)
                    val idx = ((args.firstOrNull() as? Number)?.toInt() ?: 0).coerceIn(0, (pages.size - 1).coerceAtLeast(0))
                    obj.currentPageIndex = idx
                    onGuiChanged()
                    null
                }
                "BackgroundColor3" -> obj.backgroundColor
                "BackgroundTransparency" -> obj.backgroundTransparency.toDouble()
                "BorderColor3" -> obj.borderColor
                "TextColor3" -> obj.textColor
                "TextSize" -> obj.textSize.toDouble()
                "TextTransparency" -> obj.textTransparency.toDouble()
                "RichText" -> obj.richText
                "AbsoluteSize" -> Vec2(
                    obj.guiSize.xScale * currentCameraProxy.viewportWidth + obj.guiSize.xOffset,
                    obj.guiSize.yScale * currentCameraProxy.viewportHeight + obj.guiSize.yOffset
                )
                "AbsolutePosition" -> Vec2(
                    obj.guiPosition.xScale * currentCameraProxy.viewportWidth + obj.guiPosition.xOffset,
                    obj.guiPosition.yScale * currentCameraProxy.viewportHeight + obj.guiPosition.yOffset
                )
                "TweenPosition" -> NativeFn { args ->
                    val endPos = args.getOrNull(0) as? UDim2
                    if (endPos != null) {
                        val dir = EasingDirection.fromAny(args.getOrNull(1))
                        val style = EasingStyle.fromAny(args.getOrNull(2))
                        val time = (args.getOrNull(3) as? Number)?.toFloat() ?: 1f
                        val cb = args.getOrNull(5)
                        val tween = TweenProxy(obj, TweenInfo(time, style, dir), mapOf("Position" to endPos))
                        if (cb != null) {
                            tween.completedListeners.add(SignalEntry(fn = { callArgs -> callCallable(cb, callArgs) }, once = true))
                        }
                        tween.play()
                    }
                    true
                }
                "TweenSize" -> NativeFn { args ->
                    val endSize = args.getOrNull(0) as? UDim2
                    if (endSize != null) {
                        val dir = EasingDirection.fromAny(args.getOrNull(1))
                        val style = EasingStyle.fromAny(args.getOrNull(2))
                        val time = (args.getOrNull(3) as? Number)?.toFloat() ?: 1f
                        val cb = args.getOrNull(5)
                        val tween = TweenProxy(obj, TweenInfo(time, style, dir), mapOf("Size" to endSize))
                        if (cb != null) {
                            tween.completedListeners.add(SignalEntry(fn = { callArgs -> callCallable(cb, callArgs) }, once = true))
                        }
                        tween.play()
                    }
                    true
                }
                "TweenSizeAndPosition" -> NativeFn { args ->
                    val endSize = args.getOrNull(0) as? UDim2
                    val endPos = args.getOrNull(1) as? UDim2
                    val goals = HashMap<String, Any?>()
                    if (endSize != null) goals["Size"] = endSize
                    if (endPos != null) goals["Position"] = endPos
                    if (goals.isNotEmpty()) {
                        val dir = EasingDirection.fromAny(args.getOrNull(2))
                        val style = EasingStyle.fromAny(args.getOrNull(3))
                        val time = (args.getOrNull(4) as? Number)?.toFloat() ?: 1f
                        val cb = args.getOrNull(6)
                        val tween = TweenProxy(obj, TweenInfo(time, style, dir), goals)
                        if (cb != null) {
                            tween.completedListeners.add(SignalEntry(fn = { callArgs -> callCallable(cb, callArgs) }, once = true))
                        }
                        tween.play()
                    }
                    true
                }
                "Image" -> obj.imageUrl
                "ImageColor3" -> obj.imageColor
                "ImageTransparency" -> obj.imageTransparency.toDouble()
                "ScaleType" -> obj.imageScaleType
                "SliceCenter" -> obj.sliceCenter
                "SliceScale" -> obj.sliceScale.toDouble()
                "AnchorPoint" -> obj.anchorPoint
                "ZIndex" -> obj.zIndex.toDouble()
                "Adornee" -> obj.adornee
                "StudsOffset" -> obj.studsOffset
                "MaxDistance" -> obj.maxDistance.toDouble()
                "ActionText" -> obj.actionText
                "ObjectText" -> obj.objectText
                "HoldDuration" -> obj.holdDuration.toDouble()
                "MaxActivationDistance" -> if (obj.className == "ClickDetector") obj.clickMaxDistance.toDouble() else obj.maxActivationDistance.toDouble()
                "Triggered" -> SignalProxy(promptListeners.getOrPut(obj.id) { mutableListOf() })
                "MouseClick" -> SignalProxy(clickDetectorListeners.getOrPut(obj.id) { mutableListOf() })
                "DragStart" -> SignalProxy(dragStartListeners.getOrPut(obj.id) { mutableListOf() })
                "DragContinue" -> SignalProxy(dragContinueListeners.getOrPut(obj.id) { mutableListOf() })
                "DragEnd" -> SignalProxy(dragEndListeners.getOrPut(obj.id) { mutableListOf() })
                "ToolTip" -> obj.toolTip
                "CanBeDropped" -> obj.canBeDropped
                "RequiresHandle" -> obj.requiresHandle
                "GripPos" -> obj.gripPos
                "Equipped" -> SignalProxy(toolEquippedListeners.getOrPut(obj.id) { mutableListOf() })
                "Unequipped" -> SignalProxy(toolUnequippedListeners.getOrPut(obj.id) { mutableListOf() })
                "Rate" -> obj.particleRate.toDouble()
                "Emit" -> NativeFn { args ->
                    val count = (args.firstOrNull() as? Number)?.toInt() ?: 10
                    onEmitParticles(obj, count.coerceIn(1, 80))
                    null
                }
                "FireServer" -> NativeFn { args ->
                    multiplayerManager?.sendRemoteEvent(obj.id, null, args)
                    dispatchSignalList(remoteServerEventListeners[obj.id], listOf(localPlayerInstance) + args, obj.name)
                    null
                }
                "FireClient" -> NativeFn { args ->
                    val targetPlayer = args.getOrNull(0) as? RbxInstance
                    val payload = if (args.size > 1) args.drop(1) else emptyList()
                    multiplayerManager?.sendRemoteEvent(obj.id, targetPlayer?.name, payload)
                    if (targetPlayer == null || targetPlayer === localPlayerInstance) {
                        dispatchSignalList(remoteClientEventListeners[obj.id], payload, obj.name)
                    } else {
                        dispatchSignalList(remoteClientEventListeners["${obj.id}:${targetPlayer.id}"], payload, obj.name)
                    }
                    null
                }
                "FireAllClients" -> NativeFn { args ->
                    multiplayerManager?.sendRemoteEvent(obj.id, null, args)
                    dispatchSignalList(remoteClientEventListeners[obj.id], args, obj.name)
                    for (vp in virtualPlayers) {
                        dispatchSignalList(remoteClientEventListeners["${obj.id}:${vp.id}"], args, obj.name)
                    }
                    null
                }
                "OnServerEvent" -> SignalProxy(remoteServerEventListeners.getOrPut(obj.id) { mutableListOf() })
                "OnClientEvent" -> SignalProxy(remoteClientEventListeners.getOrPut(obj.id) { mutableListOf() })
                "InvokeServer" -> NativeFn { args ->
                    multiplayerManager?.sendRemoteEvent(obj.id, null, args)
                    val handler = remoteServerInvokeHandlers[obj.id]
                    handler?.invoke(listOf(localPlayerInstance) + args)
                }
                "InvokeClient" -> NativeFn { args ->
                    val targetPlayer = args.getOrNull(0) as? RbxInstance
                    val payload = if (args.size > 1) args.drop(1) else emptyList()
                    multiplayerManager?.sendRemoteEvent(obj.id, targetPlayer?.name, payload)
                    remoteClientInvokeHandlers[obj.id]?.invoke(payload)
                }
                "Fire" -> NativeFn { args ->
                    dispatchSignalList(bindableEventListeners[obj.id], args, obj.name)
                    null
                }
                "Event" -> SignalProxy(bindableEventListeners.getOrPut(obj.id) { mutableListOf() })
                "Invoke" -> NativeFn { args ->
                    val handler = bindableInvokeHandlers[obj.id]
                    handler?.invoke(args)
                }
                "MouseButton1Click", "MouseButton1Down", "Activated" -> if (obj.className == "Tool") {
                    SignalProxy(toolActivatedListeners.getOrPut(obj.id) { mutableListOf() })
                } else {
                    SignalProxy(guiClickListeners.getOrPut(obj.id) { mutableListOf() })
                }
                "ChildAdded" -> SignalProxy(childAddedListeners.getOrPut(obj.id) { mutableListOf() })
                "ChildRemoved" -> SignalProxy(childRemovedListeners.getOrPut(obj.id) { mutableListOf() })
                "DescendantAdded" -> SignalProxy(descendantAddedListeners.getOrPut(obj.id) { mutableListOf() })
                "DescendantRemoving" -> SignalProxy(descendantRemovingListeners.getOrPut(obj.id) { mutableListOf() })
                "AncestryChanged" -> SignalProxy(ancestryChangedListeners.getOrPut(obj.id) { mutableListOf() })
                "Changed" -> SignalProxy(instanceChangedListeners.getOrPut(obj.id) { mutableListOf() })
                "GetPropertyChangedSignal" -> NativeFn { args ->
                    val prop = args.firstOrNull()?.toString() ?: ""
                    SignalProxy(propChangedListeners.getOrPut("${obj.id}:$prop") { mutableListOf() })
                }
                "GetAttribute" -> NativeFn { args ->
                    val attr = args.firstOrNull()?.toString() ?: ""
                    obj.attributes[attr]
                }
                "SetAttribute" -> NativeFn { args ->
                    val attr = args.getOrNull(0)?.toString() ?: return@NativeFn null
                    val v = args.getOrNull(1)
                    if (v == null) obj.attributes.remove(attr) else obj.attributes[attr] = v
                    dispatchSignalList(attrChangedListeners["${obj.id}:$attr"], emptyList(), obj.name)
                    null
                }
                "GetAttributes" -> NativeFn {
                    val tbl = mutableMapOf<Any?, Any?>()
                    obj.attributes.forEach { (ak, av) -> tbl[ak] = av }
                    tbl
                }
                "GetAttributeChangedSignal" -> NativeFn { args ->
                    val attr = args.firstOrNull()?.toString() ?: ""
                    SignalProxy(attrChangedListeners.getOrPut("${obj.id}:$attr") { mutableListOf() })
                }
                "SoundId" -> obj.soundId
                "Volume" -> obj.soundVolume.toDouble()
                "Looped" -> obj.soundLooped
                "Playing", "IsPlaying" -> obj.soundPlaying
                "PlaybackSpeed" -> obj.soundPlaybackSpeed.toDouble()
                "RollOffMaxDistance" -> obj.rollOffMaxDistance.toDouble()
                "LowGain" -> obj.eqLowGain.toDouble()
                "MidGain" -> obj.eqMidGain.toDouble()
                "HighGain" -> obj.eqHighGain.toDouble()
                "WetLevel" -> if (obj.className == "EchoSoundEffect" || obj.className == "AudioEcho") obj.echoWetLevel.toDouble() else obj.reverbWetLevel.toDouble()
                "DryLevel" -> obj.echoDryLevel.toDouble()
                "DecayTime" -> obj.reverbDecayTime.toDouble()
                "Threshold" -> obj.compressorThreshold.toDouble()
                "Ratio" -> obj.compressorRatio.toDouble()
                "Level" -> obj.distortionLevel.toDouble()
                "Delay" -> obj.echoDelay.toDouble()
                "Feedback" -> obj.echoFeedback.toDouble()
                "Frequency" -> obj.tremoloFrequency.toDouble()
                "Depth" -> obj.tremoloDepth.toDouble()
                "Octave" -> obj.pitchShiftOctave.toDouble()
                "Ended" -> SignalProxy(soundEndedListeners.getOrPut(obj.id) { mutableListOf() })
                "TimeLength" -> 0.0
                "TimePosition" -> 0.0
                "Play", "Resume" -> NativeFn {
                    if (audioEngine != null) {
                        audioEngine.playSoundNow(obj)
                    } else {
                        obj.soundPlaying = true
                    }
                    null
                }
                "Stop" -> NativeFn {
                    if (audioEngine != null) {
                        audioEngine.stopSound(obj)
                    } else {
                        obj.soundPlaying = false
                    }
                    dispatchSignalList(soundEndedListeners[obj.id], listOf(obj.soundId), obj.name)
                    null
                }
                "Pause" -> NativeFn {
                    if (audioEngine != null) {
                        audioEngine.pauseSound(obj)
                    } else {
                        obj.soundPlaying = false
                    }
                    null
                }
                "Clone" -> NativeFn {
                    obj.deepClone("_CLONE_${System.nanoTime()}")
                }
                "Touched" -> SignalProxy(touchedListeners.getOrPut(obj.id) { mutableListOf() })
                "Raycast" -> NativeFn { args ->
                    val origin = args.getOrNull(0) as? Vec3 ?: return@NativeFn null
                    val dir = args.getOrNull(1) as? Vec3 ?: return@NativeFn null
                    val params = args.getOrNull(2) as? RaycastParamsProxy
                    LuauTweenHelper.raycast(
                        place = place,
                        origin = origin,
                        direction = dir,
                        filterList = params?.filterList ?: emptyList(),
                        isInclude = params?.isInclude ?: false,
                        collisionGroup = params?.collisionGroup ?: "Default"
                    )
                }
                "Spherecast" -> NativeFn { args ->
                    val origin = args.getOrNull(0) as? Vec3 ?: return@NativeFn null
                    val radius = (args.getOrNull(1) as? Number)?.toFloat() ?: 1f
                    val dir = args.getOrNull(2) as? Vec3 ?: return@NativeFn null
                    val params = args.getOrNull(3) as? RaycastParamsProxy
                    LuauTweenHelper.spherecast(
                        place = place,
                        origin = origin,
                        radius = radius,
                        direction = dir,
                        filterList = params?.filterList ?: emptyList(),
                        isInclude = params?.isInclude ?: false,
                        collisionGroup = params?.collisionGroup ?: "Default"
                    )
                }
                "Blockcast" -> NativeFn { args ->
                    val cf = args.getOrNull(0) as? CFrame ?: return@NativeFn null
                    val sz = args.getOrNull(1) as? Vec3 ?: Vec3.ONE
                    val dir = args.getOrNull(2) as? Vec3 ?: return@NativeFn null
                    val params = args.getOrNull(3) as? RaycastParamsProxy
                    LuauTweenHelper.blockcast(
                        place = place,
                        cframe = cf,
                        size = sz,
                        direction = dir,
                        filterList = params?.filterList ?: emptyList(),
                        isInclude = params?.isInclude ?: false,
                        collisionGroup = params?.collisionGroup ?: "Default"
                    )
                }
                "GetPartBoundsInBox" -> NativeFn { args ->
                    val cf = args.getOrNull(0) as? CFrame ?: CFrame.IDENTITY
                    val sz = args.getOrNull(1) as? Vec3 ?: Vec3(4f, 4f, 4f)
                    val op = args.getOrNull(2) as? OverlapParamsProxy
                    val found = LuauSpatialQuery.getPartBoundsInBox(
                        place = place,
                        boxCFrame = cf,
                        boxSize = sz,
                        filterList = op?.filterList ?: emptyList(),
                        isInclude = op?.isInclude ?: false,
                        maxParts = op?.maxParts ?: 0,
                        collisionGroup = op?.collisionGroup ?: "Default"
                    )
                    val tbl = mutableMapOf<Any?, Any?>()
                    found.forEachIndexed { idx, p -> tbl[(idx + 1).toDouble()] = p }
                    tbl
                }
                "GetPartBoundsInRadius" -> NativeFn { args ->
                    val pos = args.getOrNull(0) as? Vec3 ?: Vec3.ZERO
                    val radius = (args.getOrNull(1) as? Number)?.toFloat() ?: 4f
                    val op = args.getOrNull(2) as? OverlapParamsProxy
                    val found = LuauSpatialQuery.getPartBoundsInRadius(
                        place = place,
                        position = pos,
                        radius = radius,
                        filterList = op?.filterList ?: emptyList(),
                        isInclude = op?.isInclude ?: false,
                        maxParts = op?.maxParts ?: 0,
                        collisionGroup = op?.collisionGroup ?: "Default"
                    )
                    val tbl = mutableMapOf<Any?, Any?>()
                    found.forEachIndexed { idx, p -> tbl[(idx + 1).toDouble()] = p }
                    tbl
                }
                "GetPartsInPart" -> NativeFn { args ->
                    val part = args.getOrNull(0) as? RbxInstance ?: return@NativeFn mutableMapOf<Any?, Any?>()
                    val op = args.getOrNull(1) as? OverlapParamsProxy
                    val found = LuauSpatialQuery.getPartsInPart(
                        place = place,
                        sourcePart = part,
                        filterList = op?.filterList ?: emptyList(),
                        isInclude = op?.isInclude ?: false,
                        maxParts = op?.maxParts ?: 0,
                        collisionGroup = op?.collisionGroup
                    )
                    val tbl = mutableMapOf<Any?, Any?>()
                    found.forEachIndexed { idx, p -> tbl[(idx + 1).toDouble()] = p }
                    tbl
                }
                "GetTeams" -> if (obj.className == "Teams") {
                    NativeFn {
                        val tbl = mutableMapOf<Any?, Any?>()
                        obj.children.filter { it.className == "Team" }.forEachIndexed { idx, t ->
                            tbl[(idx + 1).toDouble()] = t
                        }
                        tbl
                    }
                } else obj.findFirstChild("GetTeams")
                "WaterColor" -> if (obj.className == "Terrain") {
                    (obj.attributes["WaterColor"] as? Color3) ?: Color3.fromRgb(12, 84, 92)
                } else obj.findFirstChild("WaterColor")
                "WaterTransparency" -> if (obj.className == "Terrain") {
                    (obj.attributes["WaterTransparency"] as? Double) ?: 0.35
                } else obj.findFirstChild("WaterTransparency")
                "WaterWaveSize" -> if (obj.className == "Terrain") {
                    (obj.attributes["WaterWaveSize"] as? Double) ?: 0.15
                } else obj.findFirstChild("WaterWaveSize")
                "Clear" -> if (obj.className == "Terrain") {
                    NativeFn {
                        place.terrainVoxelEngine.clear()
                        obj.children.filter { "TerrainVoxel" in it.partTags }.forEach { destroyRbxInstance(it) }
                        null
                    }
                } else obj.findFirstChild("Clear")
                "FillBlock", "FillBall", "FillCylinder", "FillWedge", "FillRegion" -> if (obj.className == "Terrain") {
                    NativeFn { args ->
                        spawnTerrainVolume(obj, k, args)
                        null
                    }
                } else obj.findFirstChild(k)
                "ReadVoxels" -> if (obj.className == "Terrain") {
                    NativeFn { args -> readTerrainVoxels(args) }
                } else obj.findFirstChild("ReadVoxels")
                "WriteVoxels" -> if (obj.className == "Terrain") {
                    NativeFn { args -> writeTerrainVoxels(args); null }
                } else obj.findFirstChild("WriteVoxels")
                "GetService" -> NativeFn { args ->
                    when (val svc = args.firstOrNull()?.toString()) {
                        "Workspace" -> place.workspace
                        "Lighting" -> LightingServiceProxy
                        "RunService" -> RunServiceProxy
                        "Players" -> PlayersServiceProxy
                        "TweenService" -> TweenServiceProxy
                        "UserInputService" -> UserInputServiceProxy
                        "CollectionService" -> CollectionServiceProxy
                        "Debris" -> DebrisServiceProxy
                        "ContextActionService" -> ContextActionServiceProxy
                        "PathfindingService" -> PathfindingServiceProxy
                        "DataStoreService" -> DataStoreServiceProxy
                        "MarketplaceService" -> MarketplaceServiceProxy
                        "HttpService" -> HttpServiceProxy
                        "ContentProvider" -> ContentProviderProxy
                        "GuiService" -> GuiServiceProxy
                        "TextService" -> TextServiceProxy
                        "TextChatService" -> TextChatServiceProxy
                        "Chat" -> ChatServiceProxy
                        "Teams" -> place.root.findFirstChild("Teams") ?: RbxInstance("TEAMS_SVC_EMPTY", "Teams", "Teams").also {
                            place.root.addChild(it)
                        }
                        "TeleportService" -> TeleportServiceProxy
                        "BadgeService" -> BadgeServiceProxy
                        "PolicyService" -> PolicyServiceProxy
                        "LocalizationService" -> LocalizationServiceProxy
                        "ProximityPromptService" -> ProximityPromptServiceProxy
                        "PhysicsService" -> PhysicsServiceProxy
                        "HapticService" -> HapticServiceProxy
                        "GroupService" -> GroupServiceProxy
                        "SharedTableRegistry" -> SharedTableRegistryProxy
                        "ScriptContext" -> ScriptContextProxy
                        "StarterPack" -> place.starterPack ?: RbxInstance("STARTER_PACK_EMPTY", "StarterPack", "StarterPack")
                        "StarterGui" -> place.starterGui ?: RbxInstance("STARTER_GUI_EMPTY", "StarterGui", "StarterGui")
                        "StarterPlayer" -> place.starterPlayer ?: RbxInstance("STARTER_PLAYER_EMPTY", "StarterPlayer", "StarterPlayer")
                        "SoundService" -> place.root.findFirstChild("SoundService") ?: RbxInstance("SOUND_SVC_EMPTY", "SoundService", "SoundService")
                        "ReplicatedStorage" -> place.root.findFirstChild("ReplicatedStorage") ?: RbxInstance("REP_STORAGE_EMPTY", "ReplicatedStorage", "ReplicatedStorage")
                        "ReplicatedFirst" -> place.root.findFirstChild("ReplicatedFirst") ?: RbxInstance("REP_FIRST_EMPTY", "ReplicatedFirst", "ReplicatedFirst")
                        "ServerScriptService" -> place.root.findFirstChild("ServerScriptService") ?: RbxInstance("SSS_EMPTY", "ServerScriptService", "ServerScriptService")
                        "ServerStorage" -> place.root.findFirstChild("ServerStorage") ?: RbxInstance("SS_EMPTY", "ServerStorage", "ServerStorage")
                        else -> place.root.findFirstChild(svc ?: "")
                    }
                }
                "Players" -> PlayersServiceProxy
                "Workspace" -> place.workspace
                "Lighting" -> LightingServiceProxy
                "GetFullName" -> NativeFn {
                    val parts = mutableListOf<String>()
                    var cur: RbxInstance? = obj
                    while (cur != null && cur !== place.root) {
                        parts.add(cur.name)
                        cur = cur.parent
                    }
                    parts.reversed().joinToString(".")
                }
                "FindFirstChild" -> NativeFn { args ->
                    val target = args.firstOrNull()?.toString() ?: ""
                    val rec = args.getOrNull(1) as? Boolean ?: false
                    obj.findFirstChild(target, rec)
                }
                "FindFirstDescendant" -> NativeFn { args ->
                    val target = args.firstOrNull()?.toString() ?: ""
                    obj.findFirstChild(target, true)
                }
                "WaitForChild" -> NativeFn { args ->
                    val target = args.firstOrNull()?.toString() ?: ""
                    obj.findFirstChild(target)?.let { return@NativeFn it }
                    val timeoutSec = (args.getOrNull(1) as? Number)?.toDouble()
                    suspendCancellableCoroutine<RbxInstance?> { cont ->
                        val entry = WaitForChildEntry(target, cont)
                        val queue = waitForChildQueue.getOrPut(obj.id) { mutableListOf() }
                        queue.add(entry)
                        if (timeoutSec != null) {
                            scope.launch {
                                suspendCancellableCoroutine<Double> { tCont ->
                                    synchronized(sleepLock) {
                                        sleepQueue.add(WakeEntry(simTime + timeoutSec.coerceAtLeast(0.016), tCont))
                                    }
                                }
                                if (cont.isActive) {
                                    queue.remove(entry)
                                    cont.resume(obj.findFirstChild(target))
                                }
                            }
                        }
                    }
                }
                "FindFirstChildOfClass", "FindFirstChildWhichIsA" -> NativeFn { args ->
                    val targetCls = args.firstOrNull()?.toString() ?: ""
                    val rec = args.getOrNull(1) as? Boolean ?: false
                    val pool = if (rec) obj.getDescendants() else obj.children
                    pool.firstOrNull {
                        it.className.equals(targetCls, ignoreCase = true) ||
                            (targetCls == "BasePart" && it.isBasePart) ||
                            (targetCls == "GuiObject" && it.isGuiElement)
                    }
                }
                "FindFirstAncestor" -> NativeFn { args ->
                    obj.findFirstAncestor(args.firstOrNull()?.toString() ?: "")
                }
                "FindFirstAncestorOfClass", "FindFirstAncestorWhichIsA" -> NativeFn { args ->
                    obj.findFirstAncestorOfClass(args.firstOrNull()?.toString() ?: "")
                }
                "IsDescendantOf" -> NativeFn { args ->
                    obj.isDescendantOf(args.firstOrNull() as? RbxInstance)
                }
                "IsAncestorOf" -> NativeFn { args ->
                    (args.firstOrNull() as? RbxInstance)?.isDescendantOf(obj) == true
                }
                "IsA" -> NativeFn { args ->
                    val targetCls = args.firstOrNull()?.toString() ?: ""
                    obj.className.equals(targetCls, ignoreCase = true) ||
                        (targetCls == "BasePart" && obj.isBasePart) ||
                        (targetCls == "GuiObject" && obj.isGuiElement) ||
                        (targetCls == "PVInstance" && (obj.isBasePart || obj.className == "Model")) ||
                        (targetCls == "ValueBase" && obj.className in setOf(
                            "IntValue", "NumberValue", "StringValue", "BoolValue",
                            "ObjectValue", "Color3Value", "Vector3Value", "CFrameValue",
                            "BrickColorValue", "Int64Value", "RayValue"
                        )) ||
                        (targetCls == "Instance")
                }
                "GetChildren" -> NativeFn {
                    val tbl = mutableMapOf<Any?, Any?>()
                    obj.children.forEachIndexed { idx, c -> tbl[(idx + 1).toDouble()] = c }
                    tbl
                }
                "GetDescendants" -> NativeFn {
                    val tbl = mutableMapOf<Any?, Any?>()
                    obj.getDescendants().forEachIndexed { idx, c -> tbl[(idx + 1).toDouble()] = c }
                    tbl
                }
                "ClearAllChildren" -> NativeFn {
                    obj.children.toList().forEach { destroyRbxInstance(it) }
                    null
                }
                "Destroy" -> NativeFn {
                    destroyRbxInstance(obj)
                    null
                }
                else -> obj.findFirstChild(k)
                }
            }
            is RbxEnumItem -> when (k) {
                "Name" -> obj.name
                "Value" -> obj.value.toDouble()
                "EnumType" -> obj.enumType
                else -> null
            }
            is Enum<*> -> when (k) {
                "Name" -> obj.name
                "Value" -> when (obj) {
                    is RbxMaterial -> obj.enumValue.toDouble()
                    is PartShape -> obj.token.toDouble()
                    is NormalId -> obj.token.toDouble()
                    else -> obj.ordinal.toDouble()
                }
                else -> null
            }
            else -> null
        }
    }

    private fun destroyRbxInstance(obj: RbxInstance) {
        val wasGui = obj.isGuiElement || isDescendantOf(obj, playerGuiFolder)
        val oldParent = obj.parent
        oldParent?.children?.remove(obj)
        obj.parent = null
        if (place.allParts.remove(obj)) place.staticPhysicsRevision++
        place.constraints.remove(obj)
        place.beamsAndTrails.remove(obj)
        place.highlights.remove(obj)
        place.surfaceGuis.remove(obj)
        place.billboardGuis.remove(obj)
        place.sounds.remove(obj)
        place.audioListeners.remove(obj)
        place.audioEmitters.remove(obj)
        place.audioWires.remove(obj)
        val descendants = obj.getDescendants()
        for (d in descendants) {
            if (place.allParts.remove(d)) place.staticPhysicsRevision++
            place.constraints.remove(d)
            place.beamsAndTrails.remove(d)
            place.highlights.remove(d)
            place.surfaceGuis.remove(d)
            place.billboardGuis.remove(d)
            place.sounds.remove(d)
            place.audioListeners.remove(d)
            place.audioEmitters.remove(d)
            place.audioWires.remove(d)
        }
        if (oldParent != null) {
            dispatchSignalList(childRemovedListeners[oldParent.id], listOf(obj), oldParent.name)
            var anc: RbxInstance? = oldParent
            while (anc != null) {
                dispatchSignalList(descendantRemovingListeners[anc.id], listOf(obj), anc.name)
                anc = anc.parent
            }
        }
        dispatchSignalList(ancestryChangedListeners[obj.id], listOf(obj, null), obj.name)
        for (d in descendants) {
            dispatchSignalList(ancestryChangedListeners[d.id], listOf(obj, null), d.name)
        }
        if (wasGui) onGuiChanged()
    }

    private suspend fun setProperty(obj: Any?, key: Any?, value: Any?) {
        val k = key?.toString() ?: return
        if (obj is LuauSharedTable) {
            obj.set(key, value)
            return
        }
        when (obj) {
            is MutableMap<*, *> -> {
                if (obj in frozenTables) {
                    throw IllegalStateException("attempt to modify a readonly table")
                }
                val niMeta = metatables[obj]?.get("__newindex")
                if (niMeta != null && !obj.containsKey(key)) {
                    when (niMeta) {
                        is MutableMap<*, *> -> {
                            @Suppress("UNCHECKED_CAST")
                            (niMeta as MutableMap<Any?, Any?>)[key] = value
                        }
                        else -> callCallable(niMeta, listOf(obj, key, value))
                    }
                    return
                }
                @Suppress("UNCHECKED_CAST")
                (obj as MutableMap<Any?, Any?>)[key] = value
            }
            is RaycastParamsProxy -> when (k) {
                "FilterDescendantsInstances" -> {
                    obj.filterList.clear()
                    val tbl = value as? Map<*, *>
                    tbl?.values?.forEach { v -> if (v is RbxInstance) obj.filterList.add(v) }
                }
                "FilterType" -> {
                    val s = value?.toString() ?: "Exclude"
                    obj.isInclude = s.contains("Include", ignoreCase = true) || s.contains("White", ignoreCase = true)
                }
                "CollisionGroup" -> obj.collisionGroup = value?.toString() ?: "Default"
            }
            is OverlapParamsProxy -> when (k) {
                "FilterDescendantsInstances" -> {
                    obj.filterList.clear()
                    val tbl = value as? Map<*, *>
                    tbl?.values?.forEach { v -> if (v is RbxInstance) obj.filterList.add(v) }
                }
                "FilterType" -> {
                    val s = value?.toString() ?: "Exclude"
                    obj.isInclude = s.contains("Include", ignoreCase = true) || s.contains("White", ignoreCase = true)
                }
                "MaxParts" -> obj.maxParts = ((value as? Number)?.toInt() ?: 0).coerceAtLeast(0)
                "CollisionGroup" -> obj.collisionGroup = value?.toString() ?: "Default"
            }
            is CameraProxy -> when (k) {
                "CFrame" -> if (value is CFrame) obj.customCFrame = value
                "FieldOfView" -> obj.fieldOfView = ((value as? Number)?.toFloat() ?: 70f).coerceIn(10f, 120f)
            }
            is LightingServiceProxy -> when (k) {
                "ClockTime" -> place.lighting.clockTime = ((value as? Number)?.toFloat() ?: 14f) % 24f
                "Brightness" -> place.lighting.brightness = (value as? Number)?.toFloat() ?: 2f
                "FogStart" -> place.lighting.fogStart = (value as? Number)?.toFloat() ?: 200f
                "FogEnd" -> place.lighting.fogEnd = (value as? Number)?.toFloat() ?: 1200f
                "FogColor" -> if (value is Color3) place.lighting.fogColor = value
            }
            is MarketplaceServiceProxy -> when (k) {
                "ProcessReceipt" -> {
                    processReceiptHandler = { callArgs -> callCallable(value, callArgs) }
                }
            }
            is HumanoidProxy -> when (k) {
                "Health" -> physics.health = (value as? Number)?.toFloat() ?: 100f
                "WalkSpeed" -> physics.walkSpeed = (value as? Number)?.toFloat() ?: 18f
                "JumpPower" -> physics.jumpPower = (value as? Number)?.toFloat() ?: 52f
                "Sit" -> if (value == false) physics.standUp()
                "PlatformStand" -> physics.platformStand = (value as? Boolean) ?: false
                "RigType" -> when (value) {
                    is AvatarRigType -> physics.rigType = value
                    is String -> physics.rigType = if (value.contains("15")) AvatarRigType.R15 else AvatarRigType.R6
                }
            }
            is AnimationTrackProxy -> when (k) {
                "Looped" -> obj.state.looped = (value as? Boolean) ?: true
                "Priority" -> obj.state.priority = (value as? Number)?.toInt() ?: obj.state.priority
                "TimePosition" -> obj.state.timePosition = ((value as? Number)?.toFloat() ?: 0f).coerceIn(0f, obj.state.length)
            }
            is RbxInstance -> {
                if (obj === localCharHumanoid) {
                    var handledHum = true
                    when (k) {
                        "Health" -> physics.health = (value as? Number)?.toFloat() ?: 100f
                        "MaxHealth" -> physics.maxHealth = ((value as? Number)?.toFloat() ?: 100f).coerceAtLeast(1f)
                        "WalkSpeed" -> physics.walkSpeed = (value as? Number)?.toFloat() ?: 18f
                        "JumpPower" -> physics.jumpPower = (value as? Number)?.toFloat() ?: 52f
                        "Sit" -> if (value == false) physics.standUp()
                        "PlatformStand" -> physics.platformStand = (value as? Boolean) ?: false
                        "RigType" -> when (value) {
                            is AvatarRigType -> physics.rigType = value
                            is String -> physics.rigType = if (value.contains("15")) AvatarRigType.R15 else AvatarRigType.R6
                        }
                        else -> handledHum = false
                    }
                    if (handledHum) {
                        val propKey = "${obj.id}:$k"
                        if (propChangedListeners.containsKey(propKey)) {
                            dispatchSignalList(propChangedListeners[propKey], emptyList(), obj.name)
                        }
                        dispatchSignalList(instanceChangedListeners[obj.id], listOf(k), obj.name)
                        return
                    }
                }
                when (k) {
                    "Name" -> {
                        obj.name = value?.toString() ?: obj.name
                        syncLeaderstatsIfNeeded()
                    }
                    "Gravity" -> if (obj === place.workspace) {
                        place.gravity = ((value as? Number)?.toFloat() ?: 196.2f).coerceIn(0f, 1000f)
                    }
                    "FallenPartsDestroyHeight" -> if (obj === place.workspace) {
                        place.fallenPartsDestroyHeight = (value as? Number)?.toFloat() ?: -500f
                    }
                    "StreamingEnabled" -> if (obj === place.workspace) {
                        streamingEnabled = (value as? Boolean) ?: true
                    }
                    "StreamingMinRadius" -> if (obj === place.workspace) {
                        streamingMinRadius = ((value as? Number)?.toFloat() ?: 64f).coerceAtLeast(16f)
                    }
                    "StreamingTargetRadius" -> if (obj === place.workspace) {
                        streamingTargetRadius = ((value as? Number)?.toFloat() ?: 1024f).coerceAtLeast(64f)
                    }
                    "PrimaryPart" -> if (obj.className == "Model") {
                        obj.primaryPart = value as? RbxInstance
                    }
                    "WorldPivot" -> if (obj.className == "Model" && value is CFrame) {
                        obj.worldPivot = value
                    }
                    "PivotOffset" -> if (value is CFrame) obj.pivotOffset = value
                    "Value" -> {
                        if (obj.className == "KeyframeMarker") {
                            obj.markerValue = luaToString(value)
                        } else {
                            obj.valueData = value
                            syncLeaderstatsIfNeeded()
                        }
                    }
                    "OnServerInvoke" -> {
                        remoteServerInvokeHandlers[obj.id] = { callArgs -> callCallable(value, callArgs) }
                    }
                    "OnClientInvoke" -> {
                        remoteClientInvokeHandlers[obj.id] = { callArgs -> callCallable(value, callArgs) }
                    }
                    "OnInvoke" -> {
                        bindableInvokeHandlers[obj.id] = { callArgs -> callCallable(value, callArgs) }
                    }
                    "Parent" -> {
                        val p = value as? RbxInstance
                        if (p != null) {
                            attachInstanceToParent(obj, p)
                        } else {
                            val wasGui = obj.isGuiElement || isDescendantOf(obj, playerGuiFolder)
                            val oldParent = obj.parent
                            oldParent?.children?.remove(obj)
                            obj.parent = null
                            if (place.allParts.remove(obj)) place.staticPhysicsRevision++
                            place.constraints.remove(obj)
                            place.beamsAndTrails.remove(obj)
                            place.highlights.remove(obj)
                            place.surfaceGuis.remove(obj)
                            place.billboardGuis.remove(obj)
                            place.sounds.remove(obj)
                            place.audioListeners.remove(obj)
                            place.audioEmitters.remove(obj)
                            place.audioWires.remove(obj)
                            if (oldParent != null) {
                                dispatchSignalList(childRemovedListeners[oldParent.id], listOf(obj), oldParent.name)
                                var anc: RbxInstance? = oldParent
                                while (anc != null) {
                                    dispatchSignalList(descendantRemovingListeners[anc.id], listOf(obj), anc.name)
                                    anc = anc.parent
                                }
                            }
                            dispatchSignalList(ancestryChangedListeners[obj.id], listOf(obj, null), obj.name)
                            if (wasGui) onGuiChanged()
                            syncLeaderstatsIfNeeded()
                        }
                    }
                    "Position" -> if (obj.isGuiElement && value is UDim2) {
                        obj.guiPosition = value
                        onGuiChanged()
                    } else if (value is Vec3) {
                        obj.cframe = obj.cframe.copy(position = value)
                        if (obj.isBasePart && obj.anchored) place.staticPhysicsRevision++
                        if (obj === localCharHrp) {
                            physics.teleportAvatarTo(value)
                            syncLocalCharacterModel()
                        }
                    }
                    "CFrame" -> if (value is CFrame) {
                        obj.cframe = value
                        if (obj.isBasePart && obj.anchored) place.staticPhysicsRevision++
                        if (obj === localCharHrp) {
                            physics.teleportAvatarTo(value.position)
                            syncLocalCharacterModel()
                        }
                    }
                    "Orientation" -> if (value is Vec3) {
                        val cf = CFrame.fromOrientationYXZ(
                            Math.toRadians(value.x.toDouble()).toFloat(),
                            Math.toRadians(value.y.toDouble()).toFloat(),
                            Math.toRadians(value.z.toDouble()).toFloat()
                        )
                        obj.cframe = cf.copy(position = obj.cframe.position)
                        if (obj.isBasePart && obj.anchored) place.staticPhysicsRevision++
                    }
                    "Transform" -> if (value is CFrame) obj.motorTransform = value
                    "AnimationId" -> obj.animationId = value?.toString() ?: ""
                    "Time" -> obj.keyframeTime = ((value as? Number)?.toFloat() ?: 0f).coerceAtLeast(0f)
                    "Loop" -> obj.animLoop = (value as? Boolean) ?: true
                    "Priority" -> obj.animPriority = (value as? Number)?.toInt() ?: 2
                    "Weight" -> obj.poseWeight = ((value as? Number)?.toFloat() ?: 1f).coerceIn(0f, 10f)
                    "Throttle", "ThrottleFloat" -> obj.throttleFloat = ((value as? Number)?.toFloat() ?: 0f).coerceIn(-1f, 1f)
                    "Steer", "SteerFloat" -> obj.steerFloat = ((value as? Number)?.toFloat() ?: 0f).coerceIn(-1f, 1f)
                    "MaxSpeed" -> obj.maxSpeed = ((value as? Number)?.toFloat() ?: 25f).coerceIn(1f, 300f)
                    "Torque" -> obj.torque = ((value as? Number)?.toFloat() ?: 10f).coerceIn(0.1f, 500f)
                    "TurnSpeed" -> obj.turnSpeed = ((value as? Number)?.toFloat() ?: 1f).coerceIn(0.1f, 20f)
                    "MaxForce" -> when (value) {
                        is Vec3 -> obj.maxForce = value
                        is Number -> {
                            val f = value.toFloat()
                            obj.maxForce = Vec3(f, f, f)
                        }
                    }
                    "Size" -> when {
                        obj.isGuiElement && value is UDim2 -> {
                            obj.guiSize = value
                            onGuiChanged()
                        }
                        obj.className == "BlurEffect" -> {
                            obj.blurSize = ((value as? Number)?.toFloat() ?: 8f).coerceIn(0f, 32f)
                            if (obj.lightEnabled) place.lighting.blurSize = obj.blurSize
                        }
                        value is Vec3 -> {
                            obj.size = value
                            obj.cachedBoundingRadius = value.length() * 0.5f
                            if (obj.isBasePart && obj.anchored) place.staticPhysicsRevision++
                        }
                    }
                    "Velocity", "AssemblyLinearVelocity" -> if (value is Vec3) {
                        if (obj.className in setOf("LinearVelocity", "BodyVelocity")) {
                            obj.moverVelocity = value
                        } else {
                            obj.velocity = value
                        }
                    }
                    "RotVelocity", "AssemblyAngularVelocity" -> if (value is Vec3) obj.rotVelocity = value
                    "Part0" -> {
                        obj.part0 = value as? RbxInstance
                        obj.weldRelCFrame = null
                    }
                    "Part1" -> {
                        obj.part1 = value as? RbxInstance
                        obj.weldRelCFrame = null
                    }
                    "Attachment0" -> obj.attachment0 = value as? RbxInstance
                    "Attachment1" -> obj.attachment1 = value as? RbxInstance
                    "C0" -> if (value is CFrame) obj.c0 = value
                    "C1" -> if (value is CFrame) obj.c1 = value
                    "ActuatorType" -> obj.actuatorType = value?.toString() ?: "None"
                    "AngularVelocity" -> obj.angularVelocityScalar = (value as? Number)?.toFloat() ?: 0f
                    "Length" -> obj.ropeLength = ((value as? Number)?.toFloat() ?: 10f).coerceAtLeast(0.1f)
                    "Stiffness" -> obj.springStiffness = (value as? Number)?.toFloat() ?: 180f
                    "Damping" -> obj.springDamping = (value as? Number)?.toFloat() ?: 14f
                    "FreeLength" -> obj.springFreeLength = ((value as? Number)?.toFloat() ?: 6f).coerceAtLeast(0.1f)
                    "VectorVelocity" -> if (value is Vec3) obj.moverVelocity = value
                    "Force" -> if (value is Vec3) obj.moverForce = value
                    "Angle" -> obj.lightAngle = ((value as? Number)?.toFloat() ?: 90f).coerceIn(1f, 180f)
                    "Face" -> if (obj.className == "SurfaceGui") {
                        obj.surfaceFace = NormalId.fromAny(value)
                        onGuiChanged()
                    } else {
                        obj.lightFace = NormalId.fromAny(value)
                    }
                    "Density" -> {
                        val d = (value as? Number)?.toFloat() ?: 0.3f
                        when (obj.className) {
                            "Atmosphere" -> {
                                obj.atmoDensity = d.coerceIn(0f, 1f)
                                place.lighting.atmoDensity = obj.atmoDensity
                            }
                            "Clouds" -> {
                                obj.cloudsDensity = d.coerceIn(0f, 1f)
                                place.lighting.cloudsDensity = obj.cloudsDensity
                            }
                            else -> obj.density = d.coerceIn(0.05f, 100f)
                        }
                    }
                    "Cover" -> {
                        obj.cloudsCover = ((value as? Number)?.toFloat() ?: 0.5f).coerceIn(0f, 1f)
                        place.lighting.cloudsCover = obj.cloudsCover
                    }
                    "Offset" -> if (obj.className == "Atmosphere") {
                        obj.atmoOffset = ((value as? Number)?.toFloat() ?: 0.25f).coerceIn(0f, 1f)
                        place.lighting.atmoOffset = obj.atmoOffset
                    }
                    "Haze" -> {
                        obj.atmoHaze = ((value as? Number)?.toFloat() ?: 0f).coerceIn(0f, 10f)
                        place.lighting.atmoHaze = obj.atmoHaze
                    }
                    "Glare" -> {
                        obj.atmoGlare = ((value as? Number)?.toFloat() ?: 0f).coerceIn(0f, 10f)
                        place.lighting.atmoGlare = obj.atmoGlare
                    }
                    "Spread" -> {
                        obj.sunRaysSpread = ((value as? Number)?.toFloat() ?: 0.4f).coerceIn(0.05f, 1f)
                        place.lighting.sunRaysSpread = obj.sunRaysSpread
                    }
                    "FillColor" -> if (value is Color3) obj.highlightFillColor = value
                    "OutlineColor" -> if (value is Color3) obj.highlightOutlineColor = value
                    "FillTransparency" -> obj.highlightFillTransparency = ((value as? Number)?.toFloat() ?: 0.5f).coerceIn(0f, 1f)
                    "OutlineTransparency" -> obj.highlightOutlineTransparency = ((value as? Number)?.toFloat() ?: 0f).coerceIn(0f, 1f)
                    "Width0" -> obj.beamWidth0 = ((value as? Number)?.toFloat() ?: 1f).coerceIn(0.05f, 32f)
                    "Width1" -> obj.beamWidth1 = ((value as? Number)?.toFloat() ?: 1f).coerceIn(0.05f, 32f)
                    "Color", "BrickColor" -> when {
                        k == "BrickColor" -> {
                            obj.color = RbxBrickColor.fromAny(value).color
                        }
                        value is ColorSequence -> {
                            when (obj.className) {
                                "UIGradient" -> {
                                    obj.gradientColors = value.keypoints
                                    onGuiChanged()
                                }
                                "ParticleEmitter", "Beam", "Trail" -> obj.particleColor = value.firstColor()
                            }
                        }
                        value is Color3 -> when (obj.className) {
                            "UIGradient" -> {
                                obj.gradientColors = ColorSequence.single(value).keypoints
                                onGuiChanged()
                            }
                            "ParticleEmitter", "Beam", "Trail" -> obj.particleColor = value
                            "Atmosphere" -> {
                                obj.atmoColor = value
                                place.lighting.atmoColor = value
                            }
                            "Clouds" -> {
                                obj.cloudsColor = value
                                place.lighting.cloudsColor = value
                            }
                            else -> obj.color = value
                        }
                    }
                    "Material" -> when (value) {
                        is RbxMaterial -> obj.material = value
                        is String -> obj.material = RbxMaterial.fromName(value)
                    }
                    "Transparency" -> if (obj.className == "UIStroke") {
                        obj.strokeTransparency = ((value as? Number)?.toFloat() ?: 0f).coerceIn(0f, 1f)
                        onGuiChanged()
                    } else {
                        obj.transparency = ((value as? Number)?.toFloat() ?: 0f).coerceIn(0f, 1f)
                    }
                    "Thickness" -> {
                        obj.strokeThickness = ((value as? Number)?.toFloat() ?: 1.5f).coerceAtLeast(0f)
                        onGuiChanged()
                    }
                    "ApplyStrokeMode" -> {
                        obj.applyStrokeMode = value?.toString()?.substringAfterLast('.') ?: "Contextual"
                        onGuiChanged()
                    }
                    "CornerRadius" -> if (value is UDim) {
                        obj.cornerRadius = value
                        onGuiChanged()
                    }
                    "Reflectance" -> obj.reflectance = ((value as? Number)?.toFloat() ?: 0f).coerceIn(0f, 1f)
                    "Anchored" -> {
                        obj.anchored = (value as? Boolean) ?: true
                        if (obj.isBasePart) place.staticPhysicsRevision++
                    }
                    "CanCollide" -> {
                        obj.canCollide = (value as? Boolean) ?: true
                        if (obj.isBasePart) place.staticPhysicsRevision++
                    }
                    "CanTouch" -> obj.canTouch = (value as? Boolean) ?: true
                    "CanQuery" -> obj.canQuery = (value as? Boolean) ?: true
                    "CastShadow" -> obj.castShadow = (value as? Boolean) ?: true
                    "CollisionGroup" -> {
                        val g = value?.toString() ?: "Default"
                        place.registerCollisionGroup(g)
                        obj.collisionGroup = g
                    }
                    "MaxAngle" -> obj.upperAngle = ((value as? Number)?.toFloat() ?: 45f).coerceIn(0f, 180f)
                    "UpperAngle" -> obj.upperAngle = ((value as? Number)?.toFloat() ?: 45f).coerceIn(0f, 180f)
                    "LowerAngle" -> obj.lowerAngle = ((value as? Number)?.toFloat() ?: -45f).coerceIn(-180f, 0f)
                    "TwistLimitsEnabled" -> obj.limitsEnabled = (value as? Boolean) ?: false
                    "TwistLowerAngle" -> obj.lowerAngle = (value as? Number)?.toFloat() ?: -45f
                    "TwistUpperAngle" -> obj.upperAngle = (value as? Number)?.toFloat() ?: 45f
                    "LimitsEnabled" -> obj.limitsEnabled = (value as? Boolean) ?: false
                    "LowerLimit" -> obj.lowerLimit = (value as? Number)?.toFloat() ?: -5f
                    "UpperLimit" -> obj.upperLimit = (value as? Number)?.toFloat() ?: 5f
                    "TargetPosition" -> obj.targetPosition = (value as? Number)?.toFloat() ?: 0f
                    "TargetAngle" -> obj.targetAngle = (value as? Number)?.toFloat() ?: 0f
                    "RelativeTo" -> obj.relativeTo = value?.toString()?.substringAfterLast('.') ?: "Attachment0"
                    "ApplyAtCenterOfMass" -> obj.applyAtCenterOfMass = (value as? Boolean) ?: true
                    "Responsiveness" -> obj.responsiveness = ((value as? Number)?.toFloat() ?: 10f).coerceIn(0.1f, 200f)
                    "RigidityEnabled" -> obj.rigidityEnabled = (value as? Boolean) ?: false
                    "StudsPerTileU" -> obj.studsPerTileU = ((value as? Number)?.toFloat() ?: 4f).coerceAtLeast(0.05f)
                    "StudsPerTileV" -> obj.studsPerTileV = ((value as? Number)?.toFloat() ?: 4f).coerceAtLeast(0.05f)
                    "OffsetStudsU" -> obj.offsetStudsU = (value as? Number)?.toFloat() ?: 0f
                    "OffsetStudsV" -> obj.offsetStudsV = (value as? Number)?.toFloat() ?: 0f
                    "Texture" -> obj.textureId = value?.toString() ?: ""
                    "CurrentCamera" -> {
                        obj.currentCamera = value as? RbxInstance
                        onGuiChanged()
                    }
                    "Enabled" -> when {
                        obj.isGuiElement -> {
                            obj.guiEnabled = (value as? Boolean) ?: true
                            onGuiChanged()
                        }
                        obj.className in setOf("ParticleEmitter", "Beam", "Trail") -> obj.emitterEnabled = (value as? Boolean) ?: true
                        obj.className == "ProximityPrompt" -> obj.promptEnabled = (value as? Boolean) ?: true
                        obj.className in CONSTRAINT_CLASSES -> obj.constraintEnabled = (value as? Boolean) ?: true
                        obj.className == "ColorCorrectionEffect" -> {
                            val en = (value as? Boolean) ?: true
                            obj.lightEnabled = en
                            if (!en) {
                                place.lighting.tintColor = Color3.WHITE
                                place.lighting.saturation = 0f
                                place.lighting.contrast = 0f
                                place.lighting.colorBrightness = 0f
                            } else {
                                place.lighting.tintColor = obj.ccTintColor
                                place.lighting.saturation = obj.ccSaturation
                                place.lighting.contrast = obj.ccContrast
                                place.lighting.colorBrightness = obj.ccBrightness
                            }
                        }
                        obj.className == "BloomEffect" -> {
                            val en = (value as? Boolean) ?: true
                            obj.lightEnabled = en
                            place.lighting.bloomIntensity = if (en) obj.lightBrightness else 0f
                        }
                        obj.className == "BlurEffect" -> {
                            val en = (value as? Boolean) ?: true
                            obj.lightEnabled = en
                            place.lighting.blurSize = if (en) obj.blurSize else 0f
                        }
                        obj.className == "SunRaysEffect" -> {
                            val en = (value as? Boolean) ?: true
                            obj.lightEnabled = en
                            place.lighting.sunRaysIntensity = if (en) obj.sunRaysIntensity else 0f
                        }
                        obj.className == "DepthOfFieldEffect" -> {
                            val en = (value as? Boolean) ?: true
                            obj.lightEnabled = en
                            place.lighting.dofEnabled = en
                            place.lighting.dofFocusDistance = obj.dofFocusDistance
                            place.lighting.dofInFocusRadius = obj.dofInFocusRadius
                            place.lighting.dofFarIntensity = if (en) obj.dofFarIntensity else 0f
                            place.lighting.dofNearIntensity = if (en) obj.dofNearIntensity else 0f
                        }
                        obj.className == "Clouds" -> {
                            val en = (value as? Boolean) ?: true
                            obj.lightEnabled = en
                            obj.cloudsEnabled = en
                            place.lighting.cloudsEnabled = en
                        }
                        else -> obj.lightEnabled = (value as? Boolean) ?: true
                    }
                    "FocusDistance" -> if (obj.className == "DepthOfFieldEffect") {
                        obj.dofFocusDistance = ((value as? Number)?.toFloat() ?: 24f).coerceAtLeast(1f)
                        if (obj.lightEnabled) place.lighting.dofFocusDistance = obj.dofFocusDistance
                    }
                    "InFocusRadius" -> if (obj.className == "DepthOfFieldEffect") {
                        obj.dofInFocusRadius = ((value as? Number)?.toFloat() ?: 16f).coerceAtLeast(1f)
                        if (obj.lightEnabled) place.lighting.dofInFocusRadius = obj.dofInFocusRadius
                    }
                    "FarIntensity" -> if (obj.className == "DepthOfFieldEffect") {
                        obj.dofFarIntensity = ((value as? Number)?.toFloat() ?: 0.25f).coerceIn(0f, 1f)
                        if (obj.lightEnabled) place.lighting.dofFarIntensity = obj.dofFarIntensity
                    }
                    "NearIntensity" -> if (obj.className == "DepthOfFieldEffect") {
                        obj.dofNearIntensity = ((value as? Number)?.toFloat() ?: 0.1f).coerceIn(0f, 1f)
                        if (obj.lightEnabled) place.lighting.dofNearIntensity = obj.dofNearIntensity
                    }
                    "DepthMode" -> if (obj.className == "Highlight") {
                        val s = value?.toString() ?: "AlwaysOnTop"
                        obj.highlightAlwaysOnTop = !s.contains("Occluded", ignoreCase = true)
                    }
                    "Brightness" -> if (obj.className == "ColorCorrectionEffect") {
                        obj.ccBrightness = (value as? Number)?.toFloat() ?: 0f
                        if (obj.lightEnabled) place.lighting.colorBrightness = obj.ccBrightness
                    } else {
                        obj.lightBrightness = (value as? Number)?.toFloat() ?: 1f
                    }
                    "Intensity" -> when (obj.className) {
                        "BloomEffect" -> {
                            obj.lightBrightness = ((value as? Number)?.toFloat() ?: 0.4f).coerceIn(0f, 2f)
                            if (obj.lightEnabled) place.lighting.bloomIntensity = obj.lightBrightness
                        }
                        "SunRaysEffect" -> {
                            obj.sunRaysIntensity = ((value as? Number)?.toFloat() ?: 0.25f).coerceIn(0f, 2f)
                            if (obj.lightEnabled) place.lighting.sunRaysIntensity = obj.sunRaysIntensity
                        }
                    }
                    "TintColor" -> if (value is Color3) {
                        obj.ccTintColor = value
                        if (obj.className == "ColorCorrectionEffect" && obj.lightEnabled) {
                            place.lighting.tintColor = value
                        }
                    }
                    "Saturation" -> {
                        obj.ccSaturation = (value as? Number)?.toFloat() ?: 0f
                        if (obj.className == "ColorCorrectionEffect" && obj.lightEnabled) {
                            place.lighting.saturation = obj.ccSaturation
                        }
                    }
                    "Contrast" -> {
                        obj.ccContrast = (value as? Number)?.toFloat() ?: 0f
                        if (obj.className == "ColorCorrectionEffect" && obj.lightEnabled) {
                            place.lighting.contrast = obj.ccContrast
                        }
                    }
                    "Range" -> obj.lightRange = (value as? Number)?.toFloat() ?: 16f
                    "ActionText" -> obj.actionText = luaToString(value)
                    "ObjectText" -> obj.objectText = luaToString(value)
                    "HoldDuration" -> obj.holdDuration = ((value as? Number)?.toFloat() ?: 0f).coerceAtLeast(0f)
                    "MaxActivationDistance" -> {
                        val d = ((value as? Number)?.toFloat() ?: 10f).coerceAtLeast(1f)
                        if (obj.className == "ClickDetector") obj.clickMaxDistance = d else obj.maxActivationDistance = d
                    }
                    "Rate" -> obj.particleRate = ((value as? Number)?.toFloat() ?: 20f).coerceAtLeast(0f)
                    "Visible" -> {
                        obj.guiVisible = (value as? Boolean) ?: true
                        onGuiChanged()
                    }
                    "Text" -> {
                        obj.labelText = luaToString(value)
                        onGuiChanged()
                    }
                    "PlaceholderText" -> {
                        obj.placeholderText = luaToString(value)
                        onGuiChanged()
                    }
                    "TextEditable" -> obj.textEditable = (value as? Boolean) ?: true
                    "ClearTextOnFocus" -> obj.clearTextOnFocus = (value as? Boolean) ?: true
                    "LayoutOrder" -> {
                        obj.layoutOrder = (value as? Number)?.toInt() ?: 0
                        onGuiChanged()
                    }
                    "CanvasSize" -> if (obj.className == "SurfaceGui" && value is Vec2) {
                        obj.surfaceCanvasSize = value
                        onGuiChanged()
                    } else if (value is UDim2) {
                        obj.canvasSize = value
                        onGuiChanged()
                    }
                    "AutomaticCanvasSize" -> {
                        obj.automaticCanvasSize = when (value) {
                            is Number -> when (value.toInt()) { 1 -> "X"; 2 -> "Y"; 3 -> "XY"; else -> "None" }
                            else -> value?.toString()?.substringAfterLast('.') ?: "None"
                        }
                        onGuiChanged()
                    }
                    "CanvasPosition" -> if (value is Vec2) {
                        obj.canvasPosition = value
                        onGuiChanged()
                    }
                    "ScrollingEnabled" -> {
                        obj.scrollingEnabled = (value as? Boolean) ?: true
                        onGuiChanged()
                    }
                    "CellSize" -> if (value is UDim2) {
                        obj.cellSize = value
                        onGuiChanged()
                    }
                    "CellPadding" -> if (value is UDim2) {
                        obj.cellPadding = value
                        onGuiChanged()
                    }
                    "AspectRatio" -> {
                        obj.aspectRatio = ((value as? Number)?.toFloat() ?: 1f).coerceIn(0.05f, 20f)
                        onGuiChanged()
                    }
                    "AspectType" -> {
                        obj.aspectType = value?.toString()?.substringAfterLast('.') ?: "FitWithinMaxSize"
                        onGuiChanged()
                    }
                    "DominantAxis" -> {
                        obj.dominantAxis = value?.toString()?.substringAfterLast('.') ?: "Width"
                        onGuiChanged()
                    }
                    "MinSize" -> if (value is Vec2) {
                        obj.minSize = value
                        onGuiChanged()
                    }
                    "MaxSize" -> if (value is Vec2) {
                        obj.maxSize = value
                        onGuiChanged()
                    }
                    "FlexMode" -> {
                        obj.flexMode = value?.toString()?.substringAfterLast('.') ?: "None"
                        onGuiChanged()
                    }
                    "GrowRatio" -> {
                        obj.growRatio = ((value as? Number)?.toFloat() ?: 0f).coerceAtLeast(0f)
                        onGuiChanged()
                    }
                    "ShrinkRatio" -> {
                        obj.shrinkRatio = ((value as? Number)?.toFloat() ?: 0f).coerceAtLeast(0f)
                        onGuiChanged()
                    }
                    "Scale" -> {
                        obj.uiScale = ((value as? Number)?.toFloat() ?: 1f).coerceIn(0.05f, 10f)
                        onGuiChanged()
                    }
                    "Rotation" -> {
                        if (obj.isBasePart && value is Vec3) {
                            val cf = CFrame.fromAnglesXYZ(
                                Math.toRadians(value.x.toDouble()).toFloat(),
                                Math.toRadians(value.y.toDouble()).toFloat(),
                                Math.toRadians(value.z.toDouble()).toFloat()
                            )
                            obj.cframe = cf.copy(position = obj.cframe.position)
                        } else if (obj.className == "UIGradient") {
                            obj.gradientRotation = (value as? Number)?.toFloat() ?: 0f
                            onGuiChanged()
                        } else {
                            obj.guiRotation = (value as? Number)?.toFloat() ?: 0f
                            onGuiChanged()
                        }
                    }
                    "FillDirection" -> {
                        obj.fillDirectionVertical = when (value) {
                            is Number -> value.toInt() != 0
                            is String -> !value.equals("Horizontal", ignoreCase = true)
                            else -> true
                        }
                        onGuiChanged()
                    }
                    "PaddingTop" -> if (value is UDim) { obj.paddingTop = value; onGuiChanged() }
                    "PaddingBottom" -> if (value is UDim) { obj.paddingBottom = value; onGuiChanged() }
                    "PaddingLeft" -> if (value is UDim) { obj.paddingLeft = value; onGuiChanged() }
                    "PaddingRight" -> if (value is UDim) { obj.paddingRight = value; onGuiChanged() }
                    "BackgroundColor3" -> if (value is Color3) {
                        obj.backgroundColor = value
                        onGuiChanged()
                    }
                    "BackgroundTransparency" -> {
                        obj.backgroundTransparency = ((value as? Number)?.toFloat() ?: 0f).coerceIn(0f, 1f)
                        onGuiChanged()
                    }
                    "BorderColor3" -> if (value is Color3) {
                        obj.borderColor = value
                        onGuiChanged()
                    }
                    "TextColor3" -> if (value is Color3) {
                        obj.textColor = value
                        onGuiChanged()
                    }
                    "TextSize" -> {
                        obj.textSize = ((value as? Number)?.toFloat() ?: 14f).coerceIn(6f, 96f)
                        onGuiChanged()
                    }
                    "TextTransparency" -> {
                        obj.textTransparency = ((value as? Number)?.toFloat() ?: 0f).coerceIn(0f, 1f)
                        onGuiChanged()
                    }
                    "RichText" -> {
                        obj.richText = (value as? Boolean) ?: false
                        onGuiChanged()
                    }
                    "Image" -> {
                        obj.imageUrl = value?.toString() ?: ""
                        onGuiChanged()
                    }
                    "ImageColor3" -> if (value is Color3) {
                        obj.imageColor = value
                        onGuiChanged()
                    }
                    "ImageTransparency" -> {
                        obj.imageTransparency = ((value as? Number)?.toFloat() ?: 0f).coerceIn(0f, 1f)
                        onGuiChanged()
                    }
                    "ScaleType" -> {
                        obj.imageScaleType = when (value) {
                            is Number -> when (value.toInt()) {
                                1 -> "Slice"
                                2 -> "Tile"
                                3 -> "Fit"
                                4 -> "Crop"
                                else -> "Stretch"
                            }
                            else -> value?.toString()?.substringAfterLast('.') ?: "Stretch"
                        }
                        onGuiChanged()
                    }
                    "SliceCenter" -> if (value is RbxRect) {
                        obj.sliceCenter = value
                        onGuiChanged()
                    }
                    "SliceScale" -> {
                        obj.sliceScale = ((value as? Number)?.toFloat() ?: 1f).coerceIn(0.05f, 10f)
                        onGuiChanged()
                    }
                    "AnchorPoint" -> if (value is Vec2) {
                        obj.anchorPoint = value
                        onGuiChanged()
                    }
                    "ZIndex" -> {
                        obj.zIndex = (value as? Number)?.toInt() ?: 1
                        onGuiChanged()
                    }
                    "Adornee" -> {
                        obj.adornee = value as? RbxInstance
                        onGuiChanged()
                    }
                    "StudsOffset" -> if (value is Vec3) {
                        obj.studsOffset = value
                        onGuiChanged()
                    }
                    "SoundId" -> obj.soundId = value?.toString() ?: ""
                    "Volume" -> obj.soundVolume = ((value as? Number)?.toFloat() ?: 0.5f).coerceIn(0f, 4f)
                    "Looped" -> obj.soundLooped = (value as? Boolean) ?: false
                    "Playing" -> {
                        val play = (value as? Boolean) ?: false
                        if (play) {
                            if (audioEngine != null) audioEngine.playSoundNow(obj) else obj.soundPlaying = true
                        } else {
                            if (audioEngine != null) audioEngine.stopSound(obj) else obj.soundPlaying = false
                        }
                    }
                    "PlaybackSpeed" -> obj.soundPlaybackSpeed = ((value as? Number)?.toFloat() ?: 1f).coerceIn(0.25f, 4f)
                    "RollOffMaxDistance" -> obj.rollOffMaxDistance = ((value as? Number)?.toFloat() ?: 120f).coerceAtLeast(5f)
                    "LowGain" -> obj.eqLowGain = ((value as? Number)?.toFloat() ?: 0f).coerceIn(-30f, 12f)
                    "MidGain" -> obj.eqMidGain = ((value as? Number)?.toFloat() ?: 0f).coerceIn(-30f, 12f)
                    "HighGain" -> obj.eqHighGain = ((value as? Number)?.toFloat() ?: 0f).coerceIn(-30f, 12f)
                    "WetLevel" -> {
                        val w = (value as? Number)?.toFloat() ?: -6f
                        if (obj.className == "EchoSoundEffect" || obj.className == "AudioEcho") {
                            obj.echoWetLevel = w.coerceIn(-80f, 10f)
                        } else {
                            obj.reverbWetLevel = w.coerceIn(-80f, 0f)
                        }
                    }
                    "DryLevel" -> obj.echoDryLevel = ((value as? Number)?.toFloat() ?: 0f).coerceIn(-80f, 10f)
                    "DecayTime" -> obj.reverbDecayTime = ((value as? Number)?.toFloat() ?: 1.2f).coerceIn(0.1f, 8f)
                    "Threshold" -> obj.compressorThreshold = ((value as? Number)?.toFloat() ?: -18f).coerceIn(-60f, 0f)
                    "Ratio" -> obj.compressorRatio = ((value as? Number)?.toFloat() ?: 3f).coerceIn(1f, 20f)
                    "Level" -> obj.distortionLevel = ((value as? Number)?.toFloat() ?: 0.5f).coerceIn(0f, 1f)
                    "Delay" -> obj.echoDelay = ((value as? Number)?.toFloat() ?: 0.5f).coerceIn(0.01f, 5f)
                    "Feedback" -> obj.echoFeedback = ((value as? Number)?.toFloat() ?: 0.4f).coerceIn(0f, 0.95f)
                    "Frequency" -> obj.tremoloFrequency = ((value as? Number)?.toFloat() ?: 5f).coerceIn(0.1f, 20f)
                    "Depth" -> obj.tremoloDepth = ((value as? Number)?.toFloat() ?: 0.5f).coerceIn(0f, 1f)
                    "Octave" -> obj.pitchShiftOctave = ((value as? Number)?.toFloat() ?: 1f).coerceIn(0.5f, 2f)
                    "WaterColor" -> if (obj.className == "Terrain" && value is Color3) {
                        obj.attributes["WaterColor"] = value
                    }
                    "WaterTransparency" -> if (obj.className == "Terrain" && value is Number) {
                        obj.attributes["WaterTransparency"] = value.toDouble().coerceIn(0.0, 1.0)
                    }
                    "WaterWaveSize" -> if (obj.className == "Terrain" && value is Number) {
                        obj.attributes["WaterWaveSize"] = value.toDouble().coerceIn(0.0, 2.0)
                    }
                }
                val propKey = "${obj.id}:$k"
                if (propChangedListeners.containsKey(propKey)) {
                    dispatchSignalList(propChangedListeners[propKey], emptyList(), obj.name)
                }
                if (instanceChangedListeners.containsKey(obj.id)) {
                    val changedArg: Any? = if (k == "Value" && obj.className in setOf(
                            "IntValue", "NumberValue", "StringValue", "BoolValue",
                            "ObjectValue", "Color3Value", "Vector3Value", "CFrameValue",
                            "BrickColorValue", "Int64Value", "RayValue"
                        )
                    ) obj.valueData else k
                    dispatchSignalList(instanceChangedListeners[obj.id], listOf(changedArg), obj.name)
                }
            }
        }
    }

    private fun luaToString(v: Any?): String = when (v) {
        null -> "nil"
        is MultiReturn -> luaToString(v.values.firstOrNull())
        is Double -> if (v % 1.0 == 0.0 && abs(v) < 1e12) v.toLong().toString() else v.toString()
        is Vec3 -> "${v.x}, ${v.y}, ${v.z}"
        is Color3 -> "${(v.r * 255).toInt()}, ${(v.g * 255).toInt()}, ${(v.b * 255).toInt()}"
        is RbxInstance -> v.name
        else -> v.toString()
    }

    private suspend fun luaToStringMeta(v: Any?): String {
        if (v != null) {
            val fn = metatables[v]?.get("__tostring")
            if (fn != null) return callCallable(fn, listOf(v))?.toString() ?: ""
        }
        return luaToString(v)
    }

    // ---- AST & Evaluator ----

    private class BreakException : RuntimeException()
    private class ContinueException : RuntimeException()
    private class ReturnException(val value: Any?) : RuntimeException()

    private sealed interface Stmt {
        data object NoOp : Stmt
        data class DoBlock(val body: List<Stmt>) : Stmt
        data class LocalAssign(val names: List<String>, val values: List<Expr>) : Stmt
        data class Assign(val targets: List<Expr>, val values: List<Expr>) : Stmt
        data class CompoundAssign(val target: Expr, val op: String, val value: Expr) : Stmt
        data class ExprStmt(val expr: Expr) : Stmt
        data class If(val branches: List<Pair<Expr, List<Stmt>>>, val elseBody: List<Stmt>?) : Stmt
        data class While(val cond: Expr, val body: List<Stmt>) : Stmt
        data class RepeatUntil(val body: List<Stmt>, val cond: Expr) : Stmt
        data class ForNum(val varName: String, val start: Expr, val stop: Expr, val step: Expr?, val body: List<Stmt>) : Stmt
        data class ForIn(val vars: List<String>, val iterExprs: List<Expr>, val body: List<Stmt>) : Stmt
        data class FuncDef(val target: Expr, val params: List<String>, val hasVarargs: Boolean, val body: List<Stmt>, val isLocal: Boolean) : Stmt
        data class Return(val exprs: List<Expr>) : Stmt
        data object Break : Stmt
        data object Continue : Stmt
    }

    private sealed interface Expr {
        data class Lit(val value: Any?) : Expr
        data class Ident(val name: String) : Expr
        data object Varargs : Expr
        data class TableLit(val entries: List<Pair<Expr?, Expr>>) : Expr
        data class Field(val obj: Expr, val name: String) : Expr
        data class Index(val obj: Expr, val index: Expr) : Expr
        data class Call(val fn: Expr, val args: List<Expr>) : Expr
        data class MethodCall(val obj: Expr, val name: String, val args: List<Expr>) : Expr
        data class Binary(val op: String, val left: Expr, val right: Expr) : Expr
        data class Unary(val op: String, val expr: Expr) : Expr
        data class Lambda(val params: List<String>, val hasVarargs: Boolean, val body: List<Stmt>) : Expr
        data class IfExpr(val branches: List<Pair<Expr, Expr>>, val elseExpr: Expr) : Expr
        data class InterpString(val parts: List<Expr>) : Expr
    }

    private fun ensureTerrainInstance(): RbxInstance {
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

    private fun spawnTerrainVolume(terrain: RbxInstance, method: String, args: List<Any?>) {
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
                // FillBlock / FillRegion
                val regionArg = args.getOrNull(0)
                if (method == "FillRegion" && regionArg is Map<*, *>) {
                    val minV = regionArg["Min"] as? Vec3 ?: Vec3.ZERO
                    val maxV = regionArg["Max"] as? Vec3 ?: Vec3(8f, 4f, 8f)
                    cf = CFrame.fromTranslation((minV.x + maxV.x) * 0.5f, (minV.y + maxV.y) * 0.5f, (minV.z + maxV.z) * 0.5f)
                    sz = Vec3(abs(maxV.x - minV.x), abs(maxV.y - minV.y), abs(maxV.z - minV.z))
                    val res = (args.getOrNull(1) as? Number)?.toFloat() ?: 4f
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
        // Lightweight non-colliding/invisible marker so Terrain:GetChildren() stays compatible with place scripts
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

    private fun readTerrainVoxels(args: List<Any?>): MultiReturn {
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

    private fun writeTerrainVoxels(args: List<Any?>) {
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

    private suspend fun performHttpAsync(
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

    private suspend fun tickBudget(allowPreempt: Boolean = true) {
        opsBudget++
        sliceOps++
        if (allowPreempt && sliceOps >= 40_000 && coroutineStack.isEmpty()) {
            sliceOps = 0
            if (parallelDepth > 0) {
                kotlinx.coroutines.yield()
            } else {
                suspendCancellableCoroutine<Double> { cont ->
                    synchronized(sleepLock) {
                        sleepQueue.add(WakeEntry(simTime + 0.001, cont))
                    }
                }
            }
            return
        }
        if (opsBudget > 2_500_000) {
            throw IllegalStateException("Script execution budget exceeded")
        }
    }

    private fun unpackValues(exprs: List<Any?>): List<Any?> {
        if (exprs.isEmpty()) return emptyList()
        val out = mutableListOf<Any?>()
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

    private suspend fun evalBlock(stmts: List<Stmt>, env: Env) {
        for (s in stmts) {
            tickBudget(allowPreempt = false)
            when (s) {
                is Stmt.NoOp -> {}
                is Stmt.DoBlock -> evalBlock(s.body, Env(env))
                is Stmt.LocalAssign -> {
                    val vals = unpackValues(s.values.map { evalExpr(it, env) })
                    for (i in s.names.indices) {
                        env.defineLocal(s.names[i], vals.getOrNull(i))
                    }
                }
                is Stmt.Assign -> {
                    val vals = unpackValues(s.values.map { evalExpr(it, env) })
                    for (i in s.targets.indices) {
                        assignTarget(s.targets[i], vals.getOrNull(i), env)
                    }
                }
                is Stmt.CompoundAssign -> {
                    when (val tgt = s.target) {
                        is Expr.Field -> {
                            val baseObj = evalExpr(tgt.obj, env)
                            val cur = getProperty(baseObj, tgt.name)
                            val rhs = evalExpr(s.value, env)
                            setProperty(baseObj, tgt.name, evalBinary(s.op, cur, rhs))
                        }
                        is Expr.Index -> {
                            val baseObj = evalExpr(tgt.obj, env)
                            val idxVal = evalExpr(tgt.index, env)
                            val cur = getProperty(baseObj, idxVal)
                            val rhs = evalExpr(s.value, env)
                            setProperty(baseObj, idxVal, evalBinary(s.op, cur, rhs))
                        }
                        else -> {
                            val cur = evalExpr(tgt, env)
                            val rhs = evalExpr(s.value, env)
                            assignTarget(tgt, evalBinary(s.op, cur, rhs), env)
                        }
                    }
                }
                is Stmt.ExprStmt -> evalExpr(s.expr, env)
                is Stmt.If -> {
                    var matched = false
                    for ((cond, body) in s.branches) {
                        if (isTruthy(evalExpr(cond, env))) {
                            evalBlock(body, Env(env))
                            matched = true
                            break
                        }
                    }
                    if (!matched && s.elseBody != null) {
                        evalBlock(s.elseBody, Env(env))
                    }
                }
                is Stmt.While -> {
                    while (isTruthy(evalExpr(s.cond, env))) {
                        tickBudget(allowPreempt = true)
                        try {
                            evalBlock(s.body, Env(env))
                        } catch (_: ContinueException) {
                            continue
                        } catch (_: BreakException) {
                            break
                        }
                    }
                }
                is Stmt.RepeatUntil -> {
                    do {
                        tickBudget(allowPreempt = true)
                        val loopEnv = Env(env)
                        try {
                            evalBlock(s.body, loopEnv)
                        } catch (_: ContinueException) {
                            // still evaluate until condition in loopEnv
                        } catch (_: BreakException) {
                            break
                        }
                    } while (!isTruthy(evalExpr(s.cond, loopEnv)))
                }
                is Stmt.ForNum -> {
                    val start = (evalExpr(s.start, env) as? Number)?.toDouble() ?: 0.0
                    val stop = (evalExpr(s.stop, env) as? Number)?.toDouble() ?: 0.0
                    val step = (s.step?.let { evalExpr(it, env) } as? Number)?.toDouble() ?: 1.0
                    var i = start
                    while ((step > 0 && i <= stop) || (step < 0 && i >= stop)) {
                        tickBudget(allowPreempt = true)
                        val loopEnv = Env(env)
                        loopEnv.defineLocal(s.varName, i)
                        try {
                            evalBlock(s.body, loopEnv)
                        } catch (_: ContinueException) {
                            // proceed to increment
                        } catch (_: BreakException) {
                            break
                        }
                        i += step
                    }
                }
                is Stmt.ForIn -> {
                    var evaled = unpackValues(s.iterExprs.map { evalExpr(it, env) })
                    var iter = evaled.getOrNull(0)
                    val iterMeta = if (iter != null) metatables[iter]?.get("__iter") else null
                    if (iterMeta != null) {
                        val metaRes = callCallable(iterMeta, listOf(iter))
                        evaled = if (metaRes is MultiReturn) metaRes.values else listOf(metaRes)
                        iter = evaled.getOrNull(0)
                    }
                    if (iter is Map<*, *>) {
                        // Luau generalized table iteration
                        for ((k, v) in iter.entries.toList()) {
                            tickBudget(allowPreempt = true)
                            val loopEnv = Env(env)
                            if (s.vars.isNotEmpty()) loopEnv.defineLocal(s.vars[0], k)
                            if (s.vars.size > 1) loopEnv.defineLocal(s.vars[1], v)
                            try {
                                evalBlock(s.body, loopEnv)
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
                            val loopEnv = Env(env)
                            for (idx in s.vars.indices) {
                                loopEnv.defineLocal(s.vars[idx], pair.getOrNull(idx))
                            }
                            try {
                                evalBlock(s.body, loopEnv)
                            } catch (_: ContinueException) {
                                continue
                            } catch (_: BreakException) {
                                break
                            }
                        }
                    }
                }
                is Stmt.FuncDef -> {
                    val fn = ScriptFn(s.params, s.hasVarargs, s.body, env)
                    if (s.isLocal && s.target is Expr.Ident) {
                        env.defineLocal(s.target.name, fn)
                    } else {
                        assignTarget(s.target, fn, env)
                    }
                }
                is Stmt.Return -> {
                    if (s.exprs.isEmpty()) throw ReturnException(null)
                    val evaled = unpackValues(s.exprs.map { evalExpr(it, env) })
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
        }
    }

    private suspend fun assignTarget(target: Expr, value: Any?, env: Env) {
        when (target) {
            is Expr.Ident -> env.set(target.name, value)
            is Expr.Field -> setProperty(evalExpr(target.obj, env), target.name, value)
            is Expr.Index -> setProperty(evalExpr(target.obj, env), evalExpr(target.index, env), value)
            else -> {}
        }
    }

    private suspend fun evalExpr(expr: Expr, env: Env): Any? {
        tickBudget(allowPreempt = false)
        return when (expr) {
            is Expr.Lit -> expr.value
            is Expr.Ident -> env.get(expr.name)
            is Expr.Varargs -> {
                val va = env.lookupVarargs()
                when (va.size) {
                    0 -> null
                    1 -> va[0]
                    else -> MultiReturn(va)
                }
            }
            is Expr.Lambda -> ScriptFn(expr.params, expr.hasVarargs, expr.body, env)
            is Expr.TableLit -> {
                val map = mutableMapOf<Any?, Any?>()
                var arrIdx = 1
                for (i in expr.entries.indices) {
                    val (kExpr, vExpr) = expr.entries[i]
                    val v = evalExpr(vExpr, env)
                    if (kExpr == null) {
                        if (i == expr.entries.lastIndex && v is MultiReturn) {
                            for (item in v.values) {
                                map[(arrIdx++).toDouble()] = item
                            }
                        } else {
                            map[(arrIdx++).toDouble()] = if (v is MultiReturn) v.values.firstOrNull() else v
                        }
                    } else {
                        map[evalExpr(kExpr, env)] = if (v is MultiReturn) v.values.firstOrNull() else v
                    }
                }
                map
            }
            is Expr.Field -> getProperty(evalExpr(expr.obj, env), expr.name)
            is Expr.Index -> getProperty(evalExpr(expr.obj, env), evalExpr(expr.index, env))
            is Expr.Call -> {
                val fn = evalExpr(expr.fn, env)
                val args = unpackValues(expr.args.map { evalExpr(it, env) })
                callCallable(fn, args)
            }
            is Expr.MethodCall -> {
                val obj = evalExpr(expr.obj, env)
                val fn = getProperty(obj, expr.name)
                val args = unpackValues(expr.args.map { evalExpr(it, env) })
                if (fn is ScriptFn || (fn is Map<*, *> && metatables[fn]?.get("__call") != null)) {
                    callCallable(fn, listOf(obj) + args)
                } else {
                    callCallable(fn, args)
                }
            }
            is Expr.IfExpr -> {
                for ((cond, valExpr) in expr.branches) {
                    if (isTruthy(evalExpr(cond, env))) return evalExpr(valExpr, env)
                }
                evalExpr(expr.elseExpr, env)
            }
            is Expr.InterpString -> buildString {
                for (part in expr.parts) {
                    append(luaToStringMeta(evalExpr(part, env)))
                }
            }
            is Expr.Unary -> {
                val v = evalExpr(expr.expr, env)
                when (expr.op) {
                    "-" -> {
                        val unm = metatables[v]?.get("__unm")
                        if (unm != null) callCallable(unm, listOf(v))
                        else when (v) {
                            is Number -> -v.toDouble()
                            is Vec3 -> -v
                            else -> 0.0
                        }
                    }
                    "not" -> !isTruthy(v)
                    "#" -> {
                        val lenFn = metatables[v]?.get("__len")
                        if (lenFn != null) callCallable(lenFn, listOf(v))
                        else when (v) {
                            is String -> v.length.toDouble()
                            is Map<*, *> -> luaArrayLen(v).toDouble()
                            is LuauBuffer -> v.size.toDouble()
                            else -> 0.0
                        }
                    }
                    else -> v
                }
            }
            is Expr.Binary -> {
                if (expr.op == "and") {
                    val l = evalExpr(expr.left, env)
                    return if (!isTruthy(l)) l else evalExpr(expr.right, env)
                }
                if (expr.op == "or") {
                    val l = evalExpr(expr.left, env)
                    return if (isTruthy(l)) l else evalExpr(expr.right, env)
                }
                val l = evalExpr(expr.left, env)
                val r = evalExpr(expr.right, env)
                evalBinary(expr.op, l, r)
            }
        }
    }

    private suspend fun evalBinary(op: String, l: Any?, r: Any?): Any? {
        val metaOp = when (op) {
            "+" -> "__add"
            "-" -> "__sub"
            "*" -> "__mul"
            "/" -> "__div"
            "//" -> "__idiv"
            "%" -> "__mod"
            "^" -> "__pow"
            ".." -> "__concat"
            else -> null
        }
        if (metaOp != null && (l != null || r != null)) {
            val metaFn = (l?.let { metatables[it]?.get(metaOp) }) ?: (r?.let { metatables[it]?.get(metaOp) })
            if (metaFn != null) return callCallable(metaFn, listOf(l, r))
        }
        if (op == "==" || op == "~=") {
            val eqFn = if (l is Map<*, *> && r is Map<*, *>) {
                metatables[l]?.get("__eq") ?: metatables[r]?.get("__eq")
            } else null
            val eqRes = if (eqFn != null) isTruthy(callCallable(eqFn, listOf(l, r))) else (l == r)
            return if (op == "==") eqRes else !eqRes
        }
        if (op in setOf("<", "<=", ">", ">=")) {
            val swap = op == ">" || op == ">="
            val lhs = if (swap) r else l
            val rhs = if (swap) l else r
            val metaKey = if (op == "<" || op == ">") "__lt" else "__le"
            val mFn = (lhs?.let { metatables[it]?.get(metaKey) }) ?: (rhs?.let { metatables[it]?.get(metaKey) })
            if (mFn != null) return isTruthy(callCallable(mFn, listOf(lhs, rhs)))
            if (lhs is String && rhs is String) {
                val cmp = lhs.compareTo(rhs)
                return if (op == "<" || op == ">") cmp < 0 else cmp <= 0
            }
            val a = (lhs as? Number)?.toDouble() ?: 0.0
            val b = (rhs as? Number)?.toDouble() ?: 0.0
            return if (op == "<" || op == ">") a < b else a <= b
        }
        return when (op) {
            "+" -> when {
                l is Number && r is Number -> l.toDouble() + r.toDouble()
                l is Vec3 && r is Vec3 -> l + r
                l is Vec2 && r is Vec2 -> l + r
                l is UDim2 && r is UDim2 -> l + r
                l is UDim && r is UDim -> UDim(l.scale + r.scale, l.offset + r.offset)
                l is CFrame && r is Vec3 -> l.copy(position = l.position + r)
                else -> 0.0
            }
            "-" -> when {
                l is Number && r is Number -> l.toDouble() - r.toDouble()
                l is Vec3 && r is Vec3 -> l - r
                l is Vec2 && r is Vec2 -> l - r
                l is UDim2 && r is UDim2 -> l - r
                l is UDim && r is UDim -> UDim(l.scale - r.scale, l.offset - r.offset)
                l is CFrame && r is Vec3 -> l.copy(position = l.position - r)
                else -> 0.0
            }
            "*" -> when {
                l is Number && r is Number -> l.toDouble() * r.toDouble()
                l is Vec3 && r is Number -> l * r.toFloat()
                l is Number && r is Vec3 -> r * l.toFloat()
                l is Vec2 && r is Number -> l * r.toFloat()
                l is Number && r is Vec2 -> r * l.toFloat()
                l is CFrame && r is CFrame -> l * r
                l is CFrame && r is Vec3 -> l.pointToWorldSpace(r)
                else -> 0.0
            }
            "/" -> when {
                l is Number && r is Number -> {
                    val d = r.toDouble()
                    if (d == 0.0) 0.0 else l.toDouble() / d
                }
                l is Vec3 && r is Number -> l / r.toFloat()
                else -> 0.0
            }
            "//" -> {
                val a = (l as? Number)?.toDouble() ?: 0.0
                val b = (r as? Number)?.toDouble() ?: 1.0
                if (b == 0.0) 0.0 else floor(a / b)
            }
            "%" -> {
                val a = (l as? Number)?.toDouble() ?: 0.0
                val b = (r as? Number)?.toDouble() ?: 1.0
                if (b == 0.0) 0.0 else a % b
            }
            "^" -> ((l as? Number)?.toDouble() ?: 0.0).pow((r as? Number)?.toDouble() ?: 1.0)
            ".." -> luaToStringMeta(l) + luaToStringMeta(r)
            else -> null
        }
    }

    private fun isTruthy(v: Any?): Boolean = v != null && v != false

    // ---- Lexer & Recursive Descent Parser ----

    private enum class TokType {
        IDENT, NUMBER, STRING, INTERP, OP, PUNCT, EOF
    }

    private data class Token(
        val type: TokType,
        val text: String,
        val interpSegs: List<Pair<Boolean, String>> = emptyList()
    )

    private class Lexer(private val src: String) {
        private var pos = 0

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
            return if (endIdx >= 0) {
                pos = endIdx + closeMarker.length
                src.substring(p, endIdx)
            } else {
                pos = src.length
                src.substring(p)
            }
        }

        private fun appendEscapedChar(sb: StringBuilder) {
            pos++ // skip '\\' and point at escape specifier
            if (pos >= src.length) return
            when (src[pos]) {
                'n' -> sb.append('\n')
                't' -> sb.append('\t')
                'r' -> sb.append('\r')
                'a' -> sb.append('\u0007')
                'b' -> sb.append('\b')
                'f' -> sb.append('\u000C')
                '\n' -> sb.append('\n')
                'z' -> {
                    while (pos + 1 < src.length && src[pos + 1].isWhitespace()) pos++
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
                    pos++; continue
                }
                // Comments (single-line & multiline --[=[ ... ]=])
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
                // Long bracket strings [[...]] / [=[...]=]
                if (c == '[') {
                    val eqCount = matchLongBracketOpen(pos)
                    if (eqCount != null) {
                        out.add(Token(TokType.STRING, readLongBracket(pos, eqCount)))
                        continue
                    }
                }
                // Backtick interpolated strings `Hello {name}`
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
                            pos++ // '{'
                            val codeStart = pos
                            var depth = 1
                            var inQ: Char? = null
                            while (pos < src.length && depth > 0) {
                                val ch = src[pos]
                                if (inQ != null) {
                                    if (ch == '\\' && pos + 1 < src.length) pos++
                                    else if (ch == inQ) inQ = null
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
                            sb.append(src[pos])
                            pos++
                        }
                    }
                    if (pos < src.length && src[pos] == '`') pos++
                    if (sb.isNotEmpty()) segs.add(false to sb.toString())
                    out.add(Token(TokType.INTERP, "", segs))
                    continue
                }
                // Quoted Strings
                if (c == '"' || c == '\'') {
                    val quote = c
                    pos++
                    val sb = StringBuilder()
                    while (pos < src.length && src[pos] != quote) {
                        if (src[pos] == '\\' && pos + 1 < src.length) {
                            appendEscapedChar(sb)
                        } else {
                            sb.append(src[pos])
                            pos++
                        }
                    }
                    if (pos < src.length) pos++
                    out.add(Token(TokType.STRING, sb.toString()))
                    continue
                }
                // Numbers (decimal, underscore, scientific, 0x hex, 0b binary)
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
                    out.add(Token(TokType.NUMBER, src.substring(start, pos).replace("_", "")))
                    continue
                }
                // Identifiers & Keywords
                if (c.isLetter() || c == '_') {
                    val start = pos
                    while (pos < src.length && (src[pos].isLetterOrDigit() || src[pos] == '_')) pos++
                    out.add(Token(TokType.IDENT, src.substring(start, pos)))
                    continue
                }
                // Three-char operators
                val three = if (pos + 2 < src.length) src.substring(pos, pos + 3) else ""
                if (three in THREE_CHAR_OPS) {
                    out.add(Token(TokType.OP, three))
                    pos += 3
                    continue
                }
                // Two-char operators
                val two = if (pos + 1 < src.length) src.substring(pos, pos + 2) else ""
                if (two in TWO_CHAR_OPS) {
                    out.add(Token(TokType.OP, two))
                    pos += 2
                    continue
                }
                if (c in SINGLE_CHAR_OPS) {
                    out.add(Token(TokType.OP, c.toString()))
                    pos++
                    continue
                }
                out.add(Token(TokType.PUNCT, c.toString()))
                pos++
            }
            out.add(Token(TokType.EOF, ""))
            return out
        }
    }

    private data class FuncBody(val params: List<String>, val hasVarargs: Boolean, val body: List<Stmt>)

    private class Parser(private val tokens: List<Token>) {
        private var idx = 0

        private fun peek(offset: Int = 0): Token = tokens.getOrElse(idx + offset) { tokens.last() }
        private fun next(): Token = tokens[idx++].also { if (idx > tokens.size) idx = tokens.size }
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
                stmts.add(parseStatement())
            }
            return stmts
        }

        private fun parseStatement(): Stmt {
            val t = peek()
            return when {
                t.isSym("export") && peek(1).isSym("type") -> {
                    next(); next()
                    if (peek().type == TokType.IDENT) next()
                    skipGenericParams()
                    if (match("=")) skipTypeExpr()
                    Stmt.NoOp
                }
                t.isSym("type") && peek(1).type == TokType.IDENT && !peek(1).isSymIn(setOf("and", "or", "then", "do", "end")) -> {
                    next()
                    next()
                    skipGenericParams()
                    if (match("=")) skipTypeExpr()
                    Stmt.NoOp
                }
                t.isSym("local") -> {
                    next()
                    if (match("function")) {
                        val name = next().text
                        skipGenericParams()
                        val fb = parseFuncBody()
                        Stmt.FuncDef(Expr.Ident(name), fb.params, fb.hasVarargs, fb.body, isLocal = true)
                    } else {
                        val names = mutableListOf(parseTypedVarName())
                        while (match(",")) names.add(parseTypedVarName())
                        val vals = if (match("=")) parseExprList() else emptyList()
                        Stmt.LocalAssign(names, vals)
                    }
                }
                t.isSym("function") -> {
                    next()
                    var target: Expr = Expr.Ident(next().text)
                    var hasColon = false
                    while (true) {
                        if (match(".")) {
                            target = Expr.Field(target, next().text)
                        } else if (match(":")) {
                            hasColon = true
                            target = Expr.Field(target, next().text)
                        } else break
                    }
                    skipGenericParams()
                    val fb = parseFuncBody()
                    val params = if (hasColon) listOf("self") + fb.params else fb.params
                    Stmt.FuncDef(target, params, fb.hasVarargs, fb.body, isLocal = false)
                }
                t.isSym("do") -> {
                    next()
                    val body = parseBlock(setOf("end"))
                    match("end")
                    Stmt.DoBlock(body)
                }
                t.isSym("if") -> {
                    next()
                    val branches = mutableListOf<Pair<Expr, List<Stmt>>>()
                    val cond = parseExpr()
                    match("then")
                    branches.add(cond to parseBlock(setOf("elseif", "else", "end")))
                    while (match("elseif")) {
                        val ec = parseExpr()
                        match("then")
                        branches.add(ec to parseBlock(setOf("elseif", "else", "end")))
                    }
                    val elseBody = if (match("else")) parseBlock(setOf("end")) else null
                    match("end")
                    Stmt.If(branches, elseBody)
                }
                t.isSym("while") -> {
                    next()
                    val cond = parseExpr()
                    match("do")
                    val body = parseBlock(setOf("end"))
                    match("end")
                    Stmt.While(cond, body)
                }
                t.isSym("repeat") -> {
                    next()
                    val body = parseBlock(setOf("until"))
                    match("until")
                    val cond = parseExpr()
                    Stmt.RepeatUntil(body, cond)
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
                        Stmt.ForNum(firstVar, start, stop, step, body)
                    } else {
                        val vars = mutableListOf(firstVar)
                        while (match(",")) vars.add(parseTypedVarName())
                        match("in")
                        val iterExprs = parseExprList()
                        match("do")
                        val body = parseBlock(setOf("end"))
                        match("end")
                        Stmt.ForIn(vars, iterExprs, body)
                    }
                }
                t.isSym("return") -> {
                    next()
                    val exprs = if (peek().isSymIn(setOf("end", "else", "elseif", "until", ";")) || peek().type == TokType.EOF) {
                        emptyList()
                    } else {
                        parseExprList()
                    }
                    Stmt.Return(exprs)
                }
                t.isSym("break") -> {
                    next()
                    Stmt.Break
                }
                t.isSym("continue") && !peek(1).isSymIn(
                    setOf("=", ",", ".", ":", "[", "(", "+=", "-=", "*=", "/=", "//=", "..=", "%=", "^=")
                ) -> {
                    next()
                    Stmt.Continue
                }
                else -> {
                    val expr = parseSuffixedExpr()
                    val opTok = peek()
                    when {
                        opTok.isSym("=") -> {
                            next()
                            Stmt.Assign(listOf(expr), parseExprList())
                        }
                        opTok.isSym(",") -> {
                            val targets = mutableListOf(expr)
                            while (match(",")) targets.add(parseSuffixedExpr())
                            match("=")
                            Stmt.Assign(targets, parseExprList())
                        }
                        opTok.isSymIn(setOf("+=", "-=", "*=", "/=", "//=", "..=", "%=", "^=")) -> {
                            val tok = next().text
                            val op = tok.dropLast(1)
                            Stmt.CompoundAssign(expr, op, parseExpr())
                        }
                        else -> Stmt.ExprStmt(expr)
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
            if (peek().isSym("if")) {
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
                return Expr.IfExpr(branches, ve)
            }
            return parseOr()
        }

        private fun parseOr(): Expr {
            var left = parseAnd()
            while (match("or")) left = Expr.Binary("or", left, parseAnd())
            return left
        }

        private fun parseAnd(): Expr {
            var left = parseCompare()
            while (match("and")) left = Expr.Binary("and", left, parseCompare())
            return left
        }

        private fun parseCompare(): Expr {
            var left = parseConcat()
            while (peek().isSymIn(COMPARE_OPS)) {
                val op = next().text
                left = Expr.Binary(op, left, parseConcat())
            }
            return left
        }

        private fun parseConcat(): Expr {
            var left = parseAddSub()
            while (match("..")) left = Expr.Binary("..", left, parseAddSub())
            return left
        }

        private fun parseAddSub(): Expr {
            var left = parseMulDiv()
            while (peek().isSym("+") || peek().isSym("-")) {
                val op = next().text
                left = Expr.Binary(op, left, parseMulDiv())
            }
            return left
        }

        private fun parseMulDiv(): Expr {
            var left = parseUnary()
            while (peek().isSymIn(MUL_DIV_OPS)) {
                val op = next().text
                left = Expr.Binary(op, left, parseUnary())
            }
            return left
        }

        private fun parseUnary(): Expr {
            if (peek().isSymIn(UNARY_OPS)) {
                val op = next().text
                return Expr.Unary(op, parseUnary())
            }
            return parsePower()
        }

        private fun parsePower(): Expr {
            var left = parseSuffixedExpr()
            if (match("^")) {
                left = Expr.Binary("^", left, parseUnary())
            }
            return left
        }

        private fun parseSuffixedExpr(): Expr {
            var expr = parsePrimary()
            while (true) {
                when {
                    match(".") -> {
                        val name = next().text
                        expr = Expr.Field(expr, name)
                    }
                    match(":") -> {
                        val name = next().text
                        val args = parseCallArgs()
                        expr = Expr.MethodCall(expr, name, args)
                    }
                    match("[") -> {
                        val idxExpr = parseExpr()
                        match("]")
                        expr = Expr.Index(expr, idxExpr)
                    }
                    peek().isSym("(") || peek().type == TokType.STRING || peek().isSym("{") -> {
                        expr = Expr.Call(expr, parseCallArgs())
                    }
                    match("::") -> skipTypeExpr()
                    else -> break
                }
            }
            return expr
        }

        private fun parseCallArgs(): List<Expr> {
            if (peek().type == TokType.STRING) {
                return listOf(Expr.Lit(next().text))
            }
            if (peek().isSym("{")) {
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
                    Expr.Lit(num)
                }
                t.type == TokType.STRING -> {
                    next()
                    Expr.Lit(t.text)
                }
                t.type == TokType.INTERP -> {
                    next()
                    val parts = t.interpSegs.map { (isCode, text) ->
                        if (!isCode) Expr.Lit(text) else Parser(Lexer(text).tokenize()).parseExpr()
                    }
                    Expr.InterpString(parts)
                }
                t.text == "..." -> { next(); Expr.Varargs }
                t.text == "true" -> { next(); Expr.Lit(true) }
                t.text == "false" -> { next(); Expr.Lit(false) }
                t.text == "nil" -> { next(); Expr.Lit(null) }
                t.text == "function" -> {
                    next()
                    skipGenericParams()
                    val fb = parseFuncBody()
                    Expr.Lambda(fb.params, fb.hasVarargs, fb.body)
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
                    Expr.Ident(t.text)
                }
            }
        }

        private fun parseTableLiteral(): Expr {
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
                    val key = Expr.Lit(next().text)
                    next() // =
                    entries.add(key to parseExpr())
                } else {
                    entries.add(null to parseExpr())
                }
                if (!match(",") && !match(";")) break
            }
            match("}")
            return Expr.TableLit(entries)
        }
    }

    companion object {
        private val THREE_CHAR_OPS = setOf("...", "//=", "..=")
        private val TWO_CHAR_OPS = setOf("==", "~=", "<=", ">=", "..", "+=", "-=", "*=", "/=", "//", "%=", "^=", "::", "->")
        private val SINGLE_CHAR_OPS = charArrayOf('+', '-', '*', '/', '%', '^', '#', '<', '>', '=')
        private val COMPARE_OPS = setOf("==", "~=", "<", "<=", ">", ">=")
        private val MUL_DIV_OPS = setOf("*", "/", "//", "%")
        private val UNARY_OPS = setOf("-", "not", "#")

        private val CONSTRAINT_CLASSES = setOf(
            "WeldConstraint", "Weld", "Motor6D", "HingeConstraint", "RopeConstraint", "SpringConstraint",
            "BallSocketConstraint", "PrismaticConstraint", "CylindricalConstraint",
            "PlaneConstraint", "RigidConstraint", "RodConstraint", "TorsionSpringConstraint",
            "UniversalConstraint", "LineForce", "NoCollisionConstraint", "IKControl",
            "AlignPosition", "AlignOrientation", "LinearVelocity", "AngularVelocity",
            "BodyVelocity", "BodyForce", "VectorForce", "Torque"
        )
    }
}
