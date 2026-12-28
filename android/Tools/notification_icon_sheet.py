"""Render the notification vectors at 24 px and at 4x for visual review.

Run with the project's icon preview Python environment containing Pillow.
The glyphs reproduce ayu_notification_planet.xml and notification.xml.
"""
from pathlib import Path
import math
from PIL import Image, ImageDraw, ImageFont


ROOT = Path(__file__).resolve().parents[1]
OUTPUT = ROOT.parent / "out/74400-notification-icons.png"
ALIASES = ("HQGram", "Vintage", "Aqua", "Premium", "Turbo", "Nox")
FONT = ImageFont.truetype("/System/Library/Fonts/Supplemental/Arial.ttf", 16)
SMALL_FONT = ImageFont.truetype("/System/Library/Fonts/Supplemental/Arial.ttf", 12)


def glyph(planet, color):
    scale = 12
    image = Image.new("RGBA", (24 * scale, 24 * scale))
    draw = ImageDraw.Draw(image)
    if planet:
        width = round(1.7 * scale)
        # Match the centreline ellipse and its -25 degree VectorDrawable group.
        # Pillow's ellipse stroke is inset, so draw both shapes by their path.
        angle = math.radians(-25)
        points = []
        for i in range(361):
            phase = math.radians(i)
            x, y = 10 * math.cos(phase), 3.6 * math.sin(phase)
            points.append(((12 + x * math.cos(angle) - y * math.sin(angle)) * scale,
                           (12 + x * math.sin(angle) + y * math.cos(angle)) * scale))
        draw.line(points, fill=color, width=width, joint="curve")
        points = [((12 + 6.5 * math.cos(math.radians(i))) * scale,
                   (12 + 6.5 * math.sin(math.radians(i))) * scale) for i in range(361)]
        draw.line(points, fill=color, width=width, joint="curve")
    else:
        # The alternative launcher foregrounds all reference hq_foreground.xml.
        points = [(10, 5), (24, 5), (24, 24), (40, 24), (40, 5), (54, 5), (54, 46)]
        for i in range(1, 21):
            t = i / 20
            points.append(((1 - t) ** 2 * 54 + 2 * t * (1 - t) * 54 + t * t * 49,
                           (1 - t) ** 2 * 46 + 2 * t * (1 - t) * 51 + t * t * 51))
        points.extend([(40, 51), (40, 36), (24, 36), (24, 49), (10, 60)])
        points = [(((x * 1.62 + 2.16) / 108 * 24) * scale,
                   ((y * 1.62 + 2.16) / 108 * 24) * scale) for x, y in points]
        draw.polygon(points, fill=color)
    return image.resize((24, 24), Image.Resampling.LANCZOS)


def main():
    sheet = Image.new("RGB", (900, 446), "#d9dce6")
    draw = ImageDraw.Draw(sheet)
    draw.text((20, 12), "HQGram notification icons · 24 px + 4× preview", font=FONT, fill="#20232b")
    for row, (background, foreground, label) in enumerate((("#f4f4f7", "#24252a", "Light status bar"),
                                                          ("#16171c", "#ffffff", "Dark status bar"))):
        top = 43 + row * 193
        draw.rectangle((0, top, 900, top + 193), fill=background)
        draw.text((18, top + 10), label, font=SMALL_FONT, fill=foreground)
        for index, name in enumerate(ALIASES):
            x = 25 + index * 149
            icon = glyph(index == 0, foreground)
            sheet.paste(icon, (x + 42, top + 40), icon)
            large = icon.resize((96, 96), Image.Resampling.NEAREST)
            sheet.paste(large, (x + 7, top + 77), large)
            draw.text((x + 7, top + 174), name, font=SMALL_FONT, fill=foreground)
    OUTPUT.parent.mkdir(parents=True, exist_ok=True)
    sheet.save(OUTPUT)
    print(OUTPUT)


if __name__ == "__main__":
    main()
