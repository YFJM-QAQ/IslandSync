package com.yfjm.islandsync.ui

import androidx.compose.runtime.mutableStateOf
import com.yfjm.islandsync.SyncHub
import com.yfjm.islandsync.core.SyncObject

/** 胶囊当前显示的设备/岛和选中位置。 */
data class CapsuleUiState(
    val devices: List<String> = emptyList(),
    val byDevice: Map<String, List<SyncObject>> = emptyMap(),
    val deviceIndex: Int = 0,
    val islandIndex: Int = 0,
) {
    val currentList: List<SyncObject>
        get() = byDevice[devices.getOrNull(deviceIndex)] ?: emptyList()

    val currentIsland: SyncObject?
        get() = currentList.getOrNull(islandIndex)
}

/**
 * 胶囊的共享状态：App 顶部胶囊和悬浮窗（CapsuleOverlay）都读这一份。
 * 任一边滑动或切换，另一边立即跟着更新。
 */
object CapsuleState {

    private val _state = mutableStateOf(CapsuleUiState())
    val state: CapsuleUiState get() = _state.value

    private val listeners = mutableSetOf<() -> Unit>()
    private var lastObjects: List<SyncObject>? = null

    @Synchronized
    fun render(objects: List<SyncObject>) {
        if (objects == lastObjects) return
        lastObjects = objects

        val old = _state.value
        val byDevice = objects.groupBy { it.originDeviceId }
        val devices = byDevice.keys.sortedByDescending { it == SyncHub.myModel }
        if (devices.isEmpty()) {
            apply(CapsuleUiState())
            return
        }

        var deviceIndex = old.deviceIndex.coerceIn(0, devices.lastIndex)
        var islandIndex = 0
        val oldIsland = old.currentIsland
        if (oldIsland != null) {
            val di = devices.indexOf(oldIsland.originDeviceId)
            if (di >= 0) {
                deviceIndex = di
                val ii = byDevice[devices[di]]?.indexOfFirst { it.id == oldIsland.id } ?: -1
                islandIndex = if (ii >= 0) ii else old.islandIndex
            }
        }
        val listSize = byDevice[devices[deviceIndex]]?.size ?: 1
        islandIndex = islandIndex.coerceIn(0, (listSize - 1).coerceAtLeast(0))
        apply(CapsuleUiState(devices, byDevice, deviceIndex, islandIndex))
    }

    /** 左右滑 axis=1（换岛），上下滑 axis=2（换设备）；dir=1 向后，-1 向前。 */
    @Synchronized
    fun swipe(axis: Int, dir: Int): Boolean {
        val s = _state.value
        if (s.devices.isEmpty()) return false
        if (axis == 1) {
            val list = s.currentList
            if (list.size <= 1) return false
            val next = (s.islandIndex + dir + list.size) % list.size
            apply(s.copy(islandIndex = next))
        } else {
            if (s.devices.size <= 1) return false
            val next = (s.deviceIndex + dir + s.devices.size) % s.devices.size
            apply(s.copy(deviceIndex = next, islandIndex = 0))
        }
        return true
    }

    fun canSwipe(axis: Int): Boolean {
        val s = _state.value
        return if (axis == 1) s.currentList.size > 1 else s.devices.size > 1
    }

    fun addListener(listener: () -> Unit) {
        synchronized(this) { listeners.add(listener) }
    }

    private fun apply(s: CapsuleUiState) {
        _state.value = s
        s.currentIsland?.let { SyncHub.selectedIslandId = it.id }
        val snapshot = synchronized(this) { listeners.toList() }
        snapshot.forEach { runCatching { it() } }
    }
}
