"""IslandSync PC 桌面歌词窗口（移植自 music 项目的歌词条）。

- Pillow 渲染 RGBA 文字（描边、抗锯齿、当前行 + 下一行）
- Tk 透明置顶窗口，可拖动，右键菜单调颜色/字号/描边/透明度/关闭
- 位置和外观保存在 ~/.islandsync_lyrics_window.json
"""

from __future__ import annotations

import colorsys
import ctypes
import io
import json
import os
import tkinter as tk

try:
    from PIL import Image, ImageDraw, ImageFont, ImageTk
    HAS_RENDER = True
except Exception:  # Pillow 不可用时退回 Tk 文字
    HAS_RENDER = False

CONFIG_FILE = os.path.join(os.path.expanduser("~"), ".islandsync_lyrics_window.json")
_KEY_COLOR = "#010203"
_SOLID_BG = "#0f1013"
_FONT_FAMILY = "Microsoft YaHei"
_MAX_TEXT_WIDTH = 960

_FONT_CANDIDATES = (
    "C:/Windows/Fonts/msyh.ttc",
    "C:/Windows/Fonts/msyhbd.ttc",
    "C:/Windows/Fonts/simhei.ttf",
    "C:/Windows/Fonts/simsun.ttc",
)

DEFAULT_CONFIG = {
    "transparent": True,
    "alpha": 1.0,
    "font_size": 34,
    "sync_theme": True,
    "current_color": "#4ade80",
    "next_color": "#9ca3af",
    "stroke_width": 2,
    "locked": False,
    "x": None,
    "y": None,
}

# 和 Android CapsuleNotifier.DEFAULT_PROGRESS_COLOR 一致，无封面/无法取色时回退
THEME_FALLBACK = "#7ce0a0"


def normalize_config(cfg: dict) -> dict:
    """原地修正配置值，返回同一个 dict（窗口和主界面共享它）。"""
    try:
        cfg["transparent"] = bool(cfg.get("transparent", True))
        cfg["sync_theme"] = bool(cfg.get("sync_theme", True))
        cfg["locked"] = bool(cfg.get("locked", False))
        cfg["alpha"] = round(max(0.2, min(1.0, float(cfg.get("alpha", 1.0)))), 2)
        cfg["font_size"] = max(12, min(64, int(cfg.get("font_size", 34))))
        cfg["stroke_width"] = max(0, min(6, int(cfg.get("stroke_width", 2))))
        for k in ("x", "y"):
            cfg[k] = None if cfg.get(k) is None else int(cfg[k])
        for k in ("current_color", "next_color"):
            v = str(cfg.get(k) or DEFAULT_CONFIG[k])
            if not (v.startswith("#") and len(v) == 7):
                v = DEFAULT_CONFIG[k]
            cfg[k] = v
    except (TypeError, ValueError):
        cfg.update(DEFAULT_CONFIG)
    return cfg


def load_config() -> dict:
    cfg = dict(DEFAULT_CONFIG)
    try:
        with open(CONFIG_FILE, "r", encoding="utf-8") as f:
            raw = json.load(f)
        if isinstance(raw, dict):
            cfg.update({k: raw[k] for k in DEFAULT_CONFIG if k in raw})
    except (OSError, ValueError):
        pass
    return normalize_config(cfg)


def save_config(cfg: dict) -> None:
    try:
        tmp = CONFIG_FILE + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(cfg, f, ensure_ascii=False, indent=2)
        os.replace(tmp, CONFIG_FILE)
    except OSError:
        pass


if HAS_RENDER:
    def _load_font(size: int):
        for path in _FONT_CANDIDATES:
            if os.path.exists(path):
                try:
                    return ImageFont.truetype(path, size)
                except OSError:
                    continue
        return ImageFont.load_default()

    def _wrap_text(text: str, font, max_width: int) -> list[str]:
        if not text:
            return [""]
        lines: list[str] = []
        current = ""
        for char in text:
            candidate = current + char
            if font.getlength(candidate) <= max_width or not current:
                current = candidate
            else:
                lines.append(current)
                current = char
        if current:
            lines.append(current)
        return lines

    def _with_alpha(color: str, alpha: int) -> tuple:
        try:
            text = color.lstrip("#")
            return (int(text[0:2], 16), int(text[2:4], 16), int(text[4:6], 16), alpha)
        except (ValueError, IndexError):
            return (255, 255, 255, alpha)

    def _draw_centered(draw, line, font, y, width, *, fill, stroke, stroke_width) -> None:
        text_width = font.getlength(line)
        x = (width - text_width) / 2
        draw.text((x, y), line, font=font, fill=fill,
                  stroke_width=stroke_width, stroke_fill=stroke)

    def render_lyric(
        current: str,
        upcoming: str,
        *,
        max_width: int = _MAX_TEXT_WIDTH,
        font_size: int = 34,
        current_color: str = "#4ade80",
        next_color: str = "#9ca3af",
        stroke_color: str = "#000000",
        stroke_width: int = 2,
    ):
        current = (current or "").strip()
        upcoming = (upcoming or "").strip()
        font_current = _load_font(font_size)
        font_next = _load_font(max(font_size - 8, 10))
        current_lines = _wrap_text(current, font_current, max_width) if current else [""]
        next_lines = _wrap_text(upcoming, font_next, max_width) if upcoming else []

        line_height_current = int(font_size * 1.45)
        line_height_next = int(max(font_size - 8, 10) * 1.5)
        padding_x = 16
        padding_y = 8
        height = padding_y * 2 + line_height_current * len(current_lines)
        if next_lines:
            height += 6 + line_height_next * len(next_lines)
        text_widths = [font_current.getlength(line) for line in current_lines if line]
        text_widths += [font_next.getlength(line) for line in next_lines if line]
        content_width = int(max(text_widths)) if text_widths else font_size * 3
        width = min(content_width, max_width) + padding_x * 2

        image = Image.new("RGBA", (width, height), (0, 0, 0, 0))
        draw = ImageDraw.Draw(image)
        y = padding_y
        for line in current_lines:
            if line:
                _draw_centered(draw, line, font_current, y, width,
                               fill=current_color, stroke=stroke_color, stroke_width=stroke_width)
            y += line_height_current
        if next_lines:
            y += 6
            for line in next_lines:
                if line:
                    _draw_centered(draw, line, font_next, y, width,
                                   fill=_with_alpha(next_color, 200),
                                   stroke=_with_alpha(stroke_color, 160),
                                   stroke_width=max(stroke_width - 1, 0))
                y += line_height_next
        return image


def theme_color_from_cover(cover_bytes: bytes | None) -> str | None:
    """和 Android CapsuleNotifier.themeColor 同一套封面主题色算法。

    缩到 8x8 取平均颜色，HSV 提高饱和度和亮度，太暗时提亮到 0.45。
    返回 "#rrggbb"；没有 Pillow 或封面无法解析时返回 None。
    """
    if not cover_bytes or not HAS_RENDER:
        return None
    try:
        image = Image.open(io.BytesIO(cover_bytes)).convert("RGBA")
        small = image.resize((8, 8), Image.Resampling.BILINEAR)
        total_r = total_g = total_b = count = 0
        for r, g, b, a in small.getdata():
            if a > 128:
                total_r += r
                total_g += g
                total_b += b
                count += 1
        if count == 0:
            return None
        h, s, v = colorsys.rgb_to_hsv(total_r / count / 255.0,
                                     total_g / count / 255.0,
                                     total_b / count / 255.0)
        s = min(1.0, s * 1.7)
        v = min(1.0, v * 1.25)
        if v < 0.35:
            v = 0.45
        rr, gg, bb = colorsys.hsv_to_rgb(h, s, v)
        return "#%02x%02x%02x" % (round(rr * 255), round(gg * 255), round(bb * 255))
    except Exception:
        return None


class LyricsWindow:
    """置顶的桌面歌词条。"""

    def __init__(self, master: tk.Misc, on_close=None, config: dict | None = None, on_change=None):
        self._on_close = on_close
        self._on_change = on_change
        self.config = normalize_config(config) if config is not None else load_config()
        self._theme_color: str | None = None
        self._photo = None
        self._current_text = ""
        self._next_text = ""
        self._closed = False

        self.top = tk.Toplevel(master)
        self.top.overrideredirect(True)
        self.top.attributes("-topmost", True)
        self.top.configure(bd=0, highlightthickness=0, takefocus=0)

        if HAS_RENDER:
            self._label = tk.Label(self.top, bd=0, highlightthickness=0, text="等待播放")
            self._label.pack()
            self._bind(self._label)
        else:
            self._label = tk.Label(self.top, text="等待播放", padx=24, pady=6,
                                   bd=0, highlightthickness=0)
            self._label.pack()
            self._next_label = tk.Label(self.top, text="", padx=24, pady=2,
                                        bd=0, highlightthickness=0)
            self._next_label.pack(pady=(0, 8))
            self._bind(self._label)
            self._bind(self._next_label)

        self._drag_offset = (0, 0)
        self._apply_look()
        self._redraw()
        self._apply_lock()

        self.top.update_idletasks()
        screen_w = self.top.winfo_screenwidth()
        screen_h = self.top.winfo_screenheight()
        w = max(1, self.top.winfo_width())
        x = self.config.get("x")
        y = self.config.get("y")
        if x is None:
            x = max((screen_w - w) // 2, 20)
        if y is None:
            y = max(screen_h - 240, 60)
        x = max(0, min(int(x), max(screen_w - w, 0)))
        y = max(0, min(int(y), max(screen_h - 40, 0)))
        self.top.geometry(f"+{x}+{y}")

    # ---------------- 外观 ----------------
    def _apply_look(self) -> None:
        transparent = bool(self.config["transparent"])
        background = _KEY_COLOR if transparent else _SOLID_BG
        self.top.configure(bg=background)
        self._label.configure(bg=background)
        try:
            self.top.attributes("-transparentcolor", _KEY_COLOR if transparent else "")
        except tk.TclError:
            pass
        try:
            self.top.attributes("-alpha", 1.0 if transparent else float(self.config["alpha"]))
        except tk.TclError:
            pass
        if not HAS_RENDER:
            current_color, next_color = self._effective_colors()
            size = max(12, min(48, int(self.config["font_size"])))
            self._label.configure(font=(_FONT_FAMILY, size, "bold"),
                                  fg=current_color)
            self._next_label.configure(font=(_FONT_FAMILY, max(size - 8, 10)),
                                       fg=next_color)

    def _effective_colors(self) -> tuple[str, str]:
        if self.config.get("sync_theme", True):
            color = self._theme_color or THEME_FALLBACK
            return color, color
        return self.config["current_color"], self.config["next_color"]

    def _redraw(self) -> None:
        if self._closed:
            return
        if not HAS_RENDER:
            self._label.configure(text=self._current_text or "")
            self._next_label.configure(text=self._next_text or "")
            self._apply_look()
            return
        current_color, next_color = self._effective_colors()
        image = render_lyric(
            self._current_text, self._next_text,
            max_width=_MAX_TEXT_WIDTH,
            font_size=int(self.config["font_size"]),
            current_color=current_color,
            next_color=next_color,
            stroke_color="#000000",
            stroke_width=int(self.config["stroke_width"]),
        )
        self._photo = ImageTk.PhotoImage(image)
        self._label.configure(image=self._photo, text="")
        try:
            x = self.top.winfo_x()
            y = self.top.winfo_y()
            self.top.geometry(f"{image.width}x{image.height}+{x}+{y}")
        except tk.TclError:
            self.top.geometry(f"{image.width}x{image.height}")

    def _save(self) -> None:
        try:
            self.top.update_idletasks()
            if not self._closed and self.top.winfo_exists():
                self.config["x"] = int(self.top.winfo_x())
                self.config["y"] = int(self.top.winfo_y())
        except tk.TclError:
            pass
        save_config(self.config)

    # ---------------- 给主窗口 ----------------
    def set_lyrics(self, current: str, upcoming: str = "") -> None:
        current = current or ""
        upcoming = upcoming or ""
        if current == self._current_text and upcoming == self._next_text:
            return
        self._current_text = current
        self._next_text = upcoming
        self._redraw()

    def set_theme_color(self, color: str | None) -> None:
        """设置当前歌曲的封面主题色；不改持久化配置，由主界面根据播放来源计算。"""
        color = str(color) if color else None
        if color == self._theme_color:
            return
        self._theme_color = color
        self._redraw()

    def update_config(self, **changes) -> None:
        """主界面修改样式/锁定后调用；配置 dict 与主界面共享。"""
        allowed = {"transparent", "alpha", "font_size", "current_color",
                   "next_color", "stroke_width", "locked", "sync_theme"}
        for k, v in changes.items():
            if k in allowed:
                self.config[k] = v
        normalize_config(self.config)
        self._apply_look()
        self._apply_lock()
        self._redraw()
        self._save()
        if self._on_change is not None:
            try:
                self._on_change()
            except Exception:
                pass

    def _apply_lock(self) -> None:
        """锁定：禁止拖动/滚轮，并尝试设置 Windows 鼠标穿透。"""
        locked = bool(self.config.get("locked", False))
        try:
            self.top.attributes("-topmost", True)
        except tk.TclError:
            pass
        if os.name != "nt":
            return
        try:
            user32 = ctypes.windll.user32
            hwnd = self._native_hwnd()
            gwl_exstyle = -20
            ws_ex_layered = 0x00080000
            ws_ex_transparent = 0x00000020
            style = user32.GetWindowLongPtrW(hwnd, gwl_exstyle)
            if locked:
                style = style | ws_ex_layered | ws_ex_transparent
            else:
                style = style & ~ws_ex_transparent
            user32.SetWindowLongPtrW(hwnd, gwl_exstyle, style)
        except Exception:
            pass

    def _native_hwnd(self) -> int:
        """Tk 的 Toplevel/Frame 在 Win32 可能是子窗口，优先取顶层包装窗口。"""
        hwnd = int(self.top.winfo_id())
        parent = int(ctypes.windll.user32.GetParent(hwnd) or 0)
        return parent or hwnd

    def close(self) -> None:
        if self._closed:
            return
        self._save()
        self._closed = True
        try:
            self.top.destroy()
        except tk.TclError:
            pass
        if self._on_close is not None:
            try:
                self._on_close()
            except Exception:
                pass

    def is_alive(self) -> bool:
        if self._closed:
            return False
        try:
            return bool(self.top.winfo_exists())
        except tk.TclError:
            return False

    # ---------------- 交互 ----------------
    def _bind(self, widget: tk.Widget) -> None:
        widget.bind("<Button-1>", self._start_drag)
        widget.bind("<B1-Motion>", self._on_drag)
        widget.bind("<ButtonRelease-1>", lambda _e: self._save())
        widget.bind("<MouseWheel>", self._on_wheel)

    def _start_drag(self, event) -> None:
        if self.config.get("locked"):
            return
        self._drag_offset = (event.x_root - self.top.winfo_x(),
                             event.y_root - self.top.winfo_y())

    def _on_drag(self, event) -> None:
        if self.config.get("locked"):
            return
        x = event.x_root - self._drag_offset[0]
        y = event.y_root - self._drag_offset[1]
        self.top.geometry(f"+{x}+{y}")

    def _on_wheel(self, event) -> None:
        if self.config.get("locked"):
            return
        delta = 2 if event.delta > 0 else -2
        self.update_config(font_size=int(self.config["font_size"]) + delta)


__all__ = ["LyricsWindow", "HAS_RENDER", "load_config", "save_config", "normalize_config",
           "DEFAULT_CONFIG", "THEME_FALLBACK", "theme_color_from_cover"]
