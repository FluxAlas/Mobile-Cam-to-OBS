#!/usr/bin/env python3
"""Generate Android adaptive and legacy launcher icons from the source lens image."""

import os
from PIL import Image, ImageDraw

SRC = (
    "/home/alas/.gemini/antigravity/brain/"
    "93092e87-f36a-4853-8805-025af238f410/.user_uploaded/"
    "media_1798723927176_388c96e6.jpg"
)
RES_DIR = "/home/alas/Projects/Mobile-Cam-to-OBS/android-app/app/src/main/res"
BG_COLOR = (9, 15, 27)  # #090F1B matches uploaded icon corners

LEGACY_SIZES = {
    "mipmap-mdpi": 48,
    "mipmap-hdpi": 72,
    "mipmap-xhdpi": 96,
    "mipmap-xxhdpi": 144,
    "mipmap-xxxhdpi": 192,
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
    mask = Image.new("L", (size * 2, size * 2), 0)
    draw = ImageDraw.Draw(mask)
    draw.ellipse((0, 0, size * 2 - 1, size * 2 - 1), fill=255)
    mask = mask.resize((size, size), resample=Image.Resampling.LANCZOS)
    out = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    out.paste(img.convert("RGBA"), (0, 0), mask)
    return out


def make_adaptive_fg(src_rgb: Image.Image, target_px: int) -> Image.Image:
    # The lens circle in the 1024x1024 image occupies ~62% of the frame,
    # centered cleanly; scaling to 92% of the 108dp canvas places the outer ring
    # comfortably inside Android's 66dp/72dp adaptive safe zone with zero clipping.
    canvas = Image.new("RGBA", (target_px, target_px), (*BG_COLOR, 255))
    inner = int(round(target_px * 0.82))
    resized = src_rgb.resize((inner, inner), resample=Image.Resampling.LANCZOS)
    off = (target_px - inner) // 2
    canvas.paste(resized, (off, off))
    return canvas


def main():
    src = Image.open(SRC).convert("RGB")
    # Remove old vector placeholder drawable if desired (keep ic_camera_notif)
    old_vec = os.path.join(RES_DIR, "drawable", "ic_launcher.xml")
    if os.path.exists(old_vec):
        os.remove(old_vec)

    # Adaptive icon XMLs
    anydpi = os.path.join(RES_DIR, "mipmap-anydpi-v26")
    os.makedirs(anydpi, exist_ok=True)
    bg_xml_path = os.path.join(RES_DIR, "drawable", "ic_launcher_background.xml")
    os.makedirs(os.path.dirname(bg_xml_path), exist_ok=True)
    with open(bg_xml_path, "w", encoding="utf-8") as f:
        f.write(
            '<?xml version="1.0" encoding="utf-8"?>\n'
            '<shape xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '    android:shape="rectangle">\n'
            '    <solid android:color="@color/bg_midnight" />\n'
            '</shape>\n'
        )

    adaptive_xml = """<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@drawable/ic_launcher_background" />
    <foreground android:drawable="@mipmap/ic_launcher_foreground" />
</adaptive-icon>
"""
    for name in ("ic_launcher.xml", "ic_launcher_round.xml"):
        with open(os.path.join(anydpi, name), "w", encoding="utf-8") as f:
            f.write(adaptive_xml)

    # Legacy square & round PNGs (tightly cropped slightly to ~88% so lens fills nicely)
    crop_m = 64
    tight = src.crop((crop_m, crop_m, src.width - crop_m, src.height - crop_m))

    for folder, px in LEGACY_SIZES.items():
        d = os.path.join(RES_DIR, folder)
        os.makedirs(d, exist_ok=True)
        sq = tight.resize((px, px), resample=Image.Resampling.LANCZOS)
        sq.save(os.path.join(d, "ic_launcher.png"), "PNG", optimize=True)
        make_round_icon(sq).save(os.path.join(d, "ic_launcher_round.png"), "PNG", optimize=True)

    for folder, px in ADAPTIVE_FG_SIZES.items():
        d = os.path.join(RES_DIR, folder)
        os.makedirs(d, exist_ok=True)
        fg = make_adaptive_fg(src, px)
        fg.save(os.path.join(d, "ic_launcher_foreground.png"), "PNG", optimize=True)

    # Save visual preview comparing square, circle-masked adaptive, and squircle
    scratch = "/home/alas/.gemini/antigravity/brain/93092e87-f36a-4853-8805-025af238f410/scratch"
    os.makedirs(scratch, exist_ok=True)
    prev = Image.new("RGB", (660, 240), (30, 36, 48))
    fg_big = make_adaptive_fg(src, 432)
    # Center 66/108 adaptive viewport (~264px -> scale to 180px)
    vp_m = int(round(432 * (1.0 - 66.0 / 108.0) / 2.0))
    vp = fg_big.crop((vp_m, vp_m, 432 - vp_m, 432 - vp_m)).resize((180, 180), Image.Resampling.LANCZOS)
    sq_p = tight.resize((180, 180), Image.Resampling.LANCZOS)
    rd_p = make_round_icon(vp)
    prev.paste(sq_p, (30, 30))
    prev.paste(rd_p, (240, 30), rd_p)
    # Squircle mask preview
    smask = Image.new("L", (360, 360), 0)
    ImageDraw.Draw(smask).rounded_rectangle((0, 0, 359, 359), radius=88, fill=255)
    smask = smask.resize((180, 180), Image.Resampling.LANCZOS)
    prev.paste(vp, (450, 30), smask)
    prev.save(os.path.join(scratch, "preview_app_icons.png"))
    print("Generated all adaptive + legacy icons and preview_app_icons.png")


if __name__ == "__main__":
    main()
