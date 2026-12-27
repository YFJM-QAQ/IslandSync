package com.yfjm.islandsync

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.SnapshotStateList
import com.yfjm.islandsync.core.Envelope
import com.yfjm.islandsync.core.ObjectStore
import com.yfjm.islandsync.core.Protocol
import com.yfjm.islandsync.net.MulticastLink
import com.yfjm.islandsync.collect.MediaCollector
import com.yfjm.islandsync.service.SyncService
import java.io.File
import java.util.concurrent.ConcurrentHashMap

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

    private var verDirty = 0

    // ---------------- 身份与序号 ----------------

    /**
     * 读取/生成设备身份，并恢复 ver。
     * 文件：filesDir/id.cfg
     *   short=7f3a
     *   ver=1024
     */
    fun loadIdentity(context: Context) {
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
    }

    fun log(line: String) {
        logs.add(0, line)
        while (logs.size > 200) logs.removeAt(logs.size - 1)
    }

    // ---------------- 发送 ----------------

    /** 组播：通告类命令（all / del），用房间密钥 AES-GCM 加密 */
    fun multicast(env: Envelope): Result<Unit> {
        val l = link ?: return Result.failure(IllegalStateException("同步服务还没起来"))
        val sealed = com.yfjm.islandsync.sec.SecureTransport.sealRoom(env.toJson())
            ?: return Result.failure(IllegalStateException("尚未配对，无法发送加密帧"))
        return l.send("sec:room:$sealed".toByteArray(Charsets.UTF_8))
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

