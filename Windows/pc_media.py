#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Windows SMTC（系统媒体组件）数据源。

Win11 会把所有"向系统汇报媒体"的播放器统一收进 SMTC：
  网易云 / QQ音乐 / 酷狗 / 酷我 / Spotify / Apple Music / Chrome / Edge / VLC / 系统播放器…

对外接口：
  w = SmtcWatcher(on_change=...)
  w.start()
  w.control("pause")      # play / pause / toggle / next / prev / stop / seek
  w.current()             # 最近一次读到的媒体信息

on_change(title, artist, album, dur_ms, pos_ms, playing, app_id, cover_bytes|None, pos_at_ms)
  —— 换歌或进度百分比变化时回调；没有媒体在播时回调 title=None
  —— pos_ms 是采样位置，pos_at_ms 是该位置对应的采样时刻（Unix 毫秒，NTP 授时后跨设备可比）

依赖：
  pip install winrt-runtime winrt-Windows.Media.Control \
              winrt-Windows.Foundation winrt-Windows.Foundation.Collections \
              winrt-Windows.Storage.Streams
"""

import asyncio
import datetime
import os
import sys
import threading
import time

from pc_netease import NeteaseTimeline

try:
    from winrt.windows.media.control import (
        GlobalSystemMediaTransportControlsSessionManager as SessionManager,
        GlobalSystemMediaTransportControlsSessionPlaybackStatus as PlaybackStatus,
    )
    from winrt.windows.storage.streams import DataReader
    HAS_WINRT = True
except Exception:  # 非 Windows / 未装依赖
    HAS_WINRT = False


class SmtcWatcher:
    INTERVAL = 0.7

    def __init__(self, on_change=None, on_log=None):
        self.on_change = on_change or (lambda *a: None)
        self.on_log = on_log or (lambda *a: None)
        self._stop = False
        self._thread = None
        self._loop = None
        self._manager = None
        self._session = None
        self._last_key = None
        self._last_pct = -1
        self._last_pos_ms = -1
        self._current = None
        self._netease = None

    # ---------------- 生命周期 ----------------
    def start(self) -> bool:
        if not HAS_WINRT:
            self.on_log("未安装 winrt-* 依赖，SMTC 不可用")
            return False
        self._thread = threading.Thread(target=self._thread_main, daemon=True)
        self._thread.start()
        return True

    def stop(self):
        self._stop = True
        nt = self._netease
        self._netease = None
        if nt is not None:
            try:
                nt.stop()
            except Exception:
                pass

    def _thread_main(self):
        try:
            asyncio.run(self._loop_main())
        except Exception as e:
            self.on_log(f"SMTC 线程退出: {e}")

    async def _loop_main(self):
        self._loop = asyncio.get_running_loop()
        try:
            self._manager = await SessionManager.request_async()
        except Exception as e:
            self.on_log(f"SMTC 初始化失败: {e}")
            return

        while not self._stop:
            try:
                # 不要选到"我们自己发布的会话"（python.exe 的静音 MediaPlayer）：
                # 否则手机发来的 ota next/prev 会被我们自己的会话吃掉，表现为"不能切歌"
                cur = self._manager.get_current_session()
                if cur is not None and not self._is_ours(cur):
                    s = cur
                else:
                    ours = [x for x in self._manager.get_sessions() if not self._is_ours(x)]
                    s = ours[0] if ours else None
                self._session = s
                if s is None:
                    if self._last_key is not None:
                        self._last_key = None
                        self._last_pct = -1
                        self._last_pos_ms = -1
                        self._current = None
                        self.on_change(None, None, None, 0, 0, False, None, None, 0)
                else:
                    await self._poll(s)
            except Exception as e:
                self.on_log(f"SMTC 轮询异常: {e}")
            await asyncio.sleep(self.INTERVAL)

    @staticmethod
    def _is_ours(session) -> bool:
        """判断这条会话是不是我们自己发布的（打包 exe / python / 中文 exe 名）"""
        try:
            sid = (session.source_app_user_model_id or "").lower().strip()
            if not sid:
                return False
            if sid.startswith("python") or sid.startswith("islandsync") or sid.startswith("岛际通"):
                return True
            try:
                me = os.path.basename(sys.executable).lower()
                if me and sid == me:
                    return True
            except Exception:
                pass
            return False
        except Exception:
            return False

    async def _poll(self, session):
        props = await session.try_get_media_properties_async()
        if props is None:
            return
        title = props.title or ""
        if not title:
            return
        artist = props.artist or ""
        album = props.album_title or ""

        info = session.get_playback_info()
        playing = (info is not None and info.playback_status == PlaybackStatus.PLAYING)

        # 停止/关闭播放：不再算"在播"，回调一个空状态让上层的岛消失
        # （暂停仍保留岛，和手机上的媒体岛行为一致）
        status = info.playback_status if info is not None else None
        if status in (PlaybackStatus.STOPPED, PlaybackStatus.CLOSED):
            if self._last_key is not None:
                self._last_key = None
                self._last_pct = -1
                self._last_pos_ms = -1
                self._current = None
                self.on_change(None, None, None, 0, 0, False, None, None, 0)
            return

        app_id = ""
        try:
            app_id = session.source_app_user_model_id or ""
        except Exception:
            pass

        now_ms = int(time.time() * 1000)
        dur_ms = 0
        pos_ms = 0
        pos_at_ms = now_ms
        tl = session.get_timeline_properties()
        if tl is not None:
            try:
                end_ms = int(tl.end_time.total_seconds() * 1000)
                raw_pos_ms = int(tl.position.total_seconds() * 1000)
                if end_ms > 0 and 0 <= raw_pos_ms <= end_ms + 2000:
                    dur_ms = end_ms
                    pos_ms = raw_pos_ms
                    lu_ms = 0
                    try:
                        lu = getattr(tl, "last_updated_time", None)
                        if lu is not None and getattr(lu, "year", 0) >= 2000:
                            lu_ms = int(lu.timestamp() * 1000)
                    except Exception:
                        lu_ms = 0
                    # 有效时间轴：按 last_updated_time 外推，position 只在该时刻有效
                    if playing:
                        base_ms = lu_ms if 0 < lu_ms <= now_ms + 5000 else now_ms
                        pos_ms = min(dur_ms, raw_pos_ms + max(0, now_ms - base_ms))
                    # posAt 使用本次采样时刻，pos 是采样时刻的估算位置
                    pos_at_ms = now_ms
            except Exception:
                pass

        # 网易云 PC 3.x 的 SMTC 时间轴恒为 0：用只读 cloudmusic.elog 兜底
        if dur_ms <= 0 and self._is_netease(app_id):
            if self._netease is None:
                self._netease = NeteaseTimeline(self.on_log)
            det = self._netease.read(title=title, artist=artist)
            if det:
                dur_ms = det["dur_ms"]
                pos_ms = det["pos_ms"]
                pos_at_ms = det["pos_at_ms"]
                playing = bool(det["playing"])

        pct = (pos_ms * 100 // dur_ms) if dur_ms > 0 else 0
        key = (title, artist, playing, dur_ms)
        song_changed = (key != self._last_key)
        # 关键：不能只用整数百分比变化触发回调。
        # 长歌曲 1% 可持续数秒，必须让外推后的毫秒位置变化也触发更新，
        # 这样 PC 显示和 content.pos/posAt 才是连续推进的。
        pos_changed = (pos_ms != self._last_pos_ms and abs(pos_ms - self._last_pos_ms) >= 100)

        if song_changed or pct != self._last_pct or pos_changed:
            cover = await self._read_cover(props) if song_changed else None
            self._last_key = key
            self._last_pct = pct
            self._last_pos_ms = pos_ms
            self._current = {
                "title": title, "artist": artist, "album": album,
                "dur_ms": dur_ms, "pos_ms": pos_ms, "pos_at_ms": pos_at_ms,
                "playing": playing, "app_id": app_id, "cover": cover,
            }
            self.on_change(title, artist, album, dur_ms, pos_ms, playing, app_id, cover, pos_at_ms)

    @staticmethod
    def _is_netease(app_id) -> bool:
        sid = str(app_id or "").lower()
        return "cloudmusic" in sid or "netease" in sid

    async def _read_cover(self, props):
        try:
            ref = props.thumbnail
            if ref is None:
                return None
            stream = await ref.open_read_async()
            size = int(stream.size)
            if size <= 0 or size > 1024 * 1024:
                return None
            reader = DataReader(stream.get_input_stream_at(0))
            await reader.load_async(size)
            buf = bytearray(size)
            reader.read_bytes(buf)
            return bytes(buf)
        except Exception:
            return None

    # ---------------- 控制（同步接口，内部投递到 asyncio 线程） ----------------
    def control(self, action: str, args=None) -> bool:
        if self._loop is None or self._session is None:
            return False
        fut = asyncio.run_coroutine_threadsafe(self._control_async(action, args), self._loop)
        try:
            return bool(fut.result(timeout=3))
        except Exception:
            return False

    async def _control_async(self, action: str, args=None) -> bool:
        s = self._session
        if s is None:
            return False
        try:
            if action == "play":
                return bool(await s.try_play_async())
            if action == "pause":
                return bool(await s.try_pause_async())
            if action == "toggle":
                return bool(await s.try_toggle_play_pause_async())
            if action == "next":
                return bool(await s.try_skip_next_async())
            if action == "prev":
                return bool(await s.try_skip_previous_async())
            if action == "stop":
                return bool(await s.try_stop_async())
            if action == "seek":
                sec = float((args or {}).get("position", 0))
                return bool(await s.try_change_playback_position_async(datetime.timedelta(seconds=sec)))
        except Exception as e:
            self.on_log(f"control({action}) 失败: {e}")
        return False

    def current(self):
        return self._current


# ---------------- 自检 ----------------
if __name__ == "__main__":
    if not HAS_WINRT:
        print("缺少依赖：")
        print("  pip install winrt-runtime winrt-Windows.Media.Control winrt-Windows.Foundation "
              "winrt-Windows.Foundation.Collections winrt-Windows.Storage.Streams")
        raise SystemExit(1)

    def on_change(title, artist, album, dur, pos, playing, app, cover, pos_at=0):
        if title is None:
            print("[静默] 没有媒体在播")
            return
        cov = f"{len(cover)}B" if cover else "-"
        print(f"[{time.strftime('%H:%M:%S')}] {title} - {artist} | {pos//1000}/{dur//1000}s "
              f"| {'PLAYING' if playing else 'PAUSED'} | {app} | posAt={pos_at} | cover={cov}")

    w = SmtcWatcher(on_change=on_change, on_log=print)
    print("SMTC 监听中…（Ctrl+C 退出）")
    w.start()
    try:
        while True:
            time.sleep(1)
    except KeyboardInterrupt:
        w.stop()
