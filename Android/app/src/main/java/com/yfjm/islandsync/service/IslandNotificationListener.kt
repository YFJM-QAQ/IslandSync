package com.yfjm.islandsync.service

import com.yfjm.islandsync.SyncHub

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.yfjm.islandsync.collect.MediaCollector

/**
 * 通知使用权载体 —— 两个职责：
 *   作为 MediaSessionManager 的权限凭据（媒体采集）。
 *   通知转发功能已砍掉，本服务不再处理其它应用的通知。
 */
class IslandNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        Log.i(TAG, "通知使用权已授予")
        SyncHub.log("媒体采集已启动")
        MediaCollector.ensureStarted(this)
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        if (instance === this) instance = null
        Log.i(TAG, "通知使用权被收回")
        MediaCollector.shutdown()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        MediaCollector.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "IslandSync"

        @Volatile
        private var instance: IslandNotificationListener? = null

        /** 全部应用的活动通知；未连接时返回 null。 */
        fun activeNotifications(): Array<StatusBarNotification>? =
            instance?.getActiveNotifications()
    }
}
