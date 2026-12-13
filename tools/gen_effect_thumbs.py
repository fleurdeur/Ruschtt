"""Generates missing effect-library thumbnails (thumb/<key>.webp).

Schnitt's tiles resolve to ``effects/thumb/<key>.webp``; bundled XML effects
without one render as a red placeholder box. This script finds imported
am-effects whose thumbnail is missing and renders a split before/after tile
(left: source, right: effect applied) from the repo's own test image, using
keyword transforms for the effect family. AE controls (Angle/Point/Slider…)
have no pixel effect of their own, so they get a representative tile.

Run from the repo root:  python tools/gen_effect_thumbs.py [--all-ae]
"""
import hashlib
import json
import pathlib
import re
import sys

import numpy as np
from PIL import Image, ImageDraw, ImageEnhance, ImageFilter, ImageOps

ROOT = pathlib.Path(__file__).resolve().parent.parent
ASSETS = ROOT / "shared" / "assets"
THUMB = ASSETS / "effects" / "thumb"
BASE = ROOT / "testdata" / "media" / "test-image.jpg"
SIZE = 128


def norm(s: str) -> str:
    return re.sub(r"[^a-z0-9]", "", s.lower())


def decode_effect_id(raw: str) -> str:
    # Mirrors AmEffectImporter.decodeEffectId: hex-encoded ids decode to text.
    if len(raw) < 16 or len(raw) % 2 or not re.fullmatch(r"[0-9a-fA-F]+", raw):
        return raw
    try:
        text = bytes.fromhex(raw).decode("utf-8")
    except Exception:
        return raw
    return text if text.startswith(("com.", "absent.")) else raw


def effect_key(effect_id: str) -> str:
    slug = re.sub(r"[^a-z0-9]", "", effect_id.split(".")[-1].lower())
    return "am-" + slug + "-" + hashlib.sha256(effect_id.encode()).hexdigest()[:4]


def native_names() -> set:
    names = set()
    for p in (ASSETS / "effects").glob("*.json"):
        if p.name in ("index.json", "releases.json"):
            continue
        try:
            d = json.loads(p.read_text(encoding="utf-8"))
        except Exception:
            continue
        if isinstance(d, dict) and d.get("name"):
            names.add(norm(d["name"]))
    return names


def draw_portrait() -> Image.Image:
    """Flat anime-style portrait drawn with PIL (no external art): silver-pink
    hair, blue eyes, red ribbon — a representative face for effect previews.
    If testdata/media/portrait.jpg exists it is used instead (see load_base)."""
    from PIL import ImageDraw as D

    s = 512
    grad = np.zeros((s, s, 3), np.float32)
    left = np.array([246, 239, 230], np.float32)
    right = np.array([176, 205, 224], np.float32)
    for x in range(s):
        grad[:, x] = left + (right - left) * (x / s)
    im = Image.fromarray(grad.astype(np.uint8))
    d = D.Draw(im, "RGBA")
    skin, skin_shadow = (255, 234, 217), (243, 205, 180)
    hair, hair_dark = (227, 215, 228), (203, 184, 204)
    # shoulders + neck
    d.polygon([(80, 512), (150, 428), (362, 428), (432, 512)], fill=(239, 230, 218))
    d.rounded_rectangle([224, 320, 288, 410], 18, fill=skin_shadow)
    # hair mass behind the head
    d.ellipse([52, 24, 460, 470], fill=hair)
    d.rounded_rectangle([52, 200, 124, 512], 30, fill=hair)
    d.rounded_rectangle([388, 200, 460, 512], 30, fill=hair)
    # face
    d.ellipse([134, 118, 378, 428], fill=skin)
    d.ellipse([122, 258, 152, 308], fill=skin)
    d.ellipse([360, 258, 390, 308], fill=skin)
    # bangs + strand shading
    d.polygon([(134, 118), (378, 118), (378, 196), (332, 226), (292, 192), (256, 232), (220, 192), (180, 226), (134, 196)], fill=hair)
    for x in (92, 420):
        for i in range(5):
            d.line([(x + i * 8, 210), (x - 6 + i * 8, 470)], fill=hair_dark, width=5)
    for cx, cy in ((188, 268), (324, 268)):
        # anime eye: white, tall blue iris, highlights, thick upper lash
        d.ellipse([cx - 27, cy - 34, cx + 27, cy + 30], fill=(255, 255, 255))
        d.ellipse([cx - 18, cy - 26, cx + 18, cy + 26], fill=(111, 182, 232))
        d.ellipse([cx - 18, cy + 2, cx + 18, cy + 26], fill=(46, 127, 196))
        d.ellipse([cx - 8, cy - 10, cx + 8, cy + 10], fill=(24, 52, 96))
        d.ellipse([cx - 12, cy - 18, cx - 2, cy - 8], fill=(255, 255, 255))
        d.ellipse([cx + 4, cy + 10, cx + 12, cy + 18], fill=(255, 255, 255, 200))
        d.arc([cx - 30, cy - 40, cx + 30, cy + 26], start=180, end=405, fill=(74, 44, 40), width=8)
        d.arc([cx - 44, cy - 52, cx + 44, cy - 18], start=200, end=340, fill=(150, 96, 84), width=5)
    d.line([(252, 318), (246, 334), (256, 338)], fill=(214, 150, 128), width=4)
    d.arc([238, 338, 274, 364], start=15, end=165, fill=(196, 102, 116), width=5)
    for cx in (168, 344):
        d.ellipse([cx - 26, 300, cx + 26, 326], fill=(255, 150, 160, 90))
    # red side ribbon like the reference portrait
    d.polygon([(92, 252), (44, 222), (52, 272)], fill=(232, 75, 95))
    d.polygon([(92, 252), (140, 222), (132, 272)], fill=(232, 75, 95))
    d.polygon([(84, 262), (66, 338), (88, 330), (96, 282)], fill=(232, 75, 95))
    d.polygon([(102, 262), (118, 338), (98, 330), (92, 282)], fill=(214, 58, 80))
    d.ellipse([80, 240, 104, 264], fill=(196, 44, 64))
    # collar + bow tie
    d.polygon([(200, 428), (256, 492), (224, 512), (176, 452)], fill=(255, 255, 255))
    d.polygon([(312, 428), (256, 492), (288, 512), (336, 452)], fill=(255, 255, 255))
    d.polygon([(250, 468), (204, 446), (208, 492)], fill=(220, 60, 78))
    d.polygon([(262, 468), (308, 446), (304, 492)], fill=(220, 60, 78))
    d.rounded_rectangle([244, 458, 268, 480], 5, fill=(180, 36, 54))
    return im


def load_base() -> Image.Image:
    portrait = None
    for ext in ("jpg", "jpeg", "png", "webp"):
        candidate = ROOT / "testdata" / "media" / f"portrait.{ext}"
        if candidate.exists():
            portrait = candidate
            break
    im = Image.open(portrait).convert("RGB") if portrait else draw_portrait()
    w, h = im.size
    side = min(w, h)
    im = im.crop(((w - side) // 2, (h - side) // 2, (w + side) // 2, (h + side) // 2))
    return im.resize((SIZE * 2, SIZE * 2), Image.LANCZOS)


def arr(im: Image.Image) -> np.ndarray:
    return np.asarray(im).astype(np.float32)


def img(a: np.ndarray) -> Image.Image:
    return Image.fromarray(np.clip(a, 0, 255).astype(np.uint8))


def warp(im: Image.Image, fn) -> Image.Image:
    """fn(xs, ys) -> (srcx, srcy) normalized 0..1 sample coordinates."""
    w, h = im.size
    ys, xs = np.mgrid[0:h, 0:w].astype(np.float32)
    sx, sy = fn(xs / w, ys / h)
    src = arr(im)
    xi = np.clip((sx * w).astype(int), 0, w - 1)
    yi = np.clip((sy * h).astype(int), 0, h - 1)
    return img(src[yi, xi])


def swirl(im: Image.Image, strength=6.0, cx=0.5, cy=0.5, radius=0.45):
    def fn(xs, ys):
        dx, dy = xs - cx, ys - cy
        r = np.sqrt(dx * dx + dy * dy)
        a = strength * np.exp(-(r / radius) ** 2)
        cos, sin = np.cos(a), np.sin(a)
        return cx + dx * cos - dy * sin, cy + dx * sin + dy * cos
    return warp(im, fn)


def wave(im: Image.Image, amp=0.03, freq=10.0, vertical=True):
    if vertical:
        return warp(im, lambda xs, ys: (xs, ys + amp * np.sin(2 * np.pi * freq * xs)))
    return warp(im, lambda xs, ys: (xs + amp * np.sin(2 * np.pi * freq * ys), ys))


def spiral_zoom(im: Image.Image, zoom=0.03):
    return warp(im, lambda xs, ys: (0.5 + (xs - 0.5) * (1 - zoom), 0.5 + (ys - 0.5) * (1 - zoom)))


def barrel(im: Image.Image, k=0.35):
    def fn(xs, ys):
        dx, dy = xs - 0.5, ys - 0.5
        r2 = dx * dx + dy * dy
        f = 1 + k * r2
        return 0.5 + dx * f, 0.5 + dy * f
    return warp(im, fn)


def noise_tex(size, seed=7, octaves=4):
    rng = np.random.default_rng(seed)
    out = np.zeros((size, size), np.float32)
    amp, total = 1.0, 0.0
    for o in range(octaves):
        n = 4 * (2 ** o)
        small = Image.fromarray((rng.random((n, n)) * 255).astype(np.uint8)).resize((size, size), Image.BICUBIC)
        out += arr(small.convert("L")) * amp
        total += amp
        amp *= 0.55
    return out / total


def tint(im: Image.Image, rgb):
    a = arr(im) * (np.array(rgb, np.float32) / 255.0) * 1.35
    gray = a.mean(axis=2, keepdims=True)
    return img(gray * 0.25 + a * 0.75)


def tritone(im: Image.Image, shadows=(24, 16, 64), mids=(255, 64, 128), highs=(255, 240, 200)):
    g = arr(im).mean(axis=2) / 255.0
    lo = np.array(shadows, np.float32); mid = np.array(mids, np.float32); hi = np.array(highs, np.float32)
    a = np.where(g[..., None] < 0.5, lo + (mid - lo) * (g[..., None] * 2), mid + (hi - mid) * ((g[..., None] - 0.5) * 2))
    return img(a)


def duotone(im: Image.Image, dark=(10, 10, 40), light=(255, 220, 160)):
    g = arr(im).mean(axis=2, keepdims=True) / 255.0
    return img(np.array(dark, np.float32) + (np.array(light, np.float32) - np.array(dark, np.float32)) * g)


def hue_shift(im: Image.Image, deg=120):
    hsv = im.convert("HSV")
    h = np.asarray(hsv).astype(np.float32)
    h[..., 0] = (h[..., 0] + deg * 255 / 360) % 255
    return Image.fromarray(h.astype(np.uint8), "HSV").convert("RGB")


def apply_effect(base: Image.Image, effect_id: str, name: str) -> Image.Image:
    """Representative render of the effect family on the base image."""
    stem = effect_id.split(".")[-1].lower()
    label = (stem + " " + name).lower()
    a = arr(base)

    def has(*keys):
        return any(k in label for k in keys)

    if stem == "ae4colorgradient":
        out = a.copy()
        out[:SIZE, :SIZE] *= [1.2, 0.5, 0.5]
        out[:SIZE, SIZE:] *= [0.5, 1.2, 0.5]
        out[SIZE:, :SIZE] *= [0.5, 0.5, 1.3]
        out[SIZE:, SIZE:] *= [1.2, 1.1, 0.4]
        return img(out)
    if stem == "aeanglecontrol":
        return warp(base, lambda xs, ys: (0.5 + (xs - 0.5) * 0.85, 0.5 + (ys - 0.5) * 0.85))
    if stem == "aeapplycolorlut":
        return img(a * [1.15, 0.95, 0.8] + [10, 0, 20])
    if stem in ("aeaudiospectrum", "aeaudiowaveform"):
        dim = ImageEnhance.Brightness(base).enhance(0.55)
        d = ImageDraw.Draw(dim)
        if "waveform" in stem:
            pts = [(x, base.height / 2 + 22 * np.sin(x / 9.0)) for x in range(0, dim.width, 3)]
            d.line(pts, fill=(255, 90, 160), width=3)
        else:
            rng = np.random.default_rng(3)
            for i in range(24):
                x = 8 + i * (dim.width - 16) // 24
                hgt = int(rng.random() * dim.height * 0.55) + 8
                d.rectangle([x, dim.height - hgt, x + 6, dim.height], fill=(255, 120, 60))
        return dim
    if stem == "aecarddance":
        tiles = []
        cells = base.resize((SIZE * 2, SIZE * 2))
        for i in range(4):
            for j in range(4):
                tile = cells.crop((j * 64, i * 64, j * 64 + 64, i * 64 + 64)).rotate(18 * ((i + j) % 3 - 1), expand=False, fillcolor=(20, 20, 30))
                tiles.append(tile)
        out = Image.new("RGB", base.size, (20, 20, 30))
        for k, tile in enumerate(tiles):
            out.paste(tile, ((k % 4) * 64, (k // 4) * 64))
        return out
    if stem == "aecardwipe":
        left = base.crop((0, 0, SIZE, base.height)); right = base.crop((SIZE, 0, base.width, base.height))
        out = base.copy()
        out.paste(right.rotate(4, fillcolor=(15, 15, 25)), (SIZE // 2, 0))
        out.paste(left, (0, 0))
        return out
    if stem == "aecheckboxcontrol":
        d = ImageDraw.Draw(base)
        d.rectangle([SIZE - 46, 14, SIZE - 14, 46], fill=(255, 255, 255))
        d.line([SIZE - 38, 30, SIZE - 28, 40, SIZE - 18, 20], fill=(40, 200, 90), width=5)
        return base
    if stem == "aecolorcontrol":
        return tint(base, (255, 150, 190))
    if stem == "aedirectionalblur":
        return img(arr(base.filter(ImageFilter.BoxBlur(2))) * 0.7 + arr(base.filter(ImageFilter.BoxBlur(6))) * 0.3)
    if stem == "aedisplacementmap":
        n = noise_tex(base.width, 11) / 255.0
        nx = np.roll(n, 3, axis=1)
        ny = np.roll(n, 5, axis=0)
        def displace(xs, ys):
            xi = np.clip((xs * (base.width - 1)).astype(int), 0, base.width - 1)
            yi = np.clip((ys * (base.height - 1)).astype(int), 0, base.height - 1)
            return xs + (nx[yi, xi] - 0.5) * 0.07, ys + (ny[yi, xi] - 0.5) * 0.07
        return warp(base, displace)
    if stem == "aedropshadow":
        sh = ImageOps.invert(base.convert("L")).convert("RGB")
        out = base.copy()
        dark = ImageEnhance.Brightness(sh).enhance(0.35)
        out.paste(dark, (10, 12))
        out.paste(base, (0, 0))
        return out
    if stem == "aeelement":
        return barrel(base, 0.3)
    if stem == "aefill":
        return img(a * 0.25 + np.array([255, 60, 170], np.float32) * 0.75 * (a.mean(axis=2, keepdims=True) / 255 + 0.25))
    if stem == "aefractalnoise":
        n = noise_tex(base.width, 5) / 255.0
        return img(a * (0.45 + n[..., None] * 0.9))
    if stem == "aehuesat":
        return hue_shift(base, 140)
    if stem == "aeinvert":
        return ImageOps.invert(base)
    if stem == "aelevels":
        lo, hi = np.percentile(a, 12), np.percentile(a, 97)
        return img((a - lo) * 255 / max(hi - lo, 1))
    if stem == "aelinearwipe":
        grad = np.tile(np.linspace(0, 1, base.width, dtype=np.float32), (base.height, 1))[..., None]
        return img(a * grad + np.array([15, 20, 45], np.float32) * (1 - grad))
    if stem == "aeliquify":
        return swirl(base, 5.0)
    if stem == "aelumetri":
        warm = a * [1.18, 1.0, 0.78] + [12, 4, -8]
        return img(warm)
    if stem == "aemeshwarp":
        return warp(base, lambda xs, ys: (xs + 0.05 * np.sin(2 * np.pi * ys * 2), ys + 0.05 * np.cos(2 * np.pi * xs * 2)))
    if stem == "aeopticalflares":
        glow = arr(base.filter(ImageFilter.GaussianBlur(9)))
        flare = np.clip(a + glow * 1.1 + 70, 0, 255)
        return img(flare)
    if stem == "aeoptics":
        return barrel(base, 0.55)
    if stem == "aepointcontrol":
        out = base.copy()
        d = ImageDraw.Draw(out)
        d.line([base.width // 2, 0, base.width // 2, base.height], fill=(255, 210, 60), width=3)
        d.ellipse([base.width // 2 - 9, base.height // 2 - 9, base.width // 2 + 9, base.height // 2 + 9], outline=(255, 210, 60), width=3)
        return out
    if stem == "aeradialblur":
        acc = a.copy()
        for s in (0.97, 0.94, 0.9):
            acc += arr(spiral_zoom(base, 1 - s))
        return img(acc / 4)
    if stem == "aeshatter":
        blocks = []
        cells = base.crop((0, 0, base.width, base.height))
        for i in range(4):
            for j in range(4):
                blocks.append(cells.crop((j * 64, i * 64, j * 64 + 64, i * 64 + 64)))
        out = Image.new("RGB", base.size, (12, 12, 20))
        rng = np.random.default_rng(9)
        for k, b in enumerate(blocks):
            ox, oy = int(rng.integers(-14, 15)), int(rng.integers(-14, 15))
            out.paste(b.rotate(int(rng.integers(-16, 17)), fillcolor=(12, 12, 20)), ((k % 4) * 64 + ox, (k // 4) * 64 + oy))
        return out
    if stem == "aeslidercontrol":
        out = base.copy()
        d = ImageDraw.Draw(out)
        y = base.height - 26
        d.line([18, y, base.width - 18, y], fill=(255, 255, 255), width=4)
        d.ellipse([base.width // 2 - 10, y - 10, base.width // 2 + 10, y + 10], fill=(255, 170, 60))
        return out
    if stem == "aetextevo":
        out = ImageEnhance.Color(base).enhance(1.25)
        d = ImageDraw.Draw(out)
        d.text((14, base.height - 34), "TEXT", fill=(255, 255, 255))
        return out
    if stem == "aetint":
        return duotone(base, (20, 10, 45), (255, 120, 170))
    if stem == "aetritone":
        return tritone(base)
    if stem == "aetwirl":
        return swirl(base, 7.0)
    if stem == "aeupscale":
        return base.filter(ImageFilter.UnsharpMask(radius=2, percent=140, threshold=2))
    if stem == "aevibrance":
        return ImageEnhance.Color(base).enhance(1.7)
    if stem == "aewarp":
        return wave(base, 0.035, 3.0)
    if stem == "aewavewarp":
        return wave(base, 0.02, 9.0)
    if stem.startswith("ae") or stem in ("carddance", "cardwipe"):
        return img(a * [1.08, 1.02, 0.95])

    # Generic families for the rest of External.
    if has("invert", "negative", "solar"): return ImageOps.invert(base)
    if has("hue", "rainbow", "chromatic"): return hue_shift(base, 110)
    if has("blur", "soften", "bokeh", "frost"): return base.filter(ImageFilter.GaussianBlur(4))
    if has("motionblur", "directional"): return img(arr(base.filter(ImageFilter.BoxBlur(3))) * 0.5 + a * 0.5)
    if has("glow", "bloom", "flare", "shine", "lightleak", "vignette"):
        g = arr(base.filter(ImageFilter.GaussianBlur(8)))
        return img(np.clip(a + g * 0.85, 0, 255)) if "vignette" not in label else img(a * (0.55 + 0.45 * np.tile(np.linspace(1, 0.4, base.width, dtype=np.float32), (base.height, 1))[..., None]))
    if has("shadow"): return ImageEnhance.Brightness(base).enhance(0.55)
    if has("poster", "threshold", "posterize"): return ImageOps.posterize(base, 3)
    if has("pixel", "mosaic", "censor"): 
        small = base.resize((32, 32), Image.BILINEAR)
        return small.resize(base.size, Image.NEAREST)
    if has("swirl", "twirl", "whirl"): return swirl(base, 5.5)
    if has("wave", "ripple", "water"): return wave(base, 0.025, 8.0)
    if has("fisheye", "barrel", "sphere", "lens"): return barrel(base, 0.45)
    if has("glitch", "rgbshift", "datamosh", "vhs"):
        out = a.copy(); out[..., 0] = np.roll(a[..., 0], 6, axis=1); out[..., 2] = np.roll(a[..., 2], -6, axis=1)
        return img(out)
    if has("noise", "grain", "fractal"):
        n = noise_tex(base.width, 4) / 255.0
        return img(a * (0.6 + n[..., None] * 0.7))
    if has("tint", "duotone", "tritone", "gradientmap", "colormap"): return duotone(base, (15, 15, 50), (255, 210, 150))
    if has("fill", "solid", "maskcolor"): return tint(base, (255, 80, 170))
    if has("levels", "contrast", "curves", "lut", "lumetri", "grade", "color"): return ImageEnhance.Contrast(base).enhance(1.35)
    if has("satur", "vibrance", "vivid"): return ImageEnhance.Color(base).enhance(1.8)
    if has("sharpen", "detail", "upscale"): return base.filter(ImageFilter.UnsharpMask(radius=2, percent=130, threshold=2))
    if has("sketch", "edge", "outline", "pencil"):
        e = base.convert("L").filter(ImageFilter.FIND_EDGES)
        return ImageOps.colorize(e, black=(30, 30, 40), white=(255, 245, 230))
    if has("text"): return ImageEnhance.Color(base).enhance(1.2)
    if has("3d", "cube", "perspective"): return barrel(base, 0.25)
    if has("mirror", "reflect"): return ImageOps.mirror(base)
    if has("tile", "repeat", "kaleido"):
        q = base.crop((0, 0, base.width // 2, base.height // 2))
        out = Image.new("RGB", base.size)
        for i in range(2):
            for j in range(2):
                out.paste(ImageOps.mirror(q) if (i + j) % 2 else q, (i * base.width // 2, j * base.height // 2))
        return out
    return img(a * [1.07, 1.02, 0.96])


def main():
    only_ae = "--all-ae" in sys.argv
    natives = native_names()
    base = load_base()
    made = 0
    for p in sorted((ASSETS / "am-effects").glob("*.xml")):
        text = p.read_text(encoding="utf-8", errors="ignore")
        m = re.search(r'<effect\s[^>]*\bid="([^"]+)"', text)
        if not m:
            continue
        eid = decode_effect_id(m.group(1))
        nm = re.search(r'<effect\s[^>]*\bname-en="([^"]+)"', text) or re.search(r'<effect\s[^>]*\bname="([^"]+)"', text)
        name = nm.group(1) if nm else eid.split(".")[-1]
        is_ae = p.name.startswith("ae-")
        if only_ae and not is_ae:
            continue
        if not is_ae and norm(name) in natives:
            continue
        key = effect_key(eid)
        out_path = THUMB / (key + ".webp")
        if out_path.exists():
            continue
        effected = apply_effect(base, eid, name)
        right = effected.resize((SIZE, SIZE))
        tile = Image.new("RGB", (SIZE, SIZE))
        tile.paste(base.crop((0, 0, base.width // 2, base.height)).resize((SIZE // 2, SIZE)), (0, 0))
        tile.paste(right.crop((right.width // 2, 0, right.width, right.height)), (SIZE // 2, 0))
        tile.save(out_path, "WEBP", quality=82)
        made += 1
        print("thumb", key, name)
    # Eye Blink + Hair Flow tiles come from the portrait guides too: closed-eye
    # crease lines and hair-region sway, split before/after like the rest.
    from PIL import ImageDraw as D

    def split_tile(effected: Image.Image) -> Image.Image:
        right = effected.resize((SIZE, SIZE))
        tile = Image.new("RGB", (SIZE, SIZE))
        tile.paste(base.crop((0, 0, base.width // 2, base.height)).resize((SIZE // 2, SIZE)), (0, 0))
        tile.paste(right.crop((right.width // 2, 0, right.width, right.height)), (SIZE // 2, 0))
        return tile

    blinked = base.copy()
    bd = D.Draw(blinked)
    for cx in (base.width * 0.367, base.width * 0.633):
        cy = base.height * 0.524
        bd.line([(cx - 26, cy - 6), (cx, cy + 8), (cx + 26, cy - 6)], fill=(74, 44, 40), width=5)
        bd.line([(cx - 20, cy - 16), (cx, cy - 6), (cx + 20, cy - 16)], fill=(150, 96, 84), width=3)
    split_tile(blinked).save(THUMB / "eyeblink.webp", "WEBP", quality=82)
    print("thumb eyeblink (guide)")
    hair_wave = warp(base, lambda xs, ys: (xs + 0.045 * np.sin(2 * np.pi * 3 * xs + ys * 9) * np.clip(1.4 - ys * 1.8, 0, 1), ys))
    split_tile(hair_wave).save(THUMB / "hairflow.webp", "WEBP", quality=82)
    print("thumb hairflow (guide)")
    print("generated", made)


if __name__ == "__main__":
    main()
