package com.yfjm.islandsync.core

import android.content.Context

/**
 * 开发者调试选项（设置页最底部的「开发者」开关）。
 * 默认关闭；打开后显示测试岛 / 自绘胶囊 / 广播 / 清空远程岛 / 重启服务等入口。
 */
object DeveloperConfig {
    private const val PREFS = "islandsync_developer"
    private const val K_ON = "dev_on"

    private fun prefs(c: Context) =
        c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun on(context: Context): Boolean = prefs(context).getBoolean(K_ON, false)

    fun setOn(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(K_ON, on).apply()
    }
}
