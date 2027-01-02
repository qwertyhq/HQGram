"""The Windows build folder is kept between GitHub builds, only what has changed is compiled again.

ccache does not help there: cl.exe writes a new precompiled header each time, and every file depends on one.
Visual Studio itself knows what each object was made of, but it compares times, and a fresh checkout gives
all the sources a new one. So a source that is the same as in the kept build gets one old time, and a changed
or a new one gets the time of now.
"""

import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import time

import hqgram_ccache


STATE = 'hqgram-kept.json'
OLD = 946684800  # 2000-01-01, before any object


def sources(desktop):
    """Path -> hash of the contents for every file of the checkout, with the submodules."""
    # The libraries are built with a ceiling for git right above this folder, the repository may be there.
    env = {name: value for name, value in os.environ.items() if name.upper() != 'GIT_CEILING_DIRECTORIES'}
    text = subprocess.run(['git', 'ls-files', '--stage', '--recurse-submodules', '-z', '.'],
                          cwd=desktop, env=env, check=True, stdout=subprocess.PIPE).stdout.decode('utf-8')
    found = {}
    for row in filter(None, text.split('\0')):
        about, path = row.split('\t', 1)
        mode, blob = about.split()[:2]
        if mode != '160000':
            found[path] = blob
    return found


def fingerprint(desktop):
    """Objects of another compiler, another SDK or other libraries are of no use."""
    digest = hashlib.sha256()
    for name in ('VCToolsVersion', 'WindowsSDKVersion', 'VSCMD_ARG_TGT_ARCH'):
        digest.update(f'{name}={os.environ.get(name, "")}\n'.encode())
    digest.update(Path(shutil.which('cl')).read_bytes())
    digest.update(subprocess.run(['cmake', '--version'], check=True, stdout=subprocess.PIPE).stdout)
    digest.update((desktop / 'Telegram/build/prepare/prepare.py').read_bytes())
    return digest.hexdigest()


def begin(desktop, out):
    """Before the configuration. Returns what finish() needs."""
    now = {'fingerprint': fingerprint(desktop), 'sources': sources(desktop)}
    try:
        before = json.loads((out / STATE).read_text(encoding='utf-8'))
    except (OSError, ValueError):
        before = {}
    if before.get('fingerprint') != now['fingerprint']:
        print('The build starts anew:', 'another compiler or other libraries.' if before else 'nothing is kept.', flush=True)
        shutil.rmtree(out, ignore_errors=True)
        if out.exists():
            raise OSError(f'{out} could not be removed.')
        before = {}
    else:
        (out / STATE).unlink()  # A build that breaks halfway is not to be taken for a whole one.
    known, moment, changed = before.get('sources', {}), time.time(), 0
    for path, blob in now['sources'].items():
        file = desktop / path
        if file.is_symlink() or not file.is_file():
            continue
        same = not known or known.get(path) == blob
        changed += not same
        os.utime(file, (OLD, OLD) if same else (moment, moment))
    if known:
        gone = len(known.keys() - now['sources'].keys())
        print(f'Sources: {len(now["sources"])}, changed or new {changed}, gone {gone}.', flush=True)
    return now


def finish(out, secret, state):
    """After the installer is made. Anyone may download the kept folder, so nothing with the api_hash stays there."""
    removed = hqgram_ccache.clean(out, secret)
    print('Kept files with the api_hash removed:', removed, flush=True)
    if not removed:
        shutil.rmtree(out, ignore_errors=True)
        raise ValueError('The build folder could not be checked for the api_hash.')
    (out / STATE).write_text(json.dumps(state), encoding='utf-8')
