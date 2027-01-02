"""Package finished HQGram builds and sign their update manifest on this Mac."""

import argparse
import base64
import hashlib
import json
import lzma
from pathlib import Path
import plistlib
import re
import shutil
import stat
import subprocess
import sys
import tarfile
import tempfile


DESKTOP = Path(__file__).resolve().parents[2]
BUILD_HEADER = DESKTOP / 'Telegram/SourceFiles/ayu/hq_build.h'
KEY_HEADER = DESKTOP / 'Telegram/SourceFiles/core/update_hq_key.h'
VERSION_FILE = DESKTOP / 'Telegram/build/version'
DMG_SETTINGS = Path(__file__).with_name('hqgram_dmg') / 'settings.py'
DEFAULT_KEY = DESKTOP.parents[1] / 'ayugram-android/keys/hqgram-desktop.pem'


def release_version(header=BUILD_HEADER, version_file=VERSION_FILE):
    build = re.search(r'\bkHQBuild\s*=\s*([1-9][0-9]*)\s*;',
                      header.read_text(encoding='utf-8'))
    version = re.search(r'^AppVersionStr\s+([0-9]+(?:\.[0-9]+)+)\s*$',
                        version_file.read_text(encoding='utf-8'), re.MULTILINE)
    if not build or not version:
        raise ValueError('Cannot read HQGram build number or Telegram version.')
    return version[1], int(build[1])


def configured_public_key():
    key = re.search(r'-----BEGIN PUBLIC KEY-----\s+[A-Za-z0-9+/=\s]+'
                    r'-----END PUBLIC KEY-----',
                    KEY_HEADER.read_text(encoding='utf-8'))
    if not key:
        raise ValueError('Cannot read the configured HQGram public key.')
    return (key[0].strip() + '\n').encode('ascii')


def openssl(arguments, data=None):
    result = subprocess.run(['openssl', *arguments], input=data, capture_output=True)
    if result.returncode:
        raise RuntimeError('OpenSSL failed: ' + result.stderr.decode(errors='replace').strip())
    return result.stdout


def check_key(key, public_key):
    if stat.S_IMODE(key.stat().st_mode) != 0o600:
        raise ValueError('The private key must have permissions 0600.')
    if DESKTOP in key.resolve().parents:
        raise ValueError('The private key must remain outside the repository.')
    derived = openssl(['pkey', '-in', str(key), '-pubout', '-passin', 'pass:'])
    if derived.strip() != public_key.strip():
        raise ValueError('The private key does not match the configured public key.')


def sign_payload(payload, key):
    return openssl(['dgst', '-sha256', '-sign', str(key), '-passin', 'pass:',
                    '-sigopt', 'rsa_padding_mode:pkcs1'], payload)


def make_dmg(app, output):
    subprocess.run(['codesign', '--verify', '--deep', '--strict', app], check=True)
    subprocess.run(['dmgbuild', '-s', str(DMG_SETTINGS), '-D', 'app=' + str(app),
                    'HQGram', output], cwd=DESKTOP, check=True)


def copy_asset(source, output):
    shutil.copyfile(source, output)
    return describe_asset(output)


def describe_asset(output):
    digest = hashlib.sha256()
    size = 0
    with output.open('rb') as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b''):
            digest.update(block)
            size += len(block)
    if not size:
        raise ValueError('Release assets must not be empty.')
    sha256 = digest.hexdigest()
    output.with_name(output.name + '.sha256').write_text(
        f'{sha256}  {output.name}\n', encoding='ascii')
    return {'name': output.name, 'size': size, 'sha256': sha256}


def check_bundle(app, version, build):
    with (app / 'Contents/Info.plist').open('rb') as stream:
        info = plistlib.load(stream)
    if (info.get('CFBundleIdentifier') != 'com.hqgram.desktop'
            or info.get('CFBundleShortVersionString') != version
            or info.get('CFBundleVersion') != str(build)):
        raise ValueError('HQGram bundle version or identifier mismatch.')


def check_linux_binary(stream, size):
    header = stream.read(20)
    if (size < 64 or size > 1024 * 1024 * 1024
            or header[:7] != b'\x7fELF\x02\x01\x01'
            or header[16:18] not in (b'\x02\x00', b'\x03\x00')
            or header[18:20] != b'\x3e\x00'):
        raise ValueError('Linux package must contain an x86-64 ELF executable.')


def linux_marker(build):
    return f'\0HQGram build {build}\0'.encode('ascii')


def check_linux_archive(path, build=None):
    if not 0 < path.stat().st_size <= 512 * 1024 * 1024:
        raise ValueError('Linux archive size is invalid.')
    try:
        with lzma.open(path, 'rb') as stream:
            seen = set()
            while True:
                header = stream.read(512)
                if header == bytes(512):
                    if stream.read(512) != bytes(512):
                        raise ValueError('Linux archive needs two end blocks.')
                    tail = stream.read(65536 + 1)
                    if len(tail) > 65536 or any(tail):
                        raise ValueError('Unexpected data after Linux archive.')
                    break
                if len(header) != 512 or header[257:263] != b'ustar\x00':
                    raise ValueError('Linux archive must use the ustar format.')
                entry = tarfile.TarInfo.frombuf(header, 'utf-8', 'strict')
                if entry.name in seen:
                    raise ValueError('Duplicate Linux archive member.')
                seen.add(entry.name)
                if entry.name == 'HQGram' and entry.isdir() and entry.size == 0:
                    continue
                if (entry.name != 'HQGram/HQGram' or not entry.isreg()
                        or entry.mode & 0o7000 or not entry.mode & 0o111):
                    raise ValueError('Linux archive may contain only HQGram/HQGram.')
                check_linux_binary(stream, entry.size)
                remaining = entry.size - 20
                marker = linux_marker(build)
                tail = b''
                while remaining:
                    block = stream.read(min(1024 * 1024, remaining))
                    if not block:
                        raise ValueError('Truncated Linux executable.')
                    remaining -= len(block)
                    tail = (tail + block[-len(marker):])[-len(marker):]
                if build is not None and tail != marker:
                    raise ValueError('Linux executable build mismatch.')
                padding = (-entry.size) % 512
                if stream.read(padding) != bytes(padding):
                    raise ValueError('Invalid Linux archive padding.')
            if 'HQGram/HQGram' not in seen:
                raise ValueError('Linux executable is missing.')
    except (tarfile.TarError, lzma.LZMAError, EOFError) as error:
        raise ValueError('Invalid Linux archive.') from error


def check_assets(stage, payload, version, build):
    if 'linux' in payload:
        check_linux_archive(stage / payload['linux']['name'], build)
    with tempfile.TemporaryDirectory() as mount:
        dmg = stage / payload['macos']['name']
        subprocess.run(['hdiutil', 'attach', '-readonly', '-nobrowse', '-noautoopen',
                        '-mountpoint', mount, dmg], check=True, stdout=subprocess.DEVNULL)
        try:
            app = Path(mount) / 'HQGram.app'
            check_bundle(app, version, build)
            subprocess.run(['codesign', '--verify', '--deep', '--strict', app], check=True)
        finally:
            subprocess.run(['hdiutil', 'detach', mount], check=True, stdout=subprocess.DEVNULL)
    if 'windows' in payload:
        installer = stage / payload['windows']['name']
        # Inno Setup pads this field with spaces and cuts the file version at 20 characters.
        field, value = (re.escape(text.encode('utf-16-le'))
                        for text in ('ProductVersion', f'{version} ({build})'))
        marker = re.compile(field + rb'(?:\0\0)+' + value + rb'(?:\0\0| \0)')
        with installer.open('rb') as stream:
            if not marker.search(stream.read(8 * 1024 * 1024)):
                raise ValueError('Windows installer version mismatch.')


def package_release(*, macos, windows, output, key, public_key, version, build, tag,
                    macos_app=None, linux=None, linux_deb_sha256=None, sign_macos=False):
    if not re.fullmatch(r'[A-Za-z0-9._-]+', tag) or tag in ('.', '..'):
        raise ValueError('Invalid GitHub release tag.')
    if output.exists():
        raise FileExistsError('The release output directory already exists.')
    if linux_deb_sha256 is not None and not linux:
        raise ValueError('Linux deb comparison needs a Linux archive.')
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='.hqgram-release-', dir=output.parent) as temporary:
        stage = Path(temporary) / 'release'
        stage.mkdir()
        payload = {'build': build, 'tag': tag}
        if linux:
            from hqgram_deb import make_deb
            payload['linux'] = copy_asset(
                linux, stage / f'HQGram-{version}-{build}-linux-x64.tar.xz')
            deb = make_deb(stage / payload['linux']['name'], stage, version, build)
            if deb.stat().st_size > 512 * 1024 * 1024:
                raise ValueError('Linux package exceeds the installer size limit.')
            payload['linux_deb'] = describe_asset(deb)
            if linux_deb_sha256 is not None and payload['linux_deb']['sha256'] != linux_deb_sha256:
                raise ValueError('Linux .deb differs from the tested package.')
        check_key(key, public_key)
        if macos_app:
            if sign_macos:
                subprocess.run([sys.executable, Path(__file__).with_name('sign_mac.py'),
                                macos_app, '--identity', '-'], check=True)
            macos = Path(temporary) / 'HQGram.dmg'
            make_dmg(macos_app, macos)
        payload['macos'] = copy_asset(
            macos, stage / f'HQGram-{version}-{build}-macos-arm64.dmg')
        if windows:
            payload['windows'] = copy_asset(
                windows, stage / f'HQGram-{version}-{build}-windows-x64-setup.exe')
        check_assets(stage, payload, version, build)
        encoded = json.dumps(payload, sort_keys=True, separators=(',', ':')).encode('ascii')
        signature = sign_payload(encoded, key)
        envelope = {
            'payload': base64.b64encode(encoded).decode('ascii'),
            'signature': base64.b64encode(signature).decode('ascii'),
        }
        (stage / 'hqgram-desktop.json').write_text(
            json.dumps(envelope, sort_keys=True, separators=(',', ':')) + '\n', encoding='ascii')
        stage.rename(output)
    return payload


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    macos = parser.add_mutually_exclusive_group(required=True)
    macos.add_argument('--macos-dmg', type=Path, help='finished macOS arm64 disk image')
    macos.add_argument('--macos-app', type=Path, help='create a DMG from this signed app bundle')
    macos.add_argument('--macos-unsigned-app', type=Path, help='sign the bundle after checking the Linux package')
    parser.add_argument('--windows-installer', type=Path, help='finished Windows x64 setup.exe')
    parser.add_argument('--linux-archive', type=Path, help='finished Linux x86-64 tar.xz archive')
    parser.add_argument('--linux-deb-sha256', help='digest of the tested Debian package')
    parser.add_argument('--macos-only', action='store_true', help='omit the Windows asset')
    parser.add_argument('--tag', required=True, help='GitHub release tag included in the signature')
    parser.add_argument('--output', type=Path, required=True, help='new release output directory')
    parser.add_argument('--key', type=Path, default=DEFAULT_KEY, help='local HQGram RSA private key PEM')
    args = parser.parse_args()
    if sys.platform != 'darwin':
        parser.error('HQGram release signing must run on the Mac that holds the private key.')
    if bool(args.windows_installer) == args.macos_only:
        parser.error('Supply --windows-installer or use --macos-only.')
    try:
        version, build = release_version()
        app = args.macos_app or args.macos_unsigned_app
        payload = package_release(
            macos=args.macos_dmg.resolve() if args.macos_dmg else None,
            macos_app=app.resolve() if app else None, sign_macos=bool(args.macos_unsigned_app),
            linux_deb_sha256=args.linux_deb_sha256,
            windows=args.windows_installer.resolve() if args.windows_installer else None,
            linux=args.linux_archive.resolve() if args.linux_archive else None,
            output=args.output.resolve(), key=args.key.resolve(),
            public_key=configured_public_key(), version=version, build=build, tag=args.tag)
    except (OSError, ValueError, RuntimeError, subprocess.CalledProcessError) as error:
        parser.exit(1, f'hqgram_release.py: {error}\n')
    for platform in ('macos', 'windows', 'linux', 'linux_deb'):
        if platform in payload:
            asset = payload[platform]
            print(f'{asset["sha256"]}  {asset["name"]}')
    print('Signed manifest written to', args.output / 'hqgram-desktop.json')
    return 0


if __name__ == '__main__':
    sys.exit(main())
