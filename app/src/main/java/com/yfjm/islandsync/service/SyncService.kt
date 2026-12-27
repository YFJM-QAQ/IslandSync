package com.yfjm.islandsync.service

import com.yfjm.islandsync.SyncHub

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.service.notification.NotificationListenerService
import android.util.Base64
import android.util.Log
import com.yfjm.islandsync.collect.MediaCollector
import com.yfjm.islandsync.core.Envelope
import com.yfjm.islandsync.core.EventEntry
import com.yfjm.islandsync.core.Proto
import com.yfjm.islandsync.core.Protocol
import com.yfjm.islandsync.core.RuntimeFlags
import com.yfjm.islandsync.net.MulticastLink
import com.yfjm.islandsync.ui.IslandController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * 前台服务：组播链路 + 采集 + 协议分发 + 呈现。
 *
 * 1.0 分发规则：
 *   all  → 整组替换对方分区
 *   del  → 删除（幂等）
 *   get  → 单播回送大内容（封面）
 *   put  → 分片重组 + 缓存
 *   ota  → 反向控制，调真实播放器
 */
class SyncService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var link: MulticastLink? = null

    /** model → 最后一次收到帧的时间 */
    private val lastSeen = mutableMapOf<String, Long>()

    /** model → 已应用的最大 ver */
    private val lastVer = mutableMapOf<String, Long>()

    /** all 分页缓冲：model → (ver, pageIdx → entries) */
    private val pageBuf = mutableMapOf<String, Pair<Long, MutableMap<Int, List<EventEntry>>>>()
    private val pageStartedAt = mutableMapOf<String, Long>()

    /** put 分片缓冲：msgId → 状态 */
    private class PutBuf(val model: String, val eid: String, val part: String, val size: Int, val total: Int) {
        val chunks = mutableMapOf<Int, String>()
        val startedAt = System.currentTimeMillis()
    }

    private val putBufs = mutableMapOf<String, PutBuf>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startAsForeground()

        SyncHub.loadIdentity(this)
        com.yfjm.islandsync.sec.SecureTransport.init(this)
        IslandController.attach(this)

        // 进程重启后系统不会自动重连通知监听，显式请求
        runCatching {
            NotificationListenerService.requestRebind(
                ComponentName(this, IslandNotificationListener::class.java)
            )
        }.onFailure { Log.w(SyncHub.TAG, "requestRebind: ${it.message}") }

        MediaCollector.ensureStarted(this)

        SyncHub.loadNetConfig(this)
        val l = MulticastLink(SyncHub.mcastGroup, SyncHub.mcastPort)
        // 按「组播开关」的持久化状态决定启动时是否加入组播组
        l.open(this, RuntimeFlags.multicastOn(this))
        link = l
        SyncHub.attach(l)
        SyncHub.log("服务已启动，组播 ${SyncHub.mcastGroup}:${SyncHub.mcastPort}")

        IslandController.render(SyncHub.store.objects)

        scope.launch {
            l.receiveBlocking { from, text -> handle(from, text) }
        }

        // 周期 all + 在线判定（1s 巡检）
        scope.launch {
            while (true) {
                delay(1000)
                val now = System.currentTimeMillis()
                val timeout = com.yfjm.islandsync.core.AdvancedConfig.peerTimeoutMs(this@SyncService)
                val stale = lastSeen.filterValues { now - it > timeout }.keys
                stale.forEach {
                    lastSeen.remove(it)
                    lastVer.remove(it)
                    val n = SyncHub.store.clearOrigin(it)
                    if (n > 0) {
                        IslandController.render(SyncHub.store.objects)
                        SyncHub.log("离线清理：$it（$n 个岛）")
                        Log.i(SyncHub.TAG, "peer offline: $it cleared=$n")
                    }
                }
            }
        }

        // 通知监听不被绑定 → 采集和"转发别人的通知"都不会工作。
        // MIUI/HyperOS 有时不会自动重连，这里前 2 分钟每 10 秒重试一次。
        scope.launch {
            repeat(12) {
                val bound = runCatching {
                    val svc = getSystemService(android.app.NotificationManager::class.java)
                    svc != null
                }.getOrDefault(true)
                runCatching {
                    NotificationListenerService.requestRebind(
                        ComponentName(this@SyncService, IslandNotificationListener::class.java)
                    )
                }
                delay(10_000)
            }
        }

        // all 周期广播
        scope.launch {
            while (true) {
                delay(com.yfjm.islandsync.core.AdvancedConfig.allPeriodMs(this@SyncService))
                runCatching { broadcastAll() }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        SyncHub.log("服务已停止")
        runCatching { MediaCollector.shutdown() }
        runCatching { IslandController.shutdown() }
        link?.close()
        link = null
        SyncHub.detach()
        scope.cancel()
        super.onDestroy()
    }

    // ================= 组播发送 all =================

    private fun broadcastAll() {
        val model = SyncHub.myModel
        if (model.isEmpty()) return
        val entries = SyncHub.store.entriesOf(model)
        val ver = SyncHub.nextVer(this)
        SyncHub.multicast(Protocol.all(model, ver, entries, null, SyncHub.myDisplayName))
            .onFailure { Log.w(SyncHub.TAG, "all mcast failed: ${it.message}") }
    }

    // ================= 收帧分发 =================

    private fun handle(from: String, text: String) {
        // 普通链路只接受房间密钥加密帧；明文业务帧一律丢弃。
        if (!text.startsWith("sec:room:")) {
            Log.w(SyncHub.TAG, "drop non-secure frame from=$from")
            return
        }
        val plain = com.yfjm.islandsync.sec.SecureTransport.openRoom(text.removePrefix("sec:room:"))
        if (plain == null) {
            Log.w(SyncHub.TAG, "sec decrypt failed from=$from")
            return
        }
        Protocol.parse(plain)
            .onSuccess { env -> dispatch(env, from) }
            .onFailure { e ->
                Log.w(SyncHub.TAG, "parse failed from=$from: ${e.message} raw=${plain.take(100)}")
            }
    }

    private fun dispatch(env: Envelope, from: String) {
        val mine = SyncHub.myModel

        // 自环：通告类命令里 model 是自己 → 丢弃
        if (env.model == mine && env.cmd in setOf(Proto.ALL, Proto.DEL)) {
            Log.d(SyncHub.TAG, "loop-back dropped cmd=${env.cmd}")
            return
        }

        // ver 去重（只有通告类带 ver）
        val ver = env.ver
        var isNewPeer = false
        if (ver != null) {
            val last = lastVer[env.model] ?: 0L
            if (ver <= last) {
                Log.d(SyncHub.TAG, "stale dropped cmd=${env.cmd} ver=$ver <= $last model=${env.model}")
                return
            }
            isNewPeer = !lastVer.containsKey(env.model)
            lastVer[env.model] = ver
        }

        lastSeen[env.model] = System.currentTimeMillis()
        SyncHub.peerLastSeen[env.model] = System.currentTimeMillis()
        SyncHub.peerIp[env.model] = from

        // 名字随 all 带过来；新设备首次出现时补一轮 all
        if (env.cmd in setOf(Proto.ALL, Proto.DEL)) {
            env.name?.takeIf { it.isNotEmpty() }?.let { SyncHub.peerNames[env.model] = it }
            if (isNewPeer) {
                SyncHub.log("发现设备：${SyncHub.peerNames[env.model] ?: env.model} ($from)")
                scope.launch { runCatching { broadcastAll() } }
            }
        }

        when (env.cmd) {
            Proto.ALL -> onAll(env)
            Proto.DEL -> onDel(env)
            Proto.GET -> onGet(env, from)
            Proto.PUT -> onPut(env)
            Proto.OTA -> onOta(env)
            else -> Log.w(SyncHub.TAG, "未处理命令: ${env.cmd}")
        }
    }

    private fun onAll(env: Envelope) {
        val p = env.payload ?: return
        val arr = p.getJSONArray("events")
        val entries = ArrayList<EventEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            entries += EventEntry(
                eid = o.getString("eid"),
                type = o.getString("type"),
                created = o.getLong("created"),
                content = if (o.has("content")) Protocol.contentToString(o.get("content")) else null,
            )
        }

        val page = if (p.has("page")) p.getJSONObject("page") else null
        if (page == null) {
            SyncHub.store.replacePartition(env.model, entries)
        } else {
            val idx = page.getInt("idx")
            val total = page.getInt("total")
            val (ver, pages) = pageBuf.getOrPut(env.model) { (env.ver ?: 0L) to mutableMapOf() }
            if (ver != env.ver) {
                pageBuf[env.model] = (env.ver ?: 0L) to mutableMapOf()
            }
            pageBuf[env.model]!!.second[idx] = entries
            pageStartedAt[env.model] = System.currentTimeMillis()
            if (pageBuf[env.model]!!.second.size >= total) {
                val merged = pageBuf[env.model]!!.second.toSortedMap().values.flatten()
                pageBuf.remove(env.model)
                pageStartedAt.remove(env.model)
                SyncHub.store.replacePartition(env.model, merged)
            } else {
                if (System.currentTimeMillis() - (pageStartedAt[env.model] ?: 0) > 5000) {
                    pageBuf.remove(env.model)
                }
                return
            }
        }

        IslandController.render(SyncHub.store.objects)
        val n = SyncHub.store.byModel(env.model).size
        Log.i(SyncHub.TAG, "APPLIED all model=${env.model} ver=${env.ver} events=$n")
        SyncHub.log("← ${env.model} all  $n 个岛")
    }

    private fun onDel(env: Envelope) {
        val eid = env.eid ?: return
        val removed = SyncHub.store.removeEvent(env.model, eid)
        IslandController.render(SyncHub.store.objects)
        Log.i(SyncHub.TAG, "APPLIED del model=${env.model} eid=$eid ver=${env.ver} removed=$removed")
        SyncHub.log("← ${env.model} del  ${env.model}:$eid")
    }

    // ---------------- get / put（大内容） ----------------

    private fun onGet(env: Envelope, from: String) {
        val eid = env.eid ?: return
        val parts = env.payload?.optJSONArray("parts") ?: return
        for (i in 0 until parts.length()) {
            val part = parts.getString(i)
            if (part != "cover") {
                replyPut(env.model, eid, part, error = "unsupported", toIp = from)
                continue
            }
            val bytes = MediaCollector.current()?.coverBytes(eid)
            if (bytes == null || bytes.isEmpty()) {
                replyPut(env.model, eid, part, error = "unsupported", toIp = from)
                continue
            }
            if (bytes.size > Proto.MAX_BLOB) {
                replyPut(env.model, eid, part, error = "too_large", toIp = from)
                continue
            }
            sendPutChunks(env.model, eid, part, bytes, from)
        }
    }

    private fun replyPut(model: String, eid: String, part: String, error: String, toIp: String) {
        SyncHub.unicastTo(toIp, Protocol.putError(model, eid, part, error))
    }

    private fun sendPutChunks(model: String, eid: String, part: String, bytes: ByteArray, toIp: String) {
        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        val chunkSize = 1000
        val total = ((b64.length + chunkSize - 1) / chunkSize).coerceAtLeast(1)
        val msgId = "$eid-$part"
        scope.launch {
            for (idx in 0 until total) {
                val from = idx * chunkSize
                val to = minOf(from + chunkSize, b64.length)
                val data = b64.substring(from, to)
                SyncHub.unicastTo(
                    toIp,
                    Protocol.put(model, eid, part, "image/jpeg", bytes.size, data, msgId, idx, total),
                )
                if (idx % 8 == 7) delay(10)
            }
            Log.i(SyncHub.TAG, "put sent: $msgId total=$total size=${bytes.size}")
            SyncHub.log("→ 封面已发送 $msgId（${total} 片，${bytes.size}B）")
        }
    }

    private fun onPut(env: Envelope) {
        val eid = env.eid ?: return
        val p = env.payload ?: return

        if (p.has("error")) {
            SyncHub.log("← ${env.model} put 失败: ${p.getString("error")} ($eid)")
            return
        }

        val part = p.getString("part")
        val size = p.getInt("size")
        val data = p.optString("data", "")
        val msgId = p.optString("msgId", "")
        val total = p.optInt("total", 1)
        val idx = p.optInt("idx", 0)

        if (total == 1 && msgId.isEmpty()) {
            storeBlob(env.model, eid, part, data, size)
            return
        }

        val buf = putBufs.getOrPut(msgId) { PutBuf(env.model, eid, part, size, total) }
        buf.chunks[idx] = data
        // 清理超时缓冲
        val now = System.currentTimeMillis()
        putBufs.entries.removeAll { now - it.value.startedAt > 5000 }
        if (buf.chunks.size >= buf.total) {
            val joined = (0 until buf.total).mapNotNull { buf.chunks[it] }.joinToString("")
            putBufs.remove(msgId)
            storeBlob(env.model, eid, part, joined, size)
        }
    }

    private fun storeBlob(model: String, eid: String, part: String, b64: String, size: Int) {
        runCatching {
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            if (bytes.size != size) {
                Log.w(SyncHub.TAG, "blob size mismatch: got=${bytes.size} want=$size")
                return@runCatching
            }
            val obj = SyncHub.store.find("$model:$eid")
            val content = obj?.content ?: ""
            val target = com.yfjm.islandsync.ui.CoverStore.file(this, model, eid, content)
            com.yfjm.islandsync.ui.CoverStore.clearOld(this, model, eid, target)
            target.writeBytes(bytes)
            IslandController.render(SyncHub.store.objects)
            SyncHub.log("← ${model} 收到 $part（${bytes.size}B）")
        }.onFailure { Log.w(SyncHub.TAG, "storeBlob: ${it.message}") }
    }

    // ---------------- ota（反向控制） ----------------

    private fun onOta(env: Envelope) {
        if (env.model != SyncHub.myModel) return   // 不是给我的
        val p = env.payload ?: return
        val action = p.optString("action", "")
        if (action.isEmpty()) return
        val args = if (p.has("args")) p.getJSONObject("args") else null

        val err = MediaCollector.current()?.handleOta(env.eid, action, args)
        if (err == null) {
            SyncHub.log("← ota $action 已执行")
        } else {
            SyncHub.log("← ota $action 失败: $err")
            Log.w(SyncHub.TAG, "ota failed action=$action err=$err")
        }
        IslandController.render(SyncHub.store.objects)

        // ota 执行后强制广播两轮 all（立即 + 约 0.5 秒后）：
        // 控制方（另一台手机 / PC）能立刻看到新的播放状态
        broadcastAll()
        scope.launch {
            delay(520)
            runCatching { broadcastAll() }
        }
    }

    // ================= 前台通知 =================

    private fun startAsForeground() {
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("岛际通")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.e(SyncHub.TAG, "startForeground failed: ${e.javaClass.simpleName} ${e.message}")
        }
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "设备同步（静默）", NotificationManager.IMPORTANCE_MIN).apply {
                description = "保持跨设备同步链路在线"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_SECRET
            }
        )
        // 旧通知渠道已替换为静默新渠道，旧渠道直接移除。
        nm.deleteNotificationChannel(LEGACY_CHANNEL_ID)
    }

    private companion object {
        const val CHANNEL_ID = "sync_service_quiet"
        const val LEGACY_CHANNEL_ID = "sync_service"
        const val NOTIFICATION_ID = 1001
    }
}






