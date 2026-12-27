package com.yfjm.islandsync.service

import com.yfjm.islandsync.SyncHub

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.yfjm.islandsync.ui.IslandController

/**
 * 系统岛被点击时的入口（contentIntent 指向这个广播）。
 *
 * 为什么用广播而不用 Activity：
 * 之前用透明的 HandoffActivity，它 finish() 之后系统会把任务栈里的 MainActivity 顶回前台，
 * 表现就是「胶囊出来了，App 也开了」。广播没有界面、不进任务栈、不改变前台 Activity，
 * 用户只会看到「岛消失 → 胶囊展开」。
 */
class IslandTapReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val objects = SyncHub.store.objects.toList()
        Log.i(SyncHub.TAG, "ISLAND TAP: objects=${objects.size}")
        IslandController.attach(context)
        IslandController.handoffToCapsule(objects)
    }
}
