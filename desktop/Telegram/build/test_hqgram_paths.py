import importlib.util
from pathlib import Path
import tempfile
import unittest


SCRIPT = Path(__file__).with_name('hqgram_paths.py')
SPEC = importlib.util.spec_from_file_location('hqgram_paths', SCRIPT)
paths = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(paths)


class BinaryPathsTest(unittest.TestCase):
    def test_scrubs_build_roots_without_changing_binary_length(self):
        with tempfile.TemporaryDirectory() as temporary:
            binary = Path(temporary) / 'HQGram'
            roots = {'/usr/src/tdesktop/', '/tmp/hqgram-build-123/'}
            original = (b'ELF\0/tmp/runtime\0/usr/src/tdesktop/file.cpp\0'
                        + '/tmp/hqgram-build-123/file.cpp'.encode('utf-16le'))
            binary.write_bytes(original)
            self.assertTrue(paths.has_paths(binary, roots))
            paths.scrub(binary, roots)
            self.assertFalse(paths.has_paths(binary, roots))
            result = binary.read_bytes()
            self.assertEqual(len(result), len(original))
            for root in roots:
                for encoding in ('utf-8', 'utf-16le'):
                    self.assertNotIn(root.encode(encoding), result)
            self.assertIn(b'file.cpp', result)
            self.assertIn(b'/tmp/runtime', result)


if __name__ == '__main__':
    unittest.main()
