#!/usr/bin/env python3
"""Extract mobile-cam-obs-icons.zip and generate adaptive + legacy Android icons."""

import io
import os
import zipfile
from PIL import Image, ImageDraw

ZIP_PATH = (
    "/home/alas/.gemini/antigravity/brain/"
    "93092e87-f36a-4853-8805-025af238f410/.user_uploaded/"
    "media_1798726321617_3ae24cf9.zip"
)
RES_DIR = "/home/alas/Projects/Mobile-Cam-to-OBS/android-app/app/src/main/res"
BG_HEX = "#070F1C"
BG_COLOR = (7, 15, 28)

LEGACY_MAP = {
    "mipmap-mdpi": ("icon-48.png", 48),
    "mipmap-hdpi": ("icon-72.png", 72),
    "mipmap-xhdpi": ("icon-96.png", 96),
    "mipmap-xxhdpi": ("icon-144.png", 144),
    "mipmap-xxxhdpi": ("icon-192.png", 192),
}

ADAPTIVE_FG_SIZES = {
    "mipmap-mdpi": 108,
    "mipmap-hdpi": 162,
    "mipmap-xhdpi": 216,
    "mipmap-xxhdpi": 324,
    "mipmap-xxxhdpi": 432,
}


def make_round_icon(img: Image.Image) -> Image.Image:
    size = img.size[0]
    mask = Image.new("L", (size * 4, size * 4), 0)
    draw = ImageDraw.Draw(mask)
    draw.ellipse((0, 0, size * 4 - 1, size * 4 - 1), fill=255)
    mask = mask.resize((size, size), resample=Image.Resampling.LANCZOS)
    out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    out.paste(img.convert("RGBA"), (0, 0), mask)
    return out


def make_adaptive_fg(src_1024: Image.Image, target_px: int) -> Image.Image:
    # Brackets reach ~0.495*W from center; scaling to 0.64 inside the 108dp canvas
    # keeps all 4 white brackets, gold sparkle, and REC dot fully visible even
    # inside strict circular adaptive masks. Feather the outer 6% edge smoothly
    # into transparent so the #070F1C background layer blends with zero visible seam.
    canvas = Image.new("RGBA", (target_px, target_px), (0, 0, 0, 0))
    inner = int(round(target_px * 0.64))
    resized = src_1024.resize((inner, inner), resample=Image.Resampling.LANCZOS).convert("RGBA")
    mask = Image.new("L", (inner, inner), 255)
    feather = max(4, inner // 12)
    px = mask.load()
    for y in range(inner):
        dy = min(y, inner - 1 - y)
        ay = 1.0 if dy >= feather else dy / float(feather)
        for x in range(inner):
            dx = min(x, inner - 1 - x)
            ax = 1.0 if dx >= feather else dx / float(feather)
            px[x, y] = int(round(255.0 * min(ax, ay)))
    off = (target_px - inner) // 2
    canvas.paste(resized, (off, off), mask)
    return canvas


def main():
    # Ensure no stale old launcher icon drawables remain
    for stale in ("ic_launcher.xml", "ic_launcher.png", "ic_launcher_round.png"):
        p = os.path.join(RES_DIR, "drawable", stale)
        if os.path.exists(p):
            os.remove(p)

    # Background drawable matching icon corner tone #070F1C (HyperOS 2 safe)
    bg_xml_path = os.path.join(RES_DIR, "drawable", "ic_launcher_background.xml")
    os.makedirs(os.path.dirname(bg_xml_path), exist_ok=True)
    with open(bg_xml_path, "w", encoding="utf-8") as f:
        f.write(
            '<?xml version="1.0" encoding="utf-8"?>\n'
            '<shape xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '    android:shape="rectangle">\n'
            f'    <solid android:color="{BG_HEX}" />\n'
            '</shape>\n'
        )

    anydpi = os.path.join(RES_DIR, "mipmap-anydpi-v26")
    os.makedirs(anydpi, exist_ok=True)
    adaptive_xml = """<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@drawable/ic_launcher_background" />
    <foreground android:drawable="@mipmap/ic_launcher_foreground" />
</adaptive-icon>
"""
    for name in ("ic_launcher.xml", "ic_launcher_round.xml"):
        with open(os.path.join(anydpi, name), "w", encoding="utf-8") as f:
            f.write(adaptive_xml)

    with zipfile.ZipFile(ZIP_PATH, "r") as zf:
        for folder, (zip_name, px) in LEGACY_MAP.items():
            d = os.path.join(RES_DIR, folder)
            os.makedirs(d, exist_ok=True)
            data = zf.read(zip_name)
            img = Image.open(io.BytesIO(data)).convert("RGB")
            if img.size != (px, px):
                img = img.resize((px, px), resample=Image.Resampling.LANCZOS)
            img.save(os.path.join(d, "ic_launcher.png"), "PNG", optimize=True)
            make_round_icon(img).save(os.path.join(d, "ic_launcher_round.png"), "PNG", optimize=True)

        raw_1024 = Image.open(io.BytesIO(zf.read("icon-1024.png"))).convert("RGB")
        for folder, px in ADAPTIVE_FG_SIZES.items():
            d = os.path.join(RES_DIR, folder)
            os.makedirs(d, exist_ok=True)
            make_adaptive_fg(raw_1024, px).save(
                os.path.join(d, "ic_launcher_foreground.png"), "PNG", optimize=True
            )

        # Save visual preview comparing square, circle adaptive, and squircle adaptive
        scratch = "/home/alas/.gemini/antigravity/brain/93092e87-f36a-4853-8805-025af238f410/scratch"
        os.makedirs(scratch, exist_ok=True)
        prev = Image.new("RGB", (660, 240), (30, 36, 48))
        fg_big = Image.new("RGBA", (432, 432), (*BG_COLOR, 255))
        fg_big = Image.alpha_composite(fg_big, make_adaptive_fg(raw_1024, 432))
        vp_m = int(round(432 * (1.0 - 66.0 / 108.0) / 2.0))
        vp = fg_big.crop((vp_m, vp_m, 432 - vp_m, 432 - vp_m)).resize(
            (180, 180), Image.Resampling.LANCZOS
        )
        sq_p = raw_1024.resize((180, 180), Image.Resampling.LANCZOS)
        rd_p = make_round_icon(vp)
        prev.paste(sq_p, (30, 30))
        prev.paste(rd_p, (240, 30), rd_p)
        smask = Image.new("L", (360, 360), 0)
        ImageDraw.Draw(smask).rounded_rectangle((0, 0, 359, 359), radius=88, fill=255)
        smask = smask.resize((180, 180), Image.Resampling.LANCZOS)
        prev.paste(vp, (450, 30), smask)
        prev.save(os.path.join(scratch, "preview_app_icons.png"))

    print("Extracted mobile-cam-obs-icons.zip -> mipmap-* + adaptive icons + preview_app_icons.png")


if __name__ == "__main__":
    main()
