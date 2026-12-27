package com.yfjm.islandsync.ui

import androidx.compose.runtime.compositionLocalOf

/** “关闭遮罩”开关：为 true 时设置卡片背景透明。 */
val LocalNoMask = compositionLocalOf { false }
val LocalNoMaskChange = compositionLocalOf<(Boolean) -> Unit> { {} }
