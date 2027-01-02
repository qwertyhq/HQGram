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
                                + b'\x03\x00\x3e\x00' + bytes(100) + b'\0HQGram build 7540400\0')
        self.binary.chmod(0o755)

    def test_packaging_does_not_stamp_an_existing_program(self):
        original = self.binary.read_bytes()
        with self.assertRaisesRegex(ValueError, 'build'):
            linux.package_binary(self.binary, self.root / 'wrong', '7.6.1', 7610100)
        self.assertEqual(self.binary.read_bytes(), original)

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

    def test_ccache_is_optional_and_keeps_no_secret(self):
        plain = linux.docker_command(self.root, self.root, self.root, 6, 'image')
        self.assertNotIn('ccache', ' '.join(plain))
        cached = linux.docker_command(self.root, self.root, self.root, 6, 'image', self.root / 'cache')
        self.assertIn(f'type=bind,src={self.root / "cache"},dst=/hqgram-ccache', cached)
        self.assertEqual(cached[-2:], ['--ccache', '/hqgram-ccache'])
        folder = self.root / 'cache/a'
        folder.mkdir(parents=True)
        secret = '0123456789abcdef' * 2
        (folder / 'clean.o').write_bytes(b'object')
        (folder / 'secret.o').write_bytes(b'x' + secret.encode() + b'y')
        (folder / 'wide.o').write_bytes(b'x' + secret.encode('utf-16-le') + b'y')
        (folder / 'pieces.o').write_bytes(secret[:8].encode() + b'code' + secret[8:16].encode())
        self.assertEqual(linux.hqgram_ccache.clean(self.root / 'cache', secret), 3)
        self.assertEqual([path.name for path in folder.iterdir()], ['clean.o'])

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
