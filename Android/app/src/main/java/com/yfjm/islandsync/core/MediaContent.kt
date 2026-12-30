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
    /** positionMs 的采样时刻（Unix 毫秒，设备通过 NTP/授时同步） */
    val posAtMs: Long = 0L,
) {
    fun encode(): String = JSONObject().apply {
        put("title", title)
        put("artist", artist)
        put("progress", progress)
        put("playing", playing)
        put("pos", positionMs)
        put("dur", durationMs)
        put("posAt", posAtMs)
    }.toString()

    /**
     * 按本地时钟推算当前播放位置（毫秒）。
     *
     * - 新发送端带 posAt：pos + (now - posAt)，暂停时直接用 pos
     * - 旧发送端没有 posAt：退回 progress 整数百分比，不凭空外推
     */
    fun currentPositionMs(nowMs: Long = System.currentTimeMillis()): Long {
        val dur = durationMs
        if (dur <= 0L) return 0L
        val base = positionMs.coerceIn(0L, dur)
        if (posAtMs > 0L) {
            if (!playing) return base
            val elapsed = (nowMs - posAtMs).coerceAtLeast(0L)
            return (base + elapsed).coerceIn(0L, dur)
        }
        // 旧发送端没有 posAt：统一退回整数百分比（含暂停状态）
        return (progress.coerceIn(0, 100).toLong() * dur / 100L).coerceIn(0L, dur)
    }

    fun currentProgressPercent(nowMs: Long = System.currentTimeMillis()): Int {
        val dur = durationMs
        if (dur <= 0L) return progress.coerceIn(0, 100)
        return ((currentPositionMs(nowMs) * 100L) / dur).toInt().coerceIn(0, 100)
    }

    /** 0..max 的更细进度刻度（用于 ProgressStyle / 自绘进度条，避免 1% 一跳） */
    fun currentProgressPermille(nowMs: Long = System.currentTimeMillis(), max: Int = 1000): Int {
        val m = max.coerceAtLeast(1)
        val dur = durationMs
        if (dur <= 0L) return (progress.coerceIn(0, 100) * m / 100).coerceIn(0, m)
        return ((currentPositionMs(nowMs) * m) / dur).toInt().coerceIn(0, m)
    }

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
                    posAtMs = o.optLong("posAt", 0L),
                )
            }.getOrNull()
        }
    }
}
