package com.yfjm.islandsync.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 弹窗右对齐：右边缘贴住触发行的右边缘，弹在行下面 */
private object RightAlignedProvider : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val x = (anchorBounds.right - popupContentSize.width)
            .coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
        val y = (anchorBounds.bottom + 4)
            .coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0))
        return IntOffset(x, y)
    }
}

/**
 * 澎湃（HyperOS）设置风格的单选下拉列表：
 * 白底、大圆角、弹窗右对齐；选项文字左对齐，选中项变蓝 + 右侧 ✓。
 */
@Composable
fun OptionDropdown(
    expanded: Boolean,
    onDismiss: () -> Unit,
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    if (!expanded) return

    val colors = MiuixTheme.colorScheme
    Popup(
        popupPositionProvider = RightAlignedProvider,
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        Surface(
            modifier = Modifier.width(240.dp),
            shape = RoundedCornerShape(18.dp),
            color = colors.surface,
            shadowElevation = 8.dp,
        ) {
            Column(Modifier.padding(vertical = 4.dp)) {
                options.forEachIndexed { i, opt ->
                    val active = i == selected
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) {
                                onSelect(i)
                                onDismiss()
                            }
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            opt,
                            color = if (active) colors.primary else colors.onSurface,
                            fontSize = 15.sp,
                            modifier = Modifier.weight(1f),
                        )
                        if (active) {
                            Text("✓", color = colors.primary, fontSize = 15.sp)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Material 皮肤用的下拉列表：
 * Material3 的 DropdownMenuItem + 右侧 RadioButton，颜色跟着 MaterialTheme 走；
 * 弹窗同样**右对齐**（右边缘贴住触发行右边缘）。
 */
@Composable
fun MaterialOptionDropdown(
    expanded: Boolean,
    onDismiss: () -> Unit,
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    if (!expanded) return

    Popup(
        popupPositionProvider = RightAlignedProvider,
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainer,
            tonalElevation = 3.dp,
            shadowElevation = 8.dp,
        ) {
            Column {
                options.forEachIndexed { i, opt ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) {
                                onSelect(i)
                                onDismiss()
                            }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            opt,
                            fontSize = 15.sp,
                            color = if (i == selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            modifier = Modifier.weight(1f),
                        )
                        RadioButton(selected = i == selected, onClick = null)
                    }
                }
            }
        }
    }
}
