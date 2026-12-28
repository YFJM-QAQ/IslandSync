package com.yfjm.islandsync

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.yfjm.islandsync.collect.MediaCollector
import com.yfjm.islandsync.core.AdvancedConfig
import com.yfjm.islandsync.core.DeveloperConfig
import com.yfjm.islandsync.core.IslandEngine
import com.yfjm.islandsync.core.PlatformInfo
import com.yfjm.islandsync.core.RuntimeFlags
import com.yfjm.islandsync.service.IslandNotificationListener
import com.yfjm.islandsync.service.isKeepAliveAccessibilityEnabled
import com.yfjm.islandsync.vivo.VivoCompanionBridge
import com.yfjm.islandsync.ui.DeviceNames
import com.yfjm.islandsync.ui.PeerUi
import com.yfjm.islandsync.ui.AppUiTheme
import com.yfjm.islandsync.ui.HomeScreen
import com.yfjm.islandsync.ui.ThemePackStore
import com.yfjm.islandsync.ui.UiThemeStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 设置界面（Miuix 风格）。
 *
 * 只做三件事：展示设备与状态、改组播参数、管理通知转发白名单。
 */
class MainActivity : ComponentActivity() {

    private companion object {
        const val PERM_STEP_NOTIFICATION = 0
        const val PERM_STEP_NETWORK = 1
        const val PERM_STEP_OVERLAY = 2
        const val PERM_STEP_LISTENER = 3
        const val PERM_STEP_DONE = 4
    }

    private var permissionFlowRunning = false
    private var nextPermissionStep = PERM_STEP_DONE

    // 首次启动的授权流程必须一步完成后，再触发下一步；
    // 之前在同一次 onCreate 里同时 startActivity + 两次 requestPermissions，
    // 多个系统界面互相覆盖，通知权限弹窗经常不会出现。
    private val permissionRequestLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        advancePermissionFlow()
    }

    private val settingsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        advancePermissionFlow()
    }

    private fun startPermissionFlow() {
        if (permissionFlowRunning) return
        permissionFlowRunning = true
        nextPermissionStep = PERM_STEP_NOTIFICATION
        advancePermissionFlow()
    }

    private fun advancePermissionFlow() {
        if (!permissionFlowRunning) return
        while (nextPermissionStep < PERM_STEP_DONE) {
            val step = nextPermissionStep
            nextPermissionStep++
            when (step) {
                PERM_STEP_NOTIFICATION -> {
                    if (Build.VERSION.SDK_INT >= 33 &&
                        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                            PackageManager.PERMISSION_GRANTED
                    ) {
                        permissionRequestLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                        return
                    }
                }

                PERM_STEP_NETWORK -> {
                    val netPerms = mutableListOf<String>()
                    if (Build.VERSION.SDK_INT >= 33) {
                        netPerms += Manifest.permission.NEARBY_WIFI_DEVICES
                    }
                    if (Build.VERSION.SDK_INT >= 37) {
                        netPerms += "android.permission.ACCESS_LOCAL_NETWORK"
                    }
                    val missing = netPerms.filter {
                        checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
                    }
                    if (missing.isNotEmpty()) {
                        permissionRequestLauncher.launch(missing.toTypedArray())
                        return
                    }
                }

                PERM_STEP_OVERLAY -> {
                    if (!Settings.canDrawOverlays(this)) {
                        val launched = runCatching {
                            settingsLauncher.launch(
                                Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:$packageName"),
                                )
                            )
                        }.onFailure {
                            Log.w(SyncHub.TAG, "打开悬浮窗设置失败: ${it.message}")
                        }.isSuccess
                        if (launched) return
                    }
                }

                PERM_STEP_LISTENER -> {
                    if (!hasNotificationAccess()) {
                        val launched = runCatching {
                            settingsLauncher.launch(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        }.onFailure {
                            Log.w(SyncHub.TAG, "打开通知使用权设置失败: ${it.message}")
                        }.isSuccess
                        if (launched) return
                    }
                }
            }
        }
        permissionFlowRunning = false
    }

    private fun hasNotificationAccess(): Boolean {
        val enabled = Settings.Secure.getString(
            contentResolver,
            "enabled_notification_listeners",
        ) ?: return false
        val mine = ComponentName(this, IslandNotificationListener::class.java)
        return enabled.split(":").any {
            it.contains(mine.flattenToString()) || it.contains(mine.flattenToShortString())
        }
    }

    private fun ageText(ms: Long): String = when {
        ms < 6_000 -> "刚刚"
        ms < 60_000 -> "${ms / 1000} 秒前"
        ms < 3_600_000 -> "${ms / 60_000} 分钟前"
        else -> "${ms / 3_600_000} 小时前"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 状态栏/导航栏图标跟随系统深浅色：浅色底用黑字，深色底用白字
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !night
            isAppearanceLightNavigationBars = !night
        }

        SyncHub.loadIdentity(this)
        SyncHub.loadNetConfig(this)
        SyncHub.ensureStarted(this)
        Log.i(SyncHub.TAG, "本机名称：" + com.yfjm.islandsync.ui.DeviceNames.of(SyncHub.myModel) + " / model=" + SyncHub.myModel)

        startPermissionFlow()

        // 调试入口：adb --ez quit true → 走和「退出运行」按钮一样的路径
        if (intent?.getBooleanExtra("quit", false) == true) {
            android.os.Handler(mainLooper).postDelayed({
                SyncHub.shutdownAll(this)
                finishAndRemoveTask()
            }, 800)
        }

        // 调试入口
        if (intent?.getBooleanExtra("testIsland", false) == true) {
            android.os.Handler(mainLooper).postDelayed({
                com.yfjm.islandsync.ui.IslandController.debugPostIsland()
            }, 1200)
        }
        if (intent?.getBooleanExtra("showCapsule", false) == true) {
            android.os.Handler(mainLooper).postDelayed({
                com.yfjm.islandsync.ui.IslandController.handoffToCapsule(SyncHub.store.objects)
            }, 1200)
        }

        setContent {
            var themePack by remember { mutableStateOf(ThemePackStore.current(this@MainActivity)) }
            var noMask by remember { mutableStateOf(UiThemeStore.disableMasks(this@MainActivity)) }
            var tick by remember { mutableIntStateOf(0) }
            var theme by remember { mutableStateOf(UiThemeStore.get(this@MainActivity)) }
            var engineLabel by remember { mutableStateOf(PlatformInfo.effectiveEngine(this@MainActivity).label) }
            var notifyOn by remember { mutableStateOf(RuntimeFlags.notifyOn(this@MainActivity)) }
            var collectOn by remember { mutableStateOf(RuntimeFlags.collectOn(this@MainActivity)) }
            var multicastOn by remember { mutableStateOf(RuntimeFlags.multicastOn(this@MainActivity)) }
            var advOn by remember { mutableStateOf(AdvancedConfig.on(this@MainActivity)) }
            var advGroup by remember { mutableStateOf(AdvancedConfig.group(this@MainActivity)) }
            var advTimeoutSec by remember { mutableStateOf((AdvancedConfig.peerTimeoutMs(this@MainActivity) / 1000).toInt()) }
            var advIntervalSec by remember { mutableStateOf((AdvancedConfig.allPeriodMs(this@MainActivity) / 1000).toInt()) }
            var devOn by remember { mutableStateOf(DeveloperConfig.on(this@MainActivity)) }

            // 每秒刷新一次（设备在线状态、日志、权限）
            LaunchedEffect(Unit) {
                while (true) {
                    delay(1000)
                    tick++
                }
            }

            val now = System.currentTimeMillis()
            val peers: List<PeerUi> = remember(tick) {
                SyncHub.peerLastSeen.entries
                    .filter { it.key != SyncHub.myModel }        // 排除自己
                    .sortedBy { it.key }                    // 固定按机型排序，不随最近心跳时间来回跳
                    .map { (model, ts) ->
                        val age = now - ts
                        PeerUi(
                            model = model,
                            name = DeviceNames.of(model, SyncHub.peerNames[model]),
                            online = age < 6_000,
                            ageText = ageText(age),
                        )
                    }
            }

            val vivoNative = PlatformInfo.effectiveEngine(this@MainActivity) == IslandEngine.VIVO
            val companion = remember(tick, engineLabel) {
                if (vivoNative) VivoCompanionBridge.status(this@MainActivity) else null
            }

            val checks = remember(tick, vivoNative, companion) {
                val base = listOf(
                    "前台服务运行中" to (SyncHub.link != null),
                    "通知权限" to (if (Build.VERSION.SDK_INT >= 33) {
                        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                            PackageManager.PERMISSION_GRANTED
                    } else true),
                    "本地网络权限" to when {
                        // Android 17+：正式运行时权限 ACCESS_LOCAL_NETWORK
                        Build.VERSION.SDK_INT >= 37 ->
                            checkSelfPermission("android.permission.ACCESS_LOCAL_NETWORK") ==
                                PackageManager.PERMISSION_GRANTED
                        // Android 13–16：附近设备（Android 16 的本地网络保护也映射到这里）
                        Build.VERSION.SDK_INT >= 33 ->
                            checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) ==
                                PackageManager.PERMISSION_GRANTED
                        else -> true
                    },
                    "通知使用权" to hasNotificationAccess(),
                    "通知提升（实时更新）" to (if (Build.VERSION.SDK_INT >= 36) {
                        getSystemService(android.app.NotificationManager::class.java)
                            ?.canPostPromotedNotifications() ?: false
                    } else false),
                    "电池不受限制" to (getSystemService(android.os.PowerManager::class.java)
                        ?.isIgnoringBatteryOptimizations(packageName) ?: false),
                    "无障碍保活（可选）" to isKeepAliveAccessibilityEnabled(this@MainActivity),
                )
                if (vivoNative) {
                    base.filterNot { it.first == "通知提升（实时更新）" } + listOf(
                        "vivo 原子岛通信组件" to (companion?.installed == true),
                        "vivo 原子岛通信权限" to (companion?.canPostPromoted == true),
                    )
                } else base
            }

            HomeScreen(
                theme = theme,
                themePack = themePack,
                onPickThemePack = { pack ->
                    ThemePackStore.select(this@MainActivity, pack.id)
                    themePack = pack
                },
                noMask = noMask,
                onNoMaskChange = { enabled ->
                    UiThemeStore.setDisableMasks(this@MainActivity, enabled)
                    noMask = enabled
                },
                myName = SyncHub.myDisplayName.ifEmpty { DeviceNames.of(SyncHub.myModel) },
                myModel = SyncHub.myModel,
                peers = peers,
                platformLine = PlatformInfo.detect().let { "${it.osName} \u00b7 SDK ${it.sdk}" },
                supportLevel = PlatformInfo.supportLevel(),
                notifyOn = notifyOn,
                collectOn = collectOn,
                multicastOn = multicastOn,
                onNotifyChange = { on ->
                    RuntimeFlags.setNotify(this@MainActivity, on)
                    notifyOn = on
                    SyncHub.log(if (on) "通知开关：开" else "通知开关：关")
                    com.yfjm.islandsync.ui.IslandController.render(SyncHub.store.objects)
                },
                onCollectChange = { on ->
                    RuntimeFlags.setCollect(this@MainActivity, on)
                    collectOn = on
                    if (on) {
                        MediaCollector.ensureStarted(this@MainActivity)
                        SyncHub.log("采集开关：开")
                    } else {
                        MediaCollector.shutdown()
                        SyncHub.sendDelAllLocal(this@MainActivity)
                        SyncHub.log("采集开关：关（已 del 掉本机岛）")
                    }
                },
                onMulticastChange = { on ->
                    RuntimeFlags.setMulticastOn(this@MainActivity, on)
                    multicastOn = on
                    // 真正的组播总开关：退出/加入组播组、释放/持有 MulticastLock、停发/恢复发送
                    SyncHub.link?.setEnabled(on)
                    SyncHub.log(if (on) "组播开关：开" else "组播开关：关（已退出组播，不监听不广播）")
                },
                engineLabel = engineLabel,
                engineOptions = PlatformInfo.CYCLE.map { it.label },
                engineSelected = PlatformInfo.CYCLE.indexOf(PlatformInfo.engine(this@MainActivity)).coerceAtLeast(0),
                onPickEngine = { index ->
                    val next = PlatformInfo.CYCLE.getOrNull(index)
                    if (next != null) {
                        PlatformInfo.setEngine(this@MainActivity, next)
                        engineLabel = PlatformInfo.effectiveEngine(this@MainActivity).label
                        com.yfjm.islandsync.ui.IslandController.resetForEngineChange()
                        SyncHub.log("岛通道 → $engineLabel")
                        com.yfjm.islandsync.ui.IslandController.render(SyncHub.store.objects)
                    }
                },
                themeOptions = AppUiTheme.values().map { it.label },
                themeSelected = theme.ordinal,
                onPickTheme = { index ->
                    val next = AppUiTheme.values().getOrNull(index)
                    if (next != null) {
                        UiThemeStore.set(this@MainActivity, next)
                        theme = next
                        SyncHub.log("界面主题 → " + next.label)
                    }
                },
                checks = checks,
                onOpenAppSettings = {
                    runCatching {
                        val vivo = PlatformInfo.effectiveEngine(this@MainActivity) == IslandEngine.VIVO
                        val targetPackage =
                            if (vivo && VivoCompanionBridge.isInstalled(this@MainActivity)) {
                                VivoCompanionBridge.PACKAGE
                            } else packageName
                        startActivity(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:$targetPackage"),
                            )
                        )
                    }.onFailure { Log.w(SyncHub.TAG, "打开应用设置失败: ${it.message}") }
                },
                onOpenPromotionSettings = {
                    runCatching {
                        val vivo = PlatformInfo.effectiveEngine(this@MainActivity) == IslandEngine.VIVO
                        if (vivo && VivoCompanionBridge.openCompanion(this@MainActivity)) return@runCatching
                        startActivity(
                            Intent(
                                "android.settings.APP_NOTIFICATION_PROMOTION_SETTINGS",
                                android.net.Uri.EMPTY,
                            ).putExtra("android.provider.extra.APP_PACKAGE", packageName)
                        )
                    }.onFailure { Log.w(SyncHub.TAG, "打开通知提升设置失败: ${it.message}") }
                },
                advancedOn = advOn,
                advGroup = advGroup,
                advTimeoutSec = advTimeoutSec,
                advIntervalSec = advIntervalSec,
                onAdvancedChange = { on ->
                    AdvancedConfig.setOn(this@MainActivity, on)
                    advOn = on
                },
                onSetGroup = { g ->
                    AdvancedConfig.setGroup(this@MainActivity, g)
                    advGroup = g
                    SyncHub.log("组播地址 → $g")
                    SyncHub.restart(this@MainActivity)
                },
                onSetTimeoutSec = { sec ->
                    AdvancedConfig.setPeerTimeoutMs(this@MainActivity, sec * 1000L)
                    advTimeoutSec = sec
                    SyncHub.log("超时时间 → $sec 秒")
                },
                onSetIntervalSec = { sec ->
                    AdvancedConfig.setAllPeriodMs(this@MainActivity, sec * 1000L)
                    advIntervalSec = sec
                    SyncHub.log("发包间隔 → $sec 秒")
                },
                devOn = devOn,
                onDevChange = { on ->
                    DeveloperConfig.setOn(this@MainActivity, on)
                    devOn = on
                    SyncHub.log(if (on) "开发者调试选项：开" else "开发者调试选项：关")
                },
                onDevPostIsland = {
                    com.yfjm.islandsync.ui.IslandController.debugPostIsland()
                    SyncHub.log("调试：已发送测试岛")
                },
                onDevShowCapsule = {
                    com.yfjm.islandsync.ui.IslandController.handoffToCapsule(SyncHub.store.objects)
                    SyncHub.log("调试：显示自绘胶囊")
                },
                onDevBroadcastAll = {
                    SyncHub.sendOwnAll(this@MainActivity)
                    SyncHub.log("调试：立即广播 all")
                },
                onDevClearRemote = {
                    val n = SyncHub.store.remote.size
                    SyncHub.store.remote.clear()
                    com.yfjm.islandsync.ui.IslandController.render(SyncHub.store.objects)
                    SyncHub.log("调试：清空远程岛（$n 个）")
                },
                onDevRestart = {
                    SyncHub.restart(this@MainActivity)
                    SyncHub.log("调试：重启同步服务")
                },
                logs = SyncHub.logs,
            )

        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.getBooleanExtra("quit", false) == true) {
            android.os.Handler(mainLooper).postDelayed({
                SyncHub.shutdownAll(this)
                finishAndRemoveTask()
            }, 300)
        }
        if (intent?.getBooleanExtra("showCapsule", false) == true) {
            android.os.Handler(mainLooper).postDelayed({
                com.yfjm.islandsync.ui.IslandController.handoffToCapsule(SyncHub.store.objects)
            }, 300)
        }
    }

    override fun onDestroy() {
        // 故意不关 socket：界面销毁 ≠ 同步结束
        super.onDestroy()
    }
}




