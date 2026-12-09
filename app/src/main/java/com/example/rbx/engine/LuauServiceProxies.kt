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
import com.example.rbx.model.RbxRay
import com.example.rbx.model.RbxRect
import com.example.rbx.model.TweenInfo
import com.example.rbx.model.UDim
import com.example.rbx.model.UDim2
import com.example.rbx.model.Vec2
import com.example.rbx.model.Vec3
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.coroutines.coroutineContext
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

internal object RunServiceProxy
internal object LightingServiceProxy
internal object PlayersServiceProxy
internal object TweenServiceProxy
internal object UserInputServiceProxy
internal object CollectionServiceProxy
internal object DebrisServiceProxy
internal object ContextActionServiceProxy
internal object PathfindingServiceProxy
internal object DataStoreServiceProxy
internal object MarketplaceServiceProxy
internal object HttpServiceProxy
internal object ContentProviderProxy
internal object GuiServiceProxy
internal object TextServiceProxy
internal object TextChatServiceProxy
internal object ChatServiceProxy
internal object TeleportServiceProxy
internal object BadgeServiceProxy
internal object PolicyServiceProxy
internal object LocalizationServiceProxy
internal object ProximityPromptServiceProxy
internal object PhysicsServiceProxy
internal object HapticServiceProxy
internal object GroupServiceProxy
internal object SharedTableRegistryProxy
internal object ScriptContextProxy
internal object InsertServiceProxy
internal object KeyframeSequenceProviderProxy
internal object UserSettingsProxy
internal object UserGameSettingsProxy
internal data class StubServiceProxy(val serviceName: String, val backing: RbxInstance? = null)
internal object MouseProxy

internal data class DataStoreProxy(val storeName: String, val isOrdered: Boolean = false)

internal class OrderedPagesProxy(private val pages: List<List<LuauDataStoreManager.OrderedEntry>>) {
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

internal class PathProxy(
    val agentRadius: Float = 2.0f,
    val canJump: Boolean = true
) {
    var status: String = "Success"
    var waypoints: List<LuauPathfinder.Waypoint> = emptyList()
}

internal data class RaycastParamsProxy(
    var filterList: MutableList<RbxInstance> = mutableListOf(),
    var isInclude: Boolean = false,
    var collisionGroup: String = "Default"
)

internal data class OverlapParamsProxy(
    var filterList: MutableList<RbxInstance> = mutableListOf(),
    var isInclude: Boolean = false,
    var maxParts: Int = 0,
    var collisionGroup: String = "Default"
)

internal data class DateTimeProxy(val millis: Long)

internal val CONSTRAINT_CLASSES = setOf(
    "WeldConstraint", "Weld", "ManualWeld", "Glue", "Snap", "Motor6D", "Rotate",
    "HingeConstraint", "RopeConstraint", "SpringConstraint",
    "BallSocketConstraint", "PrismaticConstraint", "CylindricalConstraint",
    "PlaneConstraint", "RigidConstraint", "RodConstraint", "TorsionSpringConstraint",
    "UniversalConstraint", "LineForce", "NoCollisionConstraint", "IKControl",
    "AlignPosition", "AlignOrientation", "LinearVelocity", "AngularVelocity",
    "BodyVelocity", "BodyForce", "BodyGyro", "BodyPosition", "BodyAngularVelocity",
    "VectorForce", "Torque"
)

internal val KNOWN_ROBLOX_STUB_SERVICES = setOf(
    "MessagingService", "MemoryStoreService", "SocialService", "AssetService",
    "GamePassService", "PermissionsService", "VoiceChatService", "AvatarEditorService",
    "AnalyticsService", "LogService", "VRService", "TestService", "MaterialService",
    "Selection", "ChangeHistoryService", "StudioService", "UserService",
    "CoreGui", "CorePackages", "CSGDictionaryService", "NonReplicatedCSGDictionaryService",
    "LodDataService", "PlayerEmulatorService", "ProcessInstancePhysicsService",
    "CookiesService", "LuaWebService", "Stats", "NetworkClient", "NetworkServer",
    "FriendService", "PointsService", "BrowserService", "NotificationService",
    "AdService", "CaptureService", "CommerceService", "ControllerService",
    "ExperienceAuthService", "FacialAnimationStreamingService", "GamepadService",
    "HSRDataContentProvider", "InstanceFileSyncService", "KeyboardService",
    "LiveScriptingService", "MouseService", "PlatformCloudStorageService",
    "PublishService", "RbxAnalyticsService", "SafetyService", "ScriptProfilerService",
    "SolidModelContentProvider", "TextBoxService", "TouchInputService",
    "UGCAvatarService", "VideoCaptureService", "Visit", "WebViewService",
    "VirtualInputManager", "VirtualUser", "JointsService", "MeshContentProvider",
    "BubbleChatConfiguration", "ChatInputBarConfiguration", "ChatWindowConfiguration",
    "ChannelTabsConfiguration", "ReflectionService", "EncodingService"
)

internal fun isSignalLikeMemberName(name: String): Boolean =
    name.startsWith("On") ||
        name.endsWith("Added") || name.endsWith("Removed") || name.endsWith("Removing") ||
        name.endsWith("Changed") || name.endsWith("Loaded") || name.endsWith("Triggered") ||
        name.endsWith("Closed") || name.endsWith("Opened") || name.endsWith("Received") ||
        name.endsWith("Started") || name.endsWith("Ended") || name.endsWith("Finished") ||
        name.endsWith("Pressed") || name.endsWith("Released")

internal suspend fun LuauRuntime.resolveRobloxService(svc: String): Any? {
    if (svc.isBlank()) return null
    return when (svc) {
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
        "InsertService" -> InsertServiceProxy
        "KeyframeSequenceProvider" -> KeyframeSequenceProviderProxy
        "StarterPack" -> place.starterPack ?: RbxInstance("STARTER_PACK_EMPTY", "StarterPack", "StarterPack")
        "StarterGui" -> place.starterGui ?: RbxInstance("STARTER_GUI_EMPTY", "StarterGui", "StarterGui")
        "StarterPlayer" -> place.starterPlayer ?: RbxInstance("STARTER_PLAYER_EMPTY", "StarterPlayer", "StarterPlayer")
        "SoundService" -> place.root.findFirstChild("SoundService") ?: RbxInstance("SOUND_SVC_EMPTY", "SoundService", "SoundService")
        "ReplicatedStorage" -> place.root.findFirstChild("ReplicatedStorage") ?: RbxInstance("REP_STORAGE_EMPTY", "ReplicatedStorage", "ReplicatedStorage")
        "ReplicatedFirst" -> place.root.findFirstChild("ReplicatedFirst") ?: RbxInstance("REP_FIRST_EMPTY", "ReplicatedFirst", "ReplicatedFirst")
        "ServerScriptService", "ServerStorage" -> {
            if (currentRunContext() == ScriptRunContext.Client) {
                val sName = coroutineContext[LuauCallContext]?.scriptName ?: "LocalScript"
                onConsoleLog(ConsoleEntry.Level.ERROR, sName, "Client scripts cannot access $svc")
                null
            } else {
                val fallbackId = if (svc == "ServerScriptService") "SSS_EMPTY" else "SS_EMPTY"
                place.root.findFirstChild(svc) ?: RbxInstance(fallbackId, svc, svc)
            }
        }
        else -> {
            val backing = place.root.findFirstChild(svc)
            if (svc in KNOWN_ROBLOX_STUB_SERVICES) {
                unimplemented("DataModel", "GetService($svc)")
                stubServiceProxies.getOrPut(svc) { StubServiceProxy(svc, backing) }
            } else {
                unimplemented("DataModel", "GetService($svc)")
                backing
            }
        }
    }
}

internal fun LuauRuntime.createRootEnv(
    scriptInst: RbxInstance,
    runContext: ScriptRunContext = resolveRunContext(scriptInst),
    slotCount: Int = 0
): Env {
    val env = Env(slotCount = slotCount)
    val sName = scriptInst.name

    env.defineLocal("script", scriptInst)
    env.defineLocal("game", place.root)
    env.defineLocal("workspace", place.workspace)
    env.defineLocal("Workspace", place.workspace)
    env.defineLocal("_G", if (runContext == ScriptRunContext.Client) clientG else serverG)
    env.defineLocal("shared", if (runContext == ScriptRunContext.Client) clientSharedTable else serverSharedTable)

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
            is LuauRuntime.SignalProxy -> "RBXScriptSignal"
            is ConnectionProxy -> "RBXScriptConnection"
            is DateTimeProxy -> "DateTime"
            is LuauBuffer -> "buffer"
            is LuauSharedTable -> "SharedTable"
            is LuauRandom -> "Random"
            is RbxBrickColor -> "BrickColor"
            is RbxRay -> "Ray"
            is RbxRect -> "Rect"
            is LuauRuntime.AnimationTrackProxy, is RbxInstance, is LuauRuntime.CharacterModelProxy,
            is LuauRuntime.CharacterHitPartProxy, is LuauRuntime.HumanoidProxy, is LuauRuntime.CameraProxy -> "Instance"
            is RbxEnumItem, is RbxMaterial, is PartShape, is AvatarRigType, is EasingStyle, is EasingDirection, is NormalId -> "EnumItem"
            else -> "userdata"
        }
    })
    env.defineLocal("tick", NativeFn { System.currentTimeMillis() / 1000.0 })
    env.defineLocal("time", NativeFn { simTime })
    env.defineLocal("elapsedTime", NativeFn { simTime })
    env.defineLocal("UserSettings", NativeFn { UserSettingsProxy })
    env.defineLocal("settings", NativeFn { UserSettingsProxy })
    env.defineLocal("IsUserFeatureEnabled", NativeFn { false })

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
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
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
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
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
            synchronized(sleepLock) { sleepQueue.add(LuauRuntime.WakeEntry(simTime + sec, cont)) }
        }
    }
    env.defineLocal("wait", waitFn)
    env.defineLocal("delay", NativeFn { args ->
        val sec = ((args.getOrNull(0) as? Number)?.toDouble() ?: 0.016).coerceAtLeast(0.016)
        val fn = args.getOrNull(1)
        val callArgs = if (args.size > 2) args.drop(2) else emptyList()
        val caller = coroutineContext[LuauCallContext]
        val callerLine = caller?.currentLine ?: 0
        val callerRunCtx = caller?.runContext ?: runContext
        val handle = TaskHandle()
        handle.job = scope.launch(LuauCallContext(sName, runContext = callerRunCtx).apply {
            frames.addLast(CallFrame(sName, "<delay>", callerLine))
        }) {
            try {
                suspendCancellableCoroutine<Double> { cont ->
                    synchronized(sleepLock) { sleepQueue.add(LuauRuntime.WakeEntry(simTime + sec, cont)) }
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
            val caller = coroutineContext[LuauCallContext]
            val callerLine = caller?.currentLine ?: 0
            val callerRunCtx = caller?.runContext ?: runContext
            val handle = TaskHandle()
            handle.job = scope.launch(LuauCallContext(sName, runContext = callerRunCtx).apply {
                frames.addLast(CallFrame(sName, "<task.spawn>", callerLine))
            }) {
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
            val caller = coroutineContext[LuauCallContext]
            val callerLine = caller?.currentLine ?: 0
            val callerRunCtx = caller?.runContext ?: runContext
            val handle = TaskHandle()
            handle.job = scope.launch(LuauCallContext(sName, runContext = callerRunCtx).apply {
                frames.addLast(CallFrame(sName, "<task.defer>", callerLine))
            }) {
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
            val caller = coroutineContext[LuauCallContext]
            val callerLine = caller?.currentLine ?: 0
            val callerRunCtx = caller?.runContext ?: runContext
            val handle = TaskHandle()
            handle.job = scope.launch(LuauCallContext(sName, runContext = callerRunCtx).apply {
                frames.addLast(CallFrame(sName, "<task.delay>", callerLine))
            }) {
                try {
                    suspendCancellableCoroutine<Double> { cont ->
                        synchronized(sleepLock) { sleepQueue.add(LuauRuntime.WakeEntry(simTime + sec, cont)) }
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

    env.defineLocal("RaycastParams", mutableMapOf<String, Any?>("new" to NativeFn { RaycastParamsProxy() }))
    env.defineLocal("OverlapParams", mutableMapOf<String, Any?>("new" to NativeFn { OverlapParamsProxy() }))
    env.defineLocal("Random", mutableMapOf<String, Any?>(
        "new" to NativeFn { args -> LuauRandom((args.firstOrNull() as? Number)?.toLong()) }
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
            atan2((args.getOrNull(0) as? Number)?.toDouble() ?: 0.0, (args.getOrNull(1) as? Number)?.toDouble() ?: 1.0)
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
        "new" to NativeFn { args -> Vec2((args.getOrNull(0) as? Number)?.toFloat() ?: 0f, (args.getOrNull(1) as? Number)?.toFloat() ?: 0f) },
        "zero" to Vec2.ZERO,
        "one" to Vec2(1f, 1f)
    ))

    env.defineLocal("UDim", mutableMapOf<String, Any?>(
        "new" to NativeFn { args -> UDim((args.getOrNull(0) as? Number)?.toFloat() ?: 0f, (args.getOrNull(1) as? Number)?.toInt() ?: 0) }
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
            UDim2((args.getOrNull(0) as? Number)?.toFloat() ?: 0f, 0, (args.getOrNull(1) as? Number)?.toFloat() ?: 0f, 0)
        },
        "fromOffset" to NativeFn { args ->
            UDim2(0f, (args.getOrNull(0) as? Number)?.toInt() ?: 0, 0f, (args.getOrNull(1) as? Number)?.toInt() ?: 0)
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
        "FromNormalId" to NativeFn { args -> NormalId.fromAny(args.firstOrNull()).localNormal },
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
        "fromHex" to NativeFn { args -> Color3.fromHex(args.firstOrNull()?.toString() ?: "#FFFFFF") }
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
                a is Color3 && b is Color3 -> ColorSequence(listOf(ColorSequenceKeypoint(0f, a), ColorSequenceKeypoint(1f, b)))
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
                a is Number && b is Number -> NumberSequence(listOf(NumberSequenceKeypoint(0f, a.toFloat()), NumberSequenceKeypoint(1f, b.toFloat())))
                a is Number -> NumberSequence(listOf(NumberSequenceKeypoint(0f, a.toFloat()), NumberSequenceKeypoint(1f, a.toFloat())))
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

internal fun LuauRuntime.buildBit32Lib(): Map<String, Any?> = mutableMapOf(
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

internal fun LuauRuntime.buildUtf8Lib(): Map<String, Any?> = mutableMapOf(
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

internal fun LuauRuntime.buildCoroutineLib(): Map<String, Any?> = mutableMapOf(
    "create" to NativeFn { args -> CoroutineProxy(args.firstOrNull()) },
    "status" to NativeFn { args -> (args.firstOrNull() as? CoroutineProxy)?.status ?: "dead" },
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

internal suspend fun LuauRuntime.resumeLuaCoroutine(co: CoroutineProxy, resumeArgs: List<Any?>): Any? {
    if (co.status == "dead") return MultiReturn(listOf(false, "cannot resume dead coroutine"))
    if (co.status != "suspended") return MultiReturn(listOf(false, "cannot resume non-suspended coroutine"))
    val parentCo = coroutineStack.lastOrNull()
    if (parentCo != null) parentCo.status = "normal"

    val callerCtx = coroutineContext[LuauCallContext]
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
            val sName = (co.fn as? ScriptFn)?.scriptName?.ifEmpty { null }
                ?: callerCtx?.scriptName ?: "Coroutine"
            val coCtx = LuauCallContext(sName, runContext = callerCtx?.runContext ?: ScriptRunContext.Server).apply {
                frames.addLast(CallFrame(sName, "<coroutine>", callerCtx?.currentLine ?: 0))
            }
            co.job = scope.launch(coCtx) {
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

internal fun LuauRuntime.buildStringLib(): Map<String, Any?> = mutableMapOf(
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

internal fun LuauRuntime.buildEnumTable(): Map<String, Any?> {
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
            "Idle" to "Idle", "Running" to "Running", "Jumping" to "Jumping", "Freefall" to "Freefall",
            "Climbing" to "Climbing", "Seated" to "Seated", "PlatformStanding" to "PlatformStanding",
            "Ragdoll" to "Ragdoll", "FallingDown" to "FallingDown", "GettingUp" to "GettingUp",
            "Swimming" to "Swimming", "Dead" to "Dead"
        ),
        "AnimationPriority" to mapOf(
            "Core" to 0.0, "Idle" to 1.0, "Movement" to 2.0,
            "Action" to 3.0, "Action2" to 4.0, "Action3" to 5.0, "Action4" to 6.0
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

internal fun LuauRuntime.buildBufferLib(): Map<String, Any?> = mutableMapOf(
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
        (args.getOrNull(0) as? LuauBuffer)?.writeI8((args.getOrNull(1) as? Number)?.toInt() ?: 0, (args.getOrNull(2) as? Number)?.toInt() ?: 0)
        null
    },
    "writeu8" to NativeFn { args ->
        (args.getOrNull(0) as? LuauBuffer)?.writeU8((args.getOrNull(1) as? Number)?.toInt() ?: 0, (args.getOrNull(2) as? Number)?.toInt() ?: 0)
        null
    },
    "writei16" to NativeFn { args ->
        (args.getOrNull(0) as? LuauBuffer)?.writeI16((args.getOrNull(1) as? Number)?.toInt() ?: 0, (args.getOrNull(2) as? Number)?.toInt() ?: 0)
        null
    },
    "writeu16" to NativeFn { args ->
        (args.getOrNull(0) as? LuauBuffer)?.writeU16((args.getOrNull(1) as? Number)?.toInt() ?: 0, (args.getOrNull(2) as? Number)?.toInt() ?: 0)
        null
    },
    "writei32" to NativeFn { args ->
        (args.getOrNull(0) as? LuauBuffer)?.writeI32((args.getOrNull(1) as? Number)?.toInt() ?: 0, (args.getOrNull(2) as? Number)?.toInt() ?: 0)
        null
    },
    "writeu32" to NativeFn { args ->
        (args.getOrNull(0) as? LuauBuffer)?.writeU32((args.getOrNull(1) as? Number)?.toInt() ?: 0, (args.getOrNull(2) as? Number)?.toLong() ?: 0L)
        null
    },
    "writef32" to NativeFn { args ->
        (args.getOrNull(0) as? LuauBuffer)?.writeF32((args.getOrNull(1) as? Number)?.toInt() ?: 0, (args.getOrNull(2) as? Number)?.toFloat() ?: 0f)
        null
    },
    "writef64" to NativeFn { args ->
        (args.getOrNull(0) as? LuauBuffer)?.writeF64((args.getOrNull(1) as? Number)?.toInt() ?: 0, (args.getOrNull(2) as? Number)?.toDouble() ?: 0.0)
        null
    },
    "writestring" to NativeFn { args ->
        val b = args.getOrNull(0) as? LuauBuffer ?: return@NativeFn null
        b.writeString((args.getOrNull(1) as? Number)?.toInt() ?: 0, args.getOrNull(2)?.toString() ?: "", (args.getOrNull(3) as? Number)?.toInt())
        null
    },
    "fill" to NativeFn { args ->
        val b = args.getOrNull(0) as? LuauBuffer ?: return@NativeFn null
        val off = (args.getOrNull(1) as? Number)?.toInt() ?: 0
        b.fill(off, (args.getOrNull(3) as? Number)?.toInt() ?: (b.size - off), (args.getOrNull(2) as? Number)?.toInt() ?: 0)
        null
    },
    "copy" to NativeFn { args ->
        val dst = args.getOrNull(0) as? LuauBuffer ?: return@NativeFn null
        val dstOff = (args.getOrNull(1) as? Number)?.toInt() ?: 0
        val src = args.getOrNull(2) as? LuauBuffer ?: return@NativeFn null
        val srcOff = (args.getOrNull(3) as? Number)?.toInt() ?: 0
        dst.copyTo(dstOff, src, srcOff, (args.getOrNull(4) as? Number)?.toInt() ?: (src.size - srcOff))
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

internal fun LuauRuntime.buildDebugLib(): Map<String, Any?> = mutableMapOf(
    "traceback" to NativeFn { args -> args.getOrNull(0)?.toString() ?: "stack traceback:" },
    "info" to NativeFn { MultiReturn(listOf("", 0.0, "", 0.0, false)) },
    "profilebegin" to NativeFn { null },
    "profileend" to NativeFn { null },
    "setmemorycategory" to NativeFn { null },
    "resetmemorycategory" to NativeFn { null }
)

internal fun LuauRuntime.buildSharedTableLib(): Map<String, Any?> = mutableMapOf(
    "new" to NativeFn { args -> LuauSharedTable(args.firstOrNull() as? Map<*, *> ?: emptyMap<Any?, Any?>(), isFrozen = false) },
    "clone" to NativeFn { args ->
        val st = args.firstOrNull() as? LuauSharedTable ?: return@NativeFn LuauSharedTable()
        st.clone(args.getOrNull(1) as? Boolean ?: false)
    },
    "cloneAndFreeze" to NativeFn { args ->
        val st = args.firstOrNull() as? LuauSharedTable ?: return@NativeFn LuauSharedTable(isFrozen = true)
        LuauSharedTable(st.entriesSnapshot().toMap(), isFrozen = true)
    },
    "clear" to NativeFn { args -> (args.firstOrNull() as? LuauSharedTable)?.clear(); null },
    "increment" to NativeFn { args ->
        val st = args.getOrNull(0) as? LuauSharedTable ?: return@NativeFn 0.0
        st.increment(args.getOrNull(1), (args.getOrNull(2) as? Number)?.toDouble() ?: 1.0)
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
    "size" to NativeFn { args -> (args.firstOrNull() as? LuauSharedTable)?.size()?.toDouble() ?: 0.0 },
    "isFrozen" to NativeFn { args -> (args.firstOrNull() as? LuauSharedTable)?.isFrozen ?: false }
)

internal fun LuauRuntime.buildVectorLib(): Map<String, Any?> = mutableMapOf(
    "zero" to Vec3.ZERO,
    "one" to Vec3.ONE,
    "create" to NativeFn { args ->
        LuauVectorMath.create(
            (args.getOrNull(0) as? Number)?.toFloat() ?: 0f,
            (args.getOrNull(1) as? Number)?.toFloat() ?: 0f,
            (args.getOrNull(2) as? Number)?.toFloat() ?: 0f
        )
    },
    "magnitude" to NativeFn { args -> LuauVectorMath.magnitude(args.firstOrNull() as? Vec3 ?: Vec3.ZERO) },
    "normalize" to NativeFn { args -> LuauVectorMath.normalize(args.firstOrNull() as? Vec3 ?: Vec3.ZERO) },
    "dot" to NativeFn { args -> LuauVectorMath.dot(args.getOrNull(0) as? Vec3 ?: Vec3.ZERO, args.getOrNull(1) as? Vec3 ?: Vec3.ZERO) },
    "cross" to NativeFn { args -> LuauVectorMath.cross(args.getOrNull(0) as? Vec3 ?: Vec3.ZERO, args.getOrNull(1) as? Vec3 ?: Vec3.ZERO) },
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
    "min" to NativeFn { args -> LuauVectorMath.minVec(args.getOrNull(0) as? Vec3 ?: Vec3.ZERO, args.getOrNull(1) as? Vec3 ?: Vec3.ZERO) },
    "max" to NativeFn { args -> LuauVectorMath.maxVec(args.getOrNull(0) as? Vec3 ?: Vec3.ZERO, args.getOrNull(1) as? Vec3 ?: Vec3.ZERO) },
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
