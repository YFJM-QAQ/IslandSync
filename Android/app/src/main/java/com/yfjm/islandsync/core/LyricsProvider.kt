package com.yfjm.islandsync.core

import android.text.Html
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/**
 * 歌词聚合源（不需要登录）：
 *   NetEase → QQ → Kugou（优先拿 KRC，本机解密转 LRC）→ LRCLIB
 *
 * 只返回完整的 LRC 文本；匹配失败返回 null，由调用方决定兜底。
 */
object LyricsProvider {

    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    private const val TIMEOUT = 6000

    fun resolve(title: String, artist: String, durMs: Long, songId: Long? = null): Pair<String, String>? {
        if (title.isBlank()) return null
        // 1) 已知网易云歌曲 ID：精确优先
        if (songId != null && songId > 0L) {
            runCatching {
                val text = neteaseLyricById(songId)
                if (text != null && Lyrics.qualityOk(text)) return text to "netease-id"
            }
        }
        val steps: List<Pair<String, () -> Pair<String, String>?>> = listOf(
            "netease" to { neteaseFetch(title, artist, durMs) },
            "qq" to { qqFetch(title, artist, durMs) },
            "kugou" to { kugouFetch(title, artist, durMs) },
            "lrclib" to { lrclibFetch(title, artist, durMs) },
        )
        for ((_, fn) in steps) {
            val got = runCatching { fn() }.getOrNull() ?: continue
            if (Lyrics.qualityOk(got.first)) return got
        }
        return null
    }

    // ---------------- HTTP ----------------

    private fun enc(v: Any?): String = URLEncoder.encode(v?.toString() ?: "", "UTF-8")

    private fun params(vararg pairs: Pair<String, Any?>): String =
        pairs.joinToString("&") { "${it.first}=${enc(it.second)}" }

    private fun httpText(
        url: String,
        method: String = "GET",
        form: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = TIMEOUT
            readTimeout = TIMEOUT
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept", "application/json, text/plain, */*")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        if (form != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(form) }
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            var out = text.trim()
            if (out.startsWith("jsonp") || (out.isNotEmpty() && !out.startsWith("{") && !out.startsWith("["))) {
                val l = out.indexOf('(')
                val r = out.lastIndexOf(')')
                if (l >= 0 && r > l) out = out.substring(l + 1, r)
            }
            out
        } finally {
            conn.disconnect()
        }
    }

    // ---------------- 匹配 ----------------

    private data class Candidate(
        val id: String = "",
        val title: String = "",
        val artist: String = "",
        val durMs: Long = 0L,
        val text: String = "",
    )

    private fun bigrams(s: String): Set<String> {
        if (s.length < 2) return setOf(s)
        val out = HashSet<String>()
        for (i in 0 until s.length - 1) out.add(s.substring(i, i + 2))
        return out
    }

    private fun similarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
        if (a.contains(b) || b.contains(a)) return 0.90
        val ba = bigrams(a)
        val bb = bigrams(b)
        if (ba.isEmpty() || bb.isEmpty()) return 0.0
        val inter = ba.count { it in bb }
        return 2.0 * inter / (ba.size + bb.size)
    }

    private fun artistParts(s: String): List<String> =
        s.split(Regex("""\s*(?:/|,|、|&|×|\bfeat\.?\b|\bft\.?\b)\s*""", RegexOption.IGNORE_CASE))
            .map { Lyrics.normalizeText(it) }
            .filter { it.isNotEmpty() }

    private fun score(title: String, artist: String, durMs: Long, c: Candidate): Double {
        val nt = Lyrics.normalizeText(title)
        val ct = Lyrics.normalizeText(c.title)
        if (nt.isEmpty() || ct.isEmpty()) return -1.0
        val titleSim = similarity(nt, ct)
        val na = Lyrics.normalizeText(artist)
        val ca = Lyrics.normalizeText(c.artist)
        var artistSim = if (na.isEmpty() || ca.isEmpty()) 0.5 else similarity(na, ca)
        val pa = artistParts(artist)
        val pc = artistParts(c.artist)
        if (pa.any { a -> pc.any { p -> a.isNotEmpty() && p.isNotEmpty() && (a.contains(p) || p.contains(a)) } }) {
            artistSim = maxOf(artistSim, 0.85)
        }
        var sc = titleSim * 62.0 + artistSim * 28.0
        if (durMs > 0L && c.durMs > 0L) {
            val diff = kotlin.math.abs(durMs - c.durMs) / 1000.0
            sc += when {
                diff <= 2.5 -> 10.0
                diff <= 6.0 -> 4.0
                diff > 30.0 -> -48.0
                diff > 12.0 -> -28.0
                diff > 8.0 -> -12.0
                else -> 0.0
            }
        }
        if (titleSim < 0.5) sc -= 20.0
        return sc
    }

    private fun best(cands: List<Candidate>, title: String, artist: String, durMs: Long): Candidate? {
        if (cands.isEmpty()) return null
        val ranked = cands.sortedByDescending { score(title, artist, durMs, it) }
        return if (score(title, artist, durMs, ranked[0]) >= 55.0) ranked[0] else null
    }

    // ---------------- NetEase ----------------

    private fun neteaseLyricById(id: Long): String? {
        val url = "https://music.163.com/api/song/lyric?" + params(
            "id" to id, "lv" to -1, "kv" to -1, "tv" to -1,
        )
        val obj = JSONObject(httpText(url, headers = mapOf(
            "Referer" to "https://music.163.com/", "Cookie" to "appver=2.0.2; os=pc",
        )))
        if (obj.optBoolean("nolyric") || obj.optBoolean("uncollected")) return null
        val text = obj.optJSONObject("lrc")?.optString("lyric") ?: ""
        if (text.isBlank()) return null
        return Lyrics.normalize(text)
    }

    private fun neteaseFetch(title: String, artist: String, durMs: Long): Pair<String, String>? {
        val form = params("s" to "$title $artist".trim(), "type" to 1, "limit" to 8, "offset" to 0)
        val payload = JSONObject(httpText(
            "https://music.163.com/api/cloudsearch/pc", method = "POST", form = form,
            headers = mapOf(
                "Referer" to "https://music.163.com/",
                "Origin" to "https://music.163.com",
                "Cookie" to "appver=2.0.2; os=pc",
            ),
        ))
        val songs = payload.optJSONObject("result")?.optJSONArray("songs") ?: JSONArray()
        val cands = ArrayList<Candidate>()
        for (i in 0 until songs.length()) {
            val s = songs.optJSONObject(i) ?: continue
            val ar = s.optJSONArray("ar")
            val artists = ArrayList<String>()
            if (ar != null) for (j in 0 until ar.length()) {
                ar.optJSONObject(j)?.optString("name")?.takeIf { it.isNotBlank() }?.let(artists::add)
            }
            cands.add(Candidate(
                id = s.optLong("id").toString(),
                title = s.optString("name"),
                artist = artists.joinToString(" / "),
                durMs = s.optLong("dt"),
            ))
        }
        val pick = best(cands, title, artist, durMs) ?: return null
        val text = neteaseLyricById(pick.id.toLongOrNull() ?: return null) ?: return null
        return text to "netease"
    }

    // ---------------- QQ ----------------

    private fun qqFetch(title: String, artist: String, durMs: Long): Pair<String, String>? {
        val q = "$title $artist".trim()
        val urls = "https://c.y.qq.com/soso/fcgi-bin/client_search_cp?" + params(
            "w" to q, "format" to "json", "p" to 1, "n" to 8, "cr" to 1,
            "new_json" to 1, "aggr" to 0, "lossless" to 0, "flag_qc" to 0,
        )
        val headers = mapOf("Referer" to "https://y.qq.com/portal/player.html", "Origin" to "https://y.qq.com")
        val payload = JSONObject(httpText(urls, headers = headers))
        val list = payload.optJSONObject("data")?.optJSONObject("song")?.optJSONArray("list") ?: JSONArray()
        val cands = ArrayList<Candidate>()
        for (i in 0 until list.length()) {
            val s = list.optJSONObject(i) ?: continue
            val singers = s.optJSONArray("singer")
            val names = ArrayList<String>()
            if (singers != null) for (j in 0 until singers.length()) {
                singers.optJSONObject(j)?.optString("name")?.takeIf { it.isNotBlank() }?.let(names::add)
            }
            val mid = s.optString("mid").ifBlank { s.optString("songmid") }
            val name = s.optString("name").ifBlank { s.optString("title") }
            cands.add(Candidate(mid, name, names.joinToString(" / "), s.optLong("interval") * 1000L))
        }
        val pick = best(cands, title, artist, durMs) ?: return null
        if (pick.id.isBlank()) return null
        val url = "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?" + params(
            "songmid" to pick.id, "format" to "json", "nobase64" to 1, "g_tk" to 5381,
        )
        val lyr = JSONObject(httpText(url, headers = headers))
        val raw = lyr.optString("lyric")
        if (raw.isBlank()) return null
        val text = Lyrics.normalize(Html.fromHtml(raw, Html.FROM_HTML_MODE_LEGACY).toString())
        if (text.isBlank()) return null
        return text to "qq"
    }

    // ---------------- Kugou（KRC → LRC） ----------------

    private fun kugouFetch(title: String, artist: String, durMs: Long): Pair<String, String>? {
        val q = "$title $artist".trim()
        val url = "https://mobiles.kugou.com/api/v3/search/song?" + params(
            "format" to "json", "keyword" to q, "page" to 1, "pagesize" to 8, "showtype" to 1,
        )
        val payload = JSONObject(httpText(url))
        val info = payload.optJSONObject("data")?.optJSONArray("info") ?: JSONArray()
        val cands = ArrayList<Candidate>()
        for (i in 0 until info.length()) {
            val s = info.optJSONObject(i) ?: continue
            val filename = s.optString("filename")
            var name = s.optString("songname")
            if (name.isBlank() && filename.contains(" - ")) name = filename.substringAfter(" - ")
            val hash = s.optString("hash")
            val albumId = s.optString("album_id")
            val dur = s.optLong("duration") * 1000L
            val candidate = Candidate(hash, name, s.optString("singername"), dur)
            // 额外字段放到 id 里用 \u0001 分隔，避免再建一个临时结构
            cands.add(candidate.copy(id = "$hash\u0001$albumId"))
        }
        val pick = best(cands, title, artist, durMs) ?: return null
        val parts = pick.id.split("\u0001", limit = 2)
        val hash = parts.getOrNull(0) ?: return null
        val albumId = parts.getOrNull(1) ?: ""
        val found = JSONObject(httpText("https://krcs.kugou.com/search?" + params(
            "ver" to 1, "man" to "yes", "client" to "mobi", "keyword" to "",
            "duration" to (durMs.takeIf { it > 0L } ?: pick.durMs),
            "hash" to hash, "album_id" to albumId, "title" to title, "artist" to artist,
        )))
        val candidates = found.optJSONArray("candidates") ?: return null
        for (ci in 0 until minOf(candidates.length(), 3)) {
            val cand = candidates.optJSONObject(ci) ?: continue
            val id = cand.optString("id")
            val key = cand.optString("accesskey")
            if (id.isBlank() || key.isBlank()) continue
            for (fmt in listOf("krc", "lrc")) {
                val res = runCatching {
                    JSONObject(httpText("https://lyrics.kugou.com/download?" + params(
                        "ver" to 1, "client" to "pc", "id" to id, "accesskey" to key,
                        "fmt" to fmt, "charset" to "utf8",
                    )))
                }.getOrNull() ?: continue
                val content = res.optString("content")
                if (content.isBlank()) continue
                val decoded = if (fmt == "krc") {
                    Lyrics.decodeKrcPayload(content) ?: ""
                } else {
                    runCatching {
                        val raw = Base64.decode(content, Base64.DEFAULT)
                        Lyrics.normalize(String(raw, Charsets.UTF_8))
                    }.getOrDefault("")
                }
                val text = Lyrics.normalize(decoded)
                if (Lyrics.qualityOk(text)) return text to "kugou"
            }
        }
        return null
    }

    // ---------------- LRCLIB ----------------

    private fun lrclibFetch(title: String, artist: String, durMs: Long): Pair<String, String>? {
        val url = "https://lrclib.net/api/search?" + params("track_name" to title, "artist_name" to artist)
        val raw = httpText(url, headers = mapOf("User-Agent" to "IslandSync/1.0 (lyrics cache)"))
        val arr = if (raw.trimStart().startsWith("[")) JSONArray(raw) else JSONArray().put(JSONObject(raw))
        val cands = ArrayList<Candidate>()
        for (i in 0 until arr.length()) {
            val s = arr.optJSONObject(i) ?: continue
            cands.add(Candidate(
                title = s.optString("trackName").ifBlank { title },
                artist = s.optString("artistName").ifBlank { artist },
                durMs = s.optLong("duration") * 1000L,
                text = s.optString("syncedLyrics"),
            ))
        }
        val pick = best(cands, title, artist, durMs) ?: return null
        if (pick.text.isBlank()) return null
        val text = Lyrics.normalize(pick.text)
        if (text.isBlank()) return null
        return text to "lrclib"
    }
}
