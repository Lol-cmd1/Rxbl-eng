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
import com.example.rbx.model.UDim
import com.example.rbx.model.UDim2
import com.example.rbx.model.Vec2
import com.example.rbx.model.Vec3
import com.example.rbx.parser.RbxlBinaryParser
import com.example.rbx.parser.RbxlxXmlParser
import java.io.ByteArrayInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign

internal suspend fun LuauRuntime.getProperty(obj: Any?, key: Any?): Any? {
    val k = key?.toString() ?: return null
    if (obj is LuauSharedTable) return obj.get(key)
    if (obj is RbxInstance) return getRbxInstanceProperty(obj, k)
    return getNonInstanceProperty(obj, key, k)
}

internal suspend fun LuauRuntime.getNonInstanceProperty(obj: Any?, key: Any?, k: String): Any? {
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
            val libFn = buildStringLib()[k] as? NativeFn ?: return unimplemented("string", k)
            NativeFn { args -> libFn.fn(listOf(obj) + args) }
        }
        is Vec2 -> when (k) {
            "X", "x" -> obj.x.toDouble()
            "Y", "y" -> obj.y.toDouble()
            else -> unimplemented("Vector2", k)
        }
        is UDim -> when (k) {
            "Scale" -> obj.scale.toDouble()
            "Offset" -> obj.offset.toDouble()
            else -> unimplemented("UDim", k)
        }
        is UDim2 -> when (k) {
            "X", "Width" -> UDim(obj.xScale, obj.xOffset)
            "Y", "Height" -> UDim(obj.yScale, obj.yOffset)
            "Lerp" -> NativeFn { args ->
                val goal = args.getOrNull(0) as? UDim2 ?: obj
                val alpha = (args.getOrNull(1) as? Number)?.toFloat() ?: 0f
                obj.lerp(goal, alpha)
            }
            else -> unimplemented("UDim2", k)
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
            "Dot" -> NativeFn { args -> obj.dot(args.firstOrNull() as? Vec3 ?: Vec3.ZERO).toDouble() }
            "Cross" -> NativeFn { args -> obj.cross(args.firstOrNull() as? Vec3 ?: Vec3.ZERO) }
            "Lerp" -> NativeFn { args ->
                LuauTweenHelper.lerpVec3(obj, args.getOrNull(0) as? Vec3 ?: obj, (args.getOrNull(1) as? Number)?.toFloat() ?: 0f)
            }
            else -> unimplemented("Vector3", k)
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
            "GetComponents", "components" -> NativeFn { MultiReturn(obj.getComponents().map { it.toDouble() }) }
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
                LuauTweenHelper.lerpCFrame(obj, args.getOrNull(0) as? CFrame ?: obj, (args.getOrNull(1) as? Number)?.toFloat() ?: 0f)
            }
            else -> unimplemented("CFrame", k)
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
                LuauTweenHelper.lerpColor3(obj, args.getOrNull(0) as? Color3 ?: obj, (args.getOrNull(1) as? Number)?.toFloat() ?: 0f)
            }
            else -> unimplemented("Color3", k)
        }
        is LuauRandom -> when (k) {
            "NextNumber" -> NativeFn { args ->
                obj.nextNumber((args.getOrNull(0) as? Number)?.toDouble() ?: 0.0, (args.getOrNull(1) as? Number)?.toDouble() ?: 1.0)
            }
            "NextInteger" -> NativeFn { args ->
                val minV = (args.getOrNull(0) as? Number)?.toInt() ?: 1
                obj.nextInteger(minV, (args.getOrNull(1) as? Number)?.toInt() ?: minV).toDouble()
            }
            "NextUnitVector" -> NativeFn { obj.nextUnitVector() }
            "Shuffle" -> NativeFn { args ->
                @Suppress("UNCHECKED_CAST")
                val tbl = args.firstOrNull() as? MutableMap<Any?, Any?>
                if (tbl != null) obj.shuffle(tbl)
                null
            }
            "Clone" -> NativeFn { obj.clone() }
            else -> unimplemented("Random", k)
        }
        is RbxBrickColor -> when (k) {
            "Name" -> obj.name
            "Number" -> obj.id.toDouble()
            "Color" -> obj.color
            "r" -> obj.color.r.toDouble()
            "g" -> obj.color.g.toDouble()
            "b" -> obj.color.b.toDouble()
            else -> unimplemented("BrickColor", k)
        }
        is RbxRay -> when (k) {
            "Origin" -> obj.origin
            "Direction" -> obj.direction
            "Unit" -> obj.unit
            "ClosestPoint" -> NativeFn { args -> obj.closestPoint(args.firstOrNull() as? Vec3 ?: Vec3.ZERO) }
            "Distance" -> NativeFn { args -> obj.distance(args.firstOrNull() as? Vec3 ?: Vec3.ZERO).toDouble() }
            else -> unimplemented("Ray", k)
        }
        is RbxRect -> when (k) {
            "Min" -> obj.min
            "Max" -> obj.max
            "Width" -> obj.width.toDouble()
            "Height" -> obj.height.toDouble()
            else -> unimplemented("Rect", k)
        }
        is ColorSequenceKeypoint -> when (k) {
            "Time" -> obj.time.toDouble()
            "Value" -> obj.value
            else -> unimplemented("ColorSequenceKeypoint", k)
        }
        is ColorSequence -> when (k) {
            "Keypoints" -> {
                val tbl = mutableMapOf<Any?, Any?>()
                obj.keypoints.forEachIndexed { idx, kp -> tbl[(idx + 1).toDouble()] = kp }
                tbl
            }
            else -> unimplemented("ColorSequence", k)
        }
        is NumberSequenceKeypoint -> when (k) {
            "Time" -> obj.time.toDouble()
            "Value" -> obj.value.toDouble()
            "Envelope" -> obj.envelope.toDouble()
            else -> unimplemented("NumberSequenceKeypoint", k)
        }
        is NumberSequence -> when (k) {
            "Keypoints" -> {
                val tbl = mutableMapOf<Any?, Any?>()
                obj.keypoints.forEachIndexed { idx, kp -> tbl[(idx + 1).toDouble()] = kp }
                tbl
            }
            else -> unimplemented("NumberSequence", k)
        }
        is NumberRange -> when (k) {
            "Min" -> obj.min.toDouble()
            "Max" -> obj.max.toDouble()
            else -> unimplemented("NumberRange", k)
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
            else -> unimplemented("RaycastParams", k)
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
            else -> unimplemented("OverlapParams", k)
        }
        is RaycastResult -> when (k) {
            "Instance" -> obj.instance
            "Position" -> obj.position
            "Normal" -> obj.normal
            "Distance" -> obj.distance.toDouble()
            "Material" -> obj.material
            else -> unimplemented("RaycastResult", k)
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
            else -> unimplemented("HttpService", k)
        }
        is ContentProviderProxy -> when (k) {
            "PreloadAsync" -> NativeFn { null }
            "RequestQueueSize" -> 0.0
            else -> unimplemented("ContentProvider", k)
        }
        is GuiServiceProxy -> when (k) {
            "MenuIsOpen" -> false
            "TopbarInset" -> RbxRect(Vec2.ZERO, Vec2(0f, 36f))
            "MenuOpened" -> LuauRuntime.SignalProxy(this, guiMenuOpenedListeners)
            "MenuClosed" -> LuauRuntime.SignalProxy(this, guiMenuClosedListeners)
            "GetGuiInset" -> NativeFn { MultiReturn(listOf(Vec2(0f, 36f), Vec2.ZERO)) }
            "IsTenFootInterface" -> NativeFn { false }
            else -> unimplemented("GuiService", k)
        }
        is TextServiceProxy -> when (k) {
            "GetTextSize" -> NativeFn { args ->
                val txt = args.getOrNull(0)?.toString() ?: ""
                val sz = (args.getOrNull(1) as? Number)?.toFloat() ?: 16f
                val frameW = (args.getOrNull(3) as? Vec2)?.x ?: 10000f
                val rawW = txt.length * sz * 0.52f
                val lines = if (frameW > 1f && rawW > frameW) ceil((rawW / frameW).toDouble()).toFloat() else 1f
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
            else -> unimplemented("TextService", k)
        }
        is TextChatServiceProxy -> when (k) {
            "ChatVersion" -> "TextChatService"
            "MessageReceived" -> LuauRuntime.SignalProxy(this, textChatMessageReceivedListeners)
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
                    synchronized(debrisQueue) { debrisQueue.add(LuauRuntime.DebrisEntry(simTime + 4.5, b)) }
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
            "GetSharedTable" -> NativeFn { args -> LuauSharedTableRegistry.getOrCreate(args.firstOrNull()?.toString() ?: "Default") }
            "SetSharedTable" -> NativeFn { args ->
                LuauSharedTableRegistry.set(args.getOrNull(0)?.toString() ?: "Default", args.getOrNull(1) as? LuauSharedTable)
                null
            }
            else -> unimplemented("SharedTableRegistry", k)
        }
        is ScriptContextProxy -> when (k) {
            "Error" -> LuauRuntime.SignalProxy(this, scriptContextErrorListeners)
            "ScriptsDisabled" -> false
            else -> unimplemented("ScriptContext", k)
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
            else -> place.root.findFirstChild("Chat")?.findFirstChild(k) ?: unimplemented("Chat", k)
        }
        is TeleportServiceProxy -> when (k) {
            "Teleport", "TeleportAsync", "TeleportToPlaceInstance", "TeleportToPrivateServer" -> NativeFn { args ->
                val targetId = (args.getOrNull(0) as? Number)?.toLong() ?: 0L
                onConsoleLog(ConsoleEntry.Level.INFO, "TeleportService", "Teleport requested to place $targetId")
                null
            }
            "ReserveServer" -> NativeFn { args ->
                val targetId = (args.getOrNull(0) as? Number)?.toLong() ?: 0L
                val nonce = System.nanoTime() and 0xFFFFFFFL
                MultiReturn(listOf("rblx_reserved_${targetId}_$nonce", "priv_${targetId}_$nonce"))
            }
            "GetLocalPlayerTeleportData" -> NativeFn { null }
            else -> unimplemented("TeleportService", k)
        }
        is BadgeServiceProxy -> when (k) {
            "AwardBadge" -> NativeFn { true }
            "UserHasBadgeAsync" -> NativeFn { true }
            "GetBadgeInfoAsync" -> NativeFn { args ->
                RobloxWebApiHelper.fetchBadgeInfo(assetManager, (args.firstOrNull() as? Number)?.toLong() ?: 0L)
            }
            else -> unimplemented("BadgeService", k)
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
            else -> unimplemented("PolicyService", k)
        }
        is LocalizationServiceProxy -> when (k) {
            "RobloxLocaleId", "SystemLocaleId" -> "en-us"
            "GetTranslatorForPlayerAsync", "GetTranslatorForPlayer" -> NativeFn {
                mutableMapOf<Any?, Any?>(
                    "LocaleId" to "en-us",
                    "FormatByKey" to NativeFn { args -> args.getOrNull(0)?.toString() ?: "" }
                )
            }
            else -> unimplemented("LocalizationService", k)
        }
        is ProximityPromptServiceProxy -> when (k) {
            "Enabled" -> true
            "PromptTriggered" -> LuauRuntime.SignalProxy(this, proximityPromptTriggeredGlobalListeners)
            else -> unimplemented("ProximityPromptService", k)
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
                place.setCollisionGroupsCollidable(
                    args.getOrNull(0)?.toString() ?: "Default",
                    args.getOrNull(1)?.toString() ?: "Default",
                    args.getOrNull(2) as? Boolean ?: true
                )
                null
            }
            "CollisionGroupsAreCollidable" -> NativeFn { args ->
                place.areCollisionGroupsCollidable(
                    args.getOrNull(0)?.toString() ?: "Default",
                    args.getOrNull(1)?.toString() ?: "Default"
                )
            }
            "IsCollisionGroupRegistered" -> NativeFn { args ->
                place.isCollisionGroupRegistered(args.firstOrNull()?.toString() ?: "")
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
            else -> unimplemented("PhysicsService", k)
        }
        is HapticServiceProxy -> when (k) {
            "IsVibrationSupported", "IsMotorSupported" -> NativeFn { false }
            "SetMotor" -> NativeFn { null }
            else -> unimplemented("HapticService", k)
        }
        is GroupServiceProxy -> when (k) {
            "GetGroupsAsync" -> NativeFn { mutableMapOf<Any?, Any?>() }
            "GetGroupInfoAsync" -> NativeFn { args ->
                RobloxWebApiHelper.fetchGroupInfo(assetManager, (args.firstOrNull() as? Number)?.toLong() ?: 0L)
            }
            else -> unimplemented("GroupService", k)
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
                inst?.partTags?.contains(args.getOrNull(1)?.toString() ?: "") == true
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
                LuauRuntime.SignalProxy(this, collectionAddedListeners.getOrPut(tag) { mutableListOf() })
            }
            "GetInstanceRemovedSignal" -> NativeFn { args ->
                val tag = args.firstOrNull()?.toString() ?: ""
                LuauRuntime.SignalProxy(this, collectionRemovedListeners.getOrPut(tag) { mutableListOf() })
            }
            else -> unimplemented("CollectionService", k)
        }
        is DebrisServiceProxy -> when (k) {
            "AddItem" -> NativeFn { args ->
                val item = args.getOrNull(0) as? RbxInstance
                val lifetime = (args.getOrNull(1) as? Number)?.toDouble() ?: 10.0
                if (item != null) {
                    if (lifetime <= 0.0) {
                        destroyRbxInstance(item)
                    } else {
                        synchronized(debrisQueue) { debrisQueue.add(LuauRuntime.DebrisEntry(simTime + lifetime, item)) }
                    }
                }
                null
            }
            else -> unimplemented("Debris", k)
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
            else -> unimplemented("ContextActionService", k)
        }
        is PathfindingServiceProxy -> when (k) {
            "CreatePath" -> NativeFn { args ->
                val params = args.firstOrNull() as? Map<*, *>
                val radius = (params?.get("AgentRadius") as? Number)?.toFloat() ?: 2.0f
                val canJump = params?.get("AgentCanJump") as? Boolean ?: true
                PathProxy(agentRadius = radius, canJump = canJump)
            }
            else -> unimplemented("PathfindingService", k)
        }
        is PathProxy -> when (k) {
            "Status" -> obj.status
            "ComputeAsync" -> NativeFn { args ->
                val res = LuauPathfinder.computePath(
                    place,
                    args.getOrNull(0) as? Vec3 ?: Vec3.ZERO,
                    args.getOrNull(1) as? Vec3 ?: Vec3.ZERO,
                    obj.agentRadius,
                    obj.canJump
                )
                obj.status = res.status
                obj.waypoints = res.waypoints
                null
            }
            "GetWaypoints" -> NativeFn {
                val tbl = mutableMapOf<Any?, Any?>()
                obj.waypoints.forEachIndexed { idx, wp ->
                    tbl[(idx + 1).toDouble()] = mutableMapOf<Any?, Any?>("Position" to wp.position, "Action" to wp.action)
                }
                tbl
            }
            "Blocked" -> LuauRuntime.SignalProxy(this, mutableListOf())
            else -> unimplemented("Path", k)
        }
        is DataStoreServiceProxy -> when (k) {
            "GetDataStore" -> NativeFn { args -> DataStoreProxy(args.firstOrNull()?.toString() ?: "GlobalStore", isOrdered = false) }
            "GetOrderedDataStore" -> NativeFn { args -> DataStoreProxy(args.firstOrNull()?.toString() ?: "OrderedStore", isOrdered = true) }
            else -> unimplemented("DataStoreService", k)
        }
        is DataStoreProxy -> when (k) {
            "GetAsync" -> NativeFn { args ->
                dataStoreManager.getAsync(obj.storeName, args.firstOrNull()?.toString() ?: return@NativeFn null)
            }
            "SetAsync" -> NativeFn { args ->
                dataStoreManager.setAsync(obj.storeName, args.getOrNull(0)?.toString() ?: return@NativeFn null, args.getOrNull(1))
                null
            }
            "IncrementAsync" -> NativeFn { args ->
                dataStoreManager.incrementAsync(
                    obj.storeName,
                    args.getOrNull(0)?.toString() ?: return@NativeFn 0.0,
                    (args.getOrNull(1) as? Number)?.toDouble() ?: 1.0
                )
            }
            "RemoveAsync" -> NativeFn { args ->
                dataStoreManager.removeAsync(obj.storeName, args.firstOrNull()?.toString() ?: return@NativeFn null)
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
                OrderedPagesProxy(
                    dataStoreManager.getSortedAsync(
                        obj.storeName,
                        args.getOrNull(0) as? Boolean ?: false,
                        (args.getOrNull(1) as? Number)?.toInt() ?: 50,
                        (args.getOrNull(2) as? Number)?.toDouble(),
                        (args.getOrNull(3) as? Number)?.toDouble()
                    )
                )
            }
            else -> unimplemented("DataStore", k)
        }
        is OrderedPagesProxy -> when (k) {
            "IsFinished" -> obj.isFinished
            "GetCurrentPage" -> NativeFn { obj.currentPage() }
            "AdvanceToNextPageAsync" -> NativeFn { obj.advance(); null }
            else -> unimplemented("OrderedDataStorePages", k)
        }
        is MarketplaceServiceProxy -> when (k) {
            "GetProductInfo" -> NativeFn { args ->
                RobloxWebApiHelper.fetchProductInfo(assetManager, (args.getOrNull(0) as? Number)?.toLong() ?: 0L)
            }
            "PromptGamePassPurchase" -> NativeFn { args ->
                val passId = (args.getOrNull(1) as? Number)?.toLong() ?: 0L
                ownedGamePasses.add(passId)
                dispatchSignalList(promptGamePassFinishedListeners, listOf(localPlayerInstance, passId.toDouble(), true), "MarketplaceService")
                null
            }
            "UserOwnsGamePassAsync" -> NativeFn { args ->
                ((args.getOrNull(1) as? Number)?.toLong() ?: 0L) in ownedGamePasses
            }
            "PromptProductPurchase" -> NativeFn { args ->
                val productId = (args.getOrNull(1) as? Number)?.toLong() ?: 0L
                val receipt = mutableMapOf<Any?, Any?>(
                    "PlayerId" to 1.0,
                    "ProductId" to productId.toDouble(),
                    "PurchaseId" to LuauHttpService.generateGuid(false)
                )
                processReceiptHandler?.invoke(listOf(receipt))
                dispatchSignalList(promptProductFinishedListeners, listOf(1.0, productId.toDouble(), true), "MarketplaceService")
                null
            }
            "PromptGamePassPurchaseFinished" -> LuauRuntime.SignalProxy(this, promptGamePassFinishedListeners)
            "PromptProductPurchaseFinished" -> LuauRuntime.SignalProxy(this, promptProductFinishedListeners)
            else -> unimplemented("MarketplaceService", k)
        }
        is MouseProxy -> when (k) {
            "Hit" -> CFrame(physics.avatarPos + Vec3(0f, 1.5f, -10f))
            "Origin" -> currentCameraProxy.effectiveCFrame()
            "Button1Down", "Button1Up", "Move" -> LuauRuntime.SignalProxy(this, mutableListOf())
            else -> unimplemented("Mouse", k)
        }
        is LuauRuntime.CameraProxy -> when (k) {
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
            else -> unimplemented("Camera", k)
        }
        is DateTimeProxy -> when (k) {
            "UnixTimestamp" -> (obj.millis / 1000L).toDouble()
            "UnixTimestampMillis" -> obj.millis.toDouble()
            "ToIsoDate" -> NativeFn {
                val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
                fmt.timeZone = TimeZone.getTimeZone("UTC")
                fmt.format(Date(obj.millis))
            }
            "ToUniversalTime", "ToLocalTime" -> NativeFn { buildDateTable(obj.millis, utc = k == "ToUniversalTime") }
            else -> unimplemented("DateTime", k)
        }
        is TweenServiceProxy -> when (k) {
            "Create" -> NativeFn { args ->
                val target = args.getOrNull(0) as? RbxInstance
                val info = args.getOrNull(1) as? com.example.rbx.model.TweenInfo ?: com.example.rbx.model.TweenInfo()
                val goalTbl = args.getOrNull(2) as? Map<*, *> ?: emptyMap<Any?, Any?>()
                val goals = HashMap<String, Any?>()
                for ((gk, gv) in goalTbl) {
                    if (gk != null) goals[gk.toString()] = gv
                }
                if (target != null) LuauRuntime.TweenProxy(this, target, info, goals) else null
            }
            "GetValue" -> NativeFn { args ->
                LuauTweenHelper.applyEasing(
                    (args.getOrNull(0) as? Number)?.toFloat() ?: 0f,
                    EasingStyle.fromAny(args.getOrNull(1)),
                    EasingDirection.fromAny(args.getOrNull(2))
                ).toDouble()
            }
            else -> unimplemented("TweenService", k)
        }
        is LuauRuntime.TweenProxy -> when (k) {
            "Play" -> NativeFn { obj.play(); null }
            "Cancel" -> NativeFn { obj.cancel(); null }
            "Pause" -> NativeFn { obj.pause(); null }
            "PlaybackState" -> obj.playbackState
            "Completed" -> LuauRuntime.SignalProxy(this, obj.completedListeners)
            else -> unimplemented("Tween", k)
        }
        is UserInputServiceProxy -> when (k) {
            "TouchEnabled" -> true
            "KeyboardEnabled" -> true
            "GamepadEnabled" -> false
            "MouseIconEnabled" -> true
            "MouseBehavior" -> "Default"
            "JumpRequest" -> LuauRuntime.SignalProxy(this, uisJumpRequestListeners)
            "InputBegan" -> LuauRuntime.SignalProxy(this, uisInputBeganListeners)
            "InputEnded" -> LuauRuntime.SignalProxy(this, uisInputEndedListeners)
            "InputChanged" -> LuauRuntime.SignalProxy(this, uisInputChangedListeners)
            "TouchTap" -> LuauRuntime.SignalProxy(this, uisTouchTapListeners)
            "IsKeyDown" -> NativeFn { args ->
                val kc = (args.firstOrNull() as? RbxEnumItem)?.name
                    ?: args.firstOrNull()?.toString()?.substringAfterLast('.') ?: ""
                kc in pressedKeys
            }
            "IsMouseButtonPressed" -> NativeFn { args ->
                val mb = (args.firstOrNull() as? RbxEnumItem)?.name
                    ?: args.firstOrNull()?.toString()?.substringAfterLast('.') ?: ""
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
            else -> unimplemented("UserInputService", k)
        }
        is RunServiceProxy -> when (k) {
            "Heartbeat", "RenderStepped", "Stepped", "PreRender", "PreSimulation", "PostSimulation" ->
                LuauRuntime.SignalProxy(this, heartbeatListeners)
            "IsClient" -> NativeFn { currentRunContext() == ScriptRunContext.Client }
            "IsServer" -> NativeFn { currentRunContext() == ScriptRunContext.Server }
            "IsStudio" -> NativeFn { false }
            "IsRunning" -> NativeFn { true }
            "IsEdit" -> NativeFn { false }
            "BindToRenderStep" -> NativeFn { args ->
                val fn = args.getOrNull(2)
                val callerCtx = coroutineContext[LuauCallContext]
                if (fn != null) {
                    heartbeatListeners.add(
                        SignalEntry(
                            fn = { callArgs -> callCallable(fn, callArgs) },
                            scriptName = callerCtx?.scriptName ?: "RunService",
                            runContext = callerCtx?.runContext ?: ScriptRunContext.Client
                        )
                    )
                }
                null
            }
            "UnbindFromRenderStep" -> NativeFn { null }
            else -> unimplemented("RunService", k)
        }
        is LightingServiceProxy -> when (k) {
            "ClockTime" -> place.lighting.clockTime.toDouble()
            "Brightness" -> place.lighting.brightness.toDouble()
            "FogStart" -> place.lighting.fogStart.toDouble()
            "FogEnd" -> place.lighting.fogEnd.toDouble()
            "FogColor" -> place.lighting.fogColor
            else -> place.lightingInstance.findFirstChild(k) ?: unimplemented("Lighting", k)
        }
        is PlayersServiceProxy -> when (k) {
            "LocalPlayer" -> if (currentRunContext() == ScriptRunContext.Client) localPlayerInstance else null
            "PlayerAdded" -> LuauRuntime.SignalProxy(this, playerAddedListeners)
            "PlayerRemoving" -> LuauRuntime.SignalProxy(this, playerRemovingListeners)
            "GetPlayers" -> NativeFn {
                multiplayerManager?.getRemotePlayers()?.forEach { ensureRemotePlayerInstance(it) }
                val tbl = mutableMapOf<Any?, Any?>()
                tbl[1.0] = localPlayerInstance
                virtualPlayers.forEachIndexed { idx, vp -> tbl[(idx + 2).toDouble()] = vp }
                tbl
            }
            "CreateVirtualPlayer" -> NativeFn { args ->
                val vpName = args.firstOrNull()?.toString()?.ifBlank { null } ?: "Player${virtualPlayers.size + 2}"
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
                if (c === localCharacterModel || c is LuauRuntime.CharacterModelProxy) localPlayerInstance else null
            }
            "GetPlayerByUserId" -> NativeFn { args ->
                val uid = (args.firstOrNull() as? Number)?.toLong()
                when {
                    uid == 1L -> localPlayerInstance
                    uid != null -> virtualPlayers.firstOrNull { (it.attributes["UserId"] as? Number)?.toLong() == uid }
                    else -> null
                }
            }
            "CreateHumanoidModelFromDescription" -> NativeFn { args ->
                val desc = args.getOrNull(0) as? RbxInstance
                val rtArg = args.getOrNull(1)
                val rigType = when (rtArg) {
                    is AvatarRigType -> rtArg
                    else -> if (rtArg?.toString()?.contains("6") == true) AvatarRigType.R6 else AvatarRigType.R15
                }
                val rig = CharacterRigBuilder.buildOrCloneRig(
                    place = place,
                    rigType = rigType,
                    playerName = desc?.name?.ifBlank { "Rig" } ?: "Rig",
                    rootCf = CFrame.IDENTITY
                )
                if (desc != null) CharacterRigBuilder.applyHumanoidDescription(rig, desc)
                rig.model
            }
            "GetHumanoidDescriptionFromUserId" -> NativeFn { args ->
                val uid = (args.firstOrNull() as? Number)?.toLong() ?: 1L
                RbxInstance("HD_UID_${uid}", "HumanoidDescription", "HumanoidDescription").apply {
                    attributes["UserId"] = uid.toDouble()
                    properties["HeadColor"] = BrickColors.colorFromId(24)
                    properties["TorsoColor"] = BrickColors.colorFromId(23)
                    properties["LeftArmColor"] = BrickColors.colorFromId(24)
                    properties["RightArmColor"] = BrickColors.colorFromId(24)
                    properties["LeftLegColor"] = BrickColors.colorFromId(119)
                    properties["RightLegColor"] = BrickColors.colorFromId(119)
                    properties["HeightScale"] = 1.0
                    properties["WidthScale"] = 1.0
                    properties["DepthScale"] = 1.0
                }
            }
            "GetUserIdFromNameAsync" -> NativeFn { args ->
                val targetName = args.firstOrNull()?.toString()?.trim().orEmpty()
                when {
                    targetName.equals(localPlayerInstance.name, ignoreCase = true) -> 1.0
                    else -> {
                        val vp = virtualPlayers.firstOrNull { it.name.equals(targetName, ignoreCase = true) }
                        (vp?.attributes?.get("UserId") as? Number)?.toDouble()
                            ?: ((targetName.lowercase().hashCode().toLong() and 0x7FFFFFFFL).coerceAtLeast(2L)).toDouble()
                    }
                }
            }
            "GetNameFromUserIdAsync" -> NativeFn { args ->
                val uid = (args.firstOrNull() as? Number)?.toLong() ?: 1L
                when (uid) {
                    1L -> localPlayerInstance.name
                    else -> virtualPlayers.firstOrNull {
                        (it.attributes["UserId"] as? Number)?.toLong() == uid
                    }?.name ?: "Player_$uid"
                }
            }
            "GetFriendsAsync" -> NativeFn {
                mutableMapOf<Any?, Any?>(
                    "IsFinished" to true,
                    "GetCurrentPage" to NativeFn { mutableMapOf<Any?, Any?>() },
                    "AdvanceToNextPageAsync" to NativeFn { null }
                )
            }
            else -> unimplemented("Players", k)
        }
        is InsertServiceProxy -> when (k) {
            "LoadAsset", "LoadAssetVersionAsync" -> NativeFn { args ->
                val rawArg = args.firstOrNull()
                val rawId = when (rawArg) {
                    is Number -> rawArg.toLong().toString()
                    else -> rawArg?.toString()?.trim() ?: ""
                }
                val cleanId = assetManager?.normalizeAssetId(rawId) ?: rawId
                val model = RbxInstance("INSERT_${cleanId}_${System.nanoTime()}", "Model", "Model")
                val bytes = assetManager?.fetchRawAssetBytes(cleanId)
                if (bytes != null && bytes.isNotEmpty()) {
                    val parsedChildren = runCatching {
                        val header = String(bytes, 0, minOf(16, bytes.size), Charsets.ISO_8859_1)
                        if (header.startsWith("<roblox!")) {
                            RbxlBinaryParser.parse(bytes).root.children.toList()
                        } else {
                            RbxlxXmlParser.parse(ByteArrayInputStream(bytes)).root.children.toList()
                        }
                    }.getOrNull()
                    if (!parsedChildren.isNullOrEmpty()) {
                        parsedChildren.forEach { child -> model.addChild(child) }
                        return@NativeFn model
                    }
                }
                unimplemented("InsertService", "$k($cleanId)")
                model
            }
            "GetLatestAssetVersionAsync" -> NativeFn { 1.0 }
            else -> unimplemented("InsertService", k)
        }
        is KeyframeSequenceProviderProxy -> when (k) {
            "RegisterKeyframeSequence", "RegisterActiveKeyframeSequence" -> NativeFn { args ->
                val seq = args.firstOrNull() as? RbxInstance
                if (seq != null) {
                    val uri = "rbxassetid://kfseq_${seq.id}"
                    animationEngine.registeredKeyframeSequences[uri] = seq
                    uri
                } else "rbxassetid://0"
            }
            "GetKeyframeSequenceAsync", "GetKeyframeSequenceById" -> NativeFn { args ->
                val raw = args.firstOrNull()?.toString() ?: ""
                animationEngine.registeredKeyframeSequences[raw]
                    ?: RbxInstance("KFSEQ_EMPTY", "KeyframeSequence", "KeyframeSequence")
            }
            else -> unimplemented("KeyframeSequenceProvider", k)
        }
        is UserSettingsProxy -> when (k) {
            "GetService" -> NativeFn { args ->
                val svc = args.firstOrNull()?.toString() ?: ""
                if (svc == "UserGameSettings" || svc == "GameSettings") {
                    UserGameSettingsProxy
                } else {
                    unimplemented("UserSettings", "GetService($svc)")
                    StubServiceProxy(svc)
                }
            }
            "IsUserFeatureEnabled" -> NativeFn { false }
            else -> {
                unimplemented("UserSettings", k)
                NativeFn { false }
            }
        }
        is UserGameSettingsProxy -> when (k) {
            "SavedQualityLevel" -> RbxEnumItem("SavedQualitySetting", "Automatic", 0)
            "MouseSensitivity" -> 1.0
            "MasterVolume" -> 1.0
            "TouchMovementMode" -> RbxEnumItem("TouchMovementMode", "Thumbstick", 2)
            "InFullScreen", "InStudioMode" -> NativeFn { false }
            "GetCameraYInvertValue" -> NativeFn { 1.0 }
            else -> {
                unimplemented("UserGameSettings", k)
                null
            }
        }
        is StubServiceProxy -> when (k) {
            "Name", "ClassName" -> obj.serviceName
            "FindFirstChild", "FindFirstDescendant" -> NativeFn { args ->
                obj.backing?.findFirstChild(args.firstOrNull()?.toString() ?: "", k == "FindFirstDescendant")
            }
            "FindFirstChildOfClass", "FindFirstChildWhichIsA" -> NativeFn { args ->
                obj.backing?.findFirstChildOfClass(args.firstOrNull()?.toString() ?: "")
            }
            "WaitForChild" -> NativeFn { args ->
                obj.backing?.findFirstChild(args.firstOrNull()?.toString() ?: "")
            }
            "GetChildren" -> NativeFn {
                val tbl = mutableMapOf<Any?, Any?>()
                obj.backing?.children?.forEachIndexed { idx, c -> tbl[(idx + 1).toDouble()] = c }
                tbl
            }
            "GetDescendants" -> NativeFn {
                val tbl = mutableMapOf<Any?, Any?>()
                obj.backing?.getDescendants()?.forEachIndexed { idx, c -> tbl[(idx + 1).toDouble()] = c }
                tbl
            }
            "IsA" -> NativeFn { args ->
                val t = args.firstOrNull()?.toString() ?: ""
                t.equals(obj.serviceName, ignoreCase = true) || t == "Instance"
            }
            "IsDescendantOf" -> NativeFn { args -> args.firstOrNull() === place.root }
            else -> {
                val child = obj.backing?.findFirstChild(k)
                if (child != null) child
                else {
                    unimplemented(obj.serviceName, k)
                    if (isSignalLikeMemberName(k)) LuauRuntime.SignalProxy(this, mutableListOf()) else NativeFn { null }
                }
            }
        }
        is LuauRuntime.CharacterHitPartProxy -> when (k) {
            "Parent" -> obj.parentModel
            "Name" -> "HumanoidRootPart"
            else -> unimplemented("BasePart", k)
        }
        is LuauRuntime.CharacterModelProxy -> when (k) {
            "Name" -> obj.name
            "Humanoid" -> avatarHumanoidProxy
            "FindFirstChild", "WaitForChild" -> NativeFn { args -> obj.findFirstChild(args.firstOrNull()?.toString() ?: "") }
            else -> unimplemented("Model", k)
        }
        is LuauRuntime.HumanoidProxy -> {
            val res = handleHumanoidGet(localCharHumanoid, k)
            if (res !== Unit) res else unimplemented("Humanoid", k)
        }
        is LuauRuntime.AnimationTrackProxy -> when (k) {
            "IsPlaying" -> obj.state.isPlaying
            "Looped" -> obj.state.looped
            "Priority" -> obj.state.priority.toDouble()
            "Speed" -> obj.state.speed.toDouble()
            "WeightCurrent", "Weight" -> obj.state.weight.toDouble()
            "WeightTarget" -> obj.state.targetWeight.toDouble()
            "TimePosition" -> obj.state.timePosition.toDouble()
            "Length" -> obj.state.length.toDouble()
            "Animation" -> obj.state.animationInstance
            "Stopped" -> LuauRuntime.SignalProxy(this, obj.stoppedListeners)
            "DidLoop" -> LuauRuntime.SignalProxy(this, obj.didLoopListeners)
            "KeyframeReached" -> LuauRuntime.SignalProxy(this, obj.keyframeReachedListeners)
            "Play" -> NativeFn { args ->
                obj.state.play(
                    (args.getOrNull(0) as? Number)?.toFloat() ?: 0.1f,
                    (args.getOrNull(1) as? Number)?.toFloat() ?: 1f,
                    (args.getOrNull(2) as? Number)?.toFloat() ?: 1f
                )
                null
            }
            "Stop" -> NativeFn { args -> obj.state.stop((args.getOrNull(0) as? Number)?.toFloat() ?: 0.1f); null }
            "AdjustSpeed" -> NativeFn { args -> obj.state.adjustSpeed((args.getOrNull(0) as? Number)?.toFloat() ?: 1f); null }
            "AdjustWeight" -> NativeFn { args ->
                obj.state.adjustWeight((args.getOrNull(0) as? Number)?.toFloat() ?: 1f, (args.getOrNull(1) as? Number)?.toFloat() ?: 0.1f)
                null
            }
            "GetMarkerReachedSignal" -> NativeFn { args -> obj.getMarkerSignal(args.firstOrNull()?.toString() ?: "") }
            "IsA" -> NativeFn { args ->
                val cls = args.firstOrNull()?.toString() ?: ""
                cls == "AnimationTrack" || cls == "Instance"
            }
            else -> unimplemented("AnimationTrack", k)
        }
        is ConnectionProxy -> when (k) {
            "Connected", "connected" -> obj.connected
            "Disconnect", "disconnect" -> NativeFn { obj.disconnect(); null }
            else -> unimplemented("RBXScriptConnection", k)
        }
        is LuauRuntime.SignalProxy -> when (k) {
            "Connect", "connect" -> NativeFn { args ->
                val fn = args.firstOrNull() ?: return@NativeFn null
                val callCtx = coroutineContext[LuauCallContext]
                val callerScript = (fn as? ScriptFn)?.scriptName?.ifEmpty { null } ?: callCtx?.scriptName ?: ""
                val callerRunCtx = callCtx?.runContext ?: ScriptRunContext.Server
                obj.connect({ callArgs -> callCallable(fn, callArgs) }, once = false, scriptName = callerScript, runContext = callerRunCtx)
            }
            "Once", "once" -> NativeFn { args ->
                val fn = args.firstOrNull() ?: return@NativeFn null
                val callCtx = coroutineContext[LuauCallContext]
                val callerScript = (fn as? ScriptFn)?.scriptName?.ifEmpty { null } ?: callCtx?.scriptName ?: ""
                val callerRunCtx = callCtx?.runContext ?: ScriptRunContext.Server
                obj.connect({ callArgs -> callCallable(fn, callArgs) }, once = true, scriptName = callerScript, runContext = callerRunCtx)
            }
            "Wait", "wait" -> NativeFn { obj.awaitNext() }
            else -> unimplemented("RBXScriptSignal", k)
        }
        is RbxEnumItem -> when (k) {
            "Name" -> obj.name
            "Value" -> obj.value.toDouble()
            "EnumType" -> obj.enumType
            else -> unimplemented("EnumItem", k)
        }
        is Enum<*> -> when (k) {
            "Name" -> obj.name
            "Value" -> when (obj) {
                is RbxMaterial -> obj.enumValue.toDouble()
                is PartShape -> obj.token.toDouble()
                is NormalId -> obj.token.toDouble()
                else -> obj.ordinal.toDouble()
            }
            else -> unimplemented("EnumItem", k)
        }
        else -> unimplemented(obj?.javaClass?.simpleName ?: "nil", k)
    }
}
