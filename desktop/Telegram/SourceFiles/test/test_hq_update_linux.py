import base64
import hashlib
import io
import json
import os
import pathlib
import resource
import shutil
import subprocess
import sys
import tarfile
import tempfile
import time
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[3]
SOURCE = ROOT / 'Telegram/SourceFiles'


class LinuxUpdateTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tools = tempfile.TemporaryDirectory(prefix='hq-linux-tools-')
        cls.tools_path = pathlib.Path(cls.tools.name)
        private = cls.tools_path / 'private.pem'
        public = cls.tools_path / 'public.pem'
        subprocess.run(['openssl', 'genpkey', '-algorithm', 'RSA', '-pkeyopt',
                        'rsa_keygen_bits:2048', '-out', str(private)], check=True,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        subprocess.run(['openssl', 'pkey', '-in', str(private), '-pubout',
                        '-out', str(public)], check=True,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        cls.private = private
        include = cls.tools_path / 'include/core'
        include.mkdir(parents=True)
        (include / 'update_hq_key.h').write_text(
            '#pragma once\nnamespace Core { inline constexpr char kHQPublicKey[] = '
            'R"key(' + public.read_text() + ')key"; }\n')
        (cls.tools_path / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(hq_linux_update_test LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(Qt6 REQUIRED COMPONENTS Core)
find_package(OpenSSL REQUIRED COMPONENTS Crypto)
find_package(LibLZMA REQUIRED)
add_executable(hq_linux_update_test
    "{SOURCE}/core/update_hq_linux.cpp"
    "{SOURCE}/core/update_hq_verify.cpp"
    "{SOURCE}/test/hq_update_linux_test_app.cpp")
target_include_directories(hq_linux_update_test PRIVATE
    "{cls.tools_path}/include" "{SOURCE}")
target_link_libraries(hq_linux_update_test PRIVATE
    Qt6::Core OpenSSL::Crypto LibLZMA::LibLZMA)
''')
        command = ['cmake', '-S', str(cls.tools_path), '-B',
                   str(cls.tools_path / 'build'), '-DCMAKE_BUILD_TYPE=Debug']
        prefix = os.environ.get('HQGRAM_TEST_QT_PREFIX')
        if prefix:
            command.append('-DCMAKE_PREFIX_PATH=' + prefix)
        openssl = os.environ.get('HQGRAM_TEST_OPENSSL_PREFIX')
        if openssl:
            command.append('-DOPENSSL_ROOT_DIR=' + openssl)
        subprocess.run(command, check=True)
        subprocess.run(['nice', '-n', '10', 'cmake', '--build',
                        str(cls.tools_path / 'build'), '--parallel', '2'], check=True)
        cls.binary = cls.tools_path / 'build/hq_linux_update_test'

    @classmethod
    def tearDownClass(cls):
        cls.tools.cleanup()

    def setUp(self):
        self.directory = tempfile.TemporaryDirectory(prefix="hq update Кириллица ' ")
        self.root = pathlib.Path(self.directory.name).resolve()
        self.target = self.root / 'HQGram'
        shutil.copy2(self.binary, self.target)
        self.original_inode = self.target.stat().st_ino
        self.work = self.root / 'work Кириллица'
        self.work.mkdir()
        self.env = os.environ.copy()
        self.env.pop('TZ', None)
        self.env.pop('HQGRAM_UPDATE_READY', None)
        self.env['HOME'] = str(self.root / 'home')
        self.env.pop('FLATPAK_ID', None)
        self.env.pop('SNAP', None)
        self.env.pop('SNAP_NAME', None)
        self.children = []
        self.archive = self.root / 'update.tar.xz'
        self.manifest = self.root / 'manifest.json'
        self.make_archive()

    def tearDown(self):
        for child in self.children:
            child.terminate()
            try:
                child.wait(timeout=3)
            except subprocess.TimeoutExpired:
                child.kill()
                child.wait()
        self.directory.cleanup()

    def make_archive(self, kind='good'):
        with tarfile.open(self.archive, 'w:xz', format=tarfile.USTAR_FORMAT) as archive:
            directory = tarfile.TarInfo('HQGram/')
            directory.type = tarfile.DIRTYPE
            directory.mode = 0o755
            archive.addfile(directory)
            entry = tarfile.TarInfo('HQGram/HQGram')
            entry.mode = 0o755
            content = self.binary.read_bytes()
            if kind in ('link', 'hardlink'):
                entry.type = tarfile.SYMTYPE if kind == 'link' else tarfile.LNKTYPE
                entry.linkname = '/bin/sh'
                archive.addfile(entry)
            elif kind in ('traversal', 'absolute'):
                entry.name = ('HQGram/../HQGram' if kind == 'traversal'
                              else '/HQGram/HQGram')
                entry.size = len(content)
                archive.addfile(entry, io.BytesIO(content))
            else:
                entry.size = len(content)
                archive.addfile(entry, io.BytesIO(content))
        self.sign()

    def sign(self):
        content = self.archive.read_bytes()
        asset = dict(name='HQGram-7.5.4-7540400-linux-x64.tar.xz',
                     size=len(content), sha256=hashlib.sha256(content).hexdigest())
        payload = json.dumps(dict(build=7540400, tag='v7.5.4', linux=asset),
                             separators=(',', ':')).encode()
        signature = subprocess.run(['openssl', 'dgst', '-sha256', '-sign',
                                    str(self.private)], input=payload,
                                   stdout=subprocess.PIPE, check=True).stdout
        self.manifest.write_text(json.dumps(dict(
            payload=base64.b64encode(payload).decode(),
            signature=base64.b64encode(signature).decode())))

    def invoke(self, action='prepare', success=True):
        result = subprocess.run([str(self.target), action, str(self.archive),
                                 str(self.manifest), str(self.work)], env=self.env,
                                stdout=subprocess.PIPE, text=True, timeout=15)
        if success:
            self.assertEqual(result.returncode, 0, result.stdout)
        else:
            self.assertNotEqual(result.returncode, 0, result.stdout)
        return result.stdout.strip()

    def test_good_archive(self):
        stage = pathlib.Path(self.invoke())
        self.assertEqual((stage / 'New').read_bytes(), self.binary.read_bytes())
        self.assertEqual(stage.stat().st_mode & 0o777, 0o700)

    def test_broken_archive(self):
        self.archive.write_bytes(b'bad archive')
        self.sign()
        self.invoke(success=False)

    def test_truncated_archive(self):
        self.archive.write_bytes(self.archive.read_bytes()[:100])
        self.sign()
        self.invoke(success=False)

    def test_wrong_signature(self):
        envelope = json.loads(self.manifest.read_text())
        envelope['signature'] = base64.b64encode(b'wrong').decode()
        self.manifest.write_text(json.dumps(envelope))
        self.invoke(success=False)

    def test_wrong_digest(self):
        with self.archive.open('ab') as archive:
            archive.write(b'bad')
        self.invoke(success=False)

    def test_link(self):
        self.make_archive('link')
        self.invoke(success=False)

    def test_hardlink(self):
        self.make_archive('hardlink')
        self.invoke(success=False)

    def test_absolute(self):
        self.make_archive('absolute')
        self.invoke(success=False)

    def test_helper_rejects_extra_arguments(self):
        result = subprocess.run([str(self.target), '-hqgram-update-helper',
                                 str(os.getpid()), str(self.root), '-workdir',
                                 str(self.work), '-url', 'https://example.invalid'],
                                env=self.env, timeout=5)
        self.assertNotEqual(result.returncode, 0)

    def test_traversal(self):
        self.make_archive('traversal')
        self.invoke(success=False)

    def test_write_failure_keeps_original(self):
        def limit_writes():
            resource.setrlimit(resource.RLIMIT_FSIZE, (1024, 1024))
        result = subprocess.run([str(self.target), 'prepare', str(self.archive),
                                 str(self.manifest), str(self.work)], env=self.env,
                                preexec_fn=limit_writes, timeout=15,
                                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.target.stat().st_ino, self.original_inode)
        self.assertEqual(self.target.read_bytes(), self.binary.read_bytes())

    @unittest.skipUnless(sys.platform.startswith('linux'), 'Linux process locks')
    def test_read_only(self):
        self.root.chmod(0o555)
        try:
            self.invoke(success=False)
        finally:
            self.root.chmod(0o700)

    @unittest.skipUnless(sys.platform.startswith('linux'), 'Linux process locks')
    def test_second_copy(self):
        child = subprocess.Popen([str(self.target), 'hold'], env=self.env)
        self.children.append(child)
        time.sleep(0.2)
        self.invoke(success=False)

    @unittest.skipUnless(sys.platform.startswith('linux'), 'Linux replacement')
    def test_successful_restart(self):
        self.invoke('update')
        self.wait_for(self.work / 'started')
        self.wait_for(self.work / 'confirmed')
        self.assertEqual((self.work / 'started').read_text(), str(self.work))

    @unittest.skipUnless(sys.platform.startswith('linux'), 'Linux replacement')
    def test_crash_rolls_back(self):
        (self.work / 'crash').touch()
        self.invoke('update')
        self.wait_for(self.work / 'rolled-back')
        self.assertEqual(self.target.read_bytes(), self.binary.read_bytes())
        self.assertEqual(self.target.stat().st_ino, self.original_inode)

    @unittest.skipUnless(sys.platform.startswith('linux'), 'Linux replacement')
    def test_cancelled_restart(self):
        self.invoke('cancel')
        self.assertEqual(self.target.read_bytes(), self.binary.read_bytes())
        self.assertFalse(list(self.root.glob('.hqgram-update-*')))

    @unittest.skipUnless(sys.platform.startswith('linux'), 'Linux replacement')
    def test_exit_without_consent(self):
        self.invoke('no-consent')
        until = time.monotonic() + 5
        while list(self.root.glob('.hqgram-update-*')) and time.monotonic() < until:
            time.sleep(0.05)
        self.assertFalse(list(self.root.glob('.hqgram-update-*')))
        self.assertFalse((self.work / 'started').exists())
        self.assertEqual(self.target.stat().st_ino, self.original_inode)

    @unittest.skipUnless(sys.platform.startswith('linux'), 'Linux replacement')
    def test_ready_write_failure_rolls_back_after_kill(self):
        (self.work / 'no-ready').touch()
        self.invoke('update')
        self.wait_for(self.work / 'rolled-back', timeout=115)
        self.assertEqual(self.target.stat().st_ino, self.original_inode)

    def wait_for(self, path, timeout=15):
        until = time.monotonic() + timeout
        while time.monotonic() < until:
            if path.exists():
                return
            time.sleep(0.05)
        self.fail('missing ' + str(path))


if __name__ == '__main__':
    unittest.main()
