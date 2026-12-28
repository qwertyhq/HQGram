"""Asset and alias checks for the owner-provided HQGram artwork."""
import hashlib
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

from PIL import Image

ROOT = Path(__file__).resolve().parents[2]
RES = ROOT / "TMessagesProj/src/main/res"
ANDROID = "{http://schemas.android.com/apk/res/android}"


class HQGramIconTest(unittest.TestCase):
    def test_exact_owner_artwork_is_preserved(self):
        source = ROOT / "Tools/artwork/hqgram-icon.png"
        self.assertEqual("cc3c04eef455d72e57f9aba398065814c311a7bedcb55752ee5008f2939c881d", hashlib.sha256(source.read_bytes()).hexdigest())

    def test_adaptive_icon_uses_isolated_hqgram_resources(self):
        aliases = ET.parse(RES / "values/hqgram_icon.xml").getroot()
        self.assertEqual("@mipmap/hqgram_ic_launcher", aliases.find("item[@name='hqgram_launcher']").text)
        for suffix in ("", "_round"):
            adaptive = ET.parse(RES / f"mipmap-anydpi-v26/hqgram_ic_launcher{suffix}.xml").getroot()
            self.assertEqual("@color/hqgram_icon_background", adaptive.find("background").get(ANDROID + "drawable"))
            self.assertEqual("@drawable/hqgram_foreground", adaptive.find("foreground").get(ANDROID + "drawable"))
            self.assertEqual("@drawable/hqgram_monochrome", adaptive.find("monochrome").get(ANDROID + "drawable"))

    def test_legacy_and_round_have_expected_density_and_mask(self):
        for density, size in (("mdpi", 48), ("hdpi", 72), ("xhdpi", 96), ("xxhdpi", 144), ("xxxhdpi", 192)):
            for suffix in ("", "_round"):
                icon = Image.open(RES / f"mipmap-{density}/hqgram_ic_launcher{suffix}.png")
                self.assertEqual((size, size), icon.size)
                self.assertEqual(0, icon.getpixel((0, 0))[3])
                self.assertEqual(255, icon.getpixel((size // 2, size // 2))[3])

    def test_subject_fits_safe_circle(self):
        icon = Image.open(RES / "drawable-nodpi/hqgram_launcher_art.png").convert("RGB")
        self.assertEqual((432, 432), icon.size)
        # Connected bright components remove the small isolated source stars.
        pixels = icon.load()
        unseen = {(x, y) for y in range(icon.height) for x in range(icon.width)
                  if max(pixels[x, y]) > 100}
        subject = []
        while unseen:
            seed = unseen.pop()
            component, queue = [], [seed]
            while queue:
                x, y = queue.pop()
                component.append((x, y))
                for neighbor in ((x - 1, y), (x + 1, y), (x, y - 1), (x, y + 1)):
                    if neighbor in unseen:
                        unseen.remove(neighbor)
                        queue.append(neighbor)
            if len(component) > 15:
                subject.extend(component)
        radius = max(((x - 215.5) ** 2 + (y - 215.5) ** 2) ** 0.5 for x, y in subject)
        diameter_dp = radius / 4 * 2
        self.assertLessEqual(diameter_dp, 66)
        self.assertGreaterEqual(diameter_dp, 64)


if __name__ == "__main__":
    unittest.main()
