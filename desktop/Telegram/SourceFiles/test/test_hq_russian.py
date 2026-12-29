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
    def test_assistant_labels(self):
        folder = Path(__file__).resolve().parents[1] / 'ayu/ai'
        source = '\n'.join(file.read_text() for file in folder.glob('*.cpp'))
        for english, russian in (
            ('Continue with ChatGPT', 'Продолжить с ChatGPT'),
            ('AI assistant', 'ИИ-помощник'),
            ('What is this chat about', 'О чём чат'),
            ('Help me reply', 'Помоги ответить'),
            ('Tasks and dates', 'Дела и даты'),
            ('Ask about this chat', 'Спросить о чате'),
            ('What would you like to know?', 'Что хотите узнать?'),
            ('Explain', 'Объяснить'),
            ('Is this a scam?', 'Это развод?'),
            ('Write like me', 'Писать как я'),
            ('How to reply', 'Как мне отвечать'),
            ('My commands', 'Свои команды'),
            ('Remind me', 'Напомнить'),
            ('Translate to Russian', 'Перевести на русский'),
            ('Key points', 'Выделить главное'),
            ('What I missed', 'Что я пропустил'),
            ('Read the News tab?', 'Читать вкладку «Новости»?'),
            ('Read the News tab', 'Читать вкладку «Новости»'),
            ('Manage usage', 'Управлять расходом'),
            ('ChatGPT limit reached', 'Лимит ChatGPT исчерпан'),
            ('Shorter', 'Короче'), ('Warmer', 'Теплее'),
            ('More formal', 'Официальнее'),
        ):
            with self.subTest(english=english):
                self.assertRegex(source, f'"{re.escape(english)}",\\s*"{re.escape(russian)}"')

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
