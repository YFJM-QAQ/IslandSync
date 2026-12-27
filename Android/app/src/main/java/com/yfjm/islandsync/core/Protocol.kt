package com.yfjm.islandsync.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * 协议常量 —— 岛际通（IslandSync）1.0
 *
 * 报文信封（所有命令共用）：
 *   { "cmd", "model", "eid"?, "ver"?, "payload"?, "name"? }
 *
 * 五命令：
 *   all / del      → 组播，轻量通告（带 ver）
 *   get / put / ota → 单播，点对点（不带 ver）
 */
object Proto {

    const val ALL = "all"
    const val DEL = "del"
    const val GET = "get"
    const val PUT = "put"
    const val OTA = "ota"

    val COMMANDS = setOf(ALL, DEL, GET, PUT, OTA)
    val TYPES = setOf("media", "call", "notify", "nav", "timer")
    val PARTS = setOf("cover", "lyrics")

    val ACTIONS = setOf(
        "play", "pause", "toggle", "next", "prev",
        "stop", "seek", "dismiss", "volume", "mute",
    )

    const val MAX_FRAME = 1200
    const val MAX_EVENTS = 16
    const val MAX_PAGES = 8
    const val MAX_BLOB = 512 * 1024

    /** model = 机型-4 位短码 */
    val MODEL_RE = Regex("^[A-Za-z0-9_\\-]{1,40}$")

    /** eid = 4 位十六进制 */
    val EID_RE = Regex("^[0-9a-f]{4}$")
}

/** 一条事件（用于 all 的 events[] 与本地分区） */
data class EventEntry(
    val eid: String,
    val type: String,
    val created: Long,
    val content: String?,
)

/**
 * 信封。
 * 不可变字段（model / eid / type / created）在信封里；
 * payload 只装可变内容。
 */
data class Envelope(
    val cmd: String,
    val model: String,
    val eid: String? = null,
    val ver: Long? = null,
    val payload: JSONObject? = null,
    val name: String? = null,
) {
    fun toJson(): String = JSONObject().apply {
        put("cmd", cmd)
        put("model", model)
        eid?.let { put("eid", it) }
        ver?.let { put("ver", it) }
        payload?.let { put("payload", it) }
        name?.let { put("name", it) }
    }.toString()

    fun bytes(): ByteArray = toJson().toByteArray(Charsets.UTF_8)
}

/** 构造 + 严格解析 */
object Protocol {

    // ---------------- 构造 ----------------

    fun all(model: String, ver: Long, events: List<EventEntry>, page: Pair<Int, Int>? = null, name: String? = null): Envelope {
        val arr = JSONArray()
        events.forEach { e ->
            arr.put(JSONObject().apply {
                put("eid", e.eid)
                put("type", e.type)
                put("created", e.created)
                e.content?.let { put("content", asJsonValue(it)) }
            })
        }
        val p = JSONObject().apply {
            put("events", arr)
            page?.let {
                put("page", JSONObject().put("idx", it.first).put("total", it.second))
            }
        }
        return Envelope(Proto.ALL, model, ver = ver, payload = p, name = name)
    }

    fun del(model: String, eid: String, ver: Long): Envelope =
        Envelope(cmd = Proto.DEL, model = model, eid = eid, ver = ver)

    fun get(model: String, eid: String, parts: List<String> = listOf("cover")): Envelope =
        Envelope(
            cmd = Proto.GET, model = model, eid = eid,
            payload = JSONObject().put("parts", JSONArray(parts)),
        )

    fun put(
        model: String, eid: String, part: String, mime: String, size: Int, data: String,
        msgId: String? = null, idx: Int? = null, total: Int? = null,
    ): Envelope {
        val p = JSONObject().apply {
            part_put@ run {
                put("part", part)
                put("mime", mime)
                put("size", size)
                put("data", data)
            }
            msgId?.let { put("msgId", it) }
            idx?.let { put("idx", it) }
            total?.let { put("total", it) }
        }
        return Envelope(cmd = Proto.PUT, model = model, eid = eid, payload = p)
    }

    fun putError(model: String, eid: String, part: String, error: String): Envelope =
        Envelope(
            cmd = Proto.PUT, model = model, eid = eid,
            payload = JSONObject().put("part", part).put("error", error),
        )

    fun ota(model: String, eid: String?, action: String, args: JSONObject? = null): Envelope =
        Envelope(
            cmd = Proto.OTA, model = model, eid = eid,
            payload = JSONObject().apply {
                put("action", action)
                args?.let { put("args", it) }
            },
        )

    // ---------------- 解析 ----------------

    /** 严格解析：任何不合规都返回 failure（调用方只记日志，不回错误帧） */
    fun parse(text: String): Result<Envelope> = runCatching {
        val root = JSONObject(text)
        val cmd = root.optString("cmd")
        require(cmd.isNotEmpty()) { "缺少 cmd" }
        require(cmd in Proto.COMMANDS) { "未知命令: $cmd" }

        val model = root.optString("model")
        require(Proto.MODEL_RE.matches(model)) { "model 非法: '$model'" }

        val eid = if (root.has("eid")) root.getString("eid") else null
        val ver = if (root.has("ver")) root.getLong("ver") else null
        val payload = if (root.has("payload")) root.getJSONObject("payload") else null
        val name = if (root.has("name")) root.getString("name") else null

        when (cmd) {
            Proto.ALL -> {
                require(ver != null && ver >= 1) { "all 缺少合法 ver" }
                val p = payload ?: error("all 缺少 payload")
                val extra = p.keys().asSequence().toSet() - setOf("events", "page")
                require(extra.isEmpty()) { "all 出现未知字段: $extra" }
                val events = p.getJSONArray("events")
                require(events.length() <= Proto.MAX_EVENTS) { "all 事件数超过 ${Proto.MAX_EVENTS}" }
                val seen = mutableSetOf<String>()
                for (i in 0 until events.length()) {
                    val o = events.getJSONObject(i)
                    val e = o.getString("eid")
                    require(Proto.EID_RE.matches(e)) { "eid 非法: $e" }
                    require(seen.add(e)) { "all 内 eid 重复: $e" }
                    require(Proto.TYPES.contains(o.getString("type"))) { "type 非法: ${o.optString("type")}" }
                    require(o.has("created")) { "entry 缺少 created" }
                    val ks = o.keys().asSequence().toSet() - setOf("eid", "type", "created", "content")
                    require(ks.isEmpty()) { "entry 出现未知字段: $ks" }
                }
            }

            Proto.DEL -> {
                require(eid != null && Proto.EID_RE.matches(eid)) { "del 缺少合法 eid" }
                require(ver != null && ver >= 1) { "del 缺少合法 ver" }
                if (payload != null) require(payload.length() == 0) { "del 的 payload 必须为空" }
            }

            Proto.GET -> {
                require(eid != null && Proto.EID_RE.matches(eid)) { "get 缺少合法 eid" }
                val p = payload ?: error("get 缺少 payload")
                val extra = p.keys().asSequence().toSet() - setOf("parts")
                require(extra.isEmpty()) { "get 只允许 parts，出现: $extra" }
                val parts = p.getJSONArray("parts")
                require(parts.length() > 0) { "get 的 parts 不能为空" }
                for (i in 0 until parts.length()) {
                    require(Proto.PARTS.contains(parts.getString(i))) { "未知 part: ${parts.getString(i)}" }
                }
            }

            Proto.PUT -> {
                require(eid != null && Proto.EID_RE.matches(eid)) { "put 缺少合法 eid" }
                val p = payload ?: error("put 缺少 payload")
                val allowed = setOf("part", "mime", "size", "data", "msgId", "idx", "total", "error")
                val extra = p.keys().asSequence().toSet() - allowed
                require(extra.isEmpty()) { "put 出现未知字段: $extra" }
                if (p.has("error")) {
                    // 失败帧：只有 part + error
                    require(p.getString("error") in setOf("unsupported", "too_large", "not_found"))
                        { "未知 error: ${p.optString("error")}" }
                } else {
                    require(Proto.PARTS.contains(p.getString("part"))) { "未知 part" }
                    require(p.has("size") && p.getInt("size") in 0..Proto.MAX_BLOB) { "size 非法" }
                }
            }

            Proto.OTA -> {
                if (eid != null) require(Proto.EID_RE.matches(eid)) { "ota 的 eid 非法: $eid" }
                val p = payload ?: error("ota 缺少 payload")
                val extra = p.keys().asSequence().toSet() - setOf("action", "args", "ack")
                require(extra.isEmpty()) { "ota 出现未知字段: $extra" }
                if (p.has("action")) {
                    require(p.getString("action") in Proto.ACTIONS) { "未知 action: ${p.optString("action")}" }
                }
            }
        }

        Envelope(cmd, model, eid, ver, payload, name)
    }

    /** content 内部存字符串，上行时若是合法 JSON 就发成对象 */
    fun asJsonValue(raw: String): Any? =
        runCatching { JSONObject(raw) }
            .getOrElse { runCatching { JSONArray(raw) }.getOrElse { raw } }

    /** 下行：对象 / 数组 / 字符串 统一成字符串 */
    fun contentToString(v: Any?): String = when (v) {
        null, JSONObject.NULL -> ""
        is JSONObject -> v.toString()
        is JSONArray -> v.toString()
        else -> v.toString()
    }
}

