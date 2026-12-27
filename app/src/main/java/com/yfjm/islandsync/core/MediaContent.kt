package com.yfjm.islandsync.core

import org.json.JSONObject

/**
 * 媒体岛的 content 结构。
 *
 * 关键设计（这是「岛实例」的第一块地基）：
 * 协议里 content 只是一个 String —— 传什么由「岛类型」自己决定。
 * 所以 media 岛把 content 当作一段 JSON 自己解释，协议层毫不知情。
 * 以后加 call 岛、notification 岛，各自定义自己的 content，协议一个字都不用改。
 *
 * 兼容两种写法：
 *  - JSON：{"title":"歌名","artist":"歌手","progress":45,"playing":true}
 *  - 纯文本："歌名 - 歌手"（方便手工测试）
 */
data class MediaContent(
    val title: String,
    val artist: String,
    val progress: Int = 0,
    val playing: Boolean = true,
    /** 当前播放位置（毫秒） */
    val positionMs: Long = 0L,
    /** 总时长（毫秒） */
    val durationMs: Long = 0L,
) {
    fun encode(): String = JSONObject().apply {
        put("title", title)
        put("artist", artist)
        put("progress", progress)
        put("playing", playing)
        put("pos", positionMs)
        put("dur", durationMs)
    }.toString()

    companion object {
        fun decode(raw: String): MediaContent? {
            val text = raw.trim()
            if (text.isEmpty()) return null

            // 纯文本兜底："歌名 - 歌手"
            if (!text.startsWith("{")) {
                val parts = text.split(" - ", limit = 2)
                return MediaContent(
                    title = parts.getOrElse(0) { text },
                    artist = parts.getOrElse(1) { "" },
                )
            }

            return runCatching {
                val o = JSONObject(text)
                MediaContent(
                    title = o.optString("title", "未知曲目"),
                    artist = o.optString("artist", ""),
                    progress = o.optInt("progress", 0).coerceIn(0, 100),
                    playing = o.optBoolean("playing", true),
                    positionMs = o.optLong("pos", 0L),
                    durationMs = o.optLong("dur", 0L),
                )
            }.getOrNull()
        }
    }
}
