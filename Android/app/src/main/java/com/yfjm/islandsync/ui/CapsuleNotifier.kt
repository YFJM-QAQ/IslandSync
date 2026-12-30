package com.yfjm.islandsync.ui

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.util.Log
import com.yfjm.islandsync.R
import com.yfjm.islandsync.SyncHub
import com.yfjm.islandsync.core.LyricDoc
import com.yfjm.islandsync.core.LyricStore
import com.yfjm.islandsync.core.Lyrics
import com.yfjm.islandsync.core.MediaContent
import com.yfjm.islandsync.core.SyncObject
import com.yfjm.islandsync.vivo.VivoCompanionBridge
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * 把「岛对象」映射成系统通知 —— 这才是用户真正看到的「岛」。
 *
 * 一条「岛」= 一条通知，通知 id 由 island.id 的 hash 决定，于是：
 *   add → notify 新 id（岛出现）
 *   状态变化 → notify 同一个 id（系统原地更新，不闪）
 *   del → cancel 该 id（岛消失）
 * 胶囊生命周期和对象生命周期一一对应。
 *
 * ⚠️ 关于 Live Updates（Android 16 的灵动岛级能力）
 * 编译用的 SDK 是 37，但真机可能是 36 —— 有些 API 在 36.0 上根本不存在，
 * 直接调用会抛 NoSuchMethodError（不是 Exception，是 Error）。
 * 所以下面全部「先探测、再调用」，探测不到就优雅退化：
 *   有 Live Updates → ProgressStyle + promoted ongoing + 状态栏 chip 文本
 *   没有            → 普通常驻通知 + 内置进度条
 * 这样同一份 APK 在新旧设备上都不会崩。
 */
class CapsuleNotifier(private val context: Context) {

    private val nm = context.getSystemService(NotificationManager::class.java)

    /**
     * 整个 App 只用这一条通知 → 系统里只有一个超级岛。
     * （之前是"每个岛一条通知"，3 个岛就占了 3 个岛位，别的应用上不了岛。）
     */
    private var posted = false

    /**
     * 能力探测（三者要分开判断）：
     *   hasProgressStyle —— 有没有 Notification.ProgressStyle（Android 16 起，OS3 也有）
     *   hasChip          —— 有没有 setShortCriticalText（右侧短文本 = 百分比）
     *   hasPromoteSetter —— 有没有 setRequestPromotedOngoing（OS3 **没有**，靠置标志位）
     *
     * 以前把三者绑在一起判断，导致 OS3 上整块样式被跳过，岛看起来是"朴素通知"而不是 OS4 样式。
     */
    private val hasProgressStyle: Boolean by lazy {
        Build.VERSION.SDK_INT >= 36 && runCatching {
            Class.forName("android.app.Notification\$ProgressStyle")
        }.isSuccess
    }

    private val hasChip: Boolean by lazy {
        runCatching {
            Notification.Builder::class.java.getMethod("setShortCriticalText", String::class.java)
        }.isSuccess
    }

    private val hasPromoteSetter: Boolean by lazy {
        runCatching {
            Notification.Builder::class.java
                .getMethod("setRequestPromotedOngoing", Boolean::class.javaPrimitiveType)
        }.isSuccess
    }

    init {
        ensureChannel()
    }

    /**
     * 只渲染「选中的那个岛」，全局一条通知。
     * 这样系统里永远只有一个超级岛，不会占满槽位、也不会挡住别的应用上岛。
     */
    /** 上一次通知的"可见内容签名"，用于跳过无意义重建 */
    private var lastSignature: String? = null
    private var lastNotifyAt = 0L

    /** vivo 分包通道的节流状态，与本地通知分开 */
    private var lastCompanionSignature: String? = null
    private var lastCompanionAt = 0L

    /**
     * 选出要展示的那一个岛，并同步 selectedIslandId / 请求封面。
     * 本地通知与 vivo 分包共用同一套选择规则。
     */
    private fun selectForDisplay(objects: List<SyncObject>): SyncObject? {
        val selected = objects.firstOrNull { it.id == SyncHub.selectedIslandId }
            ?: objects.firstOrNull { it.originDeviceId == SyncHub.myModel }
            ?: objects.firstOrNull()
            ?: return null
        SyncHub.selectedIslandId = selected.id
        maybeRequestCover(selected)
        return selected
    }

    fun render(objects: List<SyncObject>) {
        // 优先显示本机采集到的岛，没有才显示对端的
        val selected = selectForDisplay(objects) ?: run {
            cancelAll()
            return
        }

        val media = MediaContent.decode(selected.content)
        // identity = 换歌/换歌手/换播放状态 —— 这类变化立即重建
        // 进度变化（同一首歌）最多 2 秒重建一次，避免系统把岛反复摘下挂上
        val identity = "${selected.id}|${media?.title}|${media?.artist}|${media?.playing}"
        val now = System.currentTimeMillis()
        if (identity == lastSignature && posted && now - lastNotifyAt < REBUILD_MIN_MS) return
        lastSignature = identity
        lastNotifyAt = now

        runCatching { nm.notify(SINGLE_ID, build(selected)) }
            .onFailure { Log.w(TAG, "notify failed: ${it.message}") }
        posted = true
    }

    /**
     * 为 vivo 通信分包准备展示数据。
     *
     * 选岛、封面、主题色、标题/歌手/进度都在主包完成；小包只负责把这份
     * payload 变成系统通知。封面缩成 96px JPEG，避免跨进程 Intent 过大。
     * 返回 null 表示同一内容在节流窗口内无需重发。
     */
    fun buildCompanionPayload(objects: List<SyncObject>): Bundle? {
        val selected = selectForDisplay(objects) ?: return null
        val media = MediaContent.decode(selected.content)
        val identity = "${selected.id}|${media?.title}|${media?.artist}|${media?.playing}"
        val now = System.currentTimeMillis()
        if (identity == lastCompanionSignature && now - lastCompanionAt < REBUILD_MIN_MS) return null
        lastCompanionSignature = identity
        lastCompanionAt = now

        val title = media?.title ?: selected.content.ifEmpty { "岛" }
        val artist = media?.artist ?: ""
        val progress = media?.currentProgressPercent() ?: 0
        val playing = media?.playing != false
        val key = "${selected.originDeviceId}_${selected.eid}_${selected.content.hashCode()}"
        val cover = if (key == cachedCoverKey) cachedCover else coverBitmap(selected)?.also {
            cachedCoverKey = key
            cachedCover = it
        }
        val theme: Int = themeCache[key]
            ?: if (cover != null) themeColor(cover).also { themeCache[key] = it }
            else DEFAULT_PROGRESS_COLOR

        val smallCover = cover?.let { bmp ->
            runCatching {
                if (bmp.width <= 96 && bmp.height <= 96) bmp
                else Bitmap.createScaledBitmap(bmp, 96, 96, true)
            }.getOrNull()
        }
        val coverBytes = smallCover?.let { bmp ->
            runCatching {
                ByteArrayOutputStream().use { out ->
                    bmp.compress(Bitmap.CompressFormat.JPEG, 84, out)
                    out.toByteArray()
                }
            }.getOrNull()
        }

        return Bundle().apply {
            putString(VivoCompanionBridge.KEY_TITLE, title)
            putString(VivoCompanionBridge.KEY_ARTIST, artist)
            putString(VivoCompanionBridge.KEY_LYRIC, lyricLine(media))
            putInt(VivoCompanionBridge.KEY_PROGRESS, progress)
            putBoolean(VivoCompanionBridge.KEY_PLAYING, playing)
            putInt(VivoCompanionBridge.KEY_COLOR, theme)
            if (coverBytes != null) putByteArray(VivoCompanionBridge.KEY_COVER, coverBytes)
        }
    }

    /**
     * 调试入口：不依赖网络，直接发一条测试岛。
     * 用来在设备上验证 "promote 标志位是否被系统接受"。
     */
    fun postDebugIsland(title: String = "测试岛", artist: String = "OS3 适配", progress: Int = 42) {
        val fake = SyncObject(
            id = "TEST-0001:aaaa",
            islandType = "media",
            model = "TEST-0001",
            createdAt = System.currentTimeMillis(),
            content = MediaContent(title, artist, progress, true, 0L, 3_600_000L).encode(),
            originDeviceId = "TEST-0001",
        )
        runCatching { nm.notify(SINGLE_ID, build(fake)) }
            .onFailure { Log.w(TAG, "debug notify failed: ${it.message}") }
            .onSuccess { Log.i(TAG, "debug island posted") }
        posted = true
    }

    /** 只撤掉主包自己发的本地通知（不重置 vivo 分包的节流状态） */
    fun cancelLocal() {
        if (posted) {
            runCatching { nm.cancel(SINGLE_ID) }
        }
        posted = false
    }

    fun cancelAll() {
        cancelLocal()
        lastSignature = null
        lastNotifyAt = 0L
        lastCompanionSignature = null
        lastCompanionAt = 0L
    }

    /**
     * AOSP Live Update（promote 通知）—— 极简三件套：
     *   封面（largeIcon） + 播放状态 + 一条进度
     *
     * 刻意去掉：副标题、SubText、动作按钮、进度分段/标记点。
     * 岛/焦点通知的模板由系统渲染，第三方能写的只有这些槽位，多塞只会更乱。
     */

    private val coverAsked = mutableMapOf<String, Long>()

    /** 没有封面时向 origin 单播 get（展示端专用） */
    private fun maybeRequestCover(o: SyncObject) {
        if (o.originDeviceId == com.yfjm.islandsync.SyncHub.myModel) return
        val f = CoverStore.file(context, o.originDeviceId, o.eid, o.content)
        if (f.exists()) return
        val now = System.currentTimeMillis()
        if (now - (coverAsked[o.id] ?: 0L) < 5000L) return
        coverAsked[o.id] = now
        val env = com.yfjm.islandsync.core.Protocol.get(o.originDeviceId, o.eid, listOf("cover"))
        Thread {
            runCatching { com.yfjm.islandsync.SyncHub.unicast(o.originDeviceId, env) }
                .onFailure { Log.i(TAG, "请求封面失败: ${it.message}") }
        }.start()
    }

    /** 封面主题色缓存（key 与封面缓存一致） */
    private val themeCache = mutableMapOf<String, Int>()

    /**
     * 取封面的"主题色"：缩到 8x8 求平均，再提饱和度/亮度，
     * 避免直接从封面取平均色导致发灰、和深色背景糊在一起。
     */
    private fun themeColor(bmp: android.graphics.Bitmap): Int {
        val small = runCatching { android.graphics.Bitmap.createScaledBitmap(bmp, 8, 8, false) }
            .getOrDefault(bmp)
        var r = 0L; var g = 0L; var b = 0L; var n = 0
        for (y in 0 until small.height) {
            for (x in 0 until small.width) {
                val p = small.getPixel(x, y)
                if (android.graphics.Color.alpha(p) > 128) {
                    r += android.graphics.Color.red(p)
                    g += android.graphics.Color.green(p)
                    b += android.graphics.Color.blue(p)
                    n++
                }
            }
        }
        if (n == 0) return DEFAULT_PROGRESS_COLOR
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(
            android.graphics.Color.rgb((r / n).toInt(), (g / n).toInt(), (b / n).toInt()),
            hsv,
        )
        hsv[1] = (hsv[1] * 1.7f).coerceAtMost(1f)
        hsv[2] = (hsv[2] * 1.25f).coerceAtMost(1f)
        if (hsv[2] < 0.35f) hsv[2] = 0.45f            // 太暗的封面提亮一点
        return android.graphics.Color.HSVToColor(hsv)
    }

    /** 封面位图缓存，避免每秒重建通知时重复解码 JPEG */
    private var cachedCoverKey: String? = null
    private var cachedCover: android.graphics.Bitmap? = null

    /** 当前歌词文档缓存（按歌 + 文件 mtime，避免每次通知重建都重新解析） */
    private var cachedLyricKey: String? = null
    private var cachedLyricMtime: Long = -1L
    private var cachedLyricDoc: LyricDoc? = null

    private fun lyricLine(media: MediaContent?): String {
        if (media == null) return ""
        val key = Lyrics.contentSongKey(media)
        val file = LyricStore.file(context, media)
        val mtime = if (file.exists()) file.lastModified() else -1L
        if (key != cachedLyricKey || mtime != cachedLyricMtime) {
            cachedLyricKey = key
            cachedLyricMtime = mtime
            cachedLyricDoc = LyricStore.read(context, media)?.let { Lyrics.parse(it) }
        }
        return Lyrics.findLine(cachedLyricDoc, media.currentPositionMs()).second?.text ?: ""
    }

    private fun build(
        o: SyncObject,
        overridePos: Long = -1L,
        overrideDur: Long = -1L,
    ): Notification {
        val raw = MediaContent.decode(o.content)
        val media = raw?.let {
            it.copy(
                // 时间：用本地时钟推算出来的位置
                positionMs = if (overridePos >= 0) overridePos else it.positionMs,
                durationMs = if (overrideDur >= 0) overrideDur else it.durationMs,
                // 百分比：由 pos + posAt 本地推算
            )
        }
        val title = media?.title ?: o.content.ifEmpty { "岛" }
        val artist = media?.artist ?: ""
        val artistLabel = artist.ifEmpty { o.model }
        val lyric = lyricLine(media)
        val progress = media?.currentProgressPercent() ?: 0
        val progressPermille = media?.currentProgressPermille() ?: 0
        val playing = media?.playing != false

        // 点岛 → 广播（无界面、不进任务栈）→ 撤岛 + 展开自绘胶囊
        val launch = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, com.yfjm.islandsync.service.IslandTapReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )

        val key = "${o.originDeviceId}_${o.eid}_${o.content.hashCode()}"
        val cover = if (key == cachedCoverKey) cachedCover else coverBitmap(o)?.also {
            cachedCoverKey = key
            cachedCover = it
        }
        val theme: Int = themeCache[key]
            ?: if (cover != null) themeColor(cover).also { themeCache[key] = it }
            else DEFAULT_PROGRESS_COLOR
        Log.i(TAG, "build: title=$title progress=$progress permille=$progressPermille playing=$playing lyric='$lyric' cover=${cover != null}")

        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(
                if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
            )
            .setContentTitle(
                android.text.SpannableString(title).apply {
                    setSpan(
                        android.text.style.RelativeSizeSpan(1.3f),
                        0, length,
                        android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                    setSpan(
                        android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                        0, length,
                        android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                },
            )
            .setContentText(if (lyric.isNotBlank()) lyric else artistLabel)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(launch)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setColor(theme)

        // 封面 → 最左图标槽位
        cover?.let { bmp ->
            runCatching { builder.setLargeIcon(bmp) }
        }

        // 岛样式：只要有 ProgressStyle 就套（OS3 也有，之前被错误地跳过了）
        // ProgressStyle 的最大进度 = 所有正长度 Segment 的总和；用 1000 而非 100，
        // 让系统岛按 0.1% 更新，避免 1% 一跳。
        val segMax = 1000
        val segOn = progressPermille.coerceIn(1, segMax - 1)
        if (hasProgressStyle) {
            runCatching {
                builder.setStyle(
                    Notification.ProgressStyle()
                        .setStyledByProgress(true)
                        .setProgress(progressPermille)
                        .addProgressSegment(
                            Notification.ProgressStyle.Segment(segOn)
                                .setColor(theme),
                        )
                        .addProgressSegment(
                            Notification.ProgressStyle.Segment(segMax - segOn)
                                .setColor(0x33FFFFFF),
                        ),
                )
            }
            // 传统进度兜底（部分模板只认这个）
            builder.setProgress(segMax, progressPermille, false)
        } else {
            builder.setProgress(segMax, progressPermille, false)
        }

        // promote：有 setter 就调；没有（OS3）靠 applyPromote 置标志位
        if (hasPromoteSetter) {
            runCatching { builder.setRequestPromotedOngoing(true) }
                .onFailure { Log.i(TAG, "promoted ongoing 不支持: ${it.javaClass.simpleName}") }
        }

        // 右侧百分比（OS3/OS4 都有）
        if (hasChip) {
            // 右侧槽位改成显示歌名（太长会被系统截断，胶囊里有滚动）
            val chipText = if (title.length > 14) title.take(14) + "…" else title
            runCatching { builder.setShortCriticalText(chipText) }
                .onFailure { Log.i(TAG, "shortCriticalText 不支持: ${it.javaClass.simpleName}") }
        }

        if (lyric.isNotBlank()) {
            // 系统岛/通知第二行显示歌词；原歌手信息降到第三行（subText）
            runCatching { builder.setSubText(artistLabel) }
        }

        // HyperOS 焦点通知协议（缺字段会导致模板解析失败、岛不显示）
        runCatching {
            builder.addExtras(
                Bundle().apply {
                    putString("miui.focus.param", focusParamJson(o, media, progress, lyric))
                    putBoolean("miui.showAction", true)
                },
            )
        }

        // 通知栏 / 岛上的三个媒体按钮 → MediaActionReceiver → ota 反向控制
        runCatching {
            fun actionIcon(res: Int) =
                android.graphics.drawable.Icon.createWithResource(context, res)

            fun actionPi(code: Int, act: String) = PendingIntent.getBroadcast(
                context,
                code,
                Intent(context, com.yfjm.islandsync.service.MediaActionReceiver::class.java)
                    .putExtra("action", act),
                PendingIntent.FLAG_IMMUTABLE,
            )

            builder.addAction(
                Notification.Action.Builder(
                    actionIcon(android.R.drawable.ic_media_previous), "上一首", actionPi(11, "prev"),
                ).build(),
            )
            builder.addAction(
                Notification.Action.Builder(
                    actionIcon(
                        if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
                    ),
                    if (playing) "暂停" else "播放",
                    actionPi(12, "toggle"),
                ).build(),
            )
            builder.addAction(
                Notification.Action.Builder(
                    actionIcon(android.R.drawable.ic_media_next), "下一首", actionPi(13, "next"),
                ).build(),
            )
        }

        val n = builder.build()
        applyPromote(n)
        applyVivoSuperX(n, title, artist, progress)
        return n
    }

    /**
     * 强制 promote —— 照「实况通知」的做法。
     *
     * 背景：OS3(API 36) 的 Framework 没有 setRequestPromotedOngoing（实测 NoSuchMethodError），
     * 但 Notification.flags 是 public 字段，直接把 PROMOTED_ONGOING 置位就行；
     * 再塞一条 extras 兼容通道（他们 dex 里的 android.requestPromotedOngoing）。
     */
    /** vivo OriginOS 原子岛（SuperX）通过通知 extras 喂数据 */
    private fun applyVivoSuperX(n: Notification, title: String, artist: String, progress: Int) {
        runCatching {
            val e = n.extras ?: return
            e.putBoolean("notification.superx.islandNotify", true)
            e.putBoolean("notification.superx.customSuperx", true)
            e.putString("notification.superx.baseInfos.title", title)
            e.putString("notification.superx.infos.leftMain", title)
            e.putString("notification.superx.infos.rightMain", artist)
            e.putInt("notification.superx.infos.progress", progress)
            e.putLong("notification.superx.keepDuration", 10_000L)
        }
    }

    private fun applyPromote(n: Notification) {
        runCatching { n.extras?.putBoolean("android.requestPromotedOngoing", true) }

        val flag = runCatching {
            Notification::class.java.getField("FLAG_PROMOTED_ONGOING").getInt(null)
        }.getOrElse { 0 }

        if (flag != 0) {
            n.flags = n.flags or flag
        }
        Log.i(TAG, "applyPromote flag=$flag finalFlags=0x${Integer.toHexString(n.flags)}")
    }

    /** 封面位图：先看缓存文件，再问采集器 */
    private fun coverBitmap(o: SyncObject): android.graphics.Bitmap? {
        val f = CoverStore.file(context, o.originDeviceId, o.eid, o.content)
        if (f.exists()) {
            runCatching { android.graphics.BitmapFactory.decodeFile(f.absolutePath) }
                .getOrNull()?.let { return it }
        }
        val bytes = runCatching {
            com.yfjm.islandsync.collect.MediaCollector.current()?.coverBytes(o.eid)
        }.getOrNull() ?: return null
        return runCatching {
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()
    }

    /**
     * HyperOS 焦点通知协议。
     * 这份 schema 是从原厂时钟（com.android.deskclock）计时器的真实通知里逆向出来的，
     * 字段一个不少地照着它填 —— 少字段会导致 SystemUI 模板解析失败（日志里会是
     * DynamicIslandTemplateDebug 的 E 级报错，然后岛不显示）。
     *
     * scene 借用 "timer"：它是字段最全、渲染路径最稳的一类。
     */
    private fun focusParamJson(o: SyncObject, media: MediaContent?, progress: Int, lyric: String = ""): String {
        val title = media?.title ?: o.content.ifEmpty { "岛" }
        val artist = media?.artist?.ifEmpty { null } ?: o.model
        // Live Updates / 系统岛的正文行：优先显示歌词，没有歌词才回退歌手
        val contentLine = if (lyric.isNotBlank()) lyric else artist

        val picInfo = JSONObject().apply {
            put("type", 2)
            put("pic", "hourglass")
            put("autoplay", true)
        }
        val bigIslandArea = JSONObject().apply {
            put(
                "imageTextInfoLeft",
                JSONObject().apply {
                    put("type", 1)
                    put("picInfo", picInfo)
                },
            )
        }
        val paramIsland = JSONObject().apply {
            put("islandProperty", 1)
            put("islandOrder", true)
            put("islandTimeout", 43200)
            put("bigIslandArea", bigIslandArea)
            put("smallIslandArea", JSONObject().apply { put("picInfo", picInfo) })
        }
        val paramV2 = JSONObject().apply {
            put("protocol", 1)
            put("updatable", true)
            put("enableFloat", false)
            put("aodTitle", title)
            put("aodPic", "miui.focus.pic_ticker")
            put("param_island", paramIsland)
            put("islandFirstFloat", true)
            put("business", "countdown")
        }
        return JSONObject().apply {
            put("protocol", 1)
            put("scene", "timer")
            put("ticker", title)
            put("content", contentLine)
            put("enableFloat", false)
            put("updatable", true)
            put("param_v2", paramV2)
        }.toString()
    }

    private fun ensureChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "岛",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "跨设备同步的岛事件"
            setShowBadge(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannel(channel)
    }

    private companion object {
        const val TAG = "IslandSync"
        const val CHANNEL_ID = "island_capsule"

        /** 全局唯一的岛通知 id */
        const val SINGLE_ID = 2001

        /** 没有封面时的默认进度色 */
        const val DEFAULT_PROGRESS_COLOR = 0xFF7CE0A0.toInt()

        /** 同内容重复重建的最小间隔（防止系统把岛反复摘下挂上） */
        const val REBUILD_MIN_MS = 500L
    }
}


