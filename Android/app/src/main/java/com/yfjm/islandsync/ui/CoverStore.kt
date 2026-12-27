package com.yfjm.islandsync.ui

import android.content.Context
import com.yfjm.islandsync.core.MediaContent
import java.io.File

/**
 * 封面缓存。
 *
 * 关键点：文件名的桶里带**歌名哈希** —— 播放器换歌时 eid 不变（同一个播放会话），
 * 如果只按 eid 存，就会一直用旧封面、也不会去重新索要。
 */
object CoverStore {

    private fun blobDir(context: Context): File = File(context.cacheDir, "blobs").apply { mkdirs() }

    fun file(context: Context, model: String, eid: String, content: String): File {
        val title = MediaContent.decode(content)?.title ?: content
        val hash = title.hashCode().toUInt().toString(16)
        return File(blobDir(context), "${model}_${eid}_$hash-cover")
    }

    /** 新封面落地时，把同一 island 的旧封面都清掉 */
    fun clearOld(context: Context, model: String, eid: String, keep: File) {
        runCatching {
            blobDir(context).listFiles()
                ?.filter { it.name.startsWith("${model}_${eid}_") && it.name != keep.name }
                ?.forEach { it.delete() }
        }
    }
}
