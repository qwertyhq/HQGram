"""Validate complete Monet assets against this Telegram revision.

Run with python3 -m unittest discover -s Tools/tests -p test_monet_themes.py.
The three palettes below are synthetic tonal palettes. Device screenshots remain
necessary for blur, wallpaper compositing, and actual Android palette checks.
"""
import colorsys
from pathlib import Path
import re
import unittest


ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / "TMessagesProj/src/main/java"
ASSETS = ROOT / "TMessagesProj/src/main/assets"
THEMES = ("light", "dark", "black")
TOKENS = re.compile(r"(?:(?:a[123]|n[12])_(?:0|10|50|[1-9]00|1000)|monet\w+)(?:_[1-9][0-9]?)?(?:\s*\(a=\d+\))?$")


def entries(kind):
    result = {}
    for line in (ASSETS / f"monet_{kind}.attheme").read_text().splitlines():
        if "=" in line and not line.startswith("//"):
            name, value = line.split("=", 1)
            if name in result:
                raise AssertionError(f"duplicate {name}")
            result[name] = value.strip()
    return result


def linear(value):
    return value / 12.92 if value <= 0.04045 else ((value + 0.055) / 1.055) ** 2.4


def luminance(rgb):
    return sum(weight * linear(value) for value, weight in zip(rgb, (0.2126, 0.7152, 0.0722)))


def contrast(first, second):
    low, high = sorted((luminance(first), luminance(second)))
    return (high + 0.05) / (low + 0.05)


def palette_color(token, hue):
    # L* tones have stable contrast across hues. Encode a synthetic RGB triplet
    # at the requested luminance, with a small hue-dependent chromatic component.
    parts = token.split("_")
    family, shade = parts[:2]
    tone = 100 - int(shade) / 10
    light = ((tone + 16) / 116) ** 3 if tone > 8 else tone / 903.3
    tint = colorsys.hls_to_rgb(hue, 0.5, 0.5 if family.startswith("a") else 0.05)
    average = sum(a * b for a, b in zip(tint, (0.2126, 0.7152, 0.0722)))
    channels = [max(0, min(1, light * (1 + 0.08 * (part - average)))) for part in tint]
    rgb = tuple(12.92 * value if value <= 0.0031308 else 1.055 * value ** (1 / 2.4) - 0.055 for value in channels)
    if len(parts) == 3:
        h, lightness, saturation = colorsys.rgb_to_hls(*rgb)
        rgb = colorsys.hls_to_rgb(h, lightness * int(parts[2]) / 100, saturation)
    return rgb


class MonetThemesTest(unittest.TestCase):
    def test_assets_cover_every_serialized_1346_color(self):
        source = (JAVA / "org/telegram/ui/ActionBar/ThemeColors.java").read_text()
        keys = set(re.findall(r'colorKeysMap\.put\(.*?,\s*"([^"]+)"\)', source))
        self.assertGreater(len(keys), 850)
        for kind in THEMES:
            with self.subTest(kind=kind):
                self.assertEqual(keys, set(entries(kind)))

    def test_every_used_color_has_a_name_or_documented_builtin(self):
        source = (JAVA / "org/telegram/ui/ActionBar/ThemeColors.java").read_text()
        named = set(re.findall(r"colorKeysMap\.put\((key_\w+),", source))
        used = set()
        for path in JAVA.rglob("*.java"):
            used.update(re.findall(r"Theme\.(key_\w+)", path.read_text()))
        declared = set(re.findall(r"public static final int (key_\w+) = colorsCount", (JAVA / "org/telegram/ui/ActionBar/Theme.java").read_text()))
        builtin = {"key_avatar_backgroundGray", "key_settings_listSelector", "key_starsGradient1", "key_starsGradient2"}
        self.assertEqual(set(), (used & declared) - named - builtin)

    def test_values_are_supported_palette_tokens_or_numbers(self):
        for kind in THEMES:
            for name, value in entries(kind).items():
                with self.subTest(kind=kind, key=name):
                    self.assertTrue(re.fullmatch(r"-?\d+|#[0-9a-fA-F]{6,8}", value) or TOKENS.fullmatch(value), value)

    def test_main_text_and_title_contrast_across_three_tonal_palettes(self):
        pairs = (
            ("windowBackgroundWhiteBlackText", "windowBackgroundWhite"),
            ("windowBackgroundWhiteGrayText", "windowBackgroundWhite"),
            ("windowBackgroundWhiteGrayText2", "windowBackgroundWhite"),
            ("windowBackgroundWhiteBlueHeader", "windowBackgroundWhite"),
            ("actionBarDefaultTitle", "actionBarDefault"),
            ("actionBarDefaultIcon", "actionBarDefault"),
            ("actionBarDefaultSubmenuItem", "actionBarDefaultSubmenuBackground"),
            ("chats_name", "windowBackgroundWhite"),
            ("chat_messageTextIn", "chat_inBubble"),
            ("chat_messageTextOut", "chat_outBubble"),
            ("glass_tabSelectedText", "glass_targetMainTabs"),
            ("glass_tabUnselected", "glass_targetMainTabs"),
        )
        for hue in (0.0, 0.33, 0.66):
            for kind in THEMES:
                colors = entries(kind)
                for foreground, background in pairs:
                    with self.subTest(hue=hue, kind=kind, foreground=foreground):
                        self.assertGreaterEqual(contrast(palette_color(colors[foreground], hue), palette_color(colors[background], hue)), 4.5)

    def test_black_main_surfaces_are_black(self):
        colors = entries("black")
        for name in ("windowBackgroundWhite", "windowBackgroundGray", "actionBarDefault", "glass_targetMainTabs", "glass_targetMainTopPanel"):
            self.assertEqual("n1_1000", colors[name])


if __name__ == "__main__":
    unittest.main()
