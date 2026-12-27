package com.yfjm.islandsync.core

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.SnapshotStateList

/**
 * 一个「岛」对象。
 *
 * 不可变：id / islandType / model / createdAt / originDeviceId
 * 可变  ：content
 *
 * id = "model:eid"（由信封拼出来，报文里不传）
 */
data class SyncObject(
    val id: String,
    val islandType: String,
    val model: String,
    val createdAt: Long,
    val content: String,
    val originDeviceId: String,
) {
    val eid: String get() = id.substringAfter(':', "")
}

/**
 * 本地对象表 —— **两个独立列表**，从根上避免"自己收到自己"的问题。
 *
 *   local  ：本机采集到的岛（自己产生、自己发送，也只可能由自己修改）
 *   remote ：从其它设备收到的岛（按 model 分区，只读）
 *
 * 这样：
 *   - 不需要按内容去重
 *   - 不需要判断"这条是不是我自己的"
 *   - 展示时就是两个列表拼起来，谁是谁一目了然
 */
class ObjectStore {

    /** 本机采集到的岛 */
    val local: SnapshotStateList<SyncObject> = mutableStateListOf()

    /** 收到的对端岛 */
    val remote: SnapshotStateList<SyncObject> = mutableStateListOf()

    /** 合并视图（只读），给 UI / 日志用 */
    val objects: List<SyncObject> get() = local + remote

    // ---------------- 查询 ----------------

    fun byModel(model: String): List<SyncObject> {
        val src = if (model == local.firstOrNull()?.originDeviceId) local else remote
        return src.filter { it.originDeviceId == model } + remote.filter { it.originDeviceId == model }
    }

    fun remoteByModel(model: String): List<SyncObject> = remote.filter { it.originDeviceId == model }

    /** 所有对端 model（按出现顺序） */
    fun remoteModels(): List<String> = remote.map { it.originDeviceId }.distinct()

    fun find(id: String): SyncObject? = objects.firstOrNull { it.id == id }

    fun findEid(model: String, eid: String): SyncObject? = find("$model:$eid")

    /** 某个分区的事件列表（发 all 用；本机分区从 local 取） */
    fun entriesOf(model: String): List<EventEntry> {
        val src = if (remoteModels().contains(model)) remoteByModel(model) else local.filter { it.originDeviceId == model }
        return src.map { EventEntry(it.eid, it.islandType, it.createdAt, it.content) }
    }

    // ---------------- 本机写（只动 local） ----------------

    fun localCreate(
        model: String,
        eid: String,
        islandType: String,
        createdAt: Long,
        content: String,
    ): Boolean {
        val id = "$model:$eid"
        if (local.any { it.id == id }) return false
        local.add(
            0,
            SyncObject(id, islandType, model, createdAt, content, model),
        )
        return true
    }

    fun localUpdate(model: String, eid: String, content: String): Boolean {
        val i = local.indexOfFirst { it.id == "$model:$eid" }
        if (i < 0) return false
        if (local[i].content == content) return false
        local[i] = local[i].copy(content = content)
        return true
    }

    fun localDelete(model: String, eid: String): Boolean {
        val i = local.indexOfFirst { it.id == "$model:$eid" }
        if (i < 0) return false
        local.removeAt(i)
        return true
    }

    // ---------------- 网络应用（只动 remote） ----------------

    /** all：整组替换某个对端分区 */
    fun replacePartition(model: String, entries: List<EventEntry>): Boolean {
        val before = remoteByModel(model).map { it.id }.toSet()
        val after = entries.map { "$model:${it.eid}" }.toSet()

        remote.removeAll { it.originDeviceId == model && it.id !in after }

        entries.forEach { e ->
            val id = "$model:${e.eid}"
            val i = remote.indexOfFirst { it.id == id }
            if (i < 0) {
                remote.add(0, SyncObject(id, e.type, model, e.created, e.content ?: "", model))
            } else if (remote[i].content != (e.content ?: "")) {
                remote[i] = remote[i].copy(content = e.content ?: "")
            }
        }
        return before != after
    }

    /** del：幂等（只动 remote） */
    fun removeEvent(model: String, eid: String): Boolean {
        val i = remote.indexOfFirst { it.id == "$model:$eid" }
        if (i < 0) return false
        remote.removeAt(i)
        return true
    }

    /** 对端离线：清掉它的整个分区 */
    fun clearOrigin(model: String): Int {
        val victims = remote.filter { it.originDeviceId == model }
        victims.forEach { remote.remove(it) }
        return victims.size
    }

    fun clear() {
        local.clear()
        remote.clear()
    }
}
