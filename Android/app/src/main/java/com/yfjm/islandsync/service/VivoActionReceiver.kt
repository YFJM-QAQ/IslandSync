package com.yfjm.islandsync.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 只给 vivo 通信组件用的回传入口。
 *
 * 通知/按钮由白名单小包发布，但点击、上一首、暂停、下一首这些业务仍然
 * 回到主包执行（主包持有房间密钥、媒体采集器和自绘胶囊）。
 *
 * 保护：exported=true + signature 级权限
 * com.yfjm.islandsync.permission.VIVO_COMPANION_BRIDGE；只有同签名的
 * vivo 小包可以发送。
 */
class VivoActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getStringExtra(EXTRA_KIND)) {
            KIND_TAP -> IslandTapReceiver().onReceive(context, intent)
            KIND_MEDIA -> MediaActionReceiver().onReceive(context, intent)
        }
    }

    companion object {
        const val EXTRA_KIND = "kind"
        const val KIND_TAP = "tap"
        const val KIND_MEDIA = "media"
        const val EXTRA_ACTION = "action"
    }
}
