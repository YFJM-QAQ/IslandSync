package com.yfjm.islandsync.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 返回一个“选择 zip 并导入胶囊主题”的动作，导入成功后回调。 */
@Composable
fun rememberCapsuleThemeImporter(onImported: (CapsuleTheme) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) { CapsuleThemeStore.importZip(context, uri) }
            result.onSuccess { theme ->
                Toast.makeText(context, "已导入：${theme.name}", Toast.LENGTH_SHORT).show()
                onImported(theme)
            }.onFailure {
                Toast.makeText(context, "导入失败：${it.message ?: "格式错误"}", Toast.LENGTH_LONG).show()
            }
        }
    }
    return {
        launcher.launch(
            arrayOf(
                "application/zip",
                "application/x-zip-compressed",
                "application/octet-stream",
            ),
        )
    }
}
