#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
SMTC 发布子进程：一个子进程 = 一个 MediaPlayer = 一条 Windows 媒体控件会话。

父进程（pc_music.py）通过 stdin/stdout 的 JSON 行跟它对话：
  父 → 子: {"cmd":"show","title":...,"artist":...,"playing":true,"cover_path":"..."}
  父 → 子: {"cmd":"clear"}  /  {"cmd":"quit"}
  子 → 父: {"event":"button","action":"next"}   ← 用户在 Win11 控件里点了按钮
  子 → 父: {"event":"log","msg":"..."}  /  {"event":"ready"}
"""

import base64
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from pc_smtc_out import SmtcPublisher  # noqa: E402

# Windows 管道默认走本地编码（GBK）→ 中文在父子进程间会乱码。
# 这里强制 stdin/stdout 用 UTF-8（父进程 Popen 也指定 encoding="utf-8"）。
if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stdin.reconfigure(encoding="utf-8", errors="replace")


def emit(obj):
    sys.stdout.write(json.dumps(obj, ensure_ascii=False) + "\n")
    sys.stdout.flush()


def set_process_name(app_id, display_name=None):
    """让 Windows 媒体控件里显示的名字不再是 python.exe（进程 AUMID）"""
    if not app_id:
        return
    try:
        import ctypes
        ctypes.windll.shell32.SetCurrentProcessExplicitAppUserModelID(app_id)
    except Exception as e:
        emit({"event": "log", "msg": f"AUMID 设置失败: {e}"})
    # 未注册的 AUMID 会被系统显示成"未知应用" → 注册显示名
    if display_name:
        try:
            import winreg
            key = winreg.CreateKeyEx(winreg.HKEY_CURRENT_USER,
                                     r"Software\Classes\AppUserModelId\\" + app_id,
                                     0, winreg.KEY_SET_VALUE)
            winreg.SetValueEx(key, "DisplayName", 0, winreg.REG_SZ, display_name)
            winreg.CloseKey(key)
        except Exception as e:
            emit({"event": "log", "msg": f"注册显示名失败: {e}"})


def main():
    app_id = sys.argv[1] if len(sys.argv) > 1 else None
    display_name = sys.argv[2] if len(sys.argv) > 2 else None
    set_process_name(app_id, display_name)
    pub = SmtcPublisher(
        on_button=lambda action: emit({"event": "button", "action": action}),
        on_log=lambda msg: emit({"event": "log", "msg": str(msg)}),
    )
    if not pub.start():
        emit({"event": "fatal", "msg": "publisher start failed"})
        return
    emit({"event": "ready"})

    for raw in sys.stdin:
        line = raw.strip()
        if not line:
            continue
        try:
            msg = json.loads(line)
        except Exception:
            continue
        cmd = msg.get("cmd")
        if cmd == "show":
            cover = None
            path = msg.get("cover_path")
            if path:
                try:
                    cover = open(path, "rb").read()
                except OSError:
                    cover = None
            pub.show(msg.get("title", ""), msg.get("artist", ""),
                     cover, bool(msg.get("playing", True)), msg.get("album"),
                     lyric=msg.get("lyric"))
        elif cmd == "clear":
            pub.clear()
        elif cmd == "quit":
            break


if __name__ == "__main__":
    main()
