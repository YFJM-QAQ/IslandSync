package com.yfjm.islandsync.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yfjm.islandsync.core.SupportLevel

/**
 * 经典皮肤 —— Google 原生 Material3（Material You）。
 *
 * 用 MaterialTheme + 动态取色（Android 12+ 跟随壁纸；以下退回默认 lightColorScheme），
 * 颜色全部取自 colorScheme，按钮/卡片/分隔线都是 Material3 的标准形态。
 */
@Composable
fun ClassicHome(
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
    val ctx = LocalContext.current
    val dark = isSystemInDarkTheme()
    val baseScheme = if (Build.VERSION.SDK_INT >= 31) {
        if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
    } else {
        if (dark) darkColorScheme() else lightColorScheme()
    }
    var customColor by remember { mutableStateOf(UiThemeStore.materialColor(ctx)) }
    val effectiveColor = customColor ?: themeColor
    val scheme = baseScheme.withPrimary(Color(effectiveColor))
    MaterialTheme(colorScheme = scheme) {
        Surface(modifier = Modifier.fillMaxSize(), color = Color.Transparent) {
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
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            activeColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                            inactiveText = MaterialTheme.colorScheme.onSurfaceVariant,
                            activeText = MaterialTheme.colorScheme.onSurface,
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
                                ClassicConnect(
                                    myName, myModel, peers,
                                    notifyOn, collectOn, multicastOn,
                                    onNotifyChange, onCollectChange, onMulticastChange,
                                )
                            }
                        }
                        1 -> PairingEntryPage(
                            style = PairingDialogStyle(
                                surface = MaterialTheme.colorScheme.surfaceContainer,
                                onSurface = MaterialTheme.colorScheme.onSurface,
                                onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant,
                                primary = MaterialTheme.colorScheme.primary,
                                onPrimary = MaterialTheme.colorScheme.onPrimary,
                                scrim = Color.Black.copy(alpha = 0.42f),
                                useGreenStatusDots = false,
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
                            ClassicSetup(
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
                                customColor = customColor,
                                onPickColor = { argb ->
                                    UiThemeStore.setMaterialColor(ctx, argb)
                                    customColor = argb
                                },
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
}

@Composable
private fun ClassicConnect(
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
    SectionTitle("本机")
    ClassicCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    myName,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(Modifier.height(2.dp))
                Text(myModel, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            }
            Text("● 运行中", color = MaterialTheme.colorScheme.primary, fontSize = 12.sp)
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("通知开关", color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp)
                Spacer(Modifier.height(2.dp))
                Text("关闭后本机不显示岛", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
            }
            Switch(checked = notifyOn, onCheckedChange = onNotifyChange)
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("采集开关", color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp)
                Spacer(Modifier.height(2.dp))
                Text(
                    "关闭后停止采集本机媒体",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                )
            }
            Switch(checked = collectOn, onCheckedChange = onCollectChange)
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("组播开关", color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp)
                Spacer(Modifier.height(2.dp))
                Text(
                    "关闭后不再和其它设备收发同步数据",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                )
            }
            Switch(checked = multicastOn, onCheckedChange = onMulticastChange)
        }
    }

    Spacer(Modifier.height(14.dp))
    SectionTitle("在线设备")
    ClassicCard {
        if (peers.isEmpty()) {
            Text("还没发现其它设备", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            Spacer(Modifier.height(2.dp))
            Text(
                "同一 WiFi 下打开另一台即可自动发现",
                color = MaterialTheme.colorScheme.outline,
                fontSize = 12.sp,
            )
        } else {
            peers.forEachIndexed { index, p ->
                if (index > 0) {
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(Modifier.height(10.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (p.online) "●" else "○",
                        color = if (p.online) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.outline,
                        fontSize = 12.sp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(p.name, color = MaterialTheme.colorScheme.onSurface, fontSize = 16.sp)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "${p.model} · ${p.ageText}",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.sp,
                        )
                    }
                }
            }
        }
    }
    Spacer(Modifier.height(24.dp))
}

@Composable
private fun ClassicSetup(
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
    customColor: Int?,
    onPickColor: (Int?) -> Unit,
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
    var showColorPicker by remember { mutableStateOf(false) }
    var showGroupDialog by remember { mutableStateOf(false) }
    var showTimeoutDialog by remember { mutableStateOf(false) }
    var showIntervalDialog by remember { mutableStateOf(false) }
    val swatchColor = customColor?.let { Color(it) } ?: MaterialTheme.colorScheme.primary

    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier
                .clip(RoundedCornerShape(50))
                .background(supportColor(supportLevel).copy(alpha = 0.12f))
                .border(1.dp, supportColor(supportLevel).copy(alpha = 0.45f), RoundedCornerShape(50))
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("●", color = supportColor(supportLevel), fontSize = 10.sp)
            Spacer(Modifier.width(6.dp))
            Text(supportLevel.label, color = supportColor(supportLevel), fontSize = 11.sp)
        }
        Spacer(Modifier.width(10.dp))
        Text(platformLine, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
    }
    Spacer(Modifier.height(14.dp))

    SectionTitle("通知")
    ClassicCard {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { showEnginePicker = true },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "通知模式",
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 14.sp,
                modifier = Modifier.weight(1f),
            )
            Text(engineLabel, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            Spacer(Modifier.width(6.dp))
            Text("›", color = MaterialTheme.colorScheme.outline, fontSize = 16.sp)
            MaterialOptionDropdown(showEnginePicker, { showEnginePicker = false }, engineOptions, engineSelected, onPickEngine)
        }
    }

    Spacer(Modifier.height(14.dp))
    SectionTitle("权限状态")
    ClassicCard {
        checks.forEach { (label, ok) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (ok) "●" else "○",
                    color = if (ok) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.outline,
                    fontSize = 12.sp,
                )
                Spacer(Modifier.width(8.dp))
                Text(label, color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp)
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
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 11.sp,
        )
    }
    Spacer(Modifier.height(14.dp))

    SectionTitle("主题")
    ClassicCard {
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
            Text(
                "UI风格",
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 14.sp,
                modifier = Modifier.weight(1f),
            )
            Text(
                themeOptions.getOrElse(themeSelected) { "" },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
            )
            Spacer(Modifier.width(6.dp))
            Text("›", color = MaterialTheme.colorScheme.outline, fontSize = 16.sp)
            MaterialOptionDropdown(showThemePicker, { showThemePicker = false }, themeOptions, themeSelected, onPickTheme)
        }
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .height(56.dp)
                .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { showColorPicker = true },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "主题颜色",
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 14.sp,
                modifier = Modifier.weight(1f),
            )
            Box(
                Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(swatchColor)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                customColor?.let { String.format("#%08X", it) } ?: "默认",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
            )
            Spacer(Modifier.width(6.dp))
            Text("›", color = MaterialTheme.colorScheme.outline, fontSize = 16.sp)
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
            Text(
                "应用主题",
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 14.sp,
                modifier = Modifier.weight(1f),
            )
            Text(
                themePack.name,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
            )
            Spacer(Modifier.width(6.dp))
            Text("›", color = MaterialTheme.colorScheme.outline, fontSize = 16.sp)
            val selectedPackIndex = themePacks.indexOfFirst { it.id == themePack.id }.coerceAtLeast(0)
            MaterialOptionDropdown(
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
            Text(
                "胶囊主题",
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 14.sp,
                modifier = Modifier.weight(1f),
            )
            Text(
                capsuleTheme.name,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
            )
            Spacer(Modifier.width(6.dp))
            Text("›", color = MaterialTheme.colorScheme.outline, fontSize = 16.sp)
            val selectedIndex = capsuleThemes.indexOfFirst { it.id == capsuleTheme.id }.coerceAtLeast(0)
            MaterialOptionDropdown(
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
                Text("关闭遮罩", color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp)
                Text(
                    "关闭设置卡片的背景",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                )
            }
            val noMask = LocalNoMask.current
            Switch(checked = noMask, onCheckedChange = LocalNoMaskChange.current)
        }
    }
    if (showColorPicker) {
        ColorPickerDialog(
            initialColor = swatchColor,
            onDismiss = { showColorPicker = false },
            onConfirm = { color ->
                onPickColor(color.toArgb())
                showColorPicker = false
            },
            onReset = {
                onPickColor(null)
                showColorPicker = false
            },
        )
    }
    Spacer(Modifier.height(14.dp))
    Spacer(Modifier.height(14.dp))
    SectionTitle("高级")
    ClassicCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "高级选项",
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 14.sp,
                modifier = Modifier.weight(1f),
            )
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
                FilledTonalButton(
                    onClick = { showGroupDialog = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("组播地址：$advGroup")
                }
                FilledTonalButton(
                    onClick = { showTimeoutDialog = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("超时时间：${advTimeoutSec} 秒")
                }
                FilledTonalButton(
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
            onConfirm = { v -> if (v.trim().isNotEmpty()) onSetGroup(v.trim()) },
            onDismiss = { showGroupDialog = false },
        )
    }
    if (showTimeoutDialog) {
        TextInputDialog(
            title = "超时时间（秒）",
            initial = advTimeoutSec.toString(),
            numeric = true,
            onConfirm = { v -> v.toIntOrNull()?.let { onSetTimeoutSec(it) } },
            onDismiss = { showTimeoutDialog = false },
        )
    }
    if (showIntervalDialog) {
        TextInputDialog(
            title = "发包间隔（秒）",
            initial = advIntervalSec.toString(),
            numeric = true,
            onConfirm = { v -> v.toIntOrNull()?.let { onSetIntervalSec(it) } },
            onDismiss = { showIntervalDialog = false },
        )
    }


    Spacer(Modifier.height(14.dp))

    SectionTitle("开发者")
    ClassicCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "开发者调试选项",
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 14.sp,
                modifier = Modifier.weight(1f),
            )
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

    Spacer(Modifier.height(14.dp))
    var logOpen by remember { mutableStateOf(false) }

    OutlinedButton(onClick = { logOpen = !logOpen }, modifier = Modifier.fillMaxWidth()) {
        Text(if (logOpen) "日志 ▾" else "日志 ▸")
    }
    AnimatedVisibility(
        visible = logOpen,
        enter = expandVertically(tween(240)) + fadeIn(tween(180)),
        exit = shrinkVertically(tween(200)) + fadeOut(tween(140)),
        label = "logSection",
    ) {
        ClassicCard {
            if (logs.isEmpty()) {
                Text("暂无日志", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    logs.take(30).forEach { line ->
                        Text(
                            line,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }
    }

    Spacer(Modifier.height(24.dp))

}

@Composable
private fun SectionTitle(title: String) {
    Text(
        title,
        color = MaterialTheme.colorScheme.primary,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
    )
    Spacer(Modifier.height(6.dp))
}

@Composable
private fun ClassicCard(
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    val noMask = LocalNoMask.current
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (noMask) Color.Transparent else MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 0.dp,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            content = content,
        )
    }
}

private fun ColorScheme.withPrimary(color: Color): ColorScheme {
    val on = if (color.luminance() > 0.5f) Color(0xFF141414) else Color.White
    val container = color.copy(alpha = 0.16f).compositeOver(surface)
    val onContainer = if (container.luminance() > 0.5f) Color(0xFF141414) else Color.White
    return copy(
        primary = color,
        onPrimary = on,
        primaryContainer = container,
        onPrimaryContainer = onContainer,
        secondary = color,
        onSecondary = on,
        secondaryContainer = container,
        onSecondaryContainer = onContainer,
        tertiary = color,
        onTertiary = on,
        tertiaryContainer = container,
        onTertiaryContainer = onContainer,
    )
}

private fun supportColor(level: SupportLevel): Color = when (level) {
    SupportLevel.SUPPORTED -> Color(0xFF4CAF50)
    SupportLevel.THEORETICAL -> Color(0xFFFFB300)
    SupportLevel.UNSUPPORTED -> Color(0xFFE53935)
}


