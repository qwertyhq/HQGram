"""Build HQGram in the prepared official Linux image, create its portable archive and .deb package."""

import argparse
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tarfile
import tempfile
import time

sys.dont_write_bytecode = True

from hqgram_deb import make_deb
from hqgram_paths import has_paths, scrub
import hqgram_ccache
from hqgram_release import check_linux_archive, check_linux_binary, linux_marker, release_version


DESKTOP = Path(__file__).resolve().parents[2]
WORK = Path('/tmp/hqgram-build')  # Always the same, otherwise ccache finds nothing.


def credentials():
    values = {}
    for key, pattern in [('TELEGRAM_API_ID', r'[1-9][0-9]*'),
                         ('TELEGRAM_API_HASH', r'[0-9a-fA-F]{32}')]:
        value = os.environ.get(key, '')
        if not re.fullmatch(pattern, value):
            raise ValueError(f'Missing or invalid {key} in the environment.')
        values[key] = value
    return values


def redact(data, values):
    for value in sorted(values.values(), key=len, reverse=True):
        data = data.replace(value.encode('ascii'), b'[redacted]')
    return data


def run(arguments, values, **kwargs):
    with subprocess.Popen(arguments, stdout=subprocess.PIPE,
                          stderr=subprocess.STDOUT, **kwargs) as process:
        for line in process.stdout:
            sys.stdout.buffer.write(redact(line, values))
            sys.stdout.buffer.flush()
        if process.wait():
            raise RuntimeError(f'{Path(arguments[0]).name} failed ({process.returncode}).')


def package_binary(binary, output, version, build):
    with binary.open('rb') as stream:
        check_linux_binary(stream, binary.stat().st_size)
    output.mkdir(parents=True, exist_ok=True)
    name = f'HQGram-{version}-{build}-linux-x64.tar.xz'
    destination = output / name
    checksum = output / (name + '.sha256')
    if destination.exists() or checksum.exists():
        raise FileExistsError('Linux archive or checksum already exists.')
    with tempfile.TemporaryDirectory(prefix='.hqgram-package-', dir=output) as temporary:
        archive_path = Path(temporary) / name
        with tarfile.open(archive_path, 'w:xz', format=tarfile.USTAR_FORMAT) as archive:
            directory = tarfile.TarInfo('HQGram/')
            directory.type = tarfile.DIRTYPE
            directory.mode = 0o755
            archive.addfile(directory)
            entry = tarfile.TarInfo('HQGram/HQGram')
            entry.mode = 0o755
            entry.size = binary.stat().st_size
            with binary.open('rb') as stream:
                archive.addfile(entry, stream)
        check_linux_archive(archive_path, build)
        digest = hashlib.sha256()
        with archive_path.open('rb') as stream:
            for block in iter(lambda: stream.read(1024 * 1024), b''):
                digest.update(block)
        digest = digest.hexdigest()
        checksum_path = Path(temporary) / checksum.name
        checksum_path.write_text(f'{digest}  {name}\n', encoding='ascii')
        archive_path.rename(destination)
        checksum_path.rename(checksum)
    return destination


def fetch_command(root, cargo, image):
    """Downloads the Rust packages. This container has network and gets no credentials."""
    return [
        'docker', 'run', '--rm', '--pull=never',
        '--user', f'{os.getuid()}:{os.getgid()}',
        '--mount', f'type=bind,src={root},dst=/usr/src/tdesktop,ro',
        '--mount', f'type=bind,src={cargo},dst=/hqgram-cargo',
        '--env', 'HOME=/tmp', '--env', 'CARGO_HOME=/hqgram-cargo', image,
        'cargo', 'fetch', '--locked', '--manifest-path',
        '/usr/src/tdesktop/Telegram/ThirdParty/twidget/rust/Cargo.toml',
    ]


def use_ccache(folder):
    """The Telegram image runs every compiler through ccache, but keeps it switched off."""
    for name in ('CCACHE_DISABLE', 'CCACHE_COMPRESS'):
        os.environ.pop(name, None)
    os.environ.update(hqgram_ccache.environment(folder))
    subprocess.run(['ccache', '--zero-stats'], check=True, stdout=subprocess.DEVNULL)


def docker_command(root, output, cargo, jobs, image, ccache=None):
    return [
        'docker', 'run', '--rm', '--pull=never', '--network=none', f'--cpus={jobs}',
        '--user', f'{os.getuid()}:{os.getgid()}',
        '--mount', f'type=bind,src={root},dst=/usr/src/tdesktop,ro',
        '--mount', f'type=bind,src={output},dst=/hqgram-output',
        '--mount', f'type=bind,src={cargo},dst=/hqgram-cargo',
        '--env', 'TELEGRAM_API_ID', '--env', 'TELEGRAM_API_HASH',
        '--env', 'HOME=/tmp', '--env', 'CARGO_HOME=/hqgram-cargo',
        '--env', 'CARGO_NET_OFFLINE=true',
        '--env', 'XDG_CACHE_HOME=/tmp/cache', '--env', 'TZ',
        *(['--mount', f'type=bind,src={ccache},dst=/hqgram-ccache'] if ccache else []),
        '--workdir', '/usr/src/tdesktop', image,
        'nice', '-n', '10', 'python3', 'Telegram/build/hqgram_linux.py',
        '--inside', '--jobs', str(jobs), '--output', '/hqgram-output',
        *(['--ccache', '/hqgram-ccache'] if ccache else []),
    ]


def build_inside(output, jobs, values, ccache=None):
    started = time.time()
    if ccache:
        use_ccache(ccache)
    WORK.mkdir(mode=0o700)
    try:
        compile_and_package(WORK, output, jobs, values)
    finally:
        shutil.rmtree(WORK)
    if ccache:
        hqgram_ccache.finish(ccache, values['TELEGRAM_API_HASH'], started)


def compile_and_package(work, output, jobs, values):
    version, build = release_version()
    cache = work / 'credentials.cmake'
    cache.write_text('foreach(key API_ID API_HASH)\n'
                     '  set(TDESKTOP_${key} "$ENV{TELEGRAM_${key}}" CACHE STRING "" FORCE)\n'
                     'endforeach()\n', encoding='ascii')
    maps = ' '.join(f'-ffile-prefix-map={path}={label}'
                    for path, label in ((DESKTOP, '/hqgram-source'),
                                        (work, '/hqgram-build')))
    build_environment = dict(os.environ)
    for name in ('CFLAGS', 'CXXFLAGS'):
        build_environment[name] = os.environ.get(name, '') + ' ' + maps
    run(['cmake', '-S', str(DESKTOP), '-B', str(work / 'build'), '-G', 'Ninja',
         '-C', str(cache), '-DCMAKE_BUILD_TYPE=Release',
         '-DTDESKTOP_API_TEST=OFF',
         '-DHQGRAM_PORTABLE_LINUX=ON', '-DDESKTOP_APP_USE_PACKAGED=ON',
         '-DDESKTOP_APP_DISABLE_CRASH_REPORTS=ON',
         '-DDESKTOP_APP_DISABLE_AUTOUPDATE=ON',
         '-DDESKTOP_APP_ENABLE_LTO=OFF'], values, env=build_environment)
    run(['cmake', '--build', str(work / 'build'), '--target', 'Telegram',
         '--parallel', str(jobs)], values)
    candidates = [work / 'build/bin/HQGram', work / 'build/HQGram']
    binaries = [path for path in candidates if path.is_file()]
    if len(binaries) != 1:
        raise ValueError('Cannot find the single HQGram executable.')
    binary = binaries[0]
    run(['strip', '--strip-unneeded', str(binary)], values)
    roots = {str(DESKTOP) + '/', str(work) + '/'}
    scrub(binary, roots)
    with binary.open('rb') as stream:
        check_linux_binary(stream, binary.stat().st_size)
    if has_paths(binary, roots):
        raise ValueError('Build-machine paths remain in the executable.')
    linked = subprocess.run(['ldd', str(binary)], capture_output=True)
    dependencies = linked.stdout + linked.stderr
    if b'not found' in dependencies or (linked.returncode and b'not a dynamic executable' not in dependencies):
        raise ValueError('Linux executable has unresolved dependencies.')
    library_paths = re.findall(rb'(?:=>\s+|\s)(/[^\s()]+)', dependencies)
    if any(not path.startswith((b'/lib/', b'/lib64/', b'/usr/lib/', b'/usr/lib64/'))
           for path in library_paths):
        raise ValueError('Linux executable depends on build-machine libraries.')
    # Only the fresh link from this clean build gets the marker, never an input archive.
    with binary.open('ab') as stream:
        stream.write(linux_marker(build))
    package_binary(binary, output, version, build)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jobs', type=int, default=6, help='Ninja jobs, about 2 GB of memory each')
    parser.add_argument('--image', default='tdesktop:centos_env',
                        help='already prepared Telegram centos_env image')
    parser.add_argument('--output', type=Path, default=DESKTOP / 'out/hqgram-linux')
    parser.add_argument('--ccache', type=Path, help='folder that keeps compiled files between builds')
    parser.add_argument('--inside', action='store_true', help=argparse.SUPPRESS)
    arguments = parser.parse_args()
    if not sys.platform.startswith('linux') or os.uname().machine != 'x86_64':
        parser.error('Run on an x86-64 Linux build computer.')
    if not 1 <= arguments.jobs <= 32:
        parser.error('--jobs must be between 1 and 32.')
    os.umask(0o077)
    os.environ.pop('TZ', None)
    try:
        values = credentials()
        output = arguments.output.resolve()
        if arguments.inside:
            build_inside(output, arguments.jobs, values, arguments.ccache)
        else:
            output.mkdir(parents=True, exist_ok=True)
            ccache = arguments.ccache and arguments.ccache.resolve()
            if ccache:
                ccache.mkdir(parents=True, exist_ok=True)
            with tempfile.TemporaryDirectory(prefix='.hqgram-build-', dir=output) as temporary:
                stage = Path(temporary)
                cargo = stage / 'cargo'
                cargo.mkdir()
                run(fetch_command(DESKTOP, cargo, arguments.image), values)
                run(docker_command(DESKTOP, stage, cargo, arguments.jobs, arguments.image, ccache), values)
                version, build = release_version()
                name = f'HQGram-{version}-{build}-linux-x64.tar.xz'
                archive = stage / name
                check_linux_archive(archive, build)
                package = make_deb(archive, stage, version, build)
                results = (archive, stage / (name + '.sha256'), package)
                for path in results:
                    if (output / path.name).exists():
                        raise FileExistsError(f'{path.name} already exists.')
                for path in results:
                    path.rename(output / path.name)
            print('Linux archive and package written to', output)
    except (OSError, ValueError, RuntimeError) as error:
        parser.exit(1, 'hqgram_linux.py: ' + redact(str(error).encode(), values if 'values' in locals() else {}).decode() + '\n')
    return 0


if __name__ == '__main__':
    sys.exit(main())
