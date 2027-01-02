import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, str(Path(__file__).parent))

import hqgram_ccache
import hqgram_kept_build as kept


API_HASH = '0123456789abcdef' * 2


class KeptBuildTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.desktop = Path(directory.name) / 'desktop'
        self.out = self.desktop / 'out'
        self.compiler = 'one'
        patch = mock.patch.object(kept, 'fingerprint', lambda desktop: self.compiler)
        patch.start()
        self.addCleanup(patch.stop)
        self.desktop.mkdir()
        self.git('init', '-q')
        for name in ('same.cpp', 'changed.cpp', 'gone.cpp'):
            self.write(name, name)
        self.commit()

    def git(self, *args):
        subprocess.run(['git', '-c', 'user.name=t', '-c', 'user.email=t@localhost', *args], cwd=self.desktop, check=True)

    def commit(self):
        self.git('add', '-A', ':!out')
        self.git('commit', '-qm', 'x')

    def write(self, name, text):
        (self.desktop / name).write_text(text)

    def time(self, name):
        return (self.desktop / name).stat().st_mtime

    def build(self):
        """What Visual Studio leaves: an object for each source and the program."""
        state = kept.begin(self.desktop, self.out)
        self.out.mkdir(exist_ok=True)
        (self.out / 'same.obj').touch()
        (self.out / 'HQGram.exe').write_bytes(b'\0' + API_HASH.encode() + b'\0')
        (self.out / 'installer.exe').write_bytes(b'packed')
        kept.finish(self.out, API_HASH, state)

    def test_only_changed_sources_are_newer_than_the_objects(self):
        self.build()
        for name in ('same.cpp', 'changed.cpp', 'gone.cpp'):
            self.assertEqual(self.time(name), kept.OLD)
        self.write('changed.cpp', 'other')
        self.write('new.cpp', 'new')
        (self.desktop / 'gone.cpp').unlink()
        os.utime(self.desktop / 'same.cpp')  # A fresh checkout.
        self.commit()
        kept.begin(self.desktop, self.out)
        made = (self.out / 'same.obj').stat().st_mtime
        self.assertLess(self.time('same.cpp'), made)
        self.assertGreaterEqual(self.time('changed.cpp'), made)
        self.assertGreaterEqual(self.time('new.cpp'), made)

    def test_a_return_to_the_old_contents_is_a_change_too(self):
        self.build()
        self.write('changed.cpp', 'other')
        self.commit()
        self.build()
        self.write('changed.cpp', 'changed.cpp')
        self.commit()
        kept.begin(self.desktop, self.out)
        self.assertGreaterEqual(self.time('changed.cpp'), (self.out / 'same.obj').stat().st_mtime)

    def test_the_repository_may_be_above_the_folder(self):
        inner = self.desktop / 'inner'
        inner.mkdir()
        self.write('inner/a.cpp', 'a')
        self.commit()
        with mock.patch.dict(os.environ, {'GIT_CEILING_DIRECTORIES': str(self.desktop.resolve())}):
            self.assertEqual(list(kept.sources(inner)), ['a.cpp'])

    def test_another_compiler_starts_anew(self):
        self.build()
        self.compiler = 'two'
        kept.begin(self.desktop, self.out)
        self.assertFalse(self.out.exists())

    def test_an_unfinished_build_is_not_continued(self):
        self.build()
        kept.begin(self.desktop, self.out)
        self.assertTrue((self.out / 'same.obj').exists())
        kept.begin(self.desktop, self.out)
        self.assertFalse(self.out.exists())

    def test_nothing_with_the_api_hash_stays(self):
        self.build()
        self.assertFalse((self.out / 'HQGram.exe').exists())
        self.assertTrue((self.out / 'installer.exe').exists())
        self.assertEqual(hqgram_ccache.clean(self.out, API_HASH), 0)

    def test_a_search_that_finds_nothing_is_broken(self):
        state = kept.begin(self.desktop, self.out)
        self.out.mkdir()
        with self.assertRaises(ValueError):
            kept.finish(self.out, API_HASH, state)
        self.assertFalse(self.out.exists())


if __name__ == '__main__':
    unittest.main()
