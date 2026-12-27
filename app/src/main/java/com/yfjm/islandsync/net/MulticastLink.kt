package com.yfjm.islandsync.net

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface

/**
 * 局域网组播传输（WiFi 模式）。
 *
 * 为什么用组播而不是单播：
 *   - 单播必须知道对端 IP（要手工配置，设备换 IP 就断）
 *   - 组播只要在同一网段、同一组地址，所有设备都能收到，天然支持多设备
 *
 * 两个 Android 特有的坑：
 *   1. **MulticastLock 必须持有**，否则 WiFi 芯片会直接过滤组播包，收不到且无报错
 *   2. 组播成员要 join 在 **WiFi 网卡** 上（不能用默认网卡，否则指向蜂窝数据）
 *
 * 端口 55556 上所有设备都绑定同一端口（SO_REUSEADDR），互不冲突。
 */
class MulticastLink(private val groupAddr: String, private val port: Int) {

    private var socket: MulticastSocket? = null
    private var lock: WifiManager.MulticastLock? = null
    private var appContext: Context? = null
    private var wifiNif: NetworkInterface? = null
    @Volatile private var joined = false
    @Volatile private var enabled = false

    /** 同网段约定的组播地址（本地管理地址段 239.x） */
    private val group: InetAddress = InetAddress.getByName(groupAddr)

    fun open(context: Context, on: Boolean = true) {
        if (socket != null) return
        val app = context.applicationContext
        appContext = app

        // ① 组播锁：只在组播开启时持有；不持有的话组播包会被 WiFi 层丢弃
        if (on) acquireLock(app)

        val s = MulticastSocket(null)
        s.reuseAddress = true
        s.bind(InetSocketAddress(port))

        // ② 组播成员必须在 WiFi 网卡上；组播开关关闭时不加入组播组
        val nif = pickWifiInterface()
        wifiNif = nif
        if (nif != null) {
            runCatching { s.networkInterface = nif }
            if (on) {
                runCatching { s.joinGroup(InetSocketAddress(group, port), nif) }
                    .onFailure { Log.w(TAG, "joinGroup failed: ${it.message}") }
                    .onSuccess { joined = true }
            }
        } else {
            Log.w(TAG, "没有找到 WiFi 网卡，组播可能收不到")
        }

        runCatching { s.timeToLive = 1 }        // 只在本网段传播
        runCatching { s.loopbackMode = true }   // 关闭本机回环（自己发的不再收回来）

        socket = s
        enabled = on
        Log.i(TAG, "multicast bound $groupAddr:$port on ${nif?.name ?: "default"} enabled=$on")
    }

    /**
     * 组播总开关：
     *   关 → 退出组播组 + 释放 MulticastLock + 停止组播收发
     *   开 → 重新加入组播组 + 重新持有 MulticastLock + 恢复组播收发
     */
    fun setEnabled(on: Boolean) {
        if (on == enabled) return
        val s = socket
        val nif = wifiNif
        if (on) {
            if (s != null && nif != null) {
                runCatching { s.joinGroup(InetSocketAddress(group, port), nif) }
                    .onFailure { Log.w(TAG, "joinGroup failed: ${it.message}") }
                    .onSuccess { joined = true }
            }
            appContext?.let { acquireLock(it) }
            enabled = true
        } else {
            if (s != null && joined && nif != null) {
                runCatching { s.leaveGroup(InetSocketAddress(group, port), nif) }
                    .onFailure { Log.w(TAG, "leaveGroup failed: ${it.message}") }
            }
            joined = false
            releaseLock()
            enabled = false
        }
        Log.i(TAG, "multicast enabled=$on")
    }

    private fun acquireLock(context: Context) {
        runCatching {
            if (lock == null) {
                val wifi = context.getSystemService(WifiManager::class.java)
                lock = wifi?.createMulticastLock("IslandSync-mcast")?.apply { setReferenceCounted(false) }
            }
            lock?.acquire()
        }.onFailure { Log.w(TAG, "MulticastLock failed: ${it.message}") }
    }

    private fun releaseLock() {
        runCatching { lock?.let { if (it.isHeld) it.release() } }
            .onFailure { Log.w(TAG, "MulticastLock release failed: ${it.message}") }
    }

    /** 发到组播组：所有同组设备都会收到；组播开关关闭时不发送 */
    fun send(bytes: ByteArray): Result<Unit> {
        if (!enabled) return Result.success(Unit)
        return runCatching {
            val s = socket ?: error("组播 socket 未打开")
            s.send(DatagramPacket(bytes, bytes.size, group, port))
        }
    }

    /** 单播发送（同一 socket，指定目标 IP）：组播通道关闭时也一并停发 */
    fun sendTo(ip: String, bytes: ByteArray): Result<Unit> {
        if (!enabled) return Result.success(Unit)
        return runCatching {
            val s = socket ?: error("组播 socket 未打开")
            val addr = java.net.InetAddress.getByName(ip)
            s.send(DatagramPacket(bytes, bytes.size, addr, port))
        }
    }

    /** 阻塞收包（调用方放 IO 线程） */
    fun receiveBlocking(onText: (fromIp: String, text: String) -> Unit) {
        val s = socket ?: return
        val buf = ByteArray(8192)
        while (!s.isClosed) {
            val p = DatagramPacket(buf, buf.size)
            try {
                s.receive(p)
            } catch (e: Exception) {
                Log.w(TAG, "receive stopped: ${e.javaClass.simpleName} ${e.message}")
                return
            }
            val from = p.address?.hostAddress ?: "?"
            // 退出组播组的瞬间可能还有已排队的旧包：只有组播开启时才回调
            if (enabled) onText(from, String(p.data, 0, p.length, Charsets.UTF_8))
        }
    }

    fun close() {
        runCatching { socket?.close() }
        socket = null
        joined = false
        enabled = false
        appContext = null
        wifiNif = null
        releaseLock()
        lock = null
    }

    /** 找 WiFi 网卡（wlan0 / wlan1），要求已启用且支持组播 */
    private fun pickWifiInterface(): NetworkInterface? {
        val all = runCatching { NetworkInterface.getNetworkInterfaces() }.getOrNull() ?: return null
        var fallback: NetworkInterface? = null
        for (nif in all) {
            val ifaceUp = runCatching { nif.isUp }.getOrDefault(false)
            val mcast = runCatching { nif.supportsMulticast() }.getOrDefault(false)
            if (!ifaceUp || !mcast) continue
            val name = nif.name ?: continue
            if (name.startsWith("wlan")) return nif
            if (fallback == null) fallback = nif
        }
        return fallback
    }

    private companion object {
        const val TAG = "MulticastLink"

    }
}

