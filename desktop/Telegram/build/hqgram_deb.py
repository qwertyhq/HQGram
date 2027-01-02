"""Turn the finished Linux archive into a .deb package for Debian, Ubuntu and Linux Mint."""

import argparse
import hashlib
import io
from pathlib import Path
import sys
import tarfile
import tempfile

sys.dont_write_bytecode = True

from hqgram_release import check_linux_archive, linux_marker, release_version


DESKTOP = Path(__file__).resolve().parents[2]
RESOURCES = DESKTOP / 'Telegram/Resources'
APP_ID = 'com.hqgram.desktop'
PROGRAM = 'usr/lib/hqgram/HQGram'
COMMAND = 'usr/bin/hqgram'
STAMP = 1767225600  # Fixed, so that the same program always gives the same package.

# The first line is linked, the rest is opened by name when the program starts: without GTK it stops at once.
DEPENDS = '''
libc6 (>= 2.28), libglib2.0-0t64 | libglib2.0-0, libpango-1.0-0, libpangocairo-1.0-0, libpangoft2-1.0-0, libcairo2, libfontconfig1, libfreetype6,
libx11-6, libx11-xcb1, libxcb1, libxcb-keysyms1, libxcb-record0, libwayland-client0, libwayland-cursor0, libwayland-egl1,
libegl1, libgl1, libopengl0, libdrm2, libgbm1, libva2, libva-drm2, libva-x11-2, libvdpau1, libdbus-1-3, libudev1,
libgtk-3-0t64 | libgtk-3-0
'''
RECOMMENDS = '''
libwebkit2gtk-4.1-0 | libwebkitgtk-6.0-4 | libwebkit2gtk-4.0-37,
libpulse0, libasound2t64 | libasound2, libpipewire-0.3-0t64 | libpipewire-0.3-0, xdg-utils, desktop-file-utils, hicolor-icon-theme,
pkexec | policykit-1
'''


def control(version, build, size):
    line = lambda text: ' '.join(text.split())
    return f'''Package: hqgram
Version: {version}-{build}
Architecture: amd64
Maintainer: HQGram <77334656+qwertyhq@users.noreply.github.com>
Installed-Size: {(size + 1023) // 1024}
Depends: {line(DEPENDS)}
Recommends: {line(RECOMMENDS)}
Section: net
Priority: optional
Homepage: https://github.com/qwertyhq/HQGram
Description: HQGram messenger
 Unofficial Telegram client based on Telegram Desktop and AyuGram.
 It is not affiliated with Telegram.
'''


def shared_files():
    """Small files around the program: menu entry, icons, D-Bus service and license."""
    xdg = DESKTOP / 'lib/xdg'
    entry = (xdg / f'{APP_ID}.desktop').read_text(encoding='utf-8')
    if entry.count('Exec=HQGram') != 3:
        raise ValueError('Unexpected launcher template.')
    service = (xdg / f'{APP_ID}.service').read_text(encoding='utf-8')
    metainfo = (xdg / f'{APP_ID}.metainfo.xml').read_text(encoding='utf-8')
    files = {
        f'usr/share/polkit-1/actions/{APP_ID}.update.policy':
            (xdg / f'{APP_ID}.update.policy').read_text(encoding='utf-8'),
        f'usr/share/applications/{APP_ID}.desktop':
            entry.replace('Exec=HQGram', f'Exec=/{COMMAND}'),
        f'usr/share/dbus-1/services/{APP_ID}.service':
            service.replace('@CMAKE_INSTALL_FULL_BINDIR@/HQGram', f'/{COMMAND}'),
        f'usr/share/metainfo/{APP_ID}.metainfo.xml':
            metainfo.replace('<binary>HQGram<', '<binary>hqgram<'),
        'usr/share/doc/hqgram/copyright':
            (DESKTOP / 'LEGAL').read_text(encoding='utf-8').rstrip()
            + '\n\nHQGram source code: https://github.com/qwertyhq/HQGram\n'
            + 'On Debian systems the GNU General Public License version 3 is in\n'
            + '/usr/share/common-licenses/GPL-3.\n',
    }
    files = {name: text.encode('utf-8') for name, text in files.items()}
    icons = 'usr/share/icons/hicolor'
    files[f'{icons}/512x512/apps/{APP_ID}.png'] = (
        RESOURCES / 'art/ayu/default/hqgram.png').read_bytes()
    for source, name in (('hqgram_tray', ''), ('hqgram_tray_attention', '-attention'),
                         ('hqgram_tray_mute', '-mute')):
        files[f'{icons}/symbolic/apps/{APP_ID}{name}-symbolic.svg'] = (
            RESOURCES / f'icons/{source}.svg').read_bytes()
    return files


def member(name, *, kind=tarfile.REGTYPE, mode=0o644, size=0, link=''):
    entry = tarfile.TarInfo('./' + name)
    entry.type, entry.mode, entry.size, entry.linkname = kind, mode, size, link
    entry.mtime, entry.uname, entry.gname = STAMP, 'root', 'root'
    return entry


def write_tar(path, files, links):
    """Files map a name to (stream, size, mode). Every parent folder is listed once."""
    with tarfile.open(path, 'w:xz', format=tarfile.USTAR_FORMAT) as archive:
        folders = {''}
        for name in [*files, *links]:
            folders.update(str(parent) + '/' for parent in Path(name).parents if str(parent) != '.')
        for name in sorted(folders):
            archive.addfile(member(name, kind=tarfile.DIRTYPE, mode=0o755))
        for name, (stream, size, mode) in sorted(files.items()):
            archive.addfile(member(name, mode=mode, size=size), stream)
        for name, target in sorted(links.items()):
            archive.addfile(member(name, kind=tarfile.SYMTYPE, mode=0o777, link=target))


def write_deb(output, parts):
    with output.open('wb') as deb:
        deb.write(b'!<arch>\n')
        for name, path in parts:
            size = path.stat().st_size
            deb.write(f'{name:<16}{STAMP:<12}{0:<6}{0:<6}{100644:<8}{size:<10}`\n'.encode('ascii'))
            with path.open('rb') as stream:
                while block := stream.read(1024 * 1024):
                    deb.write(block)
            if size % 2:
                deb.write(b'\n')


def make_deb(archive, output, version, build):
    check_linux_archive(archive, build)
    output.mkdir(parents=True, exist_ok=True)
    destination = output / f'HQGram-{version}-{build}-linux-amd64.deb'
    if destination.exists():
        raise FileExistsError('Linux package already exists.')
    with tempfile.TemporaryDirectory(prefix='.hqgram-deb-', dir=output) as temporary:
        work = Path(temporary)
        program = work / 'program'
        digest = hashlib.md5(usedforsecurity=False)
        with tarfile.open(archive, 'r:xz') as source, program.open('wb') as target:
            stream = source.extractfile('HQGram/HQGram')
            while block := stream.read(1024 * 1024):
                digest.update(block)
                target.write(block)
        with program.open('rb') as stream:
            marker = linux_marker(build)
            stream.seek(-len(marker), 2)
            if stream.read() != marker:
                raise ValueError('Linux deb executable build mismatch.')
        shared = shared_files()
        sums = {name: hashlib.md5(data, usedforsecurity=False).hexdigest()
                for name, data in shared.items()}
        sums[PROGRAM] = digest.hexdigest()
        size = program.stat().st_size + sum(map(len, shared.values()))
        with program.open('rb') as stream:
            files = {name: (io.BytesIO(data), len(data), 0o644) for name, data in shared.items()}
            files[PROGRAM] = (stream, program.stat().st_size, 0o755)
            write_tar(work / 'data.tar.xz', files, {COMMAND: '../lib/hqgram/HQGram'})
        texts = {'control': control(version, build, size),
                 'md5sums': ''.join(f'{sums[name]}  {name}\n' for name in sorted(sums))}
        write_tar(work / 'control.tar.xz', {
            name: (io.BytesIO(text.encode('utf-8')), len(text.encode('utf-8')), 0o644)
            for name, text in texts.items()}, {})
        (work / 'debian-binary').write_text('2.0\n', encoding='ascii')
        write_deb(work / 'package', [(name, work / name) for name in
                                     ('debian-binary', 'control.tar.xz', 'data.tar.xz')])
        (work / 'package').chmod(0o644)
        (work / 'package').rename(destination)
    return destination


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('archive', type=Path, help='HQGram-…-linux-x64.tar.xz')
    parser.add_argument('--output', type=Path, default=DESKTOP / 'out/hqgram-linux')
    arguments = parser.parse_args()
    try:
        print('Linux package written to', make_deb(arguments.archive, arguments.output.resolve(), *release_version()))
    except (OSError, ValueError, KeyError) as error:
        parser.exit(1, f'hqgram_deb.py: {error}\n')
    return 0


if __name__ == '__main__':
    sys.exit(main())
