package com.yfjm.islandsync.vivo

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.yfjm.islandsync.ui.AppUiTheme
import com.yfjm.islandsync.ui.ColorPickerDialog
import com.yfjm.islandsync.ui.LocalNoMask
import com.yfjm.islandsync.ui.LocalNoMaskChange
import com.yfjm.islandsync.ui.MaterialOptionDropdown
import com.yfjm.islandsync.ui.OptionDropdown
import com.yfjm.islandsync.ui.ThemeBackground
import com.yfjm.islandsync.ui.ThemePack
import com.yfjm.islandsync.ui.ThemePackStore
import com.yfjm.islandsync.ui.UiThemeStore
import com.yfjm.islandsync.ui.rememberThemePackImporter
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Button as MiuixButton
import top.yukonga.miuix.kmp.basic.Card as MiuixCardView
import top.yukonga.miuix.kmp.basic.CardDefaults as MiuixCardDefaults
import top.yukonga.miuix.kmp.basic.SmallTitle as MiuixSmallTitle
import top.yukonga.miuix.kmp.basic.Switch as MiuixSwitch
import top.yukonga.miuix.kmp.basic.Text as MiuixText
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

/**
 * 小包唯一界面：vivo 通信组件单页 + 与主包一致的主题系统。
 *
 * 主题配置保存在小包自己的 SharedPreferences / filesDir 里（独立保存），
 * 与主包互不影响。主题项保留 UI风格、应用主题、主题颜色(Material)、关闭遮罩；
 * 不包含胶囊主题。
 */
class VivoCompanionActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !night
            isAppearanceLightNavigationBars = !night
        }
        setContent { VivoCompanionRoot() }
    }
}

/** 小包所有 Miuix/Material 控件统一关闭点击涟漪，不改变点击与开关行为。 */
private object NoIndication : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = NoIndicationNode()
    override fun hashCode(): Int = 0
    override fun equals(other: Any?): Boolean = other === this

    private class NoIndicationNode : Modifier.Node(), DrawModifierNode {
        override fun ContentDrawScope.draw() {
            drawContent()
        }
    }
}

private data class CompanionStatus(
    val mainInstalled: Boolean,
    val mainSignatureMatches: Boolean,
    val mainVersion: String?,
    val notifications: Boolean,
    val promoted: Boolean,
) {
    val mainReady: Boolean get() = mainInstalled && mainSignatureMatches
    val mainText: String get() = when {
        !mainInstalled -> "未安装"
        !mainSignatureMatches -> "签名不一致"
        else -> "正常" + (mainVersion?.let { " · v$it" } ?: "")
    }
}

@Composable
private fun rememberCompanionStatus(): CompanionStatus {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            tick++
        }
    }
    return remember(tick) {
        val nm = context.getSystemService(NotificationManager::class.java)
        val mainInfo = runCatching {
            context.packageManager.getPackageInfo("com.yfjm.islandsync", 0)
        }.getOrNull()
        val mainInstalled = mainInfo != null
        val mainSignatureMatches = mainInstalled && runCatching {
            context.packageManager.checkSignatures(context.packageName, "com.yfjm.islandsync") ==
                android.content.pm.PackageManager.SIGNATURE_MATCH
        }.getOrDefault(false)
        CompanionStatus(
            mainInstalled = mainInstalled,
            mainSignatureMatches = mainSignatureMatches,
            mainVersion = mainInfo?.versionName,
            notifications = nm?.areNotificationsEnabled() == true,
            promoted = Build.VERSION.SDK_INT >= 36 && nm?.canPostPromotedNotifications() == true,
        )
    }
}

private fun openAppDetails(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
        )
    }
}

private fun openNotificationSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra("android.provider.extra.APP_PACKAGE", context.packageName)
        )
    }
}

@Composable
private fun VivoCompanionRoot() {
    val context = LocalContext.current
    var theme by remember { mutableStateOf(UiThemeStore.get(context)) }
    var themePack by remember { mutableStateOf(ThemePackStore.current(context)) }
    var noMask by remember { mutableStateOf(UiThemeStore.disableMasks(context)) }

    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(
            LocalIndication provides NoIndication,
            LocalNoMask provides noMask,
            LocalNoMaskChange provides { enabled ->
                UiThemeStore.setDisableMasks(context, enabled)
                noMask = enabled
            },
        ) {
            ThemeBackground(themePack)
            Crossfade(
                targetState = theme,
                animationSpec = tween(durationMillis = 220),
                label = "vivoThemeSwitch",
            ) { current ->
                if (current == AppUiTheme.CLASSIC) {
                    ClassicCompanionScreen(
                        theme = theme,
                        themePack = themePack,
                        onThemeChange = {
                            UiThemeStore.set(context, it)
                            theme = it
                        },
                        onThemePackChange = {
                            ThemePackStore.select(context, it.id)
                            themePack = it
                        },
                    )
                } else {
                    MiuixCompanionScreen(
                        theme = theme,
                        themePack = themePack,
                        onThemeChange = {
                            UiThemeStore.set(context, it)
                            theme = it
                        },
                        onThemePackChange = {
                            ThemePackStore.select(context, it.id)
                            themePack = it
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun MiuixCompanionScreen(
    theme: AppUiTheme,
    themePack: ThemePack,
    onThemeChange: (AppUiTheme) -> Unit,
    onThemePackChange: (ThemePack) -> Unit,
) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val seed = Color(themePack.themeColor)
    val onSeed = if (seed.luminance() > 0.5f) Color(0xFF141414) else Color.White
    val controller = remember(dark, themePack.themeColor) {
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
    val status = rememberCompanionStatus()
    var themePacks by remember { mutableStateOf(ThemePackStore.list(context)) }
    val importTheme = rememberThemePackImporter { pack ->
        themePacks = ThemePackStore.list(context)
        onThemePackChange(pack)
    }
    var showThemePicker by remember { mutableStateOf(false) }
    var showThemePackPicker by remember { mutableStateOf(false) }
    val themeOptions = AppUiTheme.values().map { it.label }
    val selectedPackIndex = themePacks.indexOfFirst { it.id == themePack.id }.coerceAtLeast(0)
    val noMask = LocalNoMask.current
    val noMaskChange = LocalNoMaskChange.current

    MiuixTheme(controller = controller) {
        val colors = MiuixTheme.colorScheme
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            Spacer(Modifier.height(12.dp))
            MiuixSmallTitle("vivo 通信组件")
            MiuixCard {
                MiuixText("岛际通 vivo 通信组件", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                MiuixText(
                    "只负责 vivo 原子岛通知与通信。同步、配对、媒体采集和主界面全部由岛际通主应用完成。",
                    fontSize = 12.sp,
                    color = colors.onSurfaceSecondary,
                )
            }

            Spacer(Modifier.height(16.dp))
            MiuixSmallTitle("通信状态")
            MiuixCard {
                StatusLineMiuix("主包检测", status.mainReady, status.mainText)
                Spacer(Modifier.height(6.dp))
                StatusLineMiuix("通知权限", status.notifications)
                Spacer(Modifier.height(6.dp))
                StatusLineMiuix("原子岛 / 通知提升权限", status.promoted)
                Spacer(Modifier.height(10.dp))
                MiuixButton(onClick = { openAppDetails(context) }, modifier = Modifier.fillMaxWidth()) {
                    MiuixText("打开应用权限设置（全部打开）")
                }
                Spacer(Modifier.height(8.dp))
                MiuixButton(onClick = { openNotificationSettings(context) }, modifier = Modifier.fillMaxWidth()) {
                    MiuixText("打开通知设置")
                }
            }

            Spacer(Modifier.height(16.dp))
            MiuixSmallTitle("主题")
            MiuixCard {
                DropdownRowMiuix(
                    label = "UI风格",
                    value = themeOptions.getOrElse(theme.ordinal) { "" },
                    onClick = { showThemePicker = true },
                )
                OptionDropdown(
                    expanded = showThemePicker,
                    onDismiss = { showThemePicker = false },
                    options = themeOptions,
                    selected = theme.ordinal,
                    onSelect = { index ->
                        AppUiTheme.values().getOrNull(index)?.let(onThemeChange)
                    },
                )
                Spacer(Modifier.height(10.dp))
                DropdownRowMiuix(
                    label = "应用主题",
                    value = themePack.name,
                    onClick = { showThemePackPicker = true },
                )
                OptionDropdown(
                    expanded = showThemePackPicker,
                    onDismiss = { showThemePackPicker = false },
                    options = themePacks.map { it.name } + "导入应用主题",
                    selected = selectedPackIndex,
                    onSelect = { index ->
                        if (index == themePacks.size) {
                            importTheme()
                        } else {
                            themePacks.getOrNull(index)?.let(onThemePackChange)
                        }
                    },
                )
                Spacer(Modifier.height(8.dp))
                NoMaskRowMiuix(
                    noMask = noMask,
                    onNoMaskChange = noMaskChange,
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ClassicCompanionScreen(
    theme: AppUiTheme,
    themePack: ThemePack,
    onThemeChange: (AppUiTheme) -> Unit,
    onThemePackChange: (ThemePack) -> Unit,
) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val baseScheme = if (Build.VERSION.SDK_INT >= 31) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        if (dark) darkColorScheme() else lightColorScheme()
    }
    var customColor by remember { mutableStateOf(UiThemeStore.materialColor(context)) }
    val effectiveColor = customColor ?: themePack.themeColor
    val scheme = baseScheme.withPrimary(Color(effectiveColor))
    val status = rememberCompanionStatus()
    var themePacks by remember { mutableStateOf(ThemePackStore.list(context)) }
    val importTheme = rememberThemePackImporter { pack ->
        themePacks = ThemePackStore.list(context)
        onThemePackChange(pack)
    }
    var showThemePicker by remember { mutableStateOf(false) }
    var showThemePackPicker by remember { mutableStateOf(false) }
    var showColorPicker by remember { mutableStateOf(false) }
    val themeOptions = AppUiTheme.values().map { it.label }
    val selectedPackIndex = themePacks.indexOfFirst { it.id == themePack.id }.coerceAtLeast(0)
    val swatchColor = customColor?.let { Color(it) } ?: MaterialTheme.colorScheme.primary
    val noMask = LocalNoMask.current
    val noMaskChange = LocalNoMaskChange.current

    MaterialTheme(colorScheme = scheme) {
        Surface(modifier = Modifier.fillMaxSize(), color = Color.Transparent) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
            ) {
                Spacer(Modifier.height(12.dp))
                SectionTitle("vivo 通信组件")
                ClassicCard {
                    Text(
                        "岛际通 vivo 通信组件",
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "只负责 vivo 原子岛通知与通信。同步、配对、媒体采集和主界面全部由岛际通主应用完成。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                    )
                }

                Spacer(Modifier.height(16.dp))
                SectionTitle("通信状态")
                ClassicCard {
                    StatusLineClassic("主包检测", status.mainReady, status.mainText)
                    Spacer(Modifier.height(6.dp))
                    StatusLineClassic("通知权限", status.notifications)
                    Spacer(Modifier.height(6.dp))
                    StatusLineClassic("原子岛 / 通知提升权限", status.promoted)
                    Spacer(Modifier.height(10.dp))
                    Button(onClick = { openAppDetails(context) }, modifier = Modifier.fillMaxWidth()) {
                        Text("打开应用权限设置（全部打开）")
                    }
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = { openNotificationSettings(context) }, modifier = Modifier.fillMaxWidth()) {
                        Text("打开通知设置")
                    }
                }

                Spacer(Modifier.height(16.dp))
                SectionTitle("主题")
                ClassicCard {
                    DropdownRowClassic(
                        label = "UI风格",
                        value = themeOptions.getOrElse(theme.ordinal) { "" },
                        onClick = { showThemePicker = true },
                    )
                    MaterialOptionDropdown(
                        expanded = showThemePicker,
                        onDismiss = { showThemePicker = false },
                        options = themeOptions,
                        selected = theme.ordinal,
                        onSelect = { index ->
                            AppUiTheme.values().getOrNull(index)?.let(onThemeChange)
                        },
                    )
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
                    DropdownRowClassic(
                        label = "应用主题",
                        value = themePack.name,
                        onClick = { showThemePackPicker = true },
                    )
                    MaterialOptionDropdown(
                        expanded = showThemePackPicker,
                        onDismiss = { showThemePackPicker = false },
                        options = themePacks.map { it.name } + "导入应用主题",
                        selected = selectedPackIndex,
                        onSelect = { index ->
                            if (index == themePacks.size) {
                                importTheme()
                            } else {
                                themePacks.getOrNull(index)?.let(onThemePackChange)
                            }
                        },
                    )
                    Spacer(Modifier.height(10.dp))
                    NoMaskRowClassic(
                        noMask = noMask,
                        onNoMaskChange = noMaskChange,
                    )
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    if (showColorPicker) {
        ColorPickerDialog(
            initialColor = swatchColor,
            onDismiss = { showColorPicker = false },
            onConfirm = { color ->
                val argb = color.toArgb()
                UiThemeStore.setMaterialColor(context, argb)
                customColor = argb
                showColorPicker = false
            },
            onReset = {
                UiThemeStore.setMaterialColor(context, null)
                customColor = null
                showColorPicker = false
            },
        )
    }
}

@Composable
private fun StatusLineMiuix(label: String, ok: Boolean, value: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        MiuixText(
            if (ok) "●" else "○",
            fontSize = 12.sp,
            color = if (ok) Color(0xFF4CAF50) else MiuixTheme.colorScheme.disabledOnSurface,
        )
        Spacer(Modifier.width(8.dp))
        MiuixText(label, fontSize = 14.sp, modifier = Modifier.weight(1f))
        if (value != null) {
            MiuixText(value, fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceSecondary)
        }
    }
}

@Composable
private fun StatusLineClassic(label: String, ok: Boolean, value: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (ok) "●" else "○",
            color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
            fontSize = 12.sp,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            label,
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 14.sp,
            modifier = Modifier.weight(1f),
        )
        if (value != null) {
            Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        }
    }
}

@Composable
private fun DropdownRowMiuix(label: String, value: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(56.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClick() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MiuixText(label, fontSize = 14.sp, modifier = Modifier.weight(1f))
        MiuixText(
            value,
            fontSize = 13.sp,
            color = MiuixTheme.colorScheme.onSurfaceSecondary,
        )
        Spacer(Modifier.width(6.dp))
        MiuixText("›", fontSize = 16.sp, color = MiuixTheme.colorScheme.onSurfaceVariantActions)
    }
}

@Composable
private fun DropdownRowClassic(label: String, value: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(56.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClick() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 14.sp,
            modifier = Modifier.weight(1f),
        )
        Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        Spacer(Modifier.width(6.dp))
        Text("›", color = MaterialTheme.colorScheme.outline, fontSize = 16.sp)
    }
}

@Composable
private fun NoMaskRowMiuix(noMask: Boolean, onNoMaskChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            MiuixText("关闭遮罩", fontSize = 14.sp)
            MiuixText(
                "关闭设置卡片的背景",
                fontSize = 11.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        MiuixSwitch(checked = noMask, onCheckedChange = onNoMaskChange)
    }
}

@Composable
private fun NoMaskRowClassic(noMask: Boolean, onNoMaskChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("关闭遮罩", color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp)
            Text(
                "关闭设置卡片的背景",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
            )
        }
        Switch(checked = noMask, onCheckedChange = onNoMaskChange)
    }
}

@Composable
private fun MiuixCard(content: @Composable ColumnScope.() -> Unit) {
    val noMask = LocalNoMask.current
    MiuixCardView(
        colors = MiuixCardDefaults.defaultColors(
            color = if (noMask) Color.Transparent else MiuixTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), content = content)
    }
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
private fun ClassicCard(content: @Composable ColumnScope.() -> Unit) {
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
