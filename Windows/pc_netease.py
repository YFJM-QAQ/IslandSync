#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
网易云音乐 PC 端（3.x）时间轴兜底。

背景：网易云 PC 的 SMTC 会话只给 title / artist / playback status，
TimelineProperties 全是 0，导致岛际通拿不到进度和时长。

做法：只读 %LOCALAPPDATA%\\NetEase\\CloudMusic\\cloudmusic.elog，
通过 MIT 许可的纯 Python 包 netease-cloudmusic-detector 解析出
songId、进度、时长、播放/暂停/seek；不注入、不读内存、不需要管理员权限。
"""

import time

try:
    from cloudmusic_detector import CloudMusic, PlayState
    HAS_DETECTOR = True
except Exception:  # 未安装依赖或非 Windows
    CloudMusic = None
    PlayState = None
    HAS_DETECTOR = False


def _norm(text):
    return " ".join(str(text or "").strip().lower().split())


class NeteaseTimeline:
    """按需启动的网易云日志时间轴读取器。"""

    def __init__(self, on_log=None):
        self.on_log = on_log or (lambda *a: None)
        self._cm = None
        self._failed = False
        self._error = ""

    def _ensure_started(self):
        if self._cm is not None:
            return True
        if self._failed:
            return False
        if not HAS_DETECTOR:
            self._failed = True
            self._error = "netease-cloudmusic-detector 未安装"
            self.on_log("网易云日志时间轴不可用：未安装 netease-cloudmusic-detector")
            return False
        try:
            cm = CloudMusic()
            cm.start()
            self._cm = cm
            self.on_log("网易云日志时间轴已启动")
            return True
        except Exception as e:  # 日志不存在 / 格式变化等
            self._failed = True
            self._error = str(e)
            self.on_log(f"网易云日志时间轴启动失败：{e}")
            return False

    def read(self, title=None, artist=None):
        """返回当前网易云真实进度；不可用或歌曲不匹配时返回 None。

        dict: pos_ms, dur_ms, playing, pos_at_ms, song_id, track_title
        """
        if not self._ensure_started():
            return None
        try:
            st = self._cm.state
            tr = st.track
            if st.state == PlayState.STOPPED:
                return None
            dur_s = float(getattr(tr, "duration", 0.0) or 0.0)
            if dur_s <= 0:
                return None
            # 防止日志还停留在上一首：只有歌名一致才采用
            track_title = getattr(tr, "name", "") or ""
            if title and track_title and _norm(title) != _norm(track_title):
                return None
            dur_ms = int(round(dur_s * 1000.0))
            pos_ms = max(0, int(getattr(st, "position_ms", 0) or 0))
            if pos_ms > dur_ms:
                pos_ms = dur_ms
            return {
                "pos_ms": pos_ms,
                "dur_ms": dur_ms,
                "playing": bool(getattr(st, "is_playing", False)),
                "pos_at_ms": int(time.time() * 1000),
                "song_id": getattr(tr, "id", -1),
                "track_title": track_title,
            }
        except Exception as e:
            self._error = str(e)
            return None

    def stop(self):
        cm = self._cm
        self._cm = None
        if cm is not None:
            try:
                cm.stop()
            except Exception:
                pass
