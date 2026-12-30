#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
把「手机上的岛」发布到 Windows 11 的系统媒体控件（SMTC 发布端）。

和 pc_media.py（读取端）互补：
  pc_media.py      读系统会话 → 监听本机播放器（网易云等）
  pc_smtc_out.py   写系统会话 → 让 Windows 原生控件显示手机上的岛

做法：
  用一个 MediaPlayer 播放 0 音量的 1 秒静音循环（只是为了让 SMTC 会话存在），
  把 DisplayUpdater 的标题/歌手/封面设成手机岛的内容，
  并把 Windows 控件上的 播放/暂停/上一首/下一首 事件转成 ota 回调。

依赖（虚拟环境里装）：
  winrt-runtime winrt-Windows.Media.Control winrt-Windows.Media
  winrt-Windows.Media.Core winrt-Windows.Media.Playback
  winrt-Windows.Foundation winrt-Windows.Foundation.Collections
  winrt-Windows.Storage winrt-Windows.Storage.Streams
"""

import asyncio
import os
import time
import tempfile
import wave

try:
    from winrt.windows.media.playback import MediaPlayer
    from winrt.windows.media.core import MediaSource
    from winrt.windows.media import (
        MediaPlaybackStatus,
        MediaPlaybackType,
        SystemMediaTransportControlsButton as Button,
    )
    from winrt.windows.foundation import Uri
    from winrt.windows.storage.streams import (
        DataWriter,
        InMemoryRandomAccessStream,
        RandomAccessStreamReference,
    )
    HAS_WINRT = True
except Exception:
    HAS_WINRT = False

SILENCE = os.path.join(tempfile.gettempdir(), "islandsync_silence.wav")


def _ensure_silence():
    """1 秒 8kHz 单声道静音（16KB）"""
    if os.path.exists(SILENCE):
        return SILENCE
    w = wave.open(SILENCE, "wb")
    w.setnchannels(1)
    w.setsampwidth(2)
    w.setframerate(8000)
    w.writeframes(b"\x00\x00" * 8000)
    w.close()
    return SILENCE


async def _thumb_async(data: bytes):
    """cover bytes → RandomAccessStreamReference（给 DisplayUpdater 用）"""
    stream = InMemoryRandomAccessStream()
    writer = DataWriter(stream.get_output_stream_at(0))
    writer.write_bytes(data)
    await writer.store_async()
    writer.detach_stream()
    return RandomAccessStreamReference.create_from_stream(stream)


class SmtcPublisher:
    """对外接口：start() / show(title, artist, cover, playing) / clear()"""

    def __init__(self, on_button=None, on_log=None):
        self.on_button = on_button or (lambda action: None)
        self.on_log = on_log or (lambda msg: None)
        self._player = None
        self._smtc = None
        self._shown = False

    def start(self) -> bool:
        if not HAS_WINRT:
            self.on_log("SMTC 发布端不可用（缺 winrt 依赖）")
            return False
        try:
            self._player = MediaPlayer()
            self._player.source = MediaSource.create_from_uri(
                Uri("file:///" + _ensure_silence().replace("\\", "/")))
            self._player.is_looping_enabled = True
            self._player.volume = 0.0

            s = self._player.system_media_transport_controls
            self._smtc = s
            s.is_enabled = True
            s.is_play_enabled = True
            s.is_pause_enabled = True
            s.is_next_enabled = True
            s.is_previous_enabled = True
            s.is_stop_enabled = True
            s.add_button_pressed(self._pressed)

            # 静音循环播起来，SMTC 会话才会稳定出现在系统控件里
            self._player.play()
            # 会话打开需要一点时间：太早写元数据会被丢弃（实测 Win11 如此）
            time.sleep(0.6)
            # MediaPlayer 在 play() 时会把按钮使能重置成 false（上一首/下一首变灰）
            # → 必须在 play 之后再置一次
            self._assert_controls()
            return True
        except Exception as e:
            self.on_log(f"SMTC 发布端初始化失败: {e}")
            return False

    def _assert_controls(self):
        """让系统控件显示 ⏮ ⏯ ⏭ ⏹ 可用（play() 会把它们重置成 false）"""
        try:
            s = self._smtc
            if s is None:
                return
            s.is_play_enabled = True
            s.is_pause_enabled = True
            s.is_next_enabled = True
            s.is_previous_enabled = True
            s.is_stop_enabled = True
        except Exception as e:
            self.on_log(f"控件使能失败: {e}")

    def _pressed(self, sender, args):
        try:
            mapping = {
                Button.PLAY: "play",
                Button.PAUSE: "pause",
                Button.STOP: "stop",
                Button.NEXT: "next",
                Button.PREVIOUS: "prev",
            }
            action = mapping.get(args.button)
            if action:
                self.on_button(action)
        except Exception as e:
            self.on_log(f"SMTC 按钮事件失败: {e}")

    def show(self, title, artist, cover_bytes=None, playing=True, album=None, lyric=None):
        """把岛写进系统媒体控件。

        SMTC 没有独立歌词字段：有歌词行时放在第二行（artist 槽位），
        原歌手/设备信息保留到 album_title；没有歌词时保持原样。
        """
        if self._smtc is None:
            if not self.start():
                return
        try:
            du = self._smtc.display_updater
            du.type = MediaPlaybackType.MUSIC
            mp = du.music_properties
            mp.title = title or ""
            if lyric and str(lyric).strip():
                mp.artist = str(lyric).strip()
                mp.album_title = artist or album or "岛际通"
            else:
                mp.artist = artist or ""
                mp.album_title = album or "岛际通"
            if cover_bytes:
                try:
                    du.thumbnail = asyncio.run(_thumb_async(cover_bytes))
                except Exception as e:
                    self.on_log(f"封面发布失败: {e}")
            else:
                # 换歌后新 eid 的封面还没到：不要把上一首的封面留在系统控件里
                try:
                    du.thumbnail = None
                except Exception:
                    pass
            du.update()
            self._smtc.playback_status = (
                MediaPlaybackStatus.PLAYING if playing else MediaPlaybackStatus.PAUSED)
            self._assert_controls()
            self._shown = True
        except Exception as e:
            self.on_log(f"SMTC 更新失败: {e}")

    def clear(self):
        """没有手机岛了：撤掉系统控件里的条目"""
        if self._smtc is None or not self._shown:
            return
        try:
            self._smtc.display_updater.clear_all()
            self._smtc.is_enabled = False
            self._player.pause()
            self._shown = False
        except Exception as e:
            self.on_log(f"SMTC 清除失败: {e}")

