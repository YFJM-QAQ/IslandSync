package com.yfjm.islandsync.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yfjm.islandsync.core.SupportLevel
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

/** Miuix 皮肤：同步 | 连接 | 设置 三页 + 底部胶囊导航 */
@Composable
fun MiuixHome(
    themeColor: Int,
    themePack: ThemePack,
    onPickThemePack: (ThemePack) -> Unit,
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
    val dark = isSystemInDarkTheme()
    val seed = Color(themeColor)
    val onSeed = if (seed.luminance() > 0.5f) Color(0xFF141414) else Color.White
    val controller = remember(dark, themeColor) {
        val base = ThemeController()
        ThemeController(
            colorSchemeMode = if (dark) ColorSchemeMode.Dark else ColorSchemeMode.Light,
            lightColors = base.lightColors.copy(
                primary = seed,
                onPrimary = onSeed,
                primaryContainer = seed.copy(alpha = 0.16f).compositeOver(base.lightColors.surface),
            ),
            darkColors = base.darkColors.copy(
                primary = seed,
                onPrimary = onSeed,
                primaryContainer = seed.copy(alpha = 0.16f).compositeOver(base.darkColors.surface),
            ),
            keyColor = seed,
        )
    }
    MiuixTheme(controller = controller) {
        val colors = MiuixTheme.colorScheme
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            SwipeHomePager(
                bottomBar = { position, onSelect, onScrub ->
                    BottomPill(
                        position = position,
                        onSelect = onSelect,
                        onScrub = onScrub,
                        modifier = Modifier.navigationBarsPadding(),
                        trackColor = colors.surfaceContainer,
                        activeColor = colors.surfaceContainerHigh,
                        inactiveText = colors.onSurfaceVariantActions,
                        activeText = colors.onSurface,
                    )
                },
            ) { page ->
                when (page) {
                    0 -> Column(Modifier.fillMaxSize()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 16.dp, top = 12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            IslandCapsulePreview()
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp),
                        ) {
                            Spacer(Modifier.height(12.dp))
                            ConnectPage(
                                myName, myModel, peers,
                                notifyOn, collectOn, multicastOn,
                                onNotifyChange, onCollectChange, onMulticastChange,
                            )
                        }
                    }
                    1 -> PairingEntryPage(
                        style = PairingDialogStyle(
                            surface = colors.surface,
                            onSurface = colors.onSurface,
                            onSurfaceVariant = colors.onSurfaceSecondary,
                            primary = colors.primary,
                            onPrimary = colors.onPrimary,
                            scrim = Color.Black.copy(alpha = 0.32f),
                            useGreenStatusDots = true,
                        ),
                        myName = myName,
                        myModel = myModel,
                        peers = peers,
                    )
                    else -> Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp),
                    ) {
                        Spacer(Modifier.height(12.dp))
                        SetupPage(
                            platformLine = platformLine,
                            supportLevel = supportLevel,
                            engineLabel = engineLabel,
                            engineOptions = engineOptions,
                            engineSelected = engineSelected,
                            onPickEngine = onPickEngine,
                            themeOptions = themeOptions,
                            themeSelected = themeSelected,
                            onPickTheme = onPickTheme,
                            themePack = themePack,
                            onPickThemePack = onPickThemePack,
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
}

@Composable
private fun ConnectPage(
    myName: String,
    myModel: String,
    peers: List<PeerUi>,
    notifyOn: Boolean,
    collectOn: Boolean,
    multicastOn: Boolean,
    onNotifyChange: (Boolean) -> Unit,
    onCollectChange: (Boolean) -> Unit,
    onMulticastChange: (Boolean) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    SmallTitle("本机")
    MiuixCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(myName, fontSize = 16.sp)
                Spacer(Modifier.height(2.dp))
                Text(myModel, fontSize = 12.sp, color = colors.onSurfaceSecondary)
            }
            Text("● 运行中", fontSize = 12.sp, color = Color(0xFF4CAF50))
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("通知开关", fontSize = 15.sp)
                Spacer(Modifier.height(2.dp))
                Text("关闭后本机不显示岛", fontSize = 11.sp, color = colors.onSurfaceVariantSummary)
            }
            Switch(checked = notifyOn, onCheckedChange = onNotifyChange)
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("采集开关", fontSize = 15.sp)
                Spacer(Modifier.height(2.dp))
                Text("关闭后停止采集本机媒体", fontSize = 11.sp, color = colors.onSurfaceVariantSummary)
            }
            Switch(checked = collectOn, onCheckedChange = onCollectChange)
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("组播开关", fontSize = 15.sp)
                Spacer(Modifier.height(2.dp))
                Text("关闭后不再和其它设备收发同步数据", fontSize = 11.sp, color = colors.onSurfaceVariantSummary)
            }
            Switch(checked = multicastOn, onCheckedChange = onMulticastChange)
        }
    }

    Spacer(Modifier.height(16.dp))
    SmallTitle("在线设备")
    MiuixCard {
        if (peers.isEmpty()) {
            Text("还没发现其它设备", fontSize = 13.sp, color = colors.onSurfaceSecondary)
            Spacer(Modifier.height(2.dp))
            Text("同一 WiFi 下打开另一台即可自动发现", fontSize = 12.sp, color = colors.disabledOnSurface)
        } else {
            peers.forEachIndexed { index, p ->
                if (index > 0) Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (p.online) "●" else "○",
                        fontSize = 12.sp,
                        color = if (p.online) Color(0xFF4CAF50) else colors.disabledOnSurface,
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(p.name, fontSize = 16.sp)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "${p.model} · ${p.ageText}",
                            fontSize = 11.sp,
                            color = colors.onSurfaceSecondary,
                        )
                    }
                }
            }
        }
    }
    Spacer(Modifier.height(24.dp))
}

@Composable
private fun SetupPage(
    platformLine: String,
    supportLevel: SupportLevel,
    engineLabel: String,
    engineOptions: List<String>,
    engineSelected: Int,
    onPickEngine: (Int) -> Unit,
    themeOptions: List<String>,
    themeSelected: Int,
    onPickTheme: (Int) -> Unit,
    themePack: ThemePack,
    onPickThemePack: (ThemePack) -> Unit,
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
    val colors = MiuixTheme.colorScheme
    val context = LocalContext.current
    var themePacks by remember { mutableStateOf(ThemePackStore.list(context)) }
    val importTheme = rememberThemePackImporter { pack ->
        themePacks = ThemePackStore.list(context)
        onPickThemePack(pack)
    }
    var capsuleThemes by remember { mutableStateOf(CapsuleThemeStore.list(context)) }
    var capsuleTheme by remember { mutableStateOf(CapsuleThemeStore.current(context)) }
    val importCapsuleTheme = rememberCapsuleThemeImporter { theme ->
        capsuleThemes = CapsuleThemeStore.list(context)
        CapsuleThemeStore.select(context, theme.id)
        capsuleTheme = theme
    }
    var showEnginePicker by remember { mutableStateOf(false) }
    var showThemePicker by remember { mutableStateOf(false) }
    var showThemePackPicker by remember { mutableStateOf(false) }
    var showCapsuleThemePicker by remember { mutableStateOf(false) }
    var showGroupDialog by remember { mutableStateOf(false) }
    var showTimeoutDialog by remember { mutableStateOf(false) }
    var showIntervalDialog by remember { mutableStateOf(false) }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier
                .clip(RoundedCornerShape(50))
                .background(supportColor(supportLevel).copy(alpha = 0.12f))
                .border(1.dp, supportColor(supportLevel).copy(alpha = 0.45f), RoundedCornerShape(50))
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("●", fontSize = 10.sp, color = supportColor(supportLevel))
            Spacer(Modifier.width(6.dp))
            Text(supportLevel.label, fontSize = 11.sp, color = supportColor(supportLevel))
        }
        Spacer(Modifier.width(10.dp))
        Text(platformLine, fontSize = 13.sp, color = colors.onSurfaceSecondary)
    }
    Spacer(Modifier.height(14.dp))

    SmallTitle("通知")
    MiuixCard {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { showEnginePicker = true },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("通知模式", fontSize = 14.sp, modifier = Modifier.weight(1f))
            Text(engineLabel, fontSize = 13.sp, color = colors.onSurfaceSecondary)
            Spacer(Modifier.width(6.dp))
            Text("›", fontSize = 16.sp, color = colors.onSurfaceVariantActions)
            OptionDropdown(showEnginePicker, { showEnginePicker = false }, engineOptions, engineSelected, onPickEngine)
        }
    }

    Spacer(Modifier.height(16.dp))
    SmallTitle("权限状态")
    MiuixCard {
        checks.forEach { (label, ok) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (ok) "●" else "○",
                    fontSize = 12.sp,
                    color = if (ok) Color(0xFF4CAF50) else colors.disabledOnSurface,
                )
                Spacer(Modifier.width(8.dp))
                Text(label, fontSize = 14.sp)
            }
            Spacer(Modifier.height(6.dp))
        }
        Spacer(Modifier.height(6.dp))
        Button(onClick = onOpenAppSettings, modifier = Modifier.fillMaxWidth()) {
            Text("打开应用权限设置")
        }
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = {
                runCatching {
                    context.startActivity(
                        android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    )
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("开启无障碍保活")
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "无障碍仅用于保持后台运行，不读取屏幕内容，也不会操作其他应用。",
            fontSize = 11.sp,
            color = colors.onSurfaceSecondary,
        )
    }
    Spacer(Modifier.height(16.dp))

    SmallTitle("主题")
    MiuixCard {
        Row(
            Modifier
                .fillMaxWidth()
                .height(56.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { showThemePicker = true },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("UI风格", fontSize = 14.sp, modifier = Modifier.weight(1f))
            Text(themeOptions.getOrElse(themeSelected) { "" }, fontSize = 13.sp, color = colors.onSurfaceSecondary)
            Spacer(Modifier.width(6.dp))
            Text("›", fontSize = 16.sp, color = colors.onSurfaceVariantActions)
            OptionDropdown(showThemePicker, { showThemePicker = false }, themeOptions, themeSelected, onPickTheme)
        }
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .height(56.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { showThemePackPicker = true },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("应用主题", fontSize = 14.sp, modifier = Modifier.weight(1f))
            Text(themePack.name, fontSize = 13.sp, color = colors.onSurfaceSecondary)
            Spacer(Modifier.width(6.dp))
            Text("›", fontSize = 16.sp, color = colors.onSurfaceVariantActions)
            val selectedPackIndex = themePacks.indexOfFirst { it.id == themePack.id }.coerceAtLeast(0)
            OptionDropdown(
                showThemePackPicker,
                { showThemePackPicker = false },
                themePacks.map { it.name } + "导入应用主题",
                selectedPackIndex,
            ) { index ->
                if (index == themePacks.size) {
                    importTheme()
                } else {
                    themePacks.getOrNull(index)?.let(onPickThemePack)
                }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .height(56.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { showCapsuleThemePicker = true },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("胶囊主题", fontSize = 14.sp, modifier = Modifier.weight(1f))
            Text(capsuleTheme.name, fontSize = 13.sp, color = colors.onSurfaceSecondary)
            Spacer(Modifier.width(6.dp))
            Text("›", fontSize = 16.sp, color = colors.onSurfaceVariantActions)
            val selectedIndex = capsuleThemes.indexOfFirst { it.id == capsuleTheme.id }.coerceAtLeast(0)
            OptionDropdown(
                showCapsuleThemePicker,
                { showCapsuleThemePicker = false },
                capsuleThemes.map { it.name } + "导入胶囊主题",
                selectedIndex,
            ) { index ->
                if (index == capsuleThemes.size) {
                    importCapsuleTheme()
                } else {
                    capsuleThemes.getOrNull(index)?.let { theme ->
                        CapsuleThemeStore.select(context, theme.id)
                        capsuleTheme = theme
                    }
                }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .height(56.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("关闭遮罩", fontSize = 14.sp)
                Text("关闭设置卡片的背景", fontSize = 11.sp, color = colors.onSurfaceVariantSummary)
            }
            val noMask = LocalNoMask.current
            Switch(checked = noMask, onCheckedChange = LocalNoMaskChange.current)
        }
    }

    Spacer(Modifier.height(16.dp))
    Spacer(Modifier.height(16.dp))
    SmallTitle("高级")
    MiuixCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("高级选项", fontSize = 14.sp, modifier = Modifier.weight(1f))
            Switch(checked = advancedOn, onCheckedChange = onAdvancedChange)
        }
        AnimatedVisibility(
            visible = advancedOn,
            enter = expandVertically(tween(240)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(200)) + fadeOut(tween(140)),
            label = "advancedSection",
        ) {
            Column(
                modifier = Modifier.padding(top = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = { showGroupDialog = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("组播地址：$advGroup")
                }
                Button(
                    onClick = { showTimeoutDialog = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("超时时间：${advTimeoutSec} 秒")
                }
                Button(
                    onClick = { showIntervalDialog = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("发包间隔：${advIntervalSec} 秒")
                }
            }
        }
    }

    if (showGroupDialog) {
        TextInputDialog(
            title = "组播地址",
            initial = advGroup,
            hyperOs = true,
            onConfirm = { v -> if (v.trim().isNotEmpty()) onSetGroup(v.trim()) },
            onDismiss = { showGroupDialog = false },
        )
    }
    if (showTimeoutDialog) {
        TextInputDialog(
            title = "超时时间（秒）",
            initial = advTimeoutSec.toString(),
            numeric = true,
            hyperOs = true,
            onConfirm = { v -> v.toIntOrNull()?.let { onSetTimeoutSec(it) } },
            onDismiss = { showTimeoutDialog = false },
        )
    }
    if (showIntervalDialog) {
        TextInputDialog(
            title = "发包间隔（秒）",
            initial = advIntervalSec.toString(),
            numeric = true,
            hyperOs = true,
            onConfirm = { v -> v.toIntOrNull()?.let { onSetIntervalSec(it) } },
            onDismiss = { showIntervalDialog = false },
        )
    }


    Spacer(Modifier.height(16.dp))

    SmallTitle("开发者")
    MiuixCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("开发者调试选项", fontSize = 14.sp, modifier = Modifier.weight(1f))
            Switch(checked = devOn, onCheckedChange = onDevChange)
        }
        AnimatedVisibility(
            visible = devOn,
            enter = expandVertically(tween(240)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(200)) + fadeOut(tween(140)),
            label = "devSection",
        ) {
            Column(
                modifier = Modifier.padding(top = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(onClick = onDevPostIsland, modifier = Modifier.fillMaxWidth()) {
                    Text("发送测试岛")
                }
                Button(onClick = onDevShowCapsule, modifier = Modifier.fillMaxWidth()) {
                    Text("显示自绘胶囊")
                }
                Button(onClick = onDevBroadcastAll, modifier = Modifier.fillMaxWidth()) {
                    Text("立即广播 all")
                }
                Button(onClick = onDevClearRemote, modifier = Modifier.fillMaxWidth()) {
                    Text("清空远程岛")
                }
                Button(onClick = onDevRestart, modifier = Modifier.fillMaxWidth()) {
                    Text("重启同步服务")
                }
            }
        }
    }


    Spacer(Modifier.height(16.dp))
    var logOpen by remember { mutableStateOf(false) }

    Button(onClick = { logOpen = !logOpen }, modifier = Modifier.fillMaxWidth()) {
        Text(if (logOpen) "日志 ▾" else "日志 ▸")
    }
    AnimatedVisibility(
        visible = logOpen,
        enter = expandVertically(tween(240)) + fadeIn(tween(180)),
        exit = shrinkVertically(tween(200)) + fadeOut(tween(140)),
        label = "logSection",
    ) {
        MiuixCard {
            if (logs.isEmpty()) {
                Text("暂无日志", fontSize = 12.sp, color = colors.onSurfaceSecondary)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    logs.take(30).forEach { line ->
                        Text(line, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
    }

    Spacer(Modifier.height(24.dp))

}

/** 卡片内容统一留白：Miuix 的 Card 默认没有内边距，文字会顶着圆角边缘 */
@Composable
private fun MiuixCard(
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    val noMask = LocalNoMask.current
    Card(
        colors = CardDefaults.defaultColors(
            color = if (noMask) Color.Transparent else MiuixTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), content = content)
    }
}

private fun supportColor(level: SupportLevel): Color = when (level) {
    SupportLevel.SUPPORTED -> Color(0xFF4CAF50)
    SupportLevel.THEORETICAL -> Color(0xFFFFB300)
    SupportLevel.UNSUPPORTED -> Color(0xFFE53935)
}


