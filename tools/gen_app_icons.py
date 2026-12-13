"""Generates launcher icon variants (PNG mipmaps) + refreshed original vectors.

Variants: vanilla, christmas, alya (anime portrait badge), sakura, ocean.
The original (ic_launcher) stays an adaptive vector icon; variants ship as
classic density PNGs. Run: python tools/gen_app_icons.py
"""
import pathlib

import numpy as np
from PIL import Image, ImageDraw, ImageFont

ROOT = pathlib.Path(__file__).resolve().parent.parent
RES = ROOT / "android" / "src" / "main" / "res"
FONT = r"C:\Windows\Fonts\arialbd.ttf"
MASTER = 1024
DENSITIES = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}


def gradient(size, top, bottom, diagonal=True):
    y = np.linspace(0, 1, size)[:, None]
    x = np.linspace(0, 1, size)[None, :]
    t = (x * 0.35 + y * 0.65) if diagonal else y
    top = np.array(top, np.float32)
    bottom = np.array(bottom, np.float32)
    arr = top[None, None, :] + (bottom - top)[None, None, :] * t[:, :, None]
    return Image.fromarray(arr.astype(np.uint8))


def squircle_mask(size, radius_frac=0.24):
    mask = Image.new("L", (size, size), 0)
    d = ImageDraw.Draw(mask)
    r = int(size * radius_frac)
    d.rounded_rectangle([0, 0, size - 1, size - 1], r, fill=255)
    return mask


def draw_s(d: ImageDraw.ImageDraw, size, color, slash, outline=(16, 21, 27), hat=False, snow=False):
    if snow:
        rng = np.random.default_rng(4)
        for _ in range(46):
            sx, sy = rng.integers(30, size - 30, 2)
            r = int(rng.integers(4, 11))
            d.ellipse([sx - r, sy - r, sx + r, sy + r], fill=(255, 255, 255, 160))
    # The S is drawn as the same continuous stroke as the adaptive vector
    # original (108-space path), scaled up around the centre so it fills the
    # icon like a proper launcher glyph — same letterform, bigger presence.
    k = size / 108.0
    grow = 1.35
    cx0 = cy0 = 54.0

    def pt(x, y):
        return ((cx0 + (x - cx0) * grow) * k, (cy0 + (y - cy0) * grow) * k)

    points = [pt(73, 35.5), pt(47, 35.5)]
    for a in range(270, 89, -6):  # top bowl, counter-clockwise
        import math
        points.append(pt(47 + 10 * math.cos(math.radians(a)), 45.5 + 10 * math.sin(math.radians(a))))
    points.append(pt(60.5, 55.5))
    for a in range(270, 451, 6):  # bottom bowl, clockwise
        import math
        points.append(pt(60.5 + 10 * math.cos(math.radians(a)), 65.5 + 10 * math.sin(math.radians(a))))
    points.append(pt(34.5, 75.5))
    kw = k * grow
    d.line(points, fill=color, width=max(2, int(11 * kw)), joint="curve")
    # diagonal slash (bottom-left -> top-right) with dark keyline, same
    # endpoints/weights as the original vector (13 / 5.5 in 108-space).
    p1 = pt(29, 83)
    p2 = pt(79, 25)
    d.line([p1, p2], fill=outline, width=max(2, int(13 * kw)))
    d.line([pt(30, 82), pt(79, 26)], fill=slash, width=max(2, int(5.5 * kw)))
    if hat:
        # Santa hat leaning on the top-right of the S
        hx, hy = size * 0.60, size * 0.10
        d.polygon([(hx, hy + 70), (hx + 210, hy + 130), (hx + 60, hy + 210)], fill=(214, 40, 54))
        d.ellipse([hx + 185, hy + 105, hx + 245, hy + 165], fill=(255, 255, 255))
        d.rounded_rectangle([hx - 15, hy + 150, hx + 115, hy + 205], 26, fill=(255, 255, 255))


def base_variant(name):
    s = MASTER
    if name == "vanilla":
        im = gradient(s, (247, 242, 231), (238, 231, 214))
        d = ImageDraw.Draw(im, "RGBA")
        draw_s(d, s, (20, 110, 63), (18, 183, 110), outline=(247, 242, 231))
    elif name == "christmas":
        im = gradient(s, (16, 74, 52), (7, 38, 28))
        d = ImageDraw.Draw(im, "RGBA")
        rng = np.random.default_rng(11)
        for _ in range(12):  # faint distant flakes (still pure white)
            sx, sy = rng.integers(40, s - 40, 2)
            r = int(rng.integers(8, 18))
            d.ellipse([sx - r, sy - r, sx + r, sy + r], fill=(255, 255, 255, 110))
        for _ in range(46):  # falling snow, pure white
            sx, sy = rng.integers(24, s - 24, 2)
            r = int(rng.integers(3, 10))
            d.ellipse([sx - r, sy - r, sx + r, sy + r], fill=(255, 255, 255, 255))
        for _ in range(10):  # flake crosses, pure white
            sx, sy = rng.integers(50, s - 50, 2)
            r = int(rng.integers(10, 19))
            for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1), (1, 1), (-1, -1), (1, -1), (-1, 1)):
                d.line([(sx, sy), (sx + dx * r, sy + dy * r)], fill=(255, 255, 255, 255), width=max(2, s // 256))
        # The original mark in the green theme. No hat, nothing overlapping.
        draw_s(d, s, (243, 234, 216), (220, 38, 50), outline=(10, 50, 38))
    elif name == "sakura":
        im = gradient(s, (251, 211, 224), (249, 168, 201))
        d = ImageDraw.Draw(im, "RGBA")
        rng = np.random.default_rng(9)
        for _ in range(26):
            sx, sy = rng.integers(40, s - 40, 2)
            d.ellipse([sx - 16, sy - 9, sx + 16, sy + 9], fill=(255, 255, 255, 120))
        draw_s(d, s, (255, 255, 255), (229, 72, 77), outline=(214, 90, 130))
    elif name == "ocean":
        im = gradient(s, (11, 42, 74), (20, 99, 184))
        d = ImageDraw.Draw(im, "RGBA")
        draw_s(d, s, (255, 255, 255), (57, 194, 215), outline=(11, 42, 74))
    elif name == "alya":
        # The original Alya artwork itself (testdata/media/portrait.jpg),
        # lightly zoomed (1.06x) on the face so she fills the icon; the
        # artwork's own composition is preserved — no redraw, no imitation.
        src = Image.open(ROOT / "testdata" / "media" / "portrait.jpg").convert("RGB")
        w, h = src.size
        side = min(w, h) / 1.06
        cx, cy = w * 0.5, h * 0.45
        box = (int(cx - side / 2), int(cy - side / 2), int(cx + side / 2), int(cy + side / 2))
        box = (max(0, box[0]), max(0, box[1]), min(w, box[2]), min(h, box[3]))
        im = src.crop(box).resize((s, s), Image.LANCZOS)
    else:
        raise ValueError(name)
    # squircle mask
    out = Image.new("RGBA", (s, s), (0, 0, 0, 0))
    out.paste(im.convert("RGBA"), (0, 0), squircle_mask(s))
    return out


def main():
    for variant in ("vanilla", "christmas", "alya", "sakura", "ocean"):
        master = base_variant(variant)
        for density, px in DENSITIES.items():
            folder = RES / f"mipmap-{density}"
            folder.mkdir(parents=True, exist_ok=True)
            master.resize((px, px), Image.LANCZOS).save(folder / f"ic_launcher_{variant}.png")
        print("variant", variant)
    print("done")


if __name__ == "__main__":
    main()
