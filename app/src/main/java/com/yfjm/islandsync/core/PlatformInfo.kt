package com.yfjm.islandsync.core

import android.content.Context
import android.os.Build

/**
 * 岛渲染通道（可以自动识别，也可以由用户在设置里手动指定）。
 *
 *  AUTO      —— 按厂商自动选（推荐）
 *  XIAOMI    —— 小米超级岛：ProgressStyle + promoted ongoing（系统岛）
 *  COLOROS   —— OPPO 流体云：同一个系统通知通道（ColorOS 17 实测接受）
 *  VIVO      —— vivo OriginOS：主包把展示数据交给白名单通信分包，小包发 promoted 通知
 *  SYSTEM    —— 通用 Live Updates（Android 16+ 的标准通道）
 *  NONE      —— 关闭岛（只同步、不显示）
 */
enum class IslandEngine(val label: String) {
    AUTO("自动识别"),
    XIAOMI("小米超级岛"),
    COLOROS("OPPO 流体云"),
    VIVO("VIVO 原子岛"),
    SYSTEM("通用 Live Updates"),
    NONE("关闭岛"),
}

/** 支持等级：明确支持（绿）/ 理论支持（黄）/ 不支持（红） */
enum class SupportLevel(val label: String) {
    SUPPORTED("明确支持"),
    THEORETICAL("理论支持"),
    UNSUPPORTED("不支持"),
}

object PlatformInfo {

    data class Info(
        val oem: String,
        val osName: String,
        val sdk: Int,
        val auto: IslandEngine,
    )

    fun detect(): Info {
        val m = (Build.MANUFACTURER + " " + Build.BRAND).lowercase()
        val sdk = Build.VERSION.SDK_INT

        return when {
            m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") -> {
                val v = DeviceInfo.readProp("ro.mi.os.version.name")
                    ?: DeviceInfo.readProp("ro.miui.ui.version.name")
                    ?: ""
                val os = if (v.isNotBlank() && v.any { it.isDigit() }) "HyperOS $v" else "HyperOS"
                Info("xiaomi", os, sdk, IslandEngine.XIAOMI)
            }

            m.contains("oppo") || m.contains("oneplus") || m.contains("realme") -> {
                val v = DeviceInfo.readProp("ro.build.version.oplusrom")
                    ?: DeviceInfo.readProp("ro.build.version.oplusrom.display")
                    ?: ""
                val os = if (v.isNotBlank()) "ColorOS $v" else "ColorOS"
                Info("oppo", os, sdk, IslandEngine.COLOROS)
            }

            m.contains("vivo") || m.contains("iqoo") -> {
                // Funtouch/OriginOS 都有：build.display.id 是产品名（如 OriginOS 7）
                val pretty = DeviceInfo.readProp("ro.vivo.os.build.display.id")
                val name = DeviceInfo.readProp("ro.vivo.os.name") ?: "OriginOS"
                val ver = DeviceInfo.readProp("ro.vivo.os.version") ?: ""
                Info("vivo", pretty?.takeIf { it.isNotBlank() } ?: "$name $ver".trim(), sdk, IslandEngine.VIVO)
            }

            m.contains("honor") || m.contains("hihonor") -> {
                val v = DeviceInfo.readProp("ro.build.version.magic")
                    ?: DeviceInfo.readProp("ro.build.version.magicui")
                    ?: ""
                val os = if (v.isNotBlank()) "MagicOS $v" else "Android ${Build.VERSION.RELEASE}"
                Info("honor", os, sdk, if (sdk >= 36) IslandEngine.SYSTEM else IslandEngine.NONE)
            }

            m.contains("samsung") -> {
                val v = DeviceInfo.readProp("ro.build.version.oneui") ?: ""
                val os = if (v.isNotBlank()) "OneUI $v" else "Android ${Build.VERSION.RELEASE}"
                Info("samsung", os, sdk, if (sdk >= 36) IslandEngine.SYSTEM else IslandEngine.NONE)
            }

            m.contains("nothing") -> Info("nothing", "Android ${Build.VERSION.RELEASE}", sdk,
                if (sdk >= 36) IslandEngine.SYSTEM else IslandEngine.NONE)

            else -> Info("other", "Android ${Build.VERSION.RELEASE}", sdk,
                if (sdk >= 36) IslandEngine.SYSTEM else IslandEngine.NONE)
        }
    }

    /** 按 OS 名称里的第一个版本号 */
    private fun majorOf(s: String): Int =
        Regex("\\d+").find(s)?.value?.toIntOrNull() ?: 0

    /**
     * 这台机器系统对"岛"的支持等级：
     *   小米 HyperOS 3+       明确支持（实测 3 / 4）
     *   OPPO/一加 ColorOS 16+ 明确支持（实测 17）
     *   vivo / iQOO OriginOS 7 国行 明确支持（实测 iQOO Neo11；需安装 vivo 通信组件并打开全部权限；主包负责业务）
     *   荣耀 MagicOS 10+ / 三星 OneUI 8+ / Nothing Android 17 / 其它 Android 16+ → 理论支持
     */
    fun supportLevel(): SupportLevel {
        val i = detect()
        return when (i.oem) {
            "xiaomi" -> if (xiaomiSupported()) SupportLevel.SUPPORTED else SupportLevel.UNSUPPORTED
            "oppo" -> if (majorOf(i.osName) >= 16) SupportLevel.SUPPORTED else SupportLevel.UNSUPPORTED
            "vivo" -> if (i.sdk >= 36) SupportLevel.SUPPORTED else SupportLevel.UNSUPPORTED
            // 实测 iQOO Neo11 / OriginOS 7 在权限全开时可通过白名单通信分包上原子岛；
            // 低版本系统无标准 promoted API，不支持。
            "honor" ->
                if (i.osName.startsWith("Android")) SupportLevel.THEORETICAL
                else if (majorOf(i.osName) >= 10) SupportLevel.THEORETICAL else SupportLevel.UNSUPPORTED
            "samsung" ->
                if (i.osName.startsWith("Android")) SupportLevel.THEORETICAL
                else if (majorOf(i.osName) >= 8) SupportLevel.THEORETICAL else SupportLevel.UNSUPPORTED
            "nothing" -> if (i.sdk >= 37) SupportLevel.THEORETICAL else SupportLevel.UNSUPPORTED
            else -> if (i.sdk >= 36) SupportLevel.THEORETICAL else SupportLevel.UNSUPPORTED
        }
    }

    /**
     * 小米：澎湃 3.1+（3.0.300+ 或 4+）才有 LiveUpdates API；
     * 澎湃 3 早期版本 / 2 及以下 → 不支持。
     */
    private fun xiaomiSupported(): Boolean {
        val full = DeviceInfo.readProp("ro.mi.os.version.incremental")
            ?: DeviceInfo.readProp("ro.mi.os.version.name")
            ?: ""
        val nums = Regex("\\d+").findAll(full).mapNotNull { it.value.toIntOrNull() }.toList()
        if (nums.isEmpty()) return false
        val major = nums.getOrElse(0) { 0 }
        val minor = nums.getOrElse(1) { 0 }
        val third = nums.getOrElse(2) { 0 }
        return major >= 4 || (major == 3 && (minor >= 1 || third >= 300))
    }

    private const val PREFS = "island_route"
    private const val KEY = "engine"

    /** 用户选择的通道（默认 AUTO） */
    fun engine(context: Context): IslandEngine {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null) ?: return IslandEngine.AUTO
        val e = runCatching { IslandEngine.valueOf(raw) }.getOrDefault(IslandEngine.AUTO)
        // 关闭岛 已从选项中去掉（连接页有开关），旧配置按自动处理
        return if (e == IslandEngine.NONE) IslandEngine.AUTO else e
    }

    /** 真正生效的通道（AUTO 时按系统识别） */
    fun effectiveEngine(context: Context): IslandEngine {
        val e = engine(context)
        return if (e == IslandEngine.AUTO) detect().auto else e
    }

    fun setEngine(context: Context, e: IslandEngine) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, e.name).apply()
    }

    /** 设置页里"切换"按钮用的循环顺序 */
    val CYCLE: List<IslandEngine> = listOf(
        IslandEngine.AUTO,
        IslandEngine.XIAOMI,
        IslandEngine.COLOROS,
        IslandEngine.VIVO,
        IslandEngine.SYSTEM,
    )
}
