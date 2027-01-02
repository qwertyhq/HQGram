"""Build and package HQGram from a Visual Studio x64 developer prompt."""

import argparse
import getpass
import hashlib
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys


DESKTOP = Path(__file__).resolve().parents[2]
OUT = DESKTOP / 'out'


def credentials():
    values = {}
    for key, pattern in [('TELEGRAM_API_ID', r'[1-9][0-9]*'),
                         ('TELEGRAM_API_HASH', r'[0-9a-fA-F]{32}')]:
        value = os.environ.pop(key, '')
        if not value and sys.stdin.isatty():
            value = getpass.getpass(key + ': ')
        if not re.fullmatch(pattern, value):
            sys.exit(f'Missing or invalid {key}. Use your own Telegram credentials.')
        values[key] = value
    return values


def package(out):
    compiler = shutil.which('ISCC.exe') or DESKTOP.parents[1] / 'tools/Inno/ISCC.exe'
    if not Path(compiler).is_file():
        sys.exit('Install Inno Setup and add its directory to PATH.')
    from hqgram_release import release_version
    version, build = release_version()
    subprocess.run([compiler, f'/DHQBuild={build}', f'/DVersionString={version}',
                    Path(__file__).with_name('hqgram_setup.iss')], check=True)
    installer = out / f'HQGram-{version}-{build}-windows-x64-setup.exe'
    digest = hashlib.sha256()
    with installer.open('rb') as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b''):
            digest.update(block)
    checksum = f'{digest.hexdigest()}  {installer.name}\n'
    installer.with_suffix('.exe.sha256').write_text(checksum, encoding='ascii')
    print(checksum, end='')


def run_build_step(args, values, env=None):
    with subprocess.Popen(args, cwd=DESKTOP, env=env, stdout=subprocess.PIPE,
                          stderr=subprocess.STDOUT) as process:
        for line in process.stdout:
            for value in values.values():
                line = line.replace(value.encode('ascii'), b'[redacted]')
            sys.stdout.buffer.write(line)
            sys.stdout.buffer.flush()
        if process.wait():
            sys.exit(f'{args[0]} failed with exit code {process.returncode}.')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jobs', type=int, default=16,
                        help='parallel build jobs (default: 16)')
    parser.add_argument('--skip-prepare', action='store_true',
                        help='reuse already prepared dependencies')
    parser.add_argument('--build-only', action='store_true',
                        help='skip installer and checksum creation')
    parser.add_argument('--no-debug-info', action='store_true',
                        help='smaller and faster: a check build needs no .pdb')
    parser.add_argument('--keep', action='store_true',
                        help='go on from the out folder of an earlier build and leave it ready for the next one')
    args = parser.parse_args()
    if args.jobs < 1:
        parser.error('--jobs must be positive')
    if sys.platform != 'win32' or os.environ.get('Platform') != 'x64':
        sys.exit('Run from an x64 Visual Studio Native Tools prompt.')
    values = credentials()
    if not args.skip_prepare:
        subprocess.run([sys.executable, 'Telegram/build/prepare/prepare.py', 'silent'],
                       cwd=DESKTOP, check=True,
                       env={**os.environ, 'SKIP_DUMPSYMS': '1',
                            'PSModulePath': os.path.join(os.environ['SystemRoot'],
                                                        r'System32\WindowsPowerShell\v1.0\Modules'),
                            'GIT_CEILING_DIRECTORIES': str(DESKTOP.parent)})
    if args.keep:
        import hqgram_kept_build
        state = hqgram_kept_build.begin(DESKTOP, OUT)
    run_build_step([
        sys.executable, 'Telegram/configure.py', 'x64', '-Tv145',
        '-C', str(DESKTOP / 'Telegram/build/hqgram_windows.cmake'),
        '-DTDESKTOP_API_TEST=OFF', '-DDESKTOP_APP_DISABLE_AUTOUPDATE=ON',
        '-DDESKTOP_APP_DISABLE_CRASH_REPORTS=ON',
        *(['-DCMAKE_MSVC_DEBUG_INFORMATION_FORMAT='] if args.no_debug_info else []),
    ], values, env={**os.environ, **values})
    run_build_step([
        'cmake', '--build', 'out', '--config', 'Release',
        '--target', 'Telegram', '--parallel', str(args.jobs), '--', '/v:minimal',
    ], values, env={**os.environ, '_LINK_': '/DEBUG:NONE /OPT:REF,NOICF'})  # The .pdb is too big to link.
    if not args.build_only:
        package(OUT)
    if args.keep:
        hqgram_kept_build.finish(OUT, values['TELEGRAM_API_HASH'], state)


if __name__ == '__main__':
    main()
