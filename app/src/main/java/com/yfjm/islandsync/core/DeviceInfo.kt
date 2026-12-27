package com.yfjm.islandsync.core

import android.os.Build

/**
 * 设备真名。
 *
 * 优先读系统属性 `ro.product.marketname`（小米机型的中文/英文市场名，如 "Xiaomi 15 Pro"），
 * 拿不到就退回 `ro.product.model`，再退回 `Build.MODEL`。
 *
 * 为什么用 getprop 子进程而不是 android.os.SystemProperties：
 * 后者是隐藏 API，普通应用反射会被拦；而 spawn /system/bin/getprop 不受隐藏 API 限制。
 */
object DeviceInfo {

    fun marketName(): String {
        marketNameCache?.let { return it }
        val name = readProp("ro.product.marketname")
            ?: readProp("ro.product.model")
            ?: Build.MODEL
        marketNameCache = name
        return name
    }

    private var marketNameCache: String? = null

    fun readProp(key: String): String? = runCatching {
        val p = ProcessBuilder("getprop", key).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().use { it.readText() }.trim()
        p.waitFor()
        out.ifEmpty { null }
    }.getOrNull()
}
