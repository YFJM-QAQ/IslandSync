package com.yfjm.islandsync.core

import android.content.Context

/**
 * 连接页「本机」下的三个开关：
 *
 *   notifyOn  —— 通知开关：控制「岛」是否上屏（关掉后不发岛、撤掉已有岛）
 *   collectOn —— 采集开关：控制媒体监听（关掉会停掉 MediaCollector，并把本机的岛 del all）
 *   multicastOn —— 组播开关：控制组播通道（关掉后退出组播组、停止收发组播）
 */
object RuntimeFlags {
    private const val PREFS = "islandsync_flags"
    private const val K_NOTIFY = "notify_on"
    private const val K_COLLECT = "collect_on"
    private const val K_MULTICAST = "multicast_on"

    fun notifyOn(context: Context): Boolean = prefs(context).getBoolean(K_NOTIFY, true)
    fun collectOn(context: Context): Boolean = prefs(context).getBoolean(K_COLLECT, true)
    fun multicastOn(context: Context): Boolean = prefs(context).getBoolean(K_MULTICAST, true)

    fun setNotify(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(K_NOTIFY, on).apply()
    }

    fun setCollect(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(K_COLLECT, on).apply()
    }

    fun setMulticastOn(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(K_MULTICAST, on).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
