package com.yfjm.islandsync.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.yfjm.islandsync.sec.PairingManager
import com.yfjm.islandsync.sec.PairingPhase
import kotlinx.coroutines.delay

data class PairingDialogStyle(
    val surface: Color,
    val onSurface: Color,
    val onSurfaceVariant: Color,
    val primary: Color,
    val onPrimary: Color,
    /** 配对弹窗的遮罩颜色由主题显式控制，不使用平台默认 dim。 */
    val scrim: Color,
    /** Miuix 使用绿色状态点；Material 跟随主题色。本机和其它设备共用同一规则。 */
    val useGreenStatusDots: Boolean = false,
)

/** “连接”页：设备配对入口，配对只在打开弹出的搜索窗口期间进行。 */
@Composable
fun PairingEntryPage(
    style: PairingDialogStyle,
    myName: String,
    myModel: String,
    peers: List<PeerUi>,
) {
    var show by remember { mutableStateOf(false) }
    // 与同步/设置页一致：设置里打开“关闭遮罩”时，连接页卡片也变透明。
    val noMask = LocalNoMask.current
    val cardColor = if (noMask) Color.Transparent else style.surface
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
    ) {
        Spacer(Modifier.height(12.dp))
        Text("连接设备", color = style.onSurface, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(
            "同一 Wi-Fi 下，另一台设备也打开本页，点下面按钮开始搜索并核对验证码。",
            color = style.onSurfaceVariant,
            fontSize = 12.sp,
        )
        Spacer(Modifier.height(14.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(cardColor)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Text("搜索附近设备", color = style.onSurface, fontSize = 15.sp)
            Spacer(Modifier.height(4.dp))
            Text(
                "配对成功后，两台设备共享同一个加密房间，普通同步会自动开始。",
                color = style.onSurfaceVariant,
                fontSize = 11.sp,
            )
            Spacer(Modifier.height(12.dp))
            PairingButton("搜索设备 / 配对", style.onPrimary, style.primary) { show = true }
        }
        Spacer(Modifier.height(18.dp))
        Text("目前房间内设备", color = style.onSurface, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(cardColor)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            val statusColor = if (style.useGreenStatusDots) Color(0xFF4CAF50) else style.primary
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("●", color = statusColor, fontSize = 12.sp)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(myName, color = style.onSurface, fontSize = 15.sp)
                    Text("$myModel · 本机", color = style.onSurfaceVariant, fontSize = 11.sp)
                }
            }
            peers.forEach { peer ->
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (peer.online) "●" else "○",
                        color = if (peer.online) statusColor else style.onSurfaceVariant,
                        fontSize = 12.sp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(peer.name, color = style.onSurface, fontSize = 15.sp)
                        Text(
                            "${peer.model} · ${peer.ageText}",
                            color = style.onSurfaceVariant,
                            fontSize = 11.sp,
                        )
                    }
                }
            }
            if (peers.isEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "还没有其它设备加入房间",
                    color = style.onSurfaceVariant,
                    fontSize = 11.sp,
                )
            }
        }
    }
    if (show) {
        PairingDialog(style = style, onDismiss = { show = false })
    }
}

@Composable
fun PairingDialog(
    style: PairingDialogStyle,
    onDismiss: () -> Unit,
) {    val context = LocalContext.current
    val manager = remember { PairingManager(context) }
    DisposableEffect(Unit) {
        manager.start()
        onDispose { manager.stop() }
    }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(200)
            tick++
        }
    }
    val state = manager.state
    // tick 只用于强制读取状态，实际值来自 manager.state
    @Suppress("UNUSED_VARIABLE")
    val ignored = tick

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        // 关闭系统默认 dim，遮罩改由本组件按主题颜色绘制并控制透明度。
        val view = LocalView.current
        SideEffect {
            (view.parent as? DialogWindowProvider)?.window?.setDimAmount(0f)
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(style.scrim)
                .clickable(onClick = onDismiss),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier
                    .padding(horizontal = 24.dp)
                    .widthIn(max = 360.dp)
                    .fillMaxWidth()
                    .pointerInput(Unit) { detectTapGestures { } },
                shape = RoundedCornerShape(24.dp),
                color = style.surface,
                tonalElevation = 0.dp,
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
                ) {
                Text("配对设备", color = style.onSurface, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))

                when (state.phase) {
                    PairingPhase.SEARCHING, PairingPhase.ERROR -> {
                        Text(
                            "同一 Wi-Fi 下，另一台设备也打开本界面",
                            color = style.onSurfaceVariant,
                            fontSize = 11.sp,
                        )
                        if (state.hasRoom) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "本机已在房间中，只能配对尚未加入房间的设备",
                                color = style.onSurfaceVariant,
                                fontSize = 11.sp,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        if (state.peers.isEmpty()) {
                            Text("正在搜索同网段设备…", color = style.onSurfaceVariant, fontSize = 13.sp)
                        } else {
                            state.peers.forEach { peer ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .padding(vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(peer.name, color = style.onSurface, fontSize = 15.sp)
                                        Text(
                                            peer.model + if (peer.hasRoom) " · 已在房间中" else "",
                                            color = style.onSurfaceVariant,
                                            fontSize = 11.sp,
                                        )
                                    }
                                    Text(
                                        "配对",
                                        color = style.primary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(50))
                                            .clickable { manager.selectPeer(peer.model) }
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                    )
                                }
                            }
                        }
                        state.message?.let {
                            Spacer(Modifier.height(6.dp))
                            Text(it, color = style.onSurfaceVariant, fontSize = 12.sp)
                        }
                        Spacer(Modifier.height(10.dp))
                        PairingButton("关闭", style.onSurface, style.surface.copy(alpha = 0.08f), onDismiss)
                    }

                    PairingPhase.WAITING -> {
                        Text("等待 ${state.peerName ?: "对方设备"} 响应…", color = style.onSurfaceVariant, fontSize = 13.sp)
                        state.message?.let {
                            Spacer(Modifier.height(6.dp))
                            Text(it, color = style.onSurfaceVariant, fontSize = 12.sp)
                        }
                        Spacer(Modifier.height(10.dp))
                        PairingButton("取消", style.onSurface, style.surface.copy(alpha = 0.08f)) { manager.cancel() }
                    }

                    PairingPhase.CODE, PairingPhase.CONFIRMING -> {
                        Text("正在与 ${state.peerName ?: "对方设备"} 配对", color = style.onSurfaceVariant, fontSize = 12.sp)
                        Spacer(Modifier.height(10.dp))
                        Text("验证码", color = style.onSurfaceVariant, fontSize = 11.sp)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            state.code ?: "------",
                            color = style.primary,
                            fontSize = 36.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 6.sp,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "请确认对方设备显示相同验证码后再确认",
                            color = style.onSurfaceVariant,
                            fontSize = 11.sp,
                        )
                        state.message?.let {
                            Spacer(Modifier.height(6.dp))
                            Text(it, color = style.onSurfaceVariant, fontSize = 12.sp)
                        }
                        Spacer(Modifier.height(10.dp))
                        if (state.phase == PairingPhase.CODE) {
                            PairingButton("确认配对", style.onPrimary, style.primary) { manager.confirm() }
                            Spacer(Modifier.height(8.dp))
                        }
                        PairingButton("取消", style.onSurface, style.surface.copy(alpha = 0.08f)) { manager.cancel() }
                    }

                    PairingPhase.SUCCESS -> {
                        Text("配对成功", color = style.primary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "两台设备已加入同一个加密房间，返回后即可同步媒体。",
                            color = style.onSurfaceVariant,
                            fontSize = 12.sp,
                        )
                        Spacer(Modifier.height(12.dp))
                        PairingButton("完成", style.onPrimary, style.primary, onDismiss)
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun PairingButton(
    text: String,
    contentColor: Color,
    background: Color,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(RoundedCornerShape(50))
            .background(background)
            .clickable(onClick = onClick),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = contentColor, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}
