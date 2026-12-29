import importlib.util
import os
from pathlib import Path
import tarfile
import tempfile
import unittest
from unittest import mock


SCRIPT = Path(__file__).with_name('hqgram_linux.py')
SPEC = importlib.util.spec_from_file_location('hqgram_linux', SCRIPT)
linux = importlib.util.module_from_spec(SPEC)
if SCRIPT.exists():
    SPEC.loader.exec_module(linux)


class LinuxPackageTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        self.binary = self.root / 'program'
        self.binary.write_bytes(b'\x7fELF\x02\x01\x01' + bytes(9)
                                + b'\x03\x00\x3e\x00' + bytes(100))
        self.binary.chmod(0o755)

    def test_archive_has_one_program_and_no_host_metadata(self):
        output = linux.package_binary(self.binary, self.root / 'output', '7.5.4', 7540400)
        self.assertEqual(output.name, 'HQGram-7.5.4-7540400-linux-x64.tar.xz')
        with tarfile.open(output, 'r:xz') as archive:
            entries = archive.getmembers()
            self.assertEqual([entry.name for entry in entries], ['HQGram', 'HQGram/HQGram'])
            self.assertEqual(entries[1].mode, 0o755)
            self.assertEqual(entries[1].uid, 0)
            self.assertEqual(entries[1].uname, '')
            self.assertEqual(archive.extractfile(entries[1]).read(), self.binary.read_bytes())
        self.assertIn(output.name, output.with_name(output.name + '.sha256').read_text())

    def test_existing_archive_is_preserved(self):
        output = linux.package_binary(self.binary, self.root / 'output', '7.5.4', 7540400)
        before = output.read_bytes()
        with self.assertRaises(FileExistsError):
            linux.package_binary(self.binary, self.root / 'output', '7.5.4', 7540400)
        self.assertEqual(output.read_bytes(), before)

    def test_credentials_only_from_environment(self):
        with mock.patch.dict(os.environ, {}, clear=True):
            with self.assertRaisesRegex(ValueError, 'TELEGRAM_API_ID'):
                linux.credentials()
        values = {'TELEGRAM_API_ID': '12345', 'TELEGRAM_API_HASH': 'a' * 32}
        with mock.patch.dict(os.environ, values, clear=True):
            self.assertEqual(linux.credentials(), values)

    def test_log_redacts_credentials(self):
        values = {'TELEGRAM_API_ID': '12345', 'TELEGRAM_API_HASH': 'a' * 32}
        self.assertEqual(linux.redact(b'12345 ' + b'a' * 32, values), b'[redacted] [redacted]')

    def test_docker_has_private_build_and_only_environment_credentials(self):
        arguments = linux.docker_command(self.root, self.root / 'output', self.root / 'cargo', 6, 'tdesktop:centos_env')
        joined = ' '.join(map(str, arguments))
        self.assertIn('TELEGRAM_API_ID', arguments)
        self.assertIn('TELEGRAM_API_HASH', arguments)
        self.assertIn('--network=none', arguments)
        self.assertIn('--pull=never', arguments)
        self.assertIn('--cpus=6', arguments)
        self.assertIn('nice', arguments)
        self.assertIn('ro', joined)
        self.assertNotIn('TDESKTOP_API_HASH=', joined)
        self.assertNotIn('Release', joined)
        self.assertIn('CARGO_NET_OFFLINE=true', arguments)
        fetch = ' '.join(linux.fetch_command(self.root, self.root / 'cargo', 'tdesktop:centos_env'))
        self.assertNotIn('TELEGRAM_API', fetch)
        self.assertIn('cargo fetch --locked', fetch)


if __name__ == '__main__':
    unittest.main()
