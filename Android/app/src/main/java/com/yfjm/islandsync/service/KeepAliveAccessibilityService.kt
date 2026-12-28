package com.yfjm.islandsync.service

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import com.yfjm.islandsync.SyncHub

/**
 * 可选的无障碍保活服务。
 *
 * 只用于让系统绑定一个无障碍服务，提高岛际通进程的后台存活率；
 * 不读取窗口内容，不执行手势，也不操作其它应用。
 */
class KeepAliveAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        SyncHub.log("无障碍保活服务已连接")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 不处理任何无障碍事件
    }

    override fun onInterrupt() {
        // 不需要响应中断
    }

    override fun onUnbind(intent: Intent?): Boolean {
        SyncHub.log("无障碍保活服务已断开")
        return super.onUnbind(intent)
    }
}

/** 用户是否已在系统无障碍设置中开启本应用的保活服务。 */
fun isKeepAliveAccessibilityEnabled(context: Context): Boolean {
    val expected = ComponentName(context, KeepAliveAccessibilityService::class.java)
    val enabled = Settings.Secure.getString(
        context.contentResolver,
        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
    ) ?: return false
    return enabled.split(':')
        .mapNotNull { ComponentName.unflattenFromString(it) }
        .any { it == expected }
}
