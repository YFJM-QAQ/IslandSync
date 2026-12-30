#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
每个岛一个 SMTC 发布子进程（一个子进程 = 一条系统媒体控件会话）。

为什么用子进程：同一个进程里多个 MediaPlayer/WinRT 会话会把 Windows 的
媒体控件搞崩（实测 0xCFFFFFFF）。放到子进程里各管各的，互不影响。
"""

import json
import os
import subprocess
import sys
import threading
import time

WORKER = os.path.join(os.path.dirname(os.path.abspath(__file__)), "smtc_worker.py")


class SessionWorker:
    """一个子进程 = 一条 SMTC 会话"""

    def __init__(self, on_button=None, on_log=None, app_id=None, display_name=None):
        self.on_button = on_button or (lambda action: None)
        self.on_log = on_log or (lambda msg: None)
        self.app_id = app_id      # Windows 媒体控件里的进程 AUMID
        self.display_name = display_name  # 注册表里的显示名
        self.proc = None
        self._ready = threading.Event()
        self._lock = threading.Lock()
        self._dead = False

    # ---------- 生命周期 ----------
    def start(self):
        if getattr(sys, "frozen", False):
            args = [sys.executable, "--smtc-worker"]
        else:
            args = [sys.executable, WORKER]
        if self.app_id:
            args.append(self.app_id)
            args.append(self.display_name or "")
        self.proc = subprocess.Popen(
            args,
            stdin=subprocess.PIPE, stdout=subprocess.PIPE,
            text=True, encoding="utf-8", bufsize=1,
        )
        threading.Thread(target=self._read_loop, daemon=True).start()
        # 等子进程 ready（最多 3 秒）
        self._ready.wait(3.0)

    def _read_loop(self):
        try:
            for line in self.proc.stdout:
                line = line.strip()
                if not line:
                    continue
                try:
                    ev = json.loads(line)
                except Exception:
                    continue
                kind = ev.get("event")
                if kind == "ready":
                    self._ready.set()
                elif kind == "button":
                    self.on_button(ev.get("action", ""))
                elif kind == "log":
                    self.on_log(ev.get("msg", ""))
                elif kind == "fatal":
                    self.on_log(ev.get("msg", "worker fatal"))
        except Exception:
            pass
        self._dead = True
        self._ready.set()

    # ---------- 指令 ----------
    def _send(self, obj):
        with self._lock:
            if self._dead or self.proc is None or self.proc.poll() is not None:
                return False
            try:
                self.proc.stdin.write(json.dumps(obj, ensure_ascii=False) + "\n")
                self.proc.stdin.flush()
                return True
            except Exception as e:
                self.on_log(f"worker 写入失败: {e}")
                return False

    def show(self, title, artist, playing, cover_path=None, album=None, lyric=None):
        return self._send({"cmd": "show", "title": title, "artist": artist,
                           "playing": bool(playing), "cover_path": cover_path,
                           "album": album, "lyric": lyric})

    def clear(self):
        return self._send({"cmd": "clear"})

    def stop(self):
        self._send({"cmd": "quit"})
        time.sleep(0.05)
        try:
            if self.proc and self.proc.poll() is None:
                self.proc.terminate()
        except Exception:
            pass
        self._dead = True
