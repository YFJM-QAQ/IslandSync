package com.yfjm.islandsync.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet
import java.util.zip.ZipInputStream

/** 胶囊主题：图片为主，颜色只在缺图时兜底；text 始终用于实时文字。 */
data class CapsuleTheme(
    val id: String,
    val name: String,
    val backgroundFill: Int,
    val backgroundImage: String?,
    val border: Int,
    val text: Int,
    val prev: String?,
    val play: String?,
    val pause: String?,
    val next: String?,
    val dirPath: String? = null,
)

object CapsuleThemeStore {

    const val DEFAULT_ID = "default"
    private const val DIR = "capsule-themes"
    private const val PREFS = "islandsync_capsule"
    private const val KEY = "capsule_theme"
    private const val MAX_ENTRY_BYTES = 8L * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 32L * 1024 * 1024
    private const val MAX_ENTRIES = 32

    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    fun defaultTheme(): CapsuleTheme = CapsuleTheme(
        id = DEFAULT_ID,
        name = "默认",
        backgroundFill = 0xCC141414.toInt(),
        backgroundImage = null,
        border = 0xFF3D94FF.toInt(),
        text = 0xFFFFFFFF.toInt(),
        prev = null,
        play = null,
        pause = null,
        next = null,
    )

    fun current(context: Context): CapsuleTheme {
        val id = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, DEFAULT_ID) ?: DEFAULT_ID
        return list(context).firstOrNull { it.id == id } ?: defaultTheme()
    }

    fun list(context: Context): List<CapsuleTheme> {
        val result = mutableListOf(defaultTheme())
        val root = File(context.filesDir, DIR)
        root.listFiles()
            ?.filter { it.isDirectory && !it.name.startsWith(".") }
            ?.sortedBy { it.name }
            ?.forEach { dir ->
                runCatching {
                    val theme = parseObject(JSONObject(File(dir, "capsule.json").readText()), dir.name, dir.absolutePath)
                    validate(theme)
                    theme
                }.getOrNull()?.let { result.add(it) }
            }
        return result
    }

    fun select(context: Context, id: String) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, id).apply()
        notifyListeners()
    }

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners() {
        listeners.toList().forEach { runCatching { it() } }
    }

    /** 导入胶囊主题 zip：capsule.json + JPG；校验尺寸和 JPG 格式。 */
    fun importZip(context: Context, uri: Uri): Result<CapsuleTheme> = runCatching {
        val root = File(context.filesDir, DIR).apply { mkdirs() }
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
                        if (entries > MAX_ENTRIES) throw IllegalArgumentException("胶囊主题文件过多")
                        val name = entry.name.replace('\\', '/')
                        if (name.isBlank() || name.startsWith("/") ||
                            name.split('/').any { it == ".." } || name.contains("..")
                        ) {
                            throw IllegalArgumentException("胶囊主题包含非法路径")
                        }
                        if (name != "capsule.json" && !isJpg(name)) {
                            throw IllegalArgumentException("仅支持 JPG 图片：$name")
                        }
                        val outFile = File(tmp, name)
                        val base = tmp.canonicalPath + File.separator
                        if (!outFile.canonicalPath.startsWith(base)) {
                            throw IllegalArgumentException("胶囊主题包含非法路径")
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
                                    throw IllegalArgumentException("胶囊主题过大")
                                }
                                out.write(buffer, 0, n)
                            }
                        }
                    }
                }
            }
            if (!File(tmp, "capsule.json").isFile) throw IllegalArgumentException("缺少 capsule.json")
            val theme = parseObject(
                JSONObject(File(tmp, "capsule.json").readText()),
                "capsule-" + System.currentTimeMillis().toString(16),
                tmp.absolutePath,
            )
            if (theme.id == DEFAULT_ID) throw IllegalArgumentException("胶囊主题 id 不能是 default")
            validate(theme)
            val finalDir = File(root, theme.id)
            if (finalDir.exists()) finalDir.deleteRecursively()
            if (!tmp.renameTo(finalDir)) {
                tmp.copyRecursively(finalDir, overwrite = true)
                tmp.deleteRecursively()
            }
            theme.copy(dirPath = finalDir.absolutePath)
        } finally {
            if (tmp.exists()) tmp.deleteRecursively()
        }
    }

    private fun parseObject(o: JSONObject, fallbackId: String, dirPath: String): CapsuleTheme {
        val background = o.optJSONObject("background")
        val buttons = o.optJSONObject("buttons")
        return CapsuleTheme(
            id = sanitizeId(o.optString("id", fallbackId)),
            name = o.optString("name", "未命名胶囊主题"),
            backgroundFill = parseColor(background?.optString("fill", "") ?: "") ?: 0xCC141414.toInt(),
            backgroundImage = background?.optString("image", "")?.takeIf { it.isNotBlank() },
            border = parseColor(o.optString("border", "")) ?: 0xFF3D94FF.toInt(),
            text = parseColor(o.optString("text", "")) ?: 0xFFFFFFFF.toInt(),
            prev = buttons?.optString("prev", "")?.takeIf { it.isNotBlank() },
            play = buttons?.optString("play", "")?.takeIf { it.isNotBlank() },
            pause = buttons?.optString("pause", "")?.takeIf { it.isNotBlank() },
            next = buttons?.optString("next", "")?.takeIf { it.isNotBlank() },
            dirPath = dirPath,
        )
    }

    private fun validate(theme: CapsuleTheme) {
        val dir = File(theme.dirPath ?: throw IllegalArgumentException("胶囊主题目录不存在"))
        theme.backgroundImage?.let {
            validateImage(imageFile(dir, it), 1420, 656, "胶囊背景图尺寸应为 1420×656")
        }
        listOf(
            theme.prev to "上一首",
            theme.play to "播放",
            theme.pause to "暂停",
            theme.next to "下一首",
        ).forEach { (path, label) ->
            path?.let {
                validateImage(imageFile(dir, it), 144, 144, "胶囊${label}按钮图尺寸应为 144×144")
            }
        }
    }

    private fun imageFile(dir: File, path: String): File {
        val normalized = path.replace('\\', '/')
        if (normalized.isBlank() || normalized.startsWith("/") ||
            normalized.split('/').any { it == ".." } || normalized.contains("..")
        ) {
            throw IllegalArgumentException("胶囊主题包含非法路径")
        }
        val file = File(dir, normalized)
        val base = dir.canonicalPath + File.separator
        if (!file.canonicalPath.startsWith(base)) throw IllegalArgumentException("胶囊主题包含非法路径")
        return file
    }

    private fun validateImage(file: File, width: Int, height: Int, message: String) {
        if (!file.isFile) throw IllegalArgumentException("胶囊主题图片不存在：${file.name}")
        if (!isJpg(file.name)) throw IllegalArgumentException("仅支持 JPG 图片：${file.name}")
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, options)
        if (options.outWidth != width || options.outHeight != height) throw IllegalArgumentException(message)
    }

    private fun isJpg(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in setOf("jpg", "jpeg")

    private fun sanitizeId(raw: String): String {
        val s = raw.trim().replace(Regex("[^A-Za-z0-9._-]"), "_").trim('.').take(48)
        return s.ifBlank { "capsule-" + System.currentTimeMillis().toString(16) }
    }

    private fun parseColor(raw: String): Int? = ThemePackStore.parseColor(raw)

    fun loadBitmap(context: Context, theme: CapsuleTheme, image: String?): Bitmap? {
        if (image.isNullOrBlank() || theme.dirPath.isNullOrBlank()) return null
        val file = File(theme.dirPath, image)
        if (!file.isFile) return null
        return runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
    }
}
