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


class UpdateTools(unittest.TestCase):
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
        cls.system = cls.tools_path.resolve() / 'system'
        cls.system.mkdir()
        paths = dict(Program='HQGram', List='hqgram.list', Stage='cache/hqgram-XXXXXX',
                     Pkexec='pkexec', Apt='apt-get', Dpkg='dpkg', Fields='dpkg-deb', Query='dpkg-query')
        (include / 'update_hq_deb_paths.h').write_text(
            '#pragma once\nnamespace Core::HQLinuxUpdate {\n'
            + ''.join(f'inline constexpr auto k{name} = "{cls.system / path}";\n'
                      for name, path in paths.items()) + '}\n')
        (cls.tools_path / 'CMakeLists.txt').write_text(f'''
cmake_minimum_required(VERSION 3.24)
project(hq_linux_update_test LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
find_package(Qt6 REQUIRED COMPONENTS Core)
find_package(OpenSSL REQUIRED COMPONENTS Crypto)
find_package(LibLZMA REQUIRED)
add_executable(hq_linux_update_test
    "{SOURCE}/core/update_hq_linux.cpp"
    "{SOURCE}/core/update_hq_deb.cpp"
    "{SOURCE}/core/update_hq_verify.cpp"
    "{SOURCE}/test/hq_update_linux_test_app.cpp")
target_compile_definitions(hq_linux_update_test PRIVATE HQGRAM_PORTABLE_LINUX)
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


class LinuxUpdateTest(UpdateTools):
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

    def test_password_prompt_command(self):
        tool = self.system / 'pkexec'
        tool.unlink(missing_ok=True)
        command = [self.binary, 'pkexec', self.work]
        self.assertEqual(subprocess.run(command, timeout=5).returncode, 127)
        for code in (0, 10, 11, 12, 13, 126, 127):
            tool.write_text(f'#!{sys.executable}\nimport json, sys\n'
                            f'print(json.dumps(sys.argv[1:]), file=open({str(self.manifest)!r}, "w"))\n'
                            f'sys.exit({code})\n')
            tool.chmod(0o755)
            self.assertEqual(subprocess.run(command, timeout=5).returncode, code)
            self.assertEqual(json.loads(self.manifest.read_text()), [
                '--disable-internal-agent', str(self.system / 'HQGram'),
                '-hqgram-install-package', str(self.work)])

    def test_restart_replaces_process_and_filters_flags(self):
        program = self.system / 'HQGram'
        program.write_text(f'#!{sys.executable}\nimport json, os, sys\n'
                           'print(json.dumps([os.getpid(), *sys.argv[1:]]))\n')
        program.chmod(0o755)
        with subprocess.Popen([self.binary, 'restart', self.work],
                              stdout=subprocess.PIPE) as child:
            output, _ = child.communicate(timeout=5)
            self.assertEqual(child.returncode, 0)
            self.assertEqual(json.loads(output), [child.pid, '-workdir', str(self.work),
                                                  '-many', '-startintray'])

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


@unittest.skipUnless(sys.platform.startswith('linux') and os.geteuid() == 0,
                     'Linux package installation as root')
class PackageTest(UpdateTools):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix="hq package Кириллица ' ")
        self.addCleanup(temporary.cleanup)
        self.cache = pathlib.Path(temporary.name)
        self.target = self.system / 'HQGram'
        shutil.copy2(self.binary, self.target)
        self.target.chmod(0o755)
        (self.system / 'hqgram.list').touch()
        (self.system / 'cache').mkdir(exist_ok=True)
        self.called = self.system / 'called'
        self.called.unlink(missing_ok=True)
        self.installed = self.system / 'version'
        self.installed.write_text('7.5.4-7540300')
        self.mode = self.system / 'mode'
        self.mode.write_text('')
        fake = (SOURCE / 'test/hq_update_fake_dpkg.py').read_text()
        for name in ('apt-get', 'dpkg', 'dpkg-deb', 'dpkg-query'):
            tool = self.system / name
            tool.write_text(f'#!{sys.executable}\n' + fake)
            tool.chmod(0o755)
        self.env = dict(os.environ, PKEXEC_UID='65534', APT_CONFIG='untrusted')
        self.manifest = self.cache / 'manifest.json'
        self.sign()

    def sign(self, build=7540400):
        self.package = self.cache / f'HQGram-7.5.4-{build}-linux-amd64.deb'
        self.archive = self.cache / f'HQGram-7.5.4-{build}-linux-x64.tar.xz'
        (self.system / 'source').write_text(str(self.package))
        def asset(path, content):
            path.write_bytes(content)
            os.chown(path, 65534, -1)
            return dict(name=path.name, size=len(content), sha256=hashlib.sha256(content).hexdigest())
        payload = json.dumps(dict(build=build, tag='test',
                                  linux_deb=asset(self.package, b'signed package'),
                                  linux=asset(self.archive, b'archive'))).encode()
        signature = subprocess.run(['openssl', 'dgst', '-sha256', '-sign', self.private],
                                   input=payload, capture_output=True, check=True).stdout
        self.manifest.write_text(json.dumps(dict(payload=base64.b64encode(payload).decode(),
                                                 signature=base64.b64encode(signature).decode())))
        os.chown(self.manifest, 65534, -1)

    def invoke(self, expected, *extra, directory=None):
        result = subprocess.run([self.target, '-hqgram-install-package', directory or self.cache,
                                 *extra], env=self.env, timeout=10)
        self.assertEqual(result.returncode, expected)
        self.assertEqual(list((self.system / 'cache').iterdir()), [])

    def test_select_package_only_with_dpkg_record(self):
        def selected(target):
            return subprocess.check_output([target, 'cache', self.cache], text=True).strip()
        self.assertEqual(selected(self.target), self.package.name)
        self.assertFalse(self.archive.exists())
        self.sign()
        self.assertEqual(selected(self.binary), self.archive.name)
        self.sign()
        (self.system / 'hqgram.list').unlink()
        self.assertEqual(selected(self.target), self.archive.name)

    def test_copy_survives_user_file_replacement(self):
        self.mode.write_text('swap')
        self.invoke(0)
        self.assertEqual(self.package.read_bytes(), b'replaced')
        self.assertEqual(self.called.read_text(), 'apt-get')

    def test_fallback(self):
        (self.system / 'apt-get').unlink()
        self.invoke(0)
        self.assertEqual(self.called.read_text(), 'dpkg')

    def test_already_installed(self):
        for build in (7540400, 7540500):
            self.installed.write_text(f'7.5.4-{build}')
            self.invoke(10)
        self.assertFalse(self.called.exists())

    def test_arguments_and_identity(self):
        self.invoke(11, 'extra')
        self.invoke(11, directory='relative')
        for uid in ('', ' 65534', '-1', '65534x', '4294967296'):
            self.env['PKEXEC_UID'] = uid
            self.invoke(11)
        del self.env['PKEXEC_UID']
        self.invoke(11)
        self.env['PKEXEC_UID'] = '65534'
        self.target.chmod(0o775)
        self.invoke(11)

    def test_unsafe_inputs(self):
        for path in (self.manifest, self.package):
            os.chown(path, 0, -1)
            self.invoke(11)
            os.chown(path, 65534, -1)
            saved = path.rename(path.with_suffix('.saved'))
            path.symlink_to(saved)
            self.invoke(11)
            path.unlink()
            os.mkfifo(path)
            os.chown(path, 65534, -1)
            self.invoke(11)
            path.unlink()
            saved.rename(path)
        self.assertFalse(self.called.exists())

    def test_bad_manifest_and_package(self):
        self.package.write_bytes(b'broken package')
        self.invoke(11)
        self.package.write_bytes(b'short')
        self.invoke(11)
        self.sign()
        envelope = json.loads(self.manifest.read_text())
        envelope['signature'] = base64.b64encode(b'wrong').decode()
        self.manifest.write_text(json.dumps(envelope))
        self.invoke(11)
        self.manifest.write_bytes(bytes(65537))
        self.invoke(11)
        for build in (7540200, 7540300):
            self.sign(build)
            self.invoke(10)
        self.assertFalse(self.called.exists())

    def test_bad_fields_or_interruption(self):
        for mode in ('Package', 'Architecture', 'Version', 'signal'):
            self.mode.write_text(mode)
            self.invoke(11)
        self.assertFalse(self.called.exists())

    def test_installation_errors(self):
        for mode, expected in [('busy', 12), ('failure', 13), ('unchanged', 13)]:
            self.mode.write_text(mode)
            self.invoke(expected)


if __name__ == '__main__':
    unittest.main()
