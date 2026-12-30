package com.yfjm.islandsync.collect

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.yfjm.islandsync.service.IslandNotificationListener
import com.yfjm.islandsync.SyncHub
import com.yfjm.islandsync.core.LyricsService
import com.yfjm.islandsync.core.MediaContent
import com.yfjm.islandsync.core.Protocol
import com.yfjm.islandsync.ui.IslandController
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 本机媒体采集器（1.0）。
 *
 * 只做三件事：
 *   1. 把系统里的播放会话变成「自己的岛」（写本地自己分区）
 *   2. 结构变化 → 组播 all（200ms 节流）；周期同步由 all（2s）负责
 *   3. 承接反向控制（ota）：按 action 调真实播放器
 *
 * 不再逐条拼报文 —— 全部走 Protocol 的信封。
 */
class MediaCollector(private val context: Context) {

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val msm: MediaSessionManager? = context.getSystemService(MediaSessionManager::class.java)
    private val component = ComponentName(context, IslandNotificationListener::class.java)

    /** 包名 → eid（同一播放会话复用同一 eid） */
    private val eidByPackage = mutableMapOf<String, String>()

    /** eid → 元信息 */
    private val typeByEid = mutableMapOf<String, String>()
    private val createdByEid = mutableMapOf<String, Long>()

    /** 活跃 eid 表：生成查重，删除时移除，保证永不复用 */
    private val activeEids = linkedSetOf<String>()

    /** 节流表 */
    private var lastAllAt = 0L
    private var pendingAll = false
    /** 包名 → 当前歌曲 key：切歌时触发一次歌词拉取 */
    private val lyricKeyByPackage = mutableMapOf<String, String>()

    private var running = false
    private var tick = 0

    private val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener {
        main.post { sync() }
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!running) return
            tick++
            main.post { sync() }
            main.postDelayed(this, 1000)
        }
    }

    // ---------------- 生命周期 ----------------

    fun start() {
        if (running) return
        running = true
        runCatching {
            msm?.addOnActiveSessionsChangedListener(sessionsChanged, component)
        }.onFailure { Log.w(TAG, "addOnActiveSessionsChangedListener: ${it.message}") }
        main.post { sync() }
        main.postDelayed(ticker, 1000)
    }

    fun stop() {
        running = false
        main.removeCallbacks(ticker)
        runCatching { msm?.removeOnActiveSessionsChangedListener(sessionsChanged) }
    }

    // ---------------- 采集主循环 ----------------

    private fun sync() {
        val controllers = safeControllers()
        val alive = linkedSetOf<String>()
        var structureChanged = false

        controllers.forEach { c ->
            val md = c.metadata ?: return@forEach
            val title = md.getString(MediaMetadata.METADATA_KEY_TITLE)
                ?: md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
                ?: return@forEach
            val artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                ?: c.packageName

            val playing = c.playbackState?.state == PlaybackState.STATE_PLAYING
            val durMs = md.getLong(MediaMetadata.METADATA_KEY_DURATION)
            val posMs = currentPositionMs(md, c.playbackState)
            val posAtMs = System.currentTimeMillis()
            val progress = if (durMs > 0L) {
                ((posMs * 100L) / durMs).toInt().coerceIn(0, 100)
            } else {
                if (playing) 50 else 0
            }
            // 百分比仍发给旧端；新端用毫秒 pos + posAt 本地推算
            val mediaContent = MediaContent(
                title, artist, progress, playing, posMs, durMs, posAtMs,
            )
            val content = mediaContent.encode()

            // 本机播放源：切歌时异步拉歌词并落到本机独立 .lrc 文件
            val lyricKey = "${mediaContent.title}|${mediaContent.artist}|${mediaContent.durationMs}"
            if (lyricKeyByPackage[c.packageName] != lyricKey) {
                lyricKeyByPackage[c.packageName] = lyricKey
                LyricsService.fetchAsync(context, mediaContent)
            }

            val model = SyncHub.myModel
            if (model.isEmpty()) return@forEach

            val existing = eidByPackage[c.packageName]
            if (existing == null) {
                // 新会话 → 新 eid → 本地建岛 + 组播 all（结构变化）
                val eid = newEid()
                eidByPackage[c.packageName] = eid
                typeByEid[eid] = "media"
                createdByEid[eid] = System.currentTimeMillis()
                alive += eid
                SyncHub.store.localCreate(model, eid, "media", createdByEid[eid]!!, content)
                structureChanged = true
                SyncHub.log("采集：$title - $artist")
            } else {
                alive += existing
                SyncHub.store.localUpdate(model, existing, content)
            }
        }

        // 会话结束 → 本地删除 + 组播 del
        (eidByPackage.values.toSet() - alive).forEach { eid ->
            eidByPackage.entries.removeAll { it.value == eid }
            activeEids.remove(eid)
            val type = typeByEid.remove(eid) ?: "media"
            createdByEid.remove(eid)
            SyncHub.store.localDelete(SyncHub.myModel, eid)
            sendDel(eid)
            structureChanged = true
            SyncHub.log("采集：会话结束 $eid ($type)")
        }

        if (structureChanged) scheduleAll()
        IslandController.render(SyncHub.store.objects)
    }

    private fun scheduleAll() {
        if (pendingAll) return
        val now = System.currentTimeMillis()
        val wait = (ALL_THROTTLE_MS - (now - lastAllAt)).coerceAtLeast(0L)
        pendingAll = true
        main.postDelayed({
            pendingAll = false
            sendAll()
        }, wait)
    }

    // ---------------- 发送 ----------------

    private fun sendAll() {
        val model = SyncHub.myModel
        if (model.isEmpty()) return
        val entries = SyncHub.store.entriesOf(model)
        val ver = SyncHub.nextVer(context)
        lastAllAt = System.currentTimeMillis()
        scope.launch {
            withContext(Dispatchers.IO) { SyncHub.multicast(Protocol.all(model, ver, entries)) }
                .onSuccess { Log.i(TAG, "mcast all ver=$ver events=${entries.size}") }
                .onFailure { Log.w(TAG, "all 发送失败: ${it.message}") }
        }
    }

    private fun sendDel(eid: String) {
        val model = SyncHub.myModel
        val ver = SyncHub.nextVer(context)
        scope.launch {
            withContext(Dispatchers.IO) { SyncHub.multicast(Protocol.del(model, eid, ver)) }
                .onFailure { Log.w(TAG, "del 发送失败: ${it.message}") }
        }
    }

    // ---------------- 反向控制（ota） ----------------

    /**
     * 执行对方发来的控制指令。
     * @return null = 成功；否则为失败原因
     */
    fun handleOta(eid: String?, action: String, args: org.json.JSONObject?): String? {
        // 设备级动作（音量/静音）：不依赖媒体会话，先处理
        if (action == "volume" || action == "mute") {
            val am = context.getSystemService(android.media.AudioManager::class.java)
                ?: return "no_session"
            if (action == "volume") {
                val value = args?.optInt("value", -1) ?: -1
                if (value !in 0..100) return "bad_args"
                val max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
                am.setStreamVolume(
                    android.media.AudioManager.STREAM_MUSIC,
                    (value * max / 100).coerceIn(0, max),
                    0,
                )
            } else {
                am.adjustStreamVolume(
                    android.media.AudioManager.STREAM_MUSIC,
                    android.media.AudioManager.ADJUST_MUTE,
                    0,
                )
            }
            SyncHub.log("ota → $action 已执行（设备音量）")
            return null
        }

        val packageName = eid?.let { e -> eidByPackage.entries.firstOrNull { it.value == e }?.key }
        val controller = packageName?.let { pkg -> safeControllers().firstOrNull { it.packageName == pkg } }
            ?: safeControllers().firstOrNull()
            ?: return "no_session"

        val tc = controller.transportControls
        when (action) {
            "play" -> tc.play()
            "pause" -> tc.pause()
            "toggle" -> {
                val playing = controller.playbackState?.state == PlaybackState.STATE_PLAYING
                if (playing) tc.pause() else tc.play()
            }
            "next" -> tc.skipToNext()
            "prev" -> tc.skipToPrevious()
            "stop" -> tc.stop()
            "seek" -> {
                val pos = args?.optInt("position", -1) ?: -1
                if (pos < 0) return "bad_args"
                tc.seekTo(pos * 1000L)
            }
            "dismiss" -> {
                if (eid == null) return "bad_args"
                return dismiss(eid)
            }
            else -> return "unknown_action"
        }
        SyncHub.log("ota → $action 已执行（${controller.packageName}）")
        return null
    }

    private fun dismiss(eid: String): String? {
        val model = SyncHub.myModel
        if (SyncHub.store.findEid(model, eid) == null) return "not_found"
        eidByPackage.entries.removeAll { it.value == eid }
        activeEids.remove(eid)
        typeByEid.remove(eid)
        createdByEid.remove(eid)
        SyncHub.store.localDelete(model, eid)
        sendDel(eid)
        scheduleAll()
        IslandController.render(SyncHub.store.objects)
        return null
    }

    // ---------------- 封面（get/put 用） ----------------

    /** 取某个 eid 对应会话的封面（JPEG 字节）；没有则 null */
    fun coverBytes(eid: String): ByteArray? {
        val pkg = eidByPackage.entries.firstOrNull { it.value == eid }?.key ?: return null
        val c = safeControllers().firstOrNull { it.packageName == pkg } ?: return null
        val md = c.metadata ?: return null

        // ① 位图直给（少数播放器）
        val art = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        if (art != null) return compress(art)

        // ② 绝大多数播放器只给 URI —— 自己去取
        val uri = md.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
            ?: md.getString(MediaMetadata.METADATA_KEY_ART_URI)
            ?: md.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)
        if (!uri.isNullOrBlank()) {
            val bmp = runCatching {
                context.contentResolver.openInputStream(android.net.Uri.parse(uri))?.use {
                    android.graphics.BitmapFactory.decodeStream(it)
                }
            }.getOrNull()
            if (bmp != null) return compress(bmp)
        }
        return null
    }

    private fun compress(bmp: Bitmap): ByteArray? = runCatching {
        val scaled = scaleDown(bmp, 256)
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 72, out)
        out.toByteArray()
    }.getOrNull()

    private fun scaleDown(bmp: Bitmap, max: Int): Bitmap {
        val w = bmp.width
        val h = bmp.height
        if (w <= max && h <= max) return bmp
        val ratio = max.toFloat() / maxOf(w, h)
        return Bitmap.createScaledBitmap(bmp, (w * ratio).toInt(), (h * ratio).toInt(), true)
    }

    // ---------------- 工具 ----------------

    private fun safeControllers(): List<MediaController> = runCatching {
        msm?.getActiveSessions(component).orEmpty()
    }.getOrElse {
        Log.w(TAG, "getActiveSessions 失败（可能没给通知使用权）: ${it.javaClass.simpleName}")
        emptyList()
    }

    private fun currentPositionMs(md: MediaMetadata?, pb: PlaybackState?): Long {
        val dur = md?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        if (pb == null) return 0L
        var pos = pb.position
        if (pb.state == PlaybackState.STATE_PLAYING) {
            val elapsed = SystemClock.elapsedRealtime() - pb.lastPositionUpdateTime
            if (elapsed > 0L) {
                val speed = if (pb.playbackSpeed > 0f) pb.playbackSpeed else 1f
                pos += (elapsed * speed).toLong()
            }
        }
        if (pos < 0L) pos = 0L
        if (dur > 0L && pos > dur) pos = dur
        return pos
    }

    private fun progressPercent(md: MediaMetadata?, pb: PlaybackState?): Int {
        val dur = md?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val pos = currentPositionMs(md, pb)
        if (dur <= 0L) return if (pb?.state == PlaybackState.STATE_PLAYING) 50 else 0
        return ((pos * 100) / dur).toInt().coerceIn(0, 100)
    }

    /** 生成 4 位十六进制 eid，保证活跃表内不重复 */
    private fun newEid(): String {
        repeat(200) {
            val hex = String.format("%04x", kotlin.random.Random.nextInt(0x10000))
            if (activeEids.add(hex)) return hex
        }
        val fallback = (System.currentTimeMillis() and 0xFFFF).toString(16).padStart(4, '0')
        activeEids.add(fallback)
        return fallback
    }

    companion object {
        private const val TAG = "MediaCollector"
        private const val ALL_THROTTLE_MS = 200L

        private var inst: MediaCollector? = null

        fun ensureStarted(context: Context) {
            if (!com.yfjm.islandsync.core.RuntimeFlags.collectOn(context)) return
            if (inst == null) {
                inst = MediaCollector(context.applicationContext).also { it.start() }
                Log.i(TAG, "collector started")
            }
        }

        fun shutdown() {
            inst?.stop()
            inst = null
        }

        fun current(): MediaCollector? = inst
    }
}



