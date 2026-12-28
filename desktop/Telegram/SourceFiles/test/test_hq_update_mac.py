import os
import pathlib
import plistlib
import shutil
import signal
import subprocess
import tempfile
import time
import unittest


ROOT = pathlib.Path(__file__).resolve().parents[3]
SOURCE = ROOT / 'Telegram/SourceFiles'


class MacUpdateTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tools = tempfile.TemporaryDirectory(prefix='hq-update-test-tools-')
        cls.helper = pathlib.Path(cls.tools.name) / 'HQGramUpdater'
        cls.app = pathlib.Path(cls.tools.name) / 'HQGram'
        for source, output in [('core/update_hq_mac_helper.mm', cls.helper),
                               ('test/hq_update_mac_test_app.mm', cls.app)]:
            subprocess.run(['clang++', '-std=c++20', '-Wall', '-Wextra', '-Werror',
                            '-fobjc-arc', '-framework', 'Foundation', '-framework',
                            'AppKit', str(SOURCE / source), '-o', str(output)], check=True)

    @classmethod
    def tearDownClass(cls):
        cls.tools.cleanup()

    def setUp(self):
        self.directory = tempfile.TemporaryDirectory(prefix="hq update ' test-")
        self.root = pathlib.Path(self.directory.name).resolve()
        self.target = self.root / 'HQGram.app'
        self.stage = self.root / '.hqgram-update-test'
        self.stage.mkdir()
        self.work = self.root / 'work'
        self.work.mkdir()
        self.make_app(self.target, 7540199)
        self.make_app(self.stage / 'New.app', 7540200)
        self.helper = self.target / 'Contents/Helpers/HQGramUpdater'

    def tearDown(self):
        marker = self.work / 'started'
        if marker.exists():
            pid = int(marker.read_text().split()[0])
            try:
                os.kill(pid, signal.SIGTERM)
            except ProcessLookupError:
                pass
        self.directory.cleanup()

    def make_app(self, path, build, fail=False):
        (path / 'Contents/MacOS').mkdir(parents=True)
        (path / 'Contents/Helpers').mkdir()
        shutil.copy2(type(self).app, path / 'Contents/MacOS/HQGram')
        shutil.copy2(type(self).helper, path / 'Contents/Helpers/HQGramUpdater')
        info = dict(CFBundleIdentifier='com.hqgram.desktop', CFBundleName='HQGram',
                    CFBundlePackageType='APPL', CFBundleVersion=str(build),
                    CFBundleExecutable='HQGram', NSPrincipalClass='NSApplication',
                    LSUIElement=True, HQTestFail=fail)
        (path / 'Contents/Info.plist').write_bytes(plistlib.dumps(info))
        subprocess.run(['codesign', '--force', '--deep', '--sign', '-', str(path)],
                       check=True, capture_output=True)

    def replace(self):
        parent = subprocess.Popen(['/bin/sleep', '0.4'])
        installer = subprocess.Popen([self.helper, str(parent.pid), self.target,
                                      self.stage, '7540200', '-many', '-startintray',
                                      '-workdir', self.work], stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        parent.wait()
        stdout, stderr = installer.communicate(timeout=110)
        self.assertFalse(stdout, stdout)
        return installer.returncode, stderr

    def version(self):
        return plistlib.loads((self.target / 'Contents/Info.plist').read_bytes())['CFBundleVersion']

    def test_refuses_unprepared_arguments(self):
        result = subprocess.run([self.helper], capture_output=True)
        self.assertEqual(result.returncode, 2)

    def test_replaces_and_relaunches_with_original_flags(self):
        result, error = self.replace()
        self.assertEqual(result, 0, error)
        self.assertEqual(self.version(), '7540200')
        started = (self.work / 'started').read_text()
        self.assertIn('7540200', started)
        self.assertIn('-many -startintray -workdir', started)
        self.assertFalse(self.stage.exists())

    def test_waits_until_parent_exits(self):
        parent = subprocess.Popen(['/bin/sleep', '30'])
        installer = subprocess.Popen([self.helper, str(parent.pid), self.target,
                                      self.stage, '7540200', '-workdir', self.work],
                                     stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        try:
            time.sleep(0.5)
            self.assertIsNone(installer.poll())
            self.assertEqual(self.version(), '7540199')
        finally:
            parent.terminate()
            parent.wait()
        stdout, stderr = installer.communicate(timeout=110)
        self.assertEqual(installer.returncode, 0, (stdout, stderr))
        self.assertEqual(self.version(), '7540200')

    def test_closing_application_is_not_another_copy(self):
        # Launch Services still lists the application right after its process ends.
        parent = self.root / 'parent'
        parent.mkdir()
        subprocess.run(['/usr/bin/open', '-n', '-g', '-a', str(self.target), '--args',
                        '-workdir', str(parent)], check=True)
        marker = parent / 'started'
        for _ in range(100):
            if marker.exists():
                break
            time.sleep(0.1)
        pid = int(marker.read_text().split()[0])
        installer = subprocess.Popen([self.helper, str(pid), self.target, self.stage,
                                      '7540200', '-workdir', self.work])
        time.sleep(0.5)
        os.kill(pid, signal.SIGTERM)
        self.assertEqual(installer.wait(timeout=110), 0)
        self.assertEqual(self.version(), '7540200')

    def test_no_write_permission_keeps_old_version(self):
        if os.geteuid() == 0:
            self.skipTest('Permission test requires an unprivileged user')
        self.root.chmod(0o500)
        try:
            result, error = self.replace()
            self.assertEqual(result, 5, error)
            self.assertEqual(self.version(), '7540199')
        finally:
            self.root.chmod(0o700)

    def test_bad_signature_keeps_and_launches_old_version(self):
        with (self.stage / 'New.app/Contents/MacOS/HQGram').open('ab') as stream:
            stream.write(b'corrupted')
        result, error = self.replace()
        self.assertEqual(result, 5, error)
        self.assertEqual(self.version(), '7540199')
        self.assertIn('7540199', (self.work / 'started').read_text())
        self.assertFalse(self.stage.exists())

    def test_failed_new_launch_restores_old_version(self):
        shutil.rmtree(self.stage / 'New.app')
        self.make_app(self.stage / 'New.app', 7540200, fail=True)
        result, error = self.replace()
        self.assertEqual(result, 7, error)
        self.assertEqual(self.version(), '7540199')
        self.assertIn('7540199', (self.work / 'started').read_text())
        self.assertFalse(self.stage.exists())

    def test_second_running_copy_prevents_replacement(self):
        subprocess.run(['/usr/bin/open', '-n', '-a', str(self.target), '--args',
                        '-many', '-workdir', str(self.work)], check=True)
        marker = self.work / 'started'
        for _ in range(100):
            if marker.exists():
                break
            time.sleep(0.1)
        self.assertTrue(marker.exists())
        result, error = self.replace()
        self.assertEqual(result, 3, error)
        self.assertEqual(self.version(), '7540199')
        self.assertFalse(self.stage.exists())

    def test_cannot_replace_another_bundle(self):
        other = self.root / 'Other.app'
        self.make_app(other, 7540199)
        result = subprocess.run([self.helper, str(os.getpid()), other, self.stage, '7540200'],
                                capture_output=True)
        self.assertEqual(result.returncode, 2)
        self.assertTrue(self.stage.exists())
        self.assertEqual(self.version(), '7540199')


if __name__ == '__main__':
    unittest.main()
