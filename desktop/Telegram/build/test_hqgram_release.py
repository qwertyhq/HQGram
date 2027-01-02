import base64
import hashlib
import io
import importlib.util
import json
import lzma
from pathlib import Path
import shutil
import subprocess
import tempfile
import tarfile
import unittest
from unittest import mock


SCRIPT = Path(__file__).with_name('hqgram_release.py')
SPEC = importlib.util.spec_from_file_location('hqgram_release', SCRIPT)
release = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(release)


class ReleaseTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.key_directory = tempfile.TemporaryDirectory()
        cls.key = Path(cls.key_directory.name) / 'test.pem'
        subprocess.run(['openssl', 'genrsa', '-out', cls.key, '2048'],
                       check=True, capture_output=True)
        cls.key.chmod(0o600)
        cls.public = subprocess.run(
            ['openssl', 'pkey', '-in', cls.key, '-pubout'],
            check=True, capture_output=True).stdout

    @classmethod
    def tearDownClass(cls):
        cls.key_directory.cleanup()

    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        self.mac = self.root / 'input.dmg'
        self.mac.write_bytes(b'finished macOS disk image')
        self.windows = self.root / 'input.exe'
        self.windows.write_bytes(b'finished Windows installer')
        self.output = self.root / 'release'

    def package(self, **overrides):
        arguments = dict(macos=self.mac, windows=self.windows, output=self.output,
                         key=self.key, public_key=self.public,
                         version='7.5.4', build=7540200, tag='desktop-7.5.4-7540200')
        arguments.update(overrides)
        with mock.patch.object(release, 'check_assets'):
            return release.package_release(**arguments)

    def linux_archive(self, name='HQGram/HQGram', kind=None, content=None):
        path = self.root / 'input.tar.xz'
        binary = content or (b'\x7fELF\x02\x01\x01' + bytes(9)
                             + b'\x03\x00\x3e\x00' + bytes(100) + b'\0HQGram build 7540200\0')
        with tarfile.open(path, 'w:xz', format=tarfile.USTAR_FORMAT) as archive:
            entry = tarfile.TarInfo(name)
            entry.mode = 0o755
            if kind:
                entry.type = kind
                entry.linkname = 'HQGram'
            else:
                entry.size = len(binary)
            archive.addfile(entry, io.BytesIO(binary) if not kind else None)
        return path

    def test_linux_archive_has_only_the_x64_program(self):
        release.check_linux_archive(self.linux_archive())
        for name in ('/HQGram/HQGram', '../HQGram/HQGram', 'HQGram/../HQGram',
                     'HQGram/other', 'HQGram/HQGram/extra'):
            with self.subTest(name=name), self.assertRaises(ValueError):
                release.check_linux_archive(self.linux_archive(name=name))
        for kind in (tarfile.SYMTYPE, tarfile.LNKTYPE, tarfile.FIFOTYPE):
            with self.subTest(kind=kind), self.assertRaises(ValueError):
                release.check_linux_archive(self.linux_archive(kind=kind))
        with self.assertRaises(ValueError):
            release.check_linux_archive(self.linux_archive(content=b'not an ELF'))

    def test_linux_archive_rejects_truncation_extra_files_and_pax(self):
        path = self.linux_archive()
        original = path.read_bytes()
        path.write_bytes(original[:len(original) // 2])
        with self.assertRaises(ValueError):
            release.check_linux_archive(path)
        path = self.linux_archive()
        raw = lzma.decompress(path.read_bytes())
        path.write_bytes(lzma.compress(raw[:512 + 512]))
        with self.assertRaises(ValueError):
            release.check_linux_archive(path)
        path.write_bytes(lzma.compress(raw + b'hidden extra data'))
        with self.assertRaises(ValueError):
            release.check_linux_archive(path)
        for extra in ('HQGram/HQGram', 'HQGram/readme', 'HQGram/.hidden'):
            with tarfile.open(path, 'w:xz', format=tarfile.USTAR_FORMAT) as archive:
                for name in ('HQGram/HQGram', extra):
                    entry = tarfile.TarInfo(name)
                    entry.mode = 0o755
                    content = b'\x7fELF\x02\x01\x01' + bytes(9) + b'\x03\x00\x3e\x00' + bytes(100)
                    entry.size = len(content)
                    archive.addfile(entry, io.BytesIO(content))
            with self.subTest(extra=extra), self.assertRaises(ValueError):
                release.check_linux_archive(path)
        with tarfile.open(path, 'w:xz', format=tarfile.PAX_FORMAT) as archive:
            entry = tarfile.TarInfo('HQGram/HQGram')
            entry.mode = 0o755
            entry.pax_headers = {'comment': 'metadata'}
            archive.addfile(entry)
        with self.assertRaises(ValueError):
            release.check_linux_archive(path)

    def test_release_includes_linux_without_changing_other_assets(self):
        archive = self.linux_archive()
        payload = self.package(linux=archive)
        self.assertEqual(payload['linux']['name'],
                         'HQGram-7.5.4-7540200-linux-x64.tar.xz')
        self.assertEqual((self.output / payload['linux']['name']).read_bytes(),
                         archive.read_bytes())

        envelope = json.loads((self.output / 'hqgram-desktop.json').read_bytes())
        signed = base64.b64decode(envelope['payload'])
        self.assertTrue(self.verify_signature(signed, base64.b64decode(envelope['signature'])))
        asset = json.loads(signed)['linux_deb']
        name = 'HQGram-7.5.4-7540200-linux-amd64.deb'
        data = (self.output / name).read_bytes()
        digest = hashlib.sha256(data).hexdigest()
        self.assertEqual(asset, dict(name=name, size=len(data), sha256=digest))
        self.assertEqual((self.output / (name + '.sha256')).read_text(), f'{digest}  {name}\n')

    def test_old_or_unmarked_linux_binary_is_not_signed(self):
        elf = b'\x7fELF\x02\x01\x01' + bytes(9) + b'\x03\x00\x3e\x00' + bytes(100)
        for marker in (b'', b'\0HQGram build 7540199\0'):
            archive = self.linux_archive(content=elf + marker)
            with mock.patch.object(release, 'sign_payload', return_value=b'unexpected') as sign, self.assertRaisesRegex(ValueError, 'build'):
                self.package(linux=archive)
            sign.assert_not_called()
            self.assertFalse(self.output.exists())

    def test_deb_mismatch_precedes_all_signatures(self):
        with mock.patch.object(release, 'sign_payload') as sign, \
                mock.patch.object(release, 'check_key'), mock.patch.object(subprocess, 'run') as command, \
                self.assertRaisesRegex(ValueError, 'deb'):
            self.package(linux=self.linux_archive(), linux_deb_sha256='0' * 64,
                         macos_app=self.root, sign_macos=True)
        command.assert_not_called()
        sign.assert_not_called()

    def test_refuses_previous_bundle(self):
        (self.root / 'Contents').mkdir()
        info = dict(CFBundleIdentifier='com.hqgram.desktop',
                    CFBundleShortVersionString='7.5.4', CFBundleVersion='7540199')
        (self.root / 'Contents/Info.plist').write_bytes(release.plistlib.dumps(info))
        with self.assertRaisesRegex(ValueError, 'mismatch'):
            release.check_bundle(self.root, '7.5.4', 7540200)

    def test_refuses_previous_setup(self):
        payload = {'macos': {'name': self.mac.name}, 'windows': {'name': self.windows.name}}
        with mock.patch.object(release, 'check_bundle'), mock.patch.object(subprocess, 'run'):
            with self.assertRaisesRegex(ValueError, 'mismatch'):
                release.check_assets(self.root, payload, '7.5.4', 7540200)
            self.windows.write_bytes(
                b'MZ!' + 'ProductVersion\0' '7.5.4 (7540200)   \0'.encode('utf-16-le'))
            release.check_assets(self.root, payload, '7.5.4', 7540200)
            for wrong in ('7.5.4 (7540199)', '7.5.4 (75402001)', '17.5.4 (7540200)'):
                self.windows.write_bytes(f'ProductVersion\0{wrong} \0'.encode('utf-16-le'))
                with self.assertRaises(ValueError):
                    release.check_assets(self.root, payload, '7.5.4', 7540200)

    def verify_signature(self, payload, signature, public_key=None):
        public_file = self.root / 'public.pem'
        public_file.write_bytes(public_key or self.public)
        signature_file = self.root / 'signature'
        signature_file.write_bytes(signature)
        return subprocess.run(
            ['openssl', 'dgst', '-sha256', '-verify', public_file,
             '-signature', signature_file], input=payload,
            capture_output=True).returncode == 0

    def test_release_copies_assets_and_signs_hashes(self):
        self.package()
        envelope = json.loads((self.output / 'hqgram-desktop.json').read_bytes())
        payload_bytes = base64.b64decode(envelope['payload'], validate=True)
        signature = base64.b64decode(envelope['signature'], validate=True)
        self.assertTrue(self.verify_signature(payload_bytes, signature))
        payload = json.loads(payload_bytes)
        self.assertEqual(payload['build'], 7540200)
        self.assertEqual(payload['tag'], 'desktop-7.5.4-7540200')
        for platform, source in [('macos', self.mac), ('windows', self.windows)]:
            asset = payload[platform]
            self.assertIn('-7.5.4-7540200-', asset['name'])
            self.assertEqual((self.output / asset['name']).read_bytes(), source.read_bytes())
            self.assertEqual(asset['size'], source.stat().st_size)
            self.assertEqual(asset['sha256'], hashlib.sha256(source.read_bytes()).hexdigest())
            self.assertFalse(asset['name'].endswith('-arm64.apk'))
        self.assertFalse(self.verify_signature(payload_bytes + b' ', signature))
        self.assertFalse(self.verify_signature(payload_bytes, bytes([signature[0] ^ 1]) + signature[1:]))
        self.assertEqual(self.mac.read_bytes(), b'finished macOS disk image')

    def test_macos_only_has_no_windows_asset(self):
        self.package(windows=None)
        envelope = json.loads((self.output / 'hqgram-desktop.json').read_bytes())
        self.assertEqual(set(json.loads(base64.b64decode(envelope['payload']))), {'build', 'macos', 'tag'})

    def test_rejects_wrong_private_key(self):
        with self.assertRaisesRegex(ValueError, 'public key'):
            self.package(public_key=self.public.replace(b'MIIB', b'MIIC'))
        self.assertFalse(self.output.exists())

    def test_requires_private_key_permissions(self):
        insecure = self.root / 'insecure.pem'
        shutil.copyfile(self.key, insecure)
        insecure.chmod(0o644)
        with self.assertRaisesRegex(ValueError, '0600'):
            self.package(key=insecure)
        self.assertFalse(self.output.exists())

    def test_failure_does_not_publish_partial_release(self):
        with mock.patch.object(release, 'sign_payload', side_effect=RuntimeError('signing failed')):
            with self.assertRaisesRegex(RuntimeError, 'signing failed'):
                self.package()
        self.assertFalse(self.output.exists())
        self.assertEqual(sorted(path.name for path in self.root.iterdir()), ['input.dmg', 'input.exe'])

    def test_rejects_invalid_release_tags(self):
        for tag in ['', '.', '..', 'a/b', 'a?b', 'tag name']:
            with self.subTest(tag=tag), self.assertRaisesRegex(ValueError, 'tag'):
                self.package(tag=tag)
        self.assertFalse(self.output.exists())

    def test_existing_release_is_preserved(self):
        self.output.mkdir()
        marker = self.output / 'keep'
        marker.write_bytes(b'previous release')
        with self.assertRaises(FileExistsError):
            self.package()
        self.assertEqual(marker.read_bytes(), b'previous release')

    def test_build_and_version_read_from_repository_files(self):
        header = self.root / 'hq_build.h'
        header.write_text('namespace Ayu { constexpr auto kHQBuild = 7540200; }\n')
        version_file = self.root / 'version'
        version_file.write_text('AppVersionStr      7.5.4\n')
        self.assertEqual(release.release_version(header, version_file), ('7.5.4', 7540200))

    def test_windows_setup_uses_release_version(self):
        import hqgram_windows
        version, build = release.release_version()
        installer = self.root / f'HQGram-{version}-{build}-windows-x64-setup.exe'
        installer.write_bytes(b'installer')
        with mock.patch.object(shutil, 'which', return_value=str(self.windows)), \
                mock.patch.object(subprocess, 'run') as command:
            hqgram_windows.package(self.root)
        args = command.call_args.args[0]
        self.assertIn(f'/DHQBuild={build}', args)
        self.assertIn(f'/DVersionString={version}', args)
        self.assertNotIn('#define VersionString', args[-1].read_text())
        self.assertTrue(installer.with_suffix('.exe.sha256').is_file())

    def test_dmg_uses_project_settings_and_validates_app_signature(self):
        app = self.root / 'HQGram.app'
        app.mkdir()
        output = self.root / 'disk.dmg'
        with mock.patch.object(release.subprocess, 'run') as command:
            release.make_dmg(app, output)
        calls = command.call_args_list
        self.assertEqual(calls[0].args[0], ['codesign', '--verify', '--deep', '--strict', app])
        self.assertEqual(calls[1].args[0][-2:], ['HQGram', output])
        self.assertIn(str(release.DMG_SETTINGS), calls[1].args[0])
        self.assertIn('app=' + str(app), calls[1].args[0])


if __name__ == '__main__':
    unittest.main()
