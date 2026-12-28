"""Keep every application notification on the selected launcher silhouette."""
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[2]
RES = ROOT / "TMessagesProj/src/main/res"
ANDROID = "{http://schemas.android.com/apk/res/android}"


class NotificationIconsTest(unittest.TestCase):
    def test_application_small_icons_follow_the_alias(self):
        calls = []
        for module in ("TMessagesProj", "TMessagesProj_AppStandalone"):
            for path in (ROOT / module / "src/main/java").rglob("*.java"):
                if path.name == "AyuNotificationIcons.java":
                    continue
                for line in path.read_text().splitlines():
                    if ".setSmallIcon(" in line:
                        self.assertIn("AyuNotificationIcons.smallIcon()", line, str(path))
                        calls.append(str(path))
        self.assertEqual({"NotificationsController.java", "VideoEncodingService.java",
                          "MusicPlayerService.java", "ImportingService.java", "FilesMigrationService.java",
                          "LocationSharingService.java", "VoIPGroupNotification.java", "VoIPService.java",
                          "VoIPPreNotificationService.java", "StoryUploadingService.java", "SMSJobsNotification.java"},
                         {Path(name).name for name in calls})

    def test_cached_service_builders_refresh_before_publication(self):
        paths = ("org/telegram/messenger/VideoEncodingService.java",
                 "org/telegram/messenger/ImportingService.java",
                 "org/telegram/messenger/LocationSharingService.java",
                 "org/telegram/ui/Stories/recorder/StoryUploadingService.java")
        for name in paths:
            source = (ROOT / "TMessagesProj/src/main/java" / name).read_text()
            self.assertNotIn("builder.build()", source)
            self.assertIn("AyuNotificationIcons.build(builder)", source)

    def test_alternative_alias_artwork_still_uses_the_letter_foreground(self):
        for name in ("icon_foreground_sa.xml", "icon_3_foreground_sa.xml", "icon_5_foreground_sa.xml", "icon_6_foreground_sa.xml"):
            element = ET.parse(RES / "mipmap-anydpi-v21" / name).getroot()
            self.assertEqual("@drawable/hq_foreground", element.get(ANDROID + "drawable"))
        self.assertIn("hq_mark_path", (RES / "drawable/hq_foreground.xml").read_text())
        self.assertIn("hq_mark_path", (RES / "drawable-anydpi-v21/notification.xml").read_text())

    def test_planet_is_a_single_color_24dp_vector(self):
        root = ET.parse(RES / "drawable/ayu_notification_planet.xml").getroot()
        self.assertEqual("24dp", root.get(ANDROID + "width"))
        self.assertEqual("24dp", root.get(ANDROID + "height"))
        self.assertEqual(2, len(root.findall(".//path")))
        for path in root.findall(".//path"):
            self.assertEqual("#FFFFFFFF", path.get(ANDROID + "strokeColor"))
            self.assertEqual("#00000000", path.get(ANDROID + "fillColor"))


if __name__ == "__main__":
    unittest.main()
