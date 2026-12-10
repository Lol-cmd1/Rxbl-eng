package com.example.rbx.engine

import com.example.rbx.model.AvatarRigType
import com.example.rbx.model.CFrame
import com.example.rbx.model.Color3
import com.example.rbx.model.PartShape
import com.example.rbx.model.Vec3
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.sin

data class RemotePlayerState(
    val userId: Long,
    val name: String,
    val displayName: String,
    val pos: Vec3,
    val vel: Vec3 = Vec3.ZERO,
    val yawRad: Float = 0f,
    val rigType: AvatarRigType = AvatarRigType.R6,
    val animState: String = "Idle",
    val walkCycle: Float = 0f,
    val shirtColor: Color3 = Color3.fromRgb(13, 105, 172),
    val skinColor: Color3 = Color3.fromRgb(245, 205, 48),
    val pantsColor: Color3 = Color3.fromRgb(164, 189, 71),
    val lastUpdatedMs: Long = System.currentTimeMillis()
)

data class NetworkSessionState(
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val roomId: String = "lobby",
    val relayUrl: String = "",
    val peerCount: Int = 1,
    val pingMs: Int = 0,
    val statusText: String = "Offline (Single-Player)"
)

/**
 * WebSocket-based Roblox client-server replication & peer sync manager:
 * - Syncs remote player transforms, animation state, and avatar rigs across devices
 * - Replicates RemoteEvent & RemoteFunction traffic across connected peers
 * - Tracks NetworkOwnership (`BasePart:SetNetworkOwner`) and part transform deltas
 * - Broadcasts TextChatService messages across connected room participants
 */
class MultiplayerSessionManager {

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)
            .pingInterval(15, TimeUnit.SECONDS)
            .build()
    }

    private var webSocket: WebSocket? = null
    private var localUserId: Long = 1001L
    private var localPlayerName: String = "Player1"
    private var localDisplayName: String = "Builder"
    private var lastBroadcastNs: Long = 0L

    private val remotePlayers = ConcurrentHashMap<String, RemotePlayerState>()
    private val partNetworkOwners = ConcurrentHashMap<String, String>() // part.id -> playerName or "Server"

    private val _sessionState = MutableStateFlow(NetworkSessionState())
    val sessionState: StateFlow<NetworkSessionState> = _sessionState.asStateFlow()

    var onRemotePlayerJoined: ((RemotePlayerState) -> Unit)? = null
    var onRemotePlayerLeft: ((String) -> Unit)? = null
    var onRemoteEventReceived: ((eventId: String, senderName: String, targetName: String?, args: List<Any?>) -> Unit)? = null
    var onPartTransformReceived: ((partId: String, cframe: CFrame, velocity: Vec3) -> Unit)? = null
    var onChatReceived: ((sender: String, text: String) -> Unit)? = null

    fun configureLocalIdentity(userId: Long, name: String, displayName: String) {
        localUserId = userId
        localPlayerName = name
        localDisplayName = displayName
    }

    fun connect(relayUrl: String, roomId: String = "default") {
        val cleanUrl = relayUrl.trim()
        if (cleanUrl.isEmpty()) {
            disconnect()
            return
        }
        disconnect()
        val sep = if (cleanUrl.contains('?')) "&" else "?"
        val fullUrl = "$cleanUrl${sep}room=${java.net.URLEncoder.encode(roomId, "UTF-8")}&user=$localUserId"
        _sessionState.value = NetworkSessionState(
            connected = false,
            connecting = true,
            roomId = roomId,
            relayUrl = cleanUrl,
            peerCount = 1 + remotePlayers.size,
            statusText = "Connecting to $roomId..."
        )
        runCatching {
            val req = Request.Builder().url(fullUrl).build()
            webSocket = client.newWebSocket(req, object : WebSocketListener() {
                override fun onOpen(ws: WebSocket, response: Response) {
                    _sessionState.value = NetworkSessionState(
                        connected = true,
                        connecting = false,
                        roomId = roomId,
                        relayUrl = cleanUrl,
                        peerCount = 1 + remotePlayers.size,
                        statusText = "Connected ($roomId)"
                    )
                    sendEnvelope(
                        JSONObject().apply {
                            put("type", "join")
                            put("room", roomId)
                            put("userId", localUserId)
                            put("name", localPlayerName)
                            put("displayName", localDisplayName)
                        }
                    )
                }

                override fun onMessage(ws: WebSocket, text: String) {
                    handleIncomingJson(text)
                }

                override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                    _sessionState.value = NetworkSessionState(
                        connected = false,
                        connecting = false,
                        roomId = roomId,
                        relayUrl = cleanUrl,
                        peerCount = 1,
                        statusText = "Disconnected"
                    )
                }

                override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                    _sessionState.value = NetworkSessionState(
                        connected = false,
                        connecting = false,
                        roomId = roomId,
                        relayUrl = cleanUrl,
                        peerCount = 1,
                        statusText = "Relay error: ${t.message ?: "offline"}"
                    )
                }
            })
        }.onFailure { err ->
            _sessionState.value = NetworkSessionState(
                connected = false,
                connecting = false,
                roomId = roomId,
                relayUrl = cleanUrl,
                peerCount = 1,
                statusText = "Invalid relay URL: ${err.message}"
            )
        }
    }

    fun disconnect() {
        runCatching {
            sendEnvelope(JSONObject().apply {
                put("type", "leave")
                put("name", localPlayerName)
            })
            webSocket?.close(1000, "Client left")
        }
        webSocket = null
        val names = remotePlayers.keys.toList()
        remotePlayers.clear()
        names.forEach { onRemotePlayerLeft?.invoke(it) }
        _sessionState.value = NetworkSessionState(
            connected = false,
            connecting = false,
            peerCount = 1,
            statusText = "Offline (Single-Player)"
        )
    }

    fun getRemotePlayers(): List<RemotePlayerState> = remotePlayers.values.toList()

    fun upsertSimulatedOrRemotePlayer(state: RemotePlayerState) {
        val isNew = !remotePlayers.containsKey(state.name)
        remotePlayers[state.name] = state
        refreshPeerCount()
        if (isNew) onRemotePlayerJoined?.invoke(state)
    }

    fun removeRemotePlayer(name: String) {
        if (remotePlayers.remove(name) != null) {
            refreshPeerCount()
            onRemotePlayerLeft?.invoke(name)
        }
    }

    fun setNetworkOwner(partId: String, ownerName: String?) {
        if (ownerName.isNullOrBlank()) {
            partNetworkOwners[partId] = "Server"
        } else {
            partNetworkOwners[partId] = ownerName
        }
        sendEnvelope(JSONObject().apply {
            put("type", "owner")
            put("partId", partId)
            put("owner", ownerName ?: "Server")
        })
    }

    fun getNetworkOwner(partId: String): String = partNetworkOwners[partId] ?: "Server"

    fun broadcastAvatarState(pos: Vec3, vel: Vec3, yawRad: Float, rigType: AvatarRigType, animState: String) {
        val ws = webSocket ?: return
        val nowNs = System.nanoTime()
        if (nowNs - lastBroadcastNs < 45_000_000L) return // ~22 Hz state replication
        lastBroadcastNs = nowNs

        val msg = JSONObject().apply {
            put("type", "avatar")
            put("userId", localUserId)
            put("name", localPlayerName)
            put("displayName", localDisplayName)
            put("x", pos.x.toDouble())
            put("y", pos.y.toDouble())
            put("z", pos.z.toDouble())
            put("vx", vel.x.toDouble())
            put("vy", vel.y.toDouble())
            put("vz", vel.z.toDouble())
            put("yaw", yawRad.toDouble())
            put("rig", rigType.name)
            put("anim", animState)
            put("ts", System.currentTimeMillis())
        }
        ws.send(msg.toString())
    }

    fun broadcastPartCFrame(partId: String, cf: CFrame, velocity: Vec3) {
        val ws = webSocket ?: return
        val msg = JSONObject().apply {
            put("type", "part")
            put("sender", localPlayerName)
            put("partId", partId)
            put("x", cf.position.x.toDouble())
            put("y", cf.position.y.toDouble())
            put("z", cf.position.z.toDouble())
            put("r00", cf.r00.toDouble()); put("r01", cf.r01.toDouble()); put("r02", cf.r02.toDouble())
            put("r10", cf.r10.toDouble()); put("r11", cf.r11.toDouble()); put("r12", cf.r12.toDouble())
            put("r20", cf.r20.toDouble()); put("r21", cf.r21.toDouble()); put("r22", cf.r22.toDouble())
            put("vx", velocity.x.toDouble()); put("vy", velocity.y.toDouble()); put("vz", velocity.z.toDouble())
        }
        ws.send(msg.toString())
    }

    fun sendRemoteEvent(eventId: String, targetName: String?, args: List<Any?>) {
        val ws = webSocket ?: return
        val arr = JSONArray()
        for (a in args) arr.put(encodeArg(a))
        ws.send(
            JSONObject().apply {
                put("type", "remote")
                put("eventId", eventId)
                put("sender", localPlayerName)
                if (targetName != null) put("target", targetName)
                put("args", arr)
            }.toString()
        )
    }

    fun broadcastChat(sender: String, text: String) {
        val ws = webSocket ?: return
        ws.send(
            JSONObject().apply {
                put("type", "chat")
                put("sender", sender)
                put("text", text)
            }.toString()
        )
    }

    fun buildRemoteAvatarLimbs(elapsedSec: Float): List<AvatarLimbRender> {
        if (remotePlayers.isEmpty()) return emptyList()
        val list = ArrayList<AvatarLimbRender>(remotePlayers.size * 6)
        for (rp in remotePlayers.values) {
            val speedSq = rp.vel.x * rp.vel.x + rp.vel.z * rp.vel.z
            val swing = if (speedSq > 0.5f) sin(elapsedSec * 9f + rp.userId) * 0.52f else 0f
            val rootCf = CFrame.fromTranslation(rp.pos.x, rp.pos.y, rp.pos.z) * CFrame.fromAnglesXYZ(0f, rp.yawRad, 0f)
            val headCf = rootCf * CFrame.fromTranslation(0f, 1.55f, 0f)
            val leftArmCf = rootCf * CFrame.fromTranslation(-1.5f, 0.85f, 0f) * CFrame.fromAnglesXYZ(-swing, 0f, 0f) * CFrame.fromTranslation(0f, -0.85f, 0f)
            val rightArmCf = rootCf * CFrame.fromTranslation(1.5f, 0.85f, 0f) * CFrame.fromAnglesXYZ(swing, 0f, 0f) * CFrame.fromTranslation(0f, -0.85f, 0f)
            val leftLegCf = rootCf * CFrame.fromTranslation(-0.5f, -1.0f, 0f) * CFrame.fromAnglesXYZ(swing, 0f, 0f) * CFrame.fromTranslation(0f, -1.0f, 0f)
            val rightLegCf = rootCf * CFrame.fromTranslation(0.5f, -1.0f, 0f) * CFrame.fromAnglesXYZ(-swing, 0f, 0f) * CFrame.fromTranslation(0f, -1.0f, 0f)

            list.add(AvatarLimbRender(headCf, Vec3(1.25f, 1.15f, 1.25f), rp.skinColor, PartShape.Block, isHead = true))
            list.add(AvatarLimbRender(rootCf, Vec3(2.0f, 2.0f, 1.0f), rp.shirtColor))
            list.add(AvatarLimbRender(leftArmCf, Vec3(0.95f, 2.0f, 0.95f), rp.skinColor))
            list.add(AvatarLimbRender(rightArmCf, Vec3(0.95f, 2.0f, 0.95f), rp.skinColor))
            list.add(AvatarLimbRender(leftLegCf, Vec3(0.95f, 2.0f, 0.95f), rp.pantsColor))
            list.add(AvatarLimbRender(rightLegCf, Vec3(0.95f, 2.0f, 0.95f), rp.pantsColor))
        }
        return list
    }

    private fun handleIncomingJson(raw: String) {
        runCatching {
            val obj = JSONObject(raw)
            when (obj.optString("type")) {
                "join" -> {
                    val name = obj.optString("name")
                    if (name.isBlank() || name == localPlayerName) return
                    val state = RemotePlayerState(
                        userId = obj.optLong("userId", name.hashCode().toLong()),
                        name = name,
                        displayName = obj.optString("displayName", name),
                        pos = Vec3(0f, 8f, 0f)
                    )
                    upsertSimulatedOrRemotePlayer(state)
                }
                "leave" -> {
                    val name = obj.optString("name")
                    if (name.isNotBlank() && name != localPlayerName) {
                        removeRemotePlayer(name)
                    }
                }
                "avatar" -> {
                    val name = obj.optString("name")
                    if (name.isBlank() || name == localPlayerName) return
                    val state = RemotePlayerState(
                        userId = obj.optLong("userId", name.hashCode().toLong()),
                        name = name,
                        displayName = obj.optString("displayName", name),
                        pos = Vec3(obj.optDouble("x", 0.0).toFloat(), obj.optDouble("y", 6.0).toFloat(), obj.optDouble("z", 0.0).toFloat()),
                        vel = Vec3(obj.optDouble("vx", 0.0).toFloat(), obj.optDouble("vy", 0.0).toFloat(), obj.optDouble("vz", 0.0).toFloat()),
                        yawRad = obj.optDouble("yaw", 0.0).toFloat(),
                        rigType = if (obj.optString("rig") == "R15") AvatarRigType.R15 else AvatarRigType.R6,
                        animState = obj.optString("anim", "Idle")
                    )
                    upsertSimulatedOrRemotePlayer(state)
                }
                "remote" -> {
                    val sender = obj.optString("sender")
                    if (sender == localPlayerName) return
                    val target = obj.optString("target").takeIf { it.isNotBlank() }
                    if (target != null && target != localPlayerName) return
                    val arr = obj.optJSONArray("args")
                    val args = if (arr != null) (0 until arr.length()).map { decodeArg(arr.get(it)) } else emptyList()
                    onRemoteEventReceived?.invoke(obj.optString("eventId"), sender, target, args)
                }
                "part" -> {
                    if (obj.optString("sender") == localPlayerName) return
                    val partId = obj.optString("partId")
                    val cf = CFrame(
                        Vec3(obj.optDouble("x").toFloat(), obj.optDouble("y").toFloat(), obj.optDouble("z").toFloat()),
                        obj.optDouble("r00", 1.0).toFloat(), obj.optDouble("r01", 0.0).toFloat(), obj.optDouble("r02", 0.0).toFloat(),
                        obj.optDouble("r10", 0.0).toFloat(), obj.optDouble("r11", 1.0).toFloat(), obj.optDouble("r12", 0.0).toFloat(),
                        obj.optDouble("r20", 0.0).toFloat(), obj.optDouble("r21", 0.0).toFloat(), obj.optDouble("r22", 1.0).toFloat()
                    )
                    val vel = Vec3(obj.optDouble("vx", 0.0).toFloat(), obj.optDouble("vy", 0.0).toFloat(), obj.optDouble("vz", 0.0).toFloat())
                    onPartTransformReceived?.invoke(partId, cf, vel)
                }
                "owner" -> {
                    val partId = obj.optString("partId")
                    val owner = obj.optString("owner", "Server")
                    partNetworkOwners[partId] = owner
                }
                "chat" -> {
                    val sender = obj.optString("sender")
                    val text = obj.optString("text")
                    if (sender != localPlayerName && text.isNotBlank()) {
                        onChatReceived?.invoke(sender, text)
                    }
                }
            }
        }
    }

    private fun refreshPeerCount() {
        val cur = _sessionState.value
        _sessionState.value = cur.copy(peerCount = 1 + remotePlayers.size)
    }

    private fun sendEnvelope(obj: JSONObject) {
        webSocket?.send(obj.toString())
    }

    private fun encodeArg(v: Any?): Any = when (v) {
        null -> JSONObject.NULL
        is Boolean, is String -> v
        is Number -> v.toDouble()
        is Vec3 -> JSONObject().apply { put("_t", "Vec3"); put("x", v.x); put("y", v.y); put("z", v.z) }
        is Color3 -> JSONObject().apply { put("_t", "Color3"); put("r", v.r); put("g", v.g); put("b", v.b) }
        else -> v.toString()
    }

    private fun decodeArg(v: Any?): Any? = when (v) {
        null, JSONObject.NULL -> null
        is JSONObject -> when (v.optString("_t")) {
            "Vec3" -> Vec3(v.optDouble("x").toFloat(), v.optDouble("y").toFloat(), v.optDouble("z").toFloat())
            "Color3" -> Color3(v.optDouble("r").toFloat(), v.optDouble("g").toFloat(), v.optDouble("b").toFloat())
            else -> v.toString()
        }
        is Number -> v.toDouble()
        else -> v
    }

    fun release() {
        disconnect()
    }
}
