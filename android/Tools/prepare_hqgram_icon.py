"""Package the owner's unchanged artwork for Android and draw mask previews.

Requires Pillow. Run from any directory with Python 3.
Only crop, resample, and apply launcher masks to the supplied raster artwork.
The original source is retained byte-for-byte under Tools/artwork.
"""
from pathlib import Path
import math

from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parents[1]
RES = ROOT / "TMessagesProj/src/main/res"
SOURCE = ROOT / "Tools/artwork/hqgram-icon.png"
NAVY = (0, 0, 27, 255)
# The ring's diagonal is longer than its horizontal bounding box. Keep its
# maximum bright radius at 32.5 dp, inside Android's 33 dp safe circle.
SOURCE_CROP = 1243.0


def adaptive_art(size):
    with Image.open(SOURCE) as image:
        edge = (image.width - SOURCE_CROP) / 2
        return image.resize((size, size), Image.Resampling.LANCZOS,
                            box=(edge, edge, image.width - edge, image.height - edge)).convert("RGBA")


def mask(size, kind):
    high = size * 4
    result = Image.new("L", (high, high))
    draw = ImageDraw.Draw(result)
    if kind == "circle":
        draw.ellipse((0, 0, high - 1, high - 1), fill=255)
    else:
        power = 4 if kind == "squircle" else 3.4
        points = []
        radius = (high - 1) / 2
        for i in range(721):
            angle = i * math.pi / 360
            x, y = math.cos(angle), math.sin(angle)
            points.append((radius + radius * math.copysign(abs(x) ** (2 / power), x),
                           radius + radius * math.copysign(abs(y) ** (2 / power), y)))
        draw.polygon(points, fill=255)
    return result.resize((size, size), Image.Resampling.LANCZOS)


def launcher(size, kind):
    # Launcher masks use the central 72 dp of the 108 dp adaptive canvas.
    image = adaptive_art(size * 6)
    inset = image.width / 6
    image = image.resize((size, size), Image.Resampling.LANCZOS,
                         box=(inset, inset, image.width - inset, image.height - inset))
    image.putalpha(mask(size, kind))
    return image


def monochrome(size, color):
    scale = 8
    canvas = Image.new("RGBA", (108 * scale, 108 * scale))
    draw = ImageDraw.Draw(canvas)
    def line(points, width=3):
        draw.line([(round(x * scale), round(y * scale)) for x, y in points], fill=color,
                  width=round(width * scale), joint="curve")
    draw.ellipse((32 * scale, 32 * scale, 76 * scale, 76 * scale), outline=color, width=3 * scale)
    points = []
    angle = math.radians(-25)
    for i in range(361):
        t = i * math.pi / 180
        x, y = 32 * math.cos(t), 11 * math.sin(t)
        points.append((54 + x * math.cos(angle) - y * math.sin(angle), 54 + x * math.sin(angle) + y * math.cos(angle)))
    line(points)
    line([(41, 46), (41, 62)]); line([(50, 46), (50, 62)]); line([(41, 54), (50, 54)])
    draw.ellipse((54 * scale, 46 * scale, 68 * scale, 62 * scale), outline=color, width=3 * scale)
    line([(63, 58), (70, 65)])
    # Match the central-72-dp viewport applied by launcher masks.
    return canvas.resize((size, size), Image.Resampling.LANCZOS, box=(18 * scale, 18 * scale, 90 * scale, 90 * scale))


def save_assets():
    folder = RES / "drawable-nodpi"
    folder.mkdir(exist_ok=True)
    adaptive_art(432).save(folder / "hqgram_launcher_art.png", optimize=True)
    launcher(600, "circle").save(folder / "hqgram_logo_art.png", optimize=True)
    for density, size in (("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144), ("xxxhdpi", 192)):
        for suffix, kind in (("", "squircle"), ("_round", "circle")):
            launcher(size, kind).save(RES / f"mipmap-{density}/hqgram_ic_launcher{suffix}.png", optimize=True)


def contact_sheet():
    sheet = Image.new("RGB", (1140, 700), "#eef0f4")
    draw = ImageDraw.Draw(sheet)
    font = ImageFont.truetype("/System/Library/Fonts/Supplemental/Arial.ttf", 19)
    title = ImageFont.truetype("/System/Library/Fonts/Supplemental/Arial Bold.ttf", 26)
    draw.text((28, 20), "HQGram 74400 | owner artwork, unchanged", fill="#15202b", font=title)
    draw.text((28, 57), "65 dp maximum ring diameter inside the 66 dp adaptive safe circle", fill="#394452", font=font)
    for row, background in enumerate(("#f5f6fa", "#171b24")):
        for col, kind in enumerate(("circle", "squircle", "samsung")):
            left, top = 20 + col * 370, 104 + row * 244
            draw.rounded_rectangle((left, top, left + 350, top + 224), radius=16, fill=background)
            ink = "#263341" if row == 0 else "#f2f5fc"
            draw.text((left + 14, top + 12), {"circle": "Circle", "squircle": "Squircle", "samsung": "Samsung-style"}[kind], fill=ink, font=font)
            sheet.paste(launcher(128, kind), (left + 18, top + 57), launcher(128, kind))
            small = launcher(48, kind)
            sheet.paste(small, (left + 183, top + 61), small)
            draw.text((left + 174, top + 119), "48 px", fill=ink, font=font)
            mono = monochrome(24, ink)
            sheet.paste(mono, (left + 270, top + 70), mono)
            draw.text((left + 250, top + 119), "24 px", fill=ink, font=font)
    draw.text((28, 615), "Masks are preview approximations. Default and round legacy assets use the same artwork.", fill="#394452", font=font)
    draw.text((28, 647), "Notification small icon is handled separately. Source SHA-256 starts cc3c04ee.", fill="#394452", font=font)
    sheet.save(ROOT.parent / "out/74400-icon.png", optimize=True)


if __name__ == "__main__":
    save_assets()
    contact_sheet()
