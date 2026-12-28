import re
from pathlib import Path
import unittest


SETUP = Path(__file__).resolve().parents[2] / 'build/hqgram_setup.iss'


class WindowsSetupTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.source = SETUP.read_text(encoding='utf-8')

    def test_updating_never_closes_a_running_copy(self):
        self.assertIn('CloseApplications=no', self.source)
        self.assertNotIn('TerminateProcess', self.source)
        self.assertIn('WaitForSingleObject(ParentProcess, 100)', self.source)
        self.assertIn('RestartAllowed := not RunningCopy(0)', self.source)
        self.assertIn('not RestartAllowed or RunningCopy(0)', self.source)
        self.assertIn('FilesAvailable', self.source)

    def test_manual_installation_asks_a_running_copy_to_quit(self):
        close = self.source[self.source.index('function CloseHQGram'):self.source.index('function BackupInstalledFiles')]
        self.assertLess(close.index("CustomMessage('CloseRunning')"), close.index('QuitParameters(Commands[Index])'))
        self.assertIn('FilesAvailable', close)
        self.assertNotIn('taskkill', self.source.lower())
        prepare = self.source[self.source.index('function PrepareToInstall'):]
        self.assertLess(prepare.index('if not AutomaticUpdate then begin'), prepare.index('CloseHQGram'))
        self.assertLess(prepare.index('CloseHQGram'), prepare.index('RegisteredUpdateDirectory'))
        for name in ('CloseRunning', 'CloseFailed'):
            self.assertEqual(len(re.findall(rf'^(?:english|ru)\.{name}=', self.source, re.MULTILINE)), 2)

    def test_updates_are_bound_to_registered_directory(self):
        self.assertIn("'InstallLocation'", self.source)
        self.assertIn("'UninstallString'", self.source)
        self.assertIn('RegisteredUpdateDirectory', self.source)
        self.assertIn("'{param:HQWAITPID|0}'", self.source)
        self.assertIn("'{param:HQREADY|}'", self.source)
        self.assertIn('SignalReady', self.source)
        self.assertIn("'{param:HQCANCEL|}'", self.source)
        self.assertIn('WaitForSingleObject(CancelHandle, 0)', self.source)

    def test_every_replaced_file_is_backed_up_before_installing(self):
        sources = re.findall(r'^Source: "\{#ReleasePath\}\\([^\"]+)";', self.source, re.MULTILINE)
        managed = re.findall(r"ManagedFiles\[[0-9]+\] := '([^']+)';", self.source)
        self.assertEqual(sources, managed)
        prepare = self.source[self.source.index('function PrepareToInstall'):]
        self.assertLess(prepare.index('OpenParentProcess'), prepare.index('SignalReady'))
        self.assertLess(prepare.index('RunningCopy(ParentProcessId)'), prepare.index('SignalReady'))
        self.assertLess(prepare.index('SignalReady'), prepare.index('WaitForHQGram'))
        self.assertLess(prepare.index('WaitForHQGram'), prepare.index('BackupInstalledFiles'))
        self.assertLess(prepare.index('FilesAvailable'), prepare.index('BackupInstalledFiles'))
        self.assertIn('RestoreInstalledFiles', self.source)
        self.assertIn('procedure DeinitializeSetup', self.source)

    def test_restart_and_rollback_run_without_a_shell(self):
        self.assertIn('StartHQGram', self.source)
        self.assertIn('ewWaitUntilIdle', self.source)
        self.assertNotIn('ResultCode = 259', self.source)
        self.assertIn("'{param:HQMANY|0}'", self.source)
        self.assertIn('RestoreInstalledFiles', self.source)
        self.assertNotIn('{cmd}', self.source)
        self.assertNotIn('ShellExec', self.source)
        self.assertNotIn('restartreplace', self.source)


if __name__ == '__main__':
    unittest.main()
