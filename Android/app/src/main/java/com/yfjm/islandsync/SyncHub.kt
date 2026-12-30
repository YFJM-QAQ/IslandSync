package com.yfjm.islandsync

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.SnapshotStateList
import com.yfjm.islandsync.core.Envelope
import com.yfjm.islandsync.core.ObjectStore
import com.yfjm.islandsync.core.Proto
import com.yfjm.islandsync.core.Protocol
import com.yfjm.islandsync.net.MulticastLink
import com.yfjm.islandsync.collect.MediaCollector
import com.yfjm.islandsync.service.SyncService
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 全局「同步中枢」。
 *
 * 身份：model = 机型 + 4 位短码（安装时生成，永久保存）
 * 序号：ver 单调递增，**持久化**，重启后从磁盘值 + 64 起步（保证不回退）
 */
object SyncHub {

    const val TAG = "IslandSync"

    /** 组播参数（可在 App 里改，存 net.cfg） */
    const val MCAST_PORT = 55556
    const val MCAST_GROUP = "239.255.42.99"

    @Volatile
    var mcastGroup: String = MCAST_GROUP

    @Volatile
    var mcastPort: Int = MCAST_PORT

    val store = ObjectStore()

    val logs: SnapshotStateList<String> = mutableStateListOf()

    @Volatile
    var link: MulticastLink? = null
        private set

    /** 本机身份：机型-短码 */
    @Volatile
    var myModel: String = ""

    /** 本机显示名（ro.product.marketname；如果它也是代号，查对照表） */
    @Volatile
    var myDisplayName: String = ""

    @Volatile
    var ver: Long = 0L
        private set

    /** model → 对方 IP（收到帧时记录，单播时使用） */
    val peerIp = ConcurrentHashMap<String, String>()

    /** model → 最后一次收到该设备任何帧的时间（用于 UI 显示在线状态） */
    val peerLastSeen = ConcurrentHashMap<String, Long>()

    /** model → 对端自己上报的设备真名（来自心跳的 name 字段） */
    val peerNames = ConcurrentHashMap<String, String>()

    /** 当前「选中」的岛 id：全局只有一条岛通知，跟着它走 */
    @Volatile
    var selectedIslandId: String? = null

    // ---------------- 2.1 单播兜底 / ACK ----------------
    /** 协议 2.1：组播 4 秒没收到就发 want_latest；单播 all 带 ACK；ota 带 reqId */
    private const val FALLBACK_MS = 4_000L
    private const val PREFERRED_MS = 20_000L
    private const val WANT_RETRY_MS = 1_000L
    private const val WANT_RENEW_MS = 5_000L
    private const val ACK_RETRY_MS = 300L
    private const val MAX_RETRIES = 2

    /** model → 对端声明的协议版本（只记录 sender=model 的命令） */
    val peerProto = ConcurrentHashMap<String, Int>()

    private val preferredUntil = ConcurrentHashMap<String, Long>()
    private val lastMulticastAll = ConcurrentHashMap<String, Long>()
    private val lastUnicastAll = ConcurrentHashMap<String, Long>()
    private val lastWantSent = ConcurrentHashMap<String, Long>()
    private val pendingAll = ConcurrentHashMap<String, PendingAll>()
    private val pendingOta = ConcurrentHashMap<String, PendingOta>()
    private val otaSeq = AtomicLong(0)

    @Volatile
    private var appContext: Context? = null

    private class PendingAll(
        val env: Envelope,
        val ip: String,
        var attempts: Int = 0,
        var nextAt: Long = 0L,
    )

    private class PendingOta(
        val env: Envelope,
        val reqId: String,
        val ip: String,
        var attempts: Int = 0,
        var nextAt: Long = 0L,
        val createdAt: Long = System.currentTimeMillis(),
    )

    private var verDirty = 0

    // ---------------- 身份与序号 ----------------

    /**
     * 读取/生成设备身份，并恢复 ver。
     * 文件：filesDir/id.cfg
     *   short=7f3a
     *   ver=1024
     */
    fun loadIdentity(context: Context) {
        appContext = context.applicationContext
        if (myModel.isNotEmpty()) return
        val f = File(context.filesDir, "id.cfg")
        var short = ""
        var storedVer = 0L
        if (f.exists()) {
            runCatching {
                f.readLines().forEach { raw ->
                    val line = raw.trim()
                    when {
                        line.startsWith("short=") -> short = line.removePrefix("short=").trim()
                        line.startsWith("ver=") -> storedVer = line.removePrefix("ver=").trim().toLongOrNull() ?: 0L
                    }
                }
            }
        }
        if (short.length != 4 || !short.all { it in "0123456789abcdef" }) {
            short = String.format("%04x", kotlin.random.Random.nextInt(0x10000))
        }
        myModel = "${Build.MODEL}-$short"
        runCatching { com.yfjm.islandsync.ui.DeviceNames.init(context) }
        myDisplayName = com.yfjm.islandsync.ui.DeviceNames.of(
            myModel,
            com.yfjm.islandsync.core.DeviceInfo.marketName(),
        )
        // 重启后从磁盘值 + 64 起步，绝不低于历史最大值
        ver = if (storedVer > 0) storedVer + 64 else 0L
        persistIdentity(context)
        log("本机身份：$myModel")
    }

    private fun persistIdentity(context: Context) {
        runCatching {
            File(context.filesDir, "id.cfg").writeText("short=${myModel.substringAfterLast('-')}\nver=$ver\n")
        }
    }

    /** 取下一个 ver（单调递增；每 16 次落盘一次，进程被杀也只会丢一点余量） */
    fun nextVer(context: Context): Long {
        ver += 1
        verDirty += 1
        if (verDirty >= 16) {
            verDirty = 0
            persistIdentity(context)
        }
        return ver
    }

    // ---------------- 生命周期 ----------------

    fun ensureStarted(context: Context) {
        context.applicationContext.startForegroundService(
            Intent(context, SyncService::class.java)
        )
    }

    /**
     * 一键退出：停服务 + 撤岛 + 撤胶囊 + 关采集。
     * 给"保活太强、退不出去"准备的出口 —— 点一下彻底停，不会再自己起来。
     */
    fun shutdownAll(context: Context) {
        val app = context.applicationContext
        runCatching { MediaCollector.shutdown() }
        runCatching { com.yfjm.islandsync.ui.IslandController.shutdown() }
        runCatching { app.stopService(Intent(app, SyncService::class.java)) }
        runCatching { link?.close() }
        link = null
        store.clear()
        selectedIslandId = null
        log("已退出运行")
    }

    // ---------------- 组播配置 ----------------

    fun loadNetConfig(context: Context) {
        // 高级选项（设置页「高级选项」开关里改的组播地址）优先于旧的 net.cfg
        runCatching {
            mcastGroup = com.yfjm.islandsync.core.AdvancedConfig.group(context)
            mcastPort = com.yfjm.islandsync.core.AdvancedConfig.port(context)
        }
    }

    /** 重启同步服务（改完组播地址后用） */
    fun restart(context: Context) {
        val app = context.applicationContext
        runCatching { app.stopService(Intent(app, SyncService::class.java)) }
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            runCatching { ensureStarted(app) }
        }, 700)
    }


    fun attach(l: MulticastLink) {
        link = l
    }

    fun detach() {
        link = null
        preferredUntil.clear()
        pendingAll.clear()
        pendingOta.clear()
        lastWantSent.clear()
        lastMulticastAll.clear()
        lastUnicastAll.clear()
    }

    private fun multicastSwitchOn(context: Context? = appContext): Boolean =
        context?.let { com.yfjm.islandsync.core.RuntimeFlags.multicastOn(it) } ?: true

    fun log(line: String) {
        logs.add(0, line)
        while (logs.size > 200) logs.removeAt(logs.size - 1)
    }

    // ---------------- 发送 ----------------

    private fun sealAndMulticast(env: Envelope): Result<Unit> {
        val l = link ?: return Result.failure(IllegalStateException("同步服务还没起来"))
        val sealed = com.yfjm.islandsync.sec.SecureTransport.sealRoom(env.toJson())
            ?: return Result.failure(IllegalStateException("尚未配对，无法发送加密帧"))
        return l.send("sec:room:$sealed".toByteArray(Charsets.UTF_8))
    }

    /** 组播：通告类命令（all / del），用房间密钥 AES-GCM 加密；普通 all 会镜像给单播优先 peer */
    fun multicast(env: Envelope): Result<Unit> {
        val result = sealAndMulticast(env)
        if (result.isSuccess && env.cmd == Proto.ALL && env.ackReq != true) {
            mirrorAllToPreferred(env)
        }
        return result
    }

    /** 只发组播、不镜像给单播优先 peer（OTA 响应专用：先单播给控制方，再单播后的单次组播） */
    fun multicastOnly(env: Envelope): Result<Unit> = sealAndMulticast(env)

    /**
     * OTA 执行后的响应：同一 ver 的 all 先单播给控制方，再组播一次给房间其他设备。
     * 不再发两次组播 all。
     */
    fun sendOtaAll(context: Context, controllerIp: String) {
        val model = myModel
        if (model.isEmpty()) return
        val entries = store.entriesOf(model)
        val ver = nextVer(context)
        val env = Protocol.all(model, ver, entries, null, myDisplayName)
        if (controllerIp.isNotEmpty()) {
            val unicastEnv = env.copy(ackReq = true, proto = Proto.VERSION)
            unicastTo(controllerIp, unicastEnv)
                .onFailure { log("ota 回包单播失败: ${it.message}") }
        }
        multicastOnly(env)
            .onFailure { log("ota 回包组播失败: ${it.message}") }
    }

    /** 单播：点对点命令（get / put / ota），同样用房间密钥加密 */
    fun unicast(model: String, env: Envelope): Result<Unit> {
        val l = link ?: return Result.failure(IllegalStateException("同步服务还没起来"))
        val ip = peerIp[model] ?: return Result.failure(IllegalStateException("不知道 $model 的 IP"))
        val sealed = com.yfjm.islandsync.sec.SecureTransport.sealRoom(env.toJson())
            ?: return Result.failure(IllegalStateException("尚未配对，无法发送加密帧"))
        return l.sendTo(ip, "sec:room:$sealed".toByteArray(Charsets.UTF_8))
    }

    fun unicastTo(ip: String, env: Envelope): Result<Unit> {
        val l = link ?: return Result.failure(IllegalStateException("同步服务还没起来"))
        val sealed = com.yfjm.islandsync.sec.SecureTransport.sealRoom(env.toJson())
            ?: return Result.failure(IllegalStateException("尚未配对，无法发送加密帧"))
        return l.sendTo(ip, "sec:room:$sealed".toByteArray(Charsets.UTF_8))
    }

    // ---------------- 2.1 可靠扩展 ----------------

    /** 收到组播 all（不带 ackReq）时调用 */
    fun noteMulticastAll(model: String) {
        lastMulticastAll[model] = System.currentTimeMillis()
    }

    /** 收到单播 all（带 ackReq）时调用 */
    fun noteUnicastAll(model: String) {
        lastUnicastAll[model] = System.currentTimeMillis()
    }

    fun recordPeerProto(model: String, proto: Int?) {
        if (proto != null && proto >= Proto.VERSION) peerProto[model] = proto
    }

    private fun sendUnicastAll(peer: String, base: Envelope, ip: String) {
        if (!multicastSwitchOn()) return
        val l = link ?: return
        val env = base.copy(ackReq = true, proto = Proto.VERSION)
        val sealed = com.yfjm.islandsync.sec.SecureTransport.sealRoom(env.toJson()) ?: return
        val r = l.sendTo(ip, "sec:room:$sealed".toByteArray(Charsets.UTF_8))
        if (r.isSuccess) {
            pendingAll[peer] = PendingAll(
                env = env,
                ip = ip,
                attempts = 0,
                nextAt = System.currentTimeMillis() + ACK_RETRY_MS,
            )
        }
    }

    private fun mirrorAllToPreferred(base: Envelope) {
        if (!multicastSwitchOn()) return
        val now = System.currentTimeMillis()
        for ((peer, until) in preferredUntil) {
            if (until <= now || peer == myModel) continue
            val ip = peerIp[peer] ?: continue
            sendUnicastAll(peer, base, ip)
        }
    }

    private fun sendWantLatest(peer: String, ip: String) {
        unicastTo(ip, Protocol.wantLatest(myModel, myDisplayName))
    }

    /** 4 秒组播静默兜底 + 单播 ACK/OTA 重试；由 SyncService 每 200ms 调用 */
    fun tickReliability(context: Context) {
        appContext = context.applicationContext
        if (!multicastSwitchOn(context)) {
            preferredUntil.clear()
            pendingAll.clear()
            pendingOta.clear()
            lastWantSent.clear()
            return
        }
        val now = System.currentTimeMillis()
        val l = link ?: return

        // 单播 all：没收到 ACK 就重发同一 ver
        for ((peer, p) in pendingAll.toMap()) {
            if (now < p.nextAt) continue
            if (p.attempts >= MAX_RETRIES) {
                pendingAll.remove(peer, p)
                continue
            }
            p.attempts += 1
            unicastTo(p.ip, p.env)
            p.nextAt = now + ACK_RETRY_MS * (p.attempts + 1)
        }

        // ota：同一个 reqId 重发，接收端按 reqId 去重
        for ((reqId, p) in pendingOta.toMap()) {
            if (now - p.createdAt > 30_000L) {
                pendingOta.remove(reqId, p)
                continue
            }
            if (now < p.nextAt) continue
            if (p.attempts >= MAX_RETRIES) {
                pendingOta.remove(reqId, p)
                log("ota 无 ACK，已停止重试：${p.env.payload?.optString("action") ?: "?"}")
                continue
            }
            p.attempts += 1
            unicastTo(p.ip, p.env)
            p.nextAt = now + ACK_RETRY_MS * (p.attempts + 1)
        }

        // 对每个支持 2.1 的 peer：组播 all 静默 ≥ 4s 就单播请求最新快照
        for ((peer, ip) in peerIp.toMap()) {
            if (peer == myModel) continue
            if ((peerProto[peer] ?: 0) < Proto.VERSION) continue
            val lastM = lastMulticastAll.getOrPut(peer) { now }
            if (now - lastM < FALLBACK_MS) continue
            val lastU = lastUnicastAll[peer] ?: 0L
            val interval = if (now - lastU < 2_000L) WANT_RENEW_MS else WANT_RETRY_MS
            if (now - (lastWantSent[peer] ?: 0L) < interval) continue
            lastWantSent[peer] = now
            sendWantLatest(peer, ip)
        }
    }

    /** 收到 want_latest：把请求方加入单播优先名单，并回一份最新 all */
    fun handleWantLatest(context: Context, env: Envelope, from: String) {
        if (env.model == myModel) return
        if ((env.proto ?: 0) < Proto.VERSION) return
        appContext = context.applicationContext
        peerIp[env.model] = from
        env.name?.takeIf { it.isNotEmpty() }?.let { peerNames[env.model] = it }
        peerProto[env.model] = env.proto ?: Proto.VERSION
        preferredUntil[env.model] = System.currentTimeMillis() + PREFERRED_MS
        val model = myModel
        if (model.isEmpty()) return
        lastMulticastAll.putIfAbsent(env.model, System.currentTimeMillis())
        log("↔ ${peerNames[env.model] ?: env.model} want_latest：单播兜底")
        // 直接发一轮 all：组播 + 给所有单播优先 peer 的单播副本（含请求方）
        val entries = store.entriesOf(model)
        val ver = nextVer(context)
        multicast(Protocol.all(model, ver, entries, null, myDisplayName))
    }

    /** 收到 ack（all ver 或 ota reqId） */
    fun handleAck(env: Envelope) {
        val p = env.payload ?: return
        when (p.optString("kind")) {
            "all" -> {
                val ver = p.optLong("ver", -1L)
                val pending = pendingAll[env.model]
                if (pending != null && pending.env.ver == ver) {
                    pendingAll.remove(env.model, pending)
                }
            }
            "ota" -> {
                val reqId = p.optString("reqId", "")
                if (reqId.isEmpty()) return
                val pending = pendingOta[reqId] ?: return
                pendingOta.remove(reqId, pending)
                val ok = p.optBoolean("ok", true)
                val error = p.optString("error", "")
                log("← ${env.model} ota ACK ${if (ok) "成功" else "失败"}" +
                    if (error.isNotEmpty()) "：$error" else "")
            }
        }
    }

    /**
     * 发送 ota：对端支持 2.1 时带 reqId + ACK + 有限重试；
     * 旧对端保持 2.0 单次发送。
     */
    fun sendOta(
        targetModel: String,
        eid: String?,
        action: String,
        args: JSONObject? = null,
        source: String = "界面",
    ): Result<Unit> {
        val ip = peerIp[targetModel]
        val reliable = ip != null && (peerProto[targetModel] ?: 0) >= Proto.VERSION
        if (!reliable) {
            val env = Protocol.ota(targetModel, eid, action, args)
            val r = unicast(targetModel, env)
            r.onSuccess { log("$source → ota $action 已发出") }
                .onFailure { log("$source → ota $action 失败: ${it.message}") }
            return r
        }
        val reqId = "$myModel-${System.currentTimeMillis().toString(16)}-${otaSeq.incrementAndGet()}"
        val env = Protocol.ota(targetModel, eid, action, args, reqId = reqId)
        val r = unicastTo(ip!!, env)
        if (r.isSuccess) {
            pendingOta[reqId] = PendingOta(
                env = env,
                reqId = reqId,
                ip = ip,
                attempts = 0,
                nextAt = System.currentTimeMillis() + ACK_RETRY_MS,
            )
            log("$source → ota $action（等待 ACK）")
        } else {
            log("$source → ota $action 失败: ${r.exceptionOrNull()?.message}")
        }
        return r
    }

    /** 离线清理时把该 peer 的兜底/重试状态一起清掉 */
    fun forgetPeer(model: String) {
        peerIp.remove(model)
        peerProto.remove(model)
        peerNames.remove(model)
        peerLastSeen.remove(model)
        preferredUntil.remove(model)
        lastMulticastAll.remove(model)
        lastUnicastAll.remove(model)
        lastWantSent.remove(model)
        pendingAll.remove(model)
        for ((reqId, p) in pendingOta.toMap()) {
            if (p.env.model == model) pendingOta.remove(reqId, p)
        }
    }

    // ---------------- 本地事件（通知类等）的发送快捷方式 ----------------

    private val bg = java.util.concurrent.Executors.newSingleThreadExecutor()

    fun sendOwnAll(context: Context) {
        val model = myModel
        if (model.isEmpty()) return
        val entries = store.entriesOf(model)
        val ver = nextVer(context)
        bg.execute { multicast(Protocol.all(model, ver, entries, null, myDisplayName)) }
    }

    /** 采集关闭：把本机所有岛 del 掉（对端收到后撤销），并从本地清掉 */
    fun sendDelAllLocal(context: Context) {
        val model = myModel
        if (model.isEmpty()) return
        val mine = store.local.filter { it.originDeviceId == model }
        if (mine.isEmpty()) return
        mine.forEach { o ->
            val ver = nextVer(context)
            runCatching { multicast(Protocol.del(model, o.eid, ver)) }
        }
        mine.forEach { store.localDelete(model, it.eid) }
        com.yfjm.islandsync.ui.IslandController.render(store.objects)
        log("采集关闭：del ${mine.size} 个岛")
    }
}

