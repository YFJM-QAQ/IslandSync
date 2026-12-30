package com.yfjm.islandsync.vivo

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import com.yfjm.islandsync.core.SyncObject
import com.yfjm.islandsync.ui.CapsuleNotifier

/**
 * 主包 → vivo 通信组件 的桥。
 *
 * 主包负责：选岛、媒体解码、封面/主题色、标题/进度、点击和媒体按钮的业务处理。
 * vivo 小包只负责：把主包给的展示数据变成 vivo 能提升的原生通知（Promoted Ongoing）。
 *
 * 两个包必须使用同一签名证书：小包的 receiver 受 signature 级
 * `com.yfjm.islandsync.permission.VIVO_COMPANION_BRIDGE` 保护。
 */
object VivoCompanionBridge {
    private const val TAG = "IslandSync"

    const val PACKAGE = "com.example.liveupdatetest"
    const val RECEIVER_CLASS = "com.yfjm.islandsync.vivo.VivoCompanionReceiver"
    const val PROVIDER_AUTHORITY = "com.example.liveupdatetest.vivo.status"
    const val PERMISSION = "com.yfjm.islandsync.permission.VIVO_COMPANION_BRIDGE"

    const val ACTION_UPDATE = "com.yfjm.islandsync.action.VIVO_COMPANION_UPDATE"
    const val ACTION_CANCEL = "com.yfjm.islandsync.action.VIVO_COMPANION_CANCEL"

    const val EXTRA_PAYLOAD = "payload"
    const val EXTRA_ID = "id"

    const val KEY_TITLE = "title"
    const val KEY_ARTIST = "artist"
    const val KEY_PROGRESS = "progress"
    const val KEY_LYRIC = "lyric"
    const val KEY_PLAYING = "playing"
    const val KEY_COLOR = "color"
    const val KEY_COVER = "cover"

    const val NOTIFICATION_ID = 2001

    data class Status(
        val installed: Boolean,
        val canPostPromoted: Boolean,
        val notificationsEnabled: Boolean,
    ) {
        val ready: Boolean get() = installed && canPostPromoted && notificationsEnabled
    }

    fun isInstalled(context: Context): Boolean =
        runCatching {
            context.packageManager.getPackageInfo(PACKAGE, 0)
            true
        }.getOrDefault(false)

    /**
     * 主应用调用小包，让小包以白名单包名发布/更新 promoted ongoing 通知。
     * 返回 true 表示主包已经不需要再发本地普通通知。
     */
    fun render(context: Context, notifier: CapsuleNotifier, objects: List<SyncObject>): Boolean {
        if (!isInstalled(context)) return false
        val payload = notifier.buildCompanionPayload(objects) ?: return true
        return sendUpdate(context, payload)
    }

    private fun sendUpdate(context: Context, payload: Bundle): Boolean {
        val intent = Intent(ACTION_UPDATE)
            .setClassName(PACKAGE, RECEIVER_CLASS)
            .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
            .putExtra(EXTRA_PAYLOAD, payload)
            .putExtra(EXTRA_ID, NOTIFICATION_ID)
        return runCatching {
            context.sendBroadcast(intent)
            true
        }.onFailure {
            Log.w(TAG, "vivo companion send failed: ${it.message}")
        }.getOrDefault(false)
    }

    /** 停止小包的原子岛通知（撤岛/切通道/关闭通知开关时调用）。 */
    fun cancel(context: Context) {
        if (!isInstalled(context)) return
        runCatching {
            val intent = Intent(ACTION_CANCEL)
                .setClassName(PACKAGE, RECEIVER_CLASS)
                .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                .putExtra(EXTRA_ID, NOTIFICATION_ID)
            context.sendBroadcast(intent)
        }
    }

    /** 主包调试按钮：通过小包发一条测试岛。 */
    fun debugPost(context: Context): Boolean {
        if (!isInstalled(context)) return false
        val payload = Bundle().apply {
            putString(KEY_TITLE, "测试岛")
            putString(KEY_ARTIST, "vivo 通信组件")
            putInt(KEY_PROGRESS, 42)
            putBoolean(KEY_PLAYING, true)
            putInt(KEY_COLOR, 0xFF7CE0A0.toInt())
        }
        return sendUpdate(context, payload)
    }

    fun status(context: Context): Status {
        if (!isInstalled(context)) return Status(false, false, false)
        return runCatching {
            val bundle = context.contentResolver.call(
                Uri.parse("content://$PROVIDER_AUTHORITY"),
                "status",
                null,
                null,
            )
            Status(
                installed = true,
                canPostPromoted = bundle?.getBoolean("canPostPromoted", false) ?: false,
                notificationsEnabled = bundle?.getBoolean("notificationsEnabled", false) ?: false,
            )
        }.onFailure {
            Log.i(TAG, "vivo companion status unavailable: ${it.message}")
        }.getOrElse { Status(true, false, false) }
    }

    fun openCompanion(context: Context): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(PACKAGE)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return false
        return runCatching { context.startActivity(intent); true }.getOrDefault(false)
    }
}
