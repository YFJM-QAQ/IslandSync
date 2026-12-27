package com.yfjm.islandsync.ui

import com.yfjm.islandsync.SyncHub
import com.yfjm.islandsync.collect.MediaCollector
import com.yfjm.islandsync.core.MediaContent
import com.yfjm.islandsync.core.Protocol
import com.yfjm.islandsync.core.SyncObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 岛的媒体控制动作（界面预览和悬浮胶囊共用同一套语义）。
 * 自己的岛直接在本机执行；对端的岛走 ota 单播。
 */
object IslandActions {

    private val scope = CoroutineScope(Dispatchers.IO)

    fun togglePlayPause(o: SyncObject, source: String = "界面") {
        val playing = MediaContent.decode(o.content)?.playing != false
        sendOta(o, if (playing) "pause" else "play", source)
    }

    fun sendOta(o: SyncObject, action: String, source: String = "界面") {
        val model = o.originDeviceId
        if (model == SyncHub.myModel) {
            MediaCollector.current()?.handleOta(o.eid, action, null)
            SyncHub.log("$source → 本机 $action")
            return
        }
        val env = Protocol.ota(model, o.eid, action)
        scope.launch {
            SyncHub.unicast(model, env)
                .onSuccess { SyncHub.log("$source → ota $action 已发出") }
                .onFailure { SyncHub.log("$source → ota $action 失败: ${it.message}") }
        }
    }
}
