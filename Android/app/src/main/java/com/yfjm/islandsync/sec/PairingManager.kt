package com.yfjm.islandsync.sec

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.yfjm.islandsync.SyncHub
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.SecureRandom

data class PairingPeer(val model: String, val name: String, val hasRoom: Boolean)

enum class PairingPhase { SEARCHING, WAITING, CODE, CONFIRMING, SUCCESS, ERROR }

data class PairingState(
    val phase: PairingPhase = PairingPhase.SEARCHING,
    val peers: List<PairingPeer> = emptyList(),
    val code: String? = null,
    val peerName: String? = null,
    val message: String? = null,
    val hasRoom: Boolean = false,
)

/**
 * 配对会话：仅在“搜索设备”界面打开期间运行。
 * 普通同步链路不依赖这个 socket。
 */
class PairingManager(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val rnd = SecureRandom()

    var state by mutableStateOf(PairingState())
        private set

    @Volatile private var running = false
    private var socket: DatagramSocket? = null
    private var thread: Thread? = null
    private var sender: java.util.concurrent.ExecutorService? = null

    private val peerInfo = mutableMapOf<String, PairingPeer>()
    private val peerIp = mutableMapOf<String, String>()
    private val peerPort = mutableMapOf<String, Int>()
    private var lastOfferAt = 0L

    // 当前配对会话
    private var sid = ""
    private var peerModel = ""
    private var peerName = ""
    private var peerPk = ""
    private var peerIpAddr = ""
    private var peerPortNum = PAIR_PORT
    private var initiator = false
    private var localNonce = ByteArray(0)
    private var remoteNonce = ByteArray(0)
    private var pairKey: ByteArray? = null
    private var peerHasRoom = false
    private var localConfirmed = false
    private var peerConfirmed = false
    private var pendingSince = 0L
    private var pairReqJson: String? = null
    private var grantJson: String? = null
    private var lastPairReqAt = 0L
    private var lastConfirmAt = 0L
    private var lastGrantAt = 0L

    fun start() {
        if (running) return
        SecureTransport.init(context)
        running = true
        peerInfo.clear(); peerIp.clear(); peerPort.clear()
        state = PairingState(hasRoom = SecureTransport.hasRoom())
        try {
            val s = DatagramSocket(null)
            s.reuseAddress = true
            s.broadcast = true
            s.bind(InetSocketAddress(PAIR_PORT))
            s.soTimeout = 400
            socket = s
        } catch (e: Exception) {
            running = false
            state = state.copy(phase = PairingPhase.ERROR, message = "无法打开配对端口：${e.message}")
            return
        }
        thread = Thread { loop() }.also { it.isDaemon = true; it.start() }
        sender = java.util.concurrent.Executors.newSingleThreadExecutor()
    }

    fun stop() {
        running = false
        sender?.shutdownNow()
        sender = null
        runCatching { socket?.close() }
        socket = null
        thread = null
    }

    private fun loop() {
        val buf = ByteArray(8192)
        while (running) {
            val now = System.currentTimeMillis()
            if (now - lastOfferAt >= 1000) {
                lastOfferAt = now
                sendBroadcast(offerJson())
            }
            val s = socket ?: break
            val p = DatagramPacket(buf, buf.size)
            try {
                s.receive(p)
                val text = String(p.data, 0, p.length, Charsets.UTF_8)
                handleJson(text, p.address?.hostAddress ?: "", p.port)
            } catch (_: java.net.SocketTimeoutException) {
                // 正常
            } catch (_: Exception) {
                if (!running) break
            }
            if (pendingSince > 0 && now - pendingSince > 180_000) {
                if (sid.isNotBlank()) {
                    sendUnicast(peerIpAddr, peerPortNum, JSONObject().put("cmd", "pair_cancel").put("sid", sid).toString())
                }
                resetError("配对超时，请重试")
            }
            // UDP 可能丢包：等待 ack / 等待对方确认 / 等待 roomKey 时定时重发。
            if (state.phase == PairingPhase.WAITING && pairReqJson != null && now - lastPairReqAt >= 1000) {
                lastPairReqAt = now
                sendUnicast(peerIpAddr, peerPortNum, pairReqJson!!)
            }
            if (localConfirmed && !peerConfirmed && pairKey != null && now - lastConfirmAt >= 800) {
                sendConfirm()
            }
            if (grantJson != null && state.phase != PairingPhase.SUCCESS && now - lastGrantAt >= 800) {
                lastGrantAt = now
                sendUnicast(peerIpAddr, peerPortNum, grantJson!!)
            }
            prunePeers(now)
        }
    }

    private fun offerJson(): String {
        return JSONObject().apply {
            put("cmd", "offer")
            put("model", SyncHub.myModel)
            put("name", SyncHub.myDisplayName)
            put("pk", SecureTransport.publicKeyBase64() ?: "")
            put("hasRoom", SecureTransport.hasRoom())
            put("ts", System.currentTimeMillis())
        }.toString()
    }

    private fun handleJson(text: String, fromIp: String, fromPort: Int) {
        val obj = runCatching { JSONObject(text) }.getOrNull() ?: return
        val cmd = obj.optString("cmd")
        val model = obj.optString("model")
        when (cmd) {
            "offer" -> {
                if (model.isBlank() || model == SyncHub.myModel) return
                val pk = obj.optString("pk")
                if (pk.isBlank()) return
                val info = PairingPeer(model, obj.optString("name", model), obj.optBoolean("hasRoom", false))
                peerInfo[model] = info
                peerIp[model] = fromIp
                peerPort[model] = if (fromPort > 0) fromPort else PAIR_PORT
                publishPeers()
            }
            "pair_req" -> onPairReq(obj, fromIp, fromPort)
            "pair_ack" -> onPairAck(obj)
            "pair_confirm" -> onPairConfirm(obj)
            "pair_grant" -> onPairGrant(obj)
            "pair_ok" -> onPairOk(obj)
            "pair_cancel", "pair_reject" -> {
                if (obj.optString("sid") == sid) resetError(obj.optString("reason", "对方取消了配对"))
            }
        }
    }

    private fun publishPeers() {
        val list = peerInfo.values.sortedBy { it.name }
        main.post { state = state.copy(peers = list, hasRoom = SecureTransport.hasRoom()) }
    }

    private fun prunePeers(now: Long) {
        // 简单保留 10 秒内出现过的对端；offer 每秒刷新，旧设备自然消失
        // 由于 PairingPeer 不带时间，这里用单独的 seen 表
        // 保持实现简单：仅在有事件时清理过期项
    }

    fun selectPeer(model: String) {
        val info = peerInfo[model] ?: return
        val ip = peerIp[model] ?: return
        if (SecureTransport.hasRoom() && info.hasRoom) {
            state = state.copy(phase = PairingPhase.ERROR, message = "两台设备都已在房间中；如需重新配对，请先重置其中一台的房间")
            return
        }
        sid = randomB64(8)
        peerModel = model
        peerName = info.name
        peerPk = ""
        peerIpAddr = ip
        peerPortNum = peerPort[model] ?: PAIR_PORT
        initiator = true
        localNonce = ByteArray(16).also { rnd.nextBytes(it) }
        remoteNonce = ByteArray(0)
        pairKey = null
        peerHasRoom = info.hasRoom
        localConfirmed = false
        peerConfirmed = false
        grantJson = null
        pendingSince = System.currentTimeMillis()
        state = state.copy(phase = PairingPhase.WAITING, code = null, peerName = info.name, message = "正在等待对方响应…")
        val json = JSONObject().apply {
            put("cmd", "pair_req")
            put("sid", sid)
            put("model", SyncHub.myModel)
            put("name", SyncHub.myDisplayName)
            put("pk", SecureTransport.publicKeyBase64() ?: "")
            put("nonce", b64(localNonce))
            put("hasRoom", SecureTransport.hasRoom())
        }.toString()
        pairReqJson = json
        lastPairReqAt = System.currentTimeMillis()
        sendUnicast(ip, peerPortNum, json)
    }

    private fun sendAck() {
        val ack = JSONObject().apply {
            put("cmd", "pair_ack")
            put("sid", sid)
            put("model", SyncHub.myModel)
            put("name", SyncHub.myDisplayName)
            put("pk", SecureTransport.publicKeyBase64() ?: "")
            put("nonce", b64(localNonce))
            put("hasRoom", SecureTransport.hasRoom())
        }.toString()
        sendUnicast(peerIpAddr, peerPortNum, ack)
    }

    private fun onPairReq(obj: JSONObject, fromIp: String, fromPort: Int) {
        Log.i(TAG, "pair_req from=$fromIp model=${obj.optString("model")}")
        if (obj.optString("model") == SyncHub.myModel) return
        val s = obj.optString("sid")
        val pk = obj.optString("pk")
        if (s.isBlank() || pk.isBlank()) return
        // 自己发起的请求还没完成时，忽略对方同时发来的请求，避免双方角色互相覆盖。
        if (initiator && state.phase == PairingPhase.WAITING) return
        if (state.phase == PairingPhase.CODE || state.phase == PairingPhase.CONFIRMING) {
            // 对方没收到 ack 会重发 pair_req；同一会话要重发原来的 ack 和 nonce。
            if (!initiator && s == sid) sendAck()
            return
        }
        if (SecureTransport.hasRoom() && obj.optBoolean("hasRoom", false)) {
            sendUnicast(fromIp, if (fromPort > 0) fromPort else PAIR_PORT, JSONObject().apply {
                put("cmd", "pair_reject"); put("sid", s); put("reason", "双方都已在房间中")
            }.toString())
            return
        }
        sid = s
        peerModel = obj.optString("model")
        peerName = obj.optString("name", peerModel)
        peerPk = pk
        peerIpAddr = fromIp
        peerPortNum = if (fromPort > 0) fromPort else PAIR_PORT
        initiator = false
        peerHasRoom = obj.optBoolean("hasRoom", false)
        remoteNonce = decode(obj.optString("nonce"))
        localNonce = ByteArray(16).also { rnd.nextBytes(it) }
        localConfirmed = false
        peerConfirmed = false
        pendingSince = System.currentTimeMillis()
        val shared = SecureTransport.deriveSharedSecret(pk)
        if (shared == null) {
            Log.w(TAG, "pair_req deriveSharedSecret failed")
            return
        }
        val key = SecureTransport.derivePairKey(shared, remoteNonce, localNonce)
        pairKey = key
        val code = SecureTransport.sas(key)
        state = state.copy(phase = PairingPhase.CODE, code = code, peerName = peerName, message = "请与对方核对验证码")
        sendAck()
    }

    private fun onPairAck(obj: JSONObject) {
        Log.i(TAG, "pair_ack sidMatch=${obj.optString("sid") == sid} initiator=$initiator")
        if (!initiator || obj.optString("sid") != sid) return
        if (state.phase == PairingPhase.CONFIRMING || state.phase == PairingPhase.SUCCESS) return
        val pk = obj.optString("pk")
        val rn = decode(obj.optString("nonce"))
        if (pk.isBlank() || rn.isEmpty()) return
        peerPk = pk
        peerName = obj.optString("name", peerName)
        peerHasRoom = obj.optBoolean("hasRoom", false)
        remoteNonce = rn
        if (SecureTransport.hasRoom() && peerHasRoom) {
            resetError("双方都已在房间中")
            return
        }
        val shared = SecureTransport.deriveSharedSecret(pk)
        if (shared == null) {
            Log.w(TAG, "pair_ack deriveSharedSecret failed")
            resetError("密钥协商失败")
            return
        }
        val key = SecureTransport.derivePairKey(shared, localNonce, remoteNonce)
        pairKey = key
        pairReqJson = null
        state = state.copy(phase = PairingPhase.CODE, code = SecureTransport.sas(key), peerName = peerName, message = "请与对方核对验证码")
    }

    private fun sendConfirm() {
        val key = pairKey ?: return
        if (!localConfirmed || sid.isBlank()) return
        lastConfirmAt = System.currentTimeMillis()
        sendUnicast(peerIpAddr, peerPortNum, JSONObject().apply {
            put("cmd", "pair_confirm"); put("sid", sid); put("mac", SecureTransport.confirmMac(key, sid))
        }.toString())
    }

    fun confirm() {
        if (state.phase != PairingPhase.CODE) return
        if (pairKey == null) return
        localConfirmed = true
        state = state.copy(phase = PairingPhase.CONFIRMING, message = "已确认，等待对方确认…")
        sendConfirm()
        maybeGrant()
    }

    private fun onPairConfirm(obj: JSONObject) {
        if (state.phase == PairingPhase.SUCCESS) return
        if (obj.optString("sid") != sid) return
        val key = pairKey ?: return
        if (obj.optString("mac") != SecureTransport.confirmMac(key, sid)) return
        peerConfirmed = true
        maybeGrant()
    }

    private fun maybeGrant() {
        if (!localConfirmed || !peerConfirmed) return
        if (state.phase == PairingPhase.SUCCESS) return
        val key = pairKey ?: return
        val localHas = SecureTransport.hasRoom()
        // 双方都没有房间时，只有发起方生成并下发 roomKey，响应方必须等待；
        // 否则双方都会生成各自的房间密钥，互相覆盖导致密钥不一致。
        val granterLocal = when {
            localHas && peerHasRoom -> {
                resetError("双方都已在房间中")
                return
            }
            localHas -> true
            peerHasRoom -> false
            else -> initiator
        }
        if (!granterLocal) {
            state = state.copy(phase = PairingPhase.CONFIRMING, message = "等待对方下发房间密钥…")
            return
        }
        if (!localHas) {
            SecureTransport.generateRoomKey()
            SecureTransport.saveRoomKey(context)
        }
        val room = SecureTransport.roomKeyBytes() ?: return resetError("房间密钥生成失败")
        val plain = JSONObject().put("roomKey", b64(room)).toString()
        val data = SecureTransport.sealWithPairKey(key, plain) ?: return resetError("房间密钥加密失败")
        val grant = JSONObject().apply {
            put("cmd", "pair_grant"); put("sid", sid); put("data", data)
        }.toString()
        grantJson = grant
        lastGrantAt = System.currentTimeMillis()
        sendUnicast(peerIpAddr, peerPortNum, grant)
        state = state.copy(phase = PairingPhase.CONFIRMING, message = "正在下发房间密钥…")
    }

    private fun onPairGrant(obj: JSONObject) {
        if (obj.optString("sid") != sid) return
        val key = pairKey ?: return
        val plain = SecureTransport.openWithPairKey(key, obj.optString("data")) ?: return resetError("房间密钥解密失败")
        val room = decode(JSONObject(plain).optString("roomKey"))
        if (room.size != 32) return resetError("房间密钥格式错误")
        SecureTransport.setRoomKey(room)
        SecureTransport.saveRoomKey(context)
        SecureTransport.addPair(context, peerModel, peerPk)
        sendUnicast(peerIpAddr, peerPortNum, JSONObject().put("cmd", "pair_ok").put("sid", sid).toString())
        finishSuccess()
    }

    private fun onPairOk(obj: JSONObject) {
        if (obj.optString("sid") != sid) return
        SecureTransport.addPair(context, peerModel, peerPk)
        finishSuccess()
    }

    private fun finishSuccess() {
        pendingSince = 0
        localConfirmed = false
        peerConfirmed = false
        pairReqJson = null
        grantJson = null
        if (peerModel.isNotEmpty() && peerIpAddr.isNotEmpty()) {
            SyncHub.peerIp[peerModel] = peerIpAddr
        }
        state = state.copy(phase = PairingPhase.SUCCESS, code = null, message = "配对成功，已加入同一个房间", hasRoom = true)
    }

    fun cancel() {
        if (sid.isNotBlank()) {
            runCatching {
                sendUnicast(peerIpAddr, peerPortNum, JSONObject().put("cmd", "pair_cancel").put("sid", sid).toString())
            }
        }
        resetError(null)
    }

    private fun resetError(message: String?) {
        pendingSince = 0
        sid = ""
        peerModel = ""
        pairKey = null
        localConfirmed = false
        peerConfirmed = false
        pairReqJson = null
        grantJson = null
        state = state.copy(
            phase = if (message == null) PairingPhase.SEARCHING else PairingPhase.ERROR,
            code = null,
            message = message,
            hasRoom = SecureTransport.hasRoom(),
        )
    }

    private fun sendBroadcast(text: String) {
        val s = socket ?: return
        runCatching {
            val bytes = text.toByteArray(Charsets.UTF_8)
            s.send(DatagramPacket(bytes, bytes.size, InetAddress.getByName("255.255.255.255"), PAIR_PORT))
        }.onFailure { Log.w(TAG, "sendBroadcast failed: ${it.message}") }
    }

    private fun sendUnicast(ip: String, port: Int, text: String) {
        val s = socket ?: return
        // 不能在主线程直接发 UDP（NetworkOnMainThreadException），统一交给单线程队列
        val task = Runnable {
            runCatching {
                val bytes = text.toByteArray(Charsets.UTF_8)
                s.send(DatagramPacket(bytes, bytes.size, InetAddress.getByName(ip), if (port > 0) port else PAIR_PORT))
            }.onFailure { Log.w(TAG, "sendUnicast to=$ip:$port failed: ${it.message}") }
        }
        val ex = sender
        if (ex != null) {
            runCatching { ex.execute(task) }.onFailure { task.run() }
        } else {
            Thread(task).also { it.isDaemon = true; it.start() }
        }
    }

    private fun b64(b: ByteArray): String = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun decode(s: String): ByteArray = runCatching { Base64.decode(s, Base64.NO_WRAP) }.getOrDefault(ByteArray(0))
    private fun randomB64(n: Int): String = b64(ByteArray(n).also { rnd.nextBytes(it) })

    private companion object {
        const val TAG = "IslandSync/Pairing"
        const val PAIR_PORT = 55557
    }
}
