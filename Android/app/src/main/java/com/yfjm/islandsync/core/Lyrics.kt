package com.yfjm.islandsync.core

import android.content.Context
import android.text.Html
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import java.util.zip.Inflater

/** 一行歌词：从 atMs 开始显示 text。 */
data class LyricLine(val atMs: Long, val text: String)

data class LyricDoc(
    val lines: List<LyricLine> = emptyList(),
    val offsetMs: Long = 0L,
    val plain: String = "",
    val source: String = "",
)

/**
 * 歌词格式与本地文件底层（纯逻辑，不联网、不碰 UI）。
 *
 * 传输的永远是 UTF-8 LRC；酷狗 KRC 在这里先转换 / 解密成 LRC。
 */
object Lyrics {

    private val timeTagRegex = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?\]""")
    private val metaTagRegex = Regex(
        """^\[(ti|ar|al|by|offset|length|re|ve|kana|id|hash|total|sign|qq|language):([^\]]*)\]$""",
        RegexOption.IGNORE_CASE,
    )
    private val krcLineRegex = Regex("""^\[(\d+),(\d+)\](.*)$""")
    private val krcTagRegex = Regex("""<[^>]*>""")

    private val krcKey = byteArrayOf(
        0x40, 0x47, 0x61, 0x77, 0x5E, 0x32, 0x74, 0x47,
        0x51, 0x36, 0x31, 0x2D, 0xCE.toByte(), 0xD2.toByte(), 0x6E, 0x69,
    )

    fun looksLikeKrc(text: String): Boolean {
        val raw = text.trimStart('\uFEFF').trim()
        if (raw.isEmpty()) return false
        if (raw.lowercase(Locale.ROOT).startsWith("krc1")) return true
        return raw.lines().take(12).any { krcLineRegex.matches(it.trim()) }
    }

    private fun lrcStamp(ms: Long): String {
        val v = ms.coerceAtLeast(0L)
        val m = v / 60000
        val s = (v / 1000) % 60
        val msPart = v % 1000
        return "[%02d:%02d.%03d]".format(Locale.ROOT, m, s, msPart)
    }

    /** 把酷狗 KRC 逐字格式转换成普通 LRC（逐字标签剥掉，保留整行时间与元信息）。 */
    fun krcToLrc(text: String): String {
        val raw = text.trimStart('\uFEFF')
        val out = ArrayList<String>()
        var sawTimed = false
        for (rawLine in raw.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.lowercase(Locale.ROOT).startsWith("krc1")) continue
            val m = krcLineRegex.matchEntire(line)
            if (m != null) {
                sawTimed = true
                val atMs = m.groupValues[1].toLongOrNull() ?: 0L
                val bodyRaw = krcTagRegex.replace(m.groupValues[3], "")
                val body = unescapeHtml(bodyRaw).trim()
                out.add(lrcStamp(atMs) + body)
                continue
            }
            if (metaTagRegex.matches(line)) {
                out.add(line)
                continue
            }
            val plain = unescapeHtml(krcTagRegex.replace(line, "")).trim()
            if (plain.isNotEmpty()) out.add(plain)
        }
        if (!sawTimed) return text.trim()
        return out.joinToString("\n").trim() + "\n"
    }

    private fun unescapeHtml(text: String): String =
        runCatching { Html.fromHtml(text, Html.FROM_HTML_MODE_LEGACY).toString() }.getOrDefault(text)

    /** 解密酷狗 fmt=krc 返回的 base64(krc1 + XOR + zlib)，并转成 LRC。 */
    fun decodeKrcPayload(content: String): String? {
        return runCatching {
            val raw = Base64.decode(content, Base64.DEFAULT)
            if (raw.size <= 4) return null
            val head = raw.copyOfRange(0, 4)
            if (String(head, Charsets.US_ASCII) == "krc1") {
                val body = raw.copyOfRange(4, raw.size)
                for (i in body.indices) {
                    body[i] = (body[i].toInt() xor krcKey[i % krcKey.size].toInt()).toByte()
                }
                val text = inflate(body)
                if (text != null) return normalize(text)
            }
            val fallback = raw.toString(Charsets.UTF_8)
            if (fallback.isNotBlank()) normalize(fallback) else null
        }.getOrNull()
    }

    private fun inflate(data: ByteArray): String? = runCatching {
        val inflater = Inflater()
        inflater.setInput(data)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (!inflater.finished()) {
            val n = inflater.inflate(buf)
            if (n > 0) out.write(buf, 0, n)
            else if (inflater.needsInput() || inflater.needsDictionary()) break
        }
        inflater.end()
        val text = out.toString("UTF-8")
        if (text.isNotEmpty()) text else null
    }.getOrNull()

    fun normalize(text: String): String {
        val raw = text.trimStart('\uFEFF').replace("\r\n", "\n").replace('\r', '\n').trim()
        if (raw.isEmpty()) return ""
        return if (looksLikeKrc(raw)) krcToLrc(raw).trim() + "\n" else raw + "\n"
    }

    fun parse(text: String, source: String = ""): LyricDoc {
        val raw = normalize(text)
        val lines = ArrayList<LyricLine>()
        val plain = ArrayList<String>()
        var offsetMs = 0L
        for (rawLine in raw.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val meta = metaTagRegex.matchEntire(line)
            if (meta != null) {
                if (meta.groupValues[1].equals("offset", ignoreCase = true)) {
                    offsetMs = meta.groupValues[2].trim().toDoubleOrNull()?.toLong() ?: 0L
                }
                continue
            }
            val stamps = timeTagRegex.findAll(line).toList()
            val body = timeTagRegex.replace(line, "").trim()
            if (stamps.isEmpty()) {
                if (body.isNotEmpty()) plain.add(body)
                continue
            }
            for (stamp in stamps) {
                val at = stampToMs(stamp)
                lines.add(LyricLine(at, body))
            }
        }
        lines.sortBy { it.atMs }
        return LyricDoc(lines = lines, offsetMs = offsetMs, plain = plain.joinToString("\n"), source = source)
    }

    private fun stampToMs(stamp: MatchResult): Long {
        val minutes = stamp.groupValues[1].toLongOrNull() ?: 0L
        val seconds = stamp.groupValues[2].toLongOrNull() ?: 0L
        val fraction = stamp.groupValues[3]
        val millis = when (fraction.length) {
            0 -> 0L
            1 -> (fraction.toLongOrNull() ?: 0L) * 100L
            2 -> (fraction.toLongOrNull() ?: 0L) * 10L
            else -> fraction.take(3).toLongOrNull() ?: 0L
        }
        return minutes * 60000L + seconds * 1000L + millis
    }

    fun findLine(doc: LyricDoc?, positionMs: Long): Pair<Int, LyricLine?> {
        if (doc == null || doc.lines.isEmpty()) return -1 to null
        val target = positionMs - doc.offsetMs
        var idx = -1
        for (i in doc.lines.indices) {
            if (doc.lines[i].atMs > target) break
            idx = i
        }
        if (idx < 0) return -1 to null
        return idx to doc.lines[idx]
    }

    fun currentLineText(text: String, positionMs: Long): String {
        val (_, line) = findLine(parse(text), positionMs)
        return line?.text ?: ""
    }

    fun qualityOk(text: String): Boolean {
        if (text.isBlank()) return false
        if (text.contains("纯音乐，请欣赏") || text.contains("此歌曲为没有填词的纯音乐")) return false
        val doc = parse(text)
        return doc.lines.count { it.text.isNotBlank() } >= 3
    }

    // ---------------- 匹配 / 文件 key ----------------

    fun normalizeText(value: String?): String {
        var s = Normalizer.normalize(value ?: "", Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        s = Regex("""[\(（\[【][^\)）\]】]*[\)）\]】]""").replace(s, " ")
        s = Regex("""[^\p{L}\p{N}_]+""").replace(s, "")
        return s
    }

    fun songKey(title: String, artist: String, durMs: Long): String {
        val durSec = durMs.coerceAtLeast(0L) / 1000L
        val raw = "${normalizeText(title)}|${normalizeText(artist)}|$durSec"
        val md = MessageDigest.getInstance("SHA-1")
        return md.digest(raw.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    fun contentSongKey(content: MediaContent?): String {
        if (content == null) return songKey("", "", 0L)
        return songKey(content.title, content.artist, content.durationMs)
    }
}

/** 每台设备各自的本地歌词文件：filesDir/lyrics/<song-key>.lrc */
object LyricStore {

    private fun dir(context: Context): File = File(context.applicationContext.filesDir, "lyrics").apply { mkdirs() }

    fun file(context: Context, content: MediaContent?): File =
        File(dir(context), Lyrics.contentSongKey(content) + ".lrc")

    fun file(context: Context, rawContent: String?): File {
        val mc = if (rawContent == null) null else MediaContent.decode(rawContent)
        return file(context, mc)
    }

    fun read(context: Context, content: MediaContent?): String? = runCatching {
        val f = file(context, content)
        if (!f.exists()) return@runCatching null
        val text = f.readText(Charsets.UTF_8).trim()
        if (text.isEmpty()) null else text + "\n"
    }.getOrNull()

    fun read(context: Context, rawContent: String?): String? {
        val mc = if (rawContent == null) null else MediaContent.decode(rawContent)
        return read(context, mc)
    }

    fun write(context: Context, content: MediaContent?, lrcText: String): File? = runCatching {
        if (content == null) return@runCatching null
        val text = Lyrics.normalize(lrcText)
        if (text.isBlank()) return@runCatching null
        val f = file(context, content)
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text, Charsets.UTF_8)
        if (!tmp.renameTo(f)) {
            f.writeText(text, Charsets.UTF_8)
            tmp.delete()
        }
        prune(context)
        f
    }.getOrNull()

    fun writeRaw(context: Context, rawContent: String?, lrcText: String): File? {
        val mc = if (rawContent == null) null else MediaContent.decode(rawContent)
        return write(context, mc, lrcText)
    }

    private fun prune(context: Context, maxFiles: Int = 300) {
        runCatching {
            val files = dir(context).listFiles { f -> f.isFile && f.name.endsWith(".lrc") } ?: return
            if (files.size <= maxFiles) return
            files.sortedBy { it.lastModified() }
                .take(files.size - maxFiles)
                .forEach { it.delete() }
        }
    }
}
