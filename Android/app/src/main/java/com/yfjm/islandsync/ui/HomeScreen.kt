package com.yfjm.islandsync.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import com.yfjm.islandsync.core.SupportLevel

/**
 * 顶层界面：根据主题在 Miuix 皮肤 / 经典皮肤之间切换。
 * 两套皮肤各自实现「连接 | 设置」两页 + 底部胶囊导航。
 */
@Composable
fun HomeScreen(
    theme: AppUiTheme,
    themePack: ThemePack,
    onPickThemePack: (ThemePack) -> Unit,
    noMask: Boolean,
    onNoMaskChange: (Boolean) -> Unit,
    myName: String,
    myModel: String,
    peers: List<PeerUi>,
    notifyOn: Boolean,
    collectOn: Boolean,
    multicastOn: Boolean,
    onNotifyChange: (Boolean) -> Unit,
    onCollectChange: (Boolean) -> Unit,
    onMulticastChange: (Boolean) -> Unit,
    platformLine: String,
    supportLevel: SupportLevel,
    engineLabel: String,
    engineOptions: List<String>,
    engineSelected: Int,
    onPickEngine: (Int) -> Unit,
    themeOptions: List<String>,
    themeSelected: Int,
    onPickTheme: (Int) -> Unit,
    checks: List<Pair<String, Boolean>>,
    onOpenAppSettings: () -> Unit,
    onOpenPromotionSettings: () -> Unit,
    logs: List<String>,
    advancedOn: Boolean,
    advGroup: String,
    advTimeoutSec: Int,
    advIntervalSec: Int,
    onAdvancedChange: (Boolean) -> Unit,
    onSetGroup: (String) -> Unit,
    onSetTimeoutSec: (Int) -> Unit,
    onSetIntervalSec: (Int) -> Unit,
    devOn: Boolean,
    onDevChange: (Boolean) -> Unit,
    onDevPostIsland: () -> Unit,
    onDevShowCapsule: () -> Unit,
    onDevBroadcastAll: () -> Unit,
    onDevClearRemote: () -> Unit,
    onDevRestart: () -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(
            LocalNoMask provides noMask,
            LocalNoMaskChange provides onNoMaskChange,
        ) {
            ThemeBackground(themePack)
            Crossfade(
            targetState = theme,
            animationSpec = tween(durationMillis = 220),
            label = "themeSwitch",
        ) { currentTheme ->
            if (currentTheme == AppUiTheme.CLASSIC) {
            ClassicHome(
            themeColor = themePack.themeColor,
            themePack = themePack,
            onPickThemePack = onPickThemePack,
            myName = myName,
            myModel = myModel,
            peers = peers,
            notifyOn = notifyOn,
            collectOn = collectOn,
            multicastOn = multicastOn,
            onNotifyChange = onNotifyChange,
            onCollectChange = onCollectChange,
            onMulticastChange = onMulticastChange,
            platformLine = platformLine,
            supportLevel = supportLevel,
            engineLabel = engineLabel,
            engineOptions = engineOptions,
            engineSelected = engineSelected,
            onPickEngine = onPickEngine,
            themeOptions = themeOptions,
            themeSelected = themeSelected,
            onPickTheme = onPickTheme,
            checks = checks,
            onOpenAppSettings = onOpenAppSettings,
            onOpenPromotionSettings = onOpenPromotionSettings,
            logs = logs,
            advancedOn = advancedOn,
            advGroup = advGroup,
            advTimeoutSec = advTimeoutSec,
            advIntervalSec = advIntervalSec,
            onAdvancedChange = onAdvancedChange,
            onSetGroup = onSetGroup,
            onSetTimeoutSec = onSetTimeoutSec,
            onSetIntervalSec = onSetIntervalSec,
            devOn = devOn,
            onDevChange = onDevChange,
            onDevPostIsland = onDevPostIsland,
            onDevShowCapsule = onDevShowCapsule,
            onDevBroadcastAll = onDevBroadcastAll,
            onDevClearRemote = onDevClearRemote,
            onDevRestart = onDevRestart,
        )
    } else {
        MiuixHome(
            themeColor = themePack.themeColor,
            themePack = themePack,
            onPickThemePack = onPickThemePack,
            myName = myName,
            myModel = myModel,
            peers = peers,
            notifyOn = notifyOn,
            collectOn = collectOn,
            multicastOn = multicastOn,
            onNotifyChange = onNotifyChange,
            onCollectChange = onCollectChange,
            onMulticastChange = onMulticastChange,
            platformLine = platformLine,
            supportLevel = supportLevel,
            engineLabel = engineLabel,
            engineOptions = engineOptions,
            engineSelected = engineSelected,
            onPickEngine = onPickEngine,
            themeOptions = themeOptions,
            themeSelected = themeSelected,
            onPickTheme = onPickTheme,
            checks = checks,
            onOpenAppSettings = onOpenAppSettings,
            onOpenPromotionSettings = onOpenPromotionSettings,
            logs = logs,
            advancedOn = advancedOn,
            advGroup = advGroup,
            advTimeoutSec = advTimeoutSec,
            advIntervalSec = advIntervalSec,
            onAdvancedChange = onAdvancedChange,
            onSetGroup = onSetGroup,
            onSetTimeoutSec = onSetTimeoutSec,
            onSetIntervalSec = onSetIntervalSec,
            devOn = devOn,
            onDevChange = onDevChange,
            onDevPostIsland = onDevPostIsland,
            onDevShowCapsule = onDevShowCapsule,
            onDevBroadcastAll = onDevBroadcastAll,
            onDevClearRemote = onDevClearRemote,
            onDevRestart = onDevRestart,
        )
    }
    }
    }
    }
}
