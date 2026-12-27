#!/usr/bin/env python3
"""Build the 安和昴 (Anwa Subaru) theme pack.

Outputs:
  theme-packs/anwa-subaru/theme.json
  theme-packs/anwa-subaru/images/day.jpg
  theme-packs/anwa-subaru/images/night.jpg
  theme-packs/anwa-subaru/preview.png
  dist/anwa-subaru.zip

Palette and motifs follow IslandSync's Theme Pack v1 specification
(docs/THEME_PACK.md) and the character's official setting:
  - representative color #76BD53 (green), violet eyes as a secondary accent
  - drummer of TOGENASHI TOGEARI: metallic green drum kit
  - white hair ribbon, ahoge, and green school-uniform necktie
  - 昴 (Subaru) = the Pleiades, drawn as a seven-star constellation
"""
from __future__ import annotations

import argparse
import json
import math
import os
import random
import zipfile
from pathlib import Path

import numpy as np
from PIL import Image, ImageChops, ImageDraw, ImageFilter, ImageFont

ROOT = Path(__file__).resolve().parent.parent
OUT_DIR = ROOT / "theme-packs" / "anwa-subaru"
IMG_DIR = OUT_DIR / "images"
DIST_DIR = ROOT / "dist"
ZIP_PATH = DIST_DIR / "anwa-subaru.zip"

W, H = 1440, 2560
SS = 2
CW, CH = W * SS, H * SS

FONT_SERIF = r"C:\Windows\Fonts\NotoSerifSC-VF.ttf"
FONT_SERIF_FALLBACK = r"C:\Windows\Fonts\msyh.ttc"
FONT_LATIN = r"C:\Windows\Fonts\segoeuil.ttf"
FONT_LATIN_FALLBACK = r"C:\Windows\Fonts\segoeui.ttf"


# ---------------------------------------------------------------- helpers ----


def sc(v: float) -> float:
    return v * SS


def layer(rgb=(0, 0, 0), alpha=0) -> Image.Image:
    return Image.new("RGBA", (CW, CH), (rgb[0], rgb[1], rgb[2], alpha))


def ellipse(d, cx, cy, rx, ry, *, fill=None, outline=None, width=0.0):
    d.ellipse(
        [sc(cx - rx), sc(cy - ry), sc(cx + rx), sc(cy + ry)],
        fill=fill,
        outline=outline,
        width=int(round(width * SS)) if width else 0,
    )


def arc(d, cx, cy, rx, ry, start, end, fill, width):
    d.arc(
        [sc(cx - rx), sc(cy - ry), sc(cx + rx), sc(cy + ry)],
        start=start,
        end=end,
        fill=fill,
        width=max(1, int(round(width * SS))),
    )


def line(d, x1, y1, x2, y2, fill, width):
    d.line(
        [sc(x1), sc(y1), sc(x2), sc(y2)],
        fill=fill,
        width=max(1, int(round(width * SS))),
    )


def poly(d, pts, *, fill=None, outline=None, width=0.0):
    d.polygon(
        [(sc(x), sc(y)) for x, y in pts],
        fill=fill,
        outline=outline,
        width=int(round(width * SS)) if width else 0,
    )


def star(d, cx, cy, r, color, thin=0.14, rot=0.0):
    """A four-point sparkle."""
    pts = []
    for i in range(8):
        a = rot + i * math.pi / 4 - math.pi / 2
        rr = r if i % 2 == 0 else r * thin
        pts.append((cx + math.cos(a) * rr, cy + math.sin(a) * rr))
    poly(d, pts, fill=color)


# 昴 (Subaru) is the Pleiades; a small seven-star cluster doubles as her motif.
PLEIADES = [
    (552, 300), (614, 236), (692, 252), (760, 304),
    (744, 394), (650, 436), (542, 386),
]
PLEIADES_LINKS = [(0, 1), (1, 2), (2, 3), (3, 4), (4, 5), (5, 0), (5, 6)]


def draw_pleiades(d, line_color, star_color, star_alpha=1.0):
    for a, b in PLEIADES_LINKS:
        line(d, *PLEIADES[a], *PLEIADES[b], line_color, 2.2)
    for i, (x, y) in enumerate(PLEIADES):
        if len(star_color) == 4:
            col = star_color[:3] + (int(star_color[3] * star_alpha),)
        else:
            col = star_color
        star(d, x, y, 17 if i == 4 else 13, col, rot=0.12)


def font(path: str, fallback: str, size: float, variation: str | None = None):
    for p in (path, fallback):
        if os.path.exists(p):
            f = ImageFont.truetype(p, int(round(size * SS)))
            if variation:
                try:
                    f.set_variation_by_name(variation)
                except Exception:
                    pass
            return f
    return ImageFont.load_default()


def spaced_text(d, text, *, right, top, fnt, fill, spacing=0.0):
    widths = [d.textlength(ch, font=fnt) for ch in text]
    total = sum(widths) + spacing * SS * (len(text) - 1)
    x = sc(right) - total
    for ch, w in zip(text, widths):
        d.text((x, sc(top)), ch, font=fnt, fill=fill, anchor="lt")
        x += w + spacing * SS


def add_grain(img: Image.Image, sigma: float = 1.15, seed: int = 0) -> Image.Image:
    arr = np.asarray(img.convert("RGB")).astype(np.float32)
    rng = np.random.default_rng(seed)
    arr += rng.normal(0.0, sigma, (arr.shape[0], arr.shape[1], 1))
    return Image.fromarray(np.clip(arr, 0, 255).astype(np.uint8), "RGB")


# ------------------------------------------------------------ backgrounds ----


def make_background(stops, glows, vignette=0.0):
    """Linear vertical gradient + additive radial glows, computed at 1x."""
    t = np.linspace(0.0, 1.0, H, dtype=np.float32)
    pos = np.array([p for p, _ in stops], dtype=np.float32)
    cols = np.array([c for _, c in stops], dtype=np.float32)
    chan = [np.interp(t, pos, cols[:, i]) for i in range(3)]
    grad = np.stack(chan, axis=1)
    arr = np.repeat(grad[:, None, :], W, axis=1).astype(np.float32)

    yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
    for fx, fy, radius, color, strength in glows:
        d2 = ((xx - fx * W) ** 2 + (yy - fy * H) ** 2) / (radius * radius)
        arr += np.exp(-d2)[..., None] * np.array(color, dtype=np.float32) * strength

    if vignette:
        dx = (xx - W / 2) / (W * 0.72)
        dy = (yy - H / 2) / (H * 0.72)
        falloff = np.clip(dx * dx + dy * dy, 0.0, 1.0)
        arr *= (1.0 - vignette * falloff)[..., None]

    return Image.fromarray(np.clip(arr, 0, 255).astype(np.uint8), "RGB")


def add_screen(canvas: Image.Image, rgb_layer: Image.Image, blur=0.0) -> Image.Image:
    """Screen-blend a glow layer (RGB, black background) onto the canvas."""
    if blur:
        rgb_layer = rgb_layer.filter(ImageFilter.GaussianBlur(sc(blur)))
    base = canvas.convert("RGB")
    return ImageChops.screen(base, rgb_layer).convert("RGBA")


# ------------------------------------------------------------------ motifs ----


def giant_cymbal(d, cx, cy, r, p):
    """The big cymbal that reads like a lavender moon."""
    if p["fills"]:
        ellipse(d, cx, cy, r, r, fill=p["face"])
        ellipse(d, cx, cy, r * 0.20, r * 0.20, fill=p["bell"])
    if p["lines"]:
        ellipse(d, cx, cy, r, r, outline=p["outline"], width=4.0)
        for i in range(11):
            rr = r * (0.94 - i * 0.066)
            ellipse(d, cx, cy, rr, rr, outline=p["groove"], width=2.0)
        ellipse(d, cx, cy, r * 0.20, r * 0.20, outline=p["bell_outline"], width=3.0)
        arc(d, cx, cy, r * 0.965, r * 0.965, 196, 300, p["rim_hi"], 5.0)
        arc(d, cx, cy, r * 0.965, r * 0.965, 20, 96, p["rim_lo"], 4.0)
        # a small counter-arc on the bell for a brushed-metal feel
        arc(d, cx, cy, r * 0.19, r * 0.19, 205, 320, p["rim_lo"], 2.0)


def cymbal(d, cx, cy, rx, ry, p, lw=3.0):
    if p["fills"]:
        ellipse(d, cx, cy, rx, ry, fill=p["fill"])
        ellipse(d, cx, cy - ry * 0.55, rx * 0.26, ry * 0.56, fill=p["bell"])
    if p["lines"]:
        ellipse(d, cx, cy, rx, ry, outline=p["outline"], width=lw)
        ellipse(d, cx, cy, rx * 0.78, ry * 0.78, outline=p["groove"], width=lw * 0.55)
        ellipse(d, cx, cy - ry * 0.55, rx * 0.26, ry * 0.56, outline=p["outline"], width=lw * 0.7)
        arc(d, cx, cy, rx * 0.97, ry * 0.97, 195, 335, p["rim_hi"], lw * 0.85)


def stand(d, cx, top_y, base_y, spread, p, lw=3.0):
    if p["lines"]:
        line(d, cx, top_y, cx, base_y, p["outline"], lw)
        line(d, cx, base_y, cx - spread, base_y + spread * 0.58, p["outline"], lw)
        line(d, cx, base_y, cx + spread, base_y + spread * 0.58, p["outline"], lw)
        line(d, cx, base_y - spread * 0.28, cx - spread * 0.62, base_y + spread * 0.22, p["outline"], lw * 0.8)


def cylinder(d, cx, top_y, w, h, p, lw=3.0):
    rx = w / 2.0
    ry = rx * 0.34
    bottom = top_y + h
    if p["fills"]:
        d.rectangle([sc(cx - rx), sc(top_y), sc(cx + rx), sc(bottom)], fill=p["fill"])
        ellipse(d, cx, bottom, rx, ry, fill=p["fill"])
        ellipse(d, cx, top_y, rx, ry, fill=p["face"])
    if p["lines"]:
        line(d, cx - rx, top_y, cx - rx, bottom, p["outline"], lw)
        line(d, cx + rx, top_y, cx + rx, bottom, p["outline"], lw)
        arc(d, cx, bottom, rx, ry, 0, 180, p["outline"], lw)
        ellipse(d, cx, top_y, rx, ry, outline=p["outline"], width=lw)
        ellipse(d, cx, top_y, rx * 0.80, ry * 0.80, outline=p["outline"], width=lw * 0.55)
        # tension lugs
        for i in range(3):
            yy = top_y + h * (0.2 + 0.28 * i)
            for sgn in (-1, 1):
                ellipse(d, cx + sgn * rx * 1.02, yy, 7, 18, fill=p["lug"])


def bass_drum(d, cx, cy, r, p, lw=3.5):
    if p["fills"]:
        ellipse(d, cx, cy, r, r, fill=p["fill"])
        ellipse(d, cx + r * 0.42, cy + r * 0.34, r * 0.16, r * 0.16, fill=p["port"])
    if p["lines"]:
        ellipse(d, cx, cy, r, r, outline=p["outline"], width=lw)
        ellipse(d, cx, cy, r * 0.86, r * 0.86, outline=p["hoop"], width=lw * 1.1)
        ellipse(d, cx, cy, r * 0.70, r * 0.70, outline=p["hoop"], width=lw * 0.55)
        for i in range(10):
            a = -math.pi / 2 + i * 2 * math.pi / 10
            lx, ly = cx + math.cos(a) * r * 0.95, cy + math.sin(a) * r * 0.95
            ellipse(d, lx, ly, r * 0.032, r * 0.032, fill=p["lug"])
        ellipse(d, cx + r * 0.42, cy + r * 0.34, r * 0.16, r * 0.16, outline=p["outline"], width=lw)
        arc(d, cx, cy, r * 0.965, r * 0.965, 200, 292, p["rim_hi"], lw)


def stick(d, x1, y1, x2, y2, w_handle, w_tip, color):
    dx, dy = x2 - x1, y2 - y1
    length = max(1e-6, math.hypot(dx, dy))
    nx, ny = -dy / length, dx / length
    poly(
        d,
        [
            (x1 + nx * w_handle, y1 + ny * w_handle),
            (x2 + nx * w_tip, y2 + ny * w_tip),
            (x2 - nx * w_tip, y2 - ny * w_tip),
            (x1 - nx * w_handle, y1 - ny * w_handle),
        ],
        fill=color,
    )
    ellipse(d, x1, y1, w_handle, w_handle, fill=color)
    # rounded bead at the tip
    tx, ty = x2 - dx / length * 6, y2 - dy / length * 6
    ellipse(d, tx, ty, w_tip * 1.5, w_tip * 1.5, fill=color)


def draw_kit(d, p):
    # hi-hat, left
    stand(d, 165, 1362, 2020, 120, p)
    cymbal(d, 165, 1320, 182, 36, p)
    cymbal(d, 165, 1362, 166, 33, p)

    # crash cymbal, upper-left
    stand(d, 400, 1232, 1745, 115, p)
    cymbal(d, 400, 1202, 272, 44, p)

    # ride cymbal, right
    stand(d, 1100, 1400, 1835, 125, p)
    cymbal(d, 1100, 1372, 246, 40, p)

    # rack tom, mounted over the bass drum
    cylinder(d, 620, 1395, 232, 200, p)
    line(d, 545, 1595, 545, 1620, p["outline"], 3.0)
    line(d, 695, 1595, 695, 1620, p["outline"], 3.0)

    # snare drum, left
    cylinder(d, 300, 1692, 252, 172, p)
    line(d, 300, 1912, 300, 2020, p["outline"], 3.0)
    line(d, 300, 2020, 210, 2090, p["outline"], 3.0)
    line(d, 300, 2020, 390, 2090, p["outline"], 3.0)

    # floor tom, right
    cylinder(d, 990, 1692, 262, 262, p)
    for lx in (880, 1100):
        line(d, lx, 2084, lx - 18 if lx < 990 else lx + 18, 2180, p["outline"], 3.0)
    line(d, 990, 2090, 990, 2180, p["outline"], 3.0)

    # bass drum
    bass_drum(d, 620, 1900, 300, p)

    # crossed drumsticks in front of the bass drum
    stick(d, 398, 1812, 792, 2042, 9.0, 5.5, p["stick"])
    stick(d, 822, 1818, 430, 2040, 9.0, 5.5, p["stick"])


# ------------------------------------------------------- ribbon / tie / ahoge --


def cubic_bezier(p0, p1, p2, p3, n=56):
    pts = []
    for i in range(n + 1):
        t = i / n
        u = 1.0 - t
        pts.append((
            u * u * u * p0[0] + 3 * u * u * t * p1[0] + 3 * u * t * t * p2[0] + t * t * t * p3[0],
            u * u * u * p0[1] + 3 * u * u * t * p1[1] + 3 * u * t * t * p2[1] + t * t * t * p3[1],
        ))
    return pts


def strip_polygon(points, w_start, w_end, notch=0.0):
    """A tapered strip around a polyline, optionally with a V-notched end."""
    n = len(points)
    left, right = [], []
    for i, (x, y) in enumerate(points):
        if i == 0:
            dx, dy = points[1][0] - x, points[1][1] - y
        elif i == n - 1:
            dx, dy = x - points[i - 1][0], y - points[i - 1][1]
        else:
            dx, dy = points[i + 1][0] - points[i - 1][0], points[i + 1][1] - points[i - 1][1]
        length = math.hypot(dx, dy) or 1.0
        nx, ny = -dy / length, dx / length
        half = (w_start + (w_end - w_start) * i / (n - 1)) / 2.0
        left.append((x + nx * half, y + ny * half))
        right.append((x - nx * half, y - ny * half))
    pts = left[:]
    if notch:
        ex, ey = points[-1]
        dx, dy = points[-1][0] - points[-2][0], points[-1][1] - points[-2][1]
        length = math.hypot(dx, dy) or 1.0
        pts.append((ex - dx / length * notch, ey - dy / length * notch))
    pts.extend(reversed(right))
    return pts


def rot_ellipse(cx, cy, rx, ry, angle_deg, n=80):
    a = math.radians(angle_deg)
    ca, sa = math.cos(a), math.sin(a)
    pts = []
    for i in range(n):
        t = 2 * math.pi * i / n
        x, y = rx * math.cos(t), ry * math.sin(t)
        pts.append((cx + x * ca - y * sa, cy + x * sa + y * ca))
    return pts


# White hair ribbon (above her left ear), placed large in the artwork.
BOW_LOOPS = [((248, 338), 104, 48, -20), ((432, 338), 104, 48, 20)]
BOW_KNOT = (340, 372)
BOW_TAILS = [
    ((326, 394), (292, 520), (266, 620), (252, 700), 46, 60, 28),
    ((354, 394), (390, 510), (416, 610), (438, 690), 46, 60, 28),
]
# Her ahoge: two tapered strands curling up from behind the ribbon.
AHOGE = [
    ((340, 352), (302, 250), (398, 188), (462, 242), 18, 3),
    ((346, 350), (378, 292), (430, 284), (470, 320), 11, 2.5),
]


def draw_ahoge(d, fill, grow=0.0):
    for p0, p1, p2, p3, w0, w1 in AHOGE:
        pts = cubic_bezier(p0, p1, p2, p3)
        poly(d, strip_polygon(pts, w0 + grow, w1 + grow * 0.35), fill=fill)


def bow_shapes(d, *, loop_fill, tail_fill, knot_fill, outline=None, width=0.0, offset=(0, 0), inner_fill=None):
    ox, oy = offset
    for p0, p1, p2, p3, w0, w1, notch in BOW_TAILS:
        pts = cubic_bezier(
            (p0[0] + ox, p0[1] + oy), (p1[0] + ox, p1[1] + oy),
            (p2[0] + ox, p2[1] + oy), (p3[0] + ox, p3[1] + oy),
        )
        poly(d, strip_polygon(pts, w0, w1, notch), fill=tail_fill, outline=outline, width=width)
    for (cx, cy), rx, ry, ang in BOW_LOOPS:
        poly(d, rot_ellipse(cx + ox, cy + oy, rx, ry, ang), fill=loop_fill, outline=outline, width=width)
        if inner_fill is not None:
            poly(d, rot_ellipse(cx + ox + 7, cy + oy + 11, rx * 0.63, ry * 0.56, ang), fill=inner_fill)
    ellipse(d, BOW_KNOT[0] + ox, BOW_KNOT[1] + oy, 29, 35, fill=knot_fill, outline=outline, width=width)


# Green school-uniform necktie, used as the frame for the vertical name.
TIE_KNOT = [(1162, 1880), (1238, 1880), (1244, 1940), (1156, 1940)]
TIE_BLADE = [(1160, 1940), (1240, 1940), (1285, 2270), (1200, 2330), (1115, 2270)]
TIE_HIGHLIGHT = [(1174, 1945), (1196, 1945), (1178, 2270), (1160, 2270)]


def draw_tie(d, fill, outline, highlight, width=3.0):
    poly(d, TIE_BLADE, fill=fill)
    poly(d, TIE_KNOT, fill=fill)
    poly(d, TIE_HIGHLIGHT, fill=highlight)
    poly(d, TIE_KNOT, outline=outline, width=width)
    poly(d, TIE_BLADE, outline=outline, width=width)
    line(d, 1168, 1908, 1232, 1908, outline, 2.0)


# ------------------------------------------------------------------ palettes --


PAL_DAY = {
    "giant": dict(
        fills=True,
        lines=True,
        face=(138, 200, 150, 62),
        groove=(74, 142, 92, 70),
        bell=(120, 86, 180, 95),
        bell_outline=(78, 52, 132, 95),
        outline=(64, 122, 78, 85),
        rim_hi=(255, 255, 255, 180),
        rim_lo=(84, 150, 100, 90),
    ),
    "kit": dict(
        fills=True,
        lines=True,
        fill=(136, 198, 148, 50),
        face=(168, 216, 176, 72),
        outline=(48, 102, 62, 125),
        hoop=(48, 102, 62, 105),
        groove=(56, 112, 70, 86),
        bell=(108, 80, 168, 92),
        rim_hi=(255, 255, 255, 160),
        lug=(50, 104, 64, 120),
        port=(94, 152, 106, 92),
        stick=(48, 98, 60, 110),
    ),
}

PAL_NIGHT = {
    "giant": dict(
        fills=True,
        lines=True,
        face=(24, 58, 36, 216),
        groove=(116, 220, 146, 70),
        bell=(86, 56, 150, 232),
        bell_outline=(176, 140, 255, 120),
        outline=(110, 205, 138, 115),
        rim_hi=(172, 255, 196, 220),
        rim_lo=(100, 180, 124, 95),
    ),
    "kit": dict(
        fills=True,
        lines=True,
        fill=(8, 22, 14, 224),
        face=(16, 40, 25, 232),
        outline=(140, 235, 168, 162),
        hoop=(122, 220, 152, 132),
        groove=(122, 220, 152, 100),
        bell=(84, 58, 140, 225),
        rim_hi=(220, 255, 230, 175),
        lug=(122, 220, 152, 140),
        port=(4, 10, 7, 235),
        stick=(190, 255, 205, 140),
    ),
}


# ------------------------------------------------------------------- build ----


def build(day: bool) -> Image.Image:
    if day:
        base = make_background(
            stops=[
                (0.0, (251, 254, 248)),
                (0.45, (239, 250, 235)),
                (1.0, (220, 242, 214)),
            ],
            glows=[
                (0.82, 0.06, 980, (240, 230, 255), 0.12),
                (0.12, 0.30, 820, (255, 255, 255), 0.16),
                (0.55, 0.82, 1000, (210, 244, 200), 0.20),
            ],
        )
        canvas = base.resize((CW, CH), Image.BICUBIC).convert("RGBA")

        # Airy bokeh: white, pale green and a hint of lavender (her eyes).
        soft = layer((255, 255, 255), 0)
        d = ImageDraw.Draw(soft, "RGBA")
        for cx, cy, r, color, a in [
            (150, 360, 132, (255, 255, 255), 52),
            (1230, 940, 168, (224, 248, 222), 44),
            (815, 700, 96, (236, 228, 250), 40),
            (70, 1420, 142, (226, 248, 224), 38),
            (1320, 1620, 152, (234, 225, 250), 36),
            (960, 2330, 160, (255, 255, 250), 36),
        ]:
            ellipse(d, cx, cy, r, r, fill=(color[0], color[1], color[2], a))
        canvas = Image.alpha_composite(canvas, soft.filter(ImageFilter.GaussianBlur(sc(34))))

        shafts = layer((255, 255, 255), 0)
        d = ImageDraw.Draw(shafts, "RGBA")
        poly(d, [(240, -60), (420, -60), (980, 1500), (760, 1580)], fill=(255, 255, 255, 24))
        poly(d, [(1080, -80), (1230, -80), (700, 1380), (520, 1280)], fill=(234, 255, 238, 20))
        canvas = Image.alpha_composite(canvas, shafts.filter(ImageFilter.GaussianBlur(sc(38))))

    else:
        base = make_background(
            stops=[
                (0.0, (9, 19, 14)),
                (0.45, (15, 36, 24)),
                (1.0, (5, 11, 8)),
            ],
            glows=[
                (0.82, 0.10, 1050, (100, 220, 120), 0.16),
                (0.18, 0.46, 900, (128, 92, 230), 0.09),
                (0.55, 0.90, 950, (60, 150, 90), 0.13),
            ],
            vignette=0.12,
        )
        canvas = base.resize((CW, CH), Image.BICUBIC).convert("RGBA")

        # Stage light beams: green with one violet accent (her eyes).
        beams = Image.new("RGB", (CW, CH), (0, 0, 0))
        d = ImageDraw.Draw(beams)
        poly(d, [(160, -80), (360, -80), (720, 1250), (460, 1360)], fill=(24, 82, 46))
        poly(d, [(1060, -80), (1270, -80), (900, 1180), (700, 1080)], fill=(54, 30, 110))
        poly(d, [(620, -100), (760, -100), (1120, 1080), (960, 1180)], fill=(18, 60, 36))
        canvas = add_screen(canvas, beams, blur=42)

        # Floating bokeh lights.
        lights = Image.new("RGB", (CW, CH), (0, 0, 0))
        d = ImageDraw.Draw(lights)
        for cx, cy, r, color in [
            (210, 430, 46, (28, 70, 40)),
            (1150, 720, 78, (64, 120, 72)),
            (760, 1010, 32, (40, 26, 92)),
            (1310, 1510, 66, (20, 70, 40)),
            (300, 1620, 42, (24, 50, 34)),
            (980, 2280, 82, (60, 100, 70)),
            (520, 720, 22, (34, 26, 86)),
            (1350, 2280, 28, (20, 44, 28)),
        ]:
            ellipse(d, cx, cy, r, r, fill=color)
        canvas = add_screen(canvas, lights, blur=16)

        # Glow around the giant cymbal rim, plus a violet glint at the bell.
        cym_glow = Image.new("RGB", (CW, CH), (0, 0, 0))
        d = ImageDraw.Draw(cym_glow)
        for rr, col in [(400, (40, 86, 54)), (376, (20, 50, 32))]:
            d.arc(
                [sc(1180 - rr), sc(420 - rr), sc(1180 + rr), sc(420 + rr)],
                start=150,
                end=430,
                fill=col,
                width=int(sc(8)),
            )
        d.arc(
            [sc(1180 - 92), sc(420 - 92), sc(1180 + 92), sc(420 + 92)],
            start=120,
            end=420,
            fill=(46, 28, 92),
            width=int(sc(10)),
        )
        canvas = add_screen(canvas, cym_glow, blur=15)

        # Sound-wave arcs, glowing.
        wave_glow = Image.new("RGB", (CW, CH), (0, 0, 0))
        d = ImageDraw.Draw(wave_glow)
        for rr in (220, 300, 380, 460):
            d.arc(
                [sc(110 - rr), sc(1090 - rr), sc(110 + rr), sc(1090 + rr)],
                start=300,
                end=52,
                fill=(26, 70, 40),
                width=int(sc(5)),
            )
        canvas = add_screen(canvas, wave_glow, blur=10)

    # ---------------------------------------------------------- giant cymbal --
    cy = 420 if day else 440
    cym = layer()
    d = ImageDraw.Draw(cym, "RGBA")
    sheen = Image.new("RGB", (CW, CH), (0, 0, 0))
    ds = ImageDraw.Draw(sheen)
    ellipse(ds, 1180 - 120, cy - 150, 250, 190, fill=(64, 74, 64) if day else (30, 70, 42))
    canvas = add_screen(canvas, sheen, blur=80)
    giant_cymbal(d, 1180, cy, 416, PAL_DAY["giant"] if day else PAL_NIGHT["giant"])
    canvas = Image.alpha_composite(canvas, cym)

    # --------------------------------------------------------- Pleiades stars --
    if day:
        ple = layer()
        d = ImageDraw.Draw(ple, "RGBA")
        draw_pleiades(d, (62, 118, 78, 70), (40, 100, 62, 200))
        canvas = Image.alpha_composite(canvas, ple)
    else:
        ple_glow = Image.new("RGB", (CW, CH), (0, 0, 0))
        dg = ImageDraw.Draw(ple_glow)
        draw_pleiades(dg, (24, 62, 38), (110, 190, 130))
        canvas = add_screen(canvas, ple_glow, blur=7)
        ple = layer()
        d = ImageDraw.Draw(ple, "RGBA")
        draw_pleiades(d, (150, 232, 170, 78), (236, 255, 240, 220))
        canvas = Image.alpha_composite(canvas, ple)

    # ------------------------------------------------------------- sound arcs --
    arc_center = (110, 1090)
    arc_radii = (220, 300, 380, 460)
    if day:
        arcs = layer()
        d = ImageDraw.Draw(arcs, "RGBA")
        for rr, alpha in zip(arc_radii, (62, 52, 42, 32)):
            arc(d, arc_center[0], arc_center[1], rr, rr, 300, 52, (60, 120, 76, alpha), 3.2)
        canvas = Image.alpha_composite(canvas, arcs)
    else:
        arcs = layer()
        d = ImageDraw.Draw(arcs, "RGBA")
        for rr, alpha in zip(arc_radii, (94, 76, 58, 42)):
            arc(d, arc_center[0], arc_center[1], rr, rr, 300, 52, (140, 235, 168, alpha), 2.8)
        canvas = Image.alpha_composite(canvas, arcs)

    # ------------------------------------------------------------ white ribbon --
    # Her white hair ribbon (worn above the left ear) as a large motif, with
    # the ahoge curling out from behind it.
    if day:
        shadow = layer((38, 82, 50), 0)
        ds = ImageDraw.Draw(shadow, "RGBA")
        bow_shapes(
            ds,
            loop_fill=(38, 82, 50, 54),
            tail_fill=(38, 82, 50, 54),
            knot_fill=(38, 82, 50, 54),
            offset=(7, 10),
        )
        canvas = Image.alpha_composite(canvas, shadow.filter(ImageFilter.GaussianBlur(sc(11))))

        ah = layer()
        da = ImageDraw.Draw(ah, "RGBA")
        draw_ahoge(da, (40, 68, 46, 180))
        draw_ahoge(da, (96, 138, 102, 110), grow=-6)
        canvas = Image.alpha_composite(canvas, ah)

        bow = layer()
        d = ImageDraw.Draw(bow, "RGBA")
        bow_shapes(
            d,
            loop_fill=(255, 255, 255, 238),
            tail_fill=(250, 255, 250, 235),
            knot_fill=(255, 255, 255, 245),
            outline=(114, 166, 128, 210),
            width=3.2,
            inner_fill=(206, 234, 214, 130),
        )
        ellipse(d, BOW_KNOT[0], BOW_KNOT[1], 10, 10, fill=(118, 189, 83, 200), outline=(255, 255, 255, 220), width=1.5)
        canvas = Image.alpha_composite(canvas, bow)
    else:
        ah_glow = Image.new("RGB", (CW, CH), (0, 0, 0))
        dg = ImageDraw.Draw(ah_glow)
        draw_ahoge(dg, (50, 110, 72), grow=12)
        canvas = add_screen(canvas, ah_glow, blur=10)

        ah = layer()
        da = ImageDraw.Draw(ah, "RGBA")
        draw_ahoge(da, (180, 255, 200, 210), grow=6)
        draw_ahoge(da, (8, 20, 14, 245))
        draw_ahoge(da, (110, 170, 128, 80), grow=-7)
        canvas = Image.alpha_composite(canvas, ah)

        bow_glow = Image.new("RGB", (CW, CH), (0, 0, 0))
        dg = ImageDraw.Draw(bow_glow)
        bow_shapes(
            dg,
            loop_fill=(42, 96, 60),
            tail_fill=(42, 96, 60),
            knot_fill=(42, 96, 60),
        )
        canvas = add_screen(canvas, bow_glow, blur=16)

        bow = layer()
        d = ImageDraw.Draw(bow, "RGBA")
        bow_shapes(
            d,
            loop_fill=(238, 255, 244, 235),
            tail_fill=(230, 255, 238, 230),
            knot_fill=(248, 255, 250, 245),
            outline=(150, 255, 186, 200),
            width=3.2,
            inner_fill=(150, 200, 168, 70),
        )
        ellipse(d, BOW_KNOT[0], BOW_KNOT[1], 10, 10, fill=(118, 189, 83, 220), outline=(255, 255, 255, 220), width=1.5)
        canvas = Image.alpha_composite(canvas, bow)

    # ---------------------------------------------------------------- drum kit --
    kit_pal = PAL_DAY["kit"] if day else PAL_NIGHT["kit"]
    if day:
        kit = layer()
        d = ImageDraw.Draw(kit, "RGBA")
        draw_kit(d, kit_pal)
        canvas = Image.alpha_composite(canvas, kit)
    else:
        # Neon glow from the bright outlines, then the crisp kit on top.
        glow = layer()
        dglow = ImageDraw.Draw(glow, "RGBA")
        draw_kit(dglow, kit_pal)
        canvas = Image.alpha_composite(canvas, glow.filter(ImageFilter.GaussianBlur(sc(12))))
        kit = layer()
        d = ImageDraw.Draw(kit, "RGBA")
        draw_kit(d, kit_pal)
        canvas = Image.alpha_composite(canvas, kit)

    # ---------------------------------------------------------------- sparkles --
    sparkles = [
        (880, 250, 32, 0.0), (830, 610, 18, 0.26), (236, 1010, 24, 0.1),
        (1080, 820, 28, 0.2), (1336, 1010, 14, 0.4), (392, 1280, 13, 0.16),
        (908, 1230, 20, 0.3), (1272, 1770, 24, 0.14), (168, 700, 16, 0.22),
        (700, 1080, 11, 0.36), (520, 2280, 20, 0.18), (1436, 690, 16, 0.46),
        (868, 1680, 12, 0.0), (60, 1840, 15, 0.2),
    ]
    if day:
        spark_glow = layer((120, 190, 132), 0)
        dg = ImageDraw.Draw(spark_glow, "RGBA")
        for cx, cy, r, rot in sparkles:
            star(dg, cx, cy, r * 1.55, (120, 190, 132, 44), thin=0.3, rot=rot)
        canvas = Image.alpha_composite(canvas, spark_glow.filter(ImageFilter.GaussianBlur(sc(7))))
        spark = layer()
        d = ImageDraw.Draw(spark, "RGBA")
        for i, (cx, cy, r, rot) in enumerate(sparkles):
            if i % 3 == 0:
                col = (122, 88, 180, 155)  # violet, a nod to her eyes
            elif i % 3 == 1:
                col = (62, 128, 82, 155)
            else:
                col = (48, 106, 66, 140)
            star(d, cx, cy, r, col, rot=rot)
        canvas = Image.alpha_composite(canvas, spark)
    else:
        spark_glow = Image.new("RGB", (CW, CH), (0, 0, 0))
        dg = ImageDraw.Draw(spark_glow)
        for cx, cy, r, rot in sparkles:
            star(dg, cx, cy, r * 1.8, (64, 130, 84), thin=0.3, rot=rot)
        canvas = add_screen(canvas, spark_glow, blur=6)
        spark = layer()
        d = ImageDraw.Draw(spark, "RGBA")
        for i, (cx, cy, r, rot) in enumerate(sparkles):
            if i % 3 == 0:
                col = (214, 186, 255, 215)
            elif i % 3 == 1:
                col = (246, 255, 248, 210)
            else:
                col = (180, 255, 200, 195)
            star(d, cx, cy, r, col, rot=rot)
        canvas = Image.alpha_composite(canvas, spark)

    # --------------------------------------------------- green tie + name frame --
    tie = layer()
    d = ImageDraw.Draw(tie, "RGBA")
    if day:
        draw_tie(
            d,
            fill=(118, 189, 83, 46),
            outline=(52, 108, 64, 100),
            highlight=(160, 214, 160, 30),
        )
    else:
        draw_tie(
            d,
            fill=(16, 48, 30, 170),
            outline=(150, 240, 172, 150),
            highlight=(90, 170, 110, 70),
        )
    canvas = Image.alpha_composite(canvas, tie)

    # -------------------------------------------------------------------- text --
    text = layer()
    d = ImageDraw.Draw(text, "RGBA")
    f_cjk = font(FONT_SERIF, FONT_SERIF_FALLBACK, 80, variation="Medium")
    f_latin = font(FONT_LATIN, FONT_LATIN_FALLBACK, 20)
    if day:
        c_text = (26, 76, 42, 170)
        c_small = (26, 76, 42, 130)
    else:
        c_text = (230, 255, 238, 200)
        c_small = (210, 252, 222, 150)
    for char, yy in zip("安和昴", (1990, 2098, 2206)):
        d.text((sc(1200), sc(yy)), char, font=f_cjk, fill=c_text, anchor="mm")
    spaced_text(d, "SUBARU AWA", right=1262, top=2352, fnt=f_latin, fill=c_small, spacing=7.0)
    spaced_text(d, "DRUMS", right=1262, top=2396, fnt=f_latin, fill=(c_small[0], c_small[1], c_small[2], int(c_small[3] * 0.78)), spacing=7.0)
    canvas = Image.alpha_composite(canvas, text)

    out = canvas.convert("RGB").resize((W, H), Image.LANCZOS)
    out = add_grain(out, 1.1, seed=7 if day else 11)
    return out


# ------------------------------------------------------------------ preview --


def make_preview(day_img: Image.Image, night_img: Image.Image) -> Image.Image:
    pw, ph = 540, 960
    margin, gap, label_h = 44, 30, 64
    canvas = Image.new("RGB", (pw * 2 + gap + margin * 2, ph + margin * 2 + label_h), (17, 17, 23))
    f = ImageFont.truetype(FONT_LATIN, 22) if os.path.exists(FONT_LATIN) else ImageFont.load_default()
    for i, (img, label) in enumerate(((day_img, "DAY"), (night_img, "NIGHT"))):
        x = margin + i * (pw + gap)
        thumb = img.resize((pw, ph), Image.LANCZOS)
        mask = Image.new("L", (pw, ph), 0)
        ImageDraw.Draw(mask).rounded_rectangle([0, 0, pw - 1, ph - 1], radius=38, fill=255)
        canvas.paste(thumb, (x, margin), mask)
        d = ImageDraw.Draw(canvas)
        tw = d.textlength(label, font=f)
        d.text((x + (pw - tw) / 2, margin + ph + 22), label, font=f, fill=(168, 160, 190))
    return canvas


# --------------------------------------------------------------------- main --


def main() -> None:
    parser = argparse.ArgumentParser(description="Build the 安和昴 theme pack")
    parser.add_argument("--out", type=Path, default=OUT_DIR, help="output folder (theme.json + images)")
    parser.add_argument("--zip", dest="zip_path", type=Path, default=ZIP_PATH, help="output zip path")
    args = parser.parse_args()

    out_dir: Path = args.out
    img_dir = out_dir / "images"
    zip_path: Path = args.zip_path

    img_dir.mkdir(parents=True, exist_ok=True)
    zip_path.parent.mkdir(parents=True, exist_ok=True)

    day_img = build(True)
    night_img = build(False)

    day_path = img_dir / "day.jpg"
    night_path = img_dir / "night.jpg"
    day_img.save(day_path, "JPEG", quality=90, subsampling=1, optimize=True, progressive=True)
    night_img.save(night_path, "JPEG", quality=90, subsampling=1, optimize=True, progressive=True)

    theme = {
        "id": "anwa-subaru",
        "name": "安和昴",
        "themeColor": "#76BD53FF",
        "day": {"fill": "#F5FBF1FF", "image": "images/day.jpg", "blur": False},
        "night": {"fill": "#08110CFF", "image": "images/night.jpg", "blur": False},
    }
    theme_path = out_dir / "theme.json"
    theme_path.write_text(json.dumps(theme, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    preview = make_preview(day_img, night_img)
    preview.save(out_dir / "preview.png", "PNG", optimize=True)

    with zipfile.ZipFile(zip_path, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
        zf.write(theme_path, "theme.json")
        zf.write(day_path, "images/day.jpg")
        zf.write(night_path, "images/night.jpg")

    # Validate against docs/THEME_PACK.md limits.
    with zipfile.ZipFile(zip_path) as zf:
        infos = [i for i in zf.infolist() if not i.is_dir()]
        names = [i.filename for i in infos]
        total = sum(i.file_size for i in infos)
        assert "theme.json" in names, "missing theme.json"
        assert len(infos) <= 32, "too many entries"
        assert all(n == "theme.json" or n.lower().endswith((".jpg", ".jpeg", ".png", ".webp")) for n in names), names
        assert all(".." not in n and not n.startswith("/") for n in names), names
        assert all(i.file_size <= 8 * 1024 * 1024 for i in infos), "entry too large"
        assert total <= 32 * 1024 * 1024, "zip too large"
        for n in ("theme.json", "images/day.jpg", "images/night.jpg"):
            data = zf.read(n)
            if n.endswith(".json"):
                obj = json.loads(data.decode("utf-8"))
                assert obj["id"] != "default"
                assert len(obj["themeColor"]) == 9 and obj["themeColor"][0] == "#"
            else:
                img = Image.open(__import__("io").BytesIO(data))
                assert img.width <= 4096 and img.height <= 4096, img.size
                img.verify()
        print("zip:", zip_path)
        print("entries:", len(infos), "total bytes:", total)
        for i in infos:
            print(f"  {i.filename:<18} {i.file_size / 1024:8.1f} KB  (zip {i.compress_size / 1024:7.1f} KB)")
    print("theme.json:", theme_path)
    print("preview:", out_dir / "preview.png")


if __name__ == "__main__":
    main()
