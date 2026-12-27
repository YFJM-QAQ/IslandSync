#!/usr/bin/env python3
"""Build the 安和昴 capsule theme pack (CAPSULE_THEME.md v1).

Outputs:
  theme-packs/anwa-subaru-capsule/capsule.json
  theme-packs/anwa-subaru-capsule/background.jpg    1420x656
  theme-packs/anwa-subaru-capsule/buttons/{prev,play,pause,next}.jpg  144x144
  theme-packs/anwa-subaru-capsule/preview.png       (preview only, not in zip)
  dist/anwa-subaru-capsule.zip

Motifs follow the official character setting: green #76BD53, violet eyes as
an accent, white hair ribbon, ahoge, green necktie, and the Pleiades (昴).
The capsule is a single background (no day/night split) and four complete
circular button images. The app draws all live text, the progress bar and
button hit areas on top; nothing dynamic is baked into these images.
"""
from __future__ import annotations

import argparse
import io
import json
import math
import os
import zipfile
from pathlib import Path

import numpy as np
from PIL import Image, ImageChops, ImageDraw, ImageFilter, ImageFont

ROOT = Path(__file__).resolve().parent.parent
OUT_DIR = ROOT / "theme-packs" / "anwa-subaru-capsule"
DIST_DIR = ROOT / "dist"
ZIP_PATH = DIST_DIR / "anwa-subaru-capsule.zip"

W, H = 1420, 656            # 355 x 164 dp at 4x
SS = 2
CW, CH = W * SS, H * SS

BTN = 144                   # 36 dp at 4x
BSS = 4
BCW = BTN * BSS

FONT_SERIF = r"C:\Windows\Fonts\NotoSerifSC-VF.ttf"
FONT_SANS = r"C:\Windows\Fonts\msyh.ttc"
FONT_SANS_BOLD = r"C:\Windows\Fonts\msyhbd.ttc"
FONT_LATIN = r"C:\Windows\Fonts\segoeuil.ttf"

PALETTE = {
    "official_green": (118, 189, 83),
    "deep_green": (9, 24, 17),
    "violet": (128, 92, 230),
}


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


def rrect(d, x0, y0, x1, y1, radius, *, fill=None, outline=None, width=0.0):
    d.rounded_rectangle(
        [sc(x0), sc(y0), sc(x1), sc(y1)],
        radius=sc(radius),
        fill=fill,
        outline=outline,
        width=int(round(width * SS)) if width else 0,
    )


def star(d, cx, cy, r, color, thin=0.14, rot=0.0):
    pts = []
    for i in range(8):
        a = rot + i * math.pi / 4 - math.pi / 2
        rr = r if i % 2 == 0 else r * thin
        pts.append((cx + math.cos(a) * rr, cy + math.sin(a) * rr))
    poly(d, pts, fill=color)


def font(path: str, size: float, variation: str | None = None):
    f = ImageFont.truetype(path, int(round(size)))
    if variation:
        try:
            f.set_variation_by_name(variation)
        except Exception:
            pass
    return f


def add_grain(img: Image.Image, sigma: float = 1.0, seed: int = 0) -> Image.Image:
    arr = np.asarray(img.convert("RGB")).astype(np.float32)
    rng = np.random.default_rng(seed)
    arr += rng.normal(0.0, sigma, (arr.shape[0], arr.shape[1], 1))
    return Image.fromarray(np.clip(arr, 0, 255).astype(np.uint8), "RGB")


def add_screen(canvas: Image.Image, rgb_layer: Image.Image, blur=0.0) -> Image.Image:
    if blur:
        rgb_layer = rgb_layer.filter(ImageFilter.GaussianBlur(blur * SS))
    return ImageChops.screen(canvas.convert("RGB"), rgb_layer).convert("RGBA")


def make_background(stops, glows, vignette=0.0):
    t = np.linspace(0.0, 1.0, H, dtype=np.float32)
    pos = np.array([p for p, _ in stops], dtype=np.float32)
    cols = np.array([c for _, c in stops], dtype=np.float32)
    grad = np.stack([np.interp(t, pos, cols[:, i]) for i in range(3)], axis=1)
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


# ------------------------------------------------------------ shape helpers --


def cubic_bezier(p0, p1, p2, p3, n=40):
    pts = []
    for i in range(n + 1):
        t = i / n
        u = 1.0 - t
        pts.append((
            u ** 3 * p0[0] + 3 * u * u * t * p1[0] + 3 * u * t * t * p2[0] + t ** 3 * p3[0],
            u ** 3 * p0[1] + 3 * u * u * t * p1[1] + 3 * u * t * t * p2[1] + t ** 3 * p3[1],
        ))
    return pts


def strip_polygon(points, w_start, w_end, notch=0.0):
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


def rot_ellipse(cx, cy, rx, ry, angle_deg, n=64):
    a = math.radians(angle_deg)
    ca, sa = math.cos(a), math.sin(a)
    pts = []
    for i in range(n):
        t = 2 * math.pi * i / n
        x, y = rx * math.cos(t), ry * math.sin(t)
        pts.append((cx + x * ca - y * sa, cy + x * sa + y * ca))
    return pts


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
    tx, ty = x2 - dx / length * 4, y2 - dy / length * 4
    ellipse(d, tx, ty, w_tip * 1.5, w_tip * 1.5, fill=color)


# --------------------------------------------------------------- background --


# 昴 = the Pleiades; the small cluster sits in the top-left safe band.
PLEIADES = [
    (140, 78), (200, 46), (258, 58), (316, 92),
    (296, 136), (232, 158), (156, 134),
]
PLEIADES_LINKS = [(0, 1), (1, 2), (2, 3), (3, 4), (4, 5), (5, 0), (5, 6)]

# White hair ribbon ("hair clip") in the top-right band, with the ahoge
# above it. The record (cymbal) moved to the top-centre so the buttons no
# longer cover it.
BOW_LOOPS = [((1100, 72), 62, 29, -18), ((1210, 72), 62, 29, 18)]
BOW_KNOT = (1155, 90)
BOW_TAILS = [
    ((1148, 98), (1134, 126), (1122, 142), (1112, 160), 22, 28, 12),
    ((1162, 98), (1176, 124), (1190, 140), (1200, 158), 22, 28, 12),
]
AHOGE = [
    ((1155, 82), (1138, 44), (1190, 28), (1226, 48), 10, 2.0),
    ((1160, 82), (1182, 50), (1212, 46), (1238, 62), 7, 1.5),
]

# Green necktie hanging down the far-left edge.
TIE_KNOT = [(18, 140), (62, 140), (58, 196), (22, 196)]
TIE_BLADE = [(22, 196), (58, 196), (78, 490), (40, 548), (2, 490)]
TIE_HIGHLIGHT = [(29, 200), (41, 200), (29, 490), (17, 490)]

SPARKLES = [
    (700, 40, 16, 0.0), (780, 150, 10, 0.25), (1386, 235, 13, 0.3),
    (350, 52, 10, 0.1), (880, 614, 11, 0.35), (1268, 612, 15, 0.2),
    (420, 172, 9, 0.3), (690, 602, 9, 0.15), (1360, 100, 8, 0.45),
]


def draw_ahoge(d, fill, grow=0.0):
    for p0, p1, p2, p3, w0, w1 in AHOGE:
        poly(d, strip_polygon(cubic_bezier(p0, p1, p2, p3), w0 + grow, w1 + grow * 0.35), fill=fill)


def bow_shapes(d, *, loop_fill, tail_fill, knot_fill, inner_fill=None, offset=(0, 0)):
    ox, oy = offset
    for p0, p1, p2, p3, w0, w1, notch in BOW_TAILS:
        pts = cubic_bezier(
            (p0[0] + ox, p0[1] + oy), (p1[0] + ox, p1[1] + oy),
            (p2[0] + ox, p2[1] + oy), (p3[0] + ox, p3[1] + oy),
        )
        poly(d, strip_polygon(pts, w0, w1, notch), fill=tail_fill)
    for (cx, cy), rx, ry, ang in BOW_LOOPS:
        poly(d, rot_ellipse(cx + ox, cy + oy, rx, ry, ang), fill=loop_fill)
        if inner_fill is not None:
            poly(d, rot_ellipse(cx + ox + 5, cy + oy + 7, rx * 0.63, ry * 0.56, ang), fill=inner_fill)
    ellipse(d, BOW_KNOT[0] + ox, BOW_KNOT[1] + oy, 18, 21, fill=knot_fill)


def draw_cymbal(d):
    # Full-size record / cymbal (r=238, same as the first capsule layout).
    # It is placed top-centre-left: its right edge never reaches the button
    # column (x >= 824), while its lower half sits behind the live title text.
    cx, cy, r = 585, 135, 238
    ellipse(d, cx, cy, r, r, fill=(24, 58, 36, 205))
    for i in range(10):
        rr = r * (0.94 - i * 0.064)
        ellipse(d, cx, cy, rr, rr, outline=(56, 112, 74, 200), width=2.6)
    ellipse(d, cx, cy, r, r, outline=(96, 190, 128, 220), width=4.0)
    ellipse(d, cx, cy, r * 0.2, r * 0.2, fill=(88, 58, 150, 235), outline=(180, 150, 255, 235), width=3.0)
    arc(d, cx, cy, r * 0.965, r * 0.965, 196, 300, (210, 255, 222, 235), 4.0)
    arc(d, cx, cy, r * 0.965, r * 0.965, 20, 96, (70, 130, 90, 210), 3.0)
    arc(d, cx, cy, r * 0.19, r * 0.19, 205, 320, (220, 195, 255, 235), 2.0)


def build_background() -> Image.Image:
    base = make_background(
        stops=[(0.0, (9, 22, 15)), (0.45, (15, 36, 24)), (1.0, (5, 12, 9))],
        glows=[
            (0.82, 0.16, 560, (90, 200, 120), 0.22),
            (0.07, 0.40, 440, (128, 92, 230), 0.13),
            (0.40, 0.95, 520, (40, 120, 70), 0.12),
        ],
        vignette=0.22,
    )
    canvas = base.resize((CW, CH), Image.BICUBIC).convert("RGBA")

    # Stage beams: two green, one violet.
    beams = Image.new("RGB", (CW, CH), (0, 0, 0))
    d = ImageDraw.Draw(beams)
    poly(d, [(1230, -60), (1400, -60), (980, 620), (800, 580)], fill=(22, 74, 44))
    poly(d, [(80, -60), (230, -60), (500, 580), (330, 620)], fill=(44, 26, 92))
    poly(d, [(640, -60), (770, -60), (1020, 600), (880, 620)], fill=(16, 52, 32))
    canvas = add_screen(canvas, beams, blur=32)

    # Bokeh lights around the edges.
    lights = Image.new("RGB", (CW, CH), (0, 0, 0))
    d = ImageDraw.Draw(lights)
    for cx, cy, r, color in [
        (100, 150, 34, (30, 70, 44)),
        (1330, 90, 30, (60, 130, 78)),
        (120, 470, 40, (42, 28, 92)),
        (1340, 560, 40, (24, 82, 48)),
        (720, 70, 16, (28, 68, 42)),
        (880, 620, 26, (24, 60, 38)),
    ]:
        ellipse(d, cx, cy, r, r, fill=color)
    canvas = add_screen(canvas, lights, blur=12)

    # Sound-wave arcs behind the text side.
    arcs = layer()
    d = ImageDraw.Draw(arcs, "RGBA")
    for rr, alpha in zip((140, 210, 280, 350), (52, 42, 32, 24)):
        arc(d, 40, 400, rr, rr, 300, 52, (60, 130, 80, alpha), 3.0)
    canvas = Image.alpha_composite(canvas, arcs)

    # Record (cymbal) glow: full-size record at top-centre-left. Its right
    # edge stays left of the button column, so buttons cannot cover it.
    cg = Image.new("RGB", (CW, CH), (0, 0, 0))
    d = ImageDraw.Draw(cg)
    for rr, col in [(238, (40, 90, 56)), (220, (20, 52, 34))]:
        arc(d, 585, 135, rr, rr, 150, 430, col, 7.0)
    arc(d, 585, 135, 48, 48, 120, 420, (50, 30, 100), 7.0)
    canvas = add_screen(canvas, cg, blur=12)

    sheen = Image.new("RGB", (CW, CH), (0, 0, 0))
    ds = ImageDraw.Draw(sheen)
    ellipse(ds, 505, 100, 110, 80, fill=(30, 60, 40))
    canvas = add_screen(canvas, sheen, blur=40)

    cym = layer()
    d = ImageDraw.Draw(cym, "RGBA")
    draw_cymbal(d)
    canvas = Image.alpha_composite(canvas, cym)

    # Pleiades, upper-left.
    ple_glow = Image.new("RGB", (CW, CH), (0, 0, 0))
    dg = ImageDraw.Draw(ple_glow)
    for a, b in PLEIADES_LINKS:
        dg.line([sc(PLEIADES[a][0]), sc(PLEIADES[a][1]), sc(PLEIADES[b][0]), sc(PLEIADES[b][1])],
                fill=(24, 62, 38), width=int(sc(4)))
    for i, (x, y) in enumerate(PLEIADES):
        star(dg, x, y, 14 if i == 4 else 11, (110, 190, 130), thin=0.3)
    canvas = add_screen(canvas, ple_glow, blur=5)

    ple = layer()
    d = ImageDraw.Draw(ple, "RGBA")
    for a, b in PLEIADES_LINKS:
        line(d, *PLEIADES[a], *PLEIADES[b], (150, 230, 170, 80), 2.0)
    for i, (x, y) in enumerate(PLEIADES):
        star(d, x, y, 13 if i == 4 else 10, (238, 255, 242, 230), rot=0.12)
    canvas = Image.alpha_composite(canvas, ple)

    # White ribbon + ahoge, top-centre.
    shadow = layer((0, 0, 0), 0)
    ds = ImageDraw.Draw(shadow, "RGBA")
    bow_shapes(ds, loop_fill=(0, 0, 0, 100), tail_fill=(0, 0, 0, 100), knot_fill=(0, 0, 0, 100), offset=(4, 5))
    canvas = Image.alpha_composite(canvas, shadow.filter(ImageFilter.GaussianBlur(sc(8))))

    ah_glow = Image.new("RGB", (CW, CH), (0, 0, 0))
    dg = ImageDraw.Draw(ah_glow)
    draw_ahoge(dg, (50, 110, 72), grow=8)
    canvas = add_screen(canvas, ah_glow, blur=6)

    ah = layer()
    da = ImageDraw.Draw(ah, "RGBA")
    draw_ahoge(da, (190, 255, 205, 190), grow=4)
    draw_ahoge(da, (8, 20, 14, 245))
    draw_ahoge(da, (60, 98, 70, 245), grow=-5)
    canvas = Image.alpha_composite(canvas, ah)

    bow_glow = Image.new("RGB", (CW, CH), (0, 0, 0))
    dg = ImageDraw.Draw(bow_glow)
    bow_shapes(dg, loop_fill=(42, 96, 60), tail_fill=(42, 96, 60), knot_fill=(42, 96, 60))
    canvas = add_screen(canvas, bow_glow, blur=12)

    bow = layer()
    d = ImageDraw.Draw(bow, "RGBA")
    bow_shapes(
        d,
        loop_fill=(240, 255, 245, 236),
        tail_fill=(232, 255, 240, 232),
        knot_fill=(250, 255, 250, 246),
        inner_fill=(198, 228, 213, 236),
    )
    # green bead at the knot
    ellipse(d, BOW_KNOT[0], BOW_KNOT[1], 7, 7, fill=(118, 189, 83, 220), outline=(255, 255, 255, 220), width=1.0)
    canvas = Image.alpha_composite(canvas, bow)

    # Green necktie on the far-left edge.
    tie = layer()
    d = ImageDraw.Draw(tie, "RGBA")
    poly(d, TIE_BLADE, fill=(118, 189, 83, 115))
    poly(d, TIE_KNOT, fill=(118, 189, 83, 115))
    poly(d, TIE_HIGHLIGHT, fill=(160, 225, 170, 115))
    poly(d, TIE_KNOT, outline=(180, 245, 200, 150), width=2.4)
    poly(d, TIE_BLADE, outline=(180, 245, 200, 150), width=2.4)
    line(d, 26, 168, 54, 168, (180, 245, 200, 130), 2.0)
    canvas = Image.alpha_composite(canvas, tie)

    # Crossed drumsticks in the bottom-left band (below the progress track).
    sticks = layer()
    d = ImageDraw.Draw(sticks, "RGBA")
    stick(d, 104, 600, 300, 648, 4.5, 2.6, (200, 255, 215, 160))
    stick(d, 300, 600, 104, 648, 4.5, 2.6, (200, 255, 215, 160))
    canvas = Image.alpha_composite(canvas, sticks)

    # Sparkles.
    spark_glow = Image.new("RGB", (CW, CH), (0, 0, 0))
    dg = ImageDraw.Draw(spark_glow)
    for cx, cy, r, rot in SPARKLES:
        star(dg, cx, cy, r * 1.8, (64, 130, 84), thin=0.3, rot=rot)
    canvas = add_screen(canvas, spark_glow, blur=4)

    spark = layer()
    d = ImageDraw.Draw(spark, "RGBA")
    for i, (cx, cy, r, rot) in enumerate(SPARKLES):
        if i % 3 == 0:
            col = (214, 186, 255, 215)
        elif i % 3 == 1:
            col = (246, 255, 248, 210)
        else:
            col = (180, 255, 200, 195)
        star(d, cx, cy, r, col, rot=rot)
    canvas = Image.alpha_composite(canvas, spark)

    # Inner rim: soft green glow + crisp green line + thin violet inner line.
    rim_glow = Image.new("RGB", (CW, CH), (0, 0, 0))
    dg = ImageDraw.Draw(rim_glow)
    dg.rounded_rectangle(
        [sc(14), sc(14), sc(W - 14), sc(H - 14)],
        radius=sc(82),
        outline=(40, 96, 58),
        width=int(sc(10)),
    )
    canvas = add_screen(canvas, rim_glow, blur=9)

    rim = layer()
    d = ImageDraw.Draw(rim, "RGBA")
    rrect(d, 14, 14, W - 14, H - 14, 82, outline=(118, 189, 83, 150), width=4.0)
    rrect(d, 27, 27, W - 27, H - 27, 69, outline=(160, 130, 235, 55), width=1.5)
    canvas = Image.alpha_composite(canvas, rim)

    out = canvas.convert("RGB").resize((W, H), Image.LANCZOS)
    return add_grain(out, 0.9, seed=3)


# ----------------------------------------------------------------- buttons ---


def _icon_poly(d, pts, ox, oy, fill, scale):
    d.polygon([((72 + x) * scale + ox, (72 + y) * scale + oy) for x, y in pts], fill=fill)


def _icon_round(d, box, radius, ox, oy, fill, scale):
    x0, y0, x1, y1 = box
    d.rounded_rectangle(
        [(72 + x0) * scale + ox, (72 + y0) * scale + oy, (72 + x1) * scale + ox, (72 + y1) * scale + oy],
        radius=radius * scale,
        fill=fill,
    )


def draw_icon(d, kind, fill, ox=0.0, oy=0.0, scale=BSS):
    if kind == "play":
        _icon_poly(d, [(22, 0), (-20, -31), (-20, 31)], ox, oy, fill, scale)
    elif kind == "pause":
        _icon_round(d, (-20, -31, -6, 31), 3.5, ox, oy, fill, scale)
        _icon_round(d, (6, -31, 20, 31), 3.5, ox, oy, fill, scale)
    elif kind == "prev":
        _icon_round(d, (-30, -30, -22, 30), 3.0, ox, oy, fill, scale)
        _icon_poly(d, [(-14, 0), (6, -29), (6, 29)], ox, oy, fill, scale)
        _icon_poly(d, [(10, 0), (30, -29), (30, 29)], ox, oy, fill, scale)
    elif kind == "next":
        _icon_round(d, (22, -30, 30, 30), 3.0, ox, oy, fill, scale)
        _icon_poly(d, [(14, 0), (-6, -29), (-6, 29)], ox, oy, fill, scale)
        _icon_poly(d, [(-10, 0), (-30, -29), (-30, 29)], ox, oy, fill, scale)


def build_button(kind: str) -> Image.Image:
    # Metallic green disc gradient.
    yy, xx = np.mgrid[0:BCW, 0:BCW].astype(np.float32)
    t = (xx / BCW * 0.55 + yy / BCW * 0.45)
    c0 = np.array((38, 88, 56), dtype=np.float32)
    c1 = np.array((9, 24, 17), dtype=np.float32)
    arr = c0[None, None, :] * (1 - t[..., None]) + c1[None, None, :] * t[..., None]
    # soft top-left sheen
    d2 = ((xx - BCW * 0.34) ** 2 + (yy - BCW * 0.30) ** 2) / (BCW * 0.34) ** 2
    arr += np.exp(-d2)[..., None] * np.array((40, 70, 48), dtype=np.float32) * 0.45
    grad = Image.fromarray(np.clip(arr, 0, 255).astype(np.uint8), "RGB")

    mask = Image.new("L", (BCW, BCW), 0)
    ImageDraw.Draw(mask).ellipse([8, 8, BCW - 8, BCW - 8], fill=255)

    canvas = Image.new("RGB", (BCW, BCW), (8, 20, 14))
    canvas.paste(grad, (0, 0), mask)
    d = ImageDraw.Draw(canvas)
    c = BCW / 2
    u = BSS

    def e(r, outline, width, fill=None):
        d.ellipse([c - r * u, c - r * u, c + r * u, c + r * u], fill=fill, outline=outline,
                  width=max(1, int(round(width * u))))

    def a(r, start, end, fill, width):
        d.arc([c - r * u, c - r * u, c + r * u, c + r * u], start=start, end=end, fill=fill,
              width=max(1, int(round(width * u))))

    # Bright green rim, inner rings, a faint groove.
    e(67, (118, 189, 83), 4.0)
    e(61, (82, 150, 100), 1.5)
    e(52, (50, 104, 72), 1.0)
    a(67, 195, 320, (225, 255, 230), 2.5)   # upper-left highlight
    a(61, 20, 110, (138, 110, 200), 1.5)     # violet lower-right accent
    a(52, 200, 340, (70, 130, 90), 1.0)

    # Icon with a soft drop shadow so it stays crisp on the green disc.
    draw_icon(d, kind, (6, 20, 12), ox=2.0 * u, oy=3.0 * u)
    draw_icon(d, kind, (250, 255, 250))

    out = canvas.resize((BTN, BTN), Image.LANCZOS)
    return add_grain(out, 0.5, seed={"prev": 11, "play": 12, "pause": 13, "next": 14}[kind])


# ----------------------------------------------------------------- preview ---


def circular_paste(dst, img, xy, size):
    b = img.resize((size, size), Image.LANCZOS).convert("RGBA")
    m = Image.new("L", (size, size), 0)
    ImageDraw.Draw(m).ellipse([0, 0, size - 1, size - 1], fill=255)
    dst.paste(b, xy, m)


def make_preview(bg: Image.Image, btns: dict[str, Image.Image]) -> Image.Image:
    canvas = Image.new("RGB", (1500, 1160), (16, 18, 20))
    d = ImageDraw.Draw(canvas)
    f_label = font(FONT_SANS, 24)
    f_small = font(FONT_SANS, 18)
    f_latin = font(FONT_LATIN, 22)

    d.text((50, 20), "胶囊背景原图 · 1420 × 656", font=f_label, fill=(200, 210, 204))

    bg_w = 1400
    bg_h = round(H * bg_w / W)
    canvas.paste(bg.resize((bg_w, bg_h), Image.LANCZOS), (50, 62))

    d.text((50, 728), "按钮图 · 144 × 144（由应用按圆形裁切）", font=f_label, fill=(200, 210, 204))
    labels = ["prev", "play", "pause", "next"]
    for i, key in enumerate(labels):
        x = 50 + i * 168
        canvas.paste(btns[key], (x, 770), None)
        tw = d.textlength(key, font=f_latin)
        d.text((x + (144 - tw) / 2, 926), key, font=f_latin, fill=(150, 160, 154))

    d.text((760, 728), "模拟胶囊 · 355 × 164 dp（2×，布局为近似示意）", font=f_label, fill=(200, 210, 204))

    # Mock capsule at 2x of the current 355x164dp layout.
    mw, mh = 710, 328
    block = bg.resize((mw, mh), Image.LANCZOS).convert("RGBA")
    mask = Image.new("L", (mw, mh), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, mw - 1, mh - 1], radius=48, fill=255)
    mock = Image.new("RGBA", (mw, mh), (0, 0, 0, 0))
    mock.paste(block, (0, 0), mask)
    md = ImageDraw.Draw(mock, "RGBA")

    f_title = font(FONT_SANS_BOLD, 40)
    f_artist = font(FONT_SANS, 24)
    f_source = font(FONT_SANS, 20)
    x_text = 42
    md.text((x_text, 100), "示例歌曲标题", font=f_title, fill=(255, 255, 255))
    md.text((x_text, 150), "示例歌手", font=f_artist, fill=(190, 200, 196))
    md.text((x_text, 180), "来自 · 示例设备", font=f_source, fill=(150, 166, 160))

    # progress track (12% text) + green fill
    md.rounded_rectangle([42, 280, 668, 290], radius=5, fill=(54, 76, 71))
    md.rounded_rectangle([42, 280, 292, 290], radius=5, fill=(118, 189, 83))

    circular_paste(mock, btns["prev"], (412, 113), 72)
    circular_paste(mock, btns["play"], (496, 105), 88)
    circular_paste(mock, btns["next"], (596, 113), 72)

    m = Image.new("L", (mw, mh), 0)
    ImageDraw.Draw(m).rounded_rectangle([0, 0, mw - 1, mh - 1], radius=48, fill=255)
    canvas.paste(mock.convert("RGB"), (760, 770), m)
    return canvas


# --------------------------------------------------------------------- main --


def validate(zip_path: Path) -> None:
    with zipfile.ZipFile(zip_path) as zf:
        infos = [i for i in zf.infolist() if not i.is_dir()]
        names = [i.filename for i in infos]
        total = sum(i.file_size for i in infos)
        assert "capsule.json" in names, "missing capsule.json"
        assert len(infos) <= 32, "too many entries"
        assert all(n == "capsule.json" or n.lower().endswith(".jpg") for n in names), names
        assert all(".." not in n and not n.startswith("/") for n in names), names
        assert all(i.file_size <= 8 * 1024 * 1024 for i in infos), "entry too large"
        assert total <= 32 * 1024 * 1024, "zip too large"
        obj = json.loads(zf.read("capsule.json").decode("utf-8"))
        assert obj["id"] != "default"
        assert obj["name"]
        bg = Image.open(io.BytesIO(zf.read("background.jpg")))
        assert bg.size == (W, H), bg.size
        for key in ("prev", "play", "pause", "next"):
            data = zf.read(obj["buttons"][key])
            img = Image.open(io.BytesIO(data))
            assert img.size == (BTN, BTN), (key, img.size)
            assert img.format == "JPEG", (key, img.format)
        assert zf.testzip() is None
        print("zip:", zip_path)
        print("entries:", len(infos), "total bytes:", total)
        for i in infos:
            print(f"  {i.filename:<22} {i.file_size / 1024:7.1f} KB  (zip {i.compress_size / 1024:6.1f} KB)")


def main() -> None:
    parser = argparse.ArgumentParser(description="Build the 安和昴 capsule theme pack")
    parser.add_argument("--out", type=Path, default=OUT_DIR)
    parser.add_argument("--zip", dest="zip_path", type=Path, default=ZIP_PATH)
    args = parser.parse_args()
    out_dir: Path = args.out
    zip_path: Path = args.zip_path
    (out_dir / "buttons").mkdir(parents=True, exist_ok=True)
    zip_path.parent.mkdir(parents=True, exist_ok=True)

    bg = build_background()
    bg.save(out_dir / "background.jpg", "JPEG", quality=92, subsampling=1, optimize=True, progressive=True)

    btns = {}
    for key in ("prev", "play", "pause", "next"):
        img = build_button(key)
        img.save(out_dir / "buttons" / f"{key}.jpg", "JPEG", quality=93, subsampling=0, optimize=True)
        btns[key] = img

    capsule = {
        "id": "anwa-subaru-capsule",
        "name": "安和昴·胶囊",
        "background": {"fill": "#08110CCC", "image": "background.jpg"},
        "border": "#76BD53FF",
        "text": "#FFFFFFFF",
        "buttons": {
            "prev": "buttons/prev.jpg",
            "play": "buttons/play.jpg",
            "pause": "buttons/pause.jpg",
            "next": "buttons/next.jpg",
        },
    }
    (out_dir / "capsule.json").write_text(json.dumps(capsule, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    preview = make_preview(bg, btns)
    preview.save(out_dir / "preview.png", "PNG", optimize=True)

    with zipfile.ZipFile(zip_path, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
        zf.write(out_dir / "capsule.json", "capsule.json")
        zf.write(out_dir / "background.jpg", "background.jpg")
        for key in ("prev", "play", "pause", "next"):
            zf.write(out_dir / "buttons" / f"{key}.jpg", f"buttons/{key}.jpg")

    validate(zip_path)
    print("capsule.json:", out_dir / "capsule.json")
    print("preview:", out_dir / "preview.png")


if __name__ == "__main__":
    main()
