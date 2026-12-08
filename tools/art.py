#!/usr/bin/env python3
"""Draws Loltab's launcher icon and Android TV banner as Android vector drawables.

The icon is the Lolish family icon: the dark rounded tile, the amber Fraunces "L" and the green
dot, exactly as Loltube has them, with a blue globe where Loltube has its play badge.

    pip install fonttools cairosvg
    python3 tools/art.py            # writes the drawables and docs/icon.png, docs/banner.png

The fonts (DM Sans, Fraunces; SIL Open Font License) come from Lolish's Project. They are
downloaded into tools/fonts the first time.
"""
import os
import re
import urllib.request

from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen
from fontTools.ttLib import TTFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
FONTS = os.path.join(ROOT, "tools", "fonts")
FONT_URL = "https://raw.githubusercontent.com/specula-news/Lolishs_Project/main/app/src/main/res/font/{}.ttf"
DRAWABLE = os.path.join(ROOT, "android", "app", "src", "main", "res", "drawable")
DOCS = os.path.join(ROOT, "docs")

TILE = "#2A1E10"
AMBER = "#F0A63A"
GREEN = "#8ED3A2"
BG = "#131110"
CREAM = "#F5EDDD"
GLOBE_LIGHT = "#8CCBFF"
GLOBE = "#3E9BFF"
GLOBE_DARK = "#1F6FD1"
GLOBE_LINES = "#0B1B2E"

# The "L" from Fraunces Black Italic, as Loltube's icon has it (108 × 108 viewport).
L_PATH = open(os.path.join(ROOT, "tools", "l_glyph.txt")).read().strip()

# Lolish's globe (the category icon from Lolish's Project, 24 × 24, stroked). The outer circle
# is left out: the blue disc is the globe's outline.
GLOBE_STROKES = [
    "M12,3c-2.4,2.5 -3.6,5.5 -3.6,9s1.2,6.5 3.6,9",
    "M12,3c2.4,2.5 3.6,5.5 3.6,9s-1.2,6.5 -3.6,9",
    "M3.3,9.5h17.4",
    "M3.3,14.5h17.4",
]


def font(name):
    path = os.path.join(FONTS, name + ".ttf")
    if not os.path.exists(path):
        os.makedirs(FONTS, exist_ok=True)
        urllib.request.urlretrieve(FONT_URL.format(name), path)
    return TTFont(path)


def text_path(ttf, text, x, baseline, size):
    """The outline of [text] at [size] units, starting at [x] on [baseline] (y grows down)."""
    glyphs = ttf.getGlyphSet()
    cmap = ttf.getBestCmap()
    scale = size / ttf["head"].unitsPerEm
    pen = SVGPathPen(glyphs)
    cursor = x
    for ch in text:
        name = cmap[ord(ch)]
        g = glyphs[name]
        g.draw(TransformPen(pen, (scale, 0, 0, -scale, cursor, baseline)))
        cursor += g.width * scale
    return pen.getCommands(), cursor - x


def argb(hex_rgb):
    return "#FF" + hex_rgb.lstrip("#").upper()


def circle(cx, cy, r):
    return f"M{cx - r},{cy}a{r},{r} 0,1 0,{2 * r},0a{r},{r} 0,1 0,{-2 * r},0z"


def rounded(x, y, w, h, r):
    return (
        f"M{x + r},{y}h{w - 2 * r}a{r},{r} 0,0 1,{r},{r}v{h - 2 * r}a{r},{r} 0,0 1,{-r},{r}"
        f"h{-(w - 2 * r)}a{r},{r} 0,0 1,{-r},{-r}v{-(h - 2 * r)}a{r},{r} 0,0 1,{r},{-r}z"
    )


# ── The icon as plain shapes, in the 108 × 108 icon viewport ─────────────────────────────────
GLOBE_CX, GLOBE_CY = 82.0, 82.0
GLOBE_SCALE = 1.42  # the 24-unit globe drawing → about 25 units across


def icon_layers():
    """(kind, data) layers; kind is 'fill', 'gradient' or 'stroke'."""
    tx = GLOBE_CX - 12 * GLOBE_SCALE
    ty = GLOBE_CY - 12 * GLOBE_SCALE
    return [
        ("fill", rounded(0, 0, 108, 108, 24), TILE),
        ("fill", L_PATH, AMBER),
        ("fill", circle(86, 20, 7), GREEN),
        # A ring in the tile's colour keeps the globe apart from the L's foot.
        ("fill", circle(GLOBE_CX, GLOBE_CY, 17.0), TILE),
        ("gradient", circle(GLOBE_CX, GLOBE_CY, 15.5), (GLOBE_CX - 5.4, GLOBE_CY - 6.2, 26.0)),
        ("group", (tx, ty, GLOBE_SCALE), GLOBE_STROKES),
    ]


def vector_paths(indent="\t"):
    out = []
    for kind, data, extra in icon_layers():
        if kind == "fill":
            out.append(f'{indent}<path android:fillColor="{argb(extra)}" android:pathData="{data}" />')
        elif kind == "gradient":
            cx, cy, r = extra
            out.append(
                f'{indent}<path android:pathData="{data}">\n'
                f'{indent}\t<aapt:attr name="android:fillColor">\n'
                f'{indent}\t\t<gradient android:type="radial" android:centerX="{cx}" android:centerY="{cy}" android:gradientRadius="{r}">\n'
                f'{indent}\t\t\t<item android:offset="0" android:color="{argb(GLOBE_LIGHT)}" />\n'
                f'{indent}\t\t\t<item android:offset="0.55" android:color="{argb(GLOBE)}" />\n'
                f'{indent}\t\t\t<item android:offset="1" android:color="{argb(GLOBE_DARK)}" />\n'
                f'{indent}\t\t</gradient>\n'
                f'{indent}\t</aapt:attr>\n'
                f'{indent}</path>'
            )
        elif kind == "group":
            tx, ty, s = data
            out.append(f'{indent}<group android:translateX="{tx:.3f}" android:translateY="{ty:.3f}" android:scaleX="{s}" android:scaleY="{s}">')
            for d in extra:
                out.append(
                    f'{indent}\t<path android:pathData="{d}" android:strokeColor="{argb(GLOBE_LINES)}" '
                    f'android:strokeWidth="1.8" android:strokeLineCap="round" android:strokeLineJoin="round" />'
                )
            out.append(f"{indent}</group>")
    return "\n".join(out)


def svg_paths():
    out = ['<defs><radialGradient id="globe" gradientUnits="userSpaceOnUse" cx="{}" cy="{}" r="{}">'.format(*icon_layers()[4][2]) +
           f'<stop offset="0" stop-color="{GLOBE_LIGHT}"/><stop offset="0.55" stop-color="{GLOBE}"/>'
           f'<stop offset="1" stop-color="{GLOBE_DARK}"/></radialGradient></defs>']
    for kind, data, extra in icon_layers():
        if kind == "fill":
            out.append(f'<path fill="{extra}" d="{data}"/>')
        elif kind == "gradient":
            out.append(f'<path fill="url(#globe)" d="{data}"/>')
        elif kind == "group":
            tx, ty, s = data
            out.append(f'<g transform="translate({tx},{ty}) scale({s})" fill="none" stroke="{GLOBE_LINES}" '
                       f'stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">')
            out += [f'<path d="{d}"/>' for d in extra]
            out.append("</g>")
    return "".join(out)


HEADER = '<?xml version="1.0" encoding="utf-8"?>\n<!-- Generated by tools/art.py from the Lolish fonts. -->\n'


def write_icon():
    xml = (
        HEADER
        + '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
        + '\txmlns:aapt="http://schemas.android.com/aapt"\n'
        + '\tandroid:width="108dp"\n\tandroid:height="108dp"\n'
        + '\tandroid:viewportWidth="108"\n\tandroid:viewportHeight="108">\n'
        + vector_paths()
        + "\n</vector>\n"
    )
    with open(os.path.join(DRAWABLE, "ic_launcher.xml"), "w") as f:
        f.write(xml)
    return f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108">{svg_paths()}</svg>'


def write_banner():
    # Same layout as Loltube's banner: an 88-unit tile on the left, the name in DM Sans Bold.
    tile, tx, ty = 88.0, 34.0, 46.0
    s = tile / 108.0
    # Loltube's name is set at 50 units; keep that unless "Loltab" would run past x = 302.
    dm = font("dmsans_bold")
    _, unit_width = text_path(dm, "Loltab", 0.0, 0.0, 1.0)
    size = min(50.0, (302.0 - 139.0) / unit_width)
    word, width = text_path(dm, "Loltab", 139.0, 106.0, size)
    xml = (
        HEADER
        + '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
        + '\txmlns:aapt="http://schemas.android.com/aapt"\n'
        + '\tandroid:width="320dp"\n\tandroid:height="180dp"\n'
        + '\tandroid:viewportWidth="320"\n\tandroid:viewportHeight="180">\n'
        + f'\t<path android:fillColor="{argb(BG)}" android:pathData="M0,0h320v180h-320z" />\n'
        + f'\t<group android:translateX="{tx}" android:translateY="{ty}" android:scaleX="{s:.5f}" android:scaleY="{s:.5f}">\n'
        + vector_paths("\t\t")
        + "\n\t</group>\n"
        + f'\t<path android:fillColor="{argb(CREAM)}" android:pathData="{word}" />\n'
        + "</vector>\n"
    )
    with open(os.path.join(DRAWABLE, "banner.xml"), "w") as f:
        f.write(xml)
    assert 139 + width <= 302.5, "the name is too wide for the banner"
    return (
        '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 320 180">'
        f'<rect width="320" height="180" fill="{BG}"/>'
        f'<g transform="translate({tx},{ty}) scale({s})">{svg_paths()}</g>'
        f'<path fill="{CREAM}" d="{word}"/></svg>'
    )


def main():
    os.makedirs(DRAWABLE, exist_ok=True)
    os.makedirs(DOCS, exist_ok=True)
    icon_svg = write_icon()
    banner_svg = write_banner()
    with open(os.path.join(DOCS, "icon.svg"), "w") as f:
        f.write(icon_svg)
    try:
        import cairosvg

        cairosvg.svg2png(bytestring=icon_svg.encode(), write_to=os.path.join(DOCS, "icon.png"), output_width=432, output_height=432)
        cairosvg.svg2png(bytestring=banner_svg.encode(), write_to=os.path.join(DOCS, "banner.png"), output_width=960, output_height=540)
    except ImportError:
        print("cairosvg not installed: skipped the PNG previews")
    print("Wrote ic_launcher.xml, banner.xml and the previews.")


if __name__ == "__main__":
    main()
