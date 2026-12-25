#!/usr/bin/env python3
"""The Android TV tile (banner) of our apps, all alike: the app's icon, its name in the amber Fraunces and what it is in
small capitals under it, on the same warm light as Lolflix's.

    pip install fonttools uharfbuzz cairosvg
    python3 tools/banner.py <name> "<WHAT · IT · IS>" <icon.svg> <fonts folder> <out.png>
"""
import sys

import cairosvg
import uharfbuzz as hb
from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen
from fontTools.ttLib import TTFont

AMBER, CREAM = "#F0A63A", "#DDD9AE"


def outline(path, text, size, x, y, space=0.0):
    """[text] as one path from ([x], [y]), shaped as a text engine would; and how wide it is."""
    blob = hb.Blob.from_file_path(path)
    font = hb.Font(hb.Face(blob))
    buf = hb.Buffer()
    buf.add_str(text)
    buf.guess_segment_properties()
    hb.shape(font, buf)
    ttf = TTFont(path)
    glyphs, order, k = ttf.getGlyphSet(), ttf.getGlyphOrder(), size / ttf["head"].unitsPerEm
    pen, at = SVGPathPen(glyphs), x
    for info, pos in zip(buf.glyph_infos, buf.glyph_positions):
        glyphs[order[info.codepoint]].draw(TransformPen(pen, (k, 0, 0, -k, at + pos.x_offset * k, y - pos.y_offset * k)))
        at += pos.x_advance * k + space
    return pen.getCommands(), at - x - space


def banner(name, words, icon, fonts, out):
    left, room = 264.0, 344.0
    size = 101.0
    size = min(size, size * room / outline(f"{fonts}/fraunces_black_italic.ttf", name, size, 0, 0)[1])
    path, width = outline(f"{fonts}/fraunces_black_italic.ttf", name, size, left, 201)
    small, wide = outline(f"{fonts}/dmsans_bold.ttf", words, 17, left + 5, 251, 1.7)
    if wide > room:
        small, wide = outline(f"{fonts}/dmsans_bold.ttf", words, 17 * room / wide, left + 5, 251, 1.7 * room / wide)
    svg = f'''<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 640 360"><defs>
<radialGradient id="a" gradientUnits="userSpaceOnUse" cx="30" cy="10" r="430"><stop offset="0" stop-color="#53391a"/><stop offset=".45" stop-color="#2a1d0f"/><stop offset="1" stop-color="#0a0908" stop-opacity="0"/></radialGradient>
<radialGradient id="b" gradientUnits="userSpaceOnUse" cx="640" cy="372" r="330"><stop offset="0" stop-color="#1f2a21"/><stop offset="1" stop-color="#0a0908" stop-opacity="0"/></radialGradient></defs>
<rect width="640" height="360" fill="#0a0908"/><rect width="640" height="360" fill="url(#a)"/><rect width="640" height="360" fill="url(#b)"/>
<rect x="49" y="95" width="182" height="182" rx="44" fill="#382a1b"/><rect x="53" y="99" width="174" height="174" rx="40.500" fill="none" stroke="#5f431d" stroke-width="2.500"/>
<g transform="translate(50 96) scale({180 / 108})">{icon}</g>
<path fill="{AMBER}" d="{path}"/><path fill="{CREAM}" d="{small}"/></svg>'''
    cairosvg.svg2png(bytestring=svg.encode(), write_to=out, output_width=640, output_height=360)


if __name__ == "__main__":
    name, words, icon, fonts, out = sys.argv[1:]
    banner(name, words, open(icon, encoding="utf-8").read(), fonts, out)
