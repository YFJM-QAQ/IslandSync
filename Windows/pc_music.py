#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
岛际通 · PC 端（自动监听系统媒体）

数据源：Windows 11 的 SMTC（GlobalSystemMediaTransportControlsSessionManager）
  —— 网易云 / QQ音乐 / 酷狗 / 酷我 / Spotify / Apple Music / Chrome / Edge / VLC …
     只要播放器向系统汇报媒体，就会自动被发现，不需要逐个适配。

界面与手机端当前版本对齐：
  - 底部胶囊导航：同步 | 连接 | 设置
  - 同步页：本机（通知/采集/组播三个开关）、在线设备、电脑正在播放、收到的岛
  - 连接页：搜索同网段设备并配对
  - 设置页：SMTC 状态、运行状态、高级选项（组播地址/超时/发包间隔）、开发者调试、日志
  - 设置持久化到 ~/.islandsync_pc.json

用法：
  python pc_music.py
"""

import os
import platform
import queue
import socket
import sys
import tempfile
import time
import tkinter as tk
from tkinter import colorchooser, messagebox, simpledialog, ttk

from pc_island import IslandSyncPC, load_pc_settings, valid_multicast, current_position_ms, format_progress_ms
import pc_lyrics
from pc_media import SmtcWatcher, HAS_WINRT
from pc_names import display_name
from pc_pairing import PairingWindow
from pc_lyrics_window import (
    LyricsWindow, load_config as load_lyric_config,
    save_config as save_lyric_config, normalize_config as normalize_lyric_config,
    theme_color_from_cover,
)
from pc_smtc_workers import SessionWorker

# ---------------- 外观常量（Miuix 浅色风格） ----------------
BG = "#F2F2F7"
CARD = "#FFFFFF"
TEXT = "#141414"
SUBTEXT = "#8A8A8E"
HINT = "#999999"
ACCENT = "#0A59F7"
GREEN = "#4CAF50"
AMBER = "#FFB300"
RED = "#E53935"
TRACK_OFF = "#D9D9DE"
FONT = "Microsoft YaHei UI"


def font(size=10, bold=False):
    return (FONT, size, "bold" if bold else "normal")


def age_text(seconds):
    ms = max(0, int(seconds * 1000))
    if ms < 6000:
        return "刚刚"
    if ms < 60_000:
        return f"{ms // 1000} 秒前"
    if ms < 3_600_000:
        return f"{ms // 60_000} 分钟前"
    return f"{ms // 3_600_000} 小时前"


def platform_line():
    if os.name == "nt":
        try:
            v = sys.getwindowsversion()
            name = "11" if v.build >= 22000 else "10"
            return f"Windows {name} · Build {v.build}"
        except Exception:
            pass
    return f"{platform.system()} {platform.release()}".strip()


class ToggleSwitch(tk.Canvas):
    """手机同款小开关：46x26，打开蓝色、关闭灰色。"""

    def __init__(self, parent, variable, command=None, bg=CARD):
        super().__init__(parent, width=46, height=26, bg=bg,
                         highlightthickness=0, cursor="hand2")
        self.var = variable
        self.command = command
        self.bind("<Button-1>", self._toggle)
        self.var.trace_add("write", lambda *_: self._draw())
        self._draw()

    def _toggle(self, _event=None):
        self.var.set(not self.var.get())
        if self.command is not None:
            self.command()

    def _draw(self):
        self.delete("all")
        on = bool(self.var.get())
        track = ACCENT if on else TRACK_OFF
        self.create_oval(0, 0, 26, 26, fill=track, outline=track)
        self.create_oval(20, 0, 46, 26, fill=track, outline=track)
        self.create_rectangle(13, 0, 33, 26, fill=track, outline=track)
        x = 22 if on else 2
        self.create_oval(x, 2, x + 22, 24, fill="#FFFFFF", outline="#FFFFFF")


class BottomPill(tk.Canvas):
    """底部胶囊导航：同步 | 连接 | 设置。"""

    LABELS = ("同步", "连接", "设置")

    def __init__(self, parent, on_select):
        super().__init__(parent, height=64, bg=BG, highlightthickness=0, cursor="hand2")
        self.on_select = on_select
        self.selected = 0
        self.bind("<Button-1>", self._click)
        self.bind("<Configure>", lambda _e: self._draw())
        self._draw()

    def set_selected(self, idx):
        self.selected = idx
        self._draw()

    def _cell_index(self, x):
        w = self.winfo_width()
        x0, x1 = 26, w - 26
        cw = (x1 - x0) / 3.0
        if x < x0 + cw:
            return 0
        if x < x0 + 2 * cw:
            return 1
        return 2

    def _click(self, event):
        self.on_select(self._cell_index(event.x))

    def _rounded(self, x0, y0, x1, y1, fill):
        r = (y1 - y0) / 2
        self.create_oval(x0, y0, x0 + 2 * r, y1, fill=fill, outline=fill)
        self.create_oval(x1 - 2 * r, y0, x1, y1, fill=fill, outline=fill)
        self.create_rectangle(x0 + r, y0, x1 - r, y1, fill=fill, outline=fill)

    def _draw(self):
        self.delete("all")
        w = self.winfo_width()
        if w < 100:
            return
        x0, x1 = 26, w - 26
        y0, y1 = 10, 54
        self._rounded(x0, y0, x1, y1, "#EDEDF2")
        cw = (x1 - x0) / 3.0
        for i in (1, 2):
            dx = x0 + cw * i
            self.create_line(dx, y0, dx, y1, fill="#D9D9DE")
        sel = max(0, min(2, int(self.selected)))
        self._rounded(x0 + cw * sel + 4, y0 + 4, x0 + cw * (sel + 1) - 4, y1 - 4, "#FFFFFF")
        cy = (y0 + y1) / 2
        for i, label in enumerate(self.LABELS):
            self.create_text(x0 + cw * (i + 0.5), cy, text=label,
                             font=font(11, sel == i),
                             fill=TEXT if sel == i else SUBTEXT)


class ScrollPage(tk.Frame):
    """可纵向滚动的页面容器（和手机端页面一样可滚动）。"""

    def __init__(self, parent):
        super().__init__(parent, bg=BG)
        self.canvas = tk.Canvas(self, bg=BG, highlightthickness=0)
        self.vbar = ttk.Scrollbar(self, orient="vertical", command=self.canvas.yview)
        self.inner = tk.Frame(self.canvas, bg=BG)
        self._win = self.canvas.create_window((0, 0), window=self.inner, anchor="nw")
        self.canvas.configure(yscrollcommand=self.vbar.set)
        self.canvas.pack(side="left", fill="both", expand=True)
        self.vbar.pack(side="right", fill="y")
        self.inner.bind("<Configure>",
                        lambda _e: self.canvas.configure(scrollregion=self.canvas.bbox("all")))
        self.canvas.bind("<Configure>",
                         lambda e: self.canvas.itemconfigure(self._win, width=e.width))
        self.canvas.bind("<MouseWheel>", self._on_wheel)
        self.inner.bind("<MouseWheel>", self._on_wheel)
        self.bind("<Enter>", self._bind_wheel)
        self.bind("<Leave>", self._unbind_wheel)

    def _bind_wheel(self, _event=None):
        self.canvas.bind_all("<MouseWheel>", self._on_wheel)

    def _unbind_wheel(self, _event=None):
        self.canvas.unbind_all("<MouseWheel>")

    def _on_wheel(self, event):
        self.canvas.yview_scroll(int(-event.delta / 120), "units")


def make_head(parent, page):
    tk.Label(parent, text="岛际通", bg=BG, fg=TEXT,
             font=font(20, True), anchor="w").pack(fill="x", padx=18, pady=(14, 0))
    tk.Label(parent, text=f"{page} · 协议 2.0", bg=BG, fg=SUBTEXT,
             font=font(9), anchor="w").pack(fill="x", padx=18, pady=(2, 10))


def section_title(parent, text):
    tk.Label(parent, text=text, bg=BG, fg="#6B6B70", font=font(9, True),
             anchor="w").pack(fill="x", padx=18, pady=(2, 4))


def make_card(parent):
    card = tk.Frame(parent, bg=CARD, highlightbackground="#E5E5EA", highlightthickness=1)
    card.pack(fill="x", padx=16, pady=(0, 12))
    body = tk.Frame(card, bg=CARD)
    body.pack(fill="both", expand=True, padx=14, pady=10)
    return card, body


def flat_button(parent, text, command, fg=TEXT, bg="#EEF2FB"):
    return tk.Button(parent, text=text, command=command, bg=bg, fg=fg,
                     activebackground="#DCE7FA", activeforeground=fg,
                     relief="flat", bd=0, highlightthickness=0,
                     cursor="hand2", font=font(10), pady=7)


class MusicPCUI:
    def __init__(self, root):
        self.root = root
        root.title("岛际通 · PC 端")
        root.geometry("900x900")
        root.minsize(760, 600)
        root.configure(bg=BG)
        try:
            base = getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(__file__)))
            icon_path = os.path.join(base, "icon.ico")
            if os.path.exists(icon_path):
                root.iconbitmap(icon_path)
        except Exception:
            pass

        self.q = queue.Queue()
        self.settings = load_pc_settings()
        self.client = IslandSyncPC(name=socket.gethostname() or "我的电脑",
                                   on_event=self._post, settings=self.settings)
        self.watcher = None

        # 每个收到的岛 → 一个 SMTC 子进程会话（Win11 媒体控件里并列显示）
        self._workers = {}
        self._worker_sigs = {}

        self.selected = None
        self._last_refresh = 0.0
        self._last_live_refresh = 0.0
        self.log_open = False
        self.lyrics_window = None
        self._last_lyric_key = None
        self._shutting_down = False

        self.notify_on = tk.BooleanVar(value=bool(self.settings.get("notify_on", True)))
        self.collect_on = tk.BooleanVar(value=bool(self.settings.get("collect_on", True)))
        self.multicast_on = tk.BooleanVar(value=bool(self.settings.get("multicast_on", True)))
        self.lyrics_on = tk.BooleanVar(value=bool(self.settings.get("lyrics_on", False)))
        self.lyric_config = load_lyric_config()
        self.lyric_transparent = tk.BooleanVar(value=bool(self.lyric_config.get("transparent", True)))
        self.lyrics_locked = tk.BooleanVar(value=bool(self.lyric_config.get("locked", False)))
        self.lyric_sync_theme = tk.BooleanVar(value=bool(self.lyric_config.get("sync_theme", True)))
        self.lyric_controls = {}
        self._lyric_theme_cache = {}
        self.advanced_on = tk.BooleanVar(value=bool(self.settings.get("advanced_on", False)))
        self.dev_on = tk.BooleanVar(value=bool(self.settings.get("dev_on", False)))

        self.page_sync = ScrollPage(root)
        self.page_connect = ScrollPage(root)
        self.page_settings = ScrollPage(root)
        self.pairing_window = None
        self._build_sync_page()
        self._build_connect_page()
        self._build_settings_page()
        self.nav = BottomPill(root, on_select=self.show_page)
        self.nav.pack(side="bottom", fill="x", padx=24, pady=(4, 10))
        self.show_page(0)

        if self.collect_on.get():
            self._start_watcher()
        else:
            self.cur_var.set("（采集已关闭）")

        self._update_advanced_labels()
        self._update_checks()
        self._refresh()
        self._sync_lyrics_window()

        self.root.protocol("WM_DELETE_WINDOW", self.shutdown)
        self.root.after(250, self._pump)

    # ---------------- 页面 ----------------
    def show_page(self, idx):
        for page in (self.page_sync, self.page_connect, self.page_settings):
            page.pack_forget()
        target = (self.page_sync, self.page_connect, self.page_settings)[max(0, min(2, int(idx)))]
        target.pack(side="top", fill="both", expand=True)
        self.nav.set_selected(idx)

    def _build_sync_page(self):
        p = self.page_sync.inner
        make_head(p, "同步")

        section_title(p, "本机")
        _, body = make_card(p)
        top = tk.Frame(body, bg=CARD)
        top.pack(fill="x")
        left = tk.Frame(top, bg=CARD)
        left.pack(side="left", fill="x", expand=True)
        tk.Label(left, text=socket.gethostname() or "我的电脑", bg=CARD, fg=TEXT,
                 font=font(12, True), anchor="w").pack(anchor="w")
        tk.Label(left, text=self.client.model, bg=CARD, fg=SUBTEXT,
                 font=font(9), anchor="w").pack(anchor="w", pady=(1, 0))
        tk.Label(top, text="● 运行中", bg=CARD, fg=GREEN,
                 font=font(9)).pack(side="right", anchor="n")
        tk.Frame(body, bg="#F0F0F2", height=1).pack(fill="x", pady=10)
        self._switch_row(body, "通知开关", "关闭后本机不显示岛", self.notify_on, self._on_notify_change)
        self._switch_row(body, "采集开关", "关闭后停止采集本机媒体", self.collect_on, self._on_collect_change)
        self._switch_row(body, "组播开关", "关闭后不再和其它设备收发同步数据",
                          self.multicast_on, self._on_multicast_change)

        section_title(p, "在线设备")
        _, body = make_card(p)
        self.peer_tree = ttk.Treeview(body, columns=("dot", "name", "detail"),
                                      show="", height=3)
        self.peer_tree.column("dot", width=26, anchor="center", stretch=False)
        self.peer_tree.column("name", width=240, anchor="w")
        self.peer_tree.column("detail", width=430, anchor="w")
        self.peer_tree.tag_configure("offline", foreground=SUBTEXT)
        self.peer_tree.configure(style="Island.Treeview")
        self.peer_empty = tk.Label(body, text="还没发现其它设备\n同一 WiFi 下打开另一台即可自动发现",
                                   bg=CARD, fg=SUBTEXT, font=font(9), justify="left")
        self.peer_tree.pack(fill="x")

        section_title(p, "电脑正在播放")
        _, body = make_card(p)
        init_current = "（没有媒体在播）" if HAS_WINRT else "未安装 winrt 依赖，SMTC 不可用"
        self.cur_var = tk.StringVar(value=init_current)
        tk.Label(body, textvariable=self.cur_var, bg=CARD, fg=SUBTEXT,
                 font=font(9), justify="left", anchor="w").pack(fill="x")
        ctl = tk.Frame(body, bg=CARD)
        ctl.pack(fill="x", pady=(8, 0))
        for txt, act in (("⏮", "prev"), ("⏯", "toggle"), ("⏭", "next"), ("⏹", "stop")):
            tk.Button(ctl, text=txt, width=4, command=lambda a=act: self.local_control(a),
                      bg="#F2F2F7", relief="flat", bd=0, cursor="hand2",
                      font=font(10), pady=5).pack(side="left", padx=2)
        tk.Button(ctl, text="发布测试岛", command=self.demo_publish,
                  bg="#F2F2F7", relief="flat", bd=0, cursor="hand2",
                  font=font(9), padx=10, pady=5).pack(side="right")

        section_title(p, "收到的岛")
        _, body = make_card(p)
        remote = tk.Frame(body, bg=CARD)
        remote.pack(fill="x")
        cols = ("model", "title", "artist", "progress", "playing")
        self.tree = ttk.Treeview(remote, columns=cols, show="headings", height=5)
        for c, w, t in zip(cols, (130, 180, 120, 105, 70),
                           ("设备", "歌名", "歌手", "进度", "播放")):
            self.tree.heading(c, text=t)
            self.tree.column(c, width=w, anchor="w")
        self.tree.configure(style="Island.Treeview")
        self.tree.pack(fill="x")
        self.tree.bind("<<TreeviewSelect>>", self.on_select)
        ctl = tk.Frame(body, bg=CARD)
        ctl.pack(fill="x", pady=(8, 0))
        for label, act in (("⏮", "prev"), ("⏯", "toggle"), ("⏭", "next"),
                           ("退出岛", "dismiss")):
            tk.Button(ctl, text=label, width=6, command=lambda a=act: self.send_ota(a),
                      bg="#F2F2F7", relief="flat", bd=0, cursor="hand2",
                      font=font(9), pady=5).pack(side="left", padx=2)

    def _switch_row(self, parent, title, desc, var, command):
        row = tk.Frame(parent, bg=CARD)
        row.pack(fill="x", pady=(2, 4))
        left = tk.Frame(row, bg=CARD)
        left.pack(side="left", fill="x", expand=True)
        tk.Label(left, text=title, bg=CARD, fg=TEXT, font=font(10, True),
                 anchor="w").pack(anchor="w")
        tk.Label(left, text=desc, bg=CARD, fg=HINT, font=font(8),
                 anchor="w").pack(anchor="w")
        ToggleSwitch(row, var, command, bg=CARD).pack(side="right", padx=(8, 0))

    def _build_connect_page(self):
        p = self.page_connect.inner
        make_head(p, "连接")
        section_title(p, "设备配对")
        _, body = make_card(p)
        tk.Label(
            body,
            text="同一 Wi-Fi 下，另一台设备也打开“连接”页 →“搜索设备 / 配对”，\n核对两台设备显示的 6 位验证码后分别确认。",
            bg=CARD, fg=SUBTEXT, font=font(9), justify="left", anchor="w",
        ).pack(fill="x")
        tk.Button(
            body, text="搜索设备 / 配对", command=self.open_pairing,
            bg="#0A59F7", fg="white", activebackground="#0A59F7", activeforeground="white",
            relief="flat", bd=0, cursor="hand2", font=font(10), pady=8,
        ).pack(fill="x", pady=(12, 0))

        section_title(p, "目前房间内设备")
        _, body = make_card(p)
        self.room_state_var = tk.StringVar(value="")
        tk.Label(body, textvariable=self.room_state_var, bg=CARD, fg=SUBTEXT,
                 font=font(9), anchor="w").pack(fill="x", pady=(0, 6))
        self.room_tree = ttk.Treeview(body, columns=("dot", "name", "detail"), show="", height=3)
        self.room_tree.column("dot", width=26, anchor="center", stretch=False)
        self.room_tree.column("name", width=240, anchor="w")
        self.room_tree.column("detail", width=430, anchor="w")
        self.room_tree.tag_configure("offline", foreground=SUBTEXT)
        self.room_tree.configure(style="Island.Treeview")
        self.room_tree.pack(fill="x")
        self.clear_room_btn = flat_button(body, "清空房间", self.clear_room)
        self.clear_room_btn.pack(fill="x", pady=(10, 0))

    def _build_settings_page(self):
        p = self.page_settings.inner
        make_head(p, "设置")

        # 顶部状态（相当于手机端「系统版本 / 支持等级」）
        badge_row = tk.Frame(p, bg=BG)
        badge_row.pack(fill="x", padx=18, pady=(0, 12))
        ok = HAS_WINRT
        color = GREEN if ok else RED
        pill_bg = "#E8F5E9" if ok else "#FDECEA"
        pill = tk.Frame(badge_row, bg=pill_bg, highlightbackground=color,
                        highlightthickness=1)
        pill.pack(side="left")
        tk.Label(pill, text=("● SMTC 可用" if ok else "● SMTC 不可用"),
                 bg=pill_bg, fg=color, font=font(8, True)).pack(padx=9, pady=3)
        tk.Label(badge_row, text=platform_line(), bg=BG, fg=SUBTEXT,
                 font=font(9)).pack(side="left", padx=(9, 0))

        section_title(p, "状态")
        _, body = make_card(p)
        self.check_labels = {}
        self.check_texts = {
            "winrt": "WinRT 依赖可用",
            "watcher": "SMTC 监听运行中",
            "multicast": "组播通道开启",
            "notify": "Win11 媒体控件输出开启",
        }
        for key, text in self.check_texts.items():
            lbl = tk.Label(body, text="● " + text, bg=CARD, fg=GREEN,
                           font=font(9), anchor="w")
            lbl.pack(anchor="w", pady=1)
            self.check_labels[key] = lbl

        section_title(p, "桌面歌词")
        _, body = make_card(p)
        self._switch_row(body, "屏幕歌词", "在桌面上置顶显示当前歌词；开启后下方展开歌词设置",
                          self.lyrics_on, self._on_lyrics_change)
        self.lyrics_panel = tk.Frame(body, bg=CARD)
        self._build_lyric_controls(self.lyrics_panel)
        if self.lyrics_on.get():
            self.lyrics_panel.pack(fill="x", pady=(6, 0))

        section_title(p, "高级")
        _, body = make_card(p)
        row = tk.Frame(body, bg=CARD)
        row.pack(fill="x")
        tk.Label(row, text="高级选项", bg=CARD, fg=TEXT,
                 font=font(10, True)).pack(side="left")
        ToggleSwitch(row, self.advanced_on, self._on_advanced_change,
                     bg=CARD).pack(side="right")
        self.adv_box = tk.Frame(body, bg=CARD)
        self.adv_btns = {}
        for key, cmd in (("group", self._edit_group),
                         ("timeout", self._edit_timeout),
                         ("interval", self._edit_interval)):
            btn = flat_button(self.adv_box, "", cmd)
            btn.pack(fill="x", pady=3)
            self.adv_btns[key] = btn
        if self.advanced_on.get():
            self.adv_box.pack(fill="x", pady=(6, 0))

        section_title(p, "开发者")
        _, body = make_card(p)
        row = tk.Frame(body, bg=CARD)
        row.pack(fill="x")
        tk.Label(row, text="开发者调试选项", bg=CARD, fg=TEXT,
                 font=font(10, True)).pack(side="left")
        ToggleSwitch(row, self.dev_on, self._on_dev_change, bg=CARD).pack(side="right")
        self.dev_box = tk.Frame(body, bg=CARD)
        for text, cmd in (("发布测试岛", self.demo_publish),
                          ("立即广播 all", self._dev_broadcast_all),
                          ("清空远程岛", self._dev_clear_remote),
                          ("重启组播", self._dev_restart_network)):
            flat_button(self.dev_box, text, cmd).pack(fill="x", pady=3)
        if self.dev_on.get():
            self.dev_box.pack(fill="x", pady=(6, 0))

        self.log_btn = flat_button(p, "日志 ▸", self._toggle_log, bg=CARD)
        self.log_btn.pack(fill="x", padx=16, pady=(0, 10))
        self.log_frame = tk.Frame(p, bg=CARD, highlightbackground="#E5E5EA",
                                  highlightthickness=1)
        self.log_text = tk.Text(self.log_frame, height=9, state="disabled",
                                bg=CARD, fg=TEXT, relief="flat", bd=0,
                                font=("Consolas", 9), wrap="word")
        log_bar = ttk.Scrollbar(self.log_frame, orient="vertical",
                                command=self.log_text.yview)
        self.log_text.configure(yscrollcommand=log_bar.set)
        self.log_text.pack(side="left", fill="both", expand=True, padx=6, pady=6)
        log_bar.pack(side="right", fill="y")

    # ---------------- 开关 ----------------
    def _save(self):
        self.client.save_settings()

    # ---------------- 桌面歌词 ----------------
    def _build_lyric_controls(self, parent):
        self._switch_row(parent, "锁定歌词", "锁定后不可拖动、不可滚轮调字号，鼠标点击可穿透",
                         self.lyrics_locked, self._on_lyric_lock_change)
        self._switch_row(parent, "跟随主题色", "当前行跟随当前歌曲封面主题色，下一行同色淡显；关闭后可自定义颜色",
                         self.lyric_sync_theme, self._on_lyric_sync_theme_change)
        self._switch_row(parent, "背景透明", "只显示文字；关闭后使用深色背景并应用不透明度",
                         self.lyric_transparent, self._on_lyric_transparent_change)
        for key, title in (("font_size", "字号"), ("stroke_width", "描边粗细"), ("alpha", "不透明度")):
            row = tk.Frame(parent, bg=CARD)
            row.pack(fill="x", pady=(4, 0))
            tk.Label(row, text=title, bg=CARD, fg=TEXT, font=font(9), anchor="w").pack(side="left")
            plus = tk.Button(row, text="+", width=3, command=lambda k=key: self._change_lyric_value(k, 1),
                             bg="#F2F2F7", relief="flat", bd=0, cursor="hand2", font=font(9), pady=2)
            plus.pack(side="right")
            minus = tk.Button(row, text="−", width=3, command=lambda k=key: self._change_lyric_value(k, -1),
                              bg="#F2F2F7", relief="flat", bd=0, cursor="hand2", font=font(9), pady=2)
            minus.pack(side="right", padx=(4, 0))
            value = tk.Label(row, text="", bg=CARD, fg=SUBTEXT, font=font(9), width=8, anchor="e")
            value.pack(side="right", padx=(0, 4))
            self.lyric_controls[key] = value
        self.lyric_current_btn = flat_button(parent, "", lambda: self._pick_lyric_color("current_color"),
                                              bg="#F2F2F7")
        self.lyric_current_btn.pack(fill="x", pady=(8, 0))
        self.lyric_next_btn = flat_button(parent, "", lambda: self._pick_lyric_color("next_color"),
                                          bg="#F2F2F7")
        self.lyric_next_btn.pack(fill="x", pady=(4, 0))
        self._refresh_lyric_controls()

    def _refresh_lyric_controls(self):
        cfg = self.lyric_config
        self.lyrics_locked.set(bool(cfg.get("locked", False)))
        self.lyric_transparent.set(bool(cfg.get("transparent", True)))
        self.lyric_sync_theme.set(bool(cfg.get("sync_theme", True)))
        for key, label in getattr(self, "lyric_controls", {}).items():
            if key == "font_size":
                label.configure(text=f"{int(cfg['font_size'])} px")
            elif key == "stroke_width":
                label.configure(text=f"{int(cfg['stroke_width'])}")
            elif key == "alpha":
                label.configure(text=f"{int(round(float(cfg['alpha']) * 100))}%")
        sync_theme = bool(cfg.get("sync_theme", True))
        if hasattr(self, "lyric_current_btn"):
            self.lyric_current_btn.configure(
                text="当前行颜色：跟随主题色" if sync_theme else f"当前行颜色：{cfg['current_color']}",
                state="disabled" if sync_theme else "normal",
            )
        if hasattr(self, "lyric_next_btn"):
            self.lyric_next_btn.configure(
                text="下一行颜色：同色淡显" if sync_theme else f"下一行颜色：{cfg['next_color']}",
                state="disabled" if sync_theme else "normal",
            )

    def _sync_lyrics_panel_visibility(self):
        if self.lyrics_on.get():
            if not self.lyrics_panel.winfo_manager():
                self.lyrics_panel.pack(fill="x", pady=(6, 0))
            self._refresh_lyric_controls()
        else:
            self.lyrics_panel.pack_forget()

    def _on_lyric_sync_theme_change(self):
        self._apply_lyric_style(sync_theme=bool(self.lyric_sync_theme.get()))

    def _on_lyric_style_changed(self):
        self._refresh_lyric_controls()

    def _apply_lyric_style(self, **changes):
        self.lyric_config.update(changes)
        normalize_lyric_config(self.lyric_config)
        save_lyric_config(self.lyric_config)
        w = self.lyrics_window
        if w is not None and w.is_alive():
            keys = ("transparent", "alpha", "font_size", "current_color",
                    "next_color", "stroke_width", "locked", "sync_theme")
            w.update_config(**{k: self.lyric_config[k] for k in keys})
            self._update_lyrics_window(force=True)
        self._refresh_lyric_controls()

    def _on_lyric_lock_change(self):
        locked = bool(self.lyrics_locked.get())
        self._apply_lyric_style(locked=locked)
        self._log("屏幕歌词锁定：" + ("开" if locked else "关"))

    def _on_lyric_transparent_change(self):
        self._apply_lyric_style(transparent=bool(self.lyric_transparent.get()))

    def _change_lyric_value(self, key, direction):
        cfg = self.lyric_config
        if key == "font_size":
            self._apply_lyric_style(font_size=int(cfg["font_size"]) + 2 * direction)
        elif key == "stroke_width":
            self._apply_lyric_style(stroke_width=int(cfg["stroke_width"]) + direction)
        elif key == "alpha":
            changes = {"alpha": round(float(cfg["alpha"]) + 0.1 * direction, 2)}
            if cfg.get("transparent"):
                changes["transparent"] = False
            self._apply_lyric_style(**changes)

    def _pick_lyric_color(self, key):
        title = "选当前行颜色" if key == "current_color" else "选下一行颜色"
        _rgb, hex_color = colorchooser.askcolor(color=self.lyric_config.get(key), title=title, parent=self.root)
        if hex_color:
            self._apply_lyric_style(**{key: hex_color})

    def _on_lyrics_change(self):
        on = bool(self.lyrics_on.get())
        self.settings["lyrics_on"] = on
        self._save()
        if on:
            self._sync_lyrics_window()
            self._log("屏幕歌词：开")
        else:
            w = self.lyrics_window
            self.lyrics_window = None
            if w is not None:
                try:
                    w.close()
                except Exception:
                    pass
            self._log("屏幕歌词：关")
        self._sync_lyrics_panel_visibility()

    def _on_lyrics_closed(self):
        self.lyrics_window = None
        if self._shutting_down:
            return
        self.lyrics_on.set(False)
        self.settings["lyrics_on"] = False
        self._save()
        self._sync_lyrics_panel_visibility()
        self._log("屏幕歌词：关")

    def _sync_lyrics_window(self):
        if self.lyrics_on.get():
            if self.lyrics_window is None or not self.lyrics_window.is_alive():
                try:
                    self.lyrics_window = LyricsWindow(
                        self.root, on_close=self._on_lyrics_closed,
                        config=self.lyric_config, on_change=self._on_lyric_style_changed,
                    )
                except Exception as exc:
                    self.lyrics_window = None
                    self.lyrics_on.set(False)
                    self.settings["lyrics_on"] = False
                    self._save()
                    self._log(f"屏幕歌词启动失败: {exc}")
                    return
                self._last_lyric_key = None
            self._update_lyrics_window()
        else:
            w = self.lyrics_window
            self.lyrics_window = None
            if w is not None:
                try:
                    w.close()
                except Exception:
                    pass

    def _desktop_lyric_content(self):
        """返回 (content, cover_bytes)。优先级：选中岛 > 本机播放 > 远端播放 > 本机 > 任意远端。"""
        c = self.client
        sel = self.selected
        if sel and ":" in sel:
            model, eid = sel.split(":", 1)
            isl = c.objects.get(model, {}).get(eid)
            if isl is not None and isinstance(isl.content, dict):
                return isl.content, c.covers.get(sel)
        local_cover = getattr(c, "my_cover_bytes", None)
        local = c.my_content
        if isinstance(local, dict) and local.get("title") and bool(local.get("playing", True)):
            return local, local_cover
        remotes = []
        for model, part in c.objects.items():
            if model == c.model:
                continue
            for eid, isl in part.items():
                if isinstance(isl.content, dict) and isl.content.get("title"):
                    iid = f"{model}:{eid}"
                    remotes.append((isl.content, c.covers.get(iid)))
        for ct, cover in remotes:
            if bool(ct.get("playing", True)):
                return ct, cover
        if isinstance(local, dict) and local.get("title"):
            return local, local_cover
        return remotes[0] if remotes else (None, None)

    def _lyric_theme_for_cover(self, cover):
        if not cover:
            return None
        key = (len(cover), hash(cover))
        if key in self._lyric_theme_cache:
            return self._lyric_theme_cache[key]
        color = theme_color_from_cover(cover)
        if len(self._lyric_theme_cache) > 64:
            self._lyric_theme_cache.clear()
        self._lyric_theme_cache[key] = color
        return color

    def _update_lyrics_window(self, force=False):
        w = self.lyrics_window
        if w is None or not w.is_alive():
            return
        content, cover = self._desktop_lyric_content()
        if content is None:
            current, upcoming = "等待播放", ""
        else:
            try:
                pos_ms = int(current_position_ms(content, int(time.time() * 1000)))
            except Exception:
                pos_ms = 0
            try:
                current, upcoming = pc_lyrics.lines_for_content(content, pos_ms)
            except Exception:
                current, upcoming = "暂无歌词", ""
        try:
            w.set_theme_color(self._lyric_theme_for_cover(cover))
        except Exception:
            pass
        key = current + "\x00" + upcoming
        if not force and key == self._last_lyric_key:
            return
        self._last_lyric_key = key
        try:
            w.set_lyrics(current, upcoming)
        except Exception:
            pass

    def _on_notify_change(self):
        on = bool(self.notify_on.get())
        self.settings["notify_on"] = on
        self._save()
        self._log("通知开关：" + ("开" if on else "关"))
        self._post("refresh")
        self._update_checks()

    def _on_collect_change(self):
        on = bool(self.collect_on.get())
        self.settings["collect_on"] = on
        self._save()
        if on:
            self._start_watcher()
            self._log("采集开关：开")
        else:
            self._stop_watcher()
            self.cur_var.set("（采集已关闭）")
            if self.client.my_eid:
                self.client.delete_media()
            self._log("采集开关：关")
        self._post("refresh")
        self._update_checks()

    def _on_multicast_change(self):
        on = bool(self.multicast_on.get())
        if not self.client.set_multicast(on):
            self.multicast_on.set(bool(self.client.multicast_on))
            return
        self.settings["multicast_on"] = self.client.multicast_on
        self._log("组播开关：" + ("开" if on else "关（已退出组播）"))
        self._post("refresh")
        self._update_checks()

    def _start_watcher(self):
        if self.watcher is not None:
            return
        if not HAS_WINRT:
            self._log("SMTC 不可用（缺 winrt 依赖），可用「发布测试岛」手动测")
            return
        self.watcher = SmtcWatcher(on_change=self._on_media,
                                   on_log=lambda m: self._post("log", m))
        self.watcher.start()
        self._log("SMTC 监听已启动")

    def _stop_watcher(self):
        w = self.watcher
        self.watcher = None
        if w is not None:
            try:
                w.stop()
            except Exception:
                pass

    # ---------------- 高级 / 开发者 ----------------
    def _on_advanced_change(self):
        on = bool(self.advanced_on.get())
        self.settings["advanced_on"] = on
        self._save()
        if on:
            self.adv_box.pack(fill="x", pady=(6, 0))
        else:
            self.adv_box.pack_forget()

    def _on_dev_change(self):
        on = bool(self.dev_on.get())
        self.settings["dev_on"] = on
        self._save()
        if on:
            self.dev_box.pack(fill="x", pady=(6, 0))
        else:
            self.dev_box.pack_forget()

    def _update_advanced_labels(self):
        self.adv_btns["group"].configure(text=f"组播地址：{self.client.group}")
        self.adv_btns["timeout"].configure(
            text=f"超时时间：{int(round(self.client.peer_timeout_s))} 秒")
        self.adv_btns["interval"].configure(
            text=f"发包间隔：{int(round(self.client.all_period_s))} 秒")

    def _ask_int(self, title, prompt, initial, lo, hi):
        raw = simpledialog.askstring(title, prompt, initialvalue=str(initial),
                                     parent=self.root)
        if raw is None:
            return None
        try:
            val = int(raw.strip())
        except ValueError:
            val = None
        if val is None or not (lo <= val <= hi):
            messagebox.showerror("输入无效", f"请输入 {lo}–{hi} 的整数", parent=self.root)
            return None
        return val

    def _edit_group(self):
        raw = simpledialog.askstring(
            "组播地址", "输入组播地址（224.0.0.0 ~ 239.255.255.255）：",
            initialvalue=self.client.group, parent=self.root)
        if raw is None:
            return
        group = raw.strip()
        if not valid_multicast(group):
            messagebox.showerror("输入无效", "请输入合法的组播地址，例如 239.255.42.99",
                                 parent=self.root)
            return
        self.client.apply_settings(group=group)
        self._log(f"组播地址 → {group}")
        self._update_advanced_labels()
        self._post("refresh")

    def _edit_timeout(self):
        val = self._ask_int("超时时间（秒）", "超时时间（秒，2–600）：",
                            int(round(self.client.peer_timeout_s)), 2, 600)
        if val is None:
            return
        self.client.apply_settings(timeout_s=val)
        self._log(f"超时时间 → {val} 秒")
        self._update_advanced_labels()
        self._post("refresh")

    def _edit_interval(self):
        val = self._ask_int("发包间隔（秒）", "发包间隔（秒，1–60）：",
                            int(round(self.client.all_period_s)), 1, 60)
        if val is None:
            return
        self.client.apply_settings(interval_s=val)
        self._log(f"发包间隔 → {val} 秒")
        self._update_advanced_labels()
        self._post("refresh")

    def _dev_broadcast_all(self):
        self.client.send_all()
        self._log("调试：立即广播 all")

    def _dev_clear_remote(self):
        n = self.client.clear_remote()
        self.selected = None
        self._log(f"调试：清空远程岛（{n} 个）")
        self._post("refresh")

    def _dev_restart_network(self):
        self.client.restart_network()
        self._log("调试：重启组播")
        self._post("refresh")

    # ---------------- 状态 / 日志 ----------------
    def _update_checks(self):
        states = {
            "winrt": HAS_WINRT,
            "watcher": HAS_WINRT and self.watcher is not None and self.collect_on.get(),
            "multicast": self.client.multicast_on,
            "notify": bool(self.notify_on.get()),
        }
        for key, ok in states.items():
            lbl = self.check_labels.get(key)
            if lbl is None:
                continue
            lbl.configure(text=("● " if ok else "○ ") + self.check_texts[key],
                          fg=GREEN if ok else "#AAAAAA")

    def _log(self, text):
        self.log_text.configure(state="normal")
        self.log_text.insert("end", f"[{time.strftime('%H:%M:%S')}] {text}\n")
        self.log_text.see("end")
        self.log_text.configure(state="disabled")

    def _toggle_log(self):
        self.log_open = not self.log_open
        if self.log_open:
            self.log_frame.pack(fill="both", expand=True, padx=16, pady=(0, 20))
            self.log_btn.configure(text="日志 ▾")
        else:
            self.log_frame.pack_forget()
            self.log_btn.configure(text="日志 ▸")

    # ---------------- 事件 ----------------
    def _post(self, kind, *args):
        self.q.put((kind, args))

    def _pump(self):
        dirty = False
        while True:
            try:
                kind, args = self.q.get_nowait()
            except queue.Empty:
                break
            if kind == "log":
                self._log(args[0])
            elif kind == "refresh":
                dirty = True
            elif kind == "ota":
                action, payload = args[0], args[1]
                controller_ip = args[2] if len(args) > 2 else None
                self._log(f"← ota {action}")
                self._handle_ota(action, (payload or {}).get("args") or {}, controller_ip)
            elif kind == "lyrics":
                model, eid = args[0], args[1]
                self._log(f"← {model} 歌词已保存 {eid}")
                dirty = True
            elif kind == "current":
                if self.collect_on.get():
                    self.cur_var.set(args[0])

        # 刷新节流（手机端同款思路）：最多 0.5s 刷一次
        now = time.time()
        # 有正在播放的远端岛时，进度列需要按本地时钟持续刷新（mm:ss 才会连续走）
        has_playing_remote = any(
            model != self.client.model and bool(isl.content.get("playing", True))
            for model, part in self.client.objects.items()
            for isl in part.values()
        )
        if has_playing_remote and now - self._last_live_refresh >= 0.25:
            self._last_live_refresh = now
            dirty = True
        if dirty and now - self._last_refresh >= 0.5:
            self._last_refresh = now
            self._refresh()

        if self.lyrics_window is not None:
            try:
                self._update_lyrics_window()
            except Exception:
                pass

        self.root.after(250, self._pump)

    def _refresh(self):
        """增量刷新：只改变化的行，保留选中的岛与滚动位置"""
        c = self.client
        now = time.time()

        # ---- 收到的岛 ----
        desired = {}
        for model, part in c.objects.items():
            if model == c.model:
                continue
            for eid, isl in part.items():
                ct = isl.content
                desired[isl.id] = (
                    model, ct.get("title", ""), ct.get("artist", ""),
                    format_progress_ms(ct, int(now * 1000)),
                    "播放中" if ct.get("playing", True) else "已暂停",
                )

        for iid in list(self.tree.get_children()):
            if iid not in desired:
                self.tree.delete(iid)

        for iid, values in desired.items():
            if self.tree.exists(iid):
                if tuple(str(v) for v in self.tree.item(iid, "values")) != tuple(values):
                    self.tree.item(iid, values=values)
            else:
                self.tree.insert("", "end", iid=iid, values=values)

        # 选中态跟着岛走（和手机端 selectedIslandId 一个思路）
        if self.selected:
            if self.selected in desired:
                if self.selected not in self.tree.selection():
                    self.tree.selection_set(self.selected)
            else:
                self.selected = None

        # ---- 把当前展示的岛发布到 Win11 媒体控件（通知开关控制） ----
        self._publish_to_smtc(desired if self.notify_on.get() else {})

        # ---- 在线设备（固定按机型排序，在线状态 + 最近时间） ----
        peer_models = sorted(c.peers.keys())
        for idx, model in enumerate(peer_models):
            p = c.peers[model]
            age = max(0.0, now - p.get("seen", 0))
            online = age < c.peer_timeout_s
            vals = ("●" if online else "○", display_name(model, p.get("name")),
                    f"{model} · {age_text(age)}")
            tags = () if online else ("offline",)
            if self.peer_tree.exists(model):
                if tuple(str(v) for v in self.peer_tree.item(model, "values")) != tuple(vals):
                    self.peer_tree.item(model, values=vals, tags=tags)
                self.peer_tree.move(model, "", idx)
            else:
                self.peer_tree.insert("", idx, iid=model, values=vals, tags=tags)
        for iid in list(self.peer_tree.get_children()):
            if iid not in peer_models:
                self.peer_tree.delete(iid)

        if peer_models:
            if self.peer_empty.winfo_manager():
                self.peer_empty.pack_forget()
            if not self.peer_tree.winfo_manager():
                self.peer_tree.pack(fill="x")
        else:
            if self.peer_tree.winfo_manager():
                self.peer_tree.pack_forget()
            if not self.peer_empty.winfo_manager():
                self.peer_empty.pack(fill="x", pady=2)

        # ---- “连接”页：目前房间内设备（本机 + 已能解密的房间成员） ----
        in_room = c.security.has_room()
        self.room_state_var.set("当前在房间中" if in_room else "当前不在房间中，配对后会自动加入")
        room_rows = ([c.model] + peer_models) if in_room else []
        for idx, model in enumerate(room_rows):
            if model == c.model:
                vals = ("●", f"{display_name(model, c.name)}（本机）", f"{model} · 本机")
                tags = ()
            else:
                p = c.peers[model]
                age = max(0.0, now - p.get("seen", 0))
                online = age < c.peer_timeout_s
                vals = ("●" if online else "○", display_name(model, p.get("name")),
                        f"{model} · {age_text(age)}")
                tags = () if online else ("offline",)
            if self.room_tree.exists(model):
                if tuple(str(v) for v in self.room_tree.item(model, "values")) != tuple(vals):
                    self.room_tree.item(model, values=vals, tags=tags)
                self.room_tree.move(model, "", idx)
            else:
                self.room_tree.insert("", idx, iid=model, values=vals, tags=tags)
        for iid in list(self.room_tree.get_children()):
            if iid not in room_rows:
                self.room_tree.delete(iid)
        self.clear_room_btn.configure(state="normal" if in_room else "disabled")

        self._update_checks()

    # ---------------- SMTC → 岛 ----------------
    def _on_media(self, title, artist, album, dur_ms, pos_ms, playing, app, cover, pos_at_ms=None):
        if not self.collect_on.get():
            return
        if title is None:
            self._post("current", "（没有媒体在播）")
            if self.client.my_eid:
                self.client.delete_media()
            self._post("log", "播放器停止 → 已删除岛")
            return

        pct = int(pos_ms * 100 / dur_ms) if dur_ms > 0 else 0
        if dur_ms > 0:
            self._post("current", f"{title}  —  {artist}\n来自 {app}   {pos_ms // 1000}s / {dur_ms // 1000}s"
                                  f"   {'播放中' if playing else '已暂停'}")
        else:
            self._post("current", f"{title}  —  {artist}\n来自 {app}   进度未知"
                                  f"   {'播放中' if playing else '已暂停'}")

        cur = self.client.my_content
        same_song = bool(cur and cur.get("title") == title and cur.get("artist") == artist)

        if not same_song:
            self.client.create_media(title, artist,
                                     dur_ms=dur_ms if dur_ms > 0 else 0,
                                     progress_pct=pct, playing=playing,
                                     cover_bytes=cover,
                                     pos_ms=pos_ms if dur_ms > 0 else None,
                                     pos_at_ms=pos_at_ms)
            self._post("log", f"换歌 → 发布 {title} - {artist}" + (f" ({dur_ms // 1000}s)" if dur_ms > 0 else ""))
        else:
            self.client.update_media(progress_pct=pct, playing=playing,
                                     pos_ms=pos_ms if dur_ms > 0 else None,
                                     dur_ms=dur_ms, pos_at_ms=pos_at_ms)

    def _handle_ota(self, action, args, controller_ip=None):
        """对方要求控制本机：直接用 SMTC 执行，然后先单播回控制方、再组播一次 all。"""
        if self.watcher is None:
            self._log("本地控制失败：采集已关闭")
            return
        ok = self.watcher.control(action, args)
        self._log(f"本地执行 {action} → {'成功' if ok else '失败/不支持'}")
        self.client.send_ota_all(controller_ip)

    # ---------------- 控件 ----------------
    def local_control(self, action):
        if self.watcher is None:
            self._log("本地控制失败：采集已关闭")
            return
        ok = self.watcher.control(action)
        self._log(f"本地 {action} → {'成功' if ok else '失败'}")

    def clear_room(self):
        if not self.client.security.has_room():
            self._log("当前不在房间中")
            return
        ok = messagebox.askyesno(
            "清空房间",
            "确定要让本机退出当前房间吗？\n\n会清除本机的房间密钥、配对记录和房间设备列表，之后需要重新配对才能继续同步。其他设备上的旧房间信息不会被远程清除。",
            parent=self.root,
        )
        if not ok:
            return
        try:
            if self.pairing_window is not None and self.pairing_window.top.winfo_exists():
                self.pairing_window.close()
        except Exception:
            pass
        self.pairing_window = None
        try:
            self.client.leave_room()
            self._log("已退出房间：房间密钥、配对记录和房间设备已清空")
            self._refresh()
        except Exception as e:
            self._log(f"清空房间失败: {e}")

    def open_pairing(self):
        try:
            if self.pairing_window is not None and self.pairing_window.top.winfo_exists():
                self.pairing_window.top.lift()
                return
        except Exception:
            pass
        self.pairing_window = PairingWindow(
            self.root, self.client.security, self.client.model, self.client.name,
            on_success=lambda peer_model, peer_ip, peer_name:
                self.client.register_peer(peer_model, peer_ip, peer_name),
        )

    def demo_publish(self):
        self.client.create_media("PC 测试岛", "本机", 180000, 30, True)
        self._log("已发布测试岛")

    def _publish_to_smtc(self, desired):
        """每个收到的岛 → 一个 SMTC 子进程会话"""
        for iid in list(self._workers):
            if iid not in desired:
                self._workers.pop(iid).stop()
                self._worker_sigs.pop(iid, None)

        for iid in desired:
            tmodel, teid = iid.split(":", 1)
            isl = self.client.objects.get(tmodel, {}).get(teid)
            if isl is None:
                continue
            ct = isl.content
            cover = self.client.covers.get(iid)
            cover_sig = (len(cover), hash(cover)) if cover else None
            # SMTC 暂时恢复原布局：标题 = 歌名，第二行 = 歌手 · 设备
            sig = (ct.get("title", ""), ct.get("artist", ""),
                   bool(ct.get("playing", True)), cover_sig)

            # 没封面就（在节流下）再请求一次：换歌会换 eid，旧封面不能复用
            if cover is None:
                self.client.request_cover(tmodel, teid)

            w = self._workers.get(iid)
            if w is None:
                w = SessionWorker(on_button=lambda a, i=iid: self._win_button(i, a),
                                  on_log=lambda m: self._post("log", m))
                w.start()
                self._workers[iid] = w

            if self._worker_sigs.get(iid) != sig:
                self._worker_sigs[iid] = sig
                path = self._cover_path(iid, cover) if cover else None
                dev = display_name(tmodel, (self.client.peers.get(tmodel) or {}).get("name"))
                # Win11 媒体控件只显示两行（标题/歌手）；身份放进歌手行，保留完整设备名
                artist = ct.get("artist", "")
                artist_line = f"{artist} · {dev}" if artist else dev
                w.show(ct.get("title", ""), artist_line,
                       bool(ct.get("playing", True)), path)

    def _cover_path(self, iid, cover):
        """把封面字节写成临时文件（子进程直接读文件，避免管道传大块数据）"""
        try:
            h = abs(hash(cover))
            path = os.path.join(tempfile.gettempdir(), f"islandsync_cover_{h:x}.jpg")
            if not os.path.exists(path):
                with open(path, "wb") as f:
                    f.write(cover)
            return path
        except Exception:
            return None

    def shutdown(self):
        self._shutting_down = True
        w = self.lyrics_window
        self.lyrics_window = None
        if w is not None:
            try:
                w.close()
            except Exception:
                pass
        for w in list(self._workers.values()):
            try:
                w.stop()
            except Exception:
                pass
        self._workers.clear()
        self._stop_watcher()
        try:
            self.client.close()
        except Exception:
            pass
        self.root.destroy()

    def _win_button(self, iid, action):
        """Win11 媒体控件上的 ⏯ ⏭ ⏮ → 控制对应岛的来源设备"""
        self._post("log", f"Win11 控件 → {action} ({iid})")
        model, eid = iid.split(":", 1)
        self.client.send_ota(model, eid, action)

    def on_select(self, _=None):
        sel = self.tree.selection()
        # 只接受仍存在的岛（防止列表刷新把"幽灵选中"留在手里）
        if sel and self.tree.exists(sel[0]):
            self.selected = sel[0]
        elif not sel:
            self.selected = None

    def send_ota(self, action):
        if not self.selected:
            self._log("先选一个对端的岛")
            return
        model, eid = self.selected.split(":", 1)
        self.client.send_ota(model, eid, action)


def main():
    # 打包后的 exe 也充当 SMTC 发布子进程：--smtc-worker <appid> <display>
    if len(sys.argv) >= 2 and sys.argv[1] == "--smtc-worker":
        sys.argv = [sys.argv[0]] + sys.argv[2:]
        import smtc_worker
        smtc_worker.main()
        return

    # 单实例保护：同一台机器上再开一个会重复发布同一批岛（系统控件里出现两条一样的）
    import socket as _sock
    _guard = _sock.socket(_sock.AF_INET, _sock.SOCK_STREAM)
    try:
        _guard.bind(("127.0.0.1", 55557))
        _guard.listen(1)
    except OSError:
        print("pc_music.py 已经在运行了（单实例），不再启动第二个。")
        raise SystemExit(0)

    root = tk.Tk()
    # Treeview 统一白底、行高（Miuix 列表风格）
    style = ttk.Style()
    try:
        style.configure("Island.Treeview", background=CARD, fieldbackground=CARD,
                        rowheight=26, borderwidth=0, font=font(9))
    except Exception:
        pass
    app = MusicPCUI(root)
    root.mainloop()


if __name__ == "__main__":
    main()
