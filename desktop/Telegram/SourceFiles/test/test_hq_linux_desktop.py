#!/usr/bin/env python3
import json
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile
import time
import unittest
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parents[3]
LINUX = ROOT / 'Telegram/SourceFiles/platform/linux'


class DesktopTests(unittest.TestCase):
    def test_foreign_installations_are_untouched(self):
        source = (LINUX / 'specific_linux.cpp').read_text()
        for forbidden in ('/.TelegramDesktop/', '%1telegram.desktop',
                          '%1telegramdesktop.desktop', 'icons + u"telegram.png"',
                          'org.telegram.desktop._', '%1ayugram.desktop'):
            self.assertNotIn(forbidden, source)
        self.assertIn('u"/HQGram/"_q', source)
        self.assertIn('u"com.hqgram.desktop"_q', source)

    def test_desktop_identity(self):
        path = ROOT / 'lib/xdg/com.hqgram.desktop.desktop'
        source = path.read_text()
        for expected in ('Name=HQGram', 'TryExec=HQGram',
                         'Exec=HQGram -- %U', 'Icon=com.hqgram.desktop',
                         'StartupWMClass=com.hqgram.desktop', 'Exec=HQGram -quit'):
            self.assertIn(expected, source)
        self.assertNotIn('AyuGram', source)
        self.assertNotIn('MimeType=', source)
        service = (path.parent / 'com.hqgram.desktop.service').read_text()
        self.assertIn('Name=com.hqgram.desktop', service)
        self.assertIn('/HQGram', service)
        app = ET.parse(path.parent / 'com.hqgram.desktop.metainfo.xml').getroot()
        self.assertEqual(app.findtext('id'), 'com.hqgram.desktop')
        self.assertEqual(app.findtext('name'), 'HQGram')

    def test_embedded_icons(self):
        resource = ROOT / 'Telegram/Resources/qrc/telegram/telegram.qrc'
        aliases = {node.attrib['alias']: (resource.parent / node.text).resolve()
                   for node in ET.parse(resource).iter('file')}
        self.assertEqual(aliases['com.hqgram.desktop.desktop'].name,
                         'com.hqgram.desktop.desktop')
        for suffix in ('', '_attention', '_mute'):
            icon = aliases[f'icons/tray/monochrome{suffix}.svg']
            self.assertEqual(icon.name, f'hqgram_tray{suffix}.svg')
            ET.parse(icon)
        source = (LINUX / 'tray_linux.cpp').read_text()
        self.assertIn(':/gui/art/ayu/hqgram/app.png', source)

    def test_consent_is_required(self):
        source = (LINUX / 'specific_linux.cpp').read_text()
        self.assertIn('if (HQLinkHandlingEnabled && args.isEmpty() && !onlyMainGroup)', source)
        startup = source.split('void start() {', 1)[1].split('void finish()', 1)[0]
        self.assertNotIn('InstallLauncher()', startup)
        handling = source.split('void SetHQLinkHandling(', 1)[1].split('void SetApplicationIcon', 1)[0]
        self.assertIn('if (!userAction) {\n\t\tInstallLauncher();\n\t\treturn;', handling)
        self.assertNotIn('create_from_commandline', handling)
        self.assertNotIn('set_as_default', source.split('void InstallLauncher()', 1)[1].split('void RemoveHQLinkAssociations', 1)[0])

    @unittest.skipUnless(sys.platform == 'linux' and shutil.which('update-desktop-database')
                         and (shutil.which('xdg-mime') or shutil.which('gio')),
                         'Linux desktop MIME tools unavailable')
    def test_implicit_telegram_handler_survives_install(self):
        with tempfile.TemporaryDirectory(prefix='hqgram-mime-test-') as name:
            home = pathlib.Path(name)
            applications = home / 'share/applications'
            applications.mkdir(parents=True)
            (home / 'config').mkdir()
            (home / 'system-share').mkdir()
            (home / 'system-config').mkdir()
            environment = os.environ.copy()
            environment.pop('TZ', None)
            environment.update(HOME=str(home), XDG_DATA_HOME=str(home / 'share'),
                               XDG_CONFIG_HOME=str(home / 'config'),
                               XDG_CACHE_HOME=str(home / 'cache'),
                               XDG_DATA_DIRS=str(home / 'system-share'),
                               XDG_CONFIG_DIRS=str(home / 'system-config'),
                               XDG_CURRENT_DESKTOP='Generic', LC_ALL='C')
            foreign = applications / 'org.telegram.desktop.desktop'
            foreign.write_text('[Desktop Entry]\nType=Application\nName=Telegram\n'
                               'Exec=/bin/true %U\nMimeType=x-scheme-handler/tg;\n')
            original = foreign.read_bytes()
            update = lambda: subprocess.run(['update-desktop-database', str(applications)],
                                             env=environment, check=True, capture_output=True)
            def check_handler():
                if shutil.which('xdg-mime'):
                    result = subprocess.check_output(['xdg-mime', 'query', 'default',
                                                      'x-scheme-handler/tg'],
                                                     env=environment, text=True)
                    self.assertEqual(result.strip(), foreign.name)
                if shutil.which('gio'):
                    result = subprocess.check_output(['gio', 'mime', 'x-scheme-handler/tg'],
                                                     env=environment, text=True)
                    self.assertIn(f': {foreign.name}', result.splitlines()[0])
            update()
            check_handler()
            template = (ROOT / 'lib/xdg/com.hqgram.desktop.desktop').read_text()
            own = applications / 'com.hqgram.desktop.desktop'
            own.write_text(template.replace('TryExec=HQGram', 'TryExec=/bin/true')
                           .replace('Exec=HQGram', 'Exec=/bin/true'))
            update()
            check_handler()
            self.assertEqual(foreign.read_bytes(), original)
            self.assertFalse((home / 'config/mimeapps.list').exists())
            self.assertFalse(list(applications.glob('userapp-*')))

    @unittest.skipUnless(shutil.which('c++'), 'C++ compiler unavailable')
    def test_exec_argument_roundtrip(self):
        with tempfile.TemporaryDirectory(prefix='hqgram-desktop-test-') as temp:
            temp = pathlib.Path(temp)
            code = temp / 'test.cpp'
            code.write_text(r'''
#include "desktop_entry_linux.h"
#include <cassert>
#include <iostream>
int main(int argc, char **argv) {
    using Platform::DesktopEntryCommand;
    using Platform::RemoveDesktopAssociation;
    assert(RemoveDesktopAssociation("[Default Applications]\nx-scheme-handler/tg=org.telegram.desktop.desktop;\n", "com.hqgram.desktop.desktop")
        == "[Default Applications]\nx-scheme-handler/tg=org.telegram.desktop.desktop;\n");
    assert(RemoveDesktopAssociation("[Default Applications]\nx-scheme-handler/tg=com.hqgram.desktop.desktop;\nx-scheme-handler/ton=org.telegram.desktop.desktop;com.hqgram.desktop.desktop;other.desktop;\n[Added Associations]\nx-scheme-handler/tg=com.hqgram.desktop.desktop;org.telegram.desktop.desktop;\n", "com.hqgram.desktop.desktop")
        == "[Default Applications]\nx-scheme-handler/ton=org.telegram.desktop.desktop;other.desktop;\n[Added Associations]\nx-scheme-handler/tg=org.telegram.desktop.desktop;\n");
    assert(RemoveDesktopAssociation("[Default Applications]\r\nx-scheme-handler/tg = com.hqgram.desktop.desktop;org.telegram.desktop.desktop;\r\n[Unrelated]\nx-scheme-handler/tg=com.hqgram.desktop.desktop;\n", "com.hqgram.desktop.desktop")
        == "[Default Applications]\r\nx-scheme-handler/tg =org.telegram.desktop.desktop;\r\n[Unrelated]\nx-scheme-handler/tg=com.hqgram.desktop.desktop;\n");
    if (argc > 1) {
        std::cout << DesktopEntryCommand({argv + 1, argv + argc}, true);
        return 0;
    }
    assert(DesktopEntryCommand({"/Программа HQGram/HQGram", "-workdir", "Данные HQGram"}, true)
        == "\"/Программа HQGram/HQGram\" -workdir \"Данные HQGram\" %U");
    assert(DesktopEntryCommand({"/opt/HQGram/HQGram", "-workdir", "/home/user/.local/share/HQGram/"}, true)
        == "/opt/HQGram/HQGram -workdir /home/user/.local/share/HQGram/ %U");
    assert(DesktopEntryCommand({"a%b", "a\\b\"$`"}, false)
        == "a%%b \"a\\\\b\\\"\\$\\`\"");
    assert(DesktopEntryCommand({"HQGram", "-quit"}, false)
        == "HQGram -quit");
}
''')
            executable = temp / 'test'
            subprocess.run(['nice', '-n', '10', 'c++', '-std=c++20', '-O0', '-g',
                            '-I', str(LINUX), str(code), '-o', str(executable)],
                           check=True, capture_output=True)
            subprocess.run([str(executable)], check=True)
            if sys.platform != 'linux' or not shutil.which('gio'):
                return
            folder = temp / 'Программа HQGram'
            folder.mkdir()
            # GLib looks for the program before it expands %%, so its name cannot have a percent sign.
            program = folder / 'HQGram $'
            capture = temp / 'arguments.json'
            program.write_text('#!/usr/bin/env python3\n'
                               'import json, os, sys\n'
                               'with open(os.environ["HQ_DESKTOP_CAPTURE"], "w") as f:\n'
                               '    json.dump(sys.argv[1:], f)\n')
            program.chmod(0o700)
            arguments = [str(program), '-workdir', 'Данные HQGram % \" $ ` \\']
            command = subprocess.check_output([str(executable), *arguments], text=True)
            desktop = temp / 'com.hqgram.desktop.desktop'
            desktop.write_text('[Desktop Entry]\nType=Application\nName=HQGram\n'
                               'Exec=' + command.replace('\\', '\\\\') + '\n')
            environment = os.environ.copy()
            environment.pop('TZ', None)
            environment.update(HOME=str(temp), XDG_DATA_HOME=str(temp / 'share'),
                               XDG_CONFIG_HOME=str(temp / 'config'),
                               HQ_DESKTOP_CAPTURE=str(capture))
            launched = subprocess.run(['gio', 'launch', str(desktop),
                                       'tg://resolve?domain=hqgram'],
                                      env=environment, capture_output=True)
            self.assertEqual(launched.returncode, 0, launched.stderr.decode())
            for _ in range(50):
                if capture.exists():
                    break
                time.sleep(0.02)
            self.assertEqual(json.loads(capture.read_text()),
                             arguments[1:] + ['tg://resolve?domain=hqgram'])


if __name__ == '__main__':
    unittest.main()
