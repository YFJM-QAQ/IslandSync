package com.yfjm.islandsync.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.yfjm.islandsync.SyncHub
import com.yfjm.islandsync.collect.MediaCollector
import com.yfjm.islandsync.core.Protocol

/**
 * 通知栏 / 岛上的媒体按钮 → ota 反向控制。
 *
 * 动作来自胶囊同款指令：prev / toggle / next。
 * - 岛是别人的：单播 ota 给 origin
 * - 岛是本机的：直接本地执行
 */
class MediaActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.getStringExtra(EXTRA_ACTION) ?: return
        val id = SyncHub.selectedIslandId ?: return
        val obj = SyncHub.store.find(id) ?: return

        if (obj.originDeviceId == SyncHub.myModel) {
            // 自己的岛：本地直接执行
            MediaCollector.current()?.handleOta(obj.eid, action, null)
            return
        }

        val env = Protocol.ota(obj.originDeviceId, obj.eid, action)
        Thread {
            SyncHub.unicast(obj.originDeviceId, env)
                .onSuccess { SyncHub.log("通知按钮 → ota $action 已发出") }
                .onFailure { SyncHub.log("通知按钮 → ota $action 失败: ${it.message}") }
        }.start()
    }

    companion object {
        const val EXTRA_ACTION = "action"
    }
}
