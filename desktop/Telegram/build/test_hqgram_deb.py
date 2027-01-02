import configparser
import hashlib
import io
from pathlib import Path
import sys
import tarfile
import tempfile
import unittest
import xml.etree.ElementTree as ET

sys.path.insert(0, str(Path(__file__).resolve().parent))
import hqgram_deb as deb
import hqgram_linux as linux


def parts(path):
    data = path.read_bytes()
    assert data[:8] == b'!<arch>\n'
    result, at = {}, 8
    while at < len(data):
        head = data[at:at + 60]
        assert head[58:] == b'`\n'
        size = int(head[48:58])
        result[head[:16].decode().strip()] = data[at + 60:at + 60 + size]
        at += 60 + size + size % 2
    return result


class DebTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        binary = self.root / 'program'
        binary.write_bytes(b'\x7fELF\x02\x01\x01' + bytes(9) + b'\x03\x00\x3e\x00' + bytes(3001)
                           + b'\0HQGram build 7540400\0')
        self.program = binary.read_bytes()
        self.archive = linux.package_binary(binary, self.root / 'archive', '7.5.4', 7540400)
        self.package = deb.make_deb(self.archive, self.root / 'one', '7.5.4', 7540400)
        self.parts = parts(self.package)
        self.data = tarfile.open(fileobj=io.BytesIO(self.parts['data.tar.xz']))
        self.control = tarfile.open(fileobj=io.BytesIO(self.parts['control.tar.xz']))

    def read(self, name):
        return self.data.extractfile('./' + name).read()

    def test_format_and_order(self):
        self.assertEqual(self.package.name, 'HQGram-7.5.4-7540400-linux-amd64.deb')
        self.assertEqual(list(self.parts), ['debian-binary', 'control.tar.xz', 'data.tar.xz'])
        self.assertEqual(self.parts['debian-binary'], b'2.0\n')

    def test_control_has_no_scripts(self):
        self.assertEqual(sorted(self.control.getnames()), ['.', './control', './md5sums'])
        text = self.control.extractfile('./control').read().decode()
        fields = dict(line.split(': ', 1) for line in text.splitlines() if not line.startswith(' '))
        self.assertEqual(fields['Package'], 'hqgram')
        self.assertEqual(fields['Version'], '7.5.4-7540400')
        self.assertEqual(fields['Architecture'], 'amd64')
        self.assertTrue(fields['Depends'].startswith('libc6 (>= 2.28), '))
        self.assertIn('libgtk-3-0t64 | libgtk-3-0', fields['Depends'])
        self.assertNotIn(',,', fields['Depends'].replace(' ', '') + fields['Recommends'].replace(' ', ''))
        self.assertIn('pkexec | policykit-1', fields['Recommends'])
        self.assertTrue(text.endswith('\n'))

    def test_files_belong_to_root_and_nobody_can_change_them(self):
        for entry in self.data.getmembers():
            self.assertEqual((entry.uid, entry.gid, entry.uname, entry.gname), (0, 0, 'root', 'root'))
            self.assertTrue(entry.name == '.' or entry.name.startswith('./usr'), entry.name)
            if not entry.issym():
                self.assertFalse(entry.mode & 0o7022, entry.name)
        names = self.data.getnames()
        self.assertEqual(len(names), len(set(names)))
        for name in names:
            self.assertTrue(name == '.' or str(Path(name).parent) in {'.', *(n[2:] for n in names)})

    def test_program_and_command(self):
        self.assertEqual(self.read(deb.PROGRAM), self.program)
        self.assertEqual(self.data.getmember('./' + deb.PROGRAM).mode, 0o755)
        link = self.data.getmember('./' + deb.COMMAND)
        self.assertTrue(link.issym())
        self.assertEqual(link.linkname, '../lib/hqgram/HQGram')

    def test_menu_entry_and_service(self):
        entry = configparser.RawConfigParser(strict=False)
        entry.optionxform = str
        entry.read_string(self.read('usr/share/applications/com.hqgram.desktop.desktop').decode())
        main = entry['Desktop Entry']
        self.assertEqual(main['TryExec'], '/usr/bin/hqgram')
        self.assertEqual(main['Exec'], '/usr/bin/hqgram -- %U')
        self.assertNotIn('MimeType', main)
        self.assertEqual(entry['Desktop Action quit']['Exec'], '/usr/bin/hqgram -quit')
        service = self.read('usr/share/dbus-1/services/com.hqgram.desktop.service').decode()
        self.assertIn('Exec=/usr/bin/hqgram\n', service)

    def test_update_policy(self):
        policy = ET.fromstring(self.read('usr/share/polkit-1/actions/com.hqgram.desktop.update.policy'))
        self.assertEqual(policy.findtext('icon_name'), deb.APP_ID)
        action, = policy.findall('action')
        self.assertEqual(action.get('id'), 'com.hqgram.desktop.update')
        self.assertEqual({item.get('key'): item.text for item in action.findall('annotate')}, {
            'org.freedesktop.policykit.exec.path': '/' + deb.PROGRAM,
            'org.freedesktop.policykit.exec.argv1': '-hqgram-install-package'})
        self.assertEqual({item.tag: item.text for item in action.find('defaults')},
                         dict(allow_any='no', allow_inactive='no', allow_active='auth_admin'))
        self.assertEqual({item.get('{http://www.w3.org/XML/1998/namespace}lang')
                          for item in action.findall('message')}, {None, 'ru'})

    def test_checksums(self):
        listed = dict(reversed(line.split('  ')) for line in
                      self.control.extractfile('./md5sums').read().decode().splitlines())
        files = {e.name[2:] for e in self.data.getmembers() if e.isreg()}
        self.assertEqual(set(listed), files)
        for name, value in listed.items():
            self.assertEqual(hashlib.md5(self.read(name)).hexdigest(), value)

    def test_same_program_gives_the_same_package(self):
        again = deb.make_deb(self.archive, self.root / 'two', '7.5.4', 7540400)
        self.assertEqual(again.read_bytes(), self.package.read_bytes())

    def test_refuses_to_relabel_an_old_program(self):
        with self.assertRaisesRegex(ValueError, 'build'):
            deb.make_deb(self.archive, self.root / 'wrong', '7.6.1', 7610100)

    def test_existing_package_is_preserved(self):
        with self.assertRaises(FileExistsError):
            deb.make_deb(self.archive, self.root / 'one', '7.5.4', 7540400)


if __name__ == '__main__':
    unittest.main()
