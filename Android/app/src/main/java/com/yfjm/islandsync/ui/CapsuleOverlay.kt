package com.yfjm.islandsync.ui

import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Notification
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.yfjm.islandsync.SyncHub
import com.yfjm.islandsync.core.IslandEngine
import com.yfjm.islandsync.core.LyricDoc
import com.yfjm.islandsync.core.LyricStore
import com.yfjm.islandsync.core.Lyrics
import com.yfjm.islandsync.core.MediaContent
import com.yfjm.islandsync.core.PlatformInfo
import com.yfjm.islandsync.core.SyncObject
import com.yfjm.islandsync.service.IslandNotificationListener
import com.yfjm.islandsync.vivo.VivoCompanionBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * 自绘胶囊 —— 只显示「当前选中的那个岛」。
 *
 * 窗口是**全屏透明**的：这样面板以外的空白区域能接住点击，
 * 用户点空白就收起（符合手势直觉，不再需要「收起」按钮）。
 * 面板本身带固定的蓝色发光边框（边框不动，内容在框里滑动）。
 *
 *   MOVE 左/右 → 换岛（内容跟手滑出，新内容从另一侧进来）
 *   MOVE 上/下 → 换机型（设备）
 *   抬起点空白  → 收起
 *   10 秒无操作 → 自动收起
 */
class CapsuleOverlay(private val context: Context) {

    private val wm: WindowManager = context.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(Dispatchers.IO)

    private var root: FrameLayout? = null
    private var box: FrameLayout? = null
    private var content: LinearLayout? = null

    private var titleView: TextView? = null
    private var artistView: TextView? = null
    private var lyricView: TextView? = null
    private var sourceView: TextView? = null
    private var lyricDoc: LyricDoc? = null
    private var coverView: android.widget.ImageView? = null

    /** 已请求过封面的 (id, 时间)，用于 5s 节流 */
    private val coverAsked = mutableMapOf<String, Long>()
    private var barView: ProgressBar? = null
    private var playBtn: TextView? = null
    private var prevBtn: TextView? = null
    private var nextBtn: TextView? = null

    private var currentTheme: CapsuleTheme = CapsuleThemeStore.defaultTheme()
    private var buttonBitmaps: Map<String, Bitmap?> = emptyMap()

    private var showing = false

    private var axis = 0
    private var pageSize = 0f

    var onHidden: (() -> Unit)? = null

    init {
        CapsuleState.addListener {
            main.post { if (showing) bindCurrent() }
        }
        CapsuleThemeStore.addListener {
            main.post {
                if (showing) {
                    applyTheme()
                    bindCurrent()
                }
            }
        }
    }

    private val autoHide = Runnable { hide() }

    /** 本地按 pos + posAt 推算进度，驱动胶囊进度条连续走 */
    private val progressTicker = object : Runnable {
        override fun run() {
            if (!showing) return
            updateProgressOnly()
            main.postDelayed(this, PROGRESS_TICK_MS)
        }
    }

    private fun updateProgressOnly() {
        val o = currentIsland() ?: return
        val media = MediaContent.decode(o.content) ?: return
        val now = System.currentTimeMillis()
        barView?.progress = media.currentProgressPermille(now)
        val line = Lyrics.findLine(lyricDoc, media.currentPositionMs(now)).second?.text ?: ""
        lyricView?.text = line
    }

    // ================= 对外 =================

    fun render(objects: List<SyncObject>) {
        main.post {
            CapsuleState.render(objects)
            if (showing) bindCurrent()
        }
    }

    fun showExpanded(objects: List<SyncObject>) {
        main.post {
            if (!Settings.canDrawOverlays(context)) {
                Log.i(TAG, "overlay 权限未授予，无法显示胶囊")
                return@post
            }
            CapsuleState.render(objects)
            if (CapsuleState.state.devices.isEmpty()) {
                Log.i(TAG, "没有可显示的岛")
                return@post
            }
            ensureView()
            applyPlacement()
            bindCurrent()
            show()
        }
    }

    fun release() = main.post { hide(silent = true) }

    /** 胶囊此刻是否真的在屏幕上（IslandController 用它决定能不能发系统岛） */
    fun isShowing(): Boolean = showing && root?.parent != null

    // ================= 数据 =================

    private fun currentIsland(): SyncObject? = CapsuleState.state.currentIsland

    private fun hasNeighbor(): Boolean = CapsuleState.canSwipe(axis)

    // ================= 视图 =================

    private fun dp(v: Int) = (v * context.resources.displayMetrics.density).toInt()

    private val promotedFlag: Int by lazy {
        runCatching {
            Notification::class.java.getField("FLAG_PROMOTED_ONGOING").getInt(null)
        }.getOrDefault(0)
    }

    /**
     * ColorOS 17 和 vivo OriginOS 7 共用同一套布局逻辑：
     * 单岛保持顶部；系统还有别的岛时放到底部，避开高度不固定的系统堆叠。
     */
    private fun applyPlacement() {
        val box = box ?: return
        val lp = box.layoutParams as? FrameLayout.LayoutParams ?: return
        val engine = PlatformInfo.effectiveEngine(context)
        val stackAware = engine == IslandEngine.COLOROS || engine == IslandEngine.VIVO
        val count = if (stackAware) otherIslandCount() else 0
        val bottom = stackAware && count > 0
        if (bottom) {
            lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            lp.topMargin = 0
            lp.bottomMargin = navigationBarHeight() + dp(BOTTOM_MARGIN)
        } else {
            lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            lp.topMargin = dp(TOP_MARGIN)
            lp.bottomMargin = 0
        }
        box.layoutParams = lp
        Log.i(TAG, "placement engine=$engine otherIslands=$count bottom=$bottom")
    }

    /** 系统里其它应用当前显示的岛数量（排除本应用、本应用 vivo 通信小包、系统 UI 和普通通知）。 */
    private fun otherIslandCount(): Int {
        val active = IslandNotificationListener.activeNotifications() ?: return 0
        val ownCompanion = if (PlatformInfo.effectiveEngine(context) == IslandEngine.VIVO) {
            VivoCompanionBridge.PACKAGE
        } else null
        return active.count { sbn ->
            val pkg = sbn.packageName
            pkg != context.packageName &&
                pkg != ownCompanion &&
                pkg != "android" &&
                !pkg.endsWith("systemui") &&
                isIslandNotification(sbn.notification)
        }
    }

    private fun isIslandNotification(n: Notification): Boolean {
        if (promotedFlag != 0 && (n.flags and promotedFlag) != 0) return true
        if (n.extras?.getBoolean("android.requestPromotedOngoing", false) == true) return true
        val category = n.category ?: return false
        if (category !in ISLAND_CATEGORIES) return false
        val flags = n.flags
        return (flags and Notification.FLAG_ONGOING_EVENT) != 0 ||
            (flags and Notification.FLAG_FOREGROUND_SERVICE) != 0 ||
            category == Notification.CATEGORY_TRANSPORT
    }

    private fun navigationBarHeight(): Int = runCatching {
        val id = context.resources.getIdentifier("navigation_bar_height", "dimen", "android")
        if (id > 0) context.resources.getDimensionPixelSize(id) else 0
    }.getOrDefault(0)


    @SuppressLint("ClickableViewAccessibility")
    private fun ensureView() {
        if (root != null) return

        val title = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 20f
            maxLines = 1
            isSingleLine = true
            // 超长歌名滚动显示（marquee 需要 selected 或 focused 才会动）
            ellipsize = android.text.TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            isFocusable = true
            isFocusableInTouchMode = true
            isSelected = true
        }
        val artist = TextView(context).apply {
            setTextColor(Color.parseColor("#B0B0B0"))
            textSize = 12f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        // 原来设备信息所在的位置：歌词行
        val lyric = TextView(context).apply {
            setTextColor(Color.parseColor("#E6FFFFFF"))
            textSize = 12.5f
            maxLines = 1
            gravity = Gravity.CENTER_HORIZONTAL
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        // 岛的来源设备（来自哪台机器）：下移到进度条下方
        val source = TextView(context).apply {
            setTextColor(Color.parseColor("#8CFFFFFF"))
            textSize = 10f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val bar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply { max = PROGRESS_MAX }

        val cover = android.widget.ImageView(context).apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#1FFFFFFF"))
            }
        }

        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(title, LinearLayout.LayoutParams(MATCH, WRAP))
            addView(artist, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(3) })
            addView(source, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(2) })
        }

        // 播放状态按钮：一个圆形的 ▶ / ⏸
        val play = TextView(context).apply {
            textSize = 18f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#2AFFFFFF"))
            }
            isClickable = true
        }

        fun roundButton(glyph: String, size: Float) = TextView(context).apply {
            text = glyph
            textSize = size
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#2AFFFFFF"))
            }
            isClickable = true
        }
        val prevBtn = roundButton("\u23EE", 14f)   // ⏮
        val nextBtn = roundButton("\u23ED", 14f)   // ⏭

        // 传输控制组：⏮ ⏯ ⏭
        val transport = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(prevBtn, LinearLayout.LayoutParams(dp(36), dp(36)))
            addView(play, LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(6) })
            addView(nextBtn, LinearLayout.LayoutParams(dp(36), dp(36)).apply { leftMargin = dp(6) })
        }

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(cover, LinearLayout.LayoutParams(dp(60), dp(60)))
            addView(titleCol, LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(14) })
            addView(transport, LinearLayout.LayoutParams(WRAP, WRAP).apply { leftMargin = dp(10) })
        }

        // 内容层：封面 + 标题/歌手 + 播放状态 + 一条进度 —— 干净版
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            addView(topRow, LinearLayout.LayoutParams(MATCH, 0, 1f))
            addView(bar, LinearLayout.LayoutParams(MATCH, dp(5)).apply { topMargin = dp(10) })
            addView(lyric, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(4) })
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(24).toFloat())
                }
            }
            clipToOutline = true
        }

        // 固定边框：蓝色发光环画在 padding 里，永不移动
        val ringBox = FrameLayout(context).apply {
            val ring = dp(RING)
            setPadding(ring, ring, ring, ring)
            clipChildren = true
            clipToPadding = true
            addView(panel, FrameLayout.LayoutParams(MATCH, MATCH))
        }

        // 全屏透明根：面板以外的点击落在这里 → 收起
        val screen = FrameLayout(context).apply {
            setBackgroundColor(Color.TRANSPARENT)
            isClickable = true
            addView(ringBox, FrameLayout.LayoutParams(dp(WIDTH), dp(HEIGHT)).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                // 比状态栏底边上移 14dp：既露出上边框，又不和状态栏图标打架
                topMargin = dp(TOP_MARGIN)
            })
            setOnTouchListener { _, ev ->
                if (ev.actionMasked == MotionEvent.ACTION_UP) hide()
                true
            }
        }

        attachSwipes(ringBox)

        root = screen
        box = ringBox
        content = panel
        coverView = cover
        titleView = title
        artistView = artist
        lyricView = lyric
        sourceView = source
        barView = bar
        this.playBtn = play
        this.prevBtn = prevBtn
        this.nextBtn = nextBtn
        play.setOnClickListener { togglePlayPause() }
        prevBtn.setOnClickListener { currentIsland()?.let { sendOta(it, "prev") } }
        nextBtn.setOnClickListener { currentIsland()?.let { sendOta(it, "next") } }
        applyTheme()
    }

    /** 把胶囊主题的图片/颜色应用到现有视图；主题切换时会被再次调用。 */
    private fun applyTheme() {
        val theme = CapsuleThemeStore.current(context)
        currentTheme = theme
        buttonBitmaps = mapOf(
            "prev" to CapsuleThemeStore.loadBitmap(context, theme, theme.prev),
            "play" to CapsuleThemeStore.loadBitmap(context, theme, theme.play),
            "pause" to CapsuleThemeStore.loadBitmap(context, theme, theme.pause),
            "next" to CapsuleThemeStore.loadBitmap(context, theme, theme.next),
        )
        val background = CapsuleThemeStore.loadBitmap(context, theme, theme.backgroundImage)
        box?.background = CapsuleBackgroundDrawable(
            fillColor = theme.backgroundFill,
            borderColor = theme.border,
            bitmap = background,
            corner = dp(24).toFloat(),
            ring = dp(RING).toFloat(),
        )
        titleView?.setTextColor(theme.text)
        artistView?.setTextColor(alphaColor(theme.text, 0.70f))
        lyricView?.setTextColor(alphaColor(theme.text, 0.88f))
        sourceView?.setTextColor(alphaColor(theme.text, 0.55f))
        coverView?.background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(alphaColor(theme.text, 0.12f))
        }
        barView?.progressBackgroundTintList = ColorStateList.valueOf(alphaColor(theme.text, 0.12f))
        barView?.progressTintList = ColorStateList.valueOf(theme.border)
        applyButton(prevBtn, "\u23EE", buttonBitmaps["prev"], 14f)
        applyButton(nextBtn, "\u23ED", buttonBitmaps["next"], 14f)
        val playing = currentIsland()?.let { island ->
            MediaContent.decode(island.content)?.playing != false
        } ?: true
        applyPlayButton(playing)
    }

    private fun applyPlayButton(playing: Boolean) {
        val image = if (playing) buttonBitmaps["pause"] else buttonBitmaps["play"]
        applyButton(playBtn, if (playing) "\u23F8" else "\u25B6", image, 18f)
    }

    private fun applyButton(view: TextView?, glyph: String, image: Bitmap?, fontSize: Float) {
        if (view == null) return
        view.textSize = fontSize
        if (image != null) {
            view.text = ""
            view.background = CircleImageDrawable(image)
        } else {
            view.text = glyph
            view.setTextColor(currentTheme.text)
            view.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(alphaColor(currentTheme.text, 0.16f))
            }
        }
    }

    private fun alphaColor(color: Int, factor: Float): Int {
        val alpha = (Color.alpha(color) * factor).toInt().coerceIn(0, 255)
        return (color and 0x00FFFFFF) or (alpha shl 24)
    }

    /** 状态栏高度：胶囊要避开它，否则顶部会被遮挡 */
    private fun statusBarHeight(): Int = runCatching {
        val id = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        if (id > 0) context.resources.getDimensionPixelSize(id) else dp(28)
    }.getOrDefault(dp(28))


    // ================= 绑定 =================

    private fun bindCurrent() {
        val o = currentIsland()
        if (o == null) {
            titleView?.text = "无岛"
                return
        }
        // 记住选中：系统那条唯一的岛通知跟着这个 id 走
        SyncHub.selectedIslandId = o.id

        val media = MediaContent.decode(o.content)
        val playing = media?.playing != false
        val progress = media?.currentProgressPermille() ?: 0
        lyricDoc = LyricStore.read(context, media)?.let { Lyrics.parse(it) }

        titleView?.text = media?.title ?: o.content.ifEmpty { "岛" }
        titleView?.isSelected = true   // 重新选上，让 marquee 继续跑
        artistView?.text = media?.artist?.ifEmpty { null } ?: o.model
        // 来源设备移到进度条下方；原来这一行给歌词
        sourceView?.text = "来自 " + DeviceNames.of(o.originDeviceId, SyncHub.peerNames[o.originDeviceId])
        lyricView?.text = media?.let {
            Lyrics.findLine(lyricDoc, it.currentPositionMs()).second?.text ?: ""
        } ?: ""
        barView?.progress = progress


        // 播放中 → 按钮是「暂停」；已暂停 → 按钮是「继续」
        applyPlayButton(playing)

        bindCover(o)

    }

    /** 封面：有缓存就显示；没有就向 origin 单播 get（5s 节流） */
    private fun bindCover(o: SyncObject) {
        val view = coverView ?: return
        barView?.progressTintList = ColorStateList.valueOf(currentTheme.border)
        val f = CoverStore.file(context, o.originDeviceId, o.eid, o.content)
        if (f.exists()) {
            val bmp = runCatching { android.graphics.BitmapFactory.decodeFile(f.absolutePath) }.getOrNull()
            if (bmp != null) {
                view.setImageBitmap(bmp)
                view.visibility = View.VISIBLE
                // 进度条染成封面主题色（和岛上的分段保持同一个观感）
                runCatching {
                    val small = android.graphics.Bitmap.createScaledBitmap(bmp, 8, 8, false)
                    var r = 0L; var g = 0L; var b = 0L; var n = 0
                    for (yy in 0 until small.height) for (xx in 0 until small.width) {
                        val p = small.getPixel(xx, yy)
                        if (Color.alpha(p) > 128) {
                            r += Color.red(p); g += Color.green(p); b += Color.blue(p); n++
                        }
                    }
                    if (n > 0) {
                        val hsv = FloatArray(3)
                        Color.colorToHSV(Color.rgb((r / n).toInt(), (g / n).toInt(), (b / n).toInt()), hsv)
                        hsv[1] = (hsv[1] * 1.7f).coerceAtMost(1f)
                        hsv[2] = (hsv[2] * 1.25f).coerceAtMost(1f)
                        if (hsv[2] < 0.35f) hsv[2] = 0.45f
                        barView?.progressTintList =
                            android.content.res.ColorStateList.valueOf(Color.HSVToColor(hsv))
                    }
                }
                return
            }
        }
        view.visibility = View.GONE
        view.setImageDrawable(null)

        // 自己的岛不需要请求（本地就能取）
        if (o.originDeviceId == SyncHub.myModel) return

        val now = System.currentTimeMillis()
        if (now - (coverAsked[o.id] ?: 0L) < COVER_ASK_MS) return
        coverAsked[o.id] = now

        val env = com.yfjm.islandsync.core.Protocol.get(o.originDeviceId, o.eid, listOf("cover"))
        scope.launch {
            withContext(Dispatchers.IO) { SyncHub.unicast(o.originDeviceId, env) }
                .onFailure { SyncHub.log("封面请求失败: ${it.message}") }
        }
    }

    // ================= 手势 =================

    @SuppressLint("ClickableViewAccessibility")
    private fun attachSwipes(v: View) {
        val slop = dp(10)
        var downX = 0f
        var downY = 0f
        var tracker: android.view.VelocityTracker? = null
        axis = 0

        v.setOnTouchListener { _, ev ->
            val c = content ?: return@setOnTouchListener false

            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    axis = 0
                    tracker?.recycle()
                    tracker = android.view.VelocityTracker.obtain().also { it.addMovement(ev) }
                    main.removeCallbacks(autoHide)
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    tracker?.addMovement(ev)
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY

                    if (axis == 0 && (abs(dx) > slop || abs(dy) > slop)) {
                        axis = if (abs(dx) >= abs(dy)) 1 else 2
                        pageSize = if (axis == 1) {
                            dp(WIDTH).toFloat()
                        } else {
                            (box?.height?.takeIf { it > 0 } ?: dp(120)).toFloat()
                        }
                    }

                    if (axis != 0) {
                        val delta = (if (axis == 1) dx else dy).coerceIn(-pageSize, pageSize)
                        if (axis == 1) {
                            c.translationX = delta * 0.9f
                            c.translationY = 0f
                        } else {
                            c.translationY = delta * 0.9f
                            c.translationX = 0f
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    tracker?.addMovement(ev)
                    var vx = 0f
                    var vy = 0f
                    tracker?.let {
                        it.computeCurrentVelocity(1000)
                        vx = it.xVelocity
                        vy = it.yVelocity
                    }
                    tracker?.recycle()
                    tracker = null

                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    val velocity = abs(if (axis == 1) vx else vy)
                    val delta = if (axis == 1) dx else dy
                    val dir = if (delta < 0) 1 else -1

                    val canSwap = axis != 0 && hasNeighbor() &&
                        (abs(delta) > dp(COMMIT) || velocity > FLING_MIN)

                    if (canSwap) swapWithAnim(dir, velocity) else backWithAnim(velocity)
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    tracker?.recycle()
                    tracker = null
                    backWithAnim(0f)
                    true
                }

                else -> false
            }
        }
    }

    private fun swapWithAnim(dir: Int, velocity: Float) {
        val c = content ?: return
        val duration = settleDuration(velocity)
        val out = if (dir > 0) -pageSize else pageSize

        c.animate().apply {
            if (axis == 1) translationX(out) else translationY(out)
            setDuration(duration)
            setInterpolator(DecelerateInterpolator(1.4f))
        }.withEndAction {
            applySwitch(dir)
            bindCurrent()
            val enter = -out
            if (axis == 1) {
                c.translationX = enter
                c.translationY = 0f
            } else {
                c.translationY = enter
                c.translationX = 0f
            }
            c.animate().apply {
                translationX(0f)
                translationY(0f)
                setDuration(duration)
                setInterpolator(DecelerateInterpolator(1.6f))
            }.start()
            axis = 0
            main.postDelayed(autoHide, IDLE_MS)
        }.start()
    }

    private fun backWithAnim(velocity: Float) {
        val c = content ?: return
        c.animate().apply {
            translationX(0f)
            translationY(0f)
            setDuration(settleDuration(velocity))
            setInterpolator(DecelerateInterpolator(1.5f))
        }.start()
        axis = 0
        main.postDelayed(autoHide, IDLE_MS)
    }

    private fun applySwitch(dir: Int) {
        CapsuleState.swipe(axis, dir)
    }

    private fun settleDuration(velocity: Float): Long =
        (280f - velocity / 24f).toLong().coerceIn(90L, 280L)

    // ================= 动作（走 ota 反向控制） =================

    /**
     * 播放/暂停按钮：**不本地改 content**，而是发 ota 让产生岛的设备真的去操作播放器。
     * 真实状态由对方的 all 回流回来。
     */
    private fun togglePlayPause() {
        val o = currentIsland() ?: return
        val media = MediaContent.decode(o.content)
        val playing = media?.playing != false
        sendOta(o, if (playing) "pause" else "play")
    }

    private fun sendOta(o: com.yfjm.islandsync.core.SyncObject, action: String) {
        val model = o.originDeviceId          // 岛所属设备
        // 自己的岛：本地直接执行（不绕网络）
        if (model == SyncHub.myModel) {
            com.yfjm.islandsync.collect.MediaCollector.current()
                ?.handleOta(o.eid, action, null)
            SyncHub.log("overlay → 本机 $action")
            return
        }
        main.removeCallbacks(autoHide)
        main.postDelayed(autoHide, IDLE_MS)
        scope.launch {
            withContext(Dispatchers.IO) {
                SyncHub.sendOta(model, o.eid, action, source = "overlay")
            }
        }
    }

    // ================= 显示 / 隐藏 =================

    private fun animateBoxWidth(fromDp: Int, toDp: Int, duration: Long, onEnd: (() -> Unit)? = null) {
        val v = box ?: return
        val lp = v.layoutParams as? FrameLayout.LayoutParams ?: return
        val anim = ValueAnimator.ofInt(dp(fromDp), dp(toDp)).apply {
            this.duration = duration
            interpolator = DecelerateInterpolator()
        }
        anim.addUpdateListener { a ->
            lp.width = a.animatedValue as Int
            v.layoutParams = lp
        }
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) {
                onEnd?.invoke()
            }
        })
        anim.start()
    }

    private fun show() {
        val r = root ?: return
        Log.i(
            TAG,
            "CAPSULE show: statusBar=${statusBarHeight()}px topMargin=${dp(TOP_MARGIN)}px " +
                "width=${box?.layoutParams?.width}px boxH=${box?.height}px panelH=${content?.height}px paddingTop=${content?.paddingTop}px",
        )
        if (r.parent == null) {
            r.alpha = 0f
            runCatching { wm.addView(r, params()) }.onFailure {
                Log.w(TAG, "addView 失败: ${it.javaClass.simpleName} ${it.message}")
                return
            }
            r.animate().alpha(1f).setDuration(140).start()
            box?.apply {
                scaleY = 0.86f
                animate().scaleY(1f).setDuration(180).start()
            }
            animateBoxWidth(NARROW_WIDTH, WIDTH, 260)
        } else {
            r.animate().alpha(1f).setDuration(140).start()
        }
        showing = true
        main.removeCallbacks(autoHide)
        main.postDelayed(autoHide, IDLE_MS)
        main.removeCallbacks(progressTicker)
        main.postDelayed(progressTicker, PROGRESS_TICK_MS)
    }

    private fun hide(silent: Boolean = false) {
        val r = root ?: return
        main.removeCallbacks(autoHide)
        main.removeCallbacks(progressTicker)
        val wasShowing = showing
        showing = false

        box?.animate()?.alpha(0f)?.scaleY(0.92f)?.setDuration(150)?.start()
        r.animate().alpha(0f).setDuration(160).withEndAction {
            if (r.parent != null) runCatching { wm.removeView(r) }
            box?.alpha = 1f
            box?.scaleY = 1f
            resetBoxWidth()
            if (wasShowing && !silent) onHidden?.invoke()
        }.start()
    }

    private fun resetBoxWidth() {
        val v = box ?: return
        val lp = v.layoutParams as? FrameLayout.LayoutParams ?: return
        lp.width = dp(WIDTH)
        v.layoutParams = lp
    }

    /** 全屏透明窗口：这样才能接住"点空白" */
    private fun params() = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.FILL_HORIZONTAL
    }

    private companion object {
        const val TAG = "IslandSync"
        const val MATCH = FrameLayout.LayoutParams.MATCH_PARENT
        const val WRAP = FrameLayout.LayoutParams.WRAP_CONTENT

        const val WIDTH = 355

        /** 胶囊固定高度：和超级岛展开态一致 */
        const val HEIGHT = 164
        const val NARROW_WIDTH = 150
        const val TOP_MARGIN = 8
        const val BOTTOM_MARGIN = 16
        val ISLAND_CATEGORIES = setOf(
            Notification.CATEGORY_CALL,
            Notification.CATEGORY_NAVIGATION,
            Notification.CATEGORY_TRANSPORT,
            Notification.CATEGORY_PROGRESS,
            Notification.CATEGORY_STOPWATCH,
            Notification.CATEGORY_ALARM,
        )
        const val IDLE_MS = 10_000L
        const val PROGRESS_TICK_MS = 100L
        const val PROGRESS_MAX = 1000
        const val RING = 3
        const val COMMIT = 34
        const val FLING_MIN = 900f

        /** 同一张封面的请求节流 */
        const val COVER_ASK_MS = 5000L
    }
}

/**
 * 胶囊背景：有背景图时铺满并按 24dp 圆角裁切；无图时画兜底色 + 多层边框。
 */
private class CapsuleBackgroundDrawable(
    private val fillColor: Int,
    private val borderColor: Int,
    private val bitmap: Bitmap?,
    private val corner: Float,
    private val ring: Float,
) : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap = true }
    private val rect = RectF()

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (bitmap != null) {
            canvas.save()
            val clip = Path().apply {
                addRoundRect(RectF(b), corner, corner, Path.Direction.CW)
            }
            canvas.clipPath(clip)
            paint.style = Paint.Style.FILL
            paint.color = fillColor
            canvas.drawRect(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(), paint)
            drawCenterCrop(canvas, bitmap, b.left.toFloat(), b.top.toFloat(), b.width().toFloat(), b.height().toFloat())
            canvas.restore()
            return
        }

        rect.set(b.left + ring, b.top + ring, b.right - ring, b.bottom - ring)
        paint.style = Paint.Style.FILL
        paint.color = fillColor
        canvas.drawRoundRect(rect, corner, corner, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = ring / LAYERS
        val borderAlpha = Color.alpha(borderColor)
        for (i in 0 until LAYERS) {
            val t = i / LAYERS.toFloat()
            val alpha = (230 * (1f - t) * (1f - t)).toInt().coerceIn(0, 255)
            paint.color = Color.argb(
                (alpha * borderAlpha / 255),
                Color.red(borderColor),
                Color.green(borderColor),
                Color.blue(borderColor),
            )
            val inset = ring - paint.strokeWidth / 2f - i * (ring / LAYERS)
            val r = RectF(
                rect.left - inset, rect.top - inset,
                rect.right + inset, rect.bottom + inset,
            )
            canvas.drawRoundRect(r, corner + inset, corner + inset, paint)
        }
    }

    private fun drawCenterCrop(canvas: Canvas, bitmap: Bitmap, left: Float, top: Float, width: Float, height: Float) {
        val bw = bitmap.width.toFloat()
        val bh = bitmap.height.toFloat()
        if (bw <= 0f || bh <= 0f || width <= 0f || height <= 0f) return
        val scale = maxOf(width / bw, height / bh)
        val dw = bw * scale
        val dh = bh * scale
        val dst = RectF(
            left + (width - dw) / 2f,
            top + (height - dh) / 2f,
            left + (width + dw) / 2f,
            top + (height + dh) / 2f,
        )
        canvas.drawBitmap(bitmap, null, dst, bitmapPaint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private companion object {
        const val LAYERS = 6
    }
}

/** 胶囊按钮图：按视图大小圆形裁切。 */
private class CircleImageDrawable(private val bitmap: Bitmap) : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap = true }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val side = minOf(b.width(), b.height()).toFloat()
        if (side <= 0f) return
        canvas.save()
        val clip = Path().apply {
            addCircle(cx, cy, side / 2f, Path.Direction.CW)
        }
        canvas.clipPath(clip)
        val bw = bitmap.width.toFloat()
        val bh = bitmap.height.toFloat()
        if (bw > 0f && bh > 0f) {
            val scale = maxOf(side / bw, side / bh)
            val dw = bw * scale
            val dh = bh * scale
            val dst = RectF(cx - dw / 2f, cy - dh / 2f, cx + dw / 2f, cy + dh / 2f)
            canvas.drawBitmap(bitmap, null, dst, paint)
        }
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}









