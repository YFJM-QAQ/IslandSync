package com.yfjm.islandsync.ui

import android.content.Context
import com.yfjm.islandsync.SyncHub
import com.yfjm.islandsync.core.IslandEngine
import com.yfjm.islandsync.core.MediaContent
import com.yfjm.islandsync.core.PlatformInfo
import com.yfjm.islandsync.core.RuntimeFlags
import com.yfjm.islandsync.core.SyncObject
import com.yfjm.islandsync.vivo.VivoCompanionBridge

/**
 * 岛的「总调度」。
 *
 * 三个呈现面：
 *   1. 系统岛（CapsuleNotifier）：promote 通知 → 小米/OPPO 等原生岛
 *   2. vivo 分包：主包把展示数据发给白名单小包，小包只负责发 promoted 通知
 *   3. 自绘胶囊（CapsuleOverlay）：悬浮窗，可完全自定义布局
 *
 * 规则（1.0）：
 *   - **只显示"收包的"**：本机采集的岛只发送、不上屏
 *   - 胶囊真的在屏幕上时，才不发布系统岛（用真实状态判断，不用旗标）
 *   - 不显示时间，只显示百分比（百分比由发送端提供）
 */
object IslandController {

    private var notifier: CapsuleNotifier? = null
    private var overlay: CapsuleOverlay? = null
    private var appContext: Context? = null

    fun attach(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        if (notifier == null) notifier = CapsuleNotifier(ctx)
        if (overlay == null) {
            overlay = CapsuleOverlay(ctx).also { o ->
                o.onHidden = {
                    runCatching { render(SyncHub.store.objects) }
                }
            }
        }
    }

    /** 只有其它设备发来的岛才展示 */
    private fun displayable(): List<SyncObject> {
        val my = SyncHub.myModel
        return SyncHub.store.objects.filter { it.originDeviceId != my }
    }

    private fun capsuleVisible(): Boolean =
        runCatching { overlay?.isShowing() == true }.getOrDefault(false)

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val pendingCancel = Runnable {
        runCatching { notifier?.cancelAll() }
        appContext?.let { runCatching { VivoCompanionBridge.cancel(it) } }
    }

    /** 常态渲染 */
    fun render(objects: List<SyncObject>) {
        val my = SyncHub.myModel
        val shown = objects.filter { it.originDeviceId != my }
        CapsuleState.render(shown)

        // 通知开关（关掉：岛不上屏，并把已有岛撤掉）
        if (appContext?.let { RuntimeFlags.notifyOn(it) } == false) {
            runCatching { notifier?.cancelAll() }
            appContext?.let { runCatching { VivoCompanionBridge.cancel(it) } }
            runCatching { overlay?.release() }
            return
        }

        if (shown.isEmpty()) {
            // 防抖：3 秒内没有新岛才真正撤销，避免"瞬间空表"让岛闪一下
            main.removeCallbacks(pendingCancel)
            main.postDelayed(pendingCancel, 3000)
            return
        }
        main.removeCallbacks(pendingCancel)

        val engine = appContext?.let { PlatformInfo.effectiveEngine(it) } ?: IslandEngine.AUTO
        if (engine == IslandEngine.NONE) {
            runCatching { notifier?.cancelAll() }
            appContext?.let { runCatching { VivoCompanionBridge.cancel(it) } }
            runCatching { overlay?.release() }
            return
        }

        // vivo：主包算好全部展示数据，交给白名单通信小包发 promoted 通知。
        // 小包不在/发送失败时退回主包普通通知，业务继续可用。
        if (engine == IslandEngine.VIVO) {
            if (!capsuleVisible()) {
                val ctx = appContext
                val sent = ctx != null && notifier?.let { VivoCompanionBridge.render(ctx, it, shown) } == true
                if (sent) notifier?.cancelLocal() else notifier?.render(shown)
            }
            overlay?.render(shown)
            return
        }

        if (!capsuleVisible()) notifier?.render(shown)
        overlay?.render(shown)
    }

    /**
     * 周期刷新进度：系统岛 / vivo 分包的通知进度不能等下一次 all 才变化。
     * 自绘胶囊由 CapsuleOverlay 自己的 250ms ticker 更新进度条。
     */
    fun refreshProgress() {
        val ctx = appContext ?: return
        if (RuntimeFlags.notifyOn(ctx) == false) return
        val shown = displayable()
        if (shown.isEmpty()) return
        // 全部暂停时进度不会变化，避免每秒无意义重建通知/系统岛
        if (shown.none { MediaContent.decode(it.content)?.playing != false }) return
        val engine = PlatformInfo.effectiveEngine(ctx)
        if (engine == IslandEngine.NONE) return
        if (engine == IslandEngine.VIVO) {
            if (!capsuleVisible()) {
                val sent = notifier?.let { VivoCompanionBridge.render(ctx, it, shown) } == true
                if (!sent) notifier?.render(shown)
            }
            return
        }
        if (!capsuleVisible()) notifier?.render(shown)
    }

    /** 系统岛 → 自绘胶囊（点岛触发） */
    fun handoffToCapsule(objects: List<SyncObject>) {
        notifier?.cancelAll()
        appContext?.let { runCatching { VivoCompanionBridge.cancel(it) } }
        overlay?.showExpanded(displayable())
    }

    /** 调试：直接发一条测试岛（不依赖网络） */
    fun debugPostIsland() {
        val ctx = appContext
        if (ctx != null && PlatformInfo.effectiveEngine(ctx) == IslandEngine.VIVO &&
            VivoCompanionBridge.debugPost(ctx)
        ) return
        notifier?.postDebugIsland()
    }

    /** 切换岛通道时清掉旧通道的通知与节流状态，下一次 render 会重新发布。 */
    fun resetForEngineChange() {
        runCatching { notifier?.cancelAll() }
        appContext?.let { runCatching { VivoCompanionBridge.cancel(it) } }
    }

    fun shutdown() {
        runCatching { overlay?.release() }
        resetForEngineChange()
    }
}
