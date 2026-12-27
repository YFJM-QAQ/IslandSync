package com.yfjm.islandsync.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 高级选项里改数值用的输入框对话框。
 *
 * hyperOs = true 时用澎湃（HyperOS）风格：
 *   白底大圆角弹窗 + 浅灰填充的无边框圆角输入框 + 右下角文字按钮（取消/确定）。
 * hyperOs = false 时保留 Material 风格（OutlinedTextField）。
 */
@Composable
fun TextInputDialog(
    title: String,
    initial: String,
    numeric: Boolean = false,
    hyperOs: Boolean = false,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    Dialog(onDismissRequest = onDismiss) {
        if (hyperOs) {
            val colors = MiuixTheme.colorScheme
            Surface(shape = RoundedCornerShape(24.dp), color = colors.surface) {
                Column(Modifier.padding(horizontal = 24.dp, vertical = 22.dp)) {
                    Text(
                        title,
                        color = colors.onSurface,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(16.dp))
                    BasicTextField(
                        value = text,
                        onValueChange = { v ->
                            if (!numeric || v.all { it.isDigit() }) text = v
                        },
                        singleLine = true,
                        textStyle = TextStyle(color = colors.onSurface, fontSize = 16.sp),
                        cursorBrush = SolidColor(colors.primary),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                        decorationBox = { inner ->
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(colors.surfaceContainer)
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                            ) {
                                inner()
                            }
                        },
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        HyperOsDialogAction("取消", primary = false, onClick = onDismiss)
                        Spacer(Modifier.width(6.dp))
                        HyperOsDialogAction(
                            "确定",
                            primary = true,
                            onClick = {
                                onConfirm(text)
                                onDismiss()
                            },
                        )
                    }
                }
            }
        } else {
            val colors = MaterialTheme.colorScheme
            Surface(shape = RoundedCornerShape(20.dp), color = colors.surface) {
                Column(Modifier.padding(20.dp)) {
                    Text(title, color = colors.onSurface, fontSize = 16.sp)
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = text,
                        onValueChange = { v ->
                            if (!numeric || v.all { it.isDigit() }) text = v
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(onClick = onDismiss) { Text("取消") }
                        TextButton(onClick = {
                            onConfirm(text)
                            onDismiss()
                        }) { Text("确定") }
                    }
                }
            }
        }
    }
}

/** 澎湃风格弹窗的文字按钮：大点击区、圆角、主操作蓝色 */
@Composable
private fun HyperOsDialogAction(
    text: String,
    primary: Boolean,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = if (primary) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceSecondary,
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}
