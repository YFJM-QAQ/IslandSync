package com.yfjm.islandsync.core

import android.content.Context
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 双端歌词底层调度：
 *   - 本地已有 .lrc 直接回调
 *   - 没有则在后台线程聚合搜索 → 保存为本地歌词文件 → 回调
 *   - 同一首歌的并发请求合并；失败负缓存 10 分钟
 */
object LyricsService {

    private val executor = Executors.newFixedThreadPool(2)
    private val lock = ReentrantLock()
    private val inflight = HashMap<String, MutableList<(String?, String?) -> Unit>>()
    private val negativeUntil = ConcurrentHashMap<String, Long>()

    fun fetchAsync(
        context: Context,
        content: MediaContent?,
        callback: ((String?, String?) -> Unit)? = null,
    ) {
        if (content == null || content.title.isBlank()) {
            callback?.invoke(null, null)
            return
        }
        val app = context.applicationContext
        val cached = LyricStore.read(app, content)
        if (cached != null) {
            callback?.invoke(cached, "cache")
            return
        }
        val key = Lyrics.contentSongKey(content)
        val now = System.currentTimeMillis()
        val neg = negativeUntil[key]
        if (neg != null && now < neg) {
            callback?.invoke(null, null)
            return
        }
        var started = false
        lock.withLock {
            val list = inflight[key]
            if (list != null) {
                callback?.let { list.add(it) }
            } else {
                val newList = ArrayList<(String?, String?) -> Unit>()
                callback?.let { newList.add(it) }
                inflight[key] = newList
                started = true
            }
        }
        if (!started) return
        executor.execute {
            var text: String? = null
            var source: String? = null
            try {
                val got = LyricsProvider.resolve(content.title, content.artist, content.durationMs)
                if (got != null) {
                    val file = LyricStore.write(app, content, got.first)
                    if (file != null) {
                        text = LyricStore.read(app, content) ?: got.first
                        source = got.second
                        negativeUntil.remove(key)
                    }
                }
                if (text == null) {
                    negativeUntil[key] = System.currentTimeMillis() + 10 * 60 * 1000L
                }
            } catch (_: Throwable) {
                negativeUntil[key] = System.currentTimeMillis() + 10 * 60 * 1000L
            }
            val callbacks = lock.withLock { inflight.remove(key) ?: emptyList() }
            callbacks.forEach { cb ->
                runCatching { cb(text, source) }
            }
        }
    }

    /** 单独的 .lrc 文件路径（便于 UI 或调试查看） */
    fun localFile(context: Context, content: MediaContent?): String =
        LyricStore.file(context, content).absolutePath
}
