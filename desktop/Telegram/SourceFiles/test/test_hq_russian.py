import collections
import json
from pathlib import Path
import re
import unittest


LANGS = Path(__file__).resolve().parents[2] / 'Resources/langs'
ENTRY = re.compile(r'^\s*"(ayu_\w+(?:#\w+)?|lng_intro_about)"\s*=\s*("(?:[^"\\]|\\.)*")\s*;', re.M)
TOKENS = re.compile(r'\{[^{}]+\}|\*\*|__|https?://[^\s)]+|\]\([^)]+\)|\[|\]|</?\w+[^>]*>')


def unique(pairs):
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError('Duplicate translation key')
    return result


class RussianTest(unittest.TestCase):
    def test_complete_translation(self):
        source = (LANGS / 'lang.strings').read_text(encoding='utf-8')
        original = unique([(key, json.loads(raw)) for key, raw in ENTRY.findall(source)])
        self.assertEqual(len(original), len(re.findall(r'^\s*"(?:ayu_|lng_intro_about")', source, re.M)))
        expected = dict(original)
        groups = {key.split('#')[0] for key in original if '#' in key}
        for group in groups:
            for form in ('one', 'few', 'many', 'other'):
                expected.setdefault(group + '#' + form, original[group + '#other'])
        russian = json.loads((LANGS / 'hq_ru.json').read_text(encoding='utf-8'),
                             object_pairs_hook=unique)
        self.assertSetEqual(set(expected), set(russian))
        for key, english in expected.items():
            with self.subTest(key=key):
                value = russian[key]
                self.assertTrue(value.strip())
                self.assertEqual(collections.Counter(TOKENS.findall(english)),
                                 collections.Counter(TOKENS.findall(value)))
                self.assertEqual(value.count('\n'), english.count('\n'))


if __name__ == '__main__':
    unittest.main()
