#!/usr/bin/env python3
import json
import pathlib
import re
import unittest


class ScreenContractTest(unittest.TestCase):
    def setUp(self):
        self.root = pathlib.Path(__file__).resolve().parents[3]
        self.source = (self.root / 'Telegram/SourceFiles/ayu/ai/hq_ai_screen.cpp').read_text()

    def test_every_declared_screen_has_one_native_route(self):
        schema_path = self.root / 'Telegram/SourceFiles/ayu/ai/hq_ai_schema.h'
        schema = json.loads(re.search(r'R"schema\((.*?)\)schema"', schema_path.read_text(), re.S).group(1))
        action = next(item for item in schema['act'] if item['name'] == 'open_screen')
        expected = set(action['parameters']['properties']['screen']['enum'])
        available = re.findall(r'Screen\{ "([a-z_]+)"', self.source)
        routes = re.findall(r'screen == u"([a-z_]+)"_q', self.source)
        self.assertEqual(len(available), len(set(available)))
        self.assertEqual(len(routes), len(set(routes)))
        self.assertEqual(set(available), expected)
        self.assertEqual(set(routes), expected)

    def test_preparing_and_submitting_do_not_open_a_screen(self):
        prepare = self.source.split('QString PrepareScreen(', 1)[1].split('void OpenScreen(', 1)[0]
        self.assertNotRegex(prepare, r'showSettings|showPeerHistory|openFolder|OpenScreen\(')
        self.assertNotRegex(prepare, r'api\(|\.request\(|QDesktopServices|setPref|writePref')
        self.assertIn('CardScreen(card)', prepare)
        self.assertIn('u"unavailable"_q', prepare)
        self.assertIn('card.snapshot["screen"] != card.args["screen"]', prepare)

    def test_unknown_or_extra_arguments_are_rejected(self):
        validate = self.source.split('const Screen *CardScreen(', 1)[1].split('} // namespace', 1)[0]
        self.assertIn('card.name == u"open_screen"_q', validate)
        self.assertIn('card.args.size() == 1', validate)
        self.assertIn('card.args["screen"].isString()', validate)
        self.assertIn('FindScreen(card.args["screen"].toString())', validate)
        find = self.source.split('const Screen *FindScreen(', 1)[1].split('const Screen *CardScreen(', 1)[0]
        self.assertIn('found == Screens.end() ? nullptr', find)
        opened = self.source.split('void OpenScreen(', 1)[1]
        self.assertIn('!controller || !FindScreen(screen)', opened)
        self.assertNotRegex(opened, r'switchToLanguage|setProxy|setCloudPassword|SignOut|setPrivacy')


if __name__ == '__main__':
    unittest.main()
