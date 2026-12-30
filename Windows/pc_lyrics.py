"""IslandSync PC 歌词底层：KRC→LRC、解析、当前行、单文件缓存、在线歌词源。

这个模块不碰 Tk / UI，也不依赖第三方库；只使用标准库。
- 每个设备本地歌词文件：~/.islandsync_lyrics/<song-key>.lrc
- 协议只传 LRC 文本（UTF-8）；KRC 在源端先转换成 LRC
"""

from __future__ import annotations

import base64
import difflib
import hashlib
import html
import json
import os
import re
import threading
import time
import unicodedata
import urllib.parse
import urllib.request
import zlib
from dataclasses import dataclass

LYRICS_DIR = os.path.join(os.path.expanduser("~"), ".islandsync_lyrics")
_UA = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
    "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
)
_HTTP_TIMEOUT = 6.0
_NEGATIVE_TTL = 600.0

# ---------------------------------------------------------------------------
# 文本格式
# ---------------------------------------------------------------------------

_TIME_TAG_RE = re.compile(r"\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?\]")
_META_TAG_RE = re.compile(
    r"^\[(ti|ar|al|by|offset|length|re|ve|kana|id|hash|total|sign|qq|language):([^\]]*)\]$",
    re.IGNORECASE,
)
_KRC_LINE_RE = re.compile(r"^\[(\d+),(\d+)\](.*)$")
_KRC_TAG_RE = re.compile(r"<[^>]*>")


@dataclass
class LyricLine:
    at_ms: int
    text: str


@dataclass
class LyricDoc:
    lines: list[LyricLine]
    offset_ms: int = 0
    plain: str = ""
    source: str = ""


def _stamp_to_ms(match: re.Match) -> int:
    minutes = int(match.group(1))
    seconds = int(match.group(2))
    fraction = match.group(3) or ""
    if not fraction:
        millis = 0
    elif len(fraction) == 1:
        millis = int(fraction) * 100
    elif len(fraction) == 2:
        millis = int(fraction) * 10
    else:
        millis = int(fraction[:3])
    return minutes * 60000 + seconds * 1000 + millis


def _ms_to_lrc(ms: int) -> str:
    ms = max(0, int(ms))
    return f"[{ms // 60000:02d}:{(ms // 1000) % 60:02d}.{ms % 1000:03d}]"


def looks_like_krc(text: str) -> bool:
    raw = (text or "").lstrip("\ufeff").strip()
    if not raw:
        return False
    if raw.lower().startswith("krc1"):
        return True
    for line in raw.splitlines()[:12]:
        if _KRC_LINE_RE.match(line.strip()):
            return True
    return False


def krc_to_lrc(text: str) -> str:
    """把酷狗 KRC 转成可传输的 LRC（保留元信息，逐字标签去掉，只保留整行时间）。"""
    raw = (text or "").lstrip("\ufeff")
    out: list[str] = []
    saw_timed = False
    for raw_line in raw.splitlines():
        line = raw_line.strip()
        if not line:
            continue
        low = line.lower()
        if low.startswith("krc1"):
            continue
        m = _KRC_LINE_RE.match(line)
        if m:
            saw_timed = True
            at_ms = int(m.group(1))
            body = html.unescape(_KRC_TAG_RE.sub("", m.group(3))).strip()
            out.append(_ms_to_lrc(at_ms) + body)
            continue
        meta = _META_TAG_RE.match(line)
        if meta:
            out.append(line)
            continue
        # 非时间行（例如酷狗文件尾的纯文本）：保留但不当作同步行
        out.append(html.unescape(_KRC_TAG_RE.sub("", line)).strip())
    if saw_timed:
        return "\n".join(out).strip() + "\n"
    # 没找到 KRC 行就保持原样，避免把普通 LRC 改坏
    return (text or "").strip() + ("\n" if (text or "").strip() else "")


def normalize_lyrics(text: str) -> str:
    """统一成 LRC；KRC 自动转换，只去掉 BOM/统一换行。"""
    raw = (text or "").lstrip("\ufeff").replace("\r\n", "\n").replace("\r", "\n").strip()
    if not raw:
        return ""
    if looks_like_krc(raw):
        return krc_to_lrc(raw)
    return raw + "\n"


def parse_lrc(text: str, source: str = "") -> LyricDoc:
    text = normalize_lyrics(text)
    lines: list[LyricLine] = []
    plain: list[str] = []
    offset_ms = 0
    for raw in text.splitlines():
        line = raw.strip()
        if not line:
            continue
        meta = _META_TAG_RE.match(line)
        if meta:
            if meta.group(1).lower() == "offset":
                try:
                    offset_ms = int(float(meta.group(2).strip() or 0))
                except ValueError:
                    offset_ms = 0
            continue
        stamps = list(_TIME_TAG_RE.finditer(line))
        body = _TIME_TAG_RE.sub("", line).strip()
        if not stamps:
            if body:
                plain.append(body)
            continue
        for stamp in stamps:
            lines.append(LyricLine(_stamp_to_ms(stamp), body))
    lines.sort(key=lambda x: x.at_ms)
    return LyricDoc(lines=lines, offset_ms=offset_ms, plain="\n".join(plain), source=source)


def parse_lyrics(text: str, source: str = "") -> LyricDoc:
    return parse_lrc(normalize_lyrics(text), source=source)


def find_line(doc: LyricDoc | None, position_ms: int) -> tuple[int, LyricLine | None]:
    if doc is None or not doc.lines:
        return (-1, None)
    target = int(position_ms) - doc.offset_ms
    idx = -1
    for i, line in enumerate(doc.lines):
        if line.at_ms > target:
            break
        idx = i
    if idx < 0:
        return (-1, None)
    return (idx, doc.lines[idx])


def current_line_text(text: str, position_ms: int) -> str:
    doc = parse_lyrics(text)
    _, line = find_line(doc, position_ms)
    return line.text if line else ""


# ---------------------------------------------------------------------------
# 本地歌词文件（每个设备单独保存）
# ---------------------------------------------------------------------------


def normalize_text(value: str) -> str:
    s = unicodedata.normalize("NFKC", str(value or "")).lower()
    s = re.sub(r"[\(（\[【][^\)）\]】]*[\)）\]】]", " ", s)
    s = re.sub(r"[^\w\u4e00-\u9fff]+", "", s)
    return s


def song_key(title: str, artist: str, dur_ms: int | float | str | None = None) -> str:
    try:
        dur_s = int(float(dur_ms or 0) // 1000)
    except (TypeError, ValueError):
        dur_s = 0
    raw = f"{normalize_text(title)}|{normalize_text(artist)}|{dur_s}"
    return hashlib.sha1(raw.encode("utf-8")).hexdigest()


def content_song_key(content: dict | None) -> str:
    content = content if isinstance(content, dict) else {}
    return song_key(
        str(content.get("title") or ""),
        str(content.get("artist") or ""),
        content.get("dur") or 0,
    )


def _ensure_dir() -> str:
    os.makedirs(LYRICS_DIR, exist_ok=True)
    return LYRICS_DIR


def lyric_path(content: dict | None) -> str:
    return os.path.join(_ensure_dir(), content_song_key(content) + ".lrc")


def load_cached(content: dict | None) -> str | None:
    try:
        path = lyric_path(content)
        with open(path, "r", encoding="utf-8") as f:
            text = f.read().strip()
        return text + "\n" if text else None
    except OSError:
        return None


def save_cached(content: dict | None, lrc_text: str) -> str | None:
    text = normalize_lyrics(lrc_text)
    if not text.strip():
        return None
    try:
        path = lyric_path(content)
        tmp = path + ".tmp"
        with open(tmp, "w", encoding="utf-8", newline="\n") as f:
            f.write(text)
        os.replace(tmp, path)
        return path
    except OSError:
        return None


_doc_cache_lock = threading.Lock()
_doc_cache: dict[str, tuple[float, LyricDoc | None]] = {}


def _lyric_doc_for_content(content: dict | None) -> LyricDoc | None:
    """读取本机 .lrc（按 mtime 缓存解析结果）。"""
    if not isinstance(content, dict):
        return None
    key = content_song_key(content)
    try:
        path = lyric_path(content)
        mtime = os.path.getmtime(path) if os.path.exists(path) else -1.0
    except OSError:
        return None
    doc: LyricDoc | None = None
    with _doc_cache_lock:
        cached = _doc_cache.get(key)
        if cached is not None and abs(cached[0] - mtime) < 1e-6:
            doc = cached[1]
        else:
            try:
                with open(path, "r", encoding="utf-8") as f:
                    doc = parse_lyrics(f.read())
            except OSError:
                doc = None
            _doc_cache[key] = (mtime, doc)
    return doc


def current_line_for_content(content: dict | None, position_ms: int) -> str:
    """读取本机 .lrc，返回给定播放位置应显示的歌词行。"""
    doc = _lyric_doc_for_content(content)
    _, line = find_line(doc, int(position_ms))
    return line.text if line else ""


def lines_for_content(content: dict | None, position_ms: int) -> tuple[str, str]:
    """返回桌面歌词用的 (当前行, 下一行)。

    没有歌词文件时返回参考项目一致的占位提示；纯文本歌词（无时间轴）返回
    “（这首歌没有时间轴）” + 首行。
    """
    doc = _lyric_doc_for_content(content)
    if doc is not None and doc.lines:
        index, line = find_line(doc, int(position_ms))
        upcoming = doc.lines[index + 1] if 0 <= index + 1 < len(doc.lines) else None
        return (line.text if line is not None else "",
                upcoming.text if upcoming is not None else "")
    if doc is not None and doc.plain:
        first = doc.plain.splitlines()[0] if doc.plain.splitlines() else ""
        return "（这首歌没有时间轴）", first
    return "暂无歌词", ""


def prune_cache(max_files: int = 300) -> None:
    try:
        files = [os.path.join(LYRICS_DIR, n) for n in os.listdir(LYRICS_DIR) if n.endswith(".lrc")]
        if len(files) <= max_files:
            return
        files.sort(key=lambda p: os.path.getmtime(p))
        for p in files[: len(files) - max_files]:
            try:
                os.remove(p)
            except OSError:
                pass
    except OSError:
        pass


# ---------------------------------------------------------------------------
# HTTP / 匹配
# ---------------------------------------------------------------------------


def _http_json(
    url: str,
    *,
    method: str = "GET",
    form: dict | None = None,
    headers: dict | None = None,
    timeout: float = _HTTP_TIMEOUT,
):
    h = {"User-Agent": _UA, "Accept": "application/json, text/plain, */*"}
    if headers:
        h.update(headers)
    data = None
    if form is not None:
        data = urllib.parse.urlencode(form).encode("utf-8")
        h.setdefault("Content-Type", "application/x-www-form-urlencoded")
    req = urllib.request.Request(url, data=data, headers=h, method=method)
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        raw = resp.read()
    text = raw.decode("utf-8", "replace").strip()
    # 有的接口返回 JSONP：callback({...})
    if text and not text.startswith("{") and not text.startswith("["):
        m = re.search(r"^[^(]*\((.*)\)\s*;?\s*$", text, re.S)
        if m:
            text = m.group(1)
    return json.loads(text)


def _artist_parts(artist: str) -> list[str]:
    raw = str(artist or "").lower()
    parts = re.split(r"\s*(?:/|,|、|&|×|\bfeat\.?\b|\bft\.?\b)\s*", raw)
    return [normalize_text(p) for p in parts if normalize_text(p)]


def _score(
    title: str,
    artist: str,
    dur_ms: int | None,
    cand_title: str,
    cand_artist: str,
    cand_dur_ms: int | None,
) -> float:
    nt, ct = normalize_text(title), normalize_text(cand_title)
    if not nt or not ct:
        return -1.0
    title_sim = difflib.SequenceMatcher(None, nt, ct).ratio()
    if nt in ct or ct in nt:
        title_sim = max(title_sim, 0.90)
    na, ca = normalize_text(artist), normalize_text(cand_artist)
    if not na or not ca:
        artist_sim = 0.5
    else:
        artist_sim = difflib.SequenceMatcher(None, na, ca).ratio()
        pa, pc = _artist_parts(artist), _artist_parts(cand_artist)
        if pa and pc and any(a and c and (a in c or c in a) for a in pa for c in pc):
            artist_sim = max(artist_sim, 0.85)
    score = title_sim * 62.0 + artist_sim * 28.0
    if dur_ms and cand_dur_ms:
        diff = abs(int(dur_ms) - int(cand_dur_ms)) / 1000.0
        if diff <= 2.5:
            score += 10.0
        elif diff <= 6.0:
            score += 4.0
        elif diff > 12.0:
            score -= 28.0
        elif diff > 8.0:
            score -= 12.0
        if diff > 30.0:
            score -= 20.0
    if title_sim < 0.5:
        score -= 20.0
    return score


def _pick_best(candidates: list[dict], title: str, artist: str, dur_ms: int | None) -> dict | None:
    ranked = []
    for c in candidates:
        s = _score(title, artist, dur_ms, c.get("title", ""), c.get("artist", ""), c.get("dur_ms"))
        ranked.append((s, c))
    if not ranked:
        return None
    ranked.sort(key=lambda x: x[0], reverse=True)
    best_score, best = ranked[0]
    if best_score < 55.0:
        return None
    return best


# ---------------------------------------------------------------------------
# 在线歌词源（都不需要登录）
# ---------------------------------------------------------------------------


def _netease_lyric_by_id(song_id: int | str) -> str | None:
    url = "https://music.163.com/api/song/lyric?" + urllib.parse.urlencode(
        {"id": str(song_id), "lv": -1, "kv": -1, "tv": -1}
    )
    try:
        payload = _http_json(
            url,
            headers={"Referer": "https://music.163.com/", "Cookie": "appver=2.0.2; os=pc"},
        )
    except Exception:
        return None
    if payload.get("nolyric") or payload.get("uncollected"):
        return None
    text = (payload.get("lrc") or {}).get("lyric") or ""
    if not text.strip():
        return None
    return normalize_lyrics(text)


def _netease_fetch(title: str, artist: str, dur_ms: int | None) -> tuple[str, str] | None:
    query = f"{title} {artist}".strip()
    payload = _http_json(
        "https://music.163.com/api/cloudsearch/pc",
        method="POST",
        form={"s": query, "type": 1, "limit": 8, "offset": 0},
        headers={"Referer": "https://music.163.com/", "Origin": "https://music.163.com",
                 "Cookie": "appver=2.0.2; os=pc"},
    )
    songs = ((payload.get("result") or {}).get("songs") or [])
    cands = []
    for s in songs:
        artists = " / ".join(str(a.get("name") or "") for a in (s.get("ar") or []) if isinstance(a, dict))
        cands.append({"id": s.get("id"), "title": s.get("name") or "", "artist": artists,
                      "dur_ms": s.get("dt") or 0})
    best = _pick_best(cands, title, artist, dur_ms)
    if not best or not best.get("id"):
        return None
    text = _netease_lyric_by_id(best["id"])
    if not text:
        return None
    return text, "netease"


def _qq_fetch(title: str, artist: str, dur_ms: int | None) -> tuple[str, str] | None:
    query = f"{title} {artist}".strip()
    search = "https://c.y.qq.com/soso/fcgi-bin/client_search_cp?" + urllib.parse.urlencode(
        {"w": query, "format": "json", "p": 1, "n": 8, "cr": 1, "new_json": 1, "aggr": 0,
         "lossless": 0, "flag_qc": 0}
    )
    headers = {"Referer": "https://y.qq.com/portal/player.html", "Origin": "https://y.qq.com"}
    payload = _http_json(search, headers=headers)
    songs = (((payload.get("data") or {}).get("song") or {}).get("list") or [])
    cands = []
    for s in songs:
        mid = s.get("mid") or s.get("songmid")
        singers = s.get("singer") or []
        artist_text = " / ".join(str(x.get("name") or "") for x in singers if isinstance(x, dict))
        cands.append({"mid": mid, "title": s.get("name") or s.get("title") or "", "artist": artist_text,
                      "dur_ms": int(s.get("interval") or 0) * 1000})
    best = _pick_best(cands, title, artist, dur_ms)
    if not best or not best.get("mid"):
        return None
    lyric_url = "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?" + urllib.parse.urlencode(
        {"songmid": best["mid"], "format": "json", "nobase64": 1, "g_tk": 5381}
    )
    lyr = _http_json(lyric_url, headers=headers)
    text = str(lyr.get("lyric") or "")
    if not text.strip():
        return None
    text = html.unescape(text)
    text = normalize_lyrics(text)
    if not text.strip():
        return None
    return text, "qq"


def _lyric_quality_ok(text: str) -> bool:
    """过滤纯音乐/演奏版/只有一句说明的假歌词。"""
    if not text or not text.strip():
        return False
    if "纯音乐，请欣赏" in text or "此歌曲为没有填词的纯音乐" in text:
        return False
    doc = parse_lrc(text)
    if len([ln for ln in doc.lines if ln.text.strip()]) < 3:
        return False
    return True


_KRC_KEY = bytes([
    0x40, 0x47, 0x61, 0x77, 0x5E, 0x32, 0x74, 0x47,
    0x51, 0x36, 0x31, 0x2D, 0xCE, 0xD2, 0x6E, 0x69,
])


def decode_krc_payload(content: str) -> str:
    """酷狗 lyrics/download?fmt=krc 的 content 是 base64(krc1 + XOR + zlib)。"""
    raw = base64.b64decode(content)
    if raw.startswith(b"krc1"):
        body = raw[4:]
        dec = bytes(b ^ _KRC_KEY[i % len(_KRC_KEY)] for i, b in enumerate(body))
        try:
            return zlib.decompress(dec).decode("utf-8", "replace")
        except Exception:
            pass
    try:
        return raw.decode("utf-8", "replace")
    except Exception:
        return ""


def _kugou_fetch(title: str, artist: str, dur_ms: int | None) -> tuple[str, str] | None:
    query = f"{title} {artist}".strip()
    search = "https://mobiles.kugou.com/api/v3/search/song?" + urllib.parse.urlencode(
        {"format": "json", "keyword": query, "page": 1, "pagesize": 8, "showtype": 1}
    )
    payload = _http_json(search)
    infos = ((payload.get("data") or {}).get("info") or [])
    cands = []
    for s in infos:
        filename = str(s.get("filename") or "")
        songname = str(s.get("songname") or "")
        if not songname and " - " in filename:
            songname = filename.split(" - ", 1)[1]
        singers = s.get("singername")
        if isinstance(singers, list):
            artist_text = " / ".join(str(x.get("name") or "") for x in singers if isinstance(x, dict))
        else:
            artist_text = str(singers or s.get("singer_name") or "")
        cands.append({
            "hash": s.get("hash") or s.get("FileHash") or "",
            "album_id": s.get("album_id") or "",
            "title": songname,
            "artist": artist_text,
            "dur_ms": int(s.get("duration") or 0) * 1000,
        })
    best = _pick_best(cands, title, artist, dur_ms)
    if not best or not best.get("hash"):
        return None
    lyric_search = "https://krcs.kugou.com/search?" + urllib.parse.urlencode({
        "ver": 1, "man": "yes", "client": "mobi", "keyword": "",
        "duration": str(dur_ms or best.get("dur_ms") or 0),
        "hash": best["hash"], "album_id": best.get("album_id") or "", "title": title, "artist": artist,
    })
    try:
        found = _http_json(lyric_search)
    except Exception:
        return None
    candidates = found.get("candidates") or []
    if not candidates:
        return None
    for cand in candidates[:3]:
        cid = cand.get("id")
        key = cand.get("accesskey")
        if not cid or not key:
            continue
        # 优先拿 KRC（逐字），本机解密后转换成 LRC；失败再要现成 LRC
        for fmt in ("krc", "lrc"):
            download = "https://lyrics.kugou.com/download?" + urllib.parse.urlencode({
                "ver": 1, "client": "pc", "id": cid, "accesskey": key, "fmt": fmt, "charset": "utf8",
            })
            try:
                res = _http_json(download)
            except Exception:
                continue
            content = str(res.get("content") or "")
            if not content:
                continue
            decoded = decode_krc_payload(content) if fmt == "krc" else ""
            if not decoded:
                try:
                    decoded = base64.b64decode(content).decode("utf-8", "replace")
                except Exception:
                    decoded = content
            text = normalize_lyrics(decoded)
            if _lyric_quality_ok(text):
                return text, "kugou"
    return None


def _lrclib_fetch(title: str, artist: str, dur_ms: int | None) -> tuple[str, str] | None:
    query = urllib.parse.urlencode({"track_name": title, "artist_name": artist})
    payload = _http_json(
        "https://lrclib.net/api/search?" + query,
        headers={"User-Agent": "IslandSync/1.0 (lyrics cache; local music metadata only)"},
    )
    items = payload if isinstance(payload, list) else [payload]
    cands = []
    for item in items:
        if not isinstance(item, dict):
            continue
        cands.append({
            "title": item.get("trackName") or title,
            "artist": item.get("artistName") or artist,
            "dur_ms": int(item.get("duration") or 0) * 1000,
            "text": item.get("syncedLyrics") or "",
        })
    best = _pick_best(cands, title, artist, dur_ms)
    if not best or not str(best.get("text") or "").strip():
        return None
    return normalize_lyrics(str(best["text"])), "lrclib"


_PROVIDERS = (
    ("netease", _netease_fetch),
    ("qq", _qq_fetch),
    ("kugou", _kugou_fetch),
    ("lrclib", _lrclib_fetch),
)

_cache_lock = threading.Lock()
_negative_cache: dict[str, float] = {}
_inflight: set[str] = set()


def resolve_lyrics(
    title: str,
    artist: str,
    dur_ms: int | None = None,
    *,
    song_id: int | str | None = None,
) -> tuple[str, str] | None:
    """按 song_key 搜索歌词，返回 (LRC 文本, 来源)；失败返回 None。"""
    title = str(title or "").strip()
    if not title:
        return None
    key = song_key(title, artist, dur_ms)
    now = time.time()
    with _cache_lock:
        exp = _negative_cache.get(key)
        if exp and now < exp:
            return None
    # 网易云精确 ID（如果调用方有）
    candidates: list[tuple[str, str]] = []
    if song_id:
        text = _netease_lyric_by_id(song_id)
        if text:
            candidates.append((text, "netease-id"))
    for name, fn in _PROVIDERS:
        try:
            got = fn(title, artist, dur_ms)
        except Exception:
            got = None
        if got and got[0].strip():
            text = normalize_lyrics(got[0])
            if _lyric_quality_ok(text):
                candidates.append((text, name))
                break
    if not candidates:
        with _cache_lock:
            _negative_cache[key] = now + _NEGATIVE_TTL
        return None
    with _cache_lock:
        _negative_cache.pop(key, None)
    return candidates[0]


def fetch_and_store(content: dict | None) -> tuple[str, str, str] | None:
    """给一个 media content 取歌词，成功后写本机歌词文件；返回 (lrc, source, path)。"""
    if not isinstance(content, dict):
        return None
    title = str(content.get("title") or "").strip()
    artist = str(content.get("artist") or "").strip()
    dur = int(content.get("dur") or 0)
    if not title:
        return None
    cached = load_cached(content)
    if cached:
        return cached, "cache", lyric_path(content)
    got = resolve_lyrics(title, artist, dur)
    if not got:
        return None
    text, source = got
    path = save_cached(content, text)
    if not path:
        return None
    prune_cache()
    return text, source, path
