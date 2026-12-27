package com.yfjm.islandsync.ui

import android.content.Context

/**
 * 机型代号 → 市场名 对照库。
 *
 * 三张表按优先级叠：
 *   ① 对端自己上报的真名（`all` 的 name 字段，来自 ro.product.marketname）
 *   ② assets/device_models.tsv（开源对照表，由 tools/gen_device_models.py 生成，量最大）
 *   ③ 本文件里内置的一小张兜底表
 *   ④ 都没有 → 原样返回代号
 */
object DeviceNames {

    /** 内置兜底（只在 assets 表也没收录时用） */
    private val KNOWN = mapOf(
        "23117RK66C" to "Redmi K70 Pro",
        "2410DPN6CC" to "Xiaomi 15 Pro",
        "25102RKBEC" to "REDMI K90 Pro Max",
        "M2007J17C" to "Redmi Note 9 Pro",
        "22127RK46C" to "Redmi K60 Ultra",
        "23049RAD8C" to "Redmi Note 12 Turbo",
        "22081212C" to "Redmi K50 Ultra",
        "2201123C" to "Xiaomi 12",
        "PJD110" to "OnePlus 12",
        "V2502A" to "vivo X300 Pro",
    )

    @Volatile
    private var extra: Map<String, String>? = null

    /** 启动时调用一次：读 assets/device_models.tsv */
    fun init(context: Context) {
        if (extra != null) return
        extra = runCatching {
            context.applicationContext.assets.open("device_models.tsv")
                .bufferedReader()
                .use { it.readText() }
                .lineSequence()
                .mapNotNull { raw ->
                    val l = raw.trim()
                    if (l.isEmpty() || l.startsWith("#")) return@mapNotNull null
                    val parts = l.split('\t')
                    if (parts.size < 2) return@mapNotNull null
                    parts[0].trim() to parts[1].trim()
                }
                .toMap()
        }.getOrNull() ?: emptyMap()
    }

    private fun lookup(code: String): String? = extra?.get(code) ?: KNOWN[code]

    /**
     * 有些手机上报的 name 就是机型代号（没有 ro.product.marketname，
     * 或系统属性本身填的是代号）。这种时候优先查对照表，别让代号盖掉真名。
     */
    private fun looksLikeCode(name: String, base: String): Boolean {
        if (name.equals(base, ignoreCase = true)) return true
        if (name.any { it.isWhitespace() } || name.any { it.code > 0x2E80 }) return false
        return name.any { it.isDigit() }
    }

    /**
     * 取名优先级：
     *   ① 对端自己上报的真名（`all` 里的 name，来自 ro.product.marketname）
     *   ② 对端上报的其实是代号 → assets 对照表 → 内置表
     *   ③ 都没有 → 原样返回机型代号
     */
    fun of(model: String, peerName: String? = null): String {
        val base = model.substringBeforeLast('-', model)
        val mapped = lookup(base)
        val name = peerName?.trim().orEmpty()
        if (name.isEmpty()) return mapped ?: base
        if (mapped != null && looksLikeCode(name, base)) return mapped
        return name
    }
}

/** UI 里展示的一台对端设备 */
data class PeerUi(
    val model: String,
    val name: String,
    val online: Boolean,
    val ageText: String,
)
