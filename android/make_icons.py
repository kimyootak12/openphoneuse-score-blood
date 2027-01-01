#!/usr/bin/env python3
"""Builds the Android launcher icon (adaptive + legacy) from the Ghostty ghost character."""
from pathlib import Path
from PIL import Image, ImageDraw

HERE = Path(__file__).resolve().parent
SRC = HERE / "icon-src" / "ghostty-ghost.png"
RES = HERE / "res"
BG = (20, 20, 51, 255)  # dark navy so the light-blue ghost glows

# density -> (launcher px, adaptive foreground px)
DENSITIES = {
    "mdpi": (48, 108),
    "hdpi": (72, 162),
    "xhdpi": (96, 216),
    "xxhdpi": (144, 324),
    "xxxhdpi": (192, 432),
}


def fit(ghost, box_w, box_h):
    scale = min(box_w / ghost.width, box_h / ghost.height)
    w, h = max(1, round(ghost.width * scale)), max(1, round(ghost.height * scale))
    return ghost.resize((w, h), Image.LANCZOS)


def foreground(ghost, size):
    canvas = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    g = fit(ghost, size * 0.56, size * 0.60)
    canvas.alpha_composite(g, ((size - g.width) // 2, (size - g.height) // 2))
    return canvas


def legacy(ghost, size):
    canvas = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    mask = Image.new("L", (size, size), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, size - 1, size - 1], radius=round(size * 0.22), fill=255)
    bg = Image.new("RGBA", (size, size), BG)
    canvas.paste(bg, (0, 0), mask)
    g = fit(ghost, size * 0.68, size * 0.76)
    # Inset a little from the top roundness so the ghost stays inside the mask.
    canvas.alpha_composite(g, ((size - g.width) // 2, round(size * 0.13) + (round(size * 0.76) - g.height) // 2))
    return canvas


def main():
    ghost = Image.open(SRC).convert("RGBA")
    for density, (launcher_px, fg_px) in DENSITIES.items():
        d = RES / f"mipmap-{density}"
        d.mkdir(parents=True, exist_ok=True)
        foreground(ghost, fg_px).save(d / "ic_launcher_foreground.png")
        legacy(ghost, launcher_px).save(d / "ic_launcher.png")
        print("wrote", d)
    (RES / "values" / "colors.xml").write_text(
        '<?xml version="1.0" encoding="utf-8"?>\n<resources>\n    <color name="ic_launcher_background">#141433</color>\n</resources>\n',
        encoding="utf-8",
    )
    (RES / "mipmap-anydpi-v26" / "ic_launcher.xml").write_text(
        '<?xml version="1.0" encoding="utf-8"?>\n'
        '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
        '    <background android:drawable="@color/ic_launcher_background" />\n'
        '    <foreground android:drawable="@mipmap/ic_launcher_foreground" />\n'
        '</adaptive-icon>\n',
        encoding="utf-8",
    )


if __name__ == "__main__":
    main()
