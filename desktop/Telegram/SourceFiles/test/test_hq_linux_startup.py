#!/usr/bin/env python3
"""Run with --binary /path/to/HQGram on Linux, without an account."""

import argparse
import configparser
import hashlib
import os
import pathlib
import re
import shlex
import shutil
import subprocess
import sys
import tempfile
import time


APP_ID = 'com.hqgram.desktop'


def require(condition, message):
    if not condition:
        raise AssertionError(message)


def file_snapshot(path):
    if path.is_symlink():
        return ('link', os.readlink(path))
    if path.is_dir():
        return {entry.name: file_snapshot(entry) for entry in path.iterdir()}
    stat = path.stat()
    return (stat.st_mode, stat.st_mtime_ns,
            hashlib.sha256(path.read_bytes()).hexdigest())


def clean_environment(work):
    home = work / 'home'
    environment = {
        'PATH': os.defpath,
        'HOME': str(home),
        'USER': 'hqgram-test',
        'LOGNAME': 'hqgram-test',
        'SHELL': '/bin/sh',
        'LANG': 'C.UTF-8',
        'LC_ALL': 'C.UTF-8',
        'XDG_CONFIG_HOME': str(home / '.config'),
        'XDG_DATA_HOME': str(home / '.local/share'),
        'XDG_CACHE_HOME': str(home / '.cache'),
        'XDG_STATE_HOME': str(home / '.local/state'),
        'XDG_RUNTIME_DIR': str(work / 'runtime'),
        'TMPDIR': str(work / 'tmp'),
        'QT_QPA_PLATFORM': 'xcb',
    }
    for key in ('HOME', 'XDG_CONFIG_HOME', 'XDG_DATA_HOME', 'XDG_CACHE_HOME',
                'XDG_STATE_HOME', 'XDG_RUNTIME_DIR', 'TMPDIR'):
        pathlib.Path(environment[key]).mkdir(parents=True, mode=0o700,
                                             exist_ok=True)
    return environment


def write_file(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(data, encoding='utf-8')


def seed_foreign(home, work):
    guarded = []
    for relative in ('.TelegramDesktop', '.local/share/TelegramDesktop',
                     '.local/share/AyuGram', '.config/TelegramDesktop',
                     '.config/AyuGram'):
        directory = home / relative
        write_file(directory / 'tdata/do-not-touch', 'foreign account data\n')
        guarded.append(directory)
    fake = work / 'TelegramDesktop'
    write_file(fake, '#!/usr/bin/python3\nimport signal\nsignal.pause()\n')
    fake.chmod(0o700)
    desktop = ('[Desktop Entry]\nType=Application\nName=Telegram Desktop\n'
               f'Exec={fake} %u\nIcon=org.telegram.desktop\n'  # xdg-mime skips a quoted path
               'MimeType=x-scheme-handler/tg;\n')
    applications = home / '.local/share/applications'
    for name in ('org.telegram.desktop.desktop', 'telegram.desktop',
                 'telegramdesktop.desktop', 'ayugram.desktop.desktop'):
        path = applications / name
        write_file(path, desktop)
        guarded.append(path)
    for name in ('telegramdesktop.desktop', 'ayugram.desktop'):
        path = home / '.config/autostart' / name
        write_file(path, desktop)
        guarded.append(path)
    mime = ('[Default Applications]\n'
            'x-scheme-handler/tg=org.telegram.desktop.desktop;\n'
            '[Added Associations]\n'
            'x-scheme-handler/tg=org.telegram.desktop.desktop;\n')
    for path in (home / '.config/mimeapps.list', applications / 'mimeapps.list'):
        write_file(path, mime)
        guarded.append(path)
    for name in ('org.telegram.desktop', 'ayugram.desktop'):
        path = home / '.local/share/dbus-1/services' / (name + '.service')
        write_file(path, f'[D-BUS Service]\nName={name}\nExec="{fake}"\n')
        guarded.append(path)
    for name in ('telegram', 'org.telegram.desktop', 'ayugram'):
        path = home / '.local/share/icons/hicolor/256x256/apps' / (name + '.png')
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(b'foreign icon\n')
        guarded.append(path)
    return fake, {path: file_snapshot(path) for path in guarded}


def check_foreign(snapshots, fake):
    require(fake.poll() is None, 'the running fake Telegram Desktop was stopped')
    for path, before in snapshots.items():
        require(path.exists(), f'foreign entry was removed: {path}')
        require(file_snapshot(path) == before, f'foreign entry changed: {path}')
    handler = subprocess.check_output(
        ['xdg-mime', 'query', 'default', 'x-scheme-handler/tg'], text=True).strip()
    require(handler == 'org.telegram.desktop.desktop', 'the tg handler changed')


def read_group(path, group):
    parser = configparser.ConfigParser(interpolation=None, strict=False)
    parser.optionxform = str
    parser.read(path, encoding='utf-8')
    require(parser.has_section(group), f'missing {group} in {path}')
    return parser[group]


def check_desktop(home, binary, working):
    applications = home / '.local/share/applications'
    entries = list(applications.glob(APP_ID + '*.desktop'))
    require(entries, 'HQGram did not install its desktop file')
    matching = []
    for path in entries:
        entry = read_group(path, 'Desktop Entry')
        arguments = shlex.split(entry.get('Exec', '').replace('\\\\', '\\'))
        if '-workdir' not in arguments:
            continue
        index = arguments.index('-workdir')
        if pathlib.Path(arguments[index + 1]) != working:
            continue
        matching.append(path)
        require(entry.get('Name') == 'HQGram', 'wrong visible application name')
        require(entry.get('Icon') == APP_ID, 'wrong application icon name')
        require(entry.get('StartupWMClass') == APP_ID, 'wrong StartupWMClass')
        require(arguments[0] == str(binary), 'desktop Exec lost the binary path')
        require(index == 1, 'desktop Exec lost -workdir')
        require('MimeType' not in entry,
                'HQGram advertised a URL handler before user consent')
        service = home / '.local/share/dbus-1/services' / (path.stem + '.service')
        data = read_group(service, 'D-BUS Service')
        require(data.get('Name') == path.stem, 'wrong D-Bus service name')
        command = shlex.split(data.get('Exec', ''))
        require(command[:2] == [str(binary), '-workdir'] and pathlib.Path(command[2]) == working,
                'D-Bus Exec lost the binary or working path')
    require(len(matching) == 1, 'expected one desktop file for this work folder')
    icons = list((home / '.local/share/icons').rglob(APP_ID + '.png'))
    require(icons, 'HQGram did not install its own icon')
    require(any(path.read_bytes().startswith(b'\x89PNG\r\n\x1a\n') for path in icons),
            'the installed HQGram icon is not a PNG image')
    return matching[0]


def window_for(process):
    tree = subprocess.check_output(['xwininfo', '-root', '-tree'], text=True)
    for identifier in re.findall(r'^\s*(0x[0-9a-fA-F]+)\s', tree, re.MULTILINE):
        properties = subprocess.run(
            ['xprop', '-id', identifier, '_NET_WM_PID', 'WM_CLASS'],
            text=True, capture_output=True, check=False).stdout
        if re.search(r'_NET_WM_PID\(CARDINAL\) = ' + str(process.pid) + r'\b',
                     properties):
            if '"' + APP_ID + '"' not in properties:
                continue
            require(not re.search(r'telegram|ayugram', properties, re.IGNORECASE),
                    'HQGram uses a foreign window class')
            return identifier
    return None


def wait_started(process, working, timeout):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        require(process.poll() is None,
                f'HQGram exited before becoming ready ({process.returncode})')
        window = window_for(process)
        if window and (working / 'tdata').is_dir():
            return
        time.sleep(0.2)
    raise AssertionError('HQGram did not show a window and create its work data')


def run_app(binary, working, log, *arguments):
    return subprocess.Popen(
        ['nice', '-n', '10', str(binary), '-workdir', str(working), *arguments],
        stdout=log, stderr=subprocess.STDOUT)


def check_one(binary, work, home, snapshots, fake, scale, timeout):
    working = work / f'Данные HQGram {scale}'
    working.mkdir()
    os.environ['QT_SCALE_FACTOR'] = str(scale)
    with (work / f'start-{scale}.log').open('wb') as log:
        process = run_app(binary, working, log)
        try:
            wait_started(process, working, timeout)
            desktop = check_desktop(home, binary, working)
            check_foreign(snapshots, fake)
            second = run_app(binary, working, log)
            try:
                require(second.wait(timeout=timeout) == 0, 'second launch failed')
            finally:
                if second.poll() is None:
                    second.terminate()
                    second.wait(timeout=5)
            require(process.poll() is None, 'second launch stopped the first copy')
            check_foreign(snapshots, fake)
            entry = read_group(desktop, 'Desktop Entry')
            command = shlex.split(entry['Exec'].replace('\\\\', '\\'))
            command = [part for part in command if part not in ('%u', '%U')]
            command.append('tg://resolve?domain=hqgram_linux_test')
            incoming = subprocess.Popen(command, stdout=log, stderr=subprocess.STDOUT)
            try:
                require(incoming.wait(timeout=timeout) == 0, 'desktop tg launch failed')
            finally:
                if incoming.poll() is None:
                    incoming.terminate()
                    incoming.wait(timeout=5)
            require(process.poll() is None, 'incoming tg link stopped HQGram')
            check_foreign(snapshots, fake)
            quit_copy = run_app(binary, working, log, '-quit')
            try:
                require(quit_copy.wait(timeout=timeout) == 0, '-quit helper failed')
                require(process.wait(timeout=timeout) == 0, '-quit did not stop HQGram')
            finally:
                if quit_copy.poll() is None:
                    quit_copy.terminate()
                    quit_copy.wait(timeout=5)
            check_foreign(snapshots, fake)
        finally:
            if process.poll() is None:
                process.terminate()
                process.wait(timeout=5)
    print(f'PASS startup, desktop, icon, second launch, tg isolation and -quit at {scale * 100}%')


def child(arguments):
    work = arguments.work.resolve()
    home = pathlib.Path(os.environ['HOME'])
    require(home.resolve() == work / 'home', 'child requires the isolated test home')
    for key, relative in (('XDG_CONFIG_HOME', '.config'),
                          ('XDG_DATA_HOME', '.local/share')):
        require(os.environ.get(key) == str(home / relative),
                f'child requires isolated {key}')
    require('TZ' not in os.environ, 'test environment must not contain TZ')
    install = work / 'Установка HQGram'
    install.mkdir()
    binary = install / 'HQGram'
    shutil.copy2(arguments.binary, binary)
    binary.chmod(0o700)
    fake_path, snapshots = seed_foreign(home, work)
    with (work / 'fake-telegram.log').open('wb') as log:
        fake = subprocess.Popen([str(fake_path)], stdout=log, stderr=subprocess.STDOUT)
        try:
            check_foreign(snapshots, fake)
            elsewhere = work / 'Другая папка'
            elsewhere.mkdir()
            os.chdir(elsewhere)
            for scale in (1, 2):
                check_one(binary, work, home, snapshots, fake, scale, arguments.timeout)
            for path in (elsewhere / 'tdata', install / 'tdata',
                         home / '.local/share/HQGram/tdata'):
                require(not path.exists(), f'-workdir created data outside its folder: {path}')
        finally:
            fake.terminate()
            fake.wait(timeout=5)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--binary', type=pathlib.Path, required=True)
    parser.add_argument('--timeout', type=float, default=30)
    parser.add_argument('--child', action='store_true', help=argparse.SUPPRESS)
    parser.add_argument('--work', type=pathlib.Path, help=argparse.SUPPRESS)
    arguments = parser.parse_args()
    if arguments.child:
        child(arguments)
        return
    require(sys.platform.startswith('linux'), 'this startup test requires Linux')
    arguments.binary = arguments.binary.resolve(strict=True)
    require(arguments.binary.is_file(), '--binary must be an executable file')
    for tool in ('dbus-run-session', 'xvfb-run', 'Xvfb', 'xauth', 'xwininfo', 'xprop',
                 'xdg-mime', 'nice'):
        require(shutil.which(tool, path=os.defpath), f'missing test prerequisite {tool}')
    with tempfile.TemporaryDirectory(prefix='hqgram-linux-startup-') as name:
        work = pathlib.Path(name)
        environment = clean_environment(work)
        subprocess.run([
            'dbus-run-session', '--', 'xvfb-run', '--auto-servernum',
            '--server-args=-screen 0 1280x1024x24', sys.executable,
            str(pathlib.Path(__file__).resolve()), '--child', '--binary',
            str(arguments.binary), '--work', str(work), '--timeout',
            str(arguments.timeout)], env=environment, check=True, cwd=work)


if __name__ == '__main__':
    main()
