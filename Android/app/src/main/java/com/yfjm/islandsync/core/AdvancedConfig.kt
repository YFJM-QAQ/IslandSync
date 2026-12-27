package com.yfjm.islandsync.core

import android.content.Context

/**
 * 高级选项（设置页里打开「高级选项」开关后生效）：
 *   - 组播地址（group）
 *   - 节点超时（peer timeout，ms）
 *   - all 发包间隔（ms）
 */
object AdvancedConfig {
    private const val PREFS = "islandsync_advanced"
    private const val K_ON = "advanced_on"
    private const val K_GROUP = "mcast_group"
    private const val K_TIMEOUT = "peer_timeout_ms"
    private const val K_INTERVAL = "all_period_ms"

    const val DEFAULT_GROUP = "239.255.42.99"
    const val DEFAULT_PORT = 55556
    const val DEFAULT_TIMEOUT_MS = 12000L
    const val DEFAULT_INTERVAL_MS = 2000L

    private fun prefs(c: Context) =
        c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun on(context: Context): Boolean = prefs(context).getBoolean(K_ON, false)
    fun setOn(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(K_ON, on).apply()
    }

    fun group(context: Context): String =
        prefs(context).getString(K_GROUP, DEFAULT_GROUP)?.takeIf { it.isNotBlank() } ?: DEFAULT_GROUP

    fun setGroup(context: Context, group: String) {
        prefs(context).edit().putString(K_GROUP, group.trim()).apply()
    }

    fun port(context: Context): Int = DEFAULT_PORT

    fun peerTimeoutMs(context: Context): Long =
        prefs(context).getLong(K_TIMEOUT, DEFAULT_TIMEOUT_MS).coerceAtLeast(2000L)

    fun setPeerTimeoutMs(context: Context, ms: Long) {
        prefs(context).edit().putLong(K_TIMEOUT, ms.coerceIn(2000L, 600_000L)).apply()
    }

    fun allPeriodMs(context: Context): Long =
        prefs(context).getLong(K_INTERVAL, DEFAULT_INTERVAL_MS).coerceAtLeast(500L)

    fun setAllPeriodMs(context: Context, ms: Long) {
        prefs(context).edit().putLong(K_INTERVAL, ms.coerceIn(500L, 60_000L)).apply()
    }
}
