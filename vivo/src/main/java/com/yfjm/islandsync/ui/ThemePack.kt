package com.yfjm.islandsync.ui

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipInputStream

/** 一个主题包里的日/夜背景：填充色 + 可选图片 + 图片模糊。 */
data class ThemeBackgroundSpec(
    val fill: Int,
    val image: String? = null,
    val blur: Boolean = false,
)

/** 主题包：默认主题色 + 日/夜背景。 */
data class ThemePack(
    val id: String,
    val name: String,
    val themeColor: Int,
    val day: ThemeBackgroundSpec,
    val night: ThemeBackgroundSpec,
    /** 内置主题包的 assets 目录。 */
    val assetDir: String? = null,
    /** 导入主题包的文件目录。 */
    val dirPath: String? = null,
)

object ThemePackStore {

    const val DEFAULT_ID = "default"
    private const val DEFAULT_ASSET_DIR = "themes/default"
    private const val THEMES_DIR = "themes"
    private const val MAX_ENTRY_BYTES = 8L * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 32L * 1024 * 1024
    private const val MAX_ENTRIES = 32
    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")
    private const val FALLBACK_THEME_COLOR = 0xFF0A59F7.toInt()
    private const val FALLBACK_DAY = 0xFFFFFFFF.toInt()
    private const val FALLBACK_NIGHT = 0xFF242424.toInt()

    /** 内置默认主题包；读取失败时回退到硬编码默认值。 */
    fun default(context: Context): ThemePack {
        val fallback = ThemePack(
            id = DEFAULT_ID,
            name = "默认",
            themeColor = FALLBACK_THEME_COLOR,
            day = ThemeBackgroundSpec(FALLBACK_DAY),
            night = ThemeBackgroundSpec(FALLBACK_NIGHT),
            assetDir = DEFAULT_ASSET_DIR,
        )
        return runCatching {
            val text = context.assets.open("$DEFAULT_ASSET_DIR/theme.json")
                .bufferedReader().use { it.readText() }
            parseObject(JSONObject(text), DEFAULT_ID, DEFAULT_ASSET_DIR, null)
        }.getOrDefault(fallback)
    }

    /** 当前选中的主题包；找不到时回退到内置默认包。 */
    fun current(context: Context): ThemePack {
        val id = UiThemeStore.themePackId(context) ?: DEFAULT_ID
        return list(context).firstOrNull { it.id == id } ?: default(context)
    }

    /** 内置默认包 + 导入到 files/themes 的本地主题包。 */
    fun list(context: Context): List<ThemePack> {
        val result = mutableListOf(default(context))
        val root = File(context.filesDir, THEMES_DIR)
        root.listFiles()
            ?.filter { it.isDirectory && !it.name.startsWith(".") }
            ?.sortedBy { it.name }
            ?.forEach { dir -> parseDirectory(dir)?.let { result.add(it) } }
        return result
    }

    fun select(context: Context, id: String) {
        UiThemeStore.setThemePackId(context, id)
    }

    /** 导入一个 zip 主题包：根目录需有 theme.json，图片路径相对根目录。 */
    fun importZip(context: Context, uri: Uri): Result<ThemePack> = runCatching {
        val root = File(context.filesDir, THEMES_DIR).apply { mkdirs() }
        val tmp = File(root, ".import-${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IllegalArgumentException("无法读取文件")
            input.use { raw ->
                ZipInputStream(raw).use { zip ->
                    var total = 0L
                    var entries = 0
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        if (entry.isDirectory) continue
                        entries++
                        if (entries > MAX_ENTRIES) throw IllegalArgumentException("应用主题文件过多")
                        val name = entry.name.replace('\\', '/')
                        if (name.isBlank() || name.startsWith("/") ||
                            name.split('/').any { it == ".." } ||
                            name.contains("..")
                        ) {
                            throw IllegalArgumentException("应用主题包含非法路径")
                        }
                        if (name != "theme.json" && !isAllowedImage(name)) {
                            throw IllegalArgumentException("应用主题包含不支持的文件：$name")
                        }
                        val outFile = File(tmp, name)
                        val base = tmp.canonicalPath + File.separator
                        if (!outFile.canonicalPath.startsWith(base)) {
                            throw IllegalArgumentException("应用主题包含非法路径")
                        }
                        outFile.parentFile?.mkdirs()
                        var size = 0L
                        outFile.outputStream().use { out ->
                            val buffer = ByteArray(8192)
                            while (true) {
                                val n = zip.read(buffer)
                                if (n <= 0) break
                                size += n
                                total += n
                                if (size > MAX_ENTRY_BYTES || total > MAX_TOTAL_BYTES) {
                                    throw IllegalArgumentException("应用主题过大")
                                }
                                out.write(buffer, 0, n)
                            }
                        }
                    }
                }
            }
            if (!File(tmp, "theme.json").isFile) throw IllegalArgumentException("缺少 theme.json")
            val pack = parseDirectory(tmp, "pack-" + System.currentTimeMillis().toString(16))
                ?: throw IllegalArgumentException("theme.json 格式错误")
            if (pack.id == DEFAULT_ID) throw IllegalArgumentException("应用主题 id 不能是 default")
            val finalDir = File(root, pack.id)
            if (finalDir.exists()) finalDir.deleteRecursively()
            if (!tmp.renameTo(finalDir)) {
                tmp.copyRecursively(finalDir, overwrite = true)
                tmp.deleteRecursively()
            }
            pack.copy(dirPath = finalDir.absolutePath)
        } finally {
            if (tmp.exists()) tmp.deleteRecursively()
        }
    }

    private fun parseDirectory(dir: File, fallbackId: String = dir.name): ThemePack? {
        val file = File(dir, "theme.json")
        if (!file.isFile) return null
        return runCatching {
            parseObject(JSONObject(file.readText()), fallbackId, null, dir.absolutePath)
        }.getOrNull()
    }

    private fun parseObject(
        o: JSONObject,
        fallbackId: String,
        assetDir: String?,
        dirPath: String?,
    ): ThemePack {
        val id = sanitizeId(o.optString("id", fallbackId))
        return ThemePack(
            id = id,
            name = o.optString("name", "未命名主题"),
            themeColor = parseColor(o.optString("themeColor", "")) ?: FALLBACK_THEME_COLOR,
            day = parseBackground(o.optJSONObject("day"), FALLBACK_DAY),
            night = parseBackground(o.optJSONObject("night"), FALLBACK_NIGHT),
            assetDir = assetDir,
            dirPath = dirPath,
        )
    }

    private fun sanitizeId(raw: String): String {
        val s = raw.trim().replace(Regex("[^A-Za-z0-9._-]"), "_").trim('.').take(48)
        return s.ifBlank { "pack-" + System.currentTimeMillis().toString(16) }
    }

    private fun isAllowedImage(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS

    private fun parseBackground(o: JSONObject?, fallback: Int): ThemeBackgroundSpec {
        if (o == null) return ThemeBackgroundSpec(fallback)
        return ThemeBackgroundSpec(
            fill = parseColor(o.optString("fill", "")) ?: fallback,
            image = o.optString("image", "").takeIf { it.isNotBlank() },
            blur = o.optBoolean("blur", false),
        )
    }

    /** 主题包颜色格式为 RGBA：`#RRGGBBAA`（也接受 `#RRGGBB`）。 */
    fun parseColor(raw: String): Int? = runCatching {
        val s = raw.trim().removePrefix("#")
        when (s.length) {
            6 -> (0xFF000000.toInt() or s.toLong(16).toInt())
            8 -> {
                val rgba = s.toLong(16)
                val r = ((rgba shr 24) and 0xFF).toInt()
                val g = ((rgba shr 16) and 0xFF).toInt()
                val b = ((rgba shr 8) and 0xFF).toInt()
                val a = (rgba and 0xFF).toInt()
                (a shl 24) or (r shl 16) or (g shl 8) or b
            }
            else -> null
        }
    }.getOrNull()
}

/** 应用页面背景：先铺填充色，再铺可选图片；图片可按主题包设置模糊。 */
@Composable
fun ThemeBackground(pack: ThemePack) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val spec = if (dark) pack.night else pack.day
    val image = remember(pack.assetDir, pack.dirPath, spec.image, dark) {
        loadImage(context, pack, spec.image)
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(spec.fill)),
    ) {
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (spec.blur) Modifier.blur(16.dp) else Modifier),
            )
        }
    }
}

private fun loadImage(context: Context, pack: ThemePack, image: String?): ImageBitmap? {
    if (image.isNullOrBlank()) return null
    return runCatching {
        val stream = when {
            !pack.assetDir.isNullOrBlank() -> context.assets.open("${pack.assetDir}/$image")
            !pack.dirPath.isNullOrBlank() -> File(pack.dirPath, image).inputStream()
            else -> null
        } ?: return null
        stream.use { BitmapFactory.decodeStream(it)?.asImageBitmap() }
    }.getOrNull()
}
